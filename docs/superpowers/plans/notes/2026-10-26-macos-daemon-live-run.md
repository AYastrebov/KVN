# macOS daemon — first live run (2026-10-26)

The macOS counterpart of `2026-10-23-linux-daemon-live-run.md` and
`2026-10-25-windows-daemon-live-run.md`, run on the development host: the
first time the macOS client and a released `shoesd` were run against each
other, and the first packet either carried.

**Verdict:** the macOS desktop client installs its daemon through the app's
own dialog and the administrator prompt, connects through an AmneziaWG
server, carries IPv4 and IPv6, and reverts its routes exactly. On 0.8.1
**DNS was not reverted exactly** — a defect in `shoesd`'s macOS DNS backend,
`docs/shoes-upstream-issues.md` §8. shoes 0.8.2 fixes it, and the re-run on
2026-10-27 (below) passes `LiveTunnelTest` with routes *and* every DNS key
back exactly. The connect / revert checks are repeatable as `desktopApp`'s
opt-in `LiveTunnelTest`, which now snapshots a macOS host as well as Linux and
Windows ones.

## Host

| | |
|---|---|
| OS | macOS 27.0.1 (26A434), Apple silicon (arm64) |
| Network | Wi-Fi (`en0`), IPv4 only, DHCP-assigned resolvers and a `DomainName` (an office network) |
| Other tenants | WireGuard and Tailscale network extensions configured but disconnected; the system's own `utun0`–`utun12` (iCloud and friends) |
| User | an administrator, unelevated |
| Daemon | `shoesd 0.8.1` from `shoesd-macos-arm64.tar.gz`, fetched by `downloadShoesDaemon` (the copy left in `desktopApp/daemon/macos/` was 0.8.0 and was refreshed by the build) |
| Server | AmneziaWG 2.0-style (`H1`–`H4` ranges, `S3`/`S4`, `I1`–`I5`, header protection), endpoint named by hostname, resolved by the client. Delivered as awg-manager JSON and written out as a `.conf` by hand: KVN reads the INI form only |
| Client | the packaged app image (`createDistributable`), ad-hoc signed, for the install; `LiveTunnelTest` from Gradle for the run |

## Install through the app's dialog

The app, started with no daemon, offered the install; the administrator
prompt was accepted, and the socket appeared six seconds after launch.
Observed afterwards:

- `/Library/PrivilegedHelperTools/shoesd`, `root:wheel 0755`, 0.8.1;
- launchd job **`com.shoesproxy.daemon`** (not `shoesd` — the label to give
  `launchctl print system/…`), `KeepAlive`, `RunAtLoad`, logging to
  `/var/log/shoesd/shoesd.log`, `--group admin`;
- `/var/run/shoesd/` `root:admin 0750`, the socket `root:admin 0660` —
  an unelevated administrator connects, anyone else cannot.

## Connect and carry (`LiveTunnelTest`)

```
KVN_LIVE_LINK_FILE=<path to the .conf> ./gradlew :desktopApp:test --tests '*LiveTunnelTest*' --rerun
```

| | |
|---|---|
| exit address | the ISP's before, the server's through the tunnel |
| v6 exit address | none before (no v6 on this network); the server's through the tunnel, in 558 ms |
| `Hello` | `ipv6` among the capabilities: carried, as on Linux since 0.8.1 |
| counters | up 126 049 B, down 282 070 B in the test's window |
| tunnel interface | `utun13`, the halves on it, the exclusion host route via the LAN gateway |
| after disconnect | IPv4 and IPv6 routing tables identical to the snapshot taken before |

## Defect: DNS comes back different

The snapshot taken after stop differed from the one taken before in the
primary service's DNS, and only there:

| key | before | after |
|---|---|---|
| `State:/Network/Service/<primary>/DNS` | `ServerAddresses` + `DomainName` | `ServerAddresses` only |
| `Setup:/Network/Service/<primary>/DNS` | an empty `ServerAddresses` array | the `State:` resolvers |
| `State:/Network/Global/DNS` | `SearchDomains`, `__IF_INDEX__` | neither |

