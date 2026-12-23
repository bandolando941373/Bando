package com.example.accessibility

import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.BallInHandPlacement
import com.example.model.NormalizedRect
import com.example.model.PowerCalibrationCurve
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TableHomography
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

data class ShotGesturePlan(
    val alignStartX: Float?,
    val alignStartY: Float?,
    val alignEndX: Float?,
    val alignEndY: Float?,
    val pullStartX: Float,
    val pullStartY: Float,
    val pullEndX: Float,
    val pullEndY: Float,
    val powerPercent: Int,
    val pullDurationMs: Long,
    val shotLabel: String,
    val targetTableAngleRad: Float,
    val targetScreenAngleRad: Float,
    val cueScreenX: Float,
    val cueScreenY: Float,
)

data class PowerBarRect(
    val barX: Float,
    val topY: Float,
    val bottomY: Float,
)

data class BallInHandMovePlan(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Long,
    val placement: BallInHandPlacement,
)

object ShotGesturePlanner {

    fun tableToScreenPoint(
        point: Vec2,
        bounds: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int,
        geometry: TableGeometry,
        corners: TableCorners? = geometry.corners,
    ): Vec2 {
        val homography = TableHomography.fromCorners(
            corners = corners ?: TableCorners.fromRect(bounds),
            displayWidthPx = screenWidthPx,
            displayHeightPx = screenHeightPx,
            geometry = geometry,
        )
        return homography.tableToScreen(point)
    }

    fun tableAngleToScreenAngle(
        cueTable: Vec2,
        tableAngleRad: Float,
        bounds: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int,
        geometry: TableGeometry,
        corners: TableCorners? = geometry.corners,
    ): Float {
        val homography = TableHomography.fromCorners(
            corners = corners ?: TableCorners.fromRect(bounds),
            displayWidthPx = screenWidthPx,
            displayHeightPx = screenHeightPx,
            geometry = geometry,
        )
        return homography.tableAngleToScreenAngle(cueTable, tableAngleRad, stepUnits = 0.25f)
    }

    fun buildPowerBarRect(
        prefs: AppPreferences,
        bounds: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): PowerBarRect {
        val margin = 24f
        val maxW = (screenWidthPx - margin).coerceAtLeast(margin + 10f)
        val maxH = (screenHeightPx - margin).coerceAtLeast(margin + 120f)

        if (prefs.useCustomPowerBar) {
            val bx = (prefs.powerBarXNorm * screenWidthPx).coerceIn(margin, maxW)
            val ty = (prefs.powerBarTopYNorm * screenHeightPx).coerceIn(margin, maxH - 110f)
            val by = (prefs.powerBarBottomYNorm * screenHeightPx).coerceIn(ty + 100f, screenHeightPx - margin)
            return PowerBarRect(barX = bx, topY = ty, bottomY = by)
        }

        val barX = when (prefs.autoShootMode) {
            AutoShootMode.POWER_BAR_RIGHT -> {
                val rightGapPx = (1f - bounds.right) * screenWidthPx
                if (rightGapPx >= 52f) {
                    (screenWidthPx - rightGapPx * 0.50f).coerceIn(screenWidthPx * 0.85f, maxW)
                } else {
                    (screenWidthPx * 0.935f).coerceIn(margin, maxW)
                }
            }
            else -> {
                val leftGapPx = bounds.left * screenWidthPx
                if (leftGapPx >= 52f) {
                    (leftGapPx * 0.50f).coerceIn(margin, screenWidthPx * 0.15f)
                } else {
                    (screenWidthPx * 0.065f).coerceIn(margin, maxW)
                }
            }
        }
        val topY = (screenHeightPx * 0.25f).coerceIn(margin, maxH - 120f)
        val bottomY = (screenHeightPx * 0.74f).coerceIn(topY + 120f, screenHeightPx - margin)
        return PowerBarRect(barX = barX, topY = topY, bottomY = bottomY)
    }

