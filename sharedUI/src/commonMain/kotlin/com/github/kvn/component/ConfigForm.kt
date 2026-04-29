package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.vlessOrNull
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.uuid_hint
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Server config form used by both Add (initial = null) and Edit (initial = existing).
 *
 * On save, builds a fresh `vless://uuid@host:port#name` URL from the form values
 * and emits a [SavedConfig] — preserving the existing `id` when editing so the
 * row in the list updates in place.
 */
@OptIn(ExperimentalUuidApi::class)
@Composable
fun ConfigForm(
    saveLabel: String,
    onSave: (SavedConfig) -> Unit,
    initial: SavedConfig? = null,
    modifier: Modifier = Modifier,
) {
    val initialVless = remember(initial) { initial?.vlessOrNull() }

    var name by remember(initial) { mutableStateOf(initial?.displayName.orEmpty()) }
    var address by remember(initial) { mutableStateOf(initialVless?.host.orEmpty()) }
    var port by remember(initial) { mutableStateOf(initialVless?.port?.toString().orEmpty()) }
    var uuid by remember(initial) { mutableStateOf(initialVless?.uuid.orEmpty()) }

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(Res.string.name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(Res.string.address_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(Res.string.port_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )

                OutlinedTextField(
                    value = uuid,
                    onValueChange = { uuid = it },
                    label = { Text(stringResource(Res.string.uuid_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                    shape = RoundedCornerShape(12.dp),
                )
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    if (name.isBlank() || address.isBlank() || uuid.isBlank()) return@Button
                    val finalName = name.trim()
                    val finalUuid = uuid.trim()
                    val finalPort = port.toIntOrNull() ?: 443
                    val finalHost = address.trim()
                    val url = "vless://$finalUuid@$finalHost:$finalPort#$finalName"
                    onSave(
                        SavedConfig(
                            id = initial?.id ?: Uuid.random().toString(),
                            displayName = finalName,
                            vlessUrl = url,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VpnOrange),
                enabled = name.isNotBlank() && address.isNotBlank() && uuid.isNotBlank(),
            ) {
                Text(
                    text = saveLabel,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
}
