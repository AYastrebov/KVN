# Desktop engine over the shoes daemon (macOS) — design

**Date:** 2026-09-04
**Status:** implemented, merged to `master`. This document has been revised to
describe what shipped. Where the design and the code disagreed, the code won
and the paragraph says so.
**Sibling:** [`2026-09-04-linux-daemon-engine-design.md`](./2026-09-04-linux-daemon-engine-design.md).
Linux became this design's second consumer within days, which is what turned
several decisions below from macOS-specific into platform-neutral ones.

## Goal

Replace `SimulatedEngine` with a real one on macOS, by driving the `shoesd`
privileged daemon over gRPC on a Unix domain socket. The desktop UI harness
becomes a working VPN client on macOS, and `DesktopEngine` proves it was the
right seam.

Windows stays simulated. Linux was out of scope when this was written and is
not any more: the sibling spec above took the whole gRPC client half unchanged
and added a second host-networking backend under it, so the shipped code runs
the daemon engine on macOS and Linux alike. The daemon's protocol already
carries a `capabilities` list precisely so a client asks rather than infers,
and nothing in this design may branch on the operating system outside two
named places.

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

**On the shoes side** (PR #20, `feature/macos-daemon`, unmerged when this was
written and since landed): `shoesd`, a root launchd daemon hosting `shoes::control`
in-process. It creates the utun, owns routes and DNS, reverts them on stop or
crash, watches the routing table, and serves seven RPCs over a Unix socket
authenticated by peer credentials. Its contract is
`proto/shoes/daemon/v1/daemon.proto`. Shipped in shoes 0.4.0 as
`shoesd-macos-arm64.tar.gz`, beside the `shoesd-linux-x86_64` and
`shoesd-linux-arm64` assets the sibling design consumes.

**On the KVN side:** the desktop UI harness
(its design doc, `2026-09-03-desktop-ui-harness-design.md`, is in git history). `DesktopEngine` with three events,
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

### 3. The channel is built by hand, and that was the one real risk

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

**What shipped**, once Linux arrived, is a transport *selector* rather than a
kqueue channel: `DaemonChannel.open` tries `Epoll.isAvailable()`, then
`KQueue.isAvailable()`, and fails loudly with the host architecture in the
message when neither loaded. The choice is made by asking Netty what loaded,
not by reading `os.name` — `Epoll.isAvailable()` is false on a Linux host whose
native artifact is missing for its architecture, and an OS-name branch would
answer "epoll" there and fail later with something unreadable. That is also
why it does not count against decision 8's rule: nothing there decides what
the app *does*.

The group is a `MultiThreadIoEventLoopGroup` over the transport's own
`IoHandlerFactory`. Netty 4.2 unified every transport behind that one group
type and deprecated the transport-named `EpollEventLoopGroup` /
`KQueueEventLoopGroup`, which survive only as thin aliases of exactly this
call.

`open` is once-per-process. The event loop group it creates is caller-supplied
as far as grpc-java is concerned, so `shutdownNow` on the channel never stops
it; its threads die with the process. A reconnect path reuses the channel —
gRPC reconnects a broken transport itself — rather than calling this again.

The risk this heading names is retired: the transport was proven against a
real socket before anything was built on it, exactly as risk 2 below required.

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

Two things the shipped engine added that this table does not imply. `Hello`
runs before every `Start`, because `HelloReply.protocol` is what a client
verifies before trusting field meanings in the one message that carries
routing and DNS instructions to a root process — and because it is what makes
`Start`'s UNAVAILABLE readable as "routes or DNS failed" rather than "the
daemon is unreachable" (see [Error handling](#error-handling)). And the status
watch is persistent rather than per-session: it starts at construction and
outlives every start/stop pair, which is what lets a relaunched app discover a
session it did not start.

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
resolver is refused before the daemon ever sees it —
`DesktopVpnController.start` checks `dns.advertisedIps()` for a colon before
anything else and fails the connect with a sentence naming the address and the
setting to change, rather than surfacing the daemon's error, which names the
wire field. Desktop-only by construction: iOS keeps accepting v6 resolvers,
which its extension advertises with no daemon in the way.

### 7. Install is offered by the app, and the binary rides in it

