# Custom DNS Resolver (Plain/DoT/DoH) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The DNS dropdown gains one **Custom** entry — a user-defined resolver (Plain UDP / DoT / DoH) entered as structured fields, persisted globally, and carried to both platforms the same way the presets are.

**Architecture:** A sealed `DnsChoice` (`Preset(DnsProvider)` | `Custom(...)`) replaces the bare enum at every boundary: the config generator, `VpnController.start`, the settings snapshot, the Android intent extras, and the iOS advertised-DNS derivation. `Custom` derives its shoes URL and advertised IP in `shared`, so there is exactly one definition. The UI reveals inline fields under the dropdown; an invalid custom entry never half-applies — the previous valid choice stays active.

**Tech Stack:** Kotlin Multiplatform, kotlinx.serialization (JSON), Compose Multiplatform 1.12.0, kotlin.test, ktlint + detekt.

**Spec:** `docs/superpowers/specs/2026-08-31-custom-dns-design.md`

## Global Constraints

- **Static analysis gate.** `./gradlew ktlintCheck detekt` runs pre-commit. Never `--no-verify`. Do not run `ktlintFormat`; hand-fix. Baselines change only via `./gradlew regenerateAnalysisBaselines` after checking per-rule counts did not increase (line-anchored — see CLAUDE.md).
- **Do not fabricate shoes config fields.** The custom block may emit only `url`, `server_name`, `ip_strategy`, `timeout_secs` — all documented `DnsServerSpec` fields.
- **The resolver address must be an IP literal** (shoes ≥ 0.2.18 rejects hostname DNS URLs without `bootstrap_url` in TUN mode). The emitted URL always carries an explicit port.
- **detekt limits:** `CyclomaticComplexMethod` fires at complexity 15, `TooManyFunctions` at 11 per file — extract helpers rather than baseline.
- Package `com.github.kvn.engine` (shared) / `com.github.kvn.component`, `com.github.kvn.viewmodel`, `com.github.kvn.screen` (sharedUI). No wildcard imports; no magic numbers (named constants).
- Strings land in `sharedUI/src/commonMain/composeResources/values/strings.xml` **and** `values-ru`, `values-de`, `values-nl`.

---

### Task 1: `DnsChoice` model and derivations in `shared`

**Files:**
- Create: `shared/src/commonMain/kotlin/com/github/kvn/engine/DnsChoice.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/DnsChoiceTest.kt` (create)

**Interfaces:**
- Consumes: `DnsProvider` (same package), `kotlinx.serialization.json.Json`.
- Produces (later tasks rely on these exact names):
  - `sealed interface DnsChoice` with `data class Preset(val provider: DnsProvider)` and `@Serializable data class Custom(val type: CustomDnsType, val ip: String, val port: Int? = null, val tlsName: String? = null, val dohPath: String = "/dns-query")`
  - `enum class CustomDnsType(val label: String, val defaultPort: Int) { PLAIN, DOT, DOH }`
  - `fun DnsChoice.Custom.shoesDnsUrl(): String`
  - `fun DnsChoice.advertisedIps(): List<String>`
  - `fun DnsChoice.Custom.encodeToJson(): String`
  - `fun decodeCustomDnsOrNull(json: String?): DnsChoice.Custom?`
  - `val DNS_CHOICE_CUSTOM_NAME: String = "Custom"` (the persisted/discriminator name)

- [ ] **Step 1: Write the failing tests**

Create `shared/src/commonTest/kotlin/com/github/kvn/engine/DnsChoiceTest.kt`:

```kotlin
package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DnsChoiceTest {
    @Test
    fun urlCarriesTheTypeDefaultPortWhenBlank() {
        assertEquals(
            "udp://9.9.9.10:53",
            DnsChoice.Custom(CustomDnsType.PLAIN, "9.9.9.10").shoesDnsUrl(),
        )
        assertEquals(
            "tls://9.9.9.9:853",
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9").shoesDnsUrl(),
        )
        assertEquals(
            "https://1.1.1.1:443/dns-query",
            DnsChoice.Custom(CustomDnsType.DOH, "1.1.1.1").shoesDnsUrl(),
        )
    }

    @Test
    fun explicitPortAndDohPathAreHonoured() {
        assertEquals(
            "https://10.0.0.53:8443/abc123",
            DnsChoice.Custom(CustomDnsType.DOH, "10.0.0.53", port = 8443, dohPath = "/abc123")
                .shoesDnsUrl(),
        )
        assertEquals(
            "tls://9.9.9.9:1853",
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", port = 1853).shoesDnsUrl(),
        )
    }

    @Test
    fun ipv6LiteralsAreBracketed() {
        assertEquals(
            "tls://[2620:fe::fe]:853",
            DnsChoice.Custom(CustomDnsType.DOT, "2620:fe::fe").shoesDnsUrl(),
        )
    }

    @Test
    fun advertisedIpsMatchWhatThePlatformsHandOut() {
        // Presets keep primary + secondary, exactly what Android/iOS advertise.
        assertEquals(
            listOf("1.1.1.1", "1.0.0.1"),
            DnsChoice.Preset(DnsProvider.Cloudflare).advertisedIps(),
        )
        // Custom has one address and no secondary.
        assertEquals(
            listOf("9.9.9.9"),
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9").advertisedIps(),
        )
    }

    @Test
    fun customRoundTripsThroughJson() {
        val custom =
            DnsChoice.Custom(CustomDnsType.DOH, "9.9.9.9", port = 5053, tlsName = "dns.quad9.net")
        assertEquals(custom, decodeCustomDnsOrNull(custom.encodeToJson()))
    }

    @Test
    fun garbageAndNullDecodeToNull() {
        assertNull(decodeCustomDnsOrNull(null))
        assertNull(decodeCustomDnsOrNull(""))
        assertNull(decodeCustomDnsOrNull("{not json"))
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.DnsChoiceTest"`
Expected: FAIL — `Unresolved reference 'DnsChoice'`

