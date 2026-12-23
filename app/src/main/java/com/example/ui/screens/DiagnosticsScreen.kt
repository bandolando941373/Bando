package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AbortLogRepository
import com.example.model.PocketSource
import com.example.model.ShotGateChecklist
import com.example.model.TableSpec
import com.example.model.VisionFrameResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsBottomSheet(
    checklist: ShotGateChecklist,
    latestResult: VisionFrameResult?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val abortEntries by AbortLogRepository.entries.collectAsStateWithLifecycle()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Diagnostics",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("diagnostics_close_btn")) {
                    Icon(Icons.Default.Close, contentDescription = "Close diagnostics")
                }
            }

            // Current blocking reason banner
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (checklist.allPassed) {
                        Color(0xFF12362B)
                    } else {
                        Color(0xFF3E1E1E)
                    },
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = checklist.blockingReason,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (checklist.allPassed) Color(0xFF3DDC84) else Color(0xFFFFB4B4),
                    )
                    checklist.lastAbortReason?.let { lastAbort ->
                        Text(
                            text = "Last abort: $lastAbort",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFFFD8A8),
                        )
                    }
                    checklist.aspectWarning?.let { warn ->
                        Text(
                            text = warn,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFFFD8A8),
                        )
                    }
                }
            }

            // 9 Gate Checklist
            Text("Shot Gates", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GateRow("Turn OK", checklist.turnOk)
                    GateRow("Balls stopped", checklist.ballsStopped)
                    GateRow("Table locked", checklist.tableLocked)
                    GateRow("Cue ball found", checklist.cueFound)
                    GateRow("Shot found", checklist.shotFound)
                    GateRow("Probability OK", checklist.probabilityOk)
                    GateRow("Aim line seen", checklist.aimLineSeen)
                    GateRow("Aim verified", checklist.aimVerified)
                    GateRow("Accessibility on", checklist.accessibilityOn)
                }
            }

            // Ball radius & Pocket source metrics
            Text("Table Measurements", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val geom = latestResult?.geometry
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val radiusText = if (geom != null && geom.radiusMeasured) {
                        "${"%.4f".format(geom.ballRadius)} (${geom.radiusSampleCount} frames)"
                    } else {
                        "Fallback ${TableSpec.BALL_RADIUS} (cue not measured yet)"
                    }
                    MetricLine("Ball radius", radiusText)
                    val pxText = latestResult?.measuredRadiusPx?.let { "${"%.1f".format(it)} px" } ?: "—"
                    MetricLine("Cue radius (px)", pxText)
                    MetricLine("Calibration valid", if (geom?.calibrationInvalid == true) "NO — recalibrate" else "Yes")
                    MetricLine(
                        "Last shot aim error",
                        checklist.lastAbortAimErrorDeg?.let { "${"%.1f".format(it)}°" } ?: "—",
                    )
                    if (geom != null) {
                        val detectedCount = geom.detectedPocketCount()
                        MetricLine("Detected pockets", "$detectedCount of 6")
                        Spacer(Modifier.height(4.dp))
                        geom.pockets().forEach { pocket ->
                            val srcLabel = if (pocket.source == PocketSource.DETECTED) {
                                "Detected (${(pocket.confidence * 100).toInt()}%)"
                            } else {
                                "Default fallback"
                            }
                            MetricLine(pocket.label, srcLabel)
                        }
                    }
                }
            }

            // Abort log with Copy & Share
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Abort Log (${abortEntries.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { AbortLogRepository.clear() },
                    enabled = abortEntries.isNotEmpty(),
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val text = AbortLogRepository.formatAsText()
                        val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clip.setPrimaryClip(ClipData.newPlainText("CueSight Abort Log", text))
                        Toast.makeText(context, "Abort log copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("copy_abort_log_button"),
                ) {
                    Text("Copy Log")
                }
                OutlinedButton(
                    onClick = {
                        val text = AbortLogRepository.formatAsText()
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "CueSight Abort Log")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Share Abort Log"))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("share_abort_log_button"),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share")
                }
            }

            if (abortEntries.isEmpty()) {
                Text(
                    text = "No aborts recorded yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        abortEntries.take(25).forEach { entry ->
                            Column {
                                Text(
                                    text = "${fmt.format(Date(entry.timestampMs))} · ${entry.reason}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = entry.gateSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GateRow(label: String, passed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(if (passed) Color(0xFF3DDC84) else Color(0xFFFF6666)),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (passed) "PASS" else "BLOCK",
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = if (passed) Color(0xFF3DDC84) else Color(0xFFFF8888),
        )
    }
}

@Composable
private fun MetricLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }
}
