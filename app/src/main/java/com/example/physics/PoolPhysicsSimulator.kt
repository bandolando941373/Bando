package com.example.physics

import com.example.model.BallKind
import com.example.model.PoolBall
import com.example.model.SpinConfig
import com.example.model.TableGeometry
import com.example.model.TableSpec
import com.example.model.Vec2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class SimBallState(
    val id: Int,
    val number: Int,
    val kind: BallKind,
    var x: Float,
    var y: Float,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var pocketed: Boolean = false,
    var pocketId: Int? = null,
)

data class SimulationResult(
    val targetPocketed: Boolean,
    val pocketedInExpected: Boolean,
    val pocketedPocketId: Int?,
    val cueScratched: Boolean,
    val earlyEightPocketed: Boolean,
    val wrongBallFirst: Boolean,
    val finalCuePos: Vec2,
    val remainingBalls: List<PoolBall>,
    val targetPath: List<Vec2>,
    val cuePath: List<Vec2>,
    val settledCleanly: Boolean,
    val usedPowerPercent: Int,
)

/**
 * Pure-Kotlin 2D rigid-body pool physics simulator running forward on a copied world state
 * before firing so shots are verified to pocket the target ball without scratching or knocking
 * the 8-ball in early, and to predict where the cue ball stops for next-shot position play.
 */
object PoolPhysicsSimulator {

    private const val FIXED_DT = 1f / 120f
    private const val MAX_STEPS = 480 // Up to 4.0s of virtual roll
    private const val STOP_SPEED = 0.018f
    private const val BALL_RESTITUTION = 0.94f
    private const val RAIL_RESTITUTION = 0.86f
    private const val CLOTH_DECEL = 0.82f // Units/s^2 (table width ~ 2.0 units)
    private const val MAX_CUE_SPEED = 4.35f
    private const val MIN_CUE_SPEED = 0.95f

    /**
     * Converts a shot power percent [16..100] into initial cue-ball speed in table units/sec.
     */
    fun powerPercentToSpeed(powerPercent: Int): Float {
        val t = ((powerPercent.coerceIn(16, 100) - 16) / 84f).coerceIn(0f, 1f)
        return MIN_CUE_SPEED + (MAX_CUE_SPEED - MIN_CUE_SPEED) * t
    }

