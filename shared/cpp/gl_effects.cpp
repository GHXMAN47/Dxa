#include "gl_effects.h"

#include <EGL/egl.h>
#include <GLES3/gl31.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <tuple>
#include <vector>

#include "include/core/SkColorSpace.h"
#include "include/gpu/ganesh/GrBackendSurface.h"
#include "include/gpu/ganesh/GrDirectContext.h"
#include "include/gpu/ganesh/SkImageGanesh.h"
#include "include/gpu/ganesh/gl/GrGLBackendSurface.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AMEngine", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AMEngine", __VA_ARGS__)

namespace am::gl_effects {
namespace {

const char* kBrightPassComp = R"(#version 310 es
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;

uniform sampler2D uInput;
layout(rgba16f, binding = 0) writeonly uniform highp image2D uOut;

uniform ivec2 uInSize;
uniform ivec2 uOutSize;
uniform int uReduz;
uniform float uThreshold;
uniform vec3 uThresholdAdd;
uniform float uGlowFromAlpha;

vec3 brightSample(ivec2 p) {
    p = clamp(p, ivec2(0), uInSize - ivec2(1));
    vec4 t = texelFetch(uInput, p, 0);
    vec3 c = mix(max(t.rgb, vec3(0.0)), vec3(t.a), clamp(uGlowFromAlpha, 0.0, 1.0));
    float soma = c.r + c.g + c.b;
    if (soma < 1e-6) return vec3(0.0);
    vec3 addC = floor(uThresholdAdd * 255.0 + 0.5) / 255.0;
    vec3 passa = max(c - (uThreshold + addC), vec3(0.0));
    float fator = (passa.r + passa.g + passa.b) / soma / max(1.0 - uThreshold, 1e-6);
    return c * fator;
}

void main() {
    ivec2 gid = ivec2(gl_GlobalInvocationID.xy);
    if (gid.x >= uOutSize.x || gid.y >= uOutSize.y) return;
    if (uReduz <= 1) {
        imageStore(uOut, gid, vec4(brightSample(gid), 1.0));
    } else {
        ivec2 base = gid * 2;
        vec3 s = brightSample(base)
               + brightSample(base + ivec2(1, 0))
               + brightSample(base + ivec2(0, 1))
               + brightSample(base + ivec2(1, 1));
        imageStore(uOut, gid, vec4(s * 0.25, 1.0));
    }
}
)";

const char* kBoxHComp = R"(#version 310 es
layout(local_size_x = 32, local_size_y = 1, local_size_z = 1) in;

uniform sampler2D uSrc;
layout(rgba16f, binding = 0) writeonly uniform highp image2D uOut;

uniform ivec2 uSize;
uniform ivec3 uRadius;
uniform vec3 uDentro;
uniform vec3 uPonta;
uniform int uEdgeMode;

int mirrorIdx(int i, int n) {
    if (n <= 1) return 0;
    int p = 2 * n;
    int m = i % p;
    if (m < 0) m += p;
    return m < n ? m : p - 1 - m;
}

vec3 fetchX(int x, int y) {
    if (x < 0 || x >= uSize.x) {
        if (uEdgeMode == 0) return vec3(0.0);
        x = (uEdgeMode == 1) ? mirrorIdx(x, uSize.x) : clamp(x, 0, uSize.x - 1);
    }
    return texelFetch(uSrc, ivec2(x, y), 0).rgb;
}

void kahanAdd(inout float sum, inout float comp, float v) {
    float t = sum + v;
    if (abs(sum) >= abs(v)) {
        comp += (sum - t) + v;
    } else {
        comp += (v - t) + sum;
    }
    sum = t;
}

void kahanAdd3(inout vec3 sum, inout vec3 comp, vec3 v) {
    kahanAdd(sum.r, comp.r, v.r);
    kahanAdd(sum.g, comp.g, v.g);
    kahanAdd(sum.b, comp.b, v.b);
}

void main() {
    int y = int(gl_GlobalInvocationID.x);
    if (y >= uSize.y) return;

    int maxR = max(uRadius.r, max(uRadius.g, uRadius.b));
    vec3 sum = vec3(0.0);
    vec3 comp = vec3(0.0);
    for (int k = -maxR; k <= maxR; k++) {
        vec3 s = fetchX(k, y);
        if (abs(k) <= uRadius.r) kahanAdd(sum.r, comp.r, s.r);
        if (abs(k) <= uRadius.g) kahanAdd(sum.g, comp.g, s.g);
        if (abs(k) <= uRadius.b) kahanAdd(sum.b, comp.b, s.b);
    }

    bool sameR = (uRadius.r == uRadius.g) && (uRadius.g == uRadius.b);
    bool hasPonta = (uPonta.r + uPonta.g + uPonta.b) > 0.0;

    int rMax = maxR;
    int COMPRIMENTO = uSize.x;
    int inicioDoMeio = rMax + 1;
    int fimDoMeio = COMPRIMENTO - rMax - 2;

    for (int x = 0; x < COMPRIMENTO; x++) {
        if (sameR && x >= inicioDoMeio && x + 3 <= fimDoMeio) {
            vec3 dir[4]; vec3 sa[4];
            for (int k = 0; k < 4; k++) {
                dir[k] = texelFetch(uSrc, ivec2(x + k + rMax + 1, y), 0).rgb;
                sa[k]  = texelFetch(uSrc, ivec2(x + k - rMax, y), 0).rgb;
            }
            for (int k = 0; k < 4; k++) {
                vec3 res = uDentro * max(sum + comp, vec3(0.0));
                if (hasPonta) {
                    if (sameR) {
                        vec3 edge = sa[k] + dir[k];
                        res += uPonta * edge;
                    } else {
                        if (uPonta.r > 0.0) res.r += uPonta.r * (sa[k].r + dir[k].r);
                        if (uPonta.g > 0.0) res.g += uPonta.g * (sa[k].g + dir[k].g);
                        if (uPonta.b > 0.0) res.b += uPonta.b * (sa[k].b + dir[k].b);
                    }
                }
                imageStore(uOut, ivec2(x + k, y), vec4(res, 1.0));

                if (sameR) {
                    kahanAdd3(sum, comp, dir[k]);
                    kahanAdd3(sum, comp, -sa[k]);
                } else {
                    kahanAdd(sum.r, comp.r, dir[k].r);
                    kahanAdd(sum.r, comp.r, -sa[k].r);
                    kahanAdd(sum.g, comp.g, dir[k].g);
                    kahanAdd(sum.g, comp.g, -sa[k].g);
                    kahanAdd(sum.b, comp.b, dir[k].b);
                    kahanAdd(sum.b, comp.b, -sa[k].b);
                }
            }
            x += 3;
            continue;
        }

        vec3 res = uDentro * max(sum + comp, vec3(0.0));
        if (hasPonta) {
            if (sameR) {
                vec3 edge = fetchX(x - uRadius.r - 1, y) + fetchX(x + uRadius.r + 1, y);
                res += uPonta * edge;
            } else {
                if (uPonta.r > 0.0) res.r += uPonta.r * (fetchX(x - uRadius.r - 1, y).r + fetchX(x + uRadius.r + 1, y).r);
                if (uPonta.g > 0.0) res.g += uPonta.g * (fetchX(x - uRadius.g - 1, y).g + fetchX(x + uRadius.g + 1, y).g);
                if (uPonta.b > 0.0) res.b += uPonta.b * (fetchX(x - uRadius.b - 1, y).b + fetchX(x + uRadius.b + 1, y).b);
            }
        }
        imageStore(uOut, ivec2(x, y), vec4(res, 1.0));

        if (x + 1 < COMPRIMENTO) {
            if (sameR) {
                kahanAdd3(sum, comp, fetchX(x + uRadius.r + 1, y));
                kahanAdd3(sum, comp, -fetchX(x - uRadius.r, y));
            } else {
                kahanAdd(sum.r, comp.r, fetchX(x + uRadius.r + 1, y).r);
                kahanAdd(sum.r, comp.r, -fetchX(x - uRadius.r, y).r);
                kahanAdd(sum.g, comp.g, fetchX(x + uRadius.g + 1, y).g);
                kahanAdd(sum.g, comp.g, -fetchX(x - uRadius.g, y).g);
                kahanAdd(sum.b, comp.b, fetchX(x + uRadius.b + 1, y).b);
                kahanAdd(sum.b, comp.b, -fetchX(x - uRadius.b, y).b);
            }
        }
    }
}
)";

const char* kBoxVComp = R"(#version 310 es
layout(local_size_x = 32, local_size_y = 1, local_size_z = 1) in;

