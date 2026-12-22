package dev.irohaco.feature.timeline.library

import dev.irohaco.core.contracts.TimelineQuery
import org.junit.Test
import kotlin.test.assertEquals

class MediaListTest {
    @Test
    fun aMapGroupListsTheDaysTheMapShows() {
        val timeline = TimelineQuery(takenFromMs = 5, takenUntilMs = 6)
        assertEquals(TimelineQuery(place = "徳島県", takenFromMs = 1, takenUntilMs = 2), MediaList.Place("徳島県", dates = 1L to 2L).query(timeline))
        assertEquals(TimelineQuery(place = "徳島県"), MediaList.Place("徳島県").query(timeline))
    }
}
