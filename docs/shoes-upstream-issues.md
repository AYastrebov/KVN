# Engine issues found from KVN

What KVN's debugging found in [shoes](https://github.com/AYastrebov/shoes)
rather than in KVN, newest first. KVN pins shoes 0.10.4. The numbers are
permanent: code comments and other docs point at them. A fixed entry stays
for the reason behind a workaround KVN still carries.

| § | Issue | State |
|---|---|---|
| [15](#15-a-vless-uuid-must-be-version-4) | A VLESS UUID must be version 4 | Fixed in 0.10.2 |
| [14](#14-android-the-aars-consumer-rules-keep-nothing) | Android: R8 strips the callbacks | Fixed in 0.10.2 |
| [13](#13-a-blocked-tcp-connection-is-accepted-then-closed) | A blocked TCP connection is accepted, then closed | Fixed in 0.9.3 and 0.10.2 |
| [12](#12-a-stop-waits-forever-on-a-clients-open-stream) | A stop waits forever on an open stream | Fixed in 0.9.3 |
| [11](#11-sstp-the-host-header-ignores-sni_hostname) | SSTP: `Host` ignores `sni_hostname` | Fixed in 0.9.2 |
| [10](#10-android-libshoesso-doesnt-load-below-api-26) | Android: does not load below API 26 | Fixed in 0.10.2, not run there |
| [9](#9-macos-upgrading-the-daemon-in-place-can-leave-none-running) | macOS: an upgrade can leave no daemon | Fixed in 0.8.3 |
| [8](#8-macos-dns-is-not-restored-exactly) | macOS: DNS is not restored exactly | Fixed in 0.8.2 |
| [7](#7-a-rule-level-block-is-invisible-and-a-0-mask-is-not-what-it-reads-as) | A block is invisible; `/0` matches both families | **Open** |
| [6](#6-log-rotation-collides-with-the-hosts) | Log rotation collides with the host's | Worked around |
| [5](#5-download-throughput-per-connection) | Download throughput per connection | **Open**, not re-measured |
| [4](#4-the-tun-path-ignores-its-dns-config) | The TUN path ignores its `dns:` config | Fixed in 0.2.18 |
| [1–3](#1-to-3-a-dead-amneziawg-receive-path-that-reports-healthy) | A dead receive path reports healthy | Fixed in 0.2.17 |

## 15. A VLESS UUID must be version 4

`parse_uuid` checked the version and variant bits, so a config with a UUIDv7
id was refused, and the error repeated the id, which is a credential. Xray and
sing-box check neither, and Xray also takes a name of up to 30 characters.
0.10.2 accepts both; run against Xray 26.11.9 with a version 7 UUID and with
a name.

## 14. Android: the AAR's consumer rules keep nothing

The three callback interfaces (`SocketProtector.protect`,
`TrafficListener.onTrafficUpdate`, `StoppedListener.onStopped`) are called
from Rust by name and from nowhere in Kotlin. Without a keep rule R8 strips
them, the build says nothing, and at runtime no session connects. The AAR
ships `-keep class com.shoesproxy.** { *; }` since 0.10.2. KVN keeps its own
copy in `androidApp/proguard-rules.pro`.

## 13. A blocked TCP connection is accepted, then closed

The TUN stack answered every SYN before asking the rules where the connection
goes, so a blocked destination looked like a connection that was established
and then closed. Clients fall back to the next address when a connect *fails*,
not when one resets after succeeding: over a session that drops IPv6, Chrome
showed `ERR_CONNECTION_RESET` for every site with an AAAA record. Since 0.9.3
the SYN is reset wherever the rules decide by address alone.

KVN keeps its own half: a session that drops v6 gives the tunnel no v6
address, so apps never try it (`docs/known-issues-ipv6-leak.md`), and the
desktop refuses to connect through a daemon that old
(`docs/architecture/desktop.md`, "When there is no usable daemon").

## 12. A stop waits forever on a client's open stream

`shoesd`'s graceful shutdown waited for every gRPC connection to finish, and
the app holds its status streams open for as long as it runs. The revert of
routes and DNS comes after, so with KVN open a stop ended in the service
manager killing the daemon. Since 0.9.3 a stop gives open streams 2 s and then
drops them; observed on Fedora 44, with routes and DNS as before. KVN's MSI
and Linux packages still close KVN first, which spares the 2 s.

## 11. SSTP: the `Host` header ignores `sni_hostname`

`Host` came from the dialled address. KVN resolves the server's name before
the tunnel is up and hands shoes the literal, so a server that routes on
`Host` answered 404. Since 0.9.2 `Host` follows `sni_hostname`.

## 10. Android: `libshoes.so` doesn't load below API 26

The library referenced `mallopt`, which bionic exports only from API 26, so on
Android 7 `System.loadLibrary` threw `UnsatisfiedLinkError` although the AAR
declares `minSdkVersion` 21. KVN raised its `minSdk` to 26. 0.10.2 no longer
calls `mallopt`; nobody has run it below API 26.

Going back to 24 also means restoring the `SDK_INT < O` guard in
`VpnNotification.ensureChannel` and the `-v26` qualifier on `mipmap-anydpi`.

## 9. macOS: upgrading the daemon in place can leave none running

`launchctl bootstrap` right after a `bootout` can fail with status 5, which
left the new binary installed and no daemon running. Since 0.8.3 `install`
retries it, six attempts with the wait doubling from 250 ms.

## 8. macOS: DNS is not restored exactly

The daemon saved only the resolver list and wrote it back to both the `State:`
and `Setup:` keys, dropping the search domain and pinning one network's
resolvers on the next. Since 0.8.2 each key is recorded and restored whole;
`LiveTunnelTest` passes on macOS with every DNS key back as it was.

## 7. A rule-level block is invisible, and a `/0` mask is not what it reads as

**Open.** A config mistake presents as a tunnel that reports healthy and
carries nothing.

1. `AddressMask::from` keeps zero bits for both `0.0.0.0/0` and `::/0`, so
   either one matches every address of both families, and the first matching
   rule wins. A reader who writes `::/0 block` ahead of `0.0.0.0/0 allow`
   believes they wrote "drop v6, proxy v4" and has written "drop everything".
   KVN did, for 17 days (`docs/known-issues-ipv6-leak.md`).
2. A block is logged at debug level only, which published builds compile out.
   It took a packet capture to see that nothing left for the server.

Wanted, in order of value: one rate-limited `info!` or a `blocked` counter in
the stats; the `/0` semantics in `CONFIG.md`, with the idiom that does what
people mean (`0.0.0.0/1` + `128.0.0.0/1` is all of IPv4; there is no IPv6-only
pair, so "all of IPv6" is expressible only by coming after the IPv4 rule); and
refusing a rule list with a `/0` ahead of any other mask.

## 6. Log rotation collides with the host's

Since 0.5.2 the engine rotates its log at 4 MiB to `<path>.1`, with no way to
decline. KVN rotates the same file to the same name at 1 MiB, so its rotation
fires first and the engine's almost never does; when it does, one previous
segment is lost and nothing corrupts. What is left to do is on KVN's side:
drop its own rotation and accept an ~8 MiB pair, or keep both
(`docs/architecture/ios.md`).

## 5. Download throughput per connection

**Open, and not re-measured since 0.2.20.** Measured on 0.2.19 with a Pixel 10
and an AmneziaWG 3.1 peer 26 ms away: one stream reached about 56 Mbit/s on a
345 Mbit/s link, while four together reached 113–147. So the limit is per
connection, and it scales inversely with distance, as a `window / RTT` limit
does. The receive window was 93% full, which makes the reader behind it the
suspect rather than the window.

The upload half had the same shape and is fixed in 0.2.20: the stack dumped a
whole window into a 256-slot queue, dropped its own packets and read that as
congestion. It now applies backpressure, 56 → 156 Mbit/s for one stream.
shoes 0.5.0 reworked the TUN stack again, so take a new reading on a phone
before working from these numbers.

## 4. The TUN path ignores its `dns:` config

The block parsed and validated, and no TUN datapath used it, so a client that
configured DoH still sent the server's name through the system resolver. Fixed
in 0.2.18. Since then a DoH URL with a hostname needs `bootstrap_url`, which is
why KVN emits only IP-based ones.

## 1 to 3. A dead AmneziaWG receive path that reports healthy

One oversized datagram (`EMSGSIZE`) ended the receive loop for good (1), the
engine went on claiming to run and never called the stopped callback (2), and
the random-trailers heuristic blamed the configuration (3). KVN showed
"Connected" over a dead tunnel for nine minutes. Since 0.2.17 the loop survives
receive errors, and one that produces nothing else for about 5 s stops the
engine with a reason.

The follow-up on KVN's side is still open: show a degraded state when the
tunnel's ping keeps failing, instead of the last good value (`ROADMAP.md`).
