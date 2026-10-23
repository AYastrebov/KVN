# Desktop Status Indicator Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A tray icon that shows the VPN's state on Linux, macOS and Windows, with Open / Connect / Disconnect / Quit, notifications on every state change, close-to-tray, and a quit that knows the tunnel outlives the app.

**Architecture:** One pure `IndicatorState` computed from `VpnState`; two renderers of it — a StatusNotifierItem + dbusmenu pair over the session bus on Linux, Compose's `Tray()` elsewhere — chosen by capability, never by OS name. Notifications through `org.freedesktop.Notifications` on Linux and `TrayState` elsewhere. `IndicatorController` in `desktopApp` ties the controller's state flow to the indicator, the notifier and the window.

**Tech Stack:** Kotlin/JVM 17, Compose Multiplatform 1.12.2 (`Tray`, `isTraySupported`, `Window(visible)`), dbus-java 5.1.1 with the native-unixsocket transport, kotlinx-coroutines, kotlin.test.

**Spec:** `docs/superpowers/specs/2026-10-24-desktop-status-indicator-design.md`

## Global Constraints

- Package `com.github.kvn.desktopApp.tray` for everything new in `desktopApp`; `com.github.kvn` in `sharedUI`.
- Versions in `gradle/libs.versions.toml` only. The three new artifacts (spec, "Dependencies") were approved in chat on 2026-10-24; nothing else is added.
- `selectEngine` stays the only OS-name branch. The indicator is chosen by `selectIndicatorKind(sniWatcherPresent, awtTraySupported)`.
- Every user-visible string is a `Res.string` with entries in `values/`, `values-de/`, `values-nl/`, `values-ru/`. Compose resources render `\'` literally — plain apostrophes.
- JVM target 17. Gate: `./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt`, on a JDK 17 `JAVA_HOME` (detekt rejects the JDK 25 daemon). Never `--no-verify`.
- **Never run `ktlintFormat`, even per module** — on 2026-10-23 `:shared:ktlintFormat` rewrote seven untouched files. Fix style by hand.
- detekt thresholds that bite: `TooManyFunctions` 11 per file/class, `LongMethod` 60, `ReturnCount`, `NestedBlockDepth` 4, `TooGenericExceptionCaught`. `MagicNumber` is off in tests.
- Backtick test names: no commas.
- `desktopApp` tests that need a D-Bus daemon skip with `assumeTrue` when `dbus-daemon` is not on `PATH`.
- Nothing here opens a listener. The D-Bus objects are exported on the session bus, which is a client connection to the user's existing bus, not a socket of ours.

---

### Task 1: Dependencies, public resources, strings

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `desktopApp/build.gradle.kts`
- Modify: `sharedUI/build.gradle.kts`
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml`, `values-de/strings.xml`, `values-nl/strings.xml`, `values-ru/strings.xml`

**Interfaces:**
- Produces: `libs.dbus.java.core`, `libs.dbus.java.transport.native.unixsocket`, `libs.slf4j.nop`; a public `kvn.sharedui.generated.resources.Res` (today generated as `internal object Res` in that package — measured in `sharedUI/build/generated/compose/resourceGenerator`); the strings below.

- [ ] **Step 1: Catalog entries**

In `[versions]`: `dbusJava = "5.1.1"`, `slf4j = "2.0.17"` (the current stable 2.0.x on 2026-10-24; `2.1.0-alpha1` exists and is not to be taken). In `[libraries]`:

```toml
dbus-java-core = { module = "com.github.hypfvieh:dbus-java-core", version.ref = "dbusJava" }
dbus-java-transport-native-unixsocket = { module = "com.github.hypfvieh:dbus-java-transport-native-unixsocket", version.ref = "dbusJava" }
slf4j-nop = { module = "org.slf4j:slf4j-nop", version.ref = "slf4j" }
```

- [ ] **Step 2: desktopApp dependencies**

In `desktopApp/build.gradle.kts`, after the Netty transport lines, with a comment in the same voice as theirs: all three unconditional; the D-Bus code is inert where no session bus is reachable; `slf4j-nop` because dbus-java logs through slf4j-api and the project logs through Kermit.

```kotlin
    implementation(libs.dbus.java.core)
    implementation(libs.dbus.java.transport.native.unixsocket)
    runtimeOnly(libs.slf4j.nop)
