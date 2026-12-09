//! Sessions and locks on PostgreSQL: `pg_stat_activity`, who blocks whom from
//! `pg_blocking_pids`, held and awaited locks from `pg_locks`. Every user sees every
//! session; their statements and states need `pg_read_all_stats` (or the same user).

use tokio_postgres::Client;

use super::{col, num, texts};
use crate::driver::{DriverError, Result};
use crate::sessions::{Lock, LockKind, LockWait, Session, SessionId, Snapshot, State, Transaction};

/// PostgreSQL writes deadlocks to the server log only.
pub(super) const NO_DEADLOCK_REPORT: &str = "PostgreSQL does not keep its last deadlock \
    where SQL can read it: when it detects one it cancels one of the statements (deadlock \
    detected, 40P01) and writes the details to the server log. Ask the DBA for the log, or \
    turn on log_lock_waits to see long lock waits there too.";

/// `RowExclusiveLock` → `row exclusive`.
fn mode_words(mode: &str) -> String {
    let m = mode.strip_suffix("Lock").unwrap_or(mode);
    let mut out = String::new();
    for c in m.chars() {
        if c.is_ascii_uppercase() && !out.is_empty() {
            out.push(' ');
        }
        out.push(c.to_ascii_lowercase());
    }
    out
}

/// `{12,34}` → 12, 34.
fn pids(list: &str) -> Vec<SessionId> {
    list.trim_matches(['{', '}'])
        .split(',')
        .filter_map(|p| p.trim().parse().ok())
        .collect()
}

pub(super) async fn snapshot(c: &Client, own: i32) -> Result<Snapshot> {
    let rows = texts(
        c,
        "SELECT a.pid::text, a.usename::text, \
           COALESCE(host(a.client_addr), CASE WHEN a.client_port = -1 THEN 'local socket' END, ''), \
           a.application_name, a.datname::text, a.state, \
           COALESCE(a.wait_event_type || ': ' || a.wait_event, ''), \
           EXTRACT(EPOCH FROM now() - a.state_change)::bigint::text, a.query, \
           to_char(a.xact_start, 'YYYY-MM-DD HH24:MI:SS'), \
           EXTRACT(EPOCH FROM now() - a.xact_start)::bigint::text, \
           pg_blocking_pids(a.pid)::text, \
           EXTRACT(EPOCH FROM now() - a.backend_start)::bigint::text \
         FROM pg_stat_activity a WHERE a.backend_type = 'client backend' ORDER BY a.pid",
        &[],
    )
    .await?;
    let mut snap = Snapshot::default();
    let mut hidden = false;
    for r in &rows {
        let id: SessionId = num(r, 0).unwrap_or(0);
        let state = col(r, 5);
        let blockers = pids(&col(r, 11));
        hidden |= state.is_empty() && r.get(1).is_some();
        let transaction = r.get(9).cloned().flatten().map(|started| Transaction {
            started,
            seconds: num(r, 10),
        });
        let active = matches!(state.as_str(), "active" | "fastpath function call");
        let state_kind = match state.as_str() {
            _ if active && !blockers.is_empty() => State::Waiting,
            _ if active => State::Active,
            s if s.starts_with("idle in transaction") => State::IdleInTransaction,
            _ => State::Idle,
        };
        for b in &blockers {
            snap.waits.push(LockWait {
                waiter: id,
                blocker: Some(*b),
                wants: Lock {
                    kind: LockKind::Row,
                    mode: "exclusive".into(),
                    schema: String::new(),
                    table: String::new(),
                    index: None,
                    row: None,
                    rows: 1,
                },
                seconds: num(r, 7),
            });
        }
        let wait = col(r, 6);
        snap.sessions.push(Session {
            id,
            user: col(r, 1),
            host: col(r, 2),
            application: r.get(3).cloned().flatten().filter(|a| !a.is_empty()),
            database: r.get(4).cloned().flatten(),
            state: state_kind,
            detail: match (state.as_str(), wait.is_empty()) {
                ("", _) => "hidden".into(),
                (s, true) => s.to_owned(),
                (s, false) => format!("{s} ({wait})"),
            },
            seconds: num(r, 7),
            statement: r
                .get(8)
                .cloned()
                .flatten()
                .filter(|q| !q.is_empty() && !q.starts_with("<insufficient")),
            running: active,
            transaction,
            holds: Vec::new(),
            own: num::<i32>(r, 0) == Some(own),
            deadlock: col(r, 3) == super::APPLICATION,
            this_app: false,
            age: num(r, 12),
        });
    }
    match locks(c, own).await {
        Ok(rows) => {
            for l in &rows {
                let pid: SessionId = num(l, 0).unwrap_or(0);
                let granted = col(l, 1) == "true";
                let locktype = col(l, 2);
                let tuple = locktype == "tuple";
                let lock = Lock {
                    kind: if tuple {
                        LockKind::Row
                    } else {
                        LockKind::Table
                    },
                    mode: mode_words(&col(l, 3)),
                    schema: col(l, 4),
                    table: col(l, 5),
                    index: tuple.then(|| "ctid".to_owned()),
                    row: tuple.then(|| format!("({},{})", col(l, 6), col(l, 7))),
                    rows: 1,
                };
                // What a waiter asks for: the relation or row lock it is queued on;
                // a wait on a transaction id is a row lock, named by its tuple lock.
                if let Some(w) = snap.waits.iter_mut().find(|w| w.waiter == pid)
                    && (!granted && locktype == "relation" || tuple)
                    && (w.wants.table.is_empty() || tuple)
                {
                    for w in snap.waits.iter_mut().filter(|w| w.waiter == pid) {
                        w.wants = lock.clone();
                    }
                    continue;
                }
                if granted
                    && locktype == "relation"
                    && let Some(s) = snap.sessions.iter_mut().find(|s| s.id == pid)
                {
                    s.holds.push(lock);
                }
            }
        }
        Err(e) => snap.notes.push(format!("Locks are not shown: {e}")),
    }
    snap.mark_waiting();
    if hidden {
        snap.notes.push(
            "The statements and states of other users' sessions are hidden: they need \
             pg_read_all_stats (or a superuser)."
                .into(),
        );
    }
    if !may_signal(c).await? {
        snap.notes.push(
            "Cancel statement and End session work on your own sessions only: other users' \
             need pg_signal_backend (or a superuser)."
                .into(),
        );
    }
    Ok(snap)
}

