cmake_minimum_required(VERSION 3.22.1)
project(cuesight_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# 16 KB ELF page alignment for Android 15+ devices
add_link_options("-Wl,-z,max-page-size=16384")

option(CUESIGHT_WITH_NCNN "Enable NCNN CPU/Vulkan pool detector" OFF)
option(CUESIGHT_WITH_LITERT "Enable LiteRT (TFLite) CPU/GPU pool detector" OFF)
option(CUESIGHT_WITH_IMGUI "Enable Dear ImGui EGL/GLES3 TextureView renderer" OFF)

add_library(cuesight_native SHARED
    cuesight_jni.cpp
    detector_engine.cpp
    feedback_controller.cpp
    imgui_overlay_renderer.cpp
)

target_include_directories(cuesight_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(cuesight_native PRIVATE -O3 -Wall -Wextra -fno-rtti)

find_library(log-lib log)
find_library(android-lib android)
find_library(egl-lib EGL)
find_library(gles3-lib GLESv3)

target_link_libraries(cuesight_native
    ${log-lib}
    ${android-lib}
    ${egl-lib}
    ${gles3-lib}
)

if(CUESIGHT_WITH_NCNN AND DEFINED NCNN_DIR)
    find_package(ncnn REQUIRED PATHS "${NCNN_DIR}" NO_DEFAULT_PATH)
    target_compile_definitions(cuesight_native PRIVATE CUESIGHT_WITH_NCNN=1)
    target_link_libraries(cuesight_native ncnn)
    if(DEFINED Vulkan_LIBRARY)
        target_compile_definitions(cuesight_native PRIVATE CUESIGHT_WITH_VULKAN=1)
    endif()
endif()

if(CUESIGHT_WITH_LITERT AND DEFINED LITERT_DIR)
    target_compile_definitions(cuesight_native PRIVATE CUESIGHT_WITH_LITERT=1)
    target_include_directories(cuesight_native PRIVATE "${LITERT_DIR}/include")
    target_link_libraries(cuesight_native "${LITERT_DIR}/lib/${ANDROID_ABI}/libtensorflowlite_jni.so")
endif()

if(CUESIGHT_WITH_IMGUI AND DEFINED IMGUI_DIR)
    target_compile_definitions(cuesight_native PRIVATE CUESIGHT_WITH_IMGUI=1)
    target_include_directories(cuesight_native PRIVATE "${IMGUI_DIR}" "${IMGUI_DIR}/backends")
    target_sources(cuesight_native PRIVATE
        "${IMGUI_DIR}/imgui.cpp"
        "${IMGUI_DIR}/imgui_draw.cpp"
        "${IMGUI_DIR}/imgui_tables.cpp"
        "${IMGUI_DIR}/imgui_widgets.cpp"
        "${IMGUI_DIR}/backends/imgui_impl_opengl3.cpp"
    )
endif()

# Standalone helper executable started by Shizuku or root to inject one extra virtual finger via /dev/uinput
add_executable(cuesight_touch_helper touch_helper_uinput.cpp)
target_compile_options(cuesight_touch_helper PRIVATE -O2 -Wall -Wextra)
target_link_libraries(cuesight_touch_helper ${log-lib})
