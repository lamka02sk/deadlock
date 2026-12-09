//! Database sessions opened by phones. A session belongs to the device, not the socket,
//! so it survives the phone changing networks; it closes when the device stays away.

use std::collections::{BTreeMap, HashMap};
use std::fmt;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::AtomicBool;
use std::time::{Duration, Instant};

use serde_json::Value;
use tokio::sync::watch;
use tokio::task::AbortHandle;

use super::completion::Catalog;
use super::protocol::{
    Connection, ConnectionsResult, Empty, ErrorCode, Event, LinkEvent, LinkState, OpenParams,
    ProjectParams, RemoteError, Session, SessionParams, SessionsResult, UseParams,
};
use super::queries::QueryResult;
use super::rows::bad_params;
use super::server::{Shared, driver_error, lock, send, to_value};
use super::views::View;
use crate::connection::{ConnectionConfig, Environment, keychain};
use crate::driver::{self, Driver, Link};
use crate::objects::{ObjectDefinition, ObjectRef};
use crate::project::Project;
use crate::recent::RecentProjects;
use crate::session_schema::{default_schema, switch_sql};
use crate::settings::TxDefault;
use crate::ssh::{self, SshAuth};

/// Open sessions per device: on the phone each open tab has its own, as on the desktop.
const MAX_SESSIONS: usize = 16;

#[derive(Debug, Default)]
pub(super) struct Sessions {
    next: u64,
    /// View ids are unique across sessions, so a view call needs no session.
    next_view: u64,
    /// Likewise query result ids.
    next_result: u64,
    open: BTreeMap<u64, Open>,
    /// Devices whose last socket closed, since when.
    away: HashMap<String, Instant>,
}

pub(super) struct Open {
    device: String,
    pub(super) info: Session,
    /// Dropping the last one closes the server connection.
    pub(super) driver: Arc<dyn Driver>,
    /// The connection's hidden schemas.
    pub(super) hidden: Vec<String>,
    /// Table views, dropped with the session.
    pub(super) views: BTreeMap<u64, Arc<tokio::sync::Mutex<View>>>,
    /// The running `tree.search` stops when this is set.
    pub(super) search: Arc<AtomicBool>,
    /// The project folder, as the history knows it.
    pub(super) root: PathBuf,
    /// Query results, oldest first, dropped with the session.
    pub(super) results: BTreeMap<u64, Arc<tokio::sync::Mutex<QueryResult>>>,
    /// The result whose rows are still being read: it holds the server connection.
    pub(super) paging: Option<u64>,
    /// Set while `query.run` runs; `query.cancel` sets the flag inside to stop it.
    pub(super) run: Option<Arc<AtomicBool>>,
    /// Forwards [`Driver::link`] changes as `link` events.
    follow: Option<AbortHandle>,
    /// What `complete` draws on; dropping it stops its loads.
    pub(super) catalog: Catalog,
    /// Each object's definition from before its last `object.apply` save: what Revert
    /// to last valid puts back, as the desktop's editor holds it.
    pub(super) held: HashMap<ObjectRef, ObjectDefinition>,
}

impl fmt::Debug for Open {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Open")
            .field("device", &self.device)
            .field("info", &self.info)
            .finish_non_exhaustive()
    }
}

impl Drop for Open {
    fn drop(&mut self) {
        if let Some(follow) = &self.follow {
            follow.abort();
        }
    }
}

impl Open {
    /// The driver for one call. A result still paging holds the server connection, so
    /// it stops reading first, as the desktop's grids do before the session is used;
    /// its loaded rows stay.
    pub(super) fn free_driver(&mut self) -> Arc<dyn Driver> {
        if let Some(result) = self.paging.take().and_then(|id| self.results.get(&id)) {
            let result = Arc::clone(result);
            // A `query.rows` may hold it; the call waits on the connection meanwhile.
            tokio::spawn(async move { result.lock().await.stop() });
        }
        Arc::clone(&self.driver)
    }

    /// `busy` while `query.run` runs.
    pub(super) fn idle(&self) -> Result<(), RemoteError> {
        match self.run {
            Some(_) => Err(RemoteError::new(
                ErrorCode::Busy,
                "the session is running statements",
            )),
            None => Ok(()),
        }
    }
}

