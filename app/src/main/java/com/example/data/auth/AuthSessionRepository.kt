package com.example.data.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.core.firebase.FirebaseBootstrap
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Signals that the user dismissed the Google Sign-In prompt.
 * Callers treat this as a normal user cancellation rather than an error or Play Store warning.
 */
class AuthSignInCancelledException(
    message: String = "Sign-in cancelled."
) : Exception(message)

/**
 * Signals that optional cloud authentication is unavailable on this build or device.
 */
class AuthConfigurationException(
    message: String
) : Exception(message)

interface AuthSessionRepository {
    val sessionState: StateFlow<SessionState>
    val isCloudAvailable: Boolean
    suspend fun signInWithGoogle(activityContext: Context): Result<SessionState.Authenticated>
    suspend fun signOut(activityContext: Context): Result<Unit>
}

interface GoogleCredentialGateway {
    suspend fun requestGoogleIdToken(activityContext: Context, serverClientId: String): String
    suspend fun clearCredentials(activityContext: Context)
}

class AndroidCredentialManagerGateway : GoogleCredentialGateway {
    override suspend fun requestGoogleIdToken(
        activityContext: Context,
        serverClientId: String
    ): String {
        val resolvedContext = activityContext.findActivityOrSelf()
        val credentialManager = CredentialManager.create(resolvedContext)
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = serverClientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()
        val result = credentialManager.getCredential(resolvedContext, request)
        val credential = result.credential
        if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return GoogleIdTokenCredential.createFrom(credential.data).idToken
        }
        throw IllegalStateException("Unexpected credential type received: ${credential.type}")
    }

    override suspend fun clearCredentials(activityContext: Context) {
        val credentialManager = CredentialManager.create(activityContext)
        credentialManager.clearCredentialState(ClearCredentialStateRequest())
    }
}

class FirebaseAuthSessionRepository(
    context: Context,
    private val firebaseAuthProvider: () -> FirebaseAuth? = { FirebaseBootstrap.safeAuth() },
    private val webClientIdProvider: () -> String? = { FirebaseBootstrap.resolveWebClientId(context) },
    private val firebaseConfiguredProvider: () -> Boolean = { FirebaseBootstrap.isConfigured(context) },
    private val credentialGateway: GoogleCredentialGateway = AndroidCredentialManagerGateway(),
    private val onSessionCleared: () -> Unit = {}
) : AuthSessionRepository {

    private val appContext = context.applicationContext ?: context
    private val authInstance: FirebaseAuth? = runCatching { firebaseAuthProvider() }.getOrNull()

    private val _sessionState = MutableStateFlow(toSessionState(authInstance?.currentUser))
    override val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    override val isCloudAvailable: Boolean
        get() = runCatching {
            firebaseConfiguredProvider() &&
                firebaseAuthProvider() != null &&
                !webClientIdProvider().isNullOrBlank()
        }.getOrDefault(false)

    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        _sessionState.value = toSessionState(firebaseAuth.currentUser)
    }

    init {
        authInstance?.addAuthStateListener(authStateListener)
    }

    override suspend fun signInWithGoogle(activityContext: Context): Result<SessionState.Authenticated> {
        val auth = runCatching { firebaseAuthProvider() }.getOrNull()
        val clientId = runCatching { webClientIdProvider() }.getOrNull()
        if (auth == null || clientId.isNullOrBlank()) {
            return Result.failure(
                AuthConfigurationException(
                    "Cloud sign-in is unavailable in offline-only mode. All local scanners and PDF export continue working."
                )
            )
        }

        return try {
            val idToken = credentialGateway.requestGoogleIdToken(activityContext, clientId)
            val authCredential = GoogleAuthProvider.getCredential(idToken, null)
            val authResult = auth.signInWithCredential(authCredential).await()
            val user = authResult.user ?: auth.currentUser
                ?: return Result.failure(IllegalStateException("Google sign-in completed without a user profile."))
            val authenticated = SessionState.Authenticated(
                uid = user.uid,
                email = user.email,
                displayName = user.displayName
            )
            _sessionState.value = authenticated
            Result.success(authenticated)
        } catch (e: GetCredentialCancellationException) {
            Result.failure(AuthSignInCancelledException("Sign-in cancelled."))
        } catch (e: NoCredentialException) {
            Result.failure(
                IllegalStateException(
                    "No Google account is available on this device. Add an account in system Settings or continue in Local Guest mode."
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Google sign-in failed: ${e.message}") }
            Result.failure(e)
        }
    }

    override suspend fun signOut(activityContext: Context): Result<Unit> = withContext(NonCancellable) {
        try {
            runCatching { credentialGateway.clearCredentials(activityContext) }
            runCatching { (authInstance ?: firebaseAuthProvider())?.signOut() }
            _sessionState.value = SessionState.LocalGuest
            runCatching { onSessionCleared() }
            Result.success(Unit)
        } catch (e: Exception) {
            _sessionState.value = SessionState.LocalGuest
            runCatching { onSessionCleared() }
            Result.failure(e)
        }
    }

    fun release() {
        authInstance?.removeAuthStateListener(authStateListener)
    }

    private fun toSessionState(user: FirebaseUser?): SessionState {
        return if (user == null || user.uid.isBlank()) {
            SessionState.LocalGuest
        } else {
            SessionState.Authenticated(
                uid = user.uid,
                email = user.email,
                displayName = user.displayName
            )
        }
    }

    private companion object {
        const val TAG = "AuthSessionRepo"
    }
}

private tailrec fun Context.findActivityOrSelf(): Context = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrSelf()
    else -> this
}
