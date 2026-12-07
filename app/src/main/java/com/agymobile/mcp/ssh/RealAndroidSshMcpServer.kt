package com.agymobile.mcp.ssh

import com.agymobile.contract.AndroidSshMcpContract
import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.McpExtensionKind
import com.agymobile.contract.McpServerStatus
import com.agymobile.contract.McpToolCallRequest
import com.agymobile.contract.McpToolCallResult
import com.agymobile.contract.McpToolDescriptor
import com.agymobile.contract.PermissionGate
import com.agymobile.contract.PermissionRequest
import com.agymobile.contract.RiskLevel
import com.agymobile.contract.SshCommandBridge
import com.agymobile.contract.SshConnectionTestResult
import com.agymobile.contract.SshExecResult
import com.agymobile.contract.SshHostProfile
import com.agymobile.contract.SshHostRecord
import com.agymobile.contract.SshMcpEndpointInfo
import com.agymobile.contract.SshProfileRepository
import com.agymobile.contract.SshRemoteEntry
import com.agymobile.contract.SshRemoteExecRequest
import com.agymobile.contract.SshRemoteExecResult
import com.agymobile.runtime.AgyMcpAutoRegistrar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Production Android SSH MCP Server implementing both the frozen Phase 1 [AndroidSshMcpContract]
 * and the Phase 2-B [SshCommandBridge].
 *
 * Security invariants:
 * - Remote directory allowlists and POSIX path canonicalization are enforced via [SshPathGuard]
 *   for every exec and SFTP operation (empty allowlist = deny all).
 * - Host key SHA-256 fingerprints are strictly pinned and verified; operational calls refuse
 *   unpinned hosts and abort immediately on MITM fingerprint changes.
 * - Remote shell execution (`ssh_exec`) and file writes (`ssh_write_file`) unconditionally require
 *   fail-closed approval from [PermissionGate.requestApproval] before contacting [transport].
 * - Secrets are wiped from memory in `finally` blocks and never serialized in tool responses or logs.
 * - [start] binds a loopback-only (`127.0.0.1`) Bearer-token-protected JSON-RPC 2.0 MCP HTTP
 *   endpoint for `libagy.so` mounting; [stop] cleanly tears down both HTTP listener and SSH sessions.
 */
