//! The phone server against an in-process client over `127.0.0.1`, and the golden
//! messages in `tests/fixtures/remote/` that the Kotlin client parses too.
//! `DEADLOCK_BLESS=1` rewrites the golden files.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use deadlock_core::complete::{Item, ItemKind};
use deadlock_core::connection::{ConnectionConfig, Encryption, Engine, Environment};
use deadlock_core::driver::{
    Capabilities, Column as ResultColumn, Driver, NodeKind, ObjectNode, Value, connect,
};
use deadlock_core::edit::TableRef;
use deadlock_core::edit::{Change, ChangeKind, RowId};
use deadlock_core::history::{Entry as HistoryEntry, Filter, History, Outcome as HistoryOutcome};
use deadlock_core::objects::{
    self as objects, ApplyOutcome, ChangePlan, FinalState, Flavor, ObjectDefinition, ObjectError,
    ObjectKind, ObjectRef, Param, ParamMode, Properties, StepKind, StepResult, StepStatus,
    TriggerEvent, ViewProps,
};
use deadlock_core::recent::RecentProjects;
use deadlock_core::remote::{
    ActionParams, ListsResult, StructureAction, StructureApplied, StructureParams,
    StructurePreview, StructureResult,
};
use deadlock_core::remote::{
    ApplyParams, Call, CellParams, CellResult, ChildrenParams, ChildrenResult, Column,
    CompleteParams, CompleteResult, Config, Confirm, Connection, ConnectionsResult, ConsoleParams,
    ConsoleWriteParams, CountResult, CreateParams, DefinitionParams, DefinitionResult,
    DeleteParams, Empty, ErrorCode, Event, FileEntry, FileParams, FilesResult, FormatParams,
    FormatResult, HelloParams, HelloResult, HistoryParams, HistoryResult, LinkEvent, LinkState,
    MAX_LINE, ModifiedResult, OpenParams, Outcome, PROTOCOL, PairParams, PairResult, Pending,
    PendingCell, PendingRow, PreviewResult, Project, ProjectParams, ProjectsResult, QueryParams,
    RemoteError, RenameParams, Request, Response, ResultCellParams, ResultParams, ResultRowsParams,
    ResultSet, RowParams, Rows, RowsParams, Run, RunParams, SearchParams, SearchResult, Server,
    Session, SessionParams, SessionsResult, SetParams, SettingsResult, SplitParams, SplitResult,
    Statement, TableParams, TextResult, Tx, TxModeParams, UseParams, View, ViewParams, WordsParams,
    WordsResult, WriteParams,
};
use deadlock_core::remote::{
    ChangeParams, KindInfo, KindsResult, ObjectApplied, ObjectChange, ObjectParams, Plan,
    TemplateParams,
};
use deadlock_core::remote::{
    Created, DefaultsParams, NewConnectionParams, Notice, SettingsSetParams, TestResult,
};
use deadlock_core::search::{Group, Hit};
use deadlock_core::settings::{Indent, KeywordCase, Settings, TxDefault};
use deadlock_core::ssh::{self, SshAuth, SshConfig};
use deadlock_core::structure::{
    Check, ForeignKey, Generated, Index, IndexKind, IndexPart, NewColumn, NewForeignKey, NewIndex,
    NewTable, Position, StructureColumn, TableFacts, TableStructure,
};
use serde::Serialize;
use serde::de::DeserializeOwned;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};

const WAIT: Duration = Duration::from_secs(5);

struct Client {
    reader: BufReader<OwnedReadHalf>,
    writer: OwnedWriteHalf,
    next: u64,
}

impl Client {
    async fn connect(server: &Server) -> Self {
        let (read, writer) = TcpStream::connect(server.local_addr())
            .await
            .unwrap()
            .into_split();
        Self {
            reader: BufReader::new(read),
            writer,
            next: 1,
        }
    }

    async fn write(&mut self, bytes: &[u8]) {
        self.writer.write_all(bytes).await.unwrap();
    }

    async fn send(&mut self, request: Request) -> u64 {
        let id = self.next;
        self.next += 1;
        let mut line = serde_json::to_vec(&Call { id, request }).unwrap();
        line.push(b'\n');
        self.write(&line).await;
        id
    }

    /// The next answer, or `None` once the server closed the socket.
    async fn recv(&mut self) -> Option<Response> {
        let mut line = String::new();
        let read = tokio::time::timeout(WAIT, self.reader.read_line(&mut line))
            .await
            .expect("the server answers or closes in time");
        match read {
            Ok(0) | Err(_) => None,
            Ok(_) => Some(serde_json::from_str(&line).unwrap()),
        }
    }

    async fn call(&mut self, request: Request) -> Outcome {
        let id = self.send(request).await;
        let response = self.recv().await.expect("an answer");
        assert_eq!(response.id, Some(id));
        response.outcome
    }

    async fn pair(&mut self, code: &str) -> PairResult {
        result(self.call(pair_request(code)).await)
    }

    async fn hello(&mut self, token: &str) -> Outcome {
        self.call(Request::Hello(HelloParams {
            protocol: PROTOCOL,
            token: token.into(),
        }))
        .await
    }
}

fn pair_request(code: &str) -> Request {
    Request::Pair(PairParams {
        code: code.into(),
        device: "Pixel 9".into(),
    })
}

fn result<T: DeserializeOwned>(outcome: Outcome) -> T {
    match outcome {
        Outcome::Result(value) => serde_json::from_value(value).unwrap(),
        Outcome::Error(e) => panic!("expected a result, got {e:?}"),
    }
}

fn error(outcome: Outcome) -> ErrorCode {
    match outcome {
        Outcome::Error(e) => e.code,
        Outcome::Result(value) => panic!("expected an error, got {value}"),
    }
}

fn config(dir: &Path) -> Config {
    Config {
        address: IpAddr::V4(Ipv4Addr::LOCALHOST),
        port: 0,
        devices: dir.join("deadlock").join("devices.json"),
        recent: dir.join("recent.json"),
        settings: dir.join("settings.toml"),
        history: dir.join("history.sqlite3"),
        session_grace: Duration::from_secs(60),
    }
}

/// A server and a client authenticated through pairing, with the device's token.
async fn paired(dir: &Path) -> (Server, Client, PairResult) {
    let server = Server::start(config(dir)).await.unwrap();
    let mut client = Client::connect(&server).await;
    let paired = client.pair(&server.begin_pairing()).await;
    (server, client, paired)
}

#[tokio::test]
async fn pairing_then_projects_list_returns_the_recent_projects() {
    let dir = tempfile::tempdir().unwrap();
    let (shop, notes) = (dir.path().join("shop"), dir.path().join("notes"));
    std::fs::create_dir(&shop).unwrap();
    std::fs::create_dir(&notes).unwrap();
    let mut recent = RecentProjects::default();
    recent.touch(&notes, 1);
    recent.touch(&shop, 2);
    recent.set_look(&shop, Some("Shop".into()), Some("#e5484d".into()));
    recent.save(&config(dir.path()).recent).unwrap();

    let (_server, mut client, paired) = paired(dir.path()).await;
    assert_eq!(paired.protocol, PROTOCOL);
    assert_eq!((paired.token.len(), paired.device_id.len()), (64, 16));

    let list: ProjectsResult = result(client.call(Request::ProjectsList).await);
    let path = |p: &Path| {
        std::fs::canonicalize(p)
            .unwrap()
            .to_str()
            .unwrap()
            .to_owned()
    };
    assert_eq!(
        list.projects,
        [
            Project {
                path: path(&shop),
                name: "Shop".into(),
                color: Some("#e5484d".into()),
            },
            Project {
                path: path(&notes),
                name: "notes".into(),
                color: None,
            },
        ]
    );
}

#[tokio::test]
async fn hello_with_the_token_reconnects_and_a_wrong_token_closes() {
    let dir = tempfile::tempdir().unwrap();
    let (server, client, paired) = paired(dir.path()).await;
    drop(client);

    let mut client = Client::connect(&server).await;
    let hello: HelloResult = result(client.hello(&paired.token).await);
    assert_eq!(hello.protocol, PROTOCOL);
    assert_eq!(
        hello.server,
        format!("Deadlock {}", env!("CARGO_PKG_VERSION"))
    );
    let _: Empty = result(client.call(Request::Ping).await);

    let mut client = Client::connect(&server).await;
    assert_eq!(
        error(client.hello(&"0".repeat(64)).await),
        ErrorCode::Unauthorized
    );
    assert!(client.recv().await.is_none());

    let mut client = Client::connect(&server).await;
    let newer = Request::Hello(HelloParams {
        protocol: PROTOCOL + 1,
        token: paired.token,
    });
    assert_eq!(error(client.call(newer).await), ErrorCode::Protocol);
    assert!(client.recv().await.is_none());
}

#[tokio::test]
async fn five_wrong_codes_close_pairing() {
    let dir = tempfile::tempdir().unwrap();
    let server = Server::start(config(dir.path())).await.unwrap();
    let code = server.begin_pairing();
    let wrong = if code == "000000" { "000001" } else { "000000" };
    let mut client = Client::connect(&server).await;
    for _ in 0..5 {
        assert_eq!(
            error(client.call(pair_request(wrong)).await),
            ErrorCode::BadCode
        );
    }
    assert_eq!(
        error(client.call(pair_request(&code)).await),
        ErrorCode::PairingClosed
    );
}

#[tokio::test]
async fn ping_before_authenticating_is_unauthorized_and_closes() {
    let dir = tempfile::tempdir().unwrap();
    let server = Server::start(config(dir.path())).await.unwrap();
    let mut client = Client::connect(&server).await;
    assert_eq!(
        error(client.call(Request::Ping).await),
        ErrorCode::Unauthorized
    );
    assert!(client.recv().await.is_none());
}

#[tokio::test]
async fn unknown_method_and_bad_params_keep_the_socket() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;

    client.write(b"{\"id\":50,\"method\":\"foo.bar\"}\n").await;
    let response = client.recv().await.unwrap();
    assert_eq!(response.id, Some(50));
    assert_eq!(
        response.outcome,
        Outcome::Error(RemoteError::new(
            ErrorCode::UnknownMethod,
            "no method foo.bar"
        ))
    );

    client
        .write(b"{\"id\":51,\"method\":\"pair\",\"params\":{\"code\":\"1\"}}\n")
        .await;
    let response = client.recv().await.unwrap();
    assert_eq!(response.id, Some(51));
    assert_eq!(error(response.outcome), ErrorCode::BadParams);

    let _: Empty = result(client.call(Request::Ping).await);
}

#[tokio::test]
async fn two_requests_in_one_packet_both_answer() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    client
        .write(b"{\"id\":60,\"method\":\"ping\"}\n{\"id\":61,\"method\":\"projects.list\"}\n")
        .await;
    let mut ids = [
        client.recv().await.unwrap().id,
        client.recv().await.unwrap().id,
    ];
    ids.sort();
    assert_eq!(ids, [Some(60), Some(61)]);
}

#[tokio::test]
async fn a_line_over_1_mib_closes_the_socket() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let Client { reader, writer, .. } = &mut client;
    // The server may close before reading it all, so the write can fail.
    let long = vec![b' '; MAX_LINE + 2];
    let write = async { writer.write_all(&long).await.is_ok() };
    let mut line = String::new();
    let read = tokio::time::timeout(WAIT, async {
        let (_, read) = tokio::join!(write, reader.read_line(&mut line));
        if let Ok(n) = read
            && n > 0
        {
            let response: Response = serde_json::from_str(&line).unwrap();
            assert_eq!(error(response.outcome), ErrorCode::BadRequest);
            line.clear();
            return reader.read_line(&mut line).await;
        }
        read
    })
    .await
    .expect("the server closes in time");
    assert!(matches!(read, Ok(0) | Err(_)));
}

#[tokio::test]
async fn revoke_closes_the_live_socket_and_devices_survive_a_restart() {
    let dir = tempfile::tempdir().unwrap();
    let (server, client, paired) = paired(dir.path()).await;
    drop((server, client));

    let server = Server::start(config(dir.path())).await.unwrap();
    let devices = server.devices();
    assert_eq!(devices.len(), 1);
    assert_eq!(devices[0].id, paired.device_id);
    assert_eq!(devices[0].name, "Pixel 9");

    let mut live = Client::connect(&server).await;
    let _: HelloResult = result(live.hello(&paired.token).await);
    assert!(server.revoke(&paired.device_id).unwrap());
    assert!(!server.revoke(&paired.device_id).unwrap());
    assert!(live.recv().await.is_none());

    let mut client = Client::connect(&server).await;
    assert_eq!(
        error(client.hello(&paired.token).await),
        ErrorCode::Unauthorized
    );
    drop(server);
    let server = Server::start(config(dir.path())).await.unwrap();
    assert!(server.devices().is_empty());
}

/// The MySQL of `docker-compose.yml`, as in `tests/engines.rs`. Its password is not
/// in the keychain, so no test touches the keychain.
fn mysql() -> ConnectionConfig {
    ConnectionConfig {
        id: "local".into(),
        name: "Local MySQL".into(),
        host: "127.0.0.1".into(),
        database: "deadlock".into(),
        user: "deadlock".into(),
        keychain: false,
        ..ConnectionConfig::new(Engine::Mysql)
    }
}

const MYSQL_PASSWORD: &str = "deadlock";

/// A project `shop` in `dir` with `connections`, in the recent file; its path.
fn project(dir: &Path, connections: Vec<ConnectionConfig>) -> String {
    let root = dir.join("shop");
    std::fs::create_dir(&root).unwrap();
    let mut project = deadlock_core::project::Project::open(&root).unwrap();
    project.config.connections = connections;
    project.save_config().unwrap();
    let mut recent = RecentProjects::default();
    recent.touch(&root, 1);
    recent.save(&config(dir).recent).unwrap();
    project.root().to_str().unwrap().to_owned()
}

fn open_request(project: &str, password: Option<&str>) -> Request {
    Request::SessionOpen(OpenParams {
        project: project.into(),
        connection: "local".into(),
        password: password.map(Into::into),
        ssh_secret: None,
    })
}

fn close_request(session: u64) -> Request {
    Request::SessionClose(SessionParams { session })
}

#[tokio::test]
async fn projects_connections_lists_a_recent_projects_connections_only() {
    let dir = tempfile::tempdir().unwrap();
    let staging = ConnectionConfig {
        id: "replica".into(),
        name: "Replica".into(),
        environment: Environment::Staging,
        color: Some("#3b82f6".into()),
        read_only: true,
        ssh_tunnel: true,
        hidden_schemas: vec!["sys".into()],
        ..mysql()
    };
    let path = project(dir.path(), vec![mysql(), staging]);
    let (_server, mut client, _) = paired(dir.path()).await;

    let list: ConnectionsResult = result(
        client
            .call(Request::ProjectsConnections(ProjectParams {
                project: path.clone(),
            }))
            .await,
    );
    let address = "mysql://deadlock@127.0.0.1:3306/deadlock?ssl-mode=PREFERRED";
    assert_eq!(
        list.connections,
        [
            Connection {
                id: "local".into(),
                name: "Local MySQL".into(),
                engine: Engine::Mysql,
                address: address.into(),
                environment: Environment::Development,
                color: None,
                read_only: false,
                keychain: false,
                ssh_tunnel: false,
            },
            Connection {
                id: "replica".into(),
                name: "Replica".into(),
                engine: Engine::Mysql,
                address: address.into(),
                environment: Environment::Staging,
                color: Some("#3b82f6".into()),
                read_only: true,
                keychain: false,
                ssh_tunnel: true,
            },
        ]
    );

    // A real project folder, but not in the recent file.
    let other = tempfile::tempdir().unwrap();
    let outside = other.path().to_str().unwrap().to_owned();
    for project in [outside, format!("{path}/..")] {
        let call = Request::ProjectsConnections(ProjectParams { project });
        assert_eq!(error(client.call(call).await), ErrorCode::NotFound);
    }
    assert_eq!(
        error(client.call(open_request(&format!("{path}/"), None)).await),
        ErrorCode::NotFound
    );
}

#[tokio::test]
async fn session_open_without_a_password_or_keychain_needs_one() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let (_server, mut client, _) = paired(dir.path()).await;
    assert_eq!(
        error(client.call(open_request(&path, None)).await),
        ErrorCode::PasswordRequired
    );
    let unknown = Request::SessionOpen(OpenParams {
        project: path,
        connection: "nope".into(),
        password: Some("x".into()),
        ssh_secret: None,
    });
    assert_eq!(error(client.call(unknown).await), ErrorCode::NotFound);
}

#[tokio::test]
async fn session_open_against_a_closed_port_is_connect_failed() {
    let dir = tempfile::tempdir().unwrap();
    let port = {
        let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        listener.local_addr().unwrap().port()
    };
    let path = project(dir.path(), vec![ConnectionConfig { port, ..mysql() }]);
    let (_server, mut client, _) = paired(dir.path()).await;
    let outcome = client.call(open_request(&path, Some("x"))).await;
    let Outcome::Error(e) = outcome else {
        panic!("expected an error, got {outcome:?}");
    };
    assert_eq!(e.code, ErrorCode::ConnectFailed);
    assert!(!e.message.is_empty());
}

#[tokio::test]
async fn session_close_of_an_unknown_session_is_no_session() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    assert_eq!(
        error(client.call(close_request(7)).await),
        ErrorCode::NoSession
    );
    let list: SessionsResult = result(client.call(Request::SessionList).await);
    assert!(list.sessions.is_empty());
}

fn rows_request(view: u64, from: usize, count: usize) -> Request {
    Request::TableRows(RowsParams { view, from, count })
}

#[tokio::test]
async fn tree_and_table_calls_need_the_devices_session_or_view() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let children = Request::TreeChildren(ChildrenParams {
        session: 7,
        path: Vec::new(),
        hidden: false,
    });
    assert_eq!(error(client.call(children).await), ErrorCode::NoSession);
    let open = Request::TableOpen(TableParams {
        session: 7,
        schema: "deadlock".into(),
        table: "t".into(),
        filter: String::new(),
        order: String::new(),
    });
    assert_eq!(error(client.call(open).await), ErrorCode::NoSession);
    assert_eq!(
        error(client.call(rows_request(7, 0, 100)).await),
        ErrorCode::NoView
    );
    assert_eq!(
        error(client.call(rows_request(7, 0, 501)).await),
        ErrorCode::BadParams
    );
}

fn set_request(view: u64, row: RowId, column: usize, value: Option<&str>) -> Request {
    Request::TableSet(SetParams {
        view,
        row,
        column,
        value: value.map(Into::into),
        default: false,
    })
}

fn view_request(f: fn(ViewParams) -> Request, view: u64) -> Request {
    f(ViewParams { view })
}

fn apply_request(view: u64, confirmed: bool) -> Request {
    Request::TableApply(ApplyParams { view, confirmed })
}

#[tokio::test]
async fn edit_calls_on_an_unknown_view_are_no_view() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let requests = [
        set_request(7, RowId::Loaded(0), 0, None),
        view_request(Request::TableAdd, 7),
        Request::TableDelete(DeleteParams {
            view: 7,
            rows: vec![RowId::Loaded(0)],
        }),
        Request::TableRevert(RowParams {
            view: 7,
            row: RowId::Loaded(0),
        }),
        view_request(Request::TableUndo, 7),
        view_request(Request::TableDiscard, 7),
        view_request(Request::TablePreview, 7),
        apply_request(7, false),
    ];
    for request in requests {
        let name = serde_json::to_value(&request).unwrap()["method"].clone();
        assert_eq!(
            error(client.call(request).await),
            ErrorCode::NoView,
            "{name}"
        );
    }
}

fn run_request(session: u64, text: &str, at: Option<usize>, confirmed: bool) -> Request {
    Request::QueryRun(RunParams {
        session,
        text: text.into(),
        at,
        confirmed,
        binds: None,
    })
}

fn use_request(session: u64, schema: &str) -> Request {
    Request::SessionUse(UseParams {
        session,
        schema: schema.into(),
    })
}

fn result_rows(result: u64, from: usize, count: usize) -> Request {
    Request::QueryRows(ResultRowsParams {
        result,
        from,
        count,
    })
}

#[tokio::test]
async fn query_and_tx_calls_need_the_devices_session_or_result() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let session = SessionParams { session: 7 };
    let requests = [
        run_request(7, "SELECT 1", None, false),
        Request::QueryCancel(session.clone()),
        Request::TxMode(TxModeParams {
            session: 7,
            manual: true,
        }),
        Request::TxCommit(session.clone()),
        Request::TxRollback(session.clone()),
        Request::TxState(session),
        use_request(7, "shop"),
    ];
    for request in requests {
        let name = serde_json::to_value(&request).unwrap()["method"].clone();
        assert_eq!(
            error(client.call(request).await),
            ErrorCode::NoSession,
            "{name}"
        );
    }
    let requests = [
        result_rows(7, 0, 100),
        Request::QueryCell(ResultCellParams {
            result: 7,
            row: 0,
            column: 0,
            offset: 0,
        }),
        Request::QueryClose(ResultParams { result: 7 }),
    ];
    for request in requests {
        let name = serde_json::to_value(&request).unwrap()["method"].clone();
        assert_eq!(
            error(client.call(request).await),
            ErrorCode::NoResult,
            "{name}"
        );
    }
    assert_eq!(
        error(client.call(result_rows(7, 0, 501)).await),
        ErrorCode::BadParams
    );
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn a_session_belongs_to_its_device_on_every_socket() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let (server, mut phone, paired) = paired(dir.path()).await;

    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    assert_eq!(
        (session.connection.as_str(), session.name.as_str()),
        ("local", "Local MySQL")
    );
    assert_eq!(session.project, path);
    assert_eq!(session.engine, Engine::Mysql);
    assert!(session.server_version.starts_with("MySQL "));
    assert_eq!(session.capabilities, Capabilities::SQL);
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert_eq!(list.sessions, std::slice::from_ref(&session));

    let mut second = Client::connect(&server).await;
    let _: HelloResult = result(second.hello(&paired.token).await);
    let list: SessionsResult = result(second.call(Request::SessionList).await);
    assert_eq!(list.sessions, std::slice::from_ref(&session));

    let mut other = Client::connect(&server).await;
    let _ = other.pair(&server.begin_pairing()).await;
    let list: SessionsResult = result(other.call(Request::SessionList).await);
    assert!(list.sessions.is_empty());
    assert_eq!(
        error(other.call(close_request(session.session)).await),
        ErrorCode::NoSession
    );

    let _: Empty = result(second.call(close_request(session.session)).await);
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert!(list.sessions.is_empty());

    // Dropping the server closes the sessions still open.
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    let driver = server.session_driver(session.session).unwrap();
    let id = driver.session_id().unwrap();
    drop(driver);
    assert!(processlist_has(id).await);
    drop(server);
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(!processlist_has(id).await);
}

const MARIADB: u16 = 3307;

/// The docker MySQL (3306) or MariaDB (3307).
fn engine(port: u16) -> ConnectionConfig {
    ConnectionConfig { port, ..mysql() }
}

async fn run(driver: &dyn Driver, sql: &str) {
    driver.execute(sql).await.unwrap().collect().await.unwrap();
}

/// `table` made fresh by `ddl` on the engine at `port`, a paired phone with a session
/// on it, and the session's id. Drop `table` with the returned driver.
async fn on_engine(
    dir: &Path,
    port: u16,
    table: &str,
    ddl: &str,
) -> (Server, Client, u64, Arc<dyn Driver>) {
    on_connection(dir, engine(port), table, ddl).await
}

