# KVN — Project Guide for Claude

## What Is This

**KVN** stands for **Kotlin VPN Network**.

KVN is a minimal, secure VLESS/proxy client for iOS, Android, and Desktop built with Kotlin Multiplatform + Compose Multiplatform. The core VPN engine is **shoes** (Rust), integrated as a native library: AAR on Android, static lib in Swift Network Extension on iOS; on Desktop it runs out-of-process as `shoesd`, a privileged daemon reached over gRPC on a Unix socket, behind the same `DesktopEngine` seam, on macOS, Linux and Windows alike.

**Key motivation:** Existing VLESS clients expose an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP. KVN eliminates this vulnerability by design.

## Project Structure

```
KVN/
├── shared/               # KMP module — config models, VPN state, YAML generation (no UI)
│   └── src/commonMain/   # Shared across all platforms
├── sharedUI/             # Compose Multiplatform UI (depends on shared)
│   ├── src/commonMain/   # Shared composables, theme, navigation
│   ├── src/androidMain/  # Android-specific (Ktor OkHttp, coroutines-android)
│   ├── src/desktopMain/  # Desktop actuals (version, clipboard, no QR)
│   └── src/iosMain/      # iOS entry point (MainViewController), VPN bridge
├── androidApp/           # Android app (Activity + VpnService + shoes AAR)
│   └── libs/             # shoes-release.aar (gitignored, fetched by downloadShoesAndroid)
├── desktopApp/           # Desktop app (Compose for Desktop window, `DesktopVpnController` + `ShoesDaemonEngine` / `SimulatedEngine`)
├── iosApp/               # Native Xcode project
│   ├── iosApp/           # Main app (SwiftUI wrapper for SharedUI via Swift Export)
│   └── KVNTunnel/        # Network Extension (pure Swift, subclasses ShoesPacketTunnelProvider)
├── build-logic/          # Gradle convention plugins — build scripts declare, this holds the logic
│   └── src/main/kotlin/com/github/kvn/gradle/
│       ├── ShoesBinaryPlugin.kt        # Registers downloadShoesAndroid / downloadShoesDaemon
│       ├── ShoesBinaryExtension.kt     # Configurable repo and release version
│       ├── DownloadShoesAssetTask.kt   # Release asset → AAR / shoesd
│       ├── DesktopPackagingPlugin.kt   # `com.github.kvn.desktop-packaging`, applied by desktopApp
│       ├── DesktopPackagingExtension.kt        # appName / installRoot / daemonBinaryName
│       ├── FixDaemonExecuteBitInAppImage.kt    # chmod +x shoesd in a finished app image
│       ├── FixDaemonExecuteBitInLinuxPackage.kt # …and inside a finished .deb / .rpm
│       ├── DownloadWintunTask.kt               # wintun.dll for the Windows installer, pinned SHA-256
│       └── VerifyStagedDaemon.kt               # MSI refuses to build without shoesd.exe + wintun.dll staged
```

## Platform Architecture

```
                    ┌──────────────────────────┐
                    │   shared (KMP module)     │
                    │   Config models, state,   │
                    │   YAML config generation   │
                    └─────────┬────────────────┘
                              │
          ┌───────────────────┼───────────────────┐
          │                   │                   │
   ┌──────▼──────┐    ┌──────▼──────┐    ┌──────▼──────┐
   │ androidApp  │    │  iosApp     │    │ desktopApp  │
   │             │    │             │    │             │
   │ shoes AAR   │    │NEVPNManager │    │ shoesd      │
   │ (JNI,       │    │+ App Group  │    │ (root daemon│
   │ in-process) │    │   IPC       │    │  gRPC/UDS)  │
   └─────────────┘    └──────┬──────┘    └─────────────┘
                             │
                    ┌────────▼────────┐
                    │ KVNTunnel       │
                    │ (Pure Swift)    │
                    │ ShoesTunnel pkg │
                    └─────────────────┘
```

| Platform | Engine | Binary | Where shoes lives |
|----------|--------|--------|-------------------|
| Android | In-process (JNI, `libshoes.so`) | androidApp/libs/shoes-release.aar | androidApp |
| iOS | Separate process (Network Extension) | `ShoesTunnel` Swift package (SwiftPM binary target → Shoes.xcframework) | Network Extension only (device Release: 14.3 MB file, 7.5 MB mapped `__TEXT`+`__DATA`); the app links `ShoesTunnelHost`, which has no engine |
| Desktop (macOS, Linux) | Separate process (`shoesd`, a privileged system daemon) over gRPC on a Unix socket | `shoesd-<os>-<arch>.tar.gz`, fetched by `downloadShoesDaemon` and bundled in the app | desktopApp |
| Desktop (Windows) | `shoesd` as a `LocalSystem` Windows service, same gRPC over an AF_UNIX socket; `SimulatedEngine` only until one is installed | `shoesd-windows-<arch>.tar.gz`, published from shoes 0.5.2, plus `wintun.dll` beside it — shoes does not ship that, so `downloadWintun` fetches it with a pinned SHA-256 | desktopApp |

**iOS key constraint:** SharedUI.framework is too heavy (Compose + Kotlin runtime) for the Network Extension's 15-50 MB memory limit. shoes statically links into the extension: the device Release executable is 14.3 MB on disk with 7.5 MB of loadable segments (measured with shoes 0.2.16), leaving ample headroom. Main app communicates via NEVPNManager + App Group IPC.

## iOS Architecture Details

### Swift Export bridge (Kotlin 2.5)

