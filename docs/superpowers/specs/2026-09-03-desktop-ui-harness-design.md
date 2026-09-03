# Desktop UI harness — design

**Date:** 2026-09-03
**Status:** approved in brainstorm, pending spec review

## Goal

Bring the parked `desktopApp` back into the build so the shared Compose UI
runs in a resizable JVM window with hot reload, against a **simulated**
tunnel. No real engine. The point is fast UI iteration and a second, cheap
place to run the Compose UI tests.

The second goal is to leave a base for the real desktop engine: everything a
future shoes wiring needs that is *not* the engine itself — config
generation, the config directory, the log file, the state mapping — is
built for real now, behind one small engine interface with one simulated
implementation. Replacing the simulation later means adding a class, not
reworking the controller.

## What the engine will look like on desktop (context, not scope)

From shoes' `CONFIG.md` and `ROADMAP.md` at 0.2.20:

| OS | Engine shape | Privilege | Who does routes and DNS |
|---|---|---|---|
| Linux | `shoes` subprocess, `device_name:` TUN | root or `CAP_NET_ADMIN` | the host app |
| Windows 11 | `shoes.exe` subprocess, wintun adapter, `wintun.dll` beside it | Administrator | the host app |
| macOS | Network Extension system extension over the `ShoesTunnel` package (macOS XCFramework slice exists, never run) | Developer ID, DMG | the extension |

shoes never touches routes or DNS on desktop. The subprocess-behind-a-system-
proxy idea for macOS is declined both by shoes and by KVN's own rule against
local proxy listeners. None of this is built here; the interface below is
shaped so that either a subprocess or an extension bridge can sit behind it.

## Decisions

- **Mirror Android.** `shared` and `sharedUI` gain a `jvm("desktop")` target
  holding only the platform actuals. The controller, engine interface and
  simulation live in `desktopApp`, as `AndroidVpnController` lives in
  `androidApp`. The libraries do not know there is no engine.
- **Scripted lifecycle, no dev panel.** Connecting → Connected after a delay,
  counters ticking, Disconnected on stop. Forcing errors from the UI is out
  of scope.
- **Real pipeline up to the engine.** The controller parses the share link,
  generates the YAML and writes the config files exactly as iOS does. Only
  "start an engine on these files" is simulated.
- **Real persistence.** KSafe's JVM variant is software-backed AES; the
  desktop app uses `KSafeConfigStore` unchanged, so saved servers survive a
  restart.
- **Real log file.** A `LogFileStore` under the desktop config directory,
  fed by the controller, so the Logs screen has content to render, tail and
  clear.

## 1. Build wiring

- `settings.gradle.kts`: uncomment `include(":desktopApp")`.
- `shared/build.gradle.kts`: uncomment `jvm("desktop")`.
- `sharedUI/build.gradle.kts`: add `jvm("desktop")`; a `desktopMain` source
  set with `ktor-client-okhttp` (already in the catalog) and
  `kotlinx-coroutines-swing`. The Apple-only linker block is already
  filtered by target family and needs no change.
- `desktopApp/build.gradle.kts`: `mainClass = "com.github.kvn.desktopApp.MainKt"`
  (the file is in that package; the current `MainKt` is wrong). Remove the
  `appResourcesRootDir` line and delete `desktopApp/resources/shoes`
  (shoes 0.2.8, untracked, 12 MB). Nothing is bundled until there is an
  engine to bundle. Keep the Compose Hot Reload plugin; `:desktopApp:hotRun`
  is the iteration loop.
- `CLAUDE.md`: the "Desktop is parked" note in Build Commands and the
  platform table row change to describe the harness.

## 2. Platform actuals — `sharedUI/src/desktopMain`

| expect | desktop actual |
|---|---|
| `appVersionName()` | `Package.implementationVersion` of the app class, else the existing unknown marker |
| `platformName()` | `"${os.name} ${os.version}"` from system properties, remembered |
| `rememberQrScanner()` | `null` — the UI already hides the scan affordance |
| `Clipboard.readPlainText()` | `getClipEntry()?.asAwtTransferable`, `DataFlavor.stringFlavor` |
| `Clipboard.writePlainText()` | `setClipEntry(ClipEntry(StringSelection(text)))` |

## 3. Engine seam — `desktopApp/.../vpn`

### `DesktopPaths`

Resolves the per-user config directory and creates it:
`~/Library/Application Support/KVN` on macOS, `%APPDATA%\KVN` on Windows,
`$XDG_CONFIG_HOME/kvn` (default `~/.config/kvn`) elsewhere. Exposes
`configYaml`, `dnsServers` and `logDir` as `kotlinx.io` paths. This is the
desktop analogue of the iOS App Group container; the file names match
(`config.yaml`, `dns-servers.txt`, `shoes.log`).

### `DesktopEngine`