    fun buildShotGesturePlan(
        result: VisionFrameResult,
        selectedIndex: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        mode: AutoShootMode,
        alignBeforeShoot: Boolean,
        powerScale: Float,
        pillAvoidRectNorm: NormalizedRect? = null,
        preferSolvedBest: Boolean = false,
        useCustomPowerBar: Boolean = false,
        powerBarXNorm: Float = 0.065f,
        powerBarTopYNorm: Float = 0.25f,
        powerBarBottomYNorm: Float = 0.74f,
        explicitSolution: com.example.model.ShotSolution? = null,
        powerCurve: PowerCalibrationCurve? = null,
    ): ShotGesturePlan? {
        if (screenWidthPx < 100 || screenHeightPx < 100) return null

        val activeRay = result.activeCushionRay
        val activeSol = explicitSolution
            ?: result.solutions.getOrNull(selectedIndex)
            ?: result.solutions.firstOrNull()

        val cueTable: Vec2
        val targetTable: Vec2
        val basePower: Int
        val needsAlign: Boolean
        val shotLabel: String
        val estTravelUnits: Float

        if (!preferSolvedBest &&
            explicitSolution == null &&
            activeRay != null &&
            activeRay.rayPoints.size >= 2 &&
            activeRay.ghostImpactCenter != null &&
            activeRay.targetPocket != null
        ) {
            cueTable = activeRay.rayPoints.first()
            targetTable = if (activeRay.bouncePoints.isNotEmpty()) activeRay.rayPoints[1] else activeRay.ghostImpactCenter
            basePower = activeRay.recommendedPowerPercent
            // Already aligned only if live game aim line is actively tracking that pocketed shot
            needsAlign = alignBeforeShoot && !result.isAimLineTracked
            shotLabel = "Pocket ${activeRay.targetPocket.label}"
            estTravelUnits = (targetTable - cueTable).length() +
                (activeRay.targetPocket.position - targetTable).length()
        } else if (activeSol != null && activeSol.cuePath.size >= 2) {
            val freshCue = result.balls.firstOrNull { it.kind == com.example.model.BallKind.CUE }?.position
            cueTable = if (explicitSolution != null && freshCue != null) freshCue else activeSol.cuePath.first()
            // For 1-rail Kick shots aim at the cushion bounce point (cuePath[1]); otherwise aim strictly at ghost ball center
            targetTable = if (activeSol.shotType == com.example.model.ShotType.KICK && activeSol.cuePath.size >= 3) {
                activeSol.cuePath[1]
            } else {
                activeSol.ghostBall
            }
            basePower = activeSol.recommendedPowerPercent
            needsAlign = alignBeforeShoot || preferSolvedBest
            shotLabel = "${activeSol.shotType.displayLabel} · #${activeSol.targetBall.label} (${activeSol.potProbabilityPercent}%)"
            estTravelUnits = (activeSol.ghostBall - cueTable).length() +
                (activeSol.pocket.position - activeSol.targetBall.position).length()
        } else {
            return null
        }

        val activeCorners = result.tableCorners ?: result.geometry.corners
        val cuePx = tableToScreenPoint(
            cueTable,
            result.tableBounds,
            screenWidthPx,
            screenHeightPx,
            result.geometry,
            corners = activeCorners,
        )
        val targetPx = tableToScreenPoint(
            targetTable,
            result.tableBounds,
            screenWidthPx,
            screenHeightPx,
            result.geometry,
            corners = activeCorners,
        )

        val delta = targetPx - cuePx
        val distToTargetPx = delta.length()
        if (distToTargetPx < 4f) return null
        val aimDirPx = delta / distToTargetPx

        val targetTableAngleRad = atan2(targetTable.y - cueTable.y, targetTable.x - cueTable.x)
        val targetScreenAngleRad = atan2(delta.y, delta.x)

        val calibratedPower = powerCurve?.adjustPowerPercent(basePower, estTravelUnits) ?: basePower
        val scaledPower = (calibratedPower * powerScale.coerceIn(0.6f, 1.4f))
            .roundToInt()
            .coerceIn(16, 100)

        val margin = 26f
        val maxW = (screenWidthPx - margin).coerceAtLeast(margin + 10f)
        val maxH = (screenHeightPx - margin).coerceAtLeast(margin + 10f)

        var alignStartX: Float? = null
        var alignStartY: Float? = null
        var alignEndX: Float? = null
        var alignEndY: Float? = null

        if (needsAlign) {
            val shortTablePx = minOf(
                result.tableBounds.width * screenWidthPx,
                result.tableBounds.height * screenHeightPx,
            )
            // Keep tap strictly inside the felt away from pockets while preserving exact cue->ghost angle via scalar t
            val safePad = (shortTablePx * 0.06f).coerceIn(14f, 44f)
            val tLeft = (result.tableBounds.left * screenWidthPx + safePad).coerceIn(margin, maxW - 10f)
            val tTop = (result.tableBounds.top * screenHeightPx + safePad).coerceIn(margin, maxH - 10f)
            val tRight = (result.tableBounds.right * screenWidthPx - safePad).coerceIn(tLeft + 10f, maxW)
            val tBottom = (result.tableBounds.bottom * screenHeightPx - safePad).coerceIn(tTop + 10f, maxH)

            val maxRayT = maxRayDistanceInsideBox(cuePx, aimDirPx, tLeft, tTop, tRight, tBottom)
            val chosenT = minOf(distToTargetPx, maxRayT).coerceAtLeast(minOf(24f, maxRayT))
            var tapPt = cuePx + aimDirPx * chosenT
            if (isInsidePill(tapPt, screenWidthPx, screenHeightPx, pillAvoidRectNorm)) {
                val altT = (chosenT * 0.55f).coerceAtLeast(16f)
                val altPt = cuePx + aimDirPx * altT
                tapPt = if (!isInsidePill(altPt, screenWidthPx, screenHeightPx, pillAvoidRectNorm)) {
                    altPt
                } else {
                    avoidPill(tapPt, screenWidthPx, screenHeightPx, pillAvoidRectNorm, margin)
                }
            }
            tapPt = Vec2(tapPt.x.coerceIn(margin, maxW), tapPt.y.coerceIn(margin, maxH))
            // Stationary clean tap avoids exceeding touchSlop so Tap-to-Aim snaps squarely to the target vector
            alignStartX = tapPt.x
            alignStartY = tapPt.y
            alignEndX = tapPt.x
            alignEndY = tapPt.y
        }

        val tempPrefs = AppPreferences(
            autoShootMode = mode,
            useCustomPowerBar = useCustomPowerBar,
            powerBarXNorm = powerBarXNorm,
            powerBarTopYNorm = powerBarTopYNorm,
            powerBarBottomYNorm = powerBarBottomYNorm,
        )

        val pullVec: Pair<Vec2, Vec2> = when (mode) {
            AutoShootMode.CUE_PULLBACK -> {
                val shortScreen = minOf(screenWidthPx, screenHeightPx).toFloat()
                val minPullPx = 40f
                val maxPullPx = (shortScreen * 0.48f).coerceIn(190f, 510f)
                val pullLen = (minPullPx + (maxPullPx - minPullPx) * (scaledPower / 100f))
                    .coerceIn(minPullPx, maxPullPx)
                val pullDir = Vec2(-aimDirPx.x, -aimDirPx.y)

                val tableShortPx = minOf(
                    result.tableBounds.width * screenWidthPx,
                    result.tableBounds.height * screenHeightPx,
                )
                var start = cuePx + pullDir * (tableShortPx * 0.085f).coerceIn(22f, 58f)
                start = Vec2(start.x.coerceIn(margin, maxW), start.y.coerceIn(margin, maxH))

                var availLen = maxRayDistanceInsideBox(start, pullDir, margin, margin, maxW, maxH)
                if (availLen < pullLen * 0.85f) {
                    val neededShift = pullLen - availLen + 8f
                    val fwdAvail = maxRayDistanceInsideBox(start, aimDirPx, margin, margin, maxW, maxH)
                    start = start + aimDirPx * minOf(neededShift, fwdAvail)
                    availLen = maxRayDistanceInsideBox(start, pullDir, margin, margin, maxW, maxH)
                }

                if (availLen < 36f) {
                    val center = Vec2(screenWidthPx * 0.5f, screenHeightPx * 0.5f)
                    val fwdHalf = minOf(pullLen * 0.45f, maxRayDistanceInsideBox(center, aimDirPx, margin, margin, maxW, maxH))
                    start = center + aimDirPx * fwdHalf
                    availLen = maxRayDistanceInsideBox(start, pullDir, margin, margin, maxW, maxH)
                }

                val actualPullLen = minOf(pullLen, availLen).coerceAtLeast(minOf(18f, availLen))
                var end = start + pullDir * actualPullLen
                if (isInsidePill(start, screenWidthPx, screenHeightPx, pillAvoidRectNorm)) {
                    // Shift strictly along the cue axis so pullback never tilts aim off the shot line
                    val shiftCandidates = floatArrayOf(64f, -64f, 112f, -112f)
                    for (shift in shiftCandidates) {
                        val candidate = start + pullDir * shift
                        if (candidate.x !in margin..maxW || candidate.y !in margin..maxH) continue
                        if (!isInsidePill(candidate, screenWidthPx, screenHeightPx, pillAvoidRectNorm)) {
                            start = candidate
                            val clampedAvail = maxRayDistanceInsideBox(start, pullDir, margin, margin, maxW, maxH)
                            end = start + pullDir * minOf(pullLen, clampedAvail).coerceAtLeast(minOf(18f, clampedAvail))
                            break
                        }
                    }
                }
                end = Vec2(end.x.coerceIn(margin, maxW), end.y.coerceIn(margin, maxH))
                start to end
            }

            AutoShootMode.POWER_BAR_LEFT,
            AutoShootMode.POWER_BAR_RIGHT,
            -> {
                val rect = buildPowerBarRect(tempPrefs, result.tableBounds, screenWidthPx, screenHeightPx)
                val barSpan = (rect.bottomY - rect.topY).coerceAtLeast(90f)
                val pullDown = (barSpan * (scaledPower / 100f)).coerceAtLeast(36f)
                // Keep vertical topY anchor exact so power scale is never shifted downward by floating pill collision
                val safeBarX = avoidPillHorizontally(
                    pt = Vec2(rect.barX, rect.topY),
                    screenW = screenWidthPx,
                    screenH = screenHeightPx,
                    pillRectNorm = pillAvoidRectNorm,
                    margin = margin,
                )
                val start = Vec2(safeBarX, rect.topY)
                val end = Vec2(safeBarX, (rect.topY + pullDown).coerceIn(margin, maxH))
                start to end
            }
        }

        val durationMs = (240L + (scaledPower * 1.55f).roundToLong()).coerceIn(250L, 400L)
        return ShotGesturePlan(
            alignStartX = alignStartX,
            alignStartY = alignStartY,
            alignEndX = alignEndX,
            alignEndY = alignEndY,
            pullStartX = pullVec.first.x,
            pullStartY = pullVec.first.y,
            pullEndX = pullVec.second.x,
            pullEndY = pullVec.second.y,
            powerPercent = scaledPower,
            pullDurationMs = durationMs,
            shotLabel = shotLabel,
            targetTableAngleRad = targetTableAngleRad,
            targetScreenAngleRad = targetScreenAngleRad,
            cueScreenX = cuePx.x,
            cueScreenY = cuePx.y,
        )
    }

