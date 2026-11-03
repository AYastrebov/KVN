# Home Network Access Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An SSTP or OpenConnect server can carry one home network (an IPv4 private subnet, `192.168.1.0/24` offered by default, off until turned on) that the generated shoes config carves out of its private-range block list, so the home router and its devices are reachable through the tunnel.

**Architecture:** A validated value type `HomeNetwork` in `shared` engine. It is a field on `SstpConfig` and `OpenConnectConfig`, carried in KVN's own links as `home=`, so it reaches `TunnelPlan` and `ShoesConfigGenerator` through the existing path with no start-path changes. The generator writes the private block list minus the home subnet; the allow rule and its single `client_chain` are untouched. The SSTP and OpenConnect forms get a switch and a field.

**Tech Stack:** Kotlin Multiplatform (`shared`, `sharedUI`), Compose Multiplatform, kotlin.test, shoes 0.9.4.

**Spec:** `docs/superpowers/specs/2026-11-03-home-network-access-design.md`

**Base:** this branch was cut from `cb9ce60`. Rebase it on `master` before Task 1, and onto #64 (proxies drop IPv6) if that has not merged yet: #64 changes `ShoesConfigGenerator`, `TunnelPlan`, `ShoesConfigGeneratorTest` and `TunnelPlanTest`, the files Task 3 edits, and its tests show how to check a rule line rather than a bare CIDR.

**shoes:** no change needed. No shoes code filters private destinations (checked in `src/sstp`, `src/openconnect`, `src/tun`, `src/client_proxy_selector.rs` at v0.9.4), and rules match any CIDR list. shoes ≥ 0.9.3 resets a blocked SYN, which makes Task 6's run 2 fail fast; shoes#154, released in 0.9.5 (#67), removes the OpenConnect pin Task 6 needed on 0.9.4.

## Global Constraints

- Only `SstpConfig` and `OpenConnectConfig` get the field; no other protocol, form or link changes.
- A home network is an IPv4 CIDR entirely inside `10.0.0.0/8`, `172.16.0.0/12` or `192.168.0.0/16`, prefix `/16` to `/32`, not overlapping `10.0.0.0/24`. Host bits are cleared; a bare address is `/32`.
- Default offered in the form: `192.168.1.0/24`. Off (`null`) by default; links without `home=` parse as off.
- Never a `/0` mask; the private-range block rule is still emitted; one allow rule, one `client_chain`.
- A config without a home network generates YAML byte-identical to today's.
- User-visible strings through `Res.string`, in `values`, `values-de`, `values-nl`, `values-ru`.
- Backtick test names: no commas. This codebase names tests in camelCase; follow it.
- Fix style findings by hand. Do not run `ktlintFormat`, not even per module: on 2026-11-02 a per-module run rewrote 11 files nobody had touched. If it is ever run, `git checkout` every file outside the change.
- Run Gradle checks and `git commit` (the pre-commit hook runs the gate) under JDK 17: detekt fails on a newer JDK with a bare version string as its message (`docs/static-analysis.md`).
- A test that checks a rule's absence matches the rule line (`- "192.168.0.0/16"` inside the block list), never a bare CIDR string: a WireGuard `allowed_ips` or a v6 list can name the same CIDR legitimately.
- Done = `:shared:allTests`, `:sharedUI:build`, `:sharedUI:desktopTest`, and both gate invocations pass (`./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt`).

## Review Focus

1. **A home subnet that is the whole of a private range's edge** (`192.168.0.0/16`, `172.16.0.0/16`, `192.168.255.0/24`): the carve-out must return the right siblings or nothing, never the full range again. Pinned in Task 3.
2. **A home subnet in `172.16.0.0/12` or `10.0.0.0/8`**: only that range's entry changes; the other entries are untouched. Pinned in Task 3.
3. **An old saved link / a link written by an older build**: parses with `homeNetwork == null` and regenerates identical YAML. Pinned in Tasks 2 and 3.
4. **Switch off with a value in the field**: the saved link has no `home=`; switching on with an empty field fills `192.168.1.0/24`. Pinned in Task 4.
5. **Pasting a Keenetic address after enabling home network**: the setting survives. Pinned in Task 4.

---

### Task 1: `HomeNetwork` value type

**Files:**
- Create: `shared/src/commonMain/kotlin/com/github/kvn/engine/HomeNetwork.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/HomeNetworkTest.kt`

