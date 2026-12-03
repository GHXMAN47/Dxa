#include "rife_boost.h"
#include "scene_cut.h"

#include <jni.h>
#include <pthread.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstring>
#include <mutex>
#include <new>
#include <vector>

#include "cpu.h"
#include "gpu.h"
#include "layer.h"
#include "net.h"

namespace am::rife {
namespace {

std::once_flag gVulkanOnce;
int gVulkanGpuIndex = -1;

int defaultGpuIndex() noexcept {
    std::call_once(gVulkanOnce, [] {
        if (ncnn::create_gpu_instance() != 0 || ncnn::get_gpu_count() <= 0) return;
        gVulkanGpuIndex = ncnn::get_default_gpu_index();
    });
    return gVulkanGpuIndex;
}

template <typename Fn>
void parallelBands(int total, int maxThreads, const Fn& fn) noexcept {
    const int split = std::clamp(std::min(maxThreads, total / 8), 1, 8);
    if (split <= 1) {
        fn(0, total);
        return;
    }
    struct Band {
        const Fn* work;
        int from;
        int to;
    };
    std::vector<Band> bands;
    bands.reserve(static_cast<size_t>(split));
    for (int k = 0; k < split; k++) {
        bands.push_back({&fn, total * k / split, total * (k + 1) / split});
    }
    std::vector<pthread_t> workers;
    workers.reserve(static_cast<size_t>(split - 1));
    for (int k = 1; k < split; k++) {
        pthread_t worker{};
        const auto entry = [](void* arg) -> void* {
            const auto* b = static_cast<const Band*>(arg);
            (*b->work)(b->from, b->to);
            return nullptr;
        };
        if (pthread_create(&worker, nullptr, entry, &bands[static_cast<size_t>(k)]) == 0) {
            workers.push_back(worker);
        } else {
            fn(bands[static_cast<size_t>(k)].from, bands[static_cast<size_t>(k)].to);
        }
    }
    fn(bands[0].from, bands[0].to);
    for (pthread_t w : workers) pthread_join(w, nullptr);
}

// Custom NCNN layer "rife.Warp": fast multi-threaded CPU bilinear warping of bottom_blobs[0]
// by 2-channel flow bottom_blobs[1] with border clamp. support_vulkan = false allows heavy
// Conv/ResNet layers to execute on Vulkan GPU while Warp runs cleanly on CPU.
class RifeBoostWarp final : public ncnn::Layer {
public:
    RifeBoostWarp() {
        one_blob_only = false;
        support_vulkan = false;
    }

