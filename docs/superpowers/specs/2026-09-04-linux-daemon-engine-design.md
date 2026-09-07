# Desktop engine over the shoes daemon (Linux) — design

**Date:** 2026-09-04
**Status:** implemented, merged to `master`. The macOS sibling has been revised
to describe what shipped on both platforms; where the two disagree, read that
one as the current account of the shared gRPC client half.
**Sibling:** [`2026-09-04-macos-daemon-engine-design.md`](./2026-09-04-macos-daemon-engine-design.md)

## Goal

Replace `SimulatedEngine` with a real one on Linux, by driving the `shoesd`
privileged daemon over gRPC on a Unix domain socket — the same seam, the same
gRPC client, and a second `HostNetwork` implementation underneath it.

Windows stays simulated. This design is the macOS design's second consumer,
and where it says nothing, the macOS design still applies.

## Scope: five distributions, two desktops

Fedora, Ubuntu, Debian, Arch and openSUSE, under GNOME and KDE.

That set is chosen rather than assumed, because it is what decides the DNS
design. All five run systemd, so one unit file serves all five and the init
system is a non-question. All five ship a polkit authentication agent under
both desktops, so one elevation mechanism serves all five. What they do *not*
share is who owns the resolver:

| Distribution | Default resolver management |
|---|---|
| Fedora 40+ | systemd-resolved |
| Ubuntu 22.04+ | systemd-resolved |
| Debian 12 | NetworkManager writing `/etc/resolv.conf`; resolved packaged, not enabled |
| Arch | no default — resolved, openresolv or a bare file, per install |
| openSUSE | `netconfig` writing `/etc/resolv.conf` |

systemd-resolved covers two of the five. That single fact is why DNS is the
only part of this design that is structurally larger than its macOS
counterpart, and it is dealt with in decision 4.

## Decisions

### 1. Tasks 1–8 of the macOS plan are inherited, not rewritten

The gRPC client half is not macOS-specific and is not re-specified here.
Vendoring the proto and generating stubs, `DaemonClient`, the IPv4 preference
in `HostResolver`, `currentState()` on the engine seam and the controller
reconciliation it enables, deleting `dns-servers.txt`, `ShoesDaemonEngine` and
its state mapping, and resolving the server address before `Start` — all of it
carries over unchanged.

`DaemonPaths.socket` carries over unchanged too: the daemon's
`DEFAULT_SOCKET_PATH` is `/var/run/shoesd/shoesd.sock`, and `/var/run` is a
symlink to `/run` on every distribution in scope.

### 2. The macOS design's one real risk does not exist here

macOS decision 3 hand-builds a `NettyChannelBuilder` on a `DomainSocketAddress`
with the kqueue event loop group, because grpc-java's `UdsNettyChannelProvider`
reports itself unavailable unless the **epoll** channel type loaded. The macOS
spec calls this "the one piece with no fallback" and its risk 2 says the
transport must be proven before anything is built on it.

Linux is where epoll works. The built-in provider is the supported path and a
`unix://` target resolves and connects. `DaemonChannel` therefore becomes a
transport selector — epoll on Linux, kqueue on macOS — over one otherwise
shared code path, rather than a gamble with a hand-rolled framing layer behind
it. The integration test the macOS design has to skip off macOS runs here.

Cost is one dependency: `netty-transport-native-epoll` with the
`linux-x86_64` and `linux-aarch_64` classifiers, beside the `osx-aarch_64`
kqueue artifact. All three are declared unconditionally and the runtime picks;
branching the build on the host OS would buy a few hundred kilobytes and cost
a build that behaves differently from the one that was tested.

### 3. Elevation is `pkexec`, and it can fail invisibly

`osascript … with administrator privileges` has no Linux equivalent, and the
polkit one is `pkexec`. The install flow is otherwise identical to macOS
decision 7: socket absent → the app offers Install → `pkexec <bundled
path>/shoesd install` writes the unit and enables it → one prompt, and none
per connect. Clash Verge Rev does exactly this on Linux.

The rule that nothing which crossed a boundary is interpolated into a shell
holds unchanged, and is easier to hold than on macOS: `pkexec` takes an argv
list, so there is no script string to quote into.

Two failure modes have no macOS analogue.

