# shoes — issues to fix upstream

Findings from KVN debugging that belong in the shoes repo, not here. Written
2026-08-29 against **shoes 0.2.16** (Android AAR, `arm64-v8a`, in-process JNI).
Each section carries its own status note; **KVN pins shoes 0.10.4** as of
2026-12-10, and only §8 to §10 and §12 to §14 have been measured against a
recent release (0.8.2, 0.8.3, 0.9.0, 0.9.2, and §12 again on 0.9.3).

> **Resolved upstream in shoes 0.2.17** (2026-08-31). All three issues were
> fixed: the receive loop classifies recv errors and continues (`EMSGSIZE`
> additionally shrinks the trailer window); a socket producing nothing but
> errors for ~5 s stops the engine with a reason (stopped callback on
> iOS/macOS, `shoes_get_last_error` on Android) instead of playing dead-but-
> healthy; and the trailer-flip hint is suppressed when nothing was received
> at all. The KVN-side follow-ups at the bottom remain open.

Peer for reproduction: `docker-amneziawg` (`ghcr.io/ayastrebov/docker-amneziawg`,
`AWG_VERSION=3.1`, kernel module datapath), UDP endpoint on a public host,
client on a Pixel 10 over WiFi.

---

## 15. A VLESS UUID must be version 4

> **Fixed in shoes 0.10.2** for VLESS clients (`src/kvn/user_id.rs`), and run against
> Xray 26.11.9 with a version 7 UUID and with a name. Found 2026-12-07 on the `kvn`
> branch, at 0.10.1, which was never published.

**Severity: high** for whoever has such a UUID: `parse_uuid` (`src/uuid_util.rs`)
checks the version and variant bits, so the whole config is refused. Xray and
sing-box check neither, and UUIDv7 ids are in use. Xray also takes a name of up to
30 characters in place of a UUID, which 0.9.5 did and this does not. The error
repeats the id, which is a credential.

**Wanted:** 0.9.5's `parse_uuid` and `parse_user_id`.

---

## 14. Android: the AAR's consumer rules keep nothing, so R8 strips the callbacks

> **Fixed in shoes 0.10.2**, whose consumer rules are the wanted one. Found
> 2026-10-31 in trial R8 builds of KVN against the 0.9.0 AAR; the 0.9.2 AAR ships the same `proguard.txt`. KVN carries the rule in its own
> `androidApp/proguard-rules.pro` since 2026-11-01, so other hosts are the
> ones still exposed.

`android/consumer-rules.pro`, which becomes the AAR's `proguard.txt`, says
"No ProGuard rules needed — the library exposes only JNI native methods and a
Kotlin object with external fun declarations". That holds for `ShoesNative`'s
`native` methods, which AGP's default rules keep by name. It misses the three
callback interfaces: `SocketProtector.protect(int)`,
`TrafficListener.onTrafficUpdate(long, long)` and
`StoppedListener.onStopped(long, String)` are called from Rust by name
(`env.call_method(…, "protect", "(I)Z", …)` in `src/ffi/android.rs`) and from
nowhere in Kotlin, so a shrinker sees them as unused. With R8 on and only the
default rules, all three were stripped from the interfaces and from the host's
lambda wrappers, and the build said nothing. The host fails at runtime: every
`protect` call fails, so no session connects; traffic counters stay at zero;
an engine death is never reported.

**Wanted:** ship the rule in the consumer rules, so every host gets it with
the AAR, and drop the comment:

```
-keep class com.shoesproxy.** { *; }
```

## 13. A blocked TCP connection is accepted, then closed

> **Fixed in shoes 0.9.3, and again in 0.10.2.** The `kvn` branch did not have the
> fix at first; `src/kvn/refusal.rs` there is the new one, with a test that sends
> SYNs through a TUN server. The rest of this note is about 0.9.3.
>
> **Fixed in shoes 0.9.3** (shoes PR 141; found 2026-11-01 against 0.9.2 on
> Android). The TUN now resets the SYN wherever the rules decide by address
> alone, so the private-range deny rules refuse at the handshake too. KVN
> keeps its own half: a session that drops v6 gives the tunnel no v6
> address, so apps never try v6 (`docs/known-issues-ipv6-leak.md`). Not yet
> observed from KVN on 0.9.3.

