package com.agymobile.runtime

import android.content.Context
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PathViolationReason
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.TrashBatchManifest
import com.agymobile.contract.TrashUndoResult
import com.agymobile.contract.WorkspacePermissionMode
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceRecord
import com.agymobile.contract.WorkspaceSandbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

data class SandboxFileEntry(
    val name: String,
    val relativePath: String,
    val canonicalPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

enum class SandboxWriteMode {
    CREATE_OR_OVERWRITE,
    CREATE_NEW,
    APPEND,
}

open class SandboxSecurityException(
    val violation: PathValidationResult.Denied,
    message: String = "Sandbox blocked path '${violation.requestedPath}': ${violation.reason}",
) : SecurityException(message)

class SandboxPermissionDeniedException(
    message: String,
    cause: Throwable? = null,
) : SecurityException(message, cause)

/**
 * Policy hook enforcing high-risk authorization before destructive sandbox actions such as file deletion.
 */
fun interface HighRiskActionAuthorizer {
    suspend fun authorizeFileDelete(
        canonicalPath: String,
        relativePath: String,
        reason: String,
    ): Result<Unit>
}

/**
 * Default Fail-Closed authorizer delegating `FILE_DELETE` decisions to [PermissionGate].
 * When [permissionGate] is absent, deletion is rejected by default.
 */
class PermissionGateActionAuthorizer(
    private val permissionGate: PermissionGate?,
    private val clock: () -> Long = System::currentTimeMillis,
) : HighRiskActionAuthorizer {

    override suspend fun authorizeFileDelete(
        canonicalPath: String,
        relativePath: String,
        reason: String,
    ): Result<Unit> {
        val gate = permissionGate
            ?: return Result.failure(
                SandboxPermissionDeniedException(
                    "FILE_DELETE denied (fail-closed): no PermissionGate configured for '$relativePath'.",
                ),
            )

        return when (gate.evaluatePolicy(HighRiskOperationType.FILE_DELETE, canonicalPath)) {
            PermissionPolicyEvaluation.ALLOW_IMMEDIATE -> Result.success(Unit)
            PermissionPolicyEvaluation.DENY_IMMEDIATE -> Result.failure(
                SandboxPermissionDeniedException("FILE_DELETE blocked by session DENY rule for '$relativePath'."),
            )

            PermissionPolicyEvaluation.REQUIRE_USER_PROMPT -> {
                val request = PermissionRequest(
                    requestId = UUID.randomUUID().toString(),
                    operationType = HighRiskOperationType.FILE_DELETE,
                    riskLevel = RiskLevel.HIGH,
                    title = "确认删除工作区文件",
                    summary = reason,
                    targetResource = canonicalPath,
                    sourceTool = "WorkspaceSandboxManager",
                    requestedAtEpochMs = clock(),
                )
                val decision = try {
                    gate.requestApproval(request)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    return Result.failure(
                        SandboxPermissionDeniedException("FILE_DELETE failed closed due to gate error: ${t.message}", t),
                    )
                }
                if (decision.approved) {
                    Result.success(Unit)
                } else {
                    Result.failure(
                        SandboxPermissionDeniedException(
                            decision.reason ?: "User or policy denied FILE_DELETE for '$relativePath'.",
                        ),
                    )
                }
            }
        }
    }
}

/**
 * Abstracts real-path resolution and symlink probing so [WorkspaceSandboxManager] enforces real OS
 * canonicalization (`toRealPath` / `canonicalFile`) while remaining deterministically testable.
 */
interface SandboxPathResolver {
    fun exists(path: Path): Boolean
    fun existsNoFollow(path: Path): Boolean
    fun isDirectory(path: Path): Boolean
    fun isSymbolicLink(path: Path): Boolean
    fun toRealPath(path: Path): Path
    fun canonicalFile(path: Path): File
}

object NioSandboxPathResolver : SandboxPathResolver {
    override fun exists(path: Path): Boolean = Files.exists(path)
    override fun existsNoFollow(path: Path): Boolean = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    override fun isDirectory(path: Path): Boolean = Files.isDirectory(path)
    override fun isSymbolicLink(path: Path): Boolean = Files.isSymbolicLink(path)
    override fun toRealPath(path: Path): Path = path.toRealPath()
    override fun canonicalFile(path: Path): File = path.toFile().canonicalFile
}

/**
 * Enforces strict workspace root containment (`toRealPath` + `canonicalFile`), blocks `..`
 * directory traversals, symlink/junction escapes, and access to app-private credential directories,
 * and provides safe sandboxed directory listing, file read, file write, and gated file deletion.
 */
class WorkspaceSandboxManager(
    private val appFilesDir: File,
    private val appCacheDir: File,
    private val permissionGate: PermissionGate? = null,
    private val actionAuthorizer: HighRiskActionAuthorizer = PermissionGateActionAuthorizer(permissionGate),
    private val pathResolver: SandboxPathResolver = NioSandboxPathResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val workspaceRegistry: WorkspaceRegistry? = null,
    private val trashManager: WorkspaceTrashManager = WorkspaceTrashManager(
        ioDispatcher = ioDispatcher,
        clock = clock,
    ),
) : WorkspaceSandbox {

    constructor(
        context: Context,
        permissionGate: PermissionGate? = null,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        appFilesDir = context.filesDir,
        appCacheDir = context.cacheDir,
        permissionGate = permissionGate,
        clock = clock,
    )

    private val workspaceMutex = Mutex()
    private val _activeWorkspace = MutableStateFlow<WorkspaceProfile?>(null)
    override val activeWorkspace: StateFlow<WorkspaceProfile?> = _activeWorkspace.asStateFlow()

    private val _workspaces = MutableStateFlow<List<WorkspaceProfile>>(emptyList())
    override val workspaces: StateFlow<List<WorkspaceProfile>> = _workspaces.asStateFlow()

    override fun isolationPaths(): IsolationPaths {
        val filesRoot = resolveExistingOrNormalized(appFilesDir.toPath())
        val cacheRoot = resolveExistingOrNormalized(appCacheDir.toPath())

        val homeDir = filesRoot.resolve(AGY_HOME_DIR_NAME)
        val tmpDir = cacheRoot.resolve(AGY_TMP_DIR_NAME)
        val geminiDir = homeDir.resolve(GEMINI_DIR_NAME)
        val appDataPath = geminiDir.resolve(APP_DATA_DIR_NAME)
        val logsDir = appDataPath.resolve(LOGS_DIR_NAME)

        return IsolationPaths(
            homeDir = homeDir.toString(),
            tmpDir = tmpDir.toString(),
            geminiDir = geminiDir.toString(),
            appDataDir = APP_DATA_DIR_NAME,
            logsDir = logsDir.toString(),
        )
    }

    override suspend fun createOrSelectWorkspace(
        displayName: String,
        rootPath: String,
    ): Result<WorkspaceProfile> = workspaceMutex.withLock {
        runCatching {
            val trimmedName = displayName.trim()
            require(trimmedName.isNotEmpty()) { "Workspace displayName must not be blank." }
            require(rootPath.isNotBlank() && !rootPath.contains('\u0000')) {
                "Workspace rootPath must be a valid non-blank path."
            }

            val rawRootPath = Paths.get(rootPath).toAbsolutePath().normalize()
            val candidateResolved = resolveExistingOrNormalized(rawRootPath)
            if (isRestrictedPath(rawRootPath) || isRestrictedPath(candidateResolved)) {
                throw SandboxSecurityException(
                    PathValidationResult.Denied(rootPath, PathViolationReason.RESTRICTED_APP_PRIVATE_DIR),
                )
            }

            withContext(ioDispatcher) {
                val rootFile = candidateResolved.toFile()
                if (rootFile.exists() && !rootFile.isDirectory) {
                    throw IOException("Workspace root exists and is not a directory: '${rootFile.absolutePath}'")
                }
                if (!rootFile.exists() && !rootFile.mkdirs() && !rootFile.exists()) {
                    throw IOException("Unable to create workspace root directory: '${rootFile.absolutePath}'")
                }
            }

            val realRoot = pathResolver.toRealPath(candidateResolved).toString()
            if (isRestrictedPath(Paths.get(realRoot))) {
                throw SandboxSecurityException(
                    PathValidationResult.Denied(rootPath, PathViolationReason.RESTRICTED_APP_PRIVATE_DIR),
                )
            }

            val now = clock()
            val records = loadRegistryRecordsLocked()
            val existing = records.firstOrNull { it.rootPath == realRoot }

            val selected = if (existing != null) {
                existing.copy(displayName = trimmedName, lastOpenedAtEpochMs = now)
            } else {
                WorkspaceRecord(
                    id = UUID.randomUUID().toString(),
                    displayName = trimmedName,
                    rootPath = realRoot,
                    permissionMode = WorkspacePermissionMode.SANDBOX_STANDARD,
                    createdAtEpochMs = now,
                    lastOpenedAtEpochMs = now,
                )
            }

            val updated = records.filterNot { it.id == selected.id } + selected
            workspaceRegistry?.saveRecords(updated)
            workspaceRegistry?.setActiveWorkspaceId(selected.id)

            publishRecordsLocked(updated)
            _activeWorkspace.value = selected.toProfile()
            selected.toProfile()
        }
    }

    /**
     * Lists every recorded workspace as [WorkspaceRecord] (including its permission mode).
     */
    fun listWorkspaceRecords(): List<WorkspaceRecord> = loadRegistryRecordsLocked()

    /**
     * Creates a named workspace under the app-private `filesDir/workspaces/<slug>` directory and
     * selects it. The slug is sanitized so a hostile display name cannot traverse the root.
     */
    suspend fun createNamedWorkspace(displayName: String): Result<WorkspaceProfile> {
        val slug = slugify(displayName)
        val targetRoot = File(appFilesDir, "workspaces/$slug").absolutePath
        return createOrSelectWorkspace(displayName, targetRoot)
    }

    /**
     * Switches the active workspace to [workspaceId] and persists the choice.
     */
    suspend fun switchActiveWorkspace(workspaceId: String): Result<WorkspaceProfile> = workspaceMutex.withLock {
        runCatching {
            require(workspaceId.isNotBlank()) { "workspaceId must not be blank." }
            val records = loadRegistryRecordsLocked()
            val record = records.firstOrNull { it.id == workspaceId }
                ?: throw NoSuchElementException("No workspace with id '$workspaceId'.")

            val now = clock()
            val updatedRecord = record.copy(lastOpenedAtEpochMs = now)
            val updated = records.map { if (it.id == workspaceId) updatedRecord else it }

            workspaceRegistry?.saveRecords(updated)
            workspaceRegistry?.setActiveWorkspaceId(workspaceId)

            publishRecordsLocked(updated)
            _activeWorkspace.value = updatedRecord.toProfile()
            updatedRecord.toProfile()
        }
    }

    /**
     * Records a [WorkspacePermissionMode] for a workspace. Paths are never modified; only the
     * persisted metadata tier changes. This intentionally never widens a read-only root without
     * an explicit higher-level authorization decision.
     */
    suspend fun setWorkspacePermissionMode(
        workspaceId: String,
        mode: WorkspacePermissionMode,
    ): Result<WorkspaceRecord> = workspaceMutex.withLock {
        runCatching {
            require(workspaceId.isNotBlank()) { "workspaceId must not be blank." }
            val records = loadRegistryRecordsLocked()
            val record = records.firstOrNull { it.id == workspaceId }
                ?: throw NoSuchElementException("No workspace with id '$workspaceId'.")

            val updatedRecord = record.copy(permissionMode = mode)
            val updated = records.map { if (it.id == workspaceId) updatedRecord else it }

            workspaceRegistry?.saveRecords(updated)

            publishRecordsLocked(updated)
            if (_activeWorkspace.value?.id == workspaceId) {
                _activeWorkspace.value = updatedRecord.toProfile()
            }
            updatedRecord
        }
    }

    private fun loadRegistryRecordsLocked(): List<WorkspaceRecord> =
        workspaceRegistry?.loadRecords().orEmpty()

    private fun publishRecordsLocked(records: List<WorkspaceRecord>) {
        _workspaces.value = records.map { it.toProfile() }
    }

    private fun slugify(raw: String): String {
        val lower = raw.trim().lowercase()
        val sanitized = lower.map { ch ->
            if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '-'
        }.joinToString("")
        val collapsed = sanitized.replace(Regex("-+"), "-").trim('-', '_')
        return collapsed.takeIf { it.isNotEmpty() } ?: "workspace-${clock()}"
    }

    override fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult {
        if (candidatePath.isBlank() || workspaceRoot.isBlank() ||
            candidatePath.contains('\u0000') || workspaceRoot.contains('\u0000')
        ) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        val rootRaw = try {
            Paths.get(workspaceRoot)
        } catch (_: InvalidPathException) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        val candidateRaw = try {
            Paths.get(candidatePath)
        } catch (_: InvalidPathException) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        // Reject Windows drive-relative paths such as "C:foo.txt" where root != null but !isAbsolute.
        if (!candidateRaw.isAbsolute && candidateRaw.root != null) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        if (pathResolver.exists(rootRaw) && !pathResolver.isDirectory(rootRaw)) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        val lexicalRoot = rootRaw.toAbsolutePath().normalize()
        val realRoot = try {
            resolveExistingOrNormalized(rootRaw)
        } catch (_: IOException) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
        }

        if (isRestrictedPath(lexicalRoot) || isRestrictedPath(realRoot)) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.RESTRICTED_APP_PRIVATE_DIR)
        }

        val relativeSegments: List<String> = if (!candidateRaw.isAbsolute) {
            candidateRaw.toSegmentStrings()
        } else {
            val matchedPrefix = when {
                candidateRaw.startsWith(lexicalRoot) -> lexicalRoot
                candidateRaw.startsWith(realRoot) -> realRoot
                else -> null
            }
            if (matchedPrefix != null) {
                matchedPrefix.relativize(candidateRaw).toSegmentStrings()
            } else {
                return classifyExternalAbsolutePath(candidatePath, candidateRaw)
            }
        }

        var current: Path = realRoot
        for (segment in relativeSegments) {
            if (segment.isEmpty() || segment == ".") {
                continue
            }
            if (segment == "..") {
                if (current == realRoot) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.PATH_TRAVERSAL_DETECTED)
                }
                current = current.parent
                continue
            }

            val next = current.resolve(segment)
            if (pathResolver.isSymbolicLink(next)) {
                val nextReal = try {
                    pathResolver.toRealPath(next)
                } catch (_: Exception) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.SYMLINK_ESCAPE)
                }
                if (!isContainedIn(nextReal, realRoot)) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.SYMLINK_ESCAPE)
                }
                current = nextReal
            } else if (pathResolver.exists(next)) {
                val nextReal = try {
                    pathResolver.toRealPath(next)
                } catch (_: IOException) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
                }
                if (!isContainedIn(nextReal, realRoot)) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.SYMLINK_ESCAPE)
                }
                current = nextReal
            } else {
                // Verify canonicalFile consistency as an additional defense-in-depth guard.
                val nextCanon = try {
                    pathResolver.canonicalFile(next).toPath()
                } catch (_: IOException) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.INVALID_PATH)
                }
                if (!isContainedIn(nextCanon, pathResolver.canonicalFile(realRoot).toPath())) {
                    return PathValidationResult.Denied(candidatePath, PathViolationReason.OUTSIDE_WORKSPACE_ROOT)
                }
                current = next
            }
        }

        if (isRestrictedPath(current)) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.RESTRICTED_APP_PRIVATE_DIR)
        }
        if (!isContainedIn(current, realRoot)) {
            return PathValidationResult.Denied(candidatePath, PathViolationReason.OUTSIDE_WORKSPACE_ROOT)
        }

        val relativePath = if (current == realRoot) {
            ""
        } else {
            realRoot.relativize(current).toString().replace('\\', '/')
        }
        return PathValidationResult.Allowed(
            canonicalPath = current.toString(),
            relativePath = relativePath,
        )
    }

    override fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult {
        val result = validatePath(candidateCwd, workspaceRoot)
        if (result is PathValidationResult.Denied) {
            return result
        }
        val allowed = result as PathValidationResult.Allowed
        val cwdPath = Paths.get(allowed.canonicalPath)
        if (!pathResolver.exists(cwdPath) || !pathResolver.isDirectory(cwdPath)) {
            return PathValidationResult.Denied(candidateCwd, PathViolationReason.INVALID_PATH)
        }
        return allowed
    }

    override fun buildIsolatedEnvironment(baseEnv: Map<String, String>): Map<String, String> {
        val paths = isolationPaths()
        val filesRoot = resolveExistingOrNormalized(appFilesDir.toPath())
        val cacheRoot = resolveExistingOrNormalized(appCacheDir.toPath())

        val homePath = Paths.get(paths.homeDir)
        val xdgConfigHome = homePath.resolve(".config")
        val xdgDataHome = homePath.resolve(".local/share")
        val xdgStateHome = homePath.resolve(".local/state")
        val xdgCacheHome = cacheRoot.resolve(AGY_CACHE_DIR_NAME)

        ensureDirectoriesExist(
            listOf(
                filesRoot,
                cacheRoot,
                homePath,
                Paths.get(paths.tmpDir),
                Paths.get(paths.geminiDir),
                Paths.get(paths.geminiDir).resolve(paths.appDataDir),
                Paths.get(paths.logsDir),
                xdgConfigHome,
                xdgDataHome,
                xdgStateHome,
                xdgCacheHome,
            ),
        )

        val env = LinkedHashMap<String, String>()
        for ((key, value) in baseEnv) {
            val trimmedKey = key.trim()
            if (trimmedKey.isEmpty() || trimmedKey in STRIPPED_BASE_ENV_KEYS) {
                continue
            }
            env[trimmedKey] = value
        }

        env["HOME"] = paths.homeDir
        env["TMPDIR"] = paths.tmpDir
        env["TEMP"] = paths.tmpDir
        env["TMP"] = paths.tmpDir
        env["XDG_CONFIG_HOME"] = xdgConfigHome.toString()
        env["XDG_DATA_HOME"] = xdgDataHome.toString()
        env["XDG_STATE_HOME"] = xdgStateHome.toString()
        env["XDG_CACHE_HOME"] = xdgCacheHome.toString()
        return env
    }

    /**
     * Lists immediate directory entries inside a validated sandbox directory without following
     * symlinks outside the workspace root.
     */
    suspend fun listDirectory(
        targetPath: String = ".",
        workspaceRoot: String? = null,
    ): Result<List<SandboxFileEntry>> = withContext(ioDispatcher) {
        runCatching {
            val root = resolveEffectiveWorkspaceRoot(workspaceRoot)
            val allowed = requireAllowedPath(targetPath, root)
            val dirPath = Paths.get(allowed.canonicalPath)
            if (!Files.exists(dirPath) || !Files.isDirectory(dirPath)) {
                throw NoSuchFileException(allowed.canonicalPath, null, "Not an existing directory")
            }

            val rootReal = resolveExistingOrNormalized(Paths.get(root))
            val entries = ArrayList<SandboxFileEntry>()
            Files.newDirectoryStream(dirPath).use { stream ->
                for (entry in stream) {
                    val fileName = entry.fileName?.toString() ?: continue
                    if (fileName == WorkspaceTrashManager.TRASH_DIR_NAME && allowed.relativePath.isEmpty()) {
                        continue
                    }
                    // Skip symlinks/junctions whose target escapes the workspace root.
                    if (pathResolver.isSymbolicLink(entry)) {
                        val resolved = runCatching { pathResolver.toRealPath(entry) }.getOrNull()
                        if (resolved == null || !isContainedIn(resolved, rootReal) || isRestrictedPath(resolved)) {
                            continue
                        }
                    } else if (pathResolver.exists(entry)) {
                        val resolved = runCatching { pathResolver.toRealPath(entry) }.getOrNull()
                        if (resolved == null || !isContainedIn(resolved, rootReal) || isRestrictedPath(resolved)) {
                            continue
                        }
                    }

                    val attrs = Files.readAttributes(
                        entry,
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    val relPath = rootReal.relativize(entry).toString().replace('\\', '/')
                    entries.add(
                        SandboxFileEntry(
                            name = fileName,
                            relativePath = relPath,
                            canonicalPath = entry.toString(),
                            isDirectory = attrs.isDirectory,
                            sizeBytes = if (attrs.isRegularFile) attrs.size() else 0L,
                            lastModifiedEpochMs = attrs.lastModifiedTime().toMillis(),
                        ),
                    )
                }
            }
            entries.sortedWith(compareBy<SandboxFileEntry>({ !it.isDirectory }, { it.name.lowercase() }))
        }
    }

    /**
     * Reads UTF-8 text from a file inside the workspace sandbox after canonical path verification.
     */
    suspend fun readFile(
        targetPath: String,
        workspaceRoot: String? = null,
        maxBytes: Long = DEFAULT_MAX_READ_BYTES,
    ): Result<String> = readFileBytes(targetPath, workspaceRoot, maxBytes).map { bytes ->
        String(bytes, StandardCharsets.UTF_8)
    }

    /**
     * Reads raw bytes from a regular file inside the workspace sandbox.
     */
    suspend fun readFileBytes(
        targetPath: String,
        workspaceRoot: String? = null,
        maxBytes: Long = DEFAULT_MAX_READ_BYTES,
    ): Result<ByteArray> = withContext(ioDispatcher) {
        runCatching {
            require(maxBytes > 0L) { "maxBytes must be positive" }
            val root = resolveEffectiveWorkspaceRoot(workspaceRoot)
            val allowed = requireAllowedPath(targetPath, root)
            val filePath = Paths.get(allowed.canonicalPath)

            if (!Files.exists(filePath, LinkOption.NOFOLLOW_LINKS)) {
                throw NoSuchFileException(allowed.canonicalPath)
            }
            if (!Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Target is not a regular file: '${allowed.relativePath}'")
            }
            val size = Files.size(filePath)
            if (size > maxBytes) {
                throw IOException("File '${allowed.relativePath}' exceeds max read limit ($size > $maxBytes bytes)")
            }
            Files.readAllBytes(filePath)
        }
    }

    /**
     * Writes UTF-8 text to a validated path inside the workspace sandbox.
     */
    suspend fun writeFile(
        targetPath: String,
        content: String,
        workspaceRoot: String? = null,
        mode: SandboxWriteMode = SandboxWriteMode.CREATE_OR_OVERWRITE,
        createParentDirs: Boolean = true,
    ): Result<PathValidationResult.Allowed> = writeFileBytes(
        targetPath = targetPath,
        bytes = content.toByteArray(StandardCharsets.UTF_8),
        workspaceRoot = workspaceRoot,
        mode = mode,
        createParentDirs = createParentDirs,
    )

    /**
     * Writes raw bytes to a validated path inside the workspace sandbox.
     */
    suspend fun writeFileBytes(
        targetPath: String,
        bytes: ByteArray,
        workspaceRoot: String? = null,
        mode: SandboxWriteMode = SandboxWriteMode.CREATE_OR_OVERWRITE,
        createParentDirs: Boolean = true,
    ): Result<PathValidationResult.Allowed> = withContext(ioDispatcher) {
        runCatching {
            val root = resolveEffectiveWorkspaceRoot(workspaceRoot)
            ensureWorkspaceWritable(workspaceRoot)
            val allowed = requireAllowedPath(targetPath, root)
            if (allowed.relativePath.isEmpty()) {
                throw IOException("Cannot overwrite workspace root directory as a file.")
            }

            val filePath = Paths.get(allowed.canonicalPath)
            val parent = filePath.parent
            if (createParentDirs && parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent)
            }

            if (mode == SandboxWriteMode.CREATE_OR_OVERWRITE &&
                Files.exists(filePath, LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS) &&
                !allowed.relativePath.startsWith(WorkspaceTrashManager.TRASH_DIR_NAME)
            ) {
                trashManager.snapshotBeforeOverwrite(
                    workspaceRoot = root,
                    relativePath = allowed.relativePath,
                    reason = "Overwrite '${allowed.relativePath}'",
                ).getOrThrow()
            }

            when (mode) {
                SandboxWriteMode.CREATE_OR_OVERWRITE -> Files.write(
                    filePath,
                    bytes,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                )

                SandboxWriteMode.CREATE_NEW -> Files.write(
                    filePath,
                    bytes,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE,
                )

                SandboxWriteMode.APPEND -> Files.write(
                    filePath,
                    bytes,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE,
                )
            }
            allowed
        }
    }

    /**
     * Deletes a file or directory inside the workspace sandbox only after passing both path
     * containment validation and [HighRiskActionAuthorizer] (`FILE_DELETE` fail-closed policy).
     */
    suspend fun deleteFile(
        targetPath: String,
        workspaceRoot: String? = null,
        recursive: Boolean = false,
        reason: String = "Delete workspace path '$targetPath'",
    ): Result<Unit> = runCatching {
        val root = resolveEffectiveWorkspaceRoot(workspaceRoot)
        ensureWorkspaceWritable(workspaceRoot)
        val allowed = requireAllowedPath(targetPath, root)
        if (allowed.relativePath.isEmpty()) {
            throw SandboxPermissionDeniedException("Refusing to delete workspace root directory itself.")
        }

        val target = Paths.get(allowed.canonicalPath)
        withContext(ioDispatcher) {
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw NoSuchFileException(allowed.canonicalPath)
            }
        }

        actionAuthorizer.authorizeFileDelete(
            canonicalPath = allowed.canonicalPath,
            relativePath = allowed.relativePath,
            reason = reason,
        ).getOrThrow()

        if (!allowed.relativePath.startsWith(WorkspaceTrashManager.TRASH_DIR_NAME)) {
            val isNonEmptyDirWithoutRecursive = withContext(ioDispatcher) {
                Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && !recursive &&
                    Files.newDirectoryStream(target).use { it.iterator().hasNext() }
            }
            if (!isNonEmptyDirWithoutRecursive) {
                trashManager.snapshotBeforeDelete(
                    workspaceRoot = root,
                    relativePaths = listOf(allowed.relativePath),
                    reason = reason,
                ).getOrThrow()
            }
        }

        withContext(ioDispatcher) {
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!recursive) {
                    try {
                        Files.delete(target)
                    } catch (e: DirectoryNotEmptyException) {
                        throw IOException("Directory '${allowed.relativePath}' is not empty (pass recursive=true).", e)
                    }
                } else {
                    deleteDirectoryRecursivelyNoFollow(target)
                }
            } else {
                Files.delete(target)
            }
        }
    }

    suspend fun listTrashBatches(workspaceRoot: String? = null): Result<List<TrashBatchManifest>> {
        val root = runCatching { resolveEffectiveWorkspaceRoot(workspaceRoot) }.getOrElse {
            return Result.failure(it)
        }
        return trashManager.listBatches(root)
    }

    suspend fun undoTrashBatch(
        batchId: String,
        workspaceRoot: String? = null,
    ): Result<TrashUndoResult> {
        val root = runCatching {
            val resolved = resolveEffectiveWorkspaceRoot(workspaceRoot)
            ensureWorkspaceWritable(workspaceRoot)
            resolved
        }.getOrElse {
            return Result.failure(it)
        }
        return trashManager.undoBatch(root, batchId)
    }

    suspend fun purgeOldTrashBatches(
        workspaceRoot: String? = null,
        keepLatest: Int = WorkspaceTrashManager.DEFAULT_KEEP_LATEST,
    ): Result<Int> {
        val root = runCatching { resolveEffectiveWorkspaceRoot(workspaceRoot) }.getOrElse {
            return Result.failure(it)
        }
        return trashManager.purgeOldBatches(root, keepLatest)
    }

    private fun deleteDirectoryRecursivelyNoFollow(rootDir: Path) {
        Files.walkFileTree(
            rootDir,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun resolveEffectiveWorkspaceRoot(explicitRoot: String?): String {
        if (!explicitRoot.isNullOrBlank()) return explicitRoot
        return _activeWorkspace.value?.rootPath
            ?: throw IllegalStateException("No workspaceRoot provided and no active workspace selected.")
    }

    private fun ensureWorkspaceWritable(explicitRoot: String?) {
        val active = _activeWorkspace.value ?: return
        if (active.isReadOnly && (explicitRoot == null || explicitRoot == active.rootPath)) {
            throw SandboxPermissionDeniedException("Active workspace '${active.displayName}' is read-only.")
        }
    }

    private fun requireAllowedPath(candidatePath: String, workspaceRoot: String): PathValidationResult.Allowed {
        return when (val result = validatePath(candidatePath, workspaceRoot)) {
            is PathValidationResult.Allowed -> result
            is PathValidationResult.Denied -> throw SandboxSecurityException(result)
        }
    }

    private fun classifyExternalAbsolutePath(
        rawInput: String,
        candidateRaw: Path,
    ): PathValidationResult.Denied {
        if (hasDotDotSegment(candidateRaw)) {
            return PathValidationResult.Denied(rawInput, PathViolationReason.PATH_TRAVERSAL_DETECTED)
        }
        val normalized = candidateRaw.toAbsolutePath().normalize()
        val resolved = runCatching { resolveExistingOrNormalized(normalized) }.getOrElse { normalized }
        if (isRestrictedPath(normalized) || isRestrictedPath(resolved)) {
            return PathValidationResult.Denied(rawInput, PathViolationReason.RESTRICTED_APP_PRIVATE_DIR)
        }
        return PathValidationResult.Denied(rawInput, PathViolationReason.OUTSIDE_WORKSPACE_ROOT)
    }

    private fun hasDotDotSegment(path: Path): Boolean =
        (0 until path.nameCount).any { idx -> path.getName(idx).toString() == ".." }

    private fun Path.toSegmentStrings(): List<String> =
        (0 until nameCount).map { idx -> getName(idx).toString() }

    private fun resolveExistingOrNormalized(path: Path): Path {
        val normalized = path.toAbsolutePath().normalize()
        if (pathResolver.exists(normalized)) {
            return pathResolver.toRealPath(normalized)
        }
        val missingSegments = ArrayDeque<String>()
        var cursor: Path? = normalized
        while (cursor != null && !pathResolver.exists(cursor)) {
            val fileName = cursor.fileName?.toString()
            if (fileName != null) {
                missingSegments.addFirst(fileName)
            }
            cursor = cursor.parent
        }
        var base = if (cursor != null) {
            pathResolver.toRealPath(cursor)
        } else {
            normalized.root ?: normalized
        }
        for (segment in missingSegments) {
            base = base.resolve(segment)
        }
        return base
    }

    private fun isContainedIn(candidate: Path, root: Path): Boolean {
        val normCandidate = candidate.normalize()
        val normRoot = root.normalize()
        return normCandidate.startsWith(normRoot)
    }

    private fun isRestrictedPath(path: Path): Boolean {
        val norm = path.toAbsolutePath().normalize()
        val filesRoot = runCatching { resolveExistingOrNormalized(appFilesDir.toPath()) }
            .getOrElse { appFilesDir.toPath().toAbsolutePath().normalize() }
        val cacheRoot = runCatching { resolveExistingOrNormalized(appCacheDir.toPath()) }
            .getOrElse { appCacheDir.toPath().toAbsolutePath().normalize() }

        val restrictedRoots = buildList {
            add(filesRoot.resolve(AGY_HOME_DIR_NAME))
            add(cacheRoot)
            filesRoot.parent?.let { dataDir ->
                add(dataDir.resolve("shared_prefs"))
                add(dataDir.resolve("databases"))
                add(dataDir.resolve("no_backup"))
                add(dataDir.resolve("code_cache"))
            }
        }

        return restrictedRoots.any { restricted ->
            norm.startsWith(restricted.normalize())
        }
    }

    private fun ensureDirectoriesExist(dirs: List<Path>) {
        for (dir in dirs) {
            val file = dir.toFile()
            if (!file.exists()) {
                file.mkdirs()
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_READ_BYTES: Long = 2L * 1024L * 1024L

        private const val AGY_HOME_DIR_NAME: String = "agy-home"
        private const val AGY_TMP_DIR_NAME: String = "agy-tmp"
        private const val AGY_CACHE_DIR_NAME: String = "agy-cache"
        private const val GEMINI_DIR_NAME: String = ".gemini"
        private const val APP_DATA_DIR_NAME: String = "antigravity-cli"
        private const val LOGS_DIR_NAME: String = "logs"

        private val STRIPPED_BASE_ENV_KEYS = setOf(
            "HOME",
            "TMPDIR",
            "TEMP",
            "TMP",
            "XDG_CONFIG_HOME",
            "XDG_CACHE_HOME",
            "XDG_DATA_HOME",
            "XDG_STATE_HOME",
            "EXTERNAL_STORAGE",
            "SECONDARY_STORAGE",
            "EMULATED_STORAGE_SOURCE",
            "EMULATED_STORAGE_TARGET",
            "LD_PRELOAD",
        )
    }
}
