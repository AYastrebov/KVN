# KRay — Project Guide for Claude

## What Is This

KRay is a minimal, secure VLESS/proxy client for iOS, Android, and Desktop built with Kotlin Multiplatform + Compose Multiplatform. The core VPN engine is Xray-core (Go), wrapped via libXray (mobile) or run as a subprocess (desktop), and exposed to Kotlin through platform-specific bindings.

**Key motivation:** Existing VLESS clients expose an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP. KRay routes traffic directly through the TUN → gVisor → Xray pipeline with no localhost listener.

## Project Structure

```
KRay/
├── krayLib/              # KMP library — wrapper for libXray (the reusable engine)
│   ├── src/
│   │   ├── commonMain/   # expect declarations, config models, KrayEngine API
│   │   ├── androidMain/  # actual: delegates to libXray AAR (Java interop)
│   │   ├── iosMain/      # actual: delegates to LibXray XCFramework (cinterop)
│   │   ├── desktopMain/  # actual: runs xray-core binary as subprocess (JVM)
│   │   └── nativeInterop/cinterop/  # .def file for iOS binding
│   └── libs/
│       ├── android/      # libXray.aar (built from source, gitignored)
│       ├── ios/          # LibXray.xcframework (built from source, gitignored)
│       └── desktop/      # xray binary + geoip.dat/geosite.dat (gitignored)
├── sharedUI/             # Compose Multiplatform UI (depends on krayLib)
│   ├── src/commonMain/   # Shared composables, theme, navigation
│   ├── src/androidMain/  # Android-specific (Ktor OkHttp, coroutines-android)
│   ├── src/desktopMain/  # Desktop-specific (compose.desktop.currentOs, Swing coroutines)
│   └── src/iosMain/      # iOS entry point (MainViewController)
├── androidApp/           # Android application shell (Activity + manifest)
├── desktopApp/           # Desktop application (Compose for Desktop, JVM window)
├── iosApp/               # Native Xcode project (SwiftUI wrapper for SharedUI framework)
└── scripts/
    └── build-libxray.sh  # Builds libXray/xray-core for Android + iOS + Desktop
```

## Module Dependency Graph

```
androidApp  → sharedUI → krayLib → libXray AAR (gomobile)
desktopApp  → sharedUI → krayLib → xray-core binary (subprocess)
iosApp      → sharedUI (SharedUI.framework) → krayLib → LibXray XCFramework (gomobile)
```

## Build Commands

```bash
# App builds
./gradlew :androidApp:assembleDebug              # Android APK
./gradlew :desktopApp:run                         # Run desktop app
./gradlew :desktopApp:packageDmg                  # macOS .dmg
./gradlew :desktopApp:packageMsi                  # Windows .msi
./gradlew :desktopApp:packageDeb                  # Linux .deb

# Module builds
./gradlew :sharedUI:build                         # Shared UI module
./gradlew :krayLib:build                          # Library module

# Build native binaries (requires Go, Python 3, NDK/Xcode)
./scripts/build-libxray.sh all                    # All platforms
./scripts/build-libxray.sh android                # → krayLib/libs/android/libXray.aar
./scripts/build-libxray.sh ios                    # → krayLib/libs/ios/LibXray.xcframework
./scripts/build-libxray.sh desktop                # → krayLib/libs/desktop/xray + geo data
```

## Platform Strategy

| Platform | Engine approach | Binary | Interop |
|----------|---------------|--------|---------|
| Android | gomobile bindings | libXray.aar | Java class `libXray.LibXray` |
| iOS | gomobile bindings | LibXray.xcframework | cinterop (ObjC functions) |
| Desktop (JVM) | subprocess | xray-core binary | `ProcessBuilder` |

Desktop uses the subprocess approach because:
- No gomobile on JVM — gomobile targets Android/iOS only
- No sandbox restrictions on desktop — subprocess is reliable
- Simpler than JNI/JNA with cgo shared libraries
- xray-core binary is a single static Go binary, easy to bundle

## Key Technical Decisions