**Interfaces:**
- Produces:
  - `class HomeNetwork private constructor(val network: Int /* IPv4 as UInt bits in an Int */, val prefix: Int)` with value equality; `override fun toString(): String` = `"a.b.c.d/p"`.
  - `companion object { const val DEFAULT: String = "192.168.1.0/24"; fun parse(text: String): HomeNetwork; fun parseOrNull(text: String): HomeNetwork? }` — `parse` trims, throws `IllegalArgumentException` with one of the messages below.
  - `fun HomeNetwork.carveOut(cidrs: List<String>): List<String>` — returns `cidrs` with each IPv4 entry that contains this network replaced, in place, by the minimal CIDRs covering (entry − this network); every other entry (IPv6, non-containing v4) unchanged and in order.

Messages (exact; the form and link parser surface them):
- `"Home network must be an IPv4 subnet such as 192.168.1.0/24"` — not parseable, or prefix outside 0..32.
- `"Home network must lie inside 10.0.0.0/8, 172.16.0.0/12 or 192.168.0.0/16"`
- `"Home network must be no wider than /16"`
- `"Home network must not overlap 10.0.0.0/24, the tunnel's own addresses"`

- [ ] **Step 1: Write the failing tests**

```kotlin
class HomeNetworkTest {
    @Test fun theDefaultParses() = assertEquals("192.168.1.0/24", HomeNetwork.parse(HomeNetwork.DEFAULT).toString())
    @Test fun hostBitsAreCleared() = assertEquals("192.168.1.0/24", HomeNetwork.parse("192.168.1.1/24").toString())
    @Test fun aBareAddressIsASingleHost() = assertEquals("192.168.1.1/32", HomeNetwork.parse(" 192.168.1.1 ").toString())
    @Test fun eachPrivateRangeIsAccepted() {
        listOf("10.1.0.0/16", "172.20.5.0/24", "192.168.0.0/16").forEach { HomeNetwork.parse(it) }
    }
    @Test fun refusals() {
        mapOf(
            "nonsense" to "must be an IPv4 subnet",
            "192.168.1.0/33" to "must be an IPv4 subnet",
            "fd00::/64" to "must be an IPv4 subnet",
            "8.8.8.0/24" to "must lie inside",
            "127.0.0.0/24" to "must lie inside",
            "169.254.0.0/16" to "must lie inside",
            "172.32.0.0/24" to "must lie inside",
            "192.168.0.0/15" to "must lie inside",
            "10.0.0.0/8" to "no wider than /16",
            "10.0.0.0/24" to "must not overlap 10.0.0.0/24",
            "10.0.0.128/25" to "must not overlap 10.0.0.0/24",
            "10.0.0.0/16" to "must not overlap 10.0.0.0/24",
        ).forEach { (text, message) ->
            assertContains(assertFailsWith<IllegalArgumentException>(text) { HomeNetwork.parse(text) }.message!!, message)
        }
    }
    @Test fun parseOrNullReturnsNullOnRefusal() = assertNull(HomeNetwork.parseOrNull("8.8.8.0/24"))
    @Test fun carveOutReplacesOnlyTheContainingRange() {
        val out = HomeNetwork.parse("192.168.1.0/24").carveOut(listOf("10.0.0.0/8", "192.168.0.0/16", "fc00::/7"))
        assertEquals(
            listOf(
                "10.0.0.0/8",
                "192.168.0.0/24", "192.168.2.0/23", "192.168.4.0/22", "192.168.8.0/21",
                "192.168.16.0/20", "192.168.32.0/19", "192.168.64.0/18", "192.168.128.0/17",
                "fc00::/7",
            ),
            out,
        )
    }
    @Test fun carvingOutAWholeRangeRemovesIt() =
        assertEquals(listOf("10.0.0.0/8"), HomeNetwork.parse("192.168.0.0/16").carveOut(listOf("10.0.0.0/8", "192.168.0.0/16")))
    @Test fun carvingOutTheLastSubnetOfARange() =
        assertEquals("192.168.0.0/17", HomeNetwork.parse("192.168.255.0/24").carveOut(listOf("192.168.0.0/16")).first())
}
```

