# Adaptive Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make KVN lay out correctly in phone landscape, on tablets and on open foldables by switching `MainScreen` to a two-pane shell at wide window widths and a side-by-side status pane at short heights, and by capping the secondary screens' content width.

**Architecture:** The window size class from `material3-adaptive`'s `currentWindowAdaptiveInfo()` is mapped by a pure function to a two-axis `LayoutMode` (Compact/Wide × Short/Regular). `MainScreen`'s sheet body and status column are extracted into `ServerListPanel` and `StatusPane` composables, and `MainScreen` composes one of two shells around them: the existing bar + modal sheet at compact width, or a `Row` of status pane and permanent server-list pane at wide width.

**Tech Stack:** Kotlin 2.4, Compose Multiplatform 1.12.0, `org.jetbrains.compose.material3.adaptive:adaptive` 1.3.0-beta02, kotlin-test, Android emulator (`adb emu rotate`).

**Spec:** `docs/superpowers/specs/2026-09-02-adaptive-layout-design.md`

**Status:** executed, PR https://github.com/AYastrebov/KVN/pull/5. The task
bodies below are the plan as written before implementation and are left
intact as that record; **read "Divergences" first** — several tasks were
carried out differently, and one whole feature was added mid-flight. The
spec has been rewritten to describe what shipped.

## Divergences

Where the code disagrees with a task below, the code is right.

1. **A Settings screen was added** (`screen/SettingsScreen.kt`, `Screen.Settings`
   in `App.kt`, `component/SettingsButton.kt`, `drawable/ic_settings.xml`).
   The DNS selector left the server panel for it, and the engine log moved
   behind it too, so the main screen has one corner icon instead of one for
   logs. `ServerListState` therefore carries no `dnsChoice` and
   `ServerListControls` no `onSetDnsChoice`; Task 3's signatures are stale.
   Back from Logs returns to Settings.
2. **The corner icon sits top-left, not top-right,** in both shells. At the
   top right it lands on the server pane in the wide shell and on the node
   bar's add button in the compact one.
3. **The pane is sized from available width, not by a fraction.**
   `min(420.dp, maxWidth - 280.dp)` under `BoxWithConstraints`, replacing
   Task 6's `fillMaxWidth(0.4f)` + `widthIn(max = 360.dp)`. The fraction gave
   a 700 dp foldable a 350 dp pane, which ellipsized the header title and
   wrapped server names mid-word. `WIDE_PANE_TOP_INSET` no longer exists: it
   was there to clear the logs button, which has moved.
4. **Parameter bundles multiplied.** detekt's `LongParameterList` allows 6 for
   a function and 7 for a constructor, both exclusive. `ServerListPanel` took
   `ServerListState` + `ServerListActions` + `ServerListControls`;
   `StatusPane` took `StatusReadout`; the shells took a `MainShell`;
   `CompactShell` takes the sheet as a slot so it never sees the sheet library.
   `ConfigRowActions` needed its own file for detekt's
   `MatchingDeclarationName`.
5. **`MainScreen` also shed its effects.** `rememberConnectionSeconds`,
   `rememberExitIpInfo`, `rememberBackgroundBrush` and `MainScreenSnackbars`
   were extracted, and `App`'s screen dispatch became `ScreenContent`, because
   the changed `MainScreen` signature un-anchored its detekt baseline entry.
   It ends at about 137 lines, still over the 60-line threshold and still
   baselined for `LongMethod`.
6. **The phase label shrinks at short height** (`titleLarge` instead of
   `headlineLarge`), which Task 5 did not anticipate: the read-out column is
   about 200 dp wide on a landscape phone and "Disconnected" wrapped.
7. **`contentWidth()` must precede `fillMaxSize()`,** not follow it as Task 7's
   snippet has it. `fillMaxSize` pins the minimum width to the parent's and a
   later `widthIn` cannot pull it back down. `SettingsScreen` is capped too.
8. **The list keeps `weight(1f, fill = false)`.** Task 6 changed it to
   `fill = true`; that let the list claim the modal sheet's whole height and
   the sheet opened full-screen over the status bar.
9. **Task 8 was folded into the Settings commit** rather than standing alone,
   because that commit is what changed `MainScreen`'s signature.
10. **Task 9's dp figures were transposed.** The Fold override is 700x841 dp
    and the tablet 800x1280 dp, not the reverse.
11. **One unrelated fix rides along:** two `LogFileStoreTest` names contained
    commas, which Kotlin/Native rejects, so `:shared:allTests` never compiled
    its iOS test target. Pre-existing on master; surfaced by running the
    documented full suite.

## Global Constraints

- Only the `adaptive` artifact is added; **not** `adaptive-layout` or `adaptive-navigation`. Version `1.3.0-beta02`, in `gradle/libs.versions.toml`.
- Layout is chosen from the window size class only: never from orientation, platform or device type.
- Breakpoints are the Material constants: `Wide` = width ≥ `WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND` (600 dp); `Short` = height < `WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND` (480 dp).
- Compact-width layout stays pixel-identical to today's phone-portrait screen.
- At wide width `NodeSelector`, the modal sheet, its state and the haze scrim are not composed; the **+ add** button moves into the panel header.
- No new baseline entries. `MainScreen`'s `LongMethod` / `CyclomaticComplexMethod` entries should become removable. Baselines are regenerated only by `./gradlew regenerateAnalysisBaselines`, and only after proving per-rule counts did not rise (CLAUDE.md, "Static analysis gate").
- Never commit with `--no-verify`. The pre-commit hook runs `ktlintCheck detekt`.
- Work on a feature branch (`feat/adaptive-layout`) in the main checkout, not a worktree — the Gradle build cache replays stale worktree paths into ktlint output (see memory `gradle-build-cache-stale-paths`).
- Every commit message ends with:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_012iXEdqoZVyFwp9JiLp8hZz
  ```

## File Structure

| File | Responsibility |
|------|----------------|
| `gradle/libs.versions.toml` | version + library entry for `material3-adaptive` |
| `sharedUI/build.gradle.kts` | adds the artifact to `commonMain` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/LayoutMode.kt` | **new** — `WidthMode`, `HeightMode`, `LayoutMode`, `layoutModeFor`, `rememberLayoutMode` |
| `sharedUI/src/commonTest/kotlin/com/github/kvn/layout/LayoutModeTest.kt` | **new** — corner and boundary tests for `layoutModeFor` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt` | **new** — header row, config list / empty state |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListState.kt` | **new** — what the panel draws |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListActions.kt` | **new** — `ServerListActions`, `ServerListControls` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigRowActions.kt` | **new** — its own file for detekt's `MatchingDeclarationName` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusReadout.kt` | **new** — what `StatusPane` draws |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/SettingsButton.kt` | **new** — renamed from `LogsButton`, gear icon |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/SettingsScreen.kt` | **new** — DNS selector and the way in to Logs |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/ContentWidth.kt` | **new** — `ContentMaxWidth`, `Modifier.contentWidth()` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/App.kt` | `Screen.Settings`, `ScreenContent` dispatch |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigListItem.kt` | **new** — `ConfigListItem`, `ConfigRowActions`, `SelectionIndicator`, `ConfigLabels` moved verbatim from `MainScreen.kt` |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/DnsChoiceSelector.kt` | **new** — `DnsChoiceSelector`, `DnsChoiceMenuState`, `DnsChoiceDropdown`, `DnsProviderMenuItem`, `CustomDnsFields` moved verbatim |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt` | **new** — phase label, power button, fixed-offset status slot, `DisconnectedHint`, `formatTime`; Regular and Short arrangements |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` | state + effects, then one of two shells |
| `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt`, `AddConfigScreen.kt`, `EditConfigScreen.kt`, `SettingsScreen.kt` | content width cap |
| `CLAUDE.md` | one paragraph on layout modes |

