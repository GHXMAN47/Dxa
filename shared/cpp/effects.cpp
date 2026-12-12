#include "effects.h"
#include "depth.h"
#include "gl_effects.h"
#include "platform_log.h"

#include "particles.h"
#include "pieces3d.h"
#include "text.h"
#include "textanim.h"
#include "warp.h"
#include "xml.h"
#include "include/core/SkBBHFactory.h"
#include "include/core/SkCanvas.h"
#include "include/core/SkColorFilter.h"
#include "include/core/SkColorSpace.h"
#include "include/core/SkData.h"
#include "include/core/SkFont.h"
#include "include/core/SkFontMetrics.h"
#include "include/core/SkImage.h"
#include "include/core/SkM44.h"
#include "include/core/SkPaint.h"
#include "include/core/SkPicture.h"
#include "include/core/SkPictureRecorder.h"
#include "include/core/SkSurface.h"
#include "include/core/SkTypeface.h"
#include "include/effects/SkImageFilters.h"
#include "include/gpu/ganesh/GrDirectContext.h"
#include "include/gpu/ganesh/SkSurfaceGanesh.h"
#include "src/core/SkCanvasPriv.h"
#include "src/core/SkDevice.h"
#include "src/core/SkSpecialImage.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <atomic>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstring>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <optional>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace am {
namespace {

const char* const kLift = "absent.backdrop";

const char* const kPuppet = "absent.puppet";

bool BuiltIn(const std::string& id) {
    return id == "absent.blur" || id == "absent.boxblur" || id == "absent.gaussianblur" || id == "absent.glow" || id == "absent.smear" || id == "absent.outline" || id == kLift || id == kPuppet;
}

bool TilesLayer(const std::string& id) {
    return id == "absent.tiles" || id == "absent.tile" || id == "absent.tileshift" || id == "absent.tilerotate" || id == "absent.hexagontiling" ||
           id == "absent.hexagontileshift" || id == "absent.hexagontilerotate";
}

bool WrapsLayer(const std::string& id) { return TilesLayer(id) || id == "absent.mirror" || id == "absent.kaleidoscope" || id == "absent.offset"; }

constexpr float kGlowScanSmoothing = 0.0802f;
constexpr float kGlowScanSharp = 0.92f;
constexpr float kDarkGlowSpread = 0.14f;

bool KeepsEdges(const std::string& id) {
    return id == "absent.pixelate" || id == "absent.mosaic" || id == "absent.pixeltiles" || id == "absent.ascii" || id == "absent.halftone" ||
           id == "absent.tileshift" || id == "absent.tilerotate" || id == "absent.hexagontileshift" || id == "absent.hexagontilerotate";
}

const float kWrapPixels = 4096;

SkRect Budgeted(const SkRect& wanted, const SkRect& local, const SkMatrix& matrix, float pixels) {
    const float scale = matrix.hasPerspective() ? 1.0f : matrix.getMaxScale();
    const float limit = pixels / (std::isfinite(scale) && scale > 0 ? scale : 1.0f);
    if (wanted.width() <= limit && wanted.height() <= limit) return wanted;
    SkRect window = local.makeOutset(std::max(0.0f, (limit - local.width()) / 2), std::max(0.0f, (limit - local.height()) / 2));
    return window.intersect(wanted) ? window : SkRect::MakeEmpty();
}

const char* const kPuppetShader = R"(
uniform shader image;
uniform float3x3 toLocal;
uniform float3x3 fromLocal;
uniform float4 pins[32];
uniform float4 similar;
uniform float count;
uniform float power;
half4 main(float2 xy) {
    float3 h = toLocal * float3(xy, 1.0);
    if (abs(h.z) < 0.000001) return half4(0);
    float2 v = h.xy / h.z;
    float2 s = float2(similar.x * v.x - similar.y * v.y, similar.y * v.x + similar.x * v.y) + similar.zw;
    for (int i = 0; i < 32; i++) {
        if (float(i) >= count) break;
        float2 d = pins[i].xy - v;
        float r = dot(d, d);
        s += pins[i].zw * (power == 0.75 ? sqrt(r * sqrt(r)) : pow(r, power));
    }
    float3 o = fromLocal * float3(s, 1.0);
    if (abs(o.z) < 0.000001) return half4(0);
    return image.eval(o.xy / o.z);
}
)";

float Value(const LayerEffect& e, const std::map<std::string, Anim>* defaults, const std::string& name, int i, float t, float fallback);

bool IsIdentityEffect(const LayerEffect& e, const std::map<std::string, Anim>* defaults, float t) {
    const auto val = [&](const char* name, float fallback) {
        return Value(e, defaults, name, 0, t, fallback);
    };
    if (e.id == "absent.huesaturationae") {
        return std::abs(val("masterHue", 0.0f)) < 1e-4f &&
               std::abs(val("masterSaturation", 0.0f)) < 1e-4f &&
               std::abs(val("masterLightness", 0.0f)) < 1e-4f &&
               val("colorize", 0.0f) < 0.5f;
    }
    if (e.id == "absent.mblookscolorista") {
        return val("strength", 100.0f) <= 0.001f;
    }
    if (e.id == "absent.mblookshuesaturation") {
        return std::abs(val("hue", 0.0f)) < 1e-4f &&
               std::abs(val("saturation", 100.0f) - 100.0f) < 1e-3f;
    }
    if (e.id == "absent.mblooksedgesoftness") {
        return val("blurSize", 0.0f) <= 0.001f;
    }
    if (e.id == "absent.mblookshazeflare") {
        return std::abs(val("tintRed", 1.0f)) <= 0.0001f &&
               std::abs(val("tintGreen", 0.7f)) <= 0.0001f &&
               std::abs(val("tintBlue", 0.5f)) <= 0.0001f &&
               val("matteBoxShade", 75.0f) <= 0.0001f;
    }
    if (e.id == "absent.unsharpmaskae") {
        return val("amount", 1.0f) <= 0.001f;
    }
    if (e.id == "absent.ssharpen") {
        return val("sharpenAmp", 1.0f) <= 0.001f;
    }
    if (e.id == "absent.sglow") {
        return val("brightness", 2.0f) <= 0.001f && val("show", 0.0f) < 0.5f;
    }
    if (e.id == "absent.exposure") {
        return std::abs(val("stops", 0.7f)) < 1e-4f &&
               std::abs(val("offset", 0.0f)) < 1e-4f &&
               std::abs(val("gamma", 1.0f) - 1.0f) < 1e-4f;
    }
    if (e.id == "absent.blur" || e.id == "absent.boxblur" || e.id == "absent.gaussianblur") {
        return val("blur", 0.0f) <= 0.001f;
    }
    return false;
}

float PuppetNumber(const LayerEffect& e, const std::string& name, float t, float fallback, float low, float high) {
    const Property* p = e.prop(name.c_str());
    const float v = p ? p->anim.get(0, t, fallback) : fallback;
    return std::isfinite(v) ? std::clamp(v, low, high) : fallback;
}

std::vector<warp::Pin> PuppetPins(const LayerEffect& e, float t, double timeMs) {
    const bool sway = PuppetNumber(e, "sway", t, 0, 0, 1) >= 0.5f;
    const float amount = PuppetNumber(e, "swayAmount", t, 15, 0, 500);
    const float speed = PuppetNumber(e, "swaySpeed", t, 1, 0, 10);
    const float angle = PuppetNumber(e, "swayAngle", t, 0, -3600, 3600) * 0.01745329252f;
    const float seed = PuppetNumber(e, "swaySeed", t, 0, 0, 1000);
    const bool random = PuppetNumber(e, "swayDirection", t, 0, 0, 1) >= 0.5f;
    const bool selected = PuppetNumber(e, "swayPins", t, 0, 0, 1) >= 0.5f;
    std::vector<warp::Pin> pins;
    for (const Property& p : e.props) {
        if (p.name.size() < 4 || p.name.size() > 12 || p.name.compare(0, 3, "pin") != 0 || p.name[3] == '0' ||
            !std::all_of(p.name.begin() + 3, p.name.end(), [](char c) { return c >= '0' && c <= '9'; })) continue;
        const Property* r = e.prop(("rest" + p.name.substr(3)).c_str());
        if (!r) continue;
        warp::Pin pin{p.anim.get(0, t, NAN), p.anim.get(1, t, NAN), r->anim.get(0, t, NAN), r->anim.get(1, t, NAN)};
        if (!std::isfinite(pin.x) || !std::isfinite(pin.y) || !std::isfinite(pin.restX) || !std::isfinite(pin.restY)) continue;
        const std::string number = p.name.substr(3);
        pin.mode = (int)std::lround(PuppetNumber(e, "pinMode" + number, t, 0, 0, 2));
        pin.rotation = PuppetNumber(e, "pinRotation" + number, t, 0, -3600, 3600);
        pin.scale = PuppetNumber(e, "pinScale" + number, t, 1, 0.05f, 10);
        if (pin.mode == 2) { pin.x = pin.restX; pin.y = pin.restY; }
        if (pin.mode != 2 && sway && amount > 0 && (!selected || PuppetNumber(e, "swayPin" + number, t, 0, 0, 1) >= 0.5f)) {
            const unsigned id = (unsigned)std::strtoul(number.c_str(), nullptr, 10);
            const double phase = std::fmod((std::isfinite(timeMs) ? timeMs : 0.0) * 0.001 * speed, 100000.0) * 6.283185307179586 + id * 2.3999632297 + seed;
            const double direction = random ? id * 2.3999632297 + seed * 0.6180339887 : angle;
            const float d = amount * (float)std::sin(phase);
            pin.x += d * (float)std::cos(direction);
            pin.y += d * (float)std::sin(direction);
        }
        pins.push_back(pin);
        if ((int)pins.size() == warp::kMaxPins) break;
    }
    return pins;
}

bool Bent(const Layer& layer, float t, double timeMs) {
    return std::any_of(layer.effects.begin(), layer.effects.end(), [&](const LayerEffect& e) {
        if (e.hidden || e.id != kPuppet) return false;
        const std::vector<warp::Pin> pins = PuppetPins(e, t, timeMs);
        return !pins.empty() && (!warp::AtRest(pins) || std::any_of(pins.begin(), pins.end(), [](const warp::Pin& p) {
            return p.mode == 1 && (std::fabs(p.rotation) > 1e-4f || std::fabs(p.scale - 1) > 1e-4f);
        }));
    });
}

float PuppetReach(const warp::Bend& bend, const SkMatrix& fromLocal, const SkMatrix& toLocal, const SkRect& seen, const SkRect& inside,
                  float fallback) {
    constexpr int kSteps = 24;
    std::vector<SkPoint> moved((kSteps + 1) * (kSteps + 1)), source(moved.size());
    for (int j = 0; j <= kSteps; j++) {
        for (int i = 0; i <= kSteps; i++) {
            const SkPoint xy = {seen.left() + seen.width() * i / kSteps, seen.top() + seen.height() * j / kSteps};
            const SkPoint v = toLocal.mapPoint(xy);
            double sx, sy;
            warp::Source(bend, v.x(), v.y(), &sx, &sy);
            const SkPoint o = fromLocal.mapPoint({(float)sx, (float)sy});
            if (!o.isFinite()) return fallback;
            source[j * (kSteps + 1) + i] = o;
            moved[j * (kSteps + 1) + i] = o - xy;
        }
    }
    float spread = 0;
    for (int j = 0; j <= kSteps; j++) {
        for (int i = 0; i <= kSteps; i++) {
            const SkPoint d = moved[j * (kSteps + 1) + i];
            if (i < kSteps) spread = std::max(spread, (d - moved[j * (kSteps + 1) + i + 1]).length());
            if (j < kSteps) spread = std::max(spread, (d - moved[(j + 1) * (kSteps + 1) + i]).length());
        }
    }
    const SkRect near = inside.makeOutset(2 * spread, 2 * spread);
    float reach = 0;
    for (size_t k = 0; k < moved.size(); k++) {
        if (near.contains(source[k].x(), source[k].y())) reach = std::max(reach, moved[k].length());
    }
    return std::min(fallback, reach + 2 * spread + 2);
}

sk_sp<SkImage> OnGpu(const sk_sp<SkImage>& image);

const char* const kPuppetMeshShader = R"(
uniform shader image;
uniform shader mesh;
uniform float3x3 toLocal;
uniform float3x3 fromLocal;
uniform float4 bounds;
uniform float4 sourceBounds;
uniform float2 grid;
float2 readPoint(float2 at) {
    float3 rgb = floor(float3(mesh.eval(at + 0.5).rgb) * 255.0 + 0.5);
    float b = rgb.b;
    float2 v = float2(rgb.r * 16.0 + floor(b / 16.0), rgb.g * 16.0 + mod(b, 16.0)) / 4095.0;
    return sourceBounds.xy + v * sourceBounds.zw;
}
half4 main(float2 xy) {
    float3 h = toLocal * float3(xy, 1.0);
    if (abs(h.z) < 0.000001) return half4(0);
    float2 v = h.xy / h.z;
    float2 g = (v - bounds.xy) / bounds.zw * grid;
    if (g.x < 0.0 || g.y < 0.0 || g.x > grid.x || g.y > grid.y) return half4(0);
    float2 cell = min(floor(g), grid - 1.0), f = g - cell;
    float2 a = readPoint(cell), b, c;
    float2 src;
    if (f.x + f.y <= 1.0) {
        b = readPoint(cell + float2(1, 0));
        c = readPoint(cell + float2(0, 1));
        src = a + f.x * (b - a) + f.y * (c - a);
    } else {
        b = readPoint(cell + float2(1, 0));
        c = readPoint(cell + float2(0, 1));
        float2 d = readPoint(cell + float2(1, 1));
        src = d + (1.0 - f.y) * (b - d) + (1.0 - f.x) * (c - d);
    }
    float3 o = fromLocal * float3(src, 1.0);
    if (abs(o.z) < 0.000001) return half4(0);
    return image.eval(o.xy / o.z);
}
)";

sk_sp<SkImageFilter> PuppetMesh(const std::vector<warp::Pin>& pins, float falloff, int density, float expansion,
                               const SkRect& area, const SkRect& inside, float reach, const SkMatrix& placed, sk_sp<SkImageFilter> input) {
    static const sk_sp<SkRuntimeEffect> effect = SkRuntimeEffect::MakeForShader(SkString(kPuppetMeshShader)).effect;
    if (!effect) return input;
    const SkMatrix fromLocal = SkMatrix::Translate(-area.left(), -area.top()) * placed;
    SkMatrix toLocal;
    if (!fromLocal.invert(&toLocal)) return input;
    SkRect src = toLocal.mapRect(inside);
    if (!src.isFinite() || !std::isfinite(src.width()) || !std::isfinite(src.height()) || src.isEmpty()) return input;
    src.outset(expansion + 4, expansion + 4);
    SkRect bounds = src;
    float move = 0;
    for (const auto& p : pins) {
        bounds.fLeft = std::min(bounds.fLeft, p.x); bounds.fRight = std::max(bounds.fRight, p.x);
        bounds.fTop = std::min(bounds.fTop, p.y); bounds.fBottom = std::max(bounds.fBottom, p.y);
        if (p.mode == 1 && (std::fabs(p.rotation) > 1e-4f || std::fabs(p.scale - 1) > 1e-4f)) {
            const float angle = p.rotation * 0.01745329252f, c = std::cos(angle), s = std::sin(angle);
            for (float x : {src.left(), src.right()}) for (float y : {src.top(), src.bottom()}) {
                const float dx = (x - p.restX) * p.scale, dy = (y - p.restY) * p.scale;
                const float px = p.x + c * dx - s * dy, py = p.y + s * dx + c * dy;
                bounds.fLeft = std::min(bounds.fLeft, px); bounds.fRight = std::max(bounds.fRight, px);
                bounds.fTop = std::min(bounds.fTop, py); bounds.fBottom = std::max(bounds.fBottom, py);
            }
        }
        move = std::max(move, std::hypot(p.x - p.restX, p.y - p.restY));
    }
    bounds.outset(move + 4, move + 4);
    if (!bounds.isFinite() || !std::isfinite(bounds.width()) || !std::isfinite(bounds.height()) || bounds.width() <= 0 || bounds.height() <= 0) return input;
    const int longest = std::clamp(density, 8, 48);
    const int nx = std::clamp((int)std::ceil(longest * (bounds.width() / std::max(bounds.width(), bounds.height()))), 4, 48);
    const int ny = std::clamp((int)std::ceil(longest * (bounds.height() / std::max(bounds.width(), bounds.height()))), 4, 48);
    const auto angles = warp::MeshAngles(pins);
    std::array<uint8_t, 49 * 49 * 4> data{};
    float distance = 0;
    for (int j = 0; j <= ny; j++) for (int i = 0; i <= nx; i++) {
        const double x = bounds.left() + bounds.width() * ((double)i / nx), y = bounds.top() + bounds.height() * ((double)j / ny);
        double sx, sy;
        warp::MeshSource(pins, angles, falloff, x, y, &sx, &sy);
        if (!std::isfinite(sx) || !std::isfinite(sy)) return input;
        const SkPoint a = fromLocal.mapPoint({(float)x, (float)y}), b = fromLocal.mapPoint({(float)sx, (float)sy});
        if (!a.isFinite() || !b.isFinite()) return input;
        distance = std::max(distance, (a - b).length());
        const int u = (int)std::lround(std::clamp((sx - src.left()) / src.width(), 0.0, 1.0) * 4095);
        const int v = (int)std::lround(std::clamp((sy - src.top()) / src.height(), 0.0, 1.0) * 4095);
        const int at = (j * (nx + 1) + i) * 4;
        data[at] = u >> 4; data[at + 1] = v >> 4; data[at + 2] = ((u & 15) << 4) | (v & 15); data[at + 3] = 255;
    }
    const SkImageInfo info = SkImageInfo::Make(nx + 1, ny + 1, kRGBA_8888_SkColorType, kOpaque_SkAlphaType);
    const sk_sp<SkImage> map = OnGpu(SkImages::RasterFromData(info, SkData::MakeWithCopy(data.data(), (size_t)(nx + 1) * (ny + 1) * 4), (nx + 1) * 4));
    if (!map) return input;
    const auto columns = [](const SkMatrix& m) { return std::vector<float>{m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]}; };
    SkRuntimeShaderBuilder b(effect);
    const auto to = columns(toLocal), from = columns(fromLocal);
    b.uniform("toLocal").set(to.data(), 9); b.uniform("fromLocal").set(from.data(), 9);
    b.uniform("bounds") = SkV4{bounds.left(), bounds.top(), bounds.width(), bounds.height()};
    b.uniform("sourceBounds") = SkV4{src.left(), src.top(), src.width(), src.height()};
    b.uniform("grid") = SkV2{(float)nx, (float)ny};
    b.child("mesh") = map->makeShader(SkSamplingOptions(SkFilterMode::kNearest));
    const SkPoint origin = fromLocal.mapPoint({bounds.left(), bounds.top()});
    const SkPoint step = fromLocal.mapPoint({bounds.left() + bounds.width() / nx, bounds.top() + bounds.height() / ny});
    const float pad = origin.isFinite() && step.isFinite() ? 2 * (step - origin).length() + 2 : reach;
    return SkImageFilters::RuntimeShader(b, std::min(reach, distance + pad), "image", SkImageFilters::Crop(inside, std::move(input)), true);
}

sk_sp<SkImageFilter> ExtentFilter(float width, float height, float degrees, sk_sp<SkImageFilter> input) {
    static const sk_sp<SkRuntimeEffect> reach = SkRuntimeEffect::MakeForShader(SkString(R"(
uniform shader image;
uniform float2 size;
uniform float2 dir;
half4 main(float2 p) {
    float lo = 1e9;
    float hi = -1e9;
    float2 cell = size / 48.0;
    for (int y = 0; y < 48; y++) {
        for (int x = 0; x < 48; x++) {
            float2 q = (float2(float(x), float(y)) + 0.5) * cell;
            if (image.eval(q).a > 0.02) {
                float s = dot(q, dir);
                lo = min(lo, s);
                hi = max(hi, s);
            }
        }
    }
    if (hi < lo) return half4(0.0, 0.0, 0.0, 1.0);
    float pad = 0.5 * (abs(dir.x) * cell.x + abs(dir.y) * cell.y);
    float span = max(length(size), 1.0);
    float v = clamp(((p.x < 16.0 ? lo - pad : hi + pad) + span) / (2.0 * span), 0.0, 1.0);
    return half4(half(floor(v * 255.0) / 255.0), half(fract(v * 255.0)), 1.0, 1.0);
}
)")).effect;
    if (!reach || !(width > 0) || !(height > 0)) return nullptr;
    SkRuntimeShaderBuilder b(reach);
    const float a = degrees * 3.14159265f / 180;
    b.uniform("size") = SkV2{width, height};
    b.uniform("dir") = SkV2{std::cos(a), std::sin(a)};
    return SkImageFilters::Crop(SkRect::MakeWH(32, 4), SkImageFilters::RuntimeShader(b, std::max(width, height) * 2, "image", std::move(input)));
}

sk_sp<SkImageFilter> PuppetFilter(const LayerEffect& e, const std::map<std::string, Anim>* defaults, float t, double timeMs, const SkRect& area,
                                  SkMatrix placed, const SkRect& seen, const SkRect& inside, float reach, sk_sp<SkImageFilter> input) {
    static const sk_sp<SkRuntimeEffect> effect = SkRuntimeEffect::MakeForShader(SkString(kPuppetShader)).effect;
    const std::vector<warp::Pin> pins = PuppetPins(e, t, timeMs);
    if (!effect || pins.empty()) return input;
    const bool special = std::any_of(pins.begin(), pins.end(), [](const warp::Pin& p) { return p.mode != 0; });
    const bool changed = !warp::AtRest(pins) || std::any_of(pins.begin(), pins.end(), [](const warp::Pin& p) {
        return p.mode == 1 && (std::fabs(p.rotation) > 1e-4f || std::fabs(p.scale - 1) > 1e-4f);
    });
    if (!changed) return input;
    if (e.owner && !EffectOwnerMatrix(e.owner, timeMs, &placed)) return input;
    const int density = (int)std::lround(PuppetNumber(e, "density", t, 0, 0, 48));
    const float expansion = PuppetNumber(e, "expansion", t, 0, 0, 500);
    if (density > 0 || expansion > 0 || special)
        return PuppetMesh(pins, Value(e, defaults, "falloff", 0, t, 1), density > 0 ? density : 24, expansion, area, inside, reach, placed, std::move(input));
    const warp::Bend bend = warp::Solve(pins, Value(e, defaults, "falloff", 0, t, 1));
    const SkMatrix fromLocal = SkMatrix::Translate(-area.left(), -area.top()) * placed;
    SkMatrix toLocal;
    if (!fromLocal.invert(&toLocal)) return input;
    const SkMatrix centered = fromLocal * SkMatrix::Translate((float)bend.centerX, (float)bend.centerY);
    SkMatrix toCentered;
    if (!centered.invert(&toCentered)) return input;
    const auto columns = [](const SkMatrix& m) { return std::vector<float>{m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]}; };
    std::vector<float> packed(4 * warp::kMaxPins, 0.0f);
    for (size_t i = 0; i < bend.cx.size(); i++) {
        packed[4 * i] = (float)bend.x[i];
        packed[4 * i + 1] = (float)bend.y[i];
        packed[4 * i + 2] = (float)bend.cx[i];
        packed[4 * i + 3] = (float)bend.cy[i];
    }
    SkRuntimeShaderBuilder b(effect);
    const std::vector<float> to = columns(toCentered), from = columns(centered);
    b.uniform("toLocal").set(to.data(), 9);
    b.uniform("fromLocal").set(from.data(), 9);
    b.uniform("pins").set(packed.data(), (int)packed.size());
    b.uniform("similar") = SkV4{(float)bend.ar, (float)bend.ai, (float)bend.tx, (float)bend.ty};
    b.uniform("count") = (float)bend.cx.size();
    b.uniform("power") = (float)bend.power;
    return SkImageFilters::RuntimeShader(b, PuppetReach(bend, fromLocal, toLocal, seen, inside, reach), "image",
                                         SkImageFilters::Crop(inside, std::move(input)), true);
}

float Value(const LayerEffect& e, const std::map<std::string, Anim>* defaults, const std::string& name, int i, float t,
            float fallback) {
    if (defaults) {
        if (auto d = defaults->find(name); d != defaults->end()) fallback = d->second.get(i, t, fallback);
    }
    for (const Property& p : e.props) {
        if (p.name != name) continue;
        const float v = p.anim.get(i, t, fallback);
        return std::isfinite(v) ? v : fallback;
    }
    return fallback;
}

std::string ToLowerAscii(std::string s) {
    for (char& ch : s) ch = (char)std::tolower((unsigned char)ch);
    return s;
}

bool HasParam(const LayerEffect& e, const std::map<std::string, Anim>* defaults, const std::string& name) {
    if (defaults && defaults->count(name) > 0) return true;
    for (const Property& p : e.props) {
        if (p.name == name) return true;
    }
    return false;
}

float DefaultParamFallback(const std::string& paramName) {
    const std::string low = ToLowerAscii(paramName);
    if (low == "alpha" || low == "opacity" || low == "scale" ||
        low == "amzp_alpha" || low == "amzp_opacity" || low == "amzp_scale" ||
        low == "mix" || low == "wet" || low == "mastermix" || low == "effectopacity") {
        return 1.0f;
    }
    return 0.0f;
}

std::string ResolveParamName(const LayerEffect& e, const std::map<std::string, Anim>* defaults,
                             const std::map<std::string, std::string>& paramMap,
                             const std::vector<std::string>& paramOrder,
                             const std::string& uniformName, bool* matchedUserParam) {
    if (auto it = paramMap.find(uniformName); it != paramMap.end()) {
        *matchedUserParam = true;
        return it->second;
    }
    if (uniformName.compare(0, 5, "amzp_") == 0) {
        std::string stripped = uniformName.substr(5);
        *matchedUserParam = true;
        if (HasParam(e, defaults, stripped)) return stripped;
        const std::string lowStripped = ToLowerAscii(stripped);
        for (const Property& p : e.props) {
            if (ToLowerAscii(p.name) == lowStripped) return p.name;
        }
        if (defaults) {
            for (const auto& kv : *defaults) {
                if (ToLowerAscii(kv.first) == lowStripped) return kv.first;
            }
        }
        return stripped;
    }
    if (HasParam(e, defaults, uniformName)) {
        *matchedUserParam = true;
        return uniformName;
    }
    // Try stripping leading 'u', 'a', 'm', 'p' prefix (e.g. uRadius -> radius, aColor -> color, mSize -> size)
    if (uniformName.size() >= 2 &&
        (uniformName[0] == 'u' || uniformName[0] == 'a' || uniformName[0] == 'm' || uniformName[0] == 'p') &&
        std::isupper((unsigned char)uniformName[1])) {
        std::string stripped = uniformName.substr(1);
        stripped[0] = (char)std::tolower((unsigned char)stripped[0]);
        if (HasParam(e, defaults, stripped)) {
            *matchedUserParam = true;
            return stripped;
        }
    }
    // Case-insensitive match against defaults / layer props
    const std::string lower = ToLowerAscii(uniformName);
    const std::string lowerNoPrefix = (uniformName.size() >= 2 &&
        (uniformName[0] == 'u' || uniformName[0] == 'U' ||
         uniformName[0] == 'a' || uniformName[0] == 'A' ||
         uniformName[0] == 'm' || uniformName[0] == 'M' ||
         uniformName[0] == 'p' || uniformName[0] == 'P'))
        ? ToLowerAscii(uniformName.substr(1))
        : std::string();
    const std::string lowerNoUnderscorePrefix = (uniformName.size() >= 3 && uniformName[1] == '_' &&
        (uniformName[0] == 'u' || uniformName[0] == 'U' ||
         uniformName[0] == 'a' || uniformName[0] == 'A' ||
         uniformName[0] == 'm' || uniformName[0] == 'M' ||
         uniformName[0] == 'p' || uniformName[0] == 'P'))
        ? ToLowerAscii(uniformName.substr(2))
        : std::string();
    for (const Property& p : e.props) {
        const std::string pl = ToLowerAscii(p.name);
        if (pl == lower ||
            (!lowerNoPrefix.empty() && pl == lowerNoPrefix) ||
            (!lowerNoUnderscorePrefix.empty() && pl == lowerNoUnderscorePrefix)) {
            *matchedUserParam = true;
            return p.name;
        }
    }
    if (defaults) {
        for (const auto& kv : *defaults) {
            const std::string kl = ToLowerAscii(kv.first);
            if (kl == lower ||
                (!lowerNoPrefix.empty() && kl == lowerNoPrefix) ||
                (!lowerNoUnderscorePrefix.empty() && kl == lowerNoUnderscorePrefix)) {
                *matchedUserParam = true;
                return kv.first;
            }
        }
    }
    // Positional/indexed fallback (p0, p1, uParam0, param0, u_param0, aParam0, mParam0, ...)
    auto parseTrailingIndex = [&](const std::string& prefix) -> std::optional<size_t> {
        if (uniformName.size() <= prefix.size() || uniformName.compare(0, prefix.size(), prefix) != 0) return std::nullopt;
        if (!std::all_of(uniformName.begin() + prefix.size(), uniformName.end(), [](unsigned char c) { return std::isdigit(c); })) return std::nullopt;
        return (size_t)std::strtoul(uniformName.c_str() + prefix.size(), nullptr, 10);
    };
    for (const char* prefix : {"p", "uParam", "param", "u_param", "aParam", "mParam"}) {
        if (auto idx = parseTrailingIndex(prefix)) {
            if (*idx < paramOrder.size()) {
                *matchedUserParam = true;
                return paramOrder[*idx];
            }
            if (*idx < e.props.size()) {
                *matchedUserParam = true;
                return e.props[*idx].name;
            }
        }
    }
    // Normalized alphanumeric match (e.g. object_color -> objectColor, u_radius -> radius)
    auto normAlnum = [](const std::string& s) {
        std::string out;
        out.reserve(s.size());
        for (unsigned char c : s) {
            if (std::isalnum(c)) out.push_back((char)std::tolower(c));
        }
        return out;
    };
    auto stripPrefix = [](const std::string& norm) -> std::string {
        if (norm.size() > 1 && (norm[0] == 'u' || norm[0] == 'a' || norm[0] == 'm' || norm[0] == 'p')) {
            return norm.substr(1);
        }
        return std::string();
    };
    const std::string normFull = normAlnum(uniformName);
    const std::string normU = stripPrefix(normFull);
    for (const Property& p : e.props) {
        const std::string np = normAlnum(p.name);
        const std::string npNoPrefix = stripPrefix(np);
        if (np == normFull || (!normU.empty() && np == normU) || (!npNoPrefix.empty() && npNoPrefix == normFull)) {
            *matchedUserParam = true;
            return p.name;
        }
    }
    if (defaults) {
        for (const auto& kv : *defaults) {
            const std::string nk = normAlnum(kv.first);
            const std::string nkNoPrefix = stripPrefix(nk);
            if (nk == normFull || (!normU.empty() && nk == normU) || (!nkNoPrefix.empty() && nkNoPrefix == normFull)) {
                *matchedUserParam = true;
                return kv.first;
            }
        }
    }
    // Skip synonym fallback for well-known automatic engine uniforms
    auto isAutoUniform = [](const std::string& n) {
        static const std::unordered_set<std::string> kAuto = {
            "size", "res", "uResolution", "u_resolution", "resolution", "iResolution",
            "uSize", "u_size", "iChannelResolution", "time", "uTime", "u_time", "iTime",
            "uProgress", "progress", "layer", "fromLayer", "toLayer", "screen",
            "amzIteration", "amzPass", "amzScale", "amzPivot", "amzVelocity",
            "amzAngularVelocity", "amzScaleVelocity", "amzStartTime", "amzEndTime",
            "nmModel", "nmView", "nmProj",
            "duration", "visible", "pixel", "cycles",
            "orient", "paletteSize", "paletteSpread", "swatches", "glyphCount",
            "glyphColumns", "glyphCell", "sourceInset", "beat", "beatTime", "beatIndex"
        };
        return kAuto.count(n) > 0;
    };
    if (!isAutoUniform(uniformName)) {
        static const std::vector<std::vector<std::string>> kSynonymGroups = {
            {"intensity", "strength", "amount", "power", "factor", "gain", "level", "magnitude"},
            {"mix", "blend", "opacity", "alpha", "wet"},
            {"radius", "size", "blur", "blurradius", "spread", "width", "glowsize", "glowwidth", "glowradius"},
            {"color", "tint", "fillcolor", "glowcolor", "shadowcolor", "edgecolor", "linecolor"},
            {"angle", "rotation", "direction", "dir", "azimuth"},
            {"speed", "velocity", "rate", "flow"},
            {"frequency", "freq", "density", "count"},
            {"amplitude", "amp", "height", "depth", "displacement"},
            {"threshold", "thresh", "cutoff"},
            {"saturation", "sat", "chroma"},
            {"brightness", "bright", "exposure", "luminance"},
            {"thickness", "thick", "stroke", "linewidth"},
            {"softness", "soft", "feather", "smooth", "smoothness"},
            {"offset", "shift", "phase", "scroll"},
            {"center", "origin", "pos", "position", "pivot"},
        };
        auto findGroup = [&](const std::string& key) -> int {
            if (key.empty()) return -1;
            for (size_t gi = 0; gi < kSynonymGroups.size(); gi++) {
                for (const auto& w : kSynonymGroups[gi]) {
                    if (w == key) return (int)gi;
                }
            }
            return -1;
        };
        int ug = findGroup(normFull);
        if (ug < 0 && !normU.empty()) ug = findGroup(normU);
        if (ug >= 0) {
            for (const Property& p : e.props) {
                if (findGroup(normAlnum(p.name)) == ug) {
                    *matchedUserParam = true;
                    return p.name;
                }
            }
            if (defaults) {
                for (const auto& kv : *defaults) {
                    if (findGroup(normAlnum(kv.first)) == ug) {
                        *matchedUserParam = true;
                        return kv.first;
                    }
                }
            }
        }
    }
    *matchedUserParam = false;
    return uniformName;
}

