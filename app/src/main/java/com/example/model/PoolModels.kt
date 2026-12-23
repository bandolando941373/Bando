package com.example.model

import androidx.compose.ui.graphics.Color
import kotlin.math.hypot

data class Vec2(val x: Float, val y: Float) {
    operator fun plus(other: Vec2) = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2) = Vec2(x - other.x, y - other.y)
    operator fun times(scalar: Float) = Vec2(x * scalar, y * scalar)
    operator fun div(scalar: Float) = Vec2(x / scalar, y / scalar)

    fun length(): Float = hypot(x, y)

    fun normalized(): Vec2 {
        val len = length()
        return if (len > 1e-6f) Vec2(x / len, y / len) else Vec2(1f, 0f)
    }

    fun dot(other: Vec2): Float = x * other.x + y * other.y
}

data class SpinConfig(
    val verticalSpin: Float = 0f,
    val sideEnglish: Float = 0f,
) {
    val isNeutral: Boolean get() = kotlin.math.abs(verticalSpin) < 0.05f && kotlin.math.abs(sideEnglish) < 0.05f
}

/**
 * Explicit normalized screen coordinates [0f..1f] for the 4 manually calibrated table corners.
 */
data class TableCorners(
    val topLeft: Vec2,
    val topRight: Vec2,
    val bottomLeft: Vec2,
    val bottomRight: Vec2,
) {
    fun toNormalizedRect(): NormalizedRect {
        val l = minOf(topLeft.x, bottomLeft.x).coerceIn(0.01f, 0.85f)
        val t = minOf(topLeft.y, topRight.y).coerceIn(0.01f, 0.85f)
        val r = maxOf(topRight.x, bottomRight.x).coerceIn(l + 0.10f, 0.99f)
        val b = maxOf(bottomLeft.y, bottomRight.y).coerceIn(t + 0.10f, 0.99f)
        return NormalizedRect(l, t, r, b)
    }

    fun maxCornerDeltaPx(other: TableCorners, screenWidthPx: Int, screenHeightPx: Int): Float {
        val w = screenWidthPx.coerceAtLeast(1).toFloat()
        val h = screenHeightPx.coerceAtLeast(1).toFloat()
        val dTL = hypot((topLeft.x - other.topLeft.x) * w, (topLeft.y - other.topLeft.y) * h)
        val dTR = hypot((topRight.x - other.topRight.x) * w, (topRight.y - other.topRight.y) * h)
        val dBL = hypot((bottomLeft.x - other.bottomLeft.x) * w, (bottomLeft.y - other.bottomLeft.y) * h)
        val dBR = hypot((bottomRight.x - other.bottomRight.x) * w, (bottomRight.y - other.bottomRight.y) * h)
        return maxOf(maxOf(dTL, dTR), maxOf(dBL, dBR))
    }

    companion object {
        fun fromRect(rect: NormalizedRect): TableCorners = TableCorners(
            topLeft = Vec2(rect.left, rect.top),
            topRight = Vec2(rect.right, rect.top),
            bottomLeft = Vec2(rect.left, rect.bottom),
            bottomRight = Vec2(rect.right, rect.bottom),
        )
    }
}

/**
 * Conformal isotropic table geometry where short side = 1.0f and long side = [width]
 * (matching the true screen pixel aspect ratio so circles & reflection angles stay distortion-free),
 * optionally anchored by visually detected [detectedPockets] from the screen capture.
 */
