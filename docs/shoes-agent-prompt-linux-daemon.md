# Brief — `shoesd` on Linux

`shoesd` exists and is macOS-only by an explicit `compile_error!`. This brief
asks for its Linux arm: a `HostNetwork` implementation, a netlink route
monitor, a systemd install path, and the four small ungatings that let the
binary build at all. It is the sibling of
`shoes-agent-prompt-desktop-daemon.md`, and everything that brief decided
still stands unless this one says otherwise.

Read first: `docs/specs/2026-09-04-macos-privileged-daemon.md`,
`docs/plans/2026-09-04-macos-privileged-daemon.md`, `src/bin/shoesd/host/`,
and `AGENTS.md`. Per AGENTS.md this is larger than a bug fix, so it starts
with a spec and a plan before code.

KVN's side is designed in
`docs/superpowers/specs/2026-09-04-linux-daemon-engine-design.md` in the KVN
repo; this brief is what that design says it will consume.

---

## The good news first

The daemon was built with a portable spine and this brief is smaller than it
looks. Verified by reading `mobile` at 0.3.0 (`40291cc`); verify against HEAD.

**Nothing needs to change** in `host/plan.rs`, `host/state.rs`,
`supervisor.rs`, `service.rs`, `auth.rs` or `socket.rs`. The apply/revert
ordering, the recovery record, the session state machine, the gRPC surface and
the peer-credential check are already OS-agnostic — `auth.rs` is `getgrnam` /
`getgrouplist` / `getpwuid_r`, `socket.rs` is `chown`, and `utun` appears in
`plan.rs` and `supervisor.rs` only as test string data. `device_policy()` has
no branch and needs none.

**Device creation is already done.** `create_sync_device`
(`src/tun/tun_server.rs:266`) applies `tun_name`, `address`, `netmask`,
`destination` and `up()` under `cfg(target_os = "linux")`, and
`validate_tun_config` already has a Linux arm — the macOS arm was the one the
previous brief had to ask for. Worth confirming that `destination` together
with a `/24` netmask behaves on a Linux `IFF_TUN` device the way the daemon's
`device_policy()` assumes (10.0.0.2 peer 10.0.0.1); if it does not, say so
rather than working around it silently.

**Do not build with `network-extension`.** The buffer budget is keyed off that
feature, and a Linux desktop daemon picking up the 256 KiB AmneziaWG windows
sized for a 50 MB iOS extension would silently cost most of the throughput
0.2.19 and 0.2.20 added.

---

## 1. Ungating — four small edits

- `src/bin/shoesd/main.rs:22` — the `compile_error!` gating the binary to
  macOS. Its text should keep saying what it says for Windows.
- `src/bin/shoesd/service.rs:53` — `capabilities()` returns `[]` off macOS.
  Linux returns `["routes", "dns"]`.
- `Cargo.toml:192` — `[target.'cfg(target_os = "macos")'.dependencies]` holds
  tonic, tonic-prost, prost, tokio-stream and serde_json, all of which are
  portable and merely mis-gated, alongside `system-configuration` and
  `core-foundation`, which are not. Split accordingly. Same for the
  `dev-dependencies` section at `:214` and its `tower`.
- The `daemon` feature's doc comment, which currently says macOS.

**Optional, your call:** `capabilities()` could also report which DNS backend
was selected (`"dns-backend:systemd-resolved"` against
`"dns-backend:resolv.conf"`). `capabilities` is a repeated string and unknown
values are ignored, so it costs no proto change, and it would put the answer
in every bug report. KVN will not branch on it; it is for humans.

---

## 2. One trait change

`HostNetwork::primary_dns_service(&self)` takes no arguments, because on macOS
the answer is the primary *physical* service. Linux needs the tunnel's link
instead — see §4 — so:

```rust
fn primary_dns_service(&self, interface: &str) -> std::io::Result<String>;
```

The macOS arm ignores the argument. The call site is `apply_dns`
(`host/plan.rs:215`), which already has `plan.interface` in hand.

**And one clause:** `write_dns` must treat a target that is not there as
success, exactly as `delete_route`'s doc comment already requires. Revert runs
after the link is gone, and a `write_dns` that returned an error there would
abort the revert partway — which is the failure `delete_route`'s rule exists
to prevent, arriving through the other door.

---

## 3. Routes

`ip` with argv and an absolute path, the same posture `install.rs` already
takes with `/bin/launchctl`. Nothing that crossed the socket is interpolated
into a shell; the addresses are already parsed by `service.rs` and are
re-serialised, not passed through.

| `Via` | Linux |
|---|---|
| `Interface(n)` | `ip route add <dst> dev <n>` |
| `Gateway(g)` | `ip route add <dst> via <g>` |
| `Blackhole` | `ip route add blackhole <dst>` |
| `Reject` | `ip route add unreachable <dst>` |

