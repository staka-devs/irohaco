package dev.irohaco.infrastructure.remote

import dev.irohaco.core.application.redirectParams
import dev.irohaco.core.contracts.KeySignIn
import dev.irohaco.core.contracts.RemoteCallException
import dev.irohaco.core.contracts.RemoteFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * OpenRouter's sign-in with PKCE, which issues the user an API key. OpenRouter sends the browser back only to https or to
 * localhost, so the app listens on a free port of 127.0.0.1 until the code comes, then sends the browser on to
 * [returnTo], which brings the app forward. The code alone is worth nothing without the verifier this object keeps, and
 * a code without this sign-in's `state` is not taken, as other apps on the device can reach the port too.
 */
class OpenRouterKeySignIn(
    private val returnTo: String,
    private val authUrl: String = "https://openrouter.ai/auth",
    private val keysUrl: String = "https://openrouter.ai/api/v1/auth/keys",
    private val waitMs: Int = 5 * 60_000,
) : KeySignIn {
    override suspend fun signIn(open: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val verifier = ByteArray(32).also(SecureRandom()::nextBytes).let(B64::encodeToString)
        val challenge = B64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = ByteArray(32).also(SecureRandom()::nextBytes).let(B64::encodeToString)
        val code = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = waitMs
            val callback = "http://127.0.0.1:${server.localPort}/callback"
            open("$authUrl?callback_url=${URLEncoder.encode(callback, "UTF-8")}&code_challenge=$challenge&code_challenge_method=S256&state=$state")
            try {
                awaitCode(server, state)
            } catch (e: SocketTimeoutException) {
                throw RemoteCallException(RemoteFailure.Timeout)
            }
        }
        val body = JSONObject().put("code", code).put("code_verifier", verifier).put("code_challenge_method", "S256")
        post(keysUrl, emptyMap(), body, code, TIMEOUT_MS) { JSONObject(it.readText()).getString("key") }
    }

    /**
     * Answers each request on the port until one carries `code` and [state]; anything else, such as the browser asking for an icon, gets
     * 404, and a connection the browser opens ahead and never uses is dropped after a while.
     */
    private fun awaitCode(server: ServerSocket, state: String): String {
        while (true) {
            server.accept().use { socket ->
                socket.soTimeout = REQUEST_MS
                val target = try {
                    val request = socket.getInputStream().bufferedReader()
                    request.readLine().orEmpty().split(' ').getOrNull(1).orEmpty()
                        .also { while (!request.readLine().isNullOrEmpty()) Unit } // the rest of the request, so closing does not reset the reply
                } catch (e: IOException) {
                    ""
                }
                val code = redirectParams(target).takeIf { it["state"] == state }?.get("code")
                val reply = if (code != null) "HTTP/1.1 302 Found\r\nLocation: $returnTo\r\n" else "HTTP/1.1 404 Not Found\r\n"
                runCatching { socket.getOutputStream().write("${reply}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
                if (code != null) return code
            }
        }
    }

    private companion object {
        val B64: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
        const val TIMEOUT_MS = 30_000
        const val REQUEST_MS = 5_000
    }
}
