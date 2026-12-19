package com.maxrave.data.dataStore

import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.edit
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.stringPreferencesKey
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the v2 backing key for stop-on-task-removed (fix/s06-task-removed-v2key-fallback):
 * a persisted legacy `kill_service_on_exit = FALSE` — which pre-Dec-12 code could write as a
 * default, and which API<=30 cloud backups can carry — must never be honoured again, while an
 * explicit toggle written through the v2 key is honoured permanently.
 */
class KillServiceOnExitV2Test {
    private val legacyKey = stringPreferencesKey("kill_service_on_exit")
    private val v2Key = stringPreferencesKey("stop_playback_on_task_removed_v2")

    private fun createStore(): DataStore<Preferences> {
        val file = File.createTempFile("kill-pref-test-", ".preferences_pb").absoluteFile
        file.deleteOnExit()
        return PreferenceDataStoreFactory.create(
            storage = FileStorage(PreferencesFileSerializer) { file },
        )
    }

    @Test
    fun legacyFalseIsIgnoredAndFallsBackToTrue() =
        runBlocking {
            val store = createStore()
            store.edit { it[legacyKey] = DataStoreManager.FALSE }

            val manager = DataStoreManagerImpl(store)

            assertEquals(DataStoreManager.TRUE, manager.killServiceOnExit.first())
            assertNull(store.data.first()[v2Key])
        }

    @Test
    fun explicitToggleWritesV2AndIsHonoured() =
        runBlocking {
            val store = createStore()
            store.edit { it[legacyKey] = DataStoreManager.FALSE }
            val manager = DataStoreManagerImpl(store)

            manager.setKillServiceOnExit(false)
            assertEquals(DataStoreManager.FALSE, manager.killServiceOnExit.first())
            assertEquals(DataStoreManager.FALSE, store.data.first()[v2Key])
            // The legacy key is left orphaned on disk, never read or rewritten.
            assertEquals(DataStoreManager.FALSE, store.data.first()[legacyKey])

            manager.setKillServiceOnExit(true)
            assertEquals(DataStoreManager.TRUE, manager.killServiceOnExit.first())
            assertEquals(DataStoreManager.TRUE, store.data.first()[v2Key])
        }
}
