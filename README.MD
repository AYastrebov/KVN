# KVN — Kotlin VPN Network

A minimal, secure VLESS/proxy client for Android, iOS, and Desktop.

Built with **Kotlin Multiplatform** + **Compose Multiplatform**. Powered by [shoes](https://github.com/cfal/shoes) (Rust) as the VPN engine on all platforms.

## Why

Existing VLESS mobile clients run an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP ([details](https://habr.com/ru/articles/1020080/)). KVN eliminates this by routing traffic directly through the TUN device — no localhost listener, ever.

## Architecture

```
shared (KMP)             Config models, VPN state, YAML config generation
    │
sharedUI (Compose MP)    Shared UI + platform VPN controllers
    │
 ┌──┴──────┬──────────┐
 │         │          │
Android   iOS       Desktop
shoes AAR  Network   shoes
(JNI)     Extension  subprocess
           (Swift)
```

### How each platform integrates shoes

| Platform | Integration | Binary | Process model |
|----------|-------------|--------|---------------|
| **Android** | `ShoesNative` JNI (`libshoes.so`) | `androidApp/libs/shoes-release.aar` | In-process, inside `VpnService` |
| **iOS** | `ShoesTunnel` Swift package (`ShoesPacketTunnelProvider` over the C FFI) | SwiftPM binary target → `Shoes.xcframework` | Separate process (`NEPacketTunnelProvider`) |
| **Desktop** | Subprocess | `desktopApp/resources/shoes` | Child process via `ProcessBuilder` |

### iOS two-process architecture

iOS runs the VPN engine in a **Network Extension** (separate process) because Apple's `NEPacketTunnelProvider` is the only way to capture device traffic. The main app and extension communicate via:

- **App Group shared container** — config YAML (app → NE), error/traffic stats (NE → app)
- **NEVPNManager** — start/stop control, status observation
- **Darwin notifications** — lightweight IPC signals

The extension links shoes statically (device Release: 14 MB executable, ~7.5 MB mapped) and runs pure Swift — no Kotlin runtime, no Compose. This stays well within the Network Extension's ~50 MB memory limit. The app links only `ShoesTunnelHost`, which carries no engine code.

The main app uses **Swift Export** (Kotlin 2.4) to bridge Compose UI with Swift's `NEVPNManager` via a closure-based factory pattern (`createIosVpnBridge`).

### Android architecture

Android runs shoes in-process via JNI inside a foreground `VpnService`. The service:
- Pre-resolves the proxy hostname before installing the TUN (avoids DNS loops)
- Excludes the proxy IP from TUN routes (`excludeRoute`, API 33+)
- Passes `VpnService.protect()` as a socket protector callback
- Receives traffic stats via `TrafficListener` callback
- Monitors network changes and restarts shoes on connectivity transitions

### Supported protocols

| Protocol | Security | Status |
|----------|----------|--------|
| VLESS | None / TLS / REALITY (+Vision) | Full support |
| Hysteria2 | QUIC + TLS, Salamander obfs | Full support |
| AmneziaWG 2.0 / 3.0 / 3.1 | WireGuard + obfuscation | Full support |
| Shadowsocks 2022 | Built-in encryption | Full support |
| NaiveProxy | TLS + HTTP/2 CONNECT | Full support |
| mieru | XChaCha20-Poly1305, TCP transport | Client, TCP only |
| WireGuard | None (plaintext handshake) | Full support |

Share link parsing (`vless://`, `hy2://` / `hysteria2://`, `ss://`,
`naive+https://`, `mierus://`, and WireGuard/AmneziaWG `[Interface]` INI) is
implemented in the `shared` module, and every protocol can also be entered or
edited through the manual form — editing round-trips a saved config without
losing fields.

**Deliberately unsupported.** VMess and Trojan were removed: VLESS supersedes
VMess outright, and Trojan is identifiable from handshake-phase packet sizes
(TLS-in-TLS). Shadowsocks accepts only `2022-blake3-*` ciphers — the legacy
AEAD ciphers are what the GFW's active-probing attack targets. A saved link for
a removed protocol reports why rather than silently failing to connect.

Plain WireGuard is kept for networks that do not inspect it, but it is trivially
DPI-identifiable; prefer AmneziaWG anywhere that matters.

## Project Structure

```
KVN/
├── shared/             KMP module — config models, VPN state, YAML generation
├── sharedUI/           Compose Multiplatform UI + platform VPN controllers
├── androidApp/         Android app (Activity + VpnService + shoes AAR)
├── iosApp/
│   ├── iosApp/         Main app (SwiftUI + Compose via Swift Export)
│   └── KVNTunnel/      Network Extension (pure Swift, subclasses ShoesPacketTunnelProvider)
├── desktopApp/         Desktop app (Compose for Desktop, JVM)
└── build-logic/        Gradle convention plugin for fetching the shoes AAR
```

## Prerequisites

- JDK 17+
- Android SDK (API 37 to compile; the app targets 36)
- Xcode 16+ (for iOS)

## Quick Start

### 1. Fetch shoes

Prebuilt artifacts are downloaded from the
[shoes releases](https://github.com/AYastrebov/shoes/releases) — no Rust
toolchain needed.

```bash
./gradlew downloadShoesAndroid       # → androidApp/libs/shoes-release.aar
```

The version is pinned by `shoes` in `gradle/libs.versions.toml`. Downloads are
cached per release tag and checksum-verified, and Android builds fetch the AAR
automatically. iOS needs nothing from Gradle: the Xcode project depends on the
[`ShoesTunnel` Swift package](https://github.com/AYastrebov/shoes/blob/mobile/swift/README.md)
(`ShoesTunnel` for the extension, `ShoesTunnelHost` for the app)
from the same repository, pinned to the same release, and SwiftPM downloads the
XCFramework when the project is opened or built.

### 2. Run

```bash
# Android
./gradlew :androidApp:assembleDebug

# iOS — open in Xcode
open iosApp/iosApp.xcodeproj

# Desktop — parked: :desktopApp is commented out of settings.gradle.kts,
# so this fails until it is re-included
./gradlew :desktopApp:run
```

## Tech Stack

- **Kotlin Multiplatform** + **Compose Multiplatform** — shared UI and logic across Android, iOS, Desktop
- **[shoes](https://github.com/cfal/shoes)** (Rust) — VPN engine on all platforms
- **Swift Export** (Kotlin 2.4) — iOS interop without ObjC bridging

## Security Design

- **No localhost proxy** — TUN-only mode, no SOCKS5/HTTP listener. This is the vulnerability KVN exists to fix.
- **Encrypted DNS** — configurable DoH providers (Cloudflare, Google, Quad9) for shoes' internal hostname resolution. Prevents proxy hostname leaking over plaintext DNS.
- **Private IP deny rules** — all generated configs block `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `127.0.0.0/8`, `169.254.0.0/16`, `::1/128`, `fc00::/7`
- **iOS: `includeAllNetworks`** — ensures all traffic routes through the tunnel (with exclusions for local network, APNs, cellular services)
- **Android: route exclusion** — proxy server IP excluded from TUN routes to prevent loops

## Code Quality

A pre-commit hook runs ktlint and detekt on every commit.

| Command | Purpose |
|---------|---------|
| `./gradlew ktlintFormat` | Auto-fix formatting issues |
| `./gradlew regenerateAnalysisBaselines` | Refresh baselines after fixing violations |

## License

[MIT](LICENSE)