`ConnectionPhase` and `VpnState.phase` stay `internal` in `MainScreen.kt`; `internal` is module-wide, so `component/` sees them.

---

### Task 0: Branch

- [ ] **Step 1: Create the branch from an up-to-date master**

```bash
cd /Users/Andrey.Yastrebov/VibeCode/KRay
git checkout master && git pull --ff-only
git checkout -b feat/adaptive-layout
```

---

### Task 1: `LayoutMode` from the window size class

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `sharedUI/build.gradle.kts:77-105` (the `commonMain.dependencies` block)
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/LayoutMode.kt`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/layout/LayoutModeTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  enum class WidthMode { Compact, Wide }
  enum class HeightMode { Short, Regular }
  data class LayoutMode(val width: WidthMode, val height: HeightMode)
  fun layoutModeFor(sizeClass: WindowSizeClass): LayoutMode
  @Composable fun rememberLayoutMode(): LayoutMode
  ```

- [ ] **Step 1: Add the dependency**

In `gradle/libs.versions.toml`, under `[versions]` (next to `composeUnstyled = "2.9.0"`):

```toml
material3Adaptive = "1.3.0-beta02"
```

Under `[libraries]` (next to `compose-unstyled`):

```toml
material3-adaptive = { module = "org.jetbrains.compose.material3.adaptive:adaptive", version.ref = "material3Adaptive" }
```

In `sharedUI/build.gradle.kts`, inside `commonMain.dependencies { ... }`, after `implementation(libs.compose.unstyled)`:

```kotlin
implementation(libs.material3.adaptive)
```

- [ ] **Step 2: Verify the dependency resolves for every target**

Run: `./gradlew :sharedUI:dependencies --configuration iosArm64CompileKlibraries 2>&1 | grep -c 'material3.adaptive'`
Expected: a number ≥ 1 (the artifact and its `window-core` dependency). If 0, the version string is wrong; check `https://repo1.maven.org/maven2/org/jetbrains/compose/material3/adaptive/adaptive/maven-metadata.xml`.

- [ ] **Step 3: Write the failing test**

Create `sharedUI/src/commonTest/kotlin/com/github/kvn/layout/LayoutModeTest.kt`:

```kotlin
package com.github.kvn.layout

import androidx.window.core.layout.WindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

class LayoutModeTest {
    private fun mode(
        widthDp: Int,
        heightDp: Int,
    ) = layoutModeFor(WindowSizeClass(minWidthDp = widthDp, minHeightDp = heightDp))

    @Test
    fun phonePortraitIsCompactRegular() {
        assertEquals(LayoutMode(WidthMode.Compact, HeightMode.Regular), mode(411, 923))
    }

    @Test
    fun phoneLandscapeIsWideShort() {
        assertEquals(LayoutMode(WidthMode.Wide, HeightMode.Short), mode(923, 411))
    }

    @Test
    fun foldInnerScreenIsWideRegular() {
        assertEquals(LayoutMode(WidthMode.Wide, HeightMode.Regular), mode(841, 701))
    }

    @Test
    fun tinyWindowIsCompactShort() {
        assertEquals(LayoutMode(WidthMode.Compact, HeightMode.Short), mode(320, 400))
    }

    @Test
    fun widthBreakpointIsInclusiveAt600() {
        assertEquals(WidthMode.Compact, mode(599, 900).width)
        assertEquals(WidthMode.Wide, mode(600, 900).width)
    }

    @Test
    fun heightBreakpointIsInclusiveAt480() {
        assertEquals(HeightMode.Short, mode(900, 479).height)
        assertEquals(HeightMode.Regular, mode(900, 480).height)
    }
}
```

- [ ] **Step 4: Run it to verify it fails**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests '*LayoutModeTest*'`
Expected: compilation FAILS with `Unresolved reference 'layoutModeFor'` (and `LayoutMode`, `WidthMode`, `HeightMode`).

- [ ] **Step 5: Implement**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/LayoutMode.kt`:

```kotlin
package com.github.kvn.layout

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass

/** Whether the window is wide enough for the server list to sit beside the status pane. */
enum class WidthMode { Compact, Wide }

/** Whether the window is tall enough for the power button to sit above the status block. */
enum class HeightMode { Short, Regular }

/**
 * The two axes the screens lay out on. Derived from the window size class,
 * never from orientation, platform or device type: a tablet in portrait is
 * wide, a flip phone in landscape is a phone.
 */
data class LayoutMode(
    val width: WidthMode,
    val height: HeightMode,
)

/**
 * Material's medium breakpoints, collapsed to two values per axis: the app
 * has two layouts, not five. `Wide` is width ≥ 600 dp; `Short` is
 * height < 480 dp.
 */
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

/** The current window's [LayoutMode]; recomposes when the window crosses a breakpoint. */
@Composable
fun rememberLayoutMode(): LayoutMode = layoutModeFor(currentWindowAdaptiveInfo().windowSizeClass)
```

