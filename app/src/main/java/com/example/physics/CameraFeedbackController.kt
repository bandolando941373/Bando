package com.example.physics

import com.example.model.FollowMode
import com.example.nativebridge.NativeBridge
import kotlin.math.abs
import kotlin.math.exp

data class FeedbackStep(
    val commandDeltaRad: Float,
    val radiusScale: Float,
    val errorDeg: Float,
    val measuredGain: Float,
    val learnedDelayMs: Float,
    val responseConfidence: Float,
    val stabilityFactor: Float,
    val isLocked: Boolean,
    val shouldLiftBackoff: Boolean = false,
    val oneCorrectionDone: Boolean = false,
)

/**
 * Closed-loop AimBuddy-inspired camera/cue controller combining:
 *  - Online least-squares [ResponseEstimator] fitting gain & delay from real moves
 *  - Exponential closing `1 - exp(-dt / tau)` (`tau` 200ms -> 25ms) with dead zone
 *  - Small-moves safety cap while confidence < 1 (`8 + 300 * confidence^3` px equivalent)
 *  - Oscillation stability damping (3 zero crossings within 0.7s -> -40% strength, floor 20%)
 *  - Unresponsive-finger lift & exponential backoff (1.4s stuck + 0.3s hold -> 0.25s..4.0s)
 *  - `ONE_CORRECTION` mode (lift after staying on target 0.04s)
 *  - Strict Cue->Ghost->Pocket line verification before reporting `isLocked = true`
 */
