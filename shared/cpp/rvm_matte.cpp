#include "rvm_matte.h"

#include <jni.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstring>
#include <mutex>
#include <new>
#include <queue>
#include <vector>

#include "cpu.h"
#include "gpu.h"
#include "net.h"

namespace am::rvm {
namespace {

std::once_flag gRvmVulkanOnce;
int gRvmGpuIndex = -1;

int defaultGpuIndex() noexcept {
    std::call_once(gRvmVulkanOnce, [] {
        if (ncnn::create_gpu_instance() != 0 || ncnn::get_gpu_count() <= 0) return;
        gRvmGpuIndex = ncnn::get_default_gpu_index();
    });
    return gRvmGpuIndex;
}

const std::array<uint8_t, 256>& shadowGammaLut() noexcept {
    static const std::array<uint8_t, 256> lut = [] {
        std::array<uint8_t, 256> table{};
        for (int i = 0; i < 256; i++) {
            const float v = static_cast<float>(i) * (1.0f / 255.0f);
            const float lifted = std::pow(v, 0.62f);
            const int iv = static_cast<int>(std::lround(lifted * 255.0f));
            table[static_cast<size_t>(i)] = static_cast<uint8_t>(std::clamp(iv, 0, 255));
        }
        return table;
    }();
    return lut;
}

inline uint8_t rgbLuma(uint32_t argb) noexcept {
    const uint32_t r = (argb >> 16) & 0xFFu;
    const uint32_t g = (argb >> 8) & 0xFFu;
    const uint32_t b = argb & 0xFFu;
    return static_cast<uint8_t>((r * 77u + g * 150u + b * 29u) >> 8);
}

float computeLumaMad64x36(const uint32_t* argbA, const uint32_t* argbB, int width, int height) noexcept {
    if (!argbA || !argbB || width <= 0 || height <= 0) return 0.0f;
    constexpr int kW = 64;
    constexpr int kH = 36;
    double total = 0.0;
    for (int gy = 0; gy < kH; gy++) {
        const int sy = std::min(height - 1, gy * height / kH);
        const size_t rowOff = static_cast<size_t>(sy) * static_cast<size_t>(width);
        for (int gx = 0; gx < kW; gx++) {
            const int sx = std::min(width - 1, gx * width / kW);
            const int la = rgbLuma(argbA[rowOff + static_cast<size_t>(sx)]);
            const int lb = rgbLuma(argbB[rowOff + static_cast<size_t>(sx)]);
            total += std::abs(la - lb);
        }
    }
    return static_cast<float>(total / static_cast<double>(kW * kH));
}

// Fast separable O(N) box blur on float buffer.
void boxBlurFloat(const float* src, float* dst, float* tmp, int w, int h, int radius) noexcept {
    if (radius <= 0) {
        if (src != dst) std::memcpy(dst, src, static_cast<size_t>(w) * static_cast<size_t>(h) * sizeof(float));
        return;
    }
    const int kSize = 2 * radius + 1;
    const float inv = 1.0f / static_cast<float>(kSize);

    // Horizontal pass: src -> tmp
    for (int y = 0; y < h; y++) {
        const float* sRow = src + static_cast<size_t>(y) * static_cast<size_t>(w);
        float* tRow = tmp + static_cast<size_t>(y) * static_cast<size_t>(w);
        float sum = sRow[0] * static_cast<float>(radius + 1);
        for (int k = 1; k <= radius; k++) {
            sum += sRow[std::min(k, w - 1)];
        }
        for (int x = 0; x < w; x++) {
            tRow[x] = sum * inv;
            const int addX = std::min(x + radius + 1, w - 1);
            const int remX = std::max(x - radius, 0);
            sum += sRow[addX] - sRow[remX];
        }
    }

    // Vertical pass: tmp -> dst
    for (int x = 0; x < w; x++) {
        float sum = tmp[static_cast<size_t>(x)] * static_cast<float>(radius + 1);
        for (int k = 1; k <= radius; k++) {
            sum += tmp[static_cast<size_t>(std::min(k, h - 1)) * static_cast<size_t>(w) + static_cast<size_t>(x)];
        }
        for (int y = 0; y < h; y++) {
            dst[static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x)] = sum * inv;
            const int addY = std::min(y + radius + 1, h - 1);
            const int remY = std::max(y - radius, 0);
            sum += tmp[static_cast<size_t>(addY) * static_cast<size_t>(w) + static_cast<size_t>(x)] -
                   tmp[static_cast<size_t>(remY) * static_cast<size_t>(w) + static_cast<size_t>(x)];
        }
    }
}

// Fast 3x3 morphological dilate or erode on float [0, 1] buffer.
void morph3x3(const float* src, float* dst, int w, int h, bool dilate) noexcept {
    for (int y = 0; y < h; y++) {
        const int ym = std::max(0, y - 1);
        const int yp = std::min(h - 1, y + 1);
        const float* r0 = src + static_cast<size_t>(ym) * static_cast<size_t>(w);
        const float* r1 = src + static_cast<size_t>(y) * static_cast<size_t>(w);
        const float* r2 = src + static_cast<size_t>(yp) * static_cast<size_t>(w);
        float* out = dst + static_cast<size_t>(y) * static_cast<size_t>(w);
        for (int x = 0; x < w; x++) {
            const int xm = std::max(0, x - 1);
            const int xp = std::min(w - 1, x + 1);
            float v = r1[x];
            if (dilate) {
                v = std::max({v, r0[xm], r0[x], r0[xp], r1[xm], r1[xp], r2[xm], r2[x], r2[xp]});
            } else {
                v = std::min({v, r0[xm], r0[x], r0[xp], r1[xm], r1[xp], r2[xm], r2[x], r2[xp]});
            }
            out[x] = v;
        }
    }
}

// Eliminates stray background light blobs by keeping only foreground regions connected
// to the primary subject (or >= 5% of the largest foreground component).
void removeStrayBlobs(std::vector<float>& alpha, int w, int h) noexcept {
    const int n = w * h;
    if (n <= 0) return;

    std::vector<int32_t> labels(static_cast<size_t>(n), -1);
    std::vector<int> compSizes;
    std::queue<int> bfs;

    for (int i = 0; i < n; i++) {
        if (alpha[static_cast<size_t>(i)] < 0.25f || labels[static_cast<size_t>(i)] >= 0) continue;
        const int compId = static_cast<int>(compSizes.size());
        int count = 0;
        labels[static_cast<size_t>(i)] = compId;
        bfs.push(i);
        while (!bfs.empty()) {
            const int cur = bfs.front();
            bfs.pop();
            count++;
            const int cx = cur % w;
            const int cy = cur / w;
            const int nx[4] = {cx - 1, cx + 1, cx, cx};
            const int ny[4] = {cy, cy, cy - 1, cy + 1};
            for (int k = 0; k < 4; k++) {
                if (nx[k] < 0 || nx[k] >= w || ny[k] < 0 || ny[k] >= h) continue;
                const int ni = ny[k] * w + nx[k];
                if (alpha[static_cast<size_t>(ni)] >= 0.25f && labels[static_cast<size_t>(ni)] < 0) {
                    labels[static_cast<size_t>(ni)] = compId;
                    bfs.push(ni);
                }
            }
        }
        compSizes.push_back(count);
    }

    if (compSizes.empty()) return;
    const int maxComp = *std::max_element(compSizes.begin(), compSizes.end());
    const int keepMin = std::max(16, maxComp / 20); // keep components >= 5% of main subject

    for (int i = 0; i < n; i++) {
        const int lbl = labels[static_cast<size_t>(i)];
        if (lbl >= 0 && compSizes[static_cast<size_t>(lbl)] < keepMin) {
            alpha[static_cast<size_t>(i)] = 0.0f;
        }
    }
}

// Fast O(N) Guided Filter guided by full-resolution original luma so matte edges snap
// tightly to hair, fingers, and dark clothing without stair-stepping.
void guidedFilterAlpha(const uint32_t* argb,
                       std::vector<float>& alpha,
                       int w,
                       int h,
                       int radius,
                       float eps) noexcept {
    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<float> guide(n);
    std::vector<float> meanI(n), meanP(n), meanII(n), meanIP(n);
    std::vector<float> aBuf(n), bBuf(n), meanA(n), meanB(n), tmp(n);

    for (size_t i = 0; i < n; i++) {
        guide[i] = static_cast<float>(rgbLuma(argb[i])) * (1.0f / 255.0f);
    }

    boxBlurFloat(guide.data(), meanI.data(), tmp.data(), w, h, radius);
    boxBlurFloat(alpha.data(), meanP.data(), tmp.data(), w, h, radius);

    for (size_t i = 0; i < n; i++) {
        meanII[i] = guide[i] * guide[i];
        meanIP[i] = guide[i] * alpha[i];
    }
    boxBlurFloat(meanII.data(), meanII.data(), tmp.data(), w, h, radius);
    boxBlurFloat(meanIP.data(), meanIP.data(), tmp.data(), w, h, radius);

    for (size_t i = 0; i < n; i++) {
        const float varI = std::max(0.0f, meanII[i] - meanI[i] * meanI[i]);
        const float covIP = meanIP[i] - meanI[i] * meanP[i];
        const float a = covIP / (varI + eps);
        const float b = meanP[i] - a * meanI[i];
        aBuf[i] = a;
        bBuf[i] = b;
    }

    boxBlurFloat(aBuf.data(), meanA.data(), tmp.data(), w, h, radius);
    boxBlurFloat(bBuf.data(), meanB.data(), tmp.data(), w, h, radius);

    for (size_t i = 0; i < n; i++) {
        alpha[i] = std::clamp(meanA[i] * guide[i] + meanB[i], 0.0f, 1.0f);
    }
}

void applyAeRefineAndDecontaminate(const uint32_t* argbOriginal,
                                   std::vector<float>& alpha,
                                   int w,
                                   int h,
                                   const RefineParams& params,
                                   uint8_t* alphaOut,
                                   uint32_t* argbDecontaminatedOut) noexcept {
    const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<float> scratch(n);
    std::vector<float> tmp(n);

    // 1. Shift Edge / Choke [-10, +10] px
    const float shift = std::clamp(params.shiftEdge, -10.0f, 10.0f);
    if (std::abs(shift) > 0.05f) {
        const int steps = std::clamp(static_cast<int>(std::ceil(std::abs(shift))), 1, 10);
        const bool dilate = shift > 0.0f;
        const float frac = std::abs(shift) / static_cast<float>(steps);
        for (int s = 0; s < steps; s++) {
            morph3x3(alpha.data(), scratch.data(), w, h, dilate);
            for (size_t i = 0; i < n; i++) {
                alpha[i] = alpha[i] + (scratch[i] - alpha[i]) * frac;
            }
        }
    }

    // 2. Edge Feather [0, 20] px
    const int featherR = std::clamp(static_cast<int>(std::lround(params.feather)), 0, 20);
    if (featherR > 0) {
        boxBlurFloat(alpha.data(), scratch.data(), tmp.data(), w, h, featherR);
        boxBlurFloat(scratch.data(), alpha.data(), tmp.data(), w, h, std::max(1, featherR / 2));
    }

    // 3. Matte Contrast [0, 1]
    const float contrast = std::clamp(params.contrast, 0.0f, 1.0f);
    if (contrast > 0.001f) {
        const float gain = 1.0f + contrast * 4.0f;
        for (size_t i = 0; i < n; i++) {
            alpha[i] = std::clamp((alpha[i] - 0.5f) * gain + 0.5f, 0.0f, 1.0f);
        }
    }

    // Write final 8-bit alpha
    for (size_t i = 0; i < n; i++) {
        const int a8 = static_cast<int>(std::lround(std::clamp(alpha[i], 0.0f, 1.0f) * 255.0f));
        alphaOut[i] = static_cast<uint8_t>(std::clamp(a8, 0, 255));
    }

    // 4. Color Decontamination / Spill Suppression [0, 1]
    if (argbDecontaminatedOut) {
        const float decontam = std::clamp(params.decontaminate, 0.0f, 1.0f);
        if (decontam <= 0.001f) {
            for (size_t i = 0; i < n; i++) {
                argbDecontaminatedOut[i] = (static_cast<uint32_t>(alphaOut[i]) << 24) | (argbOriginal[i] & 0x00FFFFFFu);
            }
        } else {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    const size_t idx = static_cast<size_t>(y) * static_cast<size_t>(w) + static_cast<size_t>(x);
                    const float a = alpha[idx];
                    const uint32_t orig = argbOriginal[idx];
                    if (a >= 0.96f || a <= 0.02f) {
                        argbDecontaminatedOut[idx] = (static_cast<uint32_t>(alphaOut[idx]) << 24) | (orig & 0x00FFFFFFu);
                        continue;
                    }
                    // Pull clean interior foreground color from nearby opaque pixels (a >= 0.90)
                    uint32_t sumR = 0, sumG = 0, sumB = 0, count = 0;
                    for (int dy = -3; dy <= 3; dy += 2) {
                        const int sy = std::clamp(y + dy, 0, h - 1);
                        for (int dx = -3; dx <= 3; dx += 2) {
                            const int sx = std::clamp(x + dx, 0, w - 1);
                            const size_t nIdx = static_cast<size_t>(sy) * static_cast<size_t>(w) + static_cast<size_t>(sx);
                            if (alpha[nIdx] >= 0.90f) {
                                const uint32_t np = argbOriginal[nIdx];
                                sumR += (np >> 16) & 0xFFu;
                                sumG += (np >> 8) & 0xFFu;
                                sumB += np & 0xFFu;
                                count++;
                            }
                        }
                    }
                    if (count > 0) {
                        const float fgR = static_cast<float>(sumR) / static_cast<float>(count);
                        const float fgG = static_cast<float>(sumG) / static_cast<float>(count);
                        const float fgB = static_cast<float>(sumB) / static_cast<float>(count);
                        const float oR = static_cast<float>((orig >> 16) & 0xFFu);
                        const float oG = static_cast<float>((orig >> 8) & 0xFFu);
                        const float oB = static_cast<float>(orig & 0xFFu);
                        const float mixW = decontam * (1.0f - a);
                        const uint32_t r = static_cast<uint32_t>(std::clamp(static_cast<int>(std::lround(oR + (fgR - oR) * mixW)), 0, 255));
                        const uint32_t g = static_cast<uint32_t>(std::clamp(static_cast<int>(std::lround(oG + (fgG - oG) * mixW)), 0, 255));
                        const uint32_t b = static_cast<uint32_t>(std::clamp(static_cast<int>(std::lround(oB + (fgB - oB) * mixW)), 0, 255));
                        argbDecontaminatedOut[idx] = (static_cast<uint32_t>(alphaOut[idx]) << 24) | (r << 16) | (g << 8) | b;
                    } else {
                        argbDecontaminatedOut[idx] = (static_cast<uint32_t>(alphaOut[idx]) << 24) | (orig & 0x00FFFFFFu);
                    }
                }
            }
        }
    }
}

