#include <jni.h>
#include <android/native_window_jni.h>
#include <mutex>
#include <string>

#include "detector_engine.h"
#include "feedback_controller.h"
#include "imgui_overlay_renderer.h"

namespace {
std::mutex g_mutex;
cuesight::DetectorEngine g_detector;
cuesight::FeedbackController g_controller;
cuesight::ImGuiOverlayRenderer g_renderer;
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeBridge_nativeConfigureDetector(
    JNIEnv* env,
    jobject /*thiz*/,
    jint backend_id,
    jstring param_or_tflite,
    jstring bin_path,
    jfloat conf_threshold,
    jint input_size
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const char* p_str = param_or_tflite ? env->GetStringUTFChars(param_or_tflite, nullptr) : "";
    const char* b_str = bin_path ? env->GetStringUTFChars(bin_path, nullptr) : "";
    const bool ok = g_detector.configure(
        static_cast<cuesight::VisionBackend>(backend_id),
        p_str ? p_str : "",
        b_str ? b_str : "",
        conf_threshold,
        input_size
    );
    if (param_or_tflite && p_str) env->ReleaseStringUTFChars(param_or_tflite, p_str);
    if (bin_path && b_str) env->ReleaseStringUTFChars(bin_path, b_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_NativeBridge_nativeDetectorStatus(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_detector.statusText().c_str());
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeSetPidGains(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jfloat kp,
    jfloat ki,
    jfloat kd
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_controller.setGains(kp, ki, kd);
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeResetFeedback(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_controller.reset();
}

JNIEXPORT jfloatArray JNICALL
Java_com_example_nativebridge_NativeBridge_nativeStepFeedback(
    JNIEnv* env,
    jobject /*thiz*/,
    jfloat measured_rad,
    jfloat target_rad,
    jfloat dt_sec,
    jboolean line_verified
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const auto res = g_controller.update(measured_rad, target_rad, dt_sec, line_verified == JNI_TRUE);
    jfloat buf[5] = {
        res.command_delta_rad,
        res.radius_scale,
        res.error_deg,
        res.measured_gain,
        res.locked ? 1.0f : 0.0f
    };
    jfloatArray out = env->NewFloatArray(5);
    env->SetFloatArrayRegion(out, 0, 5, buf);
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeBridge_nativeAttachOverlaySurface(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject surface,
    jint width,
    jint height
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (surface == nullptr) return JNI_FALSE;
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    const bool ok = g_renderer.attachSurface(window, width, height);
    if (window != nullptr) ANativeWindow_release(window);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_NativeBridge_nativeDetachOverlaySurface(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_renderer.detachSurface();
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_NativeBridge_nativeHasCompiledBackends(JNIEnv* /*env*/, jobject /*thiz*/) {
#if defined(CUESIGHT_WITH_NCNN) || defined(CUESIGHT_WITH_LITERT) || defined(CUESIGHT_WITH_IMGUI)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

} // extern "C"
