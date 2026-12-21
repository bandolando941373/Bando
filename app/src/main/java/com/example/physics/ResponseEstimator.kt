package com.example.physics

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

data class ResponseEstimate(
    val gain: Float,
    val delayMs: Float,
    val confidence: Float,
    val sampleCount: Float,
    val delayBelieved: Boolean,
    val usedDifferential: Boolean,
)

/**
 * Online least-squares estimator fitting a game's unknown camera/cue gain and response delay
 * directly from the controller's own finger moves and measured video/aim slides.
 *
 * Uses 25 delay bins (0..192 ms in 8 ms steps) with exponentially faded running sums (~1s memory)
 * plus a parallel differential sum set so smooth player turning drops right out of the fit.
 */
class ResponseEstimator(
    initialGainGuess: Float = 1.0f,
    initialDelayMsGuess: Float = 48.0f,
) {
    private data class MoveEvent(val timeMs: Long, val deltaPx: Float)

    private val moveLog = ArrayDeque<MoveEvent>(256)

    // Direct sums per delay bin
    private val sxf = DoubleArray(NUM_BINS)
    private val sff = DoubleArray(NUM_BINS)
    private var sss = 0.0

    // Differential sums per delay bin (robust against smooth player turning)
    private val dsxf = DoubleArray(NUM_BINS)
    private val dsff = DoubleArray(NUM_BINS)
    private var dsss = 0.0
    private var prevSlide = 0.0
    private val prevBinFinger = DoubleArray(NUM_BINS)
    private var hasPrevWindow = false

    private var sampleCount = 0.0
    private var lastUpdateMs = 0L

    var learnedGain: Float = initialGainGuess.coerceIn(MIN_GAIN, MAX_GAIN)
        private set
    var learnedDelayMs: Float = initialDelayMsGuess.coerceIn(0f, MAX_DELAY_MS.toFloat())
        private set
    var confidence: Float = 0f
        private set
    var lastEstimate: ResponseEstimate = ResponseEstimate(
        gain = learnedGain,
        delayMs = learnedDelayMs,
        confidence = 0f,
        sampleCount = 0f,
        delayBelieved = false,
        usedDifferential = false,
    )
        private set

    fun seedGuess(gainGuess: Float, delayMsGuess: Float) {
        if (confidence < USE_CONFIDENCE_THRESHOLD) {
            learnedGain = gainGuess.coerceIn(MIN_GAIN, MAX_GAIN)
            learnedDelayMs = delayMsGuess.coerceIn(0f, MAX_DELAY_MS.toFloat())
            lastEstimate = lastEstimate.copy(gain = learnedGain, delayMs = learnedDelayMs)
        }
    }

    fun reset() {
        moveLog.clear()
        sxf.fill(0.0)
        sff.fill(0.0)
        sss = 0.0
        dsxf.fill(0.0)
        dsff.fill(0.0)
        dsss = 0.0
        prevSlide = 0.0
        prevBinFinger.fill(0.0)
        hasPrevWindow = false
        sampleCount = 0.0
        lastUpdateMs = 0L
        confidence = 0f
        lastEstimate = lastEstimate.copy(confidence = 0f, sampleCount = 0f, delayBelieved = false)
    }

    fun recordFingerMove(timeMs: Long, delta: Float) {
        if (!delta.isFinite() || abs(delta) < 1e-4f) return
        moveLog.addLast(MoveEvent(timeMs, delta))
        val cutoff = timeMs - 1200L
        while (moveLog.isNotEmpty() && moveLog.first().timeMs < cutoff) {
            moveLog.removeFirst()
        }
    }

    fun recordMeasuredSlide(
        windowStartMs: Long,
        windowEndMs: Long,
        slide: Float,
    ): ResponseEstimate {
        if (!slide.isFinite()) return lastEstimate
        val dtSec = if (lastUpdateMs in 1 until windowEndMs) {
            ((windowEndMs - lastUpdateMs).coerceIn(8L, 500L)) / 1000.0
        } else {
            0.033
        }
        lastUpdateMs = windowEndMs

        // Fade running sums (~1s time constant)
        val decay = kotlin.math.exp(-dtSec / MEMORY_TAU_SEC)
        for (d in 0 until NUM_BINS) {
            sxf[d] *= decay
            sff[d] *= decay
            dsxf[d] *= decay
            dsff[d] *= decay
        }
        sss = sss * decay + slide.toDouble() * slide.toDouble()

        val dSlide = if (hasPrevWindow) slide.toDouble() - prevSlide else 0.0
        if (hasPrevWindow) {
            dsss = dsss * decay + dSlide * dSlide
        }

        var hadFingerEnergy = false
        for (d in 0 until NUM_BINS) {
            val delayMs = d * BIN_STEP_MS
            val finger = sumFingerInWindow(windowStartMs - delayMs, windowEndMs - delayMs)
            sxf[d] += slide.toDouble() * finger
            sff[d] += finger * finger
            if (abs(finger) > 1e-4) hadFingerEnergy = true

            if (hasPrevWindow) {
                val df = finger - prevBinFinger[d]
                dsxf[d] += dSlide * df
                dsff[d] += df * df
            }
            prevBinFinger[d] = finger
        }
        prevSlide = slide.toDouble()
        hasPrevWindow = true

        sampleCount = sampleCount * decay + if (hadFingerEnergy) 1.0 else 0.0

        val directFit = solveBestFit(sxf, sff, sss, usedDiff = false)
        val diffFit = solveBestFit(dsxf, dsff, dsss, usedDiff = true)

        val chosen = when {
            directFit == null && diffFit == null -> null
            directFit == null -> diffFit
            diffFit == null -> directFit
            diffFit.confidence > directFit.confidence * 1.05f -> diffFit
            else -> directFit
        }

        if (chosen != null) {
            lastEstimate = chosen
            confidence = chosen.confidence
            if (chosen.confidence >= USE_CONFIDENCE_THRESHOLD) {
                learnedGain = chosen.gain
                learnedDelayMs = chosen.delayMs
            }
        }
        return lastEstimate
    }

    private fun sumFingerInWindow(fromMs: Long, toMs: Long): Double {
        var total = 0.0
        for (ev in moveLog) {
            if (ev.timeMs in fromMs..toMs) {
                total += ev.deltaPx
            }
        }
        return total
    }

    private fun solveBestFit(
        xf: DoubleArray,
        ff: DoubleArray,
        ss: Double,
        usedDiff: Boolean,
    ): ResponseEstimate? {
        if (sampleCount < 1.5 || ss < 1e-7) return null

        var bestBin = -1
        var bestMiss = Double.MAX_VALUE
        var bestGain = 0.0
        val misses = DoubleArray(NUM_BINS) { Double.MAX_VALUE }

        for (d in 0 until NUM_BINS) {
            val den = ff[d]
            if (den < 1e-7) continue
            // Scene slides opposite to finger drag -> gain = -Sxf / Sff
            val g = -xf[d] / den
            if (g <= 0.02 || g > 20.0) continue
            val miss = (ss - (xf[d] * xf[d]) / den).coerceAtLeast(0.0)
            misses[d] = miss
            if (miss < bestMiss) {
                bestMiss = miss
                bestBin = d
                bestGain = g
            }
        }

        if (bestBin < 0) return null

        // Parabolic refinement through neighbors (d-1, d, d+1)
        var refinedBin = bestBin.toDouble()
        if (bestBin in 1 until NUM_BINS - 1) {
            val yL = misses[bestBin - 1]
            val yC = misses[bestBin]
            val yR = misses[bestBin + 1]
            if (yL < Double.MAX_VALUE / 2 && yR < Double.MAX_VALUE / 2) {
                val denom = yL - 2.0 * yC + yR
                if (abs(denom) > 1e-9) {
                    val shift = ((yL - yR) / (2.0 * denom)).coerceIn(-0.5, 0.5)
                    refinedBin = bestBin + shift
                }
            }
        }

        val dof = (sampleCount - 1.0).coerceAtLeast(1.0)
        val resVar = (bestMiss / dof).coerceAtLeast(1e-8)
        val stdErrGain = sqrt(resVar / ff[bestBin].coerceAtLeast(1e-8))
        val relStdErr = (stdErrGain / abs(bestGain)).coerceAtLeast(0.0)

        // Delay believed only if fits 2 steps either side are worse by >= 9 * residual variance
        val leftCheck = if (bestBin >= 2) misses[bestBin - 2] - bestMiss >= 9.0 * resVar else true
        val rightCheck = if (bestBin + 2 < NUM_BINS) misses[bestBin + 2] - bestMiss >= 9.0 * resVar else true
        val delayBelieved = sampleCount >= 4.0 && leftCheck && rightCheck

        val conf = ((1.0 / (1.0 + (relStdErr / 0.20) * (relStdErr / 0.20))) * min(1.0, sampleCount / 4.0))
            .toFloat()
            .coerceIn(0f, 1f)

        return ResponseEstimate(
            gain = bestGain.toFloat().coerceIn(MIN_GAIN, MAX_GAIN),
            delayMs = (refinedBin * BIN_STEP_MS).toFloat().coerceIn(0f, MAX_DELAY_MS.toFloat()),
            confidence = conf,
            sampleCount = sampleCount.toFloat(),
            delayBelieved = delayBelieved,
            usedDifferential = usedDiff,
        )
    }

    companion object {
        const val BIN_STEP_MS = 8
        const val NUM_BINS = 25
        const val MAX_DELAY_MS = (NUM_BINS - 1) * BIN_STEP_MS
        const val MEMORY_TAU_SEC = 1.0
        const val USE_CONFIDENCE_THRESHOLD = 0.30f
        const val MIN_GAIN = 0.08f
        const val MAX_GAIN = 10.0f
    }
}
