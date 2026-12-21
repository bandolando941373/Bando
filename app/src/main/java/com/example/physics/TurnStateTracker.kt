package com.example.physics

import com.example.model.BallGroup
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.TurnOwner
import com.example.vision.BallTracker
import kotlin.math.abs

/**
 * Stateful turn, group-assignment (Open / Solids / Stripes / 8-Ball), and Ball-in-Hand tracker
 * fusing visual HUD turn indicators, shot causality (who pocketed/missed/scratched), and cue-ball
 * scratch/halo cues.
 */
class TurnStateTracker {

    data class Snapshot(
        val turnOwner: TurnOwner,
        val playerGroup: BallGroup,
        val ballInHand: BallInHandState,
        val isBallsMoving: Boolean,
        val ballsStoppedSinceMs: Long,
        val solidsCount: Int,
        val stripesCount: Int,
        val hasEightBall: Boolean,
        val hasCueBall: Boolean,
    )

    private data class ShotBaseline(
        val shooter: TurnOwner,
        val groupAtShot: BallGroup,
        val solids: Int,
        val stripes: Int,
        val hasEight: Boolean,
        val sawCueMissingDuringRoll: Boolean = false,
    )

    var turnOwner: TurnOwner = TurnOwner.UNKNOWN
        private set
    var playerGroup: BallGroup = BallGroup.OPEN
        private set
    var ballInHand: BallInHandState = BallInHandState.NONE
        private set
    var isBallsMoving: Boolean = false
        private set
    var ballsStoppedSinceMs: Long = 0L
        private set

    private var prevBalls: List<PoolBall> = emptyList()
    private var prevCuePresent: Boolean = false
    private var shotBaseline: ShotBaseline? = null
    private var lastKnownShooter: TurnOwner = TurnOwner.UNKNOWN

    private var consecutiveHudOwner: TurnOwner = TurnOwner.UNKNOWN
    private var consecutiveHudCount: Int = 0
    private var consecutiveBihHintCount: Int = 0
    private var manualOverrideHoldUntilMs: Long = 0L

    fun reset() {
        turnOwner = TurnOwner.UNKNOWN
        playerGroup = BallGroup.OPEN
        ballInHand = BallInHandState.NONE
        isBallsMoving = false
        ballsStoppedSinceMs = 0L
        prevBalls = emptyList()
        prevCuePresent = false
        shotBaseline = null
        lastKnownShooter = TurnOwner.UNKNOWN
        consecutiveHudOwner = TurnOwner.UNKNOWN
        consecutiveHudCount = 0
        consecutiveBihHintCount = 0
        manualOverrideHoldUntilMs = 0L
    }

    /**
     * Call immediately when CueSight successfully dispatches a shot stroke.
     */
    fun onMyShotFired(ballsAtShot: List<PoolBall>, nowMs: Long = System.currentTimeMillis()) {
        val (solids, stripes, hasEight) = BallTracker.countByKind(ballsAtShot)
        turnOwner = TurnOwner.MY_TURN
        lastKnownShooter = TurnOwner.MY_TURN
        ballInHand = BallInHandState.NONE
        consecutiveBihHintCount = 0
        shotBaseline = ShotBaseline(
            shooter = TurnOwner.MY_TURN,
            groupAtShot = playerGroup,
            solids = solids,
            stripes = stripes,
            hasEight = hasEight,
            sawCueMissingDuringRoll = false,
        )
        isBallsMoving = true
        ballsStoppedSinceMs = 0L
        manualOverrideHoldUntilMs = nowMs + 1600L
    }

    /**
     * Call when CueSight successfully drags the cue ball to a Ball-in-Hand spot so the cue-in-hand
     * state clears only if the user/auto shot follows, keeping [MY_TURN] active.
     */
    fun onBallInHandPlaced(nowMs: Long = System.currentTimeMillis()) {
        turnOwner = TurnOwner.MY_TURN
        manualOverrideHoldUntilMs = nowMs + 1200L
    }

