# IPv6 through the desktop tunnel — design

**Date:** 2026-10-24
**Status:** design, approved in chat as a direction; not yet implemented
**Plan:** [`../plans/2026-10-24-desktop-ipv6.md`](../plans/2026-10-24-desktop-ipv6.md) (KVN side)
**shoes side:** `docs/shoes-agent-prompt-ipv6-desktop.md` (the brief the shoes repo consumes)

## Goal

A desktop client that carries IPv6 through the tunnel to the proxy, instead of
capturing it and dropping it. A v6-only destination becomes reachable, a
dual-stack one stops failing over to v4 on every connection, and the exit
address a v6 site sees is the proxy's, not nothing.

## Where it stands

Today v6 is handled by refusing it, deliberately, in three places:

| Layer | Today | Why it was done this way |
|---|---|---|
| `shoesd` routes | `::/1` and `8000::/1` installed as **reject** routes for the life of a session | A leak guard that fails fast: Happy Eyeballs falls back to v4 immediately instead of waiting out a blackhole |
| `shoesd` `Start` | refuses an IPv6 address in `exclude` and `dns` with `INVALID_ARGUMENT` | Behind the reject routes either would be unreachable while the session reported healthy |
| Generated config | `::/0 block` as the last rule, after the two IPv4 allow halves | So a v6 packet that reaches the engine is dropped rather than left to shoes' default |

Three facts make carrying it smaller than it looks, all read at shoes
`v0.8.0`:

1. **The netstack already forwards v6.** `stack_common.rs` registers a
   catch-all `::1/0` address and a v6 default route on the smoltcp interface
   and parses `Ipv6Packet`s, so any v6 packet the kernel routes into the
   device reaches the rule engine and the outbound.
2. **The route arms already speak both families.** Linux's `ip` arm infers
   the family from the literal; macOS's arm chooses `-inet6`; Windows's fills
   `AF_INET6` rows. Replacing a reject with an interface route is a one-line
   change in `tunnel_routes`, not a new arm.
3. **Capabilities are reported, not inferred.** `HelloReply.capabilities` is
   a repeated string a client ignores unknown values of, so a daemon that
   carries v6 can say so and a client can choose its config shape per
   session — which lets the two repos ship independently.

What is missing: the tunnel device has no IPv6 address (shoes' `TunConfig`
has a v4 `address`/`netmask` and nothing else, and wintun's configuration
path cannot express v6 at all), the two reject routes, the two refusals, and
the `::/0 block`.

## Decisions

| Question | Decision |
|---|---|
| Carry or drop | **Carry**, where the daemon says it can; drop exactly as today where it cannot. The client never assumes |
| How the client knows | A new `ipv6` entry in `HelloReply.capabilities`. Absent → the current block config and reject routes; present → the carry config below |
| Tunnel device address | A ULA on the device, `fd00:6b76:6e00::2/64` (`kvn` in hex, so a packet capture names its owner), assigned by **the daemon's host layer** — `ip -6 addr add` on Linux, `ifconfig utunN inet6` on macOS — not by shoes' `TunConfig`, which stays v4 and platform-neutral. The address exists so the kernel accepts the routes and picks a v6 source; nothing is reachable at it |
| Routes | `::/1` and `8000::/1` **via the tunnel interface**, replacing the rejects — the same two-halves-over-the-default shape as v4, for the same reasons (the physical default survives for exclusions to point at; a crash leaves it untouched) |
| The proxy's own address | **Stays IPv4.** The desktop resolver already prefers A records; `exclude` keeps refusing v6, because a v6 exclusion needs a v6 default gateway the daemon does not read, and a v6-only proxy is rare enough that "use a server with an A record" is the honest message. Lifting this is a follow-up and the brief says what it costs |
| Resolvers | **Stay IPv4** on the client side: KVN's presets advertise v4 addresses and its DoH URLs are IP literals. The daemon lifts its refusal of v6 in `dns` once routes carry v6, so a custom v6 resolver becomes possible later without another daemon change; the client's own refusal in `DesktopVpnController` is lifted only when the capability is present |
| Generated config, carry shape | Allow rule masks `0.0.0.0/1`, `128.0.0.0/1`, `::/1`, `8000::/1`; **no `/0` mask anywhere** and no `::/0 block`. The private-range block gains `fe80::/10` and `ff00::/8`, which the kernel will now hand to the device |
| Generated config, who gets it | `ShoesConfigGenerator.generate(..., carryIpv6: Boolean)`. Desktop passes the capability. Android passes `false` until its v6 fix is observed on a device — the roadmap's open item — then flips in a change of its own. iOS sets no `ipv6Settings`, so v6 never reaches its engine and the flag is moot there |
| Windows | Keeps rejects and does not advertise `ipv6` until the daemon can put a v6 address on the wintun adapter. The client needs no Windows branch: the capability is absent, so it generates the block shape |
| MTU | Unchanged (9000 on the device, the path's MTU is the proxy link's). v6 has no fragmentation by routers and a 1280 minimum; the netstack's TCP MSS handling is what it already is for v4 |

## What "carry" means per protocol

