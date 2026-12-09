# Phase 33a — New connections and shared settings (M, server half + GUI)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 33", half **a**: creating a connection from the phone, changing the desktop's safety settings from the phone, and telling the running desktop app about both. No Android code.
Starts from finished Phases 24–32a (`deadlock_core::remote`; the GUI starts the server in `crates/deadlock/src/remote.rs`).
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Touches `crates/deadlock-core` and `crates/deadlock`. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

A connection made on the phone is tested from the desktop, saved in the project's `project.toml` with its password in the desktop's keychain, and appears in an open desktop window without a restart. The three safety settings can be changed from the phone and the desktop follows at once.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test --workspace` pass, and the ignored tests in section 5 pass on MySQL 8.4.

## 2. Methods

| Method | Params | Result |
|---|---|---|
| `connection.defaults` | `engine` | `ConnectionConfig` |
| `connection.test` | `project`, `config`, `password?`, `ssh_secret?` | `elapsed_ms`, `server_version` |
| `connection.create` | `project`, `config`, `password?`, `ssh_secret?` | `Connection` (the wire struct `projects.connections` lists) |
| `settings.set` | `tx_manual?`, `ask_dangerous?`, `keep_history?` | as `settings.get` |

- **`config`** is `connection::ConnectionConfig` as it is (it already has serde: the `project.toml` form). The phone sends `id` empty; the server assigns it.
- **`connection.defaults`** is `ConnectionConfig::new(engine)`: the form's starting values (port, encryption, …), so the phone hard-codes none.
- **`connection.test`** connects with `driver::connect` exactly as `session.open` gathers its secrets (given password, else nothing: a test never reads the keychain), measures the time, reads `server_version`, and drops the driver. Failure is `connect_failed` with the error's text. It stores nothing. The SSH secret given for a test is remembered as `session.open` does.
- **`connection.create`**: validate as the desktop's form does (read `crates/deadlock/src/connection_form.rs`: required fields, name rules, port; mirror its messages; `bad_value` on failure). `project` must be in the recent list. The id comes from `connection::new_id(name, existing)`. Append to the project's connections and `Project::save_config`. When `config.keychain` is true and a password is given, `keychain::save` it (and the SSH secret under `keychain::ssh_entry`); a keychain failure removes nothing but is reported in the result as `warning: string` (add the field) in the desktop's words. A password is never written to `project.toml` and never sent back.
- It does not connect. The phone calls `session.open` next.
- **`settings.set`** loads `settings.toml`, changes the given fields (`tx_manual` ↔ `TxDefault`), saves with `Settings::save`, and answers the new values.

## 3. Telling the desktop app

- `remote::Server` gains a way for its owner to hear about changes made by phones: `pub enum Notice { ProjectChanged(PathBuf), SettingsChanged }` and `Server::notices()` giving a receiver the GUI can await from its own executor (a tokio unbounded channel is fine: its receiver needs no tokio context). `connection.create` sends `ProjectChanged(root)` after saving; `settings.set` sends `SettingsChanged`.
- **GUI (`crates/deadlock/src/remote.rs`)** reads the notices for as long as the server runs:
  - `ProjectChanged(root)`: if a window has that project open (the registry in `app.rs` maps project path → window), its `Shell` reloads the connection list from disk: new connections appear in the sidebar and in Settings → Connections; connected sessions, open tabs and the tree state of existing connections are untouched. Add the smallest `Shell` method that does this (read how `Shell` holds `project` and builds the sidebar, and how the connection form's `Saved` path adds a connection). If the in-memory project has unsaved differences, the file wins only for the connection list.
  - `SettingsChanged`: the settings global reloads from `settings.toml` and applies as `settings::update` does (every window follows), without writing the file back.
- A notice for a project with no open window is ignored: the file is already right.

## 4. Rules

- The keychain blocks: `spawn_blocking`. File work too.
- Add the methods to `Request` and `Request::METHODS`; golden files for every request and result.
- Core code in `remote/connections.rs`; `settings.set` next to `settings.get`.
- No change to how the desktop's own connection form works.

## 5. Tests

No docker, in `tests/remote.rs` on temp files:
1. `connection.defaults` for each engine has that engine's default port.
2. `connection.create` with `keychain = false` writes the connection into the temp project's `project.toml` (read it back through `Project::open`), assigns a fresh id, answers the wire `Connection`, and `Server::notices()` yields `ProjectChanged` with the root. A second one with the same name gets a different id.
3. Validation: an empty name and an empty host are `bad_value`; a project outside the recent list is `not_found`.
4. `connection.test` against a closed port is `connect_failed` and writes nothing.
5. `settings.set { ask_dangerous: false }` changes only that key in the temp settings file, answers the three values, and yields `SettingsChanged`.

Ignored, on MySQL (3306): `connection.test` answers a server version starting with `MySQL` and a time; `connection.create` then `session.open` with the password connects.

GUI: `cargo test --workspace` stays green; add a unit test for whatever pure function merges the reloaded connection list, if you extract one. The reload itself cannot be clicked through here: say so, and say what the user should try.

## 6. Report

What was built (files, wire shapes), how the GUI reload works and what it leaves alone, departures and why, the output of the commands and of the ignored test, and what the Android New connection form should know (which `ConnectionConfig` fields each engine uses, validation messages).
