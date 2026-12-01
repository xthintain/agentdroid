# AgentDroid

面向 Android 的原生自主 Agent 应用（Kotlin + Jetpack Compose + Material 3）。它在设备本地运行 LLM ReAct 循环，内置可用的 Termux/proot Shell、进程内文件索引、多会话隔离、SSH 客户端与内嵌 SSHD，以及 Android SDK / 无障碍 / Shizuku 三类系统能力桥接。

> **English:** AgentDroid is a native Android autonomous agent (Kotlin, Jetpack Compose, Material 3). It runs an on-device ReAct loop with an embedded Termux/proot shell, in-process file tools, isolated multi-session storage, per-session SSH, an embedded Dropbear SSHD, and Android SDK / Accessibility / Shizuku bridges. `targetSdk 28` is deliberate — it preserves execution of binaries from app-private storage. The release APK is signed with the Android debug keystore and is intended for sideloading only.

当前版本：`versionName 4.7.3`（`versionCode 37`），包名 `com.agentdroid.app`。

## 核心能力

- **插件微内核**：工具、系统提示词钩子、自检探针全部以插件形式注册；支持运行时启停与 Agent 自创建的脚本插件热注册。
- **内嵌 Termux / proot Shell**：一键下载官方 Termux bootstrap 到应用私有目录，经内置 `libproot.so` 挂载运行，无需 Root 或外部 Termux 即可使用 `pkg` / `apt` / bash。热池常驻 Shell、超时看门狗与 32 KB 头尾截断。
- **多会话隔离**：每个会话独立上下文、工作目录（共享工作区或独立沙盒）、SSH 配置与运行任务；SQLite WAL 持久化，超 4 KB 消息自动外置为 blob。
- **LLM 双协议兼容**：OpenAI 兼容 `/chat/completions` 与 Anthropic 兼容 `/messages`，支持 SSE 流式输出、工具调用与指数退避重试。
- **上下文压缩**：中英混合 Token 估算，阈值触发或手动压缩；严格保证 `assistant(tool_calls)` 与 `tool` 结果成对，LLM 摘要失败时回退到本地确定性摘要。
- **SSH 双向能力**：
  - 客户端：每会话一条复用的 JSch 长连接，自动识别 Linux / Windows，内存级 SFTP 读写与 TOFU 主机指纹校验。
  - 服务端：内嵌 Dropbear SSHD + SFTP，登录 Shell 自动进入 proot/Termux 环境。
- **Android 三类能力路径**：
  1. 公开 SDK（设备/电池/网络、剪贴板、应用列表、Intent、通知、TTS）与仅监听 `127.0.0.1` 的本地 HTTP 桥；
  2. 无障碍服务跨应用读取控件树并执行点击/滑动/输入；
  3. Shizuku（ADB uid 2000 或 Root uid 0）执行 `pm` / `am` / `settings` / `dumpsys` / `input` / `logcat`。
- **原生文件工具**：`file_find`、`code_grep`、`symbol_search`、`file_read`、`file_write`、`file_patch`，进程内实现，带工作区边界校验与 Unified Diff。
- **技能库与动态插件**：内置工具指导/工程工作流技能，支持 `lookup_skill`、`create_skill`、`create_plugin` 由 Agent 自行扩展。
- **可观测性**：脱敏 JSONL 诊断日志、崩溃横幅、一键复制/分享诊断包；6 套主题、Markdown 渲染与后续建议。

## 架构速览

| 层 | 主要位置 | 职责 |
| --- | --- | --- |
| 组合根 | `AgentDroidApp.kt` | 手动装配所有单例与 `StateFlow`，`appScope` 承载后台任务 |
| Agent 循环 | `agent/AgentEngine.kt` | ReAct 循环、工具分发、流式状态、自检聚合 |
| 插件内核 | `plugin/` | `PluginRegistry`、内置插件、技能库、Android/SSH 插件、动态插件 |
| Shell | `shell/` | `EmbeddedTermuxExecutor`、bootstrap/proot、原生文件工具、输出守卫 |
| LLM | `llm/LlmCompatClient.kt` | OpenAI / Anthropic 协议适配与 SSE 组装 |
| 上下文 | `context/ContextManager.kt` | Token 估算、压缩、工具对保护 |
| 会话 | `session/` | 多会话引擎、SQLite WAL、消息 blob |
| 远程/系统 | `ssh/`、`androidapi/` | SSH 客户端、Dropbear SSHD、SDK 桥、无障碍、Shizuku |
| UI | `ui/` | Compose 聊天/终端/会话/插件/技能/设置界面与主题 |

更细的设计约束与开发约定见 [CLAUDE.md](CLAUDE.md)。

