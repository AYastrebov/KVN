# Linux Daemon Engine Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace `SimulatedEngine` with a real one on Linux, driving the `shoesd` privileged daemon over gRPC on a Unix domain socket, so KVN's desktop app carries real traffic on Fedora, Ubuntu, Debian, Arch and openSUSE under GNOME and KDE.

**Architecture:** The gRPC client half — `DaemonClient`, `ShoesDaemonEngine`, the engine seam's `currentState()` and `SessionRequest` — is not platform-specific and is inherited from the macOS plan rather than rewritten. What this plan builds is the Linux half: a channel that picks its Netty transport by capability instead of by operating system, a download task that can actually open a tarball, a `pkexec` elevation seam beside the existing `osascript` one, the composition-root arms, and an RPM.

**Tech Stack:** Kotlin/JVM 17, Compose Desktop, grpc-java 1.84.0 + grpc-kotlin 1.5.0, protobuf 4.36.1, Netty 4.2.16.Final with the epoll native transport, kotlinx-coroutines, kotlin.test, Gradle 9.6.1, jpackage.

**Spec:** `docs/superpowers/specs/2026-09-04-linux-daemon-engine-design.md`

**shoes side:** `docs/shoes-agent-prompt-linux-daemon.md`. That work happens in the shoes repo and is not part of this plan. Tasks 3 and 9 depend on it shipping a release asset; everything else does not.

**Status:** executed, merged to `master`. **Task 9 (live verification) ran on
Linux on 2026-10-23** — see `notes/2026-10-23-linux-daemon-live-run.md`. It
found two defects no unit test could reach (the gRPC `:authority` on the
native transports, and a `::/0` rule that blocked every connection) and both
are fixed; its Steps 2 (install from a packaged run), 7 (adoption on
relaunch) and 10 (the `resolv.conf` backend) remain. macOS has still carried
nothing. The task bodies below are the plan as written and are left intact as
that record. The shared divergence list lives in the macOS plan's
"Divergences" section, since the two plans were implemented as one stretch of
work; three Linux-specific ones are below.

## Divergences

1. **Task 7 grew from "build an RPM" into a packaging convention plugin.**
   `DesktopPackagingPlugin` in `build-logic` now owns the dmg, deb and RPM, and
   makes packaging depend on `downloadShoesDaemon` so a clean checkout cannot
   quietly build a daemon-less package. `build-logic` itself was brought under
   the ktlint/detekt gate, which had never been checking it.

2. **Both Linux packages are post-processed to restore `shoesd`'s execute
   bit.** Neither `dpkg-deb` nor `rpmrebuild` preserved it through jpackage,
   and a root daemon at mode 644 cannot be exec'd even by root. `rpmrebuild`
   and `dpkg-deb` are therefore host prerequisites for packaging, which the
   plan did not name.

3. **The app runs and ships JetBrains Runtime 21,** because the stock runtime
   does not scale on Linux HiDPI displays. Nothing in this plan predicted a
   runtime swap.

---

## Relationship to the macOS plan

This branch is based on `feat/macos-daemon-engine`, so
`docs/superpowers/plans/2026-09-04-macos-daemon-engine.md` is present in the
tree. Read it — this plan does not repeat it.

**Execute these of its tasks first, unchanged.** They contain no macOS:

| macOS task | Produces |
|---|---|
| 1 — Vendor the proto and generate stubs | `shoes.daemon.v1.*` and `DaemonGrpcKt.DaemonCoroutineStub` |
| 3 — `DaemonClient` | `DaemonClient`, `DaemonFailure`, `DaemonFailure.Kind` |
| 4 — IPv4 preference in the desktop resolver | `resolveHost` preferring an A record |
| 5 — `currentState()` on the seam | `EngineState`, `DesktopEngine.currentState()` |
| 6 — Drop `dns-servers.txt` | `DesktopPaths` without `dnsServers` |
| 7 — `ShoesDaemonEngine` | `SessionRequest`, the widened `start`, `ShoesDaemonEngine` |
| 8 — Resolve the server address in the controller | the controller sending a literal IPv4 |

**Do not execute its Tasks 2, 9, 10, 11, 12.** Tasks 1, 3, 4, 5, 6 of *this*
plan replace them, and executing both would leave the tree with a
macOS-only channel, a wrong socket path, and an installer with no Linux arm.

**Two defects in that plan are corrected here, not inherited.** Both were
found by reading the code it targets rather than by running it:

1. **The socket path is wrong.** Its Task 9 hardcodes `/var/run/shoesd.sock`.
   `shoesd`'s own `DEFAULT_SOCKET_PATH` (`src/bin/shoesd/main.rs`) is
   `/var/run/shoesd/shoesd.sock` — the socket lives in a directory, which
   `bind` creates `0750 root:group`, and that directory is what closes the
   window between the socket appearing and its mode being set. A client
   pointed at the wrong path never connects. Fixed in Task 3.
2. **`DownloadShoesAssetTask` cannot unpack a tarball.** Its Task 9 sets
   `unpack.set(true)` for `shoesd-macos-arm64.tar.gz`, but `unpackInto` calls
   `archiveOps.zipTree(archive)` and then asserts the staging root holds
   **a single top-level directory**. A gzip tarball is not a zip, and the
   daemon asset is a bare executable with no wrapping directory, so that task
   fails twice over. Fixed in Task 2, which also has to restore the
   executable bit `File.copyTo` drops.

---

## Global Constraints

- **Never open a local SOCKS/HTTP proxy listener.** The founding rule; nothing here adds a listener of any kind.
- **Netty must be `4.2.16.Final`** — exactly what `grpc-netty:1.84.0` resolves. Netty refuses a mixed-version classpath. Do not bump to `4.2.17`.
- **`netty-transport-native-epoll` needs the `linux-x86_64` and `linux-aarch_64` classifiers**, declared beside the existing `osx-aarch_64` kqueue one. All are declared unconditionally: the Java classes come from `netty-transport-classes-{epoll,kqueue}` transitively and are harmless on the wrong platform, and only the `.so`/`.jnilib` differs. Branching the build on the host OS would produce a build that behaves differently from the one that was tested.
- **The `.proto` is vendored, never fetched at build time**, at `desktopApp/src/main/proto/shoes/daemon/v1/daemon.proto`.
- **IPv4 only.** The daemon refuses IPv6 in `exclude` and `dns`.
- **Nothing user-supplied is ever interpolated into a shell.** On Linux this is easier than on macOS, not harder: `pkexec` takes an argv list, so there is no script string to quote into. Do not reintroduce one.
- **One OS branch for behaviour.** `selectEngine` and `shouldOfferInstall` are it. `DaemonChannel` selects a *transport* by capability (`Epoll.isAvailable()`), not by OS name, and `Elevation.forCurrentOs` is a factory whose implementations are chosen once and tested without an OS branch.
- **JVM target 17**, package `com.github.kvn.desktopApp`, ktlint + detekt must pass (`./gradlew ktlintCheck detekt`). Never bypass the hook with `--no-verify`.
- **`JAVA_HOME` must be a JDK 17** for any Gradle invocation, including the pre-commit hook: detekt 1.23.8 rejects a JVM target above 22 and fails on a JDK 25 daemon. Use `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1` if the shell's is newer.
- **Baselines** under `<module>/config/baselines/` are regenerated only by a deliberate `./gradlew regenerateAnalysisBaselines` commit.
- **Desktop-only dependencies.** Nothing added here may reach `androidApp`, `shared`'s Android/iOS targets, or `sharedUI`'s non-desktop source sets.

---

### Task 0: Verify `pkexec` will run a bundled binary

The whole install design rests on a claim about polkit's behaviour, not about
our code: that polkit's generic `org.freedesktop.policykit.exec` action has no
root-ownership requirement on the target program, unlike macOS's `SMJobBless`.
This is minutes of work now and would invalidate Task 4 if discovered later.

Nothing is committed by this task except the notes file.

**Files:**
- Create: `docs/superpowers/plans/notes/2026-09-04-pkexec-spike.md`

**Interfaces:**
- Consumes: nothing.
- Produces: measured exit codes for Task 4's `PkexecElevation`.

