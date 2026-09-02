# Shoes Log Viewer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Logs screen that shows the shoes engine's log, follows it live, clears it, and hands it to the system share sheet — on Android and iOS.

**Architecture:** shoes writes its own log when given a path (`shoes_set_log_file`) but never rotates it, so the host bounds it: two 1 MiB segments, rotated by rename-then-reopen, cleared by truncation. All file work lives in `shared` on kotlinx-io so one implementation serves both platforms and is unit-testable; `sharedUI` holds a three-method `DiagnosticsLog` interface for the platform-bound parts (where the directory is, and how to raise a share sheet).

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform, kotlinx-io 0.9.1, Android `FileProvider`, iOS `UIActivityViewController`, shoes 0.2.20 FFI.

**Spec:** `docs/superpowers/specs/2026-09-02-shoes-log-viewer-design.md`

## Global Constraints

- Package names: `com.github.kvn.engine` (shared), `com.github.kvn` (sharedUI).
- JVM target 17; min SDK 24; ktlint + detekt run on every commit and **must not be bypassed with `--no-verify`**.
- Never run bare `./gradlew ktlintFormat` — it rewrites unrelated files and un-anchors the ktlint baseline. Scope it (`./gradlew :shared:ktlintFormat`) or fix by hand.
- detekt thresholds that bite here: `ReturnCount` max 2, `ComplexCondition` max 4, `MagicNumber`, `TooManyFunctions` 11 per file.
- Every new user-visible string gets entries in `values/`, `values-de/`, `values-nl/`, `values-ru/`.
- Compose resources render `\'` literally — use plain apostrophes in strings.
- App Group identifier on iOS is `group.com.github.kvn` (matches `VPNManagerBridge.swift:23`).
- Segment size is 1 MiB; the viewer tail is 256 KiB.
- The exported log is verbatim — no redaction pass. shoes already wraps secrets in `Redacted<T>`.

---

### Task 1: LogFileStore — rotation, tail and clear in `shared`

**Files:**
- Create: `shared/src/commonMain/kotlin/com/github/kvn/engine/LogFileStore.kt`
- Test: `shared/src/commonTest/kotlin/com/github/kvn/engine/LogFileStoreTest.kt`
- Modify: `shared/build.gradle.kts` (add explicit kotlinx-io dependency)

**Interfaces:**
- Consumes: nothing.
- Produces: `class LogFileStore(dir: Path, segmentBytes: Long = 1L shl 20)` with `fun currentPath(): Path`, `fun tail(maxBytes: Int = 256 * 1024): String`, `fun rotateIfNeeded(): Boolean`, `fun clear()`, `fun segments(): List<Path>`. File names are `shoes.log` and `shoes.log.1`.

- [ ] **Step 1: Add the dependency**

`LogFileStore`'s constructor takes a `kotlinx.io.files.Path`, which makes the
type part of `shared`'s public surface — `api`, not `implementation`, or every
downstream module (`androidApp` included) fails to resolve `Path` on its own
classpath. In `shared/build.gradle.kts`, in the `commonMain.dependencies` block
next to `implementation(libs.kermit)`:

```kotlin
api(libs.kotlinx.io.core)
```

- [ ] **Step 2: Write the failing tests**

Create `shared/src/commonTest/kotlin/com/github/kvn/engine/LogFileStoreTest.kt`:

