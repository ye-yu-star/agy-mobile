package com.agymobile.runtime

import com.agymobile.contract.AgyBinaryLocator
import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.WorkspaceSandbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets

class AgyAuthException(
    message: String,
    val recoverable: Boolean = true,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Pure JVM parser for `agy acp --login` PKCE output, redirect callbacks, and `Logged in as <email>.`.
 */
object OAuthOutputParser {
    private val ANSI_ESCAPE_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
    private val GOOGLE_OAUTH_URL_REGEX =
        Regex("""https://accounts\.google\.com/o/oauth2/(?:v2/)?auth\?[^\s"'<>]+""")
    private val LOGGED_IN_REGEX =
        Regex("""logged\s+in\s+as\s+([^\s"'<>]+?)(?:\.(?=\s|$)|(?=\s|$))""", RegexOption.IGNORE_CASE)

    fun stripAnsi(input: String): String = ANSI_ESCAPE_REGEX.replace(input, "")

    fun extractOAuthUrl(line: String): String? {
        val cleaned = stripAnsi(line)
        val match = GOOGLE_OAUTH_URL_REGEX.find(cleaned) ?: return null
        var candidate = match.value.trimEnd('.', ',', ';', ']', '>', '"', '\'')
        while (candidate.endsWith(')') && candidate.count { it == '(' } < candidate.count { it == ')' }) {
            candidate = candidate.dropLast(1)
        }
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals("accounts.google.com", ignoreCase = true)) return null
        if (uri.rawQuery.isNullOrBlank()) return null
        return candidate
    }

    fun extractLoggedInEmail(line: String): String? {
        val cleaned = stripAnsi(line).trim()
        val match = LOGGED_IN_REGEX.find(cleaned) ?: return null
        val account = match.groupValues[1].trim().trimEnd('.')
        return account.takeIf { it.isNotEmpty() }
    }

    fun extractAuthorizationCode(codeOrRedirectUri: String): Result<String> {
        val trimmed = codeOrRedirectUri.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Authorization code or redirect URI must not be empty."))
        }
        if (trimmed.contains('\n') || trimmed.contains('\r')) {
            return Result.failure(IllegalArgumentException("Authorization input must not contain line breaks."))
        }

        val looksLikeRedirectOrQuery =
            trimmed.contains("://") ||
                trimmed.startsWith("?") ||
                trimmed.contains("code=") ||
                trimmed.contains("error=")

        if (!looksLikeRedirectOrQuery) {
            return Result.success(trimmed)
        }

        val rawQuery = extractRawQuery(trimmed)
            ?: return Result.failure(IllegalArgumentException("Redirect URI does not contain query parameters."))
        val params = parseQueryParams(rawQuery)

        val error = params["error"]?.trim()
        if (!error.isNullOrEmpty()) {
            val desc = params["error_description"]?.trim()?.takeIf { it.isNotEmpty() }
            val message = if (desc != null) {
                "Google OAuth authorization error ($error): $desc"
            } else {
                "Google OAuth authorization error: $error"
            }
            return Result.failure(AgyAuthException(message, recoverable = true))
        }

        val code = params["code"]?.trim()
        if (code.isNullOrEmpty()) {
            return Result.failure(
                IllegalArgumentException("Redirect URI does not contain an authorization 'code' parameter."),
            )
        }
        if (code.contains('\n') || code.contains('\r')) {
            return Result.failure(IllegalArgumentException("Extracted authorization code contains line breaks."))
        }
        return Result.success(code)
    }

    fun maskApiKeyHint(apiKey: CharArray): String {
        if (apiKey.size < 4) return "API Key (configured)"
        val suffix = String(apiKey, apiKey.size - 4, 4)
        return "API Key (••••$suffix)"
    }

    private fun extractRawQuery(input: String): String? {
        val withoutFragment = input.substringBefore('#')
        val parsed = runCatching { URI(withoutFragment) }.getOrNull()
        val uriQuery = parsed?.rawQuery
        if (!uriQuery.isNullOrBlank()) {
            return uriQuery
        }
        val qIdx = withoutFragment.indexOf('?')
        return when {
            qIdx >= 0 && qIdx + 1 < withoutFragment.length -> withoutFragment.substring(qIdx + 1)
            !withoutFragment.contains("://") && (withoutFragment.contains("code=") || withoutFragment.contains("error=")) ->
                withoutFragment
            else -> null
        }
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val rawKey = pair.substring(0, eqIdx)
            val rawVal = pair.substring(eqIdx + 1)
            val key = decodePercentComponent(rawKey, plusAsSpace = false)
            val plusAsSpace = key == "error_description"
            val value = decodePercentComponent(rawVal, plusAsSpace = plusAsSpace)
            result[key] = value
        }
        return result
    }

    /**
     * Decodes RFC 3986 `%XX` sequences without mutating literal `+` in OAuth authorization codes.
     */
    private fun decodePercentComponent(raw: String, plusAsSpace: Boolean): String {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%' && i + 2 < raw.length) {
                val hi = raw[i + 1].digitToIntOrNull(16)
                val lo = raw[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            if (ch == '+' && plusAsSpace) {
                out.write(' '.code)
                i++
                continue
            }
            val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}

/**
 * Inspects and cleans official `agy acp --login` credential artifacts strictly inside the app's
 * isolated `$HOME/.gemini` directory (never accessing third-party client directories).
 */
interface OAuthCredentialPresenceChecker {
    fun hasOfficialOAuthCredentials(isolationPaths: IsolationPaths): Boolean
    fun clearOfficialOAuthCredentials(isolationPaths: IsolationPaths): Result<Unit>
}

class DefaultOAuthCredentialPresenceChecker : OAuthCredentialPresenceChecker {
    override fun hasOfficialOAuthCredentials(isolationPaths: IsolationPaths): Boolean {
        val candidateDirs = resolveCandidateDirs(isolationPaths)
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            for (fileName in KNOWN_CREDENTIAL_FILE_NAMES) {
                val file = File(dir, fileName)
                if (file.exists() && file.isFile && file.length() > 0L) {
                    return true
                }
            }
        }
        return false
    }

    override fun clearOfficialOAuthCredentials(isolationPaths: IsolationPaths): Result<Unit> = runCatching {
        val candidateDirs = resolveCandidateDirs(isolationPaths)
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            for (fileName in KNOWN_CREDENTIAL_FILE_NAMES) {
                val file = File(dir, fileName)
                if (file.exists() && file.isFile && !file.delete()) {
                    throw AgyAuthException("Failed to remove cached credential file '${file.name}'.")
                }
            }
        }
    }

    companion object {
        private const val DEFAULT_APP_DATA_DIR_NAME = "antigravity-cli"

        private val KNOWN_CREDENTIAL_FILE_NAMES = listOf(
            "antigravity-oauth-token",
            "cache/acp-auth-state.json",
            "oauth_creds.json",
            "google_accounts.json",
            "credentials.json",
            "auth.json",
        )

        fun resolveAppDataDir(isolationPaths: IsolationPaths): File {
            val geminiDir = File(isolationPaths.geminiDir)
            val rawAppData = isolationPaths.appDataDir.trim()
            if (rawAppData.isEmpty()) {
                return File(geminiDir, DEFAULT_APP_DATA_DIR_NAME)
            }
            val candidate = File(rawAppData)
            return if (candidate.isAbsolute) {
                candidate
            } else {
                File(geminiDir, rawAppData)
            }
        }

        fun resolveCandidateDirs(isolationPaths: IsolationPaths): List<File> =
            listOf(File(isolationPaths.geminiDir), resolveAppDataDir(isolationPaths))
                .distinctBy { it.path }
    }
}

