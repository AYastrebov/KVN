# Desktop (macOS, Linux, Windows)

The engine is not a subprocess. `shoesd` is a privileged system daemon — under
launchd, systemd or the Windows SCM — that owns the tunnel device, routes and
DNS. The app reaches it over gRPC on a Unix domain socket,
`/var/run/shoesd/shoesd.sock` (`%ProgramFiles%\shoesd\shoesd.sock` on
Windows, AF_UNIX there too and never a named pipe), authenticated by peer
credentials: no token, no TLS, never TCP.

## The daemon design

- **Desktop drives a privileged daemon, not an in-process engine** —
  `shoesd` runs as root under launchd or systemd, owns the tunnel device,
  routes and DNS, and is reached over gRPC on a Unix domain socket
  authenticated by peer credentials. The tunnel outlives the app, so closing
  the window does not drop the VPN and a relaunch adopts the running session.
  The app bundles the binary but never executes it from the bundle —
  `shoesd install`, raised through `pkexec` on Linux and the administrator
  dialog on macOS, copies it somewhere root-owned first, because a root daemon
  running from a user-writable path is a privilege escalation. `selectEngine`
  in `EngineSelection.kt` is the only place that branches on the operating system, and
  `hasDaemon` is its list. `DaemonChannel` picks epoll or kqueue by
  asking Netty which loaded rather than by reading `os.name` — grpc-java's own
  Unix-socket provider is epoll-only, so naming the transport is what lets one
  code path serve both — and falls back to the JDK's own AF_UNIX channel
  (Netty's `NioDomainSocketChannel`) where neither loaded. Every branch pins
  the HTTP/2 `:authority` to `localhost`: grpc-java otherwise derives it from
  the address, which for a Unix socket is its path, and hyper's h2 resets a
  stream whose authority is not a URI authority before tonic sees it. The
  native branches lacked the override until the first live run, when every
  RPC failed with `RST_STREAM PROTOCOL_ERROR` and the daemon logged nothing;
  grpc-java's own server, which the unit tests use, accepts any authority.
  **Windows is the same design, not a different one**: `shoesd` as a
  `LocalSystem` service, the same gRPC on an AF_UNIX socket (Windows 10 1803+)
  through that NIO branch — measured: `DaemonChannelTest` completes an RPC on
  Windows 11. Not a named pipe, because grpc-java and Netty have no pipe
  transport. The socket lives at `%ProgramFiles%\shoesd\shoesd.sock` because
  a standard user cannot create anything there, where `%ProgramData%` would
  let one pre-create `shoesd\` and squat the socket; a client-side owner
  check was the alternative and cannot be done robustly (no SID lookup in the
  JDK, localised account names). Install is UAC via `Start-Process -Verb
  RunAs` (`UacElevation`, script in `resources/daemon/uac-install.ps1`), which
  cannot capture the child's output, so a failure is reported by exit code and
  1223 means the prompt was dismissed. The daemon shipped in shoes 0.5.2 and
  first carried traffic for this client on 2026-10-25 — install through the
  UAC dialog, connect, revert of routes, NRPT and adapter DNS, crash recovery
  and adoption.
  Windows drops IPv6 by routing it to loopback, which blackholes a v6 connect
  until the client's own timeout rather than refusing it. One gap is
  recorded rather than fixed: an adopted session (the app relaunched over a tunnel
  that was already running) shows frozen counters, because the status watch
  sees the session but `WatchStats` only starts from this client's own
  `start()`. A stop this client did not ask for, by another client or by the
  daemon's own shutdown, is shown as "stopped unexpectedly". When the status
  stream drops and the daemon does not answer within 10 seconds, the UI says
  that KVN lost contact with its helper (`StartFailure.HELPER_LOST`). The vendored
  `daemon.proto` sets no `option java_multiple_files`, so protoc nests every
  message under a `DaemonOuterClass` wrapper; `DaemonTypes.kt` aliases the
  nested types back to short names and deletes wholesale if a
  future shoes release adds that option.

## When there is no usable daemon

KVN opens whatever the state of the daemon, and Connect says what is wrong:

- **No daemon listening:** `selectEngine` picks `UnavailableEngine`, whose every
  start fails with `StartFailure.NO_HELPER`. The engine is chosen at launch, so
  a helper installed later needs a restart of KVN, which the message says.
- **A daemon older than `MIN_ENGINE`** (`ShoesDaemonEngine.kt`), left there by a
  declined or failed update: refused after `Hello` and before `Start`, for every
  session, with `OutdatedHelper`. shoes refuses a config field it does not know,
  so the alternative is a parser's message for some protocols and not others. A
  daemon built from a shoes checkout reports `0.0.0` and is let through.

`SimulatedEngine`, which reports Connected and tunnels nothing, is for UI work
and runs only with `KVN_SIMULATED_ENGINE=true` in the environment; no install or
update is offered then. Until 2026-12-11 it was the fallback for a missing
daemon, and a user could not tell it from a VPN.

## What has run

Linux carried traffic on 2026-10-23 — `shoesd 0.8.0` on Fedora 44 against a
VLESS + REALITY server: connect, exit address changed, counters moved, stop,
routes and `resolvectl` state byte-identical to before, `kill -9` of the
daemon recovered by its restart. The run itself is `desktopApp`'s `LiveTunnelTest`, which is skipped unless
`KVN_LIVE_LINK_FILE` names a file holding a share link *and* the daemon's
socket exists, because it reroutes the whole host for its duration:

```bash
KVN_LIVE_LINK_FILE=/path/to/link ./gradlew :desktopApp:test --tests '*LiveTunnelTest*' --rerun
```

Two things that run taught which the design did not say: after a `kill -9`
the exclusion host route is not the only survivor — where the daemon does not
carry IPv6 (0.8.0 never did), the `::/1` and `8000::/1` reject routes hang off `lo`, not the tunnel device, and outlive it too, so
the recovery record has to cover them (it does); and shoes logs a rule-level
drop at debug, which `release_max_level_info` compiles out, so a tunnel that
"reports Connected, carries nothing" leaves the daemon's log silent and a
packet capture is the tool.

Windows carried traffic on 2026-10-25, and
macOS on 2026-10-26 — `shoesd 0.8.1` on Apple silicon against an AmneziaWG
server, installed through the app's administrator prompt: connect, v4 and v6
exit addresses changed, counters moved, routes identical after stop. DNS
came back exactly from shoes 0.8.2 on (re-run 2026-10-27): 0.8.1 saved only
the resolvers and wrote them back to both the `State:` and `Setup:` keys,
dropping `DomainName` and pinning `Setup:` (`docs/shoes-upstream-issues.md`
§8). The
macOS launchd label is `com.shoesproxy.daemon`; upgrading it in place with
`shoesd install` could fail at `launchctl bootstrap` with status 5 and leave
no daemon running until shoes 0.8.3, which retries (§9).

The app image must be rebuilt whenever the daemon changes, and is: Compose
does not fingerprint `prepareAppResources`' output on its jpackage tasks, so
the packaging plugin declares it as their input (`AppResourcesInput.kt`).
Without that, a shoes bump left the previous `shoesd` inside `KVN.app`.

## Status indicator

A tray icon that shows the VPN's state, with Open / Connect / Disconnect /
Quit, and a notification on every state change — on all three platforms,
one implementation difference confined to Linux. What follows is
the shape and what to know when touching it.

- **One value, two renderers.** `IndicatorState` (icon kind, tooltip, SNI
  status, menu rows) is computed from `VpnState` by `indicatorStateFor` and
  rendered either by `SniStatusIndicator` — a StatusNotifierItem plus a
  `com.canonical.dbusmenu` on the session bus, through `dbus-java` — or by
  Compose's `Tray()` in `AwtTrayIndicator`. `IndicatorController` feeds
  whichever is live, queues `Announcement`s for one delivery worker (a
  `Notifier` that waits on a slow notification server must never hold the
  icon on a stale state), and owns the actions. Whether a new Connected is
  "connected" or "already connected" comes from `TunnelController.adopted`,
  a flag set with the state, not guessed from the step before it — a
  conflated `StateFlow` can skip Connecting. Nothing past `setUpIndicator` knows
  which renderer it has.
- **Chosen by capability, never by OS name.** `selectIndicatorKind` takes
  "is there a `StatusNotifierWatcher` on the session bus" and "does AWT
  report a tray" and answers SNI, AWT or none; `SessionBus.connectOrNull` is
  null wherever there is no session bus, which is how macOS and Windows land
  on AWT without being named. `selectEngine` stays the only OS-name branch.
  The choice and its reason go to the engine log as one line — on GNOME
  without the AppIndicator extension that line is how a user finds out why
  there is no icon; notifications still arrive there through the bus.
- **Close hides, Quit asks.** With an indicator on screen, closing the
  window hides it and the icon stays; with none — chosen at startup or gone
  since, as when the StatusNotifierWatcher drops off the bus — closing
  exits. Quit asks in every state but Disconnected, because `shoesd` keeps
  the session after the app is gone and with the app goes the only icon
  that showed it; an Error or a stop still in flight gets wording that says
  the tunnel *may* be up. "Disconnect and quit" exits only on a confirmed
  Disconnected and otherwise shows the window. Connect from the menu reads
  the persisted snapshot
  (`ConfigSnapshot.selectedConfig()` and `.dnsChoice()`), since the view
  model lives inside the window and the tray outlives it.
- **Plasma shaped the SNI half.** `Status` is never `Passive` (Plasma hides
  Passive items in its overflow), `ItemIsMenu` is set so a left click opens
  the menu on both hosts, every property states its D-Bus signature (Plasma
  drops an item whose `GetAll` carries one wrong type), and the menu emits
  both `LayoutUpdated` and `ItemsPropertiesUpdated` because libdbusmenu-qt
  listens to the second. The item re-registers when the watcher's name
  changes owner, which is what a shell restart looks like, retrying with
  doubling pauses for a watcher whose name is up before its object is; it
  reports itself available only once a registration succeeded.
- **Two library facts that cost time.** `dbus-java` marshals a multi-value
  return only from a `Tuple` subclass that is generic over its fields, and
  a struct received inside a variant arrives as `Object[]` with any `ay`
  as a `List<Byte>`. Its JDK-socket transport cannot open abstract sockets,
  so the tests start their own `dbus-daemon` on a path address.
- **AWT limits that are documented, not fixed.** macOS gets no template
  image, so the icon is a mid grey that reads on both bar appearances, and
  AWT notifications there show only from a packaged app. Windows puts a new
  icon in the overflow until the user pins it.

Verified on GNOME with the AppIndicator extension on 2026-10-24 (the item
registers with `gnome-shell`'s watcher, `GetAll` and `GetLayout` read back
as designed, a menu click over the bus reaches the controller); on GNOME
with the extension disabled the log line names the reason and no icon is
shown. Verified on Windows 11 on 2026-10-25. Plasma and macOS have not been
run.

## IPv6

Carried or dropped, per session, on the daemon's word and the server's.
`Hello.capabilities` lists `ipv6` where the daemon routes v6 into the
tunnel: on macOS, and on Linux unless IPv6 is off in the kernel
(`net.ipv6.conf.all.disable_ipv6` or `default.disable_ipv6`, read when the
daemon starts). The controller asks
`TunnelEngine.capabilities()` before it generates the config. Only a
WireGuard or AmneziaWG peer with a v6 side is carried
(`ServerConfig.supportsIpv6()`); a proxy is dropped like SSTP, since its
server may have no v6 egress (`docs/known-issues-ipv6-leak.md`, "What
carrying broke"):

- **Carried:** the allow rule is the four `/1` halves (`0.0.0.0/1`,
  `128.0.0.0/1`, `::/1`, `8000::/1`), link-local and multicast v6 join the
  private block, no `::/0` is written anywhere, and a custom v6 resolver is
  accepted. The daemon puts a ULA (`fd00:6b76:6e00::2/64`) on the device and
  routes the two v6 halves via it, so a v6 destination exits at the proxy.
- **Dropped:** `::/0 block` last and a v6 resolver refused with the
  setting to change. Without the capability the daemon also installs reject
  routes for the two halves; with it the daemon still routes v6 in, and
  shoes resets a blocked connection at its SYN (≥ 0.9.3,
  `docs/shoes-upstream-issues.md` §13), so apps fall back to v4 at once.
  An older engine with the capability accepts the connection and then
  closes it, failing every dual-stack site; `MIN_ENGINE` (above) keeps such
  an engine from being used.
  Also what a daemon that does not answer `Hello` gets: nothing promised,
  nothing assumed.

The proxy's own address stays IPv4 either way: `exclude` goes through the
IPv4 default gateway, the desktop resolver prefers A records, and a v6-only
proxy is refused by the daemon with that reason. The engine log says which
shape a session got (`ipv6: carried` / `dropped by the platform's routes` /
`dropped: the server is not known to carry IPv6`).
The YAML's chain address is the **resolved literal**, never the link's
hostname (`ServerConfig.withResolvedHost`, shared with Android): the daemon's
host route excludes that literal, and a hostname left in the YAML makes
shoes resolve it itself, through a resolver the daemon has just pointed at
the tunnel — on a dual-stack name the v6 answer went into the tunnel being
brought up, and an AmneziaWG peer never saw a handshake (2026-10-24). A TLS
or REALITY config keeps the hostname as SNI.
With the capability a crash leaves little behind, whether the session carries
v6 or drops it: the via-device routes and the ULA die with the device, so only
the v4 exclusion route is left for the restarted daemon to undo. Without it the
reject routes outlive the device and are undone too.

