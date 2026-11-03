# macOS distribution — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A macOS tester can get past Gatekeeper, run KVN, and remove KVN and its daemon completely, from the app or from a script. Windows and Linux lose the tray's "remove helper". The unrun macOS checks get run.

**Architecture:** One shell script, `uninstall.sh`, holds every path KVN leaves on a Mac. It ships inside the app (`Contents/app/resources/`) and at the top of the dmg. The app runs it twice: `--system` behind the osascript administrator prompt, then `--user-data` as the user if "keep" was unticked. After that the app moves its own bundle to the Trash through `java.awt.Desktop.moveToTrash`. Run by hand under `sudo`, the script does both parts and asks before deleting data or the app. The tray's existing removal flow in `IndicatorController` becomes this uninstall, offered on macOS only.

**Tech Stack:** Kotlin/JVM 17, Compose for Desktop, Swing dialogs, POSIX `sh`, Gradle convention plugins (`build-logic`), `hdiutil`.

**Spec:** `docs/superpowers/specs/2026-11-03-macos-distribution-design.md`

## Global Constraints

- No Developer ID: no signing, notarization, `SMAppService` or `.pkg`. Nothing in this plan may break the app image's ad-hoc signature. **Never add or modify files inside a finished `KVN.app`.** Anything shipped inside the app goes in through `prepareAppResources`, before jpackage signs it.
- User-visible app strings go through `Res.string` in all four locales (`values`, `values-de`, `values-nl`, `values-ru` under `sharedUI/src/commonMain/composeResources/`). The dmg's readme is English only (spec).
- Backtick test names: no commas. Format one module at a time, never the repo (`./gradlew :desktopApp:ktlintFormat`).
- AGENTS.md security rules apply: nothing here may change what `shoesd` listens on.
- macOS paths, copied from shoes 0.9.4 `src/bin/shoesd/install.rs` and `main.rs`: the job is `com.shoesproxy.daemon`, with plist `/Library/LaunchDaemons/com.shoesproxy.daemon.plist`, binary `/Library/PrivilegedHelperTools/shoesd`, socket dir `/var/run/shoesd`, log dir `/var/log/shoesd`, and revert record `/var/db/shoesd/applied.json`. `shoesd uninstall` removes only the job, the plist and the binary.
- Per-user paths, observed on the development Mac:
  - `~/Library/Application Support/KVN`
  - `~/.eu_anifantakis_ksafe`, plus the Keychain generic password with service `eu.anifantakis.ksafe.shared` and account `__ksafe_master__` (KSafe 3.3.0)
    - *Superseded after review:* that is KSafe's shared default, not KVN's. KVN now keeps its own store under `Application Support/KVN/kvn/` with Keychain item `eu.anifantakis.ksafe.kvn` / `kvn:__ksafe_master__`, migrates the old key out, and the uninstall no longer touches the shared directory or item — see `docs/architecture/desktop.md`, "Saved servers".
  - `~/Library/Preferences/com.github.kvn.desktopApp.plist`
  - `~/Library/Saved Application State/com.github.kvn.desktopApp.savedState`
  - `~/Library/Caches/com.github.kvn.desktopApp`
- "Done", from AGENTS.md:
  - module tests pass: `./gradlew :desktopApp:test` and `./gradlew -p build-logic test`;
  - `./gradlew :sharedUI:build` passes, because shared resources change;
  - both gates pass: `./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt`.

## Review Focus

1. **A crashed session's revert record.** If `/var/db/shoesd/applied.json` still exists after the daemon is booted out, the routes and DNS were never restored. The script must keep that file and print a warning, never delete it. *(Task 1, test `aRemainingRevertRecordIsKeptAndReported`.)*
2. **A bundle path with spaces or a quote** (`/Users/a/My Apps/KVN's.app`) has to survive two layers of quoting, shell and AppleScript. *(Task 3, test `aScriptPathWithSpacesAndAQuoteIsQuotedForBothLayers`.)*
3. **A cancelled administrator prompt.** Nothing is removed and no user data is touched. The app stays open and says it was cancelled. *(Task 3, test `aCancelledPromptRemovesNothingAndSkipsUserData`.)*
4. **Running the script twice, or with nothing installed,** exits 0 and changes nothing. *(Task 1, test `runningWithNothingInstalledSucceedsAndChangesNothing`.)*
5. **Manual mode without `sudo` or without a terminal answer.** It refuses without root. On empty input every question defaults to No, so no data and no app are deleted. *(Task 1, tests `manualModeRefusesWithoutRoot` and `manualModeWithNoAnswersKeepsDataAndApp`.)*

