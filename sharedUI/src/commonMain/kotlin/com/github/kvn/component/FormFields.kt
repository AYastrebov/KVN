package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.hide_secret
import kvn.sharedui.generated.resources.ic_visibility
import kvn.sharedui.generated.resources.ic_visibility_off
import kvn.sharedui.generated.resources.show_secret
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.vectorResource

/**
 * The field primitives [ConfigForm] is assembled from.
 *
 * Kept separate so the form composable stays about which fields a protocol
 * needs, not about how a text field is shaped.
 */
private val FieldShape = RoundedCornerShape(12.dp)

@Composable
internal fun FormCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/**
 * Read-only dropdown. Owns its expanded state — that is presentation-only, and
 * nothing outside needs to observe or set it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> LabelledDropdown(
    label: String,
    value: String,
    options: List<Pair<T, String>>,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            shape = FieldShape,
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (option, optionLabel) ->
                DropdownMenuItem(
                    text = { Text(optionLabel) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
internal fun FormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    secret: Boolean = false,
    /** The value is one the protocol refuses; [supporting] should say what it takes. */
    isError: Boolean = false,
    /** A button at the end of the field; a [secret] field has its own. */
    trailing: (@Composable () -> Unit)? = null,
) {
    // Plain remember, not rememberSaveable: a revealed secret should not
    // survive the field leaving the screen, and must never be persisted.
    var revealed by remember { mutableStateOf(false) }
    val masked = secret && !revealed
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        trailingIcon =
            if (secret) {
                { RevealToggle(label = label, revealed = revealed, onToggle = { revealed = !revealed }) }
            } else {
                trailing
            },
        isError = isError,
        singleLine = true,
        modifier = modifier,
        shape = FieldShape,
        visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
        // The dots alone do not stop an Android keyboard from learning the
        // text: the Password type does. Kept while revealed, so showing a key
        // does not hand it to the keyboard's dictionary either.
        keyboardOptions =
            if (secret) {
                KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
            } else {
                KeyboardOptions.Default
            },
    )
}

@Composable
private fun RevealToggle(
    label: String,
    revealed: Boolean,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle) {
        Icon(
            imageVector = vectorResource(if (revealed) Res.drawable.ic_visibility_off else Res.drawable.ic_visibility),
            contentDescription =
                stringResource(
                    if (revealed) Res.string.hide_secret else Res.string.show_secret,
                    label,
                ),
        )
    }
}

/**
 * A labelled switch, with an optional line under it. The whole row is the
 * toggle, so a screen reader reads the label as the switch's.
 */
@Composable
internal fun FormSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    supporting: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            // Null so the row owns the click: a switch with its own handler is
            // a second, unlabelled target.
            Switch(checked = checked, onCheckedChange = null)
        }
        supporting?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