uniform sampler2D uSrc;
layout(rgba16f, binding = 0) writeonly uniform highp image2D uOut;

uniform ivec2 uSize;
uniform ivec3 uRadius;
uniform vec3 uDentro;
uniform vec3 uPonta;
uniform int uEdgeMode;

int mirrorIdx(int i, int n) {
    if (n <= 1) return 0;
    int p = 2 * n;
    int m = i % p;
    if (m < 0) m += p;
    return m < n ? m : p - 1 - m;
}

vec3 fetchY(int x, int y) {
    if (y < 0 || y >= uSize.y) {
        if (uEdgeMode == 0) return vec3(0.0);
        y = (uEdgeMode == 1) ? mirrorIdx(y, uSize.y) : clamp(y, 0, uSize.y - 1);
    }
    return texelFetch(uSrc, ivec2(x, y), 0).rgb;
}

void kahanAdd(inout float sum, inout float comp, float v) {
    float t = sum + v;
    if (abs(sum) >= abs(v)) {
        comp += (sum - t) + v;
    } else {
        comp += (v - t) + sum;
    }
    sum = t;
}

void kahanAdd3(inout vec3 sum, inout vec3 comp, vec3 v) {
    kahanAdd(sum.r, comp.r, v.r);
    kahanAdd(sum.g, comp.g, v.g);
    kahanAdd(sum.b, comp.b, v.b);
}

void main() {
    int x = int(gl_GlobalInvocationID.x);
    if (x >= uSize.x) return;

    int maxR = max(uRadius.r, max(uRadius.g, uRadius.b));
    vec3 sum = vec3(0.0);
    vec3 comp = vec3(0.0);
    for (int k = -maxR; k <= maxR; k++) {
        vec3 s = fetchY(x, k);
        if (abs(k) <= uRadius.r) kahanAdd(sum.r, comp.r, s.r);
        if (abs(k) <= uRadius.g) kahanAdd(sum.g, comp.g, s.g);
        if (abs(k) <= uRadius.b) kahanAdd(sum.b, comp.b, s.b);
    }

    bool sameR = (uRadius.r == uRadius.g) && (uRadius.g == uRadius.b);
    bool hasPonta = (uPonta.r + uPonta.g + uPonta.b) > 0.0;

    int rMax = maxR;
    int COMPRIMENTO = uSize.y;
    int inicioDoMeio = rMax + 1;
    int fimDoMeio = COMPRIMENTO - rMax - 2;

    for (int y = 0; y < COMPRIMENTO; y++) {
        if (sameR && y >= inicioDoMeio && y + 3 <= fimDoMeio) {
            vec3 dir[4]; vec3 sa[4];
            for (int k = 0; k < 4; k++) {
                dir[k] = texelFetch(uSrc, ivec2(x, y + k + rMax + 1), 0).rgb;
                sa[k]  = texelFetch(uSrc, ivec2(x, y + k - rMax), 0).rgb;
            }
            for (int k = 0; k < 4; k++) {
                vec3 res = uDentro * max(sum + comp, vec3(0.0));
                if (hasPonta) {
                    if (sameR) {
                        vec3 edge = sa[k] + dir[k];
                        res += uPonta * edge;
                    } else {
                        if (uPonta.r > 0.0) res.r += uPonta.r * (sa[k].r + dir[k].r);
                        if (uPonta.g > 0.0) res.g += uPonta.g * (sa[k].g + dir[k].g);
                        if (uPonta.b > 0.0) res.b += uPonta.b * (sa[k].b + dir[k].b);
                    }
                }
                imageStore(uOut, ivec2(x, y + k), vec4(res, 1.0));

                if (sameR) {
                    kahanAdd3(sum, comp, dir[k]);
                    kahanAdd3(sum, comp, -sa[k]);
                } else {
                    kahanAdd(sum.r, comp.r, dir[k].r);
                    kahanAdd(sum.r, comp.r, -sa[k].r);
                    kahanAdd(sum.g, comp.g, dir[k].g);
                    kahanAdd(sum.g, comp.g, -sa[k].g);
                    kahanAdd(sum.b, comp.b, dir[k].b);
                    kahanAdd(sum.b, comp.b, -sa[k].b);
                }
            }
            y += 3;
            continue;
        }

        vec3 res = uDentro * max(sum + comp, vec3(0.0));
        if (hasPonta) {
            if (sameR) {
                vec3 edge = fetchY(x, y - uRadius.r - 1) + fetchY(x, y + uRadius.r + 1);
                res += uPonta * edge;
            } else {
                if (uPonta.r > 0.0) res.r += uPonta.r * (fetchY(x, y - uRadius.r - 1).r + fetchY(x, y + uRadius.r + 1).r);
                if (uPonta.g > 0.0) res.g += uPonta.g * (fetchY(x, y - uRadius.g - 1).g + fetchY(x, y + uRadius.g + 1).g);
                if (uPonta.b > 0.0) res.b += uPonta.b * (fetchY(x, y - uRadius.b - 1).b + fetchY(x, y + uRadius.b + 1).b);
            }
        }
        imageStore(uOut, ivec2(x, y), vec4(res, 1.0));

        if (y + 1 < COMPRIMENTO) {
            if (sameR) {
                kahanAdd3(sum, comp, fetchY(x, y + uRadius.r + 1));
                kahanAdd3(sum, comp, -fetchY(x, y - uRadius.r));
            } else {
                kahanAdd(sum.r, comp.r, fetchY(x, y + uRadius.r + 1).r);
                kahanAdd(sum.r, comp.r, -fetchY(x, y - uRadius.r).r);
                kahanAdd(sum.g, comp.g, fetchY(x, y + uRadius.g + 1).g);
                kahanAdd(sum.g, comp.g, -fetchY(x, y - uRadius.g).g);
                kahanAdd(sum.b, comp.b, fetchY(x, y + uRadius.b + 1).b);
                kahanAdd(sum.b, comp.b, -fetchY(x, y - uRadius.b).b);
            }
        }
    }
}
)";

const char* kCombineVert = R"(#version 300 es
in vec2 p;
out vec2 vUv;
void main() {
    vUv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.0, 1.0);
}
)";

const char* kCombineFrag = R"(#version 300 es
precision highp float;

uniform sampler2D uInput;
uniform sampler2D uGlow;

uniform float uBrightness;
uniform vec3 uColor;
uniform float uThreshold;
uniform vec3 uThresholdAdd;
uniform int uShow;
uniform int uCombine;
uniform float uAffectAlpha;
uniform float uGlowFromAlpha;
uniform float uGlowUnderSource;
uniform float uSourceOpacity;

in vec2 vUv;
out vec4 fragColor;

void main() {
    vec4 fonte = texelFetch(uInput, ivec2(gl_FragCoord.xy), 0);
    if (uShow > 0) {
        vec3 c = mix(max(fonte.rgb, vec3(0.0)), vec3(fonte.a), clamp(uGlowFromAlpha, 0.0, 1.0));
        float soma = c.r + c.g + c.b;
        float fator = 0.0;
        if (soma >= 1e-6) {
            vec3 addC = floor(uThresholdAdd * 255.0 + 0.5) / 255.0;
            vec3 passa = max(c - (uThreshold + addC), vec3(0.0));
            fator = (passa.r + passa.g + passa.b) / soma / max(1.0 - uThreshold, 1e-6);
        }
        fragColor = vec4(min(c * fator, vec3(1.0)), 1.0);
        return;
    }

    vec3 luz = min(texture(uGlow, vUv).rgb * uBrightness * uColor, vec3(1.0));
    float aLuz = min(max(luz.r, max(luz.g, luz.b)) * uAffectAlpha, 1.0);
    float q = clamp(uSourceOpacity, 0.0, 1.0);
    float aF = fonte.a * q;
    vec3 s = fonte.rgb * q;
    vec3 cor;
    float alfa = 1.0 - (1.0 - aLuz) * (1.0 - aF);
    if (uCombine == 0) {
        cor = luz * s;
        alfa = aLuz * aF;
    } else if (uCombine == 1) {
        cor = luz + s;
        alfa = min(aLuz + aF, 1.0);
    } else if (uCombine == 2) {
        cor = 1.0 - (1.0 - luz) * (1.0 - s);
    } else if (uCombine == 3) {
        cor = abs(luz - s);
    } else {
        cor = mix(2.0 * luz * s, 1.0 - 2.0 * (1.0 - luz) * (1.0 - s), step(vec3(0.5), s));
    }
    float sob = clamp(uGlowUnderSource, 0.0, 1.0);
    cor = mix(cor, s + luz * (1.0 - aF), sob);
    alfa = mix(alfa, aF + aLuz * (1.0 - aF), sob);
    fragColor = vec4(clamp(cor, 0.0, 1.0), clamp(alfa, 0.0, 1.0));
}
)";

