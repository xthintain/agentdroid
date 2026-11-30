# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

AgentDroid (v4.3.0, `com.agentdroid.app`) is a native Android autonomous coding/ops agent: Kotlin + Jetpack Compose/Material 3, a plugin-driven ReAct loop, an embedded Termux/proot shell, in-process file indexing, per-session SSH (client and embedded server), and Android system APIs (SDK, Accessibility, Shizuku).

`README.md` describes an older v1 design (external Termux `RUN_COMMAND` as the primary shell, 5 tools, 7-stage self-check). The code has moved on substantially — when README and source disagree, trust the source.

Language note: UI strings, plugin descriptions, and much of the prompt/skill text are Chinese; code identifiers and comments are mostly English. Match the surrounding language when editing.

## Build & Test

There is **no Gradle wrapper** checked into this repo and no `local.properties`. Use a locally installed Gradle 8.9+ (AGP 8.7.3 requirement) and point it at a configured Android SDK. The build expects:

- SDK platform `android-35`, build-tools `35.0.0`
- NDK `29.0.14206865` and CMake `3.22.1` (for `libtermux.so`)
- JDK 17 (`compileOptions`/`kotlinOptions` are Java 17)

```powershell
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
gradle :app:lintDebug
```

Run one test class or method:

```powershell
gradle :app:testDebugUnitTest --tests "com.agentdroid.app.AgentInterfaceTest"
gradle :app:testDebugUnitTest --tests "com.agentdroid.app.AgentInterfaceTest.testContextCompactionAndToolPairPreservation"
```

Debug APK lands at `app/build/outputs/apk/debug/app-debug.apk`. Release enables R8/resource shrinking and is signed with the **debug** signing config (`app/build.gradle.kts`) — change that before any real distribution.

### Test environment

All tests live in one JVM file, `app/src/test/java/com/agentdroid/app/AgentInterfaceTest.kt`, and need no device. They are not pure unit tests: `ProcessShellExecutor` shells out to real `bash --noprofile --norc -c`, so a POSIX shell must be on `PATH` (Linux/macOS, or Git Bash on Windows). Tests use OkHttp `MockWebServer` for the LLM. A few are environment-gated and silently skip or fail elsewhere:

- `testComplete7StageSelfCheckWorkflowWithRealAgentSpace` bootstraps `../termux-agent-space/bootstrap.sh` when present and asserts exactly **8** stages.
- `testEmbeddedDropbearSshdLiveConnectionAndExec` returns early unless a host-built Dropbear exists at a hard-coded `/working_dir/...` path.
- `EmbeddedTermuxExecutor` resolves a shell from `/system/bin/sh`, `/bin/bash`, ...; the embedded-executor latency test is designed for POSIX hosts.

Count-based assertions are easy to break: 8 self-check stages (built-ins only), 6 themes, the exact 10 `android_*`/`shizuku_*` tool names, and `>= 10` active tools with a required `description` parameter.

## Architecture

### Composition root (`AgentDroidApp`)

`AgentDroidApp` is a manual DI container created in `Application.onCreate` — no Hilt/Koin, no ViewModels. It wires and exposes as `StateFlow`s: `ConfigStore`, `EmbeddedTermuxExecutor`, `TermuxBootstrapManager`, `PersistentSshManager`, `SqliteSessionStore`, `PluginRegistry`, `SkillManager`, `DynamicPluginManager`, `ShizukuBridgeManager`, `AndroidDeviceBridge`, `AndroidLocalBridgeServer`, `SessionManager`, `EmbeddedSshdManager`. `MainActivity` only collects these flows and forwards callbacks into one large `AgentScreen` composable. Background work runs on `appScope` (SupervisorJob + IO) so it survives rotation/backgrounding.

### Everything-is-a-plugin microkernel

`plugin/PluginRegistry.kt` holds an ordered map of plugins. A plugin implements `ToolProviderPlugin` (`tools()` + `dispatch(call)`), `ContextHookPlugin` (`beforeSystemPrompt`), and/or an optional `selfCheckProbe`. Enabling/disabling is hot and persisted (`PluginStateStore`, backed by SharedPreferences in the app, in-memory in tests). Dispatch is a linear scan over enabled plugins whose `tools()` contains the call name.

