//! PostgreSQL on `tokio-postgres`, with TLS through rustls. One saved connection is one
//! database; its schemas are the tree's schema level.
//!
//! Statements typed by the user run on the simple query protocol, so every value
//! arrives as the server's own text (arrays, ranges, enums and any extension type
//! included) and `DO` blocks, `SET` and multi-statement text run as `psql` runs them.
//! Their column types come from preparing the statement first; a statement the
//! server will not prepare still runs, with its columns typed as text.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use std::time::Duration;

use chrono::{NaiveDate, NaiveDateTime, TimeDelta};
use futures_util::StreamExt;
use tokio::sync::oneshot;
use tokio_postgres::config::SslMode;
use tokio_postgres::types::{FromSql, ToSql, Type};
use tokio_postgres::{AsyncMessage, CancelToken, Client, SimpleQueryMessage};

use crate::classify::{Kind, Statement, classify};
use crate::connection::{ConnectionConfig, Encryption, Engine};
use crate::driver::{
    BoxFuture, Capabilities, Column, Driver, DriverError, ObjectNode, ObjectPath, Result,
    ResultStream, Value, page_size,
};

mod config;
mod objects;
mod plan;
mod schema;
mod search;
mod sessions;
mod structure;
mod table;
mod tls;

/// The `application_name` of Deadlock's sessions, as `pg_stat_activity` shows it.
pub(crate) const APPLICATION: &str = "Deadlock";

/// Settings the app reads values in: ISO dates, hex `bytea`, standard strings.
const SESSION_SETUP: &str = "SET DateStyle = 'ISO, YMD'; SET IntervalStyle = 'postgres'; \
     SET bytea_output = 'hex'; SET standard_conforming_strings = on";

pub struct Postgres {
    /// The SSH tunnel the connection goes through: closes with the driver.
    pub(crate) tunnel: Option<crate::ssh::Tunnel>,
    client: Arc<Client>,
    cancel: CancelToken,
    tls: tls::Tls,
    pid: i32,
    /// `server_version_num`: 160004 for 16.4.
    version_num: u32,
    version: String,
    /// Held while a statement runs (its rows included), so other calls wait for it.
    busy: Arc<tokio::sync::Mutex<()>>,
    /// Auto-commit; in Manual mode each statement first opens a transaction block.
    auto: Arc<AtomicBool>,
    /// Writes are refused before sending; every transaction is also read-only on the
    /// server (`default_transaction_read_only`).
    read_only: bool,
    /// `RAISE NOTICE` and other notices of the running statement, for Messages.
    notices: Arc<Mutex<Vec<String>>>,
}

/// The user name libpq signs in with when none is given: the OS user.
fn default_user() -> String {
    std::env::var("USER")
        .or_else(|_| std::env::var("USERNAME"))
        .unwrap_or_else(|_| "postgres".into())
}

/// `via`: the address to dial instead of the host (an SSH tunnel's end), which keeps
/// the host's name for Verify certificate.
fn pg_config(
    config: &ConnectionConfig,
    password: &str,
    via: Option<std::net::IpAddr>,
) -> tokio_postgres::Config {
    let mut c = tokio_postgres::Config::new();
    let user = config.user.trim();
    c.host(&config.host);
    if let Some(addr) = via {
        c.hostaddr(addr);
    }
    c.port(config.port)
        .user(if user.is_empty() {
            default_user()
        } else {
            user.to_owned()
        })
        .application_name(APPLICATION)
        .connect_timeout(Duration::from_secs(30))
        .ssl_mode(match config.encryption {
            Encryption::Off => SslMode::Disable,
            Encryption::Prefer => SslMode::Prefer,
            Encryption::Require | Encryption::VerifyCertificate => SslMode::Require,
        });
    if !password.is_empty() {
        c.password(password);
    }
    let db = config.database.trim();
    if !db.is_empty() {
        c.dbname(db);
    }
    c
}

/// Connects to `config`'s host, or through `via` (see [`pg_config`]).
pub async fn connect(
    config: &ConnectionConfig,
    password: &str,
    via: Option<std::net::IpAddr>,
) -> Result<Postgres> {
    connect_with(config, password, via, tls::new(config.encryption)?).await
}

async fn connect_with(
    config: &ConnectionConfig,
    password: &str,
    via: Option<std::net::IpAddr>,
    tls: tls::Tls,
) -> Result<Postgres> {
    let (client, connection) = pg_config(config, password, via)
        .connect(tls.clone())
        .await
        .map_err(|e| match tls::refusal(&e, &config.host) {
            Some(text) => DriverError::Invalid(text),
            None => e.into(),
        })?;
    let notices: Arc<Mutex<Vec<String>>> = Arc::default();
    tokio::spawn(drive(connection, Arc::clone(&notices)));
    client.batch_execute(SESSION_SETUP).await?;
    if config.read_only {
        client
            .batch_execute("SET default_transaction_read_only = on")
            .await?;
    }
    let row = client
        .query_one(
            "SELECT current_setting('server_version'), \
             current_setting('server_version_num')::int, pg_backend_pid()",
            &[],
        )
        .await?;
    let raw: String = row.get(0);
    let num: i32 = row.get(1);
    Ok(Postgres {
        tunnel: None,
        cancel: client.cancel_token(),
        client: Arc::new(client),
        tls,
        pid: row.get(2),
        version_num: u32::try_from(num).unwrap_or(0),
        version: version_label(&raw),
        busy: Arc::default(),
        auto: Arc::new(AtomicBool::new(true)),
        read_only: config.read_only,
        notices,
    })
}

