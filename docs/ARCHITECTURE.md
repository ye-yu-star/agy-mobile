# `agy-mobile` 系统架构设计（Phase 1 契约与骨架）

## 1. 设计目标与核心约束

`agy-mobile` 是面向 Android（ARM64 / API 26+）的原生 Antigravity (`agy-android`) 本地运行客户端。系统严格遵循以下架构原则：

1. **原生直跑、取消本地 proot**：直接打包官方 `agy-android` ARM64 Bionic PIE 二进制（ELF `ET_DYN`, `EM_AARCH64`）为 `app/src/main/jniLibs/arm64-v8a/libagy.so`，借助 Gradle `jniLibs.useLegacyPackaging = true`（AGP 自动向合并后的 Manifest 注入 `android:extractNativeLibs="true"`）由系统安装包解压至 `applicationInfo.nativeLibraryDir`，在具备可执行权限（`r-xp`）的只读系统解压目录中直接 `ProcessBuilder` 拉起，绕过 Android 10+（API 29+）应用私有可写目录（`filesDir` / `dataDir`）的 `W^X` / `noexec` 限制。
2. **严格安全与合规边界**：
   - 严禁提取、硬编码、读取或代理任何第三方官方客户端私有 OAuth/CSRF 凭证。
   - 认证仅支持两条官方路径：`agy acp --login`（PKCE 浏览器/Custom Tab 授权回填）或用户主动输入的标准 `GEMINI_API_KEY`（经 Android Keystore 加密存储，仅在子进程启动时注入环境变量）。
   - 本地工作区严格根目录隔离，禁止路径穿越（`..`）及符号链接逃逸；所有高危操作经统一 `PermissionGate` 显式弹窗确认。
3. **契约先行（Contract-First）**：`com.agymobile.contract` 包作为 Phase 1 稳定边界，为后续并行开发 `runtime`、`engine`、`ui` 及 Phase 2 `mcp` 模块的 Worker 锁定数据结构、状态机与接口契约。

---

## 2. 模块划分

```text
app/src/main/java/com/agymobile/
├── MainActivity.kt                  # 最小 Compose 入口与权限/服务引导占位
├── contract/                        # [Phase 1 冻结契约层]
│   ├── AgyProcessContract.kt        # 二进制定位、进程生命周期、ForegroundService 状态契约
│   ├── StreamJsonModels.kt          # 双向 stream-json NDJSON 数据模型、解析器、Token/缓存命中率计算
│   ├── AuthContract.kt              # agy acp --login PKCE 与 API Key 认证契约
│   ├── WorkspaceSandboxContract.kt  # 工作区目录隔离、HOME/TMPDIR 隔离与路径校验契约
│   ├── PermissionGateContract.kt    # 高危操作（删文件/Shell/外网/SSH/设备控制）拦截状态机
│   └── McpExtensionContract.kt      # Phase 2 Android SSH MCP 与 Device MCP 预留接口及空桩
├── runtime/                         # [Phase 1.5 Runtime Worker] 进程托管、前台服务、沙箱、凭证库
├── engine/                          # [Phase 1.5 Core Engine Worker] NDJSON 流驱动、会话与门禁调度
├── ui/                              # [Phase 1.5 Compose UI Worker] 对话流、鉴权、工作区、门禁弹窗
└── mcp/                             # [Phase 2 Extension Workers] SSH MCP (SSHJ) & Device MCP (Shizuku)
```

---

## 3. 进程模型与 ForegroundService 保活生命周期

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Starting: startSession(AgyProcessConfig)
    Starting --> Running: libagy.so 进程启动 & stdin/stdout 管线就绪
    Starting --> Failed: 二进制缺失 / W^X 执行失败 / 环境变量错误
    Running --> Running: 循环写入 user NDJSON / 读取 init, step_update, result
    Running --> Stopping: closeStdinAndWait() / terminate()
    Running --> Exited: 子进程 EOF 或非零退出
    Stopping --> Exited: SIGTERM / 进程回收
    Exited --> Idle: reset()
    Failed --> Idle: reset()
