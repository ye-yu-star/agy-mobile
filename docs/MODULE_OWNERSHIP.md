# `agy-mobile` 模块所有权与并行开发矩阵（Module Ownership）

本文档锁定 Phase 1 之后各并行 Worker 的文件所有权与修改边界，避免多人/多 Agent 并发开发同一文件造成合并冲突。

## 1. 所有权矩阵

| 角色 / Worker | 拥有目录与文件（独占写权限） | 只读依赖（禁止擅改） | 核心职责 |
| :--- | :--- | :--- | :--- |
| **Architect (Phase 1)** | `docs/ARCHITECTURE.md`<br>`docs/MODULE_OWNERSHIP.md`<br>`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradle/libs.versions.toml`、`gradle/wrapper/*`、`gradlew*`<br>`app/build.gradle.kts`、`app/proguard-rules.pro`、`app/src/main/AndroidManifest.xml`<br>`app/src/main/res/**`<br>`app/src/main/java/com/agymobile/contract/**`<br>`app/src/main/java/com/agymobile/MainActivity.kt`（Phase 1 占位，Phase 1.5 转交 ComposeUI）<br>`app/src/test/java/com/agymobile/contract/**`<br>`scripts/prepare_agy_binary.ps1` | — | 锁定架构边界、契约接口、Gradle 骨架与 Phase 0 协议单测基准。 |
| **Runtime Worker** | `app/src/main/java/com/agymobile/runtime/**`<br>`app/src/test/java/com/agymobile/runtime/**` | `contract/**`<br>`AndroidManifest.xml`（如需新增组件需提交变更说明或由协调者合入） | 实现 `AgyBinaryLocator`、`AgyProcessManager`（`ProcessBuilder` 托管 `libagy.so`）、`AgyForegroundService` + `Notification` 保活、`WorkspaceSandbox` 路径防穿越校验、`AuthManager`（`agy acp --login` PKCE 流程 + Keystore `GEMINI_API_KEY`）。 |
| **CoreEngine Worker** | `app/src/main/java/com/agymobile/engine/**`<br>`app/src/test/java/com/agymobile/engine/**` | `contract/**`<br>`runtime` 对外接口（仅依赖 `contract` 接口） | 实现双向 `stream-json` 会话引擎、输入队列、增量 `text_delta` 拼装、工具调用状态追踪、逐轮 `TokenUsage` 差值与缓存命中率聚合、`PermissionGate` 状态机及审计日志、Stub MCP 调度器。 |
| **ComposeUI Worker** | `app/src/main/java/com/agymobile/ui/**`<br>`app/src/main/java/com/agymobile/MainActivity.kt`（Phase 1.5 起接管）<br>`app/src/main/res/values/strings.xml`（UI 文案增量）<br>`app/src/test/java/com/agymobile/ui/**` | `contract/**` | 实现 Jetpack Compose Material 3 界面：对话流与流式卡片、Token/缓存命中率仪表角标、Google PKCE Custom Tab 登录与 API Key 配置页、工作区管理页、`PermissionGate` 高危确认弹窗、Phase 2 MCP 入口面板。 |
| **MCP Extension Workers (Phase 2)** | `app/src/main/java/com/agymobile/mcp/ssh/**`<br>`app/src/main/java/com/agymobile/mcp/device/**`<br>`app/src/test/java/com/agymobile/mcp/**` | `contract/McpExtensionContract.kt`<br>`contract/PermissionGateContract.kt` | 实现 `AndroidSshMcpContract`（SSHJ + Keystore + 远程目录白名单 + 主机指纹校验）与 `AndroidDeviceMcpContract`（无障碍服务 + Shizuku 提权）。 |
| **Test & Reviewer Worker** | `app/src/test/java/com/agymobile/integration/**`<br>`app/src/androidTest/java/com/agymobile/**` | 全仓库只读审查 + 集成测试补充 | 契约一致性审查、高危操作 Fail-Closed 安全测试、工作区路径穿越与 Symlink 逃逸测试、端到端集成测试及 `assembleDebug` / `testDebugUnitTest` 验收。 |

---

## 2. 跨模块协作与契约变更规则

1. **只依赖契约，不跨层耦合实现类**：
   - `CoreEngine Worker` 与 `ComposeUI Worker` 只能面向 `com.agymobile.contract.*` 接口编程，不得直接引用 `com.agymobile.runtime.*` 内部具体实现类；装配（手动 DI 容器或 Hilt/AppContainer）统一在 `MainActivity` / `AgyMobileApp` 入口处完成。
2. **契约冻结与变更流程**：
   - `com.agymobile.contract.*` 在 Phase 1 完成后进入冻结状态。若后续 Worker 确实需要新增字段或方法，必须通过 Coordinator 发起契约修订（或追加带默认值的 Kotlin 接口方法 / 可选数据类属性），严禁私自修改既有字段类型或破坏二进制/JSON 兼容性。
3. **非追踪敏感与大文件红线**：
   - 任何 Worker 均不得提交 `local.properties`、`app/src/main/jniLibs/arm64-v8a/libagy.so`、任何 `.jks`/`.keystore` 或真实 API Key 到 Git。
   - 所有 Worker 不得引用或触碰仓库外的临时探测路径。
