package com.fairyteam.fairyflasherx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps long USB OTG flashes, sideloads, and payload extractions alive in the background with a
 * partial CPU WakeLock and a persistent progress notification (with a Stop button).
 */
class FlashForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FairyFlasherX:FlashOp")
            wl.setReferenceCounted(false)
            wl.acquire(60L * 60_000L) // 1 hour safety ceiling
            wakeLock = wl
        } catch (e: Exception) {
            // ignore if WakeLock unavailable
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            onStopRequested?.invoke()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Fairy Flasher X"
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Running..."
        val progress = intent?.getFloatExtra(EXTRA_PROGRESS, -1f) ?: -1f
        val notif = buildNotification(this, title, label, progress)
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
            running = true
        } catch (e: Exception) {
            // Android 12+ may restrict starting FGS if app was already backgrounded
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
        }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "fairy_flash_ops"
        private const val NOTIF_ID = 4101
        private const val ACTION_STOP = "com.fairyteam.fairyflasherx.ACTION_STOP_OP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_PROGRESS = "progress"

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        private var running = false

        @Volatile
        private var lastUpdateMs = 0L

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        "Flashing & Transfer Progress",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Keeps USB flashes, sideloads and extractions alive while running."
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(ch)
                }
            }
        }

        private fun buildNotification(ctx: Context, title: String, label: String, progress: Float): Notification {
            val openIntent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPi = PendingIntent.getActivity(
                ctx, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val stopIntent = Intent(ctx, FlashForegroundService::class.java).setAction(ACTION_STOP)
            val stopPi = PendingIntent.getService(
                ctx, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(label.ifEmpty { "Do not unplug the USB cable" })
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            if (progress in 0f..1f) {
                builder.setProgress(100, (progress * 100f).toInt().coerceIn(0, 100), false)
            } else {
                builder.setProgress(0, 0, true)
            }
            return builder.build()
        }

        fun start(ctx: Context, title: String, label: String = "") {
            try {
                lastUpdateMs = 0L
                val i = Intent(ctx, FlashForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_LABEL, label)
                    .putExtra(EXTRA_PROGRESS, -1f)
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                // ignore if background start is disallowed
            }
        }

        fun update(ctx: Context, title: String, label: String, progress: Float) {
            if (!running) return
            val now = System.currentTimeMillis()
            if (progress in 0f..0.99f && now - lastUpdateMs < 500L) return
            lastUpdateMs = now
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(ctx, title, label, progress))
            } catch (e: Exception) {
                // ignore notification permission errors
            }
        }

        fun stop(ctx: Context) {
            running = false
            try {
                ctx.stopService(Intent(ctx, FlashForegroundService::class.java))
            } catch (e: Exception) {
            }
        }
    }
}
