# Phase 28a — Row editing (M, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 28", half **a**: pending row edits on a table view and applying them. No Android code, no GUI. Starts from finished Phase 27a: `remote/views.rs` with `View { table, info, filter, sql, rows, end, capped }` behind a `tokio::sync::Mutex` per view.
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` only. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone edits cells, adds and deletes rows on a view; the edits wait on the desktop as `edit::Pending`; the phone reviews the generated SQL and applies it. No edit, quoting or SQL-building logic is written anew: everything goes through `edit.rs` and `Driver::apply`.

**Done when:** the three checks pass (`cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test -p deadlock-core`), and the ignored tests in section 4 pass on MySQL 8.4 and MariaDB 11.

## 2. Methods

`View` gains `pending: edit::Pending`. Every method takes the view's mutex for its whole body.

A row is named as `edit::RowId`: `{"loaded": 12}` (index into the view's rows) or `{"added": 3}`.

| Method | Params | Result |
|---|---|---|
| `table.set` | `view`, `row`, `column`, `value: string\|null`, `default?: bool` | `Pending` |
| `table.add` | `view` | `Pending` (the new row is the last added one) |
| `table.delete` | `view`, `rows: [RowId]` | `Pending` |
| `table.revert` | `view`, `row` | `Pending` |
| `table.undo` | `view` | `Pending` |
| `table.discard` | `view` | `Pending` (empty) |
| `table.preview` | `view` | `statements: [{kind, sql}]` |
| `table.apply` | `view` | `View` (reloaded, nothing pending) |

- **`Pending`** (wire): `{ count, summary, rows: [{ row: RowId, mark: "M"|"D"|"A", cells: [{ column, value: string|null, default: bool }] }] }`. It is the whole pending state after the call: `Pending::count()`, `Pending::summary()`, and for every changed row its `Pending::mark` and edited cells. A cell's `value` is `edit::edit_text(col, v)` for a value, `null` for NULL; `default: true` for `Edit::Default`. The phone lays this over the rows it already has.
- **`table.set`**: `default: true` → `Edit::Default`; `value: null` → `Edit::Value(Value::Null)`; otherwise `edit::parse_input(col, text)`. A parse error is `bad_value` (new code) with its message. A column with `ColumnInfo::locked()` is `bad_value` with that reason. Then `Pending::set` with the original value for a loaded row.
- **`table.cell`** (from 27a) gains `edit?: bool`: true returns `edit::edit_text(col, v)` in place of the display text, so an edit starts from the full editable value, never the cut one.
- **`table.preview`**: `Pending::changes(&table, &info, &rows)`; `kind` is `update` / `delete` / `insert`. Its error is `bad_value`.
- **`table.apply`**: `Driver::apply(&changes, true)`, then the view reloads with the same filter and order, up to as many rows as were loaded (at most one `table.rows` slice is returned in `View.rows`, as `table.open` does), and the pending state is cleared. A failure answers `bad_sql` with the database's message and **keeps the pending edits**. `auto` is fixed to `true` here: Phase 29a gives a session its transaction mode and passes it.
- **`table.query`** (from 27a) is refused with `pending_changes` (new code) while edits are pending; `table.discard` first. `View`, as answered by `table.open` and `table.query`, gains `pending: Pending` (empty there).

## 3. Rules

- **Read-only is refused on the desktop**, before anything is stored: every method above except `table.preview` and `table.discard` answers `read_only` (new code) when the session's connection is read-only (`Session.read_only`) or `TableInfo::read_only_reason()` is set; the message is the reason. The drivers refuse writes too; this is the early, clear answer.
- A `loaded` row index past the view's rows, a column index past its columns, or an unknown `added` id is `bad_params`.
- Follow the desktop where a choice is open: read (do not edit) `crates/deadlock/src/query/table.rs` for how it calls `Pending` (`set`, `add`, `delete`, `revert`, `undo`, `changes`) and `Driver::apply`.
- Add every method to `Request` and `Request::METHODS`. Golden files for every new request and result.

## 4. Tests

In `tests/remote.rs`, no docker: an unknown view is `no_view` for each new method.

Ignored (`#[ignore = "needs docker compose"]`), on MySQL (3306) and MariaDB (3307); each test creates and drops its own table:
1. Set two cells, add a row with one value and a default, delete a row: `Pending` lists the three rows with marks M, A, D; `table.preview` has an update, a delete and an insert; `table.apply` returns the reloaded rows and a second driver reads the same data.
2. A value that breaks a unique key: `table.apply` is `bad_sql`, the pending edits are still there, and the table is unchanged (the apply is one transaction).
3. `table.undo` and `table.revert` take edits back; `table.discard` empties everything.
4. `value: null` on a nullable column stores NULL; text that does not parse for an `int` column is `bad_value`; a generated column is `bad_value`.
5. A table without a key: `table.set` is `read_only` with the reason. A connection with `read_only = true`: `table.set` is `read_only`.
6. `table.query` with edits pending is `pending_changes`, and works after `table.discard`.
7. `table.cell` with `edit: true` returns the editable text of a binary cell (hex) and of a cut text cell in full.

Run `docker compose down` when done.

## 5. Report

What was built (files, exact wire shapes), departures and why, the output of the three commands and of the ignored tests per engine, and what the query phase (29a: transaction mode per session, confirmations) should know.
