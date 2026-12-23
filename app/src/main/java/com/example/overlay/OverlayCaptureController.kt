package com.example.overlay

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import java.nio.ByteBuffer

/**
 * Owns the MediaProjection screen-capture lifecycle, ImageReader buffer handling,
 * capture HandlerThread, and thermal frame-interval pacing.
 */
class OverlayCaptureController {

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reusableBitmap: Bitmap? = null

    val handler: Handler? get() = captureHandler

    fun ensureThread(name: String = "CueSightCapture"): Handler {
        val existing = captureHandler
        val thread = captureThread
        if (existing != null && thread != null && thread.isAlive) return existing
        val newThread = HandlerThread(name).apply { start() }
        val newHandler = Handler(newThread.looper)
        captureThread = newThread
        captureHandler = newHandler
        return newHandler
    }

    fun startVirtualDisplay(
        mediaProjection: MediaProjection,
        width: Int,
        height: Int,
        densityDpi: Int,
        onImageAvailable: (ImageReader) -> Unit,
    ): ImageReader {
        stopCapture()
        val h = ensureThread()
        val safeW = width.coerceAtLeast(16)
        val safeH = height.coerceAtLeast(16)
        val reader = ImageReader.newInstance(safeW, safeH, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, h)
        val vd = mediaProjection.createVirtualDisplay(
            "CueSightCapture",
            safeW,
            safeH,
            densityDpi.coerceAtLeast(120),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            h,
        )
        imageReader = reader
        virtualDisplay = vd
        return reader
    }

    /** Computes minimum ms spacing between vision analyses based on device thermal status. */
    fun recommendedIntervalMs(powerManager: PowerManager?, baseIntervalMs: Long): Pair<Long, String> {
        if (powerManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return baseIntervalMs to "OK"
        }
        val status = runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        return when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> maxOf(baseIntervalMs, 180L) to "HOT"
            status >= PowerManager.THERMAL_STATUS_MODERATE -> maxOf(baseIntervalMs, 120L) to "WARM"
            else -> baseIntervalMs to "OK"
        }
    }

    /** Safely copies an RGBA_8888 ImageReader plane into an ARGB_8888 Bitmap respecting rowStride padding. */
    fun copyPlaneToBitmap(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
    ): Bitmap? {
        if (width <= 0 || height <= 0 || pixelStride <= 0) return null
        val rowPadding = rowStride - pixelStride * width
        val paddedW = (width + rowPadding / pixelStride).coerceAtLeast(width)
        val src = reusableBitmap?.takeIf { it.width == paddedW && it.height == height && !it.isRecycled }
            ?: Bitmap.createBitmap(paddedW, height, Bitmap.Config.ARGB_8888).also {
                reusableBitmap?.recycle()
                reusableBitmap = it
            }
        buffer.rewind()
        runCatching { src.copyPixelsFromBuffer(buffer) }.onFailure { return null }
        return if (paddedW == width) {
            src.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createBitmap(src, 0, 0, width, height)
        }
    }

    fun stopCapture() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { imageReader?.close() }
        imageReader = null
    }

    fun release() {
        stopCapture()
        reusableBitmap?.recycle()
        reusableBitmap = null
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
    }
}
