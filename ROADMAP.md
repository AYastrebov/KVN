# KVN Roadmap

## Known defects

- [ ] **IPv6 bypasses the tunnel on Android.** `KVNVpnService` installs
      `0.0.0.0/0` and no `::/0`, so on a dual-stack network v6 traffic leaves
      over the physical interface carrying the real address while the app
      reports Connected — and Happy Eyeballs *prefers* v6, so it is the common
      path. This discloses the exit IP, which is the thing KVN exists to
      prevent. iOS is unverified. See `docs/known-issues-ipv6-leak.md` for the
      analysis and both fixes; the cheap one is to route v6 into the tunnel and
      let shoes drop it.

## Completed

### shared module
- [x] shoes YAML config generator for 7 protocols (VLESS, Hysteria2, Shadowsocks 2022, NaiveProxy, mieru, WireGuard, AmneziaWG 2.0/3.0/3.1)
- [x] Multi-protocol server profile models (all 7 protocols as `ServerConfig` sealed interface)
- [x] Share link parsers: `vless://`, `hy2://` (incl. the multi-port authority for port hopping), `ss://`, `naive+https://`, `mierus://`, WireGuard/AmneziaWG INI `[Interface]`/`[Peer]`
- [x] Dropped VMess and Trojan as structurally unviable (2026 review); saved links report the reason
- [x] `VpnState` sealed class with `Connected(uploadBytes, downloadBytes)`, sticky `Error(reason, cause)`
- [x] TLS / REALITY / None security layers
- [x] DNS provider selection (Cloudflare/Google/Quad9 DoH) — shoes resolves proxy hostnames via encrypted DNS
- [x] Private IP CIDR deny rules in all generated configs
- [x] 40+ unit tests (JVM + iOS simulator)

### Android VPN integration
- [x] `KVNVpnService` — full lifecycle: parse → resolve proxy host → install TUN → `excludeRoute` proxy IP → shoes start
- [x] `ShoesSession` — encapsulates shoes handle + TUN fd handoff, idempotent stop
- [x] `ShoesNative.start(yaml, protectCallback, trafficCallback)` — JNI with `TrafficListener` + `SocketProtector`
- [x] `ShoesNative.getLastError()` — surfaces Rust errors to Kotlin
- [x] `VpnStateHolder` — singleton `StateFlow<VpnState>` with traffic stats
- [x] `NetworkObserver` — restarts shoes on connectivity transitions
- [x] `ForegroundController` — foreground notification with state + server tag
- [x] VPN prepare intent flow (system permission dialog)
- [x] `excludeRoute` proxy IP from TUN (API 33+)
- [x] Pre-resolve proxy hostname before TUN install (avoids DNS loops)

### iOS Network Extension
- [x] `PacketTunnelProvider` — hardened `NEPacketTunnelProvider` in pure Swift
- [x] `ShoesTunnel` Swift package (shoes ≥ 0.2.16) — `ShoesPacketTunnelProvider` subclass in the extension, `ShoesTunnelHost` in the app, XCFramework via SwiftPM binary target
- [x] shoes C FFI behind `ShoesEngine`: `shoes_start_with_fd(yaml, fd, protect, traffic, stopped)`, `shoes_stop`, `shoes_is_running`, `shoes_get_last_error`
- [x] TUN fd via `packetFlow.value(forKeyPath: "socket.fileDescriptor")`
- [x] Config from App Group (`config.yaml` with `device_fd: 0`; the fd goes to `shoes_start_with_fd`)
- [x] Timeout guard (14s) on `startTunnel`
- [x] `stopTunnel` awaits `shoes_stop` off the main actor
- [x] Network change handling: `NWPathMonitor` → `shoes_network_changed()`; debounced full rebind only when nothing rebound in place
- [x] Sleep/wake: `wake()` → same recovery
- [x] Engine death pushed via the stopped callback → `report(error:)` + `cancelTunnelWithError` (replaced the 30 s health check)
- [x] Failed rebind → `cancelTunnelWithError` (no zombie tunnels)
- [x] Error reporting: `shoes_get_last_error()` → `tunnel-error.txt` in App Group → Darwin notification
- [x] Traffic stats: `traffic-stats.json` in App Group from shoes callback
- [x] `handleAppMessage` for ping/version/status queries

