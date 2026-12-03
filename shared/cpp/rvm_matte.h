#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>

namespace am::rvm {

struct MatteSession;

struct SessionDeleter {
    void operator()(MatteSession* session) const noexcept;
};

using SessionPtr = std::unique_ptr<MatteSession, SessionDeleter>;

struct RefineParams {
    bool lowLightBoost = true;
    float shiftEdge = -0.8f;      // [-10.0, +10.0] px
    float feather = 1.5f;         // [0.0, 20.0] px
    float contrast = 0.20f;       // [0.0, 1.0]
    float decontaminate = 0.45f;  // [0.0, 1.0]
};

// Opens an RVM NCNN session from paramPath & binPath.
// If paramPath or binPath is empty, creates a lightweight temporal/refine-only session (fallback mode).
SessionPtr createSession(const std::string& paramPath,
                         const std::string& binPath,
                         bool useVulkan,
                         int numThreads) noexcept;

bool isUsingRvmModel(const MatteSession* session) noexcept;
bool isUsingVulkan(const MatteSession* session) noexcept;
void cancelSession(MatteSession* session) noexcept;
void clearCancel(MatteSession* session) noexcept;
void resetTemporalState(MatteSession* session) noexcept;

// Applies pre-inference Low-Light Subject Boost (shadow gamma lift pow(v, 0.62) + gentle local contrast)
// into argbOut without modifying argbIn.
void applyLowLightBoost(const uint32_t* argbIn, int width, int height, uint32_t* argbOut) noexcept;

// Runs full RVM temporal video matting on argbOriginal (and optional low-light boosted copy),
// followed by blob cleanup, Guided Filter, AE Refine Matte, and Color Decontamination.
// Returns 0 on success, 1 if cancelled, -1 on invalid args, -2 on OOM, -3 on inference failure.
int processRvmFrame(MatteSession* session,
                    const uint32_t* argbOriginal,
                    int width,
                    int height,
                    const RefineParams& params,
                    uint8_t* alphaOut,
                    uint32_t* argbDecontaminatedOut) noexcept;

// Fallback/post-process path when raw alpha comes from Dxa's built-in segmentation model:
// runs Motion-Aware Temporal Alpha EMA Stabilization + Blob Cleanup + Guided Filter + AE Refine Matte.
int processFallbackAlpha(MatteSession* session,
                         const uint32_t* argbOriginal,
                         const uint8_t* rawAlpha,
                         int width,
                         int height,
                         const RefineParams& params,
                         uint8_t* alphaOut,
                         uint32_t* argbDecontaminatedOut) noexcept;

} // namespace am::rvm
