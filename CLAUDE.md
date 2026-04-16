# KRay — Project Guide for Claude

## What Is This

KRay is a minimal, secure VLESS/proxy client for iOS, Android, and Desktop built with Kotlin Multiplatform + Compose Multiplatform. The core VPN engine is **shoes** (Rust), integrated as a native library: AAR on Android, static lib in Swift Network Extension on iOS, subprocess on Desktop.

**Key motivation:** Existing VLESS clients expose an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP. KRay eliminates this vulnerability by design.

## Project Structure

```
KRay/
├── shared/               # KMP module — config models, VPN state, engine logic (no UI, no libXray)
│   └── src/commonMain/   # Shared across all platforms
├── sharedUI/             # Compose Multiplatform UI (depends on shared)
│   ├── src/commonMain/   # Shared composables, theme, navigation
│   ├── src/androidMain/  # Android-specific (Ktor OkHttp, coroutines-android)
│   ├── src/desktopMain/  # Desktop-specific (compose.desktop.currentOs, Swing)
│   └── src/iosMain/      # iOS entry point (MainViewController)
├── androidApp/           # Android app (Activity + VpnService + libXray.aar)
│   └── libs/             # libXray.aar (gitignored, built from source)
├── desktopApp/           # Desktop app (Compose for Desktop, JVM window)
│   └── resources/        # xray binary + geoip.dat/geosite.dat (gitignored)
├── iosApp/               # Native Xcode project
│   ├── iosApp/           # Main app (SwiftUI wrapper for SharedUI framework)
│   └── PacketTunnel/     # Network Extension (pure Swift + LibXray.xcframework)
├── build-logic/          # Gradle convention plugin for building Xray native binaries
│   └── src/main/kotlin/com/github/kray/gradle/
│       ├── XrayBinaryPlugin.kt         # Registers all build tasks
│       ├── XrayBinaryExtension.kt      # Configurable versions
│       ├── GitCloneTask.kt             # Clone/update git repos
│       ├── BuildXrayAndroidTask.kt     # gomobile → AAR
│       ├── BuildXrayIosTask.kt         # gomobile → XCFramework
│       └── BuildXrayDesktopTask.kt     # go build → binary + geo data
└── scripts/
    └── build-libxray.sh  # Legacy shell script (prefer Gradle tasks)
```

## Platform Architecture

```
                    ┌──────────────────────────┐
                    │   shared (KMP module)     │
                    │   Config models, state,   │
                    │   config generation        │
                    └─────────┬────────────────┘
                              │
          ┌───────────────────┼───────────────────┐
          │                   │                   │
   ┌──────▼──────┐    ┌──────▼──────┐    ┌──────▼──────┐
   │ androidApp  │    │  iosApp     │    │ desktopApp  │
   │             │    │             │    │             │
   │ libXray AAR │    │NEVPNManager │    │ xray-core   │
   │ (in-process)│    │+ App Group  │    │ (subprocess) │
   │ VpnService  │    │   IPC       │    │ ProcessBuilder│
   └─────────────┘    └──────┬──────┘    └─────────────┘
                             │
                    ┌────────▼────────┐
                    │ PacketTunnel    │
                    │ (Pure Swift)    │
                    │ LibXray.xcfw    │
                    └─────────────────┘
```

| Platform | Engine | Binary | Where shoes lives |
|----------|--------|--------|-------------------|
| Android | In-process (JNI, `libshoes.so`) | androidApp/libs/shoes-release.aar | androidApp |
| iOS | Separate process (Network Extension) | iosApp/PacketTunnel/Shoes.xcframework | Network Extension only (17-19 MB linked) |
| Desktop | Subprocess | desktopApp/resources/xray | desktopApp (xray-core binary) |

**iOS key constraint:** SharedUI.framework is too heavy (Compose + Kotlin runtime) for the Network Extension's 15-50 MB memory limit. shoes statically links into the extension at ~17-19 MB, leaving ~30 MB headroom. Main app communicates via NEVPNManager + App Group IPC.

