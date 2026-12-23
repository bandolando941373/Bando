package com.example.overlay

import com.example.accessibility.ShotGesturePlanner
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure aiming/convergence helpers extracted from PoolOverlayService:
 * - Builds stable table-size + orientation key for persisted orbit gain.
 * - Tracks 4-iteration correction progress and halts early if angle error stops improving.
 * - Projects angles through TableHomography via ShotGesturePlanner.
 */
class OverlayAimController {

    companion object {
        const val MAX_CORRECTION_ITERATIONS = 4
        const val LOCKED_ANGLE_TOLERANCE_RAD = 0.015f // ~0.85 deg
        const val MIN_IMPROVEMENT_RAD = 0.004f
    }

    private var bestErrorRad: Float = Float.MAX_VALUE
    private var nonImprovingCount: Int = 0

    fun resetConvergence() {
        bestErrorRad = Float.MAX_VALUE
        nonImprovingCount = 0
    }

    /**
     * Records the current angular error during an aiming correction pass.
     * Returns true if correction should keep going, or false when the error stopped improving.
     */
    fun shouldContinueCorrection(errorRad: Float, iteration: Int): Boolean {
        val absErr = abs(errorRad)
        if (iteration >= MAX_CORRECTION_ITERATIONS) return false
        if (absErr <= LOCKED_ANGLE_TOLERANCE_RAD) return false

        if (absErr + MIN_IMPROVEMENT_RAD < bestErrorRad) {
            bestErrorRad = absErr
            nonImprovingCount = 0
            return true
        }
        nonImprovingCount++
        // Allow one flat step (e.g. frame latency), abort if error still does not drop
        return nonImprovingCount < 2
    }

    /** Builds a profile key tied to table size (rounded to 40px) + orientation so learned gain doesn't drift across tables. */
    fun buildTableProfileKey(
        corners: TableCorners?,
        screenWidthPx: Int,
        screenHeightPx: Int,
        geometry: TableGeometry,
    ): String {
        val orient = if (screenWidthPx >= screenHeightPx) "L" else "P"
        val wNorm = corners?.let {
            val rect = it.toNormalizedRect()
            (rect.width * screenWidthPx).roundToInt()
        } ?: (geometry.width * min(screenWidthPx, screenHeightPx)).roundToInt()
        val hNorm = corners?.let {
            val rect = it.toNormalizedRect()
            (rect.height * screenHeightPx).roundToInt()
        } ?: min(screenWidthPx, screenHeightPx)
        val bucketW = (max(1, wNorm) / 40) * 40
        val bucketH = (max(1, hNorm) / 40) * 40
        return "${orient}_${bucketW}x${bucketH}"
    }

    fun screenAngleErrorRad(
        frame: VisionFrameResult,
        cueTable: Vec2,
        measuredTableAngleRad: Float,
        targetTableAngleRad: Float,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): Float {
        val corners = frame.tableCorners ?: frame.geometry.corners
        val curScr = ShotGesturePlanner.tableAngleToScreenAngle(
            cueTable = cueTable,
            tableAngleRad = measuredTableAngleRad,
            bounds = frame.tableBounds,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            geometry = frame.geometry,
            corners = corners,
        )
        val tgtScr = ShotGesturePlanner.tableAngleToScreenAngle(
            cueTable = cueTable,
            tableAngleRad = targetTableAngleRad,
            bounds = frame.tableBounds,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            geometry = frame.geometry,
            corners = corners,
        )
        return TrajectorySolver.normalizeAngle(tgtScr - curScr)
    }

    fun screenAngleErrorDeg(errorRad: Float): Float =
        Math.toDegrees(abs(errorRad).toDouble()).toFloat()
}
