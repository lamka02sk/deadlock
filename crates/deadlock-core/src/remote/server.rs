//! The TCP server: one task per socket reading lines, one writer task per socket, one
//! task per authenticated request.

use std::collections::{HashMap, HashSet};
use std::io;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use serde_json::Value;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{Semaphore, mpsc};
use tokio::task::{AbortHandle, JoinSet};

use super::pairing::{Device, Devices, Pairing, clean_name};
use super::protocol::{
    Empty, ErrorCode, HelloParams, HelloResult, MAX_LINE, Outcome, PROTOCOL, PairParams,
    PairResult, Project, ProjectsResult, RemoteError, Request, Response,
};
use super::sessions::{self, Sessions};
use super::{
    completion, connections, edits, files, history, objects, queries, structure, tree, tx, views,
};
use crate::driver::{Driver, DriverError};
use crate::recent::RecentProjects;
use crate::settings::Settings;

/// More authenticated sockets than any one person's phones need.
const MAX_SOCKETS: usize = 16;
/// Sockets still to `pair` or `hello`, counted apart so strangers cannot use up the
/// room a phone needs.
const MAX_UNAUTHENTICATED: usize = 4;
/// Calls one socket runs at once; past that the socket is not read until one ends, so
/// a phone that never reads its answers cannot pile them up, nor take every blocking
/// thread.
const MAX_CALLS: usize = 8;
/// How long a new socket has to `pair` or `hello`.
const AUTH_TIME: Duration = Duration::from_secs(10);
/// Lines queued for a socket's writer before its senders wait.
const QUEUE: usize = 64;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Config {
    /// The one address to listen on (the VPN's). Unspecified (`0.0.0.0`, `::`) is refused.
    pub address: IpAddr,
    /// 0 picks a free port.
    pub port: u16,
    /// `devices.json`.
    pub devices: PathBuf,
    /// The [`RecentProjects`] file.
    pub recent: PathBuf,
    /// `settings.toml`, read for the transaction mode, the dangerous-statement prompt and
    /// whether to keep history.
    pub settings: PathBuf,
    /// The [`crate::history::History`] file statements run from the phone go to.
    pub history: PathBuf,
    /// How long a device's sessions outlive its last socket.
    pub session_grace: Duration,
}

/// A change a phone made that the desktop app shows: it reloads that part from disk.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Notice {
    /// The project at this root (canonical) has a new connection in `project.toml`.
    ProjectChanged(PathBuf),
    /// `settings.toml` has new safety settings.
    SettingsChanged,
}

/// A running server. Dropping it stops the listener and closes every socket.
///
/// The methods other than [`Server::start`] need no tokio context, so the UI thread can
/// call them.
#[derive(Debug)]
pub struct Server {
    address: SocketAddr,
    shared: Arc<Shared>,
    accept: AbortHandle,
    reaper: AbortHandle,
    /// Until the owner takes it.
    notices: Mutex<Option<mpsc::UnboundedReceiver<Notice>>>,
}

/// What every socket's tasks see. Lock order: `devices`, then `sockets`, then
/// `sessions`; `pairing` alone.
#[derive(Debug)]
pub(super) struct Shared {
    pub(super) recent: PathBuf,
    settings: PathBuf,
    pub(super) history: PathBuf,
    /// Folders made from a phone, listed while still empty as the desktop lists its own.
    pub(super) made: Mutex<HashSet<PathBuf>>,
    pairing: Mutex<Pairing>,
    pub(super) devices: Mutex<Devices>,
    pub(super) sockets: Mutex<Sockets>,
    pub(super) sessions: Mutex<Sessions>,
    notices: mpsc::UnboundedSender<Notice>,
}

impl Shared {
    /// Read when needed, so a change on the desktop applies to the next call; a missing
    /// or broken file gives the defaults.
    pub(super) fn settings(&self) -> Settings {
        Settings::load(&self.settings).unwrap_or_default()
    }

    pub(super) fn settings_file(&self) -> PathBuf {
        self.settings.clone()
    }

    /// Tells the owner; a closed receiver means nobody is showing anything.
    pub(super) fn notify(&self, notice: Notice) {
        let _ = self.notices.send(notice);
    }
}

#[derive(Debug, Default)]
pub(super) struct Sockets {
    next: u64,
    pub(super) live: HashMap<u64, Socket>,
    /// Set when the server is dropped, so a socket accepted meanwhile is refused.
    stopped: bool,
}

