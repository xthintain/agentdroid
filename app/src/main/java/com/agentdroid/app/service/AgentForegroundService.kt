package com.agentdroid.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.agentdroid.app.MainActivity
import com.agentdroid.app.R

/**
 * Persistent Foreground Service holding PARTIAL_WAKE_LOCK + WifiLock while Agent sessions,
 * Terminal commands, or the embedded Termux/Dropbear SSHD daemon are active in the background.
 */
class AgentForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    companion object {
        private const val CHANNEL_ID = "agentdroid_runtime"
        private const val NOTIF_ID = 3301
        private const val EXTRA_TITLE = "title_text"
        private const val EXTRA_STATUS = "status_text"
        private const val EXTRA_HOLD_LOCKS = "hold_locks"

        fun startOrUpdate(
            context: Context,
            statusText: String,
            holdLocks: Boolean = true,
            titleText: String = "AgentDroid · 后台挂起保护中"
        ) {
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, titleText)
                    .putExtra(EXTRA_STATUS, statusText)
                    .putExtra(EXTRA_HOLD_LOCKS, holdLocks)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, AgentForegroundService::class.java))
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "AgentDroid · 后台挂起保护中"
        val status = intent?.getStringExtra(EXTRA_STATUS) ?: "AgentDroid 后台服务运行中..."
        val holdLocks = intent?.getBooleanExtra(EXTRA_HOLD_LOCKS, true) ?: true
        if (holdLocks) {
            acquireLocks()
        }
        ensureChannel()
        val notif = buildNotification(title, status)
        runCatching { startForeground(NOTIF_ID, notif) }
        return START_STICKY
    }

    override fun onDestroy() {
        releaseLocks()
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgentDroid:KeepAliveLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(12 * 60 * 60 * 1000L) // 12h safety cap
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AgentDroid:SshdWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "AgentDroid 后台保活与 SSHD 服务",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持内置 Termux/SSHD 守护进程与 Agent 长任务在切后台及锁屏时不断线"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(title: String, status: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(this, 0, openIntent, piFlags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(title)
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(pending)
            .build()
    }
}
