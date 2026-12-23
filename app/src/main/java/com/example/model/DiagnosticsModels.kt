package com.example.model

import kotlin.math.roundToInt

/** Whether a pocket coordinate came from live image detection or table default geometry. */
enum class PocketSource {
    DETECTED,
    DEFAULT,
}

/** Simplified top-level operating mode shown on the redesigned Home screen. */
enum class OperatingMode(val label: String, val shortLabel: String) {
    AIM_ONLY("Aim Only", "AIM"),
    AUTO_SHOT("Auto Shot", "AUTO"),
    PRACTICE("Practice", "PRAC"),
}

/** One-tap gate presets shown at the top of Settings. */
enum class SettingsPreset(
    val label: String,
    val description: String,
    val respectTurnDetection: Boolean,
    val matchPreExistingLine: Boolean,
    val minAutoShootProbPercent: Int,
    val autoAlignBeforeShoot: Boolean,
    val rapidRunOutMode: Boolean,
) {
    RECOMMENDED(
        label = "Recommended",
        description = "Balanced gates that shoot reliably without getting stuck.",
        respectTurnDetection = false,
        matchPreExistingLine = false,
        minAutoShootProbPercent = 12,
        autoAlignBeforeShoot = true,
        rapidRunOutMode = true,
    ),
    AGGRESSIVE(
        label = "Aggressive",
        description = "Shoots faster and takes thinner shots.",
        respectTurnDetection = false,
        matchPreExistingLine = false,
        minAutoShootProbPercent = 8,
        autoAlignBeforeShoot = false,
        rapidRunOutMode = true,
    ),
    CAREFUL(
        label = "Careful",
        description = "Only fires higher-odds shots when your turn is clear.",
        respectTurnDetection = true,
        matchPreExistingLine = true,
        minAutoShootProbPercent = 40,
        autoAlignBeforeShoot = true,
        rapidRunOutMode = false,
    ),
}

/** Plain-English why-won't-it-shoot gate checklist surfaced on the overlay and Diagnostics screen. */
data class ShotGateChecklist(
    val turnOk: Boolean = true,
    val ballsStopped: Boolean = true,
    val tableLocked: Boolean = false,
    val cueFound: Boolean = false,
    val shotFound: Boolean = false,
    val probabilityOk: Boolean = false,
    val aimLineSeen: Boolean = false,
    val aimVerified: Boolean = false,
    val accessibilityOn: Boolean = false,
    val blockingReason: String = "Ready",
    val lastAbortReason: String? = null,
    val lastAbortAimErrorDeg: Float? = null,
    val cueUncertain: Boolean = false,
    val calibrationInvalid: Boolean = false,
    val aspectWarning: String? = null,
) {
    val allPassed: Boolean
        get() = turnOk &&
            ballsStopped &&
            tableLocked &&
            cueFound &&
            shotFound &&
            probabilityOk &&
            aimLineSeen &&
            aimVerified &&
            accessibilityOn

    fun toCompactSummary(): String = buildString {
        append(if (turnOk) "Turn:OK " else "Turn:NO ")
        append(if (ballsStopped) "Stop:OK " else "Stop:NO ")
        append(if (tableLocked) "Tbl:OK " else "Tbl:NO ")
        append(if (cueFound) "Cue:OK " else "Cue:NO ")
        append(if (shotFound) "Shot:OK " else "Shot:NO ")
        append(if (probabilityOk) "Odds:OK " else "Odds:NO ")
        append(if (aimLineSeen) "Line:OK " else "Line:NO ")
        append(if (aimVerified) "Aim:OK " else "Aim:NO ")
        append(if (accessibilityOn) "A11y:OK" else "A11y:NO")
    }

    /** Computes the single clearest plain-English blocking reason for the first failed gate. */
    fun computeBlockingReason(
        minProbPercent: Int = 12,
        lastAimErrorDeg: Float? = null,
    ): String = when {
        calibrationInvalid -> "Calibration invalid — recalibrate"
        !accessibilityOn -> "Not shooting: turn on Accessibility"
        !tableLocked -> "Not shooting: table not locked"
        !ballsStopped -> "Waiting: balls still moving"
        !turnOk -> "Not shooting: opponent turn detected"
        !cueFound -> "Not shooting: cue ball not found"
        !shotFound -> "Not shooting: no clean shot found"
        !probabilityOk -> "Not shooting: shot odds below $minProbPercent%"
        !aimLineSeen -> "Not shooting: game aim line not seen"
        !aimVerified -> {
            if (lastAimErrorDeg != null) {
                "Not shooting: aim off by ${"%.1f".format(lastAimErrorDeg)} degrees"
            } else {
                "Not shooting: aim not verified"
            }
        }
        else -> "Ready"
    }
}