/// Drives the connection, keeping notices for Messages. Ends when the client is
/// dropped or the server closes the session.
async fn drive<S, T>(
    mut connection: tokio_postgres::Connection<S, T>,
    notices: Arc<Mutex<Vec<String>>>,
) where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
{
    loop {
        match std::future::poll_fn(|cx| connection.poll_message(cx)).await {
            Some(Ok(AsyncMessage::Notice(n))) => {
                // `BEGIN` inside a block, `COMMIT` outside one: the driver's own, not news.
                if !matches!(n.code().code(), "25001" | "25P01") {
                    lock(&notices).push(format!("{}: {}", n.severity(), n.message()));
                }
            }
            Some(Ok(_)) => {}
            Some(Err(e)) => {
                eprintln!("deadlock: postgres: connection: {}", error_text(&e));
                return;
            }
            None => return,
        }
    }
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// `16.4 (Debian 16.4-1.pgdg120+1)` → `PostgreSQL 16.4`.
fn version_label(raw: &str) -> String {
    format!(
        "PostgreSQL {}",
        raw.split_whitespace().next().unwrap_or(raw)
    )
}

/// The text of an error, as the user reads it: the server's severity, SQLSTATE and
/// message with its detail and hint, or the client's error and its cause.
pub(crate) fn error_text(e: &tokio_postgres::Error) -> String {
    if let Some(db) = e.as_db_error() {
        let mut s = format!("{} {}: {}", db.severity(), db.code().code(), db.message());
        if let Some(d) = db.detail() {
            s.push_str(&format!("\nDETAIL: {d}"));
        }
        if let Some(h) = db.hint() {
            s.push_str(&format!("\nHINT: {h}"));
        }
        return s;
    }
    let mut s = e.to_string();
    let mut source = std::error::Error::source(e);
    while let Some(c) = source {
        s.push_str(&format!(": {c}"));
        source = c.source();
    }
    s
}

/// Whether the session behind `e` is gone: the socket closed or failed, or the server
/// ended it (`pg_terminate_backend`, shutdown) or refused the connection.
pub(crate) fn is_lost(e: &tokio_postgres::Error) -> bool {
    if e.is_closed() {
        return true;
    }
    if let Some(code) = e.code() {
        let c = code.code();
        return matches!(c, "57P01" | "57P02" | "57P03") || c.starts_with("08");
    }
    let mut source = std::error::Error::source(e);
    while let Some(c) = source {
        if c.is::<std::io::Error>() {
            return true;
        }
        source = c.source();
    }
    false
}

/// A cell read as text, whatever its type: text-like types as they are; `bool`,
/// integers, floats and `"char"` formatted. Catalog queries cast anything else.
pub(crate) struct AnyText(pub Option<String>);

impl<'a> FromSql<'a> for AnyText {
    fn from_sql(
        ty: &Type,
        raw: &'a [u8],
    ) -> std::result::Result<Self, Box<dyn std::error::Error + Sync + Send>> {
        let bytes = |n: usize| -> std::result::Result<&[u8], String> {
            raw.get(..n)
                .filter(|_| raw.len() == n)
                .ok_or_else(|| format!("{} takes {n} bytes", ty.name()))
        };
        let text = match *ty {
            Type::BOOL => (raw.first() == Some(&1)).to_string(),
            Type::INT2 => i16::from_be_bytes(bytes(2)?.try_into()?).to_string(),
            Type::INT4 => i32::from_be_bytes(bytes(4)?.try_into()?).to_string(),
            Type::OID | Type::XID | Type::REGPROC | Type::REGCLASS | Type::REGTYPE => {
                u32::from_be_bytes(bytes(4)?.try_into()?).to_string()
            }
            Type::INT8 => i64::from_be_bytes(bytes(8)?.try_into()?).to_string(),
            Type::FLOAT4 => f32::from_be_bytes(bytes(4)?.try_into()?).to_string(),
            Type::FLOAT8 => f64::from_be_bytes(bytes(8)?.try_into()?).to_string(),
            Type::CHAR => char::from(raw.first().copied().unwrap_or(b' ')).to_string(),
            // jsonb's binary form is a version byte, then the text.
            Type::JSONB => String::from_utf8(raw.get(1..).unwrap_or_default().to_vec())?,
            _ => String::from_utf8(raw.to_vec())?,
        };
        Ok(Self(Some(text)))
    }

    fn from_sql_null(
        _: &Type,
    ) -> std::result::Result<Self, Box<dyn std::error::Error + Sync + Send>> {
        Ok(Self(None))
    }

    fn accepts(_: &Type) -> bool {
        true
    }
}

/// Every row of `sql`, each column as text ([`AnyText`]).
pub(crate) async fn texts(
    client: &Client,
    sql: &str,
    params: &[&(dyn ToSql + Sync)],
) -> Result<Vec<Vec<Option<String>>>> {
    let rows = client.query(sql, params).await?;
    rows.iter()
        .map(|r| {
            (0..r.len())
                .map(|i| r.try_get::<_, AnyText>(i).map(|t| t.0))
                .collect::<std::result::Result<Vec<_>, _>>()
                .map_err(DriverError::from)
        })
        .collect()
}

/// Column `i` of a [`texts`] row, empty when NULL or missing.
pub(crate) fn col(row: &[Option<String>], i: usize) -> String {
    row.get(i).cloned().flatten().unwrap_or_default()
}

/// Column `i` of a [`texts`] row as a number.
pub(crate) fn num<T: std::str::FromStr>(row: &[Option<String>], i: usize) -> Option<T> {
    row.get(i)?.as_deref()?.parse().ok()
}

/// A name in double quotes, quotes inside doubled.
pub(crate) fn ident(name: &str) -> String {
    format!("\"{}\"", name.replace('"', "\"\""))
}

/// `"schema"."name"`.
pub(crate) fn qualified(schema: &str, name: &str) -> String {
    format!("{}.{}", ident(schema), ident(name))
}

/// A string literal (`standard_conforming_strings` is on: only `'` doubles).
pub(crate) fn literal(s: &str) -> String {
    format!("'{}'", s.replace('\'', "''"))
}

/// The SQLSTATE of a server error.
pub(crate) fn sqlstate(e: &DriverError) -> Option<&str> {
    match e {
        DriverError::Postgres(e) => e.code().map(|c| c.code()),
        _ => None,
    }
}

/// Whether a statement must run outside a transaction block, so Manual mode opens
/// none for it (as `psql` does with `AUTOCOMMIT off`), or controls the block itself.
fn opens_no_block(s: &Statement, text: &str) -> bool {
    // SAVEPOINT, RELEASE, LOCK and SET TRANSACTION want a block: they get one.
    if s.kind == Kind::Transaction
        && matches!(
            s.verb.as_str(),
            "BEGIN" | "START" | "COMMIT" | "END" | "ROLLBACK" | "ABORT" | "PREPARE"
        )
    {
        return true;
    }
    let words: Vec<String> = crate::split::tokens(text, Engine::Postgres)
        .into_iter()
        .take(6)
        .map(|r| text[r].to_ascii_uppercase())
        .collect();
    let w = |i: usize| words.get(i).map_or("", String::as_str);
    match w(0) {
        "VACUUM" | "CHECKPOINT" => true,
        "CREATE" | "DROP" => {
            matches!(w(1), "DATABASE" | "TABLESPACE" | "SUBSCRIPTION")
                || (w(1) == "INDEX" && w(2) == "CONCURRENTLY")
                || (w(1) == "UNIQUE" && w(2) == "INDEX" && w(3) == "CONCURRENTLY")
        }
        "ALTER" => w(1) == "SYSTEM" || (w(1) == "DATABASE" && words.contains(&"SET".into())),
        "REINDEX" => {
            matches!(w(1), "DATABASE" | "SYSTEM") || words.iter().any(|x| x == "CONCURRENTLY")
        }
        "DISCARD" => w(1) == "ALL",
        _ => false,
    }
}

impl Postgres {
    /// `server_version_num` is at least `n` (`130000` for 13).
    pub(crate) fn at_least(&self, n: u32) -> bool {
        self.version_num >= n
    }

    /// Runs `f` on the client, after any statement that is running.
    async fn call<'a, T, F>(&'a self, f: impl FnOnce(&'a Client) -> F) -> Result<T>
    where
        F: std::future::Future<Output = Result<T>> + 'a,
    {
        let _busy = self.busy.lock().await;
        f(&self.client).await
    }

    fn take_notices(&self) -> Vec<String> {
        std::mem::take(&mut *lock(&self.notices))
    }
}

impl Driver for Postgres {
    fn capabilities(&self) -> Capabilities {
        Capabilities::SQL
    }

    fn session_id(&self) -> Option<u64> {
        u64::try_from(self.pid).ok()
    }

    fn server_version(&self) -> &str {
        &self.version
    }

    fn execute<'a>(&'a self, text: &'a str) -> BoxFuture<'a, Result<ResultStream>> {
        let statement = classify(text, Engine::Postgres);
        let text = text.to_owned();
        let (client, busy, notices) = (
            Arc::clone(&self.client),
            Arc::clone(&self.busy),
            Arc::clone(&self.notices),
        );
        let begin = !self.auto.load(Ordering::Relaxed) && !opens_no_block(&statement, &text);
        Box::pin(async move {
            if self.read_only && statement.changes() {
                return Err(DriverError::ReadOnly(statement.verb));
            }
            let (head_tx, head) = oneshot::channel();
            tokio::spawn(async move {
                let _busy = busy.lock_owned().await;
                run(&client, &text, begin, &notices, head_tx).await;
            });
            head.await.map_err(|_| DriverError::Gone)?
        })
    }

    /// `$1`, `$2`… sent as parameters on the extended protocol, each as text the
    /// server reads as the type it inferred for it.
    fn execute_bound<'a>(
        &'a self,
        text: &'a str,
        binds: &'a [(String, Option<String>)],
    ) -> BoxFuture<'a, Result<ResultStream>> {
        if binds.is_empty() {
            return self.execute(text);
        }
        let statement = classify(text, Engine::Postgres);
        let text = text.to_owned();
        let binds = binds.to_vec();
        let (client, busy, notices) = (
            Arc::clone(&self.client),
            Arc::clone(&self.busy),
            Arc::clone(&self.notices),
        );
        let begin = !self.auto.load(Ordering::Relaxed) && !opens_no_block(&statement, &text);
        Box::pin(async move {
            if self.read_only && statement.changes() {
                return Err(DriverError::ReadOnly(statement.verb));
            }
            let (head_tx, head) = oneshot::channel();
            tokio::spawn(async move {
                let _busy = busy.lock_owned().await;
                run_bound(&client, &text, &binds, begin, &notices, head_tx).await;
            });
            head.await.map_err(|_| DriverError::Gone)?
        })
    }

    fn cancel(&self) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move {
            self.cancel.cancel_query(self.tls.clone()).await?;
            Ok(())
        })
    }

    fn classify<'a>(&'a self, text: &'a str) -> BoxFuture<'a, Result<Statement>> {
        Box::pin(async move { Ok(classify(text, Engine::Postgres)) })
    }

    /// Manual: each statement opens a block when none is open. Back to Auto commits
    /// the open one, as MySQL's `SET autocommit = 1` does.
    fn set_auto_commit(&self, on: bool) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move {
            let was = self.auto.swap(on, Ordering::Relaxed);
            if on && !was {
                self.call(|c| async move { Ok(c.batch_execute("COMMIT").await?) })
                    .await?;
                self.take_notices();
            }
            Ok(())
        })
    }

    fn end_transaction(&self, commit: bool) -> BoxFuture<'_, Result<()>> {
        Box::pin(async move {
            let sql = if commit { "COMMIT" } else { "ROLLBACK" };
            self.call(|c| async move { Ok(c.batch_execute(sql).await?) })
                .await?;
            self.take_notices();
            Ok(())
        })
    }

    /// Open: a transaction id is assigned (something was written), or the block
    /// failed and waits for a rollback. A block that only read has nothing to commit.
    fn transaction_open(&self) -> BoxFuture<'_, Result<bool>> {
        let sql = if self.at_least(130_000) {
            "SELECT pg_current_xact_id_if_assigned() IS NOT NULL"
        } else {
            "SELECT txid_current_if_assigned() IS NOT NULL"
        };
        Box::pin(async move {
            let r = self
                .call(|c| async move { Ok(c.query_one(sql, &[]).await?.get::<_, bool>(0)) })
                .await;
            match r {
                Err(e) if sqlstate(&e) == Some("25P02") => Ok(true),
                r => r,
            }
        })
    }

    fn table_info<'a>(
        &'a self,
        t: &'a crate::edit::TableRef,
    ) -> BoxFuture<'a, Result<crate::edit::TableInfo>> {
        Box::pin(self.call(move |c| table::table_info(c, t)))
    }

    fn structure<'a>(
        &'a self,
        t: &'a crate::edit::TableRef,
    ) -> BoxFuture<'a, Result<crate::structure::TableStructure>> {
        Box::pin(self.call(move |c| structure::structure(c, t)))
    }

    fn apply<'a>(
        &'a self,
        changes: &'a [crate::edit::Change],
        auto: bool,
    ) -> BoxFuture<'a, Result<()>> {
        if self.read_only {
            return Box::pin(async { Err(DriverError::ReadOnly("a submit".into())) });
        }
        Box::pin(async move {
            let r = self.call(move |c| table::apply(c, changes, auto)).await;
            self.take_notices();
            r
        })
    }

    /// Estimated: `EXPLAIN (FORMAT JSON)`. Measured: `EXPLAIN (ANALYZE, BUFFERS,
    /// FORMAT JSON)`, which runs the statement, writes included (in Manual mode inside
    /// the session's transaction).
    fn explain<'a>(
        &'a self,
        statement: &'a str,
        analyze: bool,
    ) -> BoxFuture<'a, Result<crate::plan::Plan>> {
        let auto = self.auto.load(Ordering::Relaxed);
        Box::pin(async move {
            if analyze && self.read_only {
                let s = classify(statement, Engine::Postgres);
                if s.changes() {
                    return Err(DriverError::ReadOnly(s.verb));
                }
            }
            let r = self
                .call(move |c| plan::explain(c, statement, analyze, auto))
                .await;
            self.take_notices();
            r
        })
    }

    fn sessions(&self) -> BoxFuture<'_, Result<crate::sessions::Snapshot>> {
        let own = self.pid;
        Box::pin(self.call(move |c| sessions::snapshot(c, own)))
    }

    fn waiting_sessions(&self) -> BoxFuture<'_, Result<usize>> {
        Box::pin(self.call(sessions::waiting))
    }

    /// `pg_cancel_backend`: the session's own statements, or any with
    /// `pg_signal_backend` (superusers: any but a superuser's).
    fn cancel_statement(&self, id: crate::sessions::SessionId) -> BoxFuture<'_, Result<()>> {
        Box::pin(self.call(move |c| sessions::signal(c, id, false)))
    }

    /// `pg_terminate_backend`: its open transaction rolls back.
    fn end_session(&self, id: crate::sessions::SessionId) -> BoxFuture<'_, Result<()>> {
        if u64::try_from(self.pid) == Ok(id) {
            return Box::pin(async {
                Err(DriverError::Invalid(
                    "not ended: this is the session the screen itself uses".into(),
                ))
            });
        }
        Box::pin(self.call(move |c| sessions::signal(c, id, true)))
    }

    fn last_deadlock(&self) -> BoxFuture<'_, Result<Option<String>>> {
        Box::pin(async { Err(DriverError::Unsupported(sessions::NO_DEADLOCK_REPORT)) })
    }

    fn config(&self) -> BoxFuture<'_, Result<crate::config::ServerConfig>> {
        Box::pin(self.call(config::read))
    }

    fn apply_config<'a>(
        &'a self,
        cfg: &'a crate::config::ServerConfig,
        changes: &'a [crate::config::ConfigChange],
    ) -> BoxFuture<'a, Result<crate::config::Applied>> {
        if self.read_only {
            return Box::pin(async {
                Err(DriverError::Invalid(
                    "not applied: the connection is read-only".into(),
                ))
            });
        }
        Box::pin(async move {
            let r = self.call(move |c| config::apply(c, cfg, changes)).await;
            self.take_notices();
            r
        })
    }

    fn diagram<'a>(&'a self, schema: &'a str) -> BoxFuture<'a, Result<crate::diagram::Diagram>> {
        Box::pin(self.call(move |c| schema::diagram(c, schema)))
    }

    fn search_everywhere<'a>(
        &'a self,
        text: &'a str,
        hidden: &'a [String],
        stop: &'a AtomicBool,
    ) -> BoxFuture<'a, Result<Vec<crate::search::Hit>>> {
        Box::pin(async move {
            let mut out = Vec::new();
            for step in search::STEPS {
                if stop.load(Ordering::Relaxed) {
                    break;
                }
                out.extend(self.call(move |c| step(c, text, hidden)).await?);
            }
            Ok(out)
        })
    }

    fn definition<'a>(
        &'a self,
        schema: &'a str,
        name: &'a str,
        kind: &'a str,
    ) -> BoxFuture<'a, Result<String>> {
        Box::pin(self.call(move |c| search::definition(c, schema, name, kind)))
    }

    fn object_flavor(&self) -> Option<crate::objects::Flavor> {
        Some(crate::objects::Flavor::Postgres)
    }

    fn object<'a>(
        &'a self,
        o: &'a crate::objects::ObjectRef,
    ) -> BoxFuture<'a, Result<crate::objects::ObjectDefinition>> {
        let read_only = self.read_only;
        Box::pin(self.call(move |c| objects::load(c, read_only, o)))
    }

    /// Runs the plan in one transaction block: PostgreSQL's DDL is transactional, so
    /// a failed step leaves everything as it was. Refused inside an open transaction,
    /// whose own changes the plan's rollback would take with it.
    fn apply_object<'a>(
        &'a self,
        plan: &'a crate::objects::ChangePlan,
        backup: Option<&'a crate::objects::Backup>,
    ) -> BoxFuture<'a, Result<crate::objects::ApplyOutcome>> {
        if self.read_only {
            let verb = plan.verb().to_owned();
            return Box::pin(async move { Err(DriverError::ReadOnly(verb)) });
        }
        Box::pin(async move {
            if self.transaction_open().await? {
                return Err(DriverError::Invalid(
                    "not applied: the session has an open transaction, which this change \
                     would end. Commit or roll back first."
                        .into(),
                ));
            }
            let r = self.call(move |c| objects::apply(c, plan, backup)).await;
            self.take_notices();
            r
        })
    }

    fn children<'a>(&'a self, node: &'a ObjectPath) -> BoxFuture<'a, Result<Vec<ObjectNode>>> {
        Box::pin(self.call(move |c| schema::children(c, &node.0)))
    }

    fn current_schema(&self) -> BoxFuture<'_, Result<Option<String>>> {
        Box::pin(self.call(|c| async move {
            Ok(c.query_one("SELECT current_schema()::text", &[])
                .await?
                .get::<_, Option<String>>(0))
        }))
    }
}