The TUN stack (`src/tun/stack_common.rs`) answers every SYN with a SYN-ACK
and only then hands the connection to `handle_tcp_connection`, which asks the
rules where it goes; on `ConnectDecision::Block` it drops the stream, and the
app sees a connection that was established and then closed. Clients fall back
to the next address on a connect that *fails*, not on one that resets after
succeeding, so a blocked destination breaks the app instead of steering it:
over a session whose config ends in `::/0 block`, Chrome showed
`ERR_CONNECTION_RESET` for every site with an AAAA record. The block is
logged at debug level, so a release build logs nothing.

**Wanted:** where the rules decide by address alone, decide at the SYN and
leave it to smoltcp's reset, as the stack already does for an unmapped
fake IP and at the connection limit. A rule that can match by hostname
(sniffed SNI, a rule set) before the first address match keeps today's
path, since only the accepted connection can tell.

## 12. A stop waits forever on a client's open stream

> **Fixed in shoes 0.9.3** (shoes PR 142; found 2026-11-01 against 0.9.2 on
> Windows 11). A stop now gives open streams 2 s (`service::STOP_GRACE`) and
> then drops the server, so the revert runs with KVN open; the Windows
> `install` waits the longer of the start and stop hints plus 10 s. KVN's
> MSI and Linux packages still close KVN first, which costs nothing and
> spares the 2 s. Observed on Fedora 44 on 2026-11-01: with KVN open and
> connected over AmneziaWG, `systemctl restart shoesd` logged "open streams
> did not end within 2s of the stop; dropping them" 2.00 s after SIGTERM,
> the session reverted, and the unit stopped cleanly 2.05 s after the
> signal, with routes, v6 routes and DNS as before the connect.

`service::serve` ran tonic's `serve_with_incoming_shutdown`, whose graceful
shutdown stops accepting and then waits for every connection to finish.
`WatchStatus`, `WatchStats` and `WatchLogs` never finish while their client
lives, and the desktop app holds the first two for as long as it runs. The
supervisor reverts the session only after `serve` returns, so with KVN open:

- **Windows:** the SCM sees StopPending until it gives up. A KVN upgrade's
  `shoesd install` waited 15 s for the old service and failed with exit 6,
  "the shoesd service is StopPending, not Stopped, after 15s"; it went
  through once KVN was closed. At system shutdown the SCM kills the process
  instead, so the revert never runs, and the persistent NRPT rule lasts until
  the next boot's recovery.
- **macOS and Linux:** launchd and systemd end a SIGTERM that does not finish
  with SIGKILL, skipping the revert the same way.
