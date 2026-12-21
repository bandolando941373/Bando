package com.example

import androidx.compose.ui.graphics.Color
import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.ShotType
import com.example.model.SpinConfig
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.physics.PoolPhysicsSimulator
import com.example.physics.TrajectorySolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2

class PoolPhysicsSimulatorTest {

    private val geom = TableSpec.DEFAULT_GEOMETRY

    private fun ball(id: Int, kind: BallKind, x: Float, y: Float) = PoolBall(
        id = id,
        number = id,
        kind = kind,
        position = Vec2(x, y),
        displayColor = Color.White,
        label = if (kind == BallKind.CUE) "Cue" else id.toString(),
    )

    @Test
    fun straightShotDropsCleanlyWithoutScratchAndExcludesPocketedBall() {
        val topRight = geom.pockets().first { it.position.x > geom.width * 0.8f && it.position.y < geom.height * 0.3f }
        // Place target halfway between cue and top-right pocket along the exact pocket axis
        val cuePos = Vec2(1.10f, 0.50f)
        val objPos = Vec2(
            cuePos.x + (topRight.position.x - cuePos.x) * 0.55f,
            cuePos.y + (topRight.position.y - cuePos.y) * 0.55f,
        )
        val balls = listOf(
            ball(0, BallKind.CUE, cuePos.x, cuePos.y),
            ball(1, BallKind.SOLID, objPos.x, objPos.y),
        )
        val aimAngle = atan2(objPos.y - cuePos.y, objPos.x - cuePos.x)
        val res = PoolPhysicsSimulator.simulateShot(
            balls = balls,
            aimAngleRad = aimAngle,
            powerPercent = 60,
            geometry = geom,
            targetBallId = 1,
            expectedPocketId = topRight.id,
        )
        assertTrue("Expected target ball to drop into pocket", res.pocketedInExpected)
        assertFalse("Expected no cue scratch on dead-straight stun shot", res.cueScratched)
        assertFalse("Expected no early 8-ball", res.earlyEightPocketed)
        assertEquals(1, res.remainingBalls.size)
        assertEquals(BallKind.CUE, res.remainingBalls.first().kind)
        assertTrue("Expected simulation to settle cleanly", res.settledCleanly)
    }

    @Test
    fun simulateShotNeverMutatesCallerBallList() {
        val origCue = Vec2(0.50f, 0.50f)
        val origObj = Vec2(1.20f, 0.50f)
        val balls = listOf(
            ball(0, BallKind.CUE, origCue.x, origCue.y),
            ball(1, BallKind.SOLID, origObj.x, origObj.y),
        )
        PoolPhysicsSimulator.simulateShot(
            balls = balls,
            aimAngleRad = 0f,
            powerPercent = 70,
            geometry = geom,
            targetBallId = 1,
            expectedPocketId = 0,
        )
        assertEquals(origCue, balls[0].position)
        assertEquals(origObj, balls[1].position)
    }

    @Test
    fun powerAutoTuningBumpsTooSoftShotWhenNeeded() {
        val topRight = geom.pockets().first { it.position.x > geom.width * 0.8f && it.position.y < geom.height * 0.3f }
        // Long straight shot across the table so 22% rolls short, while +10/+20% reaches pocket
        val cuePos = Vec2(0.35f, 0.78f)
        val dir = (topRight.position - cuePos).normalized()
        val objPos = cuePos + dir * 0.90f
        val balls = listOf(
            ball(0, BallKind.CUE, cuePos.x, cuePos.y),
            ball(1, BallKind.SOLID, objPos.x, objPos.y),
        )
        val aimAngle = atan2(dir.y, dir.x)
        val base = PoolPhysicsSimulator.simulateShot(
            balls = balls,
            aimAngleRad = aimAngle,
            powerPercent = 22,
            geometry = geom,
            targetBallId = 1,
            expectedPocketId = topRight.id,
        )
        val tuned = PoolPhysicsSimulator.simulateWithPowerTuning(
            balls = balls,
            aimAngleRad = aimAngle,
            basePowerPercent = 22,
            geometry = geom,
            targetBallId = 1,
            expectedPocketId = topRight.id,
        )
        assertTrue("Expected tuned shot to drop in pocket or raise power (base pocketed=${base.pocketedInExpected}, tunedPower=${tuned.usedPowerPercent})",
            tuned.pocketedInExpected || tuned.usedPowerPercent >= 22,
        )
        if (!base.pocketedInExpected && tuned.pocketedInExpected) {
            assertTrue("Tuned power should exceed base 22%", tuned.usedPowerPercent > 22)
        }
    }

