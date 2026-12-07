# KVN Roadmap

## Known defects

- [x] **IPv6 bypassed the tunnel on Android.** Fixed in code: the tunnel now
      carries an IPv6 address and a `::/0` route so v6 is captured rather than
      ignored, and the generated config blocks `::/0` so captured v6 is
      dropped. Any build before 2026-10-06 — including beta1 — still leaks;
      beta2 is the first build with the fix. See the defect below it
      introduced.
- [x] **The IPv6 fix blocked every connection, on every platform, from
      2026-10-06 to 2026-10-23 — beta2 shipped it.** The generated config put
      `::/0 block` ahead of `0.0.0.0/0 allow`; in shoes a `/0` mask of either
      family matches both families and the first match wins, so the engine
      reset every connection without contacting the proxy, while the app
      reported Connected. Found on the first live desktop run, by packet
      capture. The allow rule is now `0.0.0.0/1` + `128.0.0.0/1` and the
      `::/0` block comes last; `ShoesConfigGeneratorTest` pins it. beta2 does
      not work and should be pulled; the next Android build is the first
      since beta1 that carries traffic. See `docs/known-issues-ipv6-leak.md`.
- [ ] **Verify IPv6 on an Android device.** Since 2026-11-03 proxies drop
      v6 (only a WireGuard/AmneziaWG peer with a v6 side carries it):
      through a proxy `curl -6 https://ifconfig.co` must fail at once and
      dual-stack sites load over v4; through a v6 peer it shows the peer's v6.
      See `docs/known-issues-ipv6-leak.md`.
- [ ] **A per-server "this server reaches IPv6" opt-in.** Proxies drop v6
      since 2026-11-03, because carrying it broke every dual-stack site
      through a server without v6 egress and nothing in a link says which
      kind a server is. The cost is v6-only destinations through servers
      that do have v6. An opt-in needs a field on the saved server (not the
      link) threaded through `start()` on the three platforms, or a probe of
      the server's v6 egress at connect.
- [x] **The IPv6 fix broke a proxy whose hostname resolves to IPv6
      (Android, shipped in beta2; fixed 2026-10-24).** `resolveHost`
      pre-resolved with `InetAddress.getByName`, which on a dual-stack device
      returns the AAAA address under RFC 6724, and `KVNVpnService` excluded it
      with a hardcoded `/32` — on a v6 address a legal `/32` of IPv6 space,
      2^96 addresses bypassing the tunnel in the clear. `ProxyAddress` now
      resolves preferring an A record, since the tunnel drops v6 anyway, and
      takes the prefix length from the address family (32 / 128); a test per
      half. Not observed on a device.
- [ ] **iOS IPv6 is still unverified.** `makeNetworkSettings` sets
      `ipv4Settings` and never `ipv6Settings`; the bridge does set
      `includeAllNetworks`, and whether that alone prevents a v6 leak is not
      known either way. See `docs/known-issues-ipv6-leak.md`.

- [ ] **Home network over SSTP and OpenConnect: iOS, desktop and a phone.**
      The feature is in code (2026-11-03): a server's home subnet is carved
      out of the private-range block, so the router and home devices are
      reached through the tunnel; the two Keenetic testers' "cannot reach
      192.168.1.1" report. **Live on the Android emulator, 2026-11-03,**
      against a Keenetic Hopper SE over SSTP and over OpenConnect, set
      through the form each time: off, the router's admin page is refused at
      once (the reported behaviour); the router's /24, the page loads; a
      different single address as /32, the router is refused again, so the
      carve-out is exactly what was typed. Internet traffic loaded in every
      run, and with the VPN off the router's subnet does not answer at all.
      Still owed: iOS, the desktop app, and a phone on the home Wi-Fi itself
      (the help text says Android then goes through the server; unobserved).
      Plan: `docs/superpowers/plans/2026-11-03-home-network-access.md`.

## Priorities

Ordered by what is most wrong, not by what is most fun. The sections below
stay grouped by theme; this is the order to take them in.