    /**
     * Builds a smooth circular orbit polyline around [cuePx] sweeping from [currentScreenAngleRad]
     * toward [targetScreenAngleRad], scaled by [gainMultiplier] and [radiusScale] for ultra-fine passes.
     */
    fun buildRotationArc(
        cuePx: Vec2,
        currentScreenAngleRad: Float,
        targetScreenAngleRad: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
        pillAvoidRectNorm: NormalizedRect? = null,
        gainMultiplier: Float = 1f,
        radiusScale: Float = 1f,
    ): List<Vec2> {
        val margin = 26f
        val maxW = (screenWidthPx - margin).coerceAtLeast(margin + 10f)
        val maxH = (screenHeightPx - margin).coerceAtLeast(margin + 10f)
        val rawDelta = TrajectorySolver.normalizeAngle(targetScreenAngleRad - currentScreenAngleRad)
        // Cap single-swipe rotation to ~54° so every stroke tracks a tight circular arc without chord overshoot
        val delta = (rawDelta * gainMultiplier.coerceIn(0.32f, 2.85f)).coerceIn(-0.95f, 0.95f)
        if (abs(delta) < 0.003f) return emptyList()

        val shortScreen = minOf(screenWidthPx, screenHeightPx).toFloat()
        var radius = ((shortScreen * 0.21f).coerceIn(110f, 200f) * radiusScale.coerceIn(0.8f, 1.55f))
            .coerceIn(110f, 300f)
        // Shrink radius if near a screen edge so the entire arc fits without clipping
        val availRadius = minOf(
            cuePx.x - margin,
            maxW - cuePx.x,
            cuePx.y - margin,
            maxH - cuePx.y,
        ).coerceAtLeast(56f)
        if (availRadius < radius) {
            radius = availRadius.coerceAtLeast(56f)
        }

        // If the arc would sweep through the floating pill, adjust radius slightly rather than warping single points
        if (pillAvoidRectNorm != null) {
            val midTheta = currentScreenAngleRad + delta * 0.5f
            val midPt = Vec2(cuePx.x + cos(midTheta) * radius, cuePx.y + sin(midTheta) * radius)
            if (isInsidePill(midPt, screenWidthPx, screenHeightPx, pillAvoidRectNorm)) {
                val shrunk = (radius * 0.68f).coerceAtLeast(56f)
                val grown = (radius * 1.28f).coerceAtMost(availRadius)
                val shrunkMid = Vec2(cuePx.x + cos(midTheta) * shrunk, cuePx.y + sin(midTheta) * shrunk)
                val grownMid = Vec2(cuePx.x + cos(midTheta) * grown, cuePx.y + sin(midTheta) * grown)
                radius = when {
                    !isInsidePill(grownMid, screenWidthPx, screenHeightPx, pillAvoidRectNorm) -> grown
                    !isInsidePill(shrunkMid, screenWidthPx, screenHeightPx, pillAvoidRectNorm) -> shrunk
                    else -> radius
                }
            }
        }

        val steps = if (abs(delta) > 0.35f) 14 else 10
        val points = ArrayList<Vec2>(steps + 1)
        for (i in 0..steps) {
            val u = i.toFloat() / steps
            // Gentle ease-out avoids end-of-drag velocity overshoot in touchscreen pool games
            val t = 1f - (1f - u) * (1f - u) * 0.55f - (1f - u) * 0.45f
            val theta = currentScreenAngleRad + delta * t.coerceIn(0f, 1f)
            points.add(
                Vec2(
                    x = (cuePx.x + cos(theta) * radius).coerceIn(margin, maxW),
                    y = (cuePx.y + sin(theta) * radius).coerceIn(margin, maxH),
                ),
            )
        }
        return points
    }