/// `(pid, granted, locktype, mode, schema, table, page, tuple)` of the locks on
/// tables, views and their rows, without this screen's own.
async fn locks(c: &Client, own: i32) -> Result<Vec<Vec<Option<String>>>> {
    texts(
        c,
        "SELECT l.pid::text, l.granted, l.locktype, l.mode, n.nspname::text, r.relname::text, \
           l.page::text, l.tuple::text \
         FROM pg_locks l JOIN pg_class r ON r.oid = l.relation \
         JOIN pg_namespace n ON n.oid = r.relnamespace \
         WHERE l.locktype IN ('relation', 'tuple') AND r.relkind IN ('r', 'p', 'm', 'f', 'v') \
           AND l.pid <> $1 AND n.nspname NOT IN ('pg_catalog', 'information_schema') \
         ORDER BY l.pid, l.granted, r.relname",
        &[&own],
    )
    .await
}

async fn may_signal(c: &Client) -> Result<bool> {
    let r = texts(
        c,
        "SELECT rolsuper OR pg_has_role(current_user, 'pg_signal_backend', 'MEMBER') \
         FROM pg_roles WHERE rolname = current_user",
        &[],
    )
    .await?;
    Ok(r.first().is_some_and(|r| col(r, 0) == "true"))
}

/// How many sessions wait on another now.
pub(super) async fn waiting(c: &Client) -> Result<usize> {
    let r = texts(
        c,
        "SELECT count(*) FROM pg_stat_activity \
         WHERE backend_type = 'client backend' AND cardinality(pg_blocking_pids(pid)) > 0",
        &[],
    )
    .await?;
    Ok(r.first().and_then(|r| num(r, 0)).unwrap_or(0))
}

/// `pg_cancel_backend` (`end`: `pg_terminate_backend`) of session `id`.
pub(super) async fn signal(c: &Client, id: SessionId, end: bool) -> Result<()> {
    let pid = i32::try_from(id).map_err(|_| DriverError::Invalid(format!("no session {id}")))?;
    let f = if end {
        "pg_terminate_backend"
    } else {
        "pg_cancel_backend"
    };
    let done: bool = c
        .query_one(&format!("SELECT {f}($1)"), &[&pid])
        .await
        .map_err(|e| match e.code().map(|c| c.code()) {
            Some("42501") => DriverError::Invalid(format!(
                "PostgreSQL refused: {} needs pg_signal_backend for another user's session, \
                 and only a superuser may signal a superuser's",
                if end {
                    "End session"
                } else {
                    "Cancel statement"
                }
            )),
            _ => e.into(),
        })?
        .get(0);
    if done {
        Ok(())
    } else {
        Err(DriverError::Invalid(format!("session {id} has ended")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lock_modes_and_pid_lists_read_as_words() {
        assert_eq!(mode_words("RowExclusiveLock"), "row exclusive");
        assert_eq!(mode_words("AccessExclusiveLock"), "access exclusive");
        assert_eq!(mode_words("ShareLock"), "share");
        assert_eq!(pids("{12,345}"), [12, 345]);
        assert!(pids("{}").is_empty());
    }
}
