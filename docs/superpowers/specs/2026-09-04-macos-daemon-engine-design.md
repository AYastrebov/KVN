# Desktop engine over the shoes daemon (macOS) — design

**Date:** 2026-09-04
**Status:** drafted for review

## Goal

Replace `SimulatedEngine` with a real one on macOS, by driving the `shoesd`
privileged daemon over gRPC on a Unix domain socket. The desktop UI harness
becomes a working VPN client on macOS, and `DesktopEngine` proves it was the
right seam.

Linux and Windows stay simulated. The daemon's protocol already carries a
`capabilities` list precisely so a client asks rather than infers, and nothing
in this design may branch on the operating system outside two named places.

## Why a daemon and not a Network Extension

KVN's developer holds an Apple Personal Team, which cannot hold the
`packet-tunnel-provider-systemextension` entitlement, so the `ShoesTunnel`
package's macOS path is closed. `docs/macos-vpn-privilege-survey.md` surveyed
fourteen open-source clients: the root launchd daemon is the majority
mechanism, and Mullvad chose it over an extension it could have had, because
an extension cannot touch `pf`. The extension path is not discarded — if the
entitlement ever arrives, this design's seam takes a second implementation the
way it took this one.

## What already exists

**On the shoes side** (PR #20, `feature/macos-daemon`, unmerged at time of
writing): `shoesd`, a root launchd daemon hosting `shoes::control`
in-process. It creates the utun, owns routes and DNS, reverts them on stop or
crash, watches the routing table, and serves seven RPCs over a Unix socket
authenticated by peer credentials. Its contract is
`proto/shoes/daemon/v1/daemon.proto`. Released as `shoesd-macos-arm64.tar.gz`.

**On the KVN side:** the harness from
`2026-09-03-desktop-ui-harness-design.md`. `DesktopEngine` with three events,
`DesktopVpnController` running the real share-link → YAML → files pipeline,
`DesktopPaths`, `EngineLog`, and the Gradle `DownloadShoesAssetTask` that
fetches a release asset by name and verifies the published SHA-256.

## Decisions

### 1. The daemon owns the TUN section; our generator does not change

`shoesd` replaces the whole TUN section of the YAML — device name, address,
netmask, descriptor — with its own per-OS policy, keeping only our `mtu`.
`ShoesConfigGenerator` therefore stays exactly as it is, still emitting
`device_fd: 0`.

This **closes** the `TunDevice` follow-up item recorded in the harness design
(§ "Follow-ups this enables", item 3). It is not deferred; it is unnecessary.

### 2. `config.yaml` moves from a file to a request field

The harness writes `config.yaml` and `dns-servers.txt` into `DesktopPaths`,
mirroring the iOS App Group. The daemon takes the YAML as `StartRequest.yaml`
and the resolvers as `StartRequest.dns`, so neither file is how the engine is
configured any more.

We keep writing `config.yaml` anyway, and only that one. It is the artifact a
user pastes into a bug report and the one thing that makes a failed `Start`
diagnosable. `dns-servers.txt` is deleted: it existed to feed the iOS
extension's `makeNetworkSettings`, and on desktop nothing reads it. That
removes `DesktopPaths.dnsServers` and its `DNS_SERVERS` constant, and the
second `writeAtomically` call in `DesktopVpnController.prepare`.

The YAML carries the user's credentials, so the file stays owner-only via the
existing `restrictToOwner` on `DesktopPaths.root`.

### 3. The channel is built by hand, and that is the one real risk

grpc-java's Unix-socket support is epoll-only: `UdsNettyChannelProvider`
reports itself unavailable unless the epoll channel type loaded, so on macOS a
`unix://` target resolves and then cannot connect. We therefore build a
`NettyChannelBuilder` on a `DomainSocketAddress` with the **kqueue** event loop
group and channel type.

kotlinx-rpc was considered and rejected: its `GrpcClient` exposes only
host/port and target-string factories, the channel-taking constructor is
internal, and its gRPC module is still labelled experimental. If it later
exposes a channel hook, swapping is a one-file change because the generated
stubs are unaffected.

