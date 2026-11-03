# macOS distribution — design

**Date:** 2026-11-03
**Status:** approved in conversation, pending the written review

## Why

Linux (`.deb` / `.rpm`, #55) and Windows (the MSI, #52) are finished for beta
testers: each installs, upgrades and removes the `shoesd` daemon through the
platform's own package machinery. macOS is not. Today a tester gets an
ad-hoc-signed `.dmg`; KVN installs `shoesd` on first launch through the
administrator prompt (`DaemonInstaller` → `shoesd install`), and **dragging KVN
to the Trash leaves a root daemon running** — `/Library/PrivilegedHelperTools/shoesd`,
launchd job `com.shoesproxy.daemon` (`KeepAlive`, `RunAtLoad`), `/var/run/shoesd/`,
`/var/log/shoesd/`. Three macOS behaviours have also never been run:
crash recovery under launchd, adoption of a running session on relaunch, and
the tray (`ROADMAP.md`, "Desktop app").

The goal: a macOS tester can install, run and **easily and completely remove**
KVN and its daemon, and the macOS client is verified to the same level as
Windows.

## Decisions made (the owner's)

1. **No Apple Developer Program membership for now.** So no Developer ID
   signature, no notarization, no `SMAppService`, no signed `.pkg`.
2. **Keep the `.dmg` with the in-app administrator-prompt install.** This is
   what Tunnelblick, Clash Verge Rev and Hiddify do; every client that ships a
   `.pkg` (Mullvad, OpenVPN Connect, ZeroTier, NetBird, Pritunl) signs and
   notarizes it, and an unsigned `.pkg` only adds a second Gatekeeper hurdle.
3. **An in-app "Uninstall KVN…" on macOS only.** It is a common pattern for
   dmg-shipped apps with a root helper (Tunnelblick, Clash Verge Rev), because
   nothing else on macOS can remove one. On Windows and Linux it is not —
   users remove apps through Settings → Apps and `apt` / `dnf`, which already
   remove the daemon.
4. **On Windows and Linux, remove today's tray item "remove helper".** It
   strips the daemon out from under an installed package, and the next launch
   asks for the password to put it back. No in-app uninstall replaces it there.
5. **A misclick must never remove anything:** confirmation first, Cancel the
   default button, then the administrator prompt.

## Goals

- **G1 — Getting past Gatekeeper is obvious.** The dmg window holds a short
  "Read me first" (Open Anyway in System Settings → Privacy & Security, and
  the `xattr -dr com.apple.quarantine /Applications/KVN.app` alternative).
  The same text goes into the release notes / `docs/build.md`.
- **G2 — Uninstall KVN… on macOS**, in the tray menu (replacing "remove
  helper") and in the macOS application menu (the menu bar's "KVN" menu).
  Flow:
  1. Confirmation dialog, Cancel the default. It lists what will be removed
     and warns when a tunnel is up. A checkbox **"Keep my saved servers"**,
     ticked by default.
  2. A tunnel that is up is stopped through the controller first (as
     `IndicatorController.uninstall()` already does).
  3. **One** administrator prompt runs `shoesd uninstall` (job, binary,
     socket directory, and whatever else it owns — logs included; see
     "Open for the builder").
  4. Unless "keep" stayed ticked, KVN's per-user data is deleted:
     `~/Library/Application Support/KVN` and any other per-user file KVN
     writes (caches, saved state, Java preferences under its bundle ID —
     the builder enumerates them).
  5. KVN moves `KVN.app` to the Trash and quits. A process cannot reliably
     delete its own bundle while running, so a small script copied to a temp
     directory waits for KVN's PID to exit, then moves the bundle (the pattern
     Apple DTS recommends). The Trash, not `rm -rf`: recoverable, and needs
     no root for a bundle in `/Applications` owned by the user.
  6. A failure at step 3 leaves everything else in place and says why (the
     existing `UninstallPrompt.failed` with the manual command); it never
     deletes the app with the daemon still installed.
- **G3 — `uninstall.sh` for someone who already trashed the app.** The same
  steps under `sudo`, shipped at the top level of the dmg and inside the
  bundle (`KVN.app/Contents/Resources/uninstall.sh` or wherever jpackage puts
  app resources). It must work with no `KVN.app` present: it cannot rely on
  the bundled `shoesd`, so it either uses the installed
  `/Library/PrivilegedHelperTools/shoesd uninstall` when present, or falls
  back to doing the removal itself (`launchctl bootout system/com.shoesproxy.daemon`,
  remove the plist, binary, `/var/run/shoesd`, `/var/log/shoesd`). It asks
  before deleting the per-user data. Safe to run twice; safe with nothing
  installed.
- **G4 — Windows and Linux lose "remove helper".** The tray menu offers no
  uninstall there. `DaemonInstaller.uninstall()` stays only if macOS uses it.
- **G5 — The three unrun macOS checks are run and recorded**, as the Windows
  run was (`docs/superpowers/plans/notes/2026-10-25-windows-daemon-live-run.md`):
  - crash recovery: `kill -9` the daemon; launchd restarts it and the
    session is reverted or recovered as on Linux;
  - adoption: quit and relaunch KVN with a tunnel up; it shows Connected;
  - the tray: icon, menu, notifications on every state change, Close hides
    the window, Quit over a live tunnel asks;
  - plus the new flows: Uninstall KVN… end to end (both checkbox states),
    `uninstall.sh` with the app already trashed, a reinstall afterwards.
  Defects found are fixed or, if they belong to shoes, written up in
  `docs/shoes-upstream-issues.md`.

## Non-goals

- Signing, notarization, `SMAppService`, a `.pkg` — revisit if a Developer ID
  is bought.
- A Homebrew cask (later; if added, it must carry `uninstall launchctl:
  "com.shoesproxy.daemon"` so `brew uninstall` does not leave the daemon).
- Auto-update on macOS.
- `shoesd` removing itself when the app disappears: an app moved to another
  folder or an unmounted external drive would look deleted.
- macOS template (monochrome) tray images — already a recorded follow-up.
- An uninstall entry in the shared Compose settings screen (`sharedUI`): the
  menu bar and tray are where a Mac user looks, and it keeps the feature out
  of common code. *(My call.)*

## Anti-goals

- Anything removed on a single click, or on Return in a dialog.
- Deleting the app while the daemon stays installed.
- Deleting saved servers unless the user unticked the box.
- `uninstall.sh` that needs the app it is uninstalling.
- Any change to what `shoesd` listens on (AGENTS.md's security rules apply).

## Constraints

- User-visible strings via `Res.string` in all four locales (the tray already
  takes its strings through `TrayStrings` / `UninstallStrings`).
- The project's "done": both gate invocations, module tests, and
  `build-logic` tests if packaging changes.
- jpackage builds the dmg (`packageDmg` consumes `createDistributable`'s
  `KVN.app`, `docs/architecture/desktop.md`); extra dmg content (the readme,
  `uninstall.sh`) goes through Compose's / jpackage's resource mechanisms or a
  post-processing step in `build-logic`, as the Linux and Windows packages do.
- The live checks need a person at the Mac (administrator prompt, tray).

## Settled after review *(my calls — the owner may override)*

- **"Keep" means keep everything per-user.** The checkbox reads "Keep my
  servers and settings". Ticked: nothing in the user's account is touched —
  `~/Library/Application Support/KVN`, the KSafe store and wherever KSafe
  keeps its key, Java preferences, logs. Unticked: all of it goes. No
  selective delete, so a partial delete can never leave servers unreadable.
  The builder finds every location KSafe and the app write to (including a
  Keychain item, if KSafe uses one) and removes them all on "unticked".
- **Uninstall KVN… is always offered on macOS** in a packaged build, whether
  the daemon is installed, refused, crashed or stopped — and on the
  simulation. "Installed" is judged by the launchd plist or the binary in
  `/Library/PrivilegedHelperTools`, not by the socket. With nothing
  installed, the administrator prompt is skipped and the dialog says only the
  app (and, if unticked, the data) will be removed. A development run
  (no bundle) does not offer it.
- **`uninstall.sh` acts for the invoking user only** (`$SUDO_USER`, refusing
  to run without `sudo`). It removes the daemon unconditionally, asks before
  removing that user's data, and if `/Applications/KVN.app` (or
  `~/Applications/KVN.app`) still exists, asks and then deletes it — not to
  root's Trash. Other accounts' data is left; the script says so.
- **When the bundle cannot be moved to the Trash** — running from the
  mounted dmg, App Translocation, or a bundle the user cannot write — the
  daemon and data are still removed, and the final dialog tells the user to
  drag KVN to the Trash themselves. The confirmation dialog does not need to
  predict this. The builder may resolve a translocated path to the original
  if it is cheap; it is not required.
- **The live checks (G5) are run by the owner** on the development Mac
  (Apple silicon, macOS 27). Intel and other macOS versions are out of scope:
  only `shoesd-macos-arm64` exists. The plan is phased: build and test →
  a written checklist handed to the owner → fixes for what the run finds.

## Open for the builder

- Exactly what `shoesd uninstall` removes on macOS at the pinned release
  (0.9.4) — read its source; if it leaves `/var/log/shoesd`, KVN's flow and
  `uninstall.sh` remove it themselves, or a shoes issue is filed.
- Whether the admin prompt for `shoesd uninstall` and the per-user deletion
  can stay separate (per-user deletion needs no root and should not run as
  root).
- How the macOS application menu is added (Compose `MenuBar` on the window,
  or AWT `Desktop` app-menu hooks) given the window can be hidden.
- The dmg layout (background, icon positions) — plain is fine.
- Where the Gatekeeper text lives in the repo and how it is translated (a
  plain-English file in the dmg is acceptable; the in-app strings are not).
