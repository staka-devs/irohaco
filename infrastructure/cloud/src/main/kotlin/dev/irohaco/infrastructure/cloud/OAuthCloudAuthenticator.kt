package dev.irohaco.infrastructure.cloud

import dev.irohaco.core.contracts.CloudAccess
import dev.irohaco.core.contracts.CloudAuthenticator
import dev.irohaco.core.contracts.CloudGrant
import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.core.contracts.CloudService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * Signs in to each service with the authorization code and PKCE, through the browser and back to the app's scheme
 * (ADR-0035). pCloud has no PKCE and needs a client secret for its code, so it uses its token flow, whose token
 * does not run out. A service whose client ID is blank in this build is left out.
 *
 * The stored token is JSON: `access`, `refresh`, `expires` (epoch ms, 0 for never) and, for pCloud, `host`.
 */
class OAuthCloudAuthenticator(
    clientIds: Map<CloudService, String>,
    private val http: CloudHttp = UrlConnectionHttp,
    private val now: () -> Long = System::currentTimeMillis,
) : CloudAuthenticator {
    private val clientIds = clientIds.filterValues { it.isNotBlank() }

    override val services: Set<CloudService> = this.clientIds.keys

    override fun authorizationUrl(service: CloudService, state: String, codeChallenge: String): String {
        val params = when (service) {
            CloudService.PCLOUD -> mapOf("response_type" to "token")
            else -> mapOf(
                "response_type" to "code",
                "code_challenge" to codeChallenge,
                "code_challenge_method" to "S256",
                "scope" to SCOPES.getValue(service),
            ) + EXTRA_AUTH_PARAMS[service].orEmpty()
        }
        return AUTH_URLS.getValue(service) + "?" + form(params + mapOf("client_id" to clientId(service), "redirect_uri" to redirectUri(service), "state" to state))
    }

    override suspend fun finish(service: CloudService, redirect: Map<String, String>, codeVerifier: String): CloudGrant = withContext(Dispatchers.IO) {
        if (service == CloudService.PCLOUD) return@withContext finishPcloud(redirect)
        val code = redirect["code"] ?: throw IOException("No code in the redirect")
        val response = tokenRequest(
            service,
            mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to codeVerifier, "redirect_uri" to redirectUri(service)),
        )
        val access = response.getString("access_token")
        val token = tokenJson(access, response.optString("refresh_token"), response)
        val (key, name) = account(service, access, response)
        CloudGrant(key, name, token.toString())
    }

    override suspend fun access(service: CloudService, token: String): CloudAccess = withContext(Dispatchers.IO) {
        val stored = JSONObject(token)
        val expires = stored.optLong("expires")
        val host = stored.optString("host").ifEmpty { null }
        if (expires == 0L || now() < expires - EARLY_MS) return@withContext CloudAccess(stored.getString("access"), token, host)
        val refresh = stored.optString("refresh").ifEmpty { throw CloudRevokedException() }
        val response = tokenRequest(service, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh))
        val access = response.getString("access_token")
        // Microsoft hands out a new refresh token with each refresh; the others keep the first one.
        val updated = tokenJson(access, response.optString("refresh_token").ifEmpty { refresh }, response)
        CloudAccess(access, updated.toString(), host)
    }

    private fun finishPcloud(redirect: Map<String, String>): CloudGrant {
        val access = redirect["access_token"] ?: throw IOException("No token in the redirect")
        // The token is sent only to pCloud's own API hosts, whatever the redirect says.
        val host = redirect["hostname"]?.takeIf { it in PCLOUD_HOSTS } ?: throw IOException("Unknown pCloud host")
        val info = http.request("GET", "https://$host/userinfo?" + form(mapOf("access_token" to access)), emptyMap(), null).json()
        if (info.optInt("result", -1) != 0) throw IOException("pCloud refused the token: ${info.optInt("result")}")
        val token = JSONObject().put("access", access).put("expires", 0L).put("host", host)
        return CloudGrant(info.get("userid").toString(), info.optString("email"), token.toString())
    }

    private fun tokenRequest(service: CloudService, params: Map<String, String>): JSONObject {
        val body = params + mapOf("client_id" to clientId(service)) + (if (service == CloudService.ONEDRIVE) mapOf("scope" to SCOPES.getValue(service)) else emptyMap())
        val response = http.request("POST", TOKEN_URLS.getValue(service), emptyMap(), body)
        if (response.status in 200..299) return JSONObject(response.body)
        val error = runCatching { JSONObject(response.body).optString("error") }.getOrDefault("")
        // invalid_grant is how every one of these services says the refresh token was revoked or has run out.
        if (error == "invalid_grant") throw CloudRevokedException()
        throw IOException("Token request failed: ${response.status} $error")
    }

    private fun tokenJson(access: String, refresh: String, response: JSONObject): JSONObject {
        val expiresIn = response.optLong("expires_in")
        return JSONObject().put("access", access).put("refresh", refresh).put("expires", if (expiresIn > 0) now() + expiresIn * 1000 else 0L)
    }

    /** The account's id in the service, which tells a reconnected account from a new one, and the name to show. */
    private fun account(service: CloudService, access: String, response: JSONObject): Pair<String, String> {
        val bearer = mapOf("Authorization" to "Bearer $access")
        return when (service) {
            CloudService.GOOGLE_DRIVE -> {
                val user = http.request("GET", "https://www.googleapis.com/drive/v3/about?fields=user(emailAddress,permissionId)", bearer, null).json()
                    .getJSONObject("user")
                user.getString("permissionId") to user.optString("emailAddress")
            }
            CloudService.DROPBOX -> {
                val account = http.request("POST", "https://api.dropboxapi.com/2/users/get_current_account", bearer, null).json()
                account.getString("account_id") to account.optString("email")
            }
            CloudService.ONEDRIVE -> {
                val drive = http.request("GET", "https://graph.microsoft.com/v1.0/me/drive", bearer, null).json()
                drive.getString("id") to drive.optJSONObject("owner")?.optJSONObject("user")?.optString("displayName").orEmpty()
            }
            CloudService.PCLOUD -> error("pCloud signs in with its token flow")
        }
    }

    private fun clientId(service: CloudService) = clientIds[service] ?: throw IOException("No client ID for $service in this build")

    private fun CloudHttp.Response.json(): JSONObject {
        if (status !in 200..299) throw IOException("Request failed: $status")
        return JSONObject(body)
    }

    companion object {
        /** Google takes only the package name as the scheme of an Android client; the others take this form too. */
        fun redirectUri(service: CloudService) = if (service == CloudService.GOOGLE_DRIVE) "dev.irohaco:/oauth2redirect" else "dev.irohaco://oauth2redirect"

        private const val EARLY_MS = 60_000L
        private val PCLOUD_HOSTS = setOf("api.pcloud.com", "eapi.pcloud.com")

        private val AUTH_URLS = mapOf(
            CloudService.PCLOUD to "https://my.pcloud.com/oauth2/authorize",
            CloudService.GOOGLE_DRIVE to "https://accounts.google.com/o/oauth2/v2/auth",
            CloudService.DROPBOX to "https://www.dropbox.com/oauth2/authorize",
            CloudService.ONEDRIVE to "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        )
        private val TOKEN_URLS = mapOf(
            CloudService.GOOGLE_DRIVE to "https://oauth2.googleapis.com/token",
            CloudService.DROPBOX to "https://api.dropboxapi.com/oauth2/token",
            CloudService.ONEDRIVE to "https://login.microsoftonline.com/common/oauth2/v2.0/token",
        )
        private val SCOPES = mapOf(
            CloudService.GOOGLE_DRIVE to "https://www.googleapis.com/auth/drive.readonly",
            CloudService.DROPBOX to "account_info.read files.metadata.read files.content.read",
            CloudService.ONEDRIVE to "Files.Read offline_access",
        )
        private val EXTRA_AUTH_PARAMS = mapOf(
            CloudService.DROPBOX to mapOf("token_access_type" to "offline"),
            CloudService.ONEDRIVE to mapOf("response_mode" to "query"),
        )

        internal fun form(params: Map<String, String>) =
            params.entries.joinToString("&") { (k, v) -> URLEncoder.encode(k, Charsets.UTF_8) + "=" + URLEncoder.encode(v, Charsets.UTF_8) }
    }
}
