package dev.irohaco.core.application

import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudAccount
import dev.irohaco.core.contracts.CloudAccountStore
import dev.irohaco.core.contracts.CloudAuthenticator
import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.core.contracts.CloudService
import dev.irohaco.core.contracts.CloudTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** How the last sign-in ended, for the settings page to say. */
enum class CloudSignIn { CONNECTED, CANCELLED, FAILED }

/**
 * Connects and disconnects cloud accounts with OAuth 2.0 and PKCE (ADR-0035). Connecting an account is the user's
 * permission to talk to that service; only tokens, list and read requests, the changes the user asks for and files
 * with metadata written back are sent to it.
 */
class CloudAccounts(
    private val store: CloudAccountStore,
    private val auth: CloudAuthenticator,
    private val tokens: CloudTokenStore,
    private val newId: () -> String,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Pending(val service: CloudService, val state: String, val verifier: String)

    // shortcut: kept in memory only, so a sign-in the system ends the app during has to be started again; keep it in saved state if that turns out common.
    @Volatile private var pending: Pending? = null

    private val signIn = MutableStateFlow<CloudSignIn?>(null)

    /** The result of the last sign-in until [dismissSignIn]. */
    val lastSignIn: StateFlow<CloudSignIn?> = signIn

    val services: Set<CloudService> get() = auth.services

    fun accounts(): Flow<List<CloudAccount>> = store.accounts()

    /** The sign-in page to open for [service]; only the last one started can finish. */
    fun begin(service: CloudService): String {
        val verifier = randomToken()
        val state = randomToken()
        pending = Pending(service, state, verifier)
        return auth.authorizationUrl(service, state, challengeOf(verifier))
    }

    /** Finishes a sign-in from the URI the service sent the browser back to. */
    suspend fun finish(redirect: String): CloudSignIn {
        val params = redirectParams(redirect)
        val started = pending
        // A redirect this app did not ask for, or a second delivery of one, connects nothing.
        if (started == null || params["state"] != started.state) return CloudSignIn.FAILED.also { signIn.value = it }
        pending = null
        return when {
            params["error"] == "access_denied" -> CloudSignIn.CANCELLED.also { signIn.value = it }
            params.containsKey("error") -> CloudSignIn.FAILED.also { signIn.value = it }
            else -> connect(started.service, params, started.verifier)
        }
    }

    /**
     * Finishes a sign-in done on the system's own screen instead of a page (Google ドライブ, ADR-0035), from the
     * access token it gives; [accessToken] gives null when the user turned it down, and throws when it failed.
     */
    suspend fun finishWithToken(service: CloudService, accessToken: suspend () -> String?): CloudSignIn {
        val token = runCatching { accessToken() }.getOrElse { return CloudSignIn.FAILED.also { signIn.value = it } }
        return if (token == null) CloudSignIn.CANCELLED.also { signIn.value = it } else connect(service, mapOf("access_token" to token), "")
    }

    private suspend fun connect(service: CloudService, params: Map<String, String>, verifier: String): CloudSignIn {
        val result = runCatching {
            val grant = auth.finish(service, params, verifier)
            val volumeId = store.connect(service, grant.accountKey, grant.name, newId())
            tokens.put(volumeId, grant.token)
        }.fold({ CloudSignIn.CONNECTED }, { CloudSignIn.FAILED })
        signIn.value = result
        return result
    }

    fun dismissSignIn() {
        signIn.value = null
    }

    /** Forgets the tokens; the account's photos and notes stay, marked INACCESSIBLE (ADR-0035). */
    suspend fun disconnect(volumeId: String) {
        store.markInaccessible(volumeId)
        tokens.delete(volumeId)
    }

    /**
     * An access token for [account]'s requests. Tokens the service no longer accepts make the account INACCESSIBLE,
     * which the settings page shows with a way to connect again, and throw [CloudRevokedException].
     */
    suspend fun access(account: CloudAccount): CloudAccess {
        val token = tokens.read(account.volumeId) ?: run {
            store.markInaccessible(account.volumeId)
            throw CloudRevokedException()
        }
        val access = try {
            auth.access(account.service, token)
        } catch (e: CloudRevokedException) {
            disconnect(account.volumeId)
            throw e
        }
        if (access.token != token) tokens.put(account.volumeId, access.token)
        return access
    }

    private fun randomToken(): String = ByteArray(32).also(random::nextBytes).let(B64::encodeToString)

    private companion object {
        val B64: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

        fun challengeOf(verifier: String): String = B64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
}

/** The parameters of a redirect, from its query and its fragment (pCloud's token comes in the fragment). */
internal fun redirectParams(redirect: String): Map<String, String> {
    val uri = runCatching { URI(redirect) }.getOrNull() ?: return emptyMap()
    return listOfNotNull(uri.rawQuery, uri.rawFragment)
        .flatMap { it.split('&') }
        .filter { '=' in it }
        .associate { pair -> pair.substringBefore('=').decode() to pair.substringAfter('=').decode() }
}

private fun String.decode() = URLDecoder.decode(this, Charsets.UTF_8)
