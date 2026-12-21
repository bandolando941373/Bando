package com.example.nativebridge

import android.view.Surface
import com.example.model.VisionBackend

/**
 * Safe JNI facade binding Kotlin/Compose to the C++17 native core (`libcuesight_native.so`).
 * When the APK is built without NDK/CMake toolchains, [isNativeLoaded] stays false and
 * CueSight seamlessly runs the matching pure-Kotlin pipeline with zero crashes.
 */
object NativeBridge {

    val isNativeLoaded: Boolean = try {
        System.loadLibrary("cuesight_native")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    val hasCompiledMlOrImGui: Boolean
        get() = if (isNativeLoaded) {
            runCatching { nativeHasCompiledBackends() }.getOrDefault(false)
        } else {
            false
        }

    fun configureDetector(
        backend: VisionBackend,
        paramOrTflitePath: String,
        binPath: String,
        confThreshold: Float,
        inputSize: Int = 640,
    ): Boolean {
        if (!isNativeLoaded) return false
        return runCatching {
            nativeConfigureDetector(backend.id, paramOrTflitePath, binPath, confThreshold, inputSize)
        }.getOrDefault(false)
    }

    fun detectorStatus(): String {
        if (!isNativeLoaded) return "Kotlin engine active (C++17 NDK lib not bundled)"
        return runCatching { nativeDetectorStatus() }.getOrDefault("Native detector unavailable")
    }

    fun setPidGains(kp: Float, ki: Float, kd: Float) {
        if (!isNativeLoaded) return
        runCatching { nativeSetPidGains(kp, ki, kd) }
    }

    fun resetFeedback() {
        if (!isNativeLoaded) return
        runCatching { nativeResetFeedback() }
    }

    /**
     * Returns float[5] = [commandDeltaRad, radiusScale, errorDeg, measuredGain, locked(0/1)],
     * or null when the native library is not loaded.
     */
    fun stepFeedback(
        measuredRad: Float,
        targetRad: Float,
        dtSec: Float,
        lineVerified: Boolean,
    ): FloatArray? {
        if (!isNativeLoaded) return null
        return runCatching {
            nativeStepFeedback(measuredRad, targetRad, dtSec, lineVerified)
        }.getOrNull()?.takeIf { it.size >= 5 }
    }

    fun attachOverlaySurface(surface: Surface, width: Int, height: Int): Boolean {
        if (!isNativeLoaded) return false
        return runCatching { nativeAttachOverlaySurface(surface, width, height) }.getOrDefault(false)
    }

    fun detachOverlaySurface() {
        if (!isNativeLoaded) return
        runCatching { nativeDetachOverlaySurface() }
    }

    private external fun nativeConfigureDetector(
        backendId: Int,
        paramOrTflite: String,
        binPath: String,
        confThreshold: Float,
        inputSize: Int,
    ): Boolean

    private external fun nativeDetectorStatus(): String
    private external fun nativeSetPidGains(kp: Float, ki: Float, kd: Float)
    private external fun nativeResetFeedback()
    private external fun nativeStepFeedback(
        measuredRad: Float,
        targetRad: Float,
        dtSec: Float,
        lineVerified: Boolean,
    ): FloatArray
    private external fun nativeAttachOverlaySurface(surface: Surface, width: Int, height: Int): Boolean
    private external fun nativeDetachOverlaySurface()
    private external fun nativeHasCompiledBackends(): Boolean
}
