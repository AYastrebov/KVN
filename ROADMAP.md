# KVN Roadmap

## Current State

**Android engine-integration layer is implemented** (commits `a7aed7e` … `d55d4af` on `android_integration`). Specifically:

- `shared/commonMain` — `VpnState` sealed class, `VlessConfig` model, `vless://` URL parser, shoes YAML generator. 15 unit tests, all passing.
- `androidApp` — `KvnApplication` (loads `libshoes.so` + sets log level), `KVNVpnService` (full lifecycle: parse → resolve proxy host → install TUN → `excludeRoute` proxy IP → `detachFd` → `ShoesNative.start` → sticky-`Error` teardown), `VpnStateHolder` (singleton `StateFlow<VpnState>`), `PublicIpFetcher` (before/after IP visibility), debug `Compose` panel that drives the system VPN-permission flow.
- Native: `./gradlew buildShoesAndroid` produces `androidApp/libs/shoes-release.aar` (10 MB, arm64-v8a + armeabi-v7a).

Verified end-to-end on device: TUN installs, shoes loads our YAML, shoes opens an outbound socket to the resolved proxy IP. The KVN side of the integration is done.

**Known issues (shoes-side, not KVN):**

1. **shoes' REALITY ↔ modern Xray-core interop fails.** A REALITY-secured VLESS server reachable from Happ (libXray client) returns `Read past end of buffer` during the TLS handshake when shoes connects to it. Likely causes: shoes hardcodes its REALITY client version as `[1, 8, 0]` and uses rustls without uTLS fingerprinting, while the server's `min_client_version` or fingerprint check rejects it. **To debug:** confirm Xray version on the server, optionally test against plain VLESS+TLS (without REALITY) to isolate. Should eventually be filed upstream at `github.com/cfal/shoes`.
2. **shoes 0.2.8 doesn't actually call `protect_socket()`** for its outbound TCP. The plumbing exists (`set_global_socket_protector`) but the TODO in `src/tun/platform.rs:184` admits the socket-chain integration is incomplete. KVN works around this with `VpnService.Builder.excludeRoute(<proxyIp>/32)`, which requires Android 13+ (API 33). On older devices the upstream socket would loop through the TUN. Upstream fix needed for general support.
3. **shoes silently swallows YAML errors after `start()` returns.** A bad config makes `shoes_start` return a positive handle while logging the parse failure asynchronously to logcat. KVN probes `ShoesNative.isRunning()` 500 ms after start to surface this as `Error("shoes engine failed to initialize")`, but a richer status API upstream would be cleaner.

---

## MVP — VLESS on Android + iOS

**Goal:** Connect to a VLESS server from both Android and iOS. Showcase KMP multiplatform architecture.

### shared module
- [x] shoes YAML config generator from typed Kotlin models
- [x] VLESS server profile model (`VlessConfig`: address, port, uuid, flow, transport, security)
- [x] Share link parser (`vless://` URI → `VlessConfig`)
- [x] VPN state machine with `StateFlow<VpnState>` (sealed class, `Error(reason, cause)` payload)

