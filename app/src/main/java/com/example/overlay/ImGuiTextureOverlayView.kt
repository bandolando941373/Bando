package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.view.Surface
import android.view.TextureView
import com.example.model.BallGroup
import com.example.model.BallInHandState
import com.example.model.BallKind
import com.example.model.CameraFeedbackTelemetry
import com.example.model.CushionRayTrace
import com.example.model.PocketSource
import com.example.model.PoolBall
import com.example.model.ShotSolution
import com.example.model.ShotType
import com.example.model.TableCorners
import com.example.model.TableGeometry
import com.example.model.TableHomography
import com.example.model.Vec2
import com.example.model.VisionFrameResult
import com.example.nativebridge.NativeBridge
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dear ImGui-style transparent HUD renderer hosted inside an Android [TextureView].
 *
 * Implements the AimBuddy overlay discipline configured for pool:
 *  - Streamer mode draws nothing over the game while tracking/control keep running
 *  - Blue capture-ROI border drawn just OUTSIDE the captured table bounds
 *  - Offset corner brackets around targets with dark halo (active target 1.6x thicker)
 *    so marks stay out of the detector's own capture
 *  - 20 ms forward lead projection on moving balls
 *  - Aim point diamond + Cue->Ghost->Pocket line + cushion/combo/deflection + BIH target
 *  - Dual field-of-view cones (inner precision pot cone & outer deflection watch cone)
 *  - Reach circle (dimmer while auto-fire is off) and virtual-finger touch-area ring
 *  - Monospace telemetry readout (FPS, result age ms, backend, learned gain/delay/conf, thermal)
 *
 * Hosted in a WindowManager overlay window with alpha kept strictly below 0.8f for Android 12+
 * pass-through touch compliance.
 */