## 构建

仓库已包含 **Gradle Wrapper 9.6.0**（AGP 8.7.3），直接用 `./gradlew` 构建即可：

- JDK 17
- Android SDK Platform `android-35`
- Build-Tools `35.0.0`
- NDK `29.0.14206865`
- CMake `3.22.1`

在仓库根目录创建 `local.properties`（不要提交）：

```properties
sdk.dir=/path/to/Android/Sdk
```

构建与测试：

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
./gradlew :app:testDebugUnitTest
```

产物：

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

单元测试运行在 JVM 上，但会通过 `ProcessShellExecutor` 调用真实 `bash`，因此需要 POSIX Shell（Linux/macOS，或 Windows 上的 Git Bash）。部分 E2E 用例需要通过 `AGENTDROID_DROPBEAR_HOST_DIR` 指向包含 `dropbear-host-test` / `sftp-server-host-test` 的目录才会执行。

## 安装

1. 从 Releases 下载 `AgentDroid-v4.7.3.apk`。
2. 在系统设置中允许来源安装未知应用。
3. 直接安装并打开；内嵌 Shell 不依赖外部 Termux。
4. 可选：安装并启动 Shizuku 以启用高权限命令；在系统「无障碍」中开启「AgentDroid UI Automation」以启用跨应用界面自动化。

运行要求：Android 8.0+（`minSdk 26`），支持 `arm64-v8a`、`armeabi-v7a`、`x86_64`。

## 安全说明

本项目是一个能力很强的双用途工具，请只安装你信任的构建：

- 可执行任意 Shell / proot 命令，并可启动 SSH 服务端。
- **内嵌 SSHD 首次启动会生成随机登录密码，并以 Android Keystore 加密保存在本机；可在设置中查看或重新生成。它仍会在局域网监听——不需要时请关闭 SSHD，并确认密码未被泄露。旧版本遗留的固定密码会在升级后自动轮换。**
- 可选启用 Shizuku 高权限（ADB uid 2000 / Root uid 0）命令与无障碍跨应用自动化。
- Manifest 申请 `QUERY_ALL_PACKAGES`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，并允许明文流量（`usesCleartextTraffic="true"`）。
- `targetSdk 28` 是为从应用私有目录执行二进制而刻意保留的；这会带来兼容性告警，并且**当前构建无法直接上架 Google Play**。

## 版本与签名

Release APK 使用 **Android debug keystore** 签名（`app/build.gradle.kts` 中 `signingConfig = signingConfigs.getByName("debug")`），仅适合侧载与测试，不适合商店发布或需要可信升级链的场景。正式分发前请替换为自有 release key。

## 许可证

本项目**原创代码与文档**采用 [PolyForm Noncommercial License 1.0.0](LICENSE)（SPDX: `PolyForm-Noncommercial-1.0.0`）。该许可证允许非商业用途，包括个人学习、研究、实验、业余项目，以及慈善、教育、公共研究、公共安全/卫生、环保和政府机构使用；**商业使用需另行取得授权**。它不是 OSI 认可的开源许可证，属于 source-available（源码可见）许可。

许可证仅覆盖为本项目编写的代码与文档，**不覆盖**下列第三方组件。完整清单、版权声明、许可证全文与源码获取方式见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 与 [LICENSES/](LICENSES/)：

- `libproot.so` / `libproot_loader.so` — proot，**GPL-2.0-or-later**；内含 talloc 2.4.2（LGPL-3.0-or-later）。proot 以独立进程方式调用，与本项目原创代码属于聚合分发；其 GPL 权利（包括商业使用、修改与再分发）不受本项目非商业条款限制。**再分发含 proot 的 APK 时，你必须自行满足 GPL-2.0 的完整对应源码与构建信息义务。**
- `app/src/main/cpp/termux.c` — 与上游 Termux `terminal-emulator` 逐字节一致。Termux 在 `LICENSE.md` 中将 `terminal-emulator` 库列为 Apache-2.0 例外；本仓库据此按 Apache-2.0 分发该文件。若该文件在特定情形下被认定为 GPLv3-only，则以 GPLv3 为准，本项目许可证不限制相应权利。
- `libdropbear.so` — Dropbear，MIT；`libsftpserver.so` — OpenSSH sftp-server，SSH-OpenSSH。
- JSch — BSD-3-Clause；Shizuku API — MIT；OkHttp/Okio、AndroidX、Jetpack Compose、Kotlin、kotlinx — Apache-2.0。

> 上表是对第三方许可证的摘要，不构成法律意见。商业使用、再分发或嵌入其他产品前，请阅读 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) 中的完整义务说明。
