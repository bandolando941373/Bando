package com.example

import com.example.data.CalibrationCodec
import com.example.model.AimLockPreset
import com.example.model.FollowMode
import com.example.model.GameCalibration
import com.example.model.NormalizedRect
import com.example.physics.CameraFeedbackController
import com.example.physics.ResponseEstimator
import com.example.vision.GlobalMotionEstimator
import com.example.vision.LatestMailbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ResponseEstimatorAndMotionTest {

    @Test
    fun responseEstimatorRecoversGainAndDelay() {
        val estimator = ResponseEstimator(initialGainGuess = 1.0f, initialDelayMsGuess = 48f)
        val trueGain = 1.6f
        val trueDelayMs = 40L
        val moves = mutableListOf<Pair<Long, Float>>()

        var t = 1000L
        var lastT = t
        for (i in 1..45) {
            val prevT = lastT
            t += 32L
            val move = if (i % 3 == 0) 0f else (sin(i * 0.7) * 18.0 + if (i % 2 == 0) 6.0 else -4.0).toFloat()
            if (abs(move) > 0.01f) {
                estimator.recordFingerMove(t, move)
                moves.add(t to move)
            }
            // Scene slides opposite to finger moves delayed by trueDelayMs
            var delayedSum = 0f
            for ((mt, md) in moves) {
                if (mt in (prevT - trueDelayMs)..(t - trueDelayMs)) {
                    delayedSum += md
                }
            }
            val slide = -trueGain * delayedSum
            estimator.recordMeasuredSlide(prevT, t, slide)
            lastT = t
        }

        val est = estimator.lastEstimate
        assertTrue("Expected confident fit, got ${est.confidence}", est.confidence >= ResponseEstimator.USE_CONFIDENCE_THRESHOLD)
        assertEquals("Gain should converge near $trueGain", trueGain, est.gain, 0.35f)
        assertEquals("Delay should converge near $trueDelayMs ms", trueDelayMs.toFloat(), est.delayMs, 24f)
    }

    @Test
    fun responseEstimatorHandlesSmoothDriftViaDifferentialSums() {
        val estimator = ResponseEstimator()
        val trueGain = 1.25f
        val trueDelayMs = 24L
        val moves = mutableListOf<Pair<Long, Float>>()

        var t = 2000L
        var lastT = t
        for (i in 1..50) {
            val prevT = lastT
            t += 32L
            val move = (if (i % 2 == 0) 14f else -10f)
            estimator.recordFingerMove(t, move)
            moves.add(t to move)

            var delayedSum = 0f
            for ((mt, md) in moves) {
                if (mt in (prevT - trueDelayMs)..(t - trueDelayMs)) {
                    delayedSum += md
                }
            }
            // Constant player-turn drift added to the scene slide
            val drift = 8.0f
            val slide = -trueGain * delayedSum + drift
            estimator.recordMeasuredSlide(prevT, t, slide)
            lastT = t
        }

        assertTrue("Should produce valid gain despite drift", estimator.learnedGain in 0.7f..1.9f)
        assertTrue("Confidence should be meaningful", estimator.confidence > 0.25f)
    }

    @Test
    fun globalMotionEstimatorRecoversKnownShiftAndMasksHud() {
        val estimator = GlobalMotionEstimator()
        val shiftX = 4
        val shiftY = -3

        fun makeTexturedFrame(ox: Int, oy: Int): FloatArray {
            val out = FloatArray(GlobalMotionEstimator.PIXELS)
            for (y in 0 until GlobalMotionEstimator.GRID) {
                for (x in 0 until GlobalMotionEstimator.GRID) {
                    val sx = (x - ox).toDouble()
                    val sy = (y - oy).toDouble()
                    val v = 128.0 +
                        48.0 * sin(2.0 * PI * sx / 16.0) * cos(2.0 * PI * sy / 16.0) +
                        32.0 * cos(2.0 * PI * (sx + sy) / 11.0)
                    out[y * GlobalMotionEstimator.GRID + x] = v.toFloat().coerceIn(0f, 255f)
                }
            }
            // Paint a bright static HUD box in the top-left corner
            for (y in 2..10) {
                for (x in 2..14) {
                    out[y * GlobalMotionEstimator.GRID + x] = 250f
                }
            }
            return out
        }

        val hudMask = listOf(NormalizedRect(0.02f, 0.02f, 0.25f, 0.18f))
        val frameA = makeTexturedFrame(0, 0)
        val frameB = makeTexturedFrame(shiftX, shiftY)

        estimator.estimate(frameA, hudMask, 1000L)
        val result = estimator.estimate(frameB, hudMask, 1033L)

        assertTrue("Quality should be strong on textured shifted frame, got ${result.quality}", result.quality >= 0.35f)
        assertEquals("dx should match shiftX=$shiftX", shiftX.toFloat(), result.dxPx, 0.8f)
        assertEquals("dy should match shiftY=$shiftY", shiftY.toFloat(), result.dyPx, 0.8f)
    }

    @Test
    fun globalMotionEstimatorReturnsZeroQualityOnFlatFrame() {
        val estimator = GlobalMotionEstimator()
        val flat = FloatArray(GlobalMotionEstimator.PIXELS) { 120f }
        estimator.estimate(flat, emptyList(), 1000L)
        val result = estimator.estimate(flat, emptyList(), 1033L)
        assertEquals(0f, result.quality, 0.001f)
        assertTrue("Blindness fraction should increase on flat frame", result.blindnessFraction > 0.5f)
    }

    @Test
    fun latestMailboxDropsStaleFrameAndKeepsNewest() {
        val mailbox = LatestMailbox<String>()
        val discarded = mutableListOf<String>()

        mailbox.publish("frame-1") { discarded.add(it) }
        mailbox.publish("frame-2") { discarded.add(it) }
        mailbox.publish("frame-3") { discarded.add(it) }

        assertEquals(2L, mailbox.peekDroppedCount())
        assertEquals(listOf("frame-1", "frame-2"), discarded)
        assertEquals("frame-3", mailbox.takeLatest())
        assertEquals(null, mailbox.takeLatest())
    }

    @Test
    fun feedbackControllerDampsOscillationAndSupportsOneCorrectionMode() {
        val controller = CameraFeedbackController(kp = 0.8f, ki = 0.0f, kd = 0.0f)
        controller.followMode = FollowMode.ONE_CORRECTION

        // Force 3 zero crossings within 0.7s to trigger stability damping
        controller.update(measuredAngleRad = 0.0f, targetAngleRad = 0.05f, dtSec = 0.05f, pocketLineVerified = false, nowMs = 100L)
        controller.update(measuredAngleRad = 0.10f, targetAngleRad = 0.05f, dtSec = 0.05f, pocketLineVerified = false, nowMs = 200L)
        controller.update(measuredAngleRad = 0.0f, targetAngleRad = 0.05f, dtSec = 0.05f, pocketLineVerified = false, nowMs = 300L)
        controller.update(measuredAngleRad = 0.10f, targetAngleRad = 0.05f, dtSec = 0.05f, pocketLineVerified = false, nowMs = 400L)

        assertTrue("Stability factor should drop after 3 zero crossings, got ${controller.stabilityFactor}", controller.stabilityFactor < 1.0f)

        // Now hold on-target for >= 40ms in ONE_CORRECTION mode
        val firstLock = controller.update(measuredAngleRad = 0.050f, targetAngleRad = 0.052f, dtSec = 0.05f, pocketLineVerified = true, nowMs = 1000L)
        assertTrue(firstLock.isLocked)
        assertFalse("Should not signal done on first instant", firstLock.oneCorrectionDone)

        val heldLock = controller.update(measuredAngleRad = 0.050f, targetAngleRad = 0.052f, dtSec = 0.05f, pocketLineVerified = true, nowMs = 1050L)
        assertTrue(heldLock.isLocked)
        assertTrue("ONE_CORRECTION should complete after 40ms dwell", heldLock.oneCorrectionDone)
    }

    @Test
    fun calibrationCodecRoundTripsAimBuddyFields() {
        val original = GameCalibration(
            packageName = "com.example.eightball",
            streamerMode = true,
            showTouchAreaRing = false,
            showRoiSquare = true,
            followMode = FollowMode.ONE_CORRECTION,
            aimLockPreset = AimLockPreset.QUICK,
            learnedGainGuess = 1.42f,
            learnedDelayMsGuess = 56.5f,
        )
        val encoded = CalibrationCodec.encodeProfiles(mapOf(original.packageName to original))
        val decoded = CalibrationCodec.decodeProfiles(encoded)[original.packageName]
        assertNotNull(decoded)
        decoded!!

        assertEquals(true, decoded.streamerMode)
        assertEquals(false, decoded.showTouchAreaRing)
        assertEquals(true, decoded.showRoiSquare)
        assertEquals(FollowMode.ONE_CORRECTION, decoded.followMode)
        assertEquals(AimLockPreset.QUICK, decoded.aimLockPreset)
        assertEquals(1.42f, decoded.learnedGainGuess, 0.001f)
        assertEquals(56.5f, decoded.learnedDelayMsGuess, 0.001f)
    }
}