const char* kSharpenCompBody = R"(
layout(local_size_x = 128, local_size_y = 1, local_size_z = 1) in;

uniform sampler2D uOrig;
uniform sampler2D uPrev;
layout(rgba16f, binding = 0) writeonly uniform highp image2D uOut;

uniform ivec2 uSize;
uniform int uMargin;
uniform float uN;
uniform float uFr;
uniform float uK;
uniform int uUseOrigPrev;
uniform int uLinha0;

shared vec3 sSrc[288];
shared vec3 sPrev[288];

vec3 work(vec3 rgb) {
#if JOINED
    return rgb;
#else
    float l = dot(rgb, vec3(5.0, 8.0, 3.0) / 16.0);
    return vec3(l, rgb.r - l, rgb.b - l);
#endif
}

vec2 distOf(vec3 a, vec3 b) {
#if JOINED
    vec3 d = abs(a - b);
    return vec2(1.0 + uK * (d.r + d.g + d.b));
#else
    float la = dot(a, vec3(5.0, 8.0, 3.0) / 16.0);
    float lb = dot(b, vec3(5.0, 8.0, 3.0) / 16.0);
    vec3 d = abs((a - la) - (b - lb));
    return vec2(1.0 + uK * 3.0 * abs(la - lb), 1.0 + uK * (d.r + d.g + d.b));
#endif
}

void main() {
#if HORIZONTAL
    int fixedCoord = int(gl_WorkGroupID.y) + uLinha0;
    if (fixedCoord >= uSize.y) return;
    int maxPos = uSize.x;
#else
    int fixedCoord = int(gl_WorkGroupID.y) + uLinha0;
    if (fixedCoord >= uSize.x) return;
    int maxPos = uSize.y;
#endif
    int tile0 = int(gl_WorkGroupID.x) * 128;
    int tid = int(gl_LocalInvocationID.x);
    int loadCount = 128 + 2 * uMargin;

    for (int idx = tid; idx < loadCount; idx += 128) {
        int pos = clamp(tile0 - uMargin + idx, 0, maxPos - 1);
#if HORIZONTAL
        ivec2 tc = ivec2(pos, fixedCoord);
#else
        ivec2 tc = ivec2(fixedCoord, pos);
#endif
        vec4 raw = texelFetch(uOrig, tc, 0);
        vec3 rgb = raw.a > 1e-5 ? raw.rgb / raw.a : vec3(0.0);
        sSrc[idx] = rgb;
        if (uUseOrigPrev != 0) {
            sPrev[idx] = work(rgb);
        } else {
            sPrev[idx] = texelFetch(uPrev, tc, 0).rgb;
        }
    }
    barrier();

    int gPos = tile0 + tid;
    if (gPos >= maxPos) return;

    int cIdx = uMargin + tid;
    vec3 rgbC = sSrc[cIdx];
    vec3 vC = sPrev[cIdx];

    vec3 soma = vC;
    vec2 cont = vec2(1.0);
    vec3 pE = vC;
    vec3 pD = vC;
    vec2 dE = vec2(0.0);
    vec2 dD = vec2(0.0);

    for (int lado = 0; lado < 2; lado++) {
        vec3 antes = rgbC;
        vec2 d = vec2(0.0);
        bool vx = true;
        bool vy = true;
        int dir = (lado == 0) ? -1 : 1;
        for (int i = 1; i <= uMargin; i++) {
            int nPos = gPos + dir * i;
            if (nPos < 0 || nPos >= maxPos) break;
            int nIdx = cIdx + dir * i;
            vec3 rgbQ = sSrc[nIdx];
            d += distOf(rgbQ, antes);
            vx = vx && d.x <= uN;
            vy = vy && d.y <= uN;
            if (!vx && !vy) break;
            vec3 v = sPrev[nIdx];
            if (vx) {
                soma.x += v.x;
                cont.x += 1.0;
                if (lado == 0) { pE.x = v.x; dE.x = d.x; } else { pD.x = v.x; dD.x = d.x; }
            }
            if (vy) {
                soma.yz += v.yz;
                cont.y += 1.0;
                if (lado == 0) { pE.yz = v.yz; dE.y = d.y; } else { pD.yz = v.yz; dD.y = d.y; }
            }
            antes = rgbQ;
        }
    }

    vec3 fora = vec3(soma.x / cont.x, soma.yz / cont.y);
    vec3 dentro = vC;
    if (uN > 2.0) {
        vec3 s2 = soma;
        vec2 c2 = cont;
        if (dE.x > uN - 1.0) { s2.x -= pE.x; c2.x -= 1.0; }
        if (dD.x > uN - 1.0) { s2.x -= pD.x; c2.x -= 1.0; }
        if (dE.y > uN - 1.0) { s2.yz -= pE.yz; c2.y -= 1.0; }
        if (dD.y > uN - 1.0) { s2.yz -= pD.yz; c2.y -= 1.0; }
        if (c2.x > 0.0) dentro.x = s2.x / c2.x;
        if (c2.y > 0.0) dentro.yz = s2.yz / c2.y;
    }
    vec3 val = dentro + (fora - dentro) * uFr;
#if HORIZONTAL
    imageStore(uOut, ivec2(gPos, fixedCoord), vec4(val, 1.0));
#else
    imageStore(uOut, ivec2(fixedCoord, gPos), vec4(val, 1.0));
#endif
}
)";

const char* kSharpenCombineFrag = R"(#version 300 es
precision highp float;

uniform sampler2D uInput;
uniform sampler2D uF0;
uniform sampler2D uF1;
uniform sampler2D uF2;
uniform sampler2D uF3;

uniform ivec4 uActiveLevels;
uniform float uSharpenAmp;
uniform vec4 uScaleLevels;
uniform float uSharpenLuma;
uniform float uSharpenChroma;
uniform vec3 uSharpenRgb;
uniform int uJunto;

in vec2 vUv;
out vec4 fragColor;

vec3 work(vec3 rgb, bool junto) {
    if (junto) return rgb;
    float l = dot(rgb, vec3(5.0, 8.0, 3.0) / 16.0);
    return vec3(l, rgb.r - l, rgb.b - l);
}

vec3 corInteira(vec3 t) {
    return vec3(t.y, -(5.0 * t.y + 3.0 * t.z) / 8.0, t.z);
}

float myTanh(float x) {
    float e = exp(2.0 * clamp(x, -10.0, 10.0));
    return (e - 1.0) / (e + 1.0);
}

vec3 myTanh3(vec3 v) {
    return vec3(myTanh(v.x), myTanh(v.y), myTanh(v.z));
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 src = texelFetch(uInput, p, 0);
    vec3 rgb = src.a > 1e-5 ? src.rgb / src.a : vec3(0.0);
    bool junto = (uJunto != 0);
    vec3 sC = work(rgb, junto);

    vec3 F0 = (uActiveLevels.x != 0) ? texelFetch(uF0, p, 0).rgb : sC;
    vec3 F1 = (uActiveLevels.y != 0) ? texelFetch(uF1, p, 0).rgb : sC;
    vec3 F2 = (uActiveLevels.z != 0) ? texelFetch(uF2, p, 0).rgb : sC;
    vec3 F3 = (uActiveLevels.w != 0) ? texelFetch(uF3, p, 0).rgb : sC;

    vec3 d0 = sC - F0;
    vec3 d1 = F0 - F1;
    vec3 d2 = F1 - F2;
    vec3 d3 = F2 - F3;

    vec3 saida;
    if (junto) {
        saida = F3;
        saida += myTanh3(((uScaleLevels.x - 1.0) * uSharpenAmp * uSharpenRgb + 1.0) * 2.125 * d0 * 0.5);
        saida += myTanh3(((uScaleLevels.y - 1.0) * uSharpenAmp * uSharpenRgb + 1.0) * 2.125 * d1 * 0.5);
        saida += myTanh3(((uScaleLevels.z - 1.0) * uSharpenAmp * uSharpenRgb + 1.0) * 2.125 * d2 * 0.5);
        saida += myTanh3(((uScaleLevels.w - 1.0) * uSharpenAmp * uSharpenRgb + 1.0) * 2.125 * d3 * 0.5);
    } else {
        float brilho = F3.x;
        vec3 cor = corInteira(F3);
        float g0 = (uScaleLevels.x - 1.0) * uSharpenAmp;
        float g1 = (uScaleLevels.y - 1.0) * uSharpenAmp;
        float g2 = (uScaleLevels.z - 1.0) * uSharpenAmp;
        float g3 = (uScaleLevels.w - 1.0) * uSharpenAmp;
        brilho += myTanh((g0 * uSharpenLuma + 1.0) * 2.125 * d0.x * 0.5);
        brilho += myTanh((g1 * uSharpenLuma + 1.0) * 2.125 * d1.x * 0.5);
        brilho += myTanh((g2 * uSharpenLuma + 1.0) * 2.125 * d2.x * 0.5);
        brilho += myTanh((g3 * uSharpenLuma + 1.0) * 2.125 * d3.x * 0.5);
        cor += myTanh3((g0 * uSharpenChroma + 1.0) * 2.125 * corInteira(d0) * 0.5);
        cor += myTanh3((g1 * uSharpenChroma + 1.0) * 2.125 * corInteira(d1) * 0.5);
        cor += myTanh3((g2 * uSharpenChroma + 1.0) * 2.125 * corInteira(d2) * 0.5);
        cor += myTanh3((g3 * uSharpenChroma + 1.0) * 2.125 * corInteira(d3) * 0.5);
        saida = brilho + cor;
    }
    fragColor = vec4(clamp(saida, 0.0, 1.0) * src.a, src.a);
}
)";