- [ ] **Step 3: Write the implementation**

Create `shared/src/commonMain/kotlin/com/github/kvn/engine/DnsChoice.kt`:

```kotlin
package com.github.kvn.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The persisted name that selects the custom slot, alongside the preset enum names. */
const val DNS_CHOICE_CUSTOM_NAME: String = "Custom"

/** Transport of the one user-defined resolver. Labels are protocol names — untranslated. */
enum class CustomDnsType(
    val label: String,
    val defaultPort: Int,
) {
    PLAIN("Plain", DEFAULT_DNS_PORT),
    DOT("DoT", DEFAULT_DOT_PORT),
    DOH("DoH", DEFAULT_DOH_PORT),
}

private const val DEFAULT_DNS_PORT = 53
private const val DEFAULT_DOT_PORT = 853
private const val DEFAULT_DOH_PORT = 443

/**
 * What the DNS dropdown selects: one of the preset providers, or the single
 * user-defined resolver.
 *
 * The custom entry must be an IP literal: shoes rejects a hostname DNS URL
 * without `bootstrap_url` at config load in TUN mode — the leak guard, since
 * that resolution would use the system resolver, the exact thing the block
 * exists to avoid. The form enforces it; this type just carries the values.
 */
sealed interface DnsChoice {
    data class Preset(
        val provider: DnsProvider,
    ) : DnsChoice

    @Serializable
    data class Custom(
        val type: CustomDnsType,
        /** IP literal, v4 or v6 (unbracketed). */
        val ip: String,
        /** null → the type's default (53 / 853 / 443). */
        val port: Int? = null,
        /** DoT/DoH TLS SNI (`server_name`); null → the cert must match the IP. */
        val tlsName: String? = null,
        /** DoH request path. */
        val dohPath: String = "/dns-query",
    ) : DnsChoice

    companion object {
        val Default: DnsChoice = Preset(DnsProvider.System)
    }
}

/**
 * The shoes `dns:` server URL for this custom resolver. The port is always
 * written — the type's default when unset — so the emitted URL never depends
 * on shoes' scheme-default behaviour.
 */
fun DnsChoice.Custom.shoesDnsUrl(): String {
    val host = if (':' in ip) "[$ip]" else ip
    val boundPort = port ?: type.defaultPort
    return when (type) {
        CustomDnsType.PLAIN -> "udp://$host:$boundPort"
        CustomDnsType.DOT -> "tls://$host:$boundPort"
        CustomDnsType.DOH -> "https://$host:$boundPort$dohPath"
    }
}

/**
 * The resolver IPs the platform advertises into the tunnel (Android
 * `addDnsServer`, iOS `dns-servers.txt`). Device apps send plain :53 queries
 * to these; the encrypted transport covers shoes' own lookups only.
 */
fun DnsChoice.advertisedIps(): List<String> =
    when (this) {
        is DnsChoice.Preset -> listOf(provider.ip, provider.secondaryIp).filter { it.isNotBlank() }
        is DnsChoice.Custom -> listOf(ip)
    }

private val dnsJson = Json { ignoreUnknownKeys = true }

/** JSON for the settings snapshot and the Android intent extra. */
fun DnsChoice.Custom.encodeToJson(): String = dnsJson.encodeToString(DnsChoice.Custom.serializer(), this)

/** Null for null, blank, or unparseable input — callers fall back to System. */
fun decodeCustomDnsOrNull(json: String?): DnsChoice.Custom? {
    if (json.isNullOrBlank()) return null
    return runCatching { dnsJson.decodeFromString(DnsChoice.Custom.serializer(), json) }.getOrNull()
}
```

Note: the three `DEFAULT_*_PORT` constants are declared before first use at
file scope; if the compiler complains about forward references from the enum,
move the three `private const val` lines above the enum.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.DnsChoiceTest"`
Expected: PASS, 6 tests

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests
git add shared/src/commonMain/kotlin/com/github/kvn/engine/DnsChoice.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/DnsChoiceTest.kt
git commit -m "feat(engine): DnsChoice — preset providers or one custom resolver"
```

---

### Task 2: The config generator emits the custom `dns:` block

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShoesConfigGenerator.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/ShoesConfigGeneratorTest.kt` (append)

