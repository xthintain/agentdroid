package com.agentdroid.app

import com.agentdroid.app.agent.AgentEngine
import com.agentdroid.app.context.ContextManager
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.plugin.BuiltInPlugins
import com.agentdroid.app.plugin.PluginRegistry
import com.agentdroid.app.plugin.SshRemotePlugin
import com.agentdroid.app.androidapi.AndroidLocalBridgeServer
import com.agentdroid.app.androidapi.ShizukuBridgeManager
import com.agentdroid.app.plugin.WebFetchPlugin
import com.agentdroid.app.ui.AppThemeId
import com.agentdroid.app.ui.ObsidianColors
import com.agentdroid.app.ui.ChatLayoutTheme
import com.agentdroid.app.ui.ChatRawPhase
import com.agentdroid.app.ui.ChatTimelineCompiler
import com.agentdroid.app.ui.ThemeToneGroup
import com.agentdroid.app.ui.TimelineFeedItem
import com.agentdroid.app.plugin.builtin.AndroidDevicePlugin
import com.agentdroid.app.plugin.builtin.ShizukuSystemPlugin
import com.agentdroid.app.plugin.builtin.UiAutomationPlugin
import com.agentdroid.app.shell.SessionWorkspaceOverride
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import com.agentdroid.app.ssh.PersistentSshManager
import com.agentdroid.app.ssh.RemoteCommandEncoder
import com.agentdroid.app.session.InMemorySessionStore
import com.agentdroid.app.session.MessageBlobStorage
import com.agentdroid.app.session.SessionIsolationMode
import com.agentdroid.app.session.SessionManager
import com.agentdroid.app.session.TargetMode
import com.agentdroid.app.ssh.EmbeddedSshdManager
import com.agentdroid.app.ssh.SshConfig
import com.agentdroid.app.ssh.SshdCredentials
import com.agentdroid.app.ssh.SshdServerConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.util.Base64
import com.agentdroid.app.llm.LlmCompatClient
import com.agentdroid.app.model.AgentMessage
import com.agentdroid.app.model.CheckStatus
import com.agentdroid.app.model.LlmConfig
import com.agentdroid.app.model.LlmProtocol
import com.agentdroid.app.model.Role
import com.agentdroid.app.model.ExecutionHealthEvaluator
import com.agentdroid.app.model.ToolCall
import com.agentdroid.app.model.ToolExecutionHealth
import com.agentdroid.app.shell.OutputGuard
import com.agentdroid.app.shell.ProcessShellExecutor
import com.agentdroid.app.shell.ExecutionLane
import com.agentdroid.app.shell.ShellFastPathRouter
import com.agentdroid.app.shell.TermuxShellTools
import com.agentdroid.app.skill.DefaultShellSkill
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentInterfaceTest {

    @Test
    fun testDefaultShellSkillAndSystemPrompt() {
        val cfg = LlmConfig(termuxWorkspace = "/data/data/com.termux/files/home/agent-space/workspace")
        val prompt = DefaultShellSkill.buildSystemPrompt(cfg)
        assertTrue(prompt.contains("termux-shell-skill"))
        assertTrue(prompt.contains("/sdcard"))
        assertTrue(prompt.contains("ag-find"))
        assertTrue(prompt.contains("ag-symbols"))
        assertTrue(prompt.contains("pnpm"))
        assertTrue(prompt.contains(cfg.termuxWorkspace))
    }

    @Test
    fun testLlmCompatOpenAiAndAnthropicProtocols() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val client = LlmCompatClient()
            val dummyTools = TermuxShellTools(
                executor = ProcessShellExecutor("/tmp", "/tmp"),
                agentSpaceRootProvider = { "/tmp" },
                workspaceProvider = { "/tmp" }
            ).definitions

            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "id": "chatcmpl-1",
                      "choices": [{
                        "index": 0,
                        "finish_reason": "tool_calls",
                        "message": {
                          "role": "assistant",
                          "content": null,
                          "tool_calls": [{
                            "id": "call_001",
                            "type": "function",
                            "function": {
                              "name": "shell_exec",
                              "arguments": "{\"command\":\"echo ok\"}"
                            }
                          }]
                        }
                      }],
                      "usage": {"prompt_tokens": 120, "completion_tokens": 25, "total_tokens": 145}
                    }
                    """.trimIndent()
                )
            )
            val openaiCfg = LlmConfig(
                protocol = LlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-test",
                model = "gpt-4o-mini"
            )
            val openaiResp = client.chat(
                messages = listOf(AgentMessage(role = Role.USER, content = "ping")),
                tools = dummyTools,
                config = openaiCfg
            )
            val openaiReq = server.takeRequest()
            assertEquals("/v1/chat/completions", openaiReq.path)
            assertEquals("Bearer sk-test", openaiReq.getHeader("Authorization"))
            assertTrue(openaiReq.body.readUtf8().contains("\"tools\""))
            assertEquals(1, openaiResp.toolCalls.size)
            assertEquals("shell_exec", openaiResp.toolCalls[0].name)
            assertEquals(145, openaiResp.usage.totalTokens)

            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "id": "msg_1",
                      "type": "message",
                      "role": "assistant",
                      "stop_reason": "tool_use",
                      "content": [
                        {"type": "text", "text": "Checking files."},
                        {"type": "tool_use", "id": "toolu_01", "name": "file_find", "input": {"pattern": "main"}}
                      ],
                      "usage": {"input_tokens": 90, "output_tokens": 30}
                    }
                    """.trimIndent()
                )
            )
            val anthCfg = LlmConfig(
                protocol = LlmProtocol.ANTHROPIC_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-ant-test",
                model = "claude-3-5-sonnet"
            )
            val anthResp = client.chat(
                messages = listOf(
                    AgentMessage(role = Role.SYSTEM, content = "sys"),
                    AgentMessage(role = Role.USER, content = "find main")
                ),
                tools = dummyTools,
                config = anthCfg
            )
            val anthReq = server.takeRequest()
            assertEquals("/v1/messages", anthReq.path)
            assertEquals("sk-ant-test", anthReq.getHeader("x-api-key"))
            assertEquals("2023-06-01", anthReq.getHeader("anthropic-version"))
            assertEquals("Checking files.", anthResp.content)
            assertEquals(1, anthResp.toolCalls.size)
            assertEquals("file_find", anthResp.toolCalls[0].name)
            assertEquals(120, anthResp.usage.totalTokens)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testFullReActAgentLoopWithRealShellAndTermuxAgentSpace() = runTest {
        val tempRoot = Files.createTempDirectory("agentdroid_e2e_").toFile()
        val agentSpaceDir = File(tempRoot, "agent-space")
        val workspaceDir = File(agentSpaceDir, "workspace")
        workspaceDir.mkdirs()

        File(workspaceDir, "hello.txt").writeText("AGENT_DROID_REAL_SHELL_VERIFIED\nline2\nline3\n")

        val executor = ProcessShellExecutor(
            agentSpaceRoot = agentSpaceDir.absolutePath,
            defaultWorkDir = workspaceDir.absolutePath
        )
        val tools = TermuxShellTools(
            executor = executor,
            agentSpaceRootProvider = { agentSpaceDir.absolutePath },
            workspaceProvider = { workspaceDir.absolutePath }
        )

        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "choices": [{
                        "finish_reason": "tool_calls",
                        "message": {
                          "role": "assistant",
                          "content": "Let me read hello.txt via shell_exec.",
                          "tool_calls": [{
                            "id": "tc_1",
                            "type": "function",
                            "function": {
                              "name": "shell_exec",
                              "arguments": "{\"command\":\"cat hello.txt && echo EXIT_OK\"}"
                            }
                          }]
                        }
                      }]
                    }
                    """.trimIndent()
                )
            )
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "choices": [{
                        "finish_reason": "stop",
                        "message": {
                          "role": "assistant",
                          "content": "Verified: hello.txt contains AGENT_DROID_REAL_SHELL_VERIFIED."
                        }
                      }]
                    }
                    """.trimIndent()
                )
            )

            val cfg = LlmConfig(
                protocol = LlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-key",
                model = "test-model",
                termuxWorkspace = workspaceDir.absolutePath,
                agentSpaceRoot = agentSpaceDir.absolutePath
            )

            val engine = AgentEngine(
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = executor,
                contextManager = ContextManager(),
                configProvider = { cfg }
            )

            engine.sendUserMessage("Check hello.txt in workspace")
            val state = engine.state.value
            assertFalse(state.isRunning)
            assertEquals(null, state.lastError)

            val toolMsg = state.messages.last { it.role == Role.TOOL }
            assertEquals("Unexpected exitCode: ${toolMsg.content}", 0, toolMsg.metaExitCode)
            assertTrue(toolMsg.content.contains("AGENT_DROID_REAL_SHELL_VERIFIED"))
            assertTrue(toolMsg.content.contains("EXIT_OK"))

            val finalMsg = state.messages.last()
            assertEquals(Role.ASSISTANT, finalMsg.role)
            assertTrue(finalMsg.content.contains("AGENT_DROID_REAL_SHELL_VERIFIED"))

            server.takeRequest()
            val req2Body = server.takeRequest().body.readUtf8()
            assertTrue(req2Body.contains("AGENT_DROID_REAL_SHELL_VERIFIED"))
            assertTrue(req2Body.contains("termux-shell-skill"))
        } finally {
            server.shutdown()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun testComplete7StageSelfCheckWorkflowWithRealAgentSpace() = runTest {
        // Bootstrap our REAL termux-agent-space inside an executable project-local temp dir
        val projectRoot = File(System.getProperty("user.dir")!!).parentFile
        val bootstrapScript = File(projectRoot.parentFile, "termux-agent-space/bootstrap.sh")
        val tempRoot = Files.createTempDirectory(projectRoot.parentFile.toPath(), "agentdroid_selfcheck_").toFile()

        val server = MockWebServer()
        server.start()
        try {
            if (bootstrapScript.exists()) {
                val proc = ProcessBuilder("bash", bootstrapScript.absolutePath, "--sandbox-root", tempRoot.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                assertEquals("bootstrap.sh failed: $out", 0, proc.waitFor())
            } else {
                File(tempRoot, "agent-space/workspace").mkdirs()
            }

            val agentSpaceDir = File(tempRoot, "agent-space")
            val workspaceDir = File(agentSpaceDir, "workspace")

            // Enqueue Stage 7 live LLM Compat health check response
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "choices": [{
                        "finish_reason": "stop",
                        "message": {"role": "assistant", "content": "PONG"}
                      }],
                      "usage": {"prompt_tokens": 12, "completion_tokens": 2, "total_tokens": 14}
                    }
                    """.trimIndent()
                )
            )

            val cfg = LlmConfig(
                protocol = LlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-selfcheck",
                model = "gpt-4o-mini",
                termuxWorkspace = workspaceDir.absolutePath,
                agentSpaceRoot = agentSpaceDir.absolutePath
            )

            val executor = ProcessShellExecutor(agentSpaceDir.absolutePath, workspaceDir.absolutePath)
            val tools = TermuxShellTools(executor, { agentSpaceDir.absolutePath }, { workspaceDir.absolutePath })
            val engine = AgentEngine(
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = executor,
                contextManager = ContextManager(),
                configProvider = { cfg }
            )

            val report = engine.runFullSelfCheck()
            val formatted = report.toFormattedText()
            println(formatted)

            assertEquals("Expected 8 self-check stages:\n$formatted", 8, report.stages.size)
            assertEquals("Expected 0 failures:\n$formatted", 0, report.failCount)
            assertTrue("Expected allHealthy=true:\n$formatted", report.allHealthy)
            if (bootstrapScript.exists()) {
                assertEquals("Expected 8/8 PASS with real termux-agent-space:\n$formatted", 8, report.passedCount)
            }
            for (stage in report.stages) {
                assertTrue("Stage ${stage.id} failed: ${stage.detail}", stage.status != CheckStatus.FAIL)
            }
            val lastMsg = engine.state.value.messages.last()
            assertEquals(Role.TOOL, lastMsg.role)
            assertEquals(0, lastMsg.metaExitCode)
            assertTrue(lastMsg.content.contains("Self-Check Summary:"))
        } finally {
            server.shutdown()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun testContextCompactionAndToolPairPreservation() = runTest {
        val cm = ContextManager(keepRecentMessages = 4)
        val cfg = LlmConfig(
            maxContextTokens = 2048,
            compactionThresholdRatio = 0.50f,
            baseUrl = ""
        )
        cm.reset("System Prompt: Default Shell Skill")

        for (i in 1..5) {
            cm.append(AgentMessage(role = Role.USER, content = "Task $i: " + "inspect logs ".repeat(40)))
            val tc = ToolCall("call_$i", "shell_exec", """{"command":"echo step_$i"}""")
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Running step $i", toolCalls = listOf(tc)))
            cm.append(AgentMessage(role = Role.TOOL, content = "exit_code=0\n" + "output_$i ".repeat(40), toolCallId = "call_$i", toolName = "shell_exec"))
            cm.append(AgentMessage(role = Role.ASSISTANT, content = "Completed step $i successfully."))
        }

        val beforeTokens = cm.stats(cfg).estimatedTokens
        assertTrue(cm.needsCompaction(cfg))

        val didCompact = cm.compactIfNeeded(llmClient = null, config = cfg)
        assertTrue(didCompact)

        val afterStats = cm.stats(cfg)
        assertEquals(1, afterStats.compactionCount)
        assertTrue(afterStats.estimatedTokens < beforeTokens)

        val snap = cm.snapshot()
        assertEquals(Role.SYSTEM, snap[0].role)
        assertTrue(snap[1].isCompactedSummary)
        assertTrue(snap[1].content.contains("[Compacted Context Summary #1]"))
        assertFalse(snap[2].role == Role.TOOL)
    }

    @Test
    fun testOversizedOutputTruncationGuard() {
        val huge = "X".repeat(60_000)
        val (out, truncated) = OutputGuard.truncate(huge)
        assertTrue(truncated)
        assertTrue(out.length < 20_000)
        assertTrue(out.contains("TRUNCATED"))
    }

    @Test
    fun testDiagnosticLoggerRedactionAndExport() {
        val tmpDir = Files.createTempDirectory("agentdroid_diag_test_").toFile()
        try {
            DiagnosticLogger.clear()
            DiagnosticLogger.init(tmpDir, mapOf("app_version" to "1.0.2", "device" to "TestPhone"))
            DiagnosticLogger.error("LLM", "Auth failed with Bearer sk-secret1234567890abcdef")
            val bundle = DiagnosticLogger.exportDiagnosticBundle()
            assertTrue(bundle.contains("app_version: 1.0.2"))
            assertTrue(bundle.contains("[REDACTED]"))
            assertFalse(bundle.contains("sk-secret1234567890abcdef"))
            assertTrue(File(tmpDir, "diagnostics/agentdroid_diag.jsonl").exists())
        } finally {
            DiagnosticLogger.clear()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun testPluginRegistryHotToggleAndToolDispatch() = runTest {
        val tmpDir = Files.createTempDirectory("agentdroid_plugin_test_").toFile()
        try {
            val ws = File(tmpDir, "workspace").apply { mkdirs() }
            File(ws, "sample.kt").writeText("fun helloPluginWorld() = 42\n")
            val exec = ProcessShellExecutor(tmpDir.absolutePath, ws.absolutePath)
            val tools = TermuxShellTools(exec, { tmpDir.absolutePath }, { ws.absolutePath })
            val reg = PluginRegistry()
            BuiltInPlugins.registerDefaults(reg, exec, tools, LlmCompatClient())

            // Initially 8 plugins registered, 5 active tools (shell_exec + 4 indexer tools)
            assertEquals(9, reg.states.value.size)
            assertEquals(8, reg.activeTools().size)

            // Core plugin cannot be disabled
            assertFalse(reg.setEnabled("runtime.embedded_shell", false))
            assertTrue(reg.isEnabled("runtime.embedded_shell"))

            // Non-core plugin can be hot-disabled -> removes its 4 tools and blocks dispatch
            assertTrue(reg.setEnabled("workspace.native_indexer", false))
            assertEquals(2, reg.activeTools().size)
            val blocked = reg.dispatchTool(ToolCall("t_off", "file_find", "{}"))
            assertFalse(blocked.ok)
            assertEquals(127, blocked.exitCode)

            // Re-enable -> tools immediately restored and working
            assertTrue(reg.setEnabled("workspace.native_indexer", true))
            assertEquals(8, reg.activeTools().size)
            val okRes = reg.dispatchTool(ToolCall("t_on", "file_find", "{\"pattern\":\"sample.kt\"}"))
            assertTrue(okRes.ok)
            assertTrue(okRes.stdout.contains("sample.kt"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun testZeroEscapingSshEncodersLinuxAndWindows() = runTest {
        // 1. Linux stdin encoder: nasty quotes, $, backticks, pipes, newlines, CJK
        val trickyLinux = "echo \"hello '\$USER' `date`\" | tr a-z A-Z\nprintf '%s' '中文路径'"
        val linuxSpec = RemoteCommandEncoder.buildLinuxStdinSpec(trickyLinux, cwd = "/home/dev/my 'app'", useBash = true)
        assertEquals("bash -s", linuxSpec.remoteExecCommand)
        val decodedLinux = String(linuxSpec.stdinBytes, StandardCharsets.UTF_8)
        assertTrue(decodedLinux.contains("cd -- '/home/dev/my '\"\'\"app'\"\'\"''") || decodedLinux.contains("cd -- '/home/dev/my '"))
        assertTrue(decodedLinux.contains(trickyLinux))

        // 2. Windows UTF-16LE Base64 encoder: 100% immune to cmd/PowerShell escaping
        val trickyWin = "Write-Output \"Path=\$env:PATH 'single' C:\\Users\\中文\\App\" | Measure-Object"
        val winSpec = RemoteCommandEncoder.buildWindowsEncodedSpec(trickyWin, cwd = "C:\\Users\\O'Brien\\proj", usePwsh = true)
        assertTrue(winSpec.remoteExecCommand.startsWith("pwsh -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand "))
        val b64 = winSpec.remoteExecCommand.substringAfter("-EncodedCommand ")
        assertTrue(b64.matches(Regex("^[A-Za-z0-9+/=]+$")))
        val decodedWin = String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_16LE)
        assertTrue(decodedWin.contains("Set-Location -LiteralPath 'C:\\Users\\O''Brien\\proj'"))
        assertTrue(decodedWin.contains(trickyWin))

        // 3. SshRemotePlugin registration & graceful WARN when host unconfigured
        val sshMgr = PersistentSshManager(configProvider = { SshConfig() })
        val sshPluginEmpty = SshRemotePlugin(sshManager = sshMgr, sshConfigProvider = { SshConfig() })
        assertEquals(0, sshPluginEmpty.tools().size)
        val probe = sshPluginEmpty.selfCheckProbe(1, LlmConfig())
        assertEquals(CheckStatus.WARN, probe.status)
        val sshPluginConfigured = SshRemotePlugin(sshManager = sshMgr, sshConfigProvider = { SshConfig(host = "192.168.1.50", username = "dev", password = "test-password") })
        assertEquals(5, sshPluginConfigured.tools().size)
    }

    @Test
    fun testSshdCredentialsAreRandomAndLegacyDefaultIsRejected() {
        // New configs must not carry a usable default password.
        assertTrue(SshdServerConfig().password.isEmpty())

        val a = SshdCredentials.generatePassword()
        val b = SshdCredentials.generatePassword()
        assertEquals(20, a.length)
        assertTrue("two generated passwords must differ", a != b)
        assertTrue("legacy literal must never be generated", !SshdCredentials.isLegacyDefault(a))
        assertTrue("password must stay in the unambiguous alphanumeric alphabet", a.all { it.isLetterOrDigit() })
        assertTrue(SshdCredentials.isLegacyDefault("agentdroid"))

        assertThrows(IllegalArgumentException::class.java) { SshdCredentials.generatePassword(8) }
    }

    @Test
    fun testSshdManagerRefusesToStartWithoutPassword() = runTest {
        val root = Files.createTempDirectory("agentdroid_sshd_guard_").toFile()
        try {
            val mgr = EmbeddedSshdManager(
                binaryProvider = { File(root, "missing-libdropbear.so") },
                keyDir = File(root, "keys"),
                workspaceProvider = { File(root, "workspace").apply { mkdirs() }.absolutePath },
                agentSpaceRootProvider = { root.absolutePath },
                scope = backgroundScope
            )
            // authorized_keys alone must not bypass the password requirement: an empty
            // password would otherwise be handed to Dropbear as the accepted secret.
            mgr.start(SshdServerConfig(password = "", authorizedKeys = "ssh-ed25519 AAAATEST test@example"))
            val st = mgr.status.value
            assertFalse("SSHD must not report running without a login password", st.running)
            assertTrue("error must mention the missing password", st.lastError?.contains("密码") == true)
            mgr.stop()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun testMultiSessionIsolationAndLargeBlobOffload() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_sessions_test_").toFile()
        try {
            val wsDir = File(tmpRoot, "workspace").apply { mkdirs() }
            val blobsDir = File(tmpRoot, "blobs")
            val store = InMemorySessionStore(blobsDir)

            val exec = ProcessShellExecutor(tmpRoot.absolutePath, wsDir.absolutePath)
            val tools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { wsDir.absolutePath })
            val reg = PluginRegistry()
            BuiltInPlugins.registerDefaults(reg, exec, tools, LlmCompatClient())
            val cfg = LlmConfig(termuxWorkspace = wsDir.absolutePath, agentSpaceRoot = tmpRoot.absolutePath, model = "test-model")

            val mgr = SessionManager(
                store = store,
                scope = backgroundScope,
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = exec,
                pluginRegistry = reg,
                configProvider = { cfg },
                sshConfigProvider = { SshConfig() }
            )

            // 1. Default shared session + isolated sandbox session have separate directories
            val s1 = mgr.sessions.value.first()
            val s2 = mgr.createSession(title = "沙盒实验", isolationMode = SessionIsolationMode.ISOLATED_SANDBOX, targetMode = TargetMode.LOCAL)
            assertTrue("Default session s1 now uses isolated sandbox under workspace/sessions/", s1.localCwd.contains("sessions/${s1.id}"))
            assertTrue(s1.localCwd != s2.localCwd)
            assertTrue("Sandbox cwd must be under workspace/sessions/", s2.localCwd.contains("sessions/${s2.id}"))
            assertTrue(File(s2.localCwd).isDirectory)

            // 2. Large >4KB payload offloaded to blob file & hydrated identically on read
            val hugePayload = "LOG_LINE_".repeat(1200) // ~10,800 chars > 4096
            assertTrue(hugePayload.length > MessageBlobStorage.BLOB_THRESHOLD_CHARS)
            store.appendMessage(s1.id, AgentMessage(role = Role.TOOL, content = hugePayload, toolName = "shell_exec", metaExitCode = 0))
            store.appendMessage(s2.id, AgentMessage(role = Role.USER, content = "Session 2 isolated message"))

            val blobFiles = blobsDir.walkTopDown().filter { it.isFile }.toList()
            assertEquals("Expected 1 offloaded blob file for >4KB message", 1, blobFiles.size)

            // 3. Re-instantiate fresh SessionManager against same store -> verifies persistence + isolation
            val mgrReloaded = SessionManager(
                store = store,
                scope = backgroundScope,
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = exec,
                pluginRegistry = reg,
                configProvider = { cfg },
                sshConfigProvider = { SshConfig() }
            )
            mgrReloaded.selectSession(s1.id)
            assertEquals(1, mgrReloaded.activeUiState.value.messages.size)
            assertEquals(hugePayload, mgrReloaded.activeUiState.value.messages.first().content)

            mgrReloaded.selectSession(s2.id)
            assertEquals(1, mgrReloaded.activeUiState.value.messages.size)
            assertEquals("Session 2 isolated message", mgrReloaded.activeUiState.value.messages.first().content)

            // 4. Deleting session reclaims its blob files cleanly
            mgrReloaded.deleteSession(s1.id)
            val remainingBlobs = blobsDir.walkTopDown().filter { it.isFile }.toList()
            assertEquals("Expected blobs reclaimed after session delete", 0, remainingBlobs.size)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testOpenAiSseStreamingAnd429ExponentialRetry() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1st attempt: HTTP 429 rate limit -> should automatically retry
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"rate_limited"}"""))
            // 2nd attempt: SSE stream response
            val sseBody = listOf(
                """data: {"choices":[{"delta":{"content":"Hello "}}]}""",
                """data: {"choices":[{"delta":{"content":"Streaming "}}]}""",
                """data: {"choices":[{"delta":{"content":"AgentDroid!"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":4,"total_tokens":14}}""",
                "data: [DONE]"
            ).joinToString("\n\n") + "\n\n"
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody)
            )

            val client = LlmCompatClient(maxRetries = 3, baseRetryDelayMs = 20L)
            val cfg = LlmConfig(
                protocol = LlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-test",
                model = "deepseek-v41-flash-1m"
            )
            val deltas = mutableListOf<String>()
            val resp = client.chatStream(
                messages = listOf(AgentMessage(role = Role.USER, content = "Say hi")),
                tools = emptyList(),
                config = cfg
            ) { partial -> deltas.add(partial) }

            assertEquals("Hello Streaming AgentDroid!", resp.content)
            assertEquals(14, resp.usage.totalTokens)
            assertTrue("Expected incremental SSE deltas, got $deltas", deltas.size >= 3)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testFileWriteFilePatchUnifiedDiffAndWebFetch() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_patch_test_").toFile()
        val server = MockWebServer()
        server.start()
        try {
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val tools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { ws.absolutePath })

            // 1. file_write creates file & blocks path traversal
            val wRes = tools.dispatch(ToolCall("w1", "file_write", """{"path":"src/App.kt","content":"fun version() = 1\nfun greet() = \"hi\"\n"}"""))
            assertTrue("file_write failed: ${wRes.error}", wRes.ok)
            assertTrue(wRes.stdout.contains("+++ b/src/App.kt"))

            val escRes = tools.dispatch(ToolCall("w2", "file_write", """{"path":"../escape.txt","content":"bad"}"""))
            assertFalse("Path traversal must be blocked", escRes.ok)

            // 2. file_patch applies exact replacement & returns Unified Diff
            val pRes = tools.dispatch(ToolCall("p1", "file_patch", """{"path":"src/App.kt","old_text":"fun version() = 1","new_text":"fun version() = 330"}"""))
            assertTrue("file_patch failed: ${pRes.error}", pRes.ok)
            assertTrue(pRes.stdout.contains("-fun version() = 1"))
            assertTrue(pRes.stdout.contains("+fun version() = 330"))
            assertTrue(File(ws, "src/App.kt").readText().contains("fun version() = 330"))

            // 3. WebFetchPlugin fetches & strips HTML cleanly
            server.enqueue(
                MockResponse()
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html><head><style>body{color:red}</style><script>alert(1)</script></head><body><h1>AgentDroid Docs</h1><p>SQLite WAL is fast.</p></body></html>")
            )
            val webPlugin = WebFetchPlugin()
            val fRes = webPlugin.dispatch(ToolCall("wf1", "web_fetch", """{"url":"${server.url("/docs")}"}"""))
            assertTrue("web_fetch failed: ${fRes.error}", fRes.ok)
            assertTrue(fRes.stdout.contains("AgentDroid Docs"))
            assertTrue(fRes.stdout.contains("SQLite WAL is fast."))
            assertFalse(fRes.stdout.contains("alert(1)"))
        } finally {
            server.shutdown()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testConcurrentSessionWorkspaceIsolation() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_cwd_iso_").toFile()
        try {
            val wsA = File(tmpRoot, "sessions/s_a").apply { mkdirs() }
            val wsB = File(tmpRoot, "sessions/s_b").apply { mkdirs() }
            File(wsA, "only_in_a.txt").writeText("ALPHA_SECRET")
            File(wsB, "only_in_b.txt").writeText("BETA_SECRET")

            val exec = ProcessShellExecutor(tmpRoot.absolutePath, wsA.absolutePath)
            val sharedTools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { wsA.absolutePath })

            val jobA = async {
                withContext(SessionWorkspaceOverride(wsA.absolutePath)) {
                    sharedTools.dispatch(ToolCall("ca", "file_read", """{"path":"only_in_a.txt"}"""))
                }
            }
            val jobB = async {
                withContext(SessionWorkspaceOverride(wsB.absolutePath)) {
                    sharedTools.dispatch(ToolCall("cb", "file_read", """{"path":"only_in_b.txt"}"""))
                }
            }
            val resA = jobA.await()
            val resB = jobB.await()
            assertTrue("Session A read failed: ${resA.error}", resA.ok && resA.stdout.contains("ALPHA_SECRET"))
            assertTrue("Session B read failed: ${resB.error}", resB.ok && resB.stdout.contains("BETA_SECRET"))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testEmbeddedDropbearSshdLiveConnectionAndExec() = runTest {
        // Point AGENTDROID_DROPBEAR_HOST_DIR at a directory containing host-built
        // `dropbear-host-test` and `sftp-server-host-test` binaries to run this live E2E test.
        val hostBuildDir = System.getenv("AGENTDROID_DROPBEAR_HOST_DIR")
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
        val hostDropbear = hostBuildDir?.let { File(it, "dropbear-host-test") }
        val hostSftp = hostBuildDir?.let { File(it, "sftp-server-host-test") }
        if (hostDropbear == null || !hostDropbear.exists()) return@runTest

        val tmpRoot = Files.createTempDirectory("agentdroid_sshd_e2e_").toFile()
        val ws = File(tmpRoot, "workspace").apply { mkdirs() }
        val keyDir = File(tmpRoot, "keys").apply { mkdirs() }
        val sshd = EmbeddedSshdManager(
            binaryProvider = { hostDropbear },
            sftpServerBinaryProvider = { hostSftp },
            keyDir = keyDir,
            workspaceProvider = { ws.absolutePath },
            agentSpaceRootProvider = { tmpRoot.absolutePath },
            scope = backgroundScope
        )
        val client = PersistentSshManager(
            configProvider = {
                SshConfig(
                    host = "127.0.0.1",
                    port = 18222,
                    username = "agent",
                    password = "droid340pass",
                    osHint = com.agentdroid.app.ssh.RemoteOsHint.LINUX
                )
            },
            knownHostsFile = File(tmpRoot, "known_hosts.txt")
        )
        try {
            sshd.start(SshdServerConfig(enabled = true, port = 18222, username = "agent", password = "droid340pass"))
            // Wait up to 3s for dropbear to bind & generate host key
            var ready = false
            for (i in 1..30) {
                if (sshd.status.value.running) {
                    ready = true
                    break
                }
                Thread.sleep(100)
            }
            assertTrue("Expected EmbeddedSshdManager to enter running state", ready)
            Thread.sleep(400)

            val res = client.exec("echo SSHD_LIVE_E2E_OK && pwd", timeoutSec = 15)
            assertTrue("Live SSHD exec failed: ${res.error} / ${res.stderr}", res.ok)
            assertTrue("Expected SSHD_LIVE_E2E_OK in stdout, got: ${res.stdout}", res.stdout.contains("SSHD_LIVE_E2E_OK"))
            assertTrue("Expected workspace cwd in stdout, got: ${res.stdout}", res.stdout.contains(ws.name))
            assertTrue("Expected TOFU known_hosts recorded", File(tmpRoot, "known_hosts.txt").exists())

            // Verify live SFTP subsystem (write, read, patch) over embedded Dropbear + OpenSSH sftp-server
            if (hostSftp != null && hostSftp.exists()) {
                assertTrue("Expected sftpSupported=true", sshd.status.value.sftpSupported)
                val targetPath = File(ws, "sftp_e2e_hello.txt").absolutePath
                val wRes = client.sftpWriteFile(targetPath, "line1\nline2_old\nline3\n")
                assertTrue("Live SFTP writeFile failed: ${wRes.error} / ${wRes.stderr}", wRes.ok)

                val lsRes = client.sftpListDir(ws.absolutePath)
                assertTrue("Live SFTP listDir failed: ${lsRes.error}", lsRes.ok && lsRes.stdout.contains("sftp_e2e_hello.txt"))

                val rRes = client.sftpReadFile(targetPath)
                assertTrue("Live SFTP readFile failed: ${rRes.error}", rRes.ok && rRes.stdout.contains("line2_old"))

                val pRes = client.sftpPatchFile(targetPath, "line2_old", "line2_sftp_patched")
                assertTrue("Live SFTP patchFile failed: ${pRes.error}", pRes.ok)

                val rRes2 = client.sftpReadFile(targetPath)
                assertTrue("Expected patched content via SFTP, got: ${rRes2.stdout}", rRes2.ok && rRes2.stdout.contains("line2_sftp_patched"))
            }
        } finally {
            client.disconnect()
            sshd.stop()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testAllToolsRequireDescriptionSchemaAndEngineCapturesToolDescription() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_desc_test_").toFile()
        val ws = File(tmpRoot, "workspace").apply { mkdirs() }
        val server = MockWebServer()
        try {
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val shellTools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { ws.absolutePath })
            val sshCfg = SshConfig(host = "10.0.0.2", username = "u", password = "p")
            val registry = PluginRegistry()
            BuiltInPlugins.registerDefaults(registry, exec, shellTools, LlmCompatClient())
            registry.register(SshRemotePlugin(PersistentSshManager({ sshCfg }), { sshCfg }))

            val tools = registry.activeTools()
            assertTrue("Expected at least 10 active tools, got ${tools.size}", tools.size >= 10)
            for (t in tools) {
                val props = t.parametersSchema["properties"]?.jsonObject
                assertNotNull("Missing properties on ${t.name}", props)
                val descProp = props!!["description"]?.jsonObject
                assertNotNull("Missing required description property on ${t.name}", descProp)
                assertEquals("string", descProp!!["type"]?.jsonPrimitive?.content)
                assertEquals("15", descProp["maxLength"]?.jsonPrimitive?.content)
                val required = t.parametersSchema["required"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
                assertTrue("Expected 'description' in required[] for ${t.name}", "description" in required)
            }

            // Verify ToolCall.extractDescription() and AgentEngine propagation via MockWebServer
            val tc = ToolCall(
                id = "tc_desc_1",
                name = "shell_exec",
                argumentsJson = """{"command":"echo DESC_OK","description":"检查工作区输出"}"""
            )
            assertEquals("检查工作区输出", tc.extractDescription())

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":[{"id":"tc_desc_1","type":"function","function":{"name":"shell_exec","arguments":"{\"command\":\"echo DESC_OK\",\"description\":\"检查工作区输出\"}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":10,"total_tokens":20}}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"role":"assistant","content":"已完成检查"},"finish_reason":"stop"}],"usage":{"prompt_tokens":20,"completion_tokens":5,"total_tokens":25}}"""
                )
            )
            server.start()

            val cfg = LlmConfig(
                protocol = LlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-key",
                model = "test-model",
                termuxWorkspace = ws.absolutePath,
                agentSpaceRoot = tmpRoot.absolutePath
            )
            val engine = AgentEngine(
                llmClient = LlmCompatClient(),
                shellTools = shellTools,
                shellExecutor = exec,
                contextManager = ContextManager(),
                configProvider = { cfg },
                pluginRegistry = registry
            )
            engine.sendUserMessage("检查工作区")
            val toolMsg = engine.state.value.messages.firstOrNull { it.role == Role.TOOL }
            assertNotNull("Expected TOOL message in state", toolMsg)
            assertEquals("检查工作区输出", toolMsg!!.toolDescription)
            assertTrue("Expected DESC_OK in tool output", toolMsg.content.contains("DESC_OK"))
        } finally {
            runCatching { server.shutdown() }
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testPerSessionSshAndDialogueIsolation() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_ssh_iso_").toFile()
        val ws = File(tmpRoot, "workspace").apply { mkdirs() }
        val blobs = File(tmpRoot, "blobs").apply { mkdirs() }
        try {
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val shellTools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { ws.absolutePath })
            val reg = PluginRegistry()
            BuiltInPlugins.registerDefaults(reg, exec, shellTools, LlmCompatClient())
            val fallbackSsh = PersistentSshManager({ SshConfig() })
            reg.register(SshRemotePlugin(fallbackSsh, { SshConfig() }, injectGlobalPrompt = false))

            val store = InMemorySessionStore(blobs)
            val cfg = LlmConfig(termuxWorkspace = ws.absolutePath, agentSpaceRoot = tmpRoot.absolutePath, model = "test-model")
            val mgr = SessionManager(
                store = store,
                scope = backgroundScope,
                llmClient = LlmCompatClient(),
                shellTools = shellTools,
                shellExecutor = exec,
                pluginRegistry = reg,
                configProvider = { cfg },
                sshConfigProvider = { SshConfig() }
            )

            val sA = mgr.createSession(title = "SSH-A", isolationMode = SessionIsolationMode.ISOLATED_SANDBOX, switchTo = true)
            val sB = mgr.createSession(title = "LOCAL-B", isolationMode = SessionIsolationMode.ISOLATED_SANDBOX, switchTo = false)

            // Configure SSH exclusively on session A
            val sshA = SshConfig(host = "10.0.0.10", port = 2222, username = "alice", password = "secretA")
            mgr.updateSessionSshConfig(sA.id, sshA)

            assertEquals("10.0.0.10", mgr.getSessionSshConfig(sA.id).host)
            assertEquals("", mgr.getSessionSshConfig(sB.id).host)
            assertEquals("10.0.0.10", mgr.activeSshConfig.value.host)

            // Switch to session B: activeSshConfig must switch to B's empty SshConfig
            mgr.selectSession(sB.id)
            assertEquals("", mgr.activeSshConfig.value.host)
            assertFalse(mgr.activeSshConfig.value.isConfigured)

            // Distinct PersistentSshManager instances & distinct sandbox directories
            val sshMgrA = mgr.getSshManager(sA.id)
            val sshMgrB = mgr.getSshManager(sB.id)
            assertTrue("Expected separate PersistentSshManager per session", sshMgrA !== sshMgrB)
            assertTrue("Expected separate sandbox dirs", sA.localCwd != sB.localCwd)

            // Terminal records isolated per session even when targeting non-active session
            mgr.appendTerminalRecord(sA.id, com.agentdroid.app.session.TerminalRecord("echo A", "A", 0, 10))
            assertTrue("Session B terminal must remain empty", mgr.activeTerminalRecords.value.isEmpty())
            mgr.selectSession(sA.id)
            assertEquals(1, mgr.activeTerminalRecords.value.size)

            // Deleting session A cleans up A without touching B
            mgr.deleteSession(sA.id)
            assertNotNull(store.getSession(sB.id))
            assertEquals("", mgr.getSessionSshConfig(sB.id).host)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testFollowUpSuggestionParserAndFallback() {
        val raw = "网络探测已完成，共发现 3 个活跃接口。\n<!--SUGGESTIONS:[\"查看路由表详情\",\"测试外网延迟\",\"保存结果到文件\"]-->"
        val stripped = com.agentdroid.app.ui.FollowUpSuggestionEngine.stripSuggestionsTag(raw)
        assertEquals("网络探测已完成，共发现 3 个活跃接口。", stripped)

        val partial = "正在整理结果...<!--SUGGESTIONS:[\"未闭合"
        assertEquals("正在整理结果...", com.agentdroid.app.ui.FollowUpSuggestionEngine.stripSuggestionsTag(partial))

        val msgsFromLlm = listOf(AgentMessage(role = Role.ASSISTANT, content = raw))
        val parsed = com.agentdroid.app.ui.FollowUpSuggestionEngine.extractOrGenerate(msgsFromLlm, useRemote = false)
        assertEquals(3, parsed.size)
        assertEquals("查看路由表详情", parsed[0].label)
        assertEquals("测试外网延迟", parsed[1].label)
        assertEquals("保存结果到文件", parsed[2].label)

        val msgsErrFallback = listOf(
            AgentMessage(role = Role.TOOL, content = "permission denied", toolName = "shell_exec", metaExitCode = 1),
            AgentMessage(role = Role.ASSISTANT, content = "命令执行失败，权限不足。")
        )
        val fallback = com.agentdroid.app.ui.FollowUpSuggestionEngine.extractOrGenerate(msgsErrFallback, useRemote = false)
        assertEquals(3, fallback.size)
        assertTrue(fallback.all { it.label.isNotBlank() && it.prompt.isNotBlank() })
    }

    @Test
    fun testEmbeddedTermuxFastLatencyAndSubshellIsolation() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_fastsh_").toFile()
        try {
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val exec = com.agentdroid.app.shell.EmbeddedTermuxExecutor(
                agentSpaceRootProvider = { tmpRoot.absolutePath },
                workspaceProvider = { ws.absolutePath }
            )

            // Warm up 1st call
            val warm = exec.execute("echo warmup", ws.absolutePath, 10)
            assertTrue(warm.ok)
            assertEquals("warmup", warm.stdout)

            // Run 10 consecutive commands and verify sub-25ms average latency (no 100ms waitFor quantization)
            val durations = mutableListOf<Long>()
            for (i in 1..10) {
                val r = exec.execute("echo step_$i; echo err_$i >&2", ws.absolutePath, 10)
                assertTrue(r.ok)
                assertEquals("step_$i", r.stdout)
                assertEquals("err_$i", r.stderr)
                durations += r.durationMs
            }
            val avgMs = durations.average()
            assertTrue("Expected warm shell avg < 50ms, got ${avgMs}ms ($durations)", avgMs < 50.0)

            // Verify `exit 42` in subshell returns 42 without killing warm worker
            val exitRes = exec.execute("echo before_exit; exit 42", ws.absolutePath, 10)
            assertFalse(exitRes.ok)
            assertEquals(42, exitRes.exitCode)
            assertEquals("before_exit", exitRes.stdout)

            // Verify timeout kills hung worker cleanly and next command recovers via fresh worker
            val timeoutRes = exec.execute("sleep 5", ws.absolutePath, 1)
            assertFalse(timeoutRes.ok)
            assertEquals(124, timeoutRes.exitCode)

            val afterRecovery = exec.execute("echo recovered_ok", ws.absolutePath, 10)
            assertTrue(afterRecovery.ok)
            assertEquals("recovered_ok", afterRecovery.stdout)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testBackgroundResumeSyncLoadsLatestProgress() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_bgresume_").toFile()
        try {
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val store = InMemorySessionStore(File(tmpRoot, "blobs"))
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val tools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { ws.absolutePath })
            val reg = PluginRegistry()
            BuiltInPlugins.registerDefaults(reg, exec, tools, LlmCompatClient())
            val cfg = LlmConfig(termuxWorkspace = ws.absolutePath, agentSpaceRoot = tmpRoot.absolutePath, model = "test-model")

            val mgr = SessionManager(
                store = store,
                scope = backgroundScope,
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = exec,
                pluginRegistry = reg,
                configProvider = { cfg },
                sshConfigProvider = { SshConfig() }
            )
            val sid = mgr.activeSessionId.value
            val tickBefore = mgr.resumeSyncTick.value

            // Simulate new messages persisted while app was suspended in background
            store.appendMessage(sid, AgentMessage(role = Role.USER, content = "后台任务启动"))
            store.appendMessage(sid, AgentMessage(role = Role.ASSISTANT, content = "后台任务已完成，共生成 3 份报告。"))

            mgr.syncOnForegroundResume()

            assertTrue("resumeSyncTick should advance on foreground resume", mgr.resumeSyncTick.value > tickBefore)
            assertEquals(2, mgr.activeUiState.value.messages.size)
            assertEquals("后台任务已完成，共生成 3 份报告。", mgr.activeUiState.value.messages.last().content)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testSkillLibraryBuiltInsLookupAndDynamicPromptSync() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_skills_").toFile()
        try {
            val storeFile = File(tmpRoot, "skills_store.json")
            val skillMgr = com.agentdroid.app.skill.SkillManager(com.agentdroid.app.skill.FileSkillStore(storeFile))
            val all = skillMgr.skills.value
            assertTrue("Expected at least 8 built-in skills", all.size >= 8)
            assertTrue(all.any { it.name == "adversarial-debate-audit" })
            assertTrue(all.any { it.name == "termux-shell-mastery" && it.autoInject })
            assertTrue(all.any { it.name == "spec-plan" })
            assertTrue(all.any { it.name == "functional-completeness-check" })
            assertTrue(all.any { it.name == "find-skills" })

            val plugin = com.agentdroid.app.plugin.builtin.SkillLibraryPlugin(skillMgr)
            val reg = PluginRegistry()
            reg.register(plugin)

            // Lookup built-in adversarial-debate-audit skill via tool dispatch
            val lookupRes = reg.dispatchTool(
                ToolCall(
                    id = "tc_skill_1",
                    name = "lookup_skill",
                    argumentsJson = "{\"name\":\"adversarial-debate-audit\",\"description\":\"查阅对抗审查技能\"}"
                )
            )
            assertTrue(lookupRes.ok)
            assertTrue(lookupRes.stdout.contains("Red Team Attack"))
            assertTrue(lookupRes.stdout.contains("Blue Team Defense"))

            // Create custom skill with autoInject=true and verify persistence + prompt injection
            val custom = skillMgr.upsertSkill(
                name = "my-deploy-playbook",
                description = "自定义发布检查清单",
                content = "# Custom Deploy\nAlways run smoke tests.",
                category = com.agentdroid.app.skill.SkillCategory.CUSTOM,
                enabled = true,
                autoInject = true
            )
            assertTrue(storeFile.exists())

            val prompt = reg.buildSystemPrompt("Base", LlmConfig())
            assertTrue(prompt.contains("my-deploy-playbook"))
            assertTrue(prompt.contains("Always run smoke tests."))
            assertTrue(prompt.contains("termux-shell-mastery"))

            // Reload from disk in fresh SkillManager -> verifies persistence across restarts
            val reloaded = com.agentdroid.app.skill.SkillManager(com.agentdroid.app.skill.FileSkillStore(storeFile))
            assertTrue(reloaded.skills.value.any { it.id == custom.id && it.autoInject })
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testContextStatsIncludesSkillsAndToolSchemas() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_ctx_skills_").toFile()
        try {
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val tools = TermuxShellTools(exec, { tmpRoot.absolutePath }, { ws.absolutePath })
            val skillMgr = com.agentdroid.app.skill.SkillManager()
            val reg = PluginRegistry()
            BuiltInPlugins.registerDefaults(reg, exec, tools, LlmCompatClient())
            reg.register(com.agentdroid.app.plugin.builtin.SkillLibraryPlugin(skillMgr))

            val cfg = LlmConfig(termuxWorkspace = ws.absolutePath, agentSpaceRoot = tmpRoot.absolutePath, model = "test-model")
            val engine = AgentEngine(
                llmClient = LlmCompatClient(),
                shellTools = tools,
                shellExecutor = exec,
                pluginRegistry = reg,
                configProvider = { cfg }
            )
            val before = engine.state.value.contextStats
            assertTrue("skillsTokens must be > 0", before.skillsTokens > 0)
            assertTrue("toolSchemaTokens must be > 0", before.toolSchemaTokens > 0)
            assertTrue("activeSkillsCount must be >= 8", before.activeSkillsCount >= 8)
            assertTrue("activeToolsCount must be > 0", before.activeToolsCount > 0)
            assertEquals(
                before.systemPromptTokens + before.skillsTokens + before.toolSchemaTokens + before.dialogueTokens,
                before.estimatedTokens
            )

            // Pin adversarial-debate-audit as autoInject and verify immediate token increase on refreshContextStats()
            skillMgr.setAutoInject("wf_adversarial_debate_audit", true)
            engine.refreshContextStats()
            val after = engine.state.value.contextStats
            assertTrue("Pinning a skill should increase skillsTokens", after.skillsTokens > before.skillsTokens)
            assertTrue("Total estimatedTokens should reflect pinned skill", after.estimatedTokens > before.estimatedTokens)
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testTermuxBootstrapUnpackSymlinksAndProotCommand() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_bootstrap_").toFile()
        try {
            val fakeProot = File(tmpRoot, "libproot.so").apply { writeText("ELF"); setExecutable(true) }
            val fakeLoader = File(tmpRoot, "libproot_loader.so").apply { writeText("ELF"); setExecutable(true) }
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }

            // Create synthetic official-format Termux bootstrap zip with SYMLINKS.txt (← separator)
            val zipFile = File(tmpRoot, "bootstrap-aarch64.zip")
            java.util.zip.ZipOutputStream(java.io.FileOutputStream(zipFile)).use { zos ->
                fun putEntry(name: String, content: String) {
                    zos.putNextEntry(java.util.zip.ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                putEntry("bin/bash", "#!/bin/sh\necho bash\n")
                putEntry("bin/pkg", "#!/bin/sh\necho pkg\n")
                putEntry("lib/libdemo.so", "SO")
                putEntry("SYMLINKS.txt", "bash\u2190bin/sh\nlibdemo.so\u2190lib/libdemo.so.1\n")
            }

            val mgr = com.agentdroid.app.shell.TermuxBootstrapManager(
                agentSpaceRootProvider = { tmpRoot.absolutePath },
                prootBinaryProvider = { fakeProot },
                prootLoaderProvider = { fakeLoader },
                abiProvider = { "arm64-v8a" },
                scope = backgroundScope
            )
            assertFalse(mgr.isReady())
            mgr.installFromZip(zipFile)
            assertTrue("Bootstrap should be ready after unpack", mgr.isReady())
            assertTrue(Files.getPosixFilePermissions(File(mgr.usrDir(), "bin/pkg").toPath()).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE))
            assertTrue(Files.isSymbolicLink(File(mgr.usrDir(), "bin/sh").toPath()))
            assertEquals("bash", Files.readSymbolicLink(File(mgr.usrDir(), "bin/sh").toPath()).toString())

            val pb = mgr.buildProotShellProcessBuilder(ws)
            assertNotNull("Expected proot ProcessBuilder when bootstrap is ready", pb)
            val cmd = pb!!.command()
            assertEquals(fakeProot.absolutePath, cmd.first())
            assertTrue(cmd.contains("${mgr.usrDir().absolutePath}:/data/data/com.termux/files/usr"))
            assertEquals("/data/data/com.termux/files/usr", pb.environment()["PREFIX"])
            assertEquals(fakeLoader.absolutePath, pb.environment()["PROOT_LOADER"])
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testTermuxBootstrapAptConfResolvMirrorAndLoginWrapper() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_v400_").toFile()
        try {
            val fakeProot = File(tmpRoot, "libproot.so").apply { writeText("ELF"); setExecutable(true) }
            val fakeLoader = File(tmpRoot, "libproot_loader.so").apply { writeText("ELF"); setExecutable(true) }
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val mgr = com.agentdroid.app.shell.TermuxBootstrapManager(
                agentSpaceRootProvider = { tmpRoot.absolutePath },
                prootBinaryProvider = { fakeProot },
                prootLoaderProvider = { fakeLoader },
                abiProvider = { "arm64-v8a" },
                scope = backgroundScope
            )
            // Verify resolv.conf & non-interactive apt conf
            val resolv = mgr.writeResolvConf()
            assertTrue(resolv.readText().contains("223.5.5.5"))
            mgr.writeNonInteractiveAptConfig()
            val aptConf = File(mgr.usrDir(), "etc/apt/apt.conf.d/99agentdroid.conf")
            assertTrue(aptConf.readText().contains("Assume-Yes"))

            // Verify mirror switch
            val msg = mgr.switchAptMirror("tuna")
            assertTrue(msg.contains("TUNA"))
            val srcList = File(mgr.usrDir(), "etc/apt/sources.list").readText()
            assertTrue(srcList.contains("mirrors.tuna.tsinghua.edu.cn"))

            // Verify SSHD login shell wrapper script
            val wrapper = mgr.writeLoginShellWrapper()
            assertTrue(wrapper.exists())
            val script = wrapper.readText()
            assertTrue(script.contains("DEBIAN_FRONTEND=\"noninteractive\""))
            assertTrue(script.contains(fakeProot.absolutePath))
            assertTrue(script.contains("/etc/resolv.conf"))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testProotBindsTermuxCacheAndChosenMirrors() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_v401_").toFile()
        try {
            val fakeProot = File(tmpRoot, "libproot.so").apply { writeText("ELF"); setExecutable(true) }
            val fakeLoader = File(tmpRoot, "libproot_loader.so").apply { writeText("ELF"); setExecutable(true) }
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val mgr = com.agentdroid.app.shell.TermuxBootstrapManager(
                agentSpaceRootProvider = { tmpRoot.absolutePath },
                prootBinaryProvider = { fakeProot },
                prootLoaderProvider = { fakeLoader },
                abiProvider = { "arm64-v8a" },
                scope = backgroundScope
            )
            // Populate minimal ready bootstrap + mirror file
            File(mgr.usrDir(), "bin").mkdirs()
            File(mgr.usrDir(), "bin/bash").writeText("#!/bin/sh")
            val tunaMirror = File(mgr.usrDir(), "etc/termux/mirrors/chinese_mainland/mirrors.tuna.tsinghua.edu.cn")
            tunaMirror.parentFile?.mkdirs()
            tunaMirror.writeText("MAIN=\"https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main\"\n")
            mgr.readyMarker().parentFile?.mkdirs()
            mgr.readyMarker().writeText("ready")

            mgr.switchAptMirror("tuna")
            val chosen = File(mgr.usrDir(), "etc/termux/chosen_mirrors")
            assertTrue("chosen_mirrors symlink should exist", Files.isSymbolicLink(chosen.toPath()))

            val pb = mgr.buildProotShellProcessBuilder(ws)!!
            val cmd = pb.command()
            assertTrue("Must bind /data/data/com.termux/cache", cmd.any { it.endsWith(":/data/data/com.termux/cache") })
            assertFalse("Must NOT bind conflicting /data:/data without -r", cmd.contains("/data:/data"))
            assertEquals("apt", pb.environment()["TERMUX_APP_PACKAGE_MANAGER"])
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testCreateSkillAndCreatePluginHotRegistrationAndExecution() = runTest {
        val tmpRoot = Files.createTempDirectory("agentdroid_v410_").toFile()
        try {
            val ws = File(tmpRoot, "workspace").apply { mkdirs() }
            val exec = ProcessShellExecutor(tmpRoot.absolutePath, ws.absolutePath)
            val reg = PluginRegistry()

            val skillStore = com.agentdroid.app.skill.FileSkillStore(File(tmpRoot, "skills_store.json"))
            val skillMgr = com.agentdroid.app.skill.SkillManager(skillStore)
            reg.register(com.agentdroid.app.plugin.builtin.SkillLibraryPlugin(skillMgr))

            val pluginStore = com.agentdroid.app.plugin.builtin.FileCustomPluginStore(File(tmpRoot, "custom_plugins.json"))
            val dynMgr = com.agentdroid.app.plugin.builtin.DynamicPluginManager(
                store = pluginStore,
                registry = reg,
                shellExecutor = exec,
                workspaceProvider = { ws.absolutePath }
            )
            reg.register(com.agentdroid.app.plugin.builtin.PluginFactoryPlugin(dynMgr))

            // 1. Agent calls create_skill -> persisted & immediately queryable via lookup_skill
            val createSkRes = reg.dispatchTool(
                ToolCall(
                    id = "tc_csk_1",
                    name = "create_skill",
                    argumentsJson = "{\"name\":\"release-checklist\",\"summary\":\"发布前核验清单\",\"content\":\"# Release Checklist\\n1. Run tests\\n2. Verify APK\",\"auto_inject\":true,\"description\":\"创建发布清单技能\"}"
                )
            )
            assertTrue("create_skill failed: ${createSkRes.stderr}", createSkRes.ok)
            val lookupRes = reg.dispatchTool(
                ToolCall(
                    id = "tc_lsk_1",
                    name = "lookup_skill",
                    argumentsJson = "{\"name\":\"release-checklist\",\"description\":\"查阅新建技能\"}"
                )
            )
            assertTrue(lookupRes.ok)
            assertTrue(lookupRes.stdout.contains("Verify APK"))

            // 2. Agent calls create_plugin -> hot-registered & immediately executable as a live tool!
            val createPlRes = reg.dispatchTool(
                ToolCall(
                    id = "tc_cpl_1",
                    name = "create_plugin",
                    argumentsJson = "{\"name\":\"Word Counter\",\"summary\":\"统计输入文本词数\",\"tool_name\":\"word_count\",\"tool_summary\":\"Count words in text\",\"command_template\":\"printf '%s' {{text}} | wc -w | tr -d ' '\",\"params\":[{\"name\":\"text\",\"type\":\"string\",\"info\":\"Input text\",\"required\":true}],\"description\":\"创建词数统计插件\"}"
                )
            )
            assertTrue("create_plugin failed: ${createPlRes.stderr}", createPlRes.ok)
            assertTrue("New tool word_count must appear in activeTools()", reg.activeTools().any { it.name == "word_count" })

            val runDynRes = reg.dispatchTool(
                ToolCall(
                    id = "tc_dyn_1",
                    name = "word_count",
                    argumentsJson = "{\"text\":\"hello agentdroid world\",\"description\":\"统计示例词数\"}"
                )
            )
            assertTrue("Dynamic tool execution failed: ${runDynRes.stderr}", runDynRes.ok)
            assertEquals("3", runDynRes.stdout.trim())

            // 3. Reload from custom_plugins.json in fresh registry -> persists across restarts
            val reg2 = PluginRegistry()
            val dynMgr2 = com.agentdroid.app.plugin.builtin.DynamicPluginManager(
                store = pluginStore,
                registry = reg2,
                shellExecutor = exec,
                workspaceProvider = { ws.absolutePath }
            )
            dynMgr2.loadAndRegisterAll()
            assertTrue("Reloaded registry must contain word_count", reg2.activeTools().any { it.name == "word_count" })
            assertTrue(dynMgr2.delete("custom.word_count"))
            assertFalse(reg2.activeTools().any { it.name == "word_count" })
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testAndroidApiPluginsRegistrationAndMandatoryDescriptions() {
        val registry = PluginRegistry()
        val shizuku = ShizukuBridgeManager(null)
        val bridgeServer = AndroidLocalBridgeServer(null, shizuku)
        registry.register(AndroidDevicePlugin(null, bridgeServer))
        registry.register(UiAutomationPlugin())
        registry.register(ShizukuSystemPlugin(shizuku))

        val tools = registry.activeTools()
        val expectedNames = setOf(
            "android_device_info",
            "android_clipboard",
            "android_apps",
            "android_intent",
            "android_notify",
            "android_tts",
            "android_ui_tree",
            "android_ui_action",
            "shizuku_status",
            "shizuku_exec"
        )
        assertEquals(expectedNames, tools.map { it.name }.toSet())
        for (tool in tools) {
            val required = tool.parametersSchema["required"]?.toString().orEmpty()
            assertTrue("Tool ${tool.name} must require description", required.contains("description"))
        }
    }

    @Test
    fun testAndroidLocalBridgeServerAuthAndHealth() {
        val shizuku = ShizukuBridgeManager(null)
        val server = AndroidLocalBridgeServer(null, shizuku)
        val port = server.start()
        assertTrue("Port should be > 0", port > 0)
        try {
            val client = okhttp3.OkHttpClient()
            val healthResp = client.newCall(
                okhttp3.Request.Builder().url("http://127.0.0.1:$port/health").build()
            ).execute()
            assertEquals(200, healthResp.code)
            assertTrue(healthResp.body?.string().orEmpty().contains("\"ok\":true"))

            val unauthResp = client.newCall(
                okhttp3.Request.Builder().url("http://127.0.0.1:$port/shizuku/status").build()
            ).execute()
            assertEquals(401, unauthResp.code)

            val authResp = client.newCall(
                okhttp3.Request.Builder()
                    .url("http://127.0.0.1:$port/shizuku/status")
                    .header("X-AgentDroid-Token", server.token)
                    .build()
            ).execute()
            assertEquals(200, authResp.code)
            assertTrue(authResp.body?.string().orEmpty().contains("binderAlive"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun testUiAutomationAndShizukuGracefulFallbackInJvm() = kotlinx.coroutines.runBlocking {
        val uiPlugin = UiAutomationPlugin()
        val treeRes = uiPlugin.dispatch(ToolCall("t1", "android_ui_tree", """{"description":"Inspect current UI tree to verify fallback"}"""))
        assertFalse(treeRes.ok)
        assertTrue(treeRes.error.orEmpty().contains("AgentAccessibilityService"))

        val shizukuPlugin = ShizukuSystemPlugin(ShizukuBridgeManager(null))
        val statusRes = shizukuPlugin.dispatch(ToolCall("t2", "shizuku_status", """{"description":"Check Shizuku status in JVM unit test"}"""))
        assertTrue(statusRes.ok)
        assertTrue(statusRes.stdout.contains("binderAlive"))

        val execRes = shizukuPlugin.dispatch(ToolCall("t3", "shizuku_exec", """{"description":"Attempt privileged command without Shizuku binder","command":"id"}"""))
        assertFalse(execRes.ok)
        assertTrue(execRes.error.orEmpty().contains("Shizuku"))
    }

    @Test
    fun testAllSixThemesAndDynamicPaletteSwitch() {
        assertEquals(6, AppThemeId.entries.size)
        assertEquals(2, AppThemeId.entries.count { it.group == ThemeToneGroup.LIGHT })
        assertEquals(3, AppThemeId.entries.count { it.group == ThemeToneGroup.WARM })
        assertEquals(1, AppThemeId.entries.count { it.group == ThemeToneGroup.DARK })

        for (theme in AppThemeId.entries) {
            assertEquals(theme, AppThemeId.fromId(theme.id))
            ObsidianColors.setActiveTheme(theme)
            assertEquals(theme.palette.bgDeep, ObsidianColors.BgDeep)
            assertEquals(theme.palette.accentBlue, ObsidianColors.AccentBlue)
            assertEquals(theme.palette.onAccent, ObsidianColors.OnAccent)
            assertEquals(theme.palette.isDark, ObsidianColors.isDark)
            if (theme.group != ThemeToneGroup.DARK) {
                assertFalse("${theme.id} should be a light/warm theme", theme.palette.isDark)
            }
        }
        assertEquals(AppThemeId.OBSIDIAN_NIGHT, AppThemeId.fromId("nonexistent_id"))
        ObsidianColors.setActiveTheme(AppThemeId.OBSIDIAN_NIGHT)
    }

    @Test
    fun testChatTimelineAcceptanceChecklist() {
        // 1. Default theme is VERBOSE; unknown falls back to VERBOSE
        assertEquals(ChatLayoutTheme.VERBOSE, ChatLayoutTheme.fromId(null))
        assertEquals(ChatLayoutTheme.VERBOSE, ChatLayoutTheme.fromId("unknown"))
        assertEquals(ChatLayoutTheme.TIMELINE_COMPACT, ChatLayoutTheme.fromId("timeline_compact"))

        // 2. Pure thinking + prose (no tools) -> 1 ThinkingDisclosure + 1 Prose, 0 ToolTimelineCard
        val pureMsgs = listOf(
            AgentMessage(id = "u1", role = Role.USER, content = "你好"),
            AgentMessage(id = "a1", role = Role.ASSISTANT, content = "<think>先确认用户意图</think>你好！有什么我可以帮你的？")
        )
        val pureFeed = ChatTimelineCompiler.compileFeed(pureMsgs)
        assertEquals(1, pureFeed.count { it is TimelineFeedItem.ThinkingDisclosure })
        assertEquals(1, pureFeed.count { it is TimelineFeedItem.Prose })
        assertEquals(0, pureFeed.count { it is TimelineFeedItem.ToolTimelineCard })

        // 3. Late reasoning tail (Think -> Prose1 -> Think("。") -> Prose2) merges into 1 Thinking + 1 Prose
        val lateRaw = listOf(
            ChatRawPhase.Reasoning("分析问题中"),
            ChatRawPhase.Prose("你好！"),
            ChatRawPhase.Reasoning("。"),
            ChatRawPhase.Prose("我可以帮你排查构建。")
        )
        val compacted = ChatTimelineCompiler.compactReactPhasesForDisplay(lateRaw)
        assertEquals(2, compacted.size)
        assertEquals("分析问题中。", (compacted[0] as ChatRawPhase.Reasoning).text)
        assertEquals("你好！我可以帮你排查构建。", (compacted[1] as ChatRawPhase.Prose).text)

        // 4. Interleaved thinking + multiple tools without prose -> 1 aggregated Thinking (2 segs) + 1 pure ToolCard (2 steps)
        val multiToolMsgs = listOf(
            AgentMessage(id = "u2", role = Role.USER, content = "检查环境"),
            AgentMessage(id = "a2", role = Role.ASSISTANT, content = "<think>第一步检查系统</think>"),
            AgentMessage(id = "t1", role = Role.TOOL, content = "Linux", toolName = "shell_exec", toolDescription = "检查内核版本信息", metaExitCode = 0, metaDurationMs = 120),
            AgentMessage(id = "a3", role = Role.ASSISTANT, content = "<think>第二步检查磁盘</think>"),
            AgentMessage(id = "t2", role = Role.TOOL, content = "10G free", toolName = "shell_exec", toolDescription = "检查磁盘剩余空间", metaExitCode = 0, metaDurationMs = 80),
            AgentMessage(id = "a4", role = Role.ASSISTANT, content = "环境检查完成。")
        )
        val multiFeed = ChatTimelineCompiler.compileFeed(multiToolMsgs)
        val thinkBlock = multiFeed.filterIsInstance<TimelineFeedItem.ThinkingDisclosure>().single()
        val toolBlock = multiFeed.filterIsInstance<TimelineFeedItem.ToolTimelineCard>().single()
        assertEquals(2, thinkBlock.segments.size)
        assertEquals(2, toolBlock.steps.size)
        assertEquals(200L, toolBlock.totalDurationMs)

        // 5. Prose-separated multi-round tools ([Think+Tool] -> Prose1 -> [Think+Tool] -> Prose2)
        val splitMsgs = listOf(
            AgentMessage(id = "u3", role = Role.USER, content = "分两步执行"),
            AgentMessage(id = "a5", role = Role.ASSISTANT, content = "<think>思考1</think>"),
            AgentMessage(id = "t3", role = Role.TOOL, content = "ok", toolName = "shell_exec", toolDescription = "第一轮工具调用步骤", metaExitCode = 0, metaDurationMs = 50),
            AgentMessage(id = "a6", role = Role.ASSISTANT, content = "第一阶段完成。"),
            AgentMessage(id = "a7", role = Role.ASSISTANT, content = "<think>思考2</think>"),
            AgentMessage(id = "t4", role = Role.TOOL, content = "ok", toolName = "shell_exec", toolDescription = "第二轮工具调用步骤", metaExitCode = 0, metaDurationMs = 60),
            AgentMessage(id = "a8", role = Role.ASSISTANT, content = "全部完成。")
        )
        val splitFeed = ChatTimelineCompiler.compileFeed(splitMsgs)
        assertEquals(2, splitFeed.count { it is TimelineFeedItem.ThinkingDisclosure })
        assertEquals(2, splitFeed.count { it is TimelineFeedItem.ToolTimelineCard })
        assertEquals(2, splitFeed.count { it is TimelineFeedItem.Prose })
    }

    @Test
    fun testHiddenEstimatedDurationHealthEvaluator() {
        val tcInt = ToolCall("c1", "shell_exec", """{"command":"pkg install python","description":"安装 Python 运行时环境","estimated_duration_sec":120}""")
        assertEquals(120, tcInt.extractEstimatedDurationSec())

        val tcStr = ToolCall("c2", "ssh_exec", """{"command":"ls -la","description":"列出当前目录文件列表","estimated_duration_sec":"2"}""")
        assertEquals(2, tcStr.extractEstimatedDurationSec())

        val tcNone = ToolCall("c3", "shell_exec", """{"command":"echo hi","description":"输出测试文本信息内容"}""")
        assertEquals(null, tcNone.extractEstimatedDurationSec())

        // Fast command (est=2s): 5s NORMAL, 11s SLOW ("有点卡"), 23s SUSPECTED_STUCK ("疑似卡住")
        assertEquals(ToolExecutionHealth.NORMAL, ExecutionHealthEvaluator.evaluate(5_000L, 2))
        assertEquals(ToolExecutionHealth.SLOW, ExecutionHealthEvaluator.evaluate(11_000L, 2))
        assertEquals("有点卡", ExecutionHealthEvaluator.evaluate(11_000L, 2).label)
        assertEquals(ToolExecutionHealth.SUSPECTED_STUCK, ExecutionHealthEvaluator.evaluate(23_000L, 2))
        assertEquals("疑似卡住", ExecutionHealthEvaluator.evaluate(23_000L, 2).label)

        // Heavy command (est=120s): 35s & 150s still NORMAL (no false 30s stall!), 185s SLOW, 305s SUSPECTED_STUCK
        assertEquals(ToolExecutionHealth.NORMAL, ExecutionHealthEvaluator.evaluate(35_000L, 120))
        assertEquals(ToolExecutionHealth.NORMAL, ExecutionHealthEvaluator.evaluate(150_000L, 120))
        assertEquals(ToolExecutionHealth.SLOW, ExecutionHealthEvaluator.evaluate(185_000L, 120))
        assertEquals(ToolExecutionHealth.SUSPECTED_STUCK, ExecutionHealthEvaluator.evaluate(305_000L, 120))

        // Default fallback (null -> 15s): 20s NORMAL, 24s SLOW, 38s SUSPECTED_STUCK
        assertEquals(ToolExecutionHealth.NORMAL, ExecutionHealthEvaluator.evaluate(20_000L, null))
        assertEquals(ToolExecutionHealth.SLOW, ExecutionHealthEvaluator.evaluate(24_000L, null))
        assertEquals(ToolExecutionHealth.SUSPECTED_STUCK, ExecutionHealthEvaluator.evaluate(38_000L, null))
    }

    @Test
    fun testHybridFastPathRouterAndZeroForkSafety() {
        // Pure POSIX / Toybox commands go to zero-ptrace NATIVE_FAST even when bootstrap is ready
        assertEquals(ExecutionLane.NATIVE_FAST, ShellFastPathRouter.classify("ls -la", bootstrapReady = true))
        assertEquals(ExecutionLane.NATIVE_FAST, ShellFastPathRouter.classify("cat README.md | grep Agent | wc -l", bootstrapReady = true))
        assertEquals(ExecutionLane.NATIVE_FAST, ShellFastPathRouter.classify("mkdir -p tmp/a && cp foo tmp/a", bootstrapReady = true))

        // Termux packages and $PREFIX references route directly to PROOT_TERMUX
        assertEquals(ExecutionLane.PROOT_TERMUX, ShellFastPathRouter.classify("pkg install python", bootstrapReady = true))
        assertEquals(ExecutionLane.PROOT_TERMUX, ShellFastPathRouter.classify("python3 -c 'print(1)'", bootstrapReady = true))
        assertEquals(ExecutionLane.PROOT_TERMUX, ShellFastPathRouter.classify("git status", bootstrapReady = true))
        assertEquals(ExecutionLane.PROOT_TERMUX, ShellFastPathRouter.classify("ls \$PREFIX/bin", bootstrapReady = true))

        // Learned Termux binaries auto-promote to PROOT_TERMUX
        assertEquals(ExecutionLane.PROOT_TERMUX, ShellFastPathRouter.classify("mytool --version", bootstrapReady = true, learnedProotCommands = setOf("mytool")))

        // Zero-fork safety: safe single-line commands skip subshell fork; `exit` stays isolated in subshell
        assertTrue(ShellFastPathRouter.canRunZeroFork("ls -la && pwd"))
        assertFalse(ShellFastPathRouter.canRunZeroFork("echo fail; exit 1"))
        assertFalse(ShellFastPathRouter.canRunZeroFork("set -e && echo hi"))
    }

    @Test
    fun testForceCancelImmediateUnlocksUiAndFencesStaleRun() = kotlinx.coroutines.runBlocking {
        val fakeLlm = object : com.agentdroid.app.llm.LlmClient {
            override suspend fun chat(
                messages: List<AgentMessage>,
                tools: List<com.agentdroid.app.model.ToolDefinition>,
                config: LlmConfig
            ) = com.agentdroid.app.model.LlmResponse("done")

            override suspend fun chatStream(
                messages: List<AgentMessage>,
                tools: List<com.agentdroid.app.model.ToolDefinition>,
                config: LlmConfig,
                onDelta: (String) -> Unit
            ): com.agentdroid.app.model.LlmResponse {
                onDelta("部分流式内容...")
                kotlinx.coroutines.delay(5000)
                onDelta("迟到的旧输出")
                return com.agentdroid.app.model.LlmResponse("迟到的旧输出")
            }
        }
        val executor = ProcessShellExecutor("/tmp", "/tmp")
        val tools = TermuxShellTools(executor, { "/tmp" }, { "/tmp" })
        val engine = AgentEngine(
            llmClient = fakeLlm,
            shellTools = tools,
            shellExecutor = executor,
            contextManager = ContextManager(),
            configProvider = { LlmConfig(apiKey = "test-key", model = "test-model") }
        )

        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            engine.sendUserMessage("执行一个慢任务")
        }
        var waited = 0
        while (!engine.state.value.isRunning && waited < 1000) {
            kotlinx.coroutines.delay(10)
            waited += 10
        }
        assertTrue("Engine should be running before cancel", engine.state.value.isRunning)

        val t0 = System.currentTimeMillis()
        engine.forceCancelImmediate("已停止当前对话")
        val cancelMs = System.currentTimeMillis() - t0

        assertTrue("Cancel must be instant (<50ms), was ${cancelMs}ms", cancelMs < 50)
        assertFalse(engine.state.value.isRunning)
        assertEquals("", engine.state.value.streamingContent)
        assertEquals(null, engine.state.value.activeToolName)

        job.cancel()
        kotlinx.coroutines.delay(50)
        assertFalse("Stale run must never flip isRunning back to true", engine.state.value.isRunning)
    }

    @Test
    fun testSqliteUpsertNeverUsesConflictReplaceCascadeWipe() {
        val sqlFile = java.io.File("src/main/java/com/agentdroid/app/session/SqliteSessionStore.kt")
        val content = if (sqlFile.exists()) sqlFile.readText() else {
            java.io.File("app/src/main/java/com/agentdroid/app/session/SqliteSessionStore.kt").readText()
        }
        assertFalse(
            "SqliteSessionStore must NEVER use CONFLICT_REPLACE on sessions (triggers ON DELETE CASCADE wipe!)",
            content.contains("SQLiteDatabase.CONFLICT_REPLACE")
        )
        assertTrue("SqliteSessionStore must update existing session rows in-place", content.contains("db.update(\"sessions\""))
    }

    @Test
    fun testSshdCredentialsGenerationAndFailClosedStart() = runTest {
        val pw1 = com.agentdroid.app.ssh.SshdCredentials.generatePassword()
        val pw2 = com.agentdroid.app.ssh.SshdCredentials.generatePassword()
        assertEquals(20, pw1.length)
        assertTrue("Two generated passwords should differ", pw1 != pw2)
        assertFalse(com.agentdroid.app.ssh.SshdCredentials.isLegacyDefault(pw1))
        assertTrue(com.agentdroid.app.ssh.SshdCredentials.isLegacyDefault("agentdroid"))
        for (ambiguous in listOf('0', 'O', '1', 'l', 'I')) {
            assertFalse("Password must not contain ambiguous char $ambiguous", pw1.contains(ambiguous))
        }
        val tmpRoot = Files.createTempDirectory("agentdroid_sshd_failclosed_").toFile()
        try {
            val sshd = EmbeddedSshdManager(
                binaryProvider = { File(tmpRoot, "missing_dropbear") },
                keyDir = File(tmpRoot, "keys"),
                workspaceProvider = { tmpRoot.absolutePath },
                agentSpaceRootProvider = { tmpRoot.absolutePath },
                scope = backgroundScope
            )
            sshd.start(SshdServerConfig(enabled = true, port = 18223, username = "agent", password = ""))
            assertFalse("SSHD must refuse to start when password is blank", sshd.status.value.running)
            assertTrue("Expected non-blank error message", !sshd.status.value.lastError.isNullOrBlank())
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun testForceCancelDuringAutoCompactionFencesStaleUiLock() = kotlinx.coroutines.runBlocking {
        val startedCompaction = java.util.concurrent.CountDownLatch(1)
        val allowCompactionFinish = java.util.concurrent.CountDownLatch(1)
        var chatStreamCalled = false
        val fakeLlm = object : com.agentdroid.app.llm.LlmClient {
            override suspend fun chat(
                messages: List<AgentMessage>,
                tools: List<com.agentdroid.app.model.ToolDefinition>,
                config: LlmConfig
            ): com.agentdroid.app.model.LlmResponse {
                startedCompaction.countDown()
                allowCompactionFinish.await(3, java.util.concurrent.TimeUnit.SECONDS)
                return com.agentdroid.app.model.LlmResponse("compacted summary")
            }

            override suspend fun chatStream(
                messages: List<AgentMessage>,
                tools: List<com.agentdroid.app.model.ToolDefinition>,
                config: LlmConfig,
                onDelta: (String) -> Unit
            ): com.agentdroid.app.model.LlmResponse {
                chatStreamCalled = true
                return com.agentdroid.app.model.LlmResponse("should never run")
            }
        }
        val executor = ProcessShellExecutor("/tmp", "/tmp")
        val tools = TermuxShellTools(executor, { "/tmp" }, { "/tmp" })
        val hugeHistory = (1..8).map { i ->
            AgentMessage(role = if (i % 2 == 1) Role.USER else Role.ASSISTANT, content = "x".repeat(2500))
        }
        val engine = AgentEngine(
            llmClient = fakeLlm,
            shellTools = tools,
            shellExecutor = executor,
            contextManager = ContextManager(),
            configProvider = { LlmConfig(apiKey = "test-key", model = "test-model", maxContextTokens = 2048, compactionThresholdRatio = 0.5f) },
            initialMessages = hugeHistory
        )

        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            engine.sendUserMessage("触发压缩后立即取消")
        }
        assertTrue("Expected auto-compaction to start", startedCompaction.await(2, java.util.concurrent.TimeUnit.SECONDS))
        engine.forceCancelImmediate("已停止当前对话")
        assertFalse(engine.state.value.isRunning)

        allowCompactionFinish.countDown()
        job.join()
        assertFalse("Stale compaction must never re-lock isRunning=true", engine.state.value.isRunning)
        assertFalse("chatStream must not execute after force-cancel during compaction", chatStreamCalled)
    }
}