```kotlin
interface DesktopEngine {
    /**
     * Starts the engine on the files at [paths] and returns once it has
     * accepted the request. Events arrive on [events] until [stop] or an
     * unrequested exit.
     */
    suspend fun start(paths: DesktopPaths)

    /** Stops the engine. Idempotent; returns once the engine is down. */
    suspend fun stop()

    val events: Flow<EngineEvent>
}

sealed interface EngineEvent {
    data object Running : EngineEvent
    data class Traffic(val uploadBytes: Long, val downloadBytes: Long) : EngineEvent
    /** Ended without [DesktopEngine.stop]; [reason] is the engine's message or null. */
    data class Died(val reason: String?) : EngineEvent
}
```

Why this shape and not the FFI's: a subprocess reports readiness by its log
line and death by its exit code, an extension by `NEVPNStatus` and
`tunnel-error.txt`. Both reduce to these three events. `Running` exists
because shoes' own roadmap notes its control API has no Starting state and
a GUI that shows Connected at `start()` is lying; the simulation emits it
after a delay precisely so the UI is exercised on that gap.

### `SimulatedEngine : DesktopEngine`

`start` launches a script on the caller's scope: 1.5 s, then `Running`,
then `Traffic` once a second with cumulative counters advanced by a jittered
rate (roughly 40–400 KiB/s down, a tenth of that up). `stop` cancels the
script. It never emits `Died`; nothing forces it.

### `DesktopVpnController(engine, paths, log) : VpnController`

`start(shareLink, dns)`:

1. `Connecting`.
2. `parseShareLink`, `requirePortHoppingHasLiteralIp` (desktop, like iOS,
   does not resolve up front), `ShoesConfigGenerator.generate(config,
   tunFd = 0, dns)`. Any exception → `Error(message)`, as on iOS.
3. Write `config.yaml` and `dns-servers.txt` (`dns.advertisedIps()`) to
   `paths`, atomically via temp-and-rename.
4. Append a log line, call `engine.start(paths)`.

Event mapping: `Running` → `Connected()`; `Traffic` → `Connected(up, down)`
while Connected; `Died` → `Error(reason ?: generic)` unless the state is
already Disconnecting or Disconnected, mirroring `checkForError` on iOS.

`stop()`: `Disconnecting`, `engine.stop()`, `Disconnected`, log line.
Idempotent. `warnings` never emits.

The `device_fd: 0` line in the generated YAML is wrong for a desktop
subprocess, which wants `device_name:` and `address:`. That is a change to
`ShoesConfigGenerator` (a `TunDevice` sealed parameter) and belongs to the
engine milestone, not this one; the controller passes 0 today and the
comment says so.

### `DesktopDiagnosticsLog(store: LogFileStore) : DiagnosticsLog`

`tail` and `clear` delegate to the store. `share` opens the log directory
with `Desktop.getDesktop().open(dir)` when the AWT desktop is supported,
else no-op. The controller appends its lines through the same store.

## 4. `Main.kt`

Builds `DesktopPaths`, `LogFileStore(paths.logDir)`, `KSafeConfigStore(KSafe())`,
`DesktopVpnController(SimulatedEngine(), paths, store)` and calls `App(...)`.
Window 800 × 600 dp, minimum 350 × 600, titled KVN. `onThemeChanged` is a
no-op; there is no system bar to tint.

## 5. Testing

- `DesktopVpnControllerTest` with a fake `DesktopEngine` and
  `runTest`: start writes both files with the expected content and reaches
  Connected on `Running`; `Traffic` updates the counters; `Died` while
  Connected becomes `Error`; `Died` after `stop()` stays Disconnected; a
  malformed link goes straight to `Error` without touching the engine.
- `SimulatedEngineTest`: emits `Running` after the delay under virtual time,
  counters are monotonic, `stop` ends the flow.
- `DesktopPathsTest`: directory per OS name, files named as the iOS
  channel table.
- The Compose UI tests (`ComposeTest`, `FormSectionTest`) currently run only
  on the iOS simulator because the Android host JVM has no renderer. Narrow
  the exclusion in `sharedUI/build.gradle.kts` to the Android host test
  task so they also run on `desktopTest` under Skiko.
- Manual: `:desktopApp:run` opens the window; add a server, connect, watch
  the read-out tick, disconnect; restart and the server is still there;
  resize across 600 dp and the layout flips between node bar and two-pane;
  Settings → Logs shows the controller's lines and Clear empties them.
- Gate: `./gradlew ktlintCheck detekt :sharedUI:desktopTest :desktopApp:test`.

## Out of scope

Any real tunnel on any OS. Routes and DNS configuration. Privilege
elevation. Packaging, signing, notarization. Tray icon. A dev panel for
forcing states. `TunDevice` in the config generator.

## Follow-ups this enables

1. Linux/Windows: `ShoesProcessEngine : DesktopEngine` over `ProcessBuilder`
   with the release binary, plus route/DNS setup and elevation.
2. macOS: a `ShoesExtensionEngine` bridging to a Swift host over JNI or a
   helper process; the extension itself is the `ShoesTunnel` package.
3. `ShoesConfigGenerator` grows `TunDevice.Fd(int)` / `TunDevice.Named(name, address, netmask)`.
