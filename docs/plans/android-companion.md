# Android companion — phased plan (Milestones 11–14)

A phone app that drives a running desktop Deadlock. The desktop holds every database connection, SSH tunnel, driver and password; the phone is a thin view. Phases continue PLAN.md numbering (last done: 22).

## Decisions

- **The server opens its own sessions.** It calls `driver::connect(config, password)` with the keychain password, the same call the GUI makes. It does not share the GUI's `Arc<dyn Driver>` (held in `shell.rs:115`, `query.rs:146`). A phone transaction can then never touch a desktop tab, and almost nothing moves out of the GPUI crate.
- **Server code lives in `deadlock-core::remote`** (`protocol.rs`, `server.rs`, `pairing.rs`, `views.rs`). The GUI only starts it and shows Settings → Remote.
- **Transport: newline-delimited JSON over TCP**, bound to one address the user types (the Tailscale / NetBird address). No new Rust dependency: `tokio` net and `serde_json` are already in core. The VPN encrypts; the app authenticates.
- **Auth: pairing code → token.** A 6-digit code, single use, 2-minute life, 5 wrong tries close pairing. It is traded for a 32-byte random token. The desktop stores only the token's SHA-256 in `<config dir>/deadlock/devices.json` (a hash of a random 256-bit token cannot be reversed, and the keychain cannot list entries); the phone keeps its token in Android Keystore-backed storage.
- **State lives on the server.** An open table on the phone is a server-side view: `TableRef`, `TableInfo`, loaded rows and an `edit::Pending`. The phone sends "set cell 4/2 to this text"; the server runs `parse_input`, `Pending::set`, `Pending::changes`, `Driver::apply`. No edit, quoting or SQL-building logic is written twice.
- **Cells travel as display text or `null`.** Typed `Value`s stay on the server, so `Value` needs no serde and dates need no wire format. Cells over 200 characters (`edit::INLINE_LIMIT`) are cut and flagged; `table.cell` fetches the whole value in pieces.
- **Autocomplete is a remote call** to `complete::complete` with the server's schema tree. It is not ported to Kotlin.
- **Android: Kotlin, Jetpack Compose, kotlinx.serialization, coroutines, plain sockets.** minSdk 26. Source in `android/` in this repository, so a protocol change and both ends land in one PR.
- **Every change is preview, then apply.** DDL and row changes return their SQL first; the phone shows it and confirms. Production and read-only rules are enforced by the server, never by the phone.

## Protocol shape

One connection, many requests. Every message is one JSON line.

```
→ {"id":7,"method":"query.execute","params":{"session":2,"text":"select 1"}}
← {"id":7,"result":{"result":11,"columns":[…],"rows":[[…]],"more":true}}
→ {"id":8,"method":"query.page","params":{"result":11}}
← {"id":9,"error":{"code":"read_only","message":"…"}}
← {"event":"link","params":{"session":2,"state":"reconnecting"}}
```

First message is `hello {protocol: 1, token}` or `pair {code, device_name}`. Anything else before it closes the socket. Method groups: `projects.*`, `session.*`, `tree.*`, `query.*`, `table.*`, `files.*`, `complete`, `structure.*`, `object.*`, `connection.*`.

## Design

Canvas: https://claude.ai/artifact/Hio5TxVARfPWXCE1t8Lu3H ("Deadlock for Android": 51 screens at 412×915, each in light and dark, plus the `KeyStrip` component and `AppIcon`). The artboard decides looks; the briefs decide behaviour.

Navigation: a bottom bar (Connections, Files, History, Settings) on the root screens; a tab counter in the top bar opens **Open tabs**. A tab is one open work item (a `.sql` file, a table, a console, an object editor) with its own connection, schema and transaction mode, as on the desktop.