Also add a coverage property test `carveOutCoversEverythingElse`: for home networks `192.168.1.0/24`, `172.20.5.0/24`, `10.9.0.0/16`, `192.168.7.42/32`, sample addresses (every `/24` network address and its `.255` in the parent range is enough) and assert each is covered by the result iff it is not in the home network, and that no two result CIDRs overlap.

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :shared:desktopTest --tests 'com.github.kvn.engine.HomeNetworkTest'` (`shared`'s JVM target is `desktop`; there is no `jvmTest`)
Expected: FAIL, `HomeNetwork` unresolved.

- [ ] **Step 3: Implement `HomeNetwork`**

Parse with a strict dotted-quad reader (four decimal octets 0..255, no leading `+`, no IPv6); check in the order of the messages above. `carveOut`: for a parent `P/p` containing `H/h`, walk prefix lengths `p+1..h` and at each emit the sibling of the half that holds `H` — that is the minimal cover, ordered by address ascending (sort the emitted siblings by network address so the list reads as in the test).

- [ ] **Step 4: Run to verify they pass** — same command, Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add shared/src/commonMain/kotlin/com/github/kvn/engine/HomeNetwork.kt shared/src/commonTest/kotlin/com/github/kvn/engine/HomeNetworkTest.kt
git commit -m "feat: HomeNetwork, a private IPv4 subnet the block rules can carve out"
```

---

### Task 2: The field on the configs and in their links

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ServerConfig.kt` (`SstpConfig`, `OpenConnectConfig`)
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShareLinkParser.kt` (`parseSstpUrl`, `parseOpenConnectUrl`, and their KDoc link shapes)
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/SstpConfigTest.kt`, `OpenConnectConfigTest.kt`

**Interfaces:**
- Consumes: `HomeNetwork.parse(text: String): HomeNetwork` (Task 1).
- Produces: `SstpConfig.homeNetwork: HomeNetwork? = null` and `OpenConnectConfig.homeNetwork: HomeNetwork? = null`, placed just before `tag`. Link parameter name: `home`, value the CIDR text (percent-decoding as for the other parameters).

- [ ] **Step 1: Write the failing tests** (in each of the two test classes, with the protocol's own scheme)

```kotlin
@Test fun aHomeNetworkIsRead() =
    assertEquals("192.168.1.0/24", parseSstpUrl("sstp://u:p@h.example?home=192.168.1.0%2F24#n").homeNetwork.toString())
@Test fun hostBitsInTheLinkAreCleared() =
    assertEquals("192.168.1.0/24", parseSstpUrl("sstp://u:p@h.example?home=192.168.1.1/24#n").homeNetwork.toString())
@Test fun aLinkWithoutHomeHasNone() = assertNull(parseSstpUrl("sstp://u:p@h.example#n").homeNetwork)
@Test fun aPublicHomeNetworkIsRefused() {
    val e = assertFailsWith<IllegalArgumentException> { parseSstpUrl("sstp://u:p@h.example?home=8.8.8.0/24#n") }
    assertContains(e.message!!, "must lie inside")
}
```

- [ ] **Step 2: Run to verify they fail** — `./gradlew :shared:desktopTest --tests '*SstpConfigTest' --tests '*OpenConnectConfigTest'`. Expected: FAIL, `homeNetwork` unresolved.

- [ ] **Step 3: Add the field and read `home`** in both parsers via `HomeNetwork.parse`; an empty `home=` is treated as absent. Update both KDoc link shapes to end `…&home=#name`.

- [ ] **Step 4: Run to verify they pass**, plus the whole suite: `./gradlew :shared:desktopTest`. Expected: PASS.

- [ ] **Step 5: Commit** — `git commit -m "feat: SSTP and OpenConnect carry a home network, as home= in their links"`

---