/// The sender of a result set's pages.
type Pages = tokio::sync::mpsc::Sender<Result<Vec<crate::driver::Row>>>;

/// A result set whose rows are arriving.
struct Open {
    /// `None` once the stream was dropped: the rest of its rows are skipped.
    pages: Option<Pages>,
    types: Vec<Type>,
    /// What was printed while the rows streamed.
    trailing: oneshot::Sender<Vec<String>>,
}

impl Open {
    /// Sends the set's head (with what was printed before it) on `next`, which then
    /// holds the sender for the set after it.
    fn start(
        columns: Vec<(String, Type)>,
        output: Vec<String>,
        next: &mut Option<oneshot::Sender<Result<ResultStream>>>,
    ) -> Self {
        let (tx, mut s) = ResultStream::channel(
            columns
                .iter()
                .map(|(name, ty)| Column {
                    name: name.clone(),
                    type_name: type_name(ty),
                })
                .collect(),
        );
        s.output = output;
        let (trailing, s) = s.with_trailing();
        let (after, s) = s.followed();
        let sent = next.take().is_some_and(|h| h.send(Ok(s)).is_ok());
        *next = Some(after);
        Self {
            pages: sent.then_some(tx),
            types: columns.into_iter().map(|c| c.1).collect(),
            trailing,
        }
    }

