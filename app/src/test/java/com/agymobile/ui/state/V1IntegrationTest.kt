package com.agymobile.ui.state

import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.AttachmentKind
import com.agymobile.contract.AuthManager
import com.agymobile.contract.AuthState
import com.agymobile.contract.AutomationTaskRecord
import com.agymobile.contract.AuxiliaryPaneType
import com.agymobile.contract.CustomizationKind
import com.agymobile.contract.CustomizationScope
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.IsolationPaths
import com.agymobile.contract.PathValidationResult
import com.agymobile.contract.PathViolationReason
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.WorkspaceProfile
import com.agymobile.contract.WorkspaceSandbox
import com.agymobile.runtime.AttachmentStagingManager
import com.agymobile.runtime.AutomationWorkManagerScheduler
import com.agymobile.runtime.AutomationWorkPlan
import com.agymobile.runtime.DefaultAutomationEngine
import com.agymobile.runtime.FileAutomationRepository
import com.agymobile.runtime.FileCustomizationAssetRepository
import com.agymobile.runtime.WorkspaceFileInspector
import com.agymobile.ui.components.SLASH_CATEGORY_COMMAND
import com.agymobile.ui.components.SLASH_CATEGORY_SKILL
import com.agymobile.ui.components.SLASH_CATEGORY_WORKFLOW
import com.agymobile.ui.components.WorkspaceInspectorTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class V1IntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `workspace inspector browses directories previews files computes diffs scans artifacts and quotes path to chat`() =
        runTest {
            val sandbox = V1StubWorkspaceSandbox(tempFolder.root)
            val workspaceDir = File(sandbox.activeWorkspace.value!!.rootPath)
            val srcDir = File(workspaceDir, "src").apply { mkdirs() }
            val mainKt = File(srcDir, "Main.kt").apply {
                writeText("fun main() {\n    println(\"v1\")\n}\n")
            }
            val readmeMd = File(workspaceDir, "README.md").apply {
                writeText("# Agy Mobile\nInitial readme.\n")
            }
            File(workspaceDir, "binary.bin").writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x7F))

            val inspector = WorkspaceFileInspector(workspaceRootProvider = { workspaceDir })
            val vm = createViewModel(
                testScope = this,
                workspaceSandbox = sandbox,
                workspaceFileInspector = inspector,
            )
            advanceUntilIdle()

            // Open inspector pane (FILES tab -> AuxiliaryPaneType.FILES_CHANGED)
            vm.openWorkspaceInspectorPane(WorkspaceInspectorTab.FILES)
            advanceUntilIdle()

            assertEquals(AuxiliaryPaneType.FILES_CHANGED, vm.uiState.value.activeAuxiliaryPane)
            assertEquals(WorkspaceInspectorTab.FILES, vm.uiState.value.workspaceInspectorTab)
            assertEquals("", vm.uiState.value.workspaceInspectorCurrentDir)
            assertTrue(vm.uiState.value.workspaceInspectorFiles.any { it.name == "src" && it.isDirectory })
            assertTrue(vm.uiState.value.workspaceInspectorFiles.any { it.name == "README.md" && !it.isDirectory })

            // Navigate into src/ and preview Main.kt
            vm.navigateWorkspaceDir("src")
            advanceUntilIdle()
            assertEquals("src", vm.uiState.value.workspaceInspectorCurrentDir)
            assertEquals(listOf("Main.kt"), vm.uiState.value.workspaceInspectorFiles.map { it.name })

            vm.openWorkspaceFilePreview("src/Main.kt")
            advanceUntilIdle()
            val preview = vm.uiState.value.workspaceInspectorPreview
            assertNotNull(preview)
            assertEquals("src/Main.kt", preview!!.relativePath)
            assertFalse(preview.isBinary)
            assertTrue(preview.content.contains("println(\"v1\")"))

            vm.closeWorkspaceFilePreview()
            assertNull(vm.uiState.value.workspaceInspectorPreview)

            // Binary file is detected safely with empty text content
            vm.openWorkspaceFilePreview("binary.bin")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.workspaceInspectorPreview!!.isBinary)
            assertEquals("", vm.uiState.value.workspaceInspectorPreview!!.content)
            vm.closeWorkspaceFilePreview()

            // Mutate workspace after baseline capture: modify Main.kt, add HTML artifact
            mainKt.writeText("fun main() {\n    println(\"v1.0.0-rc1\")\n    println(\"ready\")\n}\n")
            File(workspaceDir, "report.html").writeText("<html><body>OK</body></html>")
            readmeMd.delete()

            // Refresh diffs
            vm.selectWorkspaceInspectorTab(WorkspaceInspectorTab.DIFF)
            advanceUntilIdle()
            val diffs = vm.uiState.value.workspaceInspectorDiffs
            val mainDiff = diffs.firstOrNull { it.relativePath == "src/Main.kt" }
            assertNotNull("Expected unified diff for src/Main.kt", mainDiff)
            assertTrue(mainDiff!!.addedLines >= 2)
            assertTrue(mainDiff.removedLines >= 1)
            assertTrue(diffs.any { it.relativePath == "report.html" && it.isNewFile })
            assertTrue(diffs.any { it.relativePath == "README.md" && it.removedLines >= 2 })

            // Refresh artifacts (ARTIFACTS tab -> AuxiliaryPaneType.ARTIFACTS)
            vm.selectWorkspaceInspectorTab(WorkspaceInspectorTab.ARTIFACTS)
            advanceUntilIdle()
            assertEquals(AuxiliaryPaneType.ARTIFACTS, vm.uiState.value.activeAuxiliaryPane)
            val artifacts = vm.uiState.value.workspaceInspectorArtifacts
            assertTrue(artifacts.any { it.relativePath == "report.html" && it.mimeHint == "text/html" })

            // Quote file path into chat composer and close inspector pane
            vm.onComposerInputChange("Please inspect")
            vm.quoteWorkspacePathToChat("src/Main.kt")
            assertEquals(AuxiliaryPaneType.NONE, vm.uiState.value.activeAuxiliaryPane)
            assertEquals(AgyNavTab.CHAT, vm.uiState.value.selectedTab)
            assertEquals("Please inspect @src/Main.kt ", vm.uiState.value.composerInput)
        }

    @Test
    fun `attachments stage into workspace inject prompt prefix on send and clear after success`() =
        runTest {
            val sandbox = V1StubWorkspaceSandbox(tempFolder.root)
            val workspaceDir = File(sandbox.activeWorkspace.value!!.rootPath)
            val processManager = V1RecordingProcessManager()
            val stager = AttachmentStagingManager()

            val vm = createViewModel(
                testScope = this,
                processManager = processManager,
                workspaceSandbox = sandbox,
                attachmentStager = stager,
            )
            advanceUntilIdle()

            // Stage an image and a markdown note
            vm.stageAttachmentBytes(
                displayName = "screenshot.png",
                mimeType = "image/png",
                bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
            )
            vm.stageAttachmentBytes(
                displayName = "notes.md",
                mimeType = "text/markdown",
                bytes = "# Notes\nHello".toByteArray(),
            )
            advanceUntilIdle()

            assertEquals(2, vm.uiState.value.stagedAttachments.size)
            val firstAtt = vm.uiState.value.stagedAttachments[0]
            val secondAtt = vm.uiState.value.stagedAttachments[1]
            assertEquals(AttachmentKind.IMAGE, firstAtt.kind)
            assertEquals(AttachmentKind.DOCUMENT, secondAtt.kind)
            assertTrue(File(firstAtt.absolutePath).isFile)
            assertTrue(File(secondAtt.absolutePath).isFile)

            // Remove second attachment removes UI state and disk file
            vm.removeStagedAttachment(secondAtt.id)
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.stagedAttachments.size)
            assertFalse(File(secondAtt.absolutePath).exists())

            // Send message -> engine receives structured prefix + user text; UI staged list cleared
            vm.onComposerInputChange("Analyze this screenshot")
            vm.sendMessage()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.stagedAttachments.isEmpty())
            assertEquals(1, processManager.writtenStdinLines.size)
            val sentPayload = processManager.writtenStdinLines.single()
            assertTrue(
                "Expected attachment prefix in sent NDJSON: $sentPayload",
                sentPayload.contains("[Attached Workspace Files]"),
            )
            assertTrue(
                "Expected staged relative path in sent NDJSON: $sentPayload",
                sentPayload.contains(firstAtt.relativeWorkspacePath),
            )
            assertTrue(
                "Expected user text in sent NDJSON: $sentPayload",
                sentPayload.contains("Analyze this screenshot"),
            )
            // Disk file stays intact so libagy.so can read it during the active turn
            assertTrue(File(firstAtt.absolutePath).isFile)

            // Stage another attachment and verify clearStagedAttachments removes UI + disk file
            vm.stageAttachmentBytes(
                displayName = "temp.txt",
                mimeType = "text/plain",
                bytes = "temp".toByteArray(),
            )
            advanceUntilIdle()
            val tempAtt = vm.uiState.value.stagedAttachments.single()
            assertTrue(File(tempAtt.absolutePath).isFile)
            vm.clearStagedAttachments()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.stagedAttachments.isEmpty())
            assertFalse(File(tempAtt.absolutePath).exists())
        }

    @Test
    fun `slash suggestions aggregate builtin commands with enabled custom skills and workflows only`() =
        runTest {
            val sandbox = V1StubWorkspaceSandbox(tempFolder.root)
            val globalGeminiDir = File(sandbox.isolationPaths().homeDir, ".gemini")
            val workspaceDir = File(sandbox.activeWorkspace.value!!.rootPath)
            val assetRepo = FileCustomizationAssetRepository(
                globalRootDir = globalGeminiDir,
                workspaceRootDirProvider = { workspaceDir },
                clock = { 1_737_000_000_000L },
            )

            val vm = createViewModel(
                testScope = this,
                workspaceSandbox = sandbox,
                customizationAssetRepository = assetRepo,
            )
            advanceUntilIdle()

            // Built-in commands present initially
            val initialCommands = vm.uiState.value.slashSuggestions.map { it.command }
            assertTrue(initialCommands.containsAll(listOf("/clear", "/compact", "/projects", "/resume", "/plan")))
            assertTrue(vm.uiState.value.slashSuggestions.all { it.category == SLASH_CATEGORY_COMMAND })

            // Add enabled Skill, enabled Workflow, and enabled Rule
            val skill = vm.saveCustomizationAsset(
                name = "code-audit",
                kind = CustomizationKind.SKILL,
                scope = CustomizationScope.GLOBAL,
                description = "Audit Kotlin code quality",
                content = "# Code Audit",
                enabled = true,
            ).getOrThrow()

            val workflow = vm.saveCustomizationAsset(
                name = "release-check",
                kind = CustomizationKind.WORKFLOW,
                scope = CustomizationScope.WORKSPACE,
                description = "Run release checklist",
                content = "# Release Check",
                enabled = true,
            ).getOrThrow()

            vm.saveCustomizationAsset(
                name = "always-on-rule",
                kind = CustomizationKind.RULE,
                scope = CustomizationScope.GLOBAL,
                description = "Persistent coding rule",
                content = "# Always On",
                enabled = true,
            ).getOrThrow()

            val afterSave = vm.uiState.value.slashSuggestions
            assertTrue(afterSave.any { it.command == "/code-audit" && it.category == SLASH_CATEGORY_SKILL })
            assertTrue(afterSave.any { it.command == "/release-check" && it.category == SLASH_CATEGORY_WORKFLOW })
            assertFalse("Rules must not appear in slash suggestions", afterSave.any { it.command == "/always-on-rule" })

            // Disabling a skill removes it from slash suggestions
            vm.toggleCustomizationAsset(skill.id, enabled = false).getOrThrow()
            assertFalse(vm.uiState.value.slashSuggestions.any { it.command == "/code-audit" })
            assertTrue(vm.uiState.value.slashSuggestions.any { it.command == "/release-check" })

            // Re-enabling restores it; deleting workflow removes it
            vm.toggleCustomizationAsset(skill.id, enabled = true).getOrThrow()
            assertTrue(vm.uiState.value.slashSuggestions.any { it.command == "/code-audit" })

            assertTrue(vm.deleteCustomizationAsset(workflow.id))
            assertFalse(vm.uiState.value.slashSuggestions.any { it.command == "/release-check" })
        }

    @Test
    fun `automation upsert toggle and delete invoke WorkManager schedule and cancel sync hooks`() =
        runTest {
            val sandbox = V1StubWorkspaceSandbox(tempFolder.root)
            val fixedNow = 1_750_000_000_000L
            val utc = ZoneId.of("UTC")
            val autoRepo = FileAutomationRepository(
                storageFile = File(tempFolder.root, "automation.json"),
                clock = { fixedNow },
                zoneId = utc,
            )
            val autoEngine = DefaultAutomationEngine(
                repository = autoRepo,
                promptExecutor = { Result.success("ok") },
                scope = backgroundScope,
                checkIntervalMs = 60_000L,
                clock = { fixedNow },
                zoneId = utc,
            )

            val scheduledTasks = mutableListOf<AutomationTaskRecord>()
            val cancelledTaskIds = mutableListOf<String>()

            val vm = createViewModel(
                testScope = this,
                workspaceSandbox = sandbox,
                automationEngine = autoEngine,
                onAutomationScheduleSync = { task -> scheduledTasks += task },
                onAutomationScheduleCancel = { taskId -> cancelledTaskIds += taskId },
            )
            advanceUntilIdle()

            // 1. Upsert enabled task -> sync hook called & planTaskWork yields Enqueue
            val saved = vm.upsertAutomationTask(
                AutomationTaskRecord(
                    id = "auto-v1-check",
                    name = "Daily Build Check",
                    cronExpression = "0 9 * * *",
                    prompt = "Verify build status",
                    enabled = true,
                ),
            ).getOrThrow()

            assertEquals(1, scheduledTasks.size)
            assertEquals("auto-v1-check", scheduledTasks.last().id)
            assertTrue(cancelledTaskIds.isEmpty())
            val enqueuePlan = AutomationWorkManagerScheduler.planTaskWork(
                task = saved,
                nowEpochMs = fixedNow,
                zoneId = utc,
            )
            assertTrue(enqueuePlan is AutomationWorkPlan.Enqueue)

            // 2. Toggle disabled -> cancel hook called & planTaskWork yields Cancel
            val paused = vm.toggleAutomationTask(saved.id, enabled = false)
            assertNotNull(paused)
            assertFalse(paused!!.enabled)
            assertEquals(listOf("auto-v1-check"), cancelledTaskIds)
            val cancelPlan = AutomationWorkManagerScheduler.planTaskWork(
                task = paused,
                nowEpochMs = fixedNow,
                zoneId = utc,
            )
            assertTrue(cancelPlan is AutomationWorkPlan.Cancel)

            // 3. Toggle re-enabled -> schedule hook called again
            val resumed = vm.toggleAutomationTask(saved.id, enabled = true)
            assertNotNull(resumed)
            assertTrue(resumed!!.enabled)
            assertEquals(2, scheduledTasks.size)

            // 4. Delete -> cancel hook called
            assertTrue(vm.deleteAutomationTask(saved.id))
            assertEquals(listOf("auto-v1-check", "auto-v1-check"), cancelledTaskIds)

            autoEngine.stop()
        }

    private fun createViewModel(
        testScope: TestScope,
        processManager: AgyProcessManager = V1RecordingProcessManager(),
        workspaceSandbox: WorkspaceSandbox,
        workspaceFileInspector: WorkspaceFileInspector? = null,
        attachmentStager: AttachmentStagingManager? = null,
        customizationAssetRepository: FileCustomizationAssetRepository? = null,
        automationEngine: DefaultAutomationEngine? = null,
        onAutomationScheduleSync: ((AutomationTaskRecord) -> Unit)? = null,
        onAutomationScheduleCancel: ((String) -> Unit)? = null,
    ): AgyMainViewModel {
        val dispatcher = UnconfinedTestDispatcher(testScope.testScheduler)
        return AgyMainViewModel(
            processManager = processManager,
            authManager = V1StubAuthManager(),
            workspaceSandbox = workspaceSandbox,
            permissionGate = V1StubPermissionGate(),
            ioDispatcher = dispatcher,
            externalScope = CoroutineScope(testScope.backgroundScope.coroutineContext + dispatcher),
            automationEngine = automationEngine,
            customizationAssetRepository = customizationAssetRepository,
            workspaceFileInspector = workspaceFileInspector,
            attachmentStager = attachmentStager,
            onAutomationScheduleSync = onAutomationScheduleSync,
            onAutomationScheduleCancel = onAutomationScheduleCancel,
        )
    }
}