const int kGlowCells = 24;
const float kGlowReach = 0.345f;
const float kEdgeSpread = 0.042f;

const char* const kGlowRows = R"(
uniform shader image;
uniform float n;
half4 main(float2 p) {
    float best = n;
    for (int k = 0; k < 16; k++) {
        float i = -24.0 + float(k) * (48.0 / 15.0);
        float d = abs(i);
        if (d < best && image.eval(p + float2(i, 0.0)).a > 0.5) best = d;
    }
    return half4(half(best / n), 0.0, 0.0, 1.0);
}
)";

const char* const kGlowColumns = R"(
uniform shader image;
uniform float n;
half4 main(float2 p) {
    float best = n;
    for (int k = 0; k < 16; k++) {
        float j = -24.0 + float(k) * (48.0 / 15.0);
        float dy = abs(j);
        if (dy < best) {
            half4 s = image.eval(p + float2(0.0, j));
            float h = (float(s.r) + 1.0 - float(s.a)) * n;
            best = min(best, sqrt(h * h + dy * dy));
        }
    }
    return half4(half(best / n), 0.0, 0.0, 1.0);
}
)";

const char* const kGlowMix = R"(
uniform shader image;
uniform shader field;
uniform shader backdrop;
uniform float reach;
uniform float shift;
uniform float grow;
uniform float soft;
uniform float amount;
uniform float mode;
uniform float imported;
uniform half4 tint;
half4 main(float2 p) {
    half4 src = image.eval(p);
    half4 f = field.eval(p);
    float r = float(f.r) + 1.0 - float(f.a);
    float d = max(r * reach - shift, 0.0);
    float g = r > 0.995 ? 0.0 : soft > 0.0 ? 1.0 - smoothstep(grow - soft, grow + soft, d) : (d <= grow ? 1.0 : 0.0);
    if (imported > 0.5 && grow + soft > 0.3 && src.a > 0.0) g = 1.0;
    half k = half(g * amount) * tint.a;
    half3 c = tint.rgb;
    if (mode > 0.5) {
        half4 b = backdrop.eval(p);
        half3 under = b.a > 0.0 ? b.rgb / b.a : half3(0.0);
        half3 mixed = mode < 1.5 ? under * c : under + c - under * c;
        c = mix(c, mixed, b.a);
    }
    return src + half4(c * k, k) * (1.0 - src.a);
}
)";

bool Pointwise(const std::string& sksl) {
    if (sksl.find("inout") != std::string::npos || sksl.find(" out ") != std::string::npos) return false;
    const size_t main = sksl.find("main(");
    if (main == std::string::npos) return false;
    size_t at = sksl.find_first_not_of(' ', main + 5);
    if (at == std::string::npos || (sksl.compare(at, 7, "float2 ") != 0 && sksl.compare(at, 6, "half2 ") != 0)) return false;
    at = sksl.find_first_not_of(' ', sksl.find(' ', at));
    const size_t end = sksl.find_first_of(" )", at);
    if (at == std::string::npos || end == std::string::npos) return false;
    const std::string p = sksl.substr(at, end - at);
    const auto word = [&](size_t i) { return i < sksl.size() && (std::isalnum((unsigned char)sksl[i]) || sksl[i] == '_'); };
    for (size_t i = sksl.find(p, end); i != std::string::npos; i = sksl.find(p, i + 1)) {
        if (word(i - 1) || word(i + p.size())) continue;
        size_t k = i + p.size();
        if (k < sksl.size() && sksl[k] == '.') while (word(++k)) {}
        k = sksl.find_first_not_of(' ', k);
        if (k == std::string::npos) break;
        if (sksl[k] == '=' && (k + 1 >= sksl.size() || sksl[k + 1] != '=')) return false;
        if (std::strchr("+-*/", sksl[k]) && k + 1 < sksl.size() && sksl[k + 1] == '=') return false;
        if ((sksl[k] == '+' || sksl[k] == '-') && k + 1 < sksl.size() && sksl[k + 1] == sksl[k]) return false;
    }
    bool sampled = false;
    for (size_t i = sksl.find(".eval("); i != std::string::npos; i = sksl.find(".eval(", i + 1)) {
        size_t name = i;
        while (name > 0 && word(name - 1)) name--;
        const std::string child = sksl.substr(name, i - name);
        if (child == "palette" || child == "thresholds" || child == "glyphs") continue;
        int depth = 0;
        size_t close = std::string::npos;
        for (size_t k = i + 5; k < sksl.size(); k++) {
            if (sksl[k] == '(') depth++;
            else if (sksl[k] == ')' && --depth == 0) { close = k; break; }
        }
        if (close == std::string::npos) return false;
        const size_t first = sksl.find_first_not_of(' ', i + 6), last = sksl.find_last_not_of(' ', close - 1);
        if (first > last || sksl.compare(first, last - first + 1, p) != 0 || last - first + 1 != p.size()) return false;
        sampled = true;
    }
    return sampled;
}

int Mentions(const std::string& sksl, const std::string& word) {
    const auto part = [&](size_t i) { return i < sksl.size() && (std::isalnum((unsigned char)sksl[i]) || sksl[i] == '_'); };
    int n = 0;
    for (size_t i = sksl.find(word); i != std::string::npos; i = sksl.find(word, i + 1)) {
        if (!part(i - 1) && !part(i + word.size())) n++;
    }
    return n;
}

sk_sp<SkRuntimeEffect> Compiled(const char* sksl) {
    auto result = SkRuntimeEffect::MakeForShader(SkString(sksl));
    return result.effect;
}

std::mutex& RuntimeDiagLock() {
    static std::mutex mu;
    return mu;
}

std::vector<std::string>& RuntimeDiagErrors() {
    static std::vector<std::string> errors;
    return errors;
}

void RecordRuntimeError(const std::string& key, const std::string& msg) {
    static std::unordered_set<std::string> sSeen;
    std::lock_guard<std::mutex> lock(RuntimeDiagLock());
    const std::string entry = key + ": " + msg;
    if (sSeen.insert(entry).second && RuntimeDiagErrors().size() < 200) {
        RuntimeDiagErrors().push_back(entry);
    }
}

std::vector<std::string> SnapshotRuntimeErrors() {
    std::lock_guard<std::mutex> lock(RuntimeDiagLock());
    return RuntimeDiagErrors();
}

// Fix AfterZ/legacy SKSL global variable pattern: move amzCoord/amzOutput from global scope into main().
// AfterZ SKSL declares globals like: float2 amzCoord; float4 amzOutput;
// and helper functions write to them. In SKSL, globals are uniforms (read-only), so writes are ignored.
// We rewrite by removing the global declarations and making them local variables in main().
std::string FixAfterZGlobals(const char* sksl) {
    if (!sksl) return {};
    std::string out(sksl);

    // Check if this looks like an AfterZ shader (has amzCoord/amzOutput globals and amzRender function)
    const bool hasAmzCoord = out.find("float2 amzCoord") != std::string::npos ||
                             out.find("float4 amzCoord") != std::string::npos;
    const bool hasAmzOutput = out.find("float4 amzOutput") != std::string::npos;
    const bool hasAmzRender = out.find("void amzRender") != std::string::npos;

    if (!(hasAmzCoord && hasAmzOutput && hasAmzRender)) {
        return out; // Not an AfterZ pattern
    }

    // Remove global declarations of amzCoord and amzOutput
    // Pattern: "float2 amzCoord;" or "float4 amzCoord;" etc. at global scope (not inside functions)
    std::string result;
    result.reserve(out.size());
    size_t i = 0;
    int braceDepth = 0;
    bool inFunction = false;

    while (i < out.size()) {
        if (out[i] == '/' && i + 1 < out.size() && out[i + 1] == '/') {
            // Line comment
            result += out[i++];
            result += out[i++];
            while (i < out.size() && out[i] != '\n') {
                result += out[i++];
            }
            continue;
        }
        if (out[i] == '/' && i + 1 < out.size() && out[i + 1] == '*') {
            // Block comment
            result += out[i++];
            result += out[i++];
            while (i + 1 < out.size() && !(out[i] == '*' && out[i + 1] == '/')) {
                result += out[i++];
            }
            if (i + 1 < out.size()) {
                result += out[i++];
                result += out[i++];
            }
            continue;
        }

        if (out[i] == '{') {
            braceDepth++;
            inFunction = true;
        } else if (out[i] == '}') {
            braceDepth--;
            if (braceDepth == 0) inFunction = false;
        }

        // At global scope (braceDepth == 0), skip amzCoord/amzOutput declarations
        if (braceDepth == 0 && !inFunction) {
            bool skipLine = false;
            if (i + 12 <= out.size()) {
                std::string_view sv12(out.c_str() + i, 12);
                if (sv12 == "float2 amzCo" || sv12 == "float4 amzCo" || sv12 == "float4 amzOu") {
                    // Check for semicolon
                    size_t semi = out.find(';', i);
                    size_t newline = out.find('\n', i);
                    if (semi != std::string::npos && (newline == std::string::npos || semi < newline)) {
                        skipLine = true;
                        i = semi + 1;
                    }
                }
            }
            if (skipLine) continue;
        }

        result += out[i++];
    }

    // Now inject local variable declarations into main() and remove redundant initial assignments
    // Find "half4 main(float2 coord) {" or "half4 main (float2 coord) {" etc.
    std::string finalResult;
    finalResult.reserve(result.size() + 100);
    size_t mainPos = result.find("main(");
    while (mainPos != std::string::npos) {
        // Check if it's the main function (has return type)
        bool isMain = false;
        size_t checkPos = mainPos;
        while (checkPos > 0 && (result[checkPos - 1] == ' ' || result[checkPos - 1] == '\t' || result[checkPos - 1] == '\n' || result[checkPos - 1] == '\r')) {
            checkPos--;
        }
        if (checkPos >= 5) {
            std::string_view sv5(result.c_str() + checkPos - 5, 5);
            if (sv5 == "half4" || sv5 == "float4") isMain = true;
        }

        if (isMain) {
            // Find the opening brace of main
            size_t bracePos = result.find('{', mainPos);
            if (bracePos != std::string::npos) {
                // Copy up to and including the opening brace
                finalResult.append(result, 0, bracePos + 1);
                // Inject local variable declarations
                finalResult += "\n    float2 amzCoord = coord;\n    float4 amzOutput = float4(0.0);\n";
                // Now copy the rest but remove redundant amzCoord/amzOutput assignments at start of main
                std::string mainBody = result.substr(bracePos + 1);
                // Remove lines like "amzCoord=coord*1.0;" or "amzCoord = coord; amzOutput=float4(0.0);" at start of main body
                size_t bodyPos = 0;
                while (bodyPos < mainBody.size()) {
                    // Skip whitespace
                    while (bodyPos < mainBody.size() && (mainBody[bodyPos] == ' ' || mainBody[bodyPos] == '\t' || mainBody[bodyPos] == '\n' || mainBody[bodyPos] == '\r')) {
                        bodyPos++;
                    }
                    // Check if next is amzCoord or amzOutput assignment
                    if (bodyPos + 8 <= mainBody.size()) {
                        std::string_view sv8(mainBody.c_str() + bodyPos, 8);
                        if (sv8 == "amzCoord" || sv8 == "amzOutpu") {
                            // Skip to semicolon
                            size_t semi = mainBody.find(';', bodyPos);
                            if (semi != std::string::npos) {
                                bodyPos = semi + 1;
                                continue;
                            }
                        }
                    }
                    break;
                }
                finalResult.append(mainBody, bodyPos, mainBody.size() - bodyPos);
                return finalResult;
            }
        }

        mainPos = result.find("main(", mainPos + 1);
    }

    return result; // Fallback: return without injection
}

std::string SanitizeAndCapSksl(const char* sksl) {
    if (!sksl) return {};
    std::string out(sksl);
    // Cap excessive literal for-loop upper bounds (e.g. 1000/10000) to 16 so Mali/guard don't reject or hang.
    static constexpr long kMaxLoopIters = 16;
    const auto isIdentChar = [](char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_';
    };
    const auto skipWs = [&](size_t& idx, size_t limit) {
        while (idx < limit && (out[idx] == ' ' || out[idx] == '\t' || out[idx] == '\n' || out[idx] == '\r')) idx++;
    };
    for (size_t i = 0; i < out.size();) {
        if (out[i] == '/' && i + 1 < out.size() && out[i + 1] == '/') {
            i += 2;
            while (i < out.size() && out[i] != '\n') i++;
            continue;
        }
        if (out[i] == '/' && i + 1 < out.size() && out[i + 1] == '*') {
            i += 2;
            while (i + 1 < out.size() && !(out[i] == '*' && out[i + 1] == '/')) i++;
            i = std::min(i + 2, out.size());
            continue;
        }
        const bool isFor = (i + 3 <= out.size() && out.compare(i, 3, "for") == 0 &&
                            (i == 0 || !isIdentChar(out[i - 1])) && (i + 3 == out.size() || !isIdentChar(out[i + 3])));
        if (!isFor) {
            i++;
            continue;
        }
        size_t p = i + 3;
        skipWs(p, out.size());
        if (p >= out.size() || out[p] != '(') {
            i += 3;
            continue;
        }
        const size_t parenStart = p + 1;
        int pd = 1;
        p++;
        while (p < out.size() && pd > 0) {
            if (out[p] == '(') pd++;
            else if (out[p] == ')') pd--;
            p++;
        }
        const size_t parenEnd = p > 0 ? p - 1 : p;
        if (parenEnd > parenStart) {
            const std::string hdr = out.substr(parenStart, parenEnd - parenStart);
            const size_t eqPos = hdr.find('=');
            const size_t semi1 = hdr.find(';');
            const size_t semi2 = semi1 != std::string::npos ? hdr.find(';', semi1 + 1) : std::string::npos;
            if (eqPos != std::string::npos && semi1 != std::string::npos && semi2 != std::string::npos && eqPos < semi1) {
                char* endLo = nullptr;
                const long loVal = std::strtol(hdr.c_str() + eqPos + 1, &endLo, 10);
                if (endLo && endLo != hdr.c_str() + eqPos + 1) {
                    const std::string cond = hdr.substr(semi1 + 1, semi2 - semi1 - 1);
                    const size_t lePos = cond.find("<=");
                    const size_t ltPos = cond.find('<');
                    const size_t opPos = lePos != std::string::npos ? lePos : ltPos;
                    const int opLen = lePos != std::string::npos ? 2 : 1;
                    if (opPos != std::string::npos) {
                        const char* hiStart = cond.c_str() + opPos + opLen;
                        char* endHi = nullptr;
                        const long hiVal = std::strtol(hiStart, &endHi, 10);
                        if (endHi && endHi != hiStart) {
                            const long iters = std::max(0L, hiVal - loVal + (opLen == 2 ? 1L : 0L));
                            if (iters > kMaxLoopIters) {
                                const long cappedHi = loVal + kMaxLoopIters - (opLen == 2 ? 1L : 0L);
                                const size_t absStart = parenStart + semi1 + 1 + opPos + (size_t)opLen;
                                const size_t absLen = (size_t)(endHi - hiStart);
                                const std::string rep = std::to_string(cappedHi);
                                out.replace(absStart, absLen, rep);
                                p = parenStart + (parenEnd - parenStart) + rep.size() - absLen + 1;
                            }
                        }
                    }
                }
            }
        }
        i = p;
    }
    return out;
}

bool CheckMaliShaderSafety(const char* sksl, std::string* reasonOut) {
    if (!sksl || !*sksl) {
        if (reasonOut) *reasonOut = "empty shader";
        return false;
    }
    const size_t len = std::strlen(sksl);
    if (len > 16384) {
        if (reasonOut) *reasonOut = "source.size() " + std::to_string(len) + " > 16384";
        return false;
    }
    int braceDepth = 0;
    std::vector<int> loopStack;
    int totalTrips = 0;
    const auto isIdentChar = [](char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_';
    };
    const auto skipWs = [&](size_t& idx) {
        while (idx < len && (sksl[idx] == ' ' || sksl[idx] == '\t' || sksl[idx] == '\n' || sksl[idx] == '\r')) idx++;
    };
    for (size_t i = 0; i < len;) {
        if (sksl[i] == '/' && i + 1 < len && sksl[i + 1] == '/') {
            i += 2;
            while (i < len && sksl[i] != '\n') i++;
            continue;
        }
        if (sksl[i] == '/' && i + 1 < len && sksl[i + 1] == '*') {
            i += 2;
            while (i + 1 < len && !(sksl[i] == '*' && sksl[i + 1] == '/')) i++;
            i = std::min(i + 2, len);
            continue;
        }
        const bool isFor = (i + 3 <= len && std::strncmp(sksl + i, "for", 3) == 0 &&
                            (i == 0 || !isIdentChar(sksl[i - 1])) && (i + 3 == len || !isIdentChar(sksl[i + 3])));
        const bool isWhile = (!isFor && i + 5 <= len && std::strncmp(sksl + i, "while", 5) == 0 &&
                              (i == 0 || !isIdentChar(sksl[i - 1])) && (i + 5 == len || !isIdentChar(sksl[i + 5])));
        if (isFor || isWhile) {
            size_t p = i + (isFor ? 3 : 5);
            skipWs(p);
            if (p < len && sksl[p] == '(') {
                const size_t parenStart = p + 1;
                int pd = 1;
                p++;
                while (p < len && pd > 0) {
                    if (sksl[p] == '(') pd++;
                    else if (sksl[p] == ')') pd--;
                    p++;
                }
                const size_t parenEnd = p > 0 ? p - 1 : p;
                if (isFor && parenEnd > parenStart) {
                    const std::string hdr(sksl + parenStart, parenEnd - parenStart);
                    const size_t eqPos = hdr.find('=');
                    const size_t semi1 = hdr.find(';');
                    const size_t semi2 = semi1 != std::string::npos ? hdr.find(';', semi1 + 1) : std::string::npos;
                    if (eqPos != std::string::npos && semi1 != std::string::npos && semi2 != std::string::npos && eqPos < semi1) {
                        char* endLo = nullptr;
                        const long loVal = std::strtol(hdr.c_str() + eqPos + 1, &endLo, 10);
                        if (endLo && endLo != hdr.c_str() + eqPos + 1) {
                            const std::string cond = hdr.substr(semi1 + 1, semi2 - semi1 - 1);
                            const size_t lePos = cond.find("<=");
                            const size_t ltPos = cond.find('<');
                            const size_t opPos = lePos != std::string::npos ? lePos : ltPos;
                            const int opLen = lePos != std::string::npos ? 2 : 1;
                            if (opPos != std::string::npos) {
                                char* endHi = nullptr;
                                const long hiVal = std::strtol(cond.c_str() + opPos + opLen, &endHi, 10);
                                if (endHi && endHi != cond.c_str() + opPos + opLen) {
                                    const long iters = std::max(0L, hiVal - loVal + (opLen == 2 ? 1L : 0L));
                                    totalTrips += (int)std::min(iters, 10000L);
                                    if (totalTrips > 16) {
                                        if (reasonOut) *reasonOut = "total loop iterations " + std::to_string(totalTrips) + " > 16";
                                        return false;
                                    }
                                }
                            }
                        }
                    }
                }
                skipWs(p);
                if (p < len && sksl[p] == '{') {
                    loopStack.push_back(braceDepth);
                    if (loopStack.size() > 1) {
                        if (reasonOut) *reasonOut = "nested loop depth > 1";
                        return false;
                    }
                    braceDepth++;
                    i = p + 1;
                    continue;
                }
            }
        }
        if (sksl[i] == '{') {
            braceDepth++;
        } else if (sksl[i] == '}') {
            braceDepth--;
            if (!loopStack.empty() && loopStack.back() == braceDepth) {
                loopStack.pop_back();
            }
        }
        i++;
    }
    return true;
}

sk_sp<SkRuntimeEffect> CompileCachedShader(const std::string& cacheKey, const char* sksl, std::string* errorOut = nullptr) {
    static std::mutex sCacheMu;
    static std::unordered_map<std::string, sk_sp<SkRuntimeEffect>> sCache;
    static std::unordered_map<std::string, std::string> sErrCache;
    static std::unordered_set<std::string> sLogged;
    const std::string fullKey = cacheKey + '\n' + (sksl ? sksl : "");
    {
        std::lock_guard<std::mutex> lock(sCacheMu);
        if (auto it = sCache.find(fullKey); it != sCache.end()) {
            return it->second;
        }
        if (auto eit = sErrCache.find(fullKey); eit != sErrCache.end()) {
            if (errorOut) *errorOut = eit->second;
            return nullptr;
        }
    }
    std::string fixed = FixAfterZGlobals(sksl);
    const std::string sanitized = SanitizeAndCapSksl(fixed.c_str());
    std::string guardReason;
    if (!CheckMaliShaderSafety(sanitized.c_str(), &guardReason)) {
        if (errorOut) *errorOut = guardReason;
        RecordRuntimeError(cacheKey, "AM_EFFECT_GUARD blocked shader: " + guardReason);
        std::lock_guard<std::mutex> lock(sCacheMu);
        if (sLogged.insert(cacheKey).second) {
            __android_log_print(ANDROID_LOG_WARN, "AM_EFFECT_GUARD", "Blocked unsafe shader (%s): %s",
                                cacheKey.c_str(), guardReason.c_str());
        }
        sErrCache.emplace(fullKey, std::move(guardReason));
        return nullptr;
    }
    auto result = SkRuntimeEffect::MakeForShader(SkString(sanitized.c_str()));
    sk_sp<SkRuntimeEffect> eff = std::move(result.effect);
    if (!eff) {
        std::string err = result.errorText.c_str();
        const size_t nl = err.find('\n');
        if (nl != std::string::npos) err.resize(nl);
        if (errorOut) *errorOut = err;
        RecordRuntimeError(cacheKey, "SkRuntimeEffect::MakeForShader failed: " + err);
        std::lock_guard<std::mutex> lock(sCacheMu);
        if (sLogged.insert(cacheKey).second) {
            __android_log_print(ANDROID_LOG_ERROR, "AMFX", "SkRuntimeEffect::MakeForShader FAILED (%s): %s",
                                cacheKey.c_str(), result.errorText.c_str());
        }
        sErrCache.emplace(fullKey, std::move(err));
        return nullptr;
    }
    {
        std::lock_guard<std::mutex> lock(sCacheMu);
        if (sLogged.insert(cacheKey).second) {
            __android_log_print(ANDROID_LOG_INFO, "AMFX", "SkRuntimeEffect::MakeForShader OK (%s)", cacheKey.c_str());
        }
        sCache.emplace(fullKey, eff);
    }
    return eff;
}

struct PooledSurfaceEntry {
    uintptr_t ctx = 0;
    int width = 0;
    int height = 0;
    sk_sp<SkSurface> surface;
};

class OffscreenSurfacePool {
public:
    static OffscreenSurfacePool& Instance() {
        static OffscreenSurfacePool pool;
        return pool;
    }

    sk_sp<SkSurface> acquire(SkCanvas* canvas, const SkImageInfo& info) {
        if (!canvas || info.width() <= 0 || info.height() <= 0) return nullptr;
        const uintptr_t ctx = reinterpret_cast<uintptr_t>(canvas->recordingContext());
        {
            std::lock_guard<std::mutex> lock(fMu);
            for (auto it = fPool.begin(); it != fPool.end(); ++it) {
                if (it->ctx == ctx && it->width == info.width() && it->height == info.height()) {
                    sk_sp<SkSurface> surf = std::move(it->surface);
                    fPool.erase(it);
                    return surf;
                }
            }
        }
        return canvas->makeSurface(info);
    }

    void release(uintptr_t ctx, int width, int height, sk_sp<SkSurface> surface) {
        if (!surface || width <= 0 || height <= 0) return;
        std::lock_guard<std::mutex> lock(fMu);
        constexpr size_t kMaxPooledSurfaces = 6;
        if (fPool.size() >= kMaxPooledSurfaces) {
            fPool.pop_front();
        }
        fPool.push_back({ctx, width, height, std::move(surface)});
    }

private:
    std::mutex fMu;
    std::list<PooledSurfaceEntry> fPool;
};

struct PooledSurfaceLease {
    uintptr_t ctx = 0;
    int width = 0;
    int height = 0;
    sk_sp<SkSurface> surface;

    PooledSurfaceLease() = default;
    PooledSurfaceLease(SkCanvas* canvas, const SkImageInfo& info)
        : ctx(canvas ? reinterpret_cast<uintptr_t>(canvas->recordingContext()) : 0),
          width(info.width()),
          height(info.height()),
          surface(OffscreenSurfacePool::Instance().acquire(canvas, info)) {}
    ~PooledSurfaceLease() {
        if (surface) OffscreenSurfacePool::Instance().release(ctx, width, height, std::move(surface));
    }
    PooledSurfaceLease(const PooledSurfaceLease&) = delete;
    PooledSurfaceLease& operator=(const PooledSurfaceLease&) = delete;
    PooledSurfaceLease(PooledSurfaceLease&& other) noexcept
        : ctx(other.ctx), width(other.width), height(other.height), surface(std::move(other.surface)) {
        other.ctx = 0;
        other.width = 0;
        other.height = 0;
    }
    PooledSurfaceLease& operator=(PooledSurfaceLease&& other) noexcept {
        if (this != &other) {
            if (surface) OffscreenSurfacePool::Instance().release(ctx, width, height, std::move(surface));
            ctx = other.ctx;
            width = other.width;
            height = other.height;
            surface = std::move(other.surface);
            other.ctx = 0;
            other.width = 0;
            other.height = 0;
        }
        return *this;
    }
};

const char* const kEdgeGlowEdges = R"(
uniform shader image;
uniform float dist;
uniform float gain;
uniform float flip;
float lum(float2 p) {
    half4 c = image.eval(p);
    return dot(float3(c.rgb), float3(0.2126, 0.7152, 0.0722));
}
half4 main(float2 p) {
    float s = dist;
    float a = lum(p + float2(-s, -s)), b = lum(p + float2(0.0, -s)), c = lum(p + float2(s, -s));
    float d = lum(p + float2(-s, 0.0)), f = lum(p + float2(s, 0.0));
    float g = lum(p + float2(-s, s)), h = lum(p + float2(0.0, s)), i = lum(p + float2(s, s));
    float gx = (c + 2.0 * f + i) - (a + 2.0 * d + g);
    float gy = (g + 2.0 * h + i) - (a + 2.0 * b + c);
    float w = clamp(gain * 0.25 * length(float2(gx, gy)), 0.0, 1.0);
    half4 src = image.eval(p);
    if (flip > 0.5) return half4(half3(half(1.0 - w) * src.a), src.a);
    return half4(src.rgb * half(w), src.a);
}
)";