- [ ] **Step 6: Run the tests**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests '*LayoutModeTest*'`
Expected: `BUILD SUCCESSFUL`, 6 tests passed.

- [ ] **Step 7: Confirm the iOS target compiles with the new import**

Run: `./gradlew :sharedUI:compileKotlinIosSimulatorArm64`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 8: Gate and commit**

Run: `./gradlew ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`.

```bash
git add gradle/libs.versions.toml sharedUI/build.gradle.kts \
  sharedUI/src/commonMain/kotlin/com/github/kvn/layout/LayoutMode.kt \
  sharedUI/src/commonTest/kotlin/com/github/kvn/layout/LayoutModeTest.kt
git commit -m "feat(layout): LayoutMode from the window size class via material3-adaptive"
```

---

### Task 2: Move the row and DNS composables out of `MainScreen.kt`

Pure relocation, no behaviour change. Done first so the later extractions edit a smaller file.

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigListItem.kt`
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/DnsChoiceSelector.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` (lines ~760–980 DNS block, ~980–1055 and ~1112–1160 row block, by current numbering — re-read before cutting)

**Interfaces:**
- Produces (both become `internal` instead of `private`, so `ServerListPanel` in Task 3 can call them):
  ```kotlin
  internal data class ConfigRowActions(val onSelect: () -> Unit, val onEdit: () -> Unit, val onDelete: () -> Unit)
  @Composable internal fun ConfigListItem(config: SavedConfig, isSelected: Boolean, hideAddresses: Boolean, latency: LatencyResult, actions: ConfigRowActions)
  @Composable internal fun DnsChoiceSelector(current: DnsChoice, onSelect: (DnsChoice) -> Unit, modifier: Modifier = Modifier)
  ```

- [ ] **Step 1: Locate the blocks**

Run: `grep -nE '^(private |internal )?(fun|data class|@Composable)|^/\*\*' sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt`

Note the line of `@Composable` above `private fun DnsChoiceSelector(` and the line above `private data class ConfigRowActions(` — everything from the first through `CustomDnsFields`'s closing brace is the **DNS block**. `ConfigRowActions` through `ConfigListItem`'s closing brace, plus `SelectionIndicator` (with its `/** Orange check ... */` KDoc) and `ConfigLabels` to end of file, is the **row block**. `DisconnectedHint`, `formatTime`, `ConnectionPhase` and `VpnState.phase` sit between them and **stay** in `MainScreen.kt` for now.

- [ ] **Step 2: Create `DnsChoiceSelector.kt`**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/DnsChoiceSelector.kt` with `package com.github.kvn.component`, then paste the DNS block verbatim below the imports. Change `private fun DnsChoiceSelector` to `internal fun DnsChoiceSelector`. Leave the other four `private`. Imports: copy from `MainScreen.kt` every import the block uses (`FormField`, `LabelledDropdown`, `CustomDnsInput`, `CustomDnsType`, `DnsChoice`, `DnsProvider`, the `dns_*`/`doh_label` string resources, `ic_check`, and the Compose imports it references); drop the `com.github.kvn.component.` prefix on the three components since they are now siblings. Delete the block from `MainScreen.kt`.

- [ ] **Step 3: Create `ConfigListItem.kt`**

Same procedure for the row block into `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigListItem.kt`. `ConfigRowActions` and `ConfigListItem` become `internal`; `SelectionIndicator` and `ConfigLabels` stay `private`. It needs `LatencyBadge`, `SavedConfig`, `LatencyResult`, `configOrNull`, `displayNameMasked`, `removedProtocolReason`, `maskAddress`, `VpnOrange`, the `edit`/`delete` strings and `ic_edit`/`ic_delete`/`ic_check` drawables.

- [ ] **Step 4: Compile and prune unused imports in `MainScreen.kt`**

Run: `./gradlew :sharedUI:compileAndroidMain`
Expected: `BUILD SUCCESSFUL`. Then:

Run: `./gradlew :sharedUI:ktlintCommonMainSourceSetCheck`
Expected: failures listing only `no-unused-imports` in `MainScreen.kt`. Delete each listed import by hand (do **not** run a bare `ktlintFormat`; it rewrites unrelated files — memory `ktlintformat-is-project-wide`). Re-run until clean.

- [ ] **Step 5: Check detekt's per-file MagicNumber IDs did not move**

The detekt baseline keys `MagicNumber` by file (`MainScreen.kt$3600`, `MainScreen.kt$60`, `MainScreen.kt$0xFFB8B5B0`). None of those literals are in the moved blocks, so:

Run: `./gradlew ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`. If detekt reports a `MagicNumber` in the new files, that literal came with the block — replace it with a named `private const val` in the new file rather than baselining.

- [ ] **Step 6: Run the UI module tests and commit**

Run: `./gradlew :sharedUI:testAndroidHostTest`
Expected: `BUILD SUCCESSFUL`.

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigListItem.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/component/DnsChoiceSelector.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt
git commit -m "refactor(ui): move the server row and DNS selector composables out of MainScreen"
```

---

### Task 3: `ServerListPanel`

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` (the `Sheet { ... }` content lambda)

**Interfaces:**
- Consumes: `ConfigListItem`, `ConfigRowActions`, `DnsChoiceSelector` (Task 2).
- Produces:
  ```kotlin
  class ServerListActions(
      val onSelect: (String) -> Unit, val onEdit: (String) -> Unit, val onDelete: (String) -> Unit,
      val onAdd: () -> Unit, val onRefreshLatency: () -> Unit, val onToggleHideAddresses: () -> Unit,
      val onToggleSortByLatency: () -> Unit, val onSetDnsChoice: (DnsChoice) -> Unit,
  )
  @Composable fun ServerListPanel(
      configs: List<SavedConfig>, selectedConfigId: String?, latencyByConfigId: Map<String, LatencyResult>,
      hideAddresses: Boolean, sortByLatency: Boolean, canRefreshLatency: Boolean, dnsChoice: DnsChoice,
      actions: ServerListActions, showAddButton: Boolean, modifier: Modifier = Modifier,
  )
  ```

- [ ] **Step 1: Write the panel**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt`:

```kotlin
package com.github.kvn.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.LatencyResult
import com.github.kvn.viewmodel.SavedConfig
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.ic_add
import kvn.sharedui.generated.resources.ic_refresh
import kvn.sharedui.generated.resources.ic_swap_vert
import kvn.sharedui.generated.resources.ic_visibility
import kvn.sharedui.generated.resources.ic_visibility_off
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.refresh_latency
import kvn.sharedui.generated.resources.select_server
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.sort_by_latency
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * Everything the server list can do, bundled so the panel and both of its
 * hosts keep readable signatures. Dismissal is not in here: the compact
 * shell wraps [onSelect]/[onEdit] to also hide its sheet, the wide pane
 * passes them straight through.
 */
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

/**
 * The server list with its header controls and the DNS selector. Hosted in
 * the modal sheet at compact width and as a permanent pane at wide width;
 * the panel itself does not know which.
 *
 * @param configs already in display order (the caller applies latency sort).
 * @param showAddButton true in the wide pane, where the [NodeSelector] bar
 *   that normally carries the add button is not composed.
 */
@Composable
fun ServerListPanel(
    configs: List<SavedConfig>,
    selectedConfigId: String?,
    latencyByConfigId: Map<String, LatencyResult>,
    hideAddresses: Boolean,
    sortByLatency: Boolean,
    canRefreshLatency: Boolean,
    dnsChoice: DnsChoice,
    actions: ServerListActions,
    showAddButton: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        PanelHeader(
            hideAddresses = hideAddresses,
            sortByLatency = sortByLatency,
            canRefreshLatency = canRefreshLatency,
            showAddButton = showAddButton,
            actions = actions,
        )

        Spacer(Modifier.height(12.dp))

        if (configs.isEmpty()) {
            Text(
                text = stringResource(Res.string.no_servers),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = 24.dp, vertical = 32.dp)
                        .fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        } else {
            LazyColumn(
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                itemsIndexed(
                    items = configs,
                    key = { _, config -> config.id },
                ) { _, config ->
                    ConfigListItem(
                        config = config,
                        isSelected = config.id == selectedConfigId,
                        hideAddresses = hideAddresses,
                        latency = latencyByConfigId[config.id] ?: LatencyResult.NotMeasured,
                        actions =
                            ConfigRowActions(
                                onSelect = { actions.onSelect(config.id) },
                                onEdit = { actions.onEdit(config.id) },
                                onDelete = { actions.onDelete(config.id) },
                            ),
                    )
                }
            }
        }

        DnsChoiceSelector(
            current = dnsChoice,
            onSelect = actions.onSetDnsChoice,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(24.dp))
    }
}

/** Title plus the refresh / hide-addresses / sort toggles, and the add button in the wide pane. */
@Composable
private fun PanelHeader(
    hideAddresses: Boolean,
    sortByLatency: Boolean,
    canRefreshLatency: Boolean,
    showAddButton: Boolean,
    actions: ServerListActions,
) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(Res.string.select_server),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        IconButton(onClick = actions.onRefreshLatency, enabled = canRefreshLatency) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_refresh),
                contentDescription = stringResource(Res.string.refresh_latency),
            )
        }
        IconButton(onClick = actions.onToggleHideAddresses) {
            Icon(
                imageVector =
                    vectorResource(
                        if (hideAddresses) Res.drawable.ic_visibility_off else Res.drawable.ic_visibility,
                    ),
                contentDescription =
                    stringResource(
                        if (hideAddresses) Res.string.show_addresses else Res.string.hide_addresses,
                    ),
                tint = if (hideAddresses) accent else muted,
            )
        }
        IconButton(onClick = actions.onToggleSortByLatency) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_swap_vert),
                contentDescription = stringResource(Res.string.sort_by_latency),
                tint = if (sortByLatency) accent else muted,
            )
        }
        if (showAddButton) {
            IconButton(onClick = actions.onAdd) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_add),
                    contentDescription = stringResource(Res.string.add_server),
                    tint = accent,
                )
            }
        }
    }
}
```

- [ ] **Step 2: Use it from the sheet in `MainScreen.kt`**

Inside the `Sheet(modifier = Modifier.fillMaxWidth()) { ... }` lambda, keep the outer `Column` with the shadow/background/`padding(top = 12.dp)`, the `DragIndication` and the `Spacer(Modifier.height(16.dp))`. Replace everything after that spacer (the header `Row`, the `if (configs.isEmpty())` block, `DnsChoiceSelector`, and the trailing `Spacer(Modifier.height(24.dp))`) with:

```kotlin
ServerListPanel(
    configs = displayedConfigs,
    selectedConfigId = selectedConfig?.id,
    latencyByConfigId = latencyByConfigId,
    hideAddresses = hideAddresses,
    sortByLatency = sortByLatency,
    canRefreshLatency = canRefreshLatency,
    dnsChoice = dnsChoice,
    actions =
        ServerListActions(
            onSelect = { id ->
                viewModel.selectConfig(id)
                sheetState.targetDetent = SheetDetent.Hidden
            },
            onEdit = { id ->
                sheetState.targetDetent = SheetDetent.Hidden
                onEditConfig(id)
            },
            onDelete = viewModel::deleteConfig,
            onAdd = onAddConfig,
            onRefreshLatency = viewModel::refreshLatency,
            onToggleHideAddresses = viewModel::toggleHideAddresses,
            onToggleSortByLatency = viewModel::toggleSortByLatency,
            onSetDnsChoice = viewModel::setDnsChoice,
        ),
    showAddButton = false,
)
```

Then remove the now-unused imports from `MainScreen.kt` (`LazyColumn`, `itemsIndexed`, `IconButton`, `Icon`, `ic_refresh`, `ic_swap_vert`, `ic_visibility`, `ic_visibility_off`, `refresh_latency`, `sort_by_latency`, `no_servers`, `select_server`, and any others `ktlintCommonMainSourceSetCheck` lists). `show_addresses`/`hide_addresses` are still used by `revealLabel`; keep them.

- [ ] **Step 3: Compile, gate, test**

Run: `./gradlew :sharedUI:testAndroidHostTest ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 4: Check on the emulator that the sheet is unchanged**

