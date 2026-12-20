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
import org.json.JSONObject
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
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
    fun `videos are listed with their length, and play from each service's link`() = runTest {
        val pcloud = CloudAccess("tok", "stored", "api.pcloud.com")
        reply("""{"result":0,"metadata":{"isfolder":true,"name":"/","contents":[
          {"isfolder":false,"fileid":21,"name":"m.mp4","category":2,"contenttype":"video/mp4","size":9,"duration":"2.5"}]}}""")
        val video = library.photos(CloudService.PCLOUD, pcloud).single()
        assertEquals("video/mp4", video.mimeType)
        assertEquals(2500L, video.durationMs)

        reply("""{"entries":[{".tag":"file","id":"id:m","name":"m.MOV","path_display":"/m.MOV","size":3}],"has_more":false}""")
        assertEquals("video/quicktime", library.photos(CloudService.DROPBOX, access).single().mimeType)

        val drive = library.stream(CloudService.GOOGLE_DRIVE, access, "f1")
        assertEquals("https://www.googleapis.com/drive/v3/files/f1?alt=media", drive.url)
        assertEquals("Bearer tok", drive.headers["Authorization"])
        reply("""{"link":"https://dl.dropboxusercontent.com/x"}""")
        assertEquals("https://dl.dropboxusercontent.com/x", library.stream(CloudService.DROPBOX, access, "id:m").url)
        reply("""{"result":0,"hosts":["c1.pcloud.com"],"path":"/x/m.mp4"}""")
        val link = library.stream(CloudService.PCLOUD, pcloud, "21")
        assertEquals("https://c1.pcloud.com/x/m.mp4", link.url)
        assertTrue(link.headers.isEmpty())
    }

    @Test
    fun `each service gives its change log position and says whether anything changed after it`() = runTest {
        val pcloud = CloudAccess("tok", "stored", "api.pcloud.com")
        reply("""{"startPageToken":"41"}""")
        reply("""{"changes":[]}""")
        reply("""{"changes":[{"fileId":"x"}]}""")
        assertEquals("41", library.cursor(CloudService.GOOGLE_DRIVE, access))
        assertFalse(library.changedSince(CloudService.GOOGLE_DRIVE, access, "41"))
        assertTrue(library.changedSince(CloudService.GOOGLE_DRIVE, access, "41"))
        assertTrue(sent[1].url.contains("changes?pageToken=41&pageSize=1"))

        reply("""{"cursor":"dc"}""")
        reply("""{"entries":[],"has_more":false}""")
        assertEquals("dc", library.cursor(CloudService.DROPBOX, access))
        assertFalse(library.changedSince(CloudService.DROPBOX, access, "dc"))

        val link = "https://graph.microsoft.com/v1.0/me/drive/root/delta?token=t"
        reply("""{"value":[],"@odata.deltaLink":"$link"}""")
        reply("""{"value":[{"id":"1"}]}""")
        assertEquals(link, library.cursor(CloudService.ONEDRIVE, access))
        assertTrue(library.changedSince(CloudService.ONEDRIVE, access, link))
        assertFailsWith<IOException> { library.changedSince(CloudService.ONEDRIVE, access, "https://evil.example/delta") }

        reply("""{"result":0,"diffid":77,"entries":[]}""")
        reply("""{"result":0,"diffid":77,"entries":[]}""")
        assertEquals("77", library.cursor(CloudService.PCLOUD, pcloud))
        assertFalse(library.changedSince(CloudService.PCLOUD, pcloud, "77"))
        assertTrue(sent.last().url.startsWith("https://api.pcloud.com/diff?diffid=77&limit=1&access_token=tok"))
    }

    @Test
    fun `Google ドライブ lists the account's own photos page by page, with their folders`() = runTest {
        reply("""{"files":[{"id":"f","name":"Pictures","parents":["root"]},{"id":"g","name":"Trip","parents":["f"]}]}""")
        reply("""{"nextPageToken":"p2","files":[{"id":"a","name":"a.jpg","mimeType":"image/jpeg","size":"12","modifiedTime":"2026-01-02T03:04:05Z","parents":["g"],"imageMediaMetadata":{"time":"2025:12:31 23:00:00"}}]}""")
        reply("""{"files":[{"id":"b","name":"b.png","mimeType":"image/png","parents":["root"]}]}""")

        val files = library.photos(CloudService.GOOGLE_DRIVE, access)

        assertEquals(
            listOf(
                CloudFile("a", "a.jpg", "Pictures/Trip/", "image/jpeg", 12, 1_767_323_045_000, 1_767_222_000_000),
                CloudFile("b", "b.png", null, "image/png", 0, null, null),
            ),
            files,
        )
        assertTrue("folder" in sent[0].url)
        assertTrue("trashed%20%3D%20false" in sent[1].url)
        assertTrue(sent[2].url.endsWith("&pageToken=p2"))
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

    @Test
    fun `renaming keeps the file in its folder, and a name already there comes back as false`() = runTest {
        reply("{}")
        assertTrue(library.rename(CloudService.GOOGLE_DRIVE, access, "a", "sea.jpg"))
        assertEquals("""{"name":"sea.jpg"}""", sent[0].body)

        reply("""{"path_display":"/Photos/Trip/old.jpg"}""")
        reply("{}")
        assertTrue(library.rename(CloudService.DROPBOX, access, "id:1", "sea.jpg"))
        assertEquals("https://api.dropboxapi.com/2/files/move_v2", sent[2].url)
        assertEquals("/Photos/Trip/sea.jpg", JSONObject(sent[2].body!!).getString("to_path"))
        reply("""{"path_display":"/old.jpg"}""")
        reply("""{"error_summary":"to/conflict/file/.."}""", status = 409)
        assertFalse(library.rename(CloudService.DROPBOX, access, "id:1", "taken.jpg"))
        assertEquals("/taken.jpg", JSONObject(sent[4].body!!).getString("to_path"))

        reply("""{"responses":[{"id":"1","status":200,"body":{}}]}""")
        assertTrue(library.rename(CloudService.ONEDRIVE, access, "x!1", "sea.jpg"))
        assertEquals("https://graph.microsoft.com/v1.0/\$batch", sent[5].url)
        assertTrue("\"method\":\"PATCH\"" in sent[5].body!! && "\"name\":\"sea.jpg\"" in sent[5].body!!, sent[5].body)
        reply("""{"responses":[{"id":"1","status":409,"body":{"error":{"code":"nameAlreadyExists"}}}]}""")
        assertFalse(library.rename(CloudService.ONEDRIVE, access, "x!1", "taken.jpg"))

        val pcloud = CloudAccess("tok", "stored", "api.pcloud.com")
        fun folder() {
            reply("""{"result":0,"metadata":{"parentfolderid":5}}""")
            reply("""{"result":0,"metadata":{"contents":[{"name":"old.jpg"},{"name":"taken.jpg"}]}}""")
        }
        folder()
        reply("""{"result":0}""")
        assertTrue(library.rename(CloudService.PCLOUD, pcloud, "11", "sea.jpg"))
        assertTrue("listfolder?folderid=5" in sent[8].url, sent[8].url)
        assertTrue("renamefile?fileid=11&toname=sea.jpg" in sent[9].url, sent[9].url)
        // A taken name is found before anything is renamed, so no file is overwritten.
        folder()
        assertFalse(library.rename(CloudService.PCLOUD, pcloud, "11", "taken.jpg"))
        assertEquals(12, sent.size)
        reply("""{"result":2009,"error":"File not found."}""")
        assertFailsWith<IOException> { library.rename(CloudService.PCLOUD, pcloud, "11", "x.jpg") }
    }

    @Test
    fun `moving and copying go into the folder, made where missing, and never over a file of the same name`() = runTest {
        // Drive: Photos is found, Trip is made, then the file's parents are swapped.
        reply("""{"files":[{"id":"p"}]}""")
        reply("""{"files":[]}""")
        reply("""{"id":"t"}""")
        reply("""{"parents":["old"]}""")
        reply("{}")
        assertTrue(library.move(CloudService.GOOGLE_DRIVE, access, "a", "Photos/Trip/"))
        assertTrue("%27root%27%20in%20parents" in sent[0].url, sent[0].url)
        assertEquals("""{"name":"Trip","mimeType":"application\/vnd.google-apps.folder","parents":["p"]}""", sent[2].body)
        assertTrue(sent[4].url.endsWith("files/a?addParents=t&removeParents=old"), sent[4].url)

        reply("""{"path_display":"/Old/a.jpg"}""")
        reply("{}")
        assertTrue(library.copy(CloudService.DROPBOX, access, "id:1", "Photos/Trip/"))
        assertEquals("https://api.dropboxapi.com/2/files/copy_v2", sent[6].url)
        assertEquals("/Photos/Trip/a.jpg", JSONObject(sent[6].body!!).getString("to_path"))
        reply("""{"path_display":"/Old/a.jpg"}""")
        reply("""{"error_summary":"to/conflict/file/"}""", status = 409)
        assertFalse(library.move(CloudService.DROPBOX, access, "id:1", ""))

        // pCloud: the folder is made, and a name already in it stops the move before anything changes.
        val pcloud = CloudAccess("tok", "stored", "api.pcloud.com")
        reply("""{"result":0,"metadata":{"contents":[]}}""")
        reply("""{"result":0,"metadata":{"folderid":9}}""")
        reply("""{"result":0,"metadata":{"name":"a.jpg"}}""")
        reply("""{"result":0,"metadata":{"contents":[{"name":"a.jpg"}]}}""")
        assertFalse(library.move(CloudService.PCLOUD, pcloud, "11", "Trip/"))
        assertTrue("createfolder?folderid=0&name=Trip" in sent[10].url, sent[10].url)
        assertEquals(13, sent.size)
        reply("""{"result":0,"metadata":{"contents":[{"name":"Trip","isfolder":true,"folderid":9}]}}""")
        reply("""{"result":0,"metadata":{"name":"a.jpg"}}""")
        reply("""{"result":0,"metadata":{"contents":[]}}""")
        reply("""{"result":0}""")
        assertTrue(library.copy(CloudService.PCLOUD, pcloud, "11", "Trip/"))
        assertTrue("copyfile?fileid=11&tofolderid=9&noover=1" in sent[16].url, sent[16].url)
    }

    @Test
    fun `a photo is replaced only while it is at the version read, keeping its id`() = runTest {
        // Drive: checked just before, then sent through a resumable session.
        reply("""{"md5Checksum":"m1"}""")
        replies.addLast(CloudTransport.Reply(200, "{}".toByteArray(), location = "https://upload.example/s"))
        reply("""{"md5Checksum":"m2"}""")
        assertEquals("m2", library.replace(CloudService.GOOGLE_DRIVE, access, "a", byteArrayOf(1), "m1"))
        assertEquals("PATCH", sent[1].headers["X-HTTP-Method-Override"])
        assertEquals("PUT https://upload.example/s", "${sent[2].method} ${sent[2].url}")
        reply("""{"md5Checksum":"m3"}""")
        assertNull(library.replace(CloudService.GOOGLE_DRIVE, access, "a", byteArrayOf(1), "m1"))
        assertEquals(4, sent.size)

        reply("""{"rev":"r2"}""")
        assertEquals("r2", library.replace(CloudService.DROPBOX, access, "id:1", byteArrayOf(1), "r1"))
        val arg = JSONObject(sent[4].headers.getValue("Dropbox-API-Arg"))
        assertEquals("r1", arg.getJSONObject("mode").getString("update"))
        assertFalse(arg.getBoolean("autorename"))
        reply("""{"error_summary":"path/conflict/file/"}""", status = 409)
        assertNull(library.replace(CloudService.DROPBOX, access, "id:1", byteArrayOf(1), "r1"))

        reply("""{"eTag":"e2"}""")
        assertEquals("e2", library.replace(CloudService.ONEDRIVE, access, "f", byteArrayOf(1), "e1"))
        assertEquals("e1", sent[6].headers["If-Match"])
        reply("", status = 412)
        assertNull(library.replace(CloudService.ONEDRIVE, access, "f", byteArrayOf(1), "e1"))

        // Not replaced on pCloud yet, so there is no version to start from.
        assertNull(library.version(CloudService.PCLOUD, CloudAccess("tok", "stored", "api.pcloud.com"), "11"))
    }

    @Test
    fun `OneDrive moves into a folder it makes, and copies without overwriting`() = runTest {
        reply("""{"id":"r","parentReference":{"driveId":"d"}}""")
        reply("""{"value":[{"id":"x","name":"Trip"}]}""")
        reply("""{"id":"t","parentReference":{"driveId":"d"}}""")
        reply("""{"responses":[{"id":"1","status":200,"body":{}}]}""")
        assertTrue(library.move(CloudService.ONEDRIVE, access, "f", "Trip/"))
        // A file named Trip is not the folder, so the folder is made.
        assertTrue(sent[2].url.endsWith("/me/drive/items/r/children"), sent[2].url)
        val patch = JSONObject(sent[3].body!!).getJSONArray("requests").getJSONObject(0)
        assertEquals("PATCH", patch.getString("method"))
        assertEquals("""{"id":"t","driveId":"d"}""", patch.getJSONObject("body").getJSONObject("parentReference").toString())

        reply("""{"id":"r","parentReference":{"driveId":"d"}}""")
        reply("""{"value":[{"id":"t","name":"Trip","folder":{}}]}""")
        reply("", status = 202)
        assertTrue(library.copy(CloudService.ONEDRIVE, access, "f", "Trip/"))
        assertTrue(sent[6].url.endsWith("/items/f/copy?@microsoft.graph.conflictBehavior=fail"), sent[6].url)
    }

    @Test
    fun `OneDrive lists photos from the delta with their folders and leaves deleted and other files out`() = runTest {
        reply(
            """{"@odata.nextLink":"https://graph.microsoft.com/v1.0/next","value":[
              {"id":"r","name":"root","root":{},"folder":{}},
              {"id":"f","name":"Pictures","folder":{},"parentReference":{"id":"r"}},
              {"id":"g","name":"Trip","folder":{},"parentReference":{"id":"f"}}]}""",
        )
        reply(
            """{"value":[
              {"id":"1","name":"a.jpg","size":5,"file":{"mimeType":"image/jpeg"},"parentReference":{"id":"g"},
               "lastModifiedDateTime":"2026-01-02T03:04:05Z","photo":{"takenDateTime":"2026-01-01T00:00:00Z"}},
              {"id":"2","name":"top.png","size":3,"file":{"mimeType":"image/png"},"parentReference":{"id":"r"}},
              {"id":"3","name":"notes.txt","file":{"mimeType":"text/plain"},"parentReference":{"id":"r"}},
              {"id":"4","name":"gone.jpg","deleted":{},"file":{"mimeType":"image/jpeg"}}]}""",
        )

        val files = library.photos(CloudService.ONEDRIVE, access)

        assertEquals(
            listOf(
                CloudFile("1", "a.jpg", "Pictures/Trip/", "image/jpeg", 5, 1_767_323_045_000, 1_767_225_600_000),
                CloudFile("2", "top.png", null, "image/png", 3, null, null),
            ),
            files,
        )
        assertTrue(sent[0].url.startsWith("https://graph.microsoft.com/v1.0/me/drive/root/delta?"))
        assertEquals("https://graph.microsoft.com/v1.0/next", sent[1].url)
    }

    @Test
    fun `OneDrive reads small copies and originals from signed links without the token`() = runTest {
        reply("""{"value":[{"c256x256":{"url":"https://thumb.example/t"}}]}""")
        reply("thumb")
        assertEquals("thumb", library.thumbnail(CloudService.ONEDRIVE, access, "1", 256).decodeToString())
        assertEquals("https://graph.microsoft.com/v1.0/me/drive/items/1/thumbnails?select=c256x256", sent[0].url)
        assertEquals(null, sent[1].headers["Authorization"])

        reply("""{"@microsoft.graph.downloadUrl":"https://dl.example/o"}""")
        reply("original")
        assertEquals("original", library.original(CloudService.ONEDRIVE, access, "1").decodeToString())
        assertEquals("https://dl.example/o", sent[3].url)
        assertEquals(null, sent[3].headers["Authorization"])

        reply("", status = 204)
        library.trash(CloudService.ONEDRIVE, access, "1")
        assertEquals("DELETE", sent[4].method)
    }

    @Test
    fun `pCloud lists photos in every folder from its own host and reports a refusal`() = runTest {
        val pcloud = CloudAccess("tok", "stored", "eapi.pcloud.com")
        reply(
            """{"result":0,"metadata":{"isfolder":true,"name":"/","contents":[
              {"isfolder":true,"folderid":7,"name":"Photos"},
              {"isfolder":false,"fileid":12,"name":"doc.pdf","category":4},
              {"isfolder":false,"fileid":13,"name":"b.png","category":1,"contenttype":"image/png","size":2}]}}""",
        )
        reply(
            """{"result":0,"metadata":{"isfolder":true,"name":"Photos","contents":[
              {"isfolder":true,"name":"Trip","contents":[]},
              {"isfolder":false,"fileid":11,"name":"a.jpg","category":1,"contenttype":"image/jpeg","size":5,"modified":"Fri, 02 Jan 2026 03:04:05 +0000"}]}}""",
        )

        val files = library.photos(CloudService.PCLOUD, pcloud)

        assertEquals(
            listOf(
                CloudFile("11", "a.jpg", "Photos/", "image/jpeg", 5, 1_767_323_045_000, null),
                CloudFile("13", "b.png", null, "image/png", 2, null, null),
            ),
            files,
        )
        assertTrue(sent[0].url.startsWith("https://eapi.pcloud.com/listfolder?folderid=0&access_token=tok"))
        assertTrue(sent[1].url.startsWith("https://eapi.pcloud.com/listfolder?folderid=7&recursive=1&access_token=tok"))
        assertEquals(2, sent.size)

        reply("""{"result":2009,"error":"File not found."}""")
        assertFailsWith<IOException> { library.trash(CloudService.PCLOUD, pcloud, "11") }
        assertFailsWith<IOException> { library.photos(CloudService.PCLOUD, CloudAccess("tok", "stored", "evil.example")) }
    }

    @Test
    fun `pCloud reads small copies in its sizes and originals from the file link`() = runTest {
        val pcloud = CloudAccess("tok", "stored", "api.pcloud.com")
        reply("jpeg")
        library.thumbnail(CloudService.PCLOUD, pcloud, "11", 255)
        assertTrue("size=256x256" in sent[0].url)

        reply("""{"result":0,"hosts":["c1.pcloud.com"],"path":"/x/a.jpg"}""")
        reply("original")
        assertEquals("original", library.original(CloudService.PCLOUD, pcloud, "11").decodeToString())
        assertEquals("https://c1.pcloud.com/x/a.jpg", sent[2].url)
    }
}