struct JniPixels {
    JNIEnv* env;
    jintArray array;
    uint32_t* ptr;

    JniPixels(JNIEnv* e, jintArray a) noexcept
        : env(e), array(a), ptr(a ? static_cast<uint32_t*>(e->GetPrimitiveArrayCritical(a, nullptr)) : nullptr) {}

    ~JniPixels() {
        if (ptr) env->ReleasePrimitiveArrayCritical(array, ptr, 0);
    }

    JniPixels(const JniPixels&) = delete;
    JniPixels& operator=(const JniPixels&) = delete;
};

struct JniBytes {
    JNIEnv* env;
    jbyteArray array;
    uint8_t* ptr;

    JniBytes(JNIEnv* e, jbyteArray a) noexcept
        : env(e), array(a), ptr(a ? static_cast<uint8_t*>(e->GetPrimitiveArrayCritical(a, nullptr)) : nullptr) {}

    ~JniBytes() {
        if (ptr) env->ReleasePrimitiveArrayCritical(array, ptr, 0);
    }

    JniBytes(const JniBytes&) = delete;
    JniBytes& operator=(const JniBytes&) = delete;
};

} // namespace

struct MatteSession {
    ncnn::Net net;
    ncnn::VkAllocator* blobVk = nullptr;
    ncnn::VkAllocator* stagingVk = nullptr;
    bool hasRvmModel = false;
    bool vulkan = false;
    int threads = 4;
    std::mutex mutex;
    std::atomic<bool> cancel{false};

