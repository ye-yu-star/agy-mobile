package com.agymobile.runtime

import com.agymobile.contract.TrashBatchManifest
import com.agymobile.contract.TrashFileRecord
import com.agymobile.contract.TrashUndoResult
import com.agymobile.contract.WorkspaceTrashStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

class TrashSecurityException(message: String, cause: Throwable? = null) : SecurityException(message, cause)

/**
 * Workspace anti-accidental-delete recycle bin persisted under `<workspaceRoot>/.agy-trash/<batchId>/`.
 *
 * Every snapshot batch stores original files under `<batchId>/files/<relativePath>` along with a
 * `<batchId>/manifest.json` index. Restoration strictly validates both `batchId` and every manifest
 * relative path against canonical workspace containment before writing a single byte.
 */
class WorkspaceTrashManager(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val keepLatestOnSnapshot: Int = DEFAULT_KEEP_LATEST,
) : WorkspaceTrashStore {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    override suspend fun snapshotBeforeDelete(
        workspaceRoot: String,
        relativePaths: List<String>,
        reason: String,
    ): Result<TrashBatchManifest> = withContext(ioDispatcher) {
        runCatching {
            val realRoot = resolveRealWorkspaceRoot(workspaceRoot)
            require(relativePaths.isNotEmpty()) { "relativePaths must not be empty." }

            val now = clock()
            val batchId = generateBatchId(now)
            val trashRoot = realRoot.resolve(TRASH_DIR_NAME)
            val batchDir = trashRoot.resolve(batchId)
            val filesDir = batchDir.resolve(FILES_SUBDIR_NAME)

            val records = mutableListOf<TrashFileRecord>()
            val seenPaths = HashSet<String>()

            try {
                for (rawRel in relativePaths) {
                    val cleanRel = validateSafeRelativePath(rawRel)
                    val sourcePath = resolveContainedTarget(realRoot, cleanRel, requireExisting = true)

                    if (Files.isSymbolicLink(sourcePath)) {
                        throw TrashSecurityException("Refusing to snapshot symbolic link '$cleanRel'.")
                    }

                    if (Files.isDirectory(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
                        var dirHasChildren = false
                        Files.walkFileTree(
                            sourcePath,
                            object : SimpleFileVisitor<Path>() {
                                override fun preVisitDirectory(
                                    dir: Path,
                                    attrs: BasicFileAttributes,
                                ): FileVisitResult {
                                    if (Files.isSymbolicLink(dir)) {
                                        return FileVisitResult.SKIP_SUBTREE
                                    }
                                    if (dir != sourcePath) {
                                        dirHasChildren = true
                                    }
                                    return FileVisitResult.CONTINUE
                                }

                                override fun visitFile(
                                    file: Path,
                                    attrs: BasicFileAttributes,
                                ): FileVisitResult {
                                    if (Files.isSymbolicLink(file) || !attrs.isRegularFile) {
                                        return FileVisitResult.CONTINUE
                                    }
                                    dirHasChildren = true
                                    val entryRel = realRoot.relativize(file).toString().replace('\\', '/')
                                    val validatedRel = validateSafeRelativePath(entryRel)
                                    if (seenPaths.add(validatedRel)) {
                                        copyFileIntoSnapshot(file, filesDir, validatedRel)
                                        records.add(
                                            TrashFileRecord(
                                                relativePath = validatedRel,
                                                sizeBytes = attrs.size(),
                                                isDirectory = false,
                                                deletedAtEpochMs = now,
                                                reason = reason,
                                            ),
                                        )
                                    }
                                    return FileVisitResult.CONTINUE
                                }
                            },
                        )
                        if (!dirHasChildren && seenPaths.add(cleanRel)) {
                            Files.createDirectories(resolveContainedSnapshotPath(filesDir, cleanRel))
                            records.add(
                                TrashFileRecord(
                                    relativePath = cleanRel,
                                    sizeBytes = 0L,
                                    isDirectory = true,
                                    deletedAtEpochMs = now,
                                    reason = reason,
                                ),
                            )
                        }
                    } else if (Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
                        if (seenPaths.add(cleanRel)) {
                            copyFileIntoSnapshot(sourcePath, filesDir, cleanRel)
                            records.add(
                                TrashFileRecord(
                                    relativePath = cleanRel,
                                    sizeBytes = Files.size(sourcePath),
                                    isDirectory = false,
                                    deletedAtEpochMs = now,
                                    reason = reason,
                                ),
                            )
                        }
                    } else {
                        throw IOException("Unsupported filesystem entry for trash snapshot: '$cleanRel'")
                    }
                }

                if (records.isEmpty()) {
                    throw IOException("No snapshot-eligible files found for trash batch.")
                }

                val manifest = TrashBatchManifest(
                    batchId = batchId,
                    createdAtEpochMs = now,
                    reason = reason,
                    entries = records,
                )
                writeManifestAtomic(batchDir, manifest)
                if (keepLatestOnSnapshot > 0) {
                    purgeOldBatchesLocked(realRoot, keepLatestOnSnapshot)
                }
                manifest
            } catch (error: Throwable) {
                runCatching { deleteTreeNoFollow(batchDir) }
                throw error
            }
        }
    }

    override suspend fun snapshotBeforeOverwrite(
        workspaceRoot: String,
        relativePath: String,
        reason: String,
    ): Result<TrashBatchManifest?> = withContext(ioDispatcher) {
        runCatching {
            val realRoot = resolveRealWorkspaceRoot(workspaceRoot)
            val cleanRel = validateSafeRelativePath(relativePath)
            val candidate = resolveContainedTarget(realRoot, cleanRel, requireExisting = false)
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
            ) {
                return@runCatching null
            }
            snapshotBeforeDelete(
                workspaceRoot = workspaceRoot,
                relativePaths = listOf(cleanRel),
                reason = reason,
            ).getOrThrow()
        }
    }

    override suspend fun listBatches(workspaceRoot: String): Result<List<TrashBatchManifest>> =
        withContext(ioDispatcher) {
            runCatching {
                val realRoot = resolveRealWorkspaceRoot(workspaceRoot)
                listBatchesLocked(realRoot)
            }
        }

    override suspend fun undoBatch(workspaceRoot: String, batchId: String): Result<TrashUndoResult> =
        withContext(ioDispatcher) {
            runCatching {
                val realRoot = resolveRealWorkspaceRoot(workspaceRoot)
                val safeBatchId = validateSafeBatchId(batchId)
                val trashRoot = realRoot.resolve(TRASH_DIR_NAME)
                val batchDir = trashRoot.resolve(safeBatchId).normalize()
                if (!batchDir.startsWith(trashRoot) || !Files.isDirectory(batchDir, LinkOption.NOFOLLOW_LINKS)) {
                    throw NoSuchFileException(batchDir.toString(), null, "Trash batch '$safeBatchId' not found")
                }

                val manifest = readManifest(batchDir)
                    ?: throw IOException("Trash batch '$safeBatchId' is missing a valid manifest.json.")

                val filesDir = batchDir.resolve(FILES_SUBDIR_NAME).normalize()
                val plannedRestores = ArrayList<Triple<TrashFileRecord, Path, Path>>(manifest.entries.size)

                // Phase 1: strictly validate EVERY entry before writing any file on disk.
                for (entry in manifest.entries) {
                    val safeRel = validateSafeRelativePath(entry.relativePath)
                    val destPath = resolveContainedTarget(realRoot, safeRel, requireExisting = false)
                    val snapshotPath = resolveContainedSnapshotPath(filesDir, safeRel)

                    if (Files.isSymbolicLink(snapshotPath)) {
                        throw TrashSecurityException("Refusing to restore symbolic link snapshot '${entry.relativePath}'.")
                    }
                    if (!entry.isDirectory && !Files.isRegularFile(snapshotPath, LinkOption.NOFOLLOW_LINKS)) {
                        throw NoSuchFileException(snapshotPath.toString(), null, "Snapshot payload missing for '$safeRel'")
                    }
                    plannedRestores.add(Triple(entry.copy(relativePath = safeRel), snapshotPath, destPath))
                }

                // Phase 2: restore all validated entries.
                val restoredPaths = ArrayList<String>(plannedRestores.size)
                for ((entry, snapshotPath, destPath) in plannedRestores) {
                    if (entry.isDirectory) {
                        Files.createDirectories(destPath)
                    } else {
                        destPath.parent?.let { parent ->
                            ensureParentChainContained(realRoot, parent)
                            Files.createDirectories(parent)
                        }
                        if (Files.isSymbolicLink(destPath)) {
                            throw TrashSecurityException("Destination '${entry.relativePath}' is a symbolic link.")
                        }
                        Files.copy(
                            snapshotPath,
                            destPath,
                            StandardCopyOption.REPLACE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS,
                        )
                    }
                    restoredPaths.add(entry.relativePath)
                }

                deleteTreeNoFollow(batchDir)
                TrashUndoResult(
                    batchId = safeBatchId,
                    restoredPaths = restoredPaths,
                )
            }
        }

    override suspend fun purgeOldBatches(workspaceRoot: String, keepLatest: Int): Result<Int> =
        withContext(ioDispatcher) {
            runCatching {
                require(keepLatest >= 0) { "keepLatest must be >= 0, got $keepLatest" }
                val realRoot = resolveRealWorkspaceRoot(workspaceRoot)
                purgeOldBatchesLocked(realRoot, keepLatest)
            }
        }

    private fun listBatchesLocked(realRoot: Path): List<TrashBatchManifest> {
        val trashRoot = realRoot.resolve(TRASH_DIR_NAME)
        if (!Files.exists(trashRoot, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(trashRoot, LinkOption.NOFOLLOW_LINKS)
        ) {
            return emptyList()
        }

        val manifests = mutableListOf<TrashBatchManifest>()
        Files.newDirectoryStream(trashRoot).use { stream ->
            for (child in stream) {
                if (Files.isSymbolicLink(child) || !Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    continue
                }
                val batchDirName = child.fileName?.toString() ?: continue
                if (!BATCH_ID_PATTERN.matches(batchDirName)) continue
                val parsed = runCatching { readManifest(child) }.getOrNull() ?: continue
                manifests.add(parsed.copy(batchId = batchDirName))
            }
        }
        return manifests.sortedWith(
            compareByDescending<TrashBatchManifest> { it.createdAtEpochMs }
                .thenByDescending { it.batchId },
        )
    }

    private fun purgeOldBatchesLocked(realRoot: Path, keepLatest: Int): Int {
        val sorted = listBatchesLocked(realRoot)
        if (sorted.size <= keepLatest) return 0
        val trashRoot = realRoot.resolve(TRASH_DIR_NAME)
        var removed = 0
        for (stale in sorted.drop(keepLatest)) {
            val batchDir = trashRoot.resolve(stale.batchId).normalize()
            if (batchDir.startsWith(trashRoot) && Files.exists(batchDir, LinkOption.NOFOLLOW_LINKS)) {
                deleteTreeNoFollow(batchDir)
                removed++
            }
        }
        return removed
    }

    private fun copyFileIntoSnapshot(sourceFile: Path, filesDir: Path, safeRel: String) {
        val dest = resolveContainedSnapshotPath(filesDir, safeRel)
        dest.parent?.let { Files.createDirectories(it) }
        Files.copy(
            sourceFile,
            dest,
            StandardCopyOption.REPLACE_EXISTING,
            LinkOption.NOFOLLOW_LINKS,
        )
    }

    private fun resolveRealWorkspaceRoot(workspaceRoot: String): Path {
        if (workspaceRoot.isBlank() || workspaceRoot.contains('\u0000')) {
            throw TrashSecurityException("Invalid workspaceRoot: '$workspaceRoot'")
        }
        val raw = Paths.get(workspaceRoot).toAbsolutePath().normalize()
        if (!Files.exists(raw) || !Files.isDirectory(raw)) {
            throw IOException("Workspace root is not an existing directory: '$workspaceRoot'")
        }
        return raw.toRealPath()
    }

    private fun validateSafeBatchId(batchId: String): String {
        val trimmed = batchId.trim()
        if (trimmed.isEmpty() ||
            trimmed == "." ||
            trimmed == ".." ||
            trimmed.contains('\u0000') ||
            trimmed.contains('/') ||
            trimmed.contains('\\') ||
            !BATCH_ID_PATTERN.matches(trimmed)
        ) {
            throw TrashSecurityException("Unsafe trash batchId rejected: '$batchId'")
        }
        return trimmed
    }

    private fun validateSafeRelativePath(rawPath: String): String {
        if (rawPath.isBlank() || rawPath.contains('\u0000')) {
            throw TrashSecurityException("Unsafe empty or NUL path rejected: '$rawPath'")
        }
        val normalizedSlashes = rawPath.trim().replace('\\', '/')
        if (normalizedSlashes.startsWith("/") || WINDOWS_DRIVE_PREFIX.containsMatchIn(normalizedSlashes)) {
            throw TrashSecurityException("Absolute path rejected in workspace trash: '$rawPath'")
        }
        val cleanSegments = ArrayList<String>()
        for (segment in normalizedSlashes.split('/')) {
            if (segment.isEmpty() || segment == ".") continue
            if (segment == "..") {
                throw TrashSecurityException("Path traversal '..' rejected in workspace trash: '$rawPath'")
            }
            cleanSegments.add(segment)
        }
        if (cleanSegments.isEmpty()) {
            throw TrashSecurityException("Workspace root itself cannot be snapshotted or restored: '$rawPath'")
        }
        if (cleanSegments.first() == TRASH_DIR_NAME) {
            throw TrashSecurityException("Refusing to snapshot or restore internal '$TRASH_DIR_NAME' directory.")
        }
        return cleanSegments.joinToString("/")
    }

    private fun resolveContainedTarget(
        realRoot: Path,
        safeRel: String,
        requireExisting: Boolean,
    ): Path {
        var cursor = realRoot
        for (segment in safeRel.split('/')) {
            val next = cursor.resolve(segment)
            if (Files.isSymbolicLink(next)) {
                throw TrashSecurityException("Symlink component '$segment' rejected inside path '$safeRel'.")
            }
            if (Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
                val realNext = next.toRealPath()
                if (!realNext.startsWith(realRoot)) {
                    throw TrashSecurityException("Path '$safeRel' escapes workspace root.")
                }
                cursor = realNext
            } else {
                val canonNext = next.toFile().canonicalFile.toPath()
                val canonRoot = realRoot.toFile().canonicalFile.toPath()
                if (!canonNext.startsWith(canonRoot)) {
                    throw TrashSecurityException("Path '$safeRel' escapes workspace root.")
                }
                cursor = next
            }
        }
        if (requireExisting && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
            throw NoSuchFileException(cursor.toString())
        }
        if (!cursor.toAbsolutePath().normalize().startsWith(realRoot)) {
            throw TrashSecurityException("Resolved path '$safeRel' escapes workspace root.")
        }
        return cursor
    }

    private fun ensureParentChainContained(realRoot: Path, targetParent: Path) {
        val normParent = targetParent.toAbsolutePath().normalize()
        if (!normParent.startsWith(realRoot)) {
            throw TrashSecurityException("Parent directory '$normParent' escapes workspace root.")
        }
        val rel = realRoot.relativize(normParent)
        var cursor = realRoot
        for (i in 0 until rel.nameCount) {
            val seg = rel.getName(i).toString()
            if (seg.isEmpty() || seg == ".") continue
            cursor = cursor.resolve(seg)
            if (Files.isSymbolicLink(cursor)) {
                throw TrashSecurityException("Parent directory '$cursor' is a symbolic link.")
            }
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                val realCursor = cursor.toRealPath()
                if (!realCursor.startsWith(realRoot)) {
                    throw TrashSecurityException("Parent directory '$cursor' escapes workspace root.")
                }
            }
        }
    }

    private fun resolveContainedSnapshotPath(filesDir: Path, safeRel: String): Path {
        val normalizedFilesDir = filesDir.toAbsolutePath().normalize()
        val resolved = normalizedFilesDir.resolve(safeRel).normalize()
        if (!resolved.startsWith(normalizedFilesDir)) {
            throw TrashSecurityException("Snapshot path '$safeRel' escapes trash batch directory.")
        }
        return resolved
    }

    private fun writeManifestAtomic(batchDir: Path, manifest: TrashBatchManifest) {
        Files.createDirectories(batchDir)
        val dto = ManifestDto(
            schemaVersion = 1,
            batchId = manifest.batchId,
            createdAtEpochMs = manifest.createdAtEpochMs,
            reason = manifest.reason,
            entries = manifest.entries.map {
                EntryDto(
                    relativePath = it.relativePath,
                    sizeBytes = it.sizeBytes,
                    isDirectory = it.isDirectory,
                    deletedAtEpochMs = it.deletedAtEpochMs,
                    reason = it.reason,
                )
            },
        )
        val encoded = json.encodeToString(dto)
        val manifestPath = batchDir.resolve(MANIFEST_FILE_NAME)
        val tmpPath = batchDir.resolve("$MANIFEST_FILE_NAME.tmp")
        Files.write(tmpPath, encoded.toByteArray(StandardCharsets.UTF_8))
        try {
            Files.move(
                tmpPath,
                manifestPath,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            Files.move(tmpPath, manifestPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun readManifest(batchDir: Path): TrashBatchManifest? {
        val manifestPath = batchDir.resolve(MANIFEST_FILE_NAME)
        if (!Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)) return null
        val text = String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8)
        val dto = json.decodeFromString<ManifestDto>(text)
        return TrashBatchManifest(
            batchId = dto.batchId,
            createdAtEpochMs = dto.createdAtEpochMs,
            reason = dto.reason,
            entries = dto.entries.map {
                TrashFileRecord(
                    relativePath = it.relativePath,
                    sizeBytes = it.sizeBytes,
                    isDirectory = it.isDirectory,
                    deletedAtEpochMs = it.deletedAtEpochMs,
                    reason = it.reason,
                )
            },
        )
    }

    private fun deleteTreeNoFollow(target: Path) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(target)
            return
        }
        Files.walkFileTree(
            target,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.deleteIfExists(dir)
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    private fun generateBatchId(nowEpochMs: Long): String =
        "$nowEpochMs-${UUID.randomUUID().toString().substring(0, 8)}"

    @Serializable
    private data class ManifestDto(
        val schemaVersion: Int = 1,
        val batchId: String,
        val createdAtEpochMs: Long,
        val reason: String = "",
        val entries: List<EntryDto> = emptyList(),
    )

    @Serializable
    private data class EntryDto(
        val relativePath: String,
        val sizeBytes: Long,
        val isDirectory: Boolean = false,
        val deletedAtEpochMs: Long,
        val reason: String = "",
    )

    companion object {
        const val TRASH_DIR_NAME: String = ".agy-trash"
        const val MANIFEST_FILE_NAME: String = "manifest.json"
        const val FILES_SUBDIR_NAME: String = "files"
        const val DEFAULT_KEEP_LATEST: Int = 20

        private val BATCH_ID_PATTERN = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")
        private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")
    }
}
