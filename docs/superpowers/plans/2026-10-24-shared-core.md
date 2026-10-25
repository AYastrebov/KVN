# Shared Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One copy of the non-UI, non-engine-integration logic the three apps share, living in `shared`, so a fix lands once.

**Architecture:** Three phases. Phase 1 moves code that is already platform-free out of `sharedUI` into `shared` unchanged, unifies host resolution and deletes one duplicate fetcher. Phase 2 extracts the connect pipeline (`TunnelPlan`) and the small duplicated helpers. Phase 3 moves the desktop controller's state machine to `shared` over the engine seam and turns the Android service and the iOS controller into engine adapters.

**Tech Stack:** Kotlin Multiplatform (`shared`, iOS targets included), Compose Multiplatform (`sharedUI`), Kotlin/JVM 17 (`desktopApp`), Android (`androidApp`), kotlin.test.

**Spec:** `docs/superpowers/specs/2026-10-24-shared-core-design.md`

## Global Constraints

- `shared` is common code: every change compiles for iOS (`:shared:allTests`, `:sharedUI:build`). Backtick test names without commas.
- Phase 1 moves files without renaming packages. Renames are a follow-up of their own.
- Dependencies move between modules; none are added. Versions stay in `gradle/libs.versions.toml`.
- Gate on a JDK 17 `JAVA_HOME`; never `ktlintFormat`; fix style by hand. A ktlint baseline is regenerated only to re-anchor lines, with per-rule counts compared before and after.
- `AGENTS.md`'s rule is reworded in phase 1, not weakened: no engine integration in `shared`.

---

## Phase 1 — move what is already platform-free

### Task 1: Move the config model, store and service interfaces to `shared`

**Files (moved, packages unchanged):**
- `sharedUI/src/commonMain/kotlin/com/github/kvn/viewmodel/SavedConfig.kt` → `shared/src/commonMain/kotlin/com/github/kvn/viewmodel/SavedConfig.kt`
- `sharedUI/.../storage/ConfigStore.kt` → `shared/.../storage/ConfigStore.kt`
- `sharedUI/.../diagnostics/DiagnosticsLog.kt` → `shared/.../diagnostics/DiagnosticsLog.kt`
- `sharedUI/.../vpn/VpnController.kt` → `shared/.../vpn/VpnController.kt`
- `sharedUI/.../latency/{LatencyBucket,LatencySort,ServerProbeRunner}.kt` → `shared/.../latency/`
- `sharedUI/.../net/PublicIpInfoFetcher.kt` → `shared/.../net/PublicIpInfoFetcher.kt`
- Tests: `SavedConfigTest`, `LatencySortTest`, `ServerProbeRunnerTest` → `shared/src/commonTest/...`
- Build: `ksafe`, `ktor.client.core`, `ktor.client.content.negotiation`, `ktor.client.serialization`, `ktor.serialization.json` move from `sharedUI` to `shared` commonMain; `ktor.client.okhttp` (android, desktop) and `ktor.client.darwin` (ios) move to `shared`'s platform source sets. `sharedUI` keeps nothing ktor.

- [x] **Step 1: `git mv` the files and tests.** No content changes beyond none at all — the packages stay.
- [x] **Step 2: Move the dependencies.** `shared` exposes `ConfigStore`'s `KSafe` parameter and `VpnController`'s flows in its API, so `ksafe` and coroutines are `api` there; the ktor client is `implementation`.
- [x] **Step 3: Verify** `:shared:allTests :sharedUI:build :desktopApp:test :androidApp:testDebugUnitTest` and both gates. Nothing in the apps should need an import change.

### Task 2: One host resolver

**Files:**
- Modify: `shared/src/androidMain/kotlin/com/github/kvn/engine/HostResolver.kt` (prefer IPv4, as desktop's does)
- Add: `shared/src/commonMain/kotlin/com/github/kvn/engine/ProxyHost.kt` — `resolveProxyHost(host)`: the strict form
- Modify: `desktopApp/.../DesktopVpnController.kt`, `LiveTunnelTest.kt` (call `resolveProxyHost`; `resolveHostForDesktop` goes)
- Modify: `androidApp/.../KVNVpnService.kt` (`resolveProxyHost` + `withResolvedHost`), `ProxyAddress.kt` keeps only `prefixLength`; `ProxyAddressTest` keeps the prefix test, the A-record tests move to `shared/src/desktopTest/.../HostResolverTest.kt` for the JVM behaviour

- [x] **Step 1:** one `expect` `lookupHost(host): List<String>` that throws what the platform throws and runs on `Dispatchers.IO` in the JVM actuals (Android and desktop are the same ten lines; a `jvmShared` intermediate source set would hold one copy — follow-up); iOS's actual throws `UnsupportedOperationException`. `preferIpv4(literals)` is the pure, commonTest-ed choice. `resolveHost` (lenient, the probe's) is built on both and never swallows cancellation.
- [x] **Step 2:** `resolveProxyHost(host)`: `isStrictIpLiteral` passes a literal through; otherwise `preferIpv4(lookupHost(host))`, so an `UnknownHostException` keeps its reason and cancellation propagates. Not to be called on iOS until it resolves.
- [x] **Step 3:** Call sites and tests as above. `KVNVpnService.resolveHost` becomes `parsed.withResolvedHost(resolveProxyHost(parsed.host))`.
- [x] **Step 4: Verify** as Task 1.

### Task 3: One public-IP fetcher

- [x] Delete `androidApp/.../net/PublicIpFetcher.kt`; `DebugPanel` uses `PublicIpInfoFetcher.fetch()?.ip`.

