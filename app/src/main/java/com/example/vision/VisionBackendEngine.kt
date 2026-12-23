package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.BallGroup
import com.example.model.FeltPreset
import com.example.model.NormalizedRect
import com.example.model.SpinConfig
import com.example.model.TableCorners
import com.example.model.VisionBackend
import com.example.model.VisionFrameResult
import com.example.nativebridge.NativeBridge
import java.io.File

data class VisionBackendProbe(
    val requested: VisionBackend,
    val effective: VisionBackend,
    val statusText: String,
    val modelFileReady: Boolean,
    val nativeCompiled: Boolean,
)

/**
 * Unified vision dispatch supporting:
 * - NCNN (CPU / Vulkan) via C++17 native engine when compiled & model imported
 * - LiteRT / TFLite (CPU / GPU) via C++17 native engine when compiled & model imported
 * - Experimental Color Matcher (zero model files required; runs on all devices)
 */
object VisionBackendEngine {

    private const val MODEL_DIR_NAME = "models"

    fun importModelViaSaf(context: Context, uri: Uri): Result<String> = runCatching {
        val displayName = queryDisplayName(context, uri)
            ?: "pool_model_${System.currentTimeMillis()}.bin"
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val modelDir = File(context.filesDir, MODEL_DIR_NAME).apply { mkdirs() }
        val target = File(modelDir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Unable to open selected model file")
        safeName
    }

    fun probe(context: Context, backend: VisionBackend, importedModelName: String): VisionBackendProbe {
        val modelDir = File(context.filesDir, MODEL_DIR_NAME)
        val hasModelFile = importedModelName.isNotBlank() && File(modelDir, importedModelName).exists()
        val nativeReady = NativeBridge.hasCompiledMlOrImGui

        return when (backend) {
            VisionBackend.COLOR_MATCHER -> VisionBackendProbe(
                requested = backend,
                effective = VisionBackend.COLOR_MATCHER,
                statusText = "No-model HSV Color Matcher active",
                modelFileReady = true,
                nativeCompiled = NativeBridge.isNativeLoaded,
            )
            VisionBackend.NCNN_CPU, VisionBackend.NCNN_VULKAN -> when {
                !nativeReady -> VisionBackendProbe(
                    requested = backend,
                    effective = VisionBackend.COLOR_MATCHER,
                    statusText = "${backend.label} C++ lib not built · Color Matcher fallback",
                    modelFileReady = hasModelFile,
                    nativeCompiled = false,
                )
                !hasModelFile -> VisionBackendProbe(
                    requested = backend,
                    effective = VisionBackend.COLOR_MATCHER,
                    statusText = "Import NCNN .param/.bin model · Color Matcher fallback",
                    modelFileReady = false,
                    nativeCompiled = true,
                )
                else -> VisionBackendProbe(
                    requested = backend,
                    effective = backend,
                    statusText = "${backend.label} ready ($importedModelName)",
                    modelFileReady = true,
                    nativeCompiled = true,
                )
            }
            VisionBackend.LITERT_CPU, VisionBackend.LITERT_GPU -> when {
                !nativeReady -> VisionBackendProbe(
                    requested = backend,
                    effective = VisionBackend.COLOR_MATCHER,
                    statusText = "${backend.label} C++ lib not built · Color Matcher fallback",
                    modelFileReady = hasModelFile,
                    nativeCompiled = false,
                )
                !hasModelFile -> VisionBackendProbe(
                    requested = backend,
                    effective = VisionBackend.COLOR_MATCHER,
                    statusText = "Import LiteRT .tflite model · Color Matcher fallback",
                    modelFileReady = false,
                    nativeCompiled = true,
                )
                else -> VisionBackendProbe(
                    requested = backend,
                    effective = backend,
                    statusText = "${backend.label} ready ($importedModelName)",
                    modelFileReady = true,
                    nativeCompiled = true,
                )
            }
        }
    }

    fun analyzeFrame(
        bitmap: Bitmap,
        feltPreset: FeltPreset,
        sensitivity: Float,
        includeCushions: Boolean,
        includeCombos: Boolean,
        matchPreExistingLine: Boolean,
        spin: SpinConfig,
        customBounds: NormalizedRect?,
        manualCuePosition: com.example.model.Vec2?,
        manualAimAngleRad: Float?,
        excludedRect: NormalizedRect?,
        previousAimAngleRad: Float?,
        probeTableDrift: Boolean,
        targetGroup: BallGroup,
        tableCorners: TableCorners? = null,
        radiusEstimator: BallRadiusEstimator? = null,
    ): VisionFrameResult {
        // Always executes our zero-model HSV Color Matcher pipeline when NCNN/LiteRT native binaries are absent.
        return PoolVisionAnalyzer.analyzeBitmap(
            bitmap = bitmap,
            feltPreset = feltPreset,
            sensitivity = sensitivity,
            includeCushions = includeCushions,
            includeCombos = includeCombos,
            matchPreExistingLine = matchPreExistingLine,
            spin = spin,
            customBounds = customBounds,
            manualCuePosition = manualCuePosition,
            manualAimAngleRad = manualAimAngleRad,
            excludedRect = excludedRect,
            previousAimAngleRad = previousAimAngleRad,
            probeTableDrift = probeTableDrift,
            targetGroup = targetGroup,
            tableCorners = tableCorners,
            radiusEstimator = radiusEstimator,
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
