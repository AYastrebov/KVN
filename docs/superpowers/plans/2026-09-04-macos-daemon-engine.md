# macOS Daemon Engine Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace `SimulatedEngine` with a real one on macOS, driving the `shoesd` privileged daemon over gRPC on a Unix domain socket, so KVN's desktop app carries real traffic.

**Architecture:** A new `ShoesDaemonEngine` implements the existing `DesktopEngine` seam. It talks to `shoesd` through a hand-built grpc-java channel over a `DomainSocketAddress` (grpc-java's own Unix-socket provider is epoll-only and inert on macOS). The daemon owns the utun, routes and DNS; KVN keeps its share-link → YAML pipeline unchanged and sends the YAML as a request field. `Main.kt` is the only place that branches on the operating system.

**Tech Stack:** Kotlin/JVM 17, Compose Desktop, grpc-java 1.84.0 + grpc-kotlin 1.5.0, protobuf 4.36.1, Netty 4.2.16.Final with the kqueue native transport, kotlinx-coroutines, kotlin.test.

**Spec:** `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md`

**Status:** executed, merged to `master`. The task bodies below are the plan as
written before implementation and are left intact as that record; **read
"Divergences" first** — several tasks were carried out differently, Linux
arrived as a second consumer while this was being built and generalised three
of them, and a body of packaging work landed that this plan never anticipated.
The spec has been revised to describe what shipped.

## Divergences

Where the code disagrees with a task below, the code is right.

1. **Task 2 built a transport selector, not a kqueue channel.** `DaemonChannel`
   tries `Epoll.isAvailable()` and then `KQueue.isAvailable()`, and errors with
   the host architecture when neither loaded. It asks Netty what loaded rather
   than reading `os.name`, because `Epoll.isAvailable()` is false on a Linux
   host whose native artifact is missing for its architecture. The
   `netty-transport-native-epoll` artifact ships beside the kqueue one, with
   the `linux-x86_64` and `linux-aarch_64` classifiers. `DaemonChannelTest`
   consequently runs on both platforms instead of being skipped off macOS, and
   `open` documents a once-per-process contract its event loop group makes
   unavoidable.

2. **The socket is `/var/run/shoesd/shoesd.sock`,** not `/var/run/shoesd.sock`.
   The daemon's own `DEFAULT_SOCKET_PATH` moved into a directory; the constant
   in `DaemonPaths` follows it.

3. **A `DaemonTypes.kt` file of type aliases was added**, which no task called
   for. The vendored `daemon.proto` sets no `option java_multiple_files`, so
   protoc nests every message inside a `DaemonOuterClass` wrapper and the type
   is really `shoes.daemon.v1.DaemonOuterClass.StartRequest`. The proto is
   vendored byte-for-byte and never edited locally, so the aliases carry the
   names the rest of the plan codes against. Nested enums need their own
   top-level aliases (`StatusState`, `StopReplyOutcome`) because Kotlin does
   not resolve a nested classifier through a type-alias qualifier.

4. **Task 7's engine gained a `Hello` handshake before every `Start`,** and a
   status watch that is persistent rather than per-session. The handshake
   checks `HelloReply.protocol` against `PROTOCOL_VERSION`, and it is also what
   makes the `UNAVAILABLE` split in point 5 sound. The persistent watch starts
   at construction and outlives every start/stop pair, which is what lets a
   relaunched app discover a session it did not start; a dropped stream backs
   off and re-asks `GetStatus` rather than being read as a death. A
   `stopRequested` flag makes sure a stop this client asked for can never be
   read back as one, even when the stream was down for the `STOPPED` that would
   have cleared it.

5. **Task 3's error mapping splits `UNAVAILABLE` by call.** From `Start` it
   becomes `Kind.NETWORK` — "Could not configure routes or DNS." — because the
   daemon reserves that code for the routes/DNS revert path. From anything else
   it stays "The VPN daemon is not reachable." `NOT_FOUND` maps to
   `Kind.NOT_RUNNING`, which the plan's table omitted.

6. **Task 9 registers `downloadShoesDaemon` conditionally, and unpacks into a
   subdirectory.** The task exists only where a `shoesd` asset exists for the
   host's OS and architecture, so `gradle tasks` on Windows does not offer a
   404. The binary lands in `desktopApp/daemon/<os>[-<arch>]/` rather than
   `desktopApp/daemon/`, because Compose's `prepareAppResources` syncs only
   `common`, `<os>` and `<os>-<arch>` subdirectories and silently skips a file
   at the resources root — a packaged app with an empty `resources/`,
   confirmed with `rpm -qlp` before the fix. `DownloadShoesAssetTask` also
   learned to unpack tarballs and restore the execute bit `File.copyTo` drops.

7. **Task 10's elevation became an `Elevation` interface with two
   implementations,** `OsascriptElevation` and `PkexecElevation`, rather than
   an `osascript` call inside the installer. Both arms are then testable on
   either host. The macOS arm has to read the child's *output* to tell a
   cancelled dialog from a failed install, because `osascript` exits 1 for
   both; the outcome type carries that output for exactly this reason. A
   two-minute timeout bounds the wait, which on Linux is the only thing
   between the user and a `pkexec` prompt that went to a terminal nobody can
   see.

8. **Task 11's `selectEngine` covers Linux as well as macOS, and falls back
   rather than throwing.** `DaemonChannel.open` throwing used to propagate out
   of `main()`, so a *daemon* problem meant the app never opened a window and
   the user could not reach the logs or the settings. It now logs and returns
   the simulation.

9. **Task 12's startup flow waits for the socket.** `systemctl enable --now`
   and `launchctl bootstrap` return before the daemon has bound anything, so
   checking the socket in the microsecond after the installer returns reads
   false on a perfectly good install. `awaitDaemonSocket` polls for up to ten
   seconds; if the socket never appears the user is told so with the service
   command, which is different advice from "the install failed".

10. **Packaging work landed that no task anticipated.** Desktop packaging moved
    into a `DesktopPackagingPlugin` convention plugin; an RPM ships beside the
    deb and the dmg; both Linux packages are post-processed to restore
    `shoesd`'s execute bit, since a root daemon at 644 cannot be exec'd even by
    root; packaging depends on `downloadShoesDaemon` so a clean checkout cannot
    build a daemon-less package silently; `build-logic` was brought under the
    static-analysis gate that had never been checking it; and the app runs and
    ships JetBrains Runtime 21 so Linux HiDPI scales.

11. **The packaging work in point 10 was Linux-only at first, and macOS was
    silently broken by it.** The app-image path it computed had no `.app`
    suffix and the daemon path inside it was Linux's `lib/app/resources`, not
    macOS's `Contents/app/resources`, so the repair task found no directory,
    returned, and let a `KVN.app` ship `shoesd` at mode 644 — the mode at which
    `shoesd install` cannot start at all. The guard that would have caught it
    was itself disabled on macOS for the same reason. Both are now OS-aware,
    `packageDmg` and `packageReleaseDmg` take a real dependency on the app-image
    repair rather than trusting a finalizer to win a race against them, and the
    daemon-required guard covers every platform that has a daemon to bundle.
    Measured, not reasoned: a built `KVN-1.0.0.dmg` was mounted and its
    `shoesd` checked at 755, extracted, and run.

12. **A code review caught two more of the same shape.** `runDistributable`
    reads the app image too and had no edge to the repair, so it could launch
    the app from an unrepaired image — and the repair's own KDoc had named
    `runDistributable` as a reason the app-image tasks are fixed at all. Worse,
    losing that race is sticky: measured here, `packageDmg` copies whatever
    mode it finds, and Gradle fingerprints content and paths rather than POSIX
    modes, so a later chmod leaves the dmg `UP-TO-DATE` with a daemon nobody
    can exec. All four consumers now take the edge, and the stale-directory
    caveat is documented rather than left to be discovered.

    The review's third finding, that the daemon-required guard should follow
    `daemonAssetName` rather than the OS, was declined and the reasoning
    pinned in a test: an Intel Mac has no `shoesd` asset, so that change would
    make packaging *succeed* there and produce the daemon-less fake VPN the
    guard exists to refuse. Failing is the intended outcome, and already was on
    an unsupported Linux architecture.

## Global Constraints

- **Never open a local SOCKS/HTTP proxy listener.** The founding rule; nothing in this plan adds a listener of any kind.
- **Netty must be `4.2.16.Final`** — exactly what `grpc-netty:1.84.0` resolves. Netty refuses a mixed-version classpath. Do not bump to `4.2.17`.
- **`netty-transport-native-kqueue` needs the `osx-aarch_64` classifier.**
- **The `.proto` is vendored, never fetched at build time**, at `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto`, copied verbatim from the shoes release the `shoes` catalog entry names.
- **IPv4 only.** The daemon refuses IPv6 in `exclude` and `dns`. See the spec's IPv6 section — this is scope, not a limitation.
- **Nothing user-supplied is ever interpolated into a shell string.** The only variable in the `osascript` install command is our own binary's absolute path.
- **JVM target 17**, package `com.github.kvn.desktopApp`, ktlint + detekt must pass (`./gradlew ktlintCheck detekt`). Never bypass the hook with `--no-verify`.
- **Baselines** under `<module>/config/baselines/` are regenerated only by a deliberate `./gradlew regenerateAnalysisBaselines` commit.
- **Desktop-only dependencies.** Nothing added here may reach `androidApp`, `shared`'s Android/iOS targets, or `sharedUI`'s non-desktop source sets.

---

### Task 1: Vendor the proto and generate stubs

**Files:**
- Create: `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto`
- Modify: `gradle/libs.versions.toml`
- Modify: `desktopApp/build.gradle.kts`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ProtoGenerationTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: generated Kotlin types in package `shoes.daemon.v1` — `HelloRequest`, `HelloReply`, `StartRequest`, `StartReply`, `StopRequest`, `StopReply`, `StatusRequest`, `Status`, `StatsRequest`, `Stats`, `LogsRequest`, `LogLine`, and the coroutine stub `DaemonGrpcKt.DaemonCoroutineStub`. `Status.State` and `StopReply.Outcome` are the nested enums.

- [ ] **Step 1: Copy the proto verbatim from the shoes checkout**

```bash
mkdir -p desktopApp/src/main/proto/shoes/daemon/v1
cp ../shoes/proto/shoes/daemon/v1/daemon.proto \
   desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto
head -15 desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto
```

If `../shoes` is not present, fetch the file from the shoes release tag matching `shoes` in `gradle/libs.versions.toml`. Do not edit it — a divergence between the two copies is exactly the bug vendoring is meant to make visible.

- [ ] **Step 2: Add version-catalog entries**

In `gradle/libs.versions.toml`, under `[versions]`:

```toml
grpc = "1.84.0"
grpcKotlin = "1.5.0"
protobuf = "4.36.1"
netty = "4.2.16.Final"
protobufPlugin = "0.10.0"
```

Under `[libraries]`:

```toml
grpc-netty = { module = "io.grpc:grpc-netty", version.ref = "grpc" }
grpc-stub = { module = "io.grpc:grpc-stub", version.ref = "grpc" }
grpc-protobuf = { module = "io.grpc:grpc-protobuf", version.ref = "grpc" }
grpc-kotlin-stub = { module = "io.grpc:grpc-kotlin-stub", version.ref = "grpcKotlin" }
grpc-protoc-gen-kotlin = { module = "io.grpc:protoc-gen-grpc-kotlin", version.ref = "grpcKotlin" }
grpc-protoc-gen-java = { module = "io.grpc:protoc-gen-grpc-java", version.ref = "grpc" }
grpc-testing = { module = "io.grpc:grpc-testing", version.ref = "grpc" }
grpc-inprocess = { module = "io.grpc:grpc-inprocess", version.ref = "grpc" }
protobuf-kotlin = { module = "com.google.protobuf:protobuf-kotlin", version.ref = "protobuf" }
protobuf-protoc = { module = "com.google.protobuf:protoc", version.ref = "protobuf" }
netty-transport-native-kqueue = { module = "io.netty:netty-transport-native-kqueue", version.ref = "netty" }
```

Under `[plugins]`:

```toml
protobuf = { id = "com.google.protobuf", version.ref = "protobufPlugin" }
```

- [ ] **Step 3: Wire the protobuf plugin into `desktopApp/build.gradle.kts`**

Add to the `plugins { }` block:

```kotlin
alias(libs.plugins.protobuf)
```

Add the import at the top of the file, beside the existing ones:

```kotlin
import com.google.protobuf.gradle.id
```

Add to `dependencies { }`:

```kotlin
implementation(libs.grpc.netty)
implementation(libs.grpc.stub)
implementation(libs.grpc.protobuf)
implementation(libs.grpc.kotlin.stub)
implementation(libs.protobuf.kotlin)
runtimeOnly(variantOf(libs.netty.transport.native.kqueue) { classifier("osx-aarch_64") })

testImplementation(libs.grpc.inprocess)
testImplementation(libs.grpc.testing)
```

Add at the end of the file:

```kotlin
protobuf {
    protoc { artifact = libs.protobuf.protoc.get().toString() }
    plugins {
        id("grpc") { artifact = libs.grpc.protoc.gen.java.get().toString() }
        id("grpckt") { artifact = "${libs.grpc.protoc.gen.kotlin.get()}:jdk8@jar" }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                id("grpc")
                id("grpckt")
            }
            task.builtins { id("kotlin") }
        }
    }
}

// Generated protobuf sources are machine-written and will never satisfy
// ktlint or detekt. Excluding the directory is not optional — without it the
// pre-commit gate fails on code nobody wrote.
ktlint {
    filter {
        exclude { it.file.path.contains("/build/generated/source/proto/") }
    }
}
```

- [ ] **Step 4: Write the failing test**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ProtoGenerationTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Status
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The vendored `.proto` is a contract with another repository, so this
 * asserts the shape KVN codes against rather than merely that codegen ran.
 * A field renumbered upstream breaks here, not at runtime against a daemon.
 */
class ProtoGenerationTest {
    @Test
    fun startRequestCarriesYamlExcludeAndDns() {
        val request =
            StartRequest
                .newBuilder()
                .setYaml("- device_fd: 0")
                .addExclude("203.0.113.7")
                .addDns("1.1.1.1")
                .build()

        assertEquals("- device_fd: 0", request.yaml)
        assertEquals(listOf("203.0.113.7"), request.excludeList)
        assertEquals(listOf("1.1.1.1"), request.dnsList)
    }

    @Test
    fun statusHasTheFourStatesTheDaemonReports() {
        val names = Status.State.entries.map { it.name }
        assertTrue("STOPPED" in names, "$names")
        assertTrue("STARTING" in names, "$names")
        assertTrue("RUNNING" in names, "$names")
        assertTrue("STOPPING" in names, "$names")
    }
}
```

- [ ] **Step 5: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*ProtoGenerationTest*'`
Expected: FAIL — compilation error, `Unresolved reference: shoes` (codegen has not run yet in a clean tree) or a missing-plugin error. If it passes on the first run, the plugin was already applied; confirm the generated sources exist under `desktopApp/build/generated/source/proto/main/`.

- [ ] **Step 6: Run the build to generate and pass**

Run: `./gradlew :desktopApp:generateProto :desktopApp:test --tests '*ProtoGenerationTest*'`
Expected: PASS. If `protoc` cannot be downloaded for this platform, the plugin resolves `protoc` from Maven and needs no local install — a failure here means the catalog entry is wrong, not that a tool is missing.

- [ ] **Step 7: Verify nothing leaked into other modules**

Run: `./gradlew :androidApp:dependencies --configuration releaseRuntimeClasspath | grep -ci grpc || echo "clean"`
Expected: `clean` (or `0`). gRPC must not appear on Android's classpath.

- [ ] **Step 8: Commit**

```bash
git add gradle/libs.versions.toml desktopApp/build.gradle.kts \
        desktopApp/src/main/proto desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon
git commit -m "build(desktop): vendor the shoesd proto and generate gRPC stubs"
```

---

### Task 2: The kqueue channel over a Unix socket

This is the one piece with no fallback. It is Task 2 so that a failure here is discovered before anything depends on it.

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannel.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannelTest.kt`

**Interfaces:**
- Consumes: generated stubs from Task 1.
- Produces: `object DaemonChannel { fun open(socketPath: java.nio.file.Path): io.grpc.ManagedChannel }`.

- [ ] **Step 1: Write the failing test**

`DaemonChannelTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.Server
import io.grpc.netty.NettyServerBuilder
import io.netty.channel.kqueue.KQueueEventLoopGroup
import io.netty.channel.kqueue.KQueueServerDomainSocketChannel
import io.netty.channel.unix.DomainSocketAddress
import kotlinx.coroutines.runBlocking
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The transport cannot be faked: grpc-java's own Unix-socket provider is
 * epoll-only and reports itself unavailable on macOS, so this proves the
 * hand-built kqueue channel actually connects. Everything else in this
 * feature is tested in-process; this one test is why that is safe.
 */
class DaemonChannelTest {
    private val socketDir = Files.createTempDirectory("kvn-daemon-test")
    private val socketPath = socketDir.resolve("test.sock")
    private var server: Server? = null

    @AfterTest
    fun cleanUp() {
        server?.shutdownNow()
        socketPath.deleteIfExists()
        socketDir.deleteIfExists()
    }

    private class HelloOnly : DaemonGrpcKt.DaemonCoroutineImplBase() {
        override suspend fun hello(request: HelloRequest): HelloReply =
            HelloReply
                .newBuilder()
                .setProtocol(1)
                .setDaemonVersion("test")
                .addAllCapabilities(listOf("routes", "dns"))
                .build()
    }

    @Test
    fun connectsToAUnixSocketAndCompletesAnRpc() {
        if (!System.getProperty("os.name").startsWith("Mac")) return

        val group = KQueueEventLoopGroup()
        server =
            NettyServerBuilder
                .forAddress(DomainSocketAddress(socketPath.toFile()))
                .channelType(KQueueServerDomainSocketChannel::class.java)
                .bossEventLoopGroup(group)
                .workerEventLoopGroup(group)
                .addService(HelloOnly())
                .build()
                .start()

        val channel = DaemonChannel.open(socketPath)
        try {
            val reply =
                runBlocking {
                    DaemonGrpcKt.DaemonCoroutineStub(channel).hello(HelloRequest.getDefaultInstance())
                }
            assertEquals(1, reply.protocol)
            assertEquals(listOf("routes", "dns"), reply.capabilitiesList)
        } finally {
            channel.shutdownNow()
        }
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonChannelTest*'`
Expected: FAIL with `Unresolved reference: DaemonChannel`.

- [ ] **Step 3: Write the implementation**

`DaemonChannel.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.netty.NettyChannelBuilder
import io.netty.channel.kqueue.KQueueDomainSocketChannel
import io.netty.channel.kqueue.KQueueEventLoopGroup
import io.netty.channel.unix.DomainSocketAddress
import java.nio.file.Path

/**
 * Builds a gRPC channel over a Unix domain socket on macOS.
 *
 * Hand-built rather than `ManagedChannelBuilder.forTarget("unix://…")`
 * because grpc-java's `UdsNettyChannelProvider` reports itself available
 * only when Netty's *epoll* channel type loaded — it is inert on macOS, so
 * a `unix://` target resolves and then never connects. kqueue is the Apple
 * equivalent and has to be named explicitly.
 *
 * `usePlaintext` is not a weakening: a Unix socket has no network hop to
 * protect, and the daemon authenticates by the socket's peer credentials
 * rather than by TLS. Adding TLS here would secure nothing and add a
 * certificate to manage.
 */
object DaemonChannel {
    fun open(socketPath: Path): ManagedChannel {
        val group = KQueueEventLoopGroup()
        return NettyChannelBuilder
            .forAddress(DomainSocketAddress(socketPath.toFile()))
            .eventLoopGroup(group)
            .channelType(KQueueDomainSocketChannel::class.java)
            .usePlaintext()
            .build()
    }
}
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonChannelTest*'`
Expected: PASS on macOS.

**If it fails to connect**, stop and report rather than working around it. The spec names this as the risk with no fallback; the alternative is a different design, not a patch.

- [ ] **Step 5: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannel.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannelTest.kt
git commit -m "feat(desktop): build a gRPC channel over a Unix socket with kqueue"
```

---

### Task 3: `DaemonClient` — typed calls and typed failures

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonClient.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonFailure.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonClientTest.kt`

**Interfaces:**
- Consumes: `DaemonChannel.open`, generated stubs.
- Produces:
  - `class DaemonFailure(val kind: Kind, message: String, cause: Throwable?) : Exception(message, cause)` with `enum class Kind { ALREADY_RUNNING, NOT_RUNNING, INVALID_CONFIG, DEVICE, NETWORK, UNAUTHORIZED, UNAVAILABLE, INTERNAL }` and `companion object { fun from(e: StatusException): DaemonFailure }`
  - `class DaemonClient(private val channel: ManagedChannel)` with `suspend fun hello(): HelloReply`, `suspend fun start(yaml: String, exclude: List<String>, dns: List<String>)`, `suspend fun stop(): StopReply.Outcome`, `suspend fun status(): Status`, `fun watchStatus(): Flow<Status>`, `fun watchStats(intervalMs: Int): Flow<Stats>`, `fun close()`

- [ ] **Step 1: Write the failing test**

`DaemonClientTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.Status as GrpcStatus
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DaemonClientTest {
    private val name = InProcessServerBuilder.generateName()
    private var service: DaemonGrpcKt.DaemonCoroutineImplBase = Unimplemented()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(object : DaemonGrpcKt.DaemonCoroutineImplBase() {
                override suspend fun start(request: StartRequest) = service.start(request)

                override suspend fun getStatus(request: StatusRequest) = service.getStatus(request)

                override fun watchStatus(request: StatusRequest): Flow<Status> = service.watchStatus(request)
            })
            .build()
            .start()
    private val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    private val client = DaemonClient(channel)

    private open class Unimplemented : DaemonGrpcKt.DaemonCoroutineImplBase()

    @AfterTest
    fun cleanUp() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun startSendsYamlExcludeAndDns() =
        runTest {
            var seen: StartRequest? = null
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply {
                        seen = request
                        return StartReply.getDefaultInstance()
                    }
                }

            client.start("- device_fd: 0", listOf("203.0.113.7"), listOf("1.1.1.1"))

            assertEquals("- device_fd: 0", seen?.yaml)
            assertEquals(listOf("203.0.113.7"), seen?.excludeList)
            assertEquals(listOf("1.1.1.1"), seen?.dnsList)
        }

    @Test
    fun anAlreadyExistsBecomesAlreadyRunning() =
        runTest {
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply =
                        throw StatusException(GrpcStatus.ALREADY_EXISTS.withDescription("a session exists"))
                }

            val failure = assertFailsWith<DaemonFailure> { client.start("x", emptyList(), emptyList()) }
            assertEquals(DaemonFailure.Kind.ALREADY_RUNNING, failure.kind)
        }

    @Test
    fun anInvalidArgumentKeepsTheDaemonsOwnMessage() =
        runTest {
            service =
                object : Unimplemented() {
                    override suspend fun start(request: StartRequest): StartReply =
                        throw StatusException(
                            GrpcStatus.INVALID_ARGUMENT.withDescription("TUN: fake_ip requires udp_enabled"),
                        )
                }

            val failure = assertFailsWith<DaemonFailure> { client.start("x", emptyList(), emptyList()) }
            assertEquals(DaemonFailure.Kind.INVALID_CONFIG, failure.kind)
            assertEquals("TUN: fake_ip requires udp_enabled", failure.message)
        }

    @Test
    fun watchStatusYieldsEveryTransition() =
        runTest {
            service =
                object : Unimplemented() {
                    override fun watchStatus(request: StatusRequest): Flow<Status> =
                        flowOf(
                            Status.newBuilder().setState(Status.State.STARTING).build(),
                            Status.newBuilder().setState(Status.State.RUNNING).setInterface("utun4").build(),
                        )
                }

            val seen = client.watchStatus().toList()

            assertEquals(listOf(Status.State.STARTING, Status.State.RUNNING), seen.map { it.state })
            assertEquals("utun4", seen[1].interface_)
        }
}
```

Note: protobuf's Kotlin generator escapes the reserved word `interface` as `interface_`. If codegen produced a different accessor, use what Task 1's generated source shows.

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonClientTest*'`
Expected: FAIL with `Unresolved reference: DaemonClient`.

- [ ] **Step 3: Write `DaemonFailure.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.Status
import io.grpc.StatusException

/**
 * A daemon call that failed, classified so the UI can say something useful.
 *
 * The daemon's own message is preserved for [Kind.INVALID_CONFIG] because it
 * is shoes' parse or validation error verbatim — the most useful sentence
 * available and one this app could not reconstruct.
 */
class DaemonFailure(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind {
        ALREADY_RUNNING,
        NOT_RUNNING,
        INVALID_CONFIG,
        DEVICE,
        NETWORK,
        UNAUTHORIZED,
        UNAVAILABLE,
        INTERNAL,
    }

    companion object {
        fun from(e: StatusException): DaemonFailure {
            val description = e.status.description.orEmpty()
            val kind =
                when (e.status.code) {
                    Status.Code.ALREADY_EXISTS -> Kind.ALREADY_RUNNING
                    Status.Code.NOT_FOUND -> Kind.NOT_RUNNING
                    Status.Code.INVALID_ARGUMENT -> Kind.INVALID_CONFIG
                    Status.Code.FAILED_PRECONDITION -> Kind.DEVICE
                    Status.Code.UNAVAILABLE -> Kind.UNAVAILABLE
                    Status.Code.PERMISSION_DENIED -> Kind.UNAUTHORIZED
                    else -> Kind.INTERNAL
                }
            val message =
                when (kind) {
                    Kind.INVALID_CONFIG -> description
                    Kind.ALREADY_RUNNING -> "A tunnel is already running."
                    Kind.NOT_RUNNING -> "No tunnel is running."
                    Kind.DEVICE -> "Could not create the network interface."
                    Kind.NETWORK -> "Could not configure routes or DNS."
                    Kind.UNAUTHORIZED -> "This account is not allowed to control the VPN daemon."
                    Kind.UNAVAILABLE -> "The VPN daemon is not reachable."
                    Kind.INTERNAL -> description.ifBlank { "The VPN daemon reported an internal error." }
                }
            return DaemonFailure(kind, message, e)
        }
    }
}
```

- [ ] **Step 4: Write `DaemonClient.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.StatusException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import shoes.daemon.v1.StopReply
import shoes.daemon.v1.StopRequest

private const val CLIENT_NAME = "KVN"

/**
 * The daemon's seven RPCs as suspend functions and flows, with every
 * [StatusException] turned into a [DaemonFailure].
 *
 * Owns nothing but the stub: the channel's lifetime is the caller's, because
 * the engine reconnects without rebuilding this object.
 */
class DaemonClient(
    private val channel: ManagedChannel,
) {
    private val stub = DaemonGrpcKt.DaemonCoroutineStub(channel)

    suspend fun hello(): HelloReply =
        call {
            stub.hello(
                HelloRequest
                    .newBuilder()
                    .setClient(CLIENT_NAME)
                    .setClientVersion(appVersion())
                    .build(),
            )
        }

    suspend fun start(
        yaml: String,
        exclude: List<String>,
        dns: List<String>,
    ) {
        call {
            stub.start(
                StartRequest
                    .newBuilder()
                    .setYaml(yaml)
                    .addAllExclude(exclude)
                    .addAllDns(dns)
                    .build(),
            )
        }
    }

    suspend fun stop(): StopReply.Outcome = call { stub.stop(StopRequest.getDefaultInstance()).outcome }

    suspend fun status(): Status = call { stub.getStatus(StatusRequest.getDefaultInstance()) }

    fun watchStatus(): Flow<Status> =
        stub
            .watchStatus(StatusRequest.getDefaultInstance())
            .catch { throw asFailure(it) }

    fun watchStats(intervalMs: Int): Flow<Stats> =
        stub
            .watchStats(StatsRequest.newBuilder().setIntervalMs(intervalMs).build())
            .catch { throw asFailure(it) }

    fun close() {
        channel.shutdownNow()
    }

    private suspend fun <T> call(body: suspend () -> T): T =
        try {
            body()
        } catch (e: StatusException) {
            throw DaemonFailure.from(e)
        }

    private fun asFailure(t: Throwable): Throwable = if (t is StatusException) DaemonFailure.from(t) else t

    private fun appVersion(): String = javaClass.`package`?.implementationVersion ?: "dev"
}
```

- [ ] **Step 5: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonClientTest*'`
Expected: PASS, four tests.

- [ ] **Step 6: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonClientTest.kt
git commit -m "feat(desktop): type the daemon's calls and its failures"
```

---

### Task 4: IPv4 preference in the desktop resolver

**Files:**
- Modify: `shared/src/desktopMain/kotlin/com/github/kvn/engine/HostResolver.kt`
- Test: `shared/src/desktopTest/kotlin/com/github/kvn/engine/HostResolverTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `internal actual suspend fun resolveHost(host: String): String`, unchanged signature, now preferring an IPv4 answer.

- [ ] **Step 1: Write the failing test**

Create `shared/src/desktopTest/kotlin/com/github/kvn/engine/HostResolverTest.kt`:

```kotlin
package com.github.kvn.engine

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The daemon refuses an IPv6 address in `exclude`, so a host that resolves
 * to both families must yield the v4 one. `localhost` is the only name that
 * is dual-stack on every developer machine without a network round trip.
 */
class HostResolverTest {
    @Test
    fun prefersIpv4ForADualStackName() =
        runTest {
            val resolved = resolveHost("localhost")
            assertFalse(':' in resolved, "expected an IPv4 literal, got $resolved")
        }

    @Test
    fun passesAnIpv4LiteralThrough() =
        runTest {
            assertEquals("203.0.113.7", resolveHost("203.0.113.7"))
        }

    @Test
    fun returnsTheInputWhenResolutionFails() =
        runTest {
            val name = "no-such-host.invalid"
            assertEquals(name, resolveHost(name))
        }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :shared:desktopTest --tests '*HostResolverTest*'`
Expected: `prefersIpv4ForADualStackName` FAILS on a machine whose resolver returns `::1` first. If it passes by luck of ordering, the change is still required — `InetAddress.getByName` gives no ordering guarantee.

- [ ] **Step 3: Write the implementation**

Replace the body of `HostResolver.kt`:

```kotlin
package com.github.kvn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Resolves [host], preferring IPv4.
 *
 * The preference is not cosmetic. The desktop daemon rejects `::/1` and
 * `8000::/1` for the life of a session and refuses an IPv6 address in
 * `exclude`, so a AAAA answer here would produce a tunnel whose own proxy
 * address is unroutable. `getByName` returns whatever the system resolver
 * ranks first, which on a dual-stack host is usually the v6 address.
 *
 * Falls back to [host] unchanged on failure, so a literal or an
 * already-resolved address passes through and a lookup failure surfaces
 * later, where there is a user-visible error to attach it to.
 */
@Suppress("InjectDispatcher")
internal actual suspend fun resolveHost(host: String): String =
    runCatching {
        // InetAddress.getAllByName is blocking — do it off the caller's thread.
        withContext(Dispatchers.Default) {
            val all = InetAddress.getAllByName(host)
            val chosen = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
            chosen?.hostAddress ?: host
        }
    }.getOrElse { host }
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :shared:desktopTest --tests '*HostResolverTest*'`
Expected: PASS, three tests.

- [ ] **Step 5: Confirm the Android actual is untouched**

Run: `git status --short shared/src/androidMain`
Expected: no output. Android resolves for its own reasons and must not change.

- [ ] **Step 6: Commit**

```bash
git add shared/src/desktopMain shared/src/desktopTest
git commit -m "fix(desktop): prefer IPv4 when resolving, since the daemon rejects v6"
```

---

### Task 5: `currentState()` on the engine seam, and controller reconciliation

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopEngine.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/SimulatedEngine.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`

**Interfaces:**
- Consumes: nothing new.
- Produces: `suspend fun DesktopEngine.currentState(): EngineState?` and `data class EngineState(val running: Boolean, val uploadBytes: Long, val downloadBytes: Long)`.

- [ ] **Step 1: Write the failing test**

Append to `DesktopVpnControllerTest.kt` (and add `EngineState` to the `FakeEngine` in that file — give it `var current: EngineState? = null` and `override suspend fun currentState() = current`):

```kotlin
    @Test
    fun adoptsARunningSessionOnConstruction() =
        runTest {
            engine.current = EngineState(running = true, uploadBytes = 12, downloadBytes = 34)

            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            runCurrent()

            assertEquals(VpnState.Connected(uploadBytes = 12, downloadBytes = 34), controller.state.value)
        }

    @Test
    fun staysDisconnectedWhenTheEngineKnowsOfNoSession() =
        runTest {
            engine.current = null

            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            runCurrent()

            assertEquals(VpnState.Disconnected, controller.state.value)
        }
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DesktopVpnControllerTest*'`
Expected: FAIL with `Unresolved reference: EngineState`.

- [ ] **Step 3: Add `EngineState` and `currentState()` to `DesktopEngine.kt`**

Add to the interface, with its KDoc:

```kotlin
    /**
     * What the engine already knows about a session, or null when it cannot
     * say.
     *
     * Exists because a real engine outlives this process: the daemon owns the
     * tunnel, so a relaunched app must ask rather than assume it starts
     * disconnected. An engine with no such notion returns null and the
     * controller stays [com.github.kvn.engine.VpnState.Disconnected].
     */
    suspend fun currentState(): EngineState? = null
```

And beside `EngineEvent`:

```kotlin
/**
 * A session the engine already has, as seen at construction.
 *
 * Deliberately not an [EngineEvent]: events describe transitions this
 * process witnessed, and adopting a session is neither a transition nor
 * something we saw happen.
 */
data class EngineState(
    val running: Boolean,
    val uploadBytes: Long,
    val downloadBytes: Long,
)
```

`SimulatedEngine` needs no change — it inherits the default `null`. Add a comment there saying so:

```kotlin
    // currentState() is inherited as null: a simulation has no session that
    // outlives the process, so there is never anything to adopt.
```

- [ ] **Step 4: Reconcile in the controller's `init`**

In `DesktopVpnController`, inside `init { }`, after the existing event-collection launch:

```kotlin
        // Ask the engine what it already has. A real engine's session
        // outlives this process, so starting at Disconnected unconditionally
        // would show "off" over a live tunnel. A failure here is not an
        // error state: it means we could not ask, and Disconnected is the
        // honest thing to show until the user acts.
        scope.launch {
            val existing = runCatching { engine.currentState() }.getOrNull()
            if (existing != null && existing.running && _state.value == VpnState.Disconnected) {
                engineLog.append("adopted a session already running")
                _state.value =
                    VpnState.Connected(
                        uploadBytes = existing.uploadBytes,
                        downloadBytes = existing.downloadBytes,
                    )
            }
        }
```

The `_state.value == VpnState.Disconnected` guard matters: the user can press Connect before this coroutine runs, and an adoption must not clobber a newer `Connecting`.

- [ ] **Step 5: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DesktopVpnControllerTest*'`
Expected: PASS, all tests including the pre-existing ones.

- [ ] **Step 6: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn desktopApp/src/test
git commit -m "feat(desktop): adopt a session the engine already has"
```

---

### Task 6: Drop `dns-servers.txt`

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopPaths.kt`
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopPathsTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `DesktopPaths` without `dnsServers` or `DNS_SERVERS`.

- [ ] **Step 1: Change the test first**

In `DesktopVpnControllerTest.kt`, delete the assertion on `paths.dnsServers` inside `startWritesTheFilesAndReachesConnectedOnRunning` (the `assertEquals(DnsChoice.Preset(...).advertisedIps()...)` block and the now-unused `advertisedIps` import), and add:

```kotlin
    @Test
    fun writesOnlyTheConfigFile() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Cloudflare))
            runCurrent()

            val names = SystemFileSystem.list(root).map { it.name }.toSet()
            assertTrue(DesktopPaths.CONFIG_YAML in names, "$names")
            assertFalse("dns-servers.txt" in names, "the daemon takes resolvers in the request: $names")
        }
```

In `DesktopPathsTest.kt`, delete any assertion naming `dnsServers`.

- [ ] **Step 2: Run to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DesktopVpnControllerTest*'`
Expected: FAIL — `dns-servers.txt` is still written.

- [ ] **Step 3: Remove the field and the write**

In `DesktopPaths.kt`, delete the `dnsServers` property and the `DNS_SERVERS` constant.

In `DesktopVpnController.prepare`, delete the second `writeAtomically` line so the body reads:

```kotlin
        runCatching {
            val config = parseShareLink(shareLink)
            requirePortHoppingHasLiteralIp(config)
            val yaml = ShoesConfigGenerator.generate(config, tunFd = 0, dns = dns)
            // Written for diagnosis only. The daemon takes the YAML in the
            // Start request; this file is what a user can paste into a bug
            // report, and the only thing that makes a rejected config
            // readable after the fact. It carries credentials, so the
            // directory stays owner-only.
            writeAtomically(paths.configYaml, yaml)
            config
        }
```

- [ ] **Step 4: Run to verify it passes**

Run: `./gradlew :desktopApp:test`
Expected: PASS, whole module.

- [ ] **Step 5: Commit**

```bash
git add desktopApp/src
git commit -m "refactor(desktop): drop dns-servers.txt, the daemon takes resolvers in the request"
```

---

### Task 7: `ShoesDaemonEngine`

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngine.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngineTest.kt`

**Interfaces:**
- Consumes: `DaemonClient`, `DaemonFailure`, `DesktopEngine`, `EngineEvent`, `EngineState`, `DesktopPaths`.
- Produces:
  - `data class SessionRequest(val excludeAddress: String, val dnsServers: List<String>)` in `DesktopEngine.kt`
  - the widened `suspend fun DesktopEngine.start(paths: DesktopPaths, session: SessionRequest)`
  - `class ShoesDaemonEngine(private val client: DaemonClient, private val scope: CoroutineScope, private val statsIntervalMs: Int = 1000) : DesktopEngine`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.github.kvn.desktopApp.daemon

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import kotlinx.io.files.SystemTemporaryDirectory
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.StartReply
import shoes.daemon.v1.StartRequest
import shoes.daemon.v1.Stats
import shoes.daemon.v1.StatsRequest
import shoes.daemon.v1.Status
import shoes.daemon.v1.StatusRequest
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShoesDaemonEngineTest {
    private val statuses = MutableSharedFlow<Status>(extraBufferCapacity = 8)
    private var startRequest: StartRequest? = null
    private val name = InProcessServerBuilder.generateName()
    private val server =
        InProcessServerBuilder
            .forName(name)
            .directExecutor()
            .addService(
                object : DaemonGrpcKt.DaemonCoroutineImplBase() {
                    override suspend fun start(request: StartRequest): StartReply {
                        startRequest = request
                        return StartReply.getDefaultInstance()
                    }

                    override fun watchStatus(request: StatusRequest): Flow<Status> = statuses

                    override fun watchStats(request: StatsRequest): Flow<Stats> = emptyFlow()

                    override suspend fun getStatus(request: StatusRequest): Status =
                        Status
                            .newBuilder()
                            .setState(Status.State.RUNNING)
                            .setUploadBytes(7)
                            .setDownloadBytes(9)
                            .build()
                },
            ).build()
            .start()
    private val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
    private val paths = DesktopPaths(Path(SystemTemporaryDirectory, "kvn-eng-${Random.nextInt()}")).ensureExists()

    private fun session() = SessionRequest(excludeAddress = "203.0.113.7", dnsServers = listOf("1.1.1.1"))

    @AfterTest
    fun cleanUp() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun sendsTheServerAddressAsAnExclusionAndTheResolvers() =
        runTest {
            SystemFileSystem.sink(paths.configYaml).buffered().use { it.writeString("- device_fd: 0\n") }
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

            engine.start(paths, SessionRequest("203.0.113.7", listOf("1.1.1.1", "1.0.0.1")))
            runCurrent()

            assertEquals(listOf("203.0.113.7"), startRequest?.excludeList)
            assertEquals(listOf("1.1.1.1", "1.0.0.1"), startRequest?.dnsList)
        }

    @Test
    fun runningBecomesARunningEvent() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            runCurrent()

            engine.start(paths, session())
            statuses.emit(Status.newBuilder().setState(Status.State.RUNNING).build())
            runCurrent()

            assertTrue(seen.contains(EngineEvent.Running), "$seen")
        }

    @Test
    fun aRequestedStopIsNotADeath() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            runCurrent()

            engine.start(paths, session())
            statuses.emit(
                Status.newBuilder().setState(Status.State.STOPPED).setReason("requested").build(),
            )
            runCurrent()

            assertTrue(seen.none { it is EngineEvent.Died }, "$seen")
        }

    @Test
    fun aStopWithAReasonIsADeath() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.toList(seen) }
            runCurrent()

            engine.start(paths, session())
            statuses.emit(
                Status.newBuilder().setState(Status.State.STOPPED).setReason("handshake failed").build(),
            )
            runCurrent()

            assertEquals(EngineEvent.Died("handshake failed"), seen.last())
        }

    @Test
    fun currentStateReportsARunningSession() =
        runTest {
            val engine = ShoesDaemonEngine(DaemonClient(channel), backgroundScope)

            val state = engine.currentState()

            assertEquals(true, state?.running)
            assertEquals(7L, state?.uploadBytes)
            assertEquals(9L, state?.downloadBytes)
        }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*ShoesDaemonEngineTest*'`
Expected: FAIL with `Unresolved reference: ShoesDaemonEngine`.

- [ ] **Step 3: Add `SessionRequest` and widen the seam's `start`**

In `desktopApp/.../vpn/DesktopEngine.kt`, beside `EngineState`:

```kotlin
/**
 * What a session needs that the config document cannot carry.
 *
 * [excludeAddress] is the proxy server's literal IPv4 address, resolved by
 * the controller. The daemon installs a host route for it via the pre-tunnel
 * gateway; without that, the proxy's own connection routes into the tunnel
 * it is carrying. IPv4 only — the daemon refuses v6 here, because it rejects
 * `::/1` and `8000::/1` for the life of a session.
 *
 * [dnsServers] are advertised to the host as the tunnel's resolvers.
 */
data class SessionRequest(
    val excludeAddress: String,
    val dnsServers: List<String>,
)
```

Change the interface method to take it:

```kotlin
    suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    )
```

`SimulatedEngine.start` gains the parameter and ignores it:

```kotlin
    /** The simulation reads neither argument; a real engine's start is entirely about them. */
    override suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    ) {
```

`DesktopVpnController` will not compile until Task 8 supplies a
`SessionRequest`. To keep this task's deliverable independently testable,
pass a placeholder there **in this task only** and replace it in Task 8:

```kotlin
                runCatching { engine.start(paths, SessionRequest(prepared.host, dns.advertisedIps())) }
```

That sends the unresolved host, which the daemon would refuse. Task 8
resolves it. Nothing ships between the two tasks.

- [ ] **Step 4: Write `ShoesDaemonEngine`**

```kotlin
package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import com.github.kvn.desktopApp.vpn.DesktopEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineEvent
import com.github.kvn.desktopApp.vpn.EngineState
import com.github.kvn.desktopApp.vpn.SessionRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import shoes.daemon.v1.Status

private const val EVENT_BUFFER = 16
private const val REQUESTED = "requested"
private val log = Logger.withTag("KVN/Desktop/Daemon")

/**
 * A [DesktopEngine] over the `shoesd` privileged daemon.
 *
 * The daemon reports four states and this seam has three events, so two of
 * them map to nothing: `STARTING` and `STOPPING` are intervals the
 * controller is already showing as Connecting and Disconnecting, and
 * re-announcing them would be noise. `STOPPED` splits on its reason — a
 * requested stop is not a death, and only the other kind becomes
 * [EngineEvent.Died].
 */
class ShoesDaemonEngine(
    private val client: DaemonClient,
    private val scope: CoroutineScope,
    private val statsIntervalMs: Int = DEFAULT_STATS_INTERVAL_MS,
) : DesktopEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: Flow<EngineEvent> = _events.asSharedFlow()

    private var watchers: Job? = null

    override suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    ) {
        watchers?.cancelAndJoin()
        val yaml = SystemFileSystem.source(paths.configYaml).buffered().use { it.readString() }
        client.start(
            yaml = yaml,
            exclude = listOf(session.excludeAddress),
            dns = session.dnsServers,
        )
        watchers = scope.launch { watch() }
    }

    override suspend fun stop() {
        // The watchers come down first so the STOPPED this produces is not
        // reported as a death by our own status stream.
        watchers?.cancelAndJoin()
        watchers = null
        client.stop()
    }

    override suspend fun currentState(): EngineState? =
        runCatching {
            val status = client.status()
            EngineState(
                running = status.state == Status.State.RUNNING,
                uploadBytes = status.uploadBytes,
                downloadBytes = status.downloadBytes,
            )
        }.onFailure { log.w(it) { "Could not ask the daemon for its state" } }.getOrNull()

    private suspend fun watch() {
        scope.launch {
            client.watchStats(statsIntervalMs).collect { stats ->
                _events.emit(
                    EngineEvent.Traffic(
                        uploadBytes = stats.uploadBytes,
                        downloadBytes = stats.downloadBytes,
                    ),
                )
            }
        }
        client.watchStatus().collect { status ->
            when (status.state) {
                Status.State.RUNNING -> _events.emit(EngineEvent.Running)
                Status.State.STOPPED ->
                    if (status.reason != REQUESTED && status.reason.isNotBlank()) {
                        _events.emit(EngineEvent.Died(status.reason))
                    }
                else -> Unit
            }
        }
    }

    private companion object {
        const val DEFAULT_STATS_INTERVAL_MS = 1000
    }
}
```

- [ ] **Step 5: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*ShoesDaemonEngineTest*'`
Expected: PASS, five tests.

- [ ] **Step 6: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngine.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ShoesDaemonEngineTest.kt
git commit -m "feat(desktop): map the daemon's four states onto the engine seam"
```

---

### Task 8: Resolve the server address in the controller

Task 7 left `DesktopVpnController` sending the unresolved host. The daemon
wants the literal its route will name, and it refuses IPv6, so the controller
resolves first.

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnController.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/vpn/DesktopVpnControllerTest.kt`

**Interfaces:**
- Consumes: `SessionRequest` (Task 7), `resolveHost` (Task 4).
- Produces: no new types. `FakeEngine` in the controller test records the
  `SessionRequest` it was started with.

- [ ] **Step 1: Write the failing test**

Give `FakeEngine` a `var lastSession: SessionRequest? = null` assigned in its
`start`, then add:

```kotlin
    @Test
    fun sendsAResolvedLiteralRatherThanTheHostname() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            // The link names localhost, which resolves without a network.
            controller.start(
                "vless://00000000-0000-0000-0000-000000000000@localhost:443?security=tls&sni=example.com",
                DnsChoice.Preset(DnsProvider.Cloudflare),
            )
            runCurrent()

            val sent = engine.lastSession
            assertNotNull(sent)
            assertNotEquals("localhost", sent.excludeAddress, "the daemon needs a literal, not a name")
            assertFalse(':' in sent.excludeAddress, "IPv6 is refused by the daemon: ${sent.excludeAddress}")
        }

    @Test
    fun sendsTheChosenResolvers() =
        runTest {
            val controller = DesktopVpnController(engine, paths, log, backgroundScope)
            controller.start(VLESS, DnsChoice.Preset(DnsProvider.Quad9))
            runCurrent()

            assertEquals(
                DnsChoice.Preset(DnsProvider.Quad9).advertisedIps(),
                engine.lastSession?.dnsServers,
            )
        }
```

Add `kotlin.test.assertNotNull` and `kotlin.test.assertNotEquals` to the
imports, and restore `advertisedIps` if Task 6 removed it.

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DesktopVpnControllerTest*'`
Expected: FAIL — `sendsAResolvedLiteralRatherThanTheHostname` gets
`localhost` back, because Task 7's placeholder passes `prepared.host`
unchanged.

- [ ] **Step 3: Resolve inside the launched coroutine**

In `DesktopVpnController.start`, replace the placeholder from Task 7. The
resolution is suspending, so it happens inside the launch and before the
lock:

```kotlin
        scope.launch {
            // Resolved before the lock, not inside it: a DNS lookup can take
            // seconds, and holding the engine lock across it would make a
            // queued stop wait on the network. The daemon refuses a hostname
            // here — it wants the literal its host route will name.
            val session =
                SessionRequest(
                    excludeAddress = resolveHostForDesktop(prepared.host),
                    dnsServers = dns.advertisedIps(),
                )
            engineLock.withLock {
                if (requestGeneration.get() != myGeneration) {
                    engineLog.append("start skipped — superseded by a later request")
                    return@withLock
                }
                runCatching { engine.start(paths, session) }
                    .onFailure { failure ->
                        log.e(failure) { "Engine failed to start" }
                        engineLog.append("engine failed to start: ${failure.message}")
                        _state.value = VpnState.Error("Failed to start: ${failure.message}", failure)
                    }
            }
        }
```

- [ ] **Step 4: Expose the resolver to `desktopApp`**

`resolveHost` is `internal` to `com.github.kvn.engine` in `shared`, so it is
not visible from `desktopApp`. Add a public wrapper in
`shared/src/desktopMain/kotlin/com/github/kvn/engine/DesktopHostResolver.kt`
rather than widening the internal one:

```kotlin
package com.github.kvn.engine

/**
 * [resolveHost] for callers outside this module.
 *
 * A wrapper rather than making `resolveHost` public: it is an `expect`/`actual`
 * pair whose other actuals are internal on purpose, and widening one platform's
 * visibility would make the declarations disagree. Desktop needs it because the
 * privileged daemon takes a literal address, which no other platform's
 * controller has to supply.
 */
suspend fun resolveHostForDesktop(host: String): String = resolveHost(host)
```

Import it in the controller:

```kotlin
import com.github.kvn.engine.resolveHostForDesktop
```

- [ ] **Step 5: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DesktopVpnControllerTest*'`
Expected: PASS, all controller tests.

- [ ] **Step 6: Run the module and the shared desktop target**

Run: `./gradlew :desktopApp:test :shared:desktopTest`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add desktopApp/src shared/src/desktopMain
git commit -m "feat(desktop): resolve the proxy address before starting a session"
```

---

### Task 9: Fetch and bundle the daemon binary

**Files:**
- Modify: `build-logic/src/main/kotlin/com/github/kvn/gradle/ShoesBinaryPlugin.kt`
- Modify: `desktopApp/build.gradle.kts`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonPaths.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: Gradle task `downloadShoesDaemon`; `object DaemonPaths { val socket: java.nio.file.Path; fun bundledBinary(): java.nio.file.Path? }`.

- [ ] **Step 1: Register the download task**

In `ShoesBinaryPlugin.apply`, after the existing registration:

```kotlin
        // The daemon ships as its own asset rather than inside
        // shoes-macos-arm64.tar.gz: different feature set, different build,
        // and the CLI's consumers should not silently start receiving a root
        // daemon. Unpacked, unlike the AAR, because the tarball holds a bare
        // executable.
        project.tasks.register("downloadShoesDaemon", DownloadShoesAssetTask::class.java) {
            group = "shoes"
            description = "Download the shoesd macOS daemon from GitHub releases → desktopApp/daemon/"
            repo.set(ext.repo)
            version.set(ext.shoesVersion)
            assetName.set("shoesd-macos-arm64.tar.gz")
            unpack.set(true)
            cacheDir.set(downloadCache)
            installDir.set(rootDir.resolve("desktopApp/daemon"))
        }
```

- [ ] **Step 2: Package it and gitignore it**

In `desktopApp/build.gradle.kts`, inside `nativeDistributions { }`:

```kotlin
            // The daemon rides inside the app so an installed KVN is
            // self-contained. It is not executed from here — `shoesd install`
            // copies it to a root-owned path, because a root daemon running
            // from a user-writable bundle is a privilege escalation.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("daemon"))
```

Append to `.gitignore`:

```
desktopApp/daemon/
```

- [ ] **Step 3: Write the failing test**

```kotlin
package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DaemonPathsTest {
    @Test
    fun theSocketIsWhereTheDaemonBindsIt() {
        assertEquals("/var/run/shoesd.sock", DaemonPaths.socket.toString())
    }

    @Test
    fun theBundledBinaryIsNamedShoesd() {
        // Null off a packaged run; the name is what matters when it is not.
        val binary = DaemonPaths.bundledBinary()
        if (binary != null) assertTrue(binary.endsWith("shoesd"), "$binary")
    }
}
```

- [ ] **Step 4: Run to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonPathsTest*'`
Expected: FAIL with `Unresolved reference: DaemonPaths`.

- [ ] **Step 5: Write `DaemonPaths.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

private const val SOCKET_PATH = "/var/run/shoesd.sock"
private const val RESOURCES_PROPERTY = "compose.application.resources.dir"
private const val BINARY_NAME = "shoesd"

/**
 * Where the daemon's socket is, and where its binary rides.
 *
 * The socket path is the daemon's own default — it binds it itself rather
 * than taking it from launchd, so this is a constant on both sides and a
 * mismatch is a connection failure, not a silent fallback.
 */
object DaemonPaths {
    val socket: Path = Paths.get(SOCKET_PATH)

    /**
     * The bundled `shoesd`, or null when running from a development build
     * where Compose sets no resources directory.
     *
     * Never executed from this path: `shoesd install` copies it somewhere
     * root-owned first.
     */
    fun bundledBinary(): Path? {
        val dir = System.getProperty(RESOURCES_PROPERTY) ?: return null
        val binary = Paths.get(dir).resolve(BINARY_NAME)
        return binary.takeIf { Files.isRegularFile(it) }
    }
}
```

- [ ] **Step 6: Run to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonPathsTest*'`
Expected: PASS.

- [ ] **Step 7: Verify the download task exists**

Run: `./gradlew tasks --group shoes`
Expected: both `downloadShoesAndroid` and `downloadShoesDaemon` listed. Do not run `downloadShoesDaemon` yet — no release ships the asset until the shoes pull request merges. It will fail with a 404, which is correct.

- [ ] **Step 8: Commit**

```bash
git add build-logic desktopApp/build.gradle.kts .gitignore \
        desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonPaths.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt
git commit -m "build(desktop): fetch and bundle the shoesd daemon"
```

---

### Task 10: Install the daemon from the app

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstaller.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstallerTest.kt`

**Interfaces:**
- Consumes: `DaemonPaths`.
- Produces: `class DaemonInstaller(private val runner: (List<String>) -> Int = ::runProcess)` with `fun isInstalled(): Boolean`, `suspend fun install(): Result<Unit>`, and `internal fun osascriptCommand(binary: Path): List<String>`.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.github.kvn.desktopApp.daemon

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DaemonInstallerTest {
    @Test
    fun theCommandElevatesAndNamesTheBinaryAbsolutely() {
        val command = DaemonInstaller().osascriptCommand(Paths.get("/Applications/KVN.app/resources/shoesd"))

        assertEquals("osascript", command[0])
        assertEquals("-e", command[1])
        val script = command[2]
        assertTrue("with administrator privileges" in script, script)
        assertTrue("/Applications/KVN.app/resources/shoesd" in script, script)
        assertTrue(script.startsWith("do shell script"), script)
    }

    @Test
    fun aPathWithAQuoteCannotEscapeTheScript() {
        // Not a user-supplied value today — it is our own bundle path — but a
        // quote reaching an osascript string is a shell injection, so the
        // quoting is asserted rather than assumed.
        val command = DaemonInstaller().osascriptCommand(Paths.get("""/tmp/we"ird/shoesd"""))
        val script = command[2]

        assertFalse(Regex("""[^\\]"we""").containsMatchIn(script), script)
    }
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonInstallerTest*'`
Expected: FAIL with `Unresolved reference: DaemonInstaller`.

- [ ] **Step 3: Add `SessionRequest` and widen the seam's `start`**

In `desktopApp/.../vpn/DesktopEngine.kt`, beside `EngineState`:

```kotlin
/**
 * What a session needs that the config document cannot carry.
 *
 * [excludeAddress] is the proxy server's literal IPv4 address, resolved by
 * the controller. The daemon installs a host route for it via the pre-tunnel
 * gateway; without that, the proxy's own connection routes into the tunnel
 * it is carrying. IPv4 only — the daemon refuses v6 here, because it rejects
 * `::/1` and `8000::/1` for the life of a session.
 *
 * [dnsServers] are advertised to the host as the tunnel's resolvers.
 */
data class SessionRequest(
    val excludeAddress: String,
    val dnsServers: List<String>,
)
```

Change the interface method to take it:

```kotlin
    suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    )
```

`SimulatedEngine.start` gains the parameter and ignores it:

```kotlin
    /** The simulation reads neither argument; a real engine's start is entirely about them. */
    override suspend fun start(
        paths: DesktopPaths,
        session: SessionRequest,
    ) {
```

`DesktopVpnController` will not compile until Task 8 supplies a
`SessionRequest`. To keep this task's deliverable independently testable,
pass a placeholder there **in this task only** and replace it in Task 8:

```kotlin
                runCatching { engine.start(paths, SessionRequest(prepared.host, dns.advertisedIps())) }
```

That sends the unresolved host, which the daemon would refuse. Task 8
resolves it. Nothing ships between the two tasks.

- [ ] **Step 4: Write `ShoesDaemonEngine`**

```kotlin
package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

private val log = Logger.withTag("KVN/Desktop/Installer")

/**
 * Installs `shoesd` as a root launchd daemon, once, through the standard
 * macOS administrator dialog.
 *
 * The elevation is `osascript … with administrator privileges`, which is
 * what Clash Verge Rev, Clash Nyanpasu, Mihomo Party and V2rayU all use. The
 * only value interpolated into that script is our own bundled binary's
 * absolute path, and it is quoted; nothing a user typed goes near it.
 *
 * The daemon then copies itself to a root-owned location — it does not run
 * from the app bundle, which a user can write to.
 */
class DaemonInstaller(
    private val runner: (List<String>) -> Int = ::runProcess,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun isInstalled(): Boolean = Files.exists(DaemonPaths.socket)

    suspend fun install(): Result<Unit> =
        withContext(dispatcher) {
            val binary =
                DaemonPaths.bundledBinary()
                    ?: return@withContext Result.failure(
                        IllegalStateException("No bundled daemon: run a packaged build, or install shoesd by hand."),
                    )
            runCatching {
                val code = runner(osascriptCommand(binary))
                // 1 is what osascript returns when the user cancels the
                // password dialog, which is a decision rather than a fault.
                check(code == 0) {
                    if (code == USER_CANCELLED) "Installation cancelled." else "The installer exited with code $code."
                }
            }.onFailure { log.w(it) { "shoesd install failed" } }
        }

    internal fun osascriptCommand(binary: Path): List<String> {
        val quoted = shellQuote(binary.toAbsolutePath().toString())
        // Two layers of quoting: the inner one is the shell's, the outer is
        // AppleScript's. Both are escaped rather than trusted.
        val inner = "$quoted install"
        return listOf("osascript", "-e", """do shell script "${appleScriptQuote(inner)}" with administrator privileges""")
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", """'\''""") + "'"

    private fun appleScriptQuote(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        const val USER_CANCELLED = 1
    }
}

private fun runProcess(command: List<String>): Int =
    ProcessBuilder(command).redirectErrorStream(true).start().waitFor()
```

- [ ] **Step 4: Run to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonInstallerTest*'`
Expected: PASS, two tests.

- [ ] **Step 5: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstaller.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstallerTest.kt
git commit -m "feat(desktop): install the daemon through the administrator dialog"
```

---

### Task 11: Choose the engine at the composition root

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/EngineSelectionTest.kt`

**Interfaces:**
- Consumes: everything above.
- Produces: `internal fun selectEngine(osName: String, socketExists: Boolean, scope: CoroutineScope): DesktopEngine`.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.github.kvn.desktopApp

import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.SimulatedEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * The one place that branches on the operating system. Asserted so that a
 * second branch elsewhere has to argue with a test.
 */
class EngineSelectionTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Test
    fun macOsWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Mac OS X", socketExists = true, scope = scope))
    }

    @Test
    fun macOsWithoutADaemonFallsBackToTheSimulation() {
        assertIs<SimulatedEngine>(selectEngine("Mac OS X", socketExists = false, scope = scope))
    }

    @Test
    fun linuxIsAlwaysSimulated() {
        assertIs<SimulatedEngine>(selectEngine("Linux", socketExists = true, scope = scope))
    }

    @Test
    fun windowsIsAlwaysSimulated() {
        assertIs<SimulatedEngine>(selectEngine("Windows 11", socketExists = true, scope = scope))
    }
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*EngineSelectionTest*'`
Expected: FAIL with `Unresolved reference: selectEngine`.

- [ ] **Step 3: Write the selection function in `Main.kt`**

```kotlin
/**
 * The only place in the app that branches on the operating system.
 *
 * Linux and Windows stay simulated: the daemon's routes-and-DNS arms are
 * unimplemented there and its `capabilities` reply says so, but there is no
 * daemon to ask in the first place. macOS without a socket also falls back,
 * so the app opens and can offer to install rather than failing to start.
 */
internal fun selectEngine(
    osName: String,
    socketExists: Boolean,
    scope: CoroutineScope,
): DesktopEngine =
    if (osName.startsWith("Mac") && socketExists) {
        ShoesDaemonEngine(DaemonClient(DaemonChannel.open(DaemonPaths.socket)), scope)
    } else {
        SimulatedEngine(scope)
    }
```

And in `main()`, replace the engine construction:

```kotlin
    val engine =
        selectEngine(
            osName = System.getProperty("os.name").orEmpty(),
            socketExists = java.nio.file.Files.exists(DaemonPaths.socket),
            scope = scope,
        )
    val controller = DesktopVpnController(engine, paths, EngineLog(store), scope)
```

- [ ] **Step 4: Run to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*EngineSelectionTest*'`
Expected: PASS, four tests.

- [ ] **Step 5: Run the whole gate**

Run: `./gradlew :desktopApp:test :sharedUI:desktopTest :shared:desktopTest ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Confirm the app still launches on the simulation**

Run: `./gradlew :desktopApp:run`
Expected: the window opens against `SimulatedEngine` (no daemon installed yet). Close it.

- [ ] **Step 7: Commit**

```bash
git add desktopApp/src
git commit -m "feat(desktop): choose the daemon engine on macOS at the composition root"
```

---

### Task 12: Offer to install the daemon at startup

Task 10 built `DaemonInstaller` and nothing calls it. This is the affordance
the spec's decision 7 describes.

Deliberately a native dialog in `Main.kt` rather than a button in the shared
Compose UI: the install flow is macOS-only, and putting a desktop-only,
OS-specific affordance into `sharedUI` would push a platform branch into the
one place the spec says must not have one.

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/InstallPrompt.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/InstallPromptTest.kt`

**Interfaces:**
- Consumes: `DaemonInstaller`, `DaemonPaths`.
- Produces: `fun shouldOfferInstall(osName: String, socketExists: Boolean, bundledBinaryPresent: Boolean): Boolean`.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InstallPromptTest {
    @Test
    fun offersOnMacOsWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Mac OS X", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietWhenTheDaemonIsAlreadyInstalled() {
        assertFalse(shouldOfferInstall("Mac OS X", socketExists = true, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietWithoutABundledBinary() {
        // A development run has no packaged resources; nagging about an
        // install that cannot succeed is worse than staying silent.
        assertFalse(shouldOfferInstall("Mac OS X", socketExists = false, bundledBinaryPresent = false))
    }

    @Test
    fun staysQuietOnOtherPlatforms() {
        assertFalse(shouldOfferInstall("Linux", socketExists = false, bundledBinaryPresent = true))
        assertFalse(shouldOfferInstall("Windows 11", socketExists = false, bundledBinaryPresent = true))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*InstallPromptTest*'`
Expected: FAIL with `Unresolved reference: shouldOfferInstall`.

- [ ] **Step 3: Write `InstallPrompt.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import javax.swing.JOptionPane

private const val TITLE = "Install the KVN network helper"
private const val MESSAGE =
    "KVN needs a small background helper to create the VPN interface and manage routes and DNS.\n\n" +
        "It is installed once, and macOS will ask for your administrator password."

/**
 * Whether to offer the install at startup.
 *
 * Pure so the rule is testable without a window. Three conditions, and the
 * third matters: a development run has no packaged resources and so no
 * binary to install, and offering an install that cannot succeed is worse
 * than staying quiet.
 */
fun shouldOfferInstall(
    osName: String,
    socketExists: Boolean,
    bundledBinaryPresent: Boolean,
): Boolean = osName.startsWith("Mac") && !socketExists && bundledBinaryPresent

/** Blocks on the AWT dialog; returns whether the user agreed. */
fun askToInstall(): Boolean =
    JOptionPane.showConfirmDialog(
        null,
        MESSAGE,
        TITLE,
        JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.INFORMATION_MESSAGE,
    ) == JOptionPane.OK_OPTION
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*InstallPromptTest*'`
Expected: PASS, four tests.

- [ ] **Step 5: Call it from `main()`**

Before `selectEngine`, and only when the rule says so:

```kotlin
    val osName = System.getProperty("os.name").orEmpty()
    if (shouldOfferInstall(
            osName = osName,
            socketExists = Files.exists(DaemonPaths.socket),
            bundledBinaryPresent = DaemonPaths.bundledBinary() != null,
        ) &&
        askToInstall()
    ) {
        // Blocking on purpose: the engine choice below depends on whether the
        // socket now exists, and there is no window yet to show progress in.
        // A refusal or a failure is not fatal — the app opens on the
        // simulation and the user can install later.
        runBlocking { DaemonInstaller().install() }
            .onFailure { log.w(it) { "Daemon install did not complete" } }
    }
```

Then `selectEngine` re-reads the socket, so a successful install is picked up
on this launch rather than the next.

- [ ] **Step 6: Run the gate**

Run: `./gradlew :desktopApp:test ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add desktopApp/src
git commit -m "feat(desktop): offer to install the daemon on first launch"
```

---

### Task 13: Documentation

**Files:**
- Modify: `CLAUDE.md`
- Modify: `docs/superpowers/specs/2026-09-03-desktop-ui-harness-design.md`

- [ ] **Step 1: Update `CLAUDE.md`'s platform table**

Change the Desktop row of the engine table to:

```
| Desktop (macOS) | Root launchd daemon (`shoesd`), gRPC over a Unix socket | shoesd-macos-arm64.tar.gz, bundled in the app | daemon, installed to /Library/PrivilegedHelperTools |
| Desktop (Linux, Windows) | Simulated (`DesktopEngine` seam) | none bundled | desktopApp |
```

- [ ] **Step 2: Replace the "Desktop is a UI harness" bullet**

```markdown
- **Desktop: macOS drives a privileged daemon; Linux and Windows are still a
  harness** — `desktopApp` runs the shared UI against `DesktopEngine`. On
  macOS that is `ShoesDaemonEngine`, which drives the `shoesd` root launchd
  daemon over gRPC on a Unix domain socket (`/var/run/shoesd.sock`,
  authenticated by peer credentials). The daemon owns the utun, routes and
  DNS; KVN keeps the share-link → YAML pipeline and sends the YAML in the
  `Start` request, so `ShoesConfigGenerator` needs no desktop branch — the
  daemon replaces the TUN section with its own policy and keeps only our
  `mtu`. `config.yaml` is still written, for diagnosis only. Elsewhere the
  engine is `SimulatedEngine`. The channel is built by hand on Netty's kqueue
  transport because grpc-java's Unix-socket provider is epoll-only and inert
  on macOS. IPv4 only: the daemon rejects `::/1` and `8000::/1` for the life
  of a session. See
  `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md`.
```

- [ ] **Step 3: Close the harness design's `TunDevice` follow-up**

In `2026-09-03-desktop-ui-harness-design.md`, under "Follow-ups this enables", replace item 3:

```markdown
3. ~~`ShoesConfigGenerator` grows `TunDevice.Fd(int)` / `TunDevice.Named(...)`.~~
   **Not needed.** The daemon replaces the whole TUN section with its own
   per-OS policy and keeps only the client's `mtu`, so one document serves
   every platform and the generator never learned about devices. Closed
   2026-09-04 by `2026-09-04-macos-daemon-engine-design.md`.
```

- [ ] **Step 4: Verify the gate**

Run: `./gradlew ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add CLAUDE.md docs/superpowers/specs/2026-09-03-desktop-ui-harness-design.md
git commit -m "docs: record the macOS daemon engine and close the TunDevice follow-up"
```

---

## After the plan: what needs a real daemon

None of the above requires a running `shoesd`; everything is tested in-process or against a real socket with a fake server. shoes 0.4.0 has since shipped the daemon assets, so nothing below is blocked any more — but **none of it has been done**, and until it has, the milestone is code that compiles and passes its tests rather than a client known to carry traffic:

1. `./gradlew downloadShoesDaemon` succeeds and the binary lands in `desktopApp/daemon/macos/`.
2. `./gradlew :desktopApp:packageDmg`, install to `/Applications`, launch, accept the install prompt, and enter the password.
3. Add a server, connect, watch the read-out tick, disconnect.
4. Quit while connected, relaunch, and confirm the session is adopted as Connected.
5. `netstat -rn` and `scutil --dns` identical before and after a session.
6. Move between Wi-Fi and Ethernet mid-session and confirm the tunnel survives.

Item 6 exercises the daemon's route monitor, which has never run. Expect to find its bugs as well as ours.