private class V1RecordingProcessManager : AgyProcessManager {
    private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
    override val state: StateFlow<AgyProcessState> = _state
    private val _stdoutLines = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val stdoutLines: Flow<String> = _stdoutLines.asSharedFlow()
    private val _stderrLines = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val stderrLines: Flow<String> = _stderrLines.asSharedFlow()

    val writtenStdinLines = mutableListOf<String>()

    override suspend fun startSession(config: AgyProcessConfig): Result<Unit> {
        _state.value = AgyProcessState.Running(
            pid = 4242L,
            conversationId = config.conversationId,
            startedAtEpochMs = 1_000L,
        )
        return Result.success(Unit)
    }

    override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> {
        writtenStdinLines += ndjsonLine
        return Result.success(Unit)
    }

    override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)

    override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)

    override suspend fun terminate(): Result<Unit> {
        _state.value = AgyProcessState.Idle
        return Result.success(Unit)
    }

    override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> =
        Result.success("{}")
}

private class V1StubAuthManager : AuthManager {
    override val authState: StateFlow<AuthState> = MutableStateFlow(AuthState.Unauthenticated)
    override suspend fun refreshStatus(): AuthState = authState.value
    override suspend fun startPkceLogin(): Result<String> = Result.failure(UnsupportedOperationException())
    override suspend fun submitPkceAuthorizationCode(codeOrRedirectUri: String): Result<AuthState> =
        Result.failure(UnsupportedOperationException())
    override suspend fun cancelPkceLogin() = Unit
    override suspend fun saveApiKey(apiKey: CharArray): Result<AuthState> =
        Result.failure(UnsupportedOperationException())
    override suspend fun clearCredentials(): Result<Unit> = Result.success(Unit)
    override suspend fun resolveLaunchEnv(): Map<String, String> = emptyMap()
}

