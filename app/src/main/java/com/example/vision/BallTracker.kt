package com.example.vision

import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.TableGeometry
import com.example.model.Vec2
import kotlin.math.abs

/**
 * Temporal multi-ball tracker that assigns persistent IDs across frames, suppresses single-frame
 * jitter and solid/stripe misclassification flicker, and computes per-ball velocity & motion state.
 */
class BallTracker {

    private data class TrackedEntry(
        var id: Int,
        var ball: PoolBall,
        var solidVotes: Int,
        var stripeVotes: Int,
        var eightVotes: Int,
        var missedFrames: Int = 0,
        var lastSeenMs: Long = 0L,
        var pendingJumpPos: Vec2? = null,
        var wasMoving: Boolean = false,
    )

    private val tracked = mutableListOf<TrackedEntry>()
    private var nextObjectId = 100

    /** True when the cue ball was held from a previous frame due to a brief detection drop. */
    var isCueUncertain: Boolean = false
        private set

    fun reset() {
        tracked.clear()
        nextObjectId = 100
        isCueUncertain = false
    }

    fun update(
        detections: List<PoolBall>,
        geometry: TableGeometry,
        nowMs: Long = System.currentTimeMillis(),
        manualCuePosition: Vec2? = null,
    ): List<PoolBall> {
        val matchRadius = (geometry.ballRadius * 3.0f).coerceIn(0.06f, 0.16f)
        val jitterEps = 0.0055f
        val movingSpeedThresh = 0.0075f
        val singleFrameJumpThresh = (geometry.ballRadius * 1.65f).coerceIn(0.045f, 0.11f)
        var cueHeldThisFrame = false

        val matchedDetIdx = BooleanArray(detections.size)
        val matchedTrackIdx = BooleanArray(tracked.size)

        // Build candidate pairs sorted by distance (strongly prefer same BallKind, especially CUE & EIGHT)
        data class MatchPair(val trackIdx: Int, val detIdx: Int, val cost: Float)
        val pairs = mutableListOf<MatchPair>()
        for (ti in tracked.indices) {
            val tBall = tracked[ti].ball
            for (di in detections.indices) {
                val dBall = detections[di]
                if ((tBall.kind == BallKind.CUE) != (dBall.kind == BallKind.CUE)) continue
                val dist = (tBall.position - dBall.position).length()
                if (dist > matchRadius) continue
                val kindPenalty = when {
                    tBall.kind == dBall.kind -> 0f
                    tBall.kind == BallKind.EIGHT || dBall.kind == BallKind.EIGHT -> geometry.ballRadius * 1.4f
                    else -> geometry.ballRadius * 0.45f
                }
                pairs.add(MatchPair(ti, di, dist + kindPenalty))
            }
        }
        pairs.sortBy { it.cost }

        val updatedEntries = mutableListOf<TrackedEntry>()

        for (pair in pairs) {
            if (matchedTrackIdx[pair.trackIdx] || matchedDetIdx[pair.detIdx]) continue
            matchedTrackIdx[pair.trackIdx] = true
            matchedDetIdx[pair.detIdx] = true

            val entry = tracked[pair.trackIdx]
            val det = detections[pair.detIdx]
            val prevPos = entry.ball.position
            val delta = det.position - prevPos
            val stepLen = delta.length()

            // Single-frame teleport rejection: if a stationary ball suddenly jumps far, hold once until next frame confirms
            val pending = entry.pendingJumpPos
            val confirmJump = pending != null && (det.position - pending).length() < geometry.ballRadius * 1.25f
            val isUnconfirmedJump = manualCuePosition == null &&
                stepLen > singleFrameJumpThresh &&
                !entry.wasMoving &&
                !confirmJump

            val nextPos = when {
                det.kind == BallKind.CUE && manualCuePosition != null -> {
                    entry.pendingJumpPos = null
                    manualCuePosition
                }
                isUnconfirmedJump -> {
                    entry.pendingJumpPos = det.position
                    if (det.kind == BallKind.CUE) cueHeldThisFrame = true
                    prevPos
                }
                stepLen < jitterEps -> {
                    entry.pendingJumpPos = null
                    Vec2(
                        prevPos.x * 0.65f + det.position.x * 0.35f,
                        prevPos.y * 0.65f + det.position.y * 0.35f,
                    )
                }
                stepLen < 0.028f -> {
                    entry.pendingJumpPos = null
                    Vec2(
                        prevPos.x * 0.35f + det.position.x * 0.65f,
                        prevPos.y * 0.35f + det.position.y * 0.65f,
                    )
                }
                else -> {
                    entry.pendingJumpPos = null
                    Vec2(
                        prevPos.x * 0.15f + det.position.x * 0.85f,
                        prevPos.y * 0.15f + det.position.y * 0.85f,
                    )
                }
            }

            // Update Solid/Stripe/Eight temporal votes to eliminate 1-frame flicker
            when (det.kind) {
                BallKind.SOLID -> {
                    entry.solidVotes = (entry.solidVotes + 2).coerceAtMost(10)
                    entry.stripeVotes = (entry.stripeVotes - 1).coerceAtLeast(0)
                    entry.eightVotes = (entry.eightVotes - 1).coerceAtLeast(0)
                }
                BallKind.STRIPE -> {
                    entry.stripeVotes = (entry.stripeVotes + 2).coerceAtMost(10)
                    entry.solidVotes = (entry.solidVotes - 1).coerceAtLeast(0)
                    entry.eightVotes = (entry.eightVotes - 1).coerceAtLeast(0)
                }
                BallKind.EIGHT -> {
                    entry.eightVotes = (entry.eightVotes + 2).coerceAtMost(10)
                    entry.solidVotes = (entry.solidVotes - 1).coerceAtLeast(0)
                    entry.stripeVotes = (entry.stripeVotes - 1).coerceAtLeast(0)
                }
                BallKind.CUE -> Unit
            }

            val stabilizedKind = when (det.kind) {
                BallKind.CUE -> BallKind.CUE
                else -> when {
                    entry.eightVotes > entry.solidVotes && entry.eightVotes > entry.stripeVotes ->
                        BallKind.EIGHT
                    entry.stripeVotes > entry.solidVotes && entry.stripeVotes >= entry.eightVotes ->
                        BallKind.STRIPE
                    entry.solidVotes > entry.stripeVotes && entry.solidVotes >= entry.eightVotes ->
                        BallKind.SOLID
                    else -> entry.ball.kind
                }
            }

            val stabilizedNumber = when (stabilizedKind) {
                BallKind.CUE -> 0
                BallKind.EIGHT -> 8
                BallKind.STRIPE -> if (det.number in 9..15) det.number else (det.number.coerceIn(1, 7) + 8)
                BallKind.SOLID -> if (det.number in 1..7) det.number else (det.number - 8).coerceIn(1, 7)
            }
            val stabilizedLabel = if (stabilizedNumber == 0) "Cue" else stabilizedNumber.toString()

            val dtSec = ((nowMs - entry.lastSeenMs).coerceIn(16L, 250L)) / 1000f
            val effectiveDelta = nextPos - prevPos
            val vel = effectiveDelta / dtSec
            val moving = !isUnconfirmedJump && effectiveDelta.length() > movingSpeedThresh

            entry.missedFrames = 0
            entry.wasMoving = moving
            entry.lastSeenMs = nowMs
            entry.ball = det.copy(
                id = entry.id,
                number = stabilizedNumber,
                kind = stabilizedKind,
                position = nextPos,
                label = stabilizedLabel,
                velocity = vel,
                isMoving = moving,
                confidence = if (isUnconfirmedJump) (det.confidence * 0.55f).coerceAtLeast(0.25f) else det.confidence,
            )
            updatedEntries.add(entry)
        }

        // Retain recently missed tracks; hold cue ball briefly (up to 3 frames) flagged as uncertain
        for (ti in tracked.indices) {
            if (matchedTrackIdx[ti]) continue
            val entry = tracked[ti]
            val nearPocket = geometry.pockets().any {
                (it.position - entry.ball.position).length() <= geometry.pocketCaptureRadius * 1.45f
            }
            val maxMissed = when {
                entry.ball.kind == BallKind.CUE && !nearPocket -> 3
                nearPocket -> 0
                else -> 2
            }
            if (entry.missedFrames < maxMissed) {
                entry.missedFrames++
                if (entry.ball.kind == BallKind.CUE) {
                    cueHeldThisFrame = true
                }
                entry.ball = entry.ball.copy(
                    isMoving = false,
                    velocity = Vec2(0f, 0f),
                    confidence = (entry.ball.confidence * 0.80f).coerceAtLeast(0.2f),
                )
                updatedEntries.add(entry)
            }
        }

        // Add newly detected unmatched balls
        for (di in detections.indices) {
            if (matchedDetIdx[di]) continue
            val det = detections[di]
            val assignedId = when (det.kind) {
                BallKind.CUE -> 0
                else -> nextObjectId++
            }
            val newEntry = TrackedEntry(
                id = assignedId,
                ball = det.copy(id = assignedId, isMoving = false, velocity = Vec2(0f, 0f)),
                solidVotes = if (det.kind == BallKind.SOLID) 2 else 0,
                stripeVotes = if (det.kind == BallKind.STRIPE) 2 else 0,
                eightVotes = if (det.kind == BallKind.EIGHT) 2 else 0,
                missedFrames = 0,
                lastSeenMs = nowMs,
            )
            updatedEntries.add(newEntry)
        }

        isCueUncertain = cueHeldThisFrame
        tracked.clear()
        tracked.addAll(updatedEntries)
        return tracked.map { it.ball }
    }

