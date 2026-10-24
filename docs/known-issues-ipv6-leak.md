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
- **macOS and Linux (shipped):** the shoes daemon installs `::/1` and
  `8000::/1` as reject routes for the life of a session, so v6 fails
  immediately and Happy Eyeballs falls back to v4. Strictly better than
  Android's behaviour by design — though note no daemon has yet carried
  traffic, so this is read from the daemon's contract rather than observed.
  The same contract is why `StartRequest.exclude` and `dns` reject IPv6
  addresses with `INVALID_ARGUMENT` instead of ignoring them: an advertised v6
  resolver would be unreachable behind those reject routes, and every lookup
  would fail while the session reported RUNNING.

## Fixes, cheapest first

1. **Block it.** *Done.* An IPv6 address and route on the builder so v6 enters
   the tunnel, plus an explicit `::/0` block rule in the generated config so it
   is dropped there rather than left to shoes' default for an unmatched
   packet, which a leak guard must not depend on. The allow rule is
   `0.0.0.0/1` + `128.0.0.0/1` and the `::/0` block comes after it — see the
   next section for why that order is the whole fix. `TunInterface` holds the
   addressing, with `TunInterfaceTest` pinning that both families are routed.
   This is the Android analogue of the daemon's reject routes.
2. **Carry it.** Route v6 into the tunnel and let shoes carry it to the proxy.
   The proxy server needs no v6 connectivity — VLESS carries the destination
   address in the protocol — and shoes' netstack already handles v6
   (`src/tun/stack_common.rs`). This is the real fix and is the same work as
   the desktop follow-up.

Option 1 is small and should not wait for option 2.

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

## Verify before and after

On a dual-stack network with the tunnel up, from the device:

```
curl -4 https://ifconfig.co     # must show the proxy's address
curl -6 https://ifconfig.co     # must now fail outright; before the fix it showed the real address
```

With fix 1 in place the v6 request should fail rather than resolve, because v6
is routed into the tunnel and dropped there. If it still returns the real
address, the route is not being installed — check `establish()` did not throw
and that the v6 address was accepted. If it returns the *proxy's* address,
something is carrying v6 after all, which would mean fix 2 landed by accident
and the block rule is not matching.

## Related

- `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md`, section
  "IPv6, and why it is a follow-up rather than a constraint".
