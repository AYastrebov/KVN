# IPv6 bypasses the tunnel on Android

**Found:** 2026-09-04, while scoping the macOS desktop engine.
**Status:** **fixed in code 2026-10-06; the engine half rewritten 2026-10-23
after the first fix blocked IPv4 too — see "What fix 1 broke" — and still not
verified on a device.** Option 1 below was taken: the tunnel now carries an
IPv6 address and a `::/0` route, so v6 is captured instead of ignored, and the
generated shoes config drops it with a `::/0` block rule placed *after* the v4
allow rule. Happy Eyeballs then falls back to v4 through the proxy. **The curl
check at the bottom of this file has not been run on Android** — until it has,
this is a fix by construction, not an observed one. On Linux desktop the
rewritten config has carried traffic (2026-10-23); the v6 drop there is also
the daemon's own reject routes, so that run does not prove the rule.
**Affects:** Android. Any build before 2026-10-06, including beta1 (the first
signed beta APK), still leaks. The fix first shipped in beta2
(`versionCode` 2, `1.0.0-beta2`).
**Severity:** privacy defect. It defeats the thing KVN exists to prevent.

## What happens

`KVNVpnService` built the tunnel with exactly one address and one route:

```kotlin
.addAddress(TUN_ADDRESS, TUN_PREFIX_LENGTH)   // 10.0.0.2/24
.addRoute(TUN_DEFAULT_ROUTE, TUN_DEFAULT_ROUTE_PREFIX)  // 0.0.0.0/0
```

Those constants are gone; the builder now reads both families out of
`androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/TunInterface.kt`.
The paragraphs below describe what the code did before that, which is what
every build up to and including beta1 shipped.

Android's `VpnService` routes into the tunnel only what the route table it is
given covers. With no IPv6 address and no IPv6 route, IPv6 traffic is not
captured: it leaves over the physical interface, carrying the device's real
address.

So on any dual-stack network — most mobile carriers, most home ISPs now — a
destination reachable over IPv6 sees the user's real IP while the app reports
Connected. Happy Eyeballs *prefers* IPv6 when it is available, so this is the
common path rather than the rare one.

This is the exact failure the project's founding rule is about. `AGENTS.md`:
"Most VLESS clients expose an unauthenticated local SOCKS5 proxy that lets any
app on the device learn the VPN's exit IP. KVN exists to not do that." A v6
leak discloses the same fact by a different route.

## The other platforms

- **iOS:** `PacketTunnelProvider.makeNetworkSettings` sets `ipv4Settings` and
  never `ipv6Settings` (`iosApp/KVNTunnel/PacketTunnelProvider.swift:55-59`).
  The bridge does set `includeAllNetworks`, which is Apple's instruction to
  capture everything; whether that alone stops a v6 leak with no v6 settings
  present is **not verified** and should be, rather than assumed either way.
- **macOS and Linux:** carried, where the daemon says it can
  (`Hello.capabilities` lists `ipv6`; shoes 0.8.1 and later on Linux and
  macOS): a ULA on the device, the two v6 halves routed via it, and the
  generated config proxying v6 like v4. Observed on Linux on 2026-10-24: a
  v6-only site answered with the proxy's v6 address through the tunnel.
  Against an older daemon the halves are reject routes, v6 fails at once,
  and the config drops it — the shape Android had until the same day. The
  proxy's own address stays IPv4 on every daemon: `StartRequest.exclude`
  refuses v6 because the exclusion route goes through the IPv4 default
  gateway. See `docs/architecture/desktop.md`, "IPv6".

## Fixes, cheapest first

1. **Block it.** *Done.* An IPv6 address and route on the builder so v6 enters
   the tunnel, plus an explicit `::/0` block rule in the generated config so it
   is dropped there rather than left to shoes' default for an unmatched
   packet, which a leak guard must not depend on. The allow rule is
   `0.0.0.0/1` + `128.0.0.0/1` and the `::/0` block comes after it — see the
   next section for why that order is the whole fix. `TunInterface` holds the
   addressing, with `TunInterfaceTest` pinning that both families are routed.
   This is the Android analogue of the daemon's reject routes.
2. **Carry it.** *Done in code 2026-10-24 (Android), observed on desktop the
   same day.* `KVNVpnService` generates the config with `carryIpv6 = true`:
   the allow rule is the four `/1` halves and no `::/0` block is written, so
   a v6 destination is proxied like a v4 one. The proxy server needs no v6
   address of its own — the destination travels inside the protocol — only
   v6 egress; shoes' netstack already handled v6 (`src/tun/stack_common.rs`).
   WireGuard and AmneziaWG are the exception: an IP tunnel needs a v6
   interface address and a v6 `AllowedIPs` entry on this side, and for a
   peer without them (`ServerConfig.supportsIpv6()` is false) the generator
   writes the dropping shape whatever `carryIpv6` asks — on Android too —
   so v6 is blackholed to Happy Eyeballs rather than sent into a tunnel
   that cannot deliver it.
   The desktop reached this state through the daemon's `ipv6` capability
   (`docs/architecture/desktop.md`). **Not observed on an Android device**:
   the check at the bottom of this file now expects `curl -6` to show the
   proxy's v6 address rather than fail.

   **Withdrawn for proxies on 2026-11-03** — see "What carrying broke" below.
   Only a WireGuard or AmneziaWG peer with a v6 side still carries v6.

## What carrying broke

**Every dual-stack site through a proxy server with no IPv6 egress, on
Android, from 2026-10-24 to 2026-11-03.** Reported by a tester against an
Xray VLESS + REALITY server on an IPv4-only VPS: everything with an AAAA
record failed after 5-12 s with `ERR_CONNECTION_CLOSED` (Wikipedia, heise,
Cloudflare), IPv4-only sites loaded, and the session showed Connected with
moving counters. The tunnel held `fd00::2`, so apps preferred v6; shoes
accepted the app's connection and sent the v6 destination to the server,
which could not reach it and closed the stream. The app saw an open
connection close, not a failed connect, so Happy Eyeballs never fell back.