    /// The last page, then what was printed meanwhile.
    async fn end(self, page: &mut Vec<crate::driver::Row>, printed: Vec<String>) {
        if let Some(sender) = self.pages
            && !page.is_empty()
        {
            let _ = sender.send(Ok(std::mem::take(page))).await;
        }
        page.clear();
        let _ = self.trailing.send(printed);
    }
}

/// Runs `text` and streams its result sets one after another: each stream carries
/// the sender for the next. `begin`: open a transaction block first (Manual mode).
async fn run(
    client: &Client,
    text: &str,
    begin: bool,
    notices: &Mutex<Vec<String>>,
    head: oneshot::Sender<Result<ResultStream>>,
) {
    if begin {
        // Inside a failed block BEGIN fails too; the statement then says why.
        let _ = client.batch_execute("BEGIN").await;
    }
    lock(notices).clear();
    // The columns' types; a statement that cannot be prepared (several statements,
    // a server error) runs anyway, typed as text, and fails there if it fails.
    let types: Option<Vec<(String, Type)>> = match client.prepare(text).await {
        Ok(s) => Some(
            s.columns()
                .iter()
                .map(|c| (c.name().to_owned(), c.type_().clone()))
                .collect(),
        ),
        Err(e) if is_lost(&e) => {
            let _ = head.send(Err(e.into()));
            return;
        }
        Err(_) => None,
    };
    let mut stream = match client.simple_query_raw(text).await {
        Ok(s) => std::pin::pin!(s),
        Err(e) => {
            let _ = head.send(Err(e.into()));
            return;
        }
    };
    // Notices go out with a result set's head, and those raised while its rows
    // stream (a function called per row) when they end. Where one raised by an early
    // row lands depends on how far the connection read ahead: shown together, they
    // read in order.
    let take = || std::mem::take(&mut *lock(notices));
    let size = page_size();
    let mut next = Some(head);
    // The open set, while its rows arrive.
    let mut rows: Option<Open> = None;
    let mut page = Vec::with_capacity(size);
    // Which result set this is, to match it with the prepared statement's columns.
    let mut set = 0usize;
    while let Some(message) = stream.next().await {
        match message {
            Ok(SimpleQueryMessage::RowDescription(cols)) => {
                let typed = types.as_ref().filter(|t| set == 0 && t.len() == cols.len());
                let columns: Vec<(String, Type)> = cols
                    .iter()
                    .enumerate()
                    .map(|(i, c)| match typed {
                        Some(t) => t[i].clone(),
                        None => (c.name().to_owned(), Type::TEXT),
                    })
                    .collect();
                rows = Some(Open::start(columns, take(), &mut next));
            }
            Ok(SimpleQueryMessage::Row(row)) => {
                let Some(open) = &mut rows else {
                    continue;
                };
                let Some(sender) = &open.pages else {
                    continue;
                };
                page.push(
                    open.types
                        .iter()
                        .enumerate()
                        .map(|(i, ty)| row.get(i).map_or(Value::Null, |t| cell(ty, t)))
                        .collect(),
                );
                if page.len() == size && sender.send(Ok(std::mem::take(&mut page))).await.is_err() {
                    open.pages = None;
                }
            }
            Ok(SimpleQueryMessage::CommandComplete(n)) => {
                set += 1;
                if let Some(open) = rows.take() {
                    open.end(&mut page, take()).await;
                    continue;
                }
                let mut s = ResultStream::affected(n);
                s.output = take();
                let (after, s) = s.followed();
                if let Some(h) = next.take() {
                    let _ = h.send(Ok(s));
                }
                next = Some(after);
            }
            Ok(_) => {}
            Err(e) => {
                let e: DriverError = e.into();
                match rows.take() {
                    Some(Open {
                        pages: Some(sender),
                        ..
                    }) => {
                        let _ = sender.send(Err(e)).await;
                    }
                    _ => {
                        if let Some(h) = next.take() {
                            let _ = h.send(Err(e));
                        }
                    }
                }
                return;
            }
        }
    }
    // An empty statement (only comments) completes nothing.
    if set == 0
        && let Some(h) = next.take()
    {
        let mut s = ResultStream::affected(0);
        s.output = take();
        let _ = h.send(Ok(s));
    }
}