    int forward(const std::vector<ncnn::Mat>& bottom_blobs,
                std::vector<ncnn::Mat>& top_blobs,
                const ncnn::Option& opt) const override {
        if (bottom_blobs.size() < 2 || top_blobs.empty()) return -100;
        const ncnn::Mat& img = bottom_blobs[0];
        const ncnn::Mat& flow = bottom_blobs[1];
        if (img.empty() || flow.empty() || flow.c < 2) return -100;

        const int w = img.w;
        const int h = img.h;
        const int channels = img.c;
        ncnn::Mat& top = top_blobs[0];
        top.create(w, h, channels, 4u, opt.blob_allocator);
        if (top.empty()) return -100;

        const float* fxPtr = flow.channel(0);
        const float* fyPtr = flow.channel(1);
        const int maxX = w - 1;
        const int maxY = h - 1;

        const auto warpChannels = [&](int qFrom, int qTo) {
            for (int q = qFrom; q < qTo; q++) {
                const ncnn::Mat src = img.channel(q);
                float* out = top.channel(q);
                for (int y = 0; y < h; y++) {
                    const int rowOff = y * w;
                    for (int x = 0; x < w; x++) {
                        const int idx = rowOff + x;
                        const float sx = static_cast<float>(x) + fxPtr[idx];
                        const float sy = static_cast<float>(y) + fyPtr[idx];

                        const int x0 = static_cast<int>(std::floor(sx));
                        const int y0 = static_cast<int>(std::floor(sy));
                        const float a = sx - static_cast<float>(x0);
                        const float b = sy - static_cast<float>(y0);

                        const int xa = std::clamp(x0, 0, maxX);
                        const int xb = std::clamp(x0 + 1, 0, maxX);
                        const int ya = std::clamp(y0, 0, maxY);
                        const int yb = std::clamp(y0 + 1, 0, maxY);

                        const float* r0 = src.row(ya);
                        const float* r1 = src.row(yb);
                        const float v0 = r0[xa] * (1.0f - a) + r0[xb] * a;
                        const float v1 = r1[xa] * (1.0f - a) + r1[xb] * a;
                        out[idx] = v0 * (1.0f - b) + v1 * b;
                    }
                }
            }
        };

        parallelBands(channels, std::max(1, opt.num_threads), warpChannels);
        return 0;
    }
};

ncnn::Layer* createRifeBoostWarp(void*) {
    return new (std::nothrow) RifeBoostWarp();
}

inline float channel01(uint32_t argb, int shift) noexcept {
    return static_cast<float>((argb >> shift) & 0xFFu) * (1.0f / 255.0f);
}

inline uint32_t clampByte(float v) noexcept {
    const int iv = static_cast<int>(std::lround(v * 255.0f));
    return static_cast<uint32_t>(std::clamp(iv, 0, 255));
}

void fillPaddedRgb(ncnn::Mat& dst, const uint32_t* argb, int width, int height, int pw, int ph, int threads) noexcept {
    parallelBands(ph, threads, [&](int yFrom, int yTo) {
        for (int c = 0; c < 3; c++) {
            float* out = dst.channel(c);
            const int shift = 16 - 8 * c;
            for (int y = yFrom; y < yTo; y++) {
                const int sy = std::min(y, height - 1);
                const uint32_t* row = argb + static_cast<size_t>(sy) * static_cast<size_t>(width);
                float* dstRow = out + static_cast<size_t>(y) * static_cast<size_t>(pw);
                for (int x = 0; x < width; x++) {
                    dstRow[x] = channel01(row[x], shift);
                }
                const float edge = dstRow[width - 1];
                for (int x = width; x < pw; x++) {
                    dstRow[x] = edge;
                }
            }
        }
    });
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

} // namespace

struct Engine {
    ncnn::Net net;
    ncnn::VkAllocator* blobVk = nullptr;
    ncnn::VkAllocator* stagingVk = nullptr;
    std::mutex inferMutex;
    std::atomic<bool> cancel{false};
    bool vulkan = false;
    int threads = 4;

    // Reusable input/timestep/output buffers to avoid per-frame heap churn.
    int cachedPw = 0;
    int cachedPh = 0;
    ncnn::Mat in0;
    ncnn::Mat in1;
    ncnn::Mat timestep;
    ncnn::Mat outMat;

    ~Engine() {
        net.clear();
        delete blobVk;
        delete stagingVk;
    }

