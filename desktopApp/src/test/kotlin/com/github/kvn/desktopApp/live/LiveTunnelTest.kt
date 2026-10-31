package com.github.kvn.desktopApp.live

import com.github.kvn.desktopApp.daemon.DaemonChannel
import com.github.kvn.desktopApp.daemon.DaemonClient
import com.github.kvn.desktopApp.daemon.DaemonPaths
import com.github.kvn.desktopApp.daemon.ShoesDaemonEngine
import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.desktopApp.vpn.EngineLog
import com.github.kvn.engine.DnsChoice
import com.github.kvn.engine.DnsProvider
import com.github.kvn.engine.LogFileStore
import com.github.kvn.engine.VpnState
import com.github.kvn.engine.advertisedIps
import com.github.kvn.engine.parseShareLink
import com.github.kvn.engine.resolveProxyHost
import com.github.kvn.engine.supportsIpv6
import com.github.kvn.session.CAPABILITY_IPV6
import com.github.kvn.session.TunnelController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import org.junit.Assume.assumeTrue
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Paths
import java.time.Duration
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.io.files.Path as KPath

/**
 * Names a file holding one share link. Unset — the normal case, including
 * every gate and CI run — and this test is skipped, not failed.
 */
private const val LINK_FILE_ENV = "KVN_LIVE_LINK_FILE"

/**
 * Optional: how long to keep the tunnel up once traffic has been seen, in
 * milliseconds, so a shell beside the test can look at the host or kill the
 * daemon while a session is live. Unset means stop as soon as the counters
 * moved.
 */
private const val HOLD_MS_ENV = "KVN_LIVE_HOLD_MS"

private const val CONNECT_TIMEOUT_MS = 45_000L
private const val TRAFFIC_TIMEOUT_MS = 15_000L
private const val STOP_TIMEOUT_MS = 20_000L

/** IPv4-only by design, so the v4 path is measured on its own. */
private const val EXIT_IP_URL = "https://api.ipify.org"

/** IPv6-only, so a success here means a v6 connection went somewhere — through the tunnel, or around it. */
private const val EXIT_IP6_URL = "https://api6.ipify.org"

/** The ULA the daemon puts on the device where it carries v6 (`host::TUNNEL_IPV6` in shoes). */
private const val TUNNEL_ULA = "fd00:6b76:6e00::2/64"
private val HTTP_TIMEOUT: Duration = Duration.ofSeconds(15)

/**
 * The one test that puts packets through a tunnel: the real
 * [TunnelController] over the real [ShoesDaemonEngine], against the
 * `shoesd` installed on this host. Everything else in this module proves the
 * client against a fake daemon; this is what proves "Connected" means
 * connected — the failure a simulation cannot catch is a tunnel that reports
 * healthy and carries nothing, and KVN has shipped that once already.
 *
 * Opt-in, and deliberately heavy-handed about it: it reroutes the whole host
 * for its duration, so it runs only when [LINK_FILE_ENV] names a link *and*
 * the daemon's socket exists. The link is read from a file rather than the
 * environment so a credential never appears in a process listing.
 *
 * Routes and DNS are read through each host's own tools -- `ip` and
 * `resolvectl` (the systemd-resolved backend) on Linux, `netstat` and
 * `scutil` on macOS, `Get-NetRoute`, NRPT and adapter DNS through PowerShell
 * on Windows. The resolv.conf backend wants its own snapshot; see the
 * live-run notes under `docs/superpowers/plans/notes/`.
 *
 * What it asserts, in order: the controller reaches Connected; the tunnel
 * routes (`0.0.0.0/1`, `128.0.0.0/1`, the v6 reject pair, the exclusion host
 * route) are in the table; the selected resolvers sit on the *tunnel* link
 * with a `~.` routing domain and no other link changed; the public exit
 * address changed; the counters move; and after stop, routes, DNS and the
 * exit address are exactly what they were. Each is a `curl` from the plan's
 * Task 9, made repeatable.
 */
