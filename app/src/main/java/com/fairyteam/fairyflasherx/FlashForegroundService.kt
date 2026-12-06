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

/**
 * Keeps long USB OTG flashes, sideloads, and payload extractions alive in the background with a
 * partial CPU WakeLock and a persistent progress notification (with a Stop button).
 *
 * Uses regular [Context.startService] from the foreground Activity and promotes itself via
 * [ServiceCompat.startForeground] only while [active] is true, completely preventing Android's
 * `ForegroundServiceDidNotStartInTimeException` if an operation finishes or fails immediately.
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
        } catch (_: Throwable) {
            // ignore if WakeLock unavailable
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            onStopRequested?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        // If the operation already completed or failed before onStartCommand ran, exit cleanly.
        if (!active) {
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Fairy Flasher X"
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Running..."
        val progress = intent?.getFloatExtra(EXTRA_PROGRESS, -1f) ?: -1f
        try {
            val notif = buildNotification(this, title, label, progress)
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
            running = true
        } catch (_: Throwable) {
            // Fall back gracefully without crashing if OEM/OS restricts FGS promotion.
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "fairy_flash_ops"
        private const val NOTIF_ID = 4101
        const val ACTION_STOP = "com.fairyteam.fairyflasherx.ACTION_STOP_OP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_PROGRESS = "progress"

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        private var active = false

        @Volatile
        private var running = false

        @Volatile
        private var lastUpdateMs = 0L

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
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
                } catch (_: Throwable) {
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
            // Route Stop through MainActivity (singleTask) so Android 8+ never blocks background service intents.
            val stopIntent = Intent(ctx, MainActivity::class.java).apply {
                action = ACTION_STOP
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val stopPi = PendingIntent.getActivity(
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
                active = true
                lastUpdateMs = 0L
                val i = Intent(ctx, FlashForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_LABEL, label)
                    .putExtra(EXTRA_PROGRESS, -1f)
                ctx.startService(i)
            } catch (_: Throwable) {
                active = false
            }
        }

        fun update(ctx: Context, title: String, label: String, progress: Float) {
            if (!active || !running) return
            val now = System.currentTimeMillis()
            if (progress in 0f..0.99f && now - lastUpdateMs < 500L) return
            lastUpdateMs = now
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotification(ctx, title, label, progress))
            } catch (_: Throwable) {
                // ignore notification permission errors
            }
        }

        fun stop(ctx: Context) {
            active = false
            running = false
            try {
                ctx.stopService(Intent(ctx, FlashForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