The engine cannot turn this into a refused connect: VLESS, Shadowsocks and
mieru have no "destination reached" reply (Xray answers with its first
downlink bytes), and an HTTP or TLS client speaks first, so holding the
app's handshake until the server answers would deadlock. Only Hysteria2 and
NaiveProxy report a connect result.

**Fixed 2026-11-03** in `ServerConfig.supportsIpv6()`: proxies are no
longer assumed to reach v6, so they take the dropping shape the SSTP fix
already built. The tunnel offers apps no v6 address, v6 is still captured
(no leak), and a v6 connect that comes anyway is reset at once. The cost is
v6-only destinations through a server that does have v6; a per-server
opt-in is in `ROADMAP.md`. A proxy's IPv6 DNS resolver is refused for the
same reason (`TunnelPlan.refusedResolver`).

## What fix 1 broke

**Every connection, on every platform, from 2026-10-06 to 2026-10-23.** The
first version of the engine half wrote `::/0 block` *before* `0.0.0.0/0 allow`,
reasoning that a v6 destination could not match a v4 mask. In shoes it can:
`AddressMask::from` (`src/address.rs`) special-cases a zero-length prefix of
either family to keep no bits, so `::/0` and `0.0.0.0/0` both mean "any
address of any family", and `match_rule` returns the first matching rule. The
`::/0` block therefore matched every IPv4 destination first, and the engine
reset each connection without ever contacting the proxy — the app reported
Connected over a tunnel that carried nothing, the exact failure the roadmap's
integration-test item exists to catch. Found on the first live desktop run,
in a packet capture: the TUN side showed SYN, SYN-ACK, ClientHello, RST within
15 µs; the physical interface showed no packet to the proxy at all. shoes logs
the drop at debug level, which `release_max_level_info` compiles out, so the
daemon's log was silent. Fixed by writing the allow rule as the two IPv4
halves (`0.0.0.0/1`, `128.0.0.0/1` — /97 masks over the IPv4-mapped range, so
a native v6 address cannot match them) and moving the `::/0` block last.
`ShoesConfigGeneratorTest` now pins both the order and the absence of a `/0`
allow mask. **beta2 shipped the broken order**; no build between those dates
carried traffic.

Capturing v6 also changed what happens when the *proxy's own hostname* resolves to
an IPv6 address. `resolveHost` pre-resolved with `InetAddress.getByName`,
which on a dual-stack device returns the AAAA address under RFC 6724, and
`KVNVpnService` then excluded it from the tunnel with a hardcoded
`IpPrefix(proxyAddr, 32)`. That prefix length is right for v4 and legal but
wrong for v6: it excluded a /32 of IPv6 space — on the order of 2^96
addresses — from the tunnel, so a large swath of the internet bypassed the
VPN in the clear. Shipped in beta2.

**Fixed 2026-10-24**, both halves, in `ProxyAddress`: the host is resolved
with `getAllByName` and the first A record wins, with AAAA used only when it
is all there is — the tunnel drops v6 anyway, so a v4 proxy address is the
one that costs nothing — and the exclusion's prefix length comes from the
address's family, `/32` or `/128`. Each half has a unit test; neither has
been observed on a device.

## What the dropping shape broke on Android

**Every dual-stack site in a browser, over any session that drops v6: SSTP
always, and a WireGuard or AmneziaWG peer with no v6 side.** Found
2026-11-01 from a tester's report ("AWG and SSTP don't work, the logs look
fine") and reproduced on the emulator and a Pixel 10 against a real SSTP
server. The tunnel held `fd00::2` whatever the session carried, so apps saw
working v6, asked DNS for AAAA, and connected over v6 first. Happy Eyeballs
did not save them: shoes' TUN stack completes every TCP handshake before it
asks the rules where the connection goes, and a `block` then closes the
connection it has already accepted. Chrome reads that as
`ERR_CONNECTION_RESET`, not as a failed connect to fall back from. ya.ru,
wikipedia.org, cloudflare.com, example.com and ifconfig.co all failed;
github.com, which has no AAAA, loaded. `nc -6 ya.ru 80` connected and got
nothing, `nc -4` got its `301`. shoes logs the block at debug level, so the
log said only "SSTP: connected".

**Fixed 2026-11-01** in `TunInterface.addresses(carryIpv6)`: a session that
drops v6 gets no v6 address, and keeps the `::/0` route, so v6 still enters
the tunnel and is dropped there rather than leaving over the physical
interface. Apps then see no v6 at all and use v4 from the start; a v6
connect fails in about 10 ms. `establish()` accepts a v6 route with no v6
address — observed on API 36; the older `TunInterfaceTest` claim that it
throws was never checked. All five sites loaded over SSTP afterwards. The
shoes half, refusing a blocked connection at the handshake instead of
accepting it, is `docs/shoes-upstream-issues.md` §13.

## Verify before and after

On a dual-stack network with the tunnel up, from the device:

```
curl -4 https://ifconfig.co     # must show the proxy's address
curl -6 https://ifconfig.co     # must now fail outright; before the fix it showed the real address
```

Through a proxy, and through any peer without a v6 side, the v6 request must
fail at once (since 2026-11-03), while dual-stack sites load over v4. If it
returns the real address, the route is not being installed — check
`establish()` did not throw. Through a WireGuard or AmneziaWG peer with a v6
side it should show the **peer's** v6 address.

## Related

- `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md`, section
  "IPv6, and why it is a follow-up rather than a constraint".