**No authentication agent.** Under a bare tiling WM — or any session where no
agent registered — `pkexec` falls back to prompting on the controlling
terminal. For an app launched from a `.desktop` file that is a process waiting
on a terminal nobody can see: an install that hangs with no dialog and no
error. Probing for a registered agent is unreliable enough not to be worth it,
so the design is to attempt the call and, on any failure or timeout, surface
the exact `sudo shoesd install` command rather than a spinner. The failure
path is the same one a dismissed prompt takes, which is the common case, so
this is not a special case bolted on for a rare one.

**`pkexec` against a binary inside the app bundle.** polkit's generic
`org.freedesktop.policykit.exec` action has no root-ownership requirement on
the target program — unlike `SMJobBless`, which is why macOS needed none of
this. That is a claim about polkit's behaviour, not about our code, and the
whole install task rests on it. It is verified first, as a spike, before
anything is built on it; see [Task 0](#task-0-the-spike).

### 4. DNS is two backends chosen by probe, not one

The macOS arm has one mechanism because macOS has one. Linux needs two to
cover the five distributions:

**systemd-resolved**, where it is running. `resolvectl dns <tun> <ips>`,
`resolvectl domain <tun> ~.`, `resolvectl flush-caches`, and `resolvectl
revert <tun>` to undo. Covers Fedora, Ubuntu, and any Arch install that
enabled it.

**Direct `/etc/resolv.conf` rewrite**, everywhere else. Back the file up,
write `nameserver` lines, restore on revert. Covers Debian, openSUSE and a
bare Arch install.

Two things about this are worth stating rather than leaving to be discovered.

**The review brief's objection to `networksetup` does not transfer to
`resolvectl`.** That objection was specifically that `networksetup` addresses
a network service *by display name*, which is why Clash Nyanpasu's DNS has
been broken since macOS 14.3. `resolvectl` addresses a link by name or
ifindex, both stable. Shelling to it with argv and an absolute path is the
same posture `install.rs` already takes with `launchctl`, and it avoids
pulling an async D-Bus stack into a blocking supervisor thread. D-Bus remains
the upgrade if a reason appears; there is not one yet.

**The direct backend needs a watcher and the resolved backend does not.**
NetworkManager rewrites `/etc/resolv.conf` on every reconnect and openSUSE's
`netconfig` rewrites it on its own schedule, so the direct backend re-applies
from an inotify watch, rate-limited. This is the same watchdog shape the macOS
arm already carries for `SCDynamicStore`, so it is a port rather than an
invention. The resolved backend needs nothing equivalent, because nothing else
manages the tunnel's own link.

**The backup must record whether `/etc/resolv.conf` was a symlink, and to
what.** On a resolved host it points at `stub-resolv.conf`; on others it may
point into `/run`. Restoring a flattened regular file where a symlink was is
how this class of tool breaks a host permanently, and the recovery record is
the only thing standing between us and that.

### 5. One trait change, and it is what makes decision 4 possible

`HostNetwork::primary_dns_service(&self)` takes no arguments, because on macOS
the answer is the primary *physical* service — you override its resolvers and
restore them later. `apply_dns` (`host/plan.rs:215`) calls it that way.

Bending Linux into that shape means writing our resolvers onto `eno1`, where
NetworkManager clobbers them on the next DHCP renew. The signature becomes:

```rust
fn primary_dns_service(&self, interface: &str) -> std::io::Result<String>;
```

The macOS arm ignores the argument and is otherwise untouched. The Linux
resolved backend returns the tunnel link, where nothing competes; the direct
backend returns a sentinel naming the file. One line in the trait, one at the
call site.

`write_dns` gains the clause `delete_route` already has: **a target that is
not there is success.** Revert runs after the link is gone, and a `write_dns`
that refused there would abort the revert partway — the exact failure
`delete_route`'s rule exists to prevent.

### 6. Crash recovery is simpler on Linux, not harder

The kernel deletes routes when their link disappears, and resolved's per-link
configuration goes with it. So `kill -9` on the daemon cleans up the tunnel's
own routes and, on a resolved host, its DNS — unaided.

What survives, and therefore what `AppliedState` exists for here: the
exclusion host routes hanging off the physical interface, and the direct
backend's `/etc/resolv.conf`. Narrower than macOS, and the same record and the
same `recover()` path handle it.

### 7. Routes gain two native forms

`Via::Blackhole` and `Via::Reject` are worked around on macOS. Linux has both
as route types: `ip route add blackhole <dst>` and `ip route add unreachable
<dst>`. `Via::Interface(n)` is `dev n`, `Via::Gateway(g)` is `via g`, and
`default_gateway` reads `ip -j route show default`. `delete_route` treats
`ESRCH` as success, per the trait's existing rule.

### 8. IPv4 only, on the same terms as macOS

`::/1` and `8000::/1` are installed as native `unreachable` routes, and v6 is
refused in both `exclude` and `dns` — unchanged from the macOS design, whose
[IPv6 section](./2026-09-04-macos-daemon-engine-design.md) applies verbatim
and is not repeated.

One Linux-specific note: a physical link commonly carries a v6 resolver
alongside its v4 ones (this host's `eno1` advertises
`fd57:69ae:43c6::1`). The resolved backend configures the tunnel link and must
not carry any of the physical link's resolvers across, v6 or otherwise.

### 9. The OS branch stays in one place

`selectEngine` in `Main.kt` gains a Linux arm; the macOS plan's
`linuxIsAlwaysSimulated` test inverts. Nothing below that line asks what OS it
is on, and `capabilities` from `Hello` remains what the UI consults.

The install affordance stays a native dialog in `Main.kt` rather than a button
in `sharedUI`, for the reason the macOS plan's Task 12 gives: it is a
desktop-only, OS-specific flow, and `sharedUI` is the one place that must not
branch.

## Architecture

```
DesktopVpnController  (unchanged pipeline: parse → YAML → config.yaml)
        │  start(paths)/stop(), events: Running | Traffic | Died
        ▼
   DesktopEngine  ◄──────────── SimulatedEngine (Windows, tests)
        │
        └─ ShoesDaemonEngine (macOS and Linux — one implementation)
               │  reads config.yaml, sends Start{yaml, exclude, dns}
               ▼
        DaemonChannel  (Netty → DomainSocketAddress)
               │           epoll on Linux, kqueue on macOS
               ▼
        /run/shoesd/shoesd.sock  →  shoesd (root)
               │
               ├─ host::linux::routes   →  ip route
               └─ host::linux::dns      →  resolvectl │ /etc/resolv.conf
```

## KVN-side components

Only what differs from the macOS plan's Tasks 9–12. Everything else is
inherited.

| Unit | Change |
|---|---|
| `downloadShoesDaemon` | Asset `shoesd-linux-{x86_64,arm64}.tar.gz`, selected by host arch at configuration time. Same `DownloadShoesAssetTask`, same published-SHA-256 verification. |
| `DaemonInstaller` | `pkexecCommand(binary)` returning an argv list, replacing `osascriptCommand`. Typed failure for "no agent / dismissed", carrying the manual command. |
| `selectEngine` | Linux arm added. |
| `shouldOfferInstall` | Linux arm added. |
| `nativeDistributions` | `TargetFormat.Rpm` beside `Deb`. Both carry `shoesd` in app resources. |

`TargetFormat.Rpm` needs `rpm-build` on the build host; that is a build-machine
prerequisite to document, not a code change.

## shoes-side work

Stated in full in `docs/shoes-agent-prompt-linux-daemon.md`, which is the
artifact the shoes repo consumes. Summarised here so this design reads on its
own:

1. **Ungate.** The `compile_error!` at `main.rs:22`, the `capabilities()` arm
   at `service.rs:53`, and `Cargo.toml`'s
   `[target.'cfg(target_os = "macos")'.dependencies]` — tonic, prost,
   tokio-stream and serde_json are portable and merely mis-gated.
   `system-configuration` and `core-foundation` stay macOS-only.
2. **The trait change** of decision 5.
3. **`host/linux/routes.rs`** — decision 7.
4. **`host/linux/dns.rs`** — decision 4, two backends behind one probe.
5. **`host/linux/monitor.rs`** — `RTMGRP_IPV4_ROUTE` and `RTMGRP_LINK` read
   purely as a signal, with the same 300 ms settle and 2 s second look as the
   `PF_ROUTE` monitor. A port of that module's shape, not a redesign.
6. **`install.rs`** — a systemd unit, the binary at `/usr/local/libexec/shoesd`
   `root:root 0755`, socket directory `/run/shoesd/`. Two Linux specifics:
   **group detection** (the first of `wheel`, `sudo`, `adm` that exists *and*
   contains the invoking user, read from `PKEXEC_UID` or `SUDO_UID` — the
   daemon knows who invoked it and the app does not), and **`restorecon`** on
   the installed binary where SELinux is enforcing, tolerating its absence
   elsewhere. The `stage()` 0600-before-write discipline and the never-run-from
   -the-invoked-path rule are unchanged.
7. **Release assets** `shoesd-linux-x86_64.tar.gz` and
   `shoesd-linux-arm64.tar.gz`, with the published SHA-256 the Gradle task
   verifies.

One thing to confirm rather than build: the Linux daemon must **not** be
compiled with the `network-extension` feature, or it inherits the 256 KiB
AmneziaWG windows sized for a 50 MB iOS budget instead of the desktop figures.

Device creation needs nothing: `create_sync_device`'s
`cfg(target_os = "linux")` arm already applies name, address, netmask,
destination and `up()`, and `validate_tun_config` already has a Linux arm.
That arm predates the macOS one, and it is the reason this milestone is
smaller than its sibling.

## Testing

The in-process gRPC server from the macOS plan is reused unchanged for every
state mapping, error code and stream behaviour.

The transport test improves: on Linux the epoll Unix-socket path is
grpc-java's supported one, so `DaemonChannel` is exercised against a real
socket in the ordinary test run rather than behind a platform skip.

Manual, once a release ships a Linux `shoesd` — the macOS list, plus three
tests that only exist because a real Linux desktop has other tenants:

- **Tailscale.** `tailscale0` is up on the development host with its own
  routes and its own resolved link configuration. Two links each claiming a
  `~.` routing domain is a resolved priority contest, and `100.64.0.0/10` sits
  beside our `0.0.0.0/1` pair. First real-world test, not a footnote.
- **Docker.** Bridge routes are RFC1918 and therefore more specific than
  `0.0.0.0/1`, so containers should be unaffected. Asserted, not assumed.
- **The direct DNS backend against NetworkManager.** Force it on a resolved
  host, reconnect the interface, and confirm the watcher re-applies and that
  revert restores the symlink as a symlink.

## Task 0: the spike

Before any of the above: confirm on a real host that `pkexec` will run a
binary living inside a user-writable app bundle, under both a GNOME and a KDE
session. Everything in decision 3 rests on it, it costs minutes now, and
discovering otherwise at Task 10 would invalidate the install design after the
work around it was built.

## Out of scope

Windows. Kill switch and `nftables`. Split tunnelling. Tray icon. AppImage,
Flatpak and AUR packaging. Signing. Auto-update of the daemon. Uninstall from
the UI. `active_connections` in the UI. IPv6 inside the tunnel.

## Deferred, recorded so they are not re-derived

**`bind_interface`.** `SO_BINDTODEVICE` is supported by shoes on Linux and
Android and not on macOS — it is the "better long-term answer" the original
daemon brief deferred. It would remove the exclusion host route entirely and
survive the proxy server's address changing. It is not adopted here because it
lives in the *outbound* section of the config, and the daemon's contract is
that it rewrites the TUN section and nothing else. Revisiting it means
revisiting that contract, which is a larger conversation than this milestone.

**Policy routing.** wg-quick's canonical Linux approach is an `ip rule` keyed
on a firewall mark, which needs `SO_MARK` on the engine's outbound sockets.
There is no `SO_MARK` anywhere in shoes. Not needed — the host route is
sufficient — but recorded so the absence reads as a known gap rather than an
oversight.

## Risks

1. **The daemon has still never run.** Step 8 of the macOS plan is unchecked:
   no route, DNS write or service-manager call has executed on any platform.
   Linux inherits that, with the compensation that this milestone's
   development host is a machine the author can actually run it on — which is
   the reverse of the macOS situation and the strongest argument for doing
   Linux next.
2. **`pkexec` against a bundled binary is unverified.** Task 0.
3. **The direct DNS backend is adversarial by nature.** It contends with
   NetworkManager and `netconfig` for a file neither of them expects to share.
   The watcher makes it correct in steady state; it cannot make the losing
   window zero.
4. **No release ships a Linux `shoesd` yet.** Development proceeds against the
   vendored `.proto`, as macOS does.
