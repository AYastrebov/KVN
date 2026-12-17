# The shoes engine

KVN's VPN engine is shoes (Rust), released from `github.com/AYastrebov/shoes`.
Since 0.10.2 the releases come from its `kvn` branch, which is upstream
`cfal/shoes` plus KVN's protocols and platform layers, kept by rebasing
(`kvn/README.md` there); up to 0.9.5 they came from `mobile`, a hard fork.
The pinned release is the `shoes` entry in `gradle/libs.versions.toml`.

## Why shoes, and what `shared` does with it

- **shoes (Rust) as VPN engine** — ~14 MB extension executable on iOS, 7.5 MB mapped (vs 77 MB for libXray), 11 MB AAR on Android
- **No engine code in shared KMP** — shoes integrates at app level. `shared` generates YAML config strings only
- **iOS: pure Swift Network Extension** — no Kotlin/Compose in the NE (memory budget)
- **Swift Export** (Kotlin 2.5) — closure-based factory for iOS bridge (no ObjC interop)
- **Config format: YAML** — shoes consumes plain YAML with TUN fd embedded
- **Encrypted DNS** — configurable DoH providers (Cloudflare/Google/Quad9) plus one custom resolver (Plain UDP / DoT / DoH, IP-literal only) via the sealed `DnsChoice`; emitted in shoes YAML `dns:` section (custom entries may add `server_name`). Honoured by the TUN datapath since shoes 0.2.18 (before that the block was parsed and ignored — `docs/shoes-upstream-issues.md` §4); DoH URLs must stay IP-based, as a hostname URL without `bootstrap_url` is rejected at config load in TUN mode. On iOS the selected provider's `ip`/`secondaryIp` travel to the extension in the App Group's `dns-servers.txt` (written beside `config.yaml` by `writeConfig`), which `makeNetworkSettings` advertises as the tunnel's `NEDNSSettings` — Cloudflare when the file is missing; Android advertises the same value via `addDnsServer`
- **Routing is server-side** — the client config blocks private ranges, sends all of IPv4
  to the server, and carries IPv6 only through a WireGuard or AmneziaWG peer with a v6
  side (see the mask rule below)
- **One engine, one config format** — shoes on all three platforms

## Writing config: what shoes will accept

KVN emits YAML from `ShoesConfigGenerator` only. The never-violate security
rules for that YAML are in `AGENTS.md`. These are the rules about getting the
YAML *accepted*:

- **Emit only fields shoes accepts at the pinned release.** Since shoes 0.7.0
  every protocol block refuses an unknown field, so a stale or invented key
  fails config load outright rather than being ignored.
- **`CONFIG.md` is not the authority — the config structs are.** CONFIG.md is
  incomplete: it documents no `ip_strategy` or `timeout_secs` under a DNS
  server, and KVN emits both because both are live. Check a key against
  `src/config/types/*.rs` at the pinned tag (`client.rs`, `tun.rs`,
  `rules.rs`, `dns.rs`) before relying on it, and say so when shoes has no
  such field rather than inventing one.
- **A `/0` mask matches both families.** `AddressMask::from` (`src/address.rs`)
  keeps zero bits for `0.0.0.0/0` *and* `::/0` — deliberately, with a comment
  saying so — so either one matches every address of either family, and rules
  are tried in order with the first match winning. The generator therefore
  writes the allow rule as halves — `0.0.0.0/1` + `128.0.0.0/1` (two /97 masks
  over the IPv4-mapped range, which cannot match a native v6 address), joined
  by `::/1` + `8000::/1` when the caller asks for IPv6 to be carried — and,
  when IPv6 is dropped instead, puts the `::/0` block **last**. From
  2026-10-06 to 2026-10-23 it wrote `::/0 block` ahead of a `0.0.0.0/0
  allow`, which blocked every connection on every platform; the first live
  desktop run found it. Do not "simplify" the halves back into a `/0`, and do
  not move the `::/0` rule up.