#[derive(Debug)]
pub(super) struct Socket {
    /// The device it authenticated as.
    pub(super) device: Option<String>,
    /// The socket's writer, for events.
    pub(super) tx: mpsc::Sender<Vec<u8>>,
    task: AbortHandle,
}

impl Server {
    /// Binds `config.address` and starts accepting phones. Must run inside tokio.
    ///
    /// # Errors
    /// Fails when the address is unspecified, `devices.json` cannot be read, or the
    /// address cannot be bound.
    pub async fn start(config: Config) -> io::Result<Self> {
        if config.address.is_unspecified() {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "listening on every address is refused: choose the VPN's address",
            ));
        }
        let devices = Devices::load(&config.devices).map_err(io::Error::other)?;
        let listener = TcpListener::bind((config.address, config.port)).await?;
        let address = listener.local_addr()?;
        let (notices, notices_rx) = mpsc::unbounded_channel();
        let shared = Arc::new(Shared {
            recent: config.recent,
            settings: config.settings,
            history: config.history,
            made: Mutex::default(),
            pairing: Mutex::default(),
            devices: Mutex::new(devices),
            sockets: Mutex::default(),
            sessions: Mutex::default(),
            notices,
        });
        let accept = tokio::spawn(accept(listener, shared.clone())).abort_handle();
        let reaper = tokio::spawn(reap(shared.clone(), config.session_grace)).abort_handle();
        Ok(Self {
            address,
            shared,
            accept,
            reaper,
            notices: Mutex::new(Some(notices_rx)),
        })
    }

    /// The bound address, with the port chosen when [`Config::port`] was 0.
    pub fn local_addr(&self) -> SocketAddr {
        self.address
    }

    /// Opens pairing and returns the code to show.
    pub fn begin_pairing(&self) -> String {
        lock(&self.shared.pairing).open(Instant::now())
    }

    /// What phones change, for the owner to show; the first call takes it, later ones
    /// get `None`. It ends once the server is dropped. Awaiting it needs no tokio
    /// context.
    pub fn notices(&self) -> Option<mpsc::UnboundedReceiver<Notice>> {
        lock(&self.notices).take()
    }

    pub fn devices(&self) -> Vec<Device> {
        lock(&self.shared.devices).list().to_vec()
    }

    /// Forgets device `id` and closes its live sockets and its sessions; false when
    /// there is none.
    ///
    /// # Errors
    /// Fails when `devices.json` cannot be written. The device is forgotten and its
    /// sockets and sessions closed all the same.
    pub fn revoke(&self, id: &str) -> crate::Result<bool> {
        let mut devices = lock(&self.shared.devices);
        if !devices.revoke(id) {
            return Ok(false);
        }
        let tasks: Vec<_> = lock(&self.shared.sockets)
            .live
            .values()
            .filter(|s| s.device.as_deref() == Some(id))
            .map(|s| s.task.clone())
            .collect();
        // Aborted outside the sockets lock, which a dropped socket task takes.
        for task in tasks {
            task.abort();
        }
        let closed = lock(&self.shared.sessions).take_device(id);
        let saved = devices.save();
        drop(devices);
        // Closed outside every lock: a driver may wait on the network.
        drop(closed);
        saved?;
        Ok(true)
    }

    /// For tests: the driver behind `session`. While it is held, closing the session
    /// cannot close its server connection.
    #[doc(hidden)]
    pub fn session_driver(&self, session: u64) -> Option<Arc<dyn Driver>> {
        lock(&self.shared.sessions).driver(session)
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        self.accept.abort();
        self.reaper.abort();
        let tasks: Vec<_> = {
            let mut sockets = lock(&self.shared.sockets);
            sockets.stopped = true;
            sockets.live.drain().map(|(_, s)| s.task).collect()
        };
        for task in tasks {
            task.abort();
        }
        let closed = std::mem::take(&mut *lock(&self.shared.sessions));
        drop(closed);
    }
}

/// Closes the sessions of devices away longer than `grace`.
async fn reap(shared: Arc<Shared>, grace: Duration) {
    // A few looks per grace period, so a session closes soon after it runs out.
    let tick = (grace / 4).clamp(Duration::from_millis(10), Duration::from_secs(1));
    loop {
        tokio::time::sleep(tick).await;
        let closed = lock(&shared.sessions).reap(Instant::now(), grace);
        drop(closed);
    }
}