async fn on_connection(
    dir: &Path,
    config: ConnectionConfig,
    table: &str,
    ddl: &str,
) -> (Server, Client, u64, Arc<dyn Driver>) {
    let admin = connect(&config, MYSQL_PASSWORD).await.unwrap();
    run(&*admin, &format!("DROP TABLE IF EXISTS {table}")).await;
    run(&*admin, ddl).await;
    let path = project(dir, vec![config]);
    let (server, mut phone, _) = paired(dir).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    (server, phone, session.session, admin)
}

fn table_open(session: u64, table: &str, filter: &str, order: &str) -> Request {
    Request::TableOpen(TableParams {
        session,
        schema: "deadlock".into(),
        table: table.into(),
        filter: filter.into(),
        order: order.into(),
    })
}

fn cell_request(view: u64, row: usize, column: usize, offset: usize) -> Request {
    Request::TableCell(CellParams {
        view,
        row,
        column,
        offset,
        edit: false,
    })
}

/// The first cell of each row.
fn firsts(rows: &Rows) -> Vec<&str> {
    rows.rows
        .iter()
        .map(|r| r[0].as_deref().unwrap_or("NULL"))
        .collect()
}

async fn tree_walks_searches_and_defines(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let config = ConnectionConfig {
        hidden_schemas: vec!["information_schema".into()],
        ..engine(port)
    };
    let (_server, mut phone, s, admin) = on_connection(
        dir.path(),
        config,
        "remote_tree_items",
        "CREATE TABLE remote_tree_items (id INT PRIMARY KEY, remote_tree_label VARCHAR(20))",
    )
    .await;
    let children = |path: &[&str], hidden| {
        Request::TreeChildren(ChildrenParams {
            session: s,
            path: path.iter().map(|p| (*p).to_owned()).collect(),
            hidden,
        })
    };
    let names = |r: &ChildrenResult| r.nodes.iter().map(|n| n.name.clone()).collect::<Vec<_>>();

    let root: ChildrenResult = result(phone.call(children(&[], false)).await);
    assert!(names(&root).contains(&"deadlock".into()));
    assert!(!names(&root).contains(&"information_schema".into()));
    let all: ChildrenResult = result(phone.call(children(&[], true)).await);
    assert!(names(&all).contains(&"information_schema".into()));
    let groups: ChildrenResult = result(phone.call(children(&["deadlock"], false)).await);
    assert!(names(&groups).contains(&"Tables".into()));
    let tables: ChildrenResult = result(phone.call(children(&["deadlock", "Tables"], false)).await);
    assert!(names(&tables).contains(&"remote_tree_items".into()));
    let table = ["deadlock", "Tables", "remote_tree_items"];
    let columns: ChildrenResult = result(phone.call(children(&table, false)).await);
    let columns: Vec<_> = columns
        .nodes
        .iter()
        .filter(|n| n.kind == NodeKind::Column)
        .map(|n| (n.name.as_str(), n.primary_key))
        .collect();
    assert_eq!(columns, [("id", true), ("remote_tree_label", false)]);

    let definition = Request::TreeDefinition(DefinitionParams {
        session: s,
        schema: "deadlock".into(),
        name: "remote_tree_items".into(),
        kind: "table".into(),
    });
    let definition: DefinitionResult = result(phone.call(definition).await);
    assert!(
        definition.sql.contains("CREATE TABLE"),
        "{}",
        definition.sql
    );

    let search = |text: &str| {
        Request::TreeSearch(SearchParams {
            session: s,
            text: text.into(),
        })
    };
    let found: SearchResult = result(phone.call(search("tree_ite")).await);
    assert!(
        found.hits.iter().any(|h| h.group == Group::Objects
            && h.name == "remote_tree_items"
            && h.kind == "table")
    );
    assert!(!found.capped);
    let found: SearchResult = result(phone.call(search("remote_tree_label")).await);
    assert!(found.hits.iter().any(|h| {
        h.group == Group::Columns
            && h.name == "remote_tree_items"
            && h.column
                .as_ref()
                .is_some_and(|c| c.0 == "remote_tree_label")
    }));

    // Two in one packet: the newer stops the older.
    let mut lines = Vec::new();
    for (id, text) in [(900, "remote_tree"), (901, "tree_items")] {
        let call = Call {
            id,
            request: search(text),
        };
        lines.extend(serde_json::to_vec(&call).unwrap());
        lines.push(b'\n');
    }
    phone.write(&lines).await;
    let mut answers = [phone.recv().await.unwrap(), phone.recv().await.unwrap()];
    answers.sort_by_key(|r| r.id);
    assert_eq!(error(answers[0].outcome.clone()), ErrorCode::Cancelled);
    let newer: SearchResult = result(answers[1].outcome.clone());
    assert!(newer.hits.iter().any(|h| h.name == "remote_tree_items"));

    run(&*admin, "DROP TABLE remote_tree_items").await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_tree_walks_searches_and_defines() {
    tree_walks_searches_and_defines(3306).await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mariadb_tree_walks_searches_and_defines() {
    tree_walks_searches_and_defines(MARIADB).await;
}

async fn views_page_count_and_close_with_the_session(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_pages",
        "CREATE TABLE remote_pages (id INT PRIMARY KEY, name VARCHAR(20))",
    )
    .await;
    let values: Vec<String> = (1..=1200).map(|i| format!("({i}, 'row {i}')")).collect();
    run(
        &*admin,
        &format!("INSERT INTO remote_pages VALUES {}", values.join(", ")),
    )
    .await;

    let view: View = result(phone.call(table_open(s, "remote_pages", "", "id")).await);
    assert_eq!(view.key, [0]);
    assert_eq!(view.columns[1].name, "name");
    assert_eq!(view.columns[1].column_type, "varchar(20)");
    assert!(
        view.sql
            .starts_with("select `id`, `name` from `deadlock`.`remote_pages`")
    );
    assert_eq!(view.rows.rows.len(), 100);
    assert_eq!(view.rows.rows[0], [Some("1".into()), Some("row 1".into())]);
    assert!(!view.rows.end);

    let tail: Rows = result(phone.call(rows_request(view.view, 1100, 500)).await);
    assert_eq!(tail.rows.len(), 100);
    assert_eq!(firsts(&tail)[0], "1101");
    assert!(tail.end && !tail.capped);
    assert_eq!(tail.loaded, 1200);

    let count: CountResult = result(
        phone
            .call(Request::TableCount(ViewParams { view: view.view }))
            .await,
    );
    assert_eq!((count.count, count.capped), (1200, false));

    // With the table gone, loaded rows still answer: no query runs for them.
    run(&*admin, "DROP TABLE remote_pages").await;
    let head: Rows = result(phone.call(rows_request(view.view, 0, 100)).await);
    assert_eq!(head.rows.len(), 100);
    assert_eq!(firsts(&head)[99], "100");
    assert_eq!(head.loaded, 1200);

    let _: Empty = result(phone.call(close_request(s)).await);
    assert_eq!(
        error(phone.call(rows_request(view.view, 0, 10)).await),
        ErrorCode::NoView
    );
    let close = Request::TableClose(ViewParams { view: view.view });
    assert_eq!(error(phone.call(close).await), ErrorCode::NoView);
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_views_page_count_and_close_with_the_session() {
    views_page_count_and_close_with_the_session(3306).await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mariadb_views_page_count_and_close_with_the_session() {
    views_page_count_and_close_with_the_session(MARIADB).await;
}

async fn filter_and_order_reload_the_view(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_filter",
        "CREATE TABLE remote_filter (id INT PRIMARY KEY, n INT)",
    )
    .await;
    let values: Vec<String> = (1..=10).map(|i| format!("({i}, {})", 10 - i)).collect();
    run(
        &*admin,
        &format!("INSERT INTO remote_filter VALUES {}", values.join(", ")),
    )
    .await;
    let query = |view, filter: &str, order: &str| {
        Request::TableQuery(QueryParams {
            view,
            filter: filter.into(),
            order: order.into(),
        })
    };

    let view: View = result(phone.call(table_open(s, "remote_filter", "", "id")).await);
    assert_eq!(view.rows.rows.len(), 10);
    let filtered: View = result(phone.call(query(view.view, "n > 5", "n")).await);
    assert_eq!(filtered.view, view.view);
    assert_eq!(firsts(&filtered.rows), ["4", "3", "2", "1"]);
    assert!(filtered.rows.end);

    let semicolon = query(view.view, "1 = 1; DROP TABLE remote_filter", "");
    assert_eq!(error(phone.call(semicolon).await), ErrorCode::BadSql);
    let outcome = phone.call(query(view.view, "no_such_column = 1", "")).await;
    let Outcome::Error(e) = outcome else {
        panic!("expected an error, got {outcome:?}");
    };
    assert_eq!(e.code, ErrorCode::BadSql);
    assert!(e.message.contains("no_such_column"), "{}", e.message);
    let kept: Rows = result(phone.call(rows_request(view.view, 0, 100)).await);
    assert_eq!(firsts(&kept), ["4", "3", "2", "1"]);
    assert_eq!(
        error(phone.call(table_open(s, "remote_filter", "1;", "")).await),
        ErrorCode::BadSql
    );

    run(&*admin, "DROP TABLE remote_filter").await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_filter_and_order_reload_the_view() {
    filter_and_order_reload_the_view(3306).await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mariadb_filter_and_order_reload_the_view() {
    filter_and_order_reload_the_view(MARIADB).await;
}

async fn long_null_and_binary_cells(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_cells",
        "CREATE TABLE remote_cells (id INT PRIMARY KEY, \
         body LONGTEXT CHARACTER SET utf8mb4, nothing VARCHAR(5) NULL, bin VARBINARY(5))",
    )
    .await;
    run(
        &*admin,
        "INSERT INTO remote_cells VALUES (1, REPEAT('x', 300), NULL, X'0102030405'), \
         (2, REPEAT('aé', 700000), 'y', NULL)",
    )
    .await;

    let view: View = result(phone.call(table_open(s, "remote_cells", "", "id")).await);
    assert!(view.columns[3].binary);
    let first = &view.rows.rows[0];
    assert_eq!(first[1].as_deref(), Some("x".repeat(200).as_str()));
    assert_eq!(first[2], None);
    assert_eq!(first[3].as_deref(), Some("0x0102030405"));
    assert_eq!(view.rows.cut, [(0, 1), (1, 1)]);

    let whole: CellResult = result(phone.call(cell_request(view.view, 0, 1, 0)).await);
    assert_eq!(whole.text, "x".repeat(300));
    assert!(!whole.more);

    // About 2 MB: several pieces, each cut between characters.
    let mut text = String::new();
    let mut pieces = 0;
    loop {
        let piece: CellResult = result(phone.call(cell_request(view.view, 1, 1, text.len())).await);
        assert!(piece.text.len() <= 256 << 10);
        text.push_str(&piece.text);
        pieces += 1;
        if !piece.more {
            break;
        }
    }
    assert!(pieces > 1);
    assert_eq!(text, "aé".repeat(700_000));

    run(&*admin, "DROP TABLE remote_cells").await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_long_null_and_binary_cells() {
    long_null_and_binary_cells(3306).await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mariadb_long_null_and_binary_cells() {
    long_null_and_binary_cells(MARIADB).await;
}

async fn wide_rows_end_a_slice_early(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let wide: Vec<String> = (0..10)
        .map(|c| format!("c{c} VARCHAR(200) DEFAULT '{}'", "w".repeat(200)))
        .collect();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_wide",
        &format!(
            "CREATE TABLE remote_wide (id INT PRIMARY KEY, {})",
            wide.join(", ")
        ),
    )
    .await;
    let ids: Vec<String> = (1..=500).map(|i| format!("({i})")).collect();
    run(
        &*admin,
        &format!("INSERT INTO remote_wide (id) VALUES {}", ids.join(", ")),
    )
    .await;

    let view: View = result(phone.call(table_open(s, "remote_wide", "", "id")).await);
    let id = phone.send(rows_request(view.view, 0, 500)).await;
    let mut line = String::new();
    phone.reader.read_line(&mut line).await.unwrap();
    assert!(line.len() < 600 << 10, "{} bytes", line.len());
    let response: Response = serde_json::from_str(&line).unwrap();
    assert_eq!(response.id, Some(id));
    let head: Rows = result(response.outcome);
    assert!(head.rows.len() < 500);
    assert!(!head.end);
    let rest: Rows = result(
        phone
            .call(rows_request(view.view, head.rows.len(), 500))
            .await,
    );
    assert_eq!(rest.from, head.rows.len());
    assert_eq!(firsts(&rest)[0], (head.rows.len() + 1).to_string());
    assert_eq!(head.rows.len() + rest.rows.len(), 500);
    assert!(rest.end);

    run(&*admin, "DROP TABLE remote_wide").await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_wide_rows_end_a_slice_early() {
    wide_rows_end_a_slice_early(3306).await;
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mariadb_wide_rows_end_a_slice_early() {
    wide_rows_end_a_slice_early(MARIADB).await;
}

/// Whether MySQL connection `id` is still open.
/// The rows `select * from table order by 1` reads on `driver`, as display text.
async fn read_back(driver: &dyn Driver, table: &str) -> Vec<Vec<Option<String>>> {
    let sql = format!("SELECT * FROM {table} ORDER BY 1");
    let rows = driver.execute(&sql).await.unwrap().collect().await.unwrap();
    rows.iter()
        .map(|r| {
            r.iter()
                .map(|v| (*v != Value::Null).then(|| v.to_string()))
                .collect()
        })
        .collect()
}

fn texts(cells: &[&str]) -> Vec<Option<String>> {
    cells
        .iter()
        .map(|c| (*c != "NULL").then(|| (*c).to_owned()))
        .collect()
}

fn marks(pending: &Pending) -> Vec<(RowId, char)> {
    pending.rows.iter().map(|r| (r.row, r.mark)).collect()
}

fn kinds(preview: &PreviewResult) -> Vec<ChangeKind> {
    preview.statements.iter().map(|c| c.kind).collect()
}

/// Both engines run each body.
macro_rules! on_both {
    ($($body:ident => $mysql:ident, $mariadb:ident;)*) => {$(
        #[tokio::test]
        #[ignore = "needs docker compose"]
        async fn $mysql() {
            $body(3306).await;
        }

        #[tokio::test]
        #[ignore = "needs docker compose"]
        async fn $mariadb() {
            $body(MARIADB).await;
        }
    )*};
}

on_both! {
    edits_preview_and_apply_in_one_go => mysql_edits_preview_and_apply, mariadb_edits_preview_and_apply;
    a_failed_apply_keeps_the_edits_and_the_table => mysql_a_failed_apply_keeps_the_edits, mariadb_a_failed_apply_keeps_the_edits;
    undo_revert_and_discard_take_edits_back => mysql_undo_revert_and_discard, mariadb_undo_revert_and_discard;
    values_are_checked_against_their_column => mysql_values_are_checked, mariadb_values_are_checked;
    read_only_tables_and_connections_refuse_edits => mysql_read_only_refuses_edits, mariadb_read_only_refuses_edits;
    pending_edits_block_a_new_query => mysql_pending_edits_block_a_new_query, mariadb_pending_edits_block_a_new_query;
    an_edit_starts_from_the_whole_value => mysql_an_edit_starts_from_the_whole_value, mariadb_an_edit_starts_from_the_whole_value;
}

async fn edits_preview_and_apply_in_one_go(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_edit",
        "CREATE TABLE remote_edit (id INT AUTO_INCREMENT PRIMARY KEY, \
         name VARCHAR(20) NOT NULL, n INT NULL DEFAULT 7)",
    )
    .await;
    run(
        &*admin,
        "INSERT INTO remote_edit VALUES (1, 'a', 1), (2, 'b', 2), (3, 'c', 3)",
    )
    .await;
    let view: View = result(phone.call(table_open(s, "remote_edit", "", "id")).await);
    assert!(view.pending.rows.is_empty());
    let v = view.view;

    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(0), 1, Some("A")))
            .await,
    );
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(0), 2, Some("10")))
            .await,
    );
    let added: Pending = result(phone.call(view_request(Request::TableAdd, v)).await);
    let row = added.rows.last().unwrap().row;
    let _: Pending = result(phone.call(set_request(v, row, 1, Some("d"))).await);
    let default = Request::TableSet(SetParams {
        view: v,
        row,
        column: 2,
        value: None,
        default: true,
    });
    let _: Pending = result(phone.call(default).await);
    let delete = Request::TableDelete(DeleteParams {
        view: v,
        rows: vec![RowId::Loaded(2)],
    });
    let pending: Pending = result(phone.call(delete).await);
    assert_eq!(
        marks(&pending),
        [(RowId::Loaded(0), 'M'), (RowId::Loaded(2), 'D'), (row, 'A')]
    );
    assert_eq!(pending.count, 3);
    assert_eq!(pending.summary, "One update, one delete and one insert.");
    assert_eq!(
        pending.rows[0].cells,
        [
            PendingCell {
                column: 1,
                value: Some("A".into()),
                default: false
            },
            PendingCell {
                column: 2,
                value: Some("10".into()),
                default: false
            },
        ]
    );
    assert_eq!(
        pending.rows[2].cells[1..],
        [
            PendingCell {
                column: 1,
                value: Some("d".into()),
                default: false
            },
            PendingCell {
                column: 2,
                value: None,
                default: true
            },
        ]
    );

    let preview: PreviewResult = result(phone.call(view_request(Request::TablePreview, v)).await);
    assert_eq!(
        kinds(&preview),
        [ChangeKind::Update, ChangeKind::Delete, ChangeKind::Insert]
    );
    let applied: View = result(phone.call(apply_request(v, false)).await);
    assert_eq!(applied.view, v);
    assert_eq!(applied.pending, Pending::default());
    let expected = [
        texts(&["1", "A", "10"]),
        texts(&["2", "b", "2"]),
        texts(&["4", "d", "7"]),
    ];
    assert_eq!(applied.rows.rows, expected);
    assert_eq!(read_back(&*admin, "remote_edit").await, expected);

    run(&*admin, "DROP TABLE remote_edit").await;
}

async fn a_failed_apply_keeps_the_edits_and_the_table(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_unique",
        "CREATE TABLE remote_unique (id INT PRIMARY KEY, code VARCHAR(5) NOT NULL UNIQUE)",
    )
    .await;
    run(
        &*admin,
        "INSERT INTO remote_unique VALUES (1, 'a'), (2, 'b')",
    )
    .await;
    let view: View = result(phone.call(table_open(s, "remote_unique", "", "id")).await);
    let v = view.view;
    // The first update runs, the second breaks the key: both must be undone.
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(0), 1, Some("z")))
            .await,
    );
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(1), 1, Some("z")))
            .await,
    );

    let outcome = phone.call(apply_request(v, false)).await;
    let Outcome::Error(e) = outcome else {
        panic!("expected an error, got {outcome:?}");
    };
    assert_eq!(e.code, ErrorCode::BadSql);
    assert!(e.message.contains("Duplicate"), "{}", e.message);
    let preview: PreviewResult = result(phone.call(view_request(Request::TablePreview, v)).await);
    assert_eq!(kinds(&preview), [ChangeKind::Update, ChangeKind::Update]);
    assert_eq!(
        read_back(&*admin, "remote_unique").await,
        [texts(&["1", "a"]), texts(&["2", "b"])]
    );

    run(&*admin, "DROP TABLE remote_unique").await;
}

async fn undo_revert_and_discard_take_edits_back(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_undo",
        "CREATE TABLE remote_undo (id INT PRIMARY KEY, name VARCHAR(20))",
    )
    .await;
    run(&*admin, "INSERT INTO remote_undo VALUES (1, 'a'), (2, 'b')").await;
    let view: View = result(phone.call(table_open(s, "remote_undo", "", "id")).await);
    let v = view.view;
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(0), 1, Some("x")))
            .await,
    );
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(1), 1, Some("y")))
            .await,
    );
    let revert = Request::TableRevert(RowParams {
        view: v,
        row: RowId::Loaded(0),
    });
    let pending: Pending = result(phone.call(revert).await);
    assert_eq!(marks(&pending), [(RowId::Loaded(1), 'M')]);

    let undone: Pending = result(phone.call(view_request(Request::TableUndo, v)).await);
    assert_eq!(
        marks(&undone),
        [(RowId::Loaded(0), 'M'), (RowId::Loaded(1), 'M')]
    );
    let undone: Pending = result(phone.call(view_request(Request::TableUndo, v)).await);
    assert_eq!(marks(&undone), [(RowId::Loaded(0), 'M')]);

    let added: Pending = result(phone.call(view_request(Request::TableAdd, v)).await);
    assert_eq!(added.count, 2);
    let unknown = Request::TableRevert(RowParams {
        view: v,
        row: RowId::Added(99),
    });
    assert_eq!(error(phone.call(unknown).await), ErrorCode::BadParams);
    let gone = set_request(v, RowId::Loaded(2), 1, Some("z"));
    assert_eq!(error(phone.call(gone).await), ErrorCode::BadParams);
    let column = set_request(v, RowId::Loaded(0), 9, Some("z"));
    assert_eq!(error(phone.call(column).await), ErrorCode::BadParams);

    let empty: Pending = result(phone.call(view_request(Request::TableDiscard, v)).await);
    assert_eq!(empty, Pending::default());
    let preview: PreviewResult = result(phone.call(view_request(Request::TablePreview, v)).await);
    assert!(preview.statements.is_empty());

    run(&*admin, "DROP TABLE remote_undo").await;
}

async fn values_are_checked_against_their_column(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_values",
        "CREATE TABLE remote_values (id INT PRIMARY KEY, n INT NULL, g INT AS (id * 2))",
    )
    .await;
    run(&*admin, "INSERT INTO remote_values (id, n) VALUES (1, 5)").await;
    let view: View = result(phone.call(table_open(s, "remote_values", "", "id")).await);
    let v = view.view;

    let text = set_request(v, RowId::Loaded(0), 1, Some("five"));
    assert_eq!(error(phone.call(text).await), ErrorCode::BadValue);
    let generated = set_request(v, RowId::Loaded(0), 2, Some("3"));
    assert_eq!(error(phone.call(generated).await), ErrorCode::BadValue);

    let null: Pending = result(phone.call(set_request(v, RowId::Loaded(0), 1, None)).await);
    assert_eq!(
        null.rows[0].cells,
        [PendingCell {
            column: 1,
            value: None,
            default: false
        }]
    );
    let applied: View = result(phone.call(apply_request(v, false)).await);
    assert_eq!(applied.rows.rows, [texts(&["1", "NULL", "2"])]);
    assert_eq!(
        read_back(&*admin, "remote_values").await,
        [texts(&["1", "NULL", "2"])]
    );

    run(&*admin, "DROP TABLE remote_values").await;
}