    private fun maxRayDistanceInsideBox(
        origin: Vec2,
        dir: Vec2,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
    ): Float {
        var minT = Float.MAX_VALUE
        if (dir.x > 1e-5f) {
            minT = minOf(minT, ((maxX - origin.x) / dir.x).coerceAtLeast(0f))
        } else if (dir.x < -1e-5f) {
            minT = minOf(minT, ((minX - origin.x) / dir.x).coerceAtLeast(0f))
        }
        if (dir.y > 1e-5f) {
            minT = minOf(minT, ((maxY - origin.y) / dir.y).coerceAtLeast(0f))
        } else if (dir.y < -1e-5f) {
            minT = minOf(minT, ((minY - origin.y) / dir.y).coerceAtLeast(0f))
        }
        return if (minT == Float.MAX_VALUE) 0f else minT.coerceAtLeast(0f)
    }

    private fun isInsidePill(
        pt: Vec2,
        screenW: Int,
        screenH: Int,
        pillRectNorm: NormalizedRect?,
    ): Boolean {
        val pill = pillRectNorm ?: return false
        val pad = 20f
        return pt.x in (pill.left * screenW - pad)..(pill.right * screenW + pad) &&
            pt.y in (pill.top * screenH - pad)..(pill.bottom * screenH + pad)
    }

