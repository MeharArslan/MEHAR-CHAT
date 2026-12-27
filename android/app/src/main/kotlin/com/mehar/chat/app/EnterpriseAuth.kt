package com.mehar.chat.app

import android.content.Context
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * The "admin gate" for Mehar Enterprise. A separate (named) Firebase app on the mehar-enterprise project, so it does
 * not disturb the chat's existing phone login or the FCM push setup. The signed-in Google/email account decides the role:
 *   - admin  (ADMIN_EMAIL)  -> monitoring dashboard, backup controls, vault
 *   - anyone else           -> this phone becomes a monitored device (same method as before), no admin UI
 * Chat is open to everyone through its own account system; this is only the extra admin/monitoring layer.
 */
object EnterpriseAuth {
    const val ADMIN_EMAIL = "mehararslan094@gmail.com"

    // Public config from the mehar-enterprise google-services.json (not secret — it ships in the app).
    private const val API_KEY = "AIzaSyClxUQYeIBZq2iW0rEgZzovrzQj2a-L6do"
    private const val APP_ID = "1:78014784426:android:f6cca53235cf90e02c01d3"
    private const val PROJECT_ID = "mehar-enterprise"
    private const val SENDER_ID = "78014784426"
    private const val WEB_CLIENT_ID = "78014784426-7hujc65f9johoor1f0ctm7huhh1ajf87.apps.googleusercontent.com"

    private const val APP_NAME = "enterprise"

    private fun app(ctx: Context): FirebaseApp {
        return runCatching { FirebaseApp.getInstance(APP_NAME) }.getOrElse {
            val opts = FirebaseOptions.Builder()
                .setApiKey(API_KEY).setApplicationId(APP_ID)
                .setProjectId(PROJECT_ID).setGcmSenderId(SENDER_ID).build()
            FirebaseApp.initializeApp(ctx.applicationContext, opts, APP_NAME)
        }
    }

    fun auth(ctx: Context): FirebaseAuth = FirebaseAuth.getInstance(app(ctx))

    fun googleClient(ctx: Context): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(WEB_CLIENT_ID).requestEmail().build()
        return GoogleSignIn.getClient(ctx, gso)
    }

    enum class Role { ADMIN, DEVICE, NONE }
    fun roleFor(email: String?): Role = when {
        email == null -> Role.NONE
        email.equals(ADMIN_EMAIL, ignoreCase = true) -> Role.ADMIN
        else -> Role.DEVICE
    }

    /** The current signed-in Google/email account's email, or null. */
    fun currentEmail(ctx: Context): String? = auth(ctx).currentUser?.email?.lowercase()

    /** Sign in with a Google ID token (from GoogleSignIn), returns the email. */
    suspend fun signInWithGoogle(ctx: Context, idToken: String): String? {
        val cred = GoogleAuthProvider.getCredential(idToken, null)
        val res = auth(ctx).signInWithCredential(cred).await()
        return res.user?.email?.lowercase()
    }

    /** Email + password sign-in (creates the account if it does not exist). Returns the email. */
    suspend fun signInWithEmail(ctx: Context, email: String, password: String, create: Boolean): String? {
        val a = auth(ctx)
        val res = if (create) a.createUserWithEmailAndPassword(email, password).await()
                  else a.signInWithEmailAndPassword(email, password).await()
        return res.user?.email?.lowercase()
    }

    /** A fresh Firebase ID token for the admin/monitoring backends to verify. */
    suspend fun idToken(ctx: Context): String? = auth(ctx).currentUser?.getIdToken(false)?.await()?.token

    /** Blocking fresh ID token for background components that run off the main thread (e.g. the backup engine). */
    fun idTokenBlocking(ctx: Context): String? = try {
        val u = auth(ctx).currentUser ?: return null
        com.google.android.gms.tasks.Tasks.await(u.getIdToken(false))?.token
    } catch (_: Throwable) { null }

    fun signOut(ctx: Context) { runCatching { auth(ctx).signOut() }; runCatching { googleClient(ctx).signOut() } }
}
