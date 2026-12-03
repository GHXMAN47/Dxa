#pragma once

#include <cstdint>
#include <memory>
#include <string>

namespace am::rife {

struct Engine;

struct EngineDeleter {
    void operator()(Engine* engine) const noexcept;
};

using EnginePtr = std::unique_ptr<Engine, EngineDeleter>;

EnginePtr createEngine(const std::string& paramPath, const std::string& binPath, bool useVulkan, int numThreads) noexcept;
bool isUsingVulkan(const Engine* engine) noexcept;
void cancelEngine(Engine* engine) noexcept;
void clearCancel(Engine* engine) noexcept;

// Downsamples ARGB luma to 64x36 and computes Mean Absolute Difference in [0.0, 255.0].
float computeLumaMad64x36(const uint32_t* argbA, const uint32_t* argbB, int width, int height) noexcept;

// Evaluates global MAD, active-pixel MAD (max(lumaA, lumaB) > 18), 16-bin luma histogram L1 distance,
// and structural edge diff on 64x36 luma grids. Returns true on hard scene cut.
bool isSceneCut64x36Luma(const uint8_t* lumaA, const uint8_t* lumaB) noexcept;
bool isSceneCutArgb(const uint32_t* argbA, const uint32_t* argbB, int width, int height) noexcept;
bool isSceneCutRgba64x36(const uint8_t* rgbaA, const uint8_t* rgbaB) noexcept;

// Runs RIFE v4.6 interpolation at timestep t in (0.0, 1.0) using reusable buffers.
// Returns: 0 = ok, 1 = cancelled, -1 = invalid args, -2 = OOM, -3 = inference failed.
int interpolateFrame(Engine* engine,
                     const uint32_t* argbA,
                     const uint32_t* argbB,
                     int width,
                     int height,
                     float t,
                     float motionBlurAmount,
                     uint32_t* argbOut) noexcept;

} // namespace am::rife
