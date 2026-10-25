# Windows daemon — first live run (2026-10-25)

The Windows counterpart of `2026-10-23-linux-daemon-live-run.md`, run on the
development host: the first time the Windows client and a released
`shoesd.exe` were run against each other, and the first packet either carried.

**Verdict:** the Windows desktop client installs its daemon through the app's
own dialog and UAC, connects through an AmneziaWG server, carries traffic,
reverts routes, NRPT and adapter DNS exactly, survives the service being
killed, and adopts a running session on relaunch. One build defect found and
fixed here (the MSI could not be built at all); one engine gap recorded (IPv6
is a blackhole, not a fast failure). Everything below is observed; the
connect / revert checks are repeatable as `desktopApp`'s opt-in
`LiveTunnelTest`, which now snapshots a Windows host as well as a Linux one.

## Host

| | |
|---|---|
| OS | Windows 11 Pro 10.0.26300, Russian locale |
| Network | `Ethernet 3` (IPv4 default via the LAN gateway, native IPv6), Hyper-V virtual switches |
| Other tenants | Tailscale up — two NRPT rules of its own, no exit node |
| User | a local administrator, running unelevated (split token) |
| Daemon | `shoesd 0.8.1` from `shoesd-windows-x86_64.tar.gz`, fetched by `downloadShoesDaemon`; `wintun.dll` 0.14.1 from `downloadWintun`, SHA-256 pinned |
| Server | an AmneziaWG `.conf` over UDP (version not recorded) (endpoint named by hostname, resolved by the client) |
| Client | the packaged app image (`createDistributable`), JetBrains Runtime 21 jlinked in |

## Defect: no MSI could ever be built

`packageMsi` failed in `verifyStagedDaemon` with "the staged resource
directory carries no shoesd.exe" while `desktopApp/daemon/windows-x86_64/`
held both files. The check's directory was a path copied from Compose's build
layout, `compose/tmp/resources`; Compose stages app resources in
`compose/tmp/prepareAppResources`, so the check looked at a directory that
never exists and refused every Windows build, saying the daemon was missing.
No test covered the check. Fixed at the root in `DesktopPackagingPlugin.kt`:
the directory is now read off `prepareAppResources`' own output, so no copied
path is left to go stale, and a staged directory that does not exist fails
as exactly that (`checkStagedDaemon`, tested in `StagedDaemonCheckTest`).
`createDistributable` and `packageMsi` now build.

## Install through the app's dialog

The app, started with no daemon, offered the install; the dialog raised UAC
(`UacElevation`, `Start-Process -Verb RunAs`), and `shoesd install` wrote
`install.log`: `shoesd 0.8.1: installed`. Observed afterwards:

- service `shoesd`: `AUTO_START`, `LocalSystem`, failure actions restart after
  5 s, three times, reset after a day;
- `%ProgramFiles%\shoesd\` holds `shoesd.exe`, `wintun.dll`, `shoesd.sock`;
  owner Administrators, DACL `SY`/`BA` full, `AU` read and traverse;
- the socket: owner SYSTEM, `AU` granted `0x12019f` — enough for an unelevated
  client to connect. The AF_UNIX connect needs only that ACE, which the spec
  had left as an open question;
- `logs\` and `state\` are unreadable to the unelevated user, as intended.

`Hello` answered `shoesd 0.8.1 (shoes 0.8.1), protocol 1, capabilities
[routes, dns, dns-backend:nrpt]`. No `ipv6`: v6 is dropped on Windows.

The unelevated administrator's token carries Administrators **deny-only**;
the daemon admitted it, which is the rule (`auth` accepts SYSTEM or
Administrators in any state — membership, not elevation).

## Connect, carry, revert (`LiveTunnelTest`, twice)

```
KVN_LIVE_LINK_FILE=<path to the .conf> ./gradlew :desktopApp:test --tests '*LiveTunnelTest*'
```

| | |
|---|---|
| exit address | the ISP's before, the server's through the tunnel |
| v6 exit address | none — `ipv6: dropped by the platform's routes` |
| counters | up 167 365 B, down 94 125 B in the test's window |
| IPv4 routes | `0.0.0.0/1` and `128.0.0.0/1` on `shoesd`, a `/32` exclusion for the server via the LAN gateway |
| IPv6 routes | `::/1` and `8000::/1` on the loopback interface (the reject routes) |
| NRPT | exactly one added rule, namespace `.`, the tunnel's resolvers; Tailscale's two untouched |
| adapter DNS | the resolvers on `shoesd`; every other adapter's unchanged |
| after disconnect | routes, NRPT and every adapter's DNS identical to the snapshot taken before |

Tailscale coexisted throughout: its NRPT rules and routes were present before,
during and after, unchanged.

## Crash recovery

The service process force-killed from an elevated prompt while connected
(raised through UAC; an unelevated user cannot terminate a LocalSystem
service, which is also the point): the SCM restarted it
after ~4 s, the restarted daemon found the revert record and undid the
session — the persistent NRPT rule and the routes were gone. The client logged
`WatchStatus stream dropped; reconnecting`, then
`engine died: The engine stopped unexpectedly`, and reconnected to the new
daemon. The host matched the before snapshot.

## Adoption on relaunch

Connected from the app, then Quit → *Keep the tunnel*. With no KVN process
running, the `shoesd` routes stayed and the exit address stayed the server's.
Relaunched: the window came up **Connected** without a new `Start`. Counters
stayed frozen — the recorded gap (`WatchStats` only starts from this client's
own `start()`), now observed on Windows. Disconnect from the adopted session
worked, and the host came back identical to the snapshot taken before.

## Status indicator

The Compose `Tray` icon appears; Open / Connect / Disconnect / Quit work;
close hides the window to the tray.

## Gaps

- **IPv6 blackholes rather than failing fast.** The drop routes point
  `::/1` and `8000::/1` at the loopback interface; a v6 connect is neither
  refused nor unreachable, it times out — `LiveTunnelTest`'s v6 probe gave up
  after 15 004 ms, which is its own 15 s HTTP timeout expiring, not a figure
  of the host's: a plain socket connect waits out Windows' SYN retries, a
  Happy Eyeballs browser falls back to v4 after its own short delay. No leak (nothing left the host over v6), but every v6-first
  client waits out its own timeout before falling back. Needs shoes: carry v6
  through the device as Linux and macOS do since 0.8.1, or a WFP block that
  rejects.
- **Netty warns `Unknown channel option 'SO_KEEPALIVE'`** for
  `NioDomainSocketChannel` on every reconnect. Harmless noise; the option does
  not apply to an AF_UNIX channel.
- **Not measured:** a packet capture to prove nothing leaks on port 53 outside
  the NRPT rule while connected.
- The MSI was built but not installed; the run used the app image.
