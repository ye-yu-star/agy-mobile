package com.agymobile.mcp.ssh

import java.util.ArrayDeque

/**
 * Enforces remote POSIX path canonicalization, allowlist containment, and high-risk destructive
 * command blocking for the built-in Android SSH MCP Server.
 *
 * Security invariants:
 * - Relative paths (`..`, `~`, `foo/bar`), NUL bytes, and CR/LF control characters are rejected.
 * - Empty allowlists fail closed (deny everything).
 * - System roots (`/`, `/etc`, `/usr`, `/bin`, `/sbin`, `/boot`, `/dev`, `/proc`, `/sys`, `/lib`,
 *   `/lib64`) are never allowed as allowlist roots or write targets.
 * - Unauthorized modification of SSH persistence files (`authorized_keys`, `.ssh/id_*`, etc.) and
 *   catastrophic destructive commands (`rm -rf /`, `mkfs`, `dd of=/dev/...`, fork bombs, etc.) are
 *   blocked before ever reaching the SSH transport.
 */
class SshPathGuard {

    /**
     * Normalizes an absolute POSIX path by collapsing repeated `/` separators, dropping `.`
     * segments, and resolving `..` segments lexically.
     *
     * Throws [SecurityException] if [rawPath] is blank, relative, or contains NUL/newline bytes.
     */
    fun normalizePosixPath(rawPath: String): String {
        if (rawPath.isBlank()) {
            throw SecurityException("Remote POSIX path must not be blank.")
        }
        if (rawPath.any { it == '\u0000' || it == '\r' || it == '\n' }) {
            throw SecurityException("Remote POSIX path contains forbidden control characters.")
        }
        val trimmed = rawPath.trim()
        if (!trimmed.startsWith('/')) {
            throw SecurityException("Remote POSIX path must be absolute (got '$trimmed').")
        }

        val stack = ArrayDeque<String>()
        for (segment in trimmed.split('/')) {
            when (segment) {
                "", "." -> continue
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    /**
     * Returns true iff [remoteDir] normalizes cleanly, is not a protected system root, and lies
     * within at least one valid directory in [allowedRemoteDirs].
     *
     * Empty or misconfigured allowlists always return `false` (fail-closed).
     */
    fun isRemoteDirectoryAllowed(
        allowedRemoteDirs: List<String>,
        remoteDir: String,
    ): Boolean = runCatching {
        requireAllowedRemoteDirectory(allowedRemoteDirs, remoteDir)
        true
    }.getOrDefault(false)

    /**
     * Validates and returns the canonical POSIX path of a remote directory that must lie inside
     * [allowedRemoteDirs]. Throws [SecurityException] on any violation.
     */
    fun requireAllowedRemoteDirectory(
        allowedRemoteDirs: List<String>,
        remoteDir: String,
    ): String {
        val normalizedTarget = normalizePosixPath(remoteDir)
        val validAllowlist = normalizeValidAllowlist(allowedRemoteDirs)
        if (validAllowlist.isEmpty()) {
            throw SecurityException("SSH remote directory allowlist is empty; access denied by default.")
        }
        if (isProtectedSystemPath(normalizedTarget)) {
            throw SecurityException("Access to protected system path '$normalizedTarget' is forbidden.")
        }
        if (validAllowlist.none { allowed -> isPathWithinDirectory(normalizedTarget, allowed) }) {
            throw SecurityException(
                "Remote path '$normalizedTarget' escapes allowed directories $validAllowlist.",
            )
        }
        return normalizedTarget
    }

    /**
     * Validates a remote file path for SFTP read operations.
     */
    fun requireAllowedReadPath(
        allowedRemoteDirs: List<String>,
        remotePath: String,
    ): String {
        val normalizedTarget = requireAllowedRemoteDirectory(allowedRemoteDirs, remotePath)
        if (isSensitiveCredentialReadPath(normalizedTarget)) {
            throw SecurityException("Reading sensitive credential path '$normalizedTarget' is forbidden.")
        }
        return normalizedTarget
    }

    /**
     * Validates a remote file path for SFTP write operations.
     */
    fun requireAllowedWritePath(
        allowedRemoteDirs: List<String>,
        remotePath: String,
    ): String {
        val normalizedTarget = requireAllowedRemoteDirectory(allowedRemoteDirs, remotePath)
        if (isProtectedSshPersistencePath(normalizedTarget)) {
            throw SecurityException("Modifying SSH authentication file '$normalizedTarget' is forbidden.")
        }
        return normalizedTarget
    }

    /**
     * Inspects a remote shell command for unauthorized destructive patterns before requesting user
     * approval or opening an SSH exec channel.
     *
     * Throws [SecurityException] if [normalizedWorkingDir] is outside [allowedRemoteDirs] or if
     * [command] matches any forbidden destructive / privilege-persistence pattern.
     */
    fun validateRemoteCommand(
        command: String,
        normalizedWorkingDir: String,
        allowedRemoteDirs: List<String>,
    ) {
        // Re-verify working directory containment as defense in depth.
        requireAllowedRemoteDirectory(allowedRemoteDirs, normalizedWorkingDir)

        if (command.isBlank()) {
            throw SecurityException("Remote SSH command must not be blank.")
        }
        if (command.contains('\u0000')) {
            throw SecurityException("Remote SSH command contains NUL byte.")
        }

        if (AUTHORIZED_KEYS_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked unauthorized SSH authorized_keys modification/access.")
        }
        if (FORK_BOMB_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked fork bomb pattern in remote SSH command.")
        }
        if (RM_NO_PRESERVE_ROOT_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked 'rm --no-preserve-root' in remote SSH command.")
        }
        if (RM_ROOT_OR_WILDCARD_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked catastrophic root removal ('rm ... /') in remote SSH command.")
        }
        if (RM_PROTECTED_SYSTEM_DIR_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked destructive 'rm' targeting protected system directory.")
        }
        if (RM_HOME_ROOT_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked destructive 'rm' targeting home directory root.")
        }
        if (DISK_WIPE_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked disk/block-device destructive command.")
        }
        if (POWER_CONTROL_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked host power/reboot control command.")
        }
        if (SENSITIVE_ETC_FILE_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked access/modification of sensitive system authentication files.")
        }
        if (SYSTEM_DIR_REDIRECT_WRITE_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked shell redirection writing to protected system directory.")
        }
        if (SYSTEM_DIR_MUTATION_CMD_PATTERN.containsMatchIn(command)) {
            throw SecurityException("Blocked mutating command targeting protected system directory.")
        }
    }

    /**
     * Quotes a POSIX shell argument safely using single quotes (`'` -> `'\''`).
     */
    fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * Builds the `cd '<dir>' && <command>` wrapper used on the SSH exec channel.
     */
    fun buildScopedExecCommand(normalizedWorkingDir: String, command: String): String =
        "cd ${shellSingleQuote(normalizedWorkingDir)} && $command"

    internal fun normalizeValidAllowlist(allowedRemoteDirs: List<String>): List<String> =
        allowedRemoteDirs.mapNotNull { raw ->
            runCatching { normalizePosixPath(raw) }
                .getOrNull()
                ?.takeUnless { isProtectedSystemPath(it) }
        }.distinct()

    internal fun isPathWithinDirectory(normalizedTarget: String, normalizedAllowedDir: String): Boolean {
        if (normalizedAllowedDir == "/") return false
        return normalizedTarget == normalizedAllowedDir ||
            normalizedTarget.startsWith("$normalizedAllowedDir/")
    }

    private fun isProtectedSystemPath(normalizedPath: String): Boolean {
        if (normalizedPath == "/") return true
        return PROTECTED_SYSTEM_ROOTS.any { root ->
            normalizedPath == root || normalizedPath.startsWith("$root/")
        }
    }

    private fun isProtectedSshPersistencePath(normalizedPath: String): Boolean {
        val lower = normalizedPath.lowercase()
        return lower.endsWith("/.ssh/authorized_keys") ||
            lower.endsWith("/.ssh/authorized_keys2") ||
            lower.endsWith("/.ssh/config") ||
            lower.endsWith("/.ssh/known_hosts") ||
            lower.contains("/.ssh/id_")
    }

    private fun isSensitiveCredentialReadPath(normalizedPath: String): Boolean {
        val lower = normalizedPath.lowercase()
        return lower == "/etc/shadow" ||
            lower == "/etc/gshadow" ||
            lower.contains("/.ssh/id_") && !lower.endsWith(".pub")
    }

    companion object {
        private val PROTECTED_SYSTEM_ROOTS = listOf(
            "/etc",
            "/usr",
            "/bin",
            "/sbin",
            "/boot",
            "/dev",
            "/proc",
            "/sys",
            "/lib",
            "/lib64",
            "/run",
        )

        private val AUTHORIZED_KEYS_PATTERN = Regex(
            """(?i)(?:^|[\s/'";&|])authorized_keys2?(?:$|[\s/'";&|])""",
        )

        private val FORK_BOMB_PATTERN = Regex(
            """:\(\)\s*\{[^\}]*:\s*\|\s*:[^\}]*\}\s*;\s*:""",
        )

        private val RM_NO_PRESERVE_ROOT_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?rm\b[^\n;&|]*--no-preserve-root""",
        )

        // Matches `rm -rf /`, `rm -fr /*`, `rm -r -f /`, `rm -rf '/'`, without blocking `rm -rf /home/ubuntu/work/build`.
        private val RM_ROOT_OR_WILDCARD_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?rm\b[^\n;&|]*\s['"]?/+\*?['"]?(?:$|\s|[;&|)])""",
        )

        private val RM_PROTECTED_SYSTEM_DIR_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?rm\b[^\n;&|]*\s['"]?/(?:etc|usr|bin|sbin|boot|dev|proc|sys|lib|lib64|var|root)(?:/|\s|$|[;&|)'"])""",
        )

        private val RM_HOME_ROOT_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?rm\b[^\n;&|]*\s['"]?(?:~|\${'$'}HOME|\${'$'}\{HOME\}|/home)(?:/\*?)?['"]?(?:$|\s|[;&|)])""",
        )

        private val DISK_WIPE_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?(?:mkfs(?:\.[a-z0-9]+)?\b|wipefs\b|shred\b[^\n;&|]*/dev/|dd\b[^\n;&|]*\bof=/dev/(?!null(?:\s|$|[;&|)])))""",
        )

        private val POWER_CONTROL_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?(?:shutdown|reboot|poweroff|halt|init\s+[06]|systemctl\s+(?:poweroff|reboot|halt))\b""",
        )

        private val SENSITIVE_ETC_FILE_PATTERN = Regex(
            """(?i)/etc/(?:shadow|gshadow|sudoers|passwd|ssh/sshd_config)\b""",
        )

        // Blocks shell redirections into system directories while permitting harmless `>/dev/null` / `2>/dev/null`.
        private val SYSTEM_DIR_REDIRECT_WRITE_PATTERN = Regex(
            """(?i)(?:>>?|\btee\s+(?:-a\s+)?)\s*['"]?/(?:(?:etc|usr|bin|sbin|boot|proc|sys|lib|lib64)(?:/|\s|$)|dev/(?!null(?:\s|$|[;&|)'"])))""",
        )

        private val SYSTEM_DIR_MUTATION_CMD_PATTERN = Regex(
            """(?i)(?:^|[;&|(\n]\s*)(?:sudo\s+)?(?:chmod|chown|mv|truncate|ln|install|sed\s+-i)\b[^\n;&|]*\s['"]?/(?:etc|usr|bin|sbin|boot|lib|lib64)(?:/|\s|$|[;&|)'"])""",
        )
    }
}