### Task 3: The generator carves the home network out of the block rule

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShoesConfigGenerator.kt:86`
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/session/TunnelPlan.kt`, `shared/src/commonMain/kotlin/com/github/kvn/session/TunnelController.kt:300`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/ShoesConfigGeneratorTest.kt`, and `TunnelPlan`'s existing test file (`grep -rl "class TunnelPlanTest" shared/src/commonTest`)

**Interfaces:**
- Consumes: `HomeNetwork.carveOut(cidrs: List<String>): List<String>`; `SstpConfig.homeNetwork`, `OpenConnectConfig.homeNetwork`.
- Produces: `val ServerConfig.homeNetwork: HomeNetwork?` extension in `ShoesConfigGenerator.kt`'s package (SSTP/OpenConnect field, `null` for every other type — exhaustive `when`); `TunnelPlan.homeNetworkNote: String?` = `"home network ${it} through the tunnel"` or `null`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun aHomeNetworkIsCarvedOutOfTheBlockRule() {
    val yaml = ShoesConfigGenerator.generate(SstpConfig("u", "p", "h.example", homeNetwork = HomeNetwork.parse("192.168.1.0/24")), tunFd = 3)
    val block = yaml.substringAfter("  rules:").substringBefore("action: block")
    assertFalse("- \"192.168.0.0/16\"" in block, block)
    assertTrue("- \"192.168.0.0/24\"" in block && "- \"192.168.128.0/17\"" in block, block)
    // Only the trailing v6 drop may be a /0, and it must come last.
    assertEquals(listOf("::/0"), Regex("\"([0-9a-f.:]+/0)\"").findAll(yaml).map { it.groupValues[1] }.toList())
    assertTrue(yaml.trimEnd().endsWith("action: block"), yaml)
    assertEquals(1, Regex("client_chain:").findAll(yaml).count())
}
@Test fun withoutAHomeNetworkTheYamlIsUnchanged() {
    // same assertion for OpenConnect
    val plain = SstpConfig("u", "p", "h.example")
    assertEquals(ShoesConfigGenerator.generate(plain, 3), ShoesConfigGenerator.generate(plain.copy(homeNetwork = null), 3))
    assertTrue("\"192.168.0.0/16\"" in ShoesConfigGenerator.generate(plain, 3))
}
```

Add the OpenConnect twin of the first test with `172.20.5.0/24` (asserts `"172.16.0.0/12"` gone, `"192.168.0.0/16"` still present). In the `TunnelPlan` test: `homeNetworkNote` is `"home network 192.168.1.0/24 through the tunnel"` for such a config and `null` for a VLESS one.

- [ ] **Step 2: Run to verify they fail** — `./gradlew :shared:desktopTest --tests '*ShoesConfigGeneratorTest' --tests '*TunnelPlanTest'`.

- [ ] **Step 3: Implement**: at line 86, pass `config.homeNetwork?.carveOut(list) ?: list` for the block list (both the v4-only and the carried-v6 list). Add `homeNetworkNote` to `TunnelPlan`, and append `, ${it}` to the start log at `TunnelController.kt:300` when it is non-null. If `IosVpnController` logs its own start line, append it there too.

- [ ] **Step 4: Run to verify they pass**, then `./gradlew :shared:allTests` (iOS targets included). Expected: PASS.

- [ ] **Step 5: Check the new shape with shoes 0.9.4.** `check` is a subcommand of the `shoes` CLI, not of `shoesd` (which has no dry run). Fetch the CLI from the pinned release into the scratchpad, never the repo:

```bash
gh release download v0.9.4 -R AYastrebov/shoes -p shoes-linux-x86_64.tar.gz -D "$SCRATCH/shoes-cli"
tar -xzf "$SCRATCH/shoes-cli/shoes-linux-x86_64.tar.gz" -C "$SCRATCH/shoes-cli"
```

Write the YAML the first test generates (fd `0`, fake credentials) for SSTP and for OpenConnect to scratch files and run `"$SCRATCH/shoes-cli/shoes" check <file>`. Expected: `config parsed successfully`, exit 0 (a refused config exits 1 and names the field; checked 2026-11-03). As a control, add a field shoes does not know and confirm exit 1. Record the commands and results in the commit message body.

- [ ] **Step 6: Commit** — `git commit -m "feat: carve an SSTP or OpenConnect home network out of the private-range block"`

---

### Task 4: The form

**Files:**
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormModel.kt` (`FormInput`)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/ConfigFormState.kt` (state fields, `toInput()`, initial values from the edited config)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/SstpField.kt`, `OpenConnectField.kt` (invalid-field enums, links)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/component/SstpFields.kt`, `OpenConnectFields.kt` (UI)
- Modify: `sharedUI/src/commonMain/composeResources/values{,-de,-nl,-ru}/strings.xml`
- Test: `sharedUI/src/commonTest/kotlin/com/github/kvn/component/ConfigFormModelTest.kt`, `ConfigFormStateTest.kt`