private class V1StubWorkspaceSandbox(root: File) : WorkspaceSandbox {
    private val workspaceDir = File(root, "workspace").apply { mkdirs() }
    private val homeDir = File(root, "agy-home").apply { mkdirs() }
    private val tmpDir = File(root, "tmp").apply { mkdirs() }
    private val defaultProfile = WorkspaceProfile(
        id = "ws-v1",
        displayName = "V1 Test Workspace",
        rootPath = workspaceDir.canonicalPath,
        createdAtEpochMs = 1_000L,
        lastOpenedAtEpochMs = 1_000L,
    )
    override val activeWorkspace: StateFlow<WorkspaceProfile?> = MutableStateFlow(defaultProfile)
    override val workspaces: StateFlow<List<WorkspaceProfile>> = MutableStateFlow(listOf(defaultProfile))

    override fun isolationPaths(): IsolationPaths = IsolationPaths(
        homeDir = homeDir.canonicalPath,
        tmpDir = tmpDir.canonicalPath,
        geminiDir = File(homeDir, ".gemini").canonicalPath,
        appDataDir = "antigravity-cli",
        logsDir = File(homeDir, "logs").canonicalPath,
    )

    override suspend fun createOrSelectWorkspace(displayName: String, rootPath: String): Result<WorkspaceProfile> =
        Result.success(defaultProfile)

