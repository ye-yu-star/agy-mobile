package com.agymobile.runtime

import com.agymobile.contract.AttachmentKind
import com.agymobile.contract.AttachmentStager
import com.agymobile.contract.StagedAttachment
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/**
 * Safely stages user-selected images, documents, and code files into
 * `<workspaceRoot>/.agy-attachments/<safeName>` with traversal-proof filename sanitization,
 * 20 MiB per-file cap, atomic file writes, and structured prompt prefix generation for `libagy.so`.
 *
 * Implemented with zero regular expressions for strict Android ART ICU4C safety.
 */
class AttachmentStagingManager(
    private val maxFileSizeBytes: Long = DEFAULT_MAX_FILE_SIZE_BYTES,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) : AttachmentStager {

    init {
        require(maxFileSizeBytes > 0L) { "maxFileSizeBytes must be positive, got $maxFileSizeBytes" }
    }

    override fun stageBytes(
        workspaceRoot: File,
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedAttachment> = runCatching {
        if (bytes.size.toLong() > maxFileSizeBytes) {
            throw IllegalArgumentException(
                "Attachment '${displayName.ifBlank { "unnamed" }}' exceeds maximum allowed size " +
                    "(${formatFileSize(bytes.size.toLong())} > ${formatFileSize(maxFileSizeBytes)}).",
            )
        }

        val canonicalRoot = workspaceRoot.canonicalFile
        if (canonicalRoot.exists() && !canonicalRoot.isDirectory) {
            throw IOException("Workspace root is not a directory: '${canonicalRoot.path}'")
        }
        if (!canonicalRoot.exists() && !canonicalRoot.mkdirs() && !canonicalRoot.exists()) {
            throw IOException("Unable to create workspace root directory: '${canonicalRoot.path}'")
        }

        val attachmentsDir = File(canonicalRoot, ATTACHMENTS_DIR_NAME)
        if (attachmentsDir.exists() && !attachmentsDir.isDirectory) {
            throw IOException("Attachments staging path is not a directory: '${attachmentsDir.path}'")
        }
        if (!attachmentsDir.exists() && !attachmentsDir.mkdirs() && !attachmentsDir.exists()) {
            throw IOException("Unable to create attachments directory: '${attachmentsDir.path}'")
        }

        val canonicalAttachmentsDir = attachmentsDir.canonicalFile
        if (!isContainedIn(canonicalAttachmentsDir, canonicalRoot)) {
            throw SecurityException("Attachments directory escapes workspace root.")
        }

        val normalizedMime = mimeType.trim().ifEmpty { DEFAULT_MIME_TYPE }
        val attachmentId = idGenerator().trim().ifEmpty { UUID.randomUUID().toString() }
        val shortToken = sanitizeToken(attachmentId).take(8).ifEmpty { "att" }
        val cleanDisplayName = sanitizeDisplayName(displayName, normalizedMime)
        val safeFileName = "${shortToken}_$cleanDisplayName"

        val targetFile = File(canonicalAttachmentsDir, safeFileName)
        val canonicalTarget = targetFile.canonicalFile
        if (!isContainedIn(canonicalTarget, canonicalAttachmentsDir) ||
            canonicalTarget.parentFile != canonicalAttachmentsDir
        ) {
            throw SecurityException("Staged attachment path escapes '$ATTACHMENTS_DIR_NAME': '$displayName'")
        }

        writeBytesAtomically(canonicalTarget, bytes)

        val kind = classifyKind(cleanDisplayName, normalizedMime)
        val relativeWorkspacePath = "$ATTACHMENTS_DIR_NAME/$safeFileName"

        StagedAttachment(
            id = attachmentId,
            displayName = cleanDisplayName,
            relativeWorkspacePath = relativeWorkspacePath,
            absolutePath = canonicalTarget.path,
            mimeType = normalizedMime,
            sizeBytes = bytes.size.toLong(),
            kind = kind,
        )
    }

    override fun removeAttachment(attachment: StagedAttachment): Boolean {
        val rawPath = attachment.absolutePath.trim()
        if (rawPath.isEmpty() || rawPath.contains('\u0000')) return false

        val target = runCatching { File(rawPath).canonicalFile }.getOrNull() ?: return false
        val parent = target.parentFile ?: return false
        if (parent.name != ATTACHMENTS_DIR_NAME) {
            return false
        }
        if (!target.exists() || !target.isFile) {
            return false
        }
        return runCatching { target.delete() }.getOrDefault(false)
    }

    override fun buildPromptPrefix(attachments: List<StagedAttachment>): String {
        if (attachments.isEmpty()) return ""
        return buildString {
            appendLine("[Attached Workspace Files]")
            attachments.forEachIndexed { index, item ->
                append(index + 1)
                append(". ")
                append(item.displayName)
                append(" (")
                append(item.kind.name)
                append(", ")
                append(item.mimeType)
                append(", ")
                append(formatFileSize(item.sizeBytes))
                appendLine(")")
                append("   - Workspace Path: ")
                appendLine(item.relativeWorkspacePath)
                append("   - Absolute Path: ")
                appendLine(item.absolutePath)
            }
            append("Please inspect the attached file(s) using the workspace paths above when answering.")
        }
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Attachment target has no parent directory.")
        val tmpFile = File(parent, "${target.name}.tmp")
        tmpFile.writeBytes(bytes)

        val moved = runCatching {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrElse {
            runCatching {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
        }

        if (!moved) {
            if (!tmpFile.renameTo(target)) {
                target.writeBytes(bytes)
                tmpFile.delete()
            }
        }
    }

    private fun isContainedIn(target: File, root: File): Boolean {
        val rootPath = root.path
        val targetPath = target.path
        if (targetPath == rootPath) return true
        val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
        return targetPath.startsWith(prefix)
    }

    companion object {
        const val ATTACHMENTS_DIR_NAME: String = ".agy-attachments"
        const val DEFAULT_MAX_FILE_SIZE_BYTES: Long = 20L * 1024L * 1024L
        private const val DEFAULT_MIME_TYPE: String = "application/octet-stream"
        private const val MAX_BASE_NAME_LENGTH: Int = 72
        private const val MAX_EXTENSION_LENGTH: Int = 16

        private val IMAGE_EXTENSIONS: Set<String> = setOf(
            "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "heic", "heif", "ico",
        )

        private val CODE_EXTENSIONS: Set<String> = setOf(
            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx",
            "c", "cc", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "php", "swift", "dart",
            "sh", "bash", "zsh", "ps1", "bat", "cmd",
            "json", "yaml", "yml", "toml", "xml", "html", "htm", "css", "scss", "sql",
            "gradle", "properties", "ini", "cfg", "env",
        )

        private val DOCUMENT_EXTENSIONS: Set<String> = setOf(
            "pdf", "md", "markdown", "txt", "csv", "tsv", "log",
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "rtf", "odt",
        )

        private val MIME_TO_DEFAULT_EXTENSION: Map<String, String> = mapOf(
            "image/png" to "png",
            "image/jpeg" to "jpg",
            "image/webp" to "webp",
            "image/gif" to "gif",
            "application/pdf" to "pdf",
            "application/json" to "json",
            "text/plain" to "txt",
            "text/markdown" to "md",
            "text/csv" to "csv",
            "text/html" to "html",
        )

        internal fun sanitizeDisplayName(rawName: String, mimeType: String): String {
            val noNull = rawName.replace("\u0000", "").trim()
            val lastSlash = maxOf(noNull.lastIndexOf('/'), noNull.lastIndexOf('\\'))
            val baseOnly = if (lastSlash >= 0) noNull.substring(lastSlash + 1) else noNull

            // Replace disallowed chars and strip any traversal sequences
            val cleanedBuilder = StringBuilder(baseOnly.length)
            var lastWasUnderscore = false
            for (ch in baseOnly) {
                val allowed = ch.isLetterOrDigit() || ch == '.' || ch == '-' || ch == '_'
                if (allowed) {
                    cleanedBuilder.append(ch)
                    lastWasUnderscore = (ch == '_')
                } else if (!lastWasUnderscore) {
                    cleanedBuilder.append('_')
                    lastWasUnderscore = true
                }
            }

            // Collapse any ".." runs so double dots can never appear
            var collapsed = cleanedBuilder.toString()
            while (collapsed.contains("..")) {
                collapsed = collapsed.replace("..", ".")
            }
            collapsed = collapsed.trim('.', '_', '-')

            if (collapsed.isEmpty()) {
                val inferredExt = MIME_TO_DEFAULT_EXTENSION[mimeType.lowercase(Locale.ROOT)]
                return if (inferredExt != null) "attachment.$inferredExt" else "attachment.bin"
            }

            val dotIdx = collapsed.lastIndexOf('.')
            if (dotIdx in 1 until collapsed.lastIndex) {
                val stem = collapsed.substring(0, dotIdx)
                    .trim('.', '_', '-')
                    .take(MAX_BASE_NAME_LENGTH)
                    .ifEmpty { "attachment" }
                val ext = collapsed.substring(dotIdx + 1)
                    .filter { it.isLetterOrDigit() }
                    .take(MAX_EXTENSION_LENGTH)
                    .lowercase(Locale.ROOT)
                return if (ext.isNotEmpty()) "$stem.$ext" else stem
            }

            val stemOnly = collapsed.replace(".", "_")
                .trim('_', '-')
                .take(MAX_BASE_NAME_LENGTH)
                .ifEmpty { "attachment" }
            val inferredExt = MIME_TO_DEFAULT_EXTENSION[mimeType.lowercase(Locale.ROOT)]
            return if (inferredExt != null) "$stemOnly.$inferredExt" else stemOnly
        }

        internal fun classifyKind(fileName: String, mimeType: String): AttachmentKind {
            val lowerMime = mimeType.trim().lowercase(Locale.ROOT)
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .takeIf { fileName.contains('.') }
                .orEmpty()

            if (lowerMime.startsWith("image/") || ext in IMAGE_EXTENSIONS) {
                return AttachmentKind.IMAGE
            }
            if (ext in CODE_EXTENSIONS ||
                lowerMime == "application/json" ||
                lowerMime == "application/xml" ||
                lowerMime == "text/javascript" ||
                lowerMime == "application/javascript" ||
                lowerMime.startsWith("text/x-")
            ) {
                return AttachmentKind.CODE
            }
            if (ext in DOCUMENT_EXTENSIONS ||
                lowerMime == "application/pdf" ||
                lowerMime.startsWith("text/")
            ) {
                return AttachmentKind.DOCUMENT
            }
            return AttachmentKind.OTHER
        }

        internal fun formatFileSize(sizeBytes: Long): String {
            val safe = sizeBytes.coerceAtLeast(0L)
            return when {
                safe < 1_024L -> "$safe B"
                safe < 1_024L * 1_024L -> String.format(Locale.ROOT, "%.1f KB", safe / 1_024.0)
                else -> String.format(Locale.ROOT, "%.2f MB", safe / (1_024.0 * 1_024.0))
            }
        }

        private fun sanitizeToken(raw: String): String =
            raw.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
    }
}
