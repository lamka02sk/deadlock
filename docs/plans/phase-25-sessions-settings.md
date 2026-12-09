# Phase 25 — Sessions and Settings → Remote (M)

Brief for two implementers, one per part, run in order. Scope is `docs/plans/android-companion.md` "Phase 25". Starts from finished Phase 24: `deadlock_core::remote` with `Server`, `Config`, `Devices`, `Pairing`, `Request`, `Request::METHODS`, `Shared`, `call()`.
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Do not commit; do not edit `PLAN.md` or `docs/`.

## Part A — Sessions (core only)

Touches `crates/deadlock-core` only.

### A1. Goal and done-when

A paired phone lists a project's connections and opens database sessions on the desktop. A session belongs to the **device**, not the socket: it survives the phone changing networks and is closed when the device stays away.

**Done when:** the three checks pass (`cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test -p deadlock-core`), and the ignored tests in A5 pass against `docker compose up -d --wait mysql`.

### A2. Methods

| Method | Params | Result |
|---|---|---|
| `projects.connections` | `project` | `connections: [Connection]` |
| `session.open` | `project`, `connection`, `password?`, `ssh_secret?` | `Session` |
| `session.list` | — | `sessions: [Session]` (this device's) |
| `session.close` | `session` | `{}` |

- `Connection { id, name, engine, address, environment, color?, read_only, keychain, ssh_tunnel }`. `address` is `ConnectionConfig::address()`. It is a wire struct, not the whole `ConnectionConfig`: SSH settings and hidden schemas stay on the desktop.
- `Session { session: u64, project, connection, name, engine, server_version, read_only, environment, capabilities }`. `capabilities` mirrors `driver::Capabilities` (give that struct serde derives).
- `Engine` and `Environment` already derive serde; use their existing wire form.

Event, sent to every live socket of the session's device when `Driver::link()` changes:
`{"event":"link","params":{"session":2,"state":"up"|"reconnecting"|"lost","message":"…"}}` (`message` only for `lost`).

New error codes: `not_found` (project or connection), `password_required`, `ssh_secret_required`, `connect_failed` (the driver's message), `no_session`, `too_many_sessions`.

### A3. Rules

- **`project` must be the path of an entry in the recent-projects file.** Anything else is `not_found`; the phone must not make the desktop open an arbitrary folder. Then `Project::open`.
- **Password:** `params.password` if given (used once, never stored); else the keychain (`connection::keychain::load`) when `config.keychain`; else `password_required`. Keychain calls block: run them with `spawn_blocking`.
- **SSH secret** follows `Shell::connect` in `crates/deadlock/src/shell.rs:686` (read it; do not change it): needed when `ssh_tunnel`, `auth != Agent` and `ssh::secret(cfg)` is none. `params.ssh_secret`, else keychain entry `keychain::ssh_entry(id)`, then `ssh::remember`; otherwise `ssh_secret_required`.
- **Connect** with `driver::connect(&config, &password)`. A failure is `connect_failed` with the error's text.
- **Ownership:** every session call checks that the session belongs to the calling device, else `no_session`. `call()` must receive the device id.
- **Limit:** 8 sessions per device, then `too_many_sessions`.
- **Away:** when a device's last live socket closes, its sessions start a grace period (`Config::session_grace`, 60 s in the app). A socket from that device authenticating again ends the grace period. A reaper task closes the sessions of devices away longer than the grace period.
- **Closing a session** means dropping its driver. Check in the drivers that dropping the last `Arc<dyn Driver>` closes the server connection (the GUI's disconnect relies on it); an open transaction then rolls back on the server. If a driver does not close on drop, say so in the report instead of working around it.
- `Server::revoke` also closes the device's sessions. Dropping the `Server` closes all of them.
- State lives in `Shared` (`sessions`), the code in a new `remote/sessions.rs`. `std::sync::Mutex` only, never held across an `.await`; clone the `Arc<dyn Driver>` out of the lock before using it. Keep the lock order documented on `Shared`.
- Events need each live socket's writer: keep the socket's `mpsc::Sender` in `Shared.sockets` and add an event helper next to `send()`.
- Add the four methods to `Request` and `Request::METHODS`, and a unit test that fails when the two lists differ.

### A4. Not in this part

Queries, the object tree, the GUI, settings. `Config` gains only `session_grace: Duration`.

### A5. Tests

In `tests/remote.rs`, no docker:
1. `projects.connections` lists a temp project's connections; a path outside the recent file is `not_found`.
2. `session.open` without a password on a connection with `keychain = false` is `password_required`.
3. `session.open` against a closed port is `connect_failed`.
4. `session.close` on an unknown id is `no_session`.

Ignored (`#[ignore = "needs docker compose"]`, MySQL on `127.0.0.1:3306`; copy the config from `tests/engines.rs`):
5. Open with `password`, `session.list` shows it, a second socket of the same device sees it too, another device gets `no_session` when it closes it.
6. With `session_grace` of 1 s: open a session, start a transaction through a test-only route if one is needed, drop the socket, and after 2 s the MySQL connection is gone (`information_schema.processlist` from a second driver).
7. Reconnecting inside the grace period keeps the session.

Golden files for the four methods and the `link` event, like Phase 24.

Stop the stack with `docker compose down` when done.

### A6. Report

What was built, departures from the brief and why, the output of the three commands and of the ignored tests, whether every driver closes on drop, and what Part B and the query phase should know.

## Part B — Settings → Remote and starting the server (GUI)

Starts from finished Part A. Touches `crates/deadlock` and `crates/deadlock-core/src/settings.rs`, plus small additions in `remote/` if a getter is missing.

### B1. Goal and done-when

The user turns phone access on in Settings, sees whether the server is listening, pairs a phone and revokes one.

**Done when:** the three checks pass (`cargo test --workspace` in place of the core-only test run), and with the app running a raw socket (`nc <address> <port>`) can `pair` with the code shown and `ping`.

### B2. Changes

- **`settings.rs` (core):** `Settings` gains `remote: Remote { enabled: bool, address: String, port: u16 }`, `#[serde(default)]`, default off, empty address, port `47600`. `Devices::default_file()` → `<config dir>/deadlock/devices.json`, next to `Settings::default_file()`.
- **App state (`crates/deadlock/src/remote.rs`, new):** a global holding the running `Server` (if any) and a status: `Off`, `Listening(SocketAddr)`, `Failed(String)`. `remote::apply(cx)` runs at startup after settings load and whenever `settings.remote` changes: it drops the old server and, when enabled, starts a new one on the `Db` runtime (`Runtime::spawn(Server::start(config))`) with `session_grace` 60 s and the real recent and devices files. An address that does not parse as an IP, or a failed bind, sets `Failed`; while enabled and failed, try again every 10 s (the VPN interface may come up after the app).
- **Settings tab (`settings_tab.rs`):** a new `Section::Remote`, labelled "Remote", built from the existing helpers (`fieldset`, `row`, `labeled`, `checkbox`, `small_button`, the existing input pattern). No artboard exists; match the look of the General section exactly and invent no new component.
  - Fieldset **Phone access**: checkbox "Let paired phones connect"; Address input, placeholder `VPN address, e.g. 100.64.0.5`; Port input; a status line (`Listening on 100.64.0.5:47600`, `Off`, or the error in the danger colour); a note: "Phones reach this computer through your VPN (Tailscale, NetBird). The address must be this computer's address on it."
  - **Pair a device** button, enabled while listening: calls `Server::begin_pairing` and shows the six digits in the mono font with "Type this code on the phone. It works once, for 2 minutes." Hide the code when a device is added or after 120 s.
  - Fieldset **Paired devices**: name, paired date, **Revoke** (ask first with `crate::dialog::ask`, as other destructive actions do). Empty state: "No phone is paired." Refresh the list while the section is shown and pairing is open (a 2 s timer is enough).
- Address and port are applied when the input loses focus or on Enter, not per keystroke.

### B3. Not in this part

QR codes, address discovery, TLS, a tray or toolbar indicator.

### B4. Report

What was built, departures and why, the output of the three commands, and whether the running-app check was done (say plainly if no display was available and it was not).
