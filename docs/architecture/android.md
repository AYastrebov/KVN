# Android

The engine runs in-process: `KVNVpnService` drives shoes over JNI
(`com.shoesproxy.ShoesNative`, from the AAR) and hands it the TUN descriptor.

## The service

- `KVNVpnService` runs shoes in-process; `ShoesSession` holds the shoes handle
  and the TUN `ParcelFileDescriptor`.
- `ShoesNative.start(yaml, protectCallback, trafficCallback)` takes three
  arguments; pass the `protect` and traffic lambdas. `ShoesNative.getLastError()`
  carries the engine's reason after a failure.
- `NetworkObserver` restarts shoes on connectivity transitions.
- `KVNVpnService.runConnect` builds the shared `TunnelPlan` (`parse`, then
  `resolved`): the proxy hostname is pre-resolved before the TUN is installed
  (a DNS lookup through a tunnel that does not exist yet would loop), the
  plan's `dnsServers` are what `addDnsServer` gets and `plan.yaml(tunFd)` is
  the engine config once the descriptor exists; and on API 33+ the
  proxy's address is `excludeRoute`d from the tunnel as the `protect_socket`
  workaround. `ProxyAddress` chooses that address — the first A record, AAAA
  only when it is all there is — and the prefix length by family, `/32` or
  `/128`; an AAAA answer used to be excluded as a `/32` of IPv6 space (see
  `docs/known-issues-ipv6-leak.md`, "What fix 1 broke"). The rewrite of the
  parsed config to that literal — hostname kept as SNI where TLS or REALITY
  needs it — is `ServerConfig.withResolvedHost` in `shared`, since 2026-10-24
  also what the desktop controller uses; a hostname left in the engine's
  config made shoes resolve it through the tunnel being brought up.
- The tunnel's addressing (both families, and the `::/0` route that captures
  IPv6 so it can be dropped) lives in `TunInterface.kt`.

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