---

### Task 1: `uninstall.sh`

**Files:**
- Create: `desktopApp/packaging/macos/uninstall.sh`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/uninstall/UninstallScriptTest.kt`

**Interfaces:**
- Produces: `sh uninstall.sh --system` (must run as root), `sh uninstall.sh --user-data` (runs as the user), and `sudo sh uninstall.sh` (manual mode). Exit codes: 0 success; 1 refused (wrong user, unknown argument); 2 a removal step failed. Test hooks, read from the environment:
  - `KVN_ROOT` is a prefix for every system path, default empty. When set, it also lifts the root requirement.
  - `KVN_UID` overrides `id -u` for the manual-mode root check.
  - The script finds `launchctl`, `security`, `defaults`, `pkill` and `sudo` on `PATH`, so tests can stub them.

- [ ] **Step 1: Write the failing tests.** Model the harness on `build-logic/src/test/kotlin/com/github/kvn/gradle/LinuxDaemonScriptletsTest.kt`:
  - a temp dir standing in for `KVN_ROOT` and for `HOME`;
  - stub commands in `bin/`, each appending `name args` to a log;
  - `assumeTrue(File("/bin/sh").canExecute())`.

  Seed the fake root with: the plist; the binary as a stub that logs `shoesd uninstall` and deletes the plist and itself; `var/run/shoesd/shoesd.sock`; `var/log/shoesd/shoesd.log`; and an empty `var/db/shoesd/`.

  Tests:
  - `systemModeRunsTheInstalledShoesdUninstallThenRemovesItsDirectories`: the log has `shoesd uninstall`. The plist, the binary, `var/run/shoesd`, `var/log/shoesd` and `var/db/shoesd` are all gone. Exit 0.
  - `systemModeWithoutAnInstalledBinaryBootsOutAndRemovesThePlistItself`: no binary is seeded. The log has `launchctl bootout system/com.shoesproxy.daemon`. The plist is gone. Exit 0.
  - `aRemainingRevertRecordIsKeptAndReported`: seed `var/db/shoesd/applied.json`. That file still exists afterwards. Output contains `applied.json`. `var/log/shoesd` is gone. Exit 0.
  - `runningWithNothingInstalledSucceedsAndChangesNothing`: an empty root, run `--system` twice. Both exit 0.
  - `userDataModeRemovesEveryPerUserPathAndTheKeychainItem`: seed each per-user path from Global Constraints under the fake `HOME`. All of them are gone. The log has `security delete-generic-password -s eu.anifantakis.ksafe.shared -a __ksafe_master__` (*superseded after review: now `-s eu.anifantakis.ksafe.kvn -a kvn:__ksafe_master__`, and the shared item and `~/.eu_anifantakis_ksafe` must survive*) and `defaults delete com.github.kvn.desktopApp`. Exit 0, even when the `security` stub exits 44.
  - `userDataModeLeavesOtherFilesAlone`: `~/Library/Application Support/Other` and `~/Library/Preferences/com.example.plist` survive.
  - `manualModeRefusesWithoutRoot`: no args, `KVN_UID=501`, no `KVN_ROOT`. Exit 1. Output contains `sudo sh`. Nothing removed.
  - `manualModeWithNoAnswersKeepsDataAndApp`: no args, `KVN_ROOT` set, `SUDO_USER` set, stdin empty, and `Applications/KVN.app` seeded under the fake root. The system part is removed. The per-user paths and `KVN.app` remain.
  - `manualModeWithYesAnswersRemovesDataAsTheUserAndTheApp`: stdin `y\ny\n`. The log has `sudo -u <SUDO_USER> /bin/sh <script> --user-data`. `KVN.app` is gone.
  - `manualModeClosesARunningKvnFirst`: the log has `pkill -x KVN` before `shoesd uninstall`.

- [ ] **Step 2: Run them and see them fail.**
  Run: `./gradlew :desktopApp:test --tests '*UninstallScriptTest*'`
  Expected: FAIL, because the script does not exist yet.

- [ ] **Step 3: Write `desktopApp/packaging/macos/uninstall.sh`.**
  - POSIX `sh` with `set -u`, not `set -e`: every removal step is attempted, as in `shoesd uninstall`. Failures are collected and the script exits 2.
  - **`--system`:**
    1. If `$KVN_ROOT/Library/PrivilegedHelperTools/shoesd` is executable, run `shoesd uninstall`.
    2. Then always run `launchctl bootout system/com.shoesproxy.daemon`, ignoring the result, and `rm -f` the plist and the binary.
    3. Then `rm -rf` `/var/run/shoesd` and `/var/log/shoesd`.
    4. If `/var/db/shoesd/applied.json` exists, keep it and print `routes or DNS from the last session may not have been restored; see /var/db/shoesd/applied.json`. Otherwise `rm -rf /var/db/shoesd`.
  - **`--user-data`:** refuse when uid is 0 and `KVN_ROOT` is unset. Run `defaults delete com.github.kvn.desktopApp`, then `rm -rf` each per-user path, then `security delete-generic-password …`. Every command's failure is ignored.
  - **No arguments (manual mode):**
    1. Require uid 0 (`KVN_UID` or `id -u`) and a non-empty `SUDO_USER`, or exit 1 with `Run it with: sudo sh "<path to this script>"`.
    2. Run `pkill -x KVN`, then the system part.
    3. Ask `Also delete $SUDO_USER's KVN servers and settings? [y/N]`. On `y`, run `sudo -u "$SUDO_USER" /bin/sh "$0" --user-data`.
    4. For each of `/Applications/KVN.app` and `/Users/$SUDO_USER/Applications/KVN.app` that exists, ask `Delete <path>? [y/N]`. On `y`, `rm -rf` it.
    5. Read the answers with `read -r`. EOF or anything other than `y`/`Y` means No.
    6. Finish by saying other accounts' KVN data, if any, was left in place.
  - A header comment names the shoes 0.9.4 paths and why the revert record is kept.

