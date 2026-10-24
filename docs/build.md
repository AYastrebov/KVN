# Building KVN

```bash
# Fetch the prebuilt Android AAR from GitHub releases (Gradle convention plugin)
./gradlew downloadShoesAndroid                    # → androidApp/libs/shoes-release.aar
# iOS: nothing to fetch — Xcode resolves the ShoesTunnel package (and its XCFramework)

# Fetch the privileged desktop daemon (macOS, Linux and Windows)
./gradlew downloadShoesDaemon                     # → desktopApp/daemon/linux|macos/shoesd
./gradlew :desktopApp:packageRpm                  # Fedora/openSUSE installer
./gradlew :desktopApp:packageDeb                  # Debian/Ubuntu installer
./gradlew downloadWintun                          # Windows: WireGuard's signed wintun.dll → desktopApp/daemon/windows-<arch>/
./gradlew :desktopApp:packageMsi                  # Windows installer — refuses without a staged shoesd.exe + wintun.dll

# App builds
./gradlew :androidApp:assembleDebug               # Android APK (debug-signed)
./gradlew :androidApp:assembleRelease             # signed release APK — see below
./gradlew :desktopApp:run                         # Run desktop app
./gradlew :desktopApp:hotRun                      # Compose Hot Reload
./gradlew :desktopApp:packageDmg                  # macOS .dmg

# Module builds
./gradlew :shared:allTests                        # Shared module tests
./gradlew :sharedUI:build                         # UI module
./gradlew :sharedUI:desktopTest                   # Compose UI tests under Skiko

# Desktop against a real tunnel: needs an installed shoesd and a share link in a
# file; reroutes this host for ~2 s and asserts it was put back. Skipped otherwise.
KVN_LIVE_LINK_FILE=/path/to/link ./gradlew :desktopApp:test --tests '*LiveTunnelTest*' --rerun
```

The version comes from `shoes` in `gradle/libs.versions.toml`; bump it there to
move to a new release. Downloads are cached per tag under the Gradle user home
and the published SHA-256 is verified. `:androidApp:preBuild` depends on
`downloadShoesAndroid`, so an Android build fetches the AAR by itself; the iOS
XCFramework must be fetched before opening Xcode. Override the source with:

```kotlin
shoesBinary {
    shoesVersion.set("0.3.0")         // instead of the version catalog entry
    repo.set("AYastrebov/shoes")
}
```

Building shoes from source is done in the shoes repo itself — KVN no longer
carries the Rust/NDK/cbindgen toolchain plumbing.

## Where the shoes artifacts come from

- `build-logic/`'s `com.github.kvn.shoes-binary` plugin registers the fetch
  tasks on the root project, under the `shoes` group. KVN does not compile
  Rust; to change what shoes does, work in the shoes repo and cut a release.
- **Android:** `androidApp/libs/shoes-release.aar`. `:androidApp:preBuild`
  depends on `downloadShoesAndroid`.
- **Desktop:** `desktopApp/daemon/<macos|linux|windows>/shoesd[.exe]`, from
  `shoesd-<os>-<arch>.tar.gz` — macOS arm64, Linux x86_64/arm64 and, since
  shoes 0.5.2, Windows x86_64/arm64. An asset may be named in
  `daemonAssetName` only while the pinned release carries it:
  `:desktopApp:run` depends on the download, so a name with nothing behind it
  404s every development run on that OS.
- **Windows** also needs `wintun.dll` beside `shoesd.exe`. shoes deliberately
  does not ship it and `shoesd install` copies it from there, so
  `downloadWintun` fetches the official zip from wintun.net against a pinned
  SHA-256 — bump the URL and the hash together.
- **iOS** is not Gradle's: the Xcode project's `ShoesTunnel` package resolves
  `Shoes.xcframework.zip` itself.
- Downloads are cached per tag under the Gradle user home (a `clean` does not
  re-fetch), the published SHA-256 is verified, and every artifact is
  gitignored.

## Bumping shoes

Three pins move together, all to the same release:

1. `shoes` in `gradle/libs.versions.toml` (the AAR and the daemon assets)
2. the `exactVersion` package pin in `iosApp/iosApp.xcodeproj/project.pbxproj`
3. the `version` and `revision` in
   `iosApp/iosApp.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved`

Then check what the release changed against KVN, not its release notes: the
JNI surface (`javap` on the AAR's `classes.jar`), the vendored
`desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto` against the tag, and
every key the generator emits against the config structs
(`docs/shoes-engine.md`).

## Dependency notes the catalog cannot say

Versions live in `gradle/libs.versions.toml` and nowhere else; ask before
adding a dependency. What follows is only what the catalog cannot record.

- **Kotlin** is pinned to a prerelease deliberately. The Compose compiler
  plugin ships from the same Kotlin release, so it moves in step.
- **Gradle:** the wrapper pins `distributionSha256Sum`, so a version bump
  needs the published checksum passed to the `wrapper` task
  (`--gradle-distribution-sha256-sum`); without it the task refuses rather
  than dropping the pin. Run `wrapper` a second time so the scripts and jar
  regenerate under the new version.
- **Material 3** tracks `compose-multiplatform` as closely as upstream
  publishes and must move in lockstep with it: material3 compiles against
  foundation's internals, and a mismatch compiles clean then throws
  `AbstractMethodError` at runtime.
- **grpc / netty:** applied as `platform(libs.netty.bom)`. grpc-netty pins
  `netty-handler` and `netty-codec-http2` to what it was built against, so
  bumping the catalog alone moves only the native-transport artifacts named
  there and leaves the modules carrying the published advisories behind.
- **`desktopRuntimeJdk`** is a toolchain pin, not a dependency — see
  `docs/architecture/desktop.md`.
- **`dbus-java`** (`desktopApp` only) carries the Linux status indicator and
  is declared on every platform, like the Netty transports, so one build is
  what gets tested; `slf4j-nop` is there because its transitive `slf4j-api`
  prints a warning at every start without a provider. The D-Bus tests start
  their own `dbus-daemon` and skip where none is on `PATH` (macOS, Windows).
- **`sharedUI`'s `Res` is public** (`publicResClass = true`) because
  `desktopApp` reads the tray and notification strings from the same four
  locales.
