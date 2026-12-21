#pragma once

#include "cuesight_types.h"
#include <string>

namespace cuesight {

class DetectorEngine {
public:
    DetectorEngine() = default;
    ~DetectorEngine();

    bool configure(
        VisionBackend backend,
        const std::string& model_param_or_tflite_path,
        const std::string& model_bin_path,
        float conf_threshold,
        int32_t input_size
    );

    DetectionFrame detectRgba(
        const uint8_t* rgba,
        int32_t width,
        int32_t height,
        int32_t row_stride,
        const TableCornersNorm& corners,
        float felt_hue_center,
        bool preset_auto
    );

    VisionBackend activeBackend() const { return active_backend_; }
    bool isModelLoaded() const { return model_loaded_; }
    std::string statusText() const { return status_text_; }

private:
    DetectionFrame runColorMatcher(
        const uint8_t* rgba,
        int32_t width,
        int32_t height,
        int32_t row_stride,
        const TableCornersNorm& corners,
        float felt_hue_center,
        bool preset_auto
    );

    void releaseModels();

    VisionBackend requested_backend_ = VisionBackend::COLOR_MATCHER;
    VisionBackend active_backend_ = VisionBackend::COLOR_MATCHER;
    float conf_threshold_ = 0.38f;
    int32_t input_size_ = 640;
    bool model_loaded_ = false;
    std::string status_text_ = "Color matcher active (no model required)";

#ifdef CUESIGHT_WITH_NCNN
    void* ncnn_net_ = nullptr;
    bool ncnn_use_vulkan_ = false;
#endif
#ifdef CUESIGHT_WITH_LITERT
    void* tflite_model_ = nullptr;
    void* tflite_interpreter_ = nullptr;
    void* tflite_gpu_delegate_ = nullptr;
#endif
};

} // namespace cuesight