    // RVM 4 recurrent hidden state tensors
    ncnn::Mat r1;
    ncnn::Mat r2;
    ncnn::Mat r3;
    ncnn::Mat r4;

    // Temporal state for scene-cut reset & fallback motion-aware EMA
    int prevWidth = 0;
    int prevHeight = 0;
    std::vector<uint32_t> prevFrame;
    std::vector<float> prevAlpha;

    ~MatteSession() {
        net.clear();
        delete blobVk;
        delete stagingVk;
    }

    void resetStates() noexcept {
        r1 = ncnn::Mat(1, 1, 1);
        r2 = ncnn::Mat(1, 1, 1);
        r3 = ncnn::Mat(1, 1, 1);
        r4 = ncnn::Mat(1, 1, 1);
        r1.fill(0.0f);
        r2.fill(0.0f);
        r3.fill(0.0f);
        r4.fill(0.0f);
        prevAlpha.clear();
        prevFrame.clear();
        prevWidth = 0;
        prevHeight = 0;
    }

    ncnn::Extractor createExtractor() {
        ncnn::Extractor ex = net.create_extractor();
        if (blobVk && stagingVk) {
            ex.set_blob_vkallocator(blobVk);
            ex.set_workspace_vkallocator(blobVk);
            ex.set_staging_vkallocator(stagingVk);
        }
        return ex;
    }
};

