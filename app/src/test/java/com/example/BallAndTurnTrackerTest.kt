package com.example

import androidx.compose.ui.graphics.Color
import com.example.model.BallGroup
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.TableSpec
import com.example.model.TurnOwner
import com.example.model.Vec2
import com.example.physics.TurnStateTracker
import com.example.vision.BallTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BallAndTurnTrackerTest {

    @Test
    fun `ball tracker maintains persistent IDs and rejects single-frame solid-stripe flicker`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val tracker = BallTracker()
        val f1 = listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(0.40f, 0.50f), Color.White, "Cue"),
            PoolBall(10, 1, BallKind.SOLID, Vec2(1.20f, 0.35f), Color.Yellow, "1"),
            PoolBall(11, 9, BallKind.STRIPE, Vec2(1.45f, 0.65f), Color.Yellow, "9"),
            PoolBall(8, 8, BallKind.EIGHT, Vec2(1.00f, 0.50f), Color.Black, "8"),
        )
        val t1 = tracker.update(f1, geom, nowMs = 100L)
        assertEquals(4, t1.size)
        val trackedSolidId = t1.first { it.kind == BallKind.SOLID }.id

        // Frame 2: repeat solid & stripe cleanly to build confidence
        val f2 = listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(0.401f, 0.501f), Color.White, "Cue"),
            PoolBall(99, 1, BallKind.SOLID, Vec2(1.202f, 0.351f), Color.Yellow, "1"),
            PoolBall(98, 9, BallKind.STRIPE, Vec2(1.451f, 0.651f), Color.Yellow, "9"),
            PoolBall(8, 8, BallKind.EIGHT, Vec2(1.00f, 0.50f), Color.Black, "8"),
        )
        tracker.update(f2, geom, nowMs = 200L)

        // Frame 3: single-frame glare misclassifies solid as stripe -> vote stabilizes to SOLID + keeps ID
        val f3 = listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(0.402f, 0.502f), Color.White, "Cue"),
            PoolBall(55, 9, BallKind.STRIPE, Vec2(1.203f, 0.352f), Color.Yellow, "9"),
            PoolBall(56, 9, BallKind.STRIPE, Vec2(1.452f, 0.650f), Color.Yellow, "9"),
            PoolBall(8, 8, BallKind.EIGHT, Vec2(1.00f, 0.50f), Color.Black, "8"),
        )
        val t3 = tracker.update(f3, geom, nowMs = 300L)
        val stableBall = t3.first { it.id == trackedSolidId }
        assertEquals(BallKind.SOLID, stableBall.kind)
        assertFalse(stableBall.isMoving)
    }

    @Test
    fun `turn tracker locks player group after open pocket, flips turn on miss, and grants BIH on opponent scratch`() {
        val tracker = TurnStateTracker()
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.4f, 0.5f), Color.White, "Cue")
        val sol1 = PoolBall(10, 1, BallKind.SOLID, Vec2(1.2f, 0.3f), Color.Yellow, "1")
        val sol2 = PoolBall(11, 2, BallKind.SOLID, Vec2(1.3f, 0.4f), Color.Blue, "2")
        val str9 = PoolBall(12, 9, BallKind.STRIPE, Vec2(1.5f, 0.6f), Color.Yellow, "9")
        val eight = PoolBall(8, 8, BallKind.EIGHT, Vec2(1.0f, 0.5f), Color.Black, "8")
        val initial = listOf(cue, sol1, sol2, str9, eight)

        // Initial stationary frame
        tracker.onFrame(initial, TurnOwner.MY_TURN, 0.8f, ballInHandHint = false, nowMs = 100L)
        tracker.onFrame(initial, TurnOwner.MY_TURN, 0.8f, ballInHandHint = false, nowMs = 200L)
        assertEquals(TurnOwner.MY_TURN, tracker.turnOwner)
        assertEquals(BallGroup.OPEN, tracker.playerGroup)

        // My shot pockets sol1 without scratching -> retain MY_TURN and lock SOLIDS
        tracker.onMyShotFired(initial, nowMs = 300L)
        val moving = listOf(cue.copy(position = Vec2(0.8f, 0.4f)), sol2, str9, eight)
        tracker.onFrame(moving, TurnOwner.UNKNOWN, 0f, ballInHandHint = false, nowMs = 450L)
        val afterPocket = listOf(cue.copy(position = Vec2(0.95f, 0.38f)), sol2, str9, eight)
        tracker.onFrame(afterPocket, TurnOwner.MY_TURN, 0.7f, ballInHandHint = false, nowMs = 850L)
        val snapPocket = tracker.onFrame(afterPocket, TurnOwner.MY_TURN, 0.7f, ballInHandHint = false, nowMs = 950L)
        assertEquals(TurnOwner.MY_TURN, snapPocket.turnOwner)
        assertEquals(BallGroup.SOLIDS, snapPocket.playerGroup)
        assertEquals(BallInHandState.NONE, snapPocket.ballInHand)

        // My next shot misses (sol2 stays) -> turn passes to OPPONENT_TURN
        tracker.onMyShotFired(afterPocket, nowMs = 2500L)
        val movingMiss = listOf(cue.copy(position = Vec2(0.6f, 0.6f)), sol2, str9, eight)
        tracker.onFrame(movingMiss, TurnOwner.UNKNOWN, 0f, ballInHandHint = false, nowMs = 2650L)
        val afterMiss = listOf(cue.copy(position = Vec2(0.55f, 0.62f)), sol2, str9, eight)
        tracker.onFrame(afterMiss, TurnOwner.OPPONENT_TURN, 0.75f, ballInHandHint = false, nowMs = 3100L)
        val snapMiss = tracker.onFrame(afterMiss, TurnOwner.OPPONENT_TURN, 0.75f, ballInHandHint = false, nowMs = 3200L)
        assertEquals(TurnOwner.OPPONENT_TURN, snapMiss.turnOwner)
        assertEquals(BallGroup.SOLIDS, snapMiss.playerGroup)

        // Opponent shoots and scratches (cue vanishes then returns) -> MY_TURN + MY_BALL_IN_HAND
        val oppRollCueScratch = listOf(sol2, str9.copy(position = Vec2(1.4f, 0.7f)), eight)
        tracker.onFrame(oppRollCueScratch, TurnOwner.UNKNOWN, 0f, ballInHandHint = false, nowMs = 3500L)
        val oppEndScratch = listOf(cue.copy(position = Vec2(0.45f, 0.50f)), sol2, str9.copy(position = Vec2(1.4f, 0.7f)), eight)
        val snapBih = tracker.onFrame(oppEndScratch, TurnOwner.MY_TURN, 0.7f, ballInHandHint = true, nowMs = 4000L)
        assertEquals(TurnOwner.MY_TURN, snapBih.turnOwner)
        assertEquals(BallInHandState.MY_BALL_IN_HAND, snapBih.ballInHand)

        // Clearing last SOLID promotes to EIGHT_ONLY
        val clearedSolids = listOf(cue.copy(position = Vec2(0.45f, 0.50f)), str9, eight)
        val snapEight = tracker.onFrame(clearedSolids, TurnOwner.MY_TURN, 0.7f, ballInHandHint = false, nowMs = 4500L)
        assertEquals(BallGroup.EIGHT_ONLY, snapEight.playerGroup)
        assertTrue(snapEight.hasEightBall)
    }
}