### 1. Make the central claim true — IPv6 leak *(Android done, unverified)*

Fixed in code on Android: v6 is captured by the tunnel and dropped by the
config. What remains is to *observe* it — `curl -6` with the tunnel up — and to
settle whether iOS leaks too, which nobody has checked. A fix by construction
on the one property the product is sold on is worth confirming on hardware
before testers rely on it.

### 2. Make the claim testable — no-listener test

"Never open a local SOCKS/HTTP proxy listener" is the project's founding rule
and nothing enforces it. It lives in `AGENTS.md` as prose, checked by review.
A generated-config assertion plus a socket scan after start is small, and it
protects the one property that must never regress. Pairs with 1: together they
move the security story from *we are careful* to *it is verified*.

### 3. Run the desktop against a live tunnel *(Linux done 2026-10-23, Windows 2026-10-25; macOS 2026-10-27)*

Linux has: install, connect through VLESS + REALITY, exit address changed,
counters moved, routes and resolved configuration reverted byte-for-byte,
`kill -9` recovered by the restarted daemon — recorded in
`docs/superpowers/plans/notes/2026-10-23-linux-daemon-live-run.md`, and
repeatable as `desktopApp`'s opt-in `LiveTunnelTest`. It found two defects
that no unit test could reach (the gRPC `:authority` and the rule order
above), both fixed. Still unrun: the install through the app's own dialog
(needs a person at the polkit prompt), adoption on relaunch, the
`resolv.conf` DNS backend, and Tailscale with an exit node.

macOS has: install through the app's administrator prompt, connect through
AmneziaWG, v4 and v6 carried, counters moved, routes and DNS reverted exactly
— `docs/superpowers/plans/notes/2026-10-26-macos-daemon-live-run.md`. The
first run, on shoes 0.8.1, found DNS not reverted exactly (§8 of
`docs/shoes-upstream-issues.md`); 0.8.2 fixed it and `LiveTunnelTest` passes.
The re-run found two more, neither in the tunnel: a shoes bump left the old
daemon in the app image (fixed in the packaging plugin), and `shoesd install`
over a running daemon could leave none running (§9, fixed in shoes 0.8.3).
Crash recovery, adoption and the tray are the next run.

Windows has the same set, plus what Linux still lacks: the install through the
app's own dialog and UAC, crash recovery by the SCM, adoption on relaunch and
the tray indicator — `docs/superpowers/plans/notes/2026-10-25-windows-daemon-live-run.md`.
It found one defect, a packaging check that refused every MSI, fixed. Open
there: IPv6 is dropped by routing it to loopback, which blackholes a v6
connect until the client's own timeout instead of refusing it.

### 4. Integration test: start → verify traffic → stop *(desktop has one; mobile does not)*

The only test that catches "reports Connected, tunnels nothing" — a failure
this project has now shipped twice: a stalled AmneziaWG drain loop that read
as an idle tunnel, and the `::/0` rule order above. `LiveTunnelTest` is that
test for desktop, gated on `KVN_LIVE_LINK_FILE` and an installed daemon, so
it never runs in the gate. Android and iOS have nothing equivalent, and the
rule-order defect sat in beta2 because of it.

### 5. Continuous integration

Not previously on this roadmap. Every gate run, every test run and every
artifact today depends on one machine and a pre-commit hook. CI is also a
prerequisite for the Distribution items and the only way the API-matrix
testing item is reachable.

### 6. Subscription support

The largest functional gap. For this class of client a subscription URL is how
people actually receive servers; manual entry is the fallback. Expect it to be
the first thing testers ask for.

### 7. Finish the translations

19 strings in each of three locales. Hours, not days, and immediately visible.

### Then

Retry with backoff and fallback server selection; the desktop indicator on Plasma and
macOS; the two recorded desktop gaps (adopted sessions show frozen counters, a second client's stop leaves
this UI on Connected); after those, split tunneling, the `ws` and gRPC
transports, iOS Network Extension memory profiling, UI tests, the API matrix,
store distribution, certificate pinning and Simplified Chinese.

