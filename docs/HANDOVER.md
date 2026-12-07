# agy-mobile 上手参考（架构与工程指引）

> 面向新贡献者与接手者：读完这一份 + `docs/ARCHITECTURE.md`，你应该能在 30 分钟内把项目跑起来并改第一行代码。

| 项 | 值 |
| :--- | :--- |
| 项目名 | `agy-mobile`（Android 本地运行的 Antigravity / `agy` Agent 客户端） |
| 包名 | `com.agymobile` |
| 当前版本 | `1.2.1-s25`（开源基线，`versionCode 15`） |
| 仓库位置 | 本地检出目录 `<path-to-repo>`（公开仓库） |
| 分支 | `main` + 若干 `feature/<area>` 特性分支 |
| 适用对象 | 架构与工程上手参考（非进度记录） |
| 覆盖范围 | 代码 + 文档 + 构建脚本 + 原生二进制获取方式 |

---

## 0. 三十秒摘要

这是一个**把官方 `agy-android` 二进制塞进 APK 里直接跑**的 Android Agent 客户端：
不套 proot 容器，不用 Termux，`libagy.so` 打包进 `jniLibs/arm64-v8a/`，靠 `ProcessBuilder` 拉起，
用 `stream-json` NDJSON 双向流式通信，Compose 做 UI，SSH MCP 把重活甩给云端 Linux。

**它已经能编译、能跑、有 30 个单测文件。** 你要接的三件事排在最后：M2（内置浏览器 + 定时任务）、M3（plugin 市场 + WebUI 面板）、以及签名发布。

### 交接时的实测基线（2026-12-03，接手后请自己复现一遍）

```
:app:testDebugUnitTest    BUILD SUCCESSFUL   30 个测试类 / 198 个用例 / 0 失败 / 0 跳过
:app:assembleDebug        BUILD SUCCESSFUL   app-debug.apk 11,426,909 bytes
APK 内 lib/ 条目          仅 lib/arm64-v8a/libandroidx.graphics.path.so
                          → 说明 libagy.so 当前未就位（见 1.2，属预期状态，不是 bug）
```

一句话：**代码是健康的，缺的只是那个 211 MB 的原生二进制。**

---

## 1. 30 分钟上手

### 1.1 环境要求（缺一不可）

| 依赖 | 版本 |
| :--- | :--- |
| JDK | **17**（Temurin 17 已验证） |
| Android SDK | **platform 34** + **build-tools 34.0.0**（`<ANDROID_SDK_DIR>`） |
| Gradle | 8.9（wrapper 自带） |
| 目标设备 | **ARM64 (arm64-v8a) Android 10+**，API 26 以上；必须真机，模拟器 x86 跑不了 |

环境变量（`ANDROID_HOME` 或 `local.properties` 二选一）：

```powershell
$env:ANDROID_HOME = "<ANDROID_SDK_DIR>"
# 或者不设环境变量，改在仓库根建 local.properties（已被 .gitignore 忽略）：
# sdk.dir=<ANDROID_SDK_DIR>
```

### 1.2 取回原生二进制（**第一步，不做这步编译必失败**）

`libagy.so` 是约 211 MB 的官方 ARM64 ELF，**故意不入 git**（`.gitignore` 里明确禁止）。
开发者须自行合法获取官方 ARM64 `agy-android` 二进制，并核对 SHA-256（不要相信“看起来能跑”）：

```powershell
Get-FileHash "<path-to-agy-android>" -Algorithm SHA256
```

拿到文件后：

```powershell
cd <path-to-repo>
# 方式 A：设环境变量指向你保存的二进制
$env:AGY_ANDROID_BINARY = "<path-to-agy-android>"
.\scripts\prepare_agy_binary.ps1

# 方式 B：直接给路径
.\scripts\prepare_agy_binary.ps1 -SourcePath "<path-to-agy-android>" -Force

# 方式 C：只校验已就位的那份
.\scripts\prepare_agy_binary.ps1 -VerifyOnly
```

脚本会校验 ELF 魔数 + `EM_AARCH64 (0x00B7)` + 复制后 SHA256 一致性，不通过就直接抛错——
**这是防止“下载了 x86_64 或者被截断的文件”的唯一防线，不要跳过。**

期望输出：

```
COPIED: <path-to-agy-android> -> <path-to-repo>\app\src\main\jniLibs\arm64-v8a\libagy.so (211782288 bytes, SHA-256: XXXX...)
```

### 1.3 编译

```powershell
cd <path-to-repo>
.\gradlew.bat :app:assembleDebug          # 产物 app\build\outputs\apk\debug\app-debug.apk
```