- [ ] **Step 1: Put an ELF binary in a user-writable directory**

An ELF binary, not a shell script: `shoesd` is ELF, and a shebang script takes
a different path through `execve`.

```bash
mkdir -p "$HOME/kvn-pkexec-spike"
cp /usr/bin/id "$HOME/kvn-pkexec-spike/fake-shoesd"
chmod 755 "$HOME/kvn-pkexec-spike/fake-shoesd"
ls -l "$HOME/kvn-pkexec-spike/fake-shoesd"
```

Expected: owned by your user, mode `-rwxr-xr-x`. That is the property under
test — a root-run program living somewhere its invoker can rewrite.

- [ ] **Step 2: Run it under `pkexec` and record the result**

```bash
pkexec "$HOME/kvn-pkexec-spike/fake-shoesd"; echo "exit=$?"
```

Expected: a polkit password dialog, then `uid=0(root) gid=0(root) …` and
`exit=0`.

**If it refuses**, stop and report. The message matters: a refusal naming the
file's ownership or its directory means the design must change (the binary
would have to be copied to `/tmp` with a root-owned staging step first, or the
install must move to an RPM `%post` scriptlet). Do not work around it here.

- [ ] **Step 3: Confirm `PKEXEC_UID` reaches the program**

`shoesd install` uses it to work out which group to grant socket access to, so
its absence is a real failure and not a detail.

```bash
printf '#!/bin/sh\necho "PKEXEC_UID=${PKEXEC_UID:-unset} args=$*"\n' \
  > "$HOME/kvn-pkexec-spike/show-env"
chmod 755 "$HOME/kvn-pkexec-spike/show-env"
pkexec "$HOME/kvn-pkexec-spike/show-env" install; echo "exit=$?"
```

Expected: `PKEXEC_UID=1000 args=install` (your uid), `exit=0`. Note whether
the shebang script ran at all — if it did not, record that, because it means
Step 1's ELF choice was load-bearing.

- [ ] **Step 4: Measure the dismissed-dialog exit code**

```bash
pkexec "$HOME/kvn-pkexec-spike/fake-shoesd"; echo "exit=$?"
```

Press Escape or Cancel at the prompt. `pkexec(1)` documents 126 for "the
authorization could not be obtained". Record what you actually get — Task 4
hardcodes it.

- [ ] **Step 5: Measure the no-agent case**

This is the failure the spec says must not become an invisible hang. Removing
the session bus address makes the polkit agent unreachable, which is what a
bare tiling WM looks like:

```bash
env -u DBUS_SESSION_BUS_ADDRESS pkexec "$HOME/kvn-pkexec-spike/fake-shoesd" \
  < /dev/null; echo "exit=$?"
```

Expected: no dialog. Record whether it exits with a code (likely 127) or
blocks waiting on a terminal that is not there. **If it blocks, the timeout in
Task 4 is the only thing that saves the user**, so note it explicitly.

- [ ] **Step 6: Record the findings**

Write `docs/superpowers/plans/notes/2026-09-04-pkexec-spike.md` with: the
Step 2 verdict, the exact exit codes from Steps 4 and 5, whether Step 5 hung,
and the desktop environment and distribution tested. Under a KDE session,
repeat Steps 2 and 4 and add a line; if no KDE session is available, say so —
"unverified on KDE" is a finding, a silent gap is not.

- [ ] **Step 7: Clean up and commit the notes**

```bash
rm -rf "$HOME/kvn-pkexec-spike"
git add docs/superpowers/plans/notes/2026-09-04-pkexec-spike.md
git commit -m "docs: record what pkexec does with a bundled binary"
```

---

### Task 1: A channel that picks its transport by capability

Replaces the macOS plan's Task 2. That task hardcodes kqueue; this one asks
Netty which transport is available, which is both correct on two platforms and
honest about the "one OS branch" rule — this is not a behaviour branch.

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `desktopApp/build.gradle.kts`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannel.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannelTest.kt`

**Interfaces:**
- Consumes: generated stubs from the macOS plan's Task 1.
- Produces: `object DaemonChannel { fun open(socketPath: java.nio.file.Path): io.grpc.ManagedChannel }`.

- [ ] **Step 1: Add the epoll artifact to the version catalog**

`netty` is already a `[versions]` entry from the macOS plan's Task 1. Add to
`[libraries]`, beside `netty-transport-native-kqueue`:

```toml
netty-transport-native-epoll = { module = "io.netty:netty-transport-native-epoll", version.ref = "netty" }
```

- [ ] **Step 2: Declare both classifiers in `desktopApp/build.gradle.kts`**

Beside the existing kqueue line in `dependencies { }`:

```kotlin
    // Both Linux classifiers, unconditionally. The Java classes arrive
    // transitively via netty-transport-classes-epoll and cost nothing on a
    // Mac; only the .so is per-arch, and it is loaded lazily by the branch
    // that uses it. Selecting these by host OS would mean shipping a build
    // that was never the one under test.
    runtimeOnly(variantOf(libs.netty.transport.native.epoll) { classifier("linux-x86_64") })
    runtimeOnly(variantOf(libs.netty.transport.native.epoll) { classifier("linux-aarch_64") })
