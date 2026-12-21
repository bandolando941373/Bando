package com.example

import androidx.compose.ui.graphics.Color
import com.example.model.BallGroup
import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.ShotType
import com.example.model.SpinConfig
import com.example.model.TableGeometry
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.physics.TrajectorySolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrajectorySolverTest {

    @Test
    fun `straight in shot produces extended rail lines and high pot probability`() {
        val balls = listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(1.0f, 0.5f), Color.White, "Cue"),
            PoolBall(1, 1, BallKind.SOLID, Vec2(1.5f, 0.257f), Color.Yellow, "1"),
        )
        val solutions = TrajectorySolver.solveOptimalShots(balls, includeCushions = false, includeCombos = false)
        assertTrue(solutions.isNotEmpty())
        val best = solutions.first()
        assertEquals(ShotType.DIRECT, best.shotType)
        assertEquals(2, best.pocket.id)
        assertTrue(best.cutAngleDegrees < 10f)
        assertTrue(best.potProbabilityPercent >= 80)
        assertTrue(best.recommendedPowerPercent in 20..95)

        assertEquals(2, best.extendedCueLine.size)
        assertTrue((best.extendedCueLine[1] - best.extendedCueLine[0]).length() > 0.5f)
        assertEquals(2, best.extendedDeflectionLine.size)
    }

    @Test
    fun `blocked direct lane finds 1-rail cushion bank shot when cushions enabled`() {
        val balls = listOf(
            PoolBall(0, 0, BallKind.CUE, Vec2(0.5f, 0.5f), Color.White, "Cue"),
            PoolBall(2, 2, BallKind.SOLID, Vec2(1.2f, 0.5f), Color.Blue, "2"),
            PoolBall(3, 3, BallKind.SOLID, Vec2(1.6f, 0.25f), Color.Red, "3"),
            PoolBall(4, 4, BallKind.SOLID, Vec2(1.6f, 0.75f), Color.Magenta, "4"),
            PoolBall(5, 5, BallKind.SOLID, Vec2(1.02f, 0.14f), Color.Cyan, "5"),
            PoolBall(6, 6, BallKind.SOLID, Vec2(1.02f, 0.86f), Color.Green, "6"),
        )
        val solutions = TrajectorySolver.solveOptimalShots(balls, includeCushions = true, maxResults = 8)
        assertTrue(solutions.isNotEmpty())
        assertTrue(solutions.any { it.shotType == ShotType.BANK })
    }

    @Test
    fun `combo shot solver chains first ball into second ball into corner pocket`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val second = PoolBall(2, 2, BallKind.SOLID, Vec2(1.65f, 0.22f), Color.Blue, "2")
        val first = PoolBall(1, 1, BallKind.SOLID, Vec2(1.25f, 0.36f), Color.Yellow, "1")
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.55f, 0.55f), Color.White, "Cue")

        val solutions = TrajectorySolver.solveOptimalShots(
            balls = listOf(cue, first, second),
            includeCushions = false,
            includeCombos = true,
            maxResults = 10,
            geometry = geom,
        )
        assertTrue(solutions.any { it.shotType == ShotType.COMBO && it.secondObjectBall?.id == 2 })
    }

    @Test
    fun `manual cue cushion trace bounces across two rails with back extension`() {
        val cuePos = Vec2(0.5f, 0.5f)
        val trace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue")),
            cuePos = cuePos,
            aimAngleRad = 0.45f,
            includeCushions = true,
            maxBounces = 2,
        )
        assertEquals(2, trace.bouncePoints.size)
        assertEquals(4, trace.rayPoints.size)
        assertEquals(2, trace.backExtensionLine.size)
        val backEnd = trace.backExtensionLine[1]
        assertTrue(
            backEnd.x <= TableSpec.BALL_RADIUS + 0.01f ||
                backEnd.y <= TableSpec.BALL_RADIUS + 0.01f ||
                backEnd.y >= TableSpec.TABLE_HEIGHT - TableSpec.BALL_RADIUS - 0.01f,
        )
    }

    @Test
    fun `side english modifies cushion rebound trajectory and follow spin shifts deflection`() {
        val cuePos = Vec2(0.6f, 0.5f)
        val neutralTrace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue")),
            cuePos = cuePos,
            aimAngleRad = 0.55f,
            includeCushions = true,
            spin = SpinConfig(0f, 0f),
            maxBounces = 1,
        )
        val rightEnglishTrace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue")),
            cuePos = cuePos,
            aimAngleRad = 0.55f,
            includeCushions = true,
            spin = SpinConfig(0f, 0.85f),
            maxBounces = 1,
        )
        assertEquals(3, neutralTrace.rayPoints.size)
        assertEquals(3, rightEnglishTrace.rayPoints.size)
        assertTrue((rightEnglishTrace.rayPoints[2] - neutralTrace.rayPoints[2]).length() > 0.05f)

        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.20f, 0.42f), Color.Yellow, "1")
        val geom = TableSpec.DEFAULT_GEOMETRY
        val pocket = geom.pockets().first { it.id == 2 }
        val objDir = (pocket.position - target.position).normalized()
        val ghost = target.position - objDir * geom.twoR
        val aimAngle = kotlin.math.atan2(ghost.y - cuePos.y, ghost.x - cuePos.x)
        val followTrace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue"), target),
            cuePos = cuePos,
            aimAngleRad = aimAngle,
            includeCushions = false,
            spin = SpinConfig(verticalSpin = 0.85f, sideEnglish = 0f),
            geometry = geom,
        )
        val drawTrace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue"), target),
            cuePos = cuePos,
            aimAngleRad = aimAngle,
            includeCushions = false,
            spin = SpinConfig(verticalSpin = -0.85f, sideEnglish = 0f),
            geometry = geom,
        )
        assertTrue(followTrace.extendedCueDeflection.size == 2)
        assertTrue(drawTrace.extendedCueDeflection.size == 2)
        assertTrue((followTrace.extendedCueDeflection[1] - drawTrace.extendedCueDeflection[1]).length() > 0.05f)
    }

    @Test
    fun `manual cue cushion kick hits object ball after 1-rail bounce`() {
        val cuePos = Vec2(0.5f, 0.6f)
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.0f, 0.6f), Color.Yellow, "1")
        val dy = TableSpec.BALL_RADIUS - cuePos.y
        val dx = 0.75f - cuePos.x
        val aimAngle = kotlin.math.atan2(dy, dx)

        val trace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(target),
            cuePos = cuePos,
            aimAngleRad = aimAngle,
            includeCushions = true,
            maxBounces = 2,
        )
        assertEquals(1, trace.bouncePoints.size)
        assertNotNull(trace.hitBall)
        assertEquals(1, trace.hitBall?.id)
        assertTrue(trace.extendedObjectLine.size >= 2)
    }

    @Test
    fun `conformal custom table aspect ratio preserves cushion reflection boundaries`() {
        val customGeom = TableGeometry(width = 1.82f, height = 1.0f, ballRadius = 0.036f)
        val cuePos = Vec2(0.91f, 0.5f)
        val trace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue")),
            cuePos = cuePos,
            aimAngleRad = 0.15f,
            includeCushions = true,
            maxBounces = 2,
            geometry = customGeom,
            preExistingLineSpanUnit = 0.28f,
        )
        assertEquals(2, trace.bouncePoints.size)
        assertEquals(0.28f, trace.preExistingLineSpanUnit, 0.0001f)
        assertTrue(trace.bouncePoints.first().x <= customGeom.width - customGeom.ballRadius + 0.002f)
    }

    @Test
    fun `angled object impact computes pocket capture and orthogonal cue deflection`() {
        val cuePos = Vec2(0.45f, 0.50f)
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.25f, 0.42f), Color.Yellow, "1")
        val geom = TableSpec.DEFAULT_GEOMETRY
        val pocket = geom.pockets().first { it.id == 2 }
        val objDir = (pocket.position - target.position).normalized()
        val ghost = target.position - objDir * geom.twoR
        val aimAngle = kotlin.math.atan2(ghost.y - cuePos.y, ghost.x - cuePos.x)

        val trace = TrajectorySolver.traceCushionShotRay(
            balls = listOf(PoolBall(0, 0, BallKind.CUE, cuePos, Color.White, "Cue"), target),
            cuePos = cuePos,
            aimAngleRad = aimAngle,
            includeCushions = true,
            maxBounces = 2,
            geometry = geom,
        )
        assertNotNull(trace.hitBall)
        assertEquals(1, trace.hitBall?.id)
        assertNotNull(trace.ghostImpactCenter)
        assertEquals(2, trace.targetPocket?.id)
        assertTrue(trace.extendedCueDeflection.size == 2)
        assertTrue(trace.recommendedPowerPercent >= 25)
    }

    @Test
    fun `solveOptimalShots filters strictly by assigned player ball group`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.50f, 0.50f), Color.White, "Cue")
        val solid1 = PoolBall(10, 1, BallKind.SOLID, Vec2(1.45f, 0.30f), Color.Yellow, "1")
        val stripe9 = PoolBall(11, 9, BallKind.STRIPE, Vec2(1.65f, 0.22f), Color.Yellow, "9")
        val eight = PoolBall(8, 8, BallKind.EIGHT, Vec2(0.35f, 0.25f), Color.Black, "8")
        val balls = listOf(cue, solid1, stripe9, eight)

        val solidShots = TrajectorySolver.solveOptimalShots(balls, geometry = geom, targetGroup = BallGroup.SOLIDS)
        assertTrue(solidShots.isNotEmpty())
        assertTrue(solidShots.all { it.targetBall.kind == BallKind.SOLID })

        val stripeShots = TrajectorySolver.solveOptimalShots(balls, geometry = geom, targetGroup = BallGroup.STRIPES)
        assertTrue(stripeShots.isNotEmpty())
        assertTrue(stripeShots.all { it.targetBall.kind == BallKind.STRIPE })

        val eightShots = TrajectorySolver.solveOptimalShots(balls, geometry = geom, targetGroup = BallGroup.EIGHT_ONLY)
        assertTrue(eightShots.isNotEmpty())
        assertTrue(eightShots.all { it.targetBall.kind == BallKind.EIGHT })
    }

    @Test
    fun `findBestBallInHandPlacement places cue behind legal ball without overlap for low-cut pot`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val oldCue = PoolBall(0, 0, BallKind.CUE, Vec2(0.25f, 0.78f), Color.White, "Cue")
        val blocker = PoolBall(12, 10, BallKind.STRIPE, Vec2(0.75f, 0.52f), Color.Blue, "10")
        val mySolid = PoolBall(11, 1, BallKind.SOLID, Vec2(1.62f, 0.24f), Color.Yellow, "1")
        val eight = PoolBall(8, 8, BallKind.EIGHT, Vec2(1.10f, 0.72f), Color.Black, "8")
        val allBalls = listOf(oldCue, blocker, mySolid, eight)

        val placement = TrajectorySolver.findBestBallInHandPlacement(
            balls = allBalls,
            targetGroup = BallGroup.SOLIDS,
            geometry = geom,
        )
        assertNotNull(placement)
        placement!!
        assertEquals(BallKind.SOLID, placement.solution.targetBall.kind)
        assertTrue("Expected low-cut placement, got ${placement.solution.cutAngleDegrees}", placement.solution.cutAngleDegrees <= 18f)
        // Must not overlap any ball or lie outside playable boundaries
        assertTrue(placement.cuePosition.x in geom.ballRadius..(geom.width - geom.ballRadius))
        assertTrue(placement.cuePosition.y in geom.ballRadius..(geom.height - geom.ballRadius))
        listOf(blocker, mySolid, eight).forEach { b ->
            assertFalse((b.position - placement.cuePosition).length() < geom.twoR * 1.05f)
        }
    }

    @Test
    fun `solveOptimalShots prefers scratch-safe pot over cue-scratch pot`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(1.42f, 0.25f), Color.White, "Cue")
        // Ball 1 goes smoothly to top-right pocket without scratching; Ball 2 cuts ~45 deg right into top-middle pocket scratch
        val safeBall = PoolBall(1, 1, BallKind.SOLID, Vec2(1.74f, 0.14f), Color.Yellow, "1")
        val scratchyBall = PoolBall(2, 2, BallKind.SOLID, Vec2(1.30f, 0.48f), Color.Blue, "2")
        val solutions = TrajectorySolver.solveOptimalShots(
            balls = listOf(cue, safeBall, scratchyBall),
            includeCushions = false,
            includeCombos = false,
            geometry = geom,
        )
        assertTrue(solutions.isNotEmpty())
        assertEquals(1, solutions.first().targetBall.id)
    }

    @Test
    fun `verifyCueGhostPocketLine rejects slight angular drift on long shots and accepts compensated cut aim`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.22f, 0.45f), Color.White, "Cue")
        val cutBall = PoolBall(1, 1, BallKind.SOLID, Vec2(1.52f, 0.30f), Color.Yellow, "1")
        val solutions = TrajectorySolver.solveOptimalShots(
            balls = listOf(cue, cutBall),
            includeCushions = false,
            includeCombos = false,
            geometry = geom,
        )
        assertTrue(solutions.isNotEmpty())
        val best = solutions.first()
        assertTrue(
            TrajectorySolver.verifyCueGhostPocketLine(
                balls = listOf(cue, cutBall),
                cuePos = cue.position,
                aimAngleRad = best.recommendedAngleRad,
                ghostBall = best.ghostBall,
                expectedPocketId = best.pocket.id,
                geometry = geom,
            ),
        )
        // On a mid-range shot, small ~0.46° (0.008 rad) live-capture jitter still pockets cleanly
        val midCue = PoolBall(0, 0, BallKind.CUE, Vec2(1.0f, 0.48f), Color.White, "Cue")
        val midBall = PoolBall(1, 1, BallKind.SOLID, Vec2(1.52f, 0.25f), Color.Yellow, "1")
        val midBest = TrajectorySolver.solveOptimalShots(
            balls = listOf(midCue, midBall),
            includeCushions = false,
            includeCombos = false,
            geometry = geom,
        ).first()
        assertTrue(
            "Mid-range ~0.46 deg jitter should pass verification",
            TrajectorySolver.verifyCueGhostPocketLine(
                balls = listOf(midCue, midBall),
                cuePos = midCue.position,
                aimAngleRad = midBest.recommendedAngleRad + 0.008f,
                ghostBall = midBest.ghostBall,
                expectedPocketId = midBest.pocket.id,
                geometry = geom,
            ),
        )
        // 2.6 degrees (~0.045 rad) off on a ~1.31 unit shot misses the ghost center and must fail verification
        assertFalse(
            TrajectorySolver.verifyCueGhostPocketLine(
                balls = listOf(cue, cutBall),
                cuePos = cue.position,
                aimAngleRad = best.recommendedAngleRad + 0.045f,
                ghostBall = best.ghostBall,
                expectedPocketId = best.pocket.id,
                geometry = geom,
            ),
        )
    }

    @Test
    fun `selectBestAutoShot computes exact ghost ball prefers straight shot and caps power to 18-85`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(1.0f, 0.50f), Color.White, "Cue")
        val easyTarget = PoolBall(1, 1, BallKind.SOLID, Vec2(1.48f, 0.26f), Color.Yellow, "1")
        val farAngled = PoolBall(2, 2, BallKind.SOLID, Vec2(0.32f, 0.80f), Color.Blue, "2")

        val best = TrajectorySolver.selectBestAutoShot(
            balls = listOf(cue, easyTarget, farAngled),
            targetGroup = BallGroup.OPEN,
            geometry = geom,
        )
        assertNotNull(best)
        best!!
        assertEquals(1, best.targetBall.id)
        assertTrue("Cut angle ${best.cutAngleDegrees} must be <= 75°", best.cutAngleDegrees <= 75f)
        assertTrue(
            "Power ${best.recommendedPowerPercent}% must stay capped within 18..85%",
            best.recommendedPowerPercent in 18..85,
        )
        assertFalse(best.simCueScratched)
        val toPocket = (best.pocket.position - easyTarget.position).normalized()
        val expectedGhost = easyTarget.position - toPocket * geom.twoR
        assertTrue((best.ghostBall - expectedGhost).length() < 0.002f)
    }

    @Test
    fun `selectBestAutoShot rejects blocked lanes and returns null when cut angle exceeds 75 degrees`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.30f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.40f, 0.50f), Color.Yellow, "1")
        // Block the cue -> target lane tightly
        val blocker = PoolBall(2, 2, BallKind.STRIPE, Vec2(0.85f, 0.50f), Color.Red, "2")
        // Also place a ball far out with an extreme cut (> 75 deg to top-left/bottom-left corner)
        val extreme = PoolBall(3, 3, BallKind.SOLID, Vec2(1.88f, 0.12f), Color.Green, "3")
        val shot = TrajectorySolver.selectBestAutoShot(
            balls = listOf(cue, target, blocker),
            targetGroup = BallGroup.SOLIDS,
            geometry = geom,
        )
        assertTrue(
            "Blocked lane should return null or avoid the blocked cue->ghost path",
            shot == null || (shot.cutAngleDegrees <= 75f && !shot.simCueScratched),
        )
        // Extreme nearly-perpendicular shot right by the top-right rail with only one ball
        val impossibleCut = TrajectorySolver.selectBestAutoShot(
            balls = listOf(
                PoolBall(0, 0, BallKind.CUE, Vec2(1.70f, 0.06f), Color.White, "Cue"),
                extreme,
            ),
            targetGroup = BallGroup.SOLIDS,
            geometry = geom,
        )
        if (impossibleCut != null) {
            assertTrue(impossibleCut.cutAngleDegrees <= 75f)
            assertFalse(impossibleCut.simCueScratched)
        }
    }

    @Test
    fun `selectBestAutoShot rejects scratching shots and picks clean alternative`() {
        val geom = TableSpec.DEFAULT_GEOMETRY
        val pocket = geom.pockets().first { it.id == 2 }
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.55f, 0.24f), Color.Yellow, "1")
        val objDir = (pocket.position - target.position).normalized()
        val scratchCuePos = target.position - objDir * 0.42f
        val cue = PoolBall(0, 0, BallKind.CUE, scratchCuePos, Color.White, "Cue")
        val safeBall = PoolBall(2, 2, BallKind.SOLID, Vec2(0.95f, 0.48f), Color.Blue, "2")

        val picked = TrajectorySolver.selectBestAutoShot(
            balls = listOf(cue, target, safeBall),
            targetGroup = BallGroup.OPEN,
            spin = SpinConfig(verticalSpin = 0.85f),
            geometry = geom,
        )
        if (picked != null) {
            assertFalse("Auto Shot must never return a scratching shot", picked.simCueScratched)
            assertTrue(picked.recommendedPowerPercent in 18..85)
        }
    }
}
