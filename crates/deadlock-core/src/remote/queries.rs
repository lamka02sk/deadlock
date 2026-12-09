//! Statements run from the phone's console and query files, as the desktop's query tabs
//! run them: classified, confirmed when they must be, executed one after another until
//! the first error. Result rows stay on the desktop and are read as the phone pages.

use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant, SystemTime};

use serde_json::Value as Json;
use tokio::sync::Mutex;

use super::protocol::{
    Empty, RemoteError, ResultCellParams, ResultParams, ResultRowsParams, ResultSet, Rows, Run,
    RunParams, Session, SessionParams, SplitParams, SplitResult, Statement, Tx,
};
use super::rows::{self, FIRST, MAX_COUNT, bad_params};
use super::server::{Shared, driver_error, lock, to_value};
use crate::classify::Kind;
use crate::confirm::{concerns, excerpt};
use crate::connection::Environment;
use crate::driver::{ResultStream, Row, page_size};
use crate::history::{self, Entry, History, Outcome};
use crate::session_schema::switched_to;
use crate::split;

/// Results a session keeps; one more drops the oldest.
const MAX_RESULTS: usize = 32;

/// A result set's rows, kept for the phone.
#[derive(Debug)]
pub(super) struct QueryResult {
    rows: Vec<Row>,
    /// The cell data in `rows`, for [`rows::keep`].
    bytes: usize,
    /// Open while more rows can be read. It holds the server connection.
    stream: Option<ResultStream>,
    capped: bool,
}

impl QueryResult {
    /// A result holding its first `page`, as much of it as [`rows::keep`] takes;
    /// `stream` reads the rest.
    fn new(page: Vec<Row>, stream: Option<ResultStream>, capped: bool) -> Self {
        let mut result = Self {
            rows: Vec::new(),
            bytes: 0,
            stream,
            capped,
        };
        if rows::keep(&mut result.rows, &mut result.bytes, page) {
            result.stream = None;
            result.capped = true;
        }
        result
    }

    /// Reads pages until the result holds `want` rows or the stream ends.
    ///
    /// # Errors
    /// `bad_sql` with the database's text; the rows read before stay.
    async fn fill(&mut self, want: usize) -> Result<(), RemoteError> {
        // A full result reads one more page: whether rows are left tells if it is capped.
        while (self.rows.len() < want || rows::full(&self.rows, self.bytes))
            && let Some(stream) = &mut self.stream
        {
            match stream.next_page().await {
                Some(Ok(page)) => {
                    if rows::keep(&mut self.rows, &mut self.bytes, page) {
                        self.stop();
                    }
                }
                Some(Err(e)) => {
                    self.stream = None;
                    return Err(driver_error(e));
                }
                None => self.stream = None,
            }
        }
        Ok(())
    }

    fn slice(&self, from: usize, count: usize) -> Rows {
        rows::slice(&self.rows, self.stream.is_none(), self.capped, from, count)
    }

    /// Stops reading: the server connection is needed for something else.
    pub(super) fn stop(&mut self) {
        if self.stream.take().is_some() {
            self.capped = true;
        }
    }
}

/// Clears the session's run however the call ends, aborted included.
pub(super) struct Running<'a> {
    pub(super) shared: &'a Shared,
    pub(super) session: u64,
}

impl Drop for Running<'_> {
    fn drop(&mut self) {
        lock(&self.shared.sessions).ran(self.session);
    }
}

