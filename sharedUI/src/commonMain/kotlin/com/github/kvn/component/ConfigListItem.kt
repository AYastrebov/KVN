package com.github.kvn.component

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.maskAddress
import com.github.kvn.theme.VpnOrange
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
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = actions.onSelect)
                .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SelectionIndicator(isSelected = isSelected)

        ConfigLabels(
            name = name,
            subtitle = subtitle,
            isSelected = isSelected,
            modifier = Modifier.weight(1f),
        )

        LatencyBadge(result = latency)

        IconButton(onClick = actions.onEdit, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_edit),
                contentDescription = stringResource(Res.string.edit),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp),
            )
        }

        IconButton(onClick = actions.onDelete, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_delete),
                contentDescription = stringResource(Res.string.delete),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp),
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
                    .background(VpnOrange, CircleShape),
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
    subtitle: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Box {
            // Reserves width of the bold variant so selection toggle doesn't reflow the row.
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.alpha(0f),
            )
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