class LiveTunnelTest {
    // This test is the composition root of its own run, exactly as `main()` is
    // of the app's, so the dispatcher is decided here rather than injected.
    @Suppress("InjectDispatcher")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun aRealTunnelCarriesTrafficAndRevertsTheHost() {
        val link = liveLinkOrSkip()
        val dns = DnsChoice.Preset(DnsProvider.Cloudflare)
        val before = HostSnapshot.takeOrSkip()
        val exitBefore = exitIp()
        val exitBefore6 = runCatching { exitIp6() }.getOrNull()
        report("exit address before: $exitBefore (v6: ${exitBefore6 ?: "none"})")

        val root = Files.createTempDirectory("kvn-live")
        val paths = DesktopPaths(KPath(root.toString())).ensureExists()
        val store = LogFileStore(paths.logDir)
        val channel = DaemonChannel.open(DaemonPaths.socket)
        val engine = ShoesDaemonEngine(DaemonClient(channel), scope, paths)
        val run = TunnelRun(engine)
        try {
            // The daemon's session is the host's, not this process's: one
            // that is already running belongs to whoever started it, and this
            // test must neither measure against it nor stop it. Skip rather
            // than fail — the user has a VPN up, which is not a defect. Inside
            // the try, so the skip still closes the channel and cancels the
            // engine's status watcher instead of leaving both to the test JVM.
            runBlocking { assumeIdle(engine) }
            val controller = TunnelController(engine, EngineLog(store), scope)
            run.controller = controller
            runBlocking {
                val excluded = resolveProxyHost(parseShareLink(link).host)
                controller.start(link, dns)
                controller.awaitConnected()
                run.owned = true
                // The daemon decides whether v6 is carried or dropped; the
                // assertions follow its word, which is the contract under test.
                val carrying = CAPABILITY_IPV6 in engine.capabilities()
                // The routes follow the daemon, but whether a v6 site answers
                // follows the peer too: one with no v6 side (SSTP, a WireGuard
                // peer without a v6 address) has v6 routed into the tunnel and
                // dropped there, so it may not exit either.
                val exitsV6 = carrying && parseShareLink(link).supportsIpv6()
                report(
                    "ipv6: " +
                        when {
                            exitsV6 -> "carried"
                            carrying -> "routed into the tunnel and dropped: the peer has no v6 side"
                            else -> "dropped by the platform's routes"
                        },
                )
                val during = HostSnapshot.take()
                during.assertTunnelApplied(before, excluded, dns.advertisedIps(), carrying)
                val exitDuring = exitIp()
                report("exit address through the tunnel: $exitDuring")
                assertNotEquals(exitBefore, exitDuring, "the public address did not change — traffic is not tunnelled")
                assertIpv6Exit(exitsV6, exitBefore6)
                val counters = controller.awaitTraffic()
                report("counters while connected: up ${counters.uploadBytes} B, down ${counters.downloadBytes} B")
                System.getenv(HOLD_MS_ENV)?.toLongOrNull()?.let { hold ->
                    report("holding the tunnel for $hold ms")
                    delay(hold)
                }
                controller.stop()
                controller.awaitDisconnected()
            }
        } finally {
            runBlocking { run.ensureStopped() }
            report("engine log:\n" + readEngineLog(store))
            scope.cancel()
            channel.shutdownNow()
        }

        assertEquals(null, run.cleanupProblem)
        assertEquals(before, HostSnapshot.take(), "routes or DNS did not come back to their pre-tunnel state")
        assertEquals(exitBefore, exitIp(), "the exit address did not come back after stop")
    }

    private suspend fun assumeIdle(engine: ShoesDaemonEngine) {
        val existing = engine.currentState()
        assumeTrue("the daemon already has a session running; this test will not touch it", existing?.running != true)
    }

    private fun liveLinkOrSkip(): String {
        val file = System.getenv(LINK_FILE_ENV)
        assumeTrue("$LINK_FILE_ENV is not set; skipping the live tunnel run", file != null)
        val socket = DaemonPaths.socket
        assumeTrue("no daemon socket at $socket; skipping the live tunnel run", Files.exists(socket))
        return Paths.get(checkNotNull(file)).readText().trim()
    }
}

@Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
private suspend fun TunnelController.awaitConnected() {
    val reached =
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            state.first { it is VpnState.Connected || it is VpnState.Error }
        } ?: fail("not Connected after ${CONNECT_TIMEOUT_MS} ms; last state ${state.value}")
    if (reached is VpnState.Error) fail("the controller reported an error: ${reached.reason}", reached.cause)
}

/** Counters are decoration on Connected, so this waits for the first non-zero download. */
@Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
private suspend fun TunnelController.awaitTraffic(): VpnState.Connected =
    withTimeoutOrNull(TRAFFIC_TIMEOUT_MS) {
        state.first { it is VpnState.Connected && it.downloadBytes > 0 } as VpnState.Connected
    } ?: fail("the counters never moved within ${TRAFFIC_TIMEOUT_MS} ms: ${state.value}")

@Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
private suspend fun TunnelController.awaitDisconnected() {
    val reached =
        withTimeoutOrNull(STOP_TIMEOUT_MS) {
            state.first { it is VpnState.Disconnected || it is VpnState.Error }
        } ?: fail("not Disconnected after ${STOP_TIMEOUT_MS} ms; last state ${state.value}")
    if (reached is VpnState.Error) fail("stop ended in an error: ${reached.reason}", reached.cause)
}

/**
 * What this run owns at the daemon, kept apart from the controller's state:
 * the `finally` arm decides from this, not from what the UI happens to show,
 * so it stops exactly the session this test started — through an Error or a
 * stop still in flight — and never one it did not.
 */