### iOS main app ↔ extension
- [x] Write YAML config to App Group from Kotlin (iosMain)
- [x] `VPNManagerBridge` — Apple TN3120 sequence: load → configure → save → load → start
- [x] `includeAllNetworks`, `excludeLocalNetworks`, `excludeAPNs`, `excludeCellularServices`
- [x] `disconnectOnSleep = false`
- [x] Observe tunnel status via `NEVPNStatusDidChange` (filtered by connection)
- [x] Read `tunnel-error.txt` from App Group → `VpnState.Error`
- [x] Swift Export bridge: `createIosVpnBridge()` closure-based factory (Kotlin 2.4)
- [x] `IosVpnController` maps `NEVPNStatus` → `VpnState`, checks for NE errors on disconnect

### shoes engine (fork)
- [x] Traffic stats callback: `ShoesTrafficCallback` (iOS), `TrafficListener` (Android)
- [x] Error reporting: `shoes_get_last_error()` / `shoes_free_string()`
- [x] REALITY fix: 7 standard TLS 1.3 signature algorithms in ClientHello
- [x] REALITY fix: strip zero padding per RFC 8446 §5.4
- [x] REALITY fix: transcript hash uses encrypted session_id (wire bytes)
- [x] macOS FFI build (test target)

### Build tooling
- [x] Gradle convention plugin (`build-logic/`) for shoes native artifacts
- [x] `downloadShoesAndroid` → AAR (arm64-v8a + armeabi-v7a + x86_64) from GitHub releases
- [x] `downloadShoesDaemon` → `shoesd` for the host (macOS arm64, Linux x86_64/arm64)
- [x] `com.github.kvn.desktop-packaging` convention plugin — dmg/deb/rpm, each
      post-processed to restore the daemon's execute bit, and a guard that fails
      the build rather than shipping a daemon-less app
- [x] Android release signing from a gitignored keystore; `abiFilters` pinned to
      the ABIs shoes actually ships
- [x] Desktop runs and bundles JetBrains Runtime 21 (only JBR reads the X11
      scale factor, so Linux HiDPI renders at the right size)
- [x] Xcode build phase: `./gradlew :sharedUI:embedSwiftExportForXcode`
- [x] ktlint + detekt pre-commit hook with baselines

### UI
- [x] Connect/disconnect power button with status indicator
- [x] Server config via VLESS URL (paste)
- [x] Node selector
- [x] Public IP info display (before/after VPN)
- [x] Dark/light theme with Material Kolor
- [x] Android debug panel (permission flows, IP check)
- [x] Form editors for every protocol — NaiveProxy and mieru joined the flat
      `FormInput` model; the Hysteria2 form carries `portHopping` and `verify`
      instead of dropping them on save; `formProtocol()` is total, so
      `NotEditableCard` shows only for links that do not parse (removed
      protocols, corrupt text)

---

## Next — Alpha

**Goal:** Server management, subscription support, UI polish.

### Server management
- [x] Server list screen (saved profiles, bottom sheet)
- [x] Add/edit/delete server profiles (clipboard, QR, manual form for every protocol)
- [x] Persist server list (KSafe `ConfigSnapshot` blob)
- [x] Latency test (TCP connect RTT to host:port)
- [x] Sort servers by latency
- [x] Custom DNS resolver (Plain/DoT/DoH) — the `DnsChoice` sealed interface:
      presets plus one user-defined resolver, IP-literal only because shoes
      rejects a hostname DNS URL without `bootstrap_url` in TUN mode

### Subscription support
- [ ] Fetch subscription URL → decode base64 → parse share links
- [ ] Auto-update server list on app launch
- [ ] Subscription URL management (add/edit/delete)

### QR code import
- [x] Scan QR code → parse share link → add server (`rememberQrScanner`
      expect/actual: ML Kit on Android, native scanner on iOS)
- [x] Camera permission handling (Android + iOS)

