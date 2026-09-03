package com.github.kvn.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kvn.engine.DNS_CHOICE_CUSTOM_NAME
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.decodeCustomDnsOrNull
import com.github.kvn.engine.encodeToJson
import com.github.kvn.engine.parseShareLink
import com.github.kvn.latency.ServerProbeRunner
import com.github.kvn.storage.ConfigStore
import com.github.kvn.theme.ThemeMode
import com.github.kvn.vpn.VpnController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Owns the user's saved server configs and current selection.
 *
 * The VPN tunnel itself (state, start, stop, elapsed time) is the
 * [com.github.kvn.vpn.VpnController]'s job — that lives in Compose scope
 * because Android's prepare-consent launcher must too.
 */
class VpnViewModel(
    private val store: ConfigStore,
    private val vpnController: VpnController,
) : ViewModel() {
    val configs: StateFlow<List<SavedConfig>>
        field = MutableStateFlow<List<SavedConfig>>(emptyList())

    val selectedConfig: StateFlow<SavedConfig?>
        field = MutableStateFlow<SavedConfig?>(null)

    val dnsChoice: StateFlow<DnsChoice>
        field = MutableStateFlow(DnsChoice.Default)

    /** Non-null when the user picked a different config while the tunnel was live. */
    val pendingSwitch: StateFlow<SavedConfig?>
        field = MutableStateFlow<SavedConfig?>(null)

    /**
     * `true` once the persisted snapshot has finished loading. Callers that want to
     * mutate state at startup (e.g. ingesting a deeplink) must wait for this — the
     * load runs in [viewModelScope] and will overwrite [configs] when it resolves.
     */
    val isLoaded: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val sortByLatency: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Mask every server address on screen. Persisted; see [ConfigSnapshot.hideAddresses]. */
    val hideAddresses: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Which palette to draw in. Persisted; see [ConfigSnapshot.themeMode]. */
    val themeMode: StateFlow<ThemeMode>
        field = MutableStateFlow(ThemeMode.System)

    /**
     * Whether to measure server latency at all. Persisted; see
     * [ConfigSnapshot.probeLatency]. Gates all three probe triggers, the manual
     * refresh included — a user who turned this off did not ask for a socket to
     * every saved server, however it was requested.
     */
    val probeLatency: StateFlow<Boolean>
        field = MutableStateFlow(true)

    private val probeRunner: ServerProbeRunner = ServerProbeRunner(viewModelScope)

    val latencyByConfigId: StateFlow<Map<String, LatencyResult>> = probeRunner.results

    init {
        viewModelScope.launch {
            val snapshot = store.load()
            configs.value = snapshot.configs
            selectedConfig.value = snapshot.configs.firstOrNull { it.id == snapshot.selectedId }
                ?: snapshot.configs.firstOrNull()
            dnsChoice.value =
                if (snapshot.dnsProvider == DNS_CHOICE_CUSTOM_NAME) {
                    decodeCustomDnsOrNull(snapshot.customDns) ?: DnsChoice.Default
                } else {
                    DnsProvider.entries
                        .firstOrNull { it.name == snapshot.dnsProvider }
                        ?.let { DnsChoice.Preset(it) }
                        ?: DnsChoice.Default
                }
            sortByLatency.value = snapshot.sortByLatency
            hideAddresses.value = snapshot.hideAddresses
            themeMode.value = ThemeMode.fromNameOrDefault(snapshot.themeMode)
            probeLatency.value = snapshot.probeLatency
            isLoaded.value = true
            // Trigger 1 — app launch: probe round if disconnected with configs.
            if (canProbe() && vpnController.state.value is VpnState.Disconnected) {
                probeRunner.runProbeRound(configs.value)
            }
        }
        // Trigger 2 — disconnect transition: kick off a fresh probe round
        // unless the last round is < 30 s old or the previous state was Error.
        // `drop(1)` skips the initial value: only an actual transition
        // *into* Disconnected counts.
        viewModelScope.launch {
            var debounceJob: Job? = null
            vpnController.state
                .map { it::class }
                .distinctUntilChanged()
                .drop(1)
                .collect { stateClass ->
                    debounceJob?.cancel()
                    if (stateClass == VpnState.Disconnected::class) {
                        debounceJob =
                            launch {
                                delay(DISCONNECT_DEBOUNCE_MS)
                                val last = probeRunner.lastRoundCompletedAt.value
                                val now = Clock.System.now().toEpochMilliseconds()
                                val isFresh = last != null && (now - last) < FRESH_RESULT_WINDOW_MS
                                val isError = vpnController.state.value is VpnState.Error
                                if (canProbe() && !isFresh && !isError) {
                                    probeRunner.runProbeRound(configs.value)
                                }
                            }
                    }
                }
        }
    }

    /**
     * Adds [config] to the saved list, unless an entry pointing at the same server
     * (same uuid+host+port) already exists. Returns `true` when the config was
     * actually added so callers can surface a "duplicate" message.
     */
    fun addConfig(config: SavedConfig): Boolean {
        if (configs.value.any { it.isSameServerAs(config) }) return false
        configs.value += config
        if (selectedConfig.value == null) {
            selectedConfig.value = config
        }
        persist()
        return true
    }

    /** Existing entry that points at the same server as [config], or `null`. */
    fun findSameServer(config: SavedConfig): SavedConfig? = configs.value.firstOrNull { it.isSameServerAs(config) }

    /**
     * Parses a share link — or a pasted WireGuard/AmneziaWG `.conf` — and adds
     * it to the saved list. Single entry point used by paste / QR / deeplink
     * import paths so duplicate detection and SavedConfig construction stay in
     * one place — and so the UI can switch on three explicit outcomes instead
     * of juggling Boolean + try/catch.
     */
    @OptIn(ExperimentalUuidApi::class)
    fun importShareLink(url: String): ImportResult {
        val trimmed = url.trim()
        val parsed =
            runCatching { parseShareLink(trimmed) }
                .getOrElse { return ImportResult.InvalidUrl(it.parseReason()) }
        val saved =
            SavedConfig(
                id = Uuid.random().toString(),
                displayName = parsed.tag?.takeIf { it.isNotBlank() } ?: "${parsed.host}:${parsed.port}",
                shareLink = trimmed,
            )
        return if (addConfig(saved)) ImportResult.Added else ImportResult.Duplicate
    }

    fun updateConfig(config: SavedConfig) {
        val isActive = selectedConfig.value?.id == config.id
        if (isActive && isTunnelLive()) {
            vpnController.stop()
        }
        configs.value = configs.value.map { if (it.id == config.id) config else it }
        if (isActive) {
            selectedConfig.value = config
        }
        persist()
    }

    fun deleteConfig(id: String) {
        val isActive = selectedConfig.value?.id == id
        if (isActive && isTunnelLive()) {
            vpnController.stop()
        }
        configs.value = configs.value.filter { it.id != id }
        if (isActive) {
            selectedConfig.value = configs.value.firstOrNull()
        }
        persist()
    }

    fun selectConfig(id: String) {
        val target = configs.value.find { it.id == id } ?: return
        if (selectedConfig.value?.id == id) return
        if (isTunnelLive() && selectedConfig.value != null) {
            // Live tunnel — surface a confirmation instead of silently switching.
            pendingSwitch.value = target
        } else {
            selectedConfig.value = target
            persist()
        }
    }

    /** User confirmed the pending switch — stop A → switch → start B. */
    fun confirmSwitch() {
        val target = pendingSwitch.value ?: return
        pendingSwitch.value = null
        viewModelScope.launch {
            vpnController.stop()
            // Wait for the tunnel to actually tear down before starting B; otherwise
            // KVNVpnService races between ACTION_STOP and ACTION_START. Bounded
            // timeout — if teardown stalls, proceed anyway and let `start()` surface
            // whatever error it gets.
            withTimeoutOrNull(5.seconds) {
                vpnController.state.first { it == VpnState.Disconnected || it is VpnState.Error }
            }
            selectedConfig.value = target
            persist()
            vpnController.start(target.shareLink, dnsChoice.value)
        }
    }

    /** User dismissed the pending switch — selection stays where it was. */
    fun dismissPendingSwitch() {
        pendingSwitch.value = null
    }

    fun setDnsChoice(choice: DnsChoice) {
        dnsChoice.value = choice
        persist()
    }

    /** Probing is switched on and there is something to probe. */
    private fun canProbe(): Boolean = probeLatency.value && configs.value.isNotEmpty()

    private fun isTunnelLive(): Boolean =
        when (vpnController.state.value) {
            is VpnState.Connected, VpnState.Connecting, VpnState.Disconnecting -> true
            else -> false
        }

    /**
     * Trigger 3 — manual refresh button. No-op when the tunnel is
     * non-Disconnected, and no-op when probing is off or there is nothing to
     * probe: the button is hidden in the first case, but a stale composition
     * could still call it, and an empty round would stamp the freshness window
     * and suppress the next disconnect's round for 30 s.
     */
    fun refreshLatency() {
        if (!canProbe()) return
        val s = vpnController.state.value
        if (s is VpnState.Disconnected || s is VpnState.Error) {
            probeRunner.runProbeRound(configs.value)
        }
    }

    fun toggleSortByLatency() {
        sortByLatency.value = !sortByLatency.value
        persist()
    }

    fun toggleHideAddresses() {
        hideAddresses.value = !hideAddresses.value
        persist()
    }

    fun setThemeMode(mode: ThemeMode) {
        themeMode.value = mode
        persist()
    }

    /**
     * Turning probing back on measures straight away rather than waiting for the
     * next disconnect — the switch is only ever flipped by someone looking at
     * the list, and an empty latency column would read as broken.
     *
     * Turning it off stops the round already in flight and drops its results.
     * The flag alone only gates the *next* round: a launch round over twenty
     * servers keeps connecting for seconds after the switch says it will not,
     * and the values it already published would sit on the rows forever,
     * looking live.
     */
    fun setProbeLatency(enabled: Boolean) {
        if (probeLatency.value == enabled) return
        probeLatency.value = enabled
        persist()
        if (enabled) refreshLatency() else probeRunner.stopAndClear()
    }

    private companion object {
        const val DISCONNECT_DEBOUNCE_MS = 500L
        const val FRESH_RESULT_WINDOW_MS = 30_000L
    }

    sealed interface ImportResult {
        data object Added : ImportResult

        data object Duplicate : ImportResult

        /** [reason] is the parser's own words, or null when it had none worth showing. */
        data class InvalidUrl(
            val reason: String?,
        ) : ImportResult
    }

    /**
     * Writes the whole snapshot, so it must never run before [load] has filled
     * it in: the screen is interactive while the encrypted read is still in
     * flight — Settings is restored straight into by ScreenSaver after process
     * death — and a tap in that window would save `configs = []` over the
     * user's servers.
     */
    private fun persist() {
        if (!isLoaded.value) return
        viewModelScope.launch {
            store.save(
                ConfigSnapshot(
                    configs = configs.value,
                    selectedId = selectedConfig.value?.id,
                    dnsProvider =
                        when (val c = dnsChoice.value) {
                            is DnsChoice.Preset -> c.provider.name
                            is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME
                        },
                    customDns = (dnsChoice.value as? DnsChoice.Custom)?.encodeToJson(),
                    sortByLatency = sortByLatency.value,
                    hideAddresses = hideAddresses.value,
                    themeMode = themeMode.value.name,
                    probeLatency = probeLatency.value,
                ),
            )
        }
    }
}

/**
 * The parser's own explanation of a rejected link, when it authored one.
 *
 * Every deliberate rejection in the engine is an [IllegalArgumentException]
 * carrying a message written to be read — "Missing PrivateKey in [Interface]",
 * or why a Shadowsocks cipher was refused. None of them echo a credential, so
 * they are safe to put on screen. Anything else that escapes the parser is an
 * accident rather than a verdict on the input, and its message describes the
 * accident, so the caller falls back to the generic wording.
 */
private fun Throwable.parseReason(): String? {
    val authored = this as? IllegalArgumentException ?: return null
    return authored.message?.takeIf { it.isNotBlank() }
}
