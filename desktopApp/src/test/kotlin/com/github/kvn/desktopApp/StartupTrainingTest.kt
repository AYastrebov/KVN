package com.github.kvn.desktopApp

import com.github.kvn.desktopApp.vpn.DesktopPaths
import com.github.kvn.viewmodel.configOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What keeps the packaging build's run of the app apart from the KVN of
 * whoever builds it.
 */
class StartupTrainingTest {
    private val dir = Files.createTempDirectory("kvn-training-test").toFile()
    private val vault = System.getProperty("ksafe.jvm.keyVault")

    @AfterTest
    fun restore() {
        if (vault ==
            null
        ) {
            System.clearProperty("ksafe.jvm.keyVault")
        } else {
            System.setProperty("ksafe.jvm.keyVault", vault)
        }
        dir.deleteRecursively()
    }

    @Test
    fun `only the property Compose sets makes a training run`() {
        assertTrue(isTrainingRun { if (it == "compose.aot.training-run") "true" else null })
        assertFalse(isTrainingRun { null })
        assertFalse(isTrainingRun { "false" })
    }

    @Test
    fun `the store and its key stay in the training directory`() {
        val store = trainingStore(DesktopPaths(Path(dir.path)))
        assertEquals(TRAINING_SNAPSHOT, runBlocking { store.loadOrThrow() })
        assertEquals("software", System.getProperty("ksafe.jvm.keyVault"))
        assertTrue(dir.walk().any { it.isFile })
    }

    /** An example host that cannot be reached by mistake, and nothing that would try. */
    @Test
    fun `the example server is complete and never probed`() {
        val saved = TRAINING_SNAPSHOT.configs.single()
        assertEquals(saved.id, TRAINING_SNAPSHOT.selectedId)
        assertEquals("vpn.example.com", assertNotNull(saved.configOrNull()).host)
        assertFalse(TRAINING_SNAPSHOT.probeLatency)
    }
}
