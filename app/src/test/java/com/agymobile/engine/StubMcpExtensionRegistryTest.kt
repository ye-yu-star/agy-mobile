package com.agymobile.engine

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.LocalMcpServerExtension
import com.agymobile.contract.McpExtensionKind
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StubMcpExtensionRegistryTest {

    @Test
    fun `registers Android SSH and Device stubs in disabled state by default`() = runTest {
        val gate = PermissionGateEngine()
        val registry = StubMcpExtensionRegistry(permissionGate = gate)

        val entries = registry.extensions.value
        assertEquals(2, entries.size)
        assertFalse(registry.isExtensionEnabled(McpExtensionKind.ANDROID_SSH))
        assertFalse(registry.isExtensionEnabled(McpExtensionKind.ANDROID_DEVICE))

        entries.forEach { entry ->
            assertFalse(entry.enabled)
            assertEquals(McpServerStatus.READY_STUB, entry.serverStatus)
            assertEquals(McpServerStatus.DISABLED, entry.effectiveStatus)
        }

        // Disabled by default -> no tools exposed as active
        assertTrue(registry.listTools(includeDisabled = false).isEmpty())
        val allTools = registry.listTools(includeDisabled = true)
        assertEquals(listOf("ssh_exec", "device_action"), allTools.map { it.name })
    }

    @Test
    fun `rejects tool invocation while disabled without opening PermissionGate prompt`() = runTest {
        val gate = PermissionGateEngine()
        val registry = StubMcpExtensionRegistry(permissionGate = gate)

        val sshResult = registry.invokeTool(
            McpToolCallRequest(
                toolName = "ssh_exec",
                argumentsJson = """{"profileId":"cloud-1","remoteWorkingDir":"/srv/app","command":"ls"}""",
            ),
        )
        assertFalse(sshResult.success)
        assertTrue(sshResult.errorMessage.orEmpty().contains("disabled"))

        val deviceResult = registry.invokeTool(
            McpToolCallRequest(
                toolName = "device_action",
                argumentsJson = """{"action":"tap"}""",
            ),
        )
        assertFalse(deviceResult.success)
        assertTrue(deviceResult.errorMessage.orEmpty().contains("disabled"))
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertTrue(gate.auditTrail.value.isEmpty())
    }

    @Test
    fun `requestEnableExtension requires PermissionGate approval and fails closed on denial`() = runTest {
        val gate = PermissionGateEngine()
        val registry = StubMcpExtensionRegistry(permissionGate = gate)

        val deniedEnable = async { registry.requestEnableExtension(McpExtensionKind.ANDROID_SSH) }
        runCurrent()
        val pendingReq = gate.pendingRequests.value.single()
        assertEquals(HighRiskOperationType.REMOTE_SSH, pendingReq.operationType)

        gate.submitDecision(
            PermissionDecision(
                requestId = pendingReq.requestId,
                approved = false,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = 1_000L,
            ),
        )
        assertFalse(deniedEnable.await().getOrThrow())
        assertFalse(registry.isExtensionEnabled(McpExtensionKind.ANDROID_SSH))

        val approvedEnable = async { registry.requestEnableExtension(McpExtensionKind.ANDROID_SSH) }
        runCurrent()
        val req2 = gate.pendingRequests.value.single()
        gate.submitDecision(
            PermissionDecision(
                requestId = req2.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 2_000L,
            ),
        )
        assertTrue(approvedEnable.await().getOrThrow())
        assertTrue(registry.isExtensionEnabled(McpExtensionKind.ANDROID_SSH))
        assertEquals(McpServerStatus.READY_STUB, registry.getExtensionState(McpExtensionKind.ANDROID_SSH)?.effectiveStatus)
    }

    @Test
    fun `enabled extension still gates invokeTool on PermissionGate approval timeout and stub fallback`() = runTest {
        val gate = PermissionGateEngine()
        val registry = StubMcpExtensionRegistry(permissionGate = gate, defaultTimeoutMs = 5_000L)

        registry.setExtensionEnabled(McpExtensionKind.ANDROID_SSH, true).getOrThrow()
        registry.setExtensionEnabled(McpExtensionKind.ANDROID_DEVICE, true).getOrThrow()

        // 1. Timeout fails closed
        val timedOutCall = async {
            registry.invokeTool(
                McpToolCallRequest(
                    toolName = "ssh_exec",
                    argumentsJson = """{"profileId":"prod","remoteWorkingDir":"/workspace","command":"make build"}""",
                ),
            )
        }
        runCurrent()
        val sshPending = gate.pendingRequests.value.single()
        assertEquals(HighRiskOperationType.REMOTE_SSH, sshPending.operationType)
        assertEquals("prod:/workspace", sshPending.targetResource)
        assertEquals("make build", sshPending.commandPreview)

        advanceTimeBy(5_001L)
        runCurrent()
        val timeoutRes = timedOutCall.await()
        assertFalse(timeoutRes.success)
        assertTrue(timeoutRes.errorMessage.orEmpty().contains("Permission denied"))

        // 2. Approved call delegates to Phase 1 stub safely
        val approvedCall = async {
            registry.invokeTool(
                McpToolCallRequest(
                    toolName = "device_action",
                    argumentsJson = """{"action":"shizuku_shell","command":"dumpsys window"}""",
                ),
            )
        }
        runCurrent()
        val devPending = gate.pendingRequests.value.single()
        assertEquals(HighRiskOperationType.DEVICE_CONTROL, devPending.operationType)
        assertEquals("device:shizuku_shell", devPending.targetResource)

        gate.submitDecision(
            PermissionDecision(
                requestId = devPending.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 6_000L,
            ),
        )
        val stubRes = approvedCall.await()
        assertFalse(stubRes.success)
        assertTrue(stubRes.errorMessage.orEmpty().contains("Phase 1 stub"))
    }

    @Test
    fun `supports replacing Phase 1 stub with Phase 2 extension while preserving default-off and PermissionGate guard`() = runTest {
        val fakeSsh = FakeSshExtension()
        val gate = PermissionGateEngine()
        val registry = StubMcpExtensionRegistry(permissionGate = gate)

        registry.registerExtension(fakeSsh, startDisabled = true)
        assertFalse(registry.isExtensionEnabled(McpExtensionKind.ANDROID_SSH))

        registry.setExtensionEnabled(McpExtensionKind.ANDROID_SSH, true).getOrThrow()
        assertEquals(McpServerStatus.RUNNING, registry.getExtensionState(McpExtensionKind.ANDROID_SSH)?.effectiveStatus)

        val call = async {
            registry.invokeTool(
                McpToolCallRequest(
                    toolName = "ssh_exec",
                    argumentsJson = """{"profileId":"buildbox","remoteWorkingDir":"/home/dev","command":"uname -a"}""",
                ),
            )
        }
        runCurrent()
        val req = gate.pendingRequests.value.single()
        gate.submitDecision(
            PermissionDecision(
                requestId = req.requestId,
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = 7_000L,
            ),
        )
        val okRes = call.await()
        assertTrue(okRes.success)
        assertEquals("""{"stdout":"Linux buildbox"}""", okRes.outputJson)

        registry.setExtensionEnabled(McpExtensionKind.ANDROID_SSH, false).getOrThrow()
        assertEquals(McpServerStatus.DISABLED, registry.getExtensionState(McpExtensionKind.ANDROID_SSH)?.effectiveStatus)
        assertEquals(1, fakeSsh.stopCalls)
    }

    private class FakeSshExtension : LocalMcpServerExtension {
        private val _status = MutableStateFlow(McpServerStatus.DISABLED)
        override val kind: McpExtensionKind = McpExtensionKind.ANDROID_SSH
        override val serverName: String = "android-ssh-mcp-v2"
        override val status: StateFlow<McpServerStatus> = _status.asStateFlow()
        override val tools: List<McpToolDescriptor> = listOf(
            McpToolDescriptor(
                name = "ssh_exec",
                description = "Execute command over SSH",
                inputSchemaJson = "{}",
                requiredPermission = HighRiskOperationType.REMOTE_SSH,
            ),
        )
        var stopCalls = 0

        override suspend fun start(): Result<Unit> {
            _status.value = McpServerStatus.RUNNING
            return Result.success(Unit)
        }

        override suspend fun stop(): Result<Unit> {
            stopCalls += 1
            _status.value = McpServerStatus.DISABLED
            return Result.success(Unit)
        }

        override suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult =
            McpToolCallResult(success = true, outputJson = """{"stdout":"Linux buildbox"}""")
    }
}
