# agy-mobile 桌面端 Antigravity 2.0 移植契约（M1–M3 Desktop Parity Contract）

> 本文档定义 `agy-mobile` 从 M1 到 M3 分阶段 1:1 移植桌面端 Antigravity 2.0 能力的产品边界、交互结构、运行时约束与增量契约接口。
> 现有 6 份 Phase 1 冻结契约文件（`AgyProcessContract.kt`、`AuthContract.kt`、`McpExtensionContract.kt`、`PermissionGateContract.kt`、`StreamJsonModels.kt`、`WorkspaceSandboxContract.kt`）保持 100% 源码与二进制兼容；本阶段所有新增模型统一落盘于 [`DesktopParityContracts.kt`](../app/src/main/java/com/agymobile/contract/DesktopParityContracts.kt)。

---

## 1. 关键实测背景与架构约束

1. **官方 `libagy.so`（`agy-android`）实测边界**：
   - 经真机/二进制实测，官方 `libagy.so` 的 `--remote-agent` 参数**暂不支持** `--print` / `--input-format stream-json`（直接传入会报错：`error: --remote-agent does not support --print yet`）。
   - `--remote-agent` 仅支持交互式运行；同时 Google 官方提供 `https://antigravity.google.com` 网页端（官方 Remote Agents 云端 Linux 沙箱），并支持通过 `libagy.so remote-control start / status / stop` 桥接本机与官方控制台。
2. **云端 Linux 零配置双通道 + 高级选配架构**：
   - **通道 1 — 官方云端 Linux 网页直连（`ExecutionEnvironment.CLOUD_REMOTE_AGENT`）**：直接连接 `https://antigravity.google.com`，个人 Google AI Pro/Ultra 账号零配置使用云端 Linux 沙箱，无需自行租用或配置 SSH 服务器。
   - **通道 2 — 引擎本地控制与交互终端（`EngineRuntimeController`）**：通过 `libagy.so remote-control start / status / stop` 管理远程控制守护并解析 `https://antigravity.google.com/...` 接入 URL，同时提供沙箱内受控交互命令执行与实时日志流。
   - **高级选配 — 自有 SSH 主机（`ExecutionEnvironment.CUSTOM_SSH`）**：完整保留 Phase 2-B 已实现的 `RealAndroidSshMcpServer`（JSch + Android Keystore + TOFU 指纹固定 + 远程目录白名单），作为企业/私有服务器高级选项。
3. **Android ART ICU4C 正则铁律**：
   - 所有生产代码中出现的 `Regex(...)` 严禁在字符类或有效量词外出现未转义的 `{`、`}`、`]`，严禁使用 JVM 专属内联标志 `(?d)` / `(?U)`，必须 100% 通过 `AndroidIcuRegexAuditTest`。
4. **安全与合规红线**：
   - 严禁读取或引用仓库外临时目录，严禁提取或硬编码任何私有 OAuth/CSRF 凭证，严禁提交 `local.properties` 或 `libagy.so`。

---

## 2. 侧边栏结构与会话 6 项动作（M1）

### 2.1 侧边栏一级导航结构（对齐桌面端 Antigravity 2.0）

```text
NavigationDrawer (Desktop Parity)
├── [+ 新建对话]                  -> 创建当前项目与执行环境下的新会话
├── 自动化任务                    -> M2 接入 sidecar.json (builtin: schedule)
├── 技能与自定义                  -> Skills / Rules / Workflows 管理入口
├── 扩展插件                      -> agy plugin 本地 + M3 官方市场宿主
├── 项目管理 (ProjectRepository)  -> 折叠分组展示项目（含默认本地项目与云端 Linux 项目）
│   ├── 默认工作区 (id="default", LOCAL_SANDBOX, 不可删除)
│   ├── 云端 Linux (Remote Agent) (id="cloud-remote-default", https://antigravity.google.com)
│   └── 用户自定义本地/云端项目 (新建 / 重命名 / 折叠 / 删除)
├── 对话管理 (ConversationStore)  -> 按 projectId 分组，支持置顶、归档筛选与搜索
└── 系统设置 (SettingsScope.ANTIGRAVITY_MAIN) -> Antigravity 主设置入口
```

### 2.2 会话 6 项标准动作（`ConversationMenuAction`）

每条历史会话均支持以下 6 项标准操作（通过 `ConversationMenuAction` 枚举契约对齐前后端）：

| 枚举值 | 中文标签 | 语义与数据落盘 |
| :--- | :--- | :--- |
| `RENAME` | 重命名 | 修改 `StoredConversation.title` 并持久化到 `agy-conversations.json` |
| `PIN_TOGGLE` | 置顶 / 取消置顶 | 切换 `StoredConversation.isPinned`，置顶会话优先排序 |
| `ARCHIVE_TOGGLE` | 归档 / 取消归档 | 切换 `StoredConversation.isArchived`，默认列表隐藏已归档会话并提供归档视图 |
| `SPLIT_PANE` | 分屏 | 展开/切换辅助窗格 `AuxiliaryPaneType`（浏览器 / 终端 / 变更文件 / 产物 / Sidecar） |
| `DUPLICATE` | 复制 | 调用 `duplicateConversation(source, newId, nowMs)` 深拷贝消息并重新生成全部 UUID，清空 `remoteConversationId`，标题追加 `" (副本)"` |
| `EXTENSIONS` | 扩展插件 | 跳转当前会话关联的插件/MCP 配置面板 |

---

## 3. 可收缩悬浮引擎球与设置严格二分法（M1）

