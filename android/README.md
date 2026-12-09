# Deadlock for Android

A phone companion for the Deadlock desktop app. It has no database drivers of its own: it
talks to Deadlock running on your computer, over your VPN, with a newline-delimited JSON
protocol. The desktop holds every connection, SSH tunnel and password; the phone browses
the project's databases, edits rows, runs SQL in query, file and console tabs, changes
structure and objects, edits the project's `.sql` files and creates connections.

Pairing and what a paired phone may do are described in the repository's
[README](../README.md#android-companion) and [SECURITY.md](../SECURITY.md).

Kotlin, Jetpack Compose, kotlinx.serialization and coroutines on plain sockets. Android 8.0
(API 26) or newer.

## Build

You need the Android SDK with platform 36 (set `sdk.dir` in `local.properties`, or
`ANDROID_HOME`) and a JDK 17 or newer to run Gradle (JDK 21 works).

```sh
cd android
./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug    # onto a phone connected with adb
```

If `JAVA_HOME` points at another runtime (Android Studio's bundled one, for example), run
Gradle with it unset so the JDK on your `PATH` is used:

```sh
(unset JAVA_HOME; ./gradlew assembleDebug)
```

## Tests and screenshots

```sh
./gradlew test
```

runs the unit tests, the golden tests that parse the desktop's protocol fixtures (read
from `../crates/deadlock-core/tests/fixtures/remote`, so a protocol change on either end
fails here), and the screenshot tests. The screenshots run on the JVM with Robolectric and
Roborazzi; there is no emulator involved. Every run writes them again, light and dark, at
412×915, to `app/build/outputs/roborazzi/`. They are for looking at, not compared against
anything. One class at a time:

```sh
./gradlew testDebugUnitTest --tests '*HardeningShotTest'
```

## Release build

```sh
./gradlew assembleRelease
```

builds with R8 and resource shrinking. The version is the desktop's: `versionName` and
`versionCode` in `app/build.gradle.kts` are written out (`0.2.0` is `200`), and the build
stops when they differ from `crates/deadlock/Cargo.toml`. Without a key it writes an
unsigned APK, `app/build/outputs/apk/release/app-release-unsigned.apk`.

To sign it, keep the keystore and its passwords outside this repository and pass them as
Gradle properties (for example in `~/.gradle/gradle.properties`) or environment variables:

| Gradle property | Environment variable | What |
|---|---|---|
| `deadlockKeystore` | `DEADLOCK_KEYSTORE` | Path to the keystore file |
| `deadlockKeystorePassword` | `DEADLOCK_KEYSTORE_PASSWORD` | Its password |
| `deadlockKeyAlias` | `DEADLOCK_KEY_ALIAS` | The key's alias |
| `deadlockKeyPassword` | `DEADLOCK_KEY_PASSWORD` | The key's password |

A keystore is made once with the JDK's `keytool`:

```sh
keytool -genkeypair -keystore ~/keys/deadlock-release.jks -alias deadlock \
  -keyalg RSA -keysize 4096 -validity 10000
```

With the four values set, `./gradlew assembleRelease` writes
`app/build/outputs/apk/release/app-release.apk`. Keep the keystore: updates to an installed
app must be signed with the same key.

## Releases

A release bumps `versionName` and `versionCode` in `app/build.gradle.kts` together with
the desktop's version, and adds `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`
(at most 500 characters) at the repository root. That folder is the app's store listing:
F-Droid reads its texts, icon and screenshots from the tagged commit.
[`packaging/fdroid/`](../packaging/fdroid/README.md) holds the F-Droid build recipe and
how to submit it.

CI runs `./gradlew test` on every push. On a tag it also builds the signed release APK and
attaches it to the tag's GitHub release as `Deadlock-<version>.apk`. That job reads four
repository secrets and fails without them:

| Secret | What |
|---|---|
| `DEADLOCK_KEYSTORE_BASE64` | The keystore file, base64-encoded (`base64 -w0 deadlock-release.jks`) |
| `DEADLOCK_KEYSTORE_PASSWORD` | Its password |
| `DEADLOCK_KEY_ALIAS` | The key's alias |
| `DEADLOCK_KEY_PASSWORD` | The key's password |
