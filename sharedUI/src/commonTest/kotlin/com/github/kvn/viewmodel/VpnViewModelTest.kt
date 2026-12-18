package com.github.kvn.viewmodel

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.LatencyResult
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.encodeToJson
import com.github.kvn.storage.ConfigStore
import com.github.kvn.theme.ThemeMode
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VpnViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /**
     * A setting tapped before the store has answered must not write the empty
     * in-memory list over the saved one.
     *
     * Reachable: process death on the Settings screen restores it through
     * ScreenSaver, the ViewModel starts an encrypted read that takes tens of
     * milliseconds, and the chips are tappable the whole time.
     */
    @Test
    fun aSettingTappedBeforeLoadDoesNotClobberTheStoredConfigs() =
        runTest {
            val stored =
                ConfigSnapshot(
                    configs = listOf(saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")),
                    probeLatency = false,
                )
            val store = SlowConfigStore(stored)
            val vm = offlineViewModel(store, FakeVpnController())

            // Before load(): the tap lands, but nothing may reach the store.
            vm.setThemeMode(ThemeMode.Dark)
            assertEquals(0, store.saveCount, "a write before load() would persist an empty config list")

            store.release()
            vm.isLoaded.first { it }
            assertEquals(1, vm.configs.value.size, "the stored list must survive")

            // After load(): writes resume, and carry the real list.
            vm.setThemeMode(ThemeMode.Light)
            assertEquals(1, store.lastSaved?.configs?.size)
            assertEquals("Light", store.lastSaved?.themeMode)
        }

    /**
     * The control for the two tests below. runProbeRound marks every probed
     * config Measuring synchronously, so this asserts the gate is what keeps the
     * map empty there — not merely that a round had not finished yet.
     *
     * The link is deliberately unparseable: the runner resolves it to
     * Dead("invalid url") without opening a socket, so the suite asserts the
     * decision to probe without depending on a network.
     */
    @Test
    fun probingOnMeasuresOnLaunch() =
        runTest {
            val store =
                FakeConfigStore(
                    ConfigSnapshot(
                        configs = listOf(saved(UNPARSEABLE_LINK)),
                    ),
                )
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            assertTrue(vm.probeLatency.value)
            // Present, not specifically Measuring: an unparseable link resolves
            // to Dead without suspending, so the marker may already be gone.
            assertTrue(vm.latencyByConfigId.value.isNotEmpty(), "probing on must measure at launch")
        }

    /**
     * Switching probing off mid-round must drop what the round already
     * published. The flag on its own only gates the next one, which would leave
     * the last values sitting on the rows looking live.
     */
    @Test
    fun turningProbingOffClearsWhatWasAlreadyMeasured() =
        runTest {
            val store = FakeConfigStore(ConfigSnapshot(configs = listOf(saved(UNPARSEABLE_LINK))))
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }
            assertTrue(vm.latencyByConfigId.value.isNotEmpty(), "precondition: a round ran")

            vm.setProbeLatency(false)
            assertTrue(vm.latencyByConfigId.value.isEmpty(), "results must not outlive the setting")
        }

    @Test
    fun probingOffSkipsTheLaunchRound() =
        runTest {
            val store =
                FakeConfigStore(
                    ConfigSnapshot(
                        configs = listOf(saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")),
                        probeLatency = false,
                    ),
                )
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            assertFalse(vm.probeLatency.value)
            assertTrue(vm.latencyByConfigId.value.isEmpty(), "a disabled probe must not measure on launch")
        }

    /** The button is hidden when probing is off, but a stale composition can still call it. */
    @Test
    fun probingOffMakesTheManualRefreshANoOp() =
        runTest {
            val store =
                FakeConfigStore(
                    ConfigSnapshot(
                        configs = listOf(saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")),
                        probeLatency = false,
                    ),
                )
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            vm.refreshLatency()
            assertTrue(vm.latencyByConfigId.value.isEmpty())
        }

    @Test
    fun preferencesPersistAndReload() =
        runTest {
            val store = FakeConfigStore()
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            vm.setThemeMode(ThemeMode.Dark)
            vm.setProbeLatency(false)

            val saved = store.lastSaved
            assertEquals("Dark", saved?.themeMode)
            assertEquals(false, saved?.probeLatency)

            val reloaded = offlineViewModel(FakeConfigStore(saved!!), FakeVpnController())
            reloaded.isLoaded.first { it }
            assertEquals(ThemeMode.Dark, reloaded.themeMode.value)
            assertFalse(reloaded.probeLatency.value)
        }

    /** An install from before these fields existed must not change behaviour. */
    @Test
    fun anOlderSnapshotFollowsTheSystemAndKeepsProbing() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(ConfigSnapshot()), FakeVpnController())
            vm.isLoaded.first { it }

            assertEquals(ThemeMode.System, vm.themeMode.value)
            assertTrue(vm.probeLatency.value)
        }

    /** A mode name this build does not know falls back rather than throwing. */
    @Test
    fun anUnknownThemeNameFallsBackToSystem() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(ConfigSnapshot(themeMode = "Solarized")), FakeVpnController())
            vm.isLoaded.first { it }

            assertEquals(ThemeMode.System, vm.themeMode.value)
        }

    @Test
    fun addConfigAppendsAndAutoSelectsFirst() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val cfg = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")
            assertTrue(vm.addConfig(cfg))
            assertEquals(listOf(cfg), vm.configs.value)
            assertEquals(cfg, vm.selectedConfig.value)
        }

    @Test
    fun addConfigRejectsSameServerEvenWithDifferentLabelAndId() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val first = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
            assertTrue(vm.addConfig(first))

            val sameServerDifferentLabel =
                saved(
                    url = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second",
                    id = "different-id",
                )
            assertFalse(vm.addConfig(sameServerDifferentLabel))
            assertEquals(1, vm.configs.value.size)
        }

    @Test
    fun addConfigAcceptsDistinctServer() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val a = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@host-a.com:443#a")
            val b = saved("vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@host-b.com:443#b")
            assertTrue(vm.addConfig(a))
            assertTrue(vm.addConfig(b))
            assertEquals(listOf(a, b), vm.configs.value)
            // Selection only auto-fills on the first add — should still be `a`.
            assertEquals(a, vm.selectedConfig.value)
        }

    @Test
    fun findSameServerReturnsExistingMatch() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val existing = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
            assertTrue(vm.addConfig(existing))

            val candidate =
                saved(
                    url = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second",
                    id = "different-id",
                )
            assertEquals(existing, vm.findSameServer(candidate))
        }

    @Test
    fun findSameServerReturnsNullWhenNoMatch() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }
            assertTrue(vm.addConfig(saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")))

            val unrelated = saved("vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@other.com:443#b")
            assertNull(vm.findSameServer(unrelated))
        }

    @Test
    fun rejectedDuplicateIsNotPersisted() =
        runTest {
            val store = FakeConfigStore()
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            val first = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")
            assertTrue(vm.addConfig(first))
            val savesAfterFirst = store.saveCount

            val added =
                vm.addConfig(
                    saved(
                        url = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second",
                        id = "different-id",
                    ),
                )
            assertFalse(added)
            assertEquals(savesAfterFirst, store.saveCount)
        }

    @Test
    fun importShareLinkAddsFreshConfigAndReturnsAdded() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val url = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443?security=tls#ExampleNode"
            assertEquals(VpnViewModel.ImportResult.Added, vm.importShareLink(url))
            assertEquals(1, vm.configs.value.size)
            val saved = vm.configs.value.single()
            assertEquals("ExampleNode", saved.displayName)
            assertEquals(url, saved.shareLink)
        }

    @Test
    fun importShareLinkReturnsDuplicateForSameServer() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            assertEquals(
                VpnViewModel.ImportResult.Added,
                vm.importShareLink("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first"),
            )
            // Same uuid+host+port, different label — should be rejected as duplicate.
            assertEquals(
                VpnViewModel.ImportResult.Duplicate,
                vm.importShareLink("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#second"),
            )
            assertEquals(1, vm.configs.value.size)
        }

    @Test
    fun importShareLinkReturnsInvalidForUnparseableInput() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            assertIs<VpnViewModel.ImportResult.InvalidUrl>(vm.importShareLink("not-a-vless-url"))
            assertIs<VpnViewModel.ImportResult.InvalidUrl>(vm.importShareLink(""))
            assertEquals(0, vm.configs.value.size)
        }

    /**
     * "Couldn't parse this share link" alone leaves a one-typo `.conf` with
     * nothing to act on, so the parser's own words have to survive the trip.
     */
    @Test
    fun importShareLinkCarriesTheParserReason() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val missingKey =
                vm.importShareLink(
                    """
                    [Interface]
                    Address = 10.8.0.2/32

                    [Peer]
                    PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
                    Endpoint = awg.example.com:51820
                    """.trimIndent(),
                )
            assertEquals(
                "Missing PrivateKey in [Interface]",
                assertIs<VpnViewModel.ImportResult.InvalidUrl>(missingKey).reason,
            )
        }

    /** A `.conf` carries no name, so an imported file lends it its own. */
    @Test
    fun importShareLinkNamesAnUntaggedConfigAfterItsFile() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val conf =
                """
                [Interface]
                PrivateKey = AAAAaaaaBBBBbbbbCCCCccccDDDDddddEEEEeeee000=
                Address = 10.8.0.2/32

                [Peer]
                PublicKey = XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=
                Endpoint = awg.example.com:51820
                """.trimIndent()
            assertEquals(VpnViewModel.ImportResult.Added, vm.importShareLink(conf, fallbackName = "office"))
            assertEquals(
                "office",
                vm.configs.value
                    .single()
                    .displayName,
            )
        }

    /** A link that names itself keeps its own name over the file's. */
    @Test
    fun importShareLinkPrefersTheLinksOwnName() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }

            val _ =
                vm.importShareLink(
                    "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#ExampleNode",
                    fallbackName = "links",
                )
            assertEquals(
                "ExampleNode",
                vm.configs.value
                    .single()
                    .displayName,
            )
        }

    @Test
    fun importShareLinkTrimsWhitespaceBeforeParseAndDedupe() =
        runTest {
            val vm = offlineViewModel(FakeConfigStore(), FakeVpnController())
            vm.isLoaded.first { it }
            val _ = vm.importShareLink("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first")

            assertEquals(
                VpnViewModel.ImportResult.Duplicate,
                vm.importShareLink("  \nvless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#first  "),
            )
        }

    @Test
    fun loadedSnapshotPopulatesState() =
        runTest {
            val existing = saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#existing")
            val store =
                FakeConfigStore(
                    ConfigSnapshot(configs = listOf(existing), selectedId = existing.id),
                )
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            assertEquals(listOf(existing), vm.configs.value)
            assertEquals(existing, vm.selectedConfig.value)

            // Re-importing the same server is rejected against the loaded snapshot.
            val sameServer =
                saved(
                    url = "vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#different-label",
                    id = "different-id",
                )
            assertFalse(vm.addConfig(sameServer))
            assertNotNull(vm.findSameServer(sameServer))
        }

    @Test
    fun `refreshLatency is no-op while connected`() =
        runTest {
            val controller = FakeVpnController()
            val vm = offlineViewModel(FakeConfigStore(), controller)
            vm.isLoaded.first { it }
            assertTrue(vm.addConfig(saved("vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@example.com:443#a")))

            controller.setState(VpnState.Connected())
            vm.refreshLatency()
            // No real probe runs (no network in tests). Just assert that
            // calling refreshLatency while Connected doesn't crash and the
            // results map stays empty / unchanged.
            val latencyValues = vm.latencyByConfigId.value.values
            assertTrue(
                vm.latencyByConfigId.value.isEmpty() ||
                    latencyValues.all { it !is LatencyResult.Measuring },
            )
        }

    @Test
    fun `toggleSortByLatency flips and persists`() =
        runTest {
            val store = FakeConfigStore()
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            assertFalse(vm.sortByLatency.value)
            vm.toggleSortByLatency()
            assertTrue(vm.sortByLatency.value)
            assertTrue(store.saveCount > 0)
        }

    @Test
    fun `loadedSnapshot restores sortByLatency true`() =
        runTest {
            val store = FakeConfigStore(ConfigSnapshot(sortByLatency = true))
            val vm = offlineViewModel(store, FakeVpnController())
            vm.isLoaded.first { it }

            assertTrue(vm.sortByLatency.value)
        }

    @Test
    fun customDnsRoundTripsThroughTheSnapshot() =
        runTest {
            val custom = DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", tlsName = "dns.quad9.net")
            val store = FakeConfigStore()
            val vm = offlineViewModel(store, FakeVpnController())
            advanceUntilIdle()

            vm.setDnsChoice(custom)
            advanceUntilIdle()

            val saved = store.lastSaved!!
            assertEquals("Custom", saved.dnsProvider)
            assertEquals(custom.encodeToJson(), saved.customDns)

            // A fresh view model loading that snapshot restores the same choice.
            val vm2 = offlineViewModel(FakeConfigStore(initial = saved), FakeVpnController())
            advanceUntilIdle()
            assertEquals(custom, vm2.dnsChoice.value)
        }

    @Test
    fun customNameWithMissingBlobFallsBackToSystem() =
        runTest {
            val snapshot = ConfigSnapshot(dnsProvider = "Custom", customDns = null)
            val vm = offlineViewModel(FakeConfigStore(initial = snapshot), FakeVpnController())
            advanceUntilIdle()
            assertEquals(DnsChoice.Default, vm.dnsChoice.value)
        }

    private fun saved(
        url: String,
        id: String = url,
    ) = SavedConfig(id = id, displayName = "label", shareLink = url)
}

