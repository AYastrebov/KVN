package com.github.kvn.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.maskAddress
import com.github.kvn.theme.AppTheme
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.configOrNull
import com.github.kvn.viewmodel.displayNameMasked
import com.github.kvn.viewmodel.removedProtocolReason
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.delete
import kvn.sharedui.generated.resources.edit
import kvn.sharedui.generated.resources.ic_check
import kvn.sharedui.generated.resources.ic_delete
import kvn.sharedui.generated.resources.ic_edit
import kvn.sharedui.generated.resources.ic_more_vert
import kvn.sharedui.generated.resources.server_actions
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

@Composable
internal fun ConfigListItem(
    config: SavedConfig,
    isSelected: Boolean,
    hideAddresses: Boolean,
    latency: LatencyResult,
    actions: ConfigRowActions,
) {
    // parseShareLink does real work — base64, regex, string splitting. Left
    // unremembered it ran for every visible row on every recomposition of the
    // list, which includes every latency update and every selection change.
    val subtitle =
        remember(config.shareLink, hideAddresses) {
            config.configOrNull()?.let {
                val endpoint = "${it.host}:${it.port}"
                if (hideAddresses) maskAddress(endpoint) else endpoint
            }
                ?: config.removedProtocolReason()
                // The raw link is the last resort for an unparseable entry, and
                // it embeds credentials as well as the host — never show it
                // while addresses are meant to be hidden.
                ?: if (hideAddresses) maskAddress(config.shareLink) else config.shareLink
        }
    val name = remember(config, hideAddresses) { config.displayNameMasked(hideAddresses) }
    // The selected server is the one object on this screen the whole app is
    // about, and it used to be marked by a check the size of a full stop. It
    // gets the row instead: a tinted container that lifts it out of the stack
    // at a glance, animated so switching servers reads as the selection moving
    // rather than two rows redrawing.
    val rowColor by animateColorAsState(
        targetValue = if (isSelected) AppTheme.brand.selectedRow else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
    )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(rowColor)
                .clickable(onClick = actions.onSelect)
                .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SelectionIndicator(isSelected = isSelected)

        ConfigLabels(
            name = name,
            // An unnamed config's display name *is* its endpoint, and the row
            // was printing it twice — the long line the wide pane could not fit,
            // repeated underneath in a smaller face. One line then, and it gets
            // the width the second one was using.
            subtitle = subtitle.takeIf { it != name },
            isSelected = isSelected,
            modifier = Modifier.weight(1f),
        )

        LatencyBadge(result = latency)

        RowOverflowMenu(actions = actions)
    }
}

/**
 * Edit and delete, behind one button.
 *
 * They used to sit on the row as two permanent icons. That is 42 dp of a row
 * which, in the wide pane on a landscape phone, has about 270 to spend — and
 * the name paid for it by wrapping mid-word. It also left a delete control one
 * mis-tap from every server in the list, on a row whose whole purpose is to be
 * tapped to select. Behind a menu it costs one button and an intention.
 */
@Composable
private fun RowOverflowMenu(actions: ConfigRowActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_more_vert),
                contentDescription = stringResource(Res.string.server_actions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.edit)) },
                leadingIcon = {
                    Icon(
                        imageVector = vectorResource(Res.drawable.ic_edit),
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    actions.onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.delete)) },
                leadingIcon = {
                    Icon(
                        imageVector = vectorResource(Res.drawable.ic_delete),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    expanded = false
                    actions.onDelete()
                },
            )
        }
    }
}

/** Orange check when selected, a neutral dot otherwise; the two cross-fade. */
@Composable
private fun SelectionIndicator(isSelected: Boolean) {
    AnimatedVisibility(
        visible = isSelected,
        enter = scaleIn(spring(dampingRatio = 0.6f)) + fadeIn(),
        exit = scaleOut() + fadeOut(),
    ) {
        Box(
            modifier =
                Modifier
                    .size(24.dp)
                    .background(AppTheme.brand.accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_check),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
    }

    AnimatedVisibility(
        visible = !isSelected,
        enter = scaleIn() + fadeIn(),
        exit = scaleOut() + fadeOut(),
    ) {
        Box(
            modifier =
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

/** Node name over its endpoint; the name bolds when the row is selected. */
@Composable
private fun ConfigLabels(
    name: String,
    subtitle: String?,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Box {
            // Reserves width of the bold variant so selection toggle doesn't
            // reflow the row. Cleared from the semantics tree — transparent is
            // not hidden, and a screen reader would otherwise read every
            // server's name twice.
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.alpha(0f).clearAndSetSemantics { },
            )
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        subtitle?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
