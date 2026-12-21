package com.example.vision

import com.example.model.NormalizedRect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class MotionEstimate(
    val dxPx: Float,
    val dyPx: Float,
    val quality: Float,
    val blindnessFraction: Float,
    val timestampMs: Long,
)

/**
 * 64x64 grayscale phase-correlation estimator using a separable 2D radix-2 FFT.
 *
 * Masks out:
 *  - Static HUD/interface pixels (counted across frames whenever the scene clearly moves)
 *  - Overlay/pill regions and detected object/ball boxes
 * Returns shift `(dx, dy)` in normalized 64x64 units plus quality `[0..1]` and recent
 * blindness fraction (share of the last second where the frame couldn't be read reliably).
 */
class GlobalMotionEstimator {

    private var prevGray: FloatArray? = null
    private var prevMask: FloatArray? = null
    private val staticHits = IntArray(PIXELS)
    private val windowWeights = FloatArray(PIXELS)
    private val recentQuality = ArrayDeque<Pair<Long, Boolean>>(48)

    // Reusable FFT scratch buffers (zero per-frame heap churn)
    private val aRe = DoubleArray(PIXELS)
    private val aIm = DoubleArray(PIXELS)
    private val bRe = DoubleArray(PIXELS)
    private val bIm = DoubleArray(PIXELS)
    private val rowRe = DoubleArray(GRID)
    private val rowIm = DoubleArray(GRID)

    init {
        // Raised-cosine Hann taper to fade frame borders before FFT
        for (y in 0 until GRID) {
            val wy = 0.5 * (1.0 - cos(2.0 * PI * y / (GRID - 1)))
            for (x in 0 until GRID) {
                val wx = 0.5 * (1.0 - cos(2.0 * PI * x / (GRID - 1)))
                windowWeights[y * GRID + x] = (wx * wy).toFloat()
            }
        }
    }

    fun reset() {
        prevGray = null
        prevMask = null
        staticHits.fill(0)
        recentQuality.clear()
    }

    /**
     * Evaluates phase correlation between the previous frame and [gray64] (length = 4096, values 0..255).
     * [excludedNormRects] lists boxes (HUD, AimBuddy marks, detected balls) in [0..1] image coords.
     */
    fun estimate(
        gray64: FloatArray,
        excludedNormRects: List<NormalizedRect> = emptyList(),
        timestampMs: Long = System.currentTimeMillis(),
    ): MotionEstimate {
        require(gray64.size == PIXELS) { "Expected $PIXELS pixels for 64x64 grid" }

        val mask = buildMask(excludedNormRects)
        val prev = prevGray
        val pMask = prevMask

        if (prev == null || pMask == null) {
            prevGray = gray64.copyOf()
            prevMask = mask
            return MotionEstimate(0f, 0f, 0f, 0f, timestampMs)
        }

        // Compute image variance (bare/flat sky has no edges -> quality 0)
        var mean = 0.0
        var validCount = 0
        for (i in 0 until PIXELS) {
            val m = mask[i] * pMask[i]
            if (m > 0.5f) {
                mean += gray64[i]
                validCount++
            }
        }
        if (validCount < PIXELS / 6) {
            prevGray = gray64.copyOf()
            prevMask = mask
            val blind = recordBlindness(timestampMs, valid = false)
            return MotionEstimate(0f, 0f, 0f, blind, timestampMs)
        }
        mean /= validCount

        var variance = 0.0
        for (i in 0 until PIXELS) {
            val m = mask[i] * pMask[i]
            if (m > 0.5f) {
                val d = gray64[i] - mean
                variance += d * d
            }
        }
        variance /= validCount
        if (variance < 16.0) {
            prevGray = gray64.copyOf()
            prevMask = mask
            val blind = recordBlindness(timestampMs, valid = false)
            return MotionEstimate(0f, 0f, 0f, blind, timestampMs)
        }

        // Fill windowed FFT inputs using per-frame means to suppress DC leakage
        var meanPrev = 0.0
        for (i in 0 until PIXELS) {
            if (mask[i] * pMask[i] > 0.5f) meanPrev += prev[i]
        }
        meanPrev /= validCount
        for (i in 0 until PIXELS) {
            val w = (windowWeights[i] * mask[i] * pMask[i]).toDouble()
            aRe[i] = (prev[i] - meanPrev) * w
            aIm[i] = 0.0
            bRe[i] = (gray64[i] - mean) * w
            bIm[i] = 0.0
        }

        fft2d(aRe, aIm, inverse = false)
        fft2d(bRe, bIm, inverse = false)

        // Regularized cross-power spectrum: R = (B * conj(A)) / (|B * conj(A)| + floor)
        // Prevents low-energy window/mask-edge leakage bins from overpowering texture motion.
        var maxMag = 0.0
        for (i in 0 until PIXELS) {
            val re = bRe[i] * aRe[i] + bIm[i] * aIm[i]
            val im = bIm[i] * aRe[i] - bRe[i] * aIm[i]
            bRe[i] = re
            bIm[i] = im
            val mag = hypot(re, im)
            if (mag > maxMag) maxMag = mag
        }
        val floorMag = (maxMag * 0.02).coerceAtLeast(1e-6)
        for (i in 0 until PIXELS) {
            val re = bRe[i]
            val im = bIm[i]
            val mag = hypot(re, im)
            if (mag > 1e-8) {
                val denom = mag + floorMag
                aRe[i] = re / denom
                aIm[i] = im / denom
            } else {
                aRe[i] = 0.0
                aIm[i] = 0.0
            }
        }

        fft2d(aRe, aIm, inverse = true)

        // Find peak shift & compute peak-to-noise quality
        var peakVal = -1.0
        var peakX = 0
        var peakY = 0
        var energySum = 0.0
        for (y in 0 until GRID) {
            for (x in 0 until GRID) {
                val v = aRe[y * GRID + x]
                energySum += v * v
                if (v > peakVal) {
                    peakVal = v
                    peakX = x
                    peakY = y
                }
            }
        }

        val rms = sqrt(energySum / PIXELS).coerceAtLeast(1e-6)
        val snr = peakVal / rms
        val quality = ((snr - 3.0) / 10.0).toFloat().coerceIn(0f, 1f)

        // Sub-pixel parabolic peak polish around (peakX, peakY)
        val sx = peakX + parabolicOffset(
            aRe[peakY * GRID + ((peakX - 1 + GRID) and (GRID - 1))],
            aRe[peakY * GRID + peakX],
            aRe[peakY * GRID + ((peakX + 1) and (GRID - 1))],
        )
        val sy = peakY + parabolicOffset(
            aRe[((peakY - 1 + GRID) and (GRID - 1)) * GRID + peakX],
            aRe[peakY * GRID + peakX],
            aRe[((peakY + 1) and (GRID - 1)) * GRID + peakX],
        )

        val dx = if (sx > GRID / 2) sx - GRID else sx
        val dy = if (sy > GRID / 2) sy - GRID else sy

        // Update static HUD pixel mask whenever scene clearly moved
        if (quality > 0.35f && hypot(dx, dy) > 1.2) {
            for (i in 0 until PIXELS) {
                if (abs(gray64[i] - prev[i]) < 2.5f) {
                    staticHits[i] = (staticHits[i] + 1).coerceAtMost(20)
                } else {
                    staticHits[i] = (staticHits[i] - 1).coerceAtLeast(0)
                }
            }
        }

        prevGray = gray64.copyOf()
        prevMask = mask
        val blind = recordBlindness(timestampMs, valid = quality >= 0.25f)
        return MotionEstimate(
            dxPx = dx.toFloat(),
            dyPx = dy.toFloat(),
            quality = quality,
            blindnessFraction = blind,
            timestampMs = timestampMs,
        )
    }