data class TableGeometry(
    val width: Float = TableSpec.TABLE_WIDTH,
    val height: Float = TableSpec.TABLE_HEIGHT,
    val ballRadius: Float = TableSpec.BALL_RADIUS,
    val detectedPockets: List<Pocket>? = null,
    val rawAspectRatio: Float = width,
    val aspectOutOfRange: Boolean = false,
    val radiusMeasured: Boolean = false,
    val radiusSampleCount: Int = 0,
    val calibrationInvalid: Boolean = false,
    val corners: TableCorners? = null,
) {
    val twoR: Float get() = ballRadius * 2f
    val pocketCaptureRadius: Float get() = ballRadius * 2.05f

    /**
     * Per-pocket fallback: keeps every confidently detected pocket (confidence >= 0.35)
     * and fills only missing pocket IDs from default corner/side geometry.
     */
    fun pockets(): List<Pocket> {
        val defaults = defaultPockets()
        if (detectedPockets.isNullOrEmpty()) return defaults
        val detectedById = detectedPockets
            .filter { it.source == PocketSource.DETECTED && it.confidence >= 0.35f }
            .associateBy { it.id }
        return defaults.map { def -> detectedById[def.id] ?: def }
    }

    fun detectedPocketCount(): Int = pockets().count { it.source == PocketSource.DETECTED }

    fun aspectWarning(): String? {
        if (!aspectOutOfRange) return null
        return "Unusual table ratio (${"%.2f".format(rawAspectRatio)}:1, expected 1.55–2.35)"
    }

    fun homographyFor(
        bounds: NormalizedRect,
        displayWidthPx: Int,
        displayHeightPx: Int,
    ): TableHomography {
        val c = corners ?: TableCorners.fromRect(bounds)
        return TableHomography.fromCorners(c, displayWidthPx, displayHeightPx, this)
    }

    fun defaultPockets(): List<Pocket> {
        val inset = (ballRadius * 0.48f).coerceIn(0.010f, 0.024f)
        val midInset = inset * 0.5f
        return listOf(
            Pocket(0, "Top-Left", Vec2(inset, inset), isCorner = true, source = PocketSource.DEFAULT, confidence = 0f),
            Pocket(1, "Top-Center", Vec2(width * 0.5f, midInset), isCorner = false, source = PocketSource.DEFAULT, confidence = 0f),
            Pocket(2, "Top-Right", Vec2(width - inset, inset), isCorner = true, source = PocketSource.DEFAULT, confidence = 0f),
            Pocket(3, "Bottom-Left", Vec2(inset, height - inset), isCorner = true, source = PocketSource.DEFAULT, confidence = 0f),
            Pocket(4, "Bottom-Center", Vec2(width * 0.5f, height - midInset), isCorner = false, source = PocketSource.DEFAULT, confidence = 0f),
            Pocket(5, "Bottom-Right", Vec2(width - inset, height - inset), isCorner = true, source = PocketSource.DEFAULT, confidence = 0f),
        )
    }

    companion object {
        const val MIN_EXPECTED_ASPECT = 1.55f
        const val MAX_EXPECTED_ASPECT = 2.35f

        /**
         * Creates isotropic table geometry directly from the true pixel aspect ratio without
         * silently clamping/warping geometry. Ratios outside [1.55..2.35] are flagged via
         * [aspectOutOfRange] for status/diagnostics display.
         */
        fun fromScreenBounds(
            bounds: NormalizedRect,
            displayWidthPx: Int,
            displayHeightPx: Int,
            ballRadius: Float = TableSpec.BALL_RADIUS,
            detectedPockets: List<Pocket>? = null,
            corners: TableCorners? = null,
            radiusMeasured: Boolean = false,
            radiusSampleCount: Int = 0,
        ): TableGeometry {
            val wPx = displayWidthPx.coerceAtLeast(1)
            val hPx = displayHeightPx.coerceAtLeast(1)
            val validQuad = corners == null || TableHomography.isValidQuad(corners, wPx, hPx)
            val rawAspect = if (corners != null && validQuad) {
                TableHomography.estimateQuadAspectRatio(corners, wPx, hPx)
            } else {
                val bw = bounds.width * wPx
                val bh = bounds.height * hPx
                val shortSide = minOf(bw, bh).coerceAtLeast(1f)
                val longSide = maxOf(bw, bh).coerceAtLeast(1f)
                longSide / shortSide
            }
            val safeWidth = if (rawAspect.isFinite() && rawAspect in 0.5f..4.5f) rawAspect else TableSpec.TABLE_WIDTH
            val outOfRange = rawAspect < MIN_EXPECTED_ASPECT || rawAspect > MAX_EXPECTED_ASPECT
            return TableGeometry(
                width = safeWidth,
                height = 1.0f,
                ballRadius = ballRadius.coerceIn(0.018f, 0.055f),
                detectedPockets = detectedPockets,
                rawAspectRatio = rawAspect,
                aspectOutOfRange = outOfRange,
                radiusMeasured = radiusMeasured,
                radiusSampleCount = radiusSampleCount,
                calibrationInvalid = !validQuad,
                corners = corners,
            )
        }
    }
}

