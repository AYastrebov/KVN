# Desktop IPv6 Implementation Plan (KVN side)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Carry IPv6 through the desktop tunnel where the daemon says it can, and keep dropping it exactly as today where it cannot — chosen per session from `HelloReply.capabilities`, never assumed.

**Architecture:** One new capability string, `ipv6`, read from the cached `Hello` through a new `DesktopEngine.capabilities()`. `DesktopVpnController` passes it to `ShoesConfigGenerator.generate(carryIpv6 = …)`, which emits either today's block shape or a carry shape whose allow rule is the four `/1` halves with no `/0` and no `::/0 block`. The daemon side — ULA on the device, interface routes instead of rejects, the capability itself — is the shoes repo's work, briefed in `docs/shoes-agent-prompt-ipv6-desktop.md`; Tasks 1–5 here need none of it to land and are verifiable against today's daemon.

**Tech Stack:** Kotlin Multiplatform (`shared`, iOS targets included), Kotlin/JVM 17 (`desktopApp`), grpc-kotlin, kotlin.test.

**Spec:** `docs/superpowers/specs/2026-10-24-desktop-ipv6-design.md`

## Global Constraints

- `shared` is common code: every change there compiles for iOS (`:shared:allTests`). Backtick test names without commas.
- Never a `/0` mask in a generated config, in either shape. `AGENTS.md` carries the rule; Task 1 rewords it rather than weakening it.
- No OS-name branch: the shape is a capability. `selectEngine` stays the only one.
- Versions in the catalog only; the shoes pin moves in Task 6, with the AAR and iOS pins together, as `docs/build.md` says.
- Gate on a JDK 17 `JAVA_HOME`; never `ktlintFormat` (it rewrites untouched files); fix style by hand.
- Nothing here changes Android's config shape: `KVNVpnService` passes `carryIpv6 = false` until the roadmap's device verification, in a change of its own.

---

### Task 1: The carry shape in `ShoesConfigGenerator`

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/github/kvn/engine/ShoesConfigGenerator.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/ShoesConfigGeneratorTest.kt`
- Modify: `AGENTS.md` (the allow-rule bullet), `docs/shoes-engine.md` (the `/0` mask bullet)

**Interfaces:**
- Produces: `fun generate(config: ServerConfig, tunFd: Int, dns: DnsChoice = DnsChoice.Default, carryIpv6: Boolean = false): String`. The VLESS convenience overload keeps its signature and passes `false`.

- [ ] **Step 1: Failing tests.** With `carryIpv6 = true`: the allow rule's masks are exactly `0.0.0.0/1`, `128.0.0.0/1`, `::/1`, `8000::/1`; no `::/0` anywhere; no `0.0.0.0/0`; the private block contains `fe80::/10` and `ff00::/8` in addition to today's seven. With `false`: output byte-identical to today's snapshot (the existing snapshot test, unchanged). A new snapshot for the carry shape of the TLS config.

- [ ] **Step 2: Implement.** `IPV4_HALVES` gains a sibling `IPV6_HALVES = listOf("::/1", "8000::/1")`; `PRIVATE_CIDRS` gains the two link-local/multicast ranges **only in carry mode** (today's shape stays identical). In carry mode `appendMaskRule(IPV4_HALVES + IPV6_HALVES, "allow")` and no trailing `::/0` block; in block mode exactly today's sequence. Update the comment block: the `/0` rule still holds — it is why both shapes spell the halves out.

- [ ] **Step 3: Docs.** `AGENTS.md`: "The allow rule is spelled as `/1` halves — `0.0.0.0/1` + `128.0.0.0/1`, plus `::/1` + `8000::/1` where IPv6 is carried — never a `/0`; where IPv6 is dropped, the `::/0` block comes last." `docs/shoes-engine.md`: the same, in the `/0` mask bullet.

- [ ] **Step 4: Verify** `./gradlew :shared:allTests`. Commit: `feat(engine): a carry-IPv6 shape for the generated config, chosen by the caller`.

---

### Task 2: `DesktopEngine.capabilities()`

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngine.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngineTest.kt`, `SimulatedEngineTest.kt`

**Interfaces:**
- Produces: `suspend fun capabilities(): Set<String>` on `DesktopEngine`, default `emptySet()`; `const val CAPABILITY_IPV6 = "ipv6"` in `desktopApp/.../vpn/Capabilities.kt`.

- [ ] **Step 1: Failing tests.** `ShoesDaemonEngine.capabilities()` returns the `Hello` reply's list as a set and calls `Hello` once for two calls (cached); after a failed `Hello` it returns an empty set and the next call tries again (a daemon that was briefly unreachable must not be remembered as capability-less). `SimulatedEngine(capabilities = setOf(CAPABILITY_IPV6))` reports what it was given.

- [ ] **Step 2: Implement.** The engine's existing `handshake()` already fetches `Hello` before every `Start`; `capabilities()` shares a small cache with it (`@Volatile var hello: HelloReply?`), so a `Start` does not re-pay for what `capabilities()` just fetched. The protocol-version check stays where it is.

- [ ] **Step 3: Verify** `./gradlew :desktopApp:test`. Commit: `feat(desktop): DesktopEngine.capabilities(), served from the cached Hello`.