class ImGuiTextureOverlayView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(value: Float): Float = value * density

    private val windowOrigin = IntArray(2)
    private var displayWidthPx = 0
    private var displayHeightPx = 0
    private var surfaceReady = false
    private var nativeSurfaceAttached = false
    private var nativeSurface: Surface? = null

    private var frameResult: VisionFrameResult? = null
    private var corners: TableCorners? = null
    private var selectedIndex = 0
    private var showExtendedLines = true
    private var showDeflection = true
    private var showDualFov = true
    private var showReadouts = true
    private var showRoiSquare = true
    private var showTouchAreaRing = true
    private var streamerMode = false
    private var autoFireArmed = false
    private var touchAreaCenterNorm: Vec2? = null
    private var innerFovDeg = 6.0f
    private var outerFovDeg = 22.0f
    private var isLocked = false
    private var needsRecalibration = false
    private var telemetry = CameraFeedbackTelemetry()
    private var activeHomography: TableHomography? = null
    private var activeOffX = 0f
    private var activeOffY = 0f

    private val pocketDetectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        color = Color.argb(210, 28, 232, 181)
    }
    private val pocketDefaultPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3.5f)), 0f)
        color = Color.argb(200, 255, 196, 64)
    }
    private val cueUncertainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        pathEffect = DashPathEffect(floatArrayOf(dp(3.5f), dp(3f)), 0f)
        color = Color.argb(220, 255, 196, 64)
    }

    private val cornerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.6f)
        strokeCap = Paint.Cap.SQUARE
        color = Color.argb(95, 0, 0, 0)
    }
    private val cornerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        strokeCap = Paint.Cap.SQUARE
    }
    private val roiOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = Color.argb(145, 56, 152, 255)
    }
    private val reachCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }
    private val touchRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.3f)
        color = Color.argb(155, 255, 196, 64)
    }
    private val touchRingFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(24, 255, 196, 64)
    }
    private val innerFovFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(26, 28, 232, 181)
    }
    private val innerFovEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(3.5f)), 0f)
        color = Color.argb(145, 28, 232, 181)
    }
    private val outerFovFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(16, 255, 206, 72)
    }
    private val outerFovEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4.5f)), 0f)
        color = Color.argb(110, 255, 206, 72)
    }
    private val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.0f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(76, 0, 0, 0)
    }
    private val cueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.65f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(235, 0, 229, 255)
    }
    private val extCuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.15f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5.5f), dp(4.5f)), 0f)
        color = Color.argb(135, 88, 238, 255)
    }
    private val objectLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(240, 28, 232, 181)
    }
    private val bankLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.7f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(235, 255, 206, 72)
    }
    private val comboLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.65f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(230, 111, 230, 255)
    }
    private val deflectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        pathEffect = DashPathEffect(floatArrayOf(dp(5.5f), dp(4.5f)), 0f)
        color = Color.argb(190, 255, 212, 102)
    }
    private val aimRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        color = Color.argb(240, 86, 245, 212)
    }
    private val aimDiamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(245, 255, 255, 255)
    }
    private val aimFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(28, 86, 245, 212)
    }
    private val powerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(225, 28, 232, 181)
    }
    private val pocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.65f)
        color = Color.argb(220, 111, 255, 233)
    }
    private val bihRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.0f)
        color = Color.argb(240, 224, 130, 255)
    }
    private val bihFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(42, 224, 130, 255)
    }
    private val readoutBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(208, 10, 16, 18)
    }
    private val readoutBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
        color = Color.argb(145, 28, 232, 181)
    }
    private val readoutHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(111, 255, 233)
        typeface = Typeface.MONOSPACE
        textSize = dp(8.8f)
        isFakeBoldText = true
    }
    private val readoutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 226, 240, 238)
        typeface = Typeface.MONOSPACE
        textSize = dp(8.5f)
    }
    private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(245, 210, 255)
        typeface = Typeface.MONOSPACE
        textSize = dp(8.5f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val nextCueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
        pathEffect = DashPathEffect(floatArrayOf(dp(3.5f), dp(3.5f)), 0f)
        color = Color.argb(145, 111, 230, 255)
    }
    private val nextCueRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.3f)
        color = Color.argb(185, 111, 230, 255)
    }
    private val nextCueTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 145, 240, 255)
        typeface = Typeface.MONOSPACE
        textSize = dp(7.6f)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val wedgePath = Path()
    private val diamondPath = Path()
    private val readoutRect = RectF()

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun setDisplaySize(widthPx: Int, heightPx: Int) {
        displayWidthPx = widthPx.coerceAtLeast(1)
        displayHeightPx = heightPx.coerceAtLeast(1)
        renderNow()
    }

    fun updateState(
        result: VisionFrameResult?,
        savedCorners: TableCorners?,
        solutionIndex: Int,
        extendedLines: Boolean,
        deflectionPath: Boolean,
        showDualFov: Boolean,
        showReadouts: Boolean,
        showRoiSquare: Boolean,
        showTouchAreaRing: Boolean,
        streamerMode: Boolean,
        autoFireArmed: Boolean,
        touchAreaCenterNorm: Vec2?,
        innerFovDeg: Float,
        outerFovDeg: Float,
        locked: Boolean,
        needsRecal: Boolean,
        feedbackTelemetry: CameraFeedbackTelemetry,
    ) {
        frameResult = result
        corners = savedCorners
        selectedIndex = solutionIndex
        showExtendedLines = extendedLines
        showDeflection = deflectionPath
        this.showDualFov = showDualFov
        this.showReadouts = showReadouts
        this.showRoiSquare = showRoiSquare
        this.showTouchAreaRing = showTouchAreaRing
        this.streamerMode = streamerMode
        this.autoFireArmed = autoFireArmed
        this.touchAreaCenterNorm = touchAreaCenterNorm
        this.innerFovDeg = innerFovDeg.coerceIn(2.0f, 18.0f)
        this.outerFovDeg = outerFovDeg.coerceIn(this.innerFovDeg + 4.0f, 45.0f)
        isLocked = locked
        needsRecalibration = needsRecal
        telemetry = feedbackTelemetry
        renderNow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceReady = true
        if (NativeBridge.hasCompiledMlOrImGui) {
            val s = Surface(surface)
            if (NativeBridge.attachOverlaySurface(s, width, height)) {
                nativeSurface = s
                nativeSurfaceAttached = true
                return
            }
            s.release()
        }
        renderNow()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (!nativeSurfaceAttached) renderNow()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        surfaceReady = false
        if (nativeSurfaceAttached) {
            NativeBridge.detachOverlaySurface()
            nativeSurface?.release()
            nativeSurface = null
            nativeSurfaceAttached = false
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    fun renderNow() {
        if (!surfaceReady || nativeSurfaceAttached || !isAvailable || visibility != VISIBLE) return
        val canvas: Canvas = try {
            lockCanvas()
        } catch (_: Throwable) {
            null
        } ?: return
        try {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            // Streamer mode: draw nothing over the game while vision/aim continue running
            if (!streamerMode) {
                drawHudFrame(canvas)
            }
        } finally {
            runCatching { unlockCanvasAndPost(canvas) }
        }
    }

    private fun resolveDisplaySize(): Pair<Float, Float> {
        var dw = (if (displayWidthPx > 0) displayWidthPx else width).coerceAtLeast(1).toFloat()
        var dh = (if (displayHeightPx > 0) displayHeightPx else height).coerceAtLeast(1).toFloat()
        if (width > 0 && height > 0 && (width > height) != (dw > dh)) {
            val tmp = dw
            dw = dh
            dh = tmp
        }
        return dw to dh
    }

    private fun drawHudFrame(canvas: Canvas) {
        val res = frameResult ?: return
        if (width <= 0 || height <= 0) return

        getLocationOnScreen(windowOrigin)
        val (dw, dh) = resolveDisplaySize()
        val offX = windowOrigin[0].toFloat()
        val offY = windowOrigin[1].toFloat()

        val b = res.tableBounds
        val left = b.left * dw - offX
        val top = b.top * dh - offY
        val tw = b.width * dw
        val th = b.height * dh
        val geom = res.geometry
        val shortSide = minOf(tw, th).coerceAtLeast(1f)
        val ballPx = geom.ballRadius * shortSide

        // 1. Blue capture-ROI border drawn OUTSIDE the table capture box so detector never sees it
        if (showRoiSquare) {
            val pad = dp(6f)
            canvas.drawRect(left - pad, top - pad, left + tw + pad, top + th + pad, roiOuterPaint)
        }

        // 2. Outer L-bracket table corner marks (offset slightly outward to avoid poisoning edge detection)
        val effectiveCorners = res.tableCorners ?: (if (res.isManualTable && corners != null) corners!! else TableCorners.fromRect(b))
        activeOffX = offX
        activeOffY = offY
        activeHomography = TableHomography.fromCorners(
            corners = effectiveCorners,
            displayWidthPx = dw.toInt().coerceAtLeast(1),
            displayHeightPx = dh.toInt().coerceAtLeast(1),
            geometry = geom,
        )
        drawTableCornerMarks(canvas, effectiveCorners, dw, dh, offX, offY, shortSide)

        // 2b. Pocket markers: solid emerald = detected, dashed amber = fallback default
        for (pocket in geom.pockets()) {
            val pPt = toScreenPoint(pocket.position, left, top, tw, th, geom)
            val paint = if (pocket.source == PocketSource.DETECTED) pocketDetectedPaint else pocketDefaultPaint
            canvas.drawCircle(pPt.x, pPt.y, ballPx * 1.48f, paint)
        }

        val activeRay = res.activeCushionRay
        val activeSol = res.solutions.getOrNull(selectedIndex) ?: res.solutions.firstOrNull()
        val activeTargetId = activeSol?.targetBall?.id
        val bihPlacement = if (res.ballInHandState == BallInHandState.MY_BALL_IN_HAND) res.bestBallInHandPlacement else null

        // 3. Offset corner brackets around tracked balls (20 ms lead projection; active target 1.6x thicker)
        drawOffsetBallBrackets(canvas, res, activeTargetId, left, top, tw, th, geom, ballPx)
        if (res.cueUncertain) {
            res.balls.firstOrNull { it.kind == BallKind.CUE }?.let { cue ->
                val cPt = toScreenPoint(cue.position, left, top, tw, th, geom)
                canvas.drawCircle(cPt.x, cPt.y, ballPx * 1.72f, cueUncertainPaint)
            }
        }

        val cueBall = res.balls.firstOrNull { it.kind == BallKind.CUE }
        val aimOriginTable = bihPlacement?.cuePosition ?: cueBall?.let { leadProject(it, geom) }
        val aimAngleRad = when {
            bihPlacement != null -> bihPlacement.solution.recommendedAngleRad
            activeRay != null -> {
                val p0 = activeRay.rayPoints.getOrNull(0)
                val p1 = activeRay.rayPoints.getOrNull(1)
                if (p0 != null && p1 != null) atan2(p1.y - p0.y, p1.x - p0.x) else null
            }
            activeSol != null -> activeSol.recommendedAngleRad
            else -> null
        }

        // 4. Target reach circle (dimmer when auto-fire is off) & dual FOV cones
        if (aimOriginTable != null) {
            val originPx = toScreenPoint(aimOriginTable, left, top, tw, th, geom)
            reachCirclePaint.color = if (autoFireArmed) Color.argb(145, 255, 92, 92) else Color.argb(65, 255, 92, 92)
            canvas.drawCircle(originPx.x, originPx.y, (shortSide * 0.44f).coerceIn(dp(64f), dp(240f)), reachCirclePaint)

            if (showDualFov && aimAngleRad != null) {
                val endTable = aimOriginTable + Vec2(cos(aimAngleRad), sin(aimAngleRad)) * (geom.width * 0.42f)
                val endPx = toScreenPoint(endTable, left, top, tw, th, geom)
                val screenAngle = atan2(endPx.y - originPx.y, endPx.x - originPx.x)
                val coneRadius = (shortSide * 0.46f).coerceIn(dp(70f), dp(260f))
                drawFovCone(canvas, originPx, screenAngle, outerFovDeg, coneRadius, outerFovFillPaint, outerFovEdgePaint)
                drawFovCone(canvas, originPx, screenAngle, innerFovDeg, coneRadius * 0.90f, innerFovFillPaint, innerFovEdgePaint)
            }
        }

        // 5. Touch-area circle showing where the extra virtual finger drags
        if (showTouchAreaRing) {
            val tc = touchAreaCenterNorm
            if (tc != null) {
                val tx = tc.x * dw - offX
                val ty = tc.y * dh - offY
                val tr = dp(24f)
                canvas.drawCircle(tx, ty, tr, touchRingFillPaint)
                canvas.drawCircle(tx, ty, tr, touchRingPaint)
                canvas.drawText("TCH", tx, ty - tr - dp(3f), tagTextPaint)
            }
        }

        // 6. Aim point diamond + Ghost-to-Pocket line / cushion / combo / BIH
        when {
            bihPlacement != null -> drawBallInHand(canvas, res, bihPlacement, left, top, tw, th, geom, ballPx)
            activeRay != null -> drawRayTrace(canvas, activeRay, left, top, tw, th, geom, shortSide, ballPx, res.isAimLineTracked)
            activeSol != null -> drawSolution(canvas, activeSol, left, top, tw, th, geom, ballPx)
        }

        // 7. Monospace performance & camera-learning readout
        if (showReadouts) {
            val cutDeg = activeRay?.cutAngleDegrees ?: activeSol?.cutAngleDegrees ?: 0f
            val powerPct = activeRay?.recommendedPowerPercent ?: activeSol?.recommendedPowerPercent ?: 0
            drawReadoutPanel(canvas, left, top + th, tw, res, cutDeg, powerPct)
        }
    }

    private fun leadProject(ball: PoolBall, geom: TableGeometry): Vec2 {
        if (!ball.isMoving) return ball.position
        val leadSec = 0.020f
        return Vec2(
            (ball.position.x + ball.velocity.x * leadSec).coerceIn(geom.ballRadius, geom.width - geom.ballRadius),
            (ball.position.y + ball.velocity.y * leadSec).coerceIn(geom.ballRadius, geom.height - geom.ballRadius),
        )
    }

    private fun drawTableCornerMarks(
        canvas: Canvas,
        c: TableCorners,
        dw: Float,
        dh: Float,
        offX: Float,
        offY: Float,
        shortSide: Float,
    ) {
        val pad = dp(5f)
        val tl = PointF(c.topLeft.x * dw - offX - pad, c.topLeft.y * dh - offY - pad)
        val tr = PointF(c.topRight.x * dw - offX + pad, c.topRight.y * dh - offY - pad)
        val bl = PointF(c.bottomLeft.x * dw - offX - pad, c.bottomLeft.y * dh - offY + pad)
        val br = PointF(c.bottomRight.x * dw - offX + pad, c.bottomRight.y * dh - offY + pad)

        cornerStrokePaint.color = when {
            needsRecalibration && !isLocked -> Color.rgb(255, 165, 64)
            isLocked -> Color.rgb(255, 206, 72)
            else -> Color.rgb(0, 229, 255)
        }
        cornerStrokePaint.strokeWidth = dp(2.1f)
        val arm = (shortSide * 0.055f).coerceIn(dp(12f), dp(26f))
        drawBracket(canvas, tl.x, tl.y, arm, arm)
        drawBracket(canvas, tr.x, tr.y, -arm, arm)
        drawBracket(canvas, bl.x, bl.y, arm, -arm)
        drawBracket(canvas, br.x, br.y, -arm, -arm)
    }

    private fun drawOffsetBallBrackets(
        canvas: Canvas,
        res: VisionFrameResult,
        activeTargetId: Int?,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        ballPx: Float,
    ) {
        val group = res.playerGroup
        for (ball in res.balls) {
            val pt = toScreenPoint(leadProject(ball, geom), left, top, tw, th, geom)
            val isLegal = when (ball.kind) {
                BallKind.CUE -> true
                BallKind.SOLID -> group == BallGroup.OPEN || group == BallGroup.SOLIDS
                BallKind.STRIPE -> group == BallGroup.OPEN || group == BallGroup.STRIPES
                BallKind.EIGHT -> group == BallGroup.EIGHT_ONLY
            }
            val isFocused = ball.id == activeTargetId
            val halfBox = ballPx * 1.48f
            val arm = (halfBox * 0.48f).coerceAtLeast(dp(4.5f))

            cornerStrokePaint.strokeWidth = if (isFocused) dp(2.4f) else dp(1.5f)
            cornerStrokePaint.color = when {
                ball.kind == BallKind.CUE -> Color.argb(215, 255, 255, 255)
                !isLegal -> Color.argb(72, 185, 198, 195)
                ball.kind == BallKind.SOLID -> Color.argb(210, 28, 232, 181)
                ball.kind == BallKind.STRIPE -> Color.argb(215, 0, 229, 255)
                ball.kind == BallKind.EIGHT -> Color.argb(225, 255, 196, 64)
                else -> Color.argb(80, 185, 198, 195)
            }
            drawBracket(canvas, pt.x - halfBox, pt.y - halfBox, arm, arm)
            drawBracket(canvas, pt.x + halfBox, pt.y - halfBox, -arm, arm)
            drawBracket(canvas, pt.x - halfBox, pt.y + halfBox, arm, -arm)
            drawBracket(canvas, pt.x + halfBox, pt.y + halfBox, -arm, -arm)
        }
    }

    private fun drawBracket(canvas: Canvas, x: Float, y: Float, dx: Float, dy: Float) {
        canvas.drawLine(x, y, x + dx, y, cornerHaloPaint)
        canvas.drawLine(x, y, x, y + dy, cornerHaloPaint)
        canvas.drawLine(x, y, x + dx, y, cornerStrokePaint)
        canvas.drawLine(x, y, x, y + dy, cornerStrokePaint)
    }

    private fun drawFovCone(
        canvas: Canvas,
        origin: PointF,
        centerRad: Float,
        halfAngleDeg: Float,
        radiusPx: Float,
        fillPaint: Paint,
        edgePaint: Paint,
    ) {
        val halfRad = Math.toRadians(halfAngleDeg.toDouble()).toFloat()
        val a0 = centerRad - halfRad
        val a1 = centerRad + halfRad
        val x0 = origin.x + cos(a0) * radiusPx
        val y0 = origin.y + sin(a0) * radiusPx
        val x1 = origin.x + cos(a1) * radiusPx
        val y1 = origin.y + sin(a1) * radiusPx

        wedgePath.reset()
        wedgePath.moveTo(origin.x, origin.y)
        wedgePath.lineTo(x0, y0)
        val arcRect = RectF(origin.x - radiusPx, origin.y - radiusPx, origin.x + radiusPx, origin.y + radiusPx)
        wedgePath.arcTo(arcRect, Math.toDegrees(a0.toDouble()).toFloat(), halfAngleDeg * 2f, false)
        wedgePath.close()
        canvas.drawPath(wedgePath, fillPaint)
        canvas.drawLine(origin.x, origin.y, x0, y0, edgePaint)
        canvas.drawLine(origin.x, origin.y, x1, y1, edgePaint)
    }

    private fun drawBallInHand(
        canvas: Canvas,
        res: VisionFrameResult,
        placement: com.example.model.BallInHandPlacement,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        ballPx: Float,
    ) {
        val targetPt = toScreenPoint(placement.cuePosition, left, top, tw, th, geom)
        res.balls.firstOrNull { it.kind == BallKind.CUE }?.let { cue ->
            val cuePt = toScreenPoint(cue.position, left, top, tw, th, geom)
            drawCased(canvas, cuePt.x, cuePt.y, targetPt.x, targetPt.y, bihRingPaint)
        }
        canvas.drawCircle(targetPt.x, targetPt.y, ballPx * 1.25f, bihFillPaint)
        canvas.drawCircle(targetPt.x, targetPt.y, ballPx * 1.25f, bihRingPaint)
        canvas.drawText("BIH", targetPt.x, targetPt.y - ballPx * 1.48f, tagTextPaint)
        drawSolution(canvas, placement.solution, left, top, tw, th, geom, ballPx)
    }

    private fun drawSolution(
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
            drawCased(canvas, e0.x, e0.y, e1.x, e1.y, extCuePaint)
        }
        if (sol.cuePath.size >= 2) {
            val cuePaint = if (sol.shotType == ShotType.KICK) bankLinePaint else cueLinePaint
            for (i in 0 until sol.cuePath.lastIndex) {
                val p0 = toScreenPoint(sol.cuePath[i], left, top, tw, th, geom)
                val p1 = toScreenPoint(sol.cuePath[i + 1], left, top, tw, th, geom)
                drawCased(canvas, p0.x, p0.y, p1.x, p1.y, cuePaint)
            }
        }
        val gPt = toScreenPoint(sol.ghostBall, left, top, tw, th, geom)
        drawAimPointDiamond(canvas, gPt, ballPx, sol.recommendedPowerPercent)

        val objPts = sol.objectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
        val pObj = if (sol.shotType == ShotType.BANK || sol.shotType == ShotType.KICK) bankLinePaint else objectLinePaint
        for (i in 0 until objPts.lastIndex) {
            drawCased(canvas, objPts[i].x, objPts[i].y, objPts[i + 1].x, objPts[i + 1].y, pObj)
        }
        if (sol.comboObjectPath.size >= 2) {
            val cPts = sol.comboObjectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until cPts.lastIndex) {
                drawCased(canvas, cPts[i].x, cPts[i].y, cPts[i + 1].x, cPts[i + 1].y, comboLinePaint)
            }
        }
        sol.bankBouncePoint?.let { drawBounceDiamond(canvas, toScreenPoint(it, left, top, tw, th, geom)) }
        val pScreen = toScreenPoint(sol.pocket.position, left, top, tw, th, geom)
        canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.52f, pocketPaint)
        if (showDeflection && sol.cueDeflectionPath.size >= 2) {
            val pts = if (showExtendedLines && sol.extendedDeflectionLine.size >= 2) sol.extendedDeflectionLine else sol.cueDeflectionPath
            val d0 = toScreenPoint(pts[0], left, top, tw, th, geom)
            val d1 = toScreenPoint(pts[1], left, top, tw, th, geom)
            drawCased(canvas, d0.x, d0.y, d1.x, d1.y, deflectionPaint)
        }
        sol.simFinalCuePos?.let { stopPos ->
            if (!sol.simCueScratched) {
                val sPt = toScreenPoint(stopPos, left, top, tw, th, geom)
                canvas.drawLine(gPt.x, gPt.y, sPt.x, sPt.y, nextCueLinePaint)
                canvas.drawCircle(sPt.x, sPt.y, ballPx * 0.72f, nextCueRingPaint)
                canvas.drawText("NEXT", sPt.x, sPt.y - ballPx * 0.96f, nextCueTextPaint)
            }
        }
    }

    private fun drawRayTrace(
        canvas: Canvas,
        trace: CushionRayTrace,
        left: Float,
        top: Float,
        tw: Float,
        th: Float,
        geom: TableGeometry,
        shortSide: Float,
        ballPx: Float,
        blendPreLine: Boolean,
    ) {
        val pts = trace.rayPoints.map { toScreenPoint(it, left, top, tw, th, geom) }
        val preSpanPx = (trace.preExistingLineSpanUnit * shortSide - dp(4f)).coerceAtLeast(0f)
        for (i in 0 until pts.lastIndex) {
            val p0 = pts[i]
            val p1 = pts[i + 1]
            if (i == 0 && blendPreLine && preSpanPx > ballPx * 1.15f) {
                val len = hypot(p1.x - p0.x, p1.y - p0.y)
                if (len > preSpanPx + dp(4f)) {
                    val t = (preSpanPx / len).coerceIn(0f, 1f)
                    drawCased(canvas, p0.x + (p1.x - p0.x) * t, p0.y + (p1.y - p0.y) * t, p1.x, p1.y, cueLinePaint)
                }
            } else {
                drawCased(canvas, p0.x, p0.y, p1.x, p1.y, if (i == 0) cueLinePaint else bankLinePaint)
            }
        }
        trace.bouncePoints.forEach { drawBounceDiamond(canvas, toScreenPoint(it, left, top, tw, th, geom)) }
        trace.ghostImpactCenter?.let {
            drawAimPointDiamond(canvas, toScreenPoint(it, left, top, tw, th, geom), ballPx, trace.recommendedPowerPercent)
        }
        val objPts = trace.objectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
        for (i in 0 until objPts.lastIndex) {
            drawCased(canvas, objPts[i].x, objPts[i].y, objPts[i + 1].x, objPts[i + 1].y, objectLinePaint)
        }
        if (trace.comboObjectPath.size >= 2) {
            val cPts = trace.comboObjectPath.map { toScreenPoint(it, left, top, tw, th, geom) }
            for (i in 0 until cPts.lastIndex) {
                drawCased(canvas, cPts[i].x, cPts[i].y, cPts[i + 1].x, cPts[i + 1].y, comboLinePaint)
            }
        }
        if (showDeflection && trace.extendedCueDeflection.size >= 2) {
            val d0 = toScreenPoint(trace.extendedCueDeflection[0], left, top, tw, th, geom)
            val d1 = toScreenPoint(trace.extendedCueDeflection[1], left, top, tw, th, geom)
            drawCased(canvas, d0.x, d0.y, d1.x, d1.y, deflectionPaint)
        }
        trace.targetPocket?.let { pocket ->
            val pScreen = toScreenPoint(pocket.position, left, top, tw, th, geom)
            canvas.drawCircle(pScreen.x, pScreen.y, ballPx * 1.52f, pocketPaint)
        }
    }

    private fun drawAimPointDiamond(canvas: Canvas, center: PointF, ballPx: Float, powerPercent: Int) {
        canvas.drawCircle(center.x, center.y, ballPx, aimFillPaint)
        canvas.drawCircle(center.x, center.y, ballPx, aimRingPaint)
        val d = dp(4.6f)
        diamondPath.reset()
        diamondPath.moveTo(center.x, center.y - d)
        diamondPath.lineTo(center.x + d, center.y)
        diamondPath.lineTo(center.x, center.y + d)
        diamondPath.lineTo(center.x - d, center.y)
        diamondPath.close()
        canvas.drawPath(diamondPath, aimDiamondPaint)
        if (powerPercent > 0) {
            val arcR = ballPx * 1.32f
            canvas.drawArc(
                center.x - arcR,
                center.y - arcR,
                center.x + arcR,
                center.y + arcR,
                -90f,
                powerPercent.coerceIn(0, 100) * 3.6f,
                false,
                powerArcPaint,
            )
        }
    }

    private fun drawBounceDiamond(canvas: Canvas, p: PointF) {
        val d = dp(4.2f)
        diamondPath.reset()
        diamondPath.moveTo(p.x, p.y - d)
        diamondPath.lineTo(p.x + d, p.y)
        diamondPath.lineTo(p.x, p.y + d)
        diamondPath.lineTo(p.x - d, p.y)
        diamondPath.close()
        canvas.drawPath(diamondPath, bankLinePaint)
    }

    private fun drawReadoutPanel(
        canvas: Canvas,
        tableLeft: Float,
        tableBottom: Float,
        tableWidth: Float,
        res: VisionFrameResult,
        cutDeg: Float,
        powerPct: Int,
    ) {
        val line1 = "IMGUI::HUD  ${telemetry.activeBackendLabel}  ${"%.0f".format(telemetry.fps)}fps  ${telemetry.resultAgeMs}ms  THRM:${telemetry.thermalStatusLabel}"
        val line2 = "G ${"%.2f".format(telemetry.measuredGain)}x  DLY ${telemetry.learnedDelayMs.roundToInt()}ms  C:${(telemetry.responseConfidence * 100).roundToInt()}%  STB:${(telemetry.stabilityFactor * 100).roundToInt()}%"
        val line3 = "ERR ${"%.2f".format(telemetry.errorDeg)}°  CUT ${"%.0f".format(cutDeg)}°  MOT:${(telemetry.motionQuality * 100).roundToInt()}%  DRP:${telemetry.droppedFrames}"
        val lockStr = if (isLocked) "LOCK" else "OPEN"
        val line4 = "PWR $powerPct%  ${res.turnOwner.shortLabel}/${res.playerGroup.shortLabel}  ${telemetry.activeTouchLabel}  ${res.balls.size}B  $lockStr"

        val padX = dp(8f)
        val padY = dp(5f)
        val lineH = dp(11.2f)
        val maxW = maxOf(
            readoutHeaderPaint.measureText(line1),
            readoutTextPaint.measureText(line2),
            readoutTextPaint.measureText(line3),
            readoutTextPaint.measureText(line4),
        ).coerceAtMost((tableWidth * 0.78f).coerceAtLeast(dp(190f)))

        val boxW = maxW + padX * 2f
        val boxH = padY * 2f + lineH * 4f
        val x = tableLeft.coerceIn(dp(8f), (width - boxW - dp(8f)).coerceAtLeast(dp(8f)))
        val y = (tableBottom - boxH - dp(6f)).coerceIn(dp(56f), (height - boxH - dp(8f)).coerceAtLeast(dp(56f)))

        readoutRect.set(x, y, x + boxW, y + boxH)
        canvas.drawRoundRect(readoutRect, dp(6f), dp(6f), readoutBgPaint)
        canvas.drawRoundRect(readoutRect, dp(6f), dp(6f), readoutBorderPaint)
        canvas.drawText(line1, x + padX, y + padY + lineH * 0.80f, readoutHeaderPaint)
        canvas.drawText(line2, x + padX, y + padY + lineH * 1.80f, readoutTextPaint)
        canvas.drawText(line3, x + padX, y + padY + lineH * 2.80f, readoutTextPaint)
        canvas.drawText(line4, x + padX, y + padY + lineH * 3.80f, readoutTextPaint)
    }

    private fun drawCased(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, core: Paint) {
        canvas.drawLine(x0, y0, x1, y1, casingPaint)
        canvas.drawLine(x0, y0, x1, y1, core)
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
            PointF(left + (v.y / geom.height) * tw, top + (v.x / geom.width) * th)
        } else {
            PointF(left + (v.x / geom.width) * tw, top + (v.y / geom.height) * th)
        }
    }
}
