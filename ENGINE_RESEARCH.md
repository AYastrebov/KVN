# KVN — VPN Engine Research

Research into proxy engines and open-source client architectures. Updated August 2026 to reflect shoes capabilities as of 0.2.19 (`mobile` branch), xray-core v26.x, and sing-box v1.13+.

> This is a dated decision record, not a living reference. The engine choice it
> argues for still stands, but the version numbers and capability notes below are
> frozen at the time of writing — KVN now runs a much later shoes, and the desktop
> has since moved to an out-of-process privileged daemon rather than an in-process
> engine. `AGENTS.md` (and the `docs/` it indexes) and `gradle/libs.versions.toml` are the current sources of truth.

---

## Engine Decision: shoes (Rust) — Final

**Fork:** [github.com/AYastrebov/shoes](https://github.com/AYastrebov/shoes), branch `mobile` — the default branch, and where every release KVN pins is cut. The `kvn` branch this originally named has not moved since 2026-04-30; do not check it out.
**Upstream:** [github.com/cfal/shoes](https://github.com/cfal/shoes)

**Why shoes:**

- **iOS memory footprint** — 14 MB extension executable, ~7.5 MB of loadable segments, statically linked in the Network Extension (measured, device Release, shoes 0.2.16). libXray is 77 MB; sing-box ~70 MB. Both exceed the NE's ~50 MB budget before any extension code runs.
- **Android size** — 10 MB AAR vs libXray ~15-20 MB, libbox ~30-50 MB.
- **Simple FFI** — C API for iOS, JNI for Android. One YAML config format across all platforms.
- **No GC** — Rust with Tokio async runtime. No Go garbage collector pauses.
- **Protocol coverage** — VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC, ShadowTLS, Snell, AnyTLS, NaiveProxy.
- **MIT license** — compatible with any KVN license choice.

---

## shoes Current Capabilities (shoes 0.2.19)

### Protocols

| Protocol | Client (outbound) | Server (inbound) | KVN | Notes |
|----------|:-:|:-:|:-:|-------|
| VLESS | ✅ | ✅ | ✅ | With Vision + REALITY |
| Hysteria2 | ✅ | ✅ | ✅ | QUIC-native; Salamander obfs + port hopping (0.2.12); no Brutal |
| AmneziaWG 2.0/3.0/3.1 | ✅ | — | ✅ | WireGuard + obfuscation |
| Shadowsocks | ✅ | ✅ | ✅ (2022 only) | KVN rejects the legacy AEAD ciphers |
| NaiveProxy | ✅ | ✅ | ✅ | HTTP/2 CONNECT + padding |
| WireGuard | ✅ | — | ✅ | UDP-backed L3 tunnel; DPI-identifiable |
| VMess | ✅ | ✅ | dropped | Superseded by VLESS; removed 2026 |
| Trojan | ✅ | ✅ | dropped | TLS-in-TLS detectable; removed 2026 |
| TUIC v5 | ✅ | ✅ | — | QUIC-native; client landed in shoes 0.2.x |
| mieru | ✅ | ❌ | ✅ | Client only, TCP transport; landed in shoes 0.2.12 |
| SSTP | ✅ | ❌ | ✅ | Client only, PPP over HTTPS, IPv4; landed in shoes 0.9.1 |
| OpenConnect | ✅ | ❌ | ✅ | Client only, AnyConnect CSTP over TLS (no DTLS); landed in shoes 0.9.3 |
| AnyTLS | ✅ | ✅ | — | Watch, do not build: client support is sing-box-only so far |
| Snell v3 | ✅ | ✅ | — | Surge ecosystem only |
| ShadowTLS v3 | ✅ (transport) | ✅ | — | TLS camouflage layer |
| HTTP/SOCKS5 | ✅ | ✅ | — | Proxy protocols, not VPN |
| Direct | ✅ | — | — | Pass-through |

### Transports

| Transport | Status | Notes |
|-----------|--------|-------|
| TCP | ✅ | Default, configurable no_delay |
| WebSocket | ✅ | SIP003-compatible for SS |
| H2MUX | ✅ | HTTP/2 multiplexing for VMess/VLESS/Trojan/SS |
| QUIC | ✅ | With mTLS support |
| gRPC | ❌ | Not implemented |
| HTTPUpgrade | ✅ | Landed in shoes 0.2.13; sing-box-compatible, both sides |
| XHTTP/SplitHTTP | ❌ | Not implemented |

### TLS & Security

| Feature | Status | Notes |
|---------|--------|-------|
| TLS 1.2/1.3 | ✅ | Via rustls + aws-lc-rs |
| REALITY | ✅ | Full Xray-core compatibility (3 fixes, now on `mobile`) |
| Vision (xtls-rprx-vision) | ✅ | TLS-in-TLS zero-copy optimization |
| Certificate pinning | ✅ | SHA256 fingerprints |
| Mutual TLS (mTLS) | ✅ | Client certs |
| uTLS fingerprinting | ❌ | rustls doesn't mimic browser TLS stacks |

### DNS

| Feature | Status | Notes |
|---------|--------|-------|
| System resolver | ✅ | NativeResolver |
| UDP DNS | ✅ | Standard port 53 |
| TCP DNS | ✅ | For restrictive firewalls |
| DNS over TLS (DoT) | ✅ | Via hickory-dns |
| DNS over HTTPS (DoH) | ✅ | Via hickory-dns |
| Bootstrap resolvers | ✅ | For resolving DNS server hostnames |
| Proxy-chained DNS | ✅ | Route DNS through upstream proxy |
| IP strategy | ✅ | IPv4-first, IPv6-first, prefer-specific |
| FakeIP | ✅ | TUN mode only |

### Multiplexing

| Feature | Status | Notes |
|---------|--------|-------|
| H2MUX | ✅ | Round-robin load balancing, configurable streams |
| XUDP | ✅ | Auto-enabled for VMess/VLESS UDP |
| smux/yamux | ❌ | sing-box protocols, not supported |

### KVN-specific enhancements (all long since on `mobile`)

- `ShoesTrafficCallback` — periodic upload/download byte counters (iOS + Android)
- `shoes_get_last_error()` / `shoes_free_string()` — error reporting from Rust to app
- REALITY fixes: standard TLS 1.3 signature algorithms, RFC 8446 §5.4 padding, transcript hash
- macOS FFI target for test suites

---

## Engine Comparison Table

Sizes measured from actual build artifacts. Feature lists verified against source/docs as of August 2026.

| | **shoes** (selected) | **xray-core** v26.x | **sing-box** v1.13 |
|---|---|---|---|
| **Language** | Rust | Go | Go |
| **License** | MIT | MPL-2.0 | GPL-3.0 |
| **iOS linked size** | **14 MB** file / 7.5 MB mapped (static) | 77 MB (dynamic) | ~70 MB (runtime) |
| **Android AAR** | **10 MB** | ~15-20 MB | ~30-50 MB |
| **Fits iOS NE budget** | **Yes** (~30 MB headroom) | **No** | **No** |
| **Memory model** | Tokio async, no GC | Go GC + goroutines | Go GC + goroutines |
| **TUN stack** | smoltcp (no fixed buffers) | gVisor (8+6 MB fixed) | gVisor (optional) |
| **Protocols** | 13 (see table above) | ~8 (VLESS, VMess, Trojan, SS, WG, Hysteria) | 20+ (all of the above + SSH, Tor, Naive) |
| **REALITY** | ✅ (Xray-compatible) | ✅ (origin) | ✅ |
| **Vision** | ✅ | ✅ (origin) | ✅ |
| **uTLS fingerprinting** | ❌ | ✅ | ✅ |
| **gRPC transport** | ❌ | ✅ | ✅ |
| **HTTPUpgrade** | ✅ | ✅ | ✅ |
| **XHTTP/SplitHTTP** | ❌ | ✅ (recommended) | ❌ |
| **WebSocket** | ✅ | ✅ | ✅ |
| **H2MUX** | ✅ | ❌ | ✅ |
| **QUIC** | ✅ | ✅ | ✅ |
| **DNS (DoH/DoT)** | ✅ | ✅ | ✅ |
| **FakeIP DNS** | ✅ (TUN mode) | ❌ | ✅ |
| **GeoIP/GeoSite** | ❌ (by design) | ✅ | ✅ (deprecated → rule-sets) |
| **Rule-sets** | ✅ (sing-box `.srs`, local files) | ❌ | ✅ |
| **Process routing** | ❌ | ❌ | ✅ |
| **Mux** | H2MUX + XUDP | Mux.Cool | smux/yamux/h2mux |
| **Stats** | Traffic callbacks + JSON snapshot (FFI) | gRPC stats API | Clash API |
| **Config format** | YAML | JSON (base64) | JSON |
| **Build complexity** | Low (cargo) | Moderate (python + gomobile) | High (gomobile fork + 15 tags) |

---

## iOS Binary Size (measured)

```
shoes linked + stripped (natural DCE)    17 MB
shoes linked + stripped (-force_load)    19 MB   ← upper bound

libXray dynamic framework (ios-arm64)    77 MB   ← loaded in full at runtime
```

Compressed (IPA / App Store download):
```
shoes:   7 MB
libXray: 20 MB
```

shoes leaves ~30 MB headroom in a 50 MB NE budget. xray-core and sing-box exceed the budget.

---

## Gap Analysis: What shoes lacks

### Critical gaps (affect censorship resistance)

**1. uTLS fingerprinting** — shoes uses rustls which has its own TLS fingerprint. In heavily censored networks, DPI can distinguish rustls from Chrome/Firefox. xray-core and sing-box use uTLS (Go) to mimic real browser TLS ClientHello messages. This is the single biggest gap for censorship resistance.

**Mitigation:** REALITY eliminates the need for uTLS on the outer TLS layer (the server presents a real certificate from a third-party site). For non-REALITY configs, this remains a gap.

**2. gRPC transport** — widely used with CDN-fronted setups (Cloudflare, etc.). shoes only supports WebSocket for HTTP-based transport. Users with gRPC-only servers can't connect.

*Closed in 0.2.13:* **HTTPUpgrade transport** — WebSocket's handshake without its
framing, on both sides, verified against sing-box 1.13.19. Xray's `ed` early data
and its browser-shaped default headers are not implemented.

### Moderate gaps (affect user experience)

**3. XHTTP/SplitHTTP** — xray-core's newest transport, designed to defeat CDN fingerprinting. Growing but not yet widely deployed.

*Closed earlier:* **FakeIP DNS** (TUN mode) and **WireGuard** — the latter via
awgtun, covering vanilla WireGuard and AmneziaWG 2.0, 3.0 and 3.1. Both landed
before 0.2.9 and were written up retroactively in the shoes changelog.

### Low-impact gaps (KVN's design handles differently)

**4. GeoIP/GeoSite routing** — KVN uses server-side routing by design. The client blocks private IPs and routes everything else to the proxy.

**5. Complex client-side routing rules** — same rationale. shoes reads sing-box `.srs` rule-sets from local files, but KVN generates none: routing stays a server concern.

**6. Mux.Cool** — shoes already has H2MUX which serves the same purpose (connection multiplexing).

**7. Clash API** — not needed for KVN's architecture (direct FFI integration, not a daemon). shoes 0.2.14 exports the `control-stats` snapshot through the FFI as JSON (`shoes_get_stats` / `ShoesNative.getStats`), and both published mobile artifacts are built with the feature, so the counters a Clash API would serve are reachable directly. `control-logs` stays off on mobile: KVN already reads a log file via `shoes_set_log_file`, and the log ring is RSS the iOS extension cannot spare.

---

## uTLS Fingerprinting — Deep Dive

### The problem

Every TLS library produces a unique **ClientHello fingerprint** — the combination of cipher suites, extensions, extension order, supported groups, and signature algorithms. DPI systems (JA3, JA4 hashing) classify connections by this fingerprint. rustls has a distinctive fingerprint that doesn't match any real browser, making it trivially detectable.

In censored networks (China, Iran, Russia), DPI blocks connections with non-browser TLS fingerprints. Go-based tools (xray-core, sing-box) solve this with [uTLS](https://github.com/refraction-networking/utls), a Go stdlib fork that mimics real browser ClientHello messages. There is no Rust equivalent.

**Impact on shoes:** Non-REALITY TLS connections (VLESS+TLS, VMess+TLS, Trojan+TLS) are detectable by their rustls fingerprint. REALITY connections are NOT affected — REALITY has its own custom ClientHello construction that bypasses rustls entirely.

### Why rustls won't help

The rustls maintainers have **explicitly and permanently rejected** ClientHello customization:

- [rustls#1932](https://github.com/rustls/rustls/issues/1932) — closed as duplicate, maintainer stated: *"rustls doesn't support the fingerprinting use case and doesn't intend to in the near future."*
- [rustls#1055](https://github.com/rustls/rustls/issues/1055) — request for ClientHello extension access; partial data exposure accepted but no construction control
- [rustls#2498](https://github.com/rustls/rustls/issues/2498) — the canonical "ClientHello fingerprinting (JA3/JA4)" tracking issue, also closed

The philosophical objection: *"parroting other TLS implementations is at odds with other goals we have, such as not contributing to the ossification of TLS on the internet."*

There is no API in rustls to customize cipher suite order, extension order, or add browser-specific extensions (compress_certificate, delegated_credentials, etc.). This is a hard blocker — not a missing feature, but a design rejection.

### shoes' current TLS architecture

shoes has **two independent TLS code paths**:

| Path | Used by | TLS library | ClientHello control |
|------|---------|-------------|---------------------|
| **rustls** | Regular TLS (VLESS+TLS, VMess+TLS, Trojan+TLS, ShadowTLS) | rustls 0.23 + aws-lc-rs | None — rustls generates ClientHello internally |
| **Custom** | REALITY | Manual byte construction (`reality_tls13_messages.rs`) | Full — every byte is hand-crafted |

Key files in the rustls path:
- `src/rustls_config_util.rs` — builds `rustls::ClientConfig` (cipher suites, ALPN, SNI, cert verification)
- `src/tls_client_handler.rs` — creates `rustls::ClientConnection`, performs handshake
- `src/crypto/crypto_handshake.rs` — generic handshake state machine
- `src/tcp/tcp_client_handler_factory.rs` — factory that routes to TLS or REALITY handler
- `src/shadow_tls/shadow_tls_client_handler.rs` — uses rustls for ShadowTLS handshake

rustls is used in ~18 source files total (client + server side).

### Why REALITY's custom approach doesn't generalize

REALITY manually constructs a TLS 1.3 ClientHello in `construct_client_hello()` (~150 lines). This works because REALITY is a **simplified protocol**:

- No real certificate chain verification (REALITY authenticates via HMAC, not X.509)
- No session resumption / session tickets
- No TLS 1.2 fallback (TLS 1.3 only)
- No renegotiation, no post-handshake auth
- Server is always a REALITY server that expects this exact protocol

Standard TLS with fingerprinting needs **all of the above** — the server is a normal TLS server (or CDN). You must:
1. Craft a Chrome-like ClientHello (the fingerprinting part)
2. Verify the server's real X.509 certificate chain
3. Handle TLS 1.2 and 1.3 negotiation
4. Support session resumption for performance
5. Run the full record-layer encryption after handshake

This is essentially **writing a complete TLS library**. REALITY avoided this because its "TLS" is a custom authentication protocol dressed in TLS framing.

### Rust ecosystem options

| Crate | Approach | Maintained | Fingerprinting | Notes |
|-------|----------|------------|----------------|-------|
| **[boring](https://github.com/cloudflare/boring)** v5.1 | BoringSSL bindings | ✅ Cloudflare, 4.2M downloads | ✅ Full ClientHello control via `SSL_CTX_*` APIs | C++ build dep (CMake); can't coexist with openssl-sys |
| **[craftls](https://github.com/3andne/craftls)** | rustls fork with fingerprinting hooks | ❌ Unmaintained ~1 year | ✅ Hooks into ClientHello construction | Must track upstream rustls; reported broken after rustls PR #1475 |
| **[rquest](https://github.com/0x676e67/rquest)** v5.1 | reqwest fork + BoringSSL | ✅ Active, 238K downloads | ✅ 100+ browser profiles | HTTP client level — TLS layer not independently reusable |
| **[wreq](https://github.com/nickkuk/wreq)** | reqwest hard fork + BoringSSL | ✅ Active | ✅ Fine-grained JA3/JA4/H2 control | Same as rquest — HTTP-level, not a TLS library |
| **rustls** 0.23 | Native Rust TLS | ✅ Active | ❌ Explicitly rejected | No path forward for fingerprinting |

**Only `boring` is viable as a standalone TLS library** for shoes. rquest/wreq bundle an HTTP client we don't need. craftls is unmaintained.

shoes does NOT use `openssl-sys` anywhere (verified via `Cargo.lock`), so the BoringSSL symbol conflict issue doesn't apply.

### Integration approaches for shoes

#### Approach A: BoringSSL for all client TLS

Replace rustls with `boring` in all **client-side** TLS handlers. Keep rustls for server-side (irrelevant to KVN).

| | |
|---|---|
| **Scope** | ~8 files: `tls_client_handler.rs`, `shadow_tls_client_handler.rs`, `crypto_handshake.rs`, `rustls_config_util.rs`, `tcp_client_handler_factory.rs` (client path), + new boring wrapper |
| **Pros** | Single client TLS stack; all outbound connections get fingerprinting; clean architecture |
| **Cons** | Medium effort; server-side still on rustls (two stacks, but KVN doesn't use server); BoringSSL adds CMake build dep |
| **Binary impact** | +2-3 MB (BoringSSL is compact) |

#### Approach B: BoringSSL for fingerprinted connections only

Add `boring` alongside rustls. Only activated when config has `fingerprint: chrome`.

| | |
|---|---|
| **Scope** | ~5 new files + ~3 modified. rustls completely untouched |
| **Pros** | Lowest risk; existing TLS code unmodified; feature-flagged (`--features fingerprint`) |
| **Cons** | Two TLS stacks in binary; connections without `fingerprint` still detectable |
| **Binary impact** | +2-3 MB (can be disabled via feature flag) |

#### Approach C: Extend REALITY custom TLS to cover standard TLS

Expand the manual TLS 1.3 implementation to handle real certificate verification and standard handshakes.

| | |
|---|---|
| **Scope** | Major expansion of `src/reality/` — add cert verification, session resumption, TLS 1.2 |
| **Pros** | No new dependencies; pure Rust; no C++ build chain |
| **Cons** | Essentially writing a TLS library; TLS 1.3 only (no 1.2 fallback); enormous effort; security risk of custom crypto |
| **Binary impact** | Negligible |

### Recommendation

**Approach B (BoringSSL, fingerprint-only)** is the pragmatic choice for a first iteration — lowest risk, existing code untouched, clear separation. Approach A is the cleaner long-term target but higher effort.

REALITY users are already protected (custom ClientHello). The fingerprinting gap only affects non-REALITY TLS configs, so a targeted fix (Approach B) covers the actual need.

### Open questions

1. **BoringSSL cross-compilation** — does `boring` crate build cleanly for Android NDK (arm64-v8a, armeabi-v7a) and iOS (arm64, arm64-simulator)? Needs validation.
2. **Binary size on iOS** — the extension executable is currently 14 MB (7.5 MB mapped). Adding BoringSSL (+2-3 MB) brings it to ~17 MB. Still within the ~50 MB NE budget, but should be measured.
3. **Profile maintenance** — Chrome/Firefox update their ClientHello roughly quarterly. Browser profiles need periodic updates. rquest maintains 100+ profiles we could reference.
4. **ShadowTLS interaction** — ShadowTLS uses rustls for its handshake. If fingerprinting ShadowTLS connections matters, Approach B wouldn't cover it (Approach A would).

---

## Feature Wishlist (prioritized)

What's worth implementing in shoes or KVN, ordered by impact:

### Tier 1 — High value, feasible

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| gRPC transport | shoes | Medium | Unblocks gRPC-only server configs |
| App-based split tunneling | KVN Android | Low | Android `addDisallowedApplication()` already available |

*Done:* HTTPUpgrade transport (shoes 0.2.13); Hysteria2 port hopping (KVN, via the
multi-port `hysteria2://` authority); mieru client (KVN, via `mierus://`).

### Tier 2 — High value, significant effort

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| uTLS fingerprinting | shoes | High | Censorship resistance for non-REALITY configs |

*Done:* FakeIP DNS and WireGuard / AmneziaWG, both in shoes.

### Tier 3 — Nice to have

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| XHTTP/SplitHTTP | shoes | Medium | Newest anti-DPI transport |
| Subscription URL import | KVN app | Low | Server list management |

---

## shoes FFI API (as of 0.2.19 — see `docs/shoes-engine.md` for the current surface)

> Frozen with the rest of this document. Both lists below are missing
> `shoes_get_stats` / `getStats` (0.2.14) and `shoes_max_log_level` /
> `maxLogLevel` (0.5.2), and `setLogFile` now rotates at 4 MiB on the engine's
> own account.

### iOS — C functions via `shoes.h` (wrapped by `ShoesEngine` in the Swift package)

```c
int shoes_init(const char *log_level);
long shoes_start(const char *config_yaml,
                 ProtectSocketCallback protect_callback,
                 ShoesTrafficCallback traffic_callback);
long shoes_start_with_fd(const char *config_yaml, int device_fd,   // 0.2.15
                         ProtectSocketCallback protect_callback,
                         ShoesTrafficCallback traffic_callback,
                         ShoesStoppedCallback stopped_callback);   // 0.2.16, may be NULL
int shoes_stop(long handle);   // 0.2.18: 1 = fd released, 0 = timed out (leak, don't close)
bool shoes_is_running(void);
const char *shoes_get_version(void);
int shoes_set_log_file(const char *path);
int shoes_set_log_level(const char *log_level);
int shoes_network_changed(void);
char *shoes_get_last_error(void);    // caller must free with shoes_free_string()
void shoes_free_string(char *ptr);
```

### Android — JNI via `ShoesNative.kt`

```kotlin
object ShoesNative {
    fun interface SocketProtector { fun protect(fd: Int): Boolean }
    fun interface TrafficListener { fun onTrafficUpdate(uploadBytes: Long, downloadBytes: Long) }

    external fun init(logLevel: String): Int
    external fun start(configYaml: String,
                       protectCallback: SocketProtector,
                       trafficCallback: TrafficListener): Long
    external fun stop(handle: Long): Boolean  // 0.2.18: false = fd not yet released
    external fun isRunning(): Boolean
    external fun getVersion(): String
    external fun getLastError(): String?
    external fun setLogFile(logPath: String): Int
    external fun setLogLevel(logLevel: String): Int
    external fun networkChanged(): Int
}
```

---

## shoes YAML Config (what KVN generates)

The `shared` module generates YAML from `ServerConfig` Kotlin data classes. On iOS the YAML carries `device_fd: 0`; the Network Extension passes the real fd to `shoes_start_with_fd`, which overrides it.

### VLESS + TLS + Vision

```yaml
- device_fd: 0   # iOS: overridden by shoes_start_with_fd
  address: "10.0.0.2"
  netmask: "255.255.255.0"
  mtu: 9000
  tcp_enabled: true
  udp_enabled: true
  rules:
    - masks:
        - "10.0.0.0/8"
        - "172.16.0.0/12"
        - "192.168.0.0/16"
        - "127.0.0.0/8"
        - "169.254.0.0/16"
        - "::1/128"
        - "fc00::/7"
      action: block
    # All of IPv4 as two halves, never `0.0.0.0/0`: in shoes a /0 mask of
    # either family matches every address of both families, so `0.0.0.0/0`
    # would carry v6 and a `::/0` block ahead of it blocks v4 (which the
    # generator did from 2026-10-06 to 2026-10-23).
    - masks:
        - "0.0.0.0/1"
        - "128.0.0.0/1"
      action: allow
      client_chain:
        address: "server.example.com:443"
        protocol:
          type: tls
          sni_hostname: "server.example.com"
          verify: true
          vision: true
          protocol:
            type: vless
            user_id: "uuid-here"
            udp_enabled: true
    # Everything else is IPv6: dropped, last, because the first match wins.
    # See docs/known-issues-ipv6-leak.md.
    - masks: "::/0"
      action: block
```

### VLESS + REALITY + Vision

```yaml
    - masks:
        - "0.0.0.0/1"
        - "128.0.0.0/1"
      action: allow
      client_chain:
        address: "server.example.com:443"
        protocol:
          type: reality
          public_key: "..."
          short_id: "01ab"
          sni_hostname: "www.cloudflare.com"
          vision: true
          protocol:
            type: vless
            user_id: "uuid-here"
            udp_enabled: true
```

No inbounds, no local listeners — by design.

---

## Android Integration (current)

```kotlin
// ShoesSession.kt — encapsulates shoes lifecycle
class ShoesSession {
    suspend fun start(
        pfd: ParcelFileDescriptor,
        yamlFor: (tunFd: Int) -> String,
        protect: (fd: Int) -> Boolean,
        onTrafficUpdate: (uploadBytes: Long, downloadBytes: Long) -> Unit,
    ): Result<Long>

    fun stop()
}

// KVNVpnService.kt — Android VPN service
shoesSession.start(
    pfd = pfd,
    yamlFor = { tunFd -> ShoesConfigGenerator.generate(config, tunFd) },
    protect = { fd -> protect(fd) },
    onTrafficUpdate = { upload, download ->
        VpnStateHolder.update(VpnState.Connected(upload, download))
    },
)
```

Key patterns:
- Pre-resolve proxy hostname before TUN install (avoids DNS loops)
- `excludeRoute` proxy IP from TUN (API 33+) — workaround for shoes not calling `protect_socket()`
- `ShoesNative.getLastError()` for actionable error messages on init failure

---

## iOS Integration (current)

### Network Extension (PacketTunnelProvider)

Pure Swift; `PacketTunnelProvider` subclasses `ShoesPacketTunnelProvider` from the `ShoesTunnel` package (shoes ≥ 0.2.16) and overrides only config loading, network settings, and the two report hooks. Inherited from the package:
- 14s timeout guard on `startTunnel`
- `stopTunnel` awaits `shoes_stop` off the main actor
- `NWPathMonitor` → `shoes_network_changed()`; debounced full rebind (nil+reapply settings, restart shoes) only when nothing rebound in place
- `wake()` → same recovery
- Engine death pushed via `shoes_start_with_fd`'s stopped callback → `report(error:)` + `cancelTunnelWithError` (no health-check poll)
- Failed rebind → `cancelTunnelWithError` (no zombie tunnels)
- `shoes_get_last_error()` on all failure paths
- Traffic stats → `traffic-stats.json` in App Group
- Errors → `tunnel-error.txt` in App Group + Darwin notification

### Main app ↔ Extension IPC

| Channel | Direction | Purpose |
|---------|-----------|---------|
| App Group files | App → NE | `config.yaml` (`device_fd: 0`) |
| App Group files | NE → App | `tunnel-error.txt`, `traffic-stats.json`, `shoes-tunnel.log` |
| `sendProviderMessage` | App → NE | `ShoesAppMessage`: version, status, stats, setLogLevel |
| Darwin notifications | NE → App | error signals |
| NEVPNStatus | System → App | connection state changes |

### Swift Export bridge (Kotlin 2.4)

```swift
// Swift side — closure-based factory (Swift can't implement Kotlin interfaces)
let bridge = createIosVpnBridge(
    writeConfig: { yaml in writeToAppGroup(yaml) },
    startTunnel: { startVPNTunnel() },
    stopTunnel:  { stopVPNTunnel() },
    currentStatus: { Int32(manager.connection.status.rawValue) },
    onStatusChanged: { callback in observeStatus(callback) },
    lastError: { readErrorFromAppGroup() }
)
let vc = MainViewController(vpnBridge: bridge)
```

### VPNManagerBridge routing config

Per Apple's "Routing your VPN network traffic" documentation:
```swift
proto.includeAllNetworks = true        // route all traffic through tunnel
proto.excludeLocalNetworks = true      // AirPlay/AirDrop/CarPlay bypass
proto.excludeAPNs = true              // push notifications work reliably
proto.excludeCellularServices = true   // Wi-Fi Calling/MMS/SMS bypass
proto.disconnectOnSleep = false        // persistent tunnel
```

---

## Anti-Patterns (Never Do)

1. **Never open a local SOCKS/HTTP listener** — any app can discover the VPN exit IP. KVN uses TUN-only mode.
2. **Never expose a management API without authentication** — Happ exposed Xray's HandlerService, allowing local apps to dump encryption keys.
3. **Never fork the engine and fall behind upstream** — pin versions, update deliberately.
4. **Never ship GeoIP/GeoSite in the client** — routing is server-side. The client blocks private IPs (fixed CIDR list) and routes everything else to the proxy.
5. **Never send HWID or telemetry** — KVN has none.
