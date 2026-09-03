# Desktop UI Harness Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Bring `desktopApp` back into the build so the shared Compose UI runs in a JVM window against a simulated tunnel, with the non-engine half of a real desktop integration (config files, log file, state mapping) built for real behind a `DesktopEngine` seam.

**Architecture:** `shared` and `sharedUI` gain a `jvm("desktop")` target holding only the five platform actuals. `desktopApp` owns `DesktopPaths` (the desktop analogue of the iOS App Group directory), the `DesktopEngine` interface with its `SimulatedEngine`, `DesktopVpnController` (real share-link → YAML → files pipeline, engine events → `VpnState`) and `DesktopDiagnosticsLog` over the shared `LogFileStore`. This mirrors Android, where the engine integration lives in `androidApp`.

**Tech Stack:** Kotlin 2.4.10, Compose Multiplatform 1.12.0 (desktop/Skiko), kotlinx-coroutines 1.11.0 (+ `-swing`, `-test`), kotlinx-io 0.9.1, KSafe 3.1.0 (JVM variant), Ktor OkHttp engine, Compose Hot Reload 1.2.0, ktlint + detekt gate.

**Spec:** `docs/superpowers/specs/2026-09-03-desktop-ui-harness-design.md`

## Global Constraints

- JVM target Java 17 everywhere (`jvmToolchain(17)` already set in `shared`).
- No real tunnel, no routes/DNS configuration, no privilege elevation, no packaging changes beyond what compiles.
- Never open a local proxy listener (project security rule); nothing in this plan touches the network except the existing latency probe.
- The generated YAML keeps `device_fd: 0`; a `TunDevice` parameter on `ShoesConfigGenerator` is out of scope.
- Desktop file names match the iOS App Group channel table: `config.yaml`, `dns-servers.txt`, `shoes.log` (+ `shoes.log.1` from `LogFileStore`).
- Static analysis: every commit passes the pre-commit hook (`./gradlew ktlintCheck detekt`). Never `--no-verify`. `MagicNumber` is active in main sources, so durations and rates are named constants. `MaxLineLength` is 120. `ReturnCount` max 2.
- Commit trailers on every commit:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JKM3NQ2pfPhmz8ppBSW8xg
  ```
- Baselines under `<module>/config/baselines/` are only regenerated via `./gradlew regenerateAnalysisBaselines` in a deliberate commit; new code must be clean rather than absorbed. If editing a baselined file (e.g. `IosVpnController.kt`) reddens the ktlint gate, compare per-rule counts against the baseline before assuming new debt (see `CLAUDE.md` "Static analysis gate").

---

## File structure

| Path | Responsibility |
|---|---|
| `settings.gradle.kts` | include `:desktopApp` |
| `shared/build.gradle.kts` | `jvm("desktop")` target |
| `sharedUI/build.gradle.kts` | `jvm("desktop")` target, `desktopMain` deps, narrowed Compose-test exclusion |
| `sharedUI/src/desktopMain/kotlin/com/github/kvn/platform/AppInfo.desktop.kt` | version + platform name actuals |
| `sharedUI/src/desktopMain/kotlin/com/github/kvn/qr/QrScanner.desktop.kt` | `null` scanner |
| `sharedUI/src/desktopMain/kotlin/com/github/kvn/clipboard/ClipboardText.desktop.kt` | AWT clipboard actuals |
| `shared/src/commonMain/kotlin/com/github/kvn/engine/PortHopping.kt` | `requirePortHoppingHasLiteralIp` (moved from iOS, made public) |
| `shared/src/commonTest/kotlin/com/github/kvn/engine/PortHoppingTest.kt` | its tests |
| `desktopApp/build.gradle.kts` | fixed `mainClass`, `compose.desktop.currentOs`, test deps, no bundled binary |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopPaths.kt` | per-OS config dir + file paths |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt` | `DesktopEngine`, `EngineEvent` |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt` | scripted engine |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt` | `VpnController` over a `DesktopEngine` |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/EngineLog.kt` | append-a-line helper over `LogFileStore` |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/diagnostics/DesktopDiagnosticsLog.kt` | `DiagnosticsLog` over `LogFileStore` |
| `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt` | window + wiring |
| `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/...` | tests for the four classes above |
| `CLAUDE.md` | desktop rows and build-command note |

---

### Task 1: JVM targets and the five platform actuals

**Files:**
- Modify: `settings.gradle.kts` (last line)
- Modify: `shared/build.gradle.kts:16`
- Modify: `sharedUI/build.gradle.kts` (targets block and `sourceSets`)
- Create: `sharedUI/src/desktopMain/kotlin/com/github/kvn/platform/AppInfo.desktop.kt`
- Create: `sharedUI/src/desktopMain/kotlin/com/github/kvn/qr/QrScanner.desktop.kt`
- Create: `sharedUI/src/desktopMain/kotlin/com/github/kvn/clipboard/ClipboardText.desktop.kt`
- Modify: `desktopApp/build.gradle.kts`
- Delete: `desktopApp/resources/shoes` (untracked, gitignored — a plain `rm`)

**Interfaces:**
- Consumes: `expect fun appVersionName(): String`, `expect fun platformName(): String` (`sharedUI/.../platform/AppInfo.kt`), `expect fun rememberQrScanner(): QrScanner?`, `internal expect suspend fun Clipboard.readPlainText(): String?` / `writePlainText(text: String)`, `const val UNKNOWN_VERSION = "unknown"`.
- Produces: a compiling `sharedUI` desktop target that `desktopApp` depends on; `:sharedUI:desktopTest` running the existing common tests on the JVM.

- [ ] **Step 1: Include the module and the targets**

`settings.gradle.kts` — replace the commented line:
```kotlin
include(":desktopApp")
```

`shared/build.gradle.kts` — replace the commented line inside `kotlin { }`:
```kotlin
    jvm("desktop")
```

`sharedUI/build.gradle.kts` — after `iosSimulatorArm64()` add:
```kotlin
    jvm("desktop")
```
and inside `sourceSets { }` after `iosMain.dependencies { ... }` add:
```kotlin
        val desktopMain by getting {
            dependencies {
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.ktor.client.okhttp)
            }
        }
