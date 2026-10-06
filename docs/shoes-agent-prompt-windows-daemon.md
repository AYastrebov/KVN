# Brief — `shoesd` on Windows 11

`shoesd` runs on macOS and Linux. This brief asks for its Windows arm: a
Windows service hosting `shoes::control` over the existing wintun backend,
serving the same gRPC protocol on an AF_UNIX socket, and configuring routes and
DNS around the tunnel. It is the sibling of
`shoes-agent-prompt-desktop-daemon.md` and `shoes-agent-prompt-linux-daemon.md`,
and everything those briefs decided still stands unless this one says
otherwise.

Read first: the Linux brief and its spec and plan, `src/bin/shoesd/`,
`src/tun/wintun_device.rs`, `docs/specs/2026-08-27-windows-tun-backend.md`, and
`AGENTS.md`. Per AGENTS.md this is larger than a bug fix, so it starts with a
spec and a plan before code.

**KVN's side is already built** against the contract below and is waiting on
this release; see "What KVN already does" at the end. The shoes side is
implemented in AYastrebov/shoes#42 (spec:
`docs/specs/2026-10-06-windows-privileged-daemon.md` there). Where this brief fixes a
name, a path or an exit code, KVN depends on it — change one only together
with KVN.

---

## 1. Transport — AF_UNIX, not a named pipe

Earlier briefs said Windows would be "the same service over a named pipe,
which grpc-java and tonic both support". Half of that is wrong: **grpc-java
and Netty have no named-pipe transport.** tonic could serve a pipe; KVN could
not dial it without a hand-written HTTP/2 transport.

What does work, and is measured rather than assumed: Windows 10 1803 and later
have AF_UNIX sockets, the JDK opens them (JDK 16+), and Netty 4.2's
`NioDomainSocketChannel` carries grpc-java over them. KVN's
`DaemonChannelTest` binds a real socket on Windows 11 and completes a `Hello`
RPC through exactly the client code the app uses. So the protocol, the
`.proto` and the client are the macOS/Linux ones, unchanged.

Your side: tokio has no AF_UNIX listener on Windows (`tokio::net::UnixListener`
is `cfg(unix)`). Serving tonic over one needs an `Incoming` of your own —
`uds_windows` wrapped for tokio, or a small mio/`windows-sys` listener. Your
choice; say which in the spec.

## 2. Socket path and who can create it

**`%ProgramFiles%\shoesd\shoesd.sock`** — normally
`C:\Program Files\shoesd\shoesd.sock`. KVN resolves `%ProgramFiles%` from its
environment (falling back to `C:\Program Files`) and expects the socket there;
a mismatch is a connection failure, not a fallback.

