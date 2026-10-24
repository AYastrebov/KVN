# Brief — the privileged desktop daemon, macOS first

KVN is wiring shoes into its macOS desktop client. The client is a Compose
Multiplatform JVM app; its engine seam (then `DesktopEngine`, now the shared
`TunnelEngine`) already exists and runs against a simulation. What it needs from shoes is **roadmap item 4**: a
root daemon over `shoes::control`, plus the macOS pieces the daemon needs and
the tree does not yet have. This brief is the KVN side's statement of what it
will consume. Where it says "decide", the choice is yours; where it says
"must", KVN's client will be written against it.

Read first: `ROADMAP.md` §Desktop clients (items 1 and 4),
`docs/specs/2026-08-24-desktop-control-api.md`, `docs/MACOS.md`, and
`AGENTS.md`. Per AGENTS.md this is larger than a bug fix, so it starts with a
spec in `docs/specs/` and a plan in `docs/plans/`, before code.

---

## Why a daemon and not the Network Extension

KVN's developer is on an Apple Personal Team. A system extension needs the
`packet-tunnel-provider-systemextension` entitlement, which a Personal Team
cannot hold, so the `ShoesTunnel` path is closed for now. A survey of
fourteen open-source macOS VPN clients (KVN's
`docs/macos-vpn-privilege-survey.md`) found the root launchd daemon is the
majority mechanism — Tunnelblick, OpenVPN Connect, Mullvad, AmneziaVPN, the
Clash family, `tailscaled` — and that Mullvad chose it over an extension it
could have had, because an extension cannot touch `pf`. The extension work is
not wasted; it stays for a team that gets the entitlement. This daemon is the
path that works today.

Decisions KVN has already taken, so you can build against them:

- **Rust, in this repo, on `shoes::control` in-process.** Not a wrapper
  around the `shoes` binary. The whole point is `Status`, `StopReason`,
  `StopOutcome`, `stats::snapshot` and `BroadcastLogWriter` reaching the GUI
  as data instead of a log to grep.
- **gRPC over a Unix domain socket.** `tonic` on your side, grpc-kotlin on
  KVN's, one `.proto` owned by this repo. Windows later is the same service
  over a named pipe; the protocol must not assume macOS.
- **The daemon owns the TUN section of the config.** KVN sends the YAML it
  generates today, with `device_fd: 0` in the TUN entry. The daemon replaces
  that with `device_name`/`address`/`netmask`/`mtu` from its own per-OS
  policy. The GUI has no platform branches — your own spec's rule.
- **The daemon owns routes and DNS.** shoes-the-library still touches
  neither; the daemon binary does, per OS, and reverts on stop.
- **The tunnel outlives the client.** Closing the GUI leaves the session
  running; a reconnecting client asks `status` and resumes.
- **No kill switch in v1.** Routes and DNS only. Leave the shape for a `pf`
  anchor as a follow-up in the spec, do not build it.
- **Install is a subcommand run through an admin prompt.** KVN's app bundles
  the daemon binary and runs `<daemon> install` via the macOS administrator
  dialog when the socket is missing.

---

## Gaps in the tree this work must close

Found by reading `mobile` at v0.2.20 (`6a50086`); verify against HEAD.

1. **macOS device setup is missing, not just unvalidated.**
   `src/tun/tun_server.rs` `create_sync_device`: `tun_name`, `address`,
   `netmask`, `destination` and `up()` are applied only under
   `cfg(target_os = "linux")`. On macOS the crate opens a bare `utun` with a
   kernel-assigned name and no address. Add the macOS arm. Note the `tun`
   crate's macOS rules: the name must be `utunN` or absent (kernel picks the
   next free one), and the address is applied as point-to-point with
   `destination`.
2. **`validate_tun_config` has no macOS arm** (`src/config/validate.rs`,
   from ~line 1951; `docs/MACOS.md` says so). Add one that mirrors Linux for
   `DevicePolicy::Owned`: `device_name` optional, `address` required.
3. **The host must learn the interface name.** Routes and DNS need the
   `utunN` shoes ended up with. Either the daemon picks a free name and
   passes it in (needs gap 1 to honour `tun_name`), or `ServiceHandle`
   exposes the created device's name. Decide; the second is more robust to
   races with other utun users.
4. **Outbound sockets must escape the tunnel.** `bind_interface` is
   Linux/Android only (`CONFIG.md` ~line 527). Once the default route points
   into the utun, the proxy connection would loop into itself. v1 answer:
   the daemon installs a host route for each excluded address (the proxy
   server, which KVN resolves to a literal IP before sending) via the
   original default gateway, as wg-quick's `darwin.bash` does. Record in the
   spec whether `IP_BOUND_IF` on macOS outbounds is the better long-term
   answer; do not build it in v1 unless it is cheaper than the route.
5. **The daemon binary itself**, name of your choosing (`shoesd` below), a
   second `[[bin]]` in this crate, built with `control-stats` and
   `control-logs`. Desktop buffer sizing, not `network-extension` — this is
   a root process on a Mac, not a 50 MB extension.