Configured in `sharedUI/build.gradle.kts` as `export { swift { } }` inside
`kotlin { }`, holding `rootPackage` and an `xcodeIntegration()` call. That
block replaced `swiftExport { flattenPackage = ... }`, which Kotlin 2.5.0
deprecates, 2.5.20 makes an error and 2.6.0 removes; configuring both is a
build error rather than one silently winning, so there is no overlap period
to sit in. The integration is explicit now because an exported module need
not be the one Xcode consumes — without `xcodeIntegration()` nothing embeds.
`rootPackage` is what lets Swift write `MainViewController(...)` rather than
`com.github.kvn.MainViewController(...)`. `moduleName` is left unset, so the
module keeps its derived name `SharedUI`, which is what `iosApp.swift`
imports. The task the Xcode build phase invokes is unchanged —
`:sharedUI:embedSwiftExportForXcode` — because its name is composed from the
extension's own constant and did not move with the DSL. The DSL is
`@ExperimentalSwiftExportDsl` and opted into at the call site.

Swift Export cannot implement Kotlin interfaces from Swift. The bridge uses a **closure-based factory pattern**:

```kotlin
// Kotlin side (sharedUI/iosMain)
interface IosVpnBridge { ... }

class IosVpnBridgeImpl internal constructor(
    private val doWriteConfig: (String) -> Unit,
    private val doStartTunnel: () -> Unit,
    // ...
) : IosVpnBridge { ... }

fun createIosVpnBridge(...): IosVpnBridge = IosVpnBridgeImpl(...)
```

```swift
// Swift side (iosApp)
let bridge = createIosVpnBridge(
    writeConfig: { yaml in ... },
    startTunnel: { ... },
    // ...
)
let vc = MainViewController(vpnBridge: bridge)
```

### The ShoesTunnel Swift package (shoes ≥ 0.2.16)

The Swift that drives shoes in a packet tunnel provider ships from the shoes
repository as the `ShoesTunnel` SwiftPM package (`Package.swift` at the repo
root, sources under `swift/`; see `swift/README.md` there). It has two
products: `ShoesTunnel` (the provider base class over the engine) for the
extension and tests, and `ShoesTunnelHost` (`ShoesTunnelManager`, no engine
dependency) for the app; both re-export the shared `ShoesTunnelCore` wire
types. Linking `ShoesTunnel` into the app is what the split exists to avoid —
it kept every `shoes_*` symbol in the app binary (~15 MB) even in Release, so
never do that. The binary target pulls `Shoes.xcframework.zip` from the
release its `Package.swift` names, with a checksum — nothing is downloaded by
Gradle for iOS any more, and there is no bridging header: `import ShoesTunnel`
in the extension, `import ShoesTunnelHost` in the app (`import ShoesFFI` for
the raw C functions). Swift 6 package; the KVN targets stay in Swift 5 mode.

Bumping shoes means two edits that must agree: `shoes` in
`gradle/libs.versions.toml` (the AAR) and the package pin in
`iosApp/iosApp.xcodeproj/project.pbxproj` (the XCFramework), both `exactVersion`.

### Network Extension (PacketTunnelProvider)

