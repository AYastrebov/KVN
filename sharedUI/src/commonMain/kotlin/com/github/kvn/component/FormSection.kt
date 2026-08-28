package com.github.kvn.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_keyboard_arrow_up
import org.jetbrains.compose.resources.vectorResource

private const val CHEVRON_FLIPPED_DEGREES = 180f

/**
 * A titled group of fields that can be folded away.
 *
 * The tunnel form has 35 fields; without grouping the ones that matter for a
 * given server are buried among two dozen that do not apply to it.
 *
 * Owns its expanded state — which section is open is presentation-only, and
 * nothing outside needs to observe or set it. [initiallyExpanded] is how the
 * caller says "this section has values in it", so opening an existing config
 * shows what it actually uses.
 */
@Composable
internal fun FormSection(
    title: String,
    initiallyExpanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            // The project ships its own vectors and has no icon library, and
            // there is no arrow-down drawable — so flip the arrow-up one.
            Icon(
                imageVector = vectorResource(Res.drawable.ic_keyboard_arrow_up),
                contentDescription = null,
                modifier = Modifier.rotate(if (expanded) 0f else CHEVRON_FLIPPED_DEGREES),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}
