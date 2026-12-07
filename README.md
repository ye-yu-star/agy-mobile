# AGY Mobile

**AGY Mobile** 是一个原生运行在 **Android (ARM64)** 上的 [Antigravity](https://antigravity.google)（`agy`）本地 Agent 客户端，使用 **Kotlin + Jetpack Compose + Coroutines** 构建。它把官方的 ARM64 命令行引擎 `libagy.so` 直接打包进 APK 并在进程内拉起，用 `stream-json` NDJSON 双向流式协议驱动对话、工具调用与 Token 统计，目标是在手机上获得与桌面端 Antigravity 接近的 Agent 体验。

- **Engine (Native / AArch64):** Antigravity `agy-android`
- **UI / Runtime:** Kotlin, Jetpack Compose, Coroutines
- **Protocol:** `--input-format stream-json --output-format stream-json`
- **License:** [GNU General Public License v3.0](LICENSE)

> 当前版本基线：`v1.2.1-s25`。本仓库源码以 GPL-3.0 开源；官方 `agy-android` 二进制**不包含**在本仓库中，须由使用者自行合法获取（见下文「快速构建」）。

---

## 核心特性

以下特性严格对齐 `v1.2.1-s25` 已实现的能力，不含未实现的占位承诺。

### 原生直跑 `libagy.so`（Native Direct Execution）

- 官方 `agy-android` 二进制以 `app/src/main/jniLibs/arm64-v8a/libagy.so` 形式打包，配合 `packaging.jniLibs.useLegacyPackaging = true`（`extractNativeLibs=true`），让 Android 将其解压到 `nativeLibraryDir` 并获得可执行权限，从而**绕过 Android 10+ 的 W^X 限制**，无需 `proot` 容器。
- 引擎通过 `ProcessBuilder` 在进程内拉起，使用双向 `stream-json` NDJSON 流式引擎完成逐轮增量文本、工具调用与用量上报。

### 合规认证与多引擎路由（Compliance Auth & Multi-Engine Routing）

- 支持官方 `agy acp --login` 的 **Google PKCE OAuth** 浏览器授权回填流程；**严禁提取、硬编码或代理第三方客户端私有 OAuth 凭证**。
- 个人 API Key 通过 **Android Keystore** 以 **AES-256-GCM** 加密存储，不落明文。
- 支持兼容 **OpenAI / Gemini / Anthropic** 标准 API 的副引擎直连，以及网页 Chat 剪贴板接力。

### 实时双池配额与原生 Token 统计（Quota & Token Analytics）

- 接入官方 `libagy.so usage --json`，实时展示 **Gemini** 与 **Claude/GPT** 双池的 5 小时 / 周额度与重置倒计时。
- 原生 Kotlin `TokenAnalyticsScreen`：KPI 汇总、缓存命中率、等效 API 估价、84 天热力图，以及按模型 / 项目 / 会话维度的排行。

### 本地工具链与设备安全操控（Local Toolchain & Device Control）

- **Android Accessibility 无障碍服务**：720p 看屏截图，以及 15+ 手势 / 输入 / 应用操控原语，带操作光点浮层。
- **通知读取与 `RemoteInput` 直接回复**。
- **系统控制**：音量 / 亮度 / 手电筒 / Wi-Fi / 闹钟。
- **白名单 Shizuku Binder 通道**。
- **全局一键急停 Kill Switch** 与 5 大能力分权开关（Fail-Closed 默认拒绝）。

### 云端 Linux 与扩展生态（Cloud Linux & Extensibility）

- **Termux 原生 PTY** 运行 `libagy.so --remote-agent`。
- 内置基于 **JSch + TOFU 指纹校验 + 远程目录白名单** 的本地 SSH MCP Server。
- 多标签内置浏览器、**WorkManager Cron** 自动化任务、Skills / Rules / Workflows 管理、插件市场目录，以及 4 语种热切换（简中 / 繁中 / English / 日本語）。

---

## 快速构建与准备 `libagy.so`（必读）

### 环境要求

| 依赖 | 版本 |
| :--- | :--- |
| JDK | **17**（Temurin 17 已验证） |
| Android SDK | **platform 34** + **build-tools 34.0.0** |
| Gradle | 8.9（由 wrapper 提供） |
| 目标设备 | **ARM64 (`arm64-v8a`) 真机**，Android 8.0 / **API 26+** |

> 模拟器的 x86/x86_64 无法运行引擎：官方二进制仅提供 ARM64。

### 1. 获取官方 ARM64 二进制

**本仓库不包含闭源/官方的 `libagy.so`。** 开发者须自行合法获取官方 `agy-android`（ARM64）二进制，然后通过脚本校验并复制到位（目标路径已被 `.gitignore` 忽略，**严禁提交 Git**）：

```powershell
.\scripts\prepare_agy_binary.ps1 -SourcePath <path-to-agy-android>
```

脚本会校验 **ELF64 魔数 + AArch64 (`EM_AARCH64 = 0x00B7`) 头**，通过后复制到 `app/src/main/jniLibs/arm64-v8a/libagy.so` 并核对 SHA-256。也可以先设置环境变量再运行：

```powershell
$env:AGY_ANDROID_BINARY = "<path-to-agy-android>"
.\scripts\prepare_agy_binary.ps1
```

若两者都未提供，脚本会报错并提示传入 `-SourcePath` 或设置 `AGY_ANDROID_BINARY`。可用 `-VerifyOnly` 只校验已就位的 `libagy.so`。

### 2. 编译、单测与 Lint

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

- 单测：`:app:testDebugUnitTest`（报告在 `app/build/reports/tests/testDebugUnitTest/index.html`）
- 静态检查：`:app:lintDebug`
- 安装包：`:app:assembleDebug`（产物 `app/build/outputs/apk/debug/app-debug.apk`）

> 首次构建约 3–6 分钟。若 `libagy.so` 未就位，APK 仍能生成，但真机启动引擎会失败——请先完成第 1 步。

---

## 文档导航

| 文档 | 内容 |
| :--- | :--- |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | 系统架构、NDJSON 协议字段级定义 |
| [`docs/MOBILE_IA.md`](docs/MOBILE_IA.md) | 移动端信息架构（IA）与页面骨架规范 |
| [`docs/DESIGN.md`](docs/DESIGN.md) | 设计系统（色板 / 字号 / 间距 / 动效规范） |
| [`docs/DESKTOP_PARITY_CONTRACT.md`](docs/DESKTOP_PARITY_CONTRACT.md) | 桌面端 Antigravity 2.0 移植契约（M1–M3） |

---

## 合规声明与开源协议

- **严禁提取、硬编码或代理任何第三方客户端的私有 OAuth 凭证**；认证一律走官方 `agy acp --login` 的 PKCE 授权流程，个人 API Key 仅通过 Android Keystore 加密保存。
- 本仓库**源码**遵循 **GNU General Public License v3.0 (GPL-3.0)** 开源，详见 [`LICENSE`](LICENSE)。官方 `agy-android` 闭源二进制不属于本仓库，也不在本仓库的授权范围内。