首次约 3–6 分钟（依赖已在本地 Gradle 缓存里）。**没有 `libagy.so` 会在这里失败，但 APK 仍能生成**——
只是装到手机上一启动引擎就挂，这点很容易误判，先确认 1.2 做完了。

### 1.4 跑单测（改代码前后的唯一验收口径）

```powershell
.\gradlew.bat :app:testDebugUnitTest
```

30 个测试文件 / **198 个用例**（2026-12-03 实测全绿），覆盖 contract、runtime、engine、mcp.ssh、ui.state。
**提交前必须绿。** 报告在 `app\build\reports\tests\testDebugUnitTest\index.html`。

### 1.4.1 一条命令自检全部前置条件

```powershell
.\scripts\verify_handover.ps1                    # 查 JDK / SDK / wrapper / 二进制 / 单测 / 设备
.\scripts\verify_handover.ps1 -SkipTests         # 只查环境
.\scripts\verify_handover.ps1 -Binary "<path-to-agy-android>" -Install   # 就位二进制并装到手机
```

输出每项 `PASS` / `WARN` / `FAIL`，退出码 = 失败项数。**接手第一天先跑这个。**

### 1.5 装到手机 + 首次登录

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb shell am start -n com.agymobile/.MainActivity
```

首次启动流程（UI 里完成，不要用命令行绕过）：

1. 进 **设置 → 认证**：走 `agy acp --login` 的 PKCE 流程，弹出浏览器授权后回填；
2. 或者填 `GEMINI_API_KEY`（存 Android Keystore，不落明文）；
3. 回主页 → 「点此启动」拉起 ForegroundService → 状态从 `已停止` 变运行中；
4. 新建会话 → 顶部胶囊应显示 `模型名 · effort`。

---

## 2. 这个项目到底在做什么

**目标**：手机上获得和桌面 Antigravity 接近的 Agent 体验——流式输出、工具调用可视化、
Token/缓存统计、工作区沙箱、高危操作拦截、以及把重活交给云端 Linux 执行。

**核心技术路线（Phase 0 实机验证过，别推翻）**：

| 决策 | 原因 | 若推翻会怎样 |
| :--- | :--- | :--- |
| 原生直跑 `libagy.so` | 官方 `agy-android` 就是 ARM64 Bionic 二进制，进程内 execve 最省事 | 退回 proot 容器会带来 3–5 倍启动开销和一整类 chroot 兼容问题 |
| `useLegacyPackaging = true` + 打包成 `libagy.so` | Android 10+ 的 **W^X** 禁止在可写目录执行文件；`nativeLibraryDir` 才有执行权限 | 改成 assets 解压到 `filesDir` → `EACCES`，引擎永远起不来 |
| 只打 `arm64-v8a` | 官方二进制只有 ARM64 | 加 x86_64 支持 = 需要自己交叉编译，不是配置能解决的 |
| `stream-json` NDJSON 双向协议 | `agy --input-format stream-json --output-format stream-json` 原生支持 | 换成伪终端解析输出 → Token 统计和工具状态全丢 |

---

## 3. 代码地图

```
app/src/main/java/com/agymobile/
├── MainActivity.kt                 入口，装配 AppContainer
├── di/AppContainer.kt              手写 DI（无 Hilt），所有实现类的连接点在这里
├── contract/                       ★ 冻结契约层，只放接口和 DTO，禁止塞实现
│   ├── AgyProcessContract.kt       进程生命周期
│   ├── AuthContract.kt             认证
│   ├── StreamJsonModels.kt         NDJSON 事件与 Token 结构
│   ├── PermissionGateContract.kt   高危操作拦截
│   ├── WorkspaceSandboxContract.kt 路径防穿越
│   ├── McpExtensionContract.kt     MCP 扩展点
│   ├── SshMcpContracts.kt          SSH MCP
│   ├── Phase15Contracts.kt         Phase 1.5 增量（未改动上述 6 份冻结契约）
│   ├── Phase2AContracts.kt         Phase 2-A 增量
│   └── DesktopParityContracts.kt   M1 桌面端一致性契约
├── runtime/                        进程 / 工作区 / 认证 / 设置 / 市场
│   ├── AgyBinaryLocator.kt         定位 libagy.so
│   ├── AgyProcessManager.kt        ProcessBuilder 托管 + 输出泵
│   ├── AgyForegroundService.kt     前台服务保活 + 通知
│   ├── WorkspaceSandboxManager.kt  沙箱与路径穿越校验（962 行）
│   ├── WorkspaceRegistry.kt / WorkspaceTrashManager.kt  多工作区 + 回收站
│   ├── AuthManager.kt              PKCE / API Key（760 行）
│   ├── CredentialStore.kt          Android Keystore 封装
│   ├── ProjectStore.kt / DefaultEngineRuntimeController.kt  项目与会话运行时（882 行）
│   ├── AgySettingsStore.kt / AgyProcessConfigMapper.kt      设置 → CLI 参数映射
│   ├── ModelCatalogMapper.kt / AgyMarketCatalogClient.kt    模型目录与 agy-market（1355 行）
│   └── DefaultAgyPluginManager.kt / DefaultWorkspaceInitializer.kt
├── engine/                         ★ 核心，最不该乱动
│   ├── StreamJsonSessionEngine.kt  双向流式会话（1307 行）
│   ├── TokenUsageAggregator.kt     逐轮 token 差值 + 缓存命中率
│   ├── PermissionGateEngine.kt     权限状态机（Plan / Review / Accept Edits / Auto）
│   └── StubMcpExtensionRegistry.kt MCP 调度占位
├── mcp/ssh/                        Phase 2-B 云端 Linux 通道
│   ├── RealAndroidSshMcpServer.kt  内置 SSH MCP Server
│   ├── JschSshTransport.kt         JSch 传输
│   ├── SshHostKeyVerifier.kt       TOFU 指纹校验
│   ├── SshPathGuard.kt             远程目录白名单
│   ├── SshProfileStore.kt          主机配置
│   └── LocalLoopbackMcpHttpServer.kt  127.0.0.1 上的 JSON-RPC 桥
└── ui/
    ├── state/AgyMainViewModel.kt   ★ 3597 行，全局状态机，改这里要小心
    ├── state/ConversationStore.kt  agy-conversations.json 持久化
    ├── screen/ChatScreen.kt        1800 行对话流
    ├── screen/{Connections,Extensions,Settings,Workspace,Auth,EngineAdvanced}Screen.kt
    ├── screen/PermissionGateDialog.kt  高危确认弹窗
    ├── components/{AppNavigationDrawer, FloatingEngineDock, CloudLinuxWebViewPane,
    │               EngineTerminalSheet, MarkdownText, CommonComponents, AgyIcons}.kt
    └── theme/AgyTheme.kt           设计系统（见 docs/DESIGN.md）