async fn read_only_tables_and_connections_refuse_edits(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_nokey",
        "CREATE TABLE remote_nokey (n INT)",
    )
    .await;
    run(&*admin, "INSERT INTO remote_nokey VALUES (1)").await;
    let view: View = result(phone.call(table_open(s, "remote_nokey", "", "")).await);
    let outcome = phone
        .call(set_request(view.view, RowId::Loaded(0), 0, Some("2")))
        .await;
    let Outcome::Error(e) = outcome else {
        panic!("expected an error, got {outcome:?}");
    };
    assert_eq!(e.code, ErrorCode::ReadOnly);
    assert_eq!(Some(e.message), view.read_only);
    run(&*admin, "DROP TABLE remote_nokey").await;

    // A read-only connection cannot create its table, so the writable one does.
    run(&*admin, "DROP TABLE IF EXISTS remote_locked").await;
    run(&*admin, "CREATE TABLE remote_locked (id INT PRIMARY KEY)").await;
    let dir = tempfile::tempdir().unwrap();
    let config = ConnectionConfig {
        read_only: true,
        ..engine(port)
    };
    let path = project(dir.path(), vec![config]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    let s = session.session;
    run(&*admin, "INSERT INTO remote_locked VALUES (1)").await;
    let view: View = result(phone.call(table_open(s, "remote_locked", "", "")).await);
    let v = view.view;
    let outcome = phone
        .call(set_request(v, RowId::Loaded(0), 0, Some("2")))
        .await;
    let Outcome::Error(e) = outcome else {
        panic!("expected an error, got {outcome:?}");
    };
    assert_eq!(e.code, ErrorCode::ReadOnly);
    assert_eq!(e.message, "Read-only connection: rows cannot be changed.");
    assert_eq!(
        error(phone.call(view_request(Request::TableAdd, v)).await),
        ErrorCode::ReadOnly
    );
    assert_eq!(
        error(phone.call(apply_request(v, false)).await),
        ErrorCode::ReadOnly
    );
    let _: Pending = result(phone.call(view_request(Request::TableDiscard, v)).await);
    let _: PreviewResult = result(phone.call(view_request(Request::TablePreview, v)).await);
    run(&*admin, "DROP TABLE remote_locked").await;
}

async fn pending_edits_block_a_new_query(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_block",
        "CREATE TABLE remote_block (id INT PRIMARY KEY)",
    )
    .await;
    run(&*admin, "INSERT INTO remote_block VALUES (1), (2)").await;
    let view: View = result(phone.call(table_open(s, "remote_block", "", "id")).await);
    let v = view.view;
    let query = || {
        Request::TableQuery(QueryParams {
            view: v,
            filter: "id > 1".into(),
            order: String::new(),
        })
    };
    let _: Pending = result(phone.call(view_request(Request::TableAdd, v)).await);
    assert_eq!(error(phone.call(query()).await), ErrorCode::PendingChanges);
    let _: Pending = result(phone.call(view_request(Request::TableDiscard, v)).await);
    let filtered: View = result(phone.call(query()).await);
    assert_eq!(firsts(&filtered.rows), ["2"]);
    assert_eq!(filtered.pending, Pending::default());

    run(&*admin, "DROP TABLE remote_block").await;
}

async fn an_edit_starts_from_the_whole_value(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_whole",
        "CREATE TABLE remote_whole (id INT PRIMARY KEY, bin VARBINARY(300), body TEXT)",
    )
    .await;
    run(
        &*admin,
        "INSERT INTO remote_whole VALUES (1, REPEAT(X'AB', 250), REPEAT('x', 300))",
    )
    .await;
    let view: View = result(phone.call(table_open(s, "remote_whole", "", "id")).await);
    assert_eq!(view.rows.cut, [(0, 1), (0, 2)]);
    let edit = |column| {
        Request::TableCell(CellParams {
            view: view.view,
            row: 0,
            column,
            offset: 0,
            edit: true,
        })
    };
    let bin: CellResult = result(phone.call(edit(1)).await);
    assert_eq!(bin.text, format!("0x{}", "AB".repeat(250)));
    let body: CellResult = result(phone.call(edit(2)).await);
    assert_eq!(body.text, "x".repeat(300));
    assert!(!body.more);

    run(&*admin, "DROP TABLE remote_whole").await;
}

async fn processlist_has(id: u64) -> bool {
    processlist_on(3306, id).await
}

async fn processlist_on(port: u16, id: u64) -> bool {
    let checker = connect(&engine(port), MYSQL_PASSWORD).await.unwrap();
    let sql = format!("SELECT ID FROM information_schema.processlist WHERE ID = {id}");
    let rows = checker
        .execute(&sql)
        .await
        .unwrap()
        .collect()
        .await
        .unwrap();
    !rows.is_empty()
}

/// A server with a 1 s grace period, a paired phone with an open MySQL session in a
/// transaction, and that session's MySQL connection id.
async fn in_a_transaction(dir: &Path) -> (Server, Client, PairResult, u64) {
    let path = project(dir, vec![mysql()]);
    let config = Config {
        session_grace: Duration::from_secs(1),
        ..config(dir)
    };
    let server = Server::start(config).await.unwrap();
    let mut phone = Client::connect(&server).await;
    let paired = phone.pair(&server.begin_pairing()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    // Queries come in a later phase: until then the test opens the transaction itself.
    let driver = server.session_driver(session.session).unwrap();
    driver.set_auto_commit(false).await.unwrap();
    driver
        .execute("SELECT 1")
        .await
        .unwrap()
        .collect()
        .await
        .unwrap();
    let id = driver.session_id().unwrap();
    drop(driver);
    assert!(processlist_has(id).await);
    (server, phone, paired, id)
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn a_device_away_past_the_grace_period_loses_its_sessions() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, phone, _, id) = in_a_transaction(dir.path()).await;
    drop(phone);
    tokio::time::sleep(Duration::from_secs(2)).await;
    assert!(!processlist_has(id).await);
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn reconnecting_inside_the_grace_period_keeps_the_session() {
    let dir = tempfile::tempdir().unwrap();
    let (server, phone, paired, id) = in_a_transaction(dir.path()).await;
    drop(phone);
    let mut phone = Client::connect(&server).await;
    let _: HelloResult = result(phone.hello(&paired.token).await);
    tokio::time::sleep(Duration::from_secs(2)).await;
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert_eq!(list.sessions.len(), 1);
    assert!(processlist_has(id).await);

    // Revoking the device closes its sessions too.
    assert!(server.revoke(&paired.device_id).unwrap());
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(!processlist_has(id).await);
}

#[tokio::test]
async fn start_on_an_unspecified_address_fails() {
    let dir = tempfile::tempdir().unwrap();
    for address in [
        IpAddr::V4(Ipv4Addr::UNSPECIFIED),
        IpAddr::V6(Ipv6Addr::UNSPECIFIED),
    ] {
        let config = Config {
            address,
            ..config(dir.path())
        };
        let e = Server::start(config).await.unwrap_err();
        assert_eq!(e.kind(), std::io::ErrorKind::InvalidInput);
    }
}

fn golden(name: &str, message: &impl Serialize) {
    let path: PathBuf = [env!("CARGO_MANIFEST_DIR"), "tests/fixtures/remote", name]
        .iter()
        .collect();
    let built = serde_json::to_value(message).unwrap();
    if std::env::var_os("DEADLOCK_BLESS").is_some_and(|v| v == "1") {
        let mut text = serde_json::to_string_pretty(&built).unwrap();
        text.push('\n');
        std::fs::write(&path, text).unwrap();
    }
    let text = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{name}: {e}"));
    let stored: serde_json::Value = serde_json::from_str(&text).unwrap();
    assert_eq!(built, stored, "{name}");
}

/// A request's golden file, which must also parse back to it.
fn golden_request(name: &str, id: u64, request: Request) {
    let call = Call { id, request };
    golden(name, &call);
    let path = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("tests/fixtures/remote")
        .join(name);
    let parsed: Call = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    assert_eq!(parsed, call, "{name}");
}

fn answer(id: u64, result: impl Serialize) -> Response {
    Response {
        id: Some(id),
        outcome: Outcome::Result(serde_json::to_value(result).unwrap()),
    }
}

#[test]
fn golden_messages_match_and_requests_parse_back() {
    let token = "5f".repeat(32);
    let requests = [
        ("pair.request.json", 1, pair_request("483920")),
        (
            "hello.request.json",
            2,
            Request::Hello(HelloParams {
                protocol: PROTOCOL,
                token: token.clone(),
            }),
        ),
        ("ping.request.json", 3, Request::Ping),
        ("projects.list.request.json", 4, Request::ProjectsList),
        (
            "projects.connections.request.json",
            6,
            Request::ProjectsConnections(ProjectParams {
                project: "/home/me/shop".into(),
            }),
        ),
        (
            "session.open.request.json",
            7,
            Request::SessionOpen(OpenParams {
                project: "/home/me/shop".into(),
                connection: "shop_prod".into(),
                password: Some("hunter2".into()),
                ssh_secret: Some("key passphrase".into()),
            }),
        ),
        ("session.list.request.json", 8, Request::SessionList),
        ("session.close.request.json", 9, close_request(2)),
        (
            "tree.children.request.json",
            10,
            Request::TreeChildren(ChildrenParams {
                session: 2,
                path: Vec::new(),
                hidden: true,
            }),
        ),
        (
            "tree.search.request.json",
            11,
            Request::TreeSearch(SearchParams {
                session: 2,
                text: "order".into(),
            }),
        ),
        (
            "tree.definition.request.json",
            12,
            Request::TreeDefinition(DefinitionParams {
                session: 2,
                schema: "shop".into(),
                name: "orders".into(),
                kind: "table".into(),
            }),
        ),
        (
            "table.open.request.json",
            13,
            Request::TableOpen(TableParams {
                session: 2,
                schema: "shop".into(),
                table: "orders".into(),
                filter: "status = 'open'".into(),
                order: "created desc".into(),
            }),
        ),
        (
            "table.query.request.json",
            14,
            Request::TableQuery(QueryParams {
                view: 6,
                filter: "total > 100".into(),
                order: String::new(),
            }),
        ),
        ("table.rows.request.json", 15, rows_request(5, 100, 500)),
        (
            "table.count.request.json",
            16,
            Request::TableCount(ViewParams { view: 5 }),
        ),
        (
            "table.cell.request.json",
            17,
            Request::TableCell(CellParams {
                view: 5,
                row: 0,
                column: 1,
                offset: 262_144,
                edit: false,
            }),
        ),
        (
            "table.close.request.json",
            18,
            Request::TableClose(ViewParams { view: 5 }),
        ),
        (
            "table.cell.edit.request.json",
            28,
            Request::TableCell(CellParams {
                view: 5,
                row: 0,
                column: 3,
                offset: 0,
                edit: true,
            }),
        ),
        (
            "table.set.request.json",
            19,
            Request::TableSet(SetParams {
                view: 5,
                row: RowId::Loaded(12),
                column: 1,
                value: Some("rush order".into()),
                default: false,
            }),
        ),
        (
            "table.set.default.request.json",
            20,
            Request::TableSet(SetParams {
                view: 5,
                row: RowId::Added(0),
                column: 2,
                value: None,
                default: true,
            }),
        ),
        (
            "table.add.request.json",
            21,
            Request::TableAdd(ViewParams { view: 5 }),
        ),
        (
            "table.delete.request.json",
            22,
            Request::TableDelete(DeleteParams {
                view: 5,
                rows: vec![RowId::Loaded(3), RowId::Added(1)],
            }),
        ),
        (
            "table.revert.request.json",
            23,
            Request::TableRevert(RowParams {
                view: 5,
                row: RowId::Loaded(12),
            }),
        ),
        (
            "table.undo.request.json",
            24,
            Request::TableUndo(ViewParams { view: 5 }),
        ),
        (
            "table.discard.request.json",
            25,
            Request::TableDiscard(ViewParams { view: 5 }),
        ),
        (
            "table.preview.request.json",
            26,
            Request::TablePreview(ViewParams { view: 5 }),
        ),
        ("table.apply.request.json", 27, apply_request(5, false)),
    ];
    for (name, id, request) in requests {
        golden_request(name, id, request);
    }

    golden(
        "pair.result.json",
        &answer(
            1,
            PairResult {
                protocol: PROTOCOL,
                token,
                device_id: "9c0e5a7d31b4f268".into(),
            },
        ),
    );
    golden(
        "hello.result.json",
        &answer(
            2,
            HelloResult {
                protocol: PROTOCOL,
                server: "Deadlock 0.1.6".into(),
            },
        ),
    );
    golden(
        "projects.list.result.json",
        &answer(
            4,
            ProjectsResult {
                projects: vec![
                    Project {
                        path: "/home/me/shop".into(),
                        name: "Shop".into(),
                        color: Some("#e5484d".into()),
                    },
                    Project {
                        path: "/home/me/notes".into(),
                        name: "notes".into(),
                        color: None,
                    },
                ],
            },
        ),
    );
    golden(
        "projects.connections.result.json",
        &answer(
            6,
            ConnectionsResult {
                connections: vec![Connection {
                    id: "shop_prod".into(),
                    name: "Shop production".into(),
                    engine: Engine::Mysql,
                    address: "mysql://app@db.internal:3306/shop?ssl-mode=REQUIRED".into(),
                    environment: Environment::Production,
                    color: Some("#e5484d".into()),
                    read_only: true,
                    keychain: true,
                    ssh_tunnel: false,
                }],
            },
        ),
    );
    let session = Session {
        session: 2,
        project: "/home/me/shop".into(),
        connection: "shop_prod".into(),
        name: "Shop production".into(),
        engine: Engine::Mysql,
        server_version: "MySQL 8.4.3".into(),
        read_only: true,
        environment: Environment::Production,
        capabilities: Capabilities::SQL,
        manual: true,
        schema: Some("shop".into()),
    };
    golden("session.open.result.json", &answer(7, &session));
    golden(
        "session.list.result.json",
        &answer(
            8,
            SessionsResult {
                sessions: vec![session],
            },
        ),
    );
    golden("session.close.result.json", &answer(9, Empty {}));
    tree_and_table_goldens();
    query_goldens();
    files_goldens();
    completion_goldens();
    structure_goldens();
    object_goldens();
    connection_goldens();
    golden(
        "link.event.json",
        &Event {
            event: "link".into(),
            params: serde_json::to_value(LinkEvent {
                session: 2,
                state: LinkState::Lost,
                message: Some("database 127.0.0.1:3306: connection refused".into()),
            })
            .unwrap(),
        },
    );
    golden(
        "cancelled.json",
        &Response {
            id: Some(11),
            outcome: Outcome::Error(RemoteError::new(
                ErrorCode::Cancelled,
                "a newer search replaced this one",
            )),
        },
    );
    golden(
        "error.json",
        &Response {
            id: Some(5),
            outcome: Outcome::Error(RemoteError::new(
                ErrorCode::UnknownMethod,
                "no method foo.bar",
            )),
        },
    );
}

fn tree_and_table_goldens() {
    let column = |name: &str, detail: &str| ObjectNode {
        detail: detail.into(),
        ..ObjectNode::new(name, NodeKind::Column)
    };
    let orders = ObjectNode {
        children: Some(vec![
            ObjectNode {
                primary_key: true,
                ..column("id", "int unsigned")
            },
            ObjectNode {
                foreign_key: true,
                ..column("customer_id", "int")
            },
        ]),
        ..ObjectNode::new("orders", NodeKind::Table)
    };
    let system = ObjectNode {
        system: true,
        ..ObjectNode::new("information_schema", NodeKind::Database)
    };
    golden(
        "tree.children.result.json",
        &answer(
            10,
            ChildrenResult {
                nodes: vec![ObjectNode::new("shop", NodeKind::Database), orders, system],
            },
        ),
    );
    let code = Hit::code(
        "shop".into(),
        "close_order".into(),
        "procedure".into(),
        "BEGIN\n  UPDATE orders SET status = 'closed';\nEND",
        "order",
    )
    .unwrap();
    golden(
        "tree.search.result.json",
        &answer(
            11,
            SearchResult {
                hits: vec![
                    Hit::object("shop".into(), "orders".into(), "table".into()),
                    Hit::column(
                        "shop".into(),
                        "invoices".into(),
                        "order_id".into(),
                        "int".into(),
                    ),
                    code,
                ],
                capped: false,
            },
        ),
    );
    golden(
        "tree.definition.result.json",
        &answer(
            12,
            DefinitionResult {
                sql: "CREATE TABLE `orders` (\n  `id` int unsigned NOT NULL AUTO_INCREMENT,\n  \
                      PRIMARY KEY (`id`)\n) ENGINE=InnoDB"
                    .into(),
            },
        ),
    );
    let col = |name: &str, ty: &str| Column {
        name: name.into(),
        column_type: ty.into(),
        nullable: false,
        auto_increment: false,
        generated: false,
        binary: false,
        locked: None,
    };
    let rows = Rows {
        from: 0,
        rows: vec![vec![
            Some("1".into()),
            Some("x".repeat(200)),
            None,
            Some("0x0A0B".into()),
        ]],
        cut: vec![(0, 1)],
        loaded: 500,
        end: false,
        capped: false,
    };
    golden(
        "table.open.result.json",
        &answer(
            13,
            View {
                view: 5,
                columns: vec![
                    Column {
                        auto_increment: true,
                        ..col("id", "int unsigned")
                    },
                    col("note", "text"),
                    Column {
                        nullable: true,
                        generated: true,
                        locked: Some("generated column: the server computes it".into()),
                        ..col("total", "decimal(10,2)")
                    },
                    Column {
                        binary: true,
                        ..col("flags", "varbinary(2)")
                    },
                ],
                key: vec![0],
                read_only: None,
                estimated_rows: Some(1200),
                sql: "select `id`, `note`, `total`, `flags` from `shop`.`orders`\nwhere (\n\
                      status = 'open'\n)\norder by \ncreated desc\n, `id`"
                    .into(),
                rows: rows.clone(),
                pending: Pending::default(),
                tx: None,
            },
        ),
    );
    golden(
        "table.query.result.json",
        &answer(
            14,
            View {
                view: 6,
                columns: vec![
                    col("customer", "varchar(40)"),
                    col("total", "decimal(32,2)"),
                ],
                key: Vec::new(),
                read_only: Some(
                    "Views open read-only: a view has no key to identify its rows.".into(),
                ),
                estimated_rows: None,
                sql: "select `customer`, `total` from `shop`.`order_totals`\nwhere (\n\
                      total > 100\n)"
                    .into(),
                rows: Rows {
                    from: 0,
                    rows: vec![vec![Some("Ada".into()), Some("120.00".into())]],
                    cut: Vec::new(),
                    loaded: 1,
                    end: true,
                    capped: false,
                },
                pending: Pending::default(),
                tx: None,
            },
        ),
    );
    golden(
        "table.rows.result.json",
        &answer(
            15,
            Rows {
                from: 99_999,
                rows: vec![vec![Some("100000".into()), Some("last".into())]],
                cut: Vec::new(),
                loaded: 100_000,
                end: true,
                capped: true,
            },
        ),
    );
    golden(
        "table.count.result.json",
        &answer(
            16,
            CountResult {
                count: 1_000_000,
                capped: true,
            },
        ),
    );
    golden(
        "table.cell.result.json",
        &answer(
            17,
            CellResult {
                text: "…the rest of the text".into(),
                more: false,
            },
        ),
    );
    golden("table.close.result.json", &answer(18, Empty {}));
    edit_goldens(&rows);
}

fn edit_goldens(rows: &Rows) {
    let cell = |column, value: Option<&str>, default| PendingCell {
        column,
        value: value.map(Into::into),
        default,
    };
    let pending = Pending {
        count: 3,
        summary: "One update, one delete and one insert.".into(),
        rows: vec![
            PendingRow {
                row: RowId::Loaded(3),
                mark: 'D',
                cells: Vec::new(),
            },
            PendingRow {
                row: RowId::Loaded(12),
                mark: 'M',
                cells: vec![cell(1, Some("rush order"), false), cell(3, None, false)],
            },
            PendingRow {
                row: RowId::Added(0),
                mark: 'A',
                cells: vec![
                    cell(0, None, true),
                    cell(1, Some("new"), false),
                    cell(2, None, true),
                    cell(3, Some("0x0A0B"), false),
                ],
            },
        ],
    };
    for (name, id) in [
        ("table.set.result.json", 19),
        ("table.add.result.json", 21),
        ("table.delete.result.json", 22),
        ("table.revert.result.json", 23),
        ("table.undo.result.json", 24),
    ] {
        golden(name, &answer(id, &pending));
    }
    golden("table.discard.result.json", &answer(25, Pending::default()));
    golden(
        "table.preview.result.json",
        &answer(
            26,
            PreviewResult {
                statements: vec![
                    Change {
                        kind: ChangeKind::Update,
                        sql: "update `shop`.`orders` set `note` = 'rush order', `flags` = NULL \
                              where `id` = 13"
                            .into(),
                    },
                    Change {
                        kind: ChangeKind::Delete,
                        sql: "delete from `shop`.`orders` where `id` = 4".into(),
                    },
                    Change {
                        kind: ChangeKind::Insert,
                        sql: "insert into `shop`.`orders` (`note`, `flags`) values ('new', 0x0A0B)"
                            .into(),
                    },
                ],
            },
        ),
    );
    golden(
        "table.apply.result.json",
        &answer(
            27,
            View {
                view: 5,
                columns: vec![Column {
                    name: "id".into(),
                    column_type: "int unsigned".into(),
                    nullable: false,
                    auto_increment: true,
                    generated: false,
                    binary: false,
                    locked: None,
                }],
                key: vec![0],
                read_only: None,
                estimated_rows: Some(1200),
                sql: "select `id` from `shop`.`orders`\norder by \nid\n, `id`".into(),
                rows: Rows {
                    rows: vec![vec![Some("1".into())]],
                    cut: Vec::new(),
                    ..rows.clone()
                },
                pending: Pending::default(),
                tx: Some(Tx {
                    manual: true,
                    open: true,
                }),
            },
        ),
    );
}

fn query_goldens() {
    let requests = [
        (
            "query.run.request.json",
            30,
            run_request(2, "select * from orders;\nselect 2", Some(23), false),
        ),
        (
            "query.run.confirmed.request.json",
            31,
            run_request(2, "delete from orders", None, true),
        ),
        (
            "query.run.binds.request.json",
            34,
            Request::QueryRun(RunParams {
                session: 2,
                text: "select * from orders where id = $1 or note = $2".into(),
                at: None,
                confirmed: true,
                binds: Some(
                    [
                        ("$1".to_owned(), Some("42".to_owned())),
                        ("$2".to_owned(), None),
                    ]
                    .into(),
                ),
            }),
        ),
        (
            "query.rows.request.json",
            32,
            Request::QueryRows(ResultRowsParams {
                result: 9,
                from: 100,
                count: 500,
            }),
        ),
        (
            "query.cell.request.json",
            33,
            Request::QueryCell(ResultCellParams {
                result: 9,
                row: 0,
                column: 1,
                offset: 262_144,
            }),
        ),
        (
            "query.close.request.json",
            34,
            Request::QueryClose(ResultParams { result: 9 }),
        ),
        (
            "query.cancel.request.json",
            35,
            Request::QueryCancel(SessionParams { session: 2 }),
        ),
        (
            "query.split.request.json",
            135,
            Request::QuerySplit(SplitParams {
                session: 2,
                text: "select * from orders;\nselect 2".into(),
            }),
        ),
        (
            "tx.mode.request.json",
            36,
            Request::TxMode(TxModeParams {
                session: 2,
                manual: false,
            }),
        ),
        (
            "tx.commit.request.json",
            37,
            Request::TxCommit(SessionParams { session: 2 }),
        ),
        (
            "tx.rollback.request.json",
            38,
            Request::TxRollback(SessionParams { session: 2 }),
        ),
        (
            "tx.state.request.json",
            39,
            Request::TxState(SessionParams { session: 2 }),
        ),
        (
            "session.use.request.json",
            40,
            use_request(2, "shop_archive"),
        ),
        (
            "table.apply.confirmed.request.json",
            41,
            apply_request(5, true),
        ),
    ];
    for (name, id, request) in requests {
        golden_request(name, id, request);
    }

    let column = |name: &str, ty: &str| ResultColumn {
        name: name.into(),
        type_name: ty.into(),
    };
    let rows = Rows {
        from: 0,
        rows: vec![vec![Some("1".into()), Some("x".repeat(200)), None]],
        cut: vec![(0, 1)],
        loaded: 500,
        end: false,
        capped: false,
    };
    golden(
        "query.run.result.json",
        &answer(
            30,
            Run {
                confirm: None,
                binds: None,
                statements: vec![
                    Statement {
                        text: "insert into orders (note) values ('rush')".into(),
                        elapsed_ms: 3,
                        error: None,
                        results: vec![ResultSet {
                            result: None,
                            columns: Vec::new(),
                            affected_rows: Some(1),
                            rows: None,
                        }],
                        messages: Vec::new(),
                    },
                    Statement {
                        text: "select id, note, total from orders".into(),
                        elapsed_ms: 41,
                        error: None,
                        results: vec![ResultSet {
                            result: Some(9),
                            columns: vec![
                                column("id", "LONG"),
                                column("note", "BLOB"),
                                column("total", "NEWDECIMAL"),
                            ],
                            affected_rows: None,
                            rows: Some(rows.clone()),
                        }],
                        messages: Vec::new(),
                    },
                    Statement {
                        text: "select nope from orders".into(),
                        elapsed_ms: 1,
                        error: Some(
                            "ERROR 1054 (42S22): Unknown column 'nope' in 'field list'".into(),
                        ),
                        results: Vec::new(),
                        messages: Vec::new(),
                    },
                ],
                tx: Tx {
                    manual: true,
                    open: true,
                },
                stopped: false,
            },
        ),
    );
    golden(
        "query.run.confirm.result.json",
        &answer(
            31,
            Run {
                binds: None,
                confirm: Some(Confirm {
                    text: "DELETE without WHERE deletes every row of the table.".into(),
                    statements: vec!["delete from orders".into()],
                    danger: true,
                }),
                statements: Vec::new(),
                tx: Tx {
                    manual: false,
                    open: false,
                },
                stopped: false,
            },
        ),
    );
    golden(
        "query.run.binds.result.json",
        &answer(
            34,
            Run {
                confirm: None,
                binds: Some(vec!["$1".into(), "$2".into()]),
                statements: Vec::new(),
                tx: Tx {
                    manual: false,
                    open: false,
                },
                stopped: false,
            },
        ),
    );
    golden(
        "query.rows.result.json",
        &answer(
            32,
            Rows {
                from: 100,
                rows: vec![vec![Some("101".into()), Some("late".into()), None]],
                cut: Vec::new(),
                loaded: 101,
                end: true,
                capped: false,
            },
        ),
    );
    golden(
        "query.cell.result.json",
        &answer(
            33,
            CellResult {
                text: "…the rest of the note".into(),
                more: false,
            },
        ),
    );
    golden("query.close.result.json", &answer(34, Empty {}));
    golden("query.cancel.result.json", &answer(35, Empty {}));
    golden(
        "query.split.result.json",
        &answer(
            135,
            SplitResult {
                statements: vec![[0, 20], [22, 30]],
            },
        ),
    );
    for (name, id, open) in [
        ("tx.mode.result.json", 36, false),
        ("tx.commit.result.json", 37, false),
        ("tx.rollback.result.json", 38, false),
        ("tx.state.result.json", 39, true),
    ] {
        let manual = name != "tx.mode.result.json";
        golden(name, &answer(id, Tx { manual, open }));
    }
    golden(
        "session.use.result.json",
        &answer(
            40,
            Session {
                session: 2,
                project: "/home/me/shop".into(),
                connection: "shop_dev".into(),
                name: "Shop development".into(),
                engine: Engine::Mysql,
                server_version: "MySQL 8.4.3".into(),
                read_only: false,
                environment: Environment::Development,
                capabilities: Capabilities::SQL,
                manual: false,
                schema: Some("shop_archive".into()),
            },
        ),
    );
    for (name, code, message) in [
        (
            "busy.json",
            ErrorCode::Busy,
            "the session is running statements",
        ),
        (
            "confirm_required.json",
            ErrorCode::ConfirmRequired,
            "Changes data on a production connection: confirm the statements first.",
        ),
        (
            "transaction_open.json",
            ErrorCode::TransactionOpen,
            "Commit or roll back before switching to Auto: the session has uncommitted changes.",
        ),
        (
            "no_result.json",
            ErrorCode::NoResult,
            "no such query result",
        ),
    ] {
        golden(
            name,
            &Response {
                id: Some(42),
                outcome: Outcome::Error(RemoteError::new(code, message)),
            },
        );
    }
}

on_both! {
    a_buffer_stops_at_its_first_error => mysql_a_buffer_stops_at_its_first_error, mariadb_a_buffer_stops_at_its_first_error;
    at_runs_only_the_statement_under_the_offset => mysql_at_runs_only_one_statement, mariadb_at_runs_only_one_statement;
    results_page_on_the_desktop_until_closed => mysql_results_page_on_the_desktop, mariadb_results_page_on_the_desktop;
    a_procedure_gives_each_result_set => mysql_a_procedure_gives_each_result_set, mariadb_a_procedure_gives_each_result_set;
    cancel_stops_a_running_statement => mysql_cancel_stops_a_running_statement, mariadb_cancel_stops_a_running_statement;
    dangerous_statements_wait_for_confirming => mysql_dangerous_statements_wait_for_confirming, mariadb_dangerous_statements_wait_for_confirming;
    manual_mode_holds_changes_until_commit => mysql_manual_mode_holds_changes_until_commit, mariadb_manual_mode_holds_changes_until_commit;
    production_starts_manual_and_apply_needs_confirming => mysql_production_starts_manual, mariadb_production_starts_manual;
    session_use_switches_the_schema => mysql_session_use_switches_the_schema, mariadb_session_use_switches_the_schema;
    runs_are_recorded_unless_history_is_off => mysql_runs_are_recorded, mariadb_runs_are_recorded;
}

async fn run_text(phone: &mut Client, session: u64, text: &str) -> Run {
    result(phone.call(run_request(session, text, None, false)).await)
}

fn tx_request(f: fn(SessionParams) -> Request, session: u64) -> Request {
    f(SessionParams { session })
}

async fn a_buffer_stops_at_its_first_error(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_run",
        "CREATE TABLE remote_run (id INT PRIMARY KEY)",
    )
    .await;
    let text = "INSERT INTO remote_run VALUES (1);\n\
                SELECT id FROM remote_run WHERE SLEEP(0.1) = 0;\n\
                SELECT nope FROM remote_run;\n\
                INSERT INTO remote_run VALUES (2)";
    let ran = run_text(&mut phone, s, text).await;
    assert!(ran.confirm.is_none() && !ran.stopped);
    let [insert, select, failed] = &ran.statements[..] else {
        panic!("expected three statements, got {:?}", ran.statements);
    };
    assert!(insert.text.starts_with("INSERT INTO remote_run VALUES (1)"));
    assert_eq!(insert.error, None);
    assert_eq!(insert.results[0].affected_rows, Some(1));
    assert_eq!(select.error, None);
    assert!(select.elapsed_ms >= 100, "{}", select.elapsed_ms);
    let set = &select.results[0];
    assert_eq!(set.columns[0].name, "id");
    let rows = set.rows.as_ref().unwrap();
    assert_eq!(rows.rows, [texts(&["1"])]);
    assert!(rows.end);
    assert!(failed.error.as_deref().unwrap().contains("nope"));
    assert!(failed.results.is_empty());
    assert_eq!(read_back(&*admin, "remote_run").await, [texts(&["1"])]);
    assert_eq!(
        ran.tx,
        Tx {
            manual: false,
            open: false
        }
    );

    run(&*admin, "DROP TABLE remote_run").await;
}