async fn accept(listener: TcpListener, shared: Arc<Shared>) {
    loop {
        let stream = match listener.accept().await {
            Ok((stream, _)) => stream,
            Err(_) => {
                // Out of file descriptors, say: wait instead of spinning.
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            }
        };
        let mut sockets = lock(&shared.sockets);
        let authenticated = sockets.live.values().filter(|s| s.device.is_some()).count();
        let waiting = sockets.live.len() - authenticated;
        if sockets.stopped || authenticated >= MAX_SOCKETS || waiting >= MAX_UNAUTHENTICATED {
            continue;
        }
        let id = sockets.next;
        sockets.next += 1;
        let (tx, rx) = mpsc::channel(QUEUE);
        // Spawned under the lock, so the task cannot end before it is listed.
        let task = tokio::spawn(serve(stream, shared.clone(), id, tx.clone(), rx)).abort_handle();
        sockets.live.insert(
            id,
            Socket {
                device: None,
                tx,
                task,
            },
        );
    }
}

/// Takes a socket off the live list however its task ends, aborted included, and
/// starts its device's grace period when it was the device's last socket.
struct Gone {
    shared: Arc<Shared>,
    socket: u64,
}

impl Drop for Gone {
    fn drop(&mut self) {
        let mut sockets = lock(&self.shared.sockets);
        let Some(Socket {
            device: Some(device),
            ..
        }) = sockets.live.remove(&self.socket)
        else {
            return;
        };
        if !sockets
            .live
            .values()
            .any(|s| s.device.as_ref() == Some(&device))
        {
            lock(&self.shared.sessions).leave(device, Instant::now());
        }
    }
}

async fn serve(
    stream: TcpStream,
    shared: Arc<Shared>,
    socket: u64,
    tx: mpsc::Sender<Vec<u8>>,
    rx: mpsc::Receiver<Vec<u8>>,
) {
    let gone = Gone {
        shared: shared.clone(),
        socket,
    };
    // Answers are small lines; Nagle would hold each one back.
    let _ = stream.set_nodelay(true);
    let (read, write) = stream.into_split();
    let mut reader = BufReader::new(read);
    let mut line = Vec::new();
    // In JoinSets, so aborting this task aborts them too.
    let mut writer = JoinSet::new();
    writer.spawn(write_lines(write, rx));
    let mut calls = JoinSet::new();

    let authed = tokio::time::timeout(
        AUTH_TIME,
        authenticate(&mut reader, &mut line, &tx, &shared, socket),
    )
    .await;
    if let Ok(Some(device)) = authed {
        let device: Arc<str> = device.into();
        let running = Arc::new(Semaphore::new(MAX_CALLS));
        loop {
            let Ok(permit) = Arc::clone(&running).acquire_owned().await else {
                break;
            };
            match next_call(&mut reader, &mut line).await {
                Ok((id, Ok(request))) => {
                    let (shared, tx, device) = (shared.clone(), tx.clone(), device.clone());
                    calls.spawn(async move {
                        let outcome = call(request, &shared, &device).await;
                        answer(&tx, id, outcome).await;
                        drop(permit);
                    });
                    while calls.try_join_next().is_some() {}
                }
                Ok((id, Err(e))) => answer(&tx, id, Err(e)).await,
                Err(last) => {
                    if let Some(last) = last {
                        send(&tx, &last).await;
                    }
                    break;
                }
            }
        }
    }
    // The socket is closing: drop unanswered calls, then let the writer flush. Off the
    // live list first, since the sender kept there would keep the writer waiting.
    calls.shutdown().await;
    drop(gone);
    drop(tx);
    while writer.join_next().await.is_some() {}
}

