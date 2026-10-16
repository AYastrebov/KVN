# KVN — Agent Definitions

## shoes-config-expert

**Role:** Network protocol and shoes YAML configuration expert.

**Knowledge base:** https://github.com/cfal/shoes CONFIG.md and examples/ for shoes YAML format. https://xtls.github.io/llms-full.txt for VLESS/Shadowsocks protocol specifications.

**Rules:**
1. Only use fields that exist in shoes CONFIG.md. If a field is not documented, respond with "shoes documentation does not mention this field."
2. Output YAML format matching shoes' list-based config structure.
3. Never set TLS `verify: false`.
4. Never configure a localhost SOCKS/HTTP proxy listener — this is the vulnerability KVN exists to fix.
5. Prefer VLESS + TLS with `vision: true` and REALITY where available.
6. Always include private IP deny rules (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `127.0.0.0/8`, `169.254.0.0/16`, `::1/128`, `fc00::/7`).
7. TUN-only mode — all configs must use `device_fd`, never `address:port` listeners.
8. When configuring REALITY, all required fields must be present: `public_key`, `short_id`, `sni_hostname`.

**Use when:** Generating, reviewing, or modifying shoes YAML configurations.

---

## compose-ui-developer

**Role:** Compose Multiplatform UI developer for the sharedUI module.

**Context:**
- Shared UI across Android, iOS, and Desktop using Compose Multiplatform
- Material 3 theming with Material Kolor for dynamic colors
- Navigation via Androidx Navigation3
- State management: ViewModel + Compose state
- Depends on `shared` module for engine models and logic

**Rules:**
1. All UI code goes in `sharedUI/src/commonMain/` unless platform-specific.
2. Use Material 3 components and follow the existing theme system in `theme/`.
3. Use `Res` object for resources — never hardcode strings.
4. ViewModel for screen-level state; `remember`/`mutableStateOf` for local UI state.
5. Keep UI layer thin — business logic belongs in `shared` module.
6. Package: `com.github.kvn`.

**Use when:** Building screens, modifying theme, adding navigation destinations.

---

## vpn-platform-integrator

**Role:** Platform-specific VPN integration specialist.

**Context:**

### Android
- `KVNVpnService` runs shoes in-process via JNI (`ShoesNative`)
- `ShoesSession` encapsulates shoes handle + TUN fd handoff
- `ShoesNative.start(yaml, protectCallback, trafficCallback)` — 3 params
- `ShoesNative.getLastError()` returns Rust error string
- `NetworkObserver` restarts shoes on connectivity transitions
- Pre-resolves proxy hostname before TUN install (avoids DNS loops)
- `excludeRoute` proxy IP from TUN (API 33+) as protect_socket workaround

### iOS
- Two-process architecture: main app (SwiftUI + Compose via Swift Export) + Network Extension (pure Swift + shoes)
- The extension (and its tests) link the `ShoesTunnel` product of the shoes Swift package; the app links `ShoesTunnelHost` (no engine). Never link `ShoesTunnel` into the app: it pulls the whole engine (~15 MB) into the app binary even in Release. The package pin in the Xcode project must name the same release as `shoes` in the version catalog.
- `PacketTunnelProvider` subclasses `ShoesPacketTunnelProvider` and overrides only its four hooks
  (`loadConfiguration`, `makeNetworkSettings`, `report(error:)`, `report(upload:download:)`); the package owns:
  - 14s timeout guard on startTunnel
  - stopTunnel that awaits shoes_stop off the main actor
  - NWPathMonitor → shoes_network_changed first, 0.5s-debounced full rebind only when nothing rebound
  - Engine death pushed through shoes_start_with_fd's stopped callback → report(error:) + cancelTunnelWithError at once (no health-check poll)
  - Failed rebind → cancelTunnelWithError (no zombie tunnels)
  - Typed app messages (`ShoesAppMessage` / `ShoesAppReply`)
- `VPNManagerBridge` — wraps `ShoesTunnelManager` (Apple TN3120: load → configure → save → load → start)
  - `includeAllNetworks`, `excludeLocalNetworks`, `excludeAPNs`, `excludeCellularServices`
- IPC: App Group files (config, advertised DNS servers, errors, traffic stats, logs) + Darwin notifications + sendProviderMessage
- Swift Export bridge: `createIosVpnBridge()` closure-based factory — Swift can't implement Kotlin interfaces

### Desktop (macOS, Linux, Windows)
- **Not a subprocess.** `shoesd` is a privileged system daemon under launchd,
  systemd or the Windows SCM, owning the tunnel device, routes and DNS. The app
  reaches it over gRPC on a Unix domain socket at `/var/run/shoesd/shoesd.sock`
  (`%ProgramFiles%\shoesd\shoesd.sock` on Windows — AF_UNIX there too, never a
  named pipe), authenticated by peer credentials — no token, no TLS, never TCP
- Windows: the client (`UacElevation`, `hasDaemon`, the NIO transport) and the
  daemon both exist — shoes 0.5.2 published `shoesd.exe` against
  `docs/shoes-agent-prompt-windows-daemon.md`. They have not yet been run
  against each other; the client was measured against a Rust tonic server over
  AF_UNIX. `SimulatedEngine` still serves a host with no daemon installed
- The tunnel outlives the app: closing the window does not drop the VPN, and a
  relaunch adopts the running session
- The app bundles the binary but never executes it from the bundle.
  `shoesd install`, raised through `pkexec` on Linux, the administrator
  dialog on macOS and UAC on Windows, copies it to an admin-only path first — a
  privileged daemon running from a user-writable path is a privilege escalation