    bool ensureBuffers(int pw, int ph) noexcept {
        if (cachedPw == pw && cachedPh == ph && !in0.empty() && !in1.empty() && !timestep.empty()) {
            return true;
        }
        in0.create(pw, ph, 3);
        in1.create(pw, ph, 3);
        timestep.create(pw, ph, 1);
        if (in0.empty() || in1.empty() || timestep.empty()) {
            cachedPw = 0;
            cachedPh = 0;
            return false;
        }
        cachedPw = pw;
        cachedPh = ph;
        return true;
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

void EngineDeleter::operator()(Engine* engine) const noexcept {
    delete engine;
}

EnginePtr createEngine(const std::string& paramPath, const std::string& binPath, bool useVulkan, int numThreads) noexcept {
    EnginePtr engine(new (std::nothrow) Engine());
    if (!engine) return nullptr;

    const int totalCores = ncnn::get_cpu_count();
    const int bigCores = ncnn::get_big_cpu_count();
    const int coresForCap = totalCores > 0 ? totalCores : (bigCores > 0 ? bigCores : 3);
    const int bgCap = std::clamp(coresForCap / 3, 1, 2);
    engine->threads = numThreads > 0 ? std::clamp(numThreads, 1, 4) : bgCap;
    ncnn::Option& opt = engine->net.opt;
    opt.num_threads = engine->threads;
    opt.use_fp16_packed = true;
    opt.use_fp16_storage = true;
    opt.use_fp16_arithmetic = true;
    opt.use_packing_layout = true;
    opt.use_local_pool_allocator = true;

    const int gpuIdx = useVulkan ? defaultGpuIndex() : -1;
    opt.use_vulkan_compute = gpuIdx >= 0;
    if (gpuIdx >= 0) {
        engine->net.set_vulkan_device(gpuIdx);
        engine->blobVk = new (std::nothrow) ncnn::VkBlobAllocator(engine->net.vulkan_device());
        engine->stagingVk = new (std::nothrow) ncnn::VkStagingAllocator(engine->net.vulkan_device());
        if (!engine->blobVk || !engine->stagingVk) return nullptr;
        engine->vulkan = true;
    }

    engine->net.register_custom_layer("rife.Warp", createRifeBoostWarp);
    if (engine->net.load_param(paramPath.c_str()) != 0) return nullptr;
    if (engine->net.load_model(binPath.c_str()) != 0) return nullptr;
    if (engine->net.input_names().size() < 3 || engine->net.output_names().empty()) return nullptr;
    return engine;
}

bool isUsingVulkan(const Engine* engine) noexcept {
    return engine && engine->vulkan;
}

void cancelEngine(Engine* engine) noexcept {
    if (engine) engine->cancel.store(true, std::memory_order_relaxed);
}

void clearCancel(Engine* engine) noexcept {
    if (engine) engine->cancel.store(false, std::memory_order_relaxed);
}

namespace {

constexpr int kGridW = 64;
constexpr int kGridH = 36;
constexpr int kGridN = kGridW * kGridH;

void downsampleArgbLuma64x36(const uint32_t* argbA,
                              const uint32_t* argbB,
                              int width,
                              int height,
                              std::array<uint8_t, kGridN>& lumaA,
                              std::array<uint8_t, kGridN>& lumaB) noexcept {
    std::array<int, kGridW + 1> xs{};
    std::array<int, kGridH + 1> ys{};
    for (int i = 0; i <= kGridW; i++) xs[static_cast<size_t>(i)] = static_cast<int>(static_cast<int64_t>(i) * width / kGridW);
    for (int i = 0; i <= kGridH; i++) ys[static_cast<size_t>(i)] = static_cast<int>(static_cast<int64_t>(i) * height / kGridH);

    for (int gy = 0; gy < kGridH; gy++) {
        const int y0 = ys[static_cast<size_t>(gy)];
        const int y1 = std::max(ys[static_cast<size_t>(gy + 1)], y0 + 1);
        for (int gx = 0; gx < kGridW; gx++) {
            const int x0 = xs[static_cast<size_t>(gx)];
            const int x1 = std::max(xs[static_cast<size_t>(gx + 1)], x0 + 1);
            uint64_t sumA = 0;
            uint64_t sumB = 0;
            for (int sy = y0; sy < y1; sy++) {
                const size_t rowOff = static_cast<size_t>(sy) * static_cast<size_t>(width);
                for (int sx = x0; sx < x1; sx++) {
                    const uint32_t pa = argbA[rowOff + static_cast<size_t>(sx)];
                    const uint32_t pb = argbB[rowOff + static_cast<size_t>(sx)];
                    // Fast integer BT.601 luma in [0, 255 * 256]
                    sumA += ((pa >> 16) & 0xFFu) * 77u + ((pa >> 8) & 0xFFu) * 150u + (pa & 0xFFu) * 29u;
                    sumB += ((pb >> 16) & 0xFFu) * 77u + ((pb >> 8) & 0xFFu) * 150u + (pb & 0xFFu) * 29u;
                }
            }
            const uint64_t denom = static_cast<uint64_t>((x1 - x0) * (y1 - y0)) * 256ull;
            const size_t idx = static_cast<size_t>(gy * kGridW + gx);
            lumaA[idx] = static_cast<uint8_t>(std::min<uint64_t>(255ull, sumA / denom));
            lumaB[idx] = static_cast<uint8_t>(std::min<uint64_t>(255ull, sumB / denom));
        }
    }
}

} // namespace

float computeLumaMad64x36(const uint32_t* argbA, const uint32_t* argbB, int width, int height) noexcept {
    if (!argbA || !argbB || width <= 0 || height <= 0) return 0.0f;
    std::array<uint8_t, kGridN> lumaA{};
    std::array<uint8_t, kGridN> lumaB{};
    downsampleArgbLuma64x36(argbA, argbB, width, height, lumaA, lumaB);
    double totalAbsDiff = 0.0;
    for (int i = 0; i < kGridN; i++) {
        totalAbsDiff += static_cast<double>(std::abs(static_cast<int>(lumaA[static_cast<size_t>(i)]) - static_cast<int>(lumaB[static_cast<size_t>(i)])));
    }
    return static_cast<float>(totalAbsDiff / static_cast<double>(kGridN));
}

bool isSceneCut64x36Luma(const uint8_t* lumaA, const uint8_t* lumaB) noexcept {
    return am::scenecut::isSceneCut64x36Luma(lumaA, lumaB);
}

bool isSceneCutArgb(const uint32_t* argbA, const uint32_t* argbB, int width, int height) noexcept {
    if (!argbA || !argbB || width <= 0 || height <= 0) return false;
    std::array<uint8_t, kGridN> lumaA{};
    std::array<uint8_t, kGridN> lumaB{};
    downsampleArgbLuma64x36(argbA, argbB, width, height, lumaA, lumaB);
    return am::scenecut::isSceneCut64x36Luma(lumaA.data(), lumaB.data());
}

bool isSceneCutRgba64x36(const uint8_t* rgbaA, const uint8_t* rgbaB) noexcept {
    return am::scenecut::isSceneCutRgba64x36(rgbaA, rgbaB);
}

int interpolateFrame(Engine* engine,
                     const uint32_t* argbA,
                     const uint32_t* argbB,
                     int width,
                     int height,
                     float t,
                     float motionBlurAmount,
                     uint32_t* argbOut) noexcept {
    if (!engine || !argbA || !argbB || !argbOut || width <= 0 || height <= 0) return -1;
    if (engine->cancel.load(std::memory_order_relaxed)) return 1;

    // Skip RIFE inference completely on exact original source timestamps.
    if (t <= 0.01f) {
        std::memcpy(argbOut, argbA, static_cast<size_t>(width) * static_cast<size_t>(height) * sizeof(uint32_t));
        return 0;
    }
    if (t >= 0.99f) {
        std::memcpy(argbOut, argbB, static_cast<size_t>(width) * static_cast<size_t>(height) * sizeof(uint32_t));
        return 0;
    }

    std::lock_guard<std::mutex> lock(engine->inferMutex);
    if (engine->cancel.load(std::memory_order_relaxed)) return 1;

    const int pw = ((width + 31) / 32) * 32;
    const int ph = ((height + 31) / 32) * 32;
    if (!engine->ensureBuffers(pw, ph)) return -2;

    fillPaddedRgb(engine->in0, argbA, width, height, pw, ph, engine->threads);
    fillPaddedRgb(engine->in1, argbB, width, height, pw, ph, engine->threads);
    engine->timestep.fill(std::clamp(t, 0.01f, 0.99f));

    if (engine->cancel.load(std::memory_order_relaxed)) return 1;

    {
        ncnn::Extractor ex = engine->createExtractor();
        const char* in0Name = engine->net.input_names()[0];
        const char* in1Name = engine->net.input_names()[1];
        const char* in2Name = engine->net.input_names()[2];
        const char* outName = engine->net.output_names()[0];
        if (ex.input(in0Name, engine->in0) != 0 ||
            ex.input(in1Name, engine->in1) != 0 ||
            ex.input(in2Name, engine->timestep) != 0 ||
            ex.extract(outName, engine->outMat) != 0) {
            if (engine->blobVk && engine->stagingVk) {
                engine->blobVk->clear();
                engine->stagingVk->clear();
            }
            return -3;
        }
    }

    if (engine->blobVk && engine->stagingVk) {
        engine->blobVk->clear();
        engine->stagingVk->clear();
    }

    if (engine->outMat.empty() || engine->outMat.w < width || engine->outMat.h < height || engine->outMat.c < 3) return -3;
    if (engine->cancel.load(std::memory_order_relaxed)) return 1;

    const ncnn::Mat rPlane = engine->outMat.channel(0);
    const ncnn::Mat gPlane = engine->outMat.channel(1);
    const ncnn::Mat bPlane = engine->outMat.channel(2);
    const float blurK = std::clamp(motionBlurAmount, 0.0f, 1.0f) * 0.25f;

    const auto writeRows = [&](int yFrom, int yTo) {
        for (int y = yFrom; y < yTo; y++) {
            const float* rRow = rPlane.row(y);
            const float* gRow = gPlane.row(y);
            const float* bRow = bPlane.row(y);
            const size_t off = static_cast<size_t>(y) * static_cast<size_t>(width);
            if (blurK <= 0.0001f) {
                for (int x = 0; x < width; x++) {
                    argbOut[off + static_cast<size_t>(x)] = 0xFF000000u |
                        (clampByte(rRow[x]) << 16) |
                        (clampByte(gRow[x]) << 8) |
                        clampByte(bRow[x]);
                }
            } else {
                const float keep = 1.0f - blurK;
                const float halfBlur = blurK * 0.5f;
                for (int x = 0; x < width; x++) {
                    const size_t idx = off + static_cast<size_t>(x);
                    const uint32_t pa = argbA[idx];
                    const uint32_t pb = argbB[idx];
                    const float ra = channel01(pa, 16), ga = channel01(pa, 8), ba = channel01(pa, 0);
                    const float rb = channel01(pb, 16), gb = channel01(pb, 8), bb = channel01(pb, 0);
                    const float r = rRow[x] * keep + (ra + rb) * halfBlur;
                    const float g = gRow[x] * keep + (ga + gb) * halfBlur;
                    const float b = bRow[x] * keep + (ba + bb) * halfBlur;
                    argbOut[idx] = 0xFF000000u |
                        (clampByte(r) << 16) |
                        (clampByte(g) << 8) |
                        clampByte(b);
                }
            }
        }
    };

    parallelBands(height, engine->threads, writeRows);
    return 0;
}

} // namespace am::rife

namespace {

std::string jstringToStd(JNIEnv* env, jstring value) {
    if (!value) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}

am::rife::Engine* asEngine(jlong handle) noexcept {
    return reinterpret_cast<am::rife::Engine*>(handle);
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeOpen(JNIEnv* env, jobject, jstring param, jstring bin, jboolean useGpu, jint maxThreads) {
    const std::string paramPath = jstringToStd(env, param);
    const std::string binPath = jstringToStd(env, bin);
    am::rife::EnginePtr ptr = am::rife::createEngine(paramPath, binPath, useGpu == JNI_TRUE, static_cast<int>(maxThreads));
    return reinterpret_cast<jlong>(ptr.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeOnGpu(JNIEnv*, jobject, jlong handle) {
    return am::rife::isUsingVulkan(asEngine(handle)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeCancel(JNIEnv*, jobject, jlong handle) {
    am::rife::cancelEngine(asEngine(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeClearCancel(JNIEnv*, jobject, jlong handle) {
    am::rife::clearCancel(asEngine(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeClose(JNIEnv*, jobject, jlong handle) {
    am::rife::EngineDeleter{}(asEngine(handle));
}

extern "C" JNIEXPORT jfloat JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeMad(JNIEnv* env, jobject, jintArray first, jintArray second, jint width, jint height) {
    if (width <= 0 || height <= 0) return 0.0f;
    const jsize need = width * height;
    if (!first || !second || env->GetArrayLength(first) < need || env->GetArrayLength(second) < need) return 0.0f;
    am::rife::JniPixels a(env, first);
    am::rife::JniPixels b(env, second);
    if (!a.ptr || !b.ptr) return 0.0f;
    return am::rife::computeLumaMad64x36(a.ptr, b.ptr, width, height);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeIsSceneCut(JNIEnv* env, jobject, jintArray first, jintArray second, jint width, jint height) {
    if (width <= 0 || height <= 0) return JNI_FALSE;
    const jsize need = width * height;
    if (!first || !second || env->GetArrayLength(first) < need || env->GetArrayLength(second) < need) return JNI_FALSE;
    am::rife::JniPixels a(env, first);
    am::rife::JniPixels b(env, second);
    if (!a.ptr || !b.ptr) return JNI_FALSE;
    return am::rife::isSceneCutArgb(a.ptr, b.ptr, width, height) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_app_absentmotion_ai_AiNative_nativeRifeInterpolate(JNIEnv* env,
                                                        jobject,
                                                        jlong handle,
                                                        jintArray first,
                                                        jintArray second,
                                                        jint width,
                                                        jint height,
                                                        jfloat t,
                                                        jfloat motionBlur,
                                                        jintArray output) {
    am::rife::Engine* engine = asEngine(handle);
    if (!engine || width <= 0 || height <= 0) return -1;
    const jsize need = width * height;
    if (!first || !second || !output ||
        env->GetArrayLength(first) < need ||
        env->GetArrayLength(second) < need ||
        env->GetArrayLength(output) < need) {
        return -1;
    }
    am::rife::JniPixels a(env, first);
    am::rife::JniPixels b(env, second);
    am::rife::JniPixels out(env, output);
    if (!a.ptr || !b.ptr || !out.ptr) return -2;
    return am::rife::interpolateFrame(engine, a.ptr, b.ptr, width, height, t, motionBlur, out.ptr);
}
