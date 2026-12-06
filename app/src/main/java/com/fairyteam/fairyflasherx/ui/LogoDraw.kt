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
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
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
    glow: Color = Color(0xFFFFD178),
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
                    listOf(glow.copy(alpha = 0.26f * fillP * pu), Color.Transparent),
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
                        glow.copy(alpha = 0.45f * strokeFade),
                        style = Stroke(width = 8.5f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        seg,
                        color.copy(alpha = 0.96f * strokeFade),
                        style = Stroke(width = 2.4f / h, cap = StrokeCap.Round, join = StrokeJoin.Round)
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
                    drawCircle(glow.copy(alpha = 0.55f * strokeFade), radius = 6.5f, center = c)
                    drawCircle(color.copy(alpha = strokeFade), radius = 2.4f, center = c)
                }
            }
        }
    }
}

/**
 * Structured Fairy Emblem matching the App Icon:
 *  - Golden circular frame smoothly draws around Mavis's portrait medallion
 *  - Obsidian gold-rimmed shield crest traces & locks in at bottom-center
 *  - Winged-shield logo draws stroke-by-stroke inside the crest and fills to crisp white
 */
@Composable
fun StructuredFairyEmblem(
    progress: () -> Float,
    size: Dp = 240.dp,
    goldBright: Color = Color(0xFFFFF0BE),
    goldDeep: Color = Color(0xFFD89434),
    pulse: () -> Float = { 1f }
) {
    val portraitSize = size * 0.80f
    val crestBoxSize = size * 0.44f
    val logoInsideCrest = size * 0.30f
    val crestOffsetY = size * 0.29f
    val shieldPath = remember { Path() }
    val shieldSeg = remember { Path() }
    val shieldMeasure = remember { PathMeasure() }

    Box(
        Modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        // 1. Soft golden halo behind medallion + animated golden circular ring drawing around Mavis
        Canvas(Modifier.fillMaxSize()) {
            val p = progress().coerceIn(0f, 1f)
            val pu = pulse()
            val cx = this.size.width / 2f
            val cy = this.size.height * 0.46f
            val r = this.size.minDimension * 0.40f

            val auraP = FastOutSlowInEasing.transform((p / 0.45f).coerceIn(0f, 1f))
            if (auraP > 0f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(
                            goldBright.copy(alpha = 0.24f * auraP * pu),
                            goldDeep.copy(alpha = 0.12f * auraP * pu),
                            Color.Transparent
                        ),
                        center = Offset(cx, cy),
                        radius = r * 1.38f
                    ),
                    radius = r * 1.38f,
                    center = Offset(cx, cy)
                )
            }
        }

        // 2. Centered Mavis portrait blooming softly inside the golden circle
        Image(
            painter = painterResource(R.drawable.mavis_portrait),
            contentDescription = "Fairy Flasher X",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .offset(y = -size * 0.04f)
                .size(portraitSize)
                .graphicsLayer {
                    val raw = ((progress() - 0.06f) / 0.36f).coerceIn(0f, 1f)
                    val ease = FastOutSlowInEasing.transform(raw)
                    alpha = ease
                    val sc = 0.90f + 0.10f * ease
                    scaleX = sc
                    scaleY = sc
                }
        )

        // 3. Golden circular border drawing symmetrically + structured bottom-center heraldic shield crest
        Canvas(Modifier.fillMaxSize()) {
            val p = progress().coerceIn(0f, 1f)
            val cx = this.size.width / 2f
            val cy = this.size.height * 0.46f
            val r = this.size.minDimension * 0.40f

            // Symmetrical golden circle ring draw (0.00..0.42)
            val ringP = FastOutSlowInEasing.transform((p / 0.42f).coerceIn(0f, 1f))
            if (ringP > 0f) {
                val sweep = 180f * ringP
                val ringBrush = Brush.verticalGradient(
                    listOf(goldBright, goldDeep),
                    startY = cy - r,
                    endY = cy + r
                )
                val tl = Offset(cx - r, cy - r)
                val arcSz = Size(r * 2f, r * 2f)
                // Soft outer golden glow arc
                drawArc(
                    color = goldBright.copy(alpha = 0.30f),
                    startAngle = -90f, sweepAngle = sweep, useCenter = false,
                    topLeft = tl, size = arcSz,
                    style = Stroke(width = 10f, cap = StrokeCap.Round)
                )
                drawArc(
                    color = goldBright.copy(alpha = 0.30f),
                    startAngle = -90f, sweepAngle = -sweep, useCenter = false,
                    topLeft = tl, size = arcSz,
                    style = Stroke(width = 10f, cap = StrokeCap.Round)
                )
                // Crisp metallic gold ring
                drawArc(
                    brush = ringBrush,
                    startAngle = -90f, sweepAngle = sweep, useCenter = false,
                    topLeft = tl, size = arcSz,
                    style = Stroke(width = 4.2f, cap = StrokeCap.Round)
                )
                drawArc(
                    brush = ringBrush,
                    startAngle = -90f, sweepAngle = -sweep, useCenter = false,
                    topLeft = tl, size = arcSz,
                    style = Stroke(width = 4.2f, cap = StrokeCap.Round)
                )
            }

            // Bottom-center heraldic shield crest (draws 0.16..0.52)
            val crestTrace = FastOutSlowInEasing.transform(((p - 0.14f) / 0.34f).coerceIn(0f, 1f))
            val crestFill = FastOutSlowInEasing.transform(((p - 0.24f) / 0.26f).coerceIn(0f, 1f))
            if (crestTrace > 0f) {
                val bx = cx
                val by = this.size.height * 0.50f + this.size.height * 0.29f
                val hw = this.size.minDimension * 0.19f
                val topY = by - this.size.minDimension * 0.165f
                val shoulderY = by + this.size.minDimension * 0.048f
                val tipY = by + this.size.minDimension * 0.195f

                shieldPath.rewind()
                shieldPath.moveTo(bx, topY)
                shieldPath.lineTo(bx + hw, topY)
                shieldPath.lineTo(bx + hw, shoulderY)
                shieldPath.lineTo(bx, tipY)
                shieldPath.lineTo(bx - hw, shoulderY)
                shieldPath.lineTo(bx - hw, topY)
                shieldPath.close()

                // Soft shadow under crest
                if (crestFill > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xD0000000).copy(alpha = 0.82f * crestFill), Color.Transparent),
                            center = Offset(bx, by + 4f),
                            radius = hw * 1.48f
                        ),
                        radius = hw * 1.48f,
                        center = Offset(bx, by + 4f)
                    )
                    // Deep obsidian crest body
                    drawPath(
                        shieldPath,
                        brush = Brush.verticalGradient(
                            listOf(Color(0xFF1C2032).copy(alpha = crestFill), Color(0xFF07090F).copy(alpha = crestFill)),
                            startY = topY,
                            endY = tipY
                        )
                    )
                }

                // Traced golden crest outline
                shieldMeasure.setPath(shieldPath, true)
                shieldSeg.rewind()
                shieldMeasure.getSegment(0f, shieldMeasure.length * crestTrace, shieldSeg, true)
                drawPath(
                    shieldSeg,
                    goldBright.copy(alpha = 0.32f),
                    style = Stroke(width = 8.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    shieldSeg,
                    brush = Brush.verticalGradient(listOf(goldBright, goldDeep), startY = topY, endY = tipY),
                    style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }

        // 4. Crisp winged-shield logo drawing stroke-by-stroke inside the bottom-center crest!
        Box(
            Modifier
                .offset(y = crestOffsetY)
                .size(crestBoxSize),
            contentAlignment = Alignment.Center
        ) {
            DrawnLogo(
                progress = { ((progress() - 0.24f) / 0.72f).coerceIn(0f, 1f) },
                modifier = Modifier.size(logoInsideCrest),
                color = Color.White,
                glow = goldBright,
                pulse = pulse
            )
        }
    }
}

/** Dead-center structured Mavis + Winged-Shield draw animation for the About page (tap to replay). */
@Composable
fun AboutLogo() {
    var replay by remember { mutableIntStateOf(0) }
    val t = remember { Animatable(0f) }
    LaunchedEffect(replay) {
        t.snapTo(0f)
        t.animateTo(1f, tween(2100, easing = LinearEasing))
    }
    val inf = rememberInfiniteTransition(label = "aboutLogo")
    val pulse = inf.animateFloat(
        0.70f, 1f,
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
        StructuredFairyEmblem(
            progress = { t.value },
            size = 204.dp,
            pulse = { pulse.value }
        )
    }
}
