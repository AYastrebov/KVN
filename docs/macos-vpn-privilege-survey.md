# How other open-source macOS VPN clients get privileged network access

**Date:** 2026-09-04
**Why:** KVN's macOS desktop engine is blocked on a choice between the
Network Extension system extension (needs a paid team and Apple's approval)
and a root launchd daemon. This survey is the evidence for that choice.
Every claim links a primary source; unverified items say so.

## The headline

Fourteen clients, two mechanisms, and the split is not about quality — it is
about who has a paid Apple team and where the app is distributed.

| Mechanism | Who uses it |
|---|---|
| NE app extension (`.appex`, App Store only) | WireGuard, Tailscale (App Store), Outline, AmneziaVPN's App Store build |
| NE system extension (`.systemextension`, Developer ID) | Tailscale standalone, SFM (sing-box for Apple) |
| Root launchd daemon | Tunnelblick, OpenVPN Connect, Mullvad, Clash Verge Rev, Clash Nyanpasu, V2rayU 5, AmneziaVPN, `tailscaled` |
| Privileged helper (SMJobBless) launching a root core | ClashX.Meta |
| setuid core | Mihomo Party, Throne (ex-nekoray) |
| Nothing — run the app under `sudo` | Hiddify |

**Not one project in the proxy-client class ships a Network Extension
without a paid team.** SFM is the exception that proves the rule: it has the
entitlement, and it still had to leave the App Store. Its 1.14.0 changelog
says "Due to entitlement restrictions, SFM is no longer offered on the macOS
App Store; use the standalone version instead"
(https://sing-box.sagernet.org/changelog/).

## Tailscale ships both, and said why

Tailscale is the useful case because it maintains all three variants at once
(https://tailscale.com/kb/1065/macos-variants):

- App Store: NE app extension, sandboxed, runs as the user.
- Standalone (`macsys`, since v1.26): NE **system** extension, Developer ID,
  root but sandboxed, Sparkle updates.
- `tailscaled`: no NE at all, a launchd root daemon over `/dev/utun`.

The constraint that forces the pair, from their own blog
(https://tailscale.com/blog/standalone-macos): "Network Extension can be used
as part of a sandbox application distributed via the App Store, but is not
available for applications outside the App Store. Conversely, generic system
extensions can be used with applications outside of the App Store, but not
for applications inside it."

The reasons crawshaw gave for adding the sysext
(https://github.com/tailscale/tailscale/issues/718): it runs before login,
permits custom IPC, and can be signed with a Developer ID.

The sysext's cost is user friction. macOS blocks it on first launch until
approved in System Settings, and Tailscale carries open bugs about exactly
that: the approval button opens the wrong pane
(https://github.com/tailscale/tailscale/issues/13879), no prompt appears at
all (https://github.com/tailscale/tailscale/issues/13670), and an orphaned
App Store sysext blocks a later pkg install
(https://github.com/tailscale/tailscale/issues/17891).

Their own daemon variant is documented as "only recommended for unattended
installs managed by experienced macOS system administrators", and it does not
configure DNS at all — the user sets 100.100.100.100 by hand
(https://github.com/tailscale/tailscale/wiki/Tailscaled-on-macOS).

## Mullvad chose the daemon deliberately, on security grounds

Mullvad is fully open source, has a paid team, and still runs a root launchd
daemon rather than an NE. faern, 2022
(https://github.com/mullvad/mullvadvpn-app/issues/4151): "The network
extension has to be a separate process not running as `root`… will not be
able to modify the firewall rules… We want to keep a much higher security
bar on macOS." As of March 2026 they are "not currently committed to moving
to Network Extensions" but are investigating it.

That is the sharpest argument against the extension for a client that wants
a kill switch: an NE cannot touch `pf`.

## Tunnelblick moved the other way, away from setuid

Tunnelblick used a 4555 setuid `openvpnstart` until 3.5beta06 (2015), then
switched to a root launchd daemon
(https://github.com/Tunnelblick/tunnelblick.github.io/blob/master/cRlsNotesOld.html).
Its authors say plainly that they did not adopt NE because they "lack
expertise for Apple's proposed alternative"
(https://github.com/Tunnelblick/tunnelblick.github.io/blob/master/cTunTapConnections.html).
Notably, unsigned self-built Tunnelblick works: the mechanism needs no
Apple-granted anything.

## What the daemon camp actually implements

Consistent across Tunnelblick, OpenVPN Connect, Mullvad, AmneziaVPN and the
Clash family:

- **Install.** A `.pkg` postinstall (Mullvad, AmneziaVPN, OpenVPN) or
  `osascript -e 'do shell script … with administrator privileges'` (Clash
  Verge Rev, Nyanpasu, Mihomo Party, V2rayU) writes a plist to
  `/Library/LaunchDaemons` and `launchctl bootstrap system`s it. One password
  prompt at install, none per connect.
- **Device.** Kernel `utun`, opened by the daemon. OpenVPN's agent goes
  further and passes the descriptor back to the unprivileged client over
  `SCM_RIGHTS`
  (https://github.com/OpenVPN/openvpn3/blob/master/openvpn/ovpnagent/mac/ovpnagent.cpp),
  which is the closest analogue to what an NE hands a provider.
- **Routes.** Either `route add` / `ifconfig` (OpenVPN, wg-quick,
  AmneziaVPN's Xray path) or a raw `PF_ROUTE` socket (Mullvad, AmneziaVPN).
- **DNS.** Three approaches, in descending order of robustness:
  `SCDynamicStore` on `State:/` and `Setup:/Network/Service/*/DNS` with a
  watchdog that re-applies (OpenVPN, Mullvad, Tunnelblick, AmneziaVPN);
  `SCPreferences` with authorization (ClashX.Meta); and shelling out to
  `networksetup` (wg-quick, Clash Verge Rev, Nyanpasu, Mihomo Party). The
  `networksetup` route is visibly the weakest — Nyanpasu's DNS has been
  broken since macOS 14.3 with an open "help wanted" issue
  (https://github.com/libnyanpasu/nyanpasu-service/issues/26).
- **IPC.** A Unix socket in every case, carrying JSON (Clash Verge Rev),
  HTTP (OpenVPN, Nyanpasu), gRPC (Mullvad), tab-separated commands
  (Tunnelblick) or QtRemoteObjects (AmneziaVPN). Peer credentials via
  `getpeereid` is the Tunnelblick and `tailscaled` authentication story.

## The security lesson from the same camp

A root daemon behind a socket is an attack surface, and this cohort has the
scars:

- **CVE-2026-9560** in OpenVPN Connect 3.5.1–3.8.1: shell-metacharacter
  injection through the agent's own IPC, fixed in 3.8.2 (May 2026)
  (https://openvpn.net/connect-docs/macos-release-notes.html).
- Mihomo Party's helper socket was world-writable and unauthenticated before
  1.8.1 (unconfirmed; from a search summary, not source).
- Clash Verge Rev authenticates with an HMAC keyed on a **hard-coded app id**
  plus a timestamp
  (https://github.com/clash-verge-rev/clash-verge-service/blob/main/src/service/ipc.rs),
  which any local process can reproduce.

Whatever KVN does here, the socket needs peer-credential checks and no shell
interpolation of anything that crossed it.

## What this means for KVN

1. The daemon path is the majority choice and is not a compromise — Mullvad
   picked it over an NE it could have had.
2. It works with no paid Apple team, no entitlement request, and no
   notarization for local use. Tunnelblick's unsigned builds prove that.
3. The engine half is close to free: shoes already has a macOS `utun` arm
   (`src/tun/mod.rs`) and `shoes::control`, and ships a `macos-arm64` binary.
   The unbuilt half is what shoes deliberately does not do — routes, DNS,
   and the privileged install.
4. shoes' own roadmap item 4 is exactly this daemon, so the work is shared
   with Linux and Windows rather than spent only on macOS.
5. The NE path is not wasted if the entitlement arrives later: the
   `ShoesTunnel` package already carries the provider, and Tailscale's
   three-variant repo shows the two can coexist behind one UI.

**Not verified:** shoes' macOS `utun` path has never been run
(`docs/MACOS.md` in the shoes repo), under either mechanism.
