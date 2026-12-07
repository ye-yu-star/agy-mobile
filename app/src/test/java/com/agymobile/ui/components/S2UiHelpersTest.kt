package com.agymobile.ui.components

import com.agymobile.R
import com.agymobile.ui.screen.API_PROVIDER_PRESETS
import com.agymobile.ui.screen.ApiBaseUrlValidationError
import com.agymobile.ui.screen.ApiProtocolOption
import com.agymobile.ui.screen.canSubmitApiProfileDraft
import com.agymobile.ui.screen.findApiProviderPresetById
import com.agymobile.ui.screen.inferApiProviderPreset
import com.agymobile.ui.screen.maskApiKeyPreview
import com.agymobile.ui.screen.normalizeApiBaseUrl
import com.agymobile.ui.screen.normalizeApiProtocol
import com.agymobile.ui.screen.resolveApiProtocolLabelRes
import com.agymobile.ui.screen.validateApiBaseUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class S2UiHelpersTest {

    // --- 1. API Provider Presets, Protocol Mapping & URL Validation ---

    @Test
    fun `api provider presets expose expected templates URLs and protocols`() {
        assertEquals(5, API_PROVIDER_PRESETS.size)

        val deepseek = findApiProviderPresetById("deepseek")
        assertNotNull(deepseek)
        assertEquals("DeepSeek", deepseek?.displayName)
        assertEquals("openai_compatible", deepseek?.protocol)
        assertEquals("https://api.deepseek.com/v1", deepseek?.baseUrl)

        val gemini = findApiProviderPresetById("gemini_ai_studio")
        assertNotNull(gemini)
        assertEquals("Gemini AI Studio", gemini?.displayName)
        assertEquals("gemini_rest", gemini?.protocol)
        assertEquals("https://generativelanguage.googleapis.com/v1beta", gemini?.baseUrl)

        val openrouter = findApiProviderPresetById("openrouter")
        assertNotNull(openrouter)
        assertEquals("OpenRouter", openrouter?.displayName)
        assertEquals("openai_compatible", openrouter?.protocol)
        assertEquals("https://openrouter.ai/api/v1", openrouter?.baseUrl)

        val anthropic = findApiProviderPresetById("anthropic")
        assertNotNull(anthropic)
        assertEquals("Anthropic", anthropic?.displayName)
        assertEquals("anthropic_messages", anthropic?.protocol)
        assertEquals("https://api.anthropic.com/v1", anthropic?.baseUrl)

        val custom = findApiProviderPresetById("custom_gateway")
        assertNotNull(custom)
        assertTrue(custom?.isCustom == true)
        assertEquals("openai_compatible", custom?.protocol)
        assertEquals("", custom?.baseUrl)
    }

    @Test
    fun `inferApiProviderPreset and protocol normalization map endpoints reliably`() {
        assertEquals("deepseek", inferApiProviderPreset("https://api.deepseek.com/v1/").id)
        assertEquals(
            "gemini_ai_studio",
            inferApiProviderPreset("HTTPS://GENERATIVELANGUAGE.GOOGLEAPIS.COM/v1beta").id,
        )
        assertEquals("openrouter", inferApiProviderPreset("https://openrouter.ai/api/v1").id)
        assertEquals("anthropic", inferApiProviderPreset("https://api.anthropic.com/v1").id)
        assertEquals("custom_gateway", inferApiProviderPreset("http://127.0.0.1:11434/v1").id)
        assertEquals("custom_gateway", inferApiProviderPreset("https://proxy.example.com/v1").id)

        assertEquals(ApiProtocolOption.OPENAI_COMPATIBLE, normalizeApiProtocol("openai_compatible"))
        assertEquals(ApiProtocolOption.GEMINI_REST, normalizeApiProtocol("Gemini"))
        assertEquals(ApiProtocolOption.ANTHROPIC_MESSAGES, normalizeApiProtocol("anthropic_messages"))
        assertEquals(ApiProtocolOption.ANTHROPIC_MESSAGES, normalizeApiProtocol("claude"))
        assertEquals(ApiProtocolOption.OPENAI_COMPATIBLE, normalizeApiProtocol("unknown"))

        assertEquals(R.string.s2_api_protocol_openai, resolveApiProtocolLabelRes("openai_compatible"))
        assertEquals(R.string.s2_api_protocol_gemini, resolveApiProtocolLabelRes("gemini_rest"))
        assertEquals(R.string.s2_api_protocol_anthropic, resolveApiProtocolLabelRes("anthropic_messages"))
    }

    @Test
    fun `validateApiBaseUrl accepts https and loopback http while rejecting insecure or invalid URLs`() {
        assertEquals("https://api.deepseek.com/v1", normalizeApiBaseUrl("  https://api.deepseek.com/v1///  "))

        val httpsOk = validateApiBaseUrl("https://api.deepseek.com/v1/")
        assertTrue(httpsOk.isValid)
        assertEquals("https://api.deepseek.com/v1", httpsOk.normalizedUrl)
        assertEquals("api.deepseek.com", httpsOk.host)
        assertFalse(httpsOk.isLoopback)

        for (loopback in listOf(
            "http://localhost:11434/v1",
            "http://127.0.0.1:8080/v1",
            "http://[::1]:11434/v1",
            "http://10.0.2.2:8000/v1",
        )) {
            val res = validateApiBaseUrl(loopback)
            assertTrue("Expected loopback URL to be valid: $loopback", res.isValid)
            assertTrue("Expected isLoopback=true for $loopback", res.isLoopback)
        }

        assertEquals(ApiBaseUrlValidationError.EMPTY, validateApiBaseUrl("   ").error)
        assertEquals(
            ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME,
            validateApiBaseUrl("http://api.deepseek.com/v1").error,
        )
        assertEquals(
            ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME,
            validateApiBaseUrl("javascript:alert(1)").error,
        )
        assertEquals(
            ApiBaseUrlValidationError.INSECURE_OR_UNSUPPORTED_SCHEME,
            validateApiBaseUrl("file:///etc/passwd").error,
        )
        assertEquals(
            ApiBaseUrlValidationError.INVALID_URL,
            validateApiBaseUrl("api.deepseek.com/v1").error,
        )
        assertEquals(
            ApiBaseUrlValidationError.INVALID_URL,
            validateApiBaseUrl("https://user@api.deepseek.com/v1").error,
        )
        assertEquals(
            ApiBaseUrlValidationError.INVALID_URL,
            validateApiBaseUrl("https://api.deepseek.com/v 1").error,
        )
    }

    @Test
    fun `maskApiKeyPreview and canSubmitApiProfileDraft enforce masking and draft readiness`() {
        assertEquals("", maskApiKeyPreview("   "))
        assertEquals("****", maskApiKeyPreview("sk-1234"))
        assertEquals("sk-ab...9012", maskApiKeyPreview("  sk-abcdef56789012  "))

        assertFalse(
            canSubmitApiProfileDraft(
                isEditing = false,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                apiKeyInput = "",
            ),
        )
        assertTrue(
            canSubmitApiProfileDraft(
                isEditing = false,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                apiKeyInput = "sk-test-key",
            ),
        )
        assertTrue(
            canSubmitApiProfileDraft(
                isEditing = true,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                apiKeyInput = "",
            ),
        )
        // Loopback local gateway (e.g. Ollama / vLLM) may omit API key
        assertTrue(
            canSubmitApiProfileDraft(
                isEditing = false,
                baseUrl = "http://127.0.0.1:11434/v1",
                modelId = "qwen2.5-coder",
                apiKeyInput = "",
            ),
        )
        assertFalse(
            canSubmitApiProfileDraft(
                isEditing = true,
                baseUrl = "http://remote.example.com/v1",
                modelId = "gpt-4o",
                apiKeyInput = "sk-test",
            ),
        )
    }

    // --- 2. Web Chat External Brain Whitelist & Context Relay ---

    @Test
    fun `web chat URL whitelist accepts official providers and rejects spoofed or unsafe URLs`() {
        assertEquals(4, WEB_CHAT_PROVIDERS.size)
        for (provider in WEB_CHAT_PROVIDERS) {
            assertTrue("Expected provider URL to be allowed: ${provider.url}", isAllowedWebChatUrl(provider.url))
            assertEquals(provider.id, matchWebChatProvider(provider.url)?.id)
        }

        assertTrue(isAllowedWebChatUrl("https://chat.openai.com/c/abc"))
        assertEquals("chatgpt", matchWebChatProvider("https://chat.openai.com/c/abc")?.id)
        assertTrue(isAllowedWebChatUrl("https://claude.ai/chat/123"))
        assertEquals("claude_web", matchWebChatProvider("https://claude.ai/chat/123")?.id)

        val blockedUrls = listOf(
            "",
            "   ",
            "http://gemini.google.com/app",
            "javascript:alert(1)",
            "file:///sdcard/Download/a.html",
            "data:text/html,<h1>x</h1>",
            "intent://scan/#Intent;end",
            "https://gemini.google.com.evil.com/app",
            "https://evilgemini.google.com/app",
            "https://gemini.google.com@evil.com/app",
            "https://chatgpt.com:8443/",
            "https://chatgpt.com/ path",
            "https://example.com/",
        )
        for (url in blockedUrls) {
            assertFalse("Expected URL to be blocked: $url", isAllowedWebChatUrl(url))
            assertNull("Expected no provider match for blocked URL: $url", matchWebChatProvider(url))
        }
    }

    @Test
    fun `formatWebChatRelayContextPack and normalizeImportedWebReply format and bound text safely`() {
        assertEquals("", formatWebChatRelayContextPack(WebChatContextPackInput()))

        val fullPack = formatWebChatRelayContextPack(
            WebChatContextPackInput(
                activeGoal = "Fix Android Lint MissingTranslation error",
                conversationSummary = "Added S2 UI screens.",
                recentError = "MissingTranslation on s2_foo",
                screenContext = "Activity=Settings",
            ),
        )
        assertTrue(fullPack.startsWith("[AGY Mobile External Brain Context]"))
        assertTrue(fullPack.contains("## Goal"))
        assertTrue(fullPack.contains("Fix Android Lint MissingTranslation error"))
        assertTrue(fullPack.contains("## Recent Conversation Summary"))
        assertTrue(fullPack.contains("## Recent Error / Diagnostics"))
        assertTrue(fullPack.contains("## Current Screen Context"))

        val partialPack = formatWebChatRelayContextPack(
            WebChatContextPackInput(recentError = "HTTP 401 unauthorized"),
        )
        assertFalse(partialPack.contains("## Goal"))
        assertFalse(partialPack.contains("## Recent Conversation Summary"))
        assertTrue(partialPack.contains("## Recent Error / Diagnostics"))
        assertFalse(partialPack.contains("## Current Screen Context"))

        val longPack = formatWebChatRelayContextPack(
            WebChatContextPackInput(
                conversationSummary = "x".repeat(400),
                maxTotalChars = 160,
            ),
        )
        assertTrue(longPack.length <= 160)
        assertTrue(longPack.endsWith("...[truncated]"))

        assertNull(normalizeImportedWebReply("   \r\n  "))
        assertEquals("line1\nline2", normalizeImportedWebReply("  line1\r\nline2  "))
        assertEquals(64, normalizeImportedWebReply("a".repeat(200), maxChars = 64)?.length)
    }

    // --- 3. DSH-Mobile 5-Capability Matrix Helpers ---

    @Test
    fun `device capability matrix helpers count enabled ready and risk levels accurately`() {
        val defaults = DeviceCapabilityMatrixUiState()
        assertFalse(defaults.screenControlEnabled)
        assertFalse(defaults.notificationsEnabled)
        assertFalse(defaults.notificationListenerConnected)
        assertFalse(defaults.systemControlEnabled)
        assertFalse(defaults.appsAndClipboardEnabled)
        assertFalse(defaults.shizukuShellEnabled)
        assertFalse(defaults.shizukuReady)
        assertEquals(0, countEnabledDeviceCapabilities(defaults))
        assertEquals(0, countReadyEnabledCapabilities(defaults))
        assertEquals(emptySet<DeviceCapabilityKey>(), enabledCapabilityKeys(defaults))
        assertTrue(needsNotificationListenerAuthorization(defaults))
        assertFalse(isShizukuCapabilityReady(defaults))

        val partial = DeviceCapabilityMatrixUiState(
            screenControlEnabled = true,
            notificationsEnabled = true,
            notificationListenerConnected = false,
            systemControlEnabled = true,
            appsAndClipboardEnabled = false,
            shizukuShellEnabled = true,
            shizukuReady = false,
        )
        assertEquals(4, countEnabledDeviceCapabilities(partial))
        // Notifications lack listener and Shizuku is not ready -> only 2 ready
        assertEquals(2, countReadyEnabledCapabilities(partial))
        assertEquals(
            setOf(
                DeviceCapabilityKey.SCREEN_CONTROL,
                DeviceCapabilityKey.NOTIFICATIONS,
                DeviceCapabilityKey.SYSTEM_CONTROL,
                DeviceCapabilityKey.SHIZUKU_SHELL,
            ),
            enabledCapabilityKeys(partial),
        )
        assertTrue(needsNotificationListenerAuthorization(partial))
        assertFalse(isShizukuCapabilityReady(partial))

        val allReady = DeviceCapabilityMatrixUiState(
            screenControlEnabled = true,
            notificationsEnabled = true,
            notificationListenerConnected = true,
            systemControlEnabled = true,
            appsAndClipboardEnabled = true,
            shizukuShellEnabled = true,
            shizukuReady = true,
        )
        assertEquals(TOTAL_DEVICE_CAPABILITY_COUNT, countEnabledDeviceCapabilities(allReady))
        assertEquals(TOTAL_DEVICE_CAPABILITY_COUNT, countReadyEnabledCapabilities(allReady))
        assertFalse(needsNotificationListenerAuthorization(allReady))
        assertTrue(isShizukuCapabilityReady(allReady))

        assertEquals(DeviceCapabilityRiskLevel.HIGH, resolveCapabilityRiskLevel(DeviceCapabilityKey.SCREEN_CONTROL))
        assertEquals(DeviceCapabilityRiskLevel.MEDIUM, resolveCapabilityRiskLevel(DeviceCapabilityKey.NOTIFICATIONS))
        assertEquals(DeviceCapabilityRiskLevel.MEDIUM, resolveCapabilityRiskLevel(DeviceCapabilityKey.SYSTEM_CONTROL))
        assertEquals(DeviceCapabilityRiskLevel.LOW, resolveCapabilityRiskLevel(DeviceCapabilityKey.APPS_AND_CLIPBOARD))
        assertEquals(DeviceCapabilityRiskLevel.ELEVATED, resolveCapabilityRiskLevel(DeviceCapabilityKey.SHIZUKU_SHELL))
    }

    // --- 4. Four-Locale S2 Strings Consistency ---

    @Test
    fun `all four locale strings xml define identical non-empty s2 string keys`() {
        val referenceS2 = parseStrings(locateStringsFile("values"))
            .filterKeys { it.startsWith("s2_") }

        assertEquals("Expected 94 s2_* string keys in default locale", 94, referenceS2.size)
        for ((key, value) in referenceS2) {
            assertTrue("values/$key must not be blank", value.isNotBlank())
        }

        for (dir in listOf("values-zh-rCN", "values-zh-rTW", "values-ja")) {
            val localeS2 = parseStrings(locateStringsFile(dir))
                .filterKeys { it.startsWith("s2_") }
            assertEquals(
                "$dir s2_* key set must match default values/",
                referenceS2.keys,
                localeS2.keys,
            )
            for ((key, value) in localeS2) {
                assertTrue("$dir/$key must not be blank", value.isNotBlank())
            }
        }
    }

    private fun locateStringsFile(dir: String): File {
        val candidates = listOf(
            File("src/main/res/$dir/strings.xml"),
            File("app/src/main/res/$dir/strings.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find $dir/strings.xml from working dir ${File("").absolutePath}")
    }

    private fun parseStrings(file: File): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (line in file.readLines()) {
            if (!line.contains("<string ")) continue
            val nameStart = line.indexOf("name=\"")
            if (nameStart < 0) continue
            val keyStart = nameStart + "name=\"".length
            val keyEnd = line.indexOf('"', keyStart)
            if (keyEnd < 0) continue
            val key = line.substring(keyStart, keyEnd)
            val raw = line.substringAfter(">").substringBeforeLast("<").trim()
            result[key] = raw
        }
        return result
    }
}
