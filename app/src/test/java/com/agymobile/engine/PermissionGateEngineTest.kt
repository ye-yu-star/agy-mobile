package com.agymobile.engine

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.SessionPermissionRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PermissionGateEngineTest {

    private var nowMs: Long = 10_000L

    private fun newGate(initialRules: List<SessionPermissionRule> = emptyList()): PermissionGateEngine =
        PermissionGateEngine(
            initialRules = initialRules,
            clockMs = { nowMs },
        )

    private fun sampleRequest(
        id: String = "req-1",
        type: HighRiskOperationType = HighRiskOperationType.SHELL_EXEC,
        target: String = "/workspace/demo",
        commandPreview: String? = "rm -rf build",
        timeoutMs: Long = 60_000L,
        summary: String = "Execute shell command",
    ): PermissionRequest = PermissionRequest(
        requestId = id,
        operationType = type,
        riskLevel = RiskLevel.CRITICAL,
        title = "High-risk operation",
        summary = summary,
        targetResource = target,
        commandPreview = commandPreview,
        sourceTool = "run_command",
        requestedAtEpochMs = nowMs,
        timeoutMs = timeoutMs,
    )

    @Test
    fun `all five HighRiskOperationType categories default to REQUIRE_USER_PROMPT`() {
        val gate = newGate()
        HighRiskOperationType.entries.forEach { op ->
            assertEquals(
                PermissionPolicyEvaluation.REQUIRE_USER_PROMPT,
                gate.evaluatePolicy(op, "any/target"),
            )
        }
    }

    @Test
    fun `suspends on CompletableDeferred until ALLOW_ONCE without creating session rule`() = runTest {
        val gate = newGate()
        val deferred = async {
            gate.requestApproval(sampleRequest(id = "req-once", type = HighRiskOperationType.FILE_DELETE))
        }
        runCurrent()

        assertFalse(deferred.isCompleted)
        assertEquals(1, gate.pendingRequests.value.size)
        assertEquals("req-once", gate.pendingRequests.value.single().requestId)

        nowMs = 11_000L
        gate.submitDecision(
            PermissionDecision(
                requestId = "req-once",
                approved = true,
                scope = PermissionDecisionScope.ALLOW_ONCE,
                decidedAtEpochMs = nowMs,
                reason = "Approved once by user",
            ),
        )
        val decision = deferred.await()

        assertTrue(decision.approved)
        assertEquals(PermissionDecisionScope.ALLOW_ONCE, decision.scope)
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertTrue(gate.sessionRules.value.isEmpty())
        assertEquals(1, gate.auditTrail.value.size)
        assertEquals(AuditDecisionSource.USER_DECISION, gate.securityAuditLogs.value.single().decisionSource)
    }

    @Test
    fun `ALLOW_FOR_SESSION persists rule and auto-approves subsequent matching requests`() = runTest {
        val gate = newGate()
        val firstDeferred = async {
            gate.requestApproval(sampleRequest(id = "req-s1", type = HighRiskOperationType.NETWORK_EGRESS, target = "https://api.example.com/v1"))
        }
        runCurrent()

        gate.submitDecision(
            PermissionDecision(
                requestId = "req-s1",
                approved = true,
                scope = PermissionDecisionScope.ALLOW_FOR_SESSION,
                decidedAtEpochMs = 12_000L,
            ),
        )
        assertTrue(firstDeferred.await().approved)
        assertEquals(1, gate.sessionRules.value.size)
        assertEquals(
            PermissionPolicyEvaluation.ALLOW_IMMEDIATE,
            gate.evaluatePolicy(HighRiskOperationType.NETWORK_EGRESS, "https://api.example.com/v1"),
        )
        // Unrelated target still prompts
        assertEquals(
            PermissionPolicyEvaluation.REQUIRE_USER_PROMPT,
            gate.evaluatePolicy(HighRiskOperationType.NETWORK_EGRESS, "https://other.example.com"),
        )

        val secondDecision = gate.requestApproval(
            sampleRequest(id = "req-s2", type = HighRiskOperationType.NETWORK_EGRESS, target = "https://api.example.com/v1"),
        )
        assertTrue(secondDecision.approved)
        assertEquals(PermissionDecisionScope.ALLOW_FOR_SESSION, secondDecision.scope)
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertEquals(AuditDecisionSource.POLICY_ALLOW, gate.securityAuditLogs.value.last().decisionSource)
    }

    @Test
    fun `DENY_ONCE and DENY_FOR_SESSION enforce fail-closed even with contradictory approved flag`() = runTest {
        val gate = newGate()
        val d1 = async {
            gate.requestApproval(sampleRequest(id = "req-d1", type = HighRiskOperationType.REMOTE_SSH, target = "prod-host:/var"))
        }
        runCurrent()

        // Contradictory approved=true with DENY_ONCE must be coerced to approved=false
        gate.submitDecision(
            PermissionDecision(
                requestId = "req-d1",
                approved = true,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = 13_000L,
                reason = "User denied",
            ),
        )
        val res1 = d1.await()
        assertFalse(res1.approved)

        val d2 = async {
            gate.requestApproval(sampleRequest(id = "req-d2", type = HighRiskOperationType.REMOTE_SSH, target = "prod-host:/var"))
        }
        runCurrent()
        gate.submitDecision(
            PermissionDecision(
                requestId = "req-d2",
                approved = false,
                scope = PermissionDecisionScope.DENY_FOR_SESSION,
                decidedAtEpochMs = 14_000L,
            ),
        )
        assertFalse(d2.await().approved)
        assertEquals(
            PermissionPolicyEvaluation.DENY_IMMEDIATE,
            gate.evaluatePolicy(HighRiskOperationType.REMOTE_SSH, "prod-host:/var"),
        )

        val d3 = gate.requestApproval(
            sampleRequest(id = "req-d3", type = HighRiskOperationType.REMOTE_SSH, target = "prod-host:/var"),
        )
        assertFalse(d3.approved)
        assertEquals(AuditDecisionSource.POLICY_DENY, gate.securityAuditLogs.value.last().decisionSource)
    }

    @Test
    fun `DENY strictly overrides ALLOW when both rules match (DENY greater than ASK greater than ALLOW)`() = runTest {
        val gate = newGate(
            initialRules = listOf(
                SessionPermissionRule(
                    operationType = HighRiskOperationType.FILE_DELETE,
                    targetPattern = "*",
                    allow = true,
                    createdAtEpochMs = 1L,
                ),
                SessionPermissionRule(
                    operationType = HighRiskOperationType.FILE_DELETE,
                    targetPattern = "/system/*",
                    allow = false,
                    createdAtEpochMs = 2L,
                ),
            ),
        )

        assertEquals(
            PermissionPolicyEvaluation.ALLOW_IMMEDIATE,
            gate.evaluatePolicy(HighRiskOperationType.FILE_DELETE, "/workspace/temp.txt"),
        )
        assertEquals(
            PermissionPolicyEvaluation.DENY_IMMEDIATE,
            gate.evaluatePolicy(HighRiskOperationType.FILE_DELETE, "/system/critical.cfg"),
        )

        val denied = gate.requestApproval(
            sampleRequest(id = "req-conflict", type = HighRiskOperationType.FILE_DELETE, target = "/system/critical.cfg"),
        )
        assertFalse(denied.approved)
    }

    @Test
    fun `timeout automatically fails closed cleans pending queue and records audit entry`() = runTest {
        val gate = newGate()
        val deferred = async {
            gate.requestApproval(
                sampleRequest(
                    id = "req-timeout",
                    type = HighRiskOperationType.DEVICE_CONTROL,
                    timeoutMs = 5_000L,
                ),
            )
        }
        runCurrent()
        assertEquals(1, gate.pendingRequests.value.size)

        advanceTimeBy(4_999L)
        runCurrent()
        assertFalse(deferred.isCompleted)

        nowMs = 15_001L
        advanceTimeBy(2L)
        runCurrent()
        assertTrue(deferred.isCompleted)

        val decision = deferred.await()
        assertFalse(decision.approved)
        assertEquals(PermissionDecisionScope.DENY_ONCE, decision.scope)
        assertTrue(decision.reason?.contains("timed out") == true)
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertEquals(1, gate.auditTrail.value.size)
        assertEquals(AuditDecisionSource.TIMEOUT, gate.securityAuditLogs.value.single().decisionSource)
    }

    @Test
    fun `cancellation and denyAllPending and clearSessionRules maintain fail-closed safety`() = runTest {
        val gate = newGate()

        val p1 = async { gate.requestApproval(sampleRequest(id = "req-c1")) }
        val p2 = async { gate.requestApproval(sampleRequest(id = "req-c2")) }
        runCurrent()
        assertEquals(2, gate.pendingRequests.value.size)

        gate.cancelPendingRequest("req-c1", reason = "Dialog dismissed")
        val d1 = p1.await()
        assertFalse(d1.approved)
        assertEquals("Dialog dismissed", d1.reason)

        gate.denyAllPending(reason = "Session closed")
        val d2 = p2.await()
        assertFalse(d2.approved)
        assertEquals("Session closed", d2.reason)
        assertTrue(gate.pendingRequests.value.isEmpty())

        // External coroutine cancellation must clean pendingRequests & audit CANCELLED fail-closed
        val job = async { gate.requestApproval(sampleRequest(id = "req-c3")) }
        runCurrent()
        assertEquals(1, gate.pendingRequests.value.size)
        job.cancel(CancellationException("Caller cancelled"))
        runCurrent()
        assertTrue(gate.pendingRequests.value.isEmpty())
        assertEquals(AuditDecisionSource.CANCELLED, gate.securityAuditLogs.value.last().decisionSource)
        assertFalse(gate.auditTrail.value.last().decision.approved)

        // Session rule clearing restores REQUIRE_USER_PROMPT
        gate.addSessionRule(
            SessionPermissionRule(
                operationType = HighRiskOperationType.SHELL_EXEC,
                targetPattern = "/ws/ok",
                allow = true,
                createdAtEpochMs = 20_000L,
            ),
        )
        assertEquals(
            PermissionPolicyEvaluation.ALLOW_IMMEDIATE,
            gate.evaluatePolicy(HighRiskOperationType.SHELL_EXEC, "/ws/ok"),
        )
        gate.clearSessionRules()
        assertEquals(
            PermissionPolicyEvaluation.REQUIRE_USER_PROMPT,
            gate.evaluatePolicy(HighRiskOperationType.SHELL_EXEC, "/ws/ok"),
        )
    }

    @Test
    fun `rejects invalid requests such as blank or duplicate requestId and non-positive timeout`() = runTest {
        val gate = newGate()

        val blankId = gate.requestApproval(sampleRequest(id = " "))
        assertFalse(blankId.approved)

        val zeroTimeout = gate.requestApproval(sampleRequest(id = "req-zero", timeoutMs = 0L))
        assertFalse(zeroTimeout.approved)

        val active = async { gate.requestApproval(sampleRequest(id = "req-dup")) }
        runCurrent()
        val duplicate = gate.requestApproval(sampleRequest(id = "req-dup"))
        assertFalse(duplicate.approved)
        assertEquals(1, gate.pendingRequests.value.size)

        gate.denyAllPending()
        assertFalse(active.await().approved)
    }

    @Test
    fun `structured security audit logs redact API keys bearer tokens passwords and private keys`() = runTest {
        val gate = newGate()
        val secretReq = sampleRequest(
            id = "req-secret",
            type = HighRiskOperationType.NETWORK_EGRESS,
            target = "https://alice:TopSecretPass99@api.example.com/v1/upload",
            commandPreview = "GEMINI_API_KEY=AIzaSyDummySecretKey1234567890123 curl -H 'Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig' https://api.example.com",
            summary = "sshpass -p MySshSecret123 ssh root@host with -----BEGIN RSA PRIVATE KEY-----\nMIIBOgIBAAJBAL\n-----END RSA PRIVATE KEY-----",
        )

        val deferred = async { gate.requestApproval(secretReq) }
        runCurrent()
        gate.submitDecision(
            PermissionDecision(
                requestId = "req-secret",
                approved = false,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = 19_000L,
                reason = "Blocked token=ghp_1234567890123456789012345",
            ),
        )
        assertFalse(deferred.await().approved)

        val ndjson = gate.exportAuditLogsNdjson()
        val auditRecord = gate.auditTrail.value.single()
        val logEntry = gate.securityAuditLogs.value.single()

        val forbiddenSecrets = listOf(
            "AIzaSyDummySecretKey1234567890123",
            "eyJhbGciOiJIUzI1NiJ9.payload.sig",
            "TopSecretPass99",
            "MySshSecret123",
            "MIIBOgIBAAJBAL",
            "ghp_1234567890123456789012345",
        )
        forbiddenSecrets.forEach { secret ->
            assertFalse("NDJSON leaked secret: $secret", ndjson.contains(secret))
            assertFalse("Audit summary leaked secret", auditRecord.request.summary.contains(secret))
            assertFalse("Audit commandPreview leaked secret", auditRecord.request.commandPreview.orEmpty().contains(secret))
            assertFalse("Audit target leaked secret", auditRecord.request.targetResource.contains(secret))
            assertFalse("Audit reason leaked secret", auditRecord.decision.reason.orEmpty().contains(secret))
        }
        assertTrue(logEntry.commandPreview.orEmpty().contains("[REDACTED]"))
        assertTrue(logEntry.summary.contains("[REDACTED_PRIVATE_KEY]"))
        assertTrue(ndjson.contains("NETWORK_EGRESS"))
    }
}
