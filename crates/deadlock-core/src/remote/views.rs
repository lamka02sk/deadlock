//! Table views: a table open on the desktop for a phone. The view holds the typed rows
//! loaded so far; the phone asks for the slice it shows, as display text.

use std::borrow::Cow;
use std::sync::Arc;

use serde_json::Value as Json;
use tokio::sync::Mutex;

use super::protocol::{
    CellParams, Column, CountResult, Empty, ErrorCode, Pending as PendingResult, PendingCell,
    PendingRow, QueryParams, RemoteError, Rows, RowsParams, TableParams, View as ViewResult,
    ViewParams,
};
use super::rows::{self, FIRST, MAX_COUNT, bad_params};
use super::server::{Shared, driver_error, lock, to_value};
use crate::driver::{Driver, Row, Value, page_size};
use crate::edit::{self, Edit, Pending, RowId, TableInfo, TableRef};
use crate::split;

/// Views per session.
const MAX_VIEWS: usize = 16;
/// Past this estimate, or without one, counting stops here as the desktop's does.
const COUNT_LIMIT: u64 = 1_000_000;

/// A table open for a phone, with its pending edits.
#[derive(Debug)]
pub(super) struct View {
    pub(super) table: TableRef,
    pub(super) info: TableInfo,
    /// The `where` text, for counting.
    pub(super) filter: String,
    /// The select for the filter and order, before paging.
    pub(super) sql: String,
    pub(super) rows: Vec<Row>,
    /// The cell data in `rows`, for [`rows::keep`].
    bytes: usize,
    /// No rows follow `rows`.
    pub(super) end: bool,
    /// `rows` stopped at [`rows::keep`]'s bound with more to come.
    pub(super) capped: bool,
    /// [`RowId::Loaded`] indexes into `rows`.
    pub(super) pending: Pending,
}

impl View {
    /// A view with nothing loaded yet.
    ///
    /// # Errors
    /// `bad_sql` when `select_sql` refuses the filter or order.
    fn new(
        table: TableRef,
        info: TableInfo,
        filter: String,
        order: &str,
    ) -> Result<Self, RemoteError> {
        let sql = edit::select_sql(&table, &info, &filter, order).map_err(bad_sql)?;
        // The session's `sql_mode` may have changed since `table.open` read it: one
        // statement in every mode, or the filter could hide a second from the checks.
        if !info.oracle && !info.postgres && split::many_statements(&sql) {
            return Err(bad_sql(
                "the where and order by fields must not end the statement (;)".into(),
            ));
        }
        Ok(Self {
            table,
            info,
            filter,
            sql,
            rows: Vec::new(),
            bytes: 0,
            end: false,
            capped: false,
            pending: Pending::default(),
        })
    }

    /// Loads pages until the view holds `want` rows or the table ends.
    ///
    /// # Errors
    /// `bad_sql` with the database's text; the pages loaded before stay.
    pub(super) async fn fill(
        &mut self,
        driver: &dyn Driver,
        want: usize,
    ) -> Result<(), RemoteError> {
        while self.rows.len() < want && !self.end {
            let size = page_size();
            // One row past the page tells whether another follows.
            let sql = edit::page_sql(&self.sql, self.info.oracle, size + 1, self.rows.len());
            let mut page = driver
                .execute(&sql)
                .await
                .map_err(sql_error)?
                .collect()
                .await
                .map_err(sql_error)?;
            self.end = page.len() <= size;
            page.truncate(size);
            let left = rows::keep(&mut self.rows, &mut self.bytes, page);
            if rows::full(&self.rows, self.bytes) {
                self.capped = left || !self.end;
                self.end = true;
            }
        }
        Ok(())
    }

    /// Up to `count` loaded rows from `from`, as [`rows::slice`] cuts them.
    pub(super) fn slice(&self, from: usize, count: usize) -> Rows {
        rows::slice(&self.rows, self.end, self.capped, from, count)
    }

    /// The pending edits as the phone sees them.
    pub(super) fn pending(&self) -> PendingResult {
        let p = &self.pending;
        let width = self.info.columns.len();
        let cell = |column: usize, e: &Edit| {
            let (value, default) = match e {
                Edit::Default => (None, true),
                Edit::Value(Value::Null) => (None, false),
                Edit::Value(v) => (
                    self.info
                        .columns
                        .get(column)
                        .map(|col| edit::edit_text(col, v)),
                    false,
                ),
            };
            PendingCell {
                column,
                value,
                default,
            }
        };
        let mut loaded: Vec<usize> = p.updated().map(|(r, _)| r).chain(p.deleted()).collect();
        loaded.sort_unstable();
        let loaded = loaded.into_iter().map(RowId::Loaded);
        let added = p.added().map(|(id, _)| RowId::Added(id));
        let rows = loaded
            .chain(added)
            .filter_map(|row| {
                Some(PendingRow {
                    row,
                    mark: p.mark(row)?,
                    // A deleted row keeps its edits for an undo; they show struck out.
                    cells: (0..width)
                        .filter_map(|c| Some(cell(c, p.cell(row, c)?)))
                        .collect(),
                })
            })
            .collect();
        PendingResult {
            count: p.count(),
            summary: p.summary(),
            rows,
        }
    }

