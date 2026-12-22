package dev.irohaco.infrastructure.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals

class DataStoreSearchSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `searching the text in photos is off by default, and turning it on is kept`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = TestScope(testScheduler).backgroundScope) {
            folder.newFile("settings.preferences_pb").also { it.delete() }
        }
        assertEquals(false, DataStoreSearchSettings(store).byText.first())
        DataStoreSearchSettings(store).setByText(true)
        assertEquals(true, DataStoreSearchSettings(store).byText.first())
    }
}
