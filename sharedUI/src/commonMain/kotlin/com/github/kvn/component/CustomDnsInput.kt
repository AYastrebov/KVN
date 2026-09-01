package com.github.kvn.component

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.isStrictIpLiteral

private const val MAX_PORT = 65535

/** An empty port field is valid (the type's default applies); anything else must parse in range. */
private data class PortParseResult(
    val valid: Boolean,
    val port: Int?,
)

private fun parsePort(raw: String): PortParseResult {
    if (raw.isBlank()) return PortParseResult(valid = true, port = null)
    val parsed = raw.trim().toIntOrNull()
    return PortParseResult(valid = parsed != null && parsed in 1..MAX_PORT, port = parsed)
}

/**
 * The custom-resolver fields as the user types them. [toCustomOrNull] is the
 * single validity gate: null means the entry is incomplete or invalid and the
 * previously active [DnsChoice] stays selected — a custom entry never
 * half-applies.
 */
internal data class CustomDnsInput(
    val type: CustomDnsType = CustomDnsType.DOT,
    val ip: String = "",
    val port: String = "",
    val tlsName: String = "",
    val dohPath: String = "/dns-query",
) {
    fun toCustomOrNull(): DnsChoice.Custom? {
        val trimmedIp = ip.trim()
        val portResult = parsePort(port)
        val dohPathValid = type != CustomDnsType.DOH || dohPath.startsWith("/")
        return if (isStrictIpLiteral(trimmedIp) && portResult.valid && dohPathValid) {
            DnsChoice.Custom(
                type = type,
                ip = trimmedIp,
                port = portResult.port,
                // TLS fields belong to the TLS transports only.
                tlsName = tlsName.trim().takeIf { it.isNotEmpty() && type != CustomDnsType.PLAIN },
                dohPath = if (type == CustomDnsType.DOH) dohPath else "/dns-query",
            )
        } else {
            null
        }
    }

    companion object {
        fun fromCustom(custom: DnsChoice.Custom): CustomDnsInput =
            CustomDnsInput(
                type = custom.type,
                ip = custom.ip,
                port = custom.port?.toString().orEmpty(),
                tlsName = custom.tlsName.orEmpty(),
                dohPath = custom.dohPath,
            )
    }
}
