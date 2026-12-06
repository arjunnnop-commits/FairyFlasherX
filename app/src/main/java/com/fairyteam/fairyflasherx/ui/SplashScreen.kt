package com.fairyteam.fairyflasherx.ui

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.sin

/**
 * Clean, silent app-open splash screen:
 *  - Soft golden fairy sparkles on a sleek obsidian backdrop (no Game Turbo HUD, no audio)
 *  - Dead-center Mavis golden medallion + traced shield crest + winged-shield logo draw animation
 *  - Crisp title reveal smoothly entering HomeScreen
 */
@Composable
fun SplashScreen() {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        t.animateTo(1f, tween(2350, easing = LinearEasing))
    }
    val inf = rememberInfiniteTransition(label = "splashPulse")
    val pulse = inf.animateFloat(
        0.72f, 1f,
        infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    val goldBright = Color(0xFFFFF0BE)
    val goldDeep = Color(0xFFD89434)

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF1A161F), Color(0xFF0A0B12), Color(0xFF040509))
                )
            )
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        // Gentle drifting warm-gold fairy sparkles (matches Mavis's starry portrait aesthetic)
        Canvas(Modifier.fillMaxSize()) {
            val p = t.value
            val w = size.width
            val h = size.height
            val fadeIn = (p / 0.25f).coerceIn(0f, 1f)
            for (i in 0 until 22) {
                val seed = (i * 0.6180339f) % 1f
                val spd = 0.35f + (i % 4) * 0.14f
                val prog = (p * spd + seed) % 1f
                val x = seed * w + 16f * sin((prog * 6f + i).toDouble()).toFloat()
                val y = h - prog * (h + 40f) + 20f
                val alpha = (1f - abs(prog * 2f - 1f)) * fadeIn * 0.55f
                val col = if (i % 2 == 0) goldBright else Color.White
                drawCircle(col.copy(alpha = alpha), radius = 1.6f + (i % 3) * 0.8f, center = Offset(x, y))
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            StructuredFairyEmblem(
                progress = { (t.value / 0.92f).coerceIn(0f, 1f) },
                size = 248.dp,
                goldBright = goldBright,
                goldDeep = goldDeep,
                pulse = { pulse.value }
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "FAIRY FLASHER X",
                color = Color.White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 3.sp,
                style = TextStyle(shadow = Shadow(goldDeep.copy(alpha = 0.55f), Offset.Zero, 14f)),
                modifier = Modifier.graphicsLayer {
                    val raw = ((t.value - 0.48f) / 0.28f).coerceIn(0f, 1f)
                    val a = FastOutSlowInEasing.transform(raw)
                    alpha = a
                    translationY = (1f - a) * 14f
                }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "ADB  •  FASTBOOT  •  ROM FLASHER",
                color = goldBright.copy(alpha = 0.78f),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                modifier = Modifier.graphicsLayer {
                    val raw = ((t.value - 0.60f) / 0.24f).coerceIn(0f, 1f)
                    alpha = FastOutSlowInEasing.transform(raw)
                }
            )
        }
    }
}