    /**
     * Runs a forward simulation on a deep copy of [balls] without mutating the caller's list.
     */
    fun simulateShot(
        balls: List<PoolBall>,
        aimAngleRad: Float,
        powerPercent: Int,
        spin: SpinConfig = SpinConfig(),
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        targetBallId: Int,
        expectedPocketId: Int,
        allowEarlyEight: Boolean = false,
        recordPathEveryNSteps: Int = 4,
        pocketTargetBallId: Int = targetBallId,
    ): SimulationResult {
        val state = balls.map { b ->
            SimBallState(
                id = b.id,
                number = b.number,
                kind = b.kind,
                x = b.position.x,
                y = b.position.y,
            )
        }
        val cue = state.firstOrNull { it.kind == BallKind.CUE }
        if (cue == null) {
            return SimulationResult(
                targetPocketed = false,
                pocketedInExpected = false,
                pocketedPocketId = null,
                cueScratched = true,
                earlyEightPocketed = false,
                wrongBallFirst = false,
                finalCuePos = Vec2(geometry.width * 0.5f, geometry.height * 0.5f),
                remainingBalls = balls,
                targetPath = emptyList(),
                cuePath = emptyList(),
                settledCleanly = true,
                usedPowerPercent = powerPercent,
            )
        }

        val speed = powerPercentToSpeed(powerPercent)
        val aimDx = cos(aimAngleRad)
        val aimDy = sin(aimAngleRad)
        cue.vx = aimDx * speed
        cue.vy = aimDy * speed

        val pockets = geometry.pockets()
        val r = geometry.ballRadius
        val twoR = geometry.twoR
        val twoRSq = twoR * twoR
        val minX = r
        val maxX = geometry.width - r
        val minY = r
        val maxY = geometry.height - r
        val pocketR = geometry.pocketCaptureRadius * 1.06f
        val pocketRSq = pocketR * pocketR

        val cuePath = ArrayList<Vec2>(40).apply { add(Vec2(cue.x, cue.y)) }
        val targetStart = state.firstOrNull { it.id == pocketTargetBallId }
        val targetPath = ArrayList<Vec2>(40).apply {
            if (targetStart != null) add(Vec2(targetStart.x, targetStart.y))
        }

        var firstCueHitId: Int? = null
        var firstCueHitDone = false
        var spinBiasApplied = false
        var settled = false
        var stepsRun = 0

        for (step in 1..MAX_STEPS) {
            stepsRun = step
            var anyMoving = false

            // 1. Advance positions & check pocket captures
            for (b in state) {
                if (b.pocketed) continue
                b.x += b.vx * FIXED_DT
                b.y += b.vy * FIXED_DT

                // Check pocket capture
                for (p in pockets) {
                    val dx = b.x - p.position.x
                    val dy = b.y - p.position.y
                    if (dx * dx + dy * dy <= pocketRSq) {
                        b.pocketed = true
                        b.pocketId = p.id
                        b.vx = 0f
                        b.vy = 0f
                        break
                    }
                }
                if (b.pocketed) continue

                // 2. Rail reflections (with side-english tangent bias on cue ball)
                if (b.x < minX) {
                    b.x = minX
                    b.vx = abs(b.vx) * RAIL_RESTITUTION
                    if (b.kind == BallKind.CUE && abs(spin.sideEnglish) > 0.05f) {
                        b.vy += spin.sideEnglish * abs(b.vx) * 0.22f
                    }
                } else if (b.x > maxX) {
                    b.x = maxX
                    b.vx = -abs(b.vx) * RAIL_RESTITUTION
                    if (b.kind == BallKind.CUE && abs(spin.sideEnglish) > 0.05f) {
                        b.vy -= spin.sideEnglish * abs(b.vx) * 0.22f
                    }
                }
                if (b.y < minY) {
                    b.y = minY
                    b.vy = abs(b.vy) * RAIL_RESTITUTION
                    if (b.kind == BallKind.CUE && abs(spin.sideEnglish) > 0.05f) {
                        b.vx -= spin.sideEnglish * abs(b.vy) * 0.22f
                    }
                } else if (b.y > maxY) {
                    b.y = maxY
                    b.vy = -abs(b.vy) * RAIL_RESTITUTION
                    if (b.kind == BallKind.CUE && abs(spin.sideEnglish) > 0.05f) {
                        b.vx += spin.sideEnglish * abs(b.vy) * 0.22f
                    }
                }
            }

            // 3. Pairwise ball-ball elastic collisions
            val n = state.size
            for (i in 0 until n) {
                val a = state[i]
                if (a.pocketed) continue
                for (j in i + 1 until n) {
                    val b = state[j]
                    if (b.pocketed) continue
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val distSq = dx * dx + dy * dy
                    if (distSq >= twoRSq || distSq < 1e-8f) continue

                    val dist = kotlin.math.sqrt(distSq)
                    val nx = dx / dist
                    val ny = dy / dist

                    // Separate overlapping balls cleanly
                    val overlap = (twoR - dist) * 0.501f
                    a.x -= nx * overlap
                    a.y -= ny * overlap
                    b.x += nx * overlap
                    b.y += ny * overlap

                    val rvx = b.vx - a.vx
                    val rvy = b.vy - a.vy
                    val relNormal = rvx * nx + rvy * ny
                    if (relNormal >= 0f) continue

                    val impulse = -(1f + BALL_RESTITUTION) * relNormal * 0.5f
                    val ix = impulse * nx
                    val iy = impulse * ny
                    a.vx -= ix
                    a.vy -= iy
                    b.vx += ix
                    b.vy += iy

                    if (!firstCueHitDone && (a.kind == BallKind.CUE || b.kind == BallKind.CUE)) {
                        firstCueHitDone = true
                        firstCueHitId = if (a.kind == BallKind.CUE) b.id else a.id

                        // Apply longitudinal follow/draw spin once right after cue-object impact
                        if (!spinBiasApplied && abs(spin.verticalSpin) > 0.05f) {
                            spinBiasApplied = true
                            val cueRef = if (a.kind == BallKind.CUE) a else b
                            val followKick = spin.verticalSpin * speed * 0.28f
                            cueRef.vx += aimDx * followKick
                            cueRef.vy += aimDy * followKick
                        }
                    }
                }
            }

            // 4. Rolling cloth friction
            val dv = CLOTH_DECEL * FIXED_DT
            for (b in state) {
                if (b.pocketed) continue
                val spd = hypot(b.vx, b.vy)
                if (spd <= STOP_SPEED) {
                    b.vx = 0f
                    b.vy = 0f
                } else {
                    val nextSpd = (spd - dv).coerceAtLeast(0f)
                    val scale = nextSpd / spd
                    b.vx *= scale
                    b.vy *= scale
                    anyMoving = true
                }
            }

            if (step % recordPathEveryNSteps == 0) {
                if (!cue.pocketed && cuePath.size < 48) {
                    cuePath.add(Vec2(cue.x, cue.y))
                }
                val tBall = state.firstOrNull { it.id == pocketTargetBallId }
                if (tBall != null && !tBall.pocketed && targetPath.size < 48) {
                    targetPath.add(Vec2(tBall.x, tBall.y))
                }
            }

            if (!anyMoving) {
                settled = true
                break
            }
        }

        if (!cue.pocketed) cuePath.add(Vec2(cue.x, cue.y))
        val targetFinal = state.firstOrNull { it.id == pocketTargetBallId }
        if (targetFinal != null && !targetFinal.pocketed) {
            targetPath.add(Vec2(targetFinal.x, targetFinal.y))
        }

        val targetPocketed = targetFinal?.pocketed == true
        val pocketedId = targetFinal?.pocketId
        val pocketedInExpected = targetPocketed && pocketedId == expectedPocketId
        val cueScratched = cue.pocketed
        val earlyEight = !allowEarlyEight && state.any { it.kind == BallKind.EIGHT && it.pocketed && it.id != pocketTargetBallId }
        val wrongFirst = firstCueHitId != null && firstCueHitId != targetBallId

        val remaining = ArrayList<PoolBall>(balls.size)
        for (orig in balls) {
            val s = state.firstOrNull { it.id == orig.id } ?: continue
            if (!s.pocketed) {
                remaining.add(
                    orig.copy(
                        position = Vec2(s.x, s.y),
                        velocity = Vec2(0f, 0f),
                        isMoving = false,
                    ),
                )
            }
        }

        return SimulationResult(
            targetPocketed = targetPocketed,
            pocketedInExpected = pocketedInExpected,
            pocketedPocketId = pocketedId,
            cueScratched = cueScratched,
            earlyEightPocketed = earlyEight,
            wrongBallFirst = wrongFirst,
            finalCuePos = Vec2(cue.x, cue.y),
            remainingBalls = remaining,
            targetPath = targetPath,
            cuePath = cuePath,
            settledCleanly = settled && stepsRun <= MAX_STEPS,
            usedPowerPercent = powerPercent,
        )
    }

