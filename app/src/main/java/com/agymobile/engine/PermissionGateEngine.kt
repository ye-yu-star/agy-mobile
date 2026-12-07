package com.agymobile.engine

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.PermissionAuditRecord
import com.agymobile.contract.PermissionDecision
import com.agymobile.contract.PermissionDecisionScope
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionPolicyEvaluation
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.SessionPermissionRule
import com.agymobile.contract.StreamJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * Redacts credentials, API keys, bearer tokens, passwords, and private key blocks
 * before strings are persisted into security audit logs.
 */
object SecurityLogSanitizer {
    private val pemKeyRegex = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
    )
    private val authHeaderRegex = Regex(
        """(?i)(Authorization\s*:\s*(?:Bearer|Basic|Token)\s+)(\S+)""",
    )
    private val bearerTokenRegex = Regex(
        """(?i)\b(Bearer\s+)([A-Za-z0-9._\-+/=]{8,})""",
    )
    private val keyValueSecretRegex = Regex(
        """(?i)\b([A-Z0-9_]*(?:API_KEY|APIKEY|ACCESS_TOKEN|AUTH_TOKEN|REFRESH_TOKEN|ID_TOKEN|CSRF_TOKEN|CLIENT_SECRET|SECRET_KEY|PASSWORD|PASSWD|PRIVATE_KEY|SECRET|TOKEN))\b(\s*[=:]\s*)(['"]?)([^\s'"]+)\3""",
    )
    private val sshPassRegex = Regex(
        """(?i)(\bsshpass\s+-p\s+)(['"]?)([^\s'"]+)\2""",
    )
    private val urlCredentialsRegex = Regex(
        """(?i)\b(https?|ssh|sftp|ftp)://([^:/\s@]+):([^@/\s]+)@""",
    )
    private val knownTokenPrefixRegex = Regex(
        """\b(?:AIza[0-9A-Za-z\-_]{16,}|sk-[A-Za-z0-9\-_]{16,}|ghp_[A-Za-z0-9]{20,}|ya29\.[0-9A-Za-z\-_]{16,})\b""",
    )

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = pemKeyRegex.replace(raw, "[REDACTED_PRIVATE_KEY]")
        result = authHeaderRegex.replace(result) { match -> "${match.groupValues[1]}[REDACTED]" }
        result = bearerTokenRegex.replace(result) { match -> "${match.groupValues[1]}[REDACTED]" }
        result = sshPassRegex.replace(result) { match -> "${match.groupValues[1]}[REDACTED]" }
        result = urlCredentialsRegex.replace(result) { match ->
            "${match.groupValues[1]}://${match.groupValues[2]}:[REDACTED]@"
        }
        result = keyValueSecretRegex.replace(result) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
        result = knownTokenPrefixRegex.replace(result, "[REDACTED_TOKEN]")
        return result
    }
}

enum class AuditDecisionSource {
    POLICY_DENY,
    POLICY_ALLOW,
    USER_DECISION,
    TIMEOUT,
    CANCELLED,
    INVALID_REQUEST,
}

/**
 * Structured, secret-free security audit entry emitted for every gated high-risk evaluation.
 */
@Serializable
data class SecurityAuditLogEntry(
    val timestampEpochMs: Long,
    val requestId: String,
    val operationType: HighRiskOperationType,
    val riskLevel: RiskLevel,
    val sourceTool: String,
    val title: String,
    val summary: String,
    val targetResource: String,
    val commandPreview: String? = null,
    val approved: Boolean,
    val scope: PermissionDecisionScope,
    val decisionSource: AuditDecisionSource,
    val reason: String? = null,
) {
    fun toStructuredJson(): String =
        StreamJsonCodec.json.encodeToString(serializer(), this)
}

/**
 * Fail-closed implementation of [PermissionGate].
 *
 * - All 5 [HighRiskOperationType] categories default to [PermissionPolicyEvaluation.REQUIRE_USER_PROMPT].
 * - Precedence is strictly `DENY > ASK > ALLOW`.
 * - Timeouts, invalid requests, and cancellations always resolve with `approved = false`.
 * - All decisions are recorded in both [auditTrail] and redacted [securityAuditLogs].
 */
