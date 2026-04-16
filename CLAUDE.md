# KRay — Project Guide for Claude

## What Is This

KRay is a minimal, secure VLESS/proxy client for iOS, Android, and Desktop built with Kotlin Multiplatform + Compose Multiplatform. The core VPN engine is Xray-core (Go), integrated differently per platform: AAR on Android, subprocess on Desktop, pure Swift Network Extension on iOS.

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

| Platform | Engine | Binary | Where libXray lives |
|----------|--------|--------|-------------------|
| Android | In-process (gomobile AAR) | androidApp/libs/libXray.aar | androidApp |
| iOS | Separate process (Network Extension) | iosApp/PacketTunnel/LibXray.xcframework | Network Extension only |
| Desktop | Subprocess | desktopApp/resources/xray | desktopApp |

**iOS key constraint:** SharedUI.framework is too heavy (Compose + Kotlin runtime) for the Network Extension's 15-50MB memory limit. LibXray lives solely in the Swift extension. Main app communicates via NEVPNManager + App Group IPC.

## Build Commands

```bash
# Build Xray native binaries (Gradle convention plugin)
./gradlew buildXrayAll                            # All platforms
./gradlew buildXrayAndroid                        # → androidApp/libs/libXray.aar
./gradlew buildXrayIos                            # → iosApp/PacketTunnel/LibXray.xcframework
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

- **No libXray in shared KMP code** — each platform integrates libXray/xray-core at the app level
- **iOS: pure Swift Network Extension** — avoids duplicating LibXray binary in main app + extension
- **shared module has no UI dependencies** — lightweight, just serialization + coroutines + models
- **Gradle convention plugin** (`build-logic/`) for building Xray binaries — replaces shell scripts, provides caching and IDE integration
- **Kermit** for multiplatform logging
- **kotlinx.serialization** for all JSON — no Gson/Moshi

## Coding Conventions

- Package: `com.github.kray.engine` (shared), `com.github.kray` (sharedUI)
- JVM target: Java 17
- Min Android SDK: 23, Compile SDK: 36, Min iOS: 15.0
- Compose Material 3 theming with Material Kolor

## Xray-core Configuration Reference

Official docs: https://xtls.github.io/llms-full.txt

### Security Rules (Never Violate)
- Never set `allowInsecure: true` in generated configs
- Never expose xray API (HandlerService/StatsService) without authentication
- Never open a local SOCKS/HTTP proxy listener — this is the vulnerability KRay exists to fix
- Route `geoip:private` to blackhole to prevent SSRF
- Do not fabricate config fields not in the Xray documentation
- Prefer VLESS + TCP + TLS with `fingerprint: "chrome"` and `flow: "xtls-rprx-vision"`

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
