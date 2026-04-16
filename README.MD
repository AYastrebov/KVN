# KRay

A minimal, secure VLESS/proxy client for Android, iOS, and Desktop.

Built with Kotlin Multiplatform + Compose Multiplatform. Powered by [shoes](https://github.com/cfal/shoes) (Rust) on mobile and [Xray-core](https://github.com/XTLS/Xray-core) on desktop.

## Why

Existing VLESS mobile clients run an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP ([details](https://habr.com/ru/articles/1020080/)). KRay eliminates this by routing traffic directly through the TUN/engine pipeline with no localhost listener.

## Architecture

```
shared (KMP)          Config models, VPN state, YAML config generation
    |
sharedUI (Compose)    Shared UI across all platforms
    |
 +--+--------+-----------+
 |           |            |
Android     iOS        Desktop
shoes AAR   Network    xray-core
(JNI,       Extension  subprocess
in-process) (Swift)    (JVM)
```

Each platform integrates the engine differently:

| Platform | Engine | Binary location |
|----------|--------|----------------|
| Android | shoes AAR (Rust, JNI, in-process) | `androidApp/libs/` |
| iOS | Shoes.xcframework (pure Swift Network Extension) | `iosApp/PacketTunnel/` |
| Desktop | xray-core binary (subprocess) | `desktopApp/resources/` |

## Prerequisites

- JDK 17+
- Android SDK (API 36) + NDK
- Xcode 16+ (for iOS, min deployment iOS 16.0)
- Rust + rustup (for building shoes)
- Go 1.22+ (for building xray-core desktop binary)

## Quick Start

### 1. Build native binaries

```bash
# All platforms
./gradlew buildShoesAll

# Or individually
./gradlew buildShoesAndroid    # -> androidApp/libs/shoes-release.aar
./gradlew buildShoesIos        # -> iosApp/PacketTunnel/Shoes.xcframework
./gradlew buildShoesDesktop    # -> desktopApp/resources/xray + geo data
```

Configure in root `build.gradle.kts`:
```kotlin
shoesBinary {
    shoesDir.set(file("../shoes"))   // local checkout, or omit to clone from GitHub
    xrayCoreVersion.set("main")      // desktop binary version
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
├── shared/           Lightweight KMP module (models, state, YAML config generation)
├── sharedUI/         Compose Multiplatform UI
├── androidApp/       Android app + VpnService + shoes AAR
├── desktopApp/       Desktop app (Compose for Desktop)
├── iosApp/           iOS app + Network Extension (Swift + Shoes.xcframework)
└── build-logic/      Gradle convention plugin for building native binaries
```

## Tech Stack

| | |
|---|---|
| Language | Kotlin 2.3.20 |
| UI | Compose Multiplatform 1.10.3 + Material 3 |
| VPN Engine (mobile) | shoes 0.2.x (Rust, ~17-19 MB linked on iOS) |
| VPN Engine (desktop) | xray-core (subprocess) |
| Networking | Ktor 3.4.2 |
| Serialization | kotlinx.serialization 1.11.0 |
| Build | Gradle 9.4, convention plugin for native binaries |

## License

[GPL-3.0](LICENSE)