impl Sessions {
    fn count(&self, device: &str) -> usize {
        self.open.values().filter(|o| o.device == device).count()
    }

    /// The device's last socket closed: its grace period starts.
    pub(super) fn leave(&mut self, device: String, now: Instant) {
        self.away.insert(device, now);
    }

    /// A socket of the device authenticated: its sessions stay.
    pub(super) fn back(&mut self, device: &str) {
        self.away.remove(device);
    }

    /// Takes the sessions of devices away for `grace` or longer. Drop them outside the
    /// lock: closing a driver may wait on the network.
    pub(super) fn reap(&mut self, now: Instant, grace: Duration) -> Vec<Open> {
        let gone: Vec<String> = self
            .away
            .extract_if(|_, since| now.duration_since(*since) >= grace)
            .map(|(device, _)| device)
            .collect();
        gone.iter().flat_map(|d| self.take_device(d)).collect()
    }

    /// Takes every session of `device`, to be dropped outside the lock.
    pub(super) fn take_device(&mut self, device: &str) -> Vec<Open> {
        self.open
            .extract_if(.., |_, o| o.device == device)
            .map(|(_, o)| o)
            .collect()
    }

    /// For tests: the driver behind `session`.
    pub(super) fn driver(&self, session: u64) -> Option<Arc<dyn Driver>> {
        self.open.get(&session).map(|o| Arc::clone(&o.driver))
    }

    /// Session `id`, when it is `device`'s.
    ///
    /// # Errors
    /// `no_session` when there is none, or it is another device's.
    pub(super) fn owned(&mut self, id: u64, device: &str) -> Result<&mut Open, RemoteError> {
        self.open
            .get_mut(&id)
            .filter(|o| o.device == device)
            .ok_or_else(no_session)
    }

    /// The session of `device` that holds `view`.
    ///
    /// # Errors
    /// `no_view` when none does.
    pub(super) fn holding(&mut self, view: u64, device: &str) -> Result<&mut Open, RemoteError> {
        self.open
            .values_mut()
            .find(|o| o.device == device && o.views.contains_key(&view))
            .ok_or_else(|| RemoteError::new(ErrorCode::NoView, "no such view"))
    }

    pub(super) fn new_view(&mut self) -> u64 {
        self.next_view += 1;
        self.next_view
    }

    /// The session of `device` that holds query result `id`.
    ///
    /// # Errors
    /// `no_result` when none does.
    pub(super) fn holding_result(
        &mut self,
        id: u64,
        device: &str,
    ) -> Result<&mut Open, RemoteError> {
        self.open
            .values_mut()
            .find(|o| o.device == device && o.results.contains_key(&id))
            .ok_or_else(|| RemoteError::new(ErrorCode::NoResult, "no such query result"))
    }

    pub(super) fn new_result(&mut self) -> u64 {
        self.next_result += 1;
        self.next_result
    }

    /// A run on `session` ended.
    pub(super) fn ran(&mut self, session: u64) {
        if let Some(o) = self.open.get_mut(&session) {
            o.run = None;
        }
    }
}

/// `projects.connections`.
pub(super) fn connections(recent: &Path, params: &ProjectParams) -> Result<Value, RemoteError> {
    let project = project(recent, &params.project)?;
    let connections = project.config.connections.iter().map(wire).collect();
    to_value(ConnectionsResult { connections })
}

/// Opens the project at `path`, which must be in the recent list: the phone must not
/// make the desktop open an arbitrary folder.
pub(super) fn project(recent: &Path, path: &str) -> Result<Project, RemoteError> {
    let recent = RecentProjects::load(recent)
        .map_err(|e| RemoteError::new(ErrorCode::Internal, e.to_string()))?;
    let entry = recent
        .entries()
        .iter()
        .find(|e| e.path.to_str() == Some(path))
        .ok_or_else(|| RemoteError::new(ErrorCode::NotFound, "no such recent project"))?;
    Project::open(&entry.path).map_err(|e| RemoteError::new(ErrorCode::Internal, e.to_string()))
}

