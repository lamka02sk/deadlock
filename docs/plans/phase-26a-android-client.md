# Phase 26a — Android project and protocol client (M)

Brief for the implementer. Scope is `docs/plans/android-companion.md` "Phase 26", half **a**: the Gradle project and the code that talks to the desktop. No screens. Read that file's Decisions and Protocol shape, and `docs/plans/phase-24-remote-protocol-server.md` section 2 (the wire format you implement the other end of).
Everything goes in a new top-level `android/` folder. Do not touch the Rust crates, `PLAN.md` or `docs/`. Do not commit.

## 1. Goal and done-when

An Android app that builds, with a tested client for the desktop's remote protocol. Later phases add screens on top of it.

**Done when:** from `android/`, `./gradlew test` and `./gradlew assembleDebug` pass.

## 2. Project

- Kotlin, Jetpack Compose (Material 3 as the base; the real look comes with the screens), kotlinx.serialization, kotlinx.coroutines. No other libraries: no DI framework, no network library, no navigation library yet.
- Gradle Kotlin DSL with a version catalog (`gradle/libs.versions.toml`) and the Gradle wrapper checked in. One module, `app`.
- `applicationId` and namespace `io.github.lamka02sk.deadlock`. minSdk 26, compile and target SDK 36 (installed under `$ANDROID_HOME`, `/home/lamka02sk/Android/Sdk`; JDK 21 is on the PATH). Use current stable versions of AGP, Kotlin and the Compose BOM that work together; write the versions you chose in the report.
- `android/.gitignore` for build output, `.gradle/`, `local.properties`.
- `MainActivity` shows one empty Compose screen with the text "Deadlock", so the APK builds and starts. No theme work.
- `INTERNET` permission in the manifest. Plain TCP to a VPN address is not HTTP cleartext, so no network security config is needed; do not add one.

## 3. `remote` package

### `Protocol.kt`
`@Serializable` classes for every message in `crates/deadlock-core/tests/fixtures/remote/` as it is when you start. Names follow the Rust types in `crates/deadlock-core/src/remote/protocol.rs`. Error codes are an enum with an `Unknown` fallback, so a newer desktop does not crash an older app. One `Json` instance: `ignoreUnknownKeys = true`, `explicitNulls = false`, `encodeDefaults = false`.
A method without params must be sent with **no** `params` key (the desktop refuses `"params":{}`).

### `RemoteClient.kt`
A coroutine client over one `java.net.Socket`:
- `suspend fun pair(host, port, code, deviceName): PairResult` and `suspend fun connect(host, port, token): HelloResult`. Each opens a new socket (the desktop gives an unauthenticated socket 10 s, so a pairing retry reconnects). Connect timeout 5 s.
- `suspend fun <R> call(request): R`: assigns the id, writes one line, suspends until the answer with that id arrives. Answers may come out of order. An error answer throws `RemoteException(code, message)`. A call still unanswered when the socket closes throws `Disconnected`. Cancelling the coroutine forgets the pending id.
- One reader coroutine; writes go through a `Mutex` so lines never interleave. A line over 1 MiB closes the socket.
- `val events: SharedFlow<Event>` for server events (`{"event":…,"params":…}`).
- `val state: StateFlow<State>`: `Disconnected`, `Connecting`, `Connected(server)`, `Failed(reason)`.
- `close()`.

### `Reconnector.kt`
Keeps a paired client connected: on `Disconnected` it reconnects with the stored token, backing off 1, 2, 4, 8, then 15 s; `unauthorized` stops it and reports "this phone was unpaired". It takes the connect function and a delay function as parameters so the test needs no real waiting.

### `TokenStore.kt`
`interface TokenStore { load(): Paired?; save(Paired); clear() }` with `Paired(host, port, token, deviceId)`. The Android implementation encrypts with an AES-GCM key in the Android Keystore and keeps the ciphertext in `SharedPreferences`; no extra library (`androidx.security:security-crypto` is deprecated). It cannot run in JVM tests: keep it small and say in the report that it is untested.

## 4. Tests (`./gradlew test`, JVM)

- **Golden files:** the test reads the Rust fixtures in place (add `../crates/deadlock-core/tests/fixtures/remote` as a test resource directory; do not copy them). Every file must parse into its Kotlin class and serialize back to equal JSON. The test walks the directory and **fails on a file with no Kotlin mapping**, so a new desktop message cannot be forgotten.
- **Client**, against a scripted `ServerSocket` in the test: pair; hello; two calls answered in reverse order; an error answer becomes `RemoteException` with its code; an unknown error code maps to `Unknown`; an event reaches `events`; the server closing fails the pending call with `Disconnected`; a request without params has no `params` key on the wire.
- **Reconnector:** reconnects after a drop with the backoff sequence; stops on `unauthorized`.

## 5. Not in this phase

Screens, navigation, theme, settings, any message that has no golden file yet, CI.

## 6. Report

What was built, the versions chosen, departures from the brief and why, the tail of the two Gradle commands, and what the screens phase should know. If Gradle could not download what it needs (no network), say so plainly and stop there with the sources written.