    private fun avoidPill(
        pt: Vec2,
        screenW: Int,
        screenH: Int,
        pillRectNorm: NormalizedRect?,
        margin: Float,
    ): Vec2 {
        val pill = pillRectNorm ?: return pt
        val pad = 20f
        val left = pill.left * screenW - pad
        val top = pill.top * screenH - pad
        val right = pill.right * screenW + pad
        val bottom = pill.bottom * screenH + pad
        if (pt.x in left..right && pt.y in top..bottom) {
            val pushedY = if (bottom + 26f <= screenH - margin) bottom + 26f else (top - 26f).coerceAtLeast(margin)
            return Vec2(pt.x, pushedY.coerceIn(margin, screenH - margin))
        }
        return pt
    }

    private fun avoidPillHorizontally(
        pt: Vec2,
        screenW: Int,
        screenH: Int,
        pillRectNorm: NormalizedRect?,
        margin: Float,
    ): Float {
        val pill = pillRectNorm ?: return pt.x
        val pad = 20f
        val left = pill.left * screenW - pad
        val top = pill.top * screenH - pad
        val right = pill.right * screenW + pad
        val bottom = pill.bottom * screenH + pad
        if (pt.x in left..right && pt.y in top..bottom) {
            val maxW = (screenW - margin).coerceAtLeast(margin + 10f)
            val tryLeft = left - 18f
            val tryRight = right + 18f
            return when {
                pt.x <= (left + right) * 0.5f && tryLeft >= margin -> tryLeft
                tryRight <= maxW -> tryRight
                tryLeft >= margin -> tryLeft
                else -> pt.x
            }
        }
        return pt.x
    }

