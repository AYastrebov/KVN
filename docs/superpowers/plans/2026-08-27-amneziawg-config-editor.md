# AmneziaWG Config Editor Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a user create and edit WireGuard / AmneziaWG 2.0/3.0/3.1 server entries through form fields instead of pasting a `.conf`.

**Architecture:** The storage, navigation and edit-safety already exist — `SavedConfig.shareLink` holds the raw `[Interface]…` INI, and `parseShareLink` routes on that prefix. What is missing is a **writer** (`AmneziaWgConfig` → `.conf`), the mirror of the existing `WireGuardConfigParser`. On top of it goes a second form path in `sharedUI`, parallel to the existing URL-protocol form rather than folded into it.

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform 1.12.0, kotlin.test, ktlint + detekt.

**Spec:** `docs/superpowers/specs/2026-08-27-amneziawg-config-editor-design.md`

## Global Constraints

- **Write by omission.** An unset optional field emits no line. Never `Key = ` with nothing after it — shoes parses the value and rejects the empty string with `invalid CPS chain: empty chain`, failing the whole config. This is the bug fixed in `d7549f6`.
- **A plain WireGuard config emits no AmneziaWG keys.** Saving a plain entry must not give it an obfuscation block, which would change what goes on the wire.
- **Do not fabricate config fields not in shoes documentation.** Key spellings come from `amneziawg-tools/src/config.c`, already mirrored in `WireGuardConfigParser.kt`'s `AMNEZIA_KEYS`.
- **`Address` vs `Endpoint`.** A `.conf` uses `Address` for the local tunnel IP and `Endpoint` for the server. The existing `address_hint` string means the *server* address. Labels must distinguish them or a user produces a config that parses and cannot connect.
- **No version selector.** Version is derived from content: a config *is* 3.1 because it sets those keys.
- **Static analysis gate.** `./gradlew ktlintCheck detekt` runs pre-commit. Never `--no-verify`. `ktlintFormat` ignores the baseline and reformats unrelated files — do not run it; hand-fix instead. Baselines change only via `./gradlew regenerateAnalysisBaselines`, and only after checking per-rule counts did not increase.
- **JVM target 17**, package `com.github.kvn.engine` (shared) / `com.github.kvn.component` (sharedUI).

---

### Task 1: `.conf` writer for plain WireGuard

**Files:**
- Create: `shared/src/commonMain/kotlin/com/github/kvn/engine/WireGuardConfigWriter.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/WireGuardConfigWriterTest.kt`

**Interfaces:**
- Consumes: `WireGuardConfig`, `AmneziaWgConfig`, `ServerConfig` from `shared/src/commonMain/kotlin/com/github/kvn/engine/ServerConfig.kt`; `parseWireGuardConfig(text: String, tag: String? = null): ServerConfig` from `WireGuardConfigParser.kt`.
- Produces: `fun writeWireGuardConfig(config: ServerConfig): String` — Task 2 extends it, Task 3 calls it.

- [ ] **Step 1: Write the failing test**

Create `shared/src/commonTest/kotlin/com/github/kvn/engine/WireGuardConfigWriterTest.kt`:

```kotlin
package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WireGuardConfigWriterTest {
    @Test
    fun `plain WireGuard round-trips`() {
        val config =
            WireGuardConfig(
                privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
                peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
                presharedKey = "PPPPqqqRRRRssss0000111122223333444455556666777=",
                localAddresses = listOf("10.0.0.2/32"),
                allowedIps = listOf("0.0.0.0/0", "::/0"),
                persistentKeepalive = 25,
                mtu = 1280,
                host = "wg.example.com",
                port = 51820,
            )

        val text = writeWireGuardConfig(config)

        assertEquals(config, assertIs<WireGuardConfig>(parseWireGuardConfig(text)))
    }

    @Test
    fun `optional peer fields are omitted when unset`() {
        val config =
            WireGuardConfig(
                privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
                peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
                presharedKey = null,
                localAddresses = listOf("10.0.0.2/32"),
                persistentKeepalive = null,
                host = "wg.example.com",
                port = 51820,
            )

        val text = writeWireGuardConfig(config)

        assertTrue("PresharedKey" !in text)
        assertTrue("PersistentKeepalive" !in text)
        assertNoBlankValues(text)
    }

    @Test
    fun `rejects a config that is not a tunnel`() {
        assertFailsWith<IllegalArgumentException> {
            writeWireGuardConfig(VlessConfig("uuid", "h", 443, ServerConfig.Security.None))
        }
    }

    /** No key may be written with an empty value — shoes fails the whole config on one. */
    private fun assertNoBlankValues(text: String) {
        val offenders = text.lines().filter { it.trimEnd().endsWith("=") && "=" in it }
        assertTrue(offenders.isEmpty(), "blank values written: $offenders")
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.WireGuardConfigWriterTest"`
Expected: FAIL — `Unresolved reference 'writeWireGuardConfig'`

- [ ] **Step 3: Write minimal implementation**

Create `shared/src/commonMain/kotlin/com/github/kvn/engine/WireGuardConfigWriter.kt`:

```kotlin
package com.github.kvn.engine

/**
 * Renders a tunnel config back to the INI text [parseWireGuardConfig] reads.
 *
 * The mirror of that parser, and the third place that has to honour the
 * write-by-omission rule, after the parser and [ShoesConfigGenerator]: an
 * unset field emits no line at all. shoes parses each optional value rather
 * than passing it through, and the empty string fails that parse and takes
 * the whole config down with it — not just the one field.
 *
 * The text is what KVN persists in `SavedConfig.shareLink` for these
 * protocols, so anything omitted here is lost.
 */
fun writeWireGuardConfig(config: ServerConfig): String =
    when (config) {
        is WireGuardConfig -> buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${config.privateKey}")
            appendLine("Address = ${config.localAddresses.joinToString(", ")}")
            appendLine("MTU = ${config.mtu}")
            appendLine()
            appendPeer(
                peerPublicKey = config.peerPublicKey,
                presharedKey = config.presharedKey,
                host = config.host,
                port = config.port,
                allowedIps = config.allowedIps,
                keepalive = config.persistentKeepalive?.toString(),
            )
        }
        else -> throw IllegalArgumentException(
            "Not a tunnel config: ${config::class.simpleName}",
        )
    }

/** The `[Peer]` section, identical for both tunnel protocols. */
private fun StringBuilder.appendPeer(
    peerPublicKey: String,
    presharedKey: String?,
    host: String,
    port: Int,
    allowedIps: List<String>,
    keepalive: String?,
) {
    appendLine("[Peer]")
    appendLine("PublicKey = $peerPublicKey")
    if (!presharedKey.isNullOrBlank()) appendLine("PresharedKey = $presharedKey")
    appendLine("Endpoint = $host:$port")
    appendLine("AllowedIPs = ${allowedIps.joinToString(", ")}")
    if (!keepalive.isNullOrBlank()) appendLine("PersistentKeepalive = $keepalive")
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.WireGuardConfigWriterTest"`
Expected: PASS, 3 tests

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt
git add shared/src/commonMain/kotlin/com/github/kvn/engine/WireGuardConfigWriter.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/WireGuardConfigWriterTest.kt
git commit -m "feat(engine): render a plain WireGuard config back to .conf text"
```

---

### Task 2: Extend the writer to AmneziaWG 2.0 / 3.0 / 3.1

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/WireGuardConfigWriter.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/WireGuardConfigWriterTest.kt` (append)

