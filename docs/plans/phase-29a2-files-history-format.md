# Phase 29a-2 — Files, history, format (M, server half)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 29", the second server half: the project's `.sql` files and console buffers, query history, Format SQL, and the desktop's safety settings. No Android code.
Starts from finished Phases 24–29a-1 (`deadlock_core::remote`; `Config` has `settings` and `history` paths; `Shared::settings()`; history is recorded per project root).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core`, and the GUI crate only for section 4. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

The phone lists, opens, edits, creates, renames and deletes the project's `.sql` files, edits a connection's console buffer, browses and clears the project's query history, formats SQL the way the desktop does, and reads the desktop's safety settings.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test --workspace` pass with the tests in section 5.

## 2. Methods

Files take `project` (a path that must be in the recent-projects file, exactly as `projects.connections` checks) and `path`, relative to the project root, `/`-separated.

| Method | Params | Result |
|---|---|---|
| `files.list` | `project` | `entries: [{path, dir: bool, modified}]` |
| `files.read` | `project`, `path` | `text`, `modified` |
| `files.write` | `project`, `path`, `text`, `modified?` | `modified` |
| `files.create` | `project`, `path`, `dir?: bool` | `modified` |
| `files.rename` | `project`, `from`, `to` | `{}` |
| `files.delete` | `project`, `path` | `{}` |
| `console.read` | `project`, `connection` | `text`, `modified?` |
| `console.write` | `project`, `connection`, `text`, `modified?` | `modified` |
| `history.page` | `project`, `filter` | `entries: [Entry]`, `more: bool` |
| `history.clear` | `project` | `{}` |
| `format` | `text`, `engine` | `text` |
| `settings.get` | — | `tx_manual: bool`, `ask_dangerous: bool`, `keep_history: bool` |

- **`files.list`**: every `.sql` file under the project root, recursively, with the folders that hold them and empty folders the user made, sorted as the desktop's Files panel sorts. Follow what the panel lists and skips (`crates/deadlock/src/shell/files.rs`: hidden entries, `.deadlock/`, symlinks, depth); read it and do the same. At most 5 000 entries (`capped: true` beyond).
- **`modified`** is the file's modification time in milliseconds since the Unix epoch.
- **`files.write`** with `modified`: when the file on disk has a different time, answer `stale` (new code) and write nothing; the phone then offers reload or overwrite (overwrite = the same call without `modified`). Writes go through the crate's atomic write. `files.read` and `files.write` use `project::load_text` / `save_text` where they fit; a file over 4 MiB is `too_large` (new code) for reading.
- **`files.create`**: a new empty `.sql` file, or a folder with `dir: true`. An existing path is `exists` (new code). The parent must exist.
- **`files.rename`**: within the project; `to` must not exist. A file keeps the `.sql` extension (refuse another with `bad_params`).
- **`files.delete`**: moves the file or folder to the system trash when the desktop does (`trash` crate is a GUI dependency; if moving it into core adds no package to `Cargo.lock`, use it; otherwise delete a file directly and refuse a non-empty folder with `bad_params`). Say which you did.
- **`console.*`**: the file `project::console_path(root, connection)`; a console never written reads as empty text with no `modified`.
- **`history.page`**: `History::page` on `Config.history` for this project, with the wire `filter` mirroring `history::Filter` (connection, failed only, search text, paging cursor as that type has them). `Entry` mirrors `history::Entry`; give those types serde derives rather than copying them.
- **`history.clear`**: `History::clear` for the project.
- **`format`**: the desktop's formatter (`QueryTab::format` in `crates/deadlock/src/query.rs`, `sqlformat` with the indent and keyword case from the settings). Move the pure part into core as one function both call; the `sqlformat` dependency moves to `deadlock-core` (it is already in `Cargo.lock`). `engine` is the session's engine name, used as the desktop uses the tab's engine.
- **`settings.get`**: from `Shared::settings()`: `tx_manual` is `tx_mode == Manual`.

## 3. Path safety (the trust boundary of this phase)

One function resolves `(project root, relative path)` to an absolute path and every `files.*` method goes through it:
- refuse an absolute path, a `..` or empty component, a NUL or backslash, and a first component of `.deadlock`;
- after joining, canonicalize the deepest existing ancestor and require it to stay inside the canonical root (a symlink must not lead out);
- `files.read` / `files.write` / `files.create` (file) / `files.rename` (file) require the `.sql` extension.
A refused path is `bad_params`. The console methods never take a path: `console_path` already validates the connection id.

## 4. GUI crate

Only: `QueryTab::format` calls the moved core function; `sqlformat` leaves `crates/deadlock/Cargo.toml` if nothing else there uses it. Behaviour unchanged.

## 5. Tests

No docker is needed; everything runs on temp folders in `tests/remote.rs`:
1. `files.list` of a temp project: nested `.sql` files and folders listed, `.deadlock/` and non-SQL files left out.
2. Read, write, read back; a write with an old `modified` is `stale` and leaves the file; without `modified` it overwrites.
3. Create a file and a folder; creating again is `exists`; rename; delete.
4. Path safety, each refused with `bad_params`: `../x.sql`, `/etc/passwd`, `a/../../x.sql`, `.deadlock/project.toml`, `notes.txt`, a symlink inside the project that points outside it, a project path not in the recent file (`not_found`).
5. Console: empty at first, write, read back, `stale` on an old `modified`.
6. History: record three entries through `History` directly, page them with a failed-only filter and a search text, clear.
7. `format`: the same output as the core function for a known statement; indent and keyword case follow a temp settings file.
8. `settings.get` follows a temp settings file; a missing file gives the defaults.
9. Unit tests for the path function.

Golden files for every new request and result.

## 6. Report

What was built (files, exact wire shapes), departures and why, the output of the three commands, whether `Cargo.lock` gained a package, how delete works, and what the Android Files, History and console screens should know.
