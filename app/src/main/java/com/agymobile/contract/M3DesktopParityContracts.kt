package com.agymobile.contract

/**
 * M3 Desktop Parity incremental contracts covering:
 * 1. Skills / Rules / Workflows custom asset models & repository.
 * 2. Official / Partner / Community plugin catalog sources & manifest validation summaries.
 * 3. Least-privilege Sidecar WebUI host panel specifications & security guard.
 *
 * Strictly additive: must never modify the six frozen Phase 1 contract files or
 * `DesktopParityContracts.kt` / `M2DesktopParityContracts.kt`.
 */

/**
 * Category of a desktop-compatible Antigravity 2.0 customization asset.
 */
enum class CustomizationKind {
    SKILL,
    RULE,
    WORKFLOW,
}

/**
 * Persistence scope of a customization asset:
 * - [GLOBAL]: Stored under `<globalRootDir>/(skills|rules|workflows)/...`
 * - [WORKSPACE]: Stored under `<workspaceRootDir>/.gemini/(skills|rules|workflows)/...`
 */
enum class CustomizationScope {
    GLOBAL,
    WORKSPACE,
}

/**
 * Persisted Skill, Rule, or Workflow asset entry backed by Markdown files on disk.
 */
data class CustomizationAssetRecord(
    val id: String,
    val name: String,
    val kind: CustomizationKind,
    val scope: CustomizationScope,
    val description: String,
    val filePath: String,
    val content: String,
    val enabled: Boolean = true,
    val updatedAtMs: Long = 0L,
)

/**
 * Curated built-in template that users can install into global or workspace scope with one click.
 */
data class BuiltinCustomizationTemplate(
    val id: String,
    val name: String,
    val kind: CustomizationKind,
    val description: String,
    val content: String,
)

/**
 * Repository managing global and workspace Skills, Rules, and Workflows with safe slug
 * canonicalization, enable/disable persistence, and built-in template installation.
 */
interface CustomizationAssetRepository {
    fun listAssets(
        kind: CustomizationKind? = null,
        scope: CustomizationScope? = null,
    ): List<CustomizationAssetRecord>

    fun saveAsset(
        name: String,
        kind: CustomizationKind,
        scope: CustomizationScope,
        description: String,
        content: String,
        enabled: Boolean = true,
    ): Result<CustomizationAssetRecord>

    fun toggleAsset(
        id: String,
        enabled: Boolean,
    ): Result<CustomizationAssetRecord>

    fun deleteAsset(id: String): Boolean

    fun builtinTemplates(): List<BuiltinCustomizationTemplate>

    fun installTemplate(
        templateId: String,
        scope: CustomizationScope,
    ): Result<CustomizationAssetRecord>
}

/**
 * Provenance tier for plugin catalog entries across official, partner, and community feeds.
 */
enum class PluginCatalogSource {
    OFFICIAL,
    PARTNERS,
    COMMUNITY,
}

/**
 * Declarative specification of a plugin-hosted Sidecar WebUI panel loaded inside
 * `AuxiliaryPaneType.SIDECAR`.
 */
data class SidecarPanelSpec(
    val id: String,
    val pluginId: String,
    val title: String,
    val entryUrl: String,
    val isLoopback: Boolean,
    val requiresBearerToken: Boolean = true,
)

/**
 * Validated metadata summary parsed from desktop-standard `plugin.json` and `sidecar.json`.
 */
data class PluginManifestSummary(
    val pluginId: String,
    val name: String,
    val version: String,
    val description: String,
    val source: PluginCatalogSource,
    val hasSidecar: Boolean = false,
    val sidecarPanels: List<SidecarPanelSpec> = emptyList(),
    val skillsCount: Int = 0,
    val mcpServersCount: Int = 0,
    val permissions: List<String> = emptyList(),
)

/**
 * Authorization outcome emitted by [SidecarHostGuard] before loading or navigating a Sidecar WebUI.
 */
data class SidecarHostDecision(
    val allowed: Boolean,
    val sanitizedUrl: String? = null,
    val bearerToken: String? = null,
    val rejectReason: String? = null,
)

/**
 * Least-privilege security guard enforcing loopback / sandboxed static HTML boundaries and
 * per-session Bearer Token injection for Sidecar WebUI panels.
 */
interface SidecarHostGuard {
    fun authorize(
        panel: SidecarPanelSpec,
        allowedStaticRoots: List<String> = emptyList(),
    ): SidecarHostDecision

    fun authorizeNavigationUrl(
        url: String,
        activePanel: SidecarPanelSpec,
        allowedStaticRoots: List<String> = emptyList(),
    ): SidecarHostDecision

    fun rotateSessionToken(): String
}
