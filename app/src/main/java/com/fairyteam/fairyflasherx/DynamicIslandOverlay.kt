package com.fairyteam.fairyflasherx

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.compose.ui.graphics.toArgb
import com.fairyteam.fairyflasherx.ui.Palettes
import kotlin.math.abs

/**
 * Floating Liquid Glass Dynamic Island overlay shown at the top-center of the screen whenever
 * an operation is running while the app is in the background (or during a user-triggered preview).
 *
 * Pure hardware-accelerated Canvas View inside WindowManager (TYPE_APPLICATION_OVERLAY) — zero
 * Compose lifecycle dependencies, zero crash risk on OEM ROMs, smooth spring expand/collapse,
 * and automatic theme sync with the selected FairyPalette.
 */
object DynamicIslandOverlay {

    private const val PREFS_NAME = "fairy_prefs"
    private const val PREF_ENABLED = "dynamic_island_enabled"

    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: LiquidIslandView? = null
    private var lp: WindowManager.LayoutParams? = null

    @Volatile private var appInForeground = true
    @Volatile private var opActive = false
    @Volatile private var previewActive = false
    @Volatile private var currentTitle = ""
    @Volatile private var currentLabel = ""
    @Volatile private var currentProgress = -1f
    @Volatile var onStopRequested: (() -> Unit)? = null

    private var previewRunnable: Runnable? = null
    private var hideRunnable: Runnable? = null

    fun canDraw(ctx: Context): Boolean {
        return try {
            Settings.canDrawOverlays(ctx)
        } catch (_: Throwable) {
            false
        }
    }

