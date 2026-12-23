package com.example.vision

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import com.example.model.BallGroup
import com.example.model.BallKind
import com.example.model.FeltPreset
import com.example.model.NormalizedRect
import com.example.model.Pocket
import com.example.model.PocketSource
import com.example.model.PoolBall
import com.example.model.SpinConfig
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TableHomography
import com.example.model.TableSpec
import com.example.model.TurnOwner
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Precision Computer Vision pipeline engineered for CueSight:
 * 1. Aspect-preserving analysis grid so circular balls never distort in portrait or landscape.
 * 2. Spotlight-tolerant felt detection + pocket-skipping median rail edge snapping.
 * 3. Solid-core cue ball verification (rejecting hollow ghost aiming rings & glare skew)
 *    paired with live screen ball-radius measurement.
 * 4. Bidirectional cue-stick vs thin-aim-line disambiguator + Weighted Orthogonal PCA fit
 *    so extended lines and cushion reflections stay strictly collinear without manual locking.
 */
object PoolVisionAnalyzer {

    private data class CueCoreMeasurement(
        val position: Vec2,
        val radiusPx: Float?,
        val solidFillRatio: Float,
    )

    private data class FittedPreExistingLine(
        val alignedCuePos: Vec2?,
        val tableAimAngleRad: Float,
        val preExistingLineSpanUnit: Float,
    )

    fun analyzeBitmap(
        bitmap: Bitmap,
        feltPreset: FeltPreset,
        sensitivity: Float,
        includeCushions: Boolean,
        includeCombos: Boolean = true,
        matchPreExistingLine: Boolean = true,
        spin: SpinConfig = SpinConfig(),
        customBounds: NormalizedRect? = null,
        manualCuePosition: Vec2? = null,
        manualAimAngleRad: Float? = null,
        excludedRect: NormalizedRect? = null,
        previousAimAngleRad: Float? = null,
        probeTableDrift: Boolean = false,
        targetGroup: BallGroup = BallGroup.OPEN,
        tableCorners: TableCorners? = null,
        radiusEstimator: BallRadiusEstimator? = null,
    ): VisionFrameResult {
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return VisionFrameResult(
                tableBounds = customBounds ?: NormalizedRect(0.08f, 0.16f, 0.92f, 0.84f),
                geometry = TableSpec.DEFAULT_GEOMETRY,
                balls = emptyList(),
                solutions = emptyList(),
                feltCoveragePercent = 0,
                processingTimeMs = 1L,
                isTableLocked = customBounds != null,
                isManualTable = customBounds != null,
                isManualCue = manualCuePosition != null,
                frameWidth = 1,
                frameHeight = 1,
                playerGroup = targetGroup,
                tableCorners = tableCorners,
            )
        }