/// `query.run`.
pub(super) async fn run(
    params: RunParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let stop = Arc::new(AtomicBool::new(false));
    let (driver, info, root) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        open.idle()?;
        open.run = Some(Arc::clone(&stop));
        (open.free_driver(), open.info.clone(), open.root.clone())
    };
    let _running = Running {
        shared,
        session: params.session,
    };
    let settings = shared.settings();
    let engine = info.engine;
    let all = split::split_in_mode(&params.text, engine, driver.lexing());
    let ranges = match params.at {
        Some(at) => split::at(&all, at).map(|i| vec![all[i].clone()]),
        None => Some(all),
    };
    let texts: Vec<String> = ranges
        .unwrap_or_default()
        .into_iter()
        .map(|r| params.text[r].to_owned())
        .collect();
    let mut classified = Vec::with_capacity(texts.len());
    for t in &texts {
        classified.push(driver.classify(t).await.map_err(driver_error)?);
    }

    let manual = info.manual;
    let mut open = driver.transaction_open().await.unwrap_or(false);
    let production = info.environment == Environment::Production;
    let found = concerns(
        &texts,
        &classified,
        production,
        info.read_only,
        manual && open,
        manual,
        // Production always asks before dangerous statements.
        production || settings.ask_dangerous,
    );
    if let Some(confirm) = found.filter(|_| !params.confirmed) {
        return to_value(Run {
            confirm: Some(confirm),
            binds: None,
            statements: Vec::new(),
            tx: Tx { manual, open },
            stopped: false,
        });
    }

    // After the confirmation, as the desktop asks: the values are for a run that will go.
    let names = bind_names(&texts, engine);
    if let Some(given) = &params.binds
        && names.iter().any(|n| !given.contains_key(n))
    {
        return to_value(Run {
            confirm: None,
            binds: Some(names),
            statements: Vec::new(),
            tx: Tx { manual, open },
            stopped: false,
        });
    }

    let mut statements = Vec::new();
    let mut paging = None;
    for (i, text) in texts.iter().enumerate() {
        let last = i + 1 == texts.len();
        if last && i > 0 {
            // For the answer, in case the last statement's rows keep the session busy.
            open = driver.transaction_open().await.unwrap_or(open);
        }
        let mut ran = Statement {
            text: excerpt(text),
            elapsed_ms: 0,
            error: None,
            results: Vec::new(),
            messages: Vec::new(),
        };
        let started = Instant::now();
        // Without `binds` the text runs plain, as before the phone could ask for values.
        let binds: Vec<(String, Option<String>)> = match &params.binds {
            Some(given) => split::bind_names(text, engine)
                .into_iter()
                .map(|n| {
                    let v = given.get(&n).cloned().flatten();
                    (n, v)
                })
                .collect(),
            None => Vec::new(),
        };
        let outcome = match driver.execute_bound(text, &binds).await {
            Ok(stream) => {
                let to = Place {
                    shared,
                    session: params.session,
                    device,
                };
                follow(&to, stream, last, &mut ran, &mut paging).await?
            }
            Err(e) => Err(e.to_string()),
        };
        let took = started.elapsed();
        ran.elapsed_ms = u64::try_from(took.as_millis()).unwrap_or(u64::MAX);
        match &outcome {
            Ok(_) => {
                if let Some(schema) = switched_to(engine, text) {
                    lock(&shared.sessions)
                        .owned(params.session, device)?
                        .info
                        .schema = Some(schema);
                }
            }
            Err(e) => ran.error = Some(e.clone()),
        }
        if settings.keep_history {
            record(shared, &root, &info, text, took, outcome).await;
        }
        let failed = ran.error.is_some();
        statements.push(ran);
        if failed || stop.load(Ordering::Relaxed) {
            break;
        }
    }

    let open = match (paging, classified.last()) {
        // The rows still to read keep the server from answering until they are read.
        // The statement is the run's last, and most likely a read.
        (Some(_), Some(s)) => (open && !s.implicit_commit) || (manual && s.kind == Kind::Write),
        _ => driver.transaction_open().await.unwrap_or(false),
    };
    if paging.is_some() {
        lock(&shared.sessions).owned(params.session, device)?.paging = paging;
    }
    to_value(Run {
        confirm: None,
        binds: None,
        statements,
        tx: Tx { manual, open },
        stopped: stop.load(Ordering::Relaxed),
    })
}

/// The bind variables of `texts`, each once, in order of first use.
fn bind_names(texts: &[String], engine: crate::connection::Engine) -> Vec<String> {
    let mut names: Vec<String> = Vec::new();
    for n in texts.iter().flat_map(|t| split::bind_names(t, engine)) {
        if !names.contains(&n) {
            names.push(n);
        }
    }
    names
}

/// Where a run keeps its results.
struct Place<'a> {
    shared: &'a Shared,
    session: u64,
    device: &'a str,
}

impl Place<'_> {
    /// Keeps `result`, dropping the session's oldest past [`MAX_RESULTS`], and lists it
    /// in `ran` with its first rows; its id.
    fn keep(
        &self,
        result: QueryResult,
        columns: Vec<crate::driver::Column>,
        ran: &mut Statement,
    ) -> Result<u64, RemoteError> {
        let rows = result.slice(0, FIRST);
        let mut sessions = lock(&self.shared.sessions);
        let id = sessions.new_result();
        let open = sessions.owned(self.session, self.device)?;
        open.results.insert(id, Arc::new(Mutex::new(result)));
        let oldest = (open.results.len() > MAX_RESULTS)
            .then(|| open.results.pop_first())
            .flatten();
        drop(sessions);
        drop(oldest);
        ran.results.push(ResultSet {
            result: Some(id),
            columns,
            affected_rows: None,
            rows: Some(rows),
        });
        Ok(id)
    }
}