class CameraFeedbackController(
    private var kp: Float = 0.72f,
    private var ki: Float = 0.06f,
    private var kd: Float = 0.18f,
    initialGainGuess: Float = 1.0f,
    initialDelayMsGuess: Float = 48.0f,
) {
    val estimator = ResponseEstimator(initialGainGuess, initialDelayMsGuess)

    private var integral = 0f
    private var prevErrorRad = 0f
    private var prevMeasuredRad: Float? = null
    private var lastOutputRad = 0f

    // Stability tracking (zero crossings within 0.7s window)
    private val zeroCrossingsMs = ArrayDeque<Long>(16)
    private var lastCalmStartMs = 0L
    var stabilityFactor: Float = 1.0f
        private set

    // Unresponsive-finger detection & backoff
    private var stuckTravelRad = 0f
    private var stuckStartMs = 0L
    private var stuckConfirmMs = 0L
    private var backoffUntilMs = 0L
    private var currentBackoffMs = 250L

    // One-correction on-target dwell
    private var onTargetSinceMs = 0L

    var followMode: FollowMode = FollowMode.KEEP_FOLLOWING
    var orbitGain: Float = initialGainGuess.coerceIn(0.45f, 2.2f)
        private set
    var passCount: Int = 0
        private set
    var lastErrorDeg: Float = 0f
        private set
    var isLocked: Boolean = false
        private set
    var isBackingOff: Boolean = false
        private set

    fun seedLearnedGuess(gainGuess: Float, delayMsGuess: Float) {
        estimator.seedGuess(gainGuess, delayMsGuess)
        if (estimator.confidence < ResponseEstimator.USE_CONFIDENCE_THRESHOLD) {
            orbitGain = gainGuess.coerceIn(0.45f, 2.2f)
        }
    }

    fun setGains(kp: Float, ki: Float = 0.06f, kd: Float = 0.18f) {
        this.kp = kp.coerceIn(0.15f, 1.45f)
        this.ki = ki.coerceIn(0f, 0.45f)
        this.kd = kd.coerceIn(0f, 0.65f)
        NativeBridge.setPidGains(this.kp, this.ki, this.kd)
    }

    fun reset() {
        integral = 0f
        prevErrorRad = 0f
        prevMeasuredRad = null
        lastOutputRad = 0f
        zeroCrossingsMs.clear()
        lastCalmStartMs = 0L
        stabilityFactor = 1.0f
        stuckTravelRad = 0f
        stuckStartMs = 0L
        stuckConfirmMs = 0L
        onTargetSinceMs = 0L
        passCount = 0
        lastErrorDeg = 0f
        isLocked = false
        isBackingOff = false
        NativeBridge.resetFeedback()
    }

    fun recordMotionSlide(windowStartMs: Long, windowEndMs: Long, slidePx: Float) {
        val est = estimator.recordMeasuredSlide(windowStartMs, windowEndMs, slidePx)
        if (est.confidence >= ResponseEstimator.USE_CONFIDENCE_THRESHOLD) {
            orbitGain = est.gain.coerceIn(0.45f, 2.2f)
        }
    }

    fun update(
        measuredAngleRad: Float,
        targetAngleRad: Float,
        dtSec: Float,
        pocketLineVerified: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        blindnessFraction: Float = 0f,
    ): FeedbackStep {
        val conf = estimator.confidence
        val delayMs = estimator.learnedDelayMs

        if (nowMs < backoffUntilMs) {
            isBackingOff = true
            return FeedbackStep(
                commandDeltaRad = 0f,
                radiusScale = 1.0f,
                errorDeg = lastErrorDeg,
                measuredGain = orbitGain,
                learnedDelayMs = delayMs,
                responseConfidence = conf,
                stabilityFactor = stabilityFactor,
                isLocked = false,
                shouldLiftBackoff = true,
            )
        }
        isBackingOff = false

        val nativeRes = NativeBridge.stepFeedback(measuredAngleRad, targetAngleRad, dtSec, pocketLineVerified)
        if (nativeRes != null) {
            val locked = nativeRes[4] >= 0.5f
            orbitGain = nativeRes[3].coerceIn(0.45f, 2.2f)
            lastErrorDeg = nativeRes[2]
            isLocked = locked
            lastOutputRad = nativeRes[0]
            if (!locked) passCount++
            return FeedbackStep(
                commandDeltaRad = nativeRes[0],
                radiusScale = nativeRes[1],
                errorDeg = nativeRes[2],
                measuredGain = orbitGain,
                learnedDelayMs = delayMs,
                responseConfidence = conf,
                stabilityFactor = stabilityFactor,
                isLocked = locked,
            )
        }

        val dt = dtSec.coerceIn(0.03f, 0.50f)
        val error = TrajectorySolver.normalizeAngle(targetAngleRad - measuredAngleRad)
        val absErr = abs(error)
        val errorDeg = Math.toDegrees(absErr.toDouble()).toFloat()
        lastErrorDeg = errorDeg

        // Measure actual aim slide against the previous commanded step and feed ResponseEstimator
        val prev = prevMeasuredRad
        if (prev != null && abs(lastOutputRad) > 0.015f) {
            val actualMoved = TrajectorySolver.normalizeAngle(measuredAngleRad - prev)
            // Feed angle response as opposite-sign slide to match ResponseEstimator convention
            estimator.recordMeasuredSlide(
                windowStartMs = nowMs - (dt * 1000f).toLong().coerceAtLeast(16L),
                windowEndMs = nowMs,
                slide = -actualMoved,
            )
            if (abs(actualMoved) > 0.005f && (actualMoved * lastOutputRad) > 0f) {
                val sampleGain = (abs(lastOutputRad) / abs(actualMoved)).coerceIn(0.50f, 1.85f)
                val blend = if (estimator.confidence >= ResponseEstimator.USE_CONFIDENCE_THRESHOLD) 0.25f else 0.55f
                orbitGain = (orbitGain * (1f - blend) + sampleGain * blend).coerceIn(0.45f, 2.20f)
            }

            // Unresponsive finger check: moved > ~1.1 deg equivalent without response for 1.4s (+0.3s hold)
            if (abs(actualMoved) < abs(lastOutputRad) * 0.08f) {
                stuckTravelRad += abs(lastOutputRad)
                if (stuckStartMs == 0L) stuckStartMs = nowMs
                if (stuckTravelRad > 0.14f && nowMs - stuckStartMs >= 1400L) {
                    if (stuckConfirmMs == 0L) stuckConfirmMs = nowMs
                    if (nowMs - stuckConfirmMs >= 300L) {
                        backoffUntilMs = nowMs + currentBackoffMs
                        currentBackoffMs = (currentBackoffMs * 2L).coerceAtMost(4000L)
                        stuckTravelRad = 0f
                        stuckStartMs = 0L
                        stuckConfirmMs = 0L
                        isBackingOff = true
                        return FeedbackStep(
                            commandDeltaRad = 0f,
                            radiusScale = 1.0f,
                            errorDeg = errorDeg,
                            measuredGain = orbitGain,
                            learnedDelayMs = estimator.learnedDelayMs,
                            responseConfidence = estimator.confidence,
                            stabilityFactor = stabilityFactor,
                            isLocked = false,
                            shouldLiftBackoff = true,
                        )
                    }
                }
            } else {
                stuckTravelRad = 0f
                stuckStartMs = 0L
                stuckConfirmMs = 0L
                currentBackoffMs = 250L
            }
        }

        // Track zero crossings for oscillation stability damping (3 crossings in 0.7s -> -40%, floor 20%)
        if (passCount > 0 && (prevErrorRad * error < 0f) && absErr > DEAD_ZONE_RAD * 0.5f) {
            zeroCrossingsMs.addLast(nowMs)
            lastCalmStartMs = nowMs
        }
        while (zeroCrossingsMs.isNotEmpty() && nowMs - zeroCrossingsMs.first() > 700L) {
            zeroCrossingsMs.removeFirst()
        }
        if (zeroCrossingsMs.size >= 3) {
            stabilityFactor = (stabilityFactor * 0.60f).coerceAtLeast(0.20f)
            zeroCrossingsMs.clear()
        } else if (lastCalmStartMs > 0L && nowMs - lastCalmStartMs >= 500L && stabilityFactor < 1.0f) {
            stabilityFactor = (stabilityFactor + 0.15f).coerceAtMost(1.0f)
            lastCalmStartMs = nowMs
        }

        // Dead zone & on-target lock verification (never lock without Cue->Ghost->Pocket verification)
        if (pocketLineVerified && absErr <= LOCK_TOLERANCE_RAD) {
            if (onTargetSinceMs == 0L) onTargetSinceMs = nowMs
            val oneShotDone = followMode == FollowMode.ONE_CORRECTION && (nowMs - onTargetSinceMs) >= 40L
            isLocked = true
            lastOutputRad = 0f
            prevMeasuredRad = measuredAngleRad
            return FeedbackStep(
                commandDeltaRad = 0f,
                radiusScale = 1.0f,
                errorDeg = errorDeg,
                measuredGain = orbitGain,
                learnedDelayMs = estimator.learnedDelayMs,
                responseConfidence = estimator.confidence,
                stabilityFactor = stabilityFactor,
                isLocked = true,
                oneCorrectionDone = oneShotDone,
            )
        } else {
            onTargetSinceMs = 0L
        }

        // Exponential closing fraction: tau from 200ms (strength 0) down to 25ms (strength 1)
        val strength = ((kp / 1.45f) * stabilityFactor).coerceIn(0f, 1f)
        val tauSec = 0.200f - (0.175f * strength)
        val closeFrac = (1f - exp(-dt / tauSec)).coerceIn(0.10f, 0.96f)

        integral = if (absErr < 0.25f) {
            (integral * 0.85f + error * dt).coerceIn(-0.18f, 0.18f)
        } else {
            0f
        }
        val derivative = if (passCount > 0) {
            TrajectorySolver.normalizeAngle(error - prevErrorRad) / dt
        } else {
            0f
        }

        val combinedError = error * closeFrac + ki * integral + kd * derivative * 0.12f
        val blindDamp = (1.0f - blindnessFraction.coerceIn(0f, 0.8f) * 0.5f)
        val rawCommand = combinedError * orbitGain * stabilityFactor * blindDamp

        // Small-moves safety rule while camera response is still low-confidence:
        // Equivalent to AimBuddy's (8 + 300 * confidence^3) px travel budget mapped to radians (~380px radius).
        val c = estimator.confidence
        val maxInFlightPx = 8f + 300f * c * c * c
        val maxStepRad = (maxInFlightPx / 380f).coerceIn(0.12f, 0.95f)
        val commandDelta = if (absErr <= DEAD_ZONE_RAD && !pocketLineVerified) {
            // Very small nudge if close in angle but pocket line not yet verified
            rawCommand.coerceIn(-0.025f, 0.025f)
        } else {
            rawCommand.coerceIn(-maxStepRad, maxStepRad)
        }

        estimator.recordFingerMove(nowMs, commandDelta)
        val radiusScale = if (absErr <= 0.18f) 1.50f else 1.0f

        prevErrorRad = error
        lastOutputRad = commandDelta
        prevMeasuredRad = measuredAngleRad
        passCount++
        isLocked = false

        return FeedbackStep(
            commandDeltaRad = commandDelta,
            radiusScale = radiusScale,
            errorDeg = errorDeg,
            measuredGain = orbitGain,
            learnedDelayMs = estimator.learnedDelayMs,
            responseConfidence = estimator.confidence,
            stabilityFactor = stabilityFactor,
            isLocked = false,
        )
    }

    companion object {
        const val DEAD_ZONE_RAD = 0.008f
        const val LOCK_TOLERANCE_RAD = 0.011f
    }
}