```bash
./gradlew :androidApp:installDebug
adb -s emulator-5554 shell am start -n com.github.kvn/.MainActivity
```
Tap the ▲ button in the bottom bar (or the node name). Expected: same sheet as before — title, three icons (no + icon), list, DNS row. Select a row: the sheet closes. Take a screenshot into the scratchpad for the PR.

- [ ] **Step 5: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt
git commit -m "refactor(ui): extract ServerListPanel from the MainScreen sheet"
```

---

### Task 4: `StatusPane` (Regular arrangement, behaviour-preserving)

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` (the content `Column` that starts with `Spacer(Modifier.height(60.dp))`; `DisconnectedHint`; `formatTime`)

**Interfaces:**
- Consumes: `ConnectionPhase`, `VpnState.phase` (internal, `MainScreen.kt`); `HeightMode` (Task 1); `PowerButton`, `PingLine`, `rememberTunnelPing`, `TrafficLine`, `TrafficDirection`, `rememberTrafficRates`, `PublicIpInfo`, `maskAddress`.
- Produces:
  ```kotlin
  @Composable fun StatusPane(
      vpnState: VpnState, phase: ConnectionPhase, connectionSeconds: Long, ipInfo: PublicIpInfo?,
      hideAddresses: Boolean, heightMode: HeightMode, onPowerClick: () -> Unit, onToggleHideAddresses: () -> Unit,
      modifier: Modifier = Modifier,
  )
  ```

