<div align="center">

<img src="docs/images/kvn-logo.svg" alt="KVN" width="380" />

**A privacy-first proxy client for Android, iOS, macOS, Linux and Windows.**

[![Platforms](https://img.shields.io/badge/platforms-Android%20·%20iOS%20·%20macOS%20·%20Linux%20·%20Windows-4c7cf3?style=flat-square)](#platforms)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/docs/multiplatform.html)
[![Engine: shoes](https://img.shields.io/badge/engine-shoes%200.10.4-orange?style=flat-square&logo=rust&logoColor=white)](https://github.com/AYastrebov/shoes)
[![License: MIT](https://img.shields.io/badge/license-MIT-green?style=flat-square)](LICENSE)

</div>

## Why KVN

Many proxy clients open a SOCKS5 or HTTP proxy on `localhost` with no
password. Any other app on the same device can connect to it and find out
where your traffic exits, including your VPN server's address.

KVN never opens one. Traffic goes into the system VPN interface and on to the
engine, so another app on the device has nothing to connect to.

## Features

### Private by default

- KVN opens no SOCKS or HTTP listener on any platform.
- App DNS queries travel through the tunnel to the resolver you pick:
  Cloudflare, Google, Quad9 or your own. These queries use plain DNS inside
  the tunnel; DoT and DoH settings apply to the engine's own lookups.
  On Android and desktop, the proxy hostname is resolved by the system
  before tunnel startup, which can happen in plaintext.
- Private and loopback addresses are never sent to the proxy server.
- IPv6 goes through the tunnel where the platform can carry it. Where it
  can't, KVN blocks it.
- One switch hides server hosts and IPs in the server list, the connection
  status and notifications, which helps with screenshots and screen sharing.
  The edit form, the import prompt and the logs still show them.

### Protocols

| Protocol | Notes |
|---|---|
| VLESS | TLS or REALITY with XTLS Vision, over TCP or XHTTP; VLESS encryption, ML-DSA-65 and Sudoku masks |
| Hysteria2 | Salamander obfuscation, port hopping |
| AmneziaWG | 2.0, 3.0 and 3.1; can connect through a VLESS or Hysteria2 server |
| Shadowsocks 2022 | `2022-blake3-*` ciphers |
| NaiveProxy | |
| WireGuard | For networks that don't inspect it; prefer AmneziaWG where they do. Can connect through a VLESS or Hysteria2 server |
| SSTP | For Windows, MikroTik, SoftEther and Keenetic servers; IPv4 only, not built to evade censorship |
| OpenConnect | For ocserv, Cisco AnyConnect and Keenetic servers; password login, IPv4 only, not built to evade censorship |

VMess, Trojan and the legacy Shadowsocks ciphers are left out on purpose,
because each is either superseded or easy for a censor to spot, and mieru
because the engine no longer has it. If you open a saved link for one of them, KVN tells you why it won't connect.

### Adding servers

- Paste a share link: `vless://`, `hy2://`, `ss://` or
  `naive+https://`.
- Scan a QR code on Android and iOS.
- Tap a `vless://` or `ss://` link in a browser or messenger on Android or
  iOS, and KVN offers to import it. Paste or scan the other link types.
- Paste a WireGuard or AmneziaWG config, the JSON the Amnezia app exports, or
  an Amnezia `vpn://` key for an AmneziaWG or WireGuard server.
- Enter any protocol by hand. SSTP and OpenConnect servers, which have no
  share link, are added this way, including a Keenetic router in camouflage
  mode. Editing a
  server keeps every setting it was imported with.

### Day to day

- Measure the latency of every saved server and sort the list by it.
- See upload and download rates and round-trip time while connected.
- Switch servers in one tap, connected or not.
- Share logs and diagnostics when something goes wrong. KVN reminds you that
  they include your server's address.
- Copy a problem report to post in public: the newest log lines with your
  server, addresses and keys replaced by placeholders.
- Pick a light, dark or system theme. The layout adapts to phones, tablets
  and desktop windows.
- Use the app in English, German, Dutch or Russian.

### On the desktop

- A small system helper is installed once, with your administrator's
  approval. KVN offers to update it when a new version ships, and you can
  remove it from the tray menu.
- Connect, disconnect and open the window from the menu bar or system tray,
  with a notification on every change. On GNOME the icon needs the
  AppIndicator extension.
- Closing or quitting KVN can leave the VPN running. When you open KVN again,
  it picks up the running session.

## Platforms

| Platform | Requirements | Package |
|---|---|---|
| Android | 8.0 or later · arm64, armv7, x86_64 | APK |
| iOS | 18.6 or later | Build with Xcode |
| macOS | Apple silicon | DMG |
| Linux | x86_64 | DEB, RPM |
| Windows | x64 | MSI |

There are no public releases yet. For now, builds go to testers directly.

> [!NOTE]
> Desktop builds aren't code-signed yet. On macOS, run
> `xattr -dr com.apple.quarantine /Applications/KVN.app` once after
> installing. On Windows, choose **More info → Run anyway** when SmartScreen
> asks.

## Building from source

You need JDK 17, plus the Android SDK for Android. The build downloads the
engine itself, so you don't need a Rust toolchain.

```bash
./gradlew :androidApp:assembleDebug   # Android APK
./gradlew :desktopApp:run             # desktop app on this machine
open iosApp/iosApp.xcodeproj          # iOS, in Xcode
```

[docs/build.md](docs/build.md) covers packaging and signing, and
[docs/architecture](docs/architecture/overview.md) explains how the pieces
fit together. Contributors, human or AI, should start with
[AGENTS.md](AGENTS.md).

## Built with

KVN is one codebase in [Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform.html)
and [Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/),
running on [shoes](https://github.com/AYastrebov/shoes), a proxy engine
written in Rust.

## License

[MIT](LICENSE)