`PacketTunnelProvider` subclasses `ShoesPacketTunnelProvider` and overrides
only the four hooks — `loadConfiguration()` (reads `config.yaml` from the App
Group, sets the log file, clears the previous session's error and stats),
`makeNetworkSettings()` (10.0.0.2/24, default route, DNS from the App Group's
`dns-servers.txt` — the selected `DnsProvider`'s IPs, Cloudflare fallback, MTU
9000), `report(error:)` (writes `tunnel-error.txt` + Darwin notification) and
`report(upload:download:)` (writes `traffic-stats.json`). It also caps the
engine log: `loadConfiguration` points shoes at `shoes.log` in the App Group
and starts a 30 s timer that renames it to `shoes.log.1` past 1 MiB and
re-points the engine. A timer, not the traffic callback — shoes suppresses
that callback when neither counter moved, and an idle tunnel that keeps
failing handshakes is the one logging fastest.

**Since shoes 0.5.2 the engine rotates that file too**, at 4 MiB, to the same
`<path>.1` name, and there is no way to decline it — the collision predicted
in `docs/shoes-upstream-issues.md` issue 6. It is survivable rather than
broken, because KVN's 1 MiB cap fires first and so the engine's 4 MiB is
almost never reached; the cost of a rare engine rotation is one lost previous
segment, not a corrupted log. Android runs the same two-mechanism arrangement
through `AndroidLogFiles` and the shared `LogFileStore`. Dropping KVN's half
and letting the engine own it is the simplification, at the price of raising
the on-disk budget from ~2 MiB to ~8 MiB on both platforms; it has not been
done.

Everything else is inherited from the package:
- **Timeout guard** (14s) on `startTunnel`, raced by continuation
- **`stopTunnel` awaits `shoes_stop`** off the main actor, so the descriptor is released before the system reclaims it
- **Network change handling** — `NWPathMonitor` → `shoes_network_changed()` first; a debounced full
  rebind (nil+reapply settings, restart shoes) only when the engine reports zero endpoints rebound
- **Sleep/wake** — `wake()` runs the same recovery
- **Engine death is pushed, not polled** — `shoes_start_with_fd` takes a stopped callback; the provider
  gets `ShoesError.engineStopped(reason)` the instant the service task ends, calls `report(error:)` and
  `cancelTunnelWithError`. Never fires for a requested stop. (The 30 s health check is gone.)
- **Failed rebind** → `cancelTunnelWithError` (no zombie tunnels)
- **Typed app messages** — `ShoesAppMessage` (version / status / stats / setLogLevel / lastError) answered as `ShoesAppReply`

The TUN descriptor is no longer patched into the YAML: the config carries
`device_fd: 0` and the provider hands the real fd to `shoes_start_with_fd`,
which overrides it.

### VPNManagerBridge (main app)

Wraps `ShoesTunnelManager` from `ShoesTunnelHost`, which does Apple TN3120: `loadAllFromPreferences` → configure → `saveToPreferences` → `loadFromPreferences` → `startVPNTunnel`, and exposes status as an `AsyncStream`. The bridge sets `includeAllNetworks`, `excludeLocalNetworks`, `excludeAPNs`, `excludeCellularServices` per Apple routing docs, and keeps the App Group files the Kotlin side reads. It is `@MainActor`; the Kotlin closures enter through `MainActor.assumeIsolated`. `ShoesTunnelManager.send(_:)` is the typed `sendProviderMessage` path (stats, log level) when KVN wants one.

### IPC channels

| Channel | Direction | Purpose |
|---------|-----------|---------|
| App Group files | App → NE | `config.yaml`, `dns-servers.txt` (advertised tunnel resolvers) |
| App Group files | NE → App | `tunnel-error.txt`, `traffic-stats.json`, `shoes.log` (+ `shoes.log.1`, the rotated segment) |
| App Group files | App → NE | the Logs screen truncates `shoes.log` in place to clear it — never unlinks it, which would leave the extension appending to a dead inode |
| `sendProviderMessage` | App → NE | `ShoesAppMessage` JSON: version, status, stats, setLogLevel, lastError (`ShoesTunnelManager.send`; no KVN caller yet). `lastError` answers only while the extension is alive — after an engine death the process is gone, which is why fatal reasons still go through `tunnel-error.txt` |
| Darwin notifications | NE → App | error signals |
| NEVPNStatus | System → App | connection state changes |

## Build Commands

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

The AAR ships `arm64-v8a`, `armeabi-v7a` and `x86_64` (since shoes 0.2.10), so
the stock x86_64 emulator image works; there is no 32-bit x86 slice. Other
dependencies do ship one, so `androidApp` pins `ndk.abiFilters` to exactly the
three the engine has — without it the APK grows a `lib/x86/` directory holding
every native library *except* `libshoes.so`, installs happily on a 32-bit x86
image, and dies in `System.loadLibrary("shoes")` at startup. Refusing to
install is the honest failure. The XCFramework ships the iOS device and Apple
Silicon simulator slices.

Release builds are signed from a keystore that is deliberately not in the
repository: `*.jks` is gitignored and the password lives in
`local.properties`, so a checkout alone cannot sign anything claiming to be
KVN. A machine without the keystore still builds — `release` comes out
unsigned rather than failing configuration, which keeps `assembleDebug`, the
tests and the gate working on CI and fresh clones. R8 is off: the engine binds
through JNI by name and configs go through kotlinx.serialization, so shrinking
needs keep rules that have never been written or tested. Every build handed to
a tester must raise `versionCode`, or Android treats it as a downgrade and
recovering means an uninstall, which costs the tester their saved servers.

`BuildConfig.DEBUG_VLESS_URL` is read from `local.properties` into debug
builds. It is a real credential compiled into the APK — a debug build made on
a machine where `kvn.debug.vless.url` is set must never be shared.

Compose's jpackage task stages app resources with a plain copy that drops file
modes, so every packaged artifact is post-processed to restore `shoesd`'s
execute bit — a root daemon at 644 cannot be exec'd even by root, and `shoesd
install` never starts. The repair is per-artifact because the formats differ:
on macOS `packageDmg` consumes `createDistributable`'s `KVN.app`, so fixing
that app image (and making the dmg wait for the fix) is the whole of it; on
Linux `packageDeb`/`packageRpm` each run jpackage themselves and have to be
unpacked and rebuilt. Hence the Linux-only host prerequisites: `packageRpm`
shells out to `rpmbuild` (`dnf install rpm-build` on Fedora, `apt install rpm`
on Debian and Ubuntu) and to `rpmrebuild`, and `packageDeb` needs `dpkg-deb`.
Host prerequisites, not something the project can carry.

A build on macOS, Linux or Windows fails rather than producing a daemon-less
artifact: without `shoesd` the installed app offers no install and quietly
runs `SimulatedEngine`, which reports Connected and tunnels nothing. On
Windows the MSI checks before jpackage runs (`VerifyStagedDaemon`, since an
MSI cannot be opened afterwards to check) and wants `wintun.dll` staged as
well. Every Windows packaging build refused until shoes 0.5.2, which published
`shoesd-windows-x86_64.tar.gz` and `-arm64`; `daemonAssetName` names them, so
Windows now packages a real daemon. An asset must stay named only while the
pinned release carries it — `:desktopApp:run` depends on
`prepareAppResources`, which depends on the download, so a name with nothing
behind it 404s every development run rather than only failing packaging. That
guard is
keyed on the OS, not on whether this host's *architecture* has a release asset
— so packaging on an Intel Mac, or on a Linux architecture outside
x86_64/arm64, fails by design. Keying it on the asset would let exactly those
hosts ship the fake VPN the guard exists to refuse. `:desktopApp:run` is
unaffected; it does not package.

Everything that reads a finished app image — `runDistributable` and, on macOS,
`packageDmg` — takes an explicit dependency on that image's repair, because
`finalizedBy` does not order a finalizer ahead of the finalized task's own
consumers. Losing that race used to be sticky: Gradle fingerprints file
content, not POSIX modes, so a later chmod leaves the built artifact
`UP-TO-DATE` and the bad copy in place. A build directory that predates this
wiring will not repair itself — run `clean` once.

## Key Technical Decisions

- **shoes (Rust) as VPN engine** — ~14 MB extension executable on iOS, 7.5 MB mapped (vs 77 MB for libXray), 11 MB AAR on Android
- **No engine code in shared KMP** — shoes integrates at app level. `shared` generates YAML config strings only
- **iOS: pure Swift Network Extension** — no Kotlin/Compose in the NE (memory budget)
- **Swift Export** (Kotlin 2.5) — closure-based factory for iOS bridge (no ObjC interop)
- **Config format: YAML** — shoes consumes plain YAML with TUN fd embedded
- **Encrypted DNS** — configurable DoH providers (Cloudflare/Google/Quad9) plus one custom resolver (Plain UDP / DoT / DoH, IP-literal only) via the sealed `DnsChoice`; emitted in shoes YAML `dns:` section (custom entries may add `server_name`). Honoured by the TUN datapath since shoes 0.2.18 (before that the block was parsed and ignored — `docs/shoes-upstream-issues.md` issue 4); DoH URLs must stay IP-based, as a hostname URL without `bootstrap_url` is rejected at config load in TUN mode. On iOS the selected provider's `ip`/`secondaryIp` travel to the extension in the App Group's `dns-servers.txt` (written beside `config.yaml` by `writeConfig`), which `makeNetworkSettings` advertises as the tunnel's `NEDNSSettings` — Cloudflare when the file is missing; Android advertises the same value via `addDnsServer`
- **On Linux the daemon picks a DNS backend at startup** — systemd-resolved
  where it is running (Fedora, Ubuntu), configuring the *tunnel's* link with a
  `~.` routing domain so nothing else competes for it, and a backed-up
  `/etc/resolv.conf` rewrite with an inotify watcher everywhere else (Debian,
  openSUSE, a default Arch install), because NetworkManager and `netconfig`
  both rewrite that file on their own schedule. Which one was chosen is
  logged, not inferred by the client.
- **Routing is server-side** — client blocks private IPs and routes everything else to proxy
- **One engine, one config format** — shoes on all three platforms
- **Kermit** for multiplatform logging
- **Adaptive layout by window size class** — `rememberLayoutMode()` in
  `sharedUI/.../layout/LayoutMode.kt` maps `currentWindowAdaptiveInfoV2()`
  (`material3-adaptive`, common code, so iOS and a future desktop client get it
  unchanged) to `WidthMode` (Wide at ≥ 600 dp) × `HeightMode` (Short below
  480 dp). `MainScreen` composes the node bar plus a modal sheet at compact
  width and a two-pane status | server-list `Row` at wide width, where the bar
  and sheet are not composed at all and the add button moves into the panel
  header; `StatusPane` puts the power button beside the read-out at short
  height. Never branch on orientation, platform or device type — a tablet in
  portrait is wide, a flip phone in landscape is a phone. Hinge postures
  (tabletop, book, cover screens) are out of scope. The server pane is sized
  from the available width rather than a fraction, so a 700 dp foldable still
  gets its full 420 dp; forms and the log actions cap at `ContentMaxWidth`
  (640 dp) and centre.
- **A wide window is not on its own enough for the two-pane split** —
  `fitsTwoPane` in `screen/TwoPaneFit.kt` (pure, tested) also demands room for a
  280 dp pane beside the status pane's minimum, and that minimum depends on both
  the height arrangement and the **system font scale**: 268 dp tall, but 492 dp
  short at scale 1.0 — where the read-out sits beside the power button — and
  more as the font grows, since that read-out is sp-sized content. Both widths
  are measured *inside* the insets: a phone in landscape can spend 90 dp on a
  cutout and a nav bar. A landscape window under 772 dp of content keeps the
  node bar and the sheet, as does any landscape phone at font scale 2.0;
  reserving the tall figure there measured the read-out at zero width, and
  reserving the scale-1.0 figure wrapped the tunnel ping one glyph per line.
  `StatusPane` shrinks the power button (never below 120 dp) rather than let a
  tight window clip it, the short read-out scrolls rather than lose its bottom
  rows behind the node bar, and the tall read-out's fixed offsets are derived
  from the text's line heights, so they scale with the font instead of
  overlapping at an accessibility font size.
- **DNS and the engine log live in Settings** — the main screen's corner icon
  opens `SettingsScreen`, which holds the `DnsChoice` selector and the way in
  to `LogsScreen`. Back from Logs returns to Settings.
- **kotlinx.serialization** for all JSON serialization — no Gson/Moshi
- **Desktop drives a privileged daemon, not an in-process engine** —
  `shoesd` runs as root under launchd or systemd, owns the tunnel device,
  routes and DNS, and is reached over gRPC on a Unix domain socket
  authenticated by peer credentials. The tunnel outlives the app, so closing
  the window does not drop the VPN and a relaunch adopts the running session.
  The app bundles the binary but never executes it from the bundle —
  `shoesd install`, raised through `pkexec` on Linux and the administrator
  dialog on macOS, copies it somewhere root-owned first, because a root daemon
  running from a user-writable path is a privilege escalation. `selectEngine`
  in `Main.kt` is the only place that branches on the operating system, and
  `hasDaemon` is its list. `DaemonChannel` picks epoll or kqueue by
  asking Netty which loaded rather than by reading `os.name` — grpc-java's own
  Unix-socket provider is epoll-only, so naming the transport is what lets one
  code path serve both — and falls back to the JDK's own AF_UNIX channel
  (Netty's `NioDomainSocketChannel`) where neither loaded.
  **Windows is the same design, not a different one**: `shoesd` as a
  `LocalSystem` service, the same gRPC on an AF_UNIX socket (Windows 10 1803+)
  through that NIO branch — measured: `DaemonChannelTest` completes an RPC on
  Windows 11. Not a named pipe, because grpc-java and Netty have no pipe
  transport. The socket lives at `%ProgramFiles%\shoesd\shoesd.sock` because
  a standard user cannot create anything there, where `%ProgramData%` would
  let one pre-create `shoesd\` and squat the socket; a client-side owner
  check was the alternative and cannot be done robustly (no SID lookup in the
  JDK, localised account names). Install is UAC via `Start-Process -Verb
  RunAs` (`UacElevation`, script in `resources/daemon/uac-install.ps1`), which
  cannot capture the child's output, so a failure is reported by exit code and
  1223 means the prompt was dismissed. The daemon shipped in shoes 0.5.2,
  against the contract in `docs/shoes-agent-prompt-windows-daemon.md`; the
  client here has been measured against a Rust tonic server over AF_UNIX, not
  yet against that released `shoesd.exe`. Two gaps are
  recorded rather than fixed, both
  single-client posture: an adopted session (the app relaunched over a tunnel
  that was already running) shows frozen counters, because the status watch
  sees the session but `WatchStats` only starts from this client's own
  `start()`; and the state mapping trusts an in-stream `STOPPED("requested")`
  as this client's own stop, so a second client (the daemon's own CLI)
  stopping the session leaves this UI reporting Connected. The vendored
  `daemon.proto` sets no `option java_multiple_files`, so protoc nests every
  message under a `DaemonOuterClass` wrapper; `DaemonTypes.kt` aliases the
  nested types back to their plan-level names and deletes wholesale if a
  future shoes release adds that option. See
  `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md` and
  `docs/superpowers/specs/2026-09-04-linux-daemon-engine-design.md`.
- **The desktop app runs on JetBrains Runtime 21, and ships it** — pinned by
  `desktopRuntimeJdk` in the catalog and resolved as a `JvmVendorSpec.JETBRAINS`
  toolchain in `desktopApp/build.gradle.kts`, which sets `compose.desktop`'s
  `javaHome` (covering `run`, `jlink` and `jpackage`) and the hot-reload run
  tasks' `javaLauncher`. This is a **vendor** choice, not a version one: only
  JBR reads the X11 `Xft.dpi`/XSETTINGS scale factor. Every stock build
  measured — Corretto 17/24, Temurin 17, GraalVM 25, distro OpenJDK 25 —
  reports scale 1.0 on a fractionally-scaled Linux desktop, so Compose takes
  density 1.0 and the UI renders at roughly half size; JBR reports 2.0 and the
  window comes out as asked. `sun.java2d.uiScale` is no substitute — X11 stores
  the scale as an `int`, so a fractional value silently truncates to 1. Since
  jpackage jlinks this runtime into the installer, the build machine's choice
  is what every end user gets; their own JDK is never consulted. **21, not
  25**, because `sun.misc.Unsafe`'s memory-access methods are terminally
  deprecated from JDK 24 and the `ksafe` → `datastore` chain (the reason
  `modules("jdk.unsupported")` is there) depends on them; not 17, because that
  JBR line's last release was 2025-02. macOS and Windows resolve HiDPI
  correctly on stock JDKs, so this is a Linux fix that the other two inherit
  harmlessly. `settings.gradle.kts` applies the foojay resolver so a machine
  without JBR provisions it rather than failing configuration.

## Coding Conventions

- Package: `com.github.kvn.engine` (shared), `com.github.kvn` (sharedUI)
- JVM target: Java 17 — including `desktopApp`, whose bytecode target is
  deliberately independent of the JBR 21 it runs on and ships
- Min Android SDK: 24, Compile SDK: 37, Target SDK: 36
- Compose Material 3 theming with Material Kolor
- ktlint + detekt pre-commit hook

## shoes FFI API

```c
// iOS C API (shoes.h) — KVN does not call it directly; ShoesEngine in the
// ShoesTunnel package does. Listed so a header diff can be read against it.
int shoes_init(const char *log_level);
long shoes_start(const char *config_yaml,              // device_fd from the YAML; no stopped callback
                 ProtectSocketCallback protect_callback,
                 ShoesTrafficCallback traffic_callback);
long shoes_start_with_fd(const char *config_yaml,      // since 0.2.15; the package's entry point
                         int device_fd,                // overrides/fills the YAML's device_fd
                         ProtectSocketCallback protect_callback,
                         ShoesTrafficCallback traffic_callback,
                         ShoesStoppedCallback stopped_callback);  // since 0.2.16; may be NULL
// ShoesStoppedCallback(const char *reason): once, from a worker thread, when the
// engine stops without shoes_stop — reason or NULL; never for a requested stop or
// a failed start; shoes_is_running() is already false; must not block.
int shoes_stop(long handle);                      // since 0.2.18: 1 = descriptor released,
                                                  // 0 = timed out — prefer leaking the fd to closing it
bool shoes_is_running(void);
const char *shoes_get_version(void);
int shoes_set_log_file(const char *path);         // since 0.5.2 the engine rotates this
                                                  // itself at 4 MiB to `<path>.1`
int shoes_set_log_level(const char *log_level);   // init reads the level once; this changes it live
const char *shoes_max_log_level(void);            // since 0.5.2; the build's ceiling, static,
                                                  // do not free. "info" in every published build,
                                                  // so setLogLevel("debug") is accepted and does nothing
int shoes_network_changed(void);                  // rebinds UDP tunnel endpoints in place
char *shoes_get_last_error(void);
char *shoes_get_stats(void);                     // JSON counters; NULL without control-stats
void shoes_free_string(char *ptr);               // frees both of the above
```

```kotlin
// Android JNI — `com.shoesproxy.ShoesNative`, from the AAR, not a file in this repo
object ShoesNative {
    external fun init(logLevel: String): Int
    external fun start(configYaml: String,
                       protectCallback: SocketProtector,
                       trafficCallback: TrafficListener): Long
    external fun stop(handle: Long): Boolean   // since 0.2.18: false = engine may still
                                               // read the TUN fd — leak it, don't close it
    external fun isRunning(): Boolean
    external fun getVersion(): String
    external fun getLastError(): String?
    external fun setLogFile(logPath: String): Int   // since 0.5.2 shoes rotates it at 4 MiB to `.1`
    external fun setLogLevel(logLevel: String): Int
    external fun maxLogLevel(): String    // since 0.5.2; the build's ceiling, "info" as published
    external fun networkChanged(): Int
    external fun getStats(): String?      // JSON; null without control-stats or on a failed read
}
```

## shoes Configuration Reference

Official docs: https://github.com/cfal/shoes — see `CONFIG.md` and `examples/`

### Security Rules (Never Violate)
- Never open a local SOCKS/HTTP proxy listener — this is the vulnerability KVN exists to fix
- Use encrypted DNS (DoH) when available — prevents proxy hostname leaking to local ISP
- Always include private IP CIDR deny rules (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `127.0.0.0/8`, `169.254.0.0/16`, `::1/128`, `fc00::/7`)
- TUN-only mode — no inbound listeners in generated configs
- Prefer VLESS + TLS/REALITY with `vision: true`
- Supported protocols are VLESS(+REALITY), Hysteria2, AmneziaWG 2.0/3.0/3.1, Shadowsocks 2022,
  NaiveProxy, mieru and plain WireGuard. VMess and Trojan were removed as structurally unviable
  (VLESS supersedes VMess; Trojan is TLS-in-TLS detectable), and Shadowsocks accepts only
  `2022-blake3-*` ciphers. Do not reintroduce them without revisiting that decision.
- Hysteria2 is QUIC-native: its TLS options go in a `quic_settings:` block beside
  `protocol:`, never in a wrapping TLS layer, and shoes rejects `transport:`/`tcp_settings:`
  for it. Port hopping is modelled: a `hysteria2://` authority may carry the multi-port
  form (`host:20000-50000`, `host:1234,5000-6000`), which becomes a `port_hopping:` block
  beside `password:`. shoes accepts it only with a literal IP in `address` — Android
  resolves before generating the config, iOS does not and rejects such a config up front.
  No interval is written: the authority carries none, so shoes' default (30 s, floor 5 s)
  stands. There is still no Brutal congestion control.
- AmneziaWG 3.1's `random_trailers` must match the server; one-sided, the handshake
  fails in the direction that grew. shoes recovers on its own — it flips the setting
  after 15 s without a handshake and alternates until one works — so a mismatch costs
  a delay, not an outage. `disable_cookies` only changes what this peer sends, so the
  two ends need not agree. Both default to off and are written by omission.
- AmneziaWG 3.1 only carries traffic reliably from shoes 0.2.13, which moved the awgtun
  pin past v0.9.0: before it, a data packet could be misparsed as a handshake (~3.5% of
  received packets dropped with Amnezia's own generator ranges), and a production `I1`
  chain padded to a TLS record's size was rejected at config load by an invented 1000-byte
  cap. KVN passes `I1`-`I5` through as opaque strings, so neither needed a client change.
- Since shoes 0.2.17 the AmneziaWG receive path survives recv errors (an `EMSGSIZE`
  echo of an oversized send is logged, shrinks the trailer window and the loop
  continues), and a receive path that produces nothing but errors for ~5 s stops the
  engine with a reason — the iOS stopped callback fires, Android sees
  `shoes_is_running()` go false with the reason in `shoes_get_last_error`. Before
  0.2.17 that failure left the engine claiming healthy over a deaf tunnel
  (`docs/shoes-upstream-issues.md`).
- shoes 0.2.19 sizes the AmneziaWG receive window apart from the send buffer and
  per platform, roughly tripling download (47.5 → ~136 Mbit/s at 26 ms RTT). The
  window is the ceiling on download — `window / RTT`, never auto-tuned — and it
  costs real memory: unlike the other buffers it goes fully resident under a
  sustained transfer. **Android takes 1 MiB** (a `VpnService` has an ordinary
  heap, no jetsam); **iOS stays at 256 KiB** — the budget is keyed off a
  `network-extension` build feature rather than `target_os`, so the macOS
  extension slice stopped silently taking desktop's 4 MiB.
- shoes 0.2.20 corrects 0.2.19 on the send side: the send buffer is the same
  `window / RTT` ceiling on *upload*, and what made raising it measure worse
  (49 → 16.6 Mbit/s) was never pacing in the abstract. smoltcp dumps an opened
  window into the tunnel's 256-slot outbound channel in one poll, the channel
  overflowed, and the stack's own dropped segments read back to Cubic as path
  congestion — the outbound drops KVN measured on the Pixel under aggregate
  load. The virtual device now refuses transmit tokens past the channel's free
  slots, so a burst waits in the socket buffer instead of being dropped, and the
  send window scales per platform like the receive window: **512 KiB on
  Android**, 1 MiB desktop, 256 KiB in a Network Extension. Single stream at
  24 ms measured 56 / 102 / 136 / 156 Mbit/s at 256 KiB / 512 KiB / 768 KiB /
  1 MiB with zero drops at every size. Android's worst case at 256 bulk
  connections is now 432 MiB allocated — but the send buffer, unlike the receive
  window, is lazy, resident only to the extent an upload fills it. Neither has a
  config knob; shoes' ROADMAP carries measuring them on a low-RAM device.
- A full-size AmneziaWG packet reaches the wire at `mtu + S4 + 60` bytes, and
  S4 is never clamped against the MTU. Amnezia's generator pairs `MTU = 1420`
  with `S4` drawn up to 27, so an imported config silently fragments every large
  packet at S4 ≥ 21. shoes 0.2.20 warns at startup when the sum crosses 1500;
  KVN's parser passes `MTU` through verbatim (default 1280) and does not, so an
  imported Amnezia config can cross it without a word from the UI. Keep
  `mtu ≤ 1440 - S4`. Separately, with `RandomTrailers` on, `S1`–`S4` should be
  equal *on the server*: unequal values trip a classifier defect in unpatched
  amneziawg-go peers that drops ~3.5% of transport packets
  (amnezia-vpn/amneziawg-go#183). shoes is immune in both directions, but only
  one end of a tunnel is ever shoes.
- shoes 0.2.20 also stops a stalled AmneziaWG drain loop from reading as an idle
  tunnel. The liveness watchdog sampled demand from a counter the drain loop
  itself incremented, so a loop that stopped took the watchdog's evidence with
  it — the ten-minute emulator stall KVN reproduced, with the app reporting
  Connected over a tunnel carrying zero bytes. Demand is now counted at the
  netstack's push site, delivered or dropped. Same release caps UDP sessions
  (`initiate_udp` had no ceiling, so a QUIC-heavy page could allocate without
  limit against the extension's ~50 MB kill), stops the UDP send loop
  discarding datagrams it had already dequeued, and lets the netstack exit when
  its tunnel is gone rather than polling smoltcp at 100 Hz forever — a wakeup
  source that never stopped, on a phone.
- WireGuard and AmneziaWG configs are stored as their `.conf` text in
  `SavedConfig.shareLink` and edited through `WireGuardFields` (the protocol
  dropdown offers both), not the share-link form. `writeWireGuardConfig` is
  the mirror of `parseWireGuardConfig` and the third place the
  write-by-omission rule applies, after the parser and `ShoesConfigGenerator`.
  A config with every obfuscation field at its default writes plain WireGuard
  — that is how one form serves both protocols with no version selector. The
  form validates what shoes would otherwise reject at load: 32-byte keys,
  `S1`–`S4` ≥ 12 under `HeaderProtectionKey`, number-or-range shapes, and the
  AmneziaWG size bounds — every 2.0 size is 16-bit where the reference parses
  it, `Jc` stops at the kernel module's 128, and with junk on `Jmin` must not
  exceed `Jmax`, which must not exceed `mtu + S4 + 32`, the tunnel's own
  largest datagram. The constants and the arithmetic live on
  `AmneziaWgConfig`; the form reads them so the message lands at the field
  rather than arriving as a tunnel that will not start. Not the ranges
  Amnezia documents, which are narrower than what real servers issue — `S2`
  above 255 is ordinary.
- mieru is TCP-only in shoes — its UDP transport, session multiplexing, low-entropy
  encoding, port ranges and 0-RTT handshake are refused rather than ignored. KVN reads
  the `mierus://` simple link (the `mieru://` standard link is base64 protobuf and is
  refused with the command that produces the readable form); `port` and `protocol`
  repeat there and pair by position, so the first TCP pair is what gets used. The
  purely local settings a link may carry — `multiplexing`, `handshake-mode`, `mtu`,
  `traffic-pattern` — are dropped, not rejected: they shape this client's own
  behaviour, not the wire, and `multiplexing` defaults to on, so rejecting it would
  refuse nearly every real link. mieru derives its key from the password, the username
  and the clock rounded to two minutes, so more than ~4 minutes of skew means no
  connection at all.
- shoes 0.2.14 reports runtime counters as JSON via `shoes_get_stats()` /
  `ShoesNative.getStats()`, freed with `shoes_free_string`. The one figure the traffic
  callback does not already deliver is a live connection count; the per-outbound entries
  shadow the totals while KVN generates one outbound per tunnel. A null return is not a
  verdict on the build — a library without `control-stats` returns null always, but so
  does a momentary allocation failure, so poll rather than latch. Unknown keys must be
  ignored: shoes documents that later releases may add them.
- Do not fabricate config fields not in shoes documentation

## Dependencies (libs.versions.toml)

`gradle/libs.versions.toml` is the source of truth; this table is a summary
and goes stale between updates — check the catalog before relying on a number.

| Library | Version | Purpose |
|---------|---------|---------|
| Kotlin | 2.5.0-Beta2 | Language (Swift Export). A deliberate prerelease pin: the whole build, tests and gate are green on it, and the Compose compiler plugin ships from the same release, so it moves in step |
| AGP | 9.4.1 | Android build (built-in Kotlin) |
| Gradle | 9.8.2 | Build tool. The wrapper pins `distributionSha256Sum`, so a version bump needs the published checksum passed to the `wrapper` task — it refuses rather than dropping the pin |
| Compose Multiplatform | 1.12.2 | UI framework |
| Material 3 | 1.12.0-alpha03 | Compose Material — tracks `compose-multiplatform` as closely as upstream publishes; `1.12.0-alpha03` is still the newest release in the 1.12 line, so it lags 1.12.2 by design — the next one published is 1.13.0-beta01, which belongs with compose-multiplatform 1.13 |
| kotlinx-serialization | 1.12.0 | JSON serialization |
| kotlinx-coroutines | 1.11.0 | Async |
| kotlinx-datetime | 0.8.0 | Timestamps |
| Ktor | 3.6.0 | HTTP client |
| Kermit | 2.2.0 | Logging |
| Multiplatform Settings | 1.3.0 | Key-value storage |
| Androidx Lifecycle | 2.11.0 | ViewModel/lifecycle |
| Androidx Navigation3 | 1.2.0 | Navigation |
| Material Kolor | 5.0.1 | Dynamic theming |
| KSafe | 3.3.0 | Secure storage |
| detekt / ktlint-gradle | 1.23.8 / 14.2.0 | Static analysis |
| grpc / netty | 1.85.1 / 4.2.19.Final | Desktop daemon transport. Applied as `platform(libs.netty.bom)`: grpc-netty pulls `netty-handler` and `netty-codec-http2` transitively and pins them to what it was built against, so bumping the catalog alone moves only the native-transport artifacts we name and leaves the modules carrying the published advisories behind |
| material3-adaptive | 1.3.0 | Window size class (`currentWindowAdaptiveInfoV2`) |
| shoes | 0.8.0 | VPN engine (AAR via Gradle; iOS via the `ShoesTunnel` Swift package, pinned in the Xcode project); the same release also names the `shoesd-<os>-<arch>.tar.gz` daemon assets the desktop fetch uses |
| desktopRuntimeJdk | 21 | JetBrains Runtime the desktop app runs on and bundles — not a dependency, a toolchain pin |

## Static analysis gate

A pre-commit hook runs the gate on every commit. The hook is installed
automatically by `./gradlew build` / `check` / `assemble` / `test`
(idempotent — a no-op if already up to date).

It is **two** invocations, not one:

```bash
./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt
```

`build-logic` is an *included build*, so a root `ktlintCheck detekt` does not
reach it. Running only the root command and concluding the gate is green is a
reliable way to be surprised at commit time — and `build-logic` is where the
build's logic lives, so it is exactly the code that needs checking.

**On hook failure:**

1. **Auto-fixable issues (whitespace, indentation, import order, trailing
   commas):** run `./gradlew ktlintFormat`, then `git add -u` to re-stage the
   auto-fixed files, then re-commit.
2. **Rule violations that ktlintFormat does NOT auto-fix** — including
   `no-wildcard-imports`, `no-unused-imports`, `package-name`, and most
   detekt code smells (`MagicNumber`, `LongMethod`, `TooGenericExceptionCaught`,
   etc.): no auto-fix available. Read the failure output (file:line:rule)
   printed by the hook, or open the detekt report at
   `<module>/build/reports/detekt/detekt.html`, fix by hand, re-stage, commit.
3. **Never bypass with `--no-verify`.** If the gate is wrong, fix the gate;
   if you can't figure out the right fix, stop and ask.

**Baseline policy:** existing violations are absorbed into per-module
baseline files at `<module>/config/baselines/`. Only
`./gradlew regenerateAnalysisBaselines` should regenerate baselines, in a
deliberate "paying down debt" commit — never silently drift them.

That task regenerates *every* module, including ones whose gate was already
green, so read its output before staging. It currently produces a
`desktopApp/config/baselines/` that did not previously exist and contains
nothing but generated protobuf and gRPC DSL code (`DaemonOuterClass`, the
`*Kt.kt` builders) that the check task does not scan. Committing it would
absorb findings nothing was reporting and mask later ones in hand-written
`desktopApp` source, so delete it rather than stage it. Baselines that shrink
are fine: that is debt paid down.

The ktlint baseline keys each suppression by file + line + column, so inserting
or deleting lines in a baselined file un-anchors every entry below the edit and
reddens the gate on violations that were already absorbed. That is not new debt.
Before assuming it is, compare finding counts per rule against the baseline: if
current ≤ baseline for every rule, regenerate and prove it by diffing the
baselines with `line=`/`column=` stripped. If a count went up, that is real new
debt in the new code — fix it rather than letting regeneration absorb it.
detekt's baseline is ID-based and does not have this failure mode.

## Server latency display

The latency value shown in the server-list bottom sheet is the **TCP
connect RTT** to the server's `host:port`, not VLESS-tunnel RTT. The
probe opens a socket and closes it — we don't speak VLESS, and we
don't include the TLS handshake (Ktor's multiplatform TLS in 3.4.3
doesn't expose a clean "handshake done" signal that survives the
probe's narrow socket lifetime, and a bare TCP connect already
differentiates working / unreachable / slow servers). This is what
TCP-ping mode in v2ray-genre clients (NekoBox et al.) does.

DNS resolution happens up front, outside the timed window, so the
measurement is pure SYN/SYN-ACK/ACK. Without that, shared upstream
resolvers serialise parallel probes and inflate the numbers,
producing suspiciously-similar values across servers and wide
refresh-to-refresh variance.

The latency probe runs only when the VPN is disconnected (probing
while connected would tunnel the probes through the active server,
inflating the numbers misleadingly). Auto-runs on app launch and on
each connect → disconnect transition (debounced + skipped if a probe
round finished within the last 30 s); also available on demand via
the refresh button in the bottom-sheet header.

## License

MIT