```

- [ ] **Step 2: Fix the desktop app build script**

Replace `desktopApp/build.gradle.kts` wholesale:
```kotlin
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.composeHotReload)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUI"))
    implementation(compose.desktop.currentOs)
    implementation(libs.kermit)
    implementation(libs.ksafe)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.io.core)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

compose.desktop {
    application {
        mainClass = "com.github.kvn.desktopApp.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "KVN"
            packageVersion = "1.0.0"

            linux {
                iconFile.set(project.file("appIcons/LinuxIcon.png"))
            }
            windows {
                iconFile.set(project.file("appIcons/WindowsIcon.ico"))
            }
            macOS {
                iconFile.set(project.file("appIcons/MacosIcon.icns"))
                bundleID = "com.github.kvn.desktopApp"
            }
            // Nothing is bundled: there is no desktop engine yet. When one
            // lands, `appResourcesRootDir` is how the binary rides along.
        }
    }
}
```

Then `rm desktopApp/resources/shoes` (12 MB of shoes 0.2.8; gitignored, never tracked). Leave the `.gitignore` lines alone.

- [ ] **Step 3: Write the actuals**

`sharedUI/src/desktopMain/kotlin/com/github/kvn/platform/AppInfo.desktop.kt`:
```kotlin
package com.github.kvn.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * `Implementation-Version` from the jar manifest when the app is packaged;
 * a plain `:desktopApp:run` has no manifest and reports [UNKNOWN_VERSION].
 */
@Composable
actual fun appVersionName(): String =
    remember { AppInfoMarker::class.java.getPackage()?.implementationVersion ?: UNKNOWN_VERSION }

@Composable
actual fun platformName(): String =
    remember { "${System.getProperty("os.name")} ${System.getProperty("os.version")}" }

/** Anchors the package whose manifest version [appVersionName] reads. */
private object AppInfoMarker
```

`sharedUI/src/desktopMain/kotlin/com/github/kvn/qr/QrScanner.desktop.kt`:
```kotlin
package com.github.kvn.qr

import androidx.compose.runtime.Composable

/** No camera scanner on desktop; the UI hides the affordance for `null`. */
@Composable
actual fun rememberQrScanner(): QrScanner? = null
```

`sharedUI/src/desktopMain/kotlin/com/github/kvn/clipboard/ClipboardText.desktop.kt`:
```kotlin
package com.github.kvn.clipboard

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.asAwtTransferable
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