### Desktop app
Shipped, but not the way this section originally planned. There is no
subprocess and no system-proxy configuration: a local proxy is the
vulnerability KVN exists to remove, so the desktop drives a privileged
daemon that owns a real tunnel device instead.
- [x] `shoesd` as a privileged system daemon (launchd / systemd), reached over
      gRPC on a Unix socket authenticated by peer credentials
- [x] `ShoesDaemonEngine` behind the `DesktopEngine` seam; `SimulatedEngine`
      still serves Windows, which has no daemon asset
- [x] Install flow: `shoesd install` raised through the macOS administrator
      dialog or `pkexec`, copying the binary somewhere root-owned first
- [x] Packaging: `packageDmg` (macOS), `packageDeb` / `packageRpm` (Linux),
      each post-processed to restore the daemon's execute bit
- [ ] **Never run against a live tunnel on any platform.** No `shoesd` has
      carried traffic yet — install, connect, watch counters, disconnect, and
      confirm `netstat -rn` / `scutil --dns` come back unchanged
- [ ] Adopted sessions show frozen counters (`WatchStats` only starts from this
      client's own `start()`)
- [ ] A second client stopping the session leaves this UI reporting Connected

### UI improvements
- [x] Navigation: server list → connect → settings → logs (`SettingsScreen`
      holds the DNS selector and the way in to `LogsScreen`)
- [x] Adaptive layout by window size class — node bar plus sheet at compact
      width, two-pane status | server list when `fitsTwoPane` allows it
- [x] Connection statistics display (live up/down rates via `rememberTrafficRates` + cumulative bytes while Connected)
- [x] Connection log viewer (`LogsScreen`, over the engine log)

---

## Beta

**Goal:** Split tunneling, additional transports, stability.

### Transports
- [ ] WebSocket (`ws`) — path, host, headers
- [ ] gRPC — serviceName

### Split tunneling
- [ ] Per-app bypass/proxy selection (Android)
- [ ] Custom routing rules (domain/IP patterns)

### Stability
- [ ] Retry with exponential backoff
- [ ] Fallback server selection on connection failure
- [ ] Profile memory usage in iOS Network Extension

### Testing
- [ ] Integration test: start VPN → verify traffic → stop
- [ ] UI tests for critical flows
- [ ] Test across Android API 24–36 (24 is minSdk), iOS 16–18

---

## 1.0 — Public Release

**Goal:** Polished, store-ready product.

### Distribution
- [ ] Google Play Store
- [ ] Apple App Store (VPN entitlement review)
- [ ] GitHub Releases (desktop binaries)

### Localization
- [ ] English (default)
- [ ] Russian
- [ ] Chinese (Simplified)

### Security hardening
- [ ] Certificate pinning for subscription URLs
- [ ] Automated test: verify no localhost listeners
- [ ] Secure storage for credentials (Keystore/Keychain)

---

## Protocol Support

| Protocol | KVN | shoes client | shoes server |
|----------|:---:|:---:|:---:|
| VLESS (TLS/REALITY/Vision) | ✅ | ✅ | ✅ |
| Hysteria2 (+Salamander) | ✅ | ✅ | ✅ |
| AmneziaWG 2.0 / 3.0 / 3.1 | ✅ | ✅ | — |
| Shadowsocks 2022 | ✅ | ✅ | ✅ |
| NaiveProxy (HTTP/2 CONNECT) | ✅ | ✅ | ✅ |
| WireGuard | ✅ | ✅ | — |
| VMess AEAD | dropped | ✅ | ✅ |
| Trojan | dropped | ✅ | ✅ |
| Shadowsocks (legacy AEAD) | dropped | ✅ | ✅ |
| Snell v3 | — | ✅ | ✅ |
| AnyTLS | — | ✅ | ✅ |
| TUIC v5 | — | ✅ | ✅ |

## Platform Support

| Platform | Status |
|----------|--------|
| Android | Done (MVP) |
| iOS | Done (MVP) |
| Desktop (macOS) | Built and packaged; never run against a live tunnel |
| Desktop (Linux) | Built and packaged; never run against a live tunnel |
| Desktop (Windows) | Simulated only — no daemon asset, `SimulatedEngine` |

"Built and packaged" is not "works". The desktop daemon has never carried
traffic, so its route and DNS handling, and its route monitor, are unexercised.
