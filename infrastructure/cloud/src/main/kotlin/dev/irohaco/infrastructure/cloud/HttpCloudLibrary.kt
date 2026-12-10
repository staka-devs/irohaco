package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudFile
import dev.irohaco.core.contracts.CloudLibrary
import dev.irohaco.core.contracts.CloudService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Lists and reads photos over each service's REST API (ADR-0035), with the same `HttpURLConnection` and `org.json` as
 * the sign-in. Besides listing and reading, it only moves files to the service's trash.
 */
class HttpCloudLibrary(
    private val transport: CloudTransport = UrlConnectionHttp,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : CloudLibrary {
    // shortcut: OneDrive and pCloud are not listed yet, so their accounts connect but show no photos; add them once their apps are registered.
    override val services = setOf(CloudService.GOOGLE_DRIVE, CloudService.DROPBOX)

    override suspend fun photos(service: CloudService, access: CloudAccess): List<CloudFile> = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> drivePhotos(access)
            CloudService.DROPBOX -> dropboxPhotos(access)
            else -> throw IllegalArgumentException("$service is not listed yet")
        }
    }

    override suspend fun thumbnail(service: CloudService, access: CloudAccess, id: String, sidePx: Int): ByteArray = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> {
                val link = get("$DRIVE/files/${id.encoded()}?fields=thumbnailLink", access).json().optString("thumbnailLink")
                if (link.isEmpty()) throw IOException("No small copy of $id")
                // The link ends in the size, such as "=s220".
                get(link.replace(Regex("=s\\d+$"), "=s$sidePx"), access).bytes
            }
            CloudService.DROPBOX -> content(
                "get_thumbnail_v2",
                JSONObject().put("resource", JSONObject().put(".tag", "path").put("path", id)).put("format", "jpeg").put("size", dropboxSize(sidePx)),
                access,
            )
            else -> throw IllegalArgumentException("$service is not listed yet")
        }
    }

    override suspend fun original(service: CloudService, access: CloudAccess, id: String): ByteArray = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> get("$DRIVE/files/${id.encoded()}?alt=media", access).bytes
            CloudService.DROPBOX -> content("download", JSONObject().put("path", id), access)
            else -> throw IllegalArgumentException("$service is not listed yet")
        }
    }

    override suspend fun trash(service: CloudService, access: CloudAccess, id: String) = withContext(Dispatchers.IO) {
        when (service) {
            // HttpURLConnection has no PATCH, so it goes as a POST that Google's APIs read as PATCH.
            CloudService.GOOGLE_DRIVE -> transport.send(
                "POST", "$DRIVE/files/${id.encoded()}",
                bearer(access) + mapOf("X-HTTP-Method-Override" to "PATCH", "Content-Type" to "application/json"),
                JSONObject().put("trashed", true).toString().toByteArray(),
            ).checked("trash")
            CloudService.DROPBOX -> rpc("files/delete_v2", JSONObject().put("path", id), access)
            else -> throw IllegalArgumentException("$service is not listed yet")
        }
        Unit
    }

    private fun drivePhotos(access: CloudAccess): List<CloudFile> {
        val query = "mimeType contains 'image/' and trashed = false and 'me' in owners".encoded()
        val fields = "nextPageToken,files(id,name,mimeType,size,modifiedTime,imageMediaMetadata(time))".encoded()
        val files = mutableListOf<CloudFile>()
        var page: String? = null
        do {
            val url = "$DRIVE/files?q=$query&fields=$fields&pageSize=1000&spaces=drive" + (page?.let { "&pageToken=${it.encoded()}" } ?: "")
            val json = get(url, access).json()
            val list = json.optJSONArray("files") ?: break
            for (i in 0 until list.length()) {
                val f = list.getJSONObject(i)
                files += CloudFile(
                    id = f.getString("id"),
                    name = f.getString("name"),
                    // shortcut: Drive gives parent ids, not paths, so its photos have no folder; walk the parents if folders are wanted.
                    folder = null,
                    mimeType = f.getString("mimeType"),
                    sizeBytes = f.optString("size").toLongOrNull() ?: 0,
                    modifiedAtMs = f.optString("modifiedTime").instantMs(),
                    takenAtMs = f.optJSONObject("imageMediaMetadata")?.optString("time")?.exifMs(),
                )
            }
            page = json.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return files
    }

    private fun dropboxPhotos(access: CloudAccess): List<CloudFile> {
        val files = mutableListOf<CloudFile>()
        var json = rpc("files/list_folder", JSONObject().put("path", "").put("recursive", true).put("limit", 2000), access)
        while (true) {
            val entries = json.getJSONArray("entries")
            for (i in 0 until entries.length()) {
                val e = entries.getJSONObject(i)
                val name = e.optString("name")
                val mime = IMAGE_TYPES[name.substringAfterLast('.', "").lowercase()]
                if (e.optString(".tag") != "file" || mime == null) continue
                val path = e.optString("path_display")
                files += CloudFile(
                    id = e.getString("id"),
                    name = name,
                    folder = path.substringBeforeLast('/', "").trimStart('/').takeIf { it.isNotEmpty() }?.let { "$it/" },
                    mimeType = mime,
                    sizeBytes = e.optLong("size"),
                    modifiedAtMs = e.optString("server_modified").instantMs(),
                    takenAtMs = e.optString("client_modified").instantMs(),
                )
            }
            if (!json.optBoolean("has_more")) break
            json = rpc("files/list_folder/continue", JSONObject().put("cursor", json.getString("cursor")), access)
        }
        return files
    }

    private fun get(url: String, access: CloudAccess): CloudTransport.Reply =
        transport.send("GET", url, bearer(access), null).checked(url)

    private fun rpc(path: String, args: JSONObject, access: CloudAccess): JSONObject =
        transport.send("POST", "$DROPBOX_API/$path", bearer(access) + ("Content-Type" to "application/json"), args.toString().toByteArray())
            .checked(path).json()

    private fun content(path: String, args: JSONObject, access: CloudAccess): ByteArray {
        // Dropbox-API-Arg is a header, so anything beyond ASCII goes as \u escapes.
        val arg = args.toString().map { if (it.code < 0x80) it.toString() else "\\u%04x".format(it.code) }.joinToString("")
        val headers = bearer(access) + mapOf("Dropbox-API-Arg" to arg, "Content-Type" to "application/octet-stream")
        return transport.send("POST", "$DROPBOX_CONTENT/files/$path", headers, ByteArray(0)).checked(path).bytes
    }

    private fun bearer(access: CloudAccess) = mapOf("Authorization" to "Bearer ${access.accessToken}")

    private fun CloudTransport.Reply.checked(what: String): CloudTransport.Reply =
        if (status in 200..299) this else throw IOException("$what answered $status: ${text.take(200)}")

    private fun CloudTransport.Reply.json() = JSONObject(text)

    private fun String.instantMs(): Long? = runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

    /** Drive gives a photo's capture time as EXIF writes it, in the camera's local time. */
    private fun String.exifMs(): Long? = runCatching { LocalDateTime.parse(this, EXIF).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

    private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8).replace("+", "%20")

    private companion object {
        const val DRIVE = "https://www.googleapis.com/drive/v3"
        const val DROPBOX_API = "https://api.dropboxapi.com/2"
        const val DROPBOX_CONTENT = "https://content.dropboxapi.com/2"
        val EXIF: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        // Dropbox gives no media type, so photos are known by their extension.
        val IMAGE_TYPES = mapOf(
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "heic" to "image/heic",
            "heif" to "image/heif", "webp" to "image/webp", "gif" to "image/gif",
        )

        /** Dropbox's thumbnail sizes, the smallest that covers [sidePx]. */
        fun dropboxSize(sidePx: Int) = when {
            sidePx <= 128 -> "w128h128"
            sidePx <= 256 -> "w256h256"
            sidePx <= 640 -> "w640h480"
            sidePx <= 1024 -> "w1024h768"
            else -> "w2048h1536"
        }
    }
}
