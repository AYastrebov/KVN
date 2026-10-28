# Status indicator — live run (2026-10-24)

The live run for `../../specs/2026-10-24-desktop-status-indicator-design.md`, on the development
host: Fedora 44, GNOME 50 on Wayland, the AppIndicator extension
(`appindicatorsupport@rgcjonas.gmail.com`) installed from
extensions.gnome.org. `shoesd 0.8.0` installed; no server saved in the app.

## GNOME with the AppIndicator extension

`./gradlew :desktopApp:run`, observed over the session bus with `busctl`
because the Shell's screenshot interface is not open to arbitrary callers.

- **Registered** with `gnome-shell`'s `org.kde.StatusNotifierWatcher`
  about three seconds after launch, as `org.kde.StatusNotifierItem-<pid>-1`,
  beside JetBrains Toolbox's item.
- **`GetAll` on the item:** `Category = ApplicationStatus`, `Id = kvn`,
  `Title = KVN`, `Status = Active`, `ItemIsMenu = true`, `Menu = /MenuBar`,
  `WindowId = 0`; `ToolTip = ("", [], "KVN — not connected", "")`;
  `IconPixmap` with the 22 px entry first (1936 bytes = 22·22·4).
- **`GetLayout(0, -1, [])` on the menu:** revision 3, root with
  `children-display = submenu`, rows 1–5: `Open KVN` (enabled), `Connect`
  (enabled), `Disconnect` (disabled), a separator, `Quit` (enabled).
  `GetGroupProperties([2, 3], ["enabled"])` → `2: true, 3: false`.
- **Engine log:** `status indicator: StatusNotifierItem on the session bus`.
- **`Event(2, "clicked")` over the bus** (Connect, with nothing saved):
  the controller took the open-the-window path — the config store logged a
  second `load() → 0 configs` — and nothing was started. No exception in the
  app's output.
- **Not exercised here:** a state transition, and so the live icon change
  and a real GNOME notification, because no server is saved on this host.
  Both halves are covered on the private bus (`SniStatusIndicatorTest`,
  `DbusNotifierTest`); the shell-side rendering of a notification is the
  one piece only a session with a server can show. The quit prompt and
  close-to-tray were not driven either, for the same reason: they need the
  window, which nothing here can click.

## GNOME without the extension

`gnome-extensions disable appindicatorsupport@rgcjonas.gmail.com`, relaunch:

- `busctl --user list` shows no owner for `org.kde.StatusNotifierWatcher`.
- Engine log: `status indicator: none (no StatusNotifierWatcher on the
  session bus (on GNOME the AppIndicator extension provides one), and no AWT
  tray); notifications still go through the session bus`. So on stock
  Fedora GNOME `isTraySupported` is false too — AWT finds no
  `_NET_SYSTEM_TRAY` owner through XWayland — and the app correctly takes
  the notifications-only path, with the window's close exiting the app.
- Extension re-enabled afterwards; the watcher came back with its items.

## Not run

- **Plasma.** The toolbox procedure in the plan is written but was not
  executed in this pass.
- **A GNOME Shell restart** (re-registration): not possible on Wayland
  without logging out. The path is covered by the private-bus test, which
  drops and retakes the watcher's name.
- **macOS and Windows.** Compose's `Tray()` renderer compiles and is driven
  by the same state; neither platform is available here. macOS notifications
  need a packaged app; the icon is not a template image.
## Packaging

`:desktopApp:packageRpm` builds with the three new jars (`dbus-java-core`,
its transport, `slf4j-nop`) in the app's lib directory and `shoesd` still at
0755; `dbus-java` is plain Java on the classpath, so the jlink module set is
unchanged. The RPM was not installed in this pass.
