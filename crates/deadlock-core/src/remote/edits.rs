//! Pending row edits on a table view, and applying them. Parsing, the pending state
//! and the SQL are `edit.rs`'s and the driver's; this checks what the phone names.

use std::sync::Arc;

use serde_json::Value as Json;
use tokio::sync::Mutex;

use super::protocol::{
    ApplyParams, DeleteParams, ErrorCode, PreviewResult, RemoteError, RowParams, Session,
    SetParams, Tx, ViewParams,
};
use super::rows::{FIRST, bad_params};
use super::server::{Shared, driver_error, lock, to_value};
use super::views::View;
use crate::connection::Environment;
use crate::driver::{Driver, Value};
use crate::edit::{self, Edit, Pending, RowId};

type Held = (Arc<dyn Driver>, Arc<Mutex<View>>, Session);

/// The driver and view `id` of `device`, and the view's session.
fn held(shared: &Shared, id: u64, device: &str) -> Result<Held, RemoteError> {
    let mut sessions = lock(&shared.sessions);
    let open = sessions.holding(id, device)?;
    Ok((
        open.free_driver(),
        Arc::clone(&open.views[&id]),
        open.info.clone(),
    ))
}

/// Refused here, before anything is stored; the drivers refuse writes too.
fn writable(view: &View, read_only: bool) -> Result<(), RemoteError> {
    let reason = if read_only {
        Some("Read-only connection: rows cannot be changed.")
    } else {
        view.info.read_only_reason()
    };
    reason.map_or(Ok(()), |r| Err(RemoteError::new(ErrorCode::ReadOnly, r)))
}

/// `row`, when the view has it.
fn known(view: &View, row: RowId) -> Result<RowId, RemoteError> {
    let known = match row {
        RowId::Loaded(r) => r < view.rows.len(),
        RowId::Added(id) => view.pending.added().any(|(a, _)| a == id),
    };
    known
        .then_some(row)
        .ok_or_else(|| bad_params("no such row"))
}

fn bad_value(message: impl Into<String>) -> RemoteError {
    RemoteError::new(ErrorCode::BadValue, message)
}

/// Runs `change` on a writable view under its lock and answers the pending state.
async fn edit(
    shared: &Shared,
    id: u64,
    device: &str,
    change: impl FnOnce(&mut View) -> Result<(), RemoteError>,
) -> Result<Json, RemoteError> {
    let (_, view, info) = held(shared, id, device)?;
    let mut view = view.lock().await;
    writable(&view, info.read_only)?;
    change(&mut view)?;
    to_value(view.pending())
}

/// `table.set`.
pub(super) async fn set(
    params: &SetParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    edit(shared, params.view, device, |view| {
        let row = known(view, params.row)?;
        let col = view
            .info
            .columns
            .get(params.column)
            .ok_or_else(|| bad_params("no such column"))?;
        if let Some(why) = col.locked() {
            return Err(bad_value(format!("{}: {why}", col.name)));
        }
        // `Pending::set` would ignore it; the desktop says so instead.
        if view.pending.is_deleted(row) {
            return Err(bad_value("the row is marked deleted: undo that first"));
        }
        let value = match (&params.value, params.default) {
            (_, true) => Edit::Default,
            (None, false) => Edit::Value(Value::Null),
            (Some(text), false) => Edit::Value(
                edit::parse_input(col, text)
                    .map_err(|e| bad_value(format!("{}: {e}", col.name)))?,
            ),
        };
        let original = match row {
            RowId::Loaded(r) => view.rows[r].get(params.column),
            RowId::Added(_) => None,
        };
        view.pending.set(row, params.column, value, original);
        Ok(())
    })
    .await
}

/// `table.add`: a row with every column at its default, last among the added rows.
pub(super) async fn add(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    edit(shared, params.view, device, |view| {
        view.pending.add(view.info.columns.len());
        Ok(())
    })
    .await
}

/// `table.delete`: every row is checked before any is marked.
pub(super) async fn delete(
    params: &DeleteParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    edit(shared, params.view, device, |view| {
        for &row in &params.rows {
            known(view, row)?;
        }
        view.pending.delete(&params.rows);
        Ok(())
    })
    .await
}

/// `table.revert`.
pub(super) async fn revert(
    params: &RowParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    edit(shared, params.view, device, |view| {
        let row = known(view, params.row)?;
        view.pending.revert(row);
        Ok(())
    })
    .await
}

/// `table.undo`.
pub(super) async fn undo(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    edit(shared, params.view, device, |view| {
        view.pending.undo();
        Ok(())
    })
    .await
}

/// `table.discard`: allowed read-only too, so a view can always be emptied.
pub(super) async fn discard(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (_, view, _) = held(shared, params.view, device)?;
    let mut view = view.lock().await;
    view.pending = Pending::default();
    to_value(view.pending())
}

/// `table.preview`: the statements `table.apply` would run.
pub(super) async fn preview(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (_, view, _) = held(shared, params.view, device)?;
    let view = view.lock().await;
    let statements = view
        .pending
        .changes(&view.table, &view.info, &view.rows)
        .map_err(bad_value)?;
    to_value(PreviewResult { statements })
}

/// `table.apply`: runs the edits as one unit in the session's transaction mode, then
/// reloads as many rows as were loaded. A failed apply keeps the edits.
pub(super) async fn apply(
    params: &ApplyParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (driver, view, info) = held(shared, params.view, device)?;
    let mut view = view.lock().await;
    writable(&view, info.read_only)?;
    let changes = view
        .pending
        .changes(&view.table, &view.info, &view.rows)
        .map_err(bad_value)?;
    if !changes.is_empty() {
        if info.environment == Environment::Production && !params.confirmed {
            return Err(RemoteError::new(
                ErrorCode::ConfirmRequired,
                "Changes data on a production connection: confirm the statements first.",
            ));
        }
        driver
            .apply(&changes, !info.manual)
            .await
            .map_err(driver_error)?;
    }
    view.pending = Pending::default();
    let want = view.rows.len().max(FIRST);
    view.rows.clear();
    view.end = false;
    view.capped = false;
    view.fill(&*driver, want).await.map_err(|e| {
        RemoteError::new(
            e.code,
            format!("applied, but reloading failed: {}", e.message),
        )
    })?;
    let mut result = view.describe(params.view, view.slice(0, FIRST));
    result.tx = Some(Tx {
        manual: info.manual,
        open: driver.transaction_open().await.unwrap_or(false),
    });
    to_value(result)
}
