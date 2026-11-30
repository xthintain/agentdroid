package com.agentdroid.app.androidapi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Path 1: Direct Kotlin bridge for standard public Android SDK APIs.
 * All methods are defensive and thread-safe so they can be invoked from IO coroutines
 * (Agent tools) or the local loopback HTTP bridge (Termux Shell / dynamic plugins).
 */
class AndroidDeviceBridge(
    private val context: Context,
    private val shizukuStatusProvider: () -> JsonObject = { buildJsonObject { put("available", false) } }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val notifyCounter = AtomicInteger(2000)

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false

    companion object {
        const val AGENT_NOTIFY_CHANNEL_ID = "agentdroid_api_notify"
    }

    fun getDeviceInfo(): JsonObject {
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val statusInt = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING || statusInt == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1

        val netType = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                else -> "other"
            }
        }.getOrDefault("unknown")

        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val freeMb = stat?.let { (it.availableBlocksLong * it.blockSizeLong) / (1024 * 1024) } ?: -1L
        val totalMb = stat?.let { (it.blockCountLong * it.blockSizeLong) / (1024 * 1024) } ?: -1L

        return buildJsonObject {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("androidRelease", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            put("batteryPercent", batteryPct)
            put("charging", charging)
            if (tempTenths >= 0) put("batteryTempC", tempTenths / 10.0)
            put("network", netType)
            put("storageFreeMb", freeMb)
            put("storageTotalMb", totalMb)
            put("accessibilityEnabled", AgentAccessibilityService.isRunning())
            put("shizuku", shizukuStatusProvider())
        }
    }

    fun readClipboard(): String {
        var result = ""
        val latch = CountDownLatch(1)
        val task = Runnable {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    result = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
                }
            }
            latch.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            mainHandler.post(task)
            latch.await(2, TimeUnit.SECONDS)
        }
        return result
    }

    fun writeClipboard(text: String, label: String = "AgentDroid"): Boolean {
        var ok = false
        val latch = CountDownLatch(1)
        val task = Runnable {
            ok = runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@runCatching false
                cm.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            }.getOrDefault(false)
            latch.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            mainHandler.post(task)
            latch.await(2, TimeUnit.SECONDS)
        }
        return ok
    }

    fun listLaunchableApps(query: String = "", limit: Int = 50): JsonArray {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())

        val q = query.trim().lowercase(Locale.ROOT)
        val items = resolved.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            if (q.isNotEmpty() && !label.lowercase(Locale.ROOT).contains(q) && !pkg.lowercase(Locale.ROOT).contains(q)) {
                return@mapNotNull null
            }
            Triple(label, pkg, info.activityInfo?.name.orEmpty())
        }.sortedBy { it.first.lowercase(Locale.ROOT) }.take(limit.coerceIn(1, 200))

        return buildJsonArray {
            for ((label, pkg, activity) in items) {
                add(buildJsonObject {
                    put("name", label)
                    put("package", pkg)
                    put("activity", activity)
                })
            }
        }
    }

    fun executeIntent(action: String, target: String = "", extraText: String = ""): Pair<Boolean, String> {
        return runCatching {
            val intent: Intent? = when (action.lowercase(Locale.ROOT)) {
                "launch_app" -> {
                    if (target.isBlank()) return false to "target (package name) is required for launch_app"
                    context.packageManager.getLaunchIntentForPackage(target)
                        ?: return false to "App not found or not launchable: $target"
                }
                "open_url" -> {
                    if (target.isBlank()) return false to "target (URL/URI) is required for open_url"
                    Intent(Intent.ACTION_VIEW, Uri.parse(target))
                }
                "share_text" -> {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, extraText.ifBlank { target })
                    }
                    Intent.createChooser(send, "Share via AgentDroid")
                }
                "open_settings" -> when (target.lowercase(Locale.ROOT)) {
                    "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    "wireless_debugging", "dev", "developer" -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    "app_details", "self" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
                    "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                    "shizuku" -> context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                        ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
                else -> return false to "Unsupported intent action: $action (supported: launch_app, open_url, share_text, open_settings)"
            }
            if (intent == null) return false to "Could not build intent for $action"
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true to "Intent dispatched: $action ($target)"
        }.getOrElse { e ->
            false to "Intent failed: ${e.message}"
        }
    }

    fun postNotification(title: String, body: String): Pair<Boolean, String> {
        return runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false to "NotificationManager unavailable"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    AGENT_NOTIFY_CHANNEL_ID,
                    "AgentDroid API Notifications",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(ch)
            }
            val id = notifyCounter.incrementAndGet()
            val notif = NotificationCompat.Builder(context, AGENT_NOTIFY_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title.ifBlank { "AgentDroid" })
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .build()
            nm.notify(id, notif)
            true to "Notification posted (id=$id)"
        }.getOrElse { e ->
            false to "Notification failed: ${e.message}"
        }
    }

    fun speakTts(text: String, stop: Boolean = false): Pair<Boolean, String> {
        if (stop) {
            runCatching { tts?.stop() }
            return true to "TTS stopped"
        }
        if (text.isBlank()) return false to "text is required for TTS"
        if (tts == null || !ttsReady) {
            val latch = CountDownLatch(1)
            mainHandler.post {
                runCatching {
                    tts = TextToSpeech(context.applicationContext) { status ->
                        ttsReady = (status == TextToSpeech.SUCCESS)
                        latch.countDown()
                    }
                }.onFailure { latch.countDown() }
            }
            latch.await(3, TimeUnit.SECONDS)
        }
        val engine = tts
        if (engine == null || !ttsReady) {
            return false to "Android TextToSpeech engine not ready on this device"
        }
        val res = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agentdroid_tts_${System.currentTimeMillis()}")
        }.getOrDefault(TextToSpeech.ERROR)
        return if (res == TextToSpeech.SUCCESS) {
            true to "Speaking (${text.length} chars)"
        } else {
            false to "TTS speak failed (code=$res)"
        }
    }
}
