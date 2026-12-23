package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AimLockPreset
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.FollowMode
import com.example.model.OverlayRenderMode
import com.example.model.SettingsPreset
import com.example.model.TouchBackend
import com.example.model.VisionBackend
import com.example.touch.TouchInjector
import com.example.ui.theme.GhostAmber
import com.example.vision.VisionBackendEngine
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsBottomSheet(
    preferences: AppPreferences,
    onDismiss: () -> Unit,
    onApplyPreset: (SettingsPreset) -> Unit,
    onResetToRecommended: () -> Unit,
    onOpenPowerCalibration: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRerunSetupWizard: () -> Unit,
    onToggleShowGateChecklistOverlay: (Boolean) -> Unit,
    onSelectFeltPreset: (FeltPreset) -> Unit,
    onSensitivityChange: (Float) -> Unit,
    onToggleExtendedLines: (Boolean) -> Unit,
    onToggleCushionShots: (Boolean) -> Unit,
    onToggleComboShots: (Boolean) -> Unit,
    onToggleDeflection: (Boolean) -> Unit,
    onToggleMatchPreExistingLine: (Boolean) -> Unit,
    onSpinChange: (Float, Float) -> Unit,
    onSelectAutoShootMode: (AutoShootMode) -> Unit,
    onToggleAutoAlignBeforeShoot: (Boolean) -> Unit,
    onAutoShootPowerScaleChange: (Float) -> Unit,
    onToggleAutoFireWhenReady: (Boolean) -> Unit,
    onToggleRespectTurnDetection: (Boolean) -> Unit,
    onToggleAutoHandleBallInHand: (Boolean) -> Unit,
    onResetCustomPowerBar: () -> Unit,
    onSelectVisionBackend: (VisionBackend) -> Unit,
    onSelectTouchBackend: (TouchBackend) -> Unit,
    onSelectOverlayRenderMode: (OverlayRenderMode) -> Unit,
    onToggleDualFov: (Boolean) -> Unit,
    onToggleReadouts: (Boolean) -> Unit,
    onInnerFovChange: (Float) -> Unit,
    onOuterFovChange: (Float) -> Unit,
    onPidKpChange: (Float) -> Unit,
    onPidKdChange: (Float) -> Unit,
    onImportModelUri: (Uri) -> Unit,
    modelImportMessage: String? = null,
    onToggleStreamerMode: (Boolean) -> Unit,
    onToggleTouchAreaRing: (Boolean) -> Unit,
    onToggleRoiSquare: (Boolean) -> Unit,
    onSelectFollowMode: (FollowMode) -> Unit,
    onSelectAimLockPreset: (AimLockPreset) -> Unit,
    onToggleTrickShotMode: (Boolean) -> Unit,
    onToggleRapidRunOutMode: (Boolean) -> Unit,
    onMinAutoShootProbChange: (Int) -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAdvanced by remember { mutableStateOf(false) }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onImportModelUri(uri)
    }
    val visionProbe = remember(preferences.visionBackend, preferences.importedModelName) {
        VisionBackendEngine.probe(context, preferences.visionBackend, preferences.importedModelName)
    }
    val touchProbe = remember(preferences.touchBackend) {
        TouchInjector.probe(context, preferences.touchBackend)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // Presets at top
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Quick Presets",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "One-tap balance between firing speed and safety checks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SettingsPreset.entries.forEach { preset ->
                        val isMatch = preferences.respectTurnDetection == preset.respectTurnDetection &&
                            preferences.matchPreExistingLine == preset.matchPreExistingLine &&
                            preferences.minAutoShootProbPercent == preset.minAutoShootProbPercent
                        FilterChip(
                            selected = isMatch,
                            onClick = { onApplyPreset(preset) },
                            label = { Text(preset.label) },
                            modifier = Modifier.testTag("settings_preset_${preset.name.lowercase()}"),
                        )
                    }
                }
                OutlinedButton(
                    onClick = onResetToRecommended,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("reset_to_recommended_button"),
                ) {
                    Text("Reset to recommended")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            // Everyday Quick Actions
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onOpenPowerCalibration,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("open_power_calibration_button"),
                ) {
                    val label = if (preferences.powerCurve != null) {
                        "Power Calibration (Saved)"
                    } else {
                        "Calibrate Shot Power"
                    }
                    Text(label)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_open_diagnostics_button"),
                    ) {
                        Text("Diagnostics")
                    }
                    OutlinedButton(
                        onClick = onRerunSetupWizard,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("settings_rerun_wizard_button"),
                    ) {
                        Text("Setup Guide")
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

            // Expandable Advanced Section (collapsed by default)
            OutlinedButton(
                onClick = { showAdvanced = !showAdvanced },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("toggle_advanced_settings_button"),
            ) {
                Text(
                    text = if (showAdvanced) "Hide Advanced Settings" else "Advanced Settings",
                    fontWeight = FontWeight.SemiBold,
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // === AIMING ===
                    GroupHeader("Aiming")
                    SettingSwitchRow(
                        title = "Extend Pre-Existing Line",
                        subtitle = "Only fire when the game's own white aim line is clearly visible.",
                        checked = preferences.matchPreExistingLine,
                        onCheckedChange = onToggleMatchPreExistingLine,
                        tag = "sheet_toggle_match_line",
                    )
                    SettingSwitchRow(
                        title = "Extended Lines",
                        subtitle = "Stretch aim and bank lines all the way to the opposite rail.",
                        checked = preferences.extendedLines,
                        onCheckedChange = onToggleExtendedLines,
                        tag = "sheet_toggle_extended_lines",
                    )
                    SettingSwitchRow(
                        title = "Cushion Shots",
                        subtitle = "Include 1-rail and 2-rail banks when planning shots.",
                        checked = preferences.cushionShots,
                        onCheckedChange = onToggleCushionShots,
                        tag = "sheet_toggle_cushion_shots",
                    )
                    SettingSwitchRow(
                        title = "Combo Shots",
                        subtitle = "Look for shots that bump one ball into another ball to pot it.",
                        checked = preferences.comboShots,
                        onCheckedChange = onToggleComboShots,
                        tag = "sheet_toggle_combo_shots",
                    )
                    SettingSwitchRow(
                        title = "Cue Deflection Guide",
                        subtitle = "Draw where the cue ball rolls after hitting the object ball.",
                        checked = preferences.showDeflectionPath,
                        onCheckedChange = onToggleDeflection,
                        tag = "sheet_toggle_deflection_path",
                    )
                    SettingSliderRow(
                        title = "Draw / Follow Spin",
                        explanation = "Shift aim for backspin or topspin you put on the cue ball.",
                        valueLabel = "${(preferences.spinConfig.verticalSpin * 100).roundToInt()}%",
                        value = preferences.spinConfig.verticalSpin,
                        valueRange = -1f..1f,
                        onValueChange = { onSpinChange(it, preferences.spinConfig.sideEnglish) },
                        tag = "vertical_spin_slider",
                    )
                    SettingSliderRow(
                        title = "Left / Right Side Spin",
                        explanation = "Adjust bank and throw angles for left or right English.",
                        valueLabel = "${(preferences.spinConfig.sideEnglish * 100).roundToInt()}%",
                        value = preferences.spinConfig.sideEnglish,
                        valueRange = -1f..1f,
                        onValueChange = { onSpinChange(preferences.spinConfig.verticalSpin, it) },
                        tag = "side_english_slider",
                    )
                    if (!preferences.spinConfig.isNeutral) {
                        TextButton(
                            onClick = { onSpinChange(0f, 0f) },
                            modifier = Modifier.testTag("reset_spin_button"),
                        ) {
                            Text("Reset spin to center")
                        }
                    }
                    Text("Aim Switch Preset", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "How tightly the aim locks before switching to a better shot.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AimLockPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = preferences.aimLockPreset == preset,
                                onClick = { onSelectAimLockPreset(preset) },
                                label = { Text(preset.label) },
                                modifier = Modifier.testTag("aim_preset_${preset.name.lowercase()}"),
                            )
                        }
                    }
                    Text("On-Target Follow Mode", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Controls how smoothly steering slows down right near the target line.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FollowMode.entries.forEach { fm ->
                            FilterChip(
                                selected = preferences.followMode == fm,
                                onClick = { onSelectFollowMode(fm) },
                                label = { Text(fm.label) },
                                modifier = Modifier.testTag("follow_mode_${fm.name.lowercase()}"),
                            )
                        }
                    }
                    SettingSliderRow(
                        title = "Steering Strength (Kp)",
                        explanation = "Higher values turn the cue faster; lower values stay steadier.",
                        valueLabel = "${"%.2f".format(preferences.pidKp)}",
                        value = preferences.pidKp,
                        valueRange = 0.15f..1.45f,
                        onValueChange = onPidKpChange,
                        tag = "pid_kp_slider",
                    )
                    SettingSliderRow(
                        title = "Steering Brake (Kd)",
                        explanation = "Higher values stop the cue from overshooting the target line.",
                        valueLabel = "${"%.2f".format(preferences.pidKd)}",
                        value = preferences.pidKd,
                        valueRange = 0f..0.65f,
                        onValueChange = onPidKdChange,
                        tag = "pid_kd_slider",
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // === SHOOTING ===
                    GroupHeader("Shooting")
                    Text("Power Bar Location", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Pick Left Bar for 8 Ball Pool so pulling never bumps your aim.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AutoShootMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.autoShootMode == mode,
                                onClick = { onSelectAutoShootMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("autoshoot_mode_${mode.name.lowercase()}"),
                            )
                        }
                    }
                    if (preferences.useCustomPowerBar) {
                        TextButton(
                            onClick = onResetCustomPowerBar,
                            modifier = Modifier.testTag("reset_power_bar_button"),
                        ) {
                            Text("Reset custom power bar position")
                        }
                    }
                    SettingSwitchRow(
                        title = "Align Aim Before Pull",
                        subtitle = "Tap the target line before pulling back if no aim line is synced.",
                        checked = preferences.autoAlignBeforeShoot,
                        onCheckedChange = onToggleAutoAlignBeforeShoot,
                        tag = "sheet_toggle_auto_align",
                    )
                    SettingSwitchRow(
                        title = "Auto-Fire When Ready",
                        subtitle = "Automatically shoot once balls stop and a clean shot is lined up.",
                        checked = preferences.autoFireWhenReady,
                        onCheckedChange = onToggleAutoFireWhenReady,
                        tag = "sheet_toggle_auto_fire",
                    )
                    SettingSwitchRow(
                        title = "Respect Turn Detection",
                        subtitle = "Pause shooting when it looks like the opponent's turn.",
                        checked = preferences.respectTurnDetection,
                        onCheckedChange = onToggleRespectTurnDetection,
                        tag = "sheet_toggle_respect_turn",
                    )
                    SettingSwitchRow(
                        title = "Auto-Handle Ball-in-Hand",
                        subtitle = "Drag the cue ball to the best open spot before taking the shot.",
                        checked = preferences.autoHandleBallInHand,
                        onCheckedChange = onToggleAutoHandleBallInHand,
                        tag = "sheet_toggle_auto_bih",
                    )
                    SettingSwitchRow(
                        title = "Rapid Run-Out Mode",
                        subtitle = "Wait less time between balls stopping and firing the next shot.",
                        checked = preferences.rapidRunOutMode,
                        onCheckedChange = onToggleRapidRunOutMode,
                        tag = "sheet_toggle_rapid_runout",
                    )
                    SettingSwitchRow(
                        title = "Trick Shot Mode",
                        subtitle = "Prefer bank, kick, and combo shots over simple straight shots.",
                        checked = preferences.trickShotMode,
                        onCheckedChange = onToggleTrickShotMode,
                        tag = "sheet_toggle_trick_shot",
                    )
                    SettingSliderRow(
                        title = "Minimum Shot Odds",
                        explanation = "Skip auto-shooting if the chance of making a shot is below this.",
                        valueLabel = "${preferences.minAutoShootProbPercent}%",
                        value = preferences.minAutoShootProbPercent.toFloat(),
                        valueRange = 5f..85f,
                        onValueChange = { onMinAutoShootProbChange(it.roundToInt()) },
                        tag = "min_auto_prob_slider",
                    )
                    SettingSliderRow(
                        title = "Pull Power Scale",
                        explanation = "Multiply every shot pull length if shots come up short or too hard.",
                        valueLabel = "${(preferences.autoShootPowerScale * 100).roundToInt()}%",
                        value = preferences.autoShootPowerScale,
                        valueRange = 0.6f..1.4f,
                        onValueChange = onAutoShootPowerScaleChange,
                        tag = "autoshoot_power_scale_slider",
                    )
                    Text("Touch Helper Backend", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = touchProbe.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (touchProbe.ready && touchProbe.effective == touchProbe.requested) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            GhostAmber
                        },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TouchBackend.entries.forEach { backend ->
                            FilterChip(
                                selected = preferences.touchBackend == backend,
                                onClick = { onSelectTouchBackend(backend) },
                                label = { Text(backend.label) },
                                modifier = Modifier.testTag("touch_backend_${backend.name.lowercase()}"),
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // === DETECTION ===
                    GroupHeader("Detection")
                    Text("Table Felt Color", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Matches the felt color so balls stand out clearly from the cloth.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FeltPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = preferences.feltPreset == preset,
                                onClick = { onSelectFeltPreset(preset) },
                                label = { Text(preset.label) },
                                modifier = Modifier.testTag("felt_preset_${preset.name.lowercase()}"),
                            )
                        }
                    }
                    SettingSliderRow(
                        title = "Ball Detection Sensitivity",
                        explanation = "Raise if real balls are missed; lower if shadows look like balls.",
                        valueLabel = "${(preferences.detectionSensitivity * 100).roundToInt()}%",
                        value = preferences.detectionSensitivity,
                        valueRange = 0.25f..0.95f,
                        onValueChange = onSensitivityChange,
                        tag = "cv_sensitivity_slider",
                    )
                    Text("Vision Backend", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = visionProbe.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (visionProbe.effective == visionProbe.requested) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            GhostAmber
                        },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VisionBackend.entries.forEach { backend ->
                            FilterChip(
                                selected = preferences.visionBackend == backend,
                                onClick = { onSelectVisionBackend(backend) },
                                label = { Text(backend.label) },
                                modifier = Modifier.testTag("vision_backend_${backend.name.lowercase()}"),
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("import_model_button"),
                    ) {
                        Text(
                            if (preferences.importedModelName.isBlank()) {
                                "Import Model (.param / .bin / .tflite)"
                            } else {
                                "Model: ${preferences.importedModelName}"
                            },
                        )
                    }
                    modelImportMessage?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // === OVERLAY LOOK ===
                    GroupHeader("Overlay Look")
                    Text("Render Mode", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Choose between the modern TextureView HUD or classic vector lines.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OverlayRenderMode.entries.forEach { mode ->
                            FilterChip(
                                selected = preferences.overlayRenderMode == mode,
                                onClick = { onSelectOverlayRenderMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("render_mode_${mode.name.lowercase()}"),
                            )
                        }
                    }
                    SettingSwitchRow(
                        title = "Dual Field-of-View Cones",
                        subtitle = "Show tight inner precision cone and wider outer watch cone.",
                        checked = preferences.showDualFov,
                        onCheckedChange = onToggleDualFov,
                        tag = "sheet_toggle_dual_fov",
                    )
                    SettingSwitchRow(
                        title = "Monospace Readouts",
                        subtitle = "Show FPS, delay, learned aim gain, and cut angle over the table.",
                        checked = preferences.showReadouts,
                        onCheckedChange = onToggleReadouts,
                        tag = "sheet_toggle_readouts",
                    )
                    SettingSwitchRow(
                        title = "Outer Capture ROI Border",
                        subtitle = "Outline the table capture box so ball detection ignores the frame.",
                        checked = preferences.showRoiSquare,
                        onCheckedChange = onToggleRoiSquare,
                        tag = "sheet_toggle_roi_square",
                    )
                    SettingSwitchRow(
                        title = "Touch-Area Ring",
                        subtitle = "Highlight where the auto-touch finger drags so hands stay clear.",
                        checked = preferences.showTouchAreaRing,
                        onCheckedChange = onToggleTouchAreaRing,
                        tag = "sheet_toggle_touch_ring",
                    )
                    SettingSwitchRow(
                        title = "Streamer Mode",
                        subtitle = "Hide all drawn lines over the game while tracking keeps running.",
                        checked = preferences.streamerMode,
                        onCheckedChange = onToggleStreamerMode,
                        tag = "sheet_toggle_streamer_mode",
                    )
                    SettingSliderRow(
                        title = "Inner FOV Cone",
                        explanation = "Narrow angle around your aim line treated as precision-aligned.",
                        valueLabel = "${preferences.innerFovDeg.roundToInt()}°",
                        value = preferences.innerFovDeg,
                        valueRange = 2f..18f,
                        onValueChange = onInnerFovChange,
                        tag = "inner_fov_slider",
                    )
                    SettingSliderRow(
                        title = "Outer FOV Cone",
                        explanation = "Wide angle around your aim line used to spot nearby shots.",
                        valueLabel = "${preferences.outerFovDeg.roundToInt()}°",
                        value = preferences.outerFovDeg,
                        valueRange = 8f..45f,
                        onValueChange = onOuterFovChange,
                        tag = "outer_fov_slider",
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

                    // === DIAGNOSTICS ===
                    GroupHeader("Diagnostics")
                    SettingSwitchRow(
                        title = "Show Gate Checklist on Overlay",
                        subtitle = "Display the green/red shot checklist bar under the floating pill.",
                        checked = preferences.showGateChecklistOverlay,
                        onCheckedChange = onToggleShowGateChecklistOverlay,
                        tag = "sheet_toggle_gate_checklist",
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun GroupHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag),
        )
    }
}

@Composable
private fun SettingSliderRow(
    title: String,
    explanation: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    tag: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        Text(
            text = explanation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.testTag(tag),
        )
    }
}