**Interfaces:**
- Consumes: `writeWireGuardConfig` and the private `appendPeer` from Task 1.
- Produces: `writeWireGuardConfig` now accepts `AmneziaWgConfig`. Task 3 relies on this.

**Behaviour note the tests pin down:** an `AmneziaWgConfig` whose obfuscation fields are all at their defaults writes *plain WireGuard*, and therefore parses back as `WireGuardConfig`. That is intended — it is what lets one form serve both protocols with no mode switch. Round-trip equality is only asserted for configs carrying at least one AmneziaWG key.

- [ ] **Step 1: Write the failing tests**

Append inside `WireGuardConfigWriterTest`, before the private helper:

```kotlin
    private fun awg(
        jc: Int = 0,
        s1: Int = 0,
        s2: Int = 0,
        s3: Int = 0,
        s4: Int = 0,
        h1: String? = null,
        i1: String? = null,
        i2: String? = null,
        headerProtectionKey: String? = null,
        randomTrailers: Boolean = false,
        disableCookies: Boolean = false,
        persistentKeepalive: Int? = 25,
        persistentKeepaliveInterval: String? = null,
    ) = AmneziaWgConfig(
        privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
        peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
        localAddresses = listOf("10.13.14.3"),
        allowedIps = listOf("0.0.0.0/0"),
        persistentKeepalive = persistentKeepalive,
        jc = jc,
        s1 = s1,
        s2 = s2,
        s3 = s3,
        s4 = s4,
        h1 = h1,
        i1 = i1,
        i2 = i2,
        headerProtectionKey = headerProtectionKey,
        randomTrailers = randomTrailers,
        disableCookies = disableCookies,
        persistentKeepaliveInterval = persistentKeepaliveInterval,
        host = "45.153.48.240",
        port = 32949,
    )

    @Test
    fun `AmneziaWG 2_0 round-trips`() {
        val config = awg(jc = 6, s1 = 49, s2 = 57, h1 = "205127846-255127846")
        assertEquals(config, assertIs<AmneziaWgConfig>(parseWireGuardConfig(writeWireGuardConfig(config))))
    }

    @Test
    fun `AmneziaWG 3_0 and 3_1 round-trip together`() {
        val config =
            awg(
                jc = 6,
                s1 = 49,
                s2 = 57,
                s3 = 37,
                s4 = 27,
                h1 = "205127846-255127846",
                i1 = "<b 0xc3><b 0x08><r 8>",
                headerProtectionKey = "wBOw8TsjgJrfoWZHTzUDPpvKZx9gzcn/NSmYLetgR64=",
                randomTrailers = true,
                disableCookies = true,
            )
        val text = writeWireGuardConfig(config)

        assertEquals(config, assertIs<AmneziaWgConfig>(parseWireGuardConfig(text)))
        assertTrue("RandomTrailers = on" in text)
        assertTrue("DisableCookies = on" in text)
    }

    @Test
    fun `unset AmneziaWG fields emit no line`() {
        val text = writeWireGuardConfig(awg(jc = 6, i1 = "<r 8>", i2 = null))

        assertNoBlankValues(text)
        assertTrue("I2" !in text, "a blank I2 is what shoes rejects as an empty CPS chain")
        assertTrue("I3" !in text)
        assertTrue("HeaderProtectionKey" !in text)
        assertTrue("S1" !in text, "a zero S is off, and off is written by omission")
        assertTrue("RandomTrailers" !in text)
    }

    @Test
    fun `an AmneziaWG config with no obfuscation writes plain WireGuard`() {
        // Intended: clearing every AmneziaWG field in the editor saves a plain
        // WireGuard entry rather than one carrying an empty obfuscation block.
        val text = writeWireGuardConfig(awg())

        assertIs<WireGuardConfig>(parseWireGuardConfig(text))
    }

    @Test
    fun `a keepalive range replaces the scalar and only one line is written`() {
        val text = writeWireGuardConfig(awg(jc = 6, persistentKeepalive = 25, persistentKeepaliveInterval = "9-14"))

        assertEquals(1, text.lines().count { it.startsWith("PersistentKeepalive") })
        assertTrue("PersistentKeepalive = 9-14" in text)
    }
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.WireGuardConfigWriterTest"`
Expected: FAIL — the `AmneziaWgConfig` branch throws `IllegalArgumentException: Not a tunnel config`

- [ ] **Step 3: Write the implementation**

In `WireGuardConfigWriter.kt`, add a branch to the `when` before `else`:

```kotlin
        is AmneziaWgConfig -> buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${config.privateKey}")
            appendLine("Address = ${config.localAddresses.joinToString(", ")}")
            appendLine("MTU = ${config.mtu}")
            appendAmneziaKeys(config)
            appendLine()
            appendPeer(
                peerPublicKey = config.peerPublicKey,
                presharedKey = config.presharedKey,
                host = config.host,
                port = config.port,
                allowedIps = config.allowedIps,
                // One `.conf` key, two model fields: the randomised range
                // replaces the scalar rather than joining it.
                keepalive = config.persistentKeepaliveInterval
                    ?.takeIf { it.isNotBlank() }
                    ?: config.persistentKeepalive?.toString(),
            )
        }
```

and add below `appendPeer`:

```kotlin
/**
 * The AmneziaWG parameters, each written only when it is set to something.
 *
 * A zero count or padding size means "off", exactly as an absent key does, so
 * both are written by omission — and a config where every one of them is off
 * is plain WireGuard, which is what lets one editor serve both protocols.
 */
private fun StringBuilder.appendAmneziaKeys(config: AmneziaWgConfig) {
    listOf(
        "Jc" to config.jc,
        "Jmin" to config.jmin,
        "Jmax" to config.jmax,
        "S1" to config.s1,
        "S2" to config.s2,
        "S3" to config.s3,
        "S4" to config.s4,
    ).forEach { (key, value) -> if (value != 0) appendLine("$key = $value") }

    listOf(
        "H1" to config.h1,
        "H2" to config.h2,
        "H3" to config.h3,
        "H4" to config.h4,
        "I1" to config.i1,
        "I2" to config.i2,
        "I3" to config.i3,
        "I4" to config.i4,
        "I5" to config.i5,
        "HeaderProtectionKey" to config.headerProtectionKey,
        "ContentPaddingAddition" to config.contentPaddingAddition,
        "RekeyAfterTime" to config.rekeyAfterTime,
        "RekeyTimeout" to config.rekeyTimeout,
        "RejectAfterTime" to config.rejectAfterTime,
        "KeepaliveTimeout" to config.keepaliveTimeout,
        "MaxHandshakeAttempts" to config.maxHandshakeAttempts,
    ).forEach { (key, value) -> if (!value.isNullOrBlank()) appendLine("$key = $value") }

    if (config.randomTrailers) appendLine("RandomTrailers = on")
    if (config.disableCookies) appendLine("DisableCookies = on")
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :shared:testAndroidHostTest --tests "com.github.kvn.engine.WireGuardConfigWriterTest"`
Expected: PASS, 8 tests

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests
git add shared/src/commonMain/kotlin/com/github/kvn/engine/WireGuardConfigWriter.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/WireGuardConfigWriterTest.kt
git commit -m "feat(engine): write the AmneziaWG 2.0/3.0/3.1 parameters"
```

---

### Task 3: Form model — admit the protocols, validate, serialise

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardFormModel.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt:26-58`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/WireGuardFormModelTest.kt`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt` (modify)