`Blackhole` and `Reject` are native route types here rather than the
loopback-shaped workaround macOS needs, so `Via`'s existing distinction maps
directly.

`default_gateway` reads `ip -j route show default` — or netlink, your call;
say which and why. `delete_route` treats `ESRCH` ("No such process", which is
what `ip route del` returns for a route that is not there) as success.

**Locating `ip`.** `/usr/sbin/ip` on most current distributions,
`/sbin/ip` on others, and both are symlinks into `/usr/sbin` on merged-`/usr`
systems. Resolve once at startup from a fixed candidate list and fail loudly
if none is present; do not search `PATH`, which a root daemon should not
trust.

---

## 4. DNS — two backends, one probe

This is the part with no macOS counterpart, because macOS has one mechanism
and Linux has five. KVN's scope is Fedora, Ubuntu, Debian, Arch and openSUSE,
and their defaults split:

| Distribution | Default |
|---|---|
| Fedora 40+, Ubuntu 22.04+ | systemd-resolved |
| Debian 12 | NetworkManager → `/etc/resolv.conf` |
| Arch | no default |
| openSUSE | `netconfig` → `/etc/resolv.conf` |

Two backends cover all five. Select once at daemon start by probing, log which
was chosen, and do not re-probe per session.

### systemd-resolved

`resolvectl dns <tun> <ips>`, `resolvectl domain <tun> ~.`, `resolvectl
flush-caches`; `resolvectl revert <tun>` to undo.

Configure the **tunnel's** link, not the physical one. That is what the trait
change in §2 is for, and the reason is that NetworkManager rewrites the
physical link's resolvers on every DHCP renew — putting ours there
reintroduces exactly the clobbering the macOS arm needed a watchdog for.
Putting them on the tunnel link means nothing competes, and revert is nearly
free because the configuration dies with the link.

The previous brief's objection to `networksetup` — that it addresses a service
by *display name*, which is why libnyanpasu/nyanpasu-service#26 has been open
since macOS 14.3 — does not transfer to `resolvectl`, which addresses a link
by name or ifindex. D-Bus (`org.freedesktop.resolve1.Manager.SetLinkDNS`) is
the alternative and is more precise, but pulls an async D-Bus stack into a
blocking supervisor thread. Decide; `resolvectl` with argv is what KVN
expects, and D-Bus is a fine answer if you would rather not shell out at all.

### Direct `/etc/resolv.conf`

Back it up, write `nameserver` lines, restore on revert.

**The backup must record whether the path was a symlink and where it
pointed.** On a resolved host it is a symlink to `stub-resolv.conf`; elsewhere
it may point into `/run`. Restoring a flattened regular file where a symlink
was is how this class of tool breaks a host permanently, and `AppliedState` is
the only thing standing between us and that. Extend `DnsBackup` rather than
inventing a second record.

**This backend is contended and needs a watcher.** NetworkManager rewrites the
file on reconnect and openSUSE's `netconfig` on its own schedule. Re-apply
from an inotify watch, rate-limited, and treat it the way `host/macos`
already treats `SCDynamicStore` changing underneath — this is a port of an
existing shape, not a new mechanism. Note that it cannot make the losing
window zero, only short; say so in the spec.

---

## 5. Route monitor

`host/macos/monitor.rs` reads a `PF_ROUTE` socket purely as a signal, never
parsing the delta, and posts `Command::NetworkChanged` onto the same channel
as `Start` and `Stop` so the re-apply is serialised rather than racing them.
The 300 ms settle plus a 2 s second look, and treating `ENOBUFS` as
recoverable, are the details that make it work.

Port that shape to `AF_NETLINK` with `RTMGRP_IPV4_ROUTE` and `RTMGRP_LINK`.
Netlink's own overrun signal is `ENOBUFS` on the socket, so that clause
transfers almost literally. Keep the monitor per-process and detached, as the
macOS one is, and keep the recorded consequence: a non-recoverable read error
kills it for the life of the process.

Note also finding 3 of `shoes-agent-prompt-daemon-review-2.md` — the macOS
monitor's test leaks a detached thread. Do not reproduce that in the Linux
one.

---

## 6. Install

`install.rs` is entirely launchd. The Linux arm:

- Copy the running executable to `/usr/local/libexec/shoesd`, `root:root
  0755`. **Never run from the path it was invoked at** — that is inside a
  user-writable app bundle, and it is the same rule for the same reason.
  `stage()`'s discipline (remove a leftover staged file first, because
  `create` on an existing file keeps the mode it already has) carries over
  unchanged; that fix was better than the brief that asked for it, and it is
  as necessary here.
