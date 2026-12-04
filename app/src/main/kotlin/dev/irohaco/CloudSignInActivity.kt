package dev.irohaco

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Where a cloud service's sign-in page sends the browser back (ADR-0035). It finishes the sign-in, then returns to
 * the settings page under the Custom Tab, which the settings page reports the result on.
 */
class CloudSignInActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val redirect = intent.dataString
        lifecycleScope.launch {
            if (redirect != null && savedInstanceState == null) (application as IrohacoApplication).container.cloudAccounts.finish(redirect)
            // Clears the Custom Tab above the app, which stays open otherwise.
            startActivity(Intent(this@CloudSignInActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }
}
