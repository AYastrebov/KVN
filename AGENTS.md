# KVN — Kotlin VPN Network

A VLESS/proxy VPN client for Android, iOS and desktop (macOS, Linux, Windows),
in Kotlin Multiplatform and Compose Multiplatform, on the **shoes** engine
(Rust). Most VLESS clients expose an unauthenticated local SOCKS5 proxy that
lets any app on the device learn the VPN's exit IP. KVN exists to not do that.

## Security rules — never violate

- Never open a local SOCKS/HTTP proxy listener, and never emit an inbound
  listener in a generated config. TUN-only: configs use `device_fd`.
- Always emit the private-range deny rules: `10.0.0.0/8`, `172.16.0.0/12`,
  `192.168.0.0/16`, `127.0.0.0/8`, `169.254.0.0/16`, `::1/128`, `fc00::/7`.
  The one exception: the home networks a user set on an SSTP or OpenConnect
  server are carved out of that list (`HomeNetwork.carveOut`); nothing else
  is.
- Never a `/0` mask in a generated config: in shoes a `/0` of either family
  matches every address of both, and the first matching rule wins. The allow
  rule is spelled as halves — `0.0.0.0/1` + `128.0.0.0/1`, plus `::/1` +
  `8000::/1` where IPv6 is carried — and where IPv6 is dropped instead, the
  `::/0` block comes last. A `::/0` block ahead of the allow rule blocks the
  whole tunnel — it did, from 2026-10-06 to 2026-10-23. See
  `docs/shoes-engine.md`.
- Use encrypted DNS (DoH) when available, so the proxy's hostname never
  reaches the local ISP in plaintext. DoH URLs must be IP-based.
- Prefer VLESS + TLS/REALITY with `vision: true`.
- Supported protocols: VLESS (+REALITY, over TCP or XHTTP), Hysteria2, AmneziaWG 2.0/3.0/3.1,
  Shadowsocks 2022 (`2022-blake3-*` only), NaiveProxy, WireGuard (plain or
  behind a Phobos obfuscator), SSTP, OpenConnect.
  VMess and Trojan were removed as structurally unviable, and mieru because the
  engine dropped it — do not reintroduce them without revisiting that decision.
- Never invent a shoes config field. shoes refuses unknown fields, so check a
  key against its config structs at the pinned release, not against CONFIG.md,
  which is incomplete — see `docs/shoes-engine.md`.

## Commands

```bash
./gradlew :androidApp:assembleDebug                 # Android APK
./gradlew :desktopApp:run                           # desktop app
./gradlew :shared:allTests                          # shared, every target incl. iOS
./gradlew :sharedUI:build                           # UI, every target incl. iOS
./gradlew :sharedUI:desktopTest :androidApp:testDebugUnitTest :desktopApp:test
./gradlew -p build-logic test                       # the convention plugins
./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt   # the gate
```

iOS builds only through Xcode (`iosApp/iosApp.xcodeproj`); Gradle cannot build
the app or the extension. From the command line (arm64 only, as shoes ships no
x86_64 simulator library):

```bash
xcodebuild build -project iosApp/iosApp.xcodeproj -scheme KVNApp \
  -destination 'generic/platform=iOS Simulator' ARCHS=arm64 CODE_SIGNING_ALLOWED=NO
```

## What "done" means

- The tests of every module you touched pass, and **both** gate invocations
  pass. `build-logic` is an included build: the root gate does not reach it.
- If you touched common code, the iOS targets compiled too
  (`:shared:allTests`, `:sharedUI:build`). JVM tests cannot catch a
  Kotlin/Native-only failure — a comma in a backtick test name, for one,
  compiles on the JVM and breaks every iOS target.
- If you touched `sharedUI`'s public API, a dependency or the Kotlin version,
  the `xcodebuild` line above passes too: only it compiles the Swift that Swift
  Export generates.
- Never make a check pass without fixing the cause: no deleting or weakening
  a test, no regenerating a baseline to absorb new findings, no loosening a
  rule, no `--no-verify`, no `--no-gpg-sign`. If the gate is wrong, fix the
  gate and say so.
- Say what you could not verify. A real device and a live tunnel are the usual
  gaps; "it compiles" is not "it connects".

## Conventions

- Versions come from `gradle/libs.versions.toml` and nowhere else. Ask before
  adding a dependency.
- Packages: `com.github.kvn.engine` for models and YAML in `shared`, plus the
  platform-free `viewmodel` (the saved-config model), `storage`, `vpn`,
  `diagnostics`, `latency` and `net` packages that moved there from
  `sharedUI` on 2026-10-24; `com.github.kvn` in `sharedUI`. JVM target 17 everywhere, `desktopApp` included — its bytecode target is
  deliberately independent of the JetBrains Runtime 21 it runs on and ships. Android min SDK 26 (why:
  `docs/shoes-upstream-issues.md` §10), compile 37.1, target 36.
- `shared` holds models, YAML generation and platform-free session logic —
  no engine *integration*: JNI, gRPC, the Network Extension and every OS API
  stay in the apps.
- JSON through kotlinx.serialization only; logging through Kermit.
- User-visible strings through `Res.string`, never a literal: the app ships
  four languages.
- Backtick test names: no commas (see above).
- Use every result: main code compiles with the unused return value checker
  in `full` mode. A result dropped on purpose is `val _ = call()`; a function
  whose result is a by-product gets `@IgnorableReturnValue`.
- Format one module, never the repo: `./gradlew :<module>:ktlintFormat`. A
  bare `ktlintFormat` rewrites dozens of untouched files.

## Layout

```
shared/       KMP: config models, VPN state, shoes YAML generation (no UI)
sharedUI/     Compose Multiplatform UI for all three platforms
androidApp/   Activity + VpnService; shoes in-process over JNI
iosApp/       SwiftUI host app + KVNTunnel, a pure-Swift Network Extension
desktopApp/   Compose for Desktop; drives the privileged `shoesd` daemon over gRPC
build-logic/  Gradle convention plugins: shoes artifact fetch, desktop packaging
site/         The landing page on GitHub Pages: one HTML file, one stylesheet
```

## Read before working on…

| Area | Read |
|------|------|
| How the pieces fit; where the engine lives per platform | `docs/architecture/overview.md` |
| Android: the VpnService, descriptor ownership, signing, ABIs, R8 | `docs/architecture/android.md` |
| iOS: Swift Export, the Network Extension, App Group IPC | `docs/architecture/ios.md` |
| Desktop: the `shoesd` daemon, JetBrains Runtime, packaging | `docs/architecture/desktop.md` |
| UI rules, adaptive layout, checking a layout at font scale 1.15 | `docs/architecture/ui.md` |
| The problem report, and what its redactor guarantees and does not | `docs/problem-report.md` |
| shoes: what config it accepts, protocol notes by release, the FFI | `docs/shoes-engine.md` |
| Build commands, fetching shoes, bumping shoes or Gradle, dependency notes | `docs/build.md` |
| The pre-commit gate, baselines, and when its output lies | `docs/static-analysis.md` |
| Known defects, and the IPv6 behaviour still unverified on a device | `docs/known-issues-ipv6-leak.md`, `ROADMAP.md` |
| Problems that belong in the shoes repo | `docs/shoes-upstream-issues.md` |

## License

MIT