object TableSpec {
    const val TABLE_WIDTH = 2.0f
    const val TABLE_HEIGHT = 1.0f
    const val BALL_RADIUS = 0.032f
    const val POCKET_CAPTURE_RADIUS = 0.064f

    val DEFAULT_GEOMETRY = TableGeometry(TABLE_WIDTH, TABLE_HEIGHT, BALL_RADIUS)
    val POCKETS = DEFAULT_GEOMETRY.pockets()
}

data class Pocket(
    val id: Int,
    val label: String,
    val position: Vec2,
    val isCorner: Boolean,
    val source: PocketSource = PocketSource.DEFAULT,
    val confidence: Float = 0f,
)

enum class BallKind {
    CUE,
    SOLID,
    STRIPE,
    EIGHT,
}

enum class BallGroup(val shortLabel: String) {
    OPEN("OPEN"),
    SOLIDS("SOL"),
    STRIPES("STR"),
    EIGHT_ONLY("8-B"),
}

enum class TurnOwner(val shortLabel: String) {
    MY_TURN("ME"),
    OPPONENT_TURN("OPP"),
    UNKNOWN("AUTO"),
}

enum class BallInHandState {
    NONE,
    MY_BALL_IN_HAND,
    OPPONENT_BALL_IN_HAND,
}

data class BallInHandPlacement(
    val cuePosition: Vec2,
    val solution: ShotSolution,
)

data class PoolBall(
    val id: Int,
    val number: Int,
    val kind: BallKind,
    val position: Vec2,
    val displayColor: Color,
    val label: String = if (number == 0) "Cue" else number.toString(),
    val confidence: Float = 1.0f,
    val velocity: Vec2 = Vec2(0f, 0f),
    val isMoving: Boolean = false,
)

enum class ShotType(val displayLabel: String) {
    DIRECT("Direct Pot"),
    BANK("Cushion Bank"),
    KICK("Kick Trick"),
    COMBO("Combo Shot"),
}

data class ShotSolution(
    val id: String,
    val targetBall: PoolBall,
    val secondObjectBall: PoolBall? = null,
    val pocket: Pocket,
    val shotType: ShotType,
    val ghostBall: Vec2,
    val bankBouncePoint: Vec2? = null,
    val cuePath: List<Vec2>,
    val objectPath: List<Vec2>,
    val comboObjectPath: List<Vec2> = emptyList(),
    val cueDeflectionPath: List<Vec2>,
    val extendedCueLine: List<Vec2> = emptyList(),
    val extendedObjectLine: List<Vec2> = emptyList(),
    val extendedDeflectionLine: List<Vec2> = emptyList(),
    val cutAngleDegrees: Float,
    val aimHitFraction: String,
    val difficultyScore: Float,
    val potProbabilityPercent: Int,
    val recommendedPowerPercent: Int = 55,
    val recommendedAngleRad: Float,
    val simVerified: Boolean = false,
    val simCueScratched: Boolean = false,
    val simFinalCuePos: Vec2? = null,
    val nextShotLeaveScore: Float = 0f,
)

