# F-Droid

What the official F-Droid repository needs from this project, and how to submit the
Android companion. Checked against F-Droid's documentation on 2026-12-09: the
[Inclusion Policy](https://f-droid.org/docs/Inclusion_Policy/), the
[Quick Start Guide](https://f-droid.org/docs/Inclusion_How-To/), the
[Build Metadata Reference](https://f-droid.org/docs/Build_Metadata_Reference/) and
[fdroiddata's CONTRIBUTING](https://gitlab.com/fdroid/fdroiddata/-/blob/master/CONTRIBUTING.md).

## Where the project stands

| F-Droid asks for | Here |
|---|---|
| A free licence, public source | MIT, GitHub |
| Free dependencies from trusted Maven repositories | AndroidX, Jetpack Compose and kotlinx (Apache-2.0) from Google Maven and Maven Central |
| No proprietary tracking or advertising libraries | None; no Google Play Services |
| Freely licensed assets | Inter and JetBrains Mono, both OFL |
| A build from source with free tools | `gradle assembleRelease` in `android/app`; the build also reads `crates/deadlock/Cargo.toml` |
| A tag on every release | `v<version>` |
| Version name and code that a regex can read | Written out in `android/app/build.gradle.kts` |
| Description, icon and screenshots in the repository | `fastlane/metadata/android/en-US/` |
| "Actively developed for at least 3 months in public" | Public since 2026-11-22, so from **2027-02-22**. Before that a reviewer may turn the app away unless it has proven users |

Two things a reviewer may ask about:

- `android/gradle/wrapper/gradle-wrapper.jar` is the only binary in the repository.
  F-Droid builds with its own Gradle; if the scanner objects, add
  `scandelete: [android/gradle/wrapper]` to the build.
- The app does nothing without Deadlock on a computer. That program is free and runs on
  the user's own machine, so "Tethered Network Services" should not apply, but the
  reviewer decides.

## The first F-Droid version is the first tag that holds these files

F-Droid takes the listing and the version lines from the tagged commit. `v0.2.0` has
neither `fastlane/` nor the written-out version, so the recipe starts at the next
release.

## Submitting

1. Release the next version as usual (bump the desktop's version, `versionName` and
   `versionCode`, add `changelogs/<versionCode>.txt`, tag).
2. In `io.github.lamka02sk.deadlock.yml` here, set `versionName`, `versionCode`,
   `CurrentVersion` and `CurrentVersionCode` to that release, and `commit` to the tag's
   full hash (`git rev-parse v<version>`): F-Droid wants the hash, not the tag name.
3. Fork <https://gitlab.com/fdroid/fdroiddata>, make a branch named
   `io.github.lamka02sk.deadlock` (not `master`), and copy the file to
   `metadata/io.github.lamka02sk.deadlock.yml`.
4. With [fdroidserver](https://f-droid.org/docs/Installing_the_Server_and_Repo_Tools/)
   installed, in the fork:

   ```sh
   fdroid readmeta
   fdroid rewritemeta io.github.lamka02sk.deadlock
   fdroid checkupdates io.github.lamka02sk.deadlock
   fdroid lint io.github.lamka02sk.deadlock
   fdroid build -v -l io.github.lamka02sk.deadlock
   ```

   `lint` must report nothing and `build` must end with a signed-off APK. The fork's CI
   pipeline runs the same checks if you would rather not install the tools.
5. Commit as `New App: io.github.lamka02sk.deadlock`, open a merge request to fdroiddata
   and fill in its template. After the merge the app appears in about one to two days.

## Signing

F-Droid signs what it builds with its own key, so its APK and the one attached to a
GitHub release cannot update each other: a user stays with the source they installed
from. Shipping this project's signature through F-Droid needs reproducible builds and a
`Binaries:` line pointing at the release APK; that is not set up.