**Interfaces:**
- Consumes: `writeWireGuardConfig(config: ServerConfig): String` (Task 2).
- Produces, all `internal` in package `com.github.kvn.component`:
  - `enum class WgField { NAME, SERVER_ADDRESS, PORT, PRIVATE_KEY, PEER_PUBLIC_KEY, TUNNEL_ADDRESS, MTU, KEEPALIVE, JC, JMIN, JMAX, S1, S2, S3, S4, H1, H2, H3, H4, I1, I2, I3, I4, I5, HEADER_PROTECTION_KEY, CONTENT_PADDING_ADDITION, REKEY_AFTER_TIME, REKEY_TIMEOUT, REJECT_AFTER_TIME, KEEPALIVE_TIMEOUT, MAX_HANDSHAKE_ATTEMPTS }`
  - `data class WireGuardFormInput(...)` — every field a `String` except two `Boolean`s
  - `fun ServerConfig.toWireGuardInput(): WireGuardFormInput?`
  - `fun WireGuardFormInput.validate(): Map<WgField, String>`
  - `fun WireGuardFormInput.toConfText(): String`
  - `FormProtocol.WIREGUARD` and `FormProtocol.AMNEZIAWG`

- [ ] **Step 1: Write the failing tests**

Create `sharedUI/src/commonTest/kotlin/com/github/kvn/component/WireGuardFormModelTest.kt`:

```kotlin
package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.parseShareLink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireGuardFormModelTest {
    private fun input(
        s1: String = "",
        s2: String = "",
        s3: String = "",
        s4: String = "",
        jc: String = "",
        h1: String = "",
        headerProtectionKey: String = "",
        randomTrailers: Boolean = false,
    ) = WireGuardFormInput(
        name = "Peer 2",
        serverAddress = "45.153.48.240",
        port = "32949",
        privateKey = "AAAAbbbbCCCCdddd1111222233334444555566667777888=",
        peerPublicKey = "XXXXyyyyZZZZ0000aaaaBBBBccccDDDDeeeeFFFF1111222=",
        tunnelAddress = "10.13.14.3",
        allowedIps = "0.0.0.0/0",
        mtu = "1280",
        keepalive = "25",
        jc = jc,
        s1 = s1,
        s2 = s2,
        s3 = s3,
        s4 = s4,
        h1 = h1,
        headerProtectionKey = headerProtectionKey,
        randomTrailers = randomTrailers,
    )

    @Test
    fun `a complete input validates`() {
        assertTrue(input().validate().isEmpty())
    }

    @Test
    fun `required fields are reported`() {
        val errors = input().copy(name = "", privateKey = "", tunnelAddress = "").validate()

        assertNotNull(errors[WgField.NAME])
        assertNotNull(errors[WgField.PRIVATE_KEY])
        assertNotNull(errors[WgField.TUNNEL_ADDRESS])
    }

    @Test
    fun `header protection requires every padding size to hold a nonce`() {
        // AmneziaWgConfig's init throws on this; the form must catch it first
        // or Save crashes instead of showing the user what is wrong.
        val errors =
            input(s1 = "8", s2 = "20", s3 = "20", s4 = "20", headerProtectionKey = "key").validate()

        assertNotNull(errors[WgField.S1])
        assertNull(errors[WgField.S2])
    }

    @Test
    fun `a range is accepted where a range is allowed and rubbish is not`() {
        assertTrue(input(h1 = "205127846-255127846").validate().isEmpty())
        assertTrue(input(h1 = "1000").validate().isEmpty())
        assertNotNull(input(h1 = "not-a-range").validate()[WgField.H1])
    }

    @Test
    fun `an input with obfuscation serialises to an AmneziaWG config`() {
        val text = input(jc = "6", s1 = "49", h1 = "205127846-255127846", randomTrailers = true).toConfText()

        val parsed = assertIs<AmneziaWgConfig>(parseShareLink(text))
        assertEquals(6, parsed.jc)
        assertEquals("205127846-255127846", parsed.h1)
        assertTrue(parsed.randomTrailers)
    }

    @Test
    fun `an input with no obfuscation serialises to plain WireGuard`() {
        val parsed = assertIs<WireGuardConfig>(parseShareLink(input().toConfText()))

        assertEquals(listOf("10.13.14.3"), parsed.localAddresses)
        assertEquals(32949, parsed.port)
    }

    @Test
    fun `an existing config round-trips through the form untouched`() {
        val original = assertIs<AmneziaWgConfig>(parseShareLink(SCANNED_CONF))

        val reparsed = assertIs<AmneziaWgConfig>(
            parseShareLink(original.toWireGuardInput()!!.copy(name = "Peer 2").toConfText()),
        )

        assertEquals(original, reparsed)
    }

    @Test
    fun `a non-tunnel config has no form input`() {
        assertNull(parseShareLink("ss://YWVzOnB3@h.example.com:8388#x").toWireGuardInput())
    }

    private companion object {
        /**
         * A real AmneziaWG 3.1 peer: ranged H1-H4, an I1 chain, header
         * protection, both 3.1 toggles, and blank I2-I5 — the shape that
         * failed to connect before d7549f6.
         */
        val SCANNED_CONF =
            """
            [Interface]
            Address = 10.13.14.3
            PrivateKey = MOJaoTyMaShDVLAvQXDD1Sn/QKYE+5jrgXCKZZZZ0HQ=
            Jc = 6
            Jmin = 76
            Jmax = 236
            S1 = 49
            S2 = 57
            S3 = 37
            S4 = 27
            H1 = 205127846-255127846
            H2 = 592243917-642243917
            H3 = 1526611121-1576611121
            H4 = 1669322812-1719322812
            RandomTrailers = on
            DisableCookies = on
            I1 = <b 0xc3><b 0x08><r 8>
            I2 = 
            I3 = 
            HeaderProtectionKey = wBOw8TsjgJrfoWZHTzUDPpvKZx9gzcn/NSmYLetgR64=
            ContentPaddingAddition = 30-114
            RekeyAfterTime = 107-121
            KeepaliveTimeout = 9-14
            MaxHandshakeAttempts = 14-20

            [Peer]
            PublicKey = GLi3Az9hKTEm2GT4Jlktzy3t0nB6Abb4Svf9JlxS4Q4=
            PresharedKey = rHDmZLgL5LLK1ZzA1PgvZXHgu7nN0eNnLRhlr2FPHh0=
            Endpoint = 45.153.48.240:32949
            AllowedIPs = 0.0.0.0/0
            """.trimIndent()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.WireGuardFormModelTest"`
Expected: FAIL — `Unresolved reference 'WireGuardFormInput'`

- [ ] **Step 3: Write the form model**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardFormModel.kt`:

```kotlin
package com.github.kvn.component

import com.github.kvn.engine.AmneziaWgConfig
import com.github.kvn.engine.ServerConfig
import com.github.kvn.engine.WireGuardConfig
import com.github.kvn.engine.writeWireGuardConfig