```kotlin
package com.github.kvn.engine

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.writeString
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogFileStoreTest {
    private val dir =
        Path(SystemTemporaryDirectory, "kvn-logtest-${Random.nextInt()}").also {
            SystemFileSystem.createDirectories(it)
        }

    @AfterTest
    fun cleanUp() {
        SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) }
        SystemFileSystem.delete(dir, mustExist = false)
    }

    private fun write(
        path: Path,
        text: String,
    ) {
        SystemFileSystem.sink(path, append = true).buffered().use { it.writeString(text) }
    }

    @Test
    fun `a missing log reads as empty rather than throwing`() {
        assertEquals("", LogFileStore(dir).tail())
    }

    @Test
    fun `a log below the cap does not rotate`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "x".repeat(100))

        assertFalse(store.rotateIfNeeded())
        assertEquals(1, store.segments().size)
    }

    @Test
    fun `a log above the cap rotates into segment one`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))

        assertTrue(store.rotateIfNeeded())
        assertEquals(0, SystemFileSystem.metadataOrNull(store.currentPath())?.size ?: 0L)
        assertEquals("a".repeat(2000), readAll(Path(dir, "shoes.log.1")))
    }

    @Test
    fun `rotating twice replaces the previous segment rather than accumulating`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "old".repeat(1000))
        store.rotateIfNeeded()
        write(store.currentPath(), "new".repeat(1000))
        store.rotateIfNeeded()

        assertTrue(readAll(Path(dir, "shoes.log.1")).startsWith("new"))
        assertFalse(SystemFileSystem.exists(Path(dir, "shoes.log.2")))
    }

    @Test
    fun `a tail smaller than the file returns the end, not the start`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "HEAD" + "-".repeat(500) + "TAIL")

        val tail = store.tail(maxBytes = 100)

        assertTrue(tail.endsWith("TAIL"), tail)
        assertFalse(tail.contains("HEAD"), tail)
    }

    @Test
    fun `a tail larger than the file returns the whole file`() {
        val store = LogFileStore(dir)
        write(store.currentPath(), "short")

        assertEquals("short", store.tail(maxBytes = 4096))
    }

    @Test
    fun `clear truncates the current segment and drops the previous one`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))
        store.rotateIfNeeded()
        write(store.currentPath(), "b".repeat(10))

        store.clear()

        // Truncated, not deleted: the engine may hold this inode open.
        assertTrue(SystemFileSystem.exists(store.currentPath()))
        assertEquals(0L, SystemFileSystem.metadataOrNull(store.currentPath())?.size)
        assertFalse(SystemFileSystem.exists(Path(dir, "shoes.log.1")))
    }

    @Test
    fun `segments lists newest first and skips what does not exist`() {
        val store = LogFileStore(dir, segmentBytes = 1024)
        write(store.currentPath(), "a".repeat(2000))
        store.rotateIfNeeded()
        write(store.currentPath(), "b")

        assertEquals(listOf("shoes.log", "shoes.log.1"), store.segments().map { it.name })
    }

    private fun readAll(path: Path): String =
        SystemFileSystem.source(path).buffered().use { it.readString() }
}
```

- [ ] **Step 3: Run the tests to verify they fail**

Run: `./gradlew :shared:testAndroidHostTest --tests '*LogFileStoreTest*'`
Expected: FAIL — `Unresolved reference 'LogFileStore'`.

- [ ] **Step 4: Implement LogFileStore**

Create `shared/src/commonMain/kotlin/com/github/kvn/engine/LogFileStore.kt`:

```kotlin
package com.github.kvn.engine

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/**
 * Bounds the log file shoes writes but never caps.
 *
 * shoes opens the path with `create(true).append(true)` and holds the handle
 * for the life of the process (`src/ffi/common.rs:103`), so the host owns
 * retention. Two segments are kept, giving between [segmentBytes] and twice
 * that of history.
 *
 * Nothing here calls the engine. Rotation leaves a zero-length file at
 * [currentPath] and the *caller* re-points shoes at it, because
 * `shoes_set_log_file` only rebinds within the calling process — on iOS that
 * is the network extension, not the app.
 */
class LogFileStore(
    private val dir: Path,
    private val segmentBytes: Long = DEFAULT_SEGMENT_BYTES,
) {
    /** The file shoes appends to. */
    fun currentPath(): Path = Path(dir, CURRENT)

    private fun previousPath(): Path = Path(dir, PREVIOUS)

    private fun sizeOf(path: Path): Long = SystemFileSystem.metadataOrNull(path)?.size ?: 0L

    /** Existing segments, newest first. */
    fun segments(): List<Path> =
        listOf(currentPath(), previousPath()).filter { SystemFileSystem.exists(it) }

    /**
     * Rotates when the current segment has outgrown [segmentBytes], replacing
     * any previous segment. Returns whether a rotation happened.
     *
     * Rename rather than copy: shoes' open handle follows the inode, so the
     * few lines written between the rename and the caller's re-open land in
     * the previous segment instead of being lost.
     */
    fun rotateIfNeeded(): Boolean {
        if (sizeOf(currentPath()) <= segmentBytes) return false
        SystemFileSystem.delete(previousPath(), mustExist = false)
        SystemFileSystem.atomicMove(currentPath(), previousPath())
        SystemFileSystem.sink(currentPath(), append = false).buffered().close()
        return true
    }

    /**
     * Empties the log. Truncates rather than unlinks: `O_APPEND` seeks to
     * end-of-file per write, so after a truncate the engine's existing handle
     * simply resumes at offset zero. Deleting instead would leave shoes
     * writing to a dead inode, silently.
     */
    fun clear() {
        SystemFileSystem.delete(previousPath(), mustExist = false)
        SystemFileSystem.sink(currentPath(), append = false).buffered().close()
    }

    /**
     * The last [maxBytes] of the current segment, decoded as UTF-8. Reads the
     * newest segment only — the viewer shows recent lines, while export ships
     * whole files.
     */
    fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String {
        val path = currentPath()
        if (!SystemFileSystem.exists(path)) return ""
        val text = SystemFileSystem.source(path).buffered().use { it.readString() }
        if (text.length <= maxBytes) return text
        return text.substring(text.length - maxBytes)
    }

    companion object {
        const val CURRENT = "shoes.log"
        const val PREVIOUS = "shoes.log.1"
        const val DEFAULT_SEGMENT_BYTES = 1L shl 20
        const val DEFAULT_TAIL_BYTES = 256 * 1024
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `./gradlew :shared:testAndroidHostTest --tests '*LogFileStoreTest*'`
Expected: PASS, 8 tests.

Then confirm the report actually ran them rather than filtering to zero:

```bash
grep -o 'tests="[0-9]*"[^>]*failures="[0-9]*"' \
  shared/build/test-results/testAndroidHostTest/TEST-com.github.kvn.engine.LogFileStoreTest.xml