private class TunnelRun(
    private val engine: ShoesDaemonEngine,
) {
    var controller: TunnelController? = null

    /** Set the moment the controller reached Connected: the daemon accepted this run's Start. */
    @Volatile
    var owned = false

    /** Set when the cleanup could not confirm the host was restored; asserted on after the `finally`. */
    @Volatile
    var cleanupProblem: String? = null

    /**
     * Whether the session at the daemon is this run's. [owned] once Connected
     * was seen. Before that, a Start still in flight when the test gave up
     * counts too: the daemon was idle at the check, and a Start another client
     * slipped in ahead of ours is refused with ALREADY_EXISTS — Error, not
     * Connecting — so a session running under Connecting can only be ours.
     * Anything else (a refused Start, nothing started) is left alone.
     */
    private suspend fun ownsSession(): Boolean =
        owned ||
            (controller?.state?.value is VpnState.Connecting && daemonRunning() == true)

    private suspend fun daemonRunning(): Boolean? = runCatching { engine.currentState()?.running }.getOrNull()

    /**
     * The `finally` arm: whatever an assertion left behind, the host must not
     * stay rerouted because a test failed. Waits out a stop the test already
     * sent, retries one that failed, and when the controller still cannot
     * confirm Disconnected asks the daemon itself before giving up — loudly,
     * through [cleanupProblem], not with a line in the output alone.
     */
    suspend fun ensureStopped() {
        val controller = controller
        if (controller == null || !ownsSession()) return
        // Connecting, Connected, or an Error from a failed stop: send one.
        // Disconnecting: the test's own stop() is still in flight; wait for it.
        if (controller.state.value !is VpnState.Disconnecting) controller.stop()
        var settled = controller.awaitSettled()
        if (settled !is VpnState.Disconnected) {
            report("stop did not confirm ($settled); retrying")
            controller.stop()
            settled = controller.awaitSettled()
        }
        if (settled !is VpnState.Disconnected) recordUnconfirmedStop(settled)
    }

    /** The controller could not confirm Disconnected; the daemon's own answer decides how loud to be. */
    private suspend fun recordUnconfirmedStop(settled: VpnState?) {
        val running = daemonRunning()
        if (running == false) {
            report("the controller shows $settled but the daemon reports no session; the host should be restored")
        } else {
            cleanupProblem =
                "the tunnel may still be up after this test (controller: $settled, daemon running: $running); " +
                "check `systemctl status shoesd` (Linux), " +
                "`sudo launchctl print system/com.shoesproxy.daemon` (macOS) or `sc.exe query shoesd` (Windows)"
            report("WARNING: $cleanupProblem")
        }
    }
}

@Suppress("RedundantSuspendModifier") // false positive: the body suspends inside withTimeoutOrNull
private suspend fun TunnelController.awaitSettled(): VpnState? =
    withTimeoutOrNull(STOP_TIMEOUT_MS) {
        state.first { it is VpnState.Disconnected || it is VpnState.Error }
    }

private fun readEngineLog(store: LogFileStore): String =
    runCatching { SystemFileSystem.source(store.currentPath()).buffered().use { it.readString() } }
        .getOrElse { "(no engine log: ${it.message})" }

private fun exitIp(): String = fetch(EXIT_IP_URL)

private fun exitIp6(): String = fetch(EXIT_IP6_URL)

private fun fetch(url: String): String {
    val client = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build()
    val request =
        HttpRequest
            .newBuilder(URI.create(url))
            .timeout(HTTP_TIMEOUT)
            .GET()
            .build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    check(response.statusCode() == 200) { "$url answered ${response.statusCode()}" }
    return response.body().trim()
}

/**
 * Carrying: a v6 connection goes through the tunnel and exits at the server,
 * so the address a v6-only site sees changes. Dropping: the reject route
 * answers the connection at once and nothing exits over v6 at all. A host
 * with no v6 of its own can only show the second half of the carrying case.
 */
private fun assertIpv6Exit(
    carrying: Boolean,
    before6: String?,
) {
    // Timed: where v6 is dropped, how fast the refusal comes decides how long
    // a dual-stack client stalls before falling back to v4 -- a reject route
    // answers at once, a blackhole makes it wait out the timeout. Windows has
    // only the second kind (a route to loopback), so this is the number that
    // says what Happy Eyeballs costs there.
    val started = System.nanoTime()
    val during6 = runCatching { exitIp6() }.getOrNull()
    val elapsedMs = (System.nanoTime() - started) / 1_000_000
    report("v6 exit address through the tunnel: ${during6 ?: "none"} (answered in $elapsedMs ms)")
    if (carrying) {
        assertTrue(during6 != null, "carrying v6, a v6 site must be reachable through the tunnel")
        if (before6 != null) {
            assertNotEquals(before6, during6, "the v6 exit address did not change — v6 is not tunnelled")
        }
    } else {
        assertTrue(during6 == null, "dropping v6, no v6 connection may succeed: it exited at $during6")
    }
}

private fun report(line: String) {
    println("[live-tunnel] $line")
}

/**
 * What the daemon is allowed to change on this host, and the assertions on
 * it while connected. One flow for every platform -- the test above -- and
 * one snapshot per host-networking backend, because each reads routes and
 * DNS through its own tools: [LinuxHostSnapshot] (`ip`, systemd-resolved),
 * [MacHostSnapshot] (`netstat`, `scutil`) and [WindowsHostSnapshot]
 * (`Get-NetRoute`, NRPT). Equality is the
 * before/after check, so each keeps only what must come back exactly.
 */
private sealed interface HostSnapshot {
    fun assertTunnelApplied(
        before: HostSnapshot,
        excluded: String,
        resolvers: List<String>,
        carrying: Boolean,
    )

