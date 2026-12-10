# Architecture overview

How KVN is laid out and where the engine lives on each platform. The
per-platform detail is in the files beside this one.

### Project Structure

```
KVN/
├── shared/               # KMP module — config models, YAML generation, TunnelPlan (the one connect pipeline), saved-config model + store, VpnController/DiagnosticsLog interfaces, latency + public-IP services (no UI, no engine integration)
│   └── src/commonMain/   # Shared across all platforms
├── sharedUI/             # Compose Multiplatform UI (depends on shared)
│   ├── src/commonMain/   # Shared composables, view model, theme, navigation
│   ├── src/androidMain/  # Android-specific (QR scanner, clipboard, notification strings)
│   ├── src/desktopMain/  # Desktop actuals (version, clipboard, no QR)
│   └── src/iosMain/      # iOS entry point (MainViewController), VPN bridge
├── androidApp/           # Android app (Activity + VpnService + shoes AAR)
│   └── libs/             # shoes-release.aar (gitignored, fetched by downloadShoesAndroid)
├── desktopApp/           # Desktop app (Compose for Desktop window; the shared `TunnelController` over `ShoesDaemonEngine` / `SimulatedEngine`)
│   └── …/tray/           # Status indicator: StatusNotifierItem + dbusmenu on Linux, Compose Tray elsewhere
├── iosApp/               # Native Xcode project
│   ├── iosApp/           # Main app (SwiftUI wrapper for SharedUI via Swift Export)
│   └── KVNTunnel/        # Network Extension (pure Swift, subclasses ShoesPacketTunnelProvider)
├── build-logic/          # Gradle convention plugins — build scripts declare, this holds the logic
│   └── src/main/kotlin/com/github/kvn/gradle/
│       ├── ShoesBinaryPlugin.kt        # Registers downloadShoesAndroid / downloadShoesDaemon
│       ├── ShoesBinaryExtension.kt     # Configurable repo and release version
│       ├── DownloadShoesAssetTask.kt   # Release asset → AAR / shoesd
│       ├── DesktopPackagingPlugin.kt   # `com.github.kvn.desktop-packaging`, applied by desktopApp
│       ├── DesktopPackagingExtension.kt        # appName / installRoot / daemonBinaryName
│       ├── FixDaemonExecuteBitInAppImage.kt    # chmod +x shoesd in a finished app image
│       ├── FixDaemonExecuteBitInLinuxPackage.kt # …and inside a finished .deb / .rpm
│       ├── DownloadWintunTask.kt               # wintun.dll for the Windows installer, pinned SHA-256
│       └── VerifyStagedDaemon.kt               # MSI refuses to build without shoesd.exe + wintun.dll staged
```

### Platform Architecture

```
                    ┌──────────────────────────┐
                    │   shared (KMP module)     │
                    │   Config models, state,   │
                    │   YAML config generation   │
                    └─────────┬────────────────┘
                              │
          ┌───────────────────┼───────────────────┐
          │                   │                   │
   ┌──────▼──────┐    ┌──────▼──────┐    ┌──────▼──────┐
   │ androidApp  │    │  iosApp     │    │ desktopApp  │
   │             │    │             │    │             │
   │ shoes AAR   │    │NEVPNManager │    │ shoesd      │
   │ (JNI,       │    │+ App Group  │    │ (root daemon│
   │ in-process) │    │   IPC       │    │  gRPC/UDS)  │
   └─────────────┘    └──────┬──────┘    └─────────────┘
                             │
                    ┌────────▼────────┐
                    │ KVNTunnel       │
                    │ (Pure Swift)    │
                    │ ShoesTunnel pkg │
                    └─────────────────┘
```

| Platform | Engine | Binary | Where shoes lives |
|----------|--------|--------|-------------------|
| Android | In-process (JNI, `libshoes.so`) | androidApp/libs/shoes-release.aar | androidApp |
| iOS | Separate process (Network Extension) | `ShoesTunnel` Swift package (SwiftPM binary target → Shoes.xcframework) | Network Extension only (device Release: 14.3 MB file, 7.5 MB mapped `__TEXT`+`__DATA`); the app links `ShoesTunnelHost`, which has no engine |
| Desktop (macOS, Linux) | Separate process (`shoesd`, a privileged system daemon) over gRPC on a Unix socket | `shoesd-<os>-<arch>.tar.gz`, fetched by `downloadShoesDaemon` and bundled in the app | desktopApp |
| Desktop (Windows) | `shoesd` as a `LocalSystem` Windows service, same gRPC over an AF_UNIX socket; `SimulatedEngine` only until one is installed | `shoesd-windows-<arch>.tar.gz`, published from shoes 0.5.2, plus `wintun.dll` beside it — shoes does not ship that, so `downloadWintun` fetches it with a pinned SHA-256 | desktopApp |

**iOS key constraint:** SharedUI.framework is too heavy (Compose + Kotlin runtime) for the Network Extension's 15-50 MB memory limit. shoes statically links into the extension: the device Release executable is 14.3 MB on disk with 7.5 MB of loadable segments (measured with shoes 0.2.16), leaving ample headroom. Main app communicates via NEVPNManager + App Group IPC.

### Home network (SSTP, OpenConnect)

An SSTP or OpenConnect server can carry up to four home networks, private
IPv4 subnets the user sets on the server's form; the generated config leaves it
out of the private-range block (`docs/shoes-engine.md`). Whether a packet for
it reaches shoes is each platform's routing, **not yet verified on a device
except where noted in ROADMAP.md**:

- **Android:** the TUN takes the default routes, so the subnet enters the
  tunnel, the phone's own Wi-Fi subnet included: a phone at home on that
  Wi-Fi reaches its router the long way, out and back in through the server.
- **iOS:** `includedRoutes` is the default route with `includeAllNetworks`
  and `excludeLocalNetworks` on, so the phone's own local network bypasses
  the tunnel and any other subnet enters it.
- **Desktop:** the daemon routes `0.0.0.0/1` and `128.0.0.0/1` into the TUN,
  so the subnet enters it unless it is the machine's own connected subnet,
  whose more specific route wins.

Design: `docs/superpowers/specs/2026-11-03-home-network-access-design.md`.
