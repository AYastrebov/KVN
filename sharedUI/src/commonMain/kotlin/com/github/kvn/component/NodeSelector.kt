package com.github.kvn.component

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kvn.engine.VpnState
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.active_node
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.ic_add
import kvn.sharedui.generated.resources.ic_keyboard_arrow_up
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.select_server
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

@Composable
fun NodeSelector(
    selectedConfig: SavedConfig?,
    vpnState: VpnState,
    onNodeClick: () -> Unit,
    onAddClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isConnected = vpnState is VpnState.Connected
    val dotColor by animateColorAsState(
        targetValue = if (isConnected) Color(0xFF4CAF50) else VpnOrange.copy(alpha = 0.4f),
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )

    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .shadow(elevation = 24.dp, shape = sheetShape, clip = false)
                .clip(sheetShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        // Background extends to the screen edge (under the nav bar) for
        // the seamless look; the interactive Row sits above the nav bar.
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Arrow-up button (FAB style, mirrors the add button)
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(VpnOrange)
                        .clickable(onClick = onNodeClick, role = Role.Button),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_keyboard_arrow_up),
                    // What the button does, not what sits next to it. Reusing the
                    // "Active node" label here made a screen reader announce it
                    // twice and never say the button opens the server list.
                    contentDescription = stringResource(Res.string.select_server),
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(Modifier.width(12.dp))

            // Node info (tappable area)
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onNodeClick, role = Role.Button)
                        .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Status dot
                Box(
                    modifier =
                        Modifier
                            .size(10.dp)
                            .background(dotColor, CircleShape),
                )

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.active_node),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                    )

                    AnimatedContent(
                        targetState = selectedConfig?.displayName,
                        transitionSpec = {
                            (slideInVertically { it } + fadeIn()) togetherWith
                                (slideOutVertically { -it } + fadeOut())
                        },
                    ) { name ->
                        Text(
                            text = name ?: stringResource(Res.string.no_servers),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            // Add button (FAB style)
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(VpnOrange)
                        .clickable(onClick = onAddClick, role = Role.Button),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = vectorResource(Res.drawable.ic_add),
                    contentDescription = stringResource(Res.string.add_server),
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}