```

- [ ] **Step 6: Run the gate**

Run: `./gradlew :shared:ktlintCheck :shared:detekt`
Expected: BUILD SUCCESSFUL. If `MagicNumber` fires on `1L shl 20`, it is already a named constant — check the finding is not in the test file, where the numbers are the point of the test.

- [ ] **Step 7: Commit**

```bash
git add shared/build.gradle.kts \
        shared/src/commonMain/kotlin/com/github/kvn/engine/LogFileStore.kt \
        shared/src/commonTest/kotlin/com/github/kvn/engine/LogFileStoreTest.kt
git commit -m "feat(engine): bound the shoes log that shoes itself never bounds"
```

---

### Task 2: Give the Android engine a log file, and rotate it

**Files:**
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/KvnApplication.kt:24-29`
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/KVNVpnService.kt:213-221`
- Create: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidLogFiles.kt`

**Interfaces:**
- Consumes: `LogFileStore` from Task 1.
- Produces: `object AndroidLogFiles` with `fun store(context: Context): LogFileStore`, `fun attachEngine(context: Context)`, `fun rotateIfNeeded(context: Context)`.

- [ ] **Step 1: Create the Android wiring**

Create `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidLogFiles.kt`:

```kotlin
package com.github.kvn.androidApp.vpn

import android.content.Context
import co.touchlab.kermit.Logger
import com.github.kvn.engine.LogFileStore
import com.shoesproxy.ShoesNative
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.io.File

/**
 * Where the engine's log lives on Android, and who bounds it.
 *
 * The VpnService runs in the app process, so one `setLogFile` at process
 * start covers both. Without this the engine logs only to logcat, which
 * rotates away under load — the reason this feature exists.
 */
object AndroidLogFiles {
    private val log = Logger.withTag("KVN")

    private fun dir(context: Context): File =
        File(context.filesDir, "logs").apply { mkdirs() }

    fun store(context: Context): LogFileStore = LogFileStore(Path(dir(context).absolutePath))

    /** Points the engine at the log file. Call once per process. */
    fun attachEngine(context: Context) {
        val path = store(context).currentPath().toString()
        val rc = ShoesNative.setLogFile(path)
        if (rc != 0) log.w { "shoes setLogFile($path) returned $rc" }
    }

    /**
     * Rotates if the current segment has outgrown its cap, then re-points the
     * engine at the fresh file. The re-point must happen here: shoes holds the
     * old handle until told otherwise.
     */
    fun rotateIfNeeded(context: Context) {
        val store = store(context)
        if (!store.rotateIfNeeded()) return
        val rc = ShoesNative.setLogFile(store.currentPath().toString())
        log.i { "Rotated shoes log (setLogFile rc=$rc)" }
    }

    /** Files to hand to the share sheet, newest first. */
    fun shareableFiles(context: Context): List<File> =
        store(context).segments().map { File(it.toString()) }.filter { it.length() > 0L }

    /** No engine call: truncation leaves shoes' handle valid. See [LogFileStore.clear]. */
    fun clear(context: Context) = store(context).clear()
}
```

Imports are exactly: `android.content.Context`, `co.touchlab.kermit.Logger`,
`com.github.kvn.engine.LogFileStore`, `com.shoesproxy.ShoesNative`,
`kotlinx.io.files.Path`, `java.io.File`.

- [ ] **Step 2: Attach at process start**

In `KvnApplication.kt`, `onCreate`, immediately after `ShoesNative.init("info")`:

```kotlin
        ShoesNative.init("info") // error / warn / info / debug / trace
        AndroidLogFiles.attachEngine(this)
```

Add the import `com.github.kvn.androidApp.vpn.AndroidLogFiles`.

