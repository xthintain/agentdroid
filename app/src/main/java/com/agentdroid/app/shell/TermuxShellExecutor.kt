package com.agentdroid.app.shell

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.agentdroid.app.diag.DiagnosticLogger
import com.agentdroid.app.model.ShellExecutionResult
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.UUID

/**
 * Receives asynchronous execution results from Termux RUN_COMMAND PendingIntent.
 */
class TermuxResultService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            val execId = intent.getStringExtra(EXTRA_EXECUTION_ID)
            val startMs = intent.getLongExtra(EXTRA_START_MS, System.currentTimeMillis())
            val resultBundle = intent.getBundleExtra("result")

            if (execId != null) {
                val rawOut = resultBundle?.getString("stdout").orEmpty()
                val rawErr = resultBundle?.getString("stderr").orEmpty()
                val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
                val errmsg = resultBundle?.getString("errmsg")
                val err = resultBundle?.getInt("err", 0) ?: 0

                val (safeOut, truncOut) = OutputGuard.truncate(rawOut.trimEnd())
                val (safeErr, truncErr) = OutputGuard.truncate(rawErr.trimEnd())
                val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0)

                val ok = (exitCode == 0 && err == 0 && errmsg.isNullOrBlank())
                DiagnosticLogger.log(
                    level = if (ok) "INFO" else "WARN",
                    tag = "TERMUX_CB",
                    message = "Termux callback received",
                    meta = mapOf(
                        "execId" to execId.take(8),
                        "exitCode" to exitCode.toString(),
                        "err" to err.toString(),
                        "durationMs" to durationMs.toString(),
                        "outLen" to rawOut.length.toString(),
                        "errLen" to rawErr.length.toString(),
                        "errmsg" to errmsg.orEmpty().take(120)
                    )
                )

                TermuxResultBus.complete(
                    execId,
                    ShellExecutionResult(
                        ok = ok,
                        exitCode = exitCode,
                        stdout = safeOut,
                        stderr = safeErr,
                        durationMs = durationMs,
                        truncated = truncOut || truncErr,
                        error = errmsg?.takeIf { it.isNotBlank() }
                    )
                )
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        const val EXTRA_EXECUTION_ID = "agentdroid_execution_id"
        const val EXTRA_START_MS = "agentdroid_start_ms"
    }
}

/**
 * Real Android Termux RUN_COMMAND bridge with explicit runtime permission check and structured logging.
 */
class TermuxShellExecutor(
    private val context: Context,
    private val agentSpaceRootProvider: () -> String,
    private val workspaceProvider: () -> String
) : ShellExecutor {

    companion object {
        const val PERM_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    }

    fun hasRunCommandPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, PERM_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun execute(
        command: String,
        cwd: String?,
        timeoutSec: Int
    ): ShellExecutionResult {
        val execId = UUID.randomUUID().toString()
        val startMs = System.currentTimeMillis()

        if (!hasRunCommandPermission()) {
            val msg = "PERMISSION_DENIED: missing $PERM_RUN_COMMAND (请先在顶部横幅点击「一键请求权限」或在系统设置中授予 Termux 运行命令权限)"
            DiagnosticLogger.error("TERMUX_IPC", msg, mapOf("cmd" to command.take(80)))
            return ShellExecutionResult(
                ok = false,
                exitCode = -1,
                stdout = "",
                stderr = msg,
                durationMs = System.currentTimeMillis() - startMs,
                error = msg
            )
        }

        val deferred = TermuxResultBus.register(execId)
        val agentSpace = agentSpaceRootProvider()
        val workDir = cwd?.takeIf { it.isNotBlank() } ?: workspaceProvider()

        DiagnosticLogger.info(
            "TERMUX_IPC",
            "Dispatch RUN_COMMAND",
            mapOf("execId" to execId.take(8), "cwd" to workDir, "cmd" to command.take(100))
        )

        val wrappedScript = """
            export AGENT_SPACE="$agentSpace"
            if [ -f "${agentSpace}/config/env.sh" ]; then
              source "${agentSpace}/config/env.sh"
            fi
            $command
        """.trimIndent()

        val resultIntent = Intent(context, TermuxResultService::class.java).apply {
            putExtra(TermuxResultService.EXTRA_EXECUTION_ID, execId)
            putExtra(TermuxResultService.EXTRA_START_MS, startMs)
        }
        val piFlags = PendingIntent.FLAG_ONE_SHOT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getService(
            context,
            execId.hashCode(),
            resultIntent,
            piFlags
        )

        val termuxIntent = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", wrappedScript))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", workDir)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(termuxIntent)
            } else {
                context.startService(termuxIntent)
            }
        } catch (e: Exception) {
            TermuxResultBus.cancel(execId)
            val errMsg = "Failed to invoke Termux RUN_COMMAND: ${e.javaClass.simpleName}: ${e.message}"
            DiagnosticLogger.error("TERMUX_IPC", errMsg, mapOf("execId" to execId.take(8)))
            return ShellExecutionResult(
                ok = false,
                exitCode = -1,
                stdout = "",
                stderr = errMsg,
                durationMs = System.currentTimeMillis() - startMs,
                error = errMsg
            )
        }

        return try {
            withTimeout(timeoutSec.coerceAtLeast(1) * 1000L) {
                deferred.await()
            }
        } catch (_: TimeoutCancellationException) {
            TermuxResultBus.cancel(execId)
            val errMsg = "Termux command timed out after ${timeoutSec}s (check if allow-external-apps=true in ~/.termux/termux.properties)"
            DiagnosticLogger.error("TERMUX_IPC", errMsg, mapOf("execId" to execId.take(8)))
            ShellExecutionResult(
                ok = false,
                exitCode = 124,
                stdout = "",
                stderr = errMsg,
                durationMs = System.currentTimeMillis() - startMs,
                error = errMsg
            )
        }
    }
}