```

### 3.1 `libagy.so` 原生启动与目录隔离策略

- **二进制打包（不入 Git）**：`scripts/prepare_agy_binary.ps1` 将官方 `agy-android` ARM64 二进制复制至 `app/src/main/jniLibs/arm64-v8a/libagy.so`（已在 `.gitignore` 中忽略）。
- **运行时定位**：`AgyBinaryLocator` 通过 `context.applicationInfo.nativeLibraryDir` 拼装 `<nativeLibraryDir>/libagy.so`，启动前校验 `exists()` 与 `canExecute()`。
- **环境变量隔离（`WorkspaceSandbox.buildIsolatedEnvironment`）**：
  - `HOME = <filesDir>/agy-home`（使 `~/.gemini/antigravity-cli/` 配置、对话日志与官方登录凭据完全落在应用沙箱私有目录内，不触碰外部共享存储）。
  - `TMPDIR = <cacheDir>/agy-tmp`（避免 Android 上 `/tmp` 不可写导致工具/子进程失败）。
  - `XDG_CONFIG_HOME = <filesDir>/agy-home/.config`、`XDG_CACHE_HOME = <cacheDir>/agy-cache`。
  - 工作进程工作目录 `ProcessBuilder.directory(File(workspaceRoot))`，并通过 `--add-dir` 仅显式授权用户选定的额外目录，默认禁止越权访问非工作区路径（`allowNonWorkspaceAccess = false`）。
  - 当用户选择 `GEMINI_API_KEY` 模式时，运行时从 Android Keystore 解密并仅向本次子进程 `env` 注入 `GEMINI_API_KEY`，严禁写入 `settings.json` 或任何持久化明文日志文件。

### 3.2 ForegroundService 保活策略

- Android 后台长连接/流式推理容易被系统冻结或杀进程，因此当 `AgyProcessState` 进入 `Starting` / `Running` 时，由 `AgyForegroundServiceController` 拉起前台服务：
  - `AndroidManifest.xml` 声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC` 与 `POST_NOTIFICATIONS`。
  - `Service` 声明 `android:foregroundServiceType="dataSync"`（适配 Android 14 / API 34 强制前台服务类型校验）。
  - 通知栏实时反映 `ForegroundServiceState`：`ACTIVE_IDLE`（待命保活）与 `STREAMING_TURN(turnNumber, summary)`（正在执行第 N 轮推理），支持通知操作按钮触发安全中断（`interruptTurn`）或停止服务。
  - 当 `AgyProcessState` 进入 `Exited` / `Failed` 或用户显式关闭会话后，自动降级并停止前台服务以节省电量。

---

## 4. 合规认证流程（PKCE 浏览器回填 & API Key）

`AuthContract` 严格屏蔽任何私有 Token 提取行为，提供以下两种合规模式：

```mermaid
sequenceDiagram
    participant U as 用户 / Compose UI
    participant AM as AuthManager (runtime)
    participant AGY as libagy.so (acp --login)
    participant B as Chrome Custom Tab / 浏览器

    U->>AM: 点击「使用 Google 账号登录」
    AM->>AGY: 启动 libagy.so acp --login (HOME=app私有目录)
    AGY-->>AM: stdout 输出 Google OAuth PKCE 授权 URL
    AM-->>U: 状态切换 AwaitingBrowserCallback(authUrl)
    U->>B: 拉起 Custom Tab 打开 authUrl
    B-->>U: 用户完成 Google 登录并复制授权码/回调串
    U->>AM: submitPkceAuthorizationCode(code)
    AM->>AGY: 写入授权码到 acp --login stdin
    AGY-->>AM: 校验通过并把官方凭据缓存到 $HOME/.gemini/，进程 exit 0
    AM-->>U: 状态切换 Authenticated(OAUTH_PKCE)
```

备选模式（`AuthMethod.GEMINI_API_KEY`）：
- 用户在设置页输入个人 Gemini API Key（`CharArray` 传入后即清零）。
- 通过 Android Keystore AES-GCM（或 Jetpack Security `EncryptedSharedPreferences`）加密落盘。
- 每次拉起 `libagy.so` 时通过 `AuthManager.resolveLaunchEnv()` 注入进程环境变量 `GEMINI_API_KEY`。

