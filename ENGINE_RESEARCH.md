# KRay — VPN Engine Research

Research into proxy engines and open-source client architectures conducted during initial project design. Focused on what is directly actionable for KRay's implementation.

---

## Engine Decision: shoes (Rust) — Final

**Rationale:**

- **iOS memory footprint** — shoes statically links to ~17-19 MB in the Network Extension binary (measured). libXray is a 77 MB dynamic framework that loads in full — larger than the NE memory budget before writing a single line of extension code.
- **Android size** — shoes AAR is 10 MB (measured) vs libXray ~15-20 MB.
- **Simpler API** — `ShoesNative.start(yaml, protectCallback): Long`. TUN fd embedded in YAML config. One callback. No base64 encoding, no separate `setTunFd()` call.
- **Idiomatic Kotlin wrapper** — `ShoesNative.kt` is hand-written with `fun interface`, KDoc, and clean types. No gomobile boilerplate.
- **Simpler build** — `cargo-ndk` for Android, `cargo` + `xcodebuild` for iOS. No gomobile, no Python, no custom fork.
- **No GeoIP/GeoSite needed** — routing is server-side. The client only needs to block private IPs (hardcoded CIDR list) and route all other traffic to the proxy. shoes YAML mask rules handle this perfectly.
- **MIT license** — compatible with KRay's GPL-3.0.

sing-box and libXray were evaluated and rejected. This decision is final.

---

## iOS Binary Size Test (measured)

Test: compile a Swift file calling all shoes entry points, link against `Shoes.xcframework/ios-arm64-simulator/libshoes.a`, strip.

```
shoes linked + stripped (natural DCE)    17 MB
shoes linked + stripped (-force_load)    19 MB   ← upper bound, all code included

libXray dynamic framework (ios-arm64)    77 MB   ← loaded in full at runtime
```

**Compressed (IPA / App Store download):**
```
shoes:   7 MB
libXray: 20 MB
```

The libXray dynamic framework occupies ~77 MB of the Network Extension's memory budget before any Swift extension code runs. shoes leaves ~30 MB of headroom in a 50 MB budget.

---

## Engine Comparison Table

All sizes measured from actual build artifacts.

| | **shoes** (selected) | **libXray** (Xray-core) | **libbox** (sing-box) |
|---|---|---|---|
| **Language** | Rust | Go | Go |
| **License** | MIT | MPL-2.0 | GPL-3.0 |
| **KRay license compat** | Yes | Yes | Yes |
| **Android build** | `cargo-ndk` + Gradle | `python3 build/main.py android` | Custom gomobile fork + 15 build tags |
| **iOS build** | `cargo` + `xcodebuild` | `python3 build/main.py apple gomobile` | Custom gomobile fork + 15 build tags |
| **Build complexity** | Low | Moderate | High |
| **AAR size** | **10 MB** | ~15-20 MB | ~30-50 MB |
| **iOS linked binary** | **17-19 MB** (static, stripped) | 77 MB (dynamic, loads in full) | ~40+ MB |
| **iOS min deployment** | 16.0 | 15.0 | 15.0 |
| **Memory model** | Tokio async, no GC, 2-thread on iOS | Go GC + goroutines | Go GC + goroutines |
| **TUN stack** | smoltcp (no fixed buffers) | gVisor (8MB RX + 6MB TX fixed) | gVisor (optional) |
| **TUN fd passing** | `device_fd: $fd` in YAML | `SetTunFd(fd)` before `RunXray()` | libbox calls back `OpenTun()` |
| **Socket protection** | `SocketProtector` fun interface — 1 method | `RegisterDialerController` — 1 method | `PlatformInterface` — 17 methods |
| **Kotlin API** | Hand-written, idiomatic | gomobile-generated | gomobile-generated |
| **Start/stop API** | `start(yaml, callback): Long` / `stop(handle)` | `runXray(base64)` / `stopXray()` | `CommandServer.startOrReloadService()` |
| **Config format** | YAML | JSON (base64-encoded) | JSON |
| **GeoIP/GeoSite** | Not needed (server-side routing) | Yes (.dat files) | Yes (rule-sets) |
| **Private IP blocking** | CIDR masks in YAML | `geoip:private → blackhole` | routing rules |
| **Protocols** | VLESS+XTLS/Reality, VMess, Trojan, SS, Hysteria2, TUIC, ShadowTLS, Snell, AnyTLS | VLESS+XTLS, VMess, Trojan, SS, WG, Hysteria | Same + SSH, Tor, Naive, WG… |
| **KRay verdict** | **Selected** | Rejected (77 MB iOS) | Rejected (binary size + complexity) |

