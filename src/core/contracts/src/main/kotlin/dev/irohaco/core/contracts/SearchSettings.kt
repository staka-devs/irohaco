package dev.irohaco.core.contracts

import kotlinx.coroutines.flow.Flow

/** What the user chose in the search's settings and keeps between searches. */
interface SearchSettings {
    /** Whether search also looks for the words written in photos; off until the user turns it on. */
    val byText: Flow<Boolean>

    suspend fun setByText(byText: Boolean)
}