Cause, in shoes 0.8.1 `src/bin/shoesd/host/macos/{mod,dns}.rs`: the revert
record for macOS is `DnsState::servers` alone, read from the `State:` key and
written back to *both* keys as a dictionary holding only `ServerAddresses`.
So any other field of either dictionary is lost on revert, and `Setup:` —
which the system treats as the user's configuration, overriding DHCP — is
left pinning whatever resolvers `State:` had. The second is the one with
reach: on the next network the Mac joins, it keeps asking the old network's
resolvers until the network preferences are next applied. The Linux arm
already solved this shape of problem for `resolv.conf`, by replaying the
original bytes rather than the parsed servers; macOS needs the same: keep
each key's whole dictionary, or its absence, and restore that.

Not reachable from KVN: the client sends only the resolvers in `Start`;
what the daemon saves and restores is its own.

### Restoring the host by hand

`scutil --prefs` → `apply` (re-derives every `Setup:` key from
`preferences.plist`) followed by `ipconfig set en0 DHCP` (rewrites `State:`
with the lease's `DomainName`) put the resolvers and the search domain back
-- but `ipconfig set` moves the interface onto a temporary `DHCP-en0` service,
which lasts until the next network change (joining another network, a
reboot), and a second `apply` with no changes did not end it. Turning Wi-Fi
off and on did not either. Use the `apply` alone, then rejoin the network or
reboot, rather than `ipconfig set`.

## Re-run on shoes 0.8.2 (2026-10-27)

shoes 0.8.2 carries each DNS key whole in the revert record and restores
exactly that (AYastrebov/shoes#110). KVN pins it; the daemon was upgraded
in place with `sudo shoesd install` from the rebuilt app image.

**`LiveTunnelTest` passes.** Exit addresses changed (v4 and v6, the v6 one
in 511 ms), counters moved (up 96 915 B, down 191 788 B), `utun13` again,
and after stop the routes and every DNS key equal the snapshot taken before.
Read by hand afterwards: `State:` still carries `DomainName`; `Setup:` is
absent, as it was — the session wrote it and the revert removed it rather
than leaving the lease's resolvers there; the global DNS has its
`SearchDomains` and `__IF_INDEX__` back. Those are exactly the three fields
0.8.1 lost.

The first attempt failed at `Start` with "no primary IPv4 service": the
interface was at that moment leaving the temporary `DHCP-en0` service the
hand restore above had put it on, and `State:/Network/Global/IPv4` was
briefly absent. Nothing was applied, the host was untouched, and the next
attempt ran on the Wi-Fi service proper. A start during a network change is
refused rather than half-applied, which is the right failure.

Two defects found on the way, neither in the tunnel:

- **A shoes bump left the old daemon in the app image.** Compose does not
  fingerprint `prepareAppResources`' output on the jpackage tasks, so with
  0.8.2 staged, `createDistributable` stayed up to date with 0.8.1 inside
  `KVN.app` — and a dmg built from it would have shipped the defect 0.8.2
  fixes. Fixed in the packaging plugin (`AppResourcesInput.kt`): every task
  that runs jpackage over the staging declares it as an input. Verified by
  swapping the daemon both ways.
- **Upgrading the daemon in place can leave none running.** `shoesd install`
  over a running daemon failed twice with `launchctl bootstrap … Bootstrap
  failed: 5: Input/output error`, after its `bootout` had already removed the
  old job: the new binary was in place and nothing ran. The third attempt
  succeeded. The second failure came with `launchctl print` already reporting
  no job, so waiting for the job to disappear is not enough; the bootstrap
  needs a retry. `docs/shoes-upstream-issues.md` §9.

## Not run

Everything the Windows run covered beyond connect / carry / revert: crash
recovery under launchd, adoption on relaunch, the tray indicator, and a
connect from the app's own UI. They no longer wait on DNS; they are simply
the next run.

Also not measured: a packet capture to prove nothing leaks on port 53 outside
the tunnel while connected.
