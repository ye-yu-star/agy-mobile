package com.agymobile.runtime

import com.agymobile.contract.HighRiskOperationType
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class WorkspaceTrashManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File
    private lateinit var workspaceDir: File
    private lateinit var outsideDir: File
    private val fakeClock = AtomicLong(1_700_000_000_000L)

    @Before
    fun setUp() {
        val dataRoot = tempFolder.newFolder("app-data")
        filesDir = File(dataRoot, "files").apply { mkdirs() }
        cacheDir = File(dataRoot, "cache").apply { mkdirs() }
        workspaceDir = File(filesDir, "workspaces/demo").apply { mkdirs() }
        outsideDir = tempFolder.newFolder("outside")
    }

    @Test
    fun `snapshotBeforeDelete writes manifest and undoBatch restores files cleanly`() = runTest {
        val trash = WorkspaceTrashManager(clock = { fakeClock.incrementAndGet() })
        val fileA = File(workspaceDir, "src/Main.kt").apply {
            parentFile?.mkdirs()
            writeText("fun main() = println(\"hello\")")
        }
        val fileB = File(workspaceDir, "README.md").apply {
            writeText("# Demo")
        }

        val manifest = trash.snapshotBeforeDelete(
            workspaceRoot = workspaceDir.absolutePath,
            relativePaths = listOf("src/Main.kt", "README.md"),
            reason = "Cleanup",
        ).getOrThrow()

        assertEquals(2, manifest.entries.size)
        assertTrue(File(workspaceDir, ".agy-trash/${manifest.batchId}/manifest.json").isFile)

        // Delete originals from workspace
        assertTrue(fileA.delete())
        assertTrue(fileB.delete())
        assertFalse(fileA.exists())
        assertFalse(fileB.exists())

        // List batches shows the new snapshot
        val batches = trash.listBatches(workspaceDir.absolutePath).getOrThrow()
        assertEquals(1, batches.size)
        assertEquals(manifest.batchId, batches.first().batchId)

        // One-click undo restores exact contents and removes consumed batch
        val undoResult = trash.undoBatch(workspaceDir.absolutePath, manifest.batchId).getOrThrow()
        assertEquals(setOf("src/Main.kt", "README.md"), undoResult.restoredPaths.toSet())
        assertEquals("fun main() = println(\"hello\")", fileA.readText())
        assertEquals("# Demo", fileB.readText())
        assertTrue(trash.listBatches(workspaceDir.absolutePath).getOrThrow().isEmpty())
    }

    @Test
    fun `WorkspaceSandboxManager automatically snapshots before overwrite and delete and supports undo`() = runTest {
        val trash = WorkspaceTrashManager(clock = { fakeClock.incrementAndGet() })
        val sandbox = WorkspaceSandboxManager(
            appFilesDir = filesDir,
            appCacheDir = cacheDir,
            permissionGate = AlwaysAllowPermissionGate(),
            trashManager = trash,
        )
        sandbox.createOrSelectWorkspace("Demo", workspaceDir.absolutePath).getOrThrow()

        // 1) Initial write creates file without trash batch; overwrite creates a snapshot batch
        sandbox.writeFile("notes/plan.md", "v1-content").getOrThrow()
        assertTrue(sandbox.listTrashBatches().getOrThrow().isEmpty())

        sandbox.writeFile("notes/plan.md", "v2-overwritten").getOrThrow()
        assertEquals("v2-overwritten", sandbox.readFile("notes/plan.md").getOrThrow())

        val afterOverwrite = sandbox.listTrashBatches().getOrThrow()
        assertEquals(1, afterOverwrite.size)
        assertEquals("notes/plan.md", afterOverwrite.first().entries.single().relativePath)

        // `.agy-trash` stays hidden from workspace root listing
        val listedRoot = sandbox.listDirectory(".").getOrThrow()
        assertFalse(listedRoot.any { it.name == WorkspaceTrashManager.TRASH_DIR_NAME })

        // Undo overwrite restores v1-content
        sandbox.undoTrashBatch(afterOverwrite.first().batchId).getOrThrow()
        assertEquals("v1-content", sandbox.readFile("notes/plan.md").getOrThrow())

        // 2) Delete creates a snapshot batch and undo restores the deleted file
        sandbox.deleteFile("notes/plan.md", reason = "User delete").getOrThrow()
        assertFalse(File(workspaceDir, "notes/plan.md").exists())

        val afterDelete = sandbox.listTrashBatches().getOrThrow()
        assertEquals(1, afterDelete.size)
        sandbox.undoTrashBatch(afterDelete.first().batchId).getOrThrow()
        assertEquals("v1-content", sandbox.readFile("notes/plan.md").getOrThrow())
    }

    @Test
    fun `undoBatch blocks path traversal in batchId and tampered manifest entries`() = runTest {
        val trash = WorkspaceTrashManager(clock = { fakeClock.incrementAndGet() })

        // 1) Unsafe batchId values are blocked
        for (badId in listOf("../outside", "..", ".", "a/b", "a\\b", "bad\u0000id")) {
            val res = trash.undoBatch(workspaceDir.absolutePath, badId)
            assertTrue("Expected failure for batchId='$badId'", res.isFailure)
            assertTrue(res.exceptionOrNull() is TrashSecurityException)
        }

        // 2) Tampered manifest with `../../outside/pwned.txt` is rejected before any file is written
        val evilBatchDir = File(workspaceDir, ".agy-trash/tampered-batch").apply { mkdirs() }
        File(evilBatchDir, "files").mkdirs()
        File(evilBatchDir, "manifest.json").writeText(
            """
            {
              "schemaVersion": 1,
              "batchId": "tampered-batch",
              "createdAtEpochMs": 1700000000001,
              "reason": "attack",
              "entries": [
                {
                  "relativePath": "../../outside/pwned.txt",
                  "sizeBytes": 4,
                  "isDirectory": false,
                  "deletedAtEpochMs": 1700000000001,
                  "reason": "attack"
                }
              ]
            }
            """.trimIndent(),
        )

        val traversalUndo = trash.undoBatch(workspaceDir.absolutePath, "tampered-batch")
        assertTrue(traversalUndo.isFailure)
        assertTrue(traversalUndo.exceptionOrNull() is TrashSecurityException)
        assertFalse(File(outsideDir, "pwned.txt").exists())

        // 3) Direct snapshot of traversal path or internal .agy-trash is rejected
        val snapTraversal = trash.snapshotBeforeDelete(workspaceDir.absolutePath, listOf("../outside/secret.txt"))
        assertTrue(snapTraversal.isFailure)
        assertTrue(snapTraversal.exceptionOrNull() is TrashSecurityException)

        val snapInternal = trash.snapshotBeforeDelete(workspaceDir.absolutePath, listOf(".agy-trash/tampered-batch/manifest.json"))
        assertTrue(snapInternal.isFailure)
        assertTrue(snapInternal.exceptionOrNull() is TrashSecurityException)
    }

    @Test
    fun `purgeOldBatches retains only the latest N batches`() = runTest {
        val trash = WorkspaceTrashManager(
            clock = { fakeClock.addAndGet(1_000L) },
            keepLatestOnSnapshot = 50,
        )
        val file = File(workspaceDir, "counter.txt")

        val createdIds = mutableListOf<String>()
        for (i in 1..5) {
            file.writeText("rev-$i")
            val batch = trash.snapshotBeforeDelete(
                workspaceRoot = workspaceDir.absolutePath,
                relativePaths = listOf("counter.txt"),
                reason = "rev-$i",
            ).getOrThrow()
            createdIds.add(batch.batchId)
        }

        assertEquals(5, trash.listBatches(workspaceDir.absolutePath).getOrThrow().size)

        val purged = trash.purgeOldBatches(workspaceDir.absolutePath, keepLatest = 2).getOrThrow()
        assertEquals(3, purged)

        val remaining = trash.listBatches(workspaceDir.absolutePath).getOrThrow()
        assertEquals(2, remaining.size)
        assertEquals(listOf(createdIds[4], createdIds[3]), remaining.map { it.batchId })
    }

    private class AlwaysAllowPermissionGate : PermissionGate {
        private val _pending = MutableStateFlow<List<PermissionRequest>>(emptyList())
        private val _rules = MutableStateFlow<List<SessionPermissionRule>>(emptyList())
        private val _audit = MutableStateFlow<List<PermissionAuditRecord>>(emptyList())

        override val pendingRequests: StateFlow<List<PermissionRequest>> = _pending.asStateFlow()
        override val sessionRules: StateFlow<List<SessionPermissionRule>> = _rules.asStateFlow()
        override val auditTrail: StateFlow<List<PermissionAuditRecord>> = _audit.asStateFlow()

        override fun evaluatePolicy(
            operationType: HighRiskOperationType,
            targetResource: String,
        ): PermissionPolicyEvaluation = PermissionPolicyEvaluation.ALLOW_IMMEDIATE

        override suspend fun requestApproval(request: PermissionRequest): PermissionDecision =
            PermissionDecision(
                requestId = request.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = System.currentTimeMillis(),
            )

        override suspend fun submitDecision(decision: PermissionDecision) = Unit
        override suspend fun clearSessionRules() = Unit
    }
}
