package com.agymobile.contract

import kotlinx.coroutines.flow.StateFlow

enum class HighRiskOperationType {
    FILE_DELETE,
    SHELL_EXEC,
    NETWORK_EGRESS,
    REMOTE_SSH,
    DEVICE_CONTROL,
}

enum class RiskLevel {
    MEDIUM,
    HIGH,
    CRITICAL,
}

enum class PermissionDecisionScope {
    ALLOW_ONCE,
    ALLOW_FOR_SESSION,
    DENY_ONCE,
    DENY_FOR_SESSION,
}

enum class PermissionPolicyEvaluation {
    ALLOW_IMMEDIATE,
    DENY_IMMEDIATE,
    REQUIRE_USER_PROMPT,
}

data class PermissionRequest(
    val requestId: String,
    val operationType: HighRiskOperationType,
    val riskLevel: RiskLevel,
    val title: String,
    val summary: String,
    val targetResource: String,
    val commandPreview: String? = null,
    val sourceTool: String,
    val requestedAtEpochMs: Long,
    val timeoutMs: Long = 60_000L,
)

data class PermissionDecision(
    val requestId: String,
    val approved: Boolean,
    val scope: PermissionDecisionScope,
    val decidedAtEpochMs: Long,
    val reason: String? = null,
)

data class SessionPermissionRule(
    val operationType: HighRiskOperationType,
    val targetPattern: String,
    val allow: Boolean,
    val createdAtEpochMs: Long,
)

data class PermissionAuditRecord(
    val request: PermissionRequest,
    val decision: PermissionDecision,
)

/**
 * Unified confirmation gate for all high-risk agent actions.
 *
 * Precedence is strictly DENY > ASK > ALLOW, and timeouts or cancellations must fail closed
 * (`approved = false`).
 */
interface PermissionGate {
    val pendingRequests: StateFlow<List<PermissionRequest>>
    val sessionRules: StateFlow<List<SessionPermissionRule>>
    val auditTrail: StateFlow<List<PermissionAuditRecord>>

    fun evaluatePolicy(
        operationType: HighRiskOperationType,
        targetResource: String,
    ): PermissionPolicyEvaluation

    /**
     * Suspends until the user explicitly approves/denies via UI or [PermissionRequest.timeoutMs] elapses.
     * Must return `approved = false` on timeout or cancellation.
     */
    suspend fun requestApproval(request: PermissionRequest): PermissionDecision

    suspend fun submitDecision(decision: PermissionDecision)

    suspend fun clearSessionRules()
}
