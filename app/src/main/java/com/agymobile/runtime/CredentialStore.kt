package com.agymobile.runtime

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.agymobile.contract.AuthMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StoredAuthMetadata(
    val activeMethod: AuthMethod?,
    val oauthAccountHint: String?,
    val authenticatedAtEpochMs: Long,
)

/**
 * Abstraction for persisting optional user-supplied `GEMINI_API_KEY` and non-secret auth metadata.
 * Android builds use [AndroidKeystoreCredentialStore]; JVM unit tests use [InMemoryCredentialStore].
 */
interface CredentialStore {
    suspend fun saveApiKey(apiKey: CharArray): Result<Unit>
    suspend fun loadApiKey(): Result<String?>
    suspend fun clearApiKey(): Result<Unit>
    suspend fun saveMetadata(metadata: StoredAuthMetadata): Result<Unit>
    suspend fun loadMetadata(): Result<StoredAuthMetadata?>
    suspend fun clearAll(): Result<Unit>
}

/**
 * Thread-safe in-memory [CredentialStore] implementation for deterministic JVM unit tests.
 */
class InMemoryCredentialStore : CredentialStore {
    private val mutex = Mutex()
    private var apiKeyChars: CharArray? = null
    private var metadata: StoredAuthMetadata? = null

    override suspend fun saveApiKey(apiKey: CharArray): Result<Unit> = mutex.withLock {
        runCatching {
            require(apiKey.isNotEmpty()) { "API key must not be empty." }
            apiKeyChars?.fill('\u0000')
            apiKeyChars = apiKey.copyOf()
        }
    }

    override suspend fun loadApiKey(): Result<String?> = mutex.withLock {
        Result.success(apiKeyChars?.let { String(it) })
    }

    override suspend fun clearApiKey(): Result<Unit> = mutex.withLock {
        apiKeyChars?.fill('\u0000')
        apiKeyChars = null
        Result.success(Unit)
    }

    override suspend fun saveMetadata(metadata: StoredAuthMetadata): Result<Unit> = mutex.withLock {
        this.metadata = metadata
        Result.success(Unit)
    }

    override suspend fun loadMetadata(): Result<StoredAuthMetadata?> = mutex.withLock {
        Result.success(metadata)
    }

    override suspend fun clearAll(): Result<Unit> = mutex.withLock {
        apiKeyChars?.fill('\u0000')
        apiKeyChars = null
        metadata = null
        Result.success(Unit)
    }
}

/**
 * Encrypts user-provided `GEMINI_API_KEY` with an Android Keystore AES-256-GCM key and stores the
 * authenticated ciphertext envelope in private `SharedPreferences`.
 */
class AndroidKeystoreCredentialStore(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    private val prefsName: String = DEFAULT_PREFS_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CredentialStore {

    private val appContext: Context = context.applicationContext ?: context
    private val mutex = Mutex()
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override suspend fun saveApiKey(apiKey: CharArray): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                require(apiKey.isNotEmpty()) { "API key must not be empty." }
                val encodedPayload = encryptChars(apiKey)
                val committed = prefs.edit()
                    .putString(PREF_ENCRYPTED_API_KEY, encodedPayload)
                    .commit()
                check(committed) { "Failed to commit encrypted API key to SharedPreferences." }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun loadApiKey(): Result<String?> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val encoded = prefs.getString(PREF_ENCRYPTED_API_KEY, null) ?: return@runCatching null
                decryptToString(encoded)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun clearApiKey(): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                prefs.edit().remove(PREF_ENCRYPTED_API_KEY).commit()
                Unit
            }
        }
    }

    override suspend fun saveMetadata(metadata: StoredAuthMetadata): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                prefs.edit()
                    .apply {
                        if (metadata.activeMethod != null) {
                            putString(PREF_ACTIVE_METHOD, metadata.activeMethod.name)
                        } else {
                            remove(PREF_ACTIVE_METHOD)
                        }
                        if (metadata.oauthAccountHint != null) {
                            putString(PREF_OAUTH_ACCOUNT_HINT, metadata.oauthAccountHint)
                        } else {
                            remove(PREF_OAUTH_ACCOUNT_HINT)
                        }
                        putLong(PREF_AUTHENTICATED_AT, metadata.authenticatedAtEpochMs)
                    }
                    .commit()
                Unit
            }
        }
    }

    override suspend fun loadMetadata(): Result<StoredAuthMetadata?> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val rawMethod = prefs.getString(PREF_ACTIVE_METHOD, null)
                val hint = prefs.getString(PREF_OAUTH_ACCOUNT_HINT, null)
                val timestamp = prefs.getLong(PREF_AUTHENTICATED_AT, 0L)
                if (rawMethod == null && hint == null && timestamp == 0L) {
                    return@runCatching null
                }
                val parsedMethod = rawMethod?.let { name ->
                    AuthMethod.entries.firstOrNull { it.name == name }
                }
                StoredAuthMetadata(
                    activeMethod = parsedMethod,
                    oauthAccountHint = hint,
                    authenticatedAtEpochMs = timestamp,
                )
            }
        }
    }

    override suspend fun clearAll(): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                prefs.edit().clear().commit()
                Unit
            }
        }
    }

    private fun encryptChars(chars: CharArray): String {
        val charBuffer = CharBuffer.wrap(chars)
        val byteBuffer: ByteBuffer = StandardCharsets.UTF_8.encode(charBuffer)
        val plainBytes = ByteArray(byteBuffer.remaining())
        byteBuffer.get(plainBytes)
        try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainBytes)

            val envelope = ByteArray(2 + iv.size + cipherBytes.size)
            envelope[0] = ENVELOPE_VERSION
            envelope[1] = iv.size.toByte()
            System.arraycopy(iv, 0, envelope, 2, iv.size)
            System.arraycopy(cipherBytes, 0, envelope, 2 + iv.size, cipherBytes.size)
            return Base64.encodeToString(envelope, Base64.NO_WRAP)
        } finally {
            plainBytes.fill(0)
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
        }
    }

    private fun decryptToString(encoded: String): String {
        val envelope = Base64.decode(encoded, Base64.NO_WRAP)
        require(envelope.size > 3) { "Corrupted encrypted API key payload." }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported ciphertext version: ${envelope[0]}" }
        val ivLength = envelope[1].toInt() and 0xFF
        require(ivLength in 12..32 && envelope.size > 2 + ivLength) { "Invalid GCM IV length: $ivLength" }

        val iv = envelope.copyOfRange(2, 2 + ivLength)
        val cipherBytes = envelope.copyOfRange(2 + ivLength, envelope.size)

        val secretKey = getExistingSecretKey()
            ?: throw IllegalStateException("Android Keystore key '$keyAlias' is missing.")
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return try {
            String(plainBytes, StandardCharsets.UTF_8)
        } finally {
            plainBytes.fill(0)
        }
    }

    private fun getExistingSecretKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(keyAlias, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val DEFAULT_KEY_ALIAS: String = "agy_mobile_gemini_api_key_aes256"
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_secure_credentials"

        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION: String = "AES/GCM/NoPadding"
        private const val AES_KEY_SIZE_BITS: Int = 256
        private const val GCM_TAG_BITS: Int = 128
        private const val ENVELOPE_VERSION: Byte = 1

        private const val PREF_ENCRYPTED_API_KEY: String = "encrypted_gemini_api_key"
        private const val PREF_ACTIVE_METHOD: String = "active_auth_method"
        private const val PREF_OAUTH_ACCOUNT_HINT: String = "oauth_account_hint"
        private const val PREF_AUTHENTICATED_AT: String = "authenticated_at_epoch_ms"
    }
}