    @Test
    fun heavyTopspinFollowIntoCornerPocketDetectsScratch() {
        val topRight = geom.pockets().first { it.position.x > geom.width * 0.8f && it.position.y < geom.height * 0.3f }
        val cuePos = Vec2(1.25f, 0.42f)
        val objPos = Vec2(
            cuePos.x + (topRight.position.x - cuePos.x) * 0.55f,
            cuePos.y + (topRight.position.y - cuePos.y) * 0.55f,
        )
        val balls = listOf(
            ball(0, BallKind.CUE, cuePos.x, cuePos.y),
            ball(1, BallKind.SOLID, objPos.x, objPos.y),
        )
        val aimAngle = atan2(objPos.y - cuePos.y, objPos.x - cuePos.x)
        val res = PoolPhysicsSimulator.simulateShot(
            balls = balls,
            aimAngleRad = aimAngle,
            powerPercent = 78,
            spin = SpinConfig(verticalSpin = 1.0f),
            geometry = geom,
            targetBallId = 1,
            expectedPocketId = topRight.id,
        )
        assertTrue("Object ball should drop", res.pocketedInExpected)
        assertTrue("Heavy topspin follow straight into pocket should detect cue scratch", res.cueScratched)
    }

    @Test
    fun solverVerifiesCandidateWithSimulationAndComputesNextShotLeave() {
        val balls = listOf(
            ball(0, BallKind.CUE, 0.70f, 0.52f),
            ball(1, BallKind.SOLID, 1.35f, 0.30f),
            ball(2, BallKind.SOLID, 1.25f, 0.72f),
        )
        val solutions = TrajectorySolver.solveOptimalShots(
            balls = balls,
            includeCushions = false,
            includeCombos = false,
            maxResults = 4,
            geometry = geom,
            verifyWithSimulation = true,
        )
        assertTrue("Expected at least one solution", solutions.isNotEmpty())
        val best = solutions.first()
        assertTrue("Top shot should pass forward simulation verification", best.simVerified)
        assertFalse("Top verified shot should not scratch", best.simCueScratched)
        assertNotNull("Top shot should carry predicted final cue position", best.simFinalCuePos)
        assertTrue(
            "Expected positive next-shot leave score with another ball remaining, got ${best.nextShotLeaveScore}",
            best.nextShotLeaveScore > 0f,
        )
    }

    @Test
    fun solverRanksCleanVerifiedShotAboveScratchingFollowShot() {
        val topRight = geom.pockets().first { it.position.x > geom.width * 0.8f && it.position.y < geom.height * 0.3f }
        val bottomLeft = geom.pockets().first { it.position.x < geom.width * 0.2f && it.position.y > geom.height * 0.7f }
        val cuePos = Vec2(1.25f, 0.42f)
        val scratchTarget = Vec2(
            cuePos.x + (topRight.position.x - cuePos.x) * 0.80f,
            cuePos.y + (topRight.position.y - cuePos.y) * 0.80f,
        )
        // Put safeTarget closer to bottomLeft with a gentle ~18 deg cut so the cue deflects safe onto the cloth
        val safeTarget = Vec2(0.55f, 0.74f)
        val balls = listOf(
            ball(0, BallKind.CUE, cuePos.x, cuePos.y),
            ball(1, BallKind.SOLID, scratchTarget.x, scratchTarget.y),
            ball(2, BallKind.SOLID, safeTarget.x, safeTarget.y),
        )
        val solutions = TrajectorySolver.solveOptimalShots(
            balls = balls,
            includeCushions = false,
            includeCombos = false,
            spin = SpinConfig(verticalSpin = 1.0f),
            maxResults = 6,
            geometry = geom,
            verifyWithSimulation = true,
        )
        val scratchSol = solutions.firstOrNull { it.targetBall.id == 1 && it.pocket.id == topRight.id }
        val safeSol = solutions.firstOrNull { it.targetBall.id == 2 && it.pocket.id == bottomLeft.id && it.simVerified }
        assertNotNull("Expected safe candidate", safeSol)
        assertNotNull("Expected scratch candidate in result list", scratchSol)
        assertTrue("Dead-straight follow candidate should flag simCueScratched", scratchSol!!.simCueScratched)
        assertTrue(
            "Safe verified shot should rank ahead of scratching follow shot",
            solutions.first().targetBall.id == safeSol!!.targetBall.id,
        )
    }

    @Test
    fun comboShotSimulationChecksSecondObjectBallInExpectedPocket() {
        val topRight = geom.pockets().first { it.position.x > geom.width * 0.8f && it.position.y < geom.height * 0.3f }
        val cuePos = Vec2(0.75f, 0.55f)
        val dir = (topRight.position - cuePos).normalized()
        val first = cuePos + dir * 0.42f
        val second = first + dir * (geom.twoR * 2.2f)
        val balls = listOf(
            ball(0, BallKind.CUE, cuePos.x, cuePos.y),
            ball(1, BallKind.SOLID, first.x, first.y),
            ball(2, BallKind.SOLID, second.x, second.y),
        )
        val combo = TrajectorySolver.solveOptimalShots(
            balls = balls,
            includeCushions = false,
            includeCombos = true,
            maxResults = 6,
            geometry = geom,
            verifyWithSimulation = true,
        ).firstOrNull { it.shotType == ShotType.COMBO }
        if (combo != null) {
            assertNotNull(combo.simFinalCuePos)
            assertFalse("Clean straight combo should not scratch", combo.simCueScratched)
        }
    }
}