---

### Task 3: The controller chooses the shape

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`

- [ ] **Step 1: Failing tests.** With an engine reporting `ipv6`: the written `config.yaml` is the carry shape and a `DnsChoice.Custom` with a v6 address is **accepted**. Without it: the block shape, and the v6 resolver is refused with today's sentence. The engine log records which shape was chosen (`ipv6: carried` / `ipv6: dropped by the daemon's routes`).

- [ ] **Step 2: Implement.** `start()` becomes: resolve capabilities (suspend, so the refusal check and `prepare()` move inside the launched coroutine, before the lock, where `resolveHostForDesktop` already runs); pass `carryIpv6` to `prepare()`. The generation guard and the lock discipline are unchanged — read the interleaving analysis in the KDoc before moving lines.

- [ ] **Step 3: Verify** `./gradlew :desktopApp:test`. Commit: `feat(desktop): carry IPv6 when the daemon says it can`.

---

### Task 4: The live test learns both shapes

**Files:**
- Modify: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/live/LiveTunnelTest.kt`

- [ ] **Step 1: Implement.** After Connected, read the capability from the engine. **Carrying:** `ip -6 route show` has `::/1 dev <tun>` and `8000::/1 dev <tun>` and no `unreachable` halves; the device has an address in `fd00:6b76:6e00::/64`; the exit address over v6 (`https://api6.ipify.org`, with `java.net.http` forced to v6 by resolving the host and connecting to its AAAA literal) differs from the one before start; the v4 exit still changes as today. **Dropping:** today's assertions, unchanged. After stop, both tables byte-identical in both cases. The snapshot already strips `expires`.

- [ ] **Step 2: Verify against today's daemon** (`KVN_LIVE_LINK_FILE=…`): the dropping branch passes. Commit: `test(desktop): the live tunnel asserts IPv6 either carried or dropped`.

---

### Task 5: Docs and roadmap

**Files:**
- Modify: `docs/architecture/desktop.md` (an "IPv6" section: capability, shapes, what stays v4, crash behaviour)
- Modify: `docs/known-issues-ipv6-leak.md` ("The other platforms" → desktop carries where the daemon can)
- Modify: `ROADMAP.md` (Priorities and the desktop checklist; "Then" loses the v6 follow-up)

- [ ] **Step 1: Write them.** Commit: `docs(desktop): IPv6 through the tunnel`.

---

### Task 6: Bump shoes once the daemon ships `ipv6`

Blocked on the shoes repo delivering the brief as a release.

**Files:**
- Modify: `gradle/libs.versions.toml`, `iosApp/iosApp.xcodeproj/project.pbxproj`, `iosApp/iosApp.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved` (the three pins move together — `docs/build.md`)
- Check: `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto` against the tag (no field change is expected; `capabilities` is already a repeated string)

- [ ] **Step 1: Bump, re-run `downloadShoesDaemon`, confirm `shoesd --version`.** `sudo /usr/local/libexec/shoesd uninstall && sudo ./desktopApp/daemon/linux/shoesd install` on this host.
- [ ] **Step 2: Verify** `:shared:allTests :sharedUI:build :desktopApp:test` and the gate. Commit: `build: shoes <version>, whose daemon carries IPv6`.

---

### Task 7: Live run

Recorded in `docs/superpowers/plans/notes/2026-10-24-desktop-ipv6-live-run.md`.

- [ ] `Hello` lists `ipv6`; the engine log says `ipv6: carried`; `config.yaml` has the four halves and no `::/0`.
- [ ] `ip -6 route show`: the two halves on the device, no rejects; `ip -6 addr show dev shoesd` has the ULA; `resolvectl` unchanged from today's shape.
- [ ] `curl -6 https://api6.ipify.org` → the VPS's address (`2a0f:f01:210:f1::` prefix); `curl -4 https://api.ipify.org` → the VPS's v4; both home addresses again after stop. Time a `curl -6` to a site with v6 and compare with the tunnel down — this is risk 2 measured.
- [ ] Docker and Tailscale routes untouched (`ip -6 route get` to a tailnet address resolves to `tailscale0`).
- [ ] `kill -9` the daemon: no v6 route survives (they went with the device); the v4 exclusion route is the only survivor and the restart undoes it.
- [x] A WireGuard or AmneziaWG server with a v6 interface address inside (`webdock`'s `amneziawg-31` has `fd0a:d0e::/64` + NAT66): `curl -6` exits through it. *Done 2026-10-24, AmneziaWG 3.1, after fixing the hostname-endpoint defect it found — see the notes.* One without: `ServerConfig.supportsIpv6()` keeps it on the dropping shape (unit-tested, not run live).
- [ ] macOS and Windows: not available here; the brief's own tests cover the arms.

---

## After the plan

- A v6 proxy address: the daemon reads a v6 default gateway and `exclude` accepts v6; the desktop resolver then needs no preference.
- Windows carrying v6, once the wintun address path exists in shoes.
- Android passes `carryIpv6 = true` after its v6 fix is observed on a device — one line in `KVNVpnService`, and the flag is then true everywhere it matters and can be removed.
- A per-server "carry IPv6" setting, only if risk 2 turns out user-visible.