void SessionDeleter::operator()(MatteSession* session) const noexcept {
    delete session;
}

SessionPtr createSession(const std::string& paramPath,
                         const std::string& binPath,
                         bool useVulkan,
                         int numThreads) noexcept {
    SessionPtr s(new (std::nothrow) MatteSession());
    if (!s) return nullptr;

    s->threads = std::max(1, numThreads > 0 ? numThreads : ncnn::get_big_cpu_count());
    s->resetStates();

    if (!paramPath.empty() && !binPath.empty()) {
        ncnn::Option& opt = s->net.opt;
        opt.num_threads = s->threads;
        opt.use_fp16_arithmetic = false;
        opt.use_local_pool_allocator = false;

        const int gpuIdx = useVulkan ? defaultGpuIndex() : -1;
        opt.use_vulkan_compute = gpuIdx >= 0;
        if (gpuIdx >= 0) {
            const ncnn::GpuInfo& info = ncnn::get_gpu_info(gpuIdx);
            opt.use_fp16_packed = info.support_fp16_storage();
            opt.use_fp16_storage = info.support_fp16_storage();
            s->net.set_vulkan_device(gpuIdx);
            s->blobVk = new (std::nothrow) ncnn::VkBlobAllocator(s->net.vulkan_device());
            s->stagingVk = new (std::nothrow) ncnn::VkStagingAllocator(s->net.vulkan_device());
            if (!s->blobVk || !s->stagingVk) return nullptr;
            s->vulkan = true;
        }

        if (s->net.load_param(paramPath.c_str()) != 0 || s->net.load_model(binPath.c_str()) != 0) {
            return nullptr;
        }
        if (s->net.input_names().empty() || s->net.output_names().empty()) {
            return nullptr;
        }
        s->hasRvmModel = true;
    }

    return s;
}

