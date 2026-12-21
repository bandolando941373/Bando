package com.example

import androidx.compose.ui.graphics.Color
import com.example.accessibility.ShotGesturePlanner
import com.example.model.AutoShootMode
import com.example.model.BallInHandPlacement
import com.example.model.BallKind
import com.example.model.NormalizedRect
import com.example.model.PoolBall
import com.example.model.TableGeometry
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class ShotGesturePlannerTest {

    @Test
    fun `cue pullback pulls strictly opposite aim vector when tracked line locks a pocket`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.20f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.40f, 0.22f), Color.Yellow, "1")
        val pocket = geom.pockets().first { it.id == 2 }
        val objDir = (pocket.position - target.position).normalized()
        val ghost = target.position - objDir * geom.twoR
        val aimRad = atan2(ghost.y - cue.position.y, ghost.x - cue.position.x)

        val ray = TrajectorySolver.traceCushionShotRay(
            balls = listOf(cue, target),
            cuePos = cue.position,
            aimAngleRad = aimRad,
            includeCushions = true,
            geometry = geom,
        )
        assertNotNull(ray.targetPocket)

        val frame = VisionFrameResult(
            tableBounds = NormalizedRect(0.05f, 0.20f, 0.95f, 0.80f),
            geometry = geom,
            balls = listOf(cue, target),
            solutions = emptyList(),
            activeCushionRay = ray,
            detectedAimAngleRad = aimRad,
            isAimLineTracked = true,
            feltCoveragePercent = 70,
            processingTimeMs = 10L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )

        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = true,
            powerScale = 1.0f,
        )
        assertNotNull(plan)
        plan!!
        // Tracked line is already potting into a pocket -> no redundant align tap
        assertNull(plan.alignEndX)
        assertTrue(plan.pullEndX < plan.pullStartX - 30f)
        assertTrue(plan.pullStartX in 26f..2374f)
        assertTrue(plan.pullEndX in 26f..2374f)
        assertTrue(plan.pullStartY in 26f..1054f)
        assertTrue(plan.pullEndY in 26f..1054f)
    }

    @Test
    fun `unpotted live ray automatically aims with clean stationary tap and pulls left power bar`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.55f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.55f, 0.25f), Color.Yellow, "1")
        val solutions = TrajectorySolver.solveOptimalShots(listOf(cue, target), geometry = geom)

        // Resting cue points down into empty rail (targetPocket == null)
        val strayRay = TrajectorySolver.traceCushionShotRay(
            balls = listOf(cue, target),
            cuePos = cue.position,
            aimAngleRad = (kotlin.math.PI / 2.0).toFloat(),
            includeCushions = true,
            geometry = geom,
        )
        assertNull(strayRay.targetPocket)

        val frame = VisionFrameResult(
            tableBounds = NormalizedRect(0.10f, 0.16f, 0.94f, 0.84f),
            geometry = geom,
            balls = listOf(cue, target),
            solutions = solutions,
            activeCushionRay = strayRay,
            isAimLineTracked = true,
            feltCoveragePercent = 65,
            processingTimeMs = 12L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )

        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.POWER_BAR_LEFT,
            alignBeforeShoot = true,
            powerScale = 1.0f,
        )
        assertNotNull(plan)
        plan!!
        assertNotNull(plan.alignStartX)
        assertNotNull(plan.alignEndX)
        // Clean stationary tap: start == end so Android never trips touchSlop
        assertEquals(plan.alignStartX!!, plan.alignEndX!!, 0.01f)
        assertEquals(plan.alignStartY!!, plan.alignEndY!!, 0.01f)
        assertTrue(plan.pullEndY > plan.pullStartY + 30f)
        assertTrue(plan.pullStartX < 240f)
        assertTrue(hypot(plan.pullEndX - plan.pullStartX, plan.pullEndY - plan.pullStartY) > 30f)
    }

    @Test
    fun `right power bar and custom power bar override place vertical pull stroke accurately`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.50f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.45f, 0.26f), Color.Yellow, "1")
        val solutions = TrajectorySolver.solveOptimalShots(listOf(cue, target), geometry = geom)

        val frame = VisionFrameResult(
            tableBounds = NormalizedRect(0.06f, 0.16f, 0.90f, 0.84f),
            geometry = geom,
            balls = listOf(cue, target),
            solutions = solutions,
            activeCushionRay = null,
            isAimLineTracked = false,
            feltCoveragePercent = 65,
            processingTimeMs = 12L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )

        val rightPlan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.POWER_BAR_RIGHT,
            alignBeforeShoot = true,
            powerScale = 1.0f,
        )
        assertNotNull(rightPlan)
        rightPlan!!
        assertTrue(rightPlan.pullStartX > 2100f)
        assertTrue(rightPlan.pullEndY > rightPlan.pullStartY + 30f)

        val customPlan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.POWER_BAR_LEFT,
            alignBeforeShoot = true,
            powerScale = 1.0f,
            useCustomPowerBar = true,
            powerBarXNorm = 0.11f,
            powerBarTopYNorm = 0.30f,
            powerBarBottomYNorm = 0.80f,
        )
        assertNotNull(customPlan)
        customPlan!!
        assertEquals(2400f * 0.11f, customPlan.pullStartX, 2.0f)
        assertEquals(1080f * 0.30f, customPlan.pullStartY, 2.0f)
    }

    @Test
    fun `aim tap near corner pocket preserves exact cue to ghost angle`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(1.45f, 0.28f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.88f, 0.09f), Color.Yellow, "1")
        val solutions = TrajectorySolver.solveOptimalShots(listOf(cue, target), geometry = geom)
        assertTrue(solutions.isNotEmpty())
        val best = solutions.first()
        val bounds = NormalizedRect(0.08f, 0.14f, 0.92f, 0.86f)
        val frame = VisionFrameResult(
            tableBounds = bounds,
            geometry = geom,
            balls = listOf(cue, target),
            solutions = solutions,
            activeCushionRay = null,
            isAimLineTracked = false,
            feltCoveragePercent = 70,
            processingTimeMs = 10L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )

        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = true,
            powerScale = 1.0f,
            preferSolvedBest = true,
        )
        assertNotNull(plan)
        plan!!

        val cuePx = ShotGesturePlanner.tableToScreenPoint(cue.position, bounds, 2400, 1080, geom)
        val ghostPx = ShotGesturePlanner.tableToScreenPoint(best.ghostBall, bounds, 2400, 1080, geom)
        val expectedDir = (ghostPx - cuePx).normalized()
        val plannedEnd = Vec2(plan.alignEndX!!, plan.alignEndY!!)
        val actualDir = (plannedEnd - cuePx).normalized()
        val dot = expectedDir.dot(actualDir)
        assertTrue("Expected zero angular error, dot=$dot", dot > 0.999f)

        val pullDir = Vec2(plan.pullEndX - plan.pullStartX, plan.pullEndY - plan.pullStartY).normalized()
        val pullDot = pullDir.dot(Vec2(-expectedDir.x, -expectedDir.y))
        assertTrue("Expected pullback strictly opposite aim, pullDot=$pullDot", pullDot > 0.999f)
    }

    @Test
    fun `rotation arc sweeps smoothly from current to target angle inside screen bounds`() {
        val cuePx = Vec2(800f, 540f)
        val currentAngle = 0.25f
        val targetAngle = -0.85f
        val arc = ShotGesturePlanner.buildRotationArc(
            cuePx = cuePx,
            currentScreenAngleRad = currentAngle,
            targetScreenAngleRad = targetAngle,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
        )
        assertTrue(arc.size >= 5)
        val startDir = (arc.first() - cuePx).normalized()
        val endDir = (arc.last() - cuePx).normalized()
        assertTrue(startDir.dot(Vec2(cos(currentAngle), sin(currentAngle))) > 0.99f)
        // Single swipe is capped at 0.95 rad (~54°) so 1.10 rad delta stops at -0.70 rad cleanly
        val expectedEnd = currentAngle - 0.95f
        assertTrue(endDir.dot(Vec2(cos(expectedEnd), sin(expectedEnd))) > 0.99f)
        arc.forEach { pt ->
            assertTrue(pt.x in 26f..2374f)
            assertTrue(pt.y in 26f..1054f)
        }
    }

    @Test
    fun `planner rejects unpocketable board instead of aiming at target ball center`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.50f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.20f, 0.50f), Color.Yellow, "1")

        // No solved pocket shots and stray ray points at nothing
        val strayRay = TrajectorySolver.traceCushionShotRay(
            balls = listOf(cue, target),
            cuePos = cue.position,
            aimAngleRad = (kotlin.math.PI / 2.0).toFloat(),
            includeCushions = false,
            geometry = geom,
        )
        assertNull(strayRay.targetPocket)

        val frame = VisionFrameResult(
            tableBounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f),
            geometry = geom,
            balls = listOf(cue, target),
            solutions = emptyList(),
            activeCushionRay = strayRay,
            isAimLineTracked = false,
            feltCoveragePercent = 70,
            processingTimeMs = 10L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )

        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = true,
            powerScale = 1.0f,
        )
        assertNull(plan)
    }

    @Test
    fun `close shot uses shorter cue pullback drag than far shot and passes ghost line check`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val bounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)

        // Close shot near top-right corner pocket
        val closeCue = PoolBall(0, 0, BallKind.CUE, Vec2(1.62f, 0.22f), Color.White, "Cue")
        val closeTarget = PoolBall(1, 1, BallKind.SOLID, Vec2(1.84f, 0.10f), Color.Yellow, "1")
        val closeSols = TrajectorySolver.solveOptimalShots(listOf(closeCue, closeTarget), geometry = geom)
        assertTrue(closeSols.isNotEmpty())
        val closeBest = closeSols.first()

        // Far cross-table 34-degree cut shot (target center misses pocket; ghost ball sinks it)
        val farCue = PoolBall(0, 0, BallKind.CUE, Vec2(0.28f, 0.25f), Color.White, "Cue")
        val farTarget = PoolBall(1, 1, BallKind.SOLID, Vec2(1.48f, 0.32f), Color.Yellow, "1")
        val farSols = TrajectorySolver.solveOptimalShots(listOf(farCue, farTarget), geometry = geom)
        assertTrue(farSols.isNotEmpty())
        val farBest = farSols.first()

        assertTrue(
            TrajectorySolver.verifyCueGhostPocketLine(
                balls = listOf(farCue, farTarget),
                cuePos = farCue.position,
                aimAngleRad = farBest.recommendedAngleRad,
                ghostBall = farBest.ghostBall,
                expectedPocketId = farBest.pocket.id,
                geometry = geom,
            ),
        )
        // Aiming straight at target center on angled shot must fail ghost->pocket verification
        val centerAngle = atan2(farTarget.position.y - farCue.position.y, farTarget.position.x - farCue.position.x)
        assertTrue(
            !TrajectorySolver.verifyCueGhostPocketLine(
                balls = listOf(farCue, farTarget),
                cuePos = farCue.position,
                aimAngleRad = centerAngle,
                ghostBall = farBest.ghostBall,
                expectedPocketId = farBest.pocket.id,
                geometry = geom,
            ),
        )

        val closePlan = ShotGesturePlanner.buildShotGesturePlan(
            result = VisionFrameResult(
                tableBounds = bounds,
                geometry = geom,
                balls = listOf(closeCue, closeTarget),
                solutions = closeSols,
                feltCoveragePercent = 70,
                processingTimeMs = 10L,
                isTableLocked = true,
                frameWidth = 2400,
                frameHeight = 1080,
            ),
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = true,
            powerScale = 1.0f,
            preferSolvedBest = true,
        )!!

        val farPlan = ShotGesturePlanner.buildShotGesturePlan(
            result = VisionFrameResult(
                tableBounds = bounds,
                geometry = geom,
                balls = listOf(farCue, farTarget),
                solutions = farSols,
                feltCoveragePercent = 70,
                processingTimeMs = 10L,
                isTableLocked = true,
                frameWidth = 2400,
                frameHeight = 1080,
            ),
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = true,
            powerScale = 1.0f,
            preferSolvedBest = true,
        )!!

        val closeDragPx = hypot(closePlan.pullEndX - closePlan.pullStartX, closePlan.pullEndY - closePlan.pullStartY)
        val farDragPx = hypot(farPlan.pullEndX - farPlan.pullStartX, farPlan.pullEndY - farPlan.pullStartY)
        assertTrue(
            "Expected close drag ($closeDragPx px) < far drag ($farDragPx px)",
            closeDragPx + 40f < farDragPx,
        )
        assertEquals(AutoShootMode.CUE_PULLBACK, AutoShootMode.entries.first())
        assertTrue(closeBest.recommendedPowerPercent < farBest.recommendedPowerPercent)
    }

    @Test
    fun `buildBallInHandMovePlan generates valid screen drag coordinates from cue to optimal spot`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val bounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)
        val currentCue = PoolBall(0, 0, BallKind.CUE, Vec2(0.35f, 0.72f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.55f, 0.28f), Color.Yellow, "1")
        val placement = TrajectorySolver.findBestBallInHandPlacement(
            balls = listOf(currentCue, target),
            geometry = geom,
        )
        assertNotNull(placement)
        placement!!

        val movePlan = ShotGesturePlanner.buildBallInHandMovePlan(
            currentCueTable = currentCue.position,
            placement = placement,
            bounds = bounds,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            geometry = geom,
        )
        assertNotNull(movePlan)
        movePlan!!
        assertTrue(movePlan.endX > movePlan.startX + 40f)
        assertTrue(movePlan.startX in 26f..2374f)
        assertTrue(movePlan.endX in 26f..2374f)
        assertTrue(movePlan.durationMs in 390L..640L)
    }

    @Test
    fun `fine rotation arc supports wide lever arm and gain multiplier while power bar keeps topY anchor`() {
        val cuePx = Vec2(1200f, 540f)
        val baseArc = ShotGesturePlanner.buildRotationArc(
            cuePx = cuePx,
            currentScreenAngleRad = 0.0f,
            targetScreenAngleRad = 0.08f,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            gainMultiplier = 1.0f,
            radiusScale = 1.0f,
        )
        val wideArc = ShotGesturePlanner.buildRotationArc(
            cuePx = cuePx,
            currentScreenAngleRad = 0.0f,
            targetScreenAngleRad = 0.08f,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            gainMultiplier = 1.25f,
            radiusScale = 1.48f,
        )
        assertTrue(baseArc.size >= 2 && wideArc.size >= 2)
        val baseRadius = hypot(baseArc.first().x - cuePx.x, baseArc.first().y - cuePx.y)
        val wideRadius = hypot(wideArc.first().x - cuePx.x, wideArc.first().y - cuePx.y)
        assertTrue("Expected wide fine-orbit radius ($wideRadius) > base ($baseRadius)", wideRadius > baseRadius + 40f)

        val endAngleBase = atan2(baseArc.last().y - cuePx.y, baseArc.last().x - cuePx.x)
        val endAngleWide = atan2(wideArc.last().y - cuePx.y, wideArc.last().x - cuePx.x)
        assertEquals(0.08f, endAngleBase, 0.01f)
        assertEquals(0.10f, endAngleWide, 0.01f)

        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.50f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.45f, 0.26f), Color.Yellow, "1")
        val frame = VisionFrameResult(
            tableBounds = NormalizedRect(0.10f, 0.16f, 0.94f, 0.84f),
            geometry = geom,
            balls = listOf(cue, target),
            solutions = TrajectorySolver.solveOptimalShots(listOf(cue, target), geometry = geom),
            feltCoveragePercent = 70,
            processingTimeMs = 10L,
            isTableLocked = true,
            frameWidth = 2400,
            frameHeight = 1080,
        )
        // Floating pill overlaps left power bar area at (x=0.05..0.18, y=0.20..0.30)
        val pillOverlap = NormalizedRect(0.01f, 0.20f, 0.18f, 0.32f)
        val barPlan = ShotGesturePlanner.buildShotGesturePlan(
            result = frame,
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.POWER_BAR_LEFT,
            alignBeforeShoot = false,
            powerScale = 1.0f,
            pillAvoidRectNorm = pillOverlap,
            preferSolvedBest = true,
        )!!
        assertEquals(1080f * 0.25f, barPlan.pullStartY, 1.0f)
    }

    @Test
    fun `rotation arc stays strictly circular when floating pill overlaps sweep path`() {
        val cuePx = Vec2(1200f, 540f)
        val pill = NormalizedRect(0.55f, 0.45f, 0.65f, 0.56f)
        val arc = ShotGesturePlanner.buildRotationArc(
            cuePx = cuePx,
            currentScreenAngleRad = -0.35f,
            targetScreenAngleRad = 0.35f,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            pillAvoidRectNorm = pill,
        )
        assertTrue(arc.size >= 5)
        val r0 = hypot(arc.first().x - cuePx.x, arc.first().y - cuePx.y)
        arc.forEach { pt ->
            val r = hypot(pt.x - cuePx.x, pt.y - cuePx.y)
            assertEquals("Arc point must preserve constant radius around cue ball", r0, r, 1.5f)
        }
    }

    @Test
    fun `cue pullback stays strictly collinear with shot axis when pill overlaps start`() {
        val geom = TableGeometry(width = 2.0f, height = 1.0f, ballRadius = 0.032f)
        val bounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)
        val cue = PoolBall(0, 0, BallKind.CUE, Vec2(0.95f, 0.50f), Color.White, "Cue")
        val target = PoolBall(1, 1, BallKind.SOLID, Vec2(1.55f, 0.24f), Color.Yellow, "1")
        val solutions = TrajectorySolver.solveOptimalShots(listOf(cue, target), geometry = geom)
        val best = solutions.first()
        val cuePx = ShotGesturePlanner.tableToScreenPoint(cue.position, bounds, 2400, 1080, geom)
        val ghostPx = ShotGesturePlanner.tableToScreenPoint(best.ghostBall, bounds, 2400, 1080, geom)
        val expectedPullDir = (cuePx - ghostPx).normalized()
        // Place pill directly behind the cue ball along the pullback start zone
        val pillCenter = cuePx + expectedPullDir * 55f
        val pill = NormalizedRect(
            left = (pillCenter.x - 45f) / 2400f,
            top = (pillCenter.y - 25f) / 1080f,
            right = (pillCenter.x + 45f) / 2400f,
            bottom = (pillCenter.y + 25f) / 1080f,
        )
        val plan = ShotGesturePlanner.buildShotGesturePlan(
            result = VisionFrameResult(
                tableBounds = bounds,
                geometry = geom,
                balls = listOf(cue, target),
                solutions = solutions,
                feltCoveragePercent = 70,
                processingTimeMs = 10L,
                isTableLocked = true,
                frameWidth = 2400,
                frameHeight = 1080,
            ),
            selectedIndex = 0,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            mode = AutoShootMode.CUE_PULLBACK,
            alignBeforeShoot = false,
            powerScale = 1.0f,
            pillAvoidRectNorm = pill,
            preferSolvedBest = true,
        )!!
        val actualPullDir = Vec2(plan.pullEndX - plan.pullStartX, plan.pullEndY - plan.pullStartY).normalized()
        assertTrue(
            "Pullback must remain strictly collinear with shot axis, dot=${actualPullDir.dot(expectedPullDir)}",
            actualPullDir.dot(expectedPullDir) > 0.998f,
        )
    }
}