- Write `/etc/systemd/system/shoesd.service`, then `systemctl daemon-reload`
  and `systemctl enable --now shoesd`. Socket directory `/run/shoesd/`, which
  the existing `DEFAULT_SOCKET_PATH` already names via `/var/run`.
- `uninstall` reverses it, stopping any session first, as on macOS.

Two things with no macOS counterpart:

**Group detection.** `--group admin` has no meaning here: it is `wheel` on
Fedora, Arch and openSUSE and `sudo` on Debian and Ubuntu. With no explicit
`--group`, pick the first of `wheel`, `sudo`, `adm` that exists *and* contains
the invoking user — read from `PKEXEC_UID`, falling back to `SUDO_UID`. The
daemon knows who invoked it and the calling app does not, which is why this
belongs here rather than in KVN. Fail loudly and name the candidates if none
matches, rather than installing a socket nobody can reach.

**SELinux.** Fedora and openSUSE enforce by default, and a binary written to
`/usr/local/libexec` can land with a label that stops systemd executing it.
Run `restorecon` on the installed binary where it exists, and tolerate its
absence on Debian, Ubuntu and Arch rather than failing the install.

**Elevation is KVN's problem, not yours.** The app runs `pkexec <bundled
path>/shoesd install`. `shoesd install` itself only needs to work when it is
already root, exactly as on macOS.

---

## 7. Release assets

`shoesd-linux-x86_64.tar.gz` and `shoesd-linux-arm64.tar.gz` (originally
asked for as `aarch64`; settled as `arm64` in the review brief, matching the
macOS artifact), with the
SHA-256 the GitHub API reports — KVN's existing `DownloadShoesAssetTask`
verifies that digest. Name them in the release notes and in `README.md`
alongside the macOS one.

---

## Explicitly not asked for

- No `nftables`, no kill switch, no split tunnelling. The macOS brief left the
  shape for a `pf` anchor as a follow-up; leave the same shape here and do not
  build it.
- No `SO_MARK` and no `ip rule` policy routing. wg-quick's canonical approach
  needs a firewall mark on the engine's outbound sockets, and there is no
  `SO_MARK` anywhere in the tree. The exclusion host route is sufficient.
  Recorded so its absence reads as known rather than overlooked.
- No `bind_interface` in the daemon. `SO_BINDTODEVICE` is supported on Linux
  and would remove the exclusion host route entirely and survive the proxy
  server's address changing — it is the better long-term answer the first
  brief deferred. But it lives in the *outbound* section, and the daemon's
  contract is that it rewrites the TUN section and nothing else. Record it as
  a follow-up in the spec, with what changing that contract would cost.
- No IPv6 inside the tunnel. Same posture as macOS: `::/1` and `8000::/1` as
  `unreachable` (native here), and `refuse_ipv6` on both `exclude` and `dns`,
  unchanged.
- No Windows.

---

## Verification KVN will ask about

Unlike the macOS milestone, this one runs on the author's own machine, so
these are answerable now rather than blocked. Fedora 44 Workstation, GNOME,
Wayland, systemd-resolved in stub mode.

1. A live run: `start` with a real VLESS or AmneziaWG config, `curl` through
   the tunnel, `stop`, and `ip route show` plus `resolvectl status` identical
   before and after. Paste both diffs.
2. The same on a distribution using the direct backend — Debian or openSUSE in
   a VM is fine — including a NetworkManager reconnect mid-session to prove
   the watcher re-applies, and a revert that restores the symlink **as a
   symlink**.
3. Revert on crash: `kill -9` mid-session, start again, show routes and DNS
   come back. Note in the reply which parts the kernel cleaned up by itself
   (the tunnel routes and the resolved link config) and which the record had
   to undo — the division is different from macOS and worth stating.
4. A network change mid-session: unplug Ethernet and fall to Wi-Fi, show the
   exclusion host route re-pointed at the new gateway.
5. **Coexistence with Tailscale.** `tailscale0` is up on the development host
   with its own routes and its own resolved link configuration. Two links each
   claiming a `~.` routing domain is a resolved priority contest with a real
   answer; find out what it is and record it, because it decides whether KVN
   can be used on a machine that also runs Tailscale.
6. Peer check: a call from a uid outside the detected group gets
   `PERMISSION_DENIED` as a gRPC status, not a dropped socket.
7. RSS idle and under a sustained download, to compare against the macOS
   figure and confirm the desktop buffer sizing took effect.
8. `cargo test` on Linux and macOS, and the `mobile.yml` link checks still
   green — the Linux arm must not pull `control-logs` or the daemon's deps
   into the mobile artifacts.

Reply in the shape of the earlier briefs: what landed with file paths, what
was measured with numbers, what was decided where this brief said "decide",
and what was left open with the reason.
