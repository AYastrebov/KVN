# Android

The engine runs in-process: `KVNVpnService` drives shoes over JNI
(`com.shoesproxy.ShoesNative`, from the AAR) and hands it the TUN descriptor.

## The service

- `KVNVpnService` is the intents, the foreground notification and a mirror of
  the controller's state into `VpnStateHolder`, which the UI in this process
  reads. The connect pipeline is the shared `TunnelController` (since
  2026-10-25, phase 3b of the shared-core refactor): parse, judge the
  resolver, resolve the proxy, generate, order the engine's start and stop —
  the same state machine the desktop runs, with its tests.
- `AndroidTunnelEngine` is the `TunnelEngine` behind it: it builds the TUN
  from `TunInterface` (both families) and the plan's `dnsServers`
  (`addDnsServer`), hands the descriptor to `ShoesSession` — which holds the
  shoes handle and the TUN `ParcelFileDescriptor` — and emits `Running` once
  `ShoesNative.start` has returned a handle, `Traffic` from its callback.
  `resolvesProxy` is true: the controller pre-resolves the proxy before the
  TUN is installed (a DNS lookup through a tunnel that does not exist yet
  would loop) and the engine's config carries that literal, hostname kept as
  SNI where TLS or REALITY needs it (`ServerConfig.withResolvedHost`); a
  hostname left in the config made shoes resolve it through the tunnel being
  brought up. `capabilities()` reports `ipv6`, because `TunInterface` routes
  both families, so the plan carries IPv6 rather than dropping it.
- On API 33+ the proxy's literal is `excludeRoute`d from the tunnel as the
  `protect_socket` workaround. Which address the resolver prefers is the
  shared `resolveProxyHost` (IPv4 first); `ProxyAddress` gives the prefix
  length by family, `/32` or `/128` — an AAAA answer used to be excluded as a
  `/32` of IPv6 space (see `docs/known-issues-ipv6-leak.md`, "What fix 1
  broke").
- `ShoesNative.start(yaml, protectCallback, trafficCallback)` takes three
  arguments; pass the `protect` and traffic lambdas. `ShoesNative.getLastError()`
  carries the engine's reason after a failure.
- `NetworkObserver` lives in the engine. Every change calls
  `ShoesNative.networkChanged()`, which rebinds a UDP tunnel's endpoint in
  place; a real handover restarts the session inside the engine, on the same
  plan — the controller sees nothing unless the restart fails, which arrives
  as `Died` and becomes the sticky Error. WireGuard and AmneziaWG are never
  restarted: the rebind is the whole recovery.
- A session ends when the controller publishes Disconnected or Error: the
  service demotes from foreground (REMOVE, or DETACH on Error so the reason
  stays in the shade) and stops itself. `onRevoke` asks the controller to
  stop; `onDestroy` calls the engine's synchronous `shutdown()` as the safety
  net, since no coroutine can be awaited there.
- The tunnel's addressing (both families, carried) lives in `TunInterface.kt`.

## Descriptor ownership

The host keeps the TUN fd. shoes runs under `DevicePolicy::BorrowedFd` and
never closes it. Close it only after `ShoesNative.stop` returns `true`; `false`
(since shoes 0.2.18) means the engine may still be reading the descriptor, and
the fd is deliberately leaked rather than closed.

## Building and shipping

The AAR ships `arm64-v8a`, `armeabi-v7a` and `x86_64` (since shoes 0.2.10), so
the stock x86_64 emulator image works; there is no 32-bit x86 slice. Other
dependencies do ship one, so `androidApp` pins `ndk.abiFilters` to exactly the
three the engine has — without it the APK grows a `lib/x86/` directory holding
every native library *except* `libshoes.so`, installs happily on a 32-bit x86
image, and dies in `System.loadLibrary("shoes")` at startup. Refusing to
install is the honest failure. The XCFramework ships the iOS device and Apple
Silicon simulator slices.

Release builds are signed from a keystore that is deliberately not in the
repository: `*.jks` is gitignored and the password lives in
`local.properties`, so a checkout alone cannot sign anything claiming to be
KVN. A machine without the keystore still builds — `release` comes out
unsigned rather than failing configuration, which keeps `assembleDebug`, the
tests and the gate working on CI and fresh clones. R8 is off: the engine binds
through JNI by name and configs go through kotlinx.serialization, so shrinking
needs keep rules that have never been written or tested. Every build handed to
a tester must raise `versionCode`, or Android treats it as a downgrade and
recovering means an uninstall, which costs the tester their saved servers.

`BuildConfig.DEBUG_VLESS_URL` is read from `local.properties` into debug
builds. It is a real credential compiled into the APK — a debug build made on
a machine where `kvn.debug.vless.url` is set must never be shared.