**Interfaces:**
- Consumes: `HomeNetwork.parseOrNull`, `HomeNetwork.DEFAULT`, `SstpConfig.homeNetwork`, `OpenConnectConfig.homeNetwork`.
- Produces: `FormInput.homeNetworkOn: Boolean = false`, `FormInput.homeNetwork: String = ""`; `ConfigFormState.homeNetworkOn` / `homeNetwork` (mutable state) and `fun ConfigFormState.switchHomeNetwork(on: Boolean)` which, turning on with a blank field, fills `HomeNetwork.DEFAULT`; `SstpField.HOME_NETWORK`, `OpenConnectField.HOME_NETWORK`, marked when `homeNetworkOn && homeNetwork.isNotBlank() && parseOrNull == null` (blank while on: Save held, field not marked, like other required fields). Links: when `homeNetworkOn` and the value parses, add `"home" to <normalized text>` as the last parameter before `#`; when off, nothing.
- Strings: `home_network_label` = "Home network", `home_network_hint` = "Subnet", `home_network_supporting` = "Reach this subnet (the router and devices at home) through this server. On a network that uses the same subnet, iOS and desktop reach the local one instead." Translate for de, nl, ru.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun switchingOnFillsTheDefault()            // state: switchHomeNetwork(true) on a blank field → homeNetwork == "192.168.1.0/24"
@Test fun switchingOnKeepsATypedValue()          // homeNetwork = "10.9.0.0/16"; switchHomeNetwork(true) → unchanged
@Test fun theLinkCarriesHomeWhenOn()             // SSTP and OpenConnect: toShareLink() parses back with homeNetwork 192.168.1.0/24
@Test fun theLinkHasNoHomeWhenOff()              // homeNetworkOn = false, homeNetwork = "192.168.1.0/24" → link has no "home="
@Test fun aBadHomeNetworkIsMarkedAndHoldsSave()  // "8.8.8.0/24" → HOME_NETWORK in invalid fields; canSave false
@Test fun editingAServerWithAHomeNetworkShowsItOn() // state built from a config with homeNetwork → homeNetworkOn true, field "192.168.1.0/24"
@Test fun pastingAKeeneticAddressKeepsTheHomeNetwork() // on + value set, updateAddress("https://1234.name.keenetic.pro/?abc") → unchanged
```

Each comment is the test's assertion; use the existing helpers in these test files for building state and input.

- [ ] **Step 2: Run to verify they fail** — `./gradlew :sharedUI:desktopTest --tests '*ConfigFormModelTest' --tests '*ConfigFormStateTest'`.

- [ ] **Step 3: Implement**: fields and link writing as in Interfaces; include `HOME_NETWORK` in the `*InvalidFields()` sets (so Save already gates on them via `ConfigFormModel.kt:132/152`), and add a blank-while-on check to the same can-save conditions. In `SstpFields`/`OpenConnectFields`, after the existing last row, a `FormSwitchRow(label = home_network_label, supporting = home_network_supporting)` and, when on, a `FormField(label = home_network_hint, isError = HOME_NETWORK in invalid)`.

- [ ] **Step 4: Run to verify they pass**; then `./gradlew :sharedUI:build :sharedUI:desktopTest`. Expected: PASS.

- [ ] **Step 5: Check the layout at font scale 1.15** as `docs/architecture/ui.md` describes (desktop run at least; note if Android was not checked).

- [ ] **Step 6: Commit** — `git commit -m "feat: a Home network switch on the SSTP and OpenConnect forms"`

---

### Task 5: Docs and the gate

**Files:**
- Modify: `AGENTS.md` (Security rules, the private-range bullet)
- Modify: `docs/shoes-engine.md` (the SSTP and OpenConnect bullets: link shape gains `&home=`, one sentence on the carve-out)
- Modify: `docs/architecture/overview.md` (a short "Home network" paragraph: what it does and the per-platform routing from the spec's "Routing on each platform", marked unverified on devices)
- Modify: `ROADMAP.md` (an entry for the feature, unchecked live test on Android against a Keenetic)

- [ ] **Step 1: Edit AGENTS.md** — append to the private-range bullet: "The one exception: the home network a user set on an SSTP or OpenConnect server is carved out of that list (`HomeNetwork.carveOut`); nothing else is."
- [ ] **Step 2: Edit the other three docs** as listed.
- [ ] **Step 3: Run the gate** — `./gradlew ktlintCheck detekt && ./gradlew -p build-logic ktlintCheck detekt`. Expected: BUILD SUCCESSFUL. Fix findings at their cause (see `docs/static-analysis.md`); no baseline regeneration.
- [ ] **Step 4: Commit** — `git commit -m "docs: the home network exception to the private-range rules"`

---

### Task 6: Live check against the Keenetic's SSTP and OpenConnect servers

The user's Keenetic runs both servers. Its address, logins, camouflage secrets, LAN subnet and device addresses come from the chat and live only in owner-only scratch files (`umask 077`): never in the repo, a commit, a PR, a doc or memory, and never printed. Build the links locally (`sstp://…` and `openconnect://…`, with `home=`), push each to the emulator's `Download` folder, import it with **Add Server → Import from File**, then delete it on the device and `shred -u` it here. Neither scheme is registered for intents, by design.

