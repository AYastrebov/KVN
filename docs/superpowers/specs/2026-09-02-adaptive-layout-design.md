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
- A Settings screen. It was not in the original scope; it arrived during
  implementation when the DNS selector and the engine log both turned out
  to be main-screen clutter that the wide pane could not afford.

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

The sheet body — the header row (title, refresh, hide-addresses, sort) and
the `LazyColumn` of `ConfigListItem`s or the empty-state text — moves out of
`MainScreen` into
`sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt`.
`ConfigListItem`, `ConfigRowActions`, `SelectionIndicator` and `ConfigLabels`
move into sibling files in `component/`, since nothing else in `MainScreen`
uses them. `DnsChoiceSelector` moves too, but to the Settings screen rather
than into the panel — see **Settings screen** below.

Ten loose parameters trip detekt's `LongParameterList` (threshold 6 for
functions, 7 for constructors), so the panel's inputs travel as three
bundles, split where each group is used: the row, the header, and what is
merely drawn.

```kotlin
@Composable
fun ServerListPanel(
    state: ServerListState,
    actions: ServerListActions,
    controls: ServerListControls,
    showAddButton: Boolean,              // true only in the wide pane
    modifier: Modifier = Modifier,
)

/** What the panel draws. */
data class ServerListState(
    val configs: List<SavedConfig>,      // already sorted for display
    val selectedConfigId: String?,
    val latencyByConfigId: Map<String, LatencyResult>,
    val hideAddresses: Boolean,
    val sortByLatency: Boolean,
    val canRefreshLatency: Boolean,
)

/** What a row can do to its server. */
class ServerListActions(
    val onSelect: (String) -> Unit,
    val onEdit: (String) -> Unit,
    val onDelete: (String) -> Unit,
)

/** The panel's own header controls. */
class ServerListControls(
    val onAdd: () -> Unit,
    val onRefreshLatency: () -> Unit,
    val onToggleHideAddresses: () -> Unit,
    val onToggleSortByLatency: () -> Unit,
)
```

The list keeps `weight(1f, fill = false)`: with `fill = true` it claims the
modal sheet's whole height and the sheet opens full-screen over the status
bar.

The panel does not know whether it is in a sheet or a pane. Dismissal is
the caller's business: the compact shell wraps `onSelect`/`onEdit` to also
set the sheet detent to `Hidden`; the wide shell passes them through.

### Extraction: `StatusPane`

The status content — phase label, `PowerButton`, and the fixed-offset slot
holding timer + ping, IP/country, traffic rows and `DisconnectedHint` —
moves into `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt`,
taking `HeightMode`. Its five read-out inputs travel as a `StatusReadout`
bundle, and the slot's timer, exit-IP and traffic sections become their own
`BoxScope` composables: detekt's `LongParameterList` and `LongMethod` both
fire on the block as moved.

- **Regular:** the current Column, unchanged: 60 dp top spacer, label,
  weighted spacer, power button, 24 dp gap, 180 dp slot.
- **Short:** a `Row`, vertically centred. Left: the power button. Right: a
  Column holding the label, then the same fixed-offset slot. The
  fixed-offset trick (each section its own one-child Column pinned at a
  fixed top offset) stays inside that Column so IP and traffic loading does
  not shift the timer. The 220 dp button fits the ~380 dp of usable height,
  so the pane never scrolls. The phase label drops from `headlineLarge` to
  `titleLarge` here: the read-out column is only about 200 dp wide on a
  landscape phone, and "Disconnected" at 32 sp wraps in it.

### Two shells

`MainScreen` reads `rememberLayoutMode()` once and composes one of:

