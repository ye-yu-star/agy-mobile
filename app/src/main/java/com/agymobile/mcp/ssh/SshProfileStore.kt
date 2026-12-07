package com.agymobile.mcp.ssh

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.agymobile.contract.SshHostRecord
import com.agymobile.contract.SshProfileRepository
import com.agymobile.contract.SshProfileSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Redacts private key blocks, passwords, passphrases, and Bearer tokens before diagnostic strings
 * leave the SSH MCP subsystem.
 */
object SshLogRedactor {
    private val pemKeyRegex = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
    )
    private val authHeaderRegex = Regex(
        """(?i)(Authorization\s*:\s*(?:Bearer|Basic|Token)\s+)(\S+)""",
    )
    private val bearerTokenRegex = Regex(
        """(?i)\b(Bearer\s+)([A-Za-z0-9._\-+/=]{8,})""",
    )
    private val sshPassRegex = Regex(
        """(?i)(\bsshpass\s+-p\s+)(['"]?)([^\s'"]+)\2""",
    )
    private val kvSecretRegex = Regex(
        """(?i)\b([A-Z0-9_]*(?:PASSWORD|PASSWD|PASSPHRASE|PRIVATE_KEY|SECRET|TOKEN))\b(\s*[=:]\s*)(['"]?)([^\s'"]+)\3""",
    )

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var sanitized = pemKeyRegex.replace(raw, "[REDACTED_PRIVATE_KEY]")
        sanitized = authHeaderRegex.replace(sanitized) { "${it.groupValues[1]}[REDACTED]" }
        sanitized = bearerTokenRegex.replace(sanitized) { "${it.groupValues[1]}[REDACTED]" }
        sanitized = sshPassRegex.replace(sanitized) { "${it.groupValues[1]}[REDACTED]" }
        sanitized = kvSecretRegex.replace(sanitized) { "${it.groupValues[1]}${it.groupValues[2]}[REDACTED]" }
        return sanitized
    }
}

/**
 * Encrypted secret storage abstraction for SSH private keys, optional passphrases, and passwords.
 *
 * Compatible with Android Keystore AES-256-GCM encryption ([AndroidKeystoreSshSecretVault]),
 * custom callback adapters ([CallbackSshSecretVault]), and JVM tests ([InMemorySshSecretVault]).
 */
interface SshSecretVault {
    suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray? = null,
    ): Result<Unit>

    suspend fun loadSecret(profileId: String): Result<SshProfileSecret?>
    suspend fun hasSecret(profileId: String): Boolean
    suspend fun clearSecret(profileId: String): Result<Unit>
    suspend fun clearAll(): Result<Unit>
}

/**
 * Callback-backed [SshSecretVault] adapter so the integration layer can bridge into an existing
 * Keystore / `CredentialStore`-style secret manager if desired.
 */
class CallbackSshSecretVault(
    private val onSave: suspend (profileId: String, secret: CharArray, passphrase: CharArray?) -> Result<Unit>,
    private val onLoad: suspend (profileId: String) -> Result<SshProfileSecret?>,
    private val onHas: suspend (profileId: String) -> Boolean,
    private val onClear: suspend (profileId: String) -> Result<Unit>,
    private val onClearAll: suspend () -> Result<Unit> = { Result.success(Unit) },
) : SshSecretVault {
    override suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray?,
    ): Result<Unit> = onSave(profileId, secret, passphrase)

    override suspend fun loadSecret(profileId: String): Result<SshProfileSecret?> = onLoad(profileId)
    override suspend fun hasSecret(profileId: String): Boolean = onHas(profileId)
    override suspend fun clearSecret(profileId: String): Result<Unit> = onClear(profileId)
    override suspend fun clearAll(): Result<Unit> = onClearAll()
}

/**
 * Thread-safe in-memory [SshSecretVault] for deterministic JVM unit tests.
 * Wipes stored [CharArray] copies whenever overwritten or cleared.
 */
class InMemorySshSecretVault : SshSecretVault {
    private data class StoredEntry(
        val secret: CharArray,
        val passphrase: CharArray?,
    ) {
        fun wipe() {
            secret.fill('\u0000')
            passphrase?.fill('\u0000')
        }
    }

    private val mutex = Mutex()
    private val entries = linkedMapOf<String, StoredEntry>()

