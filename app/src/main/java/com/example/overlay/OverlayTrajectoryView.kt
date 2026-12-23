package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.example.accessibility.ShotGesturePlanner
import com.example.model.AppPreferences
import com.example.model.AutoShootMode
import com.example.model.BallGroup
import com.example.model.BallInHandPlacement
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.CushionRayTrace
import com.example.model.NormalizedRect
import com.example.model.PocketSource
import com.example.model.PoolBall
import com.example.model.ShotSolution
import com.example.model.ShotType
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TableHomography
import com.example.model.TableSpec
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.physics.TrajectorySolver
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class OverlayEditMode {
    NONE,
    EDIT_TABLE,
    EDIT_CUE,
}

/**
 * Native-grade transparent pool guideline canvas:
 * - Maps normalized capture coordinates against full physical display metrics minus
 *   [getLocationOnScreen] so status bars, punch-hole cutouts, and nav bars cause zero drift.
 * - Uses density-scaled razor-thin hairlines (`1.4dp`–`1.9dp`) with whisper soft edge casing.
 * - When tracking a pre-existing game aim line, starts the forward extension right where the
 *   game's own aim segment stops, preventing double-lines and MediaProjection self-feedback loops.
 */
class OverlayTrajectoryView(context: Context) : View(context) {

    private enum class DragTarget {
        NONE,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT,
        MOVE_BOX,
        CUE_BALL,
        AIM_HANDLE,
        POWER_BAR_TOP,
        POWER_BAR_BOTTOM,
        POWER_BAR_MOVE,
    }

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(value: Float): Float = value * density

    private val windowOrigin = IntArray(2)
    private var displayWidthPx: Int = 0
    private var displayHeightPx: Int = 0

    private var frameResult: VisionFrameResult? = null
    private var selectedIndex: Int = 0
    private var showExtendedLines: Boolean = true
    private var showCushionShots: Boolean = true
    private var showDeflection: Boolean = true
    private var matchPreExistingLine: Boolean = true
    private var isOverlayLocked: Boolean = false

    private var powerBarMode: AutoShootMode = AutoShootMode.POWER_BAR_LEFT
    private var useCustomPowerBar: Boolean = false
    private var editablePowerBarXNorm: Float = 0.065f
    private var editablePowerBarTopYNorm: Float = 0.25f
    private var editablePowerBarBottomYNorm: Float = 0.74f

    private var editMode: OverlayEditMode = OverlayEditMode.NONE
    private var editableBounds: NormalizedRect = NormalizedRect(0.06f, 0.18f, 0.94f, 0.82f)
    private var editableCorners: TableCorners = TableCorners.fromRect(editableBounds)
    private var editableCuePos: Vec2 = Vec2(0.55f, 0.50f)
    private var editableAimAngle: Float = 0f
    private var aimEditedDuringSession: Boolean = false

    private var dragTarget: DragTarget = DragTarget.NONE
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var activeHomography: TableHomography? = null
    private var activeOffX = 0f
    private var activeOffY = 0f