---

## 5. 双向 `stream-json` NDJSON 协议契约

启动命令：
```text
<nativeLibraryDir>/libagy.so --input-format stream-json --output-format stream-json [--model <slug>] [--effort <level>] [--conversation <id>]
```

### 5.1 输入消息（Android -> `agy` stdin，逐行 NDJSON）

`agy` 支持字符串或 `text` 块数组两种 `message.content` 形态（注：目前 CLI 仅允许 `type="text"` 块，其余类型会触发协议错误并终止会话；且禁止将 `/model`、`/usage` 等本地斜杠命令直接塞入 `stream-json` 会话，此类查询应走独立 `runOneShot`）：

```json
{"event":"user","message":{"content":"Reply with exactly the word: apple. Nothing else."}}
{"event":"user","message":{"content":[{"type":"text","text":"Summarize the workspace."}]}}
```

### 5.2 输出事件（`agy` stdout -> Android，逐行 NDJSON）

实测事件序列由 `init`（全局一次）、若干 `step_update`（轮内增量）、以及每轮结束时的 `result`（每轮一次）组成：

```json
{"event":"init","conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","init":{"cwd":"/data/user/0/com.agymobile/files/workspaces/demo","tools":["ask_permission","run_command","write_to_file"],"permission_mode":"request-review"}}
{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":0,"state":"DONE","step_type":"user_input"}}
{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":2,"state":"ACTIVE","step_type":"agent_response","text_delta":"apple"}}
{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":2,"state":"DONE","step_type":"agent_response","text_delta":"\n","duration_seconds":1.169607627,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":30388}}}
{"event":"result","result":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","status":"SUCCESS","response":"apple\n","duration_seconds":1.427806958,"num_turns":1,"usage":{"input_tokens":30384,"output_tokens":4,"thinking_tokens":0,"cache_read_tokens":0,"total_tokens":30388}}}
{"event":"step_update","step_update":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","step_index":4,"state":"DONE","step_type":"agent_response","text_delta":"apple\n","duration_seconds":0.895679386,"usage":{"input_tokens":278,"output_tokens":4,"thinking_tokens":0,"cache_read_tokens":30214,"total_tokens":282}}}
{"event":"result","result":{"conversation_id":"9ec58bfd-4d67-4f5e-83a5-9d907e9c6b1f","status":"SUCCESS","response":"apple\n","duration_seconds":2.548755756,"num_turns":2,"usage":{"input_tokens":30662,"output_tokens":8,"thinking_tokens":0,"cache_read_tokens":30214,"total_tokens":30670}}}
```

### 5.3 逐轮 Token 统计与缓存命中率口径

实测第 2 轮 `step_update.usage` 为 `input_tokens=278, cache_read_tokens=30214, output_tokens=4, total_tokens=282`，表明：
1. **`input_tokens` 为未命中缓存的新增输入 Token，不含 `cache_read_tokens`**（且 `total_tokens = input_tokens + output_tokens`）。因此总提示词 Token 数为：
   $$\text{totalPromptTokens} = \text{input\_tokens} + \text{cache\_read\_tokens}$$
2. **缓存命中率（Cache Hit Rate）**定义为：
   $$\text{cacheHitRate} = \begin{cases} \dfrac{\text{cache\_read\_tokens}}{\text{input\_tokens} + \text{cache\_read\_tokens}}, & \text{if } \text{input\_tokens} + \text{cache\_read\_tokens} > 0 \\ 0.0, & \text{otherwise} \end{cases}$$
   以上述第 2 轮单步为例：$\frac{30214}{278 + 30214} = \frac{30214}{30492} \approx 99.09\%$。
3. **`result.usage` 为整个会话的累计值**，`step_update.usage` 为单步值。引擎层（`StreamJsonModels.kt` 中已提供 `TokenUsage.deltaFrom(previousCumulative)`）通过相邻两轮 `result.usage` 作差即可得到准确的**单轮增量 Token 消耗与单轮缓存命中率**，同时保留累计总量。

