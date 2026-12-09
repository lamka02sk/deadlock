# Phase 27a — Object tree and table views (L, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 27", half **a**: the remote calls behind the phone's object browser and data grid. No Android code, no GUI. Starts from finished Phases 24 and 25: `deadlock_core::remote` with sessions owned by a device (`remote/sessions.rs`).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` only. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

A paired phone can walk a connection's object tree, search it, read a CREATE statement, and page through a table's rows with a filter and an order. Rows stay on the desktop; the phone asks for the slice it shows.

**Done when:** the three checks pass (`cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test -p deadlock-core`), and the ignored tests in section 5 pass on MySQL 8.4 and MariaDB 11 from `docker compose up -d --wait mysql mariadb`.

## 2. Methods

Every method takes `session` and checks that it belongs to the calling device (`no_session`).

| Method | Params | Result |
|---|---|---|
| `tree.children` | `session`, `path: [string]`, `hidden?: bool` | `nodes: [ObjectNode]` |
| `tree.search` | `session`, `text` | `hits: [Hit]`, `capped: bool` |
| `tree.definition` | `session`, `schema`, `name`, `kind` | `sql` |
| `table.open` | `session`, `schema`, `table`, `filter?`, `order?` | `View` |
| `table.query` | `view`, `filter`, `order` | `View` (same id, rows reloaded) |
| `table.rows` | `view`, `from`, `count` | `Rows` |
| `table.count` | `view` | `count: u64`, `capped: bool` |
| `table.cell` | `view`, `row`, `column`, `offset?` | `text`, `more: bool` |
| `table.close` | `view` | `{}` |

- **`tree.children`** is `Driver::children(&ObjectPath(path))`; an empty path is the root. `ObjectNode` already derives serde: send it as it is. At the root, schemas in the connection's `hidden_schemas` are left out unless `hidden` is true.
- **`tree.search`** is `Driver::search_everywhere` with the connection's hidden schemas, sorted with `search::sort_by`, cut to 200 hits (`capped`). Give `search::Hit` (and what it holds) serde derives and send it as it is. A second `tree.search` on the same session stops the first through the `stop` flag; the first then answers `cancelled` (new error code).
- **`tree.definition`** is `Driver::definition`.
- **`View`**: `{ view: u64, columns: [Column], key: [usize], read_only?: string, estimated_rows?: u64, sql: string, rows: Rows }`.
  - `Column { name, type, nullable, auto_increment, generated, binary, locked?: string }` from `edit::ColumnInfo` (`type` is `column_type`, `locked` is `ColumnInfo::locked()`).
  - `key` is `TableInfo::key`; `read_only` is `TableInfo::read_only_reason()`.
  - `sql` is the select that produced the rows, for the phone to show.
  - `rows` is the first slice, as `table.rows { from: 0, count: 100 }` would answer.
- **`Rows`**: `{ from: usize, rows: [[string|null]], cut: [[usize, usize]], loaded: usize, end: bool }`.
  - A cell is `null` for NULL, else `Value::to_string()`.
  - A cell longer than `edit::INLINE_LIMIT` characters is cut to that length and listed in `cut` as `[row index in this slice, column]`. Cut on a character boundary.
  - `loaded` is how many rows the view holds on the desktop; `end` is true when the table has no rows after them.
- **`table.cell`** returns the whole text of one loaded cell in pieces of at most 256 KiB (`offset` in bytes of the previous pieces, on a character boundary; `more` while text remains).
- **`table.count`** follows the desktop (`crates/deadlock/src/query/table.rs`, the `count_sql` callers): a capped count first when the estimate is large, the exact count otherwise. Read it and mirror the rule; do not move GUI code.

New error codes: `no_view`, `bad_sql` (the filter or order is refused by `select_sql`, or the database rejects the query; the message is the database's), `cancelled`, `unsupported` (the engine has no table editor, e.g. Redis: map `DriverError::Unsupported`).

## 3. Rules

- **A view lives on the desktop.** It holds the `TableRef`, `TableInfo` (`Driver::table_info`), the filter and order, and every row loaded so far as `Vec<driver::Row>`. Phase 28a adds the pending edits to it, so keep the typed `Value`s, not the display text.
- **Loading:** build the query with `edit::select_sql` and page it with `edit::page_sql` (limit `driver::page_size()`, offset = rows loaded). `table.rows` loads further pages until it can answer `from + count` or the table ends. Requests for rows already loaded touch no database.
- **A slice is bounded.** `count` is at most 500. A slice also ends early once its JSON passes 512 KiB; the phone asks again from where it stopped. The phone's line limit is 1 MiB.
- **A view holds at most 100 000 rows.** Past that `end` is true and the result says `capped: true` (add the field to `Rows`).
- **Ownership and lifetime:** a view belongs to its session. Closing the session (by the phone, the reaper, a revoke, or dropping the `Server`) drops its views. At most 16 views per session (`too_many_views`).
- **Concurrency:** two calls on one view must not load the same page twice. Guard each view's loading with a `tokio::sync::Mutex`; keep `Shared`'s locks `std::sync::Mutex` and never hold one across an `.await`.
- A driver error while loading answers `bad_sql` with the driver's message and leaves the view as it was.
- Code goes in a new `remote/views.rs` (table views) and `remote/tree.rs`; state hangs off the session in `sessions.rs`. Add every method to `Request` and `Request::METHODS`.
- Raise `MAX_SESSIONS` to 16: on the phone each open tab has its own session, as on the desktop.

## 4. Not in this phase

Editing rows (Phase 28a), table structure, queries and the console, Redis keys, any caching of the tree on the desktop.

## 5. Tests

In `tests/remote.rs`, no docker: `tree.children`, `table.open`, `table.rows` with an unknown session or view answer `no_session` / `no_view`; `count` over 500 is `bad_params`.

Ignored (`#[ignore = "needs docker compose"]`), run on MySQL (3306) and MariaDB (3307). Each test creates and drops its own table:
1. Walk `tree.children` from the root to the table's columns; a hidden schema is left out of the root and returned with `hidden: true`.
2. `tree.definition` of the table contains `CREATE TABLE`.
3. `tree.search` finds the table by a part of its name and a column by its name.
4. A table of 1 200 rows: `table.open` returns the first 100; `table.rows` from 1 100 with count 500 returns 100 rows and `end`; asking again for rows 0–99 runs no query (check through the view's loaded count, or a statement counter on the test table's session).
5. `filter` and `order` change the rows; a filter with `;` is `bad_sql`; a filter the database rejects is `bad_sql` and the view keeps its rows.
6. A 300-character text, a NULL and a 5-byte binary cell: the text is cut to 200 and listed in `cut`, NULL is JSON `null`, the binary shows as `0x…`; `table.cell` returns the full text.
7. A 2 MB text cell comes back whole through `table.cell` in several pieces, each a valid string.
8. A slice of wide rows ends early under the byte bound and the next call continues from there.
9. `table.count` is exact on the small table.
10. Closing the session makes its views `no_view`.

Golden files for every new request, result and the `cancelled` error shape, like Phases 24 and 25. The Kotlin client's golden test fails on unmapped files; that is expected and is fixed in Phase 27b.

Run `docker compose down` when done.

## 6. Report

What was built (files, wire shapes), departures and why, the output of the three commands and of the ignored tests per engine, and what Phase 28a (row editing on a view) should know.
