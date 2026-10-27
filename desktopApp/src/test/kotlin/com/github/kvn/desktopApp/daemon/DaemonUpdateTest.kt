package com.github.kvn.desktopApp.daemon

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DaemonUpdateTest {
    @Test
    fun versionsCompareByNumberNotByText() {
        assertEquals(true, isNewerVersion("0.8.3", "0.8.2"))
        assertEquals(true, isNewerVersion("0.10.0", "0.9.9"))
        assertEquals(true, isNewerVersion("1.0", "0.99.99"))
        assertEquals(false, isNewerVersion("0.8.2", "0.8.2"))
        assertEquals(false, isNewerVersion("0.8.1", "0.8.2"))
        assertEquals(false, isNewerVersion("0.8", "0.8.0"))
    }

    @Test
    fun prefixesAndSuffixesDoNotDecideAnything() {
        assertEquals(listOf(0, 8, 3), versionParts("v0.8.3"))
        assertEquals(listOf(0, 9, 0), versionParts("0.9.0-rc1"))
        assertEquals(false, isNewerVersion("v0.8.2", "0.8.2"))
    }

    @Test
    fun anUnreadableVersionIsNeverNewer() {
        assertNull(versionParts(""))
        assertNull(versionParts("dev"))
        assertNull(versionParts("0.8.x"))
        assertNull(isNewerVersion("0.8.3", ""))
        assertNull(isNewerVersion("unknown", "0.8.2"))
    }

    private fun look(
        os: String = "Mac OS X",
        socket: Boolean = true,
        bundled: Boolean = true,
        local: Boolean = false,
    ) = shouldLookForUpdate(os, socketExists = socket, bundledBinaryPresent = bundled, localBuild = local)

    @Test
    fun anUpdateIsLookedForOnlyWhereThereIsADaemonToReplaceAndARealOneToOffer() {
        assertTrue(look())
        assertFalse(look(socket = false))
        assertFalse(look(bundled = false))
        assertFalse(look(os = "FreeBSD"))
    }

    /** Review on #31: a local daemon bundled under the pin's VERSION would be offered as one release and be another. */
    @Test
    fun aBuildBundlingALocalDaemonOffersNoUpdate() {
        assertFalse(look(local = true))
    }

    private class Script(
        var running: RunningDaemon? = RunningDaemon("0.8.2", sessionRunning = false),
        var answer: Boolean = true,
        var installResult: Result<Unit> = Result.success(Unit),
        var comesUp: Boolean = true,
    ) : UpdateDialogs {
        val asked = mutableListOf<RunningDaemon>()
        var installs = 0
        val awaited = mutableListOf<String>()
        val reports = mutableListOf<String>()

        fun offer(bundled: String = "0.8.3") =
            DaemonUpdateOffer(
                bundledVersion = bundled,
                probe = { running },
                install = {
                    installs += 1
                    installResult
                },
                awaitVersion = {
                    awaited += it
                    comesUp
                },
                dialogs = this,
                strings =
                    HelperUpdateStrings(
                        title = "Update",
                        body = "%1\$s → %2\$s",
                        bodyConnected = "%1\$s → %2\$s, tunnel drops",
                        updateNow = "Update now",
                        later = "Later",
                        failed = "could not update",
                        notRunning = "did not start",
                    ),
            ).run()

        override fun ask(running: RunningDaemon): Boolean {
            asked += running
            return answer
        }

        override fun report(message: String) {
            reports += message
        }
    }

    @Test
    fun anOlderDaemonIsOfferedTheBundledOneAndWaitedOnUntilItAnswers() {
        val s = Script()
        assertEquals(UpdateOutcome.UPDATED, s.offer())
        assertEquals(listOf(RunningDaemon("0.8.2", false)), s.asked)
        assertEquals(1, s.installs)
        assertEquals(listOf("0.8.3"), s.awaited)
        assertTrue(s.reports.isEmpty())
    }

    @Test
    fun theSameOrANewerDaemonIsLeftAlone() {
        for (installed in listOf("0.8.3", "0.9.0")) {
            val s = Script(running = RunningDaemon(installed, sessionRunning = false))
            assertEquals(UpdateOutcome.NOT_NEEDED, s.offer())
            assertTrue(s.asked.isEmpty(), installed)
            assertEquals(0, s.installs)
        }
    }

    @Test
    fun noAnswerOrAnUnreadableVersionOffersNothing() {
        assertEquals(UpdateOutcome.NOT_NEEDED, Script(running = null).offer())
        val blank = Script(running = RunningDaemon("", sessionRunning = false))
        assertEquals(UpdateOutcome.NOT_NEEDED, blank.offer())
        assertTrue(blank.asked.isEmpty())
    }

    /** The question is asked with the session's state, so it can say the tunnel will drop. */
    @Test
    fun aRunningSessionReachesTheQuestion() {
        val s = Script(running = RunningDaemon("0.8.2", sessionRunning = true))
        s.offer()
        assertTrue(s.asked.single().sessionRunning)
    }

    @Test
    fun laterInstallsNothing() {
        val s = Script(answer = false)
        assertEquals(UpdateOutcome.DECLINED, s.offer())
        assertEquals(0, s.installs)
        assertTrue(s.reports.isEmpty())
    }

    @Test
    fun aFailedInstallIsReportedWithItsReason() {
        val s = Script(installResult = Result.failure(IllegalStateException("Installation was cancelled.")))
        assertEquals(UpdateOutcome.FAILED, s.offer())
        assertEquals(listOf("could not update\n\nInstallation was cancelled."), s.reports)
        assertTrue(s.awaited.isEmpty())
    }

    /** Installed but never answering with the new version: said, rather than carrying on as though it worked. */
    @Test
    fun anUpdateThatNeverAnswersIsReported() {
        val s = Script(comesUp = false)
        assertEquals(UpdateOutcome.DID_NOT_COME_UP, s.offer())
        assertEquals(listOf("did not start"), s.reports)
    }

    @Test
    fun theOfferIsOnlyEverAnUpgrade() {
        val s = Script(running = RunningDaemon("0.8.3", sessionRunning = false))
        assertEquals(UpdateOutcome.NOT_NEEDED, s.offer(bundled = "0.8.2"))
        assertFalse(s.installs > 0)
    }
}
