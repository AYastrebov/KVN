# Building KVN

```bash
# Fetch the prebuilt Android AAR from GitHub releases (Gradle convention plugin)
./gradlew downloadShoesAndroid                    # → androidApp/libs/shoes-release.aar
# iOS: nothing to fetch — Xcode resolves the ShoesTunnel package (and its XCFramework)

# Fetch the privileged desktop daemon (macOS, Linux and Windows)
./gradlew downloadShoesDaemon                     # → desktopApp/daemon/<os>/shoesd
./gradlew :desktopApp:packageReleaseRpm           # Fedora/openSUSE installer
./gradlew :desktopApp:packageReleaseDeb           # Debian/Ubuntu installer
./gradlew downloadWintun                          # Windows: WireGuard's signed wintun.dll → desktopApp/daemon/windows-<arch>/
./gradlew :desktopApp:packageReleaseMsi           # Windows installer — refuses without a staged shoesd.exe + wintun.dll

# App builds
./gradlew :androidApp:assembleDebug               # Android APK (debug-signed)
./gradlew :androidApp:assembleRelease             # signed, R8-shrunk release APK — docs/architecture/android.md
./gradlew :desktopApp:run                         # Run desktop app
KVN_SIMULATED_ENGINE=true ./gradlew :desktopApp:run   # UI work without a daemon: a fake connection
./gradlew :desktopApp:hotRun                      # Compose Hot Reload
./gradlew :desktopApp:packageReleaseDmg           # macOS .dmg

# Module builds
./gradlew :shared:allTests                        # Shared module tests
./gradlew :sharedUI:build                         # UI module
./gradlew :sharedUI:desktopTest                   # Compose UI tests under Skiko

# The README's pictures, from the real screens and made-up servers
KVN_SCREENSHOTS_DIR=$PWD/docs/images/screenshots \
  ./gradlew :sharedUI:desktopTest --tests '*ReadmeScreenshots*' --rerun

# Desktop against a real tunnel: needs an installed shoesd and a share link in a
# file; reroutes this host for ~2 s and asserts it was put back. Skipped otherwise.
KVN_LIVE_LINK_FILE=/path/to/link ./gradlew :desktopApp:test --tests '*LiveTunnelTest*' --rerun
```

The version comes from `shoes` in `gradle/libs.versions.toml`; bump it there to
move to a new release. Downloads are cached per tag under the Gradle user home
and the published SHA-256 is verified. `:androidApp:preBuild` depends on
`downloadShoesAndroid`, so an Android build fetches the AAR by itself. Override the source with:

```kotlin
shoesBinary {
    shoesVersion.set("0.10.4")        // instead of the version catalog entry
    repo.set("AYastrebov/shoes")
}
```