- **TLS verification.** KVN writes `verify: true` for its own TLS and
  NaiveProxy layers, always. The one exception is Hysteria2: a
  `hysteria2://` link carrying `insecure=1` becomes `verify: false`
  (`ShareLinkParser.kt`), because the link asked for it.
- **REALITY** always carries `public_key` and `short_id`; `sni_hostname` is
  written only when the link has one that is not blank. Without one, shoes
  takes a hostname in `address` as the SNI and refuses an IP address.
- **Reference material:** upstream shoes is https://github.com/cfal/shoes;
  KVN builds on the `AYastrebov/shoes` fork, so read its `CONFIG.md`,
  `examples/` and config structs at the pinned tag, and
  https://xtls.github.io/llms-full.txt for the VLESS and Shadowsocks wire
  specifications.

## Protocol notes, by release

- Supported protocols are VLESS(+REALITY), Hysteria2, AmneziaWG 2.0/3.0/3.1, Shadowsocks 2022,
  NaiveProxy, plain WireGuard (behind a Phobos obfuscator since shoes 0.9.4), SSTP (shoes 0.9.1) and OpenConnect (shoes 0.9.3). VMess and Trojan were removed as structurally unviable
  (VLESS supersedes VMess; Trojan is TLS-in-TLS detectable), and Shadowsocks accepts only
  `2022-blake3-*` ciphers. mieru was removed with shoes 0.10.2, which has no client for it.
  Do not reintroduce them without revisiting that decision.
- Hysteria2 is QUIC-native: its TLS options go in a `quic_settings:` block beside
  `protocol:`, never in a wrapping TLS layer, and shoes rejects `transport:`/`tcp_settings:`
  for it. Port hopping is modelled: a `hysteria2://` authority may carry the multi-port
  form (`host:20000-50000`, `host:1234,5000-6000`), which becomes a `hopping:` block
  beside `password:`. KVN accepts it only with a literal IP in `address`, as shoes did
  before 0.10.2 — Android
  resolves before generating the config, iOS does not and rejects such a config up front.
  No interval is written: the authority carries none, so shoes' default (30 s, floor 5 s)
  stands. There is still no Brutal congestion control.
- AmneziaWG 3.1's `random_trailers` must match the server; one-sided, the handshake
  fails in the direction that grew. shoes before 0.10.2 tried the other setting after
  15 s; it no longer does, so a mismatch is an outage. `disable_cookies` only changes
  what this peer sends, so the two ends need not agree. Both default to off and are
  written by omission.
