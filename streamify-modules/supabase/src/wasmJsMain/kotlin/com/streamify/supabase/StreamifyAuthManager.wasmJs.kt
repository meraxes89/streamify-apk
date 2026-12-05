package com.streamify.supabase

import kotlinx.browser.sessionStorage
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

actual object StreamifyAuthManager {
    private val _authState = MutableStateFlow<AuthState>(AuthState.Unauthenticated)
    actual val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val backgroundScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val flowCoordinator = OAuthFlowCoordinator(scope = backgroundScope)
    actual val isAuthenticating: StateFlow<Boolean> = flowCoordinator.isAuthenticating
    actual val authError: StateFlow<String?> = flowCoordinator.authError

    actual fun submitAuthCallback(callbackUri: String, context: Any?) {
        flowCoordinator.submitCallback { handleAuthCallback(callbackUri, context) }
    }

    actual fun clearAuthError() = flowCoordinator.clearError()

    private val initMutex = Mutex()
    private var initialized = false

    actual fun init(context: Any?) {
        PlatformTokenStore.init(context)
        val href = runCatching { window.location.href }.getOrNull().orEmpty()
        val callbackData = AuthCallbackParser.parse(href)
        if (callbackData.isSuccess || callbackData.isError) {
            _authState.value = AuthState.Loading
            backgroundScope.launch {
                val result = handleAuthCallback(href, context)
                runCatching {
                    val cleanUrl = "${window.location.origin}${window.location.pathname}"
                    window.history.replaceState(null, "", cleanUrl)
                }
                if (result.isFailure) {
                    _authState.value = AuthState.Unauthenticated
                }
            }
            initialized = true
            return
        }

        val restored = SupabaseClient.restorePersistedSession()
        if (restored != null) {
            _authState.value = AuthState.Authenticated(restored.user)
            val refreshToken = restored.refreshToken
            if (!refreshToken.isNullOrBlank()) {
                backgroundScope.launch {
                    SupabaseClient.refreshSession(refreshToken)
                }
            }
        } else if (SupabaseClient.hasValidUserSession()) {
            val user = SupabaseClient.currentUser.value
            _authState.value = if (user != null) AuthState.Authenticated(user) else AuthState.Unauthenticated
        } else {
            _authState.value = AuthState.Unauthenticated
        }
        initialized = true
    }

    actual suspend fun initAsync(context: Any?) {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return@withLock
            init(context)
        }
    }

    actual suspend fun signInWithGoogle(context: Any?): Result<UserProfile> {
        return try {
            val session = OAuthPkceSession.createSession()

            val origin = window.location.origin
            val pathname = window.location.pathname
            val redirectUri = "$origin$pathname"

            sessionStorage.setItem("pkce_code_verifier", session.verifier)
            sessionStorage.setItem("pkce_state", session.state)
            sessionStorage.setItem("pkce_timestamp", session.timestampMs.toString())
            sessionStorage.setItem("pkce_redirect_uri", redirectUri)

            val authUrl = OAuthPkceSession.buildAuthorizeUrl(redirectUri, session)

            window.location.href = authUrl
            Result.failure(Exception("Redirecting to Google Sign-In..."))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    actual suspend fun handleAuthCallback(callbackUri: String, context: Any?): Result<UserProfile> {
        return try {
            val data = AuthCallbackParser.parse(callbackUri)
            if (data.isError) {
                return Result.failure(Exception("Authentication error: ${data.errorDescription ?: data.error}"))
            }

            val code = data.code
            if (!code.isNullOrBlank()) {
                val verifier = sessionStorage.getItem("pkce_code_verifier")
                    ?: return Result.failure(Exception("No pending PKCE code verifier in web session"))

                val expectedState = sessionStorage.getItem("pkce_state")
                val timestamp = sessionStorage.getItem("pkce_timestamp")?.toLongOrNull() ?: 0L
                val redirectUri = sessionStorage.getItem("pkce_redirect_uri")
                    ?: "${window.location.origin}${window.location.pathname}"

                sessionStorage.removeItem("pkce_code_verifier")
                sessionStorage.removeItem("pkce_state")
                sessionStorage.removeItem("pkce_timestamp")
                sessionStorage.removeItem("pkce_redirect_uri")

                val validation = OAuthPkceSession.validateCallback(
                    callbackData = data,
                    storedState = expectedState,
                    storedVerifier = verifier,
                    storedTimestampMs = timestamp
                )

                if (validation.isFailure) {
                    return Result.failure(validation.exceptionOrNull() ?: IllegalStateException("Validation failed"))
                }

                val verifiedVerifier = validation.getOrThrow()
                val result = SupabaseClient.exchangeCodeForSession(code, verifiedVerifier, redirectUri)
                result.onSuccess { profile ->
                    _authState.value = AuthState.Authenticated(profile)
                }
                return result
            }

            if (!data.accessToken.isNullOrBlank()) {
                return Result.failure(IllegalStateException("Implicit access_token flow is disabled; PKCE code required"))
            }

            Result.failure(Exception("No authorization code or access token in callback URL"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    actual fun signInAsDefaultUser(context: Any?): Result<UserProfile> {
        return Result.failure(IllegalStateException("Default user sign-in is disabled; authenticate with OAuth or signInAsGuest"))
    }

    actual fun signInAsGuest(context: Any?): Result<UserProfile> {
        val guest = UserProfile(
            id = "guest_wasm",
            email = "guest@streamify.app",
            displayName = "Guest User (Web)",
            avatarUrl = "",
            isAdmin = false,
        )
        PlatformTokenStore.clear()
        SupabaseClient.setSession(null, guest)
        _authState.value = AuthState.Authenticated(guest)
        return Result.success(guest)
    }

    actual fun signOut(context: Any?) {
        val tokenToRevoke = SupabaseClient.accessToken.value
        _authState.value = AuthState.Unauthenticated
        SupabaseClient.clearSession()
        backgroundScope.launch {
            SupabaseClient.signOutRemote(tokenToRevoke)
        }
    }
}