---

## shoes API (What We Call)

### Android — `com.shoesproxy.ShoesNative`

```kotlin
// 1. Init once (e.g. in Application.onCreate)
ShoesNative.init("info")  // log level: error/warn/info/debug/trace

// 2. Start from VpnService (tunFd from VpnService.Builder.establish().detachFd())
val handle = ShoesNative.start(configYaml) { fd -> protect(fd) }

// 3. Stop
ShoesNative.stop(handle)

// Helpers
ShoesNative.isRunning(): Boolean
ShoesNative.getVersion(): String
ShoesNative.setLogFile(path): Int
```

### iOS — C functions via bridging header (`#include "shoes.h"`)

```swift
shoes_init("info")
let handle = shoes_start(configYaml) { fd in self.protectSocket(fd) }
shoes_stop(handle)
shoes_is_running()
shoes_get_version()
shoes_set_log_file(path)
```

---

## shoes YAML Config (What We Generate)

The `shared` module generates YAML strings from `ServerConfig` Kotlin data classes. No base64 encoding — plain text passed directly to `ShoesNative.start()`.

### Minimal secure config (VLESS + Reality)

```yaml
- device_fd: $tunFd
  address: "10.0.0.2"
  netmask: "255.255.255.0"
  mtu: 9000
  tcp_enabled: true
  udp_enabled: true
  rules:
    # Block private IPs — SSRF prevention (replaces geoip:private → blackhole)
    - masks:
        - "10.0.0.0/8"
        - "172.16.0.0/12"
        - "192.168.0.0/16"
        - "127.0.0.0/8"
        - "169.254.0.0/16"
        - "::1/128"
        - "fc00::/7"
      action: deny
    # All other traffic → VLESS proxy
    - masks: "0.0.0.0/0"
      action: allow
      client_chain:
        - address: "server.example.com:443"
          protocol:
            type: tls
            sni_hostname: "server.example.com"
            reality:
              public_key: "$publicKey"
              short_id: "$shortId"
            protocol:
              type: vless
              user_id: "$uuid"
              udp_enabled: true
              vision: true   # xtls-rprx-vision
```

No inbounds, no local listeners — by design.

### Why GeoIP/GeoSite is not needed

Routing decisions (bypass domestic IPs, block ads by domain) are **server-side concerns**. The client sends all traffic to the proxy; the server routes it. The client only needs:
1. Block RFC-1918 / loopback locally (SSRF prevention) — fixed CIDR list, no GeoIP
2. Route everything else to the proxy

Split tunneling by app (Alpha milestone) uses `VpnService.Builder.addDisallowedApplication()` on Android, not routing rules.

---

## Android VPN Integration

```kotlin
// In KrayVpnService : VpnService()

ShoesNative.init("info")

val pfd = Builder()
    .addAddress("10.0.0.2", 24)
    .addRoute("0.0.0.0", 0)         // full tunnel
    .addDnsServer("1.1.1.1")
    .setMtu(9000)
    .setBlocking(false)
    .establish()!!

val tunFd = pfd.detachFd()          // detach so shoes owns the fd lifetime

val yaml = ShoesConfigGenerator.generate(serverConfig, tunFd)

shoesHandle = ShoesNative.start(yaml) { fd -> protect(fd) }
```

Key differences from libXray:
- TUN fd is passed **in the YAML** — no separate `setTunFd()` call
- `detachFd()` not `fd` — shoes takes ownership of the fd lifecycle
- Socket protection is a Kotlin `fun interface` lambda — no extra class needed

---

## iOS Network Extension Integration

