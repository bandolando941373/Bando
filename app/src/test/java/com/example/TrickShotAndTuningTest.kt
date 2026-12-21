package com.example

import androidx.compose.ui.graphics.Color
import com.example.accessibility.ShotGesturePlanner
import com.example.data.CalibrationCodec
import com.example.model.AutoShootMode
import com.example.model.BallKind
import com.example.model.GameCalibration
import com.example.model.NormalizedRect
import com.example.model.PoolBall
import com.example.model.ShotType
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrickShotAndTuningTest {

    private fun ball(id: Int, kind: BallKind, x: Float, y: Float) = PoolBall(
        id = id,
        number = id,
        kind = kind,
        position = Vec2(x, y),
        displayColor = Color.White,
        label = if (kind == BallKind.CUE) "Cue" else id.toString(),
    )

    @Test
    fun findsOneRailKickTrickShotWhenDirectPathIsBlocked() {
        val balls = listOf(
            ball(0, BallKind.CUE, 0.55f, 0.35f),
            // Blocker sitting directly between cue ball and target ball #1
            ball(9, BallKind.STRIPE, 0.90f, 0.35f),
            // Target ball lined cleanly into Top-Right corner pocket after a top-rail kick
            ball(1, BallKind.SOLID, 1.32f, 0.35f),
        )
        val solutions = TrajectorySolver.solveOptimalShots(
            balls = balls,
            includeCushions = true,
            includeCombos = false,
            maxResults = 8,
            geometry = TableSpec.DEFAULT_GEOMETRY,
            preferTrickShots = true,
        )
        val kick = solutions.firstOrNull { it.shotType == ShotType.KICK }
        assertNotNull("Expected a 1-rail Kick trick shot when direct path is blocked", kick)
        assertTrue("Kick shot must include 3 cuePath points (cue -> rail -> ghost)", kick!!.cuePath.size == 3)
        assertNotNull("Kick shot must store cushion bounce point", kick.bankBouncePoint)
    }

    @Test
    fun trickShotModePrioritizesBankOrKickOrComboOverDirect() {
        val balls = listOf(
            ball(0, BallKind.CUE, 0.55f, 0.55f),
            ball(1, BallKind.SOLID, 1.05f, 0.48f),
            ball(2, BallKind.SOLID, 1.55f, 0.25f),
        )
        val trickSols = TrajectorySolver.solveOptimalShots(
            balls = balls,
            includeCushions = true,
            includeCombos = true,
            maxResults = 6,
            geometry = TableSpec.DEFAULT_GEOMETRY,
            preferTrickShots = true,
        )
        assertTrue("Should produce solutions", trickSols.isNotEmpty())
        val first = trickSols.first()
        assertTrue(
            "Trick Shot mode should promote non-direct trick shots when available, got ${first.shotType}",
            first.shotType != ShotType.DIRECT,
        )
    }

    @Test
    fun explicitSolutionPreventsPullbackFromJumpingToReorderedBall() {
        val balls = listOf(
            ball(0, BallKind.CUE, 0.50f, 0.50f),
            ball(1, BallKind.SOLID, 1.50f, 0.25f),
            ball(2, BallKind.SOLID, 1.50f, 0.75f),
        )
        val sols = TrajectorySolver.solveOptimalShots(balls, includeCushions = false, includeCombos = false)
        assertTrue("Need at least 2 distinct solutions", sols.size >= 2)
        val chosen = sols[1]
        // Reverse order to simulate frame jitter reordering solutions before pullback
        val jitteredFrame = VisionFrameResult(
            tableBounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f),
            geometry = TableSpec.DEFAULT_GEOMETRY,
            balls = balls,
            solutions = sols.reversed(),
            feltCoveragePercent = 65,
            processingTimeMs = 12L,
            isTableLocked = true,
            frameWidth = 1080,
            frameHeight = 1920,
        )
        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = jitteredFrame,
            selectedIndex = 1,
            screenWidthPx = 1080,
            screenHeightPx = 1920,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = false,
            powerScale = 1.0f,
            preferSolvedBest = true,
            explicitSolution = chosen,
        )
        assertNotNull(plan)
        assertTrue(
            "Plan label should match explicit chosen ball #${chosen.targetBall.label}, got ${plan!!.shotLabel}",
            plan.shotLabel.contains("#${chosen.targetBall.label}"),
        )
    }

    @Test
    fun powerCurveGivesStrongControlledDriveOnMediumDirectShot() {
        val balls = listOf(
            ball(0, BallKind.CUE, 0.50f, 0.50f),
            ball(1, BallKind.SOLID, 1.25f, 0.22f),
        )
        val best = TrajectorySolver.solveOptimalShots(balls, includeCushions = false, includeCombos = false).first()
        assertTrue(
            "Medium shot power should be firm (50-82%), got ${best.recommendedPowerPercent}%",
            best.recommendedPowerPercent in 50..82,
        )
    }

    @Test
    fun calibrationCodecRoundTripsTrickAndRunOutSettings() {
        val original = GameCalibration(
            packageName = "com.example.poolpro",
            trickShotMode = true,
            rapidRunOutMode = false,
            minAutoShootProbPercent = 24,
        )
        val encoded = CalibrationCodec.encodeProfiles(mapOf(original.packageName to original))
        val decoded = CalibrationCodec.decodeProfiles(encoded)[original.packageName]
        assertNotNull(decoded)
        decoded!!

        assertEquals(true, decoded.trickShotMode)
        assertEquals(false, decoded.rapidRunOutMode)
        assertEquals(24, decoded.minAutoShootProbPercent)
    }
}
