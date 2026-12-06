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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fairyteam.fairyflasherx.R
import kotlin.math.roundToInt

private class LogoShape(val path: Path, val measure: PathMeasure, val length: Float)

/** Builds pixel-aligned traced contours in "height = 1" units matching the centered fairy_logo.png. */
private fun buildLogoShapes(): List<LogoShape> = LOGO_CONTOURS.map { c ->
    val p = Path()
    var i = 0
    while (i + 1 < c.size) {
        val x = c[i] * LOGO_ASPECT
        val y = c[i + 1]
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        i += 2
    }
    p.close()
    val m = PathMeasure()
    m.setPath(p, true)
    LogoShape(p, m, m.length)
}

/**
 * Clean, centered winged-shield logo draw animation:
 *  - 0.00..0.66 : Smooth progressive stroke trace across the shield frame and each wing feather
 *  - 0.56..0.88 : Crisp solid emblem reveal with a soft centered glow
 */
@Composable
fun DrawnLogo(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    glow: Color = Color(0xFF6967F5),
    pulse: () -> Float = { 1f }
) {
    val bmp = ImageBitmap.imageResource(R.drawable.fairy_logo)
    val shapes = remember { buildLogoShapes() }
    val seg = remember { Path() }

    Canvas(modifier.aspectRatio(LOGO_ASPECT)) {
        val prog = progress().coerceIn(0f, 1f)
        val pu = pulse()
        val w = size.width
        val h = size.height

        val fillRaw = ((prog - 0.56f) / 0.28f).coerceIn(0f, 1f)
        val fillP = FastOutSlowInEasing.transform(fillRaw)
        val strokeFade = (1f - ((prog - 0.64f) / 0.24f).coerceIn(0f, 1f))

        // Crisp solid emblem + soft centered aura
        if (fillP > 0f) {
            val auraR = maxOf(w, h) * 0.62f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(glow.copy(alpha = 0.24f * fillP * pu), Color.Transparent),
                    center = center,
                    radius = auraR
                ),
                radius = auraR,
                center = center
            )
            drawImage(
                image = bmp,
                dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                alpha = fillP,
                colorFilter = ColorFilter.tint(color),
                filterQuality = FilterQuality.High
            )
        }

        // Progressive outline draw (shield frame then wing feathers)
        if (strokeFade > 0f && prog > 0f) {
            val total = shapes.size.coerceAtLeast(1)
            scale(h, h, Offset.Zero) {
                for ((idx, s) in shapes.withIndex()) {
                    val delay = (idx.toFloat() / total) * 0.28f
                    val span = 0.38f
                    val local = ((prog - delay) / span).coerceIn(0f, 1f)
                    if (local <= 0f) continue
                    val drawP = FastOutSlowInEasing.transform(local)
                    seg.rewind()
                    s.measure.getSegment(0f, s.length * drawP, seg, true)
                    drawPath(
                        seg,
                        glow.copy(alpha = 0.38f * strokeFade),
                        style = Stroke(width = 10f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        seg,
                        color.copy(alpha = 0.96f * strokeFade),
                        style = Stroke(width = 2.6f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
            // Subtle moving pen-tip highlight on active strokes
            for ((idx, s) in shapes.withIndex()) {
                val delay = (idx.toFloat() / total) * 0.28f
                val span = 0.38f
                val local = ((prog - delay) / span).coerceIn(0f, 1f)
                if (local in 0.02f..0.98f) {
                    val drawP = FastOutSlowInEasing.transform(local)
                    val pos = s.measure.getPosition(s.length * drawP)
                    val c = Offset(pos.x * h, pos.y * h)
                    drawCircle(glow.copy(alpha = 0.50f * strokeFade), radius = 7.5f, center = c)
                    drawCircle(color.copy(alpha = strokeFade), radius = 2.8f, center = c)
                }
            }
        }
    }
}

/** Dead-center logo draw animation for the About page (replays smoothly on open or tap). */
@Composable
fun AboutLogo() {
    val pal = LocalFairy.current
    var replay by remember { mutableIntStateOf(0) }
    val t = remember { Animatable(0f) }
    LaunchedEffect(replay) {
        t.snapTo(0f)
        t.animateTo(1f, tween(2000, easing = LinearEasing))
    }
    val inf = rememberInfiniteTransition(label = "aboutLogo")
    val pulse = inf.animateFloat(
        0.65f, 1f,
        infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { replay++ },
        contentAlignment = Alignment.Center
    ) {
        DrawnLogo(
            progress = { t.value },
            modifier = Modifier.size(172.dp),
            color = if (pal.dark) Color.White else pal.ink,
            glow = pal.accent,
            pulse = { pulse.value }
        )
    }
}