### Task 4: Docs

- [x] `AGENTS.md`: the `shared` rule and the Packages line. `docs/architecture/overview.md`: the `shared` entry in Project Structure. Commit: `refactor: move the platform-free model, store and service code from sharedUI to shared`.

---

## Phase 2 — extract the duplicated helpers

### Task 5: `TunnelPlan`
- [x] `shared/.../session/TunnelPlan.kt`. Built in two steps so a platform can judge the parsed link before the one step that touches the network: `TunnelPlan.parse(link)`, then `TunnelPlan.of(parsed, dns, platformCarriesIpv6)` (no lookup; the engine gets the host as named; port hopping needs a literal in the link) or `suspend TunnelPlan.resolved(...)` (the proxy resolved through `resolveProxyHost`, hostname kept as SNI). The plan exposes `config`, `excludeAddress`, `dnsServers`, `carryIpv6`, `named`, `ipv6Note()` and `yaml(tunFd)` — a function rather than a stored string because Android generates after it has the TUN descriptor. Desktop `prepare()` and Android `runConnect()` use `resolved`, iOS `start()` uses `of` (its extension resolves for itself; `resolveProxyHost` is still not to be called on iOS). The IPv6-resolver refusal is the plan's too (`TunnelPlan.refusedResolver`, judged from the parsed link before any lookup) and all three platforms apply it between `parse` and `of`/`resolved` — iOS included, where a v6 custom resolver was never verified to work and now gets the same message.

### Task 6: Small helpers
- [x] `TrafficRateTracker` in `shared` (`engine`, injectable clock, commonTest); `rememberTrafficRates` wraps it; the Android copy is deleted.
- [x] `StoreDiagnosticsLog(store, dispatcher)` abstract base in `shared` with `tail`/`clear`/`segments()`; Android, desktop and iOS keep only `share()`.
- [x] `LogRotationTicker(store, repoint, intervalMs)` in `shared` (`engine`), used by `AndroidLogFiles`; the desktop `EngineLog` rotates per line and keeps doing so; the iOS extension's Swift loop stays by design.
- [x] The Android Intent-extras DNS protocol is *kept* but no longer hand-rolled: `DnsChoice.providerName()`/`customJson()` and `decodeDnsChoice(name, json)` are the one codec, used by the snapshot (`ConfigSnapshot.dnsChoice()`), the view model's `persist()`, `AndroidVpnController.startService` and `KVNVpnService`. Loading the snapshot in the service instead was rejected: `VpnViewModel.connect()` persists asynchronously right before `start()`, so the service could read a stale DNS choice.

---

## Phase 3 — the shared state machine

### Task 7a: `TunnelEngine` and `TunnelController`, desktop on them
- [x] `shared/.../session/TunnelEngine.kt`: the seam (`events`, `resolvesProxy`, `start(plan)`, `stop()`, `currentState()`, `capabilities()`), `EngineEvent`, `EngineState`, `CAPABILITY_IPV6`, `SessionLog`. `start` takes the `TunnelPlan` rather than files and a request: the daemon engine writes its own diagnostic YAML, under the controller's lock and after its generation check, so the "a superseded start never overwrites a newer one's file" rule survives the move.
- [x] `shared/.../session/TunnelController.kt`: the desktop controller, rules intact; `prepare` chooses `TunnelPlan.resolved` or `of` by `engine.resolvesProxy`. The request monitor is a spin lock over `kotlin.concurrent.atomics` — the only non-suspending lock common code has without a dependency, and the sections are a read and a write.
- [x] Its tests moved to `shared/src/desktopTest` (JVM: they resolve `localhost`; the state machine they exercise is common) and assert on the plan the engine received instead of files. `ShoesDaemonEngineTest` gained the diagnostic-file case.
- [x] `desktopApp`: `DesktopVpnController`, `DesktopEngine`, `Capabilities` gone; `ShoesDaemonEngine(client, scope, paths)` and `SimulatedEngine` implement `TunnelEngine`; `EngineLog` is a `SessionLog`; `Main` builds a `TunnelController`. Live test on Linux is the acceptance.

### Task 7b: Android on the shared controller
- [x] `androidApp/.../vpn/AndroidTunnelEngine.kt` wraps the TUN builder, `ShoesSession` and `NetworkObserver` as a `TunnelEngine` (`resolvesProxy = true`, `capabilities() = {ipv6}`); `KVNVpnService` keeps the intents and the foreground notification, builds a `TunnelController` over the engine, mirrors its state into `VpnStateHolder` and ends the service on Disconnected/Error; a network handover is reported as `EngineEvent.NetworkChanged` and the controller rebuilds the session on the same plan under its own lock (an engine never restarts on its own, so no event needs to say which session it is about; the first cut had the engine restart itself and needed identity on every event to stay correct). `runConnect`, `restart`, `failWith` and `teardown` are gone. Built and unit-tested, and run end to end on an API 36 x86_64 emulator on 2026-10-25 (connect, exit on the VPS, a Wi-Fi → cellular handover rebuilt through the controller, stop releasing the TUN, reconnect, a revoke from system settings); **not run on a physical device**, and the emulator has no real IPv6 egress, so the v6 checks in `docs/known-issues-ipv6-leak.md` are still owed.

### Task 7c: iOS on the shared controller
- [ ] `IosVpnController` becomes an NE-bridge `TunnelEngine` (`resolvesProxy = false`; NEVPNStatus → `Running`/`Died`, the stats file → `Traffic`, `currentStatus()` → `currentState()`). Needs Xcode and a device.
