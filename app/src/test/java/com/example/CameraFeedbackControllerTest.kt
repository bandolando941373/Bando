package com.example

import com.example.data.CalibrationCodec
import com.example.model.GameCalibration
import com.example.model.OverlayRenderMode
import com.example.model.TouchBackend
import com.example.model.VisionBackend
import com.example.physics.CameraFeedbackController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CameraFeedbackControllerTest {

    @Test
    fun convergesToTargetAngleAndLocksWhenLineVerified() {
        val controller = CameraFeedbackController(kp = 0.72f, ki = 0.06f, kd = 0.18f)
        var measured = 0.0f
        val target = 0.40f
        var locked = false

        for (stepIdx in 0 until 12) {
            val lineVerified = abs(target - measured) < 0.025f
            val step = controller.update(
                measuredAngleRad = measured,
                targetAngleRad = target,
                dtSec = 0.18f,
                pocketLineVerified = lineVerified,
            )
            if (step.isLocked) {
                locked = true
                break
            }
            // Simulate game camera moving at 85% of commanded arc
            measured += step.commandDeltaRad * 0.85f
        }

        assertTrue("PID controller should converge and lock onto target angle", locked)
        assertTrue("Error should be within ~0.65 deg", controller.lastErrorDeg < 0.75f)
    }

    @Test
    fun adaptsOrbitGainWhenGameRotatesSlowerThanCommanded() {
        val controller = CameraFeedbackController(kp = 0.72f, ki = 0.0f, kd = 0.0f)
        val first = controller.update(0.0f, 0.30f, 0.15f, pocketLineVerified = false)
        assertTrue(first.commandDeltaRad > 0f)
        // Simulate game moving only 70% of commanded delta
        val measuredAfter = first.commandDeltaRad * 0.70f
        controller.update(measuredAfter, 0.30f, 0.15f, pocketLineVerified = false)
        assertTrue(
            "Orbit gain should adapt upward (>1.0) when game rotates slower than command",
            controller.orbitGain > 1.02f,
        )
    }

    @Test
    fun refusesToLockIfPocketLineNotVerified() {
        val controller = CameraFeedbackController()
        val step = controller.update(0.250f, 0.252f, 0.12f, pocketLineVerified = false)
        assertFalse("Must never lock without Cue->Ghost->Pocket line verification", step.isLocked)
    }

    @Test
    fun calibrationCodecRoundTripsNewPipelineFields() {
        val original = GameCalibration(
            packageName = "com.example.pool",
            visionBackend = VisionBackend.NCNN_VULKAN,
            touchBackend = TouchBackend.SHIZUKU_VIRTUAL_FINGER,
            overlayRenderMode = OverlayRenderMode.CLASSIC_CANVAS,
            showDualFov = false,
            showReadouts = true,
            innerFovDeg = 8.5f,
            outerFovDeg = 28.0f,
            pidKp = 0.92f,
            pidKd = 0.24f,
            importedModelName = "yolov8n_pool.bin",
        )
        val encoded = CalibrationCodec.encodeProfiles(mapOf(original.packageName to original))
        val decoded = CalibrationCodec.decodeProfiles(encoded)[original.packageName]!!

        assertEquals(VisionBackend.NCNN_VULKAN, decoded.visionBackend)
        assertEquals(TouchBackend.SHIZUKU_VIRTUAL_FINGER, decoded.touchBackend)
        assertEquals(OverlayRenderMode.CLASSIC_CANVAS, decoded.overlayRenderMode)
        assertEquals(false, decoded.showDualFov)
        assertEquals(true, decoded.showReadouts)
        assertEquals(8.5f, decoded.innerFovDeg, 0.001f)
        assertEquals(28.0f, decoded.outerFovDeg, 0.001f)
        assertEquals(0.92f, decoded.pidKp, 0.001f)
        assertEquals(0.24f, decoded.pidKd, 0.001f)
        assertEquals("yolov8n_pool.bin", decoded.importedModelName)
    }
}
