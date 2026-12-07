package com.agymobile.runtime

import com.agymobile.contract.AgyProcessConfig
import com.agymobile.contract.AgyProcessManager
import com.agymobile.contract.AgyProcessState
import com.agymobile.contract.MarketCatalogSource
import com.agymobile.contract.MarketPluginEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

class AgyMarketCatalogClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var cacheDir: File
    private lateinit var homeDir: File
    private lateinit var workspaceDir: File
    private lateinit var tmpDir: File

    @Before
    fun setUp() {
        cacheDir = tempFolder.newFolder("market-cache")
        homeDir = tempFolder.newFolder("agy-home")
        workspaceDir = tempFolder.newFolder("workspace")
        tmpDir = tempFolder.newFolder("tmp")
    }

    @Test
    fun `parses real azwosile agy-market index json with badges categories and search`() = runTest {
        var capturedProxy: Proxy? = null
        val client = AgyMarketCatalogClient(
            cacheDir = cacheDir,
            homeDirProvider = { homeDir.absolutePath },
            proxyUrlProvider = { "http://127.0.0.1:7890" },
            httpClient = MarketHttpClient { url, proxy, _ ->
                capturedProxy = proxy
                assertEquals(AgyMarketConstants.PRIMARY_CATALOG_INDEX_URL, url)
                MarketHttpResponse(200, SAMPLE_REAL_INDEX_JSON.toByteArray(StandardCharsets.UTF_8))
            },
        )

        val state = client.fetchCatalog().getOrThrow()

        // Verify HTTP_PROXY passthrough via java.net.Proxy
        assertNotNull(capturedProxy)
        assertEquals(Proxy.Type.HTTP, capturedProxy!!.type())
        val addr = capturedProxy!!.address() as InetSocketAddress
        assertEquals("127.0.0.1", addr.hostString)
        assertEquals(7890, addr.port)

        assertEquals(MarketCatalogSource.PRIMARY_CDN, state.source)
        assertFalse(state.isOfflineFallback)
        assertEquals("2026.1202.1", state.catalogVersion)
        assertEquals(2, state.plugins.size)
        // Cache file created for offline startup
        assertTrue(File(cacheDir, AgyMarketConstants.CACHE_FILE_NAME).isFile)

        // Sorted by rankingScore descending: agy-market (100) before agy-memory (82.07)
        val market = state.plugins[0]
        assertEquals("agy-market", market.slug)
        assertEquals("azwosile", market.author)
        assertEquals(82, market.stars)
        assertEquals(listOf("sidecar-ui", "host-enhancement"), market.badges)
        assertEquals("Sidebar 侧边栏", market.parsedBadges[0].labelZh)

        val memory = state.plugins[1]
        assertEquals("agy-memory", memory.slug)
        assertEquals(248, memory.rulesEstimatedTokens)
        assertEquals("常驻规则 (~248 tok)", memory.parsedBadges[0].labelZh)
        assertTrue(memory.parsedBadges.any { it.id == "mcp-stdio" && it.isPrivileged })
        assertTrue(memory.parsedBadges.any { it.id == "lifecycle-hooks" && it.isPrivileged })

        // Category + keyword search
        val memMatches = client.searchPlugins(query = "kv-cache memory", category = "context-cache")
        assertEquals(listOf("agy-memory"), memMatches.map { it.slug })
        assertTrue(client.searchPlugins(query = "kv-cache", category = "productivity").isEmpty())
    }

    @Test
    fun `falls back to raw GitHub mirror and degrades to offline agy-market-cache json when network fails`() = runTest {
        val requestedUrls = mutableListOf<String>()

        // 1) Primary fails, fallback raw GitHub succeeds -> persists cache
        val fallbackClient = AgyMarketCatalogClient(
            cacheDir = cacheDir,
            homeDirProvider = { homeDir.absolutePath },
            httpClient = MarketHttpClient { url, _, _ ->
                requestedUrls.add(url)
                if (url == AgyMarketConstants.PRIMARY_CATALOG_INDEX_URL) {
                    throw IOException("Primary CDN timeout")
                }
                MarketHttpResponse(200, SAMPLE_REAL_INDEX_JSON.toByteArray(StandardCharsets.UTF_8))
            },
        )
        val fallbackState = fallbackClient.fetchCatalog().getOrThrow()
        assertEquals(MarketCatalogSource.FALLBACK_RAW_GITHUB, fallbackState.source)
        assertEquals(
            listOf(AgyMarketConstants.PRIMARY_CATALOG_INDEX_URL, AgyMarketConstants.FALLBACK_CATALOG_INDEX_URL),
            requestedUrls,
        )

        // 2) Both mirrors fail -> seamlessly loads offline cache
        val offlineClient = AgyMarketCatalogClient(
            cacheDir = cacheDir,
            homeDirProvider = { homeDir.absolutePath },
            httpClient = MarketHttpClient { _, _, _ -> throw IOException("Device offline") },
        )
        val offlineState = offlineClient.fetchCatalog(forceRefresh = true).getOrThrow()
        assertEquals(MarketCatalogSource.OFFLINE_CACHE, offlineState.source)
        assertTrue(offlineState.isOfflineFallback)
        assertEquals(2, offlineState.plugins.size)
        assertNotNull(offlineState.errorMessage)
    }

    @Test
    fun `native tarball install verifies SHA-256 unwraps top dir and rejects SHA-256 mismatch`() = runTest {
        val validArchive = buildTarGz(
            listOf(
                TarTestEntry(
                    name = "repo-deadbeef/plugin.json",
                    content = """{"name":"demo-skill","version":"1.2.3","description":"Demo skill","disabled":false}""".toByteArray(),
                ),
                TarTestEntry(
                    name = "repo-deadbeef/skills/demo/SKILL.md",
                    content = "# Demo Skill\n".toByteArray(),
                ),
            ),
        )
        val validSha = TarGzPluginExtractor.sha256Hex(validArchive)
        val badSha = "0".repeat(64)

        val client = AgyMarketCatalogClient(
            cacheDir = cacheDir,
            homeDirProvider = { homeDir.absolutePath },
            httpClient = MarketHttpClient { _, _, _ -> MarketHttpResponse(200, validArchive) },
        )

        // 1) SHA-256 mismatch must fail cleanly without touching disk
        val badEntry = MarketPluginEntry(
            id = "org__demo-skill",
            slug = "demo-skill",
            displayName = "Demo Skill",
            version = "1.2.3",
            tarballUrl = "https://example.com/demo-skill.tar.gz",
            sha256 = badSha,
        )
        val mismatchResult = client.installMarketPlugin(badEntry)
        assertTrue(mismatchResult.isFailure)
        assertTrue(mismatchResult.exceptionOrNull() is MarketSecurityException)
        assertFalse(File(homeDir, ".gemini/config/plugins/demo-skill").exists())

        // 2) Valid SHA-256 extracts cleanly into $HOME/.gemini/config/plugins/demo-skill
        val goodResult = client.installMarketPlugin(badEntry.copy(sha256 = validSha))
        assertTrue(goodResult.isSuccess)
        val installed = goodResult.getOrThrow()
        assertEquals("demo-skill", installed.name)
        assertEquals("1.2.3", installed.version)
        assertTrue(installed.enabled)
        assertTrue(File(homeDir, ".gemini/config/plugins/demo-skill/plugin.json").isFile)
        assertEquals(
            "# Demo Skill\n",
            File(homeDir, ".gemini/config/plugins/demo-skill/skills/demo/SKILL.md").readText(),
        )
    }

    @Test
    fun `tarball extractor blocks Zip-Slip dotdot absolute paths and symlinks`() {
        val pluginsRoot = File(homeDir, ".gemini/config/plugins").apply { mkdirs() }

        // 1) Relative `..` traversal
        val dotDotTar = buildTarGz(
            listOf(TarTestEntry(name = "../evil.txt", content = "pwn".toByteArray())),
        )
        val dotDotErr = runCatching {
            TarGzPluginExtractor.extractToDirectory(dotDotTar, File(pluginsRoot, "bad-dotdot"))
        }.exceptionOrNull()
        assertTrue(dotDotErr is MarketSecurityException)
        assertFalse(File(pluginsRoot, "evil.txt").exists())

        // 2) Absolute Unix path
        val absTar = buildTarGz(
            listOf(TarTestEntry(name = "/etc/passwd", content = "root:x:0:0".toByteArray())),
        )
        val absErr = runCatching {
            TarGzPluginExtractor.extractToDirectory(absTar, File(pluginsRoot, "bad-abs"))
        }.exceptionOrNull()
        assertTrue(absErr is MarketSecurityException)

        // 3) Symbolic link entry (typeFlag = '2')
        val symlinkTar = buildTarGz(
            listOf(
                TarTestEntry(name = "repo/plugin.json", content = """{"name":"sym"}""".toByteArray()),
                TarTestEntry(name = "repo/escape-link", content = ByteArray(0), typeFlag = '2', linkName = "/etc/hosts"),
            ),
        )
        val symErr = runCatching {
            TarGzPluginExtractor.extractToDirectory(symlinkTar, File(pluginsRoot, "bad-sym"))
        }.exceptionOrNull()
        assertTrue(symErr is MarketSecurityException)
        assertTrue(symErr!!.message.orEmpty().contains("SYMLINK"))
        assertFalse(File(pluginsRoot, "bad-sym").exists())

        // 4) Hardlink entry (typeFlag = '1')
        val hardlinkTar = buildTarGz(
            listOf(
                TarTestEntry(name = "repo/hard-link", content = ByteArray(0), typeFlag = '1', linkName = "plugin.json"),
            ),
        )
        val hardErr = runCatching {
            TarGzPluginExtractor.extractToDirectory(hardlinkTar, File(pluginsRoot, "bad-hard"))
        }.exceptionOrNull()
        assertTrue(hardErr is MarketSecurityException)
    }

    @Test
    fun `DefaultAgyPluginManager toggles local plugin json disabled flag and merges offline local scan`() = runTest {
        // Pre-install a local plugin under $HOME/.gemini/config/plugins/my-local-plugin/plugin.json
        val localDir = File(homeDir, ".gemini/config/plugins/my-local-plugin").apply { mkdirs() }
        val manifestFile = File(localDir, "plugin.json")
        manifestFile.writeText(
            """
            {
              "name": "my-local-plugin",
              "displayName": "My Local Plugin",
              "version": "0.5.0",
              "description": "Works offline",
              "disabled": false
            }
            """.trimIndent(),
        )

        val config = AgyProcessConfig(
            workspaceRoot = workspaceDir.absolutePath,
            homeDir = homeDir.absolutePath,
            tmpDir = tmpDir.absolutePath,
        )

        // Simulate CLI binary offline/missing -> local scan & instant plugin.json toggle still succeed!
        val offlineProc = StubPluginProcessManager { Result.failure(AgyBinaryException("offline")) }
        val manager = DefaultAgyPluginManager(
            processManager = offlineProc,
            processConfigProvider = { config },
        )

        val initialList = manager.listPlugins().getOrThrow()
        assertEquals(1, initialList.size)
        assertEquals("my-local-plugin", initialList[0].name)
        assertTrue(initialList[0].enabled)

        // Disable plugin -> persists `"disabled": true` in plugin.json AND invokes CLI disable
        assertTrue(manager.disablePlugin("my-local-plugin").isSuccess)
        assertTrue(manifestFile.readText().contains("\"disabled\": true"))
        assertTrue(offlineProc.commands.any { it == listOf("plugin", "disable", "my-local-plugin") })
        assertFalse(manager.listPlugins().getOrThrow().single().enabled)

        // Re-enable plugin -> persists `"disabled": false` and preserves other fields
        assertTrue(manager.enablePlugin("my-local-plugin").isSuccess)
        val updatedManifest = manifestFile.readText()
        assertTrue(updatedManifest.contains("\"disabled\": false"))
        assertTrue(updatedManifest.contains("\"displayName\": \"My Local Plugin\""))
        assertTrue(manager.listPlugins().getOrThrow().single().enabled)

        // When CLI is online and returns another plugin, listPlugins merges both without duplicates
        val onlineProc = StubPluginProcessManager { args ->
            if (args == listOf("plugin", "list", "--json")) {
                Result.success("""[{"name":"cli-only","version":"1.0.0","enabled":true}]""")
            } else {
                Result.success("")
            }
        }
        val onlineManager = DefaultAgyPluginManager(
            processManager = onlineProc,
            processConfigProvider = { config },
        )
        val merged = onlineManager.listPlugins().getOrThrow()
        assertEquals(setOf("cli-only", "my-local-plugin"), merged.map { it.name }.toSet())
    }

    private data class TarTestEntry(
        val name: String,
        val content: ByteArray,
        val typeFlag: Char = '0',
        val linkName: String = "",
    )

    private fun buildTarGz(entries: List<TarTestEntry>): ByteArray {
        val tarOut = ByteArrayOutputStream()
        for (entry in entries) {
            val header = ByteArray(512)
            writeAscii(header, 0, 100, entry.name)
            writeAscii(header, 100, 8, "0000644\u0000")
            writeAscii(header, 108, 8, "0000000\u0000")
            writeAscii(header, 116, 8, "0000000\u0000")
            val sizeOctal = entry.content.size.toString(8).padStart(11, '0') + "\u0000"
            writeAscii(header, 124, 12, sizeOctal)
            writeAscii(header, 136, 12, "00000000000\u0000")
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = entry.typeFlag.code.toByte()
            if (entry.linkName.isNotEmpty()) {
                writeAscii(header, 157, 100, entry.linkName)
            }
            writeAscii(header, 257, 6, "ustar\u0000")
            writeAscii(header, 263, 2, "00")

            var checksum = 0
            for (b in header) checksum += (b.toInt() and 0xff)
            val chkStr = checksum.toString(8).padStart(6, '0') + "\u0000 "
            writeAscii(header, 148, 8, chkStr)

            tarOut.write(header)
            if (entry.content.isNotEmpty()) {
                tarOut.write(entry.content)
                val pad = (512 - (entry.content.size % 512)) % 512
                if (pad > 0) tarOut.write(ByteArray(pad))
            }
        }
        // Two 512-byte EOF zero blocks
        tarOut.write(ByteArray(1024))

        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(tarOut.toByteArray()) }
        return gzOut.toByteArray()
    }

    private fun writeAscii(buf: ByteArray, offset: Int, maxLen: Int, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val count = bytes.size.coerceAtMost(maxLen)
        System.arraycopy(bytes, 0, buf, offset, count)
    }

    private class StubPluginProcessManager(
        private val onOneShot: (List<String>) -> Result<String>,
    ) : AgyProcessManager {
        private val _state = MutableStateFlow<AgyProcessState>(AgyProcessState.Idle)
        override val state: StateFlow<AgyProcessState> = _state.asStateFlow()
        override val stdoutLines: Flow<String> = emptyFlow()
        override val stderrLines: Flow<String> = emptyFlow()

        val commands = mutableListOf<List<String>>()

        override suspend fun startSession(config: AgyProcessConfig): Result<Unit> = Result.success(Unit)
        override suspend fun writeStdinLine(ndjsonLine: String): Result<Unit> = Result.success(Unit)
        override suspend fun closeStdinAndWait(timeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun interruptTurn(): Result<Unit> = Result.success(Unit)
        override suspend fun terminate(): Result<Unit> = Result.success(Unit)

        override suspend fun runOneShot(config: AgyProcessConfig, args: List<String>): Result<String> {
            commands.add(args)
            return onOneShot(args)
        }
    }

    companion object {
        private val SAMPLE_REAL_INDEX_JSON = """
            {
              "schemaVersion": 1,
              "track": "verified",
              "generatedAt": "2026-12-02T04:55:05.013Z",
              "catalogVersion": "2026.1202.1",
              "plugins": [
                {
                  "id": "cishengfu__agy-memory",
                  "canonicalName": "agy-memory",
                  "scopedName": "cishengfu--agy-memory",
                  "displayName": "哈基秘书 · AGY Memory",
                  "description": {
                    "zh": "KV-Cache 友好的跨工作区轻量长期记忆插件",
                    "en": "KV-Cache-friendly cross-workspace long-term memory for Antigravity"
                  },
                  "version": "0.7.1",
                  "repository": {
                    "url": "https://github.com/cishengfu/agy-memory",
                    "stars": 3,
                    "pluginRoot": "."
                  },
                  "distribution": {
                    "tarballUrl": "https://github.com/cishengfu/agy-memory/releases/download/v0.7.1/agy-memory.tar.gz",
                    "sha256": "7c6be9ec51feb8f070ac1c1fc4ebd17de94d5667085e873db89f14cfba459f03",
                    "sizeBytes": 410985
                  },
                  "media": {
                    "iconUrl": "https://azwosile.github.io/agy-market-catalog/icons/cishengfu__agy-memory.png"
                  },
                  "taxonomy": {
                    "categories": ["writing-knowledge", "context-cache"],
                    "tags": ["memory", "kv-cache"],
                    "platforms": ["win32", "darwin", "linux"]
                  },
                  "capabilities": {
                    "badges": ["global-rules", "mcp-stdio", "lifecycle-hooks"],
                    "rulesEstimatedTokens": 248
                  },
                  "ranking": {
                    "score": 82.07
                  }
                },
                {
                  "id": "azwosile__agy-market",
                  "canonicalName": "agy-market",
                  "scopedName": "azwosile--agy-market",
                  "displayName": "AGY Market · 反重力插件市场",
                  "description": {
                    "zh": "Google Antigravity 社区插件市场侧边栏",
                    "en": "Community plugin marketplace Sidebar panel & CLI for Google Antigravity"
                  },
                  "version": "2.0.2",
                  "repository": {
                    "url": "https://github.com/azwosile/agy-market",
                    "stars": 82,
                    "pluginRoot": "."
                  },
                  "distribution": {
                    "tarballUrl": "https://github.com/azwosile/agy-market/releases/download/v2.0.2/agy-market.tar.gz",
                    "sha256": "53c15c28a01c0d6a45242417d82b51b4dc10a6f21dc44c60016dd3f7009f0333",
                    "sizeBytes": 734718
                  },
                  "taxonomy": {
                    "categories": ["productivity", "developer-tools"],
                    "tags": ["marketplace", "plugin-manager"],
                    "platforms": ["win32", "darwin", "linux"]
                  },
                  "capabilities": {
                    "badges": ["sidecar-ui", "host-enhancement"],
                    "rulesEstimatedTokens": 0
                  },
                  "ranking": {
                    "score": 100.0
                  }
                }
              ]
            }
        """.trimIndent()
    }
}