    override suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray?,
    ): Result<Unit> = mutex.withLock {
        runCatching {
            require(profileId.isNotBlank()) { "Profile ID must not be blank." }
            require(secret.isNotEmpty()) { "SSH secret must not be empty." }
            entries.remove(profileId)?.wipe()
            entries[profileId] = StoredEntry(
                secret = secret.copyOf(),
                passphrase = passphrase?.takeIf { it.isNotEmpty() }?.copyOf(),
            )
        }
    }

    override suspend fun loadSecret(profileId: String): Result<SshProfileSecret?> = mutex.withLock {
        val entry = entries[profileId] ?: return@withLock Result.success(null)
        Result.success(
            SshProfileSecret(
                secret = entry.secret.copyOf(),
                passphrase = entry.passphrase?.copyOf(),
            ),
        )
    }

    override suspend fun hasSecret(profileId: String): Boolean = mutex.withLock {
        entries.containsKey(profileId)
    }

    override suspend fun clearSecret(profileId: String): Result<Unit> = mutex.withLock {
        entries.remove(profileId)?.wipe()
        Result.success(Unit)
    }

    override suspend fun clearAll(): Result<Unit> = mutex.withLock {
        entries.values.forEach(StoredEntry::wipe)
        entries.clear()
        Result.success(Unit)
    }
}

/**
 * Encrypts SSH private keys, optional passphrases, and passwords using an Android Keystore
 * AES-256-GCM key and stores only authenticated ciphertext envelopes in a dedicated private
 * `SharedPreferences` file (never mixed with plain profile metadata).
 */
class AndroidKeystoreSshSecretVault(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    private val prefsName: String = DEFAULT_PREFS_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SshSecretVault {

    private val appContext: Context = context.applicationContext ?: context
    private val mutex = Mutex()
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray?,
    ): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                require(profileId.isNotBlank()) { "Profile ID must not be blank." }
                require(secret.isNotEmpty()) { "SSH secret must not be empty." }
                val encryptedSecret = encryptChars(secret)
                val encryptedPassphrase = passphrase?.takeIf { it.isNotEmpty() }?.let(::encryptChars)
                val editor = prefs.edit().putString(secretKey(profileId), encryptedSecret)
                if (encryptedPassphrase != null) {
                    editor.putString(passphraseKey(profileId), encryptedPassphrase)
                } else {
                    editor.remove(passphraseKey(profileId))
                }
                check(editor.commit()) { "Failed to commit encrypted SSH secret." }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun loadSecret(profileId: String): Result<SshProfileSecret?> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val encSecret = prefs.getString(secretKey(profileId), null) ?: return@runCatching null
                val plainSecret = decryptToChars(encSecret)
                val plainPassphrase = prefs.getString(passphraseKey(profileId), null)
                    ?.let(::decryptToChars)
                SshProfileSecret(secret = plainSecret, passphrase = plainPassphrase)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun hasSecret(profileId: String): Boolean = mutex.withLock {
        withContext(ioDispatcher) {
            prefs.contains(secretKey(profileId))
        }
    }

    override suspend fun clearSecret(profileId: String): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                prefs.edit()
                    .remove(secretKey(profileId))
                    .remove(passphraseKey(profileId))
                    .commit()
                Unit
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

    private fun secretKey(profileId: String): String = "enc_secret_$profileId"
    private fun passphraseKey(profileId: String): String = "enc_passphrase_$profileId"

    private fun encryptChars(chars: CharArray): String {
        val byteBuffer: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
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
            return Base64.getEncoder().encodeToString(envelope)
        } finally {
            plainBytes.fill(0)
            if (byteBuffer.hasArray()) {
                byteBuffer.array().fill(0)
            }
        }
    }

    private fun decryptToChars(encoded: String): CharArray {
        val envelope = Base64.getDecoder().decode(encoded)
        require(envelope.size > 3) { "Corrupted encrypted SSH secret payload." }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported SSH ciphertext version: ${envelope[0]}" }
        val ivLength = envelope[1].toInt() and 0xFF
        require(ivLength in 12..32 && envelope.size > 2 + ivLength) { "Invalid GCM IV length: $ivLength" }

        val iv = envelope.copyOfRange(2, 2 + ivLength)
        val cipherBytes = envelope.copyOfRange(2 + ivLength, envelope.size)
        val secretKey = getExistingSecretKey()
            ?: throw IllegalStateException("Android Keystore key '$keyAlias' is missing.")
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        val charBuffer = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(plainBytes))
        return try {
            val chars = CharArray(charBuffer.remaining())
            charBuffer.get(chars)
            chars
        } finally {
            plainBytes.fill(0)
            if (charBuffer.hasArray()) {
                charBuffer.array().fill('\u0000')
            }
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
        const val DEFAULT_KEY_ALIAS: String = "agy_mobile_ssh_secrets_aes256"
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_ssh_secure_vault"

        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION: String = "AES/GCM/NoPadding"
        private const val AES_KEY_SIZE_BITS: Int = 256
        private const val GCM_TAG_BITS: Int = 128
        private const val ENVELOPE_VERSION: Byte = 1
    }
}