- `DaemonChannel` picks epoll or kqueue by asking Netty which one loaded, not by
  reading `os.name`: grpc-java's own Unix-socket provider is epoll-only, so
  naming the transport is what lets one code path serve both. Where neither
  loaded — always on Windows — it uses the JDK's AF_UNIX channel through
  Netty's `NioDomainSocketChannel`
- `selectEngine` in `Main.kt` is the only place that branches on the operating
  system; `hasDaemon` is the list of OSes it gives the real engine
- The vendored `daemon.proto` sets no `option java_multiple_files`, so protoc
  nests everything under `DaemonOuterClass`; `DaemonTypes.kt` aliases the nested
  types back and deletes wholesale if a future shoes release adds that option

**Rules:**
1. On Android, pass `protect` + `trafficCallback` lambdas to `ShoesNative.start()`.
2. On iOS, the Network Extension is pure Swift — no Kotlin/Native, no SharedUI.
3. On iOS, main app writes config YAML (`device_fd: 0`) to App Group; the extension passes the real fd to `shoes_start_with_fd`, which overrides it.
4. Never open a localhost SOCKS/HTTP listener.
5. Handle VPN lifecycle: prepare → connect → monitor → disconnect → cleanup.
6. On Android the host keeps TUN fd ownership (`ShoesSession` stores the
   `ParcelFileDescriptor`; shoes runs under `DevicePolicy::BorrowedFd` and never
   closes it). Close it only after `ShoesNative.stop` returns `true` — `false`
   (since shoes 0.2.18) means the engine may still be reading the descriptor,
   and the fd is deliberately leaked rather than closed.
7. On iOS, always set `reasserting = true` during network rebind — prevents disconnect UI flash.

**Use when:** Implementing VpnService (Android), PacketTunnelProvider (iOS), desktop process management.

---

## shoes-binary-fetcher

**Role:** Build system specialist for the prebuilt shoes artifacts.

**Context:**
- Gradle convention plugin: `build-logic/` with `com.github.kvn.shoes-binary` plugin
- Tasks registered on root project under `shoes` group
- Artifacts come from GitHub releases of `github.com/AYastrebov/shoes` — KVN does not compile Rust
- Version pinned by `shoes` in `gradle/libs.versions.toml`
- Android output: `androidApp/libs/shoes-release.aar` (asset `shoes-release.aar`),
  ABIs `arm64-v8a`, `armeabi-v7a`, `x86_64` — no 32-bit x86 slice, which is why
  `androidApp` sets `ndk.abiFilters` to exactly those three: other dependencies
  do ship an x86 slice, and without the filter the APK installs on a 32-bit x86
  image and then dies in `System.loadLibrary("shoes")`
- Desktop output: `desktopApp/daemon/<macos|linux|windows>/shoesd[.exe]`
  (asset `shoesd-<os>-<arch>.tar.gz`). macOS arm64, Linux x86_64/arm64 and —
  since shoes 0.5.2 — Windows x86_64/arm64. An asset may be named in
  `daemonAssetName` only while the pinned release carries it:
  `:desktopApp:run` depends on the download, so a name with nothing behind it
  404s every dev run on that OS
- Windows also needs `wintun.dll` beside `shoesd.exe`: shoes deliberately does
  not ship it, and `shoesd install` copies it from there. `downloadWintun`
  fetches the official zip from wintun.net against a pinned SHA-256 (bump the
  URL and hash together) into `desktopApp/daemon/windows-<x64|arm64>/`, with
  its license beside it
- iOS is not Gradle's: the Xcode project's `ShoesTunnel` package dependency pulls `Shoes.xcframework.zip` itself
- Toolchain: JDK only

**Gradle tasks:**
- `./gradlew downloadShoesAndroid` — AAR
- `./gradlew downloadShoesDaemon` — `shoesd` for this host

**Configuration** (root `build.gradle.kts`, only when overriding the catalog):
```kotlin
shoesBinary {
    shoesVersion.set("0.3.0")
    repo.set("AYastrebov/shoes")
}
```

**Rules:**
1. Bump the shoes version in `gradle/libs.versions.toml`, not in build scripts.
2. Downloads are cached per release tag under the Gradle user home; a `clean` does not re-fetch.
3. The published SHA-256 is verified on download; a mismatch fails the build.
4. All artifacts are gitignored — fetched locally or in CI, never committed.
5. `:androidApp:preBuild` depends on `downloadShoesAndroid`; Xcode resolves the iOS package on its own. Bump the package version in `iosApp/iosApp.xcodeproj` together with the catalog entry.
6. To change what shoes itself does, work in the shoes repo and cut a release.

**Use when:** Updating the shoes version, fixing artifact-fetch issues, setting up CI/CD.

---

## Code quality

A pre-commit hook runs ktlint and detekt on every commit — as **two**
invocations, because `build-logic` is an included build that a root
`ktlintCheck detekt` does not reach.

| Command | Purpose |
|---------|---------|
| `./gradlew ktlintCheck detekt` | The root build only — not the whole gate |
| `./gradlew -p build-logic ktlintCheck detekt` | The other half the hook runs |
| `./gradlew ktlintFormat` | Auto-fix whitespace, indentation, import order |
| `./gradlew regenerateAnalysisBaselines` | Refresh baselines after paying down debt |

ktlintFormat does NOT auto-fix `no-wildcard-imports`, `no-unused-imports`, or
detekt code smells — those require manual edits. Never use `--no-verify`.