- **Every platform:** the app's own "update the system helper" runs `shoesd
  install` while KVN is connected to the daemon, which is exactly this case.

A second, smaller mismatch: `install`'s wait for STOPPED (`SERVICE_WAIT`, 15 s)
was shorter than the 20 s `STOP_HINT` the service gives the SCM, so it could
fail on a stop still inside the budget the service had asked for.

**Proposed fix:** a stop gives open streams a short grace period (2 s) and then
drops the server. The connections close, the streams end at the client as a
transport error (which clients already treat as the daemon going away), and
the revert runs. `SERVICE_WAIT` becomes the longer of the start and stop
hints plus 10 s. A test in `service.rs` holds a `WatchStatus` stream open
across a stop.

## 11. SSTP: the `Host` header ignores `sni_hostname`

> **Landed in shoes 0.9.2** (2026-10-31, PR 137): `Host` names the server
> the certificate is checked against, `sni_hostname` when set. Found the same
> day in review of KVN's SSTP support, against 0.9.1, and never seen against
> a live server. KVN pins 0.9.2 and needed no change of its own: it already
> writes the hostname as `sni_hostname`.

**Severity: medium**: a server that routes on `Host` is unreachable from
Android and desktop.

`SstpConnector::new` (`src/sstp/connector.rs`) writes the `SSTP_DUPLEX_POST`
request's `Host` from the hop's `address`: the name when it is one, the
literal otherwise. `tls.sni_hostname` sets only the TLS name. KVN resolves
the proxy's hostname itself before the tunnel is up and hands shoes the
literal (`withResolvedHost`, see `ResolvedHost.kt` for why), keeping the
name only as `sni_hostname`. So Android and desktop send
`Host: 203.0.113.7`, while iOS, which does not resolve first, sends the
name. A reverse proxy in front of RRAS or accel-ppp, or IIS with several
sites, answers that with a 404, which shoes reports as camouflage.

Fix in shoes: take `Host` from `sni_hostname` when it is a name, as the
`tls` client's SNI already is, and from the address only when it is not
set. KVN cannot work around it: giving shoes the hostname makes it resolve
the name through a system resolver that points into the tunnel.

## 10. Android: `libshoes.so` doesn't load below API 26

> **Fixed in shoes 0.10.2**, which does not call `mallopt`; not run below API 26.
> Found 2026-10-28 on an API 24 emulator with shoes 0.8.3. KVN raised `minSdk` to
> 26 instead of waiting for a fix.

**Severity: medium**: the AAR declares `minSdkVersion` 21 and its `.so` files
carry an API 21 ident note, but on Android 7.0 and 7.1 the library fails to
load, so any app on it dies at startup:

```
java.lang.UnsatisfiedLinkError: dlopen failed: cannot locate symbol "mallopt" referenced by ".../lib/arm64-v8a/libshoes.so"
```

`src/memory.rs`, `release_to_os()`, declares `mallopt` in an `unsafe extern
"C"` block and calls `mallopt(M_PURGE_ALL, 0)` on the tunnel shutdown path.
That makes a non-weak reference (`GLOBAL UND mallopt` in all three ABIs),
and bionic exports `mallopt` only from API 26: the NDK's libc stubs define it
at 26, not at 21 to 25. The comment there expects an older bionic to return
0 for the unknown parameter, but below 26 the symbol itself is missing. The
library's other undefined symbols that old stubs lack (`getrandom`,
`sdallocx`, `OPENSSL_memory_*`) are weak, so they don't stop the load.

Fix: look `mallopt` up at runtime (`dlsym(RTLD_DEFAULT, "mallopt")`) and skip
the purge when it's absent, or skip the call below API 26. Then API 21 is
true again, and KVN can go back to `minSdk` 24 with the pin bump. Going back
also means restoring two things the raise to 26 removed: the
`SDK_INT < O` guard in `VpnNotification.ensureChannel`, and the `-v26`
qualifier on `mipmap-anydpi`, whose adaptive icons need API 26.

---

## 9. macOS: upgrading the daemon in place can leave none running

> **Resolved upstream in shoes 0.8.3** (2026-10-27, AYastrebov/shoes#112):
> `install` retries `launchctl bootstrap` while it answers status 5, six
> attempts with the wait doubling from 250 ms. Found 2026-10-27 upgrading
> `shoesd` 0.8.1 to 0.8.2 with `sudo shoesd install`.

**Severity: medium** — an upgrade over a running daemon can end with the new
binary installed and no daemon at all, and the app then offers a fresh
install as though none existed.

`install.rs` (macOS) runs `launchctl bootout system/com.shoesproxy.daemon`,
ignoring its result, and then `launchctl bootstrap system <plist>` straight
away. Observed: the first run failed with `Bootstrap failed: 5: Input/output
error` after the bootout had removed the old job; the second failed the same
way with `launchctl print` already reporting no such service; the third
succeeded. So the job disappearing is not the condition launchd waits on, and
polling for it alone would not have helped the second attempt.

**Fix:** retry `bootstrap` on exit status 5 for a few seconds with a short
backoff, and report the last error only if it never succeeds. Worth a
`launchctl print` afterwards so a failed install says "installed, not
running" rather than leaving it to be discovered.

---

## 8. macOS: DNS revert loses everything but the resolvers, and pins `Setup:`

> **Resolved upstream in shoes 0.8.2** (2026-10-26, AYastrebov/shoes#110).
> Found 2026-10-26 on the first live macOS desktop run, against 0.8.1.
> Verified 2026-10-27: `LiveTunnelTest` passes on macOS with every DNS key
> back exactly. Record:
> `docs/superpowers/plans/notes/2026-10-26-macos-daemon-live-run.md`.

**Severity: high** — every session on macOS leaves the host's DNS
configuration changed after a clean stop, and the change outlives the network
it was made on.

`host/macos/mod.rs` `read_dns` saves `DnsState::servers(...)` alone, read by
`DnsStore::read` from `State:/Network/Service/<primary>/DNS`. On revert,
`DnsStore::write` writes that list to **both** `State:` and `Setup:` as a
dictionary holding only `ServerAddresses`. Observed on a DHCP Wi-Fi service:

| key | before | after stop |
|---|---|---|
| `State:…/DNS` | `ServerAddresses` + `DomainName` | `ServerAddresses` only |
| `Setup:…/DNS` | `ServerAddresses` = empty array | the `State:` resolvers |
| `State:/Network/Global/DNS` | `SearchDomains`, `__IF_INDEX__` | neither |

The search domain is gone until the lease renews, and `Setup:` — the user's
configuration, which overrides DHCP — now pins the resolvers of the network
the session ran on, so the Mac keeps asking them on the next network it joins
until preferences are next applied.

**Fix:** what the Linux arm does for `resolv.conf` (`DnsState`'s byte
replay): record each key separately — its whole dictionary, or that it was
absent — and restore exactly that. While connected, writing only
`ServerAddresses` into a copy of each existing dictionary rather than
replacing it would also keep `DomainName` / `SearchDomains` in force for the
session. `DnsState` would need a field for the two dictionaries (serialised
as plists or JSON), so a revert record from 0.8.1 has to keep loading.

---

## 7. A rule-level block is invisible, and a `/0` mask is not what it reads as

> **Open.** Found 2026-10-23 on the first live desktop run, against
> **shoes 0.8.0** (`shoesd-linux-x86_64`).

**Severity: medium** — a config mistake presents as a tunnel that reports
healthy and carries nothing, and the engine's own log says nothing about it.

Two facts of `src/address.rs` / `src/client_proxy_selector.rs` combined:

1. `AddressMask::from` keeps zero bits for `0.0.0.0/0` — the comment says so:
   "even if it's IPv6, we want this rule to match it" — and, by the ordinary
   arithmetic, for `::/0` as well. So both spellings mean "any address of
   either family", and `match_rule` returns the first rule whose mask matches.
   `CONFIG.md` documents neither: a reader who writes `::/0 block` ahead of
   `0.0.0.0/0 allow` believes they have written "drop v6, proxy v4" and has
   written "drop everything". KVN did exactly that for 17 days.
2. When a rule blocks a TUN connection, the only log line is
   `debug!("Found matching mask for …")` in `match_rule`, and the published
   binaries are built with `log`'s `release_max_level_info`, so it does not
   exist. The TUN side accepts the SYN and resets after the first payload; the
   daemon logs nothing; `WatchStats` counts nothing. It took a packet capture
   on both sides of the daemon to see that no packet ever left for the proxy.

**Suggested fixes, in order of value:**

1. **Say it when a rule blocks.** One `info!` the first time a destination is
   blocked (rate-limited per destination or per rule), or a `blocked`
   counter in `shoes_get_stats()` / the daemon's `Stats`, so a client can show
   "N connections refused by rules" instead of Connected.
2. **Document the `/0` semantics in `CONFIG.md`**, and the one idiom that
   does what people mean: `0.0.0.0/1` + `128.0.0.0/1` is "all of IPv4" (two
   /97 masks over the IPv4-mapped range, matching no native v6 address).
   There is **no** IPv6-only pair in this representation — `::/1` matches the
   mapped range too, so `::/1` + `8000::/1` covers the whole 128-bit space,
   v4 included, and placed before an IPv4 allow it reproduces the block-all
   failure. "All of IPv6" is expressible only by ordering: the IPv4 rule
   first, then `::/1` + `8000::/1` (or `::/0`) for what is left. Or add a
   spelling that means it, e.g. `ipv4` / `ipv6` keywords in `masks`.
3. **Consider refusing a config whose rule list has a `/0` mask before any
   other mask**, at load time, the way unknown fields are refused since 0.7.0:
   every rule after it is dead, which is never what was meant.

---

## 6. FFI log rotation collides with the host's

> **Landed in shoes 0.5.2** (2026-10-10, PR 47), and none of the three
> accommodations below were taken: rotation is unconditional, the cap is
> 4 MiB, and the suffix is `.1` — the name KVN already uses. KVN pins 0.9.3
> and still rotates at 1 MiB on both platforms, so the host's rotation fires
> first and the engine's almost never does. The cost of the rare case where it
> does is one lost previous segment; nothing corrupts, because a rename does
> not invalidate the writer's open handle and KVN re-points the engine
> immediately after. **The remaining work is on the KVN side**, not here:
> delete the host's rotation and accept the engine's ~8 MiB pair, or keep the
> tighter cap and accept two mechanisms for one job. See the Network
> Extension section of `docs/architecture/ios.md`.

**Severity: medium**, written as a heads-up before the change landed.

shoes' FFI log sink appends without bound: `setup_log_file`
(`src/ffi/common.rs:103`) is `OpenOptions::new().create(true).append(true)`,
and the 32 MiB `FileLogWriter` rotation in `src/logging.rs` serves only the
CLI `-l` path. So the host has to cap the file, and KVN now does — two 1 MiB
segments, `shoes.log` renamed to `shoes.log.1` and the engine re-pointed with
`shoes_set_log_file`.

ROADMAP.md ("Open") proposes moving that rotation into Rust: *"on iOS an App
Group log outlives the process… Size-capped rotation in Rust, one `.1` kept,
is small"*. If that ships as described, both sides rotate the same file, and
**the planned `.1` suffix is the exact name KVN already uses** — shoes would
rename `shoes.log` → `shoes.log.1` over a segment KVN wrote, and KVN's next
rotation would delete the one shoes just produced.

**What would help, in order of preference:**

1. Leave rotation to the host and say so in `MOBILE.md`. The host knows its
   own storage budget and is the only side that can present or export the
   result; shoes capping it as well is two mechanisms for one job.
2. If it does land in Rust, make it opt-in — a size argument to
   `shoes_set_log_file`, zero meaning "never rotate" — so a host that already
   rotates can decline.
3. Failing both, pick a suffix that is not `.1` (`.old`, as the CLI path
   already uses) and announce it in the changelog. That turns a silent
   double-rotation into a name KVN can simply stop colliding with.

~~There is no rush: KVN is correct against 0.2.20 and will stay correct until
this lands.~~ It landed in 0.5.2, as option 3's opposite — see the note at the
top of this section.

---

## 5. Per-connection throughput caps far below the configured windows

> **Not re-measured since 0.2.20.** shoes 0.5.0 put a performance pass through
> the TUN stack, the UDP tunnels and the relay (PRs 25, 33, 34, 36, 38 —
> `docs/specs/2026-10-01-tunnel-throughput-and-latency.md` upstream), batching
> smoltcp ingress, giving the stack thread a real wakeup, parking idle sockets
> and deepening the UDP ingress queue. That work was measured on Linux in
> Docker against sing-box, not on a phone over AmneziaWG, which is the
> configuration below. Whether the download ceiling recorded here survived it
> is unknown, and the reading has to be retaken before anything in this
> section is treated as current.

> **Diagnosed 2026-09-01 with upstream instrumentation** (`ab0371a`, CI run
> 33508291008). The loss is shoes' own, on the **outbound** queue: a 4-stream
> download at 84.8 Mbps dropped `out=6947/130842` (5.31%, and 10.9% in the
> worst 5 s window) at `netstack.rs:380`'s `try_send` into the 256-slot
> `ip_to_tunnel` channel, while idle baseline was `out=0/260`. On a download
> those packets are ACKs. Two doors closed at the same time: the receive
> window is *not* the lever (`peak_recv_queue=977520`, 93% of the 1 MiB — the
> reader is behind, not the window small), and the send buffer is not either
> (`peak_send_queue=40788`, 16% of 256 KiB). Follow-up brief:
> `docs/shoes-agent-prompt-awg-outbound-drops.md`.
>
> **Drain timing measured 2026-09-01** with `58f84d1`'s counters. `lock_us` is
> closed (2.8 µs/pkt, 3.2% of wall). The loop is not starved: `drain` runs at
> 11,410/s against 11,885/s offered — 96% — and the ~475/s deficit equals the
> ~506/s drop rate, so the drops are the shortfall packet for packet. At one
> stream `drain` matches offered exactly and nothing is dropped. `send_us` is
> the largest measured cost at 31.4 µs/pkt under load (44.3 single-stream)
> against 15.0 µs on loopback, but at an 84 µs/pkt budget it leaves ~40 µs
> unaccounted, so a scheduling residue remains. Readings:
> `docs/shoes-agent-reply-drain-timing-readings.md`.
>
> **`e7819ea` counters, 2026-09-01.** The residue was `recv_us` (59% of loop at
> load, 92% single-stream); `unscheduled_us` is 1.1 µs/pkt, so the loop is not
> descheduled, and `encap_us` at 5.9–7.2 µs/pkt is *cheaper* than the 8.9 µs
> benchmark. `send_us` at 28.7–34.1 µs/pkt against a 6.1 µs loopback syscall is
> the remaining anomaly. **Separately, on an emulator the drain loop stops
> permanently under a 4-stream load** — every drain-side counter frozen while
> `out=` climbs and each new packet is dropped 1:1, the tunnel carrying zero
> bytes, and the app still reporting Connected. Reproduced twice; does not
> self-recover. Readings:
> `docs/shoes-agent-reply-unscheduled-readings.md`.
>
> **Next measurement:** the per-flow ceiling is *not* explained by the outbound
> drops — at single stream those are exactly zero and throughput is still
> 35.9 Mbps. With the 1 MiB receive window 93% full, the reader is behind, and
> the unexamined link is the 32 KiB `ctrl.recv_buf` ring between smoltcp and
> the async reader (`netstack.rs:474/584/754`). Brief:
> `docs/shoes-agent-prompt-receive-ring.md`.
>
> **Stall localised 2026-09-01** with `71f956b`. `turns`/`sends` put the park in
> the **send**, not the receive: `sends` one ahead of `drain`, `send_us` growing
> at wall-clock rate (87% of loop), `recv_us` frozen. The new 5 s UDP-send
> timeout converts the indefinite park into a counted error and the loop resumes
> at one packet per 5 s, and the flush-timeout line is visible in release. What
> is still missing is escalation: 6.5 minutes into a tunnel carrying zero bytes,
> with sends timing out every 5 s and handshakes failing, nothing stopped the
> engine and the app still showed Connected. Emulator only; never reproduced on
> the Pixel. Readings:
> `docs/shoes-agent-reply-stall-localised.md`.

> **Upload half resolved upstream in shoes 0.2.20** (2026-09-02). The outbound
> drops recorded above were not a symptom of the download problem — they were
> the upload defect, seen from the other side. smoltcp dumps an opened send
> window into the 256-slot `ip_to_tunnel` channel in one poll, the channel
> overflows, and the stack's own dropped segments read back to Cubic as path
> congestion; the 256 KiB send buffer was pinned precisely *because* raising it
> measured worse, which is that feedback loop. The fix is backpressure, not a
> bigger queue: `transmit` refuses tokens past the channel's free slots, the
> send window scales per platform (512 KiB Android), and the endpoint UDP
> socket asks for real buffers and rides out transient `ENOBUFS`. Upstream
> measured single-stream upload 56 → 156 Mbit/s at 24 ms with zero drops at
> every window size. **Also fixed:** the watchdog blindness this doc's stall
> note asked for — demand is now counted at the netstack's push site instead of
> inside the drain loop that can stall, so a stalled loop no longer reads as an
> idle tunnel. Details: `docs/shoes-agent-reply-upload-window-fix.md`.
>
> **Still open: the per-flow download ceiling.** Upstream's desktop client gets
> line rate on download and does not reproduce it; the receive-ring
> instrumentation asked for in `docs/shoes-agent-prompt-receive-ring.md` has
> not been built, and the ~700 lines of Android instrumentation that produced
> the readings above were removed in 0.2.20. Device measurement on the 0.2.20
> AAR has not been taken yet.

**Severity: high** (a 345 Mbit/s link delivers 62/49 through the tunnel).
Measured 2026-09-01 on shoes **0.2.19**, Pixel 10 / Android 17 / arm64-v8a,
AmneziaWG 3.1 peer in Denmark, 26 ms to the endpoint.

The tunnel is **not** slow in aggregate — the limit is per connection, and the
two directions are limited by different things.

| streams → `mirrors.dotsrc.org` (DK, short leg from the exit) | throughput |
|---|---|
| 1 | 55.8 – 58.3 Mbit/s |
| 2 | 110.6 Mbit/s |
| 4 | 113.3 Mbit/s (one run 147.2) |

Per-flow download scales inversely with distance from the exit — 55.8 (DK),
28.1 (Hetzner NBG), 26.0 (Hetzner HEL) — so it is a `window / RTT` limit, not
a fixed pipeline cap. But the implied effective window is only ~150–210 KiB
where Android is compiled for 1 MiB, which at ~30 ms should permit far more.
Sampling `/proc/net/dev` every 500 ms shows the flow oscillating between 17
and 46 Mbit/s (loss-driven congestion control), while the direct path to the
same server is a flat 117 Mbit/s.

Upload is the simpler half: 256 KiB ÷ 44 ms = 47.7 Mbit/s against 49 measured
— the send buffer, exactly the figure `buffer_sizing.rs` already records, and
which that module says is not known to be well-sized.

**Ruled out by measurement:** CPU (never above 1.14 of 8 cores; busiest thread
`shoes-smoltcp-d` at 12.7% of one core); a global or shared cap (aggregate
reaches 113–147 Mbit/s); build misconfiguration (`network-extension` is not a
default feature and `build-android.sh` sets only `control-stats`, so the 1 MiB
window is genuinely compiled in); and the exit VPS as the per-flow cause (the
same VPS carries the 113–147 Mbit/s aggregate).

**Prime suspect:** the `assembler-max-segment-count-32` ceiling that
`default_remote_rx_window_size` already documents as unmeasured on a lossy
path. A 1 MiB window holds ~900 segments in flight; past 32 holes smoltcp
drops the arriving segment without a duplicate ACK, so recovery waits out an
RTO. ROADMAP.md lists exactly this benchmark as missing — this is a real
mobile path that appears to hit it.

Full brief for an agent working in the shoes repo:
`docs/shoes-agent-prompt-awg-throughput.md`.

---

## 4. The TUN path ignores its `dns:` config entirely

**Severity: medium** (a documented privacy feature silently does nothing).
Found 2026-08-31 by code reading against shoes 0.2.17; not a device repro.

> **Resolved upstream in shoes 0.2.18** (2026-08-31). The TUN session now
> resolves through its `dns:` block — client-chain hostnames, UDP
> destinations, and the WireGuard/AmneziaWG endpoint's re-resolution on
> tunnel rebuilds (a rebind reuses the already-resolved address). Both
> constraints below were honoured: DNS upstream sockets go through the
> socket protector, and a hostname DNS URL without `bootstrap_url` is
> rejected at validation in TUN configs while IP-address URLs need no
> bootstrap. The KVN-side iOS gap (hardcoded 1.1.1.1 in
> `makeNetworkSettings` instead of the dropdown's `ip`/`secondaryIp`) was
> closed the same day: the app writes `dns-servers.txt` beside the config
> and the extension advertises it.

A TUN entry accepts a `dns:` block — it parses, validates, and
`prepare_from_config` even builds the resolvers into the `DnsRegistry`. But
no TUN datapath ever uses them:

- `control::run_prepared` calls `run_tun_from_config(tun_config, …)` without
  consulting the registry (`dns_registry.get_for_server` feeds only the
  TCP/QUIC listeners loop above it).
- `tun::start_tun_server(config, _resolver)` declares the resolver parameter
  unused (`src/tun/mod.rs:478`).
- `run_tun_from_config` hardcodes `Arc::new(NativeResolver::new())`
  (`src/tun/mod.rs:568`).

So a mobile client that configures DoH so the proxy or WireGuard endpoint
hostname does not leak over plaintext UDP:53 gets the system resolver anyway,
on every platform. For WireGuard/AmneziaWG the leak repeats mid-session: the
endpoint is re-resolved on the rebind after a network change, not only at
start.

**Suggested fix:** thread the per-server resolver into the TUN path — the
plumbing exists and stops one call short. Two constraints:

1. **DNS upstream sockets must go through the socket-protector path** the
   proxy connection uses. An embedder excludes the *proxy* IP from the TUN
   routes; the DoH server's IP is not excluded, so an unprotected DoH socket
   routes into the TUN the engine is serving and resolution deadlocks. This
   is the part that makes the fix real rather than mechanical.
2. IP-based DoH URLs (`https://1.1.1.1/dns-query`) must keep working without
   any bootstrap resolution — they are what a client emits to avoid the
   chicken-and-egg.