sk_sp<SkImageFilter> EdgeGlowEdges(float dist, float threshold, bool invert, const SkRect& frame, sk_sp<SkImageFilter> input) {
    static const sk_sp<SkRuntimeEffect> edges = Compiled(kEdgeGlowEdges);
    if (!edges) return input;
    SkRuntimeShaderBuilder b(edges);
    b.uniform("dist") = std::max(dist, 0.0f);
    b.uniform("gain") = 7.0f / (0.5f + std::clamp(threshold, 0.0f, 0.5f));
    b.uniform("flip") = invert ? 1.0f : 0.0f;
    return SkImageFilters::RuntimeShader(b, std::max(dist, 0.0f) * 1.5f + 2, "image", SkImageFilters::Crop(frame, SkTileMode::kClamp, std::move(input)));
}

float GlowExtent(const std::function<float(const char*, int, float)>& v) {
    const float reach = std::max(v("radius", 0, 100), 0.0f) * kGlowReach;
    const float hard = std::clamp(v("hardness", 0, 0.5f), 0.0f, 1.0f);
    const float edge = std::min(reach / 4, 1.0f), grow = hard * reach - 0.5f * edge, soft = (1 - hard) * reach + edge;
    const float step = std::max(1.0f, (grow + soft + 1) / kGlowCells);
    return grow + soft + 1 + 2 * step + 4;
}

struct DistanceField {
    sk_sp<SkImageFilter> field;
    float reach;
    float grown;
};

DistanceField DistanceTo(sk_sp<SkImageFilter> input, float limit) {
    static const sk_sp<SkRuntimeEffect> rows = Compiled(kGlowRows), columns = Compiled(kGlowColumns);
    if (!rows || !columns) return {nullptr, 0, 0};
    const float step = std::max(1.0f, (limit + 1) / kGlowCells), cells = (limit + 1) / step;
    const SkSamplingOptions linear(SkFilterMode::kLinear);
    sk_sp<SkImageFilter> mask = input;
    float grown = 0;
    if (step > 1) {
        grown = std::ceil(step / 2);
        mask = SkImageFilters::MatrixTransform(SkMatrix::Scale(1 / step, 1 / step), linear, SkImageFilters::Dilate(grown, grown, input));
    }
    SkRuntimeShaderBuilder across(rows);
    across.uniform("n") = cells;
    SkRuntimeShaderBuilder down(columns);
    down.uniform("n") = cells;
    sk_sp<SkImageFilter> field = SkImageFilters::RuntimeShader(down, cells + 1, "image",
                                                               SkImageFilters::RuntimeShader(across, cells + 1, "image", mask));
    if (step > 1) field = SkImageFilters::MatrixTransform(SkMatrix::Scale(step, step), linear, field);
    return {field, cells * step, grown};
}

const char* const kOutlineMix = R"(
uniform shader image;
uniform shader outside;
uniform shader inside;
uniform float reachOut;
uniform float shiftOut;
uniform float reachIn;
uniform float shiftIn;
uniform float width;
uniform float bands;
uniform half4 tint;
float dist(half4 f, float reach, float shift) { return (float(f.r) + 1.0 - float(f.a)) * reach - shift; }
half4 main(float2 p) {
    half4 src = image.eval(p);
    float o = dist(outside.eval(p), reachOut, shiftOut);
    if (bands > 0.5) {
        float h = width * 0.5;
        if (src.a >= 0.5) {
            float i = dist(inside.eval(p), reachIn, shiftIn);
            half4 c = mix(src, half4(0.0, 0.0, 1.0, 1.0), half(clamp(width - i + 0.5, 0.0, 1.0)));
            return mix(c, half4(0.0, 1.0, 0.0, 1.0), half(clamp(h - i + 0.5, 0.0, 1.0)));
        }
        half4 c = half4(1.0, 0.0, 0.0, 1.0) * half(clamp(width - o + 0.5, 0.0, 1.0));
        return mix(c, half4(0.0, 1.0, 0.0, 1.0), half(clamp(h - o + 0.5, 0.0, 1.0)));
    }
    half k = o < width ? tint.a : 0.0;
    return src + half4(tint.rgb * k, k) * (1.0 - src.a);
}
)";

sk_sp<SkImageFilter> OutlineFilter(const std::function<float(const char*, int, float)>& v, sk_sp<SkImageFilter> input) {
    static const sk_sp<SkRuntimeEffect> mix = Compiled(kOutlineMix);
    const float width = std::clamp(v("radius", 0, 5), 0.0f, 400.0f);
    const int style = (int)std::lround(std::clamp(v("style", 0, 0), 0.0f, 2.0f));
    const SkColor4f tint = {std::clamp(v("color", 1, 0), 0.0f, 1.0f), std::clamp(v("color", 2, 0), 0.0f, 1.0f),
                            std::clamp(v("color", 3, 0), 0.0f, 1.0f), std::clamp(v("color", 0, 1), 0.0f, 1.0f)};
    if (!mix || !(width > 0)) return input;
    if (style == 1) {
        const float across = 2 * std::floor((width + 1) / 2) - 1, down = 2 * std::floor(width / 2);
        sk_sp<SkImageFilter> grown = SkImageFilters::Offset(1, 0, across > 0 || down > 0 ? SkImageFilters::Dilate(std::max(across, 0.0f), down, input) : input);
        return SkImageFilters::ColorFilter(SkColorFilters::Blend(tint, nullptr, SkBlendMode::kSrcIn), std::move(grown));
    }
    const DistanceField away = DistanceTo(input, width + 1);
    const float flip[20] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, 1};
    const DistanceField within = style == 2 ? DistanceTo(SkImageFilters::ColorFilter(SkColorFilters::Matrix(flip), input), width + 1) : away;
    if (!away.field || !within.field) return input;
    SkRuntimeShaderBuilder b(mix);
    b.uniform("reachOut") = away.reach;
    b.uniform("shiftOut") = 0.5f - away.grown;
    b.uniform("reachIn") = within.reach;
    b.uniform("shiftIn") = 0.5f - within.grown;
    b.uniform("width") = width;
    b.uniform("bands") = style == 2 ? 1.0f : 0.0f;
    b.uniform("tint") = SkV4{tint.fR, tint.fG, tint.fB, tint.fA};
    std::string_view names[] = {"image", "outside", "inside"};
    sk_sp<SkImageFilter> inputs[] = {input, away.field, within.field};
    return SkImageFilters::RuntimeShader(b, 0, names, inputs, 3);
}

sk_sp<SkImageFilter> GlowFilter(const std::function<float(const char*, int, float)>& v, sk_sp<SkImageFilter> input, bool behind) {
    static const sk_sp<SkRuntimeEffect> rows = Compiled(kGlowRows), columns = Compiled(kGlowColumns), mix = Compiled(kGlowMix);
    const float reach = std::max(v("radius", 0, 100), 0.0f) * kGlowReach;
    const float amount = std::clamp(v("alpha", 0, 0.75f), 0.0f, 1.0f);
    const float hard = std::clamp(v("hardness", 0, 0.5f), 0.0f, 1.0f);
    const float a = std::clamp(v("color", 0, 1), 0.0f, 1.0f);
    if (!rows || !columns || !mix || !(reach > 0) || !(amount * a > 0)) return input;
    const float edge = std::min(reach / 4, 1.0f), grow = hard * reach - 0.5f * edge, soft = (1 - hard) * reach + edge;
    const DistanceField away = DistanceTo(input, grow + soft);
    if (!away.field) return input;
    SkRuntimeShaderBuilder b(mix);
    b.uniform("reach") = away.reach;
    b.uniform("shift") = (v("spread", 0, 0) > 0.5f ? -0.05f : 0.5f) - away.grown;
    b.uniform("imported") = v("spread", 0, 0);
    b.uniform("grow") = grow;
    b.uniform("soft") = soft;
    b.uniform("amount") = amount;
    b.uniform("mode") = behind ? std::clamp(std::round(v("blendMode", 0, 2)), 0.0f, 2.0f) : 0.0f;
    b.uniform("tint") = SkV4{std::clamp(v("color", 1, 1), 0.0f, 1.0f), std::clamp(v("color", 2, 1), 0.0f, 1.0f),
                             std::clamp(v("color", 3, 0.667f), 0.0f, 1.0f), a};
    std::string_view names[] = {"image", "field", "backdrop"};
    sk_sp<SkImageFilter> inputs[] = {input, away.field, behind ? nullptr : SkImageFilters::Empty()};
    return SkImageFilters::RuntimeShader(b, 0, names, inputs, 3);
}

SkM44 Orientation(const Layer& layer, double timeMs) {
    Placement p;
    if (!layer.sight.layers || !SeenPlacement(layer, timeMs, &p)) return SkM44();
    const SkM44 camera = layer.projected ? SkM44() : p.turn;
    if (p.tilt == SkM44()) return camera;
    const float r = p.rotation * 3.14159265f / 180;
    const SkM44 own = SkM44::Rotate({0, 0, 1}, r) * p.tilt * SkM44::Rotate({0, 0, 1}, -r);
    return camera == SkM44() ? own : camera * own;
}

SkM44 Columns3(float a, float b, float c, float d, float e, float f, float g, float h, float i) {
    return SkM44(a, d, g, 0, b, e, h, 0, c, f, i, 0, 0, 0, 0, 1);
}

SkM44 TurnOf(float x, float y, float z) {
    const float k = 3.14159265f / 180;
    const float cx = std::cos(x * k), sx = std::sin(x * k), cy = std::cos(y * k), sy = std::sin(y * k), cz = std::cos(z * k), sz = std::sin(z * k);
    return Columns3(cz, -sz, 0, sz, cz, 0, 0, 0, 1) * Columns3(cy, 0, sy, 0, 1, 0, -sy, 0, cy) * Columns3(1, 0, 0, 0, cx, -sx, 0, sx, cx);
}

SkM44 SpinOf(float degrees) {
    const float a = degrees * 3.14159265f / 180;
    return Columns3(std::cos(a), -std::sin(a), 0, std::sin(a), std::cos(a), 0, 0, 0, 1);
}

std::vector<float> columns3(const SkM44& m) {
    return {m.rc(0, 0), m.rc(1, 0), m.rc(2, 0), m.rc(0, 1), m.rc(1, 1), m.rc(2, 1), m.rc(0, 2), m.rc(1, 2), m.rc(2, 2)};
}

