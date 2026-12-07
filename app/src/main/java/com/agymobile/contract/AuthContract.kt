package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * Strictly compliant authentication modes supported by `agy-mobile`.
 *
 * Extracting, reading, hardcoding, or proxying private third-party OAuth/CSRF tokens is
 * explicitly prohibited. Credentials come solely from official `agy acp --login` PKCE flow
 * or a user-provided Gemini API key.
 */
enum class AuthMethod {
    /** Official `agy acp --login` PKCE browser sign-in with authorization code callback. */
    OAUTH_PKCE,

    /** User-supplied `GEMINI_API_KEY` encrypted via Android Keystore. */
    GEMINI_API_KEY,
}

sealed interface AuthState {
    data object Unauthenticated : AuthState

    data class AwaitingBrowserCallback(
        val authUrl: String,
        val instructions: String,
        val startedAtEpochMs: Long,
    ) : AuthState

    data object VerifyingCode : AuthState

    data class Authenticated(
        val method: AuthMethod,
        val accountHint: String?,
        val authenticatedAtEpochMs: Long,
    ) : AuthState

    data class Error(
        val message: String,
        val recoverable: Boolean = true,
    ) : AuthState
}

/**
 * Manages compliant authentication via official `agy acp --login` or Android Keystore API keys.
 */
interface AuthManager {
    val authState: StateFlow<AuthState>

    /** Inspects cached official `agy` auth state in app-private HOME or Keystore API key presence. */
    suspend fun refreshStatus(): AuthState

    /** Launches `libagy.so acp --login`, extracts the PKCE OAuth URL, and awaits callback code. */
    suspend fun startPkceLogin(): Result<String>

    /** Feeds the pasted authorization code or redirect URI back into the active `acp --login` process. */
    suspend fun submitPkceAuthorizationCode(codeOrRedirectUri: String): Result<AuthState>

    suspend fun cancelPkceLogin()

    /**
     * Encrypts and stores a user-provided API key in Android Keystore.
     * Implementations should clear the supplied [apiKey] array after encrypting.
     */
    suspend fun saveApiKey(apiKey: CharArray): Result<AuthState>

    suspend fun clearCredentials(): Result<Unit>

    /**
     * Resolves non-persisted launch environment variables (e.g., `GEMINI_API_KEY` when active)
     * for passing into `AgyProcessConfig.envOverrides`.
     */
    suspend fun resolveLaunchEnv(): Map<String, String>
}