**Interfaces:**
- Consumes: `DnsChoice`, `shoesDnsUrl()` (Task 1).
- Produces: `ShoesConfigGenerator.generate(config: ServerConfig, tunFd: Int, dns: DnsChoice): String`. The existing `DnsProvider` overloads stay and delegate (`Preset(dns)`) so the platforms compile until Task 3 migrates them; Task 3 removes them.

- [ ] **Step 1: Write the failing tests**

Append inside `ShoesConfigGeneratorTest` (imports to add: none — same package):

```kotlin
    @Test
    fun customDotEmitsTlsUrlAndServerName() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", tlsName = "dns.quad9.net"),
            )
        assertTrue("\"tls://9.9.9.9:853\"" in yaml, yaml)
        assertTrue("server_name: \"dns.quad9.net\"" in yaml, yaml)
        assertTrue("ip_strategy: ipv4_then_ipv6" in yaml, yaml)
    }

    @Test
    fun customPlainEmitsUdpUrlAndNoServerName() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Custom(CustomDnsType.PLAIN, "10.0.0.53"),
            )
        assertTrue("\"udp://10.0.0.53:53\"" in yaml, yaml)
        assertFalse("server_name" in yaml, yaml)
    }

    @Test
    fun presetSystemViaChoiceEmitsNoDnsBlock() {
        val yaml =
            ShoesConfigGenerator.generate(
                plainConfig,
                tunFd = 1,
                dns = DnsChoice.Preset(DnsProvider.System),
            )
        assertFalse("dns:" in yaml, yaml)
    }
```

(`plainConfig` already exists in the test file — it is what the current DNS
tests at lines ~134–145 use. If the local name differs, use theirs.)

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.ShoesConfigGeneratorTest"`
Expected: FAIL — no `generate` overload taking `DnsChoice`

- [ ] **Step 3: Implement**

In `ShoesConfigGenerator.kt`, change the two existing `generate` functions to
delegate and add the `DnsChoice` primary:

```kotlin
    /** Generate shoes YAML for a VLESS config. */
    fun generate(
        config: VlessConfig,
        tunFd: Int,
        dns: DnsProvider = DnsProvider.System,
    ): String = generate(config as ServerConfig, tunFd, DnsChoice.Preset(dns))

    /** Compatibility overload; Task 3 migrates the platforms and removes it. */
    fun generate(
        config: ServerConfig,
        tunFd: Int,
        dns: DnsProvider = DnsProvider.System,
    ): String = generate(config, tunFd, DnsChoice.Preset(dns))

    /** Generate shoes YAML for any supported protocol. */
    fun generate(
        config: ServerConfig,
        tunFd: Int,
        dns: DnsChoice,
    ): String =
```

The body is unchanged except the DNS condition:

```kotlin
            if (dns !is DnsChoice.Preset || dns.provider != DnsProvider.System) {
                appendDnsConfig(dns)
            }
```

Replace `appendDnsConfig` with:

```kotlin
    private fun StringBuilder.appendDnsConfig(dns: DnsChoice) {
        val url =
            when (dns) {
                is DnsChoice.Preset -> dns.provider.dohUrl
                is DnsChoice.Custom -> dns.shoesDnsUrl()
            }
        appendLine("  dns:")
        appendLine("    servers:")
        appendLine("      - url: \"$url\"")
        // server_name: TLS SNI when the certificate is not issued to the IP.
        // Documented DnsServerSpec field; presets never need it (their certs
        // cover their IPs).
        if (dns is DnsChoice.Custom) {
            dns.tlsName?.let { appendLine("        server_name: \"$it\"") }
        }
        appendLine("        ip_strategy: ipv4_then_ipv6")
        appendLine("        timeout_secs: 5")
    }
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.ShoesConfigGeneratorTest"`
Expected: PASS — the 3 new tests plus every existing one (the old
`DnsProvider` call sites in the file go through the delegating overload)

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests
git add shared/src/commonMain/kotlin/com/github/kvn/engine/ShoesConfigGenerator.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/ShoesConfigGeneratorTest.kt
git commit -m "feat(engine): the generator emits a custom dns: block from DnsChoice"
```

---

### Task 3: `DnsChoice` end to end — controller interface, persistence, both platforms

This task is one atomic compile unit: `VpnController.start`'s parameter type
changes, and every implementer (`AndroidVpnController`, `IosVpnController`,
the test fake) plus every caller (`VpnViewModel`, `MainScreen`) must move in
the same commit. The dropdown still offers presets only — the UI task is
next; this task carries `Custom` faithfully everywhere it can already exist
(a persisted snapshot).

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/vpn/VpnController.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/viewmodel/VpnViewModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/viewmodel/SavedConfig.kt` (ConfigSnapshot)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` (call sites only)
- Modify: `sharedUI/src/iosMain/kotlin/com/github/kvn/vpn/IosVpnController.kt`
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidVpnController.kt`
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/KVNVpnService.kt`
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShoesConfigGenerator.kt` (drop the compatibility overload)
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/viewmodel/VpnViewModelTest.kt` (modify + append)

**Interfaces:**
- Consumes: `DnsChoice`, `DnsChoice.Default`, `DNS_CHOICE_CUSTOM_NAME`, `advertisedIps()`, `encodeToJson()`, `decodeCustomDnsOrNull()` (Task 1); the `DnsChoice` generator overload (Task 2).
- Produces: `VpnController.start(shareLink: String, dns: DnsChoice = DnsChoice.Default)`; `VpnViewModel.dnsChoice: StateFlow<DnsChoice>` and `fun setDnsChoice(choice: DnsChoice)`; `ConfigSnapshot.customDns: String?`; `KVNVpnService.EXTRA_DNS_CUSTOM`. Task 4's UI calls `setDnsChoice`.

- [ ] **Step 1: Write the failing tests**

In `VpnViewModelTest.kt`: change the import `com.github.kvn.engine.DnsProvider`
usage — add imports:

```kotlin
import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.encodeToJson
```

Update the fake (bottom of the file):

```kotlin
    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {}
