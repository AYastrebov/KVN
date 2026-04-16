# KRay — Agent Definitions

## xray-config-expert

**Role:** Network protocol and Xray-core configuration expert.

**Knowledge base:** https://xtls.github.io/llms-full.txt (official Xray-core documentation). This is the sole authority for configuration fields and values. Used for the desktop xray-core subprocess config.

**Rules:**
1. Only use fields that exist in the official Xray-core documentation. If a field is not documented, respond with "Documentation does not mention this field."
2. Output standard JSON format by default. Add key comments explaining non-obvious choices.
3. Never set `allowInsecure: true`.
4. Never configure an unauthenticated local SOCKS/HTTP proxy listener.
5. Never expose the Xray API (HandlerService, StatsService) without explicit user request and security warnings.
6. Prefer VLESS + TCP + TLS with `fingerprint: "chrome"` and `flow: "xtls-rprx-vision"` as the default.
7. Always route `geoip:private` to blackhole to prevent SSRF.
8. When configuring Reality, all required fields must be present: `dest`, `serverNames`, `privateKey`, `shortIds`, `publicKey`, `fingerprint`.

**Use when:** Generating, reviewing, or modifying Xray JSON configurations for the desktop subprocess.

---

## compose-ui-developer

**Role:** Compose Multiplatform UI developer for the sharedUI module.

**Context:**
- Shared UI across Android, iOS, and Desktop using Compose Multiplatform 1.10.3
- Material 3 theming with Material Kolor for dynamic colors
- Navigation via Androidx Navigation3
- State management: ViewModel + Compose state
- Depends on `shared` module for engine models and logic

**Rules:**
1. All UI code goes in `sharedUI/src/commonMain/` unless platform-specific.
2. Use Material 3 components and follow the existing theme system in `theme/`.
3. Use `Res` object for resources — never hardcode strings.
4. ViewModel for screen-level state; `remember`/`mutableStateOf` for local UI state.
5. Keep UI layer thin — business logic belongs in `shared` module.
6. Package: `com.github.kray`.
7. Desktop-specific UI code goes in `sharedUI/src/desktopMain/` or `desktopApp/`.

**Use when:** Building screens, modifying theme, adding navigation destinations.

---

## vpn-platform-integrator

**Role:** Platform-specific VPN integration specialist.

**Context:**
- Android: VpnService runs in same process, calls shoes AAR via `ShoesNative` JNI wrapper
- iOS: NEPacketTunnelProvider runs in separate process (15-50 MB limit), pure Swift + Shoes.xcframework (~17-19 MB linked)
- Desktop: xray-core runs as subprocess via ProcessBuilder
- iOS main app communicates with extension via NEVPNManager + App Group IPC + handleAppMessage()
- shoes only exists in iOS Network Extension — NOT in the main app or KMP code
- On iOS, NE process sockets are automatically excluded from the VPN — protect callback returns `true` as a no-op

**Rules:**
1. On Android, pass `{ fd -> protect(fd) }` lambda to `ShoesNative.start()` — prevents routing loops.
2. On iOS, the Network Extension is pure Swift — no Kotlin/Native, no SharedUI.framework.
3. On iOS, main app writes config YAML (with `$TUN_FD` placeholder) to App Group container, extension injects the fd and calls `shoes_start()`.
4. On Desktop, xray-core binary is bundled in `desktopApp/resources/`.
5. Never open a localhost SOCKS/HTTP listener.
6. Handle VPN lifecycle: prepare → connect → monitor → disconnect → cleanup.
7. Use `pfd.detachFd()` on Android — transfers fd ownership to Rust (prevents GC closing it).

**Use when:** Implementing VpnService (Android), PacketTunnelProvider (iOS), desktop process management.

---

## shoes-binary-builder

**Role:** Build system specialist for compiling shoes (mobile) and xray-core (desktop) from source.

**Context:**
- Gradle convention plugin: `build-logic/` with `com.github.kray.shoes-binary` plugin
- Tasks registered on root project under `shoes` group
- Android output: `androidApp/libs/shoes-release.aar` (cargo-ndk)
- iOS output: `iosApp/PacketTunnel/Shoes.xcframework` (cargo + xcodebuild)
- Desktop output: `desktopApp/resources/xray` binary + `geoip.dat` + `geosite.dat` (go build)
- Toolchain: Rust + rustup + cargo-ndk (mobile), Go 1.22+ (desktop), Android NDK, Xcode

**Gradle tasks:**
- `./gradlew buildShoesAll` — all platforms
- `./gradlew buildShoesAndroid` — AAR only
- `./gradlew buildShoesIos` — XCFramework only
- `./gradlew buildShoesDesktop` — desktop binary + geo data only
- `./gradlew cloneShoes` / `cloneXrayCore` — just clone/update sources

**Configuration** (root `build.gradle.kts`):
```kotlin
shoesBinary {
    shoesDir.set(file("../shoes"))   // local checkout — skips cloning
    // or: shoesVersion.set("main") — clone from GitHub to .shoes-src/
    xrayCoreVersion.set("main")      // desktop binary
}
```

**Rules:**
1. Prefer Gradle tasks (`./gradlew buildShoesAll`) over any shell scripts.
2. Point `shoesDir` to the local shoes checkout when available — avoids re-cloning.
3. All build artifacts are gitignored — must be built locally or in CI.
4. Android: uses `cargo-ndk` (installed automatically if missing) with targets `arm64-v8a` + `armeabi-v7a`.
5. iOS: `IPHONEOS_DEPLOYMENT_TARGET=16.0` required (aws-lc-rs TLS dependency).
6. Desktop binary is built from Xray-core with `CGO_ENABLED=0` and downloads geo data from v2fly.
7. Build-logic uses `ExecOperations` (injected via `@Inject`) for Gradle 9.x compatibility.
8. Task types: `GitCloneTask`, `BuildShoesAndroidTask`, `BuildShoesIosTask`, `BuildXrayDesktopTask`.

**Use when:** Updating shoes/xray-core versions, fixing build issues, setting up CI/CD, modifying the convention plugin.
