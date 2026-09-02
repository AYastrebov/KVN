package com.github.kvn.component

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_description
import kvn.sharedui.generated.resources.logs_open
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/** Entry point to the engine log screen, placed top-right over [MainScreen]. */
@Composable
fun LogsButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp),
    ) {
        Icon(
            imageVector = vectorResource(Res.drawable.ic_description),
            contentDescription = stringResource(Res.string.logs_open),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
