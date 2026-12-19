package dev.irohaco

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import dev.irohaco.core.contracts.CloudRevokedException
import dev.irohaco.infrastructure.cloud.OAuthCloudAuthenticator
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google ドライブ signs in through the Authorization API of Play services, with no page of its own (ADR-0035). */
internal object GoogleDriveAuthorization {
    fun available(context: Context) = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    /** Play services' answer: a token, or the consent screen to show first when [AuthorizationResult.hasResolution]. */
    suspend fun authorize(context: Context, account: String? = null, scope: String = DRIVE): AuthorizationResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(scope)))
            .apply { if (account != null) setAccount(Account(account, "com.google")) }
            .build()
        return Identity.getAuthorizationClient(context).authorize(request).await()
    }

    /** The token from the consent screen's result; null when the user turned it down. */
    fun tokenFrom(context: Context, resultCode: Int, data: Intent?): String? =
        if (resultCode != Activity.RESULT_OK) null else Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data).accessToken

    /** Fresh tokens without a screen; a grant the user took back would need the screen again, so it counts as revoked. */
    fun tokens(context: Context) = OAuthCloudAuthenticator.GoogleTokens { account ->
        val result = authorize(context, account)
        if (result.hasResolution()) throw CloudRevokedException()
        result.accessToken ?: throw IOException("No token from Play services")
    }

    const val DRIVE = "https://www.googleapis.com/auth/drive"

    /** Google フォト lets other apps read only the photos the user picks in its Picker (ADR-0035). */
    const val PHOTOS_PICKER = "https://www.googleapis.com/auth/photospicker.mediaitems.readonly"

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
    }
}
