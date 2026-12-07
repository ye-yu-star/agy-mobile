package com.agymobile.engine

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.agymobile.contract.ActiveBrainRoute
import com.agymobile.contract.SecondaryApiProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted secret storage abstraction for Secondary API keys.
 *
 * Production uses [AndroidKeystoreApiKeyVault] backed by Android Keystore AES-256-GCM;
 * pure JVM unit tests inject [InMemoryApiKeyVault].
 */
interface SecondaryApiKeyVault {
    suspend fun saveApiKey(keyAlias: String, apiKey: CharArray): Result<Unit>
    suspend fun saveApiKey(keyAlias: String, apiKey: String): Result<Unit> =
        saveApiKey(keyAlias, apiKey.toCharArray())

    suspend fun loadApiKey(keyAlias: String): Result<CharArray?>
    suspend fun loadApiKeyString(keyAlias: String): Result<String?> =
        loadApiKey(keyAlias).map { chars ->
            if (chars == null) {
                null
            } else {
                try {
                    String(chars)
                } finally {
                    chars.fill('\u0000')
                }
            }
        }

    suspend fun hasApiKey(keyAlias: String): Boolean
    suspend fun clearApiKey(keyAlias: String): Result<Unit>
    suspend fun clearAll(): Result<Unit>
}

/**
 * Shared AES-256-GCM envelope codec compatible with Android Keystore keys and standard JVM AES keys.
 */
internal object AesGcmSecretEnvelopeCodec {
    private const val AES_GCM_TRANSFORMATION: String = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS: Int = 128
    private const val ENVELOPE_VERSION: Byte = 1