**Preconditions:**
- "NAT for clients" is on for both servers on the router. Keenetic ships OpenConnect with it off; without it the session has no Internet, which is a router setting, not this feature.
- On shoes 0.9.4, OpenConnect needs the server's certificate pin: the router's OpenConnect server sends its Let's Encrypt leaf without YR1, and webpki refuses it with `UnknownIssuer`. Compute the pin from the leaf the server sends: `openssl s_client -connect <host>:443 -servername <host> </dev/null | openssl x509 -outform der | sha256sum`. From shoes 0.9.5 (#67, shoes#154) no pin is needed: the chain is completed from Let's Encrypt's intermediates. Run 1 was repeated unpinned on 0.9.5, 2026-11-03: the router page and the Internet loaded.
- The router's LAN subnet and two targets on it: the router's own web UI, and a second device with a port that answers (a NAS, a printer's page). Identify each page by its **content**, not by the fact that something answered: this workstation's own LAN may use the same subnet (OpenWrt also defaults to `192.168.1.1`), and the emulator's traffic leaves through the host, so a page that loads with the VPN off came from here, not from the Keenetic. Load both targets once with the VPN off and note what answers.

**Runs** (Android emulator, Chrome), for SSTP and for OpenConnect:

| Run | Home network | Router UI | Second home device | Internet |
| --- | --- | --- | --- | --- |
| 0 | off | blocked: today's behaviour, the testers' report | blocked | loads, exit is the router |
| 1 | the router's `/24` | loads, Keenetic content | loads | loads |
| 2 | the router's address as `/32` | loads | **blocked**, and fast (shoes ≥ 0.9.3 resets a blocked SYN) | loads |

Run 2 is the negative check: it shows the carve-out is exactly the subnet typed, not the whole private range. For each run, note the home-network line in the session log (`adb logcat | rg KVN`, Task 3's `homeNetworkNote`).

- [x] **Step 1:** Build the SSTP link in scratch, import it, and do run 0. Expected: router blocked, Internet loads.
- [x] **Step 2:** Runs 1 and 2 on SSTP, editing the server through the form (the switch and the field): this also exercises Task 4 on a device. Expected: as in the table.
- [x] **Step 3:** Runs 0, 1 and 2 on OpenConnect, with the pin. Expected: as in the table.
- [ ] **Step 4:** Same-subnet behaviour. If this workstation's LAN uses the router's subnet, run 1 shows which side wins on the emulator: with the VPN on, Android is expected to send the subnet into the tunnel. Record what happened; the help text must match it.
- [ ] **Step 5 (optional):** The Linux desktop app with an installed shoesd ≥ 0.9.3, run 1 on SSTP. Expected: the router UI loads, unless this workstation's own LAN is the same subnet, in which case its connected route wins (documented behaviour).
- [x] **Step 6:** Clean up: shred the scratch links, delete the imported test servers if the user wants, and report the table filled in.

**Result, 2026-11-03** (Android emulator, release build `fd992e3`, a Keenetic Hopper SE; the second device was dropped in favour of the router alone, with run 2 inverted: a *different* single address of the subnet as `/32`, so the router must be refused again):

| Run | SSTP | OpenConnect (pinned) |
| --- | --- | --- |
| VPN off | router subnet does not answer at all | (same) |
| 0, off | `ERR_CONNECTION_REFUSED` at once | `ERR_CONNECTION_REFUSED` |
| 1, the router's /24 | Keenetic login page loads; log `home network …/24 through the tunnel` | Keenetic page loads |
| 2, another address as /32 | `ERR_CONNECTION_REFUSED`; Internet still loads | `ERR_CONNECTION_REFUSED` |

Every run was set through the form (switch on filled the default, the field was edited, the saved server reopened with the value). The form at font scale 1.15 lays out cleanly. Step 4 was not observable: this workstation's LAN uses another subnet. Step 5 was not run.

Not verifiable here, to say at hand-off: iOS in Xcode, a physical phone, and an Android device on a Wi-Fi network that uses the home subnet.
