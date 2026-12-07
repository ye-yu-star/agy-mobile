package com.agymobile.mcp.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SshPathGuardTest {

    private val guard = SshPathGuard()
    private val workAllowlist = listOf("/home/ubuntu/work", "/srv/projects")

    @Test
    fun `normalizes POSIX paths by collapsing dots, double dots, and repeated slashes`() {
        assertEquals("/home/ubuntu/work", guard.normalizePosixPath("/home/ubuntu/work/"))
        assertEquals("/home/ubuntu/work/app", guard.normalizePosixPath("/home//ubuntu/./work/sub/../app/"))
        assertEquals("/", guard.normalizePosixPath("/../../../"))
        assertEquals("/etc/passwd", guard.normalizePosixPath("/home/ubuntu/work/../../../etc/passwd"))
    }

    @Test
    fun `rejects blank, relative, home-tilde, and control-character paths`() {
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("") }
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("   ") }
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("relative/path") }
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("~/work") }
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("/home/ubuntu/work\u0000evil") }
        assertThrows(SecurityException::class.java) { guard.normalizePosixPath("/home/ubuntu/work\nrm -rf /") }
    }

    @Test
    fun `enforces allowlist containment and blocks dot-dot traversal and sibling prefix tricks`() {
        assertTrue(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work"))
        assertTrue(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work/repo/src"))
        assertTrue(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work/a/../b"))
        assertTrue(guard.isRemoteDirectoryAllowed(workAllowlist, "/srv/projects/api"))

        // Traversal escapes
        assertFalse(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work/../secrets"))
        assertFalse(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work/../../etc/passwd"))

        // Sibling prefix collision must NEVER pass
        assertFalse(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work2"))
        assertFalse(guard.isRemoteDirectoryAllowed(workAllowlist, "/home/ubuntu/work-evil/file"))

        assertThrows(SecurityException::class.java) {
            guard.requireAllowedRemoteDirectory(workAllowlist, "/home/ubuntu/work/../../etc")
        }
    }

    @Test
    fun `empty allowlist or protected system roots fail closed by default`() {
        assertFalse(guard.isRemoteDirectoryAllowed(emptyList(), "/home/ubuntu/work"))
        assertThrows(SecurityException::class.java) {
            guard.requireAllowedRemoteDirectory(emptyList(), "/home/ubuntu/work")
        }

        // Even if someone misconfigures "/" or "/etc" in allowlist, protected system paths are rejected
        assertFalse(guard.isRemoteDirectoryAllowed(listOf("/"), "/etc"))
        assertFalse(guard.isRemoteDirectoryAllowed(listOf("/"), "/home/ubuntu/work"))
        assertFalse(guard.isRemoteDirectoryAllowed(listOf("/etc"), "/etc/hosts"))
        assertFalse(guard.isRemoteDirectoryAllowed(listOf("/usr"), "/usr/bin/env"))
    }

    @Test
    fun `blocks writes to SSH persistence files even inside an allowed home directory`() {
        val broadHomeAllowlist = listOf("/home/ubuntu")

        assertEquals(
            "/home/ubuntu/notes.txt",
            guard.requireAllowedWritePath(broadHomeAllowlist, "/home/ubuntu/notes.txt"),
        )
        assertThrows(SecurityException::class.java) {
            guard.requireAllowedWritePath(broadHomeAllowlist, "/home/ubuntu/.ssh/authorized_keys")
        }
        assertThrows(SecurityException::class.java) {
            guard.requireAllowedWritePath(broadHomeAllowlist, "/home/ubuntu/.ssh/id_ed25519")
        }
        assertThrows(SecurityException::class.java) {
            guard.requireAllowedReadPath(broadHomeAllowlist, "/home/ubuntu/.ssh/id_rsa")
        }
    }

    @Test
    fun `blocks high-risk destructive commands and unauthorized authorized_keys edits`() {
        val dangerousCommands = listOf(
            "rm -rf /",
            "rm -fr /*",
            "sudo rm -rf /etc/nginx",
            "rm -rf /usr/local",
            "rm --no-preserve-root -rf /tmp/x",
            "echo 'ssh-ed25519 AAAA...' >> ~/.ssh/authorized_keys",
            "cat key.pub | tee -a /home/ubuntu/.ssh/authorized_keys",
            "dd if=/dev/zero of=/dev/sda bs=1M",
            "mkfs.ext4 /dev/nvme0n1p1",
            ":(){ :|:& };:",
            ":() { : | : ; }; :",
            ":() { :|:& };:",
            ":(){ : | : & }; :",
            "sudo shutdown -h now",
            "echo '0.0.0.0 foo' > /etc/hosts",
            "chmod 777 /etc/sudoers",
            "cat /etc/shadow",
        )

        for (cmd in dangerousCommands) {
            assertThrows("Expected command to be blocked: $cmd", SecurityException::class.java) {
                guard.validateRemoteCommand(cmd, "/home/ubuntu/work", workAllowlist)
            }
        }
    }

    @Test
    fun `allows legitimate developer commands inside allowlisted working directory`() {
        val safeCommands = listOf(
            "ls -la",
            "git status && ./gradlew test",
            "rm -rf ./build",
            "rm -rf /home/ubuntu/work/dist",
            "which python3 2>/dev/null",
            "docker ps >/dev/null 2>&1 || true",
            "python3 -m pytest tests/",
        )

        for (cmd in safeCommands) {
            guard.validateRemoteCommand(cmd, "/home/ubuntu/work", workAllowlist)
        }
    }

    @Test
    fun `explicitly initializes SshPathGuard and blocks fork bomb variants without false positives`() {
        val freshGuard = SshPathGuard()
        val forkBombs = listOf(
            ":(){ :|:& };:",
            ":() { : | : ; }; :",
            ":() { :|:& };:",
            ":(){ : | : & }; :",
            "echo ok; :(){ :|:& };:",
        )
        for (cmd in forkBombs) {
            assertThrows("Expected fork bomb to be blocked: $cmd", SecurityException::class.java) {
                freshGuard.validateRemoteCommand(cmd, "/home/ubuntu/work", workAllowlist)
            }
        }

        // Benign commands containing braces or colons must still be allowed.
        freshGuard.validateRemoteCommand("""echo '{"status": "ok"}'""", "/home/ubuntu/work", workAllowlist)
        freshGuard.validateRemoteCommand("true; :", "/home/ubuntu/work", workAllowlist)
    }

    @Test
    fun `quotes working directory safely when building scoped exec command`() {
        val scoped = guard.buildScopedExecCommand("/home/ubuntu/work/it's here", "pwd")
        assertEquals("cd '/home/ubuntu/work/it'\\''s here' && pwd", scoped)
    }
}
