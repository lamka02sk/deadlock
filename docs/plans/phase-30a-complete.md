# Phase 30a — Autocomplete call (M, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 30", half **a**: the remote call behind the phone's suggestion strip, and the word lists its highlighter needs. No Android code.
Starts from finished Phases 24–29a (`deadlock_core::remote`).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` only. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone sends the editor text and the caret; the desktop answers with the same suggestions its own editor would show, from `complete::complete`. Nothing of the completion logic is written anew.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test -p deadlock-core` pass, and the ignored tests in section 4 pass on MySQL 8.4 and MariaDB 11.

## 2. Methods

| Method | Params | Result |
|---|---|---|
| `complete` | `session`, `text`, `offset` | `replace: [start, end]`, `items: [Item]`, `loading: bool` |
| `words` | `engine` | `keywords: [string]`, `functions: [string]` |

- **`complete`** calls `complete::complete(text, offset, engine, &catalog, case)` with the session's engine, the session's current schema as `Catalog::current`, the connection's hidden schemas, and the desktop's keyword case (`Shared::settings()`). `None` answers no items with `replace: [offset, offset]`. `offset` is a byte offset; one that is past the text or not on a character boundary is `bad_params`. Text over 1 MiB is refused by the line limit already.
- **`Item`** mirrors `complete::Item` (give it and `ItemKind` serde derives; send them as they are).
- **The catalog** is what the desktop's editor uses: read how `crates/deadlock/src/query/` builds `complete::Catalog` (which nodes it loads, how deep, how it loads a schema named in `Completion::missing`) and do the same on the server. Keep it per session: the schemas with their loaded children, filled through `Driver::children`. When `complete` reports `missing` schemas, answer at once with what there is and `loading: true`, and load those schemas in the background (one load per schema at a time); the phone's next keystroke gets the fuller answer. Running DDL through `query.run` or a `table.*` structure change later may stale it: `session.use` and a `complete.refresh {session}` call (add it, result `{}`) drop the session's catalog.
- The catalog is dropped with its session. A background load must not keep the session's driver alive after the session closes, and must go through `Open::free_driver()` like every other driver use.
- **`words`**: `complete::keywords(engine)` and `complete::functions(engine)`; `engine` is the wire form of `connection::Engine`.

## 3. Not in this phase

Ranking changes, snippets, signature help, anything `complete.rs` does not already do.

## 4. Tests

No docker: `complete` on an unknown session is `no_session`; a bad offset is `bad_params`; `words` for each engine is non-empty; golden files for the new requests and results.

Ignored, on MySQL (3306) and MariaDB (3307), with their own tables:
1. `select * from ord|` offers the table `orders` after the catalog has loaded (poll `complete` until `loading` is false, at most 5 s).
2. `select o.| from orders o` offers the columns of `orders`.
3. A keyword prefix (`sel|`) offers `select` in the settings file's keyword case.
4. Inside a string literal there are no items.
5. After `complete.refresh`, a table created meanwhile is offered.
6. Closing the session while a catalog load runs leaves no MySQL connection behind (as the session tests check).

Run `docker compose down` when done.

## 5. Report

What was built (files, exact wire shapes), how the desktop builds its catalog and how the server mirrors it, departures and why, the output of the commands and of the ignored tests per engine, and what the Android suggestion strip should know (debounce, `loading`, the replace range in bytes versus Kotlin's UTF-16 indices).