/// A bind value sent in text format, which the server parses as the parameter's
/// type, whatever it is; `None` is NULL.
#[derive(Debug)]
struct TextParam<'a>(Option<&'a str>);

impl ToSql for TextParam<'_> {
    fn to_sql(
        &self,
        _: &Type,
        out: &mut bytes::BytesMut,
    ) -> std::result::Result<tokio_postgres::types::IsNull, Box<dyn std::error::Error + Sync + Send>>
    {
        Ok(match self.0 {
            Some(v) => {
                out.extend_from_slice(v.as_bytes());
                tokio_postgres::types::IsNull::No
            }
            None => tokio_postgres::types::IsNull::Yes,
        })
    }

    fn accepts(_: &Type) -> bool {
        true
    }

    fn encode_format(&self, _: &Type) -> tokio_postgres::types::Format {
        tokio_postgres::types::Format::Text
    }

    tokio_postgres::types::to_sql_checked!();
}

/// Types whose binary form [`AnyText`] reads as the server's text would show them.
fn reads_binary(ty: &Type) -> bool {
    matches!(
        *ty,
        Type::BOOL
            | Type::INT2
            | Type::INT4
            | Type::INT8
            | Type::OID
            | Type::FLOAT4
            | Type::FLOAT8
            | Type::CHAR
            | Type::TEXT
            | Type::VARCHAR
            | Type::BPCHAR
            | Type::NAME
            | Type::UNKNOWN
            | Type::JSON
            | Type::JSONB
            | Type::XML
    )
}

