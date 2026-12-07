package com.agymobile.mcp.device

import com.agymobile.contract.DEFAULT_BLOCKED_PACKAGES
import com.agymobile.contract.DeviceActionKind
import com.agymobile.contract.DeviceAuditEntry
import com.agymobile.contract.DeviceControlChannel
import com.agymobile.contract.DeviceSafetyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DevicePolicyAndAuditStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `persists and reloads DeviceSafetyPolicy atomically without stray tmp files`() {
        val dir = tempFolder.newFolder("device-store-policy")
        val store = DevicePolicyAndAuditStore(dir)

        // Default when missing
        val initial = store.loadPolicy()
        assertFalse(initial.masterEnabled)
        assertEquals(DEFAULT_BLOCKED_PACKAGES, initial.blockedPackages)

        val custom = DeviceSafetyPolicy(
            masterEnabled = true,
            allowShizuku = true,
            blockPasswordFields = true,
            requireConfirmHighRisk = false,
            maxActionsPerMinute = 45,
            blockedPackages = setOf("com.android.settings", "com.example.bank"),
            showHandOverlay = false,
            autoRegisterMcp = false,
        )
        store.savePolicy(custom)

        assertTrue(File(dir, DevicePolicyAndAuditStore.POLICY_FILE_NAME).isFile)
        assertNoTmpFiles(dir)

        val reloaded = DevicePolicyAndAuditStore(dir).loadPolicy()
        assertEquals(custom, reloaded)
        assertFalse(reloaded.showHandOverlay)
        assertFalse(reloaded.autoRegisterMcp)
    }

    @Test
    fun `loads legacy DeviceSafetyPolicy JSON missing showHandOverlay and autoRegisterMcp with true defaults`() {
        val dir = tempFolder.newFolder("device-store-legacy")
        File(dir, DevicePolicyAndAuditStore.POLICY_FILE_NAME).writeText(
            """{"masterEnabled":true,"allowShizuku":false,"blockPasswordFields":true,"requireConfirmHighRisk":true,"maxActionsPerMinute":25,"blockedPackages":["com.android.settings"]}""",
        )

        val loaded = DevicePolicyAndAuditStore(dir).loadPolicy()
        assertTrue(loaded.masterEnabled)
        assertEquals(25, loaded.maxActionsPerMinute)
        assertTrue(loaded.showHandOverlay)
        assertTrue(loaded.autoRegisterMcp)
    }

    @Test
    fun `falls back gracefully when policy or audit files are corrupted`() {
        val dir = tempFolder.newFolder("device-store-corrupt")
        File(dir, DevicePolicyAndAuditStore.POLICY_FILE_NAME).writeText("{not valid json")
        File(dir, DevicePolicyAndAuditStore.AUDIT_FILE_NAME).writeText("[corrupt")

        val store = DevicePolicyAndAuditStore(dir)
        assertEquals(DeviceSafetyPolicy(), store.loadPolicy())
        assertTrue(store.loadAuditLogs().isEmpty())
    }

    @Test
    fun `caps audit log at 300 entries with independent unique UUIDs and clears cleanly`() {
        val dir = tempFolder.newFolder("device-store-audit")
        val store = DevicePolicyAndAuditStore(dir)

        // Append 350 entries with duplicate / blank IDs to prove independent UUID assignment & 300 cap
        for (i in 1..350) {
            store.appendAuditEntry(
                DeviceAuditEntry(
                    id = if (i % 2 == 0) "dup-id" else "",
                    timestampMs = 1_700_000_000L + i,
                    action = DeviceActionKind.TAP,
                    channel = DeviceControlChannel.ACCESSIBILITY,
                    targetSummary = "tap($i,$i)",
                    targetPackage = "com.example.app",
                    allowed = i % 3 != 0,
                    resultSummary = "entry-$i",
                ),
            )
        }

        assertTrue(File(dir, DevicePolicyAndAuditStore.AUDIT_FILE_NAME).isFile)
        assertNoTmpFiles(dir)

        val reloaded = DevicePolicyAndAuditStore(dir).loadAuditLogs()
        assertEquals(300, reloaded.size)
        assertEquals("entry-51", reloaded.first().resultSummary)
        assertEquals("entry-350", reloaded.last().resultSummary)

        val uniqueIds = reloaded.map { it.id }.toSet()
        assertEquals("Every audit entry must have an independent unique UUID", 300, uniqueIds.size)
        assertTrue(uniqueIds.all { it.isNotBlank() })

        store.clearAuditLogs()
        assertNoTmpFiles(dir)
        assertTrue(DevicePolicyAndAuditStore(dir).loadAuditLogs().isEmpty())
    }

    private fun assertNoTmpFiles(dir: File) {
        val tmpFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("Expected zero stray .tmp files, found: ${tmpFiles.map { it.name }}", tmpFiles.isEmpty())
    }
}
