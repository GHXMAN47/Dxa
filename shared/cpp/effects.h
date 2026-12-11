#pragma once

#include "scene.h"
#include "nova_gl_renderer.h"
#include "include/core/SkMatrix.h"
#include "include/core/SkRect.h"
#include "include/effects/SkRuntimeEffect.h"
#include <cstdint>
#include <functional>
#include <list>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <tuple>
#include <vector>

class SkImage;
class SkImageFilter;

namespace am {

struct Palette;

using Grab = std::function<bool(int, int, const std::function<void(SkCanvas*)>&, std::vector<uint8_t>*)>;
using Upload = std::function<sk_sp<SkImage>(const sk_sp<SkImage>&)>;

class EffectRuntime {
public:
    std::string load(const std::string& xml);
    bool active(const Layer& layer) const;
    bool lifted(const Layer& layer) const;
    bool spills(const Layer& layer, double timeMs) const;
    bool wraps(const Layer& layer) const;
    bool behind(const Layer& layer) const;
    bool steady(const Layer& layer, float from, float to) const;
    bool grabs(const std::vector<Layer>& layers) const;
    bool turnCorners(const Layer& layer, double timeMs, SkPoint corners[4]) const;
    bool draw(SkCanvas* canvas, const Scene& scene, const Layer& layer, double timeMs, const SkRect& area, const SkMatrix& placed,
              const std::function<void(SkCanvas*)>& source, const std::function<void(SkCanvas*)>& below, const Grab& grab = nullptr,
              const Upload& upload = nullptr, float sourceInset = 0, uint32_t mediaId = 0, bool interactivePreview = false,
              float previewProxyScale = 1.0f) const;
    void forgetHeld();

private:
    struct Held {
        double at = 0;
        SkMatrix matrix;
        SkIRect taken = SkIRect::MakeEmpty(), subset = SkIRect::MakeEmpty();
        sk_sp<SkImage> image;
    };
    struct EffectCacheKey {
        uintptr_t context = 0;
        int64_t layerId = 0;
        int width = 0;
        int height = 0;
        uint32_t mediaId = 0;
        uint64_t paramsHash = 0;
        double timedMs = 0.0;
        float proxyScale = 1.0f;
        bool operator==(const EffectCacheKey& o) const = default;
    };
    struct EffectCacheEntry {
        EffectCacheKey key;
        sk_sp<SkImage> image;
    };
    struct Stage {
        sk_sp<SkRuntimeEffect> shader;
        std::string target;
        float downsample = 1.0f;
    };
    struct Definition {
        sk_sp<SkRuntimeEffect> shader;
        std::vector<Stage> stages;
        std::vector<nova_gl::PassConfig> novaPasses;
        std::string iterParam;
        int iterFixed = 1;
        std::string padExpr;
        std::map<std::string, std::string> paramMap;
        std::vector<std::string> paramOrder;
        bool blurred = false;
        bool brightPass = false;
        bool plainBlur = false;
        bool wide = false;
        bool backdrop = false;
        bool below = false;
        bool extent = false;
        bool pointwise = false;
        bool timed = false;
        bool palette = false;
        bool matrix = false;
        bool glyphs = false;
        std::map<std::string, Anim> defaults;
        std::map<std::string, std::string> texts;
        std::set<std::string> colorParams;
        bool hasShader() const { return shader != nullptr || !stages.empty() || !novaPasses.empty(); }
    };
    const Definition* find(const std::string& id) const;
    int liftAt(const Layer& layer) const;
    bool needs(const Layer& layer, bool Definition::*input) const;
    int method(const LayerEffect& e, const Definition* d, float t) const;
    std::shared_ptr<const Palette> palette(const LayerEffect& e, const Definition* d, float t) const;
    int diffusing(const Layer& layer, int lift, float t) const;
    bool mayDiffuse(const LayerEffect& e, const Definition* d) const;
    sk_sp<SkImageFilter> chain(const Scene& scene, const Layer& layer, double timeMs, const SkRect& area, const SkRect& seen,
                               const SkRect& drawn, const SkMatrix& placed, sk_sp<SkImageFilter> content, sk_sp<SkImageFilter> below,
                               int before = -1, int from = -1, const SkRect* window = nullptr, float sourceInset = 0,
                               bool interactivePreview = false, float previewProxyScale = 1.0f) const;
    bool reaches(const Layer& layer) const;
    float padOf(const Layer& layer, float t) const;
    sk_sp<SkImage> held(SkCanvas* canvas, const Scene& scene, const Layer& layer, double timeMs, const SkRect& bounds, SkIRect* taken,
                        SkIRect* subset, SkMatrix* fromDevice) const;
    static constexpr size_t kMaxEffectCacheEntries = 12;
    std::map<std::string, Definition> fDefinitions;
    mutable std::mutex fHeldLock;
    mutable std::map<std::tuple<int64_t, int, int>, Held> fHeld;
    mutable std::mutex fCacheLock;
    mutable std::list<EffectCacheEntry> fEffectCache;
};

}