```

Append tests inside the test class (follow the file's existing pattern for
constructing the view model with a fake store — reuse its helpers):

```kotlin
    @Test
    fun customDnsRoundTripsThroughTheSnapshot() = runTest {
        val custom = DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", tlsName = "dns.quad9.net")
        val store = FakeConfigStore()
        val vm = VpnViewModel(store, FakeVpnController())
        advanceUntilIdle()

        vm.setDnsChoice(custom)
        advanceUntilIdle()

        val saved = store.lastSaved!!
        assertEquals("Custom", saved.dnsProvider)
        assertEquals(custom.encodeToJson(), saved.customDns)

        // A fresh view model loading that snapshot restores the same choice.
        val vm2 = VpnViewModel(FakeConfigStore(initial = saved), FakeVpnController())
        advanceUntilIdle()
        assertEquals(custom, vm2.dnsChoice.value)
    }

    @Test
    fun customNameWithMissingBlobFallsBackToSystem() = runTest {
        val snapshot = ConfigSnapshot(dnsProvider = "Custom", customDns = null)
        val vm = VpnViewModel(FakeConfigStore(initial = snapshot), FakeVpnController())
        advanceUntilIdle()
        assertEquals(DnsChoice.Default, vm.dnsChoice.value)
    }
```

Adapt `FakeConfigStore` to record `lastSaved` and accept an `initial`
snapshot if it does not already (the file's fake at ~line 295 has `saveCount`;
add `var lastSaved: ConfigSnapshot? = null` set in `save`, and an
`initial: ConfigSnapshot = ConfigSnapshot()` constructor parameter returned
from `load`). Keep `saveCount` — other tests use it.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.viewmodel.VpnViewModelTest"`
Expected: FAIL — `Unresolved reference 'setDnsChoice'` / override mismatch

- [ ] **Step 3: Interface, snapshot, view model**

`VpnController.kt` — replace the import and the signature:

```kotlin
import com.github.kvn.engine.DnsChoice
```

```kotlin
    /** Start (or re-start) the tunnel using the given VLESS URL. */
    fun start(shareLink: String, dns: DnsChoice = DnsChoice.Default)
```

`SavedConfig.kt` — `ConfigSnapshot` gains one field after `dnsProvider`:

```kotlin
    /**
     * JSON of [com.github.kvn.engine.DnsChoice.Custom] when [dnsProvider] is
     * `"Custom"`; null otherwise. Old snapshots deserialize with null.
     */
    val customDns: String? = null,
```

`VpnViewModel.kt` — replace the `dnsProvider` flow and its uses:

```kotlin
    val dnsChoice: StateFlow<DnsChoice>
        field = MutableStateFlow(DnsChoice.Default)
```

Load (in `init`):

```kotlin
            dnsChoice.value =
                if (snapshot.dnsProvider == DNS_CHOICE_CUSTOM_NAME) {
                    decodeCustomDnsOrNull(snapshot.customDns) ?: DnsChoice.Default
                } else {
                    DnsProvider.entries.firstOrNull { it.name == snapshot.dnsProvider }
                        ?.let { DnsChoice.Preset(it) }
                        ?: DnsChoice.Default
                }
```

Setter (replaces `setDnsProvider`):

```kotlin
    fun setDnsChoice(choice: DnsChoice) {
        dnsChoice.value = choice
        persist()
    }
```

Persist:

```kotlin
                    dnsProvider =
                        when (val c = dnsChoice.value) {
                            is DnsChoice.Preset -> c.provider.name
                            is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME
                        },
                    customDns = (dnsChoice.value as? DnsChoice.Custom)?.encodeToJson(),
```

