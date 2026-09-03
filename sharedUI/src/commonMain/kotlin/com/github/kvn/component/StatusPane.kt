package com.github.kvn.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.kvn.layout.HeightMode
import com.github.kvn.screen.ConnectionPhase
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.connected
import kvn.sharedui.generated.resources.connecting
import kvn.sharedui.generated.resources.disconnected
import kvn.sharedui.generated.resources.disconnecting
import kvn.sharedui.generated.resources.error
import org.jetbrains.compose.resources.stringResource

/** Clears the status bar and the settings button in the tall arrangement. */
private val TALL_TOP_SPACE = 60.dp

/** Between the power button and the read-out when they sit side by side. */
private val SHORT_PANE_GAP = 24.dp

/** Between the power button and the read-out when the read-out sits under it. */
private val TALL_PANE_GAP = 24.dp

/** Between the phase label and whatever follows it. */
private val PHASE_LABEL_GAP = 16.dp

/**
 * The pane's own side padding. Applied here rather than by each host so that
 * [statusPaneMinWidth] can speak for the whole pane.
 */
private val STATUS_PANE_H_PADDING = 24.dp

/**
 * The narrowest the read-out may get, at font scale 1.0.
 *
 * Set by the country line — `🇩🇰 Denmark · 999 ms` — which is the widest of the
 * four now that the clock sits alone and the traffic rows are proportional
 * rather than monospace. A long country name still wraps; it wraps as a whole
 * line, centred, rather than colliding with anything.
 *
 * It was 200 dp while the traffic row was monospace with its two numbers padded
 * to a fixed character count, and that row was then the widest thing here.
 * Tabular figures give the same alignment in far less space, and on a landscape
 * phone every dp of the difference goes to the server pane beside it.
 *
 * Its content is sized in sp, so the figure is scaled by [readoutMinWidth]
 * rather than used directly — at scale 2.0 a column measured for 1.0 wrapped
 * the tunnel ping one glyph per line.
 */
private val READOUT_MIN_WIDTH = 176.dp

/**
 * [READOUT_MIN_WIDTH] at [fontScale]. Floored at 1.0: a user who shrinks the
 * system font is not asking for a narrower layout, and nothing below the
 * design figure has been looked at.
 */
private fun readoutMinWidth(fontScale: Float): Dp = READOUT_MIN_WIDTH * fontScale.coerceAtLeast(1f)

private const val PHASE_LABEL_MAX_LINES = 2

/**
 * What [StatusPane] needs before its read-out starts losing width — side
 * padding included, so a two-pane host can reserve this and nothing else.
 *
 * The short arrangement puts the read-out *beside* the button, so it needs the
 * button, the gap and the read-out's own minimum; the tall one puts it
 * underneath, where the button's width is the whole requirement. Reserving the
 * tall figure for a short pane is what left the read-out measured at zero.
 *
 * [fontScale] is the system's, because the read-out's content is sp-sized: at
 * scale 2.0 a column measured for 1.0 wraps the tunnel ping one
 * glyph per line, so the pane has to ask for more before the split is worth
 * taking.
 */
internal fun statusPaneMinWidth(
    height: HeightMode,
    fontScale: Float,
): Dp =
    STATUS_PANE_H_PADDING * 2 +
        when (height) {
            HeightMode.Regular -> POWER_BUTTON_SIZE
            HeightMode.Short -> POWER_BUTTON_SIZE + SHORT_PANE_GAP + readoutMinWidth(fontScale)
        }

/**
 * Phase label, power button and the connected-state read-out.
 *
 * Two arrangements, chosen by [heightMode]: a centred column when the window is
 * tall enough, and a row — button beside the read-out — when it is not. 220 dp
 * of button stacked on 180 dp of read-out does not fit a phone held sideways.
 *
 * Either way the button is the part that yields when the window cannot hold the
 * arrangement at its design size: it is the one element with no text in it, so
 * shrinking it costs nothing a clipped read-out would not cost more.
 */
@Composable
internal fun StatusPane(
    readout: StatusReadout,
    heightMode: HeightMode,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.padding(horizontal = STATUS_PANE_H_PADDING)) {
        val slot = statusSlotMetrics()
        val labelHeight = lineHeightDp(MaterialTheme.typography.headlineLarge)
        val readoutMin = readoutMinWidth(LocalDensity.current.fontScale)
        when (heightMode) {
            HeightMode.Regular ->
                TallStatusPane(
                    readout = readout,
                    slot = slot,
                    buttonSize =
                        powerButtonSize(maxHeight - TALL_TOP_SPACE - labelHeight - TALL_PANE_GAP - slot.height),
                    onPowerClick = onPowerClick,
                    onToggleHideAddresses = onToggleHideAddresses,
                )
            HeightMode.Short ->
                ShortStatusPane(
                    readout = readout,
                    buttonSize =
                        powerButtonSize(
                            minOf(
                                maxWidth - SHORT_PANE_GAP - readoutMin,
                                maxHeight - labelHeight - PHASE_LABEL_GAP,
                            ),
                        ),
                    onPowerClick = onPowerClick,
                    onToggleHideAddresses = onToggleHideAddresses,
                )
        }
    }
}

