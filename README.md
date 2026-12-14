<div align="center">

<img src="docs/images/kvn-logo.svg" alt="KVN" width="340" />

### One VPN app for the server you run

VLESS, Hysteria2, AmneziaWG, WireGuard and four more protocols, on Android, iOS, macOS, Linux and Windows.

[![Platforms](https://img.shields.io/badge/platforms-Android%20·%20iOS%20·%20macOS%20·%20Linux%20·%20Windows-4c7cf3?style=flat-square)](#platforms)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org/docs/multiplatform.html)
[![Engine: shoes](https://img.shields.io/badge/engine-shoes-orange?style=flat-square&logo=rust&logoColor=white)](https://github.com/AYastrebov/shoes)
[![License: MIT](https://img.shields.io/badge/license-MIT-green?style=flat-square)](LICENSE)

[Download](https://github.com/AYastrebov/KVN/releases/latest) · [Why KVN](#why-kvn) · [Features](#features) · [Platforms](#platforms) · [Build](#build-from-source) · [How it works](#how-it-works) · [Privacy](#what-kvn-does-and-does-not-hide) · [Roadmap](ROADMAP.md)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots/hero-dark.png" />
  <img src="docs/images/screenshots/hero-light.png" alt="KVN connected to a server, in a desktop window and on a phone" width="900" />
</picture>

</div>

## Why KVN

Many proxy clients open a SOCKS5 or HTTP proxy on `localhost` with no
password. Any other app on the same device can connect to it and find out
where your traffic exits, including your VPN server's address.

**KVN never opens one.** Traffic goes into the system's VPN interface and from
there straight to the engine, so another app has no proxy to connect to.

This closes one leak, not all of them: an app inside the tunnel can still ask
a website for its address. See
[what KVN does and does not hide](#what-kvn-does-and-does-not-hide).

## Features

<div align="center">
<table>
  <tr>
    <td align="center">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots/connected-dark.png" />
        <img src="docs/images/screenshots/connected-light.png" alt="The connected screen: session time, exit address, country and traffic" width="200" />
      </picture>
      <br /><sub><b>See where you come out</b></sub>
    </td>
    <td align="center">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots/servers-dark.png" />
        <img src="docs/images/screenshots/servers-light.png" alt="The server list with each server's latency" width="200" />
      </picture>
      <br /><sub><b>Compare and switch servers</b></sub>
    </td>
    <td align="center">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots/hidden-dark.png" />
        <img src="docs/images/screenshots/hidden-light.png" alt="The same list with every address masked" width="200" />
      </picture>
      <br /><sub><b>Hide addresses in one tap</b></sub>
    </td>
    <td align="center">
      <picture>
        <source media="(prefers-color-scheme: dark)" srcset="docs/images/screenshots/edit-dark.png" />
        <img src="docs/images/screenshots/edit-light.png" alt="The form for a VLESS server" width="200" />
      </picture>
      <br /><sub><b>Edit every setting</b></sub>
    </td>
  </tr>
</table>
</div>

- **Private by default.** No local proxy, and private addresses are never sent
  to the server, except home networks you set yourself.
- **Eight protocols, one app.** Share links, QR codes, `.conf` files, Amnezia
  keys, or a form for each.
- **One tap to switch.** Latency for saved servers, sorting, live traffic
  rates and round-trip time.
- **Reach your home network.** An SSTP or OpenConnect server, such as a home
  router, can open up to four private subnets through the tunnel.
- **At home on the desktop.** A tray icon, notifications, and a VPN that stays
  up when the window closes.
- **A Quick Settings tile on Android** connects the saved server without
  opening the app. Turning the VPN off from the lock screen asks for an unlock.
- **Your language, set per app** on Android 13 and later, under Settings → Apps
  → KVN → Language.
- **Masked problem reports.** The newest log lines, with
  placeholders for your servers, addresses and keys. Read one before you post
  it: [some values can slip through](docs/problem-report.md).
- **Light and dark**, phones, tablets and windows, in English, German, Dutch
  and Russian.

### Protocols

| Protocol | Notes |
|---|---|
| **VLESS** | TLS or REALITY with XTLS Vision, over TCP or XHTTP; VLESS encryption, ML-DSA-65, Sudoku masks |
| **Hysteria2** | Salamander obfuscation, port hopping |
| **AmneziaWG** | 2.0, 3.0 and 3.1; can run through a VLESS or Hysteria2 server |
| **WireGuard** | Plain, behind a [Phobos](https://github.com/Ground-Zerro/Phobos) obfuscator, or through a VLESS or Hysteria2 server |
| **Shadowsocks 2022** | `2022-blake3-*` ciphers |
| **NaiveProxy** | HTTP/2 over TLS |
| **SSTP** | Windows, MikroTik, SoftEther and Keenetic servers; IPv4 only |
| **OpenConnect** | ocserv, Cisco AnyConnect and Keenetic servers; password login, IPv4 only |

SSTP, OpenConnect and plain WireGuard are not built to get past censorship.
VMess, Trojan, mieru and the legacy Shadowsocks ciphers are left out on
purpose; a saved link for one of them says why it won't connect.

<details>
<summary><b>Ways to add a server</b></summary>

- Paste a share link: `vless://`, `hysteria2://` or `hy2://`, `ss://`,
  `naive+https://`, `phobos://`.
- Scan a QR code on Android (requires Google Play services) and iOS.
- On iOS and in the Android release build, tap a link in a browser or
  messenger to import it. In **KVN Debug**, paste the link instead.
- Open or paste a WireGuard or AmneziaWG config, or the JSON the Amnezia app
  exports.
- Paste an Amnezia `vpn://` key for an AmneziaWG or WireGuard server.
- Fill in a form. SSTP and OpenConnect have no common share link, so they are
  added this way; paste the address a Keenetic router shows and KVN splits it
  into fields.

</details>

## Platforms

| Platform | Requirements | Download |
|---|---|---|
| Android | 8.0 or later · arm64, armv7, x86_64 | APK |
| iOS | 18.6 or later | Not yet: build it with Xcode |
| macOS | Apple silicon | DMG |
| Linux | x86_64 with systemd | DEB, RPM |
| Windows | 10 (1803) or later · x64 · administrator account | MSI ([guide](docs/windows.md)) |

Every package is on the [latest release](https://github.com/AYastrebov/KVN/releases/latest), with a `SHA256SUMS` file to
check it against.

> [!IMPORTANT]
> KVN is in alpha. KVN is a client: bring your own server. The
> [roadmap](ROADMAP.md#where-each-platform-stands) says what has been seen
> working on each platform and what has not.

<details>
<summary><b>Opening an unsigned desktop build</b></summary>

Desktop packages aren't code-signed yet.

- **macOS:** System Settings → Privacy & Security → **Open Anyway**, or run
  `xattr -dr com.apple.quarantine /Applications/KVN.app` once.
- **Windows:** choose **More info → Run anyway** when SmartScreen asks.

</details>

## Build from source

You need JDK 17 and, for iOS, Xcode. For Android, install Android SDK
Platform 37.1. Point `ANDROID_HOME` at the SDK or set `sdk.dir` in
`local.properties` at the repository root. The build downloads the engine,
so you don't need a Rust toolchain.

```bash
git clone https://github.com/AYastrebov/KVN.git
cd KVN

./gradlew :androidApp:assembleDebug   # Android APK
./gradlew :desktopApp:run             # desktop app on this machine
open iosApp/iosApp.xcodeproj          # iOS, in Xcode
```

- **Desktop:** KVN asks to install a small helper that runs the tunnel. Accept
  it: KVN cannot connect without the helper.
- **iOS:** the simulator runs the app but not the VPN. An iPhone needs a paid
  Apple Developer account and
  [a few changes](docs/build.md#ios-on-a-device), and no current build has been
  seen carrying traffic there.

[docs/build.md](docs/build.md) covers packages, signing and building the
engine yourself.

### First connection on Android

1. With one phone or emulator connected over adb, run
   `./gradlew :androidApp:installDebug`.
2. Open **KVN Debug**, tap **+** and add your server. Paste a share link,
   scan a QR code, import a file or enter the details by hand.
3. Tap the power button and approve Android's VPN connection request.
   On Android 13 and later, you can decline notifications and still connect.
   On these versions KVN offers a Quick Settings tile on the first connection.

**KVN Debug** installs alongside **KVN**. Each has its own Quick Settings tile,
settings and saved servers. A fresh debug install starts empty. Only one VPN
can run at a time. Connecting from the other app stops the current VPN and
Android may ask for permission again.

Older debug builds used the release app ID. Their servers stay in the old
installation. If the signing keys differ, Android requires you to uninstall
that build before installing the release. Save your links or configs first.
Uninstalling deletes the saved servers.

## How it works

```mermaid
flowchart LR
    apps["Your apps"] --> tun["System VPN interface"]
    tun --> engine["shoes engine"]
    engine -- "VLESS, Hysteria2, AmneziaWG, …" --> server["Your server"]
    server --> internet["Internet"]
    ui["KVN app"] -. "starts and stops" .-> engine
```

KVN is one codebase in
[Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform.html) and
[Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/). The
engine is [shoes](https://github.com/AYastrebov/shoes), a proxy engine in
Rust, and where it runs depends on the platform:

| Platform | Where the engine runs |
|---|---|
| Android | Inside KVN's `VpnService` |
| iOS | In a Network Extension written in Swift |
| Desktop | In `shoesd`, a small system service that owns the tunnel, the routes and DNS. The app controls it over a local socket that checks who is calling |

[docs/architecture](docs/architecture/overview.md) explains how the pieces fit
together.

## What KVN does and does not hide

- **No analytics and no crash reporting.** A log or a problem report goes
  somewhere only when you share it.
- **An app inside the tunnel can still find your exit address** by asking any
  website, as with every VPN. KVN has no split tunneling yet, so it cannot
  leave chosen apps out.
- **DNS goes through the tunnel**, to Cloudflare, Google, Quad9 or a resolver
  of your own. Inside the tunnel these are plain DNS queries, so your server
  can read them.
- **On iOS some traffic goes around the tunnel by design:** your local network,
  Apple's push notifications, and carrier services such as Wi-Fi Calling.
- **On Android a crash can leave you unprotected.** The tunnel usually stays
  down until you connect again, and traffic goes out directly. To stop it
  instead, turn on **Always-on VPN** and **Block connections without VPN** in
  Android's VPN settings.
- **Your server's name may be looked up in the clear**, when you connect and
  when KVN measures latency. On iOS, choosing Cloudflare, Google or Quad9 as
  the DNS provider encrypts the lookup for connecting, but not the one for
  latency. Saving the server by its IP address avoids the lookup. A server that
  uses TLS then usually needs its name in the SNI field, and your network can
  see that name too.
- **KVN makes a few requests of its own.** While connected it asks `ipwho.is`
  for your exit address and sends `1.1.1.1` a DNS query to time the round
  trip, both through the tunnel. While disconnected it opens a short
  connection to each saved server to measure latency, except servers reached
  over UDP, such as WireGuard and Hysteria2. A setting turns that off.
- **IPv6** is carried on Android, macOS and Linux, to a WireGuard or AmneziaWG
  server that supports it. Otherwise, and always on iOS and Windows, it is
  meant to be blocked. Nobody has
  [confirmed that](ROADMAP.md#1-prove-the-privacy-claims) on an iPhone or an
  Android phone yet. If it fails there, sites you reach over IPv6 see your
  real address.
- **Saved servers are encrypted**, with the key in the Android Keystore, the
  Apple Keychain, DPAPI on Windows or the Secret Service on Linux where there
  is one. On iOS and the desktop the last connection's engine config, which
  holds that server's credentials, is also kept as a plain file in KVN's own
  directory.

Found a hole? Please report it privately: [SECURITY.md](SECURITY.md).

## Contributing

Bug reports, translations and pull requests are welcome. Start with
[CONTRIBUTING.md](CONTRIBUTING.md), and see the [roadmap](ROADMAP.md) for what
is missing.

## Thanks

- [cfal/shoes](https://github.com/cfal/shoes), the engine KVN's fork builds on
- [Amnezia](https://github.com/amnezia-vpn) for AmneziaWG, and
  [Xray](https://github.com/XTLS/Xray-core) for VLESS, REALITY and XHTTP
- [Wintun](https://www.wintun.net), the Windows tunnel driver

## License

[MIT](LICENSE)
