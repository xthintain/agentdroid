# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

AgentDroid (v4.7.3, `com.agentdroid.app`) is a native Android autonomous coding/ops agent: Kotlin + Jetpack Compose/Material 3, a plugin-driven ReAct loop, an embedded Termux/proot shell, in-process file indexing, per-session SSH (client and embedded server), and Android system APIs (SDK, Accessibility, Shizuku).

`README.md` is a high-level overview kept roughly in sync with the code; when README and source disagree, trust the source.

Language note: UI strings, plugin descriptions, and much of the prompt/skill text are Chinese; code identifiers and comments are mostly English. Match the surrounding language when editing.

## Build & Test

Single module `:app`, built with AGP 8.7.3 and Kotlin 2.0.21 (Compose compiler + kotlinx.serialization plugins). The repo ships the **Gradle 9.6.0 wrapper** — use `./gradlew` (or `gradlew.bat` in cmd). No `local.properties` is committed; point the build at a configured Android SDK via `ANDROID_HOME`/`ANDROID_SDK_ROOT` or a local `local.properties`. The build expects:

- SDK platform `android-35`, build-tools `35.0.0`
- NDK `29.0.14206865` and CMake `3.22.1` (for `libtermux.so`)
- JDK 17 (`compileOptions`/`kotlinOptions` are Java 17)
- ABIs `arm64-v8a`, `armeabi-v7a`, `x86_64`

