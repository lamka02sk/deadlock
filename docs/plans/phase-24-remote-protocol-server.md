# Phase 24 — Remote protocol, pairing and server (M)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 24" plus the pairing part of Phase 25. Do not widen it: no database sessions, no GUI, no settings. Read that file's Decisions and Protocol shape first.
Before writing Rust, load `.claude/skills/rust-skills/SKILL.md` and follow it.
Everything is in `deadlock-core`. Keep GPUI types out. Do not commit; do not edit `PLAN.md` or `docs/`.

## 1. Goal and done-when

A TCP server inside `deadlock-core` that a phone will later talk to. This phase gives it the envelope, pairing, token auth and one real method, proven by an in-process Rust client.

**Done when:** `cargo fmt --all --check`, `cargo clippy --workspace --all-targets -- -D warnings` and `cargo test -p deadlock-core` pass, the tests in section 5 exist, and `Cargo.lock` has gained no package.

## 2. Wire format

One JSON object per line, UTF-8, `\n` terminated, at most 1 MiB (`MAX_LINE`).

```
client → {"id":1,"method":"pair","params":{"code":"483920","device":"Pixel 9"}}
server → {"id":1,"result":{"protocol":1,"token":"<64 hex>","device_id":"<16 hex>"}}
server → {"id":2,"error":{"code":"unknown_method","message":"no method foo.bar"}}
server → {"event":"…","params":{…}}          // no event exists yet; define the envelope only
```

`id` is a `u64` chosen by the client; answers may arrive out of order. `params` may be absent for methods without arguments.

| Method | Params | Result |
|---|---|---|
| `pair` | `code`, `device` | `protocol`, `token`, `device_id` |
| `hello` | `protocol`, `token` | `protocol`, `server` (`"Deadlock <CARGO_PKG_VERSION>"`) |
| `ping` | — | `{}` |
| `projects.list` | — | `projects: [{path, name, color?}]` from `recent::RecentProjects` (`label()` for the name) |

Error codes (snake_case strings): `bad_request`, `unauthorized`, `pairing_closed`, `bad_code`, `protocol`, `unknown_method`, `bad_params`, `internal`.

Rules:
- A socket starts unauthenticated. Only `pair` and `hello` are accepted; anything else answers `unauthorized` and closes. It has 10 s to authenticate, then it is closed.
- `hello` with an unknown token: `unauthorized`, close. With `protocol` ≠ 1: `protocol`, close.
- `pair` with no pairing open or an expired code: `pairing_closed`. Wrong code: `bad_code`; the socket stays open so the user can retype. A successful `pair` authenticates the socket.
- A line that is not JSON, has no numeric `id`, or is over `MAX_LINE`: answer `bad_request` without an id where possible, then close.
- A well-formed envelope with an unknown method or wrong params answers `unknown_method` / `bad_params` and keeps the socket.
- Parse in two steps (`id`, `method`, raw `params`, then the typed call) so those two errors can carry the id.

## 3. Files

### `crates/deadlock-core/src/remote/protocol.rs`
`PROTOCOL: u32 = 1`, `MAX_LINE`. Typed requests (one enum, variants renamed to the method strings), result structs, `RemoteError { code: ErrorCode, message: String }`, the response and event envelopes. All `Serialize + Deserialize` (the Kotlin side and the tests need both directions). `#[serde(deny_unknown_fields)]` on params.

### `crates/deadlock-core/src/remote/pairing.rs`
- `Pairing`: a pure state machine, time passed in (`Instant` arguments), so expiry is unit-tested without sleeping. `open(now) -> String` (6 digits, uniform, from the OS random source), `try_code(code, now) -> Result<(), ErrorCode>`. 120 s life, 5 tries, single use; the fifth wrong try closes it.
- `Device { id, name, token_sha256, paired_at }` (`paired_at`: Unix seconds) and `Devices`: `load(path)` (a missing file is an empty list), `add(name) -> (Device, token)`, `verify(token) -> Option<&Device>`, `revoke(id) -> bool`, saved through the crate's `write_json`. Token: 32 random bytes as hex; only its SHA-256 (hex) is stored. Device id: 8 random bytes as hex.
- The device name comes from the phone and is shown in Settings later: trim it, drop control characters, cut to 64 characters, and refuse an empty result with `bad_params`.
- Crates: `sha2` and `getrandom` in versions that are already in `Cargo.lock`. Format hex by hand.

### `crates/deadlock-core/src/remote/server.rs`
```rust
pub struct Config {
    pub address: IpAddr,   // unspecified (0.0.0.0, ::) is refused: the server binds one chosen address
    pub port: u16,         // 0 picks a free port (tests)
    pub devices: PathBuf,  // devices.json
    pub recent: PathBuf,   // RecentProjects file
}
pub struct Server { … }    // dropping it stops the listener and closes every socket
impl Server {
    pub async fn start(config: Config) -> io::Result<Self>;
    pub fn local_addr(&self) -> SocketAddr;
    pub fn begin_pairing(&self) -> String;          // opens pairing, returns the code
    pub fn devices(&self) -> Vec<Device>;
    pub fn revoke(&self, id: &str) -> crate::Result<bool>;  // also closes that device's live sockets
}
```
- The GUI calls the non-async methods from its own thread, outside tokio: they must not need a runtime context (shared state behind `std::sync::Mutex`).
- Per socket: a reader loop, and one writer task fed by a bounded channel, so answers and (later) events never interleave inside a line. Each authenticated request runs in its own spawned task; a slow one must not hold up the next. Closing the socket aborts its tasks.
- Dispatch is one `match` over the typed request with a shared state argument. Later phases add arms and state fields; build no plugin or trait layer for them.
- At most 16 live sockets; the 17th is closed at accept.
- `remote/mod.rs` re-exports the public names; `lib.rs` gains `pub mod remote;`.

## 4. Not in this phase

Sessions, queries, `cancel`, events, the Settings tab, starting the server from the app, TLS. Do not add options or hooks for them.

## 5. Tests

`crates/deadlock-core/tests/remote.rs`, in-process over `127.0.0.1:0`, no docker:
1. Pair with the right code, then `projects.list` returns the entries of a temp recent file.
2. Reconnect with the token through `hello`; a wrong token is refused and the socket closes.
3. Five wrong codes close pairing; the right code is then `pairing_closed`.
4. `ping` before auth: `unauthorized`, socket closed.
5. Unknown method and bad params keep the socket; the next request still answers.
6. Two requests written in one packet both answer.
7. A line over 1 MiB closes the socket.
8. `revoke` closes the device's live socket and its token no longer authenticates; `devices.json` survives a server restart.
9. `Server::start` on `0.0.0.0` fails.

Unit tests in `pairing.rs`: expiry at 120 s, single use, name cleaning.

Golden files in `crates/deadlock-core/tests/fixtures/remote/`: one pretty-printed JSON file per message (`pair.request.json`, `pair.result.json`, `hello.request.json`, `hello.result.json`, `ping.request.json`, `projects.list.request.json`, `projects.list.result.json`, `error.json`). A test builds each message in Rust, compares it to the file as a `serde_json::Value`, and parses every request file back into the typed request. `DEADLOCK_BLESS=1` rewrites the files. The Kotlin client will parse the same files.

## 6. Report

Say what was built, every place the code departs from this brief and why, the output of the three commands, and anything the next phase (sessions) should know about the server's shape.