/** Every field the tunnel form can flag, so errors can be shown at the field. */
internal enum class WgField {
    NAME, SERVER_ADDRESS, PORT, PRIVATE_KEY, PEER_PUBLIC_KEY, TUNNEL_ADDRESS, MTU, KEEPALIVE,
    JC, JMIN, JMAX, S1, S2, S3, S4, H1, H2, H3, H4,
    I1, I2, I3, I4, I5, HEADER_PROTECTION_KEY, CONTENT_PADDING_ADDITION,
    REKEY_AFTER_TIME, REKEY_TIMEOUT, REJECT_AFTER_TIME, KEEPALIVE_TIMEOUT, MAX_HANDSHAKE_ATTEMPTS,
}

/**
 * The tunnel form's fields, held as typed by the user.
 *
 * Strings rather than Ints and nullables so a half-typed range is
 * representable: the user is mid-edit far more often than they are done, and
 * a model that cannot hold "205127846-" cannot show them what they typed.
 */
internal data class WireGuardFormInput(
    val name: String = "",
    val serverAddress: String = "",
    val port: String = DEFAULT_WG_PORT.toString(),
    val privateKey: String = "",
    val peerPublicKey: String = "",
    val presharedKey: String = "",
    val tunnelAddress: String = "",
    val allowedIps: String = "0.0.0.0/0, ::/0",
    val mtu: String = DEFAULT_WG_MTU.toString(),
    val keepalive: String = "",
    val jc: String = "",
    val jmin: String = "",
    val jmax: String = "",
    val s1: String = "",
    val s2: String = "",
    val s3: String = "",
    val s4: String = "",
    val h1: String = "",
    val h2: String = "",
    val h3: String = "",
    val h4: String = "",
    val i1: String = "",
    val i2: String = "",
    val i3: String = "",
    val i4: String = "",
    val i5: String = "",
    val headerProtectionKey: String = "",
    val contentPaddingAddition: String = "",
    val rekeyAfterTime: String = "",
    val rekeyTimeout: String = "",
    val rejectAfterTime: String = "",
    val keepaliveTimeout: String = "",
    val maxHandshakeAttempts: String = "",
    val randomTrailers: Boolean = false,
    val disableCookies: Boolean = false,
)

internal const val DEFAULT_WG_PORT = 51820
internal const val DEFAULT_WG_MTU = 1280

/** WireGuard's default when the user leaves the box empty. */
private const val DEFAULT_KEEPALIVE = 25

/** ChaCha20 nonce length; a padding prefix must be able to hold one. */
private const val MIN_S_FOR_HEADER_PROTECTION = AmneziaWgConfig.MIN_S_FOR_HEADER_PROTECTION

private const val MAX_PORT = 65535

/** Seeds the form from a saved tunnel config; null for anything else. */
internal fun ServerConfig.toWireGuardInput(): WireGuardFormInput? =
    when (this) {
        is WireGuardConfig ->
            WireGuardFormInput(
                serverAddress = host,
                port = port.toString(),
                privateKey = privateKey,
                peerPublicKey = peerPublicKey,
                presharedKey = presharedKey.orEmpty(),
                tunnelAddress = localAddresses.joinToString(", "),
                allowedIps = allowedIps.joinToString(", "),
                mtu = mtu.toString(),
                keepalive = persistentKeepalive?.toString().orEmpty(),
            )
        is AmneziaWgConfig ->
            WireGuardFormInput(
                serverAddress = host,
                port = port.toString(),
                privateKey = privateKey,
                peerPublicKey = peerPublicKey,
                presharedKey = presharedKey.orEmpty(),
                tunnelAddress = localAddresses.joinToString(", "),
                allowedIps = allowedIps.joinToString(", "),
                mtu = mtu.toString(),
                keepalive = persistentKeepaliveInterval ?: persistentKeepalive?.toString().orEmpty(),
                jc = jc.blankIfZero(),
                jmin = jmin.blankIfZero(),
                jmax = jmax.blankIfZero(),
                s1 = s1.blankIfZero(),
                s2 = s2.blankIfZero(),
                s3 = s3.blankIfZero(),
                s4 = s4.blankIfZero(),
                h1 = h1.orEmpty(),
                h2 = h2.orEmpty(),
                h3 = h3.orEmpty(),
                h4 = h4.orEmpty(),
                i1 = i1.orEmpty(),
                i2 = i2.orEmpty(),
                i3 = i3.orEmpty(),
                i4 = i4.orEmpty(),
                i5 = i5.orEmpty(),
                headerProtectionKey = headerProtectionKey.orEmpty(),
                contentPaddingAddition = contentPaddingAddition.orEmpty(),
                rekeyAfterTime = rekeyAfterTime.orEmpty(),
                rekeyTimeout = rekeyTimeout.orEmpty(),
                rejectAfterTime = rejectAfterTime.orEmpty(),
                keepaliveTimeout = keepaliveTimeout.orEmpty(),
                maxHandshakeAttempts = maxHandshakeAttempts.orEmpty(),
                randomTrailers = randomTrailers,
                disableCookies = disableCookies,
            )
        else -> null
    }

private fun Int.blankIfZero(): String = if (this == 0) "" else toString()

/**
 * Field errors, empty when the input is ready to save.
 *
 * The header-protection rule is here rather than left to [AmneziaWgConfig]'s
 * `init` because that one throws: reaching it means Save crashes instead of
 * telling the user which padding size is too small.
 */
internal fun WireGuardFormInput.validate(): Map<WgField, String> =
    buildMap {
        if (name.isBlank()) put(WgField.NAME, "Required")
        if (serverAddress.isBlank()) put(WgField.SERVER_ADDRESS, "Required")
        if (privateKey.isBlank()) put(WgField.PRIVATE_KEY, "Required")
        if (peerPublicKey.isBlank()) put(WgField.PEER_PUBLIC_KEY, "Required")
        if (tunnelAddress.isBlank()) put(WgField.TUNNEL_ADDRESS, "Required")
        if (port.toIntOrNull() !in 1..MAX_PORT) put(WgField.PORT, "1-$MAX_PORT")
        if (mtu.isNotBlank() && mtu.toIntOrNull() == null) put(WgField.MTU, "Must be a number")

        listOf(
            WgField.JC to jc, WgField.JMIN to jmin, WgField.JMAX to jmax,
            WgField.S1 to s1, WgField.S2 to s2, WgField.S3 to s3, WgField.S4 to s4,
        ).forEach { (field, value) ->
            if (value.isNotBlank() && value.toIntOrNull()?.let { it >= 0 } != true) {
                put(field, "Must be a whole number")
            }
        }

        listOf(
            WgField.KEEPALIVE to keepalive, WgField.H1 to h1, WgField.H2 to h2,
            WgField.H3 to h3, WgField.H4 to h4,
            WgField.CONTENT_PADDING_ADDITION to contentPaddingAddition,
            WgField.REKEY_AFTER_TIME to rekeyAfterTime, WgField.REKEY_TIMEOUT to rekeyTimeout,
            WgField.REJECT_AFTER_TIME to rejectAfterTime,
            WgField.KEEPALIVE_TIMEOUT to keepaliveTimeout,
            WgField.MAX_HANDSHAKE_ATTEMPTS to maxHandshakeAttempts,
        ).forEach { (field, value) ->
            if (value.isNotBlank() && !isNumberOrRange(value)) put(field, "A number or low-high range")
        }

        if (headerProtectionKey.isNotBlank()) {
            listOf(WgField.S1 to s1, WgField.S2 to s2, WgField.S3 to s3, WgField.S4 to s4)
                .forEach { (field, value) ->
                    val size = value.toIntOrNull() ?: 0
                    if (size < MIN_S_FOR_HEADER_PROTECTION) {
                        put(field, "At least $MIN_S_FOR_HEADER_PROTECTION with header protection")
                    }
                }
        }
    }