        val softwareBitmap = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        ) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
        } else {
            bitmap
        }

        val fw = softwareBitmap.width
        val fh = softwareBitmap.height
        val fullPixels = IntArray(fw * fh)
        softwareBitmap.getPixels(fullPixels, 0, fw, 0, 0, fw, fh)
        if (softwareBitmap !== bitmap) softwareBitmap.recycle()

        return analyzePixels(
            fullPixels = fullPixels,
            frameWidth = fw,
            frameHeight = fh,
            feltPreset = feltPreset,
            sensitivity = sensitivity,
            includeCushions = includeCushions,
            includeCombos = includeCombos,
            matchPreExistingLine = matchPreExistingLine,
            spin = spin,
            overrideBounds = customBounds ?: tableCorners?.toNormalizedRect(),
            manualCuePosition = manualCuePosition,
            manualAimAngleRad = manualAimAngleRad,
            excludedRect = excludedRect,
            previousAimAngleRad = previousAimAngleRad,
            probeTableDrift = probeTableDrift,
            targetGroup = targetGroup,
            tableCorners = tableCorners,
            radiusEstimator = radiusEstimator,
        )
    }

    /** Public pixel-buffer entry point usable directly in JVM replay unit tests without Bitmap. */
    fun analyzeFramePixels(
        fullPixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        feltPreset: FeltPreset = FeltPreset.AUTO,
        sensitivity: Float = 0.65f,
        includeCushions: Boolean = true,
        includeCombos: Boolean = true,
        matchPreExistingLine: Boolean = false,
        spin: SpinConfig = SpinConfig(),
        overrideBounds: NormalizedRect? = null,
        manualCuePosition: Vec2? = null,
        manualAimAngleRad: Float? = null,
        excludedRect: NormalizedRect? = null,
        previousAimAngleRad: Float? = null,
        probeTableDrift: Boolean = false,
        targetGroup: BallGroup = BallGroup.OPEN,
        tableCorners: TableCorners? = null,
        radiusEstimator: BallRadiusEstimator? = null,
    ): VisionFrameResult = analyzePixels(
        fullPixels = fullPixels,
        frameWidth = frameWidth,
        frameHeight = frameHeight,
        feltPreset = feltPreset,
        sensitivity = sensitivity,
        includeCushions = includeCushions,
        includeCombos = includeCombos,
        matchPreExistingLine = matchPreExistingLine,
        spin = spin,
        overrideBounds = overrideBounds ?: tableCorners?.toNormalizedRect(),
        manualCuePosition = manualCuePosition,
        manualAimAngleRad = manualAimAngleRad,
        excludedRect = excludedRect,
        previousAimAngleRad = previousAimAngleRad,
        probeTableDrift = probeTableDrift,
        targetGroup = targetGroup,
        tableCorners = tableCorners,
        radiusEstimator = radiusEstimator,
    )

    private fun computeGridDims(frameWidth: Int, frameHeight: Int): Pair<Int, Int> {
        val longTarget = 320
        return if (frameWidth >= frameHeight) {
            val gh = ((longTarget.toFloat() * frameHeight) / max(1, frameWidth)).roundToInt().coerceIn(112, 320)
            longTarget to gh
        } else {
            val gw = ((longTarget.toFloat() * frameWidth) / max(1, frameHeight)).roundToInt().coerceIn(112, 320)
            gw to longTarget
        }
    }

    private fun analyzePixels(
        fullPixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        feltPreset: FeltPreset,
        sensitivity: Float,
        includeCushions: Boolean,
        includeCombos: Boolean,
        matchPreExistingLine: Boolean,
        spin: SpinConfig,
        overrideBounds: NormalizedRect?,
        manualCuePosition: Vec2?,
        manualAimAngleRad: Float?,
        excludedRect: NormalizedRect?,
        previousAimAngleRad: Float?,
        probeTableDrift: Boolean,
        targetGroup: BallGroup,
        tableCorners: TableCorners? = null,
        radiusEstimator: BallRadiusEstimator? = null,
    ): VisionFrameResult {
        val startNs = System.nanoTime()
        val (gridW, gridH) = computeGridDims(frameWidth, frameHeight)
        val total = gridW * gridH

        val rgbGrid = IntArray(total)
        val hues = FloatArray(total)
        val sats = FloatArray(total)
        val vals = FloatArray(total)
        val hsv = FloatArray(3)

        val hueBins = IntArray(36)
        val binSatSums = FloatArray(36)
        val binValSums = FloatArray(36)
        val cxMin = (gridW * 0.20f).toInt()
        val cxMax = (gridW * 0.80f).toInt()
        val cyMin = (gridH * 0.20f).toInt()
        val cyMax = (gridH * 0.80f).toInt()

        for (gy in 0 until gridH) {
            val sy = ((gy + 0.5f) * frameHeight / gridH).toInt().coerceIn(0, frameHeight - 1)
            val srcRow = sy * frameWidth
            val dstRow = gy * gridW
            for (gx in 0 until gridW) {
                val sx = ((gx + 0.5f) * frameWidth / gridW).toInt().coerceIn(0, frameWidth - 1)
                val c = fullPixels[srcRow + sx]
                val i = dstRow + gx
                rgbGrid[i] = c
                rgbToHsvPure(
                    (c ushr 16) and 0xFF,
                    (c ushr 8) and 0xFF,
                    c and 0xFF,
                    hsv,
                )
                hues[i] = hsv[0]
                sats[i] = hsv[1]
                vals[i] = hsv[2]

                if (hsv[1] > 0.16f && hsv[2] in 0.08f..0.94f) {
                    val weight = if (gx in cxMin..cxMax && gy in cyMin..cyMax) 3 else 1
                    val bin = (hsv[0] / 10f).toInt().coerceIn(0, 35)
                    hueBins[bin] += weight
                    binSatSums[bin] += hsv[1] * weight
                    binValSums[bin] += hsv[2] * weight
                }
            }
        }

        var bestBin = 14
        var bestScore = -1
        for (b in 0 until 36) {
            val prev = (b + 35) % 36
            val next = (b + 1) % 36
            val score = hueBins[prev] + hueBins[b] * 2 + hueBins[next]
            if (score > bestScore) {
                bestScore = score
                bestBin = b
            }
        }

        val autoCenterHue = bestBin * 10f + 5f
        val autoAvgSat = if (hueBins[bestBin] > 0) binSatSums[bestBin] / hueBins[bestBin] else 0.5f
        val autoAvgVal = if (hueBins[bestBin] > 0) binValSums[bestBin] / hueBins[bestBin] else 0.45f

        fun hueDelta(h1: Float, h2: Float): Float {
            val d = abs(h1 - h2)
            return min(d, 360f - d)
        }

        fun isFeltColor(h: Float, s: Float, v: Float): Boolean {
            if (s < 0.12f || v < 0.06f || v > 0.95f) return false
            return when (feltPreset) {
                FeltPreset.EMERALD -> hueDelta(h, 138f) <= 38f
                FeltPreset.TOURNAMENT_BLUE -> hueDelta(h, 210f) <= 34f
                FeltPreset.BURGUNDY -> hueDelta(h, 354f) <= 28f
                FeltPreset.AUTO -> {
                    hueDelta(h, autoCenterHue) <= 30f &&
                        abs(s - autoAvgSat) <= 0.42f &&
                        abs(v - autoAvgVal) <= 0.36f
                }
            }
        }

        val feltMask = BooleanArray(total)
        var feltPixels = 0
        for (i in 0 until total) {
            if (isFeltColor(hues[i], sats[i], vals[i])) {
                feltMask[i] = true
                feltPixels++
            }
        }

        val feltCoveragePercent = ((feltPixels * 100f) / total).toInt().coerceIn(0, 100)
        val (coarseBounds, componentLocked) = if (overrideBounds != null) {
            overrideBounds to true
        } else {
            findLargestContiguousTableBounds(feltMask, gridW, gridH)
        }

        val detectedBounds = if (overrideBounds == null && componentLocked && frameWidth >= 80 && frameHeight >= 80) {
            refineTableEdgesWithPredicate(fullPixels, frameWidth, frameHeight, coarseBounds, ::isFeltColor)
        } else {
            coarseBounds
        }

        var probedBounds: NormalizedRect? = null
        var isProbedLocked = false
        if (overrideBounds != null && probeTableDrift && frameWidth >= 80 && frameHeight >= 80) {
            val (probeCoarse, probeOk) = findLargestContiguousTableBounds(feltMask, gridW, gridH)
            if (probeOk && feltCoveragePercent >= 16) {
                probedBounds = refineTableEdgesWithPredicate(
                    fullPixels,
                    frameWidth,
                    frameHeight,
                    probeCoarse,
                    ::isFeltColor,
                )
                isProbedLocked = true
            }
        }

        val activeCorners = tableCorners ?: TableCorners.fromRect(detectedBounds)
        val baseGeometry = TableGeometry.fromScreenBounds(
            bounds = detectedBounds,
            displayWidthPx = frameWidth,
            displayHeightPx = frameHeight,
            ballRadius = radiusEstimator?.currentRadius() ?: TableSpec.BALL_RADIUS,
            corners = activeCorners,
            radiusMeasured = radiusEstimator?.isMeasured == true,
            radiusSampleCount = radiusEstimator?.sampleCount ?: 0,
        )
        val homography = baseGeometry.homographyFor(detectedBounds, frameWidth, frameHeight)
        val isVerticalTable = homography.isVertical
        val boundsPixelW = detectedBounds.width * frameWidth
        val boundsPixelH = detectedBounds.height * frameHeight
        val shortSidePx = min(boundsPixelW, boundsPixelH).coerceAtLeast(1f)

        val xStart = (detectedBounds.left * gridW).toInt().coerceIn(1, gridW - 2)
        val xEnd = (detectedBounds.right * gridW).toInt().coerceIn(xStart + 4, gridW - 1)
        val yStart = (detectedBounds.top * gridH).toInt().coerceIn(1, gridH - 2)
        val yEnd = (detectedBounds.bottom * gridH).toInt().coerceIn(yStart + 4, gridH - 1)

        val candidateMask = BooleanArray(total)
        val satThreshold = 0.22f + (1f - sensitivity) * 0.24f
        val brightThreshold = 0.72f - sensitivity * 0.14f

        val exLeft = excludedRect?.let { (it.left * gridW).toInt() } ?: -1
        val exRight = excludedRect?.let { (it.right * gridW).toInt() } ?: -1
        val exTop = excludedRect?.let { (it.top * gridH).toInt() } ?: -1
        val exBottom = excludedRect?.let { (it.bottom * gridH).toInt() } ?: -1

        val shortGridSpan = if (isVerticalTable) (xEnd - xStart) else (yEnd - yStart)
        val expectedRadiusGrid = (baseGeometry.ballRadius * shortGridSpan).coerceAtLeast(1.6f)
        val surroundStep = (expectedRadiusGrid * 1.45f).roundToInt().coerceIn(5, 14)

        for (y in yStart until yEnd) {
            val rowOffset = y * gridW
            for (x in xStart until xEnd) {
                if (excludedRect != null && x in exLeft..exRight && y in exTop..exBottom) continue
                val idx = rowOffset + x
                if (feltMask[idx]) continue
                val s = sats[idx]
                val v = vals[idx]
                val isBrightWhite = v >= brightThreshold && s <= 0.34f
                val isVividBall = s >= satThreshold && v >= 0.22f && when (feltPreset) {
                    FeltPreset.AUTO -> {
                        hueDelta(hues[idx], autoCenterHue) > 20f ||
                            v > autoAvgVal + 0.16f ||
                            s > autoAvgSat + 0.22f
                    }
                    else -> true
                }
                val isDarkEight = v <= 0.19f && s <= 0.36f &&
                    hasSurroundingFelt(feltMask, gridW, gridH, x, y, surroundStep)
                if (isBrightWhite || isVividBall || isDarkEight) {
                    candidateMask[idx] = true
                }
            }
        }

        val clampedManualCue = manualCuePosition?.let { pos ->
            Vec2(
                pos.x.coerceIn(baseGeometry.ballRadius, baseGeometry.width - baseGeometry.ballRadius),
                pos.y.coerceIn(baseGeometry.ballRadius, baseGeometry.height - baseGeometry.ballRadius),
            )
        }

        val erodedMask = erodeCandidateMask(candidateMask, gridW, gridH)
        val erodedClusters = extractBallClusters(
            candidateMask = erodedMask,
            rgbGrid = rgbGrid,
            hues = hues,
            sats = sats,
            vals = vals,
            gridW = gridW,
            gridH = gridH,
            xStart = xStart,
            xEnd = xEnd,
            yStart = yStart,
            yEnd = yEnd,
            bounds = detectedBounds,
            geometry = baseGeometry,
            sensitivity = sensitivity,
            isVerticalTable = isVerticalTable,
            homography = homography,
        )
        var rawClusters = if (erodedClusters.size >= 2) {
            erodedClusters
        } else {
            extractBallClusters(
                candidateMask = candidateMask,
                rgbGrid = rgbGrid,
                hues = hues,
                sats = sats,
                vals = vals,
                gridW = gridW,
                gridH = gridH,
                xStart = xStart,
                xEnd = xEnd,
                yStart = yStart,
                yEnd = yEnd,
                bounds = detectedBounds,
                geometry = baseGeometry,
                sensitivity = sensitivity,
                isVerticalTable = isVerticalTable,
                homography = homography,
            )
        }

        // Pick & verify the solid white cue ball on full pixels so hollow ghost circles never steal cue identity
        var measuredRadiusPx: Float? = null
        var measuredRadiusUnit = radiusEstimator?.currentRadius() ?: baseGeometry.ballRadius
        var radiusMeasuredThisSession = radiusEstimator?.isMeasured == true
        var verifiedCueCluster: RawCluster? = null
        var refinedCuePos: Vec2? = clampedManualCue

        if (clampedManualCue == null) {
            val lightCandidates = rawClusters.filter { it.avgVal > 0.46f && it.avgSat < 0.38f }
            var bestCueScore = -1f
            for (cluster in lightCandidates) {
                val core = if (frameWidth >= 80 && frameHeight >= 80) {
                    refineCueBallOnPixels(
                        pixels = fullPixels,
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                        coarsePos = cluster.position,
                        bounds = detectedBounds,
                        geom = baseGeometry,
                        isVerticalTable = isVerticalTable,
                        homography = homography,
                    )
                } else {
                    CueCoreMeasurement(cluster.position, null, cluster.confidence)
                }

                // Reject hollow aiming ghost rings (green felt inside center)
                if (frameWidth >= 80 && core.solidFillRatio < 0.38f) continue

                val edgePenalty = if (
                    core.position.x < baseGeometry.ballRadius * 1.4f ||
                    core.position.x > baseGeometry.width - baseGeometry.ballRadius * 1.4f ||
                    core.position.y < baseGeometry.ballRadius * 1.4f ||
                    core.position.y > baseGeometry.height - baseGeometry.ballRadius * 1.4f
                ) 0.20f else 0f

                val score = core.solidFillRatio * 2.0f +
                    cluster.avgVal * 0.9f -
                    cluster.avgSat * 1.5f +
                    cluster.confidence * 0.35f -
                    edgePenalty

                if (score > bestCueScore) {
                    bestCueScore = score
                    verifiedCueCluster = cluster
                    refinedCuePos = core.position
                    core.radiusPx?.let { rPx ->
                        measuredRadiusPx = rPx
                        val cueScreenPx = homography.tableToScreen(core.position)
                        val tableR = homography.pixelRadiusToTableRadius(cueScreenPx, rPx)
                        measuredRadiusUnit = if (radiusEstimator != null) {
                            radiusEstimator.addSample(tableR)
                        } else {
                            tableR.coerceIn(0.018f, 0.055f)
                        }
                        radiusMeasuredThisSession = true
                    }
                }
            }

            // Fallback if aim line or cue stick overlapped the cue ball in cluster extraction
            if (verifiedCueCluster == null && frameWidth >= 80 && frameHeight >= 80) {
                val fallback = findCueBallFallback(
                    fullPixels = fullPixels,
                    frameWidth = frameWidth,
                    frameHeight = frameHeight,
                    vals = vals,
                    sats = sats,
                    gridW = gridW,
                    gridH = gridH,
                    xStart = xStart,
                    xEnd = xEnd,
                    yStart = yStart,
                    yEnd = yEnd,
                    bounds = detectedBounds,
                    geom = baseGeometry,
                    isVerticalTable = isVerticalTable,
                    excludedRect = excludedRect,
                    homography = homography,
                )
                if (fallback != null) {
                    val synth = RawCluster(
                        position = fallback.position,
                        avgVal = 0.90f,
                        avgSat = 0.08f,
                        avgHue = 0f,
                        avgColor = Color(0xFFF7F9F8),
                        confidence = fallback.solidFillRatio.coerceIn(0.55f, 0.96f),
                    )
                    verifiedCueCluster = synth
                    refinedCuePos = fallback.position
                    rawClusters = listOf(synth) + rawClusters.filter {
                        (it.position - fallback.position).length() >= baseGeometry.ballRadius * 1.4f
                    }
                    fallback.radiusPx?.let { rPx ->
                        measuredRadiusPx = rPx
                        val cueScreenPx = homography.tableToScreen(fallback.position)
                        val tableR = homography.pixelRadiusToTableRadius(cueScreenPx, rPx)
                        measuredRadiusUnit = if (radiusEstimator != null) {
                            radiusEstimator.addSample(tableR)
                        } else {
                            tableR.coerceIn(0.018f, 0.055f)
                        }
                        radiusMeasuredThisSession = true
                    }
                }
            }
        }

        val baseWithRadius = baseGeometry.copy(
            ballRadius = measuredRadiusUnit.coerceIn(0.018f, 0.055f),
            radiusMeasured = radiusMeasuredThisSession,
            radiusSampleCount = radiusEstimator?.sampleCount ?: if (radiusMeasuredThisSession) 1 else 0,
        )
        val detectedPockets = if (frameWidth >= 80 && frameHeight >= 80 && (overrideBounds != null || componentLocked)) {
            detectTablePockets(
                pixels = fullPixels,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                bounds = detectedBounds,
                geom = baseWithRadius,
                isVerticalTable = isVerticalTable,
                homography = homography,
            )
        } else {
            null
        }
        val finalGeometry = baseWithRadius.copy(detectedPockets = detectedPockets)

        var detectedBalls = buildPoolBalls(
            clusters = rawClusters,
            cueCluster = verifiedCueCluster,
            refinedCuePos = refinedCuePos,
            manualCuePosition = clampedManualCue,
            geometry = finalGeometry,
            fullPixels = fullPixels,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            bounds = detectedBounds,
            isVerticalTable = isVerticalTable,
            isFeltColor = ::isFeltColor,
            homography = homography,
        )

        val cueBall = detectedBalls.firstOrNull { it.kind == BallKind.CUE }

        val fittedLine = if (
            manualAimAngleRad == null &&
            matchPreExistingLine &&
            cueBall != null &&
            frameWidth >= 80 &&
            frameHeight >= 80
        ) {
            detectAndFitPreExistingAimLine(
                pixels = fullPixels,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                cuePos = cueBall.position,
                otherBalls = detectedBalls.filter { it.kind != BallKind.CUE },
                bounds = detectedBounds,
                geom = finalGeometry,
                isVerticalTable = isVerticalTable,
                feltAvgVal = autoAvgVal,
                previousAimAngleRad = previousAimAngleRad,
                homography = homography,
            )
        } else {
            null
        }

        if (clampedManualCue == null && fittedLine?.alignedCuePos != null && cueBall != null) {
            detectedBalls = detectedBalls.map {
                if (it.kind == BallKind.CUE) it.copy(position = fittedLine.alignedCuePos) else it
            }
        }

        val alignedCue = detectedBalls.firstOrNull { it.kind == BallKind.CUE }
        val detectedAngle = fittedLine?.tableAimAngleRad
        val preLineSpan = fittedLine?.preExistingLineSpanUnit ?: 0f
        val effectiveAimAngle = manualAimAngleRad ?: detectedAngle
        val isTrackedPreLine = manualAimAngleRad == null && detectedAngle != null

        val (hudTurnOwner, hudTurnConfidence) = if (frameWidth >= 80 && frameHeight >= 80) {
            detectHudTurnSignal(
                pixels = fullPixels,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                tableBounds = detectedBounds,
                excludedRect = excludedRect,
            )
        } else {
            TurnOwner.UNKNOWN to 0f
        }

        val ballInHandHint = if (alignedCue != null && clampedManualCue == null && frameWidth >= 80 && frameHeight >= 80) {
            detectBallInHandHalo(
                pixels = fullPixels,
                frameWidth = frameWidth,
                frameHeight = frameHeight,
                cuePos = alignedCue.position,
                otherBalls = detectedBalls.filter { it.kind != BallKind.CUE },
                bounds = detectedBounds,
                geom = finalGeometry,
                isVerticalTable = isVerticalTable,
                aimAngleRad = effectiveAimAngle,
                homography = homography,
            )
        } else {
            false
        }

        val solutions = if (alignedCue != null && detectedBalls.any { it.kind != BallKind.CUE }) {
            TrajectorySolver.solveOptimalShots(
                balls = detectedBalls,
                includeCushions = includeCushions,
                includeCombos = includeCombos,
                spin = spin,
                maxResults = 6,
                geometry = finalGeometry,
                targetGroup = targetGroup,
                verifyWithSimulation = false,
            )
        } else {
            emptyList()
        }

        val activeCushionRay = if (alignedCue != null && effectiveAimAngle != null) {
            TrajectorySolver.traceCushionShotRay(
                balls = detectedBalls,
                cuePos = alignedCue.position,
                aimAngleRad = effectiveAimAngle,
                includeCushions = includeCushions,
                includeCombos = includeCombos,
                spin = spin,
                maxBounces = 2,
                geometry = finalGeometry,
                preExistingLineSpanUnit = if (isTrackedPreLine) preLineSpan else 0f,
            )
        } else {
            null
        }

        val totalMs = (System.nanoTime() - startNs) / 1_000_000L
        return VisionFrameResult(
            tableBounds = detectedBounds,
            geometry = finalGeometry,
            balls = detectedBalls,
            solutions = solutions,
            activeCushionRay = activeCushionRay,
            detectedAimAngleRad = detectedAngle,
            preExistingLineSpanUnit = preLineSpan,
            isAimLineTracked = isTrackedPreLine,
            feltCoveragePercent = feltCoveragePercent,
            processingTimeMs = max(1L, totalMs),
            isTableLocked = overrideBounds != null || (componentLocked && feltCoveragePercent >= 12),
            isManualTable = overrideBounds != null,
            isManualCue = clampedManualCue != null,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            isVerticalTable = isVerticalTable,
            probedTableBounds = probedBounds,
            isProbedTableLocked = isProbedLocked,
            hudTurnOwner = hudTurnOwner,
            hudTurnConfidence = hudTurnConfidence,
            playerGroup = targetGroup,
            ballInHandHint = ballInHandHint,
            measuredRadiusPx = measuredRadiusPx,
            measuredRadiusTableUnits = if (radiusMeasuredThisSession) measuredRadiusUnit else null,
            tableCorners = activeCorners,
        )
    }

    /**
     * Probes rail bands (18%..36% and 64%..82%) along each cushion edge so corner and middle pockets
     * are skipped completely, snapping cleanly to the inner felt edges via median voting.
     */
    private fun refineTableEdgesWithPredicate(
        pixels: IntArray,
        w: Int,
        h: Int,
        coarse: NormalizedRect,
        isFeltColor: (Float, Float, Float) -> Boolean,
    ): NormalizedRect {
        val hsv = FloatArray(3)
        val cLeft = (coarse.left * w).toInt().coerceIn(2, w - 12)
        val cRight = (coarse.right * w).toInt().coerceIn(cLeft + 10, w - 2)
        val cTop = (coarse.top * h).toInt().coerceIn(2, h - 12)
        val cBottom = (coarse.bottom * h).toInt().coerceIn(cTop + 10, h - 2)
        val cw = cRight - cLeft
        val ch = cBottom - cTop

        fun samplePixelFelt(x: Int, y: Int): Boolean {
            val c = pixels[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
            rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
            return isFeltColor(hsv[0], hsv[1], hsv[2])
        }

        val xProbeOffsets = buildList {
            for (p in 18..36 step 3) add(cLeft + (cw * p / 100))
            for (p in 64..82 step 3) add(cLeft + (cw * p / 100))
        }
        val yProbeOffsets = buildList {
            for (p in 18..36 step 3) add(cTop + (ch * p / 100))
            for (p in 64..82 step 3) add(cTop + (ch * p / 100))
        }

        val maxExpandY = max(12, (h * 0.055f).toInt())
        val maxExpandX = max(12, (w * 0.055f).toInt())
        val midY = (cTop + cBottom) / 2
        val midX = (cLeft + cRight) / 2

        val topEdges = mutableListOf<Int>()
        val bottomEdges = mutableListOf<Int>()
        for (px in xProbeOffsets) {
            var yT = cTop
            while (yT > max(2, cTop - maxExpandY) && samplePixelFelt(px, yT - 1)) yT--
            while (yT < midY - 12 && !samplePixelFelt(px, yT)) yT++
            if (samplePixelFelt(px, yT)) topEdges.add(yT)

            var yB = cBottom
            while (yB < min(h - 2, cBottom + maxExpandY) && samplePixelFelt(px, yB + 1)) yB++
            while (yB > midY + 12 && !samplePixelFelt(px, yB)) yB--
            if (samplePixelFelt(px, yB)) bottomEdges.add(yB)
        }

        val leftEdges = mutableListOf<Int>()
        val rightEdges = mutableListOf<Int>()
        for (py in yProbeOffsets) {
            var xL = cLeft
            while (xL > max(2, cLeft - maxExpandX) && samplePixelFelt(xL - 1, py)) xL--
            while (xL < midX - 12 && !samplePixelFelt(xL, py)) xL++
            if (samplePixelFelt(xL, py)) leftEdges.add(xL)

            var xR = cRight
            while (xR < min(w - 2, cRight + maxExpandX) && samplePixelFelt(xR + 1, py)) xR++
            while (xR > midX + 12 && !samplePixelFelt(xR, py)) xR--
            if (samplePixelFelt(xR, py)) rightEdges.add(xR)
        }

        fun medianOr(list: List<Int>, fallback: Int): Int {
            if (list.isEmpty()) return fallback
            val sorted = list.sorted()
            return sorted[sorted.size / 2]
        }

        val rLeft = medianOr(leftEdges, cLeft)
        val rTop = medianOr(topEdges, cTop)
        val rRight = medianOr(rightEdges, cRight)
        val rBottom = medianOr(bottomEdges, cBottom)

        if (rRight - rLeft < w * 0.20f || rBottom - rTop < h * 0.20f) return coarse
        return NormalizedRect(
            left = (rLeft.toFloat() / w).coerceIn(0.01f, 0.72f),
            top = (rTop.toFloat() / h).coerceIn(0.01f, 0.72f),
            right = (rRight.toFloat() / w).coerceIn(0.28f, 0.99f),
            bottom = (rBottom.toFloat() / h).coerceIn(0.28f, 0.99f),
        )
    }

    /**
     * Scans a tight ROI around each of the 6 nominal pockets on [pixels] for dark pocket wells
     * (low luma & low saturation), refining true pocket centers while safely falling back to
     * calibrated geometry if occluded by a ball or HUD button.
     */
    private fun detectTablePockets(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        homography: TableHomography,
    ): List<Pocket> {
        val bLeft = bounds.left * frameWidth
        val bTop = bounds.top * frameHeight
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val shortSide = min(bw, bh)
        val searchR = (geom.ballRadius * shortSide * 2.15f).toInt().coerceIn(8, 56)
        val defaults = geom.defaultPockets()
        val hsv = FloatArray(3)

        return defaults.map { pocket ->
            val nomPx = homography.tableToScreen(pocket.position)
            val cx = nomPx.x.toInt()
            val cy = nomPx.y.toInt()
            val x0 = (cx - searchR).coerceIn(1, frameWidth - 2)
            val x1 = (cx + searchR).coerceIn(x0 + 1, frameWidth - 1)
            val y0 = (cy - searchR).coerceIn(1, frameHeight - 2)
            val y1 = (cy + searchR).coerceIn(y0 + 1, frameHeight - 1)

            var weightSum = 0.0
            var sx = 0.0
            var sy = 0.0
            var darkCount = 0

            for (py in y0..y1) {
                val rowOff = py * frameWidth
                for (px in x0..x1) {
                    val dSq = (px - cx) * (px - cx) + (py - cy) * (py - cy)
                    if (dSq > searchR * searchR) continue
                    val c = pixels[rowOff + px]
                    rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                    if (hsv[2] <= 0.22f && hsv[1] <= 0.42f) {
                        val w = (0.25 - hsv[2]).coerceAtLeast(0.02)
                        weightSum += w
                        sx += px * w
                        sy += py * w
                        darkCount++
                    }
                }
            }

            if (darkCount >= 12 && weightSum > 0.0) {
                val rx = (sx / weightSum).toFloat()
                val ry = (sy / weightSum).toFloat()
                val mapped = homography.screenToTable(Vec2(rx, ry))
                val blended = Vec2(
                    mapped.x.coerceIn(pocket.position.x - geom.ballRadius * 1.1f, pocket.position.x + geom.ballRadius * 1.1f),
                    mapped.y.coerceIn(pocket.position.y - geom.ballRadius * 1.1f, pocket.position.y + geom.ballRadius * 1.1f),
                )
                val circleArea = (PI * searchR * searchR).toFloat().coerceAtLeast(1f)
                val conf = ((darkCount / (circleArea * 0.22f))).coerceIn(0.40f, 0.99f)
                pocket.copy(
                    position = blended,
                    source = PocketSource.DETECTED,
                    confidence = conf,
                )
            } else {
                pocket.copy(
                    source = PocketSource.DEFAULT,
                    confidence = 0f,
                )
            }
        }
    }

    /**
     * Computes eroded white core midpoint, measures ball pixel radius, and verifies interior solid
     * white fill fraction so hollow ghost rings are cleanly rejected.
     */
    private fun refineCueBallOnPixels(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        coarsePos: Vec2,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        homography: TableHomography,
    ): CueCoreMeasurement {
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val shortSide = min(bw, bh)
        val estRadiusPx = (geom.ballRadius * shortSide).coerceIn(5f, 44f)

        val coarsePx = homography.tableToScreen(coarsePos)
        val winR = (estRadiusPx * 1.9f).toInt().coerceAtLeast(7)
        val x0 = (coarsePx.x.toInt() - winR).coerceIn(1, frameWidth - 2)
        val x1 = (coarsePx.x.toInt() + winR).coerceIn(x0 + 1, frameWidth - 1)
        val y0 = (coarsePx.y.toInt() - winR).coerceIn(1, frameHeight - 2)
        val y1 = (coarsePx.y.toInt() + winR).coerceIn(y0 + 1, frameHeight - 1)

        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        val isWhite = BooleanArray(rw * rh)
        val isColored = BooleanArray(rw * rh)
        val hsv = FloatArray(3)
        for (py in 0 until rh) {
            val rowOff = (y0 + py) * frameWidth
            for (px in 0 until rw) {
                val c = pixels[rowOff + (x0 + px)]
                rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                val idx = py * rw + px
                isWhite[idx] = hsv[2] >= 0.56f && hsv[1] <= 0.34f
                isColored[idx] = hsv[1] >= 0.38f
            }
        }

        var minCoreX = Int.MAX_VALUE
        var maxCoreX = Int.MIN_VALUE
        var minCoreY = Int.MAX_VALUE
        var maxCoreY = Int.MIN_VALUE
        var sumX = 0.0
        var sumY = 0.0
        var count = 0

        for (py in 1 until rh - 1) {
            for (px in 1 until rw - 1) {
                val idx = py * rw + px
                if (!isWhite[idx]) continue
                if (isWhite[idx - 1] && isWhite[idx + 1] && isWhite[idx - rw] && isWhite[idx + rw]) {
                    val ax = x0 + px
                    val ay = y0 + py
                    if (ax < minCoreX) minCoreX = ax
                    if (ax > maxCoreX) maxCoreX = ax
                    if (ay < minCoreY) minCoreY = ay
                    if (ay > maxCoreY) maxCoreY = ay
                    sumX += ax
                    sumY += ay
                    count++
                }
            }
        }

        if (count < 4) return CueCoreMeasurement(coarsePos, null, 0f)

        val midX = (minCoreX + maxCoreX) * 0.5f
        val midY = (minCoreY + maxCoreY) * 0.5f
        val centX = (sumX / count).toFloat()
        val centY = (sumY / count).toFloat()
        val finalX = centX * 0.65f + midX * 0.35f
        val finalY = centY * 0.65f + midY * 0.35f

        val spanW = (maxCoreX - minCoreX + 3).toFloat()
        val spanH = (maxCoreY - minCoreY + 3).toFloat()
        val ratio = max(spanW, spanH) / max(1f, min(spanW, spanH))
        val measuredRadius = if (ratio <= 1.40f) ((spanW + spanH) * 0.25f) else null

        // Verify interior disk fill inside 0.90 * R so striped balls with colored equatorial bands don't beat pure cue ball
        val fullR = ((measuredRadius ?: estRadiusPx) * 0.90f).coerceIn(3f, 28f)
        val fullRSq = fullR * fullR
        var innerTotal = 0
        var innerWhite = 0
        var innerColored = 0
        val iy0 = max(y0, (finalY - fullR).toInt())
        val iy1 = min(y1, (finalY + fullR).toInt())
        val ix0 = max(x0, (finalX - fullR).toInt())
        val ix1 = min(x1, (finalX + fullR).toInt())
        for (ay in iy0..iy1) {
            val dy = ay - finalY
            for (ax in ix0..ix1) {
                val dx = ax - finalX
                if (dx * dx + dy * dy <= fullRSq) {
                    val idx = (ay - y0) * rw + (ax - x0)
                    innerTotal++
                    if (isWhite[idx]) innerWhite++
                    if (isColored[idx]) innerColored++
                }
            }
        }
        val fillFraction = if (innerTotal > 0) {
            val whiteRatio = innerWhite.toFloat() / innerTotal
            val colorRatio = innerColored.toFloat() / innerTotal
            if (colorRatio > 0.16f) {
                (whiteRatio - colorRatio * 1.85f).coerceIn(0f, 1f)
            } else {
                (whiteRatio - colorRatio * 0.95f).coerceIn(0f, 1f)
            }
        } else 0f

        val rawTablePos = homography.screenToTable(Vec2(finalX, finalY))
        val refinedTablePos = Vec2(
            rawTablePos.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            rawTablePos.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
        return CueCoreMeasurement(refinedTablePos, measuredRadius, fillFraction)
    }

    /**
     * Scans 360 rays around the cue ball, separating thin aiming lines (narrow neutral bright ridge
     * flanked by felt, solid or dashed) from wide/wood cue sticks, cross-confirming collinear
     * stick-opposite directions, fitting a sub-pixel PCA line, and measuring where the game's line
     * terminates so our overlay adds seamlessly from that point forward.
     */
    private fun detectAndFitPreExistingAimLine(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        cuePos: Vec2,
        otherBalls: List<PoolBall>,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        feltAvgVal: Float,
        previousAimAngleRad: Float?,
        homography: TableHomography,
    ): FittedPreExistingLine? {
        val bLeft = bounds.left * frameWidth
        val bTop = bounds.top * frameHeight
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val bRight = bLeft + bw
        val bBottom = bTop + bh

        val shortSide = min(bw, bh)
        val longSide = max(bw, bh)
        val ballRadiusPx = (geom.ballRadius * shortSide).coerceIn(5f, 44f)
        val cuePx = homography.tableToScreen(cuePos)
        val ballPxCenters = otherBalls.map { homography.tableToScreen(it.position) }

        fun pixelLumaAndSat(x: Int, y: Int): Pair<Float, Float> {
            val cx = x.coerceIn(0, frameWidth - 1)
            val cy = y.coerceIn(0, frameHeight - 1)
            val c = pixels[cy * frameWidth + cx]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val sat = if (mx == 0) 0f else (mx - mn).toFloat() / mx.toFloat()
            return luma to sat
        }

        val rStart = ballRadiusPx * 1.24f
        val rEndMax = min(longSide * 0.62f, max(ballRadiusPx * 22f, 260f))
        val flankDist = max(4.0f, ballRadiusPx * 0.46f)
        val outerFlankDist = flankDist * 1.7f
        val minCenterLuma = (feltAvgVal + 0.10f).coerceIn(0.32f, 0.85f)
        val ballHitRadSq = (ballRadiusPx * 1.95f) * (ballRadiusPx * 1.95f)
        val ballInnerStopSq = (ballRadiusPx * 1.05f) * (ballRadiusPx * 1.05f)

        val prevScreenAngle = previousAimAngleRad?.let {
            homography.tableAngleToScreenAngle(cuePos, it)
        }

        val thinScores = FloatArray(360)
        val thinHitsArr = IntArray(360)
        val stickScores = FloatArray(360)
        val aimsAtBallArr = BooleanArray(360)

        for (deg in 0 until 360) {
            val phi = (deg * PI / 180.0).toFloat()
            val dx = cos(phi)
            val dy = sin(phi)
            val nx = -dy
            val ny = dx

            var thinScore = 0f
            var thinHits = 0
            var stickEvidence = 0f
            var stickHits = 0
            var hitObjectBall = false

            var r = rStart
            val step = 1.75f
            while (r <= rEndMax) {
                val px = cuePx.x + dx * r
                val py = cuePx.y + dy * r
                if (px < bLeft + 3f || px > bRight - 3f || py < bTop + 3f || py > bBottom - 3f) break

                var enteredBall = false
                for (bp in ballPxCenters) {
                    val ddx = px - bp.x
                    val ddy = py - bp.y
                    val dSq = ddx * ddx + ddy * ddy
                    if (dSq <= ballHitRadSq) hitObjectBall = true
                    if (dSq <= ballInnerStopSq) {
                        enteredBall = true
                        break
                    }
                }
                if (enteredBall) break

                val (l0, s0) = pixelLumaAndSat(px.toInt(), py.toInt())
                val (lp1, sp1) = pixelLumaAndSat((px + nx).toInt(), (py + ny).toInt())
                val (lm1, sm1) = pixelLumaAndSat((px - nx).toInt(), (py - ny).toInt())
                val lCenter = max(l0, max(lp1, lm1))
                val cSat = min(s0, min(sp1, sm1))

                val (lPlus, _) = pixelLumaAndSat((px + nx * flankDist).toInt(), (py + ny * flankDist).toInt())
                val (lMinus, _) = pixelLumaAndSat((px - nx * flankDist).toInt(), (py - ny * flankDist).toInt())
                val (lOutPlus, sOutPlus) = pixelLumaAndSat((px + nx * outerFlankDist).toInt(), (py + ny * outerFlankDist).toInt())
                val (lOutMinus, sOutMinus) = pixelLumaAndSat((px - nx * outerFlankDist).toInt(), (py - ny * outerFlankDist).toInt())

                val ridgePlus = lCenter - lPlus
                val ridgeMinus = lCenter - lMinus
                val innerAvg = (l0 + lp1 + lm1) / 3f
                val flankAvg = (lPlus + lMinus) * 0.5f

                // Wide shaft / colored cue stick detection
                val isWideNonFelt = (flankAvg > feltAvgVal + 0.08f && (lOutPlus > feltAvgVal + 0.05f || lOutMinus > feltAvgVal + 0.05f))
                val isWoodTinted = (s0 > 0.30f || sOutPlus > 0.32f || sOutMinus > 0.32f) && lCenter > feltAvgVal + 0.04f
                if (r >= ballRadiusPx * 2.2f && (isWideNonFelt || isWoodTinted)) {
                    stickHits++
                    stickEvidence += 0.18f
                }

                // Thin neutral aim line peak (narrow ridge, both flanks return to felt)
                if (lCenter >= minCenterLuma && cSat <= 0.38f && ridgePlus > 0.07f && ridgeMinus > 0.07f) {
                    val ridge = min(ridgePlus, ridgeMinus)
                    // Prefer thin lines over broad blobs
                    val thinnessBonus = if (innerAvg - flankAvg > 0.05f) 1.0f else 0.75f
                    val proximityWeight = 1f / (1f + (r - rStart) / (ballRadiusPx * 13f))
                    thinScore += ridge * proximityWeight * thinnessBonus
                    thinHits++
                }
                r += step
            }

            thinScores[deg] = thinScore
            thinHitsArr[deg] = thinHits
            stickScores[deg] = if (stickHits >= 3) stickEvidence else 0f
            aimsAtBallArr[deg] = hitObjectBall
        }

        // Combined directional score: reward thin aim line + opposite cue stick + target ball alignment, penalize forward stick
        var bestDeg = 0
        var bestCombined = 0f
        val combined = FloatArray(360)
        for (deg in 0 until 360) {
            val base = thinScores[deg]
            if (thinHitsArr[deg] < 3 || base < 0.40f) continue
            val oppStick = stickScores[(deg + 180) % 360]
            val selfStick = stickScores[deg]
            var score = base + oppStick * 0.55f - selfStick * 1.10f
            if (aimsAtBallArr[deg]) score *= 1.15f
            if (prevScreenAngle != null) {
                val phi = (deg * PI / 180.0).toFloat()
                val diff = abs(TrajectorySolver.normalizeAngle(phi - prevScreenAngle))
                if (diff < 0.12f) score *= 1.10f
            }
            combined[deg] = score
            if (score > bestCombined) {
                bestCombined = score
                bestDeg = deg
            }
        }

        if (bestCombined < 0.52f) return null

        var nonNeighborMax = 0f
        for (deg in 0 until 360) {
            val delta = min(abs(deg - bestDeg), 360 - abs(deg - bestDeg))
            if (delta > 20 && combined[deg] > nonNeighborMax) {
                nonNeighborMax = combined[deg]
            }
        }
        if (bestCombined < max(0.52f, nonNeighborMax * 1.28f)) return null

        // Sub-pixel Weighted Orthogonal PCA line fit across local ridge peaks
        val approxPhi = (bestDeg * PI / 180.0).toFloat()
        val dx = cos(approxPhi)
        val dy = sin(approxPhi)
        val nx = -dy
        val ny = dx

        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        val ws = mutableListOf<Float>()
        var maxTrackedDistPx = 0f

        var r = rStart
        while (r <= rEndMax) {
            val baseX = cuePx.x + dx * r
            val baseY = cuePx.y + dy * r
            if (baseX < bLeft + 3f || baseX > bRight - 3f || baseY < bTop + 3f || baseY > bBottom - 3f) break

            var enteredBall = false
            for (bp in ballPxCenters) {
                val ddx = baseX - bp.x
                val ddy = baseY - bp.y
                if (ddx * ddx + ddy * ddy <= ballInnerStopSq) {
                    enteredBall = true
                    break
                }
            }
            if (enteredBall) break

            var bestOff = 0f
            var bestPeak = -1f
            var off = -3.5f
            while (off <= 3.5f) {
                val sx = baseX + nx * off
                val sy = baseY + ny * off
                val (luma, sat) = pixelLumaAndSat(sx.toInt(), sy.toInt())
                if (sat <= 0.42f && luma > bestPeak) {
                    bestPeak = luma
                    bestOff = off
                }
                off += 0.65f
            }

            val candX = baseX + nx * bestOff
            val candY = baseY + ny * bestOff
            val (lPlus, _) = pixelLumaAndSat((candX + nx * flankDist).toInt(), (candY + ny * flankDist).toInt())
            val (lMinus, _) = pixelLumaAndSat((candX - nx * flankDist).toInt(), (candY - ny * flankDist).toInt())
            val ridge = min(bestPeak - lPlus, bestPeak - lMinus)
            if (bestPeak >= minCenterLuma && ridge > 0.065f) {
                xs.add(candX)
                ys.add(candY)
                ws.add(ridge)
                maxTrackedDistPx = r
            }
            r += 1.5f
        }

        if (xs.size < 4) {
            val tEnd = homography.screenToTable(Vec2(cuePx.x + cos(approxPhi) * 32f, cuePx.y + sin(approxPhi) * 32f))
            val fallbackAngle = atan2(tEnd.y - cuePos.y, tEnd.x - cuePos.x)
            val spanUnit = ((maxTrackedDistPx - ballRadiusPx * 0.15f).coerceAtLeast(0f) / shortSide)
            return FittedPreExistingLine(null, fallbackAngle, spanUnit)
        }

        var wSum = 0.0
        var mx = 0.0
        var my = 0.0
        for (i in xs.indices) {
            val wgt = ws[i].toDouble()
            wSum += wgt
            mx += xs[i] * wgt
            my += ys[i] * wgt
        }
        mx /= wSum
        my /= wSum

        var cxx = 0.0
        var cyy = 0.0
        var cxy = 0.0
        for (i in xs.indices) {
            val wgt = ws[i].toDouble()
            val ex = xs[i] - mx
            val ey = ys[i] - my
            cxx += wgt * ex * ex
            cyy += wgt * ey * ey
            cxy += wgt * ex * ey
        }

        val eigAngle = 0.5 * atan2(2.0 * cxy, cxx - cyy)
        var ux = cos(eigAngle).toFloat()
        var uy = sin(eigAngle).toFloat()
        if (ux * dx + uy * dy < 0f) {
            ux = -ux
            uy = -uy
        }

        val relX = cuePx.x - mx.toFloat()
        val relY = cuePx.y - my.toFloat()
        val perpDist = abs(relX * (-uy) + relY * ux)
        val alignedCuePos = if (perpDist <= ballRadiusPx * 0.55f) {
            val t = relX * ux + relY * uy
            val projX = mx.toFloat() + ux * t
            val projY = my.toFloat() + uy * t
            val raw = homography.screenToTable(Vec2(projX, projY))
            Vec2(raw.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius), raw.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius))
        } else {
            null
        }

        val tStart = homography.screenToTable(cuePx)
        val tAhead = homography.screenToTable(Vec2(cuePx.x + ux * 36f, cuePx.y + uy * 36f))
        val tableAimAngle = atan2(tAhead.y - tStart.y, tAhead.x - tStart.x)
        val preLineSpanUnit = (maxTrackedDistPx - ballRadiusPx * 0.20f).coerceAtLeast(0f) / shortSide
        return FittedPreExistingLine(alignedCuePos, tableAimAngle, preLineSpanUnit)
    }

    /** Pure-Kotlin HSV converter so JVM replay tests run identically without Android framework stubs. */
    private fun rgbToHsvPure(rInt: Int, gInt: Int, bInt: Int, out: FloatArray) {
        val r = rInt / 255f
        val g = gInt / 255f
        val b = bInt / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val h = when {
            delta < 1e-6f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }
        out[0] = if (h < 0f) h + 360f else h
        out[1] = if (maxC < 1e-6f) 0f else delta / maxC
        out[2] = maxC
    }

    private fun toBitmapPoint(
        v: Vec2,
        bLeft: Float,
        bTop: Float,
        bw: Float,
        bh: Float,
        tableW: Float,
        tableH: Float,
        isVerticalTable: Boolean,
    ): Vec2 {
        return if (isVerticalTable) {
            Vec2(
                x = bLeft + (v.y / tableH) * bw,
                y = bTop + (v.x / tableW) * bh,
            )
        } else {
            Vec2(
                x = bLeft + (v.x / tableW) * bw,
                y = bTop + (v.y / tableH) * bh,
            )
        }
    }

    private fun bitmapPointToTable(
        px: Float,
        py: Float,
        bLeft: Float,
        bTop: Float,
        bw: Float,
        bh: Float,
        geom: TableGeometry,
        isVerticalTable: Boolean,
    ): Vec2 {
        val nx = ((px - bLeft) / max(1f, bw)).coerceIn(0f, 1f)
        val ny = ((py - bTop) / max(1f, bh)).coerceIn(0f, 1f)
        val tx = if (isVerticalTable) ny * geom.width else nx * geom.width
        val ty = if (isVerticalTable) nx * geom.height else ny * geom.height
        return Vec2(
            tx.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            ty.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
    }

    private fun screenAngleToTableAngle(
        screenPhi: Float,
        bw: Float,
        bh: Float,
        tableW: Float,
        tableH: Float,
        isVerticalTable: Boolean,
    ): Float {
        val sx = cos(screenPhi)
        val sy = sin(screenPhi)
        val nx = sx / max(1f, bw)
        val ny = sy / max(1f, bh)
        val tx = if (isVerticalTable) ny * tableW else nx * tableW
        val ty = if (isVerticalTable) nx * tableH else ny * tableH
        return atan2(ty, tx)
    }

    private fun tableAngleToScreenAngle(
        tableAngle: Float,
        bw: Float,
        bh: Float,
        tableW: Float,
        tableH: Float,
        isVerticalTable: Boolean,
    ): Float {
        val tx = cos(tableAngle)
        val ty = sin(tableAngle)
        val sx = if (isVerticalTable) (ty / tableH) * bw else (tx / tableW) * bw
        val sy = if (isVerticalTable) (tx / tableW) * bh else (ty / tableH) * bh
        return atan2(sy, sx)
    }

    private fun findLargestContiguousTableBounds(
        feltMask: BooleanArray,
        gridW: Int,
        gridH: Int,
    ): Pair<NormalizedRect, Boolean> {
        val total = gridW * gridH
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val bestPixels = IntArray(total)
        var bestCount = 0

        for (y in 2 until gridH - 2) {
            for (x in 2 until gridW - 2) {
                val start = y * gridW + x
                if (!feltMask[start] || visited[start]) continue

                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true

                while (head < tail) {
                    val curr = queue[head++]
                    val cx = curr % gridW
                    val cy = curr / gridW

                    if (cx > 1) {
                        val n = curr - 1
                        if (feltMask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx < gridW - 2) {
                        val n = curr + 1
                        if (feltMask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 1) {
                        val n = curr - gridW
                        if (feltMask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy < gridH - 2) {
                        val n = curr + gridW
                        if (feltMask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                if (tail > bestCount) {
                    bestCount = tail
                    System.arraycopy(queue, 0, bestPixels, 0, tail)
                }
            }
        }

        if (bestCount < (total * 0.09f).toInt()) {
            return NormalizedRect(0.08f, 0.16f, 0.92f, 0.84f) to false
        }

        val rowCounts = IntArray(gridH)
        val colCounts = IntArray(gridW)
        for (i in 0 until bestCount) {
            val idx = bestPixels[i]
            rowCounts[idx / gridW]++
            colCounts[idx % gridW]++
        }

        val peakRow = rowCounts.maxOrNull() ?: 1
        val peakCol = colCounts.maxOrNull() ?: 1
        val rowThresh = max(4, (peakRow * 0.35f).toInt())
        val colThresh = max(4, (peakCol * 0.35f).toInt())

        var top = 0
        while (top < gridH - 8 && rowCounts[top] < rowThresh) top++
        var bottom = gridH - 1
        while (bottom > top + 8 && rowCounts[bottom] < rowThresh) bottom--

        var left = 0
        while (left < gridW - 8 && colCounts[left] < colThresh) left++
        var right = gridW - 1
        while (right > left + 8 && colCounts[right] < colThresh) right--

        if (right - left < gridW * 0.22f || bottom - top < gridH * 0.20f) {
            return NormalizedRect(0.08f, 0.16f, 0.92f, 0.84f) to false
        }

        val rect = NormalizedRect(
            left = (left.toFloat() / gridW).coerceIn(0.02f, 0.70f),
            top = (top.toFloat() / gridH).coerceIn(0.02f, 0.70f),
            right = ((right + 1).toFloat() / gridW).coerceIn(0.28f, 0.98f),
            bottom = ((bottom + 1).toFloat() / gridH).coerceIn(0.28f, 0.98f),
        )
        return rect to true
    }

    private fun hasSurroundingFelt(
        feltMask: BooleanArray,
        gridW: Int,
        gridH: Int,
        x: Int,
        y: Int,
        step: Int = 8,
    ): Boolean {
        var hits = 0
        val offsets = intArrayOf(-step, step)
        for (dx in offsets) {
            val nx = (x + dx).coerceIn(0, gridW - 1)
            if (feltMask[y * gridW + nx]) hits++
        }
        for (dy in offsets) {
            val ny = (y + dy).coerceIn(0, gridH - 1)
            if (feltMask[ny * gridW + x]) hits++
        }
        return hits >= 2
    }

    private fun erodeCandidateMask(
        mask: BooleanArray,
        gridW: Int,
        gridH: Int,
    ): BooleanArray {
        val eroded = BooleanArray(mask.size)
        for (y in 1 until gridH - 1) {
            val row = y * gridW
            for (x in 1 until gridW - 1) {
                val idx = row + x
                if (mask[idx] &&
                    mask[idx - 1] &&
                    mask[idx + 1] &&
                    mask[idx - gridW] &&
                    mask[idx + gridW]
                ) {
                    eroded[idx] = true
                }
            }
        }
        return eroded
    }

    private fun findCueBallFallback(
        fullPixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        vals: FloatArray,
        sats: FloatArray,
        gridW: Int,
        gridH: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        excludedRect: NormalizedRect?,
        homography: TableHomography,
    ): CueCoreMeasurement? {
        val exLeft = excludedRect?.let { (it.left * gridW).toInt() } ?: -1
        val exRight = excludedRect?.let { (it.right * gridW).toInt() } ?: -1
        val exTop = excludedRect?.let { (it.top * gridH).toInt() } ?: -1
        val exBottom = excludedRect?.let { (it.bottom * gridH).toInt() } ?: -1

        val visited = BooleanArray(gridW * gridH)
        var best: CueCoreMeasurement? = null
        var bestScore = 0f

        for (y in (yStart + 2) until (yEnd - 2).coerceAtLeast(yStart + 3)) {
            for (x in (xStart + 2) until (xEnd - 2).coerceAtLeast(xStart + 3)) {
                if (excludedRect != null && x in exLeft..exRight && y in exTop..exBottom) continue
                val idx = y * gridW + x
                if (visited[idx] || vals[idx] < 0.72f || sats[idx] > 0.28f) continue

                var whiteNeighbors = 0
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nIdx = (y + dy) * gridW + (x + dx)
                        if (vals[nIdx] >= 0.68f && sats[nIdx] <= 0.30f) whiteNeighbors++
                        visited[nIdx] = true
                    }
                }
                if (whiteNeighbors < 5) continue

                val rawCoarse = homography.screenNormToTable(Vec2((x + 0.5f) / gridW, (y + 0.5f) / gridH))
                val coarse = Vec2(
                    rawCoarse.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
                    rawCoarse.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
                )

                val core = refineCueBallOnPixels(
                    pixels = fullPixels,
                    frameWidth = frameWidth,
                    frameHeight = frameHeight,
                    coarsePos = coarse,
                    bounds = bounds,
                    geom = geom,
                    isVerticalTable = isVerticalTable,
                    homography = homography,
                )
                if (core.solidFillRatio >= 0.42f && core.solidFillRatio > bestScore) {
                    bestScore = core.solidFillRatio
                    best = core
                }
            }
        }
        return best
    }

    private fun extractBallClusters(
        candidateMask: BooleanArray,
        rgbGrid: IntArray,
        hues: FloatArray,
        sats: FloatArray,
        vals: FloatArray,
        gridW: Int,
        gridH: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
        bounds: NormalizedRect,
        geometry: TableGeometry,
        sensitivity: Float,
        isVerticalTable: Boolean,
        homography: TableHomography,
    ): List<RawCluster> {
        val visited = BooleanArray(gridW * gridH)
        val queue = IntArray(gridW * gridH)
        val rawClusters = mutableListOf<RawCluster>()

        val shortGridSpan = if (isVerticalTable) (xEnd - xStart) else (yEnd - yStart)
        val expectedRadiusGrid = (geometry.ballRadius * shortGridSpan).coerceAtLeast(1.6f)
        val expectedCircleArea = (PI * expectedRadiusGrid * expectedRadiusGrid).toFloat()
        val minArea = max(1, (expectedCircleArea * 0.14f).roundToInt())
        val maxSingleArea = max(36, (expectedCircleArea * 1.65f).roundToInt())
        val maxMergedArea = max(84, (expectedCircleArea * 6.50f).roundToInt())

        fun toTablePos(gx: Float, gy: Float): Vec2 {
            val raw = homography.screenNormToTable(Vec2((gx + 0.5f) / gridW, (gy + 0.5f) / gridH))
            return Vec2(
                x = raw.x.coerceIn(geometry.ballRadius, geometry.width - geometry.ballRadius),
                y = raw.y.coerceIn(geometry.ballRadius, geometry.height - geometry.ballRadius),
            )
        }

        for (y in yStart until yEnd) {
            for (x in xStart until xEnd) {
                val startIdx = y * gridW + x
                if (!candidateMask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var sumX = 0f
                var sumY = 0f
                var count = 0
                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var sumR = 0L
                var sumG = 0L
                var sumB = 0L
                var sumVal = 0f
                var sumSat = 0f
                var sumHueSin = 0f
                var sumHueCos = 0f

                while (head < tail) {
                    val curr = queue[head++]
                    val cx = curr % gridW
                    val cy = curr / gridW

                    sumX += cx
                    sumY += cy
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val rgb = rgbGrid[curr]
                    sumR += (rgb ushr 16) and 0xFF
                    sumG += (rgb ushr 8) and 0xFF
                    sumB += rgb and 0xFF
                    sumVal += vals[curr]
                    sumSat += sats[curr]

                    val rad = Math.toRadians(hues[curr].toDouble())
                    sumHueSin += sin(rad).toFloat()
                    sumHueCos += cos(rad).toFloat()

                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val nx = cx + dx
                            val ny = cy + dy
                            if (nx in xStart until xEnd && ny in yStart until yEnd) {
                                val nIdx = ny * gridW + nx
                                if (candidateMask[nIdx] && !visited[nIdx]) {
                                    visited[nIdx] = true
                                    queue[tail++] = nIdx
                                }
                            }
                        }
                    }
                }

                if (count < minArea || count > maxMergedArea) continue
                val bw = (maxX - minX + 1).toFloat()
                val bh = (maxY - minY + 1).toFloat()
                val aspect = max(bw, bh) / min(bw, bh)
                val maxAspect = 1.75f + sensitivity * 0.45f
                val fillRatio = count / (bw * bh)

                // Split oversized touching-ball blobs into well-separated candidate balls
                if (count > maxSingleArea || (aspect > maxAspect && count > minArea * 2)) {
                    val estCount = (count / expectedCircleArea).roundToInt().coerceIn(2, 6)
                    val used = BooleanArray(tail)
                    val minSepSq = (expectedRadiusGrid * 1.55f) * (expectedRadiusGrid * 1.55f)
                    val collectRSq = (expectedRadiusGrid * 1.15f) * (expectedRadiusGrid * 1.15f)
                    val seeds = mutableListOf<Pair<Float, Float>>()

                    repeat(estCount) {
                        var bestSeedIdx = -1
                        var bestScore = -1f
                        for (k in 0 until tail) {
                            if (used[k]) continue
                            val pIdx = queue[k]
                            val px = (pIdx % gridW).toFloat()
                            val py = (pIdx / gridW).toFloat()
                            if (seeds.any { (sx, sy) -> (px - sx) * (px - sx) + (py - sy) * (py - sy) < minSepSq }) {
                                continue
                            }
                            var localSupport = 0f
                            val ix = px.toInt()
                            val iy = py.toInt()
                            for (oy in -2..2) {
                                val ny = iy + oy
                                if (ny !in yStart until yEnd) continue
                                for (ox in -2..2) {
                                    val nx = ix + ox
                                    if (nx !in xStart until xEnd) continue
                                    if (candidateMask[ny * gridW + nx]) localSupport += 1f
                                }
                            }
                            if (localSupport > bestScore) {
                                bestScore = localSupport
                                bestSeedIdx = pIdx
                            }
                        }
                        if (bestSeedIdx < 0) return@repeat
                        val seedX = (bestSeedIdx % gridW).toFloat()
                        val seedY = (bestSeedIdx / gridW).toFloat()
                        seeds.add(seedX to seedY)

                        var subCount = 0
                        var sSumX = 0f
                        var sSumY = 0f
                        var sR = 0L
                        var sG = 0L
                        var sB = 0L
                        var sVal = 0f
                        var sSat = 0f
                        var sHSin = 0f
                        var sHCos = 0f
                        for (k in 0 until tail) {
                            val pIdx = queue[k]
                            val px = (pIdx % gridW).toFloat()
                            val py = (pIdx / gridW).toFloat()
                            val dSq = (px - seedX) * (px - seedX) + (py - seedY) * (py - seedY)
                            if (dSq <= collectRSq) {
                                used[k] = true
                                subCount++
                                sSumX += px
                                sSumY += py
                                val c = rgbGrid[pIdx]
                                sR += (c ushr 16) and 0xFF
                                sG += (c ushr 8) and 0xFF
                                sB += c and 0xFF
                                sVal += vals[pIdx]
                                sSat += sats[pIdx]
                                val rad = Math.toRadians(hues[pIdx].toDouble())
                                sHSin += sin(rad).toFloat()
                                sHCos += cos(rad).toFloat()
                            }
                        }
                        if (subCount >= minArea) {
                            val subAvgHue = ((Math.toDegrees(atan2(sHSin.toDouble(), sHCos.toDouble())) + 360.0) % 360.0).toFloat()
                            rawClusters.add(
                                RawCluster(
                                    position = toTablePos(sSumX / subCount, sSumY / subCount),
                                    avgVal = sVal / subCount,
                                    avgSat = sSat / subCount,
                                    avgHue = subAvgHue,
                                    avgColor = Color(
                                        red = (sR / subCount).toInt().coerceIn(0, 255),
                                        green = (sG / subCount).toInt().coerceIn(0, 255),
                                        blue = (sB / subCount).toInt().coerceIn(0, 255),
                                    ),
                                    confidence = 0.72f,
                                ),
                            )
                        }
                    }
                    continue
                }

                if (aspect > maxAspect || fillRatio < 0.34f) continue

                val avgVal = sumVal / count
                val avgSat = sumSat / count
                val avgHue = ((Math.toDegrees(atan2(sumHueSin.toDouble(), sumHueCos.toDouble())) + 360.0) % 360.0).toFloat()
                val tablePos = toTablePos(sumX / count, sumY / count)
                val avgColor = Color(
                    red = (sumR / count).toInt().coerceIn(0, 255),
                    green = (sumG / count).toInt().coerceIn(0, 255),
                    blue = (sumB / count).toInt().coerceIn(0, 255),
                )

                rawClusters.add(
                    RawCluster(
                        position = tablePos,
                        avgVal = avgVal,
                        avgSat = avgSat,
                        avgHue = avgHue,
                        avgColor = avgColor,
                        confidence = (fillRatio * 0.6f + (1f / aspect) * 0.4f).coerceIn(0.45f, 0.99f),
                    ),
                )
            }
        }

        if (rawClusters.isEmpty()) return emptyList()

        val merged = mutableListOf<RawCluster>()
        for (c in rawClusters.sortedByDescending { it.confidence }) {
            if (merged.none { (it.position - c.position).length() < geometry.ballRadius * 1.45f }) {
                merged.add(c)
            }
        }
        return merged.take(16)
    }

    private fun buildPoolBalls(
        clusters: List<RawCluster>,
        cueCluster: RawCluster?,
        refinedCuePos: Vec2?,
        manualCuePosition: Vec2?,
        geometry: TableGeometry,
        fullPixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        bounds: NormalizedRect,
        isVerticalTable: Boolean,
        isFeltColor: (Float, Float, Float) -> Boolean,
        homography: TableHomography,
    ): List<PoolBall> {
        val out = mutableListOf<PoolBall>()
        if (manualCuePosition != null) {
            out.add(
                PoolBall(
                    id = 0,
                    number = 0,
                    kind = BallKind.CUE,
                    position = manualCuePosition,
                    displayColor = Color(0xFFF7F9F8),
                    label = "Cue",
                    confidence = 1.0f,
                ),
            )
        }

        var nextSolidIdx = 1
        var nextStripeIdx = 9
        clusters.forEachIndexed { index, cluster ->
            if (manualCuePosition != null && (cluster.position - manualCuePosition).length() < geometry.ballRadius * 1.6f) {
                return@forEachIndexed
            }
            val isCue = manualCuePosition == null && cluster === cueCluster
            if (isCue) {
                val pos = refinedCuePos ?: cluster.position
                out.add(
                    PoolBall(
                        id = 0,
                        number = 0,
                        kind = BallKind.CUE,
                        position = pos,
                        displayColor = Color(0xFFF7F9F8),
                        label = "Cue",
                        confidence = cluster.confidence,
                    ),
                )
            } else {
                val refinedPos = if (frameWidth >= 80 && frameHeight >= 80) {
                    refineObjectBallCenterOnPixels(
                        pixels = fullPixels,
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                        coarsePos = cluster.position,
                        bounds = bounds,
                        geom = geometry,
                        isVerticalTable = isVerticalTable,
                        isFeltColor = isFeltColor,
                        homography = homography,
                    )
                } else {
                    cluster.position
                }
                val classified = if (frameWidth >= 80 && frameHeight >= 80) {
                    classifyObjectBallOnPixels(
                        pixels = fullPixels,
                        frameWidth = frameWidth,
                        frameHeight = frameHeight,
                        pos = refinedPos,
                        bounds = bounds,
                        geom = geometry,
                        isVerticalTable = isVerticalTable,
                        fallbackCluster = cluster,
                        solidSeq = nextSolidIdx,
                        stripeSeq = nextStripeIdx,
                        homography = homography,
                    )
                } else {
                    val isEight = cluster.avgVal < 0.20f && cluster.avgSat < 0.30f
                    if (isEight) {
                        BallKind.EIGHT to 8
                    } else {
                        val base = assignBallNumberByHue(cluster.avgHue, isStripe = false, fallbackIndex = nextSolidIdx++)
                        BallKind.SOLID to base
                    }
                }
                val kind = classified.first
                val assignedNum = classified.second
                if (kind == BallKind.SOLID) nextSolidIdx++
                if (kind == BallKind.STRIPE) nextStripeIdx++
                out.add(
                    PoolBall(
                        id = if (kind == BallKind.EIGHT) 8 else index + 10,
                        number = assignedNum,
                        kind = kind,
                        position = refinedPos,
                        displayColor = if (kind == BallKind.EIGHT) Color(0xFF1A1D20) else canonicalBallColor(assignedNum, cluster.avgColor),
                        label = assignedNum.toString(),
                        confidence = cluster.confidence,
                    ),
                )
            }
        }
        return out
    }

    /**
     * Refines an object ball's coarse cluster position onto full-resolution pixels using an eroded
     * non-felt interior mask so thin bright aim lines or cue tips touching the rim do not pull center estimates.
     */
    private fun refineObjectBallCenterOnPixels(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        coarsePos: Vec2,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        isFeltColor: (Float, Float, Float) -> Boolean,
        homography: TableHomography,
    ): Vec2 {
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val shortSide = min(bw, bh)
        val estRadiusPx = (geom.ballRadius * shortSide).coerceIn(4f, 44f)
        val coarsePx = homography.tableToScreen(coarsePos)

        val winR = (estRadiusPx * 1.45f).toInt().coerceIn(5, 64)
        val x0 = (coarsePx.x.toInt() - winR).coerceIn(1, frameWidth - 2)
        val x1 = (coarsePx.x.toInt() + winR).coerceIn(x0 + 1, frameWidth - 1)
        val y0 = (coarsePx.y.toInt() - winR).coerceIn(1, frameHeight - 2)
        val y1 = (coarsePx.y.toInt() + winR).coerceIn(y0 + 1, frameHeight - 1)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (rw < 4 || rh < 4) return coarsePos

        val maxDiskRSq = (estRadiusPx * 1.25f) * (estRadiusPx * 1.25f)
        val isObj = BooleanArray(rw * rh)
        val hsv = FloatArray(3)
        for (py in 0 until rh) {
            val ay = y0 + py
            val dy = ay - coarsePx.y
            val rowOff = ay * frameWidth
            for (px in 0 until rw) {
                val ax = x0 + px
                val dx = ax - coarsePx.x
                if (dx * dx + dy * dy > maxDiskRSq) continue
                val c = pixels[rowOff + ax]
                rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                if (!isFeltColor(hsv[0], hsv[1], hsv[2]) && (hsv[1] >= 0.20f || hsv[2] >= 0.54f || hsv[2] <= 0.24f)) {
                    isObj[py * rw + px] = true
                }
            }
        }

        var minCoreX = Int.MAX_VALUE
        var maxCoreX = Int.MIN_VALUE
        var minCoreY = Int.MAX_VALUE
        var maxCoreY = Int.MIN_VALUE
        var sumX = 0.0
        var sumY = 0.0
        var count = 0

        for (py in 1 until rh - 1) {
            for (px in 1 until rw - 1) {
                val idx = py * rw + px
                if (!isObj[idx]) continue
                var nb = 0
                if (isObj[idx - 1]) nb++
                if (isObj[idx + 1]) nb++
                if (isObj[idx - rw]) nb++
                if (isObj[idx + rw]) nb++
                if (nb >= 3) {
                    val ax = x0 + px
                    val ay = y0 + py
                    if (ax < minCoreX) minCoreX = ax
                    if (ax > maxCoreX) maxCoreX = ax
                    if (ay < minCoreY) minCoreY = ay
                    if (ay > maxCoreY) maxCoreY = ay
                    sumX += ax
                    sumY += ay
                    count++
                }
            }
        }

        if (count < 6) return coarsePos

        val midX = (minCoreX + maxCoreX) * 0.5f
        val midY = (minCoreY + maxCoreY) * 0.5f
        val centX = (sumX / count).toFloat()
        val centY = (sumY / count).toFloat()
        var finalX = centX * 0.60f + midX * 0.40f
        var finalY = centY * 0.60f + midY * 0.40f

        val shiftX = finalX - coarsePx.x
        val shiftY = finalY - coarsePx.y
        val shiftLen = sqrt(shiftX * shiftX + shiftY * shiftY)
        val maxShift = estRadiusPx * 0.42f
        if (shiftLen > maxShift && shiftLen > 1e-4f) {
            val scale = maxShift / shiftLen
            finalX = coarsePx.x + shiftX * scale
            finalY = coarsePx.y + shiftY * scale
        }

        val refinedTable = homography.screenToTable(Vec2(finalX, finalY))
        return Vec2(
            refinedTable.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            refinedTable.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
    }

    /**
     * Full-pixel classifier distinguishing Solid (1-7), Stripe (9-15), and 8-Ball (8) by measuring
     * white cap/band coverage vs vivid pigment saturation vs dark surface fraction inside the disk.
     */
    private fun classifyObjectBallOnPixels(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        pos: Vec2,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        fallbackCluster: RawCluster,
        solidSeq: Int,
        stripeSeq: Int,
        homography: TableHomography,
    ): Pair<BallKind, Int> {
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val shortSide = min(bw, bh)
        val radiusPx = (geom.ballRadius * shortSide * 0.90f).coerceIn(3.5f, 38f)
        val center = homography.tableToScreen(pos)

        val x0 = (center.x - radiusPx).toInt().coerceIn(0, frameWidth - 1)
        val x1 = (center.x + radiusPx).toInt().coerceIn(x0, frameWidth - 1)
        val y0 = (center.y - radiusPx).toInt().coerceIn(0, frameHeight - 1)
        val y1 = (center.y + radiusPx).toInt().coerceIn(y0, frameHeight - 1)
        val rSq = radiusPx * radiusPx

        val hsv = FloatArray(3)
        var total = 0
        var whiteCount = 0
        var darkCount = 0
        var vividCount = 0
        var hueSin = 0.0
        var hueCos = 0.0

        for (py in y0..y1) {
            val dy = py - center.y
            val rowOff = py * frameWidth
            for (px in x0..x1) {
                val dx = px - center.x
                if (dx * dx + dy * dy > rSq) continue
                val c = pixels[rowOff + px]
                rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                total++
                when {
                    hsv[2] >= 0.62f && hsv[1] <= 0.30f -> whiteCount++
                    hsv[2] <= 0.22f && hsv[1] <= 0.38f -> darkCount++
                    hsv[1] >= 0.38f && hsv[2] >= 0.22f -> {
                        vividCount++
                        val rad = Math.toRadians(hsv[0].toDouble())
                        hueSin += sin(rad)
                        hueCos += cos(rad)
                    }
                }
            }
        }

        if (total < 6) {
            return if (fallbackCluster.avgVal < 0.20f && fallbackCluster.avgSat < 0.30f) {
                BallKind.EIGHT to 8
            } else {
                BallKind.SOLID to assignBallNumberByHue(fallbackCluster.avgHue, isStripe = false, fallbackIndex = solidSeq)
            }
        }

        val whiteFrac = whiteCount.toFloat() / total
        val darkFrac = darkCount.toFloat() / total
        val vividFrac = vividCount.toFloat() / total
        val dominantHue = if (vividCount >= 3) {
            ((Math.toDegrees(atan2(hueSin, hueCos)) + 360.0) % 360.0).toFloat()
        } else {
            fallbackCluster.avgHue
        }

        return when {
            darkFrac >= 0.42f && vividFrac < 0.22f -> BallKind.EIGHT to 8
            whiteFrac >= 0.21f && vividFrac >= 0.14f -> {
                BallKind.STRIPE to assignBallNumberByHue(dominantHue, isStripe = true, fallbackIndex = stripeSeq)
            }
            vividFrac >= 0.18f -> {
                BallKind.SOLID to assignBallNumberByHue(dominantHue, isStripe = false, fallbackIndex = solidSeq)
            }
            fallbackCluster.avgVal < 0.22f && fallbackCluster.avgSat < 0.34f -> BallKind.EIGHT to 8
            whiteFrac >= 0.32f -> {
                BallKind.STRIPE to assignBallNumberByHue(dominantHue, isStripe = true, fallbackIndex = stripeSeq)
            }
            else -> {
                BallKind.SOLID to assignBallNumberByHue(dominantHue, isStripe = false, fallbackIndex = solidSeq)
            }
        }
    }

    /**
     * Scans the top HUD strip above [tableBounds] (excluding the CueSight floating pill [excludedRect])
     * to identify whether the Left (player) or Right (opponent) timer ring/progress bar is lit.
     */
    private fun detectHudTurnSignal(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        tableBounds: NormalizedRect,
        excludedRect: NormalizedRect?,
    ): Pair<TurnOwner, Float> {
        val hudTopPx = (frameHeight * 0.01f).toInt().coerceIn(0, frameHeight - 2)
        val hudBottomPx = ((tableBounds.top - 0.012f) * frameHeight).toInt().coerceIn(hudTopPx, frameHeight - 1)
        if (hudBottomPx - hudTopPx < max(8, (frameHeight * 0.035f).toInt())) {
            return TurnOwner.UNKNOWN to 0f
        }

        val exL = excludedRect?.let { (it.left * frameWidth).toInt() } ?: -1
        val exR = excludedRect?.let { (it.right * frameWidth).toInt() } ?: -1
        val exT = excludedRect?.let { (it.top * frameHeight).toInt() } ?: -1
        val exB = excludedRect?.let { (it.bottom * frameHeight).toInt() } ?: -1

        val leftX0 = (frameWidth * 0.05f).toInt().coerceIn(0, frameWidth - 1)
        val leftX1 = (frameWidth * 0.42f).toInt().coerceIn(leftX0, frameWidth - 1)
        val rightX0 = (frameWidth * 0.58f).toInt().coerceIn(0, frameWidth - 1)
        val rightX1 = (frameWidth * 0.95f).toInt().coerceIn(rightX0, frameWidth - 1)

        val step = max(1, min(frameWidth, frameHeight) / 240)
        val hsv = FloatArray(3)

        fun scanEnergy(x0: Int, x1: Int): Float {
            var energy = 0f
            var y = hudTopPx
            while (y < hudBottomPx) {
                val rowOff = y * frameWidth
                var x = x0
                while (x <= x1) {
                    if (excludedRect != null && x in exL..exR && y in exT..exB) {
                        x += step
                        continue
                    }
                    val c = pixels[rowOff + x]
                    rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                    // Active turn timer rings/bars glow bright green, cyan, or gold-amber
                    val h = hsv[0]
                    val s = hsv[1]
                    val v = hsv[2]
                    val isTimerColor = s >= 0.48f && v >= 0.52f && (h in 25f..185f)
                    if (isTimerColor) {
                        energy += s * v
                    }
                    x += step
                }
                y += step
            }
            return energy
        }

        val leftEnergy = scanEnergy(leftX0, leftX1)
        val rightEnergy = scanEnergy(rightX0, rightX1)
        val total = leftEnergy + rightEnergy
        if (total < 20f) return TurnOwner.UNKNOWN to 0f

        val diffRatio = abs(leftEnergy - rightEnergy) / total
        if (diffRatio < 0.26f || max(leftEnergy, rightEnergy) < 16f) {
            return TurnOwner.UNKNOWN to 0f
        }
        val owner = if (leftEnergy > rightEnergy) TurnOwner.MY_TURN else TurnOwner.OPPONENT_TURN
        return owner to diffRatio.coerceIn(0.26f, 0.98f)
    }

    /**
     * Checks an annulus around the cue ball across 8 angular octants for a glowing Ball-in-Hand
     * placement halo/hand indicator (bright/cyan/gold ring surrounding the cue ball on all sides).
     */
    private fun detectBallInHandHalo(
        pixels: IntArray,
        frameWidth: Int,
        frameHeight: Int,
        cuePos: Vec2,
        otherBalls: List<PoolBall>,
        bounds: NormalizedRect,
        geom: TableGeometry,
        isVerticalTable: Boolean,
        aimAngleRad: Float?,
        homography: TableHomography,
    ): Boolean {
        val bw = bounds.width * frameWidth
        val bh = bounds.height * frameHeight
        val shortSide = min(bw, bh)
        val ballRadiusPx = (geom.ballRadius * shortSide).coerceIn(5f, 44f)
        val cuePx = homography.tableToScreen(cuePos)
        val otherPx = otherBalls.map { homography.tableToScreen(it.position) }
        val aimScreenRad = aimAngleRad?.let { homography.tableAngleToScreenAngle(cuePos, it) }

        val innerR = ballRadiusPx * 1.20f
        val outerR = ballRadiusPx * 2.25f
        val avoidOtherSq = (ballRadiusPx * 1.25f) * (ballRadiusPx * 1.25f)
        val octantHits = IntArray(8)
        val octantSamples = IntArray(8)
        val hsv = FloatArray(3)

        val stepsAngle = 48
        val rStep = max(1.5f, (outerR - innerR) / 4f)
        for (aIdx in 0 until stepsAngle) {
            val phi = ((aIdx * 2.0 * PI) / stepsAngle).toFloat()
            if (aimScreenRad != null) {
                val dFwd = abs(TrajectorySolver.normalizeAngle(phi - aimScreenRad))
                val dBack = abs(TrajectorySolver.normalizeAngle(phi - (aimScreenRad + PI.toFloat())))
                if (dFwd < 0.24f || dBack < 0.24f) continue
            }
            val oct = ((aIdx * 8) / stepsAngle).coerceIn(0, 7)
            val dx = cos(phi)
            val dy = sin(phi)
            var r = innerR
            while (r <= outerR) {
                val px = (cuePx.x + dx * r).toInt()
                val py = (cuePx.y + dy * r).toInt()
                if (px !in 0 until frameWidth || py !in 0 until frameHeight) {
                    r += rStep
                    continue
                }
                if (otherPx.any { (px - it.x) * (px - it.x) + (py - it.y) * (py - it.y) <= avoidOtherSq }) {
                    r += rStep
                    continue
                }
                octantSamples[oct]++
                val c = pixels[py * frameWidth + px]
                rgbToHsvPure((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, hsv)
                val isHaloGlow = (hsv[2] >= 0.78f && hsv[1] <= 0.28f) ||
                    (hsv[2] >= 0.68f && hsv[1] >= 0.40f && (hsv[0] in 32f..65f || hsv[0] in 155f..210f))
                if (isHaloGlow) {
                    octantHits[oct]++
                }
                r += rStep
            }
        }

        var activeOctants = 0
        for (o in 0 until 8) {
            if (octantSamples[o] > 0 && octantHits[o] >= 1) {
                activeOctants++
            }
        }
        return activeOctants >= 6
    }

    private fun assignBallNumberByHue(hue: Float, isStripe: Boolean, fallbackIndex: Int): Int {
        val base = when {
            hue < 18f || hue >= 340f -> 3
            hue in 18f..42f -> 5
            hue in 42f..72f -> 1
            hue in 72f..165f -> 6
            hue in 165f..255f -> 2
            hue in 255f..310f -> 4
            else -> ((fallbackIndex - 1).coerceAtLeast(0) % 7) + 1
        }
        return if (isStripe) base + 8 else base
    }

    private fun canonicalBallColor(number: Int, sampled: Color): Color {
        return when (number) {
            1, 9 -> Color(0xFFF6C90E)
            2, 10 -> Color(0xFF1E78FF)
            3, 11 -> Color(0xFFE63946)
            4, 12 -> Color(0xFF7B2CBF)
            5, 13 -> Color(0xFFFF7B00)
            6, 14 -> Color(0xFF1B9A59)
            7, 15 -> Color(0xFF8C1D40)
            else -> sampled
        }
    }

    private data class RawCluster(
        val position: Vec2,
        val avgVal: Float,
        val avgSat: Float,
        val avgHue: Float,
        val avgColor: Color,
        val confidence: Float,
    )
}