## DNS on Linux

- **On Linux the daemon picks a DNS backend at startup** — systemd-resolved
  where `/etc/resolv.conf` names its stub (`127.0.0.53`) and `resolvectl`
  answers (Fedora, Ubuntu), configuring the *tunnel's* link with a `~.` routing
  domain so nothing else competes for it, and a backed-up `/etc/resolv.conf`
  rewrite with an inotify watcher everywhere else (Debian, openSUSE, a default
  Arch install), because NetworkManager and `netconfig` both rewrite that file
  on their own schedule. A running systemd-resolved is not enough: where the
  file lists the real servers, every glibc client reads them there and queries
  would go around the tunnel. Which one was chosen is in `journalctl -u shoesd`
  and in `Hello.capabilities`, not inferred by the client.

## The runtime

- **The desktop app runs on JetBrains Runtime 21, and ships it** — pinned by
  `desktopRuntimeJdk` in the catalog and resolved as a `JvmVendorSpec.JETBRAINS`
  toolchain in `desktopApp/build.gradle.kts`, which sets `compose.desktop`'s
  `javaHome` (covering `run`, `jlink` and `jpackage`) and the hot-reload run
  tasks' `javaLauncher`. This is a **vendor** choice, not a version one: only
  JBR reads the X11 `Xft.dpi`/XSETTINGS scale factor. Every stock build
  measured — Corretto 17/24, Temurin 17, GraalVM 25, distro OpenJDK 25 —
  reports scale 1.0 on a fractionally-scaled Linux desktop, so Compose takes
  density 1.0 and the UI renders at roughly half size; JBR reports 2.0 and the
  window comes out as asked. `sun.java2d.uiScale` is no substitute — X11 stores
  the scale as an `int`, so a fractional value silently truncates to 1. Since
  jpackage jlinks this runtime into the installer, the build machine's choice
  is what every end user gets; their own JDK is never consulted. **21, not
  25**, because `sun.misc.Unsafe`'s memory-access methods are terminally
  deprecated from JDK 24 and the `ksafe` → `datastore` chain (the reason
  `modules("jdk.unsupported")` is there) depends on them; not 17, because that
  JBR line's last release was 2025-02. macOS and Windows resolve HiDPI
  correctly on stock JDKs, so this is a Linux fix that the other two inherit
  harmlessly. `settings.gradle.kts` applies the foojay resolver so a machine
  without JBR provisions it rather than failing configuration.