- [ ] **Step 3: Check size on the traffic callback**

In `KVNVpnService.kt`, inside the `onTrafficUpdate` lambda that starts at line 213, after the existing `if (current is VpnState.Connected) { … }` block, add a throttled check. Add the field near `private val shoesSession = ShoesSession()` (line 58):

```kotlin
    @Volatile private var lastLogRotationCheckMs: Long = 0L
```

and in the lambda body:

```kotlin
                val now = System.currentTimeMillis()
                if (now - lastLogRotationCheckMs > LOG_ROTATION_CHECK_INTERVAL_MS) {
                    lastLogRotationCheckMs = now
                    AndroidLogFiles.rotateIfNeeded(this@KVNVpnService)
                }
```

Add to the file's existing companion object (or create one at the end of the class if none exists):

```kotlin
        private const val LOG_ROTATION_CHECK_INTERVAL_MS = 30_000L
```

- [ ] **Step 4: Build and verify on the device**

```bash
./gradlew :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell monkey -p com.github.kvn.androidApp -c android.intent.category.LAUNCHER 1
```

Connect the tunnel from the UI, then:

```bash
adb shell run-as com.github.kvn.androidApp ls -la files/logs/
adb shell run-as com.github.kvn.androidApp cat files/logs/shoes.log | head -20
```

Expected: `shoes.log` exists and contains the engine's startup lines (`TUN config: fd=…`, `AmneziaWG tunnel started`). This is the check that the whole feature rests on — if the file is empty or missing, stop here and fix it before building UI on top.

- [ ] **Step 5: Commit**

```bash
git add androidApp/src/main/kotlin/com/github/kvn/androidApp/KvnApplication.kt \
        androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidLogFiles.kt \
        androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/KVNVpnService.kt
git commit -m "feat(android): give shoes a log file, and bound it"
```

---

### Task 3: The DiagnosticsLog interface and its Android implementation

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/diagnostics/DiagnosticsLog.kt`
- Create: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidDiagnosticsLog.kt`

**Interfaces:**
- Consumes: `AndroidLogFiles` from Task 2.
- Produces: `interface DiagnosticsLog { suspend fun tail(maxBytes: Int = 256 * 1024): String; suspend fun clear(); suspend fun share() }` and `class AndroidDiagnosticsLog(context: Context) : DiagnosticsLog`. `share()` returns `Unit` in this task and is given a real body in Task 5; the full replacement code appears there, so nothing is left unwritten.

- [ ] **Step 1: Define the interface**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/diagnostics/DiagnosticsLog.kt`:

```kotlin
package com.github.kvn.diagnostics

/**
 * Read access to the engine log, plus the platform's share sheet.
 *
 * An interface rather than `expect`/`actual` for the same reason
 * `VpnController` is one: the implementations need platform objects
 * (a `Context`, a `UIViewController`) that the call site owns.
 */
interface DiagnosticsLog {
    /** The most recent [maxBytes] of the log, or "" when there is none yet. */
    suspend fun tail(maxBytes: Int = DEFAULT_TAIL_BYTES): String

    /** Empties the log. Safe while the engine is running. */
    suspend fun clear()

    /** Hands the log files to the platform share sheet. */
    suspend fun share()

    companion object {
        const val DEFAULT_TAIL_BYTES = 256 * 1024
    }
}

/** Used by previews and by desktop, which has no engine. */
object NoDiagnosticsLog : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String = ""

    override suspend fun clear() = Unit

    override suspend fun share() = Unit
}
```

- [ ] **Step 2: Implement it on Android**

Create `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidDiagnosticsLog.kt`:

```kotlin
package com.github.kvn.androidApp.vpn

import android.content.Context
import com.github.kvn.diagnostics.DiagnosticsLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the engine log off the main thread. File sizes here are bounded to
 * 1 MiB by [AndroidLogFiles], but a 256 KiB decode is still not main-thread
 * work.
 */
class AndroidDiagnosticsLog(
    private val context: Context,
) : DiagnosticsLog {
    override suspend fun tail(maxBytes: Int): String =
        withContext(Dispatchers.IO) { AndroidLogFiles.store(context).tail(maxBytes) }

    override suspend fun clear() = withContext(Dispatchers.IO) { AndroidLogFiles.clear(context) }

    override suspend fun share() = Unit // wired in Task 5
}
```

- [ ] **Step 3: Compile**

Run: `./gradlew :androidApp:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/diagnostics/DiagnosticsLog.kt \
        androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidDiagnosticsLog.kt
