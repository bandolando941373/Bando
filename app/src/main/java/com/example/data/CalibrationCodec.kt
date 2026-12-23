package com.example.data

import com.example.model.AimLockPreset
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.FollowMode
import com.example.model.GameCalibration
import com.example.model.OperatingMode
import com.example.model.OverlayRenderMode
import com.example.model.PowerCalibrationCurve
import com.example.model.SpinConfig
import com.example.model.TableCorners
import com.example.model.TouchBackend
import com.example.model.Vec2
import com.example.model.VisionBackend

/**
 * Pure-Kotlin deterministic JSON-safe serializer for per-package [GameCalibration] maps
 * so saved 4-corner calibrations, cue positions, lock states, and shoot settings persist
 * cleanly across app restarts, updates, and game restarts.
 */
object CalibrationCodec {

    private const val RECORD_SEP = "\n---CUESIGHT_GAME---\n"
    private const val KV_SEP = "="

    fun encodeProfiles(profiles: Map<String, GameCalibration>): String {
        if (profiles.isEmpty()) return ""
        return profiles.entries
            .sortedBy { it.key }
            .joinToString(separator = RECORD_SEP) { (pkg, cal) ->
                val cleanPkg = pkg.replace("\n", "").replace("=", "_").ifBlank {
                    GameCalibration.DEFAULT_GAME_PACKAGE
                }
                buildString {
                    append("pkg").append(KV_SEP).append(cleanPkg).append('\n')
                    append("tl").append(KV_SEP).append(cal.corners.topLeft.x).append(',').append(cal.corners.topLeft.y).append('\n')
                    append("tr").append(KV_SEP).append(cal.corners.topRight.x).append(',').append(cal.corners.topRight.y).append('\n')
                    append("bl").append(KV_SEP).append(cal.corners.bottomLeft.x).append(',').append(cal.corners.bottomLeft.y).append('\n')
                    append("br").append(KV_SEP).append(cal.corners.bottomRight.x).append(',').append(cal.corners.bottomRight.y).append('\n')
                    append("useManualTable").append(KV_SEP).append(cal.useManualTableBounds).append('\n')
                    append("hasSaved").append(KV_SEP).append(cal.hasSavedCalibration).append('\n')
                    append("locked").append(KV_SEP).append(cal.isCalibrationLocked).append('\n')
                    append("cue").append(KV_SEP).append(cal.cuePosition.x).append(',').append(cal.cuePosition.y).append('\n')
                    append("useManualCue").append(KV_SEP).append(cal.useManualCueBall).append('\n')
                    append("aim").append(KV_SEP).append(cal.aimAngleRad).append('\n')
                    append("useManualAim").append(KV_SEP).append(cal.useManualAim).append('\n')
                    append("felt").append(KV_SEP).append(cal.feltPreset.name).append('\n')
                    append("sens").append(KV_SEP).append(cal.detectionSensitivity).append('\n')
                    append("ext").append(KV_SEP).append(cal.extendedLines).append('\n')
                    append("cush").append(KV_SEP).append(cal.cushionShots).append('\n')
                    append("combo").append(KV_SEP).append(cal.comboShots).append('\n')
                    append("defl").append(KV_SEP).append(cal.showDeflectionPath).append('\n')
                    append("preLine").append(KV_SEP).append(cal.matchPreExistingLine).append('\n')
                    append("spin").append(KV_SEP).append(cal.spinConfig.verticalSpin).append(',').append(cal.spinConfig.sideEnglish).append('\n')
                    append("shootMode").append(KV_SEP).append(cal.autoShootMode.name).append('\n')
                    append("alignBefore").append(KV_SEP).append(cal.autoAlignBeforeShoot).append('\n')
                    append("pwrScale").append(KV_SEP).append(cal.autoShootPowerScale).append('\n')
                    append("autoFire").append(KV_SEP).append(cal.autoFireWhenReady).append('\n')
                    append("turnDetect").append(KV_SEP).append(cal.respectTurnDetection).append('\n')
                    append("autoBih").append(KV_SEP).append(cal.autoHandleBallInHand).append('\n')
                    append("customPwr").append(KV_SEP).append(cal.useCustomPowerBar).append('\n')
                    append("pwrX").append(KV_SEP).append(cal.powerBarXNorm).append('\n')
                    append("pwrTop").append(KV_SEP).append(cal.powerBarTopYNorm).append('\n')
                    append("pwrBot").append(KV_SEP).append(cal.powerBarBottomYNorm).append('\n')
                    append("visBackend").append(KV_SEP).append(cal.visionBackend.name).append('\n')
                    append("touchBackend").append(KV_SEP).append(cal.touchBackend.name).append('\n')
                    append("renderMode").append(KV_SEP).append(cal.overlayRenderMode.name).append('\n')
                    append("dualFov").append(KV_SEP).append(cal.showDualFov).append('\n')
                    append("readouts").append(KV_SEP).append(cal.showReadouts).append('\n')
                    append("innerFov").append(KV_SEP).append(cal.innerFovDeg).append('\n')
                    append("outerFov").append(KV_SEP).append(cal.outerFovDeg).append('\n')
                    append("pidKp").append(KV_SEP).append(cal.pidKp).append('\n')
                    append("pidKd").append(KV_SEP).append(cal.pidKd).append('\n')
                    append("modelName").append(KV_SEP).append(cal.importedModelName.replace("\n", "").replace("=", "_")).append('\n')
                    append("streamer").append(KV_SEP).append(cal.streamerMode).append('\n')
                    append("touchRing").append(KV_SEP).append(cal.showTouchAreaRing).append('\n')
                    append("roiSquare").append(KV_SEP).append(cal.showRoiSquare).append('\n')
                    append("followMode").append(KV_SEP).append(cal.followMode.name).append('\n')
                    append("aimPreset").append(KV_SEP).append(cal.aimLockPreset.name).append('\n')
                    append("gainGuess").append(KV_SEP).append(cal.learnedGainGuess).append('\n')
                    append("delayGuess").append(KV_SEP).append(cal.learnedDelayMsGuess).append('\n')
                    append("gainKey").append(KV_SEP).append(cal.aimGainTableKey.replace("\n", "").replace("=", "_")).append('\n')
                    append("trickShot").append(KV_SEP).append(cal.trickShotMode).append('\n')
                    append("rapidRunOut").append(KV_SEP).append(cal.rapidRunOutMode).append('\n')
                    append("minAutoProb").append(KV_SEP).append(cal.minAutoShootProbPercent).append('\n')
                    append("setupDone").append(KV_SEP).append(cal.setupCompleted).append('\n')
                    append("opMode").append(KV_SEP).append(cal.operatingMode.name).append('\n')
                    append("gateHud").append(KV_SEP).append(cal.showGateChecklistOverlay).append('\n')
                    append("pwrCurve").append(KV_SEP).append(cal.powerCurve?.encode().orEmpty())
                }
            }
    }

