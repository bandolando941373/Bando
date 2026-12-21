# CueSight Native C++17 Core

This directory contains the complete C++17 source layer for:
- **Detection (`detector_engine.cpp`)**: NCNN (CPU / Vulkan), LiteRT/TFLite (CPU / GPU), and an experimental no-model HSV colour matcher.
- **Control (`feedback_controller.cpp`)**: Closed-loop PID controller with anti-windup and adaptive orbit-gain calibration measuring the game's live camera/aim angle.
- **Rendering (`imgui_overlay_renderer.cpp`)**: Dear ImGui over EGL/GLES3 attached to Android's `TextureView` (4 corner marks, ghost-ball aim point, inner & outer FOV cones, monospace telemetry readouts).
- **Virtual Touch Helper (`touch_helper_uinput.cpp`)**: Standalone `/dev/uinput` helper spawned via Shizuku or root to inject one extra finger (slot 9) alongside real touchscreen touches.

## Building with Android NDK (local workstation)
The cloud build container does not ship Android NDK/CMake/Ninja or third-party native SDK tarballs, so `app/build.gradle.kts` leaves `externalNativeBuild` unhooked while the app runs the matching pure-Kotlin pipeline seamlessly. When building locally with NDK r26+ and CMake 3.22+:

1. Add `externalNativeBuild` in `app/build.gradle.kts` pointing to `src/main/cpp/CMakeLists.txt` for ABIs `arm64-v8a`, `armeabi-v7a`, and `x86_64`.
2. Pass optional flags via `cmake.arguments`:
   - `-DCUESIGHT_WITH_NCNN=ON -DNCNN_DIR=/path/to/ncnn`
   - `-DCUESIGHT_WITH_LITERT=ON -DLITERT_DIR=/path/to/litert`
   - `-DCUESIGHT_WITH_IMGUI=ON -DIMGUI_DIR=/path/to/imgui`
3. Deploy `cuesight_touch_helper` for root or Shizuku execution and import your `.param`/`.bin` (NCNN) or `.tflite` (LiteRT) pool ball model inside the app via the SAF model picker.
