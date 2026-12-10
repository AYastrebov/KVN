package com.github.kvn.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import com.github.kvn.engine.HomeNetwork
import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.NaiveProxyConfig
import com.github.kvn.engine.OpenConnectConfig
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.ShadowsocksConfig
import com.github.kvn.engine.SstpConfig
import com.github.kvn.engine.VlessConfig
import com.github.kvn.engine.XhttpTransport
import com.github.kvn.viewmodel.SavedConfig

/** Strongest of the 2022 ciphers; a sensible default for a new entry. */
private const val DEFAULT_SHADOWSOCKS_CIPHER = "2022-blake3-aes-256-gcm"

/**
 * Mutable state behind [ConfigForm], seeded from an existing config when
 * editing.
 *
 * Held as one object rather than a dozen loose `var … by remember` values so
 * the form composable stays about layout, and so [toInput] is the single place
 * that decides what reaches the share link.
 */
@Stable
internal class ConfigFormState(
    initialProtocol: FormProtocol,
    config: ServerConfig?,
    displayName: String,
) {
    var protocol by mutableStateOf(initialProtocol)
    var name by mutableStateOf(displayName)
    var address by mutableStateOf(config?.host.orEmpty())
    var port by mutableStateOf(config?.port?.toString() ?: initialProtocol.defaultPort.toString())

    private val vless = config as? VlessConfig
    private val hysteria2 = config as? Hysteria2Config
    private val shadowsocks = config as? ShadowsocksConfig
    private val naive = config as? NaiveProxyConfig
    private val sstp = config as? SstpConfig
    private val openConnect = config as? OpenConnectConfig
    private val reality = vless?.security as? ServerConfig.Security.Reality

    var uuid by mutableStateOf(vless?.uuid.orEmpty())

    // A new VLESS entry defaults to REALITY: it is the configuration this client
    // exists to run, so anything weaker should be a deliberate choice.
    var vlessSecurity by mutableStateOf(
        when (vless?.security) {
            null -> VlessSecurity.REALITY
            ServerConfig.Security.None -> VlessSecurity.NONE
            ServerConfig.Security.Tls -> VlessSecurity.TLS
            is ServerConfig.Security.Reality -> VlessSecurity.REALITY
        },
    )
    var realityPublicKey by mutableStateOf(reality?.publicKey.orEmpty())
    var realityShortId by mutableStateOf(reality?.shortId.orEmpty())
    var realityMldsa65 by mutableStateOf(reality?.mldsa65Verify.orEmpty())

    // On for a new entry, but a saved one without it stays without it: the
    // server refuses a client whose flow is not the one it has.
    var vision by mutableStateOf(vless == null || vless.vision)

    var vlessTransport by mutableStateOf(if (vless?.xhttp == null) VlessTransport.TCP else VlessTransport.XHTTP)
    var xhttpPath by mutableStateOf(vless?.xhttp?.path.orEmpty())
    var xhttpHost by mutableStateOf(vless?.xhttp?.host.orEmpty())
    var xhttpMode by mutableStateOf(vless?.xhttp?.mode ?: XhttpTransport.Mode.AUTO)
    var xhttpExtra by mutableStateOf(vless?.xhttp?.extra.orEmpty())
    var vlessEncryption by mutableStateOf(vless?.encryption.orEmpty())
    var alpn by mutableStateOf(vless?.alpn.orEmpty())
    var finalMask by mutableStateOf(vless?.finalMask.orEmpty())

    var sni by mutableStateOf(vless?.sni ?: hysteria2?.sni ?: sstp?.sni ?: openConnect?.sni ?: "")
    var password by mutableStateOf(
        hysteria2?.password ?: naive?.password ?: sstp?.password ?: openConnect?.password ?: "",
    )
    var username by mutableStateOf(
        naive?.username ?: sstp?.username ?: openConnect?.username ?: "",
    )
    var obfsPassword by mutableStateOf(hysteria2?.obfsPassword.orEmpty())
    var portHopping by mutableStateOf(hysteria2?.portHopping.orEmpty())
    var insecure by mutableStateOf(hysteria2?.verify == false)
    var certificatePin by mutableStateOf(
        (sstp?.certificatePins ?: openConnect?.certificatePins)?.joinToString(",").orEmpty(),
    )
    var camouflageSecret by mutableStateOf(sstp?.camouflageSecret ?: openConnect?.camouflageSecret ?: "")
    var allowPap by mutableStateOf(sstp?.allowPap == true)
    var ocGroup by mutableStateOf(openConnect?.group.orEmpty())

    // The default path shows as blank: a field that reads "/" invites an edit.
    var ocPath by mutableStateOf(openConnect?.path?.takeUnless { it == OpenConnectConfig.DEFAULT_PATH }.orEmpty())

    private val savedHomeNetworks = sstp?.homeNetworks ?: openConnect?.homeNetworks.orEmpty()
    var homeNetworkOn by mutableStateOf(savedHomeNetworks.isNotEmpty())

    /** One field per home subnet: at least one, at most [HomeNetwork.MAX]. */
    val homeNetworks: SnapshotStateList<String> =
        savedHomeNetworks.map(HomeNetwork::toString).ifEmpty { listOf("") }.toMutableStateList()

    /**
     * The home network switch. Turning it on with nothing typed offers
     * [HomeNetwork.DEFAULT]; typed values are kept, and turning it off keeps
     * them in their fields without saving them, so the switch can be flipped
     * back.
     */
    fun switchHomeNetwork(on: Boolean) {
        if (on && homeNetworks.all(String::isBlank)) {
            homeNetworks.clear()
            homeNetworks += HomeNetwork.DEFAULT
        }
        homeNetworkOn = on
    }

    /** Whether another subnet field may be added. */
    val canAddHomeNetwork: Boolean get() = homeNetworks.size < HomeNetwork.MAX

    /** An empty field for one more subnet, up to [HomeNetwork.MAX]. */
    fun addHomeNetwork() {
        if (canAddHomeNetwork) homeNetworks += ""
    }

    /** Removes the subnet at [index]; the last field stays, as the switch turns the setting off. */
    fun removeHomeNetwork(index: Int) {
        if (homeNetworks.size > 1) homeNetworks.removeAt(index)
    }

    var ssMethod by mutableStateOf(shadowsocks?.method ?: DEFAULT_SHADOWSOCKS_CIPHER)
    var ssPassword by mutableStateOf(shadowsocks?.password.orEmpty())

    /**
     * Sets the Server address. For SSTP and OpenConnect, a whole address
     * pasted in, as a Keenetic router shows it with camouflage on, is spread
     * over the fields it belongs to: the host stays, the port, the
     * OpenConnect path and the camouflage secret move to theirs. Without
     * this the field holds text no host can be, and Save stays disabled with
     * nothing on screen saying why.
     *
     * Only a paste, more than one character arriving at once, is split,
     * whether into an empty field or over a selection ([insertedLength]).
     * Typed one key at a time, `host?secret` would split at the `?` with the
     * secret still empty, and every key after it would land on the host.
     *
     * A pasted address replaces all four parts: one it does not name goes
     * back to its default (the protocol's port, the root path, no
     * camouflage) rather than keeping the previous server's.
     */
    fun updateAddress(text: String) {
        val isPaste = insertedLength(address, text) > 1
        val pasted =
            splitPastedAddress(text).takeIf {
                isPaste && (protocol == FormProtocol.SSTP || protocol == FormProtocol.OPENCONNECT)
            }
        if (pasted == null) {
            address = text
            return
        }
        address = pasted.host
        port = (pasted.port ?: protocol.defaultPort).toString()
        camouflageSecret = pasted.secret.orEmpty()
        if (protocol == FormProtocol.OPENCONNECT) ocPath = pasted.path.orEmpty()
    }

    /** Moves the port to the new protocol's default only if it was still on the old one's. */
    fun selectProtocol(picked: FormProtocol) {
        if (port == protocol.defaultPort.toString()) {
            port = picked.defaultPort.toString()
        }
        protocol = picked
    }

    fun toInput(): FormInput =
        FormInput(
            protocol = protocol,
            host = address,
            port = port.toIntOrNull() ?: protocol.defaultPort,
            name = name,
            uuid = uuid,
            vlessSecurity = vlessSecurity,
            realityPublicKey = realityPublicKey,
            realityShortId = realityShortId,
            realityMldsa65 = realityMldsa65,
            vision = vision,
            vlessTransport = vlessTransport,
            xhttpPath = xhttpPath,
            xhttpHost = xhttpHost,
            xhttpMode = xhttpMode,
            xhttpExtra = xhttpExtra,
            vlessEncryption = vlessEncryption,
            alpn = alpn,
            finalMask = finalMask,
            sni = sni,
            password = password,
            obfsPassword = obfsPassword,
            portHopping = portHopping,
            insecure = insecure,
            username = username,
            certificatePin = certificatePin,
            camouflageSecret = camouflageSecret,
            allowPap = allowPap,
            ocGroup = ocGroup,
            ocPath = ocPath,
            homeNetworkOn = homeNetworkOn,
            homeNetworks = homeNetworks.toList(),
            ssMethod = ssMethod,
            ssPassword = ssPassword,
        )
}

@Composable
internal fun rememberConfigFormState(
    initial: SavedConfig?,
    config: ServerConfig?,
    protocol: FormProtocol,
): ConfigFormState =
    remember(initial) {
        ConfigFormState(protocol, config, initial?.displayName.orEmpty())
    }
