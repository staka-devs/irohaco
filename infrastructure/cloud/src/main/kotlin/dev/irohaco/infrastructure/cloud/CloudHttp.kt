package dev.irohaco.infrastructure.cloud

import java.net.HttpURLConnection
import java.net.URL

/** One HTTPS request to a cloud service; tests put a fake in its place. */
fun interface CloudHttp {
    class Response(val status: Int, val body: String)

    /** [form] is sent as application/x-www-form-urlencoded; a POST without it sends JSON null. */
    fun request(method: String, url: String, headers: Map<String, String>, form: Map<String, String>?): Response
}

internal object UrlConnectionHttp : CloudHttp {
    private const val TIMEOUT_MS = 30_000

    override fun request(method: String, url: String, headers: Map<String, String>, form: Map<String, String>?): CloudHttp.Response {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = method
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (method == "POST") {
                connection.doOutput = true
                // Android sends a form's Content-Type with any body, which Dropbox's argument-less calls refuse; they take JSON null.
                val body = form?.let(OAuthCloudAuthenticator::form) ?: "null"
                connection.setRequestProperty("Content-Type", if (form != null) "application/x-www-form-urlencoded" else "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return CloudHttp.Response(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}
