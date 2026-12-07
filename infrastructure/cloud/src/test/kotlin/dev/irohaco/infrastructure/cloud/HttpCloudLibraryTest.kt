package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudFile
import dev.irohaco.core.contracts.CloudService
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.time.ZoneOffset
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class HttpCloudLibraryTest {
    private class Sent(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    private val sent = mutableListOf<Sent>()
    private val replies = ArrayDeque<CloudTransport.Reply>()
    private val library = HttpCloudLibrary(
        transport = { method, url, headers, body ->
            sent += Sent(method, url, headers, body?.decodeToString())
            replies.removeFirst()
        },
        zone = ZoneOffset.UTC,
    )
    private val access = CloudAccess("tok", "stored")

    private fun reply(text: String, status: Int = 200) = replies.addLast(CloudTransport.Reply(status, text.toByteArray()))

    @Test
    fun `Google ドライブ lists the account's own photos page by page`() = runTest {
        reply("""{"nextPageToken":"p2","files":[{"id":"a","name":"a.jpg","mimeType":"image/jpeg","size":"12","modifiedTime":"2026-01-02T03:04:05Z","imageMediaMetadata":{"time":"2025:12:31 23:00:00"}}]}""")
        reply("""{"files":[{"id":"b","name":"b.png","mimeType":"image/png"}]}""")

        val files = library.photos(CloudService.GOOGLE_DRIVE, access)

        assertEquals(
            listOf(
                CloudFile("a", "a.jpg", null, "image/jpeg", 12, 1_767_323_045_000, 1_767_222_000_000),
                CloudFile("b", "b.png", null, "image/png", 0, null, null),
            ),
            files,
        )
        assertTrue("trashed%20%3D%20false" in sent[0].url)
        assertTrue(sent[1].url.endsWith("&pageToken=p2"))
        assertEquals("Bearer tok", sent[0].headers["Authorization"])
    }

    @Test
    fun `Dropbox lists photos in every folder and leaves other files out`() = runTest {
        reply(
            """{"has_more":true,"cursor":"c1","entries":[
              {".tag":"folder","name":"Photos","path_display":"/Photos","id":"id:f"},
              {".tag":"file","name":"IMG.JPG","path_display":"/Photos/Trip/IMG.JPG","id":"id:1","size":5,"server_modified":"2026-01-02T03:04:05Z","client_modified":"2026-01-01T00:00:00Z"},
              {".tag":"file","name":"notes.txt","path_display":"/notes.txt","id":"id:2","size":1}]}""",
        )
        reply("""{"has_more":false,"entries":[{".tag":"file","name":"top.heic","path_display":"/top.heic","id":"id:3","size":7}]}""")

        val files = library.photos(CloudService.DROPBOX, access)

        assertEquals(listOf("id:1", "id:3"), files.map { it.id })
        assertEquals(listOf("Photos/Trip/", null), files.map { it.folder })
        assertEquals("image/jpeg", files[0].mimeType)
        assertEquals(1_767_225_600_000, files[0].takenAtMs)
        assertEquals("""{"path":"","recursive":true,"limit":2000}""", sent[0].body)
        assertEquals("application/json", sent[0].headers["Content-Type"])
        assertEquals("""{"cursor":"c1"}""", sent[1].body)
    }

    @Test
    fun `small copies come in the size asked, and a refused request is an IOException`() = runTest {
        reply("""{"thumbnailLink":"https://lh3.example/abc=s220"}""")
        reply("jpeg-bytes")
        assertEquals("jpeg-bytes", library.thumbnail(CloudService.GOOGLE_DRIVE, access, "a", 512).decodeToString())
        assertEquals("https://lh3.example/abc=s512", sent[1].url)

        reply("dropbox-bytes")
        library.thumbnail(CloudService.DROPBOX, access, "id:1", 300)
        assertEquals("""{"resource":{".tag":"path","path":"id:1"},"format":"jpeg","size":"w640h480"}""", sent[2].headers["Dropbox-API-Arg"])
        assertEquals("application/octet-stream", sent[2].headers["Content-Type"])

        reply("""{"error":"expired"}""", status = 401)
        assertFailsWith<IOException> { library.original(CloudService.DROPBOX, access, "id:1") }
    }

    @Test
    fun `trashing sends the file to each service's trash, and a refused request is an IOException`() = runTest {
        reply("{}")
        library.trash(CloudService.GOOGLE_DRIVE, access, "a b")
        assertEquals("https://www.googleapis.com/drive/v3/files/a%20b", sent[0].url)
        assertEquals("PATCH", sent[0].headers["X-HTTP-Method-Override"])
        assertEquals("""{"trashed":true}""", sent[0].body)

        reply("{}")
        library.trash(CloudService.DROPBOX, access, "id:1")
        assertEquals("https://api.dropboxapi.com/2/files/delete_v2", sent[1].url)
        assertEquals("""{"path":"id:1"}""", sent[1].body)

        reply("""{"error":"missing_scope"}""", status = 401)
        assertFailsWith<IOException> { library.trash(CloudService.DROPBOX, access, "id:1") }
    }
}
