package com.fairyteam.fairyflasherx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps long USB OTG flashes, sideloads, and payload extractions alive in the background with a
 * partial CPU WakeLock and renders a pure non-music **Flashing Progress** Dynamic Island / Live
 * Update notification:
 *
 * - **Android 16+ (API 36+) Live Updates:** Uses native [Notification.ProgressStyle] with a
 *   flashing-bolt tracker icon, `setRequestPromotedOngoing(true)`, and `setShortCriticalText` so
 *   Pixel, Samsung One UI 8 Now Bar, OnePlus OxygenOS 16 Live Alerts, OPPO ColorOS 16 Fluid Cloud,
 *   and HyperOS 3 render a genuine flashing progress capsule (never a music player).
 * - **Xiaomi HyperOS 2/3 Super Island:** Attaches `miui.focus.param` + `miui.focus.pics` +
 *   `miui.focus.actions` via [HyperIslandPayload] for a circular flashing ring & progress bar card.
 * - **Android 8–15 fallback:** Clean silent [Notification.CATEGORY_PROGRESS] ongoing flashing
 *   progress bar notification with exact active partition, %, speed, ETA, and Stop action.
 *
 * Uses regular [Context.startService] from the foreground Activity and promotes itself via
 * [ServiceCompat.startForeground] only while [active] is true, preventing Android's
 * `ForegroundServiceDidNotStartInTimeException`.
 */
class FlashForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var badgeBitmap: Bitmap? = null
    private var badgeIcon: Icon? = null
    private var isFirstNotification = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel(this)
        try {
            val d = ContextCompat.getDrawable(this, R.drawable.ic_island_flash_badge)
            if (d != null) {
                val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                d.setBounds(0, 0, 128, 128)
                d.draw(canvas)
                badgeBitmap = bmp
                badgeIcon = Icon.createWithBitmap(bmp)
            }
        } catch (_: Throwable) {
        }
        if (badgeIcon == null) {
            try {
                badgeIcon = Icon.createWithResource(this, R.drawable.ic_stat_flash)
            } catch (_: Throwable) {
            }
        }
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FairyFlasherX:FlashOp")
            wl.setReferenceCounted(false)
            wl.acquire(60L * 60_000L) // 1 hour safety ceiling
            wakeLock = wl
        } catch (_: Throwable) {
        }
    }

    private fun buildActiveNotification(title: String, label: String, progress: Float): Notification {
        val first = isFirstNotification
        isFirstNotification = false
        return buildFlashingNotification(
            ctx = this,
            title = title,
            label = label,
            progress = progress,
            badgeBitmap = badgeBitmap,
            badgeIcon = badgeIcon,
            firstFloat = first
        )
    }

    internal fun refreshNotification(title: String, label: String, progress: Float) {
        if (!active || !running) return
        try {
            val notif = buildActiveNotification(title, label, progress)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, notif)
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            handleStopSignal()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!active) {
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Fairy Flasher X"
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Preparing USB OTG..."
        val progress = intent?.getFloatExtra(EXTRA_PROGRESS, -1f) ?: -1f
        try {
            val notif = buildActiveNotification(title, label, progress)
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
            running = true
        } catch (_: Throwable) {
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        if (instance === this) instance = null
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeLock = null
        badgeIcon = null
        badgeBitmap = null
        super.onDestroy()
    }

    companion object {
        private const val LEGACY_CHANNEL_ID = "fairy_flash_ops"
        private const val CHANNEL_ID = "fairy_flash_live"
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val NOTIF_ID = 4101
        private const val ACCENT_CYAN = 0xFF00C2FF.toInt()
        const val ACTION_STOP = "com.fairyteam.fairyflasherx.ACTION_STOP_OP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_PROGRESS = "progress"

        private val main = Handler(Looper.getMainLooper())

        @Volatile
        private var instance: FlashForegroundService? = null

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        private var active = false

        @Volatile
        private var running = false

        @Volatile
        private var lastUpdateMs = 0L

        private fun handleStopSignal() {
            onStopRequested?.invoke()
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    try {
                        nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
                    } catch (_: Throwable) {
                    }
                    if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                        // IMPORTANCE_DEFAULT (silent, no vibration) qualifies for Android 16
                        // Live Updates promotion and HyperOS Super Island Focus Notifications.
                        val ch = NotificationChannel(
                            CHANNEL_ID,
                            "Live Flashing Progress",
                            NotificationManager.IMPORTANCE_DEFAULT
                        ).apply {
                            description = "Shows live ROM & partition flashing progress in notifications and your phone's Dynamic Island / Live Updates."
                            setSound(null, null)
                            enableVibration(false)
                            enableLights(false)
                            setShowBadge(false)
                            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        }
                        nm.createNotificationChannel(ch)
                    }
                } catch (_: Throwable) {
                }
            }
        }

        private fun openAppIntent(ctx: Context): PendingIntent {
            val openIntent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                ctx, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        private fun stopOpIntent(ctx: Context): PendingIntent {
            val stopIntent = Intent(ctx, MainActivity::class.java).apply {
                action = ACTION_STOP
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                ctx, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        /**
         * Builds a pure non-music **Flashing Progress** notification with:
         * - Android 16+ (API 36+) [Notification.ProgressStyle] + Live Updates promotion
         * - Xiaomi HyperOS Super Island circular/linear flashing progress extras
         * - Clean silent [Notification.CATEGORY_PROGRESS] progress bar fallback on Android 8–15
         */
        private fun buildFlashingNotification(
            ctx: Context,
            title: String,
            label: String,
            progress: Float,
            badgeBitmap: Bitmap?,
            badgeIcon: Icon?,
            firstFloat: Boolean
        ): Notification {
            val pct = if (progress in 0f..1f) (progress * 100f).toInt().coerceIn(0, 100) else -1
            val cleanTitle = title.ifBlank { "Fairy Flasher X" }
            val displayTitle = if (pct >= 0) "$cleanTitle • $pct%" else cleanTitle
            val displaySub = label.ifBlank { "USB OTG flashing — do not unplug" }

            val stopAction = Notification.Action.Builder(
                Icon.createWithResource(ctx, android.R.drawable.ic_menu_close_clear_cancel),
                "Stop",
                stopOpIntent(ctx)
            ).build()

            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_flash)
                .setColor(ACCENT_CYAN)
                .setSubText("USB OTG Flasher")
                .setContentTitle(displayTitle)
                .setContentText(displaySub)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openAppIntent(ctx))
                .addAction(stopAction)

            if (badgeBitmap != null) {
                builder.setLargeIcon(badgeBitmap)
            }

            if (Build.VERSION.SDK_INT >= 36) {
                // Android 16+ Official Live Updates: genuine non-music flashing progress pill & bar
                applyAndroid16ProgressLiveUpdate(ctx, builder, pct)
            } else {
                if (pct >= 0) {
                    builder.setProgress(100, pct, false)
                } else {
                    builder.setProgress(0, 0, true)
                }
            }

            // Xiaomi HyperOS 2 / HyperOS 3 Super Island native progress capsule
            if (HyperIslandPayload.isHyperOsDevice()) {
                try {
                    val icon = badgeIcon ?: Icon.createWithResource(ctx, R.drawable.ic_stat_flash)
                    builder.addExtras(
                        HyperIslandPayload.buildExtras(
                            title = cleanTitle,
                            subtitle = displaySub,
                            percent = pct,
                            flashIcon = icon,
                            stopAction = stopAction,
                            firstFloat = firstFloat
                        )
                    )
                } catch (_: Throwable) {
                }
            }

            return builder.build()
        }

        @RequiresApi(36)
        private fun applyAndroid16ProgressLiveUpdate(
            ctx: Context,
            builder: Notification.Builder,
            pct: Int
        ) {
            if (Build.VERSION.SDK_INT < 36) return
            try {
                val style = Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgressTrackerIcon(Icon.createWithResource(ctx, R.drawable.ic_stat_flash))
                if (pct >= 0) {
                    style.addProgressSegment(
                        Notification.ProgressStyle.Segment(100).setColor(ACCENT_CYAN)
                    )
                    style.setProgress(pct.coerceIn(0, 100))
                } else {
                    style.setProgressIndeterminate(true)
                }
                builder.setStyle(style)
                builder.setShortCriticalText(if (pct >= 0) "$pct%" else "Flash")
                builder.addExtras(
                    Bundle().apply {
                        putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    }
                )
                try {
                    builder.javaClass
                        .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                        .invoke(builder, true)
                } catch (_: Throwable) {
                }
            } catch (_: Throwable) {
                // Graceful fallback to standard progress bar if an OEM strips API 36 methods
                if (pct >= 0) {
                    builder.setProgress(100, pct, false)
                } else {
                    builder.setProgress(0, 0, true)
                }
            }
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
            if (progress in 0f..0.99f && now - lastUpdateMs < 400L) return
            lastUpdateMs = now
            val svc = instance
            if (svc != null) {
                main.post { svc.refreshNotification(title, label, progress) }
            } else {
                try {
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(
                        NOTIF_ID,
                        buildFlashingNotification(
                            ctx = ctx,
                            title = title,
                            label = label,
                            progress = progress,
                            badgeBitmap = null,
                            badgeIcon = null,
                            firstFloat = false
                        )
                    )
                } catch (_: Throwable) {
                }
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
