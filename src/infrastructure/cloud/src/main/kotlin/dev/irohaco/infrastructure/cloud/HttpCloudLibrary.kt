package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudFile
import dev.irohaco.core.contracts.CloudLibrary
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.CloudStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
    override val services = CloudService.entries.toSet()

    override suspend fun photos(service: CloudService, access: CloudAccess): List<CloudFile> = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> drivePhotos(access)
            CloudService.DROPBOX -> dropboxPhotos(access)
            CloudService.ONEDRIVE -> onedrivePhotos(access)
            CloudService.PCLOUD -> pcloudPhotos(access)
        }
    }

    override suspend fun cursor(service: CloudService, access: CloudAccess): String = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> get("$DRIVE/changes/startPageToken", access).json().optString("startPageToken")
            CloudService.DROPBOX ->
                rpc("files/list_folder/get_latest_cursor", JSONObject().put("path", "").put("recursive", true), access).optString("cursor")
            CloudService.ONEDRIVE -> get("$GRAPH/me/drive/root/delta?token=latest", access).json().optString("@odata.deltaLink")
            // last=0 only returns the newest event's id.
            CloudService.PCLOUD -> pcloudGet(access, "diff", "last" to "0").opt("diffid")?.toString().orEmpty()
        }.ifEmpty { throw IOException("No change log position from $service") }
    }

    /** Asks for at most one change; any change, of a photo or not, counts. */
    override suspend fun changedSince(service: CloudService, access: CloudAccess, cursor: String): Boolean = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> get("$DRIVE/changes?pageToken=${cursor.encoded()}&pageSize=1&spaces=drive&fields=nextPageToken,changes(fileId)", access)
                .json().let { (it.optJSONArray("changes")?.length() ?: 0) > 0 || it.has("nextPageToken") }
            CloudService.DROPBOX -> rpc("files/list_folder/continue", JSONObject().put("cursor", cursor), access)
                .let { (it.optJSONArray("entries")?.length() ?: 0) > 0 || it.optBoolean("has_more") }
            CloudService.ONEDRIVE -> {
                // The delta link carries the token, so it is followed only to Microsoft Graph.
                if (!cursor.startsWith("$GRAPH/")) throw IOException("Not a Graph delta link")
                get(cursor, access).json().let { (it.optJSONArray("value")?.length() ?: 0) > 0 || it.has("@odata.nextLink") }
            }
            CloudService.PCLOUD -> (pcloudGet(access, "diff", "diffid" to cursor, "limit" to "1").optJSONArray("entries")?.length() ?: 0) > 0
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
            CloudService.ONEDRIVE -> {
                val side = "c${sidePx}x$sidePx"
                val sets = get("$GRAPH/me/drive/items/${id.encoded()}/thumbnails?select=$side", access).json().optJSONArray("value")
                val link = sets?.optJSONObject(0)?.optJSONObject(side)?.optString("url").orEmpty()
                if (link.isEmpty()) throw IOException("No small copy of $id")
                unsigned(link)
            }
            CloudService.PCLOUD -> {
                // pCloud's sides go in steps of 4, up to 2048 wide and 1024 high.
                val side = ((sidePx.coerceIn(16, 1024) + 3) / 4) * 4
                transport.send("GET", pcloud(access, "getthumb", "fileid" to id, "size" to "${side}x$side", "type" to "jpg"), emptyMap(), null)
                    .checked("getthumb").also { if (it.isJson()) it.json().pcloudChecked("getthumb") }.bytes
            }
        }
    }

    override suspend fun original(service: CloudService, access: CloudAccess, id: String): ByteArray = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> get("$DRIVE/files/${id.encoded()}?alt=media", access).bytes
            CloudService.DROPBOX -> content("download", JSONObject().put("path", id), access)
            CloudService.ONEDRIVE ->
                unsigned(get("$GRAPH/me/drive/items/${id.encoded()}?select=id,@microsoft.graph.downloadUrl", access).json().getString("@microsoft.graph.downloadUrl"))
            CloudService.PCLOUD -> {
                val link = pcloudGet(access, "getfilelink", "fileid" to id)
                unsigned("https://${link.getJSONArray("hosts").getString(0)}${link.getString("path")}")
            }
        }
    }

    override suspend fun version(service: CloudService, access: CloudAccess, id: String): String? = withContext(Dispatchers.IO) {
        when (service) {
            CloudService.GOOGLE_DRIVE -> get("$DRIVE/files/${id.encoded()}?fields=md5Checksum", access).json().getString("md5Checksum")
            CloudService.DROPBOX -> rpc("files/get_metadata", JSONObject().put("path", id), access).getString("rev")
            CloudService.ONEDRIVE -> get("$GRAPH/me/drive/items/${id.encoded()}?select=id,eTag", access).json().getString("eTag")
            // shortcut: pCloud does not document that an upload over a file keeps its id, so its files are not replaced; add it once tried.
            CloudService.PCLOUD -> null
        }
    }

    override suspend fun replace(service: CloudService, access: CloudAccess, id: String, bytes: ByteArray, version: String): String? =
        withContext(Dispatchers.IO) {
            when (service) {
                // Drive's upload takes no condition, so the version is read just before; Drive keeps the old content as a revision.
                // A simple upload stops at 5 MB, so a resumable one sends the photo.
                CloudService.GOOGLE_DRIVE -> {
                    if (get("$DRIVE/files/${id.encoded()}?fields=md5Checksum", access).json().getString("md5Checksum") != version) return@withContext null
                    val session = transport.send(
                        "POST", "$DRIVE_UPLOAD/files/${id.encoded()}?uploadType=resumable&fields=md5Checksum",
                        bearer(access) + mapOf("X-HTTP-Method-Override" to "PATCH", "Content-Type" to "application/json"), "{}".toByteArray(),
                    ).checked("upload").location ?: throw IOException("upload answered no session")
                    transport.send("PUT", session, bearer(access) + ("Content-Type" to "image/jpeg"), bytes).checked("upload").json().getString("md5Checksum")
                }
                // Dropbox writes only over the given rev, refusing with 409 conflict otherwise.
                CloudService.DROPBOX -> {
                    val mode = JSONObject().put(".tag", "update").put("update", version)
                    val reply = upload(JSONObject().put("path", id).put("mode", mode).put("autorename", false).put("mute", true).put("strict_conflict", true), bytes, access)
                    if (reply.status == 409 && "conflict" in reply.text) null else reply.checked("upload").json().getString("rev")
                }
                // If-Match makes OneDrive refuse with 412 once the file changed.
                CloudService.ONEDRIVE -> {
                    val reply = transport.send(
                        "PUT", "$GRAPH/me/drive/items/${id.encoded()}/content",
                        bearer(access) + mapOf("If-Match" to version, "Content-Type" to "application/octet-stream"), bytes,
                    )
                    if (reply.status == 412) null else reply.checked("upload").json().getString("eTag")
                }
                CloudService.PCLOUD -> throw UnsupportedOperationException()
            }
        }

    override suspend fun stream(service: CloudService, access: CloudAccess, id: String): CloudStream = withContext(Dispatchers.IO) {
        when (service) {
            // Drive has no signed link, so the token goes along, to Google's API host only.
            CloudService.GOOGLE_DRIVE -> CloudStream("$DRIVE/files/${id.encoded()}?alt=media", bearer(access))
            CloudService.DROPBOX -> CloudStream(rpc("files/get_temporary_link", JSONObject().put("path", id), access).getString("link"))
            CloudService.ONEDRIVE ->
                CloudStream(get("$GRAPH/me/drive/items/${id.encoded()}?select=id,@microsoft.graph.downloadUrl", access).json().getString("@microsoft.graph.downloadUrl"))
            CloudService.PCLOUD -> pcloudGet(access, "getfilelink", "fileid" to id).let {
                CloudStream("https://${it.getJSONArray("hosts").getString(0)}${it.getString("path")}")
            }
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
            // Both move the file to the service's recycle bin.
            CloudService.ONEDRIVE -> transport.send("DELETE", "$GRAPH/me/drive/items/${id.encoded()}", bearer(access), null).checked("delete")
            CloudService.PCLOUD -> pcloudGet(access, "deletefile", "fileid" to id)
        }
        Unit
    }

    override suspend fun rename(service: CloudService, access: CloudAccess, id: String, name: String): Boolean = withContext(Dispatchers.IO) {
        when (service) {
            // Drive lets two files in a folder share a name, so nothing is refused.
            CloudService.GOOGLE_DRIVE -> transport.send(
                "POST", "$DRIVE/files/${id.encoded()}",
                bearer(access) + mapOf("X-HTTP-Method-Override" to "PATCH", "Content-Type" to "application/json"),
                JSONObject().put("name", name).toString().toByteArray(),
            ).checked("rename").let { true }
            CloudService.DROPBOX -> {
                val path = rpc("files/get_metadata", JSONObject().put("path", id), access).getString("path_display")
                val to = path.substringBeforeLast('/') + "/" + name
                val reply = transport.send(
                    "POST", "$DROPBOX_API/files/move_v2", bearer(access) + ("Content-Type" to "application/json"),
                    JSONObject().put("from_path", id).put("to_path", to).toString().toByteArray(),
                )
                // A file already there comes back as 409 with to/conflict.
                if (reply.status == 409 && "conflict" in reply.text) false else reply.checked("move_v2").let { true }
            }
            CloudService.ONEDRIVE -> graphPatch(access, id, JSONObject().put("name", name))
            // renamefile is not documented to refuse a taken name, so the folder is read first and nothing is overwritten.
            CloudService.PCLOUD -> {
                val parent = pcloudGet(access, "stat", "fileid" to id).getJSONObject("metadata").getString("parentfolderid")
                if (pcloudNames(access, parent).contains(name)) return@withContext false
                pcloudGet(access, "renamefile", "fileid" to id, "toname" to name)
                true
            }
        }
    }

    override suspend fun move(service: CloudService, access: CloudAccess, id: String, folder: String) = place(service, access, id, folder, copy = false)

    override suspend fun copy(service: CloudService, access: CloudAccess, id: String, folder: String) = place(service, access, id, folder, copy = true)

    private suspend fun place(service: CloudService, access: CloudAccess, id: String, folder: String, copy: Boolean): Boolean = withContext(Dispatchers.IO) {
        val path = folder.split('/').filter { it.isNotBlank() }
        when (service) {
            // Drive lets two files in a folder share a name, so nothing is refused or overwritten.
            CloudService.GOOGLE_DRIVE -> {
                val target = driveFolder(access, path)
                if (copy) {
                    transport.send(
                        "POST", "$DRIVE/files/${id.encoded()}/copy", bearer(access) + ("Content-Type" to "application/json"),
                        JSONObject().put("parents", JSONArray().put(target)).toString().toByteArray(),
                    ).checked("copy")
                } else {
                    val old = get("$DRIVE/files/${id.encoded()}?fields=parents", access).json().optJSONArray("parents")
                    val from = (0 until (old?.length() ?: 0)).joinToString(",") { old!!.getString(it) }
                    transport.send(
                        "POST", "$DRIVE/files/${id.encoded()}?addParents=${target.encoded()}&removeParents=${from.encoded()}",
                        bearer(access) + mapOf("X-HTTP-Method-Override" to "PATCH", "Content-Type" to "application/json"), "{}".toByteArray(),
                    ).checked("move")
                }
                true
            }
            // Dropbox makes the folders a path lacks, and refuses a taken name with 409 to/conflict.
            CloudService.DROPBOX -> {
                val name = rpc("files/get_metadata", JSONObject().put("path", id), access).getString("path_display").substringAfterLast('/')
                val to = "/" + (path + name).joinToString("/")
                val reply = transport.send(
                    "POST", "$DROPBOX_API/files/${if (copy) "copy_v2" else "move_v2"}", bearer(access) + ("Content-Type" to "application/json"),
                    JSONObject().put("from_path", id).put("to_path", to).toString().toByteArray(),
                )
                if (reply.status == 409 && "conflict" in reply.text) false else reply.checked("place").let { true }
            }
            CloudService.ONEDRIVE -> {
                val target = graphFolder(access, path)
                val parent = JSONObject().put("id", target.getString("id"))
                target.optJSONObject("parentReference")?.optString("driveId")?.takeIf { it.isNotEmpty() }?.let { parent.put("driveId", it) }
                if (copy) {
                    // The copy runs after the reply; a name taken there then fails it, and nothing is overwritten.
                    transport.send(
                        "POST", "$GRAPH/me/drive/items/${id.encoded()}/copy?@microsoft.graph.conflictBehavior=fail",
                        bearer(access) + ("Content-Type" to "application/json"), JSONObject().put("parentReference", parent).toString().toByteArray(),
                    ).checked("copy")
                    true
                } else {
                    graphPatch(access, id, JSONObject().put("parentReference", parent))
                }
            }
            CloudService.PCLOUD -> {
                val target = pcloudFolder(access, path)
                val name = pcloudGet(access, "stat", "fileid" to id).getJSONObject("metadata").getString("name")
                if (pcloudNames(access, target).contains(name)) return@withContext false
                if (copy) pcloudGet(access, "copyfile", "fileid" to id, "tofolderid" to target, "noover" to "1")
                else pcloudGet(access, "renamefile", "fileid" to id, "tofolderid" to target)
                true
            }
        }
    }

    /** The id of the Drive folder at [path] under My Drive, made where missing. */
    private fun driveFolder(access: CloudAccess, path: List<String>): String = path.fold("root") { parent, name ->
        val q = "name = '${name.replace("\\", "\\\\").replace("'", "\\'")}' and '$parent' in parents and mimeType = '$DRIVE_FOLDER' and trashed = false"
        get("$DRIVE/files?q=${q.encoded()}&fields=files(id)", access).json().getJSONArray("files").optJSONObject(0)?.getString("id")
            ?: transport.send(
                "POST", "$DRIVE/files?fields=id", bearer(access) + ("Content-Type" to "application/json"),
                JSONObject().put("name", name).put("mimeType", DRIVE_FOLDER).put("parents", JSONArray().put(parent)).toString().toByteArray(),
            ).checked("folder").json().getString("id")
    }

    /** The OneDrive folder at [path], made where missing, with its drive. */
    private fun graphFolder(access: CloudAccess, path: List<String>): JSONObject {
        var folder = get("$GRAPH/me/drive/root?select=id,parentReference", access).json()
        for (name in path) {
            val children = get("$GRAPH/me/drive/items/${folder.getString("id").encoded()}/children?select=id,name,folder,parentReference&top=999", access).json()
                .getJSONArray("value")
            folder = (0 until children.length()).map { children.getJSONObject(it) }.firstOrNull { it.has("folder") && it.optString("name") == name }
                ?: transport.send(
                    "POST", "$GRAPH/me/drive/items/${folder.getString("id").encoded()}/children", bearer(access) + ("Content-Type" to "application/json"),
                    JSONObject().put("name", name).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail").toString().toByteArray(),
                ).checked("folder").json()
        }
        return folder
    }

    /** HttpURLConnection has no PATCH, so it goes inside a JSON batch, which Graph documents for any method; false on 409. */
    private fun graphPatch(access: CloudAccess, id: String, body: JSONObject): Boolean {
        val patch = JSONObject().put("id", "1").put("method", "PATCH").put("url", "/me/drive/items/${id.encoded()}")
            .put("headers", JSONObject().put("Content-Type", "application/json")).put("body", body)
        val reply = transport.send(
            "POST", "$GRAPH/\$batch", bearer(access) + ("Content-Type" to "application/json"),
            JSONObject().put("requests", JSONArray().put(patch)).toString().toByteArray(),
        ).checked("batch").json().getJSONArray("responses").getJSONObject(0)
        return when (val status = reply.optInt("status")) {
            in 200..299 -> true
            409 -> false
            else -> throw IOException("PATCH answered $status: ${reply.optJSONObject("body")?.toString()?.take(200)}")
        }
    }

    /** The id of the pCloud folder at [path], made where missing. */
    private fun pcloudFolder(access: CloudAccess, path: List<String>): String = path.fold("0") { parent, name ->
        val contents = pcloudGet(access, "listfolder", "folderid" to parent).getJSONObject("metadata").optJSONArray("contents")
        (0 until (contents?.length() ?: 0)).map { contents!!.getJSONObject(it) }.firstOrNull { it.optBoolean("isfolder") && it.optString("name") == name }
            ?.getString("folderid")
            ?: pcloudGet(access, "createfolder", "folderid" to parent, "name" to name).getJSONObject("metadata").getString("folderid")
    }

    private fun pcloudNames(access: CloudAccess, folderId: String): Set<String> {
        val contents = pcloudGet(access, "listfolder", "folderid" to folderId).getJSONObject("metadata").optJSONArray("contents")
        return (0 until (contents?.length() ?: 0)).map { contents!!.getJSONObject(it).optString("name") }.toSet()
    }

    /** Drive gives parent ids, not paths, so the folders are listed too and the paths put together from them. */
    private fun drivePhotos(access: CloudAccess): List<CloudFile> {
        val folders = driveFiles(access, "mimeType = 'application/vnd.google-apps.folder'", "id,name,parents")
            .associateBy { it.getString("id") }
        fun path(id: String?): String {
            val folder = id?.let(folders::get) ?: return "" // My Drive itself is not listed
            return path(folder.optJSONArray("parents")?.optString(0)) + folder.getString("name") + "/"
        }
        val fields = "id,name,mimeType,size,modifiedTime,parents,imageMediaMetadata(time),videoMediaMetadata(durationMillis)"
        return driveFiles(access, "(mimeType contains 'image/' or mimeType contains 'video/')", fields)
            .map { f ->
                CloudFile(
                    id = f.getString("id"),
                    name = f.getString("name"),
                    folder = path(f.optJSONArray("parents")?.optString(0)).ifEmpty { null },
                    mimeType = f.getString("mimeType"),
                    sizeBytes = f.optString("size").toLongOrNull() ?: 0,
                    modifiedAtMs = f.optString("modifiedTime").instantMs(),
                    takenAtMs = f.optJSONObject("imageMediaMetadata")?.optString("time")?.exifMs(),
                    durationMs = f.optJSONObject("videoMediaMetadata")?.optString("durationMillis")?.toLongOrNull(),
                )
            }
    }

    private fun driveFiles(access: CloudAccess, kind: String, fields: String): List<JSONObject> {
        val query = "$kind and trashed = false and 'me' in owners".encoded()
        val files = mutableListOf<JSONObject>()
        var page: String? = null
        do {
            val url = "$DRIVE/files?q=$query&fields=${"nextPageToken,files($fields)".encoded()}&pageSize=1000&spaces=drive" +
                (page?.let { "&pageToken=${it.encoded()}" } ?: "")
            val json = get(url, access).json()
            val list = json.optJSONArray("files") ?: break
            for (i in 0 until list.length()) files += list.getJSONObject(i)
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
                val mime = MEDIA_TYPES[name.substringAfterLast('.', "").lowercase()]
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

    /**
     * OneDrive's delta lists every file and folder but gives no paths, so folders are put together from the parent ids.
     */
    private fun onedrivePhotos(access: CloudAccess): List<CloudFile> {
        val select = "id,name,file,photo,video,size,lastModifiedDateTime,parentReference,deleted,root,folder"
        val items = LinkedHashMap<String, JSONObject>()
        var url: String? = "$GRAPH/me/drive/root/delta?select=$select"
        while (url != null) {
            val json = get(url, access).json()
            val list = json.getJSONArray("value")
            for (i in 0 until list.length()) list.getJSONObject(i).let { items[it.getString("id")] = it }
            url = json.optString("@odata.nextLink").ifEmpty { null }
        }
        fun path(id: String?): String {
            val item = id?.let(items::get) ?: return ""
            if (item.has("root")) return ""
            return path(item.optJSONObject("parentReference")?.optString("id")) + item.getString("name") + "/"
        }
        return items.values.mapNotNull { item ->
            val mime = item.optJSONObject("file")?.optString("mimeType").orEmpty()
            if (item.has("deleted") || !(mime.startsWith("image/") || mime.startsWith("video/"))) return@mapNotNull null
            CloudFile(
                id = item.getString("id"),
                name = item.getString("name"),
                folder = path(item.optJSONObject("parentReference")?.optString("id")).ifEmpty { null },
                mimeType = mime,
                sizeBytes = item.optLong("size"),
                modifiedAtMs = item.optString("lastModifiedDateTime").instantMs(),
                takenAtMs = item.optJSONObject("photo")?.optString("takenDateTime")?.instantMs(),
                durationMs = item.optJSONObject("video")?.optLong("duration")?.takeIf { it > 0 },
            )
        }
    }

    /**
     * pCloud refuses an app's token a recursive listing of the root (1101, "Invalid request"), so the root is listed
     * alone and each folder in it whole. Its photos are category 1 and its videos 2.
     */
    private fun pcloudPhotos(access: CloudAccess): List<CloudFile> {
        val files = mutableListOf<CloudFile>()
        fun walk(folder: JSONObject, path: String) {
            val contents = folder.optJSONArray("contents") ?: return
            for (i in 0 until contents.length()) {
                val e = contents.getJSONObject(i)
                if (e.optBoolean("isfolder")) {
                    // Only the root's own folders come without contents.
                    val whole = if (e.has("contents")) e else pcloudGet(access, "listfolder", "folderid" to e.get("folderid").toString(), "recursive" to "1").getJSONObject("metadata")
                    walk(whole, path + e.getString("name") + "/")
                } else if (e.optInt("category") in PCLOUD_MEDIA) {
                    files += CloudFile(
                        id = e.get("fileid").toString(),
                        name = e.getString("name"),
                        folder = path.ifEmpty { null },
                        mimeType = e.optString("contenttype").ifEmpty { if (e.optInt("category") == 2) "video/mp4" else "image/jpeg" },
                        sizeBytes = e.optLong("size"),
                        modifiedAtMs = e.optString("modified").rfc1123Ms(),
                        takenAtMs = null,
                        // Seconds, as text.
                        durationMs = e.optString("duration").toDoubleOrNull()?.let { (it * 1000).toLong() },
                    )
                }
            }
        }
        walk(pcloudGet(access, "listfolder", "folderid" to "0").getJSONObject("metadata"), "")
        return files
    }

    /** pCloud answers 200 with a non-zero result when it refuses. */
    private fun pcloudGet(access: CloudAccess, method: String, vararg params: Pair<String, String>): JSONObject =
        transport.send("GET", pcloud(access, method, *params), emptyMap(), null).checked(method).json().pcloudChecked(method)

    private fun pcloud(access: CloudAccess, method: String, vararg params: Pair<String, String>): String {
        // The token goes only to pCloud's own API hosts.
        val host = access.apiHost?.takeIf { it in PCLOUD_HOSTS } ?: throw IOException("Unknown pCloud host")
        val query = (params.toList() + ("access_token" to access.accessToken)).joinToString("&") { (k, v) -> "$k=${v.encoded()}" }
        return "https://$host/$method?$query"
    }

    private fun JSONObject.pcloudChecked(what: String): JSONObject {
        val result = optInt("result", -1)
        if (result == 0) return this
        throw IOException("$what answered $result: ${optString("error")}")
    }

    private fun CloudTransport.Reply.isJson() = bytes.isNotEmpty() && bytes[0] == '{'.code.toByte()

    /** A signed download link carries its own permission, so the account's token is not sent with it. */
    private fun unsigned(url: String): ByteArray = transport.send("GET", url, emptyMap(), null).checked("download").bytes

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

    private fun upload(args: JSONObject, bytes: ByteArray, access: CloudAccess): CloudTransport.Reply {
        val arg = args.toString().map { if (it.code < 0x80) it.toString() else "\\u%04x".format(it.code) }.joinToString("")
        return transport.send("POST", "$DROPBOX_CONTENT/files/upload", bearer(access) + mapOf("Dropbox-API-Arg" to arg, "Content-Type" to "application/octet-stream"), bytes)
    }

    private fun bearer(access: CloudAccess) = mapOf("Authorization" to "Bearer ${access.accessToken}")

    private fun CloudTransport.Reply.checked(what: String): CloudTransport.Reply =
        if (status in 200..299) this else throw IOException("$what answered $status: ${text.take(200)}")

    private fun CloudTransport.Reply.json() = JSONObject(text)

    private fun String.instantMs(): Long? = runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

    /** Drive gives a photo's capture time as EXIF writes it, in the camera's local time. */
    private fun String.exifMs(): Long? = runCatching { LocalDateTime.parse(this, EXIF).atZone(zone).toInstant().toEpochMilli() }.getOrNull()

    private fun String.rfc1123Ms(): Long? =
        runCatching { java.time.ZonedDateTime.parse(this, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()

    private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8).replace("+", "%20")

    private companion object {
        const val DRIVE = "https://www.googleapis.com/drive/v3"
        const val DROPBOX_API = "https://api.dropboxapi.com/2"
        const val DROPBOX_CONTENT = "https://content.dropboxapi.com/2"
        const val DRIVE_UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        const val GRAPH = "https://graph.microsoft.com/v1.0"
        const val DRIVE_FOLDER = "application/vnd.google-apps.folder"
        val PCLOUD_HOSTS = setOf("api.pcloud.com", "eapi.pcloud.com")
        val EXIF: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

        val PCLOUD_MEDIA = setOf(1, 2)

        // Dropbox gives no media type, so photos and videos are known by their extension.
        val MEDIA_TYPES = mapOf(
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "heic" to "image/heic",
            "heif" to "image/heif", "webp" to "image/webp", "gif" to "image/gif",
            "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime", "3gp" to "video/3gpp",
            "webm" to "video/webm", "mkv" to "video/x-matroska",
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
