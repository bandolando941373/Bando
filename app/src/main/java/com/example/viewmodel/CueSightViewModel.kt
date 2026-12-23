package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SettingsRepository
import com.example.model.AimLockPreset
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.FollowMode
import com.example.model.NormalizedRect
import com.example.model.OperatingMode
import com.example.model.OverlayRenderMode
import com.example.model.PowerCalibrationCurve
import com.example.model.SettingsPreset
import com.example.model.TableCorners
import com.example.model.TouchBackend
import com.example.model.Vec2
import com.example.model.VisionBackend
import com.example.vision.VisionBackendEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CueSightViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application.applicationContext)

    val preferences: StateFlow<AppPreferences> = settingsRepo.preferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppPreferences(),
    )

    private val _modelImportMessage = MutableStateFlow<String?>(null)
    val modelImportMessage: StateFlow<String?> = _modelImportMessage.asStateFlow()

    fun switchActiveGamePackage(packageName: String) {
        viewModelScope.launch { settingsRepo.switchActiveGamePackage(packageName) }
    }

    fun setFeltPreset(preset: FeltPreset) {
        viewModelScope.launch { settingsRepo.setFeltPreset(preset) }
    }

    fun setDetectionSensitivity(value: Float) {
        viewModelScope.launch { settingsRepo.setDetectionSensitivity(value) }
    }

    fun setExtendedLines(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setExtendedLines(enabled) }
    }

    fun setCushionShots(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setCushionShots(enabled) }
    }

    fun setComboShots(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setComboShots(enabled) }
    }

    fun setShowDeflectionPath(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowDeflectionPath(enabled) }
    }

    fun setMatchPreExistingLine(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setMatchPreExistingLine(enabled) }
    }

    fun setSpinConfig(verticalSpin: Float, sideEnglish: Float) {
        viewModelScope.launch { settingsRepo.setSpinConfig(verticalSpin, sideEnglish) }
    }

    fun setManualTableBounds(
        bounds: NormalizedRect,
        enabled: Boolean = true,
        lockAfterSave: Boolean? = null,
    ) {
        viewModelScope.launch { settingsRepo.setManualTableBounds(bounds, enabled, lockAfterSave) }
    }

    fun setManualTableCorners(
        corners: TableCorners,
        enabled: Boolean = true,
        lockAfterSave: Boolean? = null,
    ) {
        viewModelScope.launch { settingsRepo.setManualTableCorners(corners, enabled, lockAfterSave) }
    }

    fun setUseManualTableBounds(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setUseManualTableBounds(enabled) }
    }

    fun setCalibrationLocked(locked: Boolean) {
        viewModelScope.launch { settingsRepo.setCalibrationLocked(locked) }
    }

    fun beginRecalibration() {
        viewModelScope.launch { settingsRepo.beginRecalibration() }
    }

    fun setManualCuePosition(pos: Vec2, enabled: Boolean = true) {
        viewModelScope.launch { settingsRepo.setManualCuePosition(pos, enabled) }
    }

    fun setUseManualCueBall(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setUseManualCueBall(enabled) }
    }

    fun setUseManualAim(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setUseManualAim(enabled) }
    }

    fun setAutoShootMode(mode: AutoShootMode) {
        viewModelScope.launch { settingsRepo.setAutoShootMode(mode) }
    }

    fun setAutoAlignBeforeShoot(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoAlignBeforeShoot(enabled) }
    }

    fun setAutoShootPowerScale(scale: Float) {
        viewModelScope.launch { settingsRepo.setAutoShootPowerScale(scale) }
    }

    fun setAutoFireWhenReady(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoFireWhenReady(enabled) }
    }

    fun setRespectTurnDetection(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setRespectTurnDetection(enabled) }
    }

    fun setAutoHandleBallInHand(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoHandleBallInHand(enabled) }
    }

    fun resetCustomPowerBar() {
        viewModelScope.launch { settingsRepo.resetCustomPowerBar() }
    }

    fun setVisionBackend(backend: VisionBackend) {
        viewModelScope.launch { settingsRepo.setVisionBackend(backend) }
    }

    fun setTouchBackend(backend: TouchBackend) {
        viewModelScope.launch { settingsRepo.setTouchBackend(backend) }
    }

    fun setOverlayRenderMode(mode: OverlayRenderMode) {
        viewModelScope.launch { settingsRepo.setOverlayRenderMode(mode) }
    }

    fun setShowDualFov(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowDualFov(enabled) }
    }

    fun setShowReadouts(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowReadouts(enabled) }
    }

    fun setInnerFovDeg(deg: Float) {
        viewModelScope.launch { settingsRepo.setInnerFovDeg(deg) }
    }

    fun setOuterFovDeg(deg: Float) {
        viewModelScope.launch { settingsRepo.setOuterFovDeg(deg) }
    }

    fun setPidKp(kp: Float) {
        viewModelScope.launch { settingsRepo.setPidKp(kp) }
    }

    fun setPidKd(kd: Float) {
        viewModelScope.launch { settingsRepo.setPidKd(kd) }
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            VisionBackendEngine.importModelViaSaf(getApplication(), uri)
                .onSuccess { fileName ->
                    settingsRepo.setImportedModelName(fileName)
                    _modelImportMessage.value = "Imported model: $fileName"
                }
                .onFailure { err ->
                    _modelImportMessage.value = "Import failed: ${err.localizedMessage ?: "unknown error"}"
                }
        }
    }

    fun clearModelImportMessage() {
        _modelImportMessage.value = null
    }

    fun setStreamerMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setStreamerMode(enabled) }
    }

    fun setShowTouchAreaRing(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowTouchAreaRing(enabled) }
    }

    fun setShowRoiSquare(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowRoiSquare(enabled) }
    }

    fun setFollowMode(mode: FollowMode) {
        viewModelScope.launch { settingsRepo.setFollowMode(mode) }
    }

    fun setAimLockPreset(preset: AimLockPreset) {
        viewModelScope.launch { settingsRepo.setAimLockPreset(preset) }
    }

    fun setTrickShotMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setTrickShotMode(enabled) }
    }

    fun setRapidRunOutMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setRapidRunOutMode(enabled) }
    }

    fun setMinAutoShootProbPercent(percent: Int) {
        viewModelScope.launch { settingsRepo.setMinAutoShootProbPercent(percent) }
    }

    fun applyPreset(preset: SettingsPreset) {
        viewModelScope.launch { settingsRepo.applyPreset(preset) }
    }

    fun resetToRecommended() {
        viewModelScope.launch { settingsRepo.resetToRecommended() }
    }

    fun setSetupCompleted(completed: Boolean) {
        viewModelScope.launch { settingsRepo.setSetupCompleted(completed) }
    }

    fun setOperatingMode(mode: OperatingMode) {
        viewModelScope.launch { settingsRepo.setOperatingMode(mode) }
    }

    fun setShowGateChecklistOverlay(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowGateChecklistOverlay(enabled) }
    }

    fun savePowerCurve(curve: PowerCalibrationCurve?) {
        viewModelScope.launch { settingsRepo.savePowerCurve(curve) }
    }
}