async fn at_runs_only_the_statement_under_the_offset(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_at",
        "CREATE TABLE remote_at (id INT)",
    )
    .await;
    let text = "SELECT 1 AS a;\nSELECT 2 AS b;\nSELECT 3 AS c";
    let at = text.find("2 AS b").unwrap();
    let ran: Run = result(phone.call(run_request(s, text, Some(at), false)).await);
    assert_eq!(ran.statements.len(), 1);
    assert_eq!(ran.statements[0].results[0].columns[0].name, "b");

    run(&*admin, "DROP TABLE remote_at").await;
}

async fn results_page_on_the_desktop_until_closed(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_many",
        "CREATE TABLE remote_many (id INT PRIMARY KEY, note TEXT)",
    )
    .await;
    let values: Vec<String> = (1..=1200)
        .map(|i| {
            let note = if i == 1 {
                "x".repeat(1000)
            } else {
                "short".into()
            };
            format!("({i}, '{note}')")
        })
        .collect();
    run(
        &*admin,
        &format!("INSERT INTO remote_many VALUES {}", values.join(", ")),
    )
    .await;
    let select = "SELECT id, note FROM remote_many ORDER BY id";
    let ran = run_text(&mut phone, s, select).await;
    let set = &ran.statements[0].results[0];
    let id = set.result.unwrap();
    let first = set.rows.clone().unwrap();
    assert_eq!(first.rows.len(), 100);
    assert!(!first.end);
    assert_eq!(first.cut, [(0, 1)]);

    let mut ids: Vec<String> = firsts(&first).iter().map(|s| (*s).to_owned()).collect();
    loop {
        let rows: Rows = result(phone.call(result_rows(id, ids.len(), 500)).await);
        ids.extend(firsts(&rows).iter().map(|s| (*s).to_owned()));
        if rows.end {
            assert_eq!(rows.loaded, 1200);
            assert!(!rows.capped);
            break;
        }
    }
    let expected: Vec<String> = (1..=1200).map(|i| i.to_string()).collect();
    assert_eq!(ids, expected);
    let cell = Request::QueryCell(ResultCellParams {
        result: id,
        row: 0,
        column: 1,
        offset: 0,
    });
    let cell: CellResult = result(phone.call(cell).await);
    assert_eq!((cell.text.len(), cell.more), (1000, false));

    // A result still paging stops when the session is needed, keeping its rows.
    let ran = run_text(&mut phone, s, select).await;
    let paging = ran.statements[0].results[0].result.unwrap();
    let _ = run_text(&mut phone, s, "SELECT 1").await;
    let rows: Rows = result(phone.call(result_rows(paging, 100, 500)).await);
    assert_eq!(rows.loaded, 500);
    assert!(rows.end && rows.capped);
    // So does one the tree or a transaction call needs.
    let ran = run_text(&mut phone, s, select).await;
    let paging = ran.statements[0].results[0].result.unwrap();
    let _: Tx = result(phone.call(tx_request(Request::TxState, s)).await);
    let rows: Rows = result(phone.call(result_rows(paging, 400, 500)).await);
    assert!(rows.end && rows.capped);

    let close = Request::QueryClose(ResultParams { result: id });
    let _: Empty = result(phone.call(close).await);
    assert_eq!(
        error(phone.call(result_rows(id, 0, 10)).await),
        ErrorCode::NoResult
    );

    run(&*admin, "DROP TABLE remote_many").await;
}

async fn a_procedure_gives_each_result_set(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_proc",
        "CREATE TABLE remote_proc (id INT)",
    )
    .await;
    run(&*admin, "DROP PROCEDURE IF EXISTS remote_two_sets").await;
    run(
        &*admin,
        "CREATE PROCEDURE remote_two_sets() BEGIN SELECT 1 AS a; SELECT 2 AS b, 3 AS c; END",
    )
    .await;
    let ran = run_text(&mut phone, s, "CALL remote_two_sets()").await;
    let sets: Vec<Vec<String>> = ran.statements[0]
        .results
        .iter()
        .filter(|r| r.result.is_some())
        .map(|r| r.columns.iter().map(|c| c.name.clone()).collect())
        .collect();
    assert_eq!(sets, [vec!["a"], vec!["b", "c"]]);

    run(&*admin, "DROP PROCEDURE remote_two_sets").await;
    run(&*admin, "DROP TABLE remote_proc").await;
}

async fn cancel_stops_a_running_statement(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![engine(port)]);
    let (server, mut phone, paired) = paired(dir.path()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    let s = session.session;
    let mut second = Client::connect(&server).await;
    let _: HelloResult = result(second.hello(&paired.token).await);

    let started = Instant::now();
    let id = phone
        .send(run_request(s, "SELECT SLEEP(30);\nSELECT 2", None, false))
        .await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!(
        error(second.call(run_request(s, "SELECT 1", None, false)).await),
        ErrorCode::Busy
    );
    assert_eq!(
        error(second.call(tx_request(Request::TxCommit, s)).await),
        ErrorCode::Busy
    );
    let _: Empty = result(second.call(tx_request(Request::QueryCancel, s)).await);
    let response = phone.recv().await.expect("the run answers");
    assert!(started.elapsed() < Duration::from_secs(5));
    assert_eq!(response.id, Some(id));
    let ran: Run = result(response.outcome);
    assert!(ran.stopped);
    assert_eq!(ran.statements.len(), 1);
    // The session is free again.
    let ran = run_text(&mut phone, s, "SELECT 1").await;
    assert_eq!(ran.statements.len(), 1);
}

async fn dangerous_statements_wait_for_confirming(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_danger",
        "CREATE TABLE remote_danger (id INT)",
    )
    .await;
    run(&*admin, "INSERT INTO remote_danger VALUES (1), (2)").await;
    let text = "DELETE FROM remote_danger";
    let ran = run_text(&mut phone, s, text).await;
    let confirm = ran.confirm.unwrap();
    assert!(confirm.danger);
    assert!(confirm.text.contains("without WHERE"), "{}", confirm.text);
    assert_eq!(confirm.statements, [text]);
    assert!(ran.statements.is_empty());
    assert_eq!(read_back(&*admin, "remote_danger").await.len(), 2);

    let ran: Run = result(phone.call(run_request(s, text, None, true)).await);
    assert!(ran.confirm.is_none());
    assert_eq!(ran.statements[0].results[0].affected_rows, Some(2));
    assert!(read_back(&*admin, "remote_danger").await.is_empty());

    run(&*admin, "DROP TABLE remote_danger").await;
}

async fn manual_mode_holds_changes_until_commit(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_tx",
        "CREATE TABLE remote_tx (id INT PRIMARY KEY)",
    )
    .await;
    let mode = |manual| Request::TxMode(TxModeParams { session: s, manual });
    let tx: Tx = result(phone.call(mode(true)).await);
    assert_eq!(
        tx,
        Tx {
            manual: true,
            open: false
        }
    );
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert!(list.sessions[0].manual);

    let ran = run_text(&mut phone, s, "INSERT INTO remote_tx VALUES (1)").await;
    assert_eq!(
        ran.tx,
        Tx {
            manual: true,
            open: true
        }
    );
    assert!(read_back(&*admin, "remote_tx").await.is_empty());
    let tx: Tx = result(phone.call(tx_request(Request::TxState, s)).await);
    assert!(tx.open);
    assert_eq!(
        error(phone.call(mode(false)).await),
        ErrorCode::TransactionOpen
    );
    let tx: Tx = result(phone.call(tx_request(Request::TxCommit, s)).await);
    assert_eq!(
        tx,
        Tx {
            manual: true,
            open: false
        }
    );
    assert_eq!(read_back(&*admin, "remote_tx").await, [texts(&["1"])]);

    let ran = run_text(&mut phone, s, "INSERT INTO remote_tx VALUES (2)").await;
    assert!(ran.tx.open);
    let tx: Tx = result(phone.call(tx_request(Request::TxRollback, s)).await);
    assert!(!tx.open);
    assert_eq!(read_back(&*admin, "remote_tx").await, [texts(&["1"])]);
    let tx: Tx = result(phone.call(mode(false)).await);
    assert_eq!(
        tx,
        Tx {
            manual: false,
            open: false
        }
    );

    run(&*admin, "DROP TABLE remote_tx").await;
}

async fn production_starts_manual_and_apply_needs_confirming(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let config = ConnectionConfig {
        environment: Environment::Production,
        ..engine(port)
    };
    let (_server, mut phone, s, admin) = on_connection(
        dir.path(),
        config,
        "remote_prod",
        "CREATE TABLE remote_prod (id INT PRIMARY KEY, name VARCHAR(20))",
    )
    .await;
    run(&*admin, "INSERT INTO remote_prod VALUES (1, 'a')").await;
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert!(list.sessions[0].manual);
    let ran = run_text(&mut phone, s, "INSERT INTO remote_prod VALUES (2, 'b')").await;
    assert!(ran.confirm.unwrap().text.contains("production"));

    let view: View = result(phone.call(table_open(s, "remote_prod", "", "id")).await);
    let v = view.view;
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(0), 1, Some("A")))
            .await,
    );
    assert_eq!(
        error(phone.call(apply_request(v, false)).await),
        ErrorCode::ConfirmRequired
    );
    let applied: View = result(phone.call(apply_request(v, true)).await);
    assert_eq!(applied.rows.rows, [texts(&["1", "A"])]);
    assert_eq!(
        applied.tx,
        Some(Tx {
            manual: true,
            open: true
        })
    );
    assert_eq!(
        read_back(&*admin, "remote_prod").await,
        [texts(&["1", "a"])]
    );
    let _: Tx = result(phone.call(tx_request(Request::TxCommit, s)).await);
    assert_eq!(
        read_back(&*admin, "remote_prod").await,
        [texts(&["1", "A"])]
    );

    run(&*admin, "DROP TABLE remote_prod").await;
}

async fn session_use_switches_the_schema(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_use",
        "CREATE TABLE remote_use (id INT)",
    )
    .await;
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert_eq!(list.sessions[0].schema.as_deref(), Some("deadlock"));
    let session: Session = result(phone.call(use_request(s, "information_schema")).await);
    assert_eq!(session.schema.as_deref(), Some("information_schema"));
    let ran = run_text(&mut phone, s, "SELECT DATABASE()").await;
    let rows = ran.statements[0].results[0].rows.clone().unwrap();
    assert_eq!(firsts(&rows), ["information_schema"]);
    assert_eq!(
        error(phone.call(use_request(s, "remote_no_such_schema")).await),
        ErrorCode::BadSql
    );
    // A typed USE moves it too.
    let _ = run_text(&mut phone, s, "USE deadlock").await;
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    assert_eq!(list.sessions[0].schema.as_deref(), Some("deadlock"));

    run(&*admin, "DROP TABLE remote_use").await;
}

async fn runs_are_recorded_unless_history_is_off(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = on_engine(
        dir.path(),
        port,
        "remote_history",
        "CREATE TABLE remote_history (id INT)",
    )
    .await;
    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    let root = PathBuf::from(&list.sessions[0].project);
    let recorded = || {
        let history = History::open(&config(dir.path()).history).unwrap();
        history
            .page(&root, &Filter::default(), None, 10)
            .unwrap()
            .into_iter()
            .map(|e| (e.statement, e.outcome))
            .collect::<Vec<_>>()
    };
    let _ = run_text(&mut phone, s, "SELECT 1 AS remote_kept").await;
    let _ = run_text(&mut phone, s, "SELECT nope").await;
    let got = recorded();
    assert_eq!(got.len(), 2, "{got:?}");
    assert_eq!(got[1].0, "SELECT 1 AS remote_kept");
    assert_eq!(
        got[1].1,
        HistoryOutcome::Rows {
            count: 1,
            more: false
        }
    );
    assert!(matches!(&got[0].1, HistoryOutcome::Failed { .. }));

    let settings = Settings {
        keep_history: false,
        ..Settings::default()
    };
    settings.save(&config(dir.path()).settings).unwrap();
    let _ = run_text(&mut phone, s, "SELECT 2 AS remote_not_kept").await;
    assert_eq!(recorded().len(), 2);

    run(&*admin, "DROP TABLE remote_history").await;
}

fn file(project: &str, path: &str) -> FileParams {
    FileParams {
        project: project.into(),
        path: path.into(),
    }
}

fn write_request(project: &str, path: &str, text: &str, modified: Option<u64>) -> Request {
    Request::FilesWrite(WriteParams {
        project: project.into(),
        path: path.into(),
        text: text.into(),
        modified,
    })
}

fn create_request(project: &str, path: &str, dir: bool) -> Request {
    Request::FilesCreate(CreateParams {
        project: project.into(),
        path: path.into(),
        dir,
    })
}

fn rename_request(project: &str, from: &str, to: &str) -> Request {
    Request::FilesRename(RenameParams {
        project: project.into(),
        from: from.into(),
        to: to.into(),
    })
}

async fn listed(client: &mut Client, project: &str) -> Vec<(String, bool)> {
    let list: FilesResult = result(
        client
            .call(Request::FilesList(ProjectParams {
                project: project.into(),
            }))
            .await,
    );
    assert!(!list.capped);
    list.entries.into_iter().map(|e| (e.path, e.dir)).collect()
}

fn put(root: &Path, files: &[&str]) {
    for f in files {
        let path = root.join(f);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, "select 1").unwrap();
    }
}

#[tokio::test]
async fn files_list_shows_sql_files_and_their_folders_only() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    put(
        Path::new(&path),
        &[
            "seed.sql",
            "notes.txt",
            "reports/daily.sql",
            "reports/deep/x.sql",
            "docs/readme.md",
            ".deadlock/consoles/local.sql",
        ],
    );
    let (_server, mut client, _) = paired(dir.path()).await;
    let pairs = |v: &[(&str, bool)]| -> Vec<(String, bool)> {
        v.iter().map(|(p, d)| ((*p).to_owned(), *d)).collect()
    };
    assert_eq!(
        listed(&mut client, &path).await,
        pairs(&[
            ("reports", true),
            ("reports/deep", true),
            ("reports/deep/x.sql", false),
            ("reports/daily.sql", false),
            ("seed.sql", false),
        ])
    );
}

#[tokio::test]
async fn files_read_write_and_refuse_a_stale_write() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    put(Path::new(&path), &["q.sql"]);
    let (_server, mut client, _) = paired(dir.path()).await;

    let read: TextResult = result(client.call(Request::FilesRead(file(&path, "q.sql"))).await);
    assert_eq!(read.text, "select 1");
    let seen = read.modified.unwrap();
    let wrote: ModifiedResult = result(
        client
            .call(write_request(&path, "q.sql", "select 2", Some(seen)))
            .await,
    );
    let back: TextResult = result(client.call(Request::FilesRead(file(&path, "q.sql"))).await);
    assert_eq!(
        (back.text.as_str(), back.modified),
        ("select 2", Some(wrote.modified))
    );

    let stale = write_request(&path, "q.sql", "select 3", Some(wrote.modified - 1));
    assert_eq!(error(client.call(stale).await), ErrorCode::Stale);
    let on_disk = std::fs::read_to_string(Path::new(&path).join("q.sql")).unwrap();
    assert_eq!(on_disk, "select 2");
    let _: ModifiedResult = result(
        client
            .call(write_request(&path, "q.sql", "select 3", None))
            .await,
    );
    let on_disk = std::fs::read_to_string(Path::new(&path).join("q.sql")).unwrap();
    assert_eq!(on_disk, "select 3");

    let missing = Request::FilesRead(file(&path, "gone.sql"));
    assert_eq!(error(client.call(missing).await), ErrorCode::NotFound);
    std::fs::write(Path::new(&path).join("big.sql"), vec![b' '; (4 << 20) + 1]).unwrap();
    let big = Request::FilesRead(file(&path, "big.sql"));
    assert_eq!(error(client.call(big).await), ErrorCode::TooLarge);
}

