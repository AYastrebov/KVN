# macOS distribution and uninstall — live run (2026-11-XX)

**The owner renames this file to the date of the run** (`2026-11-XX` becomes
`2026-11-DD`), fills every empty cell, and writes the Verdict and defects.
The cells are empty on purpose: nothing below has been run.

The dmg, the Gatekeeper path, the helper install, crash recovery, adoption,
the tray and the uninstall, on a Mac. What
`2026-10-26-macos-daemon-live-run.md` already proved is not repeated here:
the daemon installs through the app's dialog and the administrator prompt,
`LiveTunnelTest` connects and carries IPv4 and IPv6, and routes and DNS revert
exactly (shoes 0.8.2). This run adds the distribution (quarantine, dmg,
first-run helper install), what launchd does when the daemon dies, and
removing it all again. Mac-only: there is no Windows or Linux step.

**Verdict:**

## Host

| | |
|---|---|
| OS | macOS 27, Apple silicon (record the build) |
| Network | |
| Other tenants (VPN or network extensions) | |
| User | an administrator, unelevated |
| Daemon | `shoesd` version in the dmg's KVN.app (`KVN.app/Contents/app/resources/` or `shoesd --version`) |
| Server | AmneziaWG `.conf` or any server KVN can connect to |
| Client | `KVN-1.4.0.dmg` from `./gradlew :desktopApp:packageDmg` (macOS version is `1.MINOR.PATCH`; the in-app label still shows 0.4.x) |

## Setup

Build the dmg on the Mac:

```bash
./gradlew :desktopApp:packageDmg
ls -l desktopApp/build/compose/binaries/main/dmg/KVN-1.4.0.dmg
```

The volume is named `KVN` and holds `KVN.app`, `Read me first.txt` and
`uninstall.sh`.

### Baseline: the paths block

Run it before anything, after each check that installs or removes, and
compare. `E` means it exists, `-` means it does not. Paste each output in the
check's row.

```bash
for p in \
  /Library/LaunchDaemons/com.shoesproxy.daemon.plist \
  /Library/PrivilegedHelperTools/shoesd \
  /var/run/shoesd \
  /var/log/shoesd \
  /var/db/shoesd \
  /var/db/shoesd/applied.json \
  /Applications/KVN.app \
  "$HOME/Applications/KVN.app" \
  "$HOME/Library/Application Support/KVN" \
  "$HOME/Library/Application Support/KVN/kvn/eu_anifantakis_ksafe_datastore_kvn.preferences_pb" \
  "$HOME/Library/Preferences/com.github.kvn.desktopApp.plist" \
  "$HOME/Library/Saved Application State/com.github.kvn.desktopApp.savedState" \
  "$HOME/Library/Caches/com.github.kvn.desktopApp" ; do
  if sudo test -e "$p"; then echo "E  $p"; else echo "-  $p"; fi
done
security find-generic-password -s eu.anifantakis.ksafe.kvn -a kvn:__ksafe_master__ >/dev/null 2>&1 \
  && echo "E  Keychain eu.anifantakis.ksafe.kvn / kvn:__ksafe_master__" \
  || echo "-  Keychain eu.anifantakis.ksafe.kvn / kvn:__ksafe_master__"
# KSafe's shared default: not KVN's, never removed. Only its kvn.configs.v1
# key is, by the first launch's migration (check 1).
if test -e "$HOME/.eu_anifantakis_ksafe"; then echo "E  $HOME/.eu_anifantakis_ksafe (shared)"; else echo "-  $HOME/.eu_anifantakis_ksafe (shared)"; fi
security find-generic-password -s eu.anifantakis.ksafe.shared -a __ksafe_master__ >/dev/null 2>&1 \
  && echo "E  Keychain eu.anifantakis.ksafe.shared / __ksafe_master__ (shared)" \
  || echo "-  Keychain eu.anifantakis.ksafe.shared / __ksafe_master__ (shared)"
sudo launchctl print system/com.shoesproxy.daemon >/dev/null 2>&1 && echo "E  launchd job" || echo "-  launchd job"
pgrep -lx KVN; pgrep -lx shoesd
```

(`sudo test` because `/var/db/shoesd` is root-only. `applied.json` is the
revert record: it exists only while a session has not ended cleanly, and
`uninstall.sh` keeps it when it does.)

