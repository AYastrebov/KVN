package com.github.kvn.desktopApp.storage

import com.github.kvn.storage.ConfigStore
import com.github.kvn.viewmodel.ConfigSnapshot
import com.github.kvn.viewmodel.SavedConfig
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigStoreMigrationTest {
    private fun server(
        id: String,
        name: String = id,
    ) = SavedConfig(id = id, displayName = name, shareLink = "vless://$id")

    private val servers = ConfigSnapshot(configs = listOf(server("a"), server("b")), selectedId = "a")

    /** An in-memory slot whose steps can be made to fail or to corrupt. */
    private class FakeSlot(
        var value: ConfigSnapshot? = null,
    ) : SnapshotSlot {
        var failRead = false
        var failWrite = false
        var failDelete = false
        var corruptWrites = false
        var writes = 0
        var deletes = 0

        override suspend fun read(): ConfigSnapshot? {
            if (failRead) error("read failed")
            return value
        }

        override suspend fun write(snapshot: ConfigSnapshot) {
            writes++
            if (failWrite) error("write failed")
            value = if (corruptWrites) snapshot.copy(selectedId = "corrupt") else snapshot
        }

        override suspend fun delete() {
            deletes++
            if (failDelete) error("delete failed")
            value = null
        }
    }

    private class FakeMarker(
        var set: Boolean = false,
    ) : MigrationMarker {
        override suspend fun isSet() = set

        override suspend fun set() {
            set = true
        }
    }

    private val current = FakeSlot()
    private val marker = FakeMarker()
    private val copied = FakeMarker()
    private var opened = 0

    private fun migration(legacy: FakeSlot?) =
        ConfigStoreMigration(current, marker, copied) {
            opened++
            legacy
        }

    /** Every test: the app-side migration never writes the legacy store. */
    private fun assertLegacyNeverWritten(legacy: FakeSlot) = assertEquals(0, legacy.writes)

    @Test
    fun `moves the legacy snapshot then deletes only the legacy key and sets the marker`() =
        runTest {
            val legacy = FakeSlot(servers)

            assertEquals(MigrationResult.MOVED, migration(legacy).run())

            assertEquals(servers, current.value)
            assertNull(legacy.value)
            assertEquals(1, legacy.deletes)
            assertTrue(marker.set)
            assertLegacyNeverWritten(legacy)
        }

    @Test
    fun `a legacy read failure leaves everything untouched without a marker and retries next run`() =
        runTest {
            val legacy = FakeSlot(servers).apply { failRead = true }

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertNull(current.value)
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
            assertFalse(marker.set)
            assertLegacyNeverWritten(legacy)

            legacy.failRead = false
            assertEquals(MigrationResult.MOVED, migration(legacy).run())
            assertEquals(servers, current.value)
            assertTrue(marker.set)
        }

    @Test
    fun `a retry merges into servers added during the failed run`() =
        runTest {
            val legacy = FakeSlot(servers)
            val addedMeanwhile =
                ConfigSnapshot(
                    configs = listOf(server("b", "renamed"), server("c")),
                    selectedId = null,
                    sortByLatency = true,
                )
            current.value = addedMeanwhile

            assertEquals(MigrationResult.MOVED, migration(legacy).run())

            val merged = current.value!!
            assertEquals(listOf("b", "c", "a"), merged.configs.map { it.id })
            assertEquals("renamed", merged.configs.first { it.id == "b" }.displayName, "current wins on an id conflict")
            assertEquals("a", merged.selectedId, "falls back to the legacy selection")
            assertTrue(merged.sortByLatency, "current's settings are kept")
            assertNull(legacy.value)
            assertTrue(marker.set)
        }

    @Test
    fun `a merge keeps the current selection when there is one`() {
        val merged =
            ConfigStoreMigration.merge(
                ConfigSnapshot(configs = listOf(server("c")), selectedId = "c"),
                servers,
            )
        assertEquals("c", merged.selectedId)
        assertEquals(listOf("c", "a", "b"), merged.configs.map { it.id })
    }

    @Test
    fun `is a no-op without opening the legacy store when the marker is set even with the current store empty`() =
        runTest {
            marker.set = true

            assertEquals(MigrationResult.ALREADY_DONE, migration(FakeSlot(servers)).run())
            assertEquals(0, opened)
            assertNull(current.value)
        }

    @Test
    fun `sets the marker when there is no legacy store`() =
        runTest {
            assertEquals(MigrationResult.NOTHING_TO_MOVE, migration(null).run())
            assertTrue(marker.set)
            assertNull(current.value)
        }

    @Test
    fun `sets the marker when the legacy store is readable without the key`() =
        runTest {
            val legacy = FakeSlot()

            assertEquals(MigrationResult.NOTHING_TO_MOVE, migration(legacy).run())
            assertTrue(marker.set)
            assertEquals(0, legacy.deletes)
        }

    @Test
    fun `keeps the legacy key and undoes the copy when the read-back differs`() =
        runTest {
            current.corruptWrites = true
            val legacy = FakeSlot(servers)

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
            assertNull(current.value)
            assertFalse(marker.set)
            assertLegacyNeverWritten(legacy)
        }

    @Test
    fun `restores the current servers when a merge cannot be written`() =
        runTest {
            val mine = ConfigSnapshot(configs = listOf(server("c")))
            current.value = mine
            current.corruptWrites = true
            val legacy = FakeSlot(servers)

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(listOf("c"), current.value!!.configs.map { it.id }, "the merge was rolled back")
            assertEquals(servers, legacy.value)
            current.corruptWrites = false
            assertEquals(MigrationResult.MOVED, migration(legacy).run())
            assertEquals(listOf("c", "a", "b"), current.value!!.configs.map { it.id })
        }

    @Test
    fun `keeps the legacy key when the copy cannot be written`() =
        runTest {
            current.failWrite = true
            val legacy = FakeSlot(servers)

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(servers, legacy.value)
            assertEquals(0, legacy.deletes)
            assertFalse(marker.set)
        }

    @Test
    fun `does not write over a current store it cannot read`() =
        runTest {
            current.failRead = true
            val legacy = FakeSlot(servers)

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(0, current.writes)
            assertEquals(servers, legacy.value)
            assertFalse(marker.set)
        }

    @Test
    fun `a failed legacy delete leaves the marker unset and the next run finishes it`() =
        runTest {
            val legacy = FakeSlot(servers).apply { failDelete = true }

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(servers, current.value)
            assertTrue(copied.set)
            assertFalse(marker.set)

            legacy.failDelete = false
            assertEquals(MigrationResult.LEGACY_KEY_DELETED, migration(legacy).run())
            assertEquals(servers, current.value)
            assertNull(legacy.value)
            assertTrue(marker.set)
        }

    @Test
    fun `a server deleted after a copy whose legacy delete failed does not come back`() =
        runTest {
            val legacy = FakeSlot(servers).apply { failDelete = true }
            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(servers, current.value)

            // The user deletes "b" before the next launch.
            val afterDelete = ConfigSnapshot(configs = listOf(server("a")), selectedId = "a")
            current.value = afterDelete
            val writesBefore = current.writes
            legacy.failDelete = false

            assertEquals(MigrationResult.LEGACY_KEY_DELETED, migration(legacy).run())
            assertEquals(afterDelete, current.value, "the deleted server stays deleted")
            assertEquals(writesBefore, current.writes, "the current store is not written again")
            assertNull(legacy.value)
            assertEquals(2, legacy.deletes)
            assertTrue(marker.set)
            assertLegacyNeverWritten(legacy)
        }

    @Test
    fun `with the copied marker set a failing delete still merges nothing and is retried next launch`() =
        runTest {
            copied.set = true
            val mine = ConfigSnapshot(configs = listOf(server("c")))
            current.value = mine
            val legacy = FakeSlot(servers).apply { failDelete = true }

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(mine, current.value)
            assertEquals(0, current.writes)
            assertEquals(servers, legacy.value)
            assertFalse(marker.set)

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, migration(legacy).run())
            assertEquals(mine, current.value)
            assertEquals(2, legacy.deletes)

            legacy.failDelete = false
            assertEquals(MigrationResult.LEGACY_KEY_DELETED, migration(legacy).run())
            assertEquals(mine, current.value)
            assertEquals(0, current.writes)
            assertNull(legacy.value)
            assertTrue(marker.set)
            assertLegacyNeverWritten(legacy)
        }

    @Test
    fun `with the copied marker set and no legacy store it only sets the marker`() =
        runTest {
            copied.set = true

            assertEquals(MigrationResult.LEGACY_KEY_DELETED, migration(null).run())
            assertTrue(marker.set)
            assertEquals(0, current.writes)
        }

    @Test
    fun `an unreadable copied marker changes nothing and retries`() =
        runTest {
            val unreadable =
                object : MigrationMarker {
                    override suspend fun isSet(): Boolean = error("unreadable")

                    override suspend fun set() = Unit
                }
            val legacy = FakeSlot(servers)
            val result = ConfigStoreMigration(current, marker, unreadable) { legacy }.run()

            assertEquals(MigrationResult.RETRY_NEXT_LAUNCH, result)
            assertEquals(0, current.writes)
            assertEquals(0, legacy.deletes)
            assertFalse(marker.set)
        }

    @Test
    fun `is idempotent across launches`() =
        runTest {
            val legacy = FakeSlot(servers)

            val _ = migration(legacy).run()
            assertEquals(MigrationResult.ALREADY_DONE, migration(legacy).run())
            assertEquals(servers, current.value)
            assertEquals(1, legacy.deletes)
            assertEquals(1, opened)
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

        override suspend fun loadOrThrow(): ConfigSnapshot = load()

        override suspend fun save(snapshot: ConfigSnapshot) {
            saved = snapshot
        }
    }

    @Test
    fun `the migrating store migrates once before the first use`() =
        runTest {
            val store = RecordingStore()
            var runs = 0
            var loadsWhenMigrated = -1
            val migrating =
                MigratingConfigStore(store) {
                    runs++
                    loadsWhenMigrated = store.loads
                }

            migrating.save(servers)
            repeat(2) { val _ = migrating.load() }

            assertEquals(1, runs)
            assertEquals(0, loadsWhenMigrated)
            assertEquals(2, store.loads)
            assertEquals(servers, store.saved)
        }
}