    pub(super) fn describe(&self, id: u64, rows: Rows) -> ViewResult {
        ViewResult {
            view: id,
            columns: self
                .info
                .columns
                .iter()
                .map(|c| Column {
                    name: c.name.clone(),
                    column_type: c.column_type.clone(),
                    nullable: c.nullable,
                    auto_increment: c.auto_increment,
                    generated: c.generated,
                    binary: c.is_binary(),
                    locked: c.locked().map(str::to_owned),
                })
                .collect(),
            key: self.info.key.clone().unwrap_or_default(),
            read_only: self.info.read_only_reason().map(str::to_owned),
            estimated_rows: self.info.estimated_rows,
            sql: self.sql.clone(),
            rows,
            pending: self.pending(),
            tx: None,
        }
    }
}

fn bad_sql(message: String) -> RemoteError {
    RemoteError::new(ErrorCode::BadSql, message)
}

fn sql_error(e: crate::driver::DriverError) -> RemoteError {
    bad_sql(e.to_string())
}

type Held = (Arc<dyn Driver>, Arc<Mutex<View>>);

/// The driver and view `id` of `device`, cloned out for one call.
fn held(shared: &Shared, id: u64, device: &str) -> Result<Held, RemoteError> {
    let mut sessions = lock(&shared.sessions);
    let open = sessions.holding(id, device)?;
    Ok((open.free_driver(), Arc::clone(&open.views[&id])))
}

/// `table.open`: reads the table's columns and key, then its first rows.
pub(super) async fn open(
    params: TableParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let too_many = || {
        RemoteError::new(
            ErrorCode::TooManyViews,
            format!("a session keeps at most {MAX_VIEWS} views open"),
        )
    };
    let driver = {
        let mut sessions = lock(&shared.sessions);
        let open = sessions.owned(params.session, device)?;
        // Checked again when adding it; this one saves the queries.
        if open.views.len() >= MAX_VIEWS {
            return Err(too_many());
        }
        open.free_driver()
    };
    let table = TableRef {
        database: params.schema,
        table: params.table,
    };
    let info = driver.table_info(&table).await.map_err(driver_error)?;
    let mut view = View::new(table, info, params.filter, &params.order)?;
    view.fill(&*driver, FIRST).await?;
    let mut sessions = lock(&shared.sessions);
    // An id lost to a failure below is never missed.
    let id = sessions.new_view();
    let open = sessions.owned(params.session, device)?;
    if open.views.len() >= MAX_VIEWS {
        return Err(too_many());
    }
    let result = view.describe(id, view.slice(0, FIRST));
    open.views.insert(id, Arc::new(Mutex::new(view)));
    drop(sessions);
    to_value(result)
}

/// `table.query`: the same view with a new filter and order. A refused one leaves the
/// rows as they were.
pub(super) async fn query(
    params: QueryParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (driver, view) = held(shared, params.view, device)?;
    let mut view = view.lock().await;
    if !view.pending.is_empty() {
        return Err(RemoteError::new(
            ErrorCode::PendingChanges,
            "the view has pending edits: discard or apply them first",
        ));
    }
    let mut fresh = View::new(
        view.table.clone(),
        view.info.clone(),
        params.filter,
        &params.order,
    )?;
    fresh.fill(&*driver, FIRST).await?;
    *view = fresh;
    to_value(view.describe(params.view, view.slice(0, FIRST)))
}

/// `table.rows`: loads what the slice needs first.
pub(super) async fn rows(
    params: &RowsParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    if params.count > MAX_COUNT {
        return Err(bad_params("count is at most 500"));
    }
    let (driver, view) = held(shared, params.view, device)?;
    let mut view = view.lock().await;
    view.fill(&*driver, params.from.saturating_add(params.count))
        .await?;
    to_value(view.slice(params.from, params.count))
}

/// `table.count`, by the desktop's rule: a capped count when the estimate is large or
/// missing, the exact count otherwise.
pub(super) async fn count(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (driver, view) = held(shared, params.view, device)?;
    let (sql, limit) = {
        let view = view.lock().await;
        let big = view.info.estimated_rows.is_none_or(|n| n > COUNT_LIMIT);
        let limit = big.then_some(COUNT_LIMIT + 1);
        let sql = edit::count_sql(&view.table, &view.info, &view.filter, limit).map_err(bad_sql)?;
        (sql, limit)
    };
    let rows = driver
        .execute(&sql)
        .await
        .map_err(sql_error)?
        .collect()
        .await
        .map_err(sql_error)?;
    let n = match rows.first().and_then(|r| r.first()) {
        Some(Value::Int(n)) => u64::try_from(*n).ok(),
        Some(Value::UInt(n)) => Some(*n),
        Some(v) => v.to_string().parse().ok(),
        None => None,
    }
    .ok_or_else(|| bad_sql("the count returned no number".into()))?;
    let capped = limit.is_some_and(|l| n >= l);
    to_value(CountResult {
        count: if capped { COUNT_LIMIT } else { n },
        capped,
    })
}