/// Reads calls until one authenticates the socket, and returns the device; `None` when
/// the socket must close instead.
async fn authenticate(
    reader: &mut BufReader<OwnedReadHalf>,
    line: &mut Vec<u8>,
    tx: &mpsc::Sender<Vec<u8>>,
    shared: &Shared,
    socket: u64,
) -> Option<String> {
    loop {
        let (id, request) = match next_call(reader, line).await {
            Ok(call) => call,
            Err(last) => {
                if let Some(last) = last {
                    send(tx, &last).await;
                }
                return None;
            }
        };
        let outcome = match request {
            Ok(Request::Pair(params)) => pair(params, shared, socket),
            Ok(Request::Hello(params)) => hello(&params, shared, socket),
            Err(e) if e.code == ErrorCode::BadParams => Err(e),
            _ => Err(RemoteError::new(
                ErrorCode::Unauthorized,
                "pair or hello first",
            )),
        };
        let close = matches!(
            &outcome,
            Err(e) if matches!(e.code, ErrorCode::Unauthorized | ErrorCode::Protocol)
        );
        let (device, outcome) = match outcome {
            Ok((device, result)) => (Some(device), Ok(result)),
            Err(e) => (None, Err(e)),
        };
        send(tx, &reply(Some(id), outcome)).await;
        if device.is_some() || close {
            return device;
        }
    }
}

/// The one place methods are answered once the socket is authenticated as `device`.
async fn call(request: Request, shared: &Arc<Shared>, device: &str) -> Result<Value, RemoteError> {
    match request {
        Request::Pair(_) | Request::Hello(_) => Err(RemoteError::new(
            ErrorCode::BadRequest,
            "this socket is already authenticated",
        )),
        Request::Ping => to_value(Empty {}),
        Request::ProjectsList => projects(&shared.recent),
        Request::ProjectsConnections(params) => sessions::connections(&shared.recent, &params),
        Request::SessionOpen(params) => sessions::open(params, shared, device).await,
        Request::SessionList => sessions::list(shared, device),
        Request::SessionClose(params) => sessions::close(&params, shared, device),
        Request::TreeChildren(params) => tree::children(params, shared, device).await,
        Request::TreeSearch(params) => tree::search(&params, shared, device).await,
        Request::TreeDefinition(params) => tree::definition(&params, shared, device).await,
        Request::TableOpen(params) => views::open(params, shared, device).await,
        Request::TableQuery(params) => views::query(params, shared, device).await,
        Request::TableRows(params) => views::rows(&params, shared, device).await,
        Request::TableCount(params) => views::count(&params, shared, device).await,
        Request::TableCell(params) => views::cell(&params, shared, device).await,
        Request::TableClose(params) => views::close(&params, shared, device),
        Request::TableSet(params) => edits::set(&params, shared, device).await,
        Request::TableAdd(params) => edits::add(&params, shared, device).await,
        Request::TableDelete(params) => edits::delete(&params, shared, device).await,
        Request::TableRevert(params) => edits::revert(&params, shared, device).await,
        Request::TableUndo(params) => edits::undo(&params, shared, device).await,
        Request::TableDiscard(params) => edits::discard(&params, shared, device).await,
        Request::TablePreview(params) => edits::preview(&params, shared, device).await,
        Request::TableApply(params) => edits::apply(&params, shared, device).await,
        Request::QueryRun(params) => queries::run(params, shared, device).await,
        Request::QueryRows(params) => queries::rows(&params, shared, device).await,
        Request::QueryCell(params) => queries::cell(&params, shared, device).await,
        Request::QueryClose(params) => queries::close(&params, shared, device),
        Request::QueryCancel(params) => queries::cancel(&params, shared, device).await,
        Request::QuerySplit(params) => queries::split(&params, shared, device),
        Request::TxMode(params) => tx::mode(&params, shared, device).await,
        Request::TxCommit(params) => tx::end(&params, true, shared, device).await,
        Request::TxRollback(params) => tx::end(&params, false, shared, device).await,
        Request::TxState(params) => tx::state(&params, shared, device).await,
        Request::SessionUse(params) => sessions::use_schema(params, shared, device).await,
        Request::FilesList(params) => files::list(&params, shared).await,
        Request::FilesRead(params) => files::read(params, shared).await,
        Request::FilesWrite(params) => files::write(params, shared).await,
        Request::FilesCreate(params) => files::create(params, shared).await,
        Request::FilesRename(params) => files::rename(params, shared).await,
        Request::FilesDelete(params) => files::delete(params, shared).await,
        Request::ConsoleRead(params) => files::console_read(params, shared).await,
        Request::ConsoleWrite(params) => files::console_write(params, shared).await,
        Request::HistoryPage(params) => history::page(params, shared).await,
        Request::HistoryClear(params) => history::clear(params, shared).await,
        Request::Format(params) => history::format(&params, shared),
        Request::SettingsGet => history::settings(shared),
        Request::Complete(params) => completion::complete(params, shared, device),
        Request::CompleteRefresh(params) => completion::refresh(&params, shared, device),
        Request::Words(params) => completion::words(params),
        Request::StructureGet(params) => structure::get(&params, shared, device).await,
        Request::StructureLists(params) => structure::lists(&params, shared, device).await,
        Request::StructurePreview(params) => structure::preview(&params, shared, device).await,
        Request::StructureApply(params) => structure::apply(&params, shared, device).await,
        Request::ObjectKinds(params) => objects::kinds(&params, shared, device),
        Request::ObjectGet(params) => objects::get(&params, shared, device).await,
        Request::ObjectTemplate(params) => objects::template(&params, shared, device),
        Request::ObjectPlan(params) => objects::plan(&params, shared, device).await,
        Request::ObjectApply(params) => objects::apply(&params, shared, device).await,
        Request::ConnectionDefaults(params) => connections::defaults(&params),
        Request::ConnectionTest(params) => connections::test(params, shared).await,
        Request::ConnectionCreate(params) => connections::create(params, shared).await,
        Request::SettingsSet(params) => history::set_settings(params, shared).await,
    }
}

