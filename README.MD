# KRay

A minimal, secure VLESS/proxy client for Android, iOS, and Desktop.

Built with Kotlin Multiplatform + Compose Multiplatform. Powered by [Xray-core](https://github.com/XTLS/Xray-core).

## Why

Existing VLESS mobile clients run an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP ([details](https://habr.com/ru/articles/1020080/)). KRay eliminates this by routing traffic directly through the TUN/engine pipeline with no localhost listener.

## Architecture

```
shared (KMP)          Config models, VPN state, config generation
    |
sharedUI (Compose)    Shared UI across all platforms
    |
 +--+--------+-----------+
 |           |            |
Android     iOS        Desktop
libXray     Network    xray-core
AAR         Extension  subprocess
(in-process)(Swift)    (JVM)
```

Each platform integrates Xray-core differently:

| Platform | Engine | Binary location |
|----------|--------|----------------|
| Android | libXray AAR (gomobile, in-process) | `androidApp/libs/` |
| iOS | LibXray.xcframework (pure Swift Network Extension) | `iosApp/PacketTunnel/` |
| Desktop | xray-core binary (subprocess) | `desktopApp/resources/` |

## Prerequisites

- JDK 17+
- Android SDK (API 36) + NDK
- Xcode 15+ (for iOS)
- Go 1.22+ and Python 3 (for building Xray binaries)

## Quick Start

### 1. Build Xray native binaries

```bash
# All platforms
./gradlew buildXrayAll

# Or individually
./gradlew buildXrayAndroid    # -> androidApp/libs/libXray.aar
./gradlew buildXrayIos        # -> iosApp/PacketTunnel/LibXray.xcframework
./gradlew buildXrayDesktop    # -> desktopApp/resources/xray + geo data
```

Pin specific versions:
```kotlin
// build.gradle.kts
xrayBinary {
    libXrayVersion.set("v26.1.23")
    xrayCoreVersion.set("v1.260327.0")
}
```

### 2. Run

```bash
# Desktop
./gradlew :desktopApp:run

# Android
./gradlew :androidApp:assembleDebug
# or open in Android Studio

# iOS
# Open iosApp/iosApp.xcodeproj in Xcode
```

### 3. Package

```bash
./gradlew :desktopApp:packageDmg    # macOS
./gradlew :desktopApp:packageMsi    # Windows
./gradlew :desktopApp:packageDeb    # Linux
```

## Project Structure

```
KRay/
├── shared/           Lightweight KMP module (models, state, logic)
├── sharedUI/         Compose Multiplatform UI
├── androidApp/       Android app + VpnService
├── desktopApp/       Desktop app (Compose for Desktop)
├── iosApp/           iOS app + Network Extension (Swift)
└── build-logic/      Gradle convention plugin for building Xray binaries
```

## Tech Stack

| | |
|---|---|
| Language | Kotlin 2.3.20 |
| UI | Compose Multiplatform 1.10.3 + Material 3 |
| Networking | Ktor 3.4.2 |
| Serialization | kotlinx.serialization 1.11.0 |
| VPN Engine | Xray-core (VLESS, VMess, Trojan, Shadowsocks) |
| Build | Gradle 9.4, convention plugin for native binaries |

## License

[GPL-3.0](LICENSE)
