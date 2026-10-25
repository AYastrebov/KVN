package com.github.kvn.desktopApp.vpn

import com.github.kvn.engine.DnsChoice
import com.github.kvn.session.EngineEvent
import com.github.kvn.session.TunnelPlan
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SimulatedEngineTest {
    private val plan =
        TunnelPlan.of(
            TunnelPlan.parse("vless://00000000-0000-0000-0000-000000000000@203.0.113.7:443?security=none"),
            DnsChoice.Default,
            platformCarriesIpv6 = false,
        )

    @Test
    fun emitsRunningAfterTheConnectDelayThenTraffic() =
        runTest {
            val engine = SimulatedEngine(backgroundScope, connectDelay = 1500.milliseconds, tick = 1.seconds)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.collect { seen += it } }
            engine.start(plan)
            advanceTimeBy(1499)
            runCurrent()
            assertTrue(seen.isEmpty(), "nothing before the delay: $seen")
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf<EngineEvent>(EngineEvent.Running()), seen)
            advanceTimeBy(3000)
            runCurrent()
            assertEquals(4, seen.size, "$seen")
            val traffic = seen.drop(1).map { assertIs<EngineEvent.Traffic>(it) }
            assertTrue(
                traffic.zipWithNext().all { (a, b) ->
                    b.downloadBytes > a.downloadBytes && b.uploadBytes > a.uploadBytes
                },
            )
            engine.stop()
        }

    @Test
    fun stopEndsTheScriptAndNeverReportsDeath() =
        runTest {
            val engine = SimulatedEngine(backgroundScope, connectDelay = 100.milliseconds, tick = 1.seconds)
            val seen = mutableListOf<EngineEvent>()
            backgroundScope.launch { engine.events.collect { seen += it } }
            engine.start(plan)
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
            engine.start(plan)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(1, seen.count { it is EngineEvent.Running })
            engine.stop()
            engine.start(plan)
            advanceTimeBy(100)
            runCurrent()
            assertEquals(2, seen.count { it is EngineEvent.Running })
        }
}