bool isUsingRvmModel(const MatteSession* session) noexcept {
    return session && session->hasRvmModel;
}

bool isUsingVulkan(const MatteSession* session) noexcept {
    return session && session->vulkan;
}

void cancelSession(MatteSession* session) noexcept {
    if (session) session->cancel.store(true, std::memory_order_relaxed);
}

void clearCancel(MatteSession* session) noexcept {
    if (session) session->cancel.store(false, std::memory_order_relaxed);
}

void resetTemporalState(MatteSession* session) noexcept {
    if (!session) return;
    std::lock_guard<std::mutex> lock(session->mutex);
    session->resetStates();
}

void applyLowLightBoost(const uint32_t* argbIn, int width, int height, uint32_t* argbOut) noexcept {
    if (!argbIn || !argbOut || width <= 0 || height <= 0) return;
    const auto& lut = shadowGammaLut();
    const size_t n = static_cast<size_t>(width) * static_cast<size_t>(height);

    // Pass 1: Shadow gamma lift pow(v, 0.62)
    std::vector<uint8_t> rBuf(n), gBuf(n), bBuf(n);
    for (size_t i = 0; i < n; i++) {
        const uint32_t p = argbIn[i];
        rBuf[i] = lut[(p >> 16) & 0xFFu];
        gBuf[i] = lut[(p >> 8) & 0xFFu];
        bBuf[i] = lut[p & 0xFFu];
    }

    // Pass 2: Gentle local contrast enhancement (3x3 unsharp boost on dark/mid regions)
    for (int y = 0; y < height; y++) {
        const int ym = std::max(0, y - 1);
        const int yp = std::min(height - 1, y + 1);
        for (int x = 0; x < width; x++) {
            const int xm = std::max(0, x - 1);
            const int xp = std::min(width - 1, x + 1);
            const size_t idx = static_cast<size_t>(y) * static_cast<size_t>(width) + static_cast<size_t>(x);
            const size_t i0 = static_cast<size_t>(ym) * static_cast<size_t>(width) + static_cast<size_t>(x);
            const size_t i1 = static_cast<size_t>(yp) * static_cast<size_t>(width) + static_cast<size_t>(x);
            const size_t i2 = static_cast<size_t>(y) * static_cast<size_t>(width) + static_cast<size_t>(xm);
            const size_t i3 = static_cast<size_t>(y) * static_cast<size_t>(width) + static_cast<size_t>(xp);

            auto boostCh = [&](const std::vector<uint8_t>& ch) -> uint32_t {
                const float c = static_cast<float>(ch[idx]);
                const float avg = (static_cast<float>(ch[i0]) + static_cast<float>(ch[i1]) +
                                   static_cast<float>(ch[i2]) + static_cast<float>(ch[i3])) * 0.25f;
                const float out = c + 0.18f * (c - avg);
                return static_cast<uint32_t>(std::clamp(static_cast<int>(std::lround(out)), 0, 255));
            };
            argbOut[idx] = (argbIn[idx] & 0xFF000000u) | (boostCh(rBuf) << 16) | (boostCh(gBuf) << 8) | boostCh(bBuf);
        }
    }
}

