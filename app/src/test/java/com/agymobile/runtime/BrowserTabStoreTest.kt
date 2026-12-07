package com.agymobile.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class BrowserTabStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `first launch seeds default tab and two bookmarks and persists atomically`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        val repo = FileBrowserTabRepository(
            storageFile = storageFile,
            clock = { 1_700_000_000_000L },
        )

        val snapshot = repo.loadState()

        assertEquals(1, snapshot.tabs.size)
        val defaultTab = snapshot.tabs.single()
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, defaultTab.url)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_TITLE, defaultTab.title)
        assertEquals(defaultTab.id, snapshot.activeTabId)

        assertEquals(2, snapshot.bookmarks.size)
        assertEquals("Antigravity Cloud", snapshot.bookmarks[0].title)
        assertEquals("https://antigravity.google.com", snapshot.bookmarks[0].url)
        assertEquals("GitHub", snapshot.bookmarks[1].title)
        assertEquals("https://github.com", snapshot.bookmarks[1].url)

        assertTrue("Expected agy-browser-tabs.json to be created", storageFile.exists())
        assertFalse(
            "Atomic write must not leave stray .tmp file",
            File(tempFolder.root, "${storageFile.name}.tmp").exists(),
        )
    }

    @Test
    fun `corrupted json degrades safely to default tab and bookmarks`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        storageFile.writeText("{{{not-json", StandardCharsets.UTF_8)

        val repo = FileBrowserTabRepository(storageFile)
        val snapshot = repo.loadState()

        assertEquals(1, snapshot.tabs.size)
        assertEquals("https://antigravity.google.com", snapshot.tabs.single().url)
        assertEquals(snapshot.tabs.single().id, snapshot.activeTabId)
        assertEquals(2, snapshot.bookmarks.size)
    }

    @Test
    fun `open select update and close tabs maintain active tab invariant and persist`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        var now = 1_000L
        val repo = FileBrowserTabRepository(storageFile, clock = { now })

        val initial = repo.loadState()
        val firstTabId = initial.tabs.single().id

        now = 2_000L
        val afterOpen1 = repo.openTab("github.com/google", "GitHub Google")
        assertEquals(2, afterOpen1.tabs.size)
        val tab2 = afterOpen1.tabs[1]
        assertEquals("https://github.com/google", tab2.url)
        assertEquals("GitHub Google", tab2.title)
        assertEquals(tab2.id, afterOpen1.activeTabId)

        now = 3_000L
        val afterOpen2 = repo.openTab("kotlin coroutines flow")
        assertEquals(3, afterOpen2.tabs.size)
        val tab3 = afterOpen2.tabs[2]
        assertEquals("https://www.google.com/search?q=kotlin+coroutines+flow", tab3.url)
        assertEquals(tab3.id, afterOpen2.activeTabId)

        // Select first tab
        val afterSelect = repo.selectTab(firstTabId)
        assertEquals(firstTabId, afterSelect.activeTabId)

        // Update second tab URL & title
        now = 4_000L
        val afterUpdate = repo.updateTab(tab2.id, "https://kotlinlang.org/docs", "Kotlin Docs")
        val updatedTab2 = afterUpdate.tabs.first { it.id == tab2.id }
        assertEquals("https://kotlinlang.org/docs", updatedTab2.url)
        assertEquals("Kotlin Docs", updatedTab2.title)
        assertEquals(4_000L, updatedTab2.updatedAtMs)

        // Close non-active tab preserves activeTabId
        val afterCloseNonActive = repo.closeTab(tab3.id)
        assertEquals(2, afterCloseNonActive.tabs.size)
        assertEquals(firstTabId, afterCloseNonActive.activeTabId)

        // Reload from fresh repository instance to verify persistence
        val reloaded = FileBrowserTabRepository(storageFile).loadState()
        assertEquals(2, reloaded.tabs.size)
        assertEquals(firstTabId, reloaded.activeTabId)
        assertEquals("https://kotlinlang.org/docs", reloaded.tabs[1].url)
        assertEquals("Kotlin Docs", reloaded.tabs[1].title)

        // Close active tab moves focus to remaining tab
        val afterCloseActive = repo.closeTab(firstTabId)
        assertEquals(1, afterCloseActive.tabs.size)
        assertEquals(tab2.id, afterCloseActive.activeTabId)
    }

    @Test
    fun `closing last tab automatically restores default tab`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        val repo = FileBrowserTabRepository(storageFile)

        val opened = repo.openTab("https://example.com", "Example")
        val defaultId = opened.tabs[0].id
        val exampleId = opened.tabs[1].id

        val onlyExample = repo.closeTab(defaultId)
        assertEquals(1, onlyExample.tabs.size)
        assertEquals(exampleId, onlyExample.activeTabId)

        // Closing the final remaining tab must restore the default tab
        val afterClosingLast = repo.closeTab(exampleId)
        assertEquals(1, afterClosingLast.tabs.size)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, afterClosingLast.tabs.single().url)
        assertEquals(afterClosingLast.tabs.single().id, afterClosingLast.activeTabId)

        val persisted = FileBrowserTabRepository(storageFile).loadState()
        assertEquals(1, persisted.tabs.size)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, persisted.tabs.single().url)
    }

    @Test
    fun `dangerous schemes are blocked while bare domains loopback and search queries normalize`() {
        val dangerousInputs = listOf(
            "file:///etc/passwd",
            "FILE:///data/local/tmp/a",
            "javascript:alert(1)",
            "JavaScript: void(0)",
            "content://com.android.providers/settings",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;end",
            "blob:https://example.com/uuid",
            "vbscript:msgbox(1)",
            "ftp://example.com/file.txt",
            "about:blank",
            "mailto:user@example.com",
            "https://",
            "https:///path",
            "http://   ",
            "   ",
            "https://example.com/\nnewline",
        )

        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        val repo = FileBrowserTabRepository(storageFile)
        val initial = repo.loadState()

        for (bad in dangerousInputs) {
            assertNull("Expected '$bad' to be rejected by normalizeBrowserUrl", FileBrowserTabRepository.normalizeBrowserUrl(bad))
            assertThrows("Expected openTab to reject '$bad'", IllegalArgumentException::class.java) {
                repo.openTab(bad)
            }
            assertThrows("Expected updateTab to reject '$bad'", IllegalArgumentException::class.java) {
                repo.updateTab(initial.activeTabId, bad)
            }
            assertThrows("Expected addBookmark to reject '$bad'", IllegalArgumentException::class.java) {
                repo.addBookmark("Bad", bad)
            }
        }

        // State must remain clean and unchanged
        val afterAttempts = repo.loadState()
        assertEquals(1, afterAttempts.tabs.size)
        assertEquals(2, afterAttempts.bookmarks.size)

        // Normalization cases
        assertEquals(
            "https://antigravity.google.com/docs",
            FileBrowserTabRepository.normalizeBrowserUrl("antigravity.google.com/docs"),
        )
        assertEquals(
            "https://example.com",
            FileBrowserTabRepository.normalizeBrowserUrl("HTTPS://example.com"),
        )
        assertEquals(
            "http://localhost:8080/preview",
            FileBrowserTabRepository.normalizeBrowserUrl("localhost:8080/preview"),
        )
        assertEquals(
            "http://127.0.0.1:8765/health",
            FileBrowserTabRepository.normalizeBrowserUrl("127.0.0.1:8765/health"),
        )
        assertEquals(
            "https://www.google.com/search?q=android+jetpack+compose",
            FileBrowserTabRepository.normalizeBrowserUrl("android jetpack compose"),
        )
        val chineseSearch = FileBrowserTabRepository.normalizeBrowserUrl("反重力文档")
        assertNotNull(chineseSearch)
        assertTrue(chineseSearch!!.startsWith("https://www.google.com/search?q="))
    }

    @Test
    fun `tampered persisted json with dangerous tab url strips unsafe entries and falls back safely`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        storageFile.writeText(
            """
            {
              "version": 1,
              "activeTabId": "evil",
              "tabs": [
                {"id": "evil", "title": "Evil", "url": "javascript:alert(1)"}
              ],
              "bookmarks": [
                {"id": "b1", "title": "Safe", "url": "https://example.com"},
                {"id": "b2", "title": "Evil", "url": "file:///etc/passwd"}
              ]
            }
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val snapshot = FileBrowserTabRepository(storageFile).loadState()
        assertEquals(1, snapshot.tabs.size)
        assertEquals(FileBrowserTabRepository.DEFAULT_TAB_URL, snapshot.tabs.single().url)
        assertEquals(snapshot.tabs.single().id, snapshot.activeTabId)
        assertEquals(1, snapshot.bookmarks.size)
        assertEquals("https://example.com", snapshot.bookmarks.single().url)
    }

    @Test
    fun `bookmarks support add deduplicate remove and persist across restarts`() {
        val storageFile = File(tempFolder.root, FileBrowserTabRepository.DEFAULT_FILE_NAME)
        val repo = FileBrowserTabRepository(storageFile, clock = { 10_000L })

        val initial = repo.loadState()
        assertEquals(2, initial.bookmarks.size)

        val afterAdd = repo.addBookmark("Kotlin Official", "kotlinlang.org")
        assertEquals(3, afterAdd.bookmarks.size)
        val kotlinBookmark = afterAdd.bookmarks.first { it.url == "https://kotlinlang.org" }
        assertEquals("Kotlin Official", kotlinBookmark.title)

        // Adding same normalized URL updates title without duplicating
        val afterUpdate = repo.addBookmark("Kotlin Docs", "https://kotlinlang.org")
        assertEquals(3, afterUpdate.bookmarks.size)
        assertEquals("Kotlin Docs", afterUpdate.bookmarks.first { it.id == kotlinBookmark.id }.title)

        // Remove bookmark
        val afterRemove = repo.removeBookmark(kotlinBookmark.id)
        assertEquals(2, afterRemove.bookmarks.size)
        assertTrue(afterRemove.bookmarks.none { it.id == kotlinBookmark.id })

        // Verify persistence after restart
        val reloaded = FileBrowserTabRepository(storageFile).loadState()
        assertEquals(2, reloaded.bookmarks.size)
        assertTrue(reloaded.bookmarks.none { it.url == "https://kotlinlang.org" })
    }
}
