package dev.irohaco.feature.timeline.library

import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.TimelineQuery
import dev.irohaco.core.domain.GeoBounds

/**
 * A list a grid and its viewer show: one folder, album or tag, the favorites, or a group on the map.
 * The timeline's order and kind still apply. Folders hidden from the timeline stay hidden in a map
 * group, as on the map itself, and show everywhere else (GAL-002). An album, a tag and the favorites show the
 * items in the place the tabs show; a folder is in one place already (ADR-0035).
 */
sealed interface MediaList {
    data class Folder(val folder: FolderRef) : MediaList

    data class Album(val albumId: String) : MediaList

    data class Tag(val tagId: String) : MediaList

    data object Favorites : MediaList

    /** A group on the map: the items whose file, or with [inferred] a guess, puts them in [bounds] in the [dates] the map shows (GAL-017). */
    data class Area(val bounds: GeoBounds, val inferred: Boolean = false, val dates: Pair<Long, Long>? = null) : MediaList

    /** A city or a prefecture on the map: the items whose place name, or with [inferred] a guessed one, is [name], in the [dates] the map shows (GAL-017). */
    data class Place(val name: String, val inferred: Boolean = false, val dates: Pair<Long, Long>? = null) : MediaList

    fun query(timeline: TimelineQuery): TimelineQuery {
        val base = timeline.copy(excludedFolders = emptySet(), hiddenSources = if (this is Folder) emptySet() else timeline.hiddenSources)
        return when (this) {
            is Folder -> base.copy(folder = folder)
            is Album -> base.copy(albumId = albumId)
            is Tag -> base.copy(tagIds = setOf(tagId))
            Favorites -> base.copy(favoritesOnly = true)
            is Area -> timeline.taken(dates).copy(area = bounds, placesIncludeInferred = inferred)
            is Place -> timeline.taken(dates).copy(place = name, placesIncludeInferred = inferred)
        }
    }

    /** The map's days in place of the timeline's own, so the list holds what the map counted. */
    private fun TimelineQuery.taken(dates: Pair<Long, Long>?) = copy(takenFromMs = dates?.first, takenUntilMs = dates?.second, onThisDay = null)
}
