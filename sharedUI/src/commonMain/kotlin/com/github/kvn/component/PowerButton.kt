package com.github.kvn.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.VpnState
import com.github.kvn.theme.VpnGray
import com.github.kvn.theme.VpnGrayLight
import com.github.kvn.theme.VpnOrange
import com.github.kvn.theme.VpnOrangeGlow
import com.github.kvn.theme.VpnOrangeLight
import kotlinx.coroutines.launch

@Composable
fun PowerButton(
    state: VpnState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActive = state == VpnState.Connected || state == VpnState.Disconnecting
    val isConnecting = state == VpnState.Connecting

    // Animated accent color
    val accentColor by animateColorAsState(
        targetValue = if (isActive || isConnecting) VpnOrange else VpnGray,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )

    val glowColor by animateColorAsState(
        targetValue = if (isActive || isConnecting) VpnOrangeGlow else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessVeryLow),
    )

    val ringColor by animateColorAsState(
        targetValue = if (isActive || isConnecting) VpnOrangeLight.copy(alpha = 0.15f) else VpnGrayLight,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )

    // Pulsing animation for Connecting state
    val infiniteTransition = rememberInfiniteTransition()
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 0.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000),
            repeatMode = RepeatMode.Reverse,
        ),
    )

    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000),
            repeatMode = RepeatMode.Reverse,
        ),
    )

    // Press animation
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()

    val effectiveGlowAlpha = if (isConnecting) pulseAlpha else if (isActive) 0.6f else 0f
    val effectiveScale = if (isConnecting) pulseScale else 1f

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(220.dp)
            .graphicsLayer {
                scaleX = scale.value * effectiveScale
                scaleY = scale.value * effectiveScale
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .pointerInput(state) {
                detectTapGestures(
                    onPress = {
                        scope.launch {
                            scale.animateTo(0.92f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium))
                        }
                        tryAwaitRelease()
                        scope.launch {
                            scale.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium))
                        }
                    },
                )
            },
    ) {
        // Glow layer
        Canvas(modifier = Modifier.size(220.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outerRadius = size.minDimension / 2f

            // Outer glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = effectiveGlowAlpha * 0.4f),
                        accentColor.copy(alpha = effectiveGlowAlpha * 0.15f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = outerRadius,
                ),
                radius = outerRadius,
                center = center,
            )
        }

        // Ring + inner circle + power icon
        Canvas(modifier = Modifier.size(180.dp)) {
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
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White,
                        Color.White.copy(alpha = 0.95f),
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
                size = androidx.compose.ui.geometry.Size(iconRadius * 2, iconRadius * 2),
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
}
