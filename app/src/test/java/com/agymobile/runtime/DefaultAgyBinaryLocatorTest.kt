package com.agymobile.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DefaultAgyBinaryLocatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolves libagy so from nativeLibraryDir when file exists readable and executable`() {
        val nativeDir = tempFolder.newFolder("lib", "arm64")
        val binary = File(nativeDir, DefaultAgyBinaryLocator.DEFAULT_BINARY_NAME).apply {
            writeText("#!/bin/sh\necho ok\n")
            setReadable(true)
            setExecutable(true)
        }

        val locator = DefaultAgyBinaryLocator(
            nativeLibraryDirProvider = { nativeDir.absolutePath },
            accessChecker = FakeBinaryAccessChecker(exists = true, isFile = true, readable = true, executable = true),
        )

        val result = locator.resolveBinaryPath()
        assertTrue(result.isSuccess)
        assertEquals(binary.absolutePath, result.getOrThrow())
    }

    @Test
    fun `supports injected explicit test binary path`() {
        val customBinary = tempFolder.newFile("fake-agy")
        customBinary.setExecutable(true)

        val locator = DefaultAgyBinaryLocator(
            explicitBinaryPath = customBinary.absolutePath,
            accessChecker = FakeBinaryAccessChecker(exists = true, isFile = true, readable = true, executable = true),
        )

        val result = locator.resolveBinaryPath()
        assertTrue(result.isSuccess)
        assertEquals(customBinary.absolutePath, result.getOrThrow())
    }

    @Test
    fun `fails when nativeLibraryDir is null or blank`() {
        val nullDirLocator = DefaultAgyBinaryLocator(nativeLibraryDirProvider = { null })
        assertTrue(nullDirLocator.resolveBinaryPath().isFailure)

        val blankDirLocator = DefaultAgyBinaryLocator(nativeLibraryDirProvider = { "   " })
        assertTrue(blankDirLocator.resolveBinaryPath().isFailure)
    }

    @Test
    fun `fails when injected binary path is blank`() {
        val locator = DefaultAgyBinaryLocator(explicitBinaryPath = "  ")
        val result = locator.resolveBinaryPath()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is AgyBinaryException)
    }

    @Test
    fun `fails when binary file does not exist`() {
        val nativeDir = tempFolder.newFolder("empty-native-lib")
        val locator = DefaultAgyBinaryLocator(nativeLibraryDirProvider = { nativeDir.absolutePath })

        val result = locator.resolveBinaryPath()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("not found") == true)
    }

    @Test
    fun `fails when binary path points to directory instead of regular file`() {
        val nativeDir = tempFolder.newFolder("native-lib")
        File(nativeDir, DefaultAgyBinaryLocator.DEFAULT_BINARY_NAME).mkdirs()

        val locator = DefaultAgyBinaryLocator(nativeLibraryDirProvider = { nativeDir.absolutePath })
        val result = locator.resolveBinaryPath()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("regular file") == true)
    }

    @Test
    fun `fails when binary is not readable or not executable`() {
        val file = tempFolder.newFile("libagy.so")

        val unreadableLocator = DefaultAgyBinaryLocator(
            explicitBinaryPath = file.absolutePath,
            accessChecker = FakeBinaryAccessChecker(exists = true, isFile = true, readable = false, executable = true),
        )
        val unreadableResult = unreadableLocator.resolveBinaryPath()
        assertTrue(unreadableResult.isFailure)
        assertTrue(unreadableResult.exceptionOrNull()?.message?.contains("not readable") == true)

        val nonExecLocator = DefaultAgyBinaryLocator(
            explicitBinaryPath = file.absolutePath,
            accessChecker = FakeBinaryAccessChecker(exists = true, isFile = true, readable = true, executable = false),
        )
        val nonExecResult = nonExecLocator.resolveBinaryPath()
        assertTrue(nonExecResult.isFailure)
        assertTrue(nonExecResult.exceptionOrNull()?.message?.contains("not executable") == true)
    }

    private class FakeBinaryAccessChecker(
        private val exists: Boolean,
        private val isFile: Boolean,
        private val readable: Boolean,
        private val executable: Boolean,
    ) : BinaryAccessChecker {
        override fun exists(file: File): Boolean = exists
        override fun isRegularFile(file: File): Boolean = isFile
        override fun canRead(file: File): Boolean = readable
        override fun canExecute(file: File): Boolean = executable
    }
}