data class CushionRayTrace(
    val rayPoints: List<Vec2>,
    val bouncePoints: List<Vec2>,
    val backExtensionLine: List<Vec2> = emptyList(),
    val preExistingLineSpanUnit: Float = 0f,
    val hitBall: PoolBall? = null,
    val ghostImpactCenter: Vec2? = null,
    val objectPath: List<Vec2> = emptyList(),
    val comboHitBall: PoolBall? = null,
    val comboObjectPath: List<Vec2> = emptyList(),
    val extendedObjectLine: List<Vec2> = emptyList(),
    val extendedCueDeflection: List<Vec2> = emptyList(),
    val cutAngleDegrees: Float? = null,
    val targetPocket: Pocket? = null,
    val recommendedPowerPercent: Int = 52,
)

enum class FeltPreset(val label: String) {
    AUTO("Auto"),
    EMERALD("Emerald"),
    TOURNAMENT_BLUE("Blue"),
    BURGUNDY("Red"),
}

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0.05f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.05f)
}

data class VisionFrameResult(
    val tableBounds: NormalizedRect,
    val geometry: TableGeometry = TableSpec.DEFAULT_GEOMETRY,
    val balls: List<PoolBall>,
    val solutions: List<ShotSolution>,
    val activeCushionRay: CushionRayTrace? = null,
    val detectedAimAngleRad: Float? = null,
    val preExistingLineSpanUnit: Float = 0f,
    val isAimLineTracked: Boolean = false,
    val feltCoveragePercent: Int,
    val processingTimeMs: Long,
    val isTableLocked: Boolean,
    val isManualTable: Boolean = false,
    val isManualCue: Boolean = false,
    val frameWidth: Int,
    val frameHeight: Int,
    val isVerticalTable: Boolean = false,
    val probedTableBounds: NormalizedRect? = null,
    val isProbedTableLocked: Boolean = false,
    val hudTurnOwner: TurnOwner = TurnOwner.UNKNOWN,
    val hudTurnConfidence: Float = 0f,
    val turnOwner: TurnOwner = TurnOwner.UNKNOWN,
    val playerGroup: BallGroup = BallGroup.OPEN,
    val ballInHandHint: Boolean = false,
    val ballInHandState: BallInHandState = BallInHandState.NONE,
    val bestBallInHandPlacement: BallInHandPlacement? = null,
    val cueUncertain: Boolean = false,
    val measuredRadiusPx: Float? = null,
    val measuredRadiusTableUnits: Float? = null,
    val tableCorners: TableCorners? = null,
)

enum class AutoShootMode(val label: String) {
    CUE_PULLBACK("Cue Pullback"),
    POWER_BAR_LEFT("Left Power Bar"),
    POWER_BAR_RIGHT("Right Power Bar"),
}

enum class VisionBackend(val id: Int, val label: String, val shortLabel: String, val requiresModel: Boolean) {
    COLOR_MATCHER(4, "Color Matcher (No Model)", "COLOR", false),
    NCNN_CPU(0, "NCNN · CPU", "NCNN-CPU", true),
    NCNN_VULKAN(1, "NCNN · Vulkan GPU", "NCNN-VK", true),
    LITERT_CPU(2, "LiteRT · CPU", "LR-CPU", true),
    LITERT_GPU(3, "LiteRT · GPU", "LR-GPU", true),
}

enum class TouchBackend(val label: String, val shortLabel: String) {
    ACCESSIBILITY("Accessibility (Fallback)", "A11Y"),
    SHIZUKU_VIRTUAL_FINGER("Shizuku Virtual Finger", "SHIZ"),
    ROOT_UINPUT_HELPER("Root uinput Finger", "ROOT"),
}

enum class OverlayRenderMode(val label: String, val shortLabel: String) {
    IMGUI_TEXTURE_VIEW("ImGui TextureView", "IMGUI"),
    CLASSIC_CANVAS("Classic Canvas", "CANVAS"),
}

