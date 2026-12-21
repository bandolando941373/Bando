#include "imgui_overlay_renderer.h"

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <cmath>
#include <cstdio>

#ifdef CUESIGHT_WITH_IMGUI
#include "imgui.h"
#include "backends/imgui_impl_opengl3.h"
#endif

namespace cuesight {

ImGuiOverlayRenderer::~ImGuiOverlayRenderer() {
    detachSurface();
}

bool ImGuiOverlayRenderer::attachSurface(ANativeWindow* window, int32_t width, int32_t height) {
    detachSurface();
    if (window == nullptr || width <= 0 || height <= 0) return false;
    window_ = window;
    ANativeWindow_acquire(window_);
    width_ = width;
    height_ = height;

    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) return false;
    eglInitialize(display, nullptr, nullptr);

    const EGLint config_attribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config = nullptr;
    EGLint num_configs = 0;
    if (!eglChooseConfig(display, config_attribs, &config, 1, &num_configs) || num_configs < 1) {
        return false;
    }

    const EGLint ctx_attribs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLContext ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx_attribs);
    EGLSurface surf = eglCreateWindowSurface(display, config, window_, nullptr);
    if (ctx == EGL_NO_CONTEXT || surf == EGL_NO_SURFACE) return false;

    eglMakeCurrent(display, surf, surf, ctx);
    egl_display_ = display;
    egl_context_ = ctx;
    egl_surface_ = surf;

#ifdef CUESIGHT_WITH_IMGUI
    IMGUI_CHECKVERSION();
    ImGui::CreateContext();
    ImGui::StyleColorsDark();
    ImGuiIO& io = ImGui::GetIO();
    io.DisplaySize = ImVec2(static_cast<float>(width_), static_cast<float>(height_));
    io.IniFilename = nullptr;
    ImGui_ImplOpenGL3_Init("#version 300 es");
    imgui_ready_ = true;
#endif
    return true;
}

void ImGuiOverlayRenderer::resizeSurface(int32_t width, int32_t height) {
    width_ = width;
    height_ = height;
#ifdef CUESIGHT_WITH_IMGUI
    if (imgui_ready_) {
        ImGui::GetIO().DisplaySize = ImVec2(static_cast<float>(width_), static_cast<float>(height_));
    }
#endif
}

void ImGuiOverlayRenderer::detachSurface() {
#ifdef CUESIGHT_WITH_IMGUI
    if (imgui_ready_) {
        ImGui_ImplOpenGL3_Shutdown();
        ImGui::DestroyContext();
        imgui_ready_ = false;
    }
#endif
    if (egl_display_ != nullptr) {
        auto display = static_cast<EGLDisplay>(egl_display_);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (egl_surface_ != nullptr) eglDestroySurface(display, static_cast<EGLSurface>(egl_surface_));
        if (egl_context_ != nullptr) eglDestroyContext(display, static_cast<EGLContext>(egl_context_));
        eglTerminate(display);
        egl_display_ = nullptr;
        egl_surface_ = nullptr;
        egl_context_ = nullptr;
    }
    if (window_ != nullptr) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
}