    companion object {
        private val osName = System.getProperty("os.name").orEmpty()

        fun take(): HostSnapshot =
            when {
                osName.startsWith("Windows") -> WindowsHostSnapshot.take()
                osName.startsWith("Mac") -> MacHostSnapshot.take()
                else -> LinuxHostSnapshot.take()
            }

        /**
         * The first snapshot doubles as the precondition check: a host whose
         * tools this test cannot read yet (macOS, the `resolv.conf` backend)
         * is a skip, not a failure of the tunnel.
         */
        fun takeOrSkip(): HostSnapshot {
            val attempt = runCatching { take() }
            assumeTrue(
                "cannot snapshot this host's routes and DNS: ${attempt.exceptionOrNull()?.message}",
                attempt.isSuccess,
            )
            return attempt.getOrThrow()
        }
    }
}

/**
 * Linux, read the way an administrator would read it. `resolvectl dns` and
 * `resolvectl domain` rather than `resolvectl status`: the status output
 * carries "Current DNS Server", which resolved rotates on its own and would
 * make the before/after comparison flaky.
 */
private data class LinuxHostSnapshot(
    val routes4: String,
    val routes6: String,
    val dns: String,
    val domains: String,
    val resolvConf: String,
) : HostSnapshot {
    fun tunnelInterface(): String? = TUNNEL_ROUTE.find(routes4)?.groupValues?.get(1)

    override fun assertTunnelApplied(
        before: HostSnapshot,
        excluded: String,
        resolvers: List<String>,
        carrying: Boolean,
    ) {
        before as LinuxHostSnapshot
        val tun = tunnelInterface() ?: fail("no 0.0.0.0/1 route in the table while Connected:\n$routes4")
        report("tunnel interface: $tun")
        report("IPv4 routes while connected:\n$routes4")
        report("IPv6 routes while connected:\n$routes6")
        report("resolvers while connected:\n$dns$domains")
        assertTrue("128.0.0.0/1 dev $tun" in routes4, "the upper half-route is missing:\n$routes4")
        val gateway = DEFAULT_GATEWAY.find(before.routes4)?.groupValues?.get(1)
        if (gateway != null) {
            assertTrue(
                Regex("""^${Regex.escape(excluded)} via ${Regex.escape(gateway)}\b""", RegexOption.MULTILINE)
                    .containsMatchIn(routes4),
                "no host route keeping $excluded outside the tunnel via $gateway:\n$routes4",
            )
        }
        assertIpv6Routes(tun, carrying)
        assertDnsOnTunnelLink(before, tun, resolvers)
    }

    /** Via the device with the ULA on it when carried; rejects when dropped. Never neither. */
    private fun assertIpv6Routes(
        tun: String,
        carrying: Boolean,
    ) {
        if (carrying) {
            assertTrue("::/1 dev $tun" in routes6, "the ::/1 route via the device is missing:\n$routes6")
            assertTrue("8000::/1 dev $tun" in routes6, "the 8000::/1 route via the device is missing:\n$routes6")
            assertFalse("unreachable ::/1" in routes6, "a reject route is left beside the carried v6:\n$routes6")
            val addresses = sh("ip", "-6", "addr", "show", "dev", tun)
            assertTrue(TUNNEL_ULA in addresses, "the device has no ULA, so v6 has no source:\n$addresses")
        } else {
            assertTrue("unreachable ::/1" in routes6, "the ::/1 reject route is missing:\n$routes6")
            assertTrue("unreachable 8000::/1" in routes6, "the 8000::/1 reject route is missing:\n$routes6")
        }
    }

    private fun assertDnsOnTunnelLink(
        before: LinuxHostSnapshot,
        tun: String,
        resolvers: List<String>,
    ) {
        val tunDns = dns.lines().firstOrNull { "($tun)" in it } ?: fail("resolved has no DNS entry for $tun:\n$dns")
        resolvers.forEach { assertTrue(it in tunDns, "$it is not a resolver on $tun: $tunDns") }
        val tunDomain =
            domains.lines().firstOrNull { "($tun)" in it } ?: fail("resolved has no domain entry for $tun:\n$domains")
        assertTrue("~." in tunDomain, "$tun does not carry the ~. routing domain: $tunDomain")
        assertEquals(before.dns.lines(), dns.lines().filterNot { "($tun)" in it }, "another link's resolvers changed")
        assertEquals(
            before.domains.lines(),
            domains.lines().filterNot { "($tun)" in it },
            "another link's routing domains changed",
        )
        assertEquals(before.resolvConf, resolvConf, "/etc/resolv.conf changed under the resolved backend")
    }

    companion object {
        private val TUNNEL_ROUTE = Regex("""^0\.0\.0\.0/1 dev (\S+)""", RegexOption.MULTILINE)
        private val DEFAULT_GATEWAY = Regex("""^default via (\S+)""", RegexOption.MULTILINE)

        /** The kernel counts a router-advertised route's lifetime down in `ip route show`; not a change. */
        private val EXPIRES = Regex(""" expires \d+sec""")

        /** Fails on a host without `ip` or `resolvectl`; [HostSnapshot.takeOrSkip] turns that into a skip. */
        fun take(): LinuxHostSnapshot =
            LinuxHostSnapshot(
                routes4 = sh("ip", "-4", "route", "show").replace(EXPIRES, ""),
                routes6 = sh("ip", "-6", "route", "show").replace(EXPIRES, ""),
                dns = sh("resolvectl", "dns"),
                domains = sh("resolvectl", "domain"),
                resolvConf = resolvConf(),
            )

        /** The link target where `/etc/resolv.conf` is one, else its contents — either must come back unchanged. */
        private fun resolvConf(): String {
            val path = Paths.get("/etc/resolv.conf")
            return if (Files.isSymbolicLink(path)) Files.readSymbolicLink(path).toString() else path.readText()
        }
    }
}