enum class FollowMode(val label: String, val shortLabel: String) {
    KEEP_FOLLOWING("Keep Following", "FOLLOW"),
    ONE_CORRECTION("One Correction", "1-CORR"),
}

enum class AimLockPreset(
    val label: String,
    val rivalRatio: Float,
    val holdSec: Float,
) {
    STICKY("Sticky", 0.55f, 0.30f),
    BALANCED("Balanced", 0.70f, 0.15f),
    QUICK("Quick", 0.85f, 0.06f),
}

data class CameraFeedbackTelemetry(
    val errorDeg: Float = 0f,
    val measuredGain: Float = 1.0f,
    val learnedDelayMs: Float = 48.0f,
    val responseConfidence: Float = 0f,
    val stabilityFactor: Float = 1.0f,
    val motionQuality: Float = 0f,
    val blindnessFraction: Float = 0f,
    val resultAgeMs: Long = 0L,
    val droppedFrames: Long = 0L,
    val thermalStatusLabel: String = "OK",
    val passCount: Int = 0,
    val isLocked: Boolean = false,
    val isBackingOff: Boolean = false,
    val lastCommandRad: Float = 0f,
    val activeBackendLabel: String = "COLOR",
    val activeTouchLabel: String = "A11Y",
    val fps: Float = 0f,
)

/**
 * Full persistent per-game calibration and aim/shoot configuration, keyed by target app package name.
 */
data class GameCalibration(
    val packageName: String = DEFAULT_GAME_PACKAGE,
    val corners: TableCorners = TableCorners.fromRect(NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)),
    val useManualTableBounds: Boolean = false,
    val hasSavedCalibration: Boolean = false,
    val isCalibrationLocked: Boolean = false,
    val cuePosition: Vec2 = Vec2(0.55f, 0.50f),
    val useManualCueBall: Boolean = false,
    val aimAngleRad: Float = 0f,
    val useManualAim: Boolean = false,
    val feltPreset: FeltPreset = FeltPreset.AUTO,
    val detectionSensitivity: Float = 0.62f,
    val extendedLines: Boolean = true,
    val cushionShots: Boolean = true,
    val comboShots: Boolean = true,
    val showDeflectionPath: Boolean = true,
    val matchPreExistingLine: Boolean = false,
    val spinConfig: SpinConfig = SpinConfig(),
    val autoShootMode: AutoShootMode = AutoShootMode.POWER_BAR_LEFT,
    val autoAlignBeforeShoot: Boolean = true,
    val autoShootPowerScale: Float = 1.0f,
    val autoFireWhenReady: Boolean = false,
    val respectTurnDetection: Boolean = false,
    val autoHandleBallInHand: Boolean = true,
    val useCustomPowerBar: Boolean = false,
    val powerBarXNorm: Float = 0.065f,
    val powerBarTopYNorm: Float = 0.25f,
    val powerBarBottomYNorm: Float = 0.74f,
    val visionBackend: VisionBackend = VisionBackend.COLOR_MATCHER,
    val touchBackend: TouchBackend = TouchBackend.ACCESSIBILITY,
    val overlayRenderMode: OverlayRenderMode = OverlayRenderMode.IMGUI_TEXTURE_VIEW,
    val showDualFov: Boolean = true,
    val showReadouts: Boolean = true,
    val innerFovDeg: Float = 6.0f,
    val outerFovDeg: Float = 22.0f,
    val pidKp: Float = 0.72f,
    val pidKd: Float = 0.18f,
    val importedModelName: String = "",
    val streamerMode: Boolean = false,
    val showTouchAreaRing: Boolean = true,
    val showRoiSquare: Boolean = true,
    val followMode: FollowMode = FollowMode.KEEP_FOLLOWING,
    val aimLockPreset: AimLockPreset = AimLockPreset.BALANCED,
    val learnedGainGuess: Float = 1.0f,
    val learnedDelayMsGuess: Float = 48.0f,
    val aimGainTableKey: String = "",
    val trickShotMode: Boolean = false,
    val rapidRunOutMode: Boolean = true,
    val minAutoShootProbPercent: Int = 12,
    val setupCompleted: Boolean = false,
    val operatingMode: OperatingMode = OperatingMode.AUTO_SHOT,
    val showGateChecklistOverlay: Boolean = true,
    val powerCurve: PowerCalibrationCurve? = null,
) {
    val tableBounds: NormalizedRect get() = corners.toNormalizedRect()

    companion object {
        const val DEFAULT_GAME_PACKAGE = "default_game"
    }
}