class PermissionGateEngine(
    initialRules: List<SessionPermissionRule> = emptyList(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxAuditEntries: Int = 500,
) : PermissionGate {

    private data class PendingEntry(
        val request: PermissionRequest,
        val deferred: CompletableDeferred<PermissionDecision>,
    )

    private val stateMutex = Mutex()
    private val pendingEntries = linkedMapOf<String, PendingEntry>()

    private val _pendingRequests = MutableStateFlow<List<PermissionRequest>>(emptyList())
    override val pendingRequests: StateFlow<List<PermissionRequest>> = _pendingRequests.asStateFlow()

    private val _sessionRules = MutableStateFlow(initialRules.toList())
    override val sessionRules: StateFlow<List<SessionPermissionRule>> = _sessionRules.asStateFlow()

    private val _auditTrail = MutableStateFlow<List<PermissionAuditRecord>>(emptyList())
    override val auditTrail: StateFlow<List<PermissionAuditRecord>> = _auditTrail.asStateFlow()

    private val _securityAuditLogs = MutableStateFlow<List<SecurityAuditLogEntry>>(emptyList())
    val securityAuditLogs: StateFlow<List<SecurityAuditLogEntry>> = _securityAuditLogs.asStateFlow()

    override fun evaluatePolicy(
        operationType: HighRiskOperationType,
        targetResource: String,
    ): PermissionPolicyEvaluation = evaluateRules(_sessionRules.value, operationType, targetResource)

    override suspend fun requestApproval(request: PermissionRequest): PermissionDecision {
        val pendingDeferred: CompletableDeferred<PermissionDecision>?
        val immediateResult: PermissionDecision?

        stateMutex.withLock {
            when (evaluateRules(_sessionRules.value, request.operationType, request.targetResource)) {
                PermissionPolicyEvaluation.DENY_IMMEDIATE -> {
                    val decision = PermissionDecision(
                        requestId = request.requestId,
                        approved = false,
                        scope = PermissionDecisionScope.DENY_FOR_SESSION,
                        decidedAtEpochMs = clockMs(),
                        reason = "Denied by session rule",
                    )
                    recordAuditLocked(request, decision, AuditDecisionSource.POLICY_DENY)
                    immediateResult = decision
                    pendingDeferred = null
                }

                PermissionPolicyEvaluation.ALLOW_IMMEDIATE -> {
                    val decision = PermissionDecision(
                        requestId = request.requestId,
                        approved = true,
                        scope = PermissionDecisionScope.ALLOW_FOR_SESSION,
                        decidedAtEpochMs = clockMs(),
                        reason = "Allowed by session rule",
                    )
                    recordAuditLocked(request, decision, AuditDecisionSource.POLICY_ALLOW)
                    immediateResult = decision
                    pendingDeferred = null
                }

                PermissionPolicyEvaluation.REQUIRE_USER_PROMPT -> {
                    if (request.requestId.isBlank() || pendingEntries.containsKey(request.requestId)) {
                        val decision = PermissionDecision(
                            requestId = request.requestId,
                            approved = false,
                            scope = PermissionDecisionScope.DENY_ONCE,
                            decidedAtEpochMs = clockMs(),
                            reason = if (request.requestId.isBlank()) {
                                "Blank requestId rejected (fail-closed)"
                            } else {
                                "Duplicate pending requestId rejected (fail-closed)"
                            },
                        )
                        recordAuditLocked(request, decision, AuditDecisionSource.INVALID_REQUEST)
                        immediateResult = decision
                        pendingDeferred = null
                    } else if (request.timeoutMs <= 0L) {
                        val decision = PermissionDecision(
                            requestId = request.requestId,
                            approved = false,
                            scope = PermissionDecisionScope.DENY_ONCE,
                            decidedAtEpochMs = clockMs(),
                            reason = "Non-positive timeout rejected (fail-closed)",
                        )
                        recordAuditLocked(request, decision, AuditDecisionSource.TIMEOUT)
                        immediateResult = decision
                        pendingDeferred = null
                    } else {
                        val deferred = CompletableDeferred<PermissionDecision>()
                        pendingEntries[request.requestId] = PendingEntry(request, deferred)
                        publishPendingLocked()
                        immediateResult = null
                        pendingDeferred = deferred
                    }
                }
            }
        }

        if (immediateResult != null) {
            return immediateResult
        }

        val deferred = requireNotNull(pendingDeferred)
        var finalized = false
        return try {
            val result = withTimeoutOrNull(request.timeoutMs) {
                deferred.await()
            }
            if (result != null) {
                finalized = true
                enforceFailClosedDecision(result)
            } else {
                val timeoutDecision = PermissionDecision(
                    requestId = request.requestId,
                    approved = false,
                    scope = PermissionDecisionScope.DENY_ONCE,
                    decidedAtEpochMs = clockMs(),
                    reason = "Approval timed out after ${request.timeoutMs}ms",
                )
                finalizePendingLocked(
                    request = request,
                    fallbackDecision = timeoutDecision,
                    source = AuditDecisionSource.TIMEOUT,
                )
                finalized = true
                timeoutDecision
            }
        } catch (ce: CancellationException) {
            val cancelDecision = PermissionDecision(
                requestId = request.requestId,
                approved = false,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = clockMs(),
                reason = "Approval request cancelled",
            )
            withContext(NonCancellable) {
                if (!finalized) {
                    finalizePendingLocked(
                        request = request,
                        fallbackDecision = cancelDecision,
                        source = AuditDecisionSource.CANCELLED,
                    )
                    finalized = true
                }
            }
            if (!currentCoroutineContext().isActive) {
                throw ce
            }
            cancelDecision
        }
    }

    override suspend fun submitDecision(decision: PermissionDecision) {
        val normalized = enforceFailClosedDecision(decision)
        stateMutex.withLock {
            val entry = pendingEntries.remove(normalized.requestId) ?: return
            publishPendingLocked()

            when (normalized.scope) {
                PermissionDecisionScope.ALLOW_FOR_SESSION -> {
                    if (normalized.approved && entry.request.targetResource.isNotBlank()) {
                        appendRuleLocked(
                            SessionPermissionRule(
                                operationType = entry.request.operationType,
                                targetPattern = entry.request.targetResource,
                                allow = true,
                                createdAtEpochMs = normalized.decidedAtEpochMs,
                            ),
                        )
                    }
                }

                PermissionDecisionScope.DENY_FOR_SESSION -> {
                    if (entry.request.targetResource.isNotBlank()) {
                        appendRuleLocked(
                            SessionPermissionRule(
                                operationType = entry.request.operationType,
                                targetPattern = entry.request.targetResource,
                                allow = false,
                                createdAtEpochMs = normalized.decidedAtEpochMs,
                            ),
                        )
                    }
                }

                PermissionDecisionScope.ALLOW_ONCE,
                PermissionDecisionScope.DENY_ONCE,
                -> Unit
            }

            recordAuditLocked(entry.request, normalized, AuditDecisionSource.USER_DECISION)
            entry.deferred.complete(normalized)
        }
    }

    override suspend fun clearSessionRules() {
        stateMutex.withLock {
            _sessionRules.value = emptyList()
        }
    }

    /**
     * Programmatically registers a session rule while keeping `DENY > ASK > ALLOW` precedence intact.
     */
    suspend fun addSessionRule(rule: SessionPermissionRule) {
        stateMutex.withLock {
            appendRuleLocked(rule)
        }
    }

    /**
     * Fails closed on a specific pending request (e.g., UI dismissed or turn aborted).
     */
    suspend fun cancelPendingRequest(
        requestId: String,
        reason: String = "Approval request cancelled",
    ) {
        stateMutex.withLock {
            val entry = pendingEntries.remove(requestId) ?: return
            publishPendingLocked()
            val decision = PermissionDecision(
                requestId = requestId,
                approved = false,
                scope = PermissionDecisionScope.DENY_ONCE,
                decidedAtEpochMs = clockMs(),
                reason = reason,
            )
            recordAuditLocked(entry.request, decision, AuditDecisionSource.CANCELLED)
            entry.deferred.complete(decision)
        }
    }

    /**
     * Fails closed on all currently pending requests (e.g., session shutdown).
     */
    suspend fun denyAllPending(reason: String = "Session closed") {
        stateMutex.withLock {
            if (pendingEntries.isEmpty()) return
            val entries = pendingEntries.values.toList()
            pendingEntries.clear()
            publishPendingLocked()
            val now = clockMs()
            entries.forEach { entry ->
                val decision = PermissionDecision(
                    requestId = entry.request.requestId,
                    approved = false,
                    scope = PermissionDecisionScope.DENY_ONCE,
                    decidedAtEpochMs = now,
                    reason = reason,
                )
                recordAuditLocked(entry.request, decision, AuditDecisionSource.CANCELLED)
                entry.deferred.complete(decision)
            }
        }
    }

    /**
     * Exports the redacted structured security audit log in NDJSON format.
     */
    fun exportAuditLogsNdjson(): String =
        _securityAuditLogs.value.joinToString(separator = "\n") { it.toStructuredJson() }

    private suspend fun finalizePendingLocked(
        request: PermissionRequest,
        fallbackDecision: PermissionDecision,
        source: AuditDecisionSource,
    ) {
        stateMutex.withLock {
            val entry = pendingEntries.remove(request.requestId)
            if (entry != null) {
                publishPendingLocked()
                recordAuditLocked(request, fallbackDecision, source)
                entry.deferred.cancel()
            }
        }
    }

    private fun publishPendingLocked() {
        _pendingRequests.value = pendingEntries.values.map { it.request }
    }

    private fun appendRuleLocked(rule: SessionPermissionRule) {
        val current = _sessionRules.value.filterNot {
            it.operationType == rule.operationType &&
                it.targetPattern == rule.targetPattern &&
                it.allow == rule.allow
        }
        _sessionRules.value = current + rule
    }

    private fun recordAuditLocked(
        request: PermissionRequest,
        decision: PermissionDecision,
        source: AuditDecisionSource,
    ) {
        val sanitizedRequest = request.copy(
            title = SecurityLogSanitizer.sanitize(request.title),
            summary = SecurityLogSanitizer.sanitize(request.summary),
            targetResource = SecurityLogSanitizer.sanitize(request.targetResource),
            commandPreview = request.commandPreview?.let(SecurityLogSanitizer::sanitize),
        )
        val sanitizedDecision = decision.copy(
            reason = decision.reason?.let(SecurityLogSanitizer::sanitize),
        )

        val record = PermissionAuditRecord(
            request = sanitizedRequest,
            decision = sanitizedDecision,
        )
        _auditTrail.value = (_auditTrail.value + record).takeLast(maxAuditEntries)

        val logEntry = SecurityAuditLogEntry(
            timestampEpochMs = sanitizedDecision.decidedAtEpochMs,
            requestId = sanitizedRequest.requestId,
            operationType = sanitizedRequest.operationType,
            riskLevel = sanitizedRequest.riskLevel,
            sourceTool = sanitizedRequest.sourceTool,
            title = sanitizedRequest.title,
            summary = sanitizedRequest.summary,
            targetResource = sanitizedRequest.targetResource,
            commandPreview = sanitizedRequest.commandPreview,
            approved = sanitizedDecision.approved,
            scope = sanitizedDecision.scope,
            decisionSource = source,
            reason = sanitizedDecision.reason,
        )
        _securityAuditLogs.value = (_securityAuditLogs.value + logEntry).takeLast(maxAuditEntries)
    }

    private fun enforceFailClosedDecision(decision: PermissionDecision): PermissionDecision {
        val forceDenied = decision.scope == PermissionDecisionScope.DENY_ONCE ||
            decision.scope == PermissionDecisionScope.DENY_FOR_SESSION
        return if (forceDenied && decision.approved) {
            decision.copy(approved = false)
        } else {
            decision
        }
    }

    private fun evaluateRules(
        rules: List<SessionPermissionRule>,
        operationType: HighRiskOperationType,
        targetResource: String,
    ): PermissionPolicyEvaluation {
        val matchingRules = rules.filter { rule ->
            rule.operationType == operationType && matchesTargetPattern(rule, targetResource)
        }
        if (matchingRules.any { !it.allow }) {
            return PermissionPolicyEvaluation.DENY_IMMEDIATE
        }
        if (matchingRules.any { it.allow }) {
            return PermissionPolicyEvaluation.ALLOW_IMMEDIATE
        }
        return PermissionPolicyEvaluation.REQUIRE_USER_PROMPT
    }

    private fun matchesTargetPattern(rule: SessionPermissionRule, targetResource: String): Boolean {
        val pattern = rule.targetPattern
        if (pattern.isBlank()) {
            // Blank ALLOW patterns must never match anything; blank DENY matches only blank targets.
            return !rule.allow && targetResource.isBlank()
        }
        if (pattern == "*") return true
        if (pattern == targetResource) return true
        if (!pattern.contains('*') && !pattern.contains('?')) return false

        val regex = globToRegex(pattern)
        return regex.matches(targetResource)
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var literalStart = 0
        for (i in glob.indices) {
            val ch = glob[i]
            if (ch == '*' || ch == '?') {
                if (i > literalStart) {
                    sb.append(Regex.escape(glob.substring(literalStart, i)))
                }
                sb.append(if (ch == '*') ".*" else ".")
                literalStart = i + 1
            }
        }
        if (literalStart < glob.length) {
            sb.append(Regex.escape(glob.substring(literalStart)))
        }
        sb.append("$")
        return Regex(sb.toString(), setOf(RegexOption.DOT_MATCHES_ALL))
    }
}