```swift
// In PacketTunnelProvider : NEPacketTunnelProvider

override func startTunnel(options: [String: NSObject]?) async throws {

    // 1. Configure tunnel network settings
    let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "10.0.0.1")
    settings.ipv4Settings = NEIPv4Settings(addresses: ["10.0.0.2"], subnetMasks: ["255.255.255.0"])
    settings.ipv4Settings?.includedRoutes = [NEIPv4Route.default()]
    settings.dnsSettings = NEDNSSettings(servers: ["1.1.1.1"])
    try await setTunnelNetworkSettings(settings)

    // 2. Get TUN fd from packet flow
    let tunFd = packetFlow.value(forKeyPath: "socket.fileDescriptor") as! Int32

    // 3. Read config from App Group container (written by main app)
    let containerURL = FileManager.default.containerURL(
        forSecurityApplicationGroupIdentifier: "group.com.github.ayastrebov.kray")!
    let configTemplate = try String(contentsOf: containerURL.appendingPathComponent("config.yaml"))

    // 4. Inject the TUN fd into the config
    let config = configTemplate.replacingOccurrences(of: "$tunFd", with: "\(tunFd)")

    // 5. Start shoes
    shoes_init("info")
    shoesHandle = shoes_start(config) { [weak self] fd in
        self?.protectSocket(fd) ?? false
    }
}

override func stopTunnel(with reason: NEProviderStopReason) async {
    shoes_stop(shoesHandle)
}
```

App ↔ Extension IPC:
- **Config delivery**: main app writes `config.yaml` (with `$tunFd` placeholder) to App Group container
- **Start/stop**: `NEVPNManager.shared().connection.startVPNTunnel()`
- **Status**: observe `NEVPNStatusDidChange` + `NETunnelProviderSession.status`
- **Ping**: `sendProviderMessage(Data("ping".utf8))` → extension responds in `handleAppMessage`

---

## Config Generation in Kotlin

The `shared` module owns YAML generation — same pattern as v2rayNG with Xray JSON, but for shoes YAML.

```kotlin
object ShoesConfigGenerator {

    fun generate(server: ServerConfig, tunFd: Int): String = buildString {
        appendLine("- device_fd: $tunFd")
        appendLine("  address: \"10.0.0.2\"")
        appendLine("  netmask: \"255.255.255.0\"")
        appendLine("  mtu: 9000")
        appendLine("  tcp_enabled: true")
        appendLine("  udp_enabled: true")
        appendLine("  rules:")
        appendPrivateIpDenyRules()
        appendProxyRule(server)
    }

    private fun StringBuilder.appendPrivateIpDenyRules() {
        appendLine("    - masks:")
        listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
               "127.0.0.0/8", "169.254.0.0/16", "::1/128", "fc00::/7")
            .forEach { appendLine("        - \"$it\"") }
        appendLine("      action: deny")
    }

    private fun StringBuilder.appendProxyRule(server: ServerConfig) {
        appendLine("    - masks: \"0.0.0.0/0\"")
        appendLine("      action: allow")
        appendLine("      client_chain:")
        when (server) {
            is VlessConfig -> appendVlessChain(server)
            is VmessConfig -> appendVmessChain(server)
            is TrojanConfig -> appendTrojanChain(server)
            is ShadowsocksConfig -> appendShadowsocksChain(server)
        }
    }
}
```

---

## What NOT to Do (Happ Anti-Patterns)

1. **Never open a local SOCKS/HTTP listener** — any app on the device can use it to discover the VPN exit IP. KRay uses TUN-only mode.
2. **Never expose a management API without authentication** — Happ exposed Xray's `HandlerService`, allowing any local app to dump encryption keys.
3. **Never fork the engine and fall behind upstream** — pin versions explicitly, update deliberately.
4. **Never send HWID or telemetry** — KRay has none.

---

## Protocol Support (shoes)

| Protocol | Share link | MVP | Alpha | Notes |
|----------|-----------|-----|-------|-------|
| VLESS | `vless://` | x | x | With XTLS Vision + REALITY |
| VMess | `vmess://` | | x | Legacy, widely deployed |
| Trojan | `trojan://` | | x | Simple password + TLS |
| Shadowsocks | `ss://` | | x | SS2022 recommended |
| Hysteria v2 | `hysteria2://` | | | Beta |
| TUIC v5 | (config) | | | Beta |
| ShadowTLS | (config) | | | Beta |

Transports: TCP (default), WebSocket, TLS, REALITY, H2MUX (sing-box compatible mux)