```powershell
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

Run one test class or method:

```powershell
./gradlew :app:testDebugUnitTest --tests "com.agentdroid.app.AgentInterfaceTest"
./gradlew :app:testDebugUnitTest --tests "com.agentdroid.app.AgentInterfaceTest.testContextCompactionAndToolPairPreservation"
```

Debug APK lands at `app/build/outputs/apk/debug/app-debug.apk`. Release enables R8/resource shrinking and is signed with the **debug** signing config (`app/build.gradle.kts`) — change that before any real distribution. `.gitattributes` pins `gradlew` and `*.sh` to LF (`*.bat` to CRLF) so `./gradlew` stays runnable in Git Bash on Windows regardless of `core.autocrlf`.

Note the build config: `lint { checkReleaseBuilds = false; abortOnError = false }` (lint reports but never fails the build) and `testOptions.unitTests.isReturnDefaultValues = true` (JVM tests may instantiate classes that touch `android.*` without Robolectric; stubs return defaults rather than throwing).

### Test environment

All tests live in one JVM file, `app/src/test/java/com/agentdroid/app/AgentInterfaceTest.kt`, and need no device. They are not pure unit tests: `ProcessShellExecutor` shells out to real `bash --noprofile --norc -c`, so a POSIX shell must be on `PATH` (Linux/macOS, or Git Bash on Windows). Tests use OkHttp `MockWebServer` for the LLM. A few are environment-gated and silently skip or fail elsewhere:

- `testComplete7StageSelfCheckWorkflowWithRealAgentSpace` bootstraps `../termux-agent-space/bootstrap.sh` when present and asserts exactly **8** stages and 0 failures (WARN allowed); only when the bootstrap script exists does it also require 8/8 PASS.
- `testEmbeddedDropbearSshdLiveConnectionAndExec` returns early unless `AGENTDROID_DROPBEAR_HOST_DIR` points to a directory with host-built `dropbear-host-test` / `sftp-server-host-test`.
- `EmbeddedTermuxExecutor` resolves a shell from `/system/bin/sh`, `/bin/bash`, ...; the embedded-executor latency test is designed for POSIX hosts.

Count-based assertions are easy to break: 8 self-check stages (built-ins only), 9 default plugins / 8 default active tools (an optional configured SSH plugin adds 5 tools), 6 themes, the exact 10 `android_*`/`shizuku_*` tool names, and `>= 10` active tools with a required `description` parameter.

## Architecture

### Composition root (`AgentDroidApp`)

`AgentDroidApp` is a manual DI container created in `Application.onCreate` — no Hilt/Koin, no ViewModels. It wires and exposes as `StateFlow`s: `ConfigStore`, `EmbeddedTermuxExecutor`, `TermuxBootstrapManager`, `PersistentSshManager`, `SqliteSessionStore`, `PluginRegistry`, `SkillManager`, `DynamicPluginManager`, `ShizukuBridgeManager`, `AndroidDeviceBridge`, `AndroidLocalBridgeServer`, `SessionManager`, `EmbeddedSshdManager`. `MainActivity` only collects these flows and forwards callbacks into one large `AgentScreen` composable. Background work runs on `appScope` (SupervisorJob + IO) so it survives rotation/backgrounding.

`onCreate` also has side effects worth knowing about: installs the crash handler (`filesDir/last_crash.txt`), initializes `DiagnosticLogger`, writes the login-shell wrapper, prewarms the shell workers, starts the loopback bridge and writes `config/bridge.env`, loads custom plugins, auto-starts SSHD when `sshdConfig.enabled && autoStart`, and starts `AgentForegroundService` when background keep-alive is enabled (default true, persisted in `agentdroid_bg_prefs`). `onAppBackgrounded`/`onAppForegrounded` drive `SessionManager.syncOnForegroundResume()` and re-sync the foreground notification.

### Everything-is-a-plugin microkernel

`plugin/PluginRegistry.kt` holds an ordered map of plugins. A plugin implements `ToolProviderPlugin` (`tools()` + `dispatch(call)`), `ContextHookPlugin` (`beforeSystemPrompt`), and/or an optional `selfCheckProbe`; optional `onEnable()`/`onDisable()` hooks fire on toggle. Enabling/disabling is hot and persisted (`PluginStateStore`, backed by SharedPreferences in the app, in-memory in tests); plugins with `isCore = true` always start enabled and `setEnabled(id, false)` refuses them. Dispatch is a linear scan over enabled plugins in registration order whose `tools()` contains the call name (first match wins).

- `BuiltInPlugins.registerDefaults` registers the 9 core plugins (`runtime.embedded_shell`, `runtime.storage_hotzone`, `workspace.native_indexer`, `runtime.pty_jni`, `system.output_guard`, `context.compaction`, `context.shell_skill`, `model.llm_compat`, `network.web_fetch`).
- `AgentDroidApp` adds `core.skill_library`, `core.plugin_factory`, `android.device_api`, `android.ui_automation`, `android.shizuku_system`, `runtime.ssh_remote`.
- `DynamicPluginManager` persists agent-created script plugins (`filesDir/custom_plugins.json`) and hot-registers them via the `create_plugin` tool; command templates substitute POSIX-quoted `{{param}}` and export `PLUGIN_ARG_*` / `PLUGIN_ARGS_JSON`.

`PluginRegistry` rewrites every tool schema: it injects/overrides a required `description` string property with `maxLength: 15`, so **every tool call must carry a ≤15-char description**. `AgentEngine` surfaces it in the UI via `ToolCall.extractDescription()`. Any new tool schema must not rely on its own `description` property.

System prompt assembly is `base prompt → each enabled ContextHookPlugin in registration order`. Note some hooks replace rather than append: `TermuxShellSkillPlugin` returns `DefaultShellSkill.buildSystemPrompt(config)` and discards the incoming prompt. `SkillLibraryPlugin` appends the `<skills>` catalog plus auto-injected playbooks.

### Agent loop and context

`AgentEngine.sendUserMessage` is the ReAct loop: compact if needed → `llmClient.chatStream` → append assistant message (with tool calls) → dispatch each tool → append the tool result → repeat until no tool calls (iteration cap is unlimited by default). The engine never owns messages; `ContextManager` does, with the system prompt pinned at index 0 and excluded from `AgentUiState.messages`. A monotonic `runGeneration: AtomicLong` fences every post-await checkpoint and `emitState` call so `forceCancelImmediate()` unlocks `isRunning` immediately without a stale in-flight stream, tool call, or auto-compaction re-locking the UI. `shell_exec`, `ssh_exec`, and `shizuku_exec` also accept an optional hidden `estimated_duration_sec` parameter used by `ExecutionHealthEvaluator` (`model/AgentModels.kt`) to detect hangs without displaying the raw estimate.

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

- Dual-pool hybrid router (`ShellFastPathRouter`, ≤3 **warm** persistent workers per pool): `NATIVE_FAST` (`/system/bin/sh`, zero-ptrace) for pure POSIX/Toybox commands and `PROOT_TERMUX` (Seccomp-BPF proot Termux bash) for Termux packages, `$PREFIX` paths, heredocs, or `[[`. Commands receive unique stdout/stderr sentinels over stdin.
- Safe single-line commands without shell-state mutators (`export`, `exit`, `set`, variable assignments, etc. — checked by `canRunZeroFork`) run in `{ eval ...; }` to skip an extra `fork()`/`PTRACE_EVENT_CLONE`; mutating commands fall back to subshell `( eval ... )` so state cannot leak into the warm parent.
- Single-command invocations (never compound commands) returning exit 127 on `NATIVE_FAST` auto-promote to `PROOT_TERMUX` and cache the binary in `learnedProotCommands`. If a proot worker dies at startup, it falls back to `/system/bin/sh`.
- Environment: `AGENT_SPACE`, `HOME`, `TMPDIR`, `PREFIX`, `PATH`, plus the loopback bridge vars; sources `$AGENT_SPACE/config/env.sh` when present. A shared scheduled-executor watchdog kills timed-out commands (exit 124), and `Job.invokeOnCompletion` tears down only the cancelled run's active worker.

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

Remote access in the other direction: `PersistentSshManager` keeps one multiplexed JSch session per session, auto-detects Linux vs Windows, executes via Linux `sh -s` stdin or Windows PowerShell `-EncodedCommand` (UTF-16LE Base64), and does in-memory SFTP read/write/patch/list with TOFU host-key checks. `EmbeddedSshdManager` runs the bundled Dropbear (`jniLibs/*/libdropbear.so`, plus `libsftpserver.so` and proot binaries) as an auto-restarting daemon whose login shell is `agentdroid-login-shell`, entering proot/Termux bash when the bootstrap exists. There is no fixed SSHD default password: `ConfigStore` lazily generates a 20-char `SecureRandom` secret (`SshdCredentials`) encrypted via `CredentialCipher`, rotates legacy `"agentdroid"` defaults on upgrade, and `EmbeddedSshdManager.start()` fails closed when `password` is blank (even with `authorized_keys` configured). `AgentForegroundService` holds a partial wake lock + high-perf Wi-Fi lock and mirrors agent/terminal/sshd progress in a notification.

### UI

`ui/AgentScreen.kt` (~4k lines) holds the main Compose UI (chat stream, tool cards, sessions drawer, terminal tab, plugin/skill/diagnostics dialogs), while `ui/SettingsSheet.kt` (~1k lines) implements `ProSettingsDialog` and `ui/ChatTimelineTheme.kt` (~650 lines) provides the switchable compact timeline chat layout (`ChatLayoutTheme.TIMELINE_COMPACT` via `ChatTimelineCompiler`, alongside default `VERBOSE`). `ui/ObsidianTheme.kt` defines 6 palettes (`AppThemeId`) exposed through `ObsidianColors`/`LocalAppPalette`. Markdown rendering is custom (`MarkdownContent.kt`). The prompt instructs the model to append `<!--SUGGESTIONS:["..."]-->`; `FollowUpSuggestionEngine` strips/parses it and generates contextual fallbacks.

## Invariants and Gotchas

- **`targetSdk = 28` and `packaging.jniLibs.useLegacyPackaging = true` are deliberate** (alongside `minSdk = 26`). Together they keep `.so` executables extracted in `nativeLibraryDir` and preserve execution of binaries from app-private storage without newer exec/W^X restrictions; the embedded shell, proot, and Dropbear all depend on them. Do not change either without redesigning binary execution.
- **Never use `CONFLICT_REPLACE` / `INSERT OR REPLACE` on `sessions` in `SqliteSessionStore`**: `PRAGMA foreign_keys = ON` with `ON DELETE CASCADE` on `messages` and `terminal_entries` causes `INSERT OR REPLACE` to delete the parent row first and silently wipe persisted session history. Keep `upsertSession` as `update()`-then-`insertOrThrow()` (guarded by `testSqliteUpsertNeverUsesConflictReplaceCascadeWipe`).
- Prefer adding a plugin over hard-coding a new tool in `AgentEngine`/`TermuxShellTools`. A plugin automatically joins tool discovery, prompt hooks, enable/disable UI, and (if it implements `selfCheckProbe`) the self-check report.
- Adding a probe to one of the nine `BuiltInPlugins` changes the 8-stage count asserted by `testComplete7StageSelfCheckWorkflowWithRealAgentSpace` (whose name is stale); adding probes only in `AgentDroidApp` does not.
- Canonical tool names: `shell_exec`, `file_find`, `code_grep`, `symbol_search`, `file_read`, `file_write`, `file_patch`, `ssh_*`, `android_*`, `shizuku_*`, `web_fetch`, `lookup_skill`, `create_skill`, `create_plugin`. Some built-in skill prose still says `list_dir`/`search_files` (legacy names that no longer exist) — fix those strings rather than adding aliases.
- Keep workspace/path guards on every new file tool: resolve with `canonicalFile` and verify the target stays under the active workspace (see `TermuxShellTools.resolveWorkspaceFile`).
- Don't touch the checked-in native binaries in `app/src/main/jniLibs` casually; `libproot*.so`, `libdropbear.so`, and `libsftpserver.so` are required by bootstrap/SSHD and are looked up in `applicationInfo.nativeLibraryDir`. `libtermux.so` is built from `src/main/cpp/termux.c` by CMake.
- ProGuard keep rules exist for JNI, Shizuku, JSch reflection, and kotlinx.serialization; new serialized model classes belong under `com.agentdroid.app.model` or `diag` (or add keep rules) to survive release minification.
- `.collab/sync.json` is an external sync tool's file-hash manifest (slug `agent-droid`, protocol 2). It is not used by Gradle; leave it alone when refactoring.
- Manifest surface (`AndroidManifest.xml`): `allowBackup="false"`, `usesCleartextTraffic="true"` (needed for local HTTP bridge/LLM endpoints), `QUERY_ALL_PACKAGES`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `POST_NOTIFICATIONS`; `AgentAccessibilityService` is `exported="true"` but guarded by `BIND_ACCESSIBILITY_SERVICE`; `ShizukuProvider` uses authority `${applicationId}.shizuku` with `INTERACT_ACROSS_USERS_FULL`; legacy `TermuxResultService` requires `com.termux.permission.RUN_COMMAND`. Keep these intentional when editing the manifest.
