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

/** Builds the traced contours in "height = 1" units so one uniform scale maps them onto the canvas. */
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
 * Game-Turbo style winged-shield logo draw animation:
 *  - 0.00..0.60 : Staggered laser trace across the shield frame and each wing feather with glowing sparks
 *  - 0.54..0.78 : Turbo lock-in shockwave ring + solid emblem reveal with subtle impact punch
 *  - 0.68..0.96 : Diagonal metallic light-sweep sheen across the emblem
 */
@Composable
fun DrawnLogo(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    glow: Color = Color(0xFFFF1744),
    accent: Color = Color(0xFF00E5FF),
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

        // Lock-in fill & shockwave timing (synced to 2.15s impact drop during splash)
        val fillRaw = ((prog - 0.54f) / 0.22f).coerceIn(0f, 1f)
        val fillP = FastOutSlowInEasing.transform(fillRaw)
        val strokeFade = (1f - ((prog - 0.58f) / 0.24f).coerceIn(0f, 1f))

        // Impact shockwave burst ring
        val waveP = ((prog - 0.54f) / 0.30f).coerceIn(0f, 1f)
        if (waveP > 0f && waveP < 1f) {
            val ease = FastOutSlowInEasing.transform(waveP)
            val rad = maxOf(w, h) * (0.28f + 0.68f * ease)
            val a = (1f - ease) * (1f - ease)
            drawCircle(
                color = glow.copy(alpha = 0.55f * a),
                radius = rad,
                center = center,
                style = Stroke(width = 14f * (1f - 0.6f * ease))
            )
            drawCircle(
                color = accent.copy(alpha = 0.45f * a),
                radius = rad * 0.86f,
                center = center,
                style = Stroke(width = 4f * (1f - 0.5f * ease))
            )
        }

        // Solid emblem with radial cyber aura & subtle lock-in scale punch
        if (fillP > 0f) {
            val punch = 1f + 0.06f * (1f - fillP) * fillRaw
            val auraR = maxOf(w, h) * 0.82f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        glow.copy(alpha = 0.34f * fillP * pu),
                        accent.copy(alpha = 0.10f * fillP * pu),
                        Color.Transparent
                    ),
                    center = center,
                    radius = auraR
                ),
                radius = auraR,
                center = center
            )
            scale(punch, punch, center) {
                drawImage(
                    image = bmp,
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                    alpha = fillP,
                    colorFilter = ColorFilter.tint(color),
                    filterQuality = FilterQuality.High
                )
            }

            // Diagonal metallic sheen beam sweeping across the locked-in emblem
            val sheenP = ((prog - 0.68f) / 0.28f).coerceIn(0f, 1f)
            if (sheenP > 0f && sheenP < 1f) {
                val sx = -w * 0.4f + (w * 1.8f) * FastOutSlowInEasing.transform(sheenP)
                val sheenA = (1f - kotlin.math.abs(sheenP * 2f - 1f)) * 0.42f
                drawLine(
                    brush = Brush.linearGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = sheenA), accent.copy(alpha = sheenA * 0.7f), Color.Transparent),
                        start = Offset(sx - w * 0.16f, 0f),
                        end = Offset(sx + w * 0.16f, h)
                    ),
                    start = Offset(sx - w * 0.22f, h),
                    end = Offset(sx + w * 0.22f, 0f),
                    strokeWidth = w * 0.12f
                )
            }
        }

        // Staggered multi-contour neon laser trace (shield frame first, then feathers unfurling)
        if (strokeFade > 0f && prog > 0f) {
            val total = shapes.size.coerceAtLeast(1)
            scale(h, h, Offset.Zero) {
                for ((idx, s) in shapes.withIndex()) {
                    val delay = (idx.toFloat() / total) * 0.26f
                    val span = 0.34f
                    val local = ((prog - delay) / span).coerceIn(0f, 1f)
                    if (local <= 0f) continue
                    val drawP = FastOutSlowInEasing.transform(local)
                    seg.rewind()
                    s.measure.getSegment(0f, s.length * drawP, seg, true)
                    val isShield = idx < 4
                    val lineGlow = if (isShield) glow else accent
                    drawPath(
                        seg,
                        lineGlow.copy(alpha = 0.42f * strokeFade),
                        style = Stroke(width = 13f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        seg,
                        color.copy(alpha = 0.95f * strokeFade),
                        style = Stroke(width = 2.8f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
            // Racing laser spark tips on active contours
            for ((idx, s) in shapes.withIndex()) {
                val delay = (idx.toFloat() / total) * 0.26f
                val span = 0.34f
                val local = ((prog - delay) / span).coerceIn(0f, 1f)
                if (local in 0.02f..0.98f) {
                    val drawP = FastOutSlowInEasing.transform(local)
                    val pos = s.measure.getPosition(s.length * drawP)
                    val c = Offset(pos.x * h, pos.y * h)
                    val sparkCol = if (idx < 4) glow else accent
                    drawCircle(sparkCol.copy(alpha = 0.65f * strokeFade), radius = 11f, center = c)
                    drawCircle(Color.White.copy(alpha = strokeFade), radius = 3.8f, center = c)
                }
            }
        }
    }
}

/** Logo block for the About page: replays the winged-shield laser + shockwave draw on open or tap. */
@Composable
fun AboutLogo() {
    val pal = LocalFairy.current
    var replay by remember { mutableIntStateOf(0) }
    val t = remember { Animatable(0f) }
    LaunchedEffect(replay) {
        t.snapTo(0f)
        t.animateTo(1f, tween(2600, easing = LinearEasing))
    }
    val inf = rememberInfiniteTransition(label = "aboutLogo")
    val pulse = inf.animateFloat(
        0.55f, 1f,
        infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { replay++ },
        contentAlignment = Alignment.Center
    ) {
        DrawnLogo(
            progress = { t.value },
            modifier = Modifier.fillMaxWidth(0.52f),
            color = if (pal.dark) Color.White else pal.ink,
            glow = pal.accent,
            accent = pal.accent2,
            pulse = { pulse.value }
        )
    }
}