internal object SshProfileMetadataCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun validateAndSanitize(profile: SshHostRecord): SshHostRecord {
        val id = profile.id.trim()
        val name = profile.name.trim()
        val host = profile.host.trim()
        val username = profile.username.trim()
        require(id.isNotEmpty()) { "SSH profile id must not be blank." }
        require(name.isNotEmpty()) { "SSH profile name must not be blank." }
        require(host.isNotEmpty()) { "SSH profile host must not be blank." }
        require(profile.port in 1..65535) { "SSH port must be between 1 and 65535 (got ${profile.port})." }
        require(username.isNotEmpty()) { "SSH username must not be blank." }

        val cleanedDirs = profile.allowedRemoteDirs
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        return profile.copy(
            id = id,
            name = name,
            host = host,
            username = username,
            allowedRemoteDirs = cleanedDirs,
            pinnedHostKeySha256 = profile.pinnedHostKeySha256?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    fun encodeProfiles(profiles: List<SshHostRecord>): String = json.encodeToString(profiles)

    fun decodeProfiles(raw: String?): List<SshHostRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<SshHostRecord>>(raw)
        }.getOrDefault(emptyList())
    }
}

/**
 * Android `SharedPreferences`-backed [SshProfileRepository].
 *
 * Persists ONLY non-sensitive [SshHostRecord] metadata and the active profile ID in plain
 * `SharedPreferences`; all private keys, passphrases, and passwords are stored exclusively in
 * [secretVault] (defaulting to [AndroidKeystoreSshSecretVault]).
 */
class SharedPreferencesSshProfileRepository(
    context: Context,
    private val secretVault: SshSecretVault = AndroidKeystoreSshSecretVault(context),
    private val prefsName: String = DEFAULT_PREFS_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SshProfileRepository {

    private val appContext: Context = context.applicationContext ?: context
    private val mutex = Mutex()
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    private val _profilesFlow = MutableStateFlow<List<SshHostRecord>>(emptyList())
    override val profilesFlow: StateFlow<List<SshHostRecord>> = _profilesFlow.asStateFlow()

    private val _activeProfileIdFlow = MutableStateFlow<String?>(null)
    override val activeProfileIdFlow: StateFlow<String?> = _activeProfileIdFlow.asStateFlow()

    init {
        _profilesFlow.value = SshProfileMetadataCodec.decodeProfiles(prefs.getString(KEY_PROFILES_JSON, null))
        _activeProfileIdFlow.value = prefs.getString(KEY_ACTIVE_PROFILE_ID, null)?.takeIf { it.isNotBlank() }
    }

    override suspend fun listProfiles(): List<SshHostRecord> = mutex.withLock {
        _profilesFlow.value
    }

    override suspend fun getProfile(profileId: String): SshHostRecord? = mutex.withLock {
        _profilesFlow.value.firstOrNull { it.id == profileId }
    }

    override suspend fun upsertProfile(profile: SshHostRecord): Result<SshHostRecord> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val sanitized = SshProfileMetadataCodec.validateAndSanitize(profile)
                val updated = _profilesFlow.value.filterNot { it.id == sanitized.id } + sanitized
                val encoded = SshProfileMetadataCodec.encodeProfiles(updated)
                val committed = prefs.edit().putString(KEY_PROFILES_JSON, encoded).commit()
                check(committed) { "Failed to persist SSH host profiles to SharedPreferences." }
                _profilesFlow.value = updated
                sanitized
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun deleteProfile(profileId: String): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val updated = _profilesFlow.value.filterNot { it.id == profileId }
                val encoded = SshProfileMetadataCodec.encodeProfiles(updated)
                val editor = prefs.edit().putString(KEY_PROFILES_JSON, encoded)
                val clearActive = _activeProfileIdFlow.value == profileId
                if (clearActive) {
                    editor.remove(KEY_ACTIVE_PROFILE_ID)
                }
                check(editor.commit()) { "Failed to delete SSH host profile from SharedPreferences." }
                _profilesFlow.value = updated
                if (clearActive) {
                    _activeProfileIdFlow.value = null
                }
                secretVault.clearSecret(profileId).getOrThrow()
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun getActiveProfileId(): String? = mutex.withLock {
        _activeProfileIdFlow.value
    }

    override suspend fun setActiveProfileId(profileId: String?): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val normalized = profileId?.trim()?.takeIf { it.isNotEmpty() }
                if (normalized != null && _profilesFlow.value.none { it.id == normalized }) {
                    throw IllegalArgumentException("Unknown SSH profile id '$normalized'.")
                }
                val editor = prefs.edit()
                if (normalized != null) {
                    editor.putString(KEY_ACTIVE_PROFILE_ID, normalized)
                } else {
                    editor.remove(KEY_ACTIVE_PROFILE_ID)
                }
                check(editor.commit()) { "Failed to persist active SSH profile id." }
                _activeProfileIdFlow.value = normalized
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray?,
    ): Result<Unit> = secretVault.saveSecret(profileId, secret, passphrase)

    override suspend fun loadSecret(profileId: String): Result<SshProfileSecret?> =
        secretVault.loadSecret(profileId)

    override suspend fun hasSecret(profileId: String): Boolean =
        secretVault.hasSecret(profileId)

    override suspend fun clearSecret(profileId: String): Result<Unit> =
        secretVault.clearSecret(profileId)

    companion object {
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_ssh_profiles"

        private const val KEY_PROFILES_JSON: String = "ssh_host_profiles_json"
        private const val KEY_ACTIVE_PROFILE_ID: String = "ssh_active_profile_id"
    }
}