/** A single number, or an inclusive `low-high` range with low <= high. */
private fun isNumberOrRange(value: String): Boolean {
    val parts = value.split('-')
    return when (parts.size) {
        1 -> parts[0].toIntOrNull()?.let { it >= 0 } == true
        2 -> {
            val low = parts[0].toIntOrNull()
            val high = parts[1].toIntOrNull()
            low != null && high != null && low >= 0 && low <= high
        }
        else -> false
    }
}

/**
 * Renders the input as the `.conf` text KVN stores.
 *
 * Always builds an [AmneziaWgConfig] and lets the writer decide: with every
 * obfuscation field at its default it emits no AmneziaWG keys, so the text
 * parses back as plain [WireGuardConfig]. That is what lets one form serve
 * both protocols without a mode switch.
 */
internal fun WireGuardFormInput.toConfText(): String =
    writeWireGuardConfig(
        AmneziaWgConfig(
            privateKey = privateKey.trim(),
            peerPublicKey = peerPublicKey.trim(),
            presharedKey = presharedKey.trim().ifBlank { null },
            localAddresses = tunnelAddress.splitList(),
            allowedIps = allowedIps.splitList(),
            persistentKeepalive = keepalive.trim().toIntOrNull() ?: DEFAULT_KEEPALIVE,
            persistentKeepaliveInterval = keepalive.trim()
                .takeIf { it.isNotBlank() && it.toIntOrNull() == null },
            mtu = mtu.trim().toIntOrNull() ?: DEFAULT_WG_MTU,
            jc = jc.toIntOrZero(),
            jmin = jmin.toIntOrZero(),
            jmax = jmax.toIntOrZero(),
            s1 = s1.toIntOrZero(),
            s2 = s2.toIntOrZero(),
            s3 = s3.toIntOrZero(),
            s4 = s4.toIntOrZero(),
            h1 = h1.blankToNull(),
            h2 = h2.blankToNull(),
            h3 = h3.blankToNull(),
            h4 = h4.blankToNull(),
            i1 = i1.blankToNull(),
            i2 = i2.blankToNull(),
            i3 = i3.blankToNull(),
            i4 = i4.blankToNull(),
            i5 = i5.blankToNull(),
            headerProtectionKey = headerProtectionKey.blankToNull(),
            contentPaddingAddition = contentPaddingAddition.blankToNull(),
            rekeyAfterTime = rekeyAfterTime.blankToNull(),
            rekeyTimeout = rekeyTimeout.blankToNull(),
            rejectAfterTime = rejectAfterTime.blankToNull(),
            keepaliveTimeout = keepaliveTimeout.blankToNull(),
            maxHandshakeAttempts = maxHandshakeAttempts.blankToNull(),
            randomTrailers = randomTrailers,
            disableCookies = disableCookies,
            host = serverAddress.trim(),
            port = port.trim().toIntOrNull() ?: DEFAULT_WG_PORT,
        ),
    )

private fun String.splitList(): List<String> = split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun String.toIntOrZero(): Int = trim().toIntOrNull() ?: 0

private fun String.blankToNull(): String? = trim().ifBlank { null }
```

- [ ] **Step 4: Admit the protocols to the form router**

In `ConfigFormModel.kt`, add to the `FormProtocol` enum (after `SHADOWSOCKS`):

```kotlin
    WIREGUARD("WireGuard", DEFAULT_WG_PORT),
    AMNEZIAWG("AmneziaWG", DEFAULT_WG_PORT),
```

and change `formProtocolOrNull()`'s last branch from

```kotlin
        is NaiveProxyConfig, is WireGuardConfig, is AmneziaWgConfig, is MieruConfig -> null
```

to

```kotlin
        is WireGuardConfig -> FormProtocol.WIREGUARD
        is AmneziaWgConfig -> FormProtocol.AMNEZIAWG
        is NaiveProxyConfig, is MieruConfig -> null
```

Update the KDoc above `FormProtocol` — it currently says WireGuard and AmneziaWG "only make sense as a pasted `.conf`", which is what this change stops being true. Replace that sentence with:

```
 * Deliberately smaller than the set KVN supports: NaiveProxy and mieru have no
 * form fields yet — see [formProtocolOrNull] for what that means when editing.
 * The two tunnel protocols are served by [WireGuardForm] rather than
 * [FormInput], because they serialise to `.conf` text rather than a share link.
```

- [ ] **Step 5: Update the existing model test**

In `ConfigFormModelTest.kt`, the two cases asserting `assertNull(...)` for `WireGuardConfig` and `AmneziaWgConfig` now assert the new values. Change them to `assertEquals(FormProtocol.WIREGUARD, ...)` and `assertEquals(FormProtocol.AMNEZIAWG, ...)` respectively, leaving the NaiveProxy and mieru cases asserting null.

- [ ] **Step 6: Run tests to verify they pass**

Run: `./gradlew :sharedUI:testAndroidHostTest --tests "com.github.kvn.component.*"`
Expected: PASS — `WireGuardFormModelTest` 8 tests, `ConfigFormModelTest` unchanged count

- [ ] **Step 7: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardFormModel.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/WireGuardFormModelTest.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt
git commit -m "feat(ui): model and validate WireGuard/AmneziaWG form input"
```

---

### Task 4: Collapsible form section

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/FormSection.kt`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/FormSectionTest.kt`

**Interfaces:**
- Consumes: nothing from earlier tasks.
- Produces: `@Composable internal fun FormSection(title: String, initiallyExpanded: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit)`. Task 5 uses it for the three AmneziaWG groups.

Compose tests are excluded from the Android host JVM by `sharedUI/build.gradle.kts` and run on `iosSimulatorArm64`, so use `:sharedUI:allTests`.

- [ ] **Step 1: Write the failing test**

Create `sharedUI/src/commonTest/kotlin/com/github/kvn/component/FormSectionTest.kt`:

```kotlin
package com.github.kvn.component

import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class FormSectionTest {
    @Test
    fun `collapsed content is hidden until the header is tapped`() = runComposeUiTest {
        setContent {
            FormSection(title = "AmneziaWG 3.1", initiallyExpanded = false) {
                Text("Jc", modifier = Modifier.testTag("t_body"))
            }
        }

        onNodeWithTag("t_body").assertDoesNotExist()
        onNodeWithText("AmneziaWG 3.1").performClick()
        onNodeWithTag("t_body").assertExists()
    }

    @Test
    fun `a section that starts expanded shows its content`() = runComposeUiTest {
        setContent {
            FormSection(title = "AmneziaWG 2.0", initiallyExpanded = true) {
                Text("Jc", modifier = Modifier.testTag("t_body"))
            }
        }

        onNodeWithTag("t_body").assertExists()
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :sharedUI:allTests`
Expected: FAIL — `Unresolved reference 'FormSection'`

- [ ] **Step 3: Write the implementation**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/FormSection.kt`:

```kotlin
package com.github.kvn.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.ic_keyboard_arrow_up
import org.jetbrains.compose.resources.vectorResource