```

- [ ] **Step 3: Make `Res` public**

`sharedUI/build.gradle.kts` has no `compose.resources {}` block yet. Add one:

```kotlin
compose.resources {
    // desktopApp reads tray and notification strings from the same four
    // locales; without this the generated class is internal to sharedUI.
    publicResClass = true
}
```

After any sharedUI compile, `Res.kt` under `sharedUI/build/generated/compose/resourceGenerator` must read `public object Res`; later tasks import `kvn.sharedui.generated.resources.Res`.

- [ ] **Step 4: Strings, four locales**

Keys (English; translate the other three — German, Dutch, Russian — in the voice of the existing entries):

| key | en |
|---|---|
| `tray_open` | Open KVN |
| `tray_connect` | Connect |
| `tray_disconnect` | Disconnect |
| `tray_quit` | Quit |
| `tray_tooltip_disconnected` | KVN — not connected |
| `tray_tooltip_connecting` | KVN — connecting to %1$s |
| `tray_tooltip_connected` | KVN — connected to %1$s |
| `tray_tooltip_error` | KVN — error |
| `notify_connected_title` | Connected |
| `notify_connected_body` | Traffic now goes through %1$s. |
| `notify_disconnected_title` | Disconnected |
| `notify_disconnected_body` | Traffic goes out directly again. |
| `notify_error_title` | VPN error |
| `notify_adopted_title` | Already connected |
| `notify_adopted_body` | A session through %1$s was running before KVN opened. |
| `quit_title` | Quit KVN |
| `quit_body_connected` | The VPN is connected. The tunnel is run by the system helper and stays up if KVN quits without disconnecting — with no icon left to show it. |
| `quit_disconnect_and_quit` | Disconnect and quit |
| `quit_keep_tunnel` | Quit, keep the tunnel |
| `quit_cancel` | Cancel |

`notify_error_title`'s body is the engine's reason text, untranslated.

- [ ] **Step 5: Verify**

`./gradlew :sharedUI:build :desktopApp:compileKotlin` passes. Commit: `build(desktop): dbus-java and public string resources for the status indicator`.

---

### Task 2: `ConfigSnapshot.dnsChoice()` in sharedUI

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/viewmodel/SavedConfig.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/viewmodel/VpnViewModel.kt:94-102`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/viewmodel/SavedConfigTest.kt` (exists; add cases)

**Interfaces:**
- Produces: `fun ConfigSnapshot.dnsChoice(): DnsChoice` and `fun ConfigSnapshot.selectedConfig(): SavedConfig?`.

- [ ] **Step 1: Failing tests**

Three cases in `SavedConfigTest`: a preset name maps to `DnsChoice.Preset(provider)`; `"Custom"` with valid JSON maps to the decoded `Custom`; `"Custom"` with null JSON and an unknown name both map to `DnsChoice.Default`. One case for `selectedConfig()`: the id match, else the first config, else null.

- [ ] **Step 2: Implement** by moving the `when` from `VpnViewModel.init` verbatim into the extension, and make the view model call it. `selectedConfig()` mirrors line 92–93.

- [ ] **Step 3: Verify** `./gradlew :sharedUI:desktopTest :sharedUI:build` (iOS targets compile — this is common code). Commit: `refactor(ui): ConfigSnapshot.dnsChoice() so the tray and the view model decode DNS the same way`.

---

### Task 3: The pure model

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/IndicatorState.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/Announcement.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/IndicatorKind.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/IndicatorStateTest.kt`, `AnnouncementTest.kt`, `IndicatorKindTest.kt`

**Interfaces:**
- Produces:

```kotlin
enum class IndicatorIcon { IDLE, CONNECTING, CONNECTED, ERROR }
enum class SniStatus { Passive, Active, NeedsAttention }
enum class IndicatorAction { OPEN, CONNECT, DISCONNECT, QUIT }
data class MenuEntry(val id: Int, val label: String, val enabled: Boolean, val action: IndicatorAction?)  // action null = separator
data class IndicatorState(val icon: IndicatorIcon, val tooltip: String, val status: SniStatus, val menu: List<MenuEntry>)
/** Labels resolved by the caller (Res.string is suspend); keeps this pure. */
data class IndicatorStrings(val open: String, val connect: String, val disconnect: String, val quit: String,
                            val tooltipDisconnected: String, val tooltipConnecting: (String) -> String,
                            val tooltipConnected: (String) -> String, val tooltipError: String)
fun indicatorStateFor(state: VpnState, serverLabel: String?, strings: IndicatorStrings): IndicatorState

data class Announcement(val title: String, val body: String)
data class AnnouncementStrings(...)   // the notify_* keys, same shape as IndicatorStrings
fun announcementFor(previous: VpnState?, current: VpnState, serverLabel: String?, strings: AnnouncementStrings): Announcement?

enum class IndicatorKind { SNI, AWT, NONE }
fun selectIndicatorKind(sniWatcherPresent: Boolean, awtTraySupported: Boolean): IndicatorKind
```

