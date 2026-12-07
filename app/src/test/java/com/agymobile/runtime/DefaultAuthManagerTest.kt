package com.agymobile.runtime

import com.agymobile.contract.AgyLaunchMode
import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AuthMethod
import com.agymobile.contract.AuthState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DefaultAuthManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File
    private lateinit var sandbox: WorkspaceSandboxManager
    private lateinit var credentialStore: InMemoryCredentialStore

    @Before
    fun setUp() {
        val root = tempFolder.newFolder("app")
        filesDir = File(root, "files").apply { mkdirs() }
        cacheDir = File(root, "cache").apply { mkdirs() }
        sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        credentialStore = InMemoryCredentialStore()
    }

    @Test
    fun `complete PKCE login flow parses OAuth URL writes code to stdin and parses Logged in email`() = runTest {
        val fakeProc = ScriptedLoginProcessManager { proc ->
            proc.emitStdout(
                "Open URL: https://accounts.google.com/o/oauth2/auth?client_id=agy&response_type=code&code_challenge=abc&code_challenge_method=S256",
            )
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        var currentTime = 1_000L
        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { fakeProc },
            proxyEnvProvider = { mapOf("HTTPS_PROXY" to "http://127.0.0.1:7890", "GEMINI_API_KEY" to "ignored") },
            ioDispatcher = dispatcher,
            clock = { currentTime },
        )

        val urlResult = authManager.startPkceLogin()
        assertTrue(urlResult.isSuccess)
        val authUrl = urlResult.getOrThrow()
        assertTrue(authUrl.startsWith("https://accounts.google.com/o/oauth2/auth?"))

        val launchedConfig = fakeProc.lastConfig!!
        assertEquals(AgyLaunchMode.ACP_LOGIN, launchedConfig.launchMode)
        assertEquals(sandbox.isolationPaths().homeDir, launchedConfig.homeDir)
        assertEquals("http://127.0.0.1:7890", launchedConfig.envOverrides["HTTPS_PROXY"])
        assertFalse(launchedConfig.envOverrides.containsKey("GEMINI_API_KEY"))

        val awaiting = authManager.authState.value as AuthState.AwaitingBrowserCallback
        assertEquals(authUrl, awaiting.authUrl)

        // Blank retry should fail gracefully without killing the active login session
        assertTrue(authManager.submitPkceAuthorizationCode("   ").isFailure)
        assertTrue(authManager.authState.value is AuthState.AwaitingBrowserCallback)

        // Submit redirect URI and emit official login confirmation + exit 0
        currentTime = 2_000L
        fakeProc.onStdinWrite = { writtenLine ->
            assertEquals("4/0AXyz+99", writtenLine)
            // Simulate agy persisting official creds inside $HOME/.gemini
            File(sandbox.isolationPaths().geminiDir, "oauth_creds.json").apply {
                parentFile?.mkdirs()
                writeText("""{"type":"authorized_user"}""")
            }
            fakeProc.emitStdout("Logged in as alice@example.com.")
            fakeProc.emitExit(0)
        }

        val submitResult = authManager.submitPkceAuthorizationCode(
            "http://localhost:8085/callback?state=s1&code=4%2F0AXyz%2B99&scope=email",
        )
        assertTrue(submitResult.isSuccess)
        val authed = submitResult.getOrThrow() as AuthState.Authenticated
        assertEquals(AuthMethod.OAUTH_PKCE, authed.method)
        assertEquals("alice@example.com", authed.accountHint)
        assertEquals(2_000L, authed.authenticatedAtEpochMs)
        assertTrue(authManager.resolveLaunchEnv().isEmpty())

        authManager.shutdown()
    }

    @Test
    fun `PKCE login supports URL on stderr and surfaces Error when verification exits non-zero`() = runTest {
        val fakeProc = ScriptedLoginProcessManager { proc ->
            proc.emitStderr("Visit https://accounts.google.com/o/oauth2/v2/auth?client_id=c1&code_challenge=ch1")
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { fakeProc },
            ioDispatcher = dispatcher,
        )

        assertTrue(authManager.startPkceLogin().isSuccess)

        fakeProc.onStdinWrite = {
            fakeProc.emitStderr("Error: invalid_grant")
            fakeProc.emitExit(1, "Verification failed")
        }

        val result = authManager.submitPkceAuthorizationCode("bad-code")
        assertTrue(result.isFailure)
        val errorState = authManager.authState.value as AuthState.Error
        assertTrue(errorState.message.contains("invalid_grant"))
        assertTrue(errorState.recoverable)

        authManager.shutdown()
    }

    @Test
    fun `cancelPkceLogin terminates subprocess and restores persisted state`() = runTest {
        val fakeProc = ScriptedLoginProcessManager { proc ->
            proc.emitStdout("https://accounts.google.com/o/oauth2/auth?client_id=c1&code_challenge=ch1")
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { fakeProc },
            ioDispatcher = dispatcher,
        )

        authManager.startPkceLogin().getOrThrow()
        assertTrue(authManager.authState.value is AuthState.AwaitingBrowserCallback)

        authManager.cancelPkceLogin()
        assertTrue(fakeProc.terminated)
        assertEquals(AuthState.Unauthenticated, authManager.authState.value)

        authManager.shutdown()
    }

    @Test
    fun `saveApiKey stores encrypted key clears caller CharArray and injects GEMINI_API_KEY env`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { ScriptedLoginProcessManager {} },
            ioDispatcher = dispatcher,
            clock = { 5_000L },
        )

        val rawKey = "  AIzaSyTestSecretKey9xYz  ".toCharArray()
        val saveResult = authManager.saveApiKey(rawKey)
        assertTrue(saveResult.isSuccess)

        // Caller's CharArray must be zeroed out immediately
        assertTrue(rawKey.all { it == '\u0000' })

        val authed = authManager.authState.value as AuthState.Authenticated
        assertEquals(AuthMethod.GEMINI_API_KEY, authed.method)
        assertEquals("API Key (••••9xYz)", authed.accountHint)
        assertEquals(mapOf("GEMINI_API_KEY" to "AIzaSyTestSecretKey9xYz"), authManager.resolveLaunchEnv())

        // Recreated AuthManager must restore authenticated state via refreshStatus()
        val reloadedManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { ScriptedLoginProcessManager {} },
            ioDispatcher = dispatcher,
        )
        val refreshed = reloadedManager.refreshStatus() as AuthState.Authenticated
        assertEquals(AuthMethod.GEMINI_API_KEY, refreshed.method)
        assertEquals("API Key (••••9xYz)", refreshed.accountHint)

        // clearCredentials wipes CredentialStore and any OAuth files under $HOME/.gemini
        val oauthFile = File(sandbox.isolationPaths().geminiDir, "oauth_creds.json").apply {
            parentFile?.mkdirs()
            writeText("{}")
        }
        reloadedManager.clearCredentials().getOrThrow()
        assertEquals(AuthState.Unauthenticated, reloadedManager.authState.value)
        assertTrue(reloadedManager.resolveLaunchEnv().isEmpty())
        assertFalse(oauthFile.exists())

        authManager.shutdown()
        reloadedManager.shutdown()
    }

    @Test
    fun `refreshStatus detects antigravity-oauth-token under relative appDataDir and clearCredentials cleans it`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val paths = sandbox.isolationPaths()
        assertEquals("antigravity-cli", paths.appDataDir)

        val appDataDir = File(paths.geminiDir, "antigravity-cli")
        val tokenFile = File(appDataDir, "antigravity-oauth-token").apply {
            parentFile?.mkdirs()
            writeText("x".repeat(583))
        }
        val acpStateFile = File(appDataDir, "cache/acp-auth-state.json").apply {
            parentFile?.mkdirs()
            writeText("""{"methodId":"oauth-personal"}""")
        }

        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { ScriptedLoginProcessManager {} },
            ioDispatcher = dispatcher,
        )

        val status = authManager.refreshStatus() as AuthState.Authenticated
        assertEquals(AuthMethod.OAUTH_PKCE, status.method)
        assertEquals(DefaultAuthManager.DEFAULT_OAUTH_ACCOUNT_HINT, status.accountHint)

        authManager.clearCredentials().getOrThrow()
        assertFalse(tokenFile.exists())
        assertFalse(acpStateFile.exists())
        assertEquals(AuthState.Unauthenticated, authManager.authState.value)
        assertEquals(AuthState.Unauthenticated, authManager.refreshStatus())

        authManager.shutdown()
    }

    @Test
    fun `PKCE login persists email and restores Authenticated after restart using antigravity-oauth-token`() = runTest {
        val fakeProc = ScriptedLoginProcessManager { proc ->
            proc.emitStdout("https://accounts.google.com/o/oauth2/auth?client_id=agy&code_challenge=ch")
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val authManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { fakeProc },
            ioDispatcher = dispatcher,
            clock = { 9_000L },
        )

        authManager.startPkceLogin().getOrThrow()
        fakeProc.onStdinWrite = {
            val appDataDir = File(sandbox.isolationPaths().geminiDir, "antigravity-cli")
            File(appDataDir, "antigravity-oauth-token").apply {
                parentFile?.mkdirs()
                writeText("encrypted-oauth-token-payload")
            }
            File(appDataDir, "cache/acp-auth-state.json").apply {
                parentFile?.mkdirs()
                writeText("""{"methodId":"oauth-personal"}""")
            }
            fakeProc.emitStdout("Logged in as bob@example.com.")
            fakeProc.emitExit(0)
        }

        val submitResult = authManager.submitPkceAuthorizationCode("code-123").getOrThrow() as AuthState.Authenticated
        assertEquals(AuthMethod.OAUTH_PKCE, submitResult.method)
        assertEquals("bob@example.com", submitResult.accountHint)

        // Simulate app restart with a fresh DefaultAuthManager sharing sandbox + credentialStore
        val restartedManager = DefaultAuthManager(
            workspaceSandbox = sandbox,
            credentialStore = credentialStore,
            processManagerFactory = { ScriptedLoginProcessManager {} },
            ioDispatcher = dispatcher,
        )
        val restored = restartedManager.refreshStatus() as AuthState.Authenticated
        assertEquals(AuthMethod.OAUTH_PKCE, restored.method)
        assertEquals("bob@example.com", restored.accountHint)
        assertEquals(9_000L, restored.authenticatedAtEpochMs)

        authManager.shutdown()
        restartedManager.shutdown()
    }

    private class ScriptedLoginProcessManager(
        private val onStart: suspend (ScriptedLoginProcessManager) -> Unit,
    ) : AgyProcessManager {
        private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
        private val _stdout = MutableSharedFlow<String>(extraBufferCapacity = 64)
        private val _stderr = MutableSharedFlow<String>(extraBufferCapacity = 64)

        override val state: StateFlow<AgyProcessState> = _state.asStateFlow()
        override val stdoutLines: Flow<String> = _stdout.asSharedFlow()
        override val stderrLines: Flow<String> = _stderr.asSharedFlow()

        var lastConfig: AgyProcessConfig? = null
        var onStdinWrite: (suspend (String) -> Unit)? = null
        var terminated: Boolean = false

        suspend fun emitStdout(line: String) {
            _stdout.emit(line)
        }

        suspend fun emitStderr(line: String) {
            _stderr.emit(line)
        }

        fun emitExit(code: Int, reason: String? = null) {
            _state.value = AgyProcessState.Exited(code, reason)
        }

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> {
            lastConfig = config
            _state.value = AgyProcessState.Running(pid = 100L, conversationId = null, startedAtEpochMs = 0L)
            onStart(this)
            return Result.success(Unit)
        }

        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
            onStdinWrite?.invoke(ndjsonLine)
            return Result.success(Unit)
        }

        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)

        override suspend fun terminate(): Result<Unit> {
            terminated = true
            _state.value = AgyProcessState.Exited(-1, "Terminated")
            return Result.success(Unit)
        }

        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> =
            Result.failure(UnsupportedOperationException())
    }
}