```

**规模**：89 个 `.kt`，40,577 行（主代码 59 个文件，测试 30 个文件）。

### 谁负责哪块（并发开发的边界）

完整矩阵见 `docs/MODULE_OWNERSHIP.md`。核心三条规矩：

1. **只依赖 `contract/`，不跨层 new 实现类**——装配统一在 `AppContainer` 完成；
2. **契约冻结**：`contract/` 现有字段不改类型，扩展只能追加带默认值的方法/可选属性；
3. **写权限独占**：谁改 `ui/**` 就不许碰 `runtime/**`，反之亦然。

---

## 4. 运行时怎么走（一张图）

```
MainActivity
   └─ AppContainer 装配
        ├─ AgyBinaryLocator  →  nativeLibraryDir/libagy.so
        ├─ AgyProcessManager →  ProcessBuilder(libagy.so, --input-format stream-json …)
        │      stdin  ←─ NDJSON 用户消息（engine 写）
        │      stdout ─→ NDJSON 事件（text_delta / tool_call / usage …）
        ├─ StreamJsonSessionEngine  拼装增量文本、维护工具调用状态
        ├─ TokenUsageAggregator     逐轮差值 + cache_read_tokens → 缓存命中率
        ├─ PermissionGateEngine     高危操作 → PermissionGateDialog（Fail-Closed）
        └─ AgyForegroundService     保活 + 通知，前台服务类型 dataSync
```

关键细节（踩过的坑，别重犯）：

- **stdout 是逐行 NDJSON**，不是一整块 JSON；解析要按行缓冲，遇半行要留到下一批。
- **Token 是累计值还是差值**：`agy` 每轮上报累计用量，`TokenUsageAggregator` 做差值；直接显示原始值会越滚越大。
- **`PermissionGate` 默认 Fail-Closed**：用户没点同意就当拒绝，绝不能"超时自动放行"。
- **工作区路径校验**必须处理 symlink 逃逸，`WorkspaceSandboxManager` 已有测试覆盖，别绕过它直接用 `File`。

协议字段级定义看 `docs/ARCHITECTURE.md` 第 5 节，别自己猜。

---

## 5. 现在做到哪了

**已完成（可交付）**

| 里程碑 | 内容 | 状态 |
| :--- | :--- | :--- |
| Phase 0 | 实机验证 `libagy.so` 直跑 + stream-json 协议 | ✅ |
| Phase 1 | 六份冻结契约 + 进程/引擎/UI 骨架 | ✅ |
| Phase 1.5 | 工作区多开、回收站、设置存储、插件管理 | ✅（见 `docs/phase15-runtime-report.md`） |
| Phase 2-A | agy-market 客户端、四档 harness 模式、Stitch 风格 UI | ✅ |
| Phase 2-B | 内置 Android SSH MCP Server（JSch + TOFU + 白名单） | ✅ |
| M1 | 桌面端 Antigravity 2.0 一致性：侧边栏、悬浮引擎球、项目/会话持久化 | ✅（`0.3.0-m1`） |
| M1-hotfix | 官方云端 Linux WebView 加固（第三方 Cookie/OAuth 弹窗/渲染崩溃恢复/诊断条） | ✅（`0.3.1-m1`，`63091a9`） |

**当前最高优先级待接手任务（可直接开干）**

| 项 | 说明 | 关键事实与落点 |
| :--- | :--- | :--- |
| **云端 Linux 原生 PTY 终端（P0）** | 绕过老旧系统 WebView，用 Termux 原生 PTY 直跑 `libagy.so --remote-agent` | 在部分 Android 13 ARM64 设备上，自带 WebView 打开 `antigravity.google.com` 会间歇触发渲染进程崩溃；而原生 `libagy.so --remote-agent` 在真 PTY 下复用已登录 PKCE Token 可直接启动至 `CLI ready for user input`。建议接入 JitPack `com.github.termux.termux-app:terminal-emulator` + `terminal-view`，新建 `NativeCloudLinuxTerminalPane.kt`，并在 `CloudLinuxWebViewPane.kt` 顶部提供「原生云端终端 / 内置浏览器」双模式切换。 |
| **国际化 / 多语言支持（P1）** | 抽取 Compose 硬编码中文至标准 Android 资源并支持热切换 | 抽取至 `res/values/strings.xml`（English）+ `res/values-zh-rCN/strings.xml`（简中）等，在系统设置接入 `AppCompatDelegate.setApplicationLocales`。 |

**没做（接手人的活）**

| 项 | 说明 | 落点 |
| :--- | :--- | :--- |
| M2 | 多标签内置浏览器 + 定时自动化任务（`sidecar.json`、`builtin: schedule`） | `docs/DESKTOP_PARITY_CONTRACT.md` §5.1 |
| M3 | `agy plugin` 官方市场对接 + WebUI 面板宿主 | 同上 §5.2 |
| 发布 | 签名配置、`release` 构建（当前 `isMinifyEnabled = false`）、崩溃上报 | `app/build.gradle.kts` |
| 设备 MCP | Shizuku / 无障碍提权（`mcp/device/**`，目前是空占位） | 按 `MODULE_OWNERSHIP.md` 开新 worker |

**git 现状**

```
分支 main            主开发分支（本文件基于开源基线 v1.2.1-s25 描述）
作者                 社区贡献者
remote               随公开仓库一起托管
未并入 main 的分支    feature/<area> 特性分支
tag                  建议按版本发布节奏打 tag（如 v1.2.1-s25）
```

> 本地开发建议使用 `feature/<area>` 特性分支，通过合并请求（PR）合入 `main`。

---

## 6. 已知坑（按踩到的概率排序）

| # | 现象 | 原因 | 处置 |
| :--- | :--- | :--- | :--- |
| 1 | `libagy.so` 找不到 / `EACCES` | 二进制没放进 `jniLibs`，或 `useLegacyPackaging` 被改回 false | 跑 `prepare_agy_binary.ps1`；确认 `packaging.jniLibs.useLegacyPackaging = true` |
| 2 | x86 模拟器上引擎起不来 | 只打 `arm64-v8a` | 用 ARM64 真机（API 26+） |
| 3 | 正则崩溃：`PatternSyntaxException` 出现在 fork bomb 检测 | Android 是 **ICU4C** 正则，不是 PCRE，`{` 需转义 | 参考 commit `6e13a9d`，新增正则必须加 audit 测试 |
| 4 | Compose 崩溃 `duplicate LazyColumn key` | 列表 key 重复 | 参考 commit `992e1d5`，key 必须全局唯一 |
| 5 | 模型/effort 参数冲突 | CLI 参数与 UI 选择的 effort 同时下发 | 走 `AgyProcessConfigMapper` 统一映射，别在 ViewModel 里拼参数 |
| 6 | 登录后 token 读不到 | `antigravity-oauth-token` 在 `geminiDir` 下的路径探测 | 参考 commit `b565021` |
| 7 | 单测改完就红 | `unitTests.isReturnDefaultValues = true` 掩盖了 Android 桩行为 | 用 `kotlinx-coroutines-test` 的 `TestDispatcher`，别依赖真 Looper |
| 8 | 中文/emoji 路径写入失败 | 文件名过长或非 UTF-8 | `gradle.properties` 已设 `file.encoding=UTF-8`，Java 侧统一 `StandardCharsets.UTF_8` |
| 9 | SSH 首次连接被拒 | TOFU 指纹未确认 | 走 UI 的指纹确认弹窗，不要跳过 `SshHostKeyVerifier` |
| 10 | `agy` 二进制来源丢了 | 只存在 `%TEMP%` | 见 1.2，交接前必须转存到持久位置 |

---

## 7. 开发流程约定（沿用，不要另起一套）

1. **一任务一 worktree 一分支**：分支名 `feature/<area>` 或 `<phase>-<area>`，例如 `m1-ui`、`p2b-ssh-backend`；
2. **契约先行**：新能力先在 `contract/` 加接口，再由不同 worker 各写实现，最后在 integration 分支合；
3. **验收口径固定**：`:app:testDebugUnitTest` 全绿 + `:app:assembleDebug` 成功，两条都过才算完；
4. **提交信息**：`feat(scope): …` / `fix(scope): …`，scope 用模块名（`m1-ui` / `ssh` / `p0`）；
5. **禁提交**：`local.properties`、`libagy.so`、`.jks/.keystore`、任何真实 API Key。

---

## 8. 上手前检查清单（请逐项打勾）

- [ ] `agy-android` 原始二进制（SHA256 ________）已按 1.2 合法获取并核对
- [ ] 仓库已克隆到本地并切到目标分支（`main` 或 `feature/<area>`）
- [ ] `docs/` 各文档 + 本文件随仓库一起走
- [ ] 认证方式说明：`agy acp --login` 的 PKCE 走哪个 Google 账号 —— **账号归属单独管理，密钥不进仓库**
- [ ] 若要发版：签名 keystore 与口令（当前仓库无 `.jks`，release 用的是 debug 签名）
- [ ] SSH MCP 测试机：主机 / 端口 / 用户名 / 指纹（口令走 Keystore，不写文档）
- [ ] 本地工作目录不含个人路径或内部工作区痕迹
- [ ] 设计系统：`docs/DESIGN.md`（色板/字号/间距是硬规范，UI 改动必须对齐）
- [ ] 已跑通：`testDebugUnitTest` 绿 + `assembleDebug` 出包 + 真机启动登录成功

---

## 9. 排障速查

```powershell
# 二进制就位了吗（应有 211,782,288 bytes）
Get-Item app\src\main\jniLibs\arm64-v8a\libagy.so | Select-Object Length

# 二进制是不是 ARM64 ELF
.\scripts\prepare_agy_binary.ps1 -VerifyOnly

# 构建 + 单测一步到位
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# 看设备 ABI（必须是 arm64-v8a）
adb shell getprop ro.product.cpu.abi

# 引擎日志
adb logcat -s AgyProcessManager:* AgyForegroundService:* StreamJsonSessionEngine:*

# 会话/项目持久化文件位置（应用私有目录）
adb shell run-as com.agymobile ls -l files/
```

---

## 10. 文档索引

| 文件 | 什么时候看 |
| :--- | :--- |
| `docs/HANDOVER.md` | **本文件**，先读这个 |
| `docs/ARCHITECTURE.md` | 要改引擎/进程/协议时（NDJSON 字段级定义在这里） |
| `docs/DESKTOP_PARITY_CONTRACT.md` | 做 M1/M2/M3 与桌面端对齐时（含持久化文件格式） |
| `docs/MOBILE_IA.md` | 改导航层级、页面结构时 |
| `docs/DESIGN.md` | 改任何视觉（色值、字号、动效、触控尺寸）时 |
| `docs/MODULE_OWNERSHIP.md` | 多人/多 Agent 并行前，先确认写权限边界 |
| `docs/phase15-runtime-report.md` | 想知道 Phase 1.5 加了哪些文件与接口签名 |

---

*本文件为架构与工程上手参考，基于开源基线 `v1.2.1-s25` 的代码与 git 状态整理，未包含任何凭证或个人信息。文中以 `<...>` 标注的占位符需按你的本地环境补齐。*