sk_sp<SkImageFilter> BoxPass(sk_sp<SkImageFilter> input, float reach, SkV2 dir, SkV2 shift) {
    static const sk_sp<SkRuntimeEffect> effect = SkRuntimeEffect::MakeForShader(SkString(R"(
uniform shader image;
uniform float2 dir;
uniform float2 shift;
uniform float reach;
half4 main(float2 p) {
    float n = floor(reach);
    float f = reach - n;
    float2 c = p + shift;
    float4 sum = float4(0.0);
    float total = 0.0;
    float step = max(1.0, (n + 1.0) / 16.0);
    for (int i = 1; i <= 16; i++) {
        float k = float(i) * step;
        if (k > n + 1.0) break;
        float w = k <= n ? 1.0 : f;
        float2 o = dir * (k - 0.5);
        sum += w * (float4(image.eval(c + o)) + float4(image.eval(c - o)));
        total += 2.0 * w;
    }
    return half4(total > 0.0 ? sum / total : float4(image.eval(p)));
}
)")).effect;
    if (!effect) return input;
    SkRuntimeShaderBuilder b(effect);
    b.uniform("dir") = dir;
    b.uniform("shift") = shift;
    b.uniform("reach") = reach;
    return SkImageFilters::RuntimeShader(b, reach + 1, "image", std::move(input));
}

sk_sp<SkImageFilter> TapPass(sk_sp<SkImageFilter> input, float count, float first, float spacing, SkV2 dir, const SkRect& screen) {
    static const sk_sp<SkRuntimeEffect> effect = SkRuntimeEffect::MakeForShader(SkString(R"(
uniform shader image;
uniform float2 dir;
uniform float count;
uniform float first;
uniform float spacing;
uniform float4 screen;
half4 main(float2 p) {
    float2 lo = screen.xy + 0.5;
    float2 hi = screen.zw - 0.5;
    float4 sum = float4(0.0);
    float sampleCount = clamp(ceil(count), 1.0, 16.0);
    float step = max(1.0, count / sampleCount);
    for (int i = 0; i < 16; i++) {
        float k = float(i);
        if (k >= sampleCount) break;
        sum += float4(image.eval(clamp(p + dir * (first + k * step * spacing), lo, hi)));
    }
    return half4(sum / sampleCount);
}
)")).effect;
    if (!effect) return input;
    SkRuntimeShaderBuilder b(effect);
    b.uniform("dir") = dir;
    b.uniform("count") = count;
    b.uniform("first") = first;
    b.uniform("spacing") = spacing;
    b.uniform("screen") = SkV4{screen.left(), screen.top(), screen.right(), screen.bottom()};
    return SkImageFilters::RuntimeShader(b, std::abs(first) + count * spacing + 1, "image", std::move(input));
}

sk_sp<SkImageFilter> DeepGlowLight(sk_sp<SkImageFilter> input, float threshold, float knee) {
    static const sk_sp<SkRuntimeEffect> effect = SkRuntimeEffect::MakeForShader(SkString(R"(
uniform shader image;
uniform float threshold;
uniform float knee;
half4 main(float2 p) {
    float4 c = float4(image.eval(p));
    if (c.a <= 0.0) return half4(0.0);
    float3 s = clamp(c.rgb / c.a, 0.0, 1.0);
    float l = dot(s, float3(0.2126, 0.7152, 0.0722));
    float k = max(knee, 0.0001);
    float x = clamp(l - threshold + k, 0.0, 2.0 * k);
    float w = clamp(max(x * x / (4.0 * k), l - threshold) / max(l, 0.0001), 0.0, 1.0);
    return half4(half3(sqrt(s * s * (s * 0.2 + 0.8) * w) * c.a), half(c.a));
})")).effect;
    if (!effect) return input;
    SkRuntimeShaderBuilder b(effect);
    b.uniform("threshold") = threshold;
    b.uniform("knee") = knee;
    return SkImageFilters::RuntimeShader(b, 0.0f, "image", std::move(input));
}

sk_sp<SkImageFilter> FeatherAlpha(sk_sp<SkImageFilter> input, float radius, float iterations, const SkRect& screen) {
    static const float lit[20] = {0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
    static const float inward[20] = {0, 0, 0, 2, -1, 0, 0, 0, 2, -1, 0, 0, 0, 2, -1, 0, 0, 0, 2, -1};
    static const float spread[5] = {1.0f, 1.35f, 1.3f, 1.45f, 1.45f};
    static const float settle[5] = {1.0f, 0.65f, 0.85f, 0.85f, 0.8f};
    const float steps = std::max(iterations, 1.0f);
    const int n = std::clamp((int)std::lround(steps), 1, 6);
    const int row = std::min(n, 5) - 1;
    const float r = std::max(radius, 0.0f) / steps;
    const auto box = [](sk_sp<SkImageFilter> in, float reach) {
        reach = std::min(reach, 128.0f);
        return reach > 0 ? BoxPass(BoxPass(std::move(in), reach, {1, 0}, {0, 0}), reach, {0, 1}, {0, 0}) : in;
    };
    sk_sp<SkImageFilter> a = SkImageFilters::Crop(screen, SkTileMode::kClamp, SkImageFilters::ColorFilter(SkColorFilters::Matrix(lit), std::move(input)));
    for (int k = 1; k < n; k++) a = SkImageFilters::ColorFilter(SkColorFilters::Matrix(inward), box(std::move(a), spread[row] * r));
    return box(std::move(a), settle[row] * r);
}

sk_sp<SkImageFilter> BuiltInFilter(const std::string& id, const std::function<float(const char*, int, float)>& v,
                                   sk_sp<SkImageFilter> input, const SkRect& screen) {
    if (id == "absent.boxblur" || id == "absent.gaussianblur") {
        const float k = v("scale", 0, id == "absent.boxblur" ? 329 : 196);
        return BuiltInFilter("absent.blur", [&](const char* name, int i, float d) {
            return strcmp(name, "strength") ? v(name, i, d) : v(name, i, 0.15f) * k;
        }, std::move(input), screen);
    }
    if (id == "absent.blur") {
        float sigma = std::max(v("strength", 0, 10), 0.0f) / 3;
        const float shape = v("shape", 0, 0), iterations = std::clamp(v("iterations", 0, 3), 1.0f, 8.0f);
        if (shape > 0.5f && shape < 1.5f && v("style", 0, 0) > 0.5f) {
            const float n = std::clamp(std::floor(std::max(v("strength", 0, 10), 0.0f) / 3.75f + 0.001f), 1.0f, 64.0f);
            return TapPass(TapPass(input, 2 * n, -0.84375f * n, 0.84375f, {1, 0}, screen), 2 * n, 1.5f - 1.5f * n, 1.5f, {0, 1}, screen);
        }
        if (shape > 1.5f) {
            constexpr float baseVariance = 170, passVariance = 445, referencePasses = 5;
            sigma *= std::sqrt((baseVariance + passVariance / iterations) / (baseVariance + passVariance / referencePasses));
        }
        if (shape < 0.5f && v("style", 0, 0) > 0.5f) {
            const int passes = (int)std::lround(iterations);
            const float reach = std::min(std::max(v("strength", 0, 10), 0.0f) / passes, 128.0f);
            if (!(reach > 0)) return input;
            for (int i = 0; i < passes; i++) input = BoxPass(BoxPass(input, reach, {1, 0}, {-0.5f, 0}), reach, {0, 1}, {0, -0.5f});
            return input;
        }
        if (shape > 0.5f && (shape < 1.5f || iterations <= 1.0f)) {
            const float reach = std::min(shape > 1.5f ? sigma * std::sqrt(3.0f) : sigma, 128.0f);
            return reach > 0 ? BoxPass(BoxPass(input, reach, {1, 0}, {-0.5f, 0}), reach, {0, 1}, {0, 0.5f}) : input;
        }
        return sigma > 0 ? SkImageFilters::Blur(sigma, sigma, SkTileMode::kDecal, input) : input;
    }
    const float length = std::max(v("length", 0, 40), 0.0f), angle = v("angle", 0, 0);
    if (!(length > 0) || !std::isfinite(angle)) return input;
    const SkSamplingOptions linear(SkFilterMode::kLinear);
    auto turned = SkImageFilters::MatrixTransform(SkMatrix::RotateDeg(-angle), linear, input);
    auto blurred = SkImageFilters::Blur(length * 0.3f, 0, SkTileMode::kDecal, turned);
    return SkImageFilters::MatrixTransform(SkMatrix::RotateDeg(angle), linear, blurred);
}

const int kDiffuse = 12, kMethods = 23, kExact = 4, kMaxColors = 512;

thread_local Upload tUpload;
thread_local float tPixel = 1, tOuter = 0, tEffectScale = 1;

sk_sp<SkImage> OnGpu(const sk_sp<SkImage>& image) {
    return image && tUpload ? tUpload(image) : image;
}

sk_sp<SkImage> Rgba(int w, int h, const void* pixels, SkAlphaType alpha, sk_sp<SkColorSpace> space = nullptr) {
    const SkImageInfo info = SkImageInfo::Make(w, h, kRGBA_8888_SkColorType, alpha, std::move(space));
    return SkImages::RasterFromData(info, SkData::MakeWithCopy(pixels, (size_t)w * h * 4), (size_t)w * 4);
}

sk_sp<SkImage> Owned(std::vector<uint8_t>&& pixels, int w, int h) {
    auto* held = new std::vector<uint8_t>(std::move(pixels));
    sk_sp<SkData> data = SkData::MakeWithProc(held->data(), held->size(), [](const void*, void* context) { delete static_cast<std::vector<uint8_t>*>(context); }, held);
    const SkImageInfo info = SkImageInfo::Make(w, h, kRGBA_8888_SkColorType, kUnpremul_SkAlphaType, SkColorSpace::MakeSRGB());
    return SkImages::RasterFromData(info, std::move(data), (size_t)w * 4);
}

int Gap(uint32_t c, int r, int g, int b) {
    const int dr = (int)(c >> 16 & 255) - r, dg = (int)(c >> 8 & 255) - g, db = (int)(c & 255) - b;
    return dr * dr + dg * dg + db * db;
}

uint32_t Closest(const std::vector<uint32_t>& colors, int r, int g, int b, uint32_t* second = nullptr) {
    int best = INT_MAX, next = INT_MAX;
    uint32_t out = 0, after = 0;
    for (uint32_t c : colors) {
        const int d = Gap(c, r, g, b);
        if (d < best) next = best, after = out, best = d, out = c;
        else if (d < next) next = d, after = c;
    }
    if (second) *second = next == INT_MAX ? out : after;
    return out;
}

}

struct Palette {
    std::vector<uint32_t> colors;
    float spread = 1;
    mutable std::once_flag built;
    mutable std::vector<uint32_t> table;
    mutable sk_sp<SkImage> lut;

    void build() const;
    sk_sp<SkImage> image() const {
        build();
        return lut;
    }
    uint32_t nearest(int r, int g, int b) const {
        if (colors.size() <= (size_t)kExact) return Closest(colors, r, g, b);
        build();
        const auto level = [](int v) { return (v * 31 + 127) / 255; };
        const size_t at = 2 * (size_t)((level(b) * 32 + level(g)) * 32 + level(r));
        return Gap(table[at], r, g, b) <= Gap(table[at + 1], r, g, b) ? table[at] : table[at + 1];
    }
};

void Palette::build() const {
    std::call_once(built, [this] {
        table.resize(2 * 32 * 32 * 32);
        std::vector<uint32_t> pixels(256 * 128);
        for (int b = 0; b < 32; b++) {
            for (int g = 0; g < 32; g++) {
                for (int r = 0; r < 32; r++) {
                    uint32_t second = 0;
                    const uint32_t c = Closest(colors, (r * 255 + 15) / 31, (g * 255 + 15) / 31, (b * 255 + 15) / 31, &second);
                    table[2 * ((b * 32 + g) * 32 + r)] = c;
                    table[2 * ((b * 32 + g) * 32 + r) + 1] = second;
                    pixels[(b / 8 * 32 + g) * 256 + b % 8 * 32 + r] = 0xff000000u | (c >> 16 & 0xff) | (c & 0xff00) | (c & 0xff) << 16;
                }
            }
        }
        lut = Rgba(256, 128, pixels.data(), kOpaque_SkAlphaType);
    });
}

namespace {

std::vector<uint32_t> ParseColors(const std::string& text) {
    std::vector<uint32_t> out;
    uint32_t v = 0;
    int digits = 0;
    const auto end = [&] {
        if (digits == 6 && out.size() < (size_t)kMaxColors && std::find(out.begin(), out.end(), v) == out.end()) out.push_back(v);
        v = 0, digits = 0;
    };
    for (char c : text) {
        const int h = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
        if (h < 0) end();
        else if (++digits <= 6) v = v * 16 + (uint32_t)h;
    }
    end();
    return out;
}

std::shared_ptr<const Palette> MakePalette(std::vector<uint32_t> colors) {
    auto p = std::make_shared<Palette>();
    p->colors = std::move(colors);
    std::vector<int> gaps;
    for (size_t i = 0; i < p->colors.size(); i++) {
        int gap = 255;
        for (size_t j = 0; j < p->colors.size(); j++) {
            if (i == j) continue;
            const uint32_t a = p->colors[i], b = p->colors[j];
            gap = std::min(gap, std::max({std::abs((int)(a >> 16 & 255) - (int)(b >> 16 & 255)), std::abs((int)(a >> 8 & 255) - (int)(b >> 8 & 255)),
                                          std::abs((int)(a & 255) - (int)(b & 255))}));
        }
        gaps.push_back(gap);
    }
    std::nth_element(gaps.begin(), gaps.begin() + gaps.size() / 2, gaps.end());
    p->spread = std::clamp(gaps[gaps.size() / 2] / 255.0f, 1 / 255.0f, 1.0f);
    return p;
}

std::shared_ptr<const Palette> PaletteFor(std::vector<uint32_t> colors) {
    static std::mutex lock;
    static std::map<std::vector<uint32_t>, std::shared_ptr<const Palette>> made;
    if (colors.empty()) colors = {0x000000, 0xffffff};
    std::lock_guard<std::mutex> hold(lock);
    if (auto found = made.find(colors); found != made.end()) return found->second;
    if (made.size() >= 24) made.clear();
    auto p = MakePalette(colors);
    made[std::move(colors)] = p;
    return p;
}

struct GlyphAtlas {
    sk_sp<SkImage> image;
    int count = 0, columns = 1;
    float width = 1, height = 1;
};

std::shared_ptr<const GlyphAtlas> AtlasFor(const std::string& characters, float cell) {
    static const int ladder[] = {4, 5, 6, 7, 8, 9, 10, 11, 12, 14, 16, 18, 20, 22, 24, 28, 32, 36, 40, 44, 48, 56, 64, 72, 80, 96, 112, 128};
    const int wanted = std::clamp((int)std::lround(std::isfinite(cell) ? cell : 12.0f), 4, 128);
    const int w = *std::lower_bound(std::begin(ladder), std::end(ladder), wanted), h = (int)std::lround(w * 1.6f);
    const std::string key = std::to_string(w) + "\n" + characters;
    static std::mutex lock;
    static std::map<std::string, std::shared_ptr<const GlyphAtlas>> made;
    {
        std::lock_guard<std::mutex> hold(lock);
        if (auto found = made.find(key); found != made.end()) return found->second;
    }
    std::vector<uint32_t> ramp;
    for (uint32_t c : textanim::CodePoints(characters)) {
        if (c >= 32 && c != 0x7F && ramp.size() < 256 && std::find(ramp.begin(), ramp.end(), c) == ramp.end()) ramp.push_back(c);
    }
    if (ramp.empty()) ramp = {' ', '.', ':', '-', '=', '+', '*', '#', '%', '@'};
    SkFont base(MonoFace('M'), 100);
    base.setEdging(SkFont::Edging::kAntiAlias);
    SkFontMetrics m;
    base.getMetrics(&m);
    const SkGlyphID em = base.unicharToGlyph('M');
    SkScalar advance = 0;
    base.getWidths({&em, 1}, {&advance, 1});
    base.setSize(98 * std::min(w / std::max(advance, 1.0f), h / std::max(m.fDescent - m.fAscent, 1.0f)));
    base.getMetrics(&m);
    const float baseline = (h - (m.fDescent - m.fAscent)) / 2 - m.fAscent;
    const auto draw = [&](SkCanvas* c, uint32_t ch, float x, float y) {
        SkFont font = base;
        font.setTypeface(MonoFace((int32_t)ch));
        const SkGlyphID g = font.unicharToGlyph((SkUnichar)ch);
        SkPaint paint;
        paint.setColor(SK_ColorWHITE);
        paint.setAntiAlias(true);
        c->save();
        c->translate(x, y);
        if (ch >= 0x2580 && ch <= 0x259F) {
            SkRect box;
            font.getBounds({&g, 1}, {&box, 1}, nullptr);
            if (!box.isEmpty()) c->concat(SkMatrix::RectToRect(box, SkRect::MakeIWH(w, h), SkMatrix::kFill_ScaleToFit));
            const SkPoint at = {0, 0};
            c->drawGlyphs({&g, 1}, {&at, 1}, {0, 0}, font, paint);
        } else {
            SkScalar a = 0;
            font.getWidths({&g, 1}, {&a, 1});
            const SkPoint at = {(w - a) / 2, baseline};
            c->drawGlyphs({&g, 1}, {&at, 1}, {0, 0}, font, paint);
        }
        c->restore();
    };
    std::vector<std::pair<double, uint32_t>> order;
    sk_sp<SkSurface> one = SkSurfaces::Raster(SkImageInfo::MakeA8(w, h));
    if (!one) return nullptr;
    SkPixmap pixels;
    for (uint32_t ch : ramp) {
        one->getCanvas()->clear(SK_ColorTRANSPARENT);
        draw(one->getCanvas(), ch, 0, 0);
        double sum = 0;
        if (one->peekPixels(&pixels)) {
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) sum += *pixels.addr8(x, y);
        }
        order.push_back({sum, ch});
    }
    std::stable_sort(order.begin(), order.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
    for (uint32_t ch : {(uint32_t)'|', (uint32_t)'-', (uint32_t)'/', (uint32_t)'\\'}) order.push_back({0, ch});
    auto atlas = std::make_shared<GlyphAtlas>();
    atlas->count = (int)ramp.size();
    atlas->columns = std::min(16, (int)order.size());
    atlas->width = (float)w;
    atlas->height = (float)h;
    const int rows = ((int)order.size() + atlas->columns - 1) / atlas->columns;
    sk_sp<SkSurface> sheet = SkSurfaces::Raster(SkImageInfo::MakeN32Premul(atlas->columns * w, rows * h));
    if (!sheet) return nullptr;
    sheet->getCanvas()->clear(SK_ColorTRANSPARENT);
    for (size_t i = 0; i < order.size(); i++) draw(sheet->getCanvas(), order[i].second, (float)(i % atlas->columns * w), (float)(i / atlas->columns * h));
    atlas->image = sheet->makeImageSnapshot();
    std::lock_guard<std::mutex> hold(lock);
    if (made.size() >= 48) made.clear();
    made[key] = atlas;
    return atlas;
}

std::string Characters(const LayerEffect& e, const std::map<std::string, Anim>* defaults, const std::map<std::string, std::string>& texts, float t) {
    static const char* const sets[] = {
        " !\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_`abcdefghijklmnopqrstuvwxyz{|}~",
        " .:-=+*#%@", " \u2591\u2592\u2593\u2588", " 01"};
    const int set = std::clamp((int)std::lround(Value(e, defaults, "charset", 0, t, 0)), 0, 4);
    if (set < 4) return sets[set];
    const Property* p = e.prop("characters");
    const auto fallback = texts.find("characters");
    return p ? p->text : fallback == texts.end() ? std::string() : fallback->second;
}

int BayerRank(int x, int y, int n) {
    if (n == 1) return 0;
    const int h = n / 2, base[4] = {0, 2, 3, 1};
    return 4 * BayerRank(x % h, y % h, h) + base[(y / h) % 2 * 2 + (x / h) % 2];
}

std::vector<uint8_t> Ranked(int w, int h, const std::vector<float>& key) {
    std::vector<int> order(w * h);
    for (int i = 0; i < w * h; i++) order[i] = i;
    std::stable_sort(order.begin(), order.end(), [&](int a, int b) { return key[a] < key[b]; });
    std::vector<uint8_t> out(w * h);
    for (int r = 0; r < w * h; r++) out[order[r]] = (uint8_t)std::lround((r + 0.5f) / (w * h) * 255);
    return out;
}

sk_sp<SkImage> MatrixFor(int method) {
    static std::mutex lock;
    static std::array<sk_sp<SkImage>, kMethods> made;
    method = std::clamp(method, 0, kMethods - 1);
    std::lock_guard<std::mutex> hold(lock);
    if (made[method]) return made[method];
    int w = 1, h = 1;
    std::vector<float> key = {0};
    const auto grid = [&](int gw, int gh, const std::function<float(int, int)>& f) {
        w = gw, h = gh, key.assign(gw * gh, 0);
        for (int y = 0; y < gh; y++) for (int x = 0; x < gw; x++) key[y * gw + x] = f(x, y);
    };
    const int lines[4] = {2, 0, 1, 3}, spread[4] = {0, 2, 1, 3};
    switch (method) {
        case 3: grid(2, 2, [](int x, int y) { return (float)BayerRank(x, y, 2); }); break;
        case 4: grid(3, 3, [](int x, int y) { const int m[9] = {2, 6, 3, 5, 0, 8, 1, 7, 4}; return (float)m[y * 3 + x]; }); break;
        case 5: grid(4, 4, [](int x, int y) { return (float)BayerRank(x, y, 4); }); break;
        case 7: grid(4, 4, [](int x, int y) { return std::hypot(x - 1.5f, y - 1.5f) + std::atan2(y - 1.5f, x - 1.5f) * 0.001f; }); break;
        case 8: grid(8, 8, [](int x, int y) { return std::hypot(x - 3.5f, y - 3.5f) + std::atan2(y - 3.5f, x - 3.5f) * 0.001f; }); break;
        case 9: grid(4, 4, [&](int x, int y) { return (float)(lines[y] * 4 + spread[x]); }); break;
        case 10: grid(4, 4, [&](int x, int y) { return (float)(lines[x] * 4 + spread[y]); }); break;
        case 11: grid(4, 4, [&](int x, int y) { return (float)(lines[(x + y) % 4] * 4 + spread[x]); }); break;
        default: if (method >= 5) grid(8, 8, [](int x, int y) { return (float)BayerRank(x, y, 8); }); break;
    }
    const std::vector<uint8_t> ranks = method < 2 ? std::vector<uint8_t>{128} : method == 2 ? std::vector<uint8_t>{64, 191, 191, 64} : Ranked(w, h, key);
    if (method == 2) w = h = 2;
    std::vector<uint32_t> pixels(w * h);
    for (int i = 0; i < w * h; i++) pixels[i] = 0xff000000u | ranks[i] * 0x010101u;
    made[method] = Rgba(w, h, pixels.data(), kOpaque_SkAlphaType);
    return made[method];
}

struct Tap { int dx, dy, weight; };
struct Kernel { int divisor; std::vector<Tap> taps; };

const Kernel& KernelFor(int method) {
    static const std::vector<Kernel> kernels = {
        {16, {{1, 0, 7}, {-1, 1, 3}, {0, 1, 5}, {1, 1, 1}}},
        {8, {{1, 0, 3}, {0, 1, 3}, {1, 1, 2}}},
        {4, {{1, 0, 2}, {-1, 1, 1}, {0, 1, 1}}},
        {16, {{1, 0, 7}, {-2, 1, 1}, {-1, 1, 3}, {0, 1, 5}}},
        {16, {{1, 0, 8}, {-3, 1, 1}, {-2, 1, 1}, {-1, 1, 2}, {0, 1, 4}}},
        {48, {{1, 0, 7}, {2, 0, 5}, {-2, 1, 3}, {-1, 1, 5}, {0, 1, 7}, {1, 1, 5}, {2, 1, 3}, {-2, 2, 1}, {-1, 2, 3}, {0, 2, 5}, {1, 2, 3}, {2, 2, 1}}},
        {42, {{1, 0, 8}, {2, 0, 4}, {-2, 1, 2}, {-1, 1, 4}, {0, 1, 8}, {1, 1, 4}, {2, 1, 2}, {-2, 2, 1}, {-1, 2, 2}, {0, 2, 4}, {1, 2, 2}, {2, 2, 1}}},
        {32, {{1, 0, 8}, {2, 0, 4}, {-2, 1, 2}, {-1, 1, 4}, {0, 1, 8}, {1, 1, 4}, {2, 1, 2}}},
        {32, {{1, 0, 5}, {2, 0, 3}, {-2, 1, 2}, {-1, 1, 4}, {0, 1, 5}, {1, 1, 4}, {2, 1, 2}, {-1, 2, 2}, {0, 2, 3}, {1, 2, 2}}},
        {16, {{1, 0, 4}, {2, 0, 3}, {-2, 1, 1}, {-1, 1, 2}, {0, 1, 3}, {1, 1, 2}, {2, 1, 1}}},
        {8, {{1, 0, 1}, {2, 0, 1}, {-1, 1, 1}, {0, 1, 1}, {1, 1, 1}, {0, 2, 1}}},
    };
    return kernels[std::clamp(method - kDiffuse, 0, (int)kernels.size() - 1)];
}

void Diffuse(std::vector<uint8_t>* rgba, int w, int h, const Palette& palette, int method, float strength, float amount) {
    const Kernel& kernel = KernelFor(method);
    struct Share { int dx, dy; float k; };
    std::vector<Share> shares;
    for (const Tap& tap : kernel.taps) shares.push_back({tap.dx, tap.dy, strength * tap.weight / kernel.divisor});
    const bool whole = amount >= 1;
    std::vector<float> error((size_t)3 * w * 3, 0.0f);
    for (int y = 0; y < h; y++) {
        float* rows[3] = {&error[(size_t)(y % 3) * w * 3], &error[(size_t)((y + 1) % 3) * w * 3], &error[(size_t)((y + 2) % 3) * w * 3]};
        std::fill(rows[2], rows[2] + (size_t)w * 3, 0.0f);
        for (int x = 0; x < w; x++) {
            uint8_t* px = rgba->data() + ((size_t)y * w + x) * 4;
            if (px[3] == 0) continue;
            float v[3], e[3];
            for (int c = 0; c < 3; c++) v[c] = std::clamp(px[c] + rows[0][x * 3 + c], 0.0f, 255.0f);
            const uint32_t q = palette.nearest((int)(v[0] + 0.5f), (int)(v[1] + 0.5f), (int)(v[2] + 0.5f));
            const int out[3] = {(int)(q >> 16 & 255), (int)(q >> 8 & 255), (int)(q & 255)};
            for (int c = 0; c < 3; c++) {
                e[c] = v[c] - out[c];
                px[c] = whole ? (uint8_t)out[c] : (uint8_t)(px[c] + (out[c] - px[c]) * amount + 0.5f);
            }
            for (const Share& share : shares) {
                const int nx = x + share.dx;
                if (nx < 0 || nx >= w || y + share.dy >= h) continue;
                float* to = rows[share.dy] + nx * 3;
                to[0] += e[0] * share.k, to[1] += e[1] * share.k, to[2] += e[2] * share.k;
            }
        }
    }
}

}

std::string EffectRuntime::load(const std::string& xml) {
    std::string error;
    auto root = ParseXml(xml, &error);
    if (!root || root->name != "effect" || !root->attr("id")) return "shader error: bad definition " + error;
    Definition d;
    const std::string id = root->attr("id");
    int stageCounter = 0;
    for (const auto& c : root->children) {
        if (c->name == "param" && c->attr("name")) {
            d.defaults[c->attr("name")] = ParseAnimNode(c.get());
            d.paramOrder.push_back(c->attr("name"));
            if (c->attr("value")) d.texts[c->attr("name")] = c->attr("value");
            if ((c->attr("type") && std::string(c->attr("type")) == "color") ||
                (c->attr("value") && c->attr("value")[0] == '#')) {
                d.colorParams.insert(c->attr("name"));
            }
            if (const char* sh = c->attr("shader"); sh && *sh) d.paramMap[sh] = c->attr("name");
        } else if (c->name == "stage" && c->attr("sksl")) {
            const char* sSksl = c->attr("sksl");
            auto isNovaGlsl = [](const char* src) {
                if (!src || !*src) return false;
                std::string_view sv(src);
                return sv.find("#define") != std::string_view::npos ||
                       sv.find("void main(") != std::string_view::npos ||
                       sv.find("void main (") != std::string_view::npos ||
                       sv.find("gl_FragColor") != std::string_view::npos ||
                       sv.find("uniform sampler2D") != std::string_view::npos;
            };
            if (isNovaGlsl(sSksl)) {
                nova_gl::PassConfig pass;
                pass.name = "stage_" + std::to_string(stageCounter++);
                pass.outputBuffer = (c->attr("target") && *c->attr("target")) ? c->attr("target") : "output";
                if (const char* rawDs = c->attr("downsample"); rawDs && *rawDs) {
                    const float parsed = std::strtof(rawDs, nullptr);
                    if (std::isfinite(parsed) && parsed > 0.0f) pass.scale = parsed;
                }
                pass.fragmentBody = sSksl;
                d.novaPasses.push_back(std::move(pass));
                continue;
            }
            const std::string stageKey = id + "#s" + std::to_string(stageCounter++);
            std::string compileErr;
            sk_sp<SkRuntimeEffect> shader = CompileCachedShader(stageKey, sSksl, &compileErr);
            if (!shader) {
                return "shader error: " + (compileErr.empty() ? std::string("compile failed") : compileErr);
            }
            if (shader->findChild("backdrop") || shader->findChild("amzt_backdrop")) d.backdrop = true;
            if (shader->findChild("below") || shader->findChild("amzt_below")) d.below = true;
            if ((shader->findUniform("time") && Mentions(sSksl, "time") > 1) ||
                shader->findUniform("uTime") || shader->findUniform("iTime") ||
                shader->findUniform("uProgress") || shader->findUniform("progress")) {
                d.timed = true;
            }
            float ds = 1.0f;
            if (const char* rawDs = c->attr("downsample"); rawDs && *rawDs) {
                const float parsed = std::strtof(rawDs, nullptr);
                if (std::isfinite(parsed) && parsed > 0.0f) ds = parsed;
            }
            Stage st;
            st.shader = std::move(shader);
            st.target = c->attr("target") ? c->attr("target") : "";
            st.downsample = ds;
            d.stages.push_back(std::move(st));
        } else if (c->name == "passes") {
            for (const auto& p : c->children) {
                if (p->name != "pass") continue;
                nova_gl::PassConfig pass;
                pass.name = p->attr("name") ? p->attr("name") : ("pass_" + std::to_string(d.novaPasses.size()));
                pass.outputBuffer = p->attr("output") ? p->attr("output") : "output";
                if (const char* rawScale = p->attr("scale"); rawScale && *rawScale) {
                    const float parsed = std::strtof(rawScale, nullptr);
                    if (std::isfinite(parsed) && parsed > 0.0f) pass.scale = parsed;
                } else if (const char* rawDs = p->attr("downsample"); rawDs && *rawDs) {
                    const float parsed = std::strtof(rawDs, nullptr);
                    if (std::isfinite(parsed) && parsed > 0.0f) pass.scale = parsed;
                }
                if (const char* rawIn = p->attr("input"); rawIn && *rawIn) {
                    pass.inputBuffers.push_back(rawIn);
                }
                for (const auto& pc : p->children) {
                    if (pc->name == "fragment" || pc->name == "glsl") {
                        pass.fragmentBody = pc->text;
                    }
                }
                if (pass.fragmentBody.empty() && p->attr("fragment")) {
                    pass.fragmentBody = p->attr("fragment");
                }
                if (!pass.fragmentBody.empty()) {
                    d.novaPasses.push_back(std::move(pass));
                }
            }
        }
    }
    if (const char* iter = root->attr("iterations"); iter && *iter) {
        char* endPtr = nullptr;
        const long parsed = std::strtol(iter, &endPtr, 10);
        if (endPtr && *endPtr == '\0' && parsed > 0) d.iterFixed = (int)std::clamp(parsed, 1L, 6L);
        else d.iterParam = iter;
    }
    if (const char* pad = root->attr("pad"); pad && *pad) {
        d.padExpr = pad;
    }
    const bool added = id.compare(0, 5, "user.") == 0;
    const char* remove = root->attr("remove");
    if (added && remove && std::string(remove) == "true") {
        fDefinitions.erase(id);
        NoteOrientedEffect(id, false);
        return "ok";
    }
    const char* sksl = root->attr("sksl");
    auto isNovaGlsl = [](const char* src) {
        if (!src || !*src) return false;
        std::string_view sv(src);
        return sv.find("#define") != std::string_view::npos ||
               sv.find("void main(") != std::string_view::npos ||
               sv.find("void main (") != std::string_view::npos ||
               sv.find("gl_FragColor") != std::string_view::npos ||
               sv.find("uniform sampler2D") != std::string_view::npos;
    };
    if (!d.stages.empty() || !d.novaPasses.empty()) {
        // Multi-pass stages or Nova GLES 3.0 passes compiled above
    } else if (isNovaGlsl(sksl)) {
        nova_gl::PassConfig pass;
        pass.name = "main";
        pass.outputBuffer = "output";
        pass.fragmentBody = sksl;
        d.novaPasses.push_back(std::move(pass));
    } else if (!sksl || !*sksl) {
        if (!BuiltIn(id) && !pieces3d::IsEffect(id) && !MotionEffect(id) && !RepeatEffect(id) && !TextEffect(id) && !DrawingEffect(id) && !ParticleEffect(id)) return "shader error: no shader and no built-in called " + id;
        d.backdrop = id == "absent.glow";
        if (pieces3d::IsEffect(id)) NoteOrientedEffect(id);
    } else {
        std::string compileErr;
        sk_sp<SkRuntimeEffect> shader = CompileCachedShader(id, sksl, &compileErr);
        if (!shader) {
            return "shader error: " + (compileErr.empty() ? std::string("compile failed") : compileErr);
        }
        if (added) {
            for (const auto& child : shader->children()) {
                if (child.name != "image" || child.type != SkRuntimeEffect::ChildType::kShader) {
                    return "shader error: unsupported child shader " + std::string(child.name);
                }
            }
        }
        d.brightPass = shader->findChild("bright") != nullptr;
        d.plainBlur = shader->findChild("blurred") != nullptr;
        d.wide = shader->findChild("wide") != nullptr && shader->findChild("wider") != nullptr;
        d.blurred = d.brightPass || d.plainBlur;
        d.backdrop = shader->findChild("backdrop") != nullptr || shader->findChild("amzt_backdrop") != nullptr;
        d.below = shader->findChild("below") != nullptr || shader->findChild("amzt_below") != nullptr;
        d.extent = shader->findChild("extent") != nullptr;
        d.pointwise = Pointwise(sksl);
        d.timed = (shader->findUniform("time") && Mentions(sksl, "time") > 1) ||
                  shader->findUniform("uTime") || shader->findUniform("iTime") ||
                  shader->findUniform("uProgress") || shader->findUniform("progress") ||
                  shader->findUniform("beat") || shader->findUniform("beatTime") || shader->findUniform("beatIndex");
        const bool oriented = shader->findUniform("orient") != nullptr;
        if (added || oriented) NoteOrientedEffect(id, oriented);
        d.palette = shader->findChild("palette") != nullptr;
        d.matrix = shader->findChild("thresholds") != nullptr;
        d.glyphs = shader->findChild("glyphs") != nullptr;
        d.shader = std::move(shader);
        if (!d.iterParam.empty() || d.iterFixed > 1) {
            Stage st;
            st.shader = d.shader;
            st.target = "";
            st.downsample = 1.0f;
            d.stages.push_back(std::move(st));
        }
    }
    fDefinitions[id] = std::move(d);
    return "ok";
}

const EffectRuntime::Definition* EffectRuntime::find(const std::string& id) const {
    auto d = fDefinitions.find(id);
    return d == fDefinitions.end() ? nullptr : &d->second;
}

int EffectRuntime::method(const LayerEffect& e, const Definition* d, float t) const {
    return std::clamp((int)std::lround(Value(e, &d->defaults, "pattern", 0, t, 0)), 0, kMethods - 1);
}

std::shared_ptr<const Palette> EffectRuntime::palette(const LayerEffect& e, const Definition* d, float t) const {
    std::vector<uint32_t> colors;
    if (d->defaults.count("source") && Value(e, &d->defaults, "source", 0, t, 0) < 0.5f) {
        const int n = std::clamp((int)std::lround(Value(e, &d->defaults, "colors", 0, t, 8)), 2, 8);
        for (int i = 1; i <= n; i++) {
            const std::string name = "color" + std::to_string(i);
            uint32_t c = 0;
            for (int k = 1; k <= 3; k++) c = c << 8 | (uint32_t)std::clamp((int)std::lround(Value(e, &d->defaults, name, k, t, 0) * 255), 0, 255);
            colors.push_back(c);
        }
    } else {
        const Property* p = e.prop("palette");
        const auto fallback = d->texts.find("palette");
        colors = ParseColors(p ? p->text : fallback == d->texts.end() ? std::string() : fallback->second);
    }
    return PaletteFor(std::move(colors));
}

int EffectRuntime::diffusing(const Layer& layer, int lift, float t) const {
    for (size_t k = (size_t)(lift + 1); k < layer.effects.size(); k++) {
        const LayerEffect& e = layer.effects[k];
        const Definition* d = e.hidden ? nullptr : find(e.id);
        if (d && d->shader && d->palette && d->matrix && method(e, d, t) >= kDiffuse) return (int)k;
    }
    return -1;
}

bool EffectRuntime::mayDiffuse(const LayerEffect& e, const Definition* d) const {
    const auto high = [](const std::vector<float>& v) { return !v.empty() && std::lround(v[0]) >= kDiffuse; };
    const auto any = [&](const Anim& a) {
        return high(a.value) || (a.hasLead && high(a.lead.v)) || std::any_of(a.keys.begin(), a.keys.end(), [&](const Keyframe& k) { return high(k.v); });
    };
    if (const Property* p = e.prop("pattern")) return any(p->anim);
    const auto fallback = d->defaults.find("pattern");
    return fallback != d->defaults.end() && any(fallback->second);
}

bool EffectRuntime::grabs(const std::vector<Layer>& layers) const {
    return std::any_of(layers.begin(), layers.end(), [&](const Layer& l) {
        return std::any_of(l.effects.begin(), l.effects.end(), [&](const LayerEffect& e) {
            const Definition* d = e.hidden ? nullptr : find(e.id);
            return !e.hidden && (pieces3d::IsEffect(e.id) || (d && d->palette && d->matrix && mayDiffuse(e, d)));
        }) || grabs(l.inner());
    });
}

bool EffectRuntime::active(const Layer& layer) const {
    return std::any_of(layer.effects.begin(), layer.effects.end(), [&](const LayerEffect& e) {
        if (e.hidden) return false;
        const Definition* d = find(e.id);
        return BuiltIn(e.id) || pieces3d::IsEffect(e.id) || (d && d->hasShader());
    });
}

int EffectRuntime::liftAt(const Layer& layer) const {
    int at = -1;
    for (size_t i = 0; i < layer.effects.size(); i++) {
        if (!layer.effects[i].hidden && layer.effects[i].id == kLift) at = (int)i;
    }
    return at;
}

bool EffectRuntime::lifted(const Layer& layer) const { return liftAt(layer) >= 0; }

bool EffectRuntime::wraps(const Layer& layer) const {
    return std::any_of(layer.effects.begin(), layer.effects.end(), [](const LayerEffect& e) { return !e.hidden && TilesLayer(e.id); });
}

bool EffectRuntime::spills(const Layer& layer, double timeMs) const {
    const int lift = liftAt(layer);
    if (lift < 0) return false;
    const LayerEffect& e = layer.effects[lift];
    const Definition* d = find(e.id);
    return Value(e, d ? &d->defaults : nullptr, "spill", 0, layer.localTime(timeMs), 0) > 0.5f;
}

bool EffectRuntime::needs(const Layer& layer, bool Definition::*input) const {
    return std::any_of(layer.effects.begin(), layer.effects.end(), [&](const LayerEffect& e) {
        const Definition* d = e.hidden ? nullptr : find(e.id);
        return d && (d->hasShader() || BuiltIn(e.id)) && d->*input;
    });
}

bool EffectRuntime::behind(const Layer& layer) const { return needs(layer, &Definition::backdrop); }

void EffectRuntime::forgetHeld() {
    {
        std::lock_guard<std::mutex> lock(fHeldLock);
        fHeld.clear();
    }
    {
        std::lock_guard<std::mutex> lock(fCacheLock);
        fEffectCache.clear();
    }
    gl_effects::reset();
}

sk_sp<SkImage> EffectRuntime::held(SkCanvas* canvas, const Scene& scene, const Layer& layer, double timeMs, const SkRect& bounds, SkIRect* taken,
                                   SkIRect* subset, SkMatrix* fromDevice) const {
    const float rate = layer.stepRate(timeMs);
    if (!(rate > 0) || rate >= scene.fps) return nullptr;
    SkDevice* device = SkCanvasPriv::TopDevice(canvas);
    if (!device || !device->localToDevice().invert(fromDevice)) return nullptr;
    *taken = device->localToDevice().mapRect(bounds).roundOut();
    if (!taken->intersect(SkIRect::MakeWH(device->width(), device->height()))) return nullptr;
    const double at = layer.steppedMs(timeMs);
    std::lock_guard<std::mutex> lock(fHeldLock);
    if (fHeld.size() > 16) fHeld.clear();
    Held& kept = fHeld[{layer.id, device->width(), device->height()}];
    if (!kept.image || kept.at != at || kept.matrix != device->localToDevice() || kept.taken != *taken) {
        const sk_sp<SkSpecialImage> snap = device->snapSpecial(*taken, true);
        kept = {at, device->localToDevice(), *taken, snap ? snap->subset() : SkIRect::MakeEmpty(), snap ? snap->asImage() : nullptr};
    }
    *subset = kept.subset;
    return kept.image;
}

bool EffectRuntime::reaches(const Layer& layer) const {
    return std::any_of(layer.effects.begin(), layer.effects.end(), [&](const LayerEffect& e) {
        if (e.hidden || e.id == kLift) return false;
        if (BuiltIn(e.id) || e.id == "absent.texttransformpro" || e.id == "absent.ransomnote") return true;
        const Definition* d = find(e.id);
        return d && ((d->hasShader() && (!d->pointwise || d->blurred || !d->stages.empty())) || !d->padExpr.empty());
    });
}

float EffectRuntime::padOf(const Layer& layer, float t) const {
    float total = 0.0f;
    for (const LayerEffect& e : layer.effects) {
        if (e.hidden || e.id == kLift) continue;
        if (e.id == "absent.glow") {
            const Definition* d = find(e.id);
            total += GlowExtent([&](const char* name, int i, float fallback) {
                return Value(e, d ? &d->defaults : nullptr, name, i, t, fallback);
            });
            continue;
        }
        const Definition* d = find(e.id);
        if (!d) continue;
        if (d->padExpr.empty()) {
            float foundPad = 0.0f;
            for (const char* k : {"radius", "blur", "blurRadius", "uRadius", "uBlur", "glowWidth", "glowRadius", "glowSize", "glow", "bleed", "spread", "shadowDistance", "dropShadowDistance", "distance", "feather", "softness", "drip", "dripLength", "outline", "thickness", "stroke", "size", "width"}) {
                const float v = std::abs(Value(e, &d->defaults, k, 0, t, 0.0f));
                if (std::isfinite(v) && v > 0.0f) {
                    foundPad = v;
                    break;
                }
            }
            if (foundPad > 0.0f) total += std::min(foundPad, 48.0f);
            else if (d->stages.size() > 1) total += 48.0f;
            if (d->blurred) total += 48.0f;
            continue;
        }
        size_t pos = 0;
        while (pos < d->padExpr.size()) {
            const size_t sep = d->padExpr.find_first_of("+,", pos);
            const std::string term = d->padExpr.substr(pos, sep == std::string::npos ? std::string::npos : sep - pos);
            pos = sep == std::string::npos ? d->padExpr.size() : sep + 1;
            if (term.empty()) continue;
            const size_t mul = term.find('*');
            const std::string name = mul == std::string::npos ? term : term.substr(0, mul);
            float scale = 1.0f;
            if (mul != std::string::npos) {
                const float s = std::strtof(term.substr(mul + 1).c_str(), nullptr);
                if (std::isfinite(s) && s > 0.0f) scale = s;
            }
            char* endPtr = nullptr;
            const float lit = std::strtof(name.c_str(), &endPtr);
            if (endPtr && *endPtr == '\0' && std::isfinite(lit)) {
                total += std::max(0.0f, lit) * scale;
            } else {
                const float v = std::abs(Value(e, &d->defaults, name, 0, t, 0.0f));
                if (std::isfinite(v)) total += v * scale;
            }
        }
    }
    return std::clamp(total, 0.0f, 48.0f);
}

bool EffectRuntime::steady(const Layer& layer, float from, float to) const {
    const auto still = [&](const Anim& a) { return a.steady(from, to); };
    return std::all_of(layer.effects.begin(), layer.effects.end(), [&](const LayerEffect& e) {
        if (e.hidden) return true;
        if (e.id == kPuppet) {
            const Property* sway = e.prop("sway");
            if (sway && (!still(sway->anim) || sway->anim.get(0, from, 0) >= 0.5f)) return false;
        }
        const Definition* d = find(e.id);
        if (d && (d->timed || d->below)) return false;
        if (d && !std::all_of(d->defaults.begin(), d->defaults.end(), [&](const auto& k) { return still(k.second); })) return false;
        return std::all_of(e.props.begin(), e.props.end(), [&](const Property& p) { return still(p.anim); });
    });
}

bool EffectRuntime::turnCorners(const Layer& layer, double timeMs, SkPoint corners[4]) const {
    const LayerEffect* turned = nullptr;
    const Definition* d = nullptr;
    for (const LayerEffect& e : layer.effects) {
        if (e.hidden || (e.id != "absent.rasterextrude" && e.id != "absent.flip")) continue;
        if (const Definition* found = find(e.id)) {
            turned = &e;
            d = found;
        }
    }
    if (!turned) return false;
    SkRect area;
    area.setBounds({corners, 4});
    const float side = std::min(area.width(), area.height());
    if (!area.isFinite() || !(side > 0)) return false;
    const float t = layer.localTime(timeMs);
    const auto value = [&](const char* name, int i, float fallback) {
        const float v = Value(*turned, &d->defaults, name, i, t, fallback);
        return std::isfinite(v) ? v : fallback;
    };
    const bool card = turned->id == "absent.flip";
    const float hx = area.width() / side, hy = area.height() / side;
    const float depth = card ? 0.0f : value("depth", 0, 0.25f);
    const float reach = std::sqrt(hx * hx + hy * hy + depth * depth);
    const float dist = std::max(2.0f + 40.0f * std::pow(1.0f - std::clamp(value("perspective", 0, 0.5f), 0.0f, 1.0f), 3.0f), reach + 0.5f);
    const float unit = std::max(side * 0.5f * value("scale", 0, 1), 0.5f);
    const SkM44 turn = TurnOf(value("rotX", 0, 0), value("rotY", 0, 0), value("rotZ", 0, 0));
    const SkM44 m = Orientation(layer, timeMs) * (card ? SpinOf(value("axis", 0, 0)) * turn * SpinOf(-value("axis", 0, 0)) : turn);
    const SkPoint center = {area.centerX() + value("position", 0, 0), area.centerY() + value("position", 1, 0)};
    const SkV3 pv = card ? SkV3{value("pivot", 0, 0) / unit, value("pivot", 1, 0) / unit, value("pivotDepth", 0, 0)} : SkV3{0, 0, 0};
    SkPoint out[4];
    for (int i = 0; i < 4; i++) {
        SkV4 w = m.map((corners[i].fX - area.centerX()) / (side * 0.5f) - pv.x, (corners[i].fY - area.centerY()) / (side * 0.5f) - pv.y, -depth - pv.z, 0);
        w.x += pv.x;
        w.y += pv.y;
        w.z += pv.z;
        const float z = w.z + dist;
        if (!(z > 0.01f)) return false;
        out[i] = {center.fX + unit * dist * w.x / z, center.fY + unit * dist * w.y / z};
        if (!out[i].isFinite()) return false;
    }
    std::copy(out, out + 4, corners);
    return true;
}

sk_sp<SkImageFilter> EffectRuntime::chain(const Scene& scene, const Layer& layer, double timeMs, const SkRect& area, const SkRect& seen,
                                          const SkRect& drawn, const SkMatrix& placed, sk_sp<SkImageFilter> content,
                                          sk_sp<SkImageFilter> below, int before, int from, const SkRect* window, float sourceInset,
                                          bool interactivePreview, float previewProxyScale) const {
    (void)interactivePreview;
    (void)previewProxyScale;
    const float t = layer.localTime(timeMs), seconds = (float)((layer.steppedMs(timeMs) - layer.startTime) / 1000.0);
    const float reach = std::max({(float)scene.width, (float)scene.height, seen.width(), seen.height()});
    const SkRect bounds = seen.makeOffset(-area.left(), -area.top()).makeOutset(before >= 0 ? reach : 0, before >= 0 ? reach : 0);
    const SkRect* effectiveWindow = window;
    int lastWrap = -1;
    for (size_t k = 0; effectiveWindow && k < layer.effects.size(); k++) {
        if (!layer.effects[k].hidden && WrapsLayer(layer.effects[k].id)) lastWrap = (int)k;
    }
    const float wrapReach = effectiveWindow ? std::max({reach, effectiveWindow->right() - bounds.left(), bounds.right() - effectiveWindow->left(), effectiveWindow->bottom() - bounds.top(),
                                               bounds.bottom() - effectiveWindow->top()}) : reach;
    std::optional<SkRect> shape;
    size_t at = 0, shapeAt = 0;
    const auto own = [&]() -> const SkRect& {
        if (!shape || shapeAt != at) shape = CroppedBox(layer, t, at), shapeAt = at;
        return *shape;
    };
    const auto fromLayer = [&] { return SkMatrix::Translate(-area.left(), -area.top()) * placed * SkMatrix::Translate(own().left(), own().top()); };
    const auto columns = [](const SkMatrix& m) { return std::vector<float>{m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]}; };
    const bool withBackdrop = content != nullptr;
    sk_sp<SkImageFilter> f = std::move(content);
    bool any = false;
    const size_t end = before >= 0 ? std::min((size_t)before, layer.effects.size()) : layer.effects.size();
    const auto pointwiseAfter = [&](size_t from) {
        for (size_t j = from; j < end; j++) {
            const LayerEffect& next = layer.effects[j];
            if (next.hidden || next.id == kLift || (layer.video && next.id == "absent.datamosh")) continue;
            if (next.id == kPuppet || BuiltIn(next.id)) return false;
            const Definition* d = find(next.id);
            if (d && d->hasShader() && (!d->pointwise || d->blurred || !d->stages.empty())) return false;
        }
        return true;
    };
    for (size_t k = from >= 0 ? (size_t)from : before >= 0 ? 0 : (size_t)(liftAt(layer) + 1); k < end; k++) {
        if (RenderCancelled()) return f;
        const LayerEffect& e = layer.effects[k];
        at = k;
        if (e.hidden || e.id == kLift || (layer.video && e.id == "absent.datamosh")) continue;
        const Definition* d = find(e.id);
        const auto* defaults = d ? &d->defaults : nullptr;
        if (IsIdentityEffect(e, defaults, t)) continue;
        if (e.id == kPuppet) {
            f = PuppetFilter(e, defaults, t, timeMs, area, placed, bounds, f ? f->computeFastBounds(drawn) : drawn, reach, f);
            if (!f) continue;
        } else if (BuiltIn(e.id)) {
            const auto value = [&](const char* name, int i, float fallback) { return Value(e, defaults, name, i, t, fallback); };
            if (e.id == "absent.glow") {
                const bool first = withBackdrop && !any;
                const float extent = GlowExtent(value);
                const SkRect lit = (first ? f->computeFastBounds(bounds) : bounds).makeOutset(extent, extent);
                f = GlowFilter(value, f, withBackdrop);
                if (first && !lit.contains(bounds) && pointwiseAfter(k + 1)) f = SkImageFilters::Crop(lit, f);
            } else if (e.id == "absent.outline") {
                f = OutlineFilter(value, f);
            } else {
                f = BuiltInFilter(e.id, value, f, SkRect::MakeXYWH(-area.left(), -area.top(), scene.width, scene.height));
            }
        } else if (d && !d->novaPasses.empty()) {
            // Nova XML multi-pass OpenGL ES 3.0 path
            std::map<std::string, nova_gl::ParamValue> novaParams;
            for (const std::string& pName : d->paramOrder) {
                nova_gl::ParamValue pv;
                if (d->colorParams.count(pName)) {
                    pv.type = nova_gl::ParamValue::VEC4;
                    pv.f[0] = Value(e, defaults, pName, 0, t, 1.0f);
                    pv.f[1] = Value(e, defaults, pName, 1, t, 1.0f);
                    pv.f[2] = Value(e, defaults, pName, 2, t, 1.0f);
                    pv.f[3] = Value(e, defaults, pName, 3, t, 1.0f);
                } else {
                    pv.type = nova_gl::ParamValue::FLOAT;
                    pv.f[0] = Value(e, defaults, pName, 0, t, 0.0f);
                }
                novaParams[pName] = pv;
            }
            const int w = std::max(1, (int)std::lround(bounds.width()));
            const int h = std::max(1, (int)std::lround(bounds.height()));
            std::vector<uint8_t> inPixels((size_t)w * h * 4, 0);
            std::vector<uint8_t> outPixels;
            if (nova_gl::RenderMultiPass(w, h, inPixels.data(), d->novaPasses, novaParams, outPixels) &&
                outPixels.size() == (size_t)w * h * 4) {
                SkImageInfo outInfo = SkImageInfo::Make(w, h, kRGBA_8888_SkColorType, kPremul_SkAlphaType);
                sk_sp<SkImage> outImg = SkImages::RasterFromData(
                    outInfo, SkData::MakeWithCopy(outPixels.data(), outPixels.size()), (size_t)w * 4);
                if (outImg) {
                    f = SkImageFilters::Image(std::move(outImg), SkSamplingOptions(SkFilterMode::kLinear));
                }
            }
        } else if (d && !d->stages.empty()) {
            const int maxIter = interactivePreview ? 4 : 6;
            int iterCount = std::clamp(d->iterFixed, 1, maxIter);
            if (!d->iterParam.empty()) {
                iterCount = std::clamp((int)std::lround(Value(e, defaults, d->iterParam, 0, t, 1.0f)), 1, maxIter);
            }
            const float maxCorner = std::max({std::hypot(bounds.left(), bounds.top()), std::hypot(bounds.right(), bounds.bottom()),
                                              std::hypot(bounds.left(), bounds.bottom()), std::hypot(bounds.right(), bounds.top())});
            const float stageReach = std::max(reach + std::hypot(bounds.centerX(), bounds.centerY()), maxCorner + 64.0f);
            sk_sp<SkImageFilter> cur = f;
            for (int iter = 0; iter < iterCount && !RenderCancelled(); iter++) {
                std::map<std::string, sk_sp<SkImageFilter>> buffers;
                sk_sp<SkImageFilter> iterIn = cur;
                for (size_t stageIdx = 0; stageIdx < d->stages.size() && !RenderCancelled(); stageIdx++) {
                    const Stage& st = d->stages[stageIdx];
                    if (!st.shader) continue;
                    const auto stageStart = std::chrono::steady_clock::now();
                    SkRuntimeShaderBuilder b(st.shader);
                    std::string diagUniforms;
                    static std::mutex sDiagLogMu;
                    static std::unordered_set<std::string> sLoggedRuntimeEffects;
                    bool shouldLogDiag = false;
                    if (iter == 0 && stageIdx == d->stages.size() - 1) {
                        std::lock_guard<std::mutex> lock(sDiagLogMu);
                        shouldLogDiag = sLoggedRuntimeEffects.insert(e.id).second;
                    }
                    std::optional<particles::Beat> beat;
                    const auto beatNow = [&]() -> const particles::Beat& {
                        if (!beat) beat = particles::LastBeat(scene.beats, timeMs / 1000.0, 1 << std::clamp((int)std::lround(Value(e, defaults, "beats", 0, t, 0)), 0, 2),
                                                              Value(e, defaults, "offset", 0, t, 0), Value(e, defaults, "bpm", 0, t, 120));
                        return *beat;
                    };
                    const float rw = std::max(area.width() > 1.0f ? area.width() : (seen.width() > 1.0f ? seen.width() : (float)scene.width), 1.0f);
                    const float rh = std::max(area.height() > 1.0f ? area.height() : (seen.height() > 1.0f ? seen.height() : (float)scene.height), 1.0f);
                    const float durSec = layer.endTime > layer.startTime ? std::max((float)((layer.endTime - layer.startTime) / 1000.0), 0.001f) : 2.0f;
                    for (const SkRuntimeEffect::Uniform& u : st.shader->uniforms()) {
                        const std::string name(u.name);
                        const std::string lname = ToLowerAscii(name);
                        const int n = (int)(u.sizeInBytes() / 4);
                        std::vector<float> v(n, 0.0f);
                        bool matchedUserParam = false;
                        const std::string paramName = ResolveParamName(e, defaults, d->paramMap, d->paramOrder, name, &matchedUserParam);
                        const bool automatic = !matchedUserParam;
                        if (automatic && (lname == "size" || lname == "res" || lname == "ures" || lname == "u_res" || lname == "uresolution" || lname == "u_resolution" || lname == "resolution" || lname == "iresolution" || lname == "usize" || lname == "u_size" || lname == "ichannelresolution")) {
                            if (n >= 3) v = {rw, rh, 1.0f};
                            else if (n == 2) v = {rw, rh};
                            else v = {rw};
                        }
                        else if (automatic && (lname == "time" || lname == "utime" || lname == "u_time" || lname == "itime")) v = {e.owner ? (float)((layer.steppedMs(timeMs) - e.ownerStart) / 1000.0) : seconds};
                        else if (automatic && (lname == "uprogress" || lname == "u_progress" || lname == "progress")) {
                            const double span = std::max((double)(layer.endTime - layer.startTime), 1.0);
                            v = {std::clamp((float)((layer.steppedMs(timeMs) - layer.startTime) / span), 0.0f, 1.0f)};
                        }
                        else if (automatic && (lname == "layer" || lname == "ulayer" || lname == "u_layer")) {
                            const float lw = (std::isfinite(own().width()) && own().width() > 1.0f) ? own().width() : rw;
                            const float lh = (std::isfinite(own().height()) && own().height() > 1.0f) ? own().height() : rh;
                            v = {lw, lh};
                        }
                        else if (automatic && name == "fromLayer") v = columns(fromLayer());
                        else if (automatic && name == "toLayer") {
                            SkMatrix inverse;
                            v = columns(fromLayer().invert(&inverse) ? inverse : SkMatrix::I());
                        }
                        else if (automatic && name == "orient") v = columns3(Orientation(layer, timeMs));
                        else if (automatic && (name == "nmModel" || name == "nmView" || name == "nmProj" || u.type == SkRuntimeEffect::Uniform::Type::kFloat4x4)) {
                            v = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
                        }
                        else if (automatic && u.type == SkRuntimeEffect::Uniform::Type::kFloat3x3) {
                            v = {1, 0, 0, 0, 1, 0, 0, 0, 1};
                        }
                        else if (automatic && name == "screen") v = {-area.left(), -area.top(), std::max((float)scene.width, 1.0f), std::max((float)scene.height, 1.0f)};
                        else if (automatic && name == "amzIteration") v = {(float)iter};
                        else if (automatic && name == "amzPass") v = {(float)stageIdx};
                        else if (automatic && name == "amzScale") {
                            if (n >= 2) v = {1.0f, 1.0f};
                            else v = {1.0f};
                        }
                        else if (automatic && name == "amzPivot") {
                            if (n >= 2) v = {rw * 0.5f, rh * 0.5f};
                            else v = {rw * 0.5f};
                        }
                        else if (automatic && name == "amzStartTime") v = {0.0f};
                        else if (automatic && name == "amzEndTime") v = {durSec};
                        else if (automatic && name == "amzVelocity") {
                            if (n >= 2) v = {12.0f, -8.0f};
                            else v = {12.0f};
                        }
                        else if (automatic && (name == "amzAngularVelocity" || name == "amzScaleVelocity")) {
                            std::fill(v.begin(), v.end(), 0.0f);
                        }
                        else if (automatic && name == "duration") v = {durSec};
                        else if (automatic && name == "visible") {
                            const SkRect r = seen.makeOffset(-area.left(), -area.top());
                            if (r.width() > 0.0f && r.height() > 0.0f) v = {r.left(), r.top(), r.right(), r.bottom()};
                            else v = {0.0f, 0.0f, rw, rh};
                        }
                        else if (automatic && name == "pixel") v = {tPixel > 0 ? tPixel : 1.0f};
                        else if (automatic && name == "sourceInset") v = {0.0f};
                        else if (automatic && name == "beat") v = {particles::Envelope(beatNow().since, Value(e, defaults, "decay", 0, t, 0.4f))};
                        else if (automatic && name == "beatTime") v = {(float)beatNow().since};
                        else if (automatic && name == "beatIndex") v = {(float)beatNow().index};
                        else if ((u.isColor() || d->colorParams.count(paramName) > 0) && n == 4) {
                            v = {Value(e, defaults, paramName, 1, t, 0), Value(e, defaults, paramName, 2, t, 0),
                                 Value(e, defaults, paramName, 3, t, 0), Value(e, defaults, paramName, 0, t, 1)};
                        }
                        else if ((u.isColor() || d->colorParams.count(paramName) > 0) && n == 3) {
                            v = {Value(e, defaults, paramName, 1, t, 0), Value(e, defaults, paramName, 2, t, 0),
                                 Value(e, defaults, paramName, 3, t, 0)};
                        }
                        else {
                            const float fb = DefaultParamFallback(paramName);
                            for (int i = 0; i < n; i++) v[i] = Value(e, defaults, paramName, i, t, fb);
                        }
                        v.resize(n);
                        if (u.type >= SkRuntimeEffect::Uniform::Type::kInt) {
                            std::vector<int> ints(v.begin(), v.end());
                            b.uniform(u.name).set(ints.data(), n);
                        } else {
                            b.uniform(u.name).set(v.data(), n);
                        }
                        if (shouldLogDiag) {
                            if (!diagUniforms.empty()) diagUniforms += ", ";
                            diagUniforms += name + "=";
                            if (n == 1) diagUniforms += std::to_string(v[0]);
                            else {
                                diagUniforms += "[";
                                for (int i = 0; i < std::min(n, 4); i++) {
                                    if (i > 0) diagUniforms += ",";
                                    diagUniforms += std::to_string(v[i]);
                                }
                                if (n > 4) diagUniforms += ",...";
                                diagUniforms += "]";
                            }
                        }
                    }
                    std::vector<std::string_view> names;
                    std::vector<sk_sp<SkImageFilter>> inputs;
                    const sk_sp<SkImageFilter> fallbackInput = iterIn ? iterIn : (cur ? cur : f);
                    for (const auto& child : st.shader->children()) {
                        if (child.type != SkRuntimeEffect::ChildType::kShader) continue;
                        names.push_back(child.name);
                        if (child.name == "image" || child.name == "amzt_inputImg" ||
                            child.name == "inputImage" || child.name == "uTexture" || child.name == "src") {
                            inputs.push_back(fallbackInput);
                        } else if (child.name == "orig") {
                            inputs.push_back(f ? f : fallbackInput);
                        } else if (child.name == "backdrop" || child.name == "amzt_backdrop" ||
                                   child.name == "below" || child.name == "amzt_below") {
                            inputs.push_back(below ? below : fallbackInput);
                        } else if (auto found = buffers.find(std::string(child.name)); found != buffers.end() && found->second) {
                            inputs.push_back(found->second);
                        } else if (child.name.compare(0, 5, "amzt_") == 0) {
                            auto foundRaw = buffers.find(std::string(child.name.substr(5)));
                            inputs.push_back((foundRaw != buffers.end() && foundRaw->second) ? foundRaw->second : fallbackInput);
                        } else {
                            inputs.push_back(fallbackInput);
                        }
                    }
                    sk_sp<SkShader> madeShader = names.empty() ? b.makeShader() : nullptr;
                    sk_sp<SkImageFilter> out = names.empty()
                        ? SkImageFilters::Shader(madeShader)
                        : SkImageFilters::RuntimeShader(b, stageReach, names.data(), inputs.data(), (int)inputs.size());
                    if (!out) {
                        RecordRuntimeError(e.id, "stage " + std::to_string(stageIdx) + " RuntimeShader/makeShader returned null");
                    }
                    if (shouldLogDiag) {
                        __android_log_print(ANDROID_LOG_INFO, "AMFX", "runtime effect=%s stages=%zu filter_non_null=%d uniforms={%s}",
                                            e.id.c_str(), d->stages.size(), out ? 1 : 0, diagUniforms.c_str());
                    }
                    const float ds = st.downsample > 0.0f ? st.downsample : 1.0f;
                    const SkRect stageCrop = ds > 1.001f
                        ? SkRect::MakeLTRB(std::floor(bounds.left() / ds), std::floor(bounds.top() / ds),
                                           std::ceil(bounds.right() / ds), std::ceil(bounds.bottom() / ds))
                        : bounds;
                    if (!stageCrop.isEmpty()) {
                        out = SkImageFilters::Crop(stageCrop, std::move(out));
                    }
                    const double stageMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - stageStart).count();
                    static std::atomic<int> sSkslProfileCount{0};
                    static constexpr bool kSkslProfilingEnabled = true; // profiling switch (CPU/submission timing only)
                    const int skslFrame = sSkslProfileCount.fetch_add(1, std::memory_order_relaxed);
                    if (kSkslProfilingEnabled && (skslFrame < 3 || (skslFrame % 10 == 0) || stageMs > 33.0)) {
                        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "sksl_stage effect=%s iter=%d pass=%zu cpu_submit_ms=%.2f target=%s ds=%.2f frame=%d%s (CPU/submission timing, not GPU)",
                                            e.id.c_str(), iter, stageIdx, stageMs, st.target.c_str(), ds, skslFrame, stageMs > 33.0 ? " slow=1" : "");
                    }
                    if (st.target.empty()) cur = std::move(out);
                    else {
                        buffers[st.target] = out;
                        buffers["amzt_" + st.target] = std::move(out);
                    }
                }
            }
            f = std::move(cur);
        } else if (d && d->shader) {
            SkRuntimeShaderBuilder b(d->shader);
            const std::shared_ptr<const Palette> colors = d->palette ? this->palette(e, d, t) : nullptr;
            if (colors) {
                static const uint32_t black = 0xff000000u;
                static const sk_sp<SkImage> blank = Rgba(1, 1, &black, kOpaque_SkAlphaType);
                if (sk_sp<SkImage> lut = OnGpu(colors->colors.size() > 16 ? colors->image() : blank)) b.child("palette") = lut->makeShader(SkSamplingOptions());
            }
            if (sk_sp<SkImage> tile = d->matrix ? OnGpu(MatrixFor(method(e, d, t))) : nullptr) {
                b.child("thresholds") = tile->makeShader(SkTileMode::kRepeat, SkTileMode::kRepeat, SkSamplingOptions());
            }
            float zoom = 1;
            if (d->glyphs) {
                const SkMatrix m = fromLayer();
                zoom = std::sqrt(std::fabs(m.getScaleX() * m.getScaleY() - m.getSkewX() * m.getSkewY()));
                if (!std::isfinite(zoom) || zoom < 0.01f) zoom = 1;
            }
            const std::shared_ptr<const GlyphAtlas> letters = d->glyphs ? AtlasFor(Characters(e, defaults, d->texts, t), Value(e, defaults, "cell", 0, t, 12) * zoom) : nullptr;
            if (sk_sp<SkImage> sheet = letters ? OnGpu(letters->image) : nullptr) b.child("glyphs") = sheet->makeShader(SkSamplingOptions(SkFilterMode::kLinear));
            std::optional<particles::Beat> beat;
            const auto beatNow = [&]() -> const particles::Beat& {
                if (!beat) beat = particles::LastBeat(scene.beats, timeMs / 1000.0, 1 << std::clamp((int)std::lround(Value(e, defaults, "beats", 0, t, 0)), 0, 2),
                                                      Value(e, defaults, "offset", 0, t, 0), Value(e, defaults, "bpm", 0, t, 120));
                return *beat;
            };
            std::string diagUniforms;
            static std::mutex sSingleDiagMu;
            static std::unordered_set<std::string> sLoggedSingleEffects;
            bool shouldLogSingle = false;
            {
                std::lock_guard<std::mutex> lock(sSingleDiagMu);
                shouldLogSingle = sLoggedSingleEffects.insert(e.id).second;
            }
            const float rw = std::max(area.width() > 1.0f ? area.width() : (seen.width() > 1.0f ? seen.width() : (float)scene.width), 1.0f);
            const float rh = std::max(area.height() > 1.0f ? area.height() : (seen.height() > 1.0f ? seen.height() : (float)scene.height), 1.0f);
            const float durSec = layer.endTime > layer.startTime ? std::max((float)((layer.endTime - layer.startTime) / 1000.0), 0.001f) : 2.0f;
            for (const SkRuntimeEffect::Uniform& u : d->shader->uniforms()) {
                const std::string name(u.name);
                const std::string lname = ToLowerAscii(name);
                const int n = (int)(u.sizeInBytes() / 4);
                std::vector<float> v(n, 0.0f);
                bool matchedUserParam = false;
                const std::string paramName = ResolveParamName(e, defaults, d->paramMap, d->paramOrder, name, &matchedUserParam);
                const bool automatic = !matchedUserParam;
                if (automatic && (lname == "size" || lname == "res" || lname == "ures" || lname == "u_res" || lname == "uresolution" || lname == "u_resolution" || lname == "resolution" || lname == "iresolution" || lname == "usize" || lname == "u_size" || lname == "ichannelresolution")) {
                    if (n >= 3) v = {rw, rh, 1.0f};
                    else if (n == 2) v = {rw, rh};
                    else v = {rw};
                }
                else if (automatic && (lname == "time" || lname == "utime" || lname == "u_time" || lname == "itime")) v = {e.owner ? (float)((layer.steppedMs(timeMs) - e.ownerStart) / 1000.0) : seconds};
                else if (automatic && (lname == "uprogress" || lname == "u_progress" || lname == "progress")) {
                    const double span = std::max((double)(layer.endTime - layer.startTime), 1.0);
                    v = {std::clamp((float)((layer.steppedMs(timeMs) - layer.startTime) / span), 0.0f, 1.0f)};
                }
                else if (automatic && (lname == "layer" || lname == "ulayer" || lname == "u_layer")) {
                    const float lw = (std::isfinite(own().width()) && own().width() > 1.0f) ? own().width() : rw;
                    const float lh = (std::isfinite(own().height()) && own().height() > 1.0f) ? own().height() : rh;
                    v = {lw, lh};
                }
                else if (automatic && name == "fromLayer") v = columns(fromLayer());
                else if (automatic && name == "toLayer") {
                    SkMatrix inverse;
                    v = columns(fromLayer().invert(&inverse) ? inverse : SkMatrix::I());
                }
                else if (automatic && name == "duration") v = {durSec};
                else if (automatic && name == "cycles") {
                    const double span = std::max((double)(layer.endTime - layer.startTime), 1.0);
                    double sum = 0;
                    for (int k = 0; k < 64; k++) sum += Value(e, defaults, "frequency", 0, (float)(seconds * (k + 0.5) / 64 * 1000.0 / span), 0);
                    v = {(float)(sum * seconds / 64)};
                }
                else if (automatic && name == "orient") v = columns3(Orientation(layer, timeMs));
                else if (automatic && (name == "nmModel" || name == "nmView" || name == "nmProj" || u.type == SkRuntimeEffect::Uniform::Type::kFloat4x4)) {
                    v = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
                }
                else if (automatic && u.type == SkRuntimeEffect::Uniform::Type::kFloat3x3) {
                    v = {1, 0, 0, 0, 1, 0, 0, 0, 1};
                }
                else if (automatic && name == "amzScale") {
                    if (n >= 2) v = {1.0f, 1.0f};
                    else v = {1.0f};
                }
                else if (automatic && name == "amzPivot") {
                    if (n >= 2) v = {rw * 0.5f, rh * 0.5f};
                    else v = {rw * 0.5f};
                }
                else if (automatic && name == "amzStartTime") v = {0.0f};
                else if (automatic && name == "amzEndTime") v = {durSec};
                else if (automatic && name == "amzVelocity") {
                    if (n >= 2) v = {12.0f, -8.0f};
                    else v = {12.0f};
                }
                else if (automatic && (name == "amzAngularVelocity" || name == "amzScaleVelocity")) {
                    std::fill(v.begin(), v.end(), 0.0f);
                }
                else if (automatic && name == "paletteSize") v = {colors ? (float)colors->colors.size() : 0.0f};
                else if (automatic && name == "paletteSpread") v = {colors ? colors->spread : 1.0f};
                else if (automatic && name == "swatches" && colors) {
                    for (size_t i = 0; i < colors->colors.size() && 4 * i + 3 < v.size(); i++) {
                        const uint32_t c = colors->colors[i];
                        v[4 * i] = (c >> 16 & 255) / 255.0f, v[4 * i + 1] = (c >> 8 & 255) / 255.0f, v[4 * i + 2] = (c & 255) / 255.0f, v[4 * i + 3] = 1;
                    }
                }
                else if (automatic && name == "glyphCount") v = {letters ? (float)letters->count : 1.0f};
                else if (automatic && name == "glyphColumns") v = {letters ? (float)letters->columns : 1.0f};
                else if (automatic && name == "glyphCell") v = {letters ? letters->width : 1.0f, letters ? letters->height : 1.0f};
                else if (automatic && name == "visible") {
                    const SkRect r = seen.makeOffset(-area.left(), -area.top());
                    if (r.width() > 0.0f && r.height() > 0.0f) v = {r.left(), r.top(), r.right(), r.bottom()};
                    else v = {0.0f, 0.0f, rw, rh};
                }
                else if (automatic && name == "pixel") v = {tPixel > 0 ? tPixel : 1.0f};
                else if (automatic && name == "sourceInset") v = {(e.id == "absent.box" || e.id == "absent.flip") ? (any ? 0.0f : sourceInset) : 0.0f};
                else if (automatic && name == "screen") v = {-area.left(), -area.top(), std::max((float)scene.width, 1.0f), std::max((float)scene.height, 1.0f)};
                else if (automatic && name == "amzIteration") v = {0.0f};
                else if (automatic && name == "amzPass") v = {0.0f};
                else if (automatic && name == "beat") v = {particles::Envelope(beatNow().since, Value(e, defaults, "decay", 0, t, 0.4f))};
                else if (automatic && name == "beatTime") v = {(float)beatNow().since};
                else if (automatic && name == "beatIndex") v = {(float)beatNow().index};
                else if ((u.isColor() || d->colorParams.count(paramName) > 0) && n == 4) {
                    v = {Value(e, defaults, paramName, 1, t, 0), Value(e, defaults, paramName, 2, t, 0),
                         Value(e, defaults, paramName, 3, t, 0), Value(e, defaults, paramName, 0, t, 1)};
                }
                else if ((u.isColor() || d->colorParams.count(paramName) > 0) && n == 3) {
                    v = {Value(e, defaults, paramName, 1, t, 0), Value(e, defaults, paramName, 2, t, 0),
                         Value(e, defaults, paramName, 3, t, 0)};
                }
                else {
                    const float paramScale = e.id == "absent.flip" && (name == "position" || name == "pivot") ? tEffectScale : 1;
                    const float fb = DefaultParamFallback(paramName);
                    for (int i = 0; i < n; i++) v[i] = Value(e, defaults, paramName, i, t, fb) * paramScale;
                }
                v.resize(n);
                if (u.type >= SkRuntimeEffect::Uniform::Type::kInt) {
                    std::vector<int> ints(v.begin(), v.end());
                    b.uniform(u.name).set(ints.data(), n);
                } else {
                    b.uniform(u.name).set(v.data(), n);
                }
                if (shouldLogSingle) {
                    if (!diagUniforms.empty()) diagUniforms += ", ";
                    diagUniforms += name + "=";
                    if (n == 1) diagUniforms += std::to_string(v[0]);
                    else {
                        diagUniforms += "[";
                        for (int i = 0; i < std::min(n, 4); i++) {
                            if (i > 0) diagUniforms += ",";
                            diagUniforms += std::to_string(v[i]);
                        }
                        if (n > 4) diagUniforms += ",...";
                        diagUniforms += "]";
                    }
                }
            }
            const bool cells = KeepsEdges(e.id) && area.width() > 2 && area.height() > 2;
            SkRect box = SkRect::MakeWH(area.width(), area.height());
            if (cells && any) {
                const SkRect grown = f->computeFastBounds(box);
                if (grown.width() > box.width() + 8 || grown.height() > box.height() + 8) box = grown;
            }
            const SkRect kept = box;
            if (cells && e.id == "absent.mosaic" && Value(e, defaults, "average", 0, t, 0) > 0.5f) {
                const float cell = area.height() / std::max(Value(e, defaults, "count", 0, t, 20), 1.0f);
                box.outset(std::min(std::abs(Value(e, defaults, "stretch", 0, t, 1)) * cell, kWrapPixels),
                           std::min(std::abs(Value(e, defaults, "stretch", 1, t, 1)) * cell, kWrapPixels));
            }
            if (cells && e.id == "absent.pixelate" && Value(e, defaults, "style", 0, t, 0) > 0.5f) {
                const float cell = std::max(Value(e, defaults, "blockSize", 0, t, 10), 0.0f) *
                                   std::max(std::abs(Value(e, defaults, "stretch", 0, t, 1)), std::abs(Value(e, defaults, "stretch", 1, t, 1)));
                box.outset(std::min(cell, kWrapPixels), std::min(cell, kWrapPixels));
            }
            if (cells && e.id == "absent.hexagontilerotate" && Value(e, defaults, "edgeStyle", 0, t, 0) > 0.5f) {
                const float unit = area.height() / (2.475f * std::max(Value(e, defaults, "count", 0, t, 10), 0.5f));
                box.outset(std::min(unit, kWrapPixels), std::min(unit, kWrapPixels));
            }
            std::vector<std::string_view> names;
            std::vector<sk_sp<SkImageFilter>> inputs;
            const float edge = (e.id == "absent.pixelate" && Value(e, defaults, "style", 0, t, 0) > 0.5f) || Value(e, defaults, "edgeStyle", 0, t, 0) > 0.5f ? 0.0f : 1.0f;
            if (d->shader->findChild("image")) {
                names.push_back("image");
                inputs.push_back(cells ? SkImageFilters::Crop(kept.makeInset(edge, edge), SkTileMode::kMirror, f) : f);
            } else if (d->shader->findChild("amzt_inputImg")) {
                names.push_back("amzt_inputImg");
                inputs.push_back(cells ? SkImageFilters::Crop(kept.makeInset(edge, edge), SkTileMode::kMirror, f) : f);
            }
            sk_sp<SkImageFilter> deepLight;
            if (d->blurred) {
                const float spread = e.id == "absent.electricedges" ? Value(e, defaults, "strength", 0, t, -1) : -1;
                const bool edgeLook = e.id == "absent.edgeglow" && Value(e, defaults, "style", 0, t, 0) > 0.5f;
                const bool scanLook = e.id == "absent.glowscan" && Value(e, defaults, "style", 0, t, 0) > 0.5f;
                const bool darkLook = e.id == "absent.darkglow" && Value(e, defaults, "style", 0, t, 0) > 0.5f;
                const bool deepLook = e.id == "absent.deepglow" && Value(e, defaults, "style", 0, t, 0) > 0.5f;
                const bool redMask = e.id == "absent.unsharpmask" && Value(e, defaults, "showMask", 0, t, 0) > 0.5f &&
                                     Value(e, defaults, "maskColor", 0, t, 0) > 0.5f;
                const float blur = e.id == "absent.softglow" ? Value(e, defaults, "diffusion", 0, t, 0.1f) * 180 + 3
                                   : e.id == "absent.feather" ? Value(e, defaults, "strength", 0, t, 0.15f) * 283.333f
                                   : e.id == "absent.ominoglass" ? Value(e, defaults, "bevel", 0, t, 0.1f) * 100
                                   : scanLook ? 3 * std::max(Value(e, defaults, "smoothing", 0, t, 0.05f), 0.0f) * kGlowScanSmoothing * std::min(area.width(), area.height())
                                                              : Value(e, defaults, "blur", 0, t, 0);
                const float sigma = e.id == "absent.unsharpmask"
                                        ? redMask ? std::max(Value(e, defaults, "blurRadius", 0, t, 0), 0.0f) * 62.5f * std::min(scene.width, scene.height) / 1080.0f : 0
                                    : spread >= 0 ? std::max(spread, 0.02f) * kEdgeSpread * std::hypot((float)scene.width, (float)scene.height)
                                    : edgeLook    ? 40 * std::pow(std::max(Value(e, defaults, "strength", 0, t, 0.1f), 0.0f), 0.8f)
                                    : scanLook && blur < 3 * kGlowScanSharp ? 0
                                                  : std::max(blur, 0.0f) / 3;
                const bool passLook = e.id == "absent.innerblur" && Value(e, defaults, "style", 0, t, 0) > 0.5f;
                auto blurOf = [&](sk_sp<SkImageFilter> source) {
                    if (passLook) {
                        const int passes = (int)std::lround(std::clamp(Value(e, defaults, "iterations", 0, t, 2), 1.0f, 8.0f));
                        const float reach = std::min(std::max(Value(e, defaults, "blur", 0, t, 0), 0.0f) / passes, 128.0f);
                        if (!(reach > 0)) return source;
                        for (int i = 0; i < passes; i++) source = BoxPass(BoxPass(source, reach, {1, 0}, {-0.5f, 0}), reach, {0, 1}, {0, -0.5f});
                        return source;
                    }
                    return sigma > 0 ? SkImageFilters::Blur(sigma, sigma, SkTileMode::kDecal, source) : source;
                };
                if (d->brightPass) {
                    const float cut = Value(e, defaults, "threshold", 0, t, 0);
                    const float hard = e.id == "absent.lightglow" && Value(e, defaults, "style", 0, t, 0) > 0.5f ? 50.0f : 1.0f;
                    const float luma[5] = {0.2126f * hard, 0.7152f * hard, 0.0722f * hard, 0.0f, -cut * hard};
                    const float rows[20] = {luma[0], luma[1], luma[2], luma[3], luma[4], luma[0], luma[1], luma[2], luma[3], luma[4],
                                            luma[0], luma[1], luma[2], luma[3], luma[4], 0, 0, 0, 1, 0};
                    names.push_back("bright");
                    inputs.push_back(blurOf(SkImageFilters::ColorFilter(SkColorFilters::Matrix(rows), f)));
                }
                if (d->plainBlur) {
                    names.push_back("blurred");
                    if (e.id == "absent.mattechoker" && Value(e, defaults, "method", 0, t, 0) > 0.5f) {
                        const float radius = std::max(Value(e, defaults, "blur", 0, t, 0), 0.0f);
                        const float feather = 2 * radius * Value(e, defaults, "softness", 0, t, 0);
                        auto eroded = SkImageFilters::Erode(radius, radius, f);
                        inputs.push_back(feather > 0 ? SkImageFilters::Blur(feather, feather, SkTileMode::kDecal, eroded) : eroded);
                    } else if (edgeLook) {
                        const SkRect frame = SkRect::MakeXYWH(-area.left(), -area.top(), (float)scene.width, (float)scene.height);
                        const sk_sp<SkImageFilter> lit = EdgeGlowEdges(Value(e, defaults, "smoothing", 0, t, 5), Value(e, defaults, "threshold", 0, t, 0.7f),
                                                                       Value(e, defaults, "invert", 0, t, 0) > 0.5f, frame, f);
                        inputs.push_back(blurOf(SkImageFilters::Arithmetic(0, 0.5f, 0.5f, 0, true, SkImageFilters::Crop(frame, SkTileMode::kClamp, lit),
                                                                           SkImageFilters::Crop(frame, SkTileMode::kMirror, lit))));
                    } else if (darkLook) {
                        const float k = 50.0f, cut = Value(e, defaults, "threshold", 0, t, 0.3f) * k;
                        const float rows[20] = {-0.2126f * k, -0.7152f * k, -0.0722f * k, 0, cut, -0.2126f * k, -0.7152f * k, -0.0722f * k, 0, cut,
                                                -0.2126f * k, -0.7152f * k, -0.0722f * k, 0, cut, 0, 0, 0, 1, 0};
                        SkMatrix down = SkMatrix::Scale(0.5f, 0.5f);
                        down.postTranslate(area.left() * 0.5f - std::floor(area.left() * 0.5f), area.top() * 0.5f - std::floor(area.top() * 0.5f));
                        auto dark = SkImageFilters::ColorFilter(SkColorFilters::Matrix(rows),
                                                                SkImageFilters::MatrixTransform(down, SkSamplingOptions(SkFilterMode::kLinear), f));
                        const float half = std::max(Value(e, defaults, "blur", 0, t, 0), 0.0f) * kDarkGlowSpread;
                        inputs.push_back(half > 0 ? SkImageFilters::Blur(half, half, SkTileMode::kDecal, dark) : dark);
                    } else if ((e.id == "absent.fringeclean" || e.id == "absent.glass") && Value(e, defaults, "style", 0, t, 0) > 0.5f) {
                        inputs.push_back(blurOf(SkImageFilters::Crop(SkRect::MakeXYWH(-area.left(), -area.top(), scene.width, scene.height), SkTileMode::kClamp, f)));
                    } else if (e.id == "absent.feather" && Value(e, defaults, "style", 0, t, 0) > 0.5f) {
                        inputs.push_back(FeatherAlpha(f, blur, Value(e, defaults, "iter", 0, t, 3),
                                                      SkRect::MakeXYWH(-area.left(), -area.top(), scene.width, scene.height)));
                    } else if (deepLook) {
                        deepLight = DeepGlowLight(f, Value(e, defaults, "threshold", 0, t, 0.5f), Value(e, defaults, "knee", 0, t, 0.3f));
                        const float core = std::max(Value(e, defaults, "blur", 0, t, 0), 0.0f) / 10;
                        inputs.push_back(core > 0 ? SkImageFilters::Blur(core, core, SkTileMode::kDecal, deepLight) : deepLight);
                    } else inputs.push_back(blurOf(f));
                }
            }
            if (d->wide) {
                const float sigma = std::max(Value(e, defaults, "blur", 0, t, 0), 0.0f) / 3;
                names.push_back("wide");
                inputs.push_back(deepLight && sigma > 0 ? SkImageFilters::Blur(sigma, sigma, SkTileMode::kDecal, deepLight) : SkImageFilters::Empty());
                names.push_back("wider");
                inputs.push_back(deepLight && sigma > 0 ? SkImageFilters::Blur(sigma * 3, sigma * 3, SkTileMode::kDecal, deepLight) : SkImageFilters::Empty());
            }
            if (d->backdrop) {
                names.push_back(d->shader->findChild("amzt_backdrop") ? "amzt_backdrop" : "backdrop");
                inputs.push_back(below ? below : f);
            }
            if (d->below) {
                names.push_back(d->shader->findChild("amzt_below") ? "amzt_below" : "below");
                inputs.push_back(below ? below : f);
            }
            if (d->shader->findChild("orig")) {
                names.push_back("orig");
                inputs.push_back(f);
            }
            if (d->extent) {
                sk_sp<SkImageFilter> reach = ExtentFilter(area.width(), area.height(), Value(e, defaults, "angle", 0, t, 0), f);
                names.push_back("extent");
                inputs.push_back(reach ? reach : f);
            }
            for (const auto& child : d->shader->children()) {
                if (child.type != SkRuntimeEffect::ChildType::kShader) continue;
                if (std::find(names.begin(), names.end(), child.name) != names.end()) continue;
                names.push_back(child.name);
                if (child.name == "backdrop" || child.name == "amzt_backdrop" ||
                    child.name == "below" || child.name == "amzt_below") {
                    inputs.push_back(below ? below : f);
                } else {
                    inputs.push_back(f);
                }
            }
            const float radius = d->pointwise ? 0.0f : (int)k <= lastWrap ? wrapReach : reach;
            sk_sp<SkShader> madeShader = inputs.empty() ? b.makeShader() : nullptr;
            sk_sp<SkImageFilter> shaderFilter = inputs.empty()
                ? SkImageFilters::Shader(madeShader)
                : inputs.size() == 1 ? SkImageFilters::RuntimeShader(b, radius, names[0], inputs[0])
                                     : SkImageFilters::RuntimeShader(b, radius, names.data(), inputs.data(), (int)inputs.size());
            if (!shaderFilter) {
                RecordRuntimeError(e.id, "single-pass RuntimeShader/makeShader returned null");
            }
            if (shouldLogSingle) {
                __android_log_print(ANDROID_LOG_INFO, "AMFX", "runtime effect=%s stages=1 filter_non_null=%d uniforms={%s}",
                                    e.id.c_str(), shaderFilter ? 1 : 0, diagUniforms.c_str());
            }
            if (cells && shaderFilter) shaderFilter = SkImageFilters::Crop(box, std::move(shaderFilter));
            f = std::move(shaderFilter);
        } else {
            continue;
        }
        f = SkImageFilters::Crop((int)k < lastWrap ? *effectiveWindow : bounds, f);
        any = true;
    }
    return any ? f->makeWithLocalMatrix(SkMatrix::Translate(area.left(), area.top())) : nullptr;
}