    fun decodeProfiles(raw: String?): Map<String, GameCalibration> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, GameCalibration>()
        val records = raw.split(RECORD_SEP)
        for (record in records) {
            if (record.isBlank()) continue
            val map = hashMapOf<String, String>()
            record.lineSequence().forEach { line ->
                val idx = line.indexOf(KV_SEP)
                if (idx > 0) {
                    val k = line.substring(0, idx).trim()
                    val v = line.substring(idx + 1).trim()
                    map[k] = v
                }
            }
            val pkg = map["pkg"]?.takeIf { it.isNotBlank() } ?: continue
            val tl = parseVec2(map["tl"], Vec2(0.06f, 0.18f), 0.01f, 0.99f, 0.01f, 0.99f)
            val tr = parseVec2(map["tr"], Vec2(0.94f, 0.18f), 0.01f, 0.99f, 0.01f, 0.99f)
            val bl = parseVec2(map["bl"], Vec2(0.06f, 0.82f), 0.01f, 0.99f, 0.01f, 0.99f)
            val br = parseVec2(map["br"], Vec2(0.94f, 0.82f), 0.01f, 0.99f, 0.01f, 0.99f)
            val corners = TableCorners(tl, tr, bl, br)

            val cue = parseVec2(map["cue"], Vec2(0.55f, 0.50f), 0.02f, 2.33f, 0.02f, 0.98f)
            val spinPair = parseVec2(map["spin"], Vec2(0f, 0f), -1f, 1f, -1f, 1f)
            val felt = runCatching { FeltPreset.valueOf(map["felt"] ?: FeltPreset.AUTO.name) }
                .getOrDefault(FeltPreset.AUTO)
            val shootMode = runCatching { AutoShootMode.valueOf(map["shootMode"] ?: AutoShootMode.POWER_BAR_LEFT.name) }
                .getOrDefault(AutoShootMode.POWER_BAR_LEFT)

            val topY = (map["pwrTop"]?.toFloatOrNull() ?: 0.25f).coerceIn(0.08f, 0.75f)
            val botY = (map["pwrBot"]?.toFloatOrNull() ?: 0.74f).coerceIn(topY + 0.14f, 0.94f)
            val visBackend = runCatching {
                VisionBackend.valueOf(map["visBackend"] ?: VisionBackend.COLOR_MATCHER.name)
            }.getOrDefault(VisionBackend.COLOR_MATCHER)
            val touchBackend = runCatching {
                TouchBackend.valueOf(map["touchBackend"] ?: TouchBackend.ACCESSIBILITY.name)
            }.getOrDefault(TouchBackend.ACCESSIBILITY)
            val renderMode = runCatching {
                OverlayRenderMode.valueOf(map["renderMode"] ?: OverlayRenderMode.IMGUI_TEXTURE_VIEW.name)
            }.getOrDefault(OverlayRenderMode.IMGUI_TEXTURE_VIEW)
            val innerFov = (map["innerFov"]?.toFloatOrNull() ?: 6.0f).coerceIn(2.0f, 18.0f)
            val outerFov = (map["outerFov"]?.toFloatOrNull() ?: 22.0f).coerceIn(innerFov + 4.0f, 45.0f)
            val followMode = runCatching {
                FollowMode.valueOf(map["followMode"] ?: FollowMode.KEEP_FOLLOWING.name)
            }.getOrDefault(FollowMode.KEEP_FOLLOWING)
            val aimPreset = runCatching {
                AimLockPreset.valueOf(map["aimPreset"] ?: AimLockPreset.BALANCED.name)
            }.getOrDefault(AimLockPreset.BALANCED)

            result[pkg] = GameCalibration(
                packageName = pkg,
                corners = corners,
                useManualTableBounds = map["useManualTable"]?.toBooleanStrictOrNull() ?: false,
                hasSavedCalibration = map["hasSaved"]?.toBooleanStrictOrNull() ?: false,
                isCalibrationLocked = map["locked"]?.toBooleanStrictOrNull() ?: false,
                cuePosition = cue,
                useManualCueBall = map["useManualCue"]?.toBooleanStrictOrNull() ?: false,
                aimAngleRad = map["aim"]?.toFloatOrNull() ?: 0f,
                useManualAim = map["useManualAim"]?.toBooleanStrictOrNull() ?: false,
                feltPreset = felt,
                detectionSensitivity = (map["sens"]?.toFloatOrNull() ?: 0.62f).coerceIn(0.25f, 0.95f),
                extendedLines = map["ext"]?.toBooleanStrictOrNull() ?: true,
                cushionShots = map["cush"]?.toBooleanStrictOrNull() ?: true,
                comboShots = map["combo"]?.toBooleanStrictOrNull() ?: true,
                showDeflectionPath = map["defl"]?.toBooleanStrictOrNull() ?: true,
                matchPreExistingLine = map["preLine"]?.toBooleanStrictOrNull() ?: false,
                spinConfig = SpinConfig(spinPair.x, spinPair.y),
                autoShootMode = shootMode,
                autoAlignBeforeShoot = map["alignBefore"]?.toBooleanStrictOrNull() ?: true,
                autoShootPowerScale = (map["pwrScale"]?.toFloatOrNull() ?: 1.0f).coerceIn(0.6f, 1.4f),
                autoFireWhenReady = map["autoFire"]?.toBooleanStrictOrNull() ?: false,
                respectTurnDetection = map["turnDetect"]?.toBooleanStrictOrNull() ?: false,
                autoHandleBallInHand = map["autoBih"]?.toBooleanStrictOrNull() ?: true,
                useCustomPowerBar = map["customPwr"]?.toBooleanStrictOrNull() ?: false,
                powerBarXNorm = (map["pwrX"]?.toFloatOrNull() ?: 0.065f).coerceIn(0.02f, 0.98f),
                powerBarTopYNorm = topY,
                powerBarBottomYNorm = botY,
                visionBackend = visBackend,
                touchBackend = touchBackend,
                overlayRenderMode = renderMode,
                showDualFov = map["dualFov"]?.toBooleanStrictOrNull() ?: true,
                showReadouts = map["readouts"]?.toBooleanStrictOrNull() ?: true,
                innerFovDeg = innerFov,
                outerFovDeg = outerFov,
                pidKp = (map["pidKp"]?.toFloatOrNull() ?: 0.72f).coerceIn(0.15f, 1.45f),
                pidKd = (map["pidKd"]?.toFloatOrNull() ?: 0.18f).coerceIn(0f, 0.65f),
                importedModelName = map["modelName"].orEmpty(),
                streamerMode = map["streamer"]?.toBooleanStrictOrNull() ?: false,
                showTouchAreaRing = map["touchRing"]?.toBooleanStrictOrNull() ?: true,
                showRoiSquare = map["roiSquare"]?.toBooleanStrictOrNull() ?: true,
                followMode = followMode,
                aimLockPreset = aimPreset,
                learnedGainGuess = (map["gainGuess"]?.toFloatOrNull() ?: 1.0f).coerceIn(0.08f, 10.0f),
                learnedDelayMsGuess = (map["delayGuess"]?.toFloatOrNull() ?: 48.0f).coerceIn(0f, 192.0f),
                aimGainTableKey = map["gainKey"].orEmpty(),
                trickShotMode = map["trickShot"]?.toBooleanStrictOrNull() ?: false,
                rapidRunOutMode = map["rapidRunOut"]?.toBooleanStrictOrNull() ?: true,
                minAutoShootProbPercent = (map["minAutoProb"]?.toIntOrNull() ?: 12).coerceIn(5, 85),
                setupCompleted = map["setupDone"]?.toBooleanStrictOrNull() ?: false,
                operatingMode = runCatching {
                    OperatingMode.valueOf(map["opMode"] ?: OperatingMode.AUTO_SHOT.name)
                }.getOrDefault(OperatingMode.AUTO_SHOT),
                showGateChecklistOverlay = map["gateHud"]?.toBooleanStrictOrNull() ?: true,
                powerCurve = PowerCalibrationCurve.decode(map["pwrCurve"]),
            )
        }
        return result
    }

    private fun parseVec2(
        raw: String?,
        fallback: Vec2,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
    ): Vec2 {
        if (raw.isNullOrBlank()) return fallback
        val parts = raw.split(',')
        if (parts.size != 2) return fallback
        val x = parts[0].toFloatOrNull()?.coerceIn(minX, maxX) ?: return fallback
        val y = parts[1].toFloatOrNull()?.coerceIn(minY, maxY) ?: return fallback
        return Vec2(x, y)
    }
}
