# NaiveProxy / mieru Form Editors + Hysteria2 Field-Loss Fix — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every protocol KVN supports becomes editable through form fields: add NaiveProxy and mieru editors, and stop the Hysteria2 form from silently dropping `portHopping` and `verify` on save.

**Architecture:** Extend the existing flat `FormInput` share-link form model — both new protocols are share-link protocols with two to four fields, unlike the WireGuard case that earned a parallel path. The one new piece of `shared` logic is `percentEncode`, the inverse of `percentDecode`, because the new links carry `username:password@` userinfo. After the last task `formProtocolOrNull()` never returns null and is renamed `formProtocol()`.

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform 1.12.0, kotlin.test, ktlint + detekt.

**Spec:** `docs/superpowers/specs/2026-08-29-protocol-form-editors-design.md`

## Global Constraints

- **Static analysis gate.** `./gradlew ktlintCheck detekt` runs pre-commit. Never `--no-verify`. Do not run `ktlintFormat` (it ignores the baseline and reformats unrelated files); hand-fix instead. Baselines change only via `./gradlew regenerateAnalysisBaselines`, and only after checking per-rule counts did not increase (the ktlint baseline is line/column-anchored, so edits above baselined lines redden the gate without adding debt — see CLAUDE.md).
- **Append, don't insert, in `ShareLinkParser.kt`.** New code goes at the *end* of the file so no baselined line below an edit shifts.
- **Do not fabricate link fields.** Every link the writer emits must parse with the existing parsers, unchanged. The parsers are the grammar.
- **`percentDecode` is byte-naive** (each `%XX` → one char, `+` → space, no UTF-8 grouping). The encoder must be its exact inverse and no more: encode only structure-breaking ASCII, pass non-ASCII through verbatim.
- **JVM target 17**, package `com.github.kvn.engine` (shared) / `com.github.kvn.component` (sharedUI). ktlint forbids wildcard imports; detekt flags magic numbers — use named constants.

---

### Task 1: `percentEncode` in `shared`

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShareLinkParser.kt` (append at end of file)
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/PercentEncodeTest.kt` (create)

**Interfaces:**
- Consumes: `percentDecode` (internal, same file).
- Produces: `fun percentEncode(s: String): String` — **public**, because its caller (`FormInput.toShareLink()`) lives in the `sharedUI` module. Tasks 2 and 3 call it.

- [ ] **Step 1: Write the failing test**

Create `shared/src/commonTest/kotlin/com/github/kvn/engine/PercentEncodeTest.kt`:

```kotlin
package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class PercentEncodeTest {
    @Test
    fun `every structure-breaking character round-trips`() {
        val hostile = "p@ss:w%rd#1+x/y z?&="

        assertEquals(hostile, percentDecode(percentEncode(hostile)))
    }

    @Test
    fun `encoded output contains no raw reserved characters`() {
        val encoded = percentEncode("p@ss:w#rd")

        assertEquals("p%40ss%3Aw%23rd", encoded)
    }

    @Test
    fun `non-ascii passes through verbatim and still round-trips`() {
        // percentDecode is byte-naive: encoding UTF-8 %XX sequences would NOT
        // round-trip through it. Passing non-ASCII through raw does.
        assertEquals("пароль", percentEncode("пароль"))
        assertEquals("пароль", percentDecode(percentEncode("пароль")))
    }

    @Test
    fun `ordinary credentials are untouched`() {
        assertEquals("s3cret-Pass_word.123~", percentEncode("s3cret-Pass_word.123~"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.PercentEncodeTest"`
Expected: FAIL — `Unresolved reference 'percentEncode'`

- [ ] **Step 3: Write the implementation**

Append at the **end** of `shared/src/commonMain/kotlin/com/github/kvn/engine/ShareLinkParser.kt` (after `padBase64`):

```kotlin
/** The characters [percentEncode] escapes: everything that breaks link structure. */
private const val RESERVED_LINK_CHARS = "%:@#?&=+/ "

private const val HEX_RADIX = 16
private const val HEX_WIDTH = 2

/**
 * Minimal percent-encoding for the link writers — the inverse of [percentDecode].
 *
 * Public because the writer, `FormInput.toShareLink` in `sharedUI`, is in
 * another module (a KDoc `[]` link would not resolve from here). Escapes only the ASCII characters that would mis-split a
 * link (`:` and `@` in userinfo, `#` before the fragment, `?`/`&`/`=` in the
 * query, `%` itself, and `+`/space which that decoder maps to space).
 *
 * Deliberately not UTF-8: [percentDecode] turns each `%XX` into one char with
 * no byte grouping, so multi-byte encoding would not round-trip. Non-ASCII
 * passes through verbatim, which that decoder also leaves alone.
 */
