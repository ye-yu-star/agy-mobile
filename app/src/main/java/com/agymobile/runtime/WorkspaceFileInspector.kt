package com.agymobile.runtime

import com.agymobile.contract.DiffLine
import com.agymobile.contract.DiffLineKind
import com.agymobile.contract.WorkspaceArtifactEntry
import com.agymobile.contract.WorkspaceFileDiff
import com.agymobile.contract.WorkspaceFileEntry
import com.agymobile.contract.WorkspaceFilePreview
import com.agymobile.contract.WorkspaceInspector
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Sandboxed [WorkspaceInspector] enforcing strict `canonicalFile` containment within
 * `workspaceRoot`, noise-directory filtering, binary-safe preview truncation, pure Kotlin LCS
 * unified diffs with 3-line context windows, and workspace artifact scanning.
 *
 * Implemented with zero regular expressions for strict Android ART ICU4C safety.
 */
class WorkspaceFileInspector(
    private val workspaceRootProvider: () -> File,
    private val ignoredDirectoryNames: Set<String> = DEFAULT_IGNORED_DIRECTORIES,
) : WorkspaceInspector {

    constructor(
        workspaceRoot: File,
        ignoredDirectoryNames: Set<String> = DEFAULT_IGNORED_DIRECTORIES,
    ) : this(
        workspaceRootProvider = { workspaceRoot },
        ignoredDirectoryNames = ignoredDirectoryNames,
    )

    override fun listDirectory(relativeDir: String): Result<List<WorkspaceFileEntry>> = runCatching {
        val canonicalRoot = resolveCanonicalRoot()
        val targetDir = resolveSandboxedFile(
            canonicalRoot = canonicalRoot,
            rawRelativePath = relativeDir,
            allowRoot = true,
        )
        if (!targetDir.exists() || !targetDir.isDirectory) {
            throw IOException("Workspace directory does not exist: '$relativeDir'")
        }

        val children = targetDir.listFiles().orEmpty()
        val entries = ArrayList<WorkspaceFileEntry>(children.size)

        for (child in children) {
            val name = child.name
            if (child.isDirectory && isIgnoredDirectory(name)) {
                continue
            }
            val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
            if (!isContainedIn(canonicalChild, canonicalRoot)) {
                continue
            }
            val relPath = toRelativePath(canonicalRoot, canonicalChild)
            val isDir = child.isDirectory
            val extension = if (isDir) "" else extractExtension(name)
            entries.add(
                WorkspaceFileEntry(
                    name = name,
                    relativePath = relPath,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else child.length().coerceAtLeast(0L),
                    lastModifiedMs = child.lastModified().coerceAtLeast(0L),
                    extension = extension,
                ),
            )
        }

        entries.sortedWith(
            compareBy<WorkspaceFileEntry>(
                { !it.isDirectory },
                { it.name.lowercase(Locale.ROOT) },
                { it.name },
            ),
        )
    }

    override fun readFilePreview(
        relativePath: String,
        maxBytes: Int,
    ): Result<WorkspaceFilePreview> = runCatching {
        require(maxBytes > 0) { "maxBytes must be positive, got $maxBytes" }
        val canonicalRoot = resolveCanonicalRoot()
        val targetFile = resolveSandboxedFile(
            canonicalRoot = canonicalRoot,
            rawRelativePath = relativePath,
            allowRoot = false,
        )
        if (!targetFile.exists()) {
            throw IOException("Workspace file does not exist: '$relativePath'")
        }
        if (!targetFile.isFile) {
            throw IOException("Workspace path is not a regular file: '$relativePath'")
        }

        val normalizedRelPath = toRelativePath(canonicalRoot, targetFile)
        val totalSize = targetFile.length().coerceAtLeast(0L)
        val readBuffer = readUpToBytes(targetFile, maxBytes)
        val isTruncated = totalSize > readBuffer.size.toLong()

        if (containsBinaryNullByte(readBuffer, BINARY_PROBE_BYTES)) {
            return@runCatching WorkspaceFilePreview(
                relativePath = normalizedRelPath,
                content = "",
                isBinary = true,
                isTruncated = isTruncated,
                lineCount = 0,
                sizeBytes = totalSize,
            )
        }

        val decodeLength = if (isTruncated) {
            trimIncompleteUtf8Tail(readBuffer, readBuffer.size)
        } else {
            readBuffer.size
        }
        val text = String(readBuffer, 0, decodeLength, StandardCharsets.UTF_8)
        val lineCount = splitLines(text).size

        WorkspaceFilePreview(
            relativePath = normalizedRelPath,
            content = text,
            isBinary = false,
            isTruncated = isTruncated,
            lineCount = lineCount,
            sizeBytes = totalSize,
        )
    }

    override fun computeUnifiedDiff(
        relativePath: String,
        beforeText: String,
        afterText: String,
    ): WorkspaceFileDiff {
        val normalizedPath = normalizeDisplayRelativePath(relativePath)
        val beforeLines = splitLines(beforeText)
        val afterLines = splitLines(afterText)
        val isNewFile = beforeLines.isEmpty() && afterLines.isNotEmpty()

        if (beforeLines == afterLines) {
            return WorkspaceFileDiff(
                relativePath = normalizedPath,
                addedLines = 0,
                removedLines = 0,
                isNewFile = false,
                lines = emptyList(),
            )
        }

        val rawOps = buildRawEditScript(beforeLines, afterLines)
        val hunkLines = buildUnifiedHunkLines(rawOps, CONTEXT_LINES)
        var added = 0
        var removed = 0
        for (line in hunkLines) {
            when (line.kind) {
                DiffLineKind.ADDED -> added++
                DiffLineKind.REMOVED -> removed++
                DiffLineKind.CONTEXT,
                DiffLineKind.HUNK_HEADER,
                -> Unit
            }
        }

        return WorkspaceFileDiff(
            relativePath = normalizedPath,
            addedLines = added,
            removedLines = removed,
            isNewFile = isNewFile,
            lines = hunkLines,
        )
    }

    override fun scanChangedFiles(baselineSnapshots: Map<String, String>): List<WorkspaceFileDiff> {
        val canonicalRoot = runCatching { resolveCanonicalRoot() }.getOrNull() ?: return emptyList()
        val normalizedBaseline = LinkedHashMap<String, String>(baselineSnapshots.size)
        for ((rawKey, content) in baselineSnapshots) {
            val normalizedKey = normalizeDisplayRelativePath(rawKey)
            if (normalizedKey.isNotEmpty()) {
                normalizedBaseline[normalizedKey] = content
            }
        }

        val currentTextFiles = collectTextSnapshotsLocked(
            canonicalRoot = canonicalRoot,
            maxFiles = MAX_SCAN_FILES,
            maxBytesPerFile = WorkspaceInspector.DEFAULT_PREVIEW_MAX_BYTES,
        )

        val diffs = ArrayList<WorkspaceFileDiff>()

        // Modified and newly added files
        for ((relPath, afterText) in currentTextFiles) {
            val beforeText = normalizedBaseline[relPath]
            if (beforeText == null) {
                val diff = computeUnifiedDiff(
                    relativePath = relPath,
                    beforeText = "",
                    afterText = afterText,
                )
                diffs.add(if (diff.lines.isEmpty()) diff.copy(isNewFile = true) else diff)
            } else if (beforeText != afterText) {
                val diff = computeUnifiedDiff(
                    relativePath = relPath,
                    beforeText = beforeText,
                    afterText = afterText,
                )
                if (diff.addedLines > 0 || diff.removedLines > 0) {
                    diffs.add(diff)
                }
            }
        }

        // Deleted files present in baseline but absent now
        for ((relPath, beforeText) in normalizedBaseline) {
            if (!currentTextFiles.containsKey(relPath) && beforeText.isNotEmpty()) {
                val diff = computeUnifiedDiff(
                    relativePath = relPath,
                    beforeText = beforeText,
                    afterText = "",
                )
                if (diff.removedLines > 0) {
                    diffs.add(diff)
                }
            }
        }

        return diffs.sortedBy { it.relativePath.lowercase(Locale.ROOT) }
    }

    override fun scanArtifacts(maxResults: Int): List<WorkspaceArtifactEntry> {
        if (maxResults <= 0) return emptyList()
        val canonicalRoot = runCatching { resolveCanonicalRoot() }.getOrNull() ?: return emptyList()
        val artifacts = ArrayList<WorkspaceArtifactEntry>()

        walkSandboxedFiles(canonicalRoot = canonicalRoot, maxFiles = MAX_SCAN_FILES) { file, relPath ->
            val ext = extractExtension(file.name)
            val mimeHint = ARTIFACT_EXTENSION_MIMES[ext] ?: return@walkSandboxedFiles
            artifacts.add(
                WorkspaceArtifactEntry(
                    name = file.name,
                    relativePath = relPath,
                    mimeHint = mimeHint,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    lastModifiedMs = file.lastModified().coerceAtLeast(0L),
                ),
            )
        }

        return artifacts
            .sortedWith(
                compareByDescending<WorkspaceArtifactEntry> { it.lastModifiedMs }
                    .thenBy { it.relativePath.lowercase(Locale.ROOT) },
            )
            .take(maxResults)
    }

    /**
     * Captures a baseline snapshot map (`relativePath -> UTF-8 text`) of readable non-binary files
     * inside the active workspace for subsequent [scanChangedFiles] comparisons.
     */
    fun captureTextSnapshots(
        maxFiles: Int = MAX_SCAN_FILES,
        maxBytesPerFile: Int = WorkspaceInspector.DEFAULT_PREVIEW_MAX_BYTES,
    ): Map<String, String> {
        val canonicalRoot = runCatching { resolveCanonicalRoot() }.getOrNull() ?: return emptyMap()
        return collectTextSnapshotsLocked(canonicalRoot, maxFiles, maxBytesPerFile)
    }

    private fun collectTextSnapshotsLocked(
        canonicalRoot: File,
        maxFiles: Int,
        maxBytesPerFile: Int,
    ): LinkedHashMap<String, String> {
        val snapshots = LinkedHashMap<String, String>()
        walkSandboxedFiles(canonicalRoot = canonicalRoot, maxFiles = maxFiles) { file, relPath ->
            val length = file.length()
            if (length < 0L || length > maxBytesPerFile.toLong()) {
                return@walkSandboxedFiles
            }
            val bytes = runCatching { readUpToBytes(file, maxBytesPerFile) }.getOrNull()
                ?: return@walkSandboxedFiles
            if (containsBinaryNullByte(bytes, BINARY_PROBE_BYTES)) {
                return@walkSandboxedFiles
            }
            snapshots[relPath] = String(bytes, StandardCharsets.UTF_8)
        }
        return snapshots
    }

    private fun walkSandboxedFiles(
        canonicalRoot: File,
        maxFiles: Int,
        visitor: (file: File, relativePath: String) -> Unit,
    ) {
        if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) return
        val visitedDirs = HashSet<String>()
        val queue = ArrayDeque<File>()
        visitedDirs.add(canonicalRoot.path)
        queue.add(canonicalRoot)
        var visitedCount = 0

        while (queue.isNotEmpty() && visitedCount < maxFiles) {
            val dir = queue.removeFirst()
            val children = dir.listFiles().orEmpty()
                .sortedBy { it.name.lowercase(Locale.ROOT) }

            for (child in children) {
                if (visitedCount >= maxFiles) break
                val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!isContainedIn(canonicalChild, canonicalRoot)) {
                    continue
                }
                if (child.isDirectory) {
                    if (isIgnoredDirectory(child.name)) continue
                    if (visitedDirs.add(canonicalChild.path)) {
                        queue.addLast(canonicalChild)
                    }
                } else if (child.isFile) {
                    val relPath = toRelativePath(canonicalRoot, canonicalChild)
                    if (relPath.isNotEmpty()) {
                        visitedCount++
                        visitor(canonicalChild, relPath)
                    }
                }
            }
        }
    }

    private fun resolveCanonicalRoot(): File {
        val rawRoot = workspaceRootProvider()
        val canonicalRoot = rawRoot.canonicalFile
        if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) {
            throw IOException("Workspace root directory does not exist: '${canonicalRoot.path}'")
        }
        return canonicalRoot
    }

    private fun resolveSandboxedFile(
        canonicalRoot: File,
        rawRelativePath: String,
        allowRoot: Boolean,
    ): File {
        if (rawRelativePath.contains('\u0000')) {
            throw SecurityException("Null byte in workspace path is forbidden.")
        }
        val trimmed = rawRelativePath.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "./") {
            if (allowRoot) return canonicalRoot
            throw SecurityException("File relativePath must not be blank.")
        }

        if (isAbsoluteOrDrivePrefixed(trimmed)) {
            throw SecurityException("Absolute path outside workspace sandbox is forbidden: '$rawRelativePath'")
        }

        val rawSegments = trimmed.split('/', '\\')
        val cleanSegments = ArrayList<String>(rawSegments.size)
        for (segment in rawSegments) {
            when {
                segment.isEmpty() || segment == "." -> continue
                segment == ".." -> throw SecurityException(
                    "Path traversal ('..') is forbidden: '$rawRelativePath'",
                )
                else -> cleanSegments.add(segment)
            }
        }

        if (cleanSegments.isEmpty()) {
            if (allowRoot) return canonicalRoot
            throw SecurityException("File relativePath resolves to workspace root: '$rawRelativePath'")
        }

        var current = canonicalRoot
        for (segment in cleanSegments) {
            current = File(current, segment)
        }

        val canonicalTarget = current.canonicalFile
        if (!isContainedIn(canonicalTarget, canonicalRoot)) {
            throw SecurityException("Resolved path escapes workspace root: '$rawRelativePath'")
        }
        if (!allowRoot && canonicalTarget == canonicalRoot) {
            throw SecurityException("Target must be inside workspace root, not the root itself.")
        }
        return canonicalTarget
    }

    private fun isAbsoluteOrDrivePrefixed(path: String): Boolean {
        if (path.startsWith("/") || path.startsWith("\\")) return true
        if (path.length >= 2 && path[0].isLetter() && path[1] == ':') return true
        return File(path).isAbsolute
    }

    private fun isContainedIn(target: File, root: File): Boolean {
        val rootPath = root.path
        val targetPath = target.path
        if (targetPath == rootPath) return true
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        return targetPath.startsWith(prefix)
    }

    private fun toRelativePath(canonicalRoot: File, canonicalTarget: File): String {
        if (canonicalTarget == canonicalRoot) return ""
        return canonicalRoot.toPath()
            .relativize(canonicalTarget.toPath())
            .toString()
            .replace('\\', '/')
    }

    private fun isIgnoredDirectory(name: String): Boolean =
        ignoredDirectoryNames.contains(name.lowercase(Locale.ROOT)) ||
            ignoredDirectoryNames.contains(name)

    private fun extractExtension(fileName: String): String {
        val lastDot = fileName.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == fileName.lastIndex) return ""
        return fileName.substring(lastDot + 1).lowercase(Locale.ROOT)
    }

    private fun normalizeDisplayRelativePath(path: String): String {
        return path.trim()
            .replace('\\', '/')
            .trimStart('/')
    }

    private enum class RawOpKind {
        EQUAL,
        DELETE,
        INSERT,
    }

    private data class RawDiffOp(
        val kind: RawOpKind,
        val oldLineNumber: Int?,
        val newLineNumber: Int?,
        val text: String,
    )

    private fun buildRawEditScript(
        before: List<String>,
        after: List<String>,
    ): List<RawDiffOp> {
        var prefix = 0
        val minSize = min(before.size, after.size)
        while (prefix < minSize && before[prefix] == after[prefix]) {
            prefix++
        }

        var suffix = 0
        val maxSuffix = min(before.size - prefix, after.size - prefix)
        while (suffix < maxSuffix && before[before.size - 1 - suffix] == after[after.size - 1 - suffix]) {
            suffix++
        }

        val midBefore = before.subList(prefix, before.size - suffix)
        val midAfter = after.subList(prefix, after.size - suffix)

        val ops = ArrayList<RawDiffOp>(before.size + after.size)

        // Common prefix
        for (i in 0 until prefix) {
            ops.add(RawDiffOp(RawOpKind.EQUAL, i + 1, i + 1, before[i]))
        }

        // Middle diff via LCS DP (with OOM-safe fallback for enormous completely rewritten files)
        val m = midBefore.size
        val n = midAfter.size
        if (m == 0) {
            for (j in 0 until n) {
                ops.add(RawDiffOp(RawOpKind.INSERT, null, prefix + j + 1, midAfter[j]))
            }
        } else if (n == 0) {
            for (i in 0 until m) {
                ops.add(RawDiffOp(RawOpKind.DELETE, prefix + i + 1, null, midBefore[i]))
            }
        } else if (m.toLong() * n.toLong() <= MAX_LCS_CELLS) {
            appendLcsMiddleOps(ops, midBefore, midAfter, prefix)
        } else {
            for (i in 0 until m) {
                ops.add(RawDiffOp(RawOpKind.DELETE, prefix + i + 1, null, midBefore[i]))
            }
            for (j in 0 until n) {
                ops.add(RawDiffOp(RawOpKind.INSERT, null, prefix + j + 1, midAfter[j]))
            }
        }

        // Common suffix
        val oldSuffixStart = before.size - suffix
        val newSuffixStart = after.size - suffix
        for (k in 0 until suffix) {
            ops.add(
                RawDiffOp(
                    kind = RawOpKind.EQUAL,
                    oldLineNumber = oldSuffixStart + k + 1,
                    newLineNumber = newSuffixStart + k + 1,
                    text = before[oldSuffixStart + k],
                ),
            )
        }

        return ops
    }

    private fun appendLcsMiddleOps(
        out: MutableList<RawDiffOp>,
        midBefore: List<String>,
        midAfter: List<String>,
        baseOffset: Int,
    ) {
        val m = midBefore.size
        val n = midAfter.size
        val cols = n + 1
        val dp = IntArray((m + 1) * cols)

        for (i in m - 1 downTo 0) {
            val rowOffset = i * cols
            val nextRowOffset = (i + 1) * cols
            val aLine = midBefore[i]
            for (j in n - 1 downTo 0) {
                dp[rowOffset + j] = if (aLine == midAfter[j]) {
                    dp[nextRowOffset + j + 1] + 1
                } else {
                    max(dp[nextRowOffset + j], dp[rowOffset + j + 1])
                }
            }
        }

        var i = 0
        var j = 0
        while (i < m && j < n) {
            if (midBefore[i] == midAfter[j]) {
                out.add(
                    RawDiffOp(
                        kind = RawOpKind.EQUAL,
                        oldLineNumber = baseOffset + i + 1,
                        newLineNumber = baseOffset + j + 1,
                        text = midBefore[i],
                    ),
                )
                i++
                j++
            } else if (dp[(i + 1) * cols + j] >= dp[i * cols + j + 1]) {
                out.add(
                    RawDiffOp(
                        kind = RawOpKind.DELETE,
                        oldLineNumber = baseOffset + i + 1,
                        newLineNumber = null,
                        text = midBefore[i],
                    ),
                )
                i++
            } else {
                out.add(
                    RawDiffOp(
                        kind = RawOpKind.INSERT,
                        oldLineNumber = null,
                        newLineNumber = baseOffset + j + 1,
                        text = midAfter[j],
                    ),
                )
                j++
            }
        }
        while (i < m) {
            out.add(
                RawDiffOp(
                    kind = RawOpKind.DELETE,
                    oldLineNumber = baseOffset + i + 1,
                    newLineNumber = null,
                    text = midBefore[i],
                ),
            )
            i++
        }
        while (j < n) {
            out.add(
                RawDiffOp(
                    kind = RawOpKind.INSERT,
                    oldLineNumber = null,
                    newLineNumber = baseOffset + j + 1,
                    text = midAfter[j],
                ),
            )
            j++
        }
    }

    private fun buildUnifiedHunkLines(
        ops: List<RawDiffOp>,
        contextLines: Int,
    ): List<DiffLine> {
        val changeIndices = ArrayList<Int>()
        for (idx in ops.indices) {
            if (ops[idx].kind != RawOpKind.EQUAL) {
                changeIndices.add(idx)
            }
        }
        if (changeIndices.isEmpty()) return emptyList()

        // Group change indices into merged [start, end] inclusive windows
        val ranges = ArrayList<IntRange>()
        var rangeStart = (changeIndices[0] - contextLines).coerceAtLeast(0)
        var rangeEnd = (changeIndices[0] + contextLines).coerceAtMost(ops.lastIndex)

        for (k in 1 until changeIndices.size) {
            val nextStart = (changeIndices[k] - contextLines).coerceAtLeast(0)
            val nextEnd = (changeIndices[k] + contextLines).coerceAtMost(ops.lastIndex)
            if (nextStart <= rangeEnd + 1) {
                rangeEnd = max(rangeEnd, nextEnd)
            } else {
                ranges.add(rangeStart..rangeEnd)
                rangeStart = nextStart
                rangeEnd = nextEnd
            }
        }
        ranges.add(rangeStart..rangeEnd)

        val output = ArrayList<DiffLine>()
        for (range in ranges) {
            var oldCount = 0
            var newCount = 0
            var firstOldLine: Int? = null
            var firstNewLine: Int? = null

            for (idx in range) {
                val op = ops[idx]
                if (op.oldLineNumber != null) {
                    if (firstOldLine == null) firstOldLine = op.oldLineNumber
                    oldCount++
                }
                if (op.newLineNumber != null) {
                    if (firstNewLine == null) firstNewLine = op.newLineNumber
                    newCount++
                }
            }

            val oldStart = if (oldCount == 0) 0 else (firstOldLine ?: 1)
            val newStart = if (newCount == 0) 0 else (firstNewLine ?: 1)

            output.add(
                DiffLine(
                    kind = DiffLineKind.HUNK_HEADER,
                    oldLineNumber = null,
                    newLineNumber = null,
                    text = "@@ -$oldStart,$oldCount +$newStart,$newCount @@",
                ),
            )

            for (idx in range) {
                val op = ops[idx]
                val kind = when (op.kind) {
                    RawOpKind.EQUAL -> DiffLineKind.CONTEXT
                    RawOpKind.DELETE -> DiffLineKind.REMOVED
                    RawOpKind.INSERT -> DiffLineKind.ADDED
                }
                output.add(
                    DiffLine(
                        kind = kind,
                        oldLineNumber = op.oldLineNumber,
                        newLineNumber = op.newLineNumber,
                        text = op.text,
                    ),
                )
            }
        }

        return output
    }

    companion object {
        const val BINARY_PROBE_BYTES: Int = 4_096
        const val CONTEXT_LINES: Int = 3
        private const val MAX_LCS_CELLS: Long = 4_000_000L
        private const val MAX_SCAN_FILES: Int = 1_000

        val DEFAULT_IGNORED_DIRECTORIES: Set<String> = setOf(
            ".git",
            "build",
            ".gradle",
            "node_modules",
            ".idea",
            ".agy-trash",
            "__pycache__",
            ".venv",
            ".next",
            "dist",
            "target",
        )

        val ARTIFACT_EXTENSION_MIMES: Map<String, String> = mapOf(
            "html" to "text/html",
            "htm" to "text/html",
            "md" to "text/markdown",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "webp" to "image/webp",
            "pdf" to "application/pdf",
            "json" to "application/json",
            "csv" to "text/csv",
        )

        internal fun readUpToBytes(file: File, maxBytes: Int): ByteArray {
            val expected = min(file.length().coerceAtLeast(0L), maxBytes.toLong()).toInt()
            val buffer = ByteArray(expected)
            if (expected == 0) return buffer
            var offset = 0
            FileInputStream(file).use { input ->
                while (offset < expected) {
                    val read = input.read(buffer, offset, expected - offset)
                    if (read <= 0) break
                    offset += read
                }
            }
            return if (offset == buffer.size) buffer else buffer.copyOf(offset)
        }

        internal fun containsBinaryNullByte(bytes: ByteArray, probeLimit: Int = BINARY_PROBE_BYTES): Boolean {
            val limit = min(bytes.size, probeLimit)
            for (i in 0 until limit) {
                if (bytes[i] == 0.toByte()) return true
            }
            return false
        }

        /**
         * Avoids slicing in the middle of a multi-byte UTF-8 character when truncating raw bytes.
         */
        internal fun trimIncompleteUtf8Tail(bytes: ByteArray, length: Int): Int {
            if (length <= 0) return 0
            var idx = length - 1
            var continuationCount = 0
            while (idx >= 0 && continuationCount < 3 && (bytes[idx].toInt() and 0xC0) == 0x80) {
                continuationCount++
                idx--
            }
            if (idx < 0) return length
            val leadByte = bytes[idx].toInt() and 0xFF
            val expectedSeqLen = when {
                (leadByte and 0x80) == 0 -> 1
                (leadByte and 0xE0) == 0xC0 -> 2
                (leadByte and 0xF0) == 0xE0 -> 3
                (leadByte and 0xF8) == 0xF0 -> 4
                else -> 1
            }
            val actualSeqLen = length - idx
            return if (actualSeqLen < expectedSeqLen) idx else length
        }

        /**
         * Splits text into logical lines using POSIX/Git semantics (`\r\n` / `\r` normalized to
         * `\n`, single trailing newline stripped so `"a\nb\n"` yields `["a", "b"]`).
         */
        internal fun splitLines(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            val withoutTrailingNewline = if (normalized.endsWith("\n")) {
                normalized.dropLast(1)
            } else {
                normalized
            }
            return withoutTrailingNewline.split('\n')
        }
    }
}
