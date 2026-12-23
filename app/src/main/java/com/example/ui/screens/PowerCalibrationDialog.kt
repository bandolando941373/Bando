package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.PowerCalibrationCurve
import com.example.model.PowerCalibrationPoint

@Composable
fun PowerCalibrationDialog(
    currentCurve: PowerCalibrationCurve?,
    onSaveCurve: (PowerCalibrationCurve?) -> Unit,
    onDismiss: () -> Unit,
) {
    var travel25 by remember { mutableStateOf("0.45") }
    var travel50 by remember { mutableStateOf("1.05") }
    var travel75 by remember { mutableStateOf("1.75") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Power Calibration",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Open a practice table, shoot straight down the table at 25%, 50%, and 75% power, and enter how many table heights (short-side lengths) the cue ball traveled.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (currentCurve != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "Saved curve (${currentCurve.sampleCount} shots)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "power = ${"%.1f".format(currentCurve.intercept)} + ${"%.1f".format(currentCurve.slope)} × dist",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = travel25,
                    onValueChange = { travel25 = it; errorMsg = null },
                    label = { Text("25% shot cue travel (table widths)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pwr_cal_25"),
                )
                OutlinedTextField(
                    value = travel50,
                    onValueChange = { travel50 = it; errorMsg = null },
                    label = { Text("50% shot cue travel (table widths)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pwr_cal_50"),
                )
                OutlinedTextField(
                    value = travel75,
                    onValueChange = { travel75 = it; errorMsg = null },
                    label = { Text("75% shot cue travel (table widths)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pwr_cal_75"),
                )
                errorMsg?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (currentCurve != null) {
                    TextButton(
                        onClick = {
                            onSaveCurve(null)
                            onDismiss()
                        },
                        modifier = Modifier.testTag("pwr_cal_reset"),
                    ) {
                        Text("Clear saved curve")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val points = buildList {
                        travel25.toFloatOrNull()?.let { add(PowerCalibrationPoint(25, it)) }
                        travel50.toFloatOrNull()?.let { add(PowerCalibrationPoint(50, it)) }
                        travel75.toFloatOrNull()?.let { add(PowerCalibrationPoint(75, it)) }
                    }
                    val fitted = PowerCalibrationCurve.fit(points)
                    if (fitted == null) {
                        errorMsg = "Enter at least 2 increasing distances (e.g. 0.45, 1.05, 1.75)."
                    } else {
                        onSaveCurve(fitted)
                        onDismiss()
                    }
                },
                modifier = Modifier.height(48.dp).testTag("pwr_cal_save"),
            ) {
                Text("Save Curve")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.height(48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}