- [ ] **Step 4: Run the tests and see them pass.**
  Run: `./gradlew :desktopApp:test --tests '*UninstallScriptTest*'`
  Expected: PASS.

- [ ] **Step 5: Commit**
  ```bash
  git add desktopApp/packaging/macos/uninstall.sh desktopApp/src/test/kotlin/com/github/kvn/desktopApp/uninstall/UninstallScriptTest.kt
  git commit -m "feat(macos): uninstall.sh removes the daemon, its directories and a user's KVN data"
  ```

### Task 2: Ship `uninstall.sh` inside the app

**Files:**
- Modify: `desktopApp/build.gradle.kts`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonPaths.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt`

**Interfaces:**
- Consumes: the Task 1 script.
- Produces:
  - `DaemonPaths.bundledResource(name: String): Path?`. It resolves against `compose.application.resources.dir` and returns null when there is no such property or no regular file there. `bundledBinary()` is reimplemented on top of it.
  - `const val UNINSTALL_SCRIPT = "uninstall.sh"` in `DaemonPaths.kt`.

- [ ] **Step 1: Write the failing test** `bundledResourceFindsAFileInTheResourcesDirAndNothingElse`. Set the system property to a temp dir holding `uninstall.sh`. Assert the path for `"uninstall.sh"` and null for `"missing"`. Clear the property and assert null. Restore the property in `finally`.
- [ ] **Step 2: Run it** (`./gradlew :desktopApp:test --tests '*DaemonPathsTest*'`). Expected: FAIL, because the function is unresolved.
- [ ] **Step 3: Implement `bundledResource`.**
- [ ] **Step 4: Stage the script on macOS hosts.** In `desktopApp/build.gradle.kts`, on a Mac host only, add `desktopApp/packaging/macos/uninstall.sh` to the output of Compose's `prepareAppResources`, at its root.
  - `desktopApp/daemon/` will not work: it is `downloadShoesDaemon`'s output directory, and every download wipes it.
  - If `prepareAppResources` is a `Sync`/`Copy`, add the file with `from(...)` inside `tasks.matching { it.name == "prepareAppResources" }.configureEach`.
  - If it isn't, point `appResourcesRootDir` at a `build/kvnAppResources` directory. A `Sync` task fills it from `daemon/` plus `packaging/macos/` (into `macos/`) and depends on `:downloadShoesDaemon`.
  - Either way, `VerifyStagedDaemon` and the daemon version check must still pass.
- [ ] **Step 5: Verify the build.**
  Run: `./gradlew :desktopApp:createDistributable && ls desktopApp/build/compose/binaries/main/app/KVN.app/Contents/app/resources/ && codesign --verify --deep --strict desktopApp/build/compose/binaries/main/app/KVN.app`
  Expected: `shoesd` and `uninstall.sh` are both listed, and `codesign` prints nothing and exits 0.
- [ ] **Step 6: Run** `./gradlew :desktopApp:test`. Expected: PASS.
- [ ] **Step 7: Commit:** `feat(macos): ship uninstall.sh in the app's resources`.

