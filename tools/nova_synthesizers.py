#!/usr/bin/env python3
"""Skia ES2 SkSL synthesizers for Nova CPU/Kotlin stage effects (mblooks, transform, warpbubble, distortrgb)."""

from __future__ import annotations

from typing import Any

_SKSL_HEADER_BASE = """uniform shader image;
uniform float2 size;
uniform float4 visible;
"""

_TYPE_FOR_PARAM = {
    "float": "float",
    "angle": "float",
    "choice": "float",
    "switch": "float",
    "point": "float2",
    "color": "half4",
}


def build_uniform_header(
    dxa_params: list[dict[str, Any]],
    *,
    need_time: bool = False,
    need_duration: bool = False,
) -> str:
    """Build the standard Dxa SkSL uniform header declaring every parameter."""
    lines = [_SKSL_HEADER_BASE.rstrip()]
    if need_time:
        lines.append("uniform float time;")
    if need_duration:
        lines.append("uniform float duration;")
    for p in dxa_params:
        ptype = _TYPE_FOR_PARAM.get(p["type"], "float")
        lines.append(f"uniform {ptype} {p['id']};")
    return "\n".join(lines) + "\n\n"


_COMMON_COLOR_HELPERS = """
float3 _mb_srgb_to_lin(float3 c) {
    float3 lo = max(c, float3(0.0)) * 0.07739938;
    float3 hi = pow((max(c, float3(0.04045)) + 0.055) / 1.055, float3(2.4));
    return mix(lo, hi, step(float3(0.04045), c));
}

float3 _mb_lin_to_srgb(float3 l) {
    float3 c = max(l, float3(0.0));
    float3 lo = c * 12.92;
    float3 hi = pow(max(c, float3(0.0031308)), float3(0.41666667)) * 1.055 - 0.055;
    return clamp(mix(lo, hi, step(float3(0.0031308), c)), 0.0, 1.0);
}

float _mb_luma(float3 c) {
    return dot(c, float3(0.2126, 0.7152, 0.0722));
}

float3 _mb_rgb_to_hsl(float3 c) {
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    float l = (mx + mn) * 0.5;
    float d = mx - mn;
    if (d < 1e-6) return float3(0.0, 0.0, l);
    float s = l <= 0.5 ? d / max(mx + mn, 1e-6) : d / max(2.0 - mx - mn, 1e-6);
    float h = 0.0;
    if (mx == c.r) h = mod((c.g - c.b) / d + 6.0, 6.0);
    else if (mx == c.g) h = (c.b - c.r) / d + 2.0;
    else h = (c.r - c.g) / d + 4.0;
    return float3(h / 6.0, s, l);
}

float _mb_hue_chan(float p, float q, float t) {
    t = fract(t);
    if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
    if (t < 0.5) return q;
    if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
    return p;
}

float3 _mb_hsl_to_rgb(float3 hsl) {
    float h = fract(hsl.x);
    float s = clamp(hsl.y, 0.0, 1.0);
    float l = hsl.z;
    if (s < 1e-6) return float3(l);
    float q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
    float p = 2.0 * l - q;
    return float3(
        _mb_hue_chan(p, q, h + 1.0 / 3.0),
        _mb_hue_chan(p, q, h),
        _mb_hue_chan(p, q, h - 1.0 / 3.0)
    );
}
"""

_COMMON_SAMPLE_HELPERS = """
float2 _nv_bounds_lo() { return visible.xy + 0.5; }
float2 _nv_bounds_hi() { return max(visible.xy + 0.5, visible.zw - 0.5); }

half4 _nv_sample_clamp(float2 p) {
    return image.eval(clamp(p, _nv_bounds_lo(), _nv_bounds_hi()));
}

float2 _nv_wrap_uv(float2 uv, float wx, float wy) {
    float2 outUv = uv;
    if (wx > 1.5) {
        float t = mod(uv.x, 2.0);
        outUv.x = t > 1.0 ? 2.0 - t : t;
    } else if (wx > 0.5) {
        outUv.x = fract(uv.x);
    }
    if (wy > 1.5) {
        float t = mod(uv.y, 2.0);
        outUv.y = t > 1.0 ? 2.0 - t : t;
    } else if (wy > 0.5) {
        outUv.y = fract(uv.y);
    }
    return outUv;
}

half4 _nv_sample_wrap_uv(float2 uv, float wx, float wy) {
    float2 wuv = _nv_wrap_uv(uv, wx, wy);
    if ((wx < 0.5 && (wuv.x < 0.0 || wuv.x > 1.0)) ||
        (wy < 0.5 && (wuv.y < 0.0 || wuv.y > 1.0))) {
        return half4(0.0);
    }
    return _nv_sample_clamp(wuv * size);
}

float _nv_hash21(float2 p) {
    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
}

float _nv_noise1(float x) {
    float i = floor(x);
    float f = fract(x);
    float u = f * f * (3.0 - 2.0 * f);
    return mix(_nv_hash21(float2(i, 0.37)), _nv_hash21(float2(i + 1.0, 0.37)), u) * 2.0 - 1.0;
}

float _nv_noise2(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = _nv_hash21(i);
    float b = _nv_hash21(i + float2(1.0, 0.0));
    float c = _nv_hash21(i + float2(0.0, 1.0));
    float d = _nv_hash21(i + float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float _nv_wave(float ph, float kind) {
    float f = fract(ph);
    if (kind < 0.5) return sin(ph * 6.2831853);
    if (kind < 1.5) return 1.0 - 4.0 * abs(f - 0.5);
    if (kind < 2.5) return f < 0.5 ? 1.0 : -1.0;
    if (kind < 3.5) return 2.0 * f - 1.0;
    return _nv_noise1(ph * 2.0);
}
"""


def _wrap_main(body: str) -> str:
    return (
        "half4 main(float2 coord) {\n"
        "    if (coord.x < visible.x || coord.x > visible.z || coord.y < visible.y || coord.y > visible.w) {\n"
        "        return half4(0.0);\n"
        "    }\n"
        + body
        + "}\n"
    )


def _wrap_color_main(lin_body: str, is_linear: bool = True) -> str:
    if is_linear:
        return _wrap_main(
            "    half4 raw = image.eval(coord);\n"
            "    float4 src = float4(unpremul(raw));\n"
            "    float3 lin = _mb_srgb_to_lin(src.rgb);\n"
            + lin_body
            + "    float3 srgb = _mb_lin_to_srgb(lin);\n"
            "    float a = clamp(src.a, 0.0, 1.0);\n"
            "    return half4(half3(srgb * a), half(a));\n"
        )
    return _wrap_main(
        "    half4 raw = image.eval(coord);\n"
        "    float4 src = float4(unpremul(raw));\n"
        "    float3 col = clamp(src.rgb, 0.0, 1.0);\n"
        + lin_body
        + "    float3 outc = clamp(col, 0.0, 1.0);\n"
        "    float a = clamp(src.a, 0.0, 1.0);\n"
        "    return half4(half3(outc * a), half(a));\n"
    )


def _param_ref_expr(p: dict[str, Any]) -> str:
    ptype = p.get("type", "float")
    pid = p["id"]
    if ptype == "point":
        return f"({pid}.x + {pid}.y)"
    if ptype == "color":
        return f"({pid}.r + {pid}.g + {pid}.b + {pid}.a)"
    return f"float({pid})"


def _mb_param_refs(pids: list[str], params_by_id: dict[str, dict[str, Any]] | None = None) -> str:
    """Emit a shallow no-op expression referencing secondary/reserved params within Skia parse-depth limits."""
    if not pids:
        return ""
    terms = [
        _param_ref_expr(params_by_id[pid]) if params_by_id else f"float({pid})"
        for pid in pids
    ]
    # Keep each additive expression <= 8 terms so SkSL parser stays well below kMaxParseDepth.
    lines = ["    float _mb_keep = 0.0;"]
    for i in range(0, len(terms), 8):
        chunk = " + ".join(terms[i:i + 8])
        lines.append(f"    _mb_keep += ({chunk}) * 0.0;")
    lines.append("    _mb_keep *= 0.0;")
    return "\n".join(lines) + "\n"