#[tokio::test]
async fn files_create_rename_and_delete() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let root = PathBuf::from(&path);
    let (_server, mut client, _) = paired(dir.path()).await;

    let _: ModifiedResult = result(client.call(create_request(&path, "new.sql", false)).await);
    let _: ModifiedResult = result(client.call(create_request(&path, "drafts", true)).await);
    assert_eq!(std::fs::read_to_string(root.join("new.sql")).unwrap(), "");
    for again in [
        create_request(&path, "new.sql", false),
        create_request(&path, "drafts", true),
    ] {
        assert_eq!(error(client.call(again).await), ErrorCode::Exists);
    }
    let orphan = create_request(&path, "nowhere/x.sql", false);
    assert_eq!(error(client.call(orphan).await), ErrorCode::NotFound);
    // A folder made here is listed while still empty.
    assert_eq!(
        listed(&mut client, &path).await,
        [("drafts".to_owned(), true), ("new.sql".to_owned(), false)]
    );

    let _: Empty = result(
        client
            .call(rename_request(&path, "new.sql", "drafts/q.sql"))
            .await,
    );
    let _: Empty = result(client.call(rename_request(&path, "drafts", "kept")).await);
    assert!(root.join("kept/q.sql").is_file());
    let _: ModifiedResult = result(client.call(create_request(&path, "other.sql", false)).await);
    let taken = rename_request(&path, "other.sql", "kept/q.sql");
    assert_eq!(error(client.call(taken).await), ErrorCode::Exists);
    let not_sql = rename_request(&path, "other.sql", "other.txt");
    assert_eq!(error(client.call(not_sql).await), ErrorCode::BadParams);

    let _: Empty = result(
        client
            .call(Request::FilesDelete(file(&path, "other.sql")))
            .await,
    );
    let _: Empty = result(client.call(Request::FilesDelete(file(&path, "kept"))).await);
    assert!(!root.join("other.sql").exists());
    assert!(!root.join("kept").exists());
    assert!(listed(&mut client, &path).await.is_empty());
}

#[tokio::test]
async fn files_paths_that_leave_the_project_are_bad_params() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let root = PathBuf::from(&path);
    put(&root, &["notes.txt"]);
    put(dir.path(), &["outside/secret.sql"]);
    #[cfg(unix)]
    std::os::unix::fs::symlink(dir.path().join("outside"), root.join("out")).unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;

    let mut bad = vec![
        "../x.sql",
        "/etc/passwd",
        "a/../../x.sql",
        ".deadlock/project.toml",
        "notes.txt",
    ];
    if cfg!(unix) {
        bad.push("out/secret.sql");
    }
    for rel in bad {
        let read = Request::FilesRead(file(&path, rel));
        assert_eq!(
            error(client.call(read).await),
            ErrorCode::BadParams,
            "{rel}"
        );
        let write = write_request(&path, rel, "x", None);
        assert_eq!(
            error(client.call(write).await),
            ErrorCode::BadParams,
            "{rel}"
        );
    }
    assert_eq!(
        std::fs::read_to_string(dir.path().join("outside/secret.sql")).unwrap(),
        "select 1"
    );
    let delete = Request::FilesDelete(file(&path, "notes.txt"));
    assert_eq!(error(client.call(delete).await), ErrorCode::BadParams);

    let other = tempfile::tempdir().unwrap();
    let elsewhere = other.path().to_str().unwrap();
    let list = Request::FilesList(ProjectParams {
        project: elsewhere.into(),
    });
    assert_eq!(error(client.call(list).await), ErrorCode::NotFound);
    let read = Request::FilesRead(file(elsewhere, "q.sql"));
    assert_eq!(error(client.call(read).await), ErrorCode::NotFound);
}

#[tokio::test]
async fn a_console_reads_empty_until_written() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let (_server, mut client, _) = paired(dir.path()).await;
    let read = |connection: &str| {
        Request::ConsoleRead(ConsoleParams {
            project: path.clone(),
            connection: connection.into(),
        })
    };
    let write = |text: &str, modified: Option<u64>| {
        Request::ConsoleWrite(ConsoleWriteParams {
            project: path.clone(),
            connection: "local".into(),
            text: text.into(),
            modified,
        })
    };

    let empty: TextResult = result(client.call(read("local")).await);
    assert_eq!((empty.text.as_str(), empty.modified), ("", None));
    let wrote: ModifiedResult = result(client.call(write("select 1", None)).await);
    let back: TextResult = result(client.call(read("local")).await);
    assert_eq!(
        (back.text.as_str(), back.modified),
        ("select 1", Some(wrote.modified))
    );
    let file = Path::new(&path).join(".deadlock/consoles/local.sql");
    assert_eq!(std::fs::read_to_string(&file).unwrap(), "select 1");
    let stale = write("select 2", Some(wrote.modified - 1));
    assert_eq!(error(client.call(stale).await), ErrorCode::Stale);
    assert_eq!(std::fs::read_to_string(&file).unwrap(), "select 1");
    assert_eq!(error(client.call(read("../x")).await), ErrorCode::BadParams);
}

#[tokio::test]
async fn history_pages_with_the_desktops_filter_and_clears() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let mut history = History::open(&config(dir.path()).history).unwrap();
    for (statement, outcome) in [
        (
            "select 1",
            HistoryOutcome::Rows {
                count: 1,
                more: false,
            },
        ),
        (
            "select nope",
            HistoryOutcome::Failed {
                code: Some("Error 1054".into()),
                message: "Unknown column".into(),
            },
        ),
        ("delete from t", HistoryOutcome::Affected(3)),
    ] {
        let entry = HistoryEntry {
            id: 0,
            at: 1_700_000_000,
            connection_id: "local".into(),
            connection_name: "Local MySQL".into(),
            statement: statement.into(),
            duration_ms: 4,
            outcome,
        };
        history
            .record(Path::new(&path), Engine::Mysql, &entry)
            .unwrap();
    }
    let (_server, mut client, _) = paired(dir.path()).await;
    let page = |filter: Filter, before: Option<i64>| {
        Request::HistoryPage(HistoryParams {
            project: path.clone(),
            filter,
            before,
        })
    };

    let all: HistoryResult = result(client.call(page(Filter::default(), None)).await);
    let statements: Vec<_> = all.entries.iter().map(|e| e.statement.as_str()).collect();
    assert_eq!(statements, ["delete from t", "select nope", "select 1"]);
    assert!(!all.more);
    let failed = Filter {
        failed: true,
        ..Filter::default()
    };
    let got: HistoryResult = result(client.call(page(failed, None)).await);
    assert_eq!(got.entries.len(), 1);
    assert_eq!(got.entries[0].statement, "select nope");
    let text = Filter {
        text: "SELECT".into(),
        ..Filter::default()
    };
    let got: HistoryResult = result(client.call(page(text, Some(all.entries[1].id))).await);
    let statements: Vec<_> = got.entries.iter().map(|e| e.statement.as_str()).collect();
    assert_eq!(statements, ["select 1"]);

    let clear = Request::HistoryClear(ProjectParams {
        project: path.clone(),
    });
    let _: Empty = result(client.call(clear).await);
    let none: HistoryResult = result(client.call(page(Filter::default(), None)).await);
    assert!(none.entries.is_empty());
}

#[tokio::test]
async fn format_and_settings_get_follow_the_settings_file() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let text = "select a, b from t where c = 1";
    let format = || {
        Request::Format(FormatParams {
            text: text.into(),
            engine: Engine::Mysql,
        })
    };

    let got: FormatResult = result(client.call(format()).await);
    assert_eq!(
        got.text,
        deadlock_core::format::sql(text, &Settings::default())
    );
    let got: SettingsResult = result(client.call(Request::SettingsGet).await);
    assert_eq!(
        got,
        SettingsResult {
            tx_manual: false,
            ask_dangerous: true,
            keep_history: true,
        }
    );

    let settings = Settings {
        indent: Indent::Tab,
        keyword_case: KeywordCase::Upper,
        tx_mode: TxDefault::Manual,
        ask_dangerous: false,
        keep_history: false,
        ..Settings::default()
    };
    settings.save(&config(dir.path()).settings).unwrap();
    let got: FormatResult = result(client.call(format()).await);
    assert_eq!(got.text, "SELECT\n\ta,\n\tb\nFROM\n\tt\nWHERE\n\tc = 1");
    assert_eq!(got.text, deadlock_core::format::sql(text, &settings));
    let got: SettingsResult = result(client.call(Request::SettingsGet).await);
    assert_eq!(
        got,
        SettingsResult {
            tx_manual: true,
            ask_dangerous: false,
            keep_history: false,
        }
    );
}

fn files_goldens() {
    let project = "/home/me/shop";
    let console = |text: &str, modified| ConsoleWriteParams {
        project: project.into(),
        connection: "shop_dev".into(),
        text: text.into(),
        modified,
    };
    let requests = [
        (
            "files.list.request.json",
            50,
            Request::FilesList(ProjectParams {
                project: project.into(),
            }),
        ),
        (
            "files.read.request.json",
            51,
            Request::FilesRead(file(project, "reports/daily.sql")),
        ),
        (
            "files.write.request.json",
            52,
            write_request(
                project,
                "reports/daily.sql",
                "select * from orders\n",
                Some(1_764_000_000_123),
            ),
        ),
        (
            "files.create.request.json",
            53,
            create_request(project, "reports/weekly.sql", false),
        ),
        (
            "files.create.dir.request.json",
            54,
            create_request(project, "drafts", true),
        ),
        (
            "files.rename.request.json",
            55,
            rename_request(project, "reports/weekly.sql", "drafts/weekly.sql"),
        ),
        (
            "files.delete.request.json",
            56,
            Request::FilesDelete(file(project, "drafts")),
        ),
        (
            "console.read.request.json",
            57,
            Request::ConsoleRead(ConsoleParams {
                project: project.into(),
                connection: "shop_dev".into(),
            }),
        ),
        (
            "console.write.request.json",
            58,
            Request::ConsoleWrite(console("select 1", Some(1_764_000_000_456))),
        ),
        (
            "history.page.request.json",
            59,
            Request::HistoryPage(HistoryParams {
                project: project.into(),
                filter: Filter {
                    text: "orders".into(),
                    connection: Some("shop_dev".into()),
                    failed: true,
                },
                before: Some(812),
            }),
        ),
        (
            "history.clear.request.json",
            60,
            Request::HistoryClear(ProjectParams {
                project: project.into(),
            }),
        ),
        (
            "format.request.json",
            61,
            Request::Format(FormatParams {
                text: "select id from orders where total > 10".into(),
                engine: Engine::Mysql,
            }),
        ),
        ("settings.get.request.json", 62, Request::SettingsGet),
    ];
    for (name, id, request) in requests {
        golden_request(name, id, request);
    }
    golden(
        "files.list.result.json",
        &answer(
            50,
            FilesResult {
                entries: vec![
                    FileEntry {
                        path: "reports".into(),
                        dir: true,
                        modified: 1_764_000_000_000,
                    },
                    FileEntry {
                        path: "reports/daily.sql".into(),
                        dir: false,
                        modified: 1_764_000_000_123,
                    },
                    FileEntry {
                        path: "seed.sql".into(),
                        dir: false,
                        modified: 1_763_000_000_000,
                    },
                ],
                capped: false,
            },
        ),
    );
    golden(
        "files.read.result.json",
        &answer(
            51,
            TextResult {
                text: "select * from orders\n".into(),
                modified: Some(1_764_000_000_123),
            },
        ),
    );
    for (name, id) in [
        ("files.write.result.json", 52),
        ("files.create.result.json", 53),
        ("console.write.result.json", 58),
    ] {
        golden(
            name,
            &answer(
                id,
                ModifiedResult {
                    modified: 1_764_000_000_789,
                },
            ),
        );
    }
    golden("files.rename.result.json", &answer(55, Empty {}));
    golden("files.delete.result.json", &answer(56, Empty {}));
    golden(
        "console.read.result.json",
        &answer(
            57,
            TextResult {
                text: String::new(),
                modified: None,
            },
        ),
    );
    let entry = |id, statement: &str, outcome| HistoryEntry {
        id,
        at: 1_764_000_000,
        connection_id: "shop_dev".into(),
        connection_name: "Shop development".into(),
        statement: statement.into(),
        duration_ms: 12,
        outcome,
    };
    golden(
        "history.page.result.json",
        &answer(
            59,
            HistoryResult {
                entries: vec![
                    entry(
                        811,
                        "select * from orderz",
                        HistoryOutcome::Failed {
                            code: Some("Error 1146".into()),
                            message: "Table 'shop.orderz' doesn't exist".into(),
                        },
                    ),
                    entry(
                        810,
                        "select * from orders",
                        HistoryOutcome::Rows {
                            count: 200,
                            more: true,
                        },
                    ),
                    entry(
                        809,
                        "delete from orders where id = 4",
                        HistoryOutcome::Affected(1),
                    ),
                ],
                more: true,
            },
        ),
    );
    golden("history.clear.result.json", &answer(60, Empty {}));
    golden(
        "format.result.json",
        &answer(
            61,
            FormatResult {
                text: deadlock_core::format::sql(
                    "select id from orders where total > 10",
                    &Settings::default(),
                ),
            },
        ),
    );
    golden(
        "settings.get.result.json",
        &answer(
            62,
            SettingsResult {
                tx_manual: false,
                ask_dangerous: true,
                keep_history: true,
            },
        ),
    );
    for (name, code, message) in [
        (
            "stale.json",
            ErrorCode::Stale,
            "the file changed on the desktop since it was read",
        ),
        ("exists.json", ErrorCode::Exists, "that name is taken"),
        (
            "too_large.json",
            ErrorCode::TooLarge,
            "the file is over 4 MiB: open it on the desktop",
        ),
    ] {
        golden(
            name,
            &Response {
                id: Some(42),
                outcome: Outcome::Error(RemoteError::new(code, message)),
            },
        );
    }
}

/// `complete` with the caret where `marked` has its `|`.
fn complete_request(session: u64, marked: &str) -> Request {
    let offset = marked.find('|').unwrap();
    Request::Complete(CompleteParams {
        session,
        text: marked.replacen('|', "", 1),
        offset,
    })
}

#[tokio::test]
async fn complete_needs_the_devices_session_and_a_caret_on_a_character() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    assert_eq!(
        error(client.call(complete_request(7, "sel|")).await),
        ErrorCode::NoSession
    );
    for (text, offset) in [("select", 7), ("é", 1)] {
        let bad = Request::Complete(CompleteParams {
            session: 7,
            text: text.into(),
            offset,
        });
        assert_eq!(error(client.call(bad).await), ErrorCode::BadParams);
    }
    let refresh = Request::CompleteRefresh(SessionParams { session: 7 });
    assert_eq!(error(client.call(refresh).await), ErrorCode::NoSession);
}

#[tokio::test]
async fn words_lists_keywords_and_functions_for_every_engine() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    for engine in [
        Engine::Mysql,
        Engine::Mariadb,
        Engine::Oracle,
        Engine::Redis,
    ] {
        let words: WordsResult = result(client.call(Request::Words(WordsParams { engine })).await);
        assert!(words.keywords.iter().any(|k| k == "SELECT"), "{engine:?}");
        assert!(!words.functions.is_empty(), "{engine:?}");
    }
    let oracle: WordsResult = result(
        client
            .call(Request::Words(WordsParams {
                engine: Engine::Oracle,
            }))
            .await,
    );
    assert!(oracle.functions.iter().any(|f| f == "NVL"));
}

/// Asks until the catalog has loaded, at most [`WAIT`].
async fn completed(phone: &mut Client, session: u64, marked: &str) -> CompleteResult {
    let start = Instant::now();
    loop {
        let got: CompleteResult = result(phone.call(complete_request(session, marked)).await);
        if !got.loading {
            return got;
        }
        assert!(start.elapsed() < WAIT, "the catalog loads in time");
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
}

fn labels(got: &CompleteResult) -> Vec<&str> {
    got.items.iter().map(|i| i.label.as_str()).collect()
}

on_both! {
    complete_offers_the_sessions_tables_columns_and_keywords => mysql_complete_offers_tables_columns_and_keywords, mariadb_complete_offers_tables_columns_and_keywords;
    closing_a_session_mid_load_leaves_no_connection => mysql_closing_a_session_mid_load_leaves_no_connection, mariadb_closing_a_session_mid_load_leaves_no_connection;
}

async fn complete_offers_the_sessions_tables_columns_and_keywords(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, session, admin) = on_engine(
        dir.path(),
        port,
        "orders",
        "CREATE TABLE orders (id INT PRIMARY KEY, total DECIMAL(10,2))",
    )
    .await;
    run(&*admin, "DROP TABLE IF EXISTS order_lines").await;

    let first: CompleteResult = result(
        phone
            .call(complete_request(session, "select * from ord|"))
            .await,
    );
    assert!(first.loading, "the first call starts the catalog");
    let got = completed(&mut phone, session, "select * from ord|").await;
    assert_eq!(got.replace, [14, 17]);
    assert_eq!(
        got.items[0],
        Item {
            label: "orders".into(),
            insert: "orders".into(),
            detail: "table".into(),
            kind: ItemKind::Table,
        }
    );

    let got = completed(&mut phone, session, "select o.| from orders o").await;
    assert_eq!(labels(&got), ["id", "total"]);
    assert!(got.items.iter().all(|i| i.kind == ItemKind::Column));

    // The typed word's case wins; without one, the settings file's.
    let got = completed(&mut phone, session, "sel|").await;
    assert_eq!(got.items[0].insert, "select");
    let settings = Settings {
        keyword_case: KeywordCase::Upper,
        ..Settings::default()
    };
    settings.save(&config(dir.path()).settings).unwrap();
    let got = completed(&mut phone, session, "|").await;
    assert!(labels(&got).contains(&"AS"));
    assert!(
        got.items
            .iter()
            .all(|i| i.insert == i.insert.to_uppercase())
    );

    let got = completed(&mut phone, session, "select 'ord|'").await;
    assert!(got.items.is_empty());
    assert_eq!(got.replace, [11, 11]);

    run(&*admin, "CREATE TABLE order_lines (id INT PRIMARY KEY)").await;
    let got = completed(&mut phone, session, "select * from order_|").await;
    assert!(
        !labels(&got).contains(&"order_lines"),
        "the catalog is kept"
    );
    let refresh = Request::CompleteRefresh(SessionParams { session });
    let _: Empty = result(phone.call(refresh).await);
    let got = completed(&mut phone, session, "select * from order_|").await;
    assert_eq!(labels(&got), ["order_lines"]);

    run(&*admin, "DROP TABLE order_lines").await;
    run(&*admin, "DROP TABLE orders").await;
}

async fn closing_a_session_mid_load_leaves_no_connection(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (server, mut phone, session, admin) = on_engine(
        dir.path(),
        port,
        "remote_complete",
        "CREATE TABLE remote_complete (id INT PRIMARY KEY)",
    )
    .await;
    let driver = server.session_driver(session).unwrap();
    let id = driver.session_id().unwrap();
    drop(driver);
    assert!(processlist_on(port, id).await);

    let got: CompleteResult = result(
        phone
            .call(complete_request(session, "select * from |"))
            .await,
    );
    assert!(got.loading);
    let _: Empty = result(phone.call(close_request(session)).await);
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(!processlist_on(port, id).await);

    run(&*admin, "DROP TABLE remote_complete").await;
}

fn completion_goldens() {
    let requests = [
        (
            "complete.request.json",
            63,
            complete_request(2, "select o.to| from orders o"),
        ),
        (
            "complete.refresh.request.json",
            64,
            Request::CompleteRefresh(SessionParams { session: 2 }),
        ),
        (
            "words.request.json",
            65,
            Request::Words(WordsParams {
                engine: Engine::Mysql,
            }),
        ),
    ];
    for (name, id, request) in requests {
        golden_request(name, id, request);
    }
    golden(
        "complete.result.json",
        &answer(
            63,
            CompleteResult {
                replace: [9, 11],
                items: vec![Item {
                    label: "total".into(),
                    insert: "total".into(),
                    detail: "decimal(10,2)  orders".into(),
                    kind: ItemKind::Column,
                }],
                loading: false,
            },
        ),
    );
    golden("complete.refresh.result.json", &answer(64, Empty {}));
    golden(
        "words.result.json",
        &answer(
            65,
            WordsResult {
                keywords: vec!["SELECT".into(), "FROM".into()],
                functions: vec!["COUNT".into(), "NOW".into()],
            },
        ),
    );
}

// --- Table structure ---------------------------------------------------------------

fn get_request(session: u64, table: &str) -> Request {
    Request::StructureGet(StructureParams {
        session,
        schema: "deadlock".into(),
        table: table.into(),
    })
}

fn action_params(
    session: u64,
    table: &str,
    action: StructureAction,
    confirmed: bool,
) -> ActionParams {
    ActionParams {
        session,
        schema: "deadlock".into(),
        table: table.into(),
        action,
        confirmed,
    }
}

fn preview_request(session: u64, table: &str, action: StructureAction) -> Request {
    Request::StructurePreview(action_params(session, table, action, false))
}

fn structure_apply(session: u64, table: &str, action: StructureAction) -> Request {
    Request::StructureApply(action_params(session, table, action, true))
}

fn int_column(name: &str) -> NewColumn {
    NewColumn {
        name: name.into(),
        data_type: "int".into(),
        ..NewColumn::default()
    }
}

#[tokio::test]
async fn structure_calls_need_the_devices_session() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let requests = [
        get_request(7, "orders"),
        Request::StructureLists(SessionParams { session: 7 }),
        preview_request(7, "orders", StructureAction::TruncateTable),
        structure_apply(7, "orders", StructureAction::TruncateTable),
    ];
    for request in requests {
        let name = serde_json::to_value(&request).unwrap()["method"].clone();
        assert_eq!(
            error(client.call(request).await),
            ErrorCode::NoSession,
            "{name}"
        );
    }
}

#[tokio::test]
async fn structure_apply_without_confirmed_is_confirm_required() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let request = Request::StructureApply(action_params(
        7,
        "orders",
        StructureAction::TruncateTable,
        false,
    ));
    assert_eq!(
        error(client.call(request).await),
        ErrorCode::ConfirmRequired
    );
}

fn sample_structure() -> TableStructure {
    let orders = TableRef {
        database: "shop".into(),
        table: "orders".into(),
    };
    let customers = TableRef {
        database: "shop".into(),
        table: "customers".into(),
    };
    TableStructure {
        view: false,
        columns: vec![
            StructureColumn {
                name: "id".into(),
                column_type: "int unsigned".into(),
                extra: "auto_increment".into(),
                primary_key: true,
                ..StructureColumn::default()
            },
            StructureColumn {
                name: "status".into(),
                column_type: "varchar(10)".into(),
                default: Some("'new'".into()),
                comment: "order state".into(),
                charset: Some("utf8mb4".into()),
                collation: Some("utf8mb4_0900_ai_ci".into()),
                ..StructureColumn::default()
            },
            StructureColumn {
                name: "customer_id".into(),
                column_type: "int".into(),
                nullable: true,
                foreign_key: true,
                ..StructureColumn::default()
            },
            StructureColumn {
                name: "total".into(),
                column_type: "decimal(10,2)".into(),
                nullable: true,
                generated: Some(Generated {
                    expression: "(`qty` * `price`)".into(),
                    stored: false,
                }),
                extra: "VIRTUAL GENERATED".into(),
                ..StructureColumn::default()
            },
        ],
        indexes: vec![
            Index {
                name: "PRIMARY".into(),
                parts: vec![IndexPart {
                    column: "id".into(),
                    ..IndexPart::default()
                }],
                kind: "BTREE".into(),
                unique: true,
                primary: true,
                constraint: None,
            },
            Index {
                name: "orders_status".into(),
                parts: vec![IndexPart {
                    column: "status".into(),
                    expression: false,
                    descending: true,
                    prefix: Some(4),
                }],
                kind: "BTREE".into(),
                unique: false,
                primary: false,
                constraint: None,
            },
        ],
        foreign_keys: vec![ForeignKey {
            name: "orders_customer".into(),
            from: orders.clone(),
            from_columns: vec!["customer_id".into()],
            to: customers,
            to_columns: vec!["id".into()],
            on_delete: "cascade".into(),
            on_update: "restrict".into(),
        }],
        referenced_by: Vec::new(),
        facts: TableFacts {
            engine: Some("InnoDB".into()),
            collation: Some("utf8mb4_0900_ai_ci".into()),
            rows: Some(12),
            data_bytes: Some(16384),
            index_bytes: Some(16384),
            comment: "orders".into(),
            tablespace: None,
        },
        checks: vec![Check {
            name: "orders_total".into(),
            condition: "(`total` >= 0)".into(),
            enabled: true,
        }],
        checks_unsupported: false,
        ddl: "CREATE TABLE `orders` (…)".into(),
        backslash_escapes: true,
        oracle: false,
        mariadb: false,
        postgres: false,
    }
}