bool EffectRuntime::draw(SkCanvas* canvas, const Scene& scene, const Layer& layer, double timeMs, const SkRect& area, const SkMatrix& placed,
                         const std::function<void(SkCanvas*)>& source, const std::function<void(SkCanvas*)>& below, const Grab& grab,
                         const Upload& upload, float sourceInset, uint32_t mediaId, bool interactivePreview, float previewProxyScale) const {
    static std::atomic<int> sDrawFrameCount{0};
    static constexpr bool kInteractivePreviewLogging = true;
    const int drawFrame = sDrawFrameCount.fetch_add(1, std::memory_order_relaxed);
    if (kInteractivePreviewLogging && (drawFrame < 3 || (drawFrame % 30 == 0))) {
        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "interactivePreview=%d at EffectRuntime::draw", interactivePreview ? 1 : 0);
    }

    tUpload = upload;
    tEffectScale = tOuter > 0 ? tOuter : 1;
    tPixel = tOuter > 0 ? tOuter : canvas->getTotalMatrix().getMinScale();
    tOuter = 0;

    const float t = layer.localTime(timeMs);
    int activeEffects = 0;
    std::string effectSig;
    for (const LayerEffect& e : layer.effects) {
        if (e.hidden) continue;
        effectSig += e.id;
        effectSig.push_back(';');
        const Definition* d = find(e.id);
        if (!IsIdentityEffect(e, d ? &d->defaults : nullptr, t)) activeEffects++;
    }
    {
        static std::mutex sLayerSigMu;
        static std::unordered_map<int64_t, std::string> sLayerEffectSigs;
        bool sigChanged = false;
        {
            std::lock_guard<std::mutex> lock(sLayerSigMu);
            auto [it, inserted] = sLayerEffectSigs.emplace(layer.id, effectSig);
            if (!inserted && it->second != effectSig) {
                it->second = effectSig;
                sigChanged = true;
            }
        }
        if (sigChanged) {
            if (auto* dContext = GrAsDirectContext(canvas->recordingContext())) {
                dContext->freeGpuResources();
            }
        }
    }
    if (activeEffects == 0) {
        source(canvas);
        return true;
    }

    const SkMatrix device = canvas->getTotalMatrix();
    const float ds = device.getScaleX();
    bool sharp = device.isScaleTranslate() && ds > 0 && ds < 0.999f && std::abs(device.getScaleY() - ds) < 1e-4f * ds;
    bool first = true, insetSource = false;
    for (const LayerEffect& e : layer.effects) {
        if (!sharp || e.hidden) continue;
        const Definition* d = find(e.id);
        const float lt = layer.localTime(timeMs);
        static const std::array<std::string_view, 5> kSharp = {"absent.hexgrid", "absent.hexagontilerotate", "absent.star", "absent.glowscan", "absent.cross"};
        const bool cube = d && layer.alight && e.id == "absent.box" && Value(e, &d->defaults, "faceStyle", 0, lt, 0) > 0.5f;
        const bool card = d && layer.alight && e.id == "absent.flip" && Value(e, &d->defaults, "style", 0, lt, 0) > 0.5f;
        if (first) insetSource = cube || card;
        first = false;
        sharp = d && (cube || card || (layer.alight && std::find(kSharp.begin(), kSharp.end(), e.id) != kSharp.end()) ||
                      (e.id == "absent.pagecurl" && Value(e, &d->defaults, "space", 0, lt, 0) > 0.5f) ||
                      (e.id == "absent.tunnel" && Value(e, &d->defaults, "style", 0, lt, 0) > 0.5f && Value(e, &d->defaults, "wrapStyle", 0, lt, 0) > 0.5f));
    }
    if (sharp) {
        const SkMatrix resized = SkMatrix::Scale(ds, ds);
        SkMatrix texture = resized;
        const float span = std::max(area.width(), area.height());
        const float inset = insetSource && layer.fillType == "media" && layer.shape == ".rect" && span > 2 ? 1 / span : 0;
        if (inset > 0) {
            const float scale = 1 - inset;
            texture.preScale(scale, scale, area.centerX(), area.centerY());
        }
        const auto up = [](const std::function<void(SkCanvas*)>& f, const SkMatrix& matrix) {
            return f ? std::function<void(SkCanvas*)>([matrix, &f](SkCanvas* c) { c->save(); c->concat(matrix); f(c); c->restore(); }) : f;
        };
        canvas->save();
        canvas->scale(1 / ds, 1 / ds);
        tOuter = ds;
        const bool done = draw(canvas, scene, layer, timeMs, resized.mapRect(area), resized * placed, up(source, texture), up(below, resized),
                               grab, upload, inset, mediaId, interactivePreview, previewProxyScale);
        canvas->restore();
        return done;
    }
    const int lift = liftAt(layer);
    const bool layerReaches = reaches(layer);
    const float extraPad = lift < 0 && layerReaches ? padOf(layer, t) : 0.0f;
    SkRect frame = SkRect::MakeIWH(scene.width, scene.height);
    if (InsideGroup() && area.isFinite()) {
        const float groupPad = extraPad > 0 ? extraPad : (layerReaches ? 48.0f : 0.0f);
        frame.join(groupPad > 0 ? area.makeOutset(groupPad, groupPad) : area);
    }
    const SkRect bounds = WorldView() ? canvas->getLocalClipBounds() : frame;
    const SkRect at = area.isEmpty() ? bounds : area;
    const SkRect local = bounds.makeOffset(-at.left(), -at.top());
    auto record = [&](const std::function<void(SkCanvas*)>& draw, SkRect* bounded = nullptr, float outset = 0, const SkRect* cull = nullptr) {
        SkPictureRecorder recorder;
        SkRTreeFactory tight;
        SkCanvas* c = recorder.beginRecording(cull ? *cull : local.makeOutset(outset, outset), &tight);
        c->translate(-at.left(), -at.top());
        draw(c);
        sk_sp<SkPicture> picture = recorder.finishRecordingAsPicture();
        const SkRect drawn = picture->cullRect().isEmpty() ? SkRect::MakeEmpty() : picture->cullRect().makeOutset(2, 2);
        if (bounded) *bounded = drawn.isEmpty() ? SkRect::MakeEmpty() : drawn.makeOffset(at.left(), at.top());
        return SkImageFilters::Picture(std::move(picture), drawn);
    };
    if (lift < 0 && std::any_of(layer.effects.begin(), layer.effects.end(), [](const LayerEffect& e) { return !e.hidden && pieces3d::IsEffect(e.id); })) {
        std::function<void(SkCanvas*)> current = source;
        int from = 0, last = -1;
        depth::Pass* const pass = depth::Active() && depth::Active()->target == &layer ? depth::Active() : nullptr;
        for (int k = 0; k < (int)layer.effects.size(); k++) {
            if (!layer.effects[k].hidden && pieces3d::IsEffect(layer.effects[k].id)) last = k;
        }
        for (int k = 0; k < (int)layer.effects.size(); k++) {
            if (RenderCancelled()) return false;
            const LayerEffect& e = layer.effects[k];
            if (e.hidden || !pieces3d::IsEffect(e.id)) continue;
            const Definition* d = find(e.id);
            if (e.id == "absent.fracture3d" && Value(e, d ? &d->defaults : nullptr, "progress", 0, t, 0) <= 0 && Orientation(layer, timeMs) == SkM44()) continue;
            float step = std::max(1.0f, std::max(at.width(), at.height()) / 2048.0f);
            if (e.id == "absent.scatter3d") {
                const int depth = std::clamp((int)std::round(Value(e, d ? &d->defaults : nullptr, "depth", 0, t, 1)), 1, interactivePreview ? 4 : 8);
                step = std::max({step, std::clamp(Value(e, d ? &d->defaults : nullptr, "spacing", 0, t, 24), 1.0f, 10000.0f),
                                 std::sqrt(at.width() * at.height() * depth / (20000 * 0.85f))});
                while ((int64_t)std::max(1, (int)std::ceil(at.width() / step)) * std::max(1, (int)std::ceil(at.height() / step)) * depth > 20000) step *= 1.05f;
            }
            const int width = std::max(1, (int)std::ceil(at.width() / step)), height = std::max(1, (int)std::ceil(at.height() / step));
            sk_sp<SkImageFilter> before = chain(scene, layer, timeMs, at, bounds, local, placed, nullptr, nullptr, k, from, nullptr, 0, interactivePreview, previewProxyScale);
            std::vector<uint8_t> pixels;
            const auto capture = [&](SkCanvas* c) {
                c->scale((float)width / at.width(), (float)height / at.height());
                c->translate(-at.left(), -at.top());
                if (before) {
                    SkPaint p;
                    p.setImageFilter(before);
                    c->saveLayer(&bounds, &p);
                    current(c);
                    c->restore();
                } else current(c);
            };
            bool ok = grab && grab(width, height, capture, &pixels);
            if (!grab) {
                const SkImageInfo info = SkImageInfo::Make(width, height, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
                sk_sp<SkSurface> surface = canvas->recordingContext()
                    ? SkSurfaces::RenderTarget(canvas->recordingContext(), skgpu::Budgeted::kYes, info)
                    : SkSurfaces::Raster(info);
                if (surface) {
                    surface->getCanvas()->clear(SK_ColorTRANSPARENT);
                    capture(surface->getCanvas());
                    pixels.resize((size_t)width * height * 4);
                    ok = surface->readPixels(info.makeAlphaType(kUnpremul_SkAlphaType), pixels.data(), (size_t)width * 4, 0, 0);
                }
            }
            if (!ok || pixels.size() != (size_t)width * height * 4) return false;
            sk_sp<SkImage> image;
            if (e.id == "absent.fracture3d") {
                image = OnGpu(Rgba(width, height, pixels.data(), kUnpremul_SkAlphaType, SkColorSpace::MakeSRGB()));
                if (!image) return false;
            }
            const auto value = [&](const char* name, int i, float fallback) { return Value(e, d ? &d->defaults : nullptr, name, i, t, fallback); };
            const bool handing = pass && k == last;
            SkPictureRecorder recorder;
            SkCanvas* out = handing ? canvas : recorder.beginRecording(bounds);
            const auto& sourceLayers = layer.sight.layers ? *layer.sight.layers : EffectSiblings() ? *EffectSiblings() : scene.layers;
            const Layer& original = layer.sight.layer ? *layer.sight.layer : layer;
            const Placement world = EffectivePlacement(sourceLayers, original, timeMs);
            const LightSet lights = SceneLights(sourceLayers, timeMs);
            const SkM44 orientation = Orientation(layer, timeMs);
            PieceView view;
            view.origin = {world.location.x(), world.location.y(), world.z};
            SeenPieces(layer, timeMs, at.center(), orientation, &view);
            const SkPoint anchor = placed.mapPoint(world.pivot);
            const SkV4 shift = orientation.map(at.centerX() - anchor.fX, at.centerY() - anchor.fY, 0, 0);
            view.shift = {shift.x, shift.y, shift.z};
            pieces3d::Draw(out, e.id, at, orientation, value, pixels, width, height, image.get(), lights, view, handing ? pass : nullptr);
            if (handing) return true;
            sk_sp<SkPicture> result = recorder.finishRecordingAsPicture();
            current = [result](SkCanvas* c) { c->drawPicture(result); };
            from = k + 1;
        }
        SkPictureRecorder recorder;
        SkCanvas* out = pass ? recorder.beginRecording(bounds) : canvas;
        SkPaint paint;
        paint.setImageFilter(chain(scene, layer, timeMs, at, bounds, local, placed, nullptr, nullptr, -1, from, nullptr, 0, interactivePreview, previewProxyScale));
        out->saveLayer(&bounds, &paint);
        current(out);
        out->restore();
        if (pass) pass->picture(recorder.finishRecordingAsPicture(), canvas->getTotalMatrix(), pass->depth);
        return true;
    }
    const bool seesBehind = lift < 0 && behind(layer), bent = lift < 0 && Bent(layer, t, timeMs);
    const float margin = bent ? std::max({(float)scene.width, (float)scene.height, bounds.width(), bounds.height()}) : 0;
    const bool capture = !bent && lift < 0 && std::any_of(layer.effects.begin(), layer.effects.end(), [](const LayerEffect& e) { return !e.hidden && WrapsLayer(e.id); });
    const SkRect window = capture ? Budgeted(SkRect::MakeWH(at.width(), at.height()), local, canvas->getTotalMatrix(), kWrapPixels) : SkRect::MakeEmpty();
    SkRect drawn = SkRect::MakeEmpty();
    const float around = bent ? margin : reaches(layer) ? std::min(48.0f, std::max(extraPad, std::max(bounds.width(), bounds.height()) / 4)) : 0;
    sk_sp<SkImageFilter> content = seesBehind ? record(source, &drawn, around, window.isEmpty() ? nullptr : &window) : nullptr;
    sk_sp<SkImageFilter> under = below && needs(layer, &Definition::below) ? record(below) : nullptr;
    const LayerEffect* adjustment = lift >= 0 ? &layer.effects[lift] : nullptr;
    const Definition* adjustmentType = adjustment ? find(adjustment->id) : nullptr;
    const auto setting = [&](const char* name) {
        return adjustment ? Value(*adjustment, adjustmentType ? &adjustmentType->defaults : nullptr, name, 0, t, 0) : 0.0f;
    };
    const float own = std::clamp(setting("mix"), 0.0f, 1.0f);
    const bool masked = setting("mask") > 0.5f, spill = setting("spill") > 0.5f;
    sk_sp<SkImageFilter> early;
    if (lift > 0) {
        const float margin = std::max({(float)scene.width, (float)scene.height, bounds.width(), bounds.height()});
        early = this->chain(scene, layer, timeMs, at, bounds, local, placed, record(source, nullptr, margin), nullptr, lift, -1, nullptr, 0, interactivePreview, previewProxyScale);
    }
    const auto shaped = [&](SkCanvas* c) {
        if (!early) return source(c);
        SkPaint p;
        p.setImageFilter(early);
        c->saveLayer(&bounds, &p);
        c->restore();
    };
    const auto adjust = [&](SkCanvas* c) {
        if (own > 0) {
            c->saveLayerAlphaf(&bounds, own);
            shaped(c);
            c->restore();
        }
        if (masked) {
            SkPaint mask;
            mask.setBlendMode(SkBlendMode::kDstIn);
            c->saveLayer(&bounds, &mask);
            shaped(c);
            c->restore();
        }
    };
    if (!seesBehind && grab) {
        sk_sp<SkImage> image;
        sk_sp<SkSpecialImage> backdrop;
        SkRect imageGrid = SkRect::MakeEmpty(), region = bounds;
        SkMatrix fromDevice;
        SkIRect taken = SkIRect::MakeEmpty();
        int done = lift;
        bool failed = false;
        const auto bare = [&](int from, int to) {
            for (int j = std::max(from, 0); j < to; j++) {
                const Definition* dx = layer.effects[j].hidden ? nullptr : find(layer.effects[j].id);
                if (dx && (dx->hasShader() || BuiltIn(layer.effects[j].id))) return false;
            }
            return true;
        };
        const int first = diffusing(layer, lift, t);
        if (first >= 0 && lift < 0 && bare(0, first)) {
            SkRect measured;
            record(source, &measured);
            if (!region.intersect(measured)) region.setEmpty();
        }
        for (int k = first; k >= 0 && !failed; k = diffusing(layer, done, t)) {
            if (image) region = bare(done + 1, k) ? imageGrid : bounds;
            const LayerEffect& e = layer.effects[k];
            const Definition* d = find(e.id);
            const float cell = std::clamp(std::round(Value(e, &d->defaults, "pixel", 0, t, 1)), 1.0f, 256.0f);
            const auto snap = [&](float v, float origin, bool up) { return origin + (up ? std::ceil((v - origin) / cell) : std::floor((v - origin) / cell)) * cell; };
            const SkRect grid = SkRect::MakeLTRB(snap(region.left(), at.left(), false), snap(region.top(), at.top(), false),
                                                 snap(region.right(), at.left(), true), snap(region.bottom(), at.top(), true));
            const int gw = (int)std::lround(grid.width() / cell), gh = (int)std::lround(grid.height() / cell);
            if (lift >= 0 && !image) {
                SkDevice* device = SkCanvasPriv::TopDevice(canvas);
                if (device && device->localToDevice().invert(&fromDevice)) {
                    taken = device->localToDevice().mapRect(grid).roundOut();
                    if (taken.intersect(SkIRect::MakeWH(device->width(), device->height()))) backdrop = device->snapSpecial(taken, true);
                }
            }
            std::vector<uint8_t> pixels;
            failed = gw <= 0 || gh <= 0 || (int64_t)gw * gh > 4096 * 4096 || (lift >= 0 && !image && !backdrop);
            if (failed) break;
            sk_sp<SkImageFilter> before = this->chain(scene, layer, timeMs, at, bounds, local, placed, nullptr, under, k, done + 1, nullptr, 0, interactivePreview, previewProxyScale);
            const bool read = grab(gw, gh, [&](SkCanvas* c) {
                c->scale(1 / cell, 1 / cell);
                c->translate(-grid.left(), -grid.top());
                SkPaint p;
                p.setImageFilter(before);
                c->saveLayer(&grid, &p);
                if (image) {
                    c->drawImageRect(image, imageGrid, SkSamplingOptions(SkFilterMode::kLinear));
                } else if (lift < 0) {
                    source(c);
                } else {
                    c->save();
                    c->concat(fromDevice);
                    c->drawImageRect(backdrop->asImage(), SkRect::Make(backdrop->subset()), SkRect::Make(taken), SkSamplingOptions(SkFilterMode::kLinear),
                                     nullptr, SkCanvas::kStrict_SrcRectConstraint);
                    c->restore();
                    adjust(c);
                }
                c->restore();
            }, &pixels);
            backdrop.reset();
            failed = !read || pixels.size() != (size_t)gw * gh * 4;
            if (failed) break;
            const float strength = Value(e, &d->defaults, "dither", 0, t, 1);
            Diffuse(&pixels, gw, gh, *palette(e, d, t), method(e, d, t), std::isfinite(strength) ? std::clamp(strength, 0.0f, 8.0f) : 0.0f,
                    std::clamp(Value(e, &d->defaults, "alpha", 0, t, 1), 0.0f, 1.0f));
            image = OnGpu(Owned(std::move(pixels), gw, gh));
            imageGrid = grid;
            done = k;
            failed = !image;
        }
        if (image && !failed) {
            SkPaint paint;
            paint.setImageFilter(this->chain(scene, layer, timeMs, at, bounds, local, placed, nullptr, under, -1, done + 1, nullptr, 0, interactivePreview, previewProxyScale));
            if (lift >= 0) paint.setBlendMode(masked && !spill ? SkBlendMode::kSrcOver : SkBlendMode::kSrc);
            canvas->saveLayer(&bounds, &paint);
            canvas->drawImageRect(image, imageGrid, SkSamplingOptions(SkFilterMode::kNearest));
            canvas->restore();
            return true;
        }
    }
    SkRect inside = local, layerBounds = bounds;
    const sk_sp<SkImageFilter> captured = capture && !seesBehind && !window.isEmpty() ? record(source, nullptr, 0, &window) : nullptr;
    if (!capture && !bent && !seesBehind && lift < 0 && reaches(layer)) {
        const float expand = extraPad > 0.0f ? extraPad : 48.0f;
        SkRect wanted = at.makeOutset(expand, expand);
        const SkRect viewport = SkRect::MakeIWH(std::max(scene.width, 1), std::max(scene.height, 1));
        const SkRect clampRect = (bounds.width() > 0 && bounds.height() > 0) ? bounds : viewport;
        if (wanted.intersect(clampRect)) layerBounds.join(wanted);
    }
    bool hasNativeGlEffect = false;
    if (!seesBehind && !bent && !capture) {
        if (auto* grCtx = GrAsDirectContext(canvas->recordingContext())) {
            if (gl_effects::isSupported(grCtx)) {
                const size_t startCheck = lift >= 0 ? (size_t)(lift + 1) : 0;
                for (size_t k = startCheck; k < layer.effects.size(); k++) {
                    const LayerEffect& e = layer.effects[k];
                    if (e.hidden || (e.id != "absent.sglow" && e.id != "absent.ssharpen")) continue;
                    const Definition* d = find(e.id);
                    if (!IsIdentityEffect(e, d ? &d->defaults : nullptr, t)) {
                        hasNativeGlEffect = true;
                        break;
                    }
                }
            }
        }
    }
    const bool usePingPong = !seesBehind && !bent && !capture && (activeEffects >= 3 || hasNativeGlEffect);
    bool hasCacheKey = false;
    EffectCacheKey effectCacheKey{};
    SkIRect cacheTaken = SkIRect::MakeEmpty();
    SkMatrix cacheToDevice = SkMatrix::I();
    SkMatrix cacheFromDevice = SkMatrix::I();
    int cachePw = 0;
    int cachePh = 0;
    float cacheEvalScale = 1.0f;

    if (lift < 0 && !seesBehind && !bent && !capture && !sharp && canvas->recordingContext() && !canvas->getTotalMatrix().hasPerspective()) {
        SkDevice* device = SkCanvasPriv::TopDevice(canvas);
        cacheToDevice = device ? device->localToDevice() : canvas->getTotalMatrix();
        cacheTaken = cacheToDevice.hasPerspective() ? layerBounds.roundOut() : cacheToDevice.mapRect(layerBounds).roundOut();
        if (device) {
            cacheTaken.intersect(SkIRect::MakeWH(device->width(), device->height()));
        }
        const int takenW = cacheTaken.width();
        const int takenH = cacheTaken.height();
        if (takenW > 0 && takenH > 0 && takenW <= 4096 && takenH <= 4096 && cacheToDevice.invert(&cacheFromDevice)) {
            bool skipCache = layer.video || (layer.children && !layer.children->empty()) || layer.keyedPoints;
            if (!skipCache && diffusing(layer, lift, t) >= 0) {
                skipCache = true;
            }
            for (const LayerEffect& e : layer.effects) {
                if (skipCache) break;
                if (e.hidden || e.id == kLift || (layer.video && e.id == "absent.datamosh")) continue;
                const Definition* d = find(e.id);
                const auto* defaults = d ? &d->defaults : nullptr;
                if (IsIdentityEffect(e, defaults, t)) continue;
                if (d && (d->timed || d->backdrop || d->below)) {
                    skipCache = true;
                    break;
                }
                if (pieces3d::IsEffect(e.id) || TextEffect(e.id) || DrawingEffect(e.id) || ParticleEffect(e.id)) {
                    skipCache = true;
                    break;
                }
                if (e.id == kPuppet && PuppetNumber(e, "sway", t, 0, 0, 1) >= 0.5f && PuppetNumber(e, "swayAmount", t, 15, 0, 500) > 0.0f) {
                    skipCache = true;
                    break;
                }
            }
            if (!skipCache) {
                if (interactivePreview && previewProxyScale < 0.99f) {
                    cacheEvalScale = std::clamp(previewProxyScale, 0.25f, 1.0f);
                    const int minEdge = std::min(takenW, takenH);
                    if (minEdge * cacheEvalScale < 128.0f) {
                        cacheEvalScale = std::min(1.0f, 128.0f / (float)minEdge);
                    }
                }
                if (usePingPong) {
                    constexpr int kMaxPingPongEdge = 2048;
                    const int curMax = std::max(takenW, takenH);
                    if (curMax > 0 && curMax * cacheEvalScale > kMaxPingPongEdge) {
                        cacheEvalScale = (float)kMaxPingPongEdge / (float)curMax;
                    }
                }
                cachePw = std::max(1, (int)std::round(takenW * cacheEvalScale));
                cachePh = std::max(1, (int)std::round(takenH * cacheEvalScale));
                uint64_t hash = 14695981039346656037ULL;
                const auto mixBytes = [&](const void* data, size_t len) {
                    const uint8_t* bytes = static_cast<const uint8_t*>(data);
                    for (size_t i = 0; i < len; i++) {
                        hash ^= bytes[i];
                        hash *= 1099511628211ULL;
                    }
                };
                const auto mixFloat = [&](float v) {
                    const float norm = (v == 0.0f) ? 0.0f : v;
                    mixBytes(&norm, sizeof(norm));
                };
                const auto mixStr = [&](const std::string& s) {
                    const size_t sz = s.size();
                    mixBytes(&sz, sizeof(sz));
                    if (sz > 0) mixBytes(s.data(), sz);
                };
                mixFloat(at.left());
                mixFloat(at.top());
                mixFloat(at.right());
                mixFloat(at.bottom());
                mixFloat(layerBounds.left());
                mixFloat(layerBounds.top());
                mixFloat(layerBounds.right());
                mixFloat(layerBounds.bottom());
                for (int i = 0; i < 9; i++) mixFloat(placed[i]);
                for (int i = 0; i < 9; i++) mixFloat(cacheToDevice[i]);
                mixFloat(sourceInset);
                mixStr(layer.fillType);
                mixFloat(layer.opacity.get(0, t, 1.0f));
                for (int i = 0; i < 4; i++) mixFloat(layer.fillColor.get(i, t, 0.0f));
                mixBytes(&layer.stroke.present, sizeof(layer.stroke.present));
                if (layer.stroke.present) {
                    for (int i = 0; i < 4; i++) mixFloat(layer.stroke.color.get(i, t, 0.0f));
                    mixFloat(layer.stroke.size.get(0, t, 0.0f));
                }
                mixBytes(&layer.shadow.enabled, sizeof(layer.shadow.enabled));
                if (layer.shadow.enabled) {
                    for (int i = 0; i < 4; i++) mixFloat(layer.shadow.color.get(i, t, 0.0f));
                    mixFloat(layer.shadow.size.get(0, t, 0.0f));
                    mixFloat(layer.shadow.opacity.get(0, t, 0.0f));
                    for (int i = 0; i < 2; i++) mixFloat(layer.shadow.offset.get(i, t, 0.0f));
                }
                for (const LayerEffect& e : layer.effects) {
                    if (e.hidden || e.id == kLift || (layer.video && e.id == "absent.datamosh")) continue;
                    const Definition* d = find(e.id);
                    const auto* defaults = d ? &d->defaults : nullptr;
                    if (IsIdentityEffect(e, defaults, t)) continue;
                    mixStr(e.id);
                    mixBytes(&e.owner, sizeof(e.owner));
                    mixBytes(&e.ownerStart, sizeof(e.ownerStart));
                    for (const Property& p : e.props) {
                        mixStr(p.name);
                        for (int i = 0; i < 4; i++) mixFloat(p.anim.get(i, t, 0.0f));
                    }
                }
                effectCacheKey = EffectCacheKey{
                    reinterpret_cast<uintptr_t>(canvas->recordingContext()),
                    layer.id,
                    cachePw,
                    cachePh,
                    mediaId,
                    hash,
                    0.0,
                    cacheEvalScale,
                };
                hasCacheKey = true;
                sk_sp<SkImage> cached;
                {
                    std::lock_guard<std::mutex> lock(fCacheLock);
                    for (auto it = fEffectCache.begin(); it != fEffectCache.end(); ++it) {
                        if (it->key == effectCacheKey) {
                            fEffectCache.splice(fEffectCache.begin(), fEffectCache, it);
                            cached = it->image;
                            break;
                        }
                    }
                }
                if (cached) {
                    canvas->save();
                    canvas->concat(cacheFromDevice);
                    canvas->drawImageRect(cached, SkRect::MakeWH((float)cachePw, (float)cachePh), SkRect::Make(cacheTaken),
                                          SkSamplingOptions(SkFilterMode::kLinear), nullptr, SkCanvas::kStrict_SrcRectConstraint);
                    canvas->restore();
                    return true;
                }
            }
        }
    }

    if (usePingPong) {
        const SkRect workBounds = lift < 0 ? layerBounds : bounds;
        SkDevice* device = SkCanvasPriv::TopDevice(canvas);
        const SkMatrix toDevice = device ? device->localToDevice() : canvas->getTotalMatrix();
        SkMatrix fromDevice;
        SkIRect taken = toDevice.hasPerspective() ? workBounds.roundOut() : toDevice.mapRect(workBounds).roundOut();
        if (device) {
            taken.intersect(SkIRect::MakeWH(device->width(), device->height()));
        }
        const bool canMap = !taken.isEmpty() && toDevice.invert(&fromDevice);
        if (canMap) {
            constexpr int kMaxPingPongEdge = 2048;
            const int origW = taken.width();
            const int origH = taken.height();
            float downScale = 1.0f;
            if (interactivePreview && previewProxyScale < 0.99f && origW > 0 && origH > 0) {
                downScale = std::clamp(previewProxyScale, 0.25f, 1.0f);
                const int minEdge = std::min(origW, origH);
                if (minEdge * downScale < 128.0f) {
                    downScale = std::min(1.0f, 128.0f / (float)minEdge);
                }
            }
            const int curMax = std::max(origW, origH);
            if (curMax > 0 && curMax * downScale > kMaxPingPongEdge) {
                downScale = (float)kMaxPingPongEdge / (float)curMax;
            }
            const int maxViewportW = device ? std::max(1, device->width() + 48) : kMaxPingPongEdge;
            const int maxViewportH = device ? std::max(1, device->height() + 48) : kMaxPingPongEdge;
            const int pw = std::min(maxViewportW, hasCacheKey ? cachePw : std::max(1, (int)std::round(origW * downScale)));
            const int ph = std::min(maxViewportH, hasCacheKey ? cachePh : std::max(1, (int)std::round(origH * downScale)));
            const SkImageInfo surfInfo = SkImageInfo::Make(pw, ph, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
            PooledSurfaceLease pingLease(canvas, surfInfo);
            PooledSurfaceLease pongLease(canvas, surfInfo);
            sk_sp<SkSurface> ping = pingLease.surface;
            sk_sp<SkSurface> pong = pongLease.surface;
            if (ping && pong) {
                const int surfaceAllocCount = 2;
                const size_t intermediateBytes = (size_t)pw * ph * 4 * 2;
                const float sx = (float)pw / (float)std::max(1, origW);
                const float sy = (float)ph / (float)std::max(1, origH);
                const SkMatrix toPing = SkMatrix::Scale(sx, sy) *
                                        SkMatrix::Translate(-(float)taken.left(), -(float)taken.top()) *
                                        toDevice;
                bool initOk = true;
                {
                    SkCanvas* pc = ping->getCanvas();
                    pc->clear(SK_ColorTRANSPARENT);
                    if (lift < 0) {
                        pc->save();
                        pc->setMatrix(toPing);
                        source(pc);
                        pc->restore();
                    } else {
                        sk_sp<SkSpecialImage> backdrop = device ? device->snapSpecial(taken, true) : nullptr;
                        if (!backdrop) {
                            initOk = false;
                        } else {
                            pc->drawImageRect(backdrop->asImage(), SkRect::Make(backdrop->subset()),
                                              SkRect::MakeWH((float)pw, (float)ph),
                                              SkSamplingOptions(SkFilterMode::kLinear), nullptr, SkCanvas::kStrict_SrcRectConstraint);
                            pc->save();
                            pc->setMatrix(toPing);
                            adjust(pc);
                            pc->restore();
                        }
                    }
                }
                if (initOk) {
                    const size_t startIdx = lift >= 0 ? (size_t)(lift + 1) : 0;
                    int executed = 0;
                    for (size_t k = startIdx; k < layer.effects.size(); k++) {
                        const LayerEffect& e = layer.effects[k];
                        if (e.hidden || e.id == kLift || (layer.video && e.id == "absent.datamosh")) continue;
                        const Definition* d = find(e.id);
                        const auto* defaults = d ? &d->defaults : nullptr;
                        if (IsIdentityEffect(e, defaults, t)) continue;
                        static std::atomic<int> sPingPongProfileCount{0};
                        static constexpr bool kPingPongProfilingEnabled = true; // profiling switch (CPU/submission timing only)
                        const int pingPongFrame = sPingPongProfileCount.fetch_add(1, std::memory_order_relaxed);
                        const bool logThisFrame = kPingPongProfilingEnabled && (pingPongFrame < 3 || (pingPongFrame % 10 == 0));
                        const auto passStart = std::chrono::steady_clock::now();
                        if (e.id == "absent.sglow") {
                            if (auto* grCtx = GrAsDirectContext(ping->recordingContext())) {
                                gl_effects::SGlowParams gp;
                                gp.brightness = Value(e, defaults, "brightness", 0, t, 2.0f);
                                gp.colorR = Value(e, defaults, "color", 1, t, 1.0f);
                                gp.colorG = Value(e, defaults, "color", 2, t, 1.0f);
                                gp.colorB = Value(e, defaults, "color", 3, t, 1.0f);
                                gp.threshold = Value(e, defaults, "threshold", 0, t, 0.5f);
                                gp.thresholdAddR = Value(e, defaults, "thresholdAddColor", 1, t, 0.0f);
                                gp.thresholdAddG = Value(e, defaults, "thresholdAddColor", 2, t, 0.0f);
                                gp.thresholdAddB = Value(e, defaults, "thresholdAddColor", 3, t, 0.0f);
                                gp.glowWidth = Value(e, defaults, "glowWidth", 0, t, 96.0f);
                                gp.widthX = Value(e, defaults, "widthX", 0, t, 1.0f);
                                gp.widthY = Value(e, defaults, "widthY", 0, t, 1.0f);
                                gp.widthRed = Value(e, defaults, "widthRed", 0, t, 1.0f);
                                gp.widthGreen = Value(e, defaults, "widthGreen", 0, t, 1.2f);
                                gp.widthBlue = Value(e, defaults, "widthBlue", 0, t, 1.4f);
                                gp.pixelScale = (tPixel > 0.0f ? tPixel : 1.0f) * downScale;
                                gp.subpixel = Value(e, defaults, "subpixel", 0, t, 1.0f) > 0.5f;
                                gp.show = (int)std::lround(Value(e, defaults, "show", 0, t, 0.0f));
                                gp.combine = (int)std::lround(Value(e, defaults, "combine", 0, t, 2.0f));
                                gp.edgeMode = (int)std::lround(Value(e, defaults, "edgeMode", 0, t, 1.0f));
                                gp.affectAlpha = Value(e, defaults, "affectAlpha", 0, t, 1.0f);
                                gp.glowFromAlpha = Value(e, defaults, "glowFromAlpha", 0, t, 0.0f);
                                gp.glowUnderSource = Value(e, defaults, "glowUnderSource", 0, t, 0.0f);
                                gp.sourceOpacity = Value(e, defaults, "sourceOpacity", 0, t, 1.0f);
                                gp.draft = interactivePreview;
                                if (sk_sp<SkImage> srcImg = ping->makeImageSnapshot()) {
                                    if (sk_sp<SkImage> glowOut = gl_effects::runSGlow(grCtx, srcImg, gp)) {
                                        SkCanvas* qc = pong->getCanvas();
                                        SkPaint copyPaint;
                                        copyPaint.setBlendMode(SkBlendMode::kSrc);
                                        qc->drawImage(glowOut, 0, 0, SkSamplingOptions(), &copyPaint);
                                        std::swap(ping, pong);
                                        executed++;
                                        if (executed % 3 == 0) grCtx->flush();
                                        const double passMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - passStart).count();
                                        if (logThisFrame || (kPingPongProfilingEnabled && passMs > 33.0)) {
                                            __android_log_print(ANDROID_LOG_INFO, "AMPerf", "pingpong effect=%s pass=%zu cpu_submit_ms=%.2f res=%dx%d surfs=%d est_bytes=%zu frame=%d%s (CPU/submission timing, not GPU)",
                                                                e.id.c_str(), k, passMs, pw, ph, surfaceAllocCount, intermediateBytes, pingPongFrame, passMs > 33.0 ? " slow=1" : "");
                                        }
                                        continue;
                                    }
                                }
                            }
                        } else if (e.id == "absent.ssharpen") {
                            if (auto* grCtx = GrAsDirectContext(ping->recordingContext())) {
                                gl_effects::SSharpenParams sp;
                                sp.sharpenAmp = Value(e, defaults, "sharpenAmp", 0, t, 1.0f);
                                sp.edgeThreshold = Value(e, defaults, "edgeThreshold", 0, t, 0.15f);
                                sp.smallDetailSize = Value(e, defaults, "smallDetailSize", 0, t, 2.4f);
                                sp.scaleTiny = Value(e, defaults, "scaleTiny", 0, t, 3.0f);
                                sp.scaleSmall = Value(e, defaults, "scaleSmall", 0, t, 1.5f);
                                sp.scaleMedium = Value(e, defaults, "scaleMedium", 0, t, 1.0f);
                                sp.scaleLarge = Value(e, defaults, "scaleLarge", 0, t, 2.0f);
                                sp.sharpenLuma = Value(e, defaults, "sharpenLuma", 0, t, 1.0f);
                                sp.sharpenChroma = Value(e, defaults, "sharpenChroma", 0, t, 1.0f);
                                sp.sharpenRed = Value(e, defaults, "sharpenRed", 0, t, 1.0f);
                                sp.sharpenGreen = Value(e, defaults, "sharpenGreen", 0, t, 1.0f);
                                sp.sharpenBlue = Value(e, defaults, "sharpenBlue", 0, t, 1.0f);
                                sp.pixelScale = (tPixel > 0.0f ? tPixel : 1.0f) * downScale;
                                sp.draft = interactivePreview;
                                if (sk_sp<SkImage> srcImg = ping->makeImageSnapshot()) {
                                    if (sk_sp<SkImage> sharpOut = gl_effects::runSSharpen(grCtx, srcImg, sp)) {
                                        if (sharpOut.get() != srcImg.get()) {
                                            SkCanvas* qc = pong->getCanvas();
                                            SkPaint copyPaint;
                                            copyPaint.setBlendMode(SkBlendMode::kSrc);
                                            qc->drawImage(sharpOut, 0, 0, SkSamplingOptions(), &copyPaint);
                                            std::swap(ping, pong);
                                            executed++;
                                            if (executed % 3 == 0) grCtx->flush();
                                        }
                                        const double passMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - passStart).count();
                                        if (logThisFrame || (kPingPongProfilingEnabled && passMs > 33.0)) {
                                            __android_log_print(ANDROID_LOG_INFO, "AMPerf", "pingpong effect=%s pass=%zu cpu_submit_ms=%.2f res=%dx%d surfs=%d est_bytes=%zu frame=%d%s (CPU/submission timing, not GPU)",
                                                                e.id.c_str(), k, passMs, pw, ph, surfaceAllocCount, intermediateBytes, pingPongFrame, passMs > 33.0 ? " slow=1" : "");
                                        }
                                        continue;
                                    }
                                }
                            }
                        }
                        sk_sp<SkImageFilter> stepFilter = this->chain(scene, layer, timeMs, at, workBounds, inside, placed, nullptr, under, (int)k + 1, (int)k, nullptr, sourceInset, interactivePreview, previewProxyScale);
                        if (!stepFilter) continue;
                        sk_sp<SkImage> srcImg = ping->makeImageSnapshot();
                        if (!srcImg) break;
                        SkCanvas* qc = pong->getCanvas();
                        qc->clear(SK_ColorTRANSPARENT);
                        qc->save();
                        qc->setMatrix(toPing);
                        SkPaint fxPaint;
                        fxPaint.setImageFilter(std::move(stepFilter));
                        qc->saveLayer(&workBounds, &fxPaint);
                        qc->save();
                        qc->concat(fromDevice);
                        qc->drawImageRect(srcImg, SkRect::MakeWH((float)pw, (float)ph), SkRect::Make(taken),
                                          SkSamplingOptions(SkFilterMode::kLinear), nullptr, SkCanvas::kStrict_SrcRectConstraint);
                        qc->restore();
                        qc->restore();
                        qc->restore();
                        std::swap(ping, pong);
                        executed++;
                        if (executed % 3 == 0) {
                            if (auto* ctx = GrAsDirectContext(ping->recordingContext())) {
                                ctx->flush();
                            }
                        }
                        const double passMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - passStart).count();
                        if (logThisFrame || (kPingPongProfilingEnabled && passMs > 33.0)) {
                            __android_log_print(ANDROID_LOG_INFO, "AMPerf", "pingpong effect=%s pass=%zu cpu_submit_ms=%.2f res=%dx%d surfs=%d est_bytes=%zu frame=%d%s (CPU/submission timing, not GPU)",
                                                e.id.c_str(), k, passMs, pw, ph, surfaceAllocCount, intermediateBytes, pingPongFrame, passMs > 33.0 ? " slow=1" : "");
                        }
                    }
                    // Ensure all pending draws on ping surface are flushed before snapshot
                    if (auto* grCtx = GrAsDirectContext(ping->recordingContext())) {
                        grCtx->flush();
                    }
                    if (sk_sp<SkImage> finalImg = ping->makeImageSnapshot()) {
                        if (hasCacheKey) {
                            std::lock_guard<std::mutex> lock(fCacheLock);
                            fEffectCache.push_front({effectCacheKey, finalImg});
                            if (fEffectCache.size() > kMaxEffectCacheEntries) {
                                fEffectCache.pop_back();
                            }
                        }
                        SkPaint outPaint;
                        if (lift >= 0) outPaint.setBlendMode(masked && !spill ? SkBlendMode::kSrcOver : SkBlendMode::kSrc);
                        canvas->save();
                        canvas->concat(fromDevice);
                        canvas->drawImageRect(finalImg, SkRect::MakeWH((float)pw, (float)ph), SkRect::Make(taken),
                                              SkSamplingOptions(SkFilterMode::kLinear), &outPaint, SkCanvas::kStrict_SrcRectConstraint);
                        canvas->restore();
                        return true;
                    }
                }
            }
        }
    }
    if (bent) {
        SkRect measured = drawn;
        if (!seesBehind) record(source, &measured, margin);
        const float scale = canvas->getTotalMatrix().getMinScale(), pad = scale > 0 ? 4 / scale : 4;
        inside = measured.makeOffset(-at.left(), -at.top()).makeOutset(pad, pad);
        const float spread = InsideGroup() ? margin : 0;
        layerBounds.join(inside.makeOffset(at.left(), at.top()).makeOutset(spread, spread));
    }
    sk_sp<SkImageFilter> filter = this->chain(scene, layer, timeMs, at, layerBounds, inside, placed, std::move(content), std::move(under), -1, -1,
                                              capture && !window.isEmpty() ? &window : nullptr, sourceInset, interactivePreview, previewProxyScale);
    if (!filter && lift < 0) return false;
    if (seesBehind) {
        float reach = 0;
        bool glowOnly = true;
        for (const LayerEffect& e : layer.effects) {
            const Definition* d = find(e.id);
            if (e.hidden || !(BuiltIn(e.id) || (d && d->hasShader()))) continue;
            if (e.id != "absent.glow") { glowOnly = false; break; }
            reach += GlowExtent([&](const char* name, int i, float fallback) { return Value(e, d ? &d->defaults : nullptr, name, i, t, fallback); });
        }
        SkPaint replace;
        replace.setBlendMode(SkBlendMode::kSrc);
        canvas->save();
        if (glowOnly && !drawn.isEmpty()) {
            const SkRect region = drawn.makeOutset(reach, reach);
            canvas->save();
            canvas->clipRect(bounds);
            canvas->clipRect(region, SkClipOp::kDifference);
            canvas->drawColor(SK_ColorTRANSPARENT, SkBlendMode::kSrc);
            canvas->restore();
            canvas->clipRect(region);
        }
        canvas->saveLayer(SkCanvas::SaveLayerRec(&bounds, &replace, filter.get(), 0));
        canvas->restore();
        canvas->restore();
        return true;
    }
    sk_sp<SkImageFilter> finalFilter = captured
        ? SkImageFilters::Compose(std::move(filter), captured->makeWithLocalMatrix(SkMatrix::Translate(at.left(), at.top())))
        : std::move(filter);
    SkPaint paint;
    paint.setImageFilter(finalFilter);
    if (lift < 0) {
        if (hasCacheKey) {
            SkDevice* cacheDev = SkCanvasPriv::TopDevice(canvas);
            if (cacheDev) {
                cachePw = std::min(cachePw, std::max(1, cacheDev->width() + 48));
                cachePh = std::min(cachePh, std::max(1, cacheDev->height() + 48));
            }
            const SkImageInfo info = SkImageInfo::Make(cachePw, cachePh, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
            PooledSurfaceLease surfaceLease(canvas, info);
            if (sk_sp<SkSurface> surface = surfaceLease.surface) {
                const auto passStart = std::chrono::steady_clock::now();
                const int surfaceAllocCount = 1;
                const size_t intermediateBytes = (size_t)cachePw * cachePh * 4;
                SkCanvas* sc = surface->getCanvas();
                sc->clear(SK_ColorTRANSPARENT);
                const float sx = (float)cachePw / (float)cacheTaken.width();
                const float sy = (float)cachePh / (float)cacheTaken.height();
                const SkMatrix toSurf = SkMatrix::Scale(sx, sy) *
                                        SkMatrix::Translate(-(float)cacheTaken.left(), -(float)cacheTaken.top()) *
                                        cacheToDevice;
                sc->setMatrix(toSurf);
                sc->saveLayer(&layerBounds, &paint);
                if (!captured) source(sc);
                sc->restore();
                if (sk_sp<SkImage> outImg = surface->makeImageSnapshot()) {
                    const double passMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - passStart).count();
                    static std::atomic<int> sCacheMissProfileCount{0};
                    static constexpr bool kCacheMissProfilingEnabled = true; // profiling switch (CPU/submission timing only)
                    const int cacheFrame = sCacheMissProfileCount.fetch_add(1, std::memory_order_relaxed);
                    if (kCacheMissProfilingEnabled && (cacheFrame < 3 || (cacheFrame % 10 == 0) || passMs > 33.0)) {
                        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "cache_miss layer=%lld cpu_submit_ms=%.2f res=%dx%d surfs=%d est_bytes=%zu frame=%d%s (CPU/submission timing, not GPU)",
                                            (long long)layer.id, passMs, cachePw, cachePh, surfaceAllocCount, intermediateBytes, cacheFrame, passMs > 33.0 ? " slow=1" : "");
                    }
                    {
                        std::lock_guard<std::mutex> lock(fCacheLock);
                        fEffectCache.push_front({effectCacheKey, outImg});
                        if (fEffectCache.size() > kMaxEffectCacheEntries) {
                            fEffectCache.pop_back();
                        }
                    }
                    canvas->save();
                    canvas->concat(cacheFromDevice);
                    canvas->drawImageRect(outImg, SkRect::MakeWH((float)cachePw, (float)cachePh), SkRect::Make(cacheTaken),
                                          SkSamplingOptions(SkFilterMode::kLinear), nullptr, SkCanvas::kStrict_SrcRectConstraint);
                    canvas->restore();
                    return true;
                }
            }
        }
        const SkMatrix m = canvas->getTotalMatrix();
        SkMatrix back;
        if (!captured && canvas->imageInfo().colorType() == kUnknown_SkColorType && !m.hasPerspective() && m.invert(&back)) {
            SkPictureRecorder recorder;
            SkCanvas* c = recorder.beginRecording(m.mapRect(layerBounds));
            c->setMatrix(m);
            source(c);
            canvas->drawPicture(recorder.finishRecordingAsPicture(), &back, &paint);
            return true;
        }
        canvas->saveLayer(&layerBounds, &paint);
        if (!captured) source(canvas);
        canvas->restore();
        return true;
    }
    paint.setBlendMode(masked && !spill ? SkBlendMode::kSrcOver : SkBlendMode::kSrc);
    SkIRect taken, subset;
    SkMatrix fromDevice;
    const sk_sp<SkImage> still = held(canvas, scene, layer, timeMs, bounds, &taken, &subset, &fromDevice);
    if (still) {
        canvas->saveLayer(&bounds, nullptr);
        canvas->save();
        canvas->concat(fromDevice);
        canvas->drawImageRect(still, SkRect::Make(subset), SkRect::Make(taken), SkSamplingOptions(), nullptr, SkCanvas::kStrict_SrcRectConstraint);
        canvas->restore();
    }
    canvas->saveLayer(SkCanvas::SaveLayerRec(&bounds, &paint, SkCanvas::kInitWithPrevious_SaveLayerFlag));
    adjust(canvas);
    canvas->restore();
    if (still) canvas->restore();
    return true;
}

