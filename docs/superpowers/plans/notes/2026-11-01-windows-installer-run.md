# Windows installer — install, upgrade, uninstall (2026-11-01)

The MSI walked through the way a beta tester would use it, on the
development host: install, first launch, upgrade over a running KVN, and
removal from Settings. The live tunnel run that preceded it is
`2026-10-25-windows-daemon-live-run.md`.

**Verdict:** after four fixes made during the run, one MSI installs KVN and
its daemon with one UAC prompt, upgrades over a running and connected KVN
without a dialog or a reboot, and uninstalls everything it installed,
leaving routes, NRPT and adapter DNS exactly as before. One daemon defect was
found and is fixed on a shoes branch, not yet released
(`docs/shoes-upstream-issues.md` §12).

## Host

| | |
|---|---|
| OS | Windows 11 Pro 10.0.26300, Russian locale |
| Other tenants | Tailscale (two NRPT rules), Hyper-V switches |
| User | a local administrator, unelevated |
| shoes | 0.9.2 (`shoesd-windows-x86_64.tar.gz`); 0.8.1 installed from the October run |
| Installer | `KVN-0.4.404.msi` to `KVN-0.4.407.msi`, built from this branch with `:desktopApp:packageMsi`, unsigned |

## What the MSI was before

Read from `KVN-0.4.404.msi`'s tables before anything changed:

- no `Shortcut` table, so no Start-menu entry or desktop shortcut;
- `Manufacturer` `Unknown`, so the publisher in Settings → Apps and the
  registry key `Software\Unknown\KVN` were both `Unknown`;
- no custom actions of KVN's, so the daemon was neither installed nor
  removed.

## Fresh install (0.4.404, the daemon actions added)

One wizard and one UAC prompt. The log shows `KvnInstallDaemon` running
`C:\Program Files\KVN\app\resources\shoesd.exe install` as the system;
`%ProgramFiles%\shoesd\install.log` gained `shoesd 0.9.2: installed` over the
`0.8.1` line, so the service was updated in place. Settings → Apps: one
entry, KVN 0.4.404, publisher KVN. Start menu `KVN\KVN.lnk` and the public
desktop `KVN.lnk` both present. Launched from the Start menu, it showed no
install prompt, connected, and the exit address changed.

## Upgrade over a running KVN (0.4.405), before the close action

With KVN connected, the upgrade stopped at Restart Manager's "The setup was
unable to automatically close all requested applications": RM asks KVN to
close, and a close request hides KVN to the tray. Quit from the tray then did
not respond either, and KVN was stopped by hand. Setup then finished, with
two results:

- `KvnInstallDaemon` failed with exit 6, `the shoesd service is
  StopPending, not Stopped, after 15s`. KVN had still been running, with its
  status and stats streams open, when the old service was asked to stop, and
  shoesd's graceful shutdown waits for those streams to end — §12. (The
  exit code was ignored as designed. A later install, with KVN gone,
  succeeded.)
- "You must restart your system". The old version's files, still in use,
  were queued for deletion at reboot — 816 `PendingFileRenameOperations`
  entries, by the same paths the new version had just installed to. **After
  the reboot 191 of the 193 jars in `%ProgramFiles%\KVN\app` were gone** and
  KVN could not start, while Settings still listed 0.4.405. Installing
  0.4.406 over it restored all 193.

## Upgrade over a running KVN (0.4.407), with the close action

Two KVN copies running (see the next section), one connected. No dialog, no
reboot prompt, no pending renames for KVN afterwards. The log: `KvnCloseApp`
before `RemoveExistingProducts`, then `KvnInstallDaemon` — which succeeded
this time, since no client held the old service. Both KVN processes gone,
all 193 jars present, the session reverted (no `shoesd` routes, only
Tailscale's NRPT rules). An upgrade drops the tunnel; testers reconnect.

The old package's own close action, from 0.4.406, logged `1603`:
`Stop-Process -Name KVN -ErrorAction SilentlyContinue` with nothing to stop
still left `powershell -Command` exiting 1. Fixed for 0.4.407 onwards with a
pipeline and `exit 0`; the exit code was ignored either way.

## Two copies of KVN

Opening KVN from the Start menu twice, 7 s apart, gave two full copies (two
processes each), both on the daemon. KVN takes seconds to show its window and
had no single-instance guard. Fixed in `SingleInstance`: a second launch asks
the first for its window and exits.

## Uninstall from Settings, connected

KVN open and connected; Settings → Apps → KVN → Uninstall. No dialogs, no
reboot. Afterwards: no KVN process, no `shoesd` service, no
`%ProgramFiles%\shoesd`, no `%ProgramFiles%\KVN`, no shortcuts, no
Settings entry, no `HKLM\Software\KVN`, no `shoesd` adapter, no pending
renames — and the route, NRPT and adapter-DNS snapshot taken before
connecting compared equal line for line. `%APPDATA%\KVN` stays, with the
saved servers, by design.

## Clean machine (0.4.409, the build to hand out)

After the uninstall above, with no `shoesd` service or directory left:
`KvnCloseApp` skipped (nothing installed), `KvnInstallDaemon` ran, and
`install.log` held only `shoesd 0.9.2: installed`. No install prompt from the
app. Double-clicking the desktop shortcut twice in quick succession gave one
KVN (one launcher process; the second launch wrote `activate` and exited).
The tester connected from the saved server; the tunnel itself was not
re-checked on this build — the exit address was read only after they had
disconnected — but this build's daemon and app paths are the ones 0.4.404
carried traffic through above.

## After review: fail-closed and rollback (0.4.411)

Review of #52 found three gaps; each was then tested on this machine.

**A KVN the installer cannot close stops the install.** A `KVN.exe` started
as SYSTEM (a copy of `PING.EXE`, as a scheduled task) stands in for one
running elevated or in another session. A repair launched as a tester would
launch it (unelevated, basic UI, UAC) ran the close action as the user
("32bit Impersonated custom action server"). It could not stop the process,
`WixQuietExec` returned 1603, and the install ended with "Configuration
failed" before touching anything: KVN 0.4.411 still installed, all 193 jars,
service running. Launched from an elevated prompt instead, the same action
could stop the SYSTEM process and the upgrade went through, which is the
right outcome too.

**Rollback undoes the daemon actions.** Two copies of the 0.4.411 MSI, each
with a deferred `cmd /c exit 1` injected, run silently from an elevated
script:

| Case | Result |
|---|---|
| Fresh install (no service before), failing after `KvnInstallDaemon` | 1603. The log shows `CustomActionRollback(KvnInstallDaemonRollback)`. No KVN, no `shoesd` service, no `%ProgramFiles%\shoesd` |
| Uninstall failing after `KvnUninstallDaemon` | 1603. The log shows `CustomActionRollback(KvnUninstallDaemonRollback)`. KVN 0.4.411 still installed, `shoesd` service back |
| The same uninstall with the failure skipped, then the real 0.4.411 | Both succeed. 0.4.411 installed with its service |

Not exercised: rolling back an install over an existing service, where the
service is deliberately left as `install` left it.

**A relaunch straight after a crash starts.** `SingleInstanceTest` now runs
a second JVM. Its first run showed that Windows releases a killed process's
lock about 50 ms after the kill, so a launch in that window asked a dead KVN
for its window and exited. `acquire` now retries a taken lock for up to a
second.

## Not covered
- A standard (non-administrator) account: the daemon admits only SYSTEM and
  Administrators on Windows, so such a tester cannot connect at all. Not
  attempted.
- Signing: the MSI is unsigned, so SmartScreen and UAC name no publisher.
- Windows on ARM.