Start call site: `vpnController.start(target.shareLink, dnsChoice.value)`.
Imports to add: `DnsChoice`, `DNS_CHOICE_CUSTOM_NAME`, `decodeCustomDnsOrNull`,
`encodeToJson`; keep `DnsProvider`.

`MainScreen.kt` — mechanical: `viewModel.dnsProvider` → `viewModel.dnsChoice`,
`vpnController.start(current.shareLink, dnsChoice)`, and the selector call
becomes (still preset-only until Task 4):

```kotlin
                    DnsProviderSelector(
                        current = dnsChoice,
                        onSelect = { viewModel.setDnsChoice(it) },
                    )
```

with `DnsProviderSelector`'s signature updated to
`current: DnsChoice, onSelect: (DnsChoice) -> Unit` and its dropdown items
emitting `DnsChoice.Preset(provider)`; the text field shows
`when (current) { is DnsChoice.Preset -> current.provider.label; is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME }`
and the check-mark compares `current == DnsChoice.Preset(provider)`. Task 4
renames and extends this composable.

- [ ] **Step 4: iOS controller**

`IosVpnController.kt` — signature `override fun start(shareLink: String, dns: DnsChoice)`;
the generator call passes `dns` (now the `DnsChoice` overload); the advertised
IPs become:

```kotlin
            val dnsServers = dns.advertisedIps().joinToString(",")
```

Imports: swap `DnsProvider` for `DnsChoice` + `advertisedIps`.

- [ ] **Step 5: Android controller and service**

`AndroidVpnController.kt`:
- `override fun start(shareLink: String, dns: DnsChoice)`; the log line uses
  `dns` (`"dns=$dns"` — `Custom` is a data class, `Preset` prints its enum).
- `requestConsent` lambda type becomes
  `(shareLink: String, dns: DnsChoice, prepareIntent: Intent) -> Unit`, and
  `pendingDns` becomes `remember { mutableStateOf<DnsChoice>(DnsChoice.Default) }`.
- `startService` companion:

```kotlin
        fun startService(context: Context, shareLink: String, dns: DnsChoice = DnsChoice.Default) {
            VpnStateHolder.update(VpnState.Connecting)
            context.startService(
                Intent(context, KVNVpnService::class.java)
                    .setAction(KVNVpnService.ACTION_START)
                    .putExtra(KVNVpnService.EXTRA_SHARE_LINK, shareLink)
                    .putExtra(
                        KVNVpnService.EXTRA_DNS_PROVIDER,
                        when (dns) {
                            is DnsChoice.Preset -> dns.provider.name
                            is DnsChoice.Custom -> DNS_CHOICE_CUSTOM_NAME
                        },
                    )
                    .putExtra(
                        KVNVpnService.EXTRA_DNS_CUSTOM,
                        (dns as? DnsChoice.Custom)?.encodeToJson(),
                    ),
            )
        }
```

`KVNVpnService.kt`:
- `@Volatile private var activeDns: DnsChoice = DnsChoice.Default`
- `ACTION_START` decoding:

```kotlin
                val dnsName = intent.getStringExtra(EXTRA_DNS_PROVIDER)
                activeDns =
                    if (dnsName == DNS_CHOICE_CUSTOM_NAME) {
                        decodeCustomDnsOrNull(intent.getStringExtra(EXTRA_DNS_CUSTOM))
                            ?: DnsChoice.Default
                    } else {
                        DnsProvider.entries.firstOrNull { it.name == dnsName }
                            ?.let { DnsChoice.Preset(it) }
                            ?: DnsChoice.Default
                    }
```