/**
 * Windows, read through PowerShell the way an administrator would, keeping
 * only fields that must come back exactly: a route is its prefix, interface
 * and next hop (metrics and lifetimes move on their own), an NRPT rule its
 * namespace, servers and comment, an adapter's DNS its alias and servers.
 * Sorted, so the order PowerShell happens to list things in is not a change.
 *
 * Every line names its interface by alias, and the daemon's adapter is
 * always `shoesd` -- the device policy in shoes fixes the name, because a
 * wintun adapter's GUID is derived from it.
 */
private data class WindowsHostSnapshot(
    val routes4: List<String>,
    val routes6: List<String>,
    val nrpt: List<String>,
    val adapterDns: List<String>,
    /**
     * The lowest-metric `0.0.0.0/0` next hop. Already implied by [routes4],
     * which carries the default route, so it adds nothing to equality that
     * the routes do not -- as on Linux, where the default route is a line of
     * `ip route show`.
     */
    val defaultGateway: String?,
    /** The loopback interface's alias, where the daemon sends the v6 halves it does not carry. */
    val loopback: String,
) : HostSnapshot {
    override fun assertTunnelApplied(
        before: HostSnapshot,
        excluded: String,
        resolvers: List<String>,
        carrying: Boolean,
    ) {
        before as WindowsHostSnapshot
        report("IPv4 routes while connected:\n${routes4.joinToString("\n")}")
        report("IPv6 routes while connected:\n${routes6.joinToString("\n")}")
        report("NRPT while connected:\n${nrpt.joinToString("\n")}")
        report("adapter DNS while connected:\n${adapterDns.joinToString("\n")}")

        assertTrue("0.0.0.0/1 $ADAPTER 0.0.0.0" in routes4, "the lower half-route is missing:\n$routes4")
        assertTrue("128.0.0.0/1 $ADAPTER 0.0.0.0" in routes4, "the upper half-route is missing:\n$routes4")
        val gateway = before.defaultGateway
        if (gateway != null) {
            assertTrue(
                routes4.any { it.startsWith("$excluded/32 ") && it.endsWith(" $gateway") },
                "no host route keeping $excluded outside the tunnel via $gateway:\n$routes4",
            )
        }
        assertIpv6Routes(carrying)
        assertDns(before, resolvers)
    }

    /**
     * Via the adapter when carried; when dropped -- all the Windows arm does
     * today (`carries_ipv6` is false there) -- the two halves go to the
     * loopback interface, which drops them, the nearest Windows has to a
     * reject route. Never neither.
     */
    private fun assertIpv6Routes(carrying: Boolean) {
        val via = if (carrying) ADAPTER else loopback
        val other = if (carrying) loopback else ADAPTER
        for (half in listOf("::/1", "8000::/1")) {
            assertTrue(routes6.any { it.startsWith("$half $via ") }, "the $half route via $via is missing:\n$routes6")
            assertFalse(routes6.any { it.startsWith("$half $other ") }, "a $half route via $other is left:\n$routes6")
        }
    }

    /**
     * One NRPT rule for `.` naming exactly the session's resolvers -- what
     * stops multi-homed resolution leaking lookups around the tunnel -- the
     * same resolvers on the tunnel adapter, and no other rule or adapter
     * changed. Exact sets, not "contains": a stray server beside the
     * session's -- the LAN's router, say -- is a lookup that leaves the
     * tunnel.
     */
    private fun assertDns(
        before: WindowsHostSnapshot,
        resolvers: List<String>,
    ) {
        val expected = resolvers.toSet()
        val ours = nrpt.filter { it.endsWith(" shoesd") }
        assertEquals(1, ours.size, "expected exactly one NRPT rule of shoesd's:\n$nrpt")
        val rule = ours.single()
        assertTrue(rule.startsWith(". "), "shoesd's NRPT rule is not for the . namespace: $rule")
        // `<namespace> <server,server> <comment>`
        assertEquals(expected, servers(rule.split(' ')[1]), "shoesd's NRPT rule names other servers: $rule")
        assertEquals(before.nrpt, nrpt - ours.toSet(), "another NRPT rule changed")

        // `<alias> <family> <server,server>`, one line per address family
        val tunnel = adapterDns.filter { it.startsWith("$ADAPTER ") }
        assertEquals(
            expected,
            tunnel.flatMap { servers(it.substringAfterLast(' ')) }.toSet(),
            "$ADAPTER's resolvers are not exactly the session's:\n$adapterDns",
        )
        assertEquals(before.adapterDns, adapterDns - tunnel.toSet(), "another adapter's resolvers changed")
    }

    companion object {
        private const val ADAPTER = "shoesd"

        /**
         * What a section header starts with. Not `#`: PowerShell's progress
         * stream serialises as a `#< CLIXML` block, and a parser keyed on `#`
         * once filed every IPv4 route under it.
         */
        private const val SECTION = "@@"

        /**
         * A v6 `/128`: the host route Windows keeps for each local address,
         * temporary (privacy) ones included, which it rotates and expires on
         * its own schedule -- the counterpart of the `expires` the Linux
         * snapshot strips. The daemon adds no v6 host route, its exclusion
         * being IPv4, so nothing it does is lost with them.
         */
        private fun isHostRoute6(line: String) = line.substringBefore(' ').endsWith("/128")

        /** A snapshot line's comma-joined server list, as a set. */
        private fun servers(field: String) = field.split(',').filter { it.isNotEmpty() }.toSet()

        fun take(): WindowsHostSnapshot {
            val text =
                powershell(
                    """
                    ${'$'}ErrorActionPreference = 'Stop'
                    # Progress records arrive as a `#< CLIXML` block, which nothing here wants.
                    ${'$'}ProgressPreference = 'SilentlyContinue'
                    # Interface names are localised; the console code page would mangle them.
                    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
                    function Routes(${'$'}family) {
                        Get-NetRoute -AddressFamily ${'$'}family -PolicyStore ActiveStore |
                            ForEach-Object { "${'$'}(${'$'}_.DestinationPrefix) ${'$'}(${'$'}_.InterfaceAlias) ${'$'}(${'$'}_.NextHop)" } |
                            Sort-Object -Unique
                    }
                    "@@routes4"; Routes IPv4
                    "@@routes6"; Routes IPv6
                    "@@nrpt"
                    Get-DnsClientNrptRule |
                        ForEach-Object { "${'$'}((${'$'}_.Namespace) -join ',') ${'$'}((${'$'}_.NameServers) -join ',') ${'$'}(${'$'}_.Comment)" } |
                        Sort-Object
                    "@@dns"
                    Get-DnsClientServerAddress | Where-Object { ${'$'}_.ServerAddresses } |
                        ForEach-Object { "${'$'}(${'$'}_.InterfaceAlias) ${'$'}(${'$'}_.AddressFamily) ${'$'}((${'$'}_.ServerAddresses) -join ',')" } |
                        Sort-Object
                    "@@loopback"
                    # By index, not by name: the alias is localised on some editions.
                    (Get-NetIPInterface -AddressFamily IPv6 -InterfaceIndex ([System.Net.NetworkInformation.NetworkInterface]::IPv6LoopbackInterfaceIndex)).InterfaceAlias
                    "@@gateway"
                    Get-NetRoute -DestinationPrefix 0.0.0.0/0 -ErrorAction SilentlyContinue |
                        Sort-Object { ${'$'}_.RouteMetric + (Get-NetIPInterface -InterfaceIndex ${'$'}_.InterfaceIndex -AddressFamily IPv4).InterfaceMetric } |
                        Select-Object -First 1 -ExpandProperty NextHop
                    """.trimIndent(),
                )
            val sections = mutableMapOf<String, MutableList<String>>()
            var current = ""
            for (line in text.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                if (line.startsWith(SECTION)) current = line else sections.getOrPut(current) { mutableListOf() } += line
            }
            return WindowsHostSnapshot(
                routes4 = sections["@@routes4"].orEmpty(),
                routes6 = sections["@@routes6"].orEmpty().filterNot(::isHostRoute6),
                nrpt = sections["@@nrpt"].orEmpty(),
                adapterDns = sections["@@dns"].orEmpty(),
                defaultGateway = sections["@@gateway"]?.firstOrNull(),
                loopback = sections["@@loopback"]?.firstOrNull() ?: error("no IPv6 loopback interface"),
            )
        }
    }
}

