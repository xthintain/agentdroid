package com.agentdroid.app.androidapi

import android.content.Context
import android.content.pm.PackageManager
import com.agentdroid.app.model.ShellExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Path 3: Shizuku SDK Bridge for ADB-shell (uid=2000) or Root (uid=0) privileged Android commands
 * without requiring device root (activated via Android 11+ Wireless Debugging).
 */
class ShizukuBridgeManager(
    private val context: Context?
) {
    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val PERMISSION_REQUEST_CODE = 4201
        private const val MAX_OUTPUT_CHARS = 131_072
    }

    private val _binderAlive = MutableStateFlow(false)
    val binderAlive: StateFlow<Boolean> = _binderAlive.asStateFlow()

    private val _permissionGranted = MutableStateFlow(false)
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        _binderAlive.value = true
        refreshPermissionState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        _binderAlive.value = false
        _permissionGranted.value = false
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == PERMISSION_REQUEST_CODE) {
            _permissionGranted.value = (grantResult == PackageManager.PERMISSION_GRANTED)
        }
    }

    fun registerListeners() {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            refreshState()
        }
    }

    fun refreshState() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        _binderAlive.value = alive
        if (alive) {
            refreshPermissionState()
        } else {
            _permissionGranted.value = false
        }
    }

    private fun refreshPermissionState() {
        _permissionGranted.value = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun isShizukuAppInstalled(): Boolean {
        val pm = context?.packageManager ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun requestPermission(): Pair<Boolean, String> {
        refreshState()
        if (!_binderAlive.value) {
            return false to "Shizuku service is not running. Install and start Shizuku via Wireless Debugging first."
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
            return false to "Shizuku version is pre-v11 (unsupported). Please update Shizuku."
        }
        if (_permissionGranted.value) {
            return true to "Shizuku permission already granted."
        }
        return runCatching {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true to "Shizuku permission dialog requested. Approve it on screen."
        }.getOrElse { e ->
            false to "Failed to request Shizuku permission: ${e.message}"
        }
    }

    fun statusJson(): JsonObject {
        refreshState()
        val alive = _binderAlive.value
        val granted = _permissionGranted.value
        val uid = if (alive) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1
        val version = if (alive) runCatching { Shizuku.getVersion() }.getOrDefault(-1) else -1
        val seContext = if (alive) runCatching { Shizuku.getSELinuxContext().orEmpty() }.getOrDefault("") else ""
        val role = when (uid) {
            0 -> "root"
            2000 -> "adb_shell"
            else -> "unavailable"
        }
        return buildJsonObject {
            put("installed", isShizukuAppInstalled())
            put("binderAlive", alive)
            put("permissionGranted", granted)
            put("uid", uid)
            put("privilegeRole", role)
            put("version", version)
            if (seContext.isNotEmpty()) put("selinuxContext", seContext)
        }
    }

    suspend fun executePrivilegedCommand(
        command: String,
        timeoutSec: Int = 30
    ): ShellExecutionResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        if (command.isBlank()) {
            return@withContext ShellExecutionResult(false, -1, "", "", 0, error = "Empty command")
        }
        refreshState()
        if (!_binderAlive.value) {
            return@withContext ShellExecutionResult(
                false, -1, "", "", System.currentTimeMillis() - t0,
                error = "Shizuku binder is not active. Start Shizuku (Wireless Debugging) first."
            )
        }
        if (!_permissionGranted.value) {
            return@withContext ShellExecutionResult(
                false, -1, "", "", System.currentTimeMillis() - t0,
                error = "Shizuku permission not granted. Call shizuku_status with request_permission=true first."
            )
        }

        runCatching {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }

            val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val stdoutSb = StringBuilder()
            val stderrSb = StringBuilder()

            val outThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(process.inputStream)).use { br ->
                        val buf = CharArray(4096)
                        var n: Int
                        while (br.read(buf).also { n = it } != -1) {
                            if (stdoutSb.length < MAX_OUTPUT_CHARS) {
                                stdoutSb.append(buf, 0, minOf(n, MAX_OUTPUT_CHARS - stdoutSb.length))
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(process.errorStream)).use { br ->
                        val buf = CharArray(4096)
                        var n: Int
                        while (br.read(buf).also { n = it } != -1) {
                            if (stderrSb.length < MAX_OUTPUT_CHARS) {
                                stderrSb.append(buf, 0, minOf(n, MAX_OUTPUT_CHARS - stderrSb.length))
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            val finished = process.waitFor(timeoutSec.coerceIn(1, 180).toLong(), TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                outThread.join(500)
                errThread.join(500)
                return@withContext ShellExecutionResult(
                    false, 124, stdoutSb.toString(), stderrSb.toString(),
                    System.currentTimeMillis() - t0, error = "Shizuku command timed out after ${timeoutSec}s"
                )
            }
            outThread.join(1500)
            errThread.join(1500)
            val exitCode = process.exitValue()
            ShellExecutionResult(
                ok = exitCode == 0,
                exitCode = exitCode,
                stdout = stdoutSb.toString(),
                stderr = stderrSb.toString(),
                durationMs = System.currentTimeMillis() - t0
            )
        }.getOrElse { e ->
            ShellExecutionResult(
                false, -1, "", "", System.currentTimeMillis() - t0,
                error = "Shizuku execution failed: ${e.cause?.message ?: e.message}"
            )
        }
    }
}