- [ ] **Step 1: Create `StatusPane.kt` with the Regular arrangement**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt`. Move these from `MainScreen.kt` **verbatim**: the `AnimatedContent { Text(...) }` phase label, the `Box(Modifier.height(180.dp).fillMaxWidth()) { ... }` status slot with its four pinned Columns, `DisconnectedHint`, and `formatTime`. Split them into the composables below (the bodies are the moved code; only the wrapping changes):

```kotlin
package com.github.kvn.component

// imports: the animation, layout, material3, runtime, ui imports the moved
// code uses (copy from MainScreen.kt), plus:
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.maskAddress
import com.github.kvn.layout.HeightMode
import com.github.kvn.net.PublicIpInfo
import com.github.kvn.screen.ConnectionPhase
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.error
import kvn.sharedui.generated.resources.hide_addresses
import kvn.sharedui.generated.resources.show_addresses
import kvn.sharedui.generated.resources.tap_to_connect

/** Height of the status slot: 120 dp of timer / IP / country, then two ~22 dp traffic rows. */
private val STATUS_SLOT_HEIGHT = 180.dp
private val IP_BLOCK_TOP = 44.dp
private val TRAFFIC_BLOCK_TOP = 120.dp
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600

/**
 * Phase label, power button and the connected-state read-out. Two
 * arrangements, chosen by [heightMode]: a centred column when the window is
 * tall enough, a row (button beside the read-out) when it is not — 220 dp
 * of button plus 180 dp of read-out never fits a phone held sideways.
 */
@Composable
fun StatusPane(
    vpnState: VpnState,
    phase: ConnectionPhase,
    connectionSeconds: Long,
    ipInfo: PublicIpInfo?,
    hideAddresses: Boolean,
    heightMode: HeightMode,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (heightMode) {
        HeightMode.Regular ->
            Column(
                modifier = modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(60.dp))
                PhaseLabel(phase)
                Spacer(Modifier.weight(1f))
                PowerButton(state = vpnState, onClick = onPowerClick)
                Spacer(Modifier.height(24.dp))
                StatusSlot(
                    vpnState = vpnState,
                    phase = phase,
                    connectionSeconds = connectionSeconds,
                    ipInfo = ipInfo,
                    hideAddresses = hideAddresses,
                    onToggleHideAddresses = onToggleHideAddresses,
                )
                Spacer(Modifier.weight(1f))
            }
        HeightMode.Short -> ShortStatusPane(/* Task 5 */)
    }
}

/** The phase name, cross-faded on change. Keyed on the phase, not the state — see ConnectionPhase. */
@Composable
private fun PhaseLabel(phase: ConnectionPhase) {
    // moved verbatim: the AnimatedContent(targetState = phase, ...) { labelPhase -> Text(...) } block
}

/**
 * Fixed-height slot below the power button. Reserving the space here, instead
 * of letting the AnimatedVisibility children grow and shrink the column, keeps
 * the power button from jumping every time the timer/IP/hint appears or
 * disappears. Each section is its own one-child Column pinned to TopCenter at
 * a fixed offset, so one section's visibility transition never shifts another.
 */
@Composable
private fun StatusSlot(
    vpnState: VpnState,
    phase: ConnectionPhase,
    connectionSeconds: Long,
    ipInfo: PublicIpInfo?,
    hideAddresses: Boolean,
    onToggleHideAddresses: () -> Unit,
) {
    val isConnectedOrDisconnecting = vpnState is VpnState.Connected || vpnState == VpnState.Disconnecting
    val revealLabel = stringResource(if (hideAddresses) Res.string.show_addresses else Res.string.hide_addresses)
    Box(modifier = Modifier.height(STATUS_SLOT_HEIGHT).fillMaxWidth()) {
        // moved verbatim: timer Column, IP Column (padding(top = IP_BLOCK_TOP)),
        // traffic Column (padding(top = TRAFFIC_BLOCK_TOP)), DisconnectedHint.
        // Inside the IP block replace `viewModel.toggleHideAddresses()` with
        // `onToggleHideAddresses()`.
    }
}

// DisconnectedHint: moved verbatim, stays private.

private fun formatTime(totalSeconds: Long): String {
    val hours = totalSeconds / SECONDS_PER_HOUR
    val minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return "${hours.toString().padStart(2, '0')}:" +
        "${minutes.toString().padStart(2, '0')}:" +
        seconds.toString().padStart(2, '0')
}
```

For this task, make the `HeightMode.Short` branch call the Regular column too (`HeightMode.Regular, HeightMode.Short -> Column(...)`); Task 5 splits it. The `3600`/`60` literals become the named constants above because detekt's `MagicNumber` baseline entries are keyed by file (`MainScreen.kt$3600`) and would not follow the move; delete nothing from the baseline by hand — the stale entries are cleaned in Task 8.

- [ ] **Step 2: Call it from `MainScreen.kt`**

Replace the whole content `Column` (from `Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp), ...` through its closing brace after the last `Spacer(Modifier.weight(1f))`) with:

```kotlin
val onPowerClick = {
    when (vpnState) {
        VpnState.Disconnected, is VpnState.Error -> {
            val current = selectedConfig
            if (current == null) {
                coroutineScope.launch { snackbarHostState.showSnackbar(noConfigMessage) }
            } else {
                vpnController.start(current.shareLink, dnsChoice)
            }
        }
        is VpnState.Connected -> vpnController.stop()
        VpnState.Connecting, VpnState.Disconnecting -> Unit
    }
}

