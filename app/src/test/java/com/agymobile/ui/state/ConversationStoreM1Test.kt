package com.agymobile.ui.state

import com.agymobile.contract.ExecutionEnvironment
import com.agymobile.contract.StepState
import com.agymobile.contract.SubagentDescriptor
import com.agymobile.contract.TokenUsage
import com.agymobile.contract.TurnUsageMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class ConversationStoreM1Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `legacy agy-conversations json without M1 fields loads seamlessly with safe defaults`() {
        val storeFile = File(tempFolder.root, FileConversationStore.DEFAULT_FILE_NAME)
        val legacyJson = """
            [
              {
                "id": "conv-legacy-1",
                "remoteConversationId": "remote-abc",
                "title": "旧版对话",
                "lastMessageAtEpochMs": 1700000123000,
                "isPinned": true,
                "messages": [
                  {
                    "id": "m-1",
                    "turnNumber": 1,
                    "timestampEpochMs": 1700000120000,
                    "kind": "user",
                    "text": "你好 Antigravity"
                  },
                  {
                    "id": "m-2",
                    "turnNumber": 1,
                    "timestampEpochMs": 1700000123000,
                    "kind": "agent",
                    "stepIndex": 1,
                    "content": "你好，请问需要什么帮助？"
                  }
                ]
              }
            ]
        """.trimIndent()
        storeFile.writeText(legacyJson, StandardCharsets.UTF_8)

        val store = FileConversationStore(storeFile)
        val loaded = store.loadAll()

        assertEquals(1, loaded.size)
        val conv = loaded.single()
        assertEquals("conv-legacy-1", conv.id)
        assertEquals("remote-abc", conv.remoteConversationId)
        assertEquals("旧版对话", conv.title)
        assertTrue(conv.isPinned)
        assertEquals(2, conv.messages.size)

        // M1 default values must be backfilled cleanly
        assertEquals(StoredConversation.DEFAULT_PROJECT_ID, conv.projectId)
        assertFalse(conv.isArchived)
        assertEquals(ExecutionEnvironment.LOCAL_SANDBOX.name, conv.environment)
    }

    @Test
    fun `M1 fields projectId isArchived and environment round-trip cleanly`() {
        val storeFile = File(tempFolder.root, FileConversationStore.DEFAULT_FILE_NAME)
        val store = FileConversationStore(storeFile)

        val original = StoredConversation(
            id = "conv-cloud-1",
            title = "云端 Linux 调试",
            lastMessageAtEpochMs = 1_700_000_555_000L,
            messages = listOf(
                ChatMessageItem.User(
                    id = "u-1",
                    turnNumber = 1,
                    text = "检查远程构建日志",
                    timestampEpochMs = 1_700_000_555_000L,
                ),
            ),
            isPinned = false,
            projectId = "cloud-remote-default",
            isArchived = true,
            environment = ExecutionEnvironment.CLOUD_REMOTE_AGENT.name,
        )

        store.saveAll(listOf(original))
        val reloaded = FileConversationStore(storeFile).loadAll()

        assertEquals(1, reloaded.size)
        val conv = reloaded.single()
        assertEquals("cloud-remote-default", conv.projectId)
        assertTrue(conv.isArchived)
        assertEquals(ExecutionEnvironment.CLOUD_REMOTE_AGENT.name, conv.environment)
    }

    @Test
    fun `duplicateConversation deep-copies all message types with fresh UUIDs and appends copy suffix`() {
        val usage = TokenUsage(inputTokens = 100, outputTokens = 50, totalTokens = 150)
        val metrics = TurnUsageMetrics(turnNumber = 1, turnDelta = usage, cumulative = usage)
        val sourceMessages = listOf(
            ChatMessageItem.User("orig-1", 1, "写个单测", 1000L),
            ChatMessageItem.ThinkingStep("orig-2", 1, 0, "分析中...", isStreaming = false, timestampEpochMs = 1010L),
            ChatMessageItem.ToolStep(
                id = "orig-3",
                turnNumber = 1,
                stepIndex = 1,
                toolName = "read_file",
                state = StepState.DONE,
                parametersJson = "{\"path\":\"a.kt\"}",
                output = "ok",
                subagents = listOf(
                    SubagentDescriptor(
                        typeName = "research",
                        role = "Codebase Researcher",
                        conversationId = "sub-1",
                    ),
                ),
                timestampEpochMs = 1020L,
            ),
            ChatMessageItem.AgentMessage("orig-4", 1, 2, "已完成", isStreaming = false, stepUsage = usage, timestampEpochMs = 1030L),
            ChatMessageItem.SystemNotice("orig-5", 1, "提示", "保存成功", isError = false, timestampEpochMs = 1040L),
        )

        val source = StoredConversation(
            id = "conv-src",
            remoteConversationId = "remote-session-99",
            title = "核心功能排查",
            lastMessageAtEpochMs = 1040L,
            messages = sourceMessages,
            cumulativeUsage = usage,
            turnHistory = listOf(metrics),
            isPinned = true,
            hasError = false,
            projectId = "proj-custom",
            isArchived = true,
            environment = ExecutionEnvironment.CUSTOM_SSH.name,
        )

        val copy = duplicateConversation(source = source, newId = "conv-copy-1", nowMs = 9_999L)

        assertEquals("conv-copy-1", copy.id)
        assertNull("Duplicated conversation must clear remoteConversationId", copy.remoteConversationId)
        assertEquals("核心功能排查 (副本)", copy.title)
        assertEquals(9_999L, copy.lastMessageAtEpochMs)
        assertEquals("proj-custom", copy.projectId)
        assertEquals(ExecutionEnvironment.CUSTOM_SSH.name, copy.environment)
        assertFalse(copy.isPinned)
        assertFalse(copy.isArchived)
        assertEquals(source.cumulativeUsage, copy.cumulativeUsage)
        assertEquals(source.turnHistory, copy.turnHistory)

        assertEquals(source.messages.size, copy.messages.size)
        val sourceIds = source.messages.map { it.id }.toSet()
        val copyIds = copy.messages.map { it.id }.toSet()
        assertEquals("All copied message IDs must be unique", copy.messages.size, copyIds.size)
        assertTrue("Copied message IDs must not collide with source IDs", copyIds.intersect(sourceIds).isEmpty())

        // Verify content fidelity across all 5 ChatMessageItem variants
        assertEquals((source.messages[0] as ChatMessageItem.User).text, (copy.messages[0] as ChatMessageItem.User).text)
        assertEquals((source.messages[1] as ChatMessageItem.ThinkingStep).content, (copy.messages[1] as ChatMessageItem.ThinkingStep).content)
        assertEquals((source.messages[2] as ChatMessageItem.ToolStep).toolName, (copy.messages[2] as ChatMessageItem.ToolStep).toolName)
        assertEquals((source.messages[2] as ChatMessageItem.ToolStep).subagents, (copy.messages[2] as ChatMessageItem.ToolStep).subagents)
        assertEquals((source.messages[3] as ChatMessageItem.AgentMessage).content, (copy.messages[3] as ChatMessageItem.AgentMessage).content)
        assertEquals((source.messages[4] as ChatMessageItem.SystemNotice).detail, (copy.messages[4] as ChatMessageItem.SystemNotice).detail)
        assertNotEquals(source.messages[0].id, copy.messages[0].id)
    }
}