---

## 1. `EMSGSIZE` permanently kills the AmneziaWG receive path

**Severity: high.** One oversized inbound datagram silently disables the tunnel
for the rest of the session. The engine keeps claiming to run.

### What happens

Six seconds after a successful connect, with the tunnel already carrying
traffic:

```
20:55:39.245 E shoes: AmneziaWG UDP recv error, stopping decapsulate loop: Message too long (os error 90)
```

`os error 90` is `EMSGSIZE`. After this line, **no inbound packet is ever
processed again**. The send path keeps working, so the failure is invisible
from the outside:

```
20:56:17.818 W shoes: HANDSHAKE(REKEY_TIMEOUT)      ← then every ~5s, forever
20:57:09.678 E shoes: CONNECTION_EXPIRED(REKEY_ATTEMPT_TIME)
20:57:24.036 W shoes: AmneziaWG: no handshake after 221 packets; retrying with random trailers off.
20:57:39.045 W shoes: AmneziaWG: no handshake after 224 packets; retrying with random trailers on.
```

Client-side byte counters over the following 41 seconds — upload climbs,
download is frozen at the byte it stopped on:

| t | up | down |
|---|---|---|
| 0:06 | 2.26 KB | 3.52 KB |
| 0:47 | 7.92 KB | 3.52 KB |