@OptIn(ExperimentalComposeUiApi::class)
internal actual suspend fun Clipboard.readPlainText(): String? {
    val transferable = getClipEntry()?.asAwtTransferable ?: return null
    if (!transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return null
    return transferable.getTransferData(DataFlavor.stringFlavor) as? String
}

internal actual suspend fun Clipboard.writePlainText(text: String) {
    setClipEntry(ClipEntry(StringSelection(text)))
}
```

(`asAwtTransferable` is an extension in `androidx.compose.ui.platform` on the desktop artifact; `ClipEntry`'s desktop constructor takes the native `Transferable` as `Any`. If the `@OptIn` annotation turns out unnecessary the compiler warns; remove it then.)

- [ ] **Step 4: Compile and run the common tests on the JVM**

Run: `./gradlew :shared:desktopTest :sharedUI:compileKotlinDesktop :desktopApp:compileKotlin`
Expected: `:shared:desktopTest` passes (the shared engine tests now run on the JVM too); `:sharedUI:compileKotlinDesktop` succeeds; `:desktopApp:compileKotlin` **fails** on `App()` missing arguments — expected, `Main.kt` is rewired in Task 8. If it fails for any other reason, fix that first.

Run: `./gradlew :sharedUI:desktopTest`
Expected: the existing `VpnViewModelTest` etc. pass. `ComposeTest` and `FormSectionTest` are still excluded by the `tasks.withType<Test>` filter (Task 2 narrows it).

- [ ] **Step 5: Lint**

Run: `./gradlew :shared:ktlintCheck :shared:detekt :sharedUI:ktlintCheck :sharedUI:detekt :desktopApp:ktlintCheck :desktopApp:detekt`
Expected: BUILD SUCCESSFUL. If `:desktopApp` complains that `config/baselines/ktlint-baseline.xml` is missing, that is a plugin quirk for a module with no baseline yet: create `desktopApp/config/baselines/ktlint-baseline.xml` with an empty `<baseline version="1.0"></baseline>` element and re-run.

- [ ] **Step 6: Commit**

```bash
git add settings.gradle.kts shared/build.gradle.kts sharedUI/build.gradle.kts sharedUI/src/desktopMain desktopApp/build.gradle.kts desktopApp/config
git commit -m "build(desktop): jvm targets for shared and sharedUI, desktop platform actuals"
```

---

### Task 2: Run the Compose UI tests on the desktop target

**Files:**
- Modify: `sharedUI/build.gradle.kts` (the `tasks.withType<Test>().configureEach { filter { ... } }` block near the bottom)

**Interfaces:**
- Consumes: the `desktopTest` task from Task 1.
- Produces: `ComposeTest` and `FormSectionTest` running under Skiko on `:sharedUI:desktopTest`.

- [ ] **Step 1: Confirm the tests are currently skipped on desktop**

Run: `./gradlew :sharedUI:desktopTest --tests 'com.github.kvn.ComposeTest'`
Expected: fails with "No tests found for given includes" (the exclusion filter wins).

- [ ] **Step 2: Narrow the exclusion to the Android host test task**

Replace the block and its comment:
```kotlin
// Compose UI tests need a real renderer — skiko on the iOS/desktop targets, or
// Robolectric on Android. They can't run on the bare Android host JVM: Compose
// Multiplatform 1.11's RobolectricIdlingStrategy dereferences the (null)
// android.os.Build.FINGERPRINT and NPEs. Only the Android host-test task is
// filtered; `desktopTest` runs them for real under Skiko, and so does the
// Kotlin/Native iosSimulatorArm64Test task.
tasks
    .withType<Test>()
    .matching { it.name.contains("Android", ignoreCase = true) }
    .configureEach {
        filter {
            excludeTestsMatching("com.github.kvn.ComposeTest")
            excludeTestsMatching("com.github.kvn.component.FormSectionTest")
        }
    }
```

- [ ] **Step 3: Run them on desktop and confirm Android is still filtered**

Run: `./gradlew :sharedUI:desktopTest`
Expected: PASS, and the report at `sharedUI/build/reports/tests/desktopTest/index.html` lists `ComposeTest` and `FormSectionTest`.

Run: `./gradlew :sharedUI:testAndroidHostTest`
Expected: PASS with neither class present (if the task name differs, `./gradlew :sharedUI:tasks --all | grep -i hosttest` names it).

- [ ] **Step 4: Commit**

```bash
git add sharedUI/build.gradle.kts
git commit -m "test(sharedUI): run the Compose UI tests on desktopTest under Skiko"
```

---

### Task 3: Lift the port-hopping guard into `shared`

The desktop controller needs the same check as iOS: shoes refuses Hysteria2 port hopping with a hostname, and neither iOS nor desktop resolves up front. Today the guard is a private function in `IosVpnController.kt` with an iOS-specific message.

**Files:**
- Create: `shared/src/commonMain/kotlin/com/github/kvn/engine/PortHopping.kt`
- Create: `shared/src/commonTest/kotlin/com/github/kvn/engine/PortHoppingTest.kt`
- Modify: `sharedUI/src/iosMain/kotlin/com/github/kvn/vpn/IosVpnController.kt:160-187` (delete the private function and its KDoc; add the import)

**Interfaces:**
- Consumes: `Hysteria2Config.portHopping: String?`, `isIpLiteral(host: String): Boolean`, `parseShareLink(link: String): ServerConfig` (all in `shared`).
- Produces: `fun requirePortHoppingHasLiteralIp(config: ServerConfig)` in `com.github.kvn.engine`, throwing `IllegalArgumentException`.

- [ ] **Step 1: Write the failing tests**

`shared/src/commonTest/kotlin/com/github/kvn/engine/PortHoppingTest.kt`:
```kotlin
package com.github.kvn.engine

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortHoppingTest {
    @Test
    fun hostnameWithPortHoppingIsRefused() {
        val config = parseShareLink("hysteria2://pw@example.com:20000-50000/?sni=example.com")
        val error = assertFailsWith<IllegalArgumentException> { requirePortHoppingHasLiteralIp(config) }
        assertTrue("example.com" in error.message.orEmpty(), error.message)
    }

    @Test
    fun literalIpWithPortHoppingPasses() {
        val config = parseShareLink("hysteria2://pw@203.0.113.7:20000-50000/?sni=example.com")
        requirePortHoppingHasLiteralIp(config)
    }

    @Test
    fun hostnameWithoutPortHoppingPasses() {
        val config = parseShareLink("hysteria2://pw@example.com:443/?sni=example.com")
        requirePortHoppingHasLiteralIp(config)
    }

    @Test
    fun otherProtocolsAreIgnored() {
        val config = parseShareLink("vless://00000000-0000-0000-0000-000000000000@example.com:443?security=tls&sni=example.com")
        requirePortHoppingHasLiteralIp(config)
    }
}
```
If `parseShareLink` needs different query parameters to accept those links, look at `shared/src/commonTest/.../ShareLinkParserTest.kt` for a link shape it already accepts and adapt; the shape of the assertions stays.

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :shared:desktopTest --tests 'com.github.kvn.engine.PortHoppingTest'`
Expected: compilation FAILS — `requirePortHoppingHasLiteralIp` unresolved.

- [ ] **Step 3: Implement**

`shared/src/commonMain/kotlin/com/github/kvn/engine/PortHopping.kt`:
```kotlin
package com.github.kvn.engine

/**
 * Refuses a Hysteria2 config that combines port hopping with a hostname.
 *
 * shoes refuses that combination at config load — the peer address is fixed
 * for the connection's life, so a hostname has nowhere to re-resolve to.
 * Android never hits it because KVNVpnService resolves before generating the
 * config; iOS and desktop pass the share link's host through unchanged, so
 * the refusal would otherwise reach the user as a tunnel that failed to
 * start with the reason buried in the engine's error file.
 *
 * Raising it here names the cause at the point the user pressed Connect. The
 * real fix is to resolve on those paths too, the way Android does.
 */
fun requirePortHoppingHasLiteralIp(config: ServerConfig) {
    val hopping = (config as? Hysteria2Config)?.portHopping ?: return
    require(isIpLiteral(config.host)) {
        "Port hopping ($hopping) needs a literal IP, but this server is configured as " +
            "\"${config.host}\". This client does not resolve it first — use the server's IP address."
    }
}
```

In `IosVpnController.kt`: delete the private `requirePortHoppingHasLiteralIp` and its KDoc block, add `import com.github.kvn.engine.requirePortHoppingHasLiteralIp`, and drop the now-unused `Hysteria2Config` and `isIpLiteral` imports if nothing else in the file uses them.

- [ ] **Step 4: Run tests and the iOS compile**

Run: `./gradlew :shared:desktopTest --tests 'com.github.kvn.engine.PortHoppingTest' :sharedUI:compileKotlinIosSimulatorArm64`
Expected: PASS and the iOS compile succeeds.

- [ ] **Step 5: Lint and commit**

Run: `./gradlew :shared:ktlintCheck :shared:detekt :sharedUI:ktlintCheck :sharedUI:detekt`
Expected: BUILD SUCCESSFUL. `IosVpnController.kt` is baselined by line; if ktlint reddens on lines *below* the deletion with rules that were already in `sharedUI/config/baselines/ktlint-baseline.xml`, that is the line-anchor drift described in `CLAUDE.md` — compare counts per rule, and if none rose, run `./gradlew :sharedUI:ktlintGenerateBaseline` and include the baseline in this commit with a note in the message.

```bash
git add shared/src/commonMain/kotlin/com/github/kvn/engine/PortHopping.kt shared/src/commonTest/kotlin/com/github/kvn/engine/PortHoppingTest.kt sharedUI/src/iosMain/kotlin/com/github/kvn/vpn/IosVpnController.kt
git commit -m "refactor(engine): share the port-hopping literal-IP guard with desktop"
```

---

### Task 4: `DesktopPaths`

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopPaths.kt`
- Create: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopPathsTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  class DesktopPaths(val root: Path) {
      val configYaml: Path   // root/config.yaml
      val dnsServers: Path   // root/dns-servers.txt
      val logDir: Path       // root
      fun ensureExists(): DesktopPaths
      companion object {
          fun forCurrentUser(): DesktopPaths
          fun resolveRoot(osName: String, home: String, env: (String) -> String?): Path
      }
  }
  ```

- [ ] **Step 1: Write the failing tests**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopPathsTest.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopPathsTest {
    private val noEnv: (String) -> String? = { null }

    @Test
    fun macOsUsesApplicationSupport() {
        val root = DesktopPaths.resolveRoot("Mac OS X", "/Users/me", noEnv)
        assertEquals(Path("/Users/me/Library/Application Support/KVN"), root)
    }

    @Test
    fun windowsUsesAppData() {
        val root = DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me") { if (it == "APPDATA") "C:\\Users\\me\\AppData\\Roaming" else null }
        assertEquals(Path("C:\\Users\\me\\AppData\\Roaming", "KVN"), root)
    }

    @Test
    fun windowsWithoutAppDataFallsBackToHome() {
        val root = DesktopPaths.resolveRoot("Windows 11", "C:\\Users\\me", noEnv)
        assertEquals(Path("C:\\Users\\me", "KVN"), root)
    }

    @Test
    fun linuxHonoursXdgConfigHome() {
        val root = DesktopPaths.resolveRoot("Linux", "/home/me") { if (it == "XDG_CONFIG_HOME") "/home/me/.cfg" else null }
        assertEquals(Path("/home/me/.cfg", "kvn"), root)
    }

    @Test
    fun linuxDefaultsToDotConfig() {
        val root = DesktopPaths.resolveRoot("Linux", "/home/me", noEnv)
        assertEquals(Path("/home/me/.config/kvn"), root)
    }

    @Test
    fun fileNamesMatchTheIosAppGroupChannel() {
        val paths = DesktopPaths(Path("/tmp/x"))
        assertEquals("config.yaml", paths.configYaml.name)
        assertEquals("dns-servers.txt", paths.dnsServers.name)
        assertEquals(paths.root, paths.logDir)
    }

    @Test
    fun ensureExistsCreatesTheDirectory() {
        val root = Path(SystemTemporaryDirectory, "kvn-paths-${Random.nextInt()}")
        DesktopPaths(root).ensureExists()
        assertTrue(SystemFileSystem.metadataOrNull(root)?.isDirectory == true)
        SystemFileSystem.delete(root)
    }
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.DesktopPathsTest'`
Expected: compilation FAILS — `DesktopPaths` unresolved. (`Main.kt` still fails to compile from Task 1; if that blocks the test compile, temporarily make `Main.kt`'s body `fun main() = Unit` in this task and note it — Task 8 rewrites the file anyway.)

- [ ] **Step 3: Implement**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopPaths.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * The desktop analogue of the iOS App Group container: one per-user
 * directory holding the files the app writes for the engine and the engine
 * writes for the app. File names match the iOS channel table so the two
 * integrations read alike.
 */
class DesktopPaths(
    val root: Path,
) {
    val configYaml: Path get() = Path(root, CONFIG_YAML)
    val dnsServers: Path get() = Path(root, DNS_SERVERS)
    val logDir: Path get() = root

    fun ensureExists(): DesktopPaths {
        SystemFileSystem.createDirectories(root, mustCreate = false)
        return this
    }

    companion object {
        const val CONFIG_YAML = "config.yaml"
        const val DNS_SERVERS = "dns-servers.txt"

        fun forCurrentUser(): DesktopPaths =
            DesktopPaths(
                resolveRoot(
                    osName = System.getProperty("os.name").orEmpty(),
                    home = System.getProperty("user.home").orEmpty(),
                    env = System::getenv,
                ),
            )

        /** Pure so the per-OS rule is testable without faking the JVM. */
        fun resolveRoot(
            osName: String,
            home: String,
            env: (String) -> String?,
        ): Path =
            when {
                osName.startsWith("Mac") -> Path(home, "Library", "Application Support", "KVN")
                osName.startsWith("Windows") -> Path(env("APPDATA") ?: home, "KVN")
                else -> env("XDG_CONFIG_HOME")?.let { Path(it, "kvn") } ?: Path(home, ".config", "kvn")
            }
    }
}
```

- [ ] **Step 4: Run tests**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.DesktopPathsTest'`
Expected: PASS (7 tests).

- [ ] **Step 5: Lint and commit**

Run: `./gradlew :desktopApp:ktlintCheck :desktopApp:detekt`

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopPaths.kt desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopPathsTest.kt
git commit -m "feat(desktop): per-user config directory mirroring the iOS App Group"
```

---

### Task 5: `DesktopEngine`, `EngineEvent`, `SimulatedEngine`

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt`
- Create: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngineTest.kt`

**Interfaces:**
- Consumes: `DesktopPaths` (Task 4).
- Produces:
  ```kotlin
  interface DesktopEngine {
      val events: Flow<EngineEvent>
      suspend fun start(paths: DesktopPaths)
      suspend fun stop()
  }
  sealed interface EngineEvent {
      data object Running : EngineEvent
      data class Traffic(val uploadBytes: Long, val downloadBytes: Long) : EngineEvent
      data class Died(val reason: String?) : EngineEvent
  }
  class SimulatedEngine(scope: CoroutineScope, connectDelay: Duration = 1500.milliseconds, tick: Duration = 1.seconds, random: Random = Random.Default) : DesktopEngine
  ```

- [ ] **Step 1: Write the failing tests**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngineTest.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SimulatedEngineTest {
    private val paths = DesktopPaths(Path("/tmp/unused"))

    @Test
    fun emitsRunningAfterTheConnectDelayThenTraffic() =
        runTest {
            val engine = SimulatedEngine(backgroundScope, connectDelay = 1500.milliseconds, tick = 1.seconds)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.collect { seen += it } }
            engine.start(paths)
            advanceTimeBy(1499)
            runCurrent()
            assertTrue(seen.isEmpty(), "nothing before the delay: $seen")
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf<EngineEvent>(EngineEvent.Running), seen)
            advanceTimeBy(3000)
            runCurrent()
            assertEquals(4, seen.size, "$seen")
            val traffic = seen.drop(1).map { assertIs<EngineEvent.Traffic>(it) }
            assertTrue(traffic.zipWithNext().all { (a, b) -> b.downloadBytes > a.downloadBytes && b.uploadBytes > a.uploadBytes })
            engine.stop()
        }

    @Test
    fun stopEndsTheScriptAndNeverReportsDeath() =
        runTest {
            val engine = SimulatedEngine(backgroundScope, connectDelay = 100.milliseconds, tick = 1.seconds)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.collect { seen += it } }
            engine.start(paths)
            advanceTimeBy(2500)
            runCurrent()
            val before = seen.size
            engine.stop()
            advanceTimeBy(5000)
            runCurrent()
            assertEquals(before, seen.size)
            assertTrue(seen.none { it is EngineEvent.Died })
        }

    @Test
    fun stopIsIdempotentAndStartRestartsTheScript() =
        runTest {
            val engine = SimulatedEngine(backgroundScope, connectDelay = 100.milliseconds, tick = 1.seconds)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.collect { seen += it } }
            engine.stop()
            engine.stop()
            engine.start(paths)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(1, seen.count { it is EngineEvent.Running })
            engine.stop()
            engine.start(paths)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(2, seen.count { it is EngineEvent.Running })
        }
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.SimulatedEngineTest'`
Expected: compilation FAILS — `DesktopEngine`, `EngineEvent`, `SimulatedEngine` unresolved.

- [ ] **Step 3: Implement the interface**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import kotlinx.coroutines.flow.Flow

/**
 * What the desktop controller needs from an engine, and nothing else.
 *
 * A shoes subprocess (Linux, Windows) reports readiness by a log line and
 * death by its exit code; a macOS Network Extension by `NEVPNStatus` and an
 * error file. Both reduce to the three [EngineEvent]s, so this is the seam a
 * real engine lands behind. [SimulatedEngine] is the only implementation
 * today.
 */
interface DesktopEngine {
    /** Hot; emits until [stop] or an unrequested exit. */
    val events: Flow<EngineEvent>

    /**
     * Starts the engine on the files at [paths] and returns once the request
     * is accepted — not once the tunnel is up. [EngineEvent.Running] says that.
     */
    suspend fun start(paths: DesktopPaths)

    /** Stops the engine. Idempotent; returns once it is down. */
    suspend fun stop()
}

sealed interface EngineEvent {
    /**
     * The tunnel is up. Exists because shoes' control API has no Starting
     * state and a GUI that shows Connected at `start()` is lying.
     */
    data object Running : EngineEvent

    /** Cumulative counters since [Running]. */
    data class Traffic(
        val uploadBytes: Long,
        val downloadBytes: Long,
    ) : EngineEvent

    /** Ended without [DesktopEngine.stop]; [reason] is the engine's message, or null. */
    data class Died(
        val reason: String?,
    ) : EngineEvent
}
```

- [ ] **Step 4: Implement the simulation**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A scripted engine for UI work: [EngineEvent.Running] after [connectDelay],
 * then [EngineEvent.Traffic] every [tick] with counters advanced by a
 * jittered rate. Never dies; nothing forces it to.
 *
 * Runs on the caller's [scope] so the test dispatcher's virtual clock drives
 * it; the app hands it a Default-dispatcher scope.
 */
class SimulatedEngine(
    private val scope: CoroutineScope,
    private val connectDelay: Duration = DEFAULT_CONNECT_DELAY,
    private val tick: Duration = DEFAULT_TICK,
    private val random: Random = Random.Default,
) : DesktopEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    private var script: Job? = null

    override suspend fun start(paths: DesktopPaths) {
        script?.cancel()
        script =
            scope.launch {
                delay(connectDelay)
                _events.emit(EngineEvent.Running)
                var up = 0L
                var down = 0L
                while (true) {
                    delay(tick)
                    val perSecond = random.nextLong(MIN_DOWN_BYTES_PER_SECOND, MAX_DOWN_BYTES_PER_SECOND)
                    down += perSecond * tick.inWholeMilliseconds / MILLIS_PER_SECOND
                    up += perSecond / UPLOAD_DIVISOR * tick.inWholeMilliseconds / MILLIS_PER_SECOND
                    _events.emit(EngineEvent.Traffic(uploadBytes = up, downloadBytes = down))
                }
            }
    }

    override suspend fun stop() {
        script?.cancel()
        script = null
    }

    private companion object {
        val DEFAULT_CONNECT_DELAY = 1500.milliseconds
        val DEFAULT_TICK = 1.seconds
        const val EVENT_BUFFER = 16
        const val MILLIS_PER_SECOND = 1000L
        const val MIN_DOWN_BYTES_PER_SECOND = 40L * 1024
        const val MAX_DOWN_BYTES_PER_SECOND = 400L * 1024
        const val UPLOAD_DIVISOR = 10
    }
}
```

`up` must strictly grow every tick for the test's monotonic check: the smallest rate (40 KiB/s / 10 = 4 KiB) is positive, so it does.

- [ ] **Step 5: Run tests**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.SimulatedEngineTest'`
Expected: PASS (3 tests).

- [ ] **Step 6: Lint and commit**

Run: `./gradlew :desktopApp:ktlintCheck :desktopApp:detekt`

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngineTest.kt
git commit -m "feat(desktop): DesktopEngine seam with a scripted simulation"
```

---

### Task 6: `DesktopVpnController`

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/EngineLog.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`
- Create: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`

**Interfaces:**
- Consumes: `DesktopEngine`/`EngineEvent` (Task 5), `DesktopPaths` (Task 4), `requirePortHoppingHasLiteralIp` (Task 3), and from `shared`: `parseShareLink`, `ShoesConfigGenerator.generate(config: ServerConfig, tunFd: Int, dns: DnsChoice): String`, `DnsChoice.advertisedIps(): List<String>`, `LogFileStore(dir: Path)`, `VpnState`. From `sharedUI`: `VpnController`, `VpnWarning`.
- Produces:
  ```kotlin
  class EngineLog(store: LogFileStore) { fun append(line: String) }
  class DesktopVpnController(engine: DesktopEngine, paths: DesktopPaths, log: EngineLog, scope: CoroutineScope) : VpnController
  ```

- [ ] **Step 1: Write the failing tests**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.LogFileStore
import com.github.kvn.engine.VpnState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readString
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val VLESS = "vless://00000000-0000-0000-0000-000000000000@example.com:443?security=tls&sni=example.com"

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopVpnControllerTest {
    private val root = Path(SystemTemporaryDirectory, "kvn-ctl-${Random.nextInt()}")
    private val paths = DesktopPaths(root).ensureExists()
    private val engine = FakeEngine()
    private val log = EngineLog(LogFileStore(paths.logDir))

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(root).forEach { SystemFileSystem.delete(it) }
        SystemFileSystem.delete(root)
    }

    private fun read(path: Path) = SystemFileSystem.source(path).buffered().use { it.readString() }

    @Test
    fun startWritesTheFilesAndReachesConnectedOnRunning() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()
            assertEquals(VpnState.Connecting, controller.state.value)
            assertEquals(1, engine.starts)
            val yaml = read(paths.configYaml)
            assertTrue(yaml.startsWith("- device_fd: 0"), yaml)
            assertTrue("example.com:443" in yaml, yaml)
            assertEquals(DnsChoice.Preset(DnsProvider.Cloudflare).advertisedIps().joinToString(","), read(paths.dnsServers))
            engine.emit(EngineEvent.Running)
            runCurrent()
            assertEquals(VpnState.Connected(), controller.state.value)
        }

    @Test
    fun trafficUpdatesTheCounters() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Traffic(uploadBytes = 10, downloadBytes = 20))
            runCurrent()
            assertEquals(VpnState.Connected(uploadBytes = 10, downloadBytes = 20), controller.state.value)
        }

    @Test
    fun deathWhileConnectedBecomesError() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            engine.emit(EngineEvent.Died("handshake timeout"))
            runCurrent()
            val state = assertIs<VpnState.Error>(controller.state.value)
            assertEquals("handshake timeout", state.reason)
        }

    @Test
    fun deathAfterStopStaysDisconnected() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            runCurrent()
            controller.stop()
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)
            assertEquals(1, engine.stops)
            engine.emit(EngineEvent.Died(null))
            runCurrent()
            assertEquals(VpnState.Disconnected, controller.state.value)
        }

    @Test
    fun malformedLinkIsAnErrorWithoutTouchingTheEngine() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start("not a link")
            runCurrent()
            assertIs<VpnState.Error>(controller.state.value)
            assertEquals(0, engine.starts)
            assertFalse(SystemFileSystem.exists(paths.configYaml))
        }

    @Test
    fun transitionsAreLogged() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS)
            engine.emit(EngineEvent.Running)
            runCurrent()
            controller.stop()
            runCurrent()
            val text = read(Path(paths.logDir, "shoes.log"))
            assertTrue("start" in text && "connected" in text && "stop" in text, text)
        }

    private class FakeEngine : DesktopEngine {
        private val flow = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 16)
        override val events: Flow<EngineEvent> = flow
        var starts = 0
        var stops = 0

        override suspend fun start(paths: DesktopPaths) {
            starts++
        }

        override suspend fun stop() {
            stops++
        }

        fun emit(event: EngineEvent) {
            check(flow.tryEmit(event))
        }
    }
}
```
If `LogFileStore`'s current-segment file name is not `shoes.log`, read it as `LogFileStore(paths.logDir).currentPath()` instead.

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.DesktopVpnControllerTest'`
Expected: compilation FAILS — `EngineLog`, `DesktopVpnController` unresolved.

- [ ] **Step 3: Implement the log helper**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/EngineLog.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import com.github.kvn.engine.LogFileStore
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Appends controller lines to the same file an engine would write, so the
 * Logs screen has something to show before there is an engine. Rotation is
 * the store's; this checks it after every line, which is cheap and keeps the
 * file bounded even though nothing else writes to it yet.
 */
class EngineLog(
    private val store: LogFileStore,
) {
    @OptIn(ExperimentalTime::class)
    fun append(line: String) {
        SystemFileSystem.sink(store.currentPath(), append = true).buffered().use { sink ->
            sink.writeString("${Clock.System.now()} [kvn] $line\n")
        }
        store.rotateIfNeeded()
    }
}
```
If `kotlin.time.Clock` is not available on this Kotlin stdlib, use `kotlinx.datetime.Clock` (`shared` exposes `kotlinx-datetime` as `api`).

- [ ] **Step 4: Implement the controller**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`:
```kotlin
package com.github.kvn.desktopApp.vpn

import co.touchlab.kermit.Logger
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.ShoesConfigGenerator
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.requirePortHoppingHasLiteralIp
import com.github.kvn.vpn.VpnController
import com.github.kvn.vpn.VpnWarning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString

private val log = Logger.withTag("KVN/Desktop")

/**
 * Desktop [VpnController]: the real share-link → YAML → files pipeline, with
 * only the engine behind [DesktopEngine]. Mirrors [IosVpnController]'s
 * shape — the config is generated here and handed over as files, and an
 * engine death after a requested stop is not an error.
 *
 * `device_fd: 0` is a stand-in inherited from the mobile generator; a desktop
 * subprocess wants `device_name:`. That is the engine milestone's change to
 * `ShoesConfigGenerator`, not this class's.
 */
class DesktopVpnController(
    private val engine: DesktopEngine,
    private val paths: DesktopPaths,
    private val engineLog: EngineLog,
    private val scope: CoroutineScope,
) : VpnController {
    private val _state = MutableStateFlow<VpnState>(VpnState.Disconnected)
    override val state: StateFlow<VpnState> = _state.asStateFlow()

    /** Desktop has no runtime permissions to warn about — never emits. */
    override val warnings: SharedFlow<VpnWarning> = MutableSharedFlow<VpnWarning>().asSharedFlow()

    init {
        scope.launch { engine.events.collect(::onEvent) }
    }

    override fun start(
        shareLink: String,
        dns: DnsChoice,
    ) {
        _state.value = VpnState.Connecting
        val prepared =
            runCatching {
                val config = parseShareLink(shareLink)
                requirePortHoppingHasLiteralIp(config)
                val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns)
                writeAtomically(paths.configYaml, yaml)
                writeAtomically(paths.dnsServers, dns.advertisedIps().joinToString(","))
                config
            }.getOrElse { failure ->
                log.e(failure) { "Failed to prepare the tunnel" }
                _state.value = VpnState.Error("Failed to start: ${failure.message}", failure)
                return
            }
        engineLog.append("start requested for ${prepared.host}:${prepared.port}")
        scope.launch { engine.start(paths) }
    }

    override fun stop() {
        if (_state.value is VpnState.Disconnected) return
        _state.value = VpnState.Disconnecting
        engineLog.append("stop requested")
        scope.launch {
            engine.stop()
            _state.value = VpnState.Disconnected
        }
    }

    private fun onEvent(event: EngineEvent) {
        when (event) {
            EngineEvent.Running -> {
                engineLog.append("engine running — connected")
                _state.value = VpnState.Connected()
            }
            is EngineEvent.Traffic ->
                if (_state.value is VpnState.Connected) {
                    _state.value = VpnState.Connected(event.uploadBytes, event.downloadBytes)
                }
            is EngineEvent.Died -> onDied(event.reason)
        }
    }

    /** Mirrors iOS's `checkForError`: a death the user asked for is not an error. */
    private fun onDied(reason: String?) {
        val current = _state.value
        if (current is VpnState.Disconnecting || current is VpnState.Disconnected) return
        val message = reason ?: "The engine stopped unexpectedly"
        engineLog.append("engine died: $message")
        _state.value = VpnState.Error(message)
    }

    private fun writeAtomically(
        target: Path,
        text: String,
    ) {
        val tmp = Path(target.parent ?: paths.root, "${target.name}.tmp")
        SystemFileSystem.sink(tmp, append = false).buffered().use { it.writeString(text) }
        SystemFileSystem.atomicMove(tmp, target)
    }
}
```

`ReturnCount` (max 2): `start` has the early `return` inside `getOrElse` plus the implicit end — if detekt counts it as over the limit, restructure as `val prepared = prepare(...) ?: return` with a private `prepare(): ServerConfig?` that sets the Error state on failure.

- [ ] **Step 5: Run tests**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.vpn.DesktopVpnControllerTest'`
Expected: PASS (6 tests).

- [ ] **Step 6: Lint and commit**

Run: `./gradlew :desktopApp:ktlintCheck :desktopApp:detekt`

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/EngineLog.kt desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt
git commit -m "feat(desktop): VpnController over the engine seam with the real config pipeline"
```

---

### Task 7: `DesktopDiagnosticsLog`

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/diagnostics/DesktopDiagnosticsLog.kt`
- Create: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/diagnostics/DesktopDiagnosticsLogTest.kt`

**Interfaces:**
- Consumes: `DiagnosticsLog` (`sharedUI/.../diagnostics/DiagnosticsLog.kt`: `suspend fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String`, `suspend fun clear()`, `suspend fun share()`), `LogFileStore.tail/clear`, `EngineLog` (Task 6, for the test).
- Produces: `class DesktopDiagnosticsLog(store: LogFileStore, openDirectory: (Path) -> Unit = ::openInFileManager) : DiagnosticsLog`.

- [ ] **Step 1: Write the failing tests**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/diagnostics/DesktopDiagnosticsLogTest.kt`:
```kotlin
package com.github.kvn.desktopApp.diagnostics

import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.engine.LogFileStore
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopDiagnosticsLogTest {
    private val root = Path(SystemTemporaryDirectory, "kvn-diag-${Random.nextInt()}").also { SystemFileSystem.createDirectories(it) }
    private val store = LogFileStore(root)

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(root).forEach { SystemFileSystem.delete(it) }
        SystemFileSystem.delete(root)
    }

    @Test
    fun tailReturnsWhatWasAppended() =
        runTest {
            EngineLog(store).append("hello")
            val diagnostics = DesktopDiagnosticsLog(store, openDirectory = {})
            assertTrue("hello" in diagnostics.tail())
        }

    @Test
    fun clearEmptiesTheLog() =
        runTest {
            EngineLog(store).append("hello")
            val diagnostics = DesktopDiagnosticsLog(store, openDirectory = {})
            diagnostics.clear()
            assertEquals("", diagnostics.tail())
        }

    @Test
    fun shareOpensTheLogDirectory() =
        runTest {
            var opened: Path? = null
            DesktopDiagnosticsLog(store, openDirectory = { opened = it }).share()
            assertEquals(root, opened)
        }
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.diagnostics.DesktopDiagnosticsLogTest'`
Expected: compilation FAILS — `DesktopDiagnosticsLog` unresolved.

- [ ] **Step 3: Implement**

`desktopApp/src/main/kotlin/com/github/kvn/desktopApp/diagnostics/DesktopDiagnosticsLog.kt`:
```kotlin
package com.github.kvn.desktopApp.diagnostics

import com.github.kvn.diagnostics.DiagnosticsLog
import com.github.kvn.engine.LogFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import java.awt.Desktop
import java.io.File

/**
 * Reads the log the controller (and, one day, the engine) writes under the
 * desktop config directory. There is no share sheet on desktop; "share"
 * reveals the directory in the file manager, which is what a user would do
 * with it next anyway.
 */
class DesktopDiagnosticsLog(
    private val store: LogFileStore,
    private val openDirectory: (Path) -> Unit = ::openInFileManager,
) : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = withContext(Dispatchers.IO) { store.tail(maxBytes) }

    override suspend fun clear() {
        withContext(Dispatchers.IO) { store.clear() }
    }

    override suspend fun share() {
        val dir = store.currentPath().parent ?: return
        withContext(Dispatchers.IO) { openDirectory(dir) }
    }
}

private fun openInFileManager(dir: Path) {
    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(File(dir.toString()))
    }
}
```

- [ ] **Step 4: Run tests**

Run: `./gradlew :desktopApp:test --tests 'com.github.kvn.desktopApp.diagnostics.DesktopDiagnosticsLogTest'`
Expected: PASS (3 tests).

- [ ] **Step 5: Lint and commit**

Run: `./gradlew :desktopApp:ktlintCheck :desktopApp:detekt`

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/diagnostics desktopApp/src/test/kotlin/com/github/kvn/desktopApp/diagnostics
git commit -m "feat(desktop): DiagnosticsLog over the shared LogFileStore"
```

---

### Task 8: Wire `Main.kt`, run the window, update the docs

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Modify: `CLAUDE.md` (line 7 sentence, the platform table row for Desktop, the "Desktop is parked" build-command comment, the project-structure tree entries for `desktopMain` and `desktopApp`)

**Interfaces:**
- Consumes: `App(configStore, vpnController, diagnosticsLog, onThemeChanged)`, `KSafeConfigStore(KSafe())`, everything from Tasks 4–7.

- [ ] **Step 1: Rewrite `Main.kt`**

```kotlin
package com.github.kvn.desktopApp

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.github.kvn.App
import com.github.kvn.desktopApp.diagnostics.DesktopDiagnosticsLog
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.DesktopVpnController
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import com.github.kvn.engine.LogFileStore
import com.github.kvn.storage.KSafeConfigStore
import eu.anifantakis.lib.ksafe.KSafe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.awt.Dimension

private const val WINDOW_WIDTH_DP = 800
private const val WINDOW_HEIGHT_DP = 600
private const val MIN_WIDTH_PX = 350
private const val MIN_HEIGHT_PX = 600

fun main() {
    val paths = DesktopPaths.forCurrentUser().ensureExists()
    val store = LogFileStore(paths.logDir)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val controller = DesktopVpnController(SimulatedEngine(scope), paths, EngineLog(store), scope)
    val configStore = KSafeConfigStore(KSafe())
    val diagnostics = DesktopDiagnosticsLog(store)

    application {
        Window(
            title = "KVN",
            state = rememberWindowState(width = WINDOW_WIDTH_DP.dp, height = WINDOW_HEIGHT_DP.dp),
            onCloseRequest = ::exitApplication,
        ) {
            window.minimumSize = Dimension(MIN_WIDTH_PX, MIN_HEIGHT_PX)
            App(
                configStore = configStore,
                vpnController = controller,
                diagnosticsLog = diagnostics,
            )
        }
    }
}
```
If `KSafe()`'s no-arg constructor does not exist on the JVM variant, check `KSafe`'s constructors in the IDE and pass what it wants (its JVM flavour is documented as software-backed and file-based; a name/directory argument is fine).

- [ ] **Step 2: Build and run everything**

Run: `./gradlew :desktopApp:test :sharedUI:desktopTest :shared:desktopTest ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

Run: `./gradlew :desktopApp:run` and walk the manual checklist:
- Window opens, titled KVN, empty server list.
- Add a server via the form (paste works from the system clipboard), it appears in the list, the latency probe runs.
- Connect: Connecting, then Connected after about 1.5 s, the read-out ticks.
- Disconnect: Disconnected; the probe runs again.
- Quit and rerun: the server is still there.
- Resize the window across 600 dp: the node bar and sheet give way to the two-pane layout and back.
- Settings → Logs shows lines like `start requested for …` and `engine running — connected`; Clear empties them; Share opens the config directory.

Then try `./gradlew :desktopApp:hotRun`, edit a string in a common composable, and confirm it swaps without a restart.

Record anything that did not work as a note in the commit message or a follow-up, not as a silent skip.

- [ ] **Step 3: Update `CLAUDE.md`**

- Line 7: "subprocess on Desktop" → "on Desktop the UI runs against a simulated engine behind a `DesktopEngine` seam; no desktop engine yet".
- Project-structure tree: `sharedUI/src/desktopMain/` → "Desktop actuals (version, clipboard, no QR)"; `desktopApp/` → "Desktop app (Compose for Desktop window, `DesktopVpnController` + `SimulatedEngine`)".
- Platform table Desktop row: `| Desktop | Simulated (`DesktopEngine` seam; shoes subprocess / macOS extension are follow-ups) | none bundled | desktopApp |`.
- Build commands: delete the "Desktop is parked" comment; keep `:desktopApp:run` and `:desktopApp:packageDmg`, add `./gradlew :desktopApp:hotRun  # Compose Hot Reload` and `./gradlew :sharedUI:desktopTest  # Compose UI tests under Skiko`.
- Add one bullet under Key Technical Decisions: "**Desktop is a UI harness** — `desktopApp` runs the shared UI against `SimulatedEngine`. The controller does the real share-link → YAML → `config.yaml`/`dns-servers.txt` pipeline into the per-user directory from `DesktopPaths` (`~/Library/Application Support/KVN`, `%APPDATA%\KVN`, `$XDG_CONFIG_HOME/kvn`), so a real engine is a second `DesktopEngine`. See `docs/superpowers/specs/2026-09-03-desktop-ui-harness-design.md`."

- [ ] **Step 4: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt CLAUDE.md
git commit -m "feat(desktop): run the shared UI in a window against the simulated engine"
```

---

## Self-review

- **Spec coverage:** §1 build wiring → Task 1 (+ Task 8 docs); §2 actuals → Task 1; §3 `DesktopPaths` → Task 4, `DesktopEngine`/`SimulatedEngine` → Task 5, `DesktopVpnController` → Task 6 (port-hopping guard lifted in Task 3), `DesktopDiagnosticsLog` → Task 7; §4 `Main.kt` → Task 8; §5 tests → Tasks 2–7 plus the manual checklist in Task 8. The `.gitignore` lines for the binary stay, per §1.
- **Type consistency:** `EngineLog.append(String)`, `DesktopPaths.logDir/configYaml/dnsServers`, `EngineEvent.Running/Traffic/Died`, `DesktopVpnController(engine, paths, engineLog, scope)` are used with the same shapes in Tasks 5–8. `DesktopDiagnosticsLog(store, openDirectory)` matches its test.
- **Known soft spots, called out inline:** the `@OptIn` on `asAwtTransferable`, `KSafe()`'s JVM constructor, `kotlin.time.Clock` vs `kotlinx.datetime.Clock`, the exact Android host-test task name, and detekt's `ReturnCount` on `start`. Each has its fallback stated in the step.