/**
 * macOS, read the way an administrator would: `netstat -rn` for the routes
 * and `scutil` for the dynamic store, which is where `shoesd` writes DNS --
 * on the primary service's `State:` and `Setup:` keys, by service id.
 *
 * A route is its destination, gateway, flags and interface; the expiry
 * column counts down on its own. Cloned rows (`W`: ARP and neighbour cache
 * entries, per-destination clones) come and go with traffic and are left out
 * -- the daemon adds none of them.
 */
private data class MacHostSnapshot(
    val routes4: List<String>,
    val routes6: List<String>,
    /** Every service's `State:` and `Setup:` DNS key and the global one, as `scutil` shows them. */
    val dns: Map<String, String>,
    val primaryService: String,
    val defaultGateway: String?,
) : HostSnapshot {
    override fun assertTunnelApplied(
        before: HostSnapshot,
        excluded: String,
        resolvers: List<String>,
        carrying: Boolean,
    ) {
        before as MacHostSnapshot
        report("IPv4 routes while connected:\n${routes4.joinToString("\n")}")
        report("IPv6 routes while connected:\n${routes6.joinToString("\n")}")
        report("DNS while connected:\n${dns.entries.joinToString("\n") { "${it.key}\n${it.value}" }}")

        val tun =
            interfaceOf(routes4, LOWER_HALF4)
                ?: fail("no 0.0.0.0/1 route in the table while Connected:\n$routes4")
        report("tunnel interface: $tun")
        assertTrue(tun.startsWith("utun"), "the lower half-route is not on a utun: $tun")
        assertEquals(tun, interfaceOf(routes4, UPPER_HALF4), "the upper half-route is missing or elsewhere:\n$routes4")
        val gateway = before.defaultGateway
        if (gateway != null) {
            assertTrue(
                routes4.any { it.split(' ').let { f -> f[0] == excluded && f[1] == gateway } },
                "no host route keeping $excluded outside the tunnel via $gateway:\n$routes4",
            )
        }
        assertIpv6Routes(tun, carrying)
        assertDns(before, resolvers)
    }

    /** Via the utun with the ULA on it when carried; reject routes when dropped. Never neither. */
    private fun assertIpv6Routes(
        tun: String,
        carrying: Boolean,
    ) {
        for (half in listOf("::/1", "8000::/1")) {
            val row = routes6.firstOrNull { it.substringBefore(' ') == half } ?: fail("no $half route:\n$routes6")
            val fields = row.split(' ')
            val flags = fields[2]
            val netif = fields[3]
            if (carrying) {
                assertEquals(tun, netif, "the $half route is not on the tunnel: $row")
                assertFalse('R' in flags, "the $half route is a reject route beside the carried v6: $row")
            } else {
                assertTrue('R' in flags, "the $half route is not a reject route: $row")
            }
        }
        if (carrying) {
            val addresses = sh("ifconfig", tun)
            assertTrue(
                TUNNEL_ULA.substringBefore('/') in addresses,
                "the utun has no ULA, so v6 has no source:\n$addresses",
            )
        }
    }

    /**
     * The primary service's two keys name exactly the session's resolvers --
     * a stray server beside them is a lookup that leaves the tunnel -- and no
     * other service's DNS changed. The global key is derived from the
     * services, so it is compared only after stop.
     */
    private fun assertDns(
        before: MacHostSnapshot,
        resolvers: List<String>,
    ) {
        val ours = listOf(stateKey(primaryService), setupKey(primaryService))
        for (key in ours) {
            val shown = dns[key] ?: fail("no $key while Connected:\n$dns")
            assertEquals(
                resolvers.toSet(),
                serverAddresses(shown),
                "$key does not name exactly the session's resolvers:\n$shown",
            )
        }
        val untouched = { m: Map<String, String> -> m.filterKeys { it !in ours && it != GLOBAL_DNS } }
        assertEquals(untouched(before.dns), untouched(dns), "another service's DNS changed")
    }

    companion object {
        private val LOWER_HALF4 = setOf("0/1", "0.0.0.0/1")
        private val UPPER_HALF4 = setOf("128/1", "128.0/1", "128.0.0.0/1")
        private const val GLOBAL_DNS = "State:/Network/Global/DNS"

        /** `<index> : <address>` inside a `ServerAddresses` array. */
        private val ARRAY_ENTRY = Regex("""^\s*\d+ : (\S+)$""", RegexOption.MULTILINE)

        private fun stateKey(service: String) = "State:/Network/Service/$service/DNS"

        private fun setupKey(service: String) = "Setup:/Network/Service/$service/DNS"

        private fun interfaceOf(
            routes: List<String>,
            destinations: Set<String>,
        ): String? = routes.firstOrNull { it.substringBefore(' ') in destinations }?.split(' ')?.get(3)

        private fun serverAddresses(shown: String): Set<String> {
            val array = shown.substringAfter("ServerAddresses : <array> {", "").substringBefore('}')
            return ARRAY_ENTRY.findAll(array).map { it.groupValues[1] }.toSet()
        }

        /** `<destination> <gateway> <flags> <netif>`, cloned rows dropped, sorted. */
        private fun routes(family: String): List<String> =
            sh("netstat", "-rn", "-f", family)
                .lines()
                .map { it.trim().split(Regex("""\s+""")) }
                .filter { it.size >= 4 && it[0] != "Destination" && it[0] != "Routing" && it[0] != "Internet:" }
                .filter { it[0] != "Internet6:" && 'W' !in it[2] }
                .map { it.take(4).joinToString(" ") }
                .sorted()

        /** Each command's output, one `show` or `list` per key. */
        private fun scutil(command: String): String {
            val process = ProcessBuilder("scutil").redirectErrorStream(true).start()
            process.outputStream.bufferedWriter().use { it.write("$command\n") }
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "scutil exited ${process.exitValue()}:\n$output" }
            return output
        }

        private fun keys(pattern: String): List<String> =
            Regex("""subKey \[\d+] = (\S+)""").findAll(scutil("list $pattern")).map { it.groupValues[1] }.toList()

        private val PRIMARY_SERVICE = Regex("""PrimaryService : (\S+)""")

        /**
         * Whether this Mac has a primary IPv4 service -- a network connection
         * carrying the default route. None with Wi-Fi and Ethernet down, or on
         * an IPv6-only network, and then there is nothing to snapshot DNS on.
         */
        fun hasPrimaryService(): Boolean = PRIMARY_SERVICE.containsMatchIn(scutil("show State:/Network/Global/IPv4"))

        fun take(): MacHostSnapshot {
            val global = scutil("show State:/Network/Global/IPv4")
            val primary =
                PRIMARY_SERVICE.find(global)?.groupValues?.get(1)
                    ?: error("no primary IPv4 service:\n$global")
            val dnsKeys =
                keys("State:/Network/Service/[^/]+/DNS") + keys("Setup:/Network/Service/[^/]+/DNS") + GLOBAL_DNS
            val routes4 = routes("inet")
            return MacHostSnapshot(
                routes4 = routes4,
                routes6 = routes("inet6"),
                dns = dnsKeys.sorted().associateWith { scutil("show $it").trim() },
                primaryService = primary,
                defaultGateway = Regex("""Router : (\S+)""").find(global)?.groupValues?.get(1),
            )
        }
    }
}

