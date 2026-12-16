package com.infinitycode.auth

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.infinitycode.BuildConfig
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why a sign-in attempt failed; the UI turns each kind into a plain explanation + Retry. */
enum class AuthError {
    NO_GOOGLE_ACCOUNT,
    CANCELLED,
    NO_NETWORK,
    PLAY_SERVICES_UNAVAILABLE,
    PROVIDER_NOT_ENABLED,
    SESSION_EXPIRED,
    UNKNOWN,
}

sealed interface AuthUiState {
    data object Initializing : AuthUiState
    data object SigningIn : AuthUiState
    data class SignedOut(val error: AuthError? = null, val detail: String? = null) : AuthUiState
    data class SignedIn(val uid: String, val email: String?) : AuthUiState
}

/**
 * Mandatory Google sign-in via Android Credential Manager + Firebase Authentication
 * (the current recommended flow; the legacy Google Sign-In SDK is deprecated).
 *
 * Session rule: no Firebase user at launch -> the blocking sign-in screen. A cached user
 * whose token cannot refresh while online -> signed out to sign-in. Offline with a cached
 * user -> the app remains fully usable (Firebase refreshes silently when back online).
 */
object AuthManager {

    private val _state = MutableStateFlow<AuthUiState>(AuthUiState.Initializing)
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var initialResolutionDone = false
    @Volatile private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        // FirebaseApp auto-initializes from google-services resources on device; under
        // Robolectric/unit tests it may not, so initialize explicitly and never crash app start.
        runCatching {
            if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
                com.google.firebase.FirebaseApp.initializeApp(context)
            }
        }
        runCatching {
            FirebaseAuth.getInstance().addAuthStateListener { auth ->
                if (!initialResolutionDone) return@addAuthStateListener
                val user = auth.currentUser
                _state.value = if (user == null) {
                    AuthUiState.SignedOut()
                } else {
                    AuthUiState.SignedIn(uid = user.uid, email = user.email)
                }
            }
        }
    }

    private fun firebaseAuthOrNull(): FirebaseAuth? {
        val context = appContext ?: return null
        runCatching {
            if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
                com.google.firebase.FirebaseApp.initializeApp(context)
            }
        }
        return runCatching { FirebaseAuth.getInstance() }.getOrNull()
    }

    fun currentUid(): String? =
        (_state.value as? AuthUiState.SignedIn)?.uid
            ?: firebaseAuthOrNull()?.currentUser?.uid

    suspend fun resolveInitialSession() {
        val auth = firebaseAuthOrNull()
        if (auth == null) {
            _state.value = AuthUiState.SignedOut(AuthError.PROVIDER_NOT_ENABLED)
            initialResolutionDone = true
            return
        }
        val user = auth.currentUser
        if (user == null) {
            _state.value = AuthUiState.SignedOut()
            initialResolutionDone = true
            return
        }
        val tokenOk = runCatching { user.getIdToken(false).awaitTask() }.isSuccess
        if (shouldForceSignIn(hasUser = true, tokenFetchSucceeded = tokenOk, isOnline = isOnline())) {
            runCatching { auth.signOut() }
            _state.value = AuthUiState.SignedOut(AuthError.SESSION_EXPIRED)
        } else {
            _state.value = AuthUiState.SignedIn(uid = user.uid, email = user.email)
        }
        initialResolutionDone = true
    }

    /**
     * Runs the Credential Manager Google account picker and exchanges the ID token with
     * Firebase. Returns null on success or the failure kind to display (never throws).
     */
    suspend fun signInWithGoogle(activity: Activity): AuthError? {
        _state.value = AuthUiState.SigningIn
        val context = appContext ?: activity.applicationContext
        return try {
            val credentialManager = CredentialManager.create(activity)
            // Resolved at build time from google-services.json (empty until Google sign-in
            // is enabled in the Firebase console and the JSON is refreshed).
            val serverClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
            if (serverClientId.isBlank()) {
                return fail(AuthError.PROVIDER_NOT_ENABLED)
            }
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(serverClientId)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val result = credentialManager.getCredential(activity, request)
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                val firebaseCredential =
                    GoogleAuthProvider.getCredential(googleCredential.idToken, null)
                FirebaseAuth.getInstance().signInWithCredential(firebaseCredential).awaitTask()
                val user = FirebaseAuth.getInstance().currentUser
                _state.value = AuthUiState.SignedIn(
                    uid = user?.uid.orEmpty(),
                    email = user?.email,
                )
                null
            } else {
                fail(AuthError.UNKNOWN)
            }
        } catch (e: GetCredentialCancellationException) {
            fail(AuthError.CANCELLED, e)
        } catch (e: NoCredentialException) {
            fail(AuthError.NO_GOOGLE_ACCOUNT, e)
        } catch (e: GetCredentialException) {
            // Provider-unavailable (Play Services missing/outdated) has no stable public
            // type across Credential Manager versions; classify by simple name.
            fail(
                when {
                    e.javaClass.simpleName.contains("ProviderUnavailable") ->
                        AuthError.PLAY_SERVICES_UNAVAILABLE
                    hasIoCause(e) -> AuthError.NO_NETWORK
                    else -> AuthError.UNKNOWN
                },
                e,
            )
        } catch (e: FirebaseAuthException) {
            fail(mapFirebaseError(e), e)
        } catch (e: IOException) {
            fail(AuthError.NO_NETWORK, e)
        } catch (t: Throwable) {
            fail(if (hasIoCause(t)) AuthError.NO_NETWORK else AuthError.UNKNOWN, t)
        }
    }

    suspend fun signOut() {
        runCatching { FirebaseAuth.getInstance().signOut() }
        val context = appContext
        if (context != null) {
            runCatching {
                CredentialManager.create(context)
                    .clearCredentialState(ClearCredentialStateRequest())
            }
        }
        _state.value = AuthUiState.SignedOut()
    }

    private fun fail(error: AuthError, cause: Throwable? = null): AuthError {
        // Keep the raw GMS/Firebase detail visible in the error card: it distinguishes
        // "no device Google account" from "SHA-1 not registered" style failures that
        // otherwise all collapse into the same friendly message.
        val detail = cause?.let { "${it.javaClass.simpleName}: ${it.message ?: ""}".take(400) }
        if (cause != null) {
            android.util.Log.w("AuthManager", "Google sign-in failed: $error", cause)
        }
        _state.value = AuthUiState.SignedOut(error, detail)
        return error
    }

    private fun mapFirebaseError(error: FirebaseAuthException): AuthError = when (error.errorCode) {
        "ERROR_OPERATION_NOT_ALLOWED" -> AuthError.PROVIDER_NOT_ENABLED
        "ERROR_NETWORK_REQUEST_FAILED", "ERROR_TOO_MANY_REQUESTS" -> AuthError.NO_NETWORK
        else -> if (hasIoCause(error)) AuthError.NO_NETWORK else AuthError.UNKNOWN
    }

    private fun hasIoCause(t: Throwable?): Boolean {
        var cursor = t
        while (cursor != null) {
            if (cursor is IOException) return true
            cursor = cursor.cause
        }
        return false
    }

    private fun isOnline(): Boolean {
        val context = appContext ?: return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