When the socket is absent, KVN offers to install. **What shipped** is a
startup prompt rather than a status-pane button: `shouldOfferInstall` gates on
OS, a missing socket and a bundled binary actually being present, and
`askToInstall` raises a Swing dialog from `main()` before the window exists,
because the engine choice below it depends on the answer. Agreeing runs the
bundled `shoesd install` under the platform's administrator prompt, which
copies the binary somewhere root-owned — `/Library/PrivilegedHelperTools` on
macOS — writes the launchd plist and bootstraps it.

Installing is not the same as listening: `systemctl enable --now` and
`launchctl bootstrap` return before the socket is bound, so `main()` polls for
the socket for up to ten seconds and, if it never appears, says so with the
service command rather than silently running the simulation. A refused or
failed install is not fatal either — the app opens on the simulation and the
message carries the manual `sudo shoesd install` line.

The elevation prompt is raised with `osascript -e 'do shell script … with
administrator privileges'`, which is what Clash Verge Rev, Clash Nyanpasu,
Mihomo Party and V2rayU all use. Nothing the user typed is interpolated into
that string: the only variable is our own binary's absolute path. Linux's
`pkexec` arm lives behind the same `Elevation` interface and takes an argv
list, so it has no script string at all.

The daemon binary is fetched at **build** time by `downloadShoesDaemon`, the
sibling of `downloadShoesAndroid`, and packaged into the app so the installed
app is self-contained. Two details the design did not anticipate and the code
had to learn: the task is registered only where a `shoesd` asset exists for
the host's OS and architecture, so `gradle tasks` on Windows tells the truth
instead of offering a 404; and the binary must land in a
`desktopApp/daemon/<os>[-<arch>]/` subdirectory, because Compose's
`prepareAppResources` syncs only those and silently skips a file sitting at
the resources root.

A third, worse than either: Compose stages `appResourcesRootDir` into
jpackage's `--input` tree with a plain `kotlin.io.FilesKt.copyTo`, which
carries no file mode, so the bundled `shoesd` arrives at 644 and cannot be
exec'd — `shoesd install` never starts. The mode is restored on each packaging
task's finished output. On macOS that is the `KVN.app` app image, which
`packageDmg` then consumes, so one repair covers the dmg provided the dmg
waits for it; on Linux each installer runs jpackage itself and has to be
unpacked and rebuilt. A build on either platform now fails rather than
producing a daemon-less artifact, since an app with no `shoesd` offers no
install and quietly runs the simulation.

`shoesd` is signed by nobody; for personal use this is
the same posture as Tunnelblick's unsigned builds. jpackage re-signs the
bundle ad-hoc on macOS, the daemon included.

### 8. One place branches on the OS, and it is the composition root

`Main.kt`'s `selectEngine` chooses `ShoesDaemonEngine` on macOS **and Linux**
when a socket is there, and `SimulatedEngine` otherwise — including when
`DaemonChannel.open` throws, because a daemon problem must not stop the app
opening; the reason goes to the log rather than only to that branch. Windows
stays simulated: there is no daemon for it, so a socket at that path would
belong to something else.

Two smaller reads of `os.name` ship beside it, both sanctioned: the install
flow's `shouldOfferInstall` and `Elevation.forOs` choose how to raise a
password prompt, not what the app does. Nothing else below that line asks what
OS it is on; the engine either connects or reports why. `capabilities` from `Hello` is what the UI consults
when it needs to know whether routes and DNS are managed.

## Architecture

```
DesktopVpnController  (unchanged pipeline: parse → YAML → config.yaml)
        │  start(paths)/stop(), events: Running | Traffic | Died
        ▼
   DesktopEngine  ◄──────────── SimulatedEngine (Windows, no socket, tests)
        │
        └─ ShoesDaemonEngine (macOS, Linux)
               │  reads config.yaml, sends Start{yaml, exclude, dns}
               ▼
        DaemonChannel  (Netty epoll or kqueue → DomainSocketAddress)
               │  gRPC
               ▼
   /var/run/shoesd/shoesd.sock  →  shoesd (root)  →  utun, routes, DNS
```

## Components