## Build Commands

```bash
# Build native binaries
./gradlew buildXrayAll                            # All platforms
./gradlew buildXrayAndroid                        # → androidApp/libs/shoes-release.aar
./gradlew buildXrayIos                            # → iosApp/PacketTunnel/Shoes.xcframework
./gradlew buildXrayDesktop                        # → desktopApp/resources/xray + geo data

# App builds
./gradlew :androidApp:assembleDebug              # Android APK
./gradlew :desktopApp:run                         # Run desktop app
./gradlew :desktopApp:packageDmg                  # macOS .dmg

# Module builds
./gradlew :shared:build                           # Shared module
./gradlew :sharedUI:build                         # UI module
```

Configure Xray versions in root `build.gradle.kts`:
```kotlin
xrayBinary {
    libXrayVersion.set("main")        // or pin: "v26.1.23"
    xrayCoreVersion.set("main")       // or pin: "v1.260327.0"
}
```

## Key Technical Decisions

- **shoes (Rust) as VPN engine** — 17-19 MB linked on iOS (vs 77 MB for libXray dynamic framework), 10 MB AAR on Android. Fits comfortably in the Network Extension memory budget.
- **No engine code in shared KMP** — shoes integrates at the app level (Android JNI, iOS Swift extension). The `shared` module generates YAML config strings only.
- **iOS: pure Swift Network Extension** — shoes statically links into the extension. SharedUI.framework is too heavy (Compose + Kotlin runtime) for the NE memory limit.
- **Config format: YAML** — shoes consumes plain YAML. No base64 encoding, no separate `setTunFd()` call — TUN fd is embedded in the config string.
- **Routing is server-side** — the client blocks private IPs via hardcoded CIDR masks and routes all other traffic to the proxy. No GeoIP/GeoSite needed on the client.
- **shared module has no UI dependencies** — lightweight, just serialization + coroutines + models + YAML config generation
- **Gradle convention plugin** (`build-logic/`) for building binaries — replaces shell scripts, provides caching and IDE integration
- **Kermit** for multiplatform logging
- **kotlinx.serialization** for all JSON/YAML serialization — no Gson/Moshi

## Coding Conventions

- Package: `com.github.kray.engine` (shared), `com.github.kray` (sharedUI)
- JVM target: Java 17
- Min Android SDK: 23, Compile SDK: 36, Min iOS: 15.0
- Compose Material 3 theming with Material Kolor

## shoes Configuration Reference

Official docs: https://github.com/cfal/shoes — see `CONFIG.md` and `examples/`

### Security Rules (Never Violate)
- Never open a local SOCKS/HTTP proxy listener — this is the vulnerability KRay exists to fix
- Always include private IP CIDR deny rules to prevent SSRF (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `127.0.0.0/8`, `169.254.0.0/16`, `::1/128`, `fc00::/7`)
- TUN-only mode — no inbound listeners in generated configs
- Prefer VLESS + TLS/REALITY with `vision: true` (xtls-rprx-vision equivalent)
- Do not fabricate config fields not in shoes documentation

## Dependencies (libs.versions.toml)

| Library | Version | Purpose |
|---------|---------|---------|
| Kotlin | 2.3.20 | Language |
| Compose Multiplatform | 1.10.3 | UI framework |
| kotlinx-serialization | 1.11.0 | JSON serialization |
| kotlinx-coroutines | 1.10.2 | Async |
| kotlinx-datetime | 0.7.1 | Timestamps |
| Ktor | 3.4.2 | HTTP client |
| Kermit | 2.1.0 | Logging |
| Multiplatform Settings | 1.3.0 | Key-value storage |
| Androidx Lifecycle | 2.10.0 | ViewModel/lifecycle |
| Androidx Navigation3 | 1.0.0-alpha06 | Navigation |
| Material Kolor | 4.1.1 | Dynamic theming |

## License

GPL-3.0