### 3.1 悬浮引擎球 4 项动作

悬浮引擎球实时订阅 `EngineRuntimeController.statusFlow`（`STOPPED` / `STARTING` / `READY` / `BUSY` / `ERROR`），展开后提供 4 个固定动作：

1. **重启（Restart）**：调用 `EngineRuntimeController.restartEngine()`，状态经 `STARTING` 校验 `libagy.so` 并执行会话重启回调后恢复 `READY`（失败转 `ERROR`）。
2. **终端（Terminal）**：打开辅助终端面板（`AuxiliaryPaneType.TERMINAL`），绑定 `terminalLinesFlow`（最多 500 行环形缓冲，每行独立 UUID 防 Compose `LazyColumn` key 冲突）并支持调用 `runTerminalCommand(command)` 与 `clearTerminalLogs()`。
3. **缩小（Minimize）**：将悬浮展开面板收起为单手友好的紧凑状态球。
4. **引擎设置（Engine Settings）**：直达 `SettingsScope.ENGINE_ADVANCED`（应用与引擎高级设置）。

### 3.2 设置严格二分法（`SettingsScope`）

| 作用域 | 枚举值 | 入口位置 | 负责配置项 |
| :--- | :--- | :--- | :--- |
| **Antigravity 主设置** | `ANTIGRAVITY_MAIN` | 侧边栏底部「系统设置」 | 账号登录（Google PKCE / API Key）、模型与推理强度、权限预设、主题外观、自定义指令、项目与会话管理 |
| **应用与引擎高级设置** | `ENGINE_ADVANCED` | 悬浮引擎球「引擎设置」 | `libagy.so` 路径诊断、网络代理（HTTP/HTTPS/NO_PROXY）、Remote Control 启停与设备名、终端沙箱开关、前台保活服务、底层诊断日志 |

---

## 4. 数据持久化与向后兼容契约（M1）

### 4.1 项目存储：`agy-projects.json`（`FileProjectRepository`）
- 存储位置：`filesDir/agy-projects.json`，采用 `.tmp` + 原子替换写入。
- 首启或文件损坏时自动降级/预置两个内置项目：
  - `id = "default"`、`name = "默认工作区"`、`workspacePath = <defaultWorkspacePath>`、`isCloudRemote = false`（受保护，禁止删除）
  - `id = "cloud-remote-default"`、`name = "云端 Linux (Remote Agent)"`、`workspacePath = "https://antigravity.google.com"`、`isCloudRemote = true`

### 4.2 会话存储：`agy-conversations.json`（`FileConversationStore`）
- `StoredConversation` 增量扩展 3 个带默认值的持久化字段：
  - `projectId: String = "default"`
  - `isArchived: Boolean = false`
  - `environment: String = "LOCAL_SANDBOX"`（对应 `ExecutionEnvironment.name`）
- **100% 向后兼容**：读取旧版无上述字段的 `agy-conversations.json` 时自动填充默认值，绝不丢失旧会话或抛出反序列化异常。

---

## 5. M2 与 M3 接口预留规范

### 5.1 M2 预留：多标签内置浏览器 + 自动化任务（`sidecar.json` / `builtin: schedule`）
- **辅助窗格多标签浏览器**：基于 `AuxiliaryPaneType.BROWSER` 承载：
  - 官方云端 Linux（`https://antigravity.google.com`）零配置直连页签；
  - 本地/远程 Web 预览页签与文档页签；
  - Cookie / Session 隔离在应用私有 WebView 存储中，严禁跨账号泄露。
- **自动化任务（`builtin: schedule`）**：
  - 兼容桌面端 `sidecar.json` 声明式任务描述（`type = "builtin: schedule"`，包含 `id`、`name`、`cron` / `intervalSeconds`、`prompt`、`projectId`、`environment`、`enabled`）；
  - 移动端在 M2 通过 Android `WorkManager` + 前台通知调度执行，并回写执行历史至指定项目会话。

### 5.2 M3 预留：`agy plugin` 官方市场 + `sidecar.json` WebUI 面板宿主
- **官方插件市场与社区市场双源**：
  - 延续现有 `AgyPluginManager`（`libagy.so plugin list/install/enable/disable/uninstall`）与 `AgyMarketService`（`agy-market-catalog`），在 M3 统一支持官方插件源与本地 manifest 校验。
- **`sidecar.json` WebUI 面板宿主**：
  - 基于 `AuxiliaryPaneType.SIDECAR` 承载插件声明的局部 WebUI（仅允许 `127.0.0.1` loopback 或经过校验的本地静态资源，强制携带单次会话 Bearer Token，遵循最小权限原则）。

---

## 6. 总装配层（Integration）接入摘要

后续在 `AppContainer.kt` 与 `AgyMainViewModel.kt` 装配时，仅需接入以下 3 个 M1 后端入口：

1. **`ProjectRepository`** → `FileProjectRepository(File(appContext.filesDir, FileProjectRepository.DEFAULT_FILE_NAME), defaultWorkspaceRootPath)`
2. **`EngineRuntimeController`** → `DefaultEngineRuntimeController(binaryLocator = binaryLocator, sandboxManager = workspaceSandboxManager, onRestartSession = { ... }, proxyEnvProvider = { ... })`
3. **`ConversationStore` 增量能力** → 使用 `StoredConversation.projectId` / `isArchived` / `environment` 以及顶层函数 `duplicateConversation(source, newId, nowMs)` 驱动侧边栏 6 项会话操作。