    fun buildBallInHandMovePlan(
        currentCueTable: Vec2,
        placement: BallInHandPlacement,
        bounds: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int,
        geometry: TableGeometry,
        pillAvoidRectNorm: NormalizedRect? = null,
        corners: TableCorners? = geometry.corners,
    ): BallInHandMovePlan? {
        if (screenWidthPx < 100 || screenHeightPx < 100) return null
        val margin = 26f
        val maxW = (screenWidthPx - margin).coerceAtLeast(margin + 10f)
        val maxH = (screenHeightPx - margin).coerceAtLeast(margin + 10f)

        val rawStart = tableToScreenPoint(currentCueTable, bounds, screenWidthPx, screenHeightPx, geometry, corners)
        val rawEnd = tableToScreenPoint(placement.cuePosition, bounds, screenWidthPx, screenHeightPx, geometry, corners)

        val safeStart = avoidPill(
            Vec2(rawStart.x.coerceIn(margin, maxW), rawStart.y.coerceIn(margin, maxH)),
            screenWidthPx,
            screenHeightPx,
            pillAvoidRectNorm,
            margin,
        )
        val safeEnd = Vec2(rawEnd.x.coerceIn(margin, maxW), rawEnd.y.coerceIn(margin, maxH))
        val distPx = hypot(safeEnd.x - safeStart.x, safeEnd.y - safeStart.y)
        if (distPx < 10f) return null

        val durationMs = (390L + (distPx * 0.30f).roundToLong()).coerceIn(420L, 640L)
        return BallInHandMovePlan(
            startX = safeStart.x,
            startY = safeStart.y,
            endX = safeEnd.x,
            endY = safeEnd.y,
            durationMs = durationMs,
            placement = placement,
        )
    }

    fun computeMaxCornerDeltaPx(
        savedCorners: TableCorners,
        probedBounds: NormalizedRect,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): Float {
        return savedCorners.maxCornerDeltaPx(
            other = TableCorners.fromRect(probedBounds),
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
        )
    }
}