fn sample_result() -> StructureResult {
    let structure = sample_structure();
    let forms = structure
        .columns
        .iter()
        .map(|c| NewColumn::from_existing(c, &structure))
        .collect();
    StructureResult { structure, forms }
}

fn structure_goldens() {
    let column = NewColumn {
        name: "note".into(),
        data_type: "varchar".into(),
        length: "40".into(),
        nullable: true,
        default: "none".into(),
        comment: "free text".into(),
        position: Position::After("status".into()),
        collation: Some("utf8mb4_bin".into()),
        ..NewColumn::default()
    };
    let actions = [
        (
            "add_column",
            StructureAction::AddColumn {
                column: column.clone(),
            },
        ),
        (
            "modify_column",
            StructureAction::ModifyColumn {
                name: "status".into(),
                column: NewColumn {
                    name: "state".into(),
                    data_type: "varchar".into(),
                    length: "20".into(),
                    default: "'new'".into(),
                    position: Position::First,
                    ..NewColumn::default()
                },
            },
        ),
        (
            "drop_column",
            StructureAction::DropColumn {
                name: "note".into(),
            },
        ),
        (
            "add_index",
            StructureAction::AddIndex {
                index: NewIndex {
                    name: "orders_status".into(),
                    kind: IndexKind::Unique,
                    parts: vec![IndexPart {
                        column: "status".into(),
                        expression: false,
                        descending: true,
                        prefix: Some(4),
                    }],
                },
            },
        ),
        (
            "drop_index",
            StructureAction::DropIndex {
                name: "orders_status".into(),
            },
        ),
        (
            "add_foreign_key",
            StructureAction::AddForeignKey {
                key: NewForeignKey {
                    name: "orders_customer".into(),
                    columns: vec!["customer_id".into()],
                    ref_table: TableRef {
                        database: "shop".into(),
                        table: "customers".into(),
                    },
                    ref_columns: vec!["id".into()],
                    on_delete: "cascade".into(),
                    on_update: "restrict".into(),
                },
            },
        ),
        (
            "drop_foreign_key",
            StructureAction::DropForeignKey {
                name: "orders_customer".into(),
            },
        ),
        (
            "add_check",
            StructureAction::AddCheck {
                name: "orders_total".into(),
                condition: "total >= 0".into(),
            },
        ),
        (
            "drop_check",
            StructureAction::DropCheck {
                name: "orders_total".into(),
            },
        ),
        (
            "rename_table",
            StructureAction::RenameTable {
                to: "purchases".into(),
            },
        ),
        ("truncate_table", StructureAction::TruncateTable),
        ("drop_table", StructureAction::DropTable { cascade: true }),
        (
            "create_table",
            StructureAction::CreateTable {
                table: NewTable {
                    name: "lines".into(),
                    columns: vec![
                        NewColumn {
                            auto_increment: true,
                            ..int_column("id")
                        },
                        column,
                    ],
                    primary_key: vec!["id".into()],
                    engine: Some("InnoDB".into()),
                    collation: None,
                    comment: "order lines".into(),
                },
            },
        ),
    ];
    for (i, (kind, action)) in actions.into_iter().enumerate() {
        let table = if kind == "create_table" { "" } else { "orders" };
        let request = preview_request(2, table, action);
        golden_request(
            &format!("structure.preview.{kind}.request.json"),
            70 + i as u64,
            request,
        );
    }
    golden_request("structure.get.request.json", 66, get_request(2, "orders"));
    golden_request(
        "structure.lists.request.json",
        67,
        Request::StructureLists(SessionParams { session: 2 }),
    );
    golden_request(
        "structure.apply.request.json",
        68,
        structure_apply(
            2,
            "orders",
            StructureAction::RenameTable {
                to: "purchases".into(),
            },
        ),
    );
    golden("structure.get.result.json", &answer(66, sample_result()));
    golden(
        "structure.lists.result.json",
        &answer(
            67,
            ListsResult {
                column_types: vec!["int".into(), "varchar".into()],
                engines: vec!["InnoDB".into(), "MyISAM".into()],
                collations: vec![("utf8mb4_bin".into(), "utf8mb4".into())],
                index_kinds: IndexKind::ALL.iter().map(|k| k.label().into()).collect(),
                fk_actions: vec!["restrict".into(), "cascade".into()],
            },
        ),
    );
    golden(
        "structure.preview.result.json",
        &answer(
            72,
            StructurePreview {
                statements: vec!["alter table `shop`.`orders` drop column `note`".into()],
                hints: vec!["Drops column note and every value in it.".into()],
            },
        ),
    );
    golden(
        "structure.apply.result.json",
        &answer(
            68,
            StructureApplied {
                structure: Some(sample_result()),
                tx: Tx {
                    manual: false,
                    open: false,
                },
            },
        ),
    );
    golden(
        "structure.apply.dropped.result.json",
        &answer(
            69,
            StructureApplied {
                structure: None,
                tx: Tx {
                    manual: true,
                    open: false,
                },
            },
        ),
    );
}

/// A paired phone with a session on the engine at `port` after `drops` are dropped (if
/// there) and `ddl` runs, and an admin driver to look and clean up with.
async fn structure_session(
    dir: &Path,
    config: ConnectionConfig,
    drops: &[&str],
    ddl: &[&str],
) -> (Server, Client, u64, Arc<dyn Driver>) {
    let admin = connect(&config, MYSQL_PASSWORD).await.unwrap();
    for table in drops {
        run(&*admin, &format!("DROP TABLE IF EXISTS {table}")).await;
    }
    for sql in ddl {
        run(&*admin, sql).await;
    }
    let path = project(dir, vec![config]);
    let (server, mut phone, _) = paired(dir).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    (server, phone, session.session, admin)
}

fn names<T>(list: &[T], name: impl Fn(&T) -> &str) -> Vec<&str> {
    list.iter().map(name).collect()
}

on_both! {
    structure_lists_keys_both_ways => mysql_structure_lists_keys_both_ways, mariadb_structure_lists_keys_both_ways;
    create_table_previews_then_creates => mysql_create_table_previews_then_creates, mariadb_create_table_previews_then_creates;
    columns_are_added_changed_and_dropped => mysql_columns_are_added_changed_and_dropped, mariadb_columns_are_added_changed_and_dropped;
    indexes_keys_and_checks_come_and_go => mysql_indexes_keys_and_checks_come_and_go, mariadb_indexes_keys_and_checks_come_and_go;
    tables_are_renamed_truncated_and_dropped => mysql_tables_are_renamed_truncated_and_dropped, mariadb_tables_are_renamed_truncated_and_dropped;
    builder_and_database_errors_are_told_apart => mysql_builder_and_database_errors, mariadb_builder_and_database_errors;
    a_read_only_connection_refuses_structure_changes => mysql_read_only_refuses_structure_changes, mariadb_read_only_refuses_structure_changes;
    structure_lists_have_every_list => mysql_structure_lists_have_every_list, mariadb_structure_lists_have_every_list;
}

async fn structure_lists_keys_both_ways(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = structure_session(
        dir.path(),
        engine(port),
        &["st_child", "st_parent"],
        &[
            "CREATE TABLE st_parent (id INT PRIMARY KEY)",
            "CREATE TABLE st_child (a INT NOT NULL, b INT NOT NULL, \
             status VARCHAR(10) NOT NULL DEFAULT 'new' COMMENT 'state', parent_id INT, \
             PRIMARY KEY (a, b), INDEX st_status (status), \
             CONSTRAINT st_child_parent FOREIGN KEY (parent_id) REFERENCES st_parent (id))",
        ],
    )
    .await;
    let got: StructureResult = result(phone.call(get_request(s, "st_child")).await);
    let st = &got.structure;
    assert_eq!(
        names(&st.columns, |c| &c.name),
        ["a", "b", "status", "parent_id"]
    );
    let keyed: Vec<bool> = st.columns.iter().map(|c| c.primary_key).collect();
    assert_eq!(keyed, [true, true, false, false]);
    let status = &st.columns[2];
    assert!(status.default.as_deref().is_some_and(|d| d.contains("new")));
    assert_eq!(status.comment, "state");
    let primary = st.indexes.iter().find(|i| i.primary).unwrap();
    assert_eq!(names(&primary.parts, |p| &p.column), ["a", "b"]);
    assert!(st.indexes.iter().any(|i| i.name == "st_status"));
    assert_eq!(names(&st.foreign_keys, |k| &k.name), ["st_child_parent"]);
    assert_eq!(st.foreign_keys[0].to.table, "st_parent");
    assert_eq!(got.forms.len(), 4);
    assert_eq!(got.forms[2].data_type, "varchar");
    assert_eq!(got.forms[2].length, "10");

    let parent: StructureResult = result(phone.call(get_request(s, "st_parent")).await);
    let from: Vec<&str> = parent
        .structure
        .referenced_by
        .iter()
        .map(|k| k.from.table.as_str())
        .collect();
    assert_eq!(from, ["st_child"]);
    run(&*admin, "DROP TABLE st_child").await;
    run(&*admin, "DROP TABLE st_parent").await;
}

async fn create_table_previews_then_creates(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) =
        structure_session(dir.path(), engine(port), &["st_new"], &[]).await;
    let table = NewTable {
        name: "st_new".into(),
        columns: vec![
            int_column("order_id"),
            int_column("line"),
            NewColumn {
                name: "sku".into(),
                data_type: "varchar".into(),
                length: "20".into(),
                comment: "stock unit".into(),
                ..NewColumn::default()
            },
            NewColumn {
                default: "1".into(),
                comment: "how many".into(),
                ..int_column("qty")
            },
            NewColumn {
                name: "note".into(),
                data_type: "text".into(),
                nullable: true,
                ..NewColumn::default()
            },
        ],
        primary_key: vec!["order_id".into(), "line".into()],
        comment: "order lines".into(),
        ..NewTable::default()
    };
    let create = StructureAction::CreateTable { table };
    let preview: StructurePreview =
        result(phone.call(preview_request(s, "", create.clone())).await);
    assert_eq!(preview.statements.len(), 1);
    assert!(preview.statements[0].starts_with("create table `deadlock`.`st_new`"));
    let applied: StructureApplied = result(phone.call(structure_apply(s, "", create)).await);
    let st = applied.structure.unwrap().structure;
    assert_eq!(
        names(&st.columns, |c| &c.name),
        ["order_id", "line", "sku", "qty", "note"]
    );
    let keyed: Vec<bool> = st.columns.iter().map(|c| c.primary_key).collect();
    assert_eq!(keyed, [true, true, false, false, false]);
    assert_eq!(st.columns[2].comment, "stock unit");
    assert!(
        st.columns[3]
            .default
            .as_deref()
            .is_some_and(|d| d.contains('1'))
    );
    assert_eq!(st.facts.comment, "order lines");
    assert!(!applied.tx.open);

    let list: SessionsResult = result(phone.call(Request::SessionList).await);
    let root = PathBuf::from(&list.sessions[0].project);
    let history = History::open(&config(dir.path()).history).unwrap();
    let recorded = history.page(&root, &Filter::default(), None, 10).unwrap();
    assert!(recorded[0].statement.starts_with("create table"));
    run(&*admin, "DROP TABLE st_new").await;
}

async fn columns_are_added_changed_and_dropped(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = structure_session(
        dir.path(),
        engine(port),
        &["st_cols"],
        &[
            "CREATE TABLE st_cols (id INT PRIMARY KEY, name VARCHAR(40))",
            "INSERT INTO st_cols VALUES (1, 'a long enough name')",
        ],
    )
    .await;
    let add = StructureAction::AddColumn {
        column: NewColumn {
            name: "note".into(),
            data_type: "varchar".into(),
            length: "20".into(),
            nullable: true,
            position: Position::After("id".into()),
            ..NewColumn::default()
        },
    };
    let applied: StructureApplied = result(phone.call(structure_apply(s, "st_cols", add)).await);
    let st = applied.structure.unwrap();
    assert_eq!(
        names(&st.structure.columns, |c| &c.name),
        ["id", "note", "name"]
    );

    let modify = StructureAction::ModifyColumn {
        name: "name".into(),
        column: NewColumn {
            length: "10".into(),
            ..st.forms[2].clone()
        },
    };
    let preview: StructurePreview = result(
        phone
            .call(preview_request(s, "st_cols", modify.clone()))
            .await,
    );
    assert!(preview.statements[0].contains("change column `name`"));
    assert_eq!(
        preview.hints,
        ["Existing values may be truncated or rejected."]
    );
    run(&*admin, "UPDATE st_cols SET name = 'short'").await;
    let applied: StructureApplied = result(phone.call(structure_apply(s, "st_cols", modify)).await);
    let st = applied.structure.unwrap().structure;
    assert_eq!(st.columns[2].column_type, "varchar(10)");

    let unchanged = StructureAction::ModifyColumn {
        name: "id".into(),
        column: NewColumn::from_existing(&st.columns[0], &st),
    };
    assert_eq!(
        error(phone.call(preview_request(s, "st_cols", unchanged)).await),
        ErrorCode::BadValue
    );

    let drop = StructureAction::DropColumn {
        name: "note".into(),
    };
    let preview: StructurePreview = result(
        phone
            .call(preview_request(s, "st_cols", drop.clone()))
            .await,
    );
    assert_eq!(preview.hints, ["Drops column note and every value in it."]);
    let applied: StructureApplied = result(phone.call(structure_apply(s, "st_cols", drop)).await);
    let st = applied.structure.unwrap().structure;
    assert_eq!(names(&st.columns, |c| &c.name), ["id", "name"]);
    run(&*admin, "DROP TABLE st_cols").await;
}

async fn indexes_keys_and_checks_come_and_go(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = structure_session(
        dir.path(),
        engine(port),
        &["st_ix", "st_ix_parent"],
        &[
            "CREATE TABLE st_ix_parent (id INT PRIMARY KEY)",
            "CREATE TABLE st_ix (id INT PRIMARY KEY, code VARCHAR(10), ref_id INT)",
        ],
    )
    .await;
    let apply = async |phone: &mut Client, action| -> TableStructure {
        let applied: StructureApplied =
            result(phone.call(structure_apply(s, "st_ix", action)).await);
        applied.structure.unwrap().structure
    };
    for (name, kind) in [
        ("st_ix_code", IndexKind::Index),
        ("st_ix_code_u", IndexKind::Unique),
    ] {
        let index = NewIndex {
            name: name.into(),
            kind,
            parts: vec![IndexPart {
                column: "code".into(),
                ..IndexPart::default()
            }],
        };
        let st = apply(&mut phone, StructureAction::AddIndex { index }).await;
        let added = st.indexes.iter().find(|i| i.name == name).unwrap();
        assert_eq!(added.unique, kind == IndexKind::Unique);
        let st = apply(&mut phone, StructureAction::DropIndex { name: name.into() }).await;
        assert!(st.indexes.iter().all(|i| i.name != name));
    }

    let key = NewForeignKey {
        name: "st_ix_fk".into(),
        columns: vec!["ref_id".into()],
        ref_table: TableRef {
            database: "deadlock".into(),
            table: "st_ix_parent".into(),
        },
        ref_columns: vec!["id".into()],
        on_delete: "cascade".into(),
        on_update: "restrict".into(),
    };
    let add = StructureAction::AddForeignKey { key };
    let preview: StructurePreview =
        result(phone.call(preview_request(s, "st_ix", add.clone())).await);
    assert!(preview.statements[0].contains("foreign key"));
    assert!(
        preview.hints.iter().any(|h| h.contains("has no index yet")),
        "{:?}",
        preview.hints
    );
    let st = apply(&mut phone, add).await;
    assert_eq!(names(&st.foreign_keys, |k| &k.name), ["st_ix_fk"]);
    let st = apply(
        &mut phone,
        StructureAction::DropForeignKey {
            name: "st_ix_fk".into(),
        },
    )
    .await;
    assert!(st.foreign_keys.is_empty());

    let check = StructureAction::AddCheck {
        name: "st_ix_chk".into(),
        condition: "id > 0".into(),
    };
    let st = apply(&mut phone, check).await;
    assert_eq!(names(&st.checks, |c| &c.name), ["st_ix_chk"]);
    let st = apply(
        &mut phone,
        StructureAction::DropCheck {
            name: "st_ix_chk".into(),
        },
    )
    .await;
    assert!(st.checks.is_empty());
    run(&*admin, "DROP TABLE st_ix").await;
    run(&*admin, "DROP TABLE st_ix_parent").await;
}

async fn tables_are_renamed_truncated_and_dropped(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = structure_session(
        dir.path(),
        engine(port),
        &["st_life", "st_life2"],
        &[
            "CREATE TABLE st_life (id INT PRIMARY KEY)",
            "INSERT INTO st_life VALUES (1), (2)",
        ],
    )
    .await;
    let rename = StructureAction::RenameTable {
        to: "st_life2".into(),
    };
    let applied: StructureApplied = result(phone.call(structure_apply(s, "st_life", rename)).await);
    assert_eq!(
        names(&applied.structure.unwrap().structure.columns, |c| &c.name),
        ["id"]
    );
    assert_eq!(
        error(phone.call(get_request(s, "st_life")).await),
        ErrorCode::NotFound
    );

    let preview: StructurePreview = result(
        phone
            .call(preview_request(
                s,
                "st_life2",
                StructureAction::TruncateTable,
            ))
            .await,
    );
    assert_eq!(preview.statements, ["truncate table `deadlock`.`st_life2`"]);
    assert!(preview.hints[0].starts_with("Deletes all rows"));
    let _: StructureApplied = result(
        phone
            .call(structure_apply(
                s,
                "st_life2",
                StructureAction::TruncateTable,
            ))
            .await,
    );
    assert!(read_back(&*admin, "st_life2").await.is_empty());

    let drop = StructureAction::DropTable { cascade: false };
    let preview: StructurePreview = result(
        phone
            .call(preview_request(s, "st_life2", drop.clone()))
            .await,
    );
    assert!(preview.hints[0].starts_with("Deletes the table"));
    let applied: StructureApplied = result(phone.call(structure_apply(s, "st_life2", drop)).await);
    assert!(applied.structure.is_none());
    assert_eq!(
        error(phone.call(get_request(s, "st_life2")).await),
        ErrorCode::NotFound
    );
}

async fn builder_and_database_errors_are_told_apart(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = structure_session(
        dir.path(),
        engine(port),
        &["st_err"],
        &["CREATE TABLE st_err (id INT PRIMARY KEY)"],
    )
    .await;
    let empty = StructureAction::AddColumn {
        column: int_column(""),
    };
    assert_eq!(
        error(
            phone
                .call(preview_request(s, "st_err", empty.clone()))
                .await
        ),
        ErrorCode::BadValue
    );
    assert_eq!(
        error(phone.call(structure_apply(s, "st_err", empty)).await),
        ErrorCode::BadValue
    );
    let twice = StructureAction::AddColumn {
        column: int_column("id"),
    };
    let Outcome::Error(e) = phone.call(structure_apply(s, "st_err", twice)).await else {
        panic!("a duplicate column fails");
    };
    assert_eq!(e.code, ErrorCode::BadSql);
    assert!(e.message.contains("Duplicate column"), "{}", e.message);
    run(&*admin, "DROP TABLE st_err").await;
}

async fn a_read_only_connection_refuses_structure_changes(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let config = ConnectionConfig {
        read_only: true,
        ..engine(port)
    };
    let admin = connect(&engine(port), MYSQL_PASSWORD).await.unwrap();
    run(&*admin, "DROP TABLE IF EXISTS st_locked").await;
    run(&*admin, "CREATE TABLE st_locked (id INT PRIMARY KEY)").await;
    let (_server, mut phone, s, _) = structure_session(dir.path(), config, &[], &[]).await;
    let _: StructurePreview = result(
        phone
            .call(preview_request(
                s,
                "st_locked",
                StructureAction::TruncateTable,
            ))
            .await,
    );
    assert_eq!(
        error(
            phone
                .call(structure_apply(
                    s,
                    "st_locked",
                    StructureAction::TruncateTable
                ))
                .await
        ),
        ErrorCode::ReadOnly
    );
    run(&*admin, "DROP TABLE st_locked").await;
}

async fn structure_lists_have_every_list(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, _) = structure_session(dir.path(), engine(port), &[], &[]).await;
    let lists: ListsResult = result(
        phone
            .call(Request::StructureLists(SessionParams { session: s }))
            .await,
    );
    assert!(lists.column_types.iter().any(|t| t == "varchar"));
    assert!(lists.engines.iter().any(|e| e == "InnoDB"));
    assert_eq!(lists.engines.iter().any(|e| e == "Aria"), port == MARIADB);
    assert!(
        lists
            .collations
            .iter()
            .any(|(c, set)| c == "utf8mb4_bin" && set == "utf8mb4")
    );
    assert_eq!(
        lists.index_kinds,
        ["index", "unique", "fulltext", "spatial", "primary key"]
    );
    assert_eq!(
        lists.fk_actions,
        ["restrict", "cascade", "set null", "no action"]
    );
}

// --- Object editors ----------------------------------------------------------------

fn object_ref(name: &str, kind: ObjectKind) -> ObjectRef {
    ObjectRef::new("deadlock", name, kind)
}

fn change_params(session: u64, change: ObjectChange, confirmed: bool) -> ChangeParams {
    ChangeParams {
        session,
        change,
        confirmed,
    }
}

fn object_get(session: u64, object: ObjectRef) -> Request {
    Request::ObjectGet(ObjectParams { session, object })
}

fn object_template(session: u64, kind: ObjectKind) -> Request {
    Request::ObjectTemplate(TemplateParams {
        session,
        schema: "deadlock".into(),
        kind,
    })
}

fn object_plan(session: u64, change: ObjectChange) -> Request {
    Request::ObjectPlan(change_params(session, change, false))
}

fn object_apply(session: u64, change: ObjectChange) -> Request {
    Request::ObjectApply(change_params(session, change, true))
}

#[tokio::test]
async fn object_calls_need_the_devices_session() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let view = object_ref("totals", ObjectKind::View);
    let drop = ObjectChange::Drop {
        object: view.clone(),
    };
    let requests = [
        Request::ObjectKinds(SessionParams { session: 7 }),
        object_get(7, view),
        object_template(7, ObjectKind::View),
        object_plan(7, drop.clone()),
        object_apply(7, drop),
    ];
    for request in requests {
        let name = serde_json::to_value(&request).unwrap()["method"].clone();
        assert_eq!(
            error(client.call(request).await),
            ErrorCode::NoSession,
            "{name}"
        );
    }
}

#[tokio::test]
async fn object_apply_without_confirmed_is_confirm_required() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    let drop = ObjectChange::Drop {
        object: object_ref("totals", ObjectKind::View),
    };
    let request = Request::ObjectApply(change_params(7, drop, false));
    assert_eq!(
        error(client.call(request).await),
        ErrorCode::ConfirmRequired
    );
}

