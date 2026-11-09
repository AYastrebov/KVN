# UI (`sharedUI`)

Compose Multiplatform shared across Android, iOS and Desktop.

## Rules

- UI code goes in `sharedUI/src/commonMain/` unless it is genuinely
  platform-specific.
- User-visible text comes from `Res.string` — never a literal. The app ships
  English, German, Dutch and Russian (`composeResources/values*`), so a
  hardcoded string is a missing translation in three languages.
- Material 3 components on the existing theme in `theme/`, with Material Kolor
  for dynamic colour.
- A ViewModel for screen state; `remember` / `mutableStateOf` for local UI
  state. Business logic belongs in `shared`, not here.
- Navigation is Androidx Navigation3.

## Checking a layout

The test phone runs at **font scale 1.15**; the emulator defaults to 1.0. A
text-heavy layout that fits on the emulator can clip or overlap on the phone,
which is how the landscape status pane was first found broken. An emulator-only
check is incomplete until the emulator matches:

```bash
adb -s emulator-5554 shell settings put system font_scale 1.15
```

Prefer layouts that tolerate wrapping over ones that assume one line.

## Layout

- **Adaptive layout by window size class** — `rememberLayoutMode()` in
  `sharedUI/.../layout/LayoutMode.kt` maps `currentWindowAdaptiveInfoV2()`
  (`material3-adaptive`, common code, so iOS and a future desktop client get it
  unchanged) to `WidthMode` (Wide at ≥ 600 dp) × `HeightMode` (Short below
  480 dp). `MainScreen` composes the node bar plus a modal sheet at compact
  width and a two-pane status | server-list `Row` at wide width, where the bar
  and sheet are not composed at all and the add button moves into the panel
  header; `StatusPane` puts the power button beside the read-out at short
  height. Never branch on orientation, platform or device type — a tablet in
  portrait is wide, a flip phone in landscape is a phone. Hinge postures
  (tabletop, book, cover screens) are out of scope. The server pane is sized
  from the available width rather than a fraction, so a 700 dp foldable still
  gets its full 420 dp; forms and the log actions cap at `ContentMaxWidth`
  (640 dp) and centre.
- **A wide window is not on its own enough for the two-pane split** —
  `fitsTwoPane` in `screen/TwoPaneFit.kt` (pure, tested) also demands room for a
  280 dp pane beside the status pane's minimum, and that minimum depends on both
  the height arrangement and the **system font scale**: 268 dp tall, but 492 dp
  short at scale 1.0 — where the read-out sits beside the power button — and
  more as the font grows, since that read-out is sp-sized content. Both widths
  are measured *inside* the insets: a phone in landscape can spend 90 dp on a
  cutout and a nav bar. A landscape window under 772 dp of content keeps the
  node bar and the sheet, as does any landscape phone at font scale 2.0;
  reserving the tall figure there measured the read-out at zero width, and
  reserving the scale-1.0 figure wrapped the tunnel ping one glyph per line.
  `StatusPane` shrinks the power button (never below 120 dp) rather than let a
  tight window clip it, the short read-out scrolls rather than lose its bottom
  rows behind the node bar, and the tall read-out's fixed offsets are derived
  from the text's line heights, so they scale with the font instead of
  overlapping at an accessibility font size.
- **DNS and the engine log live in Settings** — the main screen's corner icon
  opens `SettingsScreen`, which holds the `DnsChoice` selector and the way in
  to `LogsScreen`. Back from Logs returns to Settings.
- **The problem report is reached from Logs** — `ReportScreen` shows the
  redacted short report and copies it; back returns to Logs. What the report
  holds and what its redactor guarantees is in `docs/problem-report.md`.

### Server latency display

The latency value shown in the server-list bottom sheet is the **TCP
connect RTT** to the server's `host:port`, not VLESS-tunnel RTT. The
probe opens a socket and closes it — we don't speak VLESS, and we
don't include the TLS handshake (Ktor's multiplatform TLS in 3.4.3
doesn't expose a clean "handshake done" signal that survives the
probe's narrow socket lifetime, and a bare TCP connect already
differentiates working / unreachable / slow servers). This is what
TCP-ping mode in v2ray-genre clients (NekoBox et al.) does.

DNS resolution happens up front, outside the timed window, so the
measurement is pure SYN/SYN-ACK/ACK. Without that, shared upstream
resolvers serialise parallel probes and inflate the numbers,
producing suspiciously-similar values across servers and wide
refresh-to-refresh variance.

The latency probe runs only when the VPN is disconnected (probing
while connected would tunnel the probes through the active server,
inflating the numbers misleadingly). Auto-runs on app launch and on
each connect → disconnect transition (debounced + skipped if a probe
round finished within the last 30 s); also available on demand via
the refresh button in the bottom-sheet header.
