#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <deque>

namespace cuesight {

struct ResponseEstimate {
    float gain = 1.0f;
    float delay_ms = 48.0f;
    float confidence = 0.0f;
    float sample_count = 0.0f;
    bool delay_believed = false;
    bool used_differential = false;
};

/**
 * C++17 counterpart of `ResponseEstimator.kt`:
 * Fits unknown game camera/cue gain and delay across 25 bins (0..192 ms, 8 ms step)
 * using exponentially faded running sums plus differential sums for player-turn immunity.
 */
class ResponseEstimator {
public:
    static constexpr int kBinStepMs = 8;
    static constexpr int kNumBins = 25;
    static constexpr double kMemoryTauSec = 1.0;

    explicit ResponseEstimator(float initial_gain = 1.0f, float initial_delay_ms = 48.0f)
        : learned_gain_(std::clamp(initial_gain, 0.08f, 10.0f)),
          learned_delay_ms_(std::clamp(initial_delay_ms, 0.0f, static_cast<float>((kNumBins - 1) * kBinStepMs))) {}

    void reset() {
        move_log_.clear();
        for (int i = 0; i < kNumBins; ++i) {
            sxf_[i] = 0.0;
            sff_[i] = 0.0;
            dsxf_[i] = 0.0;
            dsff_[i] = 0.0;
            prev_bin_finger_[i] = 0.0;
        }
        sss_ = 0.0;
        dsss_ = 0.0;
        prev_slide_ = 0.0;
        has_prev_ = false;
        sample_count_ = 0.0;
        last_update_ms_ = 0;
        confidence_ = 0.0f;
    }

    void recordFingerMove(int64_t time_ms, float delta) {
        if (!std::isfinite(delta) || std::fabs(delta) < 1e-4f) return;
        move_log_.push_back({time_ms, delta});
        const int64_t cutoff = time_ms - 1200;
        while (!move_log_.empty() && move_log_.front().time_ms < cutoff) {
            move_log_.pop_front();
        }
    }

    ResponseEstimate recordMeasuredSlide(int64_t start_ms, int64_t end_ms, float slide) {
        if (!std::isfinite(slide)) return last_;
        const double dt_sec = (last_update_ms_ > 0 && end_ms > last_update_ms_)
            ? std::clamp(static_cast<double>(end_ms - last_update_ms_), 8.0, 500.0) / 1000.0
            : 0.033;
        last_update_ms_ = end_ms;

        const double decay = std::exp(-dt_sec / kMemoryTauSec);
        for (int d = 0; d < kNumBins; ++d) {
            sxf_[d] *= decay;
            sff_[d] *= decay;
            dsxf_[d] *= decay;
            dsff_[d] *= decay;
        }
        sss_ = sss_ * decay + static_cast<double>(slide) * slide;
        const double d_slide = has_prev_ ? (slide - prev_slide_) : 0.0;
        if (has_prev_) dsss_ = dsss_ * decay + d_slide * d_slide;

        bool had_energy = false;
        for (int d = 0; d < kNumBins; ++d) {
            const int64_t delay_ms = d * kBinStepMs;
            const double f = sumFinger(start_ms - delay_ms, end_ms - delay_ms);
            sxf_[d] += slide * f;
            sff_[d] += f * f;
            if (std::fabs(f) > 1e-4) had_energy = true;
            if (has_prev_) {
                const double df = f - prev_bin_finger_[d];
                dsxf_[d] += d_slide * df;
                dsff_[d] += df * df;
            }
            prev_bin_finger_[d] = f;
        }
        prev_slide_ = slide;
        has_prev_ = true;
        sample_count_ = sample_count_ * decay + (had_energy ? 1.0 : 0.0);

        const ResponseEstimate direct = solve(sxf_, sff_, sss_, false);
        const ResponseEstimate diff = solve(dsxf_, dsff_, dsss_, true);
        const ResponseEstimate chosen = (diff.confidence > direct.confidence * 1.05f) ? diff : direct;
        if (chosen.confidence > 0.0f) {
            last_ = chosen;
            confidence_ = chosen.confidence;
            if (chosen.confidence >= 0.30f) {
                learned_gain_ = chosen.gain;
                learned_delay_ms_ = chosen.delay_ms;
            }
        }
        return last_;
    }

