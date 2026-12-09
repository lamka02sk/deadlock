//! The phone server while the app runs: started from Settings → Remote, restarted when
//! its settings change, retried while it cannot bind (the VPN may come up after the app).
//!
//! Dropping a [`Server`] or revoking a device closes database sessions, which may wait
//! on the network; both happen on the core runtime, never on the UI thread.

use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::time::{Duration, Instant};

use deadlock_core::history::History;
use deadlock_core::recent::RecentProjects;
use deadlock_core::remote::{Config, Devices, Notice, Server};
use deadlock_core::settings::Settings;
use gpui_kit::{App, Global};
use tokio::sync::mpsc::UnboundedReceiver;

use crate::app::Db;

/// How long a phone's sessions outlive its last socket.
const SESSION_GRACE: Duration = Duration::from_secs(60);
/// How often a failed server is started again while phone access is on.
const RETRY: Duration = Duration::from_secs(10);
/// How long a pairing code is shown; the server accepts it as long.
const CODE_LIFE: Duration = Duration::from_secs(120);
/// How often the devices are looked at while a code is shown.
const CODE_TICK: Duration = Duration::from_secs(2);

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Status {
    Off,
    Listening(SocketAddr),
    Failed(String),
}

/// The pairing code on show.
pub(crate) struct Code {
    pub text: String,
    until: Instant,
    /// The devices paired before it: a new one means the code was used.
    known: Vec<String>,
}

pub(crate) struct Remote {
    server: Option<Arc<Server>>,
    pub status: Status,
    pub code: Option<Code>,
    /// The last revoke could not be saved: the device would come back on restart.
    pub error: Option<String>,
    /// Bumped by every [`apply`]: a start or retry begun before it is stale.
    generation: u64,
}

impl Global for Remote {}

impl Default for Remote {
    fn default() -> Self {
        Self {
            server: None,
            status: Status::Off,
            code: None,
            error: None,
            generation: 0,
        }
    }
}

/// The running server, if any.
pub(crate) fn server(cx: &App) -> Option<&Server> {
    cx.try_global::<Remote>()?.server.as_deref()
}

/// Stops the server and, when phone access is on, starts it again with the current
/// settings. Call at startup and whenever `settings.remote` changes.
pub(crate) fn apply(cx: &mut App) {
    let r = cx.default_global::<Remote>();
    r.generation += 1;
    r.code = None;
    r.status = Status::Off;
    let old = r.server.take();
    let generation = r.generation;
    start(generation, old, cx);
}

fn start(generation: u64, old: Option<Arc<Server>>, cx: &mut App) {
    let remote = crate::settings::get(cx).remote.clone();
    let rt = cx.global::<Db>().0.clone();
    if !remote.enabled {
        rt.spawn_blocking(move || drop(old));
        cx.global_mut::<Remote>().status = Status::Off;
        cx.refresh_windows();
        return;
    }
    let config = match (
        remote.address.trim().parse::<IpAddr>(),
        Devices::default_file(),
        RecentProjects::default_file(),
        Settings::default_file(),
        History::default_file(),
    ) {
        (Ok(address), Some(devices), Some(recent), Some(settings), Some(history)) => Config {
            address,
            port: remote.port,
            devices,
            recent,
            settings,
            history,
            session_grace: SESSION_GRACE,
        },
        (Err(_), ..) if remote.address.trim().is_empty() => {
            return failed(
                generation,
                old,
                "Type this computer's VPN address".into(),
                cx,
            );
        }
        (Err(_), ..) => {
            let e = format!("{} is not an IP address", remote.address.trim());
            return failed(generation, old, e, cx);
        }
        _ => {
            let e = "This system has no config or data directory".into();
            return failed(generation, old, e, cx);
        }
    };
    let replacing = old.is_some();
    let started = rt.spawn(async move {
        if let Some(old) = old {
            let _ = tokio::task::spawn_blocking(move || drop(old)).await;
        }
        let mut tries = 0;
        loop {
            match Server::start(config.clone()).await {
                // The old listener closes once its aborted task runs: wait for it.
                Err(e) if replacing && e.kind() == std::io::ErrorKind::AddrInUse && tries < 20 => {
                    tries += 1;
                    tokio::time::sleep(Duration::from_millis(50)).await;
                }
                done => break done,
            }
        }
    });
    cx.spawn(async move |cx| {
        let started = started.await;
        cx.update(|cx| {
            let rt = cx.global::<Db>().0.clone();
            let r = cx.global_mut::<Remote>();
            if r.generation != generation {
                if let Ok(Ok(server)) = started {
                    rt.spawn_blocking(move || drop(server));
                }
                return;
            }
            match started {
                Ok(Ok(server)) => {
                    eprintln!("deadlock: remote: listening on {}", server.local_addr());
                    r.status = Status::Listening(server.local_addr());
                    let notices = server.notices();
                    r.server = Some(Arc::new(server));
                    if let Some(notices) = notices {
                        follow(generation, notices, cx);
                    }
                    cx.refresh_windows();
                }
                Ok(Err(e)) => failed(generation, None, e.to_string(), cx),
                Err(_) => failed(generation, None, "The server stopped".into(), cx),
            }
        });
    })
    .detach();
}