/// Pairs a new device; its id and the answer.
fn pair(params: PairParams, shared: &Shared, socket: u64) -> Result<(String, Value), RemoteError> {
    // Checked first, so a bad name does not use up a try.
    let name = clean_name(&params.device)
        .map_err(|code| RemoteError::new(code, "the device name is empty"))?;
    lock(&shared.pairing)
        .try_code(&params.code, Instant::now())
        .map_err(|code| {
            let message = match code {
                ErrorCode::BadCode => "wrong pairing code",
                _ => "pairing is not open on the desktop",
            };
            RemoteError::new(code, message)
        })?;
    let mut devices = lock(&shared.devices);
    let (device, token) = devices.add(name);
    if let Err(e) = devices.save() {
        devices.revoke(&device.id);
        return Err(RemoteError::new(ErrorCode::Internal, e.to_string()));
    }
    mark(shared, socket, &device.id);
    let result = to_value(PairResult {
        protocol: PROTOCOL,
        token,
        device_id: device.id.clone(),
    })?;
    Ok((device.id, result))
}

/// Authenticates a paired device; its id and the answer.
fn hello(
    params: &HelloParams,
    shared: &Shared,
    socket: u64,
) -> Result<(String, Value), RemoteError> {
    if params.protocol != PROTOCOL {
        return Err(RemoteError::new(
            ErrorCode::Protocol,
            format!("this desktop speaks protocol {PROTOCOL}"),
        ));
    }
    // Held while marking, so a revoke cannot slip in between.
    let devices = lock(&shared.devices);
    let device = devices
        .verify(&params.token)
        .ok_or_else(|| RemoteError::new(ErrorCode::Unauthorized, "unknown token"))?;
    mark(shared, socket, &device.id);
    let id = device.id.clone();
    drop(devices);
    let result = to_value(HelloResult {
        protocol: PROTOCOL,
        server: format!("Deadlock {}", env!("CARGO_PKG_VERSION")),
    })?;
    Ok((id, result))
}

/// Records which device a socket belongs to, so revoking the device closes it, and
/// ends the device's grace period.
fn mark(shared: &Shared, socket: u64, device: &str) {
    let mut sockets = lock(&shared.sockets);
    if let Some(s) = sockets.live.get_mut(&socket) {
        s.device = Some(device.to_owned());
        lock(&shared.sessions).back(device);
    }
}

fn projects(file: &Path) -> Result<Value, RemoteError> {
    let recent = RecentProjects::load(file)
        .map_err(|e| RemoteError::new(ErrorCode::Internal, e.to_string()))?;
    let projects = recent
        .entries()
        .iter()
        // A path that is not UTF-8 cannot travel as a JSON string.
        .filter_map(|e| {
            Some(Project {
                path: e.path.to_str()?.to_owned(),
                name: e.label(),
                color: e.color.clone(),
            })
        })
        .collect();
    to_value(ProjectsResult { projects })
}

enum Read {
    Line,
    TooLong,
    Closed,
}