/// `table.cell`: one loaded cell's whole text, in pieces of at most [`PIECE`] bytes.
pub(super) async fn cell(
    params: &CellParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let (_, view) = held(shared, params.view, device)?;
    let view = view.lock().await;
    let value = view
        .rows
        .get(params.row)
        .and_then(|r| r.get(params.column))
        .ok_or_else(|| bad_params("no such loaded cell"))?;
    let mut text = rows::text(value).ok_or_else(|| bad_params("the cell is NULL"))?;
    if params.edit
        && let Some(col) = view.info.columns.get(params.column)
    {
        text = Cow::Owned(edit::edit_text(col, value));
    }
    to_value(rows::piece(&text, params.offset)?)
}

/// `table.close`.
pub(super) fn close(
    params: &ViewParams,
    shared: &Shared,
    device: &str,
) -> Result<Json, RemoteError> {
    let closed = lock(&shared.sessions)
        .holding(params.view, device)?
        .views
        .remove(&params.view);
    drop(closed);
    to_value(Empty {})
}

#[cfg(test)]
mod tests {
    use super::*;

    fn view(rows: Vec<Row>, end: bool) -> View {
        View {
            table: TableRef {
                database: "shop".into(),
                table: "t".into(),
            },
            info: TableInfo::default(),
            filter: String::new(),
            sql: String::new(),
            rows,
            bytes: 0,
            end,
            capped: false,
            pending: Pending::default(),
        }
    }

    /// Answers every page with 70 rows of 1 MiB each.
    struct Wide;

    impl Driver for Wide {
        fn capabilities(&self) -> crate::driver::Capabilities {
            crate::driver::Capabilities::SQL
        }
        fn server_version(&self) -> &str {
            "MySQL 8.4.0"
        }
        fn execute<'a>(
            &'a self,
            _: &'a str,
        ) -> crate::driver::BoxFuture<'a, crate::driver::Result<crate::driver::ResultStream>>
        {
            let row = vec![Value::Text("x".repeat(1 << 20))];
            let stream = crate::driver::ResultStream::ready(Vec::new(), vec![row; 70]);
            Box::pin(async move { Ok(stream) })
        }
        fn cancel(&self) -> crate::driver::BoxFuture<'_, crate::driver::Result<()>> {
            Box::pin(async { Ok(()) })
        }
        fn classify<'a>(
            &'a self,
            text: &'a str,
        ) -> crate::driver::BoxFuture<'a, crate::driver::Result<crate::classify::Statement>>
        {
            Box::pin(async move {
                Ok(crate::classify::classify(
                    text,
                    crate::connection::Engine::Mysql,
                ))
            })
        }
    }

    #[tokio::test]
    async fn a_view_stops_at_64_mib_of_cells_and_says_it_is_capped() {
        let mut v = view(Vec::new(), false);
        v.fill(&Wide, FIRST).await.unwrap();
        assert_eq!(v.rows.len(), 64);
        assert!(v.capped && v.end);
        assert!(v.slice(0, 1).capped);
    }

    #[test]
    fn a_filter_that_ends_the_statement_in_any_sql_mode_is_refused() {
        let table = || TableRef {
            database: "shop".into(),
            table: "t".into(),
        };
        // As `table.open` reads a session in the default mode: one statement there.
        let info = || TableInfo {
            backslash_escapes: true,
            ..TableInfo::default()
        };
        for filter in [
            "a = 'x\\'; DELETE FROM t; -- '",
            "a = \"x\\\"; DELETE FROM t; -- \"",
        ] {
            let err = View::new(table(), info(), filter.into(), "").unwrap_err();
            assert_eq!(err.code, ErrorCode::BadSql, "{filter}");
        }
        assert!(View::new(table(), info(), "a = 'x;y'".into(), "").is_ok());
    }

    #[test]
    fn pending_lists_loaded_rows_by_index_then_added_rows_with_editable_text() {
        let mut v = view(vec![vec![Value::Int(1), Value::Null]; 3], true);
        v.info.columns = ["id", "bin"]
            .map(|name| edit::ColumnInfo {
                name: name.into(),
                data_type: if name == "bin" { "varbinary" } else { "int" }.into(),
                ..Default::default()
            })
            .to_vec();
        let p = &mut v.pending;
        p.delete(&[RowId::Loaded(2)]);
        p.set(
            RowId::Loaded(1),
            1,
            Edit::Value(Value::Bytes(vec![0xab])),
            None,
        );
        let added = p.add(2);
        p.set(added, 1, Edit::Value(Value::Null), None);
        let out = v.pending();
        assert_eq!(out.count, 3);
        let rows: Vec<_> = out.rows.iter().map(|r| (r.row, r.mark)).collect();
        assert_eq!(
            rows,
            [
                (RowId::Loaded(1), 'M'),
                (RowId::Loaded(2), 'D'),
                (added, 'A')
            ]
        );
        assert_eq!(out.rows[0].cells[0].value.as_deref(), Some("0xAB"));
        let cells: Vec<_> = out.rows[2]
            .cells
            .iter()
            .map(|c| (c.value.clone(), c.default))
            .collect();
        assert_eq!(cells, [(None, true), (None, false)]);
    }
}
