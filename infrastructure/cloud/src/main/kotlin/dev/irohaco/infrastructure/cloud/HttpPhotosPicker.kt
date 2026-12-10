package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.PhotosPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Google フォト's Picker API over REST (ADR-0035), with the same `HttpURLConnection` and `org.json` as the cloud library. */
class HttpPhotosPicker(
    private val transport: CloudTransport = UrlConnectionHttp,
    private val fetch: (url: String, headers: Map<String, String>, to: File) -> Unit = ::stream,
) : PhotosPicker {
    override suspend fun start(token: String) = withContext(Dispatchers.IO) {
        val json = call("POST", "$API/sessions", token, "{}".toByteArray())
        val polling = json.optJSONObject("pollingConfig")
        PhotosPicker.Session(
            id = json.getString("id"),
            pickerUri = json.getString("pickerUri"),
            pollMs = polling?.optString("pollInterval").seconds() ?: DEFAULT_POLL_MS,
            timeoutMs = polling?.optString("timeoutIn").seconds() ?: DEFAULT_TIMEOUT_MS,
        )
    }

    override suspend fun picked(token: String, sessionId: String) = withContext(Dispatchers.IO) {
        call("GET", "$API/sessions/${sessionId.encoded()}", token).optBoolean("mediaItemsSet")
    }

    override suspend fun items(token: String, sessionId: String) = withContext(Dispatchers.IO) {
        buildList {
            var page: String? = null
            do {
                val url = "$API/mediaItems?sessionId=${sessionId.encoded()}&pageSize=100" + (page?.let { "&pageToken=${it.encoded()}" } ?: "")
                val json = call("GET", url, token)
                val items = json.optJSONArray("mediaItems")
                for (i in 0 until (items?.length() ?: 0)) {
                    val item = items!!.getJSONObject(i)
                    val file = item.getJSONObject("mediaFile")
                    add(
                        PhotosPicker.Picked(
                            id = item.getString("id"),
                            fileName = file.optString("filename").ifEmpty { item.getString("id") },
                            mimeType = file.optString("mimeType"),
                            video = item.optString("type") == "VIDEO",
                            baseUrl = file.getString("baseUrl"),
                        ),
                    )
                }
                page = json.optString("nextPageToken").ifEmpty { null }
            } while (page != null)
        }
    }

    // "=d" is the original photo with its metadata except the location; "=dv" the video, transcoded.
    override suspend fun download(token: String, item: PhotosPicker.Picked, to: File) = withContext(Dispatchers.IO) {
        fetch(item.baseUrl + if (item.video) "=dv" else "=d", bearer(token), to)
    }

    override suspend fun end(token: String, sessionId: String) {
        withContext(Dispatchers.IO) { call("DELETE", "$API/sessions/${sessionId.encoded()}", token) }
    }

    private fun call(method: String, url: String, token: String, body: ByteArray? = null): JSONObject {
        val headers = bearer(token) + if (body != null) mapOf("Content-Type" to "application/json") else emptyMap()
        val reply = transport.send(method, url, headers, body)
        if (reply.status !in 200..299) throw IOException("$url answered ${reply.status}: ${reply.text.take(200)}")
        return if (reply.text.isBlank()) JSONObject() else JSONObject(reply.text)
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun String.encoded() = URLEncoder.encode(this, Charsets.UTF_8)

    private companion object {
        const val API = "https://photospicker.googleapis.com/v1"
        const val DEFAULT_POLL_MS = 5_000L
        const val DEFAULT_TIMEOUT_MS = 30 * 60_000L

        /** A duration such as "3.5s". */
        fun String?.seconds(): Long? = this?.removeSuffix("s")?.toDoubleOrNull()?.let { (it * 1000).toLong() }

        /** Writes the answer to a file as it arrives, so a long video never sits in memory. */
        fun stream(url: String, headers: Map<String, String>, to: File) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("Download answered $status")
                connection.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
            } finally {
                connection.disconnect()
            }
        }
    }
}
