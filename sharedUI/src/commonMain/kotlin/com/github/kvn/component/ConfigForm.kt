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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExposedDropdownMenuAnchorType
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.TrojanConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.VmessConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import com.github.kvn.viewmodel.configOrNull
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.cipher_hint
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.password_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.protocol_hint
import kvn.sharedui.generated.resources.uuid_hint
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private enum class Protocol(val label: String, val defaultPort: Int) {
    VLESS("VLESS", 443),
    VMESS("VMess", 443),
    TROJAN("Trojan", 443),
    SHADOWSOCKS("Shadowsocks", 8388),
}

/**
 * Server config form used by both Add (initial = null) and Edit (initial = existing).
 *
 * Supports VLESS, VMess, Trojan, and Shadowsocks. On save, builds the
 * appropriate share link URL and emits a [SavedConfig].
 */
@OptIn(ExperimentalUuidApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ConfigForm(
    saveLabel: String,
    onSave: (SavedConfig) -> Unit,
    initial: SavedConfig? = null,
    modifier: Modifier = Modifier,
) {
    val initialConfig = remember(initial) { initial?.configOrNull() }
    val initialProtocol = remember(initialConfig) {
        when (initialConfig) {
            is VlessConfig -> Protocol.VLESS
            is VmessConfig -> Protocol.VMESS
            is TrojanConfig -> Protocol.TROJAN
            is ShadowsocksConfig -> Protocol.SHADOWSOCKS
            is NaiveProxyConfig, is WireGuardConfig, is AmneziaWgConfig, null -> Protocol.VLESS
        }
    }

    var protocol by remember(initial) { mutableStateOf(initialProtocol) }
    var name by remember(initial) { mutableStateOf(initial?.displayName.orEmpty()) }
    var address by remember(initial) { mutableStateOf(initialConfig?.host.orEmpty()) }
    var port by remember(initial) {
        mutableStateOf(initialConfig?.port?.toString() ?: initialProtocol.defaultPort.toString())
    }
    var uuid by remember(initial) {
        mutableStateOf(
            when (initialConfig) {
                is VlessConfig -> initialConfig.uuid
                is VmessConfig -> initialConfig.uuid
                else -> ""
            },
        )
    }
    var password by remember(initial) {
        mutableStateOf(
            when (initialConfig) {
                is TrojanConfig -> initialConfig.password
                else -> ""
            },
        )
    }
    var ssMethod by remember(initial) {
        mutableStateOf(
            when (initialConfig) {
                is ShadowsocksConfig -> initialConfig.method
                else -> "aes-256-gcm"
            },
        )
    }
    var ssPassword by remember(initial) {
        mutableStateOf(
            when (initialConfig) {
                is ShadowsocksConfig -> initialConfig.password
                else -> ""
            },
        )
    }

    var protocolExpanded by remember { mutableStateOf(false) }
    var methodExpanded by remember { mutableStateOf(false) }

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Protocol selector
            ExposedDropdownMenuBox(
                expanded = protocolExpanded,
                onExpandedChange = { protocolExpanded = it },
            ) {
                OutlinedTextField(
                    value = protocol.label,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(Res.string.protocol_hint)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = protocolExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    shape = RoundedCornerShape(12.dp),
                )
                ExposedDropdownMenu(
                    expanded = protocolExpanded,
                    onDismissRequest = { protocolExpanded = false },
                ) {
                    Protocol.entries.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.label) },
                            onClick = {
                                if (port == protocol.defaultPort.toString()) {
                                    port = p.defaultPort.toString()
                                }
                                protocol = p
                                protocolExpanded = false
                            },
                        )
                    }
                }
            }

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

                when (protocol) {
                    Protocol.VLESS, Protocol.VMESS -> {
                        OutlinedTextField(
                            value = uuid,
                            onValueChange = { uuid = it },
                            label = { Text(stringResource(Res.string.uuid_hint)) },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                            shape = RoundedCornerShape(12.dp),
                        )
                    }
                    Protocol.TROJAN -> {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text(stringResource(Res.string.password_hint)) },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                            shape = RoundedCornerShape(12.dp),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                    Protocol.SHADOWSOCKS -> {
                        OutlinedTextField(
                            value = ssPassword,
                            onValueChange = { ssPassword = it },
                            label = { Text(stringResource(Res.string.password_hint)) },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                            shape = RoundedCornerShape(12.dp),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                }
            }

            // Shadowsocks cipher
            if (protocol == Protocol.SHADOWSOCKS) {
                val methods = ShadowsocksConfig.SUPPORTED_CIPHERS.toList()
                ExposedDropdownMenuBox(
                    expanded = methodExpanded,
                    onExpandedChange = { methodExpanded = it },
                ) {
                    OutlinedTextField(
                        value = ssMethod,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(Res.string.cipher_hint)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = methodExpanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        shape = RoundedCornerShape(12.dp),
                    )
                    ExposedDropdownMenu(
                        expanded = methodExpanded,
                        onDismissRequest = { methodExpanded = false },
                    ) {
                        methods.forEach { m ->
                            DropdownMenuItem(
                                text = { Text(m) },
                                onClick = {
                                    ssMethod = m
                                    methodExpanded = false
                                },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    if (name.isBlank() || address.isBlank()) return@Button
                    val url = buildShareLink(
                        protocol, address.trim(), port.toIntOrNull() ?: protocol.defaultPort,
                        name.trim(), uuid, password, ssMethod, ssPassword,
                    )
                    onSave(
                        SavedConfig(
                            id = initial?.id ?: Uuid.random().toString(),
                            displayName = name.trim(),
                            shareLink = url,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VpnOrange),
                enabled = name.isNotBlank() && address.isNotBlank() &&
                    hasCredential(protocol, uuid, password, ssPassword),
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

private fun hasCredential(p: Protocol, uuid: String, pw: String, ssPw: String) = when (p) {
    Protocol.VLESS, Protocol.VMESS -> true
    Protocol.TROJAN -> pw.isNotBlank()
    Protocol.SHADOWSOCKS -> ssPw.isNotBlank()
}

@OptIn(ExperimentalUuidApi::class, kotlin.io.encoding.ExperimentalEncodingApi::class)
private fun buildShareLink(
    protocol: Protocol, host: String, port: Int, name: String,
    uuid: String, password: String, ssMethod: String, ssPassword: String,
): String {
    val tag = name.replace("#", "")
    return when (protocol) {
        Protocol.VLESS -> {
            val id = uuid.trim().ifEmpty { Uuid.random().toString() }
            "vless://$id@$host:$port#$tag"
        }
        Protocol.VMESS -> {
            val id = uuid.trim().ifEmpty { Uuid.random().toString() }
            "vmess://$id@$host:$port#$tag"
        }
        Protocol.TROJAN -> "trojan://${password.trim()}@$host:$port#$tag"
        Protocol.SHADOWSOCKS -> {
            val userInfo = "$ssMethod:${ssPassword.trim()}"
            val encoded = kotlin.io.encoding.Base64.encode(userInfo.encodeToByteArray())
            "ss://$encoded@$host:$port#$tag"
        }
    }
}