GLuint CompileShaderParts(GLenum kind, const char* preamble, const char* body) {
    GLuint shader = glCreateShader(kind);
    if (!shader) return 0;
    const char* sources[2] = {preamble, body};
    glShaderSource(shader, preamble ? 2 : 1, preamble ? sources : &body, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        LOGE("gl_effects shader compile error: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint CompileShader(GLenum kind, const char* source) {
    return CompileShaderParts(kind, nullptr, source);
}

GLuint LinkComputeProgram(const char* compSrc, const char* preamble = nullptr) {
    GLuint cs = CompileShaderParts(GL_COMPUTE_SHADER, preamble, compSrc);
    if (!cs) return 0;
    GLuint prog = glCreateProgram();
    glAttachShader(prog, cs);
    glLinkProgram(prog);
    glDeleteShader(cs);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
        LOGE("gl_effects compute link error: %s", log);
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

GLuint LinkGraphicsProgram(const char* vertSrc, const char* fragSrc) {
    GLuint vs = CompileShader(GL_VERTEX_SHADER, vertSrc);
    GLuint fs = CompileShader(GL_FRAGMENT_SHADER, fragSrc);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glBindAttribLocation(prog, 0, "p");
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
        LOGE("gl_effects graphics link error: %s", log);
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

struct TexKey {
    int width = 0;
    int height = 0;
    GLenum format = GL_RGBA8;
    bool operator<(const TexKey& o) const {
        return std::tie(width, height, format) < std::tie(o.width, o.height, o.format);
    }
};

struct BoxUniforms {
    GLint src = -1;
    GLint size = -1;
    GLint radius = -1;
    GLint dentro = -1;
    GLint ponta = -1;
    GLint edgeMode = -1;
};

struct SharpenUniforms {
    GLint orig = -1;
    GLint prev = -1;
    GLint size = -1;
    GLint margin = -1;
    GLint n = -1;
    GLint fr = -1;
    GLint k = -1;
    GLint useOrigPrev = -1;
    GLint linha0 = -1;
};

struct GlEffectPool {
    std::mutex mutex;
    EGLContext context = EGL_NO_CONTEXT;
    bool dirty = false;
    bool capChecked = false;
    bool supported = false;
    bool programsCompiled = false;
    bool programsFailed = false;

    GLuint progBright = 0;
    GLint uBrightInput = -1;
    GLint uBrightInSize = -1;
    GLint uBrightOutSize = -1;
    GLint uBrightReduz = -1;
    GLint uBrightThreshold = -1;
    GLint uBrightThresholdAdd = -1;
    GLint uBrightGlowFromAlpha = -1;

    GLuint progBoxH = 0;
    BoxUniforms uBoxH;

    GLuint progBoxV = 0;
    BoxUniforms uBoxV;

    GLuint progCombine = 0;
    GLint uCombInput = -1;
    GLint uCombGlow = -1;
    GLint uCombBrightness = -1;
    GLint uCombColor = -1;
    GLint uCombThreshold = -1;
    GLint uCombThresholdAdd = -1;
    GLint uCombShow = -1;
    GLint uCombCombine = -1;
    GLint uCombAffectAlpha = -1;
    GLint uCombGlowFromAlpha = -1;
    GLint uCombGlowUnderSource = -1;
    GLint uCombSourceOpacity = -1;

    bool sharpenCompiled = false;
    bool sharpenFailed = false;
    GLuint progSharpen[4] = {}; // 0: H+J, 1: V+J, 2: H+S, 3: V+S
    SharpenUniforms uSharpen[4];
    GLuint progSharpenCombine = 0;
    GLint uScInput = -1;
    GLint uScF0 = -1;
    GLint uScF1 = -1;
    GLint uScF2 = -1;
    GLint uScF3 = -1;
    GLint uScActiveLevels = -1;
    GLint uScSharpenAmp = -1;
    GLint uScScaleLevels = -1;
    GLint uScSharpenLuma = -1;
    GLint uScSharpenChroma = -1;
    GLint uScSharpenRgb = -1;
    GLint uScJunto = -1;

    GLuint fbo = 0;
    std::map<TexKey, std::vector<GLuint>> freeTextures;
    std::vector<GLuint> pendingDeletes;
    size_t totalPooled = 0;

    void destroyGlObjectsLocked(bool deleteGl) {
        if (deleteGl) {
            if (progBright) glDeleteProgram(progBright);
            if (progBoxH) glDeleteProgram(progBoxH);
            if (progBoxV) glDeleteProgram(progBoxV);
            if (progCombine) glDeleteProgram(progCombine);
            for (GLuint& p : progSharpen) {
                if (p) glDeleteProgram(p);
            }
            if (progSharpenCombine) glDeleteProgram(progSharpenCombine);
            if (fbo) glDeleteFramebuffers(1, &fbo);
            for (auto& [key, list] : freeTextures) {
                if (!list.empty()) glDeleteTextures((GLsizei)list.size(), list.data());
            }
            if (!pendingDeletes.empty()) {
                glDeleteTextures((GLsizei)pendingDeletes.size(), pendingDeletes.data());
            }
        }
        progBright = progBoxH = progBoxV = progCombine = 0;
        for (GLuint& p : progSharpen) p = 0;
        progSharpenCombine = 0;
        fbo = 0;
        freeTextures.clear();
        pendingDeletes.clear();
        totalPooled = 0;
        capChecked = false;
        supported = false;
        programsCompiled = false;
        programsFailed = false;
        sharpenCompiled = false;
        sharpenFailed = false;
        dirty = false;
    }

    void ensureContextLocked(EGLContext cur) {
        if (dirty || (context != EGL_NO_CONTEXT && context != cur)) {
            destroyGlObjectsLocked(context == cur && cur != EGL_NO_CONTEXT);
        }
        context = cur;
        if (!pendingDeletes.empty() && cur != EGL_NO_CONTEXT) {
            glDeleteTextures((GLsizei)pendingDeletes.size(), pendingDeletes.data());
            pendingDeletes.clear();
        }
    }

    bool checkSupportLocked() {
        if (capChecked) return supported;
        capChecked = true;
        GLint major = 0, minor = 0;
        glGetIntegerv(GL_MAJOR_VERSION, &major);
        glGetIntegerv(GL_MINOR_VERSION, &minor);
        if (major < 3 || (major == 3 && minor < 1)) {
            LOGI("gl_effects: GLES %d.%d < 3.1, using SkSL fallback", major, minor);
            supported = false;
            return false;
        }
        if (!compileProgramsLocked()) {
            LOGI("gl_effects: compute shader compilation unsupported, using SkSL fallback");
            supported = false;
            return false;
        }
        supported = true;
        LOGI("gl_effects: GLES %d.%d compute active", major, minor);
        return true;
    }

    bool compileProgramsLocked() {
        if (programsCompiled) return true;
        if (programsFailed) return false;

        progBright = LinkComputeProgram(kBrightPassComp);
        progBoxH = LinkComputeProgram(kBoxHComp);
        progBoxV = LinkComputeProgram(kBoxVComp);
        progCombine = LinkGraphicsProgram(kCombineVert, kCombineFrag);
        if (!progBright || !progBoxH || !progBoxV || !progCombine) {
            destroyGlObjectsLocked(true);
            programsFailed = true;
            return false;
        }

        uBrightInput = glGetUniformLocation(progBright, "uInput");
        uBrightInSize = glGetUniformLocation(progBright, "uInSize");
        uBrightOutSize = glGetUniformLocation(progBright, "uOutSize");
        uBrightReduz = glGetUniformLocation(progBright, "uReduz");
        uBrightThreshold = glGetUniformLocation(progBright, "uThreshold");
        uBrightThresholdAdd = glGetUniformLocation(progBright, "uThresholdAdd");
        uBrightGlowFromAlpha = glGetUniformLocation(progBright, "uGlowFromAlpha");

        auto cacheBox = [](GLuint p, BoxUniforms& u) {
            u.src = glGetUniformLocation(p, "uSrc");
            u.size = glGetUniformLocation(p, "uSize");
            u.radius = glGetUniformLocation(p, "uRadius");
            u.dentro = glGetUniformLocation(p, "uDentro");
            u.ponta = glGetUniformLocation(p, "uPonta");
            u.edgeMode = glGetUniformLocation(p, "uEdgeMode");
        };
        cacheBox(progBoxH, uBoxH);
        cacheBox(progBoxV, uBoxV);

        uCombInput = glGetUniformLocation(progCombine, "uInput");
        uCombGlow = glGetUniformLocation(progCombine, "uGlow");
        uCombBrightness = glGetUniformLocation(progCombine, "uBrightness");
        uCombColor = glGetUniformLocation(progCombine, "uColor");
        uCombThreshold = glGetUniformLocation(progCombine, "uThreshold");
        uCombThresholdAdd = glGetUniformLocation(progCombine, "uThresholdAdd");
        uCombShow = glGetUniformLocation(progCombine, "uShow");
        uCombCombine = glGetUniformLocation(progCombine, "uCombine");
        uCombAffectAlpha = glGetUniformLocation(progCombine, "uAffectAlpha");
        uCombGlowFromAlpha = glGetUniformLocation(progCombine, "uGlowFromAlpha");
        uCombGlowUnderSource = glGetUniformLocation(progCombine, "uGlowUnderSource");
        uCombSourceOpacity = glGetUniformLocation(progCombine, "uSourceOpacity");

        glGenFramebuffers(1, &fbo);
        programsCompiled = true;
        return true;
    }

    bool compileSharpenProgramsLocked() {
        if (sharpenCompiled) return true;
        if (sharpenFailed) return false;

        static const char* kPreambles[4] = {
            "#version 310 es\n#define HORIZONTAL 1\n#define JOINED 1\n",
            "#version 310 es\n#define HORIZONTAL 0\n#define JOINED 1\n",
            "#version 310 es\n#define HORIZONTAL 1\n#define JOINED 0\n",
            "#version 310 es\n#define HORIZONTAL 0\n#define JOINED 0\n",
        };
        for (int i = 0; i < 4; i++) {
            progSharpen[i] = LinkComputeProgram(kSharpenCompBody, kPreambles[i]);
            if (!progSharpen[i]) {
                for (int j = 0; j < 4; j++) {
                    if (progSharpen[j]) glDeleteProgram(progSharpen[j]);
                    progSharpen[j] = 0;
                }
                sharpenFailed = true;
                return false;
            }
            SharpenUniforms& u = uSharpen[i];
            u.orig = glGetUniformLocation(progSharpen[i], "uOrig");
            u.prev = glGetUniformLocation(progSharpen[i], "uPrev");
            u.size = glGetUniformLocation(progSharpen[i], "uSize");
            u.margin = glGetUniformLocation(progSharpen[i], "uMargin");
            u.n = glGetUniformLocation(progSharpen[i], "uN");
            u.fr = glGetUniformLocation(progSharpen[i], "uFr");
            u.k = glGetUniformLocation(progSharpen[i], "uK");
            u.useOrigPrev = glGetUniformLocation(progSharpen[i], "uUseOrigPrev");
            u.linha0 = glGetUniformLocation(progSharpen[i], "uLinha0");
        }
        progSharpenCombine = LinkGraphicsProgram(kCombineVert, kSharpenCombineFrag);
        if (!progSharpenCombine) {
            for (int j = 0; j < 4; j++) {
                if (progSharpen[j]) glDeleteProgram(progSharpen[j]);
                progSharpen[j] = 0;
            }
            sharpenFailed = true;
            return false;
        }
        uScInput = glGetUniformLocation(progSharpenCombine, "uInput");
        uScF0 = glGetUniformLocation(progSharpenCombine, "uF0");
        uScF1 = glGetUniformLocation(progSharpenCombine, "uF1");
        uScF2 = glGetUniformLocation(progSharpenCombine, "uF2");
        uScF3 = glGetUniformLocation(progSharpenCombine, "uF3");
        uScActiveLevels = glGetUniformLocation(progSharpenCombine, "uActiveLevels");
        uScSharpenAmp = glGetUniformLocation(progSharpenCombine, "uSharpenAmp");
        uScScaleLevels = glGetUniformLocation(progSharpenCombine, "uScaleLevels");
        uScSharpenLuma = glGetUniformLocation(progSharpenCombine, "uSharpenLuma");
        uScSharpenChroma = glGetUniformLocation(progSharpenCombine, "uSharpenChroma");
        uScSharpenRgb = glGetUniformLocation(progSharpenCombine, "uSharpenRgb");
        uScJunto = glGetUniformLocation(progSharpenCombine, "uJunto");

        sharpenCompiled = true;
        return true;
    }

    GLuint acquireTextureLocked(int width, int height, GLenum format, bool* created = nullptr) {
        const TexKey key{width, height, format};
        auto& list = freeTextures[key];
        if (!list.empty()) {
            GLuint tex = list.back();
            list.pop_back();
            totalPooled--;
            if (created) *created = false;
            return tex;
        }
        GLuint tex = 0;
        glGenTextures(1, &tex);
        if (!tex) return 0;
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexStorage2D(GL_TEXTURE_2D, 1, format, width, height);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_2D, 0);
        if (created) *created = true;
        return tex;
    }

    void releaseTextureLocked(int width, int height, GLenum format, GLuint tex) {
        if (!tex) return;
        constexpr size_t kMaxPooledTextures = 24;
        if (totalPooled >= kMaxPooledTextures) {
            glDeleteTextures(1, &tex);
            return;
        }
        freeTextures[{width, height, format}].push_back(tex);
        totalPooled++;
    }
};

std::shared_ptr<GlEffectPool>& Pool() {
    static auto* pool = new std::shared_ptr<GlEffectPool>(new GlEffectPool());
    return *pool;
}

struct ReleaseToken {
    std::shared_ptr<GlEffectPool> pool;
    EGLContext context = EGL_NO_CONTEXT;
    int width = 0;
    int height = 0;
    GLuint tex = 0;
};

void ReleaseOutputTexture(SkImages::ReleaseContext ctx) {
    auto* tok = static_cast<ReleaseToken*>(ctx);
    if (!tok) return;
    if (tok->pool && tok->tex) {
        std::lock_guard<std::mutex> lock(tok->pool->mutex);
        EGLContext cur = eglGetCurrentContext();
        if (!tok->pool->dirty && cur != EGL_NO_CONTEXT && cur == tok->context && tok->pool->context == cur) {
            tok->pool->releaseTextureLocked(tok->width, tok->height, GL_RGBA8, tok->tex);
        } else if (cur != EGL_NO_CONTEXT && cur == tok->context) {
            glDeleteTextures(1, &tok->tex);
        } else if (tok->pool->context == tok->context) {
            tok->pool->pendingDeletes.push_back(tok->tex);
        }
    }
    delete tok;
}

} // namespace

bool isSupported(GrDirectContext* grContext) {
    if (!grContext || grContext->backend() != GrBackendApi::kOpenGL) return false;
    EGLContext cur = eglGetCurrentContext();
    if (cur == EGL_NO_CONTEXT) return false;
    auto& pool = Pool();
    std::lock_guard<std::mutex> lock(pool->mutex);
    pool->ensureContextLocked(cur);
    return pool->checkSupportLocked();
}

void reset() {
    auto& pool = Pool();
    std::lock_guard<std::mutex> lock(pool->mutex);
    EGLContext cur = eglGetCurrentContext();
    if (cur != EGL_NO_CONTEXT && cur == pool->context) {
        pool->destroyGlObjectsLocked(true);
    } else {
        pool->dirty = true;
    }
}

sk_sp<SkImage> runSGlow(GrDirectContext* grContext, const sk_sp<SkImage>& src, const SGlowParams& params) {
    static std::atomic<int> sGlowProfileFrameCount{0};
    static constexpr bool kGlowProfilingEnabled = true;
    const int glowFrame = sGlowProfileFrameCount.fetch_add(1, std::memory_order_relaxed);
    const bool logThisFrame = kGlowProfilingEnabled && (glowFrame < 3 || (glowFrame % 30 == 0));

    auto logFallback = [&](const char* reason) {
        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "sglow path=sksl_fallback reason=%s", reason);
    };

    if (!grContext || !src || grContext->backend() != GrBackendApi::kOpenGL) {
        logFallback("not_gl_backend");
        return nullptr;
    }
    EGLContext cur = eglGetCurrentContext();
    if (cur == EGL_NO_CONTEXT) {
        logFallback("no_egl_context");
        return nullptr;
    }

    const int w = src->width();
    const int h = src->height();
    if (w <= 0 || h <= 0) {
        logFallback("invalid_size");
        return nullptr;
    }

    GrBackendTexture srcBackend;
    GrSurfaceOrigin origin = kBottomLeft_GrSurfaceOrigin;
    if (!SkImages::GetBackendTextureFromImage(src.get(), &srcBackend, false, &origin) || !srcBackend.isValid()) {
        logFallback("get_backend_texture_failed");
        return nullptr;
    }
    GrGLTextureInfo srcInfo;
    if (!GrBackendTextures::GetGLTextureInfo(srcBackend, &srcInfo) || srcInfo.fID == 0 || srcInfo.fTarget != GL_TEXTURE_2D) {
        logFallback("get_gl_texture_info_failed");
        return nullptr;
    }

    auto& pool = Pool();
    GLuint texA = 0, texB = 0, texOut = 0;
    GLuint progBright = 0, progBoxH = 0, progBoxV = 0, progCombine = 0, fbo = 0;
    GLint uBrightInput = -1, uBrightInSize = -1, uBrightOutSize = -1, uBrightReduz = -1;
    GLint uBrightThreshold = -1, uBrightThresholdAdd = -1, uBrightGlowFromAlpha = -1;
    BoxUniforms uBoxH, uBoxV;
    GLint uCombInput = -1, uCombGlow = -1, uCombBrightness = -1, uCombColor = -1;
    GLint uCombThreshold = -1, uCombThresholdAdd = -1, uCombShow = -1, uCombCombine = -1;
    GLint uCombAffectAlpha = -1, uCombGlowFromAlpha = -1, uCombGlowUnderSource = -1, uCombSourceOpacity = -1;

    const int redu = [&]() {
        int r = 1;
        if (params.draft) {
            const int proposed = r * 2;
            const int gwProposed = std::max(1, (w + proposed - 1) / proposed);
            const int ghProposed = std::max(1, (h + proposed - 1) / proposed);
            if (std::min(gwProposed, ghProposed) >= 64) {
                r = proposed;
            }
        }
        return r;
    }();
    const int gw = std::max(1, (w + redu - 1) / redu);
    const int gh = std::max(1, (h + redu - 1) / redu);

    {
        std::lock_guard<std::mutex> lock(pool->mutex);
        pool->ensureContextLocked(cur);
        if (!pool->checkSupportLocked()) {
            logFallback("unsupported_gl_version_or_missing_extension");
            return nullptr;
        }

        texA = pool->acquireTextureLocked(gw, gh, GL_RGBA16F);
        texB = pool->acquireTextureLocked(gw, gh, GL_RGBA16F);
        texOut = pool->acquireTextureLocked(w, h, GL_RGBA8);
        if (!texA || !texB || !texOut) {
            pool->releaseTextureLocked(gw, gh, GL_RGBA16F, texA);
            pool->releaseTextureLocked(gw, gh, GL_RGBA16F, texB);
            pool->releaseTextureLocked(w, h, GL_RGBA8, texOut);
            logFallback("texture_allocation_failed");
            return nullptr;
        }

        progBright = pool->progBright;
        uBrightInput = pool->uBrightInput;
        uBrightInSize = pool->uBrightInSize;
        uBrightOutSize = pool->uBrightOutSize;
        uBrightReduz = pool->uBrightReduz;
        uBrightThreshold = pool->uBrightThreshold;
        uBrightThresholdAdd = pool->uBrightThresholdAdd;
        uBrightGlowFromAlpha = pool->uBrightGlowFromAlpha;

        progBoxH = pool->progBoxH;
        uBoxH = pool->uBoxH;
        progBoxV = pool->progBoxV;
        uBoxV = pool->uBoxV;

        progCombine = pool->progCombine;
        uCombInput = pool->uCombInput;
        uCombGlow = pool->uCombGlow;
        uCombBrightness = pool->uCombBrightness;
        uCombColor = pool->uCombColor;
        uCombThreshold = pool->uCombThreshold;
        uCombThresholdAdd = pool->uCombThresholdAdd;
        uCombShow = pool->uCombShow;
        uCombCombine = pool->uCombCombine;
        uCombAffectAlpha = pool->uCombAffectAlpha;
        uCombGlowFromAlpha = pool->uCombGlowFromAlpha;
        uCombGlowUnderSource = pool->uCombGlowUnderSource;
        uCombSourceOpacity = pool->uCombSourceOpacity;
        fbo = pool->fbo;
    }

    grContext->flushAndSubmit(GrSyncCpu::kNo);

    GLuint glowTex = texA;
    if (params.show == 0) {
        // Pass 0: Bright-pass threshold (+ optional 2x2 box downsample in draft mode)
        glUseProgram(progBright);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcInfo.fID);
        glUniform1i(uBrightInput, 0);
        glUniform2i(uBrightInSize, w, h);
        glUniform2i(uBrightOutSize, gw, gh);
        glUniform1i(uBrightReduz, redu);
        glUniform1f(uBrightThreshold, params.threshold);
        glUniform3f(uBrightThresholdAdd, params.thresholdAddR, params.thresholdAddG, params.thresholdAddB);
        glUniform1f(uBrightGlowFromAlpha, params.glowFromAlpha);
        glBindImageTexture(0, texA, 0, GL_FALSE, 0, GL_WRITE_ONLY, GL_RGBA16F);
        glDispatchCompute((GLuint)((gw + 15) / 16), (GLuint)((gh + 15) / 16), 1);
        glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);

        const float sc = (params.pixelScale > 0.0f ? params.pixelScale : 1.0f) / (float)redu;
        const float maxW = 720.0f / (float)redu;
        auto computePass = [&](int passIdx, int axisDir, int outR[3], float outDentro[3], float outPonta[3]) {
            const float axisScale = axisDir == 0 ? params.widthX : params.widthY;
            const float chScale[3] = {params.widthRed, params.widthGreen, params.widthBlue};
            for (int c = 0; c < 3; c++) {
                const float rawW = std::clamp(params.glowWidth * sc * chScale[c] * axisScale, 0.0f, maxW);
                const float a = params.subpixel ? std::floor(rawW) : std::floor(rawW + 0.5f);
                float f = params.subpixel ? (rawW - a) : 0.0f;
                const float add = (passIdx == 0) ? 2.0f : (passIdx == 1) ? 1.0f : 0.0f;
                const float r = std::floor((a + add) / 3.0f + 1e-4f);
                const float mod3 = a - 3.0f * std::floor(a / 3.0f + 1e-4f);
                if (std::fabs(mod3 - (float)passIdx) >= 0.5f) f = 0.0f;
                outR[c] = (int)r;
                outDentro[c] = (1.0f - f) / (2.0f * r + 1.0f) + f / (2.0f * r + 3.0f);
                outPonta[c] = f / (2.0f * r + 3.0f);
            }
        };

        auto runBoxPass = [&](GLuint prog, const BoxUniforms& u, GLuint inTex, GLuint outTex,
                              int passIdx, int axisDir) {
            int rad[3];
            float dentro[3], ponta[3];
            computePass(passIdx, axisDir, rad, dentro, ponta);
            glUseProgram(prog);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, inTex);
            glUniform1i(u.src, 0);
            glUniform2i(u.size, gw, gh);
            glUniform3iv(u.radius, 1, rad);
            glUniform3fv(u.dentro, 1, dentro);
            glUniform3fv(u.ponta, 1, ponta);
            glUniform1i(u.edgeMode, params.edgeMode);
            glBindImageTexture(0, outTex, 0, GL_FALSE, 0, GL_WRITE_ONLY, GL_RGBA16F);

            int lines = axisDir == 0 ? gh : gw;
            const int localX = 32;
            GLuint groupsX = (GLuint)((lines + localX - 1) / localX);
            GLuint groupsY = 1;

            glDispatchCompute(groupsX, groupsY, 1);
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
        };

        // Passes 1-3: 3 horizontal O(1) running-sum box blurs
        runBoxPass(progBoxH, uBoxH, texA, texB, 0, 0);
        runBoxPass(progBoxH, uBoxH, texB, texA, 1, 0);
        runBoxPass(progBoxH, uBoxH, texA, texB, 2, 0);

        // Passes 4-6: 3 vertical O(1) running-sum box blurs
        runBoxPass(progBoxV, uBoxV, texB, texA, 0, 1);
        runBoxPass(progBoxV, uBoxV, texA, texB, 1, 1);
        runBoxPass(progBoxV, uBoxV, texB, texA, 2, 1);
        glowTex = texA;
    }

    // Pass 7: Combine into pooled RGBA8 output FBO
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texOut, 0);
    const bool fboComplete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (fboComplete) {
        static const GLfloat kQuad[] = {-1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f};
        glViewport(0, 0, w, h);
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_CULL_FACE);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);

        glUseProgram(progCombine);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcInfo.fID);
        glUniform1i(uCombInput, 0);

        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, glowTex);
        glUniform1i(uCombGlow, 1);

        glUniform1f(uCombBrightness, params.brightness);
        glUniform3f(uCombColor, params.colorR, params.colorG, params.colorB);
        glUniform1f(uCombThreshold, params.threshold);
        glUniform3f(uCombThresholdAdd, params.thresholdAddR, params.thresholdAddG, params.thresholdAddB);
        glUniform1i(uCombShow, params.show);
        glUniform1i(uCombCombine, params.combine);
        glUniform1f(uCombAffectAlpha, params.affectAlpha);
        glUniform1f(uCombGlowFromAlpha, params.glowFromAlpha);
        glUniform1f(uCombGlowUnderSource, params.glowUnderSource);
        glUniform1f(uCombSourceOpacity, params.sourceOpacity);

        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, kQuad);
        glEnableVertexAttribArray(0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisableVertexAttribArray(0);
    } else {
        logFallback("framebuffer_incomplete");
    }

    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindImageTexture(0, 0, 0, GL_FALSE, 0, GL_WRITE_ONLY, GL_RGBA16F);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, 0);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, 0);

    grContext->resetContext();

    {
        std::lock_guard<std::mutex> lock(pool->mutex);
        pool->releaseTextureLocked(gw, gh, GL_RGBA16F, texA);
        pool->releaseTextureLocked(gw, gh, GL_RGBA16F, texB);
        if (!fboComplete) {
            pool->releaseTextureLocked(w, h, GL_RGBA8, texOut);
            return nullptr;
        }
    }

    if (!fboComplete) {
        logFallback("framebuffer_incomplete");
        return nullptr;
    }

    GrGLTextureInfo outInfo;
    outInfo.fTarget = GL_TEXTURE_2D;
    outInfo.fID = texOut;
    outInfo.fFormat = GL_RGBA8;

    auto* tok = new ReleaseToken{pool, cur, w, h, texOut};
    sk_sp<SkImage> outImg = SkImages::BorrowTextureFrom(
        grContext,
        GrBackendTextures::MakeGL(w, h, skgpu::Mipmapped::kNo, outInfo),
        origin,
        kRGBA_8888_SkColorType,
        kPremul_SkAlphaType,
        SkColorSpace::MakeSRGB(),
        ReleaseOutputTexture,
        tok);
    if (!outImg) {
        logFallback("borrow_texture_failed");
        ReleaseOutputTexture(tok);
        return nullptr;
    }

    if (logThisFrame) {
        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "sglow path=native_gl draft=%d redu=%d size=%dx%d cpu_ms=%.2f",
                            params.draft ? 1 : 0, redu, w, h, 0.0);
    }
    return outImg;
}

