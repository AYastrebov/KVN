# IPv6 through the desktop tunnel — live run (2026-10-24)

Task 7 of `../2026-10-24-desktop-ipv6.md`, on the development host (Fedora
44, GNOME, systemd-resolved, Tailscale up, a global IPv6 address of its own
on `eno1`), against the shoes branch `feat/daemon-ipv6` built locally and
installed over 0.8.0 (`sudo target/release/shoesd install`; it still reports
0.8.0, the version is bumped at release). Server: the VPS's VLESS + REALITY
inbound; the VPS has `2a0f:f01:210:f1::`.

## What was observed

`LiveTunnelTest`, carrying branch:

- `Hello`: `capabilities [routes, dns, ipv6, dns-backend:systemd-resolved]`;
  the engine log says `ipv6: carried`; the config has the four `/1` halves
  and no `::/0`.
- `ip -6 route` while connected: `::/1 dev shoesd`, `8000::/1 dev shoesd`,
  `fd00:6b76:6e00::/64 dev shoesd proto kernel` (the ULA's on-link route),
  `fe80::/64 dev shoesd`; no `unreachable` entry. `ip -6 addr show dev
  shoesd`: `fd00:6b76:6e00::2/64 scope global` beside the link-local.
- Exit addresses: v4 `<home>` → **`45.153.48.240`** (the VPS); v6
  `<home v6>` → **`2a0f:f01:210:f1::`** (the VPS). Counters moved.
- After stop: `ip -4 route`, `ip -6 route`, `resolvectl dns` and `domain`
  byte-identical to before; the device gone, the ULA with it.

Timing, with the tunnel up (risk 2 of the spec):

| | connect | total |
|---|---|---|
| `https://api6.ipify.org` (v6 only) | 0.117 s | 0.70 s |
| `https://api.ipify.org` (v4 only) | 0.118 s | 0.39 s |
| `https://ifconfig.co` forced over v6 | — | 0.32 s |

No Happy Eyeballs fallback and no delay a user would notice; the VPS has v6
egress, which is the case the spec's risk 2 is about.

Coexistence: `ip -6 route get fd7a:115c:a1e0::1` resolved to `tailscale0`
in table 52 while the tunnel was up, as it does for v4 — Tailscale's rules
run before `main` and never see the `/1` pair.

## Crash recovery

With a session held (`KVN_LIVE_HOLD_MS=30000`), `kill -9` on the daemon:

- **Nothing v6 survived.** `ip -6 route show | grep -c "shoesd\|unreachable"`
  → 0; the device, its routes and its ULA went together. Before this change
  the two `unreachable` halves hung off `lo` and outlived the device
  (`2026-10-23-linux-daemon-live-run.md`, step 8); now only the v4 exclusion
  host route is left for the record to undo.
- The unit restarted after 5 s and logged `a previous session left 5
  route(s), 1 address(es) and a DNS override applied; undoing them`, after
  which both tables were byte-identical to before. The recovery of an address
  whose device is gone is the "not there is success" rule, exercised.
- The client reported the death and a later stop landed on Disconnected, as
  in the first live run.

## Not run

- macOS and Windows arms. Windows is unchanged by design (rejects, no
  capability).
- A WireGuard or AmneziaWG peer with a v6 interface address inside.
- An Android device: Android now generates the carrying shape too
  (`carryIpv6 = true` in `KVNVpnService`), unobserved there — the roadmap
  keeps that item.

## Against the released daemon (shoes 0.8.1, later the same day)

shoes 0.8.1 shipped the daemon work (`v0.8.1`, tag 4aa8981). The three pins
moved to it (Task 6), `downloadShoesDaemon` fetched `shoesd-linux-x86_64`
(reports `shoesd 0.8.1`), the locally built daemon was uninstalled and the
released one installed in its place, and `LiveTunnelTest` ran again on this
host: `ipv6: carried`, the v4 exit became the VPS's address and the v6 exit
`2a0f:f01:210:f1::`, counters moved (17 KiB up, 48 KiB down), and routes,
DNS and both exit addresses came back after stop. The AAR's JNI classes are
byte-for-byte the same as 0.8.0's (`javap` on `classes.jar`), and the
vendored `daemon.proto` was refreshed from the tag — comments only, no field
changed.