fun percentEncode(s: String): String =
    buildString {
        for (c in s) {
            if (c in RESERVED_LINK_CHARS) {
                append('%')
                append(c.code.toString(HEX_RADIX).uppercase().padStart(HEX_WIDTH, '0'))
            } else {
                append(c)
            }
        }
    }
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.PercentEncodeTest"`
Expected: PASS, 4 tests

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests
git add shared/src/commonMain/kotlin/com/github/kvn/engine/ShareLinkParser.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/PercentEncodeTest.kt
git commit -m "feat(engine): add percentEncode, the inverse of percentDecode"
```

---

### Task 2: Hysteria2 stops losing `portHopping` and `verify`

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ServerConfig.kt:224` (visibility only)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt` (`Hysteria2Fields`)
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml` + `values-ru`, `values-de`, `values-nl`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt` (append)
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormStateTest.kt` (create)

**Interfaces:**
- Consumes: `percentEncode` (Task 1), `isValidPortSpec` (made public here), `Hysteria2Config.portHopping` / `verify`.
- Produces: `FormInput.portHopping: String`, `FormInput.insecure: Boolean`, seeded and serialised. Task 3 leaves them untouched.

**The bug being fixed:** `Hysteria2Config` models `portHopping` and `verify`; the form seeds neither and writes a single-port link with no `insecure=1`, so editing any field of such a config strips both settings. Also fixed in passing: the parser percent-decodes the hy2 password but the writer never encoded it, so a password containing `@` or `#` did not round-trip.

- [ ] **Step 1: Write the failing tests**

Append inside `ConfigFormModelTest` (before the closing brace):

```kotlin
    @Test
    fun hysteria2PortHoppingAndInsecureSurviveTheRoundTrip() {
        // The field-loss bug this task fixes: both settings were silently
        // stripped by an edit that touched neither.
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "203.0.113.7",
                port = 20000,
                name = "HY2",
                password = "s3cret",
                portHopping = "20000-50000",
                insecure = true,
            )
        val link = input.toShareLink()

        assertTrue(":20000-50000" in link, link)
        val parsed = assertIs<Hysteria2Config>(parseShareLink(link))
        assertEquals("20000-50000", parsed.portHopping)
        assertEquals(20000, parsed.port)
        assertFalse(parsed.verify)
    }

    @Test
    fun hysteria2WithoutHoppingStillWritesASinglePortAuthority() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "s3cret",
            )
        val parsed = assertIs<Hysteria2Config>(parseShareLink(input.toShareLink()))

        assertEquals(443, parsed.port)
        assertNull(parsed.portHopping)
        assertTrue(parsed.verify)
    }

    @Test
    fun hysteria2HostilePasswordRoundTrips() {
        // The parser percent-decodes the password; the writer must encode it
        // or a password containing @ or # mis-splits the link.
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "example.com",
                port = 443,
                name = "HY2",
                password = "p@ss:w#rd",
            )
        val parsed = assertIs<Hysteria2Config>(parseShareLink(input.toShareLink()))

        assertEquals("p@ss:w#rd", parsed.password)
    }

    @Test
    fun hysteria2InvalidPortHoppingIsIncomplete() {
        val input =
            FormInput(
                protocol = FormProtocol.HYSTERIA2,
                host = "203.0.113.7",
                port = 443,
                name = "HY2",
                password = "p",
            )
        assertTrue(input.isComplete())
        assertTrue(input.copy(portHopping = "20000-50000").isComplete())
        assertFalse(input.copy(portHopping = "not-ports").isComplete())
        assertFalse(input.copy(portHopping = "50000-20000").isComplete())
    }
```

Create `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormStateTest.kt`:

```kotlin
package com.github.kvn.component

import com.github.kvn.engine.Hysteria2Config
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class ConfigFormStateTest {
    @Test
    fun hysteria2SeedsAndRoundTripsPortHoppingAndInsecure() {
        // The loss happened in seeding: the state never read these fields, so
        // toInput() rebuilt the config without them.
        val config =
            Hysteria2Config(
                password = "p",
                host = "203.0.113.7",
                port = 20000,
                verify = false,
                portHopping = "20000-50000",
            )

        val state = ConfigFormState(FormProtocol.HYSTERIA2, config, "HY2")
        val reparsed = assertIs<Hysteria2Config>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("20000-50000", reparsed.portHopping)
        assertFalse(reparsed.verify)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: FAIL — `Cannot find a parameter with this name: portHopping`

- [ ] **Step 3: Make `isValidPortSpec` public**

In `shared/src/commonMain/kotlin/com/github/kvn/engine/ServerConfig.kt:224`, change

```kotlin
internal fun isValidPortSpec(spec: String): Boolean {
```

to

```kotlin
fun isValidPortSpec(spec: String): Boolean {
```

and append one sentence to its KDoc paragraph (which currently ends "...surfaces as a tunnel that never starts."):

```
 * Public because the Hysteria2 form in `sharedUI` gates its Save button on
 * the same predicate.
```

- [ ] **Step 4: Extend `FormInput`, `isComplete`, `toShareLink`**

In `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt`:

Add imports:

```kotlin
import com.github.kvn.engine.isValidPortSpec
import com.github.kvn.engine.percentEncode
```

Add to `FormInput` after `val ssPassword: String = "",`:

```kotlin
    /** Hysteria2 multi-port spec, e.g. "20000-50000". Blank means no hopping. */
    val portHopping: String = "",
    /** Hysteria2: skip certificate verification. Maps to `verify = !insecure`. */
    val insecure: Boolean = false,
```

In `isComplete()`, replace the `FormProtocol.HYSTERIA2` branch:

```kotlin
        FormProtocol.HYSTERIA2 ->
            password.isNotBlank() &&
                (portHopping.isBlank() || isValidPortSpec(portHopping.trim()))
```

In `toShareLink()`, replace the `FormProtocol.HYSTERIA2` branch:

```kotlin
        FormProtocol.HYSTERIA2 -> {
            val params =
                buildList {
                    if (sni.isNotBlank()) add("sni" to sni.trim())
                    if (obfsPassword.isNotBlank()) {
                        // shoes implements Salamander only, and the parser rejects
                        // anything else rather than ignoring it.
                        add("obfs" to "salamander")
                        add("obfs-password" to obfsPassword.trim())
                    }
                    if (insecure) add("insecure" to "1")
                }
            // The multi-port form puts the spec where the port goes; shoes
            // then never dials the single port. parseHysteria2Authority reads
            // this shape back, deriving `port` as the spec's first value.
            val hy2Authority = "${host.trim()}:${portHopping.trim().ifBlank { port.toString() }}"
            val query = if (params.isEmpty()) "" else "?${params.toQuery()}"
            "hy2://${percentEncode(password.trim())}@$hy2Authority$query#$tag"
        }
```

- [ ] **Step 5: Seed the new fields in `ConfigFormState`**

In `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt`, after `var obfsPassword by mutableStateOf(hysteria2?.obfsPassword.orEmpty())`:

```kotlin
    var portHopping by mutableStateOf(hysteria2?.portHopping.orEmpty())
    var insecure by mutableStateOf(hysteria2?.verify == false)
```

and in `toInput()`, after `obfsPassword = obfsPassword,`:

```kotlin
            portHopping = portHopping,
            insecure = insecure,
```

- [ ] **Step 6: Run the model and state tests**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: PASS — 5 new tests green, existing `hysteria2WithoutObfsEmitsNoQueryString` still green (an `insecure = false` default adds no query)

- [ ] **Step 7: Add the strings**

In `sharedUI/src/commonMain/composeResources/values/strings.xml`, next to the other hy2 strings (`obfs_password_*`):

```xml
    <string name="port_hopping_hint">Port hopping</string>
    <string name="port_hopping_supporting">Optional, e.g. 20000-50000 or 1234,5000-6000. Replaces the port. On iOS the server address must be an IP.</string>
    <string name="verify_cert_label">Verify server certificate</string>
    <string name="verify_cert_supporting">Turn off only for a self-signed test server.</string>
```

`values-ru/strings.xml`:

```xml
    <string name="port_hopping_hint">Смена портов</string>
    <string name="port_hopping_supporting">Необязательно, напр. 20000-50000 или 1234,5000-6000. Заменяет порт. На iOS адрес сервера должен быть IP.</string>
    <string name="verify_cert_label">Проверять сертификат сервера</string>
    <string name="verify_cert_supporting">Отключайте только для тестового сервера с самоподписанным сертификатом.</string>
```

`values-de/strings.xml`:

```xml
    <string name="port_hopping_hint">Port-Hopping</string>
    <string name="port_hopping_supporting">Optional, z. B. 20000-50000 oder 1234,5000-6000. Ersetzt den Port. Unter iOS muss die Serveradresse eine IP sein.</string>
    <string name="verify_cert_label">Serverzertifikat überprüfen</string>
    <string name="verify_cert_supporting">Nur für einen Testserver mit selbstsigniertem Zertifikat deaktivieren.</string>
```

`values-nl/strings.xml`:

```xml
    <string name="port_hopping_hint">Port hopping</string>
    <string name="port_hopping_supporting">Optioneel, bijv. 20000-50000 of 1234,5000-6000. Vervangt de poort. Op iOS moet het serveradres een IP zijn.</string>
    <string name="verify_cert_label">Servercertificaat verifiëren</string>
    <string name="verify_cert_supporting">Alleen uitschakelen voor een testserver met zelfondertekend certificaat.</string>
```

- [ ] **Step 8: Add the fields to `Hysteria2Fields`**

In `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt`, add imports:

```kotlin
import kvn.sharedui.generated.resources.port_hopping_hint
import kvn.sharedui.generated.resources.port_hopping_supporting
import kvn.sharedui.generated.resources.verify_cert_label
import kvn.sharedui.generated.resources.verify_cert_supporting
```

Replace `Hysteria2Fields` with:

```kotlin
@Composable
private fun Hysteria2Fields(state: ConfigFormState) {
    SniField(state)
    FormField(
        value = state.obfsPassword,
        onValueChange = { state.obfsPassword = it },
        label = stringResource(Res.string.obfs_password_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.obfs_password_supporting),
        secret = true,
    )
    FormField(
        value = state.portHopping,
        onValueChange = { state.portHopping = it },
        label = stringResource(Res.string.port_hopping_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.port_hopping_supporting),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(Res.string.verify_cert_label),
            style = MaterialTheme.typography.bodyMedium,
        )
        // The switch shows verify (on = safe default); the model stores the
        // link's spelling, insecure.
        Switch(checked = !state.insecure, onCheckedChange = { state.insecure = !it })
    }
    Text(
        text = stringResource(Res.string.verify_cert_supporting),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
```

An invalid port-hopping spec keeps Save disabled via `isComplete()` — no inline error component exists in this form (completeness gating is its existing idiom), so don't invent one.

- [ ] **Step 9: Run the full gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests
git add shared/src/commonMain/kotlin/com/github/kvn/engine/ServerConfig.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt \
        sharedUI/src/commonMain/composeResources/values/strings.xml \
        sharedUI/src/commonMain/composeResources/values-ru/strings.xml \
        sharedUI/src/commonMain/composeResources/values-de/strings.xml \
        sharedUI/src/commonMain/composeResources/values-nl/strings.xml \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormStateTest.kt
git commit -m "fix(ui): Hysteria2 form carries portHopping and verify instead of dropping them"
```

---

### Task 3: NaiveProxy and mieru editors

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt`
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml` + `values-ru`, `values-de`, `values-nl`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt` (modify + append)
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormStateTest.kt` (append)

**Interfaces:**
- Consumes: `percentEncode` (Task 1); `NaiveProxyConfig`, `MieruConfig`, `parseShareLink`.
- Produces: `FormProtocol.NAIVEPROXY`, `FormProtocol.MIERU`, `FormInput.username`. Task 4 relies on the two enum entries being mapped.

**Grammar the writer must satisfy** (the parsers are unchanged and are the source of truth):

- `parseNaiveProxyUrl` reads `naive+https://user:pass@host:port#tag`, splitting userinfo on its **first** `:` and the link on its **first** `@` — so both credentials must be percent-encoded. It always sets `sni = host`; the link has nowhere to carry a divergent SNI, which is why the form has no SNI field.
- `parseMieruUrl` reads `mierus://user:pass@host?params#tag`: the authority carries **no port** — `port` and `protocol` are repeated query parameters paired by position, and it requires equal counts with at least one `TCP` pair. The writer emits exactly one pair: `?port=N&protocol=TCP`.

This task is UI-inclusive by necessity: adding enum entries makes `ConfigForm`'s two `when` statements non-exhaustive, which is a compile error since Kotlin 1.7 — model and UI cannot land in separate commits.

- [ ] **Step 1: Update and write the tests**

In `ConfigFormModelTest.kt`, replace `protocolsTheFormCannotExpressRefuseToMap` (its null case dies in this task):

```kotlin
    @Test
    fun formerlyReadOnlyProtocolsNowMap() {
        // These two used to return null, which showed NotEditableCard. Now
        // every parseable config has a form; NotEditableCard remains only for
        // links that do not parse at all (removed protocols).
        assertEquals(FormProtocol.NAIVEPROXY, NaiveProxyConfig("u", "p", "h", 1).formProtocolOrNull())
        assertEquals(FormProtocol.MIERU, MieruConfig("u", "p", "h", 1).formProtocolOrNull())
    }
```

Add `import com.github.kvn.engine.MieruConfig` to the test file's imports.

Append inside `ConfigFormModelTest`:

```kotlin
    @Test
    fun naiveProxySurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.NAIVEPROXY,
                host = "example.com",
                port = 443,
                name = "Naive",
                username = "alice",
                password = "p@ss:w#rd",
            )
        val parsed = assertIs<NaiveProxyConfig>(parseShareLink(input.toShareLink()))

        assertEquals("alice", parsed.username)
        assertEquals("p@ss:w#rd", parsed.password)
        assertEquals("example.com", parsed.host)
        assertEquals(443, parsed.port)
        // The parser always derives SNI from the host; the link cannot carry
        // a divergent one, which is why the form shows no SNI field.
        assertEquals("example.com", parsed.sni)
        assertEquals("Naive", parsed.tag)
    }

    @Test
    fun mieruSurvivesTheRoundTrip() {
        val input =
            FormInput(
                protocol = FormProtocol.MIERU,
                host = "example.com",
                port = 2027,
                name = "Mieru",
                username = "bob@example.com",
                password = "s3:cr@t",
            )
        val link = input.toShareLink()

        // mieru's grammar: the port rides in the query, paired with its
        // transport; the authority is the bare host.
        assertTrue("?port=2027&protocol=TCP" in link, link)
        val parsed = assertIs<MieruConfig>(parseShareLink(link))
        assertEquals("bob@example.com", parsed.username)
        assertEquals("s3:cr@t", parsed.password)
        assertEquals("example.com", parsed.host)
        assertEquals(2027, parsed.port)
        assertEquals("Mieru", parsed.tag)
    }

    @Test
    fun naiveProxyAndMieruRequireBothCredentials() {
        val naive = FormInput(FormProtocol.NAIVEPROXY, "h", 443, "N")
        assertFalse(naive.isComplete())
        assertFalse(naive.copy(username = "u").isComplete())
        assertTrue(naive.copy(username = "u", password = "p").isComplete())

        val mieru = FormInput(FormProtocol.MIERU, "h", 443, "M")
        assertFalse(mieru.isComplete())
        assertFalse(mieru.copy(password = "p").isComplete())
        assertTrue(mieru.copy(username = "u", password = "p").isComplete())
    }
```

Append inside `ConfigFormStateTest` (add imports `com.github.kvn.engine.MieruConfig` and `com.github.kvn.engine.NaiveProxyConfig`):

```kotlin
    @Test
    fun naiveProxySeedsAndRoundTrips() {
        val config = NaiveProxyConfig(username = "alice", password = "pw", host = "example.com", port = 443)

        val state = ConfigFormState(FormProtocol.NAIVEPROXY, config, "Naive")
        val reparsed = assertIs<NaiveProxyConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("alice", reparsed.username)
        assertEquals("pw", reparsed.password)
    }

    @Test
    fun mieruSeedsAndRoundTrips() {
        val config = MieruConfig(username = "bob", password = "pw", host = "example.com", port = 2027)

        val state = ConfigFormState(FormProtocol.MIERU, config, "Mieru")
        val reparsed = assertIs<MieruConfig>(parseShareLink(state.toInput().toShareLink()))

        assertEquals("bob", reparsed.username)
        assertEquals(2027, reparsed.port)
    }
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: FAIL — `Unresolved reference 'NAIVEPROXY'`

- [ ] **Step 3: Extend the form model**

In `ConfigFormModel.kt`:

Add the enum entries after `AMNEZIAWG(...)`:

```kotlin
    NAIVEPROXY("NaiveProxy", DEFAULT_TLS_PORT),
    MIERU("mieru", DEFAULT_TLS_PORT),
```

(NaiveProxy genuinely runs on HTTPS, so 443 is right. mieru has no conventional port; 443 is only a seed the user overwrites.)

Update the `FormProtocol` KDoc: delete the sentence "Deliberately smaller than the set KVN supports: NaiveProxy and mieru have no form fields yet — see [formProtocolOrNull] for what that means when editing." and replace with:

```
 * Covers every protocol KVN supports. The two tunnel protocols are served by
 * [WireGuardForm] rather than [FormInput], because they serialise to `.conf`
 * text rather than a share link.
```

In `formProtocolOrNull()`, replace the last branch:

```kotlin
        is NaiveProxyConfig -> FormProtocol.NAIVEPROXY
        is MieruConfig -> FormProtocol.MIERU
```

Add to `FormInput` after `val insecure: Boolean = false,`:

```kotlin
    /** NaiveProxy / mieru account name; both are username:password protocols. */
    val username: String = "",
```

In `isComplete()`, add before the `WIREGUARD` branch:

```kotlin
        FormProtocol.NAIVEPROXY, FormProtocol.MIERU ->
            username.isNotBlank() && password.isNotBlank()
```

In `toShareLink()`, add before the `WIREGUARD` branch:

```kotlin
        FormProtocol.NAIVEPROXY ->
            // The parser splits userinfo on its first ':' and the link on its
            // first '@', so both credentials must be encoded. SNI is derived
            // from the host on parse; the link cannot carry one.
            "naive+https://${percentEncode(username.trim())}:${percentEncode(password.trim())}" +
                "@$authority#$tag"
        FormProtocol.MIERU ->
            // mieru's grammar puts the port in the query, paired with its
            // transport; the authority carries the bare host. parseMieruUrl
            // rejects an authority port.
            "mierus://${percentEncode(username.trim())}:${percentEncode(password.trim())}" +
                "@${host.trim()}?port=$port&protocol=TCP#$tag"
```

- [ ] **Step 4: Seed `username` in `ConfigFormState`**

In `ConfigFormState.kt`, add imports `com.github.kvn.engine.MieruConfig` and `com.github.kvn.engine.NaiveProxyConfig`. After `private val shadowsocks = config as? ShadowsocksConfig`:

```kotlin
    private val naive = config as? NaiveProxyConfig
    private val mieru = config as? MieruConfig
```

Change the `password` property to seed from all three password protocols:

```kotlin
    var password by mutableStateOf(hysteria2?.password ?: naive?.password ?: mieru?.password ?: "")
```

After it:

```kotlin
    var username by mutableStateOf(naive?.username ?: mieru?.username ?: "")
```

In `toInput()`, after `insecure = insecure,`:

```kotlin
            username = username,
```

- [ ] **Step 5: Wire the form UI**

In `ConfigForm.kt`:

Add string imports:

```kotlin
import kvn.sharedui.generated.resources.mieru_username_supporting
import kvn.sharedui.generated.resources.naive_username_supporting
import kvn.sharedui.generated.resources.username_hint
```

In the `ConfigForm` composable, replace the URL-protocol branch of `when (state.protocol)`:

```kotlin
            FormProtocol.VLESS, FormProtocol.HYSTERIA2, FormProtocol.SHADOWSOCKS,
            FormProtocol.NAIVEPROXY, FormProtocol.MIERU,
            -> {
                IdentityFields(state)
                when (state.protocol) {
                    FormProtocol.HYSTERIA2 -> Hysteria2Fields(state)
                    FormProtocol.SHADOWSOCKS -> ShadowsocksFields(state)
                    FormProtocol.NAIVEPROXY -> NaiveProxyFields(state)
                    FormProtocol.MIERU -> MieruFields(state)
                    else -> VlessFields(state)
                }
                SaveButton(saveLabel, state, initial, onSave)
            }
```

In `CredentialField`, merge the new protocols into the Hysteria2 branch (the credential beside the port is the password for all three):

```kotlin
        FormProtocol.HYSTERIA2, FormProtocol.NAIVEPROXY, FormProtocol.MIERU ->
            FormField(
                value = state.password,
                onValueChange = { state.password = it },
                label = stringResource(Res.string.password_hint),
                modifier = fieldModifier,
                secret = true,
            )
```

Add the two field composables after `ShadowsocksFields`:

```kotlin
@Composable
private fun NaiveProxyFields(state: ConfigFormState) {
    FormField(
        value = state.username,
        onValueChange = { state.username = it },
        label = stringResource(Res.string.username_hint),
        modifier = Modifier.fillMaxWidth(),
        supporting = stringResource(Res.string.naive_username_supporting),
    )
}

@Composable
private fun MieruFields(state: ConfigFormState) {
    FormField(
        value = state.username,
        onValueChange = { state.username = it },
        label = stringResource(Res.string.username_hint),
        modifier = Modifier.fillMaxWidth(),
        // The clock warning pre-empts this protocol's signature support
        // question: the key derives from password, username and the clock
        // rounded to two minutes, so skew presents as "unreachable".
        supporting = stringResource(Res.string.mieru_username_supporting),
    )
}
```

- [ ] **Step 6: Add the strings**

`values/strings.xml`:

```xml
    <string name="username_hint">Username</string>
    <string name="naive_username_supporting">HTTP Basic Auth credentials from your provider.</string>
    <string name="mieru_username_supporting">Part of the encryption key. Clocks more than ~4 minutes off the server\'s cannot connect.</string>
```

`values-ru/strings.xml`:

```xml
    <string name="username_hint">Имя пользователя</string>
    <string name="naive_username_supporting">Учётные данные HTTP Basic Auth от вашего провайдера.</string>
    <string name="mieru_username_supporting">Участвует в выводе ключа шифрования. При расхождении часов с сервером более ~4 минут подключение невозможно.</string>
```

`values-de/strings.xml`:

```xml
    <string name="username_hint">Benutzername</string>
    <string name="naive_username_supporting">HTTP-Basic-Auth-Zugangsdaten Ihres Anbieters.</string>
    <string name="mieru_username_supporting">Teil des Verschlüsselungsschlüssels. Weicht die Uhr mehr als ~4 Minuten vom Server ab, ist keine Verbindung möglich.</string>
```

`values-nl/strings.xml`:

```xml
    <string name="username_hint">Gebruikersnaam</string>
    <string name="naive_username_supporting">HTTP Basic Auth-gegevens van je provider.</string>
    <string name="mieru_username_supporting">Onderdeel van de encryptiesleutel. Bij meer dan ~4 minuten klokverschil met de server is verbinden onmogelijk.</string>
```

- [ ] **Step 7: Run tests to verify they pass**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: PASS — 5 new/changed tests in `ConfigFormModelTest`, 2 new in `ConfigFormStateTest`

- [ ] **Step 8: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt \
        sharedUI/src/commonMain/composeResources/values/strings.xml \
        sharedUI/src/commonMain/composeResources/values-ru/strings.xml \
        sharedUI/src/commonMain/composeResources/values-de/strings.xml \
        sharedUI/src/commonMain/composeResources/values-nl/strings.xml \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormStateTest.kt
git commit -m "feat(ui): form editors for NaiveProxy and mieru"
```

---

### Task 4: Retire the null — `formProtocolOrNull()` becomes `formProtocol()`

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt:74-81`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt` (rename call sites)

**Interfaces:**
- Consumes: the total mapping from Task 3.
- Produces: `internal fun ServerConfig.formProtocol(): FormProtocol`. Call sites: `ConfigForm.kt:75` and `ConfigFormModelTest` only (verified by `rg formProtocolOrNull` — re-run it before starting; if a new call site appeared, update it too).

With every `ServerConfig` variant mapped, the null case is dead code and the name is a lie. Removing the `?` also makes the `when` a compile-time forcing function: a future protocol must pick a form.

- [ ] **Step 1: Rename in the model**

In `ConfigFormModel.kt`, replace the function signature and KDoc:

```kotlin
/**
 * The [FormProtocol] that round-trips this config.
 *
 * Total: every parseable config has a form. The `NotEditableCard` path in
 * [ConfigForm] now triggers only for a saved link that does not parse at all
 * — a removed protocol (VMess, Trojan) or corrupt text.
 *
 * Two VLESS fields are deliberately lost on edit: `fp` (parsed-only — shoes
 * uses rustls and has no uTLS equivalent, so it changes nothing KVN does) and
 * any non-vision `flow` value (vision is the only flow shoes honours; the
 * form's switch writes `xtls-rprx-vision` or nothing).
 */
internal fun ServerConfig.formProtocol(): FormProtocol =
    when (this) {
        is VlessConfig -> FormProtocol.VLESS
        is Hysteria2Config -> FormProtocol.HYSTERIA2
        is ShadowsocksConfig -> FormProtocol.SHADOWSOCKS
        is WireGuardConfig -> FormProtocol.WIREGUARD
        is AmneziaWgConfig -> FormProtocol.AMNEZIAWG
        is NaiveProxyConfig -> FormProtocol.NAIVEPROXY
        is MieruConfig -> FormProtocol.MIERU
    }
```

- [ ] **Step 2: Update `ConfigForm`**

In `ConfigForm.kt`, the head of the composable becomes:

```kotlin
    val initialConfig = remember(initial) { initial?.configOrNull() }

    // A saved link that does not parse — a removed protocol, or corrupt text —
    // cannot be edited without rewriting it as something else.
    if (initial != null && initialConfig == null) {
        NotEditableCard(initial, modifier)
        return
    }

    val initialProtocol = remember(initialConfig) { initialConfig?.formProtocol() }
```

(The `rememberConfigFormState(initial, initialConfig, initialProtocol ?: FormProtocol.VLESS)` line below is unchanged: `initialProtocol` is still null in Add mode, where there is no config.)

Also update the `ConfigForm` KDoc sentence "Handed a saved config it cannot represent — a NaiveProxy link, or a link for a protocol KVN has dropped — it refuses to edit rather than coercing it" to:

```
 * Handed a saved link it cannot parse — a removed protocol, or corrupt text —
 * it refuses to edit rather than coercing it, and explains why. See
 * [NotEditableCard]. Every parseable config has a form.
```

- [ ] **Step 3: Rename in the tests**

In `ConfigFormModelTest.kt`, replace every `.formProtocolOrNull()` with `.formProtocol()` (seven occurrences after Task 3: three in `protocolsTheFormModelsRoundTripToThemselves`, two in `tunnelProtocolsMapToTheTunnelForm`, two in `formerlyReadOnlyProtocolsNowMap`), and remove the now-unused `import kotlin.test.assertNull` if nothing else in the file uses it (check first — `vlessTlsAndPlainSurviveTheRoundTrip` and `hysteria2WithoutHoppingStillWritesASinglePortAuthority` use `assertNull`, so it stays).

- [ ] **Step 4: Run tests**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: PASS, same test count as Task 3's run

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :sharedUI:allTests
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt
git commit -m "refactor(ui): formProtocolOrNull becomes total formProtocol"
```

---

### Task 5: Manual device verification

No code. Run the app (Android build: `./gradlew :androidApp:assembleDebug`) and check what the unit suite cannot:

- [ ] **Create a mieru entry by form** (username, password, host, port from a real server), connect, confirm traffic. mieru is the protocol where a wrong field presents as "unreachable" (clock-derived key), so a successful connection is the only proof the written link is right end-to-end.
- [ ] **Edit a Hysteria2 port-hopping config**: import a multi-port `hy2://` link, edit only the name, save, re-open — the port-hopping spec and certificate switch state must still be there. This is the regression the fix exists for.
- [ ] **Create a NaiveProxy entry by form**, connect if a server is available; otherwise confirm the saved entry re-opens with every field intact.
- [ ] **Open a pre-existing VLESS/Shadowsocks entry**, save without edits, confirm it still connects — guards against accidental regression in the shared `toShareLink()` path.