## Packaging

Compose's jpackage task stages app resources with a plain copy that drops file
modes, so every packaged artifact is post-processed to restore `shoesd`'s
execute bit — a root daemon at 644 cannot be exec'd even by root, and `shoesd
install` never starts. The repair is made in the app image, which every
installer is then built from. On Linux the finished `.deb`/`.rpm` is also
unpacked and rebuilt, for its menu entry and maintainer scripts (below). Hence
the Linux-only host prerequisites: `packageRpm` shells out to `rpmbuild`
(`dnf install rpm-build` on Fedora, `apt install rpm` on Debian and Ubuntu) and
to `rpmrebuild`, and `packageDeb` needs `dpkg-deb` and `fakeroot`.
Host prerequisites, not something the project can carry.

Each installer comes in two kinds. `packageRelease*` makes what users get; its
app image carries the startup archive (below). `packageDmg`, `packageDeb`,
`packageRpm` and `packageMsi` make the same app without one: quicker to build,
a quarter smaller to download, and with no need of a display.

The `.rpm` release and `.deb` revision are the build number (`appRelease`),
so a build from a later commit upgrades the one before it with `dnf upgrade` or
`apt upgrade` — see docs/build.md, "Versions".

The Linux round trip mends jpackage's menu entry (`DesktopEntry.kt`).
jpackage writes it without `StartupWMClass`, and on X11 the JDK names every
window after the main class with its dots turned into dashes
(`com-github-kvn-desktopApp-MainKt`), so GNOME and KDE could not tie the
running window to the entry and showed a generic gear in the dash and the
task switcher; the repair adds the line, from `desktopPackaging.mainClass`,
which must equal `compose.desktop.application.mainClass`. In the `.rpm` it
also guards jpackage's `%preun`: that unregisters the entry unconditionally,
and RPM runs the old package's `%preun` after the new package's `%post`, so
every upgrade or reinstall removed the entry the new version had just put
there. The guard limits it to a real removal (`$1 = 0`). It is the *old*
package's scriptlet that runs, so the first update from a package built
before this still loses the entry once — `sudo xdg-desktop-menu install
/opt/kvn/lib/kvn-KVN.desktop` puts it back. A `.deb` needs no guard: dpkg
runs the old `prerm` before the new `postinst`.

### The startup archive

A JVM spends most of KVN's start reading classes out of 195 jars and verifying
them. The release image ships them ready to map into memory instead, in
`app.jsa` beside the jars (class data sharing; Compose's `AppCdsPrebuild`,
which needs JDK 21). Measured on an M-series Mac, from process start to window:
about 1.65 s without it and 1.05 s with it; in an arm64 Linux container, 2.1 s
and 1.6 s. It costs about 115 MB installed and 35 MB of dmg on macOS; on Linux x86_64 `app.jsa`
itself is 62 MB.

Building it takes a **training run**. Compose's `createReleaseAotArchive`
starts the packaged app with `-Dcompose.aot.training-run=true`, and the JVM
writes down the classes it has loaded when the app exits. KVN opens its window
for three seconds and quits (`StartupTraining.kt`), so:

- **The build needs a display.** On a headless Linux machine run it under
  `xvfb-run -a dbus-run-session`.
- **It shares nothing with a KVN installed on the build machine:** its store,
  key, log and instance lock are in a temporary directory, its daemon socket
  does not exist, and it offers no install. It runs the real KSafe store and
  gRPC client all the same, since their classes are much of what the archive is
  for.
- **Code that runs at launch belongs in `openSession` or `showWindow`,** which
  both kinds of run share. What only `runForUser` does is not in the archive.

`finishReleaseStartupArchive` (`FinishStartupArchive.kt`) then makes the
archive fit to ship. It overwrites the build machine's path, which the archive
holds once per jar, home directory included. It starts the image's own `java`
and fails the build unless KVN's main class comes out of the archive, because a
JVM that rejects its archive only starts more slowly. And on macOS it seals
`KVN.app` again, which Compose does not do after adding the file.

The JVM uses the archive only for the same jars in the same order and the same
runtime, so anything that changes those has to come before the training run. It
looks for the jars where they were built, does not find them, and by default
warns about each at every start; `-Xlog:cds=error` is in the launcher's options
for that. Any other complaint about the archive still reaches the terminal.

### The Linux packages

The package manager is already root, so the `.deb` and `.rpm` set up, update
and remove `shoesd` themselves, from the bundled
`/opt/kvn/lib/app/resources/shoesd` — the same `shoesd install` and `shoesd
uninstall` the MSI runs. The round trip above adds the lines to jpackage's
maintainer scripts (`LinuxDaemonScriptlets.kt`, every case run against stub
binaries in `LinuxDaemonScriptletsTest`). Before this a package only copied
files: first launch asked for a second password (`pkexec shoesd install`),
and removing KVN left a root service running from `/usr/local/libexec/shoesd`.

| | `.rpm` | `.deb` |
|---|---|---|
| Close every running KVN (`TERM` to each process named `KVN`, 5 s, then `KILL`) | `%pre` on an upgrade (`$1 -ge 2`) | `preinst upgrade` |
| `shoesd install --group <g>` | `%posttrans`, `<g>` = `wheel` | `postinst configure` and `abort-remove`, `<g>` = `sudo` |
| Close KVN, then `shoesd uninstall` | `%preun` on a real removal (`$1 = 0`) | `prerm remove` |

- **The group is named,** because `shoesd install` otherwise derives it from
  `PKEXEC_UID` or `SUDO_UID`, and a maintainer script started by GNOME
  Software, Discover or PackageKit has neither: the install would refuse.
  Each format names its distributions' administrators' group, the rule the
  app's own install follows. A group that does not exist fails `install`
  before it writes anything.
- **Nothing fails the package:** every line is the condition of an `if` or
  ends in `||`, under jpackage's `set -e`.
- **Nothing runs without systemd** (`/run/systemd/system`), so `dnf
  --installroot`, `debootstrap` and image builds still install KVN — and
  closing KVN is behind the same check, since a chroot with the host's
  `/proc` mounted would otherwise end the host's KVN.
- **KVN is closed first,** for the reason the MSI closes it: a running KVN
  holds the daemon's status streams open (`docs/shoes-upstream-issues.md`
  §12), and an upgrade would swap jars under a live JVM. `shoesd install`
  closes it again right before it runs, because dpkg can configure a package
  long after unpacking it (`dpkg --unpack`, `dpkg --configure -a`). The
  jpackage launcher runs the JVM in its own process, so the name to match is
  `KVN`. It is read from `/proc/<pid>/comm` with `cat` and the shell's `kill`,
  not `pkill`: procps is not essential on Debian, and a deb cannot depend on
  it before its `preinst` runs.
- An upgrade of KVN is an upgrade of the daemon, and drops a live tunnel, as
  on Windows. A removal stops the unit first, so the daemon reverts its routes
  and DNS on SIGTERM. The saved servers in `~/.config/kvn` stay.
- A package built before this has none of it, and its `%preun` or `prerm` is
  the one that runs when it is upgraded or removed: the first upgrade from it
  still installs the daemon (the new package's scripts do that), but removing
  one leaves the daemon, which `sudo /usr/local/libexec/shoesd uninstall`
  takes away.

Run on Fedora 44 on 2026-11-01 with `sudo dnf`, the `.rpm` only: a first
install set the daemon up (`--group wheel`, socket `root:wheel 0660`) and KVN
reached it with no password prompt; an install over a running daemon
restarted it from the package's copy; a removal with an AmneziaWG tunnel up
closed KVN, stopped the daemon in 31 ms and left routes, v6 routes and DNS
identical to before. An upgrade from build 411 to 453 on Fedora 45 on 2026-12-11,
with KVN closed and no tunnel up, took the daemon from 0.9.3 to 0.10.4 and kept
the menu entry. An upgrade over a running KVN or a live tunnel, the `.deb`,
GNOME Software and the other distributions have not been run.

### The Windows installer

The MSI is per-machine (`ALLUSERS=1`, `%ProgramFiles%\KVN`), so installing,
upgrading and removing it are each one UAC prompt — the installer's own.
Measured end to end on Windows 11 on 2026-11-01.
The user's side of it is `docs/windows.md`.

jpackage's MSI only copies files, so `AddDaemonServiceToMsi` finalizes
`packageMsi`/`packageReleaseMsi` and adds custom actions to the finished MSI
database, the Windows counterpart of the Linux round trip above. The
template overrides jpackage supports have nowhere to go — Compose hands
jpackage a `--resource-dir` it manages itself — and an MSI is a database
`WindowsInstaller.Installer` can edit in place, so nothing is unpacked:

- **`shoesd install`** after `InstallFiles`, on install, repair and the new
  side of an upgrade: deferred, without impersonation (so as LocalSystem),
  from the bundled `app\resources\shoesd.exe`. The app's own install prompt
  stays, for a machine where this failed; on a normal install it never
  appears. An upgrade of KVN is an upgrade of the daemon, and drops a live
  tunnel, since `install` stops the old service.
- **`shoesd uninstall`** before `RemoveFiles`, on a real removal only — not
  on the old side of an upgrade (`UPGRADINGPRODUCTCODE`). Before it, removing
  KVN from Settings left the LocalSystem service running from
  `%ProgramFiles%\shoesd` with nothing on the machine offering to remove it.
  `uninstall` reverts a live or crashed session from its record, so a removal
  with the tunnel up leaves routes, NRPT and adapter DNS exactly as before.
  `%APPDATA%\KVN` stays: a reinstall keeps the saved servers.
- **Close KVN** before `RemoveExistingProducts`, on a repair, removal or
  upgrade: WiX's `WixQuietExec` (the `WixCA` binary jpackage's MSI already
  carries, so no console window flashes) runs `Stop-Process` on the user's
  `KVN.exe`. Restart Manager asks a running KVN to close, and KVN does not —
  a close request hides it to the tray — so an upgrade stopped at "unable to
  automatically close all requested applications", and continuing past it
  queued the old version's files for deletion at reboot *by the paths the new
  version had just installed to*: after the reboot 191 of 193 jars were gone
  and KVN would not start. A running KVN also holds the daemon's status
  streams open, which keeps a stop pending past `shoesd install`'s wait
  until shoes bounds it (`docs/shoes-upstream-issues.md` §12).

All three ignore their exit codes, so a daemon that will not install never
rolls back the app, and one that will not uninstall never makes KVN
impossible to remove. The shortcuts (`menu`, `shortcut`), the publisher
(`vendor`) and the upgrade code are plain Compose settings in
`desktopApp/build.gradle.kts`; the upgrade code is pinned, because jpackage
derives its default from the vendor and setting a vendor would otherwise
have orphaned every installed MSI.

A second launch of KVN brings the first one's window forward and exits
(`SingleInstance`): KVN takes seconds to show its window, and a second click
on the Start-menu entry used to open a second full copy on the same daemon.
The first copy holds an OS lock on `instance.lock` in the user's KVN
directory, and a later one touches `activate` beside it — a file, not a
socket, because KVN opens no listener of any kind.

The installer is unsigned: SmartScreen warns on first run ("Windows protected
your PC" → More info → Run anyway) and UAC names an unknown publisher.
Signing needs a certificate the project does not have.

A build on macOS, Linux or Windows fails rather than producing a daemon-less
artifact: without `shoesd` the installed app offers no install and can never connect. The
check runs before jpackage does (`VerifyStagedDaemon`) and again on the finished image,
and on Windows wants `wintun.dll` staged as well. Every Windows packaging build
refused until shoes 0.5.2, which published `shoesd-windows-x86_64.tar.gz` and
`-arm64`; `daemonAssetName` names them, so Windows now packages a real daemon.
An asset must stay named only while the pinned release carries it —
`:desktopApp:run` depends on `prepareAppResources`, which depends on the
download, so a name with nothing behind it 404s every development run rather
than only failing packaging. That guard is keyed on the OS, not on whether this
host's *architecture* has a release asset — so packaging on an Intel Mac, or on
a Linux architecture outside x86_64/arm64, fails by design. Keying it on the
asset would let exactly those hosts ship the app that cannot connect, which the guard
exists to refuse. `:desktopApp:run` is unaffected; it does not package.

Everything that reads a finished app image — the installers and
`runDistributable` — depends on `createDistributable`, which since Compose 1.13
does nothing itself: `createDistributableImpl` runs jpackage. The image's repair
sits between the two, and for the release image so does the startup archive, so
nobody can read an unfinished image. Losing that order used to be sticky:
Gradle fingerprints file content, not POSIX modes, so a later chmod leaves the
built artifact `UP-TO-DATE` and the bad copy in place.

### The macOS dmg

The dmg is unsigned and not notarized (no Developer ID), and the app is
installed by dragging it to Applications. The administrator prompt at first
run installs `shoesd`, as before. Apart from `KVN.app` the dmg, volume name
`KVN`, holds two files at its root:

- **`Read me first.txt`**: the two ways past Gatekeeper — System Settings →
  Privacy & Security → Open Anyway, or `xattr -dr com.apple.quarantine
  /Applications/KVN.app` — and how to remove KVN.
- **`uninstall.sh`**, for someone who has already trashed the app.

Both live in `desktopApp/packaging/macos/`. The `AddFilesToDmg` finalizer of
`packageDmg`/`packageReleaseDmg` (build-logic) adds them to the finished dmg
with `hdiutil`. It never touches `KVN.app`: any edit inside a finished bundle
breaks the ad-hoc signature jpackage gave it, and a bundle with a broken
signature is refused by Gatekeeper with a worse message. So the dmg is
post-processed and the app is not. A copy of `uninstall.sh` is also staged
into the app through Compose's `prepareAppResources`, at
`KVN.app/Contents/app/resources/uninstall.sh`. jpackage drops its execute bit,
so the app always runs it as `/bin/sh uninstall.sh`.

**Uninstall KVN…** is offered on macOS only, from the tray menu and from the
Help menu ("Help → Uninstall KVN…"; Help because the macOS application menu
takes no custom items through a public JVM API). Windows and Linux have no
entry: the MSI and the `.deb`/`.rpm` remove the daemon themselves, and the old
"Remove system helper…" is gone. `MacUninstaller`
(`desktopApp/.../uninstall/MacUninstaller.kt`) runs, in this order, and stops
at the first failure:

1. The system part: `uninstall.sh --system` behind one `osascript`
   administrator prompt, only while system cleanup is pending
   (`macSystemCleanupPending`): the plist or the binary is present, or
   `/var/run/shoesd` or `/var/log/shoesd` is, or `/var/db/shoesd` holds
   anything besides `applied.json` (or cannot be listed). So a retry after an
   attempt that removed the helper's files but failed on a directory runs the
   system part again rather than going straight to the Trash. The dialog's
   wording and the Trash guard still go by the plist and the binary alone.
   Before `MacUninstaller` runs,
   `IndicatorController.uninstall()` stops a tunnel that is up and waits for the
   stop to be confirmed; if it is not confirmed, nothing is removed.
   Exit 3 (the revert record was kept, below) is a success with a warning,
   not a failure: under `osascript` it arrives as osascript's 1 with
   `execution error: … (3)`, which `MacUninstaller` reads itself before
   `OsascriptElevation.describe` (install semantics unchanged). A retry that
   skips the system part because only `applied.json` is left still warns,
   from the file's presence.
2. The user data, unless "Keep my servers and settings" stayed ticked (it is
   by default): `uninstall.sh --user-data --keep-instance-lock`, as the user.
   The flag leaves `instance.lock`, which this KVN holds (`SingleInstance`):
   unlinking a held lock would let a second KVN start beside it, and the first
   stays open if a later step fails.
3. `KVN.app` to the Trash (`Desktop.moveToTrash`), refused while the helper is
   still installed, so the app is never deleted with the daemon left behind.
   A step that cannot even be launched (the runner throws) is a failure like
   an exit code, never an escaped exception, so the controller's in-progress
   guard is always released; a failed user-data step is reported as "helper
   removed" only when there was a helper to remove.
   Where the bundle cannot be moved (run from the dmg, App Translocation, not
   writable) the dialog says to drag it to the Trash.
4. The final dialog, with `uninstall_routes_warning` appended when the
   revert record was kept ("Routes or DNS settings from the last VPN session
   may not have been restored. Restarting your Mac clears them."). Then, if
   the data was removed, `SingleInstance.releaseAndRemoveDirectory()` releases
   the lock and deletes `Application Support/KVN` — with anything the app
   wrote after the script ran — best-effort, and KVN quits.

KVN trashes its own bundle with `Desktop.moveToTrash` while still running (no
Finder or permission prompt), then shows the final dialog and exits. If a
live run shows a crash or a hang at exit, the fallback is a temporary script
that waits for the process to end.

`uninstall.sh` has three modes. `--system` runs as root: `launchctl bootout
system/com.shoesproxy.daemon`, then `launchctl print` of the job to confirm it
is gone. A job still loaded leaves every file in place and exits 2, so the
app never trashes itself with a running daemon. Only once it is gone does the
script run the installed `shoesd uninstall` if present (its own bootout is
then a no-op), then remove the plist and the binary if still there,
`/var/run/shoesd` and `/var/log/shoesd`. The order matters: shoes 0.9.4's
`shoesd uninstall` ignores a failed bootout and deletes the plist and the
binary anyway, which would leave a running helper without its files.
`--user-data` runs as the user and refuses an empty or `/` `HOME`; with
`--keep-instance-lock` it removes everything in `Application Support/KVN`
(dotfiles included) except `instance.lock`, without, the whole directory;
`security
delete-generic-password` exiting other than 0 or 44 (item not found) is a
failure, so a Keychain item that could not be deleted exits 2. With no
arguments (`sudo sh uninstall.sh`) it is the manual mode: it refuses without
root or `SUDO_USER`, runs `pkill -x -U "$SUDO_USER" KVN` (as root a bare
`pkill` would close every account's KVN), runs the system part, and stops
there with exit 2 if that failed, offering neither the data nor the app.
Otherwise it asks [y/N] before the data and before each `KVN.app` it finds
(EOF is No) — `/Applications` and `<home>/Applications`, where the home is
the account's `NFSHomeDirectory` from `dscl . -read /Users/$SUDO_USER`
(falling back to `~$SUDO_USER`, for a plain account name only), used only as
an existing absolute directory, never a built `/Users/<name>` — and runs the
user part as `$SUDO_USER` through `sudo -H -u`, without the lock flag (KVN
is closed). Exit codes: 0 done, 1 refused, 2 a step failed (every step is
still attempted, except as just described), 3 done but the revert record was
kept. Manual mode treats 3 as success: it goes on to the data and the app,
prints the routes warning at the end, and exits 3 itself; 2 outranks 3.

`/var/db/shoesd` is removed unless `applied.json` is still in it. That file is
the revert record of a session that never ended cleanly, from which the daemon
restores the routes and DNS it changed; deleting it with the daemon would
strand them. The script keeps it, prints a warning, and exits 3: the routes
or DNS may still need a restart to clear, and the daemon that would have
restored them is gone, so the app's final dialog says so.

**What unticking "keep" removes.** `~/Library/Application Support/KVN`, the
Java preferences (`defaults delete com.github.kvn.desktopApp`), saved state,
caches, and KVN's Keychain item: service `eu.anifantakis.ksafe.kvn`, account
`kvn:__ksafe_master__`. Nothing of KSafe's shared default store is touched —
see "Saved servers" below.

### Saved servers: KVN's own KSafe store

The saved servers are one `ConfigSnapshot` under the KSafe key
`kvn.configs.v1`. `DesktopKSafe.open` builds KVN's KSafe with
`fileName = "kvn"`, `appNamespace = "kvn"` and `baseDir` = the per-user
directory (`DesktopPaths`), so on every OS the store lives with KVN's other
files. KSafe 3.3.0's JVM factory turns that into (read off its bytecode, and
confirmed by a throwaway run with a probe name):

| | |
|---|---|
| store file | `<KVN dir>/kvn/eu_anifantakis_ksafe_datastore_kvn.preferences_pb` — macOS `~/Library/Application Support/KVN/kvn/…`, Windows `%APPDATA%\KVN\kvn\…`, Linux `~/.config/kvn/kvn/…` |
| master key | generic password, service `eu.anifantakis.ksafe.<appNamespace>`, account `<fileName>:__ksafe_master__` — `eu.anifantakis.ksafe.kvn` / `kvn:__ksafe_master__` in the macOS Keychain; the same namespace scopes DPAPI and the Secret Service |

The explicit namespace matters: without one KSafe takes it from
`KSAFE_APP_NAMESPACE` or `-Dksafe.appNamespace`, and falls back to `shared`.
`uninstall.sh` deletes the item by name, so a KSafe bump must re-check both
rows.

Builds before this one used `KSafe()` with no arguments: KSafe's *shared
default*, `~/.eu_anifantakis_ksafe/eu_anifantakis_ksafe_datastore.preferences_pb`
and Keychain item `eu.anifantakis.ksafe.shared` / `__ksafe_master__`, which
any other JVM app on KSafe's defaults also uses. Before the first load or
save, `ConfigStoreMigration` moves the servers out. The app itself only ever
reads and writes KVN's own store; the migration is the one piece that opens
the shared store, and it never writes it.

- Whether to migrate is decided by a marker in KVN's own store,
  `kvn.migration.legacyKSafe.v1`, not by whether KVN's store has data. With
  the marker set, the shared store is not opened.
- Without the marker, and only when the shared file exists (KSafe mints its
  master key on construction, so opening a store that is not there would
  create one and its Keychain item), it reads `kvn.configs.v1` from the
  shared store.
- When the shared store is readable and holds the key, it writes the
  snapshot into KVN's store — merged into whatever is there: KVN's servers
  win on an id both have, the shared store's other servers are appended,
  KVN's selection is kept and the shared one used only when KVN's has none,
  and KVN's settings are kept — reads it back, sets a second marker,
  `kvn.migration.legacyKSafe.copied.v1`, deletes the one `kvn.configs.v1`
  key from the shared store (never the file or its Keychain item), and sets
  the completion marker.
- With the copied marker set and the completion marker not (the legacy-key
  delete failed), a launch only retries that delete and then sets the
  completion marker. It never reads or merges the shared snapshot again, so
  a server the user deleted after the copy does not come back.
- With no shared file, or a readable one without the key, it only sets the
  marker.
- Any failure changes nothing in the shared store, sets no marker, logs a
  `migration:` line, and is retried at the next launch. A failed or unequal
  copy is rolled back in KVN's store. In particular a shared store that
  cannot be read (a denied Keychain prompt, say) leaves KVN starting on its
  own, possibly empty, store; the old servers stay untouched in the shared
  file and are merged in on a later launch that can read them.

KSafe 3.3.0's `get` returns the default rather than throwing for a value it
cannot decrypt, unless the failure looks transient (it rethrows only
messages naming "Keychain", "Keystore" or "device is locked";
`KSafeCoreReadKt.resolveFromCache`). On its own that would read as "no key"
and get the shared store marked migrated with the servers still in it, so
`KSafeSnapshotSlot` treats a null read of a key that `getKeyInfo` says is
stored as a read failure: the key stays and is retried.

Accepted edges. A copy left in the shared file is not removed by Uninstall
KVN…, which cannot delete one key from a store it does not own: that is the
case for a Mac uninstalled with "keep" unticked before this build ever
launched, and for one whose legacy-key delete keeps failing (the completion
marker stays unset and every launch retries the delete alone). The value is encrypted under the shared
master key.

None of the macOS half has had a live run yet: the dmg, Uninstall KVN…, and
the migration against a real Keychain.
