package dev.irohaco.infrastructure.remote

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.assertEquals

/** The sign-in against a stand-in for OpenRouter's key endpoint; the browser is a GET to the port the app listens on. */
@RunWith(RobolectricTestRunner::class)
class OpenRouterKeySignInTest {
    private var exchanged: JSONObject? = null
    private val keys = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/keys") { exchange ->
            exchanged = JSONObject(exchange.requestBody.bufferedReader().readText())
            val bytes = """{"key":"sk-or-v1-issued","user_id":null}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }

    @After
    fun tearDown() = keys.stop(0)

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }

    @Test
    fun `the code that comes back to the port is exchanged with the verifier for a key`() = runTest {
        var page = ""
        var back: String? = null
        val signIn = OpenRouterKeySignIn("dev.irohaco://key-issued", "https://openrouter.test/auth", "http://127.0.0.1:${keys.address.port}/keys", 5_000)

        val key = signIn.signIn { url ->
            page = url
            val callback = URLDecoder.decode(URI(url).rawQuery.split('&').first { it.startsWith("callback_url=") }.substringAfter('='), "UTF-8")
            val state = URI(url).rawQuery.split('&').first { it.startsWith("state=") }
            thread {
                assertEquals(404, get("$callback/favicon.ico").responseCode)
                assertEquals(404, get("$callback?code=forged").responseCode)
                assertEquals(404, get("$callback?code=forged&state=guess").responseCode)
                back = get("$callback?code=abc%2B1&$state").getHeaderField("Location")
            }
        }

        assertEquals("sk-or-v1-issued", key)
        assertEquals("dev.irohaco://key-issued", back)
        val body = checkNotNull(exchanged)
        assertEquals("abc+1", body.getString("code"))
        assertEquals("S256", body.getString("code_challenge_method"))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(body.getString("code_verifier").toByteArray()))
        assertEquals(true, page.startsWith("https://openrouter.test/auth?callback_url=http%3A%2F%2F127.0.0.1%3A"))
        assertEquals(true, page.contains("code_challenge=$challenge&code_challenge_method=S256"))
    }
}
