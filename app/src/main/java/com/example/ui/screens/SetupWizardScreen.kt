package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.AppPreferences

@Composable
fun SetupWizardScreen(
    prefs: AppPreferences,
    hasOverlayPermission: Boolean,
    hasAccessibilityPermission: Boolean,
    isOverlayRunning: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartOverlay: () -> Unit,
    onOpenPowerCalibration: () -> Unit,
    onCompleteSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val step1Done = hasOverlayPermission
    val step2Done = hasAccessibilityPermission
    val step3Done = isOverlayRunning
    val step4Done = prefs.hasSavedCalibration
    val step5Done = prefs.powerCurve != null

    val completedCount = listOf(step1Done, step2Done, step3Done, step4Done, step5Done).count { it }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "CueSight Setup",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Finish these quick steps ($completedCount of 5 done) so Auto Shot works on your phone.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        WizardStepCard(
            number = 1,
            title = "Draw over other apps",
            detail = "Lets CueSight float the aiming lines and button on top of your pool game.",
            done = step1Done,
            actionLabel = if (step1Done) "Done" else "Allow Overlay",
            enabled = !step1Done,
            testTag = "wizard_step_overlay",
            onClick = onRequestOverlayPermission,
        )

        WizardStepCard(
            number = 2,
            title = "Turn on Accessibility",
            detail = "Lets CueSight aim the cue and pull back the shot bar for you.",
            done = step2Done,
            actionLabel = if (step2Done) "Done" else "Open Accessibility",
            enabled = !step2Done,
            testTag = "wizard_step_accessibility",
            onClick = onOpenAccessibilitySettings,
        )

        WizardStepCard(
            number = 3,
            title = "Start screen capture",
            detail = "Lets CueSight see the table, balls, and pockets in real time.",
            done = step3Done,
            actionLabel = if (step3Done) "Running" else "Start Overlay",
            enabled = step1Done && !step3Done,
            testTag = "wizard_step_capture",
            onClick = onStartOverlay,
        )

        // Step 4 with visual corner diagram
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (step4Done) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            ),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StepBadge(number = 4, done = step4Done)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Calibrate the 4 table corners",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "In your game, tap Recal on the floating bar and drag corners 1–4 to the inside of the felt.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                CornerGuideDiagram()
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onStartOverlay,
                        enabled = step1Done,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("wizard_step_calibrate"),
                    ) {
                        Text(if (step4Done) "Looks good" else "Open Overlay")
                    }
                }
            }
        }

        WizardStepCard(
            number = 5,
            title = "Test shot & power calibration",
            detail = "Take 3 quick practice shots (25%, 50%, 75%) so power matches your game.",
            done = step5Done,
            actionLabel = if (step5Done) "Calibrated" else "Calibrate Power",
            enabled = true,
            testTag = "wizard_step_power",
            onClick = onOpenPowerCalibration,
        )

        Spacer(Modifier.height(6.dp))

        Button(
            onClick = onCompleteSetup,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .testTag("wizard_finish_button"),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
            ),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (step1Done && step2Done) "Finish Setup" else "Skip for now & Open Home",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun WizardStepCard(
    number: Int,
    title: String,
    detail: String,
    done: Boolean,
    actionLabel: String,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (done) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StepBadge(number = number, done = done)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (done) {
                OutlinedButton(
                    onClick = onClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag(testTag),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(actionLabel)
                }
            } else {
                Button(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag(testTag),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun StepBadge(number: Int, done: Boolean) {
    val bg = if (done) Color(0xFF1CE8B5) else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (done) Color(0xFF071A14) else MaterialTheme.colorScheme.onSurface
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(bg),
    ) {
        if (done) {
            Icon(Icons.Default.Check, contentDescription = "Completed", tint = fg, modifier = Modifier.size(20.dp))
        } else {
            Text(
                text = number.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = fg,
            )
        }
    }
}

@Composable
private fun CornerGuideDiagram() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF0E2920)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(18.dp)) {
            val w = size.width
            val h = size.height
            drawRect(
                color = Color(0xFF1CE8B5),
                topLeft = Offset.Zero,
                size = size,
                style = Stroke(width = 3f),
            )
            listOf(
                Offset(0f, 0f),
                Offset(w, 0f),
                Offset(w, h),
                Offset(0f, h),
            ).forEach { pt ->
                drawCircle(color = Color(0xFF1CE8B5), radius = 10f, center = pt)
                drawCircle(color = Color(0xFF0A1412), radius = 4f, center = pt)
            }
        }
        Text(
            text = "1 (TL)  ·  2 (TR)  ·  3 (BR)  ·  4 (BL)",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Color(0xFFD8FFF3),
        )
    }
}