- `BuiltInPlugins.registerDefaults` registers the 9 core plugins (`runtime.embedded_shell`, `runtime.storage_hotzone`, `workspace.native_indexer`, `runtime.pty_jni`, `system.output_guard`, `context.compaction`, `context.shell_skill`, `model.llm_compat`, `network.web_fetch`).
- `AgentDroidApp` adds `core.skill_library`, `core.plugin_factory`, `android.device_api`, `android.ui_automation`, `android.shizuku_system`, `runtime.ssh_remote`.
- `DynamicPluginManager` persists agent-created script plugins (`filesDir/custom_plugins.json`) and hot-registers them via the `create_plugin` tool; command templates substitute POSIX-quoted `{{param}}` and export `PLUGIN_ARG_*` / `PLUGIN_ARGS_JSON`.

`PluginRegistry` rewrites every tool schema: it injects/overrides a required `description` string property with `maxLength: 15`, so **every tool call must carry a ≤15-char description**. `AgentEngine` surfaces it in the UI via `ToolCall.extractDescription()`. Any new tool schema must not rely on its own `description` property.

System prompt assembly is `base prompt → each enabled ContextHookPlugin in registration order`. Note some hooks replace rather than append: `TermuxShellSkillPlugin` returns `DefaultShellSkill.buildSystemPrompt(config)` and discards the incoming prompt. `SkillLibraryPlugin` appends the `<skills>` catalog plus auto-injected playbooks.

### Agent loop and context

`AgentEngine.sendUserMessage` is the ReAct loop: compact if needed → `llmClient.chatStream` → append assistant message (with tool calls) → dispatch each tool → append the tool result → repeat until no tool calls (iteration cap is unlimited by default). The engine never owns messages; `ContextManager` does, with the system prompt pinned at index 0 and excluded from `AgentUiState.messages`.

`ContextManager` estimates tokens (~1.5 chars/token CJK, ~4 ASCII), triggers compaction at `compactionThresholdRatio` of `maxContextTokens`, and compresses older turns into one `[Compacted Context Summary]` user message. It finds a split index that never separates an `assistant(tool_calls)` message from its following `tool` results, and falls back to a deterministic local summary when the LLM is unavailable.

Self-check is aggregated from enabled plugins' `selfCheckProbe` (`PluginRegistry.runAggregatedSelfCheck`) and appended to the conversation as a tool message. `agent/SelfCheckWorkflow.kt` is a legacy standalone 7-stage implementation that is no longer referenced.

### Sessions and per-session overrides

`SessionManager` owns one `AgentEngine` + `ContextManager` + coroutine `Job` per session. Messages are persisted through engine callbacks into `SqliteSessionStore` (`onMessageAppended` per message, `onMessagesReplaced` after compaction/reset); switching sessions just swaps which engine's state is surfaced, so background sessions keep running.

Because all sessions share **one** `PluginRegistry` and tool instances, per-session state is passed with coroutine-context elements rather than constructor state:

- `SessionWorkspaceOverride(cwd)` (`shell/TermuxShellTools.kt`) — read with `currentCoroutineContext()` in tool dispatch to resolve the workspace.
- `SessionSshOverride(manager, config)` (`ssh/SshRemoteModels.kt`) — read with `coroutineContext` by `SshRemotePlugin`.

`SessionManager.getOrCreateEngine` also builds a per-session `configProvider` that swaps `termuxWorkspace` to the session's `localCwd`. Follow this pattern for any new per-session resource (a new connection manager, extra mount, etc.).

Each session has an isolation mode: `ISOLATED_SANDBOX` (default, `workspace/sessions/<id>`) or `SHARED_WORKSPACE` (the global workspace). Per-session SSH config is stored encrypted in the sessions table.

### LLM layer (`llm/LlmCompatClient.kt`)

One `LlmClient` interface, two wire protocols selected by `LlmConfig.protocol`:

- `OPENAI_COMPAT` → `POST {baseUrl}/chat/completions`, Bearer auth, SSE deltas with tool-call argument accumulation.
- `ANTHROPIC_COMPAT` → `POST {baseUrl}/messages`, `x-api-key` + `anthropic-version`, text/tool_use blocks, SSE `input_json_delta`.

The Anthropic adapter converts internal messages on the fly: system messages are hoisted into `system`, and **consecutive `TOOL` messages are merged into a single `user` message with `tool_result` blocks** (the API requires tool results in one user turn). Retries: 3 attempts with exponential backoff on HTTP 429/5xx and transient IO errors. Anthropic `max_tokens` is fixed at 4096.

### Shell and filesystem layer

`ShellExecutor` is the abstraction; the production path is `EmbeddedTermuxExecutor`:

- A pool of ≤3 **warm** persistent shells (`/system/bin/sh`, or proot bash once the Termux bootstrap is ready) that receive commands over stdin. Each command runs inside `( eval '<cmd>' )` with unique stdout/stderr sentinels so `cd`, `export`, and `exit` cannot leak into or kill the warm parent.
- Environment: `AGENT_SPACE`, `HOME`, `TMPDIR`, `PREFIX`, `PATH`, plus the loopback bridge vars; sources `$AGENT_SPACE/config/env.sh` when present. A shared scheduled-executor watchdog kills timed-out commands (exit 124) and returns a fresh worker.
- If the proot worker dies at startup, it falls back to `/system/bin/sh`.

`ProcessShellExecutor` (`bash`-based) is used for tests; `TermuxShellExecutor` + `TermuxResultService` are the legacy external-Termux `RUN_COMMAND`/PendingIntent bridge — still declared in the manifest but **not wired** into `AgentDroidApp`.

`TermuxBootstrapManager` downloads `bootstrap-<arch>.zip` (official URL + China-friendly proxies) into `filesDir/agent-space/termux-rootfs`, unpacks with zip-slip protection and `SYMLINKS.txt` handling, runs Termux's second-stage script under proot, and builds the proot command that binds `usr` to `/data/data/com.termux/files/usr` (and home/cache) — giving `pkg`/`apt` without root or the Termux app. APT mirrors (tuna/ustc/official) are switchable.

`TermuxShellTools` implements file tools natively in Kotlin (`file_find`, `code_grep`, `symbol_search`, `file_read`, `file_write`, `file_patch`) with canonical-path workspace boundary checks, fixed ignore lists, a 250-line / 24 KB read cap, and unified-diff output from writes/patches. `shell_exec` delegates to the executor.

`OutputGuard` (`shell/ShellExecutor.kt`) truncates any tool output over 32 KB to 8 KB head + 8 KB tail. Tool results are serialized as `exit_code=... duration_ms=... [stdout]... [stderr]...` (`ShellExecutionResult.toToolPayload`).

### Persistence and diagnostics

- `SqliteSessionStore`: SQLite WAL (DB v4), composite `(session_id, seq)` index, 3-session hot cache. Messages over 4 KB are moved to `session_blobs/<session>/<messageId>.txt` with a preview row to stay under Android's CursorWindow limit.
- `ConfigStore`: SharedPreferences; secrets encrypted by `CredentialCipher` (Android Keystore AES-256-GCM, `enc:v1:` prefix, transparent plaintext migration). Saved `/data/data/com.termux/...` workspace/root paths are treated as legacy and replaced with the app's `filesDir/agent-space` paths.
- Skills and dynamic plugins persist as JSON files (`skills_store.json`, `custom_plugins.json`) with atomic tmp-file writes.
- `DiagnosticLogger`: redacting JSONL ring buffer (300 events in memory, 1 MB file rotation), surfaced in the UI and exportable; redacts `sk-*`, `Bearer ...`, `x-api-key`.
- Crash handler writes `filesDir/last_crash.txt`, shown as a banner.

### Android privilege, remote, and background paths

Three parallel "paths" for out-of-process capability, each with plugins and self-check probes:

