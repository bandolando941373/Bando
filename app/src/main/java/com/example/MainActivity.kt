package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.overlay.PoolOverlayService
import com.example.ui.components.SettingsBottomSheet
import com.example.ui.screens.DiagnosticsBottomSheet
import com.example.ui.screens.OverlayHubScreen
import com.example.ui.screens.PowerCalibrationDialog
import com.example.ui.theme.CueSightTheme
import com.example.viewmodel.CueSightViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CueSightTheme {
                CueSightApp()
            }
        }
    }
}

@Composable
fun CueSightApp(
    viewModel: CueSightViewModel = viewModel(),
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val modelImportMessage by viewModel.modelImportMessage.collectAsStateWithLifecycle()
    val gateChecklist by PoolOverlayService.gateChecklist.collectAsStateWithLifecycle()
    val latestResult by PoolOverlayService.latestResult.collectAsStateWithLifecycle()

    var showSettings by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showPowerCalibration by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = Modifier.fillMaxSize(),
    ) { innerPadding ->
        OverlayHubScreen(
            viewModel = viewModel,
            onOpenSettings = { showSettings = true },
            onOpenDiagnostics = { showDiagnostics = true },
            onOpenPowerCalibration = { showPowerCalibration = true },
            modifier = Modifier.padding(innerPadding),
        )
    }

    if (showSettings) {
        SettingsBottomSheet(
            preferences = prefs,
            onDismiss = { showSettings = false },
            onApplyPreset = { viewModel.applyPreset(it) },
            onResetToRecommended = { viewModel.resetToRecommended() },
            onOpenPowerCalibration = {
                showSettings = false
                showPowerCalibration = true
            },
            onOpenDiagnostics = {
                showSettings = false
                showDiagnostics = true
            },
            onRerunSetupWizard = {
                showSettings = false
                viewModel.setSetupCompleted(false)
            },
            onToggleShowGateChecklistOverlay = { viewModel.setShowGateChecklistOverlay(it) },
            onSelectFeltPreset = { viewModel.setFeltPreset(it) },
            onSensitivityChange = { viewModel.setDetectionSensitivity(it) },
            onToggleExtendedLines = { viewModel.setExtendedLines(it) },
            onToggleCushionShots = { viewModel.setCushionShots(it) },
            onToggleComboShots = { viewModel.setComboShots(it) },
            onToggleDeflection = { viewModel.setShowDeflectionPath(it) },
            onToggleMatchPreExistingLine = { viewModel.setMatchPreExistingLine(it) },
            onSpinChange = { vertical, side -> viewModel.setSpinConfig(vertical, side) },
            onSelectAutoShootMode = { viewModel.setAutoShootMode(it) },
            onToggleAutoAlignBeforeShoot = { viewModel.setAutoAlignBeforeShoot(it) },
            onAutoShootPowerScaleChange = { viewModel.setAutoShootPowerScale(it) },
            onToggleAutoFireWhenReady = { viewModel.setAutoFireWhenReady(it) },
            onToggleRespectTurnDetection = { viewModel.setRespectTurnDetection(it) },
            onToggleAutoHandleBallInHand = { viewModel.setAutoHandleBallInHand(it) },
            onResetCustomPowerBar = { viewModel.resetCustomPowerBar() },
            onSelectVisionBackend = { viewModel.setVisionBackend(it) },
            onSelectTouchBackend = { viewModel.setTouchBackend(it) },
            onSelectOverlayRenderMode = { viewModel.setOverlayRenderMode(it) },
            onToggleDualFov = { viewModel.setShowDualFov(it) },
            onToggleReadouts = { viewModel.setShowReadouts(it) },
            onInnerFovChange = { viewModel.setInnerFovDeg(it) },
            onOuterFovChange = { viewModel.setOuterFovDeg(it) },
            onPidKpChange = { viewModel.setPidKp(it) },
            onPidKdChange = { viewModel.setPidKd(it) },
            onImportModelUri = { viewModel.importModel(it) },
            modelImportMessage = modelImportMessage,
            onToggleStreamerMode = { viewModel.setStreamerMode(it) },
            onToggleTouchAreaRing = { viewModel.setShowTouchAreaRing(it) },
            onToggleRoiSquare = { viewModel.setShowRoiSquare(it) },
            onSelectFollowMode = { viewModel.setFollowMode(it) },
            onSelectAimLockPreset = { viewModel.setAimLockPreset(it) },
            onToggleTrickShotMode = { viewModel.setTrickShotMode(it) },
            onToggleRapidRunOutMode = { viewModel.setRapidRunOutMode(it) },
            onMinAutoShootProbChange = { viewModel.setMinAutoShootProbPercent(it) },
        )
    }

    if (showDiagnostics) {
        DiagnosticsBottomSheet(
            checklist = gateChecklist,
            latestResult = latestResult,
            onDismiss = { showDiagnostics = false },
        )
    }

    if (showPowerCalibration) {
        PowerCalibrationDialog(
            currentCurve = prefs.powerCurve,
            onSaveCurve = { viewModel.savePowerCurve(it) },
            onDismiss = { showPowerCalibration = false },
        )
    }
}