/// `session.open`: gathers the password and SSH secret as the desktop's own connect
/// does, then connects.
pub(super) async fn open(
    params: OpenParams,
    shared: &Arc<Shared>,
    device: &str,
) -> Result<Value, RemoteError> {
    let project = project(&shared.recent, &params.project)?;
    let config = project
        .config
        .connections
        .iter()
        .find(|c| c.id == params.connection)
        .cloned()
        .ok_or_else(|| RemoteError::new(ErrorCode::NotFound, "no such connection"))?;
    // Checked again when adding it; this one saves a pointless connect.
    if lock(&shared.sessions).count(device) >= MAX_SESSIONS {
        return Err(too_many());
    }
    let root = project.root().to_owned();
    let load = |entry: String| {
        let root = root.clone();
        tokio::task::spawn_blocking(move || keychain::load(&root, &entry))
    };

    let password = match params.password {
        Some(p) => p,
        None if config.keychain => match load(config.id.clone()).await {
            Ok(Ok(Some(p))) => p,
            Ok(Ok(None)) => return Err(password_required("the keychain has no password")),
            Ok(Err(e)) => return Err(password_required(format!("keychain: {e}"))),
            Err(_) => {
                return Err(RemoteError::new(
                    ErrorCode::Internal,
                    "keychain task failed",
                ));
            }
        },
        None => return Err(password_required("the desktop does not keep this password")),
    };

    // A secret not yet remembered, remembered once it worked: a wrong one from the phone
    // must not break the desktop's next connect.
    let ssh = &config.ssh;
    let mut fresh = None;
    if config.ssh_tunnel && ssh.auth != SshAuth::Agent {
        if let Some(secret) = params.ssh_secret {
            fresh = Some(secret);
        } else if ssh::secret(ssh).is_none() {
            let saved = if config.keychain {
                load(keychain::ssh_entry(&config.id))
                    .await
                    .ok()
                    .and_then(Result::ok)
                    .flatten()
            } else {
                None
            };
            let Some(saved) = saved else {
                return Err(ssh_required(ssh.auth));
            };
            fresh = Some(saved);
        }
    }

    let failed = |e: driver::DriverError| RemoteError::new(ErrorCode::ConnectFailed, e.to_string());
    let driver = driver::connect_with(&config, &password, fresh.as_deref())
        .await
        .map_err(failed)?;
    if let Some(secret) = fresh {
        ssh::remember(ssh, secret);
    }
    // As the desktop's `TxMode::default_for`: Production starts Manual, others as set.
    let transactions = driver.capabilities().transactions;
    let manual = transactions
        && (config.environment == Environment::Production
            || shared.settings().tx_mode == TxDefault::Manual);
    if transactions {
        driver.set_auto_commit(!manual).await.map_err(failed)?;
    }
    // PostgreSQL decides the session's schema from its search_path.
    let schema = match driver.current_schema().await {
        Ok(Some(s)) => Some(s),
        _ => default_schema(&config),
    };
    let link = driver.link();
    // Held to the insert, so a revoke, which closes the device's sessions under this
    // lock, either sees the new session or comes first and is seen here.
    let devices = lock(&shared.devices);
    if !devices.list().iter().any(|d| d.id == device) {
        drop(devices);
        drop(driver);
        return Err(RemoteError::new(
            ErrorCode::Unauthorized,
            "this device was unpaired",
        ));
    }
    let mut sessions = lock(&shared.sessions);
    if sessions.count(device) >= MAX_SESSIONS {
        return Err(too_many());
    }
    sessions.next += 1;
    let id = sessions.next;
    let info = Session {
        session: id,
        project: params.project,
        connection: config.id,
        name: config.name,
        engine: config.engine,
        server_version: driver.server_version().to_owned(),
        read_only: config.read_only,
        environment: config.environment,
        capabilities: driver.capabilities(),
        manual,
        schema,
    };
    // Spawned under the lock, so the handle is stored before the session can close.
    let follow = link.map(|link| {
        tokio::spawn(follow(shared.clone(), id, device.to_owned(), link)).abort_handle()
    });
    sessions.open.insert(
        id,
        Open {
            device: device.to_owned(),
            info: info.clone(),
            driver,
            hidden: config.hidden_schemas,
            views: BTreeMap::new(),
            search: Arc::default(),
            root,
            results: BTreeMap::new(),
            paging: None,
            run: None,
            follow,
            catalog: Catalog::default(),
            held: HashMap::new(),
        },
    );
    to_value(info)
}