Why not `%ProgramData%`, the usual home for service state: any user can create
a subdirectory of `%ProgramData%`, so a standard user could pre-create
`shoesd\` with a socket of their own before the daemon is installed and receive
every config KVN sends — credentials included. `/var/run` closes that on Unix
because only root can write there; `%ProgramFiles%` is the Windows equivalent.
KVN considered checking the directory's owner instead and could not do it
robustly: the JDK cannot look up a principal by SID, and account names are
localised. So **placement is the anti-squatting check**, and two things follow
for you:

- Create `%ProgramFiles%\shoesd\` with an explicit DACL — SYSTEM and
  Administrators full control, nothing writable by anyone else — rather than
  trusting inheritance.
- Never loosen the directory to let clients connect. Grant what connecting
  needs on the **socket file** only. Verify on a real system which access
  right a Windows AF_UNIX `connect` checks; do not assume Linux's "write
  permission on the socket".

## 3. Who may connect

On Linux the socket's group is the admin group, detected at install. Do **not**
translate that to "BUILTIN\Administrators" on Windows: under UAC an
administrator's *unelevated* token — which is what KVN runs with — carries the
Administrators SID as **deny-only**, so an ACL granting Administrators lets
nobody in except elevated processes.

Peer identity is available: `WSAIoctl(SIO_AF_UNIX_GETPEERPID)` gives the
client's PID, and its process token gives the user SID. Decide the policy in
the spec and say what you chose. Two reasonable ones:

- **Interactive users** (`S-1-5-4`) on the socket file, with the peer check
  logging who connected — the posture of most Windows VPN services, where the
  service is a per-machine resource.
- **The installing user**, recorded at install — but note `shoesd install`
  runs elevated, and with over-the-shoulder elevation the elevated token is
  the *administrator's*, not the user who clicked. KVN passes nothing about
  the invoking user today; if this needs it, say what and KVN will add it.

Either way, a refused peer gets `PERMISSION_DENIED` as a gRPC status, not a
dropped socket — same as Linux.

## 4. The service

- A Windows service named **`shoesd`** (KVN tells users to run
  `sc.exe query shoesd` when the daemon does not come up), `LocalSystem`,
  automatic start, with SCM recovery actions set to restart on failure. The
  `windows-service` crate is the obvious host.
- `capabilities()` returns `["routes", "dns"]`.
- **The daemon owns the TUN section**, as on macOS and Linux. On Windows that
  means rewriting it to the wintun shape: `device_name`, an IPv4 `address`
  and `netmask` (required), no `destination` (refused), no `device_fd`
  (refused). KVN does not branch on this.
- Do not build with `network-extension` — the desktop buffer budget applies.

## 5. Install

KVN raises UAC with `Start-Process -Verb RunAs` on
`<app>\app\resources\shoesd.exe install` and waits for it to exit.
`shoesd install` only needs to work when it is already elevated.

- **Never run from the invoked path**, for the usual reason: it is inside an
  app install that may be per-user and user-writable. Copy the running
  executable to `%ProgramFiles%\shoesd\shoesd.exe`, register the service on
  *that* path, start it.
- **wintun.dll — KVN ships it, shoes does not.** shoes already declines to
  bundle WireGuard's signed binary in its Windows releases (`build.yml`), and
  that stands for `shoesd` too: embedding it was considered and declined.
  `shoesd install` copies `wintun.dll` from beside the invoked `shoesd.exe`
  into `%ProgramFiles%\shoesd\`, and fails with its own exit code if there is
  none. KVN's MSI puts it there: its `downloadWintun` task fetches the
  official `wintun-0.14.1.zip` from wintun.net, enforces a pinned SHA-256
  (the one WireGuard's own build pins), and stages the DLL and its
  `LICENSE.txt` beside `shoesd.exe`. The license allows exactly this —
  unmodified, alongside software that uses it through its API.
- **Exit codes are the only feedback.** `Start-Process -Verb RunAs` cannot
  redirect the elevated child's output, so KVN shows a failed install as
  "the installer exited with code N" and nothing more. Use distinct non-zero
  codes per failure class, document them, and write a human-readable log to
  `%ProgramFiles%\shoesd\install.log`. **Never exit 1223** — that is
  `ERROR_CANCELLED`, which KVN reads as "the user dismissed the UAC prompt".
- KVN polls for the socket for 10 s after a successful exit. Return once the
  service is started; binding a moment later is fine.
- `uninstall` reverses it, stopping any session first, as on the other two.

## 6. Host networking

The same plan the Linux arm applies, over the Windows APIs.

**Routes** through the IP Helper API (`CreateIpForwardEntry2` /
`DeleteIpForwardEntry2`): the split default (`0.0.0.0/1`, `128.0.0.0/1`) on the
wintun interface, and a host route to the proxy server via the original
gateway. A route monitor (`NotifyRouteChange2`) re-points the exclusion route
when the default gateway changes. IPv6: `::/1` and `8000::/1` to the tunnel as
rejects, `refuse_ipv6` as on the other two.

**DNS — the Windows-specific leak.** Setting DNS servers on the wintun adapter
is not enough. Windows' smart multi-homed name resolution sends each query out
of every interface in parallel and takes the first answer, so the local
resolver still sees every hostname — the leak KVN's encrypted-DNS rule exists
to prevent. Add a **Name Resolution Policy Table rule for the `.` namespace**
pointing at the tunnel's resolver for the session, and remove it on stop. If
you find NRPT insufficient on a real system (some VPNs also block port 53 off
the tunnel with WFP), say what you measured. Log which mechanism ran, as the
Linux arm logs its backend.

**Revert** on stop, and after a crash from a record written before each change,
as on the other two. Name in the reply which pieces Windows cleans up by itself
when the wintun adapter goes away (its routes) and which the record must undo
(the NRPT rule, the exclusion route).

## 7. Release assets

`shoesd-windows-x86_64.tar.gz` and `shoesd-windows-arm64.tar.gz`, each holding
a single bare `shoesd.exe` (no wintun.dll), with the SHA-256 the GitHub API reports — KVN's
`DownloadShoesAssetTask` verifies that digest and refuses an archive with more
than one entry. Name them in the release notes and `README.md` beside the
macOS and Linux ones.

---

## Explicitly not asked for

- No kill switch. WFP is the Windows mechanism; leave room for it as the
  other arms leave room for `pf` and `nftables`, and do not build it.
- No named pipe, for the reason in §1.
- No IPv6 inside the tunnel.
- No MSI-time service registration. KVN's installer is Compose's jpackage
  MSI, which offers no service-install hook; the in-app `shoesd install` flow
  is the same on all three platforms.

---

## Verification KVN will ask about

1. A live run on Windows 11: `start` with a real VLESS or WireGuard config,
   `curl` through the tunnel, `stop`, and `route print` plus
   `Get-DnsClientNrptRule` identical before and after.
2. **DNS leak**: with the tunnel up, a capture on the physical adapter shows no
   port-53 traffic for a lookup made through the tunnel.
3. Revert on crash: kill the service process mid-session, let SCM restart it,
   show routes and NRPT come back clean.
4. Network change mid-session: Ethernet to Wi-Fi, exclusion route re-pointed.
5. Peer check: an unelevated process from a user outside the chosen policy gets
   `PERMISSION_DENIED`. And the inverse, the case that matters: **KVN running
   unelevated as an administrator in Admin Approval Mode can connect** — the
   deny-only trap in §3.
6. Squatting: as a standard user, try to create `%ProgramFiles%\shoesd\`
   before install; show it is refused.
7. Install exit codes: a forced failure returns its documented code and writes
   `install.log`.

Reply in the shape of the earlier briefs: what landed with file paths, what
did not and why, and the answers above.

---

## What KVN already does

So the two halves can be read against each other (KVN repo, `desktopApp/`
unless noted):

- `daemon/DaemonChannel.kt` — epoll → kqueue → JDK NIO; the NIO branch is
  Windows' transport and a fallback elsewhere.
- `daemon/DaemonPaths.kt` — `socketPathFor` (the §2 path), `shoesd.exe`, and
  `hasDaemon`, which now includes Windows.
- `daemon/Elevation.kt` — `UacElevation`, running
  `src/main/resources/daemon/uac-install.ps1`; 1223 is read as a cancel.
- `Main.kt` — `selectEngine` gives Windows the real engine when the socket
  exists, and the simulation otherwise.
- `build-logic` — `downloadWintun` stages `wintun.dll` and its license under
  `desktopApp/daemon/windows-<arch>/`, and a Windows MSI refuses to build
  without both `shoesd.exe` and `wintun.dll` staged (`VerifyStagedDaemon`).
  `daemonAssetName` names no Windows asset
  until one is published: `:desktopApp:run` depends on the download, so
  naming a missing asset would break every development run on Windows. Adding
  the two names from §7 is the one KVN change this release needs.