    fun cycleTurnOverride(nowMs: Long = System.currentTimeMillis()): TurnOwner {
        turnOwner = when (turnOwner) {
            TurnOwner.UNKNOWN -> TurnOwner.MY_TURN
            TurnOwner.MY_TURN -> TurnOwner.OPPONENT_TURN
            TurnOwner.OPPONENT_TURN -> TurnOwner.MY_TURN
        }
        if (turnOwner == TurnOwner.MY_TURN && ballInHand == BallInHandState.OPPONENT_BALL_IN_HAND) {
            ballInHand = BallInHandState.NONE
        } else if (turnOwner == TurnOwner.OPPONENT_TURN && ballInHand == BallInHandState.MY_BALL_IN_HAND) {
            ballInHand = BallInHandState.NONE
        }
        manualOverrideHoldUntilMs = nowMs + 6000L
        return turnOwner
    }

    fun cycleGroupOverride(): BallGroup {
        playerGroup = when (playerGroup) {
            BallGroup.OPEN -> BallGroup.SOLIDS
            BallGroup.SOLIDS -> BallGroup.STRIPES
            BallGroup.STRIPES -> BallGroup.EIGHT_ONLY
            BallGroup.EIGHT_ONLY -> BallGroup.OPEN
        }
        return playerGroup
    }

    fun toggleMyBallInHandOverride(nowMs: Long = System.currentTimeMillis()): BallInHandState {
        ballInHand = if (ballInHand == BallInHandState.MY_BALL_IN_HAND) {
            BallInHandState.NONE
        } else {
            turnOwner = TurnOwner.MY_TURN
            manualOverrideHoldUntilMs = nowMs + 6000L
            BallInHandState.MY_BALL_IN_HAND
        }
        return ballInHand
    }