StatusPane(
    vpnState = vpnState,
    phase = phase,
    connectionSeconds = connectionSeconds,
    ipInfo = ipInfo,
    hideAddresses = hideAddresses,
    heightMode = HeightMode.Regular,
    onPowerClick = onPowerClick,
    onToggleHideAddresses = viewModel::toggleHideAddresses,
    modifier =
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp),
)
```

Delete `revealLabel` from `MainScreen.kt` (it moved into `StatusSlot`), `DisconnectedHint`, `formatTime`, and the unused imports ktlint lists. Keep `ConnectionPhase` and `VpnState.phase` where they are.

- [ ] **Step 3: Compile, gate, test**

Run: `./gradlew :sharedUI:testAndroidHostTest ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`. detekt may now report `LongMethod`/`CyclomaticComplexMethod` on `MainScreen` as *no longer* baselined-but-present — that is fine (the baseline entry is simply unused). If it reports `LongMethod` on `StatusSlot`, the moved Box is over 60 lines: extract the IP block into `private fun ExitIpBlock(info: PublicIpInfo, hideAddresses: Boolean, revealLabel: String, onToggle: () -> Unit)` and the traffic block into `private fun TrafficBlock(vpnState: VpnState)`, each holding the moved code.

- [ ] **Step 4: Emulator check, portrait**

```bash
./gradlew :androidApp:installDebug
adb -s emulator-5554 shell am start -n com.github.kvn/.MainActivity
adb -s emulator-5554 exec-out screencap -p > "$SCRATCH/t4_portrait.png"
```
Compare against the portrait screenshot from the start of the session: the label, power button and hint must sit at the same positions. Tap connect with the IONOS Hysteria2 config, wait for the IP to load, screenshot again; timer, IP/country and traffic rows must appear at their usual offsets. Disconnect.

- [ ] **Step 5: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt
git commit -m "refactor(ui): extract StatusPane from MainScreen"
```

---

### Task 5: `StatusPane` Short arrangement

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt`

**Interfaces:**
- Consumes/produces: unchanged `StatusPane` signature (Task 4); the `HeightMode.Short` branch gets its own body.

- [ ] **Step 1: Implement the row arrangement**

In `StatusPane`, replace the `HeightMode.Short` branch with `HeightMode.Short -> ShortStatusPane(...)` passing every parameter through, and add:

```kotlin
/**
 * Landscape phone: the power button on the left, the label and read-out
 * on the right, both vertically centred. The read-out keeps the same
 * fixed-offset slot as the tall arrangement, so IP and traffic loading do
 * not move the timer.
 */
@Composable
private fun ShortStatusPane(
    vpnState: VpnState,
    phase: ConnectionPhase,
    connectionSeconds: Long,
    ipInfo: PublicIpInfo?,
    hideAddresses: Boolean,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(32.dp),
    ) {
        PowerButton(state = vpnState, onClick = onPowerClick)
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PhaseLabel(phase)
            Spacer(Modifier.height(16.dp))
            StatusSlot(
                vpnState = vpnState,
                phase = phase,
                connectionSeconds = connectionSeconds,
                ipInfo = ipInfo,
                hideAddresses = hideAddresses,
                onToggleHideAddresses = onToggleHideAddresses,
            )
        }
    }
}
```

`StatusSlot`'s `Box` already uses `fillMaxWidth()`, so it takes the Column's width; its `TopCenter` anchors centre the read-out under the label.

- [ ] **Step 2: Gate**

Run: `./gradlew :sharedUI:compileAndroidMain ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Commit** (visual check comes in Task 6, once `MainScreen` selects the mode)

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/StatusPane.kt
git commit -m "feat(ui): side-by-side StatusPane arrangement for short windows"
```

---

### Task 6: Two shells in `MainScreen`

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt`

**Interfaces:**
- Consumes: `rememberLayoutMode`, `WidthMode`, `HeightMode` (Task 1); `ServerListPanel`, `ServerListActions` (Task 3); `StatusPane` (Task 4).
- Produces: `MainScreen` signature unchanged.

- [ ] **Step 1: Read the mode and hoist the shared pieces**

After `val sheetState = rememberModalBottomSheetState(...)` add:

```kotlin
val layoutMode = rememberLayoutMode()

// A sheet left open before rotating into the wide layout would reappear,
// still expanded, on rotating back — over a screen whose list has since
// been a pane. Hide it whenever the pane takes over.
LaunchedEffect(layoutMode.width) {
    if (layoutMode.width == WidthMode.Wide) sheetState.targetDetent = SheetDetent.Hidden
}

val panelActions =
    ServerListActions(
        onSelect = { id ->
            viewModel.selectConfig(id)
            sheetState.targetDetent = SheetDetent.Hidden
        },
        onEdit = { id ->
            sheetState.targetDetent = SheetDetent.Hidden
            onEditConfig(id)
        },
        onDelete = viewModel::deleteConfig,
        onAdd = onAddConfig,
        onRefreshLatency = viewModel::refreshLatency,
        onToggleHideAddresses = viewModel::toggleHideAddresses,
        onToggleSortByLatency = viewModel::toggleSortByLatency,
        onSetDnsChoice = viewModel::setDnsChoice,
    )
```

Setting the detent on a sheet that is not composed is harmless, so one `panelActions` serves both shells. Replace the inline `ServerListActions(...)` in the sheet (Task 3, Step 2) with `actions = panelActions`.

- [ ] **Step 2: Split the root `Box` body into two shells**

Inside the root `Box(modifier = Modifier.fillMaxSize().hazeSource(hazeState))`, keep the background `Box` and `LogsButton` at the top, then:

```kotlin
when (layoutMode.width) {
    WidthMode.Compact ->
        CompactShell(
            // the existing StatusPane call (heightMode = layoutMode.height),
            // SnackbarHost, NodeSelector, UnstyledModalBottomSheet — moved
            // verbatim into this private composable
        )
    WidthMode.Wide ->
        WideShell(
            // below
        )
}
```

Because `MainScreen` already has many locals, pass them explicitly. Define at file level:

```kotlin
/** Phone portrait: status column, snackbar, bottom bar, and the server list in a modal sheet. */
@Composable
private fun BoxScope.CompactShell(
    vpnState: VpnState,
    phase: ConnectionPhase,
    connectionSeconds: Long,
    ipInfo: PublicIpInfo?,
    hideAddresses: Boolean,
    heightMode: HeightMode,
    selectedConfig: SavedConfig?,
    snackbarHostState: SnackbarHostState,
    sheetState: ModalBottomSheetState,
    hazeState: HazeState,
    scrimHazeStyle: HazeStyle,
    onPowerClick: () -> Unit,
    onAddConfig: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    panel: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var nodeSelectorHeightDp by remember { mutableStateOf(0.dp) }

    StatusPane(
        vpnState = vpnState,
        phase = phase,
        connectionSeconds = connectionSeconds,
        ipInfo = ipInfo,
        hideAddresses = hideAddresses,
        heightMode = heightMode,
        onPowerClick = onPowerClick,
        onToggleHideAddresses = onToggleHideAddresses,
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp),
    )

    // existing SnackbarHost (padding(bottom = nodeSelectorHeightDp + 8.dp))
    // existing NodeSelector (onNodeClick = { sheetState.targetDetent = SheetDetent.FullyExpanded }, onAddClick = onAddConfig)
    // existing UnstyledModalBottomSheet { Sheet { Column { DragIndication; Spacer(16.dp); panel() } } }
}

/** Wide window: status pane on the left, the server list as a permanent pane on the right. */
@Composable
private fun BoxScope.WideShell(
    vpnState: VpnState,
    phase: ConnectionPhase,
    connectionSeconds: Long,
    ipInfo: PublicIpInfo?,
    hideAddresses: Boolean,
    heightMode: HeightMode,
    snackbarHostState: SnackbarHostState,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    panel: @Composable () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
            StatusPane(
                vpnState = vpnState,
                phase = phase,
                connectionSeconds = connectionSeconds,
                ipInfo = ipInfo,
                hideAddresses = hideAddresses,
                heightMode = heightMode,
                onPowerClick = onPowerClick,
                onToggleHideAddresses = onToggleHideAddresses,
                modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            )
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            )
        }
        Column(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(WIDE_PANE_MAX_FRACTION)
                    .widthIn(max = WIDE_PANE_WIDTH)
                    .padding(top = 16.dp, end = 16.dp, bottom = 16.dp)
                    .shadow(elevation = 24.dp, shape = WIDE_PANE_SHAPE, clip = false)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, WIDE_PANE_SHAPE)
                    .padding(top = 16.dp),
        ) {
            panel()
        }
    }
}

private val WIDE_PANE_WIDTH = 360.dp
private const val WIDE_PANE_MAX_FRACTION = 0.4f
private val WIDE_PANE_SHAPE = RoundedCornerShape(24.dp)
```

`fillMaxWidth(0.4f)` then `widthIn(max = 360.dp)` yields "360 dp, but never more than 40 % of the row". The `LogsButton` stays outside the `Row`, aligned `TopEnd` over the pane; if it overlaps the panel title on the tablet, give the pane `padding(top = 56.dp)` instead of 16 dp.

The `panel` lambda is:

```kotlin
val panel: @Composable () -> Unit = {
    ServerListPanel(
        configs = displayedConfigs,
        selectedConfigId = selectedConfig?.id,
        latencyByConfigId = latencyByConfigId,
        hideAddresses = hideAddresses,
        sortByLatency = sortByLatency,
        canRefreshLatency = canRefreshLatency,
        dnsChoice = dnsChoice,
        actions = panelActions,
        showAddButton = layoutMode.width == WidthMode.Wide,
    )
}
```

`ServerListPanel`'s list is a `LazyColumn` without a height constraint; inside the wide pane's `Column` it must not push the DNS selector off the bottom. In `ServerListPanel`, give the `LazyColumn` `modifier = Modifier.weight(1f, fill = false).padding(horizontal = 16.dp)` — `ColumnScope.weight` with `fill = false` lets a short list stay short (the sheet case) while a long one yields to the DNS row. The sheet's `Column` is also a `Column`, so the same modifier is valid there.

- [ ] **Step 3: Compile and gate**

Run: `./gradlew :sharedUI:testAndroidHostTest ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`. If detekt flags `LongParameterList` on either shell, bundle the five status inputs into `private data class StatusInputs(val vpnState: VpnState, val phase: ConnectionPhase, val connectionSeconds: Long, val ipInfo: PublicIpInfo?, val hideAddresses: Boolean)` and pass that.

- [ ] **Step 4: Emulator — phone, both orientations**

```bash
E="adb -s emulator-5554"
./gradlew :androidApp:installDebug
adb -s emulator-5554 shell am start -n com.github.kvn/.MainActivity
adb -s emulator-5554 emu rotate      # to landscape
adb -s emulator-5554 exec-out screencap -p > "$SCRATCH/t6_phone_land_idle.png"
```
Expected in landscape: power button fully visible on the left half, phase label to its right, "Tap to connect" hint under the label, server list pane on the right with a **+** icon in its header, no bottom bar. Connect (tap the power button), wait ~10 s, screenshot `t6_phone_land_connected.png`: timer, ping, IP/country, two traffic rows all visible beside the button. Tap the pane's eye icon: IP masks. Rotate back (`adb -s emulator-5554 emu rotate` three more times returns to portrait): the compact layout, bar and sheet behave as before. Open the sheet, rotate to landscape, rotate back: the sheet is closed.

- [ ] **Step 5: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/component/ServerListPanel.kt
git commit -m "feat(ui): two-pane MainScreen at wide widths, short status pane in landscape"
```

---

### Task 7: Width cap on the secondary screens

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt:68-105`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/AddConfigScreen.kt:132-138`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/EditConfigScreen.kt:49-55`
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/ContentWidth.kt`

- [ ] **Step 1: One modifier, one constant**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/layout/ContentWidth.kt`:

```kotlin
package com.github.kvn.layout

import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Widest a form or reading column gets before it is centred instead of stretched. */
val ContentMaxWidth = 640.dp

/** Caps a column's width at [ContentMaxWidth]; the parent must centre it. */
fun Modifier.contentWidth(): Modifier = widthIn(max = ContentMaxWidth)
```

- [ ] **Step 2: Add and Edit screens**

In `AddConfigScreen.kt`, the content `Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp).verticalScroll(...))` becomes a centring wrapper plus the capped column:

```kotlin
Box(
    modifier = Modifier.fillMaxSize().padding(padding),
    contentAlignment = Alignment.TopCenter,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .contentWidth()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
    ) {
        // unchanged body
    }
}
```

Same edit in `EditConfigScreen.kt`. Add the `Box`, `Alignment` and `com.github.kvn.layout.contentWidth` imports.

- [ ] **Step 3: Logs screen — cap the caution and actions, not the log text**

In `LogsScreen.kt`, leave the log `Text` as it is (full width; a wrapped log line is harder to read than a wide one). Wrap the caution `Text` and `LogActions` together:

```kotlin
Column(
    modifier = Modifier.fillMaxWidth().contentWidth().align(Alignment.CenterHorizontally),
) {
    Text(/* logs_share_caution, unchanged */)
    LogActions(/* unchanged */)
}
```

(`align` is a `ColumnScope` modifier; the outer `Column` provides it.)

- [ ] **Step 4: Gate, emulator**

Run: `./gradlew :sharedUI:compileAndroidMain ktlintCheck detekt`
Expected: `BUILD SUCCESSFUL`.