/** A command's output, failing on a non-zero exit. */
private fun sh(vararg command: String): String {
    val process = ProcessBuilder(command.toList()).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    val code = process.waitFor()
    check(code == 0) { "${command.joinToString(" ")} exited $code:\n$output" }
    return output
}

/**
 * As `-EncodedCommand`, for the reason `UacElevation` gives: `ProcessBuilder`
 * quotes an argument for the Windows command line without escaping the
 * double quotes inside it, so a `-Command` script loses its own quotes.
 *
 * Stdout only: stderr carries PowerShell's own serialised records, which are
 * not part of the answer -- they go into the failure message instead.
 */
private fun powershell(script: String): String {
    val encoded =
        java.util.Base64
            .getEncoder()
            .encodeToString(script.toByteArray(Charsets.UTF_16LE))
    val process =
        ProcessBuilder(
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-EncodedCommand",
            encoded,
        ).start()
    val errors =
        java.util.concurrent.CompletableFuture
            .supplyAsync { process.errorStream.bufferedReader().readText() }
    val output = process.inputStream.bufferedReader().readText()
    val code = process.waitFor()
    check(code == 0) { "powershell exited $code:\n$output\n${errors.get()}" }
    return output
}

/**
 * The Windows snapshot against this host, with no tunnel and no privilege:
 * the PowerShell parses, every section arrives, and the loopback alias the
 * v6 assertion keys on resolves. Cheap enough to run wherever the suite runs
 * on Windows, so a broken script fails here rather than half-way through a
 * live run that has already rerouted the host.
 *
 * Skipped, not failed, on a Windows host that cannot be snapshotted at all --
 * one without the networking cmdlets (Server Core, a container image) or
 * with IPv6 disabled, where the loopback index lookup throws. The skip is
 * decided by asking for those directly, so a script that merely broke still
 * fails here.
 */
