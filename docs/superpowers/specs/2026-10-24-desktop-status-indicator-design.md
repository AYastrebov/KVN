# Desktop status indicator — design

**Date:** 2026-10-24
**Status:** design, approved in chat; not yet implemented
**Plan:** [`../plans/2026-10-24-desktop-status-indicator.md`](../plans/2026-10-24-desktop-status-indicator.md)

## Goal

A visible, persistent sign on the desktop that the VPN is up, on Linux, macOS
and Windows, with a menu to open the window, connect, disconnect and quit, and
a notification on every state change. The same behaviour on all three; one
implementation difference, confined to Linux.

## Why now

The desktop design deliberately lets the tunnel outlive the window: `shoesd`
owns the session and a relaunched app adopts it. That is the right design
and it has a hole the live run of 2026-10-23 made concrete — a user who
connects and closes the window has a VPN up and no sign of it anywhere.
Every peer in this class (Mullvad, Proton VPN, Tailscale's GUIs, Clash Verge)
answers that with a tray icon, so users already know where to look. The
three desktop specs listed "tray icon" as out of scope; this is where it
stops being tenable.

## What the platforms offer

| | What shows VPN state | What KVN can use | What it cannot |
|---|---|---|---|
| macOS | Menu bar item | Compose `Tray()` — AWT, an `NSStatusItem` — and `TrayState.sendNotification` | Template images (AWT draws the bitmap as given); notifications from an unpackaged run |
| Windows | Notification area | Compose `Tray()` — AWT, `Shell_NotifyIcon` — balloons shown as toasts | Pinning: a new icon lands in the overflow until the user pins it |
| Linux, KDE Plasma | System tray (StatusNotifierItem host built in) | SNI over D-Bus; also AWT via Plasma's XEmbed bridge | — |
| Linux, GNOME | Nothing built in since 3.26 | SNI, **only** with the AppIndicator extension (default on Ubuntu, not on Fedora); notifications always | AWT (`Tray()` prints to stderr and shows nothing) |
| Linux, others | Varies | SNI where a watcher exists, AWT where `isTraySupported`, notifications always | — |

Two things are deliberately not used:

- **NetworkManager.** The shell's own VPN badge and quick-settings toggle read
  NetworkManager only. Appearing there means an NM VPN plugin — a separate
  GLib process with its own settings schema and auth dialog — and NM then
  expects to own the tunnel's routes and DNS, which `shoesd` owns. No app in
  KVN's class does this; WireGuard shows there only because NM speaks it
  natively.
- **A GNOME Shell extension.** Version churn and a second install step for a
  toggle the tray already provides.

## Decisions

| Question | Decision |
|---|---|
| Mechanism on macOS and Windows | Compose `Tray()`; notifications through its `TrayState` |
| Mechanism on Linux | StatusNotifierItem + `com.canonical.dbusmenu` over the session bus when a `StatusNotifierWatcher` has an owner; else AWT where `isTraySupported`; else no icon |
| Notifications on Linux | `org.freedesktop.Notifications`, independent of whether a tray exists |
| Selection | By capability — is there a watcher, does AWT report a tray — never by `os.name` |
| D-Bus library | `dbus-java` 5.1.1 (hypfvieh) with `dbus-java-transport-native-unixsocket`: pure Java, JDK socket, Apache-2.0 |
| Window close | Hides the window when an indicator is live; exits when none is |
| Quit from the menu while connected | Asks: disconnect and quit, quit and keep the tunnel, cancel |
| Connect from the menu | The selected server from the persisted snapshot, with its DNS choice |
| SNI `Status` | `Active` in every state, `NeedsAttention` on error, never `Passive`: Plasma hides Passive items in the tray's overflow popup, and a disconnected VPN with no visible icon is the gap this exists to close. GNOME's extension ignores the field |
| Left click | Opens the menu everywhere (`ItemIsMenu` = true on SNI; Compose's `Tray` already does this on macOS). Open is a menu entry |
| Icons | Four states told apart by shape: idle (outline), connecting (outline, dot), connected (filled, check), error (filled, mark). Drawn in code, rasterised per size |
| Strings | `Res.string`, four locales; `sharedUI`'s resource class made public so `desktopApp` can read it |
| Where the availability is reported | One line in the engine log at startup. A Settings entry is out of scope |

## Design

### The seam

```
DesktopVpnController.state ──► IndicatorController ──► StatusIndicator.update(IndicatorState)
                                     │                     ├─ SniStatusIndicator   (Linux, D-Bus)
                                     │                     └─ AwtTrayIndicator     (Compose Tray; macOS, Windows, Plasma fallback)
                                     ├──► Notifier.notify(Announcement)
                                     │        ├─ DbusNotifier   (Linux)
                                     │        └─ TrayNotifier   (TrayState)
                                     └──► IndicatorActions: open / connect / disconnect / quit   (Main.kt)
```

`IndicatorState` is a pure value: icon kind, tooltip, SNI status
(`Active`, `Passive`, `NeedsAttention`), and the menu as a list of entries
with ids, labels, enabled flags and actions. `indicatorStateFor(vpnState,
serverLabel, strings)` computes it; nothing platform-specific sees a
`VpnState`. Both indicator implementations render the same value, which is
what keeps the three platforms the same thing rather than three features.

`Announcement` is the notification for a transition: `announcementFor(previous,
current, serverLabel, strings, adopted)` returns one for a new Connected
("connected", or "already connected" when the controller's `adopted` flag
says the session was found running rather than started here), Connected→
Disconnected, anything→Error; null otherwise. Adoption is a flag
`DesktopVpnController` sets before it publishes the adopted Connected and
clears before a start of its own publishes Connecting — not an inference
from the previous state, because a conflated `StateFlow` can skip the
Connecting step and would make a session of our own look adopted. Traffic
updates (a `Connected` replacing a `Connected`) are not transitions.
Announcements leave the state collector through an unbounded queue and one
delivery worker, so a notification server slow to answer `Notify` never
holds the icon on a stale state.

### Selection

`selectIndicatorKind(sniWatcherPresent, awtTraySupported)` → `SNI`, `AWT`,
`NONE`, in that order. `sniWatcherPresent` is a `NameHasOwner` call for
`org.kde.StatusNotifierWatcher` on the session bus, false when there is no
session bus to connect to — which is the macOS and Windows case without
naming them. This follows the project's rule that behaviour branches on
capability, as `DaemonChannel` does for transports; `selectEngine` stays the
only OS-name branch.

### StatusNotifierItem on Linux

- Own the bus name `org.kde.StatusNotifierItem-<pid>-1`, export the item at
  `/StatusNotifierItem` and the menu at `/MenuBar`, then call
  `RegisterStatusNotifierItem` on `org.kde.StatusNotifierWatcher` at
  `/StatusNotifierWatcher`. Watch `NameOwnerChanged` for the watcher: when
  GNOME Shell or Plasma restarts, the item re-registers. A watcher that owns
  its name before its object answers refuses the first call, so registration
  is retried with doubling pauses (200 ms base, six attempts, about six
  seconds), each round void the moment the owner changes again or the item
  closes. `available` — what the controller's close-to-tray decision reads —
  is true only after a registration succeeded, never on the name alone.
- Properties: `Category` = `ApplicationStatus`, `Id` = `kvn`, `Title` =
  `KVN`, `Status`, `IconPixmap` (ARGB32, 22, 24, 32 and 48 px), `ToolTip`,
  `Menu` = `/MenuBar`, `ItemIsMenu` = true. Pixmaps rather than an icon
  name, so nothing has to be installed into an icon theme. `NewIcon`,
  `NewStatus`, `NewToolTip` on every change.
- `com.canonical.dbusmenu` version 3: `GetLayout`, `GetGroupProperties`,
  `Event` (only `clicked` is acted on), `AboutToShow`; `LayoutUpdated` on
  every menu change. Both GNOME's extension and Plasma drive the menu
  through this interface and never call `ContextMenu`, so there is no
  path without it.
- `ItemIsMenu` = true, so both hosts open the menu on a left click.
  `Activate` is still implemented as Open for a host that calls it;
  `SecondaryActivate` and `Scroll` do nothing.

### KDE Plasma, specifically

Plasma is the protocol's home and the stricter host. What differs from
GNOME's extension, all handled above but worth naming:

- **`Passive` hides the item.** Plasma's system tray moves Passive items
  into the expandable popup. That is why `Status` is never Passive here.
- **The menu is libdbusmenu-qt.** It calls `AboutToShow` before opening,
  `GetLayout` with a recursion depth, `GetGroupProperties` for refreshes,
  and listens to both `LayoutUpdated` and `ItemsPropertiesUpdated`. The
  implementation emits both on every change so neither host is left with a
  stale `enabled` flag.
- **Property types are checked.** A `GetAll` that returns one property with
  the wrong signature makes Plasma drop the item silently while GNOME's
  extension may still render it. The private-bus test asserts the full
  `GetAll` for that reason (risk 2).
- **Tooltips** show `ToolTip.title` as the heading and `description`
  underneath; GNOME shows nothing. The description stays empty for now.
- **Notifications** come from `plasmashell` on the same
  `org.freedesktop.Notifications` interface; the `desktop-entry` hint is
  what makes Plasma group them under the app with its icon.
- **The AWT fallback also works on Plasma**, through `xembedsniproxy`,
  because the JetBrains Runtime runs on XWayland. Selection order keeps it
  from ever running beside the SNI item.
- **Icon size** is 22 px at scale 1, which is the first pixmap in the list.

### Notifications on Linux

`Notify("KVN", 0, "", summary, body, [], {"desktop-entry": "kvn-KVN"}, -1)`.
The `desktop-entry` hint names the `.desktop` file jpackage installs, so
GNOME attributes the notification to the app and shows its icon. Works with
no tray host at all, which is the stock-Fedora case. The body carries a
saved server's name or an engine error, and a server that advertises
`body-markup` in `GetCapabilities` parses it as markup — `<Office>` would
be a tag — so on such a server `&`, `<` and `>` are escaped; a plain-text
server gets the body as written. `GetCapabilities` is asked once, on the
first notification.

dbus-java authenticates to the bus with the caller's uid through
`com.sun.security.auth.module.UnixSystem`, reflectively; the packaged
runtime must therefore list `jdk.security.auth` beside `jdk.unsupported`,
or a packaged KVN has neither tray icon nor notifications on Linux
(`suggestRuntimeModules` names it; a development `run` on the full JDK
cannot show the gap).

### macOS and Windows

Compose `Tray(state, icon, tooltip, menu, onAction)` inside `application {}`,
driven by the same `IndicatorState`. `onAction` opens the window (double
click on Windows, right click on macOS). Notifications go through
`TrayState.sendNotification`; macOS shows them only from a packaged app, so
`:desktopApp:run` cannot demonstrate them and the plan says so.

macOS and AWT: there is no template-image API, so the icon is drawn to read
on both a light and a dark menu bar (mid-grey fill, full-alpha shape) rather
than tinted per appearance. Proper template behaviour is a follow-up.

### Window and quit

- `Window(visible = windowVisible)`; close requests set it false when an
  indicator is on screen *now* and call `exitApplication` otherwise. "Now"
  matters on Linux: the SNI renderer tracks the watcher's name owner, and a
  tray host that went away mid-run (the shell restarting, GNOME's extension
  disabled) makes close exit rather than hide into a tray that is not
  there. Open from the menu sets it true, un-minimises the frame and brings
  it to front. On macOS a Dock click reopens it (`AppReopenedListener`,
  where `Desktop` supports it).
- Quit asks in every state but Disconnected, on the AWT event thread as the
  install dialog does. Connecting and Connected get the plain wording; an
  Error or a Disconnecting still in flight gets a second wording, since
  neither confirms the tunnel is down. **Disconnect and quit** stops the
  engine, waits up to ten seconds for Disconnected and exits on that alone —
  a stop that fails or times out shows the window instead, so the failure
  stays visible and leaving is an explicit choice again; **Quit, keep the
  tunnel** exits at once — the daemon keeps the session, the icon goes, and
  the dialog says so; **Cancel**. Quit while disconnected just exits.
- Connect from the menu loads the persisted `ConfigSnapshot`, takes the
  selected config and its DNS choice, and calls `start`. The decoding of the
  snapshot's DNS fields moves out of `VpnViewModel` into
  `ConfigSnapshot.dnsChoice()` so the two callers cannot drift. The view
  model observes the controller's state as it already does, so the window —
  hidden or shown — stays consistent.

### Icons

Drawn as Compose `Painter`s in `desktopApp`, one per `IndicatorIcon` kind,
distinguished by shape and glyph, not colour alone. Rasterised through an
`ImageBitmap` for SNI pixmaps; handed to `Tray()` as painters. No new image
assets; the app icon in `appIcons/` stays the window and launcher icon.

### What the log says

At startup, one line in the engine log: `status indicator: SNI` /
`AWT tray` / `none (no StatusNotifierWatcher on the session bus and no AWT
tray)`. On GNOME without the extension that line is how a user finds out why
there is no icon; the notifications still arrive.

## Dependencies

| Artifact | Why |
|---|---|
| `com.github.hypfvieh:dbus-java-core:5.1.1` | The D-Bus protocol, object export, property handling |
| `com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.1.1` | Session-bus transport over the JDK's AF_UNIX channel — no native library, the same mechanism `DaemonChannel`'s NIO branch uses |
| `org.slf4j:slf4j-nop` (transitive `slf4j-api` needs a provider) | Silences the one-line "no SLF4J providers" warning at every start; dbus-java's own logging is not wanted beside Kermit |

All three are `desktopApp`-only and declared unconditionally, as the Netty
transports are: the Linux code is inert on macOS and Windows because no
session bus is reachable, and one build is what gets tested.

## Testing

- Pure: `indicatorStateFor`, `announcementFor`, `selectIndicatorKind`,
  `ConfigSnapshot.dnsChoice()`, the dbusmenu layout for each state, the
  icon rasteriser (non-empty, distinct per kind, correct byte order).
- Against a private bus: `dbus-daemon --session` started by the test, a fake
  `StatusNotifierWatcher` and a fake `Notifications` server exported on it.
  Asserts registration, re-registration after the watcher's name changes
  owner, `GetLayout` contents, `Event("clicked")` reaching the action, and
  the `Notify` arguments. Skipped where `dbus-daemon` is not on `PATH`, the
  way `DaemonChannelTest` skips the native transport.
- `IndicatorController` with fake indicator, notifier and controller: close
  hides, quit asks, connect reads the snapshot.
- Manual, recorded in a notes file: GNOME with the extension (this host),
  Plasma in a nested session from a Fedora toolbox on this host (the plan
  has the procedure; a Fedora KDE VM is the fallback), stock GNOME
  (notifications only, log line), macOS packaged, Windows packaged. The
  last two cannot run from this machine.

## Out of scope

A Settings entry describing tray availability. macOS template images.
Per-server submenus. Latency or counters in the tooltip. A kill switch. A
GNOME Shell extension. NetworkManager integration. Changing the Android or
iOS apps.

## Risks

1. **GNOME's extension and Plasma differ in what they tolerate.** The
   extension reads `IconPixmap` and the dbusmenu; Plasma does too but is
   stricter about property types and hides Passive items. Test on both
   before calling it done: GNOME is this host's session, Plasma a nested
   session in a toolbox — untried as a procedure, so the plan names a VM
   as the fallback.
2. **dbus-java's object export is reflective and type-strict.** A property
   with the wrong D-Bus signature fails at `GetAll`, which the hosts call
   first, so an item can register and still show nothing. The private-bus
   test calls `GetAll` for that reason.
3. **AWT tray on macOS is in a packaged app only for notifications**, and
   its icon is not a template. Both are documented limits, not blockers.
4. **Two icons in one menu bar on Plasma** if the SNI check and AWT both
   succeed — ruled out by selection order: SNI wins and AWT is not started.