/// `WITH q(c1, c2) AS (<text>) SELECT c1::text, c2::text FROM q`: the statement's rows
/// with every value as the server's text, as the simple protocol sends them, since the
/// extended one is read in binary. DML with `RETURNING` fits too.
fn as_text(text: &str, columns: usize) -> String {
    let names: Vec<String> = (1..=columns).map(|i| format!("c{i}")).collect();
    let casts: Vec<String> = names.iter().map(|n| format!("{n}::text")).collect();
    // The newline ends a `--` comment the statement may end with.
    format!(
        "WITH q({}) AS ({text}\n) SELECT {} FROM q",
        names.join(", "),
        casts.join(", ")
    )
}

/// Runs one statement with `binds` (`$1` … by name) as parameters, as [`run`] runs
/// one without: its rows stream in pages, its notices go to Messages.
async fn run_bound(
    client: &Client,
    text: &str,
    binds: &[(String, Option<String>)],
    begin: bool,
    notices: &Mutex<Vec<String>>,
    head: oneshot::Sender<Result<ResultStream>>,
) {
    if begin {
        let _ = client.batch_execute("BEGIN").await;
    }
    lock(notices).clear();
    let take = || std::mem::take(&mut *lock(notices));
    // `$2` without a `$1` cannot be prepared: the server gets them numbered from 1.
    let (text, names) = crate::split::pg_dense(text);
    let text = text.as_str();
    let statement = match client.prepare(text).await {
        Ok(s) => s,
        Err(e) => {
            let _ = head.send(Err(e.into()));
            return;
        }
    };
    // By position: each takes the value given under the name it was typed with; one
    // not given is NULL.
    let values: Vec<TextParam<'_>> = (0..statement.params().len())
        .map(|i| {
            TextParam(
                names
                    .get(i)
                    .and_then(|name| binds.iter().find(|(k, _)| k == name))
                    .and_then(|(_, v)| v.as_deref()),
            )
        })
        .collect();
    let columns: Vec<(String, Type)> = statement
        .columns()
        .iter()
        .map(|c| (c.name().to_owned(), c.type_().clone()))
        .collect();
    if columns.is_empty() {
        let r = client
            .execute_raw(&statement, values.iter())
            .await
            .map(|n| {
                let mut s = ResultStream::affected(n);
                s.output = take();
                s
            });
        let _ = head.send(r.map_err(DriverError::from));
        return;
    }
    // Wrapped, every value is text. A statement that cannot be wrapped (a WITH that
    // writes, CALL, EXPLAIN) runs as it is, when its columns read right in binary.
    let wrapped = match client.prepare(&as_text(text, columns.len())).await {
        Ok(w) => Some(w),
        Err(e) if is_lost(&e) => {
            let _ = head.send(Err(e.into()));
            return;
        }
        Err(_) => None,
    };
    if wrapped.is_none()
        && let Some((name, ty)) = columns.iter().find(|(_, ty)| !reads_binary(ty))
    {
        let _ = head.send(Err(DriverError::Invalid(format!(
            "not run: with bind values this statement's column {name} ({}) cannot be \
             read; cast it to text",
            type_name(ty)
        ))));
        return;
    }
    let rows = match &wrapped {
        Some(w) => client.query_raw(w, values.iter()).await,
        None => client.query_raw(&statement, values.iter()).await,
    };
    let rows = match rows {
        Ok(r) => r,
        Err(e) => {
            let _ = head.send(Err(e.into()));
            return;
        }
    };
    let mut next = Some(head);
    let mut open = Open::start(columns, take(), &mut next);
    let size = page_size();
    let mut page = Vec::with_capacity(size);
    let mut rows = std::pin::pin!(rows);
    while let Some(row) = rows.next().await {
        let Some(sender) = &open.pages else {
            // Dropped: the rest is not read, and the portal closes with the stream.
            return;
        };
        let read = row.map_err(DriverError::from).and_then(|row| {
            open.types
                .iter()
                .enumerate()
                .map(|(i, ty)| {
                    let t = row.try_get::<_, AnyText>(i).map_err(DriverError::from)?;
                    Ok(t.0.map_or(Value::Null, |t| cell(ty, &t)))
                })
                .collect::<Result<Vec<Value>>>()
        });
        match read {
            Ok(r) => page.push(r),
            Err(e) => {
                let _ = sender.send(Err(e)).await;
                return;
            }
        }
        if page.len() == size && sender.send(Ok(std::mem::take(&mut page))).await.is_err() {
            open.pages = None;
        }
    }
    // The extended protocol keeps no result set after this one.
    drop(next);
    open.end(&mut page, take()).await;
}