static std::atomic<int> gSharpenProfileFrameCount{0};
static constexpr bool kSharpenProfilingEnabled = true; // profiling switch (CPU/submission timing only)

sk_sp<SkImage> runSSharpen(GrDirectContext* grContext, const sk_sp<SkImage>& src, const SSharpenParams& params) {
    const int sharpenFrame = gSharpenProfileFrameCount.fetch_add(1, std::memory_order_relaxed);
    const bool logThisFrame = kSharpenProfilingEnabled && (sharpenFrame < 3 || (sharpenFrame % 30 == 0));

    auto logFallback = [&](const char* reason) {
        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "ssharpen path=sksl_fallback reason=%s", reason);
    };

    if (!grContext || !src || grContext->backend() != GrBackendApi::kOpenGL) {
        logFallback("not_gl_backend");
        return nullptr;
    }
    if (params.sharpenAmp <= 0.0001f) return src;

    EGLContext cur = eglGetCurrentContext();
    if (cur == EGL_NO_CONTEXT) {
        logFallback("no_egl_context");
        return nullptr;
    }

    const int w = src->width();
    const int h = src->height();
    if (w <= 0 || h <= 0) {
        logFallback("invalid_size");
        return nullptr;
    }

    const float sc = params.pixelScale > 0.0f ? params.pixelScale : 1.0f;
    const int maxMargin = params.draft ? 24 : 80;
    const int iters = params.draft ? 1 : 3;
    const auto sharpenStart = std::chrono::steady_clock::now();

    int activeLevels[4] = {0, 0, 0, 0};
    int margins[4] = {0, 0, 0, 0};
    float nVals[4] = {0, 0, 0, 0};
    float frVals[4] = {0, 0, 0, 0};
    float kVals[4] = {0, 0, 0, 0};
    bool anyActive = false;

    for (int lvl = 0; lvl < 4; lvl++) {
        const float sigma = (0.5f * (float)(1 << lvl)) * params.smallDetailSize * sc;
        const float r = 1.7320508f * sigma;
        if (r > 1.0f) {
            activeLevels[lvl] = 1;
            margins[lvl] = std::clamp((int)std::ceil(r), 1, maxMargin);
            nVals[lvl] = std::floor(r) + 1.0f;
            frVals[lvl] = r - std::floor(r);
            kVals[lvl] = sigma / (std::max(params.edgeThreshold, 1e-6f) * 3.0f);
            anyActive = true;
        }
    }
    if (!anyActive) return src;

    GrBackendTexture srcBackend;
    GrSurfaceOrigin origin = kBottomLeft_GrSurfaceOrigin;
    if (!SkImages::GetBackendTextureFromImage(src.get(), &srcBackend, false, &origin) || !srcBackend.isValid()) {
        logFallback("get_backend_texture_failed");
        return nullptr;
    }
    GrGLTextureInfo srcInfo;
    if (!GrBackendTextures::GetGLTextureInfo(srcBackend, &srcInfo) || srcInfo.fID == 0 || srcInfo.fTarget != GL_TEXTURE_2D) {
        logFallback("get_gl_texture_info_failed");
        return nullptr;
    }

    const bool junto = std::fabs(params.sharpenLuma - params.sharpenChroma) < 1e-5f;
    const int hIdx = junto ? 0 : 2;
    const int vIdx = junto ? 1 : 3;

    auto& pool = Pool();
    GLuint t1 = 0, t2 = 0, texOut = 0;
    GLuint fTex[4] = {0, 0, 0, 0};
    GLuint progH = 0, progV = 0, progComb = 0, fbo = 0;
    SharpenUniforms uH, uV;
    GLint uScInput = -1, uScF0 = -1, uScF1 = -1, uScF2 = -1, uScF3 = -1;
    GLint uScActiveLevels = -1, uScSharpenAmp = -1, uScScaleLevels = -1;
    GLint uScSharpenLuma = -1, uScSharpenChroma = -1, uScSharpenRgb = -1, uScJunto = -1;

    int newTexAllocs = 0;
    size_t estBytes = 0;
    {
        std::lock_guard<std::mutex> lock(pool->mutex);
        pool->ensureContextLocked(cur);
        if (!pool->checkSupportLocked() || !pool->compileSharpenProgramsLocked()) return nullptr;

        auto acq = [&](int tw, int th, GLenum fmt) {
            bool created = false;
            GLuint id = pool->acquireTextureLocked(tw, th, fmt, &created);
            if (id && created) newTexAllocs++;
            if (id) estBytes += (size_t)tw * th * (fmt == GL_RGBA16F ? 8 : 4);
            return id;
        };
        t1 = acq(w, h, GL_RGBA16F);
        if (iters > 1) t2 = acq(w, h, GL_RGBA16F);
        for (int lvl = 0; lvl < 4; lvl++) {
            if (activeLevels[lvl]) fTex[lvl] = acq(w, h, GL_RGBA16F);
        }
        texOut = acq(w, h, GL_RGBA8);

        bool ok = t1 && texOut && (iters <= 1 || t2);
        for (int lvl = 0; lvl < 4; lvl++) {
            if (activeLevels[lvl] && !fTex[lvl]) ok = false;
        }
        if (!ok) {
            pool->releaseTextureLocked(w, h, GL_RGBA16F, t1);
            pool->releaseTextureLocked(w, h, GL_RGBA16F, t2);
            for (int lvl = 0; lvl < 4; lvl++) pool->releaseTextureLocked(w, h, GL_RGBA16F, fTex[lvl]);
            pool->releaseTextureLocked(w, h, GL_RGBA8, texOut);
            return nullptr;
        }

        progH = pool->progSharpen[hIdx];
        uH = pool->uSharpen[hIdx];
        progV = pool->progSharpen[vIdx];
        uV = pool->uSharpen[vIdx];
        progComb = pool->progSharpenCombine;
        fbo = pool->fbo;

        uScInput = pool->uScInput;
        uScF0 = pool->uScF0;
        uScF1 = pool->uScF1;
        uScF2 = pool->uScF2;
        uScF3 = pool->uScF3;
        uScActiveLevels = pool->uScActiveLevels;
        uScSharpenAmp = pool->uScSharpenAmp;
        uScScaleLevels = pool->uScScaleLevels;
        uScSharpenLuma = pool->uScSharpenLuma;
        uScSharpenChroma = pool->uScSharpenChroma;
        uScSharpenRgb = pool->uScSharpenRgb;
        uScJunto = pool->uScJunto;
    }

    grContext->flushAndSubmit(GrSyncCpu::kNo);

    auto dispatchPass = [&](GLuint prog, const SharpenUniforms& u, bool horizontal,
                            GLuint prevTex, GLuint outTex, int useOrigPrev, int lvl) {
        const int margin = margins[lvl];
        glUseProgram(prog);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcInfo.fID);
        glUniform1i(u.orig, 0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, prevTex);
        glUniform1i(u.prev, 1);
        glUniform2i(u.size, w, h);
        glUniform1i(u.margin, margin);
        glUniform1f(u.n, nVals[lvl]);
        glUniform1f(u.fr, frVals[lvl]);
        glUniform1f(u.k, kVals[lvl]);
        glUniform1i(u.useOrigPrev, useOrigPrev);
        glBindImageTexture(0, outTex, 0, GL_FALSE, 0, GL_WRITE_ONLY, GL_RGBA16F);

        const int primary = horizontal ? w : h;
        const int secondary = horizontal ? h : w;
        const GLuint groupsX = (GLuint)((primary + 127) / 128);
        const int strip = (!params.draft && margin > 16) ? 256 : secondary;
        for (int s0 = 0; s0 < secondary; s0 += strip) {
            const int count = std::min(strip, secondary - s0);
            glUniform1i(u.linha0, s0);
            glDispatchCompute(groupsX, (GLuint)count, 1);
        }
        glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
    };

    int passIdx = 0;
    for (int lvl = 0; lvl < 4; lvl++) {
        if (!activeLevels[lvl]) continue;
        for (int iter = 0; iter < iters; iter++) {
            const auto tH = std::chrono::steady_clock::now();
            dispatchPass(progH, uH, true, (iter == 0) ? srcInfo.fID : t2, t1, (iter == 0) ? 1 : 0, lvl);
            const double msH = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - tH).count();
            if (logThisFrame) {
                __android_log_print(ANDROID_LOG_INFO, "AMPerf", "gl_compute effect=absent.ssharpen pass=%d cpu_submit_ms=%.2f res=%dx%d new_tex=%d est_bytes=%zu frame=%d",
                                    passIdx, msH, w, h, newTexAllocs, estBytes, sharpenFrame);
            }
            passIdx++;
            const GLuint vOut = (iter == iters - 1) ? fTex[lvl] : t2;
            const auto tV = std::chrono::steady_clock::now();
            dispatchPass(progV, uV, false, t1, vOut, 0, lvl);
            const double msV = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - tV).count();
            if (logThisFrame) {
                __android_log_print(ANDROID_LOG_INFO, "AMPerf", "gl_compute effect=absent.ssharpen pass=%d cpu_submit_ms=%.2f res=%dx%d new_tex=%d est_bytes=%zu frame=%d",
                                    passIdx, msV, w, h, newTexAllocs, estBytes, sharpenFrame);
            }
            passIdx++;
        }
    }

    const auto tComb = std::chrono::steady_clock::now();
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texOut, 0);
    const bool fboComplete = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (fboComplete) {
        static const GLfloat kQuad[] = {-1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f};
        glViewport(0, 0, w, h);
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_CULL_FACE);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);

        glUseProgram(progComb);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcInfo.fID);
        glUniform1i(uScInput, 0);

        const GLint fUnits[4] = {uScF0, uScF1, uScF2, uScF3};
        for (int lvl = 0; lvl < 4; lvl++) {
            glActiveTexture(GL_TEXTURE1 + lvl);
            glBindTexture(GL_TEXTURE_2D, fTex[lvl] ? fTex[lvl] : srcInfo.fID);
            glUniform1i(fUnits[lvl], 1 + lvl);
        }

        glUniform4i(uScActiveLevels, activeLevels[0], activeLevels[1], activeLevels[2], activeLevels[3]);
        glUniform1f(uScSharpenAmp, params.sharpenAmp);
        glUniform4f(uScScaleLevels, params.scaleTiny, params.scaleSmall, params.scaleMedium, params.scaleLarge);
        glUniform1f(uScSharpenLuma, params.sharpenLuma);
        glUniform1f(uScSharpenChroma, params.sharpenChroma);
        glUniform3f(uScSharpenRgb, params.sharpenRed, params.sharpenGreen, params.sharpenBlue);
        glUniform1i(uScJunto, junto ? 1 : 0);

        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, kQuad);
        glEnableVertexAttribArray(0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisableVertexAttribArray(0);
        const double msComb = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - tComb).count();
        const double totalCpuMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - sharpenStart).count();
        const bool slowFrame = totalCpuMs > 33.0;
        if (kSharpenProfilingEnabled && (logThisFrame || slowFrame)) {
            __android_log_print(ANDROID_LOG_INFO, "AMPerf", "gl_combine effect=absent.ssharpen pass=%d cpu_submit_ms=%.2f res=%dx%d new_tex=%d est_bytes=%zu frame=%d%s",
                                passIdx, msComb, w, h, newTexAllocs, estBytes, sharpenFrame, slowFrame ? " slow=1" : "");
            __android_log_print(ANDROID_LOG_INFO, "AMPerf", "gl_effect effect=absent.ssharpen total_cpu_submit_ms=%.2f res=%dx%d passes=%d draft=%d frame=%d%s",
                                totalCpuMs, w, h, passIdx + 1, params.draft ? 1 : 0, sharpenFrame, slowFrame ? " slow=1" : "");
        }
    } else {
        logFallback("framebuffer_incomplete");
    }

    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindImageTexture(0, 0, 0, GL_FALSE, 0, GL_WRITE_ONLY, GL_RGBA16F);
    for (int unit = 4; unit >= 0; unit--) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, 0);
    }

    grContext->resetContext();

    {
        std::lock_guard<std::mutex> lock(pool->mutex);
        pool->releaseTextureLocked(w, h, GL_RGBA16F, t1);
        pool->releaseTextureLocked(w, h, GL_RGBA16F, t2);
        for (int lvl = 0; lvl < 4; lvl++) {
            pool->releaseTextureLocked(w, h, GL_RGBA16F, fTex[lvl]);
        }
        if (!fboComplete) {
            pool->releaseTextureLocked(w, h, GL_RGBA8, texOut);
            return nullptr;
        }
    }

    if (!fboComplete) {
        logFallback("framebuffer_incomplete");
        return nullptr;
    }

    GrGLTextureInfo outInfo;
    outInfo.fTarget = GL_TEXTURE_2D;
    outInfo.fID = texOut;
    outInfo.fFormat = GL_RGBA8;

    auto* tok = new ReleaseToken{pool, cur, w, h, texOut};
    sk_sp<SkImage> outImg = SkImages::BorrowTextureFrom(
        grContext,
        GrBackendTextures::MakeGL(w, h, skgpu::Mipmapped::kNo, outInfo),
        origin,
        kRGBA_8888_SkColorType,
        kPremul_SkAlphaType,
        SkColorSpace::MakeSRGB(),
        ReleaseOutputTexture,
        tok);
    if (!outImg) {
        logFallback("borrow_texture_failed");
        ReleaseOutputTexture(tok);
        return nullptr;
    }

    if (logThisFrame) {
        __android_log_print(ANDROID_LOG_INFO, "AMPerf", "ssharpen path=native_gl draft=%d size=%dx%d passes=%d cpu_ms=%.2f",
                            params.draft ? 1 : 0, w, h, passIdx + 1, 0.0);
    }
    return outImg;
}

} // namespace am::gl_effects
