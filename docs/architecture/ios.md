# iOS

The app and the Network Extension are two processes: the app hosts the
Compose UI through Swift Export, the extension is pure Swift and runs the
engine. Nothing Kotlin goes into the extension — its memory budget is
15-50 MB.

### Swift Export bridge (Kotlin 2.5)

Configured in `sharedUI/build.gradle.kts` as `export { swift { } }` inside
`kotlin { }`, holding `rootPackage` and an `xcodeIntegration { }` block. That
block replaced `swiftExport { flattenPackage = ... }`, which Kotlin 2.5.0
deprecates, 2.5.20 makes an error and 2.6.0 removes; configuring both is a
build error rather than one silently winning, so there is no overlap period
to sit in. The integration is explicit now because an exported module need
not be the one Xcode consumes — without `xcodeIntegration` nothing embeds.
`rootPackage` is what lets Swift write `MainViewController(...)` rather than
`com.github.kvn.MainViewController(...)`. `moduleName` is left unset, so the
module keeps its derived name `SharedUI`, which is what `iosApp.swift`
imports. The task the Xcode build phase invokes is unchanged —
`:sharedUI:embedSwiftExportForXcode` — because its name is composed from the
extension's own constant and did not move with the DSL. The DSL is
`@ExperimentalSwiftExportDsl` and opted into at the call site.

**Compose is hidden from the export.** Swift Export exports an `api`
dependency whole, plus whatever any dependency's types leak into our public
API, and `sharedUI` has all of Compose as `api`. The Swift it generates for
Compose does not compile, as of Kotlin 2.5.0:

- [KT-89700](https://youtrack.jetbrains.com/issue/KT-89700): an overridden
  `operator` function, reached through `lifecycle-viewmodel`;
- [KT-85660](https://youtrack.jetbrains.com/issue/KT-85660): a member named
  `Type`, in `ui-graphics`.

So the `xcodeIntegration { }` block sets Compose to
`SwiftExportVisibility.HIDDEN`, which leaves an empty stub for each type our
API mentions. A declaration that uses such a stub compiles in Swift and traps
when called, so what Swift calls must not mention Compose. When a new
dependency's generated Swift fails to compile, hide it the same way.

Only an Xcode build compiles the generated Swift: `:shared:allTests` and
`:sharedUI:build` stop at the Kotlin, and passed throughout while the app did
not build. The check is the `xcodebuild` line in `AGENTS.md`.

The bridge uses a **closure-based factory pattern**. It predates Kotlin 2.5.0,
where a Swift class can implement a Kotlin interface by inheriting from
`KotlinBase`:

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