## Completed

### shared module
- [x] shoes YAML config generator for 8 protocols (VLESS, Hysteria2, Shadowsocks 2022, NaiveProxy, WireGuard, AmneziaWG 2.0/3.0/3.1, SSTP, OpenConnect)
- [x] Multi-protocol server profile models (all 7 protocols as `ServerConfig` sealed interface)
- [x] Share link parsers: `vless://`, `hy2://` (incl. the multi-port authority for port hopping), `ss://`, `naive+https://`, KVN's own `sstp://` and `openconnect://`, WireGuard/AmneziaWG INI `[Interface]`/`[Peer]`
- [x] Amnezia `vpn://` keys for AmneziaWG and WireGuard servers (Qt-compressed JSON; subscription keys refused)
- [x] Dropped VMess and Trojan as structurally unviable (2026 review), and mieru with shoes 0.10.1; saved links report the reason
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
- [x] Engine death pushed via the stopped listener (shoes 0.9.0) → session released, then `Died`
- [x] `VpnStateHolder` — singleton `StateFlow<VpnState>` with traffic stats
- [x] `NetworkObserver` — restarts shoes on connectivity transitions
- [x] `SessionHost` — the service's session lifecycle: foreground notification with state + server tag, when the service may end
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
- [ ] `IosVpnController` becomes an NE-bridge `TunnelEngine` on the shared `TunnelController` (`resolvesProxy = false`; NEVPNStatus → `Running`/`Died`, the stats file → `Traffic`, `currentStatus()` → `currentState()`), as Android and desktop already are — see `docs/superpowers/specs/2026-10-24-shared-core-design.md`. Needs Xcode and a device.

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
- [x] Android debug panel (permission flows, IP check), removed 2026-10-31
      once `AndroidVpnController` carried the flows
- [x] Form editors for every protocol — NaiveProxy joined the flat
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
- [x] `ShoesDaemonEngine` behind the engine seam (`DesktopEngine` then, the shared
      `TunnelEngine` since the shared-core refactor); `SimulatedEngine` serves any
      host with no daemon installed
- [x] Install flow: `shoesd install` raised through the macOS administrator
      dialog or `pkexec`, copying the binary somewhere root-owned first
- [x] Packaging: `packageDmg` (macOS), `packageDeb` / `packageRpm` (Linux),
      each post-processed to restore the daemon's execute bit
- [x] **Linux ran against a live tunnel (2026-10-23):** install, connect,
      counters, disconnect, routes and `resolvectl` back to byte-identical;
      `kill -9` recovered. `docs/superpowers/plans/notes/2026-10-23-linux-daemon-live-run.md`
- [x] **Windows ran against a live tunnel (2026-10-25):** installed through
      the app's dialog and UAC, connect, counters, disconnect, routes, NRPT and
      adapter DNS back to identical; a killed service recovered by the SCM;
      adoption on relaunch. `docs/superpowers/plans/notes/2026-10-25-windows-daemon-live-run.md`
- [ ] Windows drops IPv6 by routing `::/1` + `8000::/1` to loopback: a v6
      connect blackholes until the client's own timeout instead of failing
      fast. Needs shoes —
      carry v6 as Linux and macOS do, or reject with WFP
- [x] **macOS carried traffic (2026-10-26):** installed through the app's
      administrator prompt, connected through AmneziaWG, v4 and v6 exit
      addresses changed, counters moved, routes identical after stop
      (`docs/superpowers/plans/notes/2026-10-26-macos-daemon-live-run.md`)
- [x] **macOS DNS reverted exactly (2026-10-27):** shoes 0.8.2 restores
      each DNS key whole; `LiveTunnelTest` passes on macOS
      (`docs/shoes-upstream-issues.md` §8)
- [x] **Upgrading the daemon in place on macOS can leave none running** —
      `launchctl bootstrap` failed with status 5 right after the `bootout`;
      shoes 0.8.3 retries it (`docs/shoes-upstream-issues.md` §9)