    companion object {
        fun countByKind(balls: List<PoolBall>): Triple<Int, Int, Boolean> {
            var solids = 0
            var stripes = 0
            var hasEight = false
            for (b in balls) {
                when (b.kind) {
                    BallKind.SOLID -> solids++
                    BallKind.STRIPE -> stripes++
                    BallKind.EIGHT -> hasEight = true
                    BallKind.CUE -> Unit
                }
            }
            return Triple(solids, stripes, hasEight)
        }

        fun hasAnyBallMoved(prev: List<PoolBall>, curr: List<PoolBall>): Boolean {
            if (prev.isEmpty() || curr.isEmpty()) return false
            val threshold = 0.0085f
            for (ball in curr) {
                if (ball.isMoving) return true
                val sameId = prev.firstOrNull { it.id == ball.id }
                val match = sameId ?: prev
                    .filter { it.kind == ball.kind }
                    .minByOrNull { (it.position - ball.position).length() }
                if (match != null) {
                    val d = (match.position - ball.position).length()
                    if (d > threshold) return true
                }
            }
            // Also notice if multiple balls are shifting slightly on slow roll
            var totalShift = 0f
            var count = 0
            for (ball in curr) {
                val match = prev.firstOrNull { it.id == ball.id } ?: continue
                totalShift += abs(ball.position.x - match.position.x) + abs(ball.position.y - match.position.y)
                count++
            }
            return count >= 2 && (totalShift / count) > 0.011f
        }
    }
}