    private val pocketDetectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
        color = Color.argb(230, 28, 232, 181)
    }
    private val pocketDefaultPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4.5f), dp(3.5f)), 0f)
        color = Color.argb(225, 255, 196, 64)
    }
    private val handleNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(12, 18, 24)
        textSize = dp(12f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val loupeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(220, 14, 22, 30)
    }
    private val loupeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        color = Color.argb(245, 0, 229, 255)
    }
    private val loupeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = Color.argb(235, 255, 206, 72)
    }
    private val invalidBannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 92, 92)
        style = Paint.Style.FILL
    }
    private val cueUncertainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3f)), 0f)
        color = Color.argb(225, 255, 196, 64)
    }

    var onBoundsEdited: ((NormalizedRect) -> Unit)? = null
    var onCornersEdited: ((TableCorners) -> Unit)? = null
    var onCuePositionEdited: ((Vec2) -> Unit)? = null
    var onAimAngleEdited: ((Float) -> Unit)? = null
    var onPowerBarEdited: ((xNorm: Float, topYNorm: Float, bottomYNorm: Float) -> Unit)? = null

    private val editScrimPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(68, 0, 0, 0)
    }

    private val editFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(215, 0, 229, 255)
    }

    private val editGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(5f)), 0f)
        color = Color.argb(125, 0, 229, 255)
    }

    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(0, 229, 255)
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = Color.rgb(6, 22, 17)
    }

    private val cueHandleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(95, 0, 229, 255)
    }

    private val aimHandleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 196, 64)
    }

    private val pocketPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(195, 255, 196, 64)
    }

    // Whisper-subtle dark anti-glare casing + razor-crisp native guideline hairlines
    private val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.1f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(72, 0, 0, 0)
    }

    private val dashedCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.7f)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(6.5f), dp(5f)), 0f)
        color = Color.argb(62, 0, 0, 0)
    }

    private val cueCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(232, 72, 238, 255)
    }

    private val extendedCuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(5f)), 0f)
        color = Color.argb(130, 88, 238, 255)
    }

    private val objectCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.85f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(238, 28, 232, 181)
    }

    private val extendedObjPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(6.5f), dp(5f)), 0f)
        color = Color.argb(190, 28, 232, 181)
    }

    private val cushionLeg1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(236, 255, 206, 72)
    }

    private val cushionLeg2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(192, 255, 206, 72)
    }

    private val deflectionCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.35f)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(6f), dp(5f)), 0f)
        color = Color.argb(195, 255, 212, 102)
    }

    private val ghostCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.9f)
        color = Color.argb(74, 0, 0, 0)
    }

    private val ghostFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(22, 86, 245, 212)
    }

    private val ghostStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.65f)
        color = Color.argb(232, 86, 245, 212)
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(230, 86, 245, 212)
    }

    private val pocketTargetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = Color.argb(220, 111, 255, 233)
    }

    private val powerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(215, 28, 232, 181)
    }

    private val comboCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(235, 111, 230, 255)
    }

    private val bounceDiamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(235, 255, 214, 112)
    }

    private val bounceDiamondPath = Path()
    private val quadOutlinePath = Path()

    private val editHintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(214, 10, 17, 15)
    }

    private val editHintBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = Color.argb(190, 0, 229, 255)
    }

    private val editHintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(12.5f)
        isFakeBoldText = true
    }

    private val trackedSolidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.35f)
        color = Color.argb(190, 28, 232, 181)
    }

    private val trackedStripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.55f)
        pathEffect = DashPathEffect(floatArrayOf(dp(3.5f), dp(2.8f)), 0f)
        color = Color.argb(205, 0, 229, 255)
    }

    private val trackedEightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(210, 255, 196, 64)
    }

    private val trackedCuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.35f)
        color = Color.argb(185, 255, 255, 255)
    }

    private val trackedMutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
        color = Color.argb(72, 190, 200, 198)
    }

    private val bihRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.1f)
        color = Color.argb(242, 224, 130, 255)
    }

    private val bihFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(46, 224, 130, 255)
    }

    private val bihMoveLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.7f)
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
        color = Color.argb(225, 224, 130, 255)
    }

    private val bihLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 210, 255)
        textSize = dp(9.5f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun setDisplaySize(widthPx: Int, heightPx: Int) {
        displayWidthPx = widthPx.coerceAtLeast(1)
        displayHeightPx = heightPx.coerceAtLeast(1)
        postInvalidate()
    }

    fun setPowerBarConfig(
        mode: AutoShootMode,
        useCustom: Boolean,
        xNorm: Float,
        topYNorm: Float,
        bottomYNorm: Float,
    ) {
        powerBarMode = mode
        useCustomPowerBar = useCustom
        if (useCustom) {
            editablePowerBarXNorm = xNorm.coerceIn(0.02f, 0.98f)
            editablePowerBarTopYNorm = topYNorm.coerceIn(0.08f, 0.75f)
            editablePowerBarBottomYNorm = bottomYNorm.coerceIn(editablePowerBarTopYNorm + 0.14f, 0.94f)
        } else if (editMode != OverlayEditMode.EDIT_TABLE) {
            val (dw, dh) = resolveDisplaySize()
            val rect = ShotGesturePlanner.buildPowerBarRect(
                AppPreferences(autoShootMode = mode, useCustomPowerBar = false),
                editableBounds,
                dw.toInt().coerceAtLeast(100),
                dh.toInt().coerceAtLeast(100),
            )
            editablePowerBarXNorm = (rect.barX / dw).coerceIn(0.02f, 0.98f)
            editablePowerBarTopYNorm = (rect.topY / dh).coerceIn(0.08f, 0.75f)
            editablePowerBarBottomYNorm = (rect.bottomY / dh).coerceIn(editablePowerBarTopYNorm + 0.14f, 0.94f)
        }
        postInvalidate()
    }

    fun setEditMode(
        mode: OverlayEditMode,
        initialBounds: NormalizedRect? = null,
        initialCorners: TableCorners? = null,
        initialCuePos: Vec2? = null,
        initialAimAngleRad: Float? = null,
    ) {
        editMode = mode
        aimEditedDuringSession = false
        if (initialCorners != null) {
            editableCorners = initialCorners
            editableBounds = initialCorners.toNormalizedRect()
        } else if (initialBounds != null) {
            editableBounds = initialBounds
            editableCorners = TableCorners.fromRect(initialBounds)
        } else if (mode != OverlayEditMode.NONE && frameResult != null) {
            editableBounds = frameResult!!.tableBounds
            editableCorners = TableCorners.fromRect(editableBounds)
        }
        if (mode == OverlayEditMode.EDIT_TABLE && !useCustomPowerBar) {
            val (dw, dh) = resolveDisplaySize()
            val rect = ShotGesturePlanner.buildPowerBarRect(
                AppPreferences(autoShootMode = powerBarMode, useCustomPowerBar = false),
                editableBounds,
                dw.toInt().coerceAtLeast(100),
                dh.toInt().coerceAtLeast(100),
            )
            editablePowerBarXNorm = (rect.barX / dw).coerceIn(0.02f, 0.98f)
            editablePowerBarTopYNorm = (rect.topY / dh).coerceIn(0.08f, 0.75f)
            editablePowerBarBottomYNorm = (rect.bottomY / dh).coerceIn(editablePowerBarTopYNorm + 0.14f, 0.94f)
        }
        if (initialCuePos != null) {
            editableCuePos = initialCuePos
        } else if (mode == OverlayEditMode.EDIT_CUE) {
            editableCuePos = frameResult?.balls?.firstOrNull { it.kind == BallKind.CUE }?.position
                ?: editableCuePos
        }
        if (initialAimAngleRad != null) {
            editableAimAngle = initialAimAngleRad
        } else if (mode == OverlayEditMode.EDIT_CUE) {
            editableAimAngle = frameResult?.detectedAimAngleRad
                ?: frameResult?.solutions?.getOrNull(selectedIndex)?.recommendedAngleRad
                ?: editableAimAngle
        }
        postInvalidate()
    }

    fun getEditMode(): OverlayEditMode = editMode
    fun getEditableBounds(): NormalizedRect = editableBounds
    fun getEditableCorners(): TableCorners = editableCorners
    fun getEditableCuePos(): Vec2 = editableCuePos
    fun getEditableAimAngle(): Float = editableAimAngle
    fun wasAimEditedDuringSession(): Boolean = aimEditedDuringSession

    fun updateOverlay(
        result: VisionFrameResult?,
        solutionIndex: Int,
        extendedLines: Boolean,
        cushionShots: Boolean,
        deflectionPath: Boolean,
        matchPreLine: Boolean,
        locked: Boolean,
    ) {
        frameResult = result
        selectedIndex = solutionIndex
        showExtendedLines = extendedLines
        showCushionShots = cushionShots
        showDeflection = deflectionPath
        matchPreExistingLine = matchPreLine
        isOverlayLocked = locked
        if (editMode == OverlayEditMode.NONE && result != null) {
            editableBounds = result.tableBounds
            if (editableCorners.toNormalizedRect() != result.tableBounds && !result.isManualTable) {
                editableCorners = TableCorners.fromRect(result.tableBounds)
            }
            result.balls.firstOrNull { it.kind == BallKind.CUE }?.let {
                editableCuePos = it.position
            }
        }
        postInvalidate()
    }

    private fun resolveDisplaySize(): Pair<Float, Float> {
        var dw = (if (displayWidthPx > 0) displayWidthPx else width).coerceAtLeast(1).toFloat()
        var dh = (if (displayHeightPx > 0) displayHeightPx else height).coerceAtLeast(1).toFloat()
        if (width > 0 && height > 0) {
            val viewLandscape = width > height
            val dispLandscape = dw > dh
            if (viewLandscape != dispLandscape) {
                val tmp = dw
                dw = dh
                dh = tmp
            }
        }
        return dw to dh
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode == OverlayEditMode.NONE || width <= 0 || height <= 0) return false
        getLocationOnScreen(windowOrigin)
        val (dw, dh) = resolveDisplaySize()
        return when (editMode) {
            OverlayEditMode.EDIT_TABLE -> handleEditTableTouch(event, dw, dh)
            OverlayEditMode.EDIT_CUE -> handleEditCueTouch(event, dw, dh)
            OverlayEditMode.NONE -> false
        }
    }

    private fun handleEditTableTouch(event: MotionEvent, dw: Float, dh: Float): Boolean {
        val offX = windowOrigin[0].toFloat()
        val offY = windowOrigin[1].toFloat()
        val showPowerBar = powerBarMode != AutoShootMode.CUE_PULLBACK
        val pwrX = editablePowerBarXNorm * dw - offX
        val pwrTopY = editablePowerBarTopYNorm * dh - offY
        val pwrBottomY = editablePowerBarBottomYNorm * dh - offY

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val tlX = editableCorners.topLeft.x * dw - offX
                val tlY = editableCorners.topLeft.y * dh - offY
                val trX = editableCorners.topRight.x * dw - offX
                val trY = editableCorners.topRight.y * dh - offY
                val blX = editableCorners.bottomLeft.x * dw - offX
                val blY = editableCorners.bottomLeft.y * dh - offY
                val brX = editableCorners.bottomRight.x * dw - offX
                val brY = editableCorners.bottomRight.y * dh - offY

                val left = editableBounds.left * dw - offX
                val top = editableBounds.top * dh - offY
                val right = editableBounds.right * dw - offX
                val bottom = editableBounds.bottom * dh - offY
                val hitRadius = dp(34f)

                dragTarget = when {
                    showPowerBar && hypot(event.x - pwrX, event.y - pwrTopY) <= hitRadius -> DragTarget.POWER_BAR_TOP
                    showPowerBar && hypot(event.x - pwrX, event.y - pwrBottomY) <= hitRadius -> DragTarget.POWER_BAR_BOTTOM
                    showPowerBar && abs(event.x - pwrX) <= dp(24f) && event.y in pwrTopY..pwrBottomY -> DragTarget.POWER_BAR_MOVE
                    hypot(event.x - tlX, event.y - tlY) <= hitRadius -> DragTarget.TOP_LEFT
                    hypot(event.x - trX, event.y - trY) <= hitRadius -> DragTarget.TOP_RIGHT
                    hypot(event.x - blX, event.y - blY) <= hitRadius -> DragTarget.BOTTOM_LEFT
                    hypot(event.x - brX, event.y - brY) <= hitRadius -> DragTarget.BOTTOM_RIGHT
                    event.x in left..right && event.y in top..bottom -> DragTarget.MOVE_BOX
                    else -> DragTarget.NONE
                }
                lastTouchX = event.x
                lastTouchY = event.y
                return dragTarget != DragTarget.NONE
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragTarget == DragTarget.NONE) return false
                val dx = (event.x - lastTouchX) / dw
                val dy = (event.y - lastTouchY) / dh
                lastTouchX = event.x
                lastTouchY = event.y

                if (dragTarget == DragTarget.POWER_BAR_TOP ||
                    dragTarget == DragTarget.POWER_BAR_BOTTOM ||
                    dragTarget == DragTarget.POWER_BAR_MOVE
                ) {
                    val minBarSpan = 0.14f
                    when (dragTarget) {
                        DragTarget.POWER_BAR_TOP -> {
                            editablePowerBarXNorm = (editablePowerBarXNorm + dx).coerceIn(0.02f, 0.98f)
                            editablePowerBarTopYNorm = (editablePowerBarTopYNorm + dy)
                                .coerceIn(0.08f, editablePowerBarBottomYNorm - minBarSpan)
                        }
                        DragTarget.POWER_BAR_BOTTOM -> {
                            editablePowerBarXNorm = (editablePowerBarXNorm + dx).coerceIn(0.02f, 0.98f)
                            editablePowerBarBottomYNorm = (editablePowerBarBottomYNorm + dy)
                                .coerceIn(editablePowerBarTopYNorm + minBarSpan, 0.94f)
                        }
                        DragTarget.POWER_BAR_MOVE -> {
                            val span = editablePowerBarBottomYNorm - editablePowerBarTopYNorm
                            editablePowerBarXNorm = (editablePowerBarXNorm + dx).coerceIn(0.02f, 0.98f)
                            editablePowerBarTopYNorm = (editablePowerBarTopYNorm + dy).coerceIn(0.08f, 0.94f - span)
                            editablePowerBarBottomYNorm = editablePowerBarTopYNorm + span
                        }
                        else -> Unit
                    }
                    useCustomPowerBar = true
                    onPowerBarEdited?.invoke(
                        editablePowerBarXNorm,
                        editablePowerBarTopYNorm,
                        editablePowerBarBottomYNorm,
                    )
                    invalidate()
                    return true
                }

                val minSpan = 0.14f
                var tl = editableCorners.topLeft
                var tr = editableCorners.topRight
                var bl = editableCorners.bottomLeft
                var br = editableCorners.bottomRight

                when (dragTarget) {
                    DragTarget.TOP_LEFT -> {
                        tl = Vec2(
                            x = (tl.x + dx).coerceIn(0.01f, tr.x - minSpan),
                            y = (tl.y + dy).coerceIn(0.01f, bl.y - minSpan),
                        )
                    }
                    DragTarget.TOP_RIGHT -> {
                        tr = Vec2(
                            x = (tr.x + dx).coerceIn(tl.x + minSpan, 0.99f),
                            y = (tr.y + dy).coerceIn(0.01f, br.y - minSpan),
                        )
                    }
                    DragTarget.BOTTOM_LEFT -> {
                        bl = Vec2(
                            x = (bl.x + dx).coerceIn(0.01f, br.x - minSpan),
                            y = (bl.y + dy).coerceIn(tl.y + minSpan, 0.99f),
                        )
                    }
                    DragTarget.BOTTOM_RIGHT -> {
                        br = Vec2(
                            x = (br.x + dx).coerceIn(bl.x + minSpan, 0.99f),
                            y = (br.y + dy).coerceIn(tr.y + minSpan, 0.99f),
                        )
                    }
                    DragTarget.MOVE_BOX -> {
                        val b = editableCorners.toNormalizedRect()
                        val clampedDx = dx.coerceIn(0.01f - b.left, 0.99f - b.right)
                        val clampedDy = dy.coerceIn(0.01f - b.top, 0.99f - b.bottom)
                        tl = Vec2(tl.x + clampedDx, tl.y + clampedDy)
                        tr = Vec2(tr.x + clampedDx, tr.y + clampedDy)
                        bl = Vec2(bl.x + clampedDx, bl.y + clampedDy)
                        br = Vec2(br.x + clampedDx, br.y + clampedDy)
                    }
                    else -> Unit
                }

                editableCorners = TableCorners(tl, tr, bl, br)
                editableBounds = editableCorners.toNormalizedRect()
                onCornersEdited?.invoke(editableCorners)
                onBoundsEdited?.invoke(editableBounds)
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragTarget = DragTarget.NONE
                return true
            }
        }
        return false
    }

    private fun handleEditCueTouch(event: MotionEvent, dw: Float, dh: Float): Boolean {
        val offX = windowOrigin[0].toFloat()
        val offY = windowOrigin[1].toFloat()
        val left = editableBounds.left * dw - offX
        val top = editableBounds.top * dh - offY
        val tw = editableBounds.width * dw
        val th = editableBounds.height * dh
        val geom = currentGeometry(tw, th)
        val cueScreen = toScreenPoint(editableCuePos, left, top, tw, th, geom)
        val aimHandleScreen = computeAimHandleScreen(cueScreen, left, top, tw, th, geom)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val distToCue = hypot(event.x - cueScreen.x, event.y - cueScreen.y)
                val distToAim = hypot(event.x - aimHandleScreen.x, event.y - aimHandleScreen.y)
                dragTarget = when {
                    distToAim <= dp(32f) -> DragTarget.AIM_HANDLE
                    distToCue <= dp(38f) -> DragTarget.CUE_BALL
                    event.x in left..(left + tw) && event.y in top..(top + th) -> DragTarget.CUE_BALL
                    else -> DragTarget.NONE
                }
                if (dragTarget == DragTarget.CUE_BALL) {
                    editableCuePos = screenToTable(event.x, event.y, left, top, tw, th, geom)
                    onCuePositionEdited?.invoke(editableCuePos)
                    invalidate()
                } else if (dragTarget == DragTarget.AIM_HANDLE) {
                    val touchTable = screenToTable(event.x, event.y, left, top, tw, th, geom)
                    val delta = touchTable - editableCuePos
                    if (delta.length() > 0.01f) {
                        editableAimAngle = atan2(delta.y, delta.x)
                        aimEditedDuringSession = true
                        onAimAngleEdited?.invoke(editableAimAngle)
                        invalidate()
                    }
                }
                return dragTarget != DragTarget.NONE
            }

            MotionEvent.ACTION_MOVE -> {
                when (dragTarget) {
                    DragTarget.CUE_BALL -> {
                        editableCuePos = screenToTable(event.x, event.y, left, top, tw, th, geom)
                        onCuePositionEdited?.invoke(editableCuePos)
                        invalidate()
                        return true
                    }
                    DragTarget.AIM_HANDLE -> {
                        val touchTable = screenToTable(event.x, event.y, left, top, tw, th, geom)
                        val delta = touchTable - editableCuePos
                        if (delta.length() > 0.01f) {
                            editableAimAngle = atan2(delta.y, delta.x)
                            aimEditedDuringSession = true
                            onAimAngleEdited?.invoke(editableAimAngle)
                            invalidate()
                        }
                        return true
                    }
                    else -> return false
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragTarget = DragTarget.NONE
                return true
            }
        }
        return false
    }

    private fun currentGeometry(tw: Float, th: Float): TableGeometry {
        val fromFrame = frameResult?.geometry
        if (fromFrame != null && editMode == OverlayEditMode.NONE) return fromFrame
        val shortSide = minOf(tw, th).coerceAtLeast(1f)
        val longSide = maxOf(tw, th).coerceAtLeast(1f)
        val aspect = (longSide / shortSide).coerceIn(1.55f, 2.35f)
        return TableGeometry(
            width = aspect,
            height = 1.0f,
            ballRadius = fromFrame?.ballRadius ?: TableSpec.BALL_RADIUS,
        )
    }

    private fun computeAimHandleScreen(
        cueScreen: PointF,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
    ): PointF {
        val dir = Vec2(cos(editableAimAngle), sin(editableAimAngle)).normalized()
        val sampleTable = Vec2(
            (editableCuePos.x + dir.x * 0.24f).coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            (editableCuePos.y + dir.y * 0.24f).coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
        val targetScreen = toScreenPoint(sampleTable, left, top, tw, th, geom)
        val dx = targetScreen.x - cueScreen.x
        val dy = targetScreen.y - cueScreen.y
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val clampedDist = len.coerceIn(dp(36f), dp(60f))
        return PointF(
            cueScreen.x + (dx / len) * clampedDist,
            cueScreen.y + (dy / len) * clampedDist,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        getLocationOnScreen(windowOrigin)
        val (dw, dh) = resolveDisplaySize()
        val offX = windowOrigin[0].toFloat()
        val offY = windowOrigin[1].toFloat()

        val b = if (editMode != OverlayEditMode.NONE) editableBounds else (frameResult?.tableBounds ?: return)
        val left = b.left * dw - offX
        val top = b.top * dh - offY
        val tw = b.width * dw
        val th = b.height * dh
        val right = left + tw
        val bottom = top + th

        val geom = currentGeometry(tw, th)
        val shortSide = minOf(tw, th)
        val ballPx = geom.ballRadius * shortSide
        val activeCorners = if (editMode == OverlayEditMode.EDIT_TABLE) {
            editableCorners
        } else {
            frameResult?.tableCorners ?: editableCorners
        }
        activeOffX = offX
        activeOffY = offY
        activeHomography = TableHomography.fromCorners(
            corners = activeCorners,
            displayWidthPx = dw.toInt().coerceAtLeast(1),
            displayHeightPx = dh.toInt().coerceAtLeast(1),
            geometry = geom,
        )

        if (editMode != OverlayEditMode.NONE) {
            canvas.drawRect(0f, 0f, vw, vh, editScrimPaint)
            if (editMode == OverlayEditMode.EDIT_TABLE) {
                val tl = PointF(editableCorners.topLeft.x * dw - offX, editableCorners.topLeft.y * dh - offY)
                val tr = PointF(editableCorners.topRight.x * dw - offX, editableCorners.topRight.y * dh - offY)
                val br = PointF(editableCorners.bottomRight.x * dw - offX, editableCorners.bottomRight.y * dh - offY)
                val bl = PointF(editableCorners.bottomLeft.x * dw - offX, editableCorners.bottomLeft.y * dh - offY)
                quadOutlinePath.reset()
                quadOutlinePath.moveTo(tl.x, tl.y)
                quadOutlinePath.lineTo(tr.x, tr.y)
                quadOutlinePath.lineTo(br.x, br.y)
                quadOutlinePath.lineTo(bl.x, bl.y)
                quadOutlinePath.close()
                canvas.drawPath(quadOutlinePath, editFramePaint)
            } else {
                canvas.drawRect(left, top, right, bottom, editFramePaint)
            }
        }

        if (editMode == OverlayEditMode.EDIT_TABLE) {
            // Homography-projected center grid lines
            val midTop = toScreenPoint(Vec2(geom.width * 0.5f, 0f), left, top, tw, th, geom)
            val midBot = toScreenPoint(Vec2(geom.width * 0.5f, geom.height), left, top, tw, th, geom)
            val midL = toScreenPoint(Vec2(0f, geom.height * 0.5f), left, top, tw, th, geom)
            val midR = toScreenPoint(Vec2(geom.width, geom.height * 0.5f), left, top, tw, th, geom)
            canvas.drawLine(midTop.x, midTop.y, midBot.x, midBot.y, editGridPaint)
            canvas.drawLine(midL.x, midL.y, midR.x, midR.y, editGridPaint)

            // Live pocket markers: solid emerald = detected, dashed amber = default fallback
            geom.pockets().forEach { pocket ->
                val pPt = toScreenPoint(pocket.position, left, top, tw, th, geom)
                val paint = if (pocket.source == PocketSource.DETECTED) pocketDetectedPaint else pocketDefaultPaint
                canvas.drawCircle(pPt.x, pPt.y, ballPx * 1.48f, paint)
            }

            // Live detected balls preview during calibration
            frameResult?.balls?.forEach { ball ->
                val bPt = toScreenPoint(ball.position, left, top, tw, th, geom)
                canvas.drawCircle(bPt.x, bPt.y, ballPx * 0.95f, if (ball.kind == BallKind.CUE) cueHandleFillPaint else ghostStrokePaint)
            }

            // Numbered corner handles 1-2-3-4
            val handleR = dp(14.5f)
            val cornerList = listOf(
                PointF(editableCorners.topLeft.x * dw - offX, editableCorners.topLeft.y * dh - offY),
                PointF(editableCorners.topRight.x * dw - offX, editableCorners.topRight.y * dh - offY),
                PointF(editableCorners.bottomRight.x * dw - offX, editableCorners.bottomRight.y * dh - offY),
                PointF(editableCorners.bottomLeft.x * dw - offX, editableCorners.bottomLeft.y * dh - offY),
            )
            cornerList.forEachIndexed { idx, corner ->
                canvas.drawCircle(corner.x, corner.y, handleR, handleFillPaint)
                canvas.drawCircle(corner.x, corner.y, handleR, handleStrokePaint)
                canvas.drawText((idx + 1).toString(), corner.x, corner.y + dp(4.2f), handleNumberPaint)
            }

            // Magnifier loupe while dragging any corner handle
            val activeCornerIdx = when (dragTarget) {
                DragTarget.TOP_LEFT -> 0
                DragTarget.TOP_RIGHT -> 1
                DragTarget.BOTTOM_RIGHT -> 2
                DragTarget.BOTTOM_LEFT -> 3
                else -> -1
            }
            if (activeCornerIdx >= 0) {
                val pt = cornerList[activeCornerIdx]
                val loupeR = dp(40f)
                val offsetAbove = dp(76f)
                val lx = pt.x.coerceIn(loupeR + dp(10f), vw - loupeR - dp(10f))
                val ly = if (pt.y - offsetAbove - loupeR > dp(46f)) pt.y - offsetAbove else pt.y + offsetAbove
                canvas.drawCircle(lx, ly, loupeR, loupeBgPaint)
                // Draw zoomed corner edges inside loupe
                val prevPt = cornerList[(activeCornerIdx + 3) % 4]
                val nextPt = cornerList[(activeCornerIdx + 1) % 4]
                val dirP = Vec2(prevPt.x - pt.x, prevPt.y - pt.y).normalized()
                val dirN = Vec2(nextPt.x - pt.x, nextPt.y - pt.y).normalized()
                canvas.drawLine(lx, ly, lx + dirP.x * (loupeR - dp(4f)), ly + dirP.y * (loupeR - dp(4f)), editFramePaint)
                canvas.drawLine(lx, ly, lx + dirN.x * (loupeR - dp(4f)), ly + dirN.y * (loupeR - dp(4f)), editFramePaint)
                // Fine crosshair
                canvas.drawLine(lx - dp(14f), ly, lx + dp(14f), ly, loupeCrossPaint)
                canvas.drawLine(lx, ly - dp(14f), lx, ly + dp(14f), loupeCrossPaint)
                canvas.drawCircle(lx, ly, loupeR, loupeBorderPaint)
                canvas.drawText("Corner ${activeCornerIdx + 1}", lx, ly - dp(18f), editHintTextPaint.apply { textAlign = Paint.Align.CENTER })
                editHintTextPaint.textAlign = Paint.Align.LEFT
            }

            if (activeHomography?.isFallback == true) {
                drawEditHint(canvas, vw, "Calibration invalid — move corners so lines don't cross")
            } else if (powerBarMode != AutoShootMode.CUE_PULLBACK) {
                val bx = editablePowerBarXNorm * dw - offX
                val bTop = editablePowerBarTopYNorm * dh - offY
                val bBot = editablePowerBarBottomYNorm * dh - offY
                drawCasedLine(canvas, bx, bTop, bx, bBot, cushionLeg1Paint, casingPaint)
                canvas.drawCircle(bx, bTop, dp(10f), aimHandleFillPaint)
                canvas.drawCircle(bx, bTop, dp(10f), handleStrokePaint)
                canvas.drawCircle(bx, bBot, dp(8.5f), aimHandleFillPaint)
                canvas.drawCircle(bx, bBot, dp(8.5f), handleStrokePaint)
                val badgeW = dp(38f)
                val badgeH = dp(18f)
                val badgeRect = RectF(bx - badgeW / 2f, bTop - badgeH - dp(12f), bx + badgeW / 2f, bTop - dp(12f))
                canvas.drawRoundRect(badgeRect, dp(6f), dp(6f), editHintBgPaint)
                canvas.drawRoundRect(badgeRect, dp(6f), dp(6f), editHintBorderPaint)
                val prevAlign = editHintTextPaint.textAlign
                editHintTextPaint.textAlign = Paint.Align.CENTER
                canvas.drawText("PWR", badgeRect.centerX(), badgeRect.centerY() + dp(4f), editHintTextPaint)
                editHintTextPaint.textAlign = prevAlign
                drawEditHint(canvas, vw, "Match corners 1–4 to felt & tap Looks Good")
            } else {
                drawEditHint(canvas, vw, "Match corners 1–4 to felt & tap Looks Good")
            }
            return
        }

        val res = frameResult
        if (editMode == OverlayEditMode.EDIT_CUE) {
            val ballsForEdit = res?.balls?.filter { it.kind != BallKind.CUE } ?: emptyList()
            val previewRay = TrajectorySolver.traceCushionShotRay(
                balls = ballsForEdit,
                cuePos = editableCuePos,
                aimAngleRad = editableAimAngle,
                includeCushions = showCushionShots,
                maxBounces = 2,
                geometry = geom,
            )
            drawCushionRayTrace(
                canvas = canvas,
                trace = previewRay,
                left = left,
                top = top,
                tw = tw,
                th = th,
                geom = geom,
                shortSide = shortSide,
                ballPx = ballPx,
                blendWithPreExistingLine = false,
            )

            val cuePt = toScreenPoint(editableCuePos, left, top, tw, th, geom)
            canvas.drawCircle(cuePt.x, cuePt.y, ballPx * 1.45f, cueHandleFillPaint)
            canvas.drawCircle(cuePt.x, cuePt.y, ballPx * 1.45f, ghostStrokePaint)

            val aimPt = computeAimHandleScreen(cuePt, left, top, tw, th, geom)
            drawCasedLine(canvas, cuePt.x, cuePt.y, aimPt.x, aimPt.y, extendedCuePaint, dashedCasingPaint)
            canvas.drawCircle(aimPt.x, aimPt.y, dp(8.5f), aimHandleFillPaint)
            canvas.drawCircle(aimPt.x, aimPt.y, dp(8.5f), handleStrokePaint)
            drawEditHint(canvas, vw, "Drag cue ball or gold aim reticle, then tap Done")
            return
        }

        if (res == null) return
        // Draw pocket source markers in normal mode too (emerald solid = detected, amber dashed = default)
        geom.pockets().forEach { pocket ->
            val pPt = toScreenPoint(pocket.position, left, top, tw, th, geom)
            val paint = if (pocket.source == PocketSource.DETECTED) pocketDetectedPaint else pocketDefaultPaint
            canvas.drawCircle(pPt.x, pPt.y, ballPx * 1.48f, paint)
        }
        drawTrackedBallMarkers(canvas, res, left, top, tw, th, geom, ballPx)
        if (res.cueUncertain) {
            res.balls.firstOrNull { it.kind == BallKind.CUE }?.let { cue ->
                val cPt = toScreenPoint(cue.position, left, top, tw, th, geom)
                canvas.drawCircle(cPt.x, cPt.y, ballPx * 1.72f, cueUncertainPaint)
            }
        }

        val activeRay = res.activeCushionRay
        val activeSol = res.solutions.getOrNull(selectedIndex)
        val bihPlacement = if (res.ballInHandState == BallInHandState.MY_BALL_IN_HAND) {
            res.bestBallInHandPlacement
        } else {
            null
        }

        if (bihPlacement != null) {
            drawBallInHandPreview(canvas, res, bihPlacement, left, top, tw, th, geom, ballPx)
        } else if (activeRay != null) {
            drawCushionRayTrace(
                canvas = canvas,
                trace = activeRay,
                left = left,
                top = top,
                tw = tw,
                th = th,
                geom = geom,
                shortSide = shortSide,
                ballPx = ballPx,
                blendWithPreExistingLine = res.isAimLineTracked,
            )
            // When live aim isn't locking onto a pocket yet, show the best physics ghost & pocket target hint
            if (activeRay.targetPocket == null && activeSol != null) {
                val bestGhostPt = toScreenPoint(activeSol.ghostBall, left, top, tw, th, geom)
                val bestPocketPt = toScreenPoint(activeSol.pocket.position, left, top, tw, th, geom)
                canvas.drawCircle(bestGhostPt.x, bestGhostPt.y, ballPx * 0.92f, editGridPaint)
                canvas.drawCircle(bestPocketPt.x, bestPocketPt.y, ballPx * 1.45f, pocketPreviewPaint)
            }
        } else if (activeSol != null) {
            // Auto-render top physics shot whenever no pre-existing line is currently tracked
            drawShotSolution(canvas, activeSol, left, top, tw, th, geom, ballPx)
        }
    }

    private fun drawTrackedBallMarkers(
        canvas: Canvas,
        res: VisionFrameResult,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        ballPx: Float,
    ) {
        val group = res.playerGroup
        for (ball in res.balls) {
            val pt = toScreenPoint(ball.position, left, top, tw, th, geom)
            val isLegal = when (ball.kind) {
                BallKind.CUE -> true
                BallKind.SOLID -> group == BallGroup.OPEN || group == BallGroup.SOLIDS
                BallKind.STRIPE -> group == BallGroup.OPEN || group == BallGroup.STRIPES
                BallKind.EIGHT -> group == BallGroup.EIGHT_ONLY
            }
            val paint = when {
                ball.kind == BallKind.CUE -> trackedCuePaint
                !isLegal -> trackedMutedPaint
                ball.kind == BallKind.SOLID -> trackedSolidPaint
                ball.kind == BallKind.STRIPE -> trackedStripePaint
                ball.kind == BallKind.EIGHT -> trackedEightPaint
                else -> trackedMutedPaint
            }
            canvas.drawCircle(pt.x, pt.y, ballPx * 1.08f, paint)
        }
    }

    private fun drawBallInHandPreview(
        canvas: Canvas,
        res: VisionFrameResult,
        placement: BallInHandPlacement,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        ballPx: Float,
    ) {
        val targetPt = toScreenPoint(placement.cuePosition, left, top, tw, th, geom)
        val cueBall = res.balls.firstOrNull { it.kind == BallKind.CUE }
        if (cueBall != null) {
            val cuePt = toScreenPoint(cueBall.position, left, top, tw, th, geom)
            drawCasedLine(canvas, cuePt.x, cuePt.y, targetPt.x, targetPt.y, bihMoveLinePaint, dashedCasingPaint)
        }
        canvas.drawCircle(targetPt.x, targetPt.y, ballPx * 1.25f, bihFillPaint)
        canvas.drawCircle(targetPt.x, targetPt.y, ballPx * 1.25f, ghostCasingPaint)
        canvas.drawCircle(targetPt.x, targetPt.y, ballPx * 1.25f, bihRingPaint)
        canvas.drawText("BIH", targetPt.x, targetPt.y - ballPx * 1.48f, bihLabelPaint)

        // Draw planned ghost-to-pocket shot from the optimal Ball-in-Hand placement
        drawShotSolution(canvas, placement.solution, left, top, tw, th, geom, ballPx)
    }

    private fun drawShotSolution(
        canvas: Canvas,
        sol: ShotSolution,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        ballPx: Float,
    ) {
        if (showExtendedLines && sol.extendedCueLine.size >= 2) {
            val e0 = toScreenPoint(sol.extendedCueLine[0], left, top, tw, th, geom)
            val e1 = toScreenPoint(sol.extendedCueLine[1], left, top, tw, th, geom)
            drawCasedLine(canvas, e0.x, e0.y, e1.x, e1.y, extendedCuePaint, dashedCasingPaint)
        }

        if (sol.cuePath.size >= 2) {
            val cueStroke = if (sol.shotType == ShotType.KICK) cushionLeg1Paint else cueCorePaint
            for (i in 0 until sol.cuePath.lastIndex) {
                val p0 = toScreenPoint(sol.cuePath[i], left, top, tw, th, geom)
                val p1 = toScreenPoint(sol.cuePath[i + 1], left, top, tw, th, geom)
                drawCasedLine(canvas, p0.x, p0.y, p1.x, p1.y, cueStroke, casingPaint)
            }
        }

        val gPt = toScreenPoint(sol.ghostBall, left, top, tw, th, geom)
        drawGhostBall(canvas, gPt, ballPx, sol.recommendedPowerPercent)

        if (showExtendedLines && sol.extendedObjectLine.size >= 2) {
            val extObjPts = sol.extendedObjectLine.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until extObjPts.lastIndex) {
                drawCasedLine(
                    canvas,
                    extObjPts[i].x,
                    extObjPts[i].y,
                    extObjPts[i + 1].x,
                    extObjPts[i + 1].y,
                    extendedObjPaint,
                    dashedCasingPaint,
                )
            }
        }

        val objPts = sol.objectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
        val isTrickRail = sol.shotType == ShotType.BANK || sol.shotType == ShotType.KICK
        for (i in 0 until objPts.lastIndex) {
            drawCasedLine(
                canvas,
                objPts[i].x,
                objPts[i].y,
                objPts[i + 1].x,
                objPts[i + 1].y,
                if (isTrickRail) cushionLeg1Paint else objectCorePaint,
                casingPaint,
            )
        }

        if (sol.comboObjectPath.size >= 2) {
            val cPts = sol.comboObjectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until cPts.lastIndex) {
                drawCasedLine(canvas, cPts[i].x, cPts[i].y, cPts[i + 1].x, cPts[i + 1].y, comboCorePaint, casingPaint)
            }
        }

        sol.bankBouncePoint?.let { bp ->
            drawBounceMarker(canvas, toScreenPoint(bp, left, top, tw, th, geom))
        }

        val pScreen = toScreenPoint(sol.pocket.position, left, top, tw, th, geom)
        canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.55f, ghostCasingPaint)
        canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.55f, pocketTargetPaint)

        if (showDeflection) {
            val defPts = if (showExtendedLines && sol.extendedDeflectionLine.size >= 2) {
                sol.extendedDeflectionLine
            } else {
                sol.cueDeflectionPath
            }
            if (defPts.size >= 2) {
                val d0 = toScreenPoint(defPts[0], left, top, tw, th, geom)
                val d1 = toScreenPoint(defPts[1], left, top, tw, th, geom)
                drawCasedLine(canvas, d0.x, d0.y, d1.x, d1.y, deflectionCorePaint, dashedCasingPaint)
            }
        }
        sol.simFinalCuePos?.let { stopPos ->
            if (!sol.simCueScratched) {
                val sPt = toScreenPoint(stopPos, left, top, tw, th, geom)
                drawCasedLine(canvas, gPt.x, gPt.y, sPt.x, sPt.y, extendedCuePaint, dashedCasingPaint)
                canvas.drawCircle(sPt.x, sPt.y, ballPx * 0.72f, extendedCuePaint)
            }
        }
    }

    private fun drawCushionRayTrace(
        canvas: Canvas,
        trace: CushionRayTrace,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        shortSide: Float,
        ballPx: Float,
        blendWithPreExistingLine: Boolean,
    ) {
        // Subtle rear extension behind the cue ball (stays outside the forward cue-detection zone)
        if (showExtendedLines && trace.backExtensionLine.size >= 2) {
            val b0 = toScreenPoint(trace.backExtensionLine[0], left, top, tw, th, geom)
            val b1 = toScreenPoint(trace.backExtensionLine[1], left, top, tw, th, geom)
            val rearLen = hypot(b1.x - b0.x, b1.y - b0.y)
            if (rearLen > ballPx * 1.3f) {
                val startT = (ballPx * 1.15f) / rearLen
                val sx = b0.x + (b1.x - b0.x) * startT
                val sy = b0.y + (b1.y - b0.y) * startT
                drawCasedLine(canvas, sx, sy, b1.x, b1.y, extendedCuePaint, dashedCasingPaint)
            }
        }

        val pts = trace.rayPoints.map { toScreenPoint(it, left, top, tw, th, geom) }
        val preSpanPx = (trace.preExistingLineSpanUnit * shortSide - dp(4f)).coerceAtLeast(0f)

        for (i in 0 until pts.lastIndex) {
            val p0 = pts[i]
            val p1 = pts[i + 1]
            if (i == 0) {
                val legLen = hypot(p1.x - p0.x, p1.y - p0.y)
                if (blendWithPreExistingLine && preSpanPx > ballPx * 1.15f) {
                    // Start seamlessly right where the game's pre-existing line terminates so we
                    // never double-draw over the game's line or create a self-capture loop.
                    if (legLen > preSpanPx + dp(4f)) {
                        val t = (preSpanPx / legLen).coerceIn(0f, 1f)
                        val sx = p0.x + (p1.x - p0.x) * t
                        val sy = p0.y + (p1.y - p0.y) * t
                        drawCasedLine(canvas, sx, sy, p1.x, p1.y, cueCorePaint, casingPaint)
                    }
                } else {
                    drawCasedLine(canvas, p0.x, p0.y, p1.x, p1.y, cueCorePaint, casingPaint)
                }
            } else {
                val cushionPaint = if (i == 1) cushionLeg1Paint else cushionLeg2Paint
                drawCasedLine(canvas, p0.x, p0.y, p1.x, p1.y, cushionPaint, casingPaint)
            }
        }

        trace.bouncePoints.forEach { bp ->
            drawBounceMarker(canvas, toScreenPoint(bp, left, top, tw, th, geom))
        }

        trace.ghostImpactCenter?.let { ghost ->
            val gPt = toScreenPoint(ghost, left, top, tw, th, geom)
            drawGhostBall(canvas, gPt, ballPx, trace.recommendedPowerPercent)
        }

        if (showExtendedLines && trace.extendedObjectLine.size >= 2) {
            val extPts = trace.extendedObjectLine.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until extPts.lastIndex) {
                drawCasedLine(
                    canvas,
                    extPts[i].x,
                    extPts[i].y,
                    extPts[i + 1].x,
                    extPts[i + 1].y,
                    extendedObjPaint,
                    dashedCasingPaint,
                )
            }
        }

        val objPts = trace.objectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
        for (i in 0 until objPts.lastIndex) {
            drawCasedLine(
                canvas,
                objPts[i].x,
                objPts[i].y,
                objPts[i + 1].x,
                objPts[i + 1].y,
                objectCorePaint,
                casingPaint,
            )
        }

        if (trace.comboObjectPath.size >= 2) {
            val comboPts = trace.comboObjectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until comboPts.lastIndex) {
                drawCasedLine(
                    canvas,
                    comboPts[i].x,
                    comboPts[i].y,
                    comboPts[i + 1].x,
                    comboPts[i + 1].y,
                    comboCorePaint,
                    casingPaint,
                )
            }
        }

        if (showDeflection && trace.extendedCueDeflection.size >= 2) {
            val defPts = trace.extendedCueDeflection.map { toScreenPoint(it, left, top, tw, th, geom) }
            val endPt = if (showExtendedLines) {
                defPts[1]
            } else {
                PointF(
                    defPts[0].x + (defPts[1].x - defPts[0].x) * 0.42f,
                    defPts[0].y + (defPts[1].y - defPts[0].y) * 0.42f,
                )
            }
            drawCasedLine(canvas, defPts[0].x, defPts[0].y, endPt.x, endPt.y, deflectionCorePaint, dashedCasingPaint)
        }

        trace.targetPocket?.let { pocket ->
            val pScreen = toScreenPoint(pocket.position, left, top, tw, th, geom)
            canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.55f, ghostCasingPaint)
            canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.55f, pocketTargetPaint)
        }
    }

    private fun drawCasedLine(
        canvas: Canvas,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        corePaint: Paint,
        shadowPaint: Paint,
    ) {
        canvas.drawLine(x0, y0, x1, y1, shadowPaint)
        canvas.drawLine(x0, y0, x1, y1, corePaint)
    }

    private fun drawGhostBall(canvas: Canvas, center: PointF, ballPx: Float, powerPercent: Int = 0) {
        canvas.drawCircle(center.x, center.y, ballPx, ghostFillPaint)
        canvas.drawCircle(center.x, center.y, ballPx, ghostCasingPaint)
        canvas.drawCircle(center.x, center.y, ballPx, ghostStrokePaint)
        if (powerPercent > 0) {
            val arcR = ballPx * 1.32f
            val sweep = (powerPercent.coerceIn(0, 100) * 3.6f)
            canvas.drawArc(
                center.x - arcR,
                center.y - arcR,
                center.x + arcR,
                center.y + arcR,
                -90f,
                sweep,
                false,
                powerArcPaint,
            )
        }
        canvas.drawCircle(center.x, center.y, dp(1.8f), dotPaint)
    }

    private fun drawBounceMarker(canvas: Canvas, p: PointF) {
        val d = dp(4.5f)
        bounceDiamondPath.reset()
        bounceDiamondPath.moveTo(p.x, p.y - d)
        bounceDiamondPath.lineTo(p.x + d, p.y)
        bounceDiamondPath.lineTo(p.x, p.y + d)
        bounceDiamondPath.lineTo(p.x - d, p.y)
        bounceDiamondPath.close()
        canvas.drawPath(bounceDiamondPath, bounceDiamondPaint)
        canvas.drawCircle(p.x, p.y, dp(1.5f), dotPaint)
    }

    private fun drawEditHint(canvas: Canvas, viewWidth: Float, text: String) {
        val textW = editHintTextPaint.measureText(text)
        val padH = dp(16f)
        val pillW = (textW + padH * 2f).coerceAtMost(viewWidth - dp(24f))
        val topY = dp(18f)
        val bottomY = topY + dp(34f)
        val rect = RectF((viewWidth - pillW) / 2f, topY, (viewWidth + pillW) / 2f, bottomY)
        canvas.drawRoundRect(rect, dp(17f), dp(17f), editHintBgPaint)
        canvas.drawRoundRect(rect, dp(17f), dp(17f), editHintBorderPaint)
        canvas.drawText(text, rect.left + padH, rect.centerY() + dp(4.5f), editHintTextPaint)
    }

    private fun toScreenPoint(
        v: Vec2,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
    ): PointF {
        val h = activeHomography
        if (h != null) {
            val px = h.tableToScreen(v)
            return PointF(px.x - activeOffX, px.y - activeOffY)
        }
        val vertical = th > tw * 1.12f
        return if (vertical) {
            PointF(
                left + (v.y / geom.height) * tw,
                top + (v.x / geom.width) * th,
            )
        } else {
            PointF(
                left + (v.x / geom.width) * tw,
                top + (v.y / geom.height) * th,
            )
        }
    }

    private fun screenToTable(
        sx: Float,
        sy: Float,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
    ): Vec2 {
        val h = activeHomography
        if (h != null) {
            val t = h.screenToTable(Vec2(sx + activeOffX, sy + activeOffY))
            return Vec2(
                t.x.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
                t.y.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
            )
        }
        val normX = ((sx - left) / tw.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val normY = ((sy - top) / th.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val vertical = th > tw * 1.12f
        val tx = if (vertical) normY * geom.width else normX * geom.width
        val ty = if (vertical) normX * geom.height else normY * geom.height
        return Vec2(
            tx.coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            ty.coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
    }
}