data class AppPreferences(
    val activeGamePackage: String = GameCalibration.DEFAULT_GAME_PACKAGE,
    val savedCalibrations: Map<String, GameCalibration> = emptyMap(),
    val feltPreset: FeltPreset = FeltPreset.AUTO,
    val detectionSensitivity: Float = 0.62f,
    val extendedLines: Boolean = true,
    val cushionShots: Boolean = true,
    val comboShots: Boolean = true,
    val showDeflectionPath: Boolean = true,
    val matchPreExistingLine: Boolean = false,
    val spinConfig: SpinConfig = SpinConfig(),
    val autoShootMode: AutoShootMode = AutoShootMode.POWER_BAR_LEFT,
    val autoAlignBeforeShoot: Boolean = true,
    val autoShootPowerScale: Float = 1.0f,
    val autoFireWhenReady: Boolean = false,
    val respectTurnDetection: Boolean = false,
    val autoHandleBallInHand: Boolean = true,
    val useCustomPowerBar: Boolean = false,
    val powerBarXNorm: Float = 0.065f,
    val powerBarTopYNorm: Float = 0.25f,
    val powerBarBottomYNorm: Float = 0.74f,
    val useManualTableBounds: Boolean = false,
    val manualTableBounds: NormalizedRect = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f),
    val manualTableCorners: TableCorners = TableCorners.fromRect(NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)),
    val hasSavedCalibration: Boolean = false,
    val isCalibrationLocked: Boolean = false,
    val useManualCueBall: Boolean = false,
    val manualCuePosition: Vec2 = Vec2(0.55f, 0.50f),
    val useManualAim: Boolean = false,
    val manualAimAngleRad: Float = 0f,
    val visionBackend: VisionBackend = VisionBackend.COLOR_MATCHER,
    val touchBackend: TouchBackend = TouchBackend.ACCESSIBILITY,
    val overlayRenderMode: OverlayRenderMode = OverlayRenderMode.IMGUI_TEXTURE_VIEW,
    val showDualFov: Boolean = true,
    val showReadouts: Boolean = true,
    val innerFovDeg: Float = 6.0f,
    val outerFovDeg: Float = 22.0f,
    val pidKp: Float = 0.72f,
    val pidKd: Float = 0.18f,
    val importedModelName: String = "",
    val streamerMode: Boolean = false,
    val showTouchAreaRing: Boolean = true,
    val showRoiSquare: Boolean = true,
    val followMode: FollowMode = FollowMode.KEEP_FOLLOWING,
    val aimLockPreset: AimLockPreset = AimLockPreset.BALANCED,
    val learnedGainGuess: Float = 1.0f,
    val learnedDelayMsGuess: Float = 48.0f,
    val aimGainTableKey: String = "",
    val trickShotMode: Boolean = false,
    val rapidRunOutMode: Boolean = true,
    val minAutoShootProbPercent: Int = 12,
    val setupCompleted: Boolean = false,
    val operatingMode: OperatingMode = OperatingMode.AUTO_SHOT,
    val showGateChecklistOverlay: Boolean = true,
    val powerCurve: PowerCalibrationCurve? = null,
)
