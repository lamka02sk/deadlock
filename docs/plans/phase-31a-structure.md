# Phase 31a — Table structure and actions (M, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 31", half **a**: the remote calls behind the phone's Structure tab, its column / index / foreign key / check forms, New table, and the browser's rename, truncate and drop. No Android code.
Starts from finished Phases 24–30a (`deadlock_core::remote`).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` only. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone reads a table's structure and changes it. Every change is built by the existing functions in `structure.rs`, shown as SQL first, and run only after the phone confirms.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test -p deadlock-core` pass, and the ignored tests in section 5 pass on MySQL 8.4 and MariaDB 11.

## 2. Methods

| Method | Params | Result |
|---|---|---|
| `structure.get` | `session`, `schema`, `table` | `TableStructure` |
| `structure.lists` | `session` | `column_types: [string]`, `engines: [string]`, `collations: [[name, charset]]`, `index_kinds: [string]` |
| `structure.preview` | `session`, `schema`, `table`, `action` | `statements: [string]`, `hints: [string]` |
| `structure.apply` | `session`, `schema`, `table`, `action`, `confirmed: bool` | `structure?: TableStructure`, `tx: Tx` |

- **`structure.get`** is `Driver::structure`. Give `structure::TableStructure` and everything it holds (`StructureColumn`, `Generated`, `Index`, `IndexPart`, `ForeignKey`, `Check`, `TableFacts`, …) serde derives and send it as it is.
- **`structure.lists`**: `structure::column_types`, `structure::table_engines`, `Driver::collations`, and the labels of `IndexKind::ALL` or `IndexKind::ORACLE`, each for the session's engine and flavor.
- **`action`** is one tagged enum (`{"kind": "add_column", …}`), one variant per builder in `structure.rs`:
  `add_column` (`NewColumn`), `modify_column` (the column's current name + `NewColumn`), `drop_column`, `add_index` (`NewIndex`), `drop_index` (index name), `add_foreign_key` (`NewForeignKey`), `drop_foreign_key`, `add_check` (name, condition), `rename_table` (`to`), `truncate_table`, `drop_table` (`cascade`), `create_table` (`NewTable`; `table` in the params is ignored). If `structure.rs` has a builder this list misses (a drop for checks, say), add its variant too. Give `NewColumn`, `NewIndex`, `NewForeignKey`, `NewTable`, `IndexKind`, `Position` and their parts serde derives; do not write wire copies.
- **`structure.preview`** loads the table's structure (for `create_table`, builds the flags as the desktop's draft does), calls the action's builder and answers its statements. A builder error is `bad_value` with its message. `hints` are the desktop's warnings for that action: `modify_column_hints`, `foreign_key_hints`, `foreign_key_index_note`, and whatever else the desktop shows next to the SQL (read `crates/deadlock/src/query/structure.rs` and mirror it; do not move GUI code).
- **`structure.apply`** builds the statements again from the same action (never trusts SQL from the phone), requires `confirmed: true` (else `confirm_required`: the phone's preview is the confirmation, and DDL always asks), refuses on a read-only connection (`read_only`), then runs them as the desktop's `run_ddl` does: in order, stopping at the first error, which is `bad_sql` with the database's message and how many statements ran before it. It answers the reloaded structure (absent after `drop_table`; of the new name after `rename_table` and `create_table`) and the session's `Tx` (DDL commits an open transaction on MySQL; report what the server says).
- After a successful apply the session's completion catalog is dropped (as `complete.refresh` does). Table views of that table are left alone; they answer `bad_sql` or stale rows until the phone reopens them.
- Every method checks session ownership and goes through `Open::free_driver()`. A run in progress on the session answers `busy`.
- Statements run by `structure.apply` are recorded in history like query runs.

## 3. Rules

- No SQL is assembled in `remote/`: only calls into `structure.rs`.
- Add the methods to `Request` and `Request::METHODS`; golden files for every request (one per action variant) and result.
- Code in a new `remote/structure.rs`.

## 4. Not in this phase

Views, routines, triggers and other objects (Phase 32a); any change to the builders themselves.

## 5. Tests

No docker: unknown session is `no_session`; `structure.apply` without `confirmed` is `confirm_required`; each action's request golden parses back.

Ignored, on MySQL (3306) and MariaDB (3307), each with its own tables:
1. `structure.get` of a table with a composite key, a default, a comment, an index and a foreign key lists them all, and the referenced table lists the reference.
2. `create_table` with five columns, a composite primary key, a default and comments: preview shows `create table`, apply creates it and answers its structure (this is the Phase 18 done-when).
3. Add, modify and drop a column; a type change that loses data returns its hint in `hints`.
4. Add and drop an index (plain and unique); add and drop a foreign key; add a check.
5. Rename, truncate and drop a table; after the drop `structure` is absent and `structure.get` is `not_found`.
6. A builder error (empty name) is `bad_value`; a database error (duplicate column) is `bad_sql`.
7. A read-only connection refuses `structure.apply` with `read_only`.
8. `structure.lists` has types, engines, collations and index kinds.

Run `docker compose down` when done.

## 6. Report

What was built (files, exact wire shapes of every action), departures and why, the output of the commands and of the ignored tests per engine, and what the Android structure forms should know.