class WindowsHostSnapshotTest {
    @Test
    fun aSnapshotOfThisHostReadsEverySection() {
        assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Windows"))
        assumeTrue("this host lacks the networking cmdlets or IPv6", snapshotPrerequisites())

        val snapshot = WindowsHostSnapshot.take()

        assertTrue(snapshot.routes4.any { it.startsWith("127.0.0.0/8 ") }, "no loopback v4 route:\n${snapshot.routes4}")
        assertTrue(snapshot.routes6.isNotEmpty(), "no v6 routes read")
        assertTrue(snapshot.loopback.isNotBlank(), "no loopback alias")
        assertTrue(snapshot.routes6.any { it.contains(" ${snapshot.loopback} ") }, "loopback alias matches no route")
        assertEquals(snapshot, WindowsHostSnapshot.take(), "two snapshots of an idle host differ")
    }

    private fun snapshotPrerequisites(): Boolean {
        val ipv6Loopback =
            java.net.NetworkInterface.networkInterfaces().anyMatch { nic ->
                nic.isLoopback && nic.inetAddresses().anyMatch { it is java.net.Inet6Address }
            }
        val cmdlets =
            listOf("Get-NetRoute", "Get-NetIPInterface", "Get-DnsClientNrptRule", "Get-DnsClientServerAddress")
        val found =
            runCatching {
                powershell("@(Get-Command ${cmdlets.joinToString(",")} -ErrorAction SilentlyContinue).Count").trim()
            }.getOrNull()
        return ipv6Loopback && found == cmdlets.size.toString()
    }
}

/**
 * The macOS snapshot against this host, with no tunnel and no privilege:
 * `netstat` and `scutil` parse, the primary service resolves, and two
 * snapshots of an idle host agree -- so a broken parser or a row that drifts
 * on its own fails here rather than half-way through a live run that has
 * already rerouted the host.
 *
 * Skipped, not failed, on a Mac with no network connection carrying the
 * default route (disconnected, or IPv6-only): that is the host's state, not
 * a regression. The skip asks for the primary service directly, so a parser
 * that broke still fails here.
 */
class MacHostSnapshotTest {
    @Test
    fun aSnapshotOfThisHostReadsRoutesAndDns() {
        assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Mac"))
        assumeTrue("this Mac has no primary IPv4 service (no network)", MacHostSnapshot.hasPrimaryService())

        val snapshot = MacHostSnapshot.take()

        assertTrue(snapshot.routes4.any { it.startsWith("127 ") }, "no loopback v4 route:\n${snapshot.routes4}")
        assertTrue(snapshot.routes6.any { it.startsWith("::1 ") }, "no loopback v6 route:\n${snapshot.routes6}")
        assertTrue(
            snapshot.dns.keys.any { snapshot.primaryService in it },
            "no DNS key for the primary service ${snapshot.primaryService}:\n${snapshot.dns.keys}",
        )
        assertEquals(snapshot, MacHostSnapshot.take(), "two snapshots of an idle host differ")
    }
}