/**
 * Pure JVM thread-safe [SshProfileRepository] for unit tests.
 */
class InMemorySshProfileRepository(
    initialProfiles: List<SshHostRecord> = emptyList(),
    initialActiveProfileId: String? = null,
    private val secretVault: SshSecretVault = InMemorySshSecretVault(),
) : SshProfileRepository {

    private val mutex = Mutex()

    private val _profilesFlow = MutableStateFlow(
        initialProfiles.map(SshProfileMetadataCodec::validateAndSanitize),
    )
    override val profilesFlow: StateFlow<List<SshHostRecord>> = _profilesFlow.asStateFlow()

    private val _activeProfileIdFlow = MutableStateFlow(
        initialActiveProfileId?.takeIf { id -> _profilesFlow.value.any { it.id == id } },
    )
    override val activeProfileIdFlow: StateFlow<String?> = _activeProfileIdFlow.asStateFlow()

    override suspend fun listProfiles(): List<SshHostRecord> = mutex.withLock {
        _profilesFlow.value
    }

    override suspend fun getProfile(profileId: String): SshHostRecord? = mutex.withLock {
        _profilesFlow.value.firstOrNull { it.id == profileId }
    }

    override suspend fun upsertProfile(profile: SshHostRecord): Result<SshHostRecord> = mutex.withLock {
        runCatching {
            val sanitized = SshProfileMetadataCodec.validateAndSanitize(profile)
            _profilesFlow.value = _profilesFlow.value.filterNot { it.id == sanitized.id } + sanitized
            sanitized
        }
    }

    override suspend fun deleteProfile(profileId: String): Result<Unit> = mutex.withLock {
        runCatching {
            _profilesFlow.value = _profilesFlow.value.filterNot { it.id == profileId }
            if (_activeProfileIdFlow.value == profileId) {
                _activeProfileIdFlow.value = null
            }
            secretVault.clearSecret(profileId).getOrThrow()
        }
    }

    override suspend fun getActiveProfileId(): String? = mutex.withLock {
        _activeProfileIdFlow.value
    }

    override suspend fun setActiveProfileId(profileId: String?): Result<Unit> = mutex.withLock {
        runCatching {
            val normalized = profileId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalized != null && _profilesFlow.value.none { it.id == normalized }) {
                throw IllegalArgumentException("Unknown SSH profile id '$normalized'.")
            }
            _activeProfileIdFlow.value = normalized
        }
    }

    override suspend fun saveSecret(
        profileId: String,
        secret: CharArray,
        passphrase: CharArray?,
    ): Result<Unit> = secretVault.saveSecret(profileId, secret, passphrase)

    override suspend fun loadSecret(profileId: String): Result<SshProfileSecret?> =
        secretVault.loadSecret(profileId)

    override suspend fun hasSecret(profileId: String): Boolean =
        secretVault.hasSecret(profileId)

    override suspend fun clearSecret(profileId: String): Result<Unit> =
        secretVault.clearSecret(profileId)
}
