package com.example.touch

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.accessibility.BallInHandMovePlan
import com.example.accessibility.CueSightAccessibilityService
import com.example.accessibility.ShotGesturePlan
import com.example.model.TouchBackend
import com.example.model.Vec2
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter

enum class TouchFailureReason {
    NONE,
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    ROOT_NOT_FOUND,
    UINPUT_HELPER_MISSING,
    ACCESSIBILITY_DISABLED,
    DISPATCH_ERROR,
}

data class TouchBackendProbe(
    val requested: TouchBackend,
    val effective: TouchBackend,
    val ready: Boolean,
    val failure: TouchFailureReason = TouchFailureReason.NONE,
    val statusText: String,
)

/**
 * Unified virtual-finger injector abstracting:
 * - Shizuku helper spawning `cuesight_touch_helper` (`/dev/uinput` slot 9)
 * - Root `su` helper spawning `cuesight_touch_helper` (`/dev/uinput` slot 9)
 * - Non-root AccessibilityService multi-phase fallback (works out of the box)
 */
object TouchInjector {

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val HELPER_BINARY_NAME = "cuesight_touch_helper"

    private val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/debug_ramdisk/su",
        "/data/adb/magisk/magisk",
        "/data/adb/ksu/bin/ksud",
    )

    @Volatile
    private var helperProcess: Process? = null

    @Volatile
    private var helperWriter: BufferedWriter? = null

    fun detectSuBinary(): String? {
        for (path in SU_CANDIDATES) {
            if (runCatching { File(path).exists() && File(path).canExecute() }.getOrDefault(false)) {
                return path
            }
        }
        val pathEnv = System.getenv("PATH").orEmpty()
        for (dir in pathEnv.split(':')) {
            if (dir.isBlank()) continue
            val candidate = File(dir, "su")
            if (runCatching { candidate.exists() && candidate.canExecute() }.getOrDefault(false)) {
                return candidate.absolutePath
            }
        }
        return null
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    SHIZUKU_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            }
            true
        }.getOrDefault(false)
    }

    fun probe(context: Context, requested: TouchBackend): TouchBackendProbe {
        val accReady = CueSightAccessibilityService.isEnabledInSettings(context)
        val helperFile = File(context.applicationInfo.nativeLibraryDir, HELPER_BINARY_NAME)
        val helperReady = helperFile.exists() && helperFile.canExecute()

        return when (requested) {
            TouchBackend.ROOT_UINPUT_HELPER -> {
                val suPath = detectSuBinary()
                when {
                    suPath == null -> TouchBackendProbe(
                        requested = requested,
                        effective = if (accReady) TouchBackend.ACCESSIBILITY else requested,
                        ready = accReady,
                        failure = TouchFailureReason.ROOT_NOT_FOUND,
                        statusText = if (accReady) "No root su found · Accessibility fallback" else "No root su found",
                    )
                    !helperReady -> TouchBackendProbe(
                        requested = requested,
                        effective = if (accReady) TouchBackend.ACCESSIBILITY else requested,
                        ready = accReady,
                        failure = TouchFailureReason.UINPUT_HELPER_MISSING,
                        statusText = if (accReady) "uinput helper not bundled · Accessibility fallback" else "uinput helper not bundled",
                    )
                    else -> TouchBackendProbe(
                        requested = requested,
                        effective = TouchBackend.ROOT_UINPUT_HELPER,
                        ready = true,
                        statusText = "Root uinput ready ($suPath)",
                    )
                }
            }
            TouchBackend.SHIZUKU_VIRTUAL_FINGER -> {
                val installed = isShizukuInstalled(context)
                when {
                    !installed -> TouchBackendProbe(
                        requested = requested,
                        effective = if (accReady) TouchBackend.ACCESSIBILITY else requested,
                        ready = accReady,
                        failure = TouchFailureReason.SHIZUKU_NOT_INSTALLED,
                        statusText = if (accReady) "Shizuku not installed · Accessibility fallback" else "Shizuku not installed",
                    )
                    !helperReady -> TouchBackendProbe(
                        requested = requested,
                        effective = if (accReady) TouchBackend.ACCESSIBILITY else requested,
                        ready = accReady,
                        failure = TouchFailureReason.UINPUT_HELPER_MISSING,
                        statusText = if (accReady) "Shizuku found; uinput helper pending · Accessibility active" else "Shizuku found; helper pending",
                    )
                    else -> TouchBackendProbe(
                        requested = requested,
                        effective = if (accReady) TouchBackend.ACCESSIBILITY else requested,
                        ready = accReady,
                        failure = TouchFailureReason.SHIZUKU_NOT_RUNNING,
                        statusText = "Shizuku app found · Accessibility fallback ready",
                    )
                }
            }
            TouchBackend.ACCESSIBILITY -> TouchBackendProbe(
                requested = requested,
                effective = TouchBackend.ACCESSIBILITY,
                ready = accReady,
                failure = if (accReady) TouchFailureReason.NONE else TouchFailureReason.ACCESSIBILITY_DISABLED,
                statusText = if (accReady) "Accessibility virtual strokes active" else "Enable CueSight Auto-Shoot in Accessibility",
            )
        }
    }

    /**
     * Dispatches a single extra-finger drag (`DOWN -> MOVE* -> UP`) via root `cuesight_touch_helper`
     * when available, returning `false` cleanly so callers can fall back to AccessibilityService.
     */
    fun tryDispatchRootVirtualDrag(
        context: Context,
        points: List<Vec2>,
        screenW: Int,
        screenH: Int,
        stepDelayMs: Long,
    ): Boolean {
        if (points.size < 2) return false
        val suPath = detectSuBinary() ?: return false
        val helperFile = File(context.applicationInfo.nativeLibraryDir, HELPER_BINARY_NAME)
        if (!helperFile.exists() || !helperFile.canExecute()) return false

        return runCatching {
            val writer = ensureRootHelper(suPath, helperFile.absolutePath, screenW, screenH) ?: return false
            val first = points.first()
            writer.write("DOWN ${first.x.toInt()} ${first.y.toInt()}\n")
            writer.flush()
            for (i in 1 until points.size) {
                if (stepDelayMs > 0L) Thread.sleep(stepDelayMs)
                val p = points[i]
                writer.write("MOVE ${p.x.toInt()} ${p.y.toInt()}\n")
                writer.flush()
            }
            Thread.sleep(45L)
            writer.write("UP\n")
            writer.flush()
            true
        }.getOrElse {
            stopHelper()
            false
        }
    }

    fun stopHelper() {
        runCatching {
            helperWriter?.write("QUIT\n")
            helperWriter?.flush()
            helperWriter?.close()
        }
        helperWriter = null
        runCatching { helperProcess?.destroy() }
        helperProcess = null
    }

    private fun ensureRootHelper(
        suPath: String,
        helperAbsPath: String,
        screenW: Int,
        screenH: Int,
    ): BufferedWriter? {
        val current = helperProcess
        if (current != null && isProcessAlive(current) && helperWriter != null) {
            return helperWriter
        }
        stopHelper()
        val proc = ProcessBuilder(suPath, "-c", "$helperAbsPath $screenW $screenH")
            .redirectErrorStream(true)
            .start()
        val writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
        helperProcess = proc
        helperWriter = writer
        return writer
    }

    private fun isProcessAlive(process: Process): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.isAlive
        } else {
            try {
                process.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    fun buildPullPoints(plan: ShotGesturePlan, steps: Int = 10): List<Vec2> {
        val out = ArrayList<Vec2>(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            out.add(
                Vec2(
                    plan.pullStartX + (plan.pullEndX - plan.pullStartX) * t,
                    plan.pullStartY + (plan.pullEndY - plan.pullStartY) * t,
                ),
            )
        }
        return out
    }

    fun buildMovePoints(plan: BallInHandMovePlan, steps: Int = 10): List<Vec2> {
        val out = ArrayList<Vec2>(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            out.add(
                Vec2(
                    plan.startX + (plan.endX - plan.startX) * t,
                    plan.startY + (plan.endY - plan.startY) * t,
                ),
            )
        }
        return out
    }

    fun fallbackAccessibilityService(): CueSightAccessibilityService? = CueSightAccessibilityService.instance
}