### The peer's view confirms it is one-directional, not a network drop

Sampled `awg show wg0 dump` on the server across 30 s while the client was in
this state:

```
peer=+d5PG3CI5HIN endpoint=... last_hs=1788029739 rx=91475002 tx=1138122318
peer=+d5PG3CI5HIN endpoint=... last_hs=1788029739 rx=91475446 tx=1138124477
peer=+d5PG3CI5HIN endpoint=... last_hs=1788029739 rx=91475742 tx=1138126307
```

- `rx` climbing — the server **is** receiving the client's handshake initiations.
- `tx` climbing — the server **is** sending responses back.
- `last_hs` frozen — no handshake ever completes, because the client never
  reads the responses.

`last_hs = 1788029739` is `18:55:39Z` = `20:55:39` local — **the same second as
the `EMSGSIZE` line**. The last successful handshake is the moment the receive
loop died. Nothing recovers it; only tearing the tunnel down and reconnecting
does, which is what eventually fixed it (`last_hs` then advanced normally).

### Why the datagram was oversized (probable, not confirmed)

The client is configured `mtu: 1280`; the server's `wg0.conf [Interface]` sets
no `MTU`, so it transmits at the AmneziaWG default of 1420. If the receive
buffer is sized from the *local* configured MTU, a normal 1420-byte packet from
a correctly-configured peer overflows it.

