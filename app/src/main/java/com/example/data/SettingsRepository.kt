package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AimLockPreset
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.FollowMode
import com.example.model.GameCalibration
import com.example.model.NormalizedRect
import com.example.model.OperatingMode
import com.example.model.OverlayRenderMode
import com.example.model.PowerCalibrationCurve
import com.example.model.SettingsPreset
import com.example.model.SpinConfig
import com.example.model.TableCorners
import com.example.model.TouchBackend
import com.example.model.Vec2
import com.example.model.VisionBackend
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "cuesight_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val LAST_GAME_PACKAGE = stringPreferencesKey("last_game_package")
        val CALIBRATION_PROFILES_JSON = stringPreferencesKey("calibration_profiles_v1")
        val FELT_PRESET = stringPreferencesKey("felt_preset")
        val SENSITIVITY = floatPreferencesKey("detection_sensitivity")
        val EXTENDED_LINES = booleanPreferencesKey("extended_lines")
        val CUSHION_SHOTS = booleanPreferencesKey("cushion_shots")
        val COMBO_SHOTS = booleanPreferencesKey("combo_shots")
        val SHOW_DEFLECTION = booleanPreferencesKey("show_deflection_path")
        val MATCH_PRE_EXISTING_LINE = booleanPreferencesKey("match_pre_existing_line")
        val VERTICAL_SPIN = floatPreferencesKey("vertical_spin")
        val SIDE_ENGLISH = floatPreferencesKey("side_english")
        val AUTO_SHOOT_MODE = stringPreferencesKey("auto_shoot_mode")
        val AUTO_ALIGN_BEFORE_SHOOT = booleanPreferencesKey("auto_align_before_shoot")
        val AUTO_SHOOT_POWER_SCALE = floatPreferencesKey("auto_shoot_power_scale")
        val AUTO_FIRE_WHEN_READY = booleanPreferencesKey("auto_fire_when_ready")
        val USE_CUSTOM_POWER_BAR = booleanPreferencesKey("use_custom_power_bar")
        val POWER_BAR_X = floatPreferencesKey("power_bar_x")
        val POWER_BAR_TOP_Y = floatPreferencesKey("power_bar_top_y")
        val POWER_BAR_BOTTOM_Y = floatPreferencesKey("power_bar_bottom_y")
        val USE_MANUAL_TABLE_BOUNDS = booleanPreferencesKey("use_manual_table_bounds")
        val MANUAL_TABLE_BOUNDS = stringPreferencesKey("manual_table_bounds")
        val USE_MANUAL_CUE_BALL = booleanPreferencesKey("use_manual_cue_ball")
        val MANUAL_CUE_POSITION = stringPreferencesKey("manual_cue_position")
        val USE_MANUAL_AIM = booleanPreferencesKey("use_manual_aim")
        val MANUAL_AIM_ANGLE = floatPreferencesKey("manual_aim_angle")
    }

    val preferencesFlow: Flow<AppPreferences> = context.dataStore.data.map { prefs ->
        val activePkg = prefs[Keys.LAST_GAME_PACKAGE]
            ?.takeIf { it.isNotBlank() }
            ?: GameCalibration.DEFAULT_GAME_PACKAGE

        val decoded = CalibrationCodec.decodeProfiles(prefs[Keys.CALIBRATION_PROFILES_JSON])
        val profiles = if (decoded.isEmpty()) {
            val migrated = buildLegacyMigrationProfile(prefs, activePkg)
            mapOf(activePkg to migrated)
        } else {
            decoded
        }

        val activeProfile = profiles[activePkg]
            ?: profiles[GameCalibration.DEFAULT_GAME_PACKAGE]
            ?: buildLegacyMigrationProfile(prefs, activePkg)

        activeProfile.toAppPreferences(
            activeGamePackage = activePkg,
            savedCalibrations = profiles,
        )
    }

    suspend fun switchActiveGamePackage(packageName: String) {
        val cleanPkg = packageName.trim().ifBlank { GameCalibration.DEFAULT_GAME_PACKAGE }
        context.dataStore.edit { mutablePrefs ->
            val currentProfiles = readOrMigrateProfiles(mutablePrefs)
            val prevPkg = mutablePrefs[Keys.LAST_GAME_PACKAGE]
                ?.takeIf { it.isNotBlank() }
                ?: GameCalibration.DEFAULT_GAME_PACKAGE
            mutablePrefs[Keys.LAST_GAME_PACKAGE] = cleanPkg

            val targetProfile = currentProfiles[cleanPkg] ?: run {
                val base = currentProfiles[prevPkg]
                    ?: currentProfiles[GameCalibration.DEFAULT_GAME_PACKAGE]
                    ?: buildLegacyMigrationProfile(mutablePrefs, cleanPkg)
                base.copy(
                    packageName = cleanPkg,
                    hasSavedCalibration = false,
                    isCalibrationLocked = false,
                    useManualTableBounds = false,
                )
            }

            val updatedMap = currentProfiles.toMutableMap().apply {
                put(cleanPkg, targetProfile)
            }
            mutablePrefs[Keys.CALIBRATION_PROFILES_JSON] = CalibrationCodec.encodeProfiles(updatedMap)
            mirrorProfileToFlatKeys(mutablePrefs, targetProfile)
        }
    }

    suspend fun setFeltPreset(preset: FeltPreset) = updateActiveProfile { cal ->
        cal.copy(feltPreset = preset)
    }

    suspend fun setDetectionSensitivity(value: Float) = updateActiveProfile { cal ->
        cal.copy(detectionSensitivity = value.coerceIn(0.25f, 0.95f))
    }

    suspend fun setExtendedLines(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(extendedLines = enabled)
    }

    suspend fun setCushionShots(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(cushionShots = enabled)
    }

    suspend fun setComboShots(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(comboShots = enabled)
    }

    suspend fun setShowDeflectionPath(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showDeflectionPath = enabled)
    }

    suspend fun setMatchPreExistingLine(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(matchPreExistingLine = enabled)
    }

    suspend fun setSpinConfig(verticalSpin: Float, sideEnglish: Float) = updateActiveProfile { cal ->
        cal.copy(
            spinConfig = SpinConfig(
                verticalSpin = verticalSpin.coerceIn(-1f, 1f),
                sideEnglish = sideEnglish.coerceIn(-1f, 1f),
            ),
        )
    }

    suspend fun setManualTableBounds(
        bounds: NormalizedRect,
        enabled: Boolean = true,
        lockAfterSave: Boolean? = null,
    ) = updateActiveProfile { cal ->
        cal.copy(
            corners = TableCorners.fromRect(bounds),
            useManualTableBounds = enabled,
            hasSavedCalibration = enabled || cal.hasSavedCalibration,
            isCalibrationLocked = lockAfterSave ?: cal.isCalibrationLocked,
        )
    }

    suspend fun setManualTableCorners(
        corners: TableCorners,
        enabled: Boolean = true,
        lockAfterSave: Boolean? = null,
    ) = updateActiveProfile { cal ->
        cal.copy(
            corners = corners,
            useManualTableBounds = enabled,
            hasSavedCalibration = enabled || cal.hasSavedCalibration,
            isCalibrationLocked = lockAfterSave ?: cal.isCalibrationLocked,
        )
    }

    suspend fun setUseManualTableBounds(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(
            useManualTableBounds = enabled,
            hasSavedCalibration = enabled || cal.hasSavedCalibration,
        )
    }

    suspend fun setCalibrationLocked(locked: Boolean) = updateActiveProfile { cal ->
        cal.copy(isCalibrationLocked = locked)
    }

    suspend fun beginRecalibration() = updateActiveProfile { cal ->
        cal.copy(isCalibrationLocked = false)
    }

    suspend fun saveCalibrationSnapshot(
        corners: TableCorners,
        cuePosition: Vec2,
        useManualCueBall: Boolean,
        aimAngleRad: Float,
        useManualAim: Boolean,
        lockCalibration: Boolean = true,
    ) = updateActiveProfile { cal ->
        val clampedCue = Vec2(
            cuePosition.x.coerceIn(0.02f, 2.33f),
            cuePosition.y.coerceIn(0.02f, 0.98f),
        )
        cal.copy(
            corners = corners,
            useManualTableBounds = true,
            hasSavedCalibration = true,
            isCalibrationLocked = lockCalibration,
            cuePosition = clampedCue,
            useManualCueBall = useManualCueBall,
            aimAngleRad = aimAngleRad,
            useManualAim = useManualAim,
        )
    }

    suspend fun setManualCuePosition(pos: Vec2, enabled: Boolean = true) = updateActiveProfile { cal ->
        val clamped = Vec2(
            pos.x.coerceIn(0.02f, 2.33f),
            pos.y.coerceIn(0.02f, 0.98f),
        )
        cal.copy(
            cuePosition = clamped,
            useManualCueBall = enabled,
            hasSavedCalibration = enabled || cal.hasSavedCalibration,
        )
    }

    suspend fun setUseManualCueBall(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(useManualCueBall = enabled)
    }

    suspend fun setManualAimAngle(angleRad: Float, enabled: Boolean = true) = updateActiveProfile { cal ->
        cal.copy(
            aimAngleRad = angleRad,
            useManualAim = enabled,
        )
    }

    suspend fun setUseManualAim(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(useManualAim = enabled)
    }

    suspend fun setAutoShootMode(mode: AutoShootMode) = updateActiveProfile { cal ->
        val nextX = if (cal.useCustomPowerBar) cal.powerBarXNorm else defaultBarX(mode)
        cal.copy(
            autoShootMode = mode,
            powerBarXNorm = nextX,
        )
    }

    suspend fun setAutoAlignBeforeShoot(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(autoAlignBeforeShoot = enabled)
    }

    suspend fun setAutoShootPowerScale(scale: Float) = updateActiveProfile { cal ->
        cal.copy(autoShootPowerScale = scale.coerceIn(0.6f, 1.4f))
    }

    suspend fun setAutoFireWhenReady(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(autoFireWhenReady = enabled)
    }

    suspend fun setRespectTurnDetection(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(respectTurnDetection = enabled)
    }

    suspend fun setAutoHandleBallInHand(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(autoHandleBallInHand = enabled)
    }

    suspend fun setCustomPowerBar(
        xNorm: Float,
        topYNorm: Float,
        bottomYNorm: Float,
        enabled: Boolean = true,
    ) = updateActiveProfile { cal ->
        val clampedTop = topYNorm.coerceIn(0.08f, 0.75f)
        val clampedBottom = bottomYNorm.coerceIn(clampedTop + 0.14f, 0.94f)
        cal.copy(
            useCustomPowerBar = enabled,
            powerBarXNorm = xNorm.coerceIn(0.02f, 0.98f),
            powerBarTopYNorm = clampedTop,
            powerBarBottomYNorm = clampedBottom,
        )
    }

    suspend fun resetCustomPowerBar() = updateActiveProfile { cal ->
        cal.copy(
            useCustomPowerBar = false,
            powerBarXNorm = defaultBarX(cal.autoShootMode),
        )
    }

    suspend fun setVisionBackend(backend: VisionBackend) = updateActiveProfile { cal ->
        cal.copy(visionBackend = backend)
    }

    suspend fun setTouchBackend(backend: TouchBackend) = updateActiveProfile { cal ->
        cal.copy(touchBackend = backend)
    }

    suspend fun setOverlayRenderMode(mode: OverlayRenderMode) = updateActiveProfile { cal ->
        cal.copy(overlayRenderMode = mode)
    }

    suspend fun setShowDualFov(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showDualFov = enabled)
    }

    suspend fun setShowReadouts(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showReadouts = enabled)
    }

    suspend fun setInnerFovDeg(deg: Float) = updateActiveProfile { cal ->
        val inner = deg.coerceIn(2.0f, 18.0f)
        cal.copy(
            innerFovDeg = inner,
            outerFovDeg = cal.outerFovDeg.coerceAtLeast(inner + 4.0f),
        )
    }

    suspend fun setOuterFovDeg(deg: Float) = updateActiveProfile { cal ->
        cal.copy(outerFovDeg = deg.coerceIn(cal.innerFovDeg + 4.0f, 45.0f))
    }

    suspend fun setPidKp(kp: Float) = updateActiveProfile { cal ->
        cal.copy(pidKp = kp.coerceIn(0.15f, 1.45f))
    }

    suspend fun setPidKd(kd: Float) = updateActiveProfile { cal ->
        cal.copy(pidKd = kd.coerceIn(0f, 0.65f))
    }

    suspend fun setImportedModelName(modelName: String) = updateActiveProfile { cal ->
        cal.copy(importedModelName = modelName.trim())
    }

    suspend fun setStreamerMode(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(streamerMode = enabled)
    }

    suspend fun setShowTouchAreaRing(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showTouchAreaRing = enabled)
    }

    suspend fun setShowRoiSquare(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showRoiSquare = enabled)
    }

    suspend fun setFollowMode(mode: FollowMode) = updateActiveProfile { cal ->
        cal.copy(followMode = mode)
    }

    suspend fun setAimLockPreset(preset: AimLockPreset) = updateActiveProfile { cal ->
        cal.copy(aimLockPreset = preset)
    }

    suspend fun saveLearnedCameraResponse(
        gain: Float,
        delayMs: Float,
        tableKey: String = "",
    ) = updateActiveProfile { cal ->
        val sameKey = tableKey.isBlank() || cal.aimGainTableKey.isBlank() || cal.aimGainTableKey == tableKey
        val clampedGain = if (sameKey) {
            val prev = cal.learnedGainGuess.coerceIn(0.25f, 4.0f)
            val maxStep = prev * 0.15f
            gain.coerceIn(prev - maxStep, prev + maxStep).coerceIn(0.08f, 10.0f)
        } else {
            gain.coerceIn(0.08f, 10.0f)
        }
        val clampedDelay = if (sameKey) {
            val prevD = cal.learnedDelayMsGuess.coerceIn(0f, 192f)
            delayMs.coerceIn(prevD - 18f, prevD + 18f).coerceIn(0f, 192f)
        } else {
            delayMs.coerceIn(0f, 192f)
        }
        cal.copy(
            learnedGainGuess = clampedGain,
            learnedDelayMsGuess = clampedDelay,
            aimGainTableKey = tableKey.ifBlank { cal.aimGainTableKey },
        )
    }

    suspend fun savePowerCurve(curve: PowerCalibrationCurve?) = updateActiveProfile { cal ->
        cal.copy(powerCurve = curve)
    }

    suspend fun setSetupCompleted(completed: Boolean) = updateActiveProfile { cal ->
        cal.copy(setupCompleted = completed)
    }

    suspend fun setOperatingMode(mode: OperatingMode) = updateActiveProfile { cal ->
        cal.copy(
            operatingMode = mode,
            autoFireWhenReady = mode == OperatingMode.AUTO_SHOT,
        )
    }

    suspend fun setShowGateChecklistOverlay(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(showGateChecklistOverlay = enabled)
    }

    suspend fun applyPreset(preset: SettingsPreset) = updateActiveProfile { cal ->
        cal.copy(
            respectTurnDetection = preset.respectTurnDetection,
            matchPreExistingLine = preset.matchPreExistingLine,
            minAutoShootProbPercent = preset.minAutoShootProbPercent,
            autoAlignBeforeShoot = preset.autoAlignBeforeShoot,
            rapidRunOutMode = preset.rapidRunOutMode,
        )
    }

    suspend fun resetToRecommended() = applyPreset(SettingsPreset.RECOMMENDED)

    suspend fun setTrickShotMode(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(trickShotMode = enabled)
    }

    suspend fun setRapidRunOutMode(enabled: Boolean) = updateActiveProfile { cal ->
        cal.copy(rapidRunOutMode = enabled)
    }

    suspend fun setMinAutoShootProbPercent(percent: Int) = updateActiveProfile { cal ->
        cal.copy(minAutoShootProbPercent = percent.coerceIn(5, 85))
    }

    private suspend fun updateActiveProfile(
        transform: (GameCalibration) -> GameCalibration,
    ) {
        context.dataStore.edit { mutablePrefs ->
            val activePkg = mutablePrefs[Keys.LAST_GAME_PACKAGE]
                ?.takeIf { it.isNotBlank() }
                ?: GameCalibration.DEFAULT_GAME_PACKAGE
            mutablePrefs[Keys.LAST_GAME_PACKAGE] = activePkg

            val map = readOrMigrateProfiles(mutablePrefs).toMutableMap()
            val current = map[activePkg] ?: buildLegacyMigrationProfile(mutablePrefs, activePkg)
            val updated = transform(current).copy(packageName = activePkg)
            map[activePkg] = updated

            mutablePrefs[Keys.CALIBRATION_PROFILES_JSON] = CalibrationCodec.encodeProfiles(map)
            mirrorProfileToFlatKeys(mutablePrefs, updated)
        }
    }

    private fun readOrMigrateProfiles(prefs: Preferences): Map<String, GameCalibration> {
        val decoded = CalibrationCodec.decodeProfiles(prefs[Keys.CALIBRATION_PROFILES_JSON])
        if (decoded.isNotEmpty()) return decoded
        val activePkg = prefs[Keys.LAST_GAME_PACKAGE]
            ?.takeIf { it.isNotBlank() }
            ?: GameCalibration.DEFAULT_GAME_PACKAGE
        return mapOf(activePkg to buildLegacyMigrationProfile(prefs, activePkg))
    }

    private fun buildLegacyMigrationProfile(prefs: Preferences, pkg: String): GameCalibration {
        val presetName = prefs[Keys.FELT_PRESET] ?: FeltPreset.AUTO.name
        val preset = runCatching { FeltPreset.valueOf(presetName) }.getOrDefault(FeltPreset.AUTO)
        val shootModeName = prefs[Keys.AUTO_SHOOT_MODE] ?: AutoShootMode.CUE_PULLBACK.name
        val shootMode = when (shootModeName) {
            "POWER_BAR" -> AutoShootMode.POWER_BAR_LEFT
            else -> runCatching { AutoShootMode.valueOf(shootModeName) }.getOrDefault(AutoShootMode.CUE_PULLBACK)
        }

        val defaultBounds = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)
        val parsedBounds = prefs[Keys.MANUAL_TABLE_BOUNDS]?.let { raw ->
            val parts = raw.split(",")
            if (parts.size == 4) {
                runCatching {
                    val l = parts[0].toFloat().coerceIn(0.01f, 0.85f)
                    val t = parts[1].toFloat().coerceIn(0.01f, 0.85f)
                    val r = parts[2].toFloat().coerceIn(l + 0.10f, 0.99f)
                    val b = parts[3].toFloat().coerceIn(t + 0.10f, 0.99f)
                    NormalizedRect(l, t, r, b)
                }.getOrNull()
            } else null
        } ?: defaultBounds

        val parsedCue = prefs[Keys.MANUAL_CUE_POSITION]?.let { raw ->
            val parts = raw.split(",")
            if (parts.size == 2) {
                runCatching {
                    val x = parts[0].toFloat().coerceIn(0.02f, 2.33f)
                    val y = parts[1].toFloat().coerceIn(0.02f, 0.98f)
                    Vec2(x, y)
                }.getOrNull()
            } else null
        } ?: Vec2(0.55f, 0.50f)

        val legacyUseTable = prefs[Keys.USE_MANUAL_TABLE_BOUNDS] ?: false
        val legacyUseCue = prefs[Keys.USE_MANUAL_CUE_BALL] ?: false
        val topY = (prefs[Keys.POWER_BAR_TOP_Y] ?: 0.25f).coerceIn(0.08f, 0.75f)
        val botY = (prefs[Keys.POWER_BAR_BOTTOM_Y] ?: 0.74f).coerceIn(topY + 0.14f, 0.94f)

        return GameCalibration(
            packageName = pkg,
            corners = TableCorners.fromRect(parsedBounds),
            useManualTableBounds = legacyUseTable,
            hasSavedCalibration = legacyUseTable || legacyUseCue,
            isCalibrationLocked = legacyUseTable,
            cuePosition = parsedCue,
            useManualCueBall = legacyUseCue,
            aimAngleRad = prefs[Keys.MANUAL_AIM_ANGLE] ?: 0f,
            useManualAim = prefs[Keys.USE_MANUAL_AIM] ?: false,
            feltPreset = preset,
            detectionSensitivity = (prefs[Keys.SENSITIVITY] ?: 0.62f).coerceIn(0.25f, 0.95f),
            extendedLines = prefs[Keys.EXTENDED_LINES] ?: true,
            cushionShots = prefs[Keys.CUSHION_SHOTS] ?: true,
            comboShots = prefs[Keys.COMBO_SHOTS] ?: true,
            showDeflectionPath = prefs[Keys.SHOW_DEFLECTION] ?: true,
            matchPreExistingLine = prefs[Keys.MATCH_PRE_EXISTING_LINE] ?: false,
            spinConfig = SpinConfig(
                verticalSpin = (prefs[Keys.VERTICAL_SPIN] ?: 0f).coerceIn(-1f, 1f),
                sideEnglish = (prefs[Keys.SIDE_ENGLISH] ?: 0f).coerceIn(-1f, 1f),
            ),
            autoShootMode = shootMode,
            autoAlignBeforeShoot = prefs[Keys.AUTO_ALIGN_BEFORE_SHOOT] ?: true,
            autoShootPowerScale = (prefs[Keys.AUTO_SHOOT_POWER_SCALE] ?: 1.0f).coerceIn(0.6f, 1.4f),
            autoFireWhenReady = prefs[Keys.AUTO_FIRE_WHEN_READY] ?: false,
            useCustomPowerBar = prefs[Keys.USE_CUSTOM_POWER_BAR] ?: false,
            powerBarXNorm = (prefs[Keys.POWER_BAR_X] ?: defaultBarX(shootMode)).coerceIn(0.02f, 0.98f),
            powerBarTopYNorm = topY,
            powerBarBottomYNorm = botY,
        )
    }

    private fun mirrorProfileToFlatKeys(mutablePrefs: MutablePreferences, cal: GameCalibration) {
        val bounds = cal.tableBounds
        mutablePrefs[Keys.FELT_PRESET] = cal.feltPreset.name
        mutablePrefs[Keys.SENSITIVITY] = cal.detectionSensitivity
        mutablePrefs[Keys.EXTENDED_LINES] = cal.extendedLines
        mutablePrefs[Keys.CUSHION_SHOTS] = cal.cushionShots
        mutablePrefs[Keys.COMBO_SHOTS] = cal.comboShots
        mutablePrefs[Keys.SHOW_DEFLECTION] = cal.showDeflectionPath
        mutablePrefs[Keys.MATCH_PRE_EXISTING_LINE] = cal.matchPreExistingLine
        mutablePrefs[Keys.VERTICAL_SPIN] = cal.spinConfig.verticalSpin
        mutablePrefs[Keys.SIDE_ENGLISH] = cal.spinConfig.sideEnglish
        mutablePrefs[Keys.AUTO_SHOOT_MODE] = cal.autoShootMode.name
        mutablePrefs[Keys.AUTO_ALIGN_BEFORE_SHOOT] = cal.autoAlignBeforeShoot
        mutablePrefs[Keys.AUTO_SHOOT_POWER_SCALE] = cal.autoShootPowerScale
        mutablePrefs[Keys.AUTO_FIRE_WHEN_READY] = cal.autoFireWhenReady
        mutablePrefs[Keys.USE_CUSTOM_POWER_BAR] = cal.useCustomPowerBar
        mutablePrefs[Keys.POWER_BAR_X] = cal.powerBarXNorm
        mutablePrefs[Keys.POWER_BAR_TOP_Y] = cal.powerBarTopYNorm
        mutablePrefs[Keys.POWER_BAR_BOTTOM_Y] = cal.powerBarBottomYNorm
        mutablePrefs[Keys.USE_MANUAL_TABLE_BOUNDS] = cal.useManualTableBounds
        mutablePrefs[Keys.MANUAL_TABLE_BOUNDS] = "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
        mutablePrefs[Keys.USE_MANUAL_CUE_BALL] = cal.useManualCueBall
        mutablePrefs[Keys.MANUAL_CUE_POSITION] = "${cal.cuePosition.x},${cal.cuePosition.y}"
        mutablePrefs[Keys.USE_MANUAL_AIM] = cal.useManualAim
        mutablePrefs[Keys.MANUAL_AIM_ANGLE] = cal.aimAngleRad
    }

    private fun GameCalibration.toAppPreferences(
        activeGamePackage: String,
        savedCalibrations: Map<String, GameCalibration>,
    ): AppPreferences {
        return AppPreferences(
            activeGamePackage = activeGamePackage,
            savedCalibrations = savedCalibrations,
            feltPreset = feltPreset,
            detectionSensitivity = detectionSensitivity,
            extendedLines = extendedLines,
            cushionShots = cushionShots,
            comboShots = comboShots,
            showDeflectionPath = showDeflectionPath,
            matchPreExistingLine = matchPreExistingLine,
            spinConfig = spinConfig,
            autoShootMode = autoShootMode,
            autoAlignBeforeShoot = autoAlignBeforeShoot,
            autoShootPowerScale = autoShootPowerScale,
            autoFireWhenReady = autoFireWhenReady,
            respectTurnDetection = respectTurnDetection,
            autoHandleBallInHand = autoHandleBallInHand,
            useCustomPowerBar = useCustomPowerBar,
            powerBarXNorm = powerBarXNorm,
            powerBarTopYNorm = powerBarTopYNorm,
            powerBarBottomYNorm = powerBarBottomYNorm,
            useManualTableBounds = useManualTableBounds,
            manualTableBounds = corners.toNormalizedRect(),
            manualTableCorners = corners,
            hasSavedCalibration = hasSavedCalibration,
            isCalibrationLocked = isCalibrationLocked,
            useManualCueBall = useManualCueBall,
            manualCuePosition = cuePosition,
            useManualAim = useManualAim,
            manualAimAngleRad = aimAngleRad,
            visionBackend = visionBackend,
            touchBackend = touchBackend,
            overlayRenderMode = overlayRenderMode,
            showDualFov = showDualFov,
            showReadouts = showReadouts,
            innerFovDeg = innerFovDeg,
            outerFovDeg = outerFovDeg,
            pidKp = pidKp,
            pidKd = pidKd,
            importedModelName = importedModelName,
            streamerMode = streamerMode,
            showTouchAreaRing = showTouchAreaRing,
            showRoiSquare = showRoiSquare,
            followMode = followMode,
            aimLockPreset = aimLockPreset,
            learnedGainGuess = learnedGainGuess,
            learnedDelayMsGuess = learnedDelayMsGuess,
            aimGainTableKey = aimGainTableKey,
            trickShotMode = trickShotMode,
            rapidRunOutMode = rapidRunOutMode,
            minAutoShootProbPercent = minAutoShootProbPercent,
            setupCompleted = setupCompleted,
            operatingMode = operatingMode,
            showGateChecklistOverlay = showGateChecklistOverlay,
            powerCurve = powerCurve,
        )
    }

    private fun defaultBarX(mode: AutoShootMode): Float = when (mode) {
        AutoShootMode.POWER_BAR_RIGHT -> 0.935f
        else -> 0.065f
    }
}
