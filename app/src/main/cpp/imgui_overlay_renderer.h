#pragma once

#include "cuesight_types.h"
#include <android/native_window.h>

namespace cuesight {

class ImGuiOverlayRenderer {
public:
    ImGuiOverlayRenderer() = default;
    ~ImGuiOverlayRenderer();

    bool attachSurface(ANativeWindow* window, int32_t width, int32_t height);
    void resizeSurface(int32_t width, int32_t height);
    void detachSurface();
    bool renderFrame(const ImGuiOverlaySnapshot& snapshot);

private:
    ANativeWindow* window_ = nullptr;
    int32_t width_ = 0;
    int32_t height_ = 0;
    void* egl_display_ = nullptr;
    void* egl_context_ = nullptr;
    void* egl_surface_ = nullptr;
    bool imgui_ready_ = false;
};

} // namespace cuesight
