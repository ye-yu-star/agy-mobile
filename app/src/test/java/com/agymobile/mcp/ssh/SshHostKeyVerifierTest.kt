package com.agymobile.mcp.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class SshHostKeyVerifierTest {

    private val verifier = SshHostKeyVerifier()
    private val keyA = "ssh-ed25519-sample-public-key-blob-node-a".toByteArray(Charsets.UTF_8)
    private val keyB = "ssh-ed25519-sample-public-key-blob-mitm-attacker".toByteArray(Charsets.UTF_8)

    @Test
    fun `computes OpenSSH compatible SHA-256 base64 unpadded fingerprint`() {
        val expectedDigest = MessageDigest.getInstance("SHA-256").digest(keyA)
        val expected = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(expectedDigest)

        val actual = verifier.computeSha256Fingerprint(keyA)
        assertEquals(expected, actual)
        assertFalse(actual.endsWith("="))
    }

    @Test
    fun `first connection without pinned key returns fingerprint for confirmation and fails closed by default`() {
        val expectedFp = verifier.computeSha256Fingerprint(keyA)

        val result = verifier.verify(
            observedKeyBytes = keyA,
            pinnedFingerprintSha256 = null,
            allowTrustOnFirstUse = false,
        )
        assertTrue(result is HostKeyVerificationResult.UnpinnedRequiresConfirmation)
        assertEquals(expectedFp, result.observedFingerprintSha256)

        val ex = assertThrows(SshHostKeyException::class.java) {
            verifier.requireVerified(keyA, pinnedFingerprintSha256 = null, allowTrustOnFirstUse = false)
        }
        assertFalse(ex.isMismatchMitm)
        assertEquals(expectedFp, ex.observedFingerprintSha256)
    }

    @Test
    fun `first connection with explicit TOFU opt-in accepts and returns observed fingerprint`() {
        val expectedFp = verifier.computeSha256Fingerprint(keyA)

        val result = verifier.requireVerified(
            observedKeyBytes = keyA,
            pinnedFingerprintSha256 = "",
            allowTrustOnFirstUse = true,
        )
        assertTrue(result is HostKeyVerificationResult.TrustOnFirstUseAccepted)
        assertEquals(expectedFp, result.observedFingerprintSha256)
    }

    @Test
    fun `pinned fingerprint match passes regardless of prefix casing or trailing base64 padding`() {
        val canonical = verifier.computeSha256Fingerprint(keyA)
        val rawBase64 = canonical.removePrefix("SHA256:")

        assertTrue(verifier.verify(keyA, canonical) is HostKeyVerificationResult.Matched)
        assertTrue(verifier.verify(keyA, "sha256:$rawBase64=") is HostKeyVerificationResult.Matched)
        assertTrue(verifier.verify(keyA, "  $rawBase64  ") is HostKeyVerificationResult.Matched)
    }

    @Test
    fun `fingerprint mismatch strictly rejects as MITM even if allowTrustOnFirstUse is true`() {
        val pinnedA = verifier.computeSha256Fingerprint(keyA)
        val observedB = verifier.computeSha256Fingerprint(keyB)

        val result = verifier.verify(
            observedKeyBytes = keyB,
            pinnedFingerprintSha256 = pinnedA,
            allowTrustOnFirstUse = true,
        )
        assertTrue(result is HostKeyVerificationResult.MismatchMitmDetected)
        val mismatch = result as HostKeyVerificationResult.MismatchMitmDetected
        assertEquals(pinnedA, mismatch.expectedFingerprintSha256)
        assertEquals(observedB, mismatch.observedFingerprintSha256)

        val ex = assertThrows(SshHostKeyException::class.java) {
            verifier.requireVerified(
                observedKeyBytes = keyB,
                pinnedFingerprintSha256 = pinnedA,
                allowTrustOnFirstUse = true,
            )
        }
        assertTrue(ex.isMismatchMitm)
        assertEquals(pinnedA, ex.expectedFingerprintSha256)
        assertEquals(observedB, ex.observedFingerprintSha256)
        assertTrue(ex.message.orEmpty().contains("MITM", ignoreCase = true))
    }

    @Test
    fun `malformed pinned fingerprint fails closed as mismatch`() {
        val result = verifier.verify(
            observedKeyBytes = keyA,
            pinnedFingerprintSha256 = "not valid $$$ fingerprint",
            allowTrustOnFirstUse = true,
        )
        assertTrue(result is HostKeyVerificationResult.MismatchMitmDetected)
    }
}