To build shoes from source instead of waiting for a release, see
[Building shoes from source](#building-shoes-from-source).

## iOS on a device

The repository names no Apple team, and the project is tied to the
maintainer's identifiers, so a build for an iPhone needs changes. The team has
to be in the paid Apple Developer Program: a free personal team cannot use the
Network Extensions capability.

- the **team**: copy `iosApp/Configuration/Signing.local.xcconfig.example` to
  `Signing.local.xcconfig` beside it (gitignored) and set your team ID there.
  Every target reads it through `Signing.xcconfig`. Leave the team under
  Signing & Capabilities empty: Xcode writes that choice into the committed
  `project.pbxproj`;
- the **bundle identifiers** `com.github.kvn` and `com.github.kvn.KVNTunnel`,
  and the second one again in `VPNManagerBridge.swift`;
- the **app group** `group.com.github.kvn`, in both `.entitlements` files,
  `VPNManagerBridge.swift`, `PacketTunnelProvider.swift` and
  `IosDiagnosticsLog.kt`;
- the **Network Extensions** capability with *Packet Tunnel*, added to the app
  and to `KVNTunnel`. Neither `.entitlements` file declares it today.

No current build has been seen carrying traffic on an iPhone (`ROADMAP.md`).

## Screenshots

`ReadmeScreenshots` (`sharedUI/src/desktopTest`) draws every picture in
`docs/images/screenshots`, in light and dark: the app's own screens over
`DemoData.kt`, which holds names under `example.com` and documentation
addresses only. It opens no connection, because `LocalTunnelChecks` and the
view model's probe are replaced, and it runs on virtual time, so the session
timer reads an hour at once. Run it on macOS after a change to the main
screen, the server list or the server form: the fonts are the host's. Never
replace these with a capture of a real install, which shows real servers.

## Landing page

`site/` is the page at <https://ayastrebov.github.io/KVN/>: plain HTML and CSS.
It takes the logo and the screenshots from `docs/images`, so redrawing those
updates it too. `site/assemble.sh` puts the two together in `build/site` and
adds WebP copies of the hero picture at 840, 1260 and 2520 px, which the page
offers by width; it needs `cwebp` (Fedora and Ubuntu: `libwebp-tools` / `webp`)
or ImageMagick. To look at it locally:

```bash
site/assemble.sh
python3 -m http.server 8000 --bind 127.0.0.1 --directory build/site
```

`.github/workflows/pages.yml` runs the same script and deploys the result
when either changes on `master`. It skips itself while the repository is
private. Pages has to be switched on once, with **GitHub Actions** as the
source (Settings → Pages). Neither that nor making the repository public
starts a deployment, so run the workflow by hand once afterwards:

```bash
gh workflow run pages.yml
```

The page loads nothing from another host, and its Content-Security-Policy
enforces that: no scripts, no remote fonts, no counters. What it says about
privacy has to match the README.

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

A release is made by pushing a tag `kvn-X.Y.Z` on the `kvn` branch of
`AYastrebov/shoes`; its CI publishes `vX.Y.Z`. That tag is on a commit of its
own, which no branch has: the one that sets the XCFramework's checksum in
`Package.swift`. It is the `revision` of pin 3.

Then check what the release changed against KVN, not its release notes: the
JNI surface (`javap` on the AAR's `classes.jar`), the vendored
`desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto` against the tag, and
every key the generator emits against the config structs
(`docs/shoes-engine.md`). If the generator now writes anything an older shoes
refuses, raise `MIN_ENGINE` in `ShoesDaemonEngine.kt`, so a helper left behind
by a declined update is named rather than handed a config it cannot read.

Every desktop packaging build checks the daemon it ships against that pin:
`verifyStagedDaemon` runs the staged `shoesd --version` before any jpackage
task, and the app-image fix-up runs the one inside the finished image. A
mismatch fails the build. It exists because the 0.8.1 → 0.8.2 bump left the
previous daemon inside `KVN.app` while the staging held the new one: Compose
does not treat the staging as an input of its jpackage tasks, so the image
stayed up to date (fixed in `AppResourcesInput.kt`, and now caught here if it
ever comes back). When bumping Compose, look at which task runs jpackage: 1.13
moved it from `createDistributable` to `createDistributableImpl`, and the fix
went on applying, without an error, to the task that no longer did. The app's
`BundledDaemon.VERSION` is generated from the same pin, so the app knows which
release it carries.

## Building shoes from source

A release comes from CI, which takes a while and can sit waiting for a macOS
runner. With

```properties
# local.properties (or -P on the command line)
kvn.shoes.build=true
kvn.shoes.source=/path/to/shoes          # optional: a checkout of the kvn branch
kvn.shoes.toolchain=1.99.1               # optional: RUSTUP_TOOLCHAIN, where stable is too old
```

the build makes the shoes assets itself, for the platform it is building:
`buildShoesAndroid` before an APK, `buildShoesDaemon` before the desktop app.
Each runs the `kvn/scripts/build-*.sh` that CI runs for the release, so it
makes the same `shoes-release.aar` or `shoesd-<os>-<arch>.tar.gz`, and
`downloadShoesAndroid` and `downloadShoesDaemon` install it where they would
have installed the download. Nothing else changes.

- **What is built:** the checkout `kvn.shoes.source` names, as it is, or
  without it the tag `kvn-<version>` of the pinned release, cloned once into
  `~/.gradle/caches/kvn-shoes-source/`. A checkout is built again when one of
  its source files changes; cargo then compiles only what did.
- **The daemon's version:** one built from the pinned tag reports the pinned
  version and passes the packaging checks. One built from a checkout reports
  `0.0.0`, so the checks warn instead, as with `kvn.shoes.localDaemon`, and the
  app does not offer a daemon update.
- **What it needs:** what the scripts say at their top. Android: rustup,
  cargo-ndk, the SDK (`sdk.dir`) and an NDK. The daemon: protoc. The build
  adds `~/.cargo/bin`, Homebrew's keg-only rustup and Homebrew's `bin` to
  `PATH`, since a daemon started by an IDE has none of them. It runs the
  AAR's Gradle build with KVN's own `gradlew`.
- **iOS** stays Xcode's, and none of this reaches it. By hand: run
  `kvn/scripts/build-apple.sh` in the checkout, start Xcode with
  `SHOES_LOCAL_XCFRAMEWORK=1` in its environment (so `Package.swift` takes
  `kvn/output/apple/Shoes.xcframework` instead of the release's), and drag
  the checkout into the project navigator: a local package overrides the
  remote one of the same name, so its directory must be named `shoes`. Do
  not commit what that changes in the project. Not yet tried end to end.

Building turns the downloads off for the platforms it covers; remove the
setting to go back to the release.

## Testing an unreleased shoes daemon

```bash
./gradlew :desktopApp:createDistributable -Pkvn.shoes.localDaemon=/path/to/shoes/target/release/shoesd
```

installs that file in place of the release asset (relative paths resolve
against the repository root). The version checks then warn instead of failing,
since a local build is deliberately not the pinned release, and
`BundledDaemon.VERSION` still names the pin. The next build without the
property goes back to the release. The daemon still has to be installed as
root to be used — `sudo <app>/Contents/app/resources/shoesd install` on macOS,
`sudo <app>/lib/app/resources/shoesd install` on Linux.

## Versions

One version for every platform, from one place, and every build tells you
which commit it is.

- **The version** is `kvn` in `gradle/libs.versions.toml`: `MAJOR.MINOR.PATCH`,
  numbers only, because Apple's `CFBundleShortVersionString`, the MSI and the
  RPM all refuse a suffix. `0.x` is how alpha is said. Raise it for a release,
  not for every build.
- **The build number** is the commit count, `git rev-list --count HEAD`, plus
  19: the commits that rewriting the history on 2026-12-14 dropped, after
  0.4.0 had shipped as build 467 (`DROPPED_COMMITS` in `KvnVersion.kt`). Every
  platform needs one number that rises with each build, and this is the same
  one everywhere: Android `versionCode`, Apple `CFBundleVersion` (iOS and the
  macOS app), the `.rpm` release and `.deb` revision, the MSI's third field.
  Build anything handed to a tester from master: a branch counts its own
  commits and can number past a later master build. A CI checkout needs full
  history (`fetch-depth: 0`) or the count comes out low. The tag `v0.4.0`
  predates the 19, so a build from it is numbered 448, not 467.
- **Release or dev.** A build whose HEAD carries the tag `v<kvn>` is a
  release; anything else is a dev build, and its name says which commit it is.

What each place carries, with `kvn = "0.4.0"` at build 385:

| Where | Release | Dev |
|---|---|---|
| In-app label (Settings, bug reports), every platform | `0.4.0 (385)` | `0.4.0-dev+933d06d (385)` |
| Android `versionName` / `versionCode` | `0.4.0` / 385 | `0.4.0-dev+933d06d` / 385 |
| iOS short version / build | `0.4.0` / 385 | `0.4.0` / 385 |
| macOS short version / build, dmg name | `1.4.0` / 385, `KVN-1.4.0.dmg` | `1.4.0` / 385, `KVN-1.4.0.dmg` |
| `.rpm`, `.deb` | `0.4.0-385` | `0.4.0-385` |
| MSI | `0.4.385` | `0.4.385` |

Apple's and the packages' fields take numbers only, so the dev marker lives in
the label and in Android's `versionName`; the build number is what tells two
builds apart there. The MSI is `MAJOR.MINOR.BUILD` and Windows upgrades only to
a higher one, so its third field is the build number, not the patch.

macOS carries `1.4.0`, not `0.4.0`: jpackage refuses an app version whose first
number is 0 on macOS ("The first number in an app-version cannot be zero"), and
Compose hands jpackage and the app's `CFBundleShortVersionString` the same
value, with no way to set the plist key apart from it (`infoPlist`'s extra
keys would only add a second one). So while `kvn` is `0.x` the macOS app and
its dmg say `1.MINOR.PATCH`; from `1.0.0` on they carry the version as it is.
The in-app label still reads `0.4.0 (385)`. This means 0.9.x ships to macOS
as 1.9.x, so the first real 1.0.0 would rank lower there; nothing on macOS
compares versions today, but revisit the mapping when 1.0.0 ships or an
updater is added.

The values come from the `com.github.kvn.version` plugin in `build-logic`,
applied to the root, `sharedUI`, `androidApp` and `desktopApp`; `sharedUI`
generates the label as `KvnBuild.LABEL`. iOS reads
`iosApp/Configuration/Version.xcconfig`, which includes
`Version.generated.xcconfig`, written by `./gradlew syncIosVersion` — a
pre-action of both shared schemes, so Xcode reads current values on every
build. Before it has ever run, the app shows `0.0.0 (0)`.

To release: tag the commit `v<kvn>` on master, build from the tag, then raise
`kvn` for the next one. Tag a commit that has not been handed out as a dev
build. Tagging changes the label but not the build number, so a tester holding
a dev build of that very commit would see the release as the same package —
`dnf`, `apt` and the MSI would not upgrade them, and no field common to every
platform can tell the two apart. A release commit of its own (notes, a
changelog line) avoids it.

Publish the packages as the tag's GitHub release, one of each, under these
names, with a `SHA256SUMS` over all of them:

| File | Task |
|---|---|
| `kvn-android-<kvn>-<build>.apk` | `:androidApp:assembleRelease` |
| `kvn-<kvn>-<build>-arm64.dmg` | `:desktopApp:packageReleaseDmg` |
| `kvn-<kvn>-<build>-x64.msi` | `:desktopApp:packageReleaseMsi` |
| `kvn_<kvn>-<build>_amd64.deb` | `:desktopApp:packageReleaseDeb` |
| `kvn-<kvn>-<build>.x86_64.rpm` | `:desktopApp:packageReleaseRpm` |

The landing page links the latest release's files by their ending
(`site/assemble.sh`), so a release needs exactly one file ending in each of
`.apk`, `.dmg`, `.msi`, `.deb` and `.rpm`; where one is missing, that button
opens the release page. Publishing a release redeploys the page.

A macOS release is the dmg from `./gradlew :desktopApp:packageReleaseDmg`, unsigned
and not notarized, so its release notes carry what `Read me first.txt` in the
dmg says: the first launch is refused; either open System Settings → Privacy &
Security and click "Open Anyway" next to the message about KVN, or run
`xattr -dr com.apple.quarantine /Applications/KVN.app`. To remove KVN after
trashing it, run `sudo sh /Volumes/KVN/uninstall.sh` with the dmg mounted
(`docs/architecture/desktop.md`, "The macOS dmg").

**Moving from 1.0.0.** Desktop builds before this scheme were `1.0.0`, and
`0.4.0` is lower whatever its build number, so an installed `1.0.0` is not
upgraded to it — this once. Saved servers are kept: the app stores them in the
user's own directory (`~/.config/kvn`, `%APPDATA%\KVN`,
`~/Library/Application Support/KVN`), not in the install. Uninstall `1.0.0`
first (Windows: Settings → Apps; Fedora: `sudo dnf remove kvn`; Debian and
Ubuntu: `sudo apt remove kvn`; macOS: drag the 1.0.0 KVN to the Trash, then run
`sudo sh /Volumes/KVN/uninstall.sh` from the new dmg to remove the helper 1.0.0
installed), or on Linux install over it as a downgrade: `sudo dnf downgrade ./kvn-0.4.0-*.rpm`,
`sudo apt install --allow-downgrades ./kvn_0.4.0-*.deb`. Android needs nothing:
its `versionCode` rises from 4 to the commit count. iOS has not shipped.

The MSI's upgrade code is pinned in `desktopApp/build.gradle.kts`
(`windows { upgradeUuid }`) to `886D86DB-5D12-31EB-9263-659D35AB0CFE`, the
code jpackage derived for every MSI built before 2026-11-01 (vendor
`Unknown`, name `KVN`). jpackage derives its default from the vendor, so
setting `vendor = "KVN"` without the pin would have stopped every installed
MSI from upgrading. Never change it: an MSI only upgrades one with the same
code, so a different one installs beside the old KVN rather than over it.

## Dependency notes the catalog cannot say

Versions live in `gradle/libs.versions.toml` and nowhere else; ask before
adding a dependency. What follows is only what the catalog cannot record.

- **Kotlin:** the Compose compiler plugin ships from the same Kotlin release,
  so it moves in step.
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
