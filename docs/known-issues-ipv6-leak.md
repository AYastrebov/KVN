# IPv6 bypasses the tunnel on Android

**Found:** 2026-09-04, while scoping the macOS desktop engine.
**Status:** **fixed in code 2026-10-06, not yet verified on a device.** Option
1 below was taken: the tunnel now carries an IPv6 address and a `::/0` route,
so v6 is captured instead of ignored, and the generated shoes config blocks
`::/0` outright so captured v6 is dropped rather than left to shoes' default
for an unmatched packet. Happy Eyeballs then falls back to v4 through the
proxy. **The curl check at the bottom of this file has not been run** — until
it has, this is a fix by construction, not an observed one.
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
   is dropped there. The explicit rule matters: the allow rule is `0.0.0.0/0`,
   so a v6 destination matches nothing and the outcome would otherwise rest on
   shoes' default for an unmatched packet, which a leak guard must not depend
   on. `TunInterface` holds the addressing, with `TunInterfaceTest` pinning
   that both families are routed. This is the Android analogue of the daemon's
   reject routes.
2. **Carry it.** Route v6 into the tunnel and let shoes carry it to the proxy.
   The proxy server needs no v6 connectivity — VLESS carries the destination
   address in the protocol — and shoes' netstack already handles v6
   (`src/tun/stack_common.rs`). This is the real fix and is the same work as
   the desktop follow-up.

Option 1 is small and should not wait for option 2.

## What fix 1 broke

Capturing v6 changed what happens when the *proxy's own hostname* resolves to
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