1. `AndroidDeviceBridge` — public SDK APIs (device/battery/network, clipboard, apps, intents, notifications, TTS). Exposed in-process as tools and over `AndroidLocalBridgeServer`, a loopback-only HTTP server on `127.0.0.1:<random>` requiring `X-AgentDroid-Token`; URL/token are exported to shells as `AGENTDROID_BRIDGE_URL` / `AGENTDROID_BRIDGE_TOKEN` (and written to `config/bridge.env`). Endpoints include `/health`, `/device/info`, `/device/apps`, `/clipboard`, `/notify`, `/intent`, `/tts`, `/ui/tree`, `/ui/action`, `/shizuku/*`.
2. `AgentAccessibilityService` — cross-app UI tree dump and actions (click/swipe/type/global nav).
3. `ShizukuBridgeManager` — ADB-shell (uid 2000) or root privileged commands (`pm`, `am`, `settings`, `dumpsys`, `input`, `logcat`).

Remote access in the other direction: `PersistentSshManager` keeps one multiplexed JSch session per session, auto-detects Linux vs Windows, executes via Linux `sh -s` stdin or Windows PowerShell `-EncodedCommand` (UTF-16LE Base64), and does in-memory SFTP read/write/patch/list with TOFU host-key checks. `EmbeddedSshdManager` runs the bundled Dropbear (`jniLibs/*/libdropbear.so`, plus `libsftpserver.so` and proot binaries) as an auto-restarting daemon whose login shell is `agentdroid-login-shell`, entering proot/Termux bash when the bootstrap exists. `AgentForegroundService` holds a partial wake lock + high-perf Wi-Fi lock and mirrors agent/terminal/sshd progress in a notification.

### UI

`ui/AgentScreen.kt` is a single ~4k-line Compose file (chat stream, tool cards, sessions drawer, terminal tab, plugin/skill/settings/diagnostics dialogs). `ui/ObsidianTheme.kt` defines 6 palettes (`AppThemeId`) exposed through `ObsidianColors`/`LocalAppPalette`. Markdown rendering is custom (`MarkdownContent.kt`). The prompt instructs the model to append `<!--SUGGESTIONS:["..."]-->`; `FollowUpSuggestionEngine` strips/parses it and generates contextual fallbacks.

## Invariants and Gotchas

- **`targetSdk = 28` is deliberate** (alongside `minSdk = 26`). It preserves execution of binaries from app-private storage and avoids newer exec/W^X restrictions; the embedded shell, proot, and Dropbear all depend on it. Do not bump it without redesigning binary execution.
- Prefer adding a plugin over hard-coding a new tool in `AgentEngine`/`TermuxShellTools`. A plugin automatically joins tool discovery, prompt hooks, enable/disable UI, and (if it implements `selfCheckProbe`) the self-check report.
- Adding a probe to one of the nine `BuiltInPlugins` changes the 8-stage count asserted by `testComplete7StageSelfCheckWorkflowWithRealAgentSpace` (whose name is stale); adding probes only in `AgentDroidApp` does not.
- Canonical tool names: `shell_exec`, `file_find`, `code_grep`, `symbol_search`, `file_read`, `file_write`, `file_patch`, `ssh_*`, `android_*`, `shizuku_*`, `web_fetch`, `lookup_skill`, `create_skill`, `create_plugin`. Some built-in skill prose still says `list_dir`/`search_files` (legacy names that no longer exist) — fix those strings rather than adding aliases.
- Keep workspace/path guards on every new file tool: resolve with `canonicalFile` and verify the target stays under the active workspace (see `TermuxShellTools.resolveWorkspaceFile`).
- Don't touch the checked-in native binaries in `app/src/main/jniLibs` casually; `libproot*.so`, `libdropbear.so`, and `libsftpserver.so` are required by bootstrap/SSHD and are looked up in `applicationInfo.nativeLibraryDir`. `libtermux.so` is built from `src/main/cpp/termux.c` by CMake.
- ProGuard keep rules exist for JNI, Shizuku, JSch reflection, and kotlinx.serialization; new serialized model classes belong under `com.agentdroid.app.model` or `diag` (or add keep rules) to survive release minification.
- `.collab/sync.json` is an external sync tool's file-hash manifest (slug `agent-droid`, protocol 2). It is not used by Gradle; leave it alone when refactoring.