| Phase | Artboards |
|---|---|
| 26b | `Projects`, `Connections`, `Settings`, `SettingsEnd`, `Tabs`, `AppIcon` |
| 27b | `Browser`, `ConnectionsSearch`, `TableData` |
| 28b | `TableRecord`, `TableChanges` |
| 29b | `Main`, `MainSchema`, `MainConfirm`, `Console`, `Redis`, `Files`, `FilesMenu`, `FilesRename`, `FilesEmpty`, `History`, `HistoryDetail` |
| 30b | `KeyStrip` |
| 31b | `TableStructure`, `StructureKeys`, `Column`, `ColumnConfirm`, `ForeignKey`, `NewTable`, `BrowserMenu`, `BrowserDrop`, `BrowserRename` |
| 32b | `Trigger` and its four states, `Routine`, `Package`, `ReadOnly`, `FnForm`, `EventForm`, `SequenceForm`, `ViewForm`, `OraTrigger`, `OraFunction`, `OraSequence`, `Synonym`, `MatView`, `ObjectType` |
| 33b | `NewConnection`, `NewConnectionEnd` |
| 34 | `Shortcuts` |

**The design adds to the scope** (all now in): query history with filters and search (`history.page`, `history.clear`, Phase 29a); Format SQL (`format`, 29a; `sqlformat` moves from the GUI crate into core); file rename, delete and folders (29a); search across connected databases (`tree.search` over `schema::Tree::search`, 27a); Copy CREATE statement (`Driver::definition`, 27a); Oracle packages, materialized views and object types (32). Phone-only state, never sent to the desktop: the open-tabs list, theme, editor size, wrap, results place, rows per page, NULL text, shortcuts. The three Safety settings are the desktop's own, because the desktop enforces them: the server reads them from `settings.toml` (`settings.get`, 29a); changing them from the phone (`settings.set`) comes with Phase 33a, which builds the server → GUI event it needs.

Phase 29a is split: **29a-1** queries, transactions, confirmations, schema switch; **29a-2** files, history, format, `settings.get`.

**Settled 2026-11-27 (user):** the pairing screen, the unreachable state and the smaller missing screens below are designed by Claude and added to the canvas; `Projects` drops "Open folder" and lists the desktop's recent projects; the password switch refers to the desktop's keychain; the open-tabs list lives on the phone only.

**The design is drawn as a standalone app.** These artboards need a new screen or a wording change before their phase:

| Gap | Needed by |
|---|---|
| **Pairing screen** (desktop address, port, code) and a **desktop unreachable / reconnecting** state | 26b |
| `Projects`: "Open folder" cannot browse the phone. Show the desktop's recent projects only, or add a folder picker over the desktop's disk | 26b |
| **Password prompt** for a connection with no saved password | 26b |
| **Large cell / JSON viewer** | 27b |
| **Stop button and running state**; the **Tx mode picker** | 29b |
| Autocomplete: only the chip row in `KeyStrip` is drawn (accepted as the design unless a list is added) | 30b |
| **Add index** and **Add check** forms | 31b |
| **New view / procedure / function / event** forms, the **Source** tabs | 32b |
| `NewConnection`: "Keep the password on this device… Android keystore" → the desktop's keychain. Oracle (service name / SID), Redis (database) and SSH tunnel fields | 33b |

## Design gaps to close

1. **Resolved 2026-11-27:** the phone screens have artboards (see Design above). The table there lists what is still missing.
2. **The confirmation prompts live in the GPUI crate** (`concerns()` in `query.rs`: dangerous statements, writes on production, implicit commits). Read-only itself is safe: the drivers refuse writes in core. Phase 29a moves `concerns()` into core; the server answers `confirm` with its text and the phone sends the call again with `confirmed: true`.
3. **Two editors, one file.** Console text is `.deadlock/consoles/<id>.sql`; the desktop may hold the same file open. Phase 29 settles it: a save carries the modified time it loaded, and the server refuses a stale save. Check whether desktop editor tabs reload a file changed on disk (the Files panel watches with `notify`, tabs are not verified).
4. **The desktop does not know the phone changed `project.toml`.** Phase 33 adds a server → GUI event so an open project window reloads its connection list.
5. **Redis.** The console works through `Driver::execute` from Phase 29. The key browser is out of scope.