namespace {

bool SkipJsonWs(const std::string& s, size_t& i) {
    while (i < s.size() && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++;
    return i < s.size();
}

bool ParseJsonString(const std::string& s, size_t& i, std::string* out) {
    if (i >= s.size() || s[i] != '"') return false;
    i++;
    out->clear();
    while (i < s.size()) {
        char c = s[i++];
        if (c == '"') return true;
        if (c == '\\' && i < s.size()) {
            char e = s[i++];
            switch (e) {
                case '"': out->push_back('"'); break;
                case '\\': out->push_back('\\'); break;
                case '/': out->push_back('/'); break;
                case 'b': out->push_back('\b'); break;
                case 'f': out->push_back('\f'); break;
                case 'n': out->push_back('\n'); break;
                case 'r': out->push_back('\r'); break;
                case 't': out->push_back('\t'); break;
                case 'u': {
                    if (i + 4 <= s.size()) {
                        unsigned int cp = 0;
                        for (int k = 0; k < 4; k++) {
                            char h = s[i + k];
                            cp <<= 4;
                            if (h >= '0' && h <= '9') cp |= (unsigned int)(h - '0');
                            else if (h >= 'a' && h <= 'f') cp |= (unsigned int)(h - 'a' + 10);
                            else if (h >= 'A' && h <= 'F') cp |= (unsigned int)(h - 'A' + 10);
                        }
                        i += 4;
                        if (cp < 0x80) out->push_back((char)cp);
                        else if (cp < 0x800) {
                            out->push_back((char)(0xC0 | (cp >> 6)));
                            out->push_back((char)(0x80 | (cp & 0x3F)));
                        } else {
                            out->push_back((char)(0xE0 | (cp >> 12)));
                            out->push_back((char)(0x80 | ((cp >> 6) & 0x3F)));
                            out->push_back((char)(0x80 | (cp & 0x3F)));
                        }
                    }
                    break;
                }
                default: out->push_back(e); break;
            }
        } else {
            out->push_back(c);
        }
    }
    return false;
}

void SkipJsonValue(const std::string& s, size_t& i) {
    if (!SkipJsonWs(s, i)) return;
    if (s[i] == '"') {
        std::string tmp;
        ParseJsonString(s, i, &tmp);
        return;
    }
    if (s[i] == '{' || s[i] == '[') {
        char open = s[i], close = (open == '{') ? '}' : ']';
        int depth = 1;
        i++;
        while (i < s.size() && depth > 0) {
            if (s[i] == '"') {
                std::string tmp;
                ParseJsonString(s, i, &tmp);
                continue;
            }
            if (s[i] == open) depth++;
            else if (s[i] == close) depth--;
            i++;
        }
        return;
    }
    while (i < s.size() && s[i] != ',' && s[i] != '}' && s[i] != ']') i++;
}

bool ParseJsonNumber(const std::string& s, size_t& i, double* out) {
    if (!SkipJsonWs(s, i)) return false;
    const char* start = s.c_str() + i;
    char* end = nullptr;
    double val = std::strtod(start, &end);
    if (end == start) return false;
    i = (size_t)(end - s.c_str());
    *out = val;
    return true;
}

std::vector<float> ParseColorString(const std::string& hex) {
    std::string h = hex;
    if (!h.empty() && h[0] == '#') h = h.substr(1);
    if (h.size() == 6) h = "ff" + h;
    if (h.size() != 8) return {1.0f, 1.0f, 0.35f, 0.15f};
    unsigned int v = (unsigned int)std::strtoul(h.c_str(), nullptr, 16);
    float a = ((v >> 24) & 0xff) / 255.0f;
    float r = ((v >> 16) & 0xff) / 255.0f;
    float g = ((v >> 8) & 0xff) / 255.0f;
    float b = (v & 0xff) / 255.0f;
    if (a < 0.05f || (r < 0.02f && g < 0.02f && b < 0.02f)) {
        return {1.0f, 1.0f, 0.35f, 0.15f};
    }
    return {a, r, g, b};
}

sk_sp<SkImage> CreateAuditTestImage(const SkImageInfo& info, std::vector<uint8_t>* outPixels) {
    sk_sp<SkSurface> surf = SkSurfaces::Raster(info);
    if (!surf) return nullptr;
    SkCanvas* c = surf->getCanvas();
    c->clear(SK_ColorTRANSPARENT);
    SkPaint p;
    p.setAntiAlias(true);
    // Colorful gradient strips inside (6, 6, 58, 58) leaving transparent 6px border
    for (int y = 6; y < 58; y++) {
        float fy = (float)(y - 6) / 52.0f;
        uint8_t r = (uint8_t)std::lround(255.0f * (1.0f - fy));
        uint8_t g = (uint8_t)std::lround(255.0f * std::sin(fy * 3.14159f));
        uint8_t b = (uint8_t)std::lround(255.0f * fy);
        p.setColor(SkColorSetARGB(255, r, g, b));
        c->drawRect(SkRect::MakeXYWH(6.0f, (float)y, 52.0f, 1.0f), p);
    }
    // High-contrast shapes + semi-transparent edge
    p.setColor(SkColorSetARGB(255, 25, 30, 80));
    c->drawRect(SkRect::MakeXYWH(10.0f, 10.0f, 18.0f, 18.0f), p);
    p.setColor(SkColorSetARGB(255, 255, 255, 255));
    c->drawCircle(34.0f, 30.0f, 12.0f, p);
    p.setColor(SkColorSetARGB(160, 40, 235, 140));
    c->drawRect(SkRect::MakeXYWH(32.0f, 32.0f, 24.0f, 24.0f), p);
    p.setColor(SkColorSetARGB(255, 255, 220, 40));
    p.setStrokeWidth(3.0f);
    p.setStyle(SkPaint::kStroke_Style);
    c->drawLine(8.0f, 54.0f, 54.0f, 8.0f, p);
    sk_sp<SkImage> img = surf->makeImageSnapshot();
    if (img && outPixels) {
        outPixels->assign(64 * 64 * 4, 0);
        surf->readPixels(info, outPixels->data(), 64 * 4, 0, 0);
    }
    return img;
}

sk_sp<SkImage> CreateAuditGlyphImage(const SkImageInfo& info) {
    sk_sp<SkSurface> surf = SkSurfaces::Raster(info);
    if (!surf) return nullptr;
    SkCanvas* c = surf->getCanvas();
    c->clear(SK_ColorTRANSPARENT);
    SkPaint p;
    for (int cell = 0; cell < 16; cell++) {
        const float cx = (float)(cell % 4) * 16.0f;
        const float cy = (float)(cell / 4) * 16.0f;
        p.setColor(SkColorSetARGB(255, 255, 255, 255));
        c->drawRect(SkRect::MakeXYWH(cx + 2.0f, cy + 2.0f, 12.0f, 3.0f), p);
        c->drawRect(SkRect::MakeXYWH(cx + 2.0f + (float)(cell % 3) * 3.0f, cy + 5.0f, 3.0f, 9.0f), p);
        if (cell % 2 == 0) c->drawRect(SkRect::MakeXYWH(cx + 2.0f, cy + 11.0f, 12.0f, 3.0f), p);
    }
    return surf->makeImageSnapshot();
}

sk_sp<SkImage> CreateAuditPaletteImage() {
    static const uint32_t kPalettePx[4] = {
        0xff1a1affu, // vivid red (ABGR in RGBA_8888)
        0xff1ad9ffu, // vivid gold
        0xffffff00u, // vivid cyan
        0xffe61affu  // vivid magenta
    };
    return Rgba(4, 1, kPalettePx, kOpaque_SkAlphaType);
}

struct AuditStage {
    std::string sksl;
    std::string target;
    float downsample = 1.0f;
};

} // namespace

std::string AuditAllShaders(const std::string& jsonList) {
    int total = 0, active = 0, passthrough = 0, blank = 0, compileFailed = 0;
    std::vector<std::string> findings;
    size_t i = 0;
    if (!SkipJsonWs(jsonList, i) || jsonList[i] != '[') {
        return "Visual Render Audit: 0 total | 0 active & rendering | 0 no-visual-change (passthrough) | 0 blank/broken | 0 compile-failed";
    }
    const SkImageInfo info = SkImageInfo::Make(64, 64, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
    std::vector<uint8_t> inputPixels;
    sk_sp<SkImage> inputImg = CreateAuditTestImage(info, &inputPixels);
    sk_sp<SkImage> glyphImg = CreateAuditGlyphImage(info);
    sk_sp<SkImage> paletteImg = CreateAuditPaletteImage();
    sk_sp<SkImage> threshImg = MatrixFor(0);
    static const std::unordered_set<std::string> kAutoUniforms = {
        "size", "res", "uResolution", "u_resolution", "resolution", "iResolution",
        "uSize", "u_size", "iChannelResolution", "time", "uTime", "u_time", "iTime",
        "uProgress", "progress", "layer", "fromLayer", "toLayer", "screen",
        "amzIteration", "amzPass", "amzScale", "amzPivot", "amzVelocity",
        "amzAngularVelocity", "amzScaleVelocity", "amzStartTime", "amzEndTime",
        "nmModel", "nmView", "nmProj",
        "duration", "visible", "pixel", "cycles",
        "orient", "paletteSize", "paletteSpread", "swatches", "glyphCount",
        "glyphColumns", "glyphCell", "sourceInset", "beat", "beatTime", "beatIndex"
    };

    i++;
    while (SkipJsonWs(jsonList, i)) {
        if (jsonList[i] == ']') break;
        if (jsonList[i] == ',') { i++; continue; }
        if (jsonList[i] != '{') { SkipJsonValue(jsonList, i); continue; }
        i++;
        std::string id;
        std::string singleSksl;
        std::vector<AuditStage> stages;
        LayerEffect auditEffect;
        std::map<std::string, std::string> paramMap;
        std::vector<std::string> paramOrder;
        std::unordered_set<std::string> colorParams;
        while (SkipJsonWs(jsonList, i)) {
            if (jsonList[i] == '}') { i++; break; }
            if (jsonList[i] == ',') { i++; continue; }
            std::string key;
            if (!ParseJsonString(jsonList, i, &key)) break;
            if (!SkipJsonWs(jsonList, i) || jsonList[i] != ':') break;
            i++;
            if (!SkipJsonWs(jsonList, i)) break;
            if (key == "id" && jsonList[i] == '"') {
                ParseJsonString(jsonList, i, &id);
            } else if (key == "sksl" && jsonList[i] == '"') {
                ParseJsonString(jsonList, i, &singleSksl);
            } else if (key == "params" && jsonList[i] == '[') {
                i++;
                while (SkipJsonWs(jsonList, i)) {
                    if (jsonList[i] == ']') { i++; break; }
                    if (jsonList[i] == ',') { i++; continue; }
                    if (jsonList[i] != '{') { SkipJsonValue(jsonList, i); continue; }
                    i++;
                    std::string pid, pkind, pdef, pshader;
                    double pmin = 0.0, pmax = 1.0, pdefNum = 0.0;
                    bool hasMin = false, hasMax = false, hasDefNum = false;
                    while (SkipJsonWs(jsonList, i)) {
                        if (jsonList[i] == '}') { i++; break; }
                        if (jsonList[i] == ',') { i++; continue; }
                        std::string pk;
                        if (!ParseJsonString(jsonList, i, &pk)) break;
                        if (!SkipJsonWs(jsonList, i) || jsonList[i] != ':') break;
                        i++;
                        if (!SkipJsonWs(jsonList, i)) break;
                        if (pk == "id" && jsonList[i] == '"') ParseJsonString(jsonList, i, &pid);
                        else if ((pk == "kind" || pk == "type") && jsonList[i] == '"') ParseJsonString(jsonList, i, &pkind);
                        else if ((pk == "shader" || pk == "shaderId") && jsonList[i] == '"') ParseJsonString(jsonList, i, &pshader);
                        else if (pk == "default" && jsonList[i] == '"') ParseJsonString(jsonList, i, &pdef);
                        else if (pk == "default") { hasDefNum = ParseJsonNumber(jsonList, i, &pdefNum); }
                        else if (pk == "min") { hasMin = ParseJsonNumber(jsonList, i, &pmin); }
                        else if (pk == "max") { hasMax = ParseJsonNumber(jsonList, i, &pmax); }
                        else SkipJsonValue(jsonList, i);
                    }
                    if (!pid.empty()) {
                        paramOrder.push_back(pid);
                        if (!pshader.empty()) paramMap[pshader] = pid;
                        Property prop;
                        prop.name = pid;
                        prop.type = pkind;
                        if (pkind == "color") {
                            colorParams.insert(pid);
                            prop.anim.value = ParseColorString(pdef);
                        } else if (pkind == "point") {
                            float x = 0.5f, y = 0.5f;
                            if (!pdef.empty()) {
                                char* endPtr = nullptr;
                                float vx = std::strtof(pdef.c_str(), &endPtr);
                                float vy = (endPtr && *endPtr) ? std::strtof(endPtr, nullptr) : vx;
                                if (std::isfinite(vx) && std::isfinite(vy) && (std::abs(vx) > 1e-4f || std::abs(vy) > 1e-4f)) {
                                    x = vx; y = vy;
                                }
                            }
                            prop.anim.value = {x, y};
                        } else if (pkind == "switch") {
                            prop.anim.value = {1.0f};
                        } else if (pkind == "choice") {
                            float v = hasDefNum ? (float)pdefNum : (!pdef.empty() ? std::strtof(pdef.c_str(), nullptr) : 0.0f);
                            prop.anim.value = {std::isfinite(v) ? v : 0.0f};
                        } else {
                            float v = hasDefNum ? (float)pdefNum : (!pdef.empty() ? std::strtof(pdef.c_str(), nullptr) : 0.0f);
                            if (!std::isfinite(v)) v = 0.0f;
                            const std::string lowId = ToLowerAscii(pid);
                            const bool keepZero = lowId.find("mixwithorig") != std::string::npos ||
                                                  lowId.find("bypass") != std::string::npos ||
                                                  lowId.find("invert") != std::string::npos;
                            const bool fullMix = lowId == "mix" || lowId == "opacity" || lowId == "alpha" ||
                                                 lowId == "wet" || lowId == "blend" || lowId == "mastermix" ||
                                                 lowId == "effectopacity";
                            if (keepZero) {
                                v = 0.0f;
                            } else if (fullMix) {
                                v = (hasMin && hasMax && pmin < pmax) ? (float)std::clamp(1.0, pmin, pmax) : 1.0f;
                            } else if (pkind == "angle") {
                                if (std::abs(v) < 1e-4f || std::fmod(std::abs(v), 360.0f) < 1e-3f) {
                                    v = (hasMin && hasMax && pmin < pmax) ? (float)std::clamp(35.0, pmin, pmax) : 35.0f;
                                }
                            } else if (hasMin && hasMax && pmin < pmax) {
                                const double span = pmax - pmin;
                                if (span <= 1000.0) {
                                    v = (float)(pmin + 0.65 * span);
                                    if (std::abs(v) < 1e-4f) v = (float)(pmin + 0.72 * span);
                                } else if (std::abs(v) < 1e-4f) {
                                    v = (float)std::clamp(15.0, pmin, pmax);
                                }
                            } else if (std::abs(v) < 1e-4f) {
                                v = 0.65f;
                            }
                            prop.anim.value = {v};
                        }
                        auditEffect.props.push_back(std::move(prop));
                    }
                }
            } else if (key == "stages" && jsonList[i] == '[') {
                i++;
                while (SkipJsonWs(jsonList, i)) {
                    if (jsonList[i] == ']') { i++; break; }
                    if (jsonList[i] == ',') { i++; continue; }
                    if (jsonList[i] == '"') {
                        std::string st;
                        ParseJsonString(jsonList, i, &st);
                        if (!st.empty()) stages.push_back({std::move(st), "", 1.0f});
                    } else if (jsonList[i] == '{') {
                        i++;
                        AuditStage st;
                        while (SkipJsonWs(jsonList, i)) {
                            if (jsonList[i] == '}') { i++; break; }
                            if (jsonList[i] == ',') { i++; continue; }
                            std::string skey;
                            if (!ParseJsonString(jsonList, i, &skey)) break;
                            if (!SkipJsonWs(jsonList, i) || jsonList[i] != ':') break;
                            i++;
                            if (skey == "sksl" && SkipJsonWs(jsonList, i) && jsonList[i] == '"') {
                                ParseJsonString(jsonList, i, &st.sksl);
                            } else if (skey == "target" && SkipJsonWs(jsonList, i) && jsonList[i] == '"') {
                                ParseJsonString(jsonList, i, &st.target);
                            } else if (skey == "downsample" && SkipJsonWs(jsonList, i)) {
                                double ds = 1.0;
                                if (ParseJsonNumber(jsonList, i, &ds) && std::isfinite(ds) && ds > 0.0) st.downsample = (float)ds;
                            } else {
                                SkipJsonValue(jsonList, i);
                            }
                        }
                        if (!st.sksl.empty()) stages.push_back(std::move(st));
                    } else {
                        SkipJsonValue(jsonList, i);
                    }
                }
            } else {
                SkipJsonValue(jsonList, i);
            }
        }
        if (stages.empty() && !singleSksl.empty()) {
            stages.push_back({std::move(singleSksl), "", 1.0f});
        }
        if (stages.empty()) continue;
        total++;
        const std::string effId = id.empty() ? std::string("unknown") : id;
        auditEffect.id = effId;

        std::vector<sk_sp<SkRuntimeEffect>> compiled;
        compiled.reserve(stages.size());
        std::string compileErr;
        for (size_t sIdx = 0; sIdx < stages.size(); sIdx++) {
            sk_sp<SkRuntimeEffect> eff = CompileCachedShader(effId + "#" + std::to_string(sIdx), stages[sIdx].sksl.c_str(), &compileErr);
            if (!eff) {
                if (compileErr.empty()) compileErr = "compile failed";
                break;
            }
            compiled.push_back(std::move(eff));
        }
        if (!compileErr.empty()) {
            compileFailed++;
            findings.push_back("[COMPILE_FAIL] " + effId + ": " + compileErr);
            continue;
        }

        if (!inputImg) {
            active++;
            continue;
        }

        std::vector<std::string> unboundUniforms;
        std::map<std::string, sk_sp<SkImage>> buffers;
        sk_sp<SkImage> curImg = inputImg;
        sk_sp<SkSurface> lastSurf;
        bool renderOk = true;
        const auto shaderStart = std::chrono::steady_clock::now();
        for (size_t sIdx = 0; sIdx < compiled.size(); sIdx++) {
            if (sIdx > 0 && std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - shaderStart).count() > 50.0) {
                break;
            }
            const sk_sp<SkRuntimeEffect>& effect = compiled[sIdx];
            SkRuntimeShaderBuilder b(effect);
            for (const SkRuntimeEffect::Uniform& u : effect->uniforms()) {
                const std::string name(u.name);
                const int n = (int)(u.sizeInBytes() / 4);
                std::vector<float> v(n, 0.0f);
                bool matchedUserParam = false;
                const std::string paramName = ResolveParamName(auditEffect, nullptr, paramMap, paramOrder, name, &matchedUserParam);
                const bool automatic = !matchedUserParam;
                const std::string lname = ToLowerAscii(name);
                if (automatic && (lname == "size" || lname == "res" || lname == "ures" || lname == "u_res" || lname == "uresolution" || lname == "u_resolution" || lname == "resolution" || lname == "iresolution" || lname == "usize" || lname == "u_size" || lname == "ichannelresolution")) {
                    if (n >= 3) v = {64.0f, 64.0f, 1.0f};
                    else if (n == 2) v = {64.0f, 64.0f};
                    else v = {64.0f};
                } else if (automatic && (lname == "time" || lname == "utime" || lname == "u_time" || lname == "itime")) {
                    v = {0.5f};
                } else if (automatic && (lname == "uprogress" || lname == "u_progress" || lname == "progress")) {
                    v = {0.5f};
                } else if (automatic && (lname == "layer" || lname == "ulayer" || lname == "u_layer")) {
                    v = {64.0f, 64.0f};
                } else if (automatic && (name == "fromLayer" || name == "toLayer" || name == "orient" || u.type == SkRuntimeEffect::Uniform::Type::kFloat3x3)) {
                    v = {1, 0, 0, 0, 1, 0, 0, 0, 1};
                } else if (automatic && (name == "nmModel" || name == "nmView" || name == "nmProj" || u.type == SkRuntimeEffect::Uniform::Type::kFloat4x4)) {
                    v = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
                } else if (automatic && (lname == "screen" || lname == "uscreen" || lname == "u_screen")) {
                    v = {0.0f, 0.0f, 64.0f, 64.0f};
                } else if (automatic && name == "amzIteration") {
                    v = {0.0f};
                } else if (automatic && name == "amzPass") {
                    v = {(float)sIdx};
                } else if (automatic && name == "amzScale") {
                    if (n >= 2) v = {1.0f, 1.0f};
                    else v = {1.0f};
                } else if (automatic && name == "amzPivot") {
                    if (n >= 2) v = {32.0f, 32.0f};
                    else v = {32.0f};
                } else if (automatic && name == "amzStartTime") {
                    v = {0.0f};
                } else if (automatic && name == "amzEndTime") {
                    v = {2.0f};
                } else if (automatic && name == "amzVelocity") {
                    if (n >= 2) v = {12.0f, -8.0f};
                    else v = {12.0f};
                } else if (automatic && (name == "amzAngularVelocity" || name == "amzScaleVelocity")) {
                    std::fill(v.begin(), v.end(), 0.0f);
                } else if (automatic && (lname == "duration" || lname == "uduration" || lname == "u_duration")) {
                    v = {2.0f};
                } else if (automatic && (lname == "visible" || lname == "uvisible" || lname == "u_visible")) {
                    v = {0.0f, 0.0f, 64.0f, 64.0f};
                } else if (automatic && (lname == "pixel" || lname == "upixel" || lname == "u_pixel")) {
                    v = {1.0f};
                } else if (automatic && name == "beat") {
                    v = {0.65f};
                } else if (automatic && name == "beatTime") {
                    v = {0.25f};
                } else if (automatic && name == "beatIndex") {
                    v = {1.0f};
                } else if (automatic && name == "sourceInset") {
                    v = {0.0f};
                } else if (automatic && name == "paletteSize") {
                    v = {4.0f};
                } else if (automatic && name == "paletteSpread") {
                    v = {1.0f};
                } else if (automatic && name == "swatches") {
                    static const float kSwatches[16] = {
                        1.0f, 0.1f, 0.1f, 1.0f,
                        1.0f, 0.85f, 0.1f, 1.0f,
                        0.0f, 0.9f, 1.0f, 1.0f,
                        1.0f, 0.1f, 0.9f, 1.0f
                    };
                    for (int k = 0; k < n; k++) v[k] = kSwatches[k % 16];
                } else if (automatic && name == "glyphCount") {
                    v = {16.0f};
                } else if (automatic && name == "glyphColumns") {
                    v = {4.0f};
                } else if (automatic && name == "glyphCell") {
                    v = {16.0f, 16.0f};
                } else if (automatic && kAutoUniforms.count(name) > 0) {
                    if (n >= 1) v[0] = 1.0f;
                } else if (!automatic) {
                    if ((u.isColor() || colorParams.count(paramName) > 0) && n == 4) {
                        v = {Value(auditEffect, nullptr, paramName, 1, 0.5f, 1.0f),
                             Value(auditEffect, nullptr, paramName, 2, 0.5f, 0.35f),
                             Value(auditEffect, nullptr, paramName, 3, 0.5f, 0.15f),
                             Value(auditEffect, nullptr, paramName, 0, 0.5f, 1.0f)};
                    } else if ((u.isColor() || colorParams.count(paramName) > 0) && n == 3) {
                        v = {Value(auditEffect, nullptr, paramName, 1, 0.5f, 1.0f),
                             Value(auditEffect, nullptr, paramName, 2, 0.5f, 0.35f),
                             Value(auditEffect, nullptr, paramName, 3, 0.5f, 0.15f)};
                    } else {
                        const float dfb = DefaultParamFallback(paramName);
                        const float fb = (dfb > 0.0f) ? dfb : (HasParam(auditEffect, nullptr, paramName) ? 0.0f : 0.5f);
                        for (int k = 0; k < n; k++) v[k] = Value(auditEffect, nullptr, paramName, k, 0.5f, fb);
                    }
                } else {
                    if (std::find(unboundUniforms.begin(), unboundUniforms.end(), name) == unboundUniforms.end()) {
                        unboundUniforms.push_back(name);
                    }
                    const float dfb = DefaultParamFallback(name);
                    const float fb = (dfb > 0.0f) ? dfb : 0.5f;
                    for (int k = 0; k < n; k++) v[k] = (n == 4 && k == 3) ? 1.0f : fb;
                }
                v.resize(n);
                if (u.type >= SkRuntimeEffect::Uniform::Type::kInt) {
                    std::vector<int> ints(v.begin(), v.end());
                    b.uniform(u.name).set(ints.data(), n);
                } else {
                    b.uniform(u.name).set(v.data(), n);
                }
            }
            for (const auto& child : effect->children()) {
                if (child.type != SkRuntimeEffect::ChildType::kShader) continue;
                SkTileMode tile = SkTileMode::kClamp;
                sk_sp<SkImage> src = curImg;
                if (child.name == "image" || child.name == "amzt_inputImg" ||
                    child.name == "inputImage" || child.name == "uTexture") {
                    src = curImg;
                } else if (child.name == "orig" || child.name == "src" ||
                           child.name == "backdrop" || child.name == "amzt_backdrop" ||
                           child.name == "below" || child.name == "amzt_below" ||
                           child.name == "extent") {
                    src = inputImg;
                } else if (child.name == "thresholds") {
                    src = threshImg ? threshImg : inputImg;
                    tile = SkTileMode::kRepeat;
                } else if (child.name == "glyphs") {
                    src = glyphImg ? glyphImg : inputImg;
                } else if (child.name == "palette") {
                    src = paletteImg ? paletteImg : inputImg;
                } else if (auto found = buffers.find(std::string(child.name)); found != buffers.end() && found->second) {
                    src = found->second;
                } else if (child.name.compare(0, 5, "amzt_") == 0) {
                    auto foundRaw = buffers.find(std::string(child.name.substr(5)));
                    src = (foundRaw != buffers.end() && foundRaw->second) ? foundRaw->second : curImg;
                } else {
                    src = curImg;
                }
                if (!src) src = curImg ? curImg : inputImg;
                b.child(child.name) = src->makeShader(tile, tile, SkSamplingOptions(SkFilterMode::kLinear));
            }
            const float ds = stages[sIdx].downsample > 1.0f ? stages[sIdx].downsample : 1.0f;
            const int sw = std::max(1, (int)std::lround(64.0f / ds));
            const int sh = std::max(1, (int)std::lround(64.0f / ds));
            const SkImageInfo stageInfo = (sw == 64 && sh == 64) ? info : info.makeWH(sw, sh);
            sk_sp<SkShader> outShader = b.makeShader();
            sk_sp<SkSurface> stageSurf = SkSurfaces::Raster(stageInfo);
            if (!outShader || !stageSurf) {
                renderOk = false;
                break;
            }
            SkCanvas* sc = stageSurf->getCanvas();
            sc->clear(SK_ColorTRANSPARENT);
            SkPaint p;
            p.setShader(std::move(outShader));
            p.setBlendMode(SkBlendMode::kSrc);
            sc->drawRect(SkRect::MakeWH((float)sw, (float)sh), p);
            sk_sp<SkImage> stageImg = stageSurf->makeImageSnapshot();
            if (!stageImg) {
                renderOk = false;
                break;
            }
            if (!stages[sIdx].target.empty()) {
                buffers[stages[sIdx].target] = stageImg;
                buffers["amzt_" + stages[sIdx].target] = stageImg;
            } else {
                curImg = stageImg;
            }
            if (stages[sIdx].target.empty() || sIdx + 1 == compiled.size()) {
                if (sw == 64 && sh == 64) {
                    lastSurf = std::move(stageSurf);
                } else {
                    sk_sp<SkSurface> fullSurf = SkSurfaces::Raster(info);
                    if (fullSurf) {
                        SkCanvas* fc = fullSurf->getCanvas();
                        fc->clear(SK_ColorTRANSPARENT);
                        fc->drawImageRect(stageImg, SkRect::MakeWH(64.0f, 64.0f), SkSamplingOptions(SkFilterMode::kLinear));
                    }
                    lastSurf = std::move(fullSurf);
                }
            }
        }

        std::string unboundStr;
        if (!unboundUniforms.empty()) {
            unboundStr = " unbound=[";
            for (size_t ui = 0; ui < unboundUniforms.size(); ui++) {
                if (ui > 0) unboundStr += ",";
                unboundStr += unboundUniforms[ui];
            }
            unboundStr += "]";
        }

        if (!renderOk || !lastSurf) {
            blank++;
            findings.push_back("[BLANK_OUTPUT] " + effId + ": makeShader/snapshot failed" + unboundStr);
            continue;
        }

        std::vector<uint8_t> outputPixels(64 * 64 * 4, 0);
        if (!lastSurf->readPixels(info, outputPixels.data(), 64 * 4, 0, 0)) {
            blank++;
            findings.push_back("[BLANK_OUTPUT] " + effId + ": readPixels failed" + unboundStr);
            continue;
        }

        bool allAlphaZero = true;
        bool allRgbZero = true;
        int maxDiff = 0;
        for (size_t p = 0; p < outputPixels.size(); p += 4) {
            const uint8_t r = outputPixels[p];
            const uint8_t g = outputPixels[p + 1];
            const uint8_t b = outputPixels[p + 2];
            const uint8_t a = outputPixels[p + 3];
            if (a != 0) allAlphaZero = false;
            if (r != 0 || g != 0 || b != 0) allRgbZero = false;
            const int dr = std::abs((int)r - (int)inputPixels[p]);
            const int dg = std::abs((int)g - (int)inputPixels[p + 1]);
            const int db = std::abs((int)b - (int)inputPixels[p + 2]);
            const int da = std::abs((int)a - (int)inputPixels[p + 3]);
            maxDiff = std::max(maxDiff, std::max({dr, dg, db, da}));
        }

        if (allAlphaZero || allRgbZero) {
            blank++;
            const char* reason = allAlphaZero ? "all alpha == 0" : "all RGB == 0";
            findings.push_back("[BLANK_OUTPUT] " + effId + ": " + reason + unboundStr);
        } else if (maxDiff < 2) {
            passthrough++;
            findings.push_back("[NO_VISUAL_CHANGE] " + effId + ": max_diff=" + std::to_string(maxDiff) + "/255" + unboundStr);
        } else {
            active++;
        }
    }
    std::string out = "Visual Render Audit: " + std::to_string(total) + " total | " +
                      std::to_string(active) + " active & rendering | " +
                      std::to_string(passthrough) + " no-visual-change (passthrough) | " +
                      std::to_string(blank) + " blank/broken | " +
                      std::to_string(compileFailed) + " compile-failed";
    for (const auto& f : findings) {
        out.push_back('\n');
        out += f;
    }
    const auto runtimeErrors = SnapshotRuntimeErrors();
    if (!runtimeErrors.empty()) {
        out += "\n--- Runtime Shader/Uniform Errors (" + std::to_string(runtimeErrors.size()) + ") ---";
        for (const auto& re : runtimeErrors) {
            out.push_back('\n');
            out += re;
        }
    }
    return out;
}

}