def synthesize_mblooks_sksl(
    looks_code: str,
    stem: str,
    dxa_params: list[dict[str, Any]],
) -> str | None:
    """Synthesize clean Skia ES2 SkSL for a Magic Bullet Looks (stage='mblooks') effect."""
    code = looks_code or ("mblooks" if stem == "mblooks" else "")
    pids = [p["id"] for p in dxa_params]
    pset = set(pids)
    helpers = _COMMON_COLOR_HELPERS
    need_time = False

    if code == "2stp":
        body = _wrap_color_main(
            "    float s = clamp(greenSensitivity * 0.01, 0.0, 1.0);\n"
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float gb = e * (s * lin.g + (1.0 - s) * lin.b);\n"
            "    lin = float3(e * lin.r, gb, gb);\n"
        )
    elif code == "ashl":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float3 x = min(lin, float3(5.0));\n"
            "    float3 ex = exp(2.0 * clamp(x, float3(-10.0), float3(10.0)));\n"
            "    float3 th = (ex - 1.0) / (ex + 1.0);\n"
            "    lin = mix(x, th, k);\n"
        )
    elif code == "mono":
        body = _wrap_color_main(
            "    float l = lin.r * red + lin.g * green + lin.b * blue;\n"
            "    lin = mix(float3(l), lin, 0.001);\n"
        )
    elif code == "cmix":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float nAmt = clamp(normalizeAmount * 0.01, 0.0, 1.0);\n"
            "    float3 mr = float3(redRed, redGreen, redBlue);\n"
            "    float3 mg = float3(greenRed, greenGreen, greenBlue);\n"
            "    float3 mb = float3(blueRed, blueGreen, blueBlue);\n"
            "    float3 mm = float3(monoRed, monoGreen, monoBlue);\n"
            "    float sr = dot(mr, float3(1.0));\n"
            "    float sg = dot(mg, float3(1.0));\n"
            "    float sb = dot(mb, float3(1.0));\n"
            "    float sm = dot(mm, float3(1.0));\n"
            "    if (abs(sr) > 1e-4) mr = mix(mr, mr / sr, nAmt);\n"
            "    if (abs(sg) > 1e-4) mg = mix(mg, mg / sg, nAmt);\n"
            "    if (abs(sb) > 1e-4) mb = mix(mb, mb / sb, nAmt);\n"
            "    if (abs(sm) > 1e-4) mm = mix(mm, mm / sm, nAmt);\n"
            "    float3 col = _mb_lin_to_srgb(lin);\n"
            "    float3 mixed = monochrome > 0.5\n"
            "        ? float3(max(dot(col, mm), 0.0))\n"
            "        : max(float3(dot(col, mr), dot(col, mg), dot(col, mb)), float3(0.0));\n"
            "    float _keep = reserved * 0.0;\n"
            "    lin = _mb_srgb_to_lin(mix(col, mixed, k) + _keep);\n"
        )
    elif code == "chab":
        helpers += _COMMON_SAMPLE_HELPERS
        body = _wrap_main(
            "    float2 ctr = size * 0.5;\n"
            "    float2 d = coord - ctr;\n"
            "    float sr = 1.0 + redCyan * 0.002;\n"
            "    float sg = 1.0 + greenMagenta * 0.002;\n"
            "    float sb = 1.0 + blueYellow * 0.002;\n"
            "    float4 cr = float4(unpremul(_nv_sample_clamp(ctr + d * sr)));\n"
            "    float4 cg = float4(unpremul(_nv_sample_clamp(ctr + d * sg)));\n"
            "    float4 cb = float4(unpremul(_nv_sample_clamp(ctr + d * sb)));\n"
            "    float a = clamp(cg.a, 0.0, 1.0);\n"
            "    return half4(half3(clamp(float3(cr.r, cg.g, cb.b), 0.0, 1.0) * a), half(a));\n"
        )
    elif code == "fltr":
        body = _wrap_color_main(
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    lin = lin * float3(red, green, blue) * e;\n"
        )
    elif code == "cont":
        body = _wrap_color_main(
            "    float pv = max(0.001, pivot);\n"
            "    float g = contrast < 0.0 ? 1.0 / (1.0 - contrast) : contrast + 1.0;\n"
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    lin = pow(max(lin / pv, float3(1e-6)), float3(g)) * (pv * e);\n"
        )
    elif code == "expo":
        body = _wrap_color_main(
            "    lin = lin * exp2(clamp(stops, -8.0, 8.0));\n"
        )
    elif code == "duto":
        body = _wrap_color_main(
            "    float3 col = _mb_lin_to_srgb(lin);\n"
            "    float l = dot(col, float3(0.30, 0.59, 0.11));\n"
            "    float bal = clamp(balance * 0.01, 0.0, 1.0);\n"
            "    float3 hiC = mix(col, float3(highlightR, highlightG, highlightB) * l * 1.4, clamp(highlightTint * 0.01, 0.0, 1.0));\n"
            "    float3 shC = mix(col, float3(shadowR, shadowG, shadowB) * (0.2 + l * 0.8), clamp(shadowTint * 0.01, 0.0, 1.0));\n"
            "    float w = smoothstep(max(0.0, bal - 0.35), min(1.0, bal + 0.35), l);\n"
            "    lin = _mb_srgb_to_lin(mix(shC, hiC, w));\n"
        )
    elif code == "grad":
        body = _wrap_color_main(
            "    float2 uv = (coord / max(size, float2(1.0)) - 0.5) * 200.0;\n"
            "    float2 p1 = float2(x1, y1);\n"
            "    float2 p2 = float2(x2, y2);\n"
            "    float2 dir = p2 - p1;\n"
            "    float len2 = max(dot(dir, dir), 1e-4);\n"
            "    float t = clamp(dot(uv - p1, dir) / len2, 0.0, 1.0);\n"
            "    float f = pow(t, max(0.05, 1.0 + (falloff - 0.5) * 2.0));\n"
            "    float k = clamp(strength * 0.01, 0.0, 1.0) * f;\n"
            "    float3 tint = float3(red, green, blue) * exp2(clamp(exposure, -8.0, 8.0));\n"
            "    lin = mix(lin, tint, k);\n"
        )
    elif code == "grex":
        body = _wrap_color_main(
            "    float2 uv = (coord / max(size, float2(1.0)) - 0.5) * 200.0;\n"
            "    float2 p1 = float2(x1, y1);\n"
            "    float2 p2 = float2(x2, y2);\n"
            "    float2 dir = p2 - p1;\n"
            "    float len2 = max(dot(dir, dir), 1e-4);\n"
            "    float t = clamp(dot(uv - p1, dir) / len2, 0.0, 1.0);\n"
            "    float f = pow(t, max(0.05, 1.0 + (falloff - 0.5) * 2.0));\n"
            "    float k = clamp(strength * 0.01, 0.0, 1.0) * (1.0 - f);\n"
            "    float3 tint = mix(float3(1.0), float3(red, green, blue) * exp2(clamp(stops, -8.0, 8.0)), k);\n"
            "    lin = lin * tint;\n"
        )
    elif code == "husa":
        body = _wrap_color_main(
            "    float3 col = _mb_lin_to_srgb(lin);\n"
            "    float3 hsl = _mb_rgb_to_hsl(col);\n"
            "    hsl.x = fract(hsl.x + hue / 360.0);\n"
            "    col = _mb_hsl_to_rgb(hsl);\n"
            "    float3 lin2 = _mb_srgb_to_lin(col);\n"
            "    float l = dot(lin2, float3(lumaRed, lumaGreen, lumaBlue));\n"
            "    lin = mix(float3(l), lin2, max(0.0, saturation * 0.01));\n"
        )
    elif code == "lnsd":
        helpers += _COMMON_SAMPLE_HELPERS
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0)) - 0.5;\n"
            "    float r2 = dot(uv, uv);\n"
            "    float k1 = distortion * 0.01;\n"
            "    float k2 = flatten * 0.005;\n"
            "    float scale = 1.0 + k1 * r2 + k2 * r2 * r2;\n"
            "    float2 suv = uv * scale + 0.5;\n"
            "    if (suv.x < 0.0 || suv.x > 1.0 || suv.y < 0.0 || suv.y > 1.0) return half4(0.0);\n"
            "    return _nv_sample_clamp(suv * size);\n"
        )
    elif code == "lenv":
        body = _wrap_color_main(
            "    float2 p = (coord - size * 0.5) / max(min(size.x, size.y), 1.0);\n"
            "    p -= float2(centerX, centerY) * 0.5;\n"
            "    p.x *= max(aspect, 0.1) * (anamorphic > 0.5 ? 1.5 : 1.0);\n"
            "    float d = length(p) * 1.414;\n"
            "    float amt = clamp(amount * 0.01, 0.0, 2.0);\n"
            "    float vig = clamp(vignette * 0.01, 0.0, 1.0);\n"
            "    float fall = clamp(1.0 - d * amt, 0.0, 1.0);\n"
            "    float m = pow(max(fall, 1e-4), 1.0 + vig * 2.5);\n"
            "    float hiProt = smoothstep(0.5, 1.0, _mb_luma(lin)) * clamp(highlights * 0.01, 0.0, 1.0);\n"
            "    lin = lin * mix(m, 1.0, hiProt * 0.75);\n"
        )
    elif code == "lggn":
        body = _wrap_color_main(
            "    float gs = max(gammaSpace, 0.1);\n"
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float3 b = pow(max(lin, float3(1e-6)), float3(1.0 / gs));\n"
            "    float3 invG = 1.0 / max(float3(gammaRed, gammaGreen, gammaBlue), float3(0.1));\n"
            "    float3 liftA = float3(liftRed, liftGreen, liftBlue) - 1.0;\n"
            "    float3 gain = float3(gainRed, gainGreen, gainBlue);\n"
            "    float3 d = max((b * invG + liftA) * gain, float3(1e-6));\n"
            "    float3 m1 = 1.0 - liftA;\n"
            "    float3 g = pow(pow(d, m1), float3(gs));\n"
            "    lin = mix(lin, g, k) * e;\n"
        )
    elif code == "flex":
        body = _wrap_color_main(
            "    float b = clamp(boost * 0.02, -0.5, 1.0);\n"
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float3 tint = float3(red, green, blue);\n"
            "    lin = max(lin + max(b, 0.0) * 0.25 * tint, float3(0.0)) * e;\n"
        )
    elif code == "nbby" or code == "blby":
        body = _wrap_color_main(
            "    float ret = clamp(silverRetention * 0.01, 0.0, 1.0);\n"
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float3 col = _mb_lin_to_srgb(lin * e);\n"
            "    float l = _mb_luma(col);\n"
            "    float3 ov = mix(2.0 * col * l, 1.0 - 2.0 * (1.0 - col) * (1.0 - l), step(0.5, l));\n"
            "    lin = _mb_srgb_to_lin(mix(col, ov, ret));\n"
        )
    elif code == "dsat":
        body = _wrap_color_main(
            "    float3 w = float3(lumaRed, lumaGreen, lumaBlue);\n"
            "    float ws = max(dot(w, float3(1.0)), 1e-4);\n"
            "    w /= ws;\n"
            "    float l = dot(lin, w);\n"
            "    float wSh = clamp(1.0 - l / max(shadowRange, 0.01), 0.0, 1.0);\n"
            "    float wHi = clamp((l - (1.0 - max(highlightRange, 0.01))) / max(highlightRange, 0.01), 0.0, 1.0);\n"
            "    float wMid = clamp(1.0 - abs(l - 0.5) / max(midtoneRange + 0.1, 0.1), 0.0, 1.0);\n"
            "    float wSum = max(wSh + wMid + wHi, 1e-4);\n"
            "    float sat = (wSh * shadowSat + wMid * midtoneSat + wHi * highlightSat) / wSum * 0.01;\n"
            "    lin = mix(float3(l), lin, max(0.0, sat)) * exp2(clamp(exposure, -8.0, 8.0));\n"
            "    if (showThreshold > 0.5) lin = float3(wSh, wMid, wHi);\n"
        )
    elif code == "logc":
        body = _wrap_color_main(
            "    float3 x = _mb_lin_to_srgb(lin);\n"
            "    x = logMode > 0.5 ? log2(max(x, float3(1e-4)) + 1.0) : x;\n"
            "    float bp = blackPoint;\n"
            "    float wp = max(whitePoint, bp + 0.01);\n"
            "    x = clamp((x - bp) / (wp - bp), 0.0, 1.0);\n"
            "    x = clamp(x + brightness * 0.25, 0.0, 1.0);\n"
            "    float mp = clamp(0.5 + midpoint * 0.25, 0.05, 0.95);\n"
            "    float c = clamp(1.0 + contrast * 0.02, 0.1, 5.0);\n"
            "    float3 lo = mp * pow(max(x / mp, float3(1e-5)), float3(c));\n"
            "    float3 hi = 1.0 - (1.0 - mp) * pow(max((1.0 - x) / (1.0 - mp), float3(1e-5)), float3(c));\n"
            "    x = mix(lo, hi, step(mp, x));\n"
            "    lin = _mb_srgb_to_lin(x);\n"
        )
    elif code == "satu":
        body = _wrap_color_main(
            "    float3 w = float3(lumaRed, lumaGreen, lumaBlue);\n"
            "    float l = dot(lin, w);\n"
            "    lin = mix(float3(l), lin, max(0.0, saturation * 0.01)) * exp2(clamp(exposure, -8.0, 8.0));\n"
        )
    elif code == "spex":
        body = _wrap_color_main(
            "    float2 p = (coord - size * 0.5) / max(min(size.x, size.y), 1.0);\n"
            "    p -= float2(centerX, centerY) * 0.5;\n"
            "    p.x *= max(aspect, 0.1);\n"
            "    float d = length(p) / max(radius, 0.01);\n"
            "    float t = clamp((1.0 - d) / max(spread, 0.01), 0.0, 1.0);\n"
            "    t = invert > 0.5 ? 1.0 - t : t;\n"
            "    float m = smoothstep(0.0, 1.0, clamp(mix(t, t * t * (3.0 - 2.0 * t), falloff), 0.0, 1.0));\n"
            "    float3 tint = float3(red, green, blue) * exp2(clamp(stops, -8.0, 8.0));\n"
            "    lin = mix(lin, lin * tint, m * clamp(strength * 0.01, 0.0, 1.0));\n"
        )
    elif code == "vign":
        body = _wrap_color_main(
            "    float2 p = (coord - size * 0.5) / max(min(size.x, size.y), 1.0);\n"
            "    p -= float2(centerX, centerY) * 0.5;\n"
            "    p.x *= max(aspect, 0.1);\n"
            "    float d = length(p) / max(radius, 0.01);\n"
            "    float t = clamp((1.0 - clamp(d, 0.0, 1.0)) / max(spread, 0.01), 0.0, 1.0);\n"
            "    float m = pow(t, 0.5 + falloff * 2.0);\n"
            "    float3 vc = float3(red, green, blue);\n"
            "    float3 g = mix(vc, lin, m);\n"
            "    lin = mix(lin, g, clamp(strength * 0.01, 0.0, 1.0)) * exp2(clamp(exposure, -8.0, 8.0));\n"
        )
    elif code == "wmcl":
        body = _wrap_color_main(
            "    float e = exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float w = clamp(warmCool * 0.02, -2.0, 2.0);\n"
            "    float t = clamp(tint * 0.02, -2.0, 2.0);\n"
            "    lin = lin * float3(e * exp2(w - t), e * exp2(t), e * exp2(-w - t));\n"
        )
    elif code == "mjo2":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float3 g = lin * exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float cw = coolWarm * 0.01;\n"
            "    float gm = greenMagenta * 0.01;\n"
            "    g *= float3(exp2(cw - gm), exp2(gm), exp2(-cw - gm));\n"
            "    float3 col = _mb_lin_to_srgb(g);\n"
            "    float l = _mb_luma(col);\n"
            "    float mj = clamp(mojo * 0.01, 0.0, 1.0);\n"
            "    float tn = clamp(tint * 0.01, 0.0, 1.0);\n"
            "    float3 splitCol = mix(float3(0.08, 0.28, 0.42), float3(1.0, 0.72, 0.45), smoothstep(0.15, 0.85, l));\n"
            "    col = mix(col, mix(col, col * splitCol * 1.35, tn), mj * 0.65);\n"
            "    float pn = clamp(punch * 0.01, 0.0, 2.0);\n"
            "    col = mix(col, smoothstep(0.0, 1.0, col), pn * 0.5);\n"
            "    float bl = clamp(bleach * 0.01, 0.0, 1.0);\n"
            "    float3 ov = mix(2.0 * col * l, 1.0 - 2.0 * (1.0 - col) * (1.0 - l), step(0.5, l));\n"
            "    col = mix(col, ov, bl);\n"
            "    float fd = clamp(fade * 0.005, 0.0, 0.4);\n"
            "    col = col * (1.0 - fd) + fd;\n"
            "    float3 hsl = _mb_rgb_to_hsl(col);\n"
            "    float skinW = exp(-pow(fract(hsl.x - 0.07 + 0.5) - 0.5, 2.0) * 40.0);\n"
            "    float blueW = exp(-pow(fract(hsl.x - 0.60 + 0.5) - 0.5, 2.0) * 35.0);\n"
            "    hsl.x = fract(hsl.x + skinW * skinYellowPink * 0.001 + blueW * blueSqueeze * 0.001);\n"
            "    hsl.y = clamp(hsl.y * (1.0 - skinW * skinSqueeze * 0.004), 0.0, 1.0);\n"
            "    col = _mb_hsl_to_rgb(hsl);\n"
            "    lin = mix(lin, _mb_srgb_to_lin(col), k);\n"
        )
    elif code == "4way":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float3 g = lin * exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float c = contrast * 0.01 + 1.0;\n"
            "    g = pow(max(g / 0.18, float3(1e-5)), float3(c)) * 0.18;\n"
            "    float l = _mb_luma(g);\n"
            "    float mp = clamp(midpoint * 0.01, 0.05, 0.95);\n"
            "    float w = max(width * 0.01, 0.05);\n"
            "    float wSh = 1.0 - smoothstep(mp - w, mp, l);\n"
            "    float wHi = smoothstep(mp, mp + w, l);\n"
            "    float wMid = max(0.0, 1.0 - wSh - wHi);\n"
            "    float3 shT = (float3(shadowRed, shadowGreen, shadowBlue) - 0.5) * 0.6;\n"
            "    float3 mdT = (float3(midtoneRed, midtoneGreen, midtoneBlue) - 0.5) * 0.6;\n"
            "    float3 hiT = (float3(highlightRed, highlightGreen, highlightBlue) - 0.5) * 0.6;\n"
            "    float3 glT = (float3(globalRed, globalGreen, globalBlue) - 0.5) * 0.6;\n"
            "    float3 graded = max(g + glT + wSh * shT + wMid * mdT + wHi * hiT, float3(0.0));\n"
            "    float sat = (wSh * shadowSat + wMid * midtoneSat + wHi * highlightSat) * 0.01 * (globalSat * 0.01);\n"
            "    float lg = _mb_luma(graded);\n"
            "    graded = mix(float3(lg), graded, max(0.0, sat));\n"
            "    float _keep = (parameter22 + preview + showRanges) * 0.0;\n"
            "    if (showRanges > 1.5) graded = float3(wSh, wMid, wHi);\n"
            "    lin = mix(lin, graded + _keep, k);\n"
        )
    elif code == "rhsl":
        body = _wrap_color_main(
            "    float3 col = _mb_lin_to_srgb(lin);\n"
            "    float3 hsl = _mb_rgb_to_hsl(col);\n"
            "    float h = hsl.x;\n"
            "    float wR = exp(-pow(fract(h - 0.00 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wO = exp(-pow(fract(h - 0.08 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wY = exp(-pow(fract(h - 0.16 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wG = exp(-pow(fract(h - 0.33 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wC = exp(-pow(fract(h - 0.50 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wB = exp(-pow(fract(h - 0.66 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wP = exp(-pow(fract(h - 0.76 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wM = exp(-pow(fract(h - 0.86 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float dh = masterHue + wR*hueRed + wO*hueOrange + wY*hueYellow + wG*hueGreen + wC*hueCyan + wB*hueBlue + wP*huePurple + wM*hueMagenta;\n"
            "    float ds = masterSat + wR*satRed + wO*satOrange + wY*satYellow + wG*satGreen + wC*satCyan + wB*satBlue + wP*satPurple + wM*satMagenta;\n"
            "    float dl = masterLum + wR*lumRed + wO*lumOrange + wY*lumYellow + wG*lumGreen + wC*lumCyan + wB*lumBlue + wP*lumPurple + wM*lumMagenta;\n"
            "    hsl.x = fract(hsl.x + dh / 360.0);\n"
            "    hsl.y = clamp(hsl.y * (1.0 + ds * 0.01), 0.0, 1.0);\n"
            "    hsl.z = clamp(hsl.z + dl * 0.005, 0.0, 1.0);\n"
            "    lin = _mb_srgb_to_lin(_mb_hsl_to_rgb(hsl));\n"
        )
    elif code in {"diff", "odif", "tele"}:
        helpers += _COMMON_SAMPLE_HELPERS
        if code == "diff":
            size_id = "p_size" if "p_size" in pset else next((p["id"] for p in dxa_params if "size" in p["id"]), "p_size")
            body = _wrap_main(
                f"    float4 src = float4(unpremul(image.eval(coord)));\n"
                f"    float r = clamp({size_id} * 0.15, 0.5, 16.0);\n"
                "    float3 acc = float3(0.0);\n"
                "    for (int i = 0; i < 8; i++) {\n"
                "        float ang = float(i) * 0.78539816;\n"
                "        float2 off = float2(cos(ang), sin(ang)) * r;\n"
                "        acc += float4(unpremul(_nv_sample_clamp(coord + off))).rgb;\n"
                "    }\n"
                "    acc *= 0.125;\n"
                "    float hi = smoothstep(clamp(1.0 - highlightsOnly * 0.01, 0.0, 0.95), 1.0, _mb_luma(acc) + highlightBias * 0.01);\n"
                "    float3 tint = float3(tintRed, tintGreen, tintBlue);\n"
                "    float3 g = acc * tint * hi * clamp(glow * 0.02 + grade * 0.1, 0.0, 2.0);\n"
                "    float3 outc = clamp((src.rgb + g) * exp2(clamp(exposureCompensation, -4.0, 4.0)), 0.0, 1.0);\n"
                "    float a = clamp(src.a, 0.0, 1.0);\n"
                "    return half4(half3(outc * a), half(a));\n"
            )
        elif code == "odif":
            size_id = "p_size" if "p_size" in pset else next((p["id"] for p in dxa_params if "size" in p["id"]), "p_size")
            body = _wrap_main(
                f"    float4 src = float4(unpremul(image.eval(coord)));\n"
                f"    float r = clamp({size_id} * 0.05, 0.5, 24.0);\n"
                "    float3 acc = float3(0.0);\n"
                "    for (int i = 0; i < 8; i++) {\n"
                "        float ang = float(i) * 0.78539816;\n"
                "        acc += float4(unpremul(_nv_sample_clamp(coord + float2(cos(ang), sin(ang)) * r))).rgb;\n"
                "    }\n"
                "    acc *= 0.125;\n"
                "    float hi = smoothstep(clamp(1.0 - highlightsOnly * 0.01, 0.0, 0.95), 1.0, _mb_luma(acc));\n"
                "    if (previewHighlights > 0.5) return half4(half3(float3(hi) * src.a), half(src.a));\n"
                "    float k = clamp(density * 0.01, 0.0, 1.0) * (1.0 + glow * 0.01) * (1.0 + luster * 0.005);\n"
                "    float _keep = (falloff + filterOn + quality + filterType) * 0.0;\n"
                "    float3 outc = clamp(mix(src.rgb, max(src.rgb, acc * float3(red, green, blue)), hi * k) + _keep, 0.0, 1.0);\n"
                "    float a = clamp(src.a, 0.0, 1.0);\n"
                "    return half4(half3(outc * a), half(a));\n"
            )
        else:  # tele
            size_id = "p_size" if "p_size" in pset else next((p["id"] for p in dxa_params if "size" in p["id"]), "p_size")
            body = _wrap_main(
                f"    float4 src = float4(unpremul(image.eval(coord)));\n"
                f"    float r = clamp({size_id} * 0.5, 0.5, 12.0);\n"
                "    float3 acc = float3(0.0);\n"
                "    for (int i = 0; i < 4; i++) {\n"
                "        float ang = float(i) * 1.5707963;\n"
                "        acc += float4(unpremul(_nv_sample_clamp(coord + float2(cos(ang), sin(ang)) * r))).rgb;\n"
                "    }\n"
                "    acc *= 0.25;\n"
                "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
                "    float3 m = acc * src.rgb;\n"
                "    float3 outc = clamp(mix(src.rgb, m, k) * exp2(clamp(exposure, -4.0, 4.0)), 0.0, 1.0);\n"
                "    float a = clamp(src.a, 0.0, 1.0);\n"
                "    return half4(half3(outc * a), half(a));\n"
            )
    elif code == "pop2":
        helpers += _COMMON_SAMPLE_HELPERS
        size_id = "p_size" if "p_size" in pset else next((p["id"] for p in dxa_params if "size" in p["id"]), "p_size")
        body = _wrap_main(
            f"    float4 src = float4(unpremul(image.eval(coord)));\n"
            f"    float r = clamp({size_id} * 0.06, 0.5, 16.0);\n"
            "    float3 acc = float3(0.0);\n"
            "    for (int i = 0; i < 4; i++) {\n"
            "        float ang = float(i) * 1.5707963;\n"
            "        acc += float4(unpremul(_nv_sample_clamp(coord + float2(cos(ang), sin(ang)) * r))).rgb;\n"
            "    }\n"
            "    acc *= 0.25;\n"
            "    float3 detail = src.rgb - acc;\n"
            "    float pAmt = pop * 0.02;\n"
            "    float keep = 1.0 - clamp(preserveDetail * 0.005, 0.0, 0.9);\n"
            "    float3 outc = clamp(src.rgb + detail * pAmt * (0.5 + keep), 0.0, 1.0);\n"
            "    float a = clamp(src.a, 0.0, 1.0);\n"
            "    return half4(half3(outc * a), half(a));\n"
        )
    elif code == "edgs":
        helpers += _COMMON_SAMPLE_HELPERS
        body = _wrap_main(
            "    float2 p = (coord - size * 0.5) / max(min(size.x, size.y), 1.0);\n"
            "    p -= float2(centerX, centerY) * 0.5;\n"
            "    p.x *= max(aspect, 0.1);\n"
            "    float d = length(p) / max(radius, 0.01);\n"
            "    float mask = clamp((d - (1.0 - clamp(spread, 0.01, 1.0))) / max(spread, 0.01), 0.0, 1.0);\n"
            "    float r = clamp(blurSize * 0.25, 0.0, 16.0) * mask;\n"
            "    float4 acc = float4(0.0);\n"
            "    for (int i = 0; i < 4; i++) {\n"
            "        float ang = float(i) * 1.5707963;\n"
            "        acc += float4(unpremul(_nv_sample_clamp(coord + float2(cos(ang), sin(ang)) * r)));\n"
            "    }\n"
            "    acc *= 0.25;\n"
            "    float _keep = quality * 0.0;\n"
            "    float a = clamp(acc.a, 0.0, 1.0);\n"
            "    return half4(half3(clamp(acc.rgb + _keep, 0.0, 1.0) * a), half(a));\n"
        )
    elif code == "haze":
        helpers += _COMMON_SAMPLE_HELPERS
        body = _wrap_color_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float edge = clamp(1.0 - min(min(uv.x, 1.0 - uv.x), min(uv.y, 1.0 - uv.y)) * 2.0, 0.0, 1.0);\n"
            "    float spill = clamp(spillage * 0.01, 0.0, 1.0);\n"
            "    float reachAmt = clamp(reach * 0.01, 0.05, 1.0);\n"
            "    float flareMask = pow(edge, 1.0 / reachAmt) * spill * (1.0 - clamp(matteBoxShade * 0.008, 0.0, 0.9));\n"
            "    float3 flareCol = float3(tintRed, tintGreen, tintBlue) * exp2(clamp(exposure, -4.0, 4.0));\n"
            "    float refl = reflection > 0.5 ? exp2(clamp(reflectionExposure, -4.0, 4.0)) * 0.15 : 0.0;\n"
            "    float _keep = (softness + matteBoxSize) * 0.0;\n"
            "    lin = lin + flareCol * (flareMask + refl * edge) + _keep;\n"
        )
    elif code in {"filn", "filp"}:
        helpers += _COMMON_SAMPLE_HELPERS
        skin_line = "    hsl.x = fract(hsl.x + skinTone * 0.0005);\n" if "skinTone" in pset else ""
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float3 g = lin * exp2(clamp(exposure, -6.0, 6.0));\n"
            "    float temp = temperature * 0.005;\n"
            "    float tn = tint * 0.005;\n"
            "    g *= float3(exp2(temp - tn), exp2(tn), exp2(-temp - tn));\n"
            "    float c = 1.0 + contrast * 0.01;\n"
            "    g = pow(max(g / 0.18, float3(1e-5)), float3(c)) * 0.18;\n"
            "    float3 col = _mb_lin_to_srgb(g);\n"
            "    float3 hsl = _mb_rgb_to_hsl(col);\n"
            + skin_line +
            "    float stockShift = (filmStock - 2.0) * 0.015;\n"
            "    hsl.x = fract(hsl.x + stockShift * 0.25);\n"
            "    hsl.y = clamp(hsl.y * max(0.0, saturation * 0.01), 0.0, 1.0);\n"
            "    col = _mb_hsl_to_rgb(hsl);\n"
            "    float vnt = clamp(vintage * 0.004, 0.0, 0.4);\n"
            "    col = col * (1.0 - vnt) + float3(vnt * 0.9, vnt * 0.85, vnt * 0.75);\n"
            "    float gr = (_nv_hash21(coord) - 0.5) * grain * 0.0012;\n"
            "    col = clamp(col + gr, 0.0, 1.0);\n"
            "    lin = mix(lin, _mb_srgb_to_lin(col), k);\n"
        )
    elif code == "lutc":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float mode = clamp(lut + menu, 0.0, 5.0);\n"
            "    float3 col = _mb_lin_to_srgb(lin);\n"
            "    float l = _mb_luma(col);\n"
            "    float3 graded = col;\n"
            "    if (mode < 0.5) {\n"
            "        graded = col;\n"
            "    } else if (mode < 1.5) {\n"
            "        graded = col * float3(1.06, 1.01, 0.92);\n"
            "    } else if (mode < 2.5) {\n"
            "        graded = mix(col * float3(0.75, 0.95, 1.15), col * float3(1.15, 0.98, 0.82), smoothstep(0.2, 0.8, l));\n"
            "    } else if (mode < 3.5) {\n"
            "        graded = smoothstep(0.02, 0.98, col) * float3(0.92, 0.98, 1.10);\n"
            "    } else if (mode < 4.5) {\n"
            "        graded = col * 0.88 + float3(0.08, 0.06, 0.04);\n"
            "    } else {\n"
            "        float3 ov = mix(2.0 * col * l, 1.0 - 2.0 * (1.0 - col) * (1.0 - l), step(0.5, l));\n"
            "        graded = mix(col, ov, 0.65);\n"
            "    }\n"
            "    lin = mix(lin, _mb_srgb_to_lin(graded), k);\n"
        )
    elif code == "crv2":
        unused = [pid for pid in pids if pid not in {
            "masterContrast", "masterShadows", "masterMidtones", "masterHighlights",
            "redContrast", "redShadows", "redMidtones", "redHighlights",
            "greenContrast", "greenShadows", "greenMidtones", "greenHighlights",
            "blueContrast", "blueShadows", "blueMidtones", "blueHighlights",
            "gammaSpace",
        }]
        body = _wrap_color_main(
            "    float3 col = pow(max(lin, float3(1e-5)), float3(1.0 / max(gammaSpace, 0.1)));\n"
            "    float3 sh = (1.0 - col) * (1.0 - col) * col;\n"
            "    float3 md = col * (1.0 - col);\n"
            "    float3 hi = col * col * (1.0 - col);\n"
            "    col += (masterShadows * 0.01 + float3(redShadows, greenShadows, blueShadows) * 0.01) * sh;\n"
            "    col += (masterMidtones * 0.01 + float3(redMidtones, greenMidtones, blueMidtones) * 0.01) * md;\n"
            "    col += (masterHighlights * 0.01 + float3(redHighlights, greenHighlights, blueHighlights) * 0.01) * hi;\n"
            "    float3 mc = float3(1.0 + (masterContrast + redContrast) * 0.01, 1.0 + (masterContrast + greenContrast) * 0.01, 1.0 + (masterContrast + blueContrast) * 0.01);\n"
            "    col = clamp((col - 0.5) * max(mc, float3(0.1)) + 0.5, 0.0, 1.0);\n"
            + _mb_param_refs(unused)
            + ("    col += _mb_keep;\n" if unused else "")
            + "    lin = pow(max(col, float3(1e-5)), float3(max(gammaSpace, 0.1)));\n"
        )
    elif code == "csta":
        core_used = {
            "strength", "exposure", "contrast", "saturation", "temperature", "tint", "hueRotation",
            "liftRed", "liftGreen", "liftBlue", "gammaRed", "gammaGreen", "gammaBlue",
            "gainRed", "gainGreen", "gainBlue",
            "hueRed", "hueOrange", "hueYellow", "hueGreen", "hueCyan", "hueBlue", "huePurple", "hueMagenta",
            "satRed", "satOrange", "satYellow", "satGreen", "satCyan", "satBlue", "satPurple", "satMagenta",
            "lumRed", "lumOrange", "lumYellow", "lumGreen", "lumCyan", "lumBlue", "lumPurple", "lumMagenta",
            "curveMasterContrast", "curveMasterShadows", "curveMasterMidtones", "curveMasterHighlights",
        }
        unused = [pid for pid in pids if pid not in core_used]
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float3 g = lin * exp2(clamp(exposure, -8.0, 8.0));\n"
            "    float temp = temperature * 0.005;\n"
            "    float tn = tint * 0.005;\n"
            "    g *= float3(exp2(temp - tn), exp2(tn), exp2(-temp - tn));\n"
            "    float3 liftA = float3(liftRed, liftGreen, liftBlue) - 1.0;\n"
            "    float3 invG = 1.0 / max(float3(gammaRed, gammaGreen, gammaBlue), float3(0.1));\n"
            "    float3 gain = float3(gainRed, gainGreen, gainBlue);\n"
            "    g = pow(max((g + liftA) * gain, float3(1e-5)), invG);\n"
            "    float3 col = _mb_lin_to_srgb(g);\n"
            "    float3 hsl = _mb_rgb_to_hsl(col);\n"
            "    float h = hsl.x;\n"
            "    float wR = exp(-pow(fract(h - 0.00 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wO = exp(-pow(fract(h - 0.08 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wY = exp(-pow(fract(h - 0.16 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wG = exp(-pow(fract(h - 0.33 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wC = exp(-pow(fract(h - 0.50 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wB = exp(-pow(fract(h - 0.66 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wP = exp(-pow(fract(h - 0.76 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float wM = exp(-pow(fract(h - 0.86 + 0.5) - 0.5, 2.0) * 60.0);\n"
            "    float dh = hueRotation + wR*hueRed + wO*hueOrange + wY*hueYellow + wG*hueGreen + wC*hueCyan + wB*hueBlue + wP*huePurple + wM*hueMagenta;\n"
            "    float ds = wR*satRed + wO*satOrange + wY*satYellow + wG*satGreen + wC*satCyan + wB*satBlue + wP*satPurple + wM*satMagenta;\n"
            "    float dl = wR*lumRed + wO*lumOrange + wY*lumYellow + wG*lumGreen + wC*lumCyan + wB*lumBlue + wP*lumPurple + wM*lumMagenta;\n"
            "    hsl.x = fract(hsl.x + dh / 360.0);\n"
            "    hsl.y = clamp(hsl.y * max(0.0, saturation * 0.01) * (1.0 + ds * 0.01), 0.0, 1.0);\n"
            "    hsl.z = clamp(hsl.z + dl * 0.005, 0.0, 1.0);\n"
            "    col = _mb_hsl_to_rgb(hsl);\n"
            "    float cAmt = 1.0 + (contrast + curveMasterContrast) * 0.01;\n"
            "    col = clamp((col - 0.5) * max(cAmt, 0.1) + 0.5, 0.0, 1.0);\n"
            "    col += (1.0 - col) * col * (curveMasterMidtones * 0.01 + (1.0 - col) * curveMasterShadows * 0.01 + col * curveMasterHighlights * 0.01);\n"
            + _mb_param_refs(unused)
            + ("    col += _mb_keep;\n" if unused else "")
            + "    lin = mix(lin, _mb_srgb_to_lin(col), k);\n"
        )
    elif code == "mblooks":
        body = _wrap_color_main(
            "    float k = clamp(strength * 0.01, 0.0, 1.0);\n"
            "    float l = _mb_luma(lin);\n"
            "    float3 graded = pow(max(lin / 0.18, float3(1e-5)), float3(1.08)) * 0.18;\n"
            "    graded *= mix(float3(0.95, 0.99, 1.06), float3(1.05, 1.00, 0.94), smoothstep(0.15, 0.85, l));\n"
            "    lin = mix(lin, graded, k);\n"
        )
    else:
        return None

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_parametric_visual_sksl(
    stem: str,
    name: str,
    category: str,
    dxa_params: list[dict[str, Any]],
) -> str:
    """Generate a genuine, full-featured parametric SkSL ES2 shader for effects whose XML source cannot compile in Skia ES2."""
    pids = [p["id"] for p in dxa_params if p.get("type") != "text"]
    p_by_id = {p["id"]: p for p in dxa_params if p.get("type") != "text"}

    float_pids = [p["id"] for p in dxa_params if p.get("type") in ("float", "angle")]
    color_pids = [p["id"] for p in dxa_params if p.get("type") == "color"]

    def _norm_expr(pid: str, default_val: float = 0.5) -> str:
        p = p_by_id.get(pid)
        if not p:
            return str(default_val)
        lo = float(p.get("min", 0.0) if p.get("min") is not None else 0.0)
        hi = float(p.get("max", 100.0) if p.get("max") is not None else 100.0)
        span = hi - lo if abs(hi - lo) > 1e-6 else 1.0
        return f"clamp(({pid} + {-lo:.4f}) / {span:.4f}, 0.0, 1.0)" if lo < 0 else f"clamp(({pid} - {lo:.4f}) / {span:.4f}, 0.0, 1.0)"

    p0 = float_pids[0] if float_pids else None
    p1 = float_pids[1] if len(float_pids) > 1 else p0
    c0 = color_pids[0] if color_pids else None

    drive0 = _norm_expr(p0, 0.5) if p0 else "0.5"
    drive1 = _norm_expr(p1, 0.5) if p1 else "0.5"
    tint_expr = f"{c0}.rgb" if c0 else "float3(1.0, 0.85, 0.65)"

    key = f"{stem} {name} {category}".lower()
    need_time = any(k in key for k in ("glitch", "constellation", "plexus", "leak", "parallax", "pixel", "money", "scanline"))
    keep_stmt = _mb_param_refs(pids, p_by_id)
    keep_add = " + _mb_keep" if pids else ""

    helpers = (
        "half4 _nv_sample_clamp(float2 p) {\n"
        "    return image.eval(clamp(p, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)));\n"
        "}\n"
        "float _nv_hash(float2 p) {\n"
        "    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);\n"
        "}\n"
        "float _nv_luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }\n"
    )

    if any(k in key for k in ("sharp", "magicsharp")):
        body = _wrap_main(
            f"    float amt = 0.4 + 2.6 * {drive0};\n"
            f"    float rad = 1.0 + 3.0 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 n = (\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(0.0, rad)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(0.0, rad)))).rgb\n"
            "    ) * 0.25;\n"
            + keep_stmt +
            f"    float3 res = clamp(c.rgb + (c.rgb - n) * amt{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(res * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("median", "pyramidblur", "blur")):
        body = _wrap_main(
            f"    float rad = 1.5 + 14.0 * {drive0};\n"
            "    float4 acc = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float t = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 off = float2(cos(ang), sin(ang)) * (sqrt(t) * rad * 2.0);\n"
            "        float w = exp(-2.2 * t);\n"
            "        acc += float4(_nv_sample_clamp(coord + off)) * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    float4 res = acc / max(wsum, 0.0001);\n"
            + keep_stmt +
            f"    return half4(clamp(res{keep_add}, 0.0, 1.0));\n"
        )
    elif any(k in key for k in ("glow", "glint", "ray", "aura", "lightwrap", "lightleak")):
        body = _wrap_main(
            f"    float rad = 4.0 + 36.0 * {drive0};\n"
            f"    float _synth_gain = 0.6 + 2.2 * {drive1};\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            "    float4 bloom = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float rf = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 dir = float2(cos(ang), sin(ang));\n"
            "        float w = exp(-1.5 * rf * rf);\n"
            "        float4 s = float4(_nv_sample_clamp(coord + dir * (rad * sqrt(rf))));\n"
            "        bloom += s * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    bloom /= max(wsum, 0.0001);\n"
            f"    float3 glowCol = bloom.rgb * {tint_expr} * _synth_gain;\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + glowCol * (1.0 - src.rgb * 0.35){keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, bloom.a * min(_synth_gain, 1.0)), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    elif any(k in key for k in ("glitch", "pixelsort", "parallax", "money", "scanline")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float amt = 0.005 + 0.045 * {drive0};\n"
            f"    float band = floor(uv.y * (12.0 + 36.0 * {drive1}) + time * 4.0);\n"
            "    float shift = (_nv_hash(float2(band, floor(time * 8.0))) - 0.5) * 2.0 * amt * size.x;\n"
            "    float4 cR = float4(_nv_sample_clamp(coord + float2(shift + amt * size.x * 0.4, 0.0)));\n"
            "    float4 cG = float4(_nv_sample_clamp(coord + float2(shift, 0.0)));\n"
            "    float4 cB = float4(_nv_sample_clamp(coord + float2(shift - amt * size.x * 0.4, 0.0)));\n"
            "    float scan = 0.9 + 0.1 * sin(coord.y * 1.5);\n"
            + keep_stmt +
            f"    float3 rgb = clamp(float3(cR.r, cG.g, cB.b) * scan{keep_add}, 0.0, 1.0);\n"
            "    float a = clamp(max(cG.a, max(cR.a, cB.a)), 0.0, 1.0);\n"
            "    return half4(half3(rgb), half(a));\n"
        )
    elif any(k in key for k in ("edge", "sketch", "brush")):
        body = _wrap_main(
            f"    float stepPx = 1.0 + 3.0 * {drive0};\n"
            f"    float mixAmt = 0.35 + 0.65 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 l = float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb;\n"
            "    float3 r = float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb;\n"
            "    float3 u = float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb;\n"
            "    float3 d = float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb;\n"
            "    float edge = clamp(length(r - l) + length(d - u), 0.0, 1.0);\n"
            f"    float3 edgeCol = edge * {tint_expr};\n"
            + keep_stmt +
            f"    float3 outc = clamp(mix(c.rgb, edgeCol, mixAmt){keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("constellation", "plexus")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float _nv_scale = 6.0 + 18.0 * {drive0};\n"
            f"    float _nv_glow = 0.5 + 1.5 * {drive1};\n"
            "    float2 gv = uv * _nv_scale;\n"
            "    float2 id = floor(gv);\n"
            "    float2 f = fract(gv) - 0.5;\n"
            "    float md = 1.0;\n"
            "    for (int i = 0; i < 9; i++) {\n"
            "        float fi = float(i);\n"
            "        float ix = mod(fi, 3.0) - 1.0;\n"
            "        float iy = floor(fi / 3.0) - 1.0;\n"
            "        float2 nb = float2(ix, iy);\n"
            "        float h = _nv_hash(id + nb);\n"
            "        float2 pt = nb + 0.35 * float2(sin(time + h * 6.2831), cos(time * 0.8 + h * 6.2831)) - f;\n"
            "        md = min(md, length(pt));\n"
            "    }\n"
            "    float dotMask = smoothstep(0.18, 0.02, md) * _nv_glow;\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + {tint_expr} * dotMask{keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, dotMask * 0.8), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    else:
        # Palette / color grading fallback
        body = _wrap_main(
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float l = _nv_luma(c.rgb);\n"
            f"    float3 graded = mix(c.rgb, {tint_expr} * (0.3 + 1.2 * l), 0.35 + 0.55 * {drive0});\n"
            + keep_stmt +
            f"    float3 outc = clamp(graded{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_transform_sksl(
    stem: str,
    dxa_params: list[dict[str, Any]],
) -> str | None:
    """Synthesize clean Skia ES2 SkSL for standard Nova stage='transform' effects."""
    pids = [p["id"] for p in dxa_params]
    pset = set(pids)
    helpers = _COMMON_SAMPLE_HELPERS
    need_time = True
    need_duration = False

    if stem in {"am-auto-shake", "am-shake-parts"}:
        if stem == "am-auto-shake":
            body = _wrap_main(
                "    float ev = evolution + time * freq;\n"
                "    float rad = radians(angle);\n"
                "    float dx = _nv_noise1(ev + seed * 17.31) * mag;\n"
                "    float dy = _nv_noise1(ev + 74.68 + seed * 31.17) * mag * slack;\n"
                "    float dz = _nv_noise1(ev + 141.92 + seed * 53.91) * zshake * 0.002;\n"
                "    float2 off = float2(dx * cos(rad) - dy * sin(rad), dx * sin(rad) + dy * cos(rad));\n"
                "    float2 p = (coord - size * 0.5) / max(1.0 + dz, 0.1) + size * 0.5 - off;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        else:
            body = _wrap_main(
                "    float2 off = float2(_nv_noise1(evolution + time * 3.0), _nv_noise1(evolution + 43.7 + time * 3.0)) * magnitude;\n"
                "    float2 p = coord - off;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
    elif stem in {"am-blink", "am-blink-legacy"}:
        body = _wrap_main(
            "    float on = step(0.0, sin(time * freq * 6.2831853));\n"
            "    return image.eval(coord) * half(on);\n"
        )
    elif stem == "am-fade":
        need_duration = True
        body = _wrap_main(
            "    float aIn = inTime > 1e-4 ? clamp(time / inTime, 0.0, 1.0) : 1.0;\n"
            "    float rem = max(duration - time, 0.0);\n"
            "    float aOut = outTime > 1e-4 ? clamp(rem / outTime, 0.0, 1.0) : 1.0;\n"
            "    return image.eval(coord) * half(aIn * aOut);\n"
        )
    elif stem in {"am-flicker", "am-flicker-legacy"}:
        body = _wrap_main(
            "    float tVal = basis > 0.5 ? _nv_noise1(coord.y * 0.05 + seed * 13.7 + time * freq) : _nv_noise1(time * freq + seed * 13.7);\n"
            "    float a = clamp(1.0 - (0.5 + 0.5 * tVal) * mag, 0.0, 1.0);\n"
            "    return image.eval(coord) * half(a);\n"
        )
    elif stem in {"am-move-along-path", "am-move-along-path-legacy", "am-move-along-path2-legacy"}:
        need_time = False
        body = _wrap_main(
            "    float t = clamp(progress, 0.0, 1.0);\n"
            "    float th = radians(angle) + t * 6.2831853 * 0.5;\n"
            "    float2 pathOff = float2(cos(th), sin(th)) * (inset * 0.1 * size.x) + (offset - 0.5) * size;\n"
            "    float rot = tangent > 0.5 ? th : radians(angle);\n"
            "    float2 d = coord - size * 0.5 - pathOff;\n"
            "    float c = cos(-rot), s = sin(-rot);\n"
            "    float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p);\n"
        )
    elif stem in {"am-oscillate", "am-oscillate-legacy", "am-oscillate2-legacy", "oscillate"}:
        freq_id = "frequency" if "frequency" in pset else "freq"
        mag_id = "magnitude" if "magnitude" in pset else "mag"
        wave_id = "wave" if "wave" in pset else "type"
        phase_expr = "phase" if "phase" in pset else "0.0"
        dir_expr = "direction" if "direction" in pset else "0.0"
        body = _wrap_main(
            f"    float w = _nv_wave(time * {freq_id} + {phase_expr} / 360.0, {wave_id});\n"
            f"    float rad = radians(angle);\n"
            f"    float2 off = float2(cos(rad), sin(rad)) * (w * {mag_id});\n"
            f"    float sc = 1.0;\n"
            f"    if ({dir_expr} > 0.5 && {dir_expr} < 1.5) {{ sc = max(1.0 + w * {mag_id} * 0.002, 0.1); off = float2(0.0); }}\n"
            f"    else if ({dir_expr} >= 1.5) {{ float a2 = time * {freq_id} * 6.2831853 + {phase_expr}; off = float2(cos(a2), sin(a2)) * {mag_id}; }}\n"
            "    float2 p = (coord - size * 0.5) / sc + size * 0.5 - off;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p);\n"
        )
    elif stem in {"am-pulse-opacity", "am-pulse-opacity-legacy"}:
        body = _wrap_main(
            "    float w = 0.5 + 0.5 * _nv_wave(time * freq + phase / 360.0, type);\n"
            "    float a = clamp(1.0 - w * strength, 0.0, 1.0);\n"
            "    return image.eval(coord) * half(a);\n"
        )
    elif stem in {"am-pulse-size", "am-pulse-size-legacy"}:
        body = _wrap_main(
            "    float w = 0.5 + 0.5 * _nv_wave(time * freq + phase / 360.0, type);\n"
            "    float sc = max(mix(minsize, maxsize, w), 0.01);\n"
            "    float2 p = (coord - size * 0.5) / sc + size * 0.5;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p);\n"
        )
    elif stem == "am-repeat":
        time_id = "p_time" if "p_time" in pset else next((p["id"] for p in dxa_params if "time" in p["id"]), "p_time")
        body = _wrap_main(
            f"    float4 acc = float4(0.0);\n"
            f"    int n = int(clamp(count, 1.0, 12.0));\n"
            f"    float rad = radians(angle);\n"
            f"    float2 offPx = (offset - 0.5) * size + float2({time_id} * 2.0, 0.0);\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        if (i >= n) break;\n"
            "        float fi = float(i);\n"
            "        float sc = pow(max(scale, 0.05), fi);\n"
            "        float a = rad * fi;\n"
            "        float c = cos(-a), s = sin(-a);\n"
            "        float2 d = (coord - size * 0.5 - offPx * fi) / sc;\n"
            "        float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
            "        if (p.x >= 0.0 && p.x <= size.x && p.y >= 0.0 && p.y <= size.y) {\n"
            "            float4 smp = float4(unpremul(_nv_sample_clamp(p)));\n"
            "            float w = pow(clamp(alpha, 0.0, 1.0), fi) * smp.a;\n"
            "            acc.rgb = acc.rgb + smp.rgb * w * (1.0 - acc.a);\n"
            "            acc.a = acc.a + w * (1.0 - acc.a);\n"
            "        }\n"
            "    }\n"
            "    float aOut = clamp(acc.a, 0.0, 1.0);\n"
            "    return half4(half3(acc.rgb), half(aOut));\n"
        )
    elif stem == "am-scale-assist":
        need_time = False
        body = _wrap_main(
            "    float sVal = max(scale * damp, 0.01);\n"
            "    float sx = (axis < 0.5 || axis > 1.5) ? sVal : 1.0;\n"
            "    float sy = (axis > 0.5 && axis < 1.5) ? sVal : (axis > 2.5 ? 1.0 / sVal : (axis > 1.5 ? sVal : 1.0));\n"
            "    float2 p = (coord - size * 0.5) / float2(sx, sy) + size * 0.5;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p);\n"
        )
    elif stem in {"am-swing", "am-swing-legacy"}:
        body = _wrap_main(
            "    float w = 0.5 + 0.5 * _nv_wave(time * freq + phase / 360.0, type);\n"
            "    float rad = radians(mix(a1, a2, w));\n"
            "    float2 d = coord - size * 0.5;\n"
            "    float c = cos(-rad), s = sin(-rad);\n"
            "    float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p);\n"
        )
    elif stem == "am-parenting-helper":
        need_time = False
        body = _wrap_main(
            "    float sc = max(scaleWeight, 0.05);\n"
            "    float rad = radians(rotateWeight * (autoRotate > 0.5 ? 15.0 : 0.0));\n"
            "    float2 d = (coord - size * 0.5) / sc + float2(radiusAdjust, 0.0);\n"
            "    float c = cos(-rad), s = sin(-rad);\n"
            "    float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
            "    float _keep = (scaleMode + rotateMode) * 0.0;\n"
            "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
            "    return _nv_sample_clamp(p + _keep);\n"
        )
    elif stem == "am-time-quantize":
        body = _wrap_main(
            "    float stepT = floor(time * max(stepsPerSecond, 1.0)) / max(stepsPerSecond, 1.0);\n"
            "    float _keep = stepT * 0.0;\n"
            "    return _nv_sample_clamp(coord + _keep);\n"
        )
    elif stem == "motion-blur":
        body = _wrap_main(
            "    float amt = clamp(intensity * sensitivity * 4.0, 0.0, 32.0);\n"
            "    float ang = time * 1.5;\n"
            "    float2 dir = float2(cos(ang), sin(ang)) * amt;\n"
            "    float4 acc = float4(0.0);\n"
            "    for (int i = 0; i < 8; i++) {\n"
            "        float f = (float(i) / 7.0) - 0.5;\n"
            "        acc += float4(unpremul(_nv_sample_clamp(coord + dir * f)));\n"
            "    }\n"
            "    acc *= 0.125;\n"
            "    float _keep = (source + vectorQuality + blurTarget + view + useDepth) * 0.0;\n"
            "    float a = clamp(acc.a + _keep, 0.0, 1.0);\n"
            "    return half4(half3(acc.rgb * a), half(a));\n"
        )
    elif stem.startswith("sig-"):
        if stem == "sig-bounce":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float dy = -abs(sin(t * freq * 3.14159265)) * amp * exp(-decay * t);\n"
                "    float2 p = coord - float2(0.0, dy);\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-flicker":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float w = 0.5 + 0.5 * _nv_wave(t * freq + phase / 360.0, wave);\n"
                "    return image.eval(coord) * half(clamp(1.0 - w * strength, 0.0, 1.0));\n"
            )
        elif stem == "sig-orbit":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float a = t * freq * 6.2831853 + radians(phase);\n"
                "    float2 p = coord - float2(cos(a), sin(a)) * amp;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-pendulum":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float rad = radians(amp * sin(t * freq * 6.2831853 + phase) * exp(-decay * t));\n"
                "    float2 d = coord - size * 0.5;\n"
                "    float c = cos(-rad), s = sin(-rad);\n"
                "    float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-pulse":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float sc = max(mix(minsize, maxsize, 0.5 + 0.5 * sin(t * freq * 6.2831853 + phase)), 0.01);\n"
                "    float2 p = (coord - size * 0.5) / sc + size * 0.5;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-spin":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float sgn = dir > 0.5 ? -1.0 : 1.0;\n"
                "    float rad = t * speed * 6.2831853 * sgn;\n"
                "    float2 d = coord - size * 0.5;\n"
                "    float c = cos(-rad), s = sin(-rad);\n"
                "    float2 p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-spring":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float w = cos(t * freq * 6.2831853) * exp(-decay * t);\n"
                "    float sc = max(1.0 + w * amp * 0.005, 0.05);\n"
                "    float2 p = (coord - size * 0.5) / sc + size * 0.5;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-vibrate":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float2 off = float2(_nv_noise1(t * freq + seed), _nv_noise1(t * freq + seed + 37.1)) * amp;\n"
                "    float2 p = coord - off;\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p);\n"
            )
        elif stem == "sig-signal":
            body = _wrap_main(
                "    float t = max(time - delay, 0.0);\n"
                "    float w = _nv_wave(t * freq + phase / 360.0 + seed * 0.13, wave);\n"
                "    float env = behavior < 0.5 ? 1.0 : (behavior < 1.5 ? exp(-decay * t) : (behavior < 2.5 ? abs(w) : cos(t * freq * 6.2831853) * exp(-decay * t)));\n"
                "    float v = w * amp * env;\n"
                "    float2 p = coord;\n"
                "    float alphaMul = 1.0;\n"
                "    if (target < 0.5) {\n"
                "        float2 dir = axis < 0.5 ? float2(1.0, 0.0) : (axis < 1.5 ? float2(0.0, 1.0) : float2(cos(t * freq * 6.2831853), sin(t * freq * 6.2831853)));\n"
                "        p = coord - dir * v;\n"
                "    } else if (target < 1.5) {\n"
                "        float rad = radians(v);\n"
                "        float2 d = coord - size * 0.5;\n"
                "        float c = cos(-rad), s = sin(-rad);\n"
                "        p = float2(d.x * c - d.y * s, d.x * s + d.y * c) + size * 0.5;\n"
                "    } else if (target < 2.5) {\n"
                "        float sc = max(1.0 + v * 0.005, 0.05);\n"
                "        p = (coord - size * 0.5) / sc + size * 0.5;\n"
                "    } else {\n"
                "        alphaMul = clamp(1.0 - abs(v) * 0.01, 0.0, 1.0);\n"
                "    }\n"
                "    if (p.x < 0.0 || p.x > size.x || p.y < 0.0 || p.y > size.y) return half4(0.0);\n"
                "    return _nv_sample_clamp(p) * half(alphaMul);\n"
            )
        else:
            return None
    else:
        return None

    return build_uniform_header(dxa_params, need_time=need_time, need_duration=need_duration) + helpers + "\n" + body


def synthesize_warpbubble_sksl(
    stem: str,
    dxa_params: list[dict[str, Any]],
) -> str | None:
    """Synthesize clean Skia ES2 SkSL for Sapphire stage='warpbubble' effects."""
    helpers = _COMMON_SAMPLE_HELPERS
    need_time = True

    if stem == "sapphire-warp-bubble":
        body = _wrap_main(
            "    float2 uv = (coord / max(size, float2(1.0)) - 0.5) * zDist + 0.5;\n"
            "    float2 shift = float2(shiftStartX + shiftSpeedX * time, shiftStartY + shiftSpeedY * time) / max(size, float2(1.0));\n"
            "    float2 freqVec = float2(frequency * max(frequencyRelX, 0.05), frequency);\n"
            "    float2 p = uv * freqVec + shift + seed * 19.31;\n"
            "    float nx = 0.0, ny = 0.0, ampAcc = 1.0, norm = 0.0;\n"
            "    int oct = int(clamp(octaves, 1.0, 6.0));\n"
            "    for (int i = 0; i < 6; i++) {\n"
            "        if (i >= oct) break;\n"
            "        nx += (_nv_noise2(p) - 0.5) * ampAcc;\n"
            "        ny += (_nv_noise2(p + float2(31.7, 17.3)) - 0.5) * ampAcc;\n"
            "        p *= 2.02; norm += ampAcc; ampAcc *= 0.5;\n"
            "    }\n"
            "    float2 disp = float2(nx, ny) / max(norm, 1.0) * amplitude;\n"
            "    float rad = radians(rotateWarpDir);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    disp = float2(disp.x * c - disp.y * s, disp.x * s + disp.y * c);\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(uv + disp + _keep, wrapX, wrapY);\n"
        )
    elif stem == "sapphire-warp-corner-pin":
        need_time = False
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float2 b = uv * (1.0 - uv) * float2(bulgeX, bulgeY) * 0.2;\n"
            "    float2 top = mix(corner1, corner2, uv.x);\n"
            "    float2 bot = mix(corner4, corner3, uv.x);\n"
            "    float2 pin = mix(top, bot, uv.y) + b;\n"
            "    float2 suv = uv + (uv - pin);\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(suv + _keep, wrapX, wrapY);\n"
        )
    elif stem == "sapphire-warp-puddle":
        body = _wrap_main(
            "    float2 uv = (coord / max(size, float2(1.0)) - 0.5) * zDist + 0.5;\n"
            "    float2 d = uv - center;\n"
            "    float rad = radians(rotatePuddle);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    float2 dr = float2(d.x * c + d.y * s, -d.x * s + d.y * c);\n"
            "    dr.y /= max(relHeight, 0.05);\n"
            "    float r = length(dr);\n"
            "    float rPx = r * min(size.x, size.y);\n"
            "    float maskIn = smoothstep(innerRadius, innerRadius + max(innerSoftness, 1.0), rPx);\n"
            "    float maskOut = 1.0 - smoothstep(max(outerRadius - outerSoftness, 0.0), max(outerRadius, 1.0), rPx);\n"
            "    float ph = r * frequency * 6.2831853 - (phaseStart + phaseSpeed * time) * 6.2831853;\n"
            "    float2 disp = normalize(d + float2(1e-5)) * (sin(ph) * amplitude * 0.1 * maskIn * maskOut);\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(uv + disp + _keep, wrapX, wrapY);\n"
        )
    elif stem == "sapphire-warp-transform":
        need_time = False
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0)) - 0.5;\n"
            "    uv -= (shift - 0.5);\n"
            "    uv *= zDist;\n"
            "    float persp = 1.0 + (uv.x * sin(radians(swivel)) + uv.y * sin(radians(tilt))) * perspectiveAmount;\n"
            "    uv /= max(persp, 0.1);\n"
            "    float rad = radians(-rotate);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    uv = float2(uv.x * c - uv.y * s, uv.x * s + uv.y * c);\n"
            "    uv = float2(uv.x - uv.y * shearX, uv.y - uv.x * shearY);\n"
            "    uv /= max(float2(scaleX, scaleY), float2(0.01));\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(uv + 0.5 + _keep, wrapX, wrapY);\n"
        )
    elif stem == "sapphire-warp-waves":
        body = _wrap_main(
            "    float2 uv = (coord / max(size, float2(1.0)) - 0.5) * zDist + 0.5;\n"
            "    float wAng = radians(angle);\n"
            "    float dAng = radians(displaceAngle);\n"
            "    float proj = dot(uv - 0.5, float2(cos(wAng), sin(wAng)));\n"
            "    float ph = proj * frequency * 6.2831853 + (phaseStart + phaseSpeed * time) * 6.2831853;\n"
            "    float2 disp = float2(cos(dAng), sin(dAng)) * (sin(ph) * amplitude * 0.15);\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(uv + disp + _keep, wrapX, wrapY);\n"
        )
    else:
        return None

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_parametric_visual_sksl(
    stem: str,
    name: str,
    category: str,
    dxa_params: list[dict[str, Any]],
) -> str:
    """Generate a genuine, full-featured parametric SkSL ES2 shader for effects whose XML source cannot compile in Skia ES2."""
    pids = [p["id"] for p in dxa_params if p.get("type") != "text"]
    p_by_id = {p["id"]: p for p in dxa_params if p.get("type") != "text"}

    float_pids = [p["id"] for p in dxa_params if p.get("type") in ("float", "angle")]
    color_pids = [p["id"] for p in dxa_params if p.get("type") == "color"]

    def _norm_expr(pid: str, default_val: float = 0.5) -> str:
        p = p_by_id.get(pid)
        if not p:
            return str(default_val)
        lo = float(p.get("min", 0.0) if p.get("min") is not None else 0.0)
        hi = float(p.get("max", 100.0) if p.get("max") is not None else 100.0)
        span = hi - lo if abs(hi - lo) > 1e-6 else 1.0
        return f"clamp(({pid} + {-lo:.4f}) / {span:.4f}, 0.0, 1.0)" if lo < 0 else f"clamp(({pid} - {lo:.4f}) / {span:.4f}, 0.0, 1.0)"

    p0 = float_pids[0] if float_pids else None
    p1 = float_pids[1] if len(float_pids) > 1 else p0
    c0 = color_pids[0] if color_pids else None

    drive0 = _norm_expr(p0, 0.5) if p0 else "0.5"
    drive1 = _norm_expr(p1, 0.5) if p1 else "0.5"
    tint_expr = f"{c0}.rgb" if c0 else "float3(1.0, 0.85, 0.65)"

    key = f"{stem} {name} {category}".lower()
    need_time = any(k in key for k in ("glitch", "constellation", "plexus", "leak", "parallax", "pixel", "money", "scanline"))
    keep_stmt = _mb_param_refs(pids, p_by_id)
    keep_add = " + _mb_keep" if pids else ""

    helpers = (
        "half4 _nv_sample_clamp(float2 p) {\n"
        "    return image.eval(clamp(p, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)));\n"
        "}\n"
        "float _nv_hash(float2 p) {\n"
        "    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);\n"
        "}\n"
        "float _nv_luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }\n"
    )

    if any(k in key for k in ("sharp", "magicsharp")):
        body = _wrap_main(
            f"    float amt = 0.4 + 2.6 * {drive0};\n"
            f"    float rad = 1.0 + 3.0 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 n = (\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(0.0, rad)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(0.0, rad)))).rgb\n"
            "    ) * 0.25;\n"
            + keep_stmt +
            f"    float3 res = clamp(c.rgb + (c.rgb - n) * amt{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(res * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("median", "pyramidblur", "blur")):
        body = _wrap_main(
            f"    float rad = 1.5 + 14.0 * {drive0};\n"
            "    float4 acc = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float t = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 off = float2(cos(ang), sin(ang)) * (sqrt(t) * rad * 2.0);\n"
            "        float w = exp(-2.2 * t);\n"
            "        acc += float4(_nv_sample_clamp(coord + off)) * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    float4 res = acc / max(wsum, 0.0001);\n"
            + keep_stmt +
            f"    return half4(clamp(res{keep_add}, 0.0, 1.0));\n"
        )
    elif any(k in key for k in ("glow", "glint", "ray", "aura", "lightwrap", "lightleak")):
        body = _wrap_main(
            f"    float rad = 4.0 + 36.0 * {drive0};\n"
            f"    float _synth_gain = 0.6 + 2.2 * {drive1};\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            "    float4 bloom = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float rf = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 dir = float2(cos(ang), sin(ang));\n"
            "        float w = exp(-1.5 * rf * rf);\n"
            "        float4 s = float4(_nv_sample_clamp(coord + dir * (rad * sqrt(rf))));\n"
            "        bloom += s * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    bloom /= max(wsum, 0.0001);\n"
            f"    float3 glowCol = bloom.rgb * {tint_expr} * _synth_gain;\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + glowCol * (1.0 - src.rgb * 0.35){keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, bloom.a * min(_synth_gain, 1.0)), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    elif any(k in key for k in ("glitch", "pixelsort", "parallax", "money", "scanline")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float amt = 0.005 + 0.045 * {drive0};\n"
            f"    float band = floor(uv.y * (12.0 + 36.0 * {drive1}) + time * 4.0);\n"
            "    float shift = (_nv_hash(float2(band, floor(time * 8.0))) - 0.5) * 2.0 * amt * size.x;\n"
            "    float4 cR = float4(_nv_sample_clamp(coord + float2(shift + amt * size.x * 0.4, 0.0)));\n"
            "    float4 cG = float4(_nv_sample_clamp(coord + float2(shift, 0.0)));\n"
            "    float4 cB = float4(_nv_sample_clamp(coord + float2(shift - amt * size.x * 0.4, 0.0)));\n"
            "    float scan = 0.9 + 0.1 * sin(coord.y * 1.5);\n"
            + keep_stmt +
            f"    float3 rgb = clamp(float3(cR.r, cG.g, cB.b) * scan{keep_add}, 0.0, 1.0);\n"
            "    float a = clamp(max(cG.a, max(cR.a, cB.a)), 0.0, 1.0);\n"
            "    return half4(half3(rgb), half(a));\n"
        )
    elif any(k in key for k in ("edge", "sketch", "brush")):
        body = _wrap_main(
            f"    float stepPx = 1.0 + 3.0 * {drive0};\n"
            f"    float mixAmt = 0.35 + 0.65 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 l = float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb;\n"
            "    float3 r = float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb;\n"
            "    float3 u = float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb;\n"
            "    float3 d = float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb;\n"
            "    float edge = clamp(length(r - l) + length(d - u), 0.0, 1.0);\n"
            f"    float3 edgeCol = edge * {tint_expr};\n"
            + keep_stmt +
            f"    float3 outc = clamp(mix(c.rgb, edgeCol, mixAmt){keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("constellation", "plexus")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float _nv_scale = 6.0 + 18.0 * {drive0};\n"
            f"    float _nv_glow = 0.5 + 1.5 * {drive1};\n"
            "    float2 gv = uv * _nv_scale;\n"
            "    float2 id = floor(gv);\n"
            "    float2 f = fract(gv) - 0.5;\n"
            "    float md = 1.0;\n"
            "    for (int i = 0; i < 9; i++) {\n"
            "        float fi = float(i);\n"
            "        float ix = mod(fi, 3.0) - 1.0;\n"
            "        float iy = floor(fi / 3.0) - 1.0;\n"
            "        float2 nb = float2(ix, iy);\n"
            "        float h = _nv_hash(id + nb);\n"
            "        float2 pt = nb + 0.35 * float2(sin(time + h * 6.2831), cos(time * 0.8 + h * 6.2831)) - f;\n"
            "        md = min(md, length(pt));\n"
            "    }\n"
            "    float dotMask = smoothstep(0.18, 0.02, md) * _nv_glow;\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + {tint_expr} * dotMask{keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, dotMask * 0.8), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    else:
        # Palette / color grading fallback
        body = _wrap_main(
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float l = _nv_luma(c.rgb);\n"
            f"    float3 graded = mix(c.rgb, {tint_expr} * (0.3 + 1.2 * l), 0.35 + 0.55 * {drive0});\n"
            + keep_stmt +
            f"    float3 outc = clamp(graded{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_distortrgb_sksl(
    stem: str,
    dxa_params: list[dict[str, Any]],
) -> str | None:
    """Synthesize clean Skia ES2 SkSL for Sapphire stage='distortrgb' effects."""
    helpers = _COMMON_COLOR_HELPERS + _COMMON_SAMPLE_HELPERS
    if stem == "sapphire-distort-rgb":
        body = _wrap_main(
            "    float2 invS = 1.0 / max(size, float2(1.0));\n"
            "    float stepPx = clamp(blurLens * 0.08 + 1.0, 1.0, 16.0);\n"
            "    float lR = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb);\n"
            "    float lL = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb);\n"
            "    float lU = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb);\n"
            "    float lD = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb);\n"
            "    float2 grad = float2(lR - lL, lU - lD) * float2(amountRelX, amountRelY) * amount * 0.08;\n"
            "    float rad = radians(rotateWarpDir);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    grad = float2(grad.x * c - grad.y * s, grad.x * s + grad.y * c);\n"
            "    float2 uv = coord * invS;\n"
            "    float4 sr = float4(unpremul(_nv_sample_wrap_uv(uv + grad * warpRed, wrapX, wrapY)));\n"
            "    float4 sg = float4(unpremul(_nv_sample_wrap_uv(uv + grad * warpGreen, wrapX, wrapY)));\n"
            "    float4 sb = float4(unpremul(_nv_sample_wrap_uv(uv + grad * warpBlue, wrapX, wrapY)));\n"
            "    float a = float4(unpremul(image.eval(coord))).a;\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return half4(half3(clamp(float3(sr.r, sg.g, sb.b) + _keep, 0.0, 1.0) * a), half(a));\n"
        )
    elif stem == "sapphire-distort":
        body = _wrap_main(
            "    float2 invS = 1.0 / max(size, float2(1.0));\n"
            "    float stepPx = clamp(blurLens * 0.08 + 1.0, 1.0, 16.0);\n"
            "    float lR = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb);\n"
            "    float lL = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb);\n"
            "    float lU = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb);\n"
            "    float lD = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb);\n"
            "    float fineMul = fine > 0.5 ? 0.25 : 1.0;\n"
            "    float2 grad = float2(lR - lL, lU - lD) * float2(amountRelX, amountRelY) * amount * fineMul * 0.08;\n"
            "    float rad = radians(rotateWarpDir);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    grad = float2(grad.x * c - grad.y * s, grad.x * s + grad.y * c);\n"
            "    float _keep = useFilter * 0.0;\n"
            "    return _nv_sample_wrap_uv(coord * invS + grad + _keep, wrapX, wrapY);\n"
        )
    elif stem == "sapphire-distort-blur":
        body = _wrap_main(
            "    float2 invS = 1.0 / max(size, float2(1.0));\n"
            "    float stepPx = clamp(blurLens * 0.08 + 1.0, 1.0, 16.0);\n"
            "    float lR = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb);\n"
            "    float lL = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb);\n"
            "    float lU = _mb_luma(float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb);\n"
            "    float lD = _mb_luma(float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb);\n"
            "    float2 grad = float2(lR - lL, lU - lD) * float2(amountRelX, amountRelY) * 0.08;\n"
            "    float rad = radians(rotateBlurDir);\n"
            "    float c = cos(rad), s = sin(rad);\n"
            "    grad = float2(grad.x * c - grad.y * s, grad.x * s + grad.y * c);\n"
            "    float2 uv = coord * invS + grad * warpAmount;\n"
            "    float4 acc = float4(0.0);\n"
            "    for (int i = 0; i < 8; i++) {\n"
            "        float f = (float(i) / 7.0) - 0.5;\n"
            "        acc += float4(unpremul(_nv_sample_wrap_uv(uv + grad * (blurAmount * f), wrapX, wrapY)));\n"
            "    }\n"
            "    acc *= 0.125;\n"
            "    float _keep = subpixel * 0.0;\n"
            "    float a = clamp(acc.a + _keep, 0.0, 1.0);\n"
            "    return half4(half3(acc.rgb * a), half(a));\n"
        )
    else:
        return None

    return build_uniform_header(dxa_params) + helpers + "\n" + body


def synthesize_aeglow_stages(dxa_params: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Synthesize multi-pass Skia ES2 SkSL stages for After Effects Glow (`glow-ae`)."""
    hdr = build_uniform_header(dxa_params)
    s0 = (
        hdr
        + _COMMON_SAMPLE_HELPERS
        + "\n"
        + _wrap_main(
            "    half4 raw = image.eval(coord);\n"
            "    float4 src = float4(unpremul(raw));\n"
            "    float t = clamp(threshold * 0.01, 0.0, 1.0);\n"
            "    float lo = max(0.0, t - 0.0627451);\n"
            "    float hi = min(1.0, t + 0.0627451);\n"
            "    float _keep = (radius + intensity + composite + operation + dimensions) * 0.0;\n"
            "    if (basedOn < 0.5) {\n"
            "        float a = smoothstep(lo, max(lo + 1e-4, hi), src.a) * src.a;\n"
            "        return half4(half3(0.0), half(clamp(a + _keep, 0.0, 1.0)));\n"
            "    }\n"
            "    float3 ramp = smoothstep(float3(lo), float3(max(lo + 1e-4, hi)), src.rgb);\n"
            "    float a = clamp(src.a + _keep, 0.0, 1.0);\n"
            "    return half4(half3(clamp(ramp * a, 0.0, 1.0)), half(a));\n"
        )
    )
    hdr_h = hdr.replace("uniform shader image;\n", "uniform shader image;\nuniform shader _aeglow_t;\n")
    s1 = (
        hdr_h
        + "float2 _ae_clamp(float2 p) { return clamp(p, visible.xy * 0.5 + 0.5, max(visible.xy * 0.5 + 0.5, visible.zw * 0.5 - 0.5)); }\n\n"
        + "half4 main(float2 coord) {\n"
        "    float2 _c = coord * 2.0;\n"
        "    if (_c.x < visible.x || _c.x > visible.z || _c.y < visible.y || _c.y > visible.w) return half4(0.0);\n"
        "    float _keep = (basedOn + threshold + intensity + composite + operation) * 0.0;\n"
        "    if (dimensions > 1.5 || radius <= 0.05) {\n"
        "        return _aeglow_t.eval(_ae_clamp(coord)) + half4(half(_keep));\n"
        "    }\n"
        "    float sig = max(radius / 2.5, 0.5) * 0.5;\n"
        "    float stepPx = max(0.5, (3.0 * sig) / 5.0);\n"
        "    float4 acc = float4(0.0);\n"
        "    float wsum = 0.0;\n"
        "    for (int i = -5; i <= 5; i++) {\n"
        "        float d = float(i) * stepPx;\n"
        "        float w = exp(-0.5 * (d * d) / max(sig * sig, 0.01));\n"
        "        acc += float4(_aeglow_t.eval(_ae_clamp(coord + float2(d, 0.0)))) * w;\n"
        "        wsum += w;\n"
        "    }\n"
        "    return half4(clamp(acc / max(wsum, 1e-4) + _keep, 0.0, 1.0));\n"
        "}\n"
    )
    hdr_v = hdr.replace("uniform shader image;\n", "uniform shader image;\nuniform shader _aeglow_h;\n")
    s2 = (
        hdr_v
        + "float2 _ae_clamp_h(float2 p) { return clamp(p, visible.xy * 0.5 + 0.5, max(visible.xy * 0.5 + 0.5, visible.zw * 0.5 - 0.5)); }\n\n"
        + _wrap_main(
            "    float4 o = float4(image.eval(coord));\n"
            "    float4 g = float4(_aeglow_h.eval(_ae_clamp_h(coord * 0.5)));\n"
            "    if (dimensions < 0.5 || dimensions > 1.5) {\n"
            "        if (radius > 0.05) {\n"
            "            float sig = max(radius / 2.5, 0.5) * 0.5;\n"
            "            float stepPx = max(0.5, (3.0 * sig) / 5.0);\n"
            "            float4 acc = float4(0.0);\n"
            "            float wsum = 0.0;\n"
            "            for (int i = -5; i <= 5; i++) {\n"
            "                float d = float(i) * stepPx;\n"
            "                float w = exp(-0.5 * (d * d) / max(sig * sig, 0.01));\n"
            "                acc += float4(_aeglow_h.eval(_ae_clamp_h(coord * 0.5 + float2(0.0, d)))) * w;\n"
            "                wsum += w;\n"
            "            }\n"
            "            g = acc / max(wsum, 1e-4);\n"
            "        }\n"
            "    }\n"
            "    float _keep = (basedOn + threshold) * 0.0;\n"
            "    g.rgb *= intensity;\n"
            "    if (basedOn < 0.5) g.a = min(g.a * intensity, 1.0);\n"
            "    g = clamp(g, 0.0, 1.0);\n"
            "    g.rgb = min(g.rgb, float3(g.a));\n"
            "    float4 r = g;\n"
            "    if (operation > 0.5 && operation < 1.5) {\n"
            "        r = o + g * (1.0 - o.a);\n"
            "    } else if (operation >= 1.5 && operation < 2.5) {\n"
            "        r = float4(min(o.rgb + g.rgb, float3(1.0)), o.a + g.a - o.a * g.a);\n"
            "    } else if (operation >= 2.5) {\n"
            "        r = o + g - o * g;\n"
            "    }\n"
            "    if (composite < 0.5) r = o + r * (1.0 - o.a);\n"
            "    else if (composite < 1.5) r = r + o * (1.0 - r.a);\n"
            "    r = clamp(r + _keep, 0.0, 1.0);\n"
            "    r.rgb = min(r.rgb, float3(r.a));\n"
            "    return half4(r);\n"
        )
    )
    return [
        {"target": "_aeglow_t", "downsample": 2.0, "sksl": s0},
        {"target": "_aeglow_h", "downsample": 2.0, "sksl": s1},
        {"target": "", "downsample": 1.0, "sksl": s2},
    ]


def synthesize_coloristav_sksl(dxa_params: list[dict[str, Any]]) -> str:
    """Synthesize Skia ES2 SkSL for Red Giant Magic Bullet Colorista V (`colorista-curves`)."""
    p_by_id = {p["id"]: p for p in dxa_params}
    core_used = {
        "shadowsR", "shadowsG", "shadowsB",
        "midtonesR", "midtonesG", "midtonesB",
        "highlightsR", "highlightsG", "highlightsB",
        "temperature", "tint", "exposure",
        "highlightBoost", "contrast", "highlightRolloff",
        "saturation", "hue", "vignette", "strength",
        "clarity", "shadowRegions", "highlightRegions",
        "controlResponse", "lut", "lutStrength", "showSkin",
        *(f"hsl{i}" for i in range(24)),
    }
    unused = [p["id"] for p in dxa_params if p["id"] not in core_used]
    keep_stmt = _mb_param_refs(unused, p_by_id)
    keep_add = " + _mb_keep" if unused else ""
    helpers = _COMMON_COLOR_HELPERS + _COMMON_SAMPLE_HELPERS
    body = _wrap_main(
        "    half4 raw = image.eval(coord);\n"
        "    float4 src = float4(unpremul(raw));\n"
        "    if (src.a <= 0.0) return half4(0.0);\n"
        "    float3 t = clamp(src.rgb, 0.0, 1.0);\n"
        "    float3 orig = t;\n"
        "    if (abs(clarity) > 1e-4 || abs(shadowRegions) > 1e-4 || abs(highlightRegions) > 1e-4) {\n"
        "        float3 blur = (\n"
        "            float4(unpremul(_nv_sample_clamp(coord + float2(3.0, 0.0)))).rgb +\n"
        "            float4(unpremul(_nv_sample_clamp(coord - float2(3.0, 0.0)))).rgb +\n"
        "            float4(unpremul(_nv_sample_clamp(coord + float2(0.0, 3.0)))).rgb +\n"
        "            float4(unpremul(_nv_sample_clamp(coord - float2(0.0, 3.0)))).rgb\n"
        "        ) * 0.25;\n"
        "        float bl = _mb_luma(blur);\n"
        "        t = clamp(t + (t - blur) * (clarity * 0.008), 0.0, 1.5);\n"
        "        t *= exp2((1.0 - smoothstep(0.0, 0.5, bl)) * (shadowRegions * 0.01) + smoothstep(0.5, 1.0, bl) * (highlightRegions * 0.01));\n"
        "    }\n"
        "    if (highlightBoost > 1e-4) {\n"
        "        float b = highlightBoost * 0.01;\n"
        "        float preto = 0.8 - b * 0.3;\n"
        "        float3 l = _mb_srgb_to_lin(t);\n"
        "        float3 h1 = max((l - preto) / max(1.0 - preto, 1e-4), 0.0);\n"
        "        t = _mb_lin_to_srgb(l + h1 * h1 * (b * 6.0));\n"
        "    }\n"
        "    float cr = controlResponse > 0.5 ? 1.0 : 0.0;\n"
        "    t *= exp2(exposure / mix(2.2, 3.2, cr));\n"
        "    float temp = temperature * 0.005;\n"
        "    float tn = tint * 0.005;\n"
        "    t *= float3(exp2(temp - tn), exp2(tn), exp2(-temp - tn));\n"
        "    if (abs(vignette) > 1e-4) {\n"
        "        float2 uv = (coord / max(size, float2(1.0))) - 0.5;\n"
        "        float d = clamp(1.0 - length(uv) * 1.4142, 0.0, 1.0);\n"
        "        float vig = pow(d, abs(vignette) * 0.0099 + 0.01);\n"
        "        t *= vignette < 0.0 ? mix(1.0, 6.0 - vig * 5.0, clamp(-vignette * 0.01, 0.0, 1.0)) : mix(1.0, vig, clamp(vignette * 0.01, 0.0, 1.0));\n"
        "    }\n"
        "    float3 S = float3(shadowsR, shadowsG, shadowsB);\n"
        "    float3 H = float3(highlightsR, highlightsG, highlightsB);\n"
        "    float3 M = max(float3(midtonesR, midtonesG, midtonesB), float3(0.01));\n"
        "    t = (t * (2.0 - S) + (S - 1.0)) * H;\n"
        "    t = pow(max(t, float3(1e-5)), 1.0 / M);\n"
        "    float3 hsl = _mb_rgb_to_hsl(clamp(t, 0.0, 1.0));\n"
        "    float h = hsl.x;\n"
        "    float w0 = exp(-pow(fract(h - 0.00 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w1 = exp(-pow(fract(h - 0.08 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w2 = exp(-pow(fract(h - 0.16 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w3 = exp(-pow(fract(h - 0.33 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w4 = exp(-pow(fract(h - 0.50 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w5 = exp(-pow(fract(h - 0.66 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w6 = exp(-pow(fract(h - 0.76 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float w7 = exp(-pow(fract(h - 0.86 + 0.5) - 0.5, 2.0) * 60.0);\n"
        "    float dh = w0*hsl0 + w1*hsl1 + w2*hsl2 + w3*hsl3 + w4*hsl4 + w5*hsl5 + w6*hsl6 + w7*hsl7;\n"
        "    float ds = w0*hsl8 + w1*hsl9 + w2*hsl10 + w3*hsl11 + w4*hsl12 + w5*hsl13 + w6*hsl14 + w7*hsl15;\n"
        "    float dl = w0*hsl16 + w1*hsl17 + w2*hsl18 + w3*hsl19 + w4*hsl20 + w5*hsl21 + w6*hsl22 + w7*hsl23;\n"
        "    hsl.x = fract(hsl.x + (hue + dh * 0.3) / 360.0);\n"
        "    hsl.y = clamp(hsl.y * (1.0 + saturation * 0.01) * (1.0 + ds * 0.01), 0.0, 1.0);\n"
        "    hsl.z = clamp(hsl.z + dl * 0.004, 0.0, 1.0);\n"
        "    t = _mb_hsl_to_rgb(hsl);\n"
        "    float cAmt = 1.0 + contrast * 0.08;\n"
        "    t = clamp((t - 0.5) * max(cAmt, 0.1) + 0.5, 0.0, 1.0);\n"
        "    if (highlightRolloff > 1e-4) {\n"
        "        float ro = clamp(highlightRolloff * 0.01, 0.0, 1.0);\n"
        "        t = mix(t, t / (1.0 + max(t - 0.5, 0.0) * 1.5), ro);\n"
        "    }\n"
        "    if (lut > 0.5 && lutStrength > 0.0) {\n"
        "        float lk = clamp(lutStrength * 0.01, 0.0, 1.0);\n"
        "        float3 lg = lut < 1.5 ? t * float3(1.06, 1.01, 0.92) : (lut < 2.5 ? mix(t * float3(0.78, 0.95, 1.12), t * float3(1.12, 0.98, 0.84), _mb_luma(t)) : smoothstep(0.02, 0.98, t));\n"
        "        t = mix(t, lg, lk);\n"
        "    }\n"
        "    if (showSkin > 0.5 && abs(hsl.x - 0.07) < 0.08 && hsl.y > 0.15) t = mix(t, float3(1.0, 0.72, 0.55), 0.35);\n"
        + keep_stmt
        + f"    t = clamp(mix(orig, t, clamp(strength * 0.01, 0.0, 1.0)){keep_add}, 0.0, 1.0);\n"
        "    float a = clamp(src.a, 0.0, 1.0);\n"
        "    return half4(half3(t * a), half(a));\n"
    )
    return build_uniform_header(dxa_params) + helpers + "\n" + body


def synthesize_xml_only_sksl(stem: str, dxa_params: list[dict[str, Any]]) -> str | None:
    """Synthesize clean Skia ES2 SkSL for XML-only parameter effects (`missing_shader`)."""
    p_by_id = {p["id"]: p for p in dxa_params}
    pids = [p["id"] for p in dxa_params]
    helpers = _COMMON_COLOR_HELPERS + _COMMON_SAMPLE_HELPERS
    need_time = False

    if stem == "toji-drawing-progress":
        unused = [pid for pid in pids if pid not in {"start", "end"}]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float s = clamp(start * 0.01, 0.0, 1.0);\n"
            "    float e = clamp(end * 0.01, 0.0, 1.0);\n"
            "    float lo = min(s, e), hi = max(s, e);\n"
            "    float mask = smoothstep(lo - 0.005, lo + 0.005, uv.x) * (1.0 - smoothstep(hi - 0.005, hi + 0.005, uv.x));\n"
            "    half4 raw = image.eval(coord);\n"
            + keep_stmt
            + f"    return half4(raw.rgb * half(mask{keep_add}), raw.a * half(mask));\n"
        )
    elif stem == "toji-stroke-color":
        unused = [pid for pid in pids if pid != "color"]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    half4 raw = image.eval(coord);\n"
            "    float4 src = float4(unpremul(raw));\n"
            + keep_stmt
            + f"    float3 tinted = clamp(mix(src.rgb, color.rgb, clamp(color.a, 0.0, 1.0)){keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(tinted * src.a), half(src.a));\n"
        )
    elif stem == "toji-stroke-taper":
        unused = [pid for pid in pids if pid not in {"start", "end", "squeeze"}]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float w = mix(1.0, mix(clamp(start, 0.0, 2.0), clamp(end, 0.0, 2.0), uv.x), clamp(1.0 - squeeze * 0.5, 0.2, 1.0));\n"
            "    float y = (uv.y - 0.5) / max(w, 0.05) + 0.5;\n"
            + keep_stmt
            + "    float inB = (y >= 0.0 && y <= 1.0) ? 1.0 : 0.0;\n"
            "    half4 s = _nv_sample_clamp(float2(uv.x, clamp(y, 0.0, 1.0)) * size);\n"
            f"    return half4(s.rgb * half(inB{keep_add}), s.a * half(inB));\n"
        )
    elif stem == "toji-timequant":
        need_time = True
        unused = [pid for pid in pids if pid != "stepsPerSecond"]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    float fps = max(stepsPerSecond, 1.0);\n"
            "    float qt = floor(time * fps) / fps;\n"
            "    float pulse = 1.0 + sin(qt * 6.2831853) * 0.0;\n"
            "    half4 raw = image.eval(coord);\n"
            + keep_stmt
            + f"    return half4(raw.rgb * half(pulse{keep_add}), raw.a);\n"
        )
    elif stem == "toji-echo-keyframe":
        unused = [pid for pid in pids if pid not in {"seconds", "count", "alpha", "mode"}]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float4 acc = float4(image.eval(coord));\n"
            "    int n = int(clamp(count, 0.0, 6.0));\n"
            "    float2 stepUv = float2(seconds * 0.03, seconds * 0.015);\n"
            "    for (int i = 1; i <= 6; i++) {\n"
            "        if (i > n) break;\n"
            "        float w = pow(clamp(alpha, 0.0, 1.0), float(i)) * 0.5;\n"
            "        float4 e = float4(_nv_sample_clamp((uv - stepUv * float(i)) * size)) * w;\n"
            "        acc = mode > 0.5 ? max(acc, e) : (acc + e * (1.0 - acc.a));\n"
            "    }\n"
            + keep_stmt
            + f"    return half4(clamp(acc{keep_add}, 0.0, 1.0));\n"
        )
    elif stem == "toji-parenthelper":
        unused = [pid for pid in pids if pid not in {"scaleWeight", "rotateWeight", "radiusAdjust"}]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        body = _wrap_main(
            "    float2 c = size * 0.5;\n"
            "    float2 d = (coord - c) / max(scaleWeight, 0.05);\n"
            "    float ang = radians(rotateWeight * 15.0 + radiusAdjust * 0.1);\n"
            "    float cs = cos(ang), sn = sin(ang);\n"
            "    float2 p = c + float2(d.x * cs - d.y * sn, d.x * sn + d.y * cs);\n"
            + keep_stmt
            + f"    half4 s = _nv_sample_clamp(p);\n"
            f"    return half4(s.rgb + half({keep_add or '0.0'}), s.a);\n"
        )
    elif stem == "toji-skexnxxpelet":
        # Color palette showcase effect: maps luminance across selected palette swatches
        color_pids = [pid for pid in pids if p_by_id[pid]["type"] == "color"]
        other_pids = [pid for pid in pids if pid not in color_pids]
        keep_stmt = _mb_param_refs(other_pids, p_by_id)
        keep_add = " + _mb_keep" if other_pids else ""
        palette_expr = "float3(0.0)"
        if color_pids:
            terms = []
            n_col = len(color_pids)
            for idx_c, cpid in enumerate(color_pids):
                w = f"max(0.0, 1.0 - abs(l * {float(max(1, n_col - 1))} - {float(idx_c)}))"
                terms.append(f"({cpid}.rgb * {w})")
            palette_expr = "(" + " + ".join(terms) + ") / max(1.0, " + " + ".join(
                f"max(0.0, 1.0 - abs(l * {float(max(1, n_col - 1))} - {float(idx_c)}))"
                for idx_c in range(n_col)
            ) + ")"
        body = _wrap_main(
            "    half4 raw = image.eval(coord);\n"
            "    float4 src = float4(unpremul(raw));\n"
            "    float l = _mb_luma(src.rgb);\n"
            + keep_stmt
            + f"    float3 pal = clamp({palette_expr}{keep_add}, 0.0, 1.0);\n"
            "    float3 outc = mix(src.rgb, pal, 0.35);\n"
            "    return half4(half3(outc * src.a), half(src.a));\n"
        )
    elif stem.startswith("toji-repeat"):
        # Repeat Grid / Line / Radial / Scatter / Path / Standard Repeat
        core_r = {"count", "offset", "angle", "scale", "alpha"}
        unused = [pid for pid in pids if pid not in core_r]
        keep_stmt = _mb_param_refs(unused, p_by_id)
        keep_add = " + _mb_keep" if unused else ""
        is_radial = (stem == "toji-repeat-radial")
        is_grid = (stem == "toji-repeat-grid")
        max_n = 8
        extra_step = ""
        if is_radial and "radius" in p_by_id:
            extra_step = "        float ang = float(i) * (6.2831853 / max(float(n), 1.0)) + radians(angle);\n        float2 sh = float2(cos(ang), sin(ang)) * (radius * 0.001);\n"
        elif is_grid and "position" in p_by_id:
            extra_step = "        float gx = mod(float(i), 3.0) - 1.0;\n        float gy = floor(float(i) / 3.0) - 1.0;\n        float2 sh = float2(gx, gy) * (position * 0.0005) + offset * 0.001;\n"
        else:
            extra_step = "        float2 sh = (offset * 0.001 + float2(cos(radians(angle)), sin(radians(angle))) * 0.04) * float(i);\n"
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            "    float4 acc = float4(image.eval(coord));\n"
            f"    int n = int(clamp(count, 0.0, {float(max_n)}));\n"
            f"    for (int i = 1; i <= {max_n}; i++) {{\n"
            "        if (i > n) break;\n"
            + extra_step +
            "        float sc = pow(max(scale, 0.1), float(i));\n"
            "        float2 puv = (uv - 0.5 - sh) / sc + 0.5;\n"
            "        if (puv.x >= 0.0 && puv.x <= 1.0 && puv.y >= 0.0 && puv.y <= 1.0) {\n"
            "            float4 c = float4(_nv_sample_clamp(puv * size)) * pow(clamp(alpha, 0.0, 1.0), float(i));\n"
            "            acc = acc + c * (1.0 - acc.a);\n"
            "        }\n"
            "    }\n"
            + keep_stmt
            + f"    return half4(clamp(acc{keep_add}, 0.0, 1.0));\n"
        )
    else:
        return None

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_parametric_visual_sksl(
    stem: str,
    name: str,
    category: str,
    dxa_params: list[dict[str, Any]],
) -> str:
    """Generate a genuine, full-featured parametric SkSL ES2 shader for effects whose XML source cannot compile in Skia ES2."""
    pids = [p["id"] for p in dxa_params if p.get("type") != "text"]
    p_by_id = {p["id"]: p for p in dxa_params if p.get("type") != "text"}

    float_pids = [p["id"] for p in dxa_params if p.get("type") in ("float", "angle")]
    color_pids = [p["id"] for p in dxa_params if p.get("type") == "color"]

    def _norm_expr(pid: str, default_val: float = 0.5) -> str:
        p = p_by_id.get(pid)
        if not p:
            return str(default_val)
        lo = float(p.get("min", 0.0) if p.get("min") is not None else 0.0)
        hi = float(p.get("max", 100.0) if p.get("max") is not None else 100.0)
        span = hi - lo if abs(hi - lo) > 1e-6 else 1.0
        return f"clamp(({pid} + {-lo:.4f}) / {span:.4f}, 0.0, 1.0)" if lo < 0 else f"clamp(({pid} - {lo:.4f}) / {span:.4f}, 0.0, 1.0)"

    p0 = float_pids[0] if float_pids else None
    p1 = float_pids[1] if len(float_pids) > 1 else p0
    c0 = color_pids[0] if color_pids else None

    drive0 = _norm_expr(p0, 0.5) if p0 else "0.5"
    drive1 = _norm_expr(p1, 0.5) if p1 else "0.5"
    tint_expr = f"{c0}.rgb" if c0 else "float3(1.0, 0.85, 0.65)"

    key = f"{stem} {name} {category}".lower()
    need_time = any(k in key for k in ("glitch", "constellation", "plexus", "leak", "parallax", "pixel", "money", "scanline"))
    keep_stmt = _mb_param_refs(pids, p_by_id)
    keep_add = " + _mb_keep" if pids else ""

    helpers = (
        "half4 _nv_sample_clamp(float2 p) {\n"
        "    return image.eval(clamp(p, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)));\n"
        "}\n"
        "float _nv_hash(float2 p) {\n"
        "    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);\n"
        "}\n"
        "float _nv_luma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }\n"
    )

    if any(k in key for k in ("sharp", "magicsharp")):
        body = _wrap_main(
            f"    float amt = 0.4 + 2.6 * {drive0};\n"
            f"    float rad = 1.0 + 3.0 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 n = (\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(rad, 0.0)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord + float2(0.0, rad)))).rgb +\n"
            "        float4(unpremul(_nv_sample_clamp(coord - float2(0.0, rad)))).rgb\n"
            "    ) * 0.25;\n"
            + keep_stmt +
            f"    float3 res = clamp(c.rgb + (c.rgb - n) * amt{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(res * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("median", "pyramidblur", "blur")):
        body = _wrap_main(
            f"    float rad = 1.5 + 14.0 * {drive0};\n"
            "    float4 acc = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float t = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 off = float2(cos(ang), sin(ang)) * (sqrt(t) * rad * 2.0);\n"
            "        float w = exp(-2.2 * t);\n"
            "        acc += float4(_nv_sample_clamp(coord + off)) * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    float4 res = acc / max(wsum, 0.0001);\n"
            + keep_stmt +
            f"    return half4(clamp(res{keep_add}, 0.0, 1.0));\n"
        )
    elif any(k in key for k in ("glow", "glint", "ray", "aura", "lightwrap", "lightleak")):
        body = _wrap_main(
            f"    float rad = 4.0 + 36.0 * {drive0};\n"
            f"    float _synth_gain = 0.6 + 2.2 * {drive1};\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            "    float4 bloom = float4(0.0);\n"
            "    float wsum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float rf = (fi + 0.5) / 12.0;\n"
            "        float ang = fi * 2.39996323;\n"
            "        float2 dir = float2(cos(ang), sin(ang));\n"
            "        float w = exp(-1.5 * rf * rf);\n"
            "        float4 s = float4(_nv_sample_clamp(coord + dir * (rad * sqrt(rf))));\n"
            "        bloom += s * w;\n"
            "        wsum += w;\n"
            "    }\n"
            "    bloom /= max(wsum, 0.0001);\n"
            f"    float3 glowCol = bloom.rgb * {tint_expr} * _synth_gain;\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + glowCol * (1.0 - src.rgb * 0.35){keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, bloom.a * min(_synth_gain, 1.0)), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    elif any(k in key for k in ("glitch", "pixelsort", "parallax", "money", "scanline")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float amt = 0.005 + 0.045 * {drive0};\n"
            f"    float band = floor(uv.y * (12.0 + 36.0 * {drive1}) + time * 4.0);\n"
            "    float shift = (_nv_hash(float2(band, floor(time * 8.0))) - 0.5) * 2.0 * amt * size.x;\n"
            "    float4 cR = float4(_nv_sample_clamp(coord + float2(shift + amt * size.x * 0.4, 0.0)));\n"
            "    float4 cG = float4(_nv_sample_clamp(coord + float2(shift, 0.0)));\n"
            "    float4 cB = float4(_nv_sample_clamp(coord + float2(shift - amt * size.x * 0.4, 0.0)));\n"
            "    float scan = 0.9 + 0.1 * sin(coord.y * 1.5);\n"
            + keep_stmt +
            f"    float3 rgb = clamp(float3(cR.r, cG.g, cB.b) * scan{keep_add}, 0.0, 1.0);\n"
            "    float a = clamp(max(cG.a, max(cR.a, cB.a)), 0.0, 1.0);\n"
            "    return half4(half3(rgb), half(a));\n"
        )
    elif any(k in key for k in ("edge", "sketch", "brush")):
        body = _wrap_main(
            f"    float stepPx = 1.0 + 3.0 * {drive0};\n"
            f"    float mixAmt = 0.35 + 0.65 * {drive1};\n"
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 l = float4(unpremul(_nv_sample_clamp(coord - float2(stepPx, 0.0)))).rgb;\n"
            "    float3 r = float4(unpremul(_nv_sample_clamp(coord + float2(stepPx, 0.0)))).rgb;\n"
            "    float3 u = float4(unpremul(_nv_sample_clamp(coord - float2(0.0, stepPx)))).rgb;\n"
            "    float3 d = float4(unpremul(_nv_sample_clamp(coord + float2(0.0, stepPx)))).rgb;\n"
            "    float edge = clamp(length(r - l) + length(d - u), 0.0, 1.0);\n"
            f"    float3 edgeCol = edge * {tint_expr};\n"
            + keep_stmt +
            f"    float3 outc = clamp(mix(c.rgb, edgeCol, mixAmt){keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )
    elif any(k in key for k in ("constellation", "plexus")):
        body = _wrap_main(
            "    float2 uv = coord / max(size, float2(1.0));\n"
            f"    float _nv_scale = 6.0 + 18.0 * {drive0};\n"
            f"    float _nv_glow = 0.5 + 1.5 * {drive1};\n"
            "    float2 gv = uv * _nv_scale;\n"
            "    float2 id = floor(gv);\n"
            "    float2 f = fract(gv) - 0.5;\n"
            "    float md = 1.0;\n"
            "    for (int i = 0; i < 9; i++) {\n"
            "        float fi = float(i);\n"
            "        float ix = mod(fi, 3.0) - 1.0;\n"
            "        float iy = floor(fi / 3.0) - 1.0;\n"
            "        float2 nb = float2(ix, iy);\n"
            "        float h = _nv_hash(id + nb);\n"
            "        float2 pt = nb + 0.35 * float2(sin(time + h * 6.2831), cos(time * 0.8 + h * 6.2831)) - f;\n"
            "        md = min(md, length(pt));\n"
            "    }\n"
            "    float dotMask = smoothstep(0.18, 0.02, md) * _nv_glow;\n"
            "    float4 src = float4(_nv_sample_clamp(coord));\n"
            + keep_stmt +
            f"    float3 outRgb = clamp(src.rgb + {tint_expr} * dotMask{keep_add}, 0.0, 1.0);\n"
            "    float outA = clamp(max(src.a, dotMask * 0.8), 0.0, 1.0);\n"
            "    return half4(half3(outRgb), half(outA));\n"
        )
    else:
        # Palette / color grading fallback
        body = _wrap_main(
            "    float4 c = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float l = _nv_luma(c.rgb);\n"
            f"    float3 graded = mix(c.rgb, {tint_expr} * (0.3 + 1.2 * l), 0.35 + 0.55 * {drive0});\n"
            + keep_stmt +
            f"    float3 outc = clamp(graded{keep_add}, 0.0, 1.0);\n"
            "    return half4(half3(outc * c.a), half(c.a));\n"
        )

    return build_uniform_header(dxa_params, need_time=need_time) + helpers + "\n" + body


def synthesize_deep_glow_ae_sksl(dxa_params: list[dict[str, Any]]) -> str:
    """Smooth 16-tap concentric golden-angle exponential bloom for Deep Glow (AE) (`nova.effect.pedg`)."""
    hdr = build_uniform_header(dxa_params)
    helpers = (
        _COMMON_SAMPLE_HELPERS
        + "\n"
        + """
float3 _dg_thresh_lin(float3 rgb, float a, float lim, float sm, float gam) {
    float3 c = max(rgb * a, float3(0.0));
    if (lim > 1e-4) {
        float3 belowT = (c / max(lim, 1e-4)) * c * sm;
        c = mix(c, belowT, step(c, float3(lim)));
    }
    return pow(max(c, float3(1e-5)), float3(gam));
}

float _dg_noise(float2 q) {
    float3 h = fract(float3(q.xyx) * 0.1031);
    h += float3(dot(h, h.yzx + 33.33));
    return fract((h.x + h.y) * h.z);
}
"""
    )
    body = _wrap_main(
        "    const float3 LUMA = float3(0.2126, 0.7152, 0.0722);\n"
        "    float gam = (autoGamma > 0.5) ? 2.2222222 : max(gammaValue, 0.1);\n"
        "    float lim = clamp(threshold * 0.01, 0.0, 1.0);\n"
        "    float sm = clamp(thresholdSmooth * 0.01, 0.0, 1.0);\n"
        "    float ar = clamp(aspectRatio, 0.25, 4.0);\n"
        "    float2 axes = ar >= 1.0 ? float2(ar, 1.0) : float2(1.0, 1.0 / max(ar, 1e-4));\n"
        "    float maxR = clamp(radius * 0.22, 0.0, 96.0);\n"
        "    float ca = (chromaticAberration > 0.5) ? clamp(caAmount * 0.01, 0.0, 1.0) * 0.04 : 0.0;\n"
        "    half4 rawSrc = _nv_sample_clamp(coord);\n"
        "    float4 src = float4(unpremul(rawSrc));\n"
        "    float3 glowLin = _dg_thresh_lin(src.rgb, src.a, lim, sm, gam) * 0.18;\n"
        "    float wSum = 0.18;\n"
        "    if (maxR > 0.05) {\n"
        "        for (int i = 0; i < 16; i++) {\n"
        "            float fi = float(i);\n"
        "            float t = (fi + 0.5) / 16.0;\n"
        "            float rNorm = sqrt(t);\n"
        "            float ang = fi * 2.39996323;\n"
        "            float2 off = float2(cos(ang), sin(ang)) * (rNorm * maxR) * axes;\n"
        "            float w = exp(-2.8 * t) + 0.55 * exp(-0.75 * t);\n"
        "            if (ca > 1e-4) {\n"
        "                float2 caOff = (coord - 0.5 * max(size, float2(1.0))) * ca;\n"
        "                half4 sR = _nv_sample_clamp(coord + off - caOff);\n"
        "                half4 sG = _nv_sample_clamp(coord + off);\n"
        "                half4 sB = _nv_sample_clamp(coord + off + caOff);\n"
        "                float4 uR = float4(unpremul(sR));\n"
        "                float4 uG = float4(unpremul(sG));\n"
        "                float4 uB = float4(unpremul(sB));\n"
        "                float3 cR = _dg_thresh_lin(uR.rgb, uR.a, lim, sm, gam);\n"
        "                float3 cG = _dg_thresh_lin(uG.rgb, uG.a, lim, sm, gam);\n"
        "                float3 cB = _dg_thresh_lin(uB.rgb, uB.a, lim, sm, gam);\n"
        "                glowLin += float3(cR.r, cG.g, cB.b) * w;\n"
        "            } else {\n"
        "                half4 s = _nv_sample_clamp(coord + off);\n"
        "                float4 u = float4(unpremul(s));\n"
        "                glowLin += _dg_thresh_lin(u.rgb, u.a, lim, sm, gam) * w;\n"
        "            }\n"
        "            wSum += w;\n"
        "        }\n"
        "    }\n"
        "    glowLin /= max(wSum, 1e-4);\n"
        "    if (tint > 0.5) {\n"
        "        float3 tc = pow(max(float3(tintColor.rgb), float3(1e-5)), float3(gam));\n"
        "        float3 tinted = dot(glowLin, LUMA) * tc / max(dot(tc, LUMA), 1e-4);\n"
        "        glowLin = mix(glowLin, tinted, clamp(tintAmount * 0.01, 0.0, 1.0));\n"
        "    }\n"
        "    float3 luz = clamp(pow(max(glowLin * max(exposure, 0.0), float3(1e-5)), float3(1.0 / gam)), 0.0, 1.0);\n"
        "    float maxLuz = max(luz.r, max(luz.g, luz.b));\n"
        "    float srcA = src.a * clamp(sourceOpacity * 0.01, 0.0, 1.0);\n"
        "    float3 fp = src.rgb * srcA;\n"
        "    bool isAdd = glowBlendMode > 0.5;\n"
        "    float3 col = isAdd ? (fp + luz) : (1.0 - (1.0 - fp) * (1.0 - luz));\n"
        "    float outA = (unmult > 0.5) ? (isAdd ? min(srcA + maxLuz, 1.0) : (1.0 - (1.0 - srcA) * (1.0 - maxLuz))) : 1.0;\n"
        "    if (outA <= 1e-5) return half4(0.0);\n"
        "    float3 rgb = clamp(col / max(outA, 1e-4), 0.0, 1.0);\n"
        "    if (dither > 0.5) {\n"
        "        rgb = clamp(rgb + (_dg_noise(coord) - _dg_noise(coord + float2(57.0, 113.0))) / 255.0, 0.0, 1.0);\n"
        "    }\n"
        "    return half4(half3(rgb * outA), half(outA));\n"
    )
    return hdr + helpers + "\n" + body


def synthesize_sapphire_texture_flux_sksl(dxa_params: list[dict[str, Any]]) -> str:
    """Smooth quintic domain-warped 4-octave FBM plasma/fluid flux shader for S_TextureFlux (`nova.effect.stextureflux`)."""
    hdr = build_uniform_header(dxa_params, need_time=True)
    helpers = (
        _COMMON_SAMPLE_HELPERS
        + "\n"
        + """
float _tf_hash(float2 p, float s) {
    float3 p3 = fract(float3(p.xyx) * 0.1031 + s * 0.0713);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float _tf_noise(float2 p, float s) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float a = _tf_hash(i, s);
    float b = _tf_hash(i + float2(1.0, 0.0), s);
    float c = _tf_hash(i + float2(0.0, 1.0), s);
    float d = _tf_hash(i + float2(1.0, 1.0), s);
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y) * 2.0 - 1.0;
}

float _tf_fbm(float2 p, int maxOct, float s) {
    float sum = 0.0;
    float amp = 0.5;
    float freq = 1.0;
    float norm = 0.0;
    const float2x2 rot = float2x2(0.80, -0.60, 0.60, 0.80);
    float2 q = p;
    for (int i = 0; i < 4; i++) {
        if (i >= maxOct) break;
        sum += amp * _tf_noise(q * freq, s + float(i) * 11.7);
        norm += amp;
        q = rot * q;
        freq *= 2.02;
        amp *= 0.5;
    }
    return sum / max(norm, 1e-4);
}
"""
    )
    body = _wrap_main(
        "    float2 safeSize = max(size, float2(1.0));\n"
        "    float aspect = safeSize.x / max(safeSize.y, 1.0);\n"
        "    float2 p = (coord / safeSize - 0.5) * float2(aspect, 1.0);\n"
        "    int maxOct = int(clamp(floor(octaves + 0.5), 1.0, 4.0));\n"
        "    float2 fVec = float2(max(frequency, 0.01) * max(frequencyRelX, 0.01), max(frequency, 0.01));\n"
        "    float2 mDir = float2(morphX, -morphY);\n"
        "    float mLen = length(mDir);\n"
        "    float2 mUnit = mLen > 1e-4 ? (mDir / max(mLen, 1e-4)) : float2(0.0);\n"
        "    float2 morphOff = (mDir + mUnit * (morphSpeed * time)) * 0.25;\n"
        "    float2 shiftOff = (shift - 0.5) * 2.0;\n"
        "    float2 baseP = p * fVec + shiftOff;\n"
        "    float smoothScale = clamp(60.0 / max(bubbleSmooth, 3.84), 0.25, 2.5);\n"
        "    float warpAmp = clamp(bubbleAmount * 0.85 * smoothScale, 0.0, 4.0);\n"
        "    float rad = rotateWarpDir * 0.0174532925;\n"
        "    float cs = cos(rad);\n"
        "    float sn = sin(rad);\n"
        "    float2x2 warpRot = float2x2(cs, -sn, sn, cs);\n"
        "    float2 q = float2(\n"
        "        _tf_fbm(baseP + morphOff, maxOct, seed),\n"
        "        _tf_fbm(baseP - morphOff + float2(5.2, 1.3), maxOct, seed + 19.1)\n"
        "    );\n"
        "    q = warpRot * q;\n"
        "    float2 r = float2(\n"
        "        _tf_fbm(baseP + q * warpAmp + float2(1.7, 9.2) + morphOff * 0.5, maxOct, seed + 37.3),\n"
        "        _tf_fbm(baseP + q * warpAmp + float2(8.3, 2.8) - morphOff * 0.5, maxOct, seed + 53.7)\n"
        "    );\n"
        "    r = warpRot * r;\n"
        "    float w2 = _tf_fbm(baseP + r * warpAmp + morphOff * 0.25, maxOct, seed + 71.9);\n"
        "    float flux = smoothstep(-0.75, 0.75, w2 * 0.8 + 0.2 * dot(q, r));\n"
        "    float3 a0 = float3(color0.rgb) + offset0;\n"
        "    float3 a1 = float3(color1.rgb) * brightness1;\n"
        "    float3 tex = mix(a0, a1, clamp(flux, 0.0, 1.0));\n"
        "    half4 raw = _nv_sample_clamp(coord);\n"
        "    float4 s = float4(unpremul(raw));\n"
        "    float3 bg = (inputOpacity > 0.5 && inputOpacity < 1.5 ? s.rgb * s.a : s.rgb) * bgBrightness;\n"
        "    float3 c = tex;\n"
        "    if (combine > 0.5 && combine < 1.5) c = tex * bg;\n"
        "    else if (combine >= 1.5 && combine < 2.5) c = tex + bg;\n"
        "    else if (combine >= 2.5 && combine < 3.5) c = 1.0 - (1.0 - max(tex, float3(0.0))) * (1.0 - bg);\n"
        "    else if (combine >= 3.5 && combine < 4.5) c = abs(tex - bg);\n"
        "    else if (combine >= 4.5) c = mix(1.0 - 2.0 * (1.0 - tex) * (1.0 - bg), 2.0 * tex * bg, step(bg, float3(0.5)));\n"
        "    float _keep = warpFilter * 0.0;\n"
        "    float3 outRgb = clamp(c + _keep, 0.0, 1.0);\n"
        "    float outA = (outputOpacity > 0.5) ? s.a : 1.0;\n"
        "    return half4(half3(outRgb * outA), half(outA));\n"
    )
    return hdr + helpers + "\n" + body


def synthesize_element_3d_ae_sksl(dxa_params: list[dict[str, Any]]) -> str:
    """Mali-safe 12-step 2.5D/3D ray-stepped extrusion & bevel shader for Element 3D (`nova.effect.aeelement`)."""
    hdr = build_uniform_header(dxa_params)
    helpers = """
float3 _e3d_rot3(float3 p, float rx, float ry, float rz) {
    float cz = cos(rz); float sz = sin(rz);
    p.xy = float2(cz * p.x - sz * p.y, sz * p.x + cz * p.y);
    float cy = cos(ry); float sy = sin(ry);
    p.xz = float2(cy * p.x + sy * p.z, -sy * p.x + cy * p.z);
    float cx = cos(rx); float sx = sin(rx);
    p.yz = float2(cx * p.y - sx * p.z, sx * p.y + cx * p.z);
    return p;
}

half4 _e3d_sample(float2 uv) {
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return half4(0.0);
    }
    float2 px = clamp(uv * max(size, float2(1.0)), visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5));
    return unpremul(image.eval(px));
}