- **Explicit API** is enabled on krayLib — all public declarations need explicit visibility modifiers
- **Base64-encoded JSON** is the wire format between Kotlin and libXray (gomobile limitation); desktop also uses this format for API consistency
- **KrayEngine** (commonMain) is the high-level typed API; **XrayEngine** (expect/actual) is the low-level bridge
- **Named JVM target:** `jvm("desktop")` — source sets are `desktopMain`/`desktopTest`, not `jvmMain`
- **No DI framework** — manual DI with Kotlin objects/singletons
- **Kermit** for multiplatform logging
- **kotlinx.serialization** for all JSON (de)serialization — no Gson/Moshi

## Coding Conventions

- Package: `com.github.kray.engine` (krayLib), `com.github.kray` (sharedUI)
- Namespace: `com.github.ayastrebov.kray.lib` (krayLib Android), `com.github.ayastrebov.kray` (sharedUI Android)
- Platform files: `FileName.android.kt`, `FileName.ios.kt`, `FileName.desktop.kt`
- JVM target: Java 17
- Min Android SDK: 23, Compile SDK: 36
- Min iOS: 15.0
- Compose Material 3 theming with Material Kolor for dynamic colors
- Desktop window default: 400×700dp (mobile-like form factor)

## Xray-core Configuration Reference

When generating or modifying Xray JSON configs, follow the official documentation strictly. Key points:

### Supported Protocols
- **Inbound:** VLESS, VMess, Trojan, Shadowsocks, SOCKS, HTTP, Dokodemo-door
- **Outbound:** VLESS, VMess, Trojan, Shadowsocks, Freedom, Blackhole, DNS, Loopback

### VLESS Configuration (Primary Protocol)
- `decryption` is always `"none"`
- `flow`: use `"xtls-rprx-vision"` (recommended)
- `encryption`: always `"none"` for outbound users
- Fallbacks: `dest`, `alpn`, `path`, `name`, `xver` fields

### Transports
TCP, WebSocket, gRPC, HTTP/2, HTTPUpgrade, XHTTP/SplitHTTP, mKCP, QUIC

### Security Layers
- `tls`: use `allowInsecure: false` in production; set `fingerprint` for uTLS (`"chrome"`, `"firefox"`, `"safari"`)
- `reality`: advanced anti-detection — `dest`, `serverNames`, `privateKey`, `shortIds`, `publicKey`

### Top-Level Config Structure
```json
{
  "log": {},
  "dns": {},
  "routing": {},
  "inbounds": [],
  "outbounds": [],
  "policy": {},
  "stats": {},
  "transport": {}
}
```

### Routing Rules Match On
`domain`, `ip`, `port`, `network`, `source`, `user`, `inboundTag`, `protocol`

Domain strategies: `AsIs`, `IPIfNonMatch`, `IPOnDemand`

### Security Rules (Never Violate)
- Never set `allowInsecure: true` in generated configs
- Never expose xray API (HandlerService/StatsService) without authentication
- Never open a local SOCKS/HTTP proxy listener — this is the vulnerability KRay exists to fix
- Route `geoip:private` to blackhole to prevent SSRF
- Do not fabricate config fields not in the Xray documentation

## Dependencies (libs.versions.toml)

| Library | Version | Purpose |
|---------|---------|---------|
| Kotlin | 2.3.20 | Language |
| Compose Multiplatform | 1.10.3 | UI framework |
| kotlinx-serialization | 1.11.0 | JSON serialization |
| kotlinx-coroutines | 1.10.2 | Async |
| kotlinx-datetime | 0.7.1 | Timestamps |
| kotlinx-io | 0.9.0 | IO primitives |
| Ktor | 3.4.2 | HTTP client |
| Kermit | 2.1.0 | Logging |
| Multiplatform Settings | 1.3.0 | Key-value storage |
| Androidx Lifecycle | 2.10.0 | ViewModel/lifecycle |
| Androidx Navigation3 | 1.0.0-alpha06 | Navigation |
| Material Kolor | 4.1.1 | Dynamic theming |
| BuildConfig | 6.0.9 | Build constants |
