#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace cuesight {

enum class VisionBackend : int32_t {
    NCNN_CPU = 0,
    NCNN_VULKAN = 1,
    LITERT_CPU = 2,
    LITERT_GPU = 3,
    COLOR_MATCHER = 4,
};

enum class BallKind : int32_t {
    CUE = 0,
    SOLID = 1,
    STRIPE = 2,
    EIGHT = 3,
};

struct Vec2 {
    float x = 0.0f;
    float y = 0.0f;
};

struct TableCornersNorm {
    Vec2 top_left{0.06f, 0.18f};
    Vec2 top_right{0.94f, 0.18f};
    Vec2 bottom_left{0.06f, 0.82f};
    Vec2 bottom_right{0.94f, 0.82f};
};

struct DetectedBall {
    int32_t id = 0;
    BallKind kind = BallKind::SOLID;
    float x_norm = 0.5f;
    float y_norm = 0.5f;
    float radius_norm = 0.018f;
    float confidence = 0.0f;
};

struct DetectionFrame {
    std::vector<DetectedBall> balls;
    bool table_locked = false;
    bool has_aim_line = false;
    float aim_angle_rad = 0.0f;
    float inference_ms = 0.0f;
    VisionBackend active_backend = VisionBackend::COLOR_MATCHER;
    std::string note;
};

struct FeedbackState {
    float kp = 0.72f;
    float ki = 0.06f;
    float kd = 0.18f;
    float integral = 0.0f;
    float prev_error_rad = 0.0f;
    float orbit_gain = 1.0f;
    float last_output_rad = 0.0f;
    int32_t pass_count = 0;
    bool settled = false;
    bool line_locked = false;
};

struct FeedbackStepResult {
    float command_delta_rad = 0.0f;
    float radius_scale = 1.0f;
    float error_deg = 0.0f;
    float measured_gain = 1.0f;
    bool locked = false;
    bool abort_out_of_bounds = false;
};

struct ImGuiOverlaySnapshot {
    TableCornersNorm corners;
    bool calibration_locked = false;
    bool drift_alert = false;
    bool has_cue = false;
    Vec2 cue_norm{0.5f, 0.5f};
    bool has_aim_point = false;
    Vec2 ghost_norm{0.6f, 0.5f};
    Vec2 target_norm{0.65f, 0.5f};
    Vec2 pocket_norm{0.94f, 0.18f};
    float aim_angle_rad = 0.0f;
    float inner_fov_deg = 6.0f;
    float outer_fov_deg = 22.0f;
    bool show_dual_fov = true;
    bool show_readouts = true;
    float fps = 0.0f;
    float vision_ms = 0.0f;
    float error_deg = 0.0f;
    float orbit_gain = 1.0f;
    int32_t power_pct = 0;
    float cut_deg = 0.0f;
    char backend_label[32] = "COLOR_MATCHER";
    char touch_label[32] = "ACCESSIBILITY";
    char turn_label[32] = "AUTO";
};

} // namespace cuesight