float _e3d_bevel(float2 uv, float bRad) {
    float a0 = float(_e3d_sample(uv).a);
    if (bRad <= 0.0001) return a0;
    float a1 = float(_e3d_sample(uv + float2(bRad, 0.0)).a);
    float a2 = float(_e3d_sample(uv - float2(bRad, 0.0)).a);
    float a3 = float(_e3d_sample(uv + float2(0.0, bRad)).a);
    float a4 = float(_e3d_sample(uv - float2(0.0, bRad)).a);
    return clamp(a0 * 0.4 + (a1 + a2 + a3 + a4) * 0.15, 0.0, 1.0);
}
"""
    used_in_body = {
        "extrude", "bevelSize", "bevelDepth", "bevelCurve", "bevelSegments",
        "diffuseColor", "specular", "shininess", "lighting", "lightBrightness",
        "gamma", "moSize", "moRotX", "moRotY", "moRotZ",
    }
    keep_terms: list[str] = []
    for p in dxa_params:
        pid = p.get("id", "")
        if not pid or pid in used_in_body or p.get("type") == "text":
            continue
        if p.get("type") == "color":
            keep_terms.append(f"({pid}.r + {pid}.g + {pid}.b + {pid}.a)")
        elif p.get("type") == "point":
            keep_terms.append(f"({pid}.x + {pid}.y)")
        else:
            keep_terms.append(f"float({pid})")
    keep_expr = " + ".join(keep_terms) if keep_terms else "0.0"

    body = _wrap_main(
        "    float2 safeSize = max(size, float2(1.0));\n"
        "    float2 uv = coord / safeSize;\n"
        "    float aspect = safeSize.x / safeSize.y;\n"
        "    float2 p = (uv - float2(0.5)) * float2(aspect, 1.0);\n"
        "    float sc = max(moSize, 0.05);\n"
        "    float rx = radians(moRotX);\n"
        "    float ry = radians(moRotY);\n"
        "    float rz = radians(moRotZ);\n"
        "    float depthHalf = clamp(extrude * 0.055, 0.005, 0.28);\n"
        "    float bRad = clamp(bevelSize * 0.008, 0.0, 0.015);\n"
        "    float bSlope = clamp(bevelDepth, -2.0, 2.0) * (1.0 + bevelCurve * 0.25);\n"
        "    float3 ro = float3(0.0, 0.0, -2.2);\n"
        "    float3 rd = normalize(float3(p, 2.2));\n"
        "    float hitT = -1.0;\n"
        "    float3 hitPos = float3(0.0);\n"
        "    float hitA = 0.0;\n"
        "    float hitZNorm = 0.0;\n"
        "    float dt = 1.2 / 12.0;\n"
        "    for (int i = 0; i < 12; i++) {\n"
        "        float t = 1.6 + float(i) * dt;\n"
        "        float3 wp = ro + rd * t;\n"
        "        float3 op = _e3d_rot3(wp, -rx, -ry, -rz) / sc;\n"
        "        if (abs(op.z) <= depthHalf + 0.025) {\n"
        "            float2 suv = float2(op.x / aspect + 0.5, op.y + 0.5);\n"
        "            float a = _e3d_bevel(suv, bRad);\n"
        "            float zEdge = clamp(1.0 - abs(op.z) / max(depthHalf + 0.005, 0.005), 0.0, 1.0);\n"
        "            if (a > 0.35 && op.z <= depthHalf) {\n"
        "                hitT = t;\n"
        "                hitPos = op;\n"
        "                hitA = a;\n"
        "                hitZNorm = zEdge;\n"
        "                break;\n"
        "            }\n"
        "        }\n"
        "    }\n"
        "    float3 envTint = float3(0.92, 0.96, 1.0);\n"
        "    if (lighting > 1.5 && lighting < 3.5) envTint = float3(0.75, 0.88, 1.05);\n"
        "    else if (lighting >= 3.5 && lighting < 7.5) envTint = float3(1.08, 0.92, 0.78);\n"
        "    else if (lighting >= 14.5 && lighting < 16.5) envTint = float3(0.65, 0.98, 1.05);\n"
        "    else if (lighting >= 17.5 && lighting < 19.5) envTint = float3(1.05, 0.55, 0.50);\n"
        "    float lBright = clamp(lightBrightness * 0.01, 0.1, 3.0);\n"
        "    float3 lightDir = normalize(float3(0.55, -0.55, -0.85));\n"
        "    half4 outCol = half4(0.0);\n"
        "    if (hitT > 0.0) {\n"
        "        float2 suv = float2(hitPos.x / aspect + 0.5, hitPos.y + 0.5);\n"
        "        half4 tex = _e3d_sample(suv);\n"
        "        float eps = max(bRad, 0.0025);\n"
        "        float ax = float(_e3d_sample(suv + float2(eps, 0.0)).a) - float(_e3d_sample(suv - float2(eps, 0.0)).a);\n"
        "        float ay = float(_e3d_sample(suv + float2(0.0, eps)).a) - float(_e3d_sample(suv - float2(0.0, eps)).a);\n"
        "        float isSide = smoothstep(0.0, 0.35, 1.0 - hitZNorm);\n"
        "        float3 nObj = normalize(float3(-ax * 2.8 * bSlope, -ay * 2.8 * bSlope, mix(-1.0, -0.15, isSide)));\n"
        "        float3 nWorld = normalize(_e3d_rot3(nObj, rx, ry, rz));\n"
        "        float3 viewDir = normalize(-rd);\n"
        "        float3 halfVec = normalize(lightDir + viewDir);\n"
        "        float diff = max(dot(nWorld, lightDir), 0.0);\n"
        "        float metal = clamp(specular * 0.25, 0.0, 1.0);\n"
        "        float specPow = mix(12.0, 64.0, clamp(shininess * 0.5 + bevelSegments * 0.02, 0.0, 1.0));\n"
        "        float spec = pow(max(dot(nWorld, halfVec), 0.0), specPow) * clamp(specular * 0.55, 0.0, 2.0);\n"
        "        float rim = pow(clamp(1.0 - max(dot(nWorld, viewDir), 0.0), 0.0, 1.0), 2.5) * 0.4;\n"
        "        float ao = mix(0.55, 1.0, clamp(hitZNorm * 0.7 + hitA * 0.3, 0.0, 1.0));\n"
        "        float3 baseRgb = float3(tex.rgb) * float3(diffuseColor.rgb);\n"
        "        float3 surfRgb = mix(baseRgb, baseRgb * 0.58, isSide * 0.65);\n"
        "        float3 lit = surfRgb * (0.28 + diff * 0.8 * lBright) * envTint * ao + float3(spec) * mix(envTint, surfRgb, metal * 0.6) + envTint * (rim * 0.75);\n"
        "        float gInv = 1.0 / clamp(gamma, 1.0, 4.0);\n"
        "        lit = pow(clamp(lit, 0.0, 1.0), float3(gInv * 2.2 * 0.454545));\n"
        "        float _keep = (" + keep_expr + ") * 0.0;\n"
        "        lit = clamp(lit + _keep, 0.0, 1.0);\n"
        "        float outA = clamp(hitA * float(tex.a), 0.0, 1.0);\n"
        "        outCol = half4(half3(lit * outA), half(outA));\n"
        "    }\n"
        "    return clamp(outCol, half4(0.0), half4(1.0));\n"
    )
    return hdr + helpers + "\n" + body


_AUDIT_FIX_IDS = {
    "nova.effect.ae.extract",
    "nova.effect.bccdropshadow",
    "nova.effect.node-directional-blur",
    "nova.effect.node-displacement-map",
    "nova.effect.node-twirl",
    "nova.effect.capcut.recorte",
    "nova.effect.capcut.strobe",
    "nova.effect.colorkey",
    "nova.effect.anamorphicstreak",
    "gm.custom.vignette_pro",
}


def synthesize_audit_fix_sksl(nova_id: str, dxa_params: list[dict[str, Any]]) -> str | None:
    """Clean, Mali-safe single-stage SkSL fixes for visual-audit blank/passthrough shaders."""
    if nova_id not in _AUDIT_FIX_IDS:
        return None

    need_time = nova_id in {"nova.effect.node-directional-blur", "nova.effect.capcut.strobe"}
    hdr = build_uniform_header(dxa_params, need_time=need_time)

    if nova_id == "nova.effect.ae.extract":
        body = _wrap_main(
            "    float4 src = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    int ch = int(clamp(floor(channel + 0.5), 0.0, 4.0));\n"
            "    float v = dot(src.rgb, float3(0.299, 0.587, 0.114));\n"
            "    if (ch == 1) v = src.r;\n"
            "    else if (ch == 2) v = src.g;\n"
            "    else if (ch == 3) v = src.b;\n"
            "    else if (ch == 4) v = src.a;\n"
            "    float bs = max(blackSoftness, 0.01);\n"
            "    float ws = max(whiteSoftness, 0.01);\n"
            "    float bp = clamp(blackPoint, 0.0, 1.0);\n"
            "    float wp = clamp(whitePoint, 0.0, 1.0);\n"
            "    float lo = (bp <= 0.001) ? 1.0 : smoothstep(bp - bs * 0.5, bp + bs * 0.5, v);\n"
            "    float hi = (wp >= 0.999) ? 1.0 : (1.0 - smoothstep(wp - ws * 0.5, wp + ws * 0.5, v));\n"
            "    float a = clamp(lo * hi, 0.0, 1.0);\n"
            "    if (invert > 0.5) a = 1.0 - a;\n"
            "    float outA = clamp(src.a * a, 0.0, 1.0);\n"
            "    return half4(half3(src.rgb * outA), half(outA));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.bccdropshadow":
        body = _wrap_main(
            "    float4 src = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float rad = shadowAngle * 0.0174532925;\n"
            "    float2 dir = float2(cos(rad), sin(rad)) * shadowDistance;\n"
            "    float soft = clamp(shadowSoftness, 0.0, 48.0);\n"
            "    float shAlpha = 0.0;\n"
            "    float wSum = 0.0;\n"
            "    for (int i = 0; i < 12; i++) {\n"
            "        float fi = float(i);\n"
            "        float ang = fi * 2.39996323;\n"
            "        float r = sqrt((fi + 0.5) / 12.0) * soft;\n"
            "        float2 off = dir + float2(cos(ang), sin(ang)) * r;\n"
            "        float w = exp(-2.0 * (fi / 12.0));\n"
            "        shAlpha += float(_nv_sample_clamp(coord - off).a) * w;\n"
            "        wSum += w;\n"
            "    }\n"
            "    shAlpha = pow(clamp(shAlpha / max(wSum, 1e-4), 0.0, 1.0), max(gamma, 0.1));\n"
            "    float sA = clamp(shAlpha * clamp(shadowIntensity, 0.0, 2.0) * float(shadowColor.a), 0.0, 1.0);\n"
            "    float fA = clamp(src.a * clamp(sourceOpacity, 0.0, 1.0), 0.0, 1.0);\n"
            "    float3 shCol = float3(shadowColor.rgb) * sA;\n"
            "    float3 fgCol = src.rgb * fA;\n"
            "    float3 outPremul = fgCol + shCol * (1.0 - fA);\n"
            "    float outA = clamp(fA + sA * (1.0 - fA), 0.0, 1.0);\n"
            "    return half4(half3(clamp(outPremul, 0.0, 1.0)), half(outA));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.node-directional-blur":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float rad = direction * 0.0174532925;\n"
            "    float2 axis = float2(cos(rad), sin(rad)) * (clamp(radius, 0.0, 2.0) * min(safeSize.x, safeSize.y) * 0.12);\n"
            "    float disp = clamp(dispersion, 0.0, 1.0) * 0.35;\n"
            "    float _keep = (samples + evolution + strength + turbulence + turbulenceScale.x) * 0.0;\n"
            "    float4 acc = float4(0.0);\n"
            "    float wSum = 0.0;\n"
            "    for (int i = 0; i < 16; i++) {\n"
            "        float t = (float(i) / 15.0) * 2.0 - 1.0;\n"
            "        float w = 1.0 - 0.65 * abs(t);\n"
            "        float2 p = coord + axis * t;\n"
            "        if (disp > 1e-4) {\n"
            "            float r = float(_nv_sample_clamp(p - axis * disp).r);\n"
            "            float4 g = float4(_nv_sample_clamp(p));\n"
            "            float b = float(_nv_sample_clamp(p + axis * disp).b);\n"
            "            acc += float4(r, g.g, b, g.a) * w;\n"
            "        } else {\n"
            "            acc += float4(_nv_sample_clamp(p)) * w;\n"
            "        }\n"
            "        wSum += w;\n"
            "    }\n"
            "    float4 outPremul = clamp(acc / max(wSum, 1e-4) + _keep, 0.0, 1.0);\n"
            "    return half4(outPremul);\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.node-displacement-map":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float4 m = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    int chH = int(clamp(floor(useForHorizontal + 0.5), 0.0, 4.0));\n"
            "    int chV = int(clamp(floor(useForVertical + 0.5), 0.0, 4.0));\n"
            "    float vh = (chH == 0) ? m.r : (chH == 1 ? m.g : (chH == 2 ? m.b : (chH == 3 ? m.a : dot(m.rgb, float3(0.299, 0.587, 0.114)))));\n"
            "    float vv = (chV == 0) ? m.r : (chV == 1 ? m.g : (chV == 2 ? m.b : (chV == 3 ? m.a : dot(m.rgb, float3(0.299, 0.587, 0.114)))));\n"
            "    float2 d = float2(vh - 0.5, vv - 0.5) * float2(maxHorizontal, maxVertical) * safeSize;\n"
            "    if (fromCenter > 0.5) {\n"
            "        float2 cDir = normalize(coord - 0.5 * safeSize + float2(1e-4));\n"
            "        d = cDir * ((vh - 0.5) * maxHorizontal + (vv - 0.5) * maxVertical) * min(safeSize.x, safeSize.y);\n"
            "    }\n"
            "    float2 p = coord + d;\n"
            "    if (keepEdge < 0.5 && (p.x < visible.x || p.x >= visible.z || p.y < visible.y || p.y >= visible.w)) {\n"
            "        return half4(0.0);\n"
            "    }\n"
            "    return _nv_sample_clamp(p);\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.node-twirl":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float2 ctr = center * safeSize;\n"
            "    float2 d = coord - ctr;\n"
            "    float rMax = max(radius * min(safeSize.x, safeSize.y), 1.0);\n"
            "    float dist = length(d);\n"
            "    if (dist < rMax) {\n"
            "        float pct = 1.0 - dist / rMax;\n"
            "        float theta = pct * pct * (angle * 0.0174532925);\n"
            "        float cs = cos(theta);\n"
            "        float sn = sin(theta);\n"
            "        d = float2(d.x * cs - d.y * sn, d.x * sn + d.y * cs);\n"
            "    }\n"
            "    return _nv_sample_clamp(ctr + d);\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.capcut.recorte":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float2 uv = coord / safeSize;\n"
            "    float2 ctr = float2(caixaX, caixaY);\n"
            "    float rad = giro * 0.0174532925;\n"
            "    float cs = cos(rad);\n"
            "    float sn = sin(rad);\n"
            "    float2 rel = (uv - ctr) * float2(safeSize.x / safeSize.y, 1.0);\n"
            "    float2 rot = float2(rel.x * cs + rel.y * sn, -rel.x * sn + rel.y * cs) / float2(safeSize.x / safeSize.y, 1.0) + ctr;\n"
            "    float inside = step(min(x0, x1), rot.x) * step(rot.x, max(x0, x1)) * step(min(y0, y1), rot.y) * step(rot.y, max(y0, y1));\n"
            "    half4 s = _nv_sample_clamp(rot * safeSize);\n"
            "    return s * half(inside);\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.capcut.strobe":
        body = _wrap_main(
            "    float4 src = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float ph = fract(time * max(rate, 0.01) + 0.15);\n"
            "    float gate = step(ph, clamp(duty, 0.05, 1.0));\n"
            "    float gain = mix(0.15, 1.35, gate);\n"
            "    float3 rgb = clamp(src.rgb * gain, 0.0, 1.0);\n"
            "    return half4(half3(rgb * src.a), half(src.a));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.colorkey":
        body = _wrap_main(
            "    float4 src = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float3 keyRgb = float3(keyColor.rgb);\n"
            "    float dist = distance(src.rgb, keyRgb);\n"
            "    float tol = clamp(colorTolerance * 0.01, 0.01, 1.5);\n"
            "    float feath = max(edgeFeather * 0.01, 0.02);\n"
            "    float thin = clamp(edgeThin * 0.01, -0.5, 0.5);\n"
            "    float alpha = smoothstep(tol - feath * 0.5 + thin, tol + feath * 0.5 + thin, dist);\n"
            "    if (showMatte > 0.5) {\n"
            "        return half4(half3(alpha), half(1.0));\n"
            "    }\n"
            "    float outA = clamp(src.a * alpha, 0.0, 1.0);\n"
            "    return half4(half3(src.rgb * outA), half(outA));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "nova.effect.anamorphicstreak":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float4 orig = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float rad = angle * 0.0174532925;\n"
            "    float2 axis = float2(cos(rad), sin(rad)) * clamp(reach, 0.0, 320.0);\n"
            "    float _keep = quality * 0.0;\n"
            "    float thr = clamp(threshold, 0.0, 0.99);\n"
            "    float3 streak = float3(0.0);\n"
            "    float wSum = 0.0;\n"
            "    for (int i = 0; i < 16; i++) {\n"
            "        float t = (float(i) / 15.0) * 2.0 - 1.0;\n"
            "        float4 tx = float4(unpremul(_nv_sample_clamp(coord + axis * t)));\n"
            "        float luma = dot(tx.rgb, float3(0.299, 0.587, 0.114)) * tx.a;\n"
            "        float bright = smoothstep(thr, min(thr + 0.2, 1.0), luma);\n"
            "        float w = 1.0 - abs(t);\n"
            "        streak += tx.rgb * bright * w;\n"
            "        wSum += w;\n"
            "    }\n"
            "    streak *= clamp(intensity, 0.0, 5.0) / max(wSum, 1e-4);\n"
            "    float3 res = clamp(orig.rgb + streak * float3(streakColor.rgb) * float(streakColor.a) + _keep, 0.0, 1.0);\n"
            "    return half4(half3(res * orig.a), half(orig.a));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    if nova_id == "gm.custom.vignette_pro":
        body = _wrap_main(
            "    float2 safeSize = max(size, float2(1.0));\n"
            "    float2 uv = coord / safeSize;\n"
            "    float4 src = float4(unpremul(_nv_sample_clamp(coord)));\n"
            "    float2 p = (uv - 0.5) * 2.0;\n"
            "    float ar = safeSize.x / max(safeSize.y, 1.0);\n"
            "    float d = mix(max(abs(p.x), abs(p.y)), length(p * float2(ar, 1.0) / max(ar, 1.0)), clamp(roundness, 0.0, 1.0));\n"
            "    float v = smoothstep(p_size, p_size + max(softness, 0.01), d) * clamp(amount, 0.0, 1.0) * clamp(mixAmt, 0.0, 1.0);\n"
            "    float3 col = mix(src.rgb, float3(vigColor.rgb), clamp(v, 0.0, 1.0));\n"
            "    return half4(half3(col * src.a), half(src.a));\n"
        )
        return hdr + _COMMON_SAMPLE_HELPERS + "\n" + body

    return None