- **Compact width** (today's layout): background, `SettingsButton`,
  `StatusPane`, `SnackbarHost` above the bar, `NodeSelector` bar,
  `UnstyledModalBottomSheet` with the haze scrim around `ServerListPanel`.
- **Wide width:** background, then a `Row` inside the safe-drawing insets.
  Left pane, `weight(1f)`: `SettingsButton` and `StatusPane`. Right pane:
  `ServerListPanel(showAddButton = true)` on a surface with the sheet's
  `surfaceContainerLow` colour and 24 dp rounded corners. `SnackbarHost`
  sits at the bottom of the left pane. `NodeSelector`, the sheet, the sheet
  state and the haze scrim are **not composed**. The selected server is
  shown by the list's selection indicator, which is why the bar is
  redundant; the bar's one non-redundant control, **+ add**, moves into the
  panel header.

The pane is **420 dp wide, reduced only by what the status pane needs**:
`min(420.dp, contentWidth - statusPaneMinWidth(height))`, measured with
`BoxWithConstraints`. This is a component-relative decision, which is what
`BoxWithConstraints` is for; the window size class still chooses the shell.
A plain fraction was tried first and gave a 700 dp foldable a 350 dp pane,
narrow enough to ellipsize the header title and wrap server names mid-word.
420 dp is what the header needs to fit its title beside four icon buttons.

What the status pane needs **depends on its height arrangement**, and the
figure the pane reserves has to match: 268 dp tall (the 220 dp power button
plus side padding) but 492 dp short, where the read-out sits *beside* the
button rather than under it. Reserving the tall figure in a short window
measured the read-out at zero — a 600 dp landscape window left 232 dp for a
220 dp button, a 24 dp gap and the timer.

It also **depends on the system font scale**, because the read-out's
content is sp-sized: 200 dp holds a traffic row at scale 1.0 and wraps its
unit at 1.5, and at 2.0 a column measured for 1.0 wrapped the tunnel ping
one glyph per line. `statusPaneMinWidth` scales that figure (floored at
1.0), which is why a landscape phone that splits at the default font stops
splitting at 2.0.

Together these make a wide window **not on its own sufficient** for the
split. `fitsTwoPane(contentWidth, mode, fontScale)` also demands a pane
worth having (280 dp), so the short arrangement needs 772 dp of content
width at scale 1.0; below that — a small phone in landscape — the window
keeps the node bar and the sheet rather than a pane that starves the
read-out. Both widths are measured **inside the insets**, since a phone in
landscape can spend 90 dp of its width on a cutout and a nav bar. The rule
and the split are pure functions in `screen/TwoPaneFit.kt`, covered by
`TwoPaneFitTest`.

Where even the compact shell cannot fit the read-out's four sections — a
landscape phone at font scale 2.0 — the short arrangement's read-out
**scrolls** rather than losing its bottom rows behind the node bar.

The `SettingsButton` sits at the window's **top-left** in both shells. At the
top right it lands on the server pane in the wide shell, costing it 40 dp of
list height, and on the node bar's add button in the compact one.

State that both shells share (`ipInfo`, snackbar, warnings collection,
latency refresh) stays in `MainScreen` above the shell switch, so a
rotation does not reset it.

### Rotation with the sheet open

When the two-pane layout takes over the sheet detent is reset to `Hidden` in
a `LaunchedEffect(twoPane)`. Otherwise a sheet left `FullyExpanded` before
rotating would reappear expanded on rotating back, over a screen whose list
is already a pane.

## Settings screen

`SettingsScreen` is new, reached from the main screen's corner icon, and
holds two things that used to sit on the main screen: the `DnsChoice`
selector, which was the last item in the server panel, and the way in to
`LogsScreen`, which had its own corner icon. Neither is something you reach
for while connecting, and the wide pane needs its height for servers.

`Screen.Settings` joins the sealed navigation class and its saver. Back from
Logs returns to Settings rather than Main, so the system back gesture
follows the way in.

`DnsChoice` stays a single app-wide setting; nothing about the data model
changes. Alternatives considered and rejected: folding DNS into the Logs
screen, which makes a diagnostics screen a junk drawer; hiding it behind an
overflow menu in the panel header, which keeps the clutter and adds a menu;
and removing the selector outright, which would cost the Google, Quad9 and
custom-resolver options.

## Secondary screens

`LogsScreen`, `AddConfigScreen`, `EditConfigScreen` and `SettingsScreen`
centre their content column and cap it with `widthIn(max = 640.dp)`, via
`Modifier.contentWidth()` in `layout/ContentWidth.kt`. The cap must come
**before** `fillMaxSize()`: `fillMaxSize` pins the minimum width to the
parent's, and a later `widthIn` cannot pull it back down. The top bar keeps full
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
- `MainScreen` drops from 1179 lines to about 340. Its
  `CyclomaticComplexMethod` and two `MagicNumber` baseline entries become
  unused and are removed by a `regenerateAnalysisBaselines` commit; its
  `LongMethod` entry is re-anchored, because the signature changes and the
  detekt baseline is keyed by it. Regenerate **only** after proving the
  per-rule counts do not rise anywhere else (see CLAUDE.md, "Static
  analysis gate"). `MainScreen` stays over the 60-line `LongMethod`
  threshold: the remaining body is state collection plus one shell switch,
  and cutting it further would mean inventing bundles that cost more
  readability than they buy.
- The new composables must not introduce new baseline entries. `ktlintFormat`
  is project-wide, so if it is used to fix indentation, revert every file it
  touches outside this change before committing.

## Verification matrix (Android emulator)

No new AVDs are created. The existing Pixel emulator (411×923 dp) covers
the compact/regular and wide/short cells by rotation; the wide/regular
cells are covered by overriding its display with `adb shell wm size` and
`wm density` to the Pixel Fold inner screen (1840×2208 at 420 dpi, i.e.
700×841 dp) and the Pixel Tablet (1600×2560 at 320 dpi, i.e. 800×1280 dp),
restarting the app, and rotating. Screenshots for every cell, checked for:
power button fully visible, all connected-state rows (timer, ping,
IP/country, traffic) visible without scrolling, no clipped or full-width
forms, sheet or pane as expected.

| Display                         | Portrait | Landscape | Expected shells              |
|---------------------------------|----------|-----------|------------------------------|
| Pixel, native (411×923 dp)      | ✓        | ✓         | compact/regular → wide/short |
| `wm size` Fold (700×841 dp)     | ✓        | ✓         | wide/regular both ways       |
| `wm size` Tablet (800×1280 dp)  | ✓        | ✓         | wide/regular both ways       |

Each cell covers Main (disconnected and connected), Settings, Logs and Add.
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
  an omission. A landscape phone narrower than 732 dp of content keeps the
  bar: the split does not fit there (see `fitsTwoPane`), as does any
  landscape phone at a large system font scale.
- **The pane fits about two server rows on a landscape phone.** That is the
  honest height budget at 411 dp once the header and the window insets are
  paid for; the list scrolls. Tablets and open foldables show every row.
