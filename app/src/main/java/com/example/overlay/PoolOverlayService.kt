package com.example.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.accessibility.CueSightAccessibilityService
import com.example.accessibility.ShotGesturePlan
import com.example.accessibility.ShotGesturePlanner
import com.example.data.SettingsRepository
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.BallGroup
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.CameraFeedbackTelemetry
import com.example.model.GameCalibration
import com.example.model.NormalizedRect
import com.example.model.OverlayRenderMode
import com.example.model.PoolBall
import com.example.model.ShotGateChecklist
import com.example.model.ShotSolution
import com.example.model.ShotType
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TouchBackend
import com.example.model.TurnOwner
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.CameraFeedbackController
import com.example.physics.TrajectorySolver
import com.example.physics.TurnStateTracker
import com.example.touch.TouchInjector
import com.example.vision.BallRadiusEstimator
import com.example.vision.BallTracker
import com.example.vision.GlobalMotionEstimator
import com.example.vision.LatestMailbox
import com.example.vision.MotionEstimate
import com.example.vision.VisionBackendEngine
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.graphics.Color as ComposeColor

class PoolOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureLock = Any()

    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepo: SettingsRepository
    private var currentPrefs: AppPreferences = AppPreferences()

    private var trajectoryView: OverlayTrajectoryView? = null
    private var trajectoryLayoutParams: WindowManager.LayoutParams? = null
    private var imguiOverlayView: ImGuiTextureOverlayView? = null
    private var floatingPillView: View? = null
    private var pillLayoutParams: WindowManager.LayoutParams? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = 320
    private var captureWidth = 720
    private var captureHeight = 1280

    @Volatile
    private var editMode: OverlayEditMode = OverlayEditMode.NONE

    @Volatile
    private var selectedSolutionIdx = 0

    @Volatile
    private var lastAnalysisMs = 0L

    private var isPillCollapsed = false

    private var smoothedAutoBounds: NormalizedRect? = null
    private var smoothedCuePos: Vec2? = null
    private var smoothedDetectedAimRad: Float? = null
    private var lastTrackedAimMs: Long = 0L

    @Volatile
    private var lastFreshAimTimestampMs: Long = 0L

    @Volatile
    private var lastFrameStartMs: Long = 0L

    @Volatile
    private var smoothedFps: Float = 0f

    private val feedbackController = CameraFeedbackController()
    private val motionEstimator = GlobalMotionEstimator()
    private data class FrameTicket(val captureMs: Long, val width: Int, val height: Int)
    private val frameMailbox = LatestMailbox<FrameTicket>()

    @Volatile
    private var lastMotionEstimate: MotionEstimate = MotionEstimate(0f, 0f, 0f, 0f, 0L)

    @Volatile
    private var lastResultAgeMs: Long = 0L

    @Volatile
    private var lastSavedGainMs: Long = 0L

    @Volatile
    private var lastThermalLabel: String = "OK"

    @Volatile
    private var lastThermalIntervalMs: Long = 75L

    @Volatile
    private var lastMotionSampleMs: Long = 0L

    private data class AttemptedShotSignature(
        val cuePos: Vec2,
        val targetPos: Vec2,
        val pocketId: Int,
        val shotType: ShotType,
        val ballCount: Int,
        val timestampMs: Long,
    )

    private var statusDotView: View? = null
    private var powerLabelView: TextView? = null
    private var expandedRowView: LinearLayout? = null
    private var collapsedOrbView: TextView? = null
    private var tableButtonView: TextView? = null
    private var cueButtonView: TextView? = null
    private var autoResetButtonView: TextView? = null
    private var turnGroupButtonView: TextView? = null
    private var modeButtonView: TextView? = null
    private var autoFireButtonView: TextView? = null
    private var lockButtonView: TextView? = null
    private var aimButtonView: TextView? = null
    private var shootButtonView: TextView? = null
    private var statusBannerView: TextView? = null
    private var gateChecklistView: TextView? = null
    private var gateToggleButtonView: TextView? = null

    private val captureController = OverlayCaptureController()
    private val aimController = OverlayAimController()
    private val fireController = OverlayFireController()
    private val radiusEstimator = BallRadiusEstimator()
    private val ballTracker = BallTracker()
    private val turnTracker = TurnStateTracker()

    @Volatile
    private var isAutoShootInFlight = false

    @Volatile
    private var isGestureDispatching = false

    @Volatile
    private var nextFrameDeferred: CompletableDeferred<VisionFrameResult>? = null

    private var activeShotJob: Job? = null

    @Volatile
    private var isBallsMoving: Boolean = false

    @Volatile
    private var ballsStoppedSinceMs: Long = 0L

    @Volatile
    private var lastAutoFireMs: Long = 0L

    @Volatile
    private var lastDriftProbeMs: Long = 0L

    @Volatile
    private var consecutiveDriftCount: Int = 0

    @Volatile
    private var lastAttemptedShot: AttemptedShotSignature? = null

    @Volatile
    private var ballsMovedSinceLastShot: Boolean = true

    private var lastObservedPackage: String = GameCalibration.DEFAULT_GAME_PACKAGE

    private fun dp(value: Float): Int =
        (value * resources.displayMetrics.density.coerceAtLeast(1f)).roundToInt()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { stopSelf() }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0) {
                mainHandler.post { handleDisplayDimensionsChanged() }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settingsRepo = SettingsRepository(applicationContext)

        serviceScope.launch {
            CueSightAccessibilityService.activeForegroundPackage.collect { pkg ->
                val clean = pkg?.takeIf { it.isNotBlank() } ?: return@collect
                if (clean != currentPrefs.activeGamePackage) {
                    settingsRepo.switchActiveGamePackage(clean)
                }
            }
        }

        serviceScope.launch {
            settingsRepo.preferencesFlow.collect { prefs ->
                val packageChanged = prefs.activeGamePackage != lastObservedPackage
                lastObservedPackage = prefs.activeGamePackage
                currentPrefs = prefs
                _isLocked.value = prefs.isCalibrationLocked
                feedbackController.setGains(prefs.pidKp, 0.06f, prefs.pidKd)
                feedbackController.followMode = prefs.followMode
                feedbackController.seedLearnedGuess(prefs.learnedGainGuess, prefs.learnedDelayMsGuess)
                if (prefs.isCalibrationLocked) {
                    consecutiveDriftCount = 0
                    _needsRecalibration.value = false
                }
                if (packageChanged) {
                    smoothedAutoBounds = null
                    smoothedCuePos = null
                    smoothedDetectedAimRad = null
                    lastTrackedAimMs = 0L
                    lastAttemptedShot = null
                    ballsMovedSinceLastShot = true
                    consecutiveDriftCount = 0
                    ballTracker.reset()
                    turnTracker.reset()
                    feedbackController.reset()
                    _needsRecalibration.value = false
                }
                mainHandler.post {
                    trajectoryView?.setPowerBarConfig(
                        mode = prefs.autoShootMode,
                        useCustom = prefs.useCustomPowerBar,
                        xNorm = prefs.powerBarXNorm,
                        topYNorm = prefs.powerBarTopYNorm,
                        bottomYNorm = prefs.powerBarBottomYNorm,
                    )
                    updateOverlayLayerVisibility()
                    if (packageChanged || _latestResult.value == null) {
                        applyImmediateCalibrationRender(prefs)
                    } else {
                        recomputeFromLatestWhenIdle()
                    }
                    updateLockButtonStyle()
                    refreshOverlayView()
                }
            }
        }
        serviceScope.launch {
            _statusMessage.collect { msg ->
                mainHandler.post { updateStatusBanner(msg) }
            }
        }
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_LOCK -> {
                mainHandler.post { onLockButtonPressed() }
                return START_NOT_STICKY
            }
            ACTION_RECALIBRATE -> {
                mainHandler.post {
                    setOverlayEditMode(OverlayEditMode.EDIT_TABLE, savePending = false)
                }
                return START_NOT_STICKY
            }
            ACTION_AUTO_AIM -> {
                mainHandler.post { onAutoAimPressed() }
                return START_NOT_STICKY
            }
            ACTION_AUTO_SHOOT -> {
                mainHandler.post { onAutoShootPressed() }
                return START_NOT_STICKY
            }
            ACTION_CYCLE_TURN -> {
                mainHandler.post { onTurnCyclePressed() }
                return START_NOT_STICKY
            }
            ACTION_CYCLE_GROUP -> {
                mainHandler.post { onGroupCyclePressed() }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MY_BIH -> {
                mainHandler.post { onToggleMyBallInHandPressed() }
                return START_NOT_STICKY
            }
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA_INTENT)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            _statusMessage.value = "Screen capture consent missing"
            stopSelf()
            return START_NOT_STICKY
        }

        if (!android.provider.Settings.canDrawOverlays(this)) {
            _statusMessage.value = "Overlay permission required"
            stopSelf()
            return START_NOT_STICKY
        }

        stopCaptureResources()
        smoothedAutoBounds = null
        smoothedCuePos = null
        smoothedDetectedAimRad = null
        lastTrackedAimMs = 0L
        ballTracker.reset()
        turnTracker.reset()
        isBallsMoving = false
        ballsStoppedSinceMs = 0L
        lastAttemptedShot = null
        ballsMovedSinceLastShot = true
        consecutiveDriftCount = 0
        _needsRecalibration.value = false
        _latestResult.value = null
        _isLocked.value = currentPrefs.isCalibrationLocked
        editMode = OverlayEditMode.NONE

        measureDisplayMetrics()
        try {
            attachOverlayViews()
            applyImmediateCalibrationRender(currentPrefs)
            startMediaProjection(resultCode, resultData)
        } catch (t: Throwable) {
            _statusMessage.value = "Overlay start failed: ${t.localizedMessage ?: "unknown error"}"
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        _statusMessage.value = if (currentPrefs.hasSavedCalibration) {
            "Saved Calibration Active"
        } else {
            "Live Line-Extend Active"
        }
        refreshOverlayView()
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        handleDisplayDimensionsChanged()
    }

    private fun handleDisplayDimensionsChanged() {
        val oldW = screenWidth
        val oldH = screenHeight
        measureDisplayMetrics()
        if (screenWidth == oldW && screenHeight == oldH) return

        smoothedAutoBounds = null
        smoothedCuePos = null
        smoothedDetectedAimRad = null
        lastTrackedAimMs = 0L

        trajectoryView?.setDisplaySize(screenWidth, screenHeight)
        imguiOverlayView?.setDisplaySize(screenWidth, screenHeight)

        val pillLp = pillLayoutParams
        val pill = floatingPillView
        if (pillLp != null && pill != null) {
            val pw = pill.width.takeIf { it > 0 } ?: dp(240f)
            val ph = pill.height.takeIf { it > 0 } ?: dp(48f)
            pillLp.x = pillLp.x.coerceIn(0, (screenWidth - pw).coerceAtLeast(0))
            pillLp.y = pillLp.y.coerceIn(0, (screenHeight - ph).coerceAtLeast(0))
            runCatching { windowManager.updateViewLayout(pill, pillLp) }
        }

        reconfigureVirtualDisplay()
        refreshOverlayView()
    }

    private fun measureDisplayMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            screenWidth = metrics.bounds.width().coerceAtLeast(320)
            screenHeight = metrics.bounds.height().coerceAtLeast(320)
            screenDensity = resources.configuration.densityDpi
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            screenWidth = dm.widthPixels.coerceAtLeast(320)
            screenHeight = dm.heightPixels.coerceAtLeast(320)
            screenDensity = dm.densityDpi
        }
        val maxSide = maxOf(screenWidth, screenHeight)
        val scale = if (maxSide > 1000) (960f / maxSide).coerceIn(0.45f, 0.78f) else 0.85f
        captureWidth = (screenWidth * scale).roundToInt().coerceAtLeast(320)
        captureHeight = (screenHeight * scale).roundToInt().coerceAtLeast(320)
    }

    private fun applyCutoutMode(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun attachOverlayViews() {
        if (trajectoryView != null) return

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val trajView = OverlayTrajectoryView(this).apply {
            setFitsSystemWindows(false)
            setDisplaySize(screenWidth, screenHeight)
            setPowerBarConfig(
                mode = currentPrefs.autoShootMode,
                useCustom = currentPrefs.useCustomPowerBar,
                xNorm = currentPrefs.powerBarXNorm,
                topYNorm = currentPrefs.powerBarTopYNorm,
                bottomYNorm = currentPrefs.powerBarBottomYNorm,
            )
            @Suppress("DEPRECATION")
            systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            onBoundsEdited = { edited ->
                serviceScope.launch {
                    settingsRepo.setManualTableBounds(edited, enabled = true)
                }
            }
            onCornersEdited = { corners ->
                serviceScope.launch {
                    settingsRepo.setManualTableCorners(corners, enabled = true)
                }
            }
            onCuePositionEdited = { pos ->
                serviceScope.launch {
                    settingsRepo.setManualCuePosition(pos, enabled = true)
                }
            }
            onAimAngleEdited = { angle ->
                serviceScope.launch {
                    settingsRepo.setManualAimAngle(angle, enabled = true)
                }
            }
            onPowerBarEdited = { xNorm, topYNorm, bottomYNorm ->
                serviceScope.launch {
                    settingsRepo.setCustomPowerBar(xNorm, topYNorm, bottomYNorm, enabled = true)
                }
            }
        }
        val trajParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = 0.78f // Strictly below Android 12+ 0.8f pass-through touch limit
            applyCutoutMode(this)
        }
        windowManager.addView(trajView, trajParams)
        trajectoryView = trajView
        trajectoryLayoutParams = trajParams

        val imguiView = ImGuiTextureOverlayView(this).apply {
            setDisplaySize(screenWidth, screenHeight)
        }
        val imguiParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = 0.78f // Strictly below Android 12+ 0.8f pass-through touch limit
            applyCutoutMode(this)
        }
        windowManager.addView(imguiView, imguiParams)
        imguiOverlayView = imguiView
        updateOverlayLayerVisibility()

        val pill = buildFloatingControlPill()
        val estPillW = dp(310f)
        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenWidth - estPillW) / 2).coerceAtLeast(dp(12f))
            y = dp(6f)
            applyCutoutMode(this)
        }
        windowManager.addView(pill, pillParams)
        floatingPillView = pill
        pillLayoutParams = pillParams
    }

    private fun buildFloatingControlPill(): View {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(4.5f), dp(6f), dp(4.5f))
            background = GradientDrawable().apply {
                setColor(Color.argb(222, 12, 20, 18))
                cornerRadius = dp(24f).toFloat()
                setStroke(dp(1f), Color.argb(128, 255, 255, 255))
            }
        }

        val dotSize = dp(8f)
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                setMargins(dp(3f), 0, dp(4f), 0)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(28, 232, 181))
            }
        }
        statusDotView = dot

        val dragHandle = TextView(this).apply {
            text = "⋮⋮"
            textSize = 12.5f
            setTextColor(Color.argb(195, 210, 224, 218))
            setPadding(dp(3f), dp(3f), dp(4f), dp(3f))
        }
        attachDragTouch(dragHandle)

        val pwrView = TextView(this).apply {
            text = ""
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.rgb(111, 255, 233))
            setPadding(dp(2f), dp(3f), dp(5f), dp(3f))
            visibility = View.GONE
        }
        powerLabelView = pwrView

        val orbBtn = TextView(this).apply {
            text = "◎"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(7f), dp(4f), dp(7f), dp(4f))
            visibility = View.GONE
        }
        attachDragTouch(orbBtn, allowClick = true) { toggleCollapsePill(false) }
        collapsedOrbView = orbBtn

        val expandedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tableBtn = createPillButton("Recal", Color.argb(195, 25, 38, 34), Color.rgb(220, 248, 255)) {
            val targetMode = if (editMode == OverlayEditMode.EDIT_TABLE) OverlayEditMode.NONE else OverlayEditMode.EDIT_TABLE
            setOverlayEditMode(targetMode, savePending = true)
        }
        tableButtonView = tableBtn

        val cueBtn = createPillButton("Cue", Color.argb(195, 25, 38, 34), Color.rgb(255, 214, 112)) {
            val targetMode = if (editMode == OverlayEditMode.EDIT_CUE) OverlayEditMode.NONE else OverlayEditMode.EDIT_CUE
            setOverlayEditMode(targetMode, savePending = true)
        }
        cueButtonView = cueBtn

        val autoResetBtn = createPillButton("Auto", Color.argb(200, 25, 38, 34), Color.rgb(111, 255, 233)) {
            when (editMode) {
                OverlayEditMode.EDIT_TABLE -> {
                    smoothedAutoBounds = null
                    consecutiveDriftCount = 0
                    _needsRecalibration.value = false
                    serviceScope.launch {
                        settingsRepo.setUseManualTableBounds(false)
                        settingsRepo.setCalibrationLocked(false)
                        settingsRepo.resetCustomPowerBar()
                    }
                    setOverlayEditMode(OverlayEditMode.NONE, savePending = false)
                    _statusMessage.value = "Auto table bounds active"
                    refreshOverlayView()
                }
                OverlayEditMode.EDIT_CUE -> {
                    smoothedCuePos = null
                    smoothedDetectedAimRad = null
                    lastTrackedAimMs = 0L
                    serviceScope.launch {
                        settingsRepo.setUseManualCueBall(false)
                        settingsRepo.setUseManualAim(false)
                    }
                    setOverlayEditMode(OverlayEditMode.NONE, savePending = false)
                    _statusMessage.value = "Auto cue & line tracking active"
                    refreshOverlayView()
                }
                OverlayEditMode.NONE -> Unit
            }
        }.apply {
            visibility = View.GONE
        }
        autoResetButtonView = autoResetBtn

        val turnGroupBtn = createPillButton("TURN", Color.argb(195, 25, 38, 34), Color.rgb(188, 240, 232)) {
            onTurnCyclePressed()
        }.apply {
            setOnLongClickListener {
                onGroupCyclePressed()
                true
            }
        }
        turnGroupButtonView = turnGroupBtn

        val modeBtn = createPillButton(shortShootModeLabel(currentPrefs.autoShootMode), Color.argb(200, 30, 44, 54), Color.rgb(180, 228, 255)) {
            onCycleShootModePressed()
        }
        modeButtonView = modeBtn

        val autoFireBtn = createPillButton("Auto Shot", Color.argb(195, 25, 38, 34), Color.argb(200, 204, 218, 214)) {
            onToggleAutoFirePressed()
        }
        autoFireButtonView = autoFireBtn

        val lockBtn = createPillButton("🔓", Color.argb(195, 25, 38, 34), Color.rgb(111, 255, 233)) {
            onLockButtonPressed()
        }
        lockButtonView = lockBtn

        val aimBtn = createPillButton("Aim", Color.argb(210, 32, 52, 46), Color.rgb(111, 255, 233)) {
            onAutoAimPressed()
        }
        aimButtonView = aimBtn

        val shootBtn = createPillButton("Shoot", Color.argb(225, 0, 229, 255), Color.rgb(6, 22, 17)) {
            onAutoShootPressed()
        }
        shootButtonView = shootBtn

        val gatesBtn = createPillButton("Gates", Color.argb(200, 28, 44, 40), Color.rgb(188, 240, 232)) {
            val nextShow = !currentPrefs.showGateChecklistOverlay
            currentPrefs = currentPrefs.copy(showGateChecklistOverlay = nextShow)
            serviceScope.launch { settingsRepo.setShowGateChecklistOverlay(nextShow) }
            updateGateChecklistHud(_gateChecklist.value)
        }
        gateToggleButtonView = gatesBtn

        val collapseBtn = createPillButton("Hide", Color.argb(180, 25, 38, 34), Color.rgb(235, 245, 242)) {
            if (editMode == OverlayEditMode.NONE) {
                toggleCollapsePill(true)
            }
        }

        val closeBtn = createPillButton("Stop", Color.argb(220, 122, 32, 36), Color.rgb(255, 214, 214)) {
            stopSelf()
        }

        expandedRow.addView(tableBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(cueBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(autoResetBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(turnGroupBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(modeBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(autoFireBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(lockBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(aimBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(shootBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(gatesBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(collapseBtn)
        expandedRow.addView(spacerView())
        expandedRow.addView(closeBtn)
        expandedRowView = expandedRow

        root.addView(dot)
        root.addView(dragHandle)
        root.addView(pwrView)
        root.addView(orbBtn)
        root.addView(expandedRow)

        val banner = TextView(this).apply {
            text = _statusMessage.value
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.rgb(232, 248, 244))
            setPadding(dp(10f), dp(3.5f), dp(10f), dp(3.5f))
            background = GradientDrawable().apply {
                setColor(Color.argb(225, 10, 18, 16))
                cornerRadius = dp(10f).toFloat()
                setStroke(dp(1f), Color.argb(110, 111, 255, 233))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(3f)
            }
        }
        statusBannerView = banner

        val gatesView = TextView(this).apply {
            text = ""
            textSize = 9.5f
            typeface = android.graphics.Typeface.MONOSPACE
            maxLines = 2
            setTextColor(Color.rgb(220, 242, 236))
            setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 10, 16, 20))
                cornerRadius = dp(8f).toFloat()
                setStroke(dp(0.8f), Color.argb(95, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2.5f)
            }
        }
        gateChecklistView = gatesView

        outer.addView(root)
        outer.addView(banner)
        outer.addView(gatesView)
        updateStatusBanner(_statusMessage.value)
        updateGateChecklistHud(_gateChecklist.value)
        return outer
    }

    private fun shortShootModeLabel(mode: AutoShootMode): String = when (mode) {
        AutoShootMode.CUE_PULLBACK -> "PULL"
        AutoShootMode.POWER_BAR_LEFT -> "BAR-L"
        AutoShootMode.POWER_BAR_RIGHT -> "BAR-R"
    }

    private fun updateGateChecklistHud(checklist: ShotGateChecklist) {
        val view = gateChecklistView ?: return
        val toggle = gateToggleButtonView
        val show = currentPrefs.showGateChecklistOverlay && !isPillCollapsed && !currentPrefs.streamerMode
        toggle?.let { btn ->
            val bg = btn.background as? GradientDrawable
            if (currentPrefs.showGateChecklistOverlay) {
                btn.setTextColor(Color.rgb(6, 22, 17))
                bg?.setColor(Color.rgb(28, 232, 181))
            } else {
                btn.setTextColor(Color.rgb(204, 224, 218))
                bg?.setColor(Color.argb(200, 28, 44, 40))
            }
        }
        if (!show) {
            view.visibility = View.GONE
            return
        }
        val sb = android.text.SpannableStringBuilder()
        fun appendGate(label: String, ok: Boolean) {
            val start = sb.length
            sb.append(if (ok) "●$label " else "✕$label ")
            val col = if (ok) Color.rgb(61, 220, 132) else Color.rgb(255, 102, 102)
            sb.setSpan(
                android.text.style.ForegroundColorSpan(col),
                start,
                sb.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        appendGate("Turn", checklist.turnOk)
        appendGate("Stop", checklist.ballsStopped)
        appendGate("Tbl", checklist.tableLocked)
        appendGate("Cue", checklist.cueFound)
        appendGate("Shot", checklist.shotFound)
        sb.append('\n')
        appendGate("Odds", checklist.probabilityOk)
        appendGate("Line", checklist.aimLineSeen)
        appendGate("Aim", checklist.aimVerified)
        appendGate("A11y", checklist.accessibilityOn)
        view.text = sb
        view.visibility = View.VISIBLE
    }

    private fun updateStatusBanner(msg: String) {
        val banner = statusBannerView ?: return
        if (isPillCollapsed || currentPrefs.streamerMode || msg.isBlank()) {
            banner.visibility = View.GONE
            return
        }
        banner.text = msg
        val lower = msg.lowercase()
        val color = when {
            lower.contains("invalid") || lower.contains("abort") || lower.contains("off by") ||
                lower.contains("not shooting") || lower.contains("denied") || lower.contains("failed") ||
                lower.contains("no aim") || lower.contains("no cue") || lower.contains("no shot") -> Color.rgb(255, 184, 92)
            lower.contains("firing") || lower.contains("sim ✓") || lower.contains("ready") -> Color.rgb(111, 255, 233)
            lower.contains("opp") || lower.contains("paused") || lower.contains("wait") ||
                lower.contains("uncertain") || lower.contains("ratio") -> Color.rgb(255, 214, 112)
            else -> Color.rgb(232, 248, 244)
        }
        banner.setTextColor(color)
        banner.visibility = View.VISIBLE
    }

    private fun attachDragTouch(view: View, allowClick: Boolean = false, onClick: (() -> Unit)? = null) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        view.setOnTouchListener { _, event ->
            val lp = pillLayoutParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > dp(4f) || abs(dy) > dp(4f)) moved = true
                    lp.x = initialX + dx.toInt()
                    lp.y = initialY + dy.toInt()
                    floatingPillView?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (allowClick && !moved) onClick?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleCollapsePill(collapsed: Boolean) {
        isPillCollapsed = collapsed
        expandedRowView?.visibility = if (collapsed) View.GONE else View.VISIBLE
        collapsedOrbView?.visibility = if (collapsed) View.VISIBLE else View.GONE
        updateStatusBanner(_statusMessage.value)
    }

    private fun onLockButtonPressed() {
        if (editMode != OverlayEditMode.NONE) {
            setOverlayEditMode(OverlayEditMode.NONE, savePending = true)
            _statusMessage.value = "Calibration saved & locked"
            refreshOverlayView()
            return
        }
        val nextLocked = !currentPrefs.isCalibrationLocked
        _isLocked.value = nextLocked
        if (nextLocked) {
            consecutiveDriftCount = 0
            _needsRecalibration.value = false
        }
        serviceScope.launch {
            settingsRepo.setCalibrationLocked(nextLocked)
        }
        updateLockButtonStyle()
        _statusMessage.value = if (nextLocked) "Calibration Locked" else "Calibration Unlocked"
        refreshOverlayView()
    }

    private fun showUserToast(msg: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun ensureAccessibilityReadyOrPrompt(): CueSightAccessibilityService? {
        val accService = CueSightAccessibilityService.instance
        if (accService == null || !CueSightAccessibilityService.isEnabledInSettings(this)) {
            _statusMessage.value = "Enable CueSight Auto-Shoot in Accessibility Settings"
            showUserToast("Enable CueSight Auto-Shoot in Accessibility Settings")
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
            updateStatusDot()
            return null
        }
        return accService
    }

    private fun onTurnCyclePressed() {
        val nextTurn = turnTracker.cycleTurnOverride()
        _statusMessage.value = "Turn: ${nextTurn.shortLabel} (hold for Group)"
        recomputeFromLatestWhenIdle()
        refreshOverlayView()
    }

    private fun onGroupCyclePressed() {
        val nextGroup = turnTracker.cycleGroupOverride()
        _statusMessage.value = "Target Group: ${nextGroup.shortLabel}"
        recomputeFromLatestWhenIdle()
        refreshOverlayView()
    }

    private fun onToggleMyBallInHandPressed() {
        val nextBih = turnTracker.toggleMyBallInHandOverride()
        _statusMessage.value = if (nextBih == BallInHandState.MY_BALL_IN_HAND) {
            "Ball-in-Hand Ready (auto-place enabled)"
        } else {
            "Ball-in-Hand Cleared"
        }
        recomputeFromLatestWhenIdle()
        refreshOverlayView()
    }

    private fun onCycleShootModePressed() {
        val next = when (currentPrefs.autoShootMode) {
            AutoShootMode.CUE_PULLBACK -> AutoShootMode.POWER_BAR_LEFT
            AutoShootMode.POWER_BAR_LEFT -> AutoShootMode.POWER_BAR_RIGHT
            AutoShootMode.POWER_BAR_RIGHT -> AutoShootMode.CUE_PULLBACK
        }
        serviceScope.launch { settingsRepo.setAutoShootMode(next) }
        _statusMessage.value = "Shoot mode: ${next.label}"
        updateLockButtonStyle()
        refreshOverlayView()
    }

    private fun onToggleAutoFirePressed() {
        val next = !currentPrefs.autoFireWhenReady
        if (next && !CueSightAccessibilityService.isEnabledInSettings(this)) {
            ensureAccessibilityReadyOrPrompt()
            return
        }
        serviceScope.launch { settingsRepo.setAutoFireWhenReady(next) }
        currentPrefs = currentPrefs.copy(autoFireWhenReady = next)
        _statusMessage.value = if (next) {
            "Auto Shot ON (${shortShootModeLabel(currentPrefs.autoShootMode)})"
        } else {
            "Auto Shot OFF"
        }
        updateLockButtonStyle()
        if (next && !isAutoShootInFlight && !isBallsMoving && editMode == OverlayEditMode.NONE) {
            val latest = _latestResult.value
            val blockedByTurn = currentPrefs.respectTurnDetection &&
                (latest?.turnOwner == TurnOwner.OPPONENT_TURN ||
                    latest?.ballInHandState == BallInHandState.OPPONENT_BALL_IN_HAND)
            if (latest != null && (latest.isTableLocked || latest.isManualTable) && !blockedByTurn) {
                runClosedLoopAimAndShoot(shootAfterAlign = true, triggeredByAutoFire = true)
            }
        }
    }

    private fun onAutoAimPressed() {
        runClosedLoopAimAndShoot(shootAfterAlign = false, triggeredByAutoFire = false)
    }

    private fun onAutoShootPressed() {
        runClosedLoopAimAndShoot(shootAfterAlign = true, triggeredByAutoFire = false)
    }

    private fun pickUnretriedSolutionIndex(
        result: VisionFrameResult,
        preferredIndex: Int,
        ignorePrevious: Boolean = false,
    ): Int? {
        if (result.solutions.isEmpty()) return null
        val clamped = preferredIndex.coerceIn(0, result.solutions.lastIndex)
        val prev = lastAttemptedShot
        if (prev != null && System.currentTimeMillis() - prev.timestampMs > 6500L) {
            lastAttemptedShot = null
        }
        val activePrev = lastAttemptedShot
        if (ignorePrevious || activePrev == null) {
            val preferred = result.solutions[clamped]
            if (!preferred.simCueScratched) return clamped
            val safeAlt = result.solutions.indexOfFirst { !it.simCueScratched }
            return if (safeAlt >= 0) safeAlt else if (ignorePrevious) clamped else null
        }
        if (ballsMovedSinceLastShot) {
            val cuePos = result.balls.firstOrNull { it.kind == BallKind.CUE }?.position
            val firstSol = result.solutions.getOrNull(clamped)
            if (cuePos != null && firstSol != null && !firstSol.simCueScratched) {
                val cueMoved = (cuePos - activePrev.cuePos).length() >= 0.025f
                val targetMoved = (firstSol.targetBall.position - activePrev.targetPos).length() >= 0.025f
                val differentShot = firstSol.pocket.id != activePrev.pocketId ||
                    firstSol.shotType != activePrev.shotType ||
                    result.balls.size != activePrev.ballCount
                if (cueMoved || targetMoved || differentShot) {
                    return clamped
                }
            }
        }
        val altIndex = result.solutions.indexOfFirst { sol ->
            !sol.simCueScratched && (
                sol.pocket.id != activePrev.pocketId ||
                    sol.shotType != activePrev.shotType ||
                    (sol.targetBall.position - activePrev.targetPos).length() >= 0.025f
                )
        }
        return if (altIndex >= 0) altIndex else null
    }

    private fun runClosedLoopAimAndShoot(shootAfterAlign: Boolean, triggeredByAutoFire: Boolean = false) {
        if (isAutoShootInFlight) return
        if (editMode != OverlayEditMode.NONE) {
            setOverlayEditMode(OverlayEditMode.NONE, savePending = true)
            refreshOverlayView()
        }
        measureDisplayMetrics()
        val accService = ensureAccessibilityReadyOrPrompt() ?: return

        val initialLatest = _latestResult.value ?: run {
            _statusMessage.value = "Waiting for pool table frame"
            if (!triggeredByAutoFire) showUserToast("No frame captured yet — switch to your pool game")
            return
        }
        if (!initialLatest.isTableLocked && !initialLatest.isManualTable) {
            _statusMessage.value = "Table not locked — tap Recal to align rails"
            if (!triggeredByAutoFire) showUserToast("Table not detected — tap Recal to align rails")
            return
        }

        activeShotJob?.cancel()
        isAutoShootInFlight = true
        updateStatusDot()

        activeShotJob = serviceScope.launch {
            try {
                val settleWaitMs = if (currentPrefs.rapidRunOutMode) 550L else 1000L
                // Never shoot while balls are still rolling; wait until stopped + settle window
                if (shootAfterAlign) {
                    var waitedMs = 0L
                    while (isBallsMoving && waitedMs < 3500L) {
                        _statusMessage.value = "Waiting for balls to stop..."
                        delay(80L)
                        waitedMs += 80L
                    }
                    if (isBallsMoving) {
                        _statusMessage.value = "Balls still rolling — shot paused"
                        return@launch
                    }
                    val stoppedAt = ballsStoppedSinceMs
                    if (stoppedAt > 0L) {
                        val remainingWait = (settleWaitMs - (System.currentTimeMillis() - stoppedAt)).coerceIn(0L, settleWaitMs)
                        if (remainingWait > 0L) {
                            _statusMessage.value = if (currentPrefs.rapidRunOutMode) "Settling..." else "Settling 1.0s before shot..."
                            delay(remainingWait)
                        }
                    }
                }

                // Always recalculate from freshly stopped ball positions
                var workingLatest = awaitFreshFrame(360L) ?: _latestResult.value ?: initialLatest
                if (shootAfterAlign && isBallsMoving) {
                    _statusMessage.value = "Balls rolling — awaiting stop"
                    return@launch
                }

                val prefs = currentPrefs
                if (triggeredByAutoFire && prefs.respectTurnDetection &&
                    (workingLatest.turnOwner == TurnOwner.OPPONENT_TURN ||
                        workingLatest.ballInHandState == BallInHandState.OPPONENT_BALL_IN_HAND)
                ) {
                    _statusMessage.value = "Opponent turn — auto-shoot paused"
                    return@launch
                }

                // Handle My Ball-in-Hand: drag cue ball to highest-percentage spot first, then recalculate aim & shoot
                if (workingLatest.ballInHandState == BallInHandState.MY_BALL_IN_HAND && prefs.autoHandleBallInHand) {
                    val bihCue = workingLatest.balls.firstOrNull { it.kind == BallKind.CUE }
                    val placement = workingLatest.bestBallInHandPlacement
                        ?: TrajectorySolver.findBestBallInHandPlacement(
                            balls = workingLatest.balls,
                            targetGroup = workingLatest.playerGroup,
                            includeCushions = prefs.cushionShots,
                            includeCombos = prefs.comboShots,
                            spin = prefs.spinConfig,
                            geometry = workingLatest.geometry,
                        )
                    if (bihCue != null && placement != null) {
                        val movePlan = ShotGesturePlanner.buildBallInHandMovePlan(
                            currentCueTable = bihCue.position,
                            placement = placement,
                            bounds = workingLatest.tableBounds,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            geometry = workingLatest.geometry,
                            pillAvoidRectNorm = computeNormalizedPillRect(),
                            corners = workingLatest.tableCorners,
                        )
                        if (movePlan != null) {
                            _statusMessage.value = "Placing cue ball (Ball-in-Hand)..."
                            val moveRes = dispatchMoveWithBackend(movePlan, accService, prefs.touchBackend)
                            isGestureDispatching = false
                            if (!moveRes.first) {
                                _statusMessage.value = moveRes.second
                                if (!triggeredByAutoFire) showUserToast(moveRes.second)
                                return@launch
                            }
                            turnTracker.onBallInHandPlaced()
                            smoothedCuePos = null
                            smoothedDetectedAimRad = null
                            lastTrackedAimMs = 0L
                            delay(260L)
                            workingLatest = awaitFreshFrame(480L) ?: workingLatest
                        }
                    }
                }

                val latest = workingLatest
                val cueBall = latest.balls.firstOrNull { it.kind == BallKind.CUE } ?: run {
                    _statusMessage.value = "No cue ball detected — tap Cue to place it"
                    if (!triggeredByAutoFire) showUserToast("No cue ball detected — tap Cue to place it")
                    return@launch
                }

                var solIdxToUse: Int? = pickUnretriedSolutionIndex(
                    result = latest,
                    preferredIndex = selectedSolutionIdx,
                    ignorePrevious = !triggeredByAutoFire,
                )
                val autoPickedSolution = if (triggeredByAutoFire) {
                    TrajectorySolver.selectBestAutoShot(
                        balls = latest.balls,
                        targetGroup = latest.playerGroup,
                        spin = prefs.spinConfig,
                        geometry = latest.geometry,
                    )
                } else null
                val chosenSolution = when {
                    autoPickedSolution != null -> autoPickedSolution
                    triggeredByAutoFire -> {
                        // Fall back to a non-scratching tracked candidate if direct Auto Shot found none
                        val fallback = solIdxToUse?.let { latest.solutions.getOrNull(it) }
                        if (fallback != null && !fallback.simCueScratched && fallback.cutAngleDegrees <= TrajectorySolver.MAX_CUT_ANGLE_DEG) {
                            fallback
                        } else {
                            _statusMessage.value = "Auto Shot: no clean non-scratching shot"
                            return@launch
                        }
                    }
                    else -> {
                        val idx = solIdxToUse ?: run {
                            _statusMessage.value = "Same shot skipped — wait or tap Shoot"
                            showUserToast("No clean shot available — try tapping Shoot again")
                            return@launch
                        }
                        latest.solutions.getOrNull(idx) ?: run {
                            _statusMessage.value = "No ghost-to-pocket shot found"
                            return@launch
                        }
                    }
                }
                if (autoPickedSolution != null) {
                    val matchIdx = latest.solutions.indexOfFirst {
                        it.targetBall.id == autoPickedSolution.targetBall.id &&
                            it.pocket.id == autoPickedSolution.pocket.id &&
                            it.shotType == ShotType.DIRECT
                    }
                    if (matchIdx >= 0) {
                        solIdxToUse = matchIdx
                    } else {
                        solIdxToUse = 0
                        _latestResult.value = latest.copy(
                            solutions = listOf(autoPickedSolution) + latest.solutions,
                        )
                    }
                }
                val resolvedIdx = (solIdxToUse ?: 0).coerceAtLeast(0)
                val previewResult = _latestResult.value ?: latest
                selectedSolutionIdx = resolvedIdx.coerceIn(0, (previewResult.solutions.size - 1).coerceAtLeast(0))

                // Briefly draw the chosen aim line, ghost ball, and predicted cue rest before firing
                if (shootAfterAlign) {
                    _statusMessage.value = "Auto Shot: #${chosenSolution.targetBall.label} → ${chosenSolution.pocket.label} · ${chosenSolution.recommendedPowerPercent}%"
                    withContext(Dispatchers.Main) { refreshOverlayView() }
                    delay(if (prefs.rapidRunOutMode) 300L else 480L)
                    if (triggeredByAutoFire && !currentPrefs.autoFireWhenReady) {
                        _statusMessage.value = "Auto Shot stopped"
                        return@launch
                    }
                }

                val firstAimPoint = if (chosenSolution.shotType == ShotType.KICK && chosenSolution.cuePath.size >= 3) {
                    chosenSolution.cuePath[1]
                } else {
                    chosenSolution.ghostBall
                }

                val plan = ShotGesturePlanner.buildShotGesturePlan(
                    result = _latestResult.value ?: latest,
                    selectedIndex = selectedSolutionIdx,
                    screenWidthPx = screenWidth,
                    screenHeightPx = screenHeight,
                    mode = prefs.autoShootMode,
                    alignBeforeShoot = !shootAfterAlign || prefs.autoAlignBeforeShoot,
                    powerScale = prefs.autoShootPowerScale,
                    pillAvoidRectNorm = computeNormalizedPillRect(),
                    preferSolvedBest = true,
                    useCustomPowerBar = prefs.useCustomPowerBar,
                    powerBarXNorm = prefs.powerBarXNorm,
                    powerBarTopYNorm = prefs.powerBarTopYNorm,
                    powerBarBottomYNorm = prefs.powerBarBottomYNorm,
                    explicitSolution = chosenSolution,
                    powerCurve = prefs.powerCurve,
                ) ?: run {
                    _statusMessage.value = "No ghost-to-pocket shot found"
                    if (!triggeredByAutoFire) showUserToast("No clear ghost-to-pocket shot found")
                    return@launch
                }

                val tx = plan.alignEndX ?: plan.alignStartX
                val ty = plan.alignEndY ?: plan.alignStartY
                var activePlan: ShotGesturePlan = plan
                var workingFrame = latest
                fireController.clearAbortForNewAttempt()
                aimController.resetConvergence()
                val tableGainKey = aimController.buildTableProfileKey(
                    corners = workingFrame.tableCorners ?: prefs.manualTableCorners.takeIf { prefs.hasSavedCalibration },
                    screenWidthPx = screenWidth,
                    screenHeightPx = screenHeight,
                    geometry = workingFrame.geometry,
                )

                if (tx != null && ty != null) {
                    _statusMessage.value = "Aiming Ghost: ${activePlan.shotLabel}"
                    val freshCueStart = workingFrame.balls.firstOrNull { it.kind == BallKind.CUE }?.position
                        ?: cueBall.position
                    val isAimFresh = (System.currentTimeMillis() - lastFreshAimTimestampMs) <= 380L
                    val currentTrackedAngle = if (isAimFresh) workingFrame.detectedAimAngleRad else null

                    val frameWaitMs = if (prefs.rapidRunOutMode) 280L else 380L
                    val postArcSettleMs = if (prefs.rapidRunOutMode) 95L else 135L
                    var sessionGainRatio = feedbackController.orbitGain.coerceIn(0.38f, 2.60f)
                    var lastArcCommandedRad = 0f
                    var lastArcStartScreenRad: Float? = null

                    if (currentTrackedAngle != null) {
                        val curScreenAngle = ShotGesturePlanner.tableAngleToScreenAngle(
                            cueTable = freshCueStart,
                            tableAngleRad = currentTrackedAngle,
                            bounds = workingFrame.tableBounds,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            geometry = workingFrame.geometry,
                            corners = workingFrame.tableCorners,
                        )
                        val freshCuePx = ShotGesturePlanner.tableToScreenPoint(
                            freshCueStart,
                            workingFrame.tableBounds,
                            screenWidth,
                            screenHeight,
                            workingFrame.geometry,
                            corners = workingFrame.tableCorners,
                        )
                        val initialDelta = TrajectorySolver.normalizeAngle(activePlan.targetScreenAngleRad - curScreenAngle)
                        val isFineInit = abs(initialDelta) <= 0.16f
                        val arcPoints = ShotGesturePlanner.buildRotationArc(
                            cuePx = freshCuePx,
                            currentScreenAngleRad = curScreenAngle,
                            targetScreenAngleRad = activePlan.targetScreenAngleRad,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            pillAvoidRectNorm = computeNormalizedPillRect(),
                            gainMultiplier = sessionGainRatio,
                            radiusScale = if (isFineInit) 1.18f else 1.0f,
                        )
                        if (arcPoints.size >= 2) {
                            val arcStartMs = System.currentTimeMillis()
                            val arcResult = dispatchArcWithBackend(arcPoints, if (isFineInit) 115L else 155L, accService, prefs.touchBackend)
                            val arcEndMs = System.currentTimeMillis()
                            lastArcCommandedRad = (initialDelta * sessionGainRatio).coerceIn(-0.95f, 0.95f)
                            lastArcStartScreenRad = curScreenAngle
                            feedbackController.recordMotionSlide(arcStartMs, arcEndMs, -lastArcCommandedRad * 0.5f)
                            smoothedDetectedAimRad = null
                            lastTrackedAimMs = 0L
                            lastFreshAimTimestampMs = 0L
                            isGestureDispatching = false
                            if (!arcResult.first) {
                                _statusMessage.value = arcResult.second
                                return@launch
                            }
                            delay(postArcSettleMs)
                            workingFrame = awaitAimTrackedFrame(arcEndMs + 40L, frameWaitMs + 160L) ?: workingFrame
                        }
                    } else {
                        val tapResult = awaitDispatch { done ->
                            isGestureDispatching = true
                            mainHandler.post { accService.dispatchCleanTap(tx, ty, done) }
                        }
                        smoothedDetectedAimRad = null
                        lastTrackedAimMs = 0L
                        lastFreshAimTimestampMs = 0L
                        isGestureDispatching = false
                        if (!tapResult.first) {
                            _statusMessage.value = tapResult.second
                            if (!triggeredByAutoFire) showUserToast(tapResult.second)
                            return@launch
                        }
                        val doneTs = System.currentTimeMillis()
                        delay(if (prefs.rapidRunOutMode) 115L else 155L)
                        workingFrame = awaitAimTrackedFrame(doneTs + 45L, frameWaitMs + 180L) ?: workingFrame
                        // Retry clean tap once if initial tap landed while game HUD was waking up and aim line didn't appear
                        if (workingFrame.detectedAimAngleRad == null && !isBallsMoving) {
                            val retryRes = awaitDispatch { done ->
                                isGestureDispatching = true
                                mainHandler.post { accService.dispatchCleanTap(tx, ty, done) }
                            }
                            smoothedDetectedAimRad = null
                            lastTrackedAimMs = 0L
                            lastFreshAimTimestampMs = 0L
                            isGestureDispatching = false
                            if (retryRes.first) {
                                val retryTs = System.currentTimeMillis()
                                delay(125L)
                                workingFrame = awaitAimTrackedFrame(retryTs + 45L, frameWaitMs + 220L) ?: workingFrame
                            }
                        }
                    }

                    // Multi-pass closed-loop correction (up to 4 iterations, stops early if error stops improving)
                    feedbackController.reset()
                    var prevIterMs = System.currentTimeMillis()
                    val maxPasses = OverlayAimController.MAX_CORRECTION_ITERATIONS

                    for (iter in 0 until maxPasses) {
                        if (isBallsMoving) break
                        val measuredTableAngle = workingFrame.detectedAimAngleRad ?: break
                        val freshCue = workingFrame.balls.firstOrNull { it.kind == BallKind.CUE }?.position ?: cueBall.position
                        val curScreenAngle = ShotGesturePlanner.tableAngleToScreenAngle(
                            cueTable = freshCue,
                            tableAngleRad = measuredTableAngle,
                            bounds = workingFrame.tableBounds,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            geometry = workingFrame.geometry,
                            corners = workingFrame.tableCorners,
                        )

                        // Learn exact game touch sensitivity ratio immediately from the previous arc move
                        val prevStart = lastArcStartScreenRad
                        if (prevStart != null && abs(lastArcCommandedRad) > 0.015f) {
                            val moved = TrajectorySolver.normalizeAngle(curScreenAngle - prevStart)
                            if (abs(moved) > 0.005f && moved * lastArcCommandedRad > 0f) {
                                val ratio = (abs(lastArcCommandedRad) / abs(moved)).coerceIn(0.32f, 2.75f)
                                sessionGainRatio = (sessionGainRatio * 0.35f + ratio * 0.65f).coerceIn(0.32f, 2.75f)
                            }
                        }

                        val lineVerified = TrajectorySolver.verifyCueGhostPocketLine(
                            balls = workingFrame.balls,
                            cuePos = freshCue,
                            aimAngleRad = measuredTableAngle,
                            ghostBall = chosenSolution.ghostBall,
                            expectedPocketId = chosenSolution.pocket.id,
                            includeCushions = prefs.cushionShots,
                            includeCombos = prefs.comboShots,
                            spin = prefs.spinConfig,
                            geometry = workingFrame.geometry,
                            firstAimTargetPoint = firstAimPoint,
                        )

                        val targetScreenAngle = ShotGesturePlanner.tableAngleToScreenAngle(
                            cueTable = freshCue,
                            tableAngleRad = activePlan.targetTableAngleRad,
                            bounds = workingFrame.tableBounds,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            geometry = workingFrame.geometry,
                            corners = workingFrame.tableCorners,
                        )

                        val nowIterMs = System.currentTimeMillis()
                        val dtSec = ((nowIterMs - prevIterMs).coerceIn(32L, 180L)) / 1000f
                        prevIterMs = nowIterMs

                        val step = feedbackController.update(
                            measuredAngleRad = curScreenAngle,
                            targetAngleRad = targetScreenAngle,
                            dtSec = dtSec,
                            pocketLineVerified = lineVerified,
                            nowMs = nowIterMs,
                            blindnessFraction = lastMotionEstimate.blindnessFraction,
                        )
                        publishTelemetry(step.commandDeltaRad, step.errorDeg, sessionGainRatio, step.isLocked)

                        // Persist learned gain & delay keyed by table size + orientation (drift clamped inside repo)
                        if (step.responseConfidence >= 0.45f && nowIterMs - lastSavedGainMs >= 4000L) {
                            lastSavedGainMs = nowIterMs
                            val learnedG = sessionGainRatio
                            val learnedD = step.learnedDelayMs
                            serviceScope.launch {
                                settingsRepo.saveLearnedCameraResponse(learnedG, learnedD, tableGainKey)
                            }
                        }

                        if (step.shouldLiftBackoff) {
                            _statusMessage.value = "Game ignored touch — backing off briefly"
                            break
                        }
                        if (step.isLocked || step.oneCorrectionDone) break
                        val angleErrRad = abs(TrajectorySolver.normalizeAngle(targetScreenAngle - curScreenAngle))
                        if (lineVerified && angleErrRad <= 0.015f) break
                        if (!aimController.shouldContinueCorrection(angleErrRad, iter)) break

                        val freshCuePx = ShotGesturePlanner.tableToScreenPoint(
                            freshCue,
                            workingFrame.tableBounds,
                            screenWidth,
                            screenHeight,
                            workingFrame.geometry,
                            corners = workingFrame.tableCorners,
                        )
                        val directDelta = TrajectorySolver.normalizeAngle(targetScreenAngle - curScreenAngle)
                        val useDelta: Float
                        val arcGain: Float
                        if (iter >= 1) {
                            // Use calibrated secant ratio exactly once for crisp convergence
                            useDelta = (directDelta * 0.92f).coerceIn(-0.95f, 0.95f)
                            arcGain = sessionGainRatio
                        } else {
                            // step.commandDeltaRad already includes orbitGain, stability damping, and safety cap
                            useDelta = step.commandDeltaRad
                            arcGain = 1.0f
                        }
                        val isFine = abs(useDelta * arcGain) <= 0.16f
                        val fineArc = ShotGesturePlanner.buildRotationArc(
                            cuePx = freshCuePx,
                            currentScreenAngleRad = curScreenAngle,
                            targetScreenAngleRad = curScreenAngle + useDelta,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                            pillAvoidRectNorm = computeNormalizedPillRect(),
                            gainMultiplier = arcGain,
                            radiusScale = if (isFine) 1.15f else 1.0f,
                        )
                        if (fineArc.size < 2) break

                        _statusMessage.value = "Locking #${chosenSolution.targetBall.label} (${iter + 1}) err=${"%.1f".format(step.errorDeg)}°"
                        val arcDur = if (isFine) 110L else 150L
                        val fineRes = dispatchArcWithBackend(fineArc, arcDur, accService, prefs.touchBackend)
                        val arcEndMs = System.currentTimeMillis()
                        lastArcCommandedRad = (useDelta * arcGain).coerceIn(-0.95f, 0.95f)
                        lastArcStartScreenRad = curScreenAngle
                        smoothedDetectedAimRad = null
                        lastTrackedAimMs = 0L
                        lastFreshAimTimestampMs = 0L
                        isGestureDispatching = false
                        if (!fineRes.first) break
                        delay(postArcSettleMs)
                        workingFrame = awaitAimTrackedFrame(arcEndMs + 40L, frameWaitMs + 160L) ?: workingFrame
                    }

                    if (!shootAfterAlign) {
                        _statusMessage.value = "Aimed ${activePlan.shotLabel}"
                        return@launch
                    }
                }

                if (shootAfterAlign) {
                    // Only shoot when balls are still stopped & line (when tracked) passes Cue -> Ghost/Rail -> Pocket
                    if (isBallsMoving) {
                        val reason = "Waiting: balls moved — aborted shot"
                        val gates = fireController.evaluateGates(workingFrame, prefs, true, true, false)
                        _gateChecklist.value = fireController.recordAbort(reason, gates, targetLabel = chosenSolution.targetBall.label)
                        _statusMessage.value = reason
                        return@launch
                    }
                    // Ensure we evaluate a fresh post-aim frame with tracked cue line before committing pullback
                    if (workingFrame.detectedAimAngleRad == null ||
                        (System.currentTimeMillis() - lastFreshAimTimestampMs) > 220L
                    ) {
                        val refreshed = awaitAimTrackedFrame(System.currentTimeMillis(), 420L)
                        if (refreshed != null) {
                            workingFrame = refreshed
                        }
                    }

                    val verifyAngle = workingFrame.detectedAimAngleRad
                    if (verifyAngle == null) {
                        if (prefs.matchPreExistingLine) {
                            val reason = "Not shooting: game aim line not seen"
                            val gates = fireController.evaluateGates(workingFrame, prefs, isBallsMoving, true, false)
                            _gateChecklist.value = fireController.recordAbort(reason, gates, targetLabel = chosenSolution.targetBall.label)
                            _statusMessage.value = reason
                            if (!triggeredByAutoFire) {
                                showUserToast("Can't see game aim line — tap Recal or turn off Match aim line in Settings")
                            }
                            return@launch
                        }
                    } else {
                        val verifyCue = workingFrame.balls.firstOrNull { it.kind == BallKind.CUE }?.position ?: cueBall.position
                        var verified = TrajectorySolver.verifyCueGhostPocketLine(
                            balls = workingFrame.balls,
                            cuePos = verifyCue,
                            aimAngleRad = verifyAngle,
                            ghostBall = chosenSolution.ghostBall,
                            expectedPocketId = chosenSolution.pocket.id,
                            includeCushions = prefs.cushionShots,
                            includeCombos = prefs.comboShots,
                            spin = prefs.spinConfig,
                            geometry = workingFrame.geometry,
                            firstAimTargetPoint = firstAimPoint,
                        )
                        // One quick recovery micro-nudge if nearly aligned (within ~5°) instead of aborting
                        if (!verified && !isBallsMoving) {
                            val curScr = ShotGesturePlanner.tableAngleToScreenAngle(
                                cueTable = verifyCue,
                                tableAngleRad = verifyAngle,
                                bounds = workingFrame.tableBounds,
                                screenWidthPx = screenWidth,
                                screenHeightPx = screenHeight,
                                geometry = workingFrame.geometry,
                                corners = workingFrame.tableCorners,
                            )
                            val tgtScr = ShotGesturePlanner.tableAngleToScreenAngle(
                                cueTable = verifyCue,
                                tableAngleRad = activePlan.targetTableAngleRad,
                                bounds = workingFrame.tableBounds,
                                screenWidthPx = screenWidth,
                                screenHeightPx = screenHeight,
                                geometry = workingFrame.geometry,
                                corners = workingFrame.tableCorners,
                            )
                            val missRad = TrajectorySolver.normalizeAngle(tgtScr - curScr)
                            if (abs(missRad) in 0.008f..0.095f) {
                                val cuePt = ShotGesturePlanner.tableToScreenPoint(
                                    verifyCue,
                                    workingFrame.tableBounds,
                                    screenWidth,
                                    screenHeight,
                                    workingFrame.geometry,
                                    corners = workingFrame.tableCorners,
                                )
                                val nudgeArc = ShotGesturePlanner.buildRotationArc(
                                    cuePx = cuePt,
                                    currentScreenAngleRad = curScr,
                                    targetScreenAngleRad = tgtScr,
                                    screenWidthPx = screenWidth,
                                    screenHeightPx = screenHeight,
                                    pillAvoidRectNorm = computeNormalizedPillRect(),
                                    gainMultiplier = feedbackController.orbitGain.coerceIn(0.45f, 1.9f),
                                    radiusScale = 1.15f,
                                )
                                if (nudgeArc.size >= 2) {
                                    val nudgeTs = System.currentTimeMillis()
                                    dispatchArcWithBackend(nudgeArc, 105L, accService, prefs.touchBackend)
                                    isGestureDispatching = false
                                    delay(95L)
                                    val nudged = awaitAimTrackedFrame(nudgeTs + 35L, 380L)
                                    if (nudged?.detectedAimAngleRad != null) {
                                        workingFrame = nudged
                                        val nCue = nudged.balls.firstOrNull { it.kind == BallKind.CUE }?.position ?: verifyCue
                                        verified = TrajectorySolver.verifyCueGhostPocketLine(
                                            balls = nudged.balls,
                                            cuePos = nCue,
                                            aimAngleRad = nudged.detectedAimAngleRad,
                                            ghostBall = chosenSolution.ghostBall,
                                            expectedPocketId = chosenSolution.pocket.id,
                                            includeCushions = prefs.cushionShots,
                                            includeCombos = prefs.comboShots,
                                            spin = prefs.spinConfig,
                                            geometry = nudged.geometry,
                                            firstAimTargetPoint = firstAimPoint,
                                        )
                                    }
                                }
                            }
                        }
                        if (!verified) {
                            val finalAngle = workingFrame.detectedAimAngleRad ?: verifyAngle
                            val errDeg = Math.toDegrees(abs(TrajectorySolver.normalizeAngle(activePlan.targetTableAngleRad - finalAngle)).toDouble()).toFloat()
                            val reason = "Not shooting: aim off by ${"%.1f".format(errDeg)} degrees"
                            val gates = fireController.evaluateGates(workingFrame, prefs, isBallsMoving, true, false, errDeg)
                            _gateChecklist.value = fireController.recordAbort(reason, gates, aimErrorDeg = errDeg, targetLabel = chosenSolution.targetBall.label)
                            _statusMessage.value = reason
                            return@launch
                        }
                    }

                    // Re-anchor pullback strictly onto the exact chosenSolution (never a reordered ball!)
                    val latestCuePlan = ShotGesturePlanner.buildShotGesturePlan(
                        result = workingFrame,
                        selectedIndex = selectedSolutionIdx,
                        screenWidthPx = screenWidth,
                        screenHeightPx = screenHeight,
                        mode = prefs.autoShootMode,
                        alignBeforeShoot = false,
                        powerScale = prefs.autoShootPowerScale,
                        pillAvoidRectNorm = computeNormalizedPillRect(),
                        preferSolvedBest = true,
                        useCustomPowerBar = prefs.useCustomPowerBar,
                        powerBarXNorm = prefs.powerBarXNorm,
                        powerBarTopYNorm = prefs.powerBarTopYNorm,
                        powerBarBottomYNorm = prefs.powerBarBottomYNorm,
                        explicitSolution = chosenSolution,
                        powerCurve = prefs.powerCurve,
                    )
                    if (latestCuePlan != null) {
                        activePlan = latestCuePlan
                    }

                    val simPrefix = if (chosenSolution.simVerified) "SIM ✓ " else ""
                    _statusMessage.value = "${simPrefix}Firing ${activePlan.shotLabel} · ${activePlan.powerPercent}%"
                    withContext(Dispatchers.Main) { updateStatusDot() }
                    val pullResult = dispatchPullWithBackend(activePlan, accService, prefs.touchBackend)
                    isGestureDispatching = false
                    if (pullResult.first) {
                        turnTracker.onMyShotFired(workingFrame.balls)
                        lastAttemptedShot = AttemptedShotSignature(
                            cuePos = cueBall.position,
                            targetPos = chosenSolution.targetBall.position,
                            pocketId = chosenSolution.pocket.id,
                            shotType = chosenSolution.shotType,
                            ballCount = latest.balls.size,
                            timestampMs = System.currentTimeMillis(),
                        )
                        ballsMovedSinceLastShot = false
                        isBallsMoving = true
                        ballsStoppedSinceMs = 0L
                    }
                    _statusMessage.value = pullResult.second
                    if (!pullResult.first && !triggeredByAutoFire) showUserToast(pullResult.second)
                    delay(260L)
                }
            } finally {
                isGestureDispatching = false
                isAutoShootInFlight = false
                mainHandler.post { updateStatusDot() }
            }
        }
    }

    private suspend fun awaitDispatch(
        block: ((Boolean, String) -> Unit) -> Unit,
    ): Pair<Boolean, String> {
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        block { ok, msg -> deferred.complete(ok to msg) }
        return withTimeoutOrNull(2400L) { deferred.await() } ?: (false to "Gesture timeout")
    }

    private suspend fun dispatchArcWithBackend(
        arcPoints: List<Vec2>,
        durationMs: Long,
        accService: CueSightAccessibilityService,
        backend: TouchBackend,
    ): Pair<Boolean, String> {
        if (backend == TouchBackend.ROOT_UINPUT_HELPER) {
            isGestureDispatching = true
            val ok = withContext(Dispatchers.IO) {
                val delayMs = (durationMs / arcPoints.size.coerceAtLeast(1)).coerceIn(8L, 28L)
                TouchInjector.tryDispatchRootVirtualDrag(applicationContext, arcPoints, screenWidth, screenHeight, delayMs)
            }
            if (ok) return true to "Arc rotated (uinput)"
        }
        return awaitDispatch { done ->
            isGestureDispatching = true
            mainHandler.post { accService.dispatchArcRotation(arcPoints, durationMs, done) }
        }
    }

    private suspend fun dispatchPullWithBackend(
        plan: ShotGesturePlan,
        accService: CueSightAccessibilityService,
        backend: TouchBackend,
    ): Pair<Boolean, String> {
        if (backend == TouchBackend.ROOT_UINPUT_HELPER) {
            isGestureDispatching = true
            val points = TouchInjector.buildPullPoints(plan, steps = 12)
            val ok = withContext(Dispatchers.IO) {
                val delayMs = (plan.pullDurationMs / points.size.coerceAtLeast(1)).coerceIn(10L, 42L)
                TouchInjector.tryDispatchRootVirtualDrag(applicationContext, points, screenWidth, screenHeight, delayMs)
            }
            if (ok) return true to "Shot fired (uinput)"
        }
        return awaitDispatch { done ->
            isGestureDispatching = true
            mainHandler.post { accService.dispatchPullStroke(plan, done) }
        }
    }

    private suspend fun dispatchMoveWithBackend(
        plan: com.example.accessibility.BallInHandMovePlan,
        accService: CueSightAccessibilityService,
        backend: TouchBackend,
    ): Pair<Boolean, String> {
        if (backend == TouchBackend.ROOT_UINPUT_HELPER) {
            isGestureDispatching = true
            val points = TouchInjector.buildMovePoints(plan, steps = 10)
            val ok = withContext(Dispatchers.IO) {
                val delayMs = (plan.durationMs / points.size.coerceAtLeast(1)).coerceIn(10L, 38L)
                TouchInjector.tryDispatchRootVirtualDrag(applicationContext, points, screenWidth, screenHeight, delayMs)
            }
            if (ok) return true to "Cue ball placed (uinput)"
        }
        return awaitDispatch { done ->
            isGestureDispatching = true
            mainHandler.post { accService.dispatchBallInHandMove(plan, done) }
        }
    }

    private fun publishTelemetry(
        lastCommandRad: Float = _feedbackTelemetry.value.lastCommandRad,
        errorDeg: Float = feedbackController.lastErrorDeg,
        gain: Float = feedbackController.orbitGain,
        locked: Boolean = feedbackController.isLocked,
    ) {
        val visProbe = VisionBackendEngine.probe(applicationContext, currentPrefs.visionBackend, currentPrefs.importedModelName)
        val touchProbe = TouchInjector.probe(applicationContext, currentPrefs.touchBackend)
        val mot = lastMotionEstimate
        _feedbackTelemetry.value = CameraFeedbackTelemetry(
            errorDeg = errorDeg,
            measuredGain = gain,
            learnedDelayMs = feedbackController.estimator.learnedDelayMs,
            responseConfidence = feedbackController.estimator.confidence,
            stabilityFactor = feedbackController.stabilityFactor,
            motionQuality = mot.quality,
            blindnessFraction = mot.blindnessFraction,
            resultAgeMs = lastResultAgeMs,
            droppedFrames = frameMailbox.peekDroppedCount(),
            thermalStatusLabel = lastThermalLabel,
            passCount = feedbackController.passCount,
            isLocked = locked,
            isBackingOff = feedbackController.isBackingOff,
            lastCommandRad = lastCommandRad,
            activeBackendLabel = visProbe.effective.shortLabel,
            activeTouchLabel = touchProbe.effective.shortLabel,
            fps = smoothedFps,
        )
    }

    private fun refreshThermalPacing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> {
                    lastThermalLabel = "OK"
                    lastThermalIntervalMs = 75L
                }
                PowerManager.THERMAL_STATUS_MODERATE -> {
                    lastThermalLabel = "WARM"
                    lastThermalIntervalMs = 115L
                }
                PowerManager.THERMAL_STATUS_SEVERE, PowerManager.THERMAL_STATUS_CRITICAL -> {
                    lastThermalLabel = "HOT"
                    lastThermalIntervalMs = 165L
                }
                else -> {
                    lastThermalLabel = "COOL"
                    lastThermalIntervalMs = 200L
                }
            }
        }
    }

    private fun computeTouchAreaCenterNorm(res: VisionFrameResult?): Vec2? {
        val prefs = currentPrefs
        val bounds = res?.tableBounds ?: prefs.manualTableBounds
        return if (prefs.autoShootMode != com.example.model.AutoShootMode.CUE_PULLBACK) {
            val rect = ShotGesturePlanner.buildPowerBarRect(prefs, bounds, screenWidth, screenHeight)
            Vec2(
                (rect.barX / screenWidth.coerceAtLeast(1)).coerceIn(0.03f, 0.97f),
                (((rect.topY + rect.bottomY) * 0.5f) / screenHeight.coerceAtLeast(1)).coerceIn(0.08f, 0.92f),
            )
        } else {
            val cue = res?.balls?.firstOrNull { it.kind == BallKind.CUE }?.position ?: return null
            val geom = res.geometry
            val cuePx = ShotGesturePlanner.tableToScreenPoint(cue, bounds, screenWidth, screenHeight, geom, corners = res.tableCorners)
            val aimRad = res.detectedAimAngleRad ?: res.solutions.firstOrNull()?.recommendedAngleRad ?: 0f
            val screenAim = ShotGesturePlanner.tableAngleToScreenAngle(cue, aimRad, bounds, screenWidth, screenHeight, geom, corners = res.tableCorners)
            Vec2(
                ((cuePx.x - cos(screenAim) * dp(58f)) / screenWidth.coerceAtLeast(1)).coerceIn(0.05f, 0.95f),
                ((cuePx.y - sin(screenAim) * dp(58f)) / screenHeight.coerceAtLeast(1)).coerceIn(0.08f, 0.92f),
            )
        }
    }

    private suspend fun awaitFreshFrame(timeoutMs: Long): VisionFrameResult? {
        val signal = CompletableDeferred<VisionFrameResult>()
        nextFrameDeferred = signal
        return withTimeoutOrNull(timeoutMs) { signal.await() }
    }

    private suspend fun awaitFreshFrameAfter(minTimestampMs: Long, timeoutMs: Long): VisionFrameResult? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var latestCandidate: VisionFrameResult? = null
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return latestCandidate
            val frame = awaitFreshFrame(minOf(remaining, 220L)) ?: return latestCandidate
            latestCandidate = frame
            if (lastAnalysisMs >= minTimestampMs) return frame
        }
    }

    /**
     * Waits for a post-gesture frame that has a tracked game aim line ([VisionFrameResult.detectedAimAngleRad]),
     * falling back to the freshest post-gesture frame if none appears before [timeoutMs].
     */
    private suspend fun awaitAimTrackedFrame(minTimestampMs: Long, timeoutMs: Long): VisionFrameResult? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var latestCandidate: VisionFrameResult? = null
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return latestCandidate
            val frame = awaitFreshFrame(minOf(remaining, 220L)) ?: return latestCandidate
            if (lastAnalysisMs >= minTimestampMs) {
                latestCandidate = frame
                if (frame.detectedAimAngleRad != null) return frame
            }
        }
    }

    private fun setOverlayEditMode(nextMode: OverlayEditMode, savePending: Boolean) {
        val prevMode = editMode
        val trajView = trajectoryView ?: return
        val lp = trajectoryLayoutParams ?: return

        if (isPillCollapsed && nextMode != OverlayEditMode.NONE) {
            toggleCollapsePill(false)
        }

        if (savePending && prevMode != OverlayEditMode.NONE && prevMode != nextMode) {
            when (prevMode) {
                OverlayEditMode.EDIT_TABLE -> {
                    val editedCorners = trajView.getEditableCorners()
                    val editedCue = trajView.getEditableCuePos()
                    consecutiveDriftCount = 0
                    _needsRecalibration.value = false
                    _isLocked.value = true
                    serviceScope.launch {
                        settingsRepo.saveCalibrationSnapshot(
                            corners = editedCorners,
                            cuePosition = editedCue,
                            useManualCueBall = currentPrefs.useManualCueBall,
                            aimAngleRad = currentPrefs.manualAimAngleRad,
                            useManualAim = currentPrefs.useManualAim,
                            lockCalibration = true,
                        )
                    }
                }
                OverlayEditMode.EDIT_CUE -> {
                    val editedCue = trajView.getEditableCuePos()
                    val editedAngle = trajView.getEditableAimAngle()
                    val aimChanged = trajView.wasAimEditedDuringSession()
                    serviceScope.launch {
                        settingsRepo.setManualCuePosition(editedCue, enabled = true)
                        if (aimChanged) {
                            settingsRepo.setManualAimAngle(editedAngle, enabled = true)
                        }
                    }
                }
                OverlayEditMode.NONE -> Unit
            }
        }

        editMode = nextMode
        when (nextMode) {
            OverlayEditMode.NONE -> {
                lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                trajView.setEditMode(OverlayEditMode.NONE)
                tableButtonView?.text = if (_needsRecalibration.value && !currentPrefs.isCalibrationLocked) "Recal!" else "Recal"
                cueButtonView?.text = "Cue"
                autoResetButtonView?.visibility = View.GONE
            }
            OverlayEditMode.EDIT_TABLE -> {
                lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                consecutiveDriftCount = 0
                _needsRecalibration.value = false
                serviceScope.launch { settingsRepo.beginRecalibration() }
                val startCorners = if (currentPrefs.hasSavedCalibration || currentPrefs.useManualTableBounds) {
                    currentPrefs.manualTableCorners
                } else {
                    _latestResult.value?.tableBounds?.let { TableCorners.fromRect(it) }
                        ?: currentPrefs.manualTableCorners
                }
                trajView.setEditMode(
                    mode = OverlayEditMode.EDIT_TABLE,
                    initialBounds = startCorners.toNormalizedRect(),
                    initialCorners = startCorners,
                )
                tableButtonView?.text = "Done"
                cueButtonView?.text = "Cue"
                autoResetButtonView?.visibility = View.VISIBLE
                _statusMessage.value = "Drag 4 corners to rails, then tap Done"
            }
            OverlayEditMode.EDIT_CUE -> {
                lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                val startBounds = if (currentPrefs.hasSavedCalibration || currentPrefs.useManualTableBounds) {
                    currentPrefs.manualTableBounds
                } else {
                    _latestResult.value?.tableBounds ?: currentPrefs.manualTableBounds
                }
                val startCue = if (currentPrefs.useManualCueBall) {
                    currentPrefs.manualCuePosition
                } else {
                    _latestResult.value?.balls?.firstOrNull { it.kind == BallKind.CUE }?.position
                        ?: currentPrefs.manualCuePosition
                }
                val startAim = if (currentPrefs.useManualAim) {
                    currentPrefs.manualAimAngleRad
                } else {
                    _latestResult.value?.detectedAimAngleRad
                        ?: _latestResult.value?.solutions?.getOrNull(selectedSolutionIdx)?.recommendedAngleRad
                        ?: currentPrefs.manualAimAngleRad
                }
                trajView.setEditMode(
                    mode = OverlayEditMode.EDIT_CUE,
                    initialBounds = startBounds,
                    initialCorners = currentPrefs.manualTableCorners,
                    initialCuePos = startCue,
                    initialAimAngleRad = startAim,
                )
                tableButtonView?.text = "Recal"
                cueButtonView?.text = "Done"
                autoResetButtonView?.visibility = View.VISIBLE
                _statusMessage.value = "Drag cue ball or aim reticle"
            }
        }
        updateLockButtonStyle()
        updateOverlayLayerVisibility()
        runCatching { windowManager.updateViewLayout(trajView, lp) }
    }

    private fun updateOverlayLayerVisibility() {
        val useImGui = editMode == OverlayEditMode.NONE &&
            currentPrefs.overlayRenderMode == OverlayRenderMode.IMGUI_TEXTURE_VIEW
        trajectoryView?.visibility = if (useImGui) View.INVISIBLE else View.VISIBLE
        imguiOverlayView?.visibility = if (useImGui) View.VISIBLE else View.INVISIBLE
        if (useImGui) {
            imguiOverlayView?.renderNow()
        }
    }

    private fun updateLockButtonStyle() {
        val btn = lockButtonView ?: return
        val bg = btn.background as? GradientDrawable
        when {
            editMode != OverlayEditMode.NONE -> {
                btn.text = "✓"
                btn.setTextColor(Color.rgb(6, 22, 17))
                bg?.setColor(Color.rgb(28, 232, 181))
            }
            currentPrefs.isCalibrationLocked -> {
                btn.text = "🔒"
                btn.setTextColor(Color.rgb(6, 22, 17))
                bg?.setColor(Color.rgb(255, 196, 64))
            }
            else -> {
                btn.text = "🔓"
                btn.setTextColor(Color.rgb(111, 255, 233))
                bg?.setColor(Color.argb(195, 25, 38, 34))
            }
        }
        if (editMode == OverlayEditMode.NONE) {
            val recalBtn = tableButtonView
            val recalBg = recalBtn?.background as? GradientDrawable
            if (recalBtn != null) {
                if (_needsRecalibration.value && !currentPrefs.isCalibrationLocked) {
                    recalBtn.text = "Recal!"
                    recalBtn.setTextColor(Color.rgb(6, 22, 17))
                    recalBg?.setColor(Color.rgb(255, 196, 64))
                } else {
                    recalBtn.text = "Recal"
                    recalBtn.setTextColor(Color.rgb(220, 248, 255))
                    recalBg?.setColor(Color.argb(195, 25, 38, 34))
                }
            }
        }
        updateStatusDot()
    }

    private fun updateStatusDot() {
        val dotBg = statusDotView?.background as? GradientDrawable ?: return
        val latest = _latestResult.value
        val hasCue = latest?.balls?.any { it.kind == BallKind.CUE } == true
        val color = when {
            _needsRecalibration.value && !currentPrefs.isCalibrationLocked -> Color.rgb(255, 196, 64)
            isBallsMoving -> Color.rgb(255, 196, 64)
            latest == null || (!latest.isTableLocked && !latest.isManualTable) || !hasCue -> Color.rgb(255, 196, 64)
            latest.isAimLineTracked -> Color.rgb(0, 229, 255)
            else -> Color.rgb(28, 232, 181)
        }
        dotBg.setColor(color)

        val turnBtn = turnGroupButtonView
        val turnBg = turnBtn?.background as? GradientDrawable
        if (turnBtn != null) {
            val shownTurn = latest?.turnOwner ?: turnTracker.turnOwner
            val shownGroup = latest?.playerGroup ?: turnTracker.playerGroup
            val shownBih = latest?.ballInHandState ?: turnTracker.ballInHand
            when (shownBih) {
                BallInHandState.MY_BALL_IN_HAND -> {
                    turnBtn.text = "BIH·${shownGroup.shortLabel}"
                    turnBtn.setTextColor(Color.rgb(6, 22, 17))
                    turnBg?.setColor(Color.rgb(218, 128, 255))
                }
                BallInHandState.OPPONENT_BALL_IN_HAND -> {
                    turnBtn.text = "OP·BIH"
                    turnBtn.setTextColor(Color.rgb(255, 196, 196))
                    turnBg?.setColor(Color.argb(205, 84, 30, 34))
                }
                BallInHandState.NONE -> {
                    val baseTurn = when (shownTurn) {
                        TurnOwner.MY_TURN -> "ME"
                        TurnOwner.OPPONENT_TURN -> "OPP"
                        TurnOwner.UNKNOWN -> "TURN"
                    }
                    val label = if (shownGroup == BallGroup.OPEN) baseTurn else "$baseTurn·${shownGroup.shortLabel}"
                    turnBtn.text = label
                    when (shownTurn) {
                        TurnOwner.MY_TURN -> {
                            turnBtn.setTextColor(Color.rgb(6, 22, 17))
                            turnBg?.setColor(Color.rgb(28, 232, 181))
                        }
                        TurnOwner.OPPONENT_TURN -> {
                            turnBtn.setTextColor(Color.rgb(255, 214, 112))
                            turnBg?.setColor(Color.argb(225, 118, 68, 22))
                        }
                        TurnOwner.UNKNOWN -> {
                            turnBtn.setTextColor(Color.rgb(188, 240, 232))
                            turnBg?.setColor(Color.argb(195, 25, 38, 34))
                        }
                    }
                }
            }
        }

        modeButtonView?.let { mBtn ->
            mBtn.text = shortShootModeLabel(currentPrefs.autoShootMode)
            val mBg = mBtn.background as? GradientDrawable
            if (currentPrefs.autoShootMode == AutoShootMode.CUE_PULLBACK) {
                mBtn.setTextColor(Color.rgb(255, 226, 150))
                mBg?.setColor(Color.argb(200, 48, 42, 26))
            } else {
                mBtn.setTextColor(Color.rgb(180, 234, 255))
                mBg?.setColor(Color.argb(205, 24, 48, 62))
            }
        }

        autoFireButtonView?.let { aBtn ->
            val aBg = aBtn.background as? GradientDrawable
            if (currentPrefs.autoFireWhenReady) {
                aBtn.text = "Auto●"
                aBtn.setTextColor(Color.rgb(6, 22, 17))
                aBg?.setColor(Color.rgb(28, 232, 181))
            } else {
                aBtn.text = "Auto Shot"
                aBtn.setTextColor(Color.argb(215, 214, 232, 226))
                aBg?.setColor(Color.argb(200, 28, 42, 38))
            }
        }
        updateStatusBanner(_statusMessage.value)

        val activeRay = latest?.activeCushionRay
        val activeSol = latest?.solutions?.getOrNull(selectedSolutionIdx) ?: latest?.solutions?.firstOrNull()
        val shownPower = activeRay?.recommendedPowerPercent ?: activeSol?.recommendedPowerPercent
        val pwrView = powerLabelView
        if (pwrView != null) {
            if (!isPillCollapsed && editMode == OverlayEditMode.NONE) {
                when {
                    _needsRecalibration.value && !currentPrefs.isCalibrationLocked -> {
                        pwrView.text = ">10px"
                        pwrView.setTextColor(Color.rgb(255, 196, 64))
                    }
                    isBallsMoving -> {
                        pwrView.text = "Moving"
                        pwrView.setTextColor(Color.rgb(255, 196, 64))
                    }
                    latest == null || (!latest.isTableLocked && !latest.isManualTable) -> {
                        pwrView.text = "No Table"
                        pwrView.setTextColor(Color.rgb(255, 196, 64))
                    }
                    latest.ballInHandState == BallInHandState.OPPONENT_BALL_IN_HAND && currentPrefs.respectTurnDetection -> {
                        pwrView.text = "Opp BIH"
                        pwrView.setTextColor(Color.rgb(255, 165, 165))
                    }
                    latest.turnOwner == TurnOwner.OPPONENT_TURN && currentPrefs.respectTurnDetection -> {
                        pwrView.text = "Opp Turn"
                        pwrView.setTextColor(Color.rgb(255, 196, 64))
                    }
                    !hasCue -> {
                        pwrView.text = "No Cue"
                        pwrView.setTextColor(Color.rgb(255, 196, 64))
                    }
                    latest.ballInHandState == BallInHandState.MY_BALL_IN_HAND -> {
                        val bihPwr = latest.bestBallInHandPlacement?.solution?.recommendedPowerPercent ?: shownPower
                        pwrView.text = if (bihPwr != null) "BIH·$bihPwr%" else "BIH"
                        pwrView.setTextColor(Color.rgb(218, 128, 255))
                    }
                    shownPower != null -> {
                        val potStr = activeSol?.let { "·${it.potProbabilityPercent}%" }.orEmpty()
                        pwrView.text = if (currentPrefs.isCalibrationLocked) "🔒$shownPower%" else "$shownPower%$potStr"
                        pwrView.setTextColor(Color.rgb(111, 255, 233))
                    }
                    else -> {
                        pwrView.text = "No Shot"
                        pwrView.setTextColor(Color.argb(210, 220, 226, 224))
                    }
                }
                pwrView.visibility = View.VISIBLE
            } else {
                pwrView.visibility = View.GONE
            }
        }

        val accReady = CueSightAccessibilityService.isEnabledInSettings(this)
        val aimBtn = aimButtonView
        val aimBg = aimBtn?.background as? GradientDrawable
        if (aimBtn != null) {
            if (accReady) {
                aimBtn.setTextColor(Color.rgb(111, 255, 233))
                aimBg?.setColor(Color.argb(210, 26, 48, 42))
            } else {
                aimBtn.setTextColor(Color.argb(180, 200, 214, 210))
                aimBg?.setColor(Color.argb(180, 34, 38, 36))
            }
        }

        val shootBtn = shootButtonView
        val shootBg = shootBtn?.background as? GradientDrawable
        if (shootBtn != null) {
            when {
                isAutoShootInFlight -> {
                    shootBtn.text = "..."
                    shootBtn.setTextColor(Color.rgb(6, 22, 17))
                    shootBg?.setColor(Color.rgb(255, 196, 64))
                }
                accReady -> {
                    shootBtn.text = "Shoot"
                    shootBtn.setTextColor(Color.rgb(6, 22, 17))
                    shootBg?.setColor(Color.rgb(0, 229, 255))
                }
                else -> {
                    shootBtn.text = "Shoot*"
                    shootBtn.setTextColor(Color.rgb(255, 214, 112))
                    shootBg?.setColor(Color.argb(195, 42, 46, 36))
                }
            }
        }
    }

    private fun applyImmediateCalibrationRender(prefs: AppPreferences) {
        if (!prefs.hasSavedCalibration && !prefs.useManualTableBounds) return
        val bounds = prefs.manualTableCorners.toNormalizedRect()
        val geom = TableGeometry.fromScreenBounds(
            bounds = bounds,
            displayWidthPx = screenWidth,
            displayHeightPx = screenHeight,
        )
        val clampedCue = Vec2(
            prefs.manualCuePosition.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            prefs.manualCuePosition.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
        val cueBall = PoolBall(
            id = 0,
            number = 0,
            kind = BallKind.CUE,
            position = clampedCue,
            displayColor = ComposeColor(0xFFF7F9F8),
            label = "Cue",
            confidence = 1.0f,
        )
        val balls = listOf(cueBall)
        val aimAngle = if (prefs.useManualAim) prefs.manualAimAngleRad else 0f
        val activeRay = TrajectorySolver.traceCushionShotRay(
            balls = balls,
            cuePos = clampedCue,
            aimAngleRad = aimAngle,
            includeCushions = prefs.cushionShots,
            includeCombos = prefs.comboShots,
            spin = prefs.spinConfig,
            maxBounces = 2,
            geometry = geom,
        )
        _latestResult.value = VisionFrameResult(
            tableBounds = bounds,
            geometry = geom,
            balls = balls,
            solutions = emptyList(),
            activeCushionRay = activeRay,
            detectedAimAngleRad = null,
            isAimLineTracked = false,
            feltCoveragePercent = 100,
            processingTimeMs = 1L,
            isTableLocked = true,
            isManualTable = true,
            isManualCue = prefs.useManualCueBall,
            frameWidth = screenWidth,
            frameHeight = screenHeight,
        )
        refreshOverlayView()
    }

    private fun recomputeFromLatestWhenIdle() {
        val latest = _latestResult.value ?: return
        val prefs = currentPrefs
        val hasSavedBounds = prefs.hasSavedCalibration || prefs.useManualTableBounds
        val updatedBounds = if (hasSavedBounds) prefs.manualTableCorners.toNormalizedRect() else latest.tableBounds
        val geom = TableGeometry.fromScreenBounds(
            bounds = updatedBounds,
            displayWidthPx = screenWidth,
            displayHeightPx = screenHeight,
            ballRadius = latest.geometry.ballRadius,
            detectedPockets = if (hasSavedBounds) null else latest.geometry.detectedPockets,
        )
        val updatedBalls = if (prefs.useManualCueBall) {
            val clampedCue = Vec2(
                prefs.manualCuePosition.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
                prefs.manualCuePosition.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
            )
            val cue = PoolBall(
                id = 0,
                number = 0,
                kind = BallKind.CUE,
                position = clampedCue,
                displayColor = ComposeColor(0xFFF7F9F8),
                label = "Cue",
                confidence = 1.0f,
            )
            listOf(cue) + latest.balls.filterNot {
                it.kind == BallKind.CUE || (it.position - clampedCue).length() < geom.ballRadius * 1.5f
            }
        } else {
            latest.balls
        }
        val sols = TrajectorySolver.solveOptimalShots(
            balls = updatedBalls,
            includeCushions = prefs.cushionShots,
            includeCombos = prefs.comboShots,
            spin = prefs.spinConfig,
            maxResults = 6,
            geometry = geom,
            targetGroup = turnTracker.playerGroup,
            preferTrickShots = prefs.trickShotMode,
        )
        val bihPlacement = if (turnTracker.ballInHand == BallInHandState.MY_BALL_IN_HAND) {
            TrajectorySolver.findBestBallInHandPlacement(
                balls = updatedBalls,
                targetGroup = turnTracker.playerGroup,
                includeCushions = prefs.cushionShots,
                includeCombos = prefs.comboShots,
                spin = prefs.spinConfig,
                geometry = geom,
            )
        } else null
        val cuePos = updatedBalls.firstOrNull { it.kind == BallKind.CUE }?.position
        val effectiveAim = when {
            prefs.useManualAim -> prefs.manualAimAngleRad
            prefs.matchPreExistingLine -> latest.detectedAimAngleRad
            else -> null
        }
        val isTrackedPre = !prefs.useManualAim && prefs.matchPreExistingLine && latest.detectedAimAngleRad != null
        val activeRay = if (effectiveAim != null && cuePos != null) {
            TrajectorySolver.traceCushionShotRay(
                balls = updatedBalls,
                cuePos = cuePos,
                aimAngleRad = effectiveAim,
                includeCushions = prefs.cushionShots,
                includeCombos = prefs.comboShots,
                spin = prefs.spinConfig,
                maxBounces = 2,
                geometry = geom,
                preExistingLineSpanUnit = if (isTrackedPre) latest.preExistingLineSpanUnit else 0f,
            )
        } else null

        _latestResult.value = latest.copy(
            tableBounds = updatedBounds,
            geometry = geom,
            balls = updatedBalls,
            solutions = sols,
            activeCushionRay = activeRay,
            isAimLineTracked = isTrackedPre,
            isManualTable = hasSavedBounds,
            isManualCue = prefs.useManualCueBall,
            turnOwner = turnTracker.turnOwner,
            playerGroup = turnTracker.playerGroup,
            ballInHandState = turnTracker.ballInHand,
            bestBallInHandPlacement = bihPlacement,
        )
    }

    private fun spacerView(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(3f), 1)
    }

    private fun createPillButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        onClick: () -> Unit,
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            gravity = Gravity.CENTER
            minHeight = dp(48f)
            minWidth = dp(48f)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(18f).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun startMediaProjection(resultCode: Int, data: Intent) {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, data) ?: run {
            _statusMessage.value = "MediaProjection denied or unavailable"
            stopSelf()
            return
        }

        val thread = HandlerThread("CueSightScreenCV").apply { start() }
        val handler = Handler(thread.looper)

        synchronized(captureLock) {
            mediaProjection = projection
            captureThread = thread
            captureHandler = handler
            projection.registerCallback(projectionCallback, handler)

            val reader = createConfiguredImageReader(captureWidth, captureHeight, handler)
            imageReader = reader
            virtualDisplay = projection.createVirtualDisplay(
                "CueSightCapture",
                captureWidth,
                captureHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }
    }

    private fun reconfigureVirtualDisplay() {
        synchronized(captureLock) {
            val vd = virtualDisplay ?: return
            val handler = captureHandler ?: return
            val oldReader = imageReader
            val newReader = createConfiguredImageReader(captureWidth, captureHeight, handler)
            imageReader = newReader
            runCatching {
                vd.resize(captureWidth, captureHeight, screenDensity)
                vd.surface = newReader.surface
            }.onFailure {
                runCatching { vd.release() }
                virtualDisplay = mediaProjection?.createVirtualDisplay(
                    "CueSightCapture",
                    captureWidth,
                    captureHeight,
                    screenDensity,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface,
                    null,
                    handler,
                )
            }
            runCatching { oldReader?.close() }
        }
    }

    private fun createConfiguredImageReader(
        targetW: Int,
        targetH: Int,
        handler: Handler,
    ): ImageReader {
        val reader = ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ imgReader ->
            val img = try {
                imgReader.acquireLatestImage()
            } catch (_: Throwable) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                // Keep live vision running even when calibration is locked so balls & aim update normally
                if (isGestureDispatching || editMode != OverlayEditMode.NONE) {
                    return@setOnImageAvailableListener
                }
                val now = System.currentTimeMillis()
                refreshThermalPacing()
                if (now - lastAnalysisMs < lastThermalIntervalMs) return@setOnImageAvailableListener
                lastAnalysisMs = now

                val planes = img.planes
                if (planes.isEmpty()) return@setOnImageAvailableListener
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride.coerceAtLeast(4)
                val rowStride = planes[0].rowStride
                val frameW = img.width.coerceAtLeast(1)
                val frameH = img.height.coerceAtLeast(1)
                val viewW = trajectoryView?.width ?: 0
                val viewH = trajectoryView?.height ?: 0
                if (viewW > 0 && viewH > 0 && (viewW > viewH) != (frameW > frameH)) {
                    mainHandler.post { handleDisplayDimensionsChanged() }
                    return@setOnImageAvailableListener
                }
                val cropped = copyImagePlaneToBitmap(buffer, frameW, frameH, pixelStride, rowStride)
                    ?: return@setOnImageAvailableListener

                val pillMask = computeNormalizedPillRect()
                val prefs = currentPrefs
                val hasSavedBounds = prefs.hasSavedCalibration || prefs.useManualTableBounds
                val overrideBounds = if (hasSavedBounds) prefs.manualTableCorners.toNormalizedRect() else null
                val manualCue = if (prefs.useManualCueBall) prefs.manualCuePosition else null
                val manualAim = if (prefs.useManualAim) prefs.manualAimAngleRad else null
                val shouldProbeDrift = overrideBounds != null &&
                    !prefs.isCalibrationLocked &&
                    (now - lastDriftProbeMs >= 850L)

                val activeCorners = if (hasSavedBounds) prefs.manualTableCorners else null
                val rawResult = VisionBackendEngine.analyzeFrame(
                    bitmap = cropped,
                    feltPreset = prefs.feltPreset,
                    sensitivity = prefs.detectionSensitivity,
                    includeCushions = prefs.cushionShots,
                    includeCombos = prefs.comboShots,
                    matchPreExistingLine = prefs.matchPreExistingLine,
                    spin = prefs.spinConfig,
                    customBounds = overrideBounds,
                    manualCuePosition = manualCue,
                    manualAimAngleRad = manualAim,
                    excludedRect = pillMask,
                    previousAimAngleRad = smoothedDetectedAimRad,
                    probeTableDrift = shouldProbeDrift,
                    targetGroup = turnTracker.playerGroup,
                    tableCorners = activeCorners,
                    radiusEstimator = radiusEstimator,
                )
                // Sample 64x64 phase-correlation global motion (~30 Hz cap) with static HUD & pill masked out
                if (now - lastMotionSampleMs >= 33L) {
                    val prevMotionMs = lastMotionSampleMs
                    lastMotionSampleMs = now
                    val mw = cropped.width.coerceAtLeast(1)
                    val mh = cropped.height.coerceAtLeast(1)
                    val argb = IntArray(mw * mh)
                    cropped.getPixels(argb, 0, mw, 0, 0, mw, mh)
                    val gray64 = GlobalMotionEstimator.downsampleArgbToGray64(argb, mw, mh)
                    val excluded = buildList {
                        pillMask?.let { add(it) }
                    }
                    val est = motionEstimator.estimate(gray64, excluded, now)
                    lastMotionEstimate = est
                    if (prevMotionMs > 0L && est.quality >= 0.35f) {
                        val slideMag = kotlin.math.hypot(est.dxPx, est.dyPx)
                        if (slideMag > 0.25f) {
                            feedbackController.recordMotionSlide(prevMotionMs, now, slideMag)
                        }
                    }
                }
                val captureDoneMs = System.currentTimeMillis()
                lastResultAgeMs = (captureDoneMs - now).coerceAtLeast(0L)
                frameMailbox.publish(FrameTicket(now, cropped.width, cropped.height))
                frameMailbox.takeLatest()
                cropped.recycle()
                if (lastFrameStartMs > 0L) {
                    val deltaMs = (now - lastFrameStartMs).coerceAtLeast(16L)
                    val instFps = 1000f / deltaMs.toFloat()
                    smoothedFps = if (smoothedFps <= 0.1f) instFps else (smoothedFps * 0.78f + instFps * 0.22f)
                }
                lastFrameStartMs = now
                publishTelemetry()

                if (shouldProbeDrift) {
                    lastDriftProbeMs = now
                    val probed = rawResult.probedTableBounds
                    if (rawResult.isProbedTableLocked && probed != null) {
                        val deltaPx = ShotGesturePlanner.computeMaxCornerDeltaPx(
                            savedCorners = prefs.manualTableCorners,
                            probedBounds = probed,
                            screenWidthPx = screenWidth,
                            screenHeightPx = screenHeight,
                        )
                        if (deltaPx > 10f) {
                            consecutiveDriftCount++
                            if (consecutiveDriftCount >= 3) {
                                _needsRecalibration.value = true
                            }
                        } else {
                            consecutiveDriftCount = 0
                            _needsRecalibration.value = false
                        }
                    }
                } else if (prefs.isCalibrationLocked || !hasSavedBounds) {
                    consecutiveDriftCount = 0
                    _needsRecalibration.value = false
                }

                // Saved corners remain immutable anchor whenever calibration exists
                val finalBounds = if (overrideBounds != null) {
                    overrideBounds
                } else if (rawResult.isTableLocked) {
                    val prev = smoothedAutoBounds
                    val smoothed = if (prev == null ||
                        abs(prev.left - rawResult.tableBounds.left) > 0.03f ||
                        abs(prev.top - rawResult.tableBounds.top) > 0.03f ||
                        abs(prev.right - rawResult.tableBounds.right) > 0.03f ||
                        abs(prev.bottom - rawResult.tableBounds.bottom) > 0.03f
                    ) {
                        rawResult.tableBounds
                    } else {
                        NormalizedRect(
                            left = prev.left * 0.80f + rawResult.tableBounds.left * 0.20f,
                            top = prev.top * 0.80f + rawResult.tableBounds.top * 0.20f,
                            right = prev.right * 0.80f + rawResult.tableBounds.right * 0.20f,
                            bottom = prev.bottom * 0.80f + rawResult.tableBounds.bottom * 0.20f,
                        )
                    }
                    smoothedAutoBounds = smoothed
                    smoothed
                } else {
                    rawResult.tableBounds
                }

                val syncedGeom = TableGeometry.fromScreenBounds(
                    bounds = finalBounds,
                    displayWidthPx = screenWidth,
                    displayHeightPx = screenHeight,
                    ballRadius = rawResult.geometry.ballRadius,
                    detectedPockets = rawResult.geometry.detectedPockets,
                    corners = rawResult.tableCorners ?: activeCorners,
                    radiusMeasured = rawResult.geometry.radiusMeasured,
                    radiusSampleCount = rawResult.geometry.radiusSampleCount,
                )

                val trackedBalls = ballTracker.update(
                    detections = rawResult.balls,
                    geometry = syncedGeom,
                    nowMs = now,
                    manualCuePosition = manualCue,
                )
                smoothedCuePos = trackedBalls.firstOrNull { it.kind == BallKind.CUE }?.position

                val turnSnap = turnTracker.onFrame(
                    balls = trackedBalls,
                    hudTurnOwner = rawResult.hudTurnOwner,
                    hudTurnConfidence = rawResult.hudTurnConfidence,
                    ballInHandHint = rawResult.ballInHandHint,
                    nowMs = now,
                )
                isBallsMoving = turnSnap.isBallsMoving
                ballsStoppedSinceMs = turnSnap.ballsStoppedSinceMs
                if (turnSnap.isBallsMoving) {
                    ballsMovedSinceLastShot = true
                }

                // Recalculate shot solutions once balls are stopped using the active player's group
                val finalSolutions = if (!isBallsMoving && turnSnap.hasCueBall) {
                    TrajectorySolver.solveOptimalShots(
                        balls = trackedBalls,
                        includeCushions = prefs.cushionShots,
                        includeCombos = prefs.comboShots,
                        spin = prefs.spinConfig,
                        maxResults = 6,
                        geometry = syncedGeom,
                        targetGroup = turnSnap.playerGroup,
                        preferTrickShots = prefs.trickShotMode,
                    )
                } else {
                    emptyList()
                }

                val bihPlacement = if (
                    !isBallsMoving &&
                    turnSnap.ballInHand == BallInHandState.MY_BALL_IN_HAND &&
                    trackedBalls.any { it.kind != BallKind.CUE }
                ) {
                    TrajectorySolver.findBestBallInHandPlacement(
                        balls = trackedBalls,
                        targetGroup = turnSnap.playerGroup,
                        includeCushions = prefs.cushionShots,
                        includeCombos = prefs.comboShots,
                        spin = prefs.spinConfig,
                        geometry = syncedGeom,
                    )
                } else {
                    null
                }

                val smoothedAimAngle = if (manualAim == null) {
                    val rawAngle = rawResult.detectedAimAngleRad
                    if (rawAngle != null) {
                        lastTrackedAimMs = now
                        lastFreshAimTimestampMs = now
                        val prevAngle = smoothedDetectedAimRad
                        val nextAngle = if (prevAngle == null ||
                            abs(TrajectorySolver.normalizeAngle(rawAngle - prevAngle)) > 0.12f
                        ) {
                            rawAngle
                        } else {
                            val vx = cos(prevAngle) * 0.52f + cos(rawAngle) * 0.48f
                            val vy = sin(prevAngle) * 0.52f + sin(rawAngle) * 0.48f
                            atan2(vy, vx)
                        }
                        smoothedDetectedAimRad = nextAngle
                        nextAngle
                    } else if (now - lastTrackedAimMs <= 200L) {
                        smoothedDetectedAimRad
                    } else {
                        smoothedDetectedAimRad = null
                        null
                    }
                } else {
                    rawResult.detectedAimAngleRad
                }

                val finalAim = manualAim ?: smoothedAimAngle
                val finalCuePos = trackedBalls.firstOrNull { it.kind == BallKind.CUE }?.position
                val isTrackedPre = manualAim == null && smoothedAimAngle != null
                val finalRay = if (finalAim != null && finalCuePos != null) {
                    TrajectorySolver.traceCushionShotRay(
                        balls = trackedBalls,
                        cuePos = finalCuePos,
                        aimAngleRad = finalAim,
                        includeCushions = prefs.cushionShots,
                        includeCombos = prefs.comboShots,
                        spin = prefs.spinConfig,
                        maxBounces = 2,
                        geometry = syncedGeom,
                        preExistingLineSpanUnit = if (isTrackedPre) rawResult.preExistingLineSpanUnit else 0f,
                    )
                } else {
                    rawResult.activeCushionRay
                }

                val result = rawResult.copy(
                    tableBounds = finalBounds,
                    geometry = syncedGeom,
                    balls = trackedBalls,
                    solutions = finalSolutions,
                    detectedAimAngleRad = smoothedAimAngle,
                    isAimLineTracked = isTrackedPre,
                    activeCushionRay = finalRay,
                    isManualTable = hasSavedBounds,
                    turnOwner = turnSnap.turnOwner,
                    playerGroup = turnSnap.playerGroup,
                    ballInHandState = turnSnap.ballInHand,
                    bestBallInHandPlacement = bihPlacement,
                    cueUncertain = ballTracker.isCueUncertain,
                    tableCorners = rawResult.tableCorners ?: activeCorners,
                )

                _latestResult.value = result
                val a11yEnabled = CueSightAccessibilityService.isEnabledInSettings(this)
                val liveGates = fireController.evaluateGates(
                    frame = result,
                    prefs = prefs,
                    isBallsMoving = isBallsMoving,
                    accessibilityOn = a11yEnabled,
                    aimVerified = result.isAimLineTracked,
                )
                _gateChecklist.value = liveGates
                nextFrameDeferred?.let { deferred ->
                    nextFrameDeferred = null
                    deferred.complete(result)
                }

                val clampedIdx = if (result.solutions.isEmpty()) 0
                else selectedSolutionIdx.coerceIn(0, result.solutions.lastIndex)
                selectedSolutionIdx = clampedIdx

                val blockedByTurn = prefs.respectTurnDetection &&
                    (result.turnOwner == TurnOwner.OPPONENT_TURN ||
                        result.ballInHandState == BallInHandState.OPPONENT_BALL_IN_HAND)

                val settleReqMs = if (prefs.rapidRunOutMode) 550L else 1000L
                val cooldownMs = if (prefs.rapidRunOutMode) 1500L else 2400L
                val minProbReq = if (prefs.trickShotMode) minOf(prefs.minAutoShootProbPercent, 18) else prefs.minAutoShootProbPercent

                if (result.geometry.calibrationInvalid && !isAutoShootInFlight) {
                    _statusMessage.value = "Calibration invalid — recalibrate"
                } else if (prefs.autoFireWhenReady && blockedByTurn && !isAutoShootInFlight && !isBallsMoving) {
                    _statusMessage.value = "Not shooting: opponent turn detected"
                }

                if (prefs.autoFireWhenReady &&
                    !blockedByTurn &&
                    !result.geometry.calibrationInvalid &&
                    !isAutoShootInFlight &&
                    !isBallsMoving &&
                    ballsStoppedSinceMs > 0L &&
                    (now - ballsStoppedSinceMs) >= settleReqMs &&
                    (now - lastAutoFireMs) >= cooldownMs &&
                    editMode == OverlayEditMode.NONE &&
                    a11yEnabled &&
                    result.isTableLocked &&
                    finalCuePos != null
                ) {
                    val canBihShoot = result.ballInHandState == BallInHandState.MY_BALL_IN_HAND &&
                        prefs.autoHandleBallInHand &&
                        result.bestBallInHandPlacement != null
                    val autoBest = TrajectorySolver.selectBestAutoShot(
                        balls = result.balls,
                        targetGroup = result.playerGroup,
                        spin = prefs.spinConfig,
                        geometry = result.geometry,
                        powerCurve = prefs.powerCurve,
                    )
                    val unretriedIdx = pickUnretriedSolutionIndex(result, clampedIdx)
                    val bestSol = autoBest ?: unretriedIdx?.let { result.solutions.getOrNull(it) }
                    when {
                        canBihShoot || (bestSol != null && !bestSol.simCueScratched &&
                            bestSol.cutAngleDegrees <= TrajectorySolver.MAX_CUT_ANGLE_DEG &&
                            bestSol.potProbabilityPercent >= minProbReq) -> {
                            lastAutoFireMs = now
                            mainHandler.post {
                                runClosedLoopAimAndShoot(shootAfterAlign = true, triggeredByAutoFire = true)
                            }
                        }
                        bestSol != null && bestSol.simCueScratched -> {
                            _statusMessage.value = "Not shooting: shot would scratch"
                        }
                        bestSol != null && bestSol.potProbabilityPercent < minProbReq -> {
                            _statusMessage.value = "Not shooting: shot odds ${bestSol.potProbabilityPercent}% < $minProbReq%"
                        }
                        bestSol == null -> {
                            _statusMessage.value = "Not shooting: no clean shot found"
                        }
                    }
                }

                mainHandler.post {
                    updateGateChecklistHud(liveGates)
                    if (editMode == OverlayEditMode.NONE) {
                        updateLockButtonStyle()
                        if (currentPrefs.overlayRenderMode == OverlayRenderMode.IMGUI_TEXTURE_VIEW) {
                            imguiOverlayView?.updateState(
                                result = result,
                                savedCorners = if (currentPrefs.hasSavedCalibration || currentPrefs.useManualTableBounds) currentPrefs.manualTableCorners else null,
                                solutionIndex = clampedIdx,
                                extendedLines = prefs.extendedLines,
                                deflectionPath = prefs.showDeflectionPath,
                                showDualFov = prefs.showDualFov,
                                showReadouts = prefs.showReadouts,
                                showRoiSquare = prefs.showRoiSquare,
                                showTouchAreaRing = prefs.showTouchAreaRing,
                                streamerMode = prefs.streamerMode,
                                autoFireArmed = prefs.autoFireWhenReady,
                                touchAreaCenterNorm = computeTouchAreaCenterNorm(result),
                                innerFovDeg = prefs.innerFovDeg,
                                outerFovDeg = prefs.outerFovDeg,
                                locked = currentPrefs.isCalibrationLocked,
                                needsRecal = _needsRecalibration.value,
                                feedbackTelemetry = _feedbackTelemetry.value,
                            )
                        } else {
                            trajectoryView?.updateOverlay(
                                result = result,
                                solutionIndex = clampedIdx,
                                extendedLines = prefs.extendedLines,
                                cushionShots = prefs.cushionShots,
                                deflectionPath = prefs.showDeflectionPath,
                                matchPreLine = prefs.matchPreExistingLine,
                                locked = currentPrefs.isCalibrationLocked,
                            )
                        }
                    }
                }
            } catch (_: Throwable) {
                // Ignore transient frame read errors during display rotation or teardown
            } finally {
                runCatching { img.close() }
            }
        }, handler)
        return reader
    }

    private fun stopCaptureResources() {
        synchronized(captureLock) {
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { imageReader?.close() }
            imageReader = null
            runCatching {
                mediaProjection?.unregisterCallback(projectionCallback)
                mediaProjection?.stop()
            }
            mediaProjection = null
            runCatching { captureThread?.quitSafely() }
            captureThread = null
            captureHandler = null
            frameMailbox.clear()
            motionEstimator.reset()
        }
    }

    private fun computeNormalizedPillRect(): NormalizedRect? {
        val pill = floatingPillView ?: return null
        val lp = pillLayoutParams ?: return null
        val pw = pill.width.takeIf { it > 0 } ?: dp(220f)
        val ph = pill.height.takeIf { it > 0 } ?: dp(46f)
        return NormalizedRect(
            left = (lp.x.toFloat() / screenWidth).coerceIn(0f, 1f),
            top = (lp.y.toFloat() / screenHeight).coerceIn(0f, 1f),
            right = ((lp.x + pw).toFloat() / screenWidth).coerceIn(0f, 1f),
            bottom = ((lp.y + ph).toFloat() / screenHeight).coerceIn(0f, 1f),
        )
    }

    private fun refreshOverlayView() {
        val res = _latestResult.value
        val idx = if (res == null || res.solutions.isEmpty()) 0
        else selectedSolutionIdx.coerceIn(0, res.solutions.lastIndex)
        updateStatusDot()
        trajectoryView?.updateOverlay(
            result = res,
            solutionIndex = idx,
            extendedLines = currentPrefs.extendedLines,
            cushionShots = currentPrefs.cushionShots,
            deflectionPath = currentPrefs.showDeflectionPath,
            matchPreLine = currentPrefs.matchPreExistingLine,
            locked = _isLocked.value,
        )
        imguiOverlayView?.updateState(
            result = res,
            savedCorners = if (currentPrefs.hasSavedCalibration || currentPrefs.useManualTableBounds) currentPrefs.manualTableCorners else null,
            solutionIndex = idx,
            extendedLines = currentPrefs.extendedLines,
            deflectionPath = currentPrefs.showDeflectionPath,
            showDualFov = currentPrefs.showDualFov,
            showReadouts = currentPrefs.showReadouts,
            showRoiSquare = currentPrefs.showRoiSquare,
            showTouchAreaRing = currentPrefs.showTouchAreaRing,
            streamerMode = currentPrefs.streamerMode,
            autoFireArmed = currentPrefs.autoFireWhenReady,
            touchAreaCenterNorm = computeTouchAreaCenterNorm(res),
            innerFovDeg = currentPrefs.innerFovDeg,
            outerFovDeg = currentPrefs.outerFovDeg,
            locked = _isLocked.value,
            needsRecal = _needsRecalibration.value,
            feedbackTelemetry = _feedbackTelemetry.value,
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "CueSight Practice Overlay",
                NotificationManager.IMPORTANCE_LOW,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun copyImagePlaneToBitmap(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
    ): Bitmap? {
        if (width <= 0 || height <= 0) return null
        buffer.rewind()
        val tightRowBytes = width * 4
        if (pixelStride == 4 && rowStride == tightRowBytes && buffer.remaining() >= tightRowBytes * height) {
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(buffer)
            }
        }
        val srcRowBytes = width * pixelStride
        val rowBytes = ByteArray(srcRowBytes)
        val tightBuffer = java.nio.ByteBuffer.allocateDirect(tightRowBytes * height)
        for (row in 0 until height) {
            val rowStart = row * rowStride
            if (rowStart >= buffer.limit()) {
                for (pad in 0 until tightRowBytes) tightBuffer.put(0)
                continue
            }
            val available = (buffer.limit() - rowStart).coerceAtMost(srcRowBytes)
            buffer.position(rowStart)
            buffer.get(rowBytes, 0, available)
            if (pixelStride == 4) {
                tightBuffer.put(rowBytes, 0, available.coerceAtMost(tightRowBytes))
                if (available < tightRowBytes) {
                    for (pad in available until tightRowBytes) tightBuffer.put(0)
                }
            } else {
                for (col in 0 until width) {
                    val off = col * pixelStride
                    if (off + 3 < available) {
                        tightBuffer.put(rowBytes[off])
                        tightBuffer.put(rowBytes[off + 1])
                        tightBuffer.put(rowBytes[off + 2])
                        tightBuffer.put(rowBytes[off + 3])
                    } else {
                        tightBuffer.put(0).put(0).put(0).put(0)
                    }
                }
            }
        }
        tightBuffer.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(tightBuffer)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PoolOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val lockIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, PoolOverlayService::class.java).apply { action = ACTION_TOGGLE_LOCK },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("CueSight Overlay")
            .setContentText("Live pre-existing line extension & cushion overlay")
            .setSmallIcon(R.drawable.ic_notification_cue)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.lock_overlay), lockIntent)
            .addAction(0, getString(R.string.stop_overlay), stopIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        activeShotJob?.cancel()
        isAutoShootInFlight = false
        isGestureDispatching = false
        nextFrameDeferred = null
        _isRunning.value = false
        _isLocked.value = false
        stopCaptureResources()
        captureController.release()
        TouchInjector.stopHelper()
        floatingPillView?.let { runCatching { windowManager.removeView(it) } }
        imguiOverlayView?.let { runCatching { windowManager.removeView(it) } }
        trajectoryView?.let { runCatching { windowManager.removeView(it) } }
        floatingPillView = null
        imguiOverlayView = null
        trajectoryView = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.example.overlay.STOP"
        const val ACTION_TOGGLE_LOCK = "com.example.overlay.TOGGLE_LOCK"
        const val ACTION_RECALIBRATE = "com.example.overlay.RECALIBRATE"
        const val ACTION_AUTO_AIM = "com.example.overlay.AUTO_AIM"
        const val ACTION_AUTO_SHOOT = "com.example.overlay.AUTO_SHOOT"
        const val ACTION_CYCLE_TURN = "com.example.overlay.CYCLE_TURN"
        const val ACTION_CYCLE_GROUP = "com.example.overlay.CYCLE_GROUP"
        const val ACTION_TOGGLE_MY_BIH = "com.example.overlay.TOGGLE_MY_BIH"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_DATA_INTENT = "extra_data_intent"
        private const val CHANNEL_ID = "cuesight_overlay_channel"
        private const val NOTIFICATION_ID = 4102

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isLocked = MutableStateFlow(false)
        val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

        private val _needsRecalibration = MutableStateFlow(false)
        val needsRecalibration: StateFlow<Boolean> = _needsRecalibration.asStateFlow()

        private val _latestResult = MutableStateFlow<VisionFrameResult?>(null)
        val latestResult: StateFlow<VisionFrameResult?> = _latestResult.asStateFlow()

        private val _statusMessage = MutableStateFlow("Ready")
        val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

        private val _feedbackTelemetry = MutableStateFlow(CameraFeedbackTelemetry())
        val feedbackTelemetry: StateFlow<CameraFeedbackTelemetry> = _feedbackTelemetry.asStateFlow()

        private val _gateChecklist = MutableStateFlow(ShotGateChecklist())
        val gateChecklist: StateFlow<ShotGateChecklist> = _gateChecklist.asStateFlow()
    }
}