6. **`Status::Starting`.** Your roadmap says nothing can produce it today
   and that it should land before a tray icon does. The daemon can report
   *its* Starting (device created, routes applied, engine spawned) without
   the library's, so this is not a blocker. Decide whether to close it now.
7. **Release asset.** One tarball KVN's Gradle plugin can fetch by name,
   with the SHA-256 the GitHub API reports — the existing
   `DownloadShoesAssetTask` verifies that digest. Either add the daemon to
   `shoes-macos-arm64.tar.gz` or publish `shoesd-macos-arm64.tar.gz`; say
   which in the release notes and in `README.md`.

---

## The protocol KVN will speak

**gRPC over a Unix domain socket**, `tonic` on your side, grpc-java +
grpc-kotlin with Netty's kqueue transport on KVN's. The `.proto` is the
contract and lives in this repo; KVN vendors a copy and pins it to the shoes
release. Windows later is the same service over a named pipe, which
grpc-java and tonic both support.

Socket: a path under `/var/run`, owner `root`, mode `0660`, group decided
by an install flag (default `admin`). Serve with `serve_with_incoming` on a
`UnixListener` and read `UdsConnectInfo::peer_cred` on every call; reject a
uid that is neither 0 nor a member of that group with `PERMISSION_DENIED`.
Peer credentials are the authentication; there is no token and no TLS. Do
not add a TCP listener "for convenience" — a loopback port is reachable by
every process on the machine and is the Clash family's weakness.

```proto
syntax = "proto3";
package shoes.daemon.v1;

service Daemon {
  rpc Hello(HelloRequest) returns (HelloReply);
  rpc Start(StartRequest) returns (StartReply);
  rpc Stop(StopRequest) returns (StopReply);
  rpc GetStatus(StatusRequest) returns (Status);
  rpc WatchStatus(StatusRequest) returns (stream Status);   // current state first, then every transition
  rpc WatchStats(StatsRequest) returns (stream Stats);      // at interval_ms, only while RUNNING
  rpc WatchLogs(LogsRequest) returns (stream LogLine);      // backlog first, then live
}

message HelloRequest { string client = 1; string client_version = 2; }
message HelloReply {
  uint32 protocol = 1;            // 1
  string daemon_version = 2;
  string engine_version = 3;
  repeated string capabilities = 4;  // "routes", "dns"; a Linux build without DNS omits "dns"
}

message StartRequest {
  string yaml = 1;                // verbatim from KVN, TUN entry still carries device_fd: 0
  repeated string exclude = 2;    // literal IPs that must bypass the tunnel (the proxy server)
  repeated string dns = 3;        // resolvers to advertise to the host; inside the tunnel by design
}
message StartReply {}             // returned once the session is STARTING

message StopRequest {}
message StopReply { enum Outcome { RELEASED = 0; TIMED_OUT = 1; } Outcome outcome = 1; }  // mirrors StopOutcome; RELEASED when nothing ran

message StatusRequest {}
message Status {
  enum State { STOPPED = 0; STARTING = 1; RUNNING = 2; STOPPING = 3; }
  State state = 1;
  string reason = 2;              // only with STOPPED: "requested" or the failure message
  uint64 uptime_ms = 3;
  uint64 upload_bytes = 4;
  uint64 download_bytes = 5;
  string interface = 6;           // "utun4"
}

message StatsRequest { uint32 interval_ms = 1; }
message Stats { uint64 upload_bytes = 1; uint64 download_bytes = 2; }   // cumulative since RUNNING

message LogsRequest { string level = 1; }
message LogLine { string level = 1; string target = 2; string message = 3; uint64 at_ms = 4; }
```