### 4. State mapping, and where `Starting` goes

The daemon reports four states; `DesktopEngine` has three events. The mapping:

| Daemon | `EngineEvent` | Note |
|---|---|---|
| `STARTING` | *(nothing)* | The controller is already `Connecting`; emitting here would be noise |
| `RUNNING` | `Running` | |
| `STOPPING` | *(nothing)* | |
| `STOPPED`, reason `"requested"` | *(nothing)* | A requested stop is not a death |
| `STOPPED`, any other reason | `Died(reason)` | The controller turns it into sticky `Error` |
| `Stats` stream | `Traffic(up, down)` | |

`active_connections` on the stats stream is ignored in this milestone. It is
the one figure the server list would want and there is nowhere to show it yet;
adding a field to `EngineEvent.Traffic` for an unused value is the kind of
speculation the harness design already declined once.

### 5. The tunnel outlives the app

The daemon owns the session. Closing the window leaves the tunnel up, and a
relaunching app calls `GetStatus`, adopts a `RUNNING` session and shows
Connected with its counters. This is Tailscale's and Mullvad's behaviour, and
it means a JVM crash does not drop the user's VPN.

Consequence for the controller: `DesktopVpnController` currently starts at
`VpnState.Disconnected` unconditionally. It must instead ask the engine for a
starting state. `DesktopEngine` gains one method, `suspend fun
currentState(): EngineState?`, returning what the engine already knows, or
null when it cannot say. `SimulatedEngine` returns null, so the harness is
unchanged. `ShoesDaemonEngine` answers from `GetStatus`: a `RUNNING` session
becomes `VpnState.Connected` with its counters, anything else stays
`Disconnected`. A `STOPPED` session carrying a failure reason is *not*
resurrected as an `Error` — the daemon keeps that reason for the client that
asked for the stop, and showing a stale banner on launch would be wrong.

### 6. IPv4 only in this milestone, resolved before `Start`

