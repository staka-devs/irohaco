package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.core.contracts.CloudService
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class OAuthCloudAuthenticatorTest {
    private val requests = mutableListOf<Pair<String, Map<String, String>?>>()
    private var replies: (String) -> CloudHttp.Response = { CloudHttp.Response(500, "") }
    private val http = CloudHttp { _, url, _, form -> requests += url to form; replies(url) }
    private var clock = 1_000_000L
    private val auth = OAuthCloudAuthenticator(
        mapOf(CloudService.DROPBOX to "app-key", CloudService.PCLOUD to "pc-id", CloudService.ONEDRIVE to "ms-id", CloudService.GOOGLE_DRIVE to ""),
        http,
    ) { clock }

    @Test
    fun `a service without a client ID is left out`() {
        assertEquals(setOf(CloudService.DROPBOX, CloudService.PCLOUD, CloudService.ONEDRIVE), auth.services)
    }

    @Test
    fun `the sign-in page asks for the code with PKCE and offline access`() {
        val url = auth.authorizationUrl(CloudService.DROPBOX, "st", "ch")

        assertTrue(url.startsWith("https://www.dropbox.com/oauth2/authorize?"))
        listOf("response_type=code", "code_challenge=ch", "code_challenge_method=S256", "token_access_type=offline", "client_id=app-key", "state=st")
            .forEach { assertTrue(it in url, it) }
    }

    @Test
    fun `pCloud uses its token flow`() {
        val url = auth.authorizationUrl(CloudService.PCLOUD, "st", "ch")

        assertTrue("response_type=token" in url)
        assertTrue("code_challenge" !in url)
    }

    @Test
    fun `a code becomes tokens and the account it belongs to`() = runTest {
        replies = { url ->
            when {
                url.endsWith("/oauth2/token") -> CloudHttp.Response(200, """{"access_token":"at","refresh_token":"rt","expires_in":3600}""")
                else -> CloudHttp.Response(200, """{"account_id":"dbid:1","email":"me@example.com"}""")
            }
        }

        val grant = auth.finish(CloudService.DROPBOX, mapOf("code" to "c"), "verifier")

        assertEquals("dbid:1", grant.accountKey)
        assertEquals("me@example.com", grant.name)
        val token = JSONObject(grant.token)
        assertEquals(listOf("at", "rt"), listOf(token.getString("access"), token.getString("refresh")))
        assertEquals(clock + 3_600_000, token.getLong("expires"))
        assertEquals("verifier", requests.first().second?.get("code_verifier"))
    }

    @Test
    fun `an access token that has run out is refreshed, keeping a new refresh token`() = runTest {
        val stored = """{"access":"old","refresh":"rt","expires":${clock + 10_000}}"""
        replies = { CloudHttp.Response(200, """{"access_token":"new","refresh_token":"rt2","expires_in":3600}""") }

        val access = auth.access(CloudService.ONEDRIVE, stored)

        assertEquals("new", access.accessToken)
        assertEquals("rt2", JSONObject(access.token).getString("refresh"))
        assertEquals("Files.Read offline_access", requests.single().second?.get("scope"))
    }

    @Test
    fun `a token that has not run out is used as it is`() = runTest {
        val stored = """{"access":"at","refresh":"rt","expires":${clock + 3_600_000}}"""

        assertEquals("at", auth.access(CloudService.DROPBOX, stored).accessToken)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a revoked refresh token is told apart from other failures`() = runTest {
        val stored = """{"access":"old","refresh":"rt","expires":1}"""
        replies = { CloudHttp.Response(400, """{"error":"invalid_grant"}""") }
        assertFailsWith<CloudRevokedException> { auth.access(CloudService.DROPBOX, stored) }

        replies = { CloudHttp.Response(503, "") }
        assertFailsWith<IOException> { auth.access(CloudService.DROPBOX, stored) }
    }

    @Test
    fun `pCloud's token is sent only to its own API hosts`() = runTest {
        replies = { CloudHttp.Response(200, """{"result":0,"userid":42,"email":"me@example.com"}""") }

        assertFailsWith<IOException> { auth.finish(CloudService.PCLOUD, mapOf("access_token" to "t", "hostname" to "evil.example.com"), "") }
        assertEquals(emptyList(), requests)

        val grant = auth.finish(CloudService.PCLOUD, mapOf("access_token" to "t", "hostname" to "eapi.pcloud.com"), "")
        assertEquals("42", grant.accountKey)
        assertEquals("eapi.pcloud.com", auth.access(CloudService.PCLOUD, grant.token).apiHost)
    }
}
