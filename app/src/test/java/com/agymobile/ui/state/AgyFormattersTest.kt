package com.agymobile.ui.state

import com.agymobile.contract.HighRiskOperationType
import com.agymobile.contract.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyFormattersTest {

    @Test
    fun `formats compact and exact token counts predictably`() {
        assertEquals("0", AgyFormatters.formatTokenCount(-10L))
        assertEquals("0", AgyFormatters.formatTokenCount(0L))
        assertEquals("282", AgyFormatters.formatTokenCount(282L))
        assertEquals("999", AgyFormatters.formatTokenCount(999L))
        assertEquals("1.0K", AgyFormatters.formatTokenCount(1_000L))
        assertEquals("30.5K", AgyFormatters.formatTokenCount(30_492L))
        assertEquals("1.25M", AgyFormatters.formatTokenCount(1_250_000L))

        assertEquals("30,492", AgyFormatters.formatExactTokenCount(30_492L))
        assertEquals("0", AgyFormatters.formatExactTokenCount(-1L))
    }

    @Test
    fun `formats cache hit rate percentage with clamping and NaN guard`() {
        assertEquals("0.0%", AgyFormatters.formatCacheHitRatePercent(0.0))
        assertEquals("99.1%", AgyFormatters.formatCacheHitRatePercent(30_214.0 / 30_492.0))
        assertEquals("100.0%", AgyFormatters.formatCacheHitRatePercent(1.0))
        assertEquals("100.0%", AgyFormatters.formatCacheHitRatePercent(1.75))
        assertEquals("0.0%", AgyFormatters.formatCacheHitRatePercent(-0.25))
        assertEquals("0.0%", AgyFormatters.formatCacheHitRatePercent(Double.NaN))
        assertEquals("0.0%", AgyFormatters.formatCacheHitRatePercent(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `formats duration and byte sizes accurately`() {
        assertEquals("--", AgyFormatters.formatDurationSeconds(null))
        assertEquals("--", AgyFormatters.formatDurationSeconds(-0.5))
        assertEquals("70ms", AgyFormatters.formatDurationSeconds(0.07))
        assertEquals("1.4s", AgyFormatters.formatDurationSeconds(1.4278))

        assertEquals("512 B", AgyFormatters.formatByteSize(512L))
        assertEquals("2.0 KB", AgyFormatters.formatByteSize(2_048L))
        assertEquals("1.50 MB", AgyFormatters.formatByteSize(1_572_864L))
    }

    @Test
    fun `validates proxy urls and builds env map only when enabled`() {
        assertTrue(AgyFormatters.isValidProxyUrl(""))
        assertTrue(AgyFormatters.isValidProxyUrl("http://127.0.0.1:7890"))
        assertTrue(AgyFormatters.isValidProxyUrl("https://proxy.corp.local:8443"))
        assertTrue(AgyFormatters.isValidProxyUrl("socks5://127.0.0.1:1080"))
        assertFalse(AgyFormatters.isValidProxyUrl("ftp://127.0.0.1:21"))
        assertFalse(AgyFormatters.isValidProxyUrl("127.0.0.1:7890"))
        assertFalse(AgyFormatters.isValidProxyUrl("http://127.0.0.1:99999"))
        assertFalse(AgyFormatters.isValidProxyUrl("http://bad host:7890"))

        val disabled = ProxyConfig(enabled = false, httpProxy = "http://127.0.0.1:7890")
        assertTrue(disabled.toEnvMap().isEmpty())

        val enabled = ProxyConfig(
            enabled = true,
            httpProxy = " http://127.0.0.1:7890 ",
            httpsProxy = "https://127.0.0.1:7891",
            noProxy = "localhost,127.0.0.1",
        )
        assertEquals(
            mapOf(
                "HTTP_PROXY" to "http://127.0.0.1:7890",
                "http_proxy" to "http://127.0.0.1:7890",
                "HTTPS_PROXY" to "https://127.0.0.1:7891",
                "https_proxy" to "https://127.0.0.1:7891",
                "NO_PROXY" to "localhost,127.0.0.1",
                "no_proxy" to "localhost,127.0.0.1",
            ),
            enabled.toEnvMap(),
        )
    }

    @Test
    fun `parses model list stdout and provides risk labels`() {
        val raw = """
            # Available models
            - gemini-4-hydrogen-high  (recommended)
            * gemini-2.5-pro
              gemini-2.5-flash
            gemini-4-hydrogen-high
        """.trimIndent()
        assertEquals(
            listOf("gemini-4-hydrogen-high", "gemini-2.5-pro", "gemini-2.5-flash"),
            AgyFormatters.parseModelListOutput(raw),
        )
        assertEquals("Shell 命令执行", AgyFormatters.operationTypeLabel(HighRiskOperationType.SHELL_EXEC))
        assertEquals("极高风险", AgyFormatters.riskLevelLabel(RiskLevel.CRITICAL))
    }

    @Test
    fun `parses plugin install specs into id and optional marketplace`() {
        assertEquals("ssh-cloud-linux" to null, AgyFormatters.parsePluginSpec("ssh-cloud-linux"))
        assertEquals("ssh-cloud-linux" to "community", AgyFormatters.parsePluginSpec("ssh-cloud-linux@community"))
        assertEquals("my-plugin" to "corp.market", AgyFormatters.parsePluginSpec("my-plugin@corp.market"))
        assertNull(AgyFormatters.parsePluginSpec(""))
        assertNull(AgyFormatters.parsePluginSpec("  "))
        assertNull(AgyFormatters.parsePluginSpec("@marketplace"))
        assertNull(AgyFormatters.parsePluginSpec("bad id@marketplace"))
        assertNull(AgyFormatters.parsePluginSpec("id@market place"))
    }

    @Test
    fun `formats relative conversation timestamps`() {
        val now = 1_700_000_000_000L
        assertEquals("刚刚", AgyFormatters.formatRelativeTime(now - 30_000L, now))
        assertEquals("5 分钟前", AgyFormatters.formatRelativeTime(now - 5L * 60_000L, now))
        assertEquals("2 小时前", AgyFormatters.formatRelativeTime(now - 2L * 60L * 60_000L, now))
        assertEquals("3 天前", AgyFormatters.formatRelativeTime(now - 3L * 24L * 60L * 60_000L, now))
        assertEquals("未知时间", AgyFormatters.formatRelativeTime(0L, now))
    }
}
