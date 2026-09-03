package com.github.kvn.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.VpnState
import com.github.kvn.theme.VpnGray
import com.github.kvn.theme.VpnGreen
import com.github.kvn.theme.VpnGreenGlow
import com.github.kvn.theme.VpnGreenLight
import com.github.kvn.theme.VpnOrange
import com.github.kvn.theme.VpnOrangeGlow
import com.github.kvn.theme.VpnOrangeLight

/** The button at its design size; [PowerButton] shrinks below this only when the window makes it. */
internal val POWER_BUTTON_SIZE = 220.dp

/** Below this the power icon stops reading as one; a window this tight scrolls rather than shrinks further. */
internal val POWER_BUTTON_MIN_SIZE = 120.dp

/** The lit face inside the glow, as a fraction of the whole. */
private const val FACE_RATIO = 180f / 220f

@Composable
fun PowerButton(
    state: VpnState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = POWER_BUTTON_SIZE,
) {
    val isActive = state is VpnState.Connected || state == VpnState.Disconnecting
    val isConnecting = state == VpnState.Connecting
    val isLit = isActive || isConnecting

    // Connected (and disconnecting from connected) → green; everything else
    // that's "lit" (Connecting) → orange. Disconnected / Error → gray.
    val isConnected = state is VpnState.Connected || state == VpnState.Disconnecting
    val accentBase = if (isConnected) VpnGreen else VpnOrange
    val accentLightBase = if (isConnected) VpnGreenLight else VpnOrangeLight
    val accentGlowBase = if (isConnected) VpnGreenGlow else VpnOrangeGlow

    // Animated accent color
    val accentColor by animateColorAsState(
        targetValue = if (isLit) accentBase else VpnGray,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )

    val glowColor by animateColorAsState(
        targetValue = if (isLit) accentGlowBase else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessVeryLow),
    )

    val ringColor by animateColorAsState(
        targetValue = if (isLit) accentLightBase.copy(alpha = 0.15f) else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )

    // Only composed while connecting. An infinite transition keeps requesting
    // animation frames for as long as it exists, whether or not anything reads
    // its value, so leaving it composed meant a VPN app sitting idle on screen
    // never let the frame loop go quiet.
    val pulse = if (isConnecting) connectingPulse() else null

    val surfaceColor = MaterialTheme.colorScheme.surface

    // Press animation, driven by the same InteractionSource the click uses, so
    // the gesture isn't split across two pointer-input modifiers (the previous
    // detectTapGestures consumed the up event before clickable could see it).
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
    )

    val effectiveGlowAlpha = glowAlpha(pulse, isActive)
    val effectiveScale = pulse?.scale ?: 1f

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(diameter)
                .graphicsLayer {
                    scaleX = pressScale * effectiveScale
                    scaleY = pressScale * effectiveScale
                }.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
    ) {
        PowerGlow(diameter = diameter, accentColor = accentColor, glowAlpha = effectiveGlowAlpha)
        PowerFace(
            diameter = diameter * FACE_RATIO,
            accentColor = accentColor,
            ringColor = ringColor,
            surfaceColor = surfaceColor,
            glowColor = glowColor,
        )
    }
}

/** The soft halo behind the button, lit while the tunnel is up or coming up. */
@Composable
private fun PowerGlow(
    diameter: Dp,
    accentColor: Color,
    glowAlpha: Float,
) {
    Canvas(modifier = Modifier.size(diameter)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerRadius = size.minDimension / 2f

        drawCircle(
            brush =
                Brush.radialGradient(
                    colors =
                        listOf(
                            accentColor.copy(alpha = glowAlpha * 0.4f),
                            accentColor.copy(alpha = glowAlpha * 0.15f),
                            Color.Transparent,
                        ),
                    center = center,
                    radius = outerRadius,
                ),
            radius = outerRadius,
            center = center,
        )
    }
}

/** The ring, the filled disc and the power glyph — everything drawn at full opacity. */
@Composable
private fun PowerFace(
    diameter: Dp,
    accentColor: Color,
    ringColor: Color,
    surfaceColor: Color,
    glowColor: Color,
) {
    Canvas(modifier = Modifier.size(diameter)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerRadius = size.minDimension / 2f
        val innerRadius = outerRadius - 12.dp.toPx()

        // Outer ring
        drawCircle(
            color = ringColor,
            radius = outerRadius,
            center = center,
        )

        // Ring stroke
        drawCircle(
            color = accentColor.copy(alpha = 0.25f),
            radius = outerRadius,
            center = center,
            style = Stroke(width = 2.dp.toPx()),
        )

        // Inner filled circle
        drawCircle(
            brush =
                Brush.radialGradient(
                    colors =
                        listOf(
                            surfaceColor,
                            surfaceColor.copy(alpha = 0.95f),
                            glowColor.copy(alpha = 0.1f),
                        ),
                    center = center,
                    radius = innerRadius,
                ),
            radius = innerRadius,
            center = center,
        )

        // Power icon - arc (300 degrees, gap at top)
        val iconRadius = innerRadius * 0.38f
        val iconStrokeWidth = 4.5.dp.toPx()
        drawArc(
            color = accentColor,
            startAngle = -60f, // start 60deg from top-right
            sweepAngle = 300f, // sweep 300 degrees (leaving 60deg gap at top)
            useCenter = false,
            topLeft = Offset(center.x - iconRadius, center.y - iconRadius),
            size =
                androidx.compose.ui.geometry
                    .Size(iconRadius * 2, iconRadius * 2),
            style = Stroke(width = iconStrokeWidth, cap = StrokeCap.Round),
        )

        // Power icon - vertical line at top
        val lineHalfHeight = iconRadius * 0.55f
        drawLine(
            color = accentColor,
            start = Offset(center.x, center.y - lineHalfHeight - iconRadius * 0.15f),
            end = Offset(center.x, center.y + lineHalfHeight * 0.3f),
            strokeWidth = iconStrokeWidth,
            cap = StrokeCap.Round,
        )
    }
}

/** Glow opacity: the pulse while connecting, steady while active, off otherwise. */
private fun glowAlpha(
    pulse: Pulse?,
    isActive: Boolean,
): Float = pulse?.alpha ?: if (isActive) ACTIVE_GLOW_ALPHA else 0f

private const val ACTIVE_GLOW_ALPHA = 0.6f

/** The connecting animation's current alpha and scale. */
@Immutable
private data class Pulse(
    val alpha: Float,
    val scale: Float,
)

@Composable
private fun connectingPulse(): Pulse {
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 0.9f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(PULSE_PERIOD_MILLIS),
                repeatMode = RepeatMode.Reverse,
            ),
    )
    val scale by transition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(PULSE_PERIOD_MILLIS),
                repeatMode = RepeatMode.Reverse,
            ),
    )
    return Pulse(alpha, scale)
}

private const val PULSE_PERIOD_MILLIS = 1000
