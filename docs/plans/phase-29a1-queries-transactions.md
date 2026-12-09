# Phase 29a-1 — Queries, transactions, confirmations (L, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 29", the first server half: running SQL from the phone's console and query files, transaction mode per session, the run confirmations, switching schema. Files, history browsing and Format are Phase 29a-2. No Android code.
Starts from finished Phases 24–28a (`deadlock_core::remote`: sessions, tree, table views, row edits).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core`, and `crates/deadlock/src/query.rs` only for the move in section 3. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone runs a statement or a whole buffer on a session, sees every result set, pages through rows that stay on the desktop, stops a running statement, and works in Auto or Manual transaction mode with the same warnings the desktop gives.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test --workspace` pass, and the ignored tests in section 5 pass on MySQL 8.4 and MariaDB 11.

## 2. Methods

Every method checks that the session (or the result's session) belongs to the calling device.

| Method | Params | Result |
|---|---|---|
| `query.run` | `session`, `text`, `at?: usize`, `confirmed?: bool` | `Run` |
| `query.rows` | `result`, `from`, `count` | `Rows` (the shape `table.rows` answers) |
| `query.cell` | `result`, `row`, `column`, `offset?` | `text`, `more` |
| `query.close` | `result` | `{}` |
| `query.cancel` | `session` | `{}` |
| `tx.mode` | `session`, `manual: bool` | `Tx` |
| `tx.commit` / `tx.rollback` | `session` | `Tx` |
| `tx.state` | `session` | `Tx` |
| `session.use` | `session`, `schema` | `Session` |

- **`query.run`** splits `text` with `split` in the session's engine and mode. `at` (a byte offset) runs only the statement that holds it; without `at` every statement runs in order. Mirror the desktop's run (`crates/deadlock/src/query.rs`: the run path around `confirm`, `follow`, `record`): classify, ask, execute one after another, stop at the first error, follow multiple result sets (`ResultStream::next_result`), collect `output` as messages.
- **`Run`**: `{ confirm?: Confirm, statements: [Statement], tx: Tx }`.
  - `Confirm { text, statements: [string], danger: bool }` is the desktop's `Concerns`. When the run needs confirming and `confirmed` is not true, nothing runs: `confirm` is set and `statements` is empty. The phone shows it and sends the same call with `confirmed: true`.
  - `Statement { text, elapsed_ms, error?: string, results: [ResultSet], messages: [string] }`. `text` is the statement's excerpt as the desktop shows it. Statements after a failed one are not listed.
  - `ResultSet { result?: u64, columns: [{name, type}], affected_rows?: u64, rows?: Rows }`. A set with columns gets a `result` id and its first slice (100 rows); one without has only `affected_rows`.
- **Result rows stay on the desktop** like a view's: the `ResultStream` is read page by page as `query.rows` asks, cells are cut at `edit::INLINE_LIMIT`, slices are bounded by 500 rows and 512 KiB, a result holds at most 100 000 rows. Move the slicing and cell code of `remote/views.rs` to where both can use it; do not copy it.
- **Lifetime:** results belong to the session and are dropped with it. A session keeps at most 32 results; opening one more drops the oldest. A new `query.run` on a session does not drop earlier results (the console shows them inline).
- **One run at a time per session.** A second `query.run` while one is running answers `busy` (new code). `query.cancel` calls `Driver::cancel`; the running statement then ends with its error and the run answers normally.
- **`Tx`**: `{ manual: bool, open: bool }` (`open` from `Driver::transaction_open`).
- **A session starts** in Manual on a Production connection, else in the desktop's "New connections start in" setting (`TxMode::default_for` in `query.rs` is the rule). `session.open` applies it (`Driver::set_auto_commit`) and `Session` gains `manual` and `schema` (`session_schema::default_schema`). Engines without transactions report `manual: false`, and `tx.*` answers `unsupported`.
- **`tx.mode`** follows the desktop's switch: read how `query.rs` changes mode with a transaction open and do the same (refuse or commit as it does), with its wording.
- **`session.use`** runs `session_schema::switch_sql`; the session's `schema` follows `session_schema::switched_to` after any run, as on the desktop.
- **Settings:** `Config` gains `settings: PathBuf` (`settings.toml`). The server loads it when it needs `tx_mode`, `ask_dangerous` or `keep_history`; a missing or broken file means the defaults. The GUI passes `Settings::default_file()` (one line in `crates/deadlock/src/remote.rs`).
- **History:** every executed statement is recorded as the desktop records it (`History::record`, masked, with outcome and duration) when `keep_history` is on. `Config` gains `history: PathBuf`; the server opens its own `History` on it. The GUI passes `History::default_file()`.

## 3. The confirmation rule moves to core

`concerns()`, `Concerns` and `excerpt()` live in `crates/deadlock/src/query.rs`. Move them, with their tests, into `deadlock-core` (a new `confirm.rs` or next to `classify.rs`), unchanged in behaviour, and make `query.rs` call the core version. The server calls the same function with: `production` and `read_only` from the session's connection, `tx_open` and `manual` from the session, `ask_danger = production || settings.ask_dangerous`. This is the only change in the GUI crate besides the two `Config` lines.

## 4. Row edits join the transaction

- `table.apply` (Phase 28a) passes `auto = !manual` to `Driver::apply`. Its `View` result gains `tx: Tx`.
- On a Production connection `table.apply` needs `confirmed: true`; without it it answers `confirm_required` (new code). The phone's review sheet is the confirmation.

## 5. Tests

No docker, in `tests/remote.rs`: each new method with an unknown session or result answers `no_session` / `no_result` (new code); golden files for every new request and result.

Unit: the moved `concerns` tests pass in core.

Ignored, on MySQL (3306) and MariaDB (3307), each with its own tables:
1. A buffer of three statements (insert, select, a failing select): two `Statement`s succeed with timing, the third has `error`, and nothing after it is listed.
2. `at` runs only the statement under the offset.
3. A select of 1 200 rows: first slice of 100, `query.rows` to the end, a cut cell read whole with `query.cell`; `query.close` then `no_result`.
4. A stored procedure returning two result sets gives two `ResultSet`s (MySQL).
5. `select sleep(30)`: `query.cancel` from a second socket ends it within 5 s; a second `query.run` meanwhile is `busy`.
6. `delete` without `where` answers `confirm` with `danger: true` and runs nothing; with `confirmed: true` it runs.
7. Manual mode: an insert is invisible to a second driver until `tx.commit`; `tx.rollback` discards one; `Tx.open` follows.
8. A Production connection starts Manual; `table.apply` without `confirmed` is `confirm_required`; with it, in Manual mode, the rows are uncommitted until `tx.commit`.
9. `session.use` switches the schema and `Session.schema` follows.
10. A run is recorded in a temp history file; with `keep_history = false` in a temp settings file it is not.

Run `docker compose down` when done.

## 6. Report

What was built (files, exact wire shapes), departures and why, the output of the commands and of the ignored tests per engine, and what Phase 29a-2 (files, history browsing, format) and the Android console screens should know.
