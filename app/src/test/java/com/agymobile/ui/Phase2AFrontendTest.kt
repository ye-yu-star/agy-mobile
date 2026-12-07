package com.agymobile.ui

import androidx.compose.ui.graphics.Color
import com.agymobile.contract.ReasoningEffort
import com.agymobile.ui.components.MarkdownBlock
import com.agymobile.ui.components.MarkdownParser
import com.agymobile.ui.components.buildInlineMarkdownAnnotatedString
import com.agymobile.ui.screen.filterMarketPlugins
import com.agymobile.ui.state.AgyFormatters
import com.agymobile.ui.state.AgyUiState
import com.agymobile.ui.state.ContextWarningLevel
import com.agymobile.ui.state.MarketPluginCategory
import com.agymobile.ui.state.WorkspaceFileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2AFrontendTest {

    @Test
    fun formatModelDisplayName_mapsRawSlugsToPureElementAndSeriesNames() {
        assertEquals("Neon", AgyFormatters.formatModelDisplayName("gemini-4-neon-high"))
        assertEquals("Carbon", AgyFormatters.formatModelDisplayName("gemini-4-carbon-low"))
        assertEquals("Hydrogen", AgyFormatters.formatModelDisplayName("gemini-4-hydrogen-medium"))
        assertEquals("Opus 5.5", AgyFormatters.formatModelDisplayName("claude-opus-5-5-medium"))
        assertEquals("Sonnet 5.5", AgyFormatters.formatModelDisplayName("claude-sonnet-5-5-high"))
        assertEquals("Orchestrator", AgyFormatters.formatModelDisplayName("orchestrator"))
    }

    @Test
    fun resolveModelSlugWithEffort_decouplesFamilyAndEffort() {
        assertEquals(
            "gemini-4-neon-low",
            AgyFormatters.resolveModelSlugWithEffort("gemini-4-neon-high", ReasoningEffort.LOW),
        )
        assertEquals(
            "claude-opus-5-5-xhigh",
            AgyFormatters.resolveModelSlugWithEffort("claude-opus-5-5-medium", ReasoningEffort.XHIGH),
        )
        assertEquals(
            "orchestrator",
            AgyFormatters.resolveModelSlugWithEffort("orchestrator", ReasoningEffort.HIGH),
        )
        assertEquals("Low", AgyFormatters.formatEffortLabel(ReasoningEffort.LOW))
        assertEquals("XHigh", AgyFormatters.formatEffortLabel(ReasoningEffort.XHIGH))
    }

    @Test
    fun contextWindowOccupancy_calculatesRatioSummaryAndWarningThresholds() {
        val max = AgyFormatters.contextWindowLimitForModel("gemini-4-neon-high")
        assertEquals(1_000_000L, max)
        assertEquals(200_000L, AgyFormatters.contextWindowLimitForModel("claude-opus-5-5-medium"))

        assertEquals("19.0K / 1.0M (1.9%)", AgyFormatters.formatContextWindowSummary(19_000L, 1_000_000L))
        assertEquals(ContextWarningLevel.NORMAL, AgyFormatters.contextWarningLevel(500_000L, 1_000_000L))
        assertEquals(ContextWarningLevel.WARNING, AgyFormatters.contextWarningLevel(750_000L, 1_000_000L))
        assertEquals(ContextWarningLevel.CRITICAL, AgyFormatters.contextWarningLevel(920_000L, 1_000_000L))
    }

    @Test
    fun markdownParser_parsesHeadingsListsTablesQuotesAndCodeBlocks() {
        val sample = """
            # 主标题
            ## 二级标题

            普通段落包含 **加粗**、*斜体* 与 `inlineCode` 以及 https://example.com 。

            > 这是引用块
            > 第二行引用

            - 第一项
            - 第二项

            1. 步骤一
            2. 步骤二

            | 模型 | 窗口 |
            | --- | --- |
            | Neon | 1.0M |
            | Opus 5.5 | 200K |

            ```kotlin
            fun greet() = println("hi")
            ```
        """.trimIndent()

        val blocks = MarkdownParser.parse(sample)
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 1 && it.text == "主标题" })
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 2 && it.text == "二级标题" })
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("**加粗**") })
        assertTrue(blocks.any { it is MarkdownBlock.BlockQuote && it.text.contains("第二行引用") })
        assertTrue(blocks.any { it is MarkdownBlock.UnorderedList && it.items == listOf("第一项", "第二项") })
        assertTrue(blocks.any { it is MarkdownBlock.OrderedList && it.items == listOf(1 to "步骤一", 2 to "步骤二") })
        val table = blocks.filterIsInstance<MarkdownBlock.Table>().firstOrNull()
        assertNotNull(table)
        assertEquals(listOf("模型", "窗口"), table!!.headers)
        assertEquals(2, table.rows.size)
        val code = blocks.filterIsInstance<MarkdownBlock.CodeBlock>().firstOrNull()
        assertNotNull(code)
        assertEquals("kotlin", code!!.language)
        assertTrue(code.code.contains("fun greet()"))

        val annotated = buildInlineMarkdownAnnotatedString(
            text = "访问 [文档](https://example.com/docs) 并运行 `agy`",
            linkColor = Color.Cyan,
            inlineCodeBackground = Color.DarkGray,
            inlineCodeText = Color.White,
        )
        assertTrue(annotated.text.contains("文档"))
        assertEquals(
            "https://example.com/docs",
            annotated.getStringAnnotations("URL", 0, annotated.length).firstOrNull()?.item,
        )
    }

    @Test
    fun slashCommandsAndAtFileFiltering_matchExpectedSuggestions() {
        assertEquals(6, AgyFormatters.filterSlashCommands("/").size)
        val compactMatches = AgyFormatters.filterSlashCommands("/comp")
        assertEquals(1, compactMatches.size)
        assertEquals("/compact", compactMatches.first().command)
        assertTrue(AgyFormatters.filterSlashCommands("hello /compact").isEmpty())

        assertEquals("Chat", AgyFormatters.extractAtFileQuery("请检查 @Chat"))
        assertEquals("", AgyFormatters.extractAtFileQuery("@"))
        assertNull(AgyFormatters.extractAtFileQuery("test@example.com"))

        val entries = listOf(
            WorkspaceFileEntry("ChatScreen.kt", "ui/screen/ChatScreen.kt", false, 1200, 1L),
            WorkspaceFileEntry("README.md", "README.md", false, 300, 1L),
            WorkspaceFileEntry("src", "src", true, 0, 1L),
        )
        val filtered = AgyFormatters.filterWorkspaceFiles(entries, "chat")
        assertEquals(1, filtered.size)
        assertEquals("ui/screen/ChatScreen.kt", filtered.first().relativePath)
        assertEquals(
            "请检查 @ui/screen/ChatScreen.kt ",
            AgyFormatters.replaceAtFileQuery("请检查 @Chat", "ui/screen/ChatScreen.kt"),
        )
    }

    @Test
    fun filterMarketPlugins_filtersByCategoryAndKeyword() {
        val all = AgyUiState.DEFAULT_MARKET_PLUGINS
        assertTrue(all.size >= 4)

        val skillOnly = filterMarketPlugins(all, "", MarketPluginCategory.SKILLS)
        assertTrue(skillOnly.isNotEmpty())
        assertTrue(skillOnly.all { it.category == MarketPluginCategory.SKILLS })

        val searchMcp = filterMarketPlugins(all, "Context7", MarketPluginCategory.ALL)
        assertEquals(1, searchMcp.size)
        assertEquals("context7-docs", searchMcp.first().id)
    }
}