/** Recorded abort/block event viewable and copyable in Diagnostics. */
data class AbortLogEntry(
    val timestampMs: Long,
    val reason: String,
    val gateSummary: String,
    val aimErrorDeg: Float? = null,
    val targetLabel: String? = null,
)

/** One sample captured during the practice-table Power Calibration flow. */
data class PowerCalibrationPoint(
    val requestedPowerPct: Int,
    val measuredTravelUnits: Float,
)

/**
 * Linear fitted curve converting desired table-unit cue travel distance into
 * a calibrated shot power percentage for a specific game profile.
 */
data class PowerCalibrationCurve(
    val slope: Float,      // power% per table unit of cue travel
    val intercept: Float,  // baseline power%
    val sampleCount: Int,
    val calibratedAtMs: Long = System.currentTimeMillis(),
) {
    /** Maps a solver power estimate [basePowerPct] via the measured calibration ratio. */
    fun adjustPowerPercent(basePowerPct: Int, estimatedTravelUnits: Float): Int {
        if (!slope.isFinite() || !intercept.isFinite() || sampleCount < 2) {
            return basePowerPct.coerceIn(18, 85)
        }
        val calibrated = intercept + slope * estimatedTravelUnits.coerceAtLeast(0.05f)
        // Blend 70% calibrated curve + 30% analytical baseline to avoid extreme outliers
        val blended = calibrated * 0.70f + basePowerPct * 0.30f
        return blended.roundToInt().coerceIn(18, 85)
    }

    fun encode(): String = "$slope,$intercept,$sampleCount,$calibratedAtMs"

    companion object {
        fun decode(raw: String?): PowerCalibrationCurve? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(',')
            if (parts.size < 3) return null
            val s = parts[0].toFloatOrNull() ?: return null
            val b = parts[1].toFloatOrNull() ?: return null
            val n = parts[2].toIntOrNull() ?: return null
            val ts = parts.getOrNull(3)?.toLongOrNull() ?: 0L
            if (!s.isFinite() || !b.isFinite() || s <= 1f || s > 220f || n < 2) return null
            return PowerCalibrationCurve(s, b, n, ts)
        }

        /** Ordinary least-squares fit of `requestedPowerPct = intercept + slope * measuredTravelUnits`. */
        fun fit(points: List<PowerCalibrationPoint>): PowerCalibrationCurve? {
            val valid = points.filter {
                it.requestedPowerPct in 10..100 &&
                    it.measuredTravelUnits.isFinite() &&
                    it.measuredTravelUnits > 0.02f
            }
            if (valid.size < 2) return null
            val n = valid.size.toDouble()
            var sx = 0.0
            var sy = 0.0
            var sxx = 0.0
            var sxy = 0.0
            for (p in valid) {
                val x = p.measuredTravelUnits.toDouble()
                val y = p.requestedPowerPct.toDouble()
                sx += x
                sy += y
                sxx += x * x
                sxy += x * y
            }
            val denom = n * sxx - sx * sx
            if (kotlin.math.abs(denom) < 1e-6) return null
            val slope = ((n * sxy - sx * sy) / denom).toFloat()
            val intercept = ((sy - slope * sx) / n).toFloat()
            if (!slope.isFinite() || !intercept.isFinite() || slope <= 1f || slope > 220f) return null
            return PowerCalibrationCurve(
                slope = slope,
                intercept = intercept.coerceIn(-25f, 45f),
                sampleCount = valid.size,
                calibratedAtMs = System.currentTimeMillis(),
            )
        }
    }
}
