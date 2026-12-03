package com.example.data.auth

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseAuthSessionRepositoryTest {

    private class FakeCredentialGateway(
        var tokenResult: () -> String = { "fake-id-token" }
    ) : GoogleCredentialGateway {
        var clearCalls: Int = 0
        override suspend fun requestGoogleIdToken(activityContext: Context, serverClientId: String): String =
            tokenResult()

        override suspend fun clearCredentials(activityContext: Context) {
            clearCalls++
        }
    }

    @Test
    fun startsInLocalGuestWithoutFirebaseConfigurationAndReportsCloudUnavailable() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = FirebaseAuthSessionRepository(
            context = context,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false }
        )

        assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        assertEquals("local_guest", repo.sessionState.value.ownerUserId)
        assertFalse(repo.isCloudAvailable)

        val signInRes = repo.signInWithGoogle(context)
        assertTrue(signInRes.isFailure)
        assertTrue(signInRes.exceptionOrNull() is AuthConfigurationException)
        repo.release()
    }

    @Test
    fun cancellationExceptionDoesNotEmitFalsePlayStorePublishingError() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway(
            tokenResult = { throw GetCredentialCancellationException("User pressed back") }
        )
        // Use a real dummy FirebaseAuth? No: we can verify clean cancellation handling when auth is absent
        // OR pass a mock/stub via FirebaseApp initialization. Let's test via FirebaseApp in Robolectric!
        val options = com.google.firebase.FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:authrepotest")
            .setProjectId("camerascout-auth-test")
            .setApiKey("fake-api-key")
            .build()
        val app = com.google.firebase.FirebaseApp.getApps(context).firstOrNull()
            ?: com.google.firebase.FirebaseApp.initializeApp(context, options)
        val auth = com.google.firebase.auth.FirebaseAuth.getInstance(app)

        try {
            val repo = FirebaseAuthSessionRepository(
                context = context,
                firebaseAuthProvider = { auth },
                webClientIdProvider = { "test-web-client-id.apps.googleusercontent.com" },
                firebaseConfiguredProvider = { true },
                credentialGateway = gateway
            )
            assertTrue(repo.isCloudAvailable)

            val res = repo.signInWithGoogle(context)
            assertTrue(res.isFailure)
            val err = res.exceptionOrNull()
            assertTrue("Expected AuthSignInCancelledException, got $err", err is AuthSignInCancelledException)
            assertFalse(
                "Must never surface bogus Google Play publishing error on user cancel",
                err?.message.orEmpty().contains("Google Play", ignoreCase = true)
            )

            // Also verify NoCredentialException produces helpful local-guest-friendly guidance
            gateway.tokenResult = { throw NoCredentialException("No credentials") }
            val noCredRes = repo.signInWithGoogle(context)
            assertTrue(noCredRes.isFailure)
            assertTrue(noCredRes.exceptionOrNull()?.message.orEmpty().contains("Local Guest", ignoreCase = true))

            repo.release()
        } finally {
            runCatching { app.delete() }
        }
    }

    @Test
    fun signOutClearsCredentialsTransitionsToLocalGuestAndInvokesSessionCleanup() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway()
        var clearedCount = 0
        val repo = FirebaseAuthSessionRepository(
            context = context,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false },
            credentialGateway = gateway,
            onSessionCleared = { clearedCount++ }
        )

        val result = repo.signOut(context)
        assertTrue(result.isSuccess)
        assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        assertEquals(1, gateway.clearCalls)
        assertEquals(1, clearedCount)
        repo.release()
    }
}
