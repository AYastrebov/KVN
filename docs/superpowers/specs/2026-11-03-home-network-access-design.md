# Home network access — design

2026-11-03. Status: draft for review. Amended 2026-12-10: a server holds up
to four subnets, none overlapping another, carried comma-separated in
`home=`; each is carved out of the block list as the one subnet below is.

## Why

Two Android testers reported that SSTP to their home router connects, shows
the router's address as the exit IP, and carries Internet traffic, but the
router itself (`192.168.1.1`) and everything else at home cannot be reached.
That is KVN working as written: every generated config blocks the private
ranges (`ShoesConfigGenerator.PRIVATE_CIDRS`), and on Android the TUN takes
the default routes, so a packet for `192.168.1.1` enters the tunnel and shoes
blocks it.

For VLESS and the other proxy protocols that block is right: the server is
someone else's machine and has no business being a path into a private
network. For SSTP and OpenConnect the server is very often the user's own
router (a Keenetic, in both reports), and reaching the home network through
it is the reason the user set it up.

## What it does

An SSTP or OpenConnect server can be given one **home network**: an IPv4
subnet, `192.168.1.0/24` unless the user changes it. With it set, traffic to
that subnet goes through the tunnel like any Internet destination; every
other private range stays blocked. The user wants both the router's admin
page and other devices at home (NAS, printer, cameras), so it is a subnet,
not one address.

## Goals

- Reach the home router and the devices behind it over SSTP and OpenConnect,
  on Android, iOS and desktop.
- Off for every server until the user turns it on, existing servers
  included.
- Everything else the private-range rules block stays blocked.

## Non-goals

- WireGuard and AmneziaWG (dropped 2026-11-03 for simplicity; they would need
  storage outside the link and a check against `AllowedIPs`). Also every
  proxy protocol. None of them shows the setting.
