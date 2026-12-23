package com.example.overlay

import com.example.data.AbortLogRepository
import com.example.model.AppPreferences
import com.example.model.BallKind
import com.example.model.ShotGateChecklist
import com.example.model.TurnOwner
import com.example.model.VisionFrameResult

/**
 * Evaluates the 9 shooting gates in plain English, keeps the most recent abort reason visible,
 * and records every abort event to [AbortLogRepository] for Diagnostics copy/share.
 */
class OverlayFireController {

    @Volatile
    var lastAbortReason: String? = null
        private set

    @Volatile
    var lastAbortAimErrorDeg: Float? = null
        private set

    fun clearAbortForNewAttempt() {
        lastAbortReason = null
        lastAbortAimErrorDeg = null
    }

    fun recordAbort(
        reason: String,
        checklist: ShotGateChecklist,
        aimErrorDeg: Float? = null,
        targetLabel: String? = null,
    ): ShotGateChecklist {
        lastAbortReason = reason
        lastAbortAimErrorDeg = aimErrorDeg
        AbortLogRepository.record(
            reason = reason,
            gateSummary = checklist.toCompactSummary(),
            aimErrorDeg = aimErrorDeg,
            targetLabel = targetLabel,
        )
        return checklist.copy(
            blockingReason = reason,
            lastAbortReason = reason,
            lastAbortAimErrorDeg = aimErrorDeg,
        )
    }

    fun evaluateGates(
        frame: VisionFrameResult?,
        prefs: AppPreferences,
        isBallsMoving: Boolean,
        accessibilityOn: Boolean,
        aimVerified: Boolean,
        lastAimErrorDeg: Float? = null,
    ): ShotGateChecklist {
        val geom = frame?.geometry
        val calibrationInvalid = geom?.calibrationInvalid == true
        val tableLocked = frame?.isTableLocked == true && !calibrationInvalid
        val cueFound = frame?.balls?.any { it.kind == BallKind.CUE } == true
        val topSol = frame?.solutions?.firstOrNull()
        val shotFound = topSol != null || frame?.activeCushionRay?.targetPocket != null
        val prob = topSol?.potProbabilityPercent ?: frame?.activeCushionRay?.let { 50 } ?: 0
        val probabilityOk = shotFound && (prob >= prefs.minAutoShootProbPercent || prefs.rapidRunOutMode)
        val turnOk = !prefs.respectTurnDetection || frame?.turnOwner != TurnOwner.OPPONENT_TURN
        val aimLineSeen = !prefs.matchPreExistingLine || frame?.detectedAimAngleRad != null
        val ballsStopped = !isBallsMoving
        val effectiveAimVerified = aimVerified || (!prefs.matchPreExistingLine && frame?.detectedAimAngleRad == null)

        val base = ShotGateChecklist(
            turnOk = turnOk,
            ballsStopped = ballsStopped,
            tableLocked = tableLocked,
            cueFound = cueFound,
            shotFound = shotFound,
            probabilityOk = probabilityOk,
            aimLineSeen = aimLineSeen,
            aimVerified = effectiveAimVerified,
            accessibilityOn = accessibilityOn,
            lastAbortReason = lastAbortReason,
            lastAbortAimErrorDeg = lastAbortAimErrorDeg ?: lastAimErrorDeg,
            cueUncertain = frame?.cueUncertain == true,
            calibrationInvalid = calibrationInvalid,
            aspectWarning = geom?.aspectWarning(),
        )
        val reason = base.computeBlockingReason(
            minProbPercent = prefs.minAutoShootProbPercent,
            lastAimErrorDeg = lastAimErrorDeg ?: lastAbortAimErrorDeg,
        )
        return base.copy(blockingReason = reason)
    }
}