### Task 3: `MacUninstaller`

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/Elevation.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/uninstall/MacUninstaller.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ElevationTest.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/uninstall/MacUninstallerTest.kt`

**Interfaces:**
- Consumes:
  - `DaemonPaths.bundledResource`, `UNINSTALL_SCRIPT` (Task 2);
  - `runProcess(List<String>): RunOutcome` and `RunOutcome` (existing, in `DaemonInstaller.kt` and `Elevation.kt`);
  - `OsascriptElevation.describe(outcome, DaemonAction.UNINSTALL)`.
- Produces:
  - `OsascriptElevation.commandFor(argv: List<String>): List<String>`. Each element is shell-quoted, the whole line is AppleScript-quoted, and the result is wrapped in `do shell script "…" with administrator privileges`. The existing `command(binary, action)` becomes `commandFor(listOf(binary, action.verb))`.
  - `data class UninstallChoice(val keepUserData: Boolean)` in `MacUninstaller.kt`.
  - The class:

    ```kotlin
    internal class MacUninstaller(
        script: () -> Path? = { DaemonPaths.bundledResource(UNINSTALL_SCRIPT) },
        helperInstalled: () -> Boolean = { macHelperInstalled(Paths.get("/")) },
        runner: (List<String>) -> RunOutcome = ::runProcess,
        trash: (File) -> Boolean = ::moveToTrash,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    )
    ```

    - `fun helperInstalled(): Boolean`
    - `suspend fun uninstall(choice: UninstallChoice): Result<Unit>`. It runs `--system` elevated only if the helper is installed, then `--user-data` unelevated (`listOf("/bin/sh", script, "--user-data")`) if `!choice.keepUserData`. It stops at the first failure.
    - `fun trashBundle(): Boolean`. It moves `appBundle(...)` to the Trash and returns false when there is no bundle or the move fails.
  - `internal fun macHelperInstalled(root: Path): Boolean` is true if either `Library/LaunchDaemons/com.shoesproxy.daemon.plist` or `Library/PrivilegedHelperTools/shoesd` exists under `root`.
  - `internal fun appBundle(resourcesDir: Path?): Path?` takes three parents of `…/KVN.app/Contents/app/resources` and returns the result only if its name ends in `.app`.
  - `internal fun moveToTrash(file: File): Boolean` wraps `Desktop.getDesktop().moveToTrash` in `runCatching`, and returns false when `Desktop.Action.MOVE_TO_TRASH` is unsupported.

- [ ] **Step 1: Write the failing tests.**
  - `ElevationTest.aScriptPathWithSpacesAndAQuoteIsQuotedForBothLayers`: for `commandFor(listOf("/bin/sh", "/Users/a/My Apps/KVN's.app/Contents/app/resources/uninstall.sh", "--system"))`, the last argument equals the AppleScript literal for `'/bin/sh' '/Users/a/My Apps/KVN'\''s.app/Contents/app/resources/uninstall.sh' '--system'`. Assert by unescaping the AppleScript layer and comparing it to the shell string. The existing `command(binary, UNINSTALL)` test still passes unchanged.
  - `MacUninstallerTest` uses a recording `runner`:
    - `withTheHelperInstalledItRunsTheSystemPartElevatedThenTheUserData`: two commands. The first starts with `osascript` and contains `--system`. The second is `["/bin/sh", <script>, "--user-data"]`.
    - `keepingUserDataRunsOnlyTheSystemPart`: one command.
    - `withNoHelperInstalledThereIsNoAdministratorPrompt`: no command starts with `osascript`.
    - `aCancelledPromptRemovesNothingAndSkipsUserData`: the runner returns `Exited(1, "User canceled. (-128)")`. Result is failure with message `Removal was cancelled.`, and only one command was run.
    - `aMissingScriptIsAFailureAndRunsNothing`.
    - `appBundleIsThreeLevelsUpOnlyForAnAppBundle`: `/Applications/KVN.app/Contents/app/resources` gives `/Applications/KVN.app`. `/opt/kvn/lib/app/resources` gives null. null gives null.
    - `macHelperInstalledSeesThePlistOrTheBinary`: temp root with neither, then only the plist, then only the binary.
    - `trashBundleReportsAFailedMove`: `trash = { false }` gives false.
