package com.fairyteam.fairyflasherx.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Clean, silent app-open splash screen: dead-center winged-shield logo draw animation
 * followed by a crisp title reveal, with no Game Turbo HUD and no audio.
 */
@Composable
fun SplashScreen() {
    val pal = LocalFairy.current
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        t.animateTo(1f, tween(2100, easing = LinearEasing))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF121626), Color(0xFF06070B), Color(0xFF000000))
                )
            )
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            DrawnLogo(
                progress = { (t.value / 0.90f).coerceIn(0f, 1f) },
                modifier = Modifier.size(204.dp),
                color = Color.White,
                glow = pal.accent
            )
            Spacer(Modifier.height(22.dp))
            Text(
                "FAIRY FLASHER X",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 3.sp,
                modifier = Modifier.graphicsLayer {
                    val raw = ((t.value - 0.50f) / 0.26f).coerceIn(0f, 1f)
                    val a = FastOutSlowInEasing.transform(raw)
                    alpha = a
                    translationY = (1f - a) * 14f
                }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "ADB  •  FASTBOOT  •  ROM FLASHER",
                color = Color(0xFF9AA6C8),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                modifier = Modifier.graphicsLayer {
                    val raw = ((t.value - 0.62f) / 0.24f).coerceIn(0f, 1f)
                    alpha = FastOutSlowInEasing.transform(raw)
                }
            )
        }
    }
}
