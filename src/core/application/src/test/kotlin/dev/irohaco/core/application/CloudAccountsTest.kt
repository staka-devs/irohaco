package dev.irohaco.core.application

import dev.irohaco.core.contracts.redirectParams
import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudAccountStore
import dev.irohaco.core.contracts.CloudAuthenticator
import dev.irohaco.core.contracts.CloudGrant
import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.CloudTokenStore
import dev.irohaco.core.contracts.VolumeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CloudAccountsTest {
    private val store = FakeStore()
    private val auth = FakeAuth()
    private val tokens = FakeTokens()
    private val accounts = CloudAccounts(store, auth, tokens, newId = { "v1" })

    private fun stateOf(url: String) = redirectParams(url)["state"]!!

    @Test
    fun `a sign-in connects the account and keeps its tokens under the volume`() = runTest {
        val state = stateOf(accounts.begin(CloudService.DROPBOX))

        assertEquals(CloudSignIn.CONNECTED, accounts.finish("dev.irohaco:/oauth2redirect?code=c&state=$state"))

        assertEquals(listOf(CloudAccount("v1", CloudService.DROPBOX, "me@example.com", VolumeState.ONLINE)), store.list.value)
        assertEquals("tokens-for-c", tokens.map["v1"])
        // PKCE: the challenge sent first is the S256 hash of the verifier sent with the code.
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(auth.verifier!!.toByteArray()))
        assertEquals(challenge, auth.challenge)
    }

    @Test
    fun `a redirect with another state, or the same one twice, connects nothing`() = runTest {
        val state = stateOf(accounts.begin(CloudService.DROPBOX))

        assertEquals(CloudSignIn.FAILED, accounts.finish("dev.irohaco:/oauth2redirect?code=c&state=forged"))
        assertEquals(CloudSignIn.CONNECTED, accounts.finish("dev.irohaco:/oauth2redirect?code=c&state=$state"))
        assertEquals(CloudSignIn.FAILED, accounts.finish("dev.irohaco:/oauth2redirect?code=c&state=$state"))
        assertEquals(1, store.list.value.size)
    }

    @Test
    fun `turning the sign-in down is a cancel, not a failure`() = runTest {
        val state = stateOf(accounts.begin(CloudService.ONEDRIVE))

        assertEquals(CloudSignIn.CANCELLED, accounts.finish("dev.irohaco:/oauth2redirect?error=access_denied&state=$state"))
        assertEquals(emptyList(), store.list.value)
    }

    @Test
    fun `a sign-in on the system's own screen connects from its token`() = runTest {
        assertEquals(CloudSignIn.CANCELLED, accounts.finishWithToken(CloudService.GOOGLE_DRIVE) { null })
        assertEquals(CloudSignIn.FAILED, accounts.finishWithToken(CloudService.GOOGLE_DRIVE) { error("no Play services") })
        assertEquals(emptyList(), store.list.value)

        assertEquals(CloudSignIn.CONNECTED, accounts.finishWithToken(CloudService.GOOGLE_DRIVE) { "t" })
        assertEquals(CloudService.GOOGLE_DRIVE, store.list.value.single().service)
        assertEquals("tokens-for-t", tokens.map["v1"])
    }

    @Test
    fun `the token in a fragment is read too`() {
        assertEquals(
            mapOf("access_token" to "a b", "state" to "s", "hostname" to "eapi.pcloud.com"),
            redirectParams("dev.irohaco:/oauth2redirect#access_token=a%20b&state=s&hostname=eapi.pcloud.com"),
        )
    }

    @Test
    fun `disconnecting forgets the tokens and leaves the account inaccessible`() = runTest {
        accounts.finish("x?code=c&state=" + stateOf(accounts.begin(CloudService.PCLOUD)))

        accounts.disconnect("v1")

        assertEquals(VolumeState.INACCESSIBLE, store.list.value.single().state)
        assertNull(tokens.map["v1"])
    }

    @Test
    fun `revoked tokens make the account inaccessible`() = runTest {
        accounts.finish("x?code=c&state=" + stateOf(accounts.begin(CloudService.GOOGLE_DRIVE)))
        auth.revoked = true

        assertFailsWith<CloudRevokedException> { accounts.access(store.list.value.single()) }

        assertEquals(VolumeState.INACCESSIBLE, store.list.value.single().state)
        assertNull(tokens.map["v1"])
    }

    @Test
    fun `a refresh that replaces the refresh token is kept`() = runTest {
        accounts.finish("x?code=c&state=" + stateOf(accounts.begin(CloudService.ONEDRIVE)))

        assertEquals("access", accounts.access(store.list.value.single()).accessToken)

        assertEquals("tokens-for-c+refreshed", tokens.map["v1"])
    }

    private class FakeAuth : CloudAuthenticator {
        var challenge: String? = null
        var verifier: String? = null
        var revoked = false
        override val services = CloudService.entries.toSet()

        override fun authorizationUrl(service: CloudService, state: String, codeChallenge: String): String {
            challenge = codeChallenge
            return URI("https", "auth.example.com", "/authorize", "state=$state", null).toString()
        }

        override suspend fun finish(service: CloudService, redirect: Map<String, String>, codeVerifier: String): CloudGrant {
            verifier = codeVerifier
            return CloudGrant("account-1", "me@example.com", "tokens-for-${redirect["code"] ?: redirect["access_token"]}")
        }

        override suspend fun access(service: CloudService, token: String): CloudAccess {
            if (revoked) throw CloudRevokedException()
            return CloudAccess("access", "$token+refreshed")
        }
    }

    private class FakeStore : CloudAccountStore {
        val list = MutableStateFlow(emptyList<CloudAccount>())
        override fun accounts(): Flow<List<CloudAccount>> = list

        override suspend fun connect(service: CloudService, accountKey: String, name: String, newVolumeId: String): String {
            list.value = list.value.filter { it.volumeId != newVolumeId } + CloudAccount(newVolumeId, service, name, VolumeState.ONLINE)
            return newVolumeId
        }

        override suspend fun markInaccessible(volumeId: String) {
            list.value = list.value.map { if (it.volumeId == volumeId) it.copy(state = VolumeState.INACCESSIBLE) else it }
        }
    }

    private class FakeTokens : CloudTokenStore {
        val map = mutableMapOf<String, String>()
        override fun put(ref: String, secret: String) { map[ref] = secret }
        override fun read(ref: String) = map[ref]
        override fun delete(ref: String) { map.remove(ref) }
    }
}