bool ImGuiOverlayRenderer::renderFrame(const ImGuiOverlaySnapshot& s) {
    if (egl_display_ == nullptr || egl_surface_ == nullptr || width_ <= 0 || height_ <= 0) return false;
    auto display = static_cast<EGLDisplay>(egl_display_);
    auto surface = static_cast<EGLSurface>(egl_surface_);
    eglMakeCurrent(display, surface, surface, static_cast<EGLContext>(egl_context_));

    glViewport(0, 0, width_, height_);
    glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
    glClear(GL_COLOR_BUFFER_BIT);

#ifdef CUESIGHT_WITH_IMGUI
    if (imgui_ready_) {
        ImGui_ImplOpenGL3_NewFrame();
        ImGui::NewFrame();
        ImDrawList* dl = ImGui::GetForegroundDrawList();
        const float fw = static_cast<float>(width_);
        const float fh = static_cast<float>(height_);

        // 1. Table corner marks (L-brackets at TL/TR/BL/BR)
        const ImU32 corner_col = s.drift_alert
            ? IM_COL32(255, 196, 64, 240)
            : (s.calibration_locked ? IM_COL32(255, 196, 64, 225) : IM_COL32(0, 229, 255, 230));
        const float arm = 24.0f;
        const auto drawCorner = [&](Vec2 c, float sx, float sy) {
            const ImVec2 p(c.x * fw, c.y * fh);
            dl->AddLine(p, ImVec2(p.x + sx * arm, p.y), corner_col, 2.5f);
            dl->AddLine(p, ImVec2(p.x, p.y + sy * arm), corner_col, 2.5f);
        };
        drawCorner(s.corners.top_left, 1.0f, 1.0f);
        drawCorner(s.corners.top_right, -1.0f, 1.0f);
        drawCorner(s.corners.bottom_left, 1.0f, -1.0f);
        drawCorner(s.corners.bottom_right, -1.0f, -1.0f);

        // 2. Two Fields of View (Inner precision pot cone + Outer deflection watch cone)
        if (s.show_dual_fov && s.has_cue) {
            const ImVec2 cue(s.cue_norm.x * fw, s.cue_norm.y * fh);
            const float cone_len = std::min(fw, fh) * 0.42f;
            const auto drawFovCone = [&](float half_deg, float len, ImU32 fill, ImU32 edge) {
                const float half_rad = half_deg * 3.14159265f / 180.0f;
                const ImVec2 a(cue.x + std::cos(s.aim_angle_rad - half_rad) * len, cue.y + std::sin(s.aim_angle_rad - half_rad) * len);
                const ImVec2 b(cue.x + std::cos(s.aim_angle_rad + half_rad) * len, cue.y + std::sin(s.aim_angle_rad + half_rad) * len);
                dl->AddTriangleFilled(cue, a, b, fill);
                dl->AddLine(cue, a, edge, 1.2f);
                dl->AddLine(cue, b, edge, 1.2f);
            };
            drawFovCone(s.outer_fov_deg * 0.5f, cone_len, IM_COL32(255, 196, 64, 24), IM_COL32(255, 196, 64, 125));
            drawFovCone(s.inner_fov_deg * 0.5f, cone_len * 1.15f, IM_COL32(0, 229, 255, 34), IM_COL32(0, 229, 255, 175));
        }

        // 3. Ghost-ball aim point & shot path
        if (s.has_aim_point) {
            const ImVec2 cue(s.cue_norm.x * fw, s.cue_norm.y * fh);
            const ImVec2 ghost(s.ghost_norm.x * fw, s.ghost_norm.y * fh);
            const ImVec2 target(s.target_norm.x * fw, s.target_norm.y * fh);
            const ImVec2 pocket(s.pocket_norm.x * fw, s.pocket_norm.y * fh);
            dl->AddLine(cue, ghost, IM_COL32(72, 238, 255, 235), 2.0f);
            dl->AddLine(target, pocket, IM_COL32(28, 232, 181, 240), 2.1f);
            dl->AddCircle(ghost, 14.0f, IM_COL32(0, 229, 255, 245), 24, 1.8f);
            dl->AddLine(ImVec2(ghost.x - 18.0f, ghost.y), ImVec2(ghost.x + 18.0f, ghost.y), IM_COL32(255, 255, 255, 190), 1.2f);
            dl->AddLine(ImVec2(ghost.x, ghost.y - 18.0f), ImVec2(ghost.x, ghost.y + 18.0f), IM_COL32(255, 255, 255, 190), 1.2f);
        }

        // 4. Compact telemetry readouts
        if (s.show_readouts) {
            ImGui::SetNextWindowPos(ImVec2(14.0f, 76.0f), ImGuiCond_Always);
            ImGui::SetNextWindowBgAlpha(0.76f);
            ImGui::Begin(
                "CueSightHUD",
                nullptr,
                ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoInputs
            );
            ImGui::Text("VIS  %s  %.1fms  %.0fFPS", s.backend_label, s.vision_ms, s.fps);
            ImGui::Text("AIM  err %.2f°  gain %.2f  cut %.0f°", s.error_deg, s.orbit_gain, s.cut_deg);
            ImGui::Text("SHOT pwr %d%%  %s  %s", s.power_pct, s.turn_label, s.touch_label);
            ImGui::End();
        }

        ImGui::Render();
        ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
    }
#endif

    return eglSwapBuffers(display, surface) == EGL_TRUE;
}

} // namespace cuesight