- [ ] **Step 1: Failing tests.** `indicatorStateFor`: Disconnected → IDLE, **Active** (never Passive — Plasma hides Passive items in its overflow; see the spec), menu Open / Connect(enabled) / Disconnect(disabled) / separator / Quit; Connecting → CONNECTING, Active, Connect disabled, Disconnect enabled; Connected → CONNECTED, Active; Error → ERROR, NeedsAttention, Connect enabled; no state yields Passive; menu ids are stable across states (dbusmenu clients cache by id); tooltip uses the label when given and the disconnected text when `serverLabel` is null. `announcementFor`: Connecting→Connected gives the connected text with the label; Connected→Connected (counters) gives null; Disconnecting→Disconnected gives disconnected; any→Error gives the error title with `reason` as body; `previous == null && current is Connected` gives the adopted text; Disconnected→Connecting gives null. `selectIndicatorKind`: (true, *) → SNI; (false, true) → AWT; (false, false) → NONE.

- [ ] **Step 2: Implement.** Menu ids: 1 open, 2 connect, 3 disconnect, 4 separator, 5 quit. dbusmenu's root is id 0 and must not be reused.

- [ ] **Step 3: Verify** `./gradlew :desktopApp:test`. Commit: `feat(desktop): the status indicator's state, announcements and selection as pure values`.

---

### Task 4: Icons

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/TrayIcons.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/TrayIconsTest.kt`

**Interfaces:**
- Produces: `object TrayIcons { fun painter(icon: IndicatorIcon): Painter; fun argb(icon: IndicatorIcon, size: Int): ByteArray }`.

- [ ] **Step 1: Failing tests.** `argb` returns `size * size * 4` bytes; the four kinds at 22 px differ pairwise; the centre pixel of CONNECTED is opaque and of IDLE is transparent (outline); byte order is ARGB big-endian — assert the alpha byte of an opaque pixel is at offset 0 of its 4-byte group.

- [ ] **Step 2: Implement.** A shield outline for IDLE; the outline plus a centred dot for CONNECTING; a filled shield with a check for CONNECTED; a filled shield with an exclamation mark for ERROR. Fill colour `Color(0xFF8A8A8E)` — a mid grey that reads on light and dark menu bars (spec: macOS has no template images through AWT); glyphs in `Color.White`. Rasterise with `ImageBitmap(size, size)`, `Canvas(bitmap)`, `CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(size, size)) { with(painter) { draw(size) } }`, then `bitmap.toPixelMap()` and pack ARGB per pixel, big-endian, as the SNI spec requires.

- [ ] **Step 3: Verify.** Commit: `feat(desktop): four tray icons drawn in code and rasterised for SNI`.

---

### Task 5: The session bus and notifications

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/SessionBus.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/Notifier.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/DbusNotifier.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/PrivateBus.kt` (test helper), `DbusNotifierTest.kt`

**Interfaces:**
- Produces:

```kotlin
/** One connection to the user's session bus, or null when there is none to reach. */
class SessionBus private constructor(val connection: DBusConnection) : AutoCloseable {
    fun hasOwner(name: String): Boolean
    fun onNameOwnerChanged(name: String, handler: (newOwner: String?) -> Unit): AutoCloseable
    companion object {
        /** Null on a host without DBUS_SESSION_BUS_ADDRESS or a reachable bus — macOS, Windows, a bare TTY. Never throws. */
        fun connectOrNull(): SessionBus?
        fun forAddress(address: String): SessionBus   // tests
    }
}
interface Notifier { fun notify(announcement: Announcement) }
object NoNotifier : Notifier
class DbusNotifier(private val bus: SessionBus, private val desktopEntry: String = "kvn-KVN") : Notifier
```

- [ ] **Step 1: The test helper.** `PrivateBus` starts `dbus-daemon --session --nofork --print-address` with `ProcessBuilder`, reads the first line as the address, and kills the process in `close()`. Its `assumeAvailable()` calls `assumeTrue(which("dbus-daemon") != null)`.

- [ ] **Step 2: Failing test.** On a private bus, export a fake `org.freedesktop.Notifications` at `/org/freedesktop/Notifications` (dbus-java interface with `Notify(...)` returning a `UInt32`) that records its arguments; `DbusNotifier(bus).notify(Announcement("t", "b"))`; assert app name `KVN`, summary `t`, body `b`, hints contain `desktop-entry = kvn-KVN`, expire `-1`.