### Android VPN integration
- [x] `KVNVpnService` — `VpnService` subclass with TUN device setup
- [x] `ShoesNative.start(yaml) { fd -> protect(fd) }` — wired (but see known issue 2: shoes itself doesn't call protect_socket; we work around via `excludeRoute`)
- [x] Use `pfd.detachFd()` — transfers TUN fd ownership to Rust
- [x] AndroidManifest: `BIND_VPN_SERVICE` permission + service declaration
- [x] VPN prepare intent flow (system permission dialog)

### iOS Network Extension
- [ ] `PacketTunnelProvider` — `NEPacketTunnelProvider` subclass in pure Swift
- [ ] Link `Shoes.xcframework` in extension target
- [ ] Read shoes YAML config from App Group shared container
- [ ] Get TUN fd via `packetFlow.value(forKeyPath: "socket.fileDescriptor")`
- [ ] Call `shoes_start(configWithFd) { _ in true }` (iOS protect callback is a no-op)
- [ ] Xcode project: new PacketTunnel target with entitlements + Info.plist
- [ ] App Group entitlements on both main app and extension

### iOS main app ↔ extension IPC
- [ ] Write YAML config (with `$TUN_FD` placeholder) to App Group container from KMP (iosMain)
- [ ] Start/stop VPN via `NEVPNManager`
- [ ] Observe tunnel status via `NETunnelProviderSession.status`

### UI (shared Compose, Android + iOS)
- [ ] Connect/disconnect button with status indicator
- [ ] Manual server config input (address, port, UUID, flow)
- [ ] Import server via `vless://` share link (paste)
- [ ] Connection log viewer (basic text output)
- [ ] **Re-implement Android permission flows currently owned by `DebugPanel`** (see its KDoc):
  - `VpnService.prepare(ctx)` consent intent — required before any `VpnService.Builder.establish()` call.
  - Runtime `POST_NOTIFICATIONS` request on API 33+ — without it, the foreground-service notification is invisible (state, Disconnect action, Error reason all hidden). Denial is non-fatal.

### Networking
- [ ] Route all traffic through TUN (default route)
- [ ] DNS: use shoes' DNS resolver
- [ ] Block private IPs via CIDR deny rules (SSRF prevention)

### Deliverable
Android APK + iOS app that connects to a VLESS + TCP + TLS server and proxies all device traffic. Same Compose UI on both platforms.

---

## Alpha — Multi-Protocol, Desktop, Server Management

**Goal:** Support the four major protocols on all three platforms. Basic server management.

### Protocols
- [ ] VMess outbound support + `vmess://` share link parsing
- [ ] Trojan outbound support + `trojan://` share link parsing
- [ ] Shadowsocks outbound support + `ss://` share link parsing (SS2022 preferred)
- [ ] Config generator handles all four protocols with correct YAML output

### Transports
- [ ] TCP (RAW) — already in MVP
- [ ] WebSocket (`ws`) — path, host, headers
- [ ] gRPC — serviceName, multiMode
- [ ] TLS settings: fingerprint (uTLS), ALPN, SNI, allowInsecure=false enforcement

### Security layers
- [ ] TLS configuration with uTLS fingerprinting (`chrome`, `firefox`, `safari`)
- [ ] REALITY support for VLESS (serverNames, publicKey, shortId, fingerprint)

### Desktop app
- [ ] shoes subprocess lifecycle (start/stop/monitor via `ProcessBuilder`)
- [ ] YAML config generation → write to temp file → pass to shoes binary
- [ ] Process stdout/stderr logging
- [ ] System proxy configuration (macOS: `networksetup`, Linux: env vars/GNOME proxy)
- [ ] Graceful shutdown on app close

### Server management
- [ ] Server list screen (saved profiles)
- [ ] Add/edit/delete server profiles
- [ ] Persist server list via Multiplatform Settings or JSON file
- [ ] Latency test (ping) per server — HTTP request to `generate_204` via proxy
- [ ] Sort servers by latency

### UI improvements
- [ ] Navigation: server list → connect screen → settings → logs
- [ ] Server list with connection status indicator
- [ ] Pull-to-refresh latency test
- [ ] Dark/light theme toggle (already scaffolded)
- [ ] Material You dynamic colors via Material Kolor

### Deliverable
Android + iOS + Desktop apps. Four protocols, server list, latency testing.

---

## Beta — Split Tunneling, Subscriptions, Hysteria

**Goal:** Subscription URL import. Per-app routing on Android. Fifth protocol.

### iOS improvements
- [ ] `sendProviderMessage()` for ping/version queries to extension
- [ ] iOS-specific VPN status in Control Center / Settings

### Subscription support
- [ ] Fetch subscription URL → decode base64 → parse share links
- [ ] Auto-update server list from subscription on app launch
- [ ] Manual refresh button
- [ ] Subscription URL management (add/edit/delete)

### Routing rules
- [ ] Split tunneling UI (Android): per-app bypass/proxy selection
- [ ] Bypass LAN traffic (private IP ranges)
- [ ] Geo-based routing: domestic IPs direct, everything else through proxy
- [ ] Custom routing rules editor (domain/IP patterns)

### Hysteria v2 protocol
- [ ] Hysteria outbound support
- [ ] `hysteria2://` share link parsing
- [ ] QUIC transport configuration (bandwidth up/down)

### UI polish
- [ ] Onboarding flow for first launch
- [ ] Connection statistics: upload/download speed, session duration, data used
- [ ] Animated connection state transitions
- [ ] Haptic feedback on connect/disconnect (mobile)
- [ ] App icon and branding

### Deliverable
Android + iOS + Desktop apps. Five protocols, subscriptions, split tunneling, geo-routing.

---

## RC (Release Candidate) — Stability, Security, Edge Cases

**Goal:** Production-ready reliability. Security audit. Edge case handling.

### Stability
- [ ] Reconnect on network change (WiFi ↔ cellular)
- [ ] VPN keepalive / heartbeat monitoring
- [ ] Graceful handling of extension memory pressure (iOS)
- [ ] Background service persistence (Android foreground notification)
- [ ] Handle system kill/restart of VPN service
- [ ] Config migration on Xray version updates

### Security hardening
- [ ] Certificate pinning for subscription URLs
- [ ] Verify no localhost listeners are opened (automated test)
- [ ] Sanitize server configs: reject `allowInsecure: true` imports
- [ ] Secure storage for server credentials (Android Keystore, iOS Keychain)
- [ ] Obfuscate xray binary in release builds

### Error handling
- [ ] User-friendly error messages for common failures (auth error, timeout, DNS failure, server unreachable)
- [ ] Retry with exponential backoff
- [ ] Fallback server selection on connection failure
- [ ] Network diagnostics screen (test DNS, test connectivity, show route)

### Performance
- [ ] Measure and optimize tunnel throughput
- [ ] Profile memory usage in iOS Network Extension (must stay under 50MB)
- [ ] Minimize battery drain: measure wake locks, CPU usage
- [ ] Lazy-load geo data files

### Testing
- [ ] Unit tests for config generation (all protocol × transport × security combinations)
- [ ] Unit tests for share link parsing (edge cases, malformed input)
- [ ] Integration test: start VPN → verify traffic flows → stop
- [ ] UI tests for critical flows (add server, connect, disconnect)
- [ ] Test on Android API 23 (min) through 36 (target)
- [ ] Test on iOS 15 (min) through 18

### Platform packaging
- [ ] Android: signed release APK + AAB for Play Store
- [ ] iOS: Archive for TestFlight distribution
- [ ] Desktop: notarized macOS DMG, Windows MSI, Linux DEB/AppImage
- [ ] CI/CD pipeline: build all platforms on push/tag

### Deliverable
Feature-complete, tested on real devices, ready for limited public testing.

---

## 1.0 — Public Release

**Goal:** Polished product ready for public distribution.

### Distribution
- [ ] Google Play Store listing
- [ ] Apple App Store submission (requires VPN entitlement review)
- [ ] GitHub Releases with desktop binaries
- [ ] Homebrew cask for macOS
- [ ] F-Droid submission (requires reproducible builds)

### Localization
- [ ] English (default)
- [ ] Russian
- [ ] Chinese (Simplified)
- [ ] String extraction to Compose Resources

### Documentation
- [ ] User guide: how to add servers, import subscriptions, configure routing
- [ ] FAQ: common issues and solutions
- [ ] Privacy policy (required for app stores)

### WireGuard protocol
- [ ] WireGuard outbound support
- [ ] WARP+ / Cloudflare WARP configuration helper
- [ ] `wireguard://` config import

### Accessibility
- [ ] Screen reader support (contentDescription on all interactive elements)
- [ ] Dynamic font sizing
- [ ] High contrast mode

### Deliverable
Published on app stores and GitHub. Documented. Localized.

---

## Post-1.0 — Future Ideas

- Mux.Cool multiplexing for reduced connection overhead
- XHTTP transport support
- Custom DNS-over-HTTPS server configuration
- Widget for quick connect/disconnect (Android, iOS, Desktop menubar)
- Apple Watch complication (connected status)
- Traffic statistics history with charts
- Server speed test (download bandwidth, not just latency)
- Config export/backup/restore
- Multi-hop / chain proxy support
- Xray API integration for real-time traffic stats (authenticated, local only)

---

## Protocol Support Matrix

| Protocol | MVP | Alpha | Beta | 1.0 |
|----------|-----|-------|------|-----|
| VLESS | x | x | x | x |
| VMess | | x | x | x |
| Trojan | | x | x | x |
| Shadowsocks | | x | x | x |
| Hysteria v2 | | | x | x |
| WireGuard | | | | x |

## Transport Support Matrix

| Transport | MVP | Alpha | Beta | 1.0 |
|-----------|-----|-------|------|-----|
| TCP (RAW) | x | x | x | x |
| WebSocket | | x | x | x |
| gRPC | | x | x | x |
| HTTPUpgrade | | | x | x |
| XHTTP | | | | post-1.0 |
| mKCP | | | | post-1.0 |

## Security Layer Matrix

| Layer | MVP | Alpha | Beta | 1.0 |
|-------|-----|-------|------|-----|
| TLS | x | x | x | x |
| REALITY | | x | x | x |
| None | | x | x | x |

## Platform Support Matrix

| Platform | MVP | Alpha | Beta | 1.0 |
|----------|-----|-------|------|-----|
| Android | x | x | x | x |
| iOS | x | x | x | x |
| Desktop (macOS) | | x | x | x |
| Desktop (Linux) | | x | x | x |
| Desktop (Windows) | | | x | x |