- The TUN builder advertises every IP of the choice (this deliberately adds
  the presets' secondary, which iOS already advertised):
  replace `.addDnsServer(activeDns.ip)` with
  `.apply { activeDns.advertisedIps().forEach(::addDnsServer) }`.
- `yamlFor` is unchanged in shape — `ShoesConfigGenerator.generate(cfg, tunFd, activeDns)`
  now resolves to the `DnsChoice` overload.
- Companion gains:

```kotlin
        const val EXTRA_DNS_CUSTOM = "com.github.kvn.extra.DNS_CUSTOM"
```

- Imports: `DnsChoice`, `DNS_CHOICE_CUSTOM_NAME`, `advertisedIps`,
  `decodeCustomDnsOrNull` (keep `DnsProvider`).

- [ ] **Step 6: Remove the generator's compatibility overload**

In `ShoesConfigGenerator.kt`, delete the
`generate(config: ServerConfig, tunFd: Int, dns: DnsProvider)` compatibility
overload added in Task 2 and re-point the `VlessConfig` overload's delegation
at the `DnsChoice` primary (it already passes `DnsChoice.Preset(dns)`).
`ShoesConfigGeneratorTest`'s existing DNS tests then need their argument
updated from `dns = DnsProvider.Cloudflare` to
`dns = DnsChoice.Preset(DnsProvider.Cloudflare)` (two call sites, ~lines
134/144).

- [ ] **Step 7: Run all module tests**

Run: `./gradlew :shared:allTests :sharedUI:testAndroidHostTest :androidApp:assembleDebug`
Expected: PASS / BUILD SUCCESSFUL — the 2 new view-model tests green, every
existing test green, Android compiles.

- [ ] **Step 8: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests
git add -A shared/src sharedUI/src androidApp/src
git commit -m "feat: DnsChoice threads end to end — controller, snapshot, both platforms"
```

---

### Task 4: The Custom entry in the dropdown, with inline fields

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/CustomDnsModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt` (`DnsProviderSelector` and below)
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml` + `values-ru`, `values-de`, `values-nl`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/CustomDnsModelTest.kt` (create)

**Interfaces:**
- Consumes: `DnsChoice.Custom`, `CustomDnsType`, `isIpLiteral` (shared), `setDnsChoice` (Task 3).
- Produces: `internal data class CustomDnsInput(val type: CustomDnsType = CustomDnsType.DOT, val ip: String = "", val port: String = "", val tlsName: String = "", val dohPath: String = "/dns-query")` with `fun toCustomOrNull(): DnsChoice.Custom?` and `fun fromCustom(custom: DnsChoice.Custom): CustomDnsInput` (companion).

- [ ] **Step 1: Write the failing tests**

Create `sharedUI/src/commonTest/kotlin/com/github/kvn/component/CustomDnsModelTest.kt`:

```kotlin
package com.github.kvn.component

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CustomDnsModelTest {
    @Test
    fun validFieldsBuildTheCustomChoice() {
        val input =
            CustomDnsInput(
                type = CustomDnsType.DOT,
                ip = " 9.9.9.9 ",
                port = "",
                tlsName = "dns.quad9.net",
            )
        assertEquals(
            DnsChoice.Custom(CustomDnsType.DOT, "9.9.9.9", port = null, tlsName = "dns.quad9.net"),
            input.toCustomOrNull(),
        )
    }

    @Test
    fun hostnameInTheIpFieldIsRejected() {
        assertNull(CustomDnsInput(type = CustomDnsType.DOH, ip = "dns.nextdns.io").toCustomOrNull())
    }

    @Test
    fun portMustBeInRange() {
        val base = CustomDnsInput(type = CustomDnsType.PLAIN, ip = "10.0.0.53")
        assertEquals(5353, base.copy(port = "5353").toCustomOrNull()?.port)
        assertNull(base.copy(port = "0").toCustomOrNull())
        assertNull(base.copy(port = "65536").toCustomOrNull())
        assertNull(base.copy(port = "abc").toCustomOrNull())
    }

    @Test
    fun dohPathMustStartWithSlash() {
        val base = CustomDnsInput(type = CustomDnsType.DOH, ip = "1.1.1.1")
        assertEquals("/abc123", base.copy(dohPath = "/abc123").toCustomOrNull()?.dohPath)
        assertNull(base.copy(dohPath = "abc123").toCustomOrNull())
    }

    @Test
    fun blankTlsNameBecomesNullAndPlainDropsTlsFields() {
        val dot = CustomDnsInput(type = CustomDnsType.DOT, ip = "9.9.9.9", tlsName = "  ")
        assertNull(dot.toCustomOrNull()?.tlsName)

        // A plain resolver carries no TLS name even if the field held one
        // from a previous type selection.
        val plain = CustomDnsInput(type = CustomDnsType.PLAIN, ip = "10.0.0.53", tlsName = "left.over")
        assertNull(plain.toCustomOrNull()?.tlsName)
    }

    @Test
    fun inputRoundTripsFromAnExistingCustom() {
        val custom = DnsChoice.Custom(CustomDnsType.DOH, "1.1.1.1", port = 8443, dohPath = "/dns")
        assertEquals(custom, CustomDnsInput.fromCustom(custom).toCustomOrNull())
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.CustomDnsModelTest"`
Expected: FAIL — `Unresolved reference 'CustomDnsInput'`

- [ ] **Step 3: Implement the model**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/CustomDnsModel.kt`:

```kotlin
package com.github.kvn.component

import com.github.kvn.engine.CustomDnsType
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.isIpLiteral

private const val MAX_PORT = 65535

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
        if (!isIpLiteral(trimmedIp)) return null
        val parsedPort =
            when {
                port.isBlank() -> null
                else -> port.trim().toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: return null
            }
        if (type == CustomDnsType.DOH && !dohPath.startsWith("/")) return null
        return DnsChoice.Custom(
            type = type,
            ip = trimmedIp,
            port = parsedPort,
            // TLS fields belong to the TLS transports only.
            tlsName = tlsName.trim().takeIf { it.isNotEmpty() && type != CustomDnsType.PLAIN },
            dohPath = if (type == CustomDnsType.DOH) dohPath else "/dns-query",
        )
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
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.CustomDnsModelTest"`
Expected: PASS, 6 tests

- [ ] **Step 5: Add the strings**

`values/strings.xml` (next to `dns_hint`/`doh_label`):

```xml
    <string name="dns_custom_label">Custom</string>
    <string name="dns_type_hint">Type</string>
    <string name="dns_ip_hint">Resolver IP</string>
    <string name="dns_ip_supporting">Must be an IP address. Device queries use plain DNS on port 53 against it; the encrypted transport covers the app’s own lookups.</string>
    <string name="dns_port_hint">Port</string>
    <string name="dns_port_supporting">Default %1$s</string>
    <string name="dns_tls_name_hint">TLS hostname</string>
    <string name="dns_tls_name_supporting">Needed when the certificate is not issued to the IP.</string>
    <string name="dns_doh_path_hint">Path</string>
```

(Use a real apostrophe, not `\'` — Compose resources render the escape
literally; `’` or `'` both work.)

`values-ru/strings.xml`:

```xml
    <string name="dns_custom_label">Свой</string>
    <string name="dns_type_hint">Тип</string>
    <string name="dns_ip_hint">IP резолвера</string>
    <string name="dns_ip_supporting">Только IP-адрес. Запросы устройства идут к нему обычным DNS на порт 53; шифрованный транспорт используется для собственных запросов приложения.</string>
    <string name="dns_port_hint">Порт</string>
    <string name="dns_port_supporting">По умолчанию %1$s</string>
    <string name="dns_tls_name_hint">Имя TLS</string>
    <string name="dns_tls_name_supporting">Нужно, если сертификат выдан не на IP.</string>
    <string name="dns_doh_path_hint">Путь</string>
```

`values-de/strings.xml`:

```xml
    <string name="dns_custom_label">Eigener</string>
    <string name="dns_type_hint">Typ</string>
    <string name="dns_ip_hint">Resolver-IP</string>
    <string name="dns_ip_supporting">Muss eine IP-Adresse sein. Geräteabfragen gehen als einfaches DNS auf Port 53 dorthin; der verschlüsselte Transport gilt für die eigenen Abfragen der App.</string>
    <string name="dns_port_hint">Port</string>
    <string name="dns_port_supporting">Standard %1$s</string>
    <string name="dns_tls_name_hint">TLS-Hostname</string>
    <string name="dns_tls_name_supporting">Nötig, wenn das Zertifikat nicht auf die IP ausgestellt ist.</string>
    <string name="dns_doh_path_hint">Pfad</string>
```

`values-nl/strings.xml`:

```xml
    <string name="dns_custom_label">Eigen</string>
    <string name="dns_type_hint">Type</string>
    <string name="dns_ip_hint">Resolver-IP</string>
    <string name="dns_ip_supporting">Moet een IP-adres zijn. Apparaatverzoeken gaan als gewoon DNS naar poort 53; het versleutelde transport geldt voor de eigen verzoeken van de app.</string>
    <string name="dns_port_hint">Poort</string>
    <string name="dns_port_supporting">Standaard %1$s</string>
    <string name="dns_tls_name_hint">TLS-hostnaam</string>
    <string name="dns_tls_name_supporting">Nodig als het certificaat niet op het IP is uitgegeven.</string>
    <string name="dns_doh_path_hint">Pad</string>
```

- [ ] **Step 6: Wire the UI**

In `MainScreen.kt`, rename `DnsProviderSelector` → `DnsChoiceSelector` (update
its one call site) and extend it:

```kotlin
@Composable
private fun DnsChoiceSelector(
    current: DnsChoice,
    onSelect: (DnsChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    // The draft survives invalid intermediate states; `current` only moves
    // when the draft validates, so the previous choice stays active.
    var customInput by
        remember {
            mutableStateOf(
                (current as? DnsChoice.Custom)?.let { CustomDnsInput.fromCustom(it) }
                    ?: CustomDnsInput(),
            )
        }
    var customMode by remember { mutableStateOf(current is DnsChoice.Custom) }

    fun applyDraft(next: CustomDnsInput) {
        customInput = next
        next.toCustomOrNull()?.let(onSelect)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 12.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it },
        ) {
            OutlinedTextField(
                value =
                    when {
                        customMode -> stringResource(Res.string.dns_custom_label)
                        current is DnsChoice.Preset -> current.provider.label
                        else -> stringResource(Res.string.dns_custom_label)
                    },
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(Res.string.dns_hint)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                shape = RoundedCornerShape(12.dp),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                DnsProvider.entries.forEach { provider ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(provider.label)
                                if (provider.dohUrl.isNotEmpty()) {
                                    Text(
                                        text = stringResource(Res.string.doh_label),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                        onClick = {
                            customMode = false
                            onSelect(DnsChoice.Preset(provider))
                            expanded = false
                        },
                        trailingIcon =
                            if (!customMode && current == DnsChoice.Preset(provider)) {
                                {
                                    Icon(
                                        imageVector = vectorResource(Res.drawable.ic_check),
                                        contentDescription = null,
                                    )
                                }
                            } else {
                                null
                            },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.dns_custom_label)) },
                    onClick = {
                        customMode = true
                        // Apply immediately when the draft already validates
                        // (re-selecting a stored custom); otherwise the
                        // previous choice stays active until it does.
                        customInput.toCustomOrNull()?.let(onSelect)
                        expanded = false
                    },
                    trailingIcon =
                        if (customMode) {
                            {
                                Icon(
                                    imageVector = vectorResource(Res.drawable.ic_check),
                                    contentDescription = null,
                                )
                            }
                        } else {
                            null
                        },
                )
            }
        }
        if (customMode) {
            CustomDnsFields(input = customInput, onInputChange = ::applyDraft)
        }
    }
}
```

Add below it (uses `FormField` and `LabelledDropdown` from
`com.github.kvn.component`, already imported into MainScreen or add the
imports):

```kotlin
@Composable
private fun CustomDnsFields(
    input: CustomDnsInput,
    onInputChange: (CustomDnsInput) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LabelledDropdown(
            label = stringResource(Res.string.dns_type_hint),
            value = input.type.label,
            options = CustomDnsType.entries.map { it to it.label },
            onSelect = { onInputChange(input.copy(type = it)) },
        )
        FormField(
            value = input.ip,
            onValueChange = { onInputChange(input.copy(ip = it)) },
            label = stringResource(Res.string.dns_ip_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_ip_supporting),
        )
        FormField(
            value = input.port,
            onValueChange = { next -> onInputChange(input.copy(port = next.filter { it.isDigit() })) },
            label = stringResource(Res.string.dns_port_hint),
            modifier = Modifier.fillMaxWidth(),
            supporting = stringResource(Res.string.dns_port_supporting, input.type.defaultPort.toString()),
        )
        if (input.type != CustomDnsType.PLAIN) {
            FormField(
                value = input.tlsName,
                onValueChange = { onInputChange(input.copy(tlsName = it)) },
                label = stringResource(Res.string.dns_tls_name_hint),
                modifier = Modifier.fillMaxWidth(),
                supporting = stringResource(Res.string.dns_tls_name_supporting),
            )
        }
        if (input.type == CustomDnsType.DOH) {
            FormField(
                value = input.dohPath,
                onValueChange = { onInputChange(input.copy(dohPath = it)) },
                label = stringResource(Res.string.dns_doh_path_hint),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
```

Add the string imports MainScreen needs
(`kvn.sharedui.generated.resources.dns_custom_label` … `dns_doh_path_hint`)
and `com.github.kvn.engine.CustomDnsType`, `com.github.kvn.component.CustomDnsInput`,
`com.github.kvn.component.FormField`, `com.github.kvn.component.LabelledDropdown`
(both are `internal` in `component/FormFields.kt`, so MainScreen can use them
directly).

- [ ] **Step 7: Run the module tests and build the app**

Run: `./gradlew :sharedUI:testAndroidHostTest :androidApp:assembleDebug`
Expected: PASS / BUILD SUCCESSFUL

- [ ] **Step 8: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests
git add sharedUI/src androidApp/src
git commit -m "feat(ui): custom DNS resolver entry — Plain/DoT/DoH fields under the dropdown"
```

---

### Task 5: Docs and on-device verification

**Files:**
- Modify: `CLAUDE.md` (Key Technical Decisions — Encrypted DNS bullet)
- Modify: `AGENTS.md` (if its DNS wording names only the three presets)

- [ ] **Step 1: Update the docs**

In `CLAUDE.md`, extend the **Encrypted DNS** bullet's first sentence to:

```
- **Encrypted DNS** — configurable DoH providers (Cloudflare/Google/Quad9) plus one custom resolver (Plain UDP / DoT / DoH, IP-literal only) via the sealed `DnsChoice`; emitted in shoes YAML `dns:` section (custom entries may add `server_name`).
```

Leave the rest of the bullet (the 0.2.18 history and the iOS
`dns-servers.txt` sentence) as is. Check `AGENTS.md` with
`grep -n -i dns AGENTS.md` and align any sentence that says the dropdown is
presets-only.

- [ ] **Step 2: Manual emulator pass**

Build and install (`./gradlew :androidApp:installDebug`), then:

- Select **Custom**, type DoT, IP `9.9.9.9`, TLS hostname `dns.quad9.net`,
  leave port blank. Connect with any working server. Confirm the tunnel
  connects and traffic flows (the generated YAML carries
  `tls://9.9.9.9:853` + `server_name: "dns.quad9.net"` — visible in the
  service log or by temporarily logging the YAML).
- Enter a hostname (`dns.quad9.net`) in the IP field: the selection must not
  change (the previous provider stays active; no crash, no half-applied
  state).
- Kill and relaunch the app: the Custom selection and its fields are
  restored from the snapshot.
- Switch back to Cloudflare, connect: unchanged preset behaviour.

- [ ] **Step 3: Commit**

```bash
git add CLAUDE.md AGENTS.md
git commit -m "docs: the DNS setting covers one custom Plain/DoT/DoH resolver"
```
