package com.github.kvn.desktopApp.storage

import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ConfigStoreMigrationTest {
    private val servers = ConfigSnapshot(selectedId = "a", sortByLatency = true)

    /** An in-memory slot whose steps can be made to fail or to corrupt. */
    private class FakeSlot(
        var value: ConfigSnapshot? = null,
    ) : SnapshotSlot {
        var failRead = false
        var failWrite = false
        var failDelete = false
        var corruptWrites = false
        var reads = 0
        var deletes = 0

        override suspend fun read(): ConfigSnapshot? {
            reads++
            if (failRead) error("read failed")
            return value
        }

        override suspend fun write(snapshot: ConfigSnapshot) {
            if (failWrite) error("write failed")
            value = if (corruptWrites) snapshot.copy(selectedId = "corrupt") else snapshot
        }

        override suspend fun delete() {
            deletes++
            if (failDelete) error("delete failed")
            value = null
        }
    }

    @Test
    fun `migrates the legacy snapshot and deletes only the legacy key`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot(servers)

            val choice = ConfigStoreMigration(current) { legacy }.run()

            assertEquals(StoreChoice.CURRENT, choice)
            assertEquals(servers, current.value)
            assertNull(legacy.value)
            assertEquals(1, legacy.deletes)
        }

    @Test
    fun `is a no-op without opening the legacy store when the current store has data`() =
        runTest {
            val current = FakeSlot(servers)
            var opened = false

            val choice =
                ConfigStoreMigration(current) {
                    opened = true
                    FakeSlot(ConfigSnapshot(selectedId = "older"))
                }.run()

            assertEquals(StoreChoice.CURRENT, choice)
            assertFalse(opened)
            assertEquals(servers, current.value)
        }

    @Test
    fun `is a no-op when there is no legacy store`() =
        runTest {
            val current = FakeSlot()

            assertEquals(StoreChoice.CURRENT, ConfigStoreMigration(current) { null }.run())
            assertNull(current.value)
        }

    @Test
    fun `is a no-op when the legacy store has no snapshot`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot()

            assertEquals(StoreChoice.CURRENT, ConfigStoreMigration(current) { legacy }.run())
            assertNull(current.value)
            assertEquals(0, legacy.deletes)
        }

    @Test
    fun `keeps the legacy key and undoes the copy when the read-back differs`() =
        runTest {
            val current = FakeSlot().apply { corruptWrites = true }
            val legacy = FakeSlot(servers)

            val choice = ConfigStoreMigration(current) { legacy }.run()

            assertEquals(StoreChoice.LEGACY, choice)
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
            assertNull(current.value, "a bad copy must not make the next launch skip the retry")
        }

    @Test
    fun `keeps the legacy key when the copy cannot be written`() =
        runTest {
            val current = FakeSlot().apply { failWrite = true }
            val legacy = FakeSlot(servers)

            assertEquals(StoreChoice.LEGACY, ConfigStoreMigration(current) { legacy }.run())
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
        }

    @Test
    fun `falls back to the legacy store and leaves the current one empty when the legacy read fails`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot(servers).apply { failRead = true }

            assertEquals(StoreChoice.LEGACY, ConfigStoreMigration(current) { legacy }.run())
            assertNull(current.value)
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
        }

    @Test
    fun `uses the current store and leaves legacy alone when the current store cannot be read`() =
        runTest {
            val current = FakeSlot().apply { failRead = true }
            var opened = false

            val choice =
                ConfigStoreMigration(current) {
                    opened = true
                    FakeSlot(servers)
                }.run()

            assertEquals(StoreChoice.CURRENT, choice)
            assertFalse(opened)
        }

    @Test
    fun `uses the current store when only the legacy delete fails`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot(servers).apply { failDelete = true }

            assertEquals(StoreChoice.CURRENT, ConfigStoreMigration(current) { legacy }.run())
            assertEquals(servers, current.value)
        }

    @Test
    fun `is idempotent across launches`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot(servers)

            ConfigStoreMigration(current) { legacy }.run()
            val second = ConfigStoreMigration(current) { legacy }.run()

            assertEquals(StoreChoice.CURRENT, second)
            assertEquals(servers, current.value)
            assertEquals(1, legacy.deletes)
        }

    @Test
    fun `a failed run retries on the next launch`() =
        runTest {
            val current = FakeSlot()
            val legacy = FakeSlot(servers).apply { failRead = true }
            assertEquals(StoreChoice.LEGACY, ConfigStoreMigration(current) { legacy }.run())

            legacy.failRead = false
            assertEquals(StoreChoice.CURRENT, ConfigStoreMigration(current) { legacy }.run())
            assertEquals(servers, current.value)
            assertNull(legacy.value)
        }

    @Test
    fun `finds the legacy store only when its file is there`() {
        val home = createTempDirectory("kvn-home").toFile()
        try {
            assertFalse(DesktopKSafe.legacyStoreExists(home.path))
            val dir = File(home, ".eu_anifantakis_ksafe").apply { mkdirs() }
            assertFalse(DesktopKSafe.legacyStoreExists(home.path), "an empty directory is no store")
            File(dir, "eu_anifantakis_ksafe_datastore_other.preferences_pb").writeText("")
            assertFalse(DesktopKSafe.legacyStoreExists(home.path), "another app's named store is not the default")
            File(dir, "eu_anifantakis_ksafe_datastore.preferences_pb").writeText("")
            assertTrue(DesktopKSafe.legacyStoreExists(home.path))
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun `names the Keychain item uninstall deletes`() {
        assertEquals("eu.anifantakis.ksafe.kvn", DesktopKSafe.KEYCHAIN_SERVICE)
        assertEquals("kvn:__ksafe_master__", DesktopKSafe.KEYCHAIN_ACCOUNT)
    }

    private class RecordingStore : ConfigStore {
        var loads = 0
        var saved: ConfigSnapshot? = null

        override suspend fun load(): ConfigSnapshot {
            loads++
            return saved ?: ConfigSnapshot()
        }

        override suspend fun save(snapshot: ConfigSnapshot) {
            saved = snapshot
        }
    }

    @Test
    fun `the migrating store migrates once and then uses the chosen store`() =
        runTest {
            val current = RecordingStore()
            var runs = 0
            var legacyOpened = false
            val store =
                MigratingConfigStore(
                    current = current,
                    legacy = {
                        legacyOpened = true
                        RecordingStore()
                    },
                    migrate = {
                        runs++
                        StoreChoice.CURRENT
                    },
                )

            store.load()
            store.save(servers)
            store.load()

            assertEquals(1, runs)
            assertEquals(2, current.loads)
            assertEquals(servers, current.saved)
            assertFalse(legacyOpened)
        }

    @Test
    fun `the migrating store writes to the legacy store after a failed migration`() =
        runTest {
            val current = RecordingStore()
            val legacy = RecordingStore()
            val store = MigratingConfigStore(current, { legacy }, { StoreChoice.LEGACY })

            store.save(servers)

            assertSame(servers, legacy.saved)
            assertNull(current.saved)
            assertEquals(0, legacy.loads)
        }
}
