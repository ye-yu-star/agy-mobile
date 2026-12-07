package com.agymobile.contract

import java.io.File

/**
 * v1.0.0-rc1 incremental contracts covering:
 * 1. Sandboxed workspace file tree browsing, safe file preview, unified line-level diffs,
 *    and generated artifact discovery ([WorkspaceInspector]).
 * 2. Multimodal / file attachment staging into `<workspaceRoot>/.agy-attachments/` and
 *    prompt context header formatting ([AttachmentStager]).
 *
 * Strictly additive: never modifies frozen Phase 1 / M1 / M2 / M3 / P2C contract files.
 */

/**
 * Single directory or file entry returned when browsing a sandboxed workspace tree.
 */
data class WorkspaceFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val extension: String = "",
)

/**
 * Safe text/binary preview of a single workspace file.
 *
 * When [isBinary] is `true`, [content] is empty so binary blobs are never rendered as garbled text.
 * When [isTruncated] is `true`, [content] reflects the safely truncated UTF-8 prefix up to `maxBytes`.
 */
data class WorkspaceFilePreview(
    val relativePath: String,
    val content: String,
    val isBinary: Boolean,
    val isTruncated: Boolean,
    val lineCount: Int,
    val sizeBytes: Long,
)

/**
 * Line classification within a unified diff hunk.
 */
enum class DiffLineKind {
    CONTEXT,
    ADDED,
    REMOVED,
    HUNK_HEADER,
}

/**
 * Single line inside a unified diff output.
 */
data class DiffLine(
    val kind: DiffLineKind,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val text: String,
)

/**
 * Line-level unified diff summary and hunk lines for a workspace file.
 */
data class WorkspaceFileDiff(
    val relativePath: String,
    val addedLines: Int,
    val removedLines: Int,
    val isNewFile: Boolean = false,
    val lines: List<DiffLine>,
)

/**
 * Discovered artifact file produced within the workspace (HTML, Markdown, images, PDF, JSON, CSV).
 */
data class WorkspaceArtifactEntry(
    val name: String,
    val relativePath: String,
    val mimeHint: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Sandboxed inspector for workspace directory trees, safe code previews, unified diffs,
 * and recently generated artifacts.
 */
interface WorkspaceInspector {
    fun listDirectory(relativeDir: String = ""): Result<List<WorkspaceFileEntry>>

    fun readFilePreview(
        relativePath: String,
        maxBytes: Int = DEFAULT_PREVIEW_MAX_BYTES,
    ): Result<WorkspaceFilePreview>

    fun computeUnifiedDiff(
        relativePath: String,
        beforeText: String,
        afterText: String,
    ): WorkspaceFileDiff

    fun scanChangedFiles(baselineSnapshots: Map<String, String>): List<WorkspaceFileDiff>

    fun scanArtifacts(maxResults: Int = DEFAULT_MAX_ARTIFACTS): List<WorkspaceArtifactEntry>

    companion object {
        const val DEFAULT_PREVIEW_MAX_BYTES: Int = 262_144
        const val DEFAULT_MAX_ARTIFACTS: Int = 60
    }
}

/**
 * High-level category for a staged chat attachment.
 */
enum class AttachmentKind {
    IMAGE,
    DOCUMENT,
    CODE,
    OTHER,
}

/**
 * Metadata for an attachment safely staged under `<workspaceRoot>/.agy-attachments/<safeName>`.
 */
data class StagedAttachment(
    val id: String,
    val displayName: String,
    val relativeWorkspacePath: String,
    val absolutePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: AttachmentKind,
)

/**
 * Stages user-selected images and files safely into the active workspace and formats
 * structured prompt prefixes consumable by `libagy.so`.
 */
interface AttachmentStager {
    fun stageBytes(
        workspaceRoot: File,
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedAttachment>

    fun removeAttachment(attachment: StagedAttachment): Boolean

    fun buildPromptPrefix(attachments: List<StagedAttachment>): String
}
