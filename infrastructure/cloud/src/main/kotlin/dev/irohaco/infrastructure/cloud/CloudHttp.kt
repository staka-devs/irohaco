package dev.irohaco.infrastructure.cloud

import java.net.HttpURLConnection
import java.net.URL

/** One HTTPS request to a cloud service; tests put a fake in its place. */
fun interface CloudHttp {
    class Response(val status: Int, val body: String)

    /** [form] is sent as application/x-www-form-urlencoded; a POST without it sends JSON null. */
    fun request(method: String, url: String, headers: Map<String, String>, form: Map<String, String>?): Response
}

/** One HTTPS request whose body and answer are bytes, for listing and downloading files; tests put a fake in its place. */
fun interface CloudTransport {
    class Reply(val status: Int, val bytes: ByteArray, val location: String? = null) {
        val text: String get() = bytes.decodeToString()
    }

    /** [body] is sent as it is, with the Content-Type in [headers]. */
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Reply
}

internal object UrlConnectionHttp : CloudHttp, CloudTransport {
    private const val TIMEOUT_MS = 30_000

    override fun request(method: String, url: String, headers: Map<String, String>, form: Map<String, String>?): CloudHttp.Response {
        // Android sends a form's Content-Type with any body, which Dropbox's argument-less calls refuse; they take JSON null.
        val type = if (form != null) "application/x-www-form-urlencoded" else "application/json"
        val body = if (method == "POST") (form?.let(OAuthCloudAuthenticator::form) ?: "null").toByteArray() else null
        return send(method, url, headers + ("Content-Type" to type), body).let { CloudHttp.Response(it.status, it.text) }
    }

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): CloudTransport.Reply {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = method
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return CloudTransport.Reply(status, stream?.use { it.readBytes() } ?: ByteArray(0), connection.getHeaderField("Location"))
        } finally {
            connection.disconnect()
        }
    }
}
