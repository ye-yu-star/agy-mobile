package com.agymobile.runtime

import android.content.Context
import com.agymobile.contract.WorkspacePermissionMode
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Result of initializing (or validating) the built-in default workspace.
 */
data class DefaultWorkspaceInitResult(
    val rootPath: String,
    val manifestPath: String,
    val readmePath: String,
    val notesDirPath: String,
    val createdFresh: Boolean,
)

/**
 * Creates an out-of-the-box default workspace under `filesDir/workspaces/default` on first launch
 * so the app never enters the workspace view with an empty/uninitialized root.
 *
 * The built-in workspace contains:
 * - `README.md` (human-readable overview)
 * - `.agy-workspace.json` (machine-readable manifest)
 * - `notes/` (empty example directory)
 *
 * Initialization is idempotent: every file/directory is only written when missing, so user edits
 * are never clobbered on subsequent launches.
 */
class DefaultWorkspaceInitializer(
    private val filesDir: File,
) {
    constructor(context: Context) : this(context.filesDir)

    private val workspacesRoot: File = File(filesDir, WORKSPACES_DIR_NAME)
    private val defaultRoot: File = File(workspacesRoot, DEFAULT_WORKSPACE_ID)

    val workspacesRootPath: String
        get() = workspacesRoot.absolutePath

    val defaultWorkspaceRootPath: String
        get() = defaultRoot.absolutePath

    /**
     * Ensures the built-in default workspace exists. Never follows symlinks when resolving paths.
     */
    fun ensureDefaultWorkspace(): Result<DefaultWorkspaceInitResult> = runCatching {
        if (!workspacesRoot.exists() && !workspacesRoot.mkdirs() && !workspacesRoot.isDirectory) {
            throw IOException("Failed to create workspaces root '${workspacesRoot.absolutePath}'.")
        }
        if (!defaultRoot.exists() && !defaultRoot.mkdirs() && !defaultRoot.isDirectory) {
            throw IOException("Failed to create default workspace '${defaultRoot.absolutePath}'.")
        }

        val canonicalRoot = defaultRoot.canonicalFile.absolutePath
        val createdFresh = !File(canonicalRoot, MANIFEST_FILE_NAME).exists()

        val notesDir = File(canonicalRoot, NOTES_DIR_NAME)
        if (!notesDir.exists() && !notesDir.mkdirs() && !notesDir.isDirectory) {
            throw IOException("Failed to create notes directory '${notesDir.absolutePath}'.")
        }

        val readme = File(canonicalRoot, README_FILE_NAME)
        if (!readme.exists()) {
            writeTextAtomically(readme, DEFAULT_README_CONTENT)
        }

        val manifest = File(canonicalRoot, MANIFEST_FILE_NAME)
        if (!manifest.exists()) {
            writeTextAtomically(manifest, defaultManifestJson())
        }

        DefaultWorkspaceInitResult(
            rootPath = canonicalRoot,
            manifestPath = manifest.absolutePath,
            readmePath = readme.absolutePath,
            notesDirPath = notesDir.absolutePath,
            createdFresh = createdFresh,
        )
    }

    private fun writeTextAtomically(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp-${System.nanoTime()}")
        try {
            tmp.writeText(content, StandardCharsets.UTF_8)
            if (!tmp.renameTo(target) && !target.exists()) {
                throw IOException("Failed to finalize '${target.absolutePath}'.")
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun defaultManifestJson(): String = """
        {
          "id": "$DEFAULT_WORKSPACE_ID",
          "displayName": "默认工作区",
          "permissionMode": "${WorkspacePermissionMode.SANDBOX_STANDARD.name}",
          "generatedBy": "agy-mobile DefaultWorkspaceInitializer"
        }
    """.trimIndent()

    companion object {
        const val DEFAULT_WORKSPACE_ID: String = "default"
        const val WORKSPACES_DIR_NAME: String = "workspaces"
        const val MANIFEST_FILE_NAME: String = ".agy-workspace.json"
        const val README_FILE_NAME: String = "README.md"
        const val NOTES_DIR_NAME: String = "notes"

        val DEFAULT_README_CONTENT: String = """
            # 默认工作区

            这是 AGY Mobile 内置的开箱即用工作区。你可以在这里让 agy 创建、编辑和管理本地文件。

            - `notes/` 目录用于存放笔记与草稿。
            - 所有文件读写均经过沙箱路径校验，防止目录穿越与符号链接逃逸。
            - 你可以通过“工作区”界面新建命名工作区或切换当前活动工作区。

            开始使用：在对话中输入你的任务，或在工作区界面手动浏览/编辑文件。
        """.trimIndent()
    }
}