/// Reads one line into `line` without its `\n`, never buffering more than [`MAX_LINE`].
async fn read_line(reader: &mut BufReader<OwnedReadHalf>, line: &mut Vec<u8>) -> Read {
    line.clear();
    let limit = MAX_LINE as u64 + 1;
    match (&mut *reader).take(limit).read_until(b'\n', line).await {
        Ok(_) if line.last() == Some(&b'\n') => {
            line.pop();
            Read::Line
        }
        Ok(_) if line.len() > MAX_LINE => Read::TooLong,
        // The peer left, possibly inside a line.
        _ => Read::Closed,
    }
}

/// The next call: its id, then the typed request or why it is not one. `Err` means
/// close, after sending the answer if there is one.
async fn next_call(
    reader: &mut BufReader<OwnedReadHalf>,
    line: &mut Vec<u8>,
) -> Result<(u64, Result<Request, RemoteError>), Option<Response>> {
    match read_line(reader, line).await {
        Read::Line => parse(line).map_err(Some),
        Read::TooLong => Err(Some(bad_request(None, "the line is over 1 MiB"))),
        Read::Closed => Err(None),
    }
}

/// Parses in two steps, so an unknown method or bad params can still carry the id.
fn parse(line: &[u8]) -> Result<(u64, Result<Request, RemoteError>), Response> {
    let value: Value = serde_json::from_slice(line)
        .map_err(|e| bad_request(None, format!("the line is not JSON: {e}")))?;
    let id = value
        .get("id")
        .and_then(Value::as_u64)
        .ok_or_else(|| bad_request(None, "the request has no numeric id"))?;
    let request = match value.get("method").and_then(Value::as_str) {
        None => return Err(bad_request(Some(id), "the request has no method")),
        Some(method) if !Request::METHODS.contains(&method) => Err(RemoteError::new(
            ErrorCode::UnknownMethod,
            format!("no method {method}"),
        )),
        Some(_) => Request::deserialize(&value)
            .map_err(|e| RemoteError::new(ErrorCode::BadParams, e.to_string())),
    };
    Ok((id, request))
}

fn bad_request(id: Option<u64>, message: impl Into<String>) -> Response {
    reply(id, Err(RemoteError::new(ErrorCode::BadRequest, message)))
}

fn reply(id: Option<u64>, outcome: Result<Value, RemoteError>) -> Response {
    Response {
        id,
        outcome: match outcome {
            Ok(result) => Outcome::Result(result),
            Err(error) => Outcome::Error(error),
        },
    }
}

pub(super) fn to_value(result: impl Serialize) -> Result<Value, RemoteError> {
    serde_json::to_value(result).map_err(|e| RemoteError::new(ErrorCode::Internal, e.to_string()))
}

/// A driver's refusal: `unsupported` for what the engine lacks, `not_found` for a
/// missing object, else `bad_sql` with the database's text.
pub(super) fn driver_error(e: DriverError) -> RemoteError {
    let code = match e {
        DriverError::Unsupported(_) => ErrorCode::Unsupported,
        DriverError::NotFound(_) => ErrorCode::NotFound,
        _ => ErrorCode::BadSql,
    };
    RemoteError::new(code, e.to_string())
}

/// Queues a response or event line for the writer. A gone writer means the socket is
/// closing anyway.
pub(super) async fn send(tx: &mpsc::Sender<Vec<u8>>, message: &impl Serialize) {
    let _ = tx.send(line(message)).await;
}

fn line(message: &impl Serialize) -> Vec<u8> {
    let mut line = serde_json::to_vec(message).expect("a message is plain JSON");
    line.push(b'\n');
    line
}

/// Queues the answer to call `id`. One longer than [`MAX_LINE`] goes as `too_large`
/// instead: the phone closes a socket that sends it a longer line.
async fn answer(tx: &mpsc::Sender<Vec<u8>>, id: u64, outcome: Result<Value, RemoteError>) {
    let mut out = line(&reply(Some(id), outcome));
    if out.len() > MAX_LINE + 1 {
        let too_large = RemoteError::new(ErrorCode::TooLarge, "the answer is over 1 MiB");
        out = line(&reply(Some(id), Err(too_large)));
    }
    let _ = tx.send(out).await;
}

/// The only writer of a socket, so lines never interleave.
async fn write_lines(mut write: OwnedWriteHalf, mut lines: mpsc::Receiver<Vec<u8>>) {
    while let Some(line) = lines.recv().await {
        if write.write_all(&line).await.is_err() {
            return;
        }
    }
}

/// A panic in one task must not take every later call down with it.
pub(super) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}
