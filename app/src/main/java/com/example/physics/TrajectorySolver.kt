package com.example.physics

import com.example.model.BallGroup
import com.example.model.BallInHandPlacement
import com.example.model.BallKind
import com.example.model.CushionRayTrace
import com.example.model.Pocket
import com.example.model.PoolBall
import com.example.model.PowerCalibrationCurve
import com.example.model.ShotSolution
import com.example.model.ShotType
import com.example.model.SpinConfig
import com.example.model.TableGeometry
import com.example.model.TableSpec
import com.example.model.Vec2
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object TrajectorySolver {

    const val MAX_CUT_ANGLE_DEG = 75f
    const val AUTO_SHOT_MIN_POWER = 18
    const val AUTO_SHOT_MAX_POWER = 85
    const val MAX_VERIFY_ANGLE_ERR_RAD = 0.070f // ~4.0 degrees

    fun selectLegalTargetBalls(
        balls: List<PoolBall>,
        targetGroup: BallGroup,
    ): List<PoolBall> {
        val objectBalls = balls.filter { it.kind != BallKind.CUE }
        if (objectBalls.isEmpty()) return emptyList()
        return when (targetGroup) {
            BallGroup.OPEN -> objectBalls
            BallGroup.SOLIDS -> {
                val solids = objectBalls.filter { it.kind == BallKind.SOLID }
                solids.ifEmpty { objectBalls.filter { it.kind == BallKind.EIGHT } }
            }
            BallGroup.STRIPES -> {
                val stripes = objectBalls.filter { it.kind == BallKind.STRIPE }
                stripes.ifEmpty { objectBalls.filter { it.kind == BallKind.EIGHT } }
            }
            BallGroup.EIGHT_ONLY -> {
                objectBalls.filter { it.kind == BallKind.EIGHT }
            }
        }
    }

    fun solveOptimalShots(
        balls: List<PoolBall>,
        includeCushions: Boolean = true,
        includeCombos: Boolean = true,
        spin: SpinConfig = SpinConfig(),
        maxResults: Int = 6,
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        targetGroup: BallGroup = BallGroup.OPEN,
        preferTrickShots: Boolean = false,
        verifyWithSimulation: Boolean = true,
    ): List<ShotSolution> {
        val cueBall = balls.firstOrNull { it.kind == BallKind.CUE } ?: return emptyList()
        val allObjectBalls = balls.filter { it.kind != BallKind.CUE }
        val legalTargets = selectLegalTargetBalls(balls, targetGroup)
        if (legalTargets.isEmpty()) return emptyList()

        val pockets = geometry.pockets()
        val candidates = mutableListOf<ShotSolution>()
        val nonEightRemaining = allObjectBalls.any { it.kind != BallKind.EIGHT }

        for (target in legalTargets) {
            val eightBallPenalty = if (
                target.kind == BallKind.EIGHT &&
                targetGroup != BallGroup.EIGHT_ONLY &&
                nonEightRemaining
            ) 48f else 0f

            for (pocket in pockets) {
                evaluateDirectShot(cueBall, target, pocket, balls, geometry, spin, eightBallPenalty)?.let {
                    candidates.add(it)
                }

                if (includeCushions) {
                    evaluateOneRailBankShots(cueBall, target, pocket, balls, geometry, spin, eightBallPenalty)
                        .forEach { candidates.add(it) }
                    evaluateOneRailKickShots(cueBall, target, pocket, balls, geometry, spin, eightBallPenalty)
                        .forEach { candidates.add(it) }
                    evaluateTwoRailBankShots(cueBall, target, pocket, balls, geometry, spin, eightBallPenalty)
                        .forEach { candidates.add(it) }
                }

                if (includeCombos && allObjectBalls.size >= 2) {
                    evaluateComboShots(
                        cueBall = cueBall,
                        firstBall = target,
                        pocket = pocket,
                        allBalls = balls,
                        geom = geometry,
                        spin = spin,
                        extraPenalty = eightBallPenalty,
                        targetGroup = targetGroup,
                    ).forEach { candidates.add(it) }
                }
            }
        }

        val sorted = if (preferTrickShots) {
            val hasTrick = candidates.any { it.shotType != ShotType.DIRECT && it.potProbabilityPercent >= 18 }
            if (hasTrick) {
                candidates.sortedBy { sol ->
                    val trickBonus = when (sol.shotType) {
                        ShotType.BANK -> -28f
                        ShotType.KICK -> -26f
                        ShotType.COMBO -> -30f
                        ShotType.DIRECT -> 16f
                    }
                    sol.difficultyScore + trickBonus
                }
            } else {
                candidates.sortedBy { it.difficultyScore }
            }
        } else {
            candidates.sortedBy { it.difficultyScore }
        }

        val distinct = sorted
            .distinctBy { "${it.targetBall.id}-${it.secondObjectBall?.id ?: -1}-${it.pocket.id}-${it.shotType.name}" }
        if (!verifyWithSimulation) {
            return distinct.take(maxResults)
        }

        val toVerify = distinct.take(maxOf(maxResults * 2, 12))
        val verified = toVerify.map { cand ->
            val pocketTargetId = if (cand.shotType == ShotType.COMBO && cand.secondObjectBall != null) {
                cand.secondObjectBall.id
            } else {
                cand.targetBall.id
            }
            val sim = PoolPhysicsSimulator.simulateWithPowerTuning(
                balls = balls,
                aimAngleRad = cand.recommendedAngleRad,
                basePowerPercent = cand.recommendedPowerPercent,
                spin = spin,
                geometry = geometry,
                targetBallId = cand.targetBall.id,
                expectedPocketId = cand.pocket.id,
                allowEarlyEight = (targetGroup == BallGroup.EIGHT_ONLY),
                pocketTargetBallId = pocketTargetId,
            )
            when {
                sim.pocketedInExpected && !sim.cueScratched && !sim.earlyEightPocketed && !sim.wrongBallFirst -> {
                    val leaveScore = computeNextShotLeaveScore(
                        remainingBalls = sim.remainingBalls,
                        cuePos = sim.finalCuePos,
                        targetGroup = targetGroup,
                        geometry = geometry,
                    )
                    cand.copy(
                        recommendedPowerPercent = sim.usedPowerPercent,
                        simVerified = true,
                        simCueScratched = false,
                        simFinalCuePos = sim.finalCuePos,
                        nextShotLeaveScore = leaveScore,
                        difficultyScore = (cand.difficultyScore - 10f - leaveScore * 0.6f).coerceAtLeast(1f),
                        potProbabilityPercent = (cand.potProbabilityPercent + 4).coerceAtMost(98),
                    )
                }
                sim.cueScratched || sim.earlyEightPocketed -> {
                    cand.copy(
                        simVerified = false,
                        simCueScratched = sim.cueScratched,
                        simFinalCuePos = sim.finalCuePos,
                        nextShotLeaveScore = 0f,
                        difficultyScore = cand.difficultyScore + 85f,
                        potProbabilityPercent = (cand.potProbabilityPercent - 45).coerceAtLeast(12),
                    )
                }
                else -> {
                    cand.copy(
                        simVerified = false,
                        simCueScratched = false,
                        simFinalCuePos = sim.finalCuePos,
                        nextShotLeaveScore = 0f,
                        difficultyScore = cand.difficultyScore + 14f,
                    )
                }
            }
        }

        val reSorted = if (preferTrickShots) {
            val hasTrick = verified.any { it.shotType != ShotType.DIRECT && it.potProbabilityPercent >= 18 }
            if (hasTrick) {
                verified.sortedBy { sol ->
                    val trickBonus = when (sol.shotType) {
                        ShotType.BANK -> -28f
                        ShotType.KICK -> -26f
                        ShotType.COMBO -> -30f
                        ShotType.DIRECT -> 16f
                    }
                    sol.difficultyScore + trickBonus
                }
            } else {
                verified.sortedBy { it.difficultyScore }
            }
        } else {
            verified.sortedBy { it.difficultyScore }
        }
        return reSorted.take(maxResults)
    }

    /**
     * Auto Shot solver: evaluates every legal object ball and pocket using the exact
     * ghost-ball center (`ball - norm(pocket - ball) * ballDiameter`), rejects shots blocked
     * on cue->ghost or object->pocket (clearance `D * 0.98`) or with cut angle > 75°,
     * computes distance + cut-scaled power capped to [18..85]%, simulates each candidate
     * on a copied world state before firing, strictly rejects scratching shots, and returns
     * the highest-scoring clean shot weighted by cut angle, distance, power, and predicted
     * cue-ball resting position (next-shot leave).
     */
    fun selectBestAutoShot(
        balls: List<PoolBall>,
        targetGroup: BallGroup = BallGroup.OPEN,
        spin: SpinConfig = SpinConfig(),
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        powerCurve: PowerCalibrationCurve? = null,
    ): ShotSolution? {
        val cueBall = balls.firstOrNull { it.kind == BallKind.CUE } ?: return null
        val legalTargets = selectLegalTargetBalls(balls, targetGroup)
        if (legalTargets.isEmpty()) return null
        val pockets = geometry.pockets()
        val diameter = geometry.twoR
        val blockClearance = diameter * 0.98f
        val maxCutRad = Math.toRadians(MAX_CUT_ANGLE_DEG.toDouble()).toFloat()
        val tableScale = geometry.width.coerceAtLeast(1f)
        val nonEightRemaining = balls.any { it.kind != BallKind.CUE && it.kind != BallKind.EIGHT }

        data class ScoredCandidate(
            val baseCost: Float,
            val solution: ShotSolution,
        )

        val candidates = ArrayList<ScoredCandidate>(legalTargets.size * pockets.size)

        for (target in legalTargets) {
            // Avoid early 8-ball shots unless it's the final legal ball
            if (target.kind == BallKind.EIGHT && targetGroup != BallGroup.EIGHT_ONLY && nonEightRemaining) {
                continue
            }
            val blockers = balls.filter { it.id != cueBall.id && it.id != target.id }
            for (pocket in pockets) {
                val toPocketVec = pocket.position - target.position
                val objDist = toPocketVec.length()
                if (objDist < 0.02f) continue
                val toPocket = toPocketVec / objDist
                if (!pocket.isCorner && abs(toPocket.y) < 0.34f) continue

                // Ghost ball: object ball position minus normalized pocket direction * ball diameter
                val ghost = target.position - toPocket * diameter
                if (!isInsidePlayableBounds(ghost, geometry)) continue

                // Reject blocked cue->ghost or object->pocket lanes (D * 0.98)
                if (isSegmentBlocked(cueBall.position, ghost, blockers, blockClearance)) continue
                if (isSegmentBlocked(target.position, pocket.position, blockers, blockClearance)) continue

                val cueToGhost = ghost - cueBall.position
                val cueDist = cueToGhost.length()
                if (cueDist < 0.015f) continue
                val aim = cueToGhost / cueDist

                val cosCut = aim.dot(toPocket).coerceIn(-1f, 1f)
                val cutRad = acos(cosCut)
                if (cutRad > maxCutRad) continue
                val cutDeg = Math.toDegrees(cutRad.toDouble()).toFloat()

                // Power scales with total distance and thin-cut energy transfer loss, capped to [0.18..0.85]
                val effectiveDist = cueDist + objDist / cos(cutRad).coerceAtLeast(0.25f)
                val rawPower01 = (effectiveDist / (tableScale * 1.45f)).coerceIn(
                    AUTO_SHOT_MIN_POWER / 100f,
                    AUTO_SHOT_MAX_POWER / 100f,
                )
                val rawPowerPct = (rawPower01 * 100f).roundToInt().coerceIn(AUTO_SHOT_MIN_POWER, AUTO_SHOT_MAX_POWER)
                val powerPct = powerCurve?.adjustPowerPercent(rawPowerPct, cueDist + objDist) ?: rawPowerPct

                val thrownObjDir = applyCutAndEnglishThrow(toPocket, aim, cutDeg, spin)
                val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
                    ghostPos = ghost,
                    cueDir = aim,
                    objDir = thrownObjDir,
                    cutAngleDeg = cutDeg,
                    spin = spin,
                    geom = geometry,
                )
                val extendedCue = computeExtendedCueLine(cueBall.position, aim, geometry)
                val extendedObjWall = rayIntersectTableWalls(target.position, thrownObjDir, geometry)

                // Lower baseCost is better: prefer straight, short, soft shots
                val baseCost = cutRad * 2.0f + (cueDist + objDist) / (tableScale * 0.90f) + rawPower01
                val difficulty = computeDifficulty(
                    cutAngleDeg = cutDeg,
                    cueDist = cueDist,
                    objDist = objDist,
                    railCount = 0,
                    isCombo = false,
                    isCornerPocket = pocket.isCorner,
                    extraPenalty = 0f,
                )

                val solution = ShotSolution(
                    id = "auto_${target.id}_${pocket.id}",
                    targetBall = target,
                    pocket = pocket,
                    shotType = ShotType.DIRECT,
                    ghostBall = ghost,
                    bankBouncePoint = null,
                    cuePath = listOf(cueBall.position, ghost),
                    objectPath = listOf(target.position, pocket.position),
                    cueDeflectionPath = shortDeflection,
                    extendedCueLine = extendedCue,
                    extendedObjectLine = listOf(target.position, extendedObjWall.point),
                    extendedDeflectionLine = fullDeflection,
                    cutAngleDegrees = cutDeg,
                    aimHitFraction = describeHitFraction(cutDeg),
                    difficultyScore = difficulty,
                    potProbabilityPercent = difficultyToProbability(difficulty),
                    recommendedPowerPercent = powerPct,
                    recommendedAngleRad = atan2(aim.y, aim.x),
                )
                candidates.add(ScoredCandidate(baseCost, solution))
            }
        }

        if (candidates.isEmpty()) return null

        val ordered = candidates.sortedBy { it.baseCost }.take(14)
        var bestClean: Pair<Float, ShotSolution>? = null

        for ((baseCost, sol) in ordered) {
            val sim = PoolPhysicsSimulator.simulateWithPowerTuning(
                balls = balls,
                aimAngleRad = sol.recommendedAngleRad,
                basePowerPercent = sol.recommendedPowerPercent,
                spin = spin,
                geometry = geometry,
                targetBallId = sol.targetBall.id,
                expectedPocketId = sol.pocket.id,
                allowEarlyEight = (targetGroup == BallGroup.EIGHT_ONLY),
                pocketTargetBallId = sol.targetBall.id,
                maxPowerPercent = AUTO_SHOT_MAX_POWER,
            )
            // Strictly reject candidates that scratch, pocket the 8 early, or hit the wrong ball first
            if (sim.cueScratched || sim.earlyEightPocketed || sim.wrongBallFirst) continue

            val leaveScore = computeNextShotLeaveScore(
                remainingBalls = sim.remainingBalls,
                cuePos = sim.finalCuePos,
                targetGroup = targetGroup,
                geometry = geometry,
            )
            val simBonus = if (sim.pocketedInExpected) -0.85f else 0.75f
            val finalCost = baseCost + simBonus - (leaveScore / 28f)
            val cappedPower = sim.usedPowerPercent.coerceIn(AUTO_SHOT_MIN_POWER, AUTO_SHOT_MAX_POWER)

            val scored = sol.copy(
                recommendedPowerPercent = cappedPower,
                simVerified = sim.pocketedInExpected,
                simCueScratched = false,
                simFinalCuePos = sim.finalCuePos,
                nextShotLeaveScore = leaveScore,
                potProbabilityPercent = if (sim.pocketedInExpected) {
                    (sol.potProbabilityPercent + 5).coerceAtMost(98)
                } else {
                    sol.potProbabilityPercent
                },
            )
            if (bestClean == null || finalCost < bestClean.first) {
                bestClean = finalCost to scored
            }
        }

        return bestClean?.second
    }

    /**
     * Non-recursive next-shot leave evaluation (Step 6): scores how strong a direct shot the cue
     * ball has from [cuePos] against the remaining legal object balls after the current pot.
     */
    private fun computeNextShotLeaveScore(
        remainingBalls: List<PoolBall>,
        cuePos: Vec2,
        targetGroup: BallGroup,
        geometry: TableGeometry,
    ): Float {
        val cue = remainingBalls.firstOrNull { it.kind == BallKind.CUE }?.copy(position = cuePos) ?: return 0f
        val legalNext = selectLegalTargetBalls(remainingBalls, targetGroup)
        if (legalNext.isEmpty()) return 14f // Run-out shot!
        val pockets = geometry.pockets()
        var bestDiff = Float.MAX_VALUE
        for (ball in legalNext) {
            for (pocket in pockets) {
                val nextSol = evaluateDirectShot(
                    cueBall = cue,
                    target = ball,
                    pocket = pocket,
                    allBalls = remainingBalls,
                    geom = geometry,
                    spin = SpinConfig(),
                    extraPenalty = 0f,
                ) ?: continue
                if (nextSol.difficultyScore < bestDiff) {
                    bestDiff = nextSol.difficultyScore
                }
            }
        }
        if (bestDiff == Float.MAX_VALUE) return 0f
        return (20f - bestDiff * 0.28f).coerceIn(2f, 18f)
    }

    /**
     * Computes the highest-percentage Ball-in-Hand cue ball placement on the table that avoids all
     * existing balls and pockets while setting up a clean, low-cut shot for [targetGroup].
     */
    fun findBestBallInHandPlacement(
        balls: List<PoolBall>,
        targetGroup: BallGroup = BallGroup.OPEN,
        includeCushions: Boolean = true,
        includeCombos: Boolean = false,
        spin: SpinConfig = SpinConfig(),
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        kitchenOnly: Boolean = false,
    ): BallInHandPlacement? {
        val otherBalls = balls.filter { it.kind != BallKind.CUE }
        val legalTargets = selectLegalTargetBalls(balls, targetGroup)
        if (legalTargets.isEmpty()) return null

        val margin = geometry.ballRadius * 1.18f
        val maxX = if (kitchenOnly) {
            (geometry.width * 0.25f).coerceAtLeast(margin + geometry.ballRadius)
        } else {
            geometry.width - margin
        }
        val minY = margin
        val maxY = geometry.height - margin
        val minCueClearance = geometry.twoR * 1.08f
        val pocketClearance = geometry.pocketCaptureRadius * 1.12f
        val pockets = geometry.pockets()

        fun isClearCueSpot(pos: Vec2): Boolean {
            if (pos.x !in margin..maxX || pos.y !in minY..maxY) return false
            if (otherBalls.any { (it.position - pos).length() < minCueClearance }) return false
            if (pockets.any { (it.position - pos).length() < pocketClearance }) return false
            return true
        }

        val candidates = mutableListOf<Vec2>()
        fun addIfDistinct(pos: Vec2) {
            if (!isClearCueSpot(pos)) return
            if (candidates.none { (it - pos).length() < geometry.ballRadius * 0.65f }) {
                candidates.add(pos)
            }
        }

        // Priority 1: Dead-straight & gentle-angle positions behind each clear ghost ball
        val distMultipliers = floatArrayOf(2.4f, 3.6f, 5.2f, 7.5f)
        for (target in legalTargets) {
            val blockers = otherBalls.filter { it.id != target.id }
            for (pocket in pockets) {
                val toPocket = pocket.position - target.position
                val objDist = toPocket.length()
                if (objDist < 0.03f) continue
                val objDir = toPocket / objDist
                if (!pocket.isCorner && abs(objDir.y) < 0.34f) continue
                val ghost = target.position - objDir * geometry.twoR
                if (!isInsidePlayableBounds(ghost, geometry)) continue
                if (isSegmentBlocked(target.position, pocket.position, blockers, geometry.twoR * 0.94f)) continue

                for (mult in distMultipliers) {
                    val d = geometry.ballRadius * mult
                    addIfDistinct(ghost - objDir * d)
                }
                val slightPlus = rotateVec(objDir * -1f, 0.20f)
                val slightMinus = rotateVec(objDir * -1f, -0.20f)
                addIfDistinct(ghost + slightPlus * (geometry.ballRadius * 3.8f))
                addIfDistinct(ghost + slightMinus * (geometry.ballRadius * 3.8f))
            }
        }

        // Priority 2: Interior table grid fallback if all straight-in lanes are blocked
        if (candidates.size < 12) {
            val cols = 7
            val rows = 4
            for (r in 0 until rows) {
                val py = minY + (maxY - minY) * ((r + 0.5f) / rows)
                for (c in 0 until cols) {
                    val px = margin + (maxX - margin) * ((c + 0.5f) / cols)
                    addIfDistinct(Vec2(px, py))
                }
            }
        }

        if (candidates.isEmpty()) return null

        var bestPlacement: BallInHandPlacement? = null
        var bestScore = Float.MAX_VALUE
        for (spot in candidates.take(44)) {
            val syntheticCue = PoolBall(
                id = 0,
                number = 0,
                kind = BallKind.CUE,
                position = spot,
                displayColor = androidx.compose.ui.graphics.Color(0xFFF7F9F8),
                label = "Cue",
                confidence = 1.0f,
            )
            val testBalls = listOf(syntheticCue) + otherBalls
            val sols = solveOptimalShots(
                balls = testBalls,
                includeCushions = includeCushions,
                includeCombos = includeCombos,
                spin = spin,
                maxResults = 2,
                geometry = geometry,
                targetGroup = targetGroup,
                verifyWithSimulation = false,
            )
            val bestSol = sols.firstOrNull() ?: continue
            // Penalize spots whose cue deflection heads straight into a pocket
            val scratchRisk = if (bestSol.cueDeflectionPath.size >= 2) {
                val defDir = (bestSol.cueDeflectionPath[1] - bestSol.ghostBall).normalized()
                val pocketOnDeflect = findPocketAlongRay(bestSol.ghostBall, defDir, geometry)
                if (pocketOnDeflect != null && pocketOnDeflect.second < geometry.width * 0.45f) 24f else 0f
            } else 0f
            val score = bestSol.difficultyScore + scratchRisk
            if (score < bestScore) {
                bestScore = score
                bestPlacement = BallInHandPlacement(cuePosition = spot, solution = bestSol)
            }
        }
        return bestPlacement
    }

    private fun evaluateDirectShot(
        cueBall: PoolBall,
        target: PoolBall,
        pocket: Pocket,
        allBalls: List<PoolBall>,
        geom: TableGeometry,
        spin: SpinConfig,
        extraPenalty: Float,
    ): ShotSolution? {
        val toPocket = pocket.position - target.position
        val objDist = toPocket.length()
        if (objDist < 0.02f) return null
        val objDir = toPocket / objDist
        if (!pocket.isCorner && abs(objDir.y) < 0.36f) return null

        val aimObjDir = compensateObjDirForThrow(
            cuePos = cueBall.position,
            targetPos = target.position,
            desiredObjDir = objDir,
            twoR = geom.twoR,
            spin = spin,
        )
        val ghost = target.position - (aimObjDir * geom.twoR)
        if (!isInsidePlayableBounds(ghost, geom)) return null

        val cueToGhost = ghost - cueBall.position
        val cueDist = cueToGhost.length()
        if (cueDist < 0.015f) return null
        val cueDir = cueToGhost / cueDist

        val cosTheta = cueDir.dot(aimObjDir).coerceIn(-1f, 1f)
        val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
        if (cutAngleDeg > MAX_CUT_ANGLE_DEG) return null

        val blockers = allBalls.filter { it.id != cueBall.id && it.id != target.id }
        val strictClearance = geom.twoR * 0.98f
        if (isSegmentBlocked(cueBall.position, ghost, blockers, strictClearance)) return null
        if (isSegmentBlocked(target.position, pocket.position, blockers, strictClearance)) return null

        val thrownObjDir = applyCutAndEnglishThrow(aimObjDir, cueDir, cutAngleDeg, spin)
        val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
            ghostPos = ghost,
            cueDir = cueDir,
            objDir = thrownObjDir,
            cutAngleDeg = cutAngleDeg,
            spin = spin,
            geom = geom,
        )
        val extendedCue = computeExtendedCueLine(cueBall.position, cueDir, geom)
        val extendedObjWall = rayIntersectTableWalls(target.position, thrownObjDir, geom)
        val extendedObj = listOf(target.position, extendedObjWall.point)

        val kissPenalty = computeKissClearancePenalty(cueBall.position, ghost, blockers, geom) +
            computeKissClearancePenalty(target.position, pocket.position, blockers, geom)
        val scratchPenalty = computeCueScratchPenalty(ghost, shortDeflection, geom, cutAngleDeg, spin)
        val jawPenalty = if (!pocket.isCorner) {
            val steepPenalty = (cutAngleDeg - 24f).coerceAtLeast(0f) * 0.48f
            val anglePenalty = if (abs(objDir.y) < 0.56f) ((0.56f - abs(objDir.y)) / 0.20f) * 14f else 0f
            steepPenalty + anglePenalty
        } else 0f

        val difficulty = computeDifficulty(
            cutAngleDeg = cutAngleDeg,
            cueDist = cueDist,
            objDist = objDist,
            railCount = 0,
            isCombo = false,
            isCornerPocket = pocket.isCorner,
            extraPenalty = extraPenalty + kissPenalty + scratchPenalty + jawPenalty,
        )
        val probability = difficultyToProbability(difficulty)
        val power = estimateRequiredPowerPercent(
            totalDistance = cueDist + objDist,
            cutAngleDeg = cutAngleDeg,
            railBounces = 0,
            isCombo = false,
            spin = spin,
            tableWidth = geom.width,
        ).coerceIn(AUTO_SHOT_MIN_POWER, AUTO_SHOT_MAX_POWER)

        return ShotSolution(
            id = "direct_${target.id}_${pocket.id}",
            targetBall = target,
            pocket = pocket,
            shotType = ShotType.DIRECT,
            ghostBall = ghost,
            bankBouncePoint = null,
            cuePath = listOf(cueBall.position, ghost),
            objectPath = listOf(target.position, pocket.position),
            cueDeflectionPath = shortDeflection,
            extendedCueLine = extendedCue,
            extendedObjectLine = extendedObj,
            extendedDeflectionLine = fullDeflection,
            cutAngleDegrees = cutAngleDeg,
            aimHitFraction = describeHitFraction(cutAngleDeg),
            difficultyScore = difficulty,
            potProbabilityPercent = probability,
            recommendedPowerPercent = power,
            recommendedAngleRad = atan2(cueDir.y, cueDir.x),
        )
    }

    private fun evaluateOneRailBankShots(
        cueBall: PoolBall,
        target: PoolBall,
        pocket: Pocket,
        allBalls: List<PoolBall>,
        geom: TableGeometry,
        spin: SpinConfig,
        extraPenalty: Float,
    ): List<ShotSolution> {
        val solutions = mutableListOf<ShotSolution>()
        val minX = geom.ballRadius
        val maxX = geom.width - geom.ballRadius
        val minY = geom.ballRadius
        val maxY = geom.height - geom.ballRadius
        val midX = geom.width * 0.5f

        val mirroredPockets = listOf(
            Vec2(pocket.position.x, 2f * minY - pocket.position.y) to "top",
            Vec2(pocket.position.x, 2f * maxY - pocket.position.y) to "bottom",
            Vec2(2f * minX - pocket.position.x, pocket.position.y) to "left",
            Vec2(2f * maxX - pocket.position.x, pocket.position.y) to "right",
        )

        val blockers = allBalls.filter { it.id != cueBall.id && it.id != target.id }

        for ((mirrored, rail) in mirroredPockets) {
            val bouncePoint = intersectRailSegment(target.position, mirrored, rail, minX, maxX, minY, maxY, midX)
                ?: continue

            val firstSeg = bouncePoint - target.position
            val firstDist = firstSeg.length()
            val secondSeg = pocket.position - bouncePoint
            val secondDist = secondSeg.length()
            if (firstDist < 0.06f || secondDist < 0.06f) continue

            val objDir = firstSeg / firstDist
            val aimObjDir = compensateObjDirForThrow(
                cuePos = cueBall.position,
                targetPos = target.position,
                desiredObjDir = objDir,
                twoR = geom.twoR,
                spin = spin,
            )
            val ghost = target.position - (aimObjDir * geom.twoR)
            if (!isInsidePlayableBounds(ghost, geom)) continue

            val cueToGhost = ghost - cueBall.position
            val cueDist = cueToGhost.length()
            if (cueDist < 0.02f) continue
            val cueDir = cueToGhost / cueDist

            val cosTheta = cueDir.dot(aimObjDir).coerceIn(-1f, 1f)
            val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
            if (cutAngleDeg > 58f) continue

            val strictClearance = geom.twoR * 1.01f
            if (isSegmentBlocked(cueBall.position, ghost, blockers, strictClearance)) continue
            if (isSegmentBlocked(target.position, bouncePoint, blockers, strictClearance)) continue
            if (isSegmentBlocked(bouncePoint, pocket.position, blockers, strictClearance)) continue

            val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
                ghostPos = ghost,
                cueDir = cueDir,
                objDir = objDir,
                cutAngleDeg = cutAngleDeg,
                spin = spin,
                geom = geom,
            )
            val extendedCue = computeExtendedCueLine(cueBall.position, cueDir, geom)
            val bankSegDir = secondSeg.normalized()
            val pastPocketWall = rayIntersectTableWalls(bouncePoint, bankSegDir, geom)
            val extendedObj = listOf(target.position, bouncePoint, pastPocketWall.point)
            val scratchPenalty = computeCueScratchPenalty(ghost, shortDeflection, geom, cutAngleDeg, spin)

            val difficulty = computeDifficulty(
                cutAngleDeg = cutAngleDeg,
                cueDist = cueDist,
                objDist = firstDist + secondDist,
                railCount = 1,
                isCombo = false,
                isCornerPocket = pocket.isCorner,
                extraPenalty = extraPenalty + scratchPenalty,
            )
            val power = estimateRequiredPowerPercent(
                totalDistance = cueDist + firstDist + secondDist,
                cutAngleDeg = cutAngleDeg,
                railBounces = 1,
                isCombo = false,
                spin = spin,
                tableWidth = geom.width,
            )

            solutions.add(
                ShotSolution(
                    id = "bank1_${target.id}_${pocket.id}_$rail",
                    targetBall = target,
                    pocket = pocket,
                    shotType = ShotType.BANK,
                    ghostBall = ghost,
                    bankBouncePoint = bouncePoint,
                    cuePath = listOf(cueBall.position, ghost),
                    objectPath = listOf(target.position, bouncePoint, pocket.position),
                    cueDeflectionPath = shortDeflection,
                    extendedCueLine = extendedCue,
                    extendedObjectLine = extendedObj,
                    extendedDeflectionLine = fullDeflection,
                    cutAngleDegrees = cutAngleDeg,
                    aimHitFraction = describeHitFraction(cutAngleDeg),
                    difficultyScore = difficulty,
                    potProbabilityPercent = difficultyToProbability(difficulty),
                    recommendedPowerPercent = power,
                    recommendedAngleRad = atan2(cueDir.y, cueDir.x),
                ),
            )
        }
        return solutions
    }

    /**
     * Evaluates 1-rail KICK trick shots where the cue ball banks off a cushion rail first
     * and strikes the target ball's ghost ball to pocket it into [pocket].
     */
    private fun evaluateOneRailKickShots(
        cueBall: PoolBall,
        target: PoolBall,
        pocket: Pocket,
        allBalls: List<PoolBall>,
        geom: TableGeometry,
        spin: SpinConfig,
        extraPenalty: Float,
    ): List<ShotSolution> {
        val solutions = mutableListOf<ShotSolution>()
        val toPocket = pocket.position - target.position
        val objDist = toPocket.length()
        if (objDist < 0.03f) return solutions
        val objDir = toPocket / objDist
        if (!pocket.isCorner && abs(objDir.y) < 0.40f) return solutions

        val ghost = target.position - objDir * geom.twoR
        if (!isInsidePlayableBounds(ghost, geom)) return solutions

        val minX = geom.ballRadius
        val maxX = geom.width - geom.ballRadius
        val minY = geom.ballRadius
        val maxY = geom.height - geom.ballRadius
        val midX = geom.width * 0.5f

        val mirroredGhosts = listOf(
            Vec2(ghost.x, 2f * minY - ghost.y) to "top",
            Vec2(ghost.x, 2f * maxY - ghost.y) to "bottom",
            Vec2(2f * minX - ghost.x, ghost.y) to "left",
            Vec2(2f * maxX - ghost.x, ghost.y) to "right",
        )

        val blockers = allBalls.filter { it.id != cueBall.id && it.id != target.id }
        val strictClearance = geom.twoR * 1.01f

        for ((mirroredGhost, rail) in mirroredGhosts) {
            val bouncePoint = intersectRailSegment(cueBall.position, mirroredGhost, rail, minX, maxX, minY, maxY, midX)
                ?: continue

            val leg1 = bouncePoint - cueBall.position
            val leg1Dist = leg1.length()
            val leg2 = ghost - bouncePoint
            val leg2Dist = leg2.length()
            if (leg1Dist < 0.05f || leg2Dist < 0.05f) continue

            val aimDir = leg1 / leg1Dist
            val incomingCueDir = leg2 / leg2Dist

            val cosTheta = incomingCueDir.dot(objDir).coerceIn(-1f, 1f)
            val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
            if (cutAngleDeg > 50f) continue

            if (isSegmentBlocked(cueBall.position, bouncePoint, blockers, strictClearance)) continue
            if (isSegmentBlocked(bouncePoint, ghost, blockers, strictClearance)) continue
            if (isSegmentBlocked(target.position, pocket.position, blockers, strictClearance)) continue

            val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
                ghostPos = ghost,
                cueDir = incomingCueDir,
                objDir = objDir,
                cutAngleDeg = cutAngleDeg,
                spin = spin,
                geom = geom,
            )
            val scratchPenalty = computeCueScratchPenalty(ghost, shortDeflection, geom, cutAngleDeg, spin)
            val extendedCue = listOf(cueBall.position, bouncePoint, ghost)
            val extendedObjWall = rayIntersectTableWalls(target.position, objDir, geom)
            val difficulty = computeDifficulty(
                cutAngleDeg = cutAngleDeg,
                cueDist = leg1Dist + leg2Dist,
                objDist = objDist,
                railCount = 1,
                isCombo = false,
                isCornerPocket = pocket.isCorner,
                extraPenalty = extraPenalty + scratchPenalty + 2f,
            )
            val power = estimateRequiredPowerPercent(
                totalDistance = leg1Dist + leg2Dist + objDist,
                cutAngleDeg = cutAngleDeg,
                railBounces = 1,
                isCombo = false,
                spin = spin,
                tableWidth = geom.width,
            )

            solutions.add(
                ShotSolution(
                    id = "kick1_${target.id}_${pocket.id}_$rail",
                    targetBall = target,
                    pocket = pocket,
                    shotType = ShotType.KICK,
                    ghostBall = ghost,
                    bankBouncePoint = bouncePoint,
                    cuePath = listOf(cueBall.position, bouncePoint, ghost),
                    objectPath = listOf(target.position, pocket.position),
                    cueDeflectionPath = shortDeflection,
                    extendedCueLine = extendedCue,
                    extendedObjectLine = listOf(target.position, extendedObjWall.point),
                    extendedDeflectionLine = fullDeflection,
                    cutAngleDegrees = cutAngleDeg,
                    aimHitFraction = describeHitFraction(cutAngleDeg),
                    difficultyScore = difficulty,
                    potProbabilityPercent = difficultyToProbability(difficulty),
                    recommendedPowerPercent = power,
                    recommendedAngleRad = atan2(aimDir.y, aimDir.x),
                ),
            )
        }
        return solutions
    }

    private fun evaluateTwoRailBankShots(
        cueBall: PoolBall,
        target: PoolBall,
        pocket: Pocket,
        allBalls: List<PoolBall>,
        geom: TableGeometry,
        spin: SpinConfig,
        extraPenalty: Float,
    ): List<ShotSolution> {
        val solutions = mutableListOf<ShotSolution>()
        val minX = geom.ballRadius
        val maxX = geom.width - geom.ballRadius
        val minY = geom.ballRadius
        val maxY = geom.height - geom.ballRadius
        val midX = geom.width * 0.5f

        val pairs = listOf(
            "top" to "bottom",
            "bottom" to "top",
            "top" to "right",
            "top" to "left",
            "bottom" to "right",
            "bottom" to "left",
        )
        val blockers = allBalls.filter { it.id != cueBall.id && it.id != target.id }

        fun mirrorAcross(p: Vec2, rail: String): Vec2 = when (rail) {
            "top" -> Vec2(p.x, 2f * minY - p.y)
            "bottom" -> Vec2(p.x, 2f * maxY - p.y)
            "left" -> Vec2(2f * minX - p.x, p.y)
            else -> Vec2(2f * maxX - p.x, p.y)
        }

        for ((rail1, rail2) in pairs) {
            val m1 = mirrorAcross(pocket.position, rail2)
            val m2 = mirrorAcross(m1, rail1)
            val b1 = intersectRailSegment(target.position, m2, rail1, minX, maxX, minY, maxY, midX) ?: continue
            val b2 = intersectRailSegment(b1, m1, rail2, minX, maxX, minY, maxY, midX) ?: continue

            val d1 = (b1 - target.position).length()
            val d2 = (b2 - b1).length()
            val d3 = (pocket.position - b2).length()
            if (d1 < 0.06f || d2 < 0.06f || d3 < 0.06f) continue

            val objDir = (b1 - target.position) / d1
            val aimObjDir = compensateObjDirForThrow(
                cuePos = cueBall.position,
                targetPos = target.position,
                desiredObjDir = objDir,
                twoR = geom.twoR,
                spin = spin,
            )
            val ghost = target.position - (aimObjDir * geom.twoR)
            if (!isInsidePlayableBounds(ghost, geom)) continue

            val cueToGhost = ghost - cueBall.position
            val cueDist = cueToGhost.length()
            if (cueDist < 0.02f) continue
            val cueDir = cueToGhost / cueDist

            val cosTheta = cueDir.dot(aimObjDir).coerceIn(-1f, 1f)
            val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
            if (cutAngleDeg > 42f) continue

            val strictClearance = geom.twoR * 1.01f
            if (isSegmentBlocked(cueBall.position, ghost, blockers, strictClearance)) continue
            if (isSegmentBlocked(target.position, b1, blockers, strictClearance)) continue
            if (isSegmentBlocked(b1, b2, blockers, strictClearance)) continue
            if (isSegmentBlocked(b2, pocket.position, blockers, strictClearance)) continue

            val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
                ghostPos = ghost,
                cueDir = cueDir,
                objDir = objDir,
                cutAngleDeg = cutAngleDeg,
                spin = spin,
                geom = geom,
            )
            val extendedCue = computeExtendedCueLine(cueBall.position, cueDir, geom)
            val scratchPenalty = computeCueScratchPenalty(ghost, shortDeflection, geom, cutAngleDeg, spin)
            val difficulty = computeDifficulty(
                cutAngleDeg = cutAngleDeg,
                cueDist = cueDist,
                objDist = d1 + d2 + d3,
                railCount = 2,
                isCombo = false,
                isCornerPocket = pocket.isCorner,
                extraPenalty = extraPenalty + scratchPenalty,
            )
            val power = estimateRequiredPowerPercent(
                totalDistance = cueDist + d1 + d2 + d3,
                cutAngleDeg = cutAngleDeg,
                railBounces = 2,
                isCombo = false,
                spin = spin,
                tableWidth = geom.width,
            )

            solutions.add(
                ShotSolution(
                    id = "bank2_${target.id}_${pocket.id}_${rail1}_$rail2",
                    targetBall = target,
                    pocket = pocket,
                    shotType = ShotType.BANK,
                    ghostBall = ghost,
                    bankBouncePoint = b1,
                    cuePath = listOf(cueBall.position, ghost),
                    objectPath = listOf(target.position, b1, b2, pocket.position),
                    cueDeflectionPath = shortDeflection,
                    extendedCueLine = extendedCue,
                    extendedObjectLine = listOf(target.position, b1, b2, pocket.position),
                    extendedDeflectionLine = fullDeflection,
                    cutAngleDegrees = cutAngleDeg,
                    aimHitFraction = describeHitFraction(cutAngleDeg),
                    difficultyScore = difficulty,
                    potProbabilityPercent = difficultyToProbability(difficulty),
                    recommendedPowerPercent = power,
                    recommendedAngleRad = atan2(cueDir.y, cueDir.x),
                ),
            )
        }
        return solutions
    }

    private fun evaluateComboShots(
        cueBall: PoolBall,
        firstBall: PoolBall,
        pocket: Pocket,
        allBalls: List<PoolBall>,
        geom: TableGeometry,
        spin: SpinConfig,
        extraPenalty: Float,
        targetGroup: BallGroup = BallGroup.OPEN,
    ): List<ShotSolution> {
        val solutions = mutableListOf<ShotSolution>()
        if (firstBall.kind == BallKind.EIGHT) return solutions
        val secondCandidates = allBalls.filter { cand ->
            cand.kind != BallKind.CUE &&
                cand.id != firstBall.id &&
                when (targetGroup) {
                    BallGroup.SOLIDS -> cand.kind == BallKind.SOLID
                    BallGroup.STRIPES -> cand.kind == BallKind.STRIPE
                    BallGroup.EIGHT_ONLY -> false
                    BallGroup.OPEN -> cand.kind != BallKind.EIGHT
                }
        }
        for (second in secondCandidates) {
            val secondToPocket = pocket.position - second.position
            val secondDist = secondToPocket.length()
            if (secondDist < 0.03f) continue
            val secondDir = secondToPocket / secondDist
            if (!pocket.isCorner && abs(secondDir.y) < 0.34f) continue

            val secondGhost = second.position - (secondDir * geom.twoR)
            if (!isInsidePlayableBounds(secondGhost, geom)) continue

            val firstToSecondGhost = secondGhost - firstBall.position
            val firstDist = firstToSecondGhost.length()
            if (firstDist < 0.015f) continue
            val firstDir = firstToSecondGhost / firstDist

            val comboCutCos = firstDir.dot(secondDir).coerceIn(-1f, 1f)
            val comboCutDeg = Math.toDegrees(acos(comboCutCos.toDouble())).toFloat()
            if (comboCutDeg > 52f) continue

            val aimFirstDir = compensateObjDirForThrow(
                cuePos = cueBall.position,
                targetPos = firstBall.position,
                desiredObjDir = firstDir,
                twoR = geom.twoR,
                spin = spin,
            )
            val firstGhost = firstBall.position - (aimFirstDir * geom.twoR)
            if (!isInsidePlayableBounds(firstGhost, geom)) continue

            val cueToFirstGhost = firstGhost - cueBall.position
            val cueDist = cueToFirstGhost.length()
            if (cueDist < 0.015f) continue
            val cueDir = cueToFirstGhost / cueDist

            val cueCutCos = cueDir.dot(aimFirstDir).coerceIn(-1f, 1f)
            val cueCutDeg = Math.toDegrees(acos(cueCutCos.toDouble())).toFloat()
            if (cueCutDeg > 56f) continue

            val blockers = allBalls.filter { it.id != cueBall.id && it.id != firstBall.id && it.id != second.id }
            val strictClearance = geom.twoR * 1.01f
            if (isSegmentBlocked(cueBall.position, firstGhost, blockers, strictClearance)) continue
            if (isSegmentBlocked(firstBall.position, secondGhost, blockers, strictClearance)) continue
            if (isSegmentBlocked(second.position, pocket.position, blockers, strictClearance)) continue

            val (shortDeflection, fullDeflection) = computeCueDeflectionLines(
                ghostPos = firstGhost,
                cueDir = cueDir,
                objDir = firstDir,
                cutAngleDeg = cueCutDeg,
                spin = spin,
                geom = geom,
            )
            val extendedCue = computeExtendedCueLine(cueBall.position, cueDir, geom)
            val scratchPenalty = computeCueScratchPenalty(firstGhost, shortDeflection, geom, cueCutDeg, spin)
            val difficulty = computeDifficulty(
                cutAngleDeg = cueCutDeg + comboCutDeg * 0.7f,
                cueDist = cueDist,
                objDist = firstDist + secondDist,
                railCount = 0,
                isCombo = true,
                isCornerPocket = pocket.isCorner,
                extraPenalty = extraPenalty + scratchPenalty,
            )
            val power = estimateRequiredPowerPercent(
                totalDistance = cueDist + firstDist + secondDist,
                cutAngleDeg = maxOf(cueCutDeg, comboCutDeg),
                railBounces = 0,
                isCombo = true,
                spin = spin,
                tableWidth = geom.width,
            )

            solutions.add(
                ShotSolution(
                    id = "combo_${firstBall.id}_${second.id}_${pocket.id}",
                    targetBall = firstBall,
                    secondObjectBall = second,
                    pocket = pocket,
                    shotType = ShotType.COMBO,
                    ghostBall = firstGhost,
                    cuePath = listOf(cueBall.position, firstGhost),
                    objectPath = listOf(firstBall.position, secondGhost),
                    comboObjectPath = listOf(second.position, pocket.position),
                    cueDeflectionPath = shortDeflection,
                    extendedCueLine = extendedCue,
                    extendedObjectLine = listOf(second.position, pocket.position),
                    extendedDeflectionLine = fullDeflection,
                    cutAngleDegrees = cueCutDeg,
                    aimHitFraction = describeHitFraction(cueCutDeg),
                    difficultyScore = difficulty,
                    potProbabilityPercent = difficultyToProbability(difficulty),
                    recommendedPowerPercent = power,
                    recommendedAngleRad = atan2(cueDir.y, cueDir.x),
                ),
            )
        }
        return solutions
    }

    /**
     * Traces the cue ray at [aimAngleRad] in conformal [geometry], factoring [spin] on cushion
     * bounces & deflection, resolving multi-rail reflections, object impact, combo caroms, pocket
     * capture, and estimated required shot power (%).
     */
    fun traceCushionShotRay(
        balls: List<PoolBall>,
        cuePos: Vec2,
        aimAngleRad: Float,
        includeCushions: Boolean = true,
        includeCombos: Boolean = true,
        spin: SpinConfig = SpinConfig(),
        maxBounces: Int = 2,
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        preExistingLineSpanUnit: Float = 0f,
    ): CushionRayTrace {
        val initialDir = Vec2(cos(aimAngleRad), sin(aimAngleRad)).normalized()
        val backWall = rayIntersectTableWalls(cuePos, initialDir * -1f, geometry)
        val backExtension = listOf(cuePos, backWall.point)

        val cueId = balls.firstOrNull { it.kind == BallKind.CUE }?.id
        val others = balls.filter { it.id != cueId && (it.position - cuePos).length() > geometry.ballRadius * 0.5f }

        val rayPoints = mutableListOf(cuePos)
        val bouncePoints = mutableListOf<Vec2>()
        var origin = cuePos
        var dir = initialDir
        var actualHit: BallRayHit? = null
        var hitIncomingDir = initialDir
        var totalCueTravel = 0f

        val totalLegs = if (includeCushions) (maxBounces.coerceIn(0, 3) + 1) else 1
        for (leg in 0 until totalLegs) {
            val ballHit = findEarliestBallHit(origin, dir, others, geometry.twoR)
            val wallHit = rayIntersectTableWalls(origin, dir, geometry)

            if (ballHit != null && ballHit.distance <= wallHit.distance) {
                rayPoints.add(ballHit.ghostCenter)
                totalCueTravel += ballHit.distance
                actualHit = ballHit
                hitIncomingDir = dir
                break
            } else {
                rayPoints.add(wallHit.point)
                totalCueTravel += wallHit.distance
                if (leg < totalLegs - 1) {
                    bouncePoints.add(wallHit.point)
                    origin = wallHit.point + wallHit.normal * 0.002f
                    dir = reflectDirectionWithSpin(dir, wallHit.normal, spin)
                }
            }
        }

        if (actualHit == null) {
            val freePower = estimateRequiredPowerPercent(
                totalDistance = totalCueTravel,
                cutAngleDeg = 0f,
                railBounces = bouncePoints.size,
                isCombo = false,
                spin = spin,
                tableWidth = geometry.width,
            )
            return CushionRayTrace(
                rayPoints = rayPoints,
                bouncePoints = bouncePoints,
                backExtensionLine = backExtension,
                preExistingLineSpanUnit = preExistingLineSpanUnit,
                recommendedPowerPercent = freePower,
            )
        }

        val hitBall = actualHit.ball
        val ghostCenter = actualHit.ghostCenter
        val geometricObjDir = (hitBall.position - ghostCenter).normalized()
        val cosTheta = hitIncomingDir.dot(geometricObjDir).coerceIn(-1f, 1f)
        val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
        val objDir = applyCutAndEnglishThrow(geometricObjDir, hitIncomingDir, cutAngleDeg, spin)

        val objPath = mutableListOf(hitBall.position)
        val extendedObj = mutableListOf(hitBall.position)
        var capturedPocket: Pocket? = null
        var comboHitBall: PoolBall? = null
        val comboObjPath = mutableListOf<Vec2>()
        var objTravel = 0f

        val secondCandidates = if (includeCombos) others.filter { it.id != hitBall.id } else emptyList()
        val comboHit = findEarliestBallHit(hitBall.position, objDir, secondCandidates, geometry.twoR)
        val pocketHit = findPocketAlongRay(hitBall.position, objDir, geometry)
        val objWallHit = rayIntersectTableWalls(hitBall.position, objDir, geometry)

        if (comboHit != null &&
            (pocketHit == null || comboHit.distance < pocketHit.second) &&
            comboHit.distance <= objWallHit.distance
        ) {
            objPath.add(comboHit.ghostCenter)
            extendedObj.add(comboHit.ghostCenter)
            objTravel += comboHit.distance
            comboHitBall = comboHit.ball
            val secondDir = (comboHit.ball.position - comboHit.ghostCenter).normalized()
            comboObjPath.add(comboHit.ball.position)
            val secondPocket = findPocketAlongRay(comboHit.ball.position, secondDir, geometry)
            val secondWall = rayIntersectTableWalls(comboHit.ball.position, secondDir, geometry)
            if (secondPocket != null && secondPocket.second <= secondWall.distance + 0.045f) {
                comboObjPath.add(secondPocket.first.position)
                capturedPocket = secondPocket.first
                objTravel += secondPocket.second
            } else {
                comboObjPath.add(secondWall.point)
                objTravel += secondWall.distance
            }
        } else if (pocketHit != null && pocketHit.second <= objWallHit.distance + 0.045f) {
            objPath.add(pocketHit.first.position)
            extendedObj.add(objWallHit.point)
            capturedPocket = pocketHit.first
            objTravel += pocketHit.second
        } else {
            objPath.add(objWallHit.point)
            extendedObj.add(objWallHit.point)
            objTravel += objWallHit.distance
            if (includeCushions) {
                var currOrigin = objWallHit.point
                var currNormal = objWallHit.normal
                var currDir = objDir
                for (bounce in 0 until 2) {
                    val reboundDir = reflectDirectionWithSpin(currDir, currNormal, SpinConfig())
                    val reboundPocket = findPocketAlongRay(currOrigin, reboundDir, geometry)
                    val nextObjWall = rayIntersectTableWalls(currOrigin + currNormal * 0.002f, reboundDir, geometry)
                    if (reboundPocket != null && reboundPocket.second <= nextObjWall.distance + 0.045f) {
                        objPath.add(reboundPocket.first.position)
                        extendedObj.add(nextObjWall.point)
                        capturedPocket = reboundPocket.first
                        objTravel += reboundPocket.second
                        break
                    } else {
                        objPath.add(nextObjWall.point)
                        extendedObj.add(nextObjWall.point)
                        objTravel += nextObjWall.distance
                        currOrigin = nextObjWall.point
                        currNormal = nextObjWall.normal
                        currDir = reboundDir
                    }
                }
            }
        }

        val (_, fullDeflection) = computeCueDeflectionLines(
            ghostPos = ghostCenter,
            cueDir = hitIncomingDir,
            objDir = objDir,
            cutAngleDeg = cutAngleDeg,
            spin = spin,
            geom = geometry,
        )

        val powerPct = estimateRequiredPowerPercent(
            totalDistance = totalCueTravel + objTravel,
            cutAngleDeg = cutAngleDeg,
            railBounces = bouncePoints.size,
            isCombo = comboHitBall != null,
            spin = spin,
            tableWidth = geometry.width,
        )

        return CushionRayTrace(
            rayPoints = rayPoints,
            bouncePoints = bouncePoints,
            backExtensionLine = backExtension,
            preExistingLineSpanUnit = preExistingLineSpanUnit,
            hitBall = hitBall,
            ghostImpactCenter = ghostCenter,
            objectPath = objPath,
            comboHitBall = comboHitBall,
            comboObjectPath = comboObjPath,
            extendedObjectLine = extendedObj,
            extendedCueDeflection = fullDeflection,
            cutAngleDegrees = cutAngleDeg,
            targetPocket = capturedPocket,
            recommendedPowerPercent = powerPct,
        )
    }

    private fun intersectRailSegment(
        start: Vec2,
        target: Vec2,
        rail: String,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        midX: Float,
    ): Vec2? {
        return when (rail) {
            "top" -> {
                val denom = target.y - start.y
                if (abs(denom) < 1e-4f) return null
                val t = (minY - start.y) / denom
                if (t <= 0.05f || t >= 0.95f) return null
                val bx = start.x + t * (target.x - start.x)
                if (bx < minX + 0.08f || bx > maxX - 0.08f || abs(bx - midX) < 0.09f) return null
                Vec2(bx, minY)
            }
            "bottom" -> {
                val denom = target.y - start.y
                if (abs(denom) < 1e-4f) return null
                val t = (maxY - start.y) / denom
                if (t <= 0.05f || t >= 0.95f) return null
                val bx = start.x + t * (target.x - start.x)
                if (bx < minX + 0.08f || bx > maxX - 0.08f || abs(bx - midX) < 0.09f) return null
                Vec2(bx, maxY)
            }
            "left" -> {
                val denom = target.x - start.x
                if (abs(denom) < 1e-4f) return null
                val t = (minX - start.x) / denom
                if (t <= 0.05f || t >= 0.95f) return null
                val by = start.y + t * (target.y - start.y)
                if (by < minY + 0.08f || by > maxY - 0.08f) return null
                Vec2(minX, by)
            }
            else -> {
                val denom = target.x - start.x
                if (abs(denom) < 1e-4f) return null
                val t = (maxX - start.x) / denom
                if (t <= 0.05f || t >= 0.95f) return null
                val by = start.y + t * (target.y - start.y)
                if (by < minY + 0.08f || by > maxY - 0.08f) return null
                Vec2(maxX, by)
            }
        }
    }

    private fun computeExtendedCueLine(cuePos: Vec2, cueDir: Vec2, geom: TableGeometry): List<Vec2> {
        val backWall = rayIntersectTableWalls(cuePos, cueDir * -1f, geom)
        val forwardWall = rayIntersectTableWalls(cuePos, cueDir, geom)
        return listOf(backWall.point, forwardWall.point)
    }

    private fun computeCueDeflectionLines(
        ghostPos: Vec2,
        cueDir: Vec2,
        objDir: Vec2,
        cutAngleDeg: Float,
        spin: SpinConfig,
        geom: TableGeometry,
    ): Pair<List<Vec2>, List<Vec2>> {
        val perpA = Vec2(-objDir.y, objDir.x)
        val perpB = Vec2(objDir.y, -objDir.x)
        val tangent = if (perpA.dot(cueDir) >= perpB.dot(cueDir)) perpA else perpB
        val naturalDir = if (cutAngleDeg < 4f) cueDir else tangent
        // Top/bottom spin bends cue path forward toward cueDir (follow) or backward against cueDir (draw)
        val spinBias = if (abs(spin.verticalSpin) > 0.05f) {
            (naturalDir + cueDir * (spin.verticalSpin * 0.65f)).normalized()
        } else {
            naturalDir
        }
        val wall = rayIntersectTableWalls(ghostPos, spinBias, geom)
        val shortLen = min(wall.distance, 0.38f)
        return listOf(ghostPos, ghostPos + spinBias * shortLen) to listOf(ghostPos, wall.point)
    }

    private fun computeThrowAngleRad(
        cutAngleDeg: Float,
        crossZ: Float,
        spin: SpinConfig,
    ): Float {
        if (spin.isNeutral && cutAngleDeg < 6f) return 0f
        val cutThrowSign = if (crossZ >= 0f) 1f else -1f
        val cutThrowDeg = ((cutAngleDeg - 4f).coerceAtLeast(0f) / 62f).coerceIn(0f, 1f) * 0.72f
        val totalDeg = cutThrowSign * cutThrowDeg + spin.sideEnglish * 1.35f
        return Math.toRadians(totalDeg.toDouble()).toFloat()
    }

    private fun compensateObjDirForThrow(
        cuePos: Vec2,
        targetPos: Vec2,
        desiredObjDir: Vec2,
        twoR: Float,
        spin: SpinConfig,
    ): Vec2 {
        val rawGhost = targetPos - desiredObjDir * twoR
        val rawCueVec = rawGhost - cuePos
        if (rawCueVec.length() < 1e-4f) return desiredObjDir
        val cueDir = rawCueVec.normalized()
        val cosTheta = cueDir.dot(desiredObjDir).coerceIn(-1f, 1f)
        val cutAngleDeg = Math.toDegrees(acos(cosTheta.toDouble())).toFloat()
        val crossZ = cueDir.x * desiredObjDir.y - cueDir.y * desiredObjDir.x
        val throwRad = computeThrowAngleRad(cutAngleDeg, crossZ, spin)
        if (abs(throwRad) < 1e-4f) return desiredObjDir
        return rotateVec(desiredObjDir, -throwRad)
    }

    private fun applyCutAndEnglishThrow(
        objDir: Vec2,
        cueDir: Vec2,
        cutAngleDeg: Float,
        spin: SpinConfig,
    ): Vec2 {
        val crossZ = cueDir.x * objDir.y - cueDir.y * objDir.x
        val throwRad = computeThrowAngleRad(cutAngleDeg, crossZ, spin)
        if (abs(throwRad) < 1e-4f) return objDir
        return rotateVec(objDir, throwRad)
    }

    private fun reflectDirectionWithSpin(dir: Vec2, normal: Vec2, spin: SpinConfig): Vec2 {
        val reflected = (dir - normal * (2f * dir.dot(normal))).normalized()
        if (abs(spin.sideEnglish) < 0.05f) return reflected
        // Cross product with outward/inward rail tangent tilts bounce angle up to ±14 degrees
        val maxShiftRad = Math.toRadians((spin.sideEnglish * 14f).toDouble()).toFloat()
        val shifted = rotateVec(reflected, maxShiftRad)
        // Ensure reflected vector still points strictly away from the cushion rail
        return if (shifted.dot(normal) > 0.06f) shifted else reflected
    }

    private fun rotateVec(v: Vec2, rad: Float): Vec2 {
        val c = cos(rad)
        val s = sin(rad)
        return Vec2(v.x * c - v.y * s, v.x * s + v.y * c).normalized()
    }

    private data class BallRayHit(val ball: PoolBall, val distance: Float, val ghostCenter: Vec2)

    private fun findEarliestBallHit(
        origin: Vec2,
        dir: Vec2,
        candidates: List<PoolBall>,
        hitRadius: Float,
    ): BallRayHit? {
        var best: BallRayHit? = null
        val hitRadiusSq = hitRadius * hitRadius

        for (ball in candidates) {
            val toCenter = ball.position - origin
            val proj = toCenter.dot(dir)
            if (proj <= 0.002f) continue

            val closestSq = toCenter.dot(toCenter) - proj * proj
            if (closestSq > hitRadiusSq) continue

            val thc = sqrt((hitRadiusSq - closestSq).coerceAtLeast(0f))
            val hitDist = proj - thc
            if (hitDist <= 0.002f) continue

            if (best == null || hitDist < best.distance) {
                best = BallRayHit(ball, hitDist, origin + dir * hitDist)
            }
        }
        return best
    }

    data class WallHitSnapshot(val point: Vec2, val distance: Float, val normal: Vec2)

    fun rayIntersectTableWalls(
        origin: Vec2,
        dir: Vec2,
        geom: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
    ): WallHitSnapshot {
        val minX = geom.ballRadius
        val maxX = geom.width - geom.ballRadius
        val minY = geom.ballRadius
        val maxY = geom.height - geom.ballRadius

        var minT = Float.MAX_VALUE
        var normal = Vec2(0f, 1f)

        if (dir.x > 1e-5f) {
            val t = (maxX - origin.x) / dir.x
            if (t > 1e-4f && t < minT) {
                minT = t
                normal = Vec2(-1f, 0f)
            }
        } else if (dir.x < -1e-5f) {
            val t = (minX - origin.x) / dir.x
            if (t > 1e-4f && t < minT) {
                minT = t
                normal = Vec2(1f, 0f)
            }
        }

        if (dir.y > 1e-5f) {
            val t = (maxY - origin.y) / dir.y
            if (t > 1e-4f && t < minT) {
                minT = t
                normal = Vec2(0f, -1f)
            }
        } else if (dir.y < -1e-5f) {
            val t = (minY - origin.y) / dir.y
            if (t > 1e-4f && t < minT) {
                minT = t
                normal = Vec2(0f, 1f)
            }
        }

        if (minT == Float.MAX_VALUE) minT = 0.2f
        return WallHitSnapshot(origin + dir * minT, minT, normal)
    }

    private fun findPocketAlongRay(origin: Vec2, dir: Vec2, geom: TableGeometry): Pair<Pocket, Float>? {
        var best: Pair<Pocket, Float>? = null
        val rSq = geom.pocketCaptureRadius * geom.pocketCaptureRadius
        for (pocket in geom.pockets()) {
            val toPocket = pocket.position - origin
            val proj = toPocket.dot(dir)
            if (proj <= 0.01f) continue
            val perpSq = toPocket.dot(toPocket) - proj * proj
            if (perpSq <= rSq) {
                if (best == null || proj < best.second) {
                    best = pocket to proj
                }
            }
        }
        return best
    }

    private fun isSegmentBlocked(
        start: Vec2,
        end: Vec2,
        blockers: List<PoolBall>,
        clearance: Float,
    ): Boolean {
        val seg = end - start
        val lenSq = seg.dot(seg)
        if (lenSq < 1e-6f) return false
        val clearanceSq = clearance * clearance

        for (ball in blockers) {
            val t = ((ball.position - start).dot(seg) / lenSq).coerceIn(0f, 1f)
            val closest = start + seg * t
            val d = ball.position - closest
            if (d.dot(d) < clearanceSq) return true
        }
        return false
    }

    private fun computeKissClearancePenalty(
        start: Vec2,
        end: Vec2,
        blockers: List<PoolBall>,
        geom: TableGeometry,
    ): Float {
        if (blockers.isEmpty()) return 0f
        val seg = end - start
        val lenSq = seg.dot(seg)
        if (lenSq < 1e-6f) return 0f
        val minMargin = geom.twoR * 1.02f
        val warnMargin = geom.twoR * 1.38f
        var worstRatio = 0f
        for (ball in blockers) {
            val t = ((ball.position - start).dot(seg) / lenSq).coerceIn(0f, 1f)
            val closest = start + seg * t
            val dist = (ball.position - closest).length()
            if (dist < warnMargin) {
                val tightness = ((warnMargin - dist) / (warnMargin - minMargin).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
                if (tightness > worstRatio) worstRatio = tightness
            }
        }
        return worstRatio * 20f
    }

    private fun computeCueScratchPenalty(
        ghost: Vec2,
        shortDeflection: List<Vec2>,
        geom: TableGeometry,
        cutAngleDeg: Float,
        spin: SpinConfig,
    ): Float {
        // Near-full center/draw stun shots stop nearly dead at the ghost point rather than following into the pocket
        if (cutAngleDeg < 9f && spin.verticalSpin <= 0.18f) return 0f
        if (shortDeflection.size < 2) return 0f
        val defVec = shortDeflection[1] - shortDeflection[0]
        if (defVec.length() < 1e-4f) return 0f
        val hit = findPocketAlongRay(ghost, defVec.normalized(), geom) ?: return 0f
        return when {
            hit.second < geom.width * 0.30f -> 30f
            hit.second < geom.width * 0.58f -> 18f
            else -> 7f
        }
    }

    private fun isInsidePlayableBounds(p: Vec2, geom: TableGeometry): Boolean {
        return p.x in geom.ballRadius..(geom.width - geom.ballRadius) &&
            p.y in geom.ballRadius..(geom.height - geom.ballRadius)
    }

    private fun estimateRequiredPowerPercent(
        totalDistance: Float,
        cutAngleDeg: Float,
        railBounces: Int,
        isCombo: Boolean,
        spin: SpinConfig,
        tableWidth: Float,
    ): Int {
        val normDist = (totalDistance / (tableWidth * 1.10f)).coerceIn(0.05f, 2.5f)
        // Firm-yet-controlled pool power curve: medium shots land ~56-68% so balls hold line cleanly
        // into the pocket heart, while thin cuts cap velocity transfer to avoid jaw rattle.
        val distCurve = sqrt(normDist.toDouble()).toFloat() * 0.68f + normDist * 0.32f
        val cutRad = Math.toRadians(cutAngleDeg.coerceIn(0f, 74f).toDouble())
        val transferFactor = Math.pow(1.0 / cos(cutRad).coerceAtLeast(0.42), 0.64).toFloat().coerceIn(1f, 1.72f)
        val cushionLoss = 1f + railBounces * 0.22f
        val comboFactor = if (isCombo) 1.20f else 1f
        val spinFactor = 1f + abs(spin.verticalSpin) * 0.10f
        val rawPower = 24f + distCurve * 50f * transferFactor * cushionLoss * comboFactor * spinFactor
        return rawPower.roundToInt().coerceIn(24, 98)
    }

    private fun computeDifficulty(
        cutAngleDeg: Float,
        cueDist: Float,
        objDist: Float,
        railCount: Int,
        isCombo: Boolean,
        isCornerPocket: Boolean,
        extraPenalty: Float,
    ): Float {
        val cutPenalty = (cutAngleDeg * 0.80f) + (cutAngleDeg * cutAngleDeg * 0.011f)
        val distPenalty = (cueDist * 13f) + (objDist * 17f)
        val bankPenalty = railCount * 24f
        val comboPenalty = if (isCombo) 22f else 0f
        val sidePocketPenalty = if (isCornerPocket) 0f else 5.5f
        return cutPenalty + distPenalty + bankPenalty + comboPenalty + sidePocketPenalty + extraPenalty
    }

    private fun difficultyToProbability(difficulty: Float): Int {
        val raw = (97f - difficulty * 0.68f).toInt()
        return raw.coerceIn(12, 98)
    }

    private fun describeHitFraction(cutAngleDeg: Float): String = when {
        cutAngleDeg < 8f -> "Full Hit"
        cutAngleDeg < 22f -> "3/4 Ball"
        cutAngleDeg < 38f -> "1/2 Ball"
        cutAngleDeg < 56f -> "1/4 Ball"
        else -> "Thin Cut"
    }

    /**
     * Verifies that [aimAngleRad] directs the cue ball from [cuePos] straight through the
     * computed ghost ball center (one ball diameter behind [targetBall] along the pocket axis)
     * and that the traced collision pockets the object ball into [expectedPocketId].
     */
    fun verifyCueGhostPocketLine(
        balls: List<PoolBall>,
        cuePos: Vec2,
        aimAngleRad: Float,
        ghostBall: Vec2,
        expectedPocketId: Int? = null,
        includeCushions: Boolean = true,
        includeCombos: Boolean = true,
        spin: SpinConfig = SpinConfig(),
        geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
        firstAimTargetPoint: Vec2 = ghostBall,
    ): Boolean {
        val toAim = firstAimTargetPoint - cuePos
        val aimDist = toAim.length()
        if (aimDist < geometry.ballRadius * 0.5f) return false

        val expectedAngle = atan2(toAim.y, toAim.x)
        val angleErr = abs(normalizeAngle(aimAngleRad - expectedAngle))
        val maxAngleErr = (geometry.ballRadius * 0.85f / aimDist.coerceAtLeast(geometry.twoR))
            .coerceIn(0.035f, MAX_VERIFY_ANGLE_ERR_RAD)
        if (angleErr > maxAngleErr) return false

        val trace = traceCushionShotRay(
            balls = balls,
            cuePos = cuePos,
            aimAngleRad = aimAngleRad,
            includeCushions = includeCushions,
            includeCombos = includeCombos,
            spin = spin,
            maxBounces = 2,
            geometry = geometry,
        )
        val tracedPocket = trace.targetPocket ?: return false
        val tracedGhost = trace.ghostImpactCenter ?: return false
        if ((tracedGhost - ghostBall).length() > geometry.ballRadius * 1.05f) return false
        return expectedPocketId == null || tracedPocket.id == expectedPocketId
    }

    fun normalizeAngle(rad: Float): Float {
        var a = rad % (2f * PI.toFloat())
        if (a > PI.toFloat()) a -= 2f * PI.toFloat()
        if (a < -PI.toFloat()) a += 2f * PI.toFloat()
        return a
    }
}