/// `int4`, `varchar`, `int4[]` for `_int4`.
pub(crate) fn type_name(ty: &Type) -> String {
    match ty.kind() {
        tokio_postgres::types::Kind::Array(inner) => format!("{}[]", inner.name()),
        _ => ty.name().to_owned(),
    }
}

/// Maps the server's text for a value onto [`Value`] by the column's type. Values
/// outside what [`Value`] holds (infinity, BC dates, time zones) stay as text.
pub(crate) fn cell(ty: &Type, text: &str) -> Value {
    let parsed = match *ty {
        // `t` as the server sends it, `true` as `::text` spells it (bound runs).
        Type::BOOL => match text {
            "t" | "true" => Some(Value::Bool(true)),
            "f" | "false" => Some(Value::Bool(false)),
            _ => None,
        },
        Type::INT2 | Type::INT4 | Type::INT8 => text.parse().ok().map(Value::Int),
        Type::OID => text.parse().ok().map(Value::UInt),
        Type::FLOAT4 | Type::FLOAT8 => text
            .parse::<f64>()
            .ok()
            .filter(|f| f.is_finite())
            .map(Value::Float),
        Type::NUMERIC if text.bytes().any(|b| b.is_ascii_digit()) => {
            return Value::Decimal(text.to_owned());
        }
        Type::BYTEA => text.strip_prefix("\\x").and_then(hex).map(Value::Bytes),
        Type::DATE => NaiveDate::parse_from_str(text, "%Y-%m-%d")
            .ok()
            .map(Value::Date),
        Type::TIMESTAMP => NaiveDateTime::parse_from_str(text, "%Y-%m-%d %H:%M:%S%.f")
            .ok()
            .map(Value::DateTime),
        Type::TIME => parse_time(text).map(Value::Time),
        _ => None,
    };
    parsed.unwrap_or_else(|| Value::Text(text.to_owned()))
}

