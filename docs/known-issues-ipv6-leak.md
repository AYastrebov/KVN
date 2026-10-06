# IPv6 bypasses the tunnel on Android

**Found:** 2026-09-04, while scoping the macOS desktop engine.
**Status:** still open as of 2026-10-06. Re-confirmed by reading
`KVNVpnService` after the desktop daemon milestone merged: the route setup is
unchanged, and still installs `0.0.0.0/0` with no `::/0`.
**Affects:** shipped Android code, including the signed beta APK. Not caused
by, and not fixed by, the macOS or Linux daemon milestones.
**Severity:** privacy defect. It defeats the thing KVN exists to prevent.

## What happens

`KVNVpnService` builds the tunnel with exactly one address and one route:

```kotlin
.addAddress(TUN_ADDRESS, TUN_PREFIX_LENGTH)   // 10.0.0.2/24
.addRoute(TUN_DEFAULT_ROUTE, TUN_DEFAULT_ROUTE_PREFIX)  // 0.0.0.0/0
```

`androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/KVNVpnService.kt:187-188`,
constants at `:377-380`.

Android's `VpnService` routes into the tunnel only what the route table it is
given covers. With no IPv6 address and no IPv6 route, IPv6 traffic is not
captured: it leaves over the physical interface, carrying the device's real
address.

So on any dual-stack network — most mobile carriers, most home ISPs now — a
destination reachable over IPv6 sees the user's real IP while the app reports
Connected. Happy Eyeballs *prefers* IPv6 when it is available, so this is the
common path rather than the rare one.

This is the exact failure the project's founding rule is about. `CLAUDE.md`:
"Existing VLESS clients expose an unauthenticated local SOCKS5 proxy, allowing
any app on the device to discover the VPN exit IP. KVN eliminates this
vulnerability by design." A v6 leak discloses the same fact by a different
route.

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

1. **Block it.** Add an IPv6 address and route to the builder so v6 enters the
   tunnel, where shoes has no v6 upstream and drops it. Closes the leak
   without carrying v6. This is the Android analogue of the daemon's reject
   routes.
2. **Carry it.** Route v6 into the tunnel and let shoes carry it to the proxy.
   The proxy server needs no v6 connectivity — VLESS carries the destination
   address in the protocol — and shoes' netstack already handles v6
   (`src/tun/stack_common.rs`). This is the real fix and is the same work as
   the desktop follow-up.

Option 1 is small and should not wait for option 2.

## Verify before and after

On a dual-stack network with the tunnel up, from the device:

```
curl -4 https://ifconfig.co     # must show the proxy's address
curl -6 https://ifconfig.co     # today: the real address. Must fail (1) or show the proxy (2)
```

## Related

- `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md`, section
  "IPv6, and why it is a follow-up rather than a constraint".