Install, rotate to landscape, open Logs (top-right icon) and screenshot; open **+** in the pane → Manual entry → screenshot the Add form; back, tap a row's edit icon → screenshot Edit. Expected: fields no wider than 640 dp (≈1680 px at 420 dpi — i.e. visibly centred with margins on the 2424 px width), Logs actions centred, log text full width. Portrait: no visible change.

- [ ] **Step 5: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/layout/ContentWidth.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/AddConfigScreen.kt \
  sharedUI/src/commonMain/kotlin/com/github/kvn/screen/EditConfigScreen.kt
git commit -m "feat(ui): centre and cap form and log-action width on wide windows"
```

---

### Task 8: Retire the stale baseline entries

**Files:**
- Modify: `sharedUI/config/baselines/detekt-baseline-metadataCommonMain.xml` (via the Gradle task only)

- [ ] **Step 1: Prove the counts did not rise**

```bash
./gradlew detekt --rerun-tasks 2>&1 | tail -5
grep -c '<ID>' sharedUI/config/baselines/detekt-baseline-metadataCommonMain.xml
```
Expected: detekt green. Then, for the entries that should now be dead — `LongMethod:MainScreen.kt$...`, `CyclomaticComplexMethod:MainScreen.kt$...`, `MagicNumber:MainScreen.kt$3600`, `MagicNumber:MainScreen.kt$60` — confirm the code they pointed at is gone: `grep -n '3600' sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` prints nothing.

- [ ] **Step 2: Regenerate and diff**

```bash
./gradlew regenerateAnalysisBaselines
git diff --stat sharedUI/config/baselines/
git diff sharedUI/config/baselines/detekt-baseline-metadataCommonMain.xml
```
Expected: only removals in the detekt baseline (the four entries above, possibly more that the smaller `MainScreen` no longer trips). **If any line is added**, that is new debt introduced by Tasks 2–7: `git checkout sharedUI/config/baselines/`, fix the finding in code, and repeat. For the ktlint baseline, compare with positions stripped:

```bash
for f in HEAD:sharedUI/config/baselines/ktlint-baseline.xml sharedUI/config/baselines/ktlint-baseline.xml; do
  git show "$f" 2>/dev/null || cat "$f"; done >/dev/null
diff <(git show HEAD:sharedUI/config/baselines/ktlint-baseline.xml | sed -E 's/ (line|column)="[0-9]+"//g' | sort) \
     <(sed -E 's/ (line|column)="[0-9]+"//g' sharedUI/config/baselines/ktlint-baseline.xml | sort)
```
Expected: empty, or only `<` lines (removals).

- [ ] **Step 3: Commit the paydown on its own**

```bash
git add sharedUI/config/baselines/
git commit -m "chore(lint): retire MainScreen baseline entries made obsolete by the extraction"
```

---

### Task 9: Wide/regular check without new AVDs

No foldable or tablet emulators are created. The wide/regular shell is checked
on the running Pixel emulator by overriding its display size and density with
`wm`, which the emulator honours live; the app is restarted so the window
picks the new metrics up.

**Files:** none in the repo. Screenshots go to the scratchpad and the PR.

- [ ] **Step 1: Fold inner-screen metrics (841×701 dp)**

```bash
S=emulator-5554
adb -s $S shell wm size 1840x2208 && adb -s $S shell wm density 420
adb -s $S shell am force-stop com.github.kvn
adb -s $S shell am start -n com.github.kvn/.MainActivity; sleep 3
adb -s $S exec-out screencap -p > "$SCRATCH/fold_portrait_main.png"
adb -s $S emu rotate; sleep 2
adb -s $S exec-out screencap -p > "$SCRATCH/fold_landscape_main.png"
```
Expected in **both** orientations: the wide/regular shell — status Column on the left (label above the button, read-out below it), the server-list pane on the right no wider than 40 %, a **+** in the pane header, no bottom bar. Open Logs and the Add form once each: content centred at ≤ 640 dp.

- [ ] **Step 2: Tablet metrics (1280×800 dp)**

```bash
adb -s $S emu rotate; adb -s $S emu rotate; adb -s $S emu rotate   # back to portrait
adb -s $S shell wm size 1600x2560 && adb -s $S shell wm density 320
adb -s $S shell am force-stop com.github.kvn
adb -s $S shell am start -n com.github.kvn/.MainActivity; sleep 3
adb -s $S exec-out screencap -p > "$SCRATCH/tablet_portrait_main.png"
adb -s $S emu rotate; sleep 2
adb -s $S exec-out screencap -p > "$SCRATCH/tablet_landscape_main.png"
```
Same expectations as Step 1. The pane must hit the 360 dp cap here rather than the 40 % cap.

- [ ] **Step 3: Restore the Pixel and record**

```bash
adb -s $S shell wm size reset && adb -s $S shell wm density reset
adb -s $S emu rotate; adb -s $S emu rotate; adb -s $S emu rotate
adb -s $S shell am force-stop com.github.kvn
```
Any failing cell is fixed in the task that owns the layout (6 or 7) before moving on.

---

### Task 10: Document and finish

**Files:**
- Modify: `CLAUDE.md` (Key Technical Decisions list)

- [ ] **Step 1: Add the layout decision to CLAUDE.md**

After the **Kermit** bullet in "Key Technical Decisions", add:

```markdown
- **Adaptive layout by window size class** — `rememberLayoutMode()` in
  `sharedUI/.../layout/LayoutMode.kt` maps `currentWindowAdaptiveInfo()`
  (`material3-adaptive`, common code, so iOS and desktop get it for free) to
  `WidthMode` (Wide ≥ 600 dp) × `HeightMode` (Short < 480 dp). `MainScreen`
  composes a bar + modal sheet at compact width and a two-pane status | server
  list `Row` at wide width; `StatusPane` goes side-by-side at short height.
  Never branch on orientation, platform or device type; hinge postures are
  out of scope. Forms cap at `ContentMaxWidth` (640 dp).
```

- [ ] **Step 2: Full gate and commit**

```bash
./gradlew :androidApp:assembleDebug :sharedUI:testAndroidHostTest :sharedUI:compileKotlinIosSimulatorArm64 ktlintCheck detekt
git add CLAUDE.md
git commit -m "docs: record the adaptive layout decision"
```

- [ ] **Step 3: Finish the branch**

Use `superpowers:finishing-a-development-branch`. Base branch is `master`. The PR description lists the emulator matrix with the screenshots from Tasks 6, 7 and 9 and ends with:

```
🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_012iXEdqoZVyFwp9JiLp8hZz
```