git commit -m "feat(ui): DiagnosticsLog — the platform half of log access"
```

---

### Task 4: The Logs screen and its route

**Files:**
- Create: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt`
- Create: `sharedUI/src/commonMain/composeResources/drawable/ic_description.xml`
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/App.kt:29-56` (sealed class + saver), `:59-63` (signature), `:91-110` (dispatch)
- Modify: `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt:166-171` (signature), `:326-341` (top-right icon)
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/AppActivity.kt:23-31`
- Modify: `sharedUI/src/iosMain/kotlin/main.kt:22-38`
- Modify: `sharedUI/src/commonMain/composeResources/values/strings.xml` and `values-de`, `values-nl`, `values-ru`

**Interfaces:**
- Consumes: `DiagnosticsLog`, `NoDiagnosticsLog` from Task 3; `BackTopBar(title: String, onBack: () -> Unit)`.
- Produces: `@Composable fun LogsScreen(diagnosticsLog: DiagnosticsLog, onBack: () -> Unit)`; `App(...)` gains a `diagnosticsLog: DiagnosticsLog = NoDiagnosticsLog` parameter; `MainScreen(...)` gains `onOpenLogs: () -> Unit`.

- [ ] **Step 1: Add the icon**

Create `sharedUI/src/commonMain/composeResources/drawable/ic_description.xml` (Material Symbols "description", the same 24dp/black conventions as the existing icons):

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="960"
    android:viewportHeight="960"
    android:tint="#000000">
    <path
        android:fillColor="@android:color/white"
        android:pathData="M320,720L640,720L640,640L320,640L320,720ZM320,560L640,560L640,480L320,480L320,560ZM240,880Q207,880 183.5,856.5Q160,833 160,800L160,160Q160,127 183.5,103.5Q207,80 240,80L560,80L800,320L800,800Q800,833 776.5,856.5Q753,880 720,880L240,880ZM520,360L520,160L240,160Q240,160 240,160Q240,160 240,160L240,800Q240,800 240,800Q240,800 240,800L720,800Q720,800 720,800Q720,800 720,800L720,360L520,360Z" />
</vector>
```

- [ ] **Step 2: Add the strings**

In `values/strings.xml`, before `</resources>`:

```xml
    <string name="logs">Logs</string>
    <string name="logs_open">Open logs</string>
    <string name="logs_empty">No engine logs yet. Connect the tunnel and they will appear here.</string>
    <string name="logs_share">Share</string>
    <string name="logs_clear">Clear</string>
    <string name="logs_share_caution">The log names your server address and ports.</string>
```

`values-de/strings.xml`:

```xml
    <string name="logs">Protokolle</string>
    <string name="logs_open">Protokolle öffnen</string>
    <string name="logs_empty">Noch keine Engine-Protokolle. Stelle die Verbindung her, dann erscheinen sie hier.</string>
    <string name="logs_share">Teilen</string>
    <string name="logs_clear">Leeren</string>
    <string name="logs_share_caution">Das Protokoll nennt deine Serveradresse und Ports.</string>
```

`values-nl/strings.xml`:

```xml
    <string name="logs">Logboek</string>
    <string name="logs_open">Logboek openen</string>
    <string name="logs_empty">Nog geen enginelogboek. Maak verbinding, dan verschijnt het hier.</string>
    <string name="logs_share">Delen</string>
    <string name="logs_clear">Wissen</string>
    <string name="logs_share_caution">Het logboek noemt je serveradres en poorten.</string>
```

`values-ru/strings.xml`:

```xml
    <string name="logs">Логи</string>
    <string name="logs_open">Открыть логи</string>
    <string name="logs_empty">Логов движка пока нет. Подключитесь, и они появятся здесь.</string>
    <string name="logs_share">Поделиться</string>
    <string name="logs_clear">Очистить</string>
    <string name="logs_share_caution">В логе указаны адрес сервера и порты.</string>
```

- [ ] **Step 3: Write the screen**

Create `sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt`:

```kotlin
package com.github.kvn.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kvn.component.BackTopBar
import com.github.kvn.diagnostics.DiagnosticsLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kvn.sharedui.generated.resources.Res
import kvn.sharedui.generated.resources.logs
import kvn.sharedui.generated.resources.logs_clear
import kvn.sharedui.generated.resources.logs_empty
import kvn.sharedui.generated.resources.logs_share
import kvn.sharedui.generated.resources.logs_share_caution
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

/**
 * Shows the tail of the shoes engine log and hands it to the share sheet.
 *
 * Re-reads every two seconds so a live session follows. The read is bounded
 * to [DiagnosticsLog.DEFAULT_TAIL_BYTES] and runs off the main thread in the
 * implementation, so the poll is cheap enough to keep while the screen is up.
 */