    fun onFrame(
        balls: List<PoolBall>,
        hudTurnOwner: TurnOwner,
        hudTurnConfidence: Float,
        ballInHandHint: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Snapshot {
        val (solids, stripes, hasEight) = BallTracker.countByKind(balls)
        val cuePresent = balls.any { it.kind == BallKind.CUE }

        // Detect full new rack (e.g., >= 12 object balls restored after fewer)
        val prevObjCount = prevBalls.count { it.kind != BallKind.CUE }
        val currObjCount = solids + stripes + if (hasEight) 1 else 0
        if (prevObjCount in 1..7 && currObjCount >= 13) {
            playerGroup = BallGroup.OPEN
            ballInHand = BallInHandState.NONE
            shotBaseline = null
        }

        val movedThisFrame = BallTracker.hasAnyBallMoved(prevBalls, balls)
        val wasMoving = isBallsMoving

        if (movedThisFrame) {
            if (!wasMoving && shotBaseline == null) {
                val (prevSol, prevStr, prev8) = BallTracker.countByKind(prevBalls)
                val inferredShooter = when {
                    turnOwner != TurnOwner.UNKNOWN -> turnOwner
                    hudTurnOwner != TurnOwner.UNKNOWN && hudTurnConfidence >= 0.40f -> hudTurnOwner
                    else -> TurnOwner.UNKNOWN
                }
                if (prevBalls.isNotEmpty()) {
                    shotBaseline = ShotBaseline(
                        shooter = inferredShooter,
                        groupAtShot = playerGroup,
                        solids = prevSol,
                        stripes = prevStr,
                        hasEight = prev8,
                        sawCueMissingDuringRoll = !cuePresent,
                    )
                }
            } else {
                shotBaseline?.let { base ->
                    if (!cuePresent) {
                        shotBaseline = base.copy(sawCueMissingDuringRoll = true)
                    }
                }
            }
            isBallsMoving = true
            ballsStoppedSinceMs = 0L
            // Once balls start rolling, any previous ball-in-hand placement was executed
            if (ballInHand != BallInHandState.NONE) {
                ballInHand = BallInHandState.NONE
            }
        } else {
            if (wasMoving || ballsStoppedSinceMs == 0L) {
                isBallsMoving = false
                ballsStoppedSinceMs = nowMs

                // Resolve completed shot when transitioning from moving -> stopped
                val completed = shotBaseline
                if (wasMoving && completed != null) {
                    resolveCompletedShot(
                        baseline = completed,
                        solidsAfter = solids,
                        stripesAfter = stripes,
                        hasEightAfter = hasEight,
                        cuePresentAfter = cuePresent,
                        ballInHandHint = ballInHandHint,
                        hudTurnOwner = hudTurnOwner,
                        hudTurnConfidence = hudTurnConfidence,
                    )
                    shotBaseline = null
                }
            }
        }

        // Cue scratch detection when cue ball vanished and later reappears while stopped
        if (!isBallsMoving && !prevCuePresent && cuePresent && prevBalls.isNotEmpty()) {
            if (turnOwner == TurnOwner.OPPONENT_TURN) {
                turnOwner = TurnOwner.MY_TURN
                ballInHand = BallInHandState.MY_BALL_IN_HAND
            } else if (lastKnownShooter == TurnOwner.MY_TURN && turnOwner == TurnOwner.MY_TURN) {
                turnOwner = TurnOwner.OPPONENT_TURN
                ballInHand = BallInHandState.OPPONENT_BALL_IN_HAND
            }
        }

        // Visual Ball-in-Hand halo integration when balls are stationary
        if (!isBallsMoving && cuePresent) {
            if (ballInHandHint) {
                consecutiveBihHintCount++
                if (consecutiveBihHintCount >= 2 && ballInHand == BallInHandState.NONE) {
                    ballInHand = when (turnOwner) {
                        TurnOwner.OPPONENT_TURN -> BallInHandState.OPPONENT_BALL_IN_HAND
                        TurnOwner.MY_TURN, TurnOwner.UNKNOWN -> BallInHandState.MY_BALL_IN_HAND
                    }
                }
            } else {
                consecutiveBihHintCount = 0
            }
        } else if (isBallsMoving) {
            consecutiveBihHintCount = 0
        }

        // Fuse top HUD turn indicator when confident (outside brief post-shot override window)
        if (!isBallsMoving && nowMs >= manualOverrideHoldUntilMs) {
            if (hudTurnOwner != TurnOwner.UNKNOWN && hudTurnConfidence >= 0.42f) {
                if (hudTurnOwner == consecutiveHudOwner) {
                    consecutiveHudCount++
                } else {
                    consecutiveHudOwner = hudTurnOwner
                    consecutiveHudCount = 1
                }
                val requiredFrames = if (turnOwner == TurnOwner.UNKNOWN) 2 else 3
                if (consecutiveHudCount >= requiredFrames && turnOwner != hudTurnOwner) {
                    turnOwner = hudTurnOwner
                    // Keep ballInHand aligned with the confirmed active player
                    if (ballInHand == BallInHandState.MY_BALL_IN_HAND && turnOwner == TurnOwner.OPPONENT_TURN) {
                        ballInHand = BallInHandState.OPPONENT_BALL_IN_HAND
                    } else if (ballInHand == BallInHandState.OPPONENT_BALL_IN_HAND && turnOwner == TurnOwner.MY_TURN) {
                        ballInHand = BallInHandState.MY_BALL_IN_HAND
                    }
                }
            } else {
                consecutiveHudCount = 0
            }
        }

        // Auto-promote player group to EIGHT_ONLY once their group balls are all cleared
        if (playerGroup == BallGroup.SOLIDS && solids == 0 && stripes > 0 && hasEight && currObjCount >= 1) {
            playerGroup = BallGroup.EIGHT_ONLY
        } else if (playerGroup == BallGroup.STRIPES && stripes == 0 && solids > 0 && hasEight && currObjCount >= 1) {
            playerGroup = BallGroup.EIGHT_ONLY
        }

        prevBalls = balls
        prevCuePresent = cuePresent

        return Snapshot(
            turnOwner = turnOwner,
            playerGroup = playerGroup,
            ballInHand = ballInHand,
            isBallsMoving = isBallsMoving,
            ballsStoppedSinceMs = ballsStoppedSinceMs,
            solidsCount = solids,
            stripesCount = stripes,
            hasEightBall = hasEight,
            hasCueBall = cuePresent,
        )
    }

    private fun resolveCompletedShot(
        baseline: ShotBaseline,
        solidsAfter: Int,
        stripesAfter: Int,
        hasEightAfter: Boolean,
        cuePresentAfter: Boolean,
        ballInHandHint: Boolean,
        hudTurnOwner: TurnOwner,
        hudTurnConfidence: Float,
    ) {
        val pocketedSolids = (baseline.solids - solidsAfter).coerceAtLeast(0)
        val pocketedStripes = (baseline.stripes - stripesAfter).coerceAtLeast(0)
        val scratched = baseline.sawCueMissingDuringRoll || !cuePresentAfter || ballInHandHint

        val shooter = when {
            baseline.shooter != TurnOwner.UNKNOWN -> baseline.shooter
            hudTurnOwner != TurnOwner.UNKNOWN && hudTurnConfidence >= 0.45f -> hudTurnOwner
            else -> TurnOwner.UNKNOWN
        }
        lastKnownShooter = shooter

        // Assign player group on an open table when a single group is legally pocketed
        if (playerGroup == BallGroup.OPEN && !scratched && shooter != TurnOwner.UNKNOWN) {
            if (pocketedSolids > 0 && pocketedStripes == 0) {
                playerGroup = if (shooter == TurnOwner.MY_TURN) BallGroup.SOLIDS else BallGroup.STRIPES
            } else if (pocketedStripes > 0 && pocketedSolids == 0) {
                playerGroup = if (shooter == TurnOwner.MY_TURN) BallGroup.STRIPES else BallGroup.SOLIDS
            }
        }

        // Determine whether the shooter pocketed one of their own target balls
        val shooterGroup = when (shooter) {
            TurnOwner.MY_TURN -> playerGroup
            TurnOwner.OPPONENT_TURN -> when (playerGroup) {
                BallGroup.SOLIDS -> BallGroup.STRIPES
                BallGroup.STRIPES -> BallGroup.SOLIDS
                BallGroup.OPEN -> BallGroup.OPEN
                BallGroup.EIGHT_ONLY -> if (solidsAfter == 0 && stripesAfter == 0) BallGroup.EIGHT_ONLY else BallGroup.OPEN
            }
            TurnOwner.UNKNOWN -> BallGroup.OPEN
        }

        val legalPocketed = when (shooterGroup) {
            BallGroup.SOLIDS -> pocketedSolids > 0
            BallGroup.STRIPES -> pocketedStripes > 0
            BallGroup.EIGHT_ONLY -> baseline.hasEight && !hasEightAfter
            BallGroup.OPEN -> pocketedSolids > 0 || pocketedStripes > 0
        }

        when {
            scratched -> {
                if (shooter == TurnOwner.MY_TURN) {
                    turnOwner = TurnOwner.OPPONENT_TURN
                    ballInHand = BallInHandState.OPPONENT_BALL_IN_HAND
                } else if (shooter == TurnOwner.OPPONENT_TURN) {
                    turnOwner = TurnOwner.MY_TURN
                    ballInHand = BallInHandState.MY_BALL_IN_HAND
                } else if (hudTurnOwner != TurnOwner.UNKNOWN) {
                    turnOwner = hudTurnOwner
                    ballInHand = if (hudTurnOwner == TurnOwner.MY_TURN) {
                        BallInHandState.MY_BALL_IN_HAND
                    } else {
                        BallInHandState.OPPONENT_BALL_IN_HAND
                    }
                }
            }
            legalPocketed -> {
                if (shooter != TurnOwner.UNKNOWN) {
                    turnOwner = shooter
                }
                ballInHand = BallInHandState.NONE
            }
            else -> {
                // Missed shot -> turn passes to the other player
                if (shooter == TurnOwner.MY_TURN) {
                    turnOwner = TurnOwner.OPPONENT_TURN
                } else if (shooter == TurnOwner.OPPONENT_TURN) {
                    turnOwner = TurnOwner.MY_TURN
                } else if (hudTurnOwner != TurnOwner.UNKNOWN && hudTurnConfidence >= 0.42f) {
                    turnOwner = hudTurnOwner
                }
                ballInHand = BallInHandState.NONE
            }
        }

        // Check group clearance for EIGHT_ONLY promotion
        if (abs(solidsAfter) == 0 && stripesAfter > 0 && playerGroup == BallGroup.SOLIDS && hasEightAfter) {
            playerGroup = BallGroup.EIGHT_ONLY
        } else if (abs(stripesAfter) == 0 && solidsAfter > 0 && playerGroup == BallGroup.STRIPES && hasEightAfter) {
            playerGroup = BallGroup.EIGHT_ONLY
        }
    }
}
