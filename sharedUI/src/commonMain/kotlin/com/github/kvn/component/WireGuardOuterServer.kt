package com.github.kvn.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.kvn.engine.OuterServer
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.wg_outer_server_hint
import kvn.sharedui.generated.resources.wg_outer_server_supporting
import kvn.sharedui.generated.resources.wg_section_outer_server
import org.jetbrains.compose.resources.stringResource

/** The server the tunnel goes through, given as its share link. */
@Composable
internal fun OuterServerSection(
    input: WireGuardFormInput,
    onChange: (WireGuardFormInput) -> Unit,
) {
    FormSection(
        stringResource(Res.string.wg_section_outer_server),
        initiallyExpanded = input.outerServer.isNotBlank(),
    ) {
        FormField(
            value = input.outerServer,
            onValueChange = { onChange(input.copy(outerServer = it)) },
            label = stringResource(Res.string.wg_outer_server_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.wg_outer_server_supporting),
            isError = input.outerServerErrors().isNotEmpty(),
            secret = true,
        )
    }
}

/** Merged into [validate]'s. The field's own text says what it takes. */
internal fun WireGuardFormInput.outerServerErrors(): Map<WgField, String> =
    if (runCatching { toOuterServerOrNull() }.isSuccess) emptyMap() else mapOf(WgField.OUTER_SERVER to "Not usable")

/** Null when the field is blank; throws for a link the tunnel cannot go through. */
internal fun WireGuardFormInput.toOuterServerOrNull(): OuterServer? =
    outerServer.trim().takeIf { it.isNotEmpty() }?.let(OuterServer::parse)