int processRvmFrame(MatteSession* session,
                    const uint32_t* argbOriginal,
                    int width,
                    int height,
                    const RefineParams& params,
                    uint8_t* alphaOut,
                    uint32_t* argbDecontaminatedOut) noexcept {
    if (!session || !session->hasRvmModel || !argbOriginal || !alphaOut || width <= 0 || height <= 0) return -1;
    if (session->cancel.load(std::memory_order_relaxed)) return 1;

    std::lock_guard<std::mutex> lock(session->mutex);
    if (session->cancel.load(std::memory_order_relaxed)) return 1;

    const size_t n = static_cast<size_t>(width) * static_cast<size_t>(height);

    // Scene-cut detection: reset RVM recurrent hidden states on hard cuts or resolution changes
    if (session->prevWidth != width || session->prevHeight != height ||
        session->prevFrame.size() != n ||
        computeLumaMad64x36(session->prevFrame.data(), argbOriginal, width, height) > 42.0f) {
        session->resetStates();
    }

    // Optional pre-inference Low-Light Subject Boost (only on inference copy, never on final RGB)
    std::vector<uint32_t> boosted;
    const uint32_t* inferSrc = argbOriginal;
    if (params.lowLightBoost) {
        boosted.resize(n);
        applyLowLightBoost(argbOriginal, width, height, boosted.data());
        inferSrc = boosted.data();
    }

    // Pad to multiple of 32 for RVM MobileNetV3
    const int pw = ((width + 31) / 32) * 32;
    const int ph = ((height + 31) / 32) * 32;
    ncnn::Mat srcMat(pw, ph, 3);
    if (srcMat.empty()) return -2;

    for (int c = 0; c < 3; c++) {
        float* out = srcMat.channel(c);
        const int shift = 16 - 8 * c;
        for (int y = 0; y < ph; y++) {
            const int sy = std::min(y, height - 1);
            const uint32_t* row = inferSrc + static_cast<size_t>(sy) * static_cast<size_t>(width);
            float* dstRow = out + static_cast<size_t>(y) * static_cast<size_t>(pw);
            for (int x = 0; x < width; x++) {
                dstRow[x] = static_cast<float>((row[x] >> shift) & 0xFFu) * (1.0f / 255.0f);
            }
            const float edge = dstRow[width - 1];
            for (int x = width; x < pw; x++) dstRow[x] = edge;
        }
    }

    if (session->cancel.load(std::memory_order_relaxed)) return 1;

    ncnn::Mat phaMat;
    ncnn::Mat nextR1, nextR2, nextR3, nextR4;
    {
        ncnn::Extractor ex = session->createExtractor();
        const auto& inNames = session->net.input_names();
        const auto& outNames = session->net.output_names();
        const char* srcName = inNames[0];
        if (ex.input(srcName, srcMat) != 0) return -3;
        if (inNames.size() >= 5) {
            if (ex.input(inNames[1], session->r1) != 0 ||
                ex.input(inNames[2], session->r2) != 0 ||
                ex.input(inNames[3], session->r3) != 0 ||
                ex.input(inNames[4], session->r4) != 0) {
                return -3;
            }
        }
        const char* phaName = outNames.size() >= 2 ? outNames[1] : outNames[0];
        if (ex.extract(phaName, phaMat) != 0) return -3;
        if (outNames.size() >= 6) {
            if (ex.extract(outNames[2], nextR1) != 0 ||
                ex.extract(outNames[3], nextR2) != 0 ||
                ex.extract(outNames[4], nextR3) != 0 ||
                ex.extract(outNames[5], nextR4) != 0) {
                return -3;
            }
        }
    }

    if (session->blobVk && session->stagingVk) {
        session->blobVk->clear();
        session->stagingVk->clear();
    }

    if (phaMat.empty() || phaMat.w < width || phaMat.h < height) return -3;
    if (!nextR1.empty()) session->r1 = nextR1;
    if (!nextR2.empty()) session->r2 = nextR2;
    if (!nextR3.empty()) session->r3 = nextR3;
    if (!nextR4.empty()) session->r4 = nextR4;

    std::vector<float> alpha(n);
    const ncnn::Mat phaPlane = phaMat.channel(0);
    for (int y = 0; y < height; y++) {
        const float* row = phaPlane.row(y);
        for (int x = 0; x < width; x++) {
            alpha[static_cast<size_t>(y) * static_cast<size_t>(width) + static_cast<size_t>(x)] = std::clamp(row[x], 0.0f, 1.0f);
        }
    }

    // Stray background blob removal + Edge-aware Guided Filter + AE Refine Matte
    removeStrayBlobs(alpha, width, height);
    guidedFilterAlpha(argbOriginal, alpha, width, height, 4, 0.0025f);
    applyAeRefineAndDecontaminate(argbOriginal, alpha, width, height, params, alphaOut, argbDecontaminatedOut);

    session->prevWidth = width;
    session->prevHeight = height;
    session->prevFrame.assign(argbOriginal, argbOriginal + n);
    session->prevAlpha = std::move(alpha);
    return 0;
}