fn hex(h: &str) -> Option<Vec<u8>> {
    if !h.len().is_multiple_of(2) {
        return None;
    }
    (0..h.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(h.get(i..i + 2)?, 16).ok())
        .collect()
}

/// `16:05:00.25` → a duration since midnight.
fn parse_time(text: &str) -> Option<TimeDelta> {
    let t = chrono::NaiveTime::parse_from_str(text, "%H:%M:%S%.f").ok()?;
    Some(t.signed_duration_since(chrono::NaiveTime::MIN))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn values_map_by_type() {
        assert_eq!(cell(&Type::BOOL, "t"), Value::Bool(true));
        assert_eq!(cell(&Type::INT8, "-42"), Value::Int(-42));
        assert_eq!(cell(&Type::FLOAT8, "1.5"), Value::Float(1.5));
        assert_eq!(
            cell(&Type::FLOAT8, "Infinity"),
            Value::Text("Infinity".into())
        );
        assert_eq!(
            cell(&Type::NUMERIC, "12.50"),
            Value::Decimal("12.50".into())
        );
        assert_eq!(cell(&Type::NUMERIC, "NaN"), Value::Text("NaN".into()));
        assert_eq!(
            cell(&Type::BYTEA, "\\xdead01"),
            Value::Bytes(vec![0xDE, 0xAD, 0x01])
        );
        assert_eq!(
            cell(&Type::DATE, "2026-12-09"),
            Value::Date(NaiveDate::from_ymd_opt(2026, 12, 9).unwrap())
        );
        assert_eq!(
            cell(&Type::DATE, "infinity"),
            Value::Text("infinity".into())
        );
        assert!(matches!(
            cell(&Type::TIMESTAMP, "2026-12-09 10:11:12.5"),
            Value::DateTime(_)
        ));
        assert_eq!(
            cell(&Type::TIMESTAMPTZ, "2026-12-09 10:11:12+01"),
            Value::Text("2026-12-09 10:11:12+01".into())
        );
        assert_eq!(
            cell(&Type::TIME, "16:05:00.25"),
            Value::Time(TimeDelta::seconds(57_900) + TimeDelta::milliseconds(250))
        );
        assert_eq!(
            cell(&Type::INT4_ARRAY, "{1,2}"),
            Value::Text("{1,2}".into())
        );
        assert_eq!(type_name(&Type::INT4_ARRAY), "int4[]");
        assert_eq!(type_name(&Type::VARCHAR), "varchar");
    }

    #[test]
    fn bound_rows_are_read_as_text() {
        assert_eq!(
            as_text("SELECT a, b FROM t -- last", 2),
            "WITH q(c1, c2) AS (SELECT a, b FROM t -- last\n) SELECT c1::text, c2::text FROM q"
        );
    }

    #[test]
    fn versions_read_short() {
        assert_eq!(
            version_label("16.4 (Debian 16.4-1.pgdg120+1)"),
            "PostgreSQL 16.4"
        );
        assert_eq!(version_label("18.1"), "PostgreSQL 18.1");
    }

    #[test]
    fn manual_mode_opens_no_block_for_these() {
        let no = |t: &str| opens_no_block(&classify(t, Engine::Postgres), t);
        assert!(no("VACUUM t"));
        assert!(no("create database x"));
        assert!(no("CREATE INDEX CONCURRENTLY i ON t (a)"));
        assert!(no("ALTER SYSTEM SET work_mem = '8MB'"));
        assert!(no("COMMIT"));
        assert!(no("begin"));
        assert!(!no("SAVEPOINT s"));
        assert!(!no("LOCK TABLE t"));
        assert!(!no("CREATE INDEX i ON t (a)"));
        assert!(!no("SELECT 1"));
        assert!(!no("UPDATE t SET a = 1 WHERE b = 2"));
    }

    /// Verify certificate with the test CA trusted, which users cannot do: the name
    /// check is what is left to fail. Needs `docker compose up -d --wait postgres-tls`.
    #[tokio::test]
    #[ignore = "needs docker compose"]
    async fn verify_certificate_checks_the_host_name() {
        use rustls::pki_types::CertificateDer;
        use rustls::pki_types::pem::PemObject as _;
        let ca = include_bytes!("../tests/fixtures/tls/ca.crt");
        let mut roots = rustls::RootCertStore::empty();
        for cert in CertificateDer::pem_slice_iter(ca) {
            roots.add(cert.unwrap()).unwrap();
        }
        let cfg = |host: &str| ConnectionConfig {
            host: host.into(),
            port: 5433,
            database: "deadlock".into(),
            user: "deadlock".into(),
            encryption: Encryption::VerifyCertificate,
            ..ConnectionConfig::new(Engine::Postgres)
        };
        let tls = || tls::verifying(roots.clone()).unwrap();
        let d = connect_with(&cfg("localhost"), "deadlock", None, tls())
            .await
            .unwrap();
        assert!(d.server_version().starts_with("PostgreSQL"));
        // The certificate names `localhost`, not its address.
        let e = connect_with(&cfg("127.0.0.1"), "deadlock", None, tls())
            .await
            .err()
            .unwrap()
            .to_string();
        assert!(e.contains("not valid for the host name 127.0.0.1"), "{e}");
        // Dialling the address while naming the host (as through a tunnel) passes.
        let local = Some(std::net::IpAddr::from([127, 0, 0, 1]));
        connect_with(&cfg("localhost"), "deadlock", local, tls())
            .await
            .unwrap();
    }
}
