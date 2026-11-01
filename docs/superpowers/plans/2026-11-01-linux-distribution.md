# Linux distribution — plan

**Date:** 2026-11-01
**Why now:** the Windows MSI is ready for beta testers (#52). The `.deb` and
`.rpm` build and upgrade each other, but a tester still has to download every
build by hand, gets a second password prompt on first launch, and keeps a root
daemon after removing KVN. This plan makes the Linux packages as finished as
the MSI and adds a way to get updates.

## Decision: signed `.deb` and `.rpm`, from our own APT and DNF repositories

KVN depends on `shoesd`, a root systemd service that owns the TUN device,
routes and DNS. That decides the format:

| Format | Verdict |
|---|---|
| `.deb` / `.rpm` + repository | **Yes, the main format.** The package manager is already root, so its scriptlets can install the service. A repository means `dnf upgrade` / `apt upgrade` keep KVN current. Mullvad and Proton VPN ship this way. |
| AppImage | **Later, if asked for.** Works with the in-app `pkexec shoesd install`, but deleting the file leaves the root daemon behind and nothing updates it. |
| Flatpak / Snap | **No.** A sandboxed app cannot install or run a root system service. Flathub does not accept that, and a classic snap needs manual review. |
| AUR | **Not ours.** A community PKGBUILD can repackage the `.deb`. |

Supported targets: Fedora 43+, Ubuntu 24.04 LTS and 26.04 LTS, Debian 13. x86_64
first. arm64 waits for an arm64 build host (phase 5).

## Where things stand (master 017132b)

- `packageDeb` / `packageRpm` build with jpackage. `FixDaemonExecuteBitInLinuxPackage`
  round-trips the finished artifact (`dpkg-deb -R` / `rpmrebuild`) to restore
  `shoesd`'s execute bit, add `StartupWMClass` and guard the RPM's `%preun`
  menu removal on `$1 = 0`.
- Version `0.4.0`, release / revision = build number, so later builds upgrade
  earlier ones (`docs/build.md`, "Versions"; an installed `1.0.0` has to be
  removed once by hand).
- **The packages do not install the daemon.** First launch runs
  `DaemonInstaller` → `pkexec shoesd install`, a second password prompt.
- **Removing the package leaves the daemon:** `/usr/local/libexec/shoesd` and
  `/etc/systemd/system/shoesd.service` stay, running as root. Only the tray's
  "remove helper" takes them away.
- **An upgrade over a running KVN** replaces the jars under a live JVM, and
  the daemon's stop waits on the app's open status streams
  (`docs/shoes-upstream-issues.md` §12).
- Nothing is signed. There is no repository.
- Only Fedora has carried traffic (`2026-10-23-linux-daemon-live-run.md`).
  Ubuntu and Debian have never run a packaged KVN.

## Phase 1 — the package installs, updates and removes the daemon

**Done in code 2026-11-01** (`LinuxDaemonScriptlets.kt`); the `.rpm` run on
Fedora 44 is recorded in `docs/architecture/desktop.md`, "The Linux
packages". The packaged launcher's process name is `KVN`, confirmed by the
removal closing a running KVN.

The Linux counterpart of `AddDaemonServiceToMsi`, added to the existing
round trip in `FixDaemonExecuteBitInLinuxPackage`. Every action reuses `shoesd
install` / `shoesd uninstall` from the bundled binary, as on Windows, so
there is one install path on every OS (it already relabels for SELinux and
writes the unit).

### The control-socket group must be named

`shoesd install` picks the socket's group from `PKEXEC_UID` or `SUDO_UID`.
In a scriptlet neither is reliable: GNOME Software, KDE Discover and
PackageKit set neither, and whether `sudo dnf` / `sudo apt` pass `SUDO_UID`
through to scriptlets is unverified. With neither set, install fails ("cannot
tell who asked for this install"). So the scriptlets pass `--group`
explicitly:

- `.rpm` → `--group wheel` (Fedora, RHEL and openSUSE administrators);
- `.deb` → `--group sudo` (Debian and Ubuntu).

Same rule as today: only administrators reach the daemon, as on Windows. If
the group does not exist the scriptlet logs it, skips the install and exits
0, and the app's own prompt is the fallback.

### Scriptlets

| When | RPM | deb | Action |
|---|---|---|---|
| Before files are replaced or removed | `%pre` with `$1 -ge 2`; `%preun` | `preinst upgrade`; `prerm remove` | Close every running KVN (`TERM` to each process whose `/proc/<pid>/comm` is `KVN`, then wait a few seconds, then `KILL`; not `pkill`, since procps is not essential on Debian). This frees the daemon's streams (§12) and keeps a JVM off half-replaced jars. |
| After the new files are in place | `%posttrans` (once per transaction, after the old package's `%preun`/`%postun`) | `postinst configure` | `/opt/kvn/lib/app/resources/shoesd install --group <g>`. This updates an older daemon too, so `DaemonUpdate` never needs to prompt after a package upgrade. |
| Real removal only | `%preun` with `$1 = 0` | `prerm remove` (not `upgrade`) | `shoesd uninstall`: it stops the unit (the daemon reverts routes and DNS on SIGTERM) and deletes the binary and unit. |

- Every action ends in `|| true`. A daemon that will not install never fails
  the package, and one that will not uninstall never makes KVN impossible to
  remove, the same rule as the MSI.
- No action runs in a chroot or image build without systemd. Check
  `[ -d /run/systemd/system ]` first, so `dnf --installroot` and container
  builds still succeed.
- `%posttrans` ignores `$1`, so it also runs on a reinstall. That is wanted:
  the daemon is reinstalled from the package's copy.
- RPM: added with an `rpmrebuild` spec filter beside `GUARD_PREUN_MENU_UNINSTALL`.
  deb: appended to `DEBIAN/postinst` / `preinst` / `prerm` in the
  `dpkg-deb -R` staging directory, keeping jpackage's own lines (the menu
  registration).
- The scriptlet text is built by pure functions with unit tests, the way
  `MsiDaemonActionsTest` covers the MSI: the guard on each argument and the
  `|| true` on each line.

### To verify before writing the code

- The comm name of a packaged KVN: the jpackage launcher `/opt/kvn/bin/KVN`
  loads the JVM in-process, so `comm` should be `KVN`. Check with `ps -o
  comm= -C KVN` on an installed build. If it is `java`, match on
  `/proc/<pid>/exe` under `/opt/kvn` instead. Never `pkill -f`.
- The unit's `TimeoutStopSec`. If §12 is still unfixed in the pinned shoes and
  a KVN somehow survives, systemd kills the daemon after it. Check that the
  next start reverts the session from its record (the crash-recovery path).

### App side

- `DaemonInstaller` stays as the fallback, and its prompt should never appear
  after a package install.
- Desktop docs: a "The Linux packages" section beside "The Windows installer".

## Phase 2 — the end-to-end run on three distros

The Linux counterpart of `2026-11-01-windows-installer-run.md`, in libvirt VMs
with a desktop (GNOME), since containers have neither a session bus nor a real
TUN. A real link, kept out of the notes as always.

| | Fedora 44 | Ubuntu 24.04 | Debian 13 |
|---|---|---|---|
| Install from the terminal (`sudo dnf install ./…` / `sudo apt install ./…`) | ✓ | ✓ | ✓ |
| Install by double-click (GNOME Software / App Center) | ✓ | ✓ | — |
| First launch: no `pkexec` prompt, connect, exit IP changes, DNS through the tunnel | ✓ | ✓ | ✓ |
| Upgrade build N → N+1 with KVN running and connected | ✓ | ✓ | ✓ |
| Remove while connected: unit, binary, menu entry gone; routes and DNS the same as the snapshot before | ✓ | ✓ | ✓ |

Things this run must answer, because they have never been checked:

- **The deb's `Depends`.** jpackage computes it on the build host with `dpkg
  -S`, which a Fedora host does not have, so the field may be empty or wrong.
  Read it, then install on a minimal Ubuntu.
- **DNS on Debian.** Debian has no systemd-resolved by default, so the
  daemon's `/etc/resolv.conf` backend runs. It has never carried traffic.
- **Ubuntu 24.04's AppArmor** user-namespace restriction (should not affect a
  JVM; confirm).
- The tray and notifications on GNOME without the AppIndicator extension
  (Ubuntu ships it, Fedora and Debian do not).

## Phase 3 — signing

- One dedicated OpenPGP key for packages and repositories: RSA 4096 with a
  signing subkey and SHA-256 digests. Accepted by `rpm` 4.x/6.x and by APT's
  `sqv` (Debian 13, Ubuntu 25.04+), which refuses SHA-1 and short keys.
  Ed25519 is smaller. Check whether every target's `rpm` accepts it before
  choosing it over RSA.
- Kept in 1Password beside the Android key, and used through `op run`. It is
  never written to the repo or to `~/.gnupg` unencrypted.
- `.rpm`: `rpmsign --addsign`, after the `rpmrebuild` round trip, since
  rebuilding drops any signature. A Gradle task `signLinuxPackages`.
- `.deb`: packages stay unsigned, as is normal. The repository's `InRelease`
  is what gets signed.
- The public key is published with the repository, and its fingerprint goes
  in the README and `docs/build.md`.

## Phase 4 — the repositories

- **DNF:** `createrepo_c` metadata, `repo_gpgcheck=1` and `gpgcheck=1`, a
  `kvn.repo` file users drop into `/etc/yum.repos.d/`.
- **APT:** a flat `stable main` suite built with `reprepro` (or `aptly`),
  `InRelease` signed, a deb822 `kvn.sources` with `Signed-By:` pointing at
  `/usr/share/keyrings/kvn.gpg`. No `apt-key`.
- **Channels:** `stable` gets builds from `v*` tags. `beta` gets tester
  builds from master. This matches the version scheme: `0.4.0-dev+<sha>`
  builds are beta.
- **Keep the last three builds per channel.** Each package is about 95 MB.
- **Self-adding repository (optional, the way Chrome does it):** the package
  installs the `.repo` / `.sources` file and the key itself, so a tester who
  installed a downloaded `.deb` or `.rpm` gets updates with no second step.
- **Install instructions:** commands on a docs page (add the key, add the
  repository, install), not a `curl | sh`.
- **Publishing:** a Gradle task or script that takes the signed artifacts,
  updates the metadata, signs it and uploads. Run from this workstation until
  KVN has CI.

### Open decision: hosting

| Option | For | Against |
|---|---|---|
| GitHub Pages (separate `kvn-packages` repo) | free, no new account | 100 MB per-file limit with packages at ~95 MB; 1 GB site limit; git history grows with every build |
| GitHub Releases for packages + Pages for metadata | no size problem for files | works for DNF (`createrepo_c --location-prefix`), but APT cannot point at another host |
| Cloudflare R2 + a domain | no egress fees, no size problem, a static bucket fits both repositories | a Cloudflare account and a domain |
| A home-lab VPS | already exists, full control | bandwidth and uptime are ours to keep |

Recommended: R2. Pages is a reasonable start if the packages shrink below
about 80 MB. Decide before phase 4.

## Phase 5 — later

- **arm64:** jpackage does not cross-build, so this needs an arm64 Linux host
  (a GitHub `ubuntu-24.04-arm` runner once there is CI, or an arm64 VM).
  `daemonAssetName` already maps `aarch64` → `shoesd-linux-arm64.tar.gz`.
- **AppImage,** if a tester on another distro needs one. It would need a
  "remove the helper" step in the app before deletion, which the tray already
  has.
- **AUR:** point a maintainer at the `.deb` and the key.

## Not in scope

- Standard (non-administrator) accounts using the daemon: a shoes change to
  the socket's access, same open item as Windows.
- Flatpak, Snap.
- Changing jpackage's `/opt/kvn` layout or the daemon's paths.

## Order of work

1. Phase 1 on a branch with its tests, then one PR.
2. Phase 2 on that branch's packages. Fixes it finds go in the same PR, as
   with #52. Run notes go in `docs/superpowers/plans/notes/`.
3. Phases 3 and 4 in a second PR, once hosting is decided.
