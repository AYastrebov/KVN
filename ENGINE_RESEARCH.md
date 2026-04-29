# KVN — VPN Engine Research

Research into proxy engines and open-source client architectures. Updated April 2026 to reflect current shoes capabilities (kvn branch), xray-core v26.x, and sing-box v1.13+.

---

## Engine Decision: shoes (Rust) — Final

**Fork:** [github.com/AYastrebov/shoes](https://github.com/AYastrebov/shoes) branch `kvn`
**Upstream:** [github.com/cfal/shoes](https://github.com/cfal/shoes)

**Why shoes:**

- **iOS memory footprint** — 17-19 MB statically linked in the Network Extension (measured). libXray is 77 MB; sing-box ~70 MB. Both exceed the NE's ~50 MB budget before any extension code runs.
- **Android size** — 10 MB AAR vs libXray ~15-20 MB, libbox ~30-50 MB.
- **Simple FFI** — C API for iOS, JNI for Android. One YAML config format across all platforms.
- **No GC** — Rust with Tokio async runtime. No Go garbage collector pauses.
- **Protocol coverage** — VLESS, VMess, Trojan, Shadowsocks, Hysteria2, TUIC, ShadowTLS, Snell, AnyTLS, NaiveProxy.
- **MIT license** — compatible with any KVN license choice.

---

## shoes Current Capabilities (kvn branch)

### Protocols

| Protocol | Client | Server | Notes |
|----------|--------|--------|-------|
| VLESS | ✅ | ✅ | With Vision + REALITY |
| VMess | ✅ | ✅ | AEAD, with H2MUX |
| Trojan | ✅ | ✅ | With optional SS layer |
| Shadowsocks | ✅ | ✅ | Legacy + 2022 variants |
| Hysteria2 | ✅ | ✅ | QUIC-based |
| TUIC v5 | ✅ | ✅ | QUIC-based |
| ShadowTLS v3 | ✅ | ✅ | TLS camouflage |
| Snell v3 | ✅ | ✅ | |
| AnyTLS | ✅ | ✅ | |
| NaiveProxy | ✅ | ✅ | HTTP/2 CONNECT + padding |
| Direct | ✅ | — | |
| HTTP/SOCKS5 | ✅ | ✅ | Mixed auto-detect |

### Transports

| Transport | Status | Notes |
|-----------|--------|-------|
| TCP | ✅ | Default, configurable no_delay |
| WebSocket | ✅ | SIP003-compatible for SS |
| H2MUX | ✅ | HTTP/2 multiplexing for VMess/VLESS/Trojan/SS |
| QUIC | ✅ | With mTLS support |
| gRPC | ❌ | Not implemented |
| HTTPUpgrade | ❌ | Not implemented |
| XHTTP/SplitHTTP | ❌ | Not implemented |

### TLS & Security

| Feature | Status | Notes |
|---------|--------|-------|
| TLS 1.2/1.3 | ✅ | Via rustls + aws-lc-rs |
| REALITY | ✅ | Full Xray-core compatibility (3 fixes on kvn branch) |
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
| FakeIP | ❌ | Not implemented |

### Multiplexing

| Feature | Status | Notes |
|---------|--------|-------|
| H2MUX | ✅ | Round-robin load balancing, configurable streams |
| XUDP | ✅ | Auto-enabled for VMess/VLESS UDP |
| smux/yamux | ❌ | sing-box protocols, not supported |

### KVN-specific enhancements (kvn branch)

- `ShoesTrafficCallback` — periodic upload/download byte counters (iOS + Android)
- `shoes_get_last_error()` / `shoes_free_string()` — error reporting from Rust to app
- REALITY fixes: standard TLS 1.3 signature algorithms, RFC 8446 §5.4 padding, transcript hash
- macOS FFI target for test suites

---

## Engine Comparison Table

Sizes measured from actual build artifacts. Feature lists verified against source/docs as of April 2026.

| | **shoes** (selected) | **xray-core** v26.x | **sing-box** v1.13 |
|---|---|---|---|
| **Language** | Rust | Go | Go |
| **License** | MIT | MPL-2.0 | GPL-3.0 |
| **iOS linked size** | **17-19 MB** (static) | 77 MB (dynamic) | ~70 MB (runtime) |
| **Android AAR** | **10 MB** | ~15-20 MB | ~30-50 MB |
| **Fits iOS NE budget** | **Yes** (~30 MB headroom) | **No** | **No** |
| **Memory model** | Tokio async, no GC | Go GC + goroutines | Go GC + goroutines |
| **TUN stack** | smoltcp (no fixed buffers) | gVisor (8+6 MB fixed) | gVisor (optional) |
| **Protocols** | 12 (see table above) | ~8 (VLESS, VMess, Trojan, SS, WG, Hysteria) | 20+ (all of the above + SSH, Tor, Naive) |
| **REALITY** | ✅ (Xray-compatible) | ✅ (origin) | ✅ |
| **Vision** | ✅ | ✅ (origin) | ✅ |
| **uTLS fingerprinting** | ❌ | ✅ | ✅ |
| **gRPC transport** | ❌ | ✅ | ✅ |
| **HTTPUpgrade** | ❌ | ✅ | ✅ |
| **XHTTP/SplitHTTP** | ❌ | ✅ (recommended) | ❌ |
| **WebSocket** | ✅ | ✅ | ✅ |
| **H2MUX** | ✅ | ❌ | ✅ |
| **QUIC** | ✅ | ✅ | ✅ |
| **DNS (DoH/DoT)** | ✅ | ✅ | ✅ |
| **FakeIP DNS** | ❌ | ❌ | ✅ |
| **GeoIP/GeoSite** | ❌ (by design) | ✅ | ✅ (deprecated → rule-sets) |
| **Rule-sets** | ❌ | ❌ | ✅ |
| **Process routing** | ❌ | ❌ | ✅ |
| **Mux** | H2MUX + XUDP | Mux.Cool | smux/yamux/h2mux |
| **Stats** | Traffic callbacks (FFI) | gRPC stats API | Clash API |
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

**3. HTTPUpgrade transport** — lighter than WebSocket, increasingly popular. Better CDN performance and compatibility.

### Moderate gaps (affect user experience)

**4. FakeIP DNS** — enables proper domain-based split tunneling. Without it, split tunneling can only work at the IP level (after DNS resolution). This is a KVN app-level feature, not shoes-specific.

**5. WireGuard protocol** — popular standalone VPN protocol. Some users have WireGuard-only servers. shoes would need boringtun or similar Rust WireGuard implementation.

**6. XHTTP/SplitHTTP** — xray-core's newest transport, designed to defeat CDN fingerprinting. Growing but not yet widely deployed.

### Low-impact gaps (KVN's design handles differently)

**7. GeoIP/GeoSite routing** — KVN uses server-side routing by design. The client blocks private IPs and routes everything else to the proxy.

**8. Complex client-side routing rules** — same rationale. Rule-sets are a server concern.

**9. Mux.Cool** — shoes already has H2MUX which serves the same purpose (connection multiplexing).

**10. Clash API** — not needed for KVN's architecture (direct FFI integration, not a daemon).

---

## Feature Wishlist (prioritized)

What's worth implementing in shoes or KVN, ordered by impact:

### Tier 1 — High value, feasible

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| gRPC transport | shoes | Medium | Unblocks gRPC-only server configs |
| HTTPUpgrade transport | shoes | Low-Medium | Better CDN compatibility |
| App-based split tunneling | KVN Android | Low | Android `addDisallowedApplication()` already available |

### Tier 2 — High value, significant effort

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| uTLS fingerprinting | shoes | High | Censorship resistance for non-REALITY configs |
| FakeIP DNS | KVN app | Medium-High | Proper domain-based split tunneling |
| WireGuard protocol | shoes | High | Protocol diversity |

### Tier 3 — Nice to have

| Feature | Where | Effort | Impact |
|---------|-------|--------|--------|
| XHTTP/SplitHTTP | shoes | Medium | Newest anti-DPI transport |
| Rule-sets | KVN app | Medium | Modular routing rules |
| Subscription URL import | KVN app | Low | Server list management |

---

## shoes FFI API (current)

### iOS — C functions via `shoes.h`

```c
int shoes_init(const char *log_level);
long shoes_start(const char *config_yaml,
                 ProtectSocketCallback protect_callback,
                 ShoesTrafficCallback traffic_callback);
void shoes_stop(long handle);
bool shoes_is_running(void);
const char *shoes_get_version(void);
int shoes_set_log_file(const char *path);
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
    external fun stop(handle: Long)
    external fun isRunning(): Boolean
    external fun getVersion(): String
    external fun getLastError(): String?
    external fun setLogFile(logPath: String): Int
}
```

---

## shoes YAML Config (what KVN generates)

The `shared` module generates YAML from `ServerConfig` Kotlin data classes. TUN fd placeholder is `__TUN_FD__` — the iOS Network Extension replaces it with the real fd at startup.

### VLESS + TLS + Vision

```yaml
- device_fd: __TUN_FD__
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
    - masks: "0.0.0.0/0"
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
```

### VLESS + REALITY + Vision

```yaml
    - masks: "0.0.0.0/0"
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

Pure Swift + shoes C FFI. Hardened with:
- 14s timeout guard on `startTunnel`
- Non-blocking `stopTunnel` (async `shoes_stop`)
- `defaultPath` KVO with debounce → `rebindTunnel` (nil+reapply settings, restart shoes)
- `wake()` → debounced rebind
- Health check every 30s (`shoes_is_running()` + `cancelTunnelWithError`)
- Failed rebind → `cancelTunnelWithError` (no zombie tunnels)
- `shoes_get_last_error()` on all failure paths
- Traffic stats → `traffic-stats.json` in App Group
- Errors → `tunnel-error.txt` in App Group + Darwin notification

### Main app ↔ Extension IPC

| Channel | Direction | Purpose |
|---------|-----------|---------|
| App Group files | App → NE | `config.yaml` (with `__TUN_FD__` placeholder) |
| App Group files | NE → App | `tunnel-error.txt`, `traffic-stats.json`, `shoes-tunnel.log` |
| `sendProviderMessage` | App → NE | ping, version, status queries |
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