- [ ] macOS crash recovery under launchd, adoption on relaunch and the tray
- [ ] Install through the app's own dialog (`pkexec` / the administrator
      prompt) watched end to end, and adoption of a running session on
      relaunch, on Linux and macOS — both observed on Windows only; the Linux
      run installed with `sudo`
- [x] **Status indicator (2026-10-24):** a tray icon with Open / Connect /
      Disconnect / Quit and notifications on every state change —
      StatusNotifierItem + dbusmenu on Linux, Compose's Tray on macOS and
      Windows, chosen by capability. Close hides the window; Quit over a live
      tunnel asks. Verified on GNOME with the AppIndicator extension (and
      without it: log line, no icon). `docs/superpowers/specs/2026-10-24-desktop-status-indicator-design.md`
- [ ] The indicator on Plasma (nested-session procedure in the plan) and on
      macOS — not yet run (Windows verified 2026-10-25); macOS template
      images are a follow-up
- [ ] macOS dmg and Uninstall KVN… (tray and Help menu), `uninstall.sh` for an
      app already trashed, and the Gatekeeper readme in the dmg: built and
      unit-tested, not yet run by the owner on the Mac
      (`docs/architecture/desktop.md`, "The macOS dmg")
- [ ] Adopted sessions show frozen counters (`WatchStats` only starts from this
      client's own `start()`)
- [ ] A second client stopping the session leaves this UI reporting Connected
- [x] Windows client: `hasDaemon` includes Windows, `DaemonChannel` reaches an
      AF_UNIX socket through the JDK (measured on Windows 11), UAC install
      (`UacElevation`), and an MSI that refuses to build without `shoesd.exe`
- [x] Windows `shoesd` (service, wintun, routes, NRPT DNS, release assets) —
      shipped in shoes 0.5.2 against
      `docs/shoes-agent-prompt-windows-daemon.md`; `daemonAssetName` names
      `shoesd-windows-x86_64.tar.gz` and `-arm64`, so an MSI packages a real
      daemon instead of refusing
- [x] The Windows client against the released `shoesd.exe` (0.8.1), not only
      a tonic server: an unelevated administrator, whose Administrators SID is
      deny-only, is admitted, and the socket's `AU` ACE is all the connect needs
- [x] **Windows installer for beta testers (2026-11-01):** the MSI installs,
      updates and removes the `shoesd` service itself (one UAC prompt), closes
      a running KVN before an upgrade or removal, and adds Start-menu and
      desktop shortcuts under publisher KVN; a second launch brings KVN
      forward. Install, upgrade over a running KVN and uninstall measured end
      to end. `docs/superpowers/plans/notes/2026-11-01-windows-installer-run.md`,
      tester guide `docs/windows-beta-testers.md`
- [ ] A shoes release with the bounded stop (`docs/shoes-upstream-issues.md`
      §12): until then a stop waits on any connected client, which still
      bites the app's own "update the system helper" and Windows shutdown
- [ ] Sign the MSI (and `shoesd.exe`): unsigned, SmartScreen warns and UAC
      names no publisher. Needs a code-signing certificate
- [ ] Windows standard (non-administrator) accounts: the daemon admits only
      SYSTEM and Administrators, so such a user cannot connect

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
- [x] XHTTP, with VLESS encryption, ML-DSA-65 and Sudoku masks (needs shoes 0.10.1)
- [x] WireGuard and AmneziaWG through a VLESS or Hysteria2 server (needs shoes 0.10.1)
- [ ] WebSocket (`ws`) — path, host, headers
- [ ] gRPC — serviceName

### Split tunneling
- [ ] Per-app bypass/proxy selection (Android)
- [ ] Custom routing rules (domain/IP patterns)

### Stability
- [ ] Retry with exponential backoff
- [ ] Fallback server selection on connection failure
- [ ] Profile memory usage in iOS Network Extension

### Continuous integration
There is no CI: no `.github/workflows`, nothing. A green gate today means "it
passed on one laptop", every artifact is built by hand, and the Distribution
items below cannot be automated without this.
- [ ] Run the gate (both halves — root *and* `build-logic`) on every push
- [ ] Run the test suites on every push
- [ ] Build the Android APK and the desktop artifacts on a clean checkout

### Testing
- [~] Integration test: start VPN → verify traffic → stop — desktop:
      `LiveTunnelTest` (opt-in); Android and iOS: nothing yet
- [ ] UI tests for critical flows
- [ ] Test across Android API 26–36 (26 is minSdk), iOS 16–18

---

## 1.0 — Public Release

**Goal:** Polished, store-ready product.

### Distribution
- [ ] Google Play Store
- [ ] Apple App Store (VPN entitlement review)
- [ ] GitHub Releases (desktop binaries)

### Localization
Strings are externalised and four locales exist. The gap is uniform: the same
19 keys are missing from every translation (`back`, `sort_by_latency`,
`reality_*`, `sni_*`, `deeplink_import_*`, `not_editable_*`, `obfs_password_*`,
`security_hint`, `server_unreachable`, `vision_label`).
- [x] English (default) — 136 strings
- [~] Russian, German, Dutch — 117 of 136 each
- [ ] Chinese (Simplified)

### Security hardening
- [ ] Automated test: verify no localhost listeners — see Priority 2
- [ ] Certificate pinning for subscription URLs (wants subscriptions first)
- [x] Secure storage for credentials — `KSafeConfigStore`: Android
      Keystore-wrapped AES-256-GCM, iOS Keychain-wrapped AES-256-GCM, JVM
      software-backed

---

## Protocol Support

| Protocol | KVN | shoes client | shoes server |
|----------|:---:|:---:|:---:|
| VLESS (TLS/REALITY/Vision, XHTTP) | ✅ | ✅ | ✅ |
| Hysteria2 (+Salamander) | ✅ | ✅ | ✅ |
| AmneziaWG 2.0 / 3.0 / 3.1 | ✅ | ✅ | — |
| Shadowsocks 2022 | ✅ | ✅ | ✅ |
| NaiveProxy (HTTP/2 CONNECT) | ✅ | ✅ | ✅ |
| WireGuard | ✅ | ✅ | — |
| VMess AEAD | dropped | ✅ | ✅ |
| Trojan | dropped | ✅ | ✅ |
| mieru | dropped | — | — |
| Shadowsocks (legacy AEAD) | dropped | ✅ | ✅ |
| Snell v3 | — | ✅ | ✅ |
| AnyTLS | — | ✅ | ✅ |
| TUIC v5 | — | ✅ | ✅ |

## Platform Support

| Platform | Status |
|----------|--------|
| Android | Done (MVP) |
| iOS | Done (MVP) |
| Desktop (macOS) | Carries traffic: verified against a live AmneziaWG tunnel on macOS 27, 2026-10-26 (`LiveTunnelTest`); installed through the app's administrator prompt; routes and DNS reverted exactly on shoes 0.8.2, 2026-10-27; dmg, unsigned; removal through Uninstall KVN… (unverified) |
| Desktop (Linux) | Carries traffic: verified against a live VLESS + REALITY tunnel on Fedora 44, 2026-10-23 (`LiveTunnelTest`); install via the app's dialog and adoption on relaunch not yet watched |
| Desktop (Windows) | Carries traffic: verified against a live AmneziaWG tunnel on Windows 11, 2026-10-25 (`LiveTunnelTest`); installed through the app's UAC dialog, adoption and crash recovery observed; IPv6 dropped as a blackhole, not a refusal |

"Built and packaged" is not "works". On macOS the desktop daemon carried
traffic in `LiveTunnelTest` (2026-10-26, DNS re-run 2026-10-27), but crash
recovery under launchd, adoption on relaunch, the route monitor and a connect
from the app's own UI were not run there; Linux and Windows are the platforms
where more of that has been observed.