    float gain() const { return learned_gain_; }
    float delayMs() const { return learned_delay_ms_; }
    float confidence() const { return confidence_; }

private:
    struct MoveEvent { int64_t time_ms; float delta; };
    std::deque<MoveEvent> move_log_;
    double sxf_[kNumBins]{};
    double sff_[kNumBins]{};
    double dsxf_[kNumBins]{};
    double dsff_[kNumBins]{};
    double prev_bin_finger_[kNumBins]{};
    double sss_ = 0.0;
    double dsss_ = 0.0;
    double prev_slide_ = 0.0;
    bool has_prev_ = false;
    double sample_count_ = 0.0;
    int64_t last_update_ms_ = 0;
    float learned_gain_ = 1.0f;
    float learned_delay_ms_ = 48.0f;
    float confidence_ = 0.0f;
    ResponseEstimate last_{};

    double sumFinger(int64_t from_ms, int64_t to_ms) const {
        double total = 0.0;
        for (const auto& ev : move_log_) {
            if (ev.time_ms >= from_ms && ev.time_ms <= to_ms) total += ev.delta;
        }
        return total;
    }

    ResponseEstimate solve(const double* xf, const double* ff, double ss, bool used_diff) const {
        ResponseEstimate out{};
        out.used_differential = used_diff;
        if (sample_count_ < 1.5 || ss < 1e-7) return out;
        int best = -1;
        double best_miss = 1e30;
        double best_g = 0.0;
        double misses[kNumBins];
        for (int d = 0; d < kNumBins; ++d) {
            misses[d] = 1e30;
            if (ff[d] < 1e-7) continue;
            const double g = -xf[d] / ff[d];
            if (g <= 0.02 || g > 20.0) continue;
            const double miss = std::max(0.0, ss - (xf[d] * xf[d]) / ff[d]);
            misses[d] = miss;
            if (miss < best_miss) {
                best_miss = miss;
                best = d;
                best_g = g;
            }
        }
        if (best < 0) return out;
        double refined = static_cast<double>(best);
        if (best > 0 && best + 1 < kNumBins) {
            const double yl = misses[best - 1], yc = misses[best], yr = misses[best + 1];
            const double denom = yl - 2.0 * yc + yr;
            if (std::fabs(denom) > 1e-9) refined += std::clamp((yl - yr) / (2.0 * denom), -0.5, 0.5);
        }
        const double dof = std::max(1.0, sample_count_ - 1.0);
        const double res_var = std::max(1e-8, best_miss / dof);
        const double se_rel = std::sqrt(res_var / std::max(1e-8, ff[best])) / std::fabs(best_g);
        const bool left_ok = (best < 2) || (misses[best - 2] - best_miss >= 9.0 * res_var);
        const bool right_ok = (best + 2 >= kNumBins) || (misses[best + 2] - best_miss >= 9.0 * res_var);
        out.gain = std::clamp(static_cast<float>(best_g), 0.08f, 10.0f);
        out.delay_ms = std::clamp(static_cast<float>(refined * kBinStepMs), 0.0f, static_cast<float>((kNumBins - 1) * kBinStepMs));
        out.sample_count = static_cast<float>(sample_count_);
        out.delay_believed = sample_count_ >= 4.0 && left_ok && right_ok;
        out.confidence = std::clamp(
            static_cast<float>((1.0 / (1.0 + std::pow(se_rel / 0.20, 2.0))) * std::min(1.0, sample_count_ / 4.0)),
            0.0f, 1.0f);
        return out;
    }
};

}  // namespace cuesight
