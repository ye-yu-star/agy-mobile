package com.agymobile.mcp.ssh

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * Outcome of verifying an observed SSH server host public key against a profile's pinned SHA-256
 * fingerprint.
 */
sealed interface HostKeyVerificationResult {
    val observedFingerprintSha256: String

    /** Observed key matched the profile's existing pinned fingerprint. */
    data class Matched(
        override val observedFingerprintSha256: String,
    ) : HostKeyVerificationResult

    /** Profile had no pinned fingerprint yet, and caller explicitly opted into TOFU pinning. */
    data class TrustOnFirstUseAccepted(
        override val observedFingerprintSha256: String,
    ) : HostKeyVerificationResult

    /** Profile has no pinned fingerprint yet and requires explicit user confirmation before trust. */
    data class UnpinnedRequiresConfirmation(
        override val observedFingerprintSha256: String,
    ) : HostKeyVerificationResult

    /** Observed key differs from the pinned fingerprint: strict MITM rejection. */
    data class MismatchMitmDetected(
        val expectedFingerprintSha256: String,
        override val observedFingerprintSha256: String,
    ) : HostKeyVerificationResult
}

/**
 * Security exception thrown whenever SSH host key verification refuses a connection (either because
 * the host key is unpinned and awaits TOFU confirmation, or because a pinned fingerprint changed
 * indicating a potential MITM attack).
 */
class SshHostKeyException(
    val observedFingerprintSha256: String,
    val expectedFingerprintSha256: String? = null,
    val isMismatchMitm: Boolean,
    message: String,
) : SecurityException(message)

/**
 * Computes OpenSSH-compatible SHA-256 host key fingerprints (`SHA256:<unpadded-base64>`) and
 * enforces strict TOFU + pinned-key MITM protection.
 *
 * Security invariants:
 * - Never silently skips `StrictHostKeyChecking`.
 * - Once a host key fingerprint is pinned, any change is strictly rejected with
 *   [HostKeyVerificationResult.MismatchMitmDetected] even if `allowTrustOnFirstUse = true`.
 * - Fingerprint equality uses constant-time [MessageDigest.isEqual].
 */
class SshHostKeyVerifier {

    /**
     * Computes the canonical OpenSSH SHA-256 fingerprint (`SHA256:<unpadded-base64>`) of the raw
     * SSH server public key blob.
     */
    fun computeSha256Fingerprint(publicKeyBytes: ByteArray): String {
        require(publicKeyBytes.isNotEmpty()) { "SSH host public key bytes must not be empty." }
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
        val encoded = Base64.getEncoder().withoutPadding().encodeToString(digest)
        return "$SHA256_PREFIX$encoded"
    }

    /**
     * Canonicalizes a user- or storage-supplied SHA-256 fingerprint string into
     * `SHA256:<unpadded-base64>`, throwing [IllegalArgumentException] if malformed.
     */
    fun normalizeFingerprint(rawFingerprint: String): String {
        val trimmed = rawFingerprint.trim()
        require(trimmed.isNotEmpty()) { "Pinned SSH host fingerprint must not be blank." }
        val withoutPrefix = if (trimmed.startsWith(SHA256_PREFIX, ignoreCase = true)) {
            trimmed.substring(SHA256_PREFIX.length)
        } else {
            trimmed
        }.trimEnd('=')

        require(withoutPrefix.isNotEmpty() && BASE64_BODY_REGEX.matches(withoutPrefix)) {
            "Invalid SHA-256 host key fingerprint format."
        }
        return "$SHA256_PREFIX$withoutPrefix"
    }

    /**
     * Verifies [observedKeyBytes] against [pinnedFingerprintSha256].
     *
     * - If [pinnedFingerprintSha256] is null/blank: returns [HostKeyVerificationResult.TrustOnFirstUseAccepted]
     *   when [allowTrustOnFirstUse] is true, or [HostKeyVerificationResult.UnpinnedRequiresConfirmation]
     *   otherwise.
     * - If [pinnedFingerprintSha256] is present: compares constant-time against the observed
     *   fingerprint and returns [HostKeyVerificationResult.Matched] or
     *   [HostKeyVerificationResult.MismatchMitmDetected]. [allowTrustOnFirstUse] can NEVER override
     *   a pinned fingerprint mismatch.
     */
    fun verify(
        observedKeyBytes: ByteArray,
        pinnedFingerprintSha256: String?,
        allowTrustOnFirstUse: Boolean = false,
    ): HostKeyVerificationResult {
        val observed = computeSha256Fingerprint(observedKeyBytes)
        if (pinnedFingerprintSha256.isNullOrBlank()) {
            return if (allowTrustOnFirstUse) {
                HostKeyVerificationResult.TrustOnFirstUseAccepted(observed)
            } else {
                HostKeyVerificationResult.UnpinnedRequiresConfirmation(observed)
            }
        }

        val normalizedExpected = runCatching { normalizeFingerprint(pinnedFingerprintSha256) }
            .getOrNull()
            ?: return HostKeyVerificationResult.MismatchMitmDetected(
                expectedFingerprintSha256 = pinnedFingerprintSha256.trim(),
                observedFingerprintSha256 = observed,
            )

        val matched = MessageDigest.isEqual(
            normalizedExpected.toByteArray(StandardCharsets.UTF_8),
            observed.toByteArray(StandardCharsets.UTF_8),
        )
        return if (matched) {
            HostKeyVerificationResult.Matched(observed)
        } else {
            HostKeyVerificationResult.MismatchMitmDetected(
                expectedFingerprintSha256 = normalizedExpected,
                observedFingerprintSha256 = observed,
            )
        }
    }

    /**
     * Convenience wrapper that throws [SshHostKeyException] when verification fails and returns
     * the verified fingerprint when allowed.
     */
    fun requireVerified(
        observedKeyBytes: ByteArray,
        pinnedFingerprintSha256: String?,
        allowTrustOnFirstUse: Boolean = false,
    ): HostKeyVerificationResult = when (val result = verify(observedKeyBytes, pinnedFingerprintSha256, allowTrustOnFirstUse)) {
        is HostKeyVerificationResult.Matched,
        is HostKeyVerificationResult.TrustOnFirstUseAccepted,
        -> result

        is HostKeyVerificationResult.UnpinnedRequiresConfirmation -> throw SshHostKeyException(
            observedFingerprintSha256 = result.observedFingerprintSha256,
            expectedFingerprintSha256 = null,
            isMismatchMitm = false,
            message = "Unpinned SSH host key (${result.observedFingerprintSha256}). Confirm fingerprint to trust and pin.",
        )

        is HostKeyVerificationResult.MismatchMitmDetected -> throw SshHostKeyException(
            observedFingerprintSha256 = result.observedFingerprintSha256,
            expectedFingerprintSha256 = result.expectedFingerprintSha256,
            isMismatchMitm = true,
            message = "MITM WARNING: SSH host key fingerprint changed! Expected ${result.expectedFingerprintSha256}, observed ${result.observedFingerprintSha256}. Connection rejected.",
        )
    }

    companion object {
        const val SHA256_PREFIX: String = "SHA256:"
        private val BASE64_BODY_REGEX = Regex("^[A-Za-z0-9+/]{16,128}$")
    }
}