- [ ] **Step 3: Implement.** `connectOrNull` reads `DBUS_SESSION_BUS_ADDRESS`; absent → null; present → `DBusConnectionBuilder.forSessionBus().build()` inside `runCatching`, logged at info on failure. `hasOwner` is `DBus.NameHasOwner`. `DbusNotifier` calls `Notify` through `connection.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Notifications::class.java)`; a failure is logged at warn and swallowed — a notification must never take the app down.

- [ ] **Step 4: Verify.** `./gradlew :desktopApp:test`. Commit: `feat(desktop): session-bus connection and org.freedesktop.Notifications`.

---

### Task 6: dbusmenu

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/DbusMenu.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/DbusMenuTest.kt`

**Interfaces:**
- Produces: `class DbusMenu(private val onAction: (IndicatorAction) -> Unit) : com.canonical.dbusmenu (a dbus-java interface declared in this file), Properties { fun update(entries: List<MenuEntry>); val path = "/MenuBar" }`.

- [ ] **Step 1: Failing test.** On a private bus: export `DbusMenu`, call `GetLayout(0, -1, [])` from a second connection and assert revision 1, root id 0, children ids `[1,2,3,4,5]`, labels, `enabled` flags, `type = "separator"` for id 4; `update(...)` with Disconnect enabled bumps the revision and emits both `LayoutUpdated` and `ItemsPropertiesUpdated` (libdbusmenu-qt on Plasma listens to the second for `enabled` changes); `GetGroupProperties([2,3], ["enabled"])` returns the current flags; `Event(2, "clicked", Variant(""), 0)` invokes `onAction(CONNECT)`; `AboutToShow(0)` returns false; `GetAll("com.canonical.dbusmenu")` returns `Version = 3u`, `Status = "normal"`, `TextDirection = "ltr"`, `IconThemePath = []`.

- [ ] **Step 2: Implement.** Layout struct per the dbusmenu spec: `(ia{sv}av)`. Properties per item: `label`, `enabled`, `visible`, `type` (`"separator"` only). Keep only `clicked` events; ignore the rest. `Properties.Get/GetAll/Set` implemented explicitly — dbus-java's annotation-based properties are what risk 2 of the spec is about.

- [ ] **Step 3: Verify.** Commit: `feat(desktop): com.canonical.dbusmenu for the tray menu`.

---

### Task 7: StatusNotifierItem

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/StatusIndicator.kt` (the interface)
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/SniStatusIndicator.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/SniStatusIndicatorTest.kt`

**Interfaces:**
- Produces:

```kotlin
interface StatusIndicator : AutoCloseable { fun update(state: IndicatorState) }
class SniStatusIndicator(bus: SessionBus, onAction: (IndicatorAction) -> Unit) : StatusIndicator
```

- [ ] **Step 1: Failing test.** On a private bus with a fake `org.kde.StatusNotifierWatcher` exported at `/StatusNotifierWatcher` that records `RegisterStatusNotifierItem` arguments: construct the indicator; assert the watcher received a bus name of the form `org.kde.StatusNotifierItem-<pid>-1`; `GetAll("org.kde.StatusNotifierItem")` on that name at `/StatusNotifierItem` returns `Category = "ApplicationStatus"`, `Id = "kvn"`, `Title = "KVN"`, `Status = "Passive"`, `Menu = /MenuBar`, `ItemIsMenu = true`, `IconPixmap` with four entries of sizes 22, 24, 32, 48 whose byte arrays have length `w*h*4`; `update(connectedState)` emits `NewIcon`, `NewStatus("Active")`, `NewToolTip` and changes `Status`; `ItemIsMenu` is true and `Activate(0, 0)` still invokes `onAction(OPEN)`; `ToolTip` is `("", [], tooltip, "")`; releasing the fake watcher's name and re-acquiring it causes a second `RegisterStatusNotifierItem` within two seconds.

- [ ] **Step 2: Implement.** Own the name, export item and `DbusMenu`, register, subscribe to `NameOwnerChanged` for the watcher and re-register on a new owner. `ToolTip` is `(sa(iiay)ss)`: icon name `""`, pixmap `[]`, title = tooltip, description `""`. Explicit `Properties` as in Task 6. `close()` releases the name and disconnects.

- [ ] **Step 3: Verify.** Commit: `feat(desktop): StatusNotifierItem over the session bus`.

---

### Task 8: The AWT path

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/AwtTrayIndicator.kt`

