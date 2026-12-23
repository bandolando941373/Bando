package com.example.vision

import com.example.model.TableSpec
import kotlin.math.abs

/**
 * Median-smoothed estimator for the cue ball's radius in isotropic table units,
 * rejecting single-frame outliers caused by motion blur, cue stick overlap, or reflections.
 */
class BallRadiusEstimator(
    private val windowSize: Int = 11,
    private val minValidRadius: Float = 0.018f,
    private val maxValidRadius: Float = 0.055f,
) {
    private val samples = ArrayDeque<Float>(windowSize)

    val sampleCount: Int get() = samples.size
    val isMeasured: Boolean get() = samples.isNotEmpty()

    fun currentRadius(): Float {
        if (samples.isEmpty()) return TableSpec.BALL_RADIUS
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) * 0.5f
        }
    }

    /** Records a new measured radius sample in table units; returns the updated median. */
    fun addSample(radiusTableUnits: Float): Float {
        if (!radiusTableUnits.isFinite() || radiusTableUnits !in minValidRadius..maxValidRadius) {
            return currentRadius()
        }
        // Reject extreme single-frame outliers once we have a baseline
        if (samples.size >= 3) {
            val med = currentRadius()
            if (abs(radiusTableUnits - med) / med > 0.35f) {
                return med
            }
        }
        if (samples.size >= windowSize) {
            samples.removeFirst()
        }
        samples.addLast(radiusTableUnits)
        return currentRadius()
    }

    fun reset() {
        samples.clear()
    }
}