    fun encryptChars(chars: CharArray, secretKey: SecretKey): String {
        val byteBuffer: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val plainBytes = ByteArray(byteBuffer.remaining())
        byteBuffer.get(plainBytes)
        try {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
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

    fun decryptToChars(encoded: String, secretKey: SecretKey): CharArray {
        val envelope = Base64.getDecoder().decode(encoded)
        require(envelope.size > 3) { "Corrupted encrypted API key payload." }
        require(envelope[0] == ENVELOPE_VERSION) { "Unsupported ciphertext version: ${envelope[0]}" }
        val ivLength = envelope[1].toInt() and 0xFF
        require(ivLength in 12..32 && envelope.size > 2 + ivLength) { "Invalid GCM IV length: $ivLength" }

        val iv = envelope.copyOfRange(2, 2 + ivLength)
        val cipherBytes = envelope.copyOfRange(2 + ivLength, envelope.size)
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
}

/**
 * Thread-safe in-memory [SecondaryApiKeyVault] for deterministic JVM unit tests.
 * Wipes stored [CharArray] copies whenever overwritten or cleared.
 */
class InMemoryApiKeyVault : SecondaryApiKeyVault {
    private val mutex = Mutex()
    private val entries = linkedMapOf<String, CharArray>()

    override suspend fun saveApiKey(keyAlias: String, apiKey: CharArray): Result<Unit> = mutex.withLock {
        runCatching {
            val alias = keyAlias.trim()
            require(alias.isNotEmpty()) { "API key alias must not be blank." }
            require(apiKey.isNotEmpty() && apiKey.any { !it.isWhitespace() }) {
                "API key must not be blank."
            }
            entries.remove(alias)?.fill('\u0000')
            entries[alias] = apiKey.copyOf()
        }
    }

    override suspend fun loadApiKey(keyAlias: String): Result<CharArray?> = mutex.withLock {
        val alias = keyAlias.trim()
        val stored = entries[alias] ?: return@withLock Result.success(null)
        Result.success(stored.copyOf())
    }

    override suspend fun hasApiKey(keyAlias: String): Boolean = mutex.withLock {
        entries.containsKey(keyAlias.trim())
    }

    override suspend fun clearApiKey(keyAlias: String): Result<Unit> = mutex.withLock {
        entries.remove(keyAlias.trim())?.fill('\u0000')
        Result.success(Unit)
    }

    override suspend fun clearAll(): Result<Unit> = mutex.withLock {
        entries.values.forEach { it.fill('\u0000') }
        entries.clear()
        Result.success(Unit)
    }
}

/**
 * Encrypts Secondary API keys using an Android Keystore AES-256-GCM master key and stores only
 * authenticated ciphertext envelopes in a dedicated private `SharedPreferences` file.
 */
class AndroidKeystoreApiKeyVault(
    context: Context,
    private val masterKeyAlias: String = DEFAULT_MASTER_KEY_ALIAS,
    private val prefsName: String = DEFAULT_PREFS_NAME,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SecondaryApiKeyVault {

    private val appContext: Context = context.applicationContext ?: context
    private val mutex = Mutex()
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override suspend fun saveApiKey(keyAlias: String, apiKey: CharArray): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val alias = keyAlias.trim()
                require(alias.isNotEmpty()) { "API key alias must not be blank." }
                require(apiKey.isNotEmpty() && apiKey.any { !it.isWhitespace() }) {
                    "API key must not be blank."
                }
                val encrypted = AesGcmSecretEnvelopeCodec.encryptChars(apiKey, getOrCreateSecretKey())
                val committed = prefs.edit().putString(prefKey(alias), encrypted).commit()
                check(committed) { "Failed to commit encrypted API key." }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun loadApiKey(keyAlias: String): Result<CharArray?> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val alias = keyAlias.trim()
                if (alias.isEmpty()) return@runCatching null
                val encoded = prefs.getString(prefKey(alias), null) ?: return@runCatching null
                val secretKey = getExistingSecretKey()
                    ?: throw IllegalStateException("Android Keystore key '$masterKeyAlias' is missing.")
                AesGcmSecretEnvelopeCodec.decryptToChars(encoded, secretKey)
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun hasApiKey(keyAlias: String): Boolean = mutex.withLock {
        withContext(ioDispatcher) {
            val alias = keyAlias.trim()
            alias.isNotEmpty() && prefs.contains(prefKey(alias))
        }
    }

    override suspend fun clearApiKey(keyAlias: String): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                val alias = keyAlias.trim()
                if (alias.isNotEmpty()) {
                    prefs.edit().remove(prefKey(alias)).commit()
                }
                Unit
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    override suspend fun clearAll(): Result<Unit> = mutex.withLock {
        withContext(ioDispatcher) {
            runCatching {
                prefs.edit().clear().commit()
                Unit
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun prefKey(keyAlias: String): String = "enc_api_key_$keyAlias"

    private fun getExistingSecretKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(masterKeyAlias, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(): SecretKey {
        getExistingSecretKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            masterKeyAlias,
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
        const val DEFAULT_MASTER_KEY_ALIAS: String = "agy_mobile_secondary_api_aes256"
        const val DEFAULT_PREFS_NAME: String = "agy_mobile_secondary_api_vault"

        private const val ANDROID_KEYSTORE: String = "AndroidKeyStore"
        private const val AES_KEY_SIZE_BITS: Int = 256
    }
}

@Serializable
data class SecondaryApiStoreSnapshot(
    val activeBrainRoute: ActiveBrainRoute = ActiveBrainRoute.AGY_OFFICIAL_CLI,
    val activeProfileId: String? = null,
    val profiles: List<SecondaryApiProfile> = emptyList(),
)

/**
 * Atomic `.tmp`-backed JSON persistence for Secondary API profiles (`agy-secondary-api-profiles.json`),
 * active brain route ([ActiveBrainRoute]), and active profile ID.
 *
 * Plaintext API keys are never persisted in JSON; all secret material flows through [keyVault].
 */
class SecondaryApiProfileStore(
    private val storageDir: File,
    private val keyVault: SecondaryApiKeyVault = InMemoryApiKeyVault(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context,
        storageDir: File = (context.applicationContext ?: context).filesDir,
        keyVault: SecondaryApiKeyVault = AndroidKeystoreApiKeyVault(context.applicationContext ?: context),
        clockMs: () -> Long = System::currentTimeMillis,
    ) : this(
        storageDir = storageDir,
        keyVault = keyVault,
        clockMs = clockMs,
    )

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    val storeFile: File
        get() = File(storageDir, STORAGE_FILE_NAME)

    private val _stateFlow = MutableStateFlow(loadSnapshotFromDisk())
    val stateFlow: StateFlow<SecondaryApiStoreSnapshot> = _stateFlow.asStateFlow()

    fun loadSnapshot(): SecondaryApiStoreSnapshot = synchronized(lock) {
        val snapshot = loadSnapshotFromDisk()
        _stateFlow.value = snapshot
        snapshot
    }

    fun listProfiles(): List<SecondaryApiProfile> = synchronized(lock) {
        _stateFlow.value.profiles
    }

    fun getProfile(profileId: String): SecondaryApiProfile? = synchronized(lock) {
        val target = profileId.trim()
        _stateFlow.value.profiles.firstOrNull { it.id == target }
    }

    fun getActiveProfile(): SecondaryApiProfile? = synchronized(lock) {
        val snapshot = _stateFlow.value
        val activeId = snapshot.activeProfileId ?: return@synchronized null
        snapshot.profiles.firstOrNull { it.id == activeId }
    }

    fun upsertProfile(profile: SecondaryApiProfile): Result<SecondaryApiProfile> = synchronized(lock) {
        runCatching {
            val sanitized = sanitizeProfile(profile, existing = _stateFlow.value.profiles)
            val current = _stateFlow.value
            val updatedList = current.profiles.filterNot { it.id == sanitized.id } + sanitized
            val nextActiveId = current.activeProfileId?.takeIf { id -> updatedList.any { it.id == id } }
                ?: sanitized.id
            persistSnapshotLocked(
                current.copy(
                    activeProfileId = nextActiveId,
                    profiles = updatedList,
                ),
            )
            sanitized
        }
    }

    suspend fun saveProfileWithApiKey(
        profile: SecondaryApiProfile,
        rawApiKey: String,
    ): Result<SecondaryApiProfile> {
        val trimmedKey = rawApiKey.trim()
        if (trimmedKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("API key must not be blank."))
        }
        val cleanId = profile.id.trim()
        if (cleanId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Profile id must not be blank."))
        }
        val effectiveAlias = profile.keyAlias.trim().ifEmpty { "agy_sec_$cleanId" }
        val chars = trimmedKey.toCharArray()
        val vaultResult = try {
            keyVault.saveApiKey(effectiveAlias, chars)
        } finally {
            chars.fill('\u0000')
        }
        if (vaultResult.isFailure) {
            return Result.failure(
                vaultResult.exceptionOrNull() ?: IllegalStateException("Failed to store API key."),
            )
        }
        val prepared = profile.copy(
            id = cleanId,
            keyAlias = effectiveAlias,
            maskedKeyPreview = maskApiKey(trimmedKey),
        )
        return upsertProfile(prepared)
    }

    suspend fun loadApiKeyForProfile(profileId: String): Result<String?> {
        val profile = getProfile(profileId)
            ?: return Result.success(null)
        return keyVault.loadApiKeyString(profile.keyAlias)
    }

    suspend fun deleteProfile(profileId: String): Result<Unit> {
        val cleanId = profileId.trim()
        var aliasToClear: String? = null
        synchronized(lock) {
            val current = _stateFlow.value
            val removed = current.profiles.firstOrNull { it.id == cleanId } ?: return@synchronized
            val remaining = current.profiles.filterNot { it.id == cleanId }
            val nextActiveId = if (current.activeProfileId == cleanId) {
                remaining.firstOrNull()?.id
            } else {
                current.activeProfileId?.takeIf { id -> remaining.any { it.id == id } }
            }
            if (remaining.none { it.keyAlias == removed.keyAlias }) {
                aliasToClear = removed.keyAlias
            }
            persistSnapshotLocked(
                current.copy(
                    activeProfileId = nextActiveId,
                    profiles = remaining,
                ),
            )
        }
        val alias = aliasToClear
        return if (alias != null) {
            keyVault.clearApiKey(alias)
        } else {
            Result.success(Unit)
        }
    }

    fun setActiveBrainRoute(route: ActiveBrainRoute): SecondaryApiStoreSnapshot = synchronized(lock) {
        val current = _stateFlow.value
        persistSnapshotLocked(current.copy(activeBrainRoute = route))
    }

    fun setActiveProfileId(profileId: String?): Result<SecondaryApiStoreSnapshot> = synchronized(lock) {
        runCatching {
            val current = _stateFlow.value
            val normalized = profileId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalized != null) {
                require(current.profiles.any { it.id == normalized }) {
                    "Unknown secondary API profile '$normalized'."
                }
            }
            persistSnapshotLocked(current.copy(activeProfileId = normalized))
        }
    }

    private fun sanitizeProfile(
        profile: SecondaryApiProfile,
        existing: List<SecondaryApiProfile>,
    ): SecondaryApiProfile {
        val cleanId = profile.id.trim()
        require(cleanId.isNotEmpty()) { "Profile id must not be blank." }
        val cleanName = profile.name.trim()
        require(cleanName.isNotEmpty()) { "Profile name must not be blank." }
        val cleanBaseUrl = profile.baseUrl.trim().trimEnd('/')
        require(cleanBaseUrl.startsWith("https://") || cleanBaseUrl.startsWith("http://")) {
            "Profile baseUrl must start with http:// or https://"
        }
        val cleanModelId = profile.modelId.trim()
        require(cleanModelId.isNotEmpty()) { "Profile modelId must not be blank." }
        val cleanAlias = profile.keyAlias.trim().ifEmpty { "agy_sec_$cleanId" }
        val prior = existing.firstOrNull { it.id == cleanId }
        val resolvedCreatedAt = when {
            profile.createdAtMs > 0L -> profile.createdAtMs
            prior != null && prior.createdAtMs > 0L -> prior.createdAtMs
            else -> clockMs()
        }
        return profile.copy(
            id = cleanId,
            name = cleanName,
            baseUrl = cleanBaseUrl,
            modelId = cleanModelId,
            keyAlias = cleanAlias,
            maskedKeyPreview = profile.maskedKeyPreview.trim(),
            createdAtMs = resolvedCreatedAt,
        )
    }

    private fun loadSnapshotFromDisk(): SecondaryApiStoreSnapshot {
        val file = storeFile
        if (!file.exists() || !file.isFile) {
            return SecondaryApiStoreSnapshot()
        }
        return runCatching {
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return@runCatching SecondaryApiStoreSnapshot()
            val decoded = json.decodeFromString<SecondaryApiStoreSnapshot>(raw)
            val deduplicated = linkedMapOf<String, SecondaryApiProfile>()
            for (item in decoded.profiles) {
                val id = item.id.trim()
                if (id.isNotEmpty()) {
                    deduplicated[id] = item.copy(
                        id = id,
                        name = item.name.trim(),
                        baseUrl = item.baseUrl.trim().trimEnd('/'),
                        modelId = item.modelId.trim(),
                        keyAlias = item.keyAlias.trim().ifEmpty { "agy_sec_$id" },
                        maskedKeyPreview = item.maskedKeyPreview.trim(),
                    )
                }
            }
            val profilesList = deduplicated.values.toList()
            val validActiveId = decoded.activeProfileId?.trim()?.takeIf { id ->
                profilesList.any { it.id == id }
            }
            SecondaryApiStoreSnapshot(
                activeBrainRoute = decoded.activeBrainRoute,
                activeProfileId = validActiveId,
                profiles = profilesList,
            )
        }.getOrElse {
            SecondaryApiStoreSnapshot()
        }
    }

    private fun persistSnapshotLocked(snapshot: SecondaryApiStoreSnapshot): SecondaryApiStoreSnapshot {
        val payload = json.encodeToString(snapshot)
        writeAtomicallyLocked(storeFile, payload)
        _stateFlow.value = snapshot
        return snapshot
    }

    private fun writeAtomicallyLocked(targetFile: File, payload: String) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${targetFile.name}.tmp")
        try {
            tmpFile.writeText(payload, StandardCharsets.UTF_8)
            val moved = runCatching {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrElse {
                runCatching {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
            }
            if (!moved && !tmpFile.renameTo(targetFile)) {
                targetFile.writeText(payload, StandardCharsets.UTF_8)
            }
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    companion object {
        const val STORAGE_FILE_NAME: String = "agy-secondary-api-profiles.json"

        fun maskApiKey(rawKey: String): String {
            val trimmed = rawKey.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.length <= 8) return "****"
            return "${trimmed.take(4)}...${trimmed.takeLast(4)}"
        }
    }
}