int processFallbackAlpha(MatteSession* session,
                         const uint32_t* argbOriginal,
                         const uint8_t* rawAlpha,
                         int width,
                         int height,
                         const RefineParams& params,
                         uint8_t* alphaOut,
                         uint32_t* argbDecontaminatedOut) noexcept {
    if (!session || !argbOriginal || !rawAlpha || !alphaOut || width <= 0 || height <= 0) return -1;
    if (session->cancel.load(std::memory_order_relaxed)) return 1;

    std::lock_guard<std::mutex> lock(session->mutex);
    const size_t n = static_cast<size_t>(width) * static_cast<size_t>(height);
    const bool sameSize = (session->prevWidth == width && session->prevHeight == height &&
                           session->prevFrame.size() == n && session->prevAlpha.size() == n);
    const bool sceneCut = !sameSize || computeLumaMad64x36(session->prevFrame.data(), argbOriginal, width, height) > 42.0f;

    std::vector<float> alpha(n);
    if (sceneCut) {
        for (size_t i = 0; i < n; i++) {
            alpha[i] = static_cast<float>(rawAlpha[i]) * (1.0f / 255.0f);
        }
    } else {
        // Motion-Aware Temporal Alpha EMA Stabilization
        for (size_t i = 0; i < n; i++) {
            const float curA = static_cast<float>(rawAlpha[i]) * (1.0f / 255.0f);
            const float prevA = session->prevAlpha[i];
            const int lDiff = std::abs(static_cast<int>(rgbLuma(argbOriginal[i])) - static_cast<int>(rgbLuma(session->prevFrame[i])));
            const float motionW = std::clamp(static_cast<float>(lDiff) * (1.0f / 28.0f), 0.35f, 0.96f);
            alpha[i] = prevA + (curA - prevA) * motionW;
        }
    }

    removeStrayBlobs(alpha, width, height);
    guidedFilterAlpha(argbOriginal, alpha, width, height, 4, 0.0025f);
    applyAeRefineAndDecontaminate(argbOriginal, alpha, width, height, params, alphaOut, argbDecontaminatedOut);

    session->prevWidth = width;
    session->prevHeight = height;
    session->prevFrame.assign(argbOriginal, argbOriginal + n);
    session->prevAlpha = std::move(alpha);
    return 0;
}

} // namespace am::rvm