/**
 * Manages compliant authentication via official `libagy.so acp --login` PKCE browser flow
 * or user-entered `GEMINI_API_KEY` persisted in [CredentialStore].
 */
class DefaultAuthManager(
    private val workspaceSandbox: WorkspaceSandbox,
    private val credentialStore: CredentialStore,
    private val processManagerFactory: () -> AgyProcessManager,
    private val oauthPresenceChecker: OAuthCredentialPresenceChecker = DefaultOAuthCredentialPresenceChecker(),
    private val proxyEnvProvider: () -> Map<String, String> = { emptyMap() },
    private val loginUrlTimeoutMs: Long = DEFAULT_LOGIN_URL_TIMEOUT_MS,
    private val verifyCodeTimeoutMs: Long = DEFAULT_VERIFY_CODE_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : AuthManager {

    constructor(
        binaryLocator: AgyBinaryLocator,
        workspaceSandbox: WorkspaceSandbox,
        credentialStore: CredentialStore,
        proxyEnvProvider: () -> Map<String, String> = { emptyMap() },
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        workspaceSandbox = workspaceSandbox,
        credentialStore = credentialStore,
        processManagerFactory = {
            DefaultAgyProcessManager(
                binaryLocator = binaryLocator,
                ioDispatcher = ioDispatcher,
                clock = clock,
            )
        },
        proxyEnvProvider = proxyEnvProvider,
        ioDispatcher = ioDispatcher,
        clock = clock,
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val authMutex = Mutex()
    private var activeLoginSession: ActiveLoginSession? = null

    private val _authState = MutableStateFlow<AuthState>(AuthState.Unauthenticated)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    override suspend fun refreshStatus(): AuthState = authMutex.withLock {
        val current = _authState.value
        if (activeLoginSession != null &&
            (current is AuthState.AwaitingBrowserCallback || current is AuthState.VerifyingCode)
        ) {
            return@withLock current
        }
        resolvePersistedAuthState().also { resolved ->
            _authState.value = resolved
        }
    }

    override suspend fun startPkceLogin(): Result<String> {
        val session = authMutex.withLock {
            cleanupActiveLoginSessionLocked()

            val paths = workspaceSandbox.isolationPaths()
            val resolvedAppDataDir = DefaultOAuthCredentialPresenceChecker.resolveAppDataDir(paths)
            withContext(ioDispatcher) {
                File(paths.homeDir).mkdirs()
                File(paths.tmpDir).mkdirs()
                File(paths.geminiDir).mkdirs()
                resolvedAppDataDir.mkdirs()
            }

            val procManager = processManagerFactory()
            val newSession = createLoginSession(procManager)
            activeLoginSession = newSession

            val safeAppDataDir = paths.appDataDir
                .trim()
                .takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') }
                ?: "antigravity-cli"

            val config = AgyProcessConfig(
                workspaceRoot = paths.homeDir,
                homeDir = paths.homeDir,
                tmpDir = paths.tmpDir,
                appDataDir = safeAppDataDir,
                launchMode = AgyLaunchMode.ACP_LOGIN,
                disableTelemetry = true,
                envOverrides = filteredProxyEnv(),
            )

            val startResult = procManager.startSession(config)
            if (startResult.isFailure) {
                val err = startResult.exceptionOrNull()
                    ?: AgyAuthException("Failed to start libagy.so acp --login")
                newSession.collectorJobs.forEach { it.cancel() }
                activeLoginSession = null
                _authState.value = AuthState.Error(err.message ?: "Failed to launch login process")
                return Result.failure(err)
            }
            newSession
        }

        val urlResult = withTimeoutOrNull(loginUrlTimeoutMs) {
            session.urlDeferred.await()
        }

        if (urlResult == null) {
            authMutex.withLock {
                if (activeLoginSession === session) {
                    cleanupActiveLoginSessionLocked()
                    _authState.value = AuthState.Error(
                        message = "Timed out waiting for Google PKCE authorization URL from agy acp --login.",
                        recoverable = true,
                    )
                }
            }
            return Result.failure(AgyAuthException("Timed out waiting for Google PKCE authorization URL."))
        }

        return urlResult.fold(
            onSuccess = { url ->
                authMutex.withLock {
                    if (activeLoginSession === session) {
                        _authState.value = AuthState.AwaitingBrowserCallback(
                            authUrl = url,
                            instructions = DEFAULT_PKCE_INSTRUCTIONS,
                            startedAtEpochMs = clock(),
                        )
                    }
                }
                Result.success(url)
            },
            onFailure = { error ->
                Result.failure(error)
            },
        )
    }

    override suspend fun submitPkceAuthorizationCode(codeOrRedirectUri: String): Result<AuthState> {
        val session = authMutex.withLock {
            activeLoginSession
        } ?: return Result.failure(AgyAuthException("No active PKCE login session. Start login first."))

        val extractedCodeResult = OAuthOutputParser.extractAuthorizationCode(codeOrRedirectUri)
        if (extractedCodeResult.isFailure) {
            val error = extractedCodeResult.exceptionOrNull()
                ?: IllegalArgumentException("Invalid authorization code or redirect URI.")
            if (error is AgyAuthException) {
                authMutex.withLock {
                    if (activeLoginSession === session) {
                        cleanupActiveLoginSessionLocked()
                        _authState.value = AuthState.Error(error.message ?: "OAuth error", recoverable = true)
                    }
                }
            }
            return Result.failure(error)
        }

        val authCode = extractedCodeResult.getOrThrow()
        _authState.value = AuthState.VerifyingCode

        val writeResult = session.processManager.writeStdinLine(authCode)
        if (writeResult.isFailure) {
            val err = writeResult.exceptionOrNull()
                ?: AgyAuthException("Failed to write authorization code to agy acp --login stdin.")
            authMutex.withLock {
                if (activeLoginSession === session) {
                    cleanupActiveLoginSessionLocked()
                    _authState.value = AuthState.Error(err.message ?: "Login stdin error", recoverable = true)
                }
            }
            return Result.failure(err)
        }

        val completion = withTimeoutOrNull(verifyCodeTimeoutMs) {
            session.completionDeferred.await()
        }
        if (completion == null) {
            authMutex.withLock {
                if (activeLoginSession === session) {
                    cleanupActiveLoginSessionLocked()
                    _authState.value = AuthState.Error(
                        message = "Timed out verifying PKCE authorization code.",
                        recoverable = true,
                    )
                }
            }
            return Result.failure(AgyAuthException("Timed out verifying PKCE authorization code."))
        }
        return completion
    }

    override suspend fun cancelPkceLogin() {
        authMutex.withLock {
            cleanupActiveLoginSessionLocked()
            _authState.value = resolvePersistedAuthState()
        }
    }

    override suspend fun saveApiKey(apiKey: CharArray): Result<AuthState> {
        var trimmedChars: CharArray? = null
        return try {
            val trimmed = trimCharArray(apiKey)
            trimmedChars = trimmed
            if (trimmed.isEmpty()) {
                return Result.failure(IllegalArgumentException("GEMINI_API_KEY must not be blank."))
            }

            authMutex.withLock {
                cleanupActiveLoginSessionLocked()
                credentialStore.saveApiKey(trimmed).getOrThrow()
                val hint = OAuthOutputParser.maskApiKeyHint(trimmed)
                val now = clock()
                credentialStore.saveMetadata(
                    StoredAuthMetadata(
                        activeMethod = AuthMethod.GEMINI_API_KEY,
                        oauthAccountHint = hint,
                        authenticatedAtEpochMs = now,
                    ),
                ).getOrThrow()
                val authed = AuthState.Authenticated(
                    method = AuthMethod.GEMINI_API_KEY,
                    accountHint = hint,
                    authenticatedAtEpochMs = now,
                )
                _authState.value = authed
                Result.success(authed)
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            apiKey.fill('\u0000')
            trimmedChars?.fill('\u0000')
        }
    }

    override suspend fun clearCredentials(): Result<Unit> = authMutex.withLock {
        runCatching {
            cleanupActiveLoginSessionLocked()
            credentialStore.clearAll().getOrThrow()
            withContext(ioDispatcher) {
                oauthPresenceChecker.clearOfficialOAuthCredentials(workspaceSandbox.isolationPaths()).getOrThrow()
            }
            _authState.value = AuthState.Unauthenticated
        }
    }

    override suspend fun resolveLaunchEnv(): Map<String, String> = authMutex.withLock {
        val metadata = credentialStore.loadMetadata().getOrNull()
        val apiKey = credentialStore.loadApiKey().getOrNull()?.takeIf { it.isNotBlank() }
        val useApiKey = when {
            metadata?.activeMethod == AuthMethod.GEMINI_API_KEY -> apiKey != null
            metadata?.activeMethod == null -> apiKey != null
            else -> false
        }
        if (useApiKey && apiKey != null) {
            mapOf(GEMINI_API_KEY_ENV to apiKey)
        } else {
            emptyMap()
        }
    }

    suspend fun shutdown() {
        authMutex.withLock {
            cleanupActiveLoginSessionLocked()
        }
        scope.cancel()
    }

    private fun createLoginSession(procManager: AgyProcessManager): ActiveLoginSession {
        val urlDeferred = CompletableDeferred<Result<String>>()
        val completionDeferred = CompletableDeferred<Result<AuthState>>()
        val emailDeferred = CompletableDeferred<String>()
        val recentErrorLines = ArrayDeque<String>()

        lateinit var session: ActiveLoginSession

        fun handleOutputLine(line: String) {
            OAuthOutputParser.extractOAuthUrl(line)?.let { url ->
                urlDeferred.complete(Result.success(url))
            }
            OAuthOutputParser.extractLoggedInEmail(line)?.let { email ->
                session.loggedInEmail = email
                emailDeferred.complete(email)
            }
            val clean = OAuthOutputParser.stripAnsi(line).trim()
            if (clean.isNotEmpty()) {
                synchronized(recentErrorLines) {
                    if (recentErrorLines.size >= 8) recentErrorLines.removeFirst()
                    recentErrorLines.addLast(clean)
                }
            }
        }

        val stdoutJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            procManager.stdoutLines.collect { line -> handleOutputLine(line) }
        }
        val stderrJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            procManager.stderrLines.collect { line -> handleOutputLine(line) }
        }
        val stateJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            procManager.state.collect { state ->
                when (state) {
                    is AgyProcessState.Exited -> {
                        if (state.exitCode == 0) {
                            if (session.loggedInEmail == null) {
                                withTimeoutOrNull(EMAIL_LINE_FLUSH_WAIT_MS) {
                                    emailDeferred.await()
                                }
                            }
                            val email = session.loggedInEmail?.takeIf { it.isNotBlank() }
                            val paths = workspaceSandbox.isolationPaths()
                            val hasCreds = withContext(ioDispatcher) {
                                oauthPresenceChecker.hasOfficialOAuthCredentials(paths)
                            }
                            if (email != null || _authState.value is AuthState.VerifyingCode || hasCreds) {
                                val now = clock()
                                val accountHint = email ?: DEFAULT_OAUTH_ACCOUNT_HINT
                                credentialStore.saveMetadata(
                                    StoredAuthMetadata(
                                        activeMethod = AuthMethod.OAUTH_PKCE,
                                        oauthAccountHint = accountHint,
                                        authenticatedAtEpochMs = now,
                                    ),
                                )
                                val authed = AuthState.Authenticated(
                                    method = AuthMethod.OAUTH_PKCE,
                                    accountHint = accountHint,
                                    authenticatedAtEpochMs = now,
                                )
                                _authState.value = authed
                                if (!urlDeferred.isCompleted) {
                                    urlDeferred.complete(
                                        Result.failure(
                                            AgyAuthException(
                                                "Session already authenticated${email?.let { " as $it" } ?: ""}.",
                                                recoverable = true,
                                            ),
                                        ),
                                    )
                                }
                                completionDeferred.complete(Result.success(authed))
                                clearActiveReferenceIfSame(session)
                                return@collect
                            }
                        }

                        val detail = synchronized(recentErrorLines) {
                            recentErrorLines.lastOrNull()
                        } ?: state.reason ?: "agy acp --login exited with code ${state.exitCode}"
                        val err = AgyAuthException(detail, recoverable = true)
                        _authState.value = AuthState.Error(detail, recoverable = true)
                        urlDeferred.complete(Result.failure(err))
                        completionDeferred.complete(Result.failure(err))
                        clearActiveReferenceIfSame(session)
                    }

                    is AgyProcessState.Failed -> {
                        val err = AgyAuthException(state.message, recoverable = true, cause = state.cause)
                        _authState.value = AuthState.Error(state.message, recoverable = true)
                        urlDeferred.complete(Result.failure(err))
                        completionDeferred.complete(Result.failure(err))
                        clearActiveReferenceIfSame(session)
                    }

                    else -> Unit
                }
            }
        }

        session = ActiveLoginSession(
            processManager = procManager,
            urlDeferred = urlDeferred,
            completionDeferred = completionDeferred,
            collectorJobs = listOf(stdoutJob, stderrJob, stateJob),
        )
        return session
    }

    private fun clearActiveReferenceIfSame(session: ActiveLoginSession) {
        if (activeLoginSession === session) {
            activeLoginSession = null
            session.collectorJobs.forEach { it.cancel() }
        }
    }

    private suspend fun cleanupActiveLoginSessionLocked() {
        val current = activeLoginSession ?: return
        activeLoginSession = null
        current.collectorJobs.forEach { it.cancel() }
        current.urlDeferred.cancel()
        current.completionDeferred.cancel()
        runCatching { current.processManager.terminate() }
    }

    private suspend fun resolvePersistedAuthState(): AuthState {
        val metadata = credentialStore.loadMetadata().getOrNull()
        val apiKey = credentialStore.loadApiKey().getOrNull()?.takeIf { it.isNotBlank() }
        val paths = workspaceSandbox.isolationPaths()
        val hasOAuthCreds = withContext(ioDispatcher) {
            oauthPresenceChecker.hasOfficialOAuthCredentials(paths)
        }

        return when (metadata?.activeMethod) {
            AuthMethod.GEMINI_API_KEY -> {
                if (apiKey != null) {
                    val hint = metadata.oauthAccountHint
                        ?: OAuthOutputParser.maskApiKeyHint(apiKey.toCharArray())
                    AuthState.Authenticated(
                        method = AuthMethod.GEMINI_API_KEY,
                        accountHint = hint,
                        authenticatedAtEpochMs = metadata.authenticatedAtEpochMs,
                    )
                } else if (hasOAuthCreds) {
                    AuthState.Authenticated(
                        method = AuthMethod.OAUTH_PKCE,
                        accountHint = DEFAULT_OAUTH_ACCOUNT_HINT,
                        authenticatedAtEpochMs = metadata.authenticatedAtEpochMs,
                    )
                } else {
                    AuthState.Unauthenticated
                }
            }

            AuthMethod.OAUTH_PKCE -> {
                if (hasOAuthCreds) {
                    AuthState.Authenticated(
                        method = AuthMethod.OAUTH_PKCE,
                        accountHint = metadata.oauthAccountHint?.takeIf { it.isNotBlank() }
                            ?: DEFAULT_OAUTH_ACCOUNT_HINT,
                        authenticatedAtEpochMs = metadata.authenticatedAtEpochMs,
                    )
                } else if (apiKey != null) {
                    AuthState.Authenticated(
                        method = AuthMethod.GEMINI_API_KEY,
                        accountHint = OAuthOutputParser.maskApiKeyHint(apiKey.toCharArray()),
                        authenticatedAtEpochMs = metadata.authenticatedAtEpochMs,
                    )
                } else {
                    AuthState.Unauthenticated
                }
            }

            null -> {
                when {
                    apiKey != null -> AuthState.Authenticated(
                        method = AuthMethod.GEMINI_API_KEY,
                        accountHint = OAuthOutputParser.maskApiKeyHint(apiKey.toCharArray()),
                        authenticatedAtEpochMs = 0L,
                    )

                    hasOAuthCreds -> AuthState.Authenticated(
                        method = AuthMethod.OAUTH_PKCE,
                        accountHint = metadata?.oauthAccountHint?.takeIf { it.isNotBlank() }
                            ?: DEFAULT_OAUTH_ACCOUNT_HINT,
                        authenticatedAtEpochMs = metadata?.authenticatedAtEpochMs ?: 0L,
                    )

                    else -> AuthState.Unauthenticated
                }
            }
        }
    }

    private fun filteredProxyEnv(): Map<String, String> =
        proxyEnvProvider().filterKeys { key -> key in ALLOWED_PROXY_ENV_KEYS }

    private fun trimCharArray(chars: CharArray): CharArray {
        var start = 0
        var end = chars.size
        while (start < end && chars[start].isWhitespace()) start++
        while (end > start && chars[end - 1].isWhitespace()) end--
        return if (start == 0 && end == chars.size) chars.copyOf() else chars.copyOfRange(start, end)
    }

    private class ActiveLoginSession(
        val processManager: AgyProcessManager,
        val urlDeferred: CompletableDeferred<Result<String>>,
        val completionDeferred: CompletableDeferred<Result<AuthState>>,
        val collectorJobs: List<Job>,
    ) {
        @Volatile
        var loggedInEmail: String? = null
    }

    companion object {
        const val DEFAULT_LOGIN_URL_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_VERIFY_CODE_TIMEOUT_MS: Long = 30_000L
        const val DEFAULT_OAUTH_ACCOUNT_HINT: String = "Google Account (agy CLI)"
        private const val EMAIL_LINE_FLUSH_WAIT_MS: Long = 150L
        private const val GEMINI_API_KEY_ENV: String = "GEMINI_API_KEY"
        private const val DEFAULT_PKCE_INSTRUCTIONS: String =
            "在浏览器中完成 Google 账号授权后，复制授权码或回调 URL 粘贴回应用以完成登录。"

        private val ALLOWED_PROXY_ENV_KEYS = setOf(
            "HTTP_PROXY",
            "HTTPS_PROXY",
            "NO_PROXY",
            "http_proxy",
            "https_proxy",
            "no_proxy",
        )
    }
}