    override fun validatePath(candidatePath: String, workspaceRoot: String): PathValidationResult {
        val canonical = File(candidatePath).canonicalFile
        val rootCanonical = File(workspaceRoot).canonicalFile
        return if (canonical.path == rootCanonical.path ||
            canonical.path.startsWith(rootCanonical.path + File.separator)
        ) {
            val rel = canonical.relativeTo(rootCanonical).path.replace('\\', '/')
            PathValidationResult.Allowed(
                canonicalPath = canonical.path,
                relativePath = if (rel == ".") "" else rel,
            )
        } else {
            PathValidationResult.Denied(candidatePath, PathViolationReason.PATH_TRAVERSAL_DETECTED)
        }
    }

    override fun validateCommandCwd(candidateCwd: String, workspaceRoot: String): PathValidationResult =
        validatePath(candidateCwd, workspaceRoot)

    override fun buildIsolatedEnvironment(baseEnv: Map<String, String>): Map<String, String> = baseEnv
}

private class V1StubPermissionGate : PermissionGate {
    override val pendingRequests: StateFlow<List<PermissionRequest>> = MutableStateFlow(emptyList())
    override val sessionRules: StateFlow<List<SessionPermissionRule>> = MutableStateFlow(emptyList())
    override val auditTrail: StateFlow<List<PermissionAuditRecord>> = MutableStateFlow(emptyList())

    override fun evaluatePolicy(
        operationType: HighRiskOperationType,
        targetResource: String,
    ): PermissionPolicyEvaluation = PermissionPolicyEvaluation.REQUIRE_USER_PROMPT

    override suspend fun requestApproval(request: PermissionRequest): PermissionDecision =
        PermissionDecision(request.requestId, approved = true, PermissionDecisionScope.ALLOW_ONCE, 0L)

    override suspend fun submitDecision(decision: PermissionDecision) = Unit

    override suspend fun clearSessionRules() = Unit
}
