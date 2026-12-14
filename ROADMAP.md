# Roadmap

What is missing or unproven, most important first. What already works is in
the [README](README.md); how it works is in
[docs/architecture](docs/architecture/overview.md).

## Where each platform stands

"It builds" is not "it connects", so this says what has carried real traffic.

| Platform | Seen working | Not yet seen |
|---|---|---|
| Android | Emulators on API 26, 30, 32 and 35+, and a Pixel 10: connect, traffic, network switch | IPv6 checked with `curl -6` on a phone |
| iOS | Builds, runs in the simulator, imports links | A live tunnel with a current build; whether IPv6 is captured |
| Linux | Fedora 44: install from the `.rpm`, connect, exact revert, crash recovery. Fedora 45: upgrade from one `.rpm` to the next | The `.deb`, other distributions, the tray on Plasma |
| macOS | Apple silicon: install, connect, IPv4 and IPv6, exact revert | The dmg, Uninstall KVN…, crash recovery, the tray |
| Windows | Windows 11: install, upgrade, uninstall, connect, crash recovery, the tray | Windows on ARM |

## 1. Prove the privacy claims

- [ ] **IPv6 on an Android phone.** Through a proxy `curl -6` must fail at
      once; through a WireGuard peer with IPv6 it must show the peer's
      address. Fixed by construction, not yet observed
      ([docs/known-issues-ipv6-leak.md](docs/known-issues-ipv6-leak.md)).
- [ ] **IPv6 on iOS.** The extension sets no IPv6 settings and relies on
      `includeAllNetworks`. Nobody has checked whether that is enough.
- [ ] **A socket scan after connecting.** Tests already check that no
      generated config opens a listener; nothing checks the running app.
- [ ] **A start → traffic → stop test on Android and iOS.** The desktop has
      one (`LiveTunnelTest`). It is the only kind of test that catches
      "Connected, but nothing gets through".

## 2. Releases

- [ ] Continuous integration: the gate, the tests and the packages, on every
      push. All of it runs on one machine today, and so do the packages on
      each GitHub release.
- [ ] A build for iOS outside Xcode, such as TestFlight.
- [ ] Code signing: Developer ID and notarization on macOS, a certificate on
      Windows.
- [ ] Google Play and the App Store.

## 3. Features

- [ ] **Subscriptions:** add a subscription URL, refresh it, keep the list up
      to date.
- [ ] **Split tunneling:** per app on Android, then rules by domain and
      address.
- [ ] Reconnect with backoff, and fall back to another server.
- [ ] Show a degraded state when the tunnel stops answering while the engine
      still reports healthy.
- [ ] A per-server "this server reaches IPv6" switch. Proxies drop IPv6 today,
      because nothing in a link says whether the server can carry it.
- [ ] WebSocket and gRPC transports for VLESS.
- [ ] Simplified Chinese.

## 4. Known gaps

- [ ] **Home networks** (SSTP, OpenConnect) were seen working on the Android
      emulator with one subnet. Several subnets, iOS, the desktop and a phone
      on the home Wi-Fi itself are unproven.
- [ ] **Desktop:** a session picked up after a restart of the app shows frozen
      traffic counters, and a stop by another client leaves the app on
      "Connected".
- [ ] **Windows:** an account that is not an administrator cannot connect, and
      IPv6 is dropped by a blackhole, so an IPv6-only connect waits for its
      own timeout instead of failing at once.
- [ ] **Android:** after a crash the tunnel usually stays down until the user
      connects again
      ([docs/architecture/android.md](docs/architecture/android.md)).
- [ ] **iOS:** neither target's entitlements declare the Network Extension
      capability, which a packet tunnel needs on a device. To settle with the
      first live run.
- [ ] **iOS** still has its own controller; it should move onto the shared
      `TunnelController` that Android and the desktop run.

## Not planned

VMess, Trojan, mieru and the legacy Shadowsocks ciphers: superseded, easy to
detect, or gone from the engine. A local SOCKS or HTTP proxy: its absence is
the point of KVN.
