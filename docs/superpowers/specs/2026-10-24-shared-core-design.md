# A shared core beneath the three apps — design

**Date:** 2026-10-24
**Status:** design, agreed in chat; phases 1, 2, 3a and 3b implemented (3b not yet run on a device)
**Plan:** [`../plans/2026-10-24-shared-core.md`](../plans/2026-10-24-shared-core.md)

## Goal

One copy of every piece of logic that is not a user interface and not an
engine integration: the connect pipeline, the tunnel state machine, the
saved-config model and its store, the diagnostics and latency services. Each
platform keeps exactly what is platform-shaped — a `VpnService` and TUN
builder, a gRPC daemon client, a Network Extension bridge, a D-Bus tray — and
inherits the rest. A fix made once (the request-generation lock, adoption,
the resolved-literal rule found on 2026-10-24) then reaches all three apps.

## Where it stands

Read on 2026-10-24, after the IPv6 and status-indicator work merged.

**Three copies of the connect pipeline.** Desktop `DesktopVpnController.prepare()`,
Android `KVNVpnService.runConnect()` and `IosVpnController.start()` each parse
the link, check port hopping, resolve the host, rewrite SNI, decide the IPv6
shape, generate YAML and derive the advertised resolvers and the exclusion
literal. `ServerConfig.withResolvedHost` (PR #18) shared one step; the rest is
still written three times, and iOS lacks the literal and SNI handling the
other two have.

**Three copies of the state machine.** The desktop controller carries the
mature one: request generations under a lock, sticky Error, adoption of a
running session, `Running`/`Died` events, "a requested stop is not a death".
Android re-derives it with `failWith`/`teardown` over `VpnStateHolder`; iOS
with `mapStatus`/`checkForError`. The desktop's `DesktopEngine` + `EngineEvent`
seam already fits all three engines.

**Host resolution twice, disagreeing.** Android's `ProxyAddress.resolve`
prefers the A record; the Android `actual` of the shared `resolveHost` used
`getByName`, which returns the AAAA answer on a dual-stack network — the exact
defect `ProxyAddress` was written to fix, still live in the shared copy the
latency probe uses.

**Smaller pairs.** `TrafficRateTracker` (Android) and `rememberTrafficRates`
(Compose) over the same shared `computeRates`; `PublicIpFetcher` (Android,
`HttpURLConnection`) beside `PublicIpInfoFetcher` (sharedUI, ktor); three
`DiagnosticsLog` implementations that differ only in `share()`; a log-rotation
ticker in `AndroidLogFiles` and again in Swift, the Swift copy mirroring
`LogFileStore`'s constants by hand.

**Non-UI code stranded in `sharedUI`.** `SavedConfig`, `ConfigSnapshot` and
their helpers, `ConfigStore`/`KSafeConfigStore`, `DiagnosticsLog`,
`VpnController`/`VpnWarning`, the `latency` package and `PublicIpInfoFetcher`
contain no Compose. Because they live in the Compose module, the desktop tray
depends on `sharedUI` to read the snapshot, and the Android service cannot
read it at all — which is why `AndroidVpnController` serialises the DNS
choice into Intent extras for the service to decode again.

## Decisions

1. **`shared` grows from "models and YAML" to "models, YAML and session
   logic".** The rule in `AGENTS.md` becomes: no engine *integration* in
   `shared` — JNI, gRPC, the Network Extension and every OS API stay in the
   apps; pure Kotlin that any platform's session needs may live in `shared`.
   `shared/build.gradle.kts` already describes itself that way.
2. **Packages move with their files, unrenamed, in phase 1.** `SavedConfig`
   keeps `com.github.kvn.viewmodel` for now, `ConfigStore` keeps
   `com.github.kvn.storage`, and so on. A pure move is reviewable and
   bisectable; the rename of `viewmodel` to a model package is a follow-up
   with its own mechanical diff.
3. **Two dependencies move, none are added.** `ksafe` (for
   `KSafeConfigStore`) and the ktor client with its JSON content negotiation
   and the per-platform engines (for `PublicIpInfoFetcher`) move from
   `sharedUI` to `shared`. Versions stay in the catalog.
4. **One host resolver.** The shared `resolveHost` prefers IPv4 on every JVM
   target; `resolveProxyHost` on top of it is strict (throws when a name does
   not resolve), and is what the connect pipelines call. iOS keeps its
   pass-through `actual` and must not call the strict form until it has a
   real one.
5. **The engine seam is the desktop's.** `DesktopEngine`, `EngineEvent`,
   `EngineState`, `SessionRequest` move to `shared` as `TunnelEngine` and
   become the interface the shared controller drives. Android's `ShoesSession`
   plus traffic callback, the daemon client and the NE bridge implement it.

## Architecture after all phases

```
shared/
  engine/        config models, parsers, YAML, DnsChoice, LogFileStore   (today)
  engine/        resolveProxyHost, withResolvedHost, supportsIpv6         (today)
  session/       TunnelPlan (parse → of | resolved: config, yaml(fd),
                 literal, resolvers, carry decision)                     (phase 2)
  session/       TunnelEngine (the seam), TunnelController (the state
                 machine): desktop in phase 3a, Android in 3b
                 (AndroidTunnelEngine); the iOS adapter follows as 3c       (phase 3)
  viewmodel/     SavedConfig, ConfigSnapshot + helpers                    (phase 1)
  storage/       ConfigStore, KSafeConfigStore                            (phase 1)
  vpn/           VpnController, VpnWarning                                (phase 1)
  diagnostics/   DiagnosticsLog, StoreDiagnosticsLog (tail/clear)         (1 / 2)
  latency/       ServerProbeRunner, sortedByLatency                       (phase 1)
  net/           PublicIpInfoFetcher                                      (phase 1)
  engine/        TrafficRateTracker, LogRotationTicker, the DnsChoice codec (phase 2)

sharedUI/        Compose only: screens, view model, theme, AppInfo, QR,
                 clipboard, string resources, the Compose rate hook
androidApp/      VpnService + TUN builder, NetworkObserver, foreground
                 notification, ShoesSession as a TunnelEngine
desktopApp/      daemon client/installer/elevation as a TunnelEngine, tray
iosApp/          Swift NE bridge as a TunnelEngine, pure-Swift extension
```

## What stays per platform, deliberately

The `VpnService`, its `Builder` and `protect`; `NetworkObserver` and
`NetworkSelector`'s Android adapter; `ForegroundController` and the
notification channel; the gRPC channel, client, installer and elevation; the
StatusNotifierItem and dbusmenu; the NEVPNManager bridge; the Compose
permission launchers. The Network Extension stays pure Swift (see
`docs/architecture/ios.md`), so its copies of the App Group file protocol and
the log-rotation constants are documented, not removed.

## Risks

- `shared` compiles for iOS. Every moved file must build on Kotlin/Native:
  no JVM types, no commas in backtick test names. `:shared:allTests` is the
  check, every time.
- A moved `KSafeConfigStore` means `ksafe` initialises inside `shared` on
  three platforms; it already does so from `sharedUI`, from the same call
  sites, so the behaviour is unchanged — but it is the one moved dependency
  with native keystore code behind it.
- Phase 3 changes the controller every platform runs. It lands behind the
  existing live test on Linux and the unit tests the desktop controller
  already has; Android and iOS get the shared controller's tests for free
  and keep their platform adapters small enough to read.
