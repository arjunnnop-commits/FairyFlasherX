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
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale

/**
 * Keeps long USB OTG flashes, sideloads, and payload extractions alive in the background with a
 * partial CPU WakeLock and integrates with the phone's built-in Dynamic Island / Live Alerts /
 * Now Bar / Media Capsule via a silent MediaSession + MediaStyle notification (plus Android 16+
 * Live Updates promotion when supported).
 *
 * Uses regular [Context.startService] from the foreground Activity and promotes itself via
 * [ServiceCompat.startForeground] only while [active] is true, preventing Android's
 * `ForegroundServiceDidNotStartInTimeException`.
 */
class FlashForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaSession: MediaSession? = null
    private var islandArt: Bitmap? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel(this)
        try {
            val raw = BitmapFactory.decodeResource(resources, R.drawable.mavis_portrait)
            if (raw != null) {
                islandArt = Bitmap.createScaledBitmap(raw, 256, 256, true)
            }
        } catch (_: Throwable) {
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

    private fun ensureMediaSession(): MediaSession? {
        if (!isNativeIslandEnabled(this)) {
            releaseMediaSession()
            return null
        }
        val existing = mediaSession
        if (existing != null) return existing
        return try {
            MediaSession(this, "FairyFlasherXIsland").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onStop() {
                        handleStopSignal()
                    }

                    override fun onPause() {
                        handleStopSignal()
                    }
                })
                isActive = true
                mediaSession = this
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun updateMediaSession(session: MediaSession, title: String, label: String, progress: Float) {
        try {
            val pct = if (progress in 0f..1f) (progress * 100f).toInt().coerceIn(0, 100) else -1
            val islandTitle = if (pct >= 0) "$title • $pct%" else title
            val islandSub = label.ifBlank { "Flashing over USB OTG — do not unplug" }

            val metaBuilder = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, islandTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, islandTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, islandSub)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, islandSub)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Fairy Flasher X")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, PROGRESS_DURATION_MS)
            islandArt?.let { bmp ->
                metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bmp)
                metaBuilder.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, bmp)
            }
            session.setMetadata(metaBuilder.build())

            val posMs = if (progress in 0f..1f) {
                (progress * PROGRESS_DURATION_MS).toLong().coerceIn(0L, PROGRESS_DURATION_MS)
            } else {
                0L
            }
            // Speed = 0f so the phone's Dynamic Island progress bar only moves with real flash progress.
            val pb = PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, posMs, 0f)
                .setActions(PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE)
                .build()
            session.setPlaybackState(pb)
            if (!session.isActive) session.isActive = true
        } catch (_: Throwable) {
        }
    }

    private fun releaseMediaSession() {
        val s = mediaSession
        mediaSession = null
        if (s != null) {
            try {
                s.setPlaybackState(
                    PlaybackState.Builder()
                        .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                        .build()
                )
            } catch (_: Throwable) {
            }
            try {
                s.isActive = false
            } catch (_: Throwable) {
            }
            try {
                s.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun buildActiveNotification(title: String, label: String, progress: Float): Notification {
        val session = ensureMediaSession()
        if (session != null) {
            updateMediaSession(session, title, label, progress)
            return buildNativeIslandNotification(this, session, title, label, progress, islandArt)
        }
        return buildStandardNotification(this, title, label, progress)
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
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Running..."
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
            releaseMediaSession()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        if (instance === this) instance = null
        releaseMediaSession()
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeLock = null
        islandArt = null
        super.onDestroy()
    }

    companion object {
        private const val PREFS_NAME = "fairy_prefs"
        private const val PREF_NATIVE_ISLAND = "native_island_enabled"
        private const val CHANNEL_ID = "fairy_flash_ops"
        private const val NOTIF_ID = 4101
        private const val PROGRESS_DURATION_MS = 100_000L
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
        private var previewActive = false

        @Volatile
        private var lastUpdateMs = 0L

        private var previewRunnable: Runnable? = null

        fun isNativeIslandEnabled(ctx: Context): Boolean {
            return try {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(PREF_NATIVE_ISLAND, true)
            } catch (_: Throwable) {
                true
            }
        }

        fun setNativeIslandEnabled(ctx: Context, enabled: Boolean) {
            try {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_NATIVE_ISLAND, enabled).apply()
            } catch (_: Throwable) {
            }
            if (!enabled && previewActive) {
                stopPreview(ctx)
            }
        }

        private fun handleStopSignal() {
            if (previewActive) {
                previewActive = false
                previewRunnable?.let { main.removeCallbacks(it) }
                previewRunnable = null
                active = false
                running = false
                instance?.stopSelf()
            } else {
                onStopRequested?.invoke()
            }
        }

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                        val ch = NotificationChannel(
                            CHANNEL_ID,
                            "Flashing & Dynamic Island",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply {
                            description = "Shows live flashing progress in notifications and your phone's built-in Dynamic Island."
                            setShowBadge(false)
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
         * Builds a native MediaStyle notification linked to our silent [MediaSession], which
         * Android OEM Dynamic Islands (HyperOS, OxygenOS Live Alerts, Realme Mini Capsule,
         * Samsung Now Bar, Pixel) display directly in the phone's built-in island.
         */
        private fun buildNativeIslandNotification(
            ctx: Context,
            session: MediaSession,
            title: String,
            label: String,
            progress: Float,
            art: Bitmap?
        ): Notification {
            val pct = if (progress in 0f..1f) (progress * 100f).toInt().coerceIn(0, 100) else -1
            val displayTitle = if (pct >= 0) "$title • $pct%" else title
            val displaySub = label.ifEmpty { "Do not unplug the USB cable" }

            val stopAction = Notification.Action.Builder(
                Icon.createWithResource(ctx, android.R.drawable.ic_menu_close_clear_cancel),
                "Stop",
                stopOpIntent(ctx)
            ).build()

            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(displayTitle)
                .setContentText(displaySub)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openAppIntent(ctx))
                .addAction(stopAction)
                .setStyle(
                    Notification.MediaStyle()
                        .setMediaSession(session.sessionToken)
                        .setShowActionsInCompactView(0)
                )

            if (art != null) {
                builder.setLargeIcon(art)
            }
            if (pct >= 0) {
                builder.setProgress(100, pct, false)
            } else {
                builder.setProgress(0, 0, true)
            }

            // Android 16+ (API 36+) Live Updates promotion via safe reflection
            applyAndroid16LiveUpdate(builder, if (pct >= 0) "$pct%" else "Flash")
            return builder.build()
        }

        private fun buildStandardNotification(ctx: Context, title: String, label: String, progress: Float): Notification {
            val pct = if (progress in 0f..1f) (progress * 100f).toInt().coerceIn(0, 100) else -1
            val builder = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(if (pct >= 0) "$title • $pct%" else title)
                .setContentText(label.ifEmpty { "Do not unplug the USB cable" })
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(openAppIntent(ctx))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopOpIntent(ctx))
            if (pct >= 0) {
                builder.setProgress(100, pct, false)
            } else {
                builder.setProgress(0, 0, true)
            }
            return builder.build()
        }

        private fun applyAndroid16LiveUpdate(builder: Notification.Builder, shortText: String) {
            if (Build.VERSION.SDK_INT < 36) return
            try {
                builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(builder, true)
                builder.javaClass.getMethod("setShortCriticalText", String::class.java)
                    .invoke(builder, shortText)
            } catch (_: Throwable) {
            }
        }

        fun start(ctx: Context, title: String, label: String = "") {
            stopPreview(ctx)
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
                    nm.notify(NOTIF_ID, buildStandardNotification(ctx, title, label, progress))
                } catch (_: Throwable) {
                }
            }
        }

        fun stop(ctx: Context) {
            previewActive = false
            previewRunnable?.let { main.removeCallbacks(it) }
            previewRunnable = null
            active = false
            running = false
            try {
                ctx.stopService(Intent(ctx, FlashForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }

        /**
         * Runs a 12-second simulated flash inside the phone's native Dynamic Island so the user
         * can press Home and verify how live flashing looks in their phone's built-in island.
         */
        fun startPreview(ctx: Context) {
            val appCtx = ctx.applicationContext
            stopPreview(appCtx)
            setNativeIslandEnabled(appCtx, true)
            previewActive = true
            try {
                active = true
                lastUpdateMs = 0L
                val i = Intent(appCtx, FlashForegroundService::class.java)
                    .putExtra(EXTRA_TITLE, "Flashing super_a")
                    .putExtra(EXTRA_LABEL, "super.img • 36.4 MB/s • 12s left")
                    .putExtra(EXTRA_PROGRESS, 0.05f)
                appCtx.startService(i)
            } catch (_: Throwable) {
                previewActive = false
                active = false
                return
            }
            val startMs = System.currentTimeMillis()
            val totalMs = 12_000L
            val tick = object : Runnable {
                override fun run() {
                    if (!previewActive) return
                    val elapsed = System.currentTimeMillis() - startMs
                    val frac = (elapsed.toFloat() / totalMs).coerceIn(0f, 1f)
                    val rem = (((1f - frac) * 12f).toInt()).coerceAtLeast(1)
                    val spd = 34.5f + frac * 4.8f
                    val lbl = if (frac < 1f) {
                        String.format(Locale.US, "super.img • %.1f MB/s • %ds left", spd, rem)
                    } else {
                        "Flash complete — safe to unplug"
                    }
                    val t = if (frac < 1f) "Flashing super_a" else "Flash Complete"
                    instance?.refreshNotification(t, lbl, frac)
                    if (frac < 1f) {
                        main.postDelayed(this, 450L)
                    } else {
                        main.postDelayed({ if (previewActive) stop(appCtx) }, 2000L)
                    }
                }
            }
            previewRunnable = tick
            main.postDelayed(tick, 450L)
        }

        fun stopPreview(ctx: Context) {
            if (!previewActive) return
            stop(ctx)
        }
    }
}