Errors are gRPC status codes with the message in `status.message`, and KVN
switches on the code: `ALREADY_EXISTS` (a session exists), `NOT_FOUND`
(`Stop` with nothing running is *not* an error — it returns `RELEASED`;
this code is for anything that needs a session and has none),
`INVALID_ARGUMENT` (shoes' own parse/validate error, verbatim),
`FAILED_PRECONDITION` (could not create the utun), `UNAVAILABLE` (routes or
DNS failed; the daemon has already reverted what it applied),
`PERMISSION_DENIED`, `INTERNAL` for the rest. Log lines come from
`BroadcastLogWriter`, subject to the same `Directive` filtering as every
sink (your spec's security note); a slow log subscriber loses lines rather
than stalling the writer.

Why gRPC and not JSON lines: streaming status, stats and logs as three
typed server streams is exactly gRPC's shape, the `.proto` is a contract
both repos can lint against, and `tonic` is small. What it costs KVN is
Netty plus the kqueue native transport, because grpc-java's built-in Unix
socket provider is epoll-only and does nothing on macOS; KVN builds the
channel by hand there. KVN considered kotlinx-rpc's gRPC integration and
rejected it for now: its client only accepts a host/port or target string,
with no way to hand it a custom channel, so it cannot reach a Unix socket
on macOS at all.

Rules KVN holds you to, because the survey found each one violated in the
wild:

- Nothing that crossed the socket is ever interpolated into a shell. If a
  route or DNS step shells out, it is `Command` with argv, and the
  arguments are parsed IPs re-serialised, not strings passed through.
  OpenVPN Connect shipped CVE-2026-9560 by doing otherwise.
- The YAML is validated by `prepare_from_config` before anything
  privileged happens, and a second `Start` while a session exists is
  `ALREADY_EXISTS`, never a silent replace.
- Log lines cross a privilege boundary to a user session. Whatever must
  not be in the log file must not be in a log line; the sink does no
  redaction. Your spec already says this.

---

## macOS network setup, v1

What the daemon does between device creation and `Running`, and undoes on
stop or on any failure after the point it was applied:

- **Interface.** `10.0.0.2` peer `10.0.0.1`, netmask `255.255.255.0`, MTU
  from the config (KVN writes 1500 for desktop). These are the values the
  iOS provider uses; keep them so a config behaves the same on both.
- **Routes.** `0.0.0.0/1` and `128.0.0.0/1` via the utun, plus one host
  route per `exclude` address via the pre-tunnel default gateway, read from
  the routing table at start (`route -n get default`, or `PF_ROUTE`
  directly — decide; Mullvad and AmneziaVPN use the socket, wg-quick the
  command). Watch for a gateway change while up and re-apply the host
  routes; the Mac moving from Wi-Fi to Ethernet is the ordinary case.
- **IPv6.** The utun has no v6 address in v1. State in the spec what
  happens to v6 traffic — leaks to the physical interface unless `::/1` and
  `8000::/1` are also pointed at the utun (where shoes drops them) — and
  pick one. Silent leak is not an option; silent drop is acceptable for v1
  if documented.
- **DNS.** Set the `dns` addresses on `State:/Network/Service/<primary>/DNS`
  and `Setup:` through `SCDynamicStore`, remember what was there, restore
  on stop, and re-apply when the store changes underneath you. Not
  `networksetup`: Clash Nyanpasu's DNS has been broken since macOS 14.3
  that way (libnyanpasu/nyanpasu-service#26). Flush `mDNSResponder` after.
- **Revert on crash.** A daemon that dies with routes applied leaves the
  Mac offline. Write what was applied to a root-owned state file before
  applying; on start, if the file exists, revert it first.

---

## Lifecycle and install

- `shoesd install [--group admin]`: copy the running executable to a
  root-owned path (`/Library/PrivilegedHelperTools/` or your choice),
  `root:wheel 0755`, write `/Library/LaunchDaemons/<label>.plist` with
  `KeepAlive` and the socket, `launchctl bootstrap system`. **Never run the
  daemon from the path it was invoked at** — that is inside a user-writable
  app bundle, and a root daemon on a user-writable binary is a privilege
  escalation. `uninstall` reverses it, stopping any session first.
- One session per daemon. `start` while a session exists is
  `already_running`.
- Client disconnect does nothing to the session.
- Engine death (`on_exit` with a reason) → routes and DNS reverted →
  `status` event `stopped` with the reason → the reason is also kept for
  the next `status` request, since the GUI may not have been connected.
- `SIGTERM` → stop the session, revert, exit.

---

## What is deliberately not asked for

- No SOCKS/HTTP listener of any kind — KVN's founding rule.
- No share-link parsing; your spec already places it in the GUI repo.
- No Network Extension changes; `ShoesTunnel` stays as it is.
- No Linux or Windows implementation of routes/DNS. The protocol and the
  daemon's structure must leave room (`capabilities`), the arms may be
  `unimplemented` with a clear error.
- No `pf`, no kill switch, no split tunnelling, no tray, no GUI.

---

## Verification KVN will ask about

This is the first time shoes' macOS `utun` path runs at all
(`docs/MACOS.md`: "The tunnel has not run on macOS"). Before reporting done:

1. A live run on Apple Silicon: `start` with a real VLESS or AmneziaWG
   config, `curl` through the tunnel, `stop`, and the routing table and
   `scutil --dns` identical before and after. Paste both diffs.
2. The revert-on-crash path: `kill -9` the daemon mid-session, start it
   again, show the routes and DNS come back.
3. Peer check: a call from a uid outside the group gets `PERMISSION_DENIED`
   as a gRPC status, not a dropped socket.
4. RSS of the daemon idle and under a sustained download, since this is
   the first desktop-sized buffer configuration to run on macOS, and the
   number `docs/MACOS.md` says is unknown.
5. `cargo test` on macOS and Linux, and the existing `mobile.yml` link
   checks still green — the new bin must not pull `control-logs` into the
   mobile artifacts.

Reply in the shape of the earlier briefs: what landed with file paths, what
was measured with numbers, what was decided where this brief said "decide",
and what was left open with the reason.
