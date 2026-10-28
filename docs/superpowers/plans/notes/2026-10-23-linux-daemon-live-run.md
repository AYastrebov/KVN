# Linux daemon — first live run (2026-10-23)

The live run for `../../specs/2026-09-04-linux-daemon-engine-design.md`, run on the development
host. The first time any `shoesd` carried a packet, on any platform.

**Verdict:** the Linux desktop client connects, carries traffic through a
VLESS + REALITY (Vision, X25519MLKEM768) server and reverts the host cleanly —
after two defects that no unit test could have caught, both fixed in this
change. Everything below is observed, not inferred; the commands are the
plan's, made repeatable as `desktopApp`'s opt-in `LiveTunnelTest`.

## Host

| | |
|---|---|
| Distribution | Fedora 44, kernel 7.2.11, GNOME on Wayland |
| Resolver | systemd-resolved, `resolv.conf mode: stub` (`/etc/resolv.conf → ../run/systemd/resolve/stub-resolv.conf`) |
| Other tenants | `tailscale0` up (MagicDNS, no exit node), two Docker bridges, SELinux enforcing |
| User | member of `wheel`; `adm` empty, no `sudo` group |
| Daemon | `shoesd 0.8.0` from `shoesd-linux-x86_64.tar.gz`, fetched by `downloadShoesDaemon` |
| Server | 3x-ui / Xray on a VPS: VLESS + REALITY + Vision, Xray ≥ 26.9.8 (requires the MLKEM key share — sing-box clients cannot connect to it, shoes 0.8.0 can) |
| Client | this checkout, on JetBrains Runtime 21 under Gradle |

## Step 1–2: fetch and install

`downloadShoesDaemon` replaced the stale 0.4.0 binary with 0.8.0, mode 0755.
The RPM was not built for this run and the install was not raised through
the app's dialog: that path ends in a polkit prompt that needs a person at
the keyboard. Installed by hand instead, which is the same code on the
daemon's side:

```
$ sudo ./desktopApp/daemon/linux/shoesd install
shoesd: installed /usr/local/libexec/shoesd and bootstrapped shoesd.service
```

Observed: unit `active (running)`, `Type=exec`, `Restart=always`;
`/usr/local/libexec/shoesd` `root:root 0755`, SELinux label `usr_t`;
`/var/run/shoesd/` `0750 root:wheel`, `shoesd.sock` `srw-rw---- root:wheel`.
Group detection picked `wheel` from `SUDO_UID`. First log lines:

```
host network: ip at /usr/sbin/ip, DNS through systemd-resolved
shoesd listening on /var/run/shoesd/shoesd.sock for root and gid 10 (group wheel)
```

`Hello` answered `shoesd 0.8.0 (shoes 0.8.0), protocol 1, capabilities
[routes, dns, dns-backend:systemd-resolved]`.

## Defect 1: every RPC failed with `RST_STREAM PROTOCOL_ERROR`

First attempt: `Hello`, `WatchStatus` and `GetStatus` all failed with
`INTERNAL: RST_STREAM closed stream. HTTP/2 error code: PROTOCOL_ERROR`, and
the daemon logged nothing — the stream was reset below tonic.

Cause: `DaemonChannel`'s epoll and kqueue branches set no `:authority`, so
grpc-java derived one from the address's `toString()`, which for a Unix
socket is its path. hyper's h2 parses `:authority` as a URI authority and
`/var/run/shoesd/shoesd.sock` is not one, so it reset each stream before the
request existed. The NIO branch had `overrideAuthority("localhost")` from the
start, for the Windows path; the Windows client was measured against a tonic
server through that branch, and `DaemonChannelTest` runs against grpc-java's
own server, which accepts any authority. Fix: every branch overrides the
authority; the test now asserts `channel.authority() == "localhost"`.

## Defect 2: every connection reset by the engine, nothing sent to the proxy

Second attempt: `Start` succeeded, routes and DNS were applied, the
controller reported Connected — and the first TLS handshake through the
tunnel ended in `Remote host terminated the handshake` within 25 ms, on a
20 ms RTT to the VPS. Xray's log showed no connection from this host.

Two captures settled it. On the tunnel subnet:

```
10.0.0.2.45438 > <exit-ip service>.443: Flags [S]
<exit-ip service>.443 > 10.0.0.2.45438: Flags [S.]          +68 µs
10.0.0.2.45438 > <exit-ip service>.443: Flags [P.] length 751   (ClientHello)
<exit-ip service>.443 > 10.0.0.2.45438: Flags [R.]          +15 µs
```

On `eno1`, filtered to the VPS: **0 packets**. shoes accepted the connection
and reset it locally without consulting the proxy — the "reports Connected,
tunnels nothing" failure the roadmap's integration-test item exists to catch.

Cause: the generated config, since 2026-10-06, was

```
- masks: "::/0"        action: block
- masks: "0.0.0.0/0"   action: allow  …
```

and in shoes (`AddressMask::from`, `src/address.rs`) a zero-length prefix of
*either* family keeps no bits — deliberately, with a comment — so `::/0` and
`0.0.0.0/0` both match every address of both families. `match_rule` takes
the first match. The `::/0` block therefore matched every IPv4 destination.
shoes logs the drop at debug level, which `release_max_level_info` compiles
out, so the daemon's log was silent. **beta2 on Android shipped this order**
and cannot have carried traffic.

Fix: the allow rule is now `0.0.0.0/1` + `128.0.0.0/1` — /97 masks over the
IPv4-mapped range, which a native v6 address cannot match — and the `::/0`
block comes last. `ShoesConfigGeneratorTest` pins the order and forbids a
`/0` allow mask; `AGENTS.md` and `docs/shoes-engine.md` carry the rule.

