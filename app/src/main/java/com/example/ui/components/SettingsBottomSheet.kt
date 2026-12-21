package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AimLockPreset
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.FollowMode
import com.example.model.OverlayRenderMode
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
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Table Felt Color Calibration",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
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
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Detection Sensitivity",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "${(preferences.detectionSensitivity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Slider(
                    value = preferences.detectionSensitivity,
                    onValueChange = onSensitivityChange,
                    valueRange = 0.25f..0.95f,
                    modifier = Modifier.testTag("cv_sensitivity_slider"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            SettingSwitchRow(
                title = "Extend Pre-Existing Line",
                subtitle = "Detect the game's live aim line and extend it without locking",
                checked = preferences.matchPreExistingLine,
                onCheckedChange = onToggleMatchPreExistingLine,
                tag = "sheet_toggle_match_line",
            )

            SettingSwitchRow(
                title = "Extended Lines",
                subtitle = "Extend cue aim & deflection lines all the way to cushions",
                checked = preferences.extendedLines,
                onCheckedChange = onToggleExtendedLines,
                tag = "sheet_toggle_extended_lines",
            )

            SettingSwitchRow(
                title = "Cushion Shots",
                subtitle = "Solve 1-rail and 2-rail banks plus cushion reflection lines",
                checked = preferences.cushionShots,
                onCheckedChange = onToggleCushionShots,
                tag = "sheet_toggle_cushion_shots",
            )

            SettingSwitchRow(
                title = "Combo Shots",
                subtitle = "Chain secondary object ball caroms into pockets",
                checked = preferences.comboShots,
                onCheckedChange = onToggleComboShots,
                tag = "sheet_toggle_combo_shots",
            )

            SettingSwitchRow(
                title = "Cue Deflection Guide",
                subtitle = "Show cue-ball tangent carom line after object contact",
                checked = preferences.showDeflectionPath,
                onCheckedChange = onToggleDeflection,
                tag = "sheet_toggle_deflection_path",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Spin Compensation (English)",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!preferences.spinConfig.isNeutral) {
                        TextButton(
                            onClick = { onSpinChange(0f, 0f) },
                            modifier = Modifier.testTag("reset_spin_button"),
                        ) {
                            Text("Reset")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Draw / Follow",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${(preferences.spinConfig.verticalSpin * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Slider(
                    value = preferences.spinConfig.verticalSpin,
                    onValueChange = { onSpinChange(it, preferences.spinConfig.sideEnglish) },
                    valueRange = -1f..1f,
                    modifier = Modifier.testTag("vertical_spin_slider"),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Left / Right Side Spin",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${(preferences.spinConfig.sideEnglish * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Slider(
                    value = preferences.spinConfig.sideEnglish,
                    onValueChange = { onSpinChange(preferences.spinConfig.verticalSpin, it) },
                    valueRange = -1f..1f,
                    modifier = Modifier.testTag("side_english_slider"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Auto-Shoot Gesture Calibration",
                    style = MaterialTheme.typography.titleMedium,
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
                SettingSwitchRow(
                    title = "Align Aim Before Pull",
                    subtitle = "Tap target line before pulling back if no aim line is synced",
                    checked = preferences.autoAlignBeforeShoot,
                    onCheckedChange = onToggleAutoAlignBeforeShoot,
                    tag = "sheet_toggle_auto_align",
                )
                SettingSwitchRow(
                    title = "Auto-Fire When Turn Ready",
                    subtitle = "Automatically aim at ghost ball and pull cue back 1.0s after balls stop",
                    checked = preferences.autoFireWhenReady,
                    onCheckedChange = onToggleAutoFireWhenReady,
                    tag = "sheet_toggle_auto_fire",
                )
                SettingSwitchRow(
                    title = "Respect Turn Detection",
                    subtitle = "Pause auto-shoot during opponent turn or opponent Ball-in-Hand",
                    checked = preferences.respectTurnDetection,
                    onCheckedChange = onToggleRespectTurnDetection,
                    tag = "sheet_toggle_respect_turn",
                )
                SettingSwitchRow(
                    title = "Auto-Handle Ball-in-Hand",
                    subtitle = "Automatically place cue ball on the highest-percentage spot before shooting",
                    checked = preferences.autoHandleBallInHand,
                    onCheckedChange = onToggleAutoHandleBallInHand,
                    tag = "sheet_toggle_auto_bih",
                )
                SettingSwitchRow(
                    title = "Rapid Run-Out Mode",
                    subtitle = "Faster 550ms settle, tighter 6-pass lock, and brisk straight pullback",
                    checked = preferences.rapidRunOutMode,
                    onCheckedChange = onToggleRapidRunOutMode,
                    tag = "sheet_toggle_rapid_runout",
                )
                SettingSwitchRow(
                    title = "Trick Shot Mode",
                    subtitle = "Prioritize 1-rail/2-rail banks, 1-rail kicks, and combo shots",
                    checked = preferences.trickShotMode,
                    onCheckedChange = onToggleTrickShotMode,
                    tag = "sheet_toggle_trick_shot",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Min Auto-Fire Confidence",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${preferences.minAutoShootProbPercent}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Slider(
                    value = preferences.minAutoShootProbPercent.toFloat(),
                    onValueChange = { onMinAutoShootProbChange(it.roundToInt()) },
                    valueRange = 15f..75f,
                    modifier = Modifier.testTag("min_auto_prob_slider"),
                )
                if (preferences.useCustomPowerBar) {
                    TextButton(
                        onClick = onResetCustomPowerBar,
                        modifier = Modifier.testTag("reset_power_bar_button"),
                    ) {
                        Text("Reset Power Bar Position")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Pull Power Scale",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${(preferences.autoShootPowerScale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                Slider(
                    value = preferences.autoShootPowerScale,
                    onValueChange = onAutoShootPowerScaleChange,
                    valueRange = 0.6f..1.4f,
                    modifier = Modifier.testTag("autoshoot_power_scale_slider"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Vision Backend (Sees With)",
                    style = MaterialTheme.typography.titleMedium,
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
                Text(
                    text = visionProbe.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (visionProbe.effective == visionProbe.requested) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        GhostAmber
                    },
                )
                OutlinedButton(
                    onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.testTag("import_model_button"),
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
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Touch Helper (Touches With)",
                    style = MaterialTheme.typography.titleMedium,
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
                Text(
                    text = touchProbe.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (touchProbe.ready && touchProbe.effective == touchProbe.requested) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        GhostAmber
                    },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "HUD Renderer (Draws With)",
                    style = MaterialTheme.typography.titleMedium,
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
                    subtitle = "Inner precision pot cone + outer deflection watch cone",
                    checked = preferences.showDualFov,
                    onCheckedChange = onToggleDualFov,
                    tag = "sheet_toggle_dual_fov",
                )
                SettingSwitchRow(
                    title = "Monospace Readouts",
                    subtitle = "Live FPS, age ms, learned gain/delay, cut angle & thermal",
                    checked = preferences.showReadouts,
                    onCheckedChange = onToggleReadouts,
                    tag = "sheet_toggle_readouts",
                )
                SettingSwitchRow(
                    title = "Outer Capture ROI Border",
                    subtitle = "Draw blue capture border outside table bounds so detector ignores it",
                    checked = preferences.showRoiSquare,
                    onCheckedChange = onToggleRoiSquare,
                    tag = "sheet_toggle_roi_square",
                )
                SettingSwitchRow(
                    title = "Touch-Area Ring",
                    subtitle = "Show where the extra virtual finger operates so thumbs stay clear",
                    checked = preferences.showTouchAreaRing,
                    onCheckedChange = onToggleTouchAreaRing,
                    tag = "sheet_toggle_touch_ring",
                )
                SettingSwitchRow(
                    title = "Streamer Mode",
                    subtitle = "Draw nothing over the game while tracking & control stay active",
                    checked = preferences.streamerMode,
                    onCheckedChange = onToggleStreamerMode,
                    tag = "sheet_toggle_streamer_mode",
                )
                Text("Aim Switch Preset", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Text("On-Target Follow Mode", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Inner FOV Cone", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${preferences.innerFovDeg.roundToInt()}°", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                Slider(
                    value = preferences.innerFovDeg,
                    onValueChange = onInnerFovChange,
                    valueRange = 2f..18f,
                    modifier = Modifier.testTag("inner_fov_slider"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Outer FOV Cone", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${preferences.outerFovDeg.roundToInt()}°", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                Slider(
                    value = preferences.outerFovDeg,
                    onValueChange = onOuterFovChange,
                    valueRange = 8f..45f,
                    modifier = Modifier.testTag("outer_fov_slider"),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Feedback Controller (Aims With)",
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Proportional Gain (Kp)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${"%.2f".format(preferences.pidKp)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                Slider(
                    value = preferences.pidKp,
                    onValueChange = onPidKpChange,
                    valueRange = 0.15f..1.45f,
                    modifier = Modifier.testTag("pid_kp_slider"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Derivative Damping (Kd)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${"%.2f".format(preferences.pidKd)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                }
                Slider(
                    value = preferences.pidKd,
                    onValueChange = onPidKdChange,
                    valueRange = 0f..0.65f,
                    modifier = Modifier.testTag("pid_kd_slider"),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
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
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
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