The two `(shared)` lines are KSafe's default store, which any JVM app using
KSafe's defaults shares. KVN no longer keeps anything there, and no check
below may change them: record them in the baseline and expect the same in
every later paths block.

Routes and DNS, captured once before connecting anywhere, for check 5:

```bash
netstat -rn > /tmp/routes-before.txt
scutil --dns > /tmp/dns-before.txt
```

| | Result |
|---|---|
| paths block before anything (clean Mac: all `-`) | |
| `netstat -rn` and `scutil --dns` captured | |

## 1. Fresh install

Get a quarantined dmg the way a tester does: upload it somewhere (or serve it
from another machine) and download it in a browser. Or mark it by hand:

```bash
cd desktopApp/build/compose/binaries/main/dmg
xattr -w com.apple.quarantine "0081;$(printf %x $(date +%s));Safari;" KVN-1.4.0.dmg
xattr -l KVN-1.4.0.dmg        # must show com.apple.quarantine
```

Open the dmg, drag KVN to Applications, and follow `Read me first.txt`.

| | Expected | Result |
|---|---|---|
| `xattr -l` on the downloaded dmg | shows `com.apple.quarantine` | |
| first open of `/Applications/KVN.app` | macOS refuses (not notarized) | |
| System Settings, Privacy & Security, Open Anyway | the button is there for KVN on macOS 27; the second open then works | |
| the `xattr -dr com.apple.quarantine /Applications/KVN.app` line, on a fresh copy | KVN opens with no refusal (record whether Open Anyway or this line was used, and try the other on a second quarantined copy) | |
| first launch | the helper install is offered, then the administrator prompt | |
| `sudo launchctl print system/com.shoesproxy.daemon` | the job exists, state running, a pid | |
| paths block | plist, `/Library/PrivilegedHelperTools/shoesd`, `/var/run/shoesd`, `/var/log/shoesd` exist | |
| `/var/run/shoesd` and the socket | exist and are root-owned (`ls -ld /var/run/shoesd; ls -l /var/run/shoesd`); record the modes | |

### 1a. The servers move out of KSafe's shared store

Only on a Mac where an earlier KVN build saved servers (the baseline shows
the `(shared)` lines as `E`). Before installing this build, count the servers
in the old one and confirm where they are:

```bash
strings "$HOME/.eu_anifantakis_ksafe/eu_anifantakis_ksafe_datastore.preferences_pb" | grep -c kvn.configs.v1
```

Then do the first launch above, and afterwards:

```bash
strings "$HOME/.eu_anifantakis_ksafe/eu_anifantakis_ksafe_datastore.preferences_pb" | grep -c kvn.configs.v1
strings "$HOME/Library/Application Support/KVN/kvn/eu_anifantakis_ksafe_datastore_kvn.preferences_pb" | grep -c kvn.configs.v1
```

| | Expected | Result |
|---|---|---|
| before: the shared file | counts `kvn.configs.v1` (not 0) | |
| after first launch: the server list | every server, the selection and the settings as before | |
| after: the shared file | `0`: the key moved; the file and its `(shared)` Keychain item remain | |
| after: KVN's file | counts `kvn.configs.v1` (not 0); paths block shows it and the `eu.anifantakis.ksafe.kvn` Keychain item | |
| the second launch | the same servers; the log has no "migration:" line | |
| if a launch logged a `migration: could not …` line | KVN showed its own (possibly empty) list and the shared file still counts `kvn.configs.v1`; the next launch merges the old servers in (record both launches) | |

## 2. Crash recovery

Connect in the app, note the pid and the routes, then:

```bash
sudo launchctl print system/com.shoesproxy.daemon | grep -E 'pid|state'
sudo kill -9 $(pgrep -x shoesd)
sleep 5
sudo launchctl print system/com.shoesproxy.daemon | grep -E 'pid|state'
netstat -rn | diff - /tmp/routes-before.txt   # only route entries matter; Expire and timing columns differ
scutil --dns | diff - /tmp/dns-before.txt
ls -l /var/db/shoesd/applied.json
```

Record which of these happened; the brief asks for the observation, not a
pass.

| | Expected | Result |
|---|---|---|
| pid before and after | launchd restarts the job: a new pid | |
| routes and DNS | reverted, or the session recovered from `applied.json` (say which) | |
| the app | recovers (reconnects or shows Disconnected) or reports the loss | |
| notification | | |
| `applied.json` | gone after recovery, or present (say which) | |

