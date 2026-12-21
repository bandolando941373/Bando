#include "feedback_controller.h"

#include <algorithm>
#include <cmath>

namespace cuesight {

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kRadToDeg = 180.0f / kPi;
} // namespace

float FeedbackController::normalizeAngle(float rad) {
    float a = std::fmod(rad, 2.0f * kPi);
    if (a > kPi) a -= 2.0f * kPi;
    if (a < -kPi) a += 2.0f * kPi;
    return a;
}

void FeedbackController::setGains(float kp, float ki, float kd) {
    state_.kp = std::clamp(kp, 0.15f, 1.45f);
    state_.ki = std::clamp(ki, 0.0f, 0.45f);
    state_.kd = std::clamp(kd, 0.0f, 0.65f);
}

void FeedbackController::reset() {
    state_.integral = 0.0f;
    state_.prev_error_rad = 0.0f;
    state_.last_output_rad = 0.0f;
    state_.pass_count = 0;
    state_.settled = false;
    state_.line_locked = false;
    has_prev_measured_ = false;
}

FeedbackStepResult FeedbackController::update(
    float measured_angle_rad,
    float target_angle_rad,
    float dt_sec,
    bool pocket_line_verified
) {
    FeedbackStepResult res;
    const float dt = std::clamp(dt_sec, 0.03f, 0.50f);
    const float error = normalizeAngle(target_angle_rad - measured_angle_rad);
    const float abs_err = std::fabs(error);
    res.error_deg = abs_err * kRadToDeg;

    // Self-calibrate orbit gain from actual camera/cue response vs previous commanded delta
    if (has_prev_measured_ && std::fabs(state_.last_output_rad) > 0.020f) {
        const float actual_moved = normalizeAngle(measured_angle_rad - prev_measured_rad_);
        if (std::fabs(actual_moved) > 0.005f && (actual_moved * state_.last_output_rad) > 0.0f) {
            const float sample_gain = std::clamp(
                std::fabs(state_.last_output_rad) / std::fabs(actual_moved),
                0.55f,
                1.60f
            );
            state_.orbit_gain = std::clamp(state_.orbit_gain * 0.45f + sample_gain * 0.55f, 0.55f, 1.60f);
        }
    }

    res.measured_gain = state_.orbit_gain;
    if (pocket_line_verified && abs_err <= 0.011f) {
        state_.settled = true;
        state_.line_locked = true;
        state_.last_output_rad = 0.0f;
        res.locked = true;
        res.command_delta_rad = 0.0f;
        res.radius_scale = 1.0f;
        prev_measured_rad_ = measured_angle_rad;
        has_prev_measured_ = true;
        return res;
    }

    // Leaky anti-windup integral only when close to lock to avoid coarse overshoot
    if (abs_err < 0.25f) {
        state_.integral = std::clamp(state_.integral * 0.85f + error * dt, -0.18f, 0.18f);
    } else {
        state_.integral = 0.0f;
    }

    const float derivative = (state_.pass_count > 0)
        ? normalizeAngle(error - state_.prev_error_rad) / dt
        : 0.0f;
    const float pid_raw = state_.kp * error + state_.ki * state_.integral + state_.kd * derivative * 0.15f;
    const float damped = pid_raw * state_.orbit_gain;

    // Wider lever arm during micro-corrections converts tiny angles into clean pixel steps
    const bool is_fine = abs_err <= 0.18f;
    res.radius_scale = is_fine ? 1.50f : 1.0f;
    res.command_delta_rad = std::clamp(damped, -0.95f, 0.95f);

    state_.prev_error_rad = error;
    state_.last_output_rad = res.command_delta_rad;
    state_.pass_count++;
    state_.settled = false;
    state_.line_locked = false;
    prev_measured_rad_ = measured_angle_rad;
    has_prev_measured_ = true;
    return res;
}

} // namespace cuesight