## Running order and subagents

Every phase from 26 on has a server half (**a**, Rust, no phone design needed) and an Android half (**b**, needs the artboards). The **a** halves run back to back now, each tested by a Rust client in `tests/remote.rs`. The **b** halves start when the app design is reviewed. Each half gets its own brief in `docs/plans/`, written when the half before it has landed.

Implementers are Opus; Sonnet takes the light halves. Effort follows difficulty.

| Phase | Half | Work | Model | Effort |
|---|---|---|---|---|
| 24 | — | Protocol, pairing, server | Opus | high |
| 25 | — | Sessions, core gate, Settings → Remote | Opus | high |
| 26 | a | Gradle project, socket client, protocol classes, golden tests | Sonnet | medium |
| 26 | b | Pair, projects, connections screens | Opus | medium |
| 27 | a / b | Tree and table views / grid and record view | Opus / Opus | high / high |
| 28 | a / b | Row edit calls / editing in the record view | Opus / Opus | medium / medium |
| 29 | a / b | Query, transactions, files / console screens | Opus / Opus | high / medium |
| 30 | a / b | `complete` call / suggestion strip, highlighting | Sonnet / Opus | medium / high |
| 31 | a / b | Structure calls / structure forms | Opus / Opus | medium / high |
| 32 | a / b | Object calls / object screens | Sonnet / Opus | medium / medium |
| 33 | a / b | Connection calls, GUI reload / connection form | Opus / Sonnet | medium / medium |
| 34 | — | Hardening, release, docs | Opus (docs: Sonnet) | medium |

Phase 23 changed: its desktop half is Phase 24 itself. Its phone half (rows on a real phone over the VPN) is the first device run of Phase 26a and still gates the grid work.

## Milestone 11 — Remote foundation (desktop)

### Phase 23 — Spike (S)
Prove the path before designing it. A throwaway listener with one hard-coded token and one method, `execute`; a throwaway Compose screen that prints rows. Run it phone → Tailscale → desktop → MySQL.
**Done when:** `select * from` a 10 000-row table pages on a real phone over mobile data, and a go / no-go on NDJSON over TCP is written in PLAN.md.

### Phase 24 — Protocol and server skeleton (M)
`remote::protocol`: request, response and event enums with serde. `remote::server`: accept loop on the core `Runtime`, one task per socket, request ids, per-request cancel, 1 MB line limit. Wire structs are written for the protocol (cell text, column name and type); core types that already derive serde (`ConnectionConfig`, `ObjectNode`) are reused as they are.
Golden files: Rust tests write one JSON file per message into `crates/deadlock-core/tests/fixtures/remote/`; Kotlin tests in Phase 26 parse the same files. This is the check that keeps the two ends in step.
**Done when:** round-trip tests pass for every message and a test client gets an error for an unknown method.

### Phase 25 — Pairing, sessions, Settings → Remote (M)
- Pairing moved to Phase 24 (done there).
- Settings → Remote: on/off, listen address, port, "Pair a device" (shows the code), paired devices with Revoke. Bind failures show in the tab and retry (the VPN interface may come up after the app).
- `projects.connections`, `session.open`, `session.list`, `session.close`, the `link` event. Each session wraps `connect`; `heal.rs` already reconnects. A session belongs to a device, not a socket, so it survives the phone changing networks.
- Session reaper: the sessions of a device that has been gone 60 s are closed, which rolls back their transactions.
**Done when:** a test client pairs, lists projects, opens a MySQL session and is refused with a revoked token; killing the client mid-transaction releases its locks within 60 s.

## Milestone 12 — Browse and view (Android)

### Phase 26 — App shell (M)
`android/` Gradle project. Screens: pair (address, port, code), projects, connections, session status. Reconnect with backoff; the `link` event shows Reconnecting / Lost. Kotlin protocol classes with the golden-file tests.
**Done when:** a fresh install pairs, survives the phone switching Wi-Fi → mobile data, and shows a connected session.