## 3. Adoption

With the tunnel up, quit KVN and choose "Quit, keep the tunnel", then relaunch.

| | Expected | Result |
|---|---|---|
| after quit | tunnel still up (exit address unchanged) | |
| after relaunch | Connected, with the adopted notification | |

## 4. The tray

| | Expected | Result |
|---|---|---|
| icon | visible in the menu bar | |
| Open, Connect, Disconnect, Quit | each works | |
| notification | one on every state change | |
| Close (the window's close button) | hides the window; the tray stays | |
| Quit over a live tunnel | asks (Disconnect and quit, Quit keep the tunnel, Cancel) | |

## 5. Uninstall KVN… with "keep" ticked, from the Help menu, while connected

Connect first. Then Help, Uninstall KVN…. The confirmation has "Keep my
servers and settings" ticked by default and Cancel as the default button.

| | Expected | Result |
|---|---|---|
| administrator prompts | exactly one | |
| paths block afterwards | none of the system paths exist (a leftover `/var/db/shoesd/applied.json` with its directory is allowed only if the session was not clean: say so); `/Applications/KVN.app` gone | |
| `KVN.app` | in the Trash | |
| `~/Library/Application Support/KVN` | remains | |
| `sudo launchctl print system/com.shoesproxy.daemon` | fails (no job) | |
| `netstat -rn \| diff - /tmp/routes-before.txt` | no difference | |
| `scutil --dns \| diff - /tmp/dns-before.txt` | no difference | |
| the final message | "KVN was uninstalled." (or the Trash message if the move failed); with the routes warning appended only if `applied.json` was left (check 13) | |
| after OK on the final dialog: `pgrep -lx KVN` | prints nothing (KVN trashed its own bundle while running, then exited) | |
| "KVN quit unexpectedly" dialog | none | |
| new `KVN*` file in `~/Library/Logs/DiagnosticReports` (`ls -t ~/Library/Logs/DiagnosticReports \| head`) | none | |

## 6. Reinstall, then Uninstall KVN… from the tray with "keep" unticked

Reinstall from the dmg (copy KVN.app back, open, accept the helper install),
create a server so there is data, then tray, Uninstall KVN…, untick
"Keep my servers and settings".

```bash
security find-generic-password -s eu.anifantakis.ksafe.kvn -a kvn:__ksafe_master__    # must fail
```

| | Expected | Result |
|---|---|---|
| paths block before (data exists) | the per-user paths exist | |
| with the final dialog still open: `ls -A "$HOME/Library/Application Support/KVN"` | only `instance.lock` (the running KVN still holds it) | |
| with the final dialog still open: `open -n ~/.Trash/KVN.app` (or wherever the bundle went) | no second KVN: `pgrep -lx KVN` still shows one pid, and the first window comes forward | |
| every per-user path afterwards (after OK) | gone: Application Support/KVN (KVN's KSafe store and `instance.lock` with it), the preferences plist, saved state, caches | |
| KVN's Keychain item (`eu.anifantakis.ksafe.kvn` / `kvn:__ksafe_master__`) | gone (`security find-generic-password` fails) | |
| the `(shared)` lines | unchanged from the baseline: `~/.eu_anifantakis_ksafe` and `eu.anifantakis.ksafe.shared` are not touched | |
| system paths | gone, as in check 5 | |
| `KVN.app` | record whether it went to the Trash | |
| after OK on the final dialog: `pgrep -lx KVN` | prints nothing (KVN trashed its own bundle while running, then exited) | |
| "KVN quit unexpectedly" dialog | none | |
| new `KVN*` file in `~/Library/Logs/DiagnosticReports` (`ls -t ~/Library/Logs/DiagnosticReports \| head`) | none | |

## 7. Reinstall, drag `KVN.app` to the Trash, run `uninstall.sh`

```bash
sudo sh /Volumes/KVN/uninstall.sh; echo $?
```

Run it twice: answer `y` to "Also delete ... servers and settings?" once, `N`
the other time (reinstall in between).

| | Expected | Result |
|---|---|---|
| daemon | removed: plist, `shoesd`, `/var/run/shoesd`, `/var/log/shoesd`, the job | |
| answer `y` | the per-user paths and KVN's Keychain item (`eu.anifantakis.ksafe.kvn`) are gone; the `(shared)` lines unchanged from the baseline | |
| answer `N` | the per-user paths remain | |
| exit code (`echo $?`) | 0 (3, with the routes warning as the last line, if `applied.json` was left: see check 13) | |
| with a copy at `~/Applications/KVN.app` too | asked "Delete <home>/Applications/KVN.app?", where `<home>` is `dscl . -read /Users/$USER NFSHomeDirectory`; `y` deletes it | |
| run without sudo: `sh /Volumes/KVN/uninstall.sh; echo $?` | "This needs administrator rights." and exit 1 | |

## 8. Uninstall from the mounted dmg

Mount the dmg and run KVN straight from `/Volumes/KVN/KVN.app` (do not copy
it), accept the helper install, then Uninstall KVN… from the tray.

| | Expected | Result |
|---|---|---|
| the helper | removed (paths block) | |
| the "drag KVN to the Trash" dialog | appears (the app cannot trash a read-only volume) | |
| the dmg | still mounts and ejects normally afterwards | |

## 9. Help menu: Uninstall KVN… opens the confirmation

| | Expected | Result |
|---|---|---|
| Help, Uninstall KVN… | the confirmation opens | |
| the window while the Swing dialog is open | does not freeze (resize, move, hover the tray) | |
| Cancel | nothing removed (paths block unchanged), the app stays | |
| Return | the default is Cancel: nothing removed | |
| Esc | nothing removed | |

## 10. Help menu and the standard shortcuts

| | Expected | Result |
|---|---|---|
| Cmd+C and Cmd+V in a text field (a server name, the link field) | copy and paste work | |
| Cmd+A, Cmd+X, Cmd+Z in the same field | work | |
| Cmd+Q | quits (and asks, over a live tunnel) | |
| Cmd+W | closes the window as before | |

## 11. `uninstall.sh` manual mode closes a running KVN

The process name is `KVN`.

```bash
pgrep -lx KVN                                   # before: a pid
sudo sh /Volumes/KVN/uninstall.sh; echo $?      # answer N to everything
pgrep -lx KVN                                   # after: nothing
```

Manual mode always removes the daemon: `pkill -x -U "$SUDO_USER" KVN` runs first, then the
system part. The `N` answers only skip the user data and the app. So this
check leaves the Mac without the helper; open KVN again (and accept the helper
install) before any later check that needs it. Run it last, or reinstall after.

| | Expected | Result |
|---|---|---|
| `pgrep -lx KVN` before | one pid | |
| `pgrep -lx KVN` after | nothing; the app window is gone | |
| with a second account logged in (fast user switching) running KVN: `pgrep -lx -U <other> KVN` after | still its pid: only the invoking user's KVN is closed | |

## 12. Cancel at the administrator prompt

Installed, with KVN running. Help, Uninstall KVN…, Uninstall, and at the
administrator prompt press Cancel.

| | Expected | Result |
|---|---|---|
| paths block | identical to before: nothing removed, the job still runs | |
| `KVN.app` | not in the Trash | |
| the app | stays open | |
| the message | "KVN could not be uninstalled. Nothing was moved to the Trash." with the detail "Removal was cancelled." | |
| the VPN | if it was connected, record whether it was disconnected | |

## 13. A kept revert record

Simulates a session that never ended cleanly. KVN disconnected, the helper
installed:

```bash
sudo touch /var/db/shoesd/applied.json
```

Then tray, Uninstall KVN…, "keep" unticked. Afterwards `sudo ls -l /var/db/shoesd`.
If the daemon consumed the file on its way out, the check is moot: say so.

| | Expected | Result |
|---|---|---|
| `applied.json` afterwards | still there, alone in `/var/db/shoesd` | |
| the final message | "KVN was uninstalled." followed by "Routes or DNS settings from the last VPN session may not have been restored. Restarting your Mac clears them." | |
| user data and `KVN.app` | removed and trashed as in check 6 (3 is not a failure) | |
| manual mode instead (`sudo sh /Volumes/KVN/uninstall.sh; echo $?`) | goes on to the data and app questions, prints the same warning last, exit 3 | |

Remove the file afterwards: `sudo rm -rf /var/db/shoesd`.

## Verdict

(Owner: one paragraph.)

## Defects

(Owner: one heading per defect, with the command and the observed output.)

## Not run

(Owner: anything skipped, and why.)
