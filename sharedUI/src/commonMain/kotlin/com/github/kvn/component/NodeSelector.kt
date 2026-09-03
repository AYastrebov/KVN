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
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.displayNameMasked
import com.github.kvn.viewmodel.protocolLabel
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.active_node
import kvn.sharedui.generated.resources.add_server
import kvn.sharedui.generated.resources.ic_add
import kvn.sharedui.generated.resources.ic_keyboard_arrow_up
import kvn.sharedui.generated.resources.no_servers
import kvn.sharedui.generated.resources.select_server
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * The bottom bar: the selected server, a status dot, and the two round buttons.
 *
 * [connected] rather than the whole VpnState — the dot is all the bar draws from
 * it, and the state object carries byte counters that change once a second,
 * which would recompose the bar (and re-resolve its icons) on every one.
 */
@Composable
fun NodeSelector(
    selectedConfig: SavedConfig?,
    hideAddresses: Boolean,
    connected: Boolean,
    onNodeClick: () -> Unit,
    onAddClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val brand = AppTheme.brand
    val dotColor by animateColorAsState(
        targetValue =
            if (connected) {
                brand.live
            } else {
                brand.accent.copy(alpha = 0.4f)
            },
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )
    // The same panel the sheet and the wide pane use, with the two corners a
    // bar sitting on the screen edge actually shows.
    val barShape =
        MaterialTheme.shapes.extraLarge.copy(
            bottomEnd = CornerSize(0.dp),
            bottomStart = CornerSize(0.dp),
        )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .shadow(elevation = 16.dp, shape = barShape, clip = false)
                .clip(barShape)
                .background(AppTheme.brand.panel),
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
            // Mirrors the add button on the far side of the bar.
            CircleIconButton(
                icon = Res.drawable.ic_keyboard_arrow_up,
                // What the button does, not what sits next to it. Reusing the
                // "Active node" label here made a screen reader announce it
                // twice and never say the button opens the server list.
                contentDescription = stringResource(Res.string.select_server),
                onClick = onNodeClick,
            )

            Spacer(Modifier.width(12.dp))

            NodeInfo(
                selectedConfig = selectedConfig,
                hideAddresses = hideAddresses,
                dotColor = dotColor,
                onNodeClick = onNodeClick,
                modifier = Modifier.weight(1f),
            )

            Spacer(Modifier.width(12.dp))

            CircleIconButton(
                icon = Res.drawable.ic_add,
                contentDescription = stringResource(Res.string.add_server),
                onClick = onAddClick,
            )
        }
    }
}

/** The "ACTIVE NODE" caption, the node's name, and its protocol. */
@Composable
private fun NodeLabels(
    selectedConfig: SavedConfig?,
    hideAddresses: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(Res.string.active_node),
            style = AppTheme.type.eyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        AnimatedContent(
            targetState = selectedConfig?.displayNameMasked(hideAddresses),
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

        // Protocol of the selected node. parseShareLink does real work, so it
        // is keyed on the link rather than re-run on every recomposition of
        // this bar — the VPN state ticks it once a second while connected.
        val protocol = remember(selectedConfig?.shareLink) { selectedConfig?.protocolLabel() }
        if (protocol != null) {
            Text(
                text = protocol,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The bar's two FAB-style circles — same size, shape and tint, different glyph. */
@Composable
private fun CircleIconButton(
    icon: DrawableResource,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(AppTheme.brand.accent)
                .clickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = vectorResource(icon),
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** Status dot plus the node's labels; the whole strip opens the server list. */
@Composable
private fun NodeInfo(
    selectedConfig: SavedConfig?,
    hideAddresses: Boolean,
    dotColor: Color,
    onNodeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .clip(MaterialTheme.shapes.medium)
                .clickable(onClick = onNodeClick, role = Role.Button)
                .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(10.dp)
                    .background(dotColor, CircleShape),
        )

        Spacer(Modifier.width(12.dp))

        NodeLabels(
            selectedConfig = selectedConfig,
            hideAddresses = hideAddresses,
            modifier = Modifier.weight(1f),
        )
    }
}