### Phase 27 — Object tree and data grid (L)
- `tree.children` over `Driver::children`, with the desktop's hidden schemas. Search inside loaded nodes.
- `table.open` builds the query with `edit::select_sql` / `page_sql` (sort, filter, own page size of 100); `table.page`, `table.count`, `cell`.
- Grid: rows in a lazy list, one shared horizontal scroll, sticky header, tap a header to sort. Tap a row for the record view.
**Done when:** a 1 M-row table scrolls without loading more than the pages shown, sort and filter work on MySQL, MariaDB and Oracle, and a 5 MB text cell opens.

### Phase 28 — Row editing (M)
`table.set`, `table.add`, `table.delete`, `table.revert`, `table.undo`, `table.preview` (the SQL from `Pending::changes`), `table.apply` (`Driver::apply`). Editing happens in the record view; NULL and DEFAULT are explicit buttons. Tables without a usable key show `TableInfo::read_only_reason`.
**Done when:** update, insert and delete on all three SQL engines, a failed apply keeps the pending edits, and a read-only connection refuses with the desktop's message.

## Milestone 13 — Write SQL (Android)

### Phase 29 — Console and query files (M)
- `query.execute` (splits with `split`, classifies, gates, records to `History`), `query.page`, `query.cancel`, multiple result sets through `next_result`, Messages output.
- Transactions: Auto / Manual switch, Commit, Rollback (`set_auto_commit`, `end_transaction`).
- `files.console` load and save per connection; `files.list`, `files.load`, `files.save`, `files.create` for `.sql` files in the project folder. Every path is resolved and must stay inside the project root.
- Stale-save check (gap 3).
**Done when:** the desktop console text opens on the phone, a statement at the cursor runs, a long statement cancels, and a path with `..` is refused.

### Phase 30 — Autocomplete and highlighting (M)
`complete {session, text, offset}` → `Completion` (replace range, items, missing schemas). The server keeps the schema tree per session and loads a missing schema on request. Phone: suggestion strip above the keyboard, 150 ms debounce, a stale answer is dropped by request id. Highlighting from `complete::keywords` / `functions`, fetched once per engine.
**Done when:** `select * from ord` offers tables, `o.` offers the alias's columns, and typing stays smooth on mobile data.

## Milestone 14 — Manage (Android)

### Phase 31 — Table structure and actions (L)
`structure.get` (`Driver::structure`). Actions go through the existing builders in `structure.rs`: add / modify / drop column, add / drop index, foreign key, check, rename, truncate, drop, create table. Each is `structure.preview(action)` → SQL → `structure.apply`. Forms take their lists from `column_types`, `table_engines`, `collations`.
**Done when:** the Phase 18 done-when table (5 columns, composite key, default, comments) is built from the phone on all three engines.

