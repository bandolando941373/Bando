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
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.accessibility.CueSightAccessibilityService
import com.example.model.BallGroup
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.TurnOwner
import com.example.overlay.PoolOverlayService
import com.example.ui.components.TrajectoryPreviewCard
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.GhostAmber
import com.example.ui.theme.HazardCoral
import com.example.ui.theme.LaserCyan
import androidx.compose.ui.text.font.FontFamily
import com.example.model.AutoShootMode
import com.example.model.OverlayRenderMode
import com.example.nativebridge.NativeBridge
import com.example.touch.TouchInjector
import com.example.viewmodel.CueSightViewModel
import com.example.vision.BallTracker
import com.example.vision.VisionBackendEngine
import kotlin.math.roundToInt

@Composable
fun OverlayHubScreen(
    viewModel: CueSightViewModel,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val overlayRunning by PoolOverlayService.isRunning.collectAsStateWithLifecycle()
    val overlayLocked by PoolOverlayService.isLocked.collectAsStateWithLifecycle()
    val needsRecalibration by PoolOverlayService.needsRecalibration.collectAsStateWithLifecycle()
    val overlayStatus by PoolOverlayService.statusMessage.collectAsStateWithLifecycle()
    val latestVision by PoolOverlayService.latestResult.collectAsStateWithLifecycle()
    val feedbackTelemetry by PoolOverlayService.feedbackTelemetry.collectAsStateWithLifecycle()
    val activePkg by CueSightAccessibilityService.activeForegroundPackage.collectAsStateWithLifecycle()

    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val accConnected by CueSightAccessibilityService.isConnected.collectAsStateWithLifecycle()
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

    val isAutoShootReady = accConnected || hasAccessibilityEnabled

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

    var launchError by remember { mutableStateOf<String?>(null) }

    var pendingRecalibrateAfterLaunch by remember { mutableStateOf(false) }
    var didAutoLaunchThisSession by remember { mutableStateOf(false) }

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
                if (pendingRecalibrateAfterLaunch) {
                    pendingRecalibrateAfterLaunch = false
                    context.startService(
                        Intent(context, PoolOverlayService::class.java).apply {
                            action = PoolOverlayService.ACTION_RECALIBRATE
                        },
                    )
                }
                launchError = null
            }.onFailure {
                pendingRecalibrateAfterLaunch = false
                launchError = it.localizedMessage ?: "Failed to start overlay service"
            }
        } else {
            pendingRecalibrateAfterLaunch = false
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

    fun startOverlayFlow(recalibrateOnStart: Boolean = false) {
        launchError = null
        pendingRecalibrateAfterLaunch = recalibrateOnStart
        if (!Settings.canDrawOverlays(context)) {
            pendingRecalibrateAfterLaunch = false
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
                context.startActivity(intent)
            }.onFailure {
                launchError = "Open Android Settings > Display over other apps to allow CueSight."
            }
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
            pendingRecalibrateAfterLaunch = false
            launchError = it.localizedMessage ?: "Screen capture unavailable on this device"
        }
    }

    // Auto-launch saved calibration on startup with no setup gate once overlay permission & saved profile exist
    LaunchedEffect(prefs.hasSavedCalibration, canDrawOverlays, overlayRunning) {
        if (!didAutoLaunchThisSession &&
            !overlayRunning &&
            canDrawOverlays &&
            prefs.hasSavedCalibration &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission)
        ) {
            didAutoLaunchThisSession = true
            startOverlayFlow(recalibrateOnStart = false)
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
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "CUESIGHT · OFFLINE PRACTICE OVERLAY",
                        style = MaterialTheme.typography.labelSmall,
                        color = LaserCyan,
                    )
                    Text(
                        text = "Overlay & Aim Lines",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("overlay_settings_button"),
                ) {
                    Icon(painterResource(R.drawable.ic_tune), contentDescription = "Calibration settings")
                }
            }

            // Hero Status + Start / Stop / Lock Card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    when {
                        overlayRunning && overlayLocked -> GhostAmber
                        overlayRunning -> EmeraldPrimary
                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
                    },
                ),
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_pool_hero),
                            contentDescription = "Overlay trajectory visualization",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, MaterialTheme.colorScheme.surface),
                                    ),
                                ),
                        )
                        val badgeColor = when {
                            overlayRunning && overlayLocked -> GhostAmber
                            overlayRunning -> EmeraldPrimary
                            else -> LaserCyan
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.Black.copy(alpha = 0.74f),
                            border = BorderStroke(1.dp, badgeColor),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(badgeColor),
                                )
                                Text(
                                    text = when {
                                        overlayRunning && overlayLocked -> "OVERLAY LOCKED"
                                        overlayRunning -> "OVERLAY ACTIVE"
                                        else -> "STANDBY"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = if (overlayRunning) {
                                val ballsCount = latestVision?.balls?.size ?: 0
                                val feltPct = latestVision?.feltCoveragePercent ?: 0
                                val trackedTag = if (latestVision?.isAimLineTracked == true) " · Aim Line Synced" else ""
                                "$overlayStatus · $ballsCount balls · $feltPct% felt$trackedTag"
                            } else {
                                "Automatically tracks your game's table, cue ball, and pre-existing aim line in real time—extending every line and cushion bounce with no lock required."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        val statusError = launchError ?: overlayStatus.takeIf {
                            !overlayRunning && it != "Ready" && it != "Overlay Active"
                        }
                        statusError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = HazardCoral,
                            )
                        }

                        if (overlayRunning) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = {
                                        context.startService(
                                            Intent(context, PoolOverlayService::class.java).apply {
                                                action = PoolOverlayService.ACTION_TOGGLE_LOCK
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .testTag("lock_overlay_button"),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (overlayLocked) GhostAmber else EmeraldPrimary,
                                        contentColor = Color(0xFF061611),
                                    ),
                                ) {
                                    Icon(
                                        painter = painterResource(
                                            if (overlayLocked) R.drawable.ic_lock_open else R.drawable.ic_lock,
                                        ),
                                        contentDescription = null,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (overlayLocked) {
                                            stringResource(R.string.unlock_overlay)
                                        } else {
                                            stringResource(R.string.lock_overlay)
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }

                                Button(
                                    onClick = {
                                        context.startService(
                                            Intent(context, PoolOverlayService::class.java).apply {
                                                action = PoolOverlayService.ACTION_STOP
                                            },
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(50.dp)
                                        .testTag("stop_overlay_button"),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HazardCoral,
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Icon(painterResource(R.drawable.ic_stop), contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.stop_overlay), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        } else {
                            Button(
                                onClick = { startOverlayFlow() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("launch_overlay_button"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EmeraldPrimary,
                                    contentColor = Color(0xFF061611),
                                ),
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.launch_overlay), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // Quick Shoot Setup Card
            val isTableReady = prefs.hasSavedCalibration || latestVision?.isTableLocked == true
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, EmeraldPrimary.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .testTag("quick_shoot_setup_card"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Quick Shoot Setup",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickReadinessChip(
                            label = if (canDrawOverlays) "Overlay ✓" else "Overlay · Tap",
                            ready = canDrawOverlays,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_overlay_chip"),
                            onClick = {
                                if (!canDrawOverlays) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}"),
                                            ),
                                        )
                                    }
                                }
                            },
                        )
                        QuickReadinessChip(
                            label = if (isAutoShootReady) "Auto-Shoot ✓" else "Auto-Shoot · Tap",
                            ready = isAutoShootReady,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_accessibility_chip"),
                            onClick = {
                                if (!isAutoShootReady) {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    }
                                }
                            },
                        )
                        QuickReadinessChip(
                            label = if (isTableReady) "Table Locked" else "Table Auto",
                            ready = isTableReady,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("quick_table_chip"),
                            onClick = {
                                if (overlayRunning) {
                                    context.startService(
                                        Intent(context, PoolOverlayService::class.java).apply {
                                            action = PoolOverlayService.ACTION_RECALIBRATE
                                        },
                                    )
                                }
                            },
                        )
                    }

                    Text(
                        text = "Shoot Mode",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val modeOptions = listOf(
                            AutoShootMode.CUE_PULLBACK to "Pullback",
                            AutoShootMode.POWER_BAR_LEFT to "Left Bar",
                            AutoShootMode.POWER_BAR_RIGHT to "Right Bar",
                        )
                        modeOptions.forEach { (mode, label) ->
                            FilterChip(
                                selected = prefs.autoShootMode == mode,
                                onClick = { viewModel.setAutoShootMode(mode) },
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quick_mode_${mode.name.lowercase()}"),
                            )
                        }
                    }
                    Text(
                        text = "Use Left Bar for 8 Ball Pool so pulling never moves your aim.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

                    Button(
                        onClick = {
                            val enable = !prefs.autoFireWhenReady
                            viewModel.setAutoFireWhenReady(enable)
                            if (enable) {
                                if (overlayRunning) {
                                    context.startService(
                                        Intent(context, PoolOverlayService::class.java).apply {
                                            action = PoolOverlayService.ACTION_AUTO_SHOOT
                                        },
                                    )
                                } else {
                                    startOverlayFlow()
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("auto_shot_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (prefs.autoFireWhenReady) HazardCoral else EmeraldPrimary,
                            contentColor = if (prefs.autoFireWhenReady) Color.White else Color(0xFF061611),
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (prefs.autoFireWhenReady) "Stop Auto Shot" else "Auto Shot",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Auto-Fire When Ready",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Keeps solving and shooting automatically after balls stop.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = prefs.autoFireWhenReady,
                            onCheckedChange = { viewModel.setAutoFireWhenReady(it) },
                            modifier = Modifier.testTag("quick_auto_fire_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Pause on Opponent Turn",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Turn off for solo practice if auto-fire pauses too often.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = prefs.respectTurnDetection,
                            onCheckedChange = { viewModel.setRespectTurnDetection(it) },
                            modifier = Modifier.testTag("quick_respect_turn_switch"),
                        )
                    }
                }
            }

            // 5-Layer Architecture Status Card
            val visProbe = remember(prefs.visionBackend, prefs.importedModelName) {
                VisionBackendEngine.probe(context, prefs.visionBackend, prefs.importedModelName)
            }
            val touchProbe = remember(prefs.touchBackend, accConnected, hasAccessibilityEnabled) {
                TouchInjector.probe(context, prefs.touchBackend)
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag("architecture_status_card"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Engine Pipeline (Pool Configured)",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ArchStatusRow(
                        label = "SEES",
                        value = visProbe.effective.label,
                        detail = visProbe.statusText,
                        accent = if (visProbe.effective == visProbe.requested) EmeraldPrimary else GhostAmber,
                    )
                    ArchStatusRow(
                        label = "AIMS",
                        value = "Learned Gain ${"%.2f".format(feedbackTelemetry.measuredGain)}x · ${feedbackTelemetry.learnedDelayMs.toInt()}ms (${prefs.followMode.shortLabel})",
                        detail = "err=${"%.2f".format(feedbackTelemetry.errorDeg)}° · conf=${(feedbackTelemetry.responseConfidence * 100).toInt()}% · mot=${(feedbackTelemetry.motionQuality * 100).toInt()}% · ${if (feedbackTelemetry.isLocked) "LOCKED" else "TRACKING"}",
                        accent = LaserCyan,
                    )
                    ArchStatusRow(
                        label = "TOUCHES",
                        value = touchProbe.effective.label,
                        detail = "${touchProbe.statusText} · α=0.78 (<0.8)",
                        accent = if (touchProbe.ready) EmeraldPrimary else GhostAmber,
                    )
                    ArchStatusRow(
                        label = "DRAWS",
                        value = if (prefs.streamerMode) "Streamer Mode (Hidden)" else prefs.overlayRenderMode.label,
                        detail = if (prefs.overlayRenderMode == OverlayRenderMode.IMGUI_TEXTURE_VIEW) {
                            "Offset brackets · ROI ${if (prefs.showRoiSquare) "ON" else "OFF"} · FOV ${prefs.innerFovDeg.roundToInt()}°/${prefs.outerFovDeg.roundToInt()}° · ${feedbackTelemetry.thermalStatusLabel}"
                        } else {
                            "Classic vector overlay canvas"
                        },
                        accent = LaserCyan,
                    )
                    ArchStatusRow(
                        label = "CORE",
                        value = if (NativeBridge.isNativeLoaded) "Kotlin + C++17 NDK" else "Kotlin + C++17 Ready",
                        detail = if (NativeBridge.isNativeLoaded) "libcuesight_native.so loaded" else "Native C++17 sources in app/src/main/cpp (build with local NDK)",
                        accent = if (NativeBridge.isNativeLoaded) EmeraldPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Permanent Per-Game Calibration + Lock Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    when {
                        needsRecalibration && !prefs.isCalibrationLocked -> GhostAmber
                        prefs.isCalibrationLocked -> EmeraldPrimary.copy(alpha = 0.7f)
                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                    },
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_crop_free),
                                contentDescription = null,
                                tint = LaserCyan,
                                modifier = Modifier.size(20.dp),
                            )
                            Column {
                                Text(
                                    text = "Saved Game Calibration",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                val shownPkg = activePkg ?: prefs.activeGamePackage
                                Text(
                                    text = "Profile: $shownPkg",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    if (overlayRunning) {
                                        context.startService(
                                            Intent(context, PoolOverlayService::class.java).apply {
                                                action = PoolOverlayService.ACTION_TOGGLE_LOCK
                                            },
                                        )
                                    } else {
                                        viewModel.setCalibrationLocked(!prefs.isCalibrationLocked)
                                    }
                                },
                                modifier = Modifier.testTag("calibration_lock_button"),
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (prefs.isCalibrationLocked) R.drawable.ic_lock else R.drawable.ic_lock_open,
                                    ),
                                    contentDescription = if (prefs.isCalibrationLocked) {
                                        "Calibration locked (auto-detect cannot change it)"
                                    } else {
                                        "Calibration unlocked"
                                    },
                                    tint = if (prefs.isCalibrationLocked) GhostAmber else EmeraldPrimary,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    if (overlayRunning) {
                                        context.startService(
                                            Intent(context, PoolOverlayService::class.java).apply {
                                                action = PoolOverlayService.ACTION_RECALIBRATE
                                            },
                                        )
                                    } else {
                                        viewModel.beginRecalibration()
                                        startOverlayFlow(recalibrateOnStart = true)
                                    }
                                },
                                modifier = Modifier.testTag("recalibrate_button"),
                            ) {
                                Text("Recalibrate")
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !prefs.useManualTableBounds,
                            enabled = !prefs.isCalibrationLocked,
                            onClick = { viewModel.setUseManualTableBounds(false) },
                            label = { Text("Auto Detect") },
                            modifier = Modifier.testTag("table_mode_auto"),
                        )
                        FilterChip(
                            selected = prefs.useManualTableBounds || prefs.hasSavedCalibration,
                            enabled = !prefs.isCalibrationLocked,
                            onClick = { viewModel.setUseManualTableBounds(true) },
                            label = { Text("Saved 4 Corners") },
                            modifier = Modifier.testTag("table_mode_manual"),
                        )
                    }

                    val c = prefs.manualTableCorners
                    val b = c.toNormalizedRect()
                    Text(
                        text = when {
                            needsRecalibration && !prefs.isCalibrationLocked ->
                                "Table corners moved >10px from saved anchor. Tap Recalibrate if the table moved."
                            prefs.isCalibrationLocked ->
                                "Locked (${(b.width * 100).roundToInt()}% × ${(b.height * 100).roundToInt()}%). Auto-detection uses these 4 corners as anchor and cannot overwrite them — only Recalibrate changes them."
                            prefs.hasSavedCalibration || prefs.useManualTableBounds ->
                                "Saved 4 corners loaded (${(b.width * 100).roundToInt()}% × ${(b.height * 100).roundToInt()}%). Tap the Lock icon to prevent drift prompts."
                            else ->
                                "No saved corners for this game yet. Tap Recalibrate on the pill to drag the 4 table corners once."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (needsRecalibration && !prefs.isCalibrationLocked) {
                            GhostAmber
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            // Cue Ball Detection (Auto / Manual)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_center_focus),
                                contentDescription = null,
                                tint = GhostAmber,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Cue Ball Detection",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        Text(
                            text = if (prefs.useManualCueBall) "MANUAL" else "AUTO",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (prefs.useManualCueBall) GhostAmber else EmeraldPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !prefs.useManualCueBall,
                            onClick = { viewModel.setUseManualCueBall(false) },
                            label = { Text("Auto Detect") },
                            modifier = Modifier.testTag("cue_mode_auto"),
                        )
                        FilterChip(
                            selected = prefs.useManualCueBall,
                            onClick = { viewModel.setUseManualCueBall(true) },
                            label = { Text("Manual Placement") },
                            modifier = Modifier.testTag("cue_mode_manual"),
                        )
                    }

                    val cue = prefs.manualCuePosition
                    Text(
                        text = if (prefs.useManualCueBall) {
                            "Manual cue locked at (${"%.2f".format(cue.x)}, ${"%.2f".format(cue.y)}). Tap 'Cue' on the floating pill to drag cue ball & aim handle, then tap Lock."
                        } else {
                            "Auto-detecting white cue ball on the felt. Tap 'Cue' on the floating pill to place or aim manually."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (prefs.useManualAim) {
                        OutlinedButton(
                            onClick = { viewModel.setUseManualAim(false) },
                            modifier = Modifier.testTag("clear_manual_aim_button"),
                        ) {
                            Text("Switch Aim Back to Auto Shot")
                        }
                    }
                }
            }

            // Live Multi-Ball Tracking, Turn & Ball-in-Hand Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    when (latestVision?.ballInHandState) {
                        BallInHandState.MY_BALL_IN_HAND -> LaserCyan
                        BallInHandState.OPPONENT_BALL_IN_HAND -> HazardCoral
                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                    },
                ),
            ) {
                val trackedBalls = latestVision?.balls.orEmpty()
                val (solidsCount, stripesCount, hasEight) = BallTracker.countByKind(trackedBalls)
                val hasCue = trackedBalls.any { it.kind == BallKind.CUE }
                val turnOwner = latestVision?.turnOwner ?: TurnOwner.UNKNOWN
                val group = latestVision?.playerGroup ?: BallGroup.OPEN
                val bihState = latestVision?.ballInHandState ?: BallInHandState.NONE

                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "All-Ball & Turn Tracking",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = when (bihState) {
                                BallInHandState.MY_BALL_IN_HAND -> "MY BALL IN HAND"
                                BallInHandState.OPPONENT_BALL_IN_HAND -> "OPP BALL IN HAND"
                                BallInHandState.NONE -> when (turnOwner) {
                                    TurnOwner.MY_TURN -> "MY TURN · ${group.shortLabel}"
                                    TurnOwner.OPPONENT_TURN -> "OPPONENT · ${group.shortLabel}"
                                    TurnOwner.UNKNOWN -> "AUTO · ${group.shortLabel}"
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = when (bihState) {
                                BallInHandState.MY_BALL_IN_HAND -> LaserCyan
                                BallInHandState.OPPONENT_BALL_IN_HAND -> HazardCoral
                                BallInHandState.NONE -> when (turnOwner) {
                                    TurnOwner.MY_TURN -> EmeraldPrimary
                                    TurnOwner.OPPONENT_TURN -> GhostAmber
                                    TurnOwner.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            },
                        )
                    }

                    Text(
                        text = if (overlayRunning) {
                            "Solids: $solidsCount  ·  Stripes: $stripesCount  ·  8-Ball: ${if (hasEight) "On Table" else "Pocketed"}  ·  Cue: ${if (hasCue) "Tracked" else "Missing"}"
                        } else {
                            "Tracks all 16 balls (Solids 1–7, Stripes 9–15, 8-Ball, Cue), locks your active group after break, and auto-places the cue ball on Ball-in-Hand."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (overlayRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    context.startService(
                                        Intent(context, PoolOverlayService::class.java).apply {
                                            action = PoolOverlayService.ACTION_CYCLE_TURN
                                        },
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cycle_turn_button"),
                            ) {
                                Text("Turn: ${turnOwner.shortLabel}")
                            }
                            OutlinedButton(
                                onClick = {
                                    context.startService(
                                        Intent(context, PoolOverlayService::class.java).apply {
                                            action = PoolOverlayService.ACTION_CYCLE_GROUP
                                        },
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("cycle_group_button"),
                            ) {
                                Text("Grp: ${group.shortLabel}")
                            }
                            OutlinedButton(
                                onClick = {
                                    context.startService(
                                        Intent(context, PoolOverlayService::class.java).apply {
                                            action = PoolOverlayService.ACTION_TOGGLE_MY_BIH
                                        },
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("toggle_bih_button"),
                            ) {
                                Text(if (bihState == BallInHandState.MY_BALL_IN_HAND) "BIH On" else "BIH")
                            }
                        }
                    }
                }
            }

            // Trajectory Lines (Extended Lines & Cushion Shots)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Trajectory Guides",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    GuideSwitchRow(
                        title = "Extend Pre-Existing Line",
                        subtitle = "Follow the game's live aim line & extend it without locking",
                        checked = prefs.matchPreExistingLine,
                        onCheckedChange = { viewModel.setMatchPreExistingLine(it) },
                        testTag = "toggle_match_pre_existing_line",
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                    GuideSwitchRow(
                        title = "Extended Lines",
                        subtitle = "Full-table cue sight line, object ray, and deflection tangent",
                        checked = prefs.extendedLines,
                        onCheckedChange = { viewModel.setExtendedLines(it) },
                        testTag = "toggle_extended_lines",
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                    GuideSwitchRow(
                        title = "Cushion Shots",
                        subtitle = "1-rail & 2-rail banks and cushion reflection lines",
                        checked = prefs.cushionShots,
                        onCheckedChange = { viewModel.setCushionShots(it) },
                        testTag = "toggle_cushion_shots",
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                    GuideSwitchRow(
                        title = "Combo Shots",
                        subtitle = "Calculate multi-ball object caroms into pockets",
                        checked = prefs.comboShots,
                        onCheckedChange = { viewModel.setComboShots(it) },
                        testTag = "toggle_combo_shots",
                    )
                }
            }

            // Live Interactive Native Line Preview
            TrajectoryPreviewCard(
                extendedLines = prefs.extendedLines,
                cushionShots = prefs.cushionShots,
                comboShots = prefs.comboShots,
                showDeflection = prefs.showDeflectionPath,
                matchPreExistingLine = prefs.matchPreExistingLine,
                spin = prefs.spinConfig,
            )

            // Permissions & Services Checklist (No Root / No ADB)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Overlay & Auto-Shoot Services",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    PermissionRow(
                        iconRes = R.drawable.ic_layers_filled,
                        title = "Draw Over Other Apps",
                        subtitle = if (canDrawOverlays) "Granted — floating HUD ready" else "Required to draw lines over offline pool games",
                        isReady = canDrawOverlays,
                        buttonText = "Allow",
                        testTag = "grant_overlay_perm_button",
                        onAction = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            )
                            context.startActivity(intent)
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    PermissionRow(
                        iconRes = R.drawable.ic_tune,
                        title = "Auto-Shoot Touch Gesture Service",
                        subtitle = if (isAutoShootReady) {
                            "Enabled — tap Shoot on the floating pill to execute swipe"
                        } else {
                            "Enable Accessibility gesture dispatch (no root or ADB needed)"
                        },
                        isReady = isAutoShootReady,
                        buttonText = "Enable",
                        testTag = "grant_accessibility_perm_button",
                        onAction = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun GuideSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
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
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
private fun PermissionRow(
    iconRes: Int,
    title: String,
    subtitle: String,
    isReady: Boolean,
    buttonText: String,
    testTag: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isReady) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = EmeraldPrimary,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = GhostAmber,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!isReady) {
            OutlinedButton(
                onClick = onAction,
                modifier = Modifier.testTag(testTag),
            ) {
                Text(buttonText)
            }
        }
    }
}

@Composable
private fun ArchStatusRow(
    label: String,
    value: String,
    detail: String,
    accent: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = accent,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(64.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QuickReadinessChip(
    label: String,
    ready: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = if (ready) EmeraldPrimary else GhostAmber
    Surface(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