- [ ] **Step 2: Run them** (`./gradlew :desktopApp:test --tests '*ElevationTest*' --tests '*MacUninstallerTest*'`). Expected: FAIL.
- [ ] **Step 3: Implement `commandFor`, `MacUninstaller` and the three helper functions.** Add a KDoc that records two things:
  - Running the bundled script as root carries the same trust as today's `shoesd install` from the bundle: the user authenticates at that moment.
  - The bundle is trashed while KVN is still running, and KVN exits straight after. `Desktop.moveToTrash` needs no permission prompt, where Finder via AppleScript would.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(macos): MacUninstaller runs uninstall.sh behind one administrator prompt`.

### Task 4: The tray's uninstall flow, macOS-only

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/{IndicatorState.kt,IndicatorController.kt,IndicatorHost.kt,UninstallPrompt.kt,TrayStrings.kt}`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstaller.kt`: delete `uninstall()`, which nothing calls any more. Keep `DaemonAction.UNINSTALL`, which `describe` still uses.
- Modify: `sharedUI/src/commonMain/composeResources/values{,-de,-nl,-ru}/strings.xml`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/{IndicatorControllerTest.kt,IndicatorStateTest.kt}`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstallerTest.kt`: remove the tests for the deleted `uninstall()`, if any.

**Interfaces:**
- Consumes: `MacUninstaller` and `UninstallChoice` (Task 3).
- Produces:
  - `indicatorStateFor(…, uninstallOffered: Boolean = false)`, renamed from `helperRemovable`.
  - `setUpIndicator(…, uninstaller: MacUninstaller? = null)`, where null means no entry.
  - `internal fun uninstallOfferedFor(osName: String, scriptPresent: Boolean): Boolean` is true only for `Mac*` with the script present.
  - The `IndicatorController` hooks become:

    ```kotlin
    var uninstallPrompt: (tunnelUp: Boolean, helperInstalled: Boolean) -> UninstallChoice?   // null = Cancel
    var performUninstall: suspend (UninstallChoice) -> Result<Unit>
    var uninstalled: () -> Unit                                   // trash the bundle, say how it went
    var uninstallFailed: (detail: String) -> Unit
    var helperInstalled: () -> Boolean = { false }
    ```

    The existing `removing` guard, the `stopAndConfirm` step, the re-read of the tunnel state and `exit()` after `uninstalled()` all stay as they are.
  - `UninstallPrompt.ask(strings, tunnelUp, helperInstalled): UninstallChoice?`. The dialog is a `JOptionPane` whose message is the body text plus a `JCheckBox(strings.keepData, true)`, with Cancel as the default button.
  - `UninstallPrompt.finished(strings, trashed: Boolean)`.
  - `UninstallStrings` fields become: `title`, `body`, `bodyNoHelper`, `disconnectFirst`, `keepData`, `confirm`, `cancel`, `done`, `trashManually`, `failed`.
- Exact English strings. Replace the existing values and remove `uninstall_body_connected`. Translate the `de`, `nl` and `ru` copies to the same meaning, keeping `…` and the product name.

  | key | text |
  |---|---|
  | `tray_uninstall` | Uninstall KVN… |
  | `uninstall_title` | Uninstall KVN |
  | `uninstall_body` | KVN and its system helper will be removed, and KVN will be moved to the Trash. Removing the helper needs administrator approval. |
  | `uninstall_body_no_helper` | KVN will be moved to the Trash. |
  | `uninstall_disconnect_first` | The VPN will be disconnected first. |
  | `uninstall_keep_data` | Keep my servers and settings |
  | `uninstall_confirm` | Uninstall |
  | `uninstall_done` | KVN was uninstalled. |
  | `uninstall_trash_manually` | KVN's system helper was removed, but KVN could not move itself to the Trash. Drag KVN to the Trash to finish. |
  | `uninstall_failed` | KVN could not be uninstalled. Nothing was moved to the Trash. |

  The dialog text is `disconnectFirst + " " + body` when a tunnel is up, and `bodyNoHelper` replaces `body` when no helper is installed.

- [ ] **Step 1: Update the tests first.** Rename the `removingTheHelper…` tests to `uninstalling…`, with the same assertions on the new hooks. Then add:
  - `cancelLeavesEverything`: the prompt returns null. Zero `performUninstall` calls, no exit.
  - `theKeepChoiceReachesTheUninstall`: the prompt returns `UninstallChoice(false)`. The recorded argument equals `UninstallChoice(false)`.
  - `thePromptIsToldWhetherTheHelperIsInstalled`: `helperInstalled = { true }`. The recorded prompt arguments are `(false, true)`.
  - `uninstalledIsCalledBeforeExit`: record the order of `uninstalled` and `exit` and assert `uninstalled` comes first.
  - `IndicatorStateTest.uninstallEntryIsOfferedOnlyWhenOffered`, renamed from today's `helperRemovable` test.
  - `uninstallOfferedForIsMacWithTheScriptOnly`: false for `("Linux", true)`, `("Windows 11", true)` and `("Mac OS X", false)`; true for `("Mac OS X", true)`.
- [ ] **Step 2: Run them** (`./gradlew :desktopApp:test --tests '*Indicator*'`). Expected: FAIL to compile.
- [ ] **Step 3: Implement the changes in the files above.** In `Main.kt`:
  - compute `uninstallOfferedFor(osName, DaemonPaths.bundledResource(UNINSTALL_SCRIPT) != null)` regardless of the engine;
  - build one `MacUninstaller` when it is true, and pass it to `setUpIndicator`.

  In `setUpIndicator`, wire the hooks:
  - `performUninstall = uninstaller::uninstall`
  - `helperInstalled = uninstaller::helperInstalled`
  - `uninstalled = { UninstallPrompt.finished(words.uninstall, uninstaller.trashBundle()) }`

  Trash first, then show the dialog. The Swing classes the dialog needs were already loaded by the confirmation.
- [ ] **Step 4: Run the tests.**
  Run: `./gradlew :desktopApp:test :sharedUI:build`
  Expected: PASS.
- [ ] **Step 5: Commit:** `feat(desktop): Uninstall KVN… on macOS; Windows and Linux leave removal to their package managers`.

### Task 5: Uninstall in the macOS menu bar

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Modify: `sharedUI/src/commonMain/composeResources/values{,-de,-nl,-ru}/strings.xml` (adds `menu_help` = `Help`)

**Interfaces:**
- Consumes: `IndicatorController.onAction(IndicatorAction.UNINSTALL)` and the `uninstallOffered` value from Task 4.

- [ ] **Step 1: Add the menu.** Inside the `Window { }`, when `uninstallOffered`, add a Compose `MenuBar { Menu(help) { Item(trayUninstall, onClick = { indicator.controller.onAction(IndicatorAction.UNINSTALL) }) } }`.
  - Load the labels with `stringResource`.
  - Use a "Help" menu, because the macOS application menu takes no custom items through any public JVM API. This is my call, recorded in the commit body.
  - The tray covers the hidden-window case.
- [ ] **Step 2: Verify by hand.**
  Run: `./gradlew :desktopApp:runDistributable`
  Expected: the menu bar shows Help → Uninstall KVN…, and choosing it opens the confirmation. Cancel it.
- [ ] **Step 3: Run the gate.**
  Run: `./gradlew :desktopApp:test :sharedUI:build ktlintCheck detekt`
  Expected: PASS.
- [ ] **Step 4: Commit:** `feat(macos): Uninstall KVN… in the Help menu`.

### Task 6: The dmg carries a readme and `uninstall.sh`

**Files:**
- Create: `desktopApp/packaging/macos/Read me first.txt`
- Create: `build-logic/src/main/kotlin/com/github/kvn/gradle/AddFilesToDmg.kt`
- Modify: `build-logic/src/main/kotlin/com/github/kvn/gradle/DesktopPackagingPlugin.kt`: register the task and finalize `packageDmg` and `packageReleaseDmg` with it, on macOS hosts only.
- Modify: `build-logic/src/main/kotlin/com/github/kvn/gradle/DesktopPackagingExtension.kt`: add `dmgExtraFiles: ConfigurableFileCollection`.
- Modify: `desktopApp/build.gradle.kts`: set `desktopPackaging.dmgExtraFiles` to the readme and the Task 1 script.
- Test: `build-logic/src/test/kotlin/com/github/kvn/gradle/AddFilesToDmgTest.kt`

**Interfaces:**
- Produces:
  - `abstract class AddFilesToDmg : DefaultTask` with `@get:Internal dmgDir: DirectoryProperty` (jpackage's `dmg/` output dir), `@get:InputFiles extraFiles: ConfigurableFileCollection` and `@Inject execOperations`. It returns quietly when the dir has no `.dmg`, as `FixDaemonExecuteBitInAppImage` does.
  - `internal fun addFilesToDmg(dmg: File, files: List<File>, exec: (List<String>) -> Unit)`. In order:
    1. `hdiutil convert <dmg> -format UDRW -o <tmp>.dmg`
    2. `hdiutil resize -size <current size + 2 MB> <tmp>.dmg`
    3. `hdiutil attach <tmp>.dmg -nobrowse -noverify -noautoopen -mountpoint <tmpdir>`
    4. copy each file to the mount root, keeping its name
    5. `hdiutil detach <tmpdir>`, in a `finally`
    6. `hdiutil convert <tmp>.dmg -format UDZO -o <dmg>` with `-ov`
  - The app inside the dmg is never touched, so its signature stands.
- The readme's exact text:

  ```
  KVN is not notarized by Apple, so the first time you open it macOS will
  refuse. To open it:

    1. Drag KVN to Applications, then open it once. macOS says it cannot be
       opened. Click Done.
    2. Open System Settings → Privacy & Security, scroll down, and click
       "Open Anyway" next to the message about KVN. Enter your password.
    3. Open KVN again and click "Open".

  Or, in Terminal:

    xattr -dr com.apple.quarantine /Applications/KVN.app

  KVN installs a system helper the first time it runs, which asks for your
  password. To remove KVN and its helper, choose Uninstall KVN… from the
  KVN menu-bar icon or the Help menu. If you already deleted KVN, run:

    sudo sh /Volumes/KVN/uninstall.sh
  ```

  Check the volume name against the dmg Compose produces, and fix the last line if it differs.

- [ ] **Step 1: Write the failing test** `addFilesToDmgPutsEachFileAtTheVolumeRootAndKeepsTheRest`.
  - Use `assumeTrue(osName.startsWith("Mac"))`.
  - Build a source dmg with `hdiutil create -srcfolder <dir with a.txt> -format UDZO`.
  - Call `addFilesToDmg` with `b.txt`, a file named `Read me first.txt` (it has spaces), and a real `exec`.
  - Attach the result read-only and assert `a.txt`, `b.txt` and `Read me first.txt` are all there with their content. Detach in `finally`.
- [ ] **Step 2: Run it** (`./gradlew -p build-logic test --tests '*AddFilesToDmgTest*'`). Expected: FAIL.
- [ ] **Step 3: Implement the task and wire it into the plugin.**
- [ ] **Step 4: Run the tests.**
  Run: `./gradlew -p build-logic test`
  Expected: PASS.
- [ ] **Step 5: Verify the dmg.**
  Run: `./gradlew :desktopApp:packageDmg`, then `hdiutil attach` the dmg from `desktopApp/build/compose/binaries/main/dmg/`, run `ls` on the volume, run `codesign --verify --deep --strict` on the `KVN.app` inside it, and detach.
  Expected: `KVN.app`, `Applications`, `Read me first.txt` and `uninstall.sh` are listed, and `codesign` exits 0.
- [ ] **Step 6: Run the gate.**
  Run: `./gradlew -p build-logic ktlintCheck detekt`
  Expected: PASS.
- [ ] **Step 7: Commit:** `feat(macos): the dmg carries a Gatekeeper readme and uninstall.sh`.

### Task 7: Documentation

**Files:**
- Modify: `docs/architecture/desktop.md`. Add a `### The macOS dmg` section under "Packaging", modelled on "The Windows installer". It covers:
  - what the dmg holds;
  - Uninstall KVN… with its order (system part, user data, trash, dialog);
  - the script's three modes;
  - why the revert record is kept;
  - why nothing is added inside a finished `KVN.app`;
  - the KSafe caveat: `~/.eu_anifantakis_ksafe` and its Keychain item are KSafe's defaults, not KVN-specific. Any other JVM app using KSafe's defaults shares them, and unticking "keep" removes theirs too. (*Superseded after review: KVN now has its own store and Keychain item and the uninstall no longer touches the shared ones; desktop.md documents that instead.*)