    /**
     * Tries the planned power first, and if the ball rolls slightly short without scratching,
     * tests gentle power bumps (+10%, +20%) to find the lowest crisp power that drops it cleanly.
     */
    fun simulateWithPowerTuning(
        balls: List<PoolBall>,
        aimAngleRad: Float,
        basePowerPercent: Int,
        spin: SpinConfig = SpinConfig(),
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        targetBallId: Int,
        expectedPocketId: Int,
        allowEarlyEight: Boolean = false,
        pocketTargetBallId: Int = targetBallId,
        maxPowerPercent: Int = 98,
    ): SimulationResult {
        val cappedBase = basePowerPercent.coerceAtMost(maxPowerPercent)
        val first = simulateShot(
            balls = balls,
            aimAngleRad = aimAngleRad,
            powerPercent = cappedBase,
            spin = spin,
            geometry = geometry,
            targetBallId = targetBallId,
            expectedPocketId = expectedPocketId,
            allowEarlyEight = allowEarlyEight,
            pocketTargetBallId = pocketTargetBallId,
        )
        if (first.pocketedInExpected && !first.cueScratched && !first.earlyEightPocketed) {
            return first
        }
        val bumps = intArrayOf(10, 20)
        for (bump in bumps) {
            val tunedPower = (cappedBase + bump).coerceAtMost(maxPowerPercent)
            if (tunedPower <= cappedBase) continue
            val retry = simulateShot(
                balls = balls,
                aimAngleRad = aimAngleRad,
                powerPercent = tunedPower,
                spin = spin,
                geometry = geometry,
                targetBallId = targetBallId,
                expectedPocketId = expectedPocketId,
                allowEarlyEight = allowEarlyEight,
                pocketTargetBallId = pocketTargetBallId,
            )
            if (retry.pocketedInExpected && !retry.cueScratched && !retry.earlyEightPocketed) {
                return retry
            }
        }
        return first
    }
}
