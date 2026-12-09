# Remote server — security fixes

Brief for the implementer. An independent review of `deadlock_core::remote` (2026-11-27) found the issues below. Fix each at its root, with a test that fails before the fix. Touches `crates/deadlock-core` and, for item 9, `crates/deadlock`. Do not commit; do not edit `PLAN.md` or other files under `docs/`.
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.

The model the server must hold: an unpaired peer gets nothing; a paired phone may do what the desktop user could do in that project's databases and `.sql` files, and no more: not other files, not the desktop's SSH identity, not saved passwords; a read-only connection refuses writes whatever the phone sends.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace` pass, the ignored remote and engine tests still pass on MySQL 8.4 and MariaDB 11, and every item has its test.

## 1. Read-only bypass through `sql_mode` (high)

The read-only gate classifies and splits text assuming backslash escapes and `"` strings. A phone (or the desktop user) runs `SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'` (classified as a read), then `SELECT 'a\'; COMMIT; SET SESSION TRANSACTION READ WRITE; DROP TABLE t; -- '`: one read to the classifier, four statements to the server (mysql_async sends multi-statement text). `ANSI_QUOTES` gives the same with `"`. MariaDB's `/*M! … */` executable comments are skipped as comments.

Fix, in core (the desktop gets it too):
- `classify`: any `SET` that names `sql_mode` (session or global, any spelling: `SET sql_mode`, `SET @@sql_mode`, `SET SESSION sql_mode`, inside a multi-assignment `SET`) is a write. It is then refused on read-only connections and confirmed on Production like other writes.
- Treat `/*M!` exactly as `/*!` is treated in `split.rs` and `classify.rs` (and check `/*!` itself is handled as executable; if it is not, both are).
- A read-only MySQL / MariaDB session must lex text the way its server will. At connect (where `mysql.rs` sets the session read-only), read `@@SESSION.sql_mode`; if it has `ANSI_QUOTES` or `NO_BACKSLASH_ESCAPES`, the read-only gate must lex in that mode: pass the session's real modes to the splitter and classifier (`split_in_mode` exists for the backslash case; add `ANSI_QUOTES` where needed). Since the mode can no longer change on a read-only session, reading it once at connect is enough.
- Belt and braces on read-only sessions: text whose statement count differs between the lexing modes is refused before it is sent.
- Tests: unit tests for the classifier and splitter on each payload above; an ignored engine test on MySQL and MariaDB that a read-only session refuses the `SET sql_mode` step and refuses the smuggled statement even when the server's default mode has `NO_BACKSLASH_ESCAPES` (set it globally for the test session's user through a second, writable connection: `SET GLOBAL` then reconnect, restored afterwards) and that the table survives.
- The table filter path (`views.rs` reusing `TableInfo.backslash_escapes` from `table.open`): re-read the mode when the filter is checked, or refuse `table.query` filters that are not one statement in both modes.

## 2. No limit on calls in flight (medium)

`server.rs` spawns one task per request line; a phone that never reads its socket makes every finished answer wait in memory, and `files.*` / `connection.*` take blocking threads from the runtime the desktop's own database work uses.
- A per-socket `tokio::sync::Semaphore` with 8 permits: take an owned permit before spawning the call and move it into the task, so the reader stops reading while 8 calls are in flight.
- A byte bound on rows kept per view and per query result next to the 100 000-row bound: stop loading at 64 MiB of cell data and report `capped`.
- A response line longer than `MAX_LINE` (1 MiB) is never sent: answer `too_large` in its place (the phone's client closes the socket on a longer line). This makes `files.read` of a file whose JSON exceeds the line answer `too_large` whatever its size on disk; keep the 4 MiB pre-check too.
- Tests: 20 pipelined slow calls never run more than 8 at once; a view stops at the byte bound; a `files.read` whose line would exceed 1 MiB is `too_large`.

## 3. The desktop's SSH identity (medium)

`connection.test` and `connection.create` accept any SSH tunnel settings, so a phone can make the desktop authenticate with its agent, its key files or a remembered SSH secret to a bastion and tunnel to any host behind it.
- For a config that comes from the phone: `SshAuth::Password` is allowed (the phone supplies the secret). `Key` and `Agent` are allowed only when the tunnel settings (host, port, user, auth, key_file) equal those of a connection already in that project. Otherwise `bad_value`: "To use a key file or the SSH agent from the phone, the tunnel must match one already used in this project."
- A remembered SSH secret (`ssh::secret`) is never used for a `connection.test`; the phone must send one.
- `session.open` / `connection.test`: an `ssh_secret` from the phone is remembered (`ssh::remember`) only after the connect succeeded, so a wrong one cannot break the desktop's next connect (review item 8b).
- Tests for each rule.

## 4. Leftover keychain entries (low-medium)

`connection.create` assigns an id from the name; a keychain entry left behind by a deleted connection of that id would be sent to whatever host the phone names. When `config.keychain` is on, delete the entries for the new id (`keychain::delete` for the password and `ssh_entry`) before saving the given ones. No test may touch the real keychain: put the delete behind the same seam the code already uses, or test the ordering with an injected store as `project::delete` does.

## 5. Folders in `files.delete` and `files.rename` (low-medium)

A folder skips the `.sql` rule, so `.git` or `src` can be trashed or moved. A folder may be deleted or renamed only if it is not hidden (no component starting with `.`) and holds nothing but `.sql` files and folders that satisfy the same rule (empty folders included). Otherwise `bad_params`. The rename target must not be hidden either. Tests: `.git`, a folder with a `.rs` file, a nested folder with one, an all-`.sql` folder.

## 6. Symlinks already in the project (low)

- `write_atomic` (`lib.rs`) writes `<file>.tmp` through `fs::write`, which follows a symlink planted at that path. Remove a stale tmp, then create it with `create_new(true)`. This is the desktop's writer too: keep its behaviour otherwise, and keep the rename.
- `files::resolve`: after canonicalizing, also refuse a real path inside `<root>/.deadlock` (a symlink `d -> .deadlock`).
- `console.read` / `console.write`: canonicalize the console file's parent and require it to be `<root>/.deadlock/consoles` inside the canonical root.
- Tests for each, with real symlinks in a temp project.

## 7. Unpaired peers blocking pairing (low)

At most 4 sockets that have not authenticated, counted apart from the 16 authenticated ones; a fifth is closed at accept. Test it.

## 8. A session opened during a revoke (low)

`session.open` inserts its session without checking the device still exists; a connect that finishes just after `Server::revoke` leaves an orphan until the reaper. Check the device is still paired under the sessions lock before inserting (keep the documented lock order), and drop the driver otherwise. Test with a revoke between connect and insert if a seam exists; if not, say so.

## 9. Warn about a non-VPN address (GUI)

Settings → Remote: when the address is not loopback, not in `100.64.0.0/10` and not in `fd7a:115c:a1e0::/48`, show under the status line, in the warning style the tab already uses: "This does not look like a VPN address. Without a VPN the phone's traffic, including passwords it sends, is not encrypted." It warns; it does not block. The check is a pure function with a unit test.

## Report

Per item: what changed, the test that covers it, and anything left open. The output of the three commands and of the ignored tests per engine. Say whether item 1's classifier change alters any desktop behaviour beyond `SET sql_mode` now counting as a write, and whether any existing test had to change.
