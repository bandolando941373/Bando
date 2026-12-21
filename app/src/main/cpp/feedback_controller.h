#pragma once

#include "cuesight_types.h"

namespace cuesight {

class FeedbackController {
public:
    void setGains(float kp, float ki, float kd);
    void reset();
    FeedbackStepResult update(
        float measured_angle_rad,
        float target_angle_rad,
        float dt_sec,
        bool pocket_line_verified
    );
    const FeedbackState& state() const { return state_; }

    static float normalizeAngle(float rad);

private:
    FeedbackState state_;
    float prev_measured_rad_ = 0.0f;
    bool has_prev_measured_ = false;
};

} // namespace cuesight