- Modify: `docs/build.md`. Add the readme's two ways past Gatekeeper and the `sudo sh …/uninstall.sh` line to the release steps. In "Moving from 1.0.0", replace "drag KVN to the Trash" with "Uninstall KVN…".
- Modify: `ROADMAP.md`. Under "Desktop app", tick "Install through the app's own dialog … on macOS" only after Task 8 observes it, and add lines for the uninstall and the dmg readme. In the platform table, add "dmg, unsigned; removal through Uninstall KVN…" to macOS.

- [ ] **Step 1: Write the three changes.**
- [ ] **Step 2: Commit:** `docs(macos): the dmg, the uninstall, and what they leave`.

### Task 8: The macOS live run (needs the owner at the Mac)

**Files:**
- Create: `docs/superpowers/plans/notes/2026-11-XX-macos-distribution-run.md`, dated the day of the run, with the same shape as `2026-10-25-windows-daemon-live-run.md`: Host, a table per check, Verdict, defects.

- [ ] **Step 1: Write the checklist into the notes file, then hand it to the owner.** Every check has a command and the expected observation:
  1. **Fresh install.**
     - Download the dmg the way a tester would (a browser download, so it is quarantined).
     - Expected: the readme's Open Anyway path works on macOS 27, and so does the `xattr` line.
     - First launch offers the helper install and the admin prompt. `launchctl print system/com.shoesproxy.daemon` shows the job running.
  2. **Crash recovery.**
     - Connect, then run `sudo kill -9 $(pgrep -x shoesd)`.
     - Expected: launchd restarts the job (`launchctl print` shows a new pid), the routes and DNS are reverted or the session is recovered, and the app recovers or reports it. Record which of these happened.
  3. **Adoption.**
     - With the tunnel up, quit KVN and choose "keep the tunnel", then relaunch.
     - Expected: Connected, with the adopted notification.
  4. **The tray.**
     - Expected: the icon is visible; Open, Connect, Disconnect and Quit work; a notification appears on every state change; Close hides the window; Quit over a live tunnel asks.
  5. **Uninstall KVN… with "keep" ticked, from the Help menu, while connected.**
     - Expected: one admin prompt. Afterwards none of the system paths from Global Constraints exist, `KVN.app` is in the Trash, and `~/Library/Application Support/KVN` remains.
     - Routes and DNS are as before: compare `netstat -rn` and `scutil --dns` against the output captured before connecting.
  6. **Reinstall, then Uninstall KVN… from the tray with "keep" unticked.**
     - Expected: every per-user path is gone, and the Keychain item is gone (`security find-generic-password -s eu.anifantakis.ksafe.shared` fails). (*Superseded after review: the item checked is `eu.anifantakis.ksafe.kvn` / `kvn:__ksafe_master__`; the shared item must still exist.*)
  7. **Reinstall, drag `KVN.app` to the Trash, then run `sudo sh /Volumes/KVN/uninstall.sh`.**
     - Expected: the daemon is removed; answering `y` removes the data, and answering `N` keeps it.
  8. **Uninstall from the mounted dmg** (KVN run straight from `/Volumes/KVN`).
     - Expected: the helper is removed and the "drag KVN to the Trash" dialog appears.
- [ ] **Step 2: Record the results, fix the defects.**
  - Write the owner's results into the notes file.
  - Fix each defect in KVN in its own commit, each with a test where a test can reach it.
  - Write up shoes defects in `docs/shoes-upstream-issues.md`.
  - Tick the ROADMAP items that were observed.
- [ ] **Step 3: Commit:** `docs(macos): the distribution and uninstall live run`.
