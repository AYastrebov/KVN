# KVN — Project Guide for Claude

## What Is This

**KVN** stands for **Kotlin VPN Network**.

KVN is a minimal, secure VLESS/proxy client for iOS, Android, and Desktop built with Kotlin Multiplatform + Compose Multiplatform. The core VPN engine is **shoes** (Rust), integrated as a native library: AAR on Android, static lib in Swift Network Extension on iOS, subprocess on Desktop.

**Key motivation:** Existing VLESS clients expose an unauthenticated local SOCKS5 proxy, allowing any app on the device to discover the VPN exit IP. KVN eliminates this vulnerability by design.

## Project Structure

```
KVN/
├── shared/               # KMP module — config models, VPN state, engine logic (no UI, no engine code)
│   └── src/commonMain/   # Shared across all platforms
├── sharedUI/             # Compose Multiplatform UI (depends on shared)
│   ├── src/commonMain/   # Shared composables, theme, navigation
│   ├── src/androidMain/  # Android-specific (Ktor OkHttp, coroutines-android)
│   ├── src/desktopMain/  # Desktop-specific (compose.desktop.currentOs, Swing)
│   └── src/iosMain/      # iOS entry point (MainViewController)
├── androidApp/           # Android app (Activity + VpnService + shoes-release.aar)
│   └── libs/             # shoes-release.aar (gitignored, built from source)
├── desktopApp/           # Desktop app (Compose for Desktop, JVM window)
│   └── resources/        # xray binary + geoip.dat/geosite.dat (gitignored)
├── iosApp/               # Native Xcode project
│   ├── iosApp/           # Main app (SwiftUI wrapper for SharedUI framework)
│   └── PacketTunnel/     # Network Extension (pure Swift + Shoes.xcframework)
├── build-logic/          # Gradle convention plugin for building native binaries
│   └── src/main/kotlin/com/github/kray/gradle/
│       ├── ShoesBinaryPlugin.kt        # Registers all build tasks
│       ├── ShoesBinaryExtension.kt     # Configurable versions and source dir
│       ├── GitCloneTask.kt             # Clone/update git repos
│       ├── BuildShoesAndroidTask.kt    # cargo-ndk → AAR
│       ├── BuildShoesIosTask.kt        # cargo → XCFramework
│       └── BuildXrayDesktopTask.kt     # go build → binary + geo data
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
   │ shoes AAR   │    │NEVPNManager │    │ xray-core   │
   │ (JNI,       │    │+ App Group  │    │ (subprocess) │
   │ in-process) │    │   IPC       │    │ ProcessBuilder│
   └─────────────┘    └──────┬──────┘    └─────────────┘
                             │
                    ┌────────▼────────┐
                    │ PacketTunnel    │
                    │ (Pure Swift)    │
                    │ Shoes.xcfw      │
                    └─────────────────┘
```

| Platform | Engine | Binary | Where shoes lives |
|----------|--------|--------|-------------------|
| Android | In-process (JNI, `libshoes.so`) | androidApp/libs/shoes-release.aar | androidApp |
| iOS | Separate process (Network Extension) | iosApp/PacketTunnel/Shoes.xcframework | Network Extension only (17-19 MB linked) |
| Desktop | Subprocess | desktopApp/resources/shoes[.exe] | desktopApp |

**iOS key constraint:** SharedUI.framework is too heavy (Compose + Kotlin runtime) for the Network Extension's 15-50 MB memory limit. shoes statically links into the extension at ~17-19 MB, leaving ~30 MB headroom. Main app communicates via NEVPNManager + App Group IPC.

## Build Commands

```bash
# Build native binaries (Gradle convention plugin)
./gradlew buildShoesAll                           # All platforms
./gradlew buildShoesAndroid                       # → androidApp/libs/shoes-release.aar
./gradlew buildShoesIos                           # → iosApp/PacketTunnel/Shoes.xcframework
./gradlew buildShoesDesktop                       # → desktopApp/resources/xray + geo data

# App builds
./gradlew :androidApp:assembleDebug              # Android APK
./gradlew :desktopApp:run                         # Run desktop app
./gradlew :desktopApp:packageDmg                  # macOS .dmg

# Module builds
./gradlew :shared:build                           # Shared module
./gradlew :sharedUI:build                         # UI module
```