| Unit | Responsibility |
|---|---|
| `DaemonChannel` | Build a `ManagedChannel` over the Unix socket on whichever native transport loaded. Knows epoll and kqueue; knows nothing about KVN. |
| `DaemonClient` | The seven RPCs as suspend functions and `Flow`s. Maps `StatusException` to typed failures. |
| `ShoesDaemonEngine` | `DesktopEngine` over `DaemonClient`. Owns the state mapping and stream lifecycle. |
| `DaemonInstaller` | Socket presence, `shoesd install` under the admin prompt, and the resulting state. |
| `DaemonPaths` | Where the socket and the bundled binary are. |
| `DaemonFailure` | The typed failure kinds and the sentence each one shows. |
| `Elevation` | How this platform raises an administrator prompt — `osascript` and `pkexec` behind one interface. |
| `InstallPrompt` | `shouldOfferInstall` and the two Swing dialogs, raised on the EDT from `main()`. |
| `shoes.daemon.v1.DaemonTypes` | Type aliases restoring the top-level message names. The vendored proto sets no `option java_multiple_files`, so protoc nests everything in a `DaemonOuterClass` wrapper; the proto is never edited locally, so the fix lives here. |

## Error handling

Daemon gRPC codes map onto the controller's existing sticky `Error`:

| Code | Shown as |
|---|---|
| `INVALID_ARGUMENT` | the daemon's message verbatim — it is shoes' own parse error |
| `ALREADY_EXISTS` | "A tunnel is already running." |
| `FAILED_PRECONDITION` | "Could not create the network interface." |
| `NOT_FOUND` | "No tunnel is running." |
| `UNAVAILABLE` from `Start` | "Could not configure routes or DNS." |
| `UNAVAILABLE` from anything else | "The VPN daemon is not reachable." |
| `PERMISSION_DENIED` | "This account is not allowed to control the VPN daemon." |
| socket missing / `UNAVAILABLE` at connect | not an error — the Install affordance |

The `UNAVAILABLE` split is what shipped, and it rests on the handshake. The
daemon's contract reserves `UNAVAILABLE`-from-`Start` for the routes/DNS
revert path, but reading it that way is only sound once the transport has
answered — otherwise a stale socket left by a dead daemon reports a routing
problem. The `Hello` before every `Start` is what makes it sound; the two
cannot be separated.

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
`netty-transport-native-epoll` ships beside it with the `linux-x86_64` and
`linux-aarch_64` classifiers, added when Linux arrived. All three are declared
unconditionally and the runtime picks — branching the build on the host OS
would save a few hundred kilobytes and produce a build that behaves
differently from the one that was tested. Bumping `grpc` without re-checking
the Netty it resolves is how this classpath breaks.

The `.proto` is vendored at `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto`,
copied verbatim from the shoes release the `shoes` catalog entry names. It is
not fetched at build time: a build that silently re-generates its wire types
from a moving file is how two processes end up disagreeing about a message.

## Testing

Unit tests run against an **in-process gRPC server** implementing the daemon
service, so every state mapping, error code and stream behaviour is exercised
without a daemon, a socket or root. This is the same instinct as the daemon's
own recording double.

The native channel itself cannot be faked. `DaemonChannelTest` binds a real
domain socket, serves the same fake over it, and connects through
`DaemonChannel` — proving the transport. It was written expecting to be
skipped off macOS; because the shipped channel selects epoll or kqueue by
capability, it runs unskipped on both, and a companion assertion fails the
build outright on a host where neither native transport loaded rather than
letting the suite pass without exercising one.

Manual, once a release ships `shoesd`: accept the install prompt, connect,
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

Windows. Kill switch and `pf`. Split tunnelling. Tray icon.
Signing and notarization. Auto-update of the daemon. Uninstall from the UI
(`shoesd uninstall` exists; no button). `active_connections` in the UI. IPv6
inside the tunnel — a tracked follow-up, not a dead end; see the section
above. The Linux engine was out of scope here and shipped separately; see the
sibling spec.

## Risks

Recorded as written, with what became of each.

1. **The daemon has never run.** *Still open.* Step 8 of its plan was
   unchecked; no route, DNS write or launchctl call had executed. Nothing in
   this milestone changed that — every test here runs in-process or against a
   fake over a real socket — so the live run is still ahead, and budget for
   finding the daemon's bugs as well as ours.
2. **The kqueue channel is the one piece with no fallback.** *Closed.* It was
   built and proven against a real socket before anything else was built on
   it, which is why it is the plan's second task and not its tenth. No
   hand-rolled framing was needed.
3. **No release ships `shoesd` yet.** *Closed.* shoes 0.4.0 ships the macOS
   and Linux daemon assets, and `downloadShoesDaemon` fetches the one this
   host needs.