fn sample_view() -> ObjectDefinition {
    ObjectDefinition {
        object: ObjectRef::new("shop", "order_totals", ObjectKind::View),
        flavor: Flavor::Mysql,
        props: Properties::View(ViewProps {
            definer: "app@%".into(),
            query: "select `o`.`id` AS `id` from `shop`.`orders` `o`".into(),
            ..ViewProps::default()
        }),
        source: "CREATE ALGORITHM=UNDEFINED DEFINER=`app`@`%` SQL SECURITY DEFINER VIEW \
                 `order_totals` AS select `o`.`id` AS `id` from `shop`.`orders` `o`"
            .into(),
        restore: vec!["CREATE VIEW `shop`.`order_totals` AS select 1".into()],
        read_only: None,
        status: Vec::new(),
        errors: Vec::new(),
        grants: Vec::new(),
        facts: vec![("Definer".into(), "app@%".into())],
        siblings: Vec::new(),
        notices: Vec::new(),
        own_schema: false,
    }
}

fn sample_plan() -> ChangePlan {
    let view = sample_view();
    let mut draft = view.draft();
    if let Properties::View(v) = &mut draft.props {
        v.query = "select 2 AS `two`".into();
    }
    objects::plan(Flavor::Mysql, Some(&view), &draft).unwrap()
}

fn object_goldens() {
    let view = sample_view();
    let o = view.object.clone();
    let mut created = objects::template(Flavor::Mysql, ObjectKind::Procedure, "shop");
    created.object.name = "close_order".into();
    if let Properties::Routine(r) = &mut created.props {
        r.params = vec![Param {
            mode: ParamMode::In,
            name: "id".into(),
            data_type: "INT".into(),
            ..Param::default()
        }];
    }
    let changes = [
        (
            "create",
            ObjectChange::Save {
                old: None,
                draft: Box::new(created.clone()),
            },
        ),
        (
            "save",
            ObjectChange::Save {
                old: Some(o.clone()),
                draft: Box::new(view.draft()),
            },
        ),
        ("drop", ObjectChange::Drop { object: o.clone() }),
        (
            "rename",
            ObjectChange::Rename {
                object: o.clone(),
                to: "totals".into(),
            },
        ),
        ("recompile", ObjectChange::Recompile { object: o.clone() }),
        ("revert", ObjectChange::Revert { object: o.clone() }),
    ];
    for (i, (kind, change)) in changes.into_iter().enumerate() {
        golden_request(
            &format!("object.plan.{kind}.request.json"),
            90 + i as u64,
            object_plan(2, change),
        );
    }
    golden_request(
        "object.kinds.request.json",
        84,
        Request::ObjectKinds(SessionParams { session: 2 }),
    );
    golden_request("object.get.request.json", 85, object_get(2, o.clone()));
    golden_request(
        "object.template.request.json",
        86,
        Request::ObjectTemplate(TemplateParams {
            session: 2,
            schema: "shop".into(),
            kind: ObjectKind::Procedure,
        }),
    );
    golden_request(
        "object.apply.request.json",
        87,
        object_apply(
            2,
            ObjectChange::Save {
                old: Some(o.clone()),
                draft: Box::new(view.draft()),
            },
        ),
    );
    let kinds = ObjectKind::managed(Flavor::Mariadb)
        .iter()
        .map(|&kind| KindInfo {
            kind,
            label: kind.label().into(),
            group: kind.group().into(),
            can_rename: kind.can_rename(Flavor::Mariadb).is_ok(),
        })
        .collect();
    golden(
        "object.kinds.result.json",
        &answer(84, KindsResult { kinds }),
    );
    golden("object.get.result.json", &answer(85, &view));
    golden("object.template.result.json", &answer(86, &created));
    let plan = sample_plan();
    golden(
        "object.plan.result.json",
        &answer(
            91,
            Plan {
                preview: plan.preview(),
                verb: plan.verb().into(),
                statements: plan.statement_count(),
                warning: plan.non_atomic_warning(),
                hints: vec!["1 change: Query".into()],
                plan: plan.clone(),
            },
        ),
    );
    let step = |kind, description: &str, status, error| StepResult {
        kind,
        description: description.into(),
        status,
        elapsed: Duration::from_millis(12),
        error,
    };
    golden(
        "object.apply.result.json",
        &answer(
            87,
            ObjectApplied {
                outcome: ApplyOutcome {
                    steps: vec![step(StepKind::Alter, "", StepStatus::Done, None)],
                    state: FinalState::Changed,
                    notices: Vec::new(),
                    errors: Vec::new(),
                    refresh: plan.refresh(),
                },
                definition: Some(view),
                tx: Tx {
                    manual: false,
                    open: false,
                },
            },
        ),
    );
    let failed = ObjectError {
        code: "1064 (42000)".into(),
        message: "You have an error in your SQL syntax".into(),
        line: Some(3),
        body_line: Some(2),
        ..ObjectError::default()
    };
    golden(
        "object.apply.missing.result.json",
        &answer(
            88,
            ObjectApplied {
                outcome: ApplyOutcome {
                    steps: vec![
                        step(
                            StepKind::Swap,
                            "Drop and create the procedure",
                            StepStatus::Failed,
                            Some(failed.clone()),
                        ),
                        step(
                            StepKind::Restore,
                            "Restore the original",
                            StepStatus::Failed,
                            Some(failed.clone()),
                        ),
                    ],
                    state: FinalState::Missing {
                        backup: "CREATE PROCEDURE `shop`.`close_order`() BEGIN END;\n".into(),
                        path: Some(PathBuf::from(
                            "/home/me/shop/.deadlock/backups/local-shop-procedure-close_order-20261127-101500.sql",
                        )),
                    },
                    notices: Vec::new(),
                    errors: vec![failed.clone(), failed],
                    refresh: plan.refresh(),
                },
                definition: None,
                tx: Tx {
                    manual: false,
                    open: false,
                },
            },
        ),
    );
}

async fn object_session(
    dir: &Path,
    config: ConnectionConfig,
    ddl: &[&str],
) -> (Server, Client, u64, Arc<dyn Driver>) {
    structure_session(dir, config, &[], ddl).await
}

async fn planned(phone: &mut Client, s: u64, change: &ObjectChange) -> Plan {
    result(phone.call(object_plan(s, change.clone())).await)
}

async fn applied(phone: &mut Client, s: u64, change: ObjectChange) -> ObjectApplied {
    result(phone.call(object_apply(s, change)).await)
}

/// A template from the server, named `name`.
async fn draft(phone: &mut Client, s: u64, kind: ObjectKind, name: &str) -> objects::ObjectDraft {
    let mut d: objects::ObjectDraft = result(phone.call(object_template(s, kind)).await);
    d.object.name = name.into();
    d
}

fn query_of(def: &ObjectDefinition) -> &str {
    match &def.props {
        Properties::View(v) => &v.query,
        p => panic!("not a view: {p:?}"),
    }
}

fn body_of(def: &ObjectDefinition) -> &str {
    match &def.props {
        Properties::Routine(r) => &r.body,
        Properties::Trigger(t) => &t.body,
        p => panic!("no body: {p:?}"),
    }
}

on_both! {
    object_kinds_follow_the_flavor => mysql_object_kinds_follow_the_flavor, mariadb_object_kinds_follow_the_flavor;
    a_view_is_created_changed_renamed_and_dropped => mysql_a_view_is_created_changed_renamed_and_dropped, mariadb_a_view_is_created_changed_renamed_and_dropped;
    a_bad_procedure_body_fails_its_step_and_keeps_the_old_one => mysql_a_bad_procedure_body_fails_its_step, mariadb_a_bad_procedure_body_fails_its_step;
    a_trigger_is_created_replaced_and_dropped => mysql_a_trigger_is_created_replaced_and_dropped, mariadb_a_trigger_is_created_replaced_and_dropped;
    an_event_or_a_sequence_is_created_and_dropped => mysql_an_event_is_created_and_dropped, mariadb_a_sequence_is_created_and_dropped;
    a_read_only_connection_refuses_object_changes => mysql_read_only_refuses_object_changes, mariadb_read_only_refuses_object_changes;
}

async fn object_kinds_follow_the_flavor(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, _) = object_session(dir.path(), engine(port), &[]).await;
    let got: KindsResult = result(
        phone
            .call(Request::ObjectKinds(SessionParams { session: s }))
            .await,
    );
    let mut want = vec!["view", "procedure", "function", "trigger", "event"];
    if port == MARIADB {
        want.push("sequence");
    }
    assert_eq!(names(&got.kinds, |k| &k.label), want);
    let renames: Vec<bool> = got.kinds.iter().map(|k| k.can_rename).collect();
    assert_eq!(&renames[..5], [true, false, false, false, true]);
    assert_eq!(
        error(
            phone
                .call(object_get(s, object_ref("ob_missing", ObjectKind::View)))
                .await
        ),
        ErrorCode::NotFound
    );
}

async fn a_view_is_created_changed_renamed_and_dropped(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, _) = object_session(
        dir.path(),
        engine(port),
        &["DROP VIEW IF EXISTS ob_view, ob_view2"],
    )
    .await;
    let mut d = draft(&mut phone, s, ObjectKind::View, "ob_view").await;
    if let Properties::View(v) = &mut d.props {
        v.query = "SELECT 1 AS one".into();
    }
    let create = ObjectChange::Save {
        old: None,
        draft: Box::new(d),
    };
    let plan = planned(&mut phone, s, &create).await;
    assert_eq!(plan.verb, "CREATE");
    let done = applied(&mut phone, s, create).await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert!(!done.tx.open);
    let view = object_ref("ob_view", ObjectKind::View);
    let got: ObjectDefinition = result(phone.call(object_get(s, view.clone())).await);
    assert_eq!(got, done.definition.unwrap());
    assert!(query_of(&got).contains("one"), "{}", query_of(&got));

    let mut d = got.draft();
    if let Properties::View(v) = &mut d.props {
        v.query = "SELECT 2 AS two".into();
    }
    let edit = ObjectChange::Save {
        old: Some(view.clone()),
        draft: Box::new(d),
    };
    let plan = planned(&mut phone, s, &edit).await;
    assert!(plan.statements >= 1);
    assert!(plan.preview.contains("SELECT 2 AS two"), "{}", plan.preview);
    let done = applied(&mut phone, s, edit).await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert!(query_of(&done.definition.unwrap()).contains("two"));
    // Revert to last valid puts back what the edit started from.
    let revert = ObjectChange::Revert {
        object: view.clone(),
    };
    let plan = planned(&mut phone, s, &revert).await;
    assert!(plan.preview.contains("one"), "{}", plan.preview);

    let unchanged = ObjectChange::Save {
        old: Some(view.clone()),
        draft: Box::new(
            result::<ObjectDefinition>(phone.call(object_get(s, view.clone())).await).draft(),
        ),
    };
    assert_eq!(
        error(phone.call(object_plan(s, unchanged)).await),
        ErrorCode::BadValue
    );

    let rename = ObjectChange::Rename {
        object: view.clone(),
        to: "ob_view2".into(),
    };
    let done = applied(&mut phone, s, rename).await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert_eq!(done.definition.unwrap().object.name, "ob_view2");
    assert_eq!(
        error(phone.call(object_get(s, view)).await),
        ErrorCode::NotFound
    );

    let renamed = object_ref("ob_view2", ObjectKind::View);
    let drop = ObjectChange::Drop {
        object: renamed.clone(),
    };
    let plan = planned(&mut phone, s, &drop).await;
    assert_eq!(plan.verb, "DROP");
    assert!(plan.hints.iter().any(|h| h.contains("gone at once")));
    let done = applied(&mut phone, s, drop).await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert!(done.definition.is_none());
    assert_eq!(
        error(phone.call(object_get(s, renamed)).await),
        ErrorCode::NotFound
    );
}

async fn a_bad_procedure_body_fails_its_step_and_keeps_the_old_one(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut phone, s, admin) = object_session(
        dir.path(),
        engine(port),
        &["DROP PROCEDURE IF EXISTS ob_proc"],
    )
    .await;
    let mut d = draft(&mut phone, s, ObjectKind::Procedure, "ob_proc").await;
    if let Properties::Routine(r) = &mut d.props {
        r.params = vec![Param {
            mode: ParamMode::In,
            name: "n".into(),
            data_type: "INT".into(),
            ..Param::default()
        }];
        r.body = "BEGIN\n  SELECT n;\nEND".into();
    }
    let done = applied(
        &mut phone,
        s,
        ObjectChange::Save {
            old: None,
            draft: Box::new(d),
        },
    )
    .await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    let def = done.definition.unwrap();
    let Properties::Routine(r) = &def.props else {
        panic!("a routine");
    };
    assert_eq!(names(&r.params, |p| &p.name), ["n"]);

    let proc = def.object.clone();
    let edit = |def: &ObjectDefinition, body: &str| {
        let mut d = def.draft();
        if let Properties::Routine(r) = &mut d.props {
            r.body = body.into();
        }
        ObjectChange::Save {
            old: Some(proc.clone()),
            draft: Box::new(d),
        }
    };
    let done = applied(&mut phone, s, edit(&def, "BEGIN\n  SELECT n + 1;\nEND")).await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    let def = done.definition.unwrap();
    assert!(body_of(&def).contains("n + 1"), "{}", body_of(&def));

    let done = applied(&mut phone, s, edit(&def, "BEGIN\n  SELEC n;\nEND")).await;
    assert!(
        matches!(
            done.outcome.state,
            FinalState::Unchanged | FinalState::Restored
        ),
        "{:?}",
        done.outcome
    );
    let failed = done
        .outcome
        .steps
        .iter()
        .find(|s| s.status == StepStatus::Failed)
        .expect("a failed step");
    let e = failed.error.as_ref().unwrap();
    assert!(e.message.contains("SQL syntax"), "{}", e.message);
    let kept = done.definition.expect("the old procedure is still there");
    assert!(body_of(&kept).contains("n + 1"));
    run(&*admin, "DROP PROCEDURE ob_proc").await;
}

/// As root: with binary logging on, MySQL wants SUPER to create a trigger.
async fn a_trigger_is_created_replaced_and_dropped(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let root = ConnectionConfig {
        user: "root".into(),
        ..engine(port)
    };
    let (_server, mut phone, s, admin) = object_session(
        dir.path(),
        root,
        &[
            "DROP TABLE IF EXISTS ob_trig_t",
            "CREATE TABLE ob_trig_t (id INT PRIMARY KEY, n INT)",
        ],
    )
    .await;
    let mut d = draft(&mut phone, s, ObjectKind::Trigger, "ob_trig").await;
    if let Properties::Trigger(t) = &mut d.props {
        t.table = "ob_trig_t".into();
        t.events = vec![TriggerEvent::Insert];
        t.body = "SET NEW.n = 1".into();
    }
    let done = applied(
        &mut phone,
        s,
        ObjectChange::Save {
            old: None,
            draft: Box::new(d),
        },
    )
    .await;
    assert_eq!(
        done.outcome.state,
        FinalState::Changed,
        "{:?}",
        done.outcome
    );
    let def = done.definition.unwrap();
    let trigger = def.object.clone();

    let mut d = def.draft();
    if let Properties::Trigger(t) = &mut d.props {
        t.body = "SET NEW.n = 2".into();
    }
    let edit = ObjectChange::Save {
        old: Some(trigger.clone()),
        draft: Box::new(d),
    };
    let plan = planned(&mut phone, s, &edit).await;
    // MySQL drops and creates; MariaDB has CREATE OR REPLACE TRIGGER.
    let mysql = port != MARIADB;
    assert_eq!(plan.statements > 1, mysql, "{}", plan.preview);
    assert_eq!(plan.warning.is_some(), mysql);
    let done = applied(&mut phone, s, edit).await;
    assert_eq!(
        done.outcome.state,
        FinalState::Changed,
        "{:?}",
        done.outcome
    );
    assert!(body_of(&done.definition.unwrap()).contains('2'));

    let done = applied(
        &mut phone,
        s,
        ObjectChange::Drop {
            object: trigger.clone(),
        },
    )
    .await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert_eq!(
        error(phone.call(object_get(s, trigger)).await),
        ErrorCode::NotFound
    );
    run(&*admin, "DROP TABLE ob_trig_t").await;
}

/// An event on MySQL, a sequence on MariaDB.
async fn an_event_or_a_sequence_is_created_and_dropped(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let (kind, name) = if port == MARIADB {
        (ObjectKind::Sequence, "ob_seq")
    } else {
        (ObjectKind::Event, "ob_event")
    };
    let clean = format!("DROP {} IF EXISTS {name}", kind.keyword());
    let (_server, mut phone, s, _) = object_session(dir.path(), engine(port), &[&clean]).await;
    let mut d = draft(&mut phone, s, kind, name).await;
    if let Properties::Event(e) = &mut d.props {
        e.body = "SET @ob_event = 1".into();
    }
    let done = applied(
        &mut phone,
        s,
        ObjectChange::Save {
            old: None,
            draft: Box::new(d),
        },
    )
    .await;
    assert_eq!(
        done.outcome.state,
        FinalState::Changed,
        "{:?}",
        done.outcome
    );
    let def = done.definition.unwrap();
    match &def.props {
        Properties::Event(e) => assert!(e.body.contains("@ob_event")),
        Properties::Sequence(q) => assert_eq!(q.increment, "1"),
        p => panic!("{p:?}"),
    }
    let done = applied(
        &mut phone,
        s,
        ObjectChange::Drop {
            object: def.object.clone(),
        },
    )
    .await;
    assert_eq!(done.outcome.state, FinalState::Changed);
    assert_eq!(
        error(phone.call(object_get(s, def.object)).await),
        ErrorCode::NotFound
    );
}

async fn a_read_only_connection_refuses_object_changes(port: u16) {
    let dir = tempfile::tempdir().unwrap();
    let admin = connect(&engine(port), MYSQL_PASSWORD).await.unwrap();
    run(
        &*admin,
        "CREATE OR REPLACE VIEW ob_locked AS SELECT 1 AS one",
    )
    .await;
    let config = ConnectionConfig {
        read_only: true,
        ..engine(port)
    };
    let (_server, mut phone, s, _) = object_session(dir.path(), config, &[]).await;
    let view = object_ref("ob_locked", ObjectKind::View);
    let _: ObjectDefinition = result(phone.call(object_get(s, view.clone())).await);
    let drop = ObjectChange::Drop { object: view };
    let _: Plan = planned(&mut phone, s, &drop).await;
    assert_eq!(
        error(phone.call(object_apply(s, drop)).await),
        ErrorCode::ReadOnly
    );
    run(&*admin, "DROP VIEW ob_locked").await;
}

fn new_connection(
    project: &str,
    config: ConnectionConfig,
    password: Option<&str>,
) -> NewConnectionParams {
    NewConnectionParams {
        project: project.into(),
        config,
        password: password.map(Into::into),
        ssh_secret: None,
    }
}

/// The phone's form: what `connection.defaults` gives, filled in.
fn phone_mysql(port: u16) -> ConnectionConfig {
    ConnectionConfig {
        name: "Phone MySQL".into(),
        host: "127.0.0.1".into(),
        port,
        database: "deadlock".into(),
        user: "deadlock".into(),
        keychain: false,
        ..ConnectionConfig::new(Engine::Mysql)
    }
}

fn saved_connections(path: &str) -> Vec<ConnectionConfig> {
    deadlock_core::project::Project::open(Path::new(path))
        .unwrap()
        .config
        .connections
}

#[tokio::test]
async fn connection_defaults_have_each_engines_port() {
    let dir = tempfile::tempdir().unwrap();
    let (_server, mut client, _) = paired(dir.path()).await;
    for engine in Engine::ALL {
        let call = Request::ConnectionDefaults(DefaultsParams { engine });
        let config: ConnectionConfig = result(client.call(call).await);
        assert_eq!(config, ConnectionConfig::new(engine));
        assert_eq!(config.port, engine.default_port());
    }
}

#[tokio::test]
async fn connection_create_saves_to_project_toml_and_notices_the_desktop() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), vec![mysql()]);
    let (server, mut client, _) = paired(dir.path()).await;
    let mut notices = server.notices().unwrap();
    assert!(server.notices().is_none());

    let call = Request::ConnectionCreate(new_connection(&path, phone_mysql(3306), Some("pw")));
    let created: Created = result(client.call(call).await);
    let address = "mysql://deadlock@127.0.0.1:3306/deadlock?ssl-mode=PREFERRED";
    assert_eq!(
        created,
        Created {
            connection: Connection {
                id: "phone_mysql".into(),
                name: "Phone MySQL".into(),
                engine: Engine::Mysql,
                address: address.into(),
                environment: Environment::Development,
                color: None,
                read_only: false,
                keychain: false,
                ssh_tunnel: false,
            },
            warning: None,
        }
    );
    let saved = saved_connections(&path);
    assert_eq!(saved.len(), 2);
    assert_eq!(
        saved[1],
        ConnectionConfig {
            id: "phone_mysql".into(),
            ..phone_mysql(3306)
        }
    );
    let toml = std::fs::read_to_string(Path::new(&path).join(".deadlock/project.toml")).unwrap();
    assert!(!toml.contains("pw"));
    assert_eq!(
        notices.try_recv().unwrap(),
        Notice::ProjectChanged(PathBuf::from(&path))
    );

    let call = Request::ConnectionCreate(new_connection(&path, phone_mysql(3306), None));
    let again: Created = result(client.call(call).await);
    assert_eq!(again.connection.id, "phone_mysql-2");
    assert_eq!(saved_connections(&path).len(), 3);
    assert!(matches!(notices.try_recv(), Ok(Notice::ProjectChanged(_))));
}

#[tokio::test]
async fn connection_create_checks_the_form_and_the_project() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    let (server, mut client, _) = paired(dir.path()).await;
    let mut notices = server.notices().unwrap();
    let unnamed = ConnectionConfig {
        name: String::new(),
        host: String::new(),
        ..phone_mysql(3306)
    };
    let no_host = ConnectionConfig {
        host: " ".into(),
        ..phone_mysql(3306)
    };
    for config in [unnamed, no_host] {
        let call = Request::ConnectionCreate(new_connection(&path, config, None));
        let Outcome::Error(e) = client.call(call).await else {
            panic!("expected bad_value");
        };
        assert_eq!(
            (e.code, e.message.as_str()),
            (ErrorCode::BadValue, "Enter a host.")
        );
    }
    let other = tempfile::tempdir().unwrap();
    let outside = other.path().to_str().unwrap();
    let call = Request::ConnectionCreate(new_connection(outside, phone_mysql(3306), None));
    assert_eq!(error(client.call(call).await), ErrorCode::NotFound);
    assert!(saved_connections(&path).is_empty());
    assert!(notices.try_recv().is_err());
}

#[tokio::test]
async fn connection_test_against_a_closed_port_is_connect_failed_and_saves_nothing() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    let port = {
        let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        listener.local_addr().unwrap().port()
    };
    let (server, mut client, _) = paired(dir.path()).await;
    let mut notices = server.notices().unwrap();
    let call = Request::ConnectionTest(new_connection(&path, phone_mysql(port), Some("x")));
    let Outcome::Error(e) = client.call(call).await else {
        panic!("expected connect_failed");
    };
    assert_eq!(e.code, ErrorCode::ConnectFailed);
    assert!(!e.message.is_empty());
    assert!(saved_connections(&path).is_empty());
    assert!(notices.try_recv().is_err());
}

