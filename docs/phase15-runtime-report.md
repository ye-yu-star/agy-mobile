# Phase 1.5 Runtime & Workspace — Delivery Report

## 修改/新增文件清单
- 新增 `app/src/main/java/com/agymobile/contract/Phase15Contracts.kt`（增量契约，未改动 6 份冻结契约）
- 新增 `app/src/main/java/com/agymobile/runtime/DefaultWorkspaceInitializer.kt`
- 修改 `app/src/main/java/com/agymobile/runtime/WorkspaceSandboxManager.kt`（增强，仅新增方法/字段，未改既有行为）
- 新增 `app/src/main/java/com/agymobile/runtime/WorkspaceRegistry.kt`
- 新增 `app/src/main/java/com/agymobile/runtime/AgySettingsStore.kt`
- 新增 `app/src/main/java/com/agymobile/runtime/AgyProcessConfigMapper.kt`
- 新增 `app/src/main/java/com/agymobile/runtime/DefaultAgyPluginManager.kt`
- 新增单测：
  - `app/src/test/java/com/agymobile/runtime/DefaultWorkspaceInitializerTest.kt`
  - `app/src/test/java/com/agymobile/runtime/AgySettingsStoreTest.kt`
  - `app/src/test/java/com/agymobile/runtime/WorkspaceSandboxManagerMultiWorkspaceTest.kt`
  - `app/src/test/java/com/agymobile/runtime/DefaultAgyPluginManagerTest.kt`

禁改文件（`ui/**`、`engine/**`、`MainActivity.kt`、`AppContainer.kt`、`AndroidManifest.xml`、`build.gradle.kts`、6 份冻结契约）均未改动。

## 新增接口签名（供集成层装配）
```kotlin
// Phase15Contracts.kt
enum class ExecutionMode(val cliValue: String) { REQUEST_REVIEW, ACCEPT_EDITS, PLAN }
enum class WorkspacePermissionMode { SANDBOX_READ_ONLY, SANDBOX_STANDARD, EXTERNAL_SAF_GRANTED }

data class AgyDesktopSettings(
    val selectedModel: String = "gemini-4-neon-medium",
    val reasoningEffort: ReasoningEffort = ReasoningEffort.MEDIUM,
    val executionMode: ExecutionMode = ExecutionMode.REQUEST_REVIEW,
    val sandboxEnabled: Boolean = true,
    val httpProxy: String = "",
    val activeWorkspaceId: String = "default",
    val autoStartForegroundService: Boolean = true,
)

data class WorkspaceRecord(
    val id: String, val displayName: String, val rootPath: String,
    val permissionMode: WorkspacePermissionMode,
    val createdAtEpochMs: Long, val lastOpenedAtEpochMs: Long,
) { fun toProfile(): WorkspaceProfile }

interface AgySettingsStore { fun load(): AgyDesktopSettings; fun save(settings: AgyDesktopSettings): Result<Unit> }

data class AgyPluginInfo(val name: String, val version: String? = null, val description: String? = null,
    val enabled: Boolean = false, val installed: Boolean = true)

interface AgyPluginManager {
    suspend fun listPlugins(): Result<List<AgyPluginInfo>>
    suspend fun enablePlugin(name: String): Result<Unit>
    suspend fun disablePlugin(name: String): Result<Unit>
    suspend fun installPlugin(target: String): Result<Unit>
    suspend fun uninstallPlugin(name: String): Result<Unit>
}
```

```kotlin
// runtime 层（集成层可直接实例化）
class DefaultWorkspaceInitializer(filesDir: File)  // 或 (context: Context)
class SharedPreferencesAgySettingsStore(context, prefsName=...)
class InMemoryAgySettingsStore(initial=...)
class SharedPreferencesWorkspaceRegistry(context, prefsName=...)
class InMemoryWorkspaceRegistry(records=..., activeId=...)
class DefaultAgyPluginManager(processManager, processConfigProvider: () -> AgyProcessConfig)

// WorkspaceSandboxManager 新增（原构造器新增默认参数 workspaceRegistry: WorkspaceRegistry? = null，向后兼容）
fun listWorkspaceRecords(): List<WorkspaceRecord>
suspend fun createNamedWorkspace(displayName: String): Result<WorkspaceProfile>
suspend fun switchActiveWorkspace(workspaceId: String): Result<WorkspaceProfile>
suspend fun setWorkspacePermissionMode(workspaceId: String, mode: WorkspacePermissionMode): Result<WorkspaceRecord>

// AgyProcessConfigMapper（对象，静态）
object AgyProcessConfigMapper {
    fun toPermissionMode(executionMode: ExecutionMode): AgyPermissionMode
    fun buildProxyEnv(settings: AgyDesktopSettings): Map<String, String>
    fun buildStreamConfig(settings, isolation, workspaceRoot, authEnv=..., extraDirs=..., conversationId=...): AgyProcessConfig
}
```

## 验收命令结果
- `local.properties` 已创建（`sdk.dir=<ANDROID_SDK_DIR>`），未被 git 追踪。
- `JAVA_HOME` / `ANDROID_HOME` 已设置；`testDebugUnitTest compileDebugKotlin --rerun-tasks` 执行结果：
  - **BUILD SUCCESSFUL**
  - 单测 **106 tests, 0 failures, 0 errors**
- 提交于分支 `phase15-runtime-workspace`，11 files changed, 1438 insertions(+), 7 deletions(-)。

## 遗留风险 / 说明
1. `libagy.so` 未打入 `app/src/main/jniLibs/arm64-v8a/`（按 `.gitignore` 不提交二进制），因此 `agy plugin list --json` / `models` 的真机端到端路径无法在本机 JVM 单测覆盖；已通过注入 `RecordingPluginProcessManager` 覆盖命令构造与 JSON 解析，缺失二进制时降级为 `AgyPluginException` 提示。
2. `sandboxEnabled=false` 仅被持久化记录，**不会**弱化 `HOME/TMPDIR/XDG` 沙箱隔离（沿用 Phase 1 fail-closed，无 unrestricted bypass）。
3. 多工作区注册表只持久化「已验证的元数据 + 权限档位」；真实文件系统穿越/符号链接逃逸仍由 `WorkspaceSandboxManager.validatePath`（canonical/`toRealPath`）在每次读写前强制校验。
4. `AppContainer` 尚未装配新的 `AgySettingsStore`/`AgyPluginManager`/`DefaultWorkspaceInitializer`（属集成层职责，未越界修改该文件）；集成层可按上述签名接线。
