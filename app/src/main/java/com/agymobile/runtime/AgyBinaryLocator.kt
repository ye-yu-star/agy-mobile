package com.agymobile.runtime

import android.content.Context
import com.agymobile.contract.AgyBinaryLocator
import java.io.File

/**
 * Abstracts filesystem permission/existence checks so unit tests can deterministically verify
 * readability and executability errors across platforms (including Windows hosts).
 */
interface BinaryAccessChecker {
    fun exists(file: File): Boolean
    fun isRegularFile(file: File): Boolean
    fun canRead(file: File): Boolean
    fun canExecute(file: File): Boolean
}

object DefaultBinaryAccessChecker : BinaryAccessChecker {
    override fun exists(file: File): Boolean = file.exists()
    override fun isRegularFile(file: File): Boolean = file.isFile
    override fun canRead(file: File): Boolean = file.canRead()
    override fun canExecute(file: File): Boolean = file.canExecute()
}

class AgyBinaryException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Resolves the packaged `libagy.so` executable from `applicationInfo.nativeLibraryDir`
 * or an injected test path, verifying existence, readability, and execute permission.
 */
class DefaultAgyBinaryLocator(
    private val nativeLibraryDirProvider: () -> String?,
    private val explicitBinaryPath: String? = null,
    private val binaryFileName: String = DEFAULT_BINARY_NAME,
    private val accessChecker: BinaryAccessChecker = DefaultBinaryAccessChecker,
) : AgyBinaryLocator {

    constructor(
        context: Context,
        binaryFileName: String = DEFAULT_BINARY_NAME,
        accessChecker: BinaryAccessChecker = DefaultBinaryAccessChecker,
    ) : this(
        nativeLibraryDirProvider = { context.applicationInfo?.nativeLibraryDir },
        explicitBinaryPath = null,
        binaryFileName = binaryFileName,
        accessChecker = accessChecker,
    )

    constructor(
        explicitBinaryPath: String,
        accessChecker: BinaryAccessChecker = DefaultBinaryAccessChecker,
    ) : this(
        nativeLibraryDirProvider = { null },
        explicitBinaryPath = explicitBinaryPath,
        accessChecker = accessChecker,
    )

    override fun resolveBinaryPath(): Result<String> = runCatching {
        val candidateFile = resolveCandidateFile()
        validateBinaryFile(candidateFile)
        candidateFile.absolutePath
    }

    private fun resolveCandidateFile(): File {
        explicitBinaryPath?.let { injected ->
            val trimmed = injected.trim()
            if (trimmed.isEmpty()) {
                throw AgyBinaryException("Injected agy binary path must not be blank.")
            }
            return File(trimmed)
        }

        val nativeLibDir = nativeLibraryDirProvider()?.trim().orEmpty()
        if (nativeLibDir.isEmpty()) {
            throw AgyBinaryException(
                "Android nativeLibraryDir is unavailable; cannot locate $binaryFileName.",
            )
        }
        return File(nativeLibDir, binaryFileName)
    }

    private fun validateBinaryFile(file: File) {
        val path = file.absolutePath
        if (!accessChecker.exists(file)) {
            throw AgyBinaryException(
                "Native agy binary not found at '$path'. Ensure jniLibs/arm64-v8a/$binaryFileName is packaged with extractNativeLibs=true.",
            )
        }
        if (!accessChecker.isRegularFile(file)) {
            throw AgyBinaryException("Expected a regular file for agy binary, found non-file at '$path'.")
        }
        if (!accessChecker.canRead(file)) {
            throw AgyBinaryException("Native agy binary is not readable at '$path'.")
        }
        if (!accessChecker.canExecute(file)) {
            throw AgyBinaryException(
                "Native agy binary is not executable at '$path' (check W^X / extractNativeLibs=true).",
            )
        }
    }

    companion object {
        const val DEFAULT_BINARY_NAME: String = "libagy.so"
    }
}