#[tokio::test]
async fn settings_set_changes_only_the_given_key_and_notices_the_desktop() {
    let dir = tempfile::tempdir().unwrap();
    let file = config(dir.path()).settings;
    let before = Settings {
        indent: Indent::Four,
        tx_mode: TxDefault::Manual,
        ..Settings::default()
    };
    before.save(&file).unwrap();
    let (server, mut client, _) = paired(dir.path()).await;
    let mut notices = server.notices().unwrap();

    let call = Request::SettingsSet(SettingsSetParams {
        tx_manual: None,
        ask_dangerous: Some(false),
        keep_history: None,
    });
    let got: SettingsResult = result(client.call(call).await);
    assert_eq!(
        got,
        SettingsResult {
            tx_manual: true,
            ask_dangerous: false,
            keep_history: true,
        }
    );
    assert_eq!(
        Settings::load(&file).unwrap(),
        Settings {
            ask_dangerous: false,
            ..before
        }
    );
    assert_eq!(notices.try_recv().unwrap(), Notice::SettingsChanged);
    let got: SettingsResult = result(client.call(Request::SettingsGet).await);
    assert!(!got.ask_dangerous);
}

#[tokio::test]
#[ignore = "needs docker compose"]
async fn mysql_connection_test_then_create_then_session_open() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    let (_server, mut phone, _) = paired(dir.path()).await;

    let call = Request::ConnectionTest(new_connection(
        &path,
        phone_mysql(3306),
        Some(MYSQL_PASSWORD),
    ));
    let tested: TestResult = result(phone.call(call).await);
    assert!(tested.server_version.starts_with("MySQL"), "{tested:?}");
    assert!(tested.elapsed_ms < 10_000);

    let call = Request::ConnectionCreate(new_connection(
        &path,
        phone_mysql(3306),
        Some(MYSQL_PASSWORD),
    ));
    let created: Created = result(phone.call(call).await);
    let open = Request::SessionOpen(OpenParams {
        project: path.clone(),
        connection: created.connection.id.clone(),
        password: Some(MYSQL_PASSWORD.into()),
        ssh_secret: None,
    });
    let session: Session = result(phone.call(open).await);
    assert_eq!(session.connection, created.connection.id);
    assert_eq!(session.name, "Phone MySQL");
    assert!(session.server_version.starts_with("MySQL"));
}

fn connection_goldens() {
    let project = "/home/me/shop";
    let form = ConnectionConfig {
        name: "Shop staging".into(),
        host: "db.internal".into(),
        database: "shop".into(),
        user: "app".into(),
        environment: Environment::Staging,
        ..ConnectionConfig::new(Engine::Mysql)
    };
    let requests = [
        (
            "connection.defaults.request.json",
            90,
            Request::ConnectionDefaults(DefaultsParams {
                engine: Engine::Mysql,
            }),
        ),
        (
            "connection.test.request.json",
            91,
            Request::ConnectionTest(new_connection(project, form.clone(), Some("hunter2"))),
        ),
        (
            "connection.create.request.json",
            92,
            Request::ConnectionCreate(new_connection(project, form, Some("hunter2"))),
        ),
        (
            "settings.set.request.json",
            93,
            Request::SettingsSet(SettingsSetParams {
                tx_manual: None,
                ask_dangerous: Some(false),
                keep_history: None,
            }),
        ),
    ];
    for (name, id, request) in requests {
        golden_request(name, id, request);
    }
    golden(
        "connection.defaults.result.json",
        &answer(90, ConnectionConfig::new(Engine::Mysql)),
    );
    golden(
        "connection.test.result.json",
        &answer(
            91,
            TestResult {
                elapsed_ms: 38,
                server_version: "MySQL 8.4.3".into(),
            },
        ),
    );
    let connection = Connection {
        id: "shop_staging".into(),
        name: "Shop staging".into(),
        engine: Engine::Mysql,
        address: "mysql://app@db.internal:3306/shop?ssl-mode=PREFERRED".into(),
        environment: Environment::Staging,
        color: None,
        read_only: false,
        keychain: true,
        ssh_tunnel: false,
    };
    golden(
        "connection.create.result.json",
        &answer(
            92,
            Created {
                connection: connection.clone(),
                warning: None,
            },
        ),
    );
    golden(
        "connection.create.warning.result.json",
        &answer(
            92,
            Created {
                connection,
                warning: Some("keychain: Platform secure storage failure: no keyring".into()),
            },
        ),
    );
    golden(
        "settings.set.result.json",
        &answer(
            93,
            SettingsResult {
                tx_manual: false,
                ask_dangerous: false,
                keep_history: true,
            },
        ),
    );
}

/// A port nothing listens on.
fn closed_port() -> u16 {
    let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    listener.local_addr().unwrap().port()
}

#[tokio::test]
async fn a_fifth_socket_that_has_not_authenticated_is_closed() {
    let dir = tempfile::tempdir().unwrap();
    let (server, mut phone, _) = paired(dir.path()).await;
    let mut waiting = Vec::new();
    for _ in 0..4 {
        waiting.push(TcpStream::connect(server.local_addr()).await.unwrap());
    }
    let mut fifth = TcpStream::connect(server.local_addr()).await.unwrap();
    let mut byte = [0; 1];
    let read = tokio::time::timeout(WAIT, fifth.read(&mut byte))
        .await
        .expect("the server closes in time");
    assert!(matches!(read, Ok(0) | Err(_)), "{read:?}");
    // The paired phone is not counted with them.
    let _: Empty = result(phone.call(Request::Ping).await);
    // Once one leaves, a new socket gets an answer again.
    drop(waiting.pop());
    let started = Instant::now();
    loop {
        let mut next = Client::connect(&server).await;
        next.send(Request::Ping).await;
        if let Some(answer) = next.recv().await {
            assert_eq!(error(answer.outcome), ErrorCode::Unauthorized);
            break;
        }
        assert!(started.elapsed() < WAIT, "no room for a new socket");
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

#[tokio::test]
async fn twenty_pipelined_calls_run_at_most_eight_at_once() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    // A database that never greets: each `connection.test` running holds one socket.
    let silent = tokio::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0))
        .await
        .unwrap();
    let form = ConnectionConfig {
        encryption: Encryption::Off,
        ..phone_mysql(silent.local_addr().unwrap().port())
    };
    let (_server, mut phone, _) = paired(dir.path()).await;
    for _ in 0..20 {
        let call = Request::ConnectionTest(new_connection(&path, form.clone(), Some("x")));
        phone.send(call).await;
    }
    let accept = || async {
        tokio::time::timeout(WAIT, silent.accept())
            .await
            .expect("a call connects")
            .unwrap()
            .0
    };
    let mut held = Vec::new();
    for _ in 0..8 {
        held.push(accept().await);
    }
    let ninth = tokio::time::timeout(Duration::from_millis(500), silent.accept()).await;
    assert!(ninth.is_err(), "a ninth call ran");
    // Closed, the eight fail and the next calls start.
    drop(held);
    for _ in 0..12 {
        drop(accept().await);
    }
    for _ in 0..20 {
        let answer = phone.recv().await.expect("an answer");
        assert_eq!(error(answer.outcome), ErrorCode::ConnectFailed);
    }
}

#[tokio::test]
async fn an_answer_over_1_mib_is_too_large_and_the_socket_stays() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    // 700 KiB on disk, twice that as a JSON string.
    std::fs::write(Path::new(&path).join("quotes.sql"), "\"".repeat(700 << 10)).unwrap();
    let (_server, mut phone, _) = paired(dir.path()).await;
    let read = Request::FilesRead(file(&path, "quotes.sql"));
    let Outcome::Error(e) = phone.call(read).await else {
        panic!("expected too_large");
    };
    assert_eq!(e.code, ErrorCode::TooLarge);
    let _: Empty = result(phone.call(Request::Ping).await);
}

/// A tunnel to an SSH server that is not there.
fn tunnel_to_nowhere(auth: SshAuth, user: &str) -> ConnectionConfig {
    ConnectionConfig {
        ssh_tunnel: true,
        ssh: SshConfig {
            host: "127.0.0.1".into(),
            port: closed_port(),
            user: user.into(),
            auth,
            key_file: if auth == SshAuth::Key {
                "/home/me/.ssh/id_ed25519".into()
            } else {
                String::new()
            },
        },
        ..phone_mysql(3306)
    }
}

#[tokio::test]
async fn a_key_file_or_agent_tunnel_from_the_phone_must_match_the_project() {
    let dir = tempfile::tempdir().unwrap();
    let saved = ConnectionConfig {
        id: "bastion".into(),
        ..tunnel_to_nowhere(SshAuth::Agent, "me")
    };
    let path = project(dir.path(), vec![saved.clone()]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let message = "To use a key file or the SSH agent from the phone, the tunnel must match \
                   one already used in this project.";
    for form in [
        tunnel_to_nowhere(SshAuth::Agent, "other"),
        tunnel_to_nowhere(SshAuth::Key, "me"),
    ] {
        for call in [
            Request::ConnectionTest(new_connection(&path, form.clone(), None)),
            Request::ConnectionCreate(new_connection(&path, form.clone(), None)),
        ] {
            let Outcome::Error(e) = phone.call(call).await else {
                panic!("expected bad_value");
            };
            assert_eq!((e.code, e.message.as_str()), (ErrorCode::BadValue, message));
        }
    }
    assert_eq!(saved_connections(&path).len(), 1);
    // The project's own tunnel passes, and fails only at the closed SSH port.
    let call = Request::ConnectionTest(new_connection(&path, saved.clone(), None));
    assert_eq!(error(phone.call(call).await), ErrorCode::ConnectFailed);
    // A password comes from the phone, so any tunnel may take one.
    let form = tunnel_to_nowhere(SshAuth::Password, "anyone");
    let call = Request::ConnectionTest(NewConnectionParams {
        ssh_secret: Some("pw".into()),
        ..new_connection(&path, form.clone(), None)
    });
    assert_eq!(error(phone.call(call).await), ErrorCode::ConnectFailed);
    let call = Request::ConnectionCreate(new_connection(&path, form, None));
    let _: Created = result(phone.call(call).await);
}

#[tokio::test]
async fn connection_test_never_uses_a_remembered_ssh_secret() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    let (_server, mut phone, _) = paired(dir.path()).await;
    let form = tunnel_to_nowhere(SshAuth::Password, "remembered");
    ssh::remember(&form.ssh, "the desktop's".into());
    let call = Request::ConnectionTest(new_connection(&path, form, None));
    assert_eq!(error(phone.call(call).await), ErrorCode::SshSecretRequired);
}

#[tokio::test]
async fn an_ssh_secret_that_failed_is_not_remembered() {
    let dir = tempfile::tempdir().unwrap();
    let saved = ConnectionConfig {
        id: "local".into(),
        ..tunnel_to_nowhere(SshAuth::Password, "unremembered")
    };
    let path = project(dir.path(), vec![saved.clone()]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let open = Request::SessionOpen(OpenParams {
        ssh_secret: Some("wrong".into()),
        ..match open_request(&path, Some("pw")) {
            Request::SessionOpen(p) => p,
            _ => unreachable!(),
        }
    });
    assert_eq!(error(phone.call(open).await), ErrorCode::ConnectFailed);
    let test = Request::ConnectionTest(NewConnectionParams {
        ssh_secret: Some("wrong too".into()),
        ..new_connection(&path, saved.clone(), Some("pw"))
    });
    assert_eq!(error(phone.call(test).await), ErrorCode::ConnectFailed);
    assert_eq!(ssh::secret(&saved.ssh), None);
}

#[tokio::test]
async fn only_visible_folders_of_sql_files_are_deleted_or_renamed() {
    let dir = tempfile::tempdir().unwrap();
    let path = project(dir.path(), Vec::new());
    let root = PathBuf::from(&path);
    put(
        &root,
        &[
            ".git/config",
            "src/main.rs",
            "deep/a.sql",
            "deep/inner/b.rs",
            "queries/a.sql",
            "queries/inner/b.sql",
        ],
    );
    let (_server, mut phone, _) = paired(dir.path()).await;
    for folder in [".git", "src", "deep", "deep/inner"] {
        let delete = Request::FilesDelete(file(&path, folder));
        assert_eq!(
            error(phone.call(delete).await),
            ErrorCode::BadParams,
            "{folder}"
        );
        let rename = rename_request(&path, folder, "moved");
        assert_eq!(
            error(phone.call(rename).await),
            ErrorCode::BadParams,
            "{folder}"
        );
        assert!(root.join(folder).is_dir(), "{folder}");
    }
    let hidden = rename_request(&path, "queries", ".queries");
    assert_eq!(error(phone.call(hidden).await), ErrorCode::BadParams);
    let _: Empty = result(phone.call(rename_request(&path, "queries", "kept")).await);
    assert!(root.join("kept/inner/b.sql").is_file());
}

// --- PostgreSQL ------------------------------------------------------------------

/// The PostgreSQL of `docker-compose.yml` (`docker compose up -d --wait postgres`).
fn postgres() -> ConnectionConfig {
    ConnectionConfig {
        id: "local".into(),
        name: "Local PostgreSQL".into(),
        host: "127.0.0.1".into(),
        database: "deadlock".into(),
        user: "deadlock".into(),
        keychain: false,
        ..ConnectionConfig::new(Engine::Postgres)
    }
}

/// A phone works a PostgreSQL connection as it works the others: the session, the
/// tree, rows and edits, structure, objects and queries.
#[tokio::test]
#[ignore = "needs docker compose"]
async fn postgres_works_through_the_remote_server() {
    let dir = tempfile::tempdir().unwrap();
    let admin = connect(&postgres(), MYSQL_PASSWORD).await.unwrap();
    run(&*admin, "DROP TABLE IF EXISTS remote_pg").await;
    run(
        &*admin,
        "CREATE TABLE remote_pg (id int PRIMARY KEY, name text NOT NULL, at timestamptz)",
    )
    .await;
    run(
        &*admin,
        "INSERT INTO remote_pg VALUES (1, 'a', now()), (2, 'b', NULL)",
    )
    .await;
    let path = project(dir.path(), vec![postgres()]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    assert_eq!(session.engine, Engine::Postgres);
    assert!(session.server_version.starts_with("PostgreSQL "));
    let s = session.session;

    // The tree.
    let children = |path: &[&str]| {
        Request::TreeChildren(ChildrenParams {
            session: s,
            path: path.iter().map(|p| (*p).to_owned()).collect(),
            hidden: false,
        })
    };
    let root: ChildrenResult = result(phone.call(children(&[])).await);
    assert_eq!(root.nodes[0].name, "public");
    let tables: ChildrenResult = result(phone.call(children(&["public", "Tables"])).await);
    assert!(tables.nodes.iter().any(|n| n.name == "remote_pg"));

    // Rows and an edit.
    let open = Request::TableOpen(TableParams {
        session: s,
        schema: "public".into(),
        table: "remote_pg".into(),
        filter: "name <> $$x$$".into(),
        order: "id".into(),
    });
    let view: View = result(phone.call(open).await);
    let v = view.view;
    let rows: Rows = result(phone.call(rows_request(v, 0, 100)).await);
    assert_eq!(firsts(&rows), ["1", "2"]);
    let _: Pending = result(
        phone
            .call(set_request(v, RowId::Loaded(1), 1, Some("it's")))
            .await,
    );
    let _: Value2 = result(phone.call(apply_request(v, true)).await);
    assert_eq!(
        read_back(&*admin, "remote_pg").await[1][1].as_deref(),
        Some("it's")
    );

    // Structure, its lists, and an action.
    let structure: StructureResult = result(
        phone
            .call(Request::StructureGet(StructureParams {
                session: s,
                schema: "public".into(),
                table: "remote_pg".into(),
            }))
            .await,
    );
    assert!(structure.structure.postgres);
    assert_eq!(structure.forms[1].data_type, "text");
    let lists: ListsResult = result(
        phone
            .call(Request::StructureLists(SessionParams { session: s }))
            .await,
    );
    assert!(lists.column_types.iter().any(|t| t == "jsonb"));
    assert_eq!(lists.index_kinds, ["index", "unique", "primary key"]);
    let add = StructureAction::AddColumn {
        column: NewColumn {
            name: "note".into(),
            data_type: "text".into(),
            nullable: true,
            ..NewColumn::default()
        },
    };
    let params = ActionParams {
        session: s,
        schema: "public".into(),
        table: "remote_pg".into(),
        action: add,
        confirmed: true,
    };
    let preview: StructurePreview =
        result(phone.call(Request::StructurePreview(params.clone())).await);
    assert_eq!(
        preview.statements,
        ["alter table \"public\".\"remote_pg\" add column \"note\" text"]
    );
    let _: StructureApplied = result(phone.call(Request::StructureApply(params)).await);

    // Objects.
    let kinds: KindsResult = result(
        phone
            .call(Request::ObjectKinds(SessionParams { session: s }))
            .await,
    );
    assert!(
        kinds
            .kinds
            .iter()
            .any(|k| k.kind == ObjectKind::MaterializedView)
    );
    run(
        &*admin,
        "CREATE OR REPLACE VIEW remote_pg_v AS SELECT id FROM remote_pg",
    )
    .await;
    let def: ObjectDefinition = result(
        phone
            .call(object_get(
                s,
                ObjectRef::new("public", "remote_pg_v", ObjectKind::View),
            ))
            .await,
    );
    assert_eq!(def.flavor, Flavor::Postgres);

    // Queries: notices, a switch of schema read back.
    let ran = run_text(
        &mut phone,
        s,
        "DO $$ BEGIN RAISE NOTICE 'hi'; END $$;\nSET search_path TO public;\nSELECT 1 AS one",
    )
    .await;
    assert_eq!(ran.statements.len(), 3, "{:?}", ran.statements);
    assert_eq!(ran.statements[0].messages, ["NOTICE: hi"]);
    assert_eq!(ran.statements[2].results[0].columns[0].name, "one");

    run(&*admin, "DROP VIEW remote_pg_v").await;
    run(&*admin, "DROP TABLE remote_pg").await;
}

/// Any JSON answer.
type Value2 = serde_json::Value;

// --- Bind variables ----------------------------------------------------------------

fn bound_request(
    session: u64,
    text: &str,
    at: Option<usize>,
    confirmed: bool,
    binds: &[(&str, Option<&str>)],
) -> Request {
    Request::QueryRun(RunParams {
        binds: Some(
            binds
                .iter()
                .map(|(n, v)| ((*n).to_owned(), v.map(str::to_owned)))
                .collect(),
        ),
        ..match run_request(session, text, at, confirmed) {
            Request::QueryRun(p) => p,
            _ => unreachable!(),
        }
    })
}

/// The first cell of each statement's first result set.
fn first_cells(ran: &Run) -> Vec<Option<String>> {
    ran.statements
        .iter()
        .map(|s| {
            assert_eq!(s.error, None, "{}", s.text);
            s.results[0].rows.as_ref().unwrap().rows[0][0].clone()
        })
        .collect()
}

/// A run with bind variables asks for their values once its confirmation is given, and
/// runs bound; a phone that sends no `binds` gets the database's own refusal, as
/// before. `at` asks only for the statement it runs.
#[tokio::test]
#[ignore = "needs docker compose"]
async fn postgres_runs_ask_for_bind_values() {
    let dir = tempfile::tempdir().unwrap();
    let admin = connect(&postgres(), MYSQL_PASSWORD).await.unwrap();
    run(&*admin, "DROP TABLE IF EXISTS remote_binds").await;
    run(&*admin, "CREATE TABLE remote_binds (id int)").await;
    run(&*admin, "INSERT INTO remote_binds VALUES (1), (2)").await;
    let path = project(dir.path(), vec![postgres()]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    let s = session.session;

    let text = "SELECT $1::int + 1;\nSELECT $2::text, $1::int";
    let ran: Run = result(phone.call(bound_request(s, text, None, false, &[])).await);
    assert_eq!(
        ran.binds.as_deref(),
        Some(&["$1".to_owned(), "$2".to_owned()][..])
    );
    assert!(ran.confirm.is_none() && ran.statements.is_empty());
    // A value missing still asks, for all of them.
    let ran: Run = result(
        phone
            .call(bound_request(s, text, None, false, &[("$1", Some("41"))]))
            .await,
    );
    assert_eq!(ran.binds.map(|b| b.len()), Some(2));
    let ran: Run = result(
        phone
            .call(bound_request(
                s,
                text,
                None,
                false,
                &[("$1", Some("41")), ("$2", None)],
            ))
            .await,
    );
    assert!(ran.binds.is_none());
    assert_eq!(first_cells(&ran), [Some("42".to_owned()), None]);

    // `at` on the first statement: only its names.
    let ran: Run = result(
        phone
            .call(bound_request(s, text, Some(3), false, &[]))
            .await,
    );
    assert_eq!(ran.binds.as_deref(), Some(&["$1".to_owned()][..]));

    // Without `binds`: plain text, refused by the server.
    let ran: Run = result(
        phone
            .call(run_request(s, "SELECT $1::int", None, false))
            .await,
    );
    assert!(ran.binds.is_none());
    let error = ran.statements[0].error.as_deref().unwrap();
    assert!(error.contains("$1"), "{error}");

    // The confirmation comes first, then the values; nothing runs until both are given.
    let text = "DELETE FROM remote_binds;\nSELECT $1::int";
    let ran: Run = result(phone.call(bound_request(s, text, None, false, &[])).await);
    assert!(ran.confirm.is_some() && ran.binds.is_none());
    let ran: Run = result(phone.call(bound_request(s, text, None, true, &[])).await);
    assert!(ran.confirm.is_none());
    assert_eq!(ran.binds.as_deref(), Some(&["$1".to_owned()][..]));
    assert!(ran.statements.is_empty());
    assert_eq!(read_back(&*admin, "remote_binds").await.len(), 2);
    let ran: Run = result(
        phone
            .call(bound_request(s, text, None, true, &[("$1", Some("7"))]))
            .await,
    );
    assert_eq!(ran.statements[0].results[0].affected_rows, Some(2));
    assert_eq!(
        ran.statements[1].results[0].rows.as_ref().unwrap().rows[0][0].as_deref(),
        Some("7")
    );

    run(&*admin, "DROP TABLE remote_binds").await;
}

/// Oracle's `:name` binds: upper-cased names, NULL for a missing value.
#[tokio::test]
#[ignore = "needs docker compose"]
async fn oracle_runs_ask_for_bind_values() {
    let dir = tempfile::tempdir().unwrap();
    let oracle = ConnectionConfig {
        id: "local".into(),
        name: "Local Oracle".into(),
        host: "127.0.0.1".into(),
        port: 1521,
        database: "FREEPDB1".into(),
        user: "deadlock".into(),
        keychain: false,
        ..ConnectionConfig::new(Engine::Oracle)
    };
    let path = project(dir.path(), vec![oracle]);
    let (_server, mut phone, _) = paired(dir.path()).await;
    let session: Session = result(phone.call(open_request(&path, Some(MYSQL_PASSWORD))).await);
    let s = session.session;

    let text = "SELECT :name || '!' FROM dual;\nSELECT NVL(:Other, 'none') FROM dual";
    let ran: Run = result(phone.call(bound_request(s, text, None, false, &[])).await);
    assert_eq!(
        ran.binds.as_deref(),
        Some(&["NAME".to_owned(), "OTHER".to_owned()][..])
    );
    let ran: Run = result(
        phone
            .call(bound_request(
                s,
                text,
                None,
                false,
                &[("NAME", Some("hi")), ("OTHER", None)],
            ))
            .await,
    );
    assert_eq!(
        first_cells(&ran),
        [Some("hi!".to_owned()), Some("none".to_owned())]
    );
}
