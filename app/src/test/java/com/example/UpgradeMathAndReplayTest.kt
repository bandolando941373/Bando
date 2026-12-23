package com.example

import com.example.model.BallKind
import com.example.model.FeltPreset
import com.example.model.NormalizedRect
import com.example.model.Pocket
import com.example.model.PocketSource
import com.example.model.PowerCalibrationCurve
import com.example.model.PowerCalibrationPoint
import com.example.model.ShotGateChecklist
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TableHomography
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.overlay.OverlayAimController
import com.example.vision.BallRadiusEstimator
import com.example.vision.BallTracker
import com.example.vision.PoolVisionAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class UpgradeMathAndReplayTest {

    @Test
    fun homographyRoundTripsSkewedPerspectiveQuad() {
        val corners = TableCorners(
            topLeft = Vec2(0.14f, 0.22f),
            topRight = Vec2(0.86f, 0.20f),
            bottomRight = Vec2(0.93f, 0.82f),
            bottomLeft = Vec2(0.08f, 0.80f),
        )
        val geom = TableGeometry.fromScreenBounds(
            bounds = corners.toNormalizedRect(),
            displayWidthPx = 1080,
            displayHeightPx = 1920,
            corners = corners,
        )
        val h = TableHomography.fromCorners(corners, 1080, 1920, geom)
        assertTrue("Expected valid perspective homography", h.isValid)
        assertFalse("Expected non-fallback homography", h.isFallback)

        val testPoints = listOf(
            Vec2(0.25f, 0.20f),
            Vec2(geom.width * 0.5f, geom.height * 0.5f),
            Vec2(geom.width * 0.85f, geom.height * 0.72f),
            Vec2(geom.width * 0.12f, geom.height * 0.88f),
        )
        for (p in testPoints) {
            val scr = h.tableToScreen(p)
            val back = h.screenToTable(scr)
            assertEquals("X round-trip mismatch for $p", p.x, back.x, 1e-3f)
            assertEquals("Y round-trip mismatch for $p", p.y, back.y, 1e-3f)
        }

        // Corners must map to exact screen positions (unlike flattened min/max rect)
        val tlScr = h.tableToScreen(Vec2(0f, 0f))
        assertEquals(corners.topLeft.x * 1080f, tlScr.x, 0.5f)
        assertEquals(corners.topLeft.y * 1920f, tlScr.y, 0.5f)
    }

    @Test
    fun homographyDetectsSelfIntersectingAndDegenerateQuads() {
        val bowtie = TableCorners(
            topLeft = Vec2(0.10f, 0.20f),
            topRight = Vec2(0.90f, 0.80f),
            bottomRight = Vec2(0.90f, 0.20f),
            bottomLeft = Vec2(0.10f, 0.80f),
        )
        assertFalse(TableHomography.isValidQuad(bowtie, 1080, 1920))
        val geom = TableSpec.DEFAULT_GEOMETRY
        val h = TableHomography.fromCorners(bowtie, 1080, 1920, geom)
        assertFalse(h.isValid)
        assertTrue(h.isFallback)

        // Fallback must still produce finite coordinates
        val mapped = h.tableToScreen(Vec2(1.0f, 0.5f))
        assertTrue(mapped.x.isFinite() && mapped.y.isFinite())
    }

    @Test
    fun homographyConvertsPixelRadiusToTableUnits() {
        val corners = TableCorners.fromRect(NormalizedRect(0.10f, 0.30f, 0.90f, 0.70f))
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = TableSpec.BALL_RADIUS)
        val h = TableHomography.fromCorners(corners, 1000, 1000, geom)
        // Rect is 800x400px = 2.0x1.0 table units => 400 px per unit => 12.8px = 0.032 table units
        val r = h.pixelRadiusToTableRadius(Vec2(500f, 500f), 12.8f)
        assertEquals(0.032f, r, 0.002f)
    }

    @Test
    fun ballRadiusEstimatorSmoothsMedianRejectsOutliersAndFallsBack() {
        val est = BallRadiusEstimator(windowSize = 7)
        assertFalse(est.isMeasured)
        assertEquals(TableSpec.BALL_RADIUS, est.currentRadius(), 1e-4f)

        est.addSample(0.030f)
        est.addSample(0.031f)
        est.addSample(0.029f)
        assertTrue(est.isMeasured)
        assertEquals(0.030f, est.currentRadius(), 1e-4f)

        // Single-frame outlier (>35% away) must be rejected
        val afterOutlier = est.addSample(0.052f)
        assertEquals(0.030f, afterOutlier, 1e-4f)
        assertEquals(3, est.sampleCount)

        // Out-of-bounds value must be ignored
        est.addSample(0.005f)
        assertEquals(3, est.sampleCount)
    }

    @Test
    fun perPocketFallbackKeepsConfidentDetectedAndFillsMissing() {
        val detectedTl = Pocket(
            id = 0,
            label = "TL",
            position = Vec2(0.02f, 0.03f),
            isCorner = true,
            source = PocketSource.DETECTED,
            confidence = 0.78f,
        )
        val lowConfTr = Pocket(
            id = 2,
            label = "TR",
            position = Vec2(1.90f, 0.10f),
            isCorner = true,
            source = PocketSource.DETECTED,
            confidence = 0.20f, // below 0.35f threshold -> must fall back
        )
        val geom = TableGeometry(
            width = 2.0f,
            height = 1.0f,
            ballRadius = 0.032f,
            detectedPockets = listOf(detectedTl, lowConfTr),
        )
        val resolved = geom.pockets()
        assertEquals(6, resolved.size)
        assertEquals(PocketSource.DETECTED, resolved[0].source)
        assertEquals(0.02f, resolved[0].position.x, 1e-4f)
        assertEquals(PocketSource.DEFAULT, resolved[2].source)
        assertEquals(1, geom.detectedPocketCount())
    }

    @Test
    fun aspectWarningSurfacedWithoutSilentClamping() {
        val narrow = TableGeometry.fromScreenBounds(
            bounds = NormalizedRect(0.20f, 0.20f, 0.80f, 0.80f), // aspect 1.0 (< 1.55)
            displayWidthPx = 1000,
            displayHeightPx = 1000,
        )
        assertNotNull("Expected aspect warning for 1.0 quad", narrow.aspectWarning())
        assertEquals(1.0f, narrow.rawAspectRatio, 0.05f)

        val standard = TableGeometry.fromScreenBounds(
            bounds = NormalizedRect(0.05f, 0.25f, 0.95f, 0.75f), // 900x500 -> aspect 1.8
            displayWidthPx = 1000,
            displayHeightPx = 1000,
        )
        assertNull("Did not expect aspect warning for 1.8 quad", standard.aspectWarning())
    }

    @Test
    fun gateChecklistReportsPlainEnglishBlockingReasons() {
        val allGood = ShotGateChecklist(
            turnOk = true,
            ballsStopped = true,
            tableLocked = true,
            cueFound = true,
            shotFound = true,
            probabilityOk = true,
            aimLineSeen = true,
            aimVerified = true,
            accessibilityOn = true,
        )
        assertTrue(allGood.allPassed)
        assertEquals("Ready", allGood.computeBlockingReason())

        val badCal = allGood.copy(calibrationInvalid = true)
        assertEquals("Calibration invalid — recalibrate", badCal.computeBlockingReason())

        val oppTurn = allGood.copy(turnOk = false)
        assertEquals("Not shooting: opponent turn detected", oppTurn.computeBlockingReason())

        val aimOff = allGood.copy(aimVerified = false)
        assertTrue(aimOff.computeBlockingReason(lastAimErrorDeg = 4.2f).contains("4.2"))
    }

    @Test
    fun powerCalibrationCurveFitsAndAdjustsPower() {
        val curve = PowerCalibrationCurve.fit(
            listOf(
                PowerCalibrationPoint(25, 0.45f),
                PowerCalibrationPoint(50, 1.05f),
                PowerCalibrationPoint(75, 1.75f),
            ),
        )
        assertNotNull(curve)
        val encoded = curve!!.encode()
        val decoded = PowerCalibrationCurve.decode(encoded)
        assertNotNull(decoded)
        assertEquals(curve.slope, decoded!!.slope, 1e-3f)
        assertEquals(curve.intercept, decoded.intercept, 1e-3f)

        val lowPower = curve.adjustPowerPercent(basePowerPct = 40, estimatedTravelUnits = 0.45f)
        val highPower = curve.adjustPowerPercent(basePowerPct = 40, estimatedTravelUnits = 1.75f)
        assertTrue("Longer travel should yield higher calibrated power ($lowPower vs $highPower)", highPower > lowPower)
    }

    @Test
    fun ballTrackerRejectsSingleFrameTeleportAndHoldsCueUncertain() {
        val tracker = BallTracker()
        val geom = TableSpec.DEFAULT_GEOMETRY
        val start = listOf(
            com.example.model.PoolBall(
                id = 0,
                number = 0,
                kind = BallKind.CUE,
                position = Vec2(0.50f, 0.50f),
                displayColor = androidx.compose.ui.graphics.Color.White,
                label = "Cue",
            ),
        )
        tracker.update(start, geometry = geom, nowMs = 1000L)
        assertFalse(tracker.isCueUncertain)

        // Single-frame teleport jump while stationary must be rejected
        val jumped = listOf(
            com.example.model.PoolBall(
                id = 0,
                number = 0,
                kind = BallKind.CUE,
                position = Vec2(0.75f, 0.50f),
                displayColor = androidx.compose.ui.graphics.Color.White,
                label = "Cue",
            ),
        )
        val afterJump = tracker.update(jumped, geometry = geom, nowMs = 1050L)
        val heldCue = afterJump.first { it.kind == BallKind.CUE }
        assertTrue("Single-frame teleport should be rejected", abs(heldCue.position.x - 0.50f) < 0.05f)

        // Missing cue ball for 1 frame should hold position and flag cueUncertain
        val missing = tracker.update(emptyList(), geometry = geom, nowMs = 1100L)
        assertTrue(missing.any { it.kind == BallKind.CUE })
        assertTrue(tracker.isCueUncertain)
    }

    @Test
    fun aimControllerStopsAfterFourIterationsOrWhenNotImproving() {
        val ctrl = OverlayAimController()
        assertTrue(ctrl.shouldContinueCorrection(0.15f, 0))
        assertTrue(ctrl.shouldContinueCorrection(0.10f, 1))
        assertFalse(ctrl.shouldContinueCorrection(0.11f, 2) && ctrl.shouldContinueCorrection(0.12f, 3))

        ctrl.resetConvergence()
        assertFalse(ctrl.shouldContinueCorrection(0.08f, OverlayAimController.MAX_CORRECTION_ITERATIONS))

        val key = ctrl.buildTableProfileKey(null, 1920, 1080, TableSpec.DEFAULT_GEOMETRY)
        assertTrue(key.startsWith("L_"))
    }

    @Test
    fun replaySyntheticPoolFrameThroughVisionAnalyzer() {
        val w = 360
        val h = 200
        val pixels = IntArray(w * h) { 0xFF14181AL.toInt() }

        val left = 36
        val right = 324
        val top = 28
        val bottom = 172
        val feltColor = 0xFF107A48L.toInt()
        val pocketColor = 0xFF050708L.toInt()
        val whiteColor = 0xFFF7F7F7L.toInt()
        val redColor = 0xFFD92B2BL.toInt()

        // Fill emerald felt
        for (y in top until bottom) {
            for (x in left until right) {
                pixels[y * w + x] = feltColor
            }
        }

        fun drawCircle(cx: Float, cy: Float, r: Float, color: Int) {
            val r2 = r * r
            val x0 = (cx - r).toInt().coerceAtLeast(0)
            val x1 = (cx + r).toInt().coerceAtMost(w - 1)
            val y0 = (cy - r).toInt().coerceAtLeast(0)
            val y1 = (cy + r).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= r2) {
                        pixels[y * w + x] = color
                    }
                }
            }
        }

        // Draw 6 dark pockets along the rail edges
        val midX = (left + right) * 0.5f
        val pr = 11f
        drawCircle(left + 4f, top + 4f, pr, pocketColor)
        drawCircle(midX, top + 2f, pr * 0.9f, pocketColor)
        drawCircle(right - 4f, top + 4f, pr, pocketColor)
        drawCircle(left + 4f, bottom - 4f, pr, pocketColor)
        drawCircle(midX, bottom - 2f, pr * 0.9f, pocketColor)
        drawCircle(right - 4f, bottom - 4f, pr, pocketColor)

        // Draw cue ball and one red object ball (radius ~5px on 288x144 table => ~0.035 table units)
        drawCircle(110f, 100f, 5.2f, whiteColor)
        drawCircle(240f, 100f, 5.2f, redColor)

        val corners = TableCorners.fromRect(
            NormalizedRect(left.toFloat() / w, top.toFloat() / h, right.toFloat() / w, bottom.toFloat() / h),
        )
        val estimator = BallRadiusEstimator()
        val result = PoolVisionAnalyzer.analyzeFramePixels(
            fullPixels = pixels,
            frameWidth = w,
            frameHeight = h,
            feltPreset = FeltPreset.EMERALD,
            tableCorners = corners,
            radiusEstimator = estimator,
        )

        assertTrue("Expected cue ball in synthetic frame replay", result.balls.any { it.kind == BallKind.CUE })
        assertEquals("Should always expose 6 resolved pockets", 6, result.geometry.pockets().size)
        assertTrue(
            "Expected valid measured cue radius or safe fallback",
            result.geometry.ballRadius in 0.018f..0.055f,
        )
        assertNotNull("Expected tableCorners preserved on VisionFrameResult", result.tableCorners)
    }
}