IPv4 only is a scope decision, not a limitation. See
[IPv6, and why it is a follow-up rather than a constraint](#ipv6-and-why-it-is-a-follow-up-rather-than-a-constraint)
for what it would take, which is less than the phrasing of v1 suggests.

`shoesd` refuses an IPv6 address in either `exclude` or `dns`, because it
installs `::/1` and `8000::/1` as reject routes for the life of a session — a
v6 address in either field would be unreachable behind them while the session
reported healthy.

So the desktop resolver must prefer A records. Today
`shared/src/desktopMain/.../HostResolver.kt` calls `InetAddress.getByName`,
which returns whatever the resolver ranks first and can be a AAAA. It gains an
IPv4 preference.

What we send in `exclude` is the single resolved IPv4 address of the parsed
config's `host` — the proxy server the tunnel carries. `ServerConfig.host` may
already be a literal, in which case resolution is a no-op. A custom IPv6 DNS
resolver is rejected in the UI before `Start`, with a message saying why,
rather than surfacing the daemon's error.

### 7. Install is a button, and the binary rides in the app

When the socket is absent, the status pane offers an Install action. It runs
the bundled `shoesd install` through the macOS administrator dialog, which
copies the binary to `/Library/PrivilegedHelperTools`, writes the launchd plist
and bootstraps it.

The elevation prompt is raised with `osascript -e 'do shell script … with
administrator privileges'`, which is what Clash Verge Rev, Clash Nyanpasu,
Mihomo Party and V2rayU all use. Nothing the user typed is interpolated into
that string: the only variable is our own binary's absolute path.

The daemon binary is fetched at **build** time by a new Gradle task, the
sibling of `downloadShoesAndroid`, and packaged into the app so the installed
app is self-contained. `shoesd` is signed by nobody; for personal use this is
the same posture as Tunnelblick's unsigned builds.

### 8. One place branches on the OS, and it is the composition root

`Main.kt` chooses `ShoesDaemonEngine` on macOS and `SimulatedEngine`
elsewhere. Nothing below that line asks what OS it is on; the engine either
connects or reports why. `capabilities` from `Hello` is what the UI consults
when it needs to know whether routes and DNS are managed.

## Architecture

```
DesktopVpnController  (unchanged pipeline: parse → YAML → config.yaml)
        │  start(paths)/stop(), events: Running | Traffic | Died
        ▼
   DesktopEngine  ◄──────────── SimulatedEngine (Linux, Windows, tests)
        │
        └─ ShoesDaemonEngine (macOS)
               │  reads config.yaml, sends Start{yaml, exclude, dns}
               ▼
        DaemonChannel  (Netty + kqueue → DomainSocketAddress)
               │  gRPC
               ▼
        /var/run/shoesd.sock   →   shoesd (root)  →  utun, routes, DNS
```

## Components

| Unit | Responsibility |
|---|---|
| `DaemonChannel` | Build/close a `ManagedChannel` over the Unix socket. Knows kqueue; knows nothing about KVN. |
| `DaemonClient` | The seven RPCs as suspend functions and `Flow`s. Maps `StatusException` to typed failures. |
| `ShoesDaemonEngine` | `DesktopEngine` over `DaemonClient`. Owns the state mapping and stream lifecycle. |
| `DaemonInstaller` | Socket presence, `shoesd install` under the admin prompt, and the resulting state. |
| `DaemonPaths` | Where the socket and the bundled binary are. |

## Error handling

Daemon gRPC codes map onto the controller's existing sticky `Error`:

| Code | Shown as |
|---|---|
| `INVALID_ARGUMENT` | the daemon's message verbatim — it is shoes' own parse error |
| `ALREADY_EXISTS` | "A tunnel is already running." |
| `FAILED_PRECONDITION` | "Could not create the network interface." |
| `UNAVAILABLE` | "Could not configure routes or DNS." |
| `PERMISSION_DENIED` | "This account is not allowed to control the VPN daemon." |
| socket missing / `UNAVAILABLE` at connect | not an error — the Install affordance |

A dropped `WatchStatus` stream is a connection failure, not a tunnel failure:
the engine retries with backoff and only reports `Died` if `GetStatus` then
says the session is gone.

## Dependencies

New entries for `gradle/libs.versions.toml`, desktop-only — none of this
reaches Android or iOS, which keep the AAR and the XCFramework.

| Version key | Value | Why this value |
|---|---|---|
| `grpc` | `1.84.0` | grpc-java: `grpc-netty`, `grpc-stub`, `grpc-protobuf` |
| `grpcKotlin` | `1.5.0` | `grpc-kotlin-stub` and `protoc-gen-grpc-kotlin` |
| `protobuf` | `4.36.1` | `protobuf-kotlin` and the `protoc` binary |
| `netty` | `4.2.16.Final` | **Must equal what `grpc-netty:1.84.0` resolves.** Netty refuses a mixed-version classpath, and the newest release (4.2.17) is not it. |
| `protobufPlugin` | `0.10.0` | `com.google.protobuf` Gradle plugin, for the `protoc` step |

`netty-transport-native-kqueue` needs the `osx-aarch_64` classifier; it is the
native library that makes a Unix socket reachable from grpc-java on macOS.
Bumping `grpc` without re-checking the Netty it resolves is how this
classpath breaks.

The `.proto` is vendored at `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto`,
copied verbatim from the shoes release the `shoes` catalog entry names. It is
not fetched at build time: a build that silently re-generates its wire types
from a moving file is how two processes end up disagreeing about a message.

## Testing

Unit tests run against an **in-process gRPC server** implementing the daemon
service, so every state mapping, error code and stream behaviour is exercised
without a daemon, a socket or root. This is the same instinct as the daemon's
own recording double.

The kqueue channel itself cannot be faked. One integration test binds a real
`UnixDomainSocketAddress`, serves the same fake over it, and connects through
`DaemonChannel` — proving the transport, and skipped off macOS.

Manual, once a release ships `shoesd`: install from the button, connect,
watch the read-out, disconnect, quit while connected and relaunch to see the
session adopted, and confirm `netstat -rn` and `scutil --dns` are unchanged
afterwards.

## IPv6, and why it is a follow-up rather than a constraint

Nothing about this architecture prevents IPv6. Recording the actual state so
the next person does not re-derive it from an out-of-scope bullet.

**The engine already carries it.** `src/tun/stack_common.rs` puts a v6 address
on the smoltcp interface, installs a default v6 route, and parses v6 TCP and
UDP (`udp_handler.rs:198`, `stack_common.rs:840`). The data path does not
refuse v6.

**What stops it today** is that `shoesd` puts no v6 address on the utun, so v6
packets arriving there have nowhere to go. Rather than leak them to the
physical interface or blackhole them, the daemon installs `::/1` and
`8000::/1` as *reject* routes, which fails fast and lets Happy Eyeballs fall
back to v4 immediately. That is why both `exclude` and `dns` refuse a v6
address at `Start`: every v6 destination is unreachable for the life of the
session, so accepting one would produce a session that reports RUNNING while
that address is silently dead.

**KVN is IPv4-only on every platform today**, so this milestone changes
nothing about our posture. Android builds its tunnel with one address and one
route — `10.0.0.2/24` and `0.0.0.0/0`
(`androidApp/.../KVNVpnService.kt:187-188`, constants at `:377-380`) — and iOS
sets `ipv4Settings` and never `ipv6Settings`
(`iosApp/KVNTunnel/PacketTunnelProvider.swift:55-59`).

**Android's version of this is worse than the macOS plan.** With no v6 route
into the tunnel, v6 traffic leaves through the physical interface and exposes
the real exit IP for any v6-reachable destination — the exact discovery KVN
exists to prevent. macOS's reject routes drop it instead. This is a defect in
shipped code, is not caused by this milestone, and is tracked separately;
noted here because anyone reading "IPv4 only" should not conclude the other
platforms are doing better.

### What full support would take

Two separable pieces, in this order:

1. **Carry v6 inside the tunnel.** The daemon assigns a unique-local address
   to the utun and points `::/1` and `8000::/1` *into* it instead of
   rejecting. The proxy server does not need v6 connectivity: VLESS and its
   siblings carry the destination address in the protocol, so shoes reaches
   the server over v4 and asks it for a v6 destination. Cost is daemon work
   plus first exercise of a shoes v6 path that has never run. Then the two
   `refuse_ipv6` guards at `service.rs:91` become obsolete for `dns`.
2. **Accept a v6 proxy server.** The daemon's gateway lookup reads
   `netstat -rn -f inet` and so cannot return a v6 gateway for an exclusion
   host route. It needs the `inet6` table too. Small, and independent of 1.

On our side, both are absorbed by deleting the IPv4 preference from the
desktop resolver and the custom-resolver validation. Nothing structural.

### Why not now

Neither the daemon nor shoes' macOS device path has ever run. Adding an
unexercised v6 path to an unexercised v4 path doubles the unknowns in a
milestone whose first job is proving the v4 one works. Revisit once the live
run passes.

## Out of scope

Linux and Windows engines. Kill switch and `pf`. Split tunnelling. Tray icon.
Signing and notarization. Auto-update of the daemon. Uninstall from the UI
(`shoesd uninstall` exists; no button). `active_connections` in the UI. IPv6
inside the tunnel — a tracked follow-up, not a dead end; see the section
above.

## Risks

1. **The daemon has never run.** Step 8 of its plan is unchecked; no route,
   DNS write or launchctl call has executed. KVN will likely be the first to
   run it end to end, so budget for finding its bugs, not only ours.
2. **The kqueue channel is the one piece with no fallback.** If Netty's kqueue
   transport will not carry gRPC over a Unix socket, the alternative is a
   hand-rolled framing over `SocketChannel`, which is a different design.
   The implementation must prove the transport against a real socket before
   anything else is built on it.
3. **No release ships `shoesd` yet.** Development proceeds against the vendored
   `.proto`; integration waits on the release.