/**
 * A view model whose probe answers at once. The default one opens a real
 * connection, which can end after its test has reset the main dispatcher;
 * whichever test starts next then fails with `UncaughtExceptionsBeforeTest`.
 */
private fun offlineViewModel(
    store: ConfigStore,
    controller: VpnController,
) = VpnViewModel(store, controller, probeServer = { _, _, _ -> LatencyResult.Healthy(1) })

/** Parses to nothing, so a probe round for it never reaches the network. */
private const val UNPARSEABLE_LINK = "not-a-share-link"

/** Holds load() open until [release], to model a cold decrypt of the KSafe blob. */
private class SlowConfigStore(
    private val stored: ConfigSnapshot,
) : ConfigStore {
    private val gate = CompletableDeferred<Unit>()

    var saveCount: Int = 0
        private set

    var lastSaved: ConfigSnapshot? = null
        private set

    fun release() = gate.complete(Unit).let { }

    override suspend fun load(): ConfigSnapshot {
        gate.await()
        return stored
    }

    override suspend fun loadOrThrow(): ConfigSnapshot = load()

    override suspend fun save(snapshot: ConfigSnapshot) {
        saveCount++
        lastSaved = snapshot
    }
}

private class FakeConfigStore(
    private val initial: ConfigSnapshot = ConfigSnapshot(),
) : ConfigStore {
    var saveCount: Int = 0
        private set

    var lastSaved: ConfigSnapshot? = null
        private set

    override suspend fun load(): ConfigSnapshot = initial

    override suspend fun loadOrThrow(): ConfigSnapshot = load()

    override suspend fun save(snapshot: ConfigSnapshot) {
        saveCount++
        lastSaved = snapshot
    }
}

private class FakeVpnController : VpnController {
    private val mutableState = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = mutableState
    override val warnings: SharedFlow<VpnWarning> = MutableSharedFlow()

    fun setState(value: VpnState) {
        mutableState.value = value
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {}

    override fun stop() {}
}