/// `session.list`: the calling device's sessions.
pub(super) fn list(shared: &Shared, device: &str) -> Result<Value, RemoteError> {
    let sessions = lock(&shared.sessions)
        .open
        .values()
        .filter(|o| o.device == device)
        .map(|o| o.info.clone())
        .collect();
    to_value(SessionsResult { sessions })
}

/// `session.close`.
pub(super) fn close(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let closed = {
        let mut sessions = lock(&shared.sessions);
        match sessions.open.get(&params.session) {
            Some(o) if o.device == device => sessions.open.remove(&params.session),
            _ => None,
        }
    };
    if closed.is_none() {
        return Err(no_session());
    }
    to_value(Empty {})
}

/// `session.use`: switches the schema as the desktop's schema menu does.
pub(super) async fn use_schema(
    params: UseParams,
    shared: &Shared,
    device: &str,
) -> Result<Value, RemoteError> {
    let (driver, engine) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        open.idle()?;
        (open.free_driver(), open.info.engine)
    };
    let sql = switch_sql(engine, &params.schema)
        .ok_or_else(|| bad_params("Redis databases are named db0, db1 and so on"))?;
    driver
        .execute(&sql)
        .await
        .map_err(driver_error)?
        .collect()
        .await
        .map_err(driver_error)?;
    let mut sessions = lock(&shared.sessions);
    let open = sessions.owned(params.session, device)?;
    open.info.schema = Some(params.schema);
    open.catalog = Catalog::default();
    to_value(open.info.clone())
}

/// Sends each change of a session's link to every live socket of its device.
async fn follow(
    shared: Arc<Shared>,
    session: u64,
    device: String,
    mut link: watch::Receiver<Link>,
) {
    while link.changed().await.is_ok() {
        let (state, message) = match &*link.borrow_and_update() {
            Link::Up => (LinkState::Up, None),
            Link::Reconnecting => (LinkState::Reconnecting, None),
            Link::Lost(why) => (LinkState::Lost, Some(why.clone())),
        };
        let event = Event {
            event: "link".into(),
            params: serde_json::to_value(LinkEvent {
                session,
                state,
                message,
            })
            .expect("a link event is plain JSON"),
        };
        let writers: Vec<_> = lock(&shared.sockets)
            .live
            .values()
            .filter(|s| s.device.as_deref() == Some(&device))
            .map(|s| s.tx.clone())
            .collect();
        for tx in writers {
            send(&tx, &event).await;
        }
    }
}

/// The saved connection as the phone sees it.
pub(super) fn wire(c: &ConnectionConfig) -> Connection {
    Connection {
        id: c.id.clone(),
        name: c.name.clone(),
        engine: c.engine,
        address: c.address(),
        environment: c.environment,
        color: c.color.clone(),
        read_only: c.read_only,
        keychain: c.keychain,
        ssh_tunnel: c.ssh_tunnel,
    }
}

pub(super) fn ssh_required(auth: SshAuth) -> RemoteError {
    RemoteError::new(
        ErrorCode::SshSecretRequired,
        match auth {
            SshAuth::Password => "the SSH password is needed",
            _ => "the key passphrase is needed (empty for none)",
        },
    )
}

fn no_session() -> RemoteError {
    RemoteError::new(ErrorCode::NoSession, "no such session")
}

fn password_required(message: impl Into<String>) -> RemoteError {
    RemoteError::new(ErrorCode::PasswordRequired, message)
}

fn too_many() -> RemoteError {
    RemoteError::new(
        ErrorCode::TooManySessions,
        format!("a device keeps at most {MAX_SESSIONS} sessions open"),
    )
}