---

## 6. 高危操作拦截状态机（`PermissionGate`）

```mermaid
stateDiagram-v2
    [*] --> PolicyCheck: 工具或扩展发起高危操作请求
    PolicyCheck --> DeniedImmediate: 命中会话级 DENY 规则
    PolicyCheck --> AllowedImmediate: 命中会话级 ALLOW 规则（且无 DENY 冲突）
    PolicyCheck --> AwaitingUserDialog: 默认走人工确认（Fail-Closed）
    AwaitingUserDialog --> ApprovedOnce: 用户点击「本次允许」
    AwaitingUserDialog --> ApprovedSession: 用户点击「本会话允许此类目标」
    AwaitingUserDialog --> DeniedByUser: 用户点击「拒绝」
    AwaitingUserDialog --> TimedOutDenied: 超时（默认 60s）或协程取消自动拒绝
    ApprovedOnce --> [*]
    ApprovedSession --> [*]
    DeniedImmediate --> [*]
    DeniedByUser --> [*]
    TimedOutDenied --> [*]
```

- **覆盖的 5 类高危操作（`HighRiskOperationType`）**：
  1. `FILE_DELETE`：本地工作区或远端文件删除
  2. `SHELL_EXEC`：本地 `run_command` / Bionic Shell 执行
  3. `NETWORK_EGRESS`：非沙箱出网 HTTP/网络请求
  4. `REMOTE_SSH`：SSH 连接及远端命令执行
  5. `DEVICE_CONTROL`：无障碍 UI 注入或 Shizuku 提权命令
- **规则优先级**：`DENY > ASK > ALLOW`。任何超时、异常或弹窗取消均执行 **Fail-Closed（默认拒绝）**，并写入 `auditTrail`。
- **与 `agy` 运行时的衔接策略**：
  - 在 `stream-json` 模式下（注：官方 CLI 在 `stream-json` 输入模式不支持 stdin `control_request`/`control_response` 交互帧），`agy` 绝不默认开启 `--dangerously-skip-permissions`；危险内建操作由 `settings.json` 策略与工作区沙箱限制，所有扩展能力（SSH / Device / 受控工具）通过本地 MCP Server 在 `invokeTool` 执行前**挂起协程等待 `PermissionGate.requestApproval(...)`**。
  - 在后续 Phase 1.5/2 可选切换 `agy acp --stdio` 模式时，`session/request_permission` JSON-RPC 回调可直接桥接到同一 `PermissionGate`。

---

## 7. Phase 2 预留扩展点（MCP Extension Contracts）

Phase 1 在 `McpExtensionContract.kt` 中锁定以下两套本地 MCP Server 契约，并提供安全空桩（`StubAndroidSshMcpServer`、`StubAndroidDeviceMcpServer`），确保不阻塞 Phase 1 编译：

1. **内置 Android SSH MCP Server（`AndroidSshMcpContract`）**：
   - 技术栈定位：Kotlin + `SSHJ` + Android Keystore（管理 Ed25519/ECDSA 私钥或加密密码）+ `known_hosts` SHA-256 指纹校验。
   - **替代本地 proot**：当 Agent 需要编译、Docker、Python/Node 重型工具链时，通过 SSH MCP 按需调度云端 Linux 环境，无需在手机端运行臃肿的 `proot` Linux 容器。
   - **远程目录白名单**：每次 `executeRemoteCommand` 必须经过 `isRemoteDirectoryAllowed(profile, remoteDir)` 规范化路径前缀校验，并经 `PermissionGate(REMOTE_SSH)` 确认。
2. **内置 Android Device MCP Server（`AndroidDeviceMcpContract`）**：
   - 能力探测：`DeviceCapabilityStatus` 暴露无障碍服务与 Shizuku 授权状态。
   - 动作集合：`Tap`、`Swipe`、`InputText`、`GlobalKey`、`ShizukuShell`，所有操作强制经 `PermissionGate(DEVICE_CONTROL)` 确认。
