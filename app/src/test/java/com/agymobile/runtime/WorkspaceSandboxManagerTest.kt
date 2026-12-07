package com.agymobile.runtime

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PathViolationReason
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.SessionPermissionRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class WorkspaceSandboxManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File
    private lateinit var workspaceDir: File
    private lateinit var outsideDir: File
    private val cleanupLinks = mutableListOf<File>()

    @Before
    fun setUp() {
        val dataRoot = tempFolder.newFolder("app-data")
        filesDir = File(dataRoot, "files").apply { mkdirs() }
        cacheDir = File(dataRoot, "cache").apply { mkdirs() }
        workspaceDir = File(filesDir, "workspaces/demo").apply { mkdirs() }
        outsideDir = tempFolder.newFolder("outside")
    }

    @After
    fun tearDown() {
        // Remove NTFS junctions / symlinks before TemporaryFolder recursively cleans up.
        cleanupLinks.forEach { link ->
            if (link.exists()) {
                link.delete()
            }
        }
    }

    @Test
    fun `builds isolated paths and overrides unsafe baseEnv variables`() {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val paths = sandbox.isolationPaths()

        assertTrue(paths.homeDir.endsWith("agy-home"))
        assertTrue(paths.tmpDir.endsWith("agy-tmp"))
        assertTrue(paths.geminiDir.endsWith(".gemini"))
        assertEquals("antigravity-cli", paths.appDataDir)
        assertTrue(paths.logsDir.endsWith("logs"))

        val env = sandbox.buildIsolatedEnvironment(
            baseEnv = mapOf(
                "HOME" to "/sdcard/evil",
                "TMPDIR" to "/data/local/tmp",
                "EXTERNAL_STORAGE" to "/storage/emulated/0",
                "LD_PRELOAD" to "/data/local/tmp/hook.so",
                "HTTP_PROXY" to "http://127.0.0.1:7890",
            ),
        )

        assertEquals(paths.homeDir, env["HOME"])
        assertEquals(paths.tmpDir, env["TMPDIR"])
        assertEquals(paths.tmpDir, env["TEMP"])
        assertEquals(paths.tmpDir, env["TMP"])
        assertTrue(env["XDG_CONFIG_HOME"]!!.startsWith(paths.homeDir))
        assertTrue(env["XDG_CACHE_HOME"]!!.endsWith("agy-cache"))
        assertFalse(env.containsKey("EXTERNAL_STORAGE"))
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertEquals("http://127.0.0.1:7890", env["HTTP_PROXY"])
        assertTrue(File(paths.homeDir).isDirectory)
        assertTrue(File(paths.tmpDir).isDirectory)
        assertTrue(File(paths.geminiDir, paths.appDataDir).isDirectory)
    }

    @Test
    fun `validatePath allows paths inside workspace and blocks traversal and outside roots`() {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val root = workspaceDir.absolutePath

        val okRelative = sandbox.validatePath("src/main/App.kt", root)
        assertTrue(okRelative is PathValidationResult.Allowed)
        assertEquals("src/main/App.kt", (okRelative as PathValidationResult.Allowed).relativePath)

        val okBenignDotDot = sandbox.validatePath("src/sub/../App.kt", root)
        assertTrue(okBenignDotDot is PathValidationResult.Allowed)
        assertEquals("src/App.kt", (okBenignDotDot as PathValidationResult.Allowed).relativePath)

        val okAbsolute = sandbox.validatePath(File(workspaceDir, "README.md").absolutePath, root)
        assertTrue(okAbsolute is PathValidationResult.Allowed)

        val parentTraversal = sandbox.validatePath("../secret.txt", root)
        assertEquals(
            PathViolationReason.PATH_TRAVERSAL_DETECTED,
            (parentTraversal as PathValidationResult.Denied).reason,
        )

        val nestedTraversal = sandbox.validatePath("a/b/../../../outside.txt", root)
        assertEquals(
            PathViolationReason.PATH_TRAVERSAL_DETECTED,
            (nestedTraversal as PathValidationResult.Denied).reason,
        )

        val absoluteTraversal = sandbox.validatePath("${workspaceDir.absolutePath}/sub/../../outside.txt", root)
        assertEquals(
            PathViolationReason.PATH_TRAVERSAL_DETECTED,
            (absoluteTraversal as PathValidationResult.Denied).reason,
        )

        val outside = sandbox.validatePath(File(outsideDir, "secret.txt").absolutePath, root)
        assertEquals(
            PathViolationReason.OUTSIDE_WORKSPACE_ROOT,
            (outside as PathValidationResult.Denied).reason,
        )

        val blankInvalid = sandbox.validatePath("   ", root)
        assertEquals(
            PathViolationReason.INVALID_PATH,
            (blankInvalid as PathValidationResult.Denied).reason,
        )

        val nulInvalid = sandbox.validatePath("file\u0000.txt", root)
        assertEquals(
            PathViolationReason.INVALID_PATH,
            (nulInvalid as PathValidationResult.Denied).reason,
        )
    }

    @Test
    fun `validatePath blocks access to app private credential directories`() {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val paths = sandbox.isolationPaths()

        // Even if workspaceRoot were filesDir itself, agy-home/.gemini must stay forbidden.
        val directCreds = File(paths.geminiDir, "oauth_creds.json").absolutePath
        val result = sandbox.validatePath(directCreds, filesDir.absolutePath)
        assertTrue(result is PathValidationResult.Denied)
        assertEquals(
            PathViolationReason.RESTRICTED_APP_PRIVATE_DIR,
            (result as PathValidationResult.Denied).reason,
        )

        val cacheLeak = File(paths.tmpDir, "temp.sock").absolutePath
        val cacheResult = sandbox.validatePath(cacheLeak, workspaceDir.absolutePath)
        assertTrue(cacheResult is PathValidationResult.Denied)
        assertEquals(
            PathViolationReason.RESTRICTED_APP_PRIVATE_DIR,
            (cacheResult as PathValidationResult.Denied).reason,
        )
    }

    @Test
    fun `validatePath detects real filesystem symlink or junction escape`() {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val secretOutside = File(outsideDir, "host_secret.txt").apply { writeText("TOP_SECRET") }
        val linkInside = File(workspaceDir, "escape_link")
        val created = createDirectoryLinkOrJunction(link = linkInside, target = outsideDir)
        assertTrue("Expected symlink or NTFS junction creation to succeed on host", created)
        cleanupLinks.add(linkInside)

        val escapeRead = sandbox.validatePath("escape_link/${secretOutside.name}", workspaceDir.absolutePath)
        assertTrue(escapeRead is PathValidationResult.Denied)
        assertEquals(
            PathViolationReason.SYMLINK_ESCAPE,
            (escapeRead as PathValidationResult.Denied).reason,
        )

        // Attackers often use `link/../workspace/file` hoping lexical normalization hides the link step.
        val escapeDotDot = sandbox.validatePath("escape_link/../demo/safe.txt", workspaceDir.absolutePath)
        assertTrue(escapeDotDot is PathValidationResult.Denied)
        assertEquals(
            PathViolationReason.SYMLINK_ESCAPE,
            (escapeDotDot as PathValidationResult.Denied).reason,
        )
    }

    @Test
    fun `validatePath blocks POSIX symlink and broken symlink escapes via PathResolver`() {
        val linkPath = workspaceDir.toPath().resolve("broken_link").toAbsolutePath().normalize()
        val fakeResolver = object : SandboxPathResolver {
            override fun exists(path: Path): Boolean =
                path.toAbsolutePath().normalize() != linkPath && NioSandboxPathResolver.exists(path)

            override fun existsNoFollow(path: Path): Boolean =
                path.toAbsolutePath().normalize() == linkPath || NioSandboxPathResolver.existsNoFollow(path)

            override fun isDirectory(path: Path): Boolean = NioSandboxPathResolver.isDirectory(path)

            override fun isSymbolicLink(path: Path): Boolean =
                path.toAbsolutePath().normalize() == linkPath

            override fun toRealPath(path: Path): Path {
                if (path.toAbsolutePath().normalize() == linkPath) {
                    throw IOException("Dangling symlink target does not exist")
                }
                return NioSandboxPathResolver.toRealPath(path)
            }

            override fun canonicalFile(path: Path): File = NioSandboxPathResolver.canonicalFile(path)
        }

        val sandbox = WorkspaceSandboxManager(
            appFilesDir = filesDir,
            appCacheDir = cacheDir,
            pathResolver = fakeResolver,
        )

        val brokenResult = sandbox.validatePath("broken_link/payload.txt", workspaceDir.absolutePath)
        assertTrue(brokenResult is PathValidationResult.Denied)
        assertEquals(
            PathViolationReason.SYMLINK_ESCAPE,
            (brokenResult as PathValidationResult.Denied).reason,
        )
    }

    @Test
    fun `validateCommandCwd requires existing directory inside workspace`() {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val subDir = File(workspaceDir, "sub").apply { mkdirs() }
        val regularFile = File(workspaceDir, "note.txt").apply { writeText("hi") }

        assertTrue(sandbox.validateCommandCwd(subDir.absolutePath, workspaceDir.absolutePath) is PathValidationResult.Allowed)

        val fileAsCwd = sandbox.validateCommandCwd(regularFile.absolutePath, workspaceDir.absolutePath)
        assertEquals(PathViolationReason.INVALID_PATH, (fileAsCwd as PathValidationResult.Denied).reason)

        val missingCwd = sandbox.validateCommandCwd("missing-dir", workspaceDir.absolutePath)
        assertEquals(PathViolationReason.INVALID_PATH, (missingCwd as PathValidationResult.Denied).reason)

        val traversalCwd = sandbox.validateCommandCwd("../outside", workspaceDir.absolutePath)
        assertEquals(PathViolationReason.PATH_TRAVERSAL_DETECTED, (traversalCwd as PathValidationResult.Denied).reason)
    }

    @Test
    fun `sandbox file list read write and fail-closed gated delete enforce security policy`() = runTest {
        val gate = FakePermissionGate()
        val sandbox = WorkspaceSandboxManager(
            appFilesDir = filesDir,
            appCacheDir = cacheDir,
            permissionGate = gate,
        )

        val profile = sandbox.createOrSelectWorkspace("Demo", workspaceDir.absolutePath).getOrThrow()
        assertEquals(profile, sandbox.activeWorkspace.value)

        // Write and read valid file
        val writeRes = sandbox.writeFile("notes/todo.txt", "phase-1")
        assertTrue(writeRes.isSuccess)
        assertEquals("phase-1", sandbox.readFile("notes/todo.txt").getOrThrow())

        // Append mode
        sandbox.writeFile("notes/todo.txt", "\nphase-2", mode = SandboxWriteMode.APPEND).getOrThrow()
        assertEquals("phase-1\nphase-2", sandbox.readFile("notes/todo.txt").getOrThrow())

        // Directory listing excludes outside-pointing junctions
        val escapeLink = File(workspaceDir, "bad_link")
        if (createDirectoryLinkOrJunction(escapeLink, outsideDir)) {
            cleanupLinks.add(escapeLink)
        }
        val listed = sandbox.listDirectory(".").getOrThrow()
        assertTrue(listed.any { it.name == "notes" && it.isDirectory })
        assertFalse(listed.any { it.name == "bad_link" })

        // Traversal write & read must fail
        assertTrue(sandbox.writeFile("../escape.txt", "nope").isFailure)
        assertTrue(sandbox.readFile("../outside").isFailure)

        // Fail-closed when PermissionGate denies prompt
        gate.nextPolicy = PermissionPolicyEvaluation.REQUIRE_USER_PROMPT
        gate.nextApproved = false
        val deniedDelete = sandbox.deleteFile("notes/todo.txt")
        assertTrue(deniedDelete.isFailure)
        assertTrue(deniedDelete.exceptionOrNull() is SandboxPermissionDeniedException)
        assertTrue(File(workspaceDir, "notes/todo.txt").exists())

        // Fail-closed when no PermissionGate is wired at all
        val noGateSandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir, permissionGate = null)
        noGateSandbox.createOrSelectWorkspace("Demo", workspaceDir.absolutePath).getOrThrow()
        assertTrue(noGateSandbox.deleteFile("notes/todo.txt").isFailure)
        assertTrue(File(workspaceDir, "notes/todo.txt").exists())

        // Succeeds when PermissionGate approves FILE_DELETE
        gate.nextPolicy = PermissionPolicyEvaluation.REQUIRE_USER_PROMPT
        gate.nextApproved = true
        val approvedDelete = sandbox.deleteFile("notes/todo.txt")
        assertTrue(approvedDelete.isSuccess)
        assertFalse(File(workspaceDir, "notes/todo.txt").exists())
        assertEquals(HighRiskOperationType.FILE_DELETE, gate.lastRequest?.operationType)

        // Cannot delete workspace root itself
        assertTrue(sandbox.deleteFile(".").isFailure)
    }

    @Test
    fun `createOrSelectWorkspace rejects restricted app private directories`() = runTest {
        val sandbox = WorkspaceSandboxManager(appFilesDir = filesDir, appCacheDir = cacheDir)
        val paths = sandbox.isolationPaths()

        val result = sandbox.createOrSelectWorkspace("Unsafe", paths.homeDir)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SandboxSecurityException)
    }

    private fun createDirectoryLinkOrJunction(link: File, target: File): Boolean {
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        if (osName.contains("win")) {
            val proc = ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, target.absolutePath)
                .redirectErrorStream(true)
                .start()
            proc.inputStream.readBytes()
            return proc.waitFor() == 0
        }
        return runCatching {
            Files.createSymbolicLink(link.toPath(), target.toPath())
            true
        }.getOrDefault(false)
    }

    private class FakePermissionGate : PermissionGate {
        private val _pending = MutableStateFlow<List<PermissionRequest>>(emptyList())
        private val _rules = MutableStateFlow<List<SessionPermissionRule>>(emptyList())
        private val _audit = MutableStateFlow<List<PermissionAuditRecord>>(emptyList())

        override val pendingRequests: StateFlow<List<PermissionRequest>> = _pending.asStateFlow()
        override val sessionRules: StateFlow<List<SessionPermissionRule>> = _rules.asStateFlow()
        override val auditTrail: StateFlow<List<PermissionAuditRecord>> = _audit.asStateFlow()

        var nextPolicy: PermissionPolicyEvaluation = PermissionPolicyEvaluation.REQUIRE_USER_PROMPT
        var nextApproved: Boolean = false
        var lastRequest: PermissionRequest? = null

        override fun evaluatePolicy(
            operationType: HighRiskOperationType,
            targetResource: String,
        ): PermissionPolicyEvaluation = nextPolicy

        override suspend fun requestApproval(request: PermissionRequest): PermissionDecision {
            lastRequest = request
            return PermissionDecision(
                requestId = request.requestId,
                approved = nextApproved,
                scope = if (nextApproved) PermissionDecisionScope.ALLOW_ONCE else PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = System.currentTimeMillis(),
                reason = if (nextApproved) null else "Denied by test",
            )
        }

        override suspend fun submitDecision(decision: PermissionDecision) = Unit
        override suspend fun clearSessionRules() = Unit
    }
}
