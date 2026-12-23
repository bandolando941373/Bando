package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.accessibility.CueSightAccessibilityService
import com.example.model.OperatingMode
import com.example.overlay.PoolOverlayService
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GhostAmber
import com.example.ui.theme.HazardCoral
import com.example.ui.theme.LaserCyan
import com.example.viewmodel.CueSightViewModel

@Composable
fun OverlayHubScreen(
    viewModel: CueSightViewModel,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenPowerCalibration: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val overlayRunning by PoolOverlayService.isRunning.collectAsStateWithLifecycle()
    val overlayStatus by PoolOverlayService.statusMessage.collectAsStateWithLifecycle()
    val gateChecklist by PoolOverlayService.gateChecklist.collectAsStateWithLifecycle()
    val latestVision by PoolOverlayService.latestResult.collectAsStateWithLifecycle()
    val accConnected by CueSightAccessibilityService.isConnected.collectAsStateWithLifecycle()

    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasAccessibilityEnabled by remember {
        mutableStateOf(CueSightAccessibilityService.isEnabledInSettings(context))
    }
    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            },
        )
    }
    var launchError by remember { mutableStateOf<String?>(null) }

    val isAccessibilityReady = accConnected || hasAccessibilityEnabled

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
                hasAccessibilityEnabled = CueSightAccessibilityService.isEnabledInSettings(context)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    hasNotificationPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            runCatching {
                val serviceIntent = Intent(context, PoolOverlayService::class.java).apply {
                    putExtra(PoolOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(PoolOverlayService.EXTRA_DATA_INTENT, result.data)
                }
                ContextCompat.startForegroundService(context, serviceIntent)
                launchError = null
            }.onFailure {
                launchError = it.localizedMessage ?: "Failed to start overlay service"
            }
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotificationPermission = granted
        runCatching {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
            launchError = null
        }.onFailure {
            launchError = it.localizedMessage ?: "Screen capture unavailable"
        }
    }

    fun requestOverlayPermission() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }.onFailure {
            launchError = "Open Android Settings > Display over other apps to allow CueSight."
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }.onFailure {
            launchError = "Open Android Settings > Accessibility to turn on CueSight."
        }
    }

    fun startOverlayFlow() {
        launchError = null
        if (!Settings.canDrawOverlays(context)) {
            requestOverlayPermission()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        runCatching {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
        }.onFailure {
            launchError = it.localizedMessage ?: "Screen capture unavailable on this device"
        }
    }

    fun stopOverlay() {
        runCatching {
            context.startService(
                Intent(context, PoolOverlayService::class.java).apply {
                    action = PoolOverlayService.ACTION_STOP
                },
            )
        }
    }

    // First-run 5-step Setup Wizard (never show full controls until setup completes)
    if (!prefs.setupCompleted) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.background,
                            Color(0xFF0A211A),
                            MaterialTheme.colorScheme.background,
                        ),
                    ),
                )
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            SetupWizardScreen(
                prefs = prefs,
                hasOverlayPermission = canDrawOverlays,
                hasAccessibilityPermission = isAccessibilityReady,
                isOverlayRunning = overlayRunning,
                onRequestOverlayPermission = { requestOverlayPermission() },
                onOpenAccessibilitySettings = { openAccessibilitySettings() },
                onStartOverlay = { startOverlayFlow() },
                onOpenPowerCalibration = onOpenPowerCalibration,
                onCompleteSetup = { viewModel.setSetupCompleted(true) },
                modifier = Modifier.widthIn(max = 600.dp),
            )
        }
        return
    }

    // Redesigned Home: 3 big things only — Start/Stop, plain-English Status Card, 3 Mode Buttons
    val statusDotColor: Color
    val statusTitle: String
    val statusDetail: String

    when {
        launchError != null -> {
            statusDotColor = HazardCoral
            statusTitle = "Needs attention"
            statusDetail = launchError ?: "Check permissions and try again."
        }
        gateChecklist.calibrationInvalid || latestVision?.geometry?.calibrationInvalid == true -> {
            statusDotColor = HazardCoral
            statusTitle = "Calibration invalid — recalibrate"
            statusDetail = "Tap Recal on the floating bar and place corners 1–4 so lines do not cross."
        }
        !canDrawOverlays -> {
            statusDotColor = GhostAmber
            statusTitle = "Overlay permission off"
            statusDetail = "Tap Start Overlay below to allow CueSight to draw over your game."
        }
        overlayRunning && !isAccessibilityReady && prefs.operatingMode != OperatingMode.AIM_ONLY -> {
            statusDotColor = GhostAmber
            statusTitle = "Turn on Accessibility to shoot"
            statusDetail = "Lines still draw, but auto-aim and shooting need Accessibility enabled."
        }
        overlayRunning && !gateChecklist.allPassed -> {
            statusDotColor = GhostAmber
            statusTitle = gateChecklist.blockingReason
            statusDetail = gateChecklist.lastAbortReason?.let { "Last abort: $it" }
                ?: gateChecklist.aspectWarning
                ?: overlayStatus
        }
        overlayRunning -> {
            statusDotColor = EmeraldPrimary
            statusTitle = "Ready — ${prefs.operatingMode.label}"
            statusDetail = gateChecklist.aspectWarning ?: overlayStatus
        }
        else -> {
            statusDotColor = LaserCyan
            statusTitle = "Overlay stopped"
            statusDetail = if (prefs.hasSavedCalibration) {
                "Table calibration saved. Tap Start Overlay when you open your game."
            } else {
                "Tap Start Overlay, then tap Recal on the floating bar to mark corners 1–4."
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        Color(0xFF0A211A),
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Compact Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "CueSight",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier.testTag("open_diagnostics_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = "Diagnostics",
                            tint = LaserCyan,
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("overlay_settings_button"),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_tune),
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }

            // 1. Huge Start / Stop Overlay Button
            Button(
                onClick = { if (overlayRunning) stopOverlay() else startOverlayFlow() },
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (overlayRunning) HazardCoral else EmeraldPrimary,
                    contentColor = if (overlayRunning) Color.White else Color(0xFF051812),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .testTag(if (overlayRunning) "stop_overlay_button" else "launch_overlay_button"),
            ) {
                if (overlayRunning) {
                    Icon(
                        painter = painterResource(R.drawable.ic_stop),
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (overlayRunning) "Stop Overlay" else "Start Overlay",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            // 2. Plain-English Status Card with Colored Dot
            Surface(
                onClick = onOpenDiagnostics,
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.5.dp, statusDotColor.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_status_card"),
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = statusTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = statusDetail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Tap for Diagnostics",
                            style = MaterialTheme.typography.labelMedium,
                            color = statusDotColor,
                        )
                    }
                }
            }

            // 3. Three Big Mode Buttons (Aim Only / Auto Shot / Practice)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Mode",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModeChoiceButton(
                    title = "Aim Only",
                    subtitle = "Draw aim lines without taking shots.",
                    selected = prefs.operatingMode == OperatingMode.AIM_ONLY,
                    accent = LaserCyan,
                    testTag = "mode_aim_only_button",
                    onClick = { viewModel.setOperatingMode(OperatingMode.AIM_ONLY) },
                )
                ModeChoiceButton(
                    title = "Auto Shot",
                    subtitle = "Aim and shoot automatically when your turn is ready.",
                    selected = prefs.operatingMode == OperatingMode.AUTO_SHOT,
                    accent = EmeraldPrimary,
                    testTag = "mode_auto_shot_button",
                    onClick = { viewModel.setOperatingMode(OperatingMode.AUTO_SHOT) },
                )
                ModeChoiceButton(
                    title = "Practice",
                    subtitle = "Turn checks off for solo tables and power tuning.",
                    selected = prefs.operatingMode == OperatingMode.PRACTICE,
                    accent = GhostAmber,
                    testTag = "mode_practice_button",
                    onClick = {
                        viewModel.setOperatingMode(OperatingMode.PRACTICE)
                        onOpenPowerCalibration()
                    },
                )
            }

            Spacer(Modifier.weight(1f))

            // Version Footer
            Text(
                text = "CueSight v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp)
                    .testTag("home_version_footer"),
            )
        }
    }
}

@Composable
private fun ModeChoiceButton(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) {
            accent.copy(alpha = 0.16f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) accent else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(if (selected) accent else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (selected) {
                Text(
                    text = "ACTIVE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
        }
    }
}