```

- [ ] **Step 3: Write the failing test**

`DaemonChannelTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.Server
import io.grpc.netty.NettyServerBuilder
import io.netty.channel.EventLoopGroup
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollEventLoopGroup
import io.netty.channel.epoll.EpollServerDomainSocketChannel
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueEventLoopGroup
import io.netty.channel.kqueue.KQueueServerDomainSocketChannel
import io.netty.channel.unix.DomainSocketAddress
import io.netty.channel.unix.ServerDomainSocketChannel
import kotlinx.coroutines.runBlocking
import shoes.daemon.v1.DaemonGrpcKt
import shoes.daemon.v1.HelloReply
import shoes.daemon.v1.HelloRequest
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The transport cannot be faked, so this is the one test that binds a real
 * Unix socket. Unlike the macOS plan's version it is not skipped off its
 * platform: grpc-java's Unix-socket support is epoll-based, so Linux is where
 * it is best supported, and the same test proves the kqueue branch on a Mac.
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

    private fun serverGroup(): EventLoopGroup =
        if (Epoll.isAvailable()) EpollEventLoopGroup() else KQueueEventLoopGroup()

    private fun serverChannelType(): Class<out ServerDomainSocketChannel> =
        if (Epoll.isAvailable()) {
            EpollServerDomainSocketChannel::class.java
        } else {
            KQueueServerDomainSocketChannel::class.java
        }

    @Test
    fun aNativeTransportIsAvailableOnThisHost() {
        assertTrue(
            Epoll.isAvailable() || KQueue.isAvailable(),
            "neither epoll nor kqueue loaded — the classifier for this platform is missing",
        )
    }

    @Test
    fun connectsToAUnixSocketAndCompletesAnRpc() {
        val group = serverGroup()
        server =
            NettyServerBuilder
                .forAddress(DomainSocketAddress(socketPath.toFile()))
                .channelType(serverChannelType())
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

- [ ] **Step 4: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonChannelTest*'`
Expected: FAIL with `Unresolved reference: DaemonChannel`.

- [ ] **Step 5: Write the implementation**

`DaemonChannel.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import io.grpc.ManagedChannel
import io.grpc.netty.NettyChannelBuilder
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollDomainSocketChannel
import io.netty.channel.epoll.EpollEventLoopGroup
import io.netty.channel.kqueue.KQueue
import io.netty.channel.kqueue.KQueueDomainSocketChannel
import io.netty.channel.kqueue.KQueueEventLoopGroup
import io.netty.channel.unix.DomainSocketAddress
import java.nio.file.Path

/**
 * Builds a gRPC channel over a Unix domain socket.
 *
 * Hand-built rather than `ManagedChannelBuilder.forTarget("unix://…")`
 * because grpc-java's `UdsNettyChannelProvider` reports itself available only
 * when Netty's epoll channel type loaded. On Linux that is exactly what
 * happens and the built-in provider would work; naming the transport
 * explicitly is what lets the same code serve macOS, where the provider is
 * inert and a `unix://` target resolves and then never connects.
 *
 * The choice is made by asking Netty what loaded, not by reading `os.name`.
 * That is not a stylistic preference: `Epoll.isAvailable()` is false on a
 * Linux host whose native artifact is missing for its architecture, and an
 * OS-name branch would answer "epoll" there and fail later with something
 * unreadable. This is also why it does not count against the spec's rule that
 * one place branches on the operating system — nothing here decides what the
 * app *does*.
 *
 * `usePlaintext` is not a weakening: a Unix socket has no network hop to
 * protect, and the daemon authenticates by the socket's peer credentials
 * rather than by TLS. Adding TLS here would secure nothing and add a
 * certificate to manage.
 */
object DaemonChannel {
    fun open(socketPath: Path): ManagedChannel {
        val address = DomainSocketAddress(socketPath.toFile())
        val builder = NettyChannelBuilder.forAddress(address)
        return when {
            Epoll.isAvailable() ->
                builder
                    .eventLoopGroup(EpollEventLoopGroup())
                    .channelType(EpollDomainSocketChannel::class.java)

            KQueue.isAvailable() ->
                builder
                    .eventLoopGroup(KQueueEventLoopGroup())
                    .channelType(KQueueDomainSocketChannel::class.java)

            else ->
                error(
                    "No native Unix-socket transport is available. Netty's epoll and kqueue " +
                        "artifacts are both absent or unloadable for ${System.getProperty("os.arch")}.",
                )
        }.usePlaintext().build()
    }
}
```

- [ ] **Step 6: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonChannelTest*'`
Expected: PASS, two tests.

**If `aNativeTransportIsAvailableOnThisHost` fails**, the classifier for this
machine's architecture is missing from Step 2 — add it rather than relaxing
the assertion.

- [ ] **Step 7: Commit**

```bash
git add gradle/libs.versions.toml desktopApp/build.gradle.kts \
        desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannel.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonChannelTest.kt
git commit -m "feat(desktop): open the daemon socket over whichever native transport loaded"
```

---

### Task 2: Teach `DownloadShoesAssetTask` about tarballs

`unpackInto` calls `archiveOps.zipTree` and asserts a single top-level
directory. The daemon asset is a gzip tarball holding a bare executable, so it
fails on both counts — and `File.copyTo`, which the existing code reaches
through `copyRecursively`, drops the executable bit that makes the payload
runnable at all.

**Files:**
- Modify: `build-logic/src/main/kotlin/com/github/kvn/gradle/DownloadShoesAssetTask.kt`
- Test: `build-logic/src/test/kotlin/com/github/kvn/gradle/UnpackLayoutTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `internal fun payloadOf(staging: java.io.File): java.io.File` and an `unpackInto` that handles `.tar.gz` and a bare-file payload.

- [ ] **Step 1: Check whether build-logic has a test source set**

```bash
cat build-logic/build.gradle.kts
```

If there is no `testImplementation` and no `src/test`, add to
`build-logic/build.gradle.kts`:

```kotlin
dependencies {
    testImplementation(kotlin("test"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
```

- [ ] **Step 2: Write the failing test**

`build-logic/src/test/kotlin/com/github/kvn/gradle/UnpackLayoutTest.kt`:

```kotlin
package com.github.kvn.gradle

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The payload rule, tested without a download.
 *
 * Two asset shapes exist and both are real: the release zips wrap their
 * contents in a directory, and the daemon tarball is one bare executable at
 * the root. A rule that only knows the first is why this task could not
 * install the daemon.
 */
class UnpackLayoutTest {
    private fun staging(): File = Files.createTempDirectory("kvn-unpack-test").toFile()

    @Test
    fun aSingleWrappingDirectoryIsThePayload() {
        val root = staging()
        val wrapped = File(root, "shoes-macos-arm64").apply { mkdirs() }
        File(wrapped, "shoes").writeText("binary")

        assertEquals(wrapped, payloadOf(root))
    }

    @Test
    fun aSingleBareFileIsThePayload() {
        val root = staging()
        val binary = File(root, "shoesd").apply { writeText("binary") }

        assertEquals(binary, payloadOf(root))
    }

    @Test
    fun anEmptyArchiveIsAnError() {
        val root = staging()

        val failure = runCatching { payloadOf(root) }.exceptionOrNull()
        assertEquals(true, failure?.message?.contains("exactly one"), "${failure?.message}")
    }

    @Test
    fun twoEntriesAreAnError() {
        val root = staging()
        File(root, "one").writeText("a")
        File(root, "two").writeText("b")

        val failure = runCatching { payloadOf(root) }.exceptionOrNull()
        assertEquals(true, failure?.message?.contains("exactly one"), "${failure?.message}")
    }
}
```

- [ ] **Step 3: Run it to verify it fails**

Run: `./gradlew -p build-logic test --tests '*UnpackLayoutTest*'`
Expected: FAIL with `Unresolved reference: payloadOf`.

- [ ] **Step 4: Replace `unpackInto` and add `payloadOf`**

In `DownloadShoesAssetTask.kt`, replace the whole `unpackInto` function with:

```kotlin
    private fun unpackInto(
        archive: File,
        target: File,
    ) {
        val staging = File(temporaryDir, "unpack")
        staging.deleteRecursively()
        fsOps.copy {
            // tarTree detects gzip from the extension; zipTree cannot read a
            // tarball at all, which is why the daemon asset needs this branch
            // rather than the one the release zips take.
            from(if (isTarball(archive.name)) archiveOps.tarTree(archive) else archiveOps.zipTree(archive))
            into(staging)
        }

        val payload = payloadOf(staging)

        target.deleteRecursively()
        target.mkdirs()
        val installed = target.resolve(payload.name)
        if (payload.isDirectory) {
            payload.copyRecursively(installed, overwrite = true)
        } else {
            payload.copyTo(installed, overwrite = true)
            // `File.copyTo` copies bytes, not mode. The daemon asset is an
            // executable, and one installed without its execute bit fails at
            // `pkexec` with an error naming permissions rather than the cause.
            check(installed.setExecutable(true, false)) {
                "could not make ${installed.absolutePath} executable"
            }
        }
        logger.lifecycle("shoes → ${installed.absolutePath}")
    }

    private fun isTarball(name: String): Boolean = name.endsWith(".tar.gz") || name.endsWith(".tgz")
```

Then add, at the bottom of the file outside the class:

```kotlin
/**
 * The one thing an unpacked archive is expected to contain.
 *
 * Both asset shapes are legitimate: the release zips wrap their contents in a
 * directory, and the daemon tarball is a bare executable. What is not
 * legitimate is more than one entry, or none — that means the asset is not
 * what the task was told it was, and installing part of it silently is worse
 * than stopping.
 */
internal fun payloadOf(staging: File): File =
    staging.listFiles()?.singleOrNull()
        ?: error("Expected exactly one entry at the root of the archive, found ${staging.listFiles()?.size ?: 0}")
```

- [ ] **Step 5: Run it to verify it passes**

Run: `./gradlew -p build-logic test --tests '*UnpackLayoutTest*'`
Expected: PASS, four tests.

- [ ] **Step 6: Confirm the existing download still works**

Run: `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1 ./gradlew downloadShoesAndroid`
Expected: BUILD SUCCESSFUL, and `androidApp/libs/shoes-release.aar` present.
That task sets `unpack.set(false)` and so does not enter the changed code —
run it anyway to prove the file still compiles into a working plugin.

- [ ] **Step 7: Commit**

```bash
git add build-logic
git commit -m "build: unpack tarballs and bare payloads, keeping the execute bit"
```

---

### Task 3: Fetch and bundle the Linux daemon, at the right socket path

Replaces the macOS plan's Task 9, and corrects its socket path.

**Files:**
- Modify: `build-logic/src/main/kotlin/com/github/kvn/gradle/ShoesBinaryPlugin.kt`
- Modify: `desktopApp/build.gradle.kts`
- Modify: `.gitignore`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonPaths.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt`
- Test: `build-logic/src/test/kotlin/com/github/kvn/gradle/DaemonAssetNameTest.kt`

**Interfaces:**
- Consumes: `payloadOf` and the tarball support from Task 2.
- Produces: Gradle task `downloadShoesDaemon`; `internal fun daemonAssetName(osName: String, arch: String): String?`; `object DaemonPaths { val socket: java.nio.file.Path; fun bundledBinary(): java.nio.file.Path? }`.

- [ ] **Step 1: Write the failing asset-name test**

`build-logic/src/test/kotlin/com/github/kvn/gradle/DaemonAssetNameTest.kt`:

```kotlin
package com.github.kvn.gradle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DaemonAssetNameTest {
    @Test
    fun linuxOnIntel() {
        assertEquals("shoesd-linux-x86_64.tar.gz", daemonAssetName("Linux", "amd64"))
    }

    @Test
    fun linuxOnArm() {
        // arm64, not aarch64: settled with the shoes repo (see
        // shoes-agent-prompt-linux-daemon-review.md §0) to match the
        // shoesd-macos-arm64.tar.gz name KVN already fetches.
        assertEquals("shoesd-linux-arm64.tar.gz", daemonAssetName("Linux", "aarch64"))
    }

    @Test
    fun macOnAppleSilicon() {
        assertEquals("shoesd-macos-arm64.tar.gz", daemonAssetName("Mac OS X", "aarch64"))
    }

    @Test
    fun windowsHasNoDaemon() {
        assertNull(daemonAssetName("Windows 11", "amd64"))
    }

    @Test
    fun anUnknownLinuxArchHasNoAsset() {
        // Better than guessing x86_64 and downloading a binary that cannot run.
        assertNull(daemonAssetName("Linux", "riscv64"))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew -p build-logic test --tests '*DaemonAssetNameTest*'`
Expected: FAIL with `Unresolved reference: daemonAssetName`.

- [ ] **Step 3: Register the download task**

In `ShoesBinaryPlugin.kt`, add at the bottom of the file outside the class:

```kotlin
/**
 * Which `shoesd` asset this build machine needs, or null where there is none.
 *
 * Resolved at configuration time from the *host*, because jpackage bundles a
 * runtime and a daemon for the machine it runs on — there is no
 * cross-packaging here, so the host is the target.
 *
 * Null rather than a default: an unknown architecture with a guessed asset
 * downloads a binary that cannot execute, and the failure surfaces at the
 * install prompt as a permissions error instead of at build time as a missing
 * release asset.
 */
internal fun daemonAssetName(
    osName: String,
    arch: String,
): String? =
    when {
        osName.startsWith("Mac") && arch == "aarch64" -> "shoesd-macos-arm64.tar.gz"
        osName.startsWith("Linux") && arch == "aarch64" -> "shoesd-linux-arm64.tar.gz"
        osName.startsWith("Linux") && arch in setOf("amd64", "x86_64") -> "shoesd-linux-x86_64.tar.gz"
        else -> null
    }
```

And inside `apply`, after the `downloadShoesAndroid` registration:

```kotlin
        // The daemon ships as its own asset rather than inside
        // shoes-<os>-<arch>.tar.gz: different feature set, different build,
        // and the CLI's consumers should not silently start receiving a root
        // daemon. Unpacked, unlike the AAR, because the tarball holds a bare
        // executable — see `payloadOf` in DownloadShoesAssetTask.
        //
        // Not registered at all where no asset exists, so `gradle tasks` on
        // Windows tells the truth rather than offering a task that 404s.
        val daemonAsset =
            daemonAssetName(
                osName = System.getProperty("os.name").orEmpty(),
                arch = System.getProperty("os.arch").orEmpty(),
            )
        if (daemonAsset != null) {
            project.tasks.register("downloadShoesDaemon", DownloadShoesAssetTask::class.java) {
                group = "shoes"
                description = "Download the shoesd daemon from GitHub releases → desktopApp/daemon/"
                repo.set(ext.repo)
                version.set(ext.shoesVersion)
                assetName.set(daemonAsset)
                unpack.set(true)
                cacheDir.set(downloadCache)
                installDir.set(rootDir.resolve("desktopApp/daemon"))
            }
        }
```

- [ ] **Step 4: Run the asset-name test to verify it passes**

Run: `./gradlew -p build-logic test --tests '*DaemonAssetNameTest*'`
Expected: PASS, five tests.

- [ ] **Step 5: Bundle the directory and ignore it**

In `desktopApp/build.gradle.kts`, inside `nativeDistributions { }`, replacing
the "Nothing is bundled" comment:

```kotlin
            // The daemon rides inside the app so an installed KVN is
            // self-contained. It is never executed from here — `shoesd
            // install` copies it to a root-owned path first, because a root
            // daemon running from a user-writable bundle is a privilege
            // escalation.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("daemon"))
```

Append to `.gitignore`:

```
desktopApp/daemon/
```

- [ ] **Step 6: Write the failing `DaemonPaths` test**

`desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DaemonPathsTest {
    @Test
    fun theSocketIsWhereTheDaemonBindsIt() {
        // Matches shoesd's DEFAULT_SOCKET_PATH exactly. The socket is inside a
        // directory the daemon creates 0750 root:group, which is what closes
        // the window between the socket appearing and its mode being set — so
        // the directory is part of the path, not decoration.
        assertEquals("/var/run/shoesd/shoesd.sock", DaemonPaths.socket.toString())
    }

    @Test
    fun theBundledBinaryIsNamedShoesd() {
        // Null off a packaged run; the name is what matters when it is not.
        val binary = DaemonPaths.bundledBinary()
        if (binary != null) assertTrue(binary.endsWith("shoesd"), "$binary")
    }
}
```

- [ ] **Step 7: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonPathsTest*'`
Expected: FAIL with `Unresolved reference: DaemonPaths`.

- [ ] **Step 8: Write `DaemonPaths.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * `shoesd`'s own `DEFAULT_SOCKET_PATH`. It binds this itself rather than
 * taking a descriptor from systemd or launchd, so the path is a constant on
 * both sides and a mismatch is a connection failure, not a fallback.
 *
 * `/var/run` rather than `/run`: it is a symlink to `/run` on every
 * distribution in scope, and this is the string the daemon uses.
 */
private const val SOCKET_PATH = "/var/run/shoesd/shoesd.sock"
private const val RESOURCES_PROPERTY = "compose.application.resources.dir"
private const val BINARY_NAME = "shoesd"

/** Where the daemon's socket is, and where its binary rides. */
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

- [ ] **Step 9: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonPathsTest*'`
Expected: PASS, two tests.

- [ ] **Step 10: Verify the task is registered**

Run: `./gradlew tasks --group shoes`
Expected: `downloadShoesAndroid` and `downloadShoesDaemon` both listed.

Do **not** run `downloadShoesDaemon` yet — no release ships a Linux asset
until the shoes work lands, and it will fail with a 404. That is correct
behaviour, not a bug to work around.

- [ ] **Step 11: Commit**

```bash
git add build-logic desktopApp/build.gradle.kts .gitignore \
        desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonPaths.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonPathsTest.kt
git commit -m "build(desktop): fetch and bundle shoesd, at the socket path it binds"
```

---

### Task 4: Elevation as a seam — `pkexec` beside `osascript`

Replaces the macOS plan's Task 10. Elevation is the one thing that genuinely
differs between the two platforms, so it becomes an interface with two
implementations rather than an `if` inside the installer — which is also what
makes both testable without running either.

**Files:**
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/Elevation.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstaller.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ElevationTest.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstallerTest.kt`

**Interfaces:**
- Consumes: `DaemonPaths`.
- Produces:
  - `internal sealed interface RunOutcome` with `data class Exited(val code: Int)` and `data object TimedOut`
  - `internal interface Elevation` with `fun command(binary: Path): List<String>`, `fun manualCommand(binary: Path): String`, `fun describe(outcome: RunOutcome): String?`, and `companion object { fun forOs(osName: String): Elevation }`
  - `internal object PkexecElevation : Elevation`, `internal object OsascriptElevation : Elevation`
  - `internal class DaemonInstaller(elevation: Elevation = Elevation.forOs(...), binary: () -> Path? = DaemonPaths::bundledBinary, runner: (List<String>) -> RunOutcome = ::runProcess)` with `fun isInstalled(): Boolean` and `suspend fun install(): Result<Unit>`

`DaemonInstaller` is `internal`, not public: its constructor takes `Elevation`
and `RunOutcome`, both of which are internal, and Kotlin rejects a public
signature that exposes an internal type. `Main.kt` and the tests are in the
same module, so nothing needs it to be public — the macOS plan's version could
be public only because its `runner` used `Int`.

- [ ] **Step 1: Write the failing elevation test**

`ElevationTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElevationTest {
    private val binary = Paths.get("/opt/kvn/lib/app/resources/shoesd")

    @Test
    fun linuxGetsPkexec() {
        assertIs<PkexecElevation>(Elevation.forOs("Linux"))
    }

    @Test
    fun macGetsOsascript() {
        assertIs<OsascriptElevation>(Elevation.forOs("Mac OS X"))
    }

    @Test
    fun pkexecPassesArgumentsAsArgvWithNoShell() {
        // The whole point of pkexec over osascript: there is no script string,
        // so there is nothing to quote and nothing to inject into.
        assertEquals(
            listOf("pkexec", "/opt/kvn/lib/app/resources/shoesd", "install"),
            PkexecElevation.command(binary),
        )
    }

    @Test
    fun aPathWithAQuoteSurvivesPkexecUnmangled() {
        val odd = Paths.get("""/tmp/we"ird/shoesd""")
        assertEquals(listOf("pkexec", """/tmp/we"ird/shoesd""", "install"), PkexecElevation.command(odd))
    }

    @Test
    fun osascriptQuotesThePathIntoItsScript() {
        val command = OsascriptElevation.command(binary)

        assertEquals("osascript", command[0])
        assertEquals("-e", command[1])
        assertTrue(command[2].startsWith("do shell script"), command[2])
        assertTrue("with administrator privileges" in command[2], command[2])
        assertTrue("/opt/kvn/lib/app/resources/shoesd" in command[2], command[2])
    }

    @Test
    fun aPathWithAQuoteCannotEscapeTheOsascriptString() {
        val command = OsascriptElevation.command(Paths.get("""/tmp/we"ird/shoesd"""))

        assertEquals(false, Regex("""[^\\]"we""").containsMatchIn(command[2]), command[2])
    }

    @Test
    fun successIsNotDescribedAsAFailure() {
        assertNull(PkexecElevation.describe(RunOutcome.Exited(0)))
        assertNull(OsascriptElevation.describe(RunOutcome.Exited(0)))
    }

    @Test
    fun aDismissedPromptSaysSo() {
        val message = assertNotNull(PkexecElevation.describe(RunOutcome.Exited(126)))
        assertTrue("not authorised" in message || "cancelled" in message, message)
    }

    @Test
    fun aTimeoutBlamesTheMissingAgentRatherThanTheUser() {
        // The spec's invisible-hang case: no polkit agent answered, so no
        // dialog was ever shown and there was nothing for the user to dismiss.
        val message = assertNotNull(PkexecElevation.describe(RunOutcome.TimedOut))
        assertTrue("agent" in message, message)
    }

    @Test
    fun theManualCommandIsRunnableAsTyped() {
        assertEquals("sudo /opt/kvn/lib/app/resources/shoesd install", PkexecElevation.manualCommand(binary))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*ElevationTest*'`
Expected: FAIL with `Unresolved reference: Elevation`.

- [ ] **Step 3: Write `Elevation.kt`**

Replace `NOT_AUTHORIZED` and `AUTHORIZATION_FAILED` with whatever Task 0's
notes measured, if they differ from the documented values.

```kotlin
package com.github.kvn.desktopApp.daemon

import java.nio.file.Path

/** What running the elevated command did. */
internal sealed interface RunOutcome {
    data class Exited(
        val code: Int,
    ) : RunOutcome

    /**
     * The process was still running when the deadline passed.
     *
     * Not a hypothetical: with no polkit authentication agent registered,
     * `pkexec` falls back to prompting on the controlling terminal, and an app
     * launched from a `.desktop` file has none — so it waits forever on a
     * prompt nobody can see.
     */
    data object TimedOut : RunOutcome
}

/**
 * How this platform raises a one-off administrator prompt.
 *
 * An interface with two implementations rather than a branch inside the
 * installer, because elevation is the one thing that genuinely differs
 * between the platforms and because both arms are then testable on either.
 */
internal interface Elevation {
    /** The argv to run. Never a shell string. */
    fun command(binary: Path): List<String>

    /** What to tell a user who has to do it themselves. */
    fun manualCommand(binary: Path): String

    /** A message for a failed [outcome], or null when it succeeded. */
    fun describe(outcome: RunOutcome): String?

    companion object {
        fun forOs(osName: String): Elevation = if (osName.startsWith("Mac")) OsascriptElevation else PkexecElevation
    }
}

/**
 * polkit. Used by Clash Verge Rev on Linux, and available on every
 * distribution in scope under both GNOME and KDE.
 *
 * `pkexec` takes an argv list, so unlike the macOS path there is no script
 * string and nothing to quote into. Do not reintroduce one.
 */
internal object PkexecElevation : Elevation {
    /** `pkexec(1)`: the authorization could not be obtained — dismissed, or refused. */
    private const val NOT_AUTHORIZED = 126

    /** `pkexec(1)`: authorization failed with an error, or the program could not be executed. */
    private const val AUTHORIZATION_FAILED = 127

    override fun command(binary: Path): List<String> = listOf("pkexec", binary.toAbsolutePath().toString(), "install")

    override fun manualCommand(binary: Path): String = "sudo ${binary.toAbsolutePath()} install"

    override fun describe(outcome: RunOutcome): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when (outcome.code) {
                    0 -> null
                    NOT_AUTHORIZED -> "Installation was not authorised — the password prompt was cancelled."
                    AUTHORIZATION_FAILED -> "The password prompt could not be shown, or the helper could not be run."
                    else -> "The installer exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut ->
                "No authentication agent answered, so no password prompt appeared. " +
                    "This happens on desktops that do not run one."
        }
}

/**
 * The macOS administrator dialog, as Clash Verge Rev, Clash Nyanpasu, Mihomo
 * Party and V2rayU all raise it.
 *
 * Two layers of quoting, both escaped rather than trusted: the inner is the
 * shell's and the outer is AppleScript's. The only value interpolated is our
 * own bundled binary's absolute path; nothing a user typed goes near it.
 */
internal object OsascriptElevation : Elevation {
    /** What `osascript` returns when the user cancels the dialog — a decision, not a fault. */
    private const val USER_CANCELLED = 1

    override fun command(binary: Path): List<String> {
        val inner = "${shellQuote(binary.toAbsolutePath().toString())} install"
        return listOf(
            "osascript",
            "-e",
            """do shell script "${appleScriptQuote(inner)}" with administrator privileges""",
        )
    }

    override fun manualCommand(binary: Path): String = "sudo ${binary.toAbsolutePath()} install"

    override fun describe(outcome: RunOutcome): String? =
        when (outcome) {
            is RunOutcome.Exited ->
                when (outcome.code) {
                    0 -> null
                    USER_CANCELLED -> "Installation was cancelled."
                    else -> "The installer exited with code ${outcome.code}."
                }

            RunOutcome.TimedOut -> "The administrator dialog did not complete in time."
        }

    private fun shellQuote(value: String): String = "'" + value.replace("'", """'\''""") + "'"

    private fun appleScriptQuote(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
}
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*ElevationTest*'`
Expected: PASS, ten tests.

- [ ] **Step 5: Write the failing installer test**

`DaemonInstallerTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import kotlinx.coroutines.test.runTest
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DaemonInstallerTest {
    private val bundled: Path = Paths.get("/opt/kvn/lib/app/resources/shoesd")

    private fun installer(
        outcome: RunOutcome,
        recorded: MutableList<List<String>> = mutableListOf(),
    ) = DaemonInstaller(
        elevation = PkexecElevation,
        binary = { bundled },
        runner = { command ->
            recorded += command
            outcome
        },
    )

    @Test
    fun aSuccessfulRunSucceeds() =
        runTest {
            assertTrue(installer(RunOutcome.Exited(0)).install().isSuccess)
        }

    @Test
    fun itRunsTheElevatedCommand() =
        runTest {
            val recorded = mutableListOf<List<String>>()
            installer(RunOutcome.Exited(0), recorded).install()

            assertEquals(listOf(listOf("pkexec", "/opt/kvn/lib/app/resources/shoesd", "install")), recorded)
        }

    @Test
    fun aFailureCarriesTheManualCommandSoTheUserIsNotStuck() =
        runTest {
            val failure = installer(RunOutcome.TimedOut).install().exceptionOrNull()

            val message = assertNotNull(failure?.message)
            assertTrue("agent" in message, message)
            assertTrue("sudo /opt/kvn/lib/app/resources/shoesd install" in message, message)
        }

    @Test
    fun aDismissedPromptIsAFailureWithItsOwnMessage() =
        runTest {
            val failure = installer(RunOutcome.Exited(126)).install().exceptionOrNull()

            assertTrue("not authorised" in assertNotNull(failure?.message))
        }

    @Test
    fun withoutABundledBinaryItFailsBeforeAskingForAPassword() =
        runTest {
            val recorded = mutableListOf<List<String>>()
            val result =
                DaemonInstaller(
                    elevation = PkexecElevation,
                    binary = { null },
                    runner = { command ->
                        recorded += command
                        RunOutcome.Exited(0)
                    },
                ).install()

            assertTrue(result.isFailure)
            assertEquals(emptyList(), recorded, "no prompt should be raised with nothing to install")
        }
}
```

- [ ] **Step 6: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*DaemonInstallerTest*'`
Expected: FAIL with `Unresolved reference: DaemonInstaller`.

- [ ] **Step 7: Write `DaemonInstaller.kt`**

```kotlin
package com.github.kvn.desktopApp.daemon

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

private val log = Logger.withTag("KVN/Desktop/Installer")

/**
 * How long to wait for the elevated helper.
 *
 * Generous, because a human is typing a password into it. Bounded, because
 * without a polkit agent `pkexec` waits on a terminal that does not exist and
 * would otherwise never return — the timeout is the only thing between the
 * user and a spinner that never stops.
 */
private const val INSTALL_TIMEOUT_MINUTES = 2L

/**
 * Installs `shoesd` as a privileged system daemon, once, through the
 * platform's own administrator prompt.
 *
 * The daemon then copies *itself* to a root-owned location rather than being
 * run from the app bundle, which a user can write to. That rule lives in
 * `shoesd install`; this class only raises the prompt.
 */
internal class DaemonInstaller(
    private val elevation: Elevation = Elevation.forOs(System.getProperty("os.name").orEmpty()),
    private val binary: () -> Path? = DaemonPaths::bundledBinary,
    private val runner: (List<String>) -> RunOutcome = ::runProcess,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun isInstalled(): Boolean = Files.exists(DaemonPaths.socket)

    suspend fun install(): Result<Unit> =
        withContext(dispatcher) {
            val bundled =
                binary()
                    ?: return@withContext Result.failure(
                        IllegalStateException(
                            "No bundled daemon: run a packaged build, or install shoesd by hand.",
                        ),
                    )

            runCatching {
                val outcome = runner(elevation.command(bundled))
                val failure = elevation.describe(outcome)
                if (failure != null) {
                    // The manual command travels with every failure. A user
                    // whose desktop runs no authentication agent has no other
                    // way in, and one who cancelled may simply want to read
                    // what they are about to run first.
                    error("$failure\n\nYou can install it yourself with:\n    ${elevation.manualCommand(bundled)}")
                }
            }.onFailure { log.w(it) { "shoesd install failed" } }
        }
}

private fun runProcess(command: List<String>): RunOutcome {
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    return if (process.waitFor(INSTALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
        RunOutcome.Exited(process.exitValue())
    } else {
        process.destroy()
        RunOutcome.TimedOut
    }
}
```

- [ ] **Step 8: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*DaemonInstallerTest*'`
Expected: PASS, five tests.

- [ ] **Step 9: Commit**

```bash
git add desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/Elevation.kt \
        desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstaller.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/ElevationTest.kt \
        desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/DaemonInstallerTest.kt
git commit -m "feat(desktop): install the daemon through pkexec or the administrator dialog"
```

---

### Task 5: Choose the daemon engine on Linux too

Replaces the macOS plan's Task 11. This is the one place in the app that
branches on the operating system, and the test says so.

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/EngineSelectionTest.kt`

**Interfaces:**
- Consumes: `ShoesDaemonEngine` (macOS plan Task 7), `DaemonClient` (macOS plan Task 3), `DaemonChannel` (Task 1), `DaemonPaths` (Task 3).
- Produces: `internal fun selectEngine(osName: String, socketExists: Boolean, scope: CoroutineScope): DesktopEngine`.

- [ ] **Step 1: Write the failing test**

`EngineSelectionTest.kt`:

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
    fun linuxWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Linux", socketExists = true, scope = scope))
    }

    @Test
    fun macOsWithADaemonGetsTheRealEngine() {
        assertIs<ShoesDaemonEngine>(selectEngine("Mac OS X", socketExists = true, scope = scope))
    }

    @Test
    fun linuxWithoutADaemonFallsBackToTheSimulation() {
        // Not an error: the app must open so it can offer to install one.
        assertIs<SimulatedEngine>(selectEngine("Linux", socketExists = false, scope = scope))
    }

    @Test
    fun macOsWithoutADaemonFallsBackToTheSimulation() {
        assertIs<SimulatedEngine>(selectEngine("Mac OS X", socketExists = false, scope = scope))
    }

    @Test
    fun windowsIsAlwaysSimulated() {
        // There is no Windows daemon to talk to, and no asset to install.
        assertIs<SimulatedEngine>(selectEngine("Windows 11", socketExists = true, scope = scope))
    }
}
```

- [ ] **Step 2: Run it to verify it fails**

Run: `./gradlew :desktopApp:test --tests '*EngineSelectionTest*'`
Expected: FAIL — `Unresolved reference: selectEngine`, or, if the macOS plan's
Task 11 was executed by mistake, a failure on `linuxWithADaemonGetsTheRealEngine`.

- [ ] **Step 3: Write the selection function in `Main.kt`**

Add these imports beside the existing ones:

```kotlin
import com.github.kvn.desktopApp.daemon.DaemonChannel
import com.github.kvn.desktopApp.daemon.DaemonClient
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.DesktopEngine
import kotlinx.coroutines.CoroutineScope
```

And the function:

```kotlin
/**
 * The only place in the app that branches on the operating system.
 *
 * Windows stays simulated: there is no daemon for it, so `socketExists` there
 * would be a socket belonging to something else. macOS and Linux both get the
 * real engine when a daemon is listening, and both fall back to the simulation
 * when one is not — falling back rather than failing is what lets the app open
 * and offer to install one.
 *
 * Nothing below this line asks what OS it is on. When the engine needs to know
 * whether routes and DNS are managed, it reads `capabilities` from `Hello`,
 * which the daemon reports rather than the client inferring.
 */
internal fun selectEngine(
    osName: String,
    socketExists: Boolean,
    scope: CoroutineScope,
): DesktopEngine =
    if ((osName.startsWith("Mac") || osName.startsWith("Linux")) && socketExists) {
        ShoesDaemonEngine(DaemonClient(DaemonChannel.open(DaemonPaths.socket)), scope)
    } else {
        SimulatedEngine(scope)
    }
```

In `main()`, replace the engine construction:

```kotlin
    val engine =
        selectEngine(
            osName = System.getProperty("os.name").orEmpty(),
            socketExists = java.nio.file.Files.exists(DaemonPaths.socket),
            scope = scope,
        )
    val controller = DesktopVpnController(engine, paths, EngineLog(store), scope)
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*EngineSelectionTest*'`
Expected: PASS, five tests.

- [ ] **Step 5: Run the whole gate**

Run: `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1 ./gradlew :desktopApp:test :sharedUI:desktopTest :shared:desktopTest ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Confirm the app still launches on the simulation**

Run: `./gradlew :desktopApp:run`
Expected: the window opens against `SimulatedEngine`, because no daemon is
installed yet. Connect and disconnect once to confirm the simulation still
drives the UI, then close it.

- [ ] **Step 7: Commit**

```bash
git add desktopApp/src
git commit -m "feat(desktop): choose the daemon engine on Linux and macOS alike"
```

---

### Task 6: Offer the install at startup

Replaces the macOS plan's Task 12. A native dialog in `Main.kt` rather than a
button in the shared Compose UI: the flow is desktop-only and OS-specific, and
`sharedUI` is the one place that must not branch.

**Files:**
- Modify: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/Main.kt`
- Create: `desktopApp/src/main/kotlin/com/github/kvn/desktopApp/daemon/InstallPrompt.kt`
- Test: `desktopApp/src/test/kotlin/com/github/kvn/desktopApp/daemon/InstallPromptTest.kt`

**Interfaces:**
- Consumes: `DaemonInstaller`, `DaemonPaths`.
- Produces: `fun shouldOfferInstall(osName: String, socketExists: Boolean, bundledBinaryPresent: Boolean): Boolean` and `fun askToInstall(): Boolean`.

- [ ] **Step 1: Write the failing test**

`InstallPromptTest.kt`:

```kotlin
package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InstallPromptTest {
    @Test
    fun offersOnLinuxWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Linux", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun offersOnMacOsWithNoSocketAndABundledBinary() {
        assertTrue(shouldOfferInstall("Mac OS X", socketExists = false, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietWhenTheDaemonIsAlreadyInstalled() {
        assertFalse(shouldOfferInstall("Linux", socketExists = true, bundledBinaryPresent = true))
    }

    @Test
    fun staysQuietInADevelopmentRunWithNothingToInstall() {
        // `./gradlew run` sets no resources directory, so there is no binary.
        // Offering an install that cannot succeed is worse than saying nothing.
        assertFalse(shouldOfferInstall("Linux", socketExists = false, bundledBinaryPresent = false))
    }

    @Test
    fun staysQuietOnWindows() {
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

/**
 * Deliberately does not name a platform's password dialog. The same sentence
 * has to be true under polkit on GNOME, polkit on KDE, and the macOS
 * administrator prompt.
 */
private const val MESSAGE =
    "KVN needs a small background helper to create the VPN interface and manage routes and DNS.\n\n" +
        "It is installed once, and you will be asked for your administrator password."

/**
 * Whether to offer the install at startup.
 *
 * Pure so the rule is testable without a window. Three conditions, and the
 * third matters: a development run has no packaged resources and so no binary
 * to install, and offering an install that cannot succeed is worse than
 * staying quiet.
 */
fun shouldOfferInstall(
    osName: String,
    socketExists: Boolean,
    bundledBinaryPresent: Boolean,
): Boolean =
    (osName.startsWith("Mac") || osName.startsWith("Linux")) &&
        !socketExists &&
        bundledBinaryPresent

/** Blocks on the AWT dialog; returns whether the user agreed. */
fun askToInstall(): Boolean =
    JOptionPane.showConfirmDialog(
        null,
        MESSAGE,
        TITLE,
        JOptionPane.OK_CANCEL_OPTION,
        JOptionPane.INFORMATION_MESSAGE,
    ) == JOptionPane.OK_OPTION

/** Shows why an install did not happen, with whatever the failure carried. */
fun reportInstallFailure(reason: String) {
    JOptionPane.showMessageDialog(null, reason, TITLE, JOptionPane.WARNING_MESSAGE)
}
```

- [ ] **Step 4: Run it to verify it passes**

Run: `./gradlew :desktopApp:test --tests '*InstallPromptTest*'`
Expected: PASS, five tests.

- [ ] **Step 5: Call it from `main()`**

Add these imports:

```kotlin
import com.github.kvn.desktopApp.daemon.DaemonInstaller
import com.github.kvn.desktopApp.daemon.askToInstall
import com.github.kvn.desktopApp.daemon.reportInstallFailure
import com.github.kvn.desktopApp.daemon.shouldOfferInstall
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
```

In `main()`, before the `selectEngine` call added in Task 5:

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
        // simulation and the user can install later, which is why the failure
        // is shown rather than thrown. The message carries the manual command.
        runBlocking { DaemonInstaller().install() }
            .onFailure {
                log.w(it) { "Daemon install did not complete" }
                reportInstallFailure(it.message ?: "The helper could not be installed.")
            }
    }
```

Then update the `selectEngine` call from Task 5 to reuse `osName` rather than
reading the property twice:

```kotlin
    val engine =
        selectEngine(
            osName = osName,
            socketExists = Files.exists(DaemonPaths.socket),
            scope = scope,
        )
```

`selectEngine` re-reads the socket, so a successful install is picked up on
this launch rather than the next.

- [ ] **Step 6: Run the gate**

Run: `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1 ./gradlew :desktopApp:test ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Confirm a development run still stays quiet**

Run: `./gradlew :desktopApp:run`
Expected: no install dialog — `bundledBinaryPresent` is false without packaged
resources. The window opens on the simulation. Close it.

- [ ] **Step 8: Commit**

```bash
git add desktopApp/src
git commit -m "feat(desktop): offer to install the daemon on first launch"
```

---

### Task 7: Build an RPM

Fedora and openSUSE are two of the five distributions in scope and neither
installs a `.deb`.

**Files:**
- Modify: `desktopApp/build.gradle.kts`

**Interfaces:**
- Consumes: nothing.
- Produces: the `packageRpm` Gradle task.

- [ ] **Step 1: Confirm the host can build RPMs**

Run: `rpmbuild --version`
Expected: a version string. If the command is missing, install it — on Fedora
`sudo dnf install rpm-build`, on Debian and Ubuntu `sudo apt install rpm`.
jpackage shells out to it, so this is a build-machine prerequisite rather than
something the project can carry.

- [ ] **Step 2: Add the format and the license type**

In `desktopApp/build.gradle.kts`, change the `targetFormats` line:

```kotlin
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
```

And extend the `linux { }` block:

```kotlin
            linux {
                iconFile.set(project.file("appIcons/LinuxIcon.png"))
                // jpackage passes this to --linux-rpm-license-type and refuses
                // to build an RPM without it. MIT is the project's licence.
                rpmLicenseType = "MIT"
                debMaintainer = "ayastrebov@gmail.com"
            }
```

- [ ] **Step 3: Build it**

Run: `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1 ./gradlew :desktopApp:packageRpm`
Expected: BUILD SUCCESSFUL, and an `.rpm` under
`desktopApp/build/compose/binaries/main/rpm/`.

**If it fails naming a missing option**, add that option to the `linux { }`
block rather than dropping the format — the message names the jpackage flag,
and Compose exposes each one as a property of the same name.

- [ ] **Step 4: Inspect what it contains**

```bash
rpm -qlp desktopApp/build/compose/binaries/main/rpm/*.rpm | head -30
```

Expected: paths under `/opt/kvn/`. The bundled daemon will appear under
`lib/app/resources/` once Task 3's download has run against a release that
ships it; until then the resources directory is empty, which is correct.

- [ ] **Step 5: Confirm the deb still builds**

Run: `./gradlew :desktopApp:packageDeb`
Expected: BUILD SUCCESSFUL. `debMaintainer` was added in Step 2 and is
required by jpackage for deb; this proves it did not break the format that
already worked.

- [ ] **Step 6: Commit**

```bash
git add desktopApp/build.gradle.kts
git commit -m "build(desktop): package an RPM beside the deb"
```

---

### Task 8: Documentation

**Files:**
- Modify: `CLAUDE.md`

- [ ] **Step 1: Update the platform table**

In the "Platform Architecture" section, replace the Desktop row of the engine
table:

```markdown
| Desktop (macOS, Linux) | Separate process (`shoesd`, a privileged system daemon) over gRPC on a Unix socket | `shoesd-<os>-<arch>.tar.gz`, fetched by `downloadShoesDaemon` and bundled in the app | desktopApp |
| Desktop (Windows) | Simulated (`SimulatedEngine`) | none bundled | desktopApp |
```

- [ ] **Step 2: Update the ASCII diagram**

In the same section, replace the `desktopApp` box's contents so it reads
`shoesd daemon` rather than `Simulated Engine`, and add a line below it:

```
   ┌─────────────┐
   │ desktopApp  │
   │             │
   │ shoesd      │
   │ (root       │
   │  daemon,    │
   │  gRPC/UDS)  │
   └─────────────┘
```

- [ ] **Step 3: Add the build commands**

Under "Build Commands", beside `downloadShoesAndroid`:

```bash
# Fetch the privileged desktop daemon (macOS and Linux only; no Windows asset)
./gradlew downloadShoesDaemon                     # → desktopApp/daemon/shoesd
./gradlew :desktopApp:packageRpm                  # Fedora/openSUSE installer
./gradlew :desktopApp:packageDeb                  # Debian/Ubuntu installer
```

`packageRpm` shells out to `rpmbuild`, so the build machine needs it —
`dnf install rpm-build` on Fedora, `apt install rpm` on Debian and Ubuntu.
It is a host prerequisite, not something the project can carry.

- [ ] **Step 4: Add the Key Technical Decisions bullet**

Replace the existing "**Desktop is a UI harness**" bullet with:

```markdown
- **Desktop drives a privileged daemon, not an in-process engine** —
  `shoesd` runs as root under launchd or systemd, owns the tunnel device,
  routes and DNS, and is reached over gRPC on a Unix domain socket
  authenticated by peer credentials. The tunnel outlives the app, so closing
  the window does not drop the VPN and a relaunch adopts the running session.
  The app bundles the binary but never executes it from the bundle —
  `shoesd install`, raised through `pkexec` on Linux and the administrator
  dialog on macOS, copies it somewhere root-owned first, because a root daemon
  running from a user-writable path is a privilege escalation. `selectEngine`
  in `Main.kt` is the only place that branches on the operating system;
  Windows stays on `SimulatedEngine`. `DaemonChannel` picks epoll or kqueue by
  asking Netty which loaded rather than by reading `os.name` — grpc-java's own
  Unix-socket provider is epoll-only, so naming the transport is what lets one
  code path serve both. See
  `docs/superpowers/specs/2026-09-04-macos-daemon-engine-design.md` and
  `docs/superpowers/specs/2026-09-04-linux-daemon-engine-design.md`.
```

- [ ] **Step 5: Note the Linux DNS split**

Add to the same section, after the "Encrypted DNS" bullet:

```markdown
- **On Linux the daemon picks a DNS backend at startup** — systemd-resolved
  where it is running (Fedora, Ubuntu), configuring the *tunnel's* link with a
  `~.` routing domain so nothing else competes for it, and a backed-up
  `/etc/resolv.conf` rewrite with an inotify watcher everywhere else (Debian,
  openSUSE, a default Arch install), because NetworkManager and `netconfig`
  both rewrite that file on their own schedule. Which one was chosen is
  logged, not inferred by the client.
```

- [ ] **Step 6: Run the gate and commit**

Run: `JAVA_HOME=/home/ayastrebov/.jdks/corretto-17.0.20.1 ./gradlew ktlintCheck detekt`
Expected: BUILD SUCCESSFUL.

```bash
git add CLAUDE.md
git commit -m "docs: record the desktop daemon engine on macOS and Linux"
```

---

### Task 9: Live verification

**Blocked** until the shoes work in `docs/shoes-agent-prompt-linux-daemon.md`
lands and a release ships `shoesd-linux-x86_64.tar.gz`. Nothing above depends
on it; this task is what turns a plan that compiles into one that works.

Not TDD-shaped, because none of it can be asserted from a test process: every
step needs root, a real network and a real tunnel.

- [ ] **Step 1: Fetch and package**

```bash
./gradlew downloadShoesDaemon
ls -l desktopApp/daemon/shoesd
./gradlew :desktopApp:packageRpm
```

Expected: `shoesd` present **and executable** — if the mode is `644`, Task 2's
`setExecutable` did not run, and that is the bug rather than a packaging one.

- [ ] **Step 2: Install from a packaged run**

```bash
sudo dnf install ./desktopApp/build/compose/binaries/main/rpm/*.rpm
/opt/kvn/bin/KVN
```

Expected: the install dialog appears, a polkit prompt follows, and afterwards
`/var/run/shoesd/shoesd.sock` exists.

```bash
ls -l /var/run/shoesd/
systemctl status shoesd
```

Expected: socket `srw-rw---- root:wheel`, and the unit active.

- [ ] **Step 3: Record the before state**

```bash
ip route show > /tmp/routes-before.txt
resolvectl status > /tmp/dns-before.txt
```

- [ ] **Step 4: Connect and carry traffic**

In the app, add a real VLESS or AmneziaWG server and connect.

```bash
ip route show | head
curl -s https://api.ipify.org; echo
```

Expected: `0.0.0.0/1` and `128.0.0.0/1` via the tunnel interface, a host route
for the server via `192.168.1.1`, and an exit IP that is the server's rather
than yours.

- [ ] **Step 5: Confirm DNS went to the tunnel link, not the physical one**

```bash
resolvectl status | grep -A5 'Link.*tun'
resolvectl status | grep -A5 'Link 2 (eno1)'
```

Expected: the tunnel link carries the selected resolvers and a `~.` routing
domain; `eno1` is **unchanged**. If `eno1`'s resolvers moved, the daemon
configured the wrong link and NetworkManager will undo it at the next renew.

- [ ] **Step 6: Disconnect and diff**

```bash
ip route show > /tmp/routes-after.txt
resolvectl status > /tmp/dns-after.txt
diff /tmp/routes-before.txt /tmp/routes-after.txt && echo "routes clean"
diff /tmp/dns-before.txt /tmp/dns-after.txt && echo "dns clean"
```

Expected: both empty.

- [ ] **Step 7: The tunnel outlives the app**

Connect, close the window, confirm `curl` still exits through the server, then
relaunch. Expected: the app shows Connected with its counters, adopted from
`GetStatus` rather than started fresh.

- [ ] **Step 8: Crash recovery**

```bash
sudo kill -9 "$(systemctl show -p MainPID --value shoesd)"
ip route show
```

Expected: the tunnel routes are gone **without the daemon doing anything** —
the kernel deletes them with the link. Note which entries survived; those are
what the recovery record has to undo, and the set should be the exclusion host
route only.

- [ ] **Step 9: Coexistence with Tailscale**

With `tailscale0` up, connect KVN and check both.

```bash
tailscale status | head -3
resolvectl status | grep -B2 -A6 'routing domain'
curl -s https://api.ipify.org; echo
```

Record what happens when two links both claim `~.`. This decides whether KVN
can be used on a machine that also runs Tailscale, so record the answer in
`docs/known-issues-*.md` whatever it is.

- [ ] **Step 10: The direct DNS backend**

On a Debian or openSUSE VM, repeat Steps 3–6, then reconnect the network
interface mid-session and confirm the watcher re-applies. After disconnect:

```bash
ls -l /etc/resolv.conf
```

Expected: still a symlink if it was one before, pointing where it pointed
before. A regular file here is the permanent-breakage case the spec warns
about.

- [ ] **Step 11: Record the results**

Write up Steps 1–10 in
`docs/superpowers/plans/notes/2026-09-04-linux-daemon-live-run.md` with the
actual diffs and the Tailscale finding, and commit it.

---

## After the plan

**Not done here, and tracked rather than forgotten:**

- **Windows.** Same protocol over a named pipe, which both grpc-java and tonic
  support. No design exists.
- **`bind_interface`.** `SO_BINDTODEVICE` would remove the exclusion host
  route and survive the proxy server's address changing, but it lives in the
  outbound section of the config and the daemon's contract is that it rewrites
  the TUN section only.
- **AppImage, Flatpak and an AUR PKGBUILD.** Arch users get the tarball today.
- **Kill switch.** `nftables` on Linux, `pf` on macOS. The daemon leaves room
  for it; nothing is built.
- **IPv6 inside the tunnel.** See the macOS design's IPv6 section, which
  applies unchanged.
