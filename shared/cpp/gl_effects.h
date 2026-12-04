#pragma once

#include "include/core/SkImage.h"
#include "include/core/SkRefCnt.h"

class GrDirectContext;

namespace am::gl_effects {

struct SGlowParams {
    float brightness = 2.0f;
    float colorR = 1.0f;
    float colorG = 1.0f;
    float colorB = 1.0f;
    float threshold = 0.5f;
    float thresholdAddR = 0.0f;
    float thresholdAddG = 0.0f;
    float thresholdAddB = 0.0f;
    float glowWidth = 96.0f;
    float widthX = 1.0f;
    float widthY = 1.0f;
    float widthRed = 1.0f;
    float widthGreen = 1.2f;
    float widthBlue = 1.4f;
    float pixelScale = 1.0f;
    bool subpixel = true;
    int show = 0;       // 0 = Result, 1 = Threshold
    int combine = 2;    // 0 = Mult, 1 = Add, 2 = Screen, 3 = Difference, 4 = Overlay
    int edgeMode = 1;   // 0 = Transparent, 1 = Reflect, 2 = Clamp
    float affectAlpha = 1.0f;
    float glowFromAlpha = 0.0f;
    float glowUnderSource = 0.0f;
    float sourceOpacity = 1.0f;
    bool draft = false; // true = playback/scrubbing (2x2 downsample), false = paused/export (full res)
};

struct SSharpenParams {
    float sharpenAmp = 1.0f;
    float edgeThreshold = 0.15f;
    float smallDetailSize = 2.4f;
    float scaleTiny = 3.0f;
    float scaleSmall = 1.5f;
    float scaleMedium = 1.0f;
    float scaleLarge = 2.0f;
    float sharpenLuma = 1.0f;
    float sharpenChroma = 1.0f;
    float sharpenRed = 1.0f;
    float sharpenGreen = 1.0f;
    float sharpenBlue = 1.0f;
    float pixelScale = 1.0f;
    bool draft = false; // true = playback/scrubbing (1 iter, margin<=24), false = paused/export (3 iters, margin<=80)
};

// Returns true if the current Ganesh GL context supports GLES 3.1 compute + RGBA16F imageStore.
bool isSupported(GrDirectContext* grContext);

// Executes native O(1) running-sum S_Glow directly on a Ganesh GL-backed SkImage.
// Returns nullptr if unsupported or if an error occurs (caller should fall back to SkSL).
sk_sp<SkImage> runSGlow(GrDirectContext* grContext, const sk_sp<SkImage>& src, const SGlowParams& params);

// Executes native GLES 3.1 shared-memory compute S_Sharpen directly on a Ganesh GL-backed SkImage.
// Returns nullptr if unsupported or if an error occurs (caller should fall back to SkSL).
sk_sp<SkImage> runSSharpen(GrDirectContext* grContext, const sk_sp<SkImage>& src, const SSharpenParams& params);

// Cleans up cached GL textures, FBOs, and programs if the GL context is current,
// or marks the pool dirty for cleanup on the next draw in that context.
void reset();

} // namespace am::gl_effects
