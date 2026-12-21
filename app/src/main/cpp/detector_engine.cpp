#include "detector_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>

#ifdef CUESIGHT_WITH_NCNN
#include <net.h>
#endif

#ifdef CUESIGHT_WITH_LITERT
#include <tensorflow/lite/c/c_api.h>
#endif

namespace cuesight {

namespace {

inline void rgbToHsv(uint8_t r8, uint8_t g8, uint8_t b8, float& h, float& s, float& v) {
    const float r = r8 / 255.0f;
    const float g = g8 / 255.0f;
    const float b = b8 / 255.0f;
    const float maxc = std::max({r, g, b});
    const float minc = std::min({r, g, b});
    const float delta = maxc - minc;
    v = maxc;
    s = maxc > 1e-5f ? (delta / maxc) : 0.0f;
    if (delta < 1e-5f) {
        h = 0.0f;
        return;
    }
    if (maxc == r) {
        h = 60.0f * std::fmod(((g - b) / delta), 6.0f);
    } else if (maxc == g) {
        h = 60.0f * (((b - r) / delta) + 2.0f);
    } else {
        h = 60.0f * (((r - g) / delta) + 4.0f);
    }
    if (h < 0.0f) h += 360.0f;
}

inline float hueDistance(float a, float b) {
    const float d = std::fabs(a - b);
    return std::min(d, 360.0f - d);
}

inline void nmsSortBalls(std::vector<DetectedBall>& balls, float min_dist_norm) {
    std::sort(balls.begin(), balls.end(), [](const DetectedBall& a, const DetectedBall& b) {
        return a.confidence > b.confidence;
    });
    std::vector<DetectedBall> kept;
    kept.reserve(balls.size());
    const float min_d2 = min_dist_norm * min_dist_norm;
    for (const auto& cand : balls) {
        bool overlaps = false;
        for (const auto& k : kept) {
            const float dx = cand.x_norm - k.x_norm;
            const float dy = cand.y_norm - k.y_norm;
            if (dx * dx + dy * dy < min_d2) {
                overlaps = true;
                break;
            }
        }
        if (!overlaps) kept.push_back(cand);
        if (kept.size() >= 16) break;
    }
    balls.swap(kept);
}

} // namespace

DetectorEngine::~DetectorEngine() {
    releaseModels();
}

void DetectorEngine::releaseModels() {
#ifdef CUESIGHT_WITH_NCNN
    if (ncnn_net_ != nullptr) {
        delete static_cast<ncnn::Net*>(ncnn_net_);
        ncnn_net_ = nullptr;
    }
    ncnn_use_vulkan_ = false;
#endif
#ifdef CUESIGHT_WITH_LITERT
    if (tflite_interpreter_ != nullptr) {
        TfLiteInterpreterDelete(static_cast<TfLiteInterpreter*>(tflite_interpreter_));
        tflite_interpreter_ = nullptr;
    }
    if (tflite_model_ != nullptr) {
        TfLiteModelDelete(static_cast<TfLiteModel*>(tflite_model_));
        tflite_model_ = nullptr;
    }
    tflite_gpu_delegate_ = nullptr;
#endif
    model_loaded_ = false;
}

bool DetectorEngine::configure(
    VisionBackend backend,
    const std::string& model_param_or_tflite_path,
    const std::string& model_bin_path,
    float conf_threshold,
    int32_t input_size
) {
    releaseModels();
    requested_backend_ = backend;
    conf_threshold_ = std::clamp(conf_threshold, 0.15f, 0.90f);
    input_size_ = std::clamp(input_size, 320, 1280);

    if (backend == VisionBackend::COLOR_MATCHER) {
        active_backend_ = VisionBackend::COLOR_MATCHER;
        status_text_ = "Experimental color matcher active";
        return true;
    }

#ifdef CUESIGHT_WITH_NCNN
    if (backend == VisionBackend::NCNN_CPU || backend == VisionBackend::NCNN_VULKAN) {
        auto* net = new ncnn::Net();
        net->opt.use_vulkan_compute = (backend == VisionBackend::NCNN_VULKAN);
        net->opt.num_threads = 4;
        if (net->load_param(model_param_or_tflite_path.c_str()) == 0 &&
            net->load_model(model_bin_path.c_str()) == 0) {
            ncnn_net_ = net;
            ncnn_use_vulkan_ = (backend == VisionBackend::NCNN_VULKAN);
            model_loaded_ = true;
            active_backend_ = backend;
            status_text_ = ncnn_use_vulkan_ ? "NCNN Vulkan model loaded" : "NCNN CPU model loaded";
            return true;
        }
        delete net;
        active_backend_ = VisionBackend::COLOR_MATCHER;
        status_text_ = "NCNN model missing; using color matcher";
        return false;
    }
#endif

#ifdef CUESIGHT_WITH_LITERT
    if (backend == VisionBackend::LITERT_CPU || backend == VisionBackend::LITERT_GPU) {
        auto* model = TfLiteModelCreateFromFile(model_param_or_tflite_path.c_str());
        if (model != nullptr) {
            auto* opts = TfLiteInterpreterOptionsCreate();
            TfLiteInterpreterOptionsSetNumThreads(opts, 4);
            auto* interp = TfLiteInterpreterCreate(model, opts);
            TfLiteInterpreterOptionsDelete(opts);
            if (interp != nullptr && TfLiteInterpreterAllocateTensors(interp) == kTfLiteOk) {
                tflite_model_ = model;
                tflite_interpreter_ = interp;
                model_loaded_ = true;
                active_backend_ = backend;
                status_text_ = (backend == VisionBackend::LITERT_GPU)
                    ? "LiteRT GPU model loaded"
                    : "LiteRT CPU model loaded";
                return true;
            }
            if (interp != nullptr) TfLiteInterpreterDelete(interp);
            TfLiteModelDelete(model);
        }
        active_backend_ = VisionBackend::COLOR_MATCHER;
        status_text_ = "LiteRT model missing; using color matcher";
        return false;
    }
#endif

    (void)model_param_or_tflite_path;
    (void)model_bin_path;
    active_backend_ = VisionBackend::COLOR_MATCHER;
    status_text_ = "Native ML backend not compiled; using color matcher";
    return false;
}

DetectionFrame DetectorEngine::detectRgba(
    const uint8_t* rgba,
    int32_t width,
    int32_t height,
    int32_t row_stride,
    const TableCornersNorm& corners,
    float felt_hue_center,
    bool preset_auto
) {
    const auto t0 = std::chrono::steady_clock::now();
    DetectionFrame frame = runColorMatcher(
        rgba,
        width,
        height,
        row_stride,
        corners,
        felt_hue_center,
        preset_auto
    );
    const auto t1 = std::chrono::steady_clock::now();
    frame.inference_ms = std::chrono::duration<float, std::milli>(t1 - t0).count();
    frame.active_backend = active_backend_;
    frame.note = status_text_;
    return frame;
}

DetectionFrame DetectorEngine::runColorMatcher(
    const uint8_t* rgba,
    int32_t width,
    int32_t height,
    int32_t row_stride,
    const TableCornersNorm& corners,
    float felt_hue_center,
    bool preset_auto
) {
    DetectionFrame out;
    if (rgba == nullptr || width <= 32 || height <= 32) return out;

    const float left = std::min(corners.top_left.x, corners.bottom_left.x);
    const float right = std::max(corners.top_right.x, corners.bottom_right.x);
    const float top = std::min(corners.top_left.y, corners.top_right.y);
    const float bottom = std::max(corners.bottom_left.y, corners.bottom_right.y);

    const int32_t x0 = std::clamp(static_cast<int32_t>(left * width), 2, width - 3);
    const int32_t x1 = std::clamp(static_cast<int32_t>(right * width), x0 + 4, width - 2);
    const int32_t y0 = std::clamp(static_cast<int32_t>(top * height), 2, height - 3);
    const int32_t y1 = std::clamp(static_cast<int32_t>(bottom * height), y0 + 4, height - 2);

    // Estimate dominant felt hue inside table box when auto preset is active
    float center_hue = felt_hue_center;
    if (preset_auto) {
        double sin_sum = 0.0;
        double cos_sum = 0.0;
        int32_t count = 0;
        const int32_t step = std::max(4, (x1 - x0) / 48);
        for (int32_t y = y0; y < y1; y += step) {
            const uint8_t* row = rgba + static_cast<size_t>(y) * row_stride;
            for (int32_t x = x0; x < x1; x += step) {
                float h = 0.0f, s = 0.0f, v = 0.0f;
                rgbToHsv(row[x * 4], row[x * 4 + 1], row[x * 4 + 2], h, s, v);
                if (s > 0.25f && v > 0.16f && v < 0.78f) {
                    const double rad = h * 3.14159265358979 / 180.0;
                    sin_sum += std::sin(rad);
                    cos_sum += std::cos(rad);
                    count++;
                }
            }
        }
        if (count >= 16) {
            center_hue = static_cast<float>(std::fmod((std::atan2(sin_sum, cos_sum) * 180.0 / 3.14159265358979) + 360.0, 360.0));
        }
    }

    const int32_t step = 3;
    const int32_t gw = std::max(1, (x1 - x0) / step);
    const int32_t gh = std::max(1, (y1 - y0) / step);
    std::vector<uint8_t> mask(static_cast<size_t>(gw * gh), 0);
    std::vector<uint8_t> visited(static_cast<size_t>(gw * gh), 0);

    for (int32_t gy = 0; gy < gh; ++gy) {
        const int32_t py = y0 + gy * step;
        const uint8_t* row = rgba + static_cast<size_t>(py) * row_stride;
        for (int32_t gx = 0; gx < gw; ++gx) {
            const int32_t px = x0 + gx * step;
            float h = 0.0f, s = 0.0f, v = 0.0f;
            rgbToHsv(row[px * 4], row[px * 4 + 1], row[px * 4 + 2], h, s, v);
            const bool is_felt = (s >= 0.22f && v >= 0.14f && hueDistance(h, center_hue) <= 26.0f);
            if (!is_felt) {
                const bool is_white = (v >= 0.65f && s <= 0.30f);
                const bool is_color = (s >= 0.38f && v >= 0.22f);
                const bool is_dark = (v <= 0.18f && s <= 0.36f);
                if (is_white || is_color || is_dark) {
                    mask[static_cast<size_t>(gy * gw + gx)] = is_white ? 2 : (is_dark ? 3 : 1);
                }
            }
        }
    }

    std::vector<int32_t> stack;
    int32_t next_id = 1;
    for (int32_t gy = 1; gy < gh - 1; ++gy) {
        for (int32_t gx = 1; gx < gw - 1; ++gx) {
            const size_t idx = static_cast<size_t>(gy * gw + gx);
            if (mask[idx] == 0 || visited[idx]) continue;
            stack.clear();
            stack.push_back(static_cast<int32_t>(idx));
            visited[idx] = 1;
            int32_t sum_x = 0, sum_y = 0, count = 0;
            int32_t white_hits = 0, dark_hits = 0;
            int32_t min_x = gx, max_x = gx, min_y = gy, max_y = gy;

            while (!stack.empty()) {
                const int32_t cur = stack.back();
                stack.pop_back();
                const int32_t cx = cur % gw;
                const int32_t cy = cur / gw;
                sum_x += cx;
                sum_y += cy;
                count++;
                if (mask[cur] == 2) white_hits++;
                if (mask[cur] == 3) dark_hits++;
                min_x = std::min(min_x, cx);
                max_x = std::max(max_x, cx);
                min_y = std::min(min_y, cy);
                max_y = std::max(max_y, cy);
                const int32_t dx[4] = {-1, 1, 0, 0};
                const int32_t dy[4] = {0, 0, -1, 1};
                for (int k = 0; k < 4; ++k) {
                    const int32_t nx = cx + dx[k];
                    const int32_t ny = cy + dy[k];
                    if (nx < 0 || nx >= gw || ny < 0 || ny >= gh) continue;
                    const size_t nidx = static_cast<size_t>(ny * gw + nx);
                    if (mask[nidx] != 0 && !visited[nidx]) {
                        visited[nidx] = 1;
                        stack.push_back(static_cast<int32_t>(nidx));
                    }
                }
            }

            const int32_t bw = max_x - min_x + 1;
            const int32_t bh = max_y - min_y + 1;
            const float aspect = static_cast<float>(std::max(bw, bh)) / std::max(1, std::min(bw, bh));
            if (count < 4 || count > 260 || aspect > 1.85f) continue;

            DetectedBall ball;
            ball.id = next_id++;
            const float px = x0 + (static_cast<float>(sum_x) / count) * step;
            const float py = y0 + (static_cast<float>(sum_y) / count) * step;
            ball.x_norm = px / static_cast<float>(width);
            ball.y_norm = py / static_cast<float>(height);
            ball.radius_norm = (static_cast<float>(bw + bh) * 0.25f * step) / static_cast<float>(std::min(width, height));
            const float white_ratio = static_cast<float>(white_hits) / count;
            const float dark_ratio = static_cast<float>(dark_hits) / count;
            if (white_ratio >= 0.72f) {
                ball.kind = BallKind::CUE;
                ball.id = 0;
            } else if (dark_ratio >= 0.60f) {
                ball.kind = BallKind::EIGHT;
                ball.id = 8;
            } else if (white_ratio >= 0.25f) {
                ball.kind = BallKind::STRIPE;
            } else {
                ball.kind = BallKind::SOLID;
            }
            ball.confidence = std::clamp(0.45f + (1.0f / aspect) * 0.45f, 0.35f, 0.98f);
            if (ball.confidence >= conf_threshold_) {
                out.balls.push_back(ball);
            }
        }
    }

    nmsSortBalls(out.balls, 0.028f);
    out.table_locked = true;
    return out;
}

} // namespace cuesight