This is worth stating as a protocol invariant regardless of the specific cause:
**a peer's MTU is not under the local endpoint's control.** A WireGuard-family
implementation has to accept any UDP datagram the peer chooses to send, up to
the 65535 limit. Sizing the receive buffer from local config makes the client
fail on a peer that is doing nothing wrong.

### Suggested fixes, in order of value

1. **Size the receive buffer independently of the configured MTU** — large
   enough for any legal UDP datagram. This is the actual fix.
2. **Never let a single `recv` error terminate the loop.** Log, drop the
   packet, continue. A transient `EMSGSIZE`/`ECONNREFUSED` on a UDP socket is
   not a fatal condition.
3. **If the loop does terminate, the engine must stop** — see issue 2.

---

## 2. The engine reports healthy while it is deaf

**Severity: high**, and independent of issue 1's root cause.

When the decapsulate loop stopped:

- `shoes_is_running()` kept returning **true**.
- The `ShoesStoppedCallback` registered via `shoes_start_with_fd` (0.2.16)
  **never fired**.

From the embedder's side the tunnel is indistinguishable from a working one, so
KVN displayed "Connected" over a dead tunnel for nine minutes. The pushed
stopped-callback added in 0.2.16 is exactly the mechanism that should cover
this and does not, because the engine considers itself running.