## Steps 3–6: connect, carry traffic, disconnect, diff

`LiveTunnelTest` at 23:13:33, Cloudflare DoH selected, exit address checked
over IPv4 against api.ipify.org.

| | before | connected | after stop |
|---|---|---|---|
| public exit address | <home address> | **45.153.48.240** (the VPS) | <home address> |
| counters | — | up 14 974 B, down 35 282 B after one request | — |

IPv4 table while connected (additions in bold):

```
**0.0.0.0/1 dev shoesd scope link**
default via <lan gateway> dev eno1 proto dhcp src <lan address> metric 100
**10.0.0.0/24 dev shoesd proto kernel scope link src 10.0.0.2**
**45.153.48.240 via <lan gateway> dev eno1**
**128.0.0.0/1 dev shoesd scope link**
<docker bridges> … linkdown
<lan>/24 dev eno1 proto kernel scope link src <lan address> metric 100
```

IPv6: `unreachable ::/1 dev lo metric 1024` and `unreachable 8000::/1 dev lo
metric 1024` added; the `eno1` prefixes and the v6 default route untouched.

DNS: `resolvectl dns` gained exactly `Link 7 (shoesd): 1.1.1.1 1.0.0.1`;
`resolvectl domain` gained exactly `Link 7 (shoesd): ~.`; `eno1` kept
`<lan gateway> <lan v6 resolver>` / `lan`, `tailscale0` kept its own.
`/etc/resolv.conf` stayed the stub symlink. A `resolvectl query` during the
session was answered "from: network".

The TUN device: `shoesd`, `10.0.0.2/24`, MTU 9000, direct mode (`fd=-1`),
segmentation offload on. On the wire, the REALITY ClientHello to the VPS is
1801 bytes — the hybrid key share — and the server answers.

After `stop`: `ip -4 route show`, `ip -6 route show`, `resolvectl dns`,
`resolvectl domain` and the `resolv.conf` link target are byte-identical to
the snapshot taken before start. The daemon's side of the stop took 23 ms.

## Step 7: the tunnel outlives the app

Not run through the UI in this pass. Nothing contradicts it — the session is
the daemon's and the client only subscribes — but adoption on relaunch has
not been watched.

## Step 8: crash recovery

With a session held up (`KVN_LIVE_HOLD_MS=30000`): `kill -9` on the daemon's
PID. Within a second, with no daemon running:

- gone with the device: `0.0.0.0/1`, `128.0.0.0/1`, `10.0.0.0/24`, and
  resolved's `shoesd` link (no `~.` left anywhere);
- **survived:** the exclusion host route `45.153.48.240 via <lan gateway>`
  **and both v6 reject routes** — they hang off `lo`, not the tunnel, so the
  design note's "the exclusion host route only" undercounts by two. The
  recovery record covers them regardless.

systemd restarted the unit after `RestartSec=5`:

```
WARN shoesd::host::plan: a previous session left 5 route(s) and a DNS override applied; undoing them
```

and the table was byte-identical to the pre-session snapshot again; the
`resolv.conf` symlink intact. The client reported `engine died: The engine
stopped unexpectedly` about 16 s after the kill (the reconnect backoff found
the fresh daemon's `STOPPED`), i.e. `VpnState.Error`; a later `stop()`
against the restarted daemon landed on Disconnected. The whole exchange is
in the test's log.

## Step 9: Tailscale, and Docker

`tailscale0` stayed up throughout and KVN's exit address was the VPS's. No
routing-domain contest arose on this host: Tailscale claims only
`<tailnet>.ts.net` and its reverse zones, not `~.` — that only happens with
an exit node, which was not enabled, and the daemon has a warning for that
case (`warn_about_a_contested_default_domain`) that this run did not reach.
Tailscale's own routes live in table 52 behind `ip rule`s evaluated before
`main`, so KVN's `/1` pair never sees them. Peer connectivity was not tested
(no peer was online). **Exit-node coexistence is still an open question.**

Docker: `ip route get <a docker bridge address>` resolved to the bridge during the session —
bridge routes are more specific than the `/1` pair, and the config blocks
`172.16.0.0/12` anyway.

## Step 10: the `resolv.conf` backend

Not run. Needs a Debian or openSUSE host; none was at hand.

## Not done, and why

- Install through the app's own dialog and `pkexec` (plan Step 2): needs a
  person at the polkit prompt. The daemon side of `install` ran under `sudo`
  and is the same code; `PkexecElevation`'s exit codes stay unit-tested only.
- `packageRpm` and installing from it: see the follow-up in the roadmap.
- Adoption on relaunch (Step 7) and the direct DNS backend (Step 10).
- macOS and Windows: still no daemon has carried traffic there. Both defects
  above apply to them too — the authority one to macOS's kqueue branch, the
  rule order to every platform — and both fixes are platform-independent.

## How to repeat

```bash
sudo ./desktopApp/daemon/linux/shoesd install          # once
printf '%s' 'vless://…' > ~/.config/kvn/live-link      # a real share link, owner-only file
KVN_LIVE_LINK_FILE=~/.config/kvn/live-link ./gradlew :desktopApp:test --tests '*LiveTunnelTest*' --rerun
```

It reroutes the whole host for about two seconds, then puts it back and
asserts that it did. `KVN_LIVE_HOLD_MS` keeps the session up longer for
looking around. `sudo /usr/local/libexec/shoesd uninstall` removes the
daemon.
