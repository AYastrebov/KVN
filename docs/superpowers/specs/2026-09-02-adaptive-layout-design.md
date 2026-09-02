# Adaptive layout for phone landscape, tablets and foldables

**Date:** 2026-09-02
**Status:** approved design, awaiting implementation plan

## Problem

`MainScreen` is designed for one shape: a phone held upright. Rotated to
landscape on the Pixel emulator (1080×2424 at 420 dpi, i.e. 923×411 dp) the
status column needs roughly 500 dp of height — a 220 dp power button, a
180 dp status slot, the phase label and spacers — inside about 380 dp of
usable space. The power button is clipped by the node bar, and when
connected the timer, ping, public IP and traffic rows fall off-screen.
`LogsScreen`, `AddConfigScreen` and `EditConfigScreen` work but stretch
their content to the full ~1700 px width.

Since Android 16 the system ignores an app's orientation and resizability
restrictions on screens 600 dp and wider, so a portrait lock is not an
option: on a tablet or an open foldable the app is laid out at whatever
size the window has. The same is true of a future desktop client, and the
iPad.

## Scope

In scope:

- Phone landscape (wide, short window).
- Android tablets in both orientations (wide, regular window).
- Foldables and flip phones with the **inner screen open**, both
  orientations. A Fold's inner screen is wide/regular; a Flip's inner
  screen is a tall phone, so it takes the existing compact layout in
  portrait and the wide/short layout in landscape.
- Width-capping the secondary screens.

Out of scope:

- Cover screens, tabletop and book postures (hinge-aware layouts).
- Any new feature. The wide layout rearranges what exists.
- iOS verification this round. Nothing in the design is
  Android-specific, and the size-class source works on every Compose
  Multiplatform target.

## Decision: window size class from `material3-adaptive`

The layout is chosen from the **window size class**, never from the
orientation, the platform or a device type. The value comes from
`currentWindowAdaptiveInfo().windowSizeClass` in
`org.jetbrains.compose.material3.adaptive:adaptive` **1.3.0-beta02**, the
latest release and the one paired with Compose Multiplatform 1.12.0. It is
a common-code artifact, so one implementation serves Android, iOS and
desktop, and it observes the live window: a desktop user dragging the
window edge crosses the breakpoint without a restart.

Only the `adaptive` artifact is added — not `adaptive-layout` or
`adaptive-navigation`. The canonical `ListDetailPaneScaffold` idiom does
not fit a power-button hero screen with a haze scrim; the size class is
the contract, the composition stays ours.

Alternatives rejected:

- **Hand-rolled thresholds via `BoxWithConstraints`.** No dependency, but
  reimplements published breakpoints and measures the component, not the
  window. Kept as the tool for component-relative decisions if one ever
  arises.
- **Orientation (`LocalConfiguration`, expect/actual).** Wrong axis: a
  tablet in portrait is wide, a Flip in landscape is a phone.

## Layout modes

New file `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/LayoutMode.kt`:

```kotlin
enum class WidthMode { Compact, Wide }
enum class HeightMode { Short, Regular }

data class LayoutMode(val width: WidthMode, val height: HeightMode)

/** Pure mapping, unit-tested. */
fun layoutModeFor(sizeClass: WindowSizeClass): LayoutMode =
    LayoutMode(
        width =
            if (sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)) {
                WidthMode.Wide
            } else {
                WidthMode.Compact
            },
        height =
            if (sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)) {
                HeightMode.Regular
            } else {
                HeightMode.Short
            },
    )

@Composable
fun rememberLayoutMode(): LayoutMode =
    layoutModeFor(currentWindowAdaptiveInfo().windowSizeClass)
```

Breakpoints are the Material constants: `Wide` is width ≥ 600 dp,
`Short` is height < 480 dp. The 840 dp and 1200 dp width classes and the
900 dp height class are deliberately collapsed: the app has two layouts,
not five.

| Device / window                          | Width   | Height  |
|------------------------------------------|---------|---------|
| Phone portrait, Flip inner portrait      | Compact | Regular |
| Phone landscape, Flip inner landscape    | Wide    | Short   |
| Fold inner screen, tablets, iPad         | Wide    | Regular |
| Desktop window                           | live    | live    |

`Compact`/`Short` (a window under 600 × 480 dp) is not a target device and
takes the compact shell with the short status pane; it must not crash but
is not tuned.

## MainScreen

### Extraction: `ServerListPanel`

The sheet body — the header row (title, refresh, hide-addresses, sort), the
`LazyColumn` of `ConfigListItem`s or the empty-state text, and
`DnsChoiceSelector` — moves out of `MainScreen` into
`sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt`.
`ConfigListItem`, `SelectionIndicator`, `ConfigLabels` and the DNS
composables move with it (or into sibling files in `component/`), since
nothing else in `MainScreen` uses them.

```kotlin
@Composable
fun ServerListPanel(
    configs: List<SavedConfig>,          // already sorted for display
    selectedConfigId: String?,
    latencyByConfigId: Map<String, LatencyResult>,
    hideAddresses: Boolean,
    sortByLatency: Boolean,
    canRefreshLatency: Boolean,
    dnsChoice: DnsChoice,
    actions: ServerListActions,
    showAddButton: Boolean,              // true only in the wide pane
    modifier: Modifier = Modifier,
)

class ServerListActions(
    val onSelect: (String) -> Unit,
    val onEdit: (String) -> Unit,
    val onDelete: (String) -> Unit,
    val onAdd: () -> Unit,
    val onRefreshLatency: () -> Unit,
    val onToggleHideAddresses: () -> Unit,
    val onToggleSortByLatency: () -> Unit,
    val onSetDnsChoice: (DnsChoice) -> Unit,
)
```

