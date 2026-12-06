package com.fairyteam.fairyflasherx.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.fairyteam.fairyflasherx.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Game-Turbo style startup splash screen:
 *  - Plays [R.raw.turbo_intro] ONLY during the splash and immediately stops/releases when the app opens or pauses.
 *  - Cyber HUD grid, counter-rotating target rings, corner brackets, rising turbo sparks.
 *  - Winged-shield emblem laser trace -> lock-in shockwave -> metallic sheen sweep.
 *  - Kinetic title reveal + Game Turbo segmented progress bar with moving shine.
 */
@Composable
fun SplashScreen(active: Boolean = true) {
    val ctx = LocalContext.current
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(3900, easing = LinearEasing)) }

    // Play Game Turbo startup sound ONLY while splash is active; immediately stop & release on app open or pause.
    DisposableEffect(ctx, active) {
        if (!active) return@DisposableEffect onDispose { }
        var mp: MediaPlayer? = null
        fun stopAudio() {
            val player = mp
            mp = null
            if (player != null) {
                try {
                    if (player.isPlaying) player.stop()
                } catch (_: Exception) {
                }
                try {
                    player.release()
                } catch (_: Exception) {
                }
            }
        }

        try {
            ctx.resources.openRawResourceFd(R.raw.turbo_intro)?.use { afd ->
                val player = MediaPlayer()
                mp = player
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                player.isLooping = false
                player.prepare()
                player.start()
            }
        } catch (_: Exception) {
            stopAudio()
        }

        val lifecycle = (ctx as? LifecycleOwner)?.lifecycle
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                stopAudio()
            }
        }
        lifecycle?.addObserver(obs)

        onDispose {
            lifecycle?.removeObserver(obs)
            stopAudio()
        }
    }

    val inf = rememberInfiniteTransition(label = "turboSplash")
    val pulse = inf.animateFloat(
        0.55f, 1f,
        infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val spin = inf.animateFloat(
        0f, 360f,
        infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
        label = "spin"
    )

    val crimson = Color(0xFFFF1744)
    val cyan = Color(0xFF00E5FF)

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF030408), Color(0xFF0E0514), Color(0xFF04070F))
                )
            )
    ) {
        // 1. Cyber HUD background canvas (grid, scanline, rotating target rings, brackets, rising sparks)
        Canvas(Modifier.fillMaxSize()) {
            val p = t.value
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.43f

            // Subtle cyber grid
            val gridStep = 56f
            val gridAlpha = 0.055f * (p / 0.20f).coerceIn(0f, 1f)
            var gx = cx % gridStep
            while (gx < w) {
                drawLine(Color.White.copy(alpha = gridAlpha), Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = cy % gridStep
            while (gy < h) {
                drawLine(Color.White.copy(alpha = gridAlpha), Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
                gy += gridStep
            }

            // Ambient turbo glow behind emblem
            val glowR = w * 0.72f
            val glowBoost = 0.22f + 0.24f * FastOutSlowInEasing.transform(((p - 0.50f) / 0.22f).coerceIn(0f, 1f))
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(crimson.copy(alpha = glowBoost * pulse.value), Color(0xFF5C24FF).copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = glowR
                ),
                radius = glowR,
                center = Offset(cx, cy)
            )

            // Horizontal laser scanner sweep
            val scanP = (p * 1.65f) % 1f
            val scanY = h * scanP
            drawLine(
                brush = Brush.horizontalGradient(listOf(Color.Transparent, cyan.copy(alpha = 0.28f), Color.Transparent)),
                start = Offset(0f, scanY),
                end = Offset(w, scanY),
                strokeWidth = 3f
            )

            // Counter-rotating Game Turbo HUD target rings framing the winged shield
            val ringIn = FastOutSlowInEasing.transform((p / 0.28f).coerceIn(0f, 1f))
            val outerR = minOf(w, h) * 0.37f * (0.85f + 0.15f * ringIn)
            val innerR = outerR * 0.85f
            rotate(spin.value, Offset(cx, cy)) {
                for (k in 0 until 4) {
                    drawArc(
                        color = crimson.copy(alpha = 0.34f * ringIn),
                        startAngle = k * 90f + 12f,
                        sweepAngle = 52f,
                        useCenter = false,
                        topLeft = Offset(cx - outerR, cy - outerR),
                        size = Size(outerR * 2f, outerR * 2f),
                        style = Stroke(width = 3.2f, cap = StrokeCap.Round)
                    )
                }
            }
            rotate(-spin.value * 1.4f, Offset(cx, cy)) {
                for (k in 0 until 3) {
                    drawArc(
                        color = cyan.copy(alpha = 0.32f * ringIn),
                        startAngle = k * 120f + 20f,
                        sweepAngle = 64f,
                        useCenter = false,
                        topLeft = Offset(cx - innerR, cy - innerR),
                        size = Size(innerR * 2f, innerR * 2f),
                        style = Stroke(width = 2.0f, cap = StrokeCap.Round)
                    )
                }
                // Precision HUD ticks around inner ring
                for (k in 0 until 24) {
                    val ang = k * (2.0 * PI / 24.0)
                    val r0 = innerR * 0.96f
                    val r1 = innerR * (if (k % 3 == 0) 1.03f else 1.00f)
                    drawLine(
                        color = Color.White.copy(alpha = 0.18f * ringIn),
                        start = Offset(cx + (r0 * cos(ang)).toFloat(), cy + (r0 * sin(ang)).toFloat()),
                        end = Offset(cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat()),
                        strokeWidth = 1.5f
                    )
                }
            }

            // Corner HUD brackets sliding into view
            val brIn = FastOutSlowInEasing.transform((p / 0.25f).coerceIn(0f, 1f))
            val margin = 34f + (1f - brIn) * 40f
            val arm = 34f
            val brCol = crimson.copy(alpha = 0.65f * brIn)
            // Top-left
            drawLine(brCol, Offset(margin, margin + 60f), Offset(margin + arm, margin + 60f), 3f)
            drawLine(brCol, Offset(margin, margin + 60f), Offset(margin, margin + 60f + arm), 3f)
            // Top-right
            drawLine(brCol, Offset(w - margin, margin + 60f), Offset(w - margin - arm, margin + 60f), 3f)
            drawLine(brCol, Offset(w - margin, margin + 60f), Offset(w - margin, margin + 60f + arm), 3f)
            // Bottom-left
            drawLine(cyan.copy(alpha = 0.55f * brIn), Offset(margin, h - margin - 40f), Offset(margin + arm, h - margin - 40f), 3f)
            drawLine(cyan.copy(alpha = 0.55f * brIn), Offset(margin, h - margin - 40f), Offset(margin, h - margin - 40f - arm), 3f)
            // Bottom-right
            drawLine(cyan.copy(alpha = 0.55f * brIn), Offset(w - margin, h - margin - 40f), Offset(w - margin - arm, h - margin - 40f), 3f)
            drawLine(cyan.copy(alpha = 0.55f * brIn), Offset(w - margin, h - margin - 40f), Offset(w - margin, h - margin - 40f - arm), 3f)

            // Rising turbo energy sparks
            for (i in 0 until 26) {
                val seed = (i * 0.7548776f) % 1f
                val spd = 0.9f + (i % 5) * 0.28f
                val prog = (p * spd + seed) % 1f
                val sx = seed * w + 16f * sin((prog * 7f + i).toDouble()).toFloat()
                val sy = h - prog * (h + 60f) + 30f
                val fade = (1f - kotlin.math.abs(prog * 2f - 1f)) * ringIn
                val col = if (i % 3 == 0) cyan else if (i % 3 == 1) crimson else Color.White
                drawCircle(col.copy(alpha = 0.55f * fade), radius = 2.0f + (i % 3), center = Offset(sx, sy))
            }
        }

        // 2. Center column: winged-shield drawn emblem, title, telemetry & Game Turbo energy bar
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top HUD pill
            Box(
                Modifier
                    .graphicsLayer {
                        val a = (t.value / 0.22f).coerceIn(0f, 1f)
                        alpha = a
                        translationY = (1f - a) * -14f
                    }
                    .clip(RoundedCornerShape(50))
                    .background(crimson.copy(alpha = 0.14f))
                    .border(1.dp, crimson.copy(alpha = 0.48f), RoundedCornerShape(50))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    "GAME TURBO  •  OTG FLASH ENGINE",
                    color = Color(0xFFFFD8E0),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
            }

            // Center emblem + kinetic title
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DrawnLogo(
                    progress = { (t.value / 0.94f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(0.54f),
                    color = Color.White,
                    glow = crimson,
                    accent = cyan,
                    pulse = { pulse.value }
                )

                Spacer(Modifier.height(26.dp))

                Row {
                    val title = "FAIRY FLASHER X"
                    for ((i, ch) in title.withIndex()) {
                        Text(
                            if (ch == ' ') "\u00A0" else ch.toString(),
                            color = Color.White,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 2.5.sp,
                            style = TextStyle(
                                shadow = Shadow(crimson.copy(alpha = 0.85f), Offset.Zero, 20f)
                            ),
                            modifier = Modifier.graphicsLayer {
                                val a = ((t.value - 0.42f - i * 0.015f) / 0.09f).coerceIn(0f, 1f)
                                alpha = a
                                translationY = (1f - a) * 20f
                                scaleX = 0.82f + 0.18f * a
                                scaleY = 0.82f + 0.18f * a
                            }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                Text(
                    "ADB  •  FASTBOOT  •  PAYLOAD  •  GSI",
                    color = cyan.copy(alpha = 0.85f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    modifier = Modifier.graphicsLayer {
                        val a = ((t.value - 0.58f) / 0.14f).coerceIn(0f, 1f)
                        alpha = a
                        translationY = (1f - a) * 10f
                    }
                )
            }

            // Bottom Game Turbo glowing energy progress bar + shine
            Column(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Canvas(
                    Modifier
                        .fillMaxWidth(0.84f)
                        .height(10.dp)
                ) {
                    val prog = FastOutSlowInEasing.transform((t.value / 0.94f).coerceIn(0f, 1f))
                    val cr = CornerRadius(size.height / 2f, size.height / 2f)
                    // Track
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.10f),
                        size = size,
                        cornerRadius = cr
                    )
                    val fillW = (size.width * prog).coerceAtLeast(size.height)
                    // Neon bar
                    drawRoundRect(
                        brush = Brush.horizontalGradient(listOf(crimson, Color(0xFFFF4D8D), cyan)),
                        size = Size(fillW, size.height),
                        cornerRadius = cr
                    )
                    // Traveling shine highlight
                    val shineX = fillW * ((t.value * 2.4f) % 1f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = 0.9f), Color.Transparent),
                            center = Offset(shineX, size.height / 2f),
                            radius = size.height * 2.4f
                        ),
                        radius = size.height * 2.4f,
                        center = Offset(shineX, size.height / 2f)
                    )
                }

                Spacer(Modifier.height(10.dp))

                // Telemetry status line (uses separate layered texts with graphicsLayer alpha to avoid recomposition)
                Box(contentAlignment = Alignment.Center) {
                    StatusPhase("INITIALIZING USB OTG ENGINE...", { t.value }, 0.0f, 0.34f)
                    StatusPhase("CALIBRATING FASTBOOT / ADB CORE...", { t.value }, 0.34f, 0.58f)
                    StatusPhase("TURBO MODE ENGAGED", { t.value }, 0.58f, 0.82f, cyan)
                    StatusPhase("SYSTEM READY", { t.value }, 0.82f, 1.1f, Color(0xFF6EE7A0))
                }
            }
        }
    }
}

@Composable
private fun StatusPhase(
    text: String,
    progress: () -> Float,
    from: Float,
    to: Float,
    color: Color = Color(0xFFA7B0CC)
) {
    Text(
        text,
        color = color,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
        modifier = Modifier.graphicsLayer {
            val p = progress()
            alpha = if (p >= from && p < to) 1f else 0f
        }
    )
}
