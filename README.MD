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
| **iOS** | C FFI via `shoes.h` | `iosApp/PacketTunnel/Shoes.xcframework` | Separate process (`NEPacketTunnelProvider`) |
| **Desktop** | Subprocess | `desktopApp/resources/shoes` | Child process via `ProcessBuilder` |

### iOS two-process architecture

iOS runs the VPN engine in a **Network Extension** (separate process) because Apple's `NEPacketTunnelProvider` is the only way to capture device traffic. The main app and extension communicate via:

- **App Group shared container** — config YAML (app → NE), error/traffic stats (NE → app)
- **NEVPNManager** — start/stop control, status observation
- **Darwin notifications** — lightweight IPC signals

The extension links shoes statically (~17-19 MB) and runs pure Swift — no Kotlin runtime, no Compose. This stays well within the Network Extension's ~50 MB memory limit.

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
| VLESS | None / TLS / Reality | Full support |
| VMess | None / TLS | Full support |
| Trojan | None / TLS | Full support |
| Shadowsocks | Built-in encryption | Full support |

Share link parsing (`vless://`, `vmess://`, `trojan://`, `ss://`) is fully implemented in the `shared` module.

## Project Structure

```
KVN/
├── shared/             KMP module — config models, VPN state, YAML generation
├── sharedUI/           Compose Multiplatform UI + platform VPN controllers
├── androidApp/         Android app (Activity + VpnService + shoes AAR)
├── iosApp/
│   ├── iosApp/         Main app (SwiftUI + Compose via Swift Export)
│   └── KVNTunnel/      Network Extension (pure Swift + Shoes.xcframework)
├── desktopApp/         Desktop app (Compose for Desktop, JVM)
└── build-logic/        Gradle convention plugin for building shoes from source
```

## Prerequisites

- JDK 17+
- Android SDK (API 36) + NDK
- Xcode 16+ (for iOS)
- Rust + rustup (for building shoes)

## Quick Start

### 1. Build shoes

```bash
./gradlew buildShoesAll              # All platforms

# Or individually:
./gradlew buildShoesAndroid          # → androidApp/libs/shoes-release.aar
./gradlew buildShoesIos              # → iosApp/PacketTunnel/Shoes.xcframework
```

Configure shoes source in root `build.gradle.kts`:
```kotlin
shoesBinary {
    shoesDir.set(file("../shoes"))   // local checkout, or omit to clone from GitHub
}
```

### 2. Run

```bash
# Android
./gradlew :androidApp:assembleDebug

# iOS — open in Xcode
open iosApp/iosApp.xcodeproj

# Desktop
./gradlew :desktopApp:run
```

## Tech Stack

| | |
|---|---|
| Language | Kotlin 2.4.0-Beta2 (Swift Export) |
| UI | Compose Multiplatform 1.10.3 + Material 3 |
| VPN Engine | [shoes](https://github.com/cfal/shoes) (Rust) |
| iOS Interop | Swift Export (closure-based bridge) |
| Networking | Ktor 3.4.3 |
| Serialization | kotlinx.serialization 1.11.0 |
| Logging | Kermit 2.1.0 |
| Build | Gradle 9.4, convention plugin for native binaries |
| Code Quality | ktlint + detekt (pre-commit hook) |

## Security Design

- **No localhost proxy** — TUN-only mode, no SOCKS5/HTTP listener. This is the vulnerability KVN exists to fix.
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