**Suggested fix:** treat loss of the receive path as engine death. Either
recover it, or tear the session down and invoke the stopped callback with a
reason (`"amneziawg receive loop terminated: <err>"`). A half-dead engine is
worse than a stopped one — the embedder can react to a stop, but cannot detect
this.

---

## 3. `random_trailers` auto-flip misattributes the failure

**Severity: low** (diagnostic quality).

The recovery documented in `docs/shoes-engine.md` — flipping `random_trailers` after 15 s
without a handshake — fired repeatedly here:

```
AmneziaWG: no handshake after 221 packets; retrying with random trailers off.
If this is what fixes the tunnel, set random_trailers to match the peer.
```

Both ends were verified identical (`random trailers: on`, `disable cookies: on`
in server `awg show`; the client `.conf` is byte-for-byte the server's generated
`peer1.conf`). The message sent debugging down a false path for a while.

**Suggested fix:** the heuristic can't distinguish "peer rejects our trailers"
from "we are not reading any packets at all". Suppress the suggestion — or word
it conditionally — when nothing has been successfully decapsulated for the
lifetime of the session, since in that case the trailer setting is unfalsifiable.

---

## Follow-ups on the KVN side

Independent of upstream; worth doing because a client cannot assume the engine
is honest about its own health.

- **Surface a degraded state.** `TunnelPing` was timing out for the entire nine
  minutes while the UI said "Connected". Sustained ping failure is the signal
  that would have caught this — no engine cooperation required.
- **Stop showing a stale ping.** `TunnelPingProducer` deliberately refuses to
  overwrite a `Healthy` value with a `Dead` one, so the UI kept displaying the
  last good `21 ms` throughout the outage. It should decay to `—` after a
  couple of consecutive failures.
- **Consider an explicit server-side `MTU`.** Neither `wg0.conf` nor the
  generated peer configs set one; `docker-amneziawg`'s own docs warn the 1420
  default is "insufficient for S4 overhead" and recommend 1280. Setting it to
  match the client's 1280 would likely avoid triggering issue 1 at all — but it
  is a workaround, not the fix, and it requires a container restart that drops
  the other peers.