- IPv6 home networks, and home DNS names
  (`my.keenetic.net`, a NAS's `.local` name). Addresses only.
- Deriving the subnet from anything, such as routes an OpenConnect server
  pushes. One field, typed by the user.

## Anti-goals

- A back door through the private-range rules: the setting must never allow
  a public range, a larger private range than the user typed, or any range
  for another protocol.
- A `/0` mask, or any rule shape that breaks AGENTS.md's mask rules.
- A second session to the server: the home subnet must go through the same
  `client_chain` as the rest of the traffic, not a second copy of it (a
  second SSTP session to the same router would be refused or would fight the
  first).

## Decided by the user

- SSTP and OpenConnect only; a single field; `192.168.1.0/24` offered as the
  default; off by default.

## Design

### The value

An IPv4 CIDR whose whole range sits inside one of `10.0.0.0/8`,
`172.16.0.0/12`, `192.168.0.0/16`, with a prefix of `/16` to `/32`. Anything
else is refused where it is typed, with a message saying which rule it broke.
`127.0.0.0/8` and `169.254.0.0/16` are never allowed. A value with host bits
set (`192.168.1.1/24`) is normalised to its network (`192.168.1.0/24`); a
bare address is read as `/32`.

A value that overlaps `10.0.0.0/24` is refused too. Every platform gives the
tunnel interface `10.0.0.2/24` (the generator's `address`, Android's
`TunInterface`, iOS's `PacketTunnelProvider`, the desktop daemon), so a home
network there would put home devices on the tunnel's own addresses. Moving
the tunnel's address would lift this, at the cost of a change on every
platform; out of scope. (Builder-check finding; my call.)

A typed model (say `HomeNetwork`, in `com.github.kvn.engine`) holds the
parsed value and owns the validation, so the form, the link parser and the
generator share one rule.

### Where it is stored

On the config: `SstpConfig.homeNetwork` and `OpenConnectConfig.homeNetwork`,
`null` when off, validated in their `init` like every other field. It is
written into and read from KVN's own links as one more query parameter
(`home=192.168.1.0/24`), so it is saved with the server and travels with a
copied link. Both link formats are KVN's own (`docs/shoes-engine.md`), so
this invents nothing anyone else reads. An old link without the parameter
parses with `null`; nothing stored needs migrating.

Because the value lives on the config, it reaches `TunnelPlan` and the
generator through the path every platform already uses; no start path
changes.

### The rules shoes gets

The block rule shrinks; nothing is added ahead of it. With a home network
set, the generator writes the private block list **minus the home subnet**,
as the smallest set of CIDRs that covers the difference. For
`192.168.1.0/24` the `192.168.0.0/16` entry becomes `192.168.0.0/24`,
`192.168.2.0/23`, `192.168.4.0/22`, … `192.168.128.0/17` (eight entries).
The home subnet then falls through to the existing allow rule
(`0.0.0.0/1` + `128.0.0.0/1`) and its single `client_chain`.

Why this shape and not an allow rule ahead of the block: shoes ties a
`client_chain` to its rule, so a second allow rule would mean a second copy of
the chain, which is the second session the anti-goals rule out. Shrinking the
block keeps one rule order, one chain and no new mask shape, and AGENTS.md's
"always emit the private-range deny rules" still holds for every address
outside the home subnet.

Each session logs one line naming the home network when one is set.

### Routing on each platform

What reaches shoes depends on each platform's routes. Recon on 2026-11-03,
from the code, not yet on a device:

- **Android:** the TUN takes the default routes (`TunInterface.routes`), so a
  home-subnet packet enters the tunnel. To verify on a device: that a
  directly connected Wi-Fi subnet does not win over the VPN's routes. If it
  does not, a phone at home on the same Wi-Fi reaches its own router the long
  way, out through the Internet and back in through the tunnel: it works,
  slowly, and the router sees the VPN client rather than the Wi-Fi one.
  Letting the local network bypass the tunnel (`excludeRoute`) is a separate
  feature.
- **iOS:** `includedRoutes` is the default route, with `includeAllNetworks`
  and `excludeLocalNetworks` on (`VPNManagerBridge.swift`). A home subnet
  that is not the phone's local network enters the tunnel; the local network
  itself bypasses it.
- **Desktop:** the daemon routes `0.0.0.0/1` and `128.0.0.0/1` into the TUN,
  so a home subnet enters the tunnel unless it is the machine's own connected
  subnet, whose more specific route wins.

So when the phone or laptop sits on a network using the same subnet as home
(a café or office on `192.168.1.0/24`), iOS and desktop reach the local
network, and Android (if the check above holds) reaches home. No route
changes are planned to make the platforms agree; the difference goes in the
docs and the field's help text says what happens.

### The form

The SSTP and OpenConnect forms (`SstpFields`, `OpenConnectFields`) get a
"Home network" switch, off by default. Turning it on shows the field filled
with `192.168.1.0/24`; turning it off clears it. A short help line says what
it does and that the subnet is reached through this server. Pasting a
Keenetic address (`PastedAddress`) leaves the setting alone. Strings through
`Res.string`, in all four languages (en, de, nl, ru).

## Docs to change

- `AGENTS.md`: the private-range rule gains the exception, in one sentence:
  the home network a user set on an SSTP or OpenConnect server is carved out
  of the block list; nothing else is.
- `docs/shoes-engine.md`: the `home=` parameter in both link formats.
- The per-platform routing notes above, in the architecture docs.

## Testing

- Generator: for SSTP and OpenConnect, a home network removes exactly that
  subnet from the block list and nothing else (check coverage both ways:
  every other private address still blocked, every home address not); no
  `/0`; one `client_chain`; a config without it is byte-identical to today's.
  Run the new shapes through `shoes check` at the pinned release.
- `HomeNetwork` validation: each refusal (public, too wide, loopback,
  link-local, overlapping `10.0.0.0/24`), normalisation of host bits, bare
  address as `/32`.
- Links: round trip with and without `home=`; an old link parses with
  `null`; a bad `home=` is refused with the validation's message.
- Live, on Android against the user's Keenetic, over SSTP and over
  OpenConnect: with the home network off the router is blocked (the reported
  behaviour); with its `/24` the router and a second home device load; with
  the router's own address as `/32` the router loads and the second device is
  blocked. The `/32` run is the negative check: the carve-out is exactly what
  was typed. Pages are identified by content, since the test machine's own
  LAN may use the same subnet. OpenConnect to the Keenetic needed a
  certificate pin on shoes 0.9.4 (its server sends the leaf without the
  intermediate); from 0.9.5 it connects unpinned. No shoes change is needed for the feature itself: no
  shoes code filters private destinations, and rules match any CIDR list.
  Plan, Task 6.

## Left to the builder

The CIDR-difference algorithm, the name and package of the typed value, the
exact strings and their translations, and test placement.