/// Reads a statement's result sets into `ran`, as the desktop's `follow` does: each
/// gets its first page. The last statement's last set stays open for `query.rows`
/// (its id goes to `paging`); any other closes after its first page so the session can
/// go on. Returns what the history records, or the statement's error.
///
/// # Errors
/// `no_session` when the session closed meanwhile.
async fn follow(
    to: &Place<'_>,
    mut stream: ResultStream,
    last: bool,
    ran: &mut Statement,
    paging: &mut Option<u64>,
) -> Result<Result<Outcome, String>, RemoteError> {
    // The first result set is what the history records.
    let mut first = None;
    loop {
        let rows = match stream.next_page().await {
            Some(Ok(rows)) => rows,
            Some(Err(e)) => return Ok(Err(e.to_string())),
            None => Vec::new(),
        };
        let next = stream.next_result();
        ran.messages.append(&mut stream.output);
        if stream.columns.is_empty() {
            let n = stream.affected_rows.unwrap_or(0);
            first.get_or_insert(Outcome::Affected(n));
            ran.results.push(ResultSet {
                result: None,
                columns: Vec::new(),
                affected_rows: Some(n),
                rows: None,
            });
        } else {
            let complete = rows.len() < page_size();
            first.get_or_insert(Outcome::Rows {
                count: rows.len() as u64,
                more: !complete,
            });
            let columns = std::mem::take(&mut stream.columns);
            if !complete && last {
                // shortcut: sets after one left open are dropped (the desktop shows them
                // once it is read to its end), and so are the notices its later rows
                // raise; upgrade if procedures with a long first set need them.
                let result = QueryResult::new(rows, Some(stream), false);
                *paging = Some(to.keep(result, columns, ran)?);
                return Ok(Ok(first.unwrap_or(Outcome::Affected(0))));
            }
            if complete {
                ran.messages.append(&mut stream.trailing_output().await);
            }
            let result = QueryResult::new(rows, None, !complete);
            to.keep(result, columns, ran)?;
        }
        // Dropped before waiting: the server sends the next set once this one is read.
        drop(stream);
        let Some(next) = next else {
            return Ok(Ok(first.unwrap_or(Outcome::Affected(0))));
        };
        stream = match next.await {
            Ok(Ok(next)) => next,
            Ok(Err(e)) => return Ok(Err(e.to_string())),
            Err(_) => return Ok(Ok(first.unwrap_or(Outcome::Affected(0)))),
        };
    }
}

/// Adds a statement that ran to the project's history, as the desktop's `record` does.
pub(super) async fn record(
    shared: &Shared,
    root: &Path,
    info: &Session,
    statement: &str,
    took: Duration,
    outcome: Result<Outcome, String>,
) {
    let outcome = outcome.unwrap_or_else(|message| Outcome::Failed {
        code: history::error_code(&message),
        message,
    });
    let at = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map_or(0, |d| i64::try_from(d.as_secs()).unwrap_or(i64::MAX));
    let entry = Entry {
        id: 0,
        at,
        connection_id: info.connection.clone(),
        connection_name: info.name.clone(),
        statement: statement.to_owned(),
        duration_ms: u64::try_from(took.as_millis()).unwrap_or(u64::MAX),
        outcome,
    };
    let (file, root, engine) = (shared.history.clone(), root.to_owned(), info.engine);
    let saved =
        tokio::task::spawn_blocking(move || History::open(&file)?.record(&root, engine, &entry))
            .await;
    if let Ok(Err(e)) = saved {
        eprintln!("deadlock: remote history: {e}");
    }
}

fn held(shared: &Shared, id: u64, device: &str) -> Result<Arc<Mutex<QueryResult>>, RemoteError> {
    let mut sessions = lock(&shared.sessions);
    Ok(Arc::clone(
        &sessions.holding_result(id, device)?.results[&id],
    ))
}

/// `query.rows`: reads what the slice needs first.
pub(super) async fn rows(
    params: &ResultRowsParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    if params.count > MAX_COUNT {
        return Err(bad_params("count is at most 500"));
    }
    let result = held(shared, params.result, device)?;
    let mut result = result.lock().await;
    result
        .fill(params.from.saturating_add(params.count))
        .await?;
    to_value(result.slice(params.from, params.count))
}

/// `query.cell`: one read cell's whole text, in pieces.
pub(super) async fn cell(
    params: &ResultCellParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let result = held(shared, params.result, device)?;
    let result = result.lock().await;
    let value = result
        .rows
        .get(params.row)
        .and_then(|r| r.get(params.column))
        .ok_or_else(|| bad_params("no such read cell"))?;
    let text = rows::text(value).ok_or_else(|| bad_params("the cell is NULL"))?;
    to_value(rows::piece(&text, params.offset)?)
}

/// `query.close`.
pub(super) fn close(
    params: &ResultParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let closed = lock(&shared.sessions)
        .holding_result(params.result, device)?
        .results
        .remove(&params.result);
    drop(closed);
    to_value(Empty {})
}

/// `query.cancel`: stops the running statement, and the run after it.
pub(super) async fn cancel(
    params: &SessionParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let driver = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        if let Some(stop) = &open.run {
            stop.store(true, Ordering::Relaxed);
        }
        Arc::clone(&open.driver)
    };
    driver.cancel().await.map_err(driver_error)?;
    to_value(Empty {})
}

/// `query.split`: the statements of the text, as `query.run` would split it. Touches
/// no database, so it works while a result is paging or a run is going.
pub(super) fn split(
    params: &SplitParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (engine, lexing) = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        (open.info.engine, open.driver.lexing())
    };
    let statements = split::split_in_mode(&params.text, engine, lexing)
        .into_iter()
        .map(|r| [r.start, r.end])
        .collect();
    to_value(SplitResult { statements })
}