    fun isEnabled(ctx: Context): Boolean {
        return try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_ENABLED, true)
        } catch (_: Throwable) {
            true
        }
    }

    fun setEnabled(ctx: Context, enabled: Boolean) {
        try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_ENABLED, enabled).apply()
        } catch (_: Throwable) {
        }
        if (!enabled) {
            stopPreview(ctx)
            hideNow()
        } else {
            syncVisibility(ctx.applicationContext)
        }
    }

    /** Opens Android's "Display over other apps" permission screen for this app safely. */
    fun openOverlayPermissionSettings(ctx: Context): Boolean {
        val uris = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        )
        for (i in uris) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }

    fun setAppInForeground(ctx: Context, foreground: Boolean) {
        appInForeground = foreground
        if (foreground && !previewActive) {
            main.post { hideNow() }
        } else if (!foreground && opActive) {
            main.post { syncVisibility(ctx.applicationContext) }
        }
    }

    fun onOperationStart(ctx: Context, title: String, label: String = "") {
        val appCtx = ctx.applicationContext
        stopPreview(appCtx)
        opActive = true
        currentTitle = title
        currentLabel = label
        currentProgress = -1f
        main.post {
            hideRunnable?.let { main.removeCallbacks(it) }
            hideRunnable = null
            syncVisibility(appCtx)
        }
    }

    fun onOperationUpdate(ctx: Context, title: String, label: String, progress: Float) {
        if (!opActive) return
        currentTitle = title
        currentLabel = label
        currentProgress = progress
        val appCtx = ctx.applicationContext
        main.post {
            val v = view
            if (v != null) {
                v.updateData(title, label, progress, isDone = false)
            } else if (!appInForeground) {
                syncVisibility(appCtx)
            }
        }
    }

    fun onOperationEnd(ctx: Context, success: Boolean, finalLabel: String = "") {
        opActive = false
        main.post {
            val v = view
            if (v != null && !appInForeground) {
                v.updateData(
                    if (success) "Flash Complete" else "Operation Finished",
                    finalLabel.ifEmpty { if (success) "Done — safe to unplug" else "Open app to view log" },
                    if (success) 1f else -1f,
                    isDone = success
                )
                val r = Runnable { hideNow() }
                hideRunnable?.let { main.removeCallbacks(it) }
                hideRunnable = r
                main.postDelayed(r, 2200L)
            } else {
                hideNow()
            }
        }
    }

    /** Runs a 9-second simulated Liquid Dynamic Island flash preview so the user can test it anytime. */
    fun startPreview(ctx: Context) {
        val appCtx = ctx.applicationContext
        if (!canDraw(appCtx)) {
            openOverlayPermissionSettings(appCtx)
            return
        }
        stopPreview(appCtx)
        previewActive = true
        main.post {
            showOrUpdate(appCtx, "Flashing super_a", "super.img  •  36.4 MB/s  •  18s left", 0.04f, false)
            view?.setExpanded(false)
            val startMs = System.currentTimeMillis()
            val durationMs = 8500L
            val tick = object : Runnable {
                override fun run() {
                    if (!previewActive) return
                    val elapsed = System.currentTimeMillis() - startMs
                    val frac = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
                    val remainSec = (((1f - frac) * 18f).toInt()).coerceAtLeast(1)
                    val speed = 34.2f + (frac * 5.4f)
                    val lbl = if (frac < 1f) {
                        String.format(java.util.Locale.US, "super.img  •  %.1f MB/s  •  %ds left", speed, remainSec)
                    } else {
                        "super.img flashed cleanly!"
                    }
                    view?.updateData(
                        if (frac < 1f) "Flashing super_a" else "Flash Complete",
                        lbl,
                        frac,
                        isDone = frac >= 1f
                    )
                    if (frac < 1f) {
                        main.postDelayed(this, 80L)
                    } else {
                        val doneHide = Runnable {
                            previewActive = false
                            if (!opActive) hideNow()
                        }
                        hideRunnable = doneHide
                        main.postDelayed(doneHide, 1600L)
                    }
                }
            }
            previewRunnable = tick
            main.postDelayed(tick, 90L)
        }
    }

    fun stopPreview(ctx: Context) {
        previewActive = false
        previewRunnable?.let { main.removeCallbacks(it) }
        previewRunnable = null
        if (!opActive) main.post { hideNow() }
    }

    fun refreshThemeIfVisible(ctx: Context) {
        val appCtx = ctx.applicationContext
        main.post { view?.refreshTheme(appCtx) }
    }

    private fun syncVisibility(appCtx: Context) {
        if (!opActive && !previewActive) {
            hideNow()
            return
        }
        if (!previewActive && (appInForeground || !isEnabled(appCtx))) {
            hideNow()
            return
        }
        if (!canDraw(appCtx)) return
        showOrUpdate(appCtx, currentTitle, currentLabel, currentProgress, false)
    }

    private fun showOrUpdate(appCtx: Context, title: String, label: String, progress: Float, isDone: Boolean) {
        val existing = view
        if (existing != null) {
            existing.refreshTheme(appCtx)
            existing.updateData(title, label, progress, isDone)
            return
        }
        try {
            val manager = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val d = appCtx.resources.displayMetrics.density
            val islandView = LiquidIslandView(
                appCtx,
                onOpenApp = {
                    try {
                        val i = Intent(appCtx, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                        appCtx.startActivity(i)
                    } catch (_: Throwable) {
                    }
                },
                onStop = {
                    if (previewActive) {
                        stopPreview(appCtx)
                    } else {
                        onStopRequested?.invoke()
                    }
                },
                onSizeChanged = { wPx, hPx ->
                    val params = lp ?: return@LiquidIslandView
                    if (params.width != wPx || params.height != hPx) {
                        params.width = wPx
                        params.height = hPx
                        try {
                            wm?.updateViewLayout(view, params)
                        } catch (_: Throwable) {
                        }
                    }
                }
            )
            islandView.refreshTheme(appCtx)
            islandView.updateData(title, label, progress, isDone)

            val topMargin = (6f * d).toInt()
            val params = WindowManager.LayoutParams(
                islandView.targetWidthPx(),
                islandView.targetHeightPx(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = topMargin
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            manager.addView(islandView, params)
            wm = manager
            lp = params
            view = islandView
            islandView.animatePopIn()
        } catch (_: Throwable) {
            view = null
            lp = null
        }
    }

    private fun hideNow() {
        hideRunnable?.let { main.removeCallbacks(it) }
        hideRunnable = null
        val v = view ?: return
        view = null
        lp = null
        v.releaseAnimators()
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
            try {
                wm?.removeView(v)
            } catch (_: Throwable) {
            }
        }
    }

    // ========================================================================= Liquid Glass Island View

    private class LiquidIslandView(
        context: Context,
        private val onOpenApp: () -> Unit,
        private val onStop: () -> Unit,
        private val onSizeChanged: (Int, Int) -> Unit
    ) : View(context) {

        private val d = resources.displayMetrics.density
        private fun dp(v: Float): Float = v * d

        // Dimensions (compact pill vs expanded Liquid Glass island card)
        private val compactW = dp(224f)
        private val compactH = dp(40f)
        private val expandedW = dp(336f)
        private val expandedH = dp(138f)
        private val shadowPad = dp(14f)

        private var expanded = false
        private var morph = 0f // 0 = compact pill, 1 = expanded card
        private var popScale = 1f
        private var shimmerT = 0f
        private var spinAngle = 0f

        private var titleText = "Fairy Flasher X"
        private var labelText = "Running..."
        private var progress = -1f
        private var done = false

        // Theme colors synced from FairyPalette
        private var darkTheme = false
        private var accentColor = 0xFF6967F5.toInt()
        private var accent2Color = 0xFFF18BEA.toInt()
        private var cyanColor = 0xFF69E6E4.toInt()
        private var greenColor = 0xFF20A879.toInt()
        private var glassTop = 0xE8F3F7FF.toInt()
        private var glassMid = 0xDCE6F2FF.toInt()
        private var glassBottom = 0xE6FFFFFF.toInt()
        private var inkColor = 0xFF17223D.toInt()
        private var mutedColor = 0xFF5D6A88.toInt()

        private val emblemBmp: Bitmap? = try {
            val raw = BitmapFactory.decodeResource(resources, R.drawable.mavis_portrait)
            if (raw != null) Bitmap.createScaledBitmap(raw, (dp(36f)).toInt().coerceAtLeast(36), (dp(36f)).toInt().coerceAtLeast(36), true)
            else null
        } catch (_: Throwable) {
            null
        }

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ringBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val ringFgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val btnBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = dp(12.5f)
        }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(11f)
        }
        private val pctPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = dp(11.5f)
            textAlign = Paint.Align.CENTER
        }
        private val btnTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = dp(12f)
            textAlign = Paint.Align.CENTER
        }

        private val pillRect = RectF()
        private val openBtnRect = RectF()
        private val stopBtnRect = RectF()
        private val clipPath = Path()

        private var morphAnim: ValueAnimator? = null
        private var popAnim: ValueAnimator? = null
        private val loopAnim: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                shimmerT = it.animatedValue as Float
                spinAngle = (shimmerT * 360f) % 360f
                invalidate()
            }
            start()
        }

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        fun targetWidthPx(): Int = ((if (expanded) expandedW else compactW) + shadowPad * 2f).toInt()
        fun targetHeightPx(): Int = ((if (expanded) expandedH else compactH) + shadowPad * 2f).toInt()

        fun refreshTheme(ctx: Context) {
            val id = try {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString("theme", "liquid")
            } catch (_: Throwable) {
                "liquid"
            }
            val pal = Palettes.byId(id)
            darkTheme = pal.dark
            accentColor = pal.accent.toArgb()
            accent2Color = pal.accent2.toArgb()
            if (darkTheme) {
                glassTop = blendAlpha(pal.dialog.toArgb(), 0xE6)
                glassMid = blendAlpha(pal.bg.first().toArgb(), 0xDC)
                glassBottom = blendAlpha(pal.dialog.toArgb(), 0xEC)
                inkColor = pal.ink.toArgb()
                mutedColor = pal.muted.toArgb()
            } else {
                // Classic Liquid Glass bright frosted translucent pill!
                glassTop = 0xEEF7FAFF.toInt()
                glassMid = 0xE4E9F3FF.toInt()
                glassBottom = 0xECFBF3FA.toInt()
                inkColor = pal.ink.toArgb()
                mutedColor = pal.muted.toArgb()
            }
            invalidate()
        }

        private fun blendAlpha(argb: Int, alphaByte: Int): Int {
            return (argb and 0x00FFFFFF) or ((alphaByte and 0xFF) shl 24)
        }

        fun updateData(title: String, label: String, prog: Float, isDone: Boolean) {
            titleText = title.ifBlank { "Fairy Flasher X" }
            labelText = label
            progress = prog
            done = isDone
            invalidate()
        }

        fun animatePopIn() {
            popAnim?.cancel()
            popAnim = ValueAnimator.ofFloat(0.65f, 1f).apply {
                duration = 380L
                interpolator = OvershootInterpolator(1.35f)
                addUpdateListener {
                    popScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun setExpanded(wantExpanded: Boolean) {
            if (expanded == wantExpanded) return
            expanded = wantExpanded
            if (expanded) {
                // Grow window immediately so overshoot animation never clips
                onSizeChanged(targetWidthPx(), targetHeightPx())
            }
            morphAnim?.cancel()
            morphAnim = ValueAnimator.ofFloat(morph, if (expanded) 1f else 0f).apply {
                duration = if (expanded) 340L else 260L
                interpolator = if (expanded) OvershootInterpolator(0.95f) else DecelerateInterpolator()
                addUpdateListener {
                    morph = (it.animatedValue as Float).coerceIn(0f, 1.05f)
                    if (!expanded && morph <= 0.02f) {
                        onSizeChanged(targetWidthPx(), targetHeightPx())
                    }
                    invalidate()
                }
                start()
            }
        }

        fun releaseAnimators() {
            loopAnim.cancel()
            morphAnim?.cancel()
            popAnim?.cancel()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                if (expanded) setExpanded(false)
                return false
            }
            val x = event.x
            val y = event.y
            if (!pillRect.contains(x, y)) {
                if (expanded && event.action == MotionEvent.ACTION_DOWN) setExpanded(false)
                return false
            }
            if (event.action == MotionEvent.ACTION_UP) {
                if (expanded && morph > 0.7f) {
                    if (openBtnRect.contains(x, y)) {
                        onOpenApp()
                        return true
                    }
                    if (stopBtnRect.contains(x, y)) {
                        onStop()
                        return true
                    }
                }
                setExpanded(!expanded)
                return true
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val m = morph.coerceIn(0f, 1f)
            val curW = compactW + (expandedW - compactW) * morph
            val curH = compactH + (expandedH - compactH) * morph
            val cx = width / 2f
            val top = shadowPad * 0.45f
            val left = cx - curW / 2f
            val right = cx + curW / 2f
            val bottom = top + curH
            val radius = (compactH / 2f) + (dp(26f) - compactH / 2f) * m

            pillRect.set(left, top, right, bottom)

            canvas.save()
            canvas.scale(popScale, popScale, cx, top + curH / 2f)

            // 1. Soft colored liquid ambient drop shadow
            shadowPaint.shader = RadialGradient(
                cx, top + curH * 0.56f, maxOf(curW, curH) * 0.58f,
                intArrayOf(blendAlpha(accentColor, if (darkTheme) 0x55 else 0x42), 0x00000000),
                floatArrayOf(0.35f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(
                left - dp(6f), top - dp(2f), right + dp(6f), bottom + dp(9f),
                radius + dp(6f), radius + dp(6f), shadowPaint
            )

            // 2. Frosted Liquid Glass body gradient
            bgPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(glassTop, glassMid, glassBottom),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, bgPaint)

            // 3. Liquid Glass diagonal sheen + traveling highlight + specular top rim
            canvas.save()
            clipPath.rewind()
            clipPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)

            val sheenAlpha = if (darkTheme) 0x1E else 0x66
            sheenPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(blendAlpha(0xFFFFFF, sheenAlpha), 0x00FFFFFF, blendAlpha(0xFFFFFF, sheenAlpha / 3)),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(pillRect, sheenPaint)

            // Subtle liquid light wave drifting across the top glass surface
            val waveX = left - curW * 0.2f + curW * 1.4f * shimmerT
            sheenPaint.shader = RadialGradient(
                waveX, top + curH * 0.15f, curW * 0.32f,
                intArrayOf(blendAlpha(0xFFFFFF, if (darkTheme) 0x26 else 0x70), 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(pillRect, sheenPaint)

            // Top specular highlight line (exact Liquid Glass signature!)
            val specLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = dp(1.5f)
                shader = LinearGradient(
                    left + curW * 0.12f, top, right - curW * 0.12f, top,
                    intArrayOf(0x00FFFFFF, blendAlpha(0xFFFFFF, if (darkTheme) 0x66 else 0xDD), 0x00FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawLine(left + curW * 0.14f, top + dp(1.2f), right - curW * 0.14f, top + dp(1.2f), specLine)

            // 4. Content: Compact Pill vs Expanded Card
            if (m < 0.55f) {
                drawCompactContent(canvas, left, top, curW, curH, 1f - (m / 0.55f))
            }
            if (m > 0.25f) {
                drawExpandedContent(canvas, left, top, curW, curH, ((m - 0.25f) / 0.75f).coerceIn(0f, 1f))
            }

            canvas.restore()

            // 5. Luminous Liquid Glass gradient border (White / Cyan / Accent2)
            borderPaint.strokeWidth = dp(1.25f)
            borderPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    if (darkTheme) blendAlpha(0xFFFFFF, 0x60) else 0xFFFFFFFF.toInt(),
                    blendAlpha(cyanColor, 0xB8),
                    blendAlpha(accent2Color, 0x95)
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, borderPaint)

            canvas.restore()
        }

        private fun drawCompactContent(canvas: Canvas, left: Float, top: Float, w: Float, h: Float, alphaFrac: Float) {
            val a = (alphaFrac * 255f).toInt().coerceIn(0, 255)
            val cy = top + h / 2f

            // Left circular emblem
            val iconSz = dp(24f)
            val ix = left + dp(9f)
            val iy = cy - iconSz / 2f
            drawEmblem(canvas, ix, iy, iconSz, a)

            // Right progress ring + percentage
            val ringR = dp(10.5f)
            val ringCx = left + w - dp(20f)
            drawProgressRing(canvas, ringCx, cy, ringR, a)

            val pctStr = if (done) "OK" else if (progress in 0f..1f) "${(progress * 100f).toInt()}%" else ""
            val rightLimit = if (pctStr.isNotEmpty()) {
                pctPaint.color = blendAlpha(if (done) greenColor else accentColor, a)
                pctPaint.textSize = dp(10.5f)
                pctPaint.textAlign = Paint.Align.RIGHT
                val pctX = ringCx - ringR - dp(6f)
                val pctY = cy - (pctPaint.descent() + pctPaint.ascent()) / 2f
                canvas.drawText(pctStr, pctX, pctY, pctPaint)
                pctX - pctPaint.measureText(pctStr) - dp(6f)
            } else {
                ringCx - ringR - dp(8f)
            }

            // Middle title (ellipsized cleanly)
            val tx = ix + iconSz + dp(8f)
            val availW = (rightLimit - tx).coerceAtLeast(dp(24f))
            titlePaint.color = blendAlpha(inkColor, a)
            titlePaint.textSize = dp(12f)
            val shortTitle = TextUtils.ellipsize(titleText, titlePaint, availW, TextUtils.TruncateAt.END).toString()
            val ty = cy - (titlePaint.descent() + titlePaint.ascent()) / 2f
            canvas.drawText(shortTitle, tx, ty, titlePaint)
        }

        private fun drawExpandedContent(canvas: Canvas, left: Float, top: Float, w: Float, h: Float, alphaFrac: Float) {
            val a = (alphaFrac * 255f).toInt().coerceIn(0, 255)
            val pad = dp(14f)

            // Top row: Emblem + Title + Live % badge
            val iconSz = dp(34f)
            val ix = left + pad
            val iy = top + pad
            drawEmblem(canvas, ix, iy, iconSz, a)

            val pctBadge = if (done) "DONE" else if (progress in 0f..1f) "${(progress * 100f).toInt()}%" else "..."
            pctPaint.textAlign = Paint.Align.RIGHT
            pctPaint.textSize = dp(13.5f)
            pctPaint.color = blendAlpha(if (done) greenColor else accentColor, a)
            val pctX = left + w - pad
            canvas.drawText(pctBadge, pctX, iy + dp(16f), pctPaint)

            val tx = ix + iconSz + dp(10f)
            val titleAvail = (pctX - pctPaint.measureText(pctBadge) - dp(10f) - tx).coerceAtLeast(dp(40f))
            titlePaint.color = blendAlpha(inkColor, a)
            titlePaint.textSize = dp(13.5f)
            val tEllip = TextUtils.ellipsize(titleText, titlePaint, titleAvail, TextUtils.TruncateAt.END).toString()
            canvas.drawText(tEllip, tx, iy + dp(14f), titlePaint)

            val subAvail = (left + w - pad - tx).coerceAtLeast(dp(40f))
            labelPaint.color = blendAlpha(mutedColor, a)
            labelPaint.textSize = dp(11f)
            val subText = labelText.ifBlank { "Keep USB OTG cable connected" }
            val sEllip = TextUtils.ellipsize(subText, labelPaint, subAvail, TextUtils.TruncateAt.END).toString()
            canvas.drawText(sEllip, tx, iy + dp(30f), labelPaint)

            // Middle row: Liquid Glass gradient progress bar with shimmer
            val barTop = iy + iconSz + dp(14f)
            val barH = dp(8f)
            val barLeft = left + pad
            val barRight = left + w - pad
            val barW = barRight - barLeft
            val barRect = RectF(barLeft, barTop, barRight, barTop + barH)

            barTrackPaint.color = blendAlpha(accentColor, (0x28 * alphaFrac).toInt())
            canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, barTrackPaint)

            if (progress in 0f..1f) {
                val fillW = maxOf(barH, barW * progress)
                val fillRect = RectF(barLeft, barTop, barLeft + fillW, barTop + barH)
                barFillPaint.shader = LinearGradient(
                    barLeft, barTop, barLeft + fillW, barTop,
                    intArrayOf(
                        blendAlpha(if (done) greenColor else cyanColor, a),
                        blendAlpha(if (done) greenColor else accentColor, a),
                        blendAlpha(if (done) greenColor else accent2Color, a)
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(fillRect, barH / 2f, barH / 2f, barFillPaint)
            } else {
                // Smooth liquid indeterminate slider
                val segW = barW * 0.34f
                val travel = (barW + segW) * shimmerT - segW
                val sx0 = (barLeft + travel).coerceIn(barLeft, barRight)
                val sx1 = (barLeft + travel + segW).coerceIn(barLeft, barRight)
                if (sx1 > sx0 + 2f) {
                    val indRect = RectF(sx0, barTop, sx1, barTop + barH)
                    barFillPaint.shader = LinearGradient(
                        sx0, barTop, sx1, barTop,
                        intArrayOf(blendAlpha(cyanColor, a), blendAlpha(accentColor, a), blendAlpha(accent2Color, a)),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRoundRect(indRect, barH / 2f, barH / 2f, barFillPaint)
                }
            }

            // Bottom row: Open App + Stop liquid glass action pills
            val btnTop = barTop + barH + dp(14f)
            val btnH = dp(34f)
            val gap = dp(10f)
            val halfW = (barW - gap) / 2f
            openBtnRect.set(barLeft, btnTop, barLeft + halfW, btnTop + btnH)
            stopBtnRect.set(barLeft + halfW + gap, btnTop, barRight, btnTop + btnH)

            drawActionPill(canvas, openBtnRect, "Open App", accentColor, a, filled = true)
            drawActionPill(canvas, stopBtnRect, if (done) "Dismiss" else "Stop", 0xFFFF4D6D.toInt(), a, filled = false)
        }

        private fun drawEmblem(canvas: Canvas, x: Float, y: Float, sz: Float, alphaByte: Int) {
            val bmp = emblemBmp
            val dst = RectF(x, y, x + sz, y + sz)
            if (bmp != null) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = alphaByte }
                canvas.drawBitmap(bmp, null, dst, p)
            } else {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blendAlpha(accentColor, alphaByte) }
                canvas.drawOval(dst, p)
            }
            borderPaint.strokeWidth = dp(1.2f)
            borderPaint.shader = LinearGradient(
                x, y, x, y + sz,
                intArrayOf(blendAlpha(0xFFF0BE, alphaByte), blendAlpha(accentColor, alphaByte)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawOval(dst, borderPaint)
        }

        private fun drawProgressRing(canvas: Canvas, cx: Float, cy: Float, r: Float, alphaByte: Int) {
            val rect = RectF(cx - r, cy - r, cx + r, cy + r)
            ringBgPaint.strokeWidth = dp(2.4f)
            ringBgPaint.color = blendAlpha(accentColor, (alphaByte * 0.22f).toInt())
            canvas.drawOval(rect, ringBgPaint)

            ringFgPaint.strokeWidth = dp(2.6f)
            ringFgPaint.color = blendAlpha(if (done) greenColor else accentColor, alphaByte)
            if (done) {
                canvas.drawArc(rect, -90f, 360f, false, ringFgPaint)
            } else if (progress in 0f..1f) {
                canvas.drawArc(rect, -90f, (360f * progress).coerceAtLeast(12f), false, ringFgPaint)
            } else {
                canvas.drawArc(rect, spinAngle - 90f, 110f, false, ringFgPaint)
            }
        }

        private fun drawActionPill(canvas: Canvas, rect: RectF, text: String, tint: Int, alphaByte: Int, filled: Boolean) {
            val r = rect.height() / 2f
            if (filled) {
                btnPaint.shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.top,
                    intArrayOf(blendAlpha(accentColor, alphaByte), blendAlpha(accent2Color, alphaByte)),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(rect, r, r, btnPaint)
                btnTextPaint.color = blendAlpha(0xFFFFFF, alphaByte)
            } else {
                btnPaint.shader = null
                btnPaint.color = blendAlpha(tint, (alphaByte * 0.16f).toInt())
                canvas.drawRoundRect(rect, r, r, btnPaint)
                btnBorderPaint.strokeWidth = dp(1f)
                btnBorderPaint.color = blendAlpha(tint, (alphaByte * 0.55f).toInt())
                canvas.drawRoundRect(rect, r, r, btnBorderPaint)
                btnTextPaint.color = blendAlpha(tint, alphaByte)
            }
            val ty = rect.centerY() - (btnTextPaint.descent() + btnTextPaint.ascent()) / 2f
            canvas.drawText(text, rect.centerX(), ty, btnTextPaint)
        }
    }
}
