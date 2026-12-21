package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.SpinConfig
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.physics.TrajectorySolver
import com.example.ui.theme.EmeraldFeltDark
import com.example.ui.theme.EmeraldFeltLight
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GhostAmber
import com.example.ui.theme.LaserCyan
import kotlin.math.atan2
import kotlin.math.hypot

@Composable
fun TrajectoryPreviewCard(
    extendedLines: Boolean,
    cushionShots: Boolean,
    comboShots: Boolean,
    showDeflection: Boolean,
    matchPreExistingLine: Boolean,
    spin: SpinConfig,
    modifier: Modifier = Modifier,
) {
    val geom = TableSpec.DEFAULT_GEOMETRY
    val previewBalls = remember {
        listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(0.54f, 0.54f), Color(0xFFF7F9F8), "Cue"),
            PoolBall(2, 2, BallKind.SOLID, Vec2(1.26f, 0.36f), Color(0xFF1E78FF), "2"),
            PoolBall(5, 5, BallKind.SOLID, Vec2(1.60f, 0.22f), Color(0xFFFF7B00), "5"),
            PoolBall(3, 3, BallKind.SOLID, Vec2(1.48f, 0.72f), Color(0xFFE63946), "3"),
        )
    }
    var aimAngleRad by remember { mutableFloatStateOf(-0.24f) }

    val trace = remember(aimAngleRad, cushionShots, comboShots, matchPreExistingLine, spin) {
        TrajectorySolver.traceCushionShotRay(
            balls = previewBalls,
            cuePos = previewBalls.first().position,
            aimAngleRad = aimAngleRad,
            includeCushions = cushionShots,
            includeCombos = comboShots,
            spin = spin,
            maxBounces = 2,
            geometry = geom,
            preExistingLineSpanUnit = if (matchPreExistingLine) 0.30f else 0f,
        )
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live Line & Power Preview",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "PWR ${trace.recommendedPowerPercent}% · ${if (matchPreExistingLine) "EXTEND" else "FULL"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (matchPreExistingLine) LaserCyan else EmeraldPrimary,
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2.0f)
                    .testTag("trajectory_preview_canvas")
                    .semantics {
                        contentDescription = "Interactive pool table trajectory preview. Drag to test extended lines, combos, spin, and cushion reflections."
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val cue = previewBalls.first().position
                            val tx = (offset.x / size.width.coerceAtLeast(1)) * geom.width
                            val ty = (offset.y / size.height.coerceAtLeast(1)) * geom.height
                            if (hypot(tx - cue.x, ty - cue.y) > 0.04f) {
                                aimAngleRad = atan2(ty - cue.y, tx - cue.x)
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, _ ->
                            change.consume()
                            val cue = previewBalls.first().position
                            val tx = (change.position.x / size.width.coerceAtLeast(1)) * geom.width
                            val ty = (change.position.y / size.height.coerceAtLeast(1)) * geom.height
                            if (hypot(tx - cue.x, ty - cue.y) > 0.04f) {
                                aimAngleRad = atan2(ty - cue.y, tx - cue.x)
                            }
                        }
                    },
            ) {
                val w = size.width
                val h = size.height
                val scale = minOf(w / geom.width, h / geom.height)
                val ballPx = geom.ballRadius * scale

                drawRoundRect(
                    color = Color(0xFF2E1E16),
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                )
                val railPad = 8.dp.toPx()
                val feltW = (w - railPad * 2f).coerceAtLeast(1f)
                val feltH = (h - railPad * 2f).coerceAtLeast(1f)
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(EmeraldFeltLight, EmeraldFeltDark),
                        center = Offset(w * 0.5f, h * 0.5f),
                        radius = w * 0.65f,
                    ),
                    topLeft = Offset(railPad, railPad),
                    size = Size(feltW, feltH),
                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                )

                fun toFeltPx(v: Vec2): Offset = Offset(
                    railPad + (v.x / geom.width) * feltW,
                    railPad + (v.y / geom.height) * feltH,
                )

                geom.pockets().forEach { pocket ->
                    drawCircle(
                        color = Color(0xFF070C0A),
                        radius = ballPx * 1.35f,
                        center = toFeltPx(pocket.position),
                    )
                }

                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.5.dp.toPx()), 0f)
                val coreStroke = 1.75.dp.toPx()
                val casingStroke = 3.0.dp.toPx()

                if (extendedLines && trace.backExtensionLine.size >= 2) {
                    val b0 = toFeltPx(trace.backExtensionLine[0])
                    val b1 = toFeltPx(trace.backExtensionLine[1])
                    drawLine(
                        color = Color(0x70E0F9FF),
                        start = b0,
                        end = b1,
                        strokeWidth = 1.25.dp.toPx(),
                        pathEffect = dashEffect,
                        cap = StrokeCap.Round,
                    )
                }

                val rayPts = trace.rayPoints.map(::toFeltPx)
                val feltScale = minOf(feltW / geom.width, feltH / geom.height)
                val preSpanPx = trace.preExistingLineSpanUnit * feltScale
                if (rayPts.size >= 2) {
                    val p0 = rayPts[0]
                    val p1 = rayPts[1]
                    val segLen = hypot(p1.x - p0.x, p1.y - p0.y)
                    if (matchPreExistingLine && preSpanPx > ballPx && segLen > preSpanPx) {
                        val t = (preSpanPx / segLen).coerceIn(0f, 1f)
                        val joint = Offset(p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t)
                        drawLine(
                            color = Color(0x95FFFFFF),
                            start = p0,
                            end = joint,
                            strokeWidth = 1.4.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawLine(Color(0x45000000), joint, p1, casingStroke, cap = StrokeCap.Round)
                        drawLine(Color(0xEBECFBFF), joint, p1, coreStroke, cap = StrokeCap.Round)
                    } else {
                        drawLine(Color(0x45000000), p0, p1, casingStroke, cap = StrokeCap.Round)
                        drawLine(Color(0xEBECFBFF), p0, p1, coreStroke, cap = StrokeCap.Round)
                    }

                    for (i in 1 until rayPts.lastIndex) {
                        val c = if (i == 1) GhostAmber else Color(0xBBFFD670)
                        drawLine(Color(0x45000000), rayPts[i], rayPts[i + 1], casingStroke, cap = StrokeCap.Round)
                        drawLine(c, rayPts[i], rayPts[i + 1], coreStroke, cap = StrokeCap.Round)
                    }
                }

                trace.bouncePoints.forEach { bp ->
                    val bPx = toFeltPx(bp)
                    drawCircle(GhostAmber, radius = 3.5.dp.toPx(), center = bPx, style = Stroke(1.5.dp.toPx()))
                }

                trace.ghostImpactCenter?.let { ghost ->
                    val gPx = toFeltPx(ghost)
                    val rPx = geom.ballRadius * feltScale
                    val arcR = rPx * 1.32f
                    drawCircle(Color(0x16FFFFFF), radius = rPx, center = gPx)
                    drawCircle(Color(0xE6FFFFFF), radius = rPx, center = gPx, style = Stroke(1.5.dp.toPx()))
                    drawArc(
                        color = EmeraldPrimary,
                        startAngle = -90f,
                        sweepAngle = trace.recommendedPowerPercent * 3.6f,
                        useCenter = false,
                        topLeft = Offset(gPx.x - arcR, gPx.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round),
                    )
                    drawCircle(Color.White, radius = 1.8.dp.toPx(), center = gPx)
                }

                val objPts = trace.objectPath.map(::toFeltPx)
                for (i in 0 until objPts.lastIndex) {
                    drawLine(Color(0x45000000), objPts[i], objPts[i + 1], casingStroke, cap = StrokeCap.Round)
                    drawLine(Color(0xEE6FFFE9), objPts[i], objPts[i + 1], coreStroke, cap = StrokeCap.Round)
                }

                val comboPts = trace.comboObjectPath.map(::toFeltPx)
                for (i in 0 until comboPts.lastIndex) {
                    drawLine(Color(0x45000000), comboPts[i], comboPts[i + 1], casingStroke, cap = StrokeCap.Round)
                    drawLine(Color(0xEB6FE6FF), comboPts[i], comboPts[i + 1], coreStroke, cap = StrokeCap.Round)
                }

                if (showDeflection && trace.extendedCueDeflection.size >= 2) {
                    val d0 = toFeltPx(trace.extendedCueDeflection[0])
                    val d1 = toFeltPx(trace.extendedCueDeflection[1])
                    drawLine(
                        color = Color(0xBBFFFFFF),
                        start = d0,
                        end = d1,
                        strokeWidth = 1.3.dp.toPx(),
                        pathEffect = dashEffect,
                        cap = StrokeCap.Round,
                    )
                }

                trace.targetPocket?.let { pocket ->
                    drawCircle(
                        color = Color(0xDC6FFFE9),
                        radius = geom.ballRadius * feltScale * 1.55f,
                        center = toFeltPx(pocket.position),
                        style = Stroke(1.6.dp.toPx()),
                    )
                }

                val rPx = geom.ballRadius * feltScale
                previewBalls.forEach { ball ->
                    val c = toFeltPx(ball.position)
                    drawCircle(Color(0x55000000), radius = rPx * 1.05f, center = Offset(c.x + 1.dp.toPx(), c.y + 1.5.dp.toPx()))
                    drawCircle(ball.displayColor, radius = rPx, center = c)
                    drawCircle(Color(0x55FFFFFF), radius = rPx * 0.35f, center = Offset(c.x - rPx * 0.28f, c.y - rPx * 0.28f))
                }
            }

            Text(
                text = "Drag on the preview felt to test aim extensions, multi-rail cushion angles, combo caroms, spin, and shot power %.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
