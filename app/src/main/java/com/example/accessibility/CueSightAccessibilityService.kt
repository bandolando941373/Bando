package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import com.example.model.Vec2
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot

/**
 * AccessibilityService providing automated touch injection (dispatchGesture)
 * for CueSight's closed-loop Auto-Aim (clean Tap-to-Aim + circular Arc-Rotation)
 * and Auto-Shoot power-bar / cue pullback without root or ADB.
 */
class CueSightAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.trim().orEmpty()
            if (isCandidateGamePackage(pkg)) {
                _activeForegroundPackage.value = pkg
            }
        }
    }

    private fun isCandidateGamePackage(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == packageName) return false
        val lower = pkg.lowercase()
        if (lower == "android" ||
            lower == "com.android.systemui" ||
            lower == "com.android.settings" ||
            lower.contains("packageinstaller") ||
            lower.contains("permissioncontroller") ||
            lower.contains("inputmethod") ||
            lower.contains("gboard") ||
            lower.contains("keyboard") ||
            lower.contains("launcher") ||
            lower == "com.miui.home" ||
            lower == "com.sec.android.app.launcher"
        ) {
            return false
        }
        return true
    }

    override fun onInterrupt() {
        _isExecuting.value = false
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        _isConnected.value = false
        _isExecuting.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        _isConnected.value = false
        _isExecuting.value = false
        super.onDestroy()
    }

    fun executeAimOnly(
        plan: ShotGesturePlan,
        onComplete: (success: Boolean, message: String) -> Unit,
    ) {
        if (_isExecuting.value) {
            onComplete(false, "Gesture already in progress")
            return
        }
        val tx = plan.alignEndX ?: plan.alignStartX
        val ty = plan.alignEndY ?: plan.alignStartY
        if (tx == null || ty == null) {
            onComplete(false, "Aim alignment coordinates unavailable")
            return
        }
        dispatchCleanTap(tx, ty) { ok, msg ->
            onComplete(ok, if (ok) "Aimed: ${plan.shotLabel}" else msg)
        }
    }

    fun executeShotGesture(
        plan: ShotGesturePlan,
        onComplete: (success: Boolean, message: String) -> Unit,
    ) {
        if (_isExecuting.value) {
            onComplete(false, "Shot already in progress")
            return
        }
        val tx = plan.alignEndX ?: plan.alignStartX
        val ty = plan.alignEndY ?: plan.alignStartY
        if (tx != null && ty != null) {
            dispatchCleanTap(tx, ty) { ok, msg ->
                if (!ok) {
                    onComplete(false, msg)
                } else {
                    mainHandler.postDelayed({ dispatchPullStroke(plan, onComplete) }, 220L)
                }
            }
        } else {
            dispatchPullStroke(plan, onComplete)
        }
    }

    fun dispatchCleanTap(
        x: Float,
        y: Float,
        onDone: (success: Boolean, message: String) -> Unit,
    ) {
        if (_isExecuting.value) {
            onDone(false, "Gesture busy")
            return
        }
        _isExecuting.value = true
        // Tiny sub-pixel step (<1px << touchSlop) guarantees Android dispatches a valid tap (DOWN->UP)
        val tapPath = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.4f, y + 0.4f)
        }
        val stroke = GestureDescription.StrokeDescription(tapPath, 0L, 75L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onDone(true, "Tap-to-Aim sent") }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onDone(false, "Tap-to-Aim cancelled") }
                    }
                },
                mainHandler,
            )
        } catch (t: Throwable) {
            _isExecuting.value = false
            onDone(false, "Aim tap error: ${t.localizedMessage ?: "denied"}")
            return
        }
        if (!dispatched) {
            _isExecuting.value = false
            onDone(false, "Accessibility tap gesture rejected")
        }
    }

    private data class StrokeSegment(
        val path: Path,
        val durationMs: Long,
    )

    fun dispatchArcRotation(
        arcPoints: List<Vec2>,
        durationMs: Long = 210L,
        onDone: (success: Boolean, message: String) -> Unit,
    ) {
        if (arcPoints.size < 2) {
            onDone(true, "Arc tiny")
            return
        }
        if (_isExecuting.value) {
            onDone(false, "Gesture busy")
            return
        }
        _isExecuting.value = true

        val clampedDur = durationMs.coerceIn(95L, 340L)
        val arcPath = Path().apply {
            moveTo(arcPoints.first().x, arcPoints.first().y)
            for (i in 1 until arcPoints.size) {
                lineTo(arcPoints[i].x, arcPoints[i].y)
            }
        }
        val lastPt = arcPoints.last()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val dwellPath = Path().apply {
                moveTo(lastPt.x, lastPt.y)
                lineTo(lastPt.x + 0.1f, lastPt.y + 0.1f)
            }
            dispatchChainedStrokes(
                segments = listOf(
                    StrokeSegment(arcPath, clampedDur),
                    StrokeSegment(dwellPath, 28L),
                ),
                successMessage = "Arc-rotated cue",
                cancelMessage = "Arc rotation cancelled",
                errorPrefix = "Arc rotation error",
                onDone = onDone,
            )
            return
        }

        val stroke = GestureDescription.StrokeDescription(arcPath, 0L, clampedDur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onDone(true, "Arc-rotated cue") }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onDone(false, "Arc rotation cancelled") }
                    }
                },
                mainHandler,
            )
        } catch (t: Throwable) {
            _isExecuting.value = false
            onDone(false, "Arc rotation error: ${t.localizedMessage ?: "denied"}")
            return
        }
        if (!dispatched) {
            _isExecuting.value = false
            onDone(false, "Accessibility arc gesture rejected")
        }
    }

    fun dispatchPullStroke(
        plan: ShotGesturePlan,
        onComplete: (success: Boolean, message: String) -> Unit,
    ) {
        if (_isExecuting.value) {
            onComplete(false, "Gesture busy")
            return
        }
        _isExecuting.value = true

        val dx = plan.pullEndX - plan.pullStartX
        val dy = plan.pullEndY - plan.pullStartY
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val lockX = plan.pullStartX + ux * 0.2f
            val lockY = plan.pullStartY + uy * 0.2f
            val lockPath = Path().apply {
                moveTo(plan.pullStartX, plan.pullStartY)
                lineTo(lockX, lockY)
            }
            val dragPath = Path().apply {
                moveTo(lockX, lockY)
                lineTo(plan.pullEndX, plan.pullEndY)
            }
            val settlePath = Path().apply {
                moveTo(plan.pullEndX, plan.pullEndY)
                lineTo(plan.pullEndX + ux * 0.1f, plan.pullEndY + uy * 0.1f)
            }
            dispatchChainedStrokes(
                segments = listOf(
                    StrokeSegment(lockPath, 38L),
                    StrokeSegment(dragPath, plan.pullDurationMs.coerceIn(220L, 420L)),
                    StrokeSegment(settlePath, 28L),
                ),
                successMessage = "Fired ${plan.shotLabel} · ${plan.powerPercent}%",
                cancelMessage = "Power pull cancelled",
                errorPrefix = "Auto-shot failed",
                onDone = onComplete,
            )
            return
        }

        // API 24-25 single-stroke fallback with final dwell step
        val pullPath = Path().apply {
            moveTo(plan.pullStartX, plan.pullStartY)
            lineTo(plan.pullEndX, plan.pullEndY)
            lineTo(plan.pullEndX + ux * 1.2f, plan.pullEndY + uy * 1.2f)
        }
        val pullStroke = GestureDescription.StrokeDescription(
            pullPath,
            0L,
            plan.pullDurationMs,
        )
        val pullGesture = GestureDescription.Builder().addStroke(pullStroke).build()

        val started = try {
            dispatchGesture(
                pullGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post {
                            onComplete(true, "Fired ${plan.shotLabel} · ${plan.powerPercent}%")
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onComplete(false, "Power pull cancelled") }
                    }
                },
                mainHandler,
            )
        } catch (t: Throwable) {
            _isExecuting.value = false
            onComplete(false, "Auto-shot failed: ${t.localizedMessage ?: "denied"}")
            return
        }

        if (!started) {
            _isExecuting.value = false
            onComplete(false, "Auto-shot gesture rejected by OS")
        }
    }

    fun dispatchBallInHandMove(
        movePlan: BallInHandMovePlan,
        onComplete: (success: Boolean, message: String) -> Unit,
    ) {
        if (_isExecuting.value) {
            onComplete(false, "Gesture busy")
            return
        }
        _isExecuting.value = true

        val midX = movePlan.startX + (movePlan.endX - movePlan.startX) * 0.55f
        val midY = movePlan.startY + (movePlan.endY - movePlan.startY) * 0.55f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val gripX = movePlan.startX + 0.35f
            val gripY = movePlan.startY + 0.35f
            val gripPath = Path().apply {
                moveTo(movePlan.startX, movePlan.startY)
                lineTo(gripX, gripY)
            }
            val movePath = Path().apply {
                moveTo(gripX, gripY)
                lineTo(midX, midY)
                lineTo(movePlan.endX, movePlan.endY)
            }
            val dropPath = Path().apply {
                moveTo(movePlan.endX, movePlan.endY)
                lineTo(movePlan.endX + 0.3f, movePlan.endY + 0.3f)
            }
            dispatchChainedStrokes(
                segments = listOf(
                    StrokeSegment(gripPath, 50L),
                    StrokeSegment(movePath, movePlan.durationMs.coerceIn(360L, 700L)),
                    StrokeSegment(dropPath, 65L),
                ),
                successMessage = "Placed cue ball (Ball-in-Hand)",
                cancelMessage = "Ball-in-Hand move cancelled",
                errorPrefix = "Ball-in-Hand move failed",
                onDone = onComplete,
            )
            return
        }

        val dragPath = Path().apply {
            moveTo(movePlan.startX, movePlan.startY)
            lineTo(movePlan.startX + 0.4f, movePlan.startY + 0.4f)
            lineTo(midX, midY)
            lineTo(movePlan.endX, movePlan.endY)
            lineTo(movePlan.endX + 0.4f, movePlan.endY + 0.4f)
        }
        val stroke = GestureDescription.StrokeDescription(
            dragPath,
            0L,
            movePlan.durationMs.coerceIn(360L, 700L),
        )
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val started = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post {
                            onComplete(true, "Placed cue ball (Ball-in-Hand)")
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        _isExecuting.value = false
                        mainHandler.post { onComplete(false, "Ball-in-Hand move cancelled") }
                    }
                },
                mainHandler,
            )
        } catch (t: Throwable) {
            _isExecuting.value = false
            onComplete(false, "Ball-in-Hand move failed: ${t.localizedMessage ?: "denied"}")
            return
        }

        if (!started) {
            _isExecuting.value = false
            onComplete(false, "Ball-in-Hand gesture rejected by OS")
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun dispatchChainedStrokes(
        segments: List<StrokeSegment>,
        successMessage: String,
        cancelMessage: String,
        errorPrefix: String,
        onDone: (success: Boolean, message: String) -> Unit,
    ) {
        fun dispatchIndex(idx: Int, prevStroke: GestureDescription.StrokeDescription?) {
            val seg = segments[idx]
            val willContinue = idx < segments.lastIndex
            val stroke = if (prevStroke == null) {
                GestureDescription.StrokeDescription(seg.path, 0L, seg.durationMs, willContinue)
            } else {
                prevStroke.continueStroke(seg.path, 0L, seg.durationMs, willContinue)
            }
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val started = try {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (willContinue) {
                                dispatchIndex(idx + 1, stroke)
                            } else {
                                _isExecuting.value = false
                                mainHandler.post { onDone(true, successMessage) }
                            }
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            _isExecuting.value = false
                            mainHandler.post { onDone(false, cancelMessage) }
                        }
                    },
                    mainHandler,
                )
            } catch (t: Throwable) {
                _isExecuting.value = false
                mainHandler.post { onDone(false, "$errorPrefix: ${t.localizedMessage ?: "denied"}") }
                return
            }
            if (!started) {
                _isExecuting.value = false
                mainHandler.post { onDone(false, "$errorPrefix gesture rejected by OS") }
            }
        }
        dispatchIndex(0, null)
    }

    companion object {
        @Volatile
        var instance: CueSightAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _isExecuting = MutableStateFlow(false)
        val isExecuting: StateFlow<Boolean> = _isExecuting.asStateFlow()

        private val _activeForegroundPackage = MutableStateFlow<String?>(null)
        val activeForegroundPackage: StateFlow<String?> = _activeForegroundPackage.asStateFlow()

        fun isEnabledInSettings(context: Context): Boolean {
            if (_isConnected.value && instance != null) return true
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            val expectedName = "${context.packageName}/${CueSightAccessibilityService::class.java.name}"
            val shortName = "${context.packageName}/.accessibility.CueSightAccessibilityService"
            if (enabledServices.contains(expectedName) || enabledServices.contains(shortName)) {
                return true
            }
            val list = am?.getEnabledAccessibilityServiceList(
                android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
            ).orEmpty()
            return list.any {
                it.resolveInfo?.serviceInfo?.packageName == context.packageName &&
                    it.resolveInfo?.serviceInfo?.name == CueSightAccessibilityService::class.java.name
            }
        }
    }
}