@Composable
fun LogsScreen(
    diagnosticsLog: DiagnosticsLog,
    onBack: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(diagnosticsLog) {
        while (true) {
            text = diagnosticsLog.tail()
            delay(2.seconds)
        }
    }

    // Follow the tail: any growth scrolls to the new bottom.
    LaunchedEffect(text) {
        if (text.isNotEmpty()) scrollState.animateScrollTo(scrollState.maxValue)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        BackTopBar(title = stringResource(Res.string.logs), onBack = onBack)

        Text(
            text = text.ifEmpty { stringResource(Res.string.logs_empty) },
            fontFamily = if (text.isEmpty()) FontFamily.Default else FontFamily.Monospace,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
        )

        Text(
            text = stringResource(Res.string.logs_share_caution),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { scope.launch { diagnosticsLog.share() } },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(Res.string.logs_share)) }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        diagnosticsLog.clear()
                        text = diagnosticsLog.tail()
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(Res.string.logs_clear)) }
        }
    }
}
```

- [ ] **Step 4: Add the route**

In `App.kt`, extend the sealed class (after `data object AddConfig`):

```kotlin
    data object Logs : Screen()
```

the saver's `save` branch:

```kotlin
                Screen.Logs -> "logs"
```

the saver's `restore` branch (before the `else`):

```kotlin
                token == "logs" -> Screen.Logs
```

the signature:

```kotlin
fun App(
    configStore: ConfigStore,
    vpnController: VpnController,
    diagnosticsLog: DiagnosticsLog = NoDiagnosticsLog,
    onThemeChanged: @Composable (isDark: Boolean) -> Unit = {},
)
```

the `MainScreen` call:

```kotlin
                    onEditConfig = { id -> currentScreen = Screen.EditConfig(id) },
                    onOpenLogs = { currentScreen = Screen.Logs },
```

and a dispatch branch:

```kotlin
            Screen.Logs ->
                LogsScreen(
                    diagnosticsLog = diagnosticsLog,
                    onBack = { currentScreen = Screen.Main },
                )