The outbound decides whether a v6 destination can be served. VLESS, Hysteria2,
Shadowsocks 2022, NaiveProxy and mieru all carry the destination address in
the protocol and the **server** connects to it, so they work with any v6
destination as long as the server has v6 egress — the test VPS does. A server
without v6 egress makes v6 connections fail at the server; Happy Eyeballs then
falls back to v4 with a delay, which is the trade this design accepts, and
the live run measures it.

WireGuard and AmneziaWG are IP tunnels: a v6 packet inside them needs a v6
`local_addresses` entry on the client and `::/0` in `allowed_ips`, both of
which KVN's parser already passes through from the `.conf` (`allowedIps`
defaults to both families). A peer whose config has no v6 interface address
cannot carry v6; the generator does not pretend otherwise:
`ServerConfig.supportsIpv6()` is false for a WireGuard or AmneziaWG config
without a v6 interface address and a v6 `AllowedIPs` entry, and `generate`
writes the dropping shape for such a peer whatever `carryIpv6` asks — on
Android as on desktop. The desktop controller parses the link before it
judges the resolver, so a v6 resolver stays refused for that peer (with
wording that names the peer, not the daemon) even when the daemon carries
v6.

## Architecture of the change

```
HelloReply.capabilities ∋ "ipv6"
        │
        ▼
DesktopEngine.capabilities()  ──►  DesktopVpnController.prepare()
   (a fresh Hello each time)           ShoesConfigGenerator.generate(carryIpv6 = "ipv6" in caps)
                                       lifts the v6-resolver refusal when carrying
        │
        ▼ Start{yaml, exclude(v4), dns}
shoesd: device_policy adds the ULA  ──►  tunnel_routes: ::/1, 8000::/1 via <device>
        exclusion_routes unchanged (v4 host route)
        refuse_ipv6 kept for exclude, dropped for dns
        capabilities += "ipv6" where the host arm set the address
```

Nothing in `sharedUI` changes. `selectEngine` stays the only OS-name branch;
the v6 decision is a capability, like the DNS backend.

## Crash and revert

Today the v6 reject routes hang off `lo` and survive a `kill -9`
(`2026-10-23-linux-daemon-live-run.md`, step 8); the recovery record undoes
them. Via-interface routes die with the device, so after this change a crash
leaves only the v4 exclusion route behind — strictly less for recovery to
do. The ULA address goes with the device too. Revert on a clean stop deletes
the routes and the address explicitly, as it deletes the v4 ones.

## Testing

- **Generator:** both shapes pinned — the carry shape has the four halves,
  the two extra v6 blocks, no `/0` and no `::/0 block`; the block shape is
  byte-identical to today's. `AGENTS.md`'s rule is reworded to cover both.
- **Engine seam:** `capabilities()` asks the daemon with a fresh `Hello`
  on every call, never a remembered one — the daemon behind the socket can
  be replaced while the app runs, and a cached reply would hide an
  upgrade's IPv6 until restart. `SimulatedEngine` reports a fixed set so
  the controller's choice is testable without a daemon.
- **Controller:** carry when the capability is present, block otherwise; a
  v6 resolver is refused only in block mode.
- **Daemon (shoes repo):** `tunnel_routes` and the revert both ways; the
  ULA on each arm; `capabilities` says `ipv6` exactly when the arm set the
  address; a v6 `dns` entry accepted and a v6 `exclude` still refused.
- **Live, on this host** (the VPS has `2a0f:f01:210:f1::`): `curl -6
  https://api6.ipify.org` shows the VPS's v6 address with the tunnel up and
  the home v6 address with it down; `curl -4` unchanged from today;
  `ip -6 route` shows the two halves on the device and no rejects; after
  stop both tables and `resolvectl` are byte-identical to before; `kill -9`
  leaves no v6 route behind. `LiveTunnelTest` grows these assertions, keyed
  on the capability so it still passes against a daemon that does not carry.
- **Not testable here:** macOS and Windows arms; Android's flip, which is a
  device matter.

## Out of scope

A v6 proxy address (needs a v6 default-gateway read and a v6 exclusion
route). Windows carrying v6 (wintun address assignment). Android flipping to
carry (its own change, after device verification). Split tunnelling by
family. NAT64 or DNS64 handling. IPv6 on the mobile apps.

## Risks

1. **Source address selection.** Linux chooses a v6 source from the outgoing
   interface; with only a link-local there it would pick the physical
   interface's global address and the server would see a packet it cannot
   answer. The ULA is the fix, and the live run's `curl -6` is the check.
2. **A server without v6 egress** turns every v6 connection into a Happy
   Eyeballs fallback with a delay, where today it fails fast. Measured, and
   if the delay is user-visible the answer is a per-server "carry v6" setting
   rather than a return to rejects.
3. **Plasma, GNOME and Tailscale all keep v6 routes of their own** (Tailscale's
   `fd7a:115c:a1e0::/48` on `tailscale0`); every one is more specific than
   `/1`, so they win as the v4 ones do. Asserted in the live run, not assumed.
4. **Two config shapes for a while.** The flag exists so Android can stay on
   the verified shape; the plan names the change that removes it.