class RealAndroidSshMcpServer(
    private val repository: SshProfileRepository,
    private val permissionGate: PermissionGate,
    private val transport: SshTransport = JschSshTransport(),
    private val pathGuard: SshPathGuard = SshPathGuard(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val requestIdGenerator: () -> String = { UUID.randomUUID().toString() },
    private val approvalTimeoutMs: Long = DEFAULT_APPROVAL_TIMEOUT_MS,
    private val maxOutputBytes: Int = SshCommandBridge.DEFAULT_MAX_OUTPUT_BYTES,
    private val maxFileBytes: Int = SshCommandBridge.DEFAULT_MAX_FILE_BYTES,
    private val mcpAutoRegistrar: AgyMcpAutoRegistrar? = null,
) : AndroidSshMcpContract, SshCommandBridge {

    private val lifecycleMutex = Mutex()
    private val projectionScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val httpServer = LocalLoopbackMcpHttpServer(
        serverName = SERVER_NAME,
        toolsProvider = { tools },
        toolInvoker = { request -> invokeTool(request) },
    )

    private val _status = MutableStateFlow(McpServerStatus.DISABLED)
    override val status: StateFlow<McpServerStatus> = _status.asStateFlow()

    private val _endpointInfo = MutableStateFlow<SshMcpEndpointInfo?>(null)
    override val endpointInfo: StateFlow<SshMcpEndpointInfo?> = _endpointInfo.asStateFlow()

    override val kind: McpExtensionKind = McpExtensionKind.ANDROID_SSH
    override val serverName: String = SERVER_NAME

    override val profiles: StateFlow<List<SshHostProfile>> = repository.profilesFlow
        .map { records -> records.map(SshHostRecord::toHostProfile) }
        .stateIn(
            scope = projectionScope,
            started = SharingStarted.Eagerly,
            initialValue = repository.profilesFlow.value.map(SshHostRecord::toHostProfile),
        )

    override val hostRecords: StateFlow<List<SshHostRecord>> = repository.profilesFlow
    override val activeProfileId: StateFlow<String?> = repository.activeProfileIdFlow

    override val tools: List<McpToolDescriptor> = listOf(
        McpToolDescriptor(
            name = TOOL_SSH_LIST_HOSTS,
            description = "List configured remote SSH host profiles (metadata only; credentials are never exposed).",
            inputSchemaJson = """{"type":"object","properties":{}}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
        McpToolDescriptor(
            name = TOOL_SSH_EXEC,
            description = "Execute a shell command inside an allowlisted remote Linux directory via SSH (requires PermissionGate approval).",
            inputSchemaJson = """{"type":"object","properties":{"profileId":{"type":"string","description":"Target SSH host profile ID (defaults to active profile)"},"remoteWorkingDir":{"type":"string","description":"Absolute POSIX working directory within the profile's allowlist"},"command":{"type":"string","description":"Shell command to execute"},"timeoutSeconds":{"type":"integer","minimum":1,"maximum":600,"default":60}},"required":["remoteWorkingDir","command"]}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
        McpToolDescriptor(
            name = TOOL_SSH_READ_FILE,
            description = "Read a UTF-8 text file from an allowlisted remote Linux path via SFTP.",
            inputSchemaJson = """{"type":"object","properties":{"profileId":{"type":"string","description":"Target SSH host profile ID (defaults to active profile)"},"remotePath":{"type":"string","description":"Absolute POSIX file path within the profile's allowlist"},"maxBytes":{"type":"integer","minimum":1}},"required":["remotePath"]}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
        McpToolDescriptor(
            name = TOOL_SSH_WRITE_FILE,
            description = "Write UTF-8 text content to an allowlisted remote Linux file via SFTP (requires PermissionGate approval).",
            inputSchemaJson = """{"type":"object","properties":{"profileId":{"type":"string","description":"Target SSH host profile ID (defaults to active profile)"},"remotePath":{"type":"string","description":"Absolute POSIX file path within the profile's allowlist"},"content":{"type":"string","description":"UTF-8 text content to write"},"createParentDirs":{"type":"boolean","default":false}},"required":["remotePath","content"]}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
        McpToolDescriptor(
            name = TOOL_SSH_LIST_DIR,
            description = "List files and directories inside an allowlisted remote Linux directory via SFTP.",
            inputSchemaJson = """{"type":"object","properties":{"profileId":{"type":"string","description":"Target SSH host profile ID (defaults to active profile)"},"remoteDir":{"type":"string","description":"Absolute POSIX directory path within the profile's allowlist"}},"required":["remoteDir"]}""",
            requiredPermission = HighRiskOperationType.REMOTE_SSH,
        ),
    )

    override suspend fun start(): Result<Unit> {
        var activeEndpoint: SshMcpEndpointInfo? = null
        val result = lifecycleMutex.withLock {
            runCatching {
                val alreadyRunning = _status.value == McpServerStatus.RUNNING && httpServer.isRunning
                val endpoint = if (alreadyRunning) {
                    _endpointInfo.value ?: httpServer.endpointInfo ?: httpServer.start()
                } else {
                    httpServer.start()
                }
                _endpointInfo.value = endpoint
                _status.value = McpServerStatus.RUNNING
                activeEndpoint = endpoint
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _endpointInfo.value = null
                _status.value = McpServerStatus.ERROR
            }
        }
        if (result.isSuccess) {
            activeEndpoint?.let { syncSshRegistrationBestEffort(it) }
        }
        return result
    }

    /**
     * Re-synchronizes the currently running loopback `android-ssh` MCP endpoint with [mcpAutoRegistrar].
     */
    suspend fun refreshMcpRegistration(): Result<Unit> {
        val registrar = mcpAutoRegistrar ?: return Result.success(Unit)
        val endpoint = _endpointInfo.value ?: httpServer.endpointInfo ?: return Result.success(Unit)
        if (endpoint.url.isBlank() || endpoint.authToken.isBlank()) return Result.success(Unit)
        return registrar.registerSshMcp(
            endpointUrl = endpoint.url,
            bearerToken = endpoint.authToken,
        )
    }

    override suspend fun stop(): Result<Unit> {
        val result = lifecycleMutex.withLock {
            runCatching {
                httpServer.stop()
                transport.closeAll()
                _endpointInfo.value = null
                _status.value = McpServerStatus.DISABLED
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _endpointInfo.value = null
                _status.value = McpServerStatus.ERROR
            }
        }
        if (result.isSuccess) {
            unregisterSshRegistrationBestEffort()
        }
        return result
    }

    private suspend fun syncSshRegistrationBestEffort(endpoint: SshMcpEndpointInfo) {
        val registrar = mcpAutoRegistrar ?: return
        if (endpoint.url.isBlank() || endpoint.authToken.isBlank()) return
        try {
            registrar.registerSshMcp(
                endpointUrl = endpoint.url,
                bearerToken = endpoint.authToken,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort sync: missing libagy.so or CLI errors must not break loopback MCP server start.
        }
    }

    private suspend fun unregisterSshRegistrationBestEffort() {
        val registrar = mcpAutoRegistrar ?: return
        try {
            registrar.unregisterSshMcp()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort cleanup only.
        }
    }

    override fun isRemoteDirectoryAllowed(profile: SshHostProfile, remoteDir: String): Boolean =
        pathGuard.isRemoteDirectoryAllowed(profile.allowedRemoteDirectories, remoteDir)

    override suspend fun executeRemoteCommand(request: SshRemoteExecRequest): Result<SshRemoteExecResult> =
        execCommand(
            profileId = request.profileId,
            remoteWorkingDir = request.remoteWorkingDir,
            command = request.command,
            timeoutSeconds = request.timeoutSeconds,
        ).map(SshExecResult::toLegacyResult)

    override suspend fun testConnection(
        profileId: String,
        trustOnFirstUse: Boolean,
    ): SshConnectionTestResult {
        val profile = repository.getProfile(profileId)
            ?: return SshConnectionTestResult(
                success = false,
                latencyMs = 0L,
                errorMessage = "Unknown SSH profile '$profileId'.",
            )

        val startedAt = clockMs()
        val secret = repository.loadSecret(profile.id).getOrElse { err ->
            return SshConnectionTestResult(
                success = false,
                latencyMs = 0L,
                errorMessage = "Failed to load SSH credential: ${SshLogRedactor.redact(err.message.orEmpty())}",
            )
        }

        return try {
            val probe = transport.testConnection(
                profile = profile,
                secret = secret,
                trustOnFirstUse = trustOnFirstUse,
            )
            val now = clockMs()
            val updatedProfile = profile.copy(
                pinnedHostKeySha256 = profile.pinnedHostKeySha256 ?: probe.serverFingerprintSha256,
                lastLatencyMs = probe.latencyMs,
                lastTestedAtMs = now,
            )
            repository.upsertProfile(updatedProfile)
            SshConnectionTestResult(
                success = true,
                latencyMs = probe.latencyMs,
                remoteSummary = probe.remoteSummary,
                serverFingerprintSha256 = probe.serverFingerprintSha256,
                fingerprintChangedWarning = false,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (hostKeyEx: SshHostKeyException) {
            val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
            SshConnectionTestResult(
                success = false,
                latencyMs = elapsed,
                serverFingerprintSha256 = hostKeyEx.observedFingerprintSha256.takeIf { it.isNotBlank() },
                fingerprintChangedWarning = hostKeyEx.isMismatchMitm,
                errorMessage = SshLogRedactor.redact(hostKeyEx.message.orEmpty()),
            )
        } catch (t: Throwable) {
            val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
            SshConnectionTestResult(
                success = false,
                latencyMs = elapsed,
                errorMessage = SshLogRedactor.redact(t.message ?: t.javaClass.simpleName),
            )
        } finally {
            secret?.wipe()
        }
    }

    override suspend fun execCommand(
        profileId: String,
        remoteWorkingDir: String,
        command: String,
        timeoutSeconds: Int,
    ): Result<SshExecResult> = runCatching {
        val profile = requireProfile(profileId)
        requirePinnedHostKey(profile)
        val normalizedDir = pathGuard.requireAllowedRemoteDirectory(profile.allowedRemoteDirs, remoteWorkingDir)
        pathGuard.validateRemoteCommand(command, normalizedDir, profile.allowedRemoteDirs)

        val clampedTimeout = timeoutSeconds.coerceIn(1, SshCommandBridge.MAX_TIMEOUT_SECONDS)
        val decision = permissionGate.requestApproval(
            PermissionRequest(
                requestId = requestIdGenerator(),
                operationType = HighRiskOperationType.REMOTE_SSH,
                riskLevel = RiskLevel.CRITICAL,
                title = "SSH Exec on ${profile.name}",
                summary = "Run remote command on ${profile.username}@${profile.host}:${profile.port} in $normalizedDir",
                targetResource = "${profile.id}:$normalizedDir",
                commandPreview = SshLogRedactor.redact(command),
                sourceTool = TOOL_SSH_EXEC,
                requestedAtEpochMs = clockMs(),
                timeoutMs = approvalTimeoutMs,
            ),
        )
        if (!decision.approved) {
            throw SecurityException(
                "SSH command denied by PermissionGate (${decision.scope}): ${decision.reason ?: "Rejected"}",
            )
        }

        val secret = repository.loadSecret(profile.id).getOrThrow()
        try {
            val result = transport.exec(
                profile = profile,
                secret = secret,
                normalizedWorkingDir = normalizedDir,
                command = command,
                timeoutSeconds = clampedTimeout,
                maxOutputBytes = maxOutputBytes,
            )
            enforceOutputBound(result, maxOutputBytes)
        } finally {
            secret?.wipe()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun readFile(
        profileId: String,
        remotePath: String,
        maxBytes: Int,
    ): Result<String> = runCatching {
        val profile = requireProfile(profileId)
        requirePinnedHostKey(profile)
        val normalizedPath = pathGuard.requireAllowedReadPath(profile.allowedRemoteDirs, remotePath)
        val effectiveLimit = maxBytes.coerceIn(1, maxFileBytes)

        val secret = repository.loadSecret(profile.id).getOrThrow()
        try {
            val content = transport.readFile(
                profile = profile,
                secret = secret,
                normalizedRemotePath = normalizedPath,
                maxBytes = effectiveLimit,
            )
            val byteSize = content.toByteArray(Charsets.UTF_8).size
            if (byteSize > effectiveLimit) {
                throw IllegalStateException(
                    "Remote file '$normalizedPath' ($byteSize bytes) exceeds maxBytes limit ($effectiveLimit bytes).",
                )
            }
            content
        } finally {
            secret?.wipe()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun writeFile(
        profileId: String,
        remotePath: String,
        content: String,
        createParentDirs: Boolean,
    ): Result<Unit> = runCatching {
        val profile = requireProfile(profileId)
        requirePinnedHostKey(profile)
        val normalizedPath = pathGuard.requireAllowedWritePath(profile.allowedRemoteDirs, remotePath)
        val byteSize = content.toByteArray(Charsets.UTF_8).size
        if (byteSize > maxFileBytes) {
            throw IllegalArgumentException(
                "Write payload ($byteSize bytes) exceeds maxFileBytes limit ($maxFileBytes bytes).",
            )
        }

        val decision = permissionGate.requestApproval(
            PermissionRequest(
                requestId = requestIdGenerator(),
                operationType = HighRiskOperationType.REMOTE_SSH,
                riskLevel = RiskLevel.HIGH,
                title = "SSH Write File on ${profile.name}",
                summary = "Write $byteSize bytes to $normalizedPath on ${profile.username}@${profile.host}:${profile.port}",
                targetResource = "${profile.id}:$normalizedPath",
                commandPreview = "sftp write ($byteSize bytes) -> $normalizedPath",
                sourceTool = TOOL_SSH_WRITE_FILE,
                requestedAtEpochMs = clockMs(),
                timeoutMs = approvalTimeoutMs,
            ),
        )
        if (!decision.approved) {
            throw SecurityException(
                "SSH write_file denied by PermissionGate (${decision.scope}): ${decision.reason ?: "Rejected"}",
            )
        }

        val secret = repository.loadSecret(profile.id).getOrThrow()
        try {
            transport.writeFile(
                profile = profile,
                secret = secret,
                normalizedRemotePath = normalizedPath,
                content = content,
                createParentDirs = createParentDirs,
            )
        } finally {
            secret?.wipe()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun listDirectory(
        profileId: String,
        remoteDir: String,
    ): Result<List<SshRemoteEntry>> = runCatching {
        val profile = requireProfile(profileId)
        requirePinnedHostKey(profile)
        val normalizedDir = pathGuard.requireAllowedRemoteDirectory(profile.allowedRemoteDirs, remoteDir)

        val secret = repository.loadSecret(profile.id).getOrThrow()
        try {
            transport.listDirectory(
                profile = profile,
                secret = secret,
                normalizedRemoteDir = normalizedDir,
            )
        } finally {
            secret?.wipe()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun invokeTool(request: McpToolCallRequest): McpToolCallResult {
        val args = parseArgumentsObject(request.argumentsJson)
            ?: return McpToolCallResult(
                success = false,
                errorMessage = "Invalid JSON arguments for tool '${request.toolName}'.",
            )

        return when (request.toolName) {
            TOOL_SSH_LIST_HOSTS -> handleListHostsTool()
            TOOL_SSH_EXEC -> handleExecTool(args)
            TOOL_SSH_READ_FILE -> handleReadFileTool(args)
            TOOL_SSH_WRITE_FILE -> handleWriteFileTool(args)
            TOOL_SSH_LIST_DIR -> handleListDirTool(args)
            else -> McpToolCallResult(
                success = false,
                errorMessage = "Unknown SSH MCP tool '${request.toolName}'.",
            )
        }
    }

    private suspend fun handleListHostsTool(): McpToolCallResult {
        val activeId = repository.getActiveProfileId()
        val profilesList = repository.listProfiles()
        val payload = buildJsonObject {
            if (activeId != null) {
                put("activeProfileId", activeId)
            }
            put(
                "hosts",
                buildJsonArray {
                    for (host in profilesList) {
                        add(
                            buildJsonObject {
                                put("id", host.id)
                                put("name", host.name)
                                put("host", host.host)
                                put("port", host.port)
                                put("username", host.username)
                                put("authType", host.authType.name)
                                put(
                                    "allowedRemoteDirs",
                                    buildJsonArray {
                                        host.allowedRemoteDirs.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                                    },
                                )
                                put("hasPinnedHostKey", !host.pinnedHostKeySha256.isNullOrBlank())
                                put("isActive", host.id == activeId)
                                host.lastLatencyMs?.let { put("lastLatencyMs", it) }
                                host.lastTestedAtMs?.let { put("lastTestedAtMs", it) }
                            },
                        )
                    }
                },
            )
        }
        return McpToolCallResult(
            success = true,
            outputJson = json.encodeToString(payload),
        )
    }

    private suspend fun handleExecTool(args: JsonObject): McpToolCallResult {
        val profileId = resolveProfileId(args)
            ?: return McpToolCallResult(success = false, errorMessage = "No SSH profileId provided and no active SSH profile is configured.")
        val remoteWorkingDir = args["remoteWorkingDir"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'remoteWorkingDir'.")
        val command = args["command"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'command'.")
        val timeoutSeconds = args["timeoutSeconds"]?.jsonPrimitive?.intOrNull
            ?: SshCommandBridge.DEFAULT_TIMEOUT_SECONDS

        return execCommand(
            profileId = profileId,
            remoteWorkingDir = remoteWorkingDir,
            command = command,
            timeoutSeconds = timeoutSeconds,
        ).fold(
            onSuccess = { res ->
                McpToolCallResult(
                    success = true,
                    outputJson = json.encodeToString(res),
                )
            },
            onFailure = { err ->
                McpToolCallResult(
                    success = false,
                    errorMessage = SshLogRedactor.redact(err.message ?: err.javaClass.simpleName),
                )
            },
        )
    }

    private suspend fun handleReadFileTool(args: JsonObject): McpToolCallResult {
        val profileId = resolveProfileId(args)
            ?: return McpToolCallResult(success = false, errorMessage = "No SSH profileId provided and no active SSH profile is configured.")
        val remotePath = args["remotePath"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'remotePath'.")
        val requestedMaxBytes = args["maxBytes"]?.jsonPrimitive?.intOrNull ?: maxFileBytes

        return readFile(
            profileId = profileId,
            remotePath = remotePath,
            maxBytes = requestedMaxBytes,
        ).fold(
            onSuccess = { content ->
                val payload = buildJsonObject {
                    put("remotePath", pathGuard.normalizePosixPath(remotePath))
                    put("content", content)
                    put("sizeBytes", content.toByteArray(Charsets.UTF_8).size)
                }
                McpToolCallResult(success = true, outputJson = json.encodeToString(payload))
            },
            onFailure = { err ->
                McpToolCallResult(
                    success = false,
                    errorMessage = SshLogRedactor.redact(err.message ?: err.javaClass.simpleName),
                )
            },
        )
    }

    private suspend fun handleWriteFileTool(args: JsonObject): McpToolCallResult {
        val profileId = resolveProfileId(args)
            ?: return McpToolCallResult(success = false, errorMessage = "No SSH profileId provided and no active SSH profile is configured.")
        val remotePath = args["remotePath"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'remotePath'.")
        val content = args["content"]?.jsonPrimitive?.contentOrNull
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'content'.")
        val createParentDirs = args["createParentDirs"]?.jsonPrimitive?.booleanOrNull ?: false

        return writeFile(
            profileId = profileId,
            remotePath = remotePath,
            content = content,
            createParentDirs = createParentDirs,
        ).fold(
            onSuccess = {
                val payload = buildJsonObject {
                    put("remotePath", pathGuard.normalizePosixPath(remotePath))
                    put("bytesWritten", content.toByteArray(Charsets.UTF_8).size)
                    put("status", "ok")
                }
                McpToolCallResult(success = true, outputJson = json.encodeToString(payload))
            },
            onFailure = { err ->
                McpToolCallResult(
                    success = false,
                    errorMessage = SshLogRedactor.redact(err.message ?: err.javaClass.simpleName),
                )
            },
        )
    }

    private suspend fun handleListDirTool(args: JsonObject): McpToolCallResult {
        val profileId = resolveProfileId(args)
            ?: return McpToolCallResult(success = false, errorMessage = "No SSH profileId provided and no active SSH profile is configured.")
        val remoteDir = args["remoteDir"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: return McpToolCallResult(success = false, errorMessage = "Missing required argument 'remoteDir'.")

        return listDirectory(
            profileId = profileId,
            remoteDir = remoteDir,
        ).fold(
            onSuccess = { entries ->
                val payload = buildJsonObject {
                    put("remoteDir", pathGuard.normalizePosixPath(remoteDir))
                    put("entries", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(SshRemoteEntry.serializer()), entries))
                }
                McpToolCallResult(success = true, outputJson = json.encodeToString(payload))
            },
            onFailure = { err ->
                McpToolCallResult(
                    success = false,
                    errorMessage = SshLogRedactor.redact(err.message ?: err.javaClass.simpleName),
                )
            },
        )
    }

    private suspend fun resolveProfileId(args: JsonObject): String? {
        val explicit = args["profileId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return explicit ?: repository.getActiveProfileId()
    }

    private suspend fun requireProfile(profileId: String): SshHostRecord =
        repository.getProfile(profileId)
            ?: throw IllegalArgumentException("Unknown SSH profile '$profileId'.")

    private fun requirePinnedHostKey(profile: SshHostRecord) {
        if (profile.pinnedHostKeySha256.isNullOrBlank()) {
            throw SshHostKeyException(
                observedFingerprintSha256 = "",
                expectedFingerprintSha256 = null,
                isMismatchMitm = false,
                message = "SSH profile '${profile.name}' has no pinned SHA-256 host key fingerprint. Run testConnection and pin the host key first.",
            )
        }
    }

    private fun enforceOutputBound(result: SshExecResult, limitBytes: Int): SshExecResult {
        val (outText, outTrunc) = truncateUtf8(result.stdout, limitBytes)
        val (errText, errTrunc) = truncateUtf8(result.stderr, limitBytes)
        return if (outTrunc || errTrunc) {
            result.copy(
                stdout = outText,
                stderr = errText,
                truncated = true,
            )
        } else {
            result
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): Pair<String, Boolean> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return text to false
        var cut = maxBytes
        // Avoid splitting a multi-byte UTF-8 sequence in the middle.
        while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) {
            cut -= 1
        }
        return String(bytes, 0, cut, Charsets.UTF_8) to true
    }

    private fun parseArgumentsObject(rawJson: String): JsonObject? {
        if (rawJson.isBlank()) return buildJsonObject {}
        return runCatching {
            json.parseToJsonElement(rawJson).jsonObject
        }.getOrNull()
    }

    companion object {
        const val SERVER_NAME: String = "android-ssh-mcp"
        const val DEFAULT_APPROVAL_TIMEOUT_MS: Long = 60_000L

        const val TOOL_SSH_LIST_HOSTS: String = "ssh_list_hosts"
        const val TOOL_SSH_EXEC: String = "ssh_exec"
        const val TOOL_SSH_READ_FILE: String = "ssh_read_file"
        const val TOOL_SSH_WRITE_FILE: String = "ssh_write_file"
        const val TOOL_SSH_LIST_DIR: String = "ssh_list_dir"
    }
}
