package dev.irohaco.infrastructure.cloud

import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class HttpPhotosPickerTest {
    private val sent = mutableListOf<Pair<String, String>>()
    private val fetched = mutableListOf<String>()
    private val replies = ArrayDeque<String>()
    private val picker = HttpPhotosPicker(
        transport = { method, url, headers, _ ->
            assertEquals("Bearer tok", headers["Authorization"])
            sent += method to url
            CloudTransport.Reply(200, replies.removeFirst().toByteArray())
        },
        fetch = { url, headers, _ ->
            assertEquals("Bearer tok", headers["Authorization"])
            fetched += url
        },
    )

    @Test
    fun `a session gives its page and how often to ask`() = runTest {
        replies += """{"id":"s1","pickerUri":"https://photos.google.com/picker/s1","pollingConfig":{"pollInterval":"2.5s","timeoutIn":"600s"},"mediaItemsSet":false}"""

        val session = picker.start("tok")

        assertEquals("s1", session.id)
        assertEquals("https://photos.google.com/picker/s1", session.pickerUri)
        assertEquals(2_500, session.pollMs)
        assertEquals(600_000, session.timeoutMs)
        assertEquals("POST" to "https://photospicker.googleapis.com/v1/sessions", sent.single())
    }

    @Test
    fun `picked items are read page by page and downloaded whole`() = runTest {
        replies += """{"mediaItemsSet":true}"""
        replies += """{"nextPageToken":"p2","mediaItems":[{"id":"a","type":"PHOTO","mediaFile":{"baseUrl":"https://lh3/a","mimeType":"image/jpeg","filename":"PXL_1.jpg"}}]}"""
        replies += """{"mediaItems":[{"id":"b","type":"VIDEO","mediaFile":{"baseUrl":"https://lh3/b","mimeType":"video/mp4","filename":"PXL_2.mp4"}}]}"""

        assertTrue(picker.picked("tok", "s1"))
        val items = picker.items("tok", "s1")
        items.forEach { picker.download("tok", it, File("unused")) }

        assertEquals(listOf("PXL_1.jpg", "PXL_2.mp4"), items.map { it.fileName })
        assertEquals(listOf(false, true), items.map { it.video })
        assertTrue(sent[2].second.endsWith("&pageToken=p2"))
        assertEquals(listOf("https://lh3/a=d", "https://lh3/b=dv"), fetched)
    }

    @Test
    fun `a session not yet picked says so`() = runTest {
        replies += """{"id":"s1","mediaItemsSet":false}"""
        assertFalse(picker.picked("tok", "s1"))
    }
}
