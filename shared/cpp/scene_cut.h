#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace am::scenecut {

inline constexpr int kGridW = 64;
inline constexpr int kGridH = 36;
inline constexpr int kGridN = kGridW * kGridH;

// Evaluates global MAD, active-pixel MAD (max(lumaA, lumaB) > 18), 16-bin luma histogram L1 distance,
// and structural edge diff on 64x36 luma grids. Returns true on hard scene cut.
inline bool isSceneCut64x36Luma(const uint8_t* lumaA, const uint8_t* lumaB) noexcept {
    if (!lumaA || !lumaB) return false;
    double globalAbsSum = 0.0;
    double activeAbsSum = 0.0;
    int activeCount = 0;
    std::array<int, 16> histA{};
    std::array<int, 16> histB{};

    for (int i = 0; i < kGridN; i++) {
        const int a = lumaA[i];
        const int b = lumaB[i];
        const int diff = std::abs(a - b);
        globalAbsSum += static_cast<double>(diff);
        if (std::max(a, b) > 18) {
            activeAbsSum += static_cast<double>(diff);
            activeCount++;
        }
        histA[static_cast<size_t>(a >> 4)]++;
        histB[static_cast<size_t>(b >> 4)]++;
    }

    double edgeDiffSum = 0.0;
    for (int y = 0; y < kGridH - 1; y++) {
        const int row = y * kGridW;
        for (int x = 0; x < kGridW - 1; x++) {
            const int idx = row + x;
            const int ea = std::abs(static_cast<int>(lumaA[idx + 1]) - static_cast<int>(lumaA[idx])) +
                           std::abs(static_cast<int>(lumaA[idx + kGridW]) - static_cast<int>(lumaA[idx]));
            const int eb = std::abs(static_cast<int>(lumaB[idx + 1]) - static_cast<int>(lumaB[idx])) +
                           std::abs(static_cast<int>(lumaB[idx + kGridW]) - static_cast<int>(lumaB[idx]));
            edgeDiffSum += static_cast<double>(std::abs(ea - eb));
        }
    }

    int histL1Int = 0;
    for (int b = 0; b < 16; b++) {
        histL1Int += std::abs(histA[static_cast<size_t>(b)] - histB[static_cast<size_t>(b)]);
    }

    const float globalMad = static_cast<float>(globalAbsSum / static_cast<double>(kGridN));
    const float activeCoverage = static_cast<float>(activeCount) / static_cast<float>(kGridN);
    const float activeMad = activeCount > 0 ? static_cast<float>(activeAbsSum / static_cast<double>(activeCount)) : 0.0f;
    const float histL1 = static_cast<float>(histL1Int) / static_cast<float>(kGridN);
    const float edgeDiff = static_cast<float>(edgeDiffSum / static_cast<double>((kGridW - 1) * (kGridH - 1)));

    if (globalMad > 32.0f) return true;
    if (activeCoverage > 0.05f && activeMad > 38.0f) return true;
    if (histL1 > 0.35f) return true;
    if (activeCoverage > 0.05f && activeMad > 28.0f && edgeDiff > 42.0f) return true;
    return false;
}

inline bool isSceneCutRgba64x36(const uint8_t* rgbaA, const uint8_t* rgbaB) noexcept {
    if (!rgbaA || !rgbaB) return false;
    std::array<uint8_t, kGridN> lumaA{};
    std::array<uint8_t, kGridN> lumaB{};
    for (int i = 0; i < kGridN; i++) {
        const size_t off = static_cast<size_t>(i) * 4u;
        const uint32_t la = (static_cast<uint32_t>(rgbaA[off]) * 77u +
                             static_cast<uint32_t>(rgbaA[off + 1]) * 150u +
                             static_cast<uint32_t>(rgbaA[off + 2]) * 29u) >> 8u;
        const uint32_t lb = (static_cast<uint32_t>(rgbaB[off]) * 77u +
                             static_cast<uint32_t>(rgbaB[off + 1]) * 150u +
                             static_cast<uint32_t>(rgbaB[off + 2]) * 29u) >> 8u;
        lumaA[static_cast<size_t>(i)] = static_cast<uint8_t>(std::min<uint32_t>(255u, la));
        lumaB[static_cast<size_t>(i)] = static_cast<uint8_t>(std::min<uint32_t>(255u, lb));
    }
    return isSceneCut64x36Luma(lumaA.data(), lumaB.data());
}

} // namespace am::scenecut