    private fun buildMask(excluded: List<NormalizedRect>): FloatArray {
        val mask = FloatArray(PIXELS) { i -> if (staticHits[i] >= STATIC_HIT_THRESHOLD) 0f else 1f }
        for (rect in excluded) {
            val x0 = (rect.left * GRID).toInt().coerceIn(0, GRID - 1)
            val y0 = (rect.top * GRID).toInt().coerceIn(0, GRID - 1)
            val x1 = (rect.right * GRID).toInt().coerceIn(0, GRID - 1)
            val y1 = (rect.bottom * GRID).toInt().coerceIn(0, GRID - 1)
            for (y in y0..y1) {
                val base = y * GRID
                for (x in x0..x1) {
                    mask[base + x] = 0f
                }
            }
        }
        return mask
    }

    private fun recordBlindness(nowMs: Long, valid: Boolean): Float {
        recentQuality.addLast(nowMs to valid)
        val cutoff = nowMs - 1000L
        while (recentQuality.isNotEmpty() && recentQuality.first().first < cutoff) {
            recentQuality.removeFirst()
        }
        if (recentQuality.isEmpty()) return 0f
        var bad = 0
        for ((_, ok) in recentQuality) {
            if (!ok) bad++
        }
        return bad.toFloat() / recentQuality.size.toFloat()
    }

    private fun parabolicOffset(left: Double, center: Double, right: Double): Double {
        val denom = left - 2.0 * center + right
        return if (abs(denom) > 1e-9) ((left - right) / (2.0 * denom)).coerceIn(-0.5, 0.5) else 0.0
    }

    private fun fft2d(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        // Rows
        for (y in 0 until GRID) {
            val base = y * GRID
            for (x in 0 until GRID) {
                rowRe[x] = re[base + x]
                rowIm[x] = im[base + x]
            }
            fft1d(rowRe, rowIm, inverse)
            for (x in 0 until GRID) {
                re[base + x] = rowRe[x]
                im[base + x] = rowIm[x]
            }
        }
        // Columns
        for (x in 0 until GRID) {
            for (y in 0 until GRID) {
                rowRe[y] = re[y * GRID + x]
                rowIm[y] = im[y * GRID + x]
            }
            fft1d(rowRe, rowIm, inverse)
            for (y in 0 until GRID) {
                re[y * GRID + x] = rowRe[y]
                im[y * GRID + x] = rowIm[y]
            }
        }
    }

    private fun fft1d(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = GRID
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        val sign = if (inverse) 1.0 else -1.0
        while (len <= n) {
            val half = len shr 1
            val ang = sign * 2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0 / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    companion object {
        const val GRID = 64
        const val PIXELS = GRID * GRID
        private const val STATIC_HIT_THRESHOLD = 5

        /**
         * Fast ARGB pixel downsample into a 64x64 luma float array [0..255].
         */
        fun downsampleArgbToGray64(
            pixels: IntArray,
            width: Int,
            height: Int,
        ): FloatArray {
            val out = FloatArray(PIXELS)
            if (width <= 0 || height <= 0 || pixels.size < width * height) return out
            for (gy in 0 until GRID) {
                val sy = ((gy + 0.5f) * height / GRID).toInt().coerceIn(0, height - 1)
                val srcRow = sy * width
                val dstRow = gy * GRID
                for (gx in 0 until GRID) {
                    val sx = ((gx + 0.5f) * width / GRID).toInt().coerceIn(0, width - 1)
                    val c = pixels[srcRow + sx]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    out[dstRow + gx] = 0.299f * r + 0.587f * g + 0.114f * b
                }
            }
            return out
        }
    }
}
