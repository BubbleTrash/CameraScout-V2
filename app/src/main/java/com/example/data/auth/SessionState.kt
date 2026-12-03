package com.example.data.auth

/**
 * Offline-first session state for CameraScout.
 *
 * The application launches directly into [LocalGuest] without mandatory sign-in or Firebase
 * configuration, and upgrades seamlessly to [Authenticated] when the user chooses to sign in
 * with Google for cloud backup & Gemini Vision features.
 */
sealed interface SessionState {
    data object LocalGuest : SessionState

    data class Authenticated(
        val uid: String,
        val email: String?,
        val displayName: String?
    ) : SessionState

    companion object {
        const val LOCAL_GUEST_OWNER_ID: String = "local_guest"
    }
}

val SessionState.ownerUserId: String
    get() = when (this) {
        SessionState.LocalGuest -> SessionState.LOCAL_GUEST_OWNER_ID
        is SessionState.Authenticated -> uid
    }
