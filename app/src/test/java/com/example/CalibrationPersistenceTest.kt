package com.example

import com.example.accessibility.ShotGesturePlanner
import com.example.data.CalibrationCodec
import com.example.model.AutoShootMode
import com.example.model.FeltPreset
import com.example.model.GameCalibration
import com.example.model.NormalizedRect
import com.example.model.SpinConfig
import com.example.model.TableCorners
import com.example.model.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationPersistenceTest {

    @Test
    fun `per-game calibration codec preserves 4 corners, cue pos, lock flag, and shoot settings across restarts`() {
        val cal1 = GameCalibration(
            packageName = "com.miniclip.eightballpool",
            corners = TableCorners(
                topLeft = Vec2(0.085f, 0.175f),
                topRight = Vec2(0.915f, 0.178f),
                bottomLeft = Vec2(0.082f, 0.845f),
                bottomRight = Vec2(0.918f, 0.842f),
            ),
            useManualTableBounds = true,
            hasSavedCalibration = true,
            isCalibrationLocked = true,
            cuePosition = Vec2(0.42f, 0.51f),
            useManualCueBall = true,
            aimAngleRad = -0.37f,
            useManualAim = false,
            feltPreset = FeltPreset.TOURNAMENT_BLUE,
            detectionSensitivity = 0.74f,
            extendedLines = true,
            cushionShots = true,
            comboShots = false,
            showDeflectionPath = true,
            matchPreExistingLine = true,
            spinConfig = SpinConfig(verticalSpin = 0.45f, sideEnglish = -0.25f),
            autoShootMode = AutoShootMode.CUE_PULLBACK,
            autoAlignBeforeShoot = true,
            autoShootPowerScale = 1.15f,
            autoFireWhenReady = true,
            respectTurnDetection = false,
            autoHandleBallInHand = false,
            useCustomPowerBar = true,
            powerBarXNorm = 0.09f,
            powerBarTopYNorm = 0.22f,
            powerBarBottomYNorm = 0.78f,
        )

        val cal2 = GameCalibration(
            packageName = "com.pool.livepro",
            corners = TableCorners.fromRect(NormalizedRect(0.10f, 0.20f, 0.90f, 0.80f)),
            useManualTableBounds = true,
            hasSavedCalibration = true,
            isCalibrationLocked = false,
            cuePosition = Vec2(1.10f, 0.48f),
            useManualCueBall = false,
            autoShootMode = AutoShootMode.POWER_BAR_RIGHT,
            autoShootPowerScale = 0.85f,
        )

        val encoded = CalibrationCodec.encodeProfiles(
            mapOf(
                cal1.packageName to cal1,
                cal2.packageName to cal2,
            ),
        )
        val decoded = CalibrationCodec.decodeProfiles(encoded)

        assertEquals(2, decoded.size)
        val restored1 = decoded[cal1.packageName]!!
        assertEquals(cal1.corners.topLeft.x, restored1.corners.topLeft.x, 0.0001f)
        assertEquals(cal1.corners.bottomRight.y, restored1.corners.bottomRight.y, 0.0001f)
        assertTrue(restored1.hasSavedCalibration)
        assertTrue(restored1.isCalibrationLocked)
        assertEquals(cal1.cuePosition.x, restored1.cuePosition.x, 0.0001f)
        assertEquals(FeltPreset.TOURNAMENT_BLUE, restored1.feltPreset)
        assertEquals(AutoShootMode.CUE_PULLBACK, restored1.autoShootMode)
        assertEquals(1.15f, restored1.autoShootPowerScale, 0.0001f)
        assertEquals(0.45f, restored1.spinConfig.verticalSpin, 0.0001f)
        assertTrue(restored1.autoFireWhenReady)
        assertFalse(restored1.respectTurnDetection)
        assertFalse(restored1.autoHandleBallInHand)
        assertFalse(restored1.comboShots)

        val restored2 = decoded[cal2.packageName]!!
        assertFalse(restored2.isCalibrationLocked)
        assertEquals(AutoShootMode.POWER_BAR_RIGHT, restored2.autoShootMode)
        assertEquals(0.85f, restored2.autoShootPowerScale, 0.0001f)
        assertFalse(restored2.respectTurnDetection)
        assertFalse(restored2.matchPreExistingLine)
        assertEquals(12, restored2.minAutoShootProbPercent)
        assertTrue(restored2.autoHandleBallInHand)
    }

    @Test
    fun `table corner delta exceeds 10px only when table shifts beyond threshold`() {
        val screenW = 2400
        val screenH = 1080
        val saved = TableCorners.fromRect(NormalizedRect(0.10f, 0.18f, 0.90f, 0.82f))

        // Shift by ~4px -> must NOT trigger >10px recalibration
        val smallShift = NormalizedRect(
            0.10f + 4f / screenW,
            0.18f + 3f / screenH,
            0.90f,
            0.82f,
        )
        val smallDelta = ShotGesturePlanner.computeMaxCornerDeltaPx(saved, smallShift, screenW, screenH)
        assertTrue("Expected delta <= 10px, was $smallDelta", smallDelta <= 10f)

        // Shift one corner by ~16px -> MUST trigger >10px recalibration
        val largeShift = NormalizedRect(
            0.10f + 16f / screenW,
            0.18f,
            0.90f,
            0.82f,
        )
        val largeDelta = ShotGesturePlanner.computeMaxCornerDeltaPx(saved, largeShift, screenW, screenH)
        assertTrue("Expected delta > 10px, was $largeDelta", largeDelta > 10f)
    }
}