/** The button at its design size, or as much of it as [budget] leaves. */
private fun powerButtonSize(budget: Dp): Dp = budget.coerceIn(POWER_BUTTON_MIN_SIZE, POWER_BUTTON_SIZE)

/**
 * Phone portrait: the phase label under the status bar, the power button
 * centred, and the read-out in its fixed slot below.
 */
@Composable
private fun TallStatusPane(
    readout: StatusReadout,
    slot: StatusSlotMetrics,
    buttonSize: Dp,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(TALL_TOP_SPACE))

        PhaseLabel(readout.phase, MaterialTheme.typography.headlineLarge)

        Spacer(Modifier.weight(1f))

        PowerButton(state = readout.vpnState, onClick = onPowerClick, diameter = buttonSize)

        Spacer(Modifier.height(TALL_PANE_GAP))

        StatusSlot(readout = readout, slot = slot, onToggleHideAddresses = onToggleHideAddresses)

        Spacer(Modifier.weight(1f))
    }
}

/**
 * Landscape phone: the power button on the left, and everything written — the
 * phase label over the read-out — in a column beside it.
 *
 * The label used to span the pane above both. Centred there it lined up with
 * neither: the button sits left of the pane's axis and the read-out right of
 * it, so the label ended up centred over the gap between them with nothing
 * underneath. In the column it shares an axis with the lines it describes, and
 * the pair reads as one block of text against one control.
 *
 * That column is why the label drops to `headlineSmall` here. At `headlineLarge`
 * it needed about 230 dp and the column's floor is 176, so a real device at
 * font scale 1.15 clipped "Disconnected" mid-word — the reason the label was
 * moved out in the first place. A landscape phone has no vertical room for the
 * larger rank anyway. [PhaseLabel] still wraps to two lines and ellipsizes as a
 * backstop for a longer word in a longer locale.
 *
 * The read-out stacks normally rather than using the tall arrangement's fixed
 * offsets — see [StatusStack] for why.
 */
@Composable
private fun ShortStatusPane(
    readout: StatusReadout,
    buttonSize: Dp,
    onPowerClick: () -> Unit,
    onToggleHideAddresses: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))

        // Wrap-content and centred, not fillMaxWidth: the pane is handed
        // whatever the server pane does not take, which on a tablet is far more
        // than this group needs. Stretched across it the button sat pinned to
        // the far left with a hand's width of nothing between it and the
        // read-out, and the screen had no focal point. Centred as a group, the
        // button is where the eye lands.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SHORT_PANE_GAP),
        ) {
            PowerButton(state = readout.vpnState, onClick = onPowerClick, diameter = buttonSize)
            // Scrollable because the row's height is whatever the window has
            // left, and the label plus four sp-sized sections do not fit a
            // landscape phone at an accessibility font scale — without this the
            // country line and the traffic rows are simply cut off at the bottom.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PhaseLabel(readout.phase, MaterialTheme.typography.headlineSmall)

                Spacer(Modifier.height(PHASE_LABEL_GAP))

                StatusStack(readout = readout, onToggleHideAddresses = onToggleHideAddresses)
            }
        }

        Spacer(Modifier.weight(1f))
    }
}

/**
 * The phase's name, cross-faded on change.
 *
 * Driven by the phase, not the state: the label only ever names the phase, and
 * VpnState.Connected(N1,M1) vs Connected(N2,M2) would otherwise re-run this
 * block — and blink the label — on every byte update from the traffic poll.
 */
@Composable
private fun PhaseLabel(
    phase: ConnectionPhase,
    style: TextStyle,
) {
    AnimatedContent(
        targetState = phase,
        transitionSpec = {
            (
                fadeIn(spring(stiffness = Spring.StiffnessLow)) +
                    scaleIn(initialScale = 0.92f, animationSpec = spring(stiffness = Spring.StiffnessLow))
            ).togetherWith(
                fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                    scaleOut(
                        targetScale = 1.08f,
                        animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    ),
            )
        },
    ) { labelPhase ->
        Text(
            text =
                when (labelPhase) {
                    ConnectionPhase.Connected -> stringResource(Res.string.connected)
                    ConnectionPhase.Disconnected -> stringResource(Res.string.disconnected)
                    ConnectionPhase.Connecting -> stringResource(Res.string.connecting)
                    ConnectionPhase.Disconnecting -> stringResource(Res.string.disconnecting)
                    ConnectionPhase.Failed -> stringResource(Res.string.error)
                },
            style = style,
            fontWeight = FontWeight.Bold,
            // Two lines, not one: at an accessibility font scale "Disconnected"
            // outgrows a 232 dp pane, and a single line with the default
            // TextOverflow.Clip slices it mid-glyph with no ellipsis to say so.
            maxLines = PHASE_LABEL_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** One line of [style] at the current font scale. */
@Composable
private fun lineHeightDp(style: TextStyle): Dp = with(LocalDensity.current) { style.lineHeight.toDp() }