private const val CHEVRON_FLIPPED_DEGREES = 180f

/**
 * A titled group of fields that can be folded away.
 *
 * The tunnel form has 35 fields; without grouping the ones that matter for a
 * given server are buried among two dozen that do not apply to it.
 *
 * Owns its expanded state — which section is open is presentation-only, and
 * nothing outside needs to observe or set it. [initiallyExpanded] is how the
 * caller says "this section has values in it", so opening an existing config
 * shows what it actually uses.
 */
@Composable
internal fun FormSection(
    title: String,
    initiallyExpanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            // The project ships its own vectors and has no icon library, and
            // there is no arrow-down drawable — so flip the arrow-up one.
            Icon(
                imageVector = vectorResource(Res.drawable.ic_keyboard_arrow_up),
                contentDescription = null,
                modifier = Modifier.rotate(if (expanded) 0f else CHEVRON_FLIPPED_DEGREES),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}
```

**Do not add an icon dependency.** The project has none: it ships hand-written
vectors in `sharedUI/src/commonMain/composeResources/drawable/` and reads them
with `vectorResource`, as `NodeSelector.kt:99` does. There is no
`ic_keyboard_arrow_down`, which is why the arrow-up drawable is rotated rather
than paired with a second asset.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :sharedUI:allTests`
Expected: PASS, 2 new tests

- [ ] **Step 5: Run the gate and commit**

```bash
./gradlew ktlintCheck detekt
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/FormSection.kt \
        sharedUI/src/commonTest/kotlin/com/github/kvn/component/FormSectionTest.kt
git commit -m "feat(ui): add a collapsible form section"
```

---

### Task 5: The tunnel form and its wiring

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardForm.kt`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt:63-89`
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml`
- Modify: `sharedUI/src/commonMain/composeResources/values-ru/strings.xml`, `values-de/strings.xml`, `values-nl/strings.xml`

**Interfaces:**
- Consumes: `WireGuardFormInput`, `WgField`, `toWireGuardInput()`, `validate()`, `toConfText()` (Task 3); `FormSection` (Task 4); `FormCard`, `FormField` from `FormFields.kt`; `SavedConfig`, `configOrNull()`.
- Produces: `@Composable internal fun WireGuardForm(saveLabel: String, onSave: (SavedConfig) -> Unit, modifier: Modifier, initial: SavedConfig?, initialInput: WireGuardFormInput)`.

- [ ] **Step 1: Add the strings**

In `sharedUI/src/commonMain/composeResources/values/strings.xml`, before `</resources>`:

```xml
    <string name="wg_section_keys">Keys &amp; peer</string>
    <string name="wg_section_awg20">AmneziaWG 2.0</string>
    <string name="wg_section_awg30">AmneziaWG 3.0</string>
    <string name="wg_section_awg31">AmneziaWG 3.1</string>
    <string name="wg_private_key_hint">Private key</string>
    <string name="wg_peer_public_key_hint">Peer public key</string>
    <string name="wg_preshared_key_hint">Preshared key</string>
    <string name="wg_tunnel_address_hint">Tunnel address</string>
    <string name="wg_tunnel_address_supporting">This peer\'s address inside the tunnel, e.g. 10.13.14.3</string>
    <string name="wg_allowed_ips_hint">AllowedIPs</string>
    <string name="wg_mtu_hint">MTU</string>
    <string name="wg_keepalive_hint">PersistentKeepalive</string>
    <string name="wg_keepalive_supporting">Seconds, or a low-high range</string>
    <string name="wg_header_protection_hint">HeaderProtectionKey</string>
    <string name="wg_content_padding_hint">ContentPaddingAddition</string>
    <string name="wg_rekey_after_time_hint">RekeyAfterTime</string>
    <string name="wg_rekey_timeout_hint">RekeyTimeout</string>
    <string name="wg_reject_after_time_hint">RejectAfterTime</string>
    <string name="wg_keepalive_timeout_hint">KeepaliveTimeout</string>
    <string name="wg_max_handshake_attempts_hint">MaxHandshakeAttempts</string>
    <string name="wg_random_trailers_label">RandomTrailers</string>
    <string name="wg_disable_cookies_label">DisableCookies</string>
```

`Jc`, `Jmin`, `Jmax`, `S1`–`S4`, `H1`–`H4` and `I1`–`I5` are `.conf` key names, not prose — use the literal strings in the composable rather than adding 15 identical resources.

Add the same keys to `values-ru`, `values-de` and `values-nl`, translating only the prose ones (`wg_section_keys`, the two `_supporting` lines). The key-name labels stay as-is in every locale, because they name the `.conf` keys the user's server config uses.

- [ ] **Step 2: Write the form**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardForm.kt`. Structure — identity and keys always open, the three AmneziaWG sections opening only when they carry values:

```kotlin
package com.github.kvn.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.kvn.theme.VpnOrange
import com.github.kvn.viewmodel.SavedConfig
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.address_hint
import kvn.sharedui.generated.resources.name_hint
import kvn.sharedui.generated.resources.port_hint
import kvn.sharedui.generated.resources.protocol_hint
import kvn.sharedui.generated.resources.wg_allowed_ips_hint
import kvn.sharedui.generated.resources.wg_disable_cookies_label
import kvn.sharedui.generated.resources.wg_keepalive_hint
import kvn.sharedui.generated.resources.wg_keepalive_supporting
import kvn.sharedui.generated.resources.wg_mtu_hint
import kvn.sharedui.generated.resources.wg_peer_public_key_hint
import kvn.sharedui.generated.resources.wg_preshared_key_hint
import kvn.sharedui.generated.resources.wg_private_key_hint
import kvn.sharedui.generated.resources.wg_random_trailers_label
import kvn.sharedui.generated.resources.wg_section_awg20
import kvn.sharedui.generated.resources.wg_section_awg30
import kvn.sharedui.generated.resources.wg_section_awg31
import kvn.sharedui.generated.resources.wg_section_keys
import kvn.sharedui.generated.resources.wg_tunnel_address_hint
import kvn.sharedui.generated.resources.wg_tunnel_address_supporting
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/**
 * Form for the two tunnel protocols, in place of the share-link form.
 *
 * Separate from [ConfigForm] because these serialise to `.conf` text rather
 * than a URL, and because 35 fields would not fit alongside the URL protocols
 * in one composable.
 *
 * There is no version selector: a config *is* AmneziaWG 3.1 because it sets
 * those keys, so leaving every obfuscation section empty saves a plain
 * WireGuard entry. See [WireGuardFormInput.toConfText].
 */
@Composable
internal fun WireGuardForm(
    saveLabel: String,
    onSave: (SavedConfig) -> Unit,
    initialInput: WireGuardFormInput,
    modifier: Modifier = Modifier,
    initial: SavedConfig? = null,
) {
    var input by remember(initialInput) { mutableStateOf(initialInput) }
    val errors = input.validate()

    FormCard(modifier) {
        // Identity — note the label distinction: this is the SERVER address,
        // while `Address` in the .conf is the tunnel address below.
        FormField(input.name, { input = input.copy(name = it) }, stringResource(Res.string.name_hint), Modifier.fillMaxWidth())
        FormField(input.serverAddress, { input = input.copy(serverAddress = it) }, stringResource(Res.string.address_hint), Modifier.fillMaxWidth())
        FormField(input.port, { input = input.copy(port = it.filter(Char::isDigit)) }, stringResource(Res.string.port_hint), Modifier.fillMaxWidth())

        FormSection(stringResource(Res.string.wg_section_keys), initiallyExpanded = true) {
            FormField(input.privateKey, { input = input.copy(privateKey = it) }, stringResource(Res.string.wg_private_key_hint), Modifier.fillMaxWidth(), secret = true)
            FormField(input.peerPublicKey, { input = input.copy(peerPublicKey = it) }, stringResource(Res.string.wg_peer_public_key_hint), Modifier.fillMaxWidth())
            FormField(input.presharedKey, { input = input.copy(presharedKey = it) }, stringResource(Res.string.wg_preshared_key_hint), Modifier.fillMaxWidth(), secret = true)
            FormField(
                input.tunnelAddress,
                { input = input.copy(tunnelAddress = it) },
                stringResource(Res.string.wg_tunnel_address_hint),
                Modifier.fillMaxWidth(),
                supporting = errors[WgField.TUNNEL_ADDRESS]
                    ?: stringResource(Res.string.wg_tunnel_address_supporting),
            )
            FormField(input.allowedIps, { input = input.copy(allowedIps = it) }, stringResource(Res.string.wg_allowed_ips_hint), Modifier.fillMaxWidth())
            FormField(input.mtu, { input = input.copy(mtu = it) }, stringResource(Res.string.wg_mtu_hint), Modifier.fillMaxWidth(), supporting = errors[WgField.MTU])
            FormField(
                input.keepalive,
                { input = input.copy(keepalive = it) },
                stringResource(Res.string.wg_keepalive_hint),
                Modifier.fillMaxWidth(),
                supporting = errors[WgField.KEEPALIVE] ?: stringResource(Res.string.wg_keepalive_supporting),
            )
        }

        FormSection(stringResource(Res.string.wg_section_awg20), initiallyExpanded = input.hasAwg20()) {
            listOf(
                Triple("Jc", input.jc, WgField.JC),
                Triple("Jmin", input.jmin, WgField.JMIN),
                Triple("Jmax", input.jmax, WgField.JMAX),
                Triple("S1", input.s1, WgField.S1),
                Triple("S2", input.s2, WgField.S2),
                Triple("S3", input.s3, WgField.S3),
                Triple("S4", input.s4, WgField.S4),
                Triple("H1", input.h1, WgField.H1),
                Triple("H2", input.h2, WgField.H2),
                Triple("H3", input.h3, WgField.H3),
                Triple("H4", input.h4, WgField.H4),
            ).forEach { (label, value, field) ->
                FormField(
                    value = value,
                    onValueChange = { input = input.setAwgField(field, it) },
                    label = label,
                    modifier = Modifier.fillMaxWidth(),
                    supporting = errors[field],
                )
            }
        }

        FormSection(stringResource(Res.string.wg_section_awg30), initiallyExpanded = input.hasAwg30()) {
            listOf(
                Triple("I1", input.i1, WgField.I1),
                Triple("I2", input.i2, WgField.I2),
                Triple("I3", input.i3, WgField.I3),
                Triple("I4", input.i4, WgField.I4),
                Triple("I5", input.i5, WgField.I5),
                Triple(stringResource(Res.string.wg_header_protection_hint), input.headerProtectionKey, WgField.HEADER_PROTECTION_KEY),
                Triple(stringResource(Res.string.wg_content_padding_hint), input.contentPaddingAddition, WgField.CONTENT_PADDING_ADDITION),
                Triple(stringResource(Res.string.wg_rekey_after_time_hint), input.rekeyAfterTime, WgField.REKEY_AFTER_TIME),
                Triple(stringResource(Res.string.wg_rekey_timeout_hint), input.rekeyTimeout, WgField.REKEY_TIMEOUT),
                Triple(stringResource(Res.string.wg_reject_after_time_hint), input.rejectAfterTime, WgField.REJECT_AFTER_TIME),
                Triple(stringResource(Res.string.wg_keepalive_timeout_hint), input.keepaliveTimeout, WgField.KEEPALIVE_TIMEOUT),
                Triple(stringResource(Res.string.wg_max_handshake_attempts_hint), input.maxHandshakeAttempts, WgField.MAX_HANDSHAKE_ATTEMPTS),
            ).forEach { (label, value, field) ->
                FormField(
                    value = value,
                    onValueChange = { input = input.setAwgField(field, it) },
                    label = label,
                    modifier = Modifier.fillMaxWidth(),
                    supporting = errors[field],
                )
            }
        }

        FormSection(
            stringResource(Res.string.wg_section_awg31),
            initiallyExpanded = input.randomTrailers || input.disableCookies,
        ) {
            SwitchRow(stringResource(Res.string.wg_random_trailers_label), input.randomTrailers) {
                input = input.copy(randomTrailers = it)
            }
            SwitchRow(stringResource(Res.string.wg_disable_cookies_label), input.disableCookies) {
                input = input.copy(disableCookies = it)
            }
        }

        Button(
            onClick = {
                onSave(
                    SavedConfig(
                        id = initial?.id ?: Uuid.random().toString(),
                        displayName = input.name.trim(),
                        shareLink = input.toConfText(),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = VpnOrange),
            enabled = errors.isEmpty(),
        ) {
            Text(saveLabel, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
```

- [ ] **Step 3: Add the two helpers the form needs**

Append to `WireGuardFormModel.kt`:

```kotlin
/** True when any AmneziaWG 2.0 parameter carries a value. */
internal fun WireGuardFormInput.hasAwg20(): Boolean =
    listOf(jc, jmin, jmax, s1, s2, s3, s4, h1, h2, h3, h4).any { it.isNotBlank() }

/** True when any AmneziaWG 3.0 parameter carries a value. */
internal fun WireGuardFormInput.hasAwg30(): Boolean =
    listOf(
        i1, i2, i3, i4, i5, headerProtectionKey, contentPaddingAddition,
        rekeyAfterTime, rekeyTimeout, rejectAfterTime, keepaliveTimeout, maxHandshakeAttempts,
    ).any { it.isNotBlank() }

/**
 * Sets one obfuscation field by name.
 *
 * A `when` rather than reflection, which Kotlin/Native does not have: 28
 * copy-lambdas at the call sites would be worse to read than this is.
 */
internal fun WireGuardFormInput.setAwgField(field: WgField, value: String): WireGuardFormInput =
    when (field) {
        WgField.JC -> copy(jc = value)
        WgField.JMIN -> copy(jmin = value)
        WgField.JMAX -> copy(jmax = value)
        WgField.S1 -> copy(s1 = value)
        WgField.S2 -> copy(s2 = value)
        WgField.S3 -> copy(s3 = value)
        WgField.S4 -> copy(s4 = value)
        WgField.H1 -> copy(h1 = value)
        WgField.H2 -> copy(h2 = value)
        WgField.H3 -> copy(h3 = value)
        WgField.H4 -> copy(h4 = value)
        WgField.I1 -> copy(i1 = value)
        WgField.I2 -> copy(i2 = value)
        WgField.I3 -> copy(i3 = value)
        WgField.I4 -> copy(i4 = value)
        WgField.I5 -> copy(i5 = value)
        WgField.HEADER_PROTECTION_KEY -> copy(headerProtectionKey = value)
        WgField.CONTENT_PADDING_ADDITION -> copy(contentPaddingAddition = value)
        WgField.REKEY_AFTER_TIME -> copy(rekeyAfterTime = value)
        WgField.REKEY_TIMEOUT -> copy(rekeyTimeout = value)
        WgField.REJECT_AFTER_TIME -> copy(rejectAfterTime = value)
        WgField.KEEPALIVE_TIMEOUT -> copy(keepaliveTimeout = value)
        WgField.MAX_HANDSHAKE_ATTEMPTS -> copy(maxHandshakeAttempts = value)
        WgField.NAME, WgField.SERVER_ADDRESS, WgField.PORT, WgField.PRIVATE_KEY,
        WgField.PEER_PUBLIC_KEY, WgField.TUNNEL_ADDRESS, WgField.MTU, WgField.KEEPALIVE,
        -> this
    }
```

- [ ] **Step 4: Dispatch from `ConfigForm`**

In `ConfigForm.kt`, replace the body between the `NotEditableCard` guard and `val state =` with a tunnel branch. After

```kotlin
    if (initial != null && initialProtocol == null) {
        NotEditableCard(initial, modifier)
        return
    }
```

insert:

```kotlin
    // The tunnel protocols serialise to `.conf` text, not a share link, so they
    // get their own form rather than a branch inside this one.
    if (initialProtocol == FormProtocol.WIREGUARD || initialProtocol == FormProtocol.AMNEZIAWG) {
        WireGuardForm(
            saveLabel = saveLabel,
            onSave = onSave,
            initialInput = initialConfig!!.toWireGuardInput()!!
                .copy(name = initial?.displayName.orEmpty()),
            modifier = modifier,
            initial = initial,
        )
        return
    }
```

Add `FormProtocol.WIREGUARD` and `FormProtocol.AMNEZIAWG` branches to the
`when (state.protocol)` so the `when` stays exhaustive; both call
`WireGuardForm` with `initialInput = WireGuardFormInput(name = state.name)`
for a from-scratch entry.

- [ ] **Step 5: Build and run every test**

Run: `./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests`
Expected: PASS. Fix any ktlint findings **by hand** — do not run `ktlintFormat`.

- [ ] **Step 6: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardForm.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/WireGuardFormModel.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigForm.kt \
        sharedUI/src/commonMain/composeResources/values/strings.xml \
        sharedUI/src/commonMain/composeResources/values-ru/strings.xml \
        sharedUI/src/commonMain/composeResources/values-de/strings.xml \
        sharedUI/src/commonMain/composeResources/values-nl/strings.xml
git commit -m "feat(ui): edit WireGuard and AmneziaWG configs in a real form"
```

---

### Task 6: Prove it against the engine and the device

Unit tests prove the text round-trips through KVN's own parser. They cannot
prove shoes will load it — that is the failure mode behind the bug that
started this work, so it gets its own gate.

**Files:**
- Temporary: `shared/src/androidHostTest/kotlin/com/github/kvn/engine/TempDumpTest.kt` (deleted in Step 4)
- Modify: `CLAUDE.md`

- [ ] **Step 1: Dump a generated config**

Create the temporary dump test:

```kotlin
package com.github.kvn.engine

import java.io.File
import kotlin.test.Test

class TempDumpTest {
    @Test
    fun dump() {
        val text = File("/tmp/kvn-editor-out.conf").readText()
        val parsed = parseWireGuardConfig(text)
        val yaml = ShoesConfigGenerator.generate(parsed, tunFd = 7, dns = DnsProvider.Cloudflare)
        File("/tmp/kvn-editor-out.yaml").writeText(yaml)
    }
}
```

Save the `.conf` the editor produces to `/tmp/kvn-editor-out.conf` — either by
adding a one-off `println(input.toConfText())` in `WireGuardFormModelTest` and
copying the output, or by exporting it from the running app.

Run: `./gradlew :shared:testAndroidHostTest --tests "*TempDumpTest*"`

- [ ] **Step 2: Dry-run it against shoes**

Run: `~/VibeCode/shoes/target/debug/shoes -d /tmp/kvn-editor-out.yaml`
Expected: `Finishing dry run, config parsed successfully.`

A failure here means the editor produced something structurally valid Kotlin
that shoes will not load. Fix the writer, do not work around it.

- [ ] **Step 3: Verify on a device**

```bash
./gradlew :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Open the scanned AmneziaWG server, confirm the form shows its real values
(`Jc = 6`, the ranged `H1`, both 3.1 toggles on), save without changing
anything, then connect. Confirm the tunnel establishes and carries traffic —
that is the only evidence the round-trip preserved what the wire depends on.

Then check `adb shell dumpsys connectivity | grep -oE "InterfaceName: tun[0-9]+"`
shows a tun while connected and nothing after disconnecting.

- [ ] **Step 4: Delete the temporary test**

```bash
rm -rf shared/src/androidHostTest
```

- [ ] **Step 5: Update the docs**

In `CLAUDE.md`, under the AmneziaWG rules, add:

```
- WireGuard and AmneziaWG configs are stored as their `.conf` text in
  `SavedConfig.shareLink` and edited through `WireGuardForm`, not the
  share-link form. `writeWireGuardConfig` is the mirror of
  `parseWireGuardConfig` and the third place the write-by-omission rule
  applies, after the parser and `ShoesConfigGenerator`. A config with every
  obfuscation field at its default writes plain WireGuard — that is how one
  form serves both protocols with no version selector.
```

- [ ] **Step 6: Run the full gate and commit**

```bash
./gradlew ktlintCheck detekt :shared:allTests :sharedUI:allTests :androidApp:testDebugUnitTest
git status -s   # confirm shared/src/androidHostTest is gone
git add CLAUDE.md
git commit -m "docs: record how tunnel configs are stored and edited"
```

---

## Self-Review

**Spec coverage.** Writer → Tasks 1–2. `formProtocolOrNull` and the form model
→ Task 3. Field grouping and the `Address`/`Endpoint` label split → Tasks 4–5.
Validation (header protection, ranges) → Task 3, surfaced in Task 5. Testing —
round-trips, omission, plain-stays-plain, keepalive precedence → Tasks 1–3;
engine dry-run and device check → Task 6. Out-of-scope items (key generation,
raw `.conf` mode, NaiveProxy/mieru, sharing out) have no tasks, as intended.

**Known gap, deliberately left.** `FormProtocol.defaultPort` is used by
`ConfigFormState` to seed the port for URL protocols; the tunnel form does not
route through `ConfigFormState`, so `DEFAULT_WG_PORT` on the two new enum
entries is only there to satisfy the constructor. If Task 3's implementer finds
that awkward, adding a nullable `defaultPort` is a reasonable local change.

**Type consistency.** `writeWireGuardConfig(ServerConfig): String` is used
identically in Tasks 2, 3 and 6. `WgField`, `WireGuardFormInput`,
`toWireGuardInput()`, `validate(): Map<WgField, String>` and `toConfText()`
match between their definition in Task 3 and their use in Task 5.
`FormSection(title, initiallyExpanded, modifier, content)` matches between
Task 4 and Task 5. `hasAwg20()`, `hasAwg30()` and `setAwgField()` are defined
in Task 5 Step 3 and used in Task 5 Step 2 — same task, and the step order puts
the definition after first use, so implement Step 3 before compiling Step 2.