### Phase 32 — Views, routines, triggers, events, sequences, synonyms (M)
`object.get` (`Driver::object`), `object.template`, `object.plan` (`objects::plan`, `drop_plan`, `rename_plan`, `recompile_plan`), `object.apply` (`apply_object`, with the desktop's backup file). The source editor is the Phase 29 editor.
**Done when:** a view and a procedure are created, edited, renamed and dropped on MySQL and Oracle, and a failed compile shows `ObjectError` at its line.

### Phase 33 — Connections (M)
`connection.test`, `connection.save`, `connection.delete` over `ConnectionConfig`, `new_id`, `Password::save`, `Project::save_config`. The password goes phone → desktop keychain and is never sent back. SSH tunnel: password and agent auth; a key is a path on the desktop, typed. Server → GUI event reloads the open project (gap 4).
**Done when:** a connection made on the phone appears in the open desktop window without a restart and connects from both.

### Phase 34 — Hardening and release (M)
Biometric lock on app open. Token rotation on each `hello`. A signed APK attached to the GitHub release. README and SECURITY.md sections. Click-through of every earlier done-when on a real phone.

## Progress

| Phase | State (2026-11-27) |
|---|---|
| 24 | Done: protocol, pairing, server |
| 25 | Done: sessions, Settings → Remote. The Settings UI has not been clicked through |
| 26a | Done: `android/` project and protocol client, 54 golden files mapped |
| 27a | Done on MySQL and MariaDB: `tree.*`, `table.open/query/rows/count/cell/close` |
| 28a | Done on MySQL and MariaDB: `table.set/add/delete/revert/undo/discard/preview/apply` |
| 29a | Done on MySQL and MariaDB: `query.*`, `tx.*`, `session.use`, confirmations in core (29a-1); `files.*`, `console.*`, `history.*`, `format`, `settings.get` (29a-2) |
| 30a | Done on MySQL and MariaDB: `complete`, `complete.refresh`, `words` |
| 31a | Done on MySQL and MariaDB: `structure.get/lists/preview/apply` |
| 32a | Done on MySQL and MariaDB: `object.kinds/get/template/plan/apply` |
| 33a | Done: `connection.defaults/test/create`, `settings.set`, the desktop reloads its window and settings. The reload has not been clicked through |
| Security | Reviewed independently, 9 findings fixed (`remote-security-fixes.md`): read-only bypass through `sql_mode`, calls in flight, the desktop's SSH identity, leftover keychain entries, folder delete and rename, symlinks, unpaired peers, revoke race, the non-VPN address warning |
| Design | The missing screens were added to the canvas (pairing, offline, password prompt, running / Stop, Tx picker, messages, cell viewer, index and check forms, new-object states, source tab, Oracle / Redis / SSH connection fields). Not reviewed by the user yet |
| 26b | Done: theme, components, navigation, pairing, offline, projects, connections, settings, tabs |
| 27b | Done: object browser, search, table tabs, data grid, cell viewer |
| 28b | Done: record sheet, pending changes, submit, commit / roll back |
| 29b | Done: editor, runs, results, transactions, console, Redis console, files, history, format, safety settings |
| 30b | Done: suggestion strip, engine-aware highlighter, undo |
| 31b | Done: Structure tab, column / index / foreign key / check forms, New table, rename / truncate / drop |
| 32b | Done: object editors for every kind, new / rename / drop, step results |
| 33b | Done: New connection form |
| 34 | Done: app lock, keyboard shortcuts, robustness pass, unsigned release build (3.4 MB), README and SECURITY sections |

**Every phase is built.** 451 Rust tests and 155 Android tests pass; 196 engine tests are ignored without the docker stack (the MySQL and MariaDB ones pass with it).

The Android screens have only been seen through JVM screenshot tests (`android/app/build/outputs/roborazzi/`, about 150 states in light and dark): there is no emulator on the build machine. Phase 34's report lists what to try on a real phone first: the R8 release build, the app lock on Android 8 to 11+, a real VPN, a hardware keyboard, large inputs.

Still open: switching a query tab's connection or the project closes a session with an open transaction without asking; the screen stack is not restored after process death (tabs, drafts and settings are); `androidx.biometric` is an alpha (1.4.0-alpha05).

Not run anywhere yet: Oracle and Redis through the remote calls, a real phone, a real VPN address.

## Out of scope

Diagrams, import and export, explain plans, server config, the Sessions screen, search inside table data, the Redis key browser, access without a VPN (the embedded `russh` server is the later answer), iOS.

## Risks

- **The grid on a phone** is the largest unknown. Phase 23 touches it first for that reason.
- **Guards that only exist in the GUI.** Gap 2 covers the known one; each Android phase checks its desktop screen for confirmations the server does not have yet.
- **A lost phone** holds a token with write access to production. Phase 25 has Revoke; Phase 34 adds the lock. Until 34 the app is for test databases.
- **The desktop must be running and awake.** There is no headless mode in this plan.