- AmneziaWG 3.1 only carries traffic reliably from shoes 0.2.13, which moved the awgtun
  pin past v0.9.0: before it, a data packet could be misparsed as a handshake (~3.5% of
  received packets dropped with Amnezia's own generator ranges), and a production `I1`
  chain padded to a TLS record's size was rejected at config load by an invented 1000-byte
  cap. KVN passes `I1`-`I5` through as opaque strings, so neither needed a client change.
- Since shoes 0.2.17 the AmneziaWG receive path survives recv errors (an `EMSGSIZE`
  echo of an oversized send is logged, shrinks the trailer window and the loop
  continues), and a receive path that produces nothing but errors for ~5 s stops the
  engine with a reason — the iOS stopped callback fires, Android sees
  `shoes_is_running()` go false with the reason in `shoes_get_last_error`, and since
  0.9.0 gets its own stopped listener. Before
  0.2.17 that failure left the engine claiming healthy over a deaf tunnel
  (`docs/shoes-upstream-issues.md`).
- shoes 0.2.19 sizes the AmneziaWG receive window apart from the send buffer and
  per platform, roughly tripling download (47.5 → ~136 Mbit/s at 26 ms RTT). The
  window is the ceiling on download — `window / RTT`, never auto-tuned — and it
  costs real memory: unlike the other buffers it goes fully resident under a
  sustained transfer. **Android takes 1 MiB** (a `VpnService` has an ordinary
  heap, no jetsam); **iOS stays at 256 KiB** — the budget is keyed off a
  `network-extension` build feature rather than `target_os`, so the macOS
  extension slice stopped silently taking desktop's 4 MiB.
- shoes 0.2.20 corrects 0.2.19 on the send side: the send buffer is the same
  `window / RTT` ceiling on *upload*, and what made raising it measure worse
  (49 → 16.6 Mbit/s) was never pacing in the abstract. smoltcp dumps an opened
  window into the tunnel's 256-slot outbound channel in one poll, the channel
  overflowed, and the stack's own dropped segments read back to Cubic as path
  congestion — the outbound drops KVN measured on the Pixel under aggregate
  load. The virtual device now refuses transmit tokens past the channel's free
  slots, so a burst waits in the socket buffer instead of being dropped, and the
  send window scales per platform like the receive window: **512 KiB on
  Android**, 1 MiB desktop, 256 KiB in a Network Extension. Single stream at
  24 ms measured 56 / 102 / 136 / 156 Mbit/s at 256 KiB / 512 KiB / 768 KiB /
  1 MiB with zero drops at every size. Android's worst case at 256 bulk
  connections is now 432 MiB allocated — but the send buffer, unlike the receive
  window, is lazy, resident only to the extent an upload fills it. Neither has a
  config knob; shoes' ROADMAP carries measuring them on a low-RAM device.
- A full-size AmneziaWG packet reaches the wire at `mtu + S4 + 60` bytes, and
  S4 is never clamped against the MTU. Amnezia's generator pairs `MTU = 1420`
  with `S4` drawn up to 27, so an imported config silently fragments every large
  packet at S4 ≥ 21. shoes 0.2.20 warns at startup when the sum crosses 1500;
  KVN's parser passes `MTU` through verbatim (default 1280) and does not, so an
  imported Amnezia config can cross it without a word from the UI. Keep
  `mtu ≤ 1440 - S4`. Separately, with `RandomTrailers` on, `S1`–`S4` should be
  equal *on the server*: unequal values trip a classifier defect in unpatched
  amneziawg-go peers that drops ~3.5% of transport packets
  (amnezia-vpn/amneziawg-go#183). shoes is immune in both directions, but only
  one end of a tunnel is ever shoes.
- shoes 0.2.20 also stops a stalled AmneziaWG drain loop from reading as an idle
  tunnel. The liveness watchdog sampled demand from a counter the drain loop
  itself incremented, so a loop that stopped took the watchdog's evidence with
  it — the ten-minute emulator stall KVN reproduced, with the app reporting
  Connected over a tunnel carrying zero bytes. Demand is now counted at the
  netstack's push site, delivered or dropped. Same release caps UDP sessions
  (`initiate_udp` had no ceiling, so a QUIC-heavy page could allocate without
  limit against the extension's ~50 MB kill), stops the UDP send loop
  discarding datagrams it had already dequeued, and lets the netstack exit when
  its tunnel is gone rather than polling smoltcp at 100 Hz forever — a wakeup
  source that never stopped, on a phone.
- WireGuard and AmneziaWG configs are stored as pasted in
  `SavedConfig.shareLink` — their `.conf` text, or the JSON the Amnezia client
  exports (`"type": "awg"`, snake_case keys, a `peers` array), which
  `parseAmneziaJsonConfig` reads into the same `[Interface]`/`[Peer]` keys and
  hands to the INI parser's second half — and edited through `WireGuardFields`
  (the protocol dropdown offers both), not the share-link form. `writeWireGuardConfig` is
  the mirror of `parseWireGuardConfig` and the third place the
  write-by-omission rule applies, after the parser and `ShoesConfigGenerator`.
  A config with every obfuscation field at its default writes plain WireGuard
  — that is how one form serves both protocols with no version selector. The
  form validates what shoes would otherwise reject at load: 32-byte keys,
  `S1`–`S4` ≥ 12 under `HeaderProtectionKey`, number-or-range shapes, and the
  AmneziaWG size bounds — every 2.0 size is 16-bit where the reference parses
  it, `Jc` stops at the kernel module's 128, and with junk on `Jmin` must not
  exceed `Jmax`, which must not exceed `mtu + S4 + 32`, the tunnel's own
  largest datagram. The constants and the arithmetic live on
  `AmneziaWgConfig`; the form reads them so the message lands at the field
  rather than arriving as a tunnel that will not start. Not the ranges
  Amnezia documents, which are narrower than what real servers issue — `S2`
  above 255 is ordinary.
- SSTP (shoes 0.9.1; KVN needs 0.9.2) owns its transport like Hysteria2: the TLS options go in the
  protocol's own `tls:` block (`verify`, `sni_hostname`, `server_fingerprints`), and
  `transport:` is refused. `auth` is a list, never a scalar; KVN writes it only to add
  `pap` after the default `mschapv2`. `verify: false` is refused without a pin, so KVN
  writes the two only together: a pin is how a self-signed server is reached, and there
  is no other way to turn verification off. `camouflage_secret` is Keenetic's
  camouflage mode, the part after `?` in the address the router shows. `mtu` is left
  to shoes' 1280. SSTP has no share link, so `sstp://user:password@host[:port]?sni=&pin=&camouflage=&pap=1&home=#name`
  is KVN's own, written by the form and accepted by paste; it is deliberately not
  registered as a URL scheme, since an import prompt shows the host but not a pin or
  `pap=1`. `Host` follows `sni_hostname` since 0.9.2; 0.9.1 took it from the dialled
  address, which on platforms that resolve first is the IP
  (`docs/shoes-upstream-issues.md` §11). IPv4 only (shoes refuses IPv6CP), so the
  generator drops v6 for it whatever the platform carries; a network change ends the
  session rather than rebinding it.
- Home networks (`home=` in both KVN links, comma-separated, `HomeNetwork`):
  up to four IPv4 subnets, none overlapping another, each inside `10/8`,
  `172.16/12` or `192.168/16`, no wider than `/16` and clear of the tunnel's
  `10.0.0.0/24`, that an SSTP or OpenConnect server reaches for the user (the
  router and the devices at home or at an office). The generator writes the
  private block list **minus** those subnets, as the fewest CIDRs covering the
  rest (`192.168.0.0/16` without `192.168.1.0/24` is eight entries; each more
  adds up to a dozen), so they fall through to the allow rule and its one
  `client_chain`: no rule is added and no mask shape is new. One subnet is
  written as `home=` always was; a link with several is refused by builds
  before 2026-12-10. A rule of its own ahead of the block
  would need a second `client_chain`, which in shoes is a second session to
  the server. No shoes change was needed; every shape was run through
  `shoes check` 0.9.4.
- OpenConnect (shoes 0.9.3: Cisco AnyConnect's protocol as ocserv speaks it,
  TLS/CSTP only, no DTLS) is written like SSTP and shares its `tls:` block,
  `camouflage_secret` and default `mtu`; there is no `auth` list, only the
  password login. `group` and `path` are written only when they differ from
  shoes' defaults (unset, `/`). KVN's link is
  `openconnect://user:password@host[:port][/path]?group=&sni=&pin=&camouflage=&home=#name`,
  with each path segment percent-encoded so an `@` in it is never read as the
  one before the host. IPv4 only for now: shoes carries v6 when the server
  assigns an address, but KVN shapes the tunnel before it knows, and a v6
  destination on a v4-only session is refused after its handshake. A network
  change ends the session, as for SSTP. A Keenetic router's OpenConnect
  server ships with "NAT for clients" off, unlike its SSTP server: KVN sends
  everything through the tunnel, so with the default the session comes up
  and nothing reaches the Internet — the router's setting, not a client
  fault. The router's own address (192.168.x) is behind the private-range
  rules either way. The form takes the whole address the router shows
  (`https://NNNN.name.keenetic.pro/?secret`) in Server address and spreads
  it over host, port, path and camouflage secret. Every shape the generator writes was
  run through `shoes check` 0.9.3. Run live from the Android app against
  ocserv 1.6.0 with camouflage (2026-11-02) and against a Keenetic Hopper SE
  (2026-11-03). The Keenetic's OpenConnect server sends its Let's Encrypt
  leaf without the YR1 intermediate (its SSTP server sends the whole chain),
  which shoes before 0.9.5 refused as `UnknownIssuer` unless the leaf was
  pinned, and a pin breaks at every renewal; 0.9.5 completes the chain from
  Let's Encrypt's intermediates it ships, and the Keenetic connects unpinned.
  0.10.2 dropped that, and 0.10.4 brings it back.
  A KeenDNS name can resolve to two A records, a relay that works and the
  router's own WAN address that answers nothing (2026-11-10, both the SSTP
  and the OpenConnect name), in rotating order. KVN hands shoes one literal,
  so `resolveProxyHost` tries every address of a TCP proxy at once and keeps
  the first that accepts a connection; before that, about every other start
  dialled the dead one and failed with `no answer within 10 s`.
- **The server's own DNS on SSTP and OpenConnect** needs shoes 0.10.5,
  for `session_dns_alias` (AYastrebov/shoes#157). With the DNS setting at System
  and the server at a literal (`usesServerDns`), the generator writes
  `session_dns_alias: "192.0.2.53"` on the hop, `dns_hijack: true` on the
  TUN, and one DNS server, `tcp://192.0.2.53:53`, whose `client_chain` is the
  allow rule's hop again. A connection through the session to the alias on
  port 53 goes to the DNS server the router gave, so a router's routing by
  domain applies to the client; the same hop text is the same session, as
  shoes keeps one per first-hop configuration. Apps are told `10.0.0.1`: port
  53 to any address is answered by shoes before the rules, and DoT or DoH to
  it hits the private-range block at once, so Android's automatic Private DNS
  and Chrome fall back to port 53. The rules do not change.
  - `tcp://`, as shoes refuses a chained UDP DNS server.
  - No second DNS server. shoes pools DNS servers that share a chain and asks the
    fastest, which would route some lookups around the router. A server that gives no
    DNS therefore resolves nothing; the DNS setting is the override.
  - Not on iOS for a named server: the extension's shoes would resolve the server's
    name with the same DNS, through the session it is opening.
  - Checked live against a Keenetic over OpenConnect (2026-12-12): the router gave
    `192.168.2.1`, lookups at the alias got its answers, which differ from public DNS,
    and one session carried both. `src/kvn/config_tests.rs` in shoes checks the exact
    shape.
  - On desktop the daemon routes only the half-defaults through the tunnel, so on a
    home network that is itself `10.0.0.0/24` the LAN route would win for `10.0.0.1`
    and lookups would leave in plain text to the local gateway. shoes 0.10.6
    (AYastrebov/shoes#160) has `shoesd` add a host route through the tunnel for
    each DNS address it advertises, so no LAN route can be more specific.
- shoes 0.9.3 also resets a SYN the rules block by address
  (`docs/shoes-upstream-issues.md` §13) and bounds a daemon stop at 2 s for open
  streams (§12). No FFI or daemon proto change, and no existing config struct
  changed.
- Phobos (shoes 0.9.4: a `phobos:` block on the `wireguard` outbound,
  `PhobosClientConfig`) is WireGuard behind
  [Phobos](https://github.com/Ground-Zerro/Phobos)' obfuscating UDP proxy, so
  it is a `WireGuardConfig` with `phobos` set and a section of the WireGuard
  form, not a protocol of its own. A Phobos client `.conf` adds an
  `[instance]` section to `[Interface]` and `[Peer]`; its `target` is the
  server to dial, and its `[Peer]` `Endpoint` names the reference client's
  loopback proxy, which shoes does not need. The panel's `phobos://` link is
  that `.conf` in base64url, with `key = none` written for each value the
  client lacks, dropped on import (`masking = NONE` excepted). KVN stores the
  same three-section text, `Endpoint` set to the target. The generator writes
  `key`, `masking` (lowercased) and only the numbers the preset sets, so
  shoes applies the reference defaults; `TLS` masking is a SOCKS5 mode and
  frames nothing over UDP, so it is read as `NONE`. A SOCKS5 client
  (`mode = socks5`) is refused: it is a local proxy listener. Not on
  AmneziaWG, which shoes refuses too: the server forwards to kernel
  WireGuard. The router package splits the client into a plain `.conf`
  (loopback `Endpoint`) and `wg-obfuscator.conf`; KVN takes neither alone —
  the `phobos://` link, the panel's full `.conf`, or the two pasted together
  as one. Run against a real Phobos server under MEDIA masking on 2026-11-02,
  through shoes' `tests/live_socks.rs`: by name, by literal, UDP and a burst
  all passed, and a wrong key failed every check.
- shoes 0.9.5 completes a certificate chain a server sent short, from Let's
  Encrypt's intermediates shipped in the binary (YR1-YR3, YE1-YE3, R10-R14,
  E5-E9 and the Root YR/YE cross-signs), retried only on `UnknownIssuer` and
  adding no root; that is what lets a Keenetic's OpenConnect server be
  reached without a pin (the OpenConnect note above). It also refuses, by
  SPKI hash, the eight eMudhra intermediates whose private keys turned out to
  be public (October 2026), on any chain the server presents. Both apply to
  every TLS client, DoH and DoT included. Its fake IP on listeners is not
  something KVN generates; the one config it newly refuses that is near
  KVN's, a `dns:` block with neither servers nor `fake_ip`, KVN never
  writes. No FFI or daemon proto change: `javap` on the AAR is identical to
  0.9.4's, `daemon.proto` matches the tag, and every config KVN generates
  (12 server types × 7 DNS choices × IPv6 carried or dropped, 168 in all)
  passes the released `shoes check`.
- **shoes 0.10.2 is the first release from the `kvn` branch**, and the config is
  upstream's. (0.10.0 and 0.10.1 were tagged and never published.) What the generator writes differently since then:
  - WireGuard: `public_key`, `pre_shared_key` and `addresses` for `peer_public_key`,
    `preshared_key` and `local_addresses`. `addresses` and `allowed_ips` are lists even
    with one entry, and `addresses` takes one address per family.
  - AmneziaWG is `type: wireguard` with an `amnezia:` block, not `type: amneziawg` with
    `awg:`. `persistent_keepalive_interval` is gone, so a keepalive range is written as
    `persistent_keepalive` at its lower bound.
  - A WireGuard `mtu` outside 1280-1420 is refused, so the generator brings it into range.
  - Hysteria2: `hopping:` for `port_hopping:`.
  - An empty `sni_hostname` is refused, so a blank SNI is left out.

  `kvn/README.md` in shoes lists only the renames. All 558 configs of a matrix of 31
  server shapes, 9 DNS choices and IPv6 carried or dropped pass the branch's own check
  (`shoes::kvn::desktop::validate`).

  What 0.10.2 does not do that 0.9.5 did:
  - It does not complete a short certificate chain, so a Keenetic's OpenConnect server
    needs a pin again (the OpenConnect note above). 0.10.4 completes it again.
  - No TUN segmentation offload on Linux, and no connection count in the stats.
  - The native library is larger: 18.6 MB for arm64-v8a, from 10.2 MB.

  What KVN uses that 0.9.5 does not have, so a config with any of it fails there:
  - **XHTTP** (`type: xhttp`, between the security layer and `vless`). HTTP/3 is chosen
    the way Xray does, TLS with an ALPN of `h3` alone, and is then `transport: quic` with
    `quic_settings` and no TLS layer. A link's `extra` is read by `XhttpOptions`, which
    refuses by name what shoes lacks and would change the wire (`downloadSettings`,
    and `sessionPlacement`, the name before Xray 26). Since 0.10.4 shoes has Xray's
    request layout — padding obfuscation, the upload method, where the session ID, the
    sequence number and the uploaded data go, a session ID table — and `XhttpLayout`
    passes it on; before, KVN refused it at import. The shoes commit is on the `kvn`
    branch and offered upstream as cfal/shoes#305.
  - **VLESS encryption** (`encryption` on `vless`). Vision with it is set on `vless` too.
  - **ML-DSA-65** on REALITY: the link's `pqv`.
  - **Sudoku masks**, the one FinalMask shoes has, as the outermost layer. The link's
    last mask is nearest the wire.
  - **WireGuard through another server**: `peer_client_chain` inside the protocol, holding
    a whole hop. It must carry UDP, so KVN takes only VLESS and Hysteria2. When it fails
    the tunnel stops; shoes never goes direct.

  The chains the generator writes for these were run against Xray 26.11.9 on
  2026-12-07 (transfers both ways, parallel downloads, HTTPS): XHTTP in every mode over
  plain HTTP, TLS, REALITY and HTTP/3, encryption with and without Vision, ML-DSA-65,
  Sudoku single and double, and WireGuard through VLESS; through Hysteria2, against
  shoes. Through the engine's own SOCKS listener, not through a TUN device.

  Upstream's URL-test groups and rule lists fetched from a URL are **not** available:
  the engine refuses both unless it runs as its own process (`validate_ffi_support`,
  `start_from_config` in `src/ffi/common.rs`), and in KVN it never does.

  It should load below Android API 26, and ships its own R8 rule
  (`docs/shoes-upstream-issues.md` §10 and §14).
  `daemon.proto` is unchanged.
- shoes 0.10.8 rebases the `kvn` branch on upstream through cfal/shoes#311: less UDP
  lost in bursts, WireGuard flows kept across an automatic reload, WireGuard TCP
  timeouts reported and their slots reused. A Phobos client that has had no handshake
  answer for 12 s opens a new socket, so a filter blocking one UDP flow no longer keeps
  the tunnel down. The one config change is an optional `path_permissions` on Unix
  listeners, which KVN never writes. No FFI or daemon proto change: `javap` on the AAR
  is identical to 0.10.7's, and `daemon.proto` matches the tag. Its macOS `shoesd` was
  built locally from the tag, as CI got no macOS runner; every other file is CI's.
- shoes 0.2.14 reports runtime counters as JSON via `shoes_get_stats()` /
  `ShoesNative.getStats()`, freed with `shoes_free_string`. The one figure the traffic
  callback does not already deliver is a live connection count; the per-outbound entries
  shadow the totals while KVN generates one outbound per tunnel. shoes 0.10.2 reports
  neither: only the byte totals. A null return is not a
  verdict on the build — a library without `control-stats` returns null always, but so
  does a momentary allocation failure, so poll rather than latch. Unknown keys must be
  ignored: shoes documents that later releases may add them.
- shoes 0.8.1's `shoesd` carries IPv6 on Linux and macOS and says so: `Hello` lists
  `ipv6` in `capabilities`, the daemon puts a ULA (`fd00:6b76:6e00::2/64`) on the device
  and routes `::/1` + `8000::/1` through it instead of rejecting them, and a v6 resolver
  in `StartRequest.dns` is accepted there (still `INVALID_ARGUMENT` without the
  capability; `exclude` stays IPv4-only in every build, since gateway discovery reads the
  IPv4 table). KVN's controller asks `capabilities()` before generating and emits the
  carrying shape only on that word — `docs/architecture/desktop.md`. Windows omits the
  capability. No config field, FFI or AAR surface changed between 0.8.0 and 0.8.1.
- shoes 0.8.2 is one `shoesd` fix: on macOS the revert record carries the service's
  `State:` and `Setup:` DNS keys whole and restores exactly them (a 0.8.1 record still
  loads). No protocol, config, FFI or AAR change.
- shoes 0.8.3 is one `shoesd` fix: on macOS `shoesd install` over a running daemon
  retries `launchctl bootstrap` while it answers status 5, which had left the new binary
  installed and no daemon running. No protocol, config, FFI or AAR change.
- shoes 0.8.4 sends VLESS UDP under the Vision flow as XUDP under the Mux command, the
  way Xray and sing-box do, so UDP over a sing-box VLESS Vision server is no longer
  dropped; and the AmneziaWG handshake timestamp moves to the epoch kernel WireGuard and
  wireguard-go use. No config, FFI or AAR change.
- shoes 0.9.0 gives Android's `start` a stopped listener, a fourth, nullable argument
  behind a three-argument overload, and makes the handle a session id on both
  platforms: `start` returns 1 for a process's first session and more after, and
  `stop(handle)` acts on that session only, any other value being a no-op that reports
  released. The library also drops an exit whose session is no longer the running one.
  KVN's Android `ShoesSession` and the Swift package already pass `stop` what `start`
  returned. Checked against KVN at the tag: `client.rs` differs by one comment, the
  daemon and its proto did not change, and `javap` on the AAR shows
  `onStopped(JLjava/lang/String;)V`.

## The FFI surface

```c
// iOS C API (shoes.h) — KVN does not call it directly; ShoesEngine in the
// ShoesTunnel package does. Listed so a header diff can be read against it.
long shoes_session_start(const char *config_yaml,      // the session id (> 0), or -1
                         int device_fd,                // overrides/fills the YAML's device_fd
                         ShoesProtectCallback protect,
                         ShoesTrafficCallback traffic,
                         ShoesStoppedCallback stopped);
// ShoesStoppedCallback(const char *reason): when a session ends without a stop.
bool shoes_session_stop(long session);            // waits up to 10 s; true = descriptor released,
                                                  // also for an unknown session; false = prefer
                                                  // leaking the fd to closing it
int shoes_network_changed(void);                  // how many tunnels recover by themselves
char *shoes_get_last_error(void);
char *shoes_get_stats(void);                      // JSON counters
void shoes_free_string(char *string);             // frees both of the above
bool shoes_set_log_level(const char *log_level);  // up to the level given to shoes_init
const char *shoes_max_log_level(void);            // static, do not free; "info" in every
                                                  // published build
// Beside these, upstream's own: shoes_init, shoes_is_running, shoes_get_version
// (upstream's version, not the release's) and shoes_set_log_file.
```

```kotlin
// Android JNI — `com.shoesproxy.ShoesNative`, from the AAR, not a file in this repo
object ShoesNative {
    external fun init(logLevel: String): Int
    fun start(configYaml: String,
                       protectCallback: SocketProtector,
                       trafficCallback: TrafficListener,
                       stoppedListener: StoppedListener? = null): Long   // the session id; waits up to ~12 s
    // StoppedListener.onStopped(sessionId: Long, reason: String): once, from a shoes
    // worker thread, when the engine stops without stop; never for a requested stop or a
    // failed start.
    fun stop(handle: Long): Boolean            // waits up to 10 s; false = engine may still
                                               // read the TUN fd — leak it, don't close it;
                                               // since 0.9.0 that session only, see shoes_stop
    external fun isRunning(): Boolean
    external fun getVersion(): String     // upstream's version, not the release's
    external fun getLastError(): String?
    external fun setLogFile(logPath: String): Int   // since 0.5.2 shoes rotates it at 4 MiB to `.1`
    external fun setLogLevel(logLevel: String): Int
    external fun maxLogLevel(): String    // since 0.5.2; the build's ceiling, "info" as published
    external fun networkChanged(): Int
    external fun getStats(): String?      // JSON
}
```