Configure in root `build.gradle.kts`:
```kotlin
shoesBinary {
    shoesDir.set(file("../shoes"))    // local checkout, or omit to clone from GitHub
}
```

## Key Technical Decisions

- **shoes (Rust) as VPN engine** — 17-19 MB linked on iOS (vs 77 MB for libXray dynamic framework), 10 MB AAR on Android. Fits comfortably in the Network Extension memory budget.
- **No engine code in shared KMP** — shoes integrates at the app level (Android JNI, iOS Swift extension). The `shared` module generates YAML config strings only.
- **iOS: pure Swift Network Extension** — shoes statically links into the extension. SharedUI.framework is too heavy (Compose + Kotlin runtime) for the NE memory limit.
- **Config format: YAML** — shoes consumes plain YAML. No base64 encoding, no separate `setTunFd()` call — TUN fd is embedded in the config string.
- **Routing is server-side** — the client blocks private IPs via hardcoded CIDR masks and routes all other traffic to the proxy. No GeoIP/GeoSite needed on the client.
- **One engine, one config format** — shoes runs on all three platforms (Android JNI, iOS static lib, Desktop subprocess). Single YAML format everywhere.
- **shared module has no UI dependencies** — lightweight, just serialization + coroutines + models + YAML config generation
- **Gradle convention plugin** (`build-logic/`) for building binaries — provides caching and IDE integration
- **Kermit** for multiplatform logging
- **kotlinx.serialization** for all JSON/YAML serialization — no Gson/Moshi

## Coding Conventions

- Package: `com.github.kvn.engine` (shared), `com.github.kvn` (sharedUI)
- JVM target: Java 17
- Min Android SDK: 23, Compile SDK: 36, Min iOS: 15.0
- Compose Material 3 theming with Material Kolor

## shoes Configuration Reference

Official docs: https://github.com/cfal/shoes — see `CONFIG.md` and `examples/`

### Security Rules (Never Violate)
- Never open a local SOCKS/HTTP proxy listener — this is the vulnerability KVN exists to fix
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

MIT

## Static analysis gate

A pre-commit hook runs `./gradlew ktlintCheck detekt` on every commit. The
hook is installed automatically by `./gradlew build` / `check` / `assemble` /
`test` (idempotent — a no-op if already up to date).

**On hook failure:**

1. **Auto-fixable issues (whitespace, indentation, import order, trailing
   commas):** run `./gradlew ktlintFormat`, then `git add -u` to re-stage the
   auto-fixed files, then re-commit.
2. **Rule violations that ktlintFormat does NOT auto-fix** — including
   `no-wildcard-imports`, `no-unused-imports`, `package-name`, and most
   detekt code smells (`MagicNumber`, `LongMethod`, `TooGenericExceptionCaught`,
   etc.): no auto-fix available. Read the failure output (file:line:rule)
   printed by the hook, or open the detekt report at
   `<module>/build/reports/detekt/detekt.html`, fix by hand, re-stage, commit.
3. **Never bypass with `--no-verify`.** If the gate is wrong, fix the gate;
   if you can't figure out the right fix, stop and ask.

**Baseline policy:** existing violations are absorbed into per-module
baseline files at `<module>/config/baselines/`. ktlint uses one file per
module; detekt uses one file per *source set* (a quirk of detekt 1.23.x with
KMP — see the `[build] Add detekt …` commit message for context).

Only `./gradlew regenerateAnalysisBaselines` should regenerate baselines, and
only in a deliberate "paying down debt" commit — never silently drift them
as part of unrelated work.

**Android Lint** is not part of the gate. Run on demand with
`./gradlew :androidApp:lint`.