namespace {

std::string jstringToStd(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

am::rvm::MatteSession* asSession(jlong handle) noexcept {
    return reinterpret_cast<am::rvm::MatteSession*>(handle);
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmOpen(JNIEnv* env, jobject, jstring param, jstring bin, jboolean useGpu) {
    const std::string paramPath = jstringToStd(env, param);
    const std::string binPath = jstringToStd(env, bin);
    am::rvm::SessionPtr ptr = am::rvm::createSession(paramPath, binPath, useGpu == JNI_TRUE, 0);
    return reinterpret_cast<jlong>(ptr.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmHasModel(JNIEnv*, jobject, jlong handle) {
    return am::rvm::isUsingRvmModel(asSession(handle)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmReset(JNIEnv*, jobject, jlong handle) {
    am::rvm::resetTemporalState(asSession(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmCancel(JNIEnv*, jobject, jlong handle) {
    am::rvm::cancelSession(asSession(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmClearCancel(JNIEnv*, jobject, jlong handle) {
    am::rvm::clearCancel(asSession(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmClose(JNIEnv*, jobject, jlong handle) {
    am::rvm::SessionDeleter{}(asSession(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmBoostLowLight(JNIEnv* env, jobject, jintArray input, jint width, jint height, jintArray output) {
    if (!input || !output || width <= 0 || height <= 0) return;
    const jsize need = width * height;
    if (env->GetArrayLength(input) < need || env->GetArrayLength(output) < need) return;
    am::rvm::JniPixels inPx(env, input);
    am::rvm::JniPixels outPx(env, output);
    if (!inPx.ptr || !outPx.ptr) return;
    am::rvm::applyLowLightBoost(inPx.ptr, width, height, outPx.ptr);
}

extern "C" JNIEXPORT jint JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmProcessFrame(JNIEnv* env,
                                                        jobject,
                                                        jlong handle,
                                                        jintArray argbOriginal,
                                                        jint width,
                                                        jint height,
                                                        jboolean lowLightBoost,
                                                        jfloat shiftEdge,
                                                        jfloat feather,
                                                        jfloat contrast,
                                                        jfloat decontaminate,
                                                        jbyteArray alphaOut,
                                                        jintArray argbOut) {
    am::rvm::MatteSession* session = asSession(handle);
    if (!session || !argbOriginal || !alphaOut || width <= 0 || height <= 0) return -1;
    const jsize need = width * height;
    if (env->GetArrayLength(argbOriginal) < need || env->GetArrayLength(alphaOut) < need) return -1;
    if (argbOut && env->GetArrayLength(argbOut) < need) return -1;

    am::rvm::JniPixels origPx(env, argbOriginal);
    am::rvm::JniBytes aBytes(env, alphaOut);
    if (!origPx.ptr || !aBytes.ptr) return -2;

    uint32_t* outPtr = nullptr;
    am::rvm::JniPixels outPx(env, argbOut);
    if (argbOut) {
        if (!outPx.ptr) return -2;
        outPtr = outPx.ptr;
    }

    am::rvm::RefineParams params;
    params.lowLightBoost = lowLightBoost == JNI_TRUE;
    params.shiftEdge = shiftEdge;
    params.feather = feather;
    params.contrast = contrast;
    params.decontaminate = decontaminate;
    return am::rvm::processRvmFrame(session, origPx.ptr, width, height, params, aBytes.ptr, outPtr);
}

extern "C" JNIEXPORT jint JNICALL
Java_app_absentmotion_ai_AiNative_nativeRvmRefineFallback(JNIEnv* env,
                                                          jobject,
                                                          jlong handle,
                                                          jintArray argbOriginal,
                                                          jbyteArray rawAlpha,
                                                          jint width,
                                                          jint height,
                                                          jfloat shiftEdge,
                                                          jfloat feather,
                                                          jfloat contrast,
                                                          jfloat decontaminate,
                                                          jbyteArray alphaOut,
                                                          jintArray argbOut) {
    am::rvm::MatteSession* session = asSession(handle);
    if (!session || !argbOriginal || !rawAlpha || !alphaOut || width <= 0 || height <= 0) return -1;
    const jsize need = width * height;
    if (env->GetArrayLength(argbOriginal) < need || env->GetArrayLength(rawAlpha) < need || env->GetArrayLength(alphaOut) < need) return -1;
    if (argbOut && env->GetArrayLength(argbOut) < need) return -1;

    am::rvm::JniPixels origPx(env, argbOriginal);
    am::rvm::JniBytes rawBytes(env, rawAlpha);
    am::rvm::JniBytes aBytes(env, alphaOut);
    if (!origPx.ptr || !rawBytes.ptr || !aBytes.ptr) return -2;

    uint32_t* outPtr = nullptr;
    am::rvm::JniPixels outPx(env, argbOut);
    if (argbOut) {
        if (!outPx.ptr) return -2;
        outPtr = outPx.ptr;
    }

    am::rvm::RefineParams params;
    params.lowLightBoost = false;
    params.shiftEdge = shiftEdge;
    params.feather = feather;
    params.contrast = contrast;
    params.decontaminate = decontaminate;
    return am::rvm::processFallbackAlpha(session, origPx.ptr, rawBytes.ptr, width, height, params, aBytes.ptr, outPtr);
}