```

with imports for `com.github.kvn.diagnostics.DiagnosticsLog`, `com.github.kvn.diagnostics.NoDiagnosticsLog` and `com.github.kvn.screen.LogsScreen`.

- [ ] **Step 5: Add the entry point on MainScreen**

Add `onOpenLogs: () -> Unit` to the `MainScreen` signature after `onEditConfig`. Inside the root `Box` (line 326), after the background `Box` and before the content `Column`, add:

```kotlin
        IconButton(
            onClick = onOpenLogs,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(8.dp),
        ) {
            Icon(
                imageVector = vectorResource(Res.drawable.ic_description),
                contentDescription = stringResource(Res.string.logs_open),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
```

Add imports as needed: `androidx.compose.material3.IconButton`, `androidx.compose.material3.Icon`, `kvn.sharedui.generated.resources.ic_description`, `kvn.sharedui.generated.resources.logs_open`, `org.jetbrains.compose.resources.vectorResource`.

- [ ] **Step 6: Pass the implementation in from Android**

In `AppActivity.kt`:

```kotlin
        val configStore = KSafeConfigStore(KvnApplication.from(this).kSafe)
        val diagnosticsLog = AndroidDiagnosticsLog(applicationContext)
        setContent {
            val vpnController = rememberAndroidVpnController()
            App(
                configStore = configStore,
                vpnController = vpnController,
                diagnosticsLog = diagnosticsLog,
                onThemeChanged = { ThemeChanged(it) },
            )
        }
```

with `import com.github.kvn.androidApp.vpn.AndroidDiagnosticsLog`. Leave `main.kt` on the default `NoDiagnosticsLog` — Task 6 replaces it.

- [ ] **Step 7: Build, run the gate, verify on the device**

```bash
./gradlew :androidApp:assembleDebug :sharedUI:testAndroidHostTest ktlintCheck detekt
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Open the app, tap the icon top-right, confirm the screen shows the engine's lines and that Clear empties it while the tunnel stays connected. `MainScreen.kt` is already long; if detekt's `LongMethod` fires on it, extract the new icon into a `private @Composable fun LogsButton(onClick: () -> Unit)` in the same file rather than baselining it.

- [ ] **Step 8: Commit**

```bash
git add sharedUI/src/commonMain/kotlin/com/github/kvn/screen/LogsScreen.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/App.kt \
        sharedUI/src/commonMain/kotlin/com/github/kvn/screen/MainScreen.kt \
        sharedUI/src/commonMain/composeResources/drawable/ic_description.xml \
        sharedUI/src/commonMain/composeResources/values/strings.xml \
        sharedUI/src/commonMain/composeResources/values-de/strings.xml \
        sharedUI/src/commonMain/composeResources/values-nl/strings.xml \
        sharedUI/src/commonMain/composeResources/values-ru/strings.xml \
        androidApp/src/main/kotlin/com/github/kvn/androidApp/AppActivity.kt
git commit -m "feat(ui): a Logs screen that follows the engine log"
```

---

### Task 5: Android export through the share sheet

**Files:**
- Create: `androidApp/src/main/res/xml/file_paths.xml`
- Modify: `androidApp/src/main/AndroidManifest.xml` (add the provider inside `<application>`)
- Modify: `androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidDiagnosticsLog.kt`

**Interfaces:**
- Consumes: `AndroidLogFiles.shareableFiles(context)` from Task 2.
- Produces: a working `AndroidDiagnosticsLog.share()`.

- [ ] **Step 1: Declare the shared directory**

Create `androidApp/src/main/res/xml/file_paths.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<paths>
    <!-- Only the log directory. Scoping the provider to files-path root would
         expose the config store to any app that received a URI. -->
    <files-path name="logs" path="logs/" />
</paths>
```

- [ ] **Step 2: Register the provider**

In `AndroidManifest.xml`, inside `<application>` next to the existing `<service>`:

```xml
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
```

- [ ] **Step 3: Implement share()**

Replace `override suspend fun share() = Unit` in `AndroidDiagnosticsLog.kt` with:

```kotlin
    override suspend fun share() {
        val uris =
            withContext(Dispatchers.IO) {
                AndroidLogFiles.shareableFiles(context).map { file ->
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }
            }
        if (uris.isEmpty()) return

        val send =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "text/plain"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        // Started from a non-Activity context: the chooser needs its own task.
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
```

with imports `android.content.Intent` and `androidx.core.content.FileProvider`.

- [ ] **Step 4: Verify on the device**

```bash
./gradlew :androidApp:assembleDebug && \
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Open Logs, tap Share, confirm the chooser appears and that sending to a file manager or mail app produces a readable `shoes.log`. A `FileUriExposedException` in logcat means the authority string and the manifest disagree.

- [ ] **Step 5: Commit**

```bash
git add androidApp/src/main/res/xml/file_paths.xml \
        androidApp/src/main/AndroidManifest.xml \
        androidApp/src/main/kotlin/com/github/kvn/androidApp/vpn/AndroidDiagnosticsLog.kt
git commit -m "feat(android): export the engine log through the share sheet"
```

---

### Task 6: iOS implementation — App Group log, read, clear, share

**Files:**
- Create: `sharedUI/src/iosMain/kotlin/com/github/kvn/diagnostics/IosDiagnosticsLog.kt`
- Modify: `sharedUI/src/iosMain/kotlin/main.kt:22-38`

**Interfaces:**
- Consumes: `DiagnosticsLog` (Task 3), `LogFileStore` (Task 1).
- Produces: `class IosDiagnosticsLog : DiagnosticsLog`, wired into `MainViewController`.

- [ ] **Step 1: Implement it**

Create `sharedUI/src/iosMain/kotlin/com/github/kvn/diagnostics/IosDiagnosticsLog.kt`:

```kotlin
package com.github.kvn.diagnostics

import com.github.kvn.engine.LogFileStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication

/**
 * The extension writes `shoes-tunnel.log` into the App Group; the app reads it
 * from the same container. No bridge closure is needed — the container is
 * reachable from Kotlin/Native directly.
 *
 * Rotation is deliberately absent here. `shoes_set_log_file` rebinds within
 * the calling process, and the engine lives in the network extension, so the
 * app can read and clear but cannot rotate on its behalf; the extension does
 * that itself.
 */
@OptIn(ExperimentalForeignApi::class)
class IosDiagnosticsLog(
    private val appGroupId: String = APP_GROUP_ID,
) : DiagnosticsLog {
    private fun containerPath(): String? =
        NSFileManager.defaultManager
            .containerURLForSecurityApplicationGroupIdentifier(appGroupId)
            ?.path

    private fun store(): LogFileStore? = containerPath()?.let { LogFileStore(Path(it)) }

    override suspend fun tail(maxBytes: Int): String = store()?.tail(maxBytes) ?: ""

    override suspend fun clear() {
        store()?.clear()
    }

    override suspend fun share() {
        val files = store()?.segments().orEmpty()
        if (files.isEmpty()) return
        val urls = files.map { NSURL.fileURLWithPath(it.toString()) }
        val controller = UIActivityViewController(activityItems = urls, applicationActivities = null)
        UIApplication.sharedApplication.keyWindow
            ?.rootViewController
            ?.presentViewController(controller, animated = true, completion = null)
    }

    companion object {
        const val APP_GROUP_ID = "group.com.github.kvn"
    }
}
```

Note the filename difference: the extension writes `shoes-tunnel.log` today, while `LogFileStore` expects `shoes.log`. Change `PacketTunnelProvider.swift:41` to use `shoes.log` so both sides agree — that edit belongs to Task 7 and the two tasks must land together for iOS to work.

- [ ] **Step 2: Wire it in**

In `main.kt`, inside `MainViewController`:

```kotlin
    return ComposeUIViewController {
        App(
            configStore = configStore,
            vpnController = vpnController,
            diagnosticsLog = IosDiagnosticsLog(),
            onThemeChanged = { ThemeChanged(it) },
        )
    }
```

with `import com.github.kvn.diagnostics.IosDiagnosticsLog`.

- [ ] **Step 3: Compile for iOS**

Run: `./gradlew :sharedUI:compileKotlinIosSimulatorArm64`
Expected: BUILD SUCCESSFUL. A `keyWindow` deprecation warning is expected and acceptable; do not chase it in this task.

- [ ] **Step 4: Commit**

```bash
git add sharedUI/src/iosMain/kotlin/com/github/kvn/diagnostics/IosDiagnosticsLog.kt \
        sharedUI/src/iosMain/kotlin/main.kt
git commit -m "feat(ios): read and share the extension's engine log"
```

---

### Task 7: iOS rotation inside the network extension

**Files:**
- Modify: `iosApp/KVNTunnel/PacketTunnelProvider.swift:41` (log filename), and its stats-reporting path

**Interfaces:**
- Consumes: nothing from Kotlin. Must agree with `LogFileStore`'s names: `shoes.log`, `shoes.log.1`.
- Produces: a bounded log file on iOS.

- [ ] **Step 1: Rename the log file so both sides agree**

At `PacketTunnelProvider.swift:41`, change the filename:

```swift
        try? ShoesEngine.shared.setLogFile(container.appendingPathComponent("shoes.log").path)
```

- [ ] **Step 2: Add rotation**

Add to `PacketTunnelProvider`:

```swift
    private var lastLogRotationCheck = Date.distantPast
    private static let logSegmentBytes: UInt64 = 1 << 20

    /// shoes appends without bound, so the host caps it. Rename-then-reopen:
    /// the engine's open handle follows the inode, so lines written between
    /// the two steps land in the previous segment rather than vanishing.
    private func rotateLogIfNeeded() {
        guard Date().timeIntervalSince(lastLogRotationCheck) > 30 else { return }
        lastLogRotationCheck = Date()

        guard let container = appGroupContainer() else { return }
        let current = container.appendingPathComponent("shoes.log")
        let previous = container.appendingPathComponent("shoes.log.1")
        let fm = FileManager.default

        guard let size = try? fm.attributesOfItem(atPath: current.path)[.size] as? UInt64,
              size > Self.logSegmentBytes else { return }

        try? fm.removeItem(at: previous)
        try? fm.moveItem(at: current, to: previous)
        try? ShoesEngine.shared.setLogFile(current.path)
    }
```

`appGroupContainer()` is the existing helper at line 100; if it is named differently in the current source, use whatever `loadConfiguration()` uses at line 31.

- [ ] **Step 3: Call it from the existing periodic path**

In `report(upload:download:)` — the override that already runs on the engine's traffic callback and writes `traffic-stats.json` — add as the first line:

```swift
        rotateLogIfNeeded()
```

- [ ] **Step 4: Build the extension**

```bash
xcodebuild -project iosApp/iosApp.xcodeproj -scheme KVNTunnel \
  -destination 'generic/platform=iOS' -configuration Debug build
```

Expected: BUILD SUCCEEDED. If the scheme name differs, list them with `xcodebuild -project iosApp/iosApp.xcodeproj -list`.

- [ ] **Step 5: Commit**

```bash
git add iosApp/KVNTunnel/PacketTunnelProvider.swift
git commit -m "feat(ios): bound the extension's engine log"
```

---

## Verification

After Task 7, on the Pixel:

1. Connect the tunnel. `adb shell run-as com.github.kvn.androidApp ls -l files/logs/` shows a growing `shoes.log`.
2. Open Logs — the engine's startup lines are visible and new lines appear within two seconds.
3. Share — the chooser opens and the received file is readable.
4. Clear while still connected — the view empties, and new lines appear again within seconds. This is the truncation behaviour: if the log stays empty forever, the implementation deleted rather than truncated and the engine is writing to a dead inode.

On iOS the same four checks run against a device build; the simulator has no network extension.