**Interfaces:**
- Produces: `@Composable fun ApplicationScope.AwtTrayIndicator(state: IndicatorState, onAction: (IndicatorAction) -> Unit, trayState: TrayState)` and `class TrayNotifier(private val trayState: TrayState) : Notifier`.

- [ ] **Step 1: Implement.** `Tray(state = trayState, icon = TrayIcons.painter(state.icon), tooltip = state.tooltip, onAction = { onAction(OPEN) }, menu = { state.menu.forEach { entry -> if (entry.action == null) Separator() else Item(entry.label, enabled = entry.enabled) { onAction(entry.action) } } })`. `TrayNotifier.notify` → `trayState.sendNotification(Notification(title, body, Notification.Type.Info))`.

No unit test: `Tray()` needs a real AWT tray. Covered by the manual list in Task 11.

- [ ] **Step 2: Verify** it compiles. Commit: `feat(desktop): the Compose tray as the second renderer`.

---

### Task 9: IndicatorController and the window

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/IndicatorController.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/tray/QuitPrompt.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/tray/IndicatorControllerTest.kt`

**Interfaces:**
- Produces:

```kotlin
class IndicatorController(
    private val vpn: VpnController,            // the sharedUI interface, so a fake works
    private val configStore: ConfigStore,
    private val notifier: Notifier,
    private val kind: IndicatorKind,           // NONE means close exits instead of hiding
    private val strings: IndicatorStrings,     // loaded once in Main with runBlocking { getString(...) }
    private val announcements: AnnouncementStrings,
    private val scope: CoroutineScope,
) {
    val state: StateFlow<IndicatorState>       // both renderers collect this
    val windowVisible: MutableStateFlow<Boolean>
    fun onAction(action: IndicatorAction)
    fun onCloseRequest()                        // hide if an indicator is live, else quit
    var quitPrompt: (IndicatorState) -> QuitChoice   // injected; QuitPrompt.ask on AWT in production
    var exit: () -> Unit                         // exitApplication in production
}
enum class QuitChoice { DISCONNECT_AND_QUIT, KEEP_TUNNEL, CANCEL }
```

- [ ] **Step 1: Failing tests** with a fake `VpnController` (a `MutableStateFlow<VpnState>` plus recorded calls), an in-memory `ConfigStore`, a recording `Notifier`, `UnconfinedTestDispatcher`: state follows the flow; `serverLabel` comes from the snapshot's selected config when the state turns Connecting; CONNECT loads the snapshot and calls `start(selected.shareLink, snapshot.dnsChoice())`; CONNECT with no configs calls nothing and opens the window; DISCONNECT calls `stop()`; OPEN sets `windowVisible`; `onCloseRequest` with `IndicatorKind.NONE` exits and with another kind hides; QUIT while Connected asks and honours each `QuitChoice`, with DISCONNECT_AND_QUIT exiting only after the state is Disconnected (or ten seconds); QUIT while Disconnected exits without asking; announcements are sent on the transitions of Task 3 and never for a counters-only change.

- [ ] **Step 2: Implement** the controller. Then `QuitPrompt.ask(state)` with `JOptionPane.showOptionDialog` on the event thread (reuse `onEventThread`'s shape from `InstallPrompt.kt`; make it `internal` there), options from the `quit_*` strings.

- [ ] **Step 3: Wire `Main.kt`.** After `controller` and `configStore` exist:

```kotlin
val bus = SessionBus.connectOrNull()
val kind = selectIndicatorKind(
    sniWatcherPresent = bus?.hasOwner("org.kde.StatusNotifierWatcher") == true,
    awtTraySupported = isTraySupported,
)
engineLog.append("status indicator: $kind")            // plus the reason when NONE
```

Build `IndicatorController` with `DbusNotifier(bus)` when `bus != null` else a `TrayNotifier` when `kind == AWT` else `NoNotifier`. Inside `application {}`: `val trayState = rememberTrayState()`; when `kind == SNI`, `remember { SniStatusIndicator(bus, indicatorController::onAction) }` collecting `indicatorController.state` in a `LaunchedEffect` and closed in `DisposableEffect`; when `kind == AWT`, `AwtTrayIndicator(state, indicatorController::onAction, trayState)`. `Window(visible = windowVisible, onCloseRequest = indicatorController::onCloseRequest)`; when `windowVisible` turns true, `window.toFront()`. Register `AppReopenedListener` → `windowVisible = true` when `Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_EVENT_REOPENED)`.

Strings: load once before `application {}` with `runBlocking { getString(Res.string.tray_open) }` etc. — the resource loader needs no Compose scope for `getString`.

- [ ] **Step 4: Verify** `./gradlew :desktopApp:test` and `:desktopApp:run` on this host: the icon appears in GNOME's top bar, close hides the window, Open restores it. Commit: `feat(desktop): IndicatorController — tray state, notifications, close-to-tray and quit`.

---

### Task 10: Docs

**Files:**
- Modify: `docs/architecture/desktop.md` (a "Status indicator" section: the seam, selection, GNOME's extension requirement, macOS template-image limit, the log line)
- Modify: `docs/architecture/overview.md` (one line in the desktop row)
- Modify: `ROADMAP.md` (Desktop section: tray done; the "tunnel outlives the app" gap now has a visible owner; Plasma / macOS / Windows manual runs open)
- Modify: `docs/build.md` (note: `slf4j-nop` is why dbus-java is silent; `publicResClass`)

- [ ] **Step 1: Write them.** Commit: `docs(desktop): the status indicator`.

---

### Task 11: Live verification

Manual, recorded in `docs/superpowers/plans/notes/2026-10-24-status-indicator-live-run.md`.

- [ ] **GNOME with the AppIndicator extension (this host).** `:desktopApp:run` with `shoesd` installed: icon in the top bar; menu shows the four entries; Connect brings the tunnel up (watch `ip route`), icon changes to the filled shield, notification "Connected"; close the window — the icon stays; Open restores; Disconnect; Quit while connected shows the three-way prompt; "Quit, keep the tunnel" leaves the tunnel up (verify with `ip route`, then relaunch and see the adopted-session notification and the connected icon).
- [ ] **Stock GNOME.** `gnome-extensions disable appindicatorsupport@rgcjonas.gmail.com`, relaunch: no icon, the log line says `none (…)`, notifications still arrive, close exits the app. Re-enable afterwards.
- [ ] **GNOME Shell restart.** With the icon up, `killall -HUP gnome-shell` is not possible on Wayland; log out and in instead, or test the re-registration path on an X11 session with `Alt+F2 r`. Record which was done.
- [ ] **KDE Plasma, nested from a toolbox on this host.** Nothing is installed
  on the host; the container shares `$HOME`, `XDG_RUNTIME_DIR` and the
  network namespace, which is what lets KVN on the host reach the nested
  session's bus. Untried as a procedure as of 2026-10-24; if the nested
  compositor will not start under the container's GPU access, fall back to
  a Fedora KDE spin in a `qemu` VM and run KVN inside it.

  ```bash
  toolbox create --distro fedora --release 44 kde
  toolbox run -c kde sudo dnf install -y plasma-workspace plasma-desktop kwin-wayland dbus-daemon
  # A private session bus and a nested Plasma in a window on the GNOME desktop:
  toolbox run -c kde dbus-run-session -- sh -c 'echo "$DBUS_SESSION_BUS_ADDRESS" > /tmp/kde-bus; exec startplasma-wayland'
  # On the host, pointed at the nested session (its Wayland socket is the next free wayland-N in XDG_RUNTIME_DIR):
  DBUS_SESSION_BUS_ADDRESS="$(cat /tmp/kde-bus)" WAYLAND_DISPLAY=wayland-1 ./gradlew :desktopApp:run
  ```

  Then the same checklist as GNOME, plus: the icon is in Plasma's tray and
  **not** in the overflow popup while disconnected; left click opens the
  menu; the tooltip shows the title; Connect, Disconnect, the three-way
  Quit; `plasmashell` shows the notifications under KVN's name; run
  `kquitapp6 plasmashell && plasmashell &` inside the container and confirm
  the item re-registers. Record Plasma's version. `shoesd` is the host's
  and needs nothing.
- [ ] **macOS** — package with `packageDmg`, run the `.app`: menu bar item, notifications, Dock reopen. Not available here.
- [ ] **Windows** — package with `packageMsi`: notification-area icon, toasts, double click opens. Not available here.
- [ ] **Packaging check on Linux:** `:desktopApp:packageRpm` still builds; install it and confirm the notification carries the app icon through the `desktop-entry` hint.

---

## After the plan

- macOS template images, through a JBR-specific hook or a dark/light pair selected by appearance.
- A Settings entry naming the AppIndicator extension on GNOME without it.
- Counters in the tooltip once the adopted-session counter gap is closed.