/// Shows what phones change until the server is replaced or dropped: the channel ends
/// with the server, and a newer generation stops reading at its next notice.
fn follow(generation: u64, mut notices: UnboundedReceiver<Notice>, cx: &mut App) {
    cx.spawn(async move |cx| {
        while let Some(notice) = notices.recv().await {
            let current = cx.update(|cx| {
                let current = cx.global::<Remote>().generation == generation;
                if current {
                    match notice {
                        // A project with no window needs nothing: its file is right.
                        Notice::ProjectChanged(root) => crate::app::each_shell(cx, |s, cx| {
                            if s.project().root() == root {
                                s.reload_connections(cx);
                            }
                        }),
                        Notice::SettingsChanged => crate::settings::reload_safety(cx),
                    }
                }
                current
            });
            if !current {
                break;
            }
        }
    })
    .detach();
}

/// Shows `error` and tries again in [`RETRY`] unless settings changed meanwhile.
fn failed(generation: u64, old: Option<Arc<Server>>, error: String, cx: &mut App) {
    eprintln!("deadlock: remote: {error}");
    cx.global::<Db>().0.spawn_blocking(move || drop(old));
    cx.global_mut::<Remote>().status = Status::Failed(error);
    cx.refresh_windows();
    cx.spawn(async move |cx| {
        cx.background_executor().timer(RETRY).await;
        cx.update(|cx| {
            if cx.global::<Remote>().generation == generation {
                start(generation, None, cx);
            }
        });
    })
    .detach();
}

/// Opens pairing and shows its code until a phone uses it or it runs out.
pub(crate) fn pair(cx: &mut App) {
    let Some(running) = server(cx) else { return };
    let code = Code {
        text: running.begin_pairing(),
        until: Instant::now() + CODE_LIFE,
        known: running.devices().into_iter().map(|d| d.id).collect(),
    };
    let until = code.until;
    cx.global_mut::<Remote>().code = Some(code);
    cx.refresh_windows();
    cx.spawn(async move |cx| {
        loop {
            cx.background_executor().timer(CODE_TICK).await;
            let open = cx.update(|cx| {
                let added = server(cx).map(Server::devices);
                let r = cx.global_mut::<Remote>();
                // Replaced by a newer code, or gone with the server: that one has its own loop.
                let Some(code) = r.code.as_ref().filter(|c| c.until == until) else {
                    return false;
                };
                let used =
                    added.is_none_or(|list| list.iter().any(|d| !code.known.contains(&d.id)));
                let open = !used && Instant::now() < until;
                if !open {
                    r.code = None;
                }
                // The device list shows a phone that just paired.
                cx.refresh_windows();
                open
            });
            if !open {
                break;
            }
        }
    })
    .detach();
}

/// Forgets device `id` and disconnects it.
pub(crate) fn revoke(id: String, cx: &mut App) {
    let Some(server) = cx.try_global::<Remote>().and_then(|r| r.server.clone()) else {
        return;
    };
    let done = cx
        .global::<Db>()
        .0
        .spawn_blocking(move || server.revoke(&id).map_err(|e| e.to_string()));
    cx.spawn(async move |cx| {
        let error = match done.await {
            Ok(Ok(_)) => None,
            Ok(Err(e)) => Some(format!("The device list cannot be saved: {e}")),
            Err(_) => Some("Revoking stopped".into()),
        };
        cx.update(|cx| {
            if let Some(e) = &error {
                eprintln!("deadlock: remote: {e}");
            }
            cx.global_mut::<Remote>().error = error;
            cx.refresh_windows();
        });
    })
    .detach();
}
