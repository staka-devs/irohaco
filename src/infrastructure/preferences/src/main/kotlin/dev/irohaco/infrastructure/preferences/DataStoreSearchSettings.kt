package dev.irohaco.infrastructure.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dev.irohaco.core.contracts.SearchSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class DataStoreSearchSettings(private val store: DataStore<Preferences>) : SearchSettings {
    override val byText: Flow<Boolean> = store.data.map { it[BY_TEXT] ?: false }.distinctUntilChanged()

    override suspend fun setByText(byText: Boolean) {
        store.edit { it[BY_TEXT] = byText }
    }

    private companion object {
        val BY_TEXT = booleanPreferencesKey("search_by_text")
    }
}