The panel does not know whether it is in a sheet or a pane. Dismissal is
the caller's business: the compact shell wraps `onSelect`/`onEdit` to also
set the sheet detent to `Hidden`; the wide shell passes them through.

### Extraction: `StatusPane`

The status content — phase label, `PowerButton`, and the fixed-offset slot
holding timer + ping, IP/country, traffic rows and `DisconnectedHint` —
moves into `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt`,
taking `HeightMode`.

- **Regular:** the current Column, unchanged: 60 dp top spacer, label,
  weighted spacer, power button, 24 dp gap, 180 dp slot.
- **Short:** a `Row`, vertically centred. Left: the power button. Right: a
  Column holding the label, then the same fixed-offset slot. The
  fixed-offset trick (each section its own one-child Column pinned at a
  fixed top offset) stays inside that Column so IP and traffic loading does
  not shift the timer. The 220 dp button fits the ~380 dp of usable height,
  so the pane never scrolls.

### Two shells

`MainScreen` reads `rememberLayoutMode()` once and composes one of:

- **Compact width** (today's layout): background, `LogsButton` top-right,
  `StatusPane`, `SnackbarHost` above the bar, `NodeSelector` bar,
  `UnstyledModalBottomSheet` with the haze scrim around `ServerListPanel`.
- **Wide width:** background, `LogsButton` top-right, then a `Row` inside
  the safe-drawing insets. Left pane, `weight(1f)`: `StatusPane`. Right
  pane: `ServerListPanel(showAddButton = true)` on a surface with the
  sheet's `surfaceContainerLow` colour and 24 dp rounded corners, width
  360 dp but never more than 40 % of the window. `SnackbarHost` sits at
  the bottom of the left pane. `NodeSelector`, the sheet, the sheet state
  and the haze scrim are **not composed**. The selected server is shown by
  the list's selection indicator, which is why the bar is redundant; the
  bar's one non-redundant control, **+ add**, moves into the panel header.

State that both shells share (`ipInfo`, snackbar, warnings collection,
latency refresh) stays in `MainScreen` above the shell switch, so a
rotation does not reset it.

### Rotation with the sheet open

When the mode becomes Wide the sheet detent is reset to `Hidden` in a
`LaunchedEffect(layoutMode.width)`. Otherwise a sheet left `FullyExpanded`
before rotating would reappear expanded on rotating back, over a screen
whose list is already a pane.

## Secondary screens

`LogsScreen`, `AddConfigScreen` and `EditConfigScreen` centre their content
column and cap it with `widthIn(max = 640.dp)`. The top bar keeps full
width. In `LogsScreen` only the actions row and the empty-state text are
capped; the log text itself keeps the full width, since a wrapped log line
is harder to read than a wide one.

## Manifest and platform

No manifest change: `configChanges` already lists
`orientation|screenSize|screenLayout|keyboardHidden` and there is no
orientation lock. iOS needs no change; the `adaptive` artifact resolves for
the iOS targets as a normal common dependency. Nothing is added to
`shared`.

## Gate and tests

- `sharedUI/src/commonTest/.../layout/LayoutModeTest.kt` covers
  `layoutModeFor` at the four corners (compact/regular, wide/short,
  wide/regular, compact/short) and both boundaries (599 vs 600 dp width,
  479 vs 480 dp height), constructing `WindowSizeClass(widthDp, heightDp)`
  directly.
- `MainScreen` loses roughly 350 lines. Its `LongMethod` and
  `CyclomaticComplexMethod` baseline entries should become unused and be
  removed by a `regenerateAnalysisBaselines` commit **only if** the
  per-rule counts do not rise anywhere else (see CLAUDE.md, "Static
  analysis gate"). The extractions relieve `TooManyFunctions`.
- The new composables must not introduce new baseline entries.

## Verification matrix (Android emulator)

No new AVDs are created. The existing Pixel emulator (411×923 dp) covers
the compact/regular and wide/short cells by rotation; the wide/regular
cells are covered by overriding its display with `adb shell wm size` and
`wm density` to the Pixel Fold inner screen (1840×2208 at 420 dpi, i.e.
841×701 dp) and the Pixel Tablet (1600×2560 at 320 dpi, i.e. 1280×800 dp),
restarting the app, and rotating. Screenshots for every cell, checked for:
power button fully visible, all connected-state rows (timer, ping,
IP/country, traffic) visible without scrolling, no clipped or full-width
forms, sheet or pane as expected.

| Display                         | Portrait | Landscape | Expected shells              |
|---------------------------------|----------|-----------|------------------------------|
| Pixel, native (411×923 dp)      | ✓        | ✓         | compact/regular → wide/short |
| `wm size` Fold (841×701 dp)     | ✓        | ✓         | wide/regular both ways       |
| `wm size` Tablet (1280×800 dp)  | ✓        | ✓         | wide/regular both ways       |

Each cell covers Main (disconnected and connected), Logs, Add and Edit.
The override is reset afterwards (`wm size reset`, `wm density reset`).

## Risks

- **`adaptive` is a beta artifact.** Only `currentWindowAdaptiveInfo()` and
  `WindowSizeClass` predicates are used, both stable in the Jetpack
  original; the surface area at risk is one function. If it ever breaks,
  `layoutModeFor` is the single place to swap in a `BoxWithConstraints`
  measurement.
- **Wide pane on a phone in landscape hides the node bar.** The bar's
  server name and protocol are on the selected list row, and its
  connected/idle dot duplicates the power button and phase label beside
  it, so no information is lost; this is a deliberate simplification, not
  an omission.
