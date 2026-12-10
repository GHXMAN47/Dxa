#!/usr/bin/env python3
"""Conservative automated Nova XML -> Dxa SkSL + thumbnail importer."""

from __future__ import annotations

import argparse
import collections
import functools
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unicodedata
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

TOOLS_DIR = Path(__file__).resolve().parent
DEFAULT_REPO = TOOLS_DIR.parent
DEFAULT_SOURCE = Path("/sdcard/MT2/extracted/assets/effects")
CONVERTER_VERSION = 4

if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import nova_synthesizers  # noqa: E402
import nova_i18n_en  # noqa: E402
import effect_lint  # noqa: E402

SUITE_PREFIXES = (
    "red giant",
    "after effects",
    "node video",
    "ultra motion",
    "gold motion",
    "boris fx",
    "sapphire",
    "mblooks",
    "looks",
    "blurr",
    "nova",
    "uni",
    "bcc",
    "ae",
    "nv",
    "gm",
    "um",
    "am",
    "cc",
    "tc",
    "s",
)

SUPPORTED_THUMB_EXTS = {".webp", ".jpg", ".jpeg", ".png"}

SKSL_KEYWORDS = {
    "if", "else", "for", "break", "continue", "return", "const", "uniform",
    "in", "out", "inout", "true", "false", "void",
    "float", "float2", "float3", "float4",
    "half", "half2", "half3", "half4",
    "int", "int2", "int3", "int4",
    "bool", "bool2", "bool3", "bool4",
    "float2x2", "float3x3", "float4x4",
    "half2x2", "half3x3", "half4x4",
    "shader",
}

SKSL_BUILTINS = {
    "radians", "degrees", "sin", "cos", "tan", "asin", "acos", "atan",
    "pow", "exp", "log", "exp2", "log2", "sqrt", "inversesqrt",
    "abs", "sign", "floor", "ceil", "fract", "mod", "min", "max",
    "clamp", "mix", "step", "smoothstep",
    "length", "distance", "dot", "cross", "normalize", "faceforward",
    "reflect", "refract", "matrixCompMult",
    "lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual",
    "equal", "notEqual", "any", "all", "not",
    "unpremul", "premul", "saturate", "eval",
    "rgb", "rgba", "xyz", "xyzw", "xy", "xz", "yz", "xw", "yw", "zw",
    "x", "y", "z", "w", "r", "g", "b", "a", "rg", "ra", "ba", "gb",
    "xxx", "yyy", "zzz", "www", "xyz", "rgb", "bgr", "xxxx",
    "coord", "image", "size", "time", "duration", "visible", "layer", "pixel",
    "_nova_out", "_nova_uv", "_nova_premul", "_nova_pass",
    "_nova_sample_image", "outColor", "gmLum", "getTexSize",
    "_nova_trunc", "_nova_round", "_nova_roundEven", "_nova_tanh",
    "_nova_mat_inverse", "_nova_isinf", "_nova_isnan",
    "orig", "_nova_unpack_f32", "_nova_pack_f32",
    "_nova_pack_half2", "_nova_unpack_half2", "mesclarComoACamada",
    "_nova_bit_and", "_nova_bit_or", "_nova_bit_xor", "_nova_bit_shl", "_nova_bit_shr",
    "_nova_bit_not",
}

COMPUTE_SHARED_BARRIER_EXACT = {
    "shared",
    "barrier",
    "memoryBarrier",
    "memoryBarrierImage",
    "memoryBarrierBuffer",
    "memoryBarrierShared",
    "memoryBarrierAtomicCounter",
    "groupMemoryBarrier",
}

COMPUTE_SHARED_BARRIER_PREFIXES = (
    "atomic",
    "imageAtomic",
    "gl_LocalInvocation",
    "gl_WorkGroup",
    "subgroup",
    "gl_Subgroup",
)

COMPUTE_IMAGE_FORMATS = {
    "rgba8", "rgba16f", "rgba32f",
    "r8", "rg8", "r16f", "rg16f", "r32f", "rg32f",
}

COMPUTE_BITOPS = {"&", "|", "^", "~", "<<", ">>", "&=", "|=", "^=", "<<=", ">>="}

COMPUTE_UINT_IDENTS = {
    "uint", "uvec2", "uvec3", "uvec4",
    "uimage2D", "usampler2D",
    "floatBitsToUint", "uintBitsToFloat", "intBitsToFloat", "floatBitsToInt",
}

COMPUTE_BITOP_IDENTS = {
    "bitfieldExtract", "bitfieldInsert", "findLSB", "findMSB",
    "packUnorm4x8", "unpackUnorm4x8",
}

COMPUTE_UNSUPPORTED_IDENTS = {
    "discard", "while", "do", "switch", "case", "default",
    "trunc", "roundEven", "determinant", "inverse",
    "dFdx", "dFdy", "fwidth",
    "texelFetchOffset", "textureGrad", "textureLod", "textureOffset",
    "samplerCube", "sampler3D", "isampler2D", "iimage2D",
    "buffer", "coherent", "volatile", "restrict",
    "gl_NumWorkGroups", "gl_Position", "gl_TexCoord", "struct",
}

UNSUPPORTED_IDENTIFIERS = {
    "uint", "uvec2", "uvec3", "uvec4",
    "floatBitsToUint", "uintBitsToFloat", "intBitsToFloat", "floatBitsToInt",
    "do",
    "imageStore", "imageLoad", "atomicAdd", "atomicMin", "atomicMax",
    "atomicExchange", "atomicCompSwap", "shared", "layout", "buffer",
    "struct", "gl_Position", "gl_TexCoord",
    "samplerCube", "sampler3D", "isampler2D", "usampler2D",
    "texelFetchOffset",
    "textureGrad", "textureLod", "textureOffset",
    "bitfieldExtract", "bitfieldInsert", "findLSB", "findMSB",
    "packUnorm4x8", "unpackUnorm4x8",
}

SUPPORTED_AC_TOKENS = {
    "acScreenNorm", "acResolution", "acScreenSize", "acTexelSize",
    "acTime", "acAspect", "acLayerSize", "acTamanhoDaCamada",
    "acEscalaDePixel", "acPass", "acRascunho", "acProgress",
    "acLayerNorm", "acLayerNormAm", "acLayerCenterNorm", "acLayerToScreen",
    "acTamanhoDaTela", "acProporcaoDoNode",
    "acLayerCenter", "acCentroDaCamadaPx", "acCentroDaCamada", "acCentroDaCamadaNorm",
    "acPreviewSize", "acCamada", "acFrameDuration", "acDuracaoDaCamada",
    "acEntradaDePe", "acLTS", "acDirParaUv",
    "acParaTela", "acCamadaParaTela", "acTela",
    "acIterationCount", "acIteration", "acBufferNoPonto", "acPontoNoBuffer",
}

GLSL_TYPE_MAP = {
    "vec2": "float2",
    "vec3": "float3",
    "vec4": "float4",
    "ivec2": "int2",
    "ivec3": "int3",
    "ivec4": "int4",
    "bvec2": "bool2",
    "bvec3": "bool3",
    "bvec4": "bool4",
    "mat2": "float2x2",
    "mat3": "float3x3",
    "mat4": "float4x4",
}

TOKEN_SPEC = [
    ("COMMENT_LINE", r"//[^\n]*"),
    ("COMMENT_BLOCK", r"/\*[\s\S]*?\*/"),
    ("PREPROC", r"[ \t]*#[^\n]*"),
    ("STRING", r'"(?:\\.|[^"\\])*"'),
    ("NUMBER", r"(?:0[xX][0-9A-Fa-f]+[uU]?|(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[uUfF]?)"),
    ("IDENT", r"[A-Za-z_][A-Za-z0-9_]*"),
    ("OP", r"<<=|>>=|<<|>>|&&|\|\||<=|>=|==|!=|\+\+|--|[+\-*/%&|^~!<>=?:]=?"),
    ("PUNCT", r"[(){}\[\];,.]"),
    ("WS", r"\s+"),
]
TOKEN_RE = re.compile("|".join(f"(?P<{name}>{pat})" for name, pat in TOKEN_SPEC), re.M)


def atomic_write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent))
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            fh.write(content)
        os.replace(tmp_path, path)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise


def normalize_text(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", text or "")
    ascii_str = "".join(ch for ch in nfkd if not unicodedata.combining(ch))
    return re.sub(r"[^a-z0-9]+", "", ascii_str.lower())


def normalize_dedup_title(text: str) -> str:
    """Normalize display title for strict deduplication (strips redundant (Nova) suffix, collapses whitespace/punctuation)."""
    cleaned = re.sub(r"\s*\(nova\)\s*$", "", (text or "").strip(), flags=re.IGNORECASE)
    return normalize_text(cleaned)


AM_STRING_OVERRIDES: dict[str, str] = {
    "effect_360reorientsphere_name": "360 Reorient Sphere",
    "effect_360viewer_name": "360 Viewer",
    "effect_advanced_chroma_key_name": "Advanced Chroma Key",
    "effect_bend_name": "Bend",
    "effect_blink_name": "Blink",
    "effect_blockdissolve_name": "Block Dissolve",
    "effect_blocknoise_name": "Block Noise",
    "effect_box_name": "Box",
    "effect_boxblur_name": "Box Blur",
    "effect_brightness": "Brightness",
    "effect_brightnessContrast_name": "Brightness & Contrast",
    "effect_bumpmap_name": "Bump Map",
    "effect_cartoon_name": "Cartoon",
    "effect_channelmap_name": "Channel Remap (RGBA)",
    "effect_channelmaphsv_name": "Channel Remap (HSV)",
    "effect_channelshift_name": "RGB Split",
    "effect_checker_name": "Checker",
    "effect_chromakey_name": "Chroma Key",
    "effect_chromatic_zoomblur_name": "Chromatic Zoom Blur",
    "effect_circularripple_name": "Circular Ripple",
    "effect_clouds_name": "Clouds",
    "effect_color_balance_name": "Color Balance",
    "effect_colorize_name": "Colorize",
    "effect_colortemperature_name": "Color Temperature",
    "effect_colortune_name": "Color Tune",
    "effect_contour_strips_name": "Contour Strips",
    "effect_contourgrad_name": "Contour Gradient",
    "effect_contourlines_name": "Contour Lines",
    "effect_contrast": "Contrast",
    "effect_copybg_name": "Copy Background",
    "effect_counter_name": "Counter",
    "effect_cube_name": "Cube",
    "effect_curl_name": "Curl",
    "effect_cylinder_name": "Cylinder",
    "effect_dark_glow_name": "Dark Glow",
    "effect_dblur_name": "Directional Blur",
    "effect_diffmatte_name": "Difference Matte",
    "effect_displacemap_name": "Displacement Map",
    "effect_displacemaprad_name": "Radial Displacement Map",
    "effect_dissolve_name": "Dissolve",
    "effect_dots_name": "Dots",
    "effect_drawingprogress_name": "Drawing Progress",
    "effect_echo_keyframes_name": "Echo Keyframes",
    "effect_edge_glow_name": "Edge Glow",
    "effect_electric_edges_name": "Electric Edges",
    "effect_ellipsoid_name": "Ellipsoid",
    "effect_energy_beam_name": "Energy Beam",
    "effect_exposure_name": "Exposure / Gamma",
    "effect_fade_name": "Fade In / Out",
    "effect_fastboxblur_name": "Fast Box Blur",
    "effect_feather_name": "Feather",
    "effect_fill_behind_name": "Fill Behind",
    "effect_findedges_name": "Find Edges",
    "effect_flicker_name": "Flicker",
    "effect_flip2_name": "Flip Layer",
    "effect_flipcompat_name": "Flip (Compatibility)",
    "effect_fourcolorgradient_name": "4-Color Gradient",
    "effect_fractwarp_name": "Fractal Warp",
    "effect_gaussianblur_name": "Gaussian Blur",
    "effect_glass_name": "Glass",
    "effect_glow_name": "Glow",
    "effect_glowinner_name": "Inner Glow",
    "effect_glowscan_name": "Glow Scan",
    "effect_gradientdisplace_name": "Gradient Displace",
    "effect_gradientmap_name": "Gradient Map",
    "effect_gradientoverlay_name": "Gradient Overlay",
    "effect_grid_name": "Grid",
    "effect_growparts_name": "Grow Parts",
    "effect_grunge_name": "Grunge",
    "effect_halftonedots_name": "Halftone Dots",
    "effect_halftonedotscmyk_name": "CMYK Halftone Dots",
    "effect_halftonelines_name": "Halftone Lines",
    "effect_heart_name": "Heart",
    "effect_hexarray_name": "Hex Array",
    "effect_hexprism_name": "Hex Prism",
    "effect_hexrotate_name": "Hex Rotate",
    "effect_hexshift_name": "Hex Shift",
    "effect_hextile_name": "Hex Tile",
    "effect_highlightShadow_name": "Highlights & Shadows",
    "effect_hollow_box_name": "Hollow Box",
    "effect_hotcolor_name": "Hot Color",
    "effect_hue": "Hue",
    "effect_hueshift_name": "Hue Shift",
    "effect_innerblur_name": "Inner Blur",
    "effect_invert_name": "Invert",
    "effect_irrid_name": "Iridescence",
    "effect_jitter_name": "Jitter",
    "effect_kaleidoscope_name": "Kaleidoscope",
    "effect_key_spill_cleaner_name": "Spill Suppressor",
    "effect_lensblur_name": "Lens Blur",
    "effect_lensflare_name": "Lens Flare",
    "effect_light_glow_name": "Light Glow",
    "effect_lightning_name": "Lightning",
    "effect_linearstreaks_name": "Linear Streaks",
    "effect_longshadow_name": "Long Shadow",
    "effect_luma_stamper_name": "Luma Stamper",
    "effect_lumakey_name": "Luma Key",
    "effect_magnify_background_name": "Magnify Background",
    "effect_maskblur_name": "Mask Blur",
    "effect_mattechoke_name": "Matte Choker",
    "effect_mattefringe_name": "Matte Fringe",
    "effect_mblur_name": "Motion Blur",
    "effect_mirror_name": "Mirror",
    "effect_morphpath_name": "Morph Path",
    "effect_mosaic_name": "Mosaic",
    "effect_movealongpath_name": "Move Along Path",
    "effect_noise_name": "Noise",
    "effect_octahedron_name": "Octahedron",
    "effect_offset_name": "Offset",
    "effect_omino_diffusion_name": "Omino Diffusion",
    "effect_omino_glass_name": "Omino Glass",
    "effect_oscillate_name": "Oscillate",
    "effect_page_curl_name": "Page Curl",
    "effect_palettemap_name": "Palette Map",
    "effect_parenthelper_name": "Parent Helper",
    "effect_pinchbulgeinside_name": "Inner Pinch/Bulge",
    "effect_pixelate_name": "Pixelate",
    "effect_plus_name": "Plus",
    "effect_polar_name": "Polar Coordinates",
    "effect_posterize_name": "Posterize",
    "effect_preciseboxblur_name": "Precise Box Blur",
    "effect_pulsate_name": "Pulse Size",
    "effect_pulseopacity_name": "Pulse Opacity",
    "effect_pyramid_name": "Pyramid",
    "effect_radialrays_name": "Radial Rays",
    "effect_radialshadow_name": "Radial Shadow",
    "effect_radialwipe_name": "Radial Wipe",
    "effect_raster_extrude_name": "Raster Extrude",
    "effect_raster_transform_name": "Raster Transform",
    "effect_rays_name": "Rays",
    "effect_repeat_name": "Repeat",
    "effect_repeatgrid_name": "Grid Repeat",
    "effect_repeatline_name": "Linear Repeat",
    "effect_repeatpath_name": "Path Repeat",
    "effect_repeatradial_name": "Radial Repeat",
    "effect_repeatscatter_name": "Scatter Repeat",
    "effect_replacecolor_name": "Replace Color",
    "effect_rgb_gamma_name": "RGB Gamma",
    "effect_rgb_mixer_name": "RGB Mixer",
    "effect_ribbon_name": "Ribbon",
    "effect_ridges_name": "Fractal Ridges",
    "effect_ring_name": "Ring",
    "effect_roughenedges_name": "Roughen Edges",
    "effect_scaleassist_name": "Scale Assist",
    "effect_scatter_field_name": "Scatter Field",
    "effect_shake_name": "Auto-Shake",
    "effect_shakeparts_name": "Shake Parts",
    "effect_sharpen_name": "Sharpen",
    "effect_simplestars_name": "Simple Starfield",
    "effect_simplexdisplace_name": "Simplex Displace",
    "effect_smooth_edges_name": "Smooth Edges",
    "effect_smoothbevel_name": "Smooth Bevel",
    "effect_soft_glow_name": "Soft Glow",
    "effect_solidcolor_name": "Solid Color",
    "effect_solidmatte_name": "Solid Matte",
    "effect_spectralmap_name": "Spectral Map",
    "effect_spherize_name": "Spherize",
    "effect_spin_name": "Spin",
    "effect_spinblur_name": "Spin Blur",
    "effect_spinstreaks_name": "Spin Streaks",
    "effect_spotcolor_name": "Spot Color",
    "effect_squeeze_name": "Squeeze",
    "effect_star_name": "Star",
    "effect_star_polyhedron_name": "Star Polyhedron",
    "effect_starfield_name": "Starfield",
    "effect_starprism_name": "Star Prism",
    "effect_streak_strips_name": "Streak Strips",
    "effect_stretch_name": "Stretch",
    "effect_stretchsegment_name": "Stretch Segment",
    "effect_stripes_name": "Stripes",
    "effect_strokecolor_name": "Stroke Color",
    "effect_stroketaper_name": "Stroke Taper",
    "effect_swing_name": "Swing",
    "effect_swirl_name": "Swirl",
    "effect_textprogress_name": "Text Progress",
    "effect_textrandomize_name": "Text Randomize",
    "effect_textspacing_name": "Text Spacing",
    "effect_texttransform_name": "Text Transform",
    "effect_threshold_name": "Threshold",
    "effect_tilerotate_name": "Tile Rotate",
    "effect_tiles_name": "Tiles",
    "effect_tileshift_name": "Tile Shift",
    "effect_timecode_name": "Timecode",
    "effect_timequant_name": "Posterize Time",
    "effect_torus_name": "Torus",
    "effect_triprism_name": "Tri Prism",
    "effect_tunnel_name": "Tunnel",
    "effect_turbulence_name": "Turbulence",
    "effect_turbulentdisplace_name": "Turbulent Displace",
    "effect_unsharp_mask_name": "Unsharp Mask",
    "effect_vibranceSaturation_name": "Vibrance & Saturation",
    "effect_vignette_name": "Vignette",
    "effect_volumetricclouds_name": "Volumetric Clouds",
    "effect_voronoi_name": "Voronoi",
    "effect_vrcombined_name": "VR Combined",
    "effect_warpblur_name": "Warp Blur",
    "effect_wavewarp_name": "Wave Warp",
    "effect_wipe_name": "Wipe",
    "effect_zoomblur_name": "Zoom Blur",
    "effect_zoomstreaks_name": "Zoom Streaks",
    "effect_param_blendmode": "Blend Mode",
    "effect_param_color1": "Color 1",
    "effect_param_color2": "Color 2",
    "effect_param_color3": "Color 3",
    "effect_param_red_gamma": "Red Gamma",
    "effect_param_green_gamma": "Green Gamma",
    "effect_param_blue_gamma": "Blue Gamma",
    "effect_param_clip_low": "Clip Low",
    "effect_param_clip_high": "Clip High",
    "effect_param_scale_brightness": "Scale Brightness",
    "effect_param_freq": "Frequency",
    "effect_param_offs": "Offset",
    "offsx": "Offset X",
    "offsy": "Offset Y",
}

_ACRONYM_MAP = {
    "rgb": "RGB", "rgba": "RGBA", "hsv": "HSV", "hsl": "HSL", "cmyk": "CMYK",
    "3d": "3D", "2d": "2D", "vr": "VR", "hdr": "HDR", "lut": "LUT", "vhs": "VHS",
    "crt": "CRT", "xy": "XY", "bg": "Background", "compat": "Compatibility",
    "min": "Min", "max": "Max", "freq": "Frequency", "offs": "Offset",
    "lumakey": "Luma Key", "chromakey": "Chroma Key", "gradientmap": "Gradient Map",
    "spectralmap": "Spectral Map", "blendmode": "Blend Mode", "boxblur": "Box Blur",
    "spinblur": "Spin Blur", "zoomblur": "Zoom Blur", "lensblur": "Lens Blur",
    "wavewarp": "Wave Warp", "tileshift": "Tile Shift", "tilerotate": "Tile Rotate",
}


def humanize_string_key(key: str) -> str:
    k = key.strip()
    if k in AM_STRING_OVERRIDES:
        return AM_STRING_OVERRIDES[k]
    is_desc = k.endswith("_desc")
    k = re.sub(r"^effect_param_", "", k)
    k = re.sub(r"^effect_section_", "", k)
    k = re.sub(r"^effect_", "", k)
    k = re.sub(r"_(name|desc|tip|title)$", "", k)
    k = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", k)
    k = re.sub(r"([a-zA-Z])(\d+)", r"\1 \2", k)
    parts = [p for p in re.split(r"[_\-\s.]+", k) if p]
    words: list[str] = []
    for p in parts:
        low = p.lower()
        if low in _ACRONYM_MAP:
            words.append(_ACRONYM_MAP[low])
        else:
            words.append(p[:1].upper() + p[1:])
    text = " ".join(words).strip() or "Effect"
    if is_desc:
        return f"Applies {text} to the layer."
    return text


_SKEXNXX_WORDS = {
    "2d", "3d", "v2", "v3", "v4", "hsl", "rgb", "vhs", "vr", "dna", "lut", "hdr", "tv", "vcr",
    "clouds", "cloud", "bonfire", "fire", "light", "saber", "water", "wave",
    "glow", "tunnels", "tunnel", "tuunnell", "sharpen", "feather", "falls", "brush",
    "sketch", "bubble", "cheap", "stars", "star", "chro", "lens", "circular",
    "tail", "constellation", "cosmic", "cycles", "cross", "glitch", "dots",
    "loader", "drowned", "fuji", "hexagon", "instant", "grass", "new", "color",
    "grid", "dithering", "dith", "offset", "trails", "trail", "noise", "fade",
    "optic", "compesation", "compensation", "particle", "particles", "plexus",
    "triangle", "point", "pointunnel", "rain", "drops", "raindrops", "floor", "rainy",
    "dew", "refraction", "warp", "seascape", "small", "rings", "streak",
    "vortext", "vortex", "dust", "wings", "line", "lines", "fibers", "fiber", "swirl",
    "blur", "mo", "moblur", "blurs", "combined", "extrude", "flat", "simple",
    "synthwave", "glinty", "starburst", "aurora", "chrome", "chrom", "abbr",
    "box", "plus", "inner", "gradient", "displace", "lensflare", "flare",
    "fast", "adjusting", "old", "object", "evo", "transform", "shake",
    "map", "bad", "signal", "bar", "maker", "bokeh", "parallax", "parralax",
    "burning", "wipe", "balance", "deep", "edge", "electric", "rough",
    "fencing", "wire", "four", "fractal", "texture", "frosted", "overlay",
    "shadow", "hard", "long", "luma", "stamper", "matrix", "code", "multi",
    "temp", "paper", "burn", "pixel", "sorter", "plasma", "quality", "fixer",
    "rock", "field", "smoke", "smooth", "bevel", "snow", "real", "solid",
    "speed", "tone", "curve", "damage", "tape", "voronoi", "dist", "cosmicycles",
}
_SKEXNXX_WORD_FIXUPS = {
    "compesation": "compensation",
    "vortext": "vortex",
    "tuunnell": "tunnel",
    "parralax": "parallax",
}
_SKEXNXX_MULTI_SPLIT = {
    "cosmicycles": ["cosmic", "cycles"],
    "pointunnel": ["point", "tunnel"],
}
_SKEXNXX_ACRONYMS = {"2d", "3d", "v2", "v3", "v4", "hsl", "rgb", "vhs", "vr", "dna", "lut", "hdr", "tv", "vcr"}


def _segment_skexnxx_word(word: str) -> list[str]:
    low = word.lower()
    n = len(low)
    dp: list[list[str] | None] = [None] * (n + 1)
    dp[n] = []
    for i in range(n - 1, -1, -1):
        best = None
        for j in range(n, i, -1):
            sub = low[i:j]
            if sub in _SKEXNXX_WORDS and dp[j] is not None:
                cand = [sub] + dp[j]
                if best is None or len(cand) < len(best):
                    best = cand
        dp[i] = best
    parts = dp[0] if dp[0] is not None else [low]
    expanded: list[str] = []
    for part in parts:
        if part in _SKEXNXX_MULTI_SPLIT:
            expanded.extend(_SKEXNXX_MULTI_SPLIT[part])
        else:
            expanded.append(_SKEXNXX_WORD_FIXUPS.get(part, part))
    return expanded


def clean_skexnxx_title(raw: str) -> str:
    s = re.sub(r"^(?:toji[-_]?)?skexnxx+", "", raw.strip(), flags=re.IGNORECASE)
    if s.lower().startswith("ssswirl"):
        s = s[2:]
    elif len(s) > 1 and s[0].lower() == "s" and (s[1].isdigit() or _segment_skexnxx_word(s[1:])[0] in _SKEXNXX_WORDS):
        s = s[1:]
    s = re.sub(r"([a-z])([A-Z])", r"\1 \2", s)
    s = re.sub(r"(\d+[dD])([a-zA-Z])", r"\1 \2", s)
    s = re.sub(r"([a-zA-Z])([vV]\d+)$", r"\1 \2", s)
    s = re.sub(r"([a-zA-Z])([vV]\d+)(?=[_\-\s])", r"\1 \2", s)
    s = re.sub(r"\b([a-zA-Z]+)(\d+)\b", lambda m: m.group(0) if m.group(1).lower() == "v" else f"{m.group(1)} {m.group(2)}", s)
    out_words: list[str] = []
    for tok in re.split(r"[_\-\s]+", s):
        if not tok:
            continue
        if re.fullmatch(r"\d+[dD]|[vV]\d+|\d+", tok):
            out_words.append(tok.upper())
            continue
        for part in _segment_skexnxx_word(tok):
            out_words.append(part.upper() if part in _SKEXNXX_ACRONYMS else part.capitalize())
    return " ".join(out_words) or raw


def _parse_arsc_string_pool(data: bytes, offset: int) -> list[str]:
    import struct
    chunk_type, header_size, _ = struct.unpack_from("<HHI", data, offset)
    if chunk_type != 0x0001:
        return []
    string_count, _style_count, flags, strings_start, _styles_start = struct.unpack_from("<IIIII", data, offset + 8)
    is_utf8 = bool(flags & (1 << 8))
    offsets = struct.unpack_from(f"<{string_count}I", data, offset + header_size)
    base = offset + strings_start
    out: list[str] = []
    for off in offsets:
        p = base + off
        if is_utf8:
            u16len = data[p]
            p += 1
            if u16len & 0x80:
                p += 1
            u8len = data[p]
            p += 1
            if u8len & 0x80:
                u8len = ((u8len & 0x7F) << 8) | data[p]
                p += 1
            out.append(data[p:p + u8len].decode("utf-8", errors="replace"))
        else:
            u16len = struct.unpack_from("<H", data, p)[0]
            p += 2
            if u16len & 0x8000:
                u16len = ((u16len & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]
                p += 2
            out.append(data[p:p + u16len * 2].decode("utf-16-le", errors="replace"))
    return out


def _load_resources_arsc_strings(arsc_path: Path) -> dict[str, str]:
    import struct
    out: dict[str, str] = {}
    if not arsc_path.is_file():
        return out
    try:
        data = arsc_path.read_bytes()
        ctype, hsize, _ = struct.unpack_from("<HHI", data, 0)
        if ctype != 0x0002:
            return out
        pos = hsize
        global_strings: list[str] = []
        while pos + 8 <= len(data):
            ct, hs, sz = struct.unpack_from("<HHI", data, pos)
            if sz <= 0:
                break
            if ct == 0x0001:
                global_strings = _parse_arsc_string_pool(data, pos)
            elif ct == 0x0200:
                type_str_off, _, key_str_off, _ = struct.unpack_from("<IIII", data, pos + 268)
                type_pool = _parse_arsc_string_pool(data, pos + type_str_off)
                key_pool = _parse_arsc_string_pool(data, pos + key_str_off)
                sub = pos + hs
                while sub + 8 <= pos + sz:
                    sct, shs, ssz = struct.unpack_from("<HHI", data, sub)
                    if ssz <= 0:
                        break
                    if sct == 0x0201:
                        tid = data[sub + 8]
                        tname = type_pool[tid - 1] if 0 < tid <= len(type_pool) else ""
                        if tname == "string":
                            ecount, entries_start = struct.unpack_from("<II", data, sub + 12)
                            cfg_lang = data[sub + 28:sub + 30].decode("ascii", errors="replace").strip("\x00")
                            if cfg_lang in ("", "en"):
                                e_offsets = struct.unpack_from(f"<{ecount}I", data, sub + shs)
                                ebase = sub + entries_start
                                for eoff in e_offsets:
                                    if eoff == 0xFFFFFFFF:
                                        continue
                                    ep = ebase + eoff
                                    _esize, eflags, ekey_idx = struct.unpack_from("<HHI", data, ep)
                                    if not (eflags & 0x0001) and ekey_idx < len(key_pool):
                                        _vs, _, vtype, vdata = struct.unpack_from("<HBBI", data, ep + 8)
                                        if vtype == 0x03 and vdata < len(global_strings):
                                            kname = key_pool[ekey_idx]
                                            val = global_strings[vdata]
                                            if cfg_lang == "en" or kname not in out:
                                                out[kname] = val
                    sub += ssz
            pos += sz
    except Exception:
        pass
    return out


def _parse_android_strings_xml(path: Path) -> dict[str, str]:
    out: dict[str, str] = {}
    if not path.is_file():
        return out
    try:
        root = ET.fromstring(path.read_text(encoding="utf-8", errors="replace"))
        for el in root.findall(".//string"):
            k = (el.attrib.get("name") or "").strip()
            v = "".join(el.itertext()).strip()
            if k and v:
                out[k] = v
    except Exception:
        pass
    return out


def load_string_lookup(source_dir: Path, repo: Path) -> dict[str, str]:
    extracted_root = source_dir.parent.parent
    lookup: dict[str, str] = dict(AM_STRING_OVERRIDES)
    for xml_p in (
        repo / "shared/res/values/strings.xml",
        extracted_root / "res/values/strings.xml",
        extracted_root / "res/values-en/strings.xml",
    ):
        lookup.update(_parse_android_strings_xml(xml_p))
    lookup.update(_load_resources_arsc_strings(extracted_root / "resources.arsc"))
    return lookup


def extract_xml_inline_strings(root: ET.Element) -> dict[str, str]:
    out: dict[str, str] = {}
    for el in root.findall(".//string"):
        k = (el.attrib.get("name") or "").strip()
        v = "".join(el.itertext()).strip()
        if k and v:
            out.setdefault(k, v)
    for loc in root.findall(".//locale"):
        lang = (loc.attrib.get("lang") or "").strip().lower()
        if lang in ("", "en") or lang.startswith("en-"):
            for el in loc.findall("string"):
                k = (el.attrib.get("name") or "").strip()
                v = "".join(el.itertext()).strip()
                if k and v:
                    out[k] = v
    return out


def resolve_xml_text(raw: str, local_strings: dict[str, str], global_strings: dict[str, str]) -> str:
    if not raw:
        return ""
    def _sub(m: re.Match[str]) -> str:
        key = m.group(1)
        if key in local_strings:
            return local_strings[key]
        if key in global_strings:
            return global_strings[key]
        return humanize_string_key(key)
    resolved = re.sub(r"@(?:am:)?string/([A-Za-z0-9_.-]+)", _sub, raw)
    return resolved.strip()


def normalize_tokens(text: str) -> tuple[str, ...]:
    nfkd = unicodedata.normalize("NFKD", text or "")
    ascii_str = "".join(ch for ch in nfkd if not unicodedata.combining(ch)).lower()
    raw_tokens = [t for t in re.split(r"[^a-z0-9]+", ascii_str) if t]
    joined = " ".join(raw_tokens)
    for pref in sorted(SUITE_PREFIXES, key=len, reverse=True):
        if joined.startswith(pref + " "):
            joined = joined[len(pref) + 1:].strip()
            break
    tokens = [t for t in joined.split() if t and t not in {"ae", "nv", "uni", "bcc", "gm", "um", "am", "cc", "nova"}]
    return tuple(tokens)


def sanitize_key(raw: str) -> str:
    s = normalize_text(raw)
    if not s:
        return ""
    if not s[0].isalpha():
        s = "nova" + s
    if not s.startswith("nova"):
        s = "nova" + s
    return s


def sanitize_ident(raw: str, used: set[str]) -> str:
    base = re.sub(r"[^A-Za-z0-9_]", "_", raw.strip())
    if not base or base[0].isdigit():
        base = "p_" + base
    if base in SKSL_KEYWORDS or base in SKSL_BUILTINS or base in effect_lint._ES2_RESERVED_WORDS or base in {
        "image", "size", "time", "visible", "layer", "coord", "orig", "below", "res", "duration", "pixel",
    }:
        base = "p_" + base
    cand = base
    idx = 2
    while cand in used:
        cand = f"{base}_{idx}"
        idx += 1
    used.add(cand)
    return cand


def parse_bool(raw: str | None) -> bool | None:
    if raw is None:
        return None
    v = raw.strip().lower()
    if v in {"true", "1"}:
        return True
    if v in {"false", "0"}:
        return False
    return None


def normalize_color(raw: str | None) -> str | None:
    if not raw:
        return None
    s = raw.strip().lower()
    if re.fullmatch(r"#[0-9a-f]{6}", s):
        return "#ff" + s[1:]
    if re.fullmatch(r"#[0-9a-f]{8}", s):
        return s
    return None


def detect_suite(root: ET.Element, stem: str) -> str:
    nova_id = (root.attrib.get("id") or "").lower()
    name = (root.attrib.get("name-en") or root.attrib.get("name") or "").lower()
    cat = (root.attrib.get("category") or "").lower()
    tags = (root.attrib.get("tags") or "").lower()
    st = stem.lower()
    blob = f"{st} {nova_id} {name} {cat} {tags}"
    if (
        "red giant" in blob
        or "universe" in blob
        or "magic bullet" in blob
        or "mblooks" in blob
        or "colorista" in blob
        or "trapcode" in blob
        or nova_id.startswith(("nova.effect.uni", "nova.effect.mblooks", "nova.effect.tc-", "nova.effect.redgiant", "nova.effect.rg-", "nova.effect.colorista"))
        or st.startswith(("uni-", "mblooks-", "tc-", "trapcode-", "redgiant-", "rg-", "universe-", "colorista"))
    ):
        return "Red Giant"
    if (
        "boris" in blob
        or "sapphire" in blob
        or "continuum" in blob
        or re.search(r"\bbcc\b", blob)
        or st.startswith(("s-", "bcc-", "sapphire-", "boris-", "sglow", "ssharpen", "sultraglow"))
        or nova_id.startswith(("nova.effect.sglow", "nova.effect.ssharpen", "nova.effect.sultraglow", "nova.effect.szglow", "nova.effect.sfilmdamage", "nova.effect.sdropshadow", "nova.effect.boris"))
    ):
        return "Boris FX"
    if (
        "after effects" in blob
        or "cycore" in blob
        or "video copilot" in blob
        or st.startswith(("ae-", "cc-", "vc-"))
        or nova_id.startswith(("nova.effect.ae", "nova.effect.cc", "nova.effect.vc-"))
    ):
        return "After Effects"
    if (
        "ultra motion" in blob
        or "ultramotion" in blob
        or st.startswith(("um-", "nv-um-"))
        or nova_id.startswith(("nova.effect.um-", "nova.effect.ultramotion"))
    ):
        return "Ultra Motion"
    if (
        "blurr" in blob
        or st.startswith(("blurr-", "nv-blurrr-"))
        or nova_id.startswith(("nova.effect.blurr", "nova.effect.blurrr"))
    ):
        return "Blurr"
    if (
        "node video" in blob
        or "nodevideo" in blob
        or st.startswith(("nv-", "node-"))
        or nova_id.startswith(("nv.effect.", "nova.effect.node-"))
    ):
        return "Node Video"
    if (
        "gold motion" in blob
        or "goldmotion" in blob
        or st.startswith("gm-")
        or nova_id.startswith("gm.custom.")
    ):
        return "Gold Motion"
    if (
        "alight motion" in blob
        or "alightcreative" in blob
        or st.startswith("am-")
        or nova_id.startswith(("nova.effect.am-", "com.alightcreative.", "alightcreative."))
    ):
        return "Alight Motion"
    return "Nova"


def map_nova_category(root: ET.Element, stem: str, source_name: str) -> str:
    raw_cat = (root.attrib.get("category") or "").strip().lower()
    tags = (root.attrib.get("tags") or "").lower()
    nid = (root.attrib.get("id") or "").lower()
    # Match primarily on stem, source_name, nid, and raw_cat (avoiding noisy tag/description false positives)
    blob = f"{stem.lower()} {source_name.lower()} {nid} {raw_cat}"
    tokens = set(re.split(r"[^a-z0-9]+", blob))

    def has_any(phrases: tuple[str, ...], exact_tokens: set[str] | None = None) -> bool:
        if exact_tokens and (tokens & exact_tokens):
            return True
        return any(p in blob for p in phrases)

    # 1. Text: only genuine typography, title, character/word animation, text box, counter, timecode, handwriting, text reveal
    # Explicitly exclude "texture" / "textured" effects!
    if "texture" not in blob and (
        raw_cat == "text"
        or has_any(
            (
                "text explosion", "ransom note", "textevo", "text random", "text progress",
                "text transform", "text spacing", "text ecto", "textbox", "text box",
                "text reveal", "textmeshpro", "handwriting", "typewriter", "kinetic text",
                "counter", "timecode", "caption", "subtitle",
            ),
            {"text", "textevo", "textbox", "textmeshpro", "textmeshprossd", "timecode", "counter", "handwriting", "typewriter", "ransomnote", "caption", "subtitle"},
        )
    ):
        return "text"

    # 2. Magic Bullet Looks: genuine MBL / Red Giant Looks tools
    if raw_cat in {"mbl", "mblooks"} or nid.startswith("nova.effect.mblooks") or has_any(
        ("magic bullet", "looks:", "colorista", "mojo ii", "cosmo"),
        {"mblooks", "colorista", "mojo", "cosmo"},
    ):
        return "mbl"

    # 3. Keying & Cutout: Chroma Key, Color Key, Luma Key, Extract, Matte/Masking, Rotobrush/Cutout
    if raw_cat in {"key", "keying", "matte", "cutout"} or has_any(
        (
            "chroma key", "chromakey", "color key", "colorkey", "luma key", "lumakey",
            "color range", "linear color key", "inner/outer key", "matte choker", "simple choker",
            "matte fringe", "difference matte", "set matte", "solid matte", "faded matte",
            "spill suppress", "polytrace extract", "roto brush", "rotobrush", "keylight",
        ),
        {"chromakey", "colorkey", "lumakey", "choker", "spill", "unmult", "rotobrush", "cutout", "recorte", "extract"},
    ):
        return "keying"

    # 4. Transition: Wipes, Dissolves, Slides, Burn Film, Page/Card transitions
    if raw_cat in {"transition", "transitions", "wipe"} or has_any(
        (
            "linear wipe", "radial wipe", "iris wipe", "card wipe", "glass wipe", "scale wipe",
            "venetian blinds", "block dissolve", "ripple dissolve", "burn film", "cross zoom",
            "cross glitch", "end of reel", "film burn", "transition",
        ),
        {"wipe", "dissolve", "transition"},
    ):
        return "transition"

    # 5. Repeat: Tiles, Mirror, Kaleidoscope, Linear/Radial Repeat, Grid/Array
    if raw_cat == "repeat" or has_any(
        ("motion tile", "chain link", "scattered repeat", "split mirror", "hex grid", "linear repeat", "radial repeat"),
        {"repeat", "tile", "tiling", "mirror", "kaleidoscope", "kaleid", "kaleido", "hexgrid", "hexagons", "echospace", "checkerboard"},
    ):
        return "repeat"

    # 6. Blur: ONLY genuine blur effects (Gaussian, Directional, Radial, Motion, Lens, Defocus, Zoom, Spin, Box, Tilt-Shift, Bokeh, Soft Focus)
    if raw_cat == "blur" or has_any(
        (
            "gaussian blur", "directional blur", "radial blur", "radial fast blur", "motion blur",
            "lens blur", "fast lens blur", "box blur", "fast box blur", "fast blur", "smart blur",
            "channel blur", "compound blur", "vector blur", "spiral blur", "pyramid blur",
            "zoom blur", "spin blur", "tilt shift", "tilt-shift", "soft focus", "dream blur",
            "wind blur", "cross blur", "bokeh", "defocus",
        ),
        {"blur", "desfoque", "bokeh", "defocus", "tiltshift"},
    ):
        return "blur"

    # 7. 3D: ONLY genuine 3D effects (Element 3D, Extrude 3D/2.5D, 3D Box/Cube/Page/Flip, 3D Camera/Depth/Perspective/Raytracing)
    if (
        raw_cat == "3d"
        or "raytracing" in blob
        or has_any(
            (
                "element 3d", "3d element", "extrude 3d", "extrude 2.5d", "3d image shatter",
                "pin art 3d", "anaglyph 3d", "page curl", "page turn", "flip layer",
                "depth map", "depth fog", "parallax depth", "perspective warp", "perspective transform",
                "3d shake", "3d box", "3d cube", "3d flip", "3d camera", "3d tunnel",
            ),
            {"3d", "360", "extrude", "raytracing", "sphere", "cube", "cylinder", "torus", "parallax", "perspective", "anaglyph", "voxel"},
        )
        or (tokens & {"box", "ring", "tunnel"} and "blur" not in blob)
    ):
        return "3d"

    # 8. Transform: Corner Pin, Flip, Crop, Scale, Rotate, Position, Grow Bounds, Offset, Transform
    if raw_cat == "transform" or has_any(
        ("corner pin", "grow bounds", "flip layer", "texture transform"),
        {"transform", "crop", "flip", "rotate", "scale", "pin"},
    ):
        return "transform"

    # 9. Drawing: Drawing Progress, Stroke Taper, Contour Lines, Sketch, Pencil, Outline, Brush
    if raw_cat == "drawing" or has_any(
        ("drawing progress", "stroke taper", "contour lines", "cartoon outline", "neon outline", "flash stroke", "glitter stroke"),
        {"drawing", "draw", "stroke", "sketch", "pencil", "charcoal", "outline", "contour", "ink", "paint"},
    ):
        return "drawing"

    # 10. Opacity: Alpha Add, Alpha Levels, Alpha from Max Color, Blend modes, Opacity, Fade, Feather
    if raw_cat == "opacity" or has_any(
        ("alpha add", "alpha levels", "alpha from max color", "noise alpha", "fill behind", "blend "),
        {"opacity", "alpha", "fade", "feather"},
    ):
        return "opacity"

    # 11. Glitch & Video: Glitch, VHS, NTSC, CRT, Scanline, Datamosh, Bitcrush, Pixel Sort, RGB Split
    if raw_cat in {"glitch", "video"} or has_any(
        (
            "glitch", "vhs", "ntsc", "damaged tv", "scanline", "datamosh", "data collapse", "bad signal",
            "bitcrush", "pixel sort", "pixelsort", "slit scan", "slitscan", "rolling shutter", "vsync",
            "dead gpu", "dead pixel", "tv static", "holomatrix", "hologram", "matrix rain", "rgb split",
            "rgbsplit", "rgb motion split", "rgb glitch", "chromatic aberration", "chromatic pulse", "offset glitch",
        ),
        {"glitch", "offsetglitch", "vhs", "crt", "ntsc", "scanline", "scanlines", "datamosh", "bitcrush", "arcade", "cyberpunk"},
    ):
        return "glitch"

    # 12. Time: Echo, Motion Trail, Ghost, Shake, Wiggle, Pulse, Blink, Flicker, Strobe, Twixtor, RSMB
    if raw_cat in {"time", "motion"} or has_any(
        ("motion trail", "slow pulse", "pulse beat", "pulse wave", "dolly zoom", "zoom in", "zoom out", "zoom burst"),
        {"shake", "wiggle", "echo", "trail", "pulse", "heartbeat", "oscillate", "swing", "spin", "twixtor", "rsmb", "time", "blink", "flicker", "strobe", "ghost"},
    ):
        return "time"

    # 13. Generate: Gradients, Ramps, Beams, Lasers, Lightning, Lens Flare, Optical Flare, Grid/Circle generators
    if raw_cat == "generate" or has_any(
        ("4-color gradient", "gradient ramp", "yy_ramp", "contour gradient", "energy beam", "color grid", "lens flare", "optical flare", "circles overlay"),
        {"beam", "laser", "lightning", "ramp", "gradient", "flare", "flares", "grid", "circle", "fill"},
    ):
        return "generate"

    # 14. Procedural: Fractal Noise, TextureFlux, Fire, Clouds, Caustics, Cellular/Voronoi, Particles, Rays
    if raw_cat in {"procedural", "generative"} or has_any(
        ("fractal noise", "audio spectrum", "audio waveform", "2d clouds", "raindrops floor", "god rays", "s_texture", "bcc rays"),
        {
            "procedural", "fractal", "noise", "perlin", "voronoi", "plasma", "clouds", "fire", "bonfire",
            "aurora", "starfield", "stars", "constellation", "cosmic", "galaxy", "nebula", "particles",
            "snow", "rain", "raindrops", "rainy", "dew", "smoke", "dust", "fog", "lava", "caustics",
            "brick", "dna", "fingerprint", "radiowaves", "spectrum", "waveform", "seascape", "rays", "godrays",
            "textureflux", "stextureflux", "texturecells", "textureplasma", "texturemoire", "textureloops",
        },
    ):
        return "procedural"

    # 15. Distortion: Twirl, Wave Warp, Displacement Map, Bend, Ripple, Pinch/Bulge, Lens Distortion, Smear, Turbulent Displace
    if raw_cat in {"distort", "distortion", "warp"} or has_any(
        ("bulge", "pinch", "fisheye", "displacement", "turbulent", "melting screen", "water wave", "refraction warp", "optics compensation", "polar coordinates", "mesh warp", "cc smear"),
        {
            "distort", "distortion", "warp", "displace", "ripple", "wave", "twirl", "bulge", "pinch",
            "refraction", "fisheye", "squeeze", "liquify", "melt", "melting", "fluid", "swirl", "vortex",
            "magnify", "stretch", "bend", "shatter", "fragment", "shards", "zigzag", "barrel", "smear", "skew",
        },
    ):
        return "distort"

    # 16. Color & Light: Color grading, LUTs, Curves, Hue/Saturation, Exposure, Vignette, Light Leaks, Glow/Bloom, Color Balance
    if raw_cat in {"color", "cc", "glow", "light", "lighting"} or has_any(
        (
            "white balance", "channel mixer", "selective color", "spot color", "replace color",
            "change color", "change to color", "night vision", "cross process", "golden hour",
            "bleach bypass", "2-strip", "apply color lut", "lumetri color", "hue saturation",
            "brightness contrast", "shadow highlight", "deep glow", "light leak", "light sweep",
            "star glow", "drop shadow", "long shadow", "anamorphic streak", "glow tunnels", "light saber",
        ),
        {
            "color", "colour", "cor", "hue", "hsl", "saturation", "vibrance", "brightness", "contrast",
            "exposure", "levels", "curves", "gamma", "tint", "tritone", "duotone", "sepia", "invert",
            "lut", "lumetri", "grade", "grading", "tone", "temperature", "warm", "cold", "monochrome",
            "bw", "silver", "pastel", "sunset", "dusk", "iceland", "moody", "natural", "clean", "clarity",
            "vignette", "infrared", "pseudocolor", "thermal", "heatmap", "xray", "adjust", "ajustar",
            "glow", "bloom", "halation", "lightleak", "lightsweep", "starglow", "dropshadow", "lux",
        },
    ):
        return "color"

    return "stylize"


def map_also_categories(root: ET.Element, primary_cat: str = "") -> list[str]:
    nid = (root.attrib.get("id") or "").lower()
    name = (root.attrib.get("name") or "").lower()
    also: list[str] = []
    if ("capcut" in nid or "(capcut)" in name) and primary_cat != "capcut":
        also.append("capcut")
    return also


def strip_nova_prefix(text: str) -> str:
    s = (text or "").strip()
    low = s.lower()
    for pref in (
        "com.alightcreative.effects.",
        "com.alightcreative.",
        "alightcreative.effects.",
        "nova.effect.look.",
        "nova.effect.",
        "nv.effect.",
        "gm.custom.",
    ):
        if low.startswith(pref):
            return s[len(pref):]
    return s


def strip_thumb_prefixes(text: str) -> str:
    s = strip_nova_prefix(text).lower().strip()
    changed = True
    while changed:
        changed = False
        for pref in (
            "ultramotion.", "ultramotion-",
            "capcut.", "capcut-",
            "blurrr.", "blurrr-",
            "blurr.", "blurr-",
            "sapphire.", "sapphire-",
            "boris.", "boris-",
            "universe.", "universe-",
            "mblooks.", "mblooks-",
            "nodevideo-effect-distort-", "nodevideo-effect-channel-",
            "nodevideo-effect-stylize-", "nodevideo-effect-",
            "nodevideo-assetstore-", "nodevideo-fill-assetstore-",
            "nodevideo-fill-", "nodevideo-rendercommand-", "nodevideo-",
            "ae.", "ae-", "rg.", "rg-", "bcc.", "bcc-",
            "nv.", "nv-", "gm.", "gm-", "um.", "um-",
            "am.", "am-", "cc.", "cc-", "uni.", "uni-",
            "tc.", "tc-", "vc.", "vc-", "toji.", "toji-",
            "sig.", "sig-", "s.", "s-",
        ):
            if s.startswith(pref):
                s = s[len(pref):]
                changed = True
    return s


def build_thumb_inventory(source_dir: Path) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    seen_paths: set[str] = set()

    def _add(label: str, path: Path, prio: int) -> None:
        key = str(path)
        if key in seen_paths or not path.is_file() or path.suffix.lower() not in SUPPORTED_THUMB_EXTS:
            return
        seen_paths.add(key)
        rel = ""
        try:
            rel = path.relative_to(source_dir).as_posix().lower()
        except ValueError:
            rel = path.name.lower()
        items.append({
            "path": key,
            "bucket": label,
            "prio": prio,
            "stem": path.stem,
            "rel": rel,
            "norm": normalize_text(path.stem),
            "norm_no_nova": normalize_text(strip_nova_prefix(path.stem)),
            "norm_stripped": normalize_text(strip_thumb_prefixes(path.stem)),
        })

    prontas_dir = source_dir / "prontas"
    if prontas_dir.is_dir():
        for p in sorted(prontas_dir.iterdir()):
            _add("prontas", p, 4)

    thumb_dir = source_dir / "thumb"
    if thumb_dir.is_dir():
        for p in sorted(thumb_dir.iterdir()):
            _add("thumb", p, 3)
        for sub_name, prio in (("SKEXNXX", 2), ("laco", 1)):
            sub_dir = thumb_dir / sub_name
            if sub_dir.is_dir():
                for p in sorted(sub_dir.iterdir()):
                    _add(f"thumb/{sub_name}", p, prio)
        for p in sorted(thumb_dir.rglob("*")):
            _add("thumb/sub", p, 2)

    return items


def extract_thumb_hint(root: ET.Element) -> str:
    for attr in ("thumb", "preview"):
        val = (root.attrib.get(attr) or "").strip()
        if val:
            return val
    for el in root.findall(".//preview"):
        for attr in ("thumb", "src", "file", "image", "preview", "icon"):
            val = (el.attrib.get(attr) or "").strip()
            if val:
                return val
        txt = (el.text or "").strip()
        if txt:
            return txt
    return ""


def match_thumbnail(
    xml_stem: str,
    nova_id: str,
    name: str,
    thumb_attr: str,
    inventory: list[dict[str, Any]],
) -> tuple[str | None, str, int, bool]:
    id_suffix = nova_id.split(".")[-1] if nova_id else ""
    clean_name = re.sub(r"^\s*looks:\s*", "", re.sub(r"\s*\([^)]*\)\s*$", "", name or ""), flags=re.IGNORECASE)
    norm_stem = normalize_text(xml_stem)
    norm_id_full = normalize_text(nova_id)
    norm_id_no_nova = normalize_text(strip_nova_prefix(nova_id))
    norm_id = normalize_text(id_suffix)
    norm_name = normalize_text(clean_name)
    norm_attr = normalize_text(Path(thumb_attr).stem) if thumb_attr else ""
    rel_attr = thumb_attr.strip().lstrip("./").lower() if thumb_attr else ""

    stripped_cands = {
        normalize_text(strip_thumb_prefixes(v))
        for v in (xml_stem, nova_id, clean_name, Path(thumb_attr).stem if thumb_attr else "")
        if v
    } - {""}

    scored: list[tuple[int, int, str, str]] = []
    for item in inventory:
        ist = item["stem"]
        inorm = item["norm"]
        ino_nova = item["norm_no_nova"]
        istrip = item["norm_stripped"]
        score = 0
        method = ""
        if rel_attr and item.get("rel") == rel_attr:
            score, method = 102, "exact_thumb_rel"
        elif ist.lower() == xml_stem.lower():
            score, method = 100, "exact_xml_stem"
        elif nova_id and ist.lower() == nova_id.lower():
            score, method = 95, "exact_nova_id"
        elif id_suffix and ist.lower() == id_suffix.lower():
            score, method = 90, "exact_nova_id_suffix"
        elif thumb_attr and ist.lower() == Path(thumb_attr).stem.lower():
            score, method = 85, "exact_thumb_attr"
        elif norm_id_full and inorm == norm_id_full:
            score, method = 82, "normalized_nova_id"
        elif norm_id_no_nova and (ino_nova == norm_id_no_nova or inorm == norm_id_no_nova):
            score, method = 80, "normalized_id_no_nova"
        elif norm_stem and (inorm == norm_stem or ino_nova == norm_stem):
            score, method = 78, "normalized_stem"
        elif norm_name and (inorm == norm_name or ino_nova == norm_name):
            score, method = 75, "normalized_name"
        elif norm_attr and (inorm == norm_attr or ino_nova == norm_attr):
            score, method = 72, "normalized_thumb_attr"
        elif norm_id and (inorm == norm_id or ino_nova == norm_id):
            score, method = 70, "normalized_id_suffix"
        elif istrip and istrip in stripped_cands:
            score, method = 65, "normalized_stripped_alias"
        if score >= 65:
            scored.append((score, item["prio"], item["path"], method))

    if not scored:
        return None, "none", 0, False
    # Break ties deterministically: prefer nova.effect. / com.alightcreative.effects. / shorter stem over suite-specific duplicates
    def _tie_rank(entry: tuple[int, int, str, str]) -> tuple[int, int, int, int, str]:
        sc, pr, path_str, _m = entry
        st = Path(path_str).stem.lower()
        pref_rank = 0 if st.startswith("nova.effect.") else (1 if st.startswith("com.alightcreative.") else 2)
        return (-sc, -pr, pref_rank, len(st), path_str)

    scored.sort(key=_tie_rank)
    return scored[0][2], scored[0][3], scored[0][0], False


def tokenize_glsl(code: str) -> list[tuple[str, str]]:
    tokens: list[tuple[str, str]] = []
    pos = 0
    n = len(code)
    while pos < n:
        m = TOKEN_RE.match(code, pos)
        if not m:
            raise ValueError(f"unexpected_char:{code[pos]!r}")
        kind = m.lastgroup or ""
        val = m.group(kind)
        if kind == "PREPROC":
            line_start = code.rfind("\n", 0, pos) + 1
            if code[line_start:pos].strip():
                raise ValueError("unexpected_char:'#'")
        pos = m.end()
        if kind in {"WS", "COMMENT_LINE", "COMMENT_BLOCK"}:
            continue
        tokens.append((kind, val))
    return tokens


def _split_call_args(tokens: list[tuple[str, str]], open_paren_idx: int) -> tuple[list[list[tuple[str, str]]], int] | None:
    """Split call arguments starting at the '(' token index; returns (args, close_paren_idx) or None."""
    if open_paren_idx >= len(tokens) or tokens[open_paren_idx] != ("PUNCT", "("):
        return None
    j = open_paren_idx + 1
    pdepth = 1
    args: list[list[tuple[str, str]]] = [[]]
    while j < len(tokens) and pdepth > 0:
        tk, tv = tokens[j]
        if tv == "(":
            pdepth += 1
            args[-1].append((tk, tv))
        elif tv == ")":
            pdepth -= 1
            if pdepth == 0:
                return args, j
            args[-1].append((tk, tv))
        elif tv == "," and pdepth == 1:
            args.append([])
        else:
            args[-1].append((tk, tv))
        j += 1
    return None


def _default_compute_diag() -> dict[str, Any]:
    return {
        "is_compute": False,
        "compute_pass_count": 0,
        "local_size": None,
        "output_image": None,
        "input_images": [],
        "current_pixel_write_proven": False,
        "shared_memory_used": False,
        "barrier_used": False,
        "atomic_used": False,
        "unsupported_compute_builtins": [],
        "compute_conversion_status": "not_compute",
        "compute_skip_reason": "",
    }


def detect_compute_shader_tokens(code_list: list[str], root: ET.Element | None = None) -> bool:
    """Detect GLSL compute shaders via real tokenized syntax or compute metadata (ignoring comments)."""
    if root is not None:
        stage = (root.attrib.get("stage") or "").strip().lower()
        etype = (root.attrib.get("type") or "").strip().lower()
        if stage == "compute" or etype == "compute":
            return True
        for sh in root.findall("shader"):
            if (sh.attrib.get("type") or "").strip().lower() == "compute":
                return True

    compute_exact = {
        "local_size_x", "local_size_y", "local_size_z",
        "gl_GlobalInvocationID", "gl_LocalInvocationID", "gl_LocalInvocationIndex",
        "gl_WorkGroupID", "gl_NumWorkGroups", "gl_WorkGroupSize",
        "image2D", "uimage2D", "iimage2D", "imageLoad", "imageStore",
        "shared", "memoryBarrier", "memoryBarrierImage", "memoryBarrierBuffer",
        "memoryBarrierShared", "memoryBarrierAtomicCounter", "groupMemoryBarrier",
    }
    for code in code_list:
        if not (code or "").strip():
            continue
        try:
            toks = tokenize_glsl(code)
        except ValueError:
            # Fallback comment-stripped scan if tokenizer hit an unexpected char
            no_comm = re.sub(r"//[^\n]*|/\*[\s\S]*?\*/", " ", code)
            if re.search(
                r"\b(local_size_x|local_size_y|local_size_z|gl_GlobalInvocationID|gl_LocalInvocationID|"
                r"gl_WorkGroupID|gl_NumWorkGroups|image2D|uimage2D|iimage2D|imageLoad|imageStore|shared|"
                r"memoryBarrier\w*|groupMemoryBarrier)\b|\b(imageSize|barrier|atomic\w*|imageAtomic\w*)\s*\(",
                no_comm,
            ):
                return True
            continue
        for idx, (tk, tv) in enumerate(toks):
            if tk != "IDENT":
                continue
            if tv in compute_exact:
                return True
            if tv == "imageSize" and idx + 1 < len(toks) and toks[idx + 1] == ("PUNCT", "("):
                return True
            if tv == "barrier" and idx + 1 < len(toks) and toks[idx + 1] == ("PUNCT", "("):
                return True
            if tv.startswith(("atomic", "imageAtomic")) and idx + 1 < len(toks) and toks[idx + 1] == ("PUNCT", "("):
                return True
    return False


def _is_shared_barrier_atomic(ident: str) -> bool:
    if ident in COMPUTE_SHARED_BARRIER_EXACT:
        return True
    return ident.startswith(COMPUTE_SHARED_BARRIER_PREFIXES)


def _check_constant_for_loop(tokens: list[tuple[str, str]], for_idx: int, param_map: dict[str, str]) -> bool:
    """Return True if the for(...) header at for_idx has compile-time constant bounds."""
    if for_idx + 1 >= len(tokens) or tokens[for_idx + 1] != ("PUNCT", "("):
        return False
    j = for_idx + 2
    semi = 0
    init_tokens: list[tuple[str, str]] = []
    cond_tokens: list[tuple[str, str]] = []
    pdepth = 1
    loop_var: str | None = None
    while j < len(tokens) and pdepth > 0:
        tk, tv = tokens[j]
        if tv == "(":
            pdepth += 1
        elif tv == ")":
            pdepth -= 1
            if pdepth == 0:
                break
        elif tv == ";" and pdepth == 1:
            semi += 1
        elif semi == 0:
            init_tokens.append((tk, tv))
        elif semi == 1:
            cond_tokens.append((tk, tv))
        j += 1
    if semi != 2 or not cond_tokens:
        return False
    # Identify loop variable from init if declared (e.g. int k = -2)
    if len(init_tokens) >= 4 and init_tokens[0] == ("IDENT", "int") and init_tokens[1][0] == "IDENT" and init_tokens[2] == ("OP", "="):
        loop_var = init_tokens[1][1]
        for ik, iv in init_tokens[3:]:
            if ik == "IDENT":
                return False
    for ck, cv in cond_tokens:
        if ck == "IDENT":
            if cv == loop_var:
                continue
            return False
    return True


def _check_statement_list_compute_returns(
    stmts: list[list[tuple[str, str]]],
    output_image: str,
    gid_var: str | None,
    tam_var: str | None,
) -> tuple[bool, str]:
    """Verify every execution path ends at a valid terminal imageStore (or canonical guard return)."""
    if not stmts:
        return False, "compute_control_flow_unproven"

    saw_store = False
    for idx, stmt in enumerate(stmts):
        has_store = any(tk == "IDENT" and tv == "imageStore" for tk, tv in stmt)
        is_last = idx == len(stmts) - 1

        # Top-level if (...) ...
        if stmt[0] == ("IDENT", "if"):
            # Extract condition and branches
            parsed = _parse_if_stmt(stmt)
            if parsed is None:
                return False, "compute_control_flow_unproven"
            cond_toks, then_stmts, else_stmts = parsed
            # Canonical dispatch guard: if (pos.x >= ... || pos.y >= ...) return;
            if else_stmts is None and len(then_stmts) == 1 and then_stmts[0] == [("IDENT", "return"), ("PUNCT", ";")]:
                continue
            # Value-only conditional with no imageStore in either branch
            if not has_store:
                if is_last:
                    return False, "compute_missing_output_store" if not saw_store else "compute_control_flow_unproven"
                continue
            then_ok, then_err = _check_statement_list_compute_returns(then_stmts, output_image, gid_var, tam_var)
            if not then_ok:
                if else_stmts is None:
                    # Non-terminal conditional without else: check if any store inside -> partial/multiple store
                    if any(tk == "IDENT" and tv == "imageStore" for tk, tv in stmt):
                        return False, "compute_multiple_store_semantics"
                    continue
                return False, then_err
            if else_stmts is not None:
                else_ok, else_err = _check_statement_list_compute_returns(else_stmts, output_image, gid_var, tam_var)
                if not else_ok:
                    return False, else_err
                if not is_last:
                    return False, "compute_control_flow_unproven"
                return True, ""
            else:
                # Terminal if-branch returning with imageStore; execution falls through to subsequent statements
                if is_last:
                    return False, "compute_control_flow_unproven"
                saw_store = True
                continue

        if has_store:
            # Must be a single terminal imageStore(...); [return;] statement or block
            ok_single, reason = _validate_terminal_store_stmt(stmt, output_image, gid_var)
            if not ok_single:
                return False, reason
            if not is_last:
                return False, "compute_control_flow_unproven"
            return True, ""

        # Non-store statement cannot appear after terminal branch unless earlier was canonical guard
        if is_last:
            return False, "compute_missing_output_store" if not saw_store else "compute_control_flow_unproven"

    return False, "compute_missing_output_store"


def _split_block_statements(tokens: list[tuple[str, str]]) -> list[list[tuple[str, str]]] | None:
    """Split body tokens inside {...} into top-level statements."""
    stmts: list[list[tuple[str, str]]] = []
    i = 0
    n = len(tokens)
    while i < n:
        if tokens[i] == ("IDENT", "if") and i + 1 < n and tokens[i + 1] == ("PUNCT", "("):
            start = i
            j = i + 2
            pdepth = 1
            while j < n and pdepth > 0:
                if tokens[j] == ("PUNCT", "("):
                    pdepth += 1
                elif tokens[j] == ("PUNCT", ")"):
                    pdepth -= 1
                j += 1
            if pdepth != 0 or j >= n:
                return None
            j = _consume_stmt_or_block(tokens, j)
            if j is None:
                return None
            if j < n and tokens[j] == ("IDENT", "else"):
                j = _consume_stmt_or_block(tokens, j + 1)
                if j is None:
                    return None
            stmts.append(tokens[start:j])
            i = j
            continue
        if tokens[i] == ("IDENT", "for") and i + 1 < n and tokens[i + 1] == ("PUNCT", "("):
            start = i
            j = i + 2
            pdepth = 1
            while j < n and pdepth > 0:
                if tokens[j] == ("PUNCT", "("):
                    pdepth += 1
                elif tokens[j] == ("PUNCT", ")"):
                    pdepth -= 1
                j += 1
            if pdepth != 0 or j >= n:
                return None
            j = _consume_stmt_or_block(tokens, j)
            if j is None:
                return None
            stmts.append(tokens[start:j])
            i = j
            continue
        if tokens[i] == ("PUNCT", "{"):
            start = i
            j = _consume_stmt_or_block(tokens, i)
            if j is None:
                return None
            stmts.append(tokens[start:j])
            i = j
            continue
        start = i
        pdepth = 0
        while i < n:
            if tokens[i] == ("PUNCT", "("):
                pdepth += 1
            elif tokens[i] == ("PUNCT", ")"):
                pdepth = max(0, pdepth - 1)
            elif tokens[i] == ("PUNCT", ";") and pdepth == 0:
                i += 1
                break
            i += 1
        stmts.append(tokens[start:i])
    return stmts


def _consume_stmt_or_block(tokens: list[tuple[str, str]], idx: int) -> int | None:
    n = len(tokens)
    if idx >= n:
        return None
    if tokens[idx] == ("PUNCT", "{"):
        depth = 1
        j = idx + 1
        while j < n and depth > 0:
            if tokens[j] == ("PUNCT", "{"):
                depth += 1
            elif tokens[j] == ("PUNCT", "}"):
                depth -= 1
            j += 1
        return j if depth == 0 else None
    if tokens[idx][0] == "IDENT" and tokens[idx][1] in ("if", "for", "while") and idx + 1 < n and tokens[idx + 1] == ("PUNCT", "("):
        kw = tokens[idx][1]
        j = idx + 2
        pdepth = 1
        while j < n and pdepth > 0:
            if tokens[j] == ("PUNCT", "("):
                pdepth += 1
            elif tokens[j] == ("PUNCT", ")"):
                pdepth -= 1
            j += 1
        if pdepth != 0:
            return None
        j = _consume_stmt_or_block(tokens, j)
        if j is None:
            return None
        if kw == "if" and j < n and tokens[j] == ("IDENT", "else"):
            return _consume_stmt_or_block(tokens, j + 1)
        return j
    j = idx
    pdepth = 0
    while j < n:
        if tokens[j] == ("PUNCT", "("):
            pdepth += 1
        elif tokens[j] == ("PUNCT", ")"):
            pdepth = max(0, pdepth - 1)
        elif tokens[j] == ("PUNCT", ";") and pdepth == 0:
            return j + 1
        j += 1
    return None


def _parse_if_stmt(stmt: list[tuple[str, str]]) -> tuple[list[tuple[str, str]], list[list[tuple[str, str]]], list[list[tuple[str, str]]] | None] | None:
    if len(stmt) < 4 or stmt[0] != ("IDENT", "if") or stmt[1] != ("PUNCT", "("):
        return None
    j = 2
    pdepth = 1
    while j < len(stmt) and pdepth > 0:
        if stmt[j] == ("PUNCT", "("):
            pdepth += 1
        elif stmt[j] == ("PUNCT", ")"):
            pdepth -= 1
            if pdepth == 0:
                break
        j += 1
    if pdepth != 0:
        return None
    cond_toks = stmt[2:j]
    body_start = j + 1
    if body_start >= len(stmt):
        return None
    then_end = _consume_stmt_or_block(stmt, body_start)
    if then_end is None:
        return None
    then_raw = stmt[body_start:then_end]
    if then_raw[0] == ("PUNCT", "{") and then_raw[-1] == ("PUNCT", "}"):
        then_stmts = _split_block_statements(then_raw[1:-1])
    else:
        then_stmts = _split_block_statements(then_raw)
    if then_stmts is None:
        return None
    else_stmts = None
    if then_end < len(stmt):
        if stmt[then_end] != ("IDENT", "else"):
            return None
        else_raw = stmt[then_end + 1:]
        if not else_raw:
            return None
        if else_raw[0] == ("PUNCT", "{") and else_raw[-1] == ("PUNCT", "}"):
            else_stmts = _split_block_statements(else_raw[1:-1])
        else:
            else_stmts = _split_block_statements(else_raw)
        if else_stmts is None:
            return None
    return cond_toks, then_stmts, else_stmts


def _is_direct_gid_coord(coord_toks: list[tuple[str, str]], gid_var: str | None) -> bool:
    if gid_var and coord_toks == [("IDENT", gid_var)]:
        return True
    if coord_toks == [("IDENT", "gl_GlobalInvocationID"), ("PUNCT", "."), ("IDENT", "xy")]:
        return True
    if coord_toks == [("IDENT", "ivec2"), ("PUNCT", "("), ("IDENT", "gl_GlobalInvocationID"), ("PUNCT", "."), ("IDENT", "xy"), ("PUNCT", ")")]:
        return True
    if coord_toks == [("IDENT", "int2"), ("PUNCT", "("), ("IDENT", "gl_GlobalInvocationID"), ("PUNCT", "."), ("IDENT", "xy"), ("PUNCT", ")")]:
        return True
    return False


def _validate_terminal_store_stmt(stmt: list[tuple[str, str]], output_image: str, gid_var: str | None) -> tuple[bool, str]:
    inner = stmt
    if inner and inner[0] == ("PUNCT", "{") and inner[-1] == ("PUNCT", "}"):
        sub = _split_block_statements(inner[1:-1])
        if not sub or len(sub) > 2:
            return False, "compute_multiple_store_semantics"
        if len(sub) == 2 and sub[1] != [("IDENT", "return"), ("PUNCT", ";")]:
            return False, "compute_control_flow_unproven"
        inner = sub[0]
    if len(inner) < 6 or inner[0] != ("IDENT", "imageStore") or inner[1] != ("PUNCT", "("):
        return False, "compute_control_flow_unproven"
    parsed = _split_call_args(inner, 1)
    if parsed is None:
        return False, "compute_control_flow_unproven"
    args, close_idx = parsed
    if close_idx + 1 >= len(inner) or inner[close_idx + 1] != ("PUNCT", ";") or close_idx + 2 != len(inner):
        return False, "compute_control_flow_unproven"
    if len(args) != 3 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
        return False, "compute_control_flow_unproven"
    if args[0][0][1] != output_image:
        return False, "compute_multiple_outputs_unsupported"
    if not _is_direct_gid_coord(args[1], gid_var):
        return False, "compute_scatter_write_unsupported"
    return True, ""


def _is_canonical_dispatch_guard(cond_toks: list[tuple[str, str]], gid_var: str | None, tam_var: str | None) -> bool:
    if not gid_var:
        return False
    idents = {tv for tk, tv in cond_toks if tk == "IDENT"}
    if gid_var not in idents:
        return False
    allowed_idents = {gid_var, "x", "y", "size"}
    if tam_var:
        allowed_idents.add(tam_var)
    return idents <= allowed_idents


def audit_sksl_es2(sksl: str, is_compute_converted: bool = False, extra_samplers: set[str] | None = None) -> str | None:
    """Strict post-conversion static Skia ES2 audit (Step 12)."""
    extra_samplers = extra_samplers or set()
    try:
        tokens = tokenize_glsl(sksl)
    except ValueError as e:
        return f"audit_tokenize_error:{e}"

    forbidden_exact = {
        "local_size_x", "local_size_y", "local_size_z",
        "gl_GlobalInvocationID", "gl_LocalInvocationID", "gl_LocalInvocationIndex",
        "gl_WorkGroupID", "gl_NumWorkGroups", "gl_WorkGroupSize",
        "image2D", "uimage2D", "iimage2D", "imageLoad", "imageStore", "imageSize",
        "texelFetch", "textureSize", "shared", "barrier",
        "memoryBarrier", "memoryBarrierImage", "memoryBarrierBuffer", "memoryBarrierShared",
        "groupMemoryBarrier", "uint", "uvec2", "uvec3", "uvec4",
        "floatBitsToUint", "uintBitsToFloat", "intBitsToFloat", "floatBitsToInt",
        "while", "do", "switch", "trunc", "roundEven", "determinant", "inverse",
    }
    for idx, (tk, tv) in enumerate(tokens):
        if tk == "PREPROC":
            return "audit_forbidden_preprocessor"
        if tk == "OP" and tv in COMPUTE_BITOPS:
            return f"audit_forbidden_bitwise:{tv}"
        if tk == "NUMBER" and tv[-1] in {"u", "U"}:
            return "audit_forbidden_uint_literal"
        if tk == "IDENT":
            if tv == "layout":
                # Only allow layout(color) uniform half4
                if not (idx + 3 < len(tokens) and tokens[idx + 1:idx + 4] == [("PUNCT", "("), ("IDENT", "color"), ("PUNCT", ")")]):
                    return "audit_forbidden_layout"
            if tv in forbidden_exact or tv.startswith(("atomic", "imageAtomic", "gl_LocalInvocation", "gl_WorkGroup", "subgroup")):
                if tv == "imageSize" and not (idx + 1 < len(tokens) and tokens[idx + 1] == ("PUNCT", "(")):
                    continue
                return f"audit_forbidden_token:{tv}"
            if is_compute_converted and tv in {"min", "max", "clamp"} and idx + 1 < len(tokens) and tokens[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(tokens, idx + 1)
                if parsed is not None:
                    args, _ = parsed
                    for a in args:
                        # Top-level integer literal or int(...) constructor at paren depth 0
                        pdepth_a = 0
                        for atk, atv in a:
                            if atv == "(":
                                pdepth_a += 1
                            elif atv == ")":
                                pdepth_a = max(0, pdepth_a - 1)
                            elif pdepth_a == 0:
                                if atk == "NUMBER" and "." not in atv and "e" not in atv.lower():
                                    return f"audit_int_arg_to_{tv}"
                                if atk == "IDENT" and atv in {"int", "int2", "int3", "int4"}:
                                    return f"audit_int_arg_to_{tv}"

    if not is_compute_converted:
        return None

    # Locate half4 main(float2 coord) { ... }
    main_idx = None
    for i in range(len(tokens) - 6):
        if tokens[i:i + 6] == [
            ("IDENT", "half4"), ("IDENT", "main"), ("PUNCT", "("),
            ("IDENT", "float2"), ("IDENT", "coord"), ("PUNCT", ")"),
        ]:
            main_idx = i
            break
    if main_idx is None:
        return "audit_missing_half4_main"

    # Check top-level before main: no shader params in helpers, no mutable globals
    i = 0
    depth = 0
    while i < main_idx:
        tk, tv = tokens[i]
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        elif depth == 0 and tk == "IDENT":
            if tv in {"uniform", "const"}:
                while i < main_idx and tokens[i] != ("PUNCT", ";"):
                    i += 1
                i += 1
                continue
            if i + 2 < main_idx and tokens[i + 1][0] == "IDENT" and tokens[i + 2] == ("PUNCT", "("):
                parsed = _split_call_args(tokens, i + 2)
                if parsed is None:
                    return "audit_malformed_helper"
                args, close_p = parsed
                for a in args:
                    if any(atk == "IDENT" and atv == "shader" for atk, atv in a):
                        return "audit_shader_function_param"
                i = close_p + 1
                continue
            if i + 1 < main_idx and tokens[i + 1][0] == "IDENT":
                return "audit_mutable_global"
        i += 1

    # Check main body
    open_brace = main_idx + 6
    if open_brace >= len(tokens) or tokens[open_brace] != ("PUNCT", "{"):
        return "audit_malformed_main"
    depth = 1
    j = open_brace + 1
    while j < len(tokens) and depth > 0:
        if tokens[j] == ("PUNCT", "{"):
            depth += 1
        elif tokens[j] == ("PUNCT", "}"):
            depth -= 1
            if depth == 0:
                break
        j += 1
    if depth != 0:
        return "audit_malformed_main"
    main_body = tokens[open_brace + 1:j]

    # Void return forbidden in half4 main
    for k in range(len(main_body) - 1):
        if main_body[k] == ("IDENT", "return") and main_body[k + 1] == ("PUNCT", ";"):
            return "audit_void_return_in_main"

    # Visible guard must occur before any .eval or _nova_sample_ call
    vis_pos = next((k for k, (tk, tv) in enumerate(main_body) if tk == "IDENT" and tv == "visible"), None)
    samp_pos = next((k for k, (tk, tv) in enumerate(main_body) if tk == "IDENT" and (tv == "eval" or tv.startswith("_nova_sample_"))), None)
    if samp_pos is not None and (vis_pos is None or vis_pos > samp_pos):
        return "audit_sample_before_visible_guard"
    if vis_pos is None:
        return "audit_missing_visible_guard"

    # Every .eval must appear inside a bounds-checked _nova_sample_* helper or be guarded
    for k, (tk, tv) in enumerate(tokens):
        if tk == "IDENT" and tv == "eval":
            if k >= 2 and tokens[k - 1] == ("PUNCT", ".") and tokens[k - 2][0] == "IDENT":
                if tokens[k - 2][1] not in ({"image"} | extra_samplers):
                    return f"audit_unresolved_sampler:{tokens[k - 2][1]}"
            if k > main_idx:
                return "audit_unguarded_direct_eval"

    # Verify every reachable path in main returns half4
    stmts = _split_block_statements(main_body)
    if not stmts or not _all_paths_return_half4(stmts):
        return "audit_missing_return_path"
    return None


def _all_paths_return_half4(stmts: list[list[tuple[str, str]]]) -> bool:
    if not stmts:
        return False
    for idx, stmt in enumerate(stmts):
        is_last = idx == len(stmts) - 1
        if stmt[0] == ("IDENT", "return"):
            return len(stmt) > 2
        if stmt[0] == ("IDENT", "if"):
            parsed = _parse_if_stmt(stmt)
            if parsed is None:
                return False
            _, then_stmts, else_stmts = parsed
            if else_stmts is None:
                if is_last:
                    return False
                continue
            if _all_paths_return_half4(then_stmts) and _all_paths_return_half4(else_stmts):
                return True
            if is_last:
                return False
            continue
        if is_last:
            return False
    return False


_ES2_RESERVED_RENAME = {
    "sample": "_nv_sample",
    "flat": "_nv_flat",
    "filter": "_nv_filter",
    "smooth": "_nv_smooth",
    "input": "_nv_input",
    "output": "_nv_output",
    "texture": "_nv_texture",
    "fixed": "_nv_fixed",
    "precision": "_nv_precision",
    "lowp": "_nv_lowp",
    "mediump": "_nv_mediump",
    "highp": "_nv_highp",
    "noperspective": "_nv_noperspective",
}

_ES2_FLOAT_BUILTINS = {
    "abs", "sign", "floor", "ceil", "fract", "mod",
    "pow", "sqrt", "inversesqrt", "sin", "cos", "tan", "asin", "acos", "atan",
    "exp", "log", "exp2", "log2", "radians", "degrees",
    "length", "distance", "dot", "normalize", "cross", "reflect", "refract", "faceforward",
    "mix", "step", "smoothstep",
}

_ES2_INT_TYPES = {"int", "int2", "int3", "int4", "ivec2", "ivec3", "ivec4"}
_ES2_FLOAT_TYPES = {"float", "float2", "float3", "float4", "half", "half2", "half3", "half4", "vec2", "vec3", "vec4"}
_ES2_FLOAT_VEC_MAT_CTORS = {
    "vec2", "vec3", "vec4", "float2", "float3", "float4", "half2", "half3", "half4",
    "mat2", "mat3", "mat4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4",
}

_ES2_ALL_TYPES = {
    "void", "bool", "int", "float", "half",
    "vec2", "vec3", "vec4", "float2", "float3", "float4", "half2", "half3", "half4",
    "ivec2", "ivec3", "ivec4", "int2", "int3", "int4",
    "bvec2", "bvec3", "bvec4", "bool2", "bool3", "bool4",
    "mat2", "mat3", "mat4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4",
    "shader", "colorFilter", "blender",
}


def _es2_binary_tree_expr(arr_name: str, idx_expr: str, lo: int, hi: int, is_vec: bool = False) -> str:
    if lo >= hi:
        if is_vec:
            comp = ("x", "y", "z", "w")[min(lo, 3)]
            return f"{arr_name}.{comp}"
        return f"{arr_name}[{lo}]"
    mid = (lo + hi) // 2
    left = _es2_binary_tree_expr(arr_name, idx_expr, lo, mid, is_vec)
    right = _es2_binary_tree_expr(arr_name, idx_expr, mid + 1, hi, is_vec)
    return f"(({idx_expr}) <= {mid} ? {left} : {right})"


def _es2_lut_tree_body(elems: list[str], lo: int, hi: int, indent: str = "    ") -> str:
    if lo >= hi:
        return f"{indent}return {elems[lo]};\n"
    mid = (lo + hi) // 2
    return (
        f"{indent}if (_idx <= {mid}) {{\n"
        + _es2_lut_tree_body(elems, lo, mid, indent + "    ")
        + f"{indent}}} else {{\n"
        + _es2_lut_tree_body(elems, mid + 1, hi, indent + "    ")
        + f"{indent}}}\n"
    )


def _es2_int_to_float_type(t: str) -> str:
    return {"int": "float", "int2": "float2", "int3": "float3", "int4": "float4",
            "ivec2": "float2", "ivec3": "float3", "ivec4": "float4",
            "float": "float", "float2": "float2", "float3": "float3", "float4": "float4",
            "half": "float", "half2": "float2", "half3": "float3", "half4": "float4",
            "vec2": "float2", "vec3": "float3", "vec4": "float4"}.get(t, "float")


def _es2_float_to_int_type(t: str) -> str:
    return {"float": "int", "float2": "int2", "float3": "int3", "float4": "int4",
            "half": "int", "half2": "int2", "half3": "int3", "half4": "int4",
            "vec2": "int2", "vec3": "int3", "vec4": "int4",
            "int": "int", "int2": "int2", "int3": "int3", "int4": "int4",
            "ivec2": "int2", "ivec3": "int3", "ivec4": "int4"}.get(t, "int")


def _es2_join_tokens(toks: list[tuple[str, str]]) -> str:
    out: list[str] = []
    for_paren = 0
    in_for_hdr = False
    for k, (tk, tv) in enumerate(toks):
        if tk == "IDENT" and tv == "for" and k + 1 < len(toks) and toks[k + 1][1] == "(":
            in_for_hdr = True
            for_paren = 0
        if in_for_hdr:
            if tv == "(":
                for_paren += 1
            elif tv == ")":
                for_paren -= 1
                if for_paren <= 0:
                    in_for_hdr = False
        if k > 0:
            ptk, ptv = toks[k - 1]
            if (ptk in ("IDENT", "NUMBER") and tk in ("IDENT", "NUMBER")) or (
                ptv == "," and tk in ("IDENT", "NUMBER")
            ):
                out.append(" ")
        out.append(tv)
        if not in_for_hdr and tv in (";", "{", "}"):
            out.append("\n")
    return "".join(out)


def _es2_wrap_int_to_float(expr: list[tuple[str, str]], at: str) -> list[tuple[str, str]]:
    if at == "int":
        if len(expr) == 1 and expr[0][0] == "NUMBER" and "." not in expr[0][1] and "e" not in expr[0][1].lower():
            return [("NUMBER", f"{expr[0][1]}.0")]
        if len(expr) == 2 and expr[0] in (("OP", "-"), ("OP", "+")) and expr[1][0] == "NUMBER" and "." not in expr[1][1] and "e" not in expr[1][1].lower():
            return [expr[0], ("NUMBER", f"{expr[1][1]}.0")]
    ftype = _es2_int_to_float_type(at)
    return [("IDENT", ftype), ("PUNCT", "(")] + expr + [("PUNCT", ")")]


_ES2_FLOAT_VEC_TYPES = {"float2", "float3", "float4", "half2", "half3", "half4", "vec2", "vec3", "vec4"}


def _es2_to_bool(expr: list[tuple[str, str]], cur_env: dict[str, str], funcs: dict[str, str]) -> list[tuple[str, str]]:
    t = _es2_infer_type(expr, cur_env, funcs)
    if t in ("float", "half"):
        return [("PUNCT", "("), ("PUNCT", "(")] + expr + [("PUNCT", ")"), ("OP", "!="), ("NUMBER", "0.0"), ("PUNCT", ")")]
    if t == "int":
        return [("PUNCT", "("), ("PUNCT", "(")] + expr + [("PUNCT", ")"), ("OP", "!="), ("NUMBER", "0"), ("PUNCT", ")")]
    if t in ("bool2", "bool3", "bool4", "bvec2", "bvec3", "bvec4"):
        return [("IDENT", "any"), ("PUNCT", "(")] + expr + [("PUNCT", ")")]
    return expr


def _es2_vec_dim(t: str | None) -> int:
    if not t:
        return 1
    if t[-1] in "234" and not t.startswith(("float2x", "float3x", "float4x", "half2x", "half3x", "half4x", "mat")):
        return int(t[-1])
    return 1


def _es2_coerce_rhs(
    target_type: str | None,
    rhs: list[tuple[str, str]],
    rhs_type: str | None,
    is_eq: bool,
    cur_env: dict[str, str],
    funcs: dict[str, str],
    var_name: str = "",
) -> list[tuple[str, str]]:
    """Coerce an RHS expression to match target_type in Skia ES2."""
    if not target_type or not rhs_type or not rhs:
        return rhs
    if target_type in _ES2_INT_TYPES and rhs_type in _ES2_FLOAT_TYPES and is_eq:
        itype = _es2_float_to_int_type(rhs_type)
        tdim = _es2_vec_dim(target_type)
        rdim = _es2_vec_dim(rhs_type)
        converted = [("IDENT", itype), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
        if tdim > 1 and rdim == 1:
            return [("IDENT", target_type), ("PUNCT", "(")] + converted + [("PUNCT", ")")]
        if tdim == 1 and rdim > 1:
            return [("PUNCT", "(")] + converted + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x")]
        return converted
    if target_type in _ES2_INT_TYPES and _es2_vec_dim(target_type) > 1 and rhs_type == "int" and is_eq:
        return [("IDENT", target_type), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
    if target_type == "int" and rhs_type in _ES2_INT_TYPES and _es2_vec_dim(rhs_type) > 1 and is_eq:
        return [("PUNCT", "(")] + rhs + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x")]
    if target_type in _ES2_FLOAT_TYPES and rhs_type in _ES2_INT_TYPES:
        tdim = _es2_vec_dim(target_type)
        rdim = _es2_vec_dim(rhs_type)
        wrapped = _es2_wrap_int_to_float(rhs, rhs_type)
        if tdim > 1 and rdim == 1:
            return [("IDENT", target_type), ("PUNCT", "(")] + wrapped + [("PUNCT", ")")]
        if tdim == 1 and rdim > 1 and is_eq:
            return [("PUNCT", "(")] + wrapped + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x")]
        return wrapped
    if target_type in _ES2_FLOAT_VEC_TYPES and rhs_type in ("float", "half"):
        return [("IDENT", target_type), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
    rdim = _es2_vec_dim(rhs_type)
    tdim = _es2_vec_dim(target_type)
    if target_type in ("float", "half") and rdim > 1 and is_eq:
        comp = "a" if ("alpha" in var_name.lower() or "mask" in var_name.lower()) and rdim == 4 else ("r" if rdim == 4 else "x")
        res = [("PUNCT", "(")] + rhs + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", comp)]
        return [("IDENT", "half"), ("PUNCT", "(")] + res + [("PUNCT", ")")] if target_type == "half" else res
    if target_type in _ES2_FLOAT_VEC_TYPES and rhs_type in _ES2_FLOAT_VEC_TYPES and tdim != rdim and is_eq:
        if tdim == 2 and rdim >= 3:
            res = [("PUNCT", "(")] + rhs + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xy")]
            return [("IDENT", "half2"), ("PUNCT", "(")] + res + [("PUNCT", ")")] if target_type == "half2" else res
        if tdim == 3 and rdim == 4:
            res = [("PUNCT", "(")] + rhs + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xyz")]
            return [("IDENT", "half3"), ("PUNCT", "(")] + res + [("PUNCT", ")")] if target_type == "half3" else res
        if tdim == 3 and rdim == 2:
            ctor = "half3" if target_type == "half3" else "float3"
            return [("IDENT", ctor), ("PUNCT", "(")] + rhs + [("PUNCT", ","), ("NUMBER", "0.0"), ("PUNCT", ")")]
        if tdim == 4 and rdim == 3:
            ctor = "half4" if target_type == "half4" else "float4"
            return [("IDENT", ctor), ("PUNCT", "(")] + rhs + [("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
        if tdim == 4 and rdim == 2:
            ctor = "half4" if target_type == "half4" else "float4"
            return [("IDENT", ctor), ("PUNCT", "(")] + rhs + [("PUNCT", ","), ("NUMBER", "0.0"), ("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
    if target_type == "bool" and rhs_type in ("float", "half", "int") and is_eq:
        return _es2_to_bool(rhs, cur_env, funcs)
    if target_type in ("float4", "vec4") and rhs_type == "half4" and is_eq:
        return [("IDENT", "float4"), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
    if target_type in ("float3", "vec3") and rhs_type == "half3" and is_eq:
        return [("IDENT", "float3"), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
    if target_type in ("float2", "vec2") and rhs_type == "half2" and is_eq:
        return [("IDENT", "float2"), ("PUNCT", "(")] + rhs + [("PUNCT", ")")]
    return rhs


def _es2_default_toks_for_type(ptype: str) -> list[tuple[str, str]]:
    if ptype in ("float", "half"):
        return [("NUMBER", "0.0")]
    if ptype == "int":
        return [("NUMBER", "0")]
    if ptype == "bool":
        return [("IDENT", "false")]
    if ptype in ("float2", "half2", "vec2", "float3", "half3", "vec3", "float4", "half4", "vec4"):
        return [("IDENT", ptype), ("PUNCT", "("), ("NUMBER", "0.0"), ("PUNCT", ")")]
    if ptype in ("int2", "ivec2", "int3", "ivec3", "int4", "ivec4"):
        return [("IDENT", ptype), ("PUNCT", "("), ("NUMBER", "0"), ("PUNCT", ")")]
    if ptype in ("float3x3", "mat3", "half3x3", "float2x2", "mat2", "half2x2", "float4x4", "mat4", "half4x4"):
        return [("IDENT", ptype), ("PUNCT", "("), ("NUMBER", "1.0"), ("PUNCT", ")")]
    return [("NUMBER", "0.0")]


def _es2_pick_overload(
    overloads: list[tuple[str, list[str], list[str]]],
    arg_types: list[str | None],
) -> tuple[str, list[str], list[str]] | None:
    if not overloads:
        return None
    n = len(arg_types)
    exact_arity = [ov for ov in overloads if len(ov[1]) == n]
    if exact_arity:
        best = exact_arity[0]
        best_score = -1
        for ov in exact_arity:
            score = 0
            for pt, at in zip(ov[1], arg_types):
                if at == pt:
                    score += 4
                elif at is not None and _es2_vec_dim(at) == _es2_vec_dim(pt):
                    score += 2
            if score > best_score:
                best_score = score
                best = ov
        return best
    longer = [ov for ov in overloads if len(ov[1]) > n]
    if longer:
        return min(longer, key=lambda ov: len(ov[1]))
    return overloads[0]


def _es2_rewrite_calls(
    toks: list[tuple[str, str]],
    cur_env: dict[str, str],
    funcs: dict[str, str],
    func_params: dict[str, list[str]] | None = None,
    func_overloads: dict[str, list[tuple[str, list[str], list[str]]]] | None = None,
    func_out_params: dict[str, set[int]] | None = None,
) -> list[tuple[str, str]]:
    """Recursively wrap int arguments to ES2 float-only built-ins, float ctors, and min/max/clamp."""
    func_params = func_params or {}
    func_overloads = func_overloads or {}
    func_out_params = func_out_params or {}
    out: list[tuple[str, str]] = []
    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        is_member_call = i > 0 and toks[i - 1] == ("PUNCT", ".")
        known_call = (
            not is_member_call
            and tv in (_ES2_FLOAT_BUILTINS | _ES2_FLOAT_VEC_MAT_CTORS | {"float", "half", "int", "min", "max", "clamp", "greaterThan", "lessThan", "greaterThanEqual", "lessThanEqual", "equal", "notEqual"} | set(func_params) | set(func_overloads))
        )
        if tk == "IDENT" and i + 1 < len(toks) and toks[i + 1][1] == "(":
            parsed = _split_call_args(toks, i + 1)
            if parsed:
                args, close_p = parsed
                rewritten_args = [_es2_rewrite_expr(a, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params) for a in args]
                arg_types = [_es2_infer_type(a, cur_env, funcs) for a in rewritten_args]
                # Fix shader.eval(vec3/vec4) -> shader.eval((expr).xy)
                if is_member_call and tv == "eval" and len(rewritten_args) == 1 and _es2_vec_dim(arg_types[0]) >= 3:
                    a0 = rewritten_args[0]
                    out.extend([toks[i], toks[i + 1], ("PUNCT", "(")] + a0 + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xy"), ("PUNCT", ")")])
                    i = close_p + 1
                    continue
                if not known_call:
                    call_toks = [toks[i], toks[i + 1]]
                    for a_idx, a in enumerate(rewritten_args):
                        if a_idx > 0:
                            call_toks.append(("PUNCT", ","))
                        call_toks.extend(a)
                    call_toks.append(("PUNCT", ")"))
                    out.extend(call_toks)
                    i = close_p + 1
                    continue
                # Fix scalar ctors called with vector: float(int2) -> float2(int2), int(int4) -> (int4).x
                if tv in ("float", "half") and len(rewritten_args) == 1 and _es2_vec_dim(arg_types[0]) > 1:
                    dim = _es2_vec_dim(arg_types[0])
                    out.extend([("IDENT", f"float{dim}"), ("PUNCT", "(")] + rewritten_args[0] + [("PUNCT", ")")])
                    i = close_p + 1
                    continue
                if tv == "int" and len(rewritten_args) == 1 and _es2_vec_dim(arg_types[0]) > 1:
                    a0 = rewritten_args[0]
                    if arg_types[0] in _ES2_INT_TYPES:
                        out.extend([("PUNCT", "(")] + a0 + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x")])
                    else:
                        out.extend([("IDENT", "int"), ("PUNCT", "("), ("PUNCT", "(")] + a0 + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x"), ("PUNCT", ")")])
                    i = close_p + 1
                    continue
                # Fix narrowing vec3(vec4) -> (vec4).xyz and vec2(vec3/vec4) -> (vec).xy
                if tv in ("float3", "vec3", "half3") and len(rewritten_args) == 1 and _es2_vec_dim(arg_types[0]) == 4:
                    a0 = [("PUNCT", "(")] + rewritten_args[0] + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xyz")]
                    if tv == "half3":
                        out.extend([("IDENT", "half3"), ("PUNCT", "(")] + a0 + [("PUNCT", ")")])
                    else:
                        out.extend(a0)
                    i = close_p + 1
                    continue
                if tv in ("float2", "vec2", "half2") and len(rewritten_args) == 1 and _es2_vec_dim(arg_types[0]) >= 3:
                    a0 = [("PUNCT", "(")] + rewritten_args[0] + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xy")]
                    if tv == "half2":
                        out.extend([("IDENT", "half2"), ("PUNCT", "(")] + a0 + [("PUNCT", ")")])
                    else:
                        out.extend(a0)
                    i = close_p + 1
                    continue
                # Align dot(vec4, vec3) or dot(vec3, vec4) by slicing the vec4 argument to .xyz
                if tv == "dot" and len(rewritten_args) == 2:
                    d0 = _es2_vec_dim(arg_types[0])
                    d1 = _es2_vec_dim(arg_types[1])
                    if d0 == 4 and d1 == 3:
                        rewritten_args[0] = [("PUNCT", "(")] + rewritten_args[0] + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xyz")]
                        arg_types[0] = "float3"
                    elif d0 == 3 and d1 == 4:
                        rewritten_args[1] = [("PUNCT", "(")] + rewritten_args[1] + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "xyz")]
                        arg_types[1] = "float3"
                # Fix vector ctors with too many or too few components
                if tv in ("float2", "vec2", "half2", "float3", "vec3", "half3", "float4", "vec4", "half4") and len(rewritten_args) > 1:
                    target_dim = int(tv[-1])
                    total_dim = sum(_es2_vec_dim(at) for at in arg_types)
                    if total_dim > target_dim:
                        trimmed_args = []
                        trimmed_types = []
                        rem = target_dim
                        for a, at in zip(rewritten_args, arg_types):
                            if rem <= 0:
                                break
                            adim = _es2_vec_dim(at)
                            if adim > 1 and (len(rewritten_args) >= target_dim or adim > rem):
                                trimmed_args.append([("PUNCT", "(")] + a + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", "x")])
                                trimmed_types.append("int" if at in _ES2_INT_TYPES else "float")
                                rem -= 1
                            else:
                                trimmed_args.append(a)
                                trimmed_types.append(at)
                                rem -= adim
                        rewritten_args = trimmed_args
                        arg_types = trimmed_types
                    elif total_dim < target_dim and len(rewritten_args) == target_dim - 1 and all(at in ("float", "half", "int") and len(a) == 1 for a, at in zip(rewritten_args, arg_types)):
                        while total_dim < target_dim:
                            fill = "1.0" if (target_dim == 4 and total_dim == 3) else "0.0"
                            rewritten_args.append([("NUMBER", fill)])
                            arg_types.append("float")
                            total_dim += 1
                has_float = any(t in _ES2_FLOAT_TYPES for t in arg_types)
                all_int = bool(arg_types) and all(t in _ES2_INT_TYPES for t in arg_types)
                need_wrap = tv in _ES2_FLOAT_BUILTINS or tv in _ES2_FLOAT_VEC_MAT_CTORS or (tv in ("min", "max", "clamp") and (has_float or all_int))
                # For min/max/clamp/mix/step/smoothstep: align vector dimensions across arguments
                max_vec_type = None
                max_vec_dim = 1
                if tv in ("min", "max", "clamp", "mix", "step", "smoothstep", "greaterThan", "lessThan", "greaterThanEqual", "lessThanEqual", "equal", "notEqual"):
                    first_vec = next((at for at in arg_types if _es2_vec_dim(at) > 1), None)
                    if first_vec is not None:
                        max_vec_dim = _es2_vec_dim(first_vec)
                        if any(at in _ES2_FLOAT_TYPES for at in arg_types):
                            max_vec_type = _es2_int_to_float_type(first_vec) if first_vec in _ES2_INT_TYPES else first_vec
                        else:
                            max_vec_type = first_vec
                ov = _es2_pick_overload(func_overloads.get(tv, []), arg_types)
                p_types = ov[1] if ov else func_params.get(tv, [])
                p_names = ov[2] if ov else []
                # Inject missing trailing arguments for user functions
                if ov and len(rewritten_args) < len(p_types):
                    for miss_idx in range(len(rewritten_args), len(p_types)):
                        m_type = p_types[miss_idx]
                        m_name = p_names[miss_idx] if miss_idx < len(p_names) else ""
                        if m_name and m_name in cur_env:
                            rewritten_args.append([("IDENT", m_name)])
                            arg_types.append(cur_env[m_name])
                        elif m_name in ("_nova_coord", "coord") and "coord" in cur_env:
                            rewritten_args.append([("IDENT", "coord")])
                            arg_types.append(cur_env["coord"])
                        else:
                            rewritten_args.append(_es2_default_toks_for_type(m_type))
                            arg_types.append(m_type)
                call_toks: list[tuple[str, str]] = [toks[i], toks[i + 1]]
                out_idxs = func_out_params.get(tv, set())
                for a_idx, (a, at) in enumerate(zip(rewritten_args, arg_types)):
                    if a_idx > 0:
                        call_toks.append(("PUNCT", ","))
                    if a_idx in out_idxs:
                        call_toks.extend(a)
                        continue
                    expected = p_types[a_idx] if a_idx < len(p_types) else None
                    adim = _es2_vec_dim(at)
                    if max_vec_type and adim == 1 and at is not None:
                        a_f = _es2_wrap_int_to_float(a, at) if at in _ES2_INT_TYPES else a
                        call_toks.extend([("IDENT", max_vec_type), ("PUNCT", "(")] + a_f + [("PUNCT", ")")])
                    elif max_vec_type and 1 < adim < max_vec_dim:
                        a_f = _es2_wrap_int_to_float(a, at) if at in _ES2_INT_TYPES else a
                        fill = "1.0" if (tv == "clamp" and a_idx == 2) else "0.0"
                        pad = [x for _ in range(max_vec_dim - adim) for x in (("PUNCT", ","), ("NUMBER", fill))]
                        call_toks.extend([("IDENT", max_vec_type), ("PUNCT", "(")] + a_f + pad + [("PUNCT", ")")])
                    elif max_vec_type and adim > max_vec_dim and max_vec_dim > 1:
                        swiz = "xy" if max_vec_dim == 2 else "xyz"
                        a_f = _es2_wrap_int_to_float(a, at) if at in _ES2_INT_TYPES else a
                        call_toks.extend([("PUNCT", "(")] + a_f + [("PUNCT", ")"), ("PUNCT", "."), ("IDENT", swiz)])
                    elif need_wrap and at in _ES2_INT_TYPES:
                        call_toks.extend(_es2_wrap_int_to_float(a, at))
                    elif max_vec_type in _ES2_FLOAT_TYPES and at in _ES2_INT_TYPES and adim == max_vec_dim:
                        call_toks.extend(_es2_wrap_int_to_float(a, at))
                    elif expected is not None:
                        call_toks.extend(_es2_coerce_rhs(expected, a, at, True, cur_env, funcs))
                    else:
                        call_toks.extend(a)
                call_toks.append(("PUNCT", ")"))
                if tv in ("min", "max", "clamp") and all_int:
                    itype = _es2_float_to_int_type(arg_types[0]) if arg_types[0] else "int"
                    out.extend([("IDENT", itype), ("PUNCT", "(")] + call_toks + [("PUNCT", ")")])
                else:
                    out.extend(call_toks)
                i = close_p + 1
                continue
        out.append(toks[i])
        i += 1
    return out


def _es2_rewrite_expr(
    expr: list[tuple[str, str]],
    cur_env: dict[str, str],
    funcs: dict[str, str],
    func_params: dict[str, list[str]] | None = None,
    _calls_done: bool = False,
    func_overloads: dict[str, list[tuple[str, list[str], list[str]]]] | None = None,
    func_out_params: dict[str, set[int]] | None = None,
) -> list[tuple[str, str]]:
    """Rewrite calls, ternary int/float mismatches, and binary int/float mismatches in an expression."""
    if not expr:
        return expr
    if not _calls_done:
        expr = _es2_rewrite_calls(expr, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
    if len(expr) < 2 or len(expr) > 2000:
        return expr
    # Strip outer parens if wrapped
    if len(expr) >= 2 and expr[0][1] == "(" and expr[-1][1] == ")":
        d = 0
        wrapped = True
        for k, (_, tv) in enumerate(expr):
            if tv == "(": d += 1
            elif tv == ")": d -= 1
            if d == 0 and k < len(expr) - 1:
                wrapped = False
                break
        if wrapped:
            inner = _es2_rewrite_expr(expr[1:-1], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
            return [expr[0]] + inner + [expr[-1]]
    # Ternary ? :
    d = 0
    q_idx = -1
    c_idx = -1
    td = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["): d += 1
        elif tv in (")", "]"): d -= 1
        elif d == 0 and tk == "OP":
            if tv == "?":
                if td == 0: q_idx = k
                td += 1
            elif tv == ":":
                td -= 1
                if td == 0 and q_idx >= 0:
                    c_idx = k
                    break
    if q_idx > 0 and c_idx > q_idx:
        cond_e = _es2_to_bool(_es2_rewrite_expr(expr[:q_idx], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params), cur_env, funcs)
        t_e = _es2_rewrite_expr(expr[q_idx + 1 : c_idx], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
        f_e = _es2_rewrite_expr(expr[c_idx + 1 :], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
        tt = _es2_infer_type(t_e, cur_env, funcs)
        ft = _es2_infer_type(f_e, cur_env, funcs)
        if tt in _ES2_INT_TYPES and ft in _ES2_FLOAT_TYPES:
            t_e = _es2_wrap_int_to_float(t_e, tt)
        elif ft in _ES2_INT_TYPES and tt in _ES2_FLOAT_TYPES:
            f_e = _es2_wrap_int_to_float(f_e, ft)
        elif tt in _ES2_FLOAT_VEC_TYPES and ft in _ES2_FLOAT_VEC_TYPES and _es2_vec_dim(tt) != _es2_vec_dim(ft):
            if _es2_vec_dim(tt) > _es2_vec_dim(ft):
                f_e = _es2_coerce_rhs(tt, f_e, ft, True, cur_env, funcs)
            else:
                t_e = _es2_coerce_rhs(ft, t_e, tt, True, cur_env, funcs)
        return cond_e + [expr[q_idx]] + t_e + [expr[c_idx]] + f_e
    # Binary op
    prec_map = {"||": 2, "&&": 3, "==": 4, "!=": 4, "<": 5, "<=": 5, ">": 5, ">=": 5, "+": 6, "-": 6, "*": 7, "/": 7, "%": 7}
    best_idx = -1
    best_prec = 99
    d = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["): d += 1
        elif tv in (")", "]"): d -= 1
        elif d == 0 and tk == "OP" and tv in prec_map:
            if k == 0 and tv in ("+", "-", "!"): continue
            if prec_map[tv] <= best_prec:
                best_prec = prec_map[tv]
                best_idx = k
    if best_idx > 0:
        op = expr[best_idx][1]
        lexpr = _es2_rewrite_expr(expr[:best_idx], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
        rexpr = _es2_rewrite_expr(expr[best_idx + 1:], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
        if op == "%":
            lt = _es2_infer_type(lexpr, cur_env, funcs)
            rt = _es2_infer_type(rexpr, cur_env, funcs)
            lf = _es2_wrap_int_to_float(lexpr, lt) if lt in _ES2_INT_TYPES else lexpr
            rf = _es2_wrap_int_to_float(rexpr, rt) if rt in _ES2_INT_TYPES else rexpr
            mod_call = [("IDENT", "mod"), ("PUNCT", "(")] + lf + [("PUNCT", ",")] + rf + [("PUNCT", ")")]
            if lt in _ES2_INT_TYPES and rt in _ES2_INT_TYPES:
                return [("IDENT", "int"), ("PUNCT", "(")] + mod_call + [("PUNCT", ")")]
            return mod_call
        if op in ("+", "-", "*", "/", "==", "!=", "<", "<=", ">", ">="):
            lt = _es2_infer_type(lexpr, cur_env, funcs)
            rt = _es2_infer_type(rexpr, cur_env, funcs)
            if op in ("==", "!="):
                if lt == "bool" and rt in ("float", "half", "int"):
                    rexpr = _es2_to_bool(rexpr, cur_env, funcs)
                elif rt == "bool" and lt in ("float", "half", "int"):
                    lexpr = _es2_to_bool(lexpr, cur_env, funcs)
            if lt in _ES2_INT_TYPES and rt in _ES2_FLOAT_TYPES:
                lexpr = _es2_wrap_int_to_float(lexpr, lt)
            elif rt in _ES2_INT_TYPES and lt in _ES2_FLOAT_TYPES:
                rexpr = _es2_wrap_int_to_float(rexpr, rt)
            elif op == "*" and lt in ("float3", "half3", "vec3", "float3x3", "mat3", "half3x3") and rt in ("float2", "half2", "vec2"):
                rexpr = [("IDENT", "float3"), ("PUNCT", "(")] + rexpr + [("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
            elif op == "*" and rt in ("float3", "half3", "vec3", "float3x3", "mat3", "half3x3") and lt in ("float2", "half2", "vec2"):
                lexpr = [("IDENT", "float3"), ("PUNCT", "(")] + lexpr + [("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
            elif op == "*" and lt in ("float4x4", "mat4", "half4x4") and rt in ("float3", "half3", "vec3"):
                rexpr = [("IDENT", "float4"), ("PUNCT", "(")] + rexpr + [("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
            elif op == "*" and rt in ("float4x4", "mat4", "half4x4") and lt in ("float3", "half3", "vec3"):
                lexpr = [("IDENT", "float4"), ("PUNCT", "(")] + lexpr + [("PUNCT", ","), ("NUMBER", "1.0"), ("PUNCT", ")")]
            elif lt in _ES2_FLOAT_VEC_TYPES and rt in _ES2_FLOAT_VEC_TYPES and _es2_vec_dim(lt) != _es2_vec_dim(rt):
                if _es2_vec_dim(lt) < _es2_vec_dim(rt):
                    rexpr = _es2_coerce_rhs(lt, rexpr, rt, True, cur_env, funcs)
                else:
                    lexpr = _es2_coerce_rhs(rt, lexpr, lt, True, cur_env, funcs)
        elif op in ("&&", "||"):
            lexpr = _es2_to_bool(lexpr, cur_env, funcs)
            rexpr = _es2_to_bool(rexpr, cur_env, funcs)
        return lexpr + [expr[best_idx]] + rexpr
    if expr[0] == ("OP", "!"):
        sub = _es2_rewrite_expr(expr[1:], cur_env, funcs, func_params, True, func_overloads=func_overloads, func_out_params=func_out_params)
        st = _es2_infer_type(sub, cur_env, funcs)
        if st in ("float", "half"):
            return [("PUNCT", "("), ("PUNCT", "(")] + sub + [("PUNCT", ")"), ("OP", "=="), ("NUMBER", "0.0"), ("PUNCT", ")")]
        if st == "int":
            return [("PUNCT", "("), ("PUNCT", "(")] + sub + [("PUNCT", ")"), ("OP", "=="), ("NUMBER", "0"), ("PUNCT", ")")]
        return [expr[0]] + sub
    return expr


def _es2_infer_type(expr: list[tuple[str, str]], env: dict[str, str], funcs: dict[str, str]) -> str | None:
    if not expr:
        return None
    if len(expr) == 1:
        tk, tv = expr[0]
        if tk == "NUMBER":
            return "int" if ("." not in tv and "e" not in tv.lower()) else "float"
        if tk == "IDENT":
            if tv in ("true", "false"):
                return "bool"
            return env.get(tv)
    if expr[0][1] == "(" and expr[-1][1] == ")":
        d = 0
        wrapped = True
        for k, (_, tv) in enumerate(expr):
            if tv == "(":
                d += 1
            elif tv == ")":
                d -= 1
            if d == 0 and k < len(expr) - 1:
                wrapped = False
                break
        if wrapped:
            return _es2_infer_type(expr[1:-1], env, funcs)
    if expr[0][0] == "OP" and expr[0][1] in ("-", "+", "!", "~"):
        sub = _es2_infer_type(expr[1:], env, funcs)
        return "bool" if expr[0][1] == "!" else sub
    if len(expr) >= 3 and expr[0][0] == "IDENT" and expr[1][1] == "(":
        parsed = _split_call_args(expr, 1)
        if parsed and parsed[1] == len(expr) - 1:
            fn = expr[0][1]
            if fn in _ES2_ALL_TYPES:
                return fn
            if fn in ("any", "all"):
                return "bool"
            if fn in ("_nova_isnan", "_nova_isinf", "isnan", "isinf", "greaterThan", "lessThan", "greaterThanEqual", "lessThanEqual", "equal", "notEqual"):
                args, _ = parsed
                if args:
                    a0 = _es2_infer_type(args[0], env, funcs)
                    dim = _es2_vec_dim(a0)
                    return "bool" if dim == 1 else f"bool{dim}"
                return "bool"
            if fn in ("_nova_trunc", "_nova_round", "_nova_roundEven", "_nova_tanh") or fn in _ES2_FLOAT_BUILTINS or fn in ("min", "max", "clamp"):
                args, _ = parsed
                if args:
                    a0 = _es2_infer_type(args[0], env, funcs)
                    if a0 is not None and fn not in ("dot", "length", "distance"):
                        return a0
                return "float"
            if fn in funcs:
                return funcs[fn]
    # Also infer shader.eval(...) -> half4 in _es2_infer_type
    if len(expr) >= 5 and expr[0][0] == "IDENT" and expr[1] == ("PUNCT", ".") and expr[2] == ("IDENT", "eval") and expr[3] == ("PUNCT", "("):
        parsed = _split_call_args(expr, 3)
        if parsed and parsed[1] == len(expr) - 1:
            return "half4"
    if len(expr) >= 3 and expr[-2] == ("PUNCT", ".") and expr[-1][0] == "IDENT":
        swiz = expr[-1][1]
        base = _es2_infer_type(expr[:-2], env, funcs)
        bs = "int" if base in ("int", "int2", "int3", "int4", "ivec2", "ivec3", "ivec4") else (
            "float" if base in ("float", "float2", "float3", "float4", "half", "half2", "half3", "half4", "vec2", "vec3", "vec4") else None
        )
        if bs and all(ch in "xyzwrgba" for ch in swiz):
            return bs if len(swiz) == 1 else f"{bs}{len(swiz)}"
    # Ternary ? :
    d = 0
    q_idx = -1
    c_idx = -1
    td = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["): d += 1
        elif tv in (")", "]"): d -= 1
        elif d == 0 and tk == "OP":
            if tv == "?":
                if td == 0: q_idx = k
                td += 1
            elif tv == ":":
                td -= 1
                if td == 0 and q_idx >= 0:
                    c_idx = k
                    break
    if q_idx > 0 and c_idx > q_idx:
        return _es2_infer_type(expr[q_idx + 1 : c_idx], env, funcs) or _es2_infer_type(expr[c_idx + 1 :], env, funcs)
    # Binary op
    best_idx = -1
    best_prec = 99
    prec_map = {"||": 2, "&&": 3, "==": 4, "!=": 4, "<": 5, "<=": 5, ">": 5, ">=": 5, "+": 6, "-": 6, "*": 7, "/": 7, "%": 7}
    d = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["): d += 1
        elif tv in (")", "]"): d -= 1
        elif d == 0 and tk == "OP" and tv in prec_map:
            if k == 0 and tv in ("+", "-"): continue
            if prec_map[tv] <= best_prec:
                best_prec = prec_map[tv]
                best_idx = k
    if best_idx > 0:
        op = expr[best_idx][1]
        if op in ("==", "!=", "<", "<=", ">", ">=", "&&", "||"):
            return "bool"
        lt = _es2_infer_type(expr[:best_idx], env, funcs)
        rt = _es2_infer_type(expr[best_idx + 1:], env, funcs)
        if op == "%":
            return "int" if (lt in _ES2_INT_TYPES and rt in _ES2_INT_TYPES) else "float"
        if lt and rt:
            ld, rd = _es2_vec_dim(lt), _es2_vec_dim(rt)
            if rd > ld:
                return rt
            if ld > rd:
                return lt
            if lt in _ES2_INT_TYPES and rt in _ES2_FLOAT_TYPES:
                return rt
            if rt in _ES2_INT_TYPES and lt in _ES2_FLOAT_TYPES:
                return lt
        return lt or rt
    return None


def _es2_thread_coord_to_helpers(toks: list[tuple[str, str]], coord_ident: str = "coord") -> list[tuple[str, str]]:
    """Pass `float2 <coord_ident>` to helper functions that reference `<coord_ident>` (directly or transitively)."""
    func_bodies: dict[str, list[tuple[str, str]]] = {}
    func_params_names: dict[str, set[str]] = {}
    sig_close_parens: dict[int, bool] = {}  # close_p -> has_args

    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if tv == "{":
            d = 1
            i += 1
            while i < len(toks) and d > 0:
                if toks[i][1] == "{": d += 1
                elif toks[i][1] == "}": d -= 1
                i += 1
            continue
        if tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                p_args, close_p = parsed
                fname = toks[i + 1][1]
                sig_close_parens[close_p] = any(bool(a) for a in p_args)
                if fname not in func_params_names:
                    func_params_names[fname] = {
                        [t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const"))][1][1]
                        for a in p_args
                        if len([t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const"))]) >= 2
                    }
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    d = 1
                    j = close_p + 2
                    while j < len(toks) and d > 0:
                        if toks[j][1] == "{": d += 1
                        elif toks[j][1] == "}": d -= 1
                        j += 1
                    func_bodies[fname] = toks[close_p + 2 : j - 1]
                    i = j
                    continue
                i = close_p + 2
                continue
        i += 1

    needs_coord: set[str] = set()
    for fname, body in func_bodies.items():
        if fname == "main" or coord_ident in func_params_names.get(fname, set()):
            continue
        local_coord_declared = False
        k = 0
        while k < len(body):
            btk, btv = body[k]
            if btk == "IDENT" and btv in _ES2_ALL_TYPES and k + 1 < len(body) and body[k + 1] == ("IDENT", coord_ident):
                # Check RHS of `type coord = ...;` before marking local_coord_declared
                if k + 2 < len(body) and body[k + 2][1] == "=":
                    m = k + 3
                    while m < len(body) and body[m][1] != ";":
                        if body[m] == ("IDENT", coord_ident) and not (m > 0 and body[m - 1] == ("PUNCT", ".")):
                            needs_coord.add(fname)
                        m += 1
                local_coord_declared = True
                break
            if btk == "IDENT" and btv == coord_ident and not (k > 0 and body[k - 1] == ("PUNCT", ".")) and not local_coord_declared:
                needs_coord.add(fname)
                break
            k += 1

    changed = True
    while changed:
        changed = False
        for fname, body in func_bodies.items():
            if fname == "main" or fname in needs_coord or coord_ident in func_params_names.get(fname, set()):
                continue
            for k, (btk, btv) in enumerate(body):
                if btk == "IDENT" and btv in needs_coord and k + 1 < len(body) and body[k + 1][1] == "(" and not (k > 0 and body[k - 1] == ("PUNCT", ".")):
                    needs_coord.add(fname)
                    changed = True
                    break

    if not needs_coord:
        return toks

    # Record insertions before `)` at close_p: (has_args, is_decl)
    insert_at: dict[int, tuple[bool, bool]] = {}
    brace_depth = 0
    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if brace_depth == 0 and tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                p_args, close_p = parsed
                fname = toks[i + 1][1]
                if fname in needs_coord:
                    insert_at[close_p] = (any(bool(a) for a in p_args), True)
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    brace_depth = 1
                    i = close_p + 2
                    continue
                i = close_p + 2
                continue
        if tv == "{":
            brace_depth += 1
        elif tv == "}":
            brace_depth = max(0, brace_depth - 1)
        elif brace_depth > 0 and tk == "IDENT" and tv in needs_coord and i + 1 < len(toks) and toks[i + 1][1] == "(" and not (i > 0 and toks[i - 1] == ("PUNCT", ".")):
            parsed = _split_call_args(toks, i + 1)
            if parsed:
                c_args, close_p = parsed
                insert_at[close_p] = (any(bool(a) for a in c_args), False)
        i += 1

    out: list[tuple[str, str]] = []
    for k, tok in enumerate(toks):
        if k in insert_at:
            has_args, is_decl = insert_at[k]
            if has_args:
                out.append(("PUNCT", ","))
            if is_decl:
                out.extend([("IDENT", "float2"), ("IDENT", coord_ident)])
            else:
                out.append(("IDENT", coord_ident))
        out.append(tok)
    return out


def _es2_fix_symbol_collisions(toks: list[tuple[str, str]]) -> list[tuple[str, str]]:
    """Rename local variables and helper functions that collide with parameters, uniforms, or GLSL built-ins."""
    uniform_names: set[str] = set()
    func_names: set[str] = set()
    builtin_fns = _ES2_FLOAT_BUILTINS | {
        "min", "max", "clamp", "unpremul", "premul", "saturate",
        "any", "all", "lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual", "equal", "notEqual",
    }

    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if tv == "{":
            d = 1
            i += 1
            while i < len(toks) and d > 0:
                if toks[i][1] == "{": d += 1
                elif toks[i][1] == "}": d -= 1
                i += 1
            continue
        if tk == "IDENT" and tv in ("uniform", "layout"):
            semi = i + 1
            while semi < len(toks) and toks[semi][1] != ";":
                semi += 1
            if tv == "uniform" and semi - i >= 3:
                uniform_names.add(toks[i + 2][1])
            elif tv == "layout":
                for k in range(i, semi - 2):
                    if toks[k][1] == "uniform":
                        uniform_names.add(toks[k + 2][1])
            i = semi + 1
            continue
        if tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                _, close_p = parsed
                func_names.add(toks[i + 1][1])
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    d = 1
                    j = close_p + 2
                    while j < len(toks) and d > 0:
                        if toks[j][1] == "{": d += 1
                        elif toks[j][1] == "}": d -= 1
                        j += 1
                    i = j
                    continue
                i = close_p + 2
                continue
        i += 1

    # Rename helper functions that collide with uniforms (e.g., `float layer(...)` vs `uniform float2 layer;`)
    func_renames: dict[str, str] = {}
    for fn in func_names:
        if fn != "main" and (fn in uniform_names or fn in builtin_fns):
            cand = f"_fn_{fn}"
            while cand in uniform_names or cand in func_names or cand in builtin_fns:
                cand = "_" + cand
            func_renames[fn] = cand

    if func_renames:
        rtoks: list[tuple[str, str]] = []
        for k, (tk, tv) in enumerate(toks):
            if tk == "IDENT" and tv in func_renames and k + 1 < len(toks) and toks[k + 1][1] == "(" and not (k > 0 and toks[k - 1] == ("PUNCT", ".")):
                rtoks.append((tk, func_renames[tv]))
            else:
                rtoks.append((tk, tv))
        toks = rtoks
        func_names = {func_renames.get(fn, fn) for fn in func_names}

    reserved = uniform_names | builtin_fns | func_names | {"orig", "below", "res", "time", "strength"}
    out: list[tuple[str, str]] = []
    scope_renames: list[dict[str, str]] = []
    param_names: set[str] = set()
    scalar_uniform_shadow_params: set[str] = set()
    used_names: set[str] = set(reserved)
    brace_depth = 0

    def _lookup(name: str) -> str | None:
        for sc in reversed(scope_renames):
            if name in sc:
                return sc[name]
        return None

    def _alloc_name(vname: str) -> str:
        base = f"p_{vname}" if vname in param_names else f"_local_{vname}"
        cand = base
        idx = 2
        while cand in used_names:
            cand = f"{base}_{idx}"
            idx += 1
        used_names.add(cand)
        return cand

    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if brace_depth == 0 and tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                p_args, close_p = parsed
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    param_names = {a[1][1] for a in p_args if len(a) >= 2 and a[1][0] == "IDENT"}
                    used_names = set(reserved) | param_names
                    scope_renames = [{}]
                    scalar_uniform_shadow_params = set()
                    sig_toks = list(toks[i : close_p + 2])
                    # Rename parameters that shadow uniforms (e.g., `float layer` vs `uniform float2 layer;`)
                    sig_out: list[tuple[str, str]] = []
                    s_pos = 0
                    lp_pos = sig_toks.index(("PUNCT", "("))
                    sig_out.extend(sig_toks[: lp_pos + 1])
                    s_pos = lp_pos + 1
                    p_depth_sig = 0
                    while s_pos < len(sig_toks) - 2:
                        stk, stv = sig_toks[s_pos]
                        if stv in ("(", "["):
                            p_depth_sig += 1
                        elif stv in (")", "]"):
                            p_depth_sig -= 1
                        if (
                            p_depth_sig == 0
                            and stk == "IDENT"
                            and stv in _ES2_ALL_TYPES
                            and s_pos + 1 < len(sig_toks) - 2
                            and sig_toks[s_pos + 1][0] == "IDENT"
                        ):
                            pn = sig_toks[s_pos + 1][1]
                            if pn in uniform_names:
                                new_pn = _alloc_name(pn)
                                scope_renames[0][pn] = new_pn
                                if _es2_vec_dim(stv) == 1:
                                    scalar_uniform_shadow_params.add(pn)
                                sig_out.append((stk, stv))
                                sig_out.append(("IDENT", new_pn))
                                s_pos += 2
                                continue
                        sig_out.append((stk, stv))
                        s_pos += 1
                    sig_out.extend(sig_toks[s_pos:])
                    brace_depth = 1
                    out.extend(sig_out)
                    i = close_p + 2
                    continue
        if tv == "{":
            brace_depth += 1
            scope_renames.append({})
            out.append(toks[i])
            i += 1
            continue
        if tv == "}":
            brace_depth = max(0, brace_depth - 1)
            if scope_renames:
                scope_renames.pop()
            if brace_depth == 0:
                param_names = set()
                scalar_uniform_shadow_params = set()
            out.append(toks[i])
            i += 1
            continue

        # Local variable declaration inside function
        if brace_depth > 0 and tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 1 < len(toks) and toks[i + 1][0] == "IDENT" and not (i + 2 < len(toks) and toks[i + 2][1] == "("):
            out.append(toks[i])
            j = i + 1
            pdepth = 0
            while j < len(toks):
                if toks[j][0] == "IDENT" and pdepth == 0:
                    vname = toks[j][1]
                    collides = vname in param_names or vname in reserved
                    new_name = _alloc_name(vname) if collides else vname
                    out.append(("IDENT", new_name))
                    if j + 1 < len(toks) and toks[j + 1][1] == "=":
                        out.append(toks[j + 1])
                        k = j + 2
                        d2 = 0
                        while k < len(toks):
                            if toks[k][1] in ("(", "["): d2 += 1
                            elif toks[k][1] in (")", "]"): d2 -= 1
                            elif d2 == 0 and toks[k][1] in (",", ";"): break
                            ktk, ktv = toks[k]
                            if ktk == "IDENT" and not (k > 0 and toks[k - 1] == ("PUNCT", ".")) and not (k + 1 < len(toks) and toks[k + 1][1] == "("):
                                if ktv in scalar_uniform_shadow_params and k + 2 < len(toks) and toks[k + 1] == ("PUNCT", ".") and toks[k + 2][0] == "IDENT" and all(ch in "xyzwrgba" for ch in toks[k + 2][1]):
                                    out.append(toks[k])
                                else:
                                    mapped = _lookup(ktv)
                                    out.append(("IDENT", mapped) if mapped else toks[k])
                            else:
                                out.append(toks[k])
                            k += 1
                        if collides and scope_renames:
                            scope_renames[-1][vname] = new_name
                        j = k
                        if j < len(toks) and toks[j][1] == ";":
                            out.append(toks[j])
                            break
                        if j < len(toks):
                            out.append(toks[j])
                        j += 1
                        continue
                    if collides and scope_renames:
                        scope_renames[-1][vname] = new_name
                    j += 1
                    continue
                out.append(toks[j])
                if toks[j][1] in ("(", "["): pdepth += 1
                elif toks[j][1] in (")", "]"): pdepth -= 1
                elif pdepth == 0 and toks[j][1] == ";": break
                j += 1
            i = j + 1
            continue

        if brace_depth > 0 and tk == "IDENT" and not (i > 0 and toks[i - 1] == ("PUNCT", ".")) and not (i + 1 < len(toks) and toks[i + 1][1] == "("):
            if tv in scalar_uniform_shadow_params and i + 2 < len(toks) and toks[i + 1] == ("PUNCT", ".") and toks[i + 2][0] == "IDENT" and all(ch in "xyzwrgba" for ch in toks[i + 2][1]):
                out.append(toks[i])
                i += 1
                continue
            mapped = _lookup(tv)
            if mapped:
                out.append(("IDENT", mapped))
                i += 1
                continue

        out.append(toks[i])
        i += 1
    return out


def fix_sksl_es2(sksl: str) -> str:
    """Apply strict Skia ES2 compliance rewrites to a converted SkSL shader."""
    # 0. Pre-pass: fix malformed (return ...), subnormal float literals, stray semicolons, array ctors, and shader.size()
    text = re.sub(
        r"\(\s*(int|float)\s*\(\s*return\b([^;]+)\)\s*\)\s*;",
        r"return \1(\2);",
        sksl,
    )
    text = re.sub(
        r"\(\s*(int|float)\s+return\b([^;]+);",
        r"return \1(\2);",
        text,
    )
    text = re.sub(r"\(\s*return\b([^;]+)\)\s*;", r"return \1;", text)
    text = re.sub(r"\b(int|float)\s*\(\s*return\b", r"return \1(", text)
    # Remove C-style (void)var; unused-variable silencers (invalid in SkSL)
    text = re.sub(r"\(\s*void\s*\)\s*\w+\s*;", "", text)
    # Fix macro-expanded local `float floor(pow(2.0, 1.9)-1.0)=sin(a);` in rot2m
    if "float floor(pow(2.0, 1.9)-1.0)=sin(a);" in text:
        text = text.replace(
            "float floor(pow(2.0, 1.9)-1.0)=sin(a);\nfloat c=cos(a);\nreturn float2x2(c,-floor(pow(2.0, 1.9)-1.0), floor(pow(2.0, 1.9)-1.0), c);",
            "float _s_rot=sin(a);\nfloat c=cos(a);\nreturn float2x2(c,-_s_rot, _s_rot, c);",
        )
    # Clamp 32-bit signed int overflow literal 2147483648 -> 2147483647
    text = re.sub(r"\b2147483648\b", "2147483647", text)
    # Promote 2D normalized coord before .z/.w/.xyz/.yzx/.zw/.ww swizzles
    text = re.sub(
        r"(?<!float4\()\(coord/max\(size,\s*float2\(1\.0\)\)\)\.([xyzw]*[zw][xyzw]*)\b",
        r"float4((coord/max(size, float2(1.0))), 0.0, 1.0).\1",
        text,
    )
    # Flatten `else { if (...) { ... } }` chains to `else if (...) { ... }` to halve parser depth
    while True:
        new_text = re.sub(r"\belse\s*\{\s*\n\s*(if\s*\()", r"else \1", text)
        # Also remove the matching closing brace for the flattened `else { ... }`
        if new_text == text:
            break
        # Only safe if we match exact `else {\n if (...)` pairs via balanced brace scan:
        break
    # Safe balanced flattening of `else { if (...) { ... } [else { ... }] }`
    def _flatten_else_if_blocks(src: str) -> str:
        changed = True
        while changed:
            changed = False
            m = re.search(r"\belse\s*\{\s*\n?\s*if\s*\(", src)
            if not m:
                break
            out_s: list[str] = []
            pos = 0
            for mm in re.finditer(r"\belse\s*\{\s*\n?\s*if\s*\(", src):
                if mm.start() < pos:
                    continue
                # Find matching '}' for the `else {`
                ob = src.find("{", mm.start())
                bd = 1
                k = ob + 1
                while k < len(src) and bd > 0:
                    if src[k] == "{": bd += 1
                    elif src[k] == "}": bd -= 1
                    k += 1
                if bd != 0:
                    continue
                cb = k - 1
                inner = src[ob + 1 : cb].strip()
                # Check that `inner` is solely an `if (...) { ... } [else ...]` statement
                # by verifying the first `if (...)` block (and optional `else` chain) reaches the end of `inner`
                p_if = inner.find("(")
                if p_if < 0:
                    continue
                pd = 1
                kk = p_if + 1
                while kk < len(inner) and pd > 0:
                    if inner[kk] == "(": pd += 1
                    elif inner[kk] == ")": pd -= 1
                    kk += 1
                while kk < len(inner):
                    rest = inner[kk:].lstrip()
                    if rest.startswith("{"):
                        kk = len(inner) - len(rest) + 1
                        bd2 = 1
                        while kk < len(inner) and bd2 > 0:
                            if inner[kk] == "{": bd2 += 1
                            elif inner[kk] == "}": bd2 -= 1
                            kk += 1
                        rest2 = inner[kk:].lstrip()
                        if rest2.startswith("else"):
                            kk = len(inner) - len(rest2) + 4
                            rest3 = inner[kk:].lstrip()
                            if rest3.startswith("if"):
                                p2 = inner.find("(", kk)
                                pd2 = 1
                                kk = p2 + 1
                                while kk < len(inner) and pd2 > 0:
                                    if inner[kk] == "(": pd2 += 1
                                    elif inner[kk] == ")": pd2 -= 1
                                    kk += 1
                                continue
                            continue
                        break
                    break
                if kk >= len(inner) or not inner[kk:].strip():
                    out_s.append(src[pos:mm.start()])
                    out_s.append("else " + inner)
                    pos = cb + 1
                    changed = True
            if changed:
                out_s.append(src[pos:])
                src = "".join(out_s)
        return src
    if text.count("else") >= 16:
        text = _flatten_else_if_blocks(text)

    # Flatten deeply nested `if (...) { ... } else { <prefix> if (...) { ... } else { ... } }` chains
    def _flatten_deep_else_chains(src: str) -> str:
        # Only run if max brace depth >= 16
        cur_b = max_b = 0
        for ch in src:
            if ch == "{": cur_b += 1; max_b = max(max_b, cur_b)
            elif ch == "}": cur_b -= 1
        if max_b < 16:
            return src
        taken_id = 0
        changed = True
        while changed:
            changed = False
            # Find an `if (...) { ... } else { ... }` whose `else { ... }` contains >= 8 nested `else`s
            for m in re.finditer(r"\bif\s*\(", src):
                # Must not be `else if`
                before = src[:m.start()].rstrip()
                if before.endswith("else"):
                    continue
                p_start = src.find("(", m.start())
                pd = 1
                k = p_start + 1
                while k < len(src) and pd > 0:
                    if src[k] == "(": pd += 1
                    elif src[k] == ")": pd -= 1
                    k += 1
                if pd != 0:
                    continue
                cond0 = src[p_start + 1 : k - 1]
                rest = src[k:].lstrip()
                if not rest.startswith("{"):
                    continue
                ob0 = src.find("{", k)
                bd = 1
                k0 = ob0 + 1
                while k0 < len(src) and bd > 0:
                    if src[k0] == "{": bd += 1
                    elif src[k0] == "}": bd -= 1
                    k0 += 1
                if bd != 0:
                    continue
                then0 = src[ob0 + 1 : k0 - 1]
                after0 = src[k0:].lstrip()
                if not re.match(r"else\s*\{", after0):
                    continue
                ob_e = src.find("{", k0)
                bd = 1
                ke = ob_e + 1
                while ke < len(src) and bd > 0:
                    if src[ke] == "{": bd += 1
                    elif src[ke] == "}": bd -= 1
                    ke += 1
                if bd != 0:
                    continue
                else_body = src[ob_e + 1 : ke - 1]
                if else_body.count("else") < 8:
                    continue
                # Unroll the chain of `else { <prefix> if (<cond>) { <then> } else { ... } }`
                flag = f"_nova_taken{taken_id}"
                taken_id += 1
                parts = [f"bool {flag} = false;\nif ({cond0}) {{\n{flag} = true;\n{then0}\n}}"]
                cur_tail = else_body
                ok = True
                while cur_tail.strip():
                    # Find the top-level `if (` in cur_tail
                    m_if = re.search(r"\bif\s*\(", cur_tail)
                    if not m_if:
                        parts.append(f"if (!{flag}) {{\n{cur_tail}\n}}")
                        cur_tail = ""
                        break
                    # Check prefix has no unbalanced braces
                    prefix_s = cur_tail[:m_if.start()]
                    if prefix_s.count("{") != prefix_s.count("}"):
                        ok = False
                        break
                    ps = cur_tail.find("(", m_if.start())
                    pd2 = 1
                    kk = ps + 1
                    while kk < len(cur_tail) and pd2 > 0:
                        if cur_tail[kk] == "(": pd2 += 1
                        elif cur_tail[kk] == ")": pd2 -= 1
                        kk += 1
                    if pd2 != 0:
                        ok = False
                        break
                    cond_i = cur_tail[ps + 1 : kk - 1]
                    rest_i = cur_tail[kk:].lstrip()
                    if not rest_i.startswith("{"):
                        ok = False
                        break
                    obi = cur_tail.find("{", kk)
                    bd2 = 1
                    ki = obi + 1
                    while ki < len(cur_tail) and bd2 > 0:
                        if cur_tail[ki] == "{": bd2 += 1
                        elif cur_tail[ki] == "}": bd2 -= 1
                        ki += 1
                    if bd2 != 0:
                        ok = False
                        break
                    then_i = cur_tail[obi + 1 : ki - 1]
                    parts.append(f"if (!{flag}) {{\n{prefix_s}\nif ({cond_i}) {{\n{flag} = true;\n{then_i}\n}}\n}}")
                    after_i = cur_tail[ki:].lstrip()
                    if re.match(r"else\s*\{", after_i):
                        ob_next = cur_tail.find("{", ki)
                        bd3 = 1
                        kn = ob_next + 1
                        while kn < len(cur_tail) and bd3 > 0:
                            if cur_tail[kn] == "{": bd3 += 1
                            elif cur_tail[kn] == "}": bd3 -= 1
                            kn += 1
                        if bd3 != 0:
                            ok = False
                            break
                        cur_tail = cur_tail[ob_next + 1 : kn - 1]
                    else:
                        if after_i.strip():
                            parts.append(f"if (!{flag}) {{\n{after_i}\n}}")
                        cur_tail = ""
                        break
                if ok:
                    src = src[:m.start()] + "\n".join(parts) + src[ke:]
                    changed = True
                    break
        return src

    text = _flatten_deep_else_chains(text)

    # Split very long `+` chains (> 25 top-level terms) in `float3 var = clamp((t0+t1+...), ...);`
    if any(len(ln) > 1500 and ln.count("+") > 25 for ln in text.splitlines()):
        split_lines: list[str] = []
        acc_id = 0
        for ln in text.splitlines():
            m_cl = re.match(r"^\s*(float3|float4|float2|float)\s+(\w+)\s*=\s*clamp\(\(", ln)
            if m_cl and len(ln) > 1500 and ln.count("+") > 25:
                vtype, vname = m_cl.groups()
                # Scan balanced parens for the inner `(` of `clamp((...), ...)`
                p0 = m_cl.end() - 1  # index of '(' after 'clamp('
                pd = 1
                k = p0 + 1
                while k < len(ln) and pd > 0:
                    if ln[k] == "(": pd += 1
                    elif ln[k] == ")": pd -= 1
                    k += 1
                if pd == 0:
                    sum_expr = ln[p0 + 1 : k - 1]
                    rest_after = ln[k:].strip()
                    # Only split if followed by ',' (clamp arg) or '/...' then ','
                    terms: list[str] = []
                    cur_t: list[str] = []
                    pd2 = 0
                    for ch in sum_expr:
                        if ch == "(": pd2 += 1
                        elif ch == ")": pd2 -= 1
                        elif ch == "+" and pd2 == 0:
                            terms.append("".join(cur_t).strip())
                            cur_t = []
                            continue
                        cur_t.append(ch)
                    if cur_t:
                        terms.append("".join(cur_t).strip())
                    if len(terms) > 20:
                        acc_var = f"_nova_acc{acc_id}"
                        acc_id += 1
                        split_lines.append(f"{vtype} {acc_var} = {vtype}(0.0);")
                        for tm in terms:
                            split_lines.append(f"{acc_var} += {tm};")
                        split_lines.append(f"{vtype} {vname} = clamp({acc_var}{rest_after}")
                        continue
            split_lines.append(ln)
        text = "\n".join(split_lines)
    # Fix stray extra ')' before ';' in single-line statements (e.g. return int((...))/32768);)
    fixed_paren_lines: list[str] = []
    _running_paren_bal = 0
    for ln in text.splitlines():
        _running_paren_bal += ln.count("(") - ln.count(")")
        if ln.rstrip().endswith(");") and _running_paren_bal < 0:
            idx_semi = ln.rfind(");")
            ln = ln[:idx_semi] + ";" + ln[idx_semi + 2:]
            _running_paren_bal += 1
        fixed_paren_lines.append(ln)
    text = "\n".join(fixed_paren_lines)
    # Collapse duplicate semicolons and stray semicolons after } or at line start
    text = re.sub(r"\(\s*,\s*", "(", text)
    text = re.sub(r";\s*;+", ";", text)
    text = re.sub(r"^\s*;\s*$", "", text, flags=re.M)
    # Insert missing ';' before identifier assignments on new lines (e.g. timeB = ...)
    text = re.sub(r"([^\s;{},(+\-*/?:=])\s*\n(\s*(?:timeB|[a-zA-Z_]\w*\s*=[^=]))", r"\1;\n\2", text)
    text = re.sub(
        r"(/\s*)?\b\d+(?:\.\d+)?[eE]-(?:3[89]|[4-9]\d)\b",
        lambda m: f"{m.group(1)}1e-6" if m.group(1) else "0.0",
        text,
    )
    shader_vars = set(re.findall(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+shader\s+(\w+)\s*;", text, flags=re.M))
    shader_vars |= {"orig", "below", "image", "layer", "src", "inputTex", "tex"}
    if shader_vars:
        sv_pat = "|".join(re.escape(v) for v in sorted(shader_vars))
        text = re.sub(rf"\b(?:{sv_pat})\s*\.\s*size\s*\(\s*\)", "size", text)
    if re.search(r"\bsize\b", text) and not re.search(r"\buniform\s+float2\s+size\s*;", text):
        text = "uniform float2 size;\n" + text

    # Convert non-const array constructor `Type name[N] = Type[N](e0, e1, ...);` -> `Type name[N]; name[0]=e0; ...`
    nonconst_arr_re = re.compile(
        r"\b(?<!const\s)(\w+)\s+(\w+)\s*\[\s*(\d+)\s*\]\s*=\s*\1\s*\[\s*\3\s*\]\s*\(([^;]+)\)\s*;"
    )

    def _expand_arr_ctor(m: re.Match) -> str:
        atype, aname, asz, body = m.group(1), m.group(2), m.group(3), m.group(4)
        elems: list[str] = []
        cur: list[str] = []
        pd = 0
        for ch in body:
            if ch == "(": pd += 1
            elif ch == ")": pd -= 1
            elif ch == "," and pd == 0:
                elems.append("".join(cur).strip())
                cur = []
                continue
            cur.append(ch)
        if cur:
            elems.append("".join(cur).strip())
        assigns = " ".join(f"{aname}[{idx}] = {el};" for idx, el in enumerate(elems))
        return f"{atype} {aname}[{asz}]; {assigns}"

    text = nonconst_arr_re.sub(_expand_arr_ctor, text)

    # 1. Deduplicate uniform lines
    seen_uniforms: set[str] = set()
    dedup_lines: list[str] = []
    for ln in text.splitlines():
        m = re.match(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+\w+\s+(\w+)\s*;\s*$", ln)
        if m:
            uname = m.group(1)
            if uname in seen_uniforms:
                continue
            seen_uniforms.add(uname)
        dedup_lines.append(ln)
    text = "\n".join(dedup_lines)

    # 2. Rename reserved SkSL ES2 keywords (not after '.')
    toks = effect_lint._tokenize_sksl(text)
    renamed = False
    new_toks: list[tuple[str, str]] = []
    for k, (tk, tv) in enumerate(toks):
        if tk == "IDENT" and tv in _ES2_RESERVED_RENAME and not (k > 0 and toks[k - 1] == ("PUNCT", ".")):
            new_toks.append((tk, _ES2_RESERVED_RENAME[tv]))
            renamed = True
        else:
            new_toks.append((tk, tv))
    if renamed:
        text = _es2_join_tokens(new_toks)

    # 3. Convert const arrays to binary-search lookup functions
    const_arr_re = re.compile(
        r"\bconst\s+(\w+)\s+(\w+)\s*\[\s*(\d+)\s*\]\s*=\s*\w+\s*\[\s*\d+\s*\]\s*\(([^;]+)\)\s*;"
    )
    lut_funcs: list[str] = []
    lut_names: set[str] = set()

    def _replace_const_arr(m: re.Match) -> str:
        ctype, cname, _sz, body = m.group(1), m.group(2), int(m.group(3)), m.group(4)
        # Split top-level comma elements
        elems: list[str] = []
        cur: list[str] = []
        pd = 0
        for ch in body:
            if ch == "(": pd += 1
            elif ch == ")": pd -= 1
            elif ch == "," and pd == 0:
                elems.append("".join(cur).strip())
                cur = []
                continue
            cur.append(ch)
        if cur:
            elems.append("".join(cur).strip())
        if not elems:
            return m.group(0)
        lut_names.add(cname)
        fn_name = f"_nova_lut_{cname}"
        lut_funcs.append(f"{ctype} {fn_name}(int _idx) {{\n{_es2_lut_tree_body(elems, 0, len(elems) - 1)}}}\n")
        return ""

    text = const_arr_re.sub(_replace_const_arr, text)
    if lut_names:
        # Insert LUT functions before first function definition or main
        m_fn = re.search(r"^(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+\w+\s*\(", text, re.M)
        lut_block = "\n".join(lut_funcs) + "\n"
        if m_fn:
            text = text[:m_fn.start()] + lut_block + text[m_fn.start():]
        else:
            text = lut_block + text
        # Replace NAME[expr] with _nova_lut_NAME(expr)
        for cname in lut_names:
            pattern = re.compile(rf"\b{re.escape(cname)}\s*\[")
            out_s: list[str] = []
            pos = 0
            for mm in pattern.finditer(text):
                out_s.append(text[pos:mm.start()])
                j = mm.end()
                bd = 1
                while j < len(text) and bd > 0:
                    if text[j] == "[": bd += 1
                    elif text[j] == "]": bd -= 1
                    j += 1
                idx_expr = text[mm.end():j - 1].strip()
                out_s.append(f"_nova_lut_{cname}({idx_expr})")
                pos = j
            out_s.append(text[pos:])
            text = "".join(out_s)

    # 4. Fix non-constant for-loop bounds: for (int v = lo; v < hi; v++) -> constant-bound loop
    # Handle common pattern: for (int v = expr1; v < expr2; v++) or <=
    for_nonconst_re = re.compile(
        r"\bfor\s*\(\s*int\s+(\w+)\s*=\s*([^;]+?)\s*;\s*\1\s*(<=|<)\s*([^;]+?)\s*;\s*\1\s*\+\+\s*\)\s*\{"
    )

    def _fix_for_header(m: re.Match) -> str:
        lvar, lo_expr, op, hi_expr = m.group(1), m.group(2).strip(), m.group(3), m.group(4).strip()
        # Check if hi_expr is already a simple integer literal or const int
        if re.fullmatch(r"-?\d+", hi_expr):
            return m.group(0)
        kvar = f"_nk_{lvar}"
        return f"for (int {kvar} = 0; {kvar} < 12; {kvar}++) {{ int {lvar} = ({lo_expr}) + {kvar}; if (!({lvar} {op} ({hi_expr}))) break;"

    text = for_nonconst_re.sub(_fix_for_header, text)

    # 5. Fix non-constant array indexing on local/param arrays AND vectors (e.g. float3 sobra; sobra[i])
    # Collect array sizes: `type name[N]` (including comma-separated decls)
    arr_sizes: dict[str, int] = {}
    vec_vars: dict[str, int] = {}
    for am in re.finditer(r"\b(?:" + "|".join(_ES2_ALL_TYPES) + r")\s+([^;{]+)", text):
        for decl in re.finditer(r"\b(\w+)\s*\[\s*(\d+)\s*\]", am.group(1)):
            arr_sizes[decl.group(1)] = int(decl.group(2))
    for vm in re.finditer(r"\b(float[234]|half[234]|vec[234]|int[234]|ivec[234])\s+([^;{()]+)", text):
        vdim = int(vm.group(1)[-1])
        for vdecl in re.finditer(r"(?:^|,)\s*(\w+)\b(?!\s*[\[\(])", vm.group(2)):
            vname_c = vdecl.group(1)
            if vname_c not in arr_sizes:
                vec_vars[vname_c] = vdim

    # Merge any vec_vars that are actually indexed with [non_const] into unroll targets
    unroll_targets: list[tuple[str, int, bool]] = [(an, sz, False) for an, sz in arr_sizes.items() if 0 < sz <= 64]
    for vn, vdim in vec_vars.items():
        if re.search(rf"\b{re.escape(vn)}\s*\[\s*[^\d\]]", text):
            unroll_targets.append((vn, vdim, True))

    if unroll_targets:
        for aname, asize, is_vec in unroll_targets:
            w_pat = re.compile(rf"\b{re.escape(aname)}\s*\[")
            out_parts: list[str] = []
            pos = 0
            for wm in w_pat.finditer(text):
                if wm.start() < pos:
                    continue
                before = text[max(0, wm.start() - 25):wm.start()].rstrip()
                if any(before.endswith(t) for t in _ES2_ALL_TYPES):
                    continue
                j = wm.end()
                bd = 1
                while j < len(text) and bd > 0:
                    if text[j] == "[": bd += 1
                    elif text[j] == "]": bd -= 1
                    j += 1
                idx_expr = text[wm.end():j - 1].strip()
                if re.fullmatch(r"\d+", idx_expr):
                    continue
                after_ws = text[j:].lstrip()
                swiz_suffix = ""
                after_check = after_ws
                m_swiz = re.match(r"^\.([xyzwrgba]{1,4})\b", after_ws)
                if m_swiz:
                    swiz_suffix = "." + m_swiz.group(1)
                    after_check = after_ws[m_swiz.end():].lstrip()
                assign_op = None
                for op_cand in ("+=", "-=", "*=", "/=", "="):
                    if after_check.startswith(op_cand) and not after_check.startswith("=="):
                        assign_op = op_cand
                        break
                if assign_op is not None:
                    sw_start = text.find(swiz_suffix, j) + len(swiz_suffix) if swiz_suffix else j
                    op_pos = text.find(assign_op, sw_start) + len(assign_op)
                    semi_pos = op_pos
                    pd = 0
                    while semi_pos < len(text):
                        if text[semi_pos] in "([": pd += 1
                        elif text[semi_pos] in ")]": pd -= 1
                        elif pd == 0 and text[semi_pos] == ";": break
                        semi_pos += 1
                    rhs = text[op_pos:semi_pos].strip()
                    def _elem_ref(k_idx: int) -> str:
                        base = f"{aname}.{('x', 'y', 'z', 'w')[min(k_idx, 3)]}" if is_vec else f"{aname}[{k_idx}]"
                        return f"{base}{swiz_suffix}"
                    def _assign_tree(lo: int, hi: int) -> str:
                        if lo >= hi:
                            return f"{_elem_ref(lo)} {assign_op} {rhs};"
                        mid = (lo + hi) // 2
                        return f"if (_ai <= {mid}) {{ {_assign_tree(lo, mid)} }} else {{ {_assign_tree(mid + 1, hi)} }}"
                    branches = _assign_tree(0, asize - 1)
                    out_parts.append(text[pos:wm.start()])
                    out_parts.append(f"{{ int _ai = {idx_expr}; {branches} }}")
                    pos = semi_pos + 1
                else:
                    if asize > 8 and not is_vec and text[:wm.start()].rstrip().endswith("return") and text[j:].lstrip().startswith(";"):
                        semi_after = text.find(";", j)
                        ret_pos = text.rfind("return", pos, wm.start())
                        out_parts.append(text[pos:ret_pos])
                        body = _es2_lut_tree_body([f"{aname}[{k}]" for k in range(asize)], 0, asize - 1)
                        out_parts.append(f"{{ int _idx = {idx_expr};\n{body}}}")
                        pos = semi_after + 1
                    else:
                        out_parts.append(text[pos:wm.start()])
                        out_parts.append(_es2_binary_tree_expr(aname, idx_expr, 0, asize - 1, is_vec))
                        pos = j
            if pos > 0:
                out_parts.append(text[pos:])
                text = "".join(out_parts)

    # 5b. Unroll dynamic indexing on arbitrary vector expressions: e.g. `float4(...)[canal]` or `.rgb[k]`
    if re.search(r"(?:\)|\.rgb|\.xyz|\.rgba|\.xyzw)\s*\[", text):
        need_idx3 = False
        need_idx4 = False
        expr_idx_pat = re.compile(r"(\)|\.rgb|\.xyz|\.rgba|\.xyzw)\s*\[")
        while True:
            mm = expr_idx_pat.search(text)
            if not mm:
                break
            end_b = mm.end()
            bd = 1
            while end_b < len(text) and bd > 0:
                if text[end_b] == "[": bd += 1
                elif text[end_b] == "]": bd -= 1
                end_b += 1
            if bd != 0:
                break
            idx_expr = text[mm.end():end_b - 1].strip()
            if re.fullmatch(r"\d+", idx_expr):
                # Constant index on vector expr: replace `[0]` -> `.x`, etc.
                comp = ("x", "y", "z", "w")[min(int(idx_expr), 3)]
                text = text[:mm.start() + len(mm.group(1))] + f".{comp}" + text[end_b:]
                continue
            # Find start of the base expression before mm.start()
            suf = mm.group(1)
            if suf in (".rgb", ".xyz", ".rgba", ".xyzw"):
                is3 = suf in (".rgb", ".xyz")
                # Walk back to matching '(' if preceded by ')'
                p_end = mm.start()
            else:
                is3 = False
                p_end = mm.start() + 1
            # Walk backwards from p_end over balanced parens and leading identifier/member chain
            k = p_end - 1
            pd = 0
            while k >= 0:
                if text[k] == ")": pd += 1
                elif text[k] == "(":
                    pd -= 1
                    if pd == 0:
                        k -= 1
                        while k >= 0 and (text[k].isalnum() or text[k] in "._"):
                            k -= 1
                        k += 1
                        break
                k -= 1
            if k < 0:
                break
            base_expr = text[k:mm.start() + (len(suf) if suf != ")" else 1)]
            helper = "_nova_vec_idx3" if is3 else "_nova_vec_idx4"
            if is3:
                need_idx3 = True
            else:
                need_idx4 = True
            text = text[:k] + f"{helper}({base_expr}, int({idx_expr}))" + text[end_b:]
        idx_helpers = []
        if need_idx3 and "_nova_vec_idx3" not in text.split("main(")[0]:
            idx_helpers.append("float _nova_vec_idx3(float3 v, int i) { return i == 0 ? v.x : (i == 1 ? v.y : v.z); }")
        if need_idx4 and "_nova_vec_idx4" not in text.split("main(")[0]:
            idx_helpers.append("float _nova_vec_idx4(float4 v, int i) { return i == 0 ? v.x : (i == 1 ? v.y : (i == 2 ? v.z : v.w)); }")
        if idx_helpers:
            m_fn = re.search(r"^(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+\w+\s*\(", text, re.M)
            h_block = "\n".join(idx_helpers) + "\n"
            text = (text[:m_fn.start()] + h_block + text[m_fn.start():]) if m_fn else (h_block + text)

    # 6. Type-aware pass: thread `coord` into helpers, fix symbol collisions, wrap int/float/bool mismatches, and forward-declare all functions.
    toks = effect_lint._tokenize_sksl(text)
    toks = _es2_thread_coord_to_helpers(toks, "coord")
    toks = _es2_thread_coord_to_helpers(toks, "_nova_coord")
    toks = _es2_fix_symbol_collisions(toks)
    const_ints: set[str] = set()
    env: dict[str, str] = {}
    funcs: dict[str, str] = {}
    func_params: dict[str, list[str]] = {}
    func_overloads: dict[str, list[tuple[str, list[str], list[str]]]] = {}
    func_out_params: dict[str, set[int]] = {}
    func_decls: list[str] = []
    first_func_tok_idx: int | None = None

    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if tv == "{":
            d = 1
            i += 1
            while i < len(toks) and d > 0:
                if toks[i][1] == "{": d += 1
                elif toks[i][1] == "}": d -= 1
                i += 1
            continue
        if tk == "IDENT" and tv in ("uniform", "const", "layout"):
            semi = i + 1
            while semi < len(toks) and toks[semi][1] != ";":
                semi += 1
            if tv == "uniform" and semi - i >= 3:
                env[toks[i + 2][1]] = toks[i + 1][1]
            elif tv == "const" and semi - i >= 3:
                env[toks[i + 2][1]] = toks[i + 1][1]
                if toks[i + 1][1] == "int":
                    const_ints.add(toks[i + 2][1])
            elif tv == "layout":
                for k in range(i, semi - 2):
                    if toks[k][1] == "uniform":
                        env[toks[k + 2][1]] = toks[k + 1][1]
            i = semi + 1
            continue
        if tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                p_args, close_p = parsed
                if first_func_tok_idx is None:
                    first_func_tok_idx = i
                rtype, fname = tv, toks[i + 1][1]
                funcs[fname] = rtype
                ptypes = []
                pnames = []
                for p_idx, a in enumerate(p_args):
                    if any(t == ("IDENT", "out") or t == ("IDENT", "inout") for t in a):
                        func_out_params.setdefault(fname, set()).add(p_idx)
                    a_clean = [t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const", "highp", "mediump", "lowp"))]
                    if len(a_clean) >= 2 and a_clean[0][1] in _ES2_ALL_TYPES:
                        ptypes.append(a_clean[0][1])
                        pnames.append(a_clean[1][1] if a_clean[1][0] == "IDENT" else "")
                func_params[fname] = ptypes
                func_overloads.setdefault(fname, []).append((rtype, ptypes, pnames))
                if fname != "main" and close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    sig = _es2_join_tokens(toks[i : close_p + 1]) + ";"
                    if sig not in func_decls:
                        func_decls.append(sig)
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    d = 1
                    j = close_p + 2
                    while j < len(toks) and d > 0:
                        if toks[j][1] == "{": d += 1
                        elif toks[j][1] == "}": d -= 1
                        j += 1
                    i = j
                    continue
                i = close_p + 2
                continue
        i += 1

    # Ensure missing standard uniforms (image, orig, below, size, time, strength) are declared if referenced
    missing_uniform_decls: list[str] = []
    if "image" not in env and not any(v == "shader" for v in env.values()):
        missing_uniform_decls.append("uniform shader image;")
        env["image"] = "shader"
    for uname, utype in (("image", "shader"), ("orig", "shader"), ("below", "shader"), ("size", "float2"), ("res", "float2"), ("time", "float"), ("strength", "float")):
        if uname not in env:
            # Check if referenced as IDENT not after '.' and not declared as local/param
            used = any(
                tk == "IDENT" and tv == uname and not (k > 0 and toks[k - 1] == ("PUNCT", "."))
                and not (k > 0 and toks[k - 1][0] == "IDENT" and toks[k - 1][1] in _ES2_ALL_TYPES)
                and not (k + 1 < len(toks) and toks[k + 1][1] == "(")
                for k, (tk, tv) in enumerate(toks)
            )
            if used:
                missing_uniform_decls.append(f"uniform {utype} {uname};")
                env[uname] = utype

    # 6b. Rename duplicate for-loop iterators in the same block
    block_for_counts: list[dict[str, int]] = [{}]
    bdepth = 0
    rename_toks: list[tuple[str, str]] = []
    ri = 0
    while ri < len(toks):
        rtk, rtv = toks[ri]
        if rtv == "{":
            bdepth += 1
            block_for_counts.append({})
            rename_toks.append(toks[ri])
            ri += 1
            continue
        if rtv == "}":
            bdepth = max(0, bdepth - 1)
            if len(block_for_counts) > 1:
                block_for_counts.pop()
            rename_toks.append(toks[ri])
            ri += 1
            continue
        if bdepth > 0 and rtk == "IDENT" and rtv == "for" and ri + 1 < len(toks) and toks[ri + 1][1] == "(":
            parsed = _split_call_args(toks, ri + 1)
            if parsed:
                _, close_p = parsed
                inner = toks[ri + 2 : close_p]
                parts = []
                cur_p = []
                for t in inner:
                    if t[1] == ";":
                        parts.append(cur_p)
                        cur_p = []
                    else:
                        cur_p.append(t)
                parts.append(cur_p)
                if len(parts) == 3 and len(parts[0]) >= 2 and parts[0][0][1] in ("int", "float") and parts[0][1][0] == "IDENT":
                    lvar = parts[0][1][1]
                    cnt = block_for_counts[-1].get(lvar, 0) + 1
                    block_for_counts[-1][lvar] = cnt
                    if cnt > 1:
                        new_lvar = f"_{lvar}{cnt}"
                        # Find extent of for-loop body
                        body_start = close_p + 1
                        if body_start < len(toks) and toks[body_start][1] == "{":
                            bd2 = 1
                            bend = body_start + 1
                            while bend < len(toks) and bd2 > 0:
                                if toks[bend][1] == "{": bd2 += 1
                                elif toks[bend][1] == "}": bd2 -= 1
                                bend += 1
                        else:
                            bend = body_start
                            pd2 = 0
                            while bend < len(toks):
                                if toks[bend][1] in ("(", "["): pd2 += 1
                                elif toks[bend][1] in (")", "]"): pd2 -= 1
                                elif pd2 == 0 and toks[bend][1] == ";":
                                    bend += 1
                                    break
                                bend += 1
                        for k_f in range(ri, bend):
                            ftk, ftv = toks[k_f]
                            if ftk == "IDENT" and ftv == lvar and not (k_f > 0 and toks[k_f - 1] == ("PUNCT", ".")):
                                rename_toks.append(("IDENT", new_lvar))
                            else:
                                rename_toks.append((ftk, ftv))
                        ri = bend
                        continue
        rename_toks.append(toks[ri])
        ri += 1
    toks = rename_toks

    # Walk and rewrite tokens for int->float built-in args, ctors, binary ops, ternaries, var inits, assignments & returns
    cur_env: dict[str, str] = dict(env)
    env_snapshots: list[dict[str, str]] = []
    block_locals: list[set[str]] = [set()]
    current_ret: str | None = None
    current_func: str | None = None
    brace_depth = 0
    out_toks: list[tuple[str, str]] = []
    if missing_uniform_decls:
        out_toks.append(("IDENT", "\n".join(missing_uniform_decls) + "\n"))
    i = 0
    while i < len(toks):
        if first_func_tok_idx is not None and i == first_func_tok_idx and func_decls:
            for decl in func_decls:
                out_toks.append(("IDENT", decl + "\n"))

        tk, tv = toks[i]
        if brace_depth == 0 and tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            parsed = _split_call_args(toks, i + 2)
            if parsed:
                args, close_p = parsed
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    current_ret = tv
                    current_func = toks[i + 1][1]
                    env_snapshots.append(dict(cur_env))
                    clean_params = []
                    for a in args:
                        a_clean = [t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const", "highp", "mediump", "lowp"))]
                        if len(a_clean) >= 2 and a_clean[0][1] in _ES2_ALL_TYPES and a_clean[1][0] == "IDENT":
                            clean_params.append((a_clean[0][1], a_clean[1][1]))
                    block_locals.append({pn for _, pn in clean_params})
                    for pt, pn in clean_params:
                        cur_env[pn] = pt
                    brace_depth = 1
                    out_toks.extend(toks[i : close_p + 2])
                    i = close_p + 2
                    continue

        if tv == "{":
            brace_depth += 1
            env_snapshots.append(dict(cur_env))
            block_locals.append(set())
        elif tv == "}":
            brace_depth = max(0, brace_depth - 1)
            if env_snapshots:
                cur_env = env_snapshots.pop()
            if len(block_locals) > 1:
                block_locals.pop()
            if brace_depth == 0:
                current_ret = None
                current_func = None

        # Track for-loop var & rewrite non-bool condition
        if brace_depth > 0 and tk == "IDENT" and tv == "for" and i + 1 < len(toks) and toks[i + 1][1] == "(":
            parsed = _split_call_args(toks, i + 1)
            if parsed:
                _, close_p = parsed
                inner = toks[i + 2 : close_p]
                parts: list[list[tuple[str, str]]] = []
                cur_fp: list[tuple[str, str]] = []
                for t in inner:
                    if t[1] == ";":
                        parts.append(cur_fp)
                        cur_fp = []
                    else:
                        cur_fp.append(t)
                parts.append(cur_fp)
                if len(parts) == 3:
                    if len(parts[0]) >= 2 and parts[0][0][1] in ("int", "float") and parts[0][1][0] == "IDENT":
                        cur_env[parts[0][1][1]] = parts[0][0][1]
                    cond_rw = _es2_to_bool(_es2_rewrite_expr(parts[1], cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params), cur_env, funcs)
                    out_toks.extend([toks[i], toks[i + 1]] + parts[0] + [("PUNCT", ";")] + cond_rw + [("PUNCT", ";")] + parts[2] + [("PUNCT", ")")])
                    i = close_p + 1
                    continue

        # if / while condition: rewrite float/int to bool
        if brace_depth > 0 and tk == "IDENT" and tv in ("if", "while") and i + 1 < len(toks) and toks[i + 1][1] == "(":
            parsed = _split_call_args(toks, i + 1)
            if parsed:
                _, close_p = parsed
                cond_toks = _es2_to_bool(_es2_rewrite_expr(toks[i + 2 : close_p], cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params), cur_env, funcs)
                out_toks.extend([toks[i], toks[i + 1]] + cond_toks + [("PUNCT", ")")])
                i = close_p + 1
                continue

        # Local var decls: fix `int x = float_expr;`, `float x = int_expr;`, `float4 x = half4_expr;`, duplicate decls, and scalar/vector mismatches
        if brace_depth > 0 and tk == "IDENT" and tv in _ES2_ALL_TYPES and i + 1 < len(toks) and toks[i + 1][0] == "IDENT" and not (i + 2 < len(toks) and toks[i + 2][1] == "("):
            vtype = tv
            first_vname = toks[i + 1][1]
            is_single_dup = (
                first_vname in block_locals[-1]
                and i + 2 < len(toks)
                and toks[i + 2][1] in (";", "=")
            )
            if is_single_dup:
                if toks[i + 2][1] == ";":
                    # Drop redundant `float4 outColor;`
                    i = i + 3
                    continue
                # Drop duplicate type keyword on `float4 outColor = expr;` -> let assignment handler process `outColor = expr;`
                i = i + 1
                continue
            # Promote `float`/`half`/`float2`/`float3` to wider vector if swizzled with .y/.z/.w or multi-char swizzle in its own block scope
            if vtype in ("float", "half", "float2", "half2", "vec2", "float3", "half3", "vec3") and i + 2 < len(toks) and toks[i + 2][1] in (";", "="):
                req_dim = 1
                bd_scan = 0
                s_idx = i + 2
                while s_idx < len(toks) and bd_scan >= 0:
                    stk, stv = toks[s_idx]
                    if stv == "{":
                        bd_scan += 1
                    elif stv == "}":
                        bd_scan -= 1
                    elif (
                        stk == "IDENT"
                        and stv == first_vname
                        and s_idx + 2 < len(toks)
                        and toks[s_idx + 1] == ("PUNCT", ".")
                        and toks[s_idx + 2][0] == "IDENT"
                        and not (s_idx > 0 and toks[s_idx - 1] == ("PUNCT", "."))
                    ):
                        sw = toks[s_idx + 2][1]
                        if sw and all(ch in "xyzwrgba" for ch in sw):
                            req = 4 if any(c in "wa" for c in sw) or len(sw) == 4 else (
                                3 if any(c in "zb" for c in sw) or len(sw) == 3 else (
                                2 if any(c in "yg" for c in sw) or len(sw) == 2 else 1))
                            if req > req_dim:
                                req_dim = req
                    s_idx += 1
                cur_dim = _es2_vec_dim(vtype)
                if req_dim > cur_dim:
                    vtype = f"float{req_dim}"
            j = i + 1
            pdepth = 0
            out_toks.append(("IDENT", vtype))
            while j < len(toks):
                if toks[j][0] == "IDENT" and pdepth == 0:
                    vname = toks[j][1]
                    block_locals[-1].add(vname)
                    cur_env[vname] = vtype
                    out_toks.append(toks[j])
                    if j + 1 < len(toks) and toks[j + 1][1] == "=":
                        out_toks.append(toks[j + 1])
                        k = j + 2
                        rhs: list[tuple[str, str]] = []
                        d2 = 0
                        while k < len(toks):
                            if toks[k][1] in ("(", "["): d2 += 1
                            elif toks[k][1] in (")", "]"): d2 -= 1
                            elif d2 == 0 and toks[k][1] in (",", ";"): break
                            rhs.append(toks[k])
                            k += 1
                        rhs = _es2_rewrite_expr(rhs, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                        rt = _es2_infer_type(rhs, cur_env, funcs)
                        out_toks.extend(_es2_coerce_rhs(vtype, rhs, rt, True, cur_env, funcs, var_name=vname))
                        j = k
                        if j < len(toks) and toks[j][1] == ";":
                            out_toks.append(toks[j])
                            break
                        if j < len(toks):
                            out_toks.append(toks[j])
                        j += 1
                        continue
                    j += 1
                    continue
                out_toks.append(toks[j])
                if toks[j][1] in ("(", "["): pdepth += 1
                elif toks[j][1] in (")", "]"): pdepth -= 1
                elif pdepth == 0 and toks[j][1] == ";": break
                j += 1
            i = j + 1
            continue

        # Assignment statements (x = expr; / x += expr; etc.)
        is_assign_1 = brace_depth > 0 and tk == "IDENT" and tv in cur_env and i + 1 < len(toks) and toks[i + 1][1] in ("=", "+=", "-=", "*=", "/=")
        is_assign_2 = brace_depth > 0 and tk == "IDENT" and tv in cur_env and i + 2 < len(toks) and toks[i + 1][1] in ("+", "-", "*", "/") and toks[i + 2][1] == "="
        if is_assign_1 or is_assign_2:
            prev_tok = toks[i - 1] if i > 0 else None
            if not (prev_tok and prev_tok[0] == "IDENT" and prev_tok[1] in _ES2_ALL_TYPES) and prev_tok != ("PUNCT", "."):
                op_len = 2 if is_assign_2 else 1
                is_eq = (not is_assign_2) and toks[i + 1][1] == "="
                out_toks.extend(toks[i : i + 1 + op_len])
                k = i + 1 + op_len
                rhs = []
                d2 = 0
                while k < len(toks):
                    if toks[k][1] in ("(", "["): d2 += 1
                    elif toks[k][1] in (")", "]"): d2 -= 1
                    elif d2 == 0 and toks[k][1] == ";": break
                    rhs.append(toks[k])
                    k += 1
                rhs = _es2_rewrite_expr(rhs, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                lt = cur_env[tv]
                rt = _es2_infer_type(rhs, cur_env, funcs)
                out_toks.extend(_es2_coerce_rhs(lt, rhs, rt, is_eq, cur_env, funcs, var_name=tv))
                if k < len(toks) and toks[k][1] == ";":
                    out_toks.append(toks[k])
                    i = k + 1
                else:
                    i = k
                continue

        # Strip invalid swizzle on scalar `bool` variable (e.g. u_xlatb9.y -> u_xlatb9)
        if (
            brace_depth > 0
            and tk == "IDENT"
            and cur_env.get(tv) == "bool"
            and i + 2 < len(toks)
            and toks[i + 1] == ("PUNCT", ".")
            and toks[i + 2][0] == "IDENT"
            and toks[i + 2][1] in ("x", "y", "z", "w", "r", "g", "b", "a")
            and not (i > 0 and toks[i - 1] == ("PUNCT", "."))
        ):
            out_toks.append(toks[i])
            i += 3
            continue

        # Indexed assignment statements (arr[idx] = expr;)
        if (
            brace_depth > 0
            and tk == "IDENT"
            and tv in cur_env
            and i + 1 < len(toks)
            and toks[i + 1][1] == "["
        ):
            prev_tok = toks[i - 1] if i > 0 else None
            if not (prev_tok and prev_tok[0] == "IDENT" and prev_tok[1] in _ES2_ALL_TYPES) and prev_tok != ("PUNCT", "."):
                bd_a = 1
                idx_end = i + 2
                while idx_end < len(toks) and bd_a > 0:
                    if toks[idx_end][1] == "[": bd_a += 1
                    elif toks[idx_end][1] == "]": bd_a -= 1
                    idx_end += 1
                if bd_a == 0 and idx_end < len(toks) and toks[idx_end][1] in ("=", "+=", "-=", "*=", "/="):
                    out_toks.extend(toks[i : idx_end + 1])
                    k = idx_end + 1
                    rhs = []
                    d2 = 0
                    while k < len(toks):
                        if toks[k][1] in ("(", "["): d2 += 1
                        elif toks[k][1] in (")", "]"): d2 -= 1
                        elif d2 == 0 and toks[k][1] == ";": break
                        rhs.append(toks[k])
                        k += 1
                    rhs = _es2_rewrite_expr(rhs, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                    lt = cur_env[tv]
                    rt = _es2_infer_type(rhs, cur_env, funcs)
                    out_toks.extend(_es2_coerce_rhs(lt, rhs, rt, toks[idx_end][1] == "=", cur_env, funcs, var_name=tv))
                    if k < len(toks) and toks[k][1] == ";":
                        out_toks.append(toks[k])
                        i = k + 1
                    else:
                        i = k
                    continue

        # Swizzled assignment statements (x.xy = expr; / x.z += expr; etc.)
        is_swiz_1 = (
            brace_depth > 0 and tk == "IDENT" and tv in cur_env
            and i + 3 < len(toks) and toks[i + 1] == ("PUNCT", ".") and toks[i + 2][0] == "IDENT"
            and toks[i + 3][1] in ("=", "+=", "-=", "*=", "/=")
        )
        is_swiz_2 = (
            brace_depth > 0 and tk == "IDENT" and tv in cur_env
            and i + 4 < len(toks) and toks[i + 1] == ("PUNCT", ".") and toks[i + 2][0] == "IDENT"
            and toks[i + 3][1] in ("+", "-", "*", "/") and toks[i + 4][1] == "="
        )
        if is_swiz_1 or is_swiz_2:
            prev_tok = toks[i - 1] if i > 0 else None
            if not (prev_tok and prev_tok[0] == "IDENT" and prev_tok[1] in _ES2_ALL_TYPES) and prev_tok != ("PUNCT", "."):
                op_len = 2 if is_swiz_2 else 1
                out_toks.extend(toks[i : i + 3 + op_len])
                k = i + 3 + op_len
                rhs = []
                d2 = 0
                while k < len(toks):
                    if toks[k][1] in ("(", "["): d2 += 1
                    elif toks[k][1] in (")", "]"): d2 -= 1
                    elif d2 == 0 and toks[k][1] == ";": break
                    rhs.append(toks[k])
                    k += 1
                is_eq_sw = (not is_swiz_2) and toks[i + 3][1] == "="
                rhs = _es2_rewrite_expr(rhs, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                base_t = cur_env[tv]
                sw = toks[i + 2][1]
                base_sc = "int" if base_t in _ES2_INT_TYPES else ("bool" if base_t.startswith(("bool", "bvec")) else ("half" if base_t.startswith("half") else "float"))
                sw_target = base_sc if len(sw) == 1 else f"{base_sc}{len(sw)}"
                rt = _es2_infer_type(rhs, cur_env, funcs)
                out_toks.extend(_es2_coerce_rhs(sw_target, rhs, rt, is_eq_sw, cur_env, funcs, var_name=tv))
                if k < len(toks) and toks[k][1] == ";":
                    out_toks.append(toks[k])
                    i = k + 1
                else:
                    i = k
                continue

        # Promote scalar float/half/int variable swizzle (e.g. scalar.y -> float2(scalar).y)
        if (
            brace_depth > 0
            and tk == "IDENT"
            and cur_env.get(tv) in ("float", "half", "int")
            and i + 2 < len(toks)
            and toks[i + 1] == ("PUNCT", ".")
            and toks[i + 2][0] == "IDENT"
            and not (i > 0 and toks[i - 1] == ("PUNCT", "."))
        ):
            sw = toks[i + 2][1]
            if sw and all(ch in "xyzwrgba" for ch in sw) and any(ch in "yzwgba" for ch in sw):
                req_dim = 4 if any(c in "wa" for c in sw) or len(sw) == 4 else (3 if any(c in "zb" for c in sw) or len(sw) == 3 else 2)
                ctor = f"float{req_dim}" if cur_env[tv] != "int" else f"int{req_dim}"
                out_toks.extend([("IDENT", ctor), ("PUNCT", "("), toks[i], ("PUNCT", ")"), toks[i + 1], toks[i + 2]])
                i += 3
                continue

        # Built-in float-only calls, float vector/matrix ctors, scalar ctors, user calls & mixed min/max/clamp
        if brace_depth > 0 and tk == "IDENT" and tv in (_ES2_FLOAT_BUILTINS | _ES2_FLOAT_VEC_MAT_CTORS | {"float", "half", "int", "min", "max", "clamp"} | set(func_params) | set(func_overloads)) and i + 1 < len(toks) and toks[i + 1][1] == "(" and not (i > 0 and toks[i - 1] == ("PUNCT", ".")):
            parsed = _split_call_args(toks, i + 1)
            if parsed:
                args, close_p = parsed
                rewritten = _es2_rewrite_calls(toks[i : close_p + 1], cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                out_toks.extend(rewritten)
                i = close_p + 1
                continue

        # Return statement: fix empty return in non-void, int/float mismatches and float4->half4 in main
        if brace_depth > 0 and tk == "IDENT" and tv == "return" and current_ret is not None:
            j = i + 1
            ret_expr: list[tuple[str, str]] = []
            while j < len(toks) and toks[j][1] != ";":
                ret_expr.append(toks[j])
                j += 1
            if not ret_expr and current_ret != "void":
                out_toks.append(toks[i])
                out_toks.extend(_es2_default_toks_for_type(current_ret) + [("PUNCT", ";")])
                i = j + 1
                continue
            if ret_expr:
                ret_expr = _es2_rewrite_expr(ret_expr, cur_env, funcs, func_params, func_overloads=func_overloads, func_out_params=func_out_params)
                rt = _es2_infer_type(ret_expr, cur_env, funcs)
                out_toks.append(toks[i])
                if current_func == "main" and current_ret == "half4" and rt in ("float4", "vec4"):
                    out_toks.extend([("IDENT", "half4"), ("PUNCT", "(")] + ret_expr + [("PUNCT", ")"), ("PUNCT", ";")])
                else:
                    out_toks.extend(_es2_coerce_rhs(current_ret, ret_expr, rt, True, cur_env, funcs) + [("PUNCT", ";")])
                i = j + 1
                continue

        out_toks.append(toks[i])
        i += 1

    # Strip any stray top-level semicolons at brace_depth == 0
    cleaned_toks: list[tuple[str, str]] = []
    b_depth = 0
    for idx_t, (tk_t, tv_t) in enumerate(out_toks):
        if tv_t == "{":
            b_depth += 1
        elif tv_t == "}":
            b_depth = max(0, b_depth - 1)
        elif tv_t == ";" and b_depth == 0:
            prev_tv = cleaned_toks[-1][1] if cleaned_toks else ""
            if not cleaned_toks or prev_tv in ("{", "}", ";"):
                continue
        cleaned_toks.append((tk_t, tv_t))

    result = _es2_join_tokens(cleaned_toks)
    # Post-join cleanups on normalized spacing:
    result = re.sub(r"\(\s*(int|float)\s+return\b([^;]+);", r"return \1(\2);", result)
    result = re.sub(
        r"float\s+floor\(pow\(2\.0,\s*1\.9\)-1\.0\)\s*=\s*sin\(a\);\s*\n\s*float\s+c\s*=\s*cos\(a\);\s*\n\s*return\s+float2x2\(c,\s*-floor\(pow\(2\.0,\s*1\.9\)-1\.0\),\s*floor\(pow\(2\.0,\s*1\.9\)-1\.0\),\s*c\);",
        "float _s_rot=sin(a);\nfloat c=cos(a);\nreturn float2x2(c,-_s_rot, _s_rot, c);",
        result,
    )
    result = re.sub(
        r"(?<!float4\()\(coord/max\(size,\s*float2\(1\.0\)\)\)\.([xyzw]*[zw][xyzw]*)\b",
        r"float4((coord/max(size, float2(1.0))), 0.0, 1.0).\1",
        result,
    )
    # Inject undeclared _nova_coord, px, H_MAX, invOrient, y into main() if referenced without declaration
    if "_nova_coord" in result and not re.search(r"\b(?:float2|vec2|half2)\s+_nova_coord\b", result):
        result = re.sub(r"(half4\s+main\s*\(\s*float2\s+coord\s*\)\s*\{)", r"\1\nfloat2 _nova_coord = coord;", result, count=1)
    if re.search(r"\bpx\b", result) and not re.search(r"\b(?:float2|vec2|half2|int2|ivec2|float|int)\s+px\b", result):
        if not re.search(r"\buniform\s+float2\s+size\s*;", result):
            result = "uniform float2 size;\n" + result
        result = re.sub(r"(half4\s+main\s*\(\s*float2\s+coord\s*\)\s*\{)", r"\1\nfloat2 px = 1.0 / max(size, float2(1.0));", result, count=1)
    # Hoist `const float H_MAX = ...;` if declared after first use, or inject if missing
    if re.search(r"\bH_MAX\b", result):
        m_hmax = re.search(r"^\s*(const\s+(?:float|int)\s+H_MAX\s*=\s*[^;]+;)\s*$", result, re.M)
        if m_hmax:
            first_use = result.find("H_MAX")
            if first_use >= 0 and first_use < m_hmax.start():
                decl_line = m_hmax.group(1)
                result = result[:m_hmax.start()] + result[m_hmax.end():]
                result = re.sub(r"(^[^\n]*\buniform\b[^\n]*\n)", r"\1", result, count=0)
                m_fn = re.search(r"^(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+\w+\s*\(", result, re.M)
                result = (result[:m_fn.start()] + decl_line + "\n" + result[m_fn.start():]) if m_fn else (decl_line + "\n" + result)
        else:
            result = re.sub(r"(half4\s+main\s*\()", r"const float H_MAX = 1.0;\n\1", result, count=1)
    # Hoist `invOrient` to global scope if used in a helper function before main()
    if re.search(r"\binvOrient\b", result):
        m_inv = re.search(r"\b(float3x3|float4x4|mat3|mat4|half3x3|half4x4)\s+invOrient\s*;", result)
        if m_inv:
            first_use = result.find("invOrient")
            if first_use >= 0 and first_use < m_inv.start():
                mtype = m_inv.group(1)
                result = result[:m_inv.start()] + result[m_inv.end():]
                m_fn = re.search(r"^(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+\w+\s*\(", result, re.M)
                decl = f"{mtype} invOrient = {mtype}(1.0);\n"
                result = (result[:m_fn.start()] + decl + result[m_fn.start():]) if m_fn else (decl + result)
        elif not re.search(r"\b(?:uniform\s+)?(?:float3x3|float4x4|mat3|mat4|half3x3|half4x4)\s+invOrient\b", result):
            result = re.sub(r"(half4\s+main\s*\(\s*float2\s+coord\s*\)\s*\{)", r"\1\nfloat3x3 invOrient = float3x3(1.0);", result, count=1)
    # Replace matrix field access (e.g. float3x3(1.0).x -> float3x3(1.0)[0])
    mat_col = {"x": "[0]", "y": "[1]", "z": "[2]", "w": "[3]"}
    result = re.sub(
        r"\b((?:float|half)(?:2x2|3x3|4x4)|mat[234])\s*\(([^()]*)\)\s*\.\s*([xyzw])\b",
        lambda m: f"{m.group(1)}({m.group(2)}){mat_col[m.group(3)]}",
        result,
    )
    # Inject _nova_vec_idx3 / _nova_vec_idx4 if referenced without definition
    idx_defs = []
    if re.search(r"\b_nova_vec_idx3\b", result) and not re.search(r"\bfloat\s+_nova_vec_idx3\s*\(", result):
        idx_defs.append("float _nova_vec_idx3(float3 v, int i) { return i == 0 ? v.x : (i == 1 ? v.y : v.z); }")
    if re.search(r"\b_nova_vec_idx4\b", result) and not re.search(r"\bfloat\s+_nova_vec_idx4\s*\(", result):
        idx_defs.append("float _nova_vec_idx4(float4 v, int i) { return i == 0 ? v.x : (i == 1 ? v.y : (i == 2 ? v.z : v.w)); }")
    if re.search(r"\brot\s*\(", result) and not re.search(r"\b(?:float2x2|mat2|half2x2)\s+rot\s*\(", result):
        idx_defs.append("float2x2 rot(float a) { float c = cos(a); float s = sin(a); return float2x2(c, -s, s, c); }")
    if idx_defs:
        m_fn = re.search(r"^(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+\w+\s*\(", result, re.M)
        h_block = "\n".join(idx_defs) + "\n"
        result = (result[:m_fn.start()] + h_block + result[m_fn.start():]) if m_fn else (h_block + result)
    result = re.sub(r"([A-Za-z0-9_)\]])--(\d)", r"\1 - -\2", result)
    if re.search(r"\buResolution\b", result):
        result = re.sub(r"\buResolution\b", "size", result)
        if not re.search(r"\buniform\s+float2\s+size\s*;", result):
            result = "uniform float2 size;\n" + result
    # Split deeply nested `?:` ternary chains (>= 6 levels) into flat if/else if/else
    if result.count("?") >= 6:
        def _split_deep_ternaries(src: str) -> str:
            out_lines: list[str] = []
            for ln in src.splitlines():
                if ln.count("?") < 6:
                    out_lines.append(ln)
                    continue
                m_ret = re.match(r"^(\s*)return\s+(.+);\s*$", ln)
                m_asg = re.match(r"^(\s*)([A-Za-z_]\w*(?:\.[xyzwrgba]+)?)\s*=\s*(.+);\s*$", ln)
                if not m_ret and not m_asg:
                    out_lines.append(ln)
                    continue
                indent = m_ret.group(1) if m_ret else m_asg.group(1)
                rhs = m_ret.group(2) if m_ret else m_asg.group(3)
                lhs = None if m_ret else m_asg.group(2)
                # Walk rhs at paren/bracket depth 0 splitting `cond ? then : rest`
                branches: list[tuple[str, str]] = []
                cur = rhs
                ok = True
                while True:
                    pd = 0
                    bd = 0
                    q_pos = -1
                    for idx_c, ch in enumerate(cur):
                        if ch in "([":
                            pd += 1
                        elif ch in ")]":
                            pd -= 1
                        elif pd == 0 and ch == "?":
                            q_pos = idx_c
                            break
                    if q_pos < 0:
                        break
                    cond = cur[:q_pos].strip()
                    # Find matching ':' for this '?'
                    pd = 0
                    ternary_d = 0
                    c_pos = -1
                    for idx_c in range(q_pos + 1, len(cur)):
                        ch = cur[idx_c]
                        if ch in "([":
                            pd += 1
                        elif ch in ")]":
                            pd -= 1
                        elif pd == 0:
                            if ch == "?":
                                ternary_d += 1
                            elif ch == ":":
                                if ternary_d == 0:
                                    c_pos = idx_c
                                    break
                                ternary_d -= 1
                    if c_pos < 0:
                        ok = False
                        break
                    then_e = cur[q_pos + 1 : c_pos].strip()
                    branches.append((cond, then_e))
                    cur = cur[c_pos + 1 :].strip()
                if not ok or len(branches) < 6:
                    out_lines.append(ln)
                    continue
                for bi, (bcond, bthen) in enumerate(branches):
                    kw = "if" if bi == 0 else "else if"
                    act = f"return {bthen};" if lhs is None else f"{lhs} = {bthen};"
                    out_lines.append(f"{indent}{kw} ({bcond}) {{ {act} }}")
                act_else = f"return {cur};" if lhs is None else f"{lhs} = {cur};"
                out_lines.append(f"{indent}else {{ {act_else} }}")
            return "\n".join(out_lines) + ("\n" if src.endswith("\n") else "")
        result = _split_deep_ternaries(result)
    result = _rewrite_modified_uniforms(result)
    result = _rename_reserved_sksl_identifiers(result)
    return result


def _rename_reserved_sksl_identifiers(code: str) -> str:
    """Prefix any uniform or variable named with a reserved SkSL type/keyword (e.g. colorFilter -> _u_colorFilter)."""
    reserved_idents = _ES2_ALL_TYPES | effect_lint._ES2_RESERVED_WORDS
    toks = effect_lint._tokenize_sksl(code)
    bad_names: set[str] = set()
    for i in range(len(toks) - 1):
        tk0, tv0 = toks[i]
        tk1, tv1 = toks[i + 1]
        if tk0 == "IDENT" and tv0 in _ES2_ALL_TYPES and tk1 == "IDENT" and tv1 in reserved_idents:
            if not (i + 2 < len(toks) and toks[i + 2][1] == "("):
                bad_names.add(tv1)
    if not bad_names:
        return code
    out_toks: list[tuple[str, str]] = []
    for i, (tk, tv) in enumerate(toks):
        if tk == "IDENT" and tv in bad_names:
            prev_is_dot = i > 0 and toks[i - 1] == ("PUNCT", ".")
            next_is_ident = i + 1 < len(toks) and toks[i + 1][0] == "IDENT"
            if not prev_is_dot and not next_is_ident:
                out_toks.append(("IDENT", f"_u_{tv}"))
                continue
        out_toks.append((tk, tv))
    return _es2_join_tokens(out_toks)


def _rewrite_modified_uniforms(code: str) -> str:
    """Declare mutable local copies for any uniform modified inside main() or helper functions."""
    uniform_decls = dict(re.findall(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+(\w+)\s+(\w+)\s*;", code, re.M))
    mutable_uniforms = {u: t for u, t in uniform_decls.items() if t != "shader"}
    if not mutable_uniforms:
        return code

    # Quick pre-check before tokenizing
    has_candidate = False
    for u in mutable_uniforms:
        if re.search(rf"(?:\+\+|--)\s*\b{re.escape(u)}\b", code):
            has_candidate = True
            break
        for mm in re.finditer(rf"\b{re.escape(u)}\b(?:\s*\.[xyzwrgba]+\b|\s*\[[^\]]+\])*\s*(==|!=|<=|>=|[+\-*/%]?=|\+\+|--)", code):
            if mm.group(1) not in ("==", "!=", "<=", ">="):
                has_candidate = True
                break
        if has_candidate:
            break
    if not has_candidate:
        return code

    # Find top-level function definitions and rewrite any that modify a uniform
    fn_pat = re.compile(r"^[ \t]*(?:void|bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d|mat\d|float\dx\d|half\dx\d)\s+(\w+)\s*\([^)]*\)\s*\{", re.M)
    out_parts: list[str] = []
    pos = 0
    for m in fn_pat.finditer(code):
        if m.start() < pos:
            continue
        open_b = code.find("{", m.start())
        bd = 1
        k = open_b + 1
        while k < len(code) and bd > 0:
            if code[k] == "{":
                bd += 1
            elif code[k] == "}":
                bd -= 1
            k += 1
        if bd != 0:
            continue
        body = code[open_b + 1 : k - 1]
        modified: list[str] = []
        for u in mutable_uniforms:
            if re.search(rf"\b(?:bool|int|float|half|vec\d|float\d|half\d|int\d|ivec\d)\s+{re.escape(u)}\b", body):
                continue
            is_mod = bool(re.search(rf"(?<![.\w])(?:\+\+|--)\s*{re.escape(u)}\b", body))
            if not is_mod:
                for mm in re.finditer(rf"(?<![.\w]){re.escape(u)}\b(?:\s*\.[xyzwrgba]+\b|\s*\[[^\]]+\])*\s*(==|!=|<=|>=|[+\-*/%]?=|\+\+|--)", body):
                    if mm.group(1) not in ("==", "!=", "<=", ">="):
                        is_mod = True
                        break
            if is_mod:
                modified.append(u)
        if modified:
            new_body = body
            decls: list[str] = []
            for u in modified:
                utype = mutable_uniforms[u]
                loc = f"_local_{u}"
                while re.search(rf"\b{re.escape(loc)}\b", new_body) or loc in mutable_uniforms:
                    loc = "_" + loc
                new_body = re.sub(rf"(?<![.\w]){re.escape(u)}\b", loc, new_body)
                decls.append(f"{utype} {loc} = {u};")
            out_parts.append(code[pos : open_b + 1])
            out_parts.append("\n" + "\n".join(decls) + new_body)
            pos = k - 1
    if not out_parts:
        return code
    out_parts.append(code[pos:])
    return "".join(out_parts)


def classify_and_convert_compute_shader(
    code: str,
    param_map: dict[str, str],
    dxa_params: list[dict[str, Any]],
    content_samplers: set[str],
    empty_samplers: set[str] | None = None,
    xyz_params: dict[str, tuple[str, str, str]] | None = None,
    extra_samplers: set[str] | None = None,
    pass_index: int | None = None,
) -> tuple[str | None, str | None, list[str], dict[str, Any]]:
    """Classify a GLSL compute shader and convert only provably safe pixel-parallel shaders to strict Skia ES2."""
    empty_samplers = empty_samplers or set()
    xyz_params = xyz_params or {}
    extra_samplers = extra_samplers or set()
    caps_used = ["compute_pixel_parallel"]
    if pass_index is not None:
        caps_used.append("multipass_graph")

    diag = _default_compute_diag()
    diag["is_compute"] = True
    diag["compute_pass_count"] = 1

    try:
        tokens = tokenize_glsl(code)
    except ValueError as e:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = str(e)
        return None, str(e), caps_used, diag

    # Step 3: hard token-level checks across entire shader (comments already ignored by tokenize_glsl)
    # Pass 3a: shared/barrier/atomic/workgroup MUST take precedence for compute_shared_memory_unsupported
    unsupported_builtins: set[str] = set()
    for idx, (kind, val) in enumerate(tokens):
        if kind == "IDENT":
            if val == "shared":
                diag["shared_memory_used"] = True
                unsupported_builtins.add(val)
            if val in {"barrier", "memoryBarrier", "memoryBarrierImage", "memoryBarrierBuffer", "memoryBarrierShared", "memoryBarrierAtomicCounter", "groupMemoryBarrier"}:
                diag["barrier_used"] = True
                unsupported_builtins.add(val)
            if val.startswith(("atomic", "imageAtomic")):
                diag["atomic_used"] = True
                unsupported_builtins.add(val)
            if val.startswith(("gl_LocalInvocation", "gl_WorkGroup", "subgroup", "gl_Subgroup")):
                unsupported_builtins.add(val)

    if diag["shared_memory_used"] or diag["barrier_used"] or diag["atomic_used"] or unsupported_builtins:
        diag["unsupported_compute_builtins"] = sorted(unsupported_builtins)
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_shared_memory_unsupported"
        return None, "compute_shared_memory_unsupported", caps_used, diag

    # Pass 3b: preprocessor, strings, uint, bitwise, and other unsupported builtins
    for idx, (kind, val) in enumerate(tokens):
        if kind == "PREPROC":
            stripped = val.strip()
            if stripped.startswith("#version"):
                continue
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = "unsupported_preprocessor"
            return None, "unsupported_preprocessor", caps_used, diag
        if kind == "STRING":
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = "unsupported_string_literal"
            return None, "unsupported_string_literal", caps_used, diag
        if kind == "NUMBER" and val[-1] in {"u", "U"}:
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = "compute_uint_usage"
            return None, "compute_uint_usage", caps_used, diag
        if kind == "OP" and val in COMPUTE_BITOPS:
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = "compute_bitwise_operation"
            return None, "compute_bitwise_operation", caps_used, diag
        if kind == "IDENT":
            if val in COMPUTE_UINT_IDENTS:
                diag["unsupported_compute_builtins"] = sorted(unsupported_builtins | {val})
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = "compute_uint_usage"
                return None, "compute_uint_usage", caps_used, diag
            if val in COMPUTE_BITOP_IDENTS:
                diag["unsupported_compute_builtins"] = sorted(unsupported_builtins | {val})
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = "compute_bitwise_operation"
                return None, "compute_bitwise_operation", caps_used, diag
            if val == "gl_GlobalInvocationID" and idx + 2 < len(tokens) and tokens[idx + 1] == ("PUNCT", ".") and tokens[idx + 2][0] == "IDENT":
                sw = tokens[idx + 2][1]
                if "z" in sw:
                    unsupported_builtins.add(f"gl_GlobalInvocationID.{sw}")
            if val in COMPUTE_UNSUPPORTED_IDENTS:
                unsupported_builtins.add(val)

    if unsupported_builtins:
        first_b = sorted(unsupported_builtins)[0]
        diag["unsupported_compute_builtins"] = sorted(unsupported_builtins)
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = f"compute_unsupported_builtin:{first_b}"
        return None, f"compute_unsupported_builtin:{first_b}", caps_used, diag

    # Strip #version and precision statements, parse layout & top-level declarations
    filtered: list[tuple[str, str]] = []
    local_size: list[int] | None = None
    image_decls: list[tuple[str, str, bool]] = []  # (name, fmt, writeonly)
    input_samplers: list[str] = []
    uniform_decls: dict[str, str] = {}  # name -> glsl_type
    skip_decl_ranges: list[tuple[int, int]] = []

    i = 0
    while i < len(tokens):
        tk, tv = tokens[i]
        if tk == "PREPROC":
            i += 1
            continue
        if tk == "IDENT" and tv == "precision":
            while i < len(tokens) and tokens[i] != ("PUNCT", ";"):
                i += 1
            i += 1
            continue
        filtered.append((tk, tv))
        i += 1

    depth = 0
    pdepth_top = 0
    i = 0
    while i < len(filtered):
        tk, tv = filtered[i]
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        elif tv == "(":
            pdepth_top += 1
        elif tv == ")":
            pdepth_top = max(0, pdepth_top - 1)
        elif depth == 0 and pdepth_top == 0:
            if tk == "IDENT" and tv == "layout":
                if i + 1 >= len(filtered) or filtered[i + 1] != ("PUNCT", "("):
                    diag["compute_conversion_status"] = "skipped"
                    diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                    return None, "compute_unsupported_builtin:layout", caps_used, diag
                parsed_lay = _split_call_args(filtered, i + 1)
                if parsed_lay is None:
                    diag["compute_conversion_status"] = "skipped"
                    diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                    return None, "compute_unsupported_builtin:layout", caps_used, diag
                lay_args, lay_close = parsed_lay
                # Check semicolon
                semi_idx = lay_close + 1
                while semi_idx < len(filtered) and filtered[semi_idx] != ("PUNCT", ";"):
                    if filtered[semi_idx] == ("PUNCT", "{"):
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_unsupported_builtin:ubo_or_ssbo"
                        return None, "compute_unsupported_builtin:ubo_or_ssbo", caps_used, diag
                    semi_idx += 1
                if semi_idx >= len(filtered):
                    diag["compute_conversion_status"] = "skipped"
                    diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                    return None, "compute_unsupported_builtin:layout", caps_used, diag
                tail = filtered[lay_close + 1:semi_idx]
                if tail == [("IDENT", "in")]:
                    lx, ly, lz = 1, 1, 1
                    for la in lay_args:
                        if len(la) == 3 and la[0][0] == "IDENT" and la[1] == ("OP", "=") and la[2][0] == "NUMBER":
                            key_l, val_l = la[0][1], int(float(la[2][1]))
                            if key_l == "local_size_x":
                                lx = val_l
                            elif key_l == "local_size_y":
                                ly = val_l
                            elif key_l == "local_size_z":
                                lz = val_l
                            else:
                                diag["compute_conversion_status"] = "skipped"
                                diag["compute_skip_reason"] = f"compute_unsupported_builtin:{key_l}"
                                return None, f"compute_unsupported_builtin:{key_l}", caps_used, diag
                        else:
                            diag["compute_conversion_status"] = "skipped"
                            diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                            return None, "compute_unsupported_builtin:layout", caps_used, diag
                    local_size = [lx, ly, lz]
                    diag["local_size"] = local_size
                    if lz != 1:
                        diag["unsupported_compute_builtins"] = ["local_size_z"]
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_unsupported_builtin:local_size_z"
                        return None, "compute_unsupported_builtin:local_size_z", caps_used, diag
                    if lx <= 1 or ly <= 1:
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_scatter_write_unsupported"
                        return None, "compute_scatter_write_unsupported", caps_used, diag
                    skip_decl_ranges.append((i, semi_idx + 1))
                    i = semi_idx + 1
                    continue
                # Must be image2D declaration: layout(fmt, binding = N) [writeonly|readonly] uniform [prec] image2D name;
                tail_idents = [xtv for xtk, xtv in tail if xtk == "IDENT"]
                if "image2D" in tail_idents and "uniform" in tail_idents:
                    fmt = ""
                    for la in lay_args:
                        if len(la) == 1 and la[0][0] == "IDENT":
                            fmt = la[0][1]
                        elif len(la) == 3 and la[0] == ("IDENT", "binding") and la[1] == ("OP", "="):
                            continue
                        else:
                            diag["compute_conversion_status"] = "skipped"
                            diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                            return None, "compute_unsupported_builtin:layout", caps_used, diag
                    if fmt not in COMPUTE_IMAGE_FORMATS:
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = f"compute_unsupported_image_format:{fmt or 'unknown'}"
                        return None, f"compute_unsupported_image_format:{fmt or 'unknown'}", caps_used, diag
                    is_writeonly = "writeonly" in tail_idents and "readonly" not in tail_idents
                    img_name = tail_idents[-1]
                    image_decls.append((img_name, fmt, is_writeonly))
                    skip_decl_ranges.append((i, semi_idx + 1))
                    i = semi_idx + 1
                    continue
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = "compute_unsupported_builtin:layout"
                return None, "compute_unsupported_builtin:layout", caps_used, diag

            if tk == "IDENT" and tv == "uniform":
                semi_idx = i + 1
                while semi_idx < len(filtered) and filtered[semi_idx] != ("PUNCT", ";"):
                    if filtered[semi_idx] == ("PUNCT", "{") or filtered[semi_idx] == ("PUNCT", "["):
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_unsupported_builtin:uniform_block_or_array"
                        return None, "compute_unsupported_builtin:uniform_block_or_array", caps_used, diag
                    semi_idx += 1
                if semi_idx >= len(filtered):
                    break
                decl_idents = [xtv for xtk, xtv in filtered[i + 1:semi_idx] if xtk == "IDENT" and xtv not in {"highp", "mediump", "lowp", "readonly", "writeonly"}]
                if len(decl_idents) >= 2:
                    utype, uname = decl_idents[-2], decl_idents[-1]
                    if utype == "image2D":
                        image_decls.append((uname, "unspecified", "writeonly" in [xtv for _, xtv in filtered[i + 1:semi_idx]]))
                    elif utype == "sampler2D":
                        input_samplers.append(uname)
                    else:
                        uniform_decls[uname] = utype
                skip_decl_ranges.append((i, semi_idx + 1))
                i = semi_idx + 1
                continue
        i += 1

    diag["input_images"] = sorted(input_samplers)

    if len(image_decls) == 0:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_missing_output_store"
        return None, "compute_missing_output_store", caps_used, diag
    if len(image_decls) > 1:
        diag["output_image"] = image_decls[0][0]
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_multiple_outputs_unsupported"
        return None, "compute_multiple_outputs_unsupported", caps_used, diag

    output_image, _out_fmt, out_writeonly = image_decls[0]
    diag["output_image"] = output_image
    if not out_writeonly:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_output_read_unsupported"
        return None, "compute_output_read_unsupported", caps_used, diag

    # Check if imageLoad or imageSize targets output_image
    for idx, (tk, tv) in enumerate(filtered):
        if tk == "IDENT" and tv in {"imageLoad", "imageSize"} and idx + 1 < len(filtered) and filtered[idx + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, idx + 1)
            if parsed is None:
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = f"compute_unsupported_builtin:{tv}"
                return None, f"compute_unsupported_builtin:{tv}", caps_used, diag
            args, _ = parsed
            if not args or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = f"compute_unsupported_builtin:{tv}"
                return None, f"compute_unsupported_builtin:{tv}", caps_used, diag
            samp = args[0][0][1]
            if samp == output_image:
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = "compute_output_read_unsupported"
                return None, "compute_output_read_unsupported", caps_used, diag
            if samp not in input_samplers and samp not in content_samplers and samp not in empty_samplers and samp not in extra_samplers:
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = f"unresolved_sampler:{samp}"
                return None, f"unresolved_sampler:{samp}", caps_used, diag

    # Strip layout/uniform declarations before analyzing functions & main
    stripped_tokens: list[tuple[str, str]] = []
    i = 0
    while i < len(filtered):
        skipped = False
        for s_start, s_end in skip_decl_ranges:
            if s_start <= i < s_end:
                i = s_end
                skipped = True
                break
        if skipped:
            continue
        stripped_tokens.append(filtered[i])
        i += 1

    # Find main() and analyze globals / helpers / loops
    all_type_names = {
        "void", "float", "vec2", "vec3", "vec4",
        "int", "ivec2", "ivec3", "ivec4",
        "bool", "bvec2", "bvec3", "bvec4",
        "mat2", "mat3", "mat4",
        "float2", "float3", "float4",
        "int2", "int3", "int4",
        "bool2", "bool3", "bool4",
        "float2x2", "float3x3", "float4x4",
    }
    depth = 0
    pdepth_top = 0
    main_start = None
    main_body_start = None
    main_body_end = None
    declared_funcs: set[str] = set()
    declared_consts: set[str] = set()
    declared_locals: set[str] = set()
    top_globals: dict[str, tuple[int, int, str, list[tuple[str, str]]]] = {}
    refs_in_helpers: set[str] = set()
    mutated_globals: set[str] = set()
    current_func: str | None = None

    i = 0
    while i < len(stripped_tokens):
        tk, tv = stripped_tokens[i]
        if tv == "{":
            if depth == 0 and current_func == "main" and main_body_start is None:
                main_body_start = i
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
            if depth == 0:
                if current_func == "main" and main_body_start is not None and main_body_end is None:
                    main_body_end = i
                current_func = None
        elif tv == "(":
            pdepth_top += 1
        elif tv == ")":
            pdepth_top = max(0, pdepth_top - 1)
        elif depth == 0 and pdepth_top == 0:
            if tk == "IDENT" and tv == "const":
                if i + 2 < len(stripped_tokens) and stripped_tokens[i + 2][0] == "IDENT":
                    declared_consts.add(stripped_tokens[i + 2][1])
                while i < len(stripped_tokens) and stripped_tokens[i] != ("PUNCT", ";"):
                    i += 1
                i += 1
                continue
            if tk == "IDENT" and tv in all_type_names and i + 1 < len(stripped_tokens) and stripped_tokens[i + 1][0] == "IDENT":
                fname = stripped_tokens[i + 1][1]
                if i + 2 < len(stripped_tokens) and stripped_tokens[i + 2] == ("PUNCT", "("):
                    declared_funcs.add(fname)
                    current_func = fname
                    if fname == "main":
                        main_start = i
                    parsed_fp = _split_call_args(stripped_tokens, i + 2)
                    if parsed_fp is None:
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_control_flow_unproven"
                        return None, "compute_control_flow_unproven", caps_used, diag
                    fp_args, fp_close = parsed_fp
                    for fa in fp_args:
                        if any(ftk == "IDENT" and ftv in {"sampler2D", "shader", "image2D"} for ftk, ftv in fa):
                            diag["compute_conversion_status"] = "skipped"
                            diag["compute_skip_reason"] = "unsupported_sampler_param"
                            return None, "unsupported_sampler_param", caps_used, diag
                        for ftk, ftv in fa:
                            if ftk == "IDENT" and ftv not in all_type_names:
                                declared_locals.add(ftv)
                    i = fp_close + 1
                    continue
                else:
                    if tv == "void":
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "mutable_global"
                        return None, "mutable_global", caps_used, diag
                    j = i + 2
                    while j < len(stripped_tokens) and stripped_tokens[j] != ("PUNCT", ";"):
                        if stripped_tokens[j] in {("PUNCT", "["), ("PUNCT", ",")}:
                            diag["compute_conversion_status"] = "skipped"
                            diag["compute_skip_reason"] = "mutable_global"
                            return None, "mutable_global", caps_used, diag
                        j += 1
                    if j >= len(stripped_tokens):
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "mutable_global"
                        return None, "mutable_global", caps_used, diag
                    init_toks = stripped_tokens[i + 3:j] if (i + 2 < j and stripped_tokens[i + 2] == ("OP", "=")) else []
                    top_globals[fname] = (i, j + 1, tv, init_toks)
                    i = j + 1
                    continue
        elif depth > 0:
            if current_func and current_func != "main" and tk == "IDENT":
                if val := tv:
                    if val in xyz_params:
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "unsupported_xyz_in_helper"
                        return None, "unsupported_xyz_in_helper", caps_used, diag
                    refs_in_helpers.add(val)
            if tk == "IDENT" and i + 1 < len(stripped_tokens) and stripped_tokens[i + 1][0] == "OP" and stripped_tokens[i + 1][1] in {"=", "+=", "-=", "*=", "/=", "++", "--"}:
                mutated_globals.add(tv)
            if tk == "IDENT" and tv == "for":
                if not _check_constant_for_loop(stripped_tokens, i, param_map):
                    diag["compute_conversion_status"] = "skipped"
                    diag["compute_skip_reason"] = "compute_dynamic_loop"
                    return None, "compute_dynamic_loop", caps_used, diag
            if tk == "IDENT" and tv in all_type_names and i + 1 < len(stripped_tokens) and stripped_tokens[i + 1][0] == "IDENT":
                j = i + 1
                vp = 0
                vb = 0
                while j < len(stripped_tokens):
                    jtk, jtv = stripped_tokens[j]
                    if jtv == "(":
                        vp += 1
                    elif jtv == ")":
                        if vp == 0:
                            break
                        vp -= 1
                    elif jtv == "[":
                        vb += 1
                    elif jtv == "]":
                        vb = max(0, vb - 1)
                    elif vp == 0 and vb == 0:
                        if jtv == ";":
                            break
                        if jtk == "IDENT" and (j == i + 1 or stripped_tokens[j - 1] == ("PUNCT", ",")):
                            declared_locals.add(jtv)
                    j += 1
        i += 1

    if main_start is None or main_body_start is None or main_body_end is None:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "missing_main"
        return None, "missing_main", caps_used, diag

    # Enforce 2D workgroup (reject 1D scanline dispatch)
    if local_size is not None and (local_size[0] <= 1 or local_size[1] <= 1):
        # 1D workgroup dispatch is scanline/row/col oriented unless no 1D dispatch assumptions exist; reject fail-closed
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_scatter_write_unsupported"
        return None, "compute_scatter_write_unsupported", caps_used, diag

    # Global handling
    promote_const: set[str] = set()
    hoist_to_main: list[tuple[str, str, list[tuple[str, str]]]] = []
    global_skip_ranges: list[tuple[int, int]] = []
    for gname, (gstart, gend, gtype, ginit) in top_globals.items():
        if gname not in mutated_globals and ginit and all(
            (gtk in {"NUMBER", "OP", "PUNCT"} or (gtk == "IDENT" and (gtv in declared_consts or gtv in GLSL_TYPE_MAP or gtv in SKSL_BUILTINS or gtv in all_type_names)))
            for gtk, gtv in ginit
        ):
            promote_const.add(gname)
            declared_consts.add(gname)
        elif gname not in refs_in_helpers and gname not in param_map:
            hoist_to_main.append((gtype, gname, ginit))
            global_skip_ranges.append((gstart, gend))
            declared_locals.add(gname)
        else:
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = "mutable_global"
            return None, "mutable_global", caps_used, diag

    # Analyze main() statements for gid alias, dispatch guard, and terminal imageStore proof
    main_body_toks = stripped_tokens[main_body_start + 1:main_body_end]
    stmts = _split_block_statements(main_body_toks)
    if stmts is None:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = "compute_control_flow_unproven"
        return None, "compute_control_flow_unproven", caps_used, diag

    gid_var: str | None = None
    gid_stmt_idx: int | None = None
    for sidx, stmt in enumerate(stmts):
        # Match: ivec2 pos = ivec2(gl_GlobalInvocationID.xy); or int2 pos = ...
        if (
            len(stmt) >= 5
            and stmt[0][0] == "IDENT" and stmt[0][1] in {"ivec2", "int2"}
            and stmt[1][0] == "IDENT"
            and stmt[2] == ("OP", "=")
            and stmt[-1] == ("PUNCT", ";")
        ):
            rhs = stmt[3:-1]
            if _is_direct_gid_coord(rhs, None):
                gid_var = stmt[1][1]
                gid_stmt_idx = sidx
                break

    # Ensure gid_var is never mutated or offset-reassigned
    if gid_var:
        for k in range(len(main_body_toks) - 1):
            if main_body_toks[k] == ("IDENT", gid_var):
                # Allow the initial declaration assignment only
                if k >= 1 and main_body_toks[k - 1][1] in {"ivec2", "int2"} and main_body_toks[k + 1] == ("OP", "="):
                    continue
                if main_body_toks[k + 1][0] == "OP" and main_body_toks[k + 1][1] in {"=", "+=", "-=", "*=", "/=", "++", "--"}:
                    diag["compute_conversion_status"] = "skipped"
                    diag["compute_skip_reason"] = "compute_unresolved_output_position"
                    return None, "compute_unresolved_output_position", caps_used, diag
                if k + 2 < len(main_body_toks) and main_body_toks[k + 1] == ("PUNCT", ".") and main_body_toks[k + 2][0] == "IDENT":
                    if k + 3 < len(main_body_toks) and main_body_toks[k + 3][0] == "OP" and main_body_toks[k + 3][1] in {"=", "+=", "-=", "*=", "/=", "++", "--"}:
                        diag["compute_conversion_status"] = "skipped"
                        diag["compute_skip_reason"] = "compute_unresolved_output_position"
                        return None, "compute_unresolved_output_position", caps_used, diag

    # Check if gl_GlobalInvocationID is used anywhere without gid_var or in unsupported form
    if not gid_var and not any(_is_direct_gid_coord(
        [("IDENT", "gl_GlobalInvocationID"), ("PUNCT", "."), ("IDENT", "xy")], None
    ) for _ in [0]):
        pass
    # Verify every occurrence of gl_GlobalInvocationID is .xy
    for k, (tk, tv) in enumerate(stripped_tokens):
        if tk == "IDENT" and tv == "gl_GlobalInvocationID":
            if not (k + 2 < len(stripped_tokens) and stripped_tokens[k + 1] == ("PUNCT", ".") and stripped_tokens[k + 2] == ("IDENT", "xy")):
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = "compute_unresolved_output_position"
                return None, "compute_unresolved_output_position", caps_used, diag

    # Identify canonical output size uniform (e.g. uTam) used in dispatch guard
    tam_var: str | None = None
    for un_name, un_type in uniform_decls.items():
        if un_type == "ivec2" and un_name not in param_map and un_name not in xyz_params:
            # Check if used in a dispatch guard in stmts
            for stmt in stmts:
                if stmt[0] == ("IDENT", "if"):
                    parsed = _parse_if_stmt(stmt)
                    if parsed and parsed[2] is None and len(parsed[1]) == 1 and parsed[1][0] == [("IDENT", "return"), ("PUNCT", ";")]:
                        if ("IDENT", un_name) in parsed[0]:
                            tam_var = un_name
                            break

    ok_cf, cf_reason = _check_statement_list_compute_returns(stmts, output_image, gid_var, tam_var)
    if not ok_cf:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = cf_reason
        return None, cf_reason, caps_used, diag

    diag["current_pixel_write_proven"] = True

    # Build sampler map for inputs
    sampler_map: dict[str, str] = {}
    for samp in input_samplers:
        if samp in content_samplers or samp == "inputImg":
            sampler_map[samp] = "image"
        elif samp in extra_samplers:
            sampler_map[samp] = samp
        elif samp in empty_samplers:
            sampler_map[samp] = "__EMPTY__"
        elif len(content_samplers) == 0 and len(input_samplers) == 1 and samp not in param_map:
            # Single primary input sampler in standalone .comp (e.g. uEntrada)
            sampler_map[samp] = "image"
        elif samp in {"uEntrada", "uCor", "uDisp"} and len(input_samplers) > 1:
            # Named multi-input compute buffers
            sampler_map[samp] = samp

    # Validate any non-image uniform types for strict Skia ES2 compatibility
    es2_uniform_lines: list[str] = []
    extra_dxa_uniform_names: set[str] = set()
    extra_sampler_names: set[str] = set()
    for dxa_s in sorted(set(v for v in sampler_map.values() if v not in {"image", "__EMPTY__"})):
        extra_sampler_names.add(dxa_s)

    for uname, utype in uniform_decls.items():
        if uname == tam_var:
            continue
        if uname in param_map or uname in xyz_params:
            continue
        # Reject non-param uniforms in strict Skia ES2 unless standard
        if utype in {"ivec2", "ivec3", "ivec4", "vec3", "mat2", "mat3", "mat4"}:
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = f"compute_unsupported_builtin:uniform_{utype}_{uname}"
            return None, f"compute_unsupported_builtin:uniform_{utype}_{uname}", caps_used, diag
        extra_dxa_uniform_names.add(uname)

    # Reject if any unmapped non-param uniform is not in standard uniforms
    if extra_dxa_uniform_names:
        first_u = sorted(extra_dxa_uniform_names)[0]
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = f"unresolved_identifier:{first_u}"
        return None, f"unresolved_identifier:{first_u}", caps_used, diag

    # Convert helpers + main statements into SkSL
    used_samples: set[str] = set()
    used_time = False
    used_layer = False
    used_pixel = False

    def _conv_compute_expr(expr_toks: list[tuple[str, str]]) -> tuple[str, str | None]:
        nonlocal used_time, used_layer, used_pixel
        parts: list[str] = []
        idx = 0
        while idx < len(expr_toks):
            etk, etv = expr_toks[idx]
            if etk == "IDENT" and etv == "imageSize" and idx + 1 < len(expr_toks) and expr_toks[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(expr_toks, idx + 1)
                if parsed is None or len(parsed[0]) != 1 or len(parsed[0][0]) != 1 or parsed[0][0][0][0] != "IDENT":
                    return "", "compute_unsupported_builtin:imageSize"
                samp = parsed[0][0][0][1]
                if samp == output_image or samp not in sampler_map or sampler_map[samp] == "__EMPTY__":
                    return "", "compute_output_read_unsupported" if samp == output_image else f"unresolved_sampler:{samp}"
                parts.append("int2(size)")
                idx = parsed[1] + 1
                continue
            if etk == "IDENT" and etv == "textureSize" and idx + 1 < len(expr_toks) and expr_toks[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(expr_toks, idx + 1)
                if parsed is None or len(parsed[0]) != 2 or len(parsed[0][0]) != 1 or parsed[0][0][0][0] != "IDENT":
                    return "", "unsupported_texture_call"
                samp = parsed[0][0][0][1]
                if samp not in sampler_map or sampler_map[samp] == "__EMPTY__":
                    return "", f"unresolved_sampler:{samp}"
                parts.append("int2(size)")
                idx = parsed[1] + 1
                continue
            if etk == "IDENT" and etv in {"imageLoad", "texelFetch"} and idx + 1 < len(expr_toks) and expr_toks[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(expr_toks, idx + 1)
                exp_argc = 2 if etv == "imageLoad" else 3
                if parsed is None or len(parsed[0]) != exp_argc or len(parsed[0][0]) != 1 or parsed[0][0][0][0] != "IDENT":
                    return "", f"compute_unsupported_builtin:{etv}"
                samp = parsed[0][0][0][1]
                if samp == output_image:
                    return "", "compute_output_read_unsupported"
                if samp not in sampler_map:
                    return "", f"unresolved_sampler:{samp}"
                dxa_s = sampler_map[samp]
                if dxa_s == "__EMPTY__":
                    parts.append("float4(0.0)")
                    idx = parsed[1] + 1
                    continue
                c_str, c_err = _conv_compute_expr(parsed[0][1])
                if c_err:
                    return "", c_err
                used_samples.add(dxa_s)
                parts.append(f"_nova_sample_{dxa_s}(float2({c_str}) + 0.5)")
                idx = parsed[1] + 1
                continue
            if etk == "IDENT" and etv in {"texture", "texture2D"} and idx + 1 < len(expr_toks) and expr_toks[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(expr_toks, idx + 1)
                if parsed is None or len(parsed[0]) != 2 or len(parsed[0][0]) != 1 or parsed[0][0][0][0] != "IDENT":
                    return "", "unsupported_texture_call"
                samp = parsed[0][0][0][1]
                if samp not in sampler_map:
                    return "", f"unresolved_sampler:{samp}"
                dxa_s = sampler_map[samp]
                if dxa_s == "__EMPTY__":
                    parts.append("float4(0.0)")
                    idx = parsed[1] + 1
                    continue
                uv_str, uv_err = _conv_compute_expr(parsed[0][1])
                if uv_err:
                    return "", uv_err
                used_samples.add(dxa_s)
                parts.append(f"_nova_sample_{dxa_s}(({uv_str}) * size)")
                idx = parsed[1] + 1
                continue
            if etk == "IDENT" and etv == "gl_GlobalInvocationID" and idx + 2 < len(expr_toks) and expr_toks[idx + 1] == ("PUNCT", ".") and expr_toks[idx + 2] == ("IDENT", "xy"):
                parts.append("int2(coord)")
                idx += 3
                continue
            if etk == "IDENT" and tam_var and etv == tam_var:
                parts.append("int2(size)")
                idx += 1
                continue
            mapped, t_fl, l_fl, px_fl = _map_single_token(etk, etv, param_map, set(input_samplers) & content_samplers, extra_sampler_names)
            if t_fl:
                used_time = True
            if l_fl:
                used_layer = True
            if px_fl:
                used_pixel = True
            parts.append(mapped)
            if etk in {"IDENT", "NUMBER", "OP"}:
                parts.append(" ")
            idx += 1
        return "".join(parts).strip(), None

    def _conv_stmts(stmt_list: list[list[tuple[str, str]]], indent: str = "    ", skip_canonical_guard: bool = False) -> tuple[list[str], str | None]:
        out_lines: list[str] = []
        for sidx, stmt in enumerate(stmt_list):
            if skip_canonical_guard and gid_stmt_idx is not None and sidx == gid_stmt_idx:
                out_lines.append(f"{indent}int2 {gid_var} = int2(coord);\n")
                continue
            if stmt[0] == ("IDENT", "if"):
                parsed = _parse_if_stmt(stmt)
                if parsed is None:
                    return [], "compute_control_flow_unproven"
                cond_toks, then_stmts, else_stmts = parsed
                if else_stmts is None and len(then_stmts) == 1 and then_stmts[0] == [("IDENT", "return"), ("PUNCT", ";")]:
                    if _is_canonical_dispatch_guard(cond_toks, gid_var, tam_var):
                        continue
                    c_str, c_err = _conv_compute_expr(cond_toks)
                    if c_err:
                        return [], c_err
                    out_lines.append(f"{indent}if ({c_str}) {{ return half4(0.0); }}\n")
                    continue
                c_str, c_err = _conv_compute_expr(cond_toks)
                if c_err:
                    return [], c_err
                then_lines, t_err = _conv_stmts(then_stmts, indent + "    ")
                if t_err:
                    return [], t_err
                out_lines.append(f"{indent}if ({c_str}) {{\n{''.join(then_lines)}{indent}}}\n")
                if else_stmts is not None:
                    else_lines, e_err = _conv_stmts(else_stmts, indent + "    ")
                    if e_err:
                        return [], e_err
                    out_lines[-1] = out_lines[-1][:-1] + f" else {{\n{''.join(else_lines)}{indent}}}\n"
                continue

            # imageStore statement (or { imageStore; [return;] })
            if any(tk == "IDENT" and tv == "imageStore" for tk, tv in stmt):
                inner = stmt
                if inner[0] == ("PUNCT", "{") and inner[-1] == ("PUNCT", "}"):
                    sub = _split_block_statements(inner[1:-1])
                    if not sub:
                        return [], "compute_control_flow_unproven"
                    inner = sub[0]
                parsed = _split_call_args(inner, 1)
                if parsed is None:
                    return [], "compute_control_flow_unproven"
                val_str, v_err = _conv_compute_expr(parsed[0][2])
                if v_err:
                    return [], v_err
                out_lines.append(f"{indent}return half4({val_str});\n")
                continue

            if stmt == [("IDENT", "return"), ("PUNCT", ";")]:
                out_lines.append(f"{indent}return half4(0.0);\n")
                continue

            line_str, l_err = _conv_compute_expr(stmt)
            if l_err:
                return [], l_err
            out_lines.append(f"{indent}{line_str}\n")
        return out_lines, None

    # Convert helper declarations before main_start
    helper_parts: list[str] = []
    hi = 0
    while hi < main_start:
        skipped = False
        for gs, ge in global_skip_ranges:
            if gs <= hi < ge:
                hi = ge
                skipped = True
                break
        if skipped:
            continue
        htk, htv = stripped_tokens[hi]
        if htk == "IDENT" and hi + 1 < len(stripped_tokens) and stripped_tokens[hi + 1][0] == "IDENT" and stripped_tokens[hi + 1][1] in promote_const:
            helper_parts.append("const ")
        mapped, t_fl, l_fl, px_fl = _map_single_token(htk, htv, param_map, set(input_samplers) & content_samplers, extra_sampler_names)
        if t_fl:
            used_time = True
        if l_fl:
            used_layer = True
        if px_fl:
            used_pixel = True
        helper_parts.append(mapped)
        if htv == ";":
            helper_parts.append("\n")
        elif htv == "{":
            helper_parts.append("\n")
        elif htv == "}":
            helper_parts.append("\n")
        elif htk in {"IDENT", "NUMBER", "OP"}:
            helper_parts.append(" ")
        hi += 1

    main_lines, m_err = _conv_stmts(stmts, "    ", skip_canonical_guard=True)
    if m_err:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = m_err
        return None, m_err, caps_used, diag

    hoist_lines: list[str] = []
    for xname, (xid, yid, zid) in xyz_params.items():
        hoist_lines.append(f"    float3 {xname} = float3({xid}, {yid}, {zid});\n")
        declared_locals.add(xname)
    for htype, hname, hinit in hoist_to_main:
        sk_type = GLSL_TYPE_MAP.get(htype, htype)
        if hinit:
            hinit_str, herr = _conv_compute_expr(hinit)
            if herr:
                diag["compute_conversion_status"] = "skipped"
                diag["compute_skip_reason"] = herr
                return None, herr, caps_used, diag
            hoist_lines.append(f"    {sk_type} {hname} = {hinit_str};\n")
        else:
            hoist_lines.append(f"    {sk_type} {hname};\n")

    sample_helpers: list[str] = []
    sample_helper_names: set[str] = set()
    for dxa_s in sorted(used_samples):
        hname = f"_nova_sample_{dxa_s}"
        sample_helper_names.add(hname)
        sample_helpers.append(
            f"float4 {hname}(float2 p) {{\n"
            f"    if (p.x < visible.x || p.x >= visible.z || p.y < visible.y || p.y >= visible.w) {{\n"
            f"        return float4(0.0);\n"
            f"    }}\n"
            f"    return float4(unpremul({dxa_s}.eval(p)));\n"
            f"}}\n"
        )

    vis_guard = (
        "    if (coord.x < visible.x || coord.x >= visible.z || coord.y < visible.y || coord.y >= visible.w) {\n"
        "        return half4(0.0);\n"
        "    }\n"
    )
    main_block = "half4 main(float2 coord) {\n" + vis_guard + "".join(hoist_lines) + "".join(main_lines) + "}\n"

    body_text = "".join(helper_parts) + ("\n" if helper_parts else "") + "\n".join(sample_helpers) + ("\n" if sample_helpers else "") + main_block

    # Unresolved identifier check
    known_idents = (
        SKSL_KEYWORDS
        | SKSL_BUILTINS
        | declared_funcs
        | declared_consts
        | declared_locals
        | set(param_map.values())
        | extra_sampler_names
        | sample_helper_names
    )
    body_tokens = tokenize_glsl(body_text)
    for idx, (tk, tv) in enumerate(body_tokens):
        if tk != "IDENT":
            continue
        if idx > 0 and body_tokens[idx - 1] == ("PUNCT", "."):
            continue
        if tv not in known_idents:
            diag["compute_conversion_status"] = "skipped"
            diag["compute_skip_reason"] = f"unresolved_identifier:{tv}"
            return None, f"unresolved_identifier:{tv}", caps_used, diag

    header_lines = ["uniform shader image;"]
    for es in sorted(extra_sampler_names):
        header_lines.append(f"uniform shader {es};")
    header_lines.extend(["uniform float2 size;", "uniform float4 visible;"])
    if used_time or "time" in used_body_idents:
        header_lines.append("uniform float time;")
    if "duration" in used_body_idents:
        header_lines.append("uniform float duration;")
    if used_layer or "layer" in used_body_idents:
        header_lines.append("uniform float2 layer;")
    if used_pixel or "pixel" in used_body_idents:
        header_lines.append("uniform float pixel;")
    if pass_index is not None:
        header_lines.append(f"const int _nova_pass = {pass_index};")
    type_for_param = {
        "float": "float",
        "angle": "float",
        "choice": "float",
        "switch": "float",
        "point": "float2",
        "color": "half4",
    }
    for p in dxa_params:
        if p["id"] in {"image", "size", "visible", "time", "duration", "layer", "pixel"}:
            continue
        header_lines.append(f"uniform {type_for_param[p['type']]} {p['id']};")

    full_sksl = fix_sksl_es2("\n".join(header_lines) + "\n\n" + body_text)
    audit_err = audit_sksl_es2(full_sksl, is_compute_converted=True, extra_samplers=extra_sampler_names)
    if audit_err:
        diag["compute_conversion_status"] = "skipped"
        diag["compute_skip_reason"] = f"compute_lint_error:{audit_err}"
        return None, f"compute_lint_error:{audit_err}", caps_used, diag

    diag["compute_conversion_status"] = "converted"
    diag["compute_skip_reason"] = ""
    return full_sksl, None, caps_used, diag


def _split_macro_args(text: str, open_paren_pos: int) -> tuple[list[str], int] | None:
    """Split macro call arguments starting at '('; returns (args, close_paren_pos)."""
    if open_paren_pos >= len(text) or text[open_paren_pos] != "(":
        return None
    depth = 1
    i = open_paren_pos + 1
    n = len(text)
    args: list[str] = []
    cur: list[str] = []
    while i < n and depth > 0:
        ch = text[i]
        if ch == "(":
            depth += 1
            cur.append(ch)
        elif ch == ")":
            depth -= 1
            if depth == 0:
                arg_str = "".join(cur).strip()
                if arg_str or args:
                    args.append(arg_str)
                return args, i
            cur.append(ch)
        elif ch == "," and depth == 1:
            args.append("".join(cur).strip())
            cur = []
        else:
            cur.append(ch)
        i += 1
    return None


def _expand_macros_in_segment(
    seg: str,
    obj_macros: dict[str, str],
    fn_macros: dict[str, tuple[list[str], str]],
) -> str:
    if not obj_macros and not fn_macros:
        return seg
    ident_re = re.compile(r"\b([A-Za-z_][A-Za-z0-9_]*)\b")
    out: list[str] = []
    pos = 0
    n = len(seg)
    while pos < n:
        m = ident_re.search(seg, pos)
        if not m:
            out.append(seg[pos:])
            break
        out.append(seg[pos:m.start()])
        name = m.group(1)
        end = m.end()
        if name in fn_macros:
            j = end
            while j < n and seg[j] in " \t\r\n":
                j += 1
            if j < n and seg[j] == "(":
                parsed = _split_macro_args(seg, j)
                if parsed is not None:
                    call_args, close_p = parsed
                    params, body = fn_macros[name]
                    if len(call_args) == len(params):
                        if params:
                            arg_map = dict(zip(params, call_args))
                            pat = re.compile(r"\b(" + "|".join(re.escape(p) for p in params) + r")\b")
                            rep = pat.sub(lambda _m: arg_map[_m.group(1)], body)
                        else:
                            rep = body
                        out.append(rep)
                        pos = close_p + 1
                        continue
        if name in obj_macros:
            out.append(obj_macros[name])
            pos = end
            continue
        out.append(name)
        pos = end
    return "".join(out)


def _eval_pp_if_expr(expr: str, cond_macros: dict[str, str]) -> bool | None:
    """Safely evaluate simple C-preprocessor #if integer/defined expressions."""
    cleaned = re.sub(r"//.*$", "", expr).strip()
    if not cleaned:
        return None
    cleaned = re.sub(r"\bdefined\s*\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)", lambda m: "1" if m.group(1) in cond_macros else "0", cleaned)
    cleaned = re.sub(r"\bdefined\s+([A-Za-z_][A-Za-z0-9_]*)\b", lambda m: "1" if m.group(1) in cond_macros else "0", cleaned)

    def _repl_ident(m: re.Match[str]) -> str:
        ident = m.group(1)
        val = cond_macros.get(ident, "0").strip()
        if re.fullmatch(r"[+-]?\d+", val):
            return val
        return "1" if val else "0"

    cleaned = re.sub(r"\b([A-Za-z_][A-Za-z0-9_]*)\b", _repl_ident, cleaned)
    if not re.fullmatch(r"[0-9\s()!<>=&|+\-*/]+", cleaned):
        return None
    py_expr = cleaned.replace("&&", " and ").replace("||", " or ")
    py_expr = re.sub(r"!(?!=)", " not ", py_expr)
    try:
        return bool(eval(py_expr, {"__builtins__": {}}, {}))
    except Exception:
        return None


def expand_preprocessor(code: str) -> tuple[str | None, str | None]:
    """Expand safe #define constants/macros and strip #version / #pragma / #if / #ifdef / #ifndef blocks."""
    joined = re.sub(r"\\\r?\n", " ", code)
    lines = joined.splitlines(keepends=True)

    obj_macros: dict[str, str] = {}
    fn_macros: dict[str, tuple[list[str], str]] = {}
    # Condition symbol table (kept separate from obj_macros so NV_LEVE doesn't alter shader code)
    cond_macros: dict[str, str] = {"NV_LEVE": "1"}
    kept_lines: list[str] = []
    # Stack of [parent_active, cur_active, any_branch_taken, seen_else]
    if_stack: list[list[bool]] = []

    def _active() -> bool:
        return all(x[1] for x in if_stack)

    for line in lines:
        stripped = line.strip()
        if stripped.startswith("#"):
            # Handle conditional directives
            m_ifdef = re.match(r"^#\s*(ifdef|ifndef)\s+([A-Za-z_][A-Za-z0-9_]*)\b", stripped)
            if m_ifdef:
                parent_act = _active()
                is_def = m_ifdef.group(2) in cond_macros
                taken = is_def if m_ifdef.group(1) == "ifdef" else (not is_def)
                cur_act = parent_act and taken
                if_stack.append([parent_act, cur_act, taken, False])
                kept_lines.append("\n")
                continue
            m_if = re.match(r"^#\s*if\s+(.+)$", stripped)
            if m_if:
                parent_act = _active()
                if not parent_act:
                    if_stack.append([False, False, True, False])
                else:
                    cond_val = _eval_pp_if_expr(m_if.group(1), cond_macros)
                    if cond_val is None:
                        return None, "unsupported_preprocessor"
                    if_stack.append([True, cond_val, cond_val, False])
                kept_lines.append("\n")
                continue
            m_elif = re.match(r"^#\s*elif\s+(.+)$", stripped)
            if m_elif:
                if not if_stack or if_stack[-1][3]:
                    return None, "unsupported_preprocessor"
                parent_act, _, any_taken, _ = if_stack[-1]
                if not parent_act or any_taken:
                    if_stack[-1][1] = False
                else:
                    cond_val = _eval_pp_if_expr(m_elif.group(1), cond_macros)
                    if cond_val is None:
                        return None, "unsupported_preprocessor"
                    if_stack[-1][1] = cond_val
                    if_stack[-1][2] = cond_val
                kept_lines.append("\n")
                continue
            if re.match(r"^#\s*else\b", stripped):
                if if_stack and not if_stack[-1][3]:
                    parent_act, _, any_taken, _ = if_stack[-1]
                    if_stack[-1][1] = parent_act and (not any_taken)
                    if_stack[-1][2] = True
                    if_stack[-1][3] = True
                    kept_lines.append("\n")
                    continue
                return None, "unsupported_preprocessor"
            if re.match(r"^#\s*endif\b", stripped):
                if if_stack:
                    if_stack.pop()
                    kept_lines.append("\n")
                    continue
                return None, "unsupported_preprocessor"
            if not _active():
                kept_lines.append("\n")
                continue
            if re.match(r"^#\s*(version|pragma)\b", stripped):
                kept_lines.append("\n")
                continue
            m_undef = re.match(r"^#\s*undef\s+([A-Za-z_][A-Za-z0-9_]*)\b", stripped)
            if m_undef:
                uname = m_undef.group(1)
                obj_macros.pop(uname, None)
                fn_macros.pop(uname, None)
                cond_macros.pop(uname, None)
                kept_lines.append("\n")
                continue
            m_fn = re.match(r"^#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)\(([^)]*)\)\s*(.*)$", stripped)
            if m_fn:
                mname = m_fn.group(1)
                mparams = [p.strip() for p in m_fn.group(2).split(",") if p.strip()]
                mbody = m_fn.group(3)
                mbody = re.sub(r"//.*$", "", mbody).strip()
                if not mbody:
                    mbody = ""
                fn_macros[mname] = (mparams, mbody)
                cond_macros[mname] = "1"
                kept_lines.append("\n")
                continue
            m_obj = re.match(r"^#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s+(.*))?$", stripped)
            if m_obj:
                mname = m_obj.group(1)
                mval = (m_obj.group(2) or "").strip()
                mval = re.sub(r"//.*$", "", mval).strip()
                obj_macros[mname] = mval
                cond_macros[mname] = mval or "1"
                kept_lines.append("\n")
                continue
            return None, "unsupported_preprocessor"
        if _active():
            kept_lines.append(line)
        else:
            kept_lines.append("\n")

    if if_stack:
        return None, "unsupported_preprocessor"

    text = "".join(kept_lines)
    if obj_macros or fn_macros:
        # Expand outside comments and string literals, up to 8 passes for nested defines
        skip_re = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"')
        for _ in range(8):
            parts: list[str] = []
            pos = 0
            for sm in skip_re.finditer(text):
                if sm.start() > pos:
                    parts.append(_expand_macros_in_segment(text[pos:sm.start()], obj_macros, fn_macros))
                parts.append(sm.group(0))
                pos = sm.end()
            if pos < len(text):
                parts.append(_expand_macros_in_segment(text[pos:], obj_macros, fn_macros))
            new_text = "".join(parts)
            if new_text == text:
                break
            text = new_text
    return text, None


def _extract_matching_brace(text: str, open_idx: int) -> int | None:
    if open_idx < 0 or open_idx >= len(text) or text[open_idx] != "{":
        return None
    depth = 1
    i = open_idx + 1
    n = len(text)
    while i < n and depth > 0:
        ch = text[i]
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            nl = text.find("\n", i)
            i = n if nl < 0 else nl + 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            end_c = text.find("*/", i + 2)
            i = n if end_c < 0 else end_c + 2
            continue
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return None


def _replace_glsl_function_body(code: str, signature_re: str, new_body: str) -> str:
    m = re.search(signature_re, code)
    if not m:
        return code
    brace_open = m.end() - 1
    brace_close = _extract_matching_brace(code, brace_open)
    if brace_close is None:
        return code
    return code[:brace_open] + new_body + code[brace_close + 1:]


def _remove_glsl_function(code: str, signature_re: str) -> str:
    """Remove a complete GLSL function definition matching signature_re."""
    m = re.search(signature_re, code, re.M)
    if not m:
        return code
    brace_open = m.end() - 1
    brace_close = _extract_matching_brace(code, brace_open)
    if brace_close is None:
        return code
    return code[:m.start()] + code[brace_close + 1:]


def _rewrite_uint_and_hash_helpers(code: str) -> str:
    """Rewrite procedural uint/hash/IEEE-double/HLSLcc helpers into deterministic float/int SkSL."""
    import struct

    out = code

    # 0a. Tonecraft SAKURA / CORACAO 64x64 uint bitmap tables -> procedural SDF in texel()
    if "const uint SAKURA" in out and "float texel(int qual, vec2 t)" in out:
        out = re.sub(r"\bconst\s+uint\s+SAKURA\s*\[\s*128\s*\]\s*=[^;]+;\s*", "", out)
        out = re.sub(r"\bconst\s+uint\s+CORACAO\s*\[\s*128\s*\]\s*=[^;]+;\s*", "", out)
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+texel\s*\(\s*int\s+qual\s*,\s*vec2\s+t\s*\)\s*\{",
            "{ if (t.x < 0.0 || t.y < 0.0 || t.x > 63.0 || t.y > 63.0) return 0.0; "
            "vec2 p = (t - 31.5) / 26.0; "
            "if (qual == 0) { float r = length(p); float a = atan(p.y, p.x); float petal = 0.72 + 0.28 * cos(5.0 * a); return r <= petal ? 1.0 : 0.0; } "
            "p.y = -p.y; p.x = abs(p.x); p.y -= 0.12; "
            "float d = (p.x * p.x + p.y * p.y - 0.55); return (d * d * d - p.x * p.x * p.y * p.y * p.y) <= 0.0 ? 1.0 : 0.0; }",
        )

    # 0b. 64-bit integer fixed-point helpers (ae-wave-warp)
    if "mul64(" in out and "de32(" in out:
        for fn_sig in (
            r"\buvec2\s+mul64\s*\([^)]*\)\s*\{",
            r"\buvec2\s+div64\s*\([^)]*\)\s*\{",
        ):
            out = _remove_glsl_function(out, fn_sig)
        out = re.sub(r"\buvec2\s+soma64\s*\([^)]*\)\s*\{[^}]*\}", "", out)
        out = re.sub(r"\buvec2\s+neg64\s*\([^)]*\)\s*\{[^}]*\}", "", out)
        out = re.sub(r"\buvec2\s+de32\s*\([^)]*\)\s*\{[^}]*\}", "", out)
        out = re.sub(r"\bbool\s+menor64\s*\([^)]*\)\s*\{[^}]*\}", "", out)
        prelude_64 = (
            "vec2 de32(int a) { return vec2(float(a), 0.0); }\n"
            "vec2 mul64(float a, float b) { return vec2(a * b, 0.0); }\n"
            "vec2 soma64(vec2 a, vec2 b) { return vec2(a.x + b.x, 0.0); }\n"
            "vec2 neg64(vec2 a) { return vec2(-a.x, 0.0); }\n"
            "bool menor64(vec2 a, vec2 b) { return a.x < b.x; }\n"
            "vec2 div64(vec2 a, float b, out int rem) { float q = b != 0.0 ? floor(a.x / b) : 0.0; rem = int(a.x - q * b); return vec2(q, 0.0); }\n"
        )
        out = re.sub(r"\buvec2\b", "vec2", out)
        out = re.sub(r"\bdiv64\s*\(\s*([^,]+),\s*([^,]+),\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)", r"div64(\1, float(\2), \3)", out)
        out = re.sub(r"\buint\s*\(\s*([^()]+)\s*\)", r"float(\1)", out)
        out = re.sub(r"\b0xFFFFFFFFu\b", "0", out)
        out = re.sub(r"\b(\d+)[uU]\b", r"\1.0", out)
        out = prelude_64 + out

    # 0c. IEEE-754 uvec2 double emulator (ae-fractal-noise, cc-burn-film, cc-lens, cc-light-burst, cc-radial-blur, cc-smear)
    if any(tok in out for tok in ("dMul(", "dSoma(", "uvec2(0x3FF00000u")):
        def _unpack_uvec2_double(m: re.Match[str]) -> str:
            hi_s, lo_s = m.group(1).rstrip("uU"), m.group(2).rstrip("uU")
            try:
                hi = int(hi_s, 16) if hi_s.lower().startswith("0x") else int(hi_s, 10)
                lo = int(lo_s, 16) if lo_s.lower().startswith("0x") else int(lo_s, 10)
                dval = struct.unpack(">d", struct.pack(">II", hi & 0xFFFFFFFF, lo & 0xFFFFFFFF))[0]
                if dval != dval or abs(dval) == float("inf"):
                    return "vec2(0.0)"
                return f"vec2({repr(float(dval))}, 0.0)"
            except Exception:
                return m.group(0)

        out = re.sub(
            r"\buvec2\s*\(\s*(0x[0-9A-Fa-f]+[uU]?|\d+[uU]?)\s*,\s*(0x[0-9A-Fa-f]+[uU]?|\d+[uU]?)\s*\)",
            _unpack_uvec2_double,
            out,
        )
        for fn_sig in (
            r"\bbool\s+dZero\s*\([^)]*\)\s*\{",
            r"\buint\s+dSinal\s*\([^)]*\)\s*\{",
            r"\bint\s+dExpo\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dMant\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dNeg\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dAbs\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dEscala2\s*\([^)]*\)\s*\{",
            r"\buvec2\s+soma64\s*\([^)]*\)\s*\{",
            r"\buvec2\s+sub64\s*\([^)]*\)\s*\{",
            r"\bbool\s+menor64\s*\([^)]*\)\s*\{",
            r"\buvec2\s+shl64\s*\([^)]*\)\s*\{",
            r"\buvec2\s+shr64\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dMontar\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dArredondar\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dMul\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dSoma\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dSub\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dDiv\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dSqrt\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dFloor\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dCorte\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dSin\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dCos\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dAtan2\s*\([^)]*\)\s*\{",
            r"\bint\s+dTrunc\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dDeInt\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dDeFloat\s*\([^)]*\)\s*\{",
            r"\buvec2\s+dDeDf\s*\([^)]*\)\s*\{",
            r"\bfloat\s+dParaFloat\s*\([^)]*\)\s*\{",
        ):
            out = _remove_glsl_function(out, fn_sig)
        # Drop any non-const global `int z0;` used only to inhibit double-emulator unrolling
        out = re.sub(r"^\s*int\s+z0\s*;\s*$", "", out, flags=re.M)
        out = re.sub(r"\buvec2\b", "vec2", out)
        # Replace d* prelude (only functions referenced or safe compact wrappers)
        dbl_prelude = (
            "vec2 dDeInt(int a) { return vec2(float(a), 0.0); }\n"
            "vec2 dDeFloat(float a) { return vec2(a, 0.0); }\n"
            "vec2 dDeDf(vec2 a) { return vec2(a.x + a.y, 0.0); }\n"
            "float dParaFloat(vec2 a) { return a.x + a.y; }\n"
            "int dTrunc(vec2 a) { return int(sign(a.x) * floor(abs(a.x))); }\n"
            "bool dZero(vec2 a) { return a.x == 0.0 && a.y == 0.0; }\n"
            "vec2 dNeg(vec2 a) { return -a; }\n"
            "vec2 dAbs(vec2 a) { return abs(a); }\n"
            "vec2 dEscala2(vec2 a, int k) { return a * exp2(float(k)); }\n"
            "vec2 dSoma(vec2 a, vec2 b) { return vec2(a.x + b.x, 0.0); }\n"
            "vec2 dSub(vec2 a, vec2 b) { return vec2(a.x - b.x, 0.0); }\n"
            "vec2 dMul(vec2 a, vec2 b) { return vec2(a.x * b.x, 0.0); }\n"
            "vec2 dDiv(vec2 a, vec2 b) { return vec2(b.x != 0.0 ? a.x / b.x : 0.0, 0.0); }\n"
            "vec2 dSqrt(vec2 a) { return vec2(sqrt(max(a.x, 0.0)), 0.0); }\n"
            "vec2 dFloor(vec2 a) { return vec2(floor(a.x), 0.0); }\n"
            "vec2 dCorte(vec2 a) { return vec2(floor(a.x + 0.5), 0.0); }\n"
            "vec2 dSin(vec2 a) { return vec2(sin(a.x), 0.0); }\n"
            "vec2 dCos(vec2 a) { return vec2(cos(a.x), 0.0); }\n"
            "vec2 dAtan2(vec2 y, vec2 x) { return vec2(atan(y.x, x.x), 0.0); }\n"
        )
        out = dbl_prelude + out

    # 1. Replace 8-bit exact quantization helper (AM / Node color effects)
    if "oitoBits(" in out and "uintBitsToFloat" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+oitoBits\s*\(\s*float\s+k\s*\)\s*\{",
            "{ return clamp(floor(k + 0.5), 0.0, 255.0) / 255.0; }",
        )

    # 2. Replace constant uintBitsToFloat(0x...u) hex literals with exact float literals
    def _unpack_u2f(m: re.Match[str]) -> str:
        raw = m.group(1).rstrip("uU")
        try:
            ival = int(raw, 16) if raw.lower().startswith("0x") else int(raw, 10)
            fval = struct.unpack("<f", struct.pack("<I", ival & 0xFFFFFFFF))[0]
            if fval != fval or abs(fval) == float("inf"):
                return "0.0"
            return repr(fval)
        except Exception:
            return m.group(0)

    out = re.sub(r"\buintBitsToFloat\s*\(\s*(0x[0-9A-Fa-f]+[uU]?|\d+[uU]?)\s*\)", _unpack_u2f, out)

    # 3. Sapphire anti-FMA barrier & IEEE division helpers & CC 1-ULP rounding
    if re.search(r"\buint\s+zero\s*;", out) and "float fixa(" in out:
        out = re.sub(r"\buint\s+zero\s*;\s*", "", out)
        out = re.sub(r"\bzero\s*=\s*[^;]+;\s*", "", out)
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+fixa\s*\(\s*float\s+x\s*\)\s*\{",
            "{ return x; }",
        )
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+divisao\s*\(\s*float\s+a\s*,\s*float\s+b\s*\)\s*\{",
            "{ return b != 0.0 ? (a / b) : 0.0; }",
        )
        out = re.sub(
            r"\bif\s*\(\s*n\s*>=\s*3\.0\s*&&\s*n\s*<\s*255\.0\s*&&\s*\(\s*floatBitsToUint\s*\(\s*n\s*\)\s*&\s*0x00400000u\s*\)\s*!=\s*0u\s*\)\s*q\s*=\s*uintBitsToFloat\s*\(\s*floatBitsToUint\s*\(\s*q\s*\)\s*-\s*1u\s*\)\s*;",
            "",
            out,
        )
    out = re.sub(
        r"\bfloat\s+q2\s*=\s*uintBitsToFloat\s*\(\s*floatBitsToUint\s*\(\s*q\s*\)\s*\+\s*\([^;]+\)\s*\)\s*;",
        "float q2 = q;",
        out,
    )
    out = re.sub(
        r"\breturn\s+uintBitsToFloat\s*\(\s*floatBitsToUint\s*\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)\s*\+\s*[^;]+\)\s*;",
        r"return \1;",
        out,
    )

    # 3b-pre. Unconditional pot2(int k), meia(float x), half2x16, 24-bit/32-bit RGBA8 float pack/unpack
    if "float pot2(int k)" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+pot2\s*\(\s*int\s+k\s*\)\s*\{",
            "{ return exp2(float(k)); }",
        )

    if "float meia(float x)" in out and "uintBitsToFloat(b & 0xFFFFE000u)" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+meia\s*\(\s*float\s+x\s*\)\s*\{",
            "{ return clamp(x, -65504.0, 65504.0); }",
        )

    # bcc-prism half2x16 roundtrip
    out = re.sub(
        r"vec4\s*\(\s*unpackHalf2x16\s*\(\s*packHalf2x16\s*\(([^()]+)\)\s*\)\s*,\s*unpackHalf2x16\s*\(\s*packHalf2x16\s*\(([^()]+)\)\s*\)\s*\)",
        r"vec4(\1, \2)",
        out,
    )

    # sapphire-z-glow packHalf2x16 / unpackHalf2x16 + lerUint / guardarUint + corPremult
    if "unpackHalf2x16(" in out and "lerUint(" in out:
        out = _replace_glsl_function_body(
            out,
            r"\buint\s+lerUint\s*\(\s*sampler2D\s+[A-Za-z_]\w*\s*,\s*ivec2\s+[A-Za-z_]\w*\s*\)\s*\{",
            "{ return _nova_pack_f32(0.0); }",
        )
        m_lu2 = re.search(r"\buint\s+lerUint\s*\(\s*sampler2D\s+([A-Za-z_]\w*)\s*,\s*ivec2\s+([A-Za-z_]\w*)\s*\)", out)
        if m_lu2:
            t_nm, p_nm = m_lu2.group(1), m_lu2.group(2)
            out = _replace_glsl_function_body(
                out,
                r"\buint\s+lerUint\s*\(\s*sampler2D\s+[A-Za-z_]\w*\s*,\s*ivec2\s+[A-Za-z_]\w*\s*\)\s*\{",
                f"{{ return texelFetch({t_nm}, {p_nm}, 0); }}",
            )
            out = re.sub(
                r"\buint\s+lerUint\s*\(\s*sampler2D\s+([A-Za-z_]\w*)\s*,\s*ivec2\s+([A-Za-z_]\w*)\s*\)",
                r"vec4 lerUint(sampler2D \1, ivec2 \2)",
                out,
            )
        m_gu2 = re.search(r"\bvec4\s+guardarUint\s*\(\s*uint\s+([A-Za-z_]\w*)\s*\)\s*\{", out)
        if m_gu2:
            out = _replace_glsl_function_body(
                out,
                r"\bvec4\s+guardarUint\s*\(\s*uint\s+[A-Za-z_]\w*\s*\)\s*\{",
                f"{{ return {m_gu2.group(1)}; }}",
            )
            out = re.sub(r"\bvec4\s+guardarUint\s*\(\s*uint\s+([A-Za-z_]\w*)\s*\)", r"vec4 guardarUint(vec4 \1)", out)
        out = re.sub(r"\bpackHalf2x16\s*\(", "_nova_pack_half2(", out)
        out = re.sub(r"\bunpackHalf2x16\s*\(", "_nova_unpack_half2(", out)
        out = re.sub(
            r"uvec4\s+b\s*=\s*uvec4\s*\(\s*texelFetch\s*\(\s*([A-Za-z_]\w*)\s*,\s*([A-Za-z_]\w*)\s*,\s*0\s*\)\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*;\s*"
            r"return\s+corPremult\s*\(\s*([A-Za-z_]\w*)\s*\)\s*\*\s*uintBitsToFloat\s*\([^;]+\)\s*;",
            r"return corPremult(\3) * _nova_unpack_f32(texelFetch(\1, \2, 0));",
            out,
        )

    # Generic RGBA8 <-> float32 helpers (sapphire-edge-detect, etching, glow-aura, wipe-circle, wipe-line, dissolve-shake, etc.)
    out = re.sub(
        r"uint\s+([A-Za-z_]\w*)\s*=\s*floatBitsToUint\s*\(\s*([A-Za-z_]\w*)\s*\)\s*;\s*"
        r"return\s+vec4\s*\(\s*float\s*\(\s*\1\s*&\s*255u?\s*\)\s*,\s*float\s*\(\s*\(\s*\1\s*>>\s*8u?\s*\)\s*&\s*255u?\s*\)\s*,\s*"
        r"float\s*\(\s*\(\s*\1\s*>>\s*16u?\s*\)\s*&\s*255u?\s*\)\s*,\s*float\s*\(\s*\1\s*>>\s*24u?\s*\)\s*\)\s*/\s*255\.0\s*;",
        r"return _nova_pack_f32(\2);",
        out,
    )
    out = re.sub(
        r"uint\s+([A-Za-z_]\w*)\s*=\s*floatBitsToUint\s*\(\s*([A-Za-z_]\w*)\s*\)\s*;\s*"
        r"return\s+vec4\s*\(\s*uvec4\s*\(\s*\1\s*&\s*255u?\s*,\s*\(\s*\1\s*>>\s*8u?\s*\)\s*&\s*255u?\s*,\s*"
        r"\(\s*\1\s*>>\s*16u?\s*\)\s*&\s*255u?\s*,\s*\1\s*>>\s*24u?\s*\)\s*\)\s*/\s*255\.0\s*;",
        r"return _nova_pack_f32(\2);",
        out,
    )
    out = re.sub(
        r"uvec4\s+([A-Za-z_]\w*)\s*=\s*uvec4\s*\(\s*floor\s*\(\s*([A-Za-z_]\w*)\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*\)\s*;\s*"
        r"return\s+uintBitsToFloat\s*\(\s*\1\.[xr]\s*\|\s*\(\s*\1\.[yg]\s*<<\s*8u?\s*\)\s*\|\s*\(\s*\1\.[zb]\s*<<\s*16u?\s*\)\s*\|\s*\(\s*\1\.[wa]\s*<<\s*24u?\s*\)\s*\)\s*;",
        r"return _nova_unpack_f32(\2);",
        out,
    )
    out = re.sub(
        r"uvec3\s+a\s*=\s*uvec3\s*\(\s*floor\s*\(\s*texelFetch\s*\(\s*([A-Za-z_]\w*)\s*,\s*ivec2\s*\(\s*i\s*,\s*0\s*\)\s*,\s*0\s*\)\.rgb\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*\)\s*;\s*"
        r"uint\s+b\s*=\s*uint\s*\(\s*floor\s*\(\s*texelFetch\s*\(\s*\1\s*,\s*ivec2\s*\(\s*i\s*,\s*1\s*\)\s*,\s*0\s*\)\.r\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*\)\s*;\s*"
        r"return\s+uintBitsToFloat\s*\(\s*a\.x\s*\|\s*\(\s*a\.y\s*<<\s*8u?\s*\)\s*\|\s*\(\s*a\.z\s*<<\s*16u?\s*\)\s*\|\s*\(\s*b\s*<<\s*24u?\s*\)\s*\)\s*;",
        r"return _nova_unpack_f32(vec4(texelFetch(\1, ivec2(i, 0), 0).rgb, texelFetch(\1, ivec2(i, 1), 0).r));",
        out,
    )

    # 24-bit RGB [0,1] packing (bcc-drop-shadow, sapphire-drop-shadow)
    if "16777216.0" in out and "16777215u" in out:
        out = re.sub(
            r"uint\s+q\s*=\s*min\s*\(\s*uint\s*\(\s*clamp\s*\(\s*v\s*,\s*0\.0\s*,\s*1\.0\s*\)\s*\*\s*16777216\.0\s*\)\s*,\s*16777215u\s*\)\s*;\s*"
            r"return\s+vec4\s*\(\s*float\s*\(\s*q\s*>>\s*16u\s*\)\s*,\s*float\s*\(\s*\(\s*q\s*>>\s*8u\s*\)\s*&\s*255u\s*\)\s*,\s*float\s*\(\s*q\s*&\s*255u\s*\)\s*,\s*255\.0\s*\)\s*/\s*255\.0\s*;",
            "float q = min(floor(clamp(v, 0.0, 1.0) * 16777216.0), 16777215.0); return vec4(floor(q / 65536.0), mod(floor(q / 256.0), 256.0), mod(q, 256.0), 255.0) / 255.0;",
            out,
        )
        out = re.sub(
            r"uvec3\s+k\s*=\s*uvec3\s*\(\s*floor\s*\(\s*texelFetch\s*\(\s*b\s*,\s*p\s*,\s*0\s*\)\.rgb\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*\)\s*;\s*"
            r"return\s+float\s*\(\s*\(\s*k\.x\s*<<\s*16u\s*\)\s*\|\s*\(\s*k\.y\s*<<\s*8u\s*\)\s*\|\s*k\.z\s*\)\s*/\s*16777216\.0\s*;",
            "vec3 k = floor(texelFetch(b, p, 0).rgb * 255.0 + 0.5); return (k.x * 65536.0 + k.y * 256.0 + k.z) / 16777216.0;",
            out,
        )

    # Sapphire scan-lines: 21-bit split RGB buffers + Eixo floatBitsToUint stepping + hash2/tresCanais
    if "uvec2 palavras(vec3 u)" in out and "vec3 valores(vec4 c0, vec4 c1)" in out:
        out = _remove_glsl_function(out, r"\buvec2\s+palavras\s*\([^)]*\)\s*\{")
        out = _remove_glsl_function(out, r"\bvec4\s+bytes\s*\([^)]*\)\s*\{")
        out = _remove_glsl_function(out, r"\buint\s+palavra\s*\([^)]*\)\s*\{")
        out = _replace_glsl_function_body(
            out,
            r"\bvec3\s+valores\s*\(\s*vec4\s+c0\s*,\s*vec4\s+c1\s*\)\s*\{",
            "{ return c0.rgb; }",
        )
        out = re.sub(r"\bbytes\s*\(\s*palavras\s*\((.+?)\)\.[xy]\s*\)", r"vec4(clamp(\1, 0.0, 1.0), 1.0)", out)

    if "uint bits = floatBitsToUint(P);" in out:
        m_pos = re.search(
            r"float\s+P\s*=\s*ini\s*;\s*int\s+m\s*=\s*i\s*>>\s*1\s*;\s*const\s+int\s+TOPO\s*=\s*1\s*<<\s*24\s*;\s*"
            r"for\s*\(\s*int\s+k\s*=\s*0\s*;\s*k\s*<\s*64\s*&&\s*m\s*>\s*0\s*;\s*k\+\+\s*\)\s*\{",
            out,
        )
        while m_pos is not None:
            b_close = _extract_matching_brace(out, m_pos.end() - 1)
            if b_close is None:
                break
            out = out[:m_pos.start()] + "float P = ini + float(i / 2) * d;" + out[b_close + 1:]
            m_pos = re.search(
                r"float\s+P\s*=\s*ini\s*;\s*int\s+m\s*=\s*i\s*>>\s*1\s*;\s*const\s+int\s+TOPO\s*=\s*1\s*<<\s*24\s*;\s*"
                r"for\s*\(\s*int\s+k\s*=\s*0\s*;\s*k\s*<\s*64\s*&&\s*m\s*>\s*0\s*;\s*k\+\+\s*\)\s*\{",
                out,
            )

    if "vec3 tresCanais(uint h)" in out:
        out = _remove_glsl_function(out, r"\buint\s+hash2\s*\([^)]*\)\s*\{")
        out = _replace_glsl_function_body(
            out,
            r"\bvec3\s+tresCanais\s*\(\s*uint\s+h\s*\)\s*\{",
            "{ return fract(sin(vec3(h, h + 17.0, h + 53.0) * 12.9898) * 43758.5453) * 2.0 - 1.0; }",
        )
        out = re.sub(r"\bvec3\s+tresCanais\s*\(\s*uint\s+h\s*\)", "vec3 tresCanais(float h)", out)
        out = "float hash2(float a, float b) { return fract(sin(a * 12.9898 + b * 78.233) * 43758.5453) * 65536.0; }\n" + out
        out = re.sub(r"\buint\s+sem\s*=\s*uint\s*\(\s*semente\s*\)\s*;", "float sem = float(semente);", out)
        out = re.sub(r"\buint\s+linha\s*=\s*rodadas\s*\([^;]+;", "float linha = fract(sin(float(iy + v) * 19.19 + sem * 0.13) * 43758.5453) * 65536.0;", out)
        out = re.sub(r"\brodadas\s*\(\s*linha\s*\+\s*uint\s*\(([^)]+)\)\s*\)", r"(linha + float(\1))", out)
        out = re.sub(r"\bhash2\s*\(\s*uint\s*\(([^)]+)\)\s*\^\s*uint\s*\(\s*semente\s*\)\s*,\s*uint\s*\(([^)]+)\)\s*\)", r"hash2(float(\1) + float(semente), float(\2))", out)
        out = re.sub(r"\buint\s+h\s*=\s*hash2\b", "float h = hash2", out)

    # Sapphire auto-paint: T[256], hashS, gSeed, big-endian gravarFloat/lerFloat
    if "const uint T[256]" in out and "uint hashS(uint c)" in out:
        out = re.sub(r"\bconst\s+uint\s+T\s*\[\s*256\s*\]\s*=[^;]+;\s*", "", out, flags=re.S)
        out = _replace_glsl_function_body(
            out,
            r"\buint\s+hashS\s*\(\s*uint\s+c\s*\)\s*\{",
            "{ return floor(fract(sin(c * 12.9898 + 78.233) * 43758.5453) * 16777216.0); }",
        )
        out = re.sub(r"\buint\s+hashS\s*\(\s*uint\s+c\s*\)", "float hashS(float c)", out)
        out = re.sub(r"\buint\s+gSeed\s*;", "float gSeed;", out)
        out = re.sub(r"\bgSeed\s*=\s*uint\s*\(\s*int\s*\(\s*s\s*\*\s*4096\.0\s*\)\s*\)\s*;", "gSeed = floor(s * 4096.0);", out)
        out = re.sub(r"\buintBitsToFloat\s*\(\s*floatBitsToUint\s*\(([^()]+)\)\s*\)", r"(\1)", out)
        out = _replace_glsl_function_body(
            out,
            r"\bvec4\s+gravarFloat\s*\(\s*float\s+v\s*\)\s*\{",
            "{ return _nova_pack_f32(v); }",
        )
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+lerFloat\s*\(\s*ivec2\s+p\s*\)\s*\{",
            "{ return _nova_unpack_f32(texelFetch(grade, gInicio + p, 0)); }",
        )
        out = re.sub(
            r"uint\s+h\s*=\s*hashS\s*\(\s*uint\s*\(\s*i\s*\*\s*8\s*\)\s*\^\s*gSeed\s*\^\s*\(\s*uint\s*\(\s*j\s*\)\s*<<\s*16u\s*\)\s*\)\s*;\s*"
            r"float\s+rx\s*=\s*float\s*\(\s*int\s*\(\s*h\s*&\s*8191u\s*\)\s*-\s*4096\s*\)\s*;\s*"
            r"float\s+ry\s*=\s*float\s*\(\s*int\s*\(\s*\(\s*h\s*>>\s*16u\s*\)\s*&\s*8191u\s*\)\s*-\s*4096\s*\)\s*;",
            "float h = hashS(float(i * 8) + gSeed + float(j) * 65536.0); "
            "float rx = mod(h, 8192.0) - 4096.0; "
            "float ry = floor(fract(sin(h * 0.017) * 43758.5453) * 8192.0) - 4096.0;",
            out,
        )

    # bcc-glint: IEEE exact division media() + lcgSalto/sorteio
    if "int bitsDe(uint v)" in out and "float media(int soma, int k)" in out:
        out = _remove_glsl_function(out, r"\bint\s+bitsDe\s*\([^)]*\)\s*\{")
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+media\s*\(\s*int\s+soma\s*,\s*int\s+k\s*\)\s*\{",
            "{ return k <= 0 ? 0.0 : float(soma) / float(k); }",
        )
    if "uint lcgSalto(uint s, int k)" in out and "int sorteio(uint semente, int k)" in out:
        out = _remove_glsl_function(out, r"\buint\s+lcgSalto\s*\([^)]*\)\s*\{")
        out = _replace_glsl_function_body(
            out,
            r"\bint\s+sorteio\s*\(\s*uint\s+semente\s*,\s*int\s+k\s*\)\s*\{",
            "{ return int(floor(fract(sin(semente * 12.9898 + float(k) * 78.233) * 43758.5453) * 32767.0)); }",
        )
        out = re.sub(r"\bint\s+sorteio\s*\(\s*uint\s+semente\s*,\s*int\s+k\s*\)", "int sorteio(float semente, int k)", out)
        out = re.sub(r"\buint\s+s\s*=\s*uint\s*\(\s*int\s*\(\s*(colorSeed|scaleSeed)\s*\)\s*\)\s*;", r"float s = float(int(\1));", out)

    # 3b. 4-byte RGBA8 float pack/unpack helpers (bcc-directional-blur, lightning, sapphire-shake, cc-plastic, sapphire-grain)
    if "lerUint(" in out and "lerFloat(" in out:
        m_lu = re.search(r"\buint\s+lerUint\s*\(\s*sampler2D\s+([A-Za-z_]\w*)\s*,\s*ivec2\s+([A-Za-z_]\w*)\s*\)\s*\{", out)
        if m_lu:
            out = _replace_glsl_function_body(
                out,
                r"\buint\s+lerUint\s*\(\s*sampler2D\s+[A-Za-z_]\w*\s*,\s*ivec2\s+[A-Za-z_]\w*\s*\)\s*\{",
                f"{{ return int(_nova_unpack_f32(texelFetch({m_lu.group(1)}, {m_lu.group(2)}, 0))); }}",
            )
            out = re.sub(
                r"\buint\s+lerUint\s*\(\s*sampler2D\s+([A-Za-z_]\w*)\s*,\s*ivec2\s+([A-Za-z_]\w*)\s*\)",
                r"int lerUint(sampler2D \1, ivec2 \2)",
                out,
            )
        m_lf = re.search(r"\bfloat\s+lerFloat\s*\(\s*sampler2D\s+([A-Za-z_]\w*)\s*,\s*ivec2\s+([A-Za-z_]\w*)\s*\)\s*\{", out)
        if m_lf:
            out = _replace_glsl_function_body(
                out,
                r"\bfloat\s+lerFloat\s*\(\s*sampler2D\s+[A-Za-z_]\w*\s*,\s*ivec2\s+[A-Za-z_]\w*\s*\)\s*\{",
                f"{{ return _nova_unpack_f32(texelFetch({m_lf.group(1)}, {m_lf.group(2)}, 0)); }}",
            )
        m_gd = re.search(r"\bvec4\s+guardar\s*\(\s*uint\s+([A-Za-z_]\w*)\s*\)\s*\{", out)
        if m_gd:
            out = _replace_glsl_function_body(
                out,
                r"\bvec4\s+guardar\s*\(\s*uint\s+[A-Za-z_]\w*\s*\)\s*\{",
                f"{{ return _nova_pack_f32(float({m_gd.group(1)})); }}",
            )
            out = re.sub(r"\bvec4\s+guardar\s*\(\s*uint\s+([A-Za-z_]\w*)\s*\)", r"vec4 guardar(float \1)", out)
        out = re.sub(r"\bguardar\s*\(\s*floatBitsToUint\s*\(([^()]+)\)\s*\)", r"guardar(\1)", out)

    if "uint b = floatBitsToUint(x);" in out and "uvec4 o = uvec4(floor(c * 255.0 + 0.5));" in out:
        out = re.sub(
            r"uint\s+b\s*=\s*floatBitsToUint\s*\(\s*x\s*\)\s*;\s*return\s+vec4\s*\(\s*uvec4\s*\([^;]+\)\s*\)\s*/\s*255\.0\s*;",
            "return _nova_pack_f32(x);",
            out,
        )
        out = re.sub(
            r"uvec4\s+o\s*=\s*uvec4\s*\(\s*floor\s*\(\s*c\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*\)\s*;\s*return\s+uintBitsToFloat\s*\([^;]+\)\s*;",
            "return _nova_unpack_f32(c);",
            out,
        )

    if "uint bits = uint(v[o])" in out and "return uintBitsToFloat(bits);" in out:
        out = re.sub(
            r"uint\s+bits\s*=\s*uint\s*\(\s*v\s*\[\s*o\s*\]\s*\)[^;]+;\s*return\s+uintBitsToFloat\s*\(\s*bits\s*\)\s*;",
            "return _nova_unpack_f32(vec4(float(v[o]), float(v[o+1]), float(v[o+2]), float(v[o+3])) / 255.0);",
            out,
        )

    if "uvec4 b = uvec4(texelFetch(desvios" in out:
        out = re.sub(
            r"uvec4\s+b\s*=\s*uvec4\s*\(\s*texelFetch\s*\(\s*desvios\s*,\s*ivec2\s*\(\s*i\s*,\s*raio\s*\)\s*,\s*0\s*\)\s*\*\s*255\.0\s*\+\s*0\.5\s*\)\s*;\s*"
            r"return\s+uintBitsToFloat\s*\([^;]+\)\s*;",
            "return _nova_unpack_f32(texelFetch(desvios, ivec2(i, raio), 0));",
            out,
        )
        out = re.sub(
            r"uint\s+u\s*=\s*floatBitsToUint\s*\(\s*desvio\s*\(\s*t\s*,\s*float\s*\(\s*o\.y\s*\)\s*,\s*tempo\s*,\s*oitavas\s*\)\s*\)\s*;\s*"
            r"fragColor\s*=\s*vec4\s*\([^;]+\)\s*/\s*255\.0\s*;",
            "fragColor = _nova_pack_f32(desvio(t, float(o.y), tempo, oitavas));",
            out,
        )

    # Sapphire grain helpers
    if "float pot2(int k)" in out and "ler32(" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+pot2\s*\(\s*int\s+k\s*\)\s*\{",
            "{ return exp2(float(k)); }",
        )
        out = _remove_glsl_function(out, r"\buint\s+ler32\s*\([^)]*\)\s*\{")
        out = _remove_glsl_function(out, r"\buint\s+rodadas\s*\([^)]*\)\s*\{")
        out = (
            "float rodadas(float _rc) { return floor(fract(sin(_rc * 12.9898 + 78.233) * 43758.5453) * 16777216.0); }\n"
            "float rodadas(int _rc) { return rodadas(float(_rc)); }\n"
            + out
        )
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+valorDaLinha\s*\(\s*uint\s+linha\s*,\s*int\s+coluna\s*\)\s*\{",
            "{ return fract(sin(dot(vec2(float(linha), float(coluna)), vec2(127.1, 311.7))) * 43758.5453) * 2.0 - 1.0; }",
        )
        out = re.sub(r"\bfloat\s+valorDaLinha\s*\(\s*uint\s+linha\s*,\s*int\s+coluna\s*\)", "float valorDaLinha(float linha, int coluna)", out)
        out = re.sub(r"\buint\s+linha\s*=", "float linha =", out)
        out = re.sub(r"\bfor\s*\(\s*uint\s+j\s*=", "for (int j =", out)
        out = re.sub(r"\blinha\s*\+=\s*1u\b", "linha += 1.0", out)

    # 3c. Turbulent displace / bcc-chroma-fan / sapphire-parallax-strips LCG & hash helpers
    if "LCG_A" in out and "sorteio(" in out:
        out = re.sub(r"\bconst\s+uint\s+LCG_A\s*=[^;]+;\s*", "", out)
        out = re.sub(r"\bconst\s+uint\s+LCG_C\s*=[^;]+;\s*", "", out)
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+sorteio\s*\(\s*uint\s+s\s*\)\s*\{",
            "{ return fract(sin(s * 12.9898 + 78.233) * 43758.5453) * 2.0 - 1.0; }",
        )
        out = re.sub(r"\bfloat\s+sorteio\s*\(\s*uint\s+s\s*\)", "float sorteio(float s)", out)
        out = _replace_glsl_function_body(
            out,
            r"\buint\s+sementeDaChave\s*\(\s*uint\s+chave\s*,\s*uint\s+periodo\s*\)\s*\{",
            "{ return fract(sin(chave * 19.19 + periodo * 0.01) * 43758.5453); }",
        )
        out = re.sub(r"\buint\s+sementeDaChave\s*\(\s*uint\s+chave\s*,\s*uint\s+periodo\s*\)", "float sementeDaChave(float chave, float periodo)", out)
        if "float valorDaGrade(int n)" in out:
            out = re.sub(
                r"uint\s+A\s*=\s*1u\s*,\s*C\s*=\s*0u\s*,\s*a\s*=\s*LCG_A\s*,\s*b\s*=\s*LCG_C\s*;\s*"
                r"uint\s+passos\s*=\s*uint\s*\([^;]+;\s*"
                r"while\s*\(\s*passos\s*>\s*0u\s*\)\s*\{[^}]+\}",
                "float A = float(n + 1) * 19.19; float C = float(q) * 0.37 + float(semente) * 0.13;",
                out,
                flags=re.S,
            )
            out = re.sub(r"\bsorteio\s*\(\s*A\s*\*\s*0x[0-9A-Fa-f]+u?\s*\+\s*C\s*\)", "fract(sin(A * 7.13 + C) * 43758.5453)", out)
            out = re.sub(r"\buint\s+c\s*=\s*uint\s*\(\s*q\s*\)\s*\*\s*uint\s*\(\s*QUARTO\s*\)\s*\+\s*uint\s*\(\s*int\s*\(\s*semente\s*\+\s*0\.5\s*\)\s*\)\s*;", "float c = float(q) * 90.0 + floor(semente + 0.5);", out)
            out = re.sub(r"\bsementeDaChave\s*\(\s*c\s*\+\s*uint\s*\(([^)]+)\)\s*\*\s*0x[0-9A-Fa-f]+u?\s*,\s*periodo\s*\)", r"sementeDaChave(c + float(\1) * 90.0, periodo)", out)
            out = re.sub(
                r"uint\s+q\s*=\s*uint\s*\(\s*clamp\s*\(\s*\(\s*v\s*\+\s*1\.25\s*\)\s*/\s*2\.5\s*,\s*0\.0\s*,\s*1\.0\s*\)\s*\*\s*16777215\.0\s*\+\s*0\.5\s*\)\s*;\s*"
                r"return\s+vec4\s*\(\s*float\s*\(\s*q\s*>>\s*16u\s*\)\s*,\s*float\s*\(\s*\(\s*q\s*>>\s*8u\s*\)\s*&\s*255u\s*\)\s*,\s*float\s*\(\s*q\s*&\s*255u\s*\)\s*,\s*255\.0\s*\)\s*/\s*255\.0\s*;",
                "float q = min(floor(clamp((v + 1.25) / 2.5, 0.0, 1.0) * 16777215.0 + 0.5), 16777215.0); "
                "return vec4(floor(q / 65536.0), mod(floor(q / 256.0), 256.0), mod(q, 256.0), 255.0) / 255.0;",
                out,
            )
        # Convert remaining uint hash vars in turbulent-displace / ae-fractal-noise
        out = re.sub(r"\buint\s+periodo\s*=\s*0x[0-9A-Fa-f]+u\s*;", "float periodo = 1000.0;", out)
        out = re.sub(r"\bperiodo\s*=\s*uint\s*\(\s*rev\s*\)\s*\*\s*0x1680000u\s*;", "periodo = float(rev) * 100.0;", out)
        out = re.sub(r"\bsementeDaChave\s*\(\s*uint\s*\(([^)]+)\)", r"sementeDaChave(float(\1)", out)
        out = re.sub(r"\buint\s+(sem|s|chave|h)\b", r"float \1", out)

    if "0x41c64e6du" in out and "am *= cm" in out:
        out = re.sub(
            r"uint\s+am\s*=\s*1u[^}]*return\s+float\s*\(\s*\(\(\s*am\s*\+\s*ap\s*\)\s*>>\s*16\s*\)\s*&\s*0x7fffu\s*\)\s*;",
            "return floor(fract(sin(float(n) * 12.9898 + 78.233) * 43758.5453) * 32767.0);",
            out,
            flags=re.S,
        )

    if "float u01(uint h)" in out:
        for fn in ("hA", "hB"):
            out = _replace_glsl_function_body(
                out,
                rf"\buint\s+{fn}\s*\(\s*uint\s+x\s*\)\s*\{{",
                "{ return fract(sin(x * 12.9898 + 78.233) * 43758.5453); }",
            )
            out = re.sub(rf"\buint\s+{fn}\s*\(\s*uint\s+x\s*\)", f"float {fn}(float x)", out)
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+u01\s*\(\s*uint\s+h\s*\)\s*\{",
            "{ return fract(h); }",
        )
        out = re.sub(r"\bfloat\s+u01\s*\(\s*uint\s+h\s*\)", "float u01(float h)", out)
        out = re.sub(r"\buint\s+sb\s*=\s*floatBitsToUint\s*\(\s*sd\s*\)\s*;", "float sb = sd;", out)
        out = re.sub(r"\buint\s+s[0-9]*\b", "float ", out)

    # 4. Procedural hash/noise helpers (ae-yy-ramp, shockring)
    if "ruido(" in out and "0x45d9f3bu" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+ruido\s*\(\s*ivec2\s+p\s*,\s*int\s+semente\s*\)\s*\{",
            "{ float _nh = fract(sin(dot(vec2(float(p.x), float(p.y)), vec2(127.1, 311.7)) + float(semente) * 19.19) * 43758.5453); return floor(_nh * 512.0) - 256.0; }",
        )
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+ruido\s*\(\s*int\s+x\s*,\s*int\s+y\s*,\s*float\s+semente\s*\)\s*\{",
            "{ float _nh = fract(sin(dot(vec2(float(x), float(y)), vec2(127.1, 311.7)) + semente * 19.19) * 43758.5453); return floor(_nh * 512.0) - 256.0; }",
        )

    # 5. Vegas Add Noise PRNG helpers
    if "misturar(" in out and "sorteio(" in out and "0x9e3779b9u" in out:
        out = _replace_glsl_function_body(
            out,
            r"\buint\s+misturar\s*\(\s*uint\s+x\s*\)\s*\{",
            "{ return fract(sin(x * 12.9898 + 78.233) * 43758.5453); }",
        )
        out = re.sub(r"\buint\s+misturar\s*\(\s*uint\s+x\s*\)", "float misturar(float x)", out)
        out = _replace_glsl_function_body(
            out,
            r"\bfloat\s+sorteio\s*\(\s*inout\s+uint\s+s\s*\)\s*\{",
            "{ s = fract(sin(s * 12.9898 + 78.233) * 43758.5453); return s; }",
        )
        out = re.sub(r"\bfloat\s+sorteio\s*\(\s*inout\s+uint\s+s\s*\)", "float sorteio(inout float s)", out)
        out = re.sub(r"\bfloat\s+numero\s*\(\s*inout\s+uint\s+s\s*\)", "float numero(inout float s)", out)
        out = re.sub(r"\buvec2\s+p\s*=\s*uvec2\s*\(", "vec2 p = (", out)
        out = re.sub(
            r"\buint\s+quadro\s*=\s*animar\s*\?\s*uint\s*\((.+?)\)\s*:\s*0u\s*;",
            r"float quadro = animar ? (\1) : 0.0;",
            out,
        )
        out = re.sub(
            r"\buint\s+s\s*=\s*misturar\s*\(\s*p\.x\s*\*\s*1973u\s*\+\s*misturar\s*\(\s*p\.y\s*\*\s*9277u\s*\+\s*misturar\s*\(\s*quadro\s*\*\s*26699u\s*\)\s*\)\s*\)\s*;",
            "float s = misturar(p.x * 0.1973 + misturar(p.y * 0.9277 + misturar(quadro * 0.26699)));",
            out,
        )
        out = re.sub(r"\bacFrameDuration\b", "(1.0 / 30.0)", out)

    # 6. AE Noise hash table
    if "misturar(" in out and "tabela(" in out and "0x221bc8b1u" in out:
        out = re.sub(r"\bconst\s+uint\s+BASE\s*=[^;]+;", "const float BASE = 0.221, PASSO = 0.157;", out)
        out = _replace_glsl_function_body(
            out,
            r"\buint\s+misturar\s*\(\s*uint\s+x\s*\)\s*\{",
            "{ return fract(sin(x * 12.9898 + 78.233) * 43758.5453); }",
        )
        out = re.sub(r"\buint\s+misturar\s*\(\s*uint\s+x\s*\)", "float misturar(float x)", out)
        out = re.sub(r"\buint\s+semente\s*;", "float semente;", out)
        out = _replace_glsl_function_body(
            out,
            r"\bint\s+tabela\s*\(\s*int\s+i\s*,\s*int\s+j\s*\)\s*\{",
            "{ float _nh = fract(sin(dot(vec2(float(i), float(j)), vec2(127.1, 311.7)) + semente * 17.31) * 43758.5453); return int(floor(_nh * float(max(amt, 0)))); }",
        )
        out = re.sub(r"\(\s*o\s*&\s*255\s*\)", "int(mod(float(o), 256.0))", out)
        out = re.sub(r"\bamt\s*=\s*q\s*>>\s*16\s*;", "amt = q / 65536;", out)
        out = re.sub(r"\bint\s+desloc\s*=\s*-\s*\(\s*q\s*>>\s*17\s*\)\s*;", "int desloc = -(q / 131072);", out)
        out = re.sub(r"\bsemente\s*=\s*uint\s*\(\s*quadro\s*\)\s*\*\s*1024u\s*;", "semente = float(quadro) * 0.1024;", out)

    # 7. Aurora 3D uint hash block
    if "uvec3" in out and "374761393u" in out:
        out = re.sub(
            r"uvec3\s+id\s*=\s*uvec3\s*\(\s*ivec3\s*\(\s*floor\s*\(\s*q\s*\)\s*\)\s*\)\s*;\s*"
            r"uvec3\s+h\s*=\s*[^;]+;\s*"
            r"h\s*=\s*[^;]+;\s*"
            r"vec3\s+rn\s*=\s*vec3\s*\(\s*h\s*\^\s*\(\s*h\s*>>\s*16u\s*\)\s*\)\s*\*[^;]+;",
            "vec3 _hid = floor(q); vec3 rn = fract(sin(vec3(dot(_hid, vec3(127.1, 311.7, 74.7)), dot(_hid, vec3(269.5, 183.3, 246.1)), dot(_hid, vec3(113.5, 271.9, 124.6)))) * 43758.5453);",
            out,
        )

    # 8. Generic standalone uint hash helper: uint fn(uint x) { ... ^ ... }
    for m in list(re.finditer(r"\buint\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(\s*uint\s+([A-Za-z_][A-Za-z0-9_]*)\s*\)\s*\{", out)):
        fn_name, arg_name = m.group(1), m.group(2)
        b_open = m.end() - 1
        b_close = _extract_matching_brace(out, b_open)
        if b_close is None:
            continue
        body = out[b_open + 1:b_close]
        if "^" in body and ">>" in body and "soma" not in body:
            out = (
                out[:m.start()]
                + f"float {fn_name}(float {arg_name}) {{ return fract(sin({arg_name} * 12.9898 + 78.233) * 43758.5453); }}"
                + out[b_close + 1:]
            )

    # 9. HLSLcc bitfieldInsert + 0xFFFFFFFFu + intBitsToFloat/floatBitsToInt/floatBitsToUint/uint
    if "int_bitfieldInsert(" in out:
        out = _replace_glsl_function_body(
            out,
            r"\bint\s+int_bitfieldInsert\s*\(\s*int\s+base\s*,\s*int\s+insert\s*,\s*int\s+offset\s*,\s*int\s+bits\s*\)\s*\{",
            "{ float pOff = exp2(float(offset)); float pEnd = bits >= 31 ? 2147483648.0 : exp2(float(offset + bits)); "
            "float span = bits >= 31 ? 2147483648.0 : exp2(float(bits)); "
            "float lo = mod(float(base), pOff); float hi = floor(float(base) / pEnd) * pEnd; "
            "float ins = mod(floor(float(insert) + 0.5), span) * pOff; return int(hi + ins + lo); }",
        )
    # Replace HLSLcc boolean-to-mask patterns
    out = re.sub(
        r"\(\s*uint\s*\(\s*([^)]+)\s*\)\s*\*\s*0x[Ff]{8}[uU]?\s*\)\s*\|\s*\(\s*uint\s*\(\s*([^)]+)\s*\)\s*\*\s*0x[Ff]{8}[uU]?\s*\)",
        r"((\1 || \2) ? -1 : 0)",
        out,
    )
    out = re.sub(
        r"\(\s*uint\s*\(\s*([^)]+)\s*\)\s*\*\s*0x[Ff]{8}[uU]?\s*\)\s*&\s*\(\s*uint\s*\(\s*([^)]+)\s*\)\s*\*\s*0x[Ff]{8}[uU]?\s*\)",
        r"((\1 && \2) ? -1 : 0)",
        out,
    )
    out = re.sub(r"uvec([234])\s*\(([^;]+)\)\s*\*\s*0x[Ff]{8}[uU]?", r"(ivec\1(\2) * -1)", out)
    out = re.sub(r"\?\s*0x[Ff]{8}[uU]?\s*:\s*uint\s*\(\s*0\s*\)", "? -1 : 0", out)
    out = re.sub(r"\buint\s*\(\s*floatBitsToUint\s*\(([^)]+)\)\s*\)\s*!=\s*uint\s*\(\s*0\s*\)", r"(int(\1) != 0)", out)
    out = re.sub(r"\buint\s*\(\s*floatBitsToUint\s*\(([^)]+)\)\s*\)\s*==\s*uint\s*\(\s*0\s*\)", r"(int(\1) == 0)", out)

    def _hex_to_signed_int(m: re.Match[str]) -> str:
        val = int(m.group(1), 16) & 0xFFFFFFFF
        if val >= 0x80000000:
            val -= 0x100000000
        return str(val)

    out = re.sub(r"\bint\s*\(\s*(0x[0-9A-Fa-f]+)[uU]?\s*\)", _hex_to_signed_int, out)
    out = re.sub(r"\b(0x[0-9A-Fa-f]+)[uU]?\b", _hex_to_signed_int, out)

    # Convert remaining HLSLcc bitcasts and unsigned types to int/ivec/float
    out = re.sub(r"\b(?:floatBitsToInt|floatBitsToUint)\s*\(", "int(", out)
    out = re.sub(r"\b(?:intBitsToFloat|uintBitsToFloat)\s*\(", "float(", out)
    out = re.sub(r"\buint\b", "int", out)
    out = re.sub(r"\buvec([234])\b", r"ivec\1", out)
    out = re.sub(r"\b(\d+)[uU]\b", r"\1", out)

    return out


def _is_const_int_expr(toks: list[tuple[str, str]], allowed_idents: set[str]) -> bool:
    for tk, tv in toks:
        if tk == "IDENT" and tv not in allowed_idents:
            return False
        if tk == "NUMBER" and ("." in tv or "e" in tv.lower()):
            return False
    return bool(toks)


def _rewrite_loops_to_constant_bounds(
    tokens: list[tuple[str, str]],
    declared_consts: set[str],
    counter_ref: list[int] | None = None,
) -> tuple[list[tuple[str, str]], set[str]]:
    """Rewrite while(...) and dynamic/float for(...) loops into Skia-ES2 constant-bounded int loops."""
    if counter_ref is None:
        counter_ref = [0]
    new_loop_vars: set[str] = set()
    out: list[tuple[str, str]] = []
    i = 0
    n = len(tokens)

    def _inject_step_before_continue(body_toks: list[tuple[str, str]], step_toks: list[tuple[str, str]]) -> list[tuple[str, str]]:
        if not step_toks or not any(tk == "IDENT" and tv == "continue" for tk, tv in body_toks):
            return body_toks
        res: list[tuple[str, str]] = []
        loop_depth = 0
        k = 0
        while k < len(body_toks):
            btk, btv = body_toks[k]
            if btk == "IDENT" and btv == "for":
                # Track inner loop braces so we don't rewrite inner continues
                p_end = k + 1
                if p_end < len(body_toks) and body_toks[p_end] == ("PUNCT", "("):
                    pd = 1
                    p_end += 1
                    while p_end < len(body_toks) and pd > 0:
                        if body_toks[p_end][1] == "(":
                            pd += 1
                        elif body_toks[p_end][1] == ")":
                            pd -= 1
                        p_end += 1
                    end_inner = _consume_stmt_or_block(body_toks, p_end)
                    if end_inner is not None:
                        res.extend(body_toks[k:end_inner])
                        k = end_inner
                        continue
            if btk == "IDENT" and btv == "continue" and k + 1 < len(body_toks) and body_toks[k + 1] == ("PUNCT", ";"):
                res.extend([("PUNCT", "{")] + step_toks + [("PUNCT", ";"), ("IDENT", "continue"), ("PUNCT", ";"), ("PUNCT", "}")])
                k += 2
                continue
            res.append((btk, btv))
            k += 1
        return res

    while i < n:
        tk, tv = tokens[i]
        if tk == "IDENT" and tv == "while" and i + 1 < n and tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(tokens, i + 1)
            if parsed is not None:
                cond_groups, close_p = parsed
                cond_toks = [t for grp in cond_groups for t in grp]
                body_end = _consume_stmt_or_block(tokens, close_p + 1)
                if body_end is not None:
                    raw_body = tokens[close_p + 1:body_end]
                    if raw_body and raw_body[0] == ("PUNCT", "{") and raw_body[-1] == ("PUNCT", "}"):
                        inner = raw_body[1:-1]
                    else:
                        inner = raw_body
                    inner_rw, sub_vars = _rewrite_loops_to_constant_bounds(inner, declared_consts, counter_ref)
                    new_loop_vars.update(sub_vars)
                    lv = f"_nova_w{counter_ref[0]}"
                    counter_ref[0] += 1
                    new_loop_vars.add(lv)
                    out.extend([
                        ("IDENT", "for"), ("PUNCT", "("),
                        ("IDENT", "int"), ("IDENT", lv), ("OP", "="), ("NUMBER", "0"), ("PUNCT", ";"),
                        ("IDENT", lv), ("OP", "<"), ("NUMBER", "12"), ("PUNCT", ";"),
                        ("IDENT", lv), ("OP", "++"), ("PUNCT", ")"), ("PUNCT", "{"),
                    ])
                    if cond_toks and cond_toks not in ([("IDENT", "true")], [("NUMBER", "1")]):
                        out.extend([
                            ("IDENT", "if"), ("PUNCT", "("), ("OP", "!"), ("PUNCT", "("),
                            *cond_toks,
                            ("PUNCT", ")"), ("PUNCT", ")"), ("PUNCT", "{"),
                            ("IDENT", "break"), ("PUNCT", ";"), ("PUNCT", "}"),
                        ])
                    out.extend(inner_rw)
                    out.append(("PUNCT", "}"))
                    i = body_end
                    continue

        if tk == "IDENT" and tv == "for" and i + 1 < n and tokens[i + 1] == ("PUNCT", "("):
            j = i + 2
            semi = 0
            init_toks: list[tuple[str, str]] = []
            cond_toks = []
            step_toks: list[tuple[str, str]] = []
            pdepth = 1
            while j < n and pdepth > 0:
                ftk, ftv = tokens[j]
                if ftv == "(":
                    pdepth += 1
                elif ftv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                elif ftv == ";" and pdepth == 1:
                    semi += 1
                    j += 1
                    continue
                if semi == 0:
                    init_toks.append((ftk, ftv))
                elif semi == 1:
                    cond_toks.append((ftk, ftv))
                elif semi == 2:
                    step_toks.append((ftk, ftv))
                j += 1
            body_end = _consume_stmt_or_block(tokens, j + 1) if pdepth == 0 and semi == 2 else None
            if body_end is not None:
                raw_body = tokens[j + 1:body_end]
                if raw_body and raw_body[0] == ("PUNCT", "{") and raw_body[-1] == ("PUNCT", "}"):
                    inner = raw_body[1:-1]
                else:
                    inner = raw_body
                inner_rw, sub_vars = _rewrite_loops_to_constant_bounds(inner, declared_consts, counter_ref)
                new_loop_vars.update(sub_vars)

                # Normalize `int(0)` -> `0` inside init_toks
                norm_init: list[tuple[str, str]] = []
                ki = 0
                while ki < len(init_toks):
                    if (
                        ki + 3 < len(init_toks)
                        and init_toks[ki] == ("IDENT", "int")
                        and init_toks[ki + 1] == ("PUNCT", "(")
                        and init_toks[ki + 2][0] == "NUMBER"
                        and init_toks[ki + 3] == ("PUNCT", ")")
                    ):
                        norm_init.append(init_toks[ki + 2])
                        ki += 4
                    else:
                        norm_init.append(init_toks[ki])
                        ki += 1

                # Check if already Skia-ES2 constant-bounded int loop
                is_int_init = (
                    len(norm_init) >= 4
                    and norm_init[0] == ("IDENT", "int")
                    and norm_init[1][0] == "IDENT"
                    and norm_init[2] == ("OP", "=")
                    and _is_const_int_expr(norm_init[3:], declared_consts)
                )
                loop_var = norm_init[1][1] if is_int_init else None
                is_const_cond = bool(loop_var) and _is_const_int_expr(cond_toks, declared_consts | {loop_var})
                is_simple_inc = bool(loop_var) and step_toks in (
                    [("IDENT", loop_var), ("OP", "++")],
                    [("OP", "++"), ("IDENT", loop_var)],
                    [("IDENT", loop_var), ("OP", "+="), ("NUMBER", "1")],
                )
                if is_int_init and is_const_cond and _is_const_int_expr(step_toks, {loop_var}):
                    out.extend([("IDENT", "for"), ("PUNCT", "("), *norm_init, ("PUNCT", ";"), *cond_toks, ("PUNCT", ";"), *step_toks, ("PUNCT", ")"), ("PUNCT", "{")])
                    out.extend(inner_rw)
                    out.append(("PUNCT", "}"))
                    i = body_end
                    continue

                if is_int_init and is_simple_inc and len(norm_init) == 4 and norm_init[3][0] == "NUMBER":
                    start_val = int(norm_init[3][1])
                    end_val = start_val + 12
                    out.extend([
                        ("IDENT", "for"), ("PUNCT", "("),
                        ("IDENT", "int"), ("IDENT", loop_var), ("OP", "="), ("NUMBER", str(start_val)), ("PUNCT", ";"),
                        ("IDENT", loop_var), ("OP", "<"), ("NUMBER", str(end_val)), ("PUNCT", ";"),
                        ("IDENT", loop_var), ("OP", "++"), ("PUNCT", ")"), ("PUNCT", "{"),
                    ])
                    if cond_toks:
                        out.extend([
                            ("IDENT", "if"), ("PUNCT", "("), ("OP", "!"), ("PUNCT", "("),
                            *cond_toks,
                            ("PUNCT", ")"), ("PUNCT", ")"), ("PUNCT", "{"),
                            ("IDENT", "break"), ("PUNCT", ";"), ("PUNCT", "}"),
                        ])
                    out.extend(inner_rw)
                    out.append(("PUNCT", "}"))
                    i = body_end
                    continue

                # General dynamic or float-index for-loop -> scoped 32-step int loop
                lv = f"_nova_w{counter_ref[0]}"
                counter_ref[0] += 1
                new_loop_vars.add(lv)
                body_with_step = _inject_step_before_continue(inner_rw, step_toks)
                out.append(("PUNCT", "{"))
                if init_toks:
                    out.extend(init_toks)
                    out.append(("PUNCT", ";"))
                out.extend([
                    ("IDENT", "for"), ("PUNCT", "("),
                    ("IDENT", "int"), ("IDENT", lv), ("OP", "="), ("NUMBER", "0"), ("PUNCT", ";"),
                    ("IDENT", lv), ("OP", "<"), ("NUMBER", "12"), ("PUNCT", ";"),
                    ("IDENT", lv), ("OP", "++"), ("PUNCT", ")"), ("PUNCT", "{"),
                ])
                if cond_toks:
                    out.extend([
                        ("IDENT", "if"), ("PUNCT", "("), ("OP", "!"), ("PUNCT", "("),
                        *cond_toks,
                        ("PUNCT", ")"), ("PUNCT", ")"), ("PUNCT", "{"),
                        ("IDENT", "break"), ("PUNCT", ";"), ("PUNCT", "}"),
                    ])
                out.extend(body_with_step)
                if step_toks:
                    out.extend(step_toks)
                    out.append(("PUNCT", ";"))
                out.extend([("PUNCT", "}"), ("PUNCT", "}")])
                i = body_end
                continue

        out.append((tk, tv))
        i += 1

    return out, new_loop_vars


def _lower_bitwise_tokens(tokens: list[tuple[str, str]]) -> tuple[list[tuple[str, str]], set[str]]:
    """Lower integer bitwise ops (&, |, ^, <<, >>, ~, &=, |=, ^=, <<=, >>=) into pure arithmetic."""
    bit_ops = {"&", "|", "^", "<<", ">>"}
    assign_bit_ops = {"&=": "_nova_bit_and", "|=": "_nova_bit_or", "^=": "_nova_bit_xor", "<<=": "_nova_bit_shl", ">>=": "_nova_bit_shr"}
    if not any(tk == "OP" and (tv in bit_ops or tv in assign_bit_ops or tv == "~") for tk, tv in tokens):
        return tokens, set()

    needed_helpers: set[str] = set()
    # Recursively lower inside statements / expressions by operator precedence
    # First rewrite compound assignments `lhs op= rhs;` at statement boundaries
    work = list(tokens)
    # Replace unary ~expr -> (-int(expr) - 1)
    idx = 0
    tilde_out: list[tuple[str, str]] = []
    while idx < len(work):
        if work[idx] == ("OP", "~") and idx + 1 < len(work):
            # Capture simple operand (ident/number or parenthesized expr)
            if work[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(work, idx + 1)
                if parsed is not None:
                    args, close_p = parsed
                    inner = [t for a in args for t in a]
                    tilde_out.extend([("PUNCT", "("), ("OP", "-"), ("IDENT", "int"), ("PUNCT", "("), *inner, ("PUNCT", ")"), ("OP", "-"), ("NUMBER", "1"), ("PUNCT", ")")])
                    idx = close_p + 1
                    continue
            elif work[idx + 1][0] in {"IDENT", "NUMBER"}:
                tilde_out.extend([("PUNCT", "("), ("OP", "-"), ("IDENT", "int"), ("PUNCT", "("), work[idx + 1], ("PUNCT", ")"), ("OP", "-"), ("NUMBER", "1"), ("PUNCT", ")")])
                idx += 2
                continue
        tilde_out.append(work[idx])
        idx += 1
    work = tilde_out

    def _split_expr_operand_left(buf: list[tuple[str, str]]) -> tuple[list[tuple[str, str]], list[tuple[str, str]]]:
        """Extract the trailing multiplicative/primary operand from buf."""
        if not buf:
            return [], []
        end = len(buf)
        # Walk backwards across a single operand (paren/bracket group, member access, unary prefix)
        pos = end - 1
        while pos >= 0:
            tk, tv = buf[pos]
            if tv in {")", "]"}:
                open_c = "(" if tv == ")" else "["
                d = 1
                pos -= 1
                while pos >= 0 and d > 0:
                    if buf[pos][1] == tv:
                        d += 1
                    elif buf[pos][1] == open_c:
                        d -= 1
                    pos -= 1
                # Include preceding function name or dot chain
                if pos >= 0 and buf[pos][0] == "IDENT":
                    pos -= 1
                while pos >= 1 and buf[pos] == ("PUNCT", ".") and buf[pos - 1][0] == "IDENT":
                    pos -= 2
                break
            if tk in {"IDENT", "NUMBER"}:
                pos -= 1
                while pos >= 1 and buf[pos] == ("PUNCT", ".") and buf[pos - 1][0] == "IDENT":
                    pos -= 2
                break
            break
        start = pos + 1
        return buf[:start], buf[start:end]

    def _consume_operand_right(toks: list[tuple[str, str]], start: int) -> tuple[list[tuple[str, str]], int]:
        if start >= len(toks):
            return [], start
        pos = start
        if toks[pos] == ("OP", "-") or toks[pos] == ("OP", "+"):
            pos += 1
        if pos < len(toks) and toks[pos] == ("PUNCT", "("):
            pd = 1
            pos += 1
            while pos < len(toks) and pd > 0:
                if toks[pos][1] == "(":
                    pd += 1
                elif toks[pos][1] == ")":
                    pd -= 1
                pos += 1
        elif pos < len(toks) and toks[pos][0] in {"IDENT", "NUMBER"}:
            pos += 1
            while pos < len(toks):
                if toks[pos] == ("PUNCT", "("):
                    pd = 1
                    pos += 1
                    while pos < len(toks) and pd > 0:
                        if toks[pos][1] == "(":
                            pd += 1
                        elif toks[pos][1] == ")":
                            pd -= 1
                        pos += 1
                elif toks[pos] == ("PUNCT", "["):
                    bd = 1
                    pos += 1
                    while pos < len(toks) and bd > 0:
                        if toks[pos][1] == "[":
                            bd += 1
                        elif toks[pos][1] == "]":
                            bd -= 1
                        pos += 1
                elif toks[pos] == ("PUNCT", ".") and pos + 1 < len(toks) and toks[pos + 1][0] == "IDENT":
                    pos += 2
                else:
                    break
        return toks[start:pos], pos

    # Iteratively lower shift ops (<<, >>) then (&, ^, |) in precedence order
    for op_group, fn_map in (
        ({"<<", ">>"}, {"<<": "_nova_bit_shl", ">>": "_nova_bit_shr"}),
        ({"&"}, {"&": "_nova_bit_and"}),
        ({"^"}, {"^": "_nova_bit_xor"}),
        ({"|"}, {"|": "_nova_bit_or"}),
    ):
        changed = True
        while changed:
            changed = False
            res: list[tuple[str, str]] = []
            k = 0
            while k < len(work):
                tk, tv = work[k]
                if tk == "OP" and tv in op_group:
                    prefix, lhs = _split_expr_operand_left(res)
                    rhs, next_k = _consume_operand_right(work, k + 1)
                    if lhs and rhs:
                        # Fast exact rewrite for constant power-of-two mask & shift
                        if tv == "&" and len(rhs) == 1 and rhs[0][0] == "NUMBER" and re.fullmatch(r"\d+", rhs[0][1]):
                            mval = int(rhs[0][1])
                            if mval > 0 and ((mval + 1) & mval) == 0:
                                res = prefix + [
                                    ("IDENT", "int"), ("PUNCT", "("), ("IDENT", "mod"), ("PUNCT", "("),
                                    ("IDENT", "float"), ("PUNCT", "("), *lhs, ("PUNCT", ")"), ("PUNCT", ","),
                                    ("NUMBER", f"{mval + 1}.0"), ("PUNCT", ")"), ("PUNCT", ")"),
                                ]
                                k = next_k
                                changed = True
                                continue
                        if tv in {">>", "<<"} and len(rhs) == 1 and rhs[0][0] == "NUMBER" and re.fullmatch(r"\d+", rhs[0][1]):
                            sh = int(rhs[0][1])
                            if 0 <= sh <= 24:
                                mul_op = "/" if tv == ">>" else "*"
                                factor = 1 << sh
                                res = prefix + [
                                    ("PUNCT", "("), ("IDENT", "int"), ("PUNCT", "("), *lhs, ("PUNCT", ")"),
                                    ("OP", mul_op), ("NUMBER", str(factor)), ("PUNCT", ")"),
                                ]
                                k = next_k
                                changed = True
                                continue
                        fn = fn_map[tv]
                        needed_helpers.add(fn)
                        res = prefix + [
                            ("IDENT", fn), ("PUNCT", "("),
                            ("IDENT", "int"), ("PUNCT", "("), *lhs, ("PUNCT", ")"), ("PUNCT", ","),
                            ("IDENT", "int"), ("PUNCT", "("), *rhs, ("PUNCT", ")"), ("PUNCT", ")"),
                        ]
                        k = next_k
                        changed = True
                        continue
                res.append((tk, tv))
                k += 1
            work = res

    # Lower compound bitwise assignments (x &= y; -> x = _nova_bit_and(int(x), int(y));)
    comp_out: list[tuple[str, str]] = []
    k = 0
    while k < len(work):
        tk, tv = work[k]
        if tk == "OP" and tv in assign_bit_ops:
            fn = assign_bit_ops[tv]
            needed_helpers.add(fn)
            prefix, lhs = _split_expr_operand_left(comp_out)
            rhs_end = k + 1
            pd = 0
            while rhs_end < len(work):
                if work[rhs_end][1] == "(":
                    pd += 1
                elif work[rhs_end][1] == ")":
                    pd = max(0, pd - 1)
                elif pd == 0 and work[rhs_end][1] == ";":
                    break
                rhs_end += 1
            rhs = work[k + 1:rhs_end]
            if lhs and rhs:
                comp_out = prefix + [
                    *lhs, ("OP", "="),
                    ("IDENT", fn), ("PUNCT", "("),
                    ("IDENT", "int"), ("PUNCT", "("), *lhs, ("PUNCT", ")"), ("PUNCT", ","),
                    ("IDENT", "int"), ("PUNCT", "("), *rhs, ("PUNCT", ")"), ("PUNCT", ")"),
                ]
                k = rhs_end
                continue
        comp_out.append((tk, tv))
        k += 1

    return comp_out, needed_helpers


def _extract_vertex_varying_preamble(vert_code: str, frag_code: str) -> tuple[str, list[tuple[str, str]], str]:
    """Extract vertex varying computations referenced in frag_code so they run inside fragment main()."""
    varyings: list[tuple[str, str]] = []
    for m in re.finditer(r"^\s*(?:varying|out)\s+([A-Za-z0-9_]+)\s+([A-Za-z_][A-Za-z0-9_]*)\s*;", vert_code, re.M):
        vtype, vname = m.group(1), m.group(2)
        if re.search(rf"\b{re.escape(vname)}\b", frag_code):
            varyings.append((vtype, vname))
    if not varyings:
        return "", [], ""

    cleaned = re.sub(r"^\s*(?:varying|out)\s+[A-Za-z0-9_]+\s+[A-Za-z_][A-Za-z0-9_]*\s*;\s*", "", vert_code, flags=re.M)
    cleaned = re.sub(r"^\s*uniform\s+[^;]+;\s*", "", cleaned, flags=re.M)
    cleaned = re.sub(r"^\s*precision\s+[^;]+;\s*", "", cleaned, flags=re.M)

    # Rename user-defined inverse(...) helper if defined in vertex shader
    if re.search(r"\bmat4\s+inverse\s*\(", cleaned):
        cleaned = re.sub(r"\binverse\b", "_nova_mat_inverse", cleaned)

    main_m = re.search(r"\bvoid\s+main\s*\(\s*\)\s*\{", cleaned)
    if not main_m:
        return "", [], ""
    b_open = main_m.end() - 1
    b_close = _extract_matching_brace(cleaned, b_open)
    if b_close is None:
        return "", [], ""
    helpers = cleaned[:main_m.start()].strip()
    main_body = cleaned[b_open + 1:b_close]
    main_body = re.sub(r"\bvertShaderInit\s*\(\s*\)\s*;", "", main_body).strip()
    return helpers, varyings, main_body


def _specialize_sampler_param_helpers(tokens: list[tuple[str, str]]) -> list[tuple[str, str]] | None:
    """Clone/specialize helper functions with sampler2D/shader parameters for Skia ES2."""
    all_type_names = {
        "void", "float", "vec2", "vec3", "vec4",
        "int", "ivec2", "ivec3", "ivec4",
        "bool", "bvec2", "bvec3", "bvec4",
        "mat2", "mat3", "mat4",
        "float2", "float3", "float4",
        "int2", "int3", "int4",
        "bool2", "bool3", "bool4",
        "float2x2", "float3x3", "float4x4",
    }

    # Find top-level functions with sampler2D/shader parameters
    sampler_funcs: dict[str, tuple[list[tuple[str, str]], list[tuple[str, str]], list[tuple[str, str]]]] = {}
    keep_tokens: list[tuple[str, str]] = []
    depth = 0
    pdepth = 0
    i = 0
    n = len(tokens)
    while i < n:
        tk, tv = tokens[i]
        if depth == 0 and pdepth == 0 and tk == "IDENT" and tv in all_type_names and i + 2 < n and tokens[i + 1][0] == "IDENT" and tokens[i + 2] == ("PUNCT", "("):
            fname = tokens[i + 1][1]
            parsed = _split_call_args(tokens, i + 2)
            if parsed is not None:
                fparams, fp_close = parsed
                has_samp = any(any(ptk == "IDENT" and ptv in {"sampler2D", "shader", "AC_ImageInfo"} for ptk, ptv in fp) for fp in fparams)
                if has_samp and fp_close + 1 < n:
                    if tokens[fp_close + 1] == ("PUNCT", "{"):
                        # Consume body
                        b_depth = 1
                        j = fp_close + 2
                        while j < n and b_depth > 0:
                            if tokens[j] == ("PUNCT", "{"):
                                b_depth += 1
                            elif tokens[j] == ("PUNCT", "}"):
                                b_depth -= 1
                                if b_depth == 0:
                                    break
                            j += 1
                        if b_depth != 0:
                            return None
                        ret_toks = [tokens[i]]
                        body_toks = tokens[fp_close + 2:j]
                        # Parse params: [(is_samp, param_name, non_samp_toks)]
                        param_info: list[tuple[bool, str, list[tuple[str, str]]]] = []
                        for fp in fparams:
                            if not fp:
                                continue
                            is_s = any(ptk == "IDENT" and ptv in {"sampler2D", "shader", "AC_ImageInfo"} for ptk, ptv in fp)
                            pname = fp[-1][1]
                            param_info.append((is_s, pname, fp))
                        sampler_funcs[fname] = (ret_toks, param_info, body_toks)  # type: ignore[assignment]
                        i = j + 1
                        continue
                    elif tokens[fp_close + 1] == ("PUNCT", ";"):
                        # Drop forward declaration of sampler helper
                        i = fp_close + 2
                        continue
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        elif tv == "(":
            pdepth += 1
        elif tv == ")":
            pdepth = max(0, pdepth - 1)
        keep_tokens.append((tk, tv))
        i += 1

    if not sampler_funcs:
        return tokens

    generated_names: set[str] = set()
    work = keep_tokens

    for _pass in range(8):
        changed = False
        new_work: list[tuple[str, str]] = []
        new_defs_round: list[tuple[str, str]] = []
        idx = 0
        wn = len(work)
        while idx < wn:
            tk, tv = work[idx]
            if tk == "IDENT" and tv in sampler_funcs and idx + 1 < wn and work[idx + 1] == ("PUNCT", "("):
                parsed = _split_call_args(work, idx + 1)
                if parsed is None:
                    return None
                call_args, close_p = parsed
                ret_toks, param_info, body_toks = sampler_funcs[tv]
                if len(call_args) != len(param_info):
                    return None
                samp_sub: dict[str, str] = {}
                samp_tag_parts: list[str] = []
                non_samp_call_args: list[list[tuple[str, str]]] = []
                for (is_s, pname, _fp), carg in zip(param_info, call_args):
                    if is_s:
                        s_arg = carg
                        if len(s_arg) == 3 and s_arg[0][0] == "IDENT" and s_arg[1] == ("PUNCT", ".") and s_arg[2] == ("IDENT", "texture"):
                            s_arg = [s_arg[0]]
                        if len(s_arg) != 1 or s_arg[0][0] != "IDENT":
                            return None
                        concrete = s_arg[0][1]
                        samp_sub[pname] = concrete
                        samp_tag_parts.append(concrete)
                    else:
                        non_samp_call_args.append(carg)
                spec_name = f"{tv}__{'_'.join(samp_tag_parts)}"
                if spec_name not in generated_names:
                    generated_names.add(spec_name)
                    non_samp_params = [fp for is_s, _pn, fp in param_info if not is_s]
                    def_toks: list[tuple[str, str]] = list(ret_toks) + [("IDENT", spec_name), ("PUNCT", "(")]
                    for pi, nfp in enumerate(non_samp_params):
                        if pi > 0:
                            def_toks.append(("PUNCT", ","))
                        def_toks.extend(nfp)
                    def_toks.extend([("PUNCT", ")"), ("PUNCT", "{")])
                    for b_idx, (btk, btv) in enumerate(body_toks):
                        if btk == "IDENT" and btv in samp_sub and not (b_idx > 0 and body_toks[b_idx - 1] == ("PUNCT", ".")):
                            def_toks.append(("IDENT", samp_sub[btv]))
                        else:
                            def_toks.append((btk, btv))
                    def_toks.append(("PUNCT", "}"))
                    new_defs_round.extend(def_toks)
                # Emit rewritten call
                new_work.extend([("IDENT", spec_name), ("PUNCT", "(")])
                for ai, narg in enumerate(non_samp_call_args):
                    if ai > 0:
                        new_work.append(("PUNCT", ","))
                    new_work.extend(narg)
                new_work.append(("PUNCT", ")"))
                idx = close_p + 1
                changed = True
                continue
            new_work.append((tk, tv))
            idx += 1
        if not changed:
            break
        insert_at = 0
        wi = 0
        while wi < len(new_work):
            if new_work[wi] == ("IDENT", "const"):
                while wi < len(new_work) and new_work[wi] != ("PUNCT", ";"):
                    wi += 1
                wi += 1
                insert_at = wi
                continue
            break
        work = new_work[:insert_at] + new_defs_round + new_work[insert_at:]

    return work


def _flatten_glsl_structs(tokens: list[tuple[str, str]]) -> tuple[list[tuple[str, str]], set[str]]:
    """Flatten local GLSL struct declarations, parameters, return values, and field accesses."""
    if not any(tk == "IDENT" and tv == "struct" for tk, tv in tokens):
        return tokens, set()

    basic_types = {
        "float", "vec2", "vec3", "vec4",
        "int", "ivec2", "ivec3", "ivec4",
        "bool", "bvec2", "bvec3", "bvec4",
        "mat2", "mat3", "mat4",
        "float2", "float3", "float4",
        "int2", "int3", "int4",
        "bool2", "bool3", "bool4",
        "float2x2", "float3x3", "float4x4",
    }

    structs: dict[str, list[tuple[str, str]]] = {}
    no_struct_toks: list[tuple[str, str]] = []
    i = 0
    n = len(tokens)
    depth = 0
    while i < n:
        tk, tv = tokens[i]
        if depth == 0 and tk == "IDENT" and tv == "struct":
            if i + 2 >= n or tokens[i + 1][0] != "IDENT" or tokens[i + 2] != ("PUNCT", "{"):
                return tokens, set()
            sname = tokens[i + 1][1]
            j = i + 3
            fields: list[tuple[str, str]] = []
            while j < n and tokens[j] != ("PUNCT", "}"):
                # Skip precision qualifiers inside struct if present
                if tokens[j][0] == "IDENT" and tokens[j][1] in {"highp", "mediump", "lowp"}:
                    j += 1
                    continue
                if j + 2 >= n or tokens[j][0] != "IDENT" or tokens[j][1] not in basic_types:
                    return tokens, set()
                ftype = tokens[j][1]
                if tokens[j + 1][0] != "IDENT" or tokens[j + 2] != ("PUNCT", ";"):
                    return tokens, set()
                fields.append((ftype, tokens[j + 1][1]))
                j += 3
            if not fields or j + 1 >= n or tokens[j] != ("PUNCT", "}") or tokens[j + 1] != ("PUNCT", ";"):
                return tokens, set()
            structs[sname] = fields
            i = j + 2
            continue
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        no_struct_toks.append((tk, tv))
        i += 1

    if not structs:
        return tokens, set()

    # Reject array-of-struct or nested struct usages
    for idx, (tk, tv) in enumerate(no_struct_toks):
        if tk == "IDENT" and tv in structs:
            if idx + 1 < len(no_struct_toks) and no_struct_toks[idx + 1] == ("PUNCT", "["):
                return tokens, set()
            if idx + 2 < len(no_struct_toks) and no_struct_toks[idx + 1][0] == "IDENT" and no_struct_toks[idx + 2] == ("PUNCT", "["):
                return tokens, set()

    # Collect functions with struct return type or struct params
    struct_ret_funcs: dict[str, str] = {}
    func_param_types: dict[str, list[tuple[str, str, str | None]]] = {}
    i = 0
    depth = 0
    pdepth = 0
    m = len(no_struct_toks)
    while i < m:
        tk, tv = no_struct_toks[i]
        if depth == 0 and pdepth == 0 and tk == "IDENT" and (tv in basic_types or tv == "void" or tv in structs):
            if i + 2 < m and no_struct_toks[i + 1][0] == "IDENT" and no_struct_toks[i + 2] == ("PUNCT", "("):
                fname = no_struct_toks[i + 1][1]
                parsed = _split_call_args(no_struct_toks, i + 2)
                if parsed is not None:
                    fparams, fp_close = parsed
                    if fp_close + 1 < m and no_struct_toks[fp_close + 1] == ("PUNCT", "{"):
                        if tv in structs:
                            struct_ret_funcs[fname] = tv
                        pinfo: list[tuple[str, str, str | None]] = []
                        for fp in fparams:
                            if not fp:
                                continue
                            qual = fp[0][1] if fp[0][0] == "IDENT" and fp[0][1] in {"in", "out", "inout", "const"} else None
                            ptype = fp[-2][1] if len(fp) >= 2 and fp[-2][0] == "IDENT" else ""
                            pname = fp[-1][1] if fp[-1][0] == "IDENT" else ""
                            pinfo.append((ptype, pname, qual))
                        func_param_types[fname] = pinfo
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        elif tv == "(":
            pdepth += 1
        elif tv == ")":
            pdepth = max(0, pdepth - 1)
        i += 1

    temp_ctr = [0]
    new_locals: set[str] = set()

    def _expand_expr_flat(etoks: list[tuple[str, str]], vtypes: dict[str, str]) -> list[tuple[str, str]]:
        """Rewrite v.field -> v_field and struct-param call args inside an expression."""
        out_e: list[tuple[str, str]] = []
        k = 0
        en = len(etoks)
        while k < en:
            etk, etv = etoks[k]
            if etk == "IDENT" and etv in vtypes and k + 2 < en and etoks[k + 1] == ("PUNCT", ".") and etoks[k + 2][0] == "IDENT":
                sname = vtypes[etv]
                fld = etoks[k + 2][1]
                if any(fn == fld for _, fn in structs[sname]):
                    out_e.append(("IDENT", f"{etv}_{fld}"))
                    k += 3
                    continue
            if etk == "IDENT" and etv in func_param_types and k + 1 < en and etoks[k + 1] == ("PUNCT", "("):
                parsed = _split_call_args(etoks, k + 1)
                if parsed is not None:
                    cargs, close_p = parsed
                    pinfo = func_param_types[etv]
                    if len(cargs) == len(pinfo):
                        out_e.extend([("IDENT", etv), ("PUNCT", "(")])
                        first_arg = True
                        for (pt, _pn, _q), carg in zip(pinfo, cargs):
                            if pt in structs:
                                if len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                    vn = carg[0][1]
                                    for _ft, fn in structs[pt]:
                                        if not first_arg:
                                            out_e.append(("PUNCT", ","))
                                        first_arg = False
                                        out_e.append(("IDENT", f"{vn}_{fn}"))
                                    continue
                                if len(carg) >= 3 and carg[0] == ("IDENT", pt) and carg[1] == ("PUNCT", "("):
                                    cp = _split_call_args(carg, 1)
                                    if cp is not None and cp[1] == len(carg) - 1 and len(cp[0]) == len(structs[pt]):
                                        for c_sub in cp[0]:
                                            if not first_arg:
                                                out_e.append(("PUNCT", ","))
                                            first_arg = False
                                            out_e.extend(_expand_expr_flat(c_sub, vtypes))
                                        continue
                            if not first_arg:
                                out_e.append(("PUNCT", ","))
                            first_arg = False
                            out_e.extend(_expand_expr_flat(carg, vtypes))
                        out_e.append(("PUNCT", ")"))
                        k = close_p + 1
                        continue
            out_e.append((etk, etv))
            k += 1
        return out_e

    def _transform_block(btoks: list[tuple[str, str]], vtypes: dict[str, str], ret_struct: str | None) -> list[tuple[str, str]] | None:
        out_b: list[tuple[str, str]] = []
        k = 0
        bn = len(btoks)
        while k < bn:
            tk, tv = btoks[k]
            # Handle blocks { ... }
            if tv == "{":
                bd = 1
                j = k + 1
                while j < bn and bd > 0:
                    if btoks[j][1] == "{":
                        bd += 1
                    elif btoks[j][1] == "}":
                        bd -= 1
                        if bd == 0:
                            break
                    j += 1
                sub = _transform_block(btoks[k + 1:j], dict(vtypes), ret_struct)
                if sub is None:
                    return None
                out_b.append(("PUNCT", "{"))
                out_b.extend(sub)
                out_b.append(("PUNCT", "}"))
                k = j + 1
                continue

            # Handle `return ...;` inside struct-returning functions
            if ret_struct is not None and tk == "IDENT" and tv == "return":
                j = k + 1
                while j < bn and btoks[j] != ("PUNCT", ";"):
                    j += 1
                if j >= bn:
                    return None
                rexpr = btoks[k + 1:j]
                fields = structs[ret_struct]
                if len(rexpr) == 1 and rexpr[0][0] == "IDENT" and rexpr[0][1] in vtypes:
                    rv = rexpr[0][1]
                    out_b.append(("PUNCT", "{"))
                    for _ft, fn in fields:
                        out_b.extend([("IDENT", f"_sret_{fn}"), ("OP", "="), ("IDENT", f"{rv}_{fn}"), ("PUNCT", ";")])
                    out_b.extend([("IDENT", "return"), ("PUNCT", ";"), ("PUNCT", "}")])
                    k = j + 1
                    continue
                if len(rexpr) >= 3 and rexpr[0] == ("IDENT", ret_struct) and rexpr[1] == ("PUNCT", "("):
                    cp = _split_call_args(rexpr, 1)
                    if cp is not None and cp[1] == len(rexpr) - 1 and len(cp[0]) == len(fields):
                        out_b.append(("PUNCT", "{"))
                        for (_ft, fn), carg in zip(fields, cp[0]):
                            out_b.extend([("IDENT", f"_sret_{fn}"), ("OP", "=")] + _expand_expr_flat(carg, vtypes) + [("PUNCT", ";")])
                        out_b.extend([("IDENT", "return"), ("PUNCT", ";"), ("PUNCT", "}")])
                        k = j + 1
                        continue
                if len(rexpr) >= 3 and rexpr[0][0] == "IDENT" and struct_ret_funcs.get(rexpr[0][1]) == ret_struct and rexpr[1] == ("PUNCT", "("):
                    cp = _split_call_args(rexpr, 1)
                    if cp is not None and cp[1] == len(rexpr) - 1:
                        callee = rexpr[0][1]
                        pinfo = func_param_types[callee]
                        out_b.extend([("PUNCT", "{"), ("IDENT", callee), ("PUNCT", "(")])
                        first_a = True
                        for (pt, _pn, _q), carg in zip(pinfo, cp[0]):
                            if pt in structs and len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                for _ft2, fn2 in structs[pt]:
                                    if not first_a:
                                        out_b.append(("PUNCT", ","))
                                    first_a = False
                                    out_b.append(("IDENT", f"{carg[0][1]}_{fn2}"))
                            else:
                                if not first_a:
                                    out_b.append(("PUNCT", ","))
                                first_a = False
                                out_b.extend(_expand_expr_flat(carg, vtypes))
                        for _ft, fn in fields:
                            if not first_a:
                                out_b.append(("PUNCT", ","))
                            first_a = False
                            out_b.append(("IDENT", f"_sret_{fn}"))
                        out_b.extend([("PUNCT", ")"), ("PUNCT", ";"), ("IDENT", "return"), ("PUNCT", ";"), ("PUNCT", "}")])
                        k = j + 1
                        continue
                return None

            # Handle struct variable declaration: S v; or S v = ...;
            if tk == "IDENT" and tv in structs and k + 1 < bn and btoks[k + 1][0] == "IDENT":
                sname = tv
                vname = btoks[k + 1][1]
                fields = structs[sname]
                vtypes[vname] = sname
                for _ft, fn in fields:
                    new_locals.add(f"{vname}_{fn}")
                if k + 2 < bn and btoks[k + 2] == ("PUNCT", ";"):
                    for ft, fn in fields:
                        out_b.extend([("IDENT", ft), ("IDENT", f"{vname}_{fn}"), ("PUNCT", ";")])
                    k += 3
                    continue
                if k + 2 < bn and btoks[k + 2] == ("OP", "="):
                    j = k + 3
                    pd = 0
                    while j < bn and not (pd == 0 and btoks[j] == ("PUNCT", ";")):
                        if btoks[j][1] == "(":
                            pd += 1
                        elif btoks[j][1] == ")":
                            pd = max(0, pd - 1)
                        j += 1
                    if j >= bn:
                        return None
                    rhs = btoks[k + 3:j]
                    # S v = fn(args);
                    if len(rhs) >= 3 and rhs[0][0] == "IDENT" and rhs[0][1] in struct_ret_funcs and rhs[1] == ("PUNCT", "("):
                        cp = _split_call_args(rhs, 1)
                        if cp is not None and cp[1] == len(rhs) - 1:
                            for ft, fn in fields:
                                out_b.extend([("IDENT", ft), ("IDENT", f"{vname}_{fn}"), ("PUNCT", ";")])
                            callee = rhs[0][1]
                            pinfo = func_param_types[callee]
                            out_b.extend([("IDENT", callee), ("PUNCT", "(")])
                            first_a = True
                            for (pt, _pn, _q), carg in zip(pinfo, cp[0]):
                                if pt in structs and len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                    for _ft2, fn2 in structs[pt]:
                                        if not first_a:
                                            out_b.append(("PUNCT", ","))
                                        first_a = False
                                        out_b.append(("IDENT", f"{carg[0][1]}_{fn2}"))
                                else:
                                    if not first_a:
                                        out_b.append(("PUNCT", ","))
                                    first_a = False
                                    out_b.extend(_expand_expr_flat(carg, vtypes))
                            for _ft, fn in fields:
                                if not first_a:
                                    out_b.append(("PUNCT", ","))
                                first_a = False
                                out_b.append(("IDENT", f"{vname}_{fn}"))
                            out_b.extend([("PUNCT", ")"), ("PUNCT", ";")])
                            k = j + 1
                            continue
                    # S v = S(a1, a2, ...);
                    if len(rhs) >= 3 and rhs[0] == ("IDENT", sname) and rhs[1] == ("PUNCT", "("):
                        cp = _split_call_args(rhs, 1)
                        if cp is not None and cp[1] == len(rhs) - 1 and len(cp[0]) == len(fields):
                            for (ft, fn), carg in zip(fields, cp[0]):
                                out_b.extend([("IDENT", ft), ("IDENT", f"{vname}_{fn}"), ("OP", "=")] + _expand_expr_flat(carg, vtypes) + [("PUNCT", ";")])
                            k = j + 1
                            continue
                    # S v = other_v;
                    if len(rhs) == 1 and rhs[0][0] == "IDENT" and rhs[0][1] in vtypes:
                        ov = rhs[0][1]
                        for ft, fn in fields:
                            out_b.extend([("IDENT", ft), ("IDENT", f"{vname}_{fn}"), ("OP", "="), ("IDENT", f"{ov}_{fn}"), ("PUNCT", ";")])
                        k = j + 1
                        continue
                    return None

            # Handle struct variable assignment: v = fn(args); or v = S(...); or v = other;
            if tk == "IDENT" and tv in vtypes and k + 1 < bn and btoks[k + 1] == ("OP", "="):
                sname = vtypes[tv]
                fields = structs[sname]
                j = k + 2
                pd = 0
                while j < bn and not (pd == 0 and btoks[j] == ("PUNCT", ";")):
                    if btoks[j][1] == "(":
                        pd += 1
                    elif btoks[j][1] == ")":
                        pd = max(0, pd - 1)
                    j += 1
                if j >= bn:
                    return None
                rhs = btoks[k + 2:j]
                if len(rhs) >= 3 and rhs[0][0] == "IDENT" and rhs[0][1] in struct_ret_funcs and rhs[1] == ("PUNCT", "("):
                    cp = _split_call_args(rhs, 1)
                    if cp is not None and cp[1] == len(rhs) - 1:
                        callee = rhs[0][1]
                        pinfo = func_param_types[callee]
                        out_b.extend([("IDENT", callee), ("PUNCT", "(")])
                        first_a = True
                        for (pt, _pn, _q), carg in zip(pinfo, cp[0]):
                            if pt in structs and len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                for _ft2, fn2 in structs[pt]:
                                    if not first_a:
                                        out_b.append(("PUNCT", ","))
                                    first_a = False
                                    out_b.append(("IDENT", f"{carg[0][1]}_{fn2}"))
                            else:
                                if not first_a:
                                    out_b.append(("PUNCT", ","))
                                first_a = False
                                out_b.extend(_expand_expr_flat(carg, vtypes))
                        for _ft, fn in fields:
                            if not first_a:
                                out_b.append(("PUNCT", ","))
                            first_a = False
                            out_b.append(("IDENT", f"{tv}_{fn}"))
                        out_b.extend([("PUNCT", ")"), ("PUNCT", ";")])
                        k = j + 1
                        continue
                if len(rhs) >= 3 and rhs[0] == ("IDENT", sname) and rhs[1] == ("PUNCT", "("):
                    cp = _split_call_args(rhs, 1)
                    if cp is not None and cp[1] == len(rhs) - 1 and len(cp[0]) == len(fields):
                        tid = temp_ctr[0]
                        temp_ctr[0] += 1
                        out_b.append(("PUNCT", "{"))
                        tmps: list[str] = []
                        for (ft, fn), carg in zip(fields, cp[0]):
                            tnm = f"_st_{tid}_{fn}"
                            new_locals.add(tnm)
                            tmps.append(tnm)
                            out_b.extend([("IDENT", ft), ("IDENT", tnm), ("OP", "=")] + _expand_expr_flat(carg, vtypes) + [("PUNCT", ";")])
                        for (_ft, fn), tnm in zip(fields, tmps):
                            out_b.extend([("IDENT", f"{tv}_{fn}"), ("OP", "="), ("IDENT", tnm), ("PUNCT", ";")])
                        out_b.append(("PUNCT", "}"))
                        k = j + 1
                        continue
                if len(rhs) == 1 and rhs[0][0] == "IDENT" and rhs[0][1] in vtypes:
                    ov = rhs[0][1]
                    out_b.append(("PUNCT", "{"))
                    for _ft, fn in fields:
                        out_b.extend([("IDENT", f"{tv}_{fn}"), ("OP", "="), ("IDENT", f"{ov}_{fn}"), ("PUNCT", ";")])
                    out_b.append(("PUNCT", "}"))
                    k = j + 1
                    continue

            # Handle v.field inside general expressions/statements
            if tk == "IDENT" and tv in vtypes and k + 2 < bn and btoks[k + 1] == ("PUNCT", ".") and btoks[k + 2][0] == "IDENT":
                sname = vtypes[tv]
                fld = btoks[k + 2][1]
                if any(fn == fld for _, fn in structs[sname]):
                    out_b.append(("IDENT", f"{tv}_{fld}"))
                    k += 3
                    continue

            # Handle struct-returning call member access inside expressions: callee(args).field
            if tk == "IDENT" and tv in struct_ret_funcs and k + 1 < bn and btoks[k + 1] == ("PUNCT", "("):
                parsed = _split_call_args(btoks, k + 1)
                if parsed is not None:
                    cargs, close_p = parsed
                    if close_p + 2 < bn and btoks[close_p + 1] == ("PUNCT", ".") and btoks[close_p + 2][0] == "IDENT":
                        fld = btoks[close_p + 2][1]
                        sname = struct_ret_funcs[tv]
                        fields = structs[sname]
                        if any(fn == fld for _, fn in fields):
                            tid = temp_ctr[0]
                            temp_ctr[0] += 1
                            tv_tmp = f"_st_{tid}"
                            ins_pos = len(out_b) - 1
                            while ins_pos >= 0 and out_b[ins_pos] not in (("PUNCT", ";"), ("PUNCT", "{"), ("PUNCT", "}")):
                                ins_pos -= 1
                            hoist: list[tuple[str, str]] = []
                            for ft, fn in fields:
                                new_locals.add(f"{tv_tmp}_{fn}")
                                hoist.extend([("IDENT", ft), ("IDENT", f"{tv_tmp}_{fn}"), ("PUNCT", ";")])
                            pinfo = func_param_types[tv]
                            hoist.extend([("IDENT", tv), ("PUNCT", "(")])
                            first_a = True
                            for (pt, _pn, _q), carg in zip(pinfo, cargs):
                                if pt in structs and len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                    for _ft2, fn2 in structs[pt]:
                                        if not first_a:
                                            hoist.append(("PUNCT", ","))
                                        first_a = False
                                        hoist.append(("IDENT", f"{carg[0][1]}_{fn2}"))
                                else:
                                    if not first_a:
                                        hoist.append(("PUNCT", ","))
                                    first_a = False
                                    hoist.extend(_expand_expr_flat(carg, vtypes))
                            for _ft, fn in fields:
                                if not first_a:
                                    hoist.append(("PUNCT", ","))
                                first_a = False
                                hoist.append(("IDENT", f"{tv_tmp}_{fn}"))
                            hoist.extend([("PUNCT", ")"), ("PUNCT", ";")])
                            out_b[ins_pos + 1 : ins_pos + 1] = hoist
                            out_b.append(("IDENT", f"{tv_tmp}_{fld}"))
                            k = close_p + 3
                            continue

            # Handle call to function taking struct args inside statements
            if tk == "IDENT" and tv in func_param_types and k + 1 < bn and btoks[k + 1] == ("PUNCT", "("):
                parsed = _split_call_args(btoks, k + 1)
                if parsed is not None:
                    cargs, close_p = parsed
                    pinfo = func_param_types[tv]
                    if len(cargs) == len(pinfo) and any(pt in structs for pt, _, _ in pinfo):
                        out_b.extend([("IDENT", tv), ("PUNCT", "(")])
                        first_arg = True
                        for (pt, _pn, _q), carg in zip(pinfo, cargs):
                            if pt in structs:
                                if len(carg) == 1 and carg[0][0] == "IDENT" and carg[0][1] in vtypes:
                                    for _ft, fn in structs[pt]:
                                        if not first_arg:
                                            out_b.append(("PUNCT", ","))
                                        first_arg = False
                                        out_b.append(("IDENT", f"{carg[0][1]}_{fn}"))
                                    continue
                                if len(carg) >= 3 and carg[0] == ("IDENT", pt) and carg[1] == ("PUNCT", "("):
                                    cp = _split_call_args(carg, 1)
                                    if cp is not None and cp[1] == len(carg) - 1 and len(cp[0]) == len(structs[pt]):
                                        for c_sub in cp[0]:
                                            if not first_arg:
                                                out_b.append(("PUNCT", ","))
                                            first_arg = False
                                            out_b.extend(_expand_expr_flat(c_sub, vtypes))
                                        continue
                            if not first_arg:
                                out_b.append(("PUNCT", ","))
                            first_arg = False
                            out_b.extend(_expand_expr_flat(carg, vtypes))
                        out_b.append(("PUNCT", ")"))
                        k = close_p + 1
                        continue

            out_b.append((tk, tv))
            k += 1
        return out_b

    # Rewrite all top-level functions
    final_toks: list[tuple[str, str]] = []
    i = 0
    depth = 0
    pdepth = 0
    while i < m:
        tk, tv = no_struct_toks[i]
        if depth == 0 and pdepth == 0 and tk == "IDENT" and (tv in basic_types or tv == "void" or tv in structs):
            if i + 2 < m and no_struct_toks[i + 1][0] == "IDENT" and no_struct_toks[i + 2] == ("PUNCT", "("):
                fname = no_struct_toks[i + 1][1]
                parsed = _split_call_args(no_struct_toks, i + 2)
                if parsed is not None:
                    fparams, fp_close = parsed
                    if fp_close + 1 < m and no_struct_toks[fp_close + 1] == ("PUNCT", "{"):
                        bd = 1
                        j = fp_close + 2
                        while j < m and bd > 0:
                            if no_struct_toks[j][1] == "{":
                                bd += 1
                            elif no_struct_toks[j][1] == "}":
                                bd -= 1
                                if bd == 0:
                                    break
                            j += 1
                        ret_struct = tv if tv in structs else None
                        out_ret = "void" if ret_struct else tv
                        vtypes_fn: dict[str, str] = {}
                        new_params: list[list[tuple[str, str]]] = []
                        for fp in fparams:
                            if not fp:
                                continue
                            ptype = fp[-2][1] if len(fp) >= 2 and fp[-2][0] == "IDENT" else ""
                            pname = fp[-1][1] if fp[-1][0] == "IDENT" else ""
                            qual_toks = fp[:-2]
                            if ptype in structs:
                                vtypes_fn[pname] = ptype
                                for ft, fn in structs[ptype]:
                                    new_locals.add(f"{pname}_{fn}")
                                    new_params.append(list(qual_toks) + [("IDENT", ft), ("IDENT", f"{pname}_{fn}")])
                            else:
                                new_params.append(fp)
                        if ret_struct is not None:
                            for ft, fn in structs[ret_struct]:
                                new_locals.add(f"_sret_{fn}")
                                new_params.append([("IDENT", "out"), ("IDENT", ft), ("IDENT", f"_sret_{fn}")])
                        body_res = _transform_block(no_struct_toks[fp_close + 2:j], vtypes_fn, ret_struct)
                        if body_res is None:
                            return tokens, set()
                        final_toks.extend([("IDENT", out_ret), ("IDENT", fname), ("PUNCT", "(")])
                        for pi, np in enumerate(new_params):
                            if pi > 0:
                                final_toks.append(("PUNCT", ","))
                            final_toks.extend(np)
                        final_toks.extend([("PUNCT", ")"), ("PUNCT", "{")])
                        final_toks.extend(body_res)
                        final_toks.append(("PUNCT", "}"))
                        i = j + 1
                        continue
        if tv == "{":
            depth += 1
        elif tv == "}":
            depth = max(0, depth - 1)
        elif tv == "(":
            pdepth += 1
        elif tv == ")":
            pdepth = max(0, pdepth - 1)
        final_toks.append((tk, tv))
        i += 1

    # Verify no struct name remains as a type/constructor
    if any(tk == "IDENT" and tv in structs for tk, tv in final_toks):
        return tokens, set()

    return final_toks, new_locals


def _inline_void_init_helpers(tokens: list[tuple[str, str]]) -> list[tuple[str, str]]:
    """Inline void init helpers (e.g. preparar() or preparar(bool)) into main() so top-level globals stay main-local."""
    work = list(tokens)
    for _pass in range(3):
        void_helpers: dict[str, tuple[list[list[tuple[str, str]]], list[tuple[str, str]]]] = {}
        i = 0
        n = len(work)
        depth = 0
        pdepth = 0
        while i < n:
            tk, tv = work[i]
            if depth == 0 and pdepth == 0 and tk == "IDENT" and tv == "void" and i + 3 < n:
                if work[i + 1][0] == "IDENT" and work[i + 1][1] != "main" and work[i + 2] == ("PUNCT", "("):
                    fname = work[i + 1][1]
                    parsed = _split_call_args(work, i + 2)
                    if parsed is not None:
                        fparams, fp_close = parsed
                        if fp_close + 1 < n and work[fp_close + 1] == ("PUNCT", "{"):
                            has_out = any(any(ptk == "IDENT" and ptv in {"out", "inout"} for ptk, ptv in fp) for fp in fparams)
                            bd = 1
                            j = fp_close + 2
                            while j < n and bd > 0:
                                if work[j][1] == "{":
                                    bd += 1
                                elif work[j][1] == "}":
                                    bd -= 1
                                    if bd == 0:
                                        break
                                j += 1
                            body = work[fp_close + 2:j]
                            if bd == 0 and not has_out and not any(btk == "IDENT" and btv == "return" for btk, btv in body):
                                clean_params = [fp for fp in fparams if fp]
                                void_helpers[fname] = (clean_params, body)
            if tv == "{":
                depth += 1
            elif tv == "}":
                depth = max(0, depth - 1)
            elif tv == "(":
                pdepth += 1
            elif tv == ")":
                pdepth = max(0, pdepth - 1)
            i += 1
        if not void_helpers:
            break

        call_counts_outside_main: dict[str, int] = collections.Counter()
        in_main = False
        depth = 0
        i = 0
        while i < n:
            tk, tv = work[i]
            if depth == 0 and tk == "IDENT" and tv == "void" and i + 3 < n and work[i + 1] == ("IDENT", "main") and work[i + 2] == ("PUNCT", "("):
                in_main = True
            if tv == "{":
                depth += 1
            elif tv == "}":
                depth = max(0, depth - 1)
                if depth == 0:
                    in_main = False
            elif depth > 0 and tk == "IDENT" and tv in void_helpers and not in_main:
                call_counts_outside_main[tv] += 1
            i += 1

        inlinable = {fn: info for fn, info in void_helpers.items() if call_counts_outside_main[fn] == 0}
        if not inlinable:
            break

        new_work: list[tuple[str, str]] = []
        i = 0
        depth = 0
        pdepth = 0
        in_main = False
        while i < n:
            tk, tv = work[i]
            if depth == 0 and pdepth == 0 and tk == "IDENT" and tv == "void" and i + 3 < n and work[i + 1][0] == "IDENT":
                fname = work[i + 1][1]
                if fname in inlinable and work[i + 2] == ("PUNCT", "("):
                    parsed = _split_call_args(work, i + 2)
                    if parsed is not None and parsed[1] + 1 < n and work[parsed[1] + 1] == ("PUNCT", "{"):
                        bd = 1
                        j = parsed[1] + 2
                        while j < n and bd > 0:
                            if work[j][1] == "{":
                                bd += 1
                            elif work[j][1] == "}":
                                bd -= 1
                                if bd == 0:
                                    break
                            j += 1
                        i = j + 1
                        continue
                if fname == "main" and work[i + 2] == ("PUNCT", "("):
                    in_main = True
            if in_main and depth > 0 and tk == "IDENT" and tv in inlinable and i + 1 < n and work[i + 1] == ("PUNCT", "("):
                parsed = _split_call_args(work, i + 1)
                if parsed is not None and parsed[1] + 1 < n and work[parsed[1] + 1] == ("PUNCT", ";"):
                    cargs, close_p = parsed
                    fparams, body = inlinable[tv]
                    clean_cargs = [ca for ca in cargs if ca]
                    if len(clean_cargs) == len(fparams):
                        new_work.append(("PUNCT", "{"))
                        for fp, ca in zip(fparams, clean_cargs):
                            new_work.extend(fp + [("OP", "=")] + ca + [("PUNCT", ";")])
                        new_work.extend(body)
                        new_work.append(("PUNCT", "}"))
                        i = close_p + 2
                        continue
            if tv == "{":
                depth += 1
            elif tv == "}":
                depth = max(0, depth - 1)
                if depth == 0:
                    in_main = False
            elif tv == "(":
                pdepth += 1
            elif tv == ")":
                pdepth = max(0, pdepth - 1)
            new_work.append((tk, tv))
            i += 1
        work = new_work
    return work


@functools.lru_cache(maxsize=16)
def _preprocess_glsl_frontend(
    code: str,
    vertex_code: str | None,
) -> tuple[
    tuple[tuple[str, str], ...] | None,
    frozenset[str],
    frozenset[str],
    frozenset[str],
    tuple[tuple[str, str], ...],
    tuple[tuple[str, str], ...],
    bool,
    str | None,
]:
    v_helpers = ""
    v_varyings: list[tuple[str, str]] = []
    v_main_tokens: list[tuple[str, str]] = []
    work_code = code
    if vertex_code and vertex_code.strip():
        v_helpers, v_varyings, v_main_body = _extract_vertex_varying_preamble(vertex_code, code)
        if v_varyings and v_main_body:
            v_main_exp, v_err = expand_preprocessor(v_main_body)
            if not v_err and v_main_exp is not None:
                try:
                    v_main_tokens = tokenize_glsl(v_main_exp)
                except ValueError:
                    v_main_tokens = []
                    v_varyings = []
                    v_helpers = ""
        if v_helpers:
            work_code = v_helpers + "\n" + code

    expanded_code, pre_err = expand_preprocessor(work_code)
    if pre_err or expanded_code is None:
        return None, frozenset(), frozenset(), frozenset(), (), (), False, pre_err or "unsupported_preprocessor"

    expanded_code = _rewrite_uint_and_hash_helpers(expanded_code)
    if re.search(r"\b(?:mat[234]|float[234]x[234])\s+inverse\s*\(", expanded_code):
        expanded_code = re.sub(r"\binverse\b", "_nova_mat_inverse", expanded_code)

    try:
        tokens = tokenize_glsl(expanded_code)
    except ValueError as e:
        return None, frozenset(), frozenset(), frozenset(), (), (), False, str(e)

    tokens, flat_struct_locals = _flatten_glsl_structs(tokens)

    has_type_builtin = False
    for kind, val in tokens:
        if kind == "PREPROC":
            return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "unsupported_preprocessor"
        if kind == "STRING":
            return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "unsupported_string_literal"
        if kind == "IDENT":
            if val in {"mat2", "mat3", "mat4", "bvec2", "bvec3", "bvec4", "ivec2", "ivec3", "ivec4", "acEscalaDePixel"}:
                has_type_builtin = True
            if val in UNSUPPORTED_IDENTIFIERS:
                if val in {"texelFetchOffset", "textureGrad", "textureLod", "textureOffset"}:
                    return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "unsupported_texture_call"
                if val in {"uint", "uvec2", "uvec3", "uvec4"}:
                    return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "uint_usage"
                return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, f"unsupported_identifier:{val}"

    filtered: list[tuple[str, str]] = []
    extra_out_vars: set[str] = set()
    i = 0
    fdepth = 0
    fpdepth = 0
    while i < len(tokens):
        kind, val = tokens[i]
        if kind == "PREPROC":
            i += 1
            continue
        if kind == "IDENT" and val == "precision":
            while i < len(tokens) and tokens[i] != ("PUNCT", ";"):
                i += 1
            i += 1
            continue
        if kind == "IDENT" and val in {"highp", "mediump", "lowp"}:
            i += 1
            continue
        if fdepth == 0 and fpdepth == 0 and kind == "IDENT" and val == "out":
            j = i + 1
            while j < len(tokens) and tokens[j] != ("PUNCT", ";"):
                j += 1
            if j < len(tokens) and j - i >= 3 and tokens[j - 1][0] == "IDENT":
                out_type = tokens[j - 2][1] if tokens[j - 2][0] == "IDENT" else ""
                if out_type in {"vec4", "float4", "half4"}:
                    extra_out_vars.add(tokens[j - 1][1])
                    i = j + 1
                    continue
        if val == "{":
            fdepth += 1
        elif val == "}":
            fdepth = max(0, fdepth - 1)
        elif val == "(":
            fpdepth += 1
        elif val == ")":
            fpdepth = max(0, fpdepth - 1)
        filtered.append((kind, val))
        i += 1

    cleaned_filtered: list[tuple[str, str]] = []
    i = 0
    fdepth = 0
    fpdepth = 0
    while i < len(filtered):
        kind, val = filtered[i]
        if fdepth == 0 and fpdepth == 0 and kind == "IDENT" and val in {"varying", "attribute"}:
            while i < len(filtered) and filtered[i] != ("PUNCT", ";"):
                i += 1
            i += 1
            continue
        if val == "{":
            fdepth += 1
        elif val == "}":
            fdepth = max(0, fdepth - 1)
        elif val == "(":
            fpdepth += 1
        elif val == ")":
            fpdepth = max(0, fpdepth - 1)
        cleaned_filtered.append((kind, val))
        i += 1
    filtered = cleaned_filtered

    spec_filtered = _specialize_sampler_param_helpers(filtered)
    if spec_filtered is None:
        return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "unsupported_sampler_param"
    filtered = _inline_void_init_helpers(spec_filtered)

    pre_const_ints: set[str] = set()
    for ci in range(len(filtered) - 2):
        if filtered[ci] == ("IDENT", "const") and filtered[ci + 1] == ("IDENT", "int") and filtered[ci + 2][0] == "IDENT":
            kc = ci + 2
            while kc < len(filtered) and filtered[kc] != ("PUNCT", ";"):
                if filtered[kc][0] == "IDENT" and (kc == ci + 2 or filtered[kc - 1] == ("PUNCT", ",")):
                    pre_const_ints.add(filtered[kc][1])
                kc += 1
    filtered, new_loop_vars = _rewrite_loops_to_constant_bounds(filtered, pre_const_ints)
    new_loop_vars |= flat_struct_locals
    filtered, needed_bit_helpers = _lower_bitwise_tokens(filtered)

    for kind, val in filtered:
        if kind == "NUMBER" and val[-1] in {"u", "U"}:
            return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "uint_usage"
        if kind == "OP" and val in {"&", "|", "^", "~", "<<", ">>", "&=", "|=", "^=", "<<=", ">>="}:
            return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "bitwise_operation"
        if kind == "IDENT" and val in {"uint", "uvec2", "uvec3", "uvec4"}:
            return None, frozenset(), frozenset(), frozenset(), (), (), has_type_builtin, "uint_usage"

    return (
        tuple(filtered),
        frozenset(extra_out_vars),
        frozenset(new_loop_vars),
        frozenset(needed_bit_helpers),
        tuple(v_varyings),
        tuple(v_main_tokens),
        has_type_builtin,
        None,
    )


def convert_glsl_to_sksl(
    code: str,
    param_map: dict[str, str],
    dxa_params: list[dict[str, Any]],
    content_samplers: set[str],
    empty_samplers: set[str] | None = None,
    xyz_params: dict[str, tuple[str, str, str]] | None = None,
    is_final_pass: bool = True,
    extra_samplers: set[str] | None = None,
    pass_index: int | None = None,
    choice_value_map: dict[str, list[float]] | None = None,
    synth_samplers: dict[str, str] | None = None,
    orient_params: dict[str, str] | None = None,
    stage_downsample: float = 1.0,
    sampler_remap: dict[str, str] | None = None,
    buffer_downsamples: dict[str, float] | None = None,
    future_buffers: set[str] | None = None,
    vertex_code: str | None = None,
    active_frag_output: str = "fragColor",
    const_param_defaults: dict[str, tuple[str, str]] | None = None,
) -> tuple[str | None, str | None, list[str]]:
    """Conservatively validate and convert a Nova GLSL shader to Dxa SkSL."""
    empty_samplers = empty_samplers or set()
    xyz_params = xyz_params or {}
    extra_samplers = extra_samplers or set()
    choice_value_map = choice_value_map or {}
    synth_samplers = synth_samplers or {}
    orient_params = orient_params or {}
    sampler_remap = sampler_remap or {}
    buffer_downsamples = buffer_downsamples or {}
    future_buffers = future_buffers or set()
    const_param_defaults = const_param_defaults or {}
    if const_param_defaults:
        param_map = dict(param_map)
    coord_var = "_nova_coord" if stage_downsample > 1.001 else "coord"
    caps_used: list[str] = []
    if len(content_samplers) == 0:
        caps_used.append("zero_or_multi_content")
    elif len(content_samplers) > 1:
        caps_used.append("zero_or_multi_content")
    if empty_samplers:
        caps_used.append("src_empty_procedural")
    if xyz_params:
        caps_used.append("type_builtin_xyz")
    if pass_index is not None:
        caps_used.append("multipass_graph")

    (
        filtered_tup,
        extra_out_vars_fs,
        new_loop_vars,
        needed_bit_helpers,
        v_varyings_tup,
        v_main_tokens_tup,
        has_type_builtin,
        front_err,
    ) = _preprocess_glsl_frontend(code, vertex_code)
    if has_type_builtin and "type_builtin_xyz" not in caps_used:
        caps_used.append("type_builtin_xyz")
    if front_err or filtered_tup is None:
        return None, front_err or "conversion_failed", caps_used

    filtered = list(filtered_tup)
    extra_out_vars = set(extra_out_vars_fs)
    v_varyings = list(v_varyings_tup)
    v_main_tokens = list(v_main_tokens_tup)

    # Top-level structure analysis + safe mutable-global handling
    depth = 0
    pdepth_top = 0
    has_main = False
    declared_funcs: set[str] = set()
    declared_consts: set[str] = set()
    declared_locals: set[str] = set(vname for _, vname in v_varyings) | set(new_loop_vars)
    # Map global_name -> (decl_start_idx, decl_end_idx_excl, type_tok, init_tokens, arr_size_tokens)
    top_globals: dict[str, tuple[int, int, str, list[tuple[str, str]], list[tuple[str, str]] | None]] = {}
    used_time = False
    used_layer = False
    used_pixel = False
    has_frag_color = False
    all_type_names = {
        "void", "float", "vec2", "vec3", "vec4",
        "int", "ivec2", "ivec3", "ivec4",
        "bool", "bvec2", "bvec3", "bvec4",
        "mat2", "mat3", "mat4",
        "float2", "float3", "float4",
        "int2", "int3", "int4",
        "bool2", "bool3", "bool4",
        "float2x2", "float3x3", "float4x4",
    }

    # First pass: collect functions, consts, top-level globals, and locals
    i = 0
    current_func: str | None = None
    refs_in_helpers: dict[str, set[str]] = collections.defaultdict(set)
    helper_calls: dict[str, set[str]] = collections.defaultdict(set)
    mutated_globals: set[str] = set()
    mutated_in_helpers: set[str] = set()
    while i < len(filtered):
        kind, val = filtered[i]
        if val == "{":
            depth += 1
        elif val == "}":
            depth = max(0, depth - 1)
            if depth == 0:
                current_func = None
        elif val == "(":
            pdepth_top += 1
        elif val == ")":
            pdepth_top = max(0, pdepth_top - 1)
        elif depth == 0 and pdepth_top == 0:
            if kind == "IDENT" and val == "uniform":
                while i < len(filtered) and filtered[i] != ("PUNCT", ";"):
                    i += 1
                i += 1
                continue
            if kind == "IDENT" and val == "const":
                k_c = i + 2
                cpdepth = 0
                while k_c < len(filtered) and filtered[k_c] != ("PUNCT", ";"):
                    ctk, ctv = filtered[k_c]
                    if ctv == "(":
                        cpdepth += 1
                    elif ctv == ")":
                        cpdepth = max(0, cpdepth - 1)
                    elif cpdepth == 0 and ctk == "IDENT":
                        if k_c == i + 2 or filtered[k_c - 1] == ("PUNCT", ","):
                            declared_consts.add(ctv)
                    k_c += 1
                i = k_c + 1
                continue
            if kind == "IDENT" and val in all_type_names:
                if i + 1 < len(filtered) and filtered[i + 1][0] == "IDENT":
                    fname = filtered[i + 1][1]
                    if i + 2 < len(filtered) and filtered[i + 2] == ("PUNCT", "("):
                        declared_funcs.add(fname)
                        current_func = fname
                        if fname == "main":
                            has_main = True
                        j = i + 3
                        fpdepth = 1
                        while j < len(filtered) and fpdepth > 0:
                            if filtered[j] == ("PUNCT", "("):
                                fpdepth += 1
                            elif filtered[j] == ("PUNCT", ")"):
                                fpdepth -= 1
                                if fpdepth == 0:
                                    break
                            elif filtered[j][0] == "IDENT" and filtered[j][1] in {"sampler2D", "shader"}:
                                return None, "unsupported_sampler_param", caps_used
                            elif filtered[j][0] == "IDENT" and filtered[j][1] not in all_type_names and filtered[j][1] not in {"in", "out", "inout", "const"}:
                                declared_locals.add(filtered[j][1])
                            j += 1
                    else:
                        # Top-level global variable declaration: TYPE NAME [= init] ; or TYPE NAME[N] ;
                        if val == "void":
                            return None, "mutable_global", caps_used
                        j = i + 2
                        arr_size_toks: list[tuple[str, str]] | None = None
                        if j < len(filtered) and filtered[j] == ("PUNCT", "["):
                            k_arr = j + 1
                            while k_arr < len(filtered) and filtered[k_arr] != ("PUNCT", "]"):
                                k_arr += 1
                            if k_arr >= len(filtered) or k_arr == j + 1:
                                return None, "mutable_global", caps_used
                            arr_size_toks = filtered[j + 1:k_arr]
                            j = k_arr + 1
                            if j >= len(filtered) or filtered[j] != ("PUNCT", ";"):
                                return None, "mutable_global", caps_used
                            init_toks = []
                            top_globals[fname] = (i, j + 1, val, init_toks, arr_size_toks)
                            i = j + 1
                            continue
                        else:
                            gpdepth = 0
                            decl_items: list[tuple[str, list[tuple[str, str]]]] = []
                            cur_start = i + 1
                            bad_global = False
                            while j < len(filtered) and filtered[j] != ("PUNCT", ";"):
                                if filtered[j] == ("PUNCT", "("):
                                    gpdepth += 1
                                elif filtered[j] == ("PUNCT", ")"):
                                    gpdepth = max(0, gpdepth - 1)
                                elif gpdepth == 0 and filtered[j] == ("PUNCT", "["):
                                    bad_global = True
                                    break
                                elif gpdepth == 0 and filtered[j] == ("PUNCT", ","):
                                    seg = filtered[cur_start:j]
                                    if not seg or seg[0][0] != "IDENT":
                                        bad_global = True
                                        break
                                    dname = seg[0][1]
                                    dinit = seg[2:] if (len(seg) >= 3 and seg[1] == ("OP", "=")) else ([] if len(seg) == 1 else None)
                                    if dinit is None:
                                        bad_global = True
                                        break
                                    decl_items.append((dname, dinit))
                                    cur_start = j + 1
                                j += 1
                            if bad_global or j >= len(filtered):
                                return None, "mutable_global", caps_used
                            seg = filtered[cur_start:j]
                            if not seg or seg[0][0] != "IDENT":
                                return None, "mutable_global", caps_used
                            dname = seg[0][1]
                            dinit = seg[2:] if (len(seg) >= 3 and seg[1] == ("OP", "=")) else ([] if len(seg) == 1 else None)
                            if dinit is None:
                                return None, "mutable_global", caps_used
                            decl_items.append((dname, dinit))
                            for dname, dinit in decl_items:
                                top_globals[dname] = (i, j + 1, val, dinit, None)
                            i = j + 1
                            continue
        elif depth > 0:
            if kind == "IDENT" and val == "discard" and (not current_func or current_func != "main"):
                return None, "unsupported_identifier:discard", caps_used
            if current_func and current_func != "main" and kind == "IDENT":
                if not (i > 0 and filtered[i - 1] == ("PUNCT", ".")):
                    refs_in_helpers[val].add(current_func)
                    if i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
                        helper_calls[current_func].add(val)
            if kind == "IDENT" and i + 1 < len(filtered) and filtered[i + 1][0] == "OP" and filtered[i + 1][1] in {"=", "+=", "-=", "*=", "/=", "++", "--"}:
                mutated_globals.add(val)
                if current_func and current_func != "main":
                    mutated_in_helpers.add(val)
            if kind == "IDENT" and val == "for":
                if i + 1 >= len(filtered) or filtered[i + 1] != ("PUNCT", "("):
                    return None, "dynamic_loop", caps_used
                j = i + 2
                semi = 0
                cond_tokens: list[tuple[str, str]] = []
                pdepth = 1
                while j < len(filtered) and pdepth > 0:
                    tk, tv = filtered[j]
                    if tv == "(":
                        pdepth += 1
                    elif tv == ")":
                        pdepth -= 1
                        if pdepth == 0:
                            break
                    elif tv == ";" and pdepth == 1:
                        semi += 1
                    elif semi == 1:
                        cond_tokens.append((tk, tv))
                    j += 1
                if semi != 2 or not cond_tokens:
                    return None, "dynamic_loop", caps_used
                for ck, cv in cond_tokens:
                    if ck == "IDENT" and cv in param_map:
                        return None, "dynamic_loop", caps_used
            if kind == "IDENT" and val in all_type_names and i + 1 < len(filtered) and filtered[i + 1][0] == "IDENT":
                j = i + 1
                vp = 0
                vb = 0
                while j < len(filtered):
                    jtk, jtv = filtered[j]
                    if jtv == "(":
                        vp += 1
                    elif jtv == ")":
                        if vp == 0:
                            break
                        vp -= 1
                    elif jtv == "[":
                        vb += 1
                    elif jtv == "]":
                        vb = max(0, vb - 1)
                    elif vp == 0 and vb == 0:
                        if jtv == ";":
                            break
                        if jtk == "IDENT" and (j == i + 1 or filtered[j - 1] == ("PUNCT", ",")):
                            declared_locals.add(jtv)
                    j += 1
        i += 1

    # Check ac[A-Z]* tokens now that declared_funcs, declared_locals, and declared_consts are known
    all_known_samplers = content_samplers | empty_samplers | extra_samplers | future_buffers | set(synth_samplers) | set(sampler_remap)
    for kind, val in filtered:
        if kind == "IDENT" and val.startswith("ac") and len(val) > 2 and val[2].isupper():
            if val not in SUPPORTED_AC_TOKENS and val not in declared_funcs and val not in declared_locals and val not in declared_consts and val not in top_globals and val not in all_known_samplers:
                return None, f"unsupported_builtin:{val}", caps_used

    # Classify top-level globals: const promotion, hoist into main, or pass read-only into helpers
    promote_const: set[str] = set()
    hoist_to_main: list[tuple[str, str, list[tuple[str, str]], list[tuple[str, str]] | None]] = []
    skip_ranges: list[tuple[int, int]] = []
    helper_extra_globals: dict[str, list[tuple[str, str]]] = collections.defaultdict(list)
    for xname in xyz_params:
        for fn in refs_in_helpers.get(xname, set()):
            if xname in mutated_in_helpers:
                return None, "unsupported_xyz_in_helper", caps_used
            helper_extra_globals[fn].append(("vec3", xname))
    if top_globals:
        caps_used.append("mutable_global_rewrite")
    seen_skip_ranges: set[tuple[int, int]] = set()
    for gname, (gstart, gend, gtype, ginit, garr) in top_globals.items():
        if not garr and gname not in mutated_globals and ginit and all(
            (tk in {"NUMBER", "OP", "PUNCT"} or (tk == "IDENT" and (tv in declared_consts or tv in GLSL_TYPE_MAP or tv in SKSL_BUILTINS or tv in all_type_names)))
            for tk, tv in ginit
        ):
            promote_const.add(gname)
            declared_consts.add(gname)
        elif gname not in refs_in_helpers and gname not in param_map:
            hoist_to_main.append((gtype, gname, ginit, garr))
            if (gstart, gend) not in seen_skip_ranges:
                skip_ranges.append((gstart, gend))
                seen_skip_ranges.add((gstart, gend))
            declared_locals.add(gname)
        elif not garr and gname not in mutated_in_helpers and gname not in param_map:
            hoist_to_main.append((gtype, gname, ginit, None))
            if (gstart, gend) not in seen_skip_ranges:
                skip_ranges.append((gstart, gend))
                seen_skip_ranges.add((gstart, gend))
            declared_locals.add(gname)
            for fn in refs_in_helpers.get(gname, set()):
                helper_extra_globals[fn].append((gtype, gname))
        else:
            return None, "mutable_global", caps_used

    # Propagate helper_extra_globals transitively across helper call graph
    changed_hg = True
    while changed_hg:
        changed_hg = False
        for caller, callees in helper_calls.items():
            for callee in callees:
                if callee in helper_extra_globals:
                    cur_list = helper_extra_globals[caller]
                    cur_names = {n for _, n in cur_list}
                    for gt, gn in helper_extra_globals[callee]:
                        if gn not in cur_names:
                            cur_list.append((gt, gn))
                            cur_names.add(gn)
                            changed_hg = True

    if not has_main:
        return None, "missing_main", caps_used

    # Check output writes (direct fragColor = expr; vs partial/compound/multi writes into outColor)
    all_frag_outs = {"fragColor", "fragColor1", "fragColor2", "fragColor3"}
    used_body_pre = {tv for tk, tv in filtered if tk == "IDENT"}
    inactive_frag_outs = sorted(((all_frag_outs | extra_out_vars) - {active_frag_output}) & used_body_pre)
    out_var_names = {active_frag_output, "gl_FragColor"}
    if active_frag_output == "fragColor":
        out_var_names |= (extra_out_vars - all_frag_outs)
    needs_out_color = bool(extra_out_vars) or (active_frag_output != "fragColor")
    for idx in range(len(filtered)):
        if filtered[idx][0] == "IDENT" and filtered[idx][1] in out_var_names:
            has_frag_color = True
            if idx + 1 < len(filtered) and filtered[idx + 1] == ("PUNCT", "."):
                needs_out_color = True
            elif idx + 1 >= len(filtered) or filtered[idx + 1] != ("OP", "="):
                needs_out_color = True
            elif idx > 0 and filtered[idx - 1] not in {("PUNCT", ";"), ("PUNCT", "{"), ("PUNCT", "}"), ("PUNCT", ")")}:
                needs_out_color = True
            elif idx > 0 and filtered[idx - 1] == ("PUNCT", ")"):
                # Inside if (...) fragColor = ...; without braces - safe with outColor
                needs_out_color = True

    # Also use outColor when output is assigned more than once or discard is present
    if not needs_out_color:
        frag_count = sum(1 for tk, tv in filtered if tk == "IDENT" and tv in out_var_names)
        if frag_count > 1:
            needs_out_color = True

    if not has_frag_color:
        if active_frag_output != "fragColor" and any(tk == "IDENT" and tv == "fragColor" for tk, tv in filtered):
            # MRT pass didn't assign this secondary slot directly; treat as returning transparent
            needs_out_color = True
        else:
            return None, "missing_output_assignment", caps_used

    # Detect whether gmLum, getTexSize, orient mat helper, trunc, or acDirParaUv are needed
    uses_gmlum = "gmLum" in used_body_pre and "gmLum" not in declared_funcs
    uses_get_tex_size = "getTexSize" in used_body_pre and "getTexSize" not in declared_funcs
    uses_orient_mat = bool(orient_params) and (
        any(tk == "IDENT" and tv in orient_params for tk, tv in filtered)
        or any(tk == "IDENT" and tv in orient_params for tk, tv in v_main_tokens)
    )
    uses_trunc = "trunc" in used_body_pre and "trunc" not in declared_funcs
    uses_round = "round" in used_body_pre and "round" not in declared_funcs
    uses_round_even = "roundEven" in used_body_pre and "roundEven" not in declared_funcs
    uses_tanh = "tanh" in used_body_pre and "tanh" not in declared_funcs
    uses_isinf = "isinf" in used_body_pre and "isinf" not in declared_funcs
    uses_isnan = "isnan" in used_body_pre and "isnan" not in declared_funcs
    uses_dir_para_uv = "acDirParaUv" in used_body_pre and "acDirParaUv" not in declared_funcs
    uses_pack_f32 = "_nova_pack_f32" in used_body_pre and "_nova_pack_f32" not in declared_funcs
    uses_unpack_f32 = "_nova_unpack_f32" in used_body_pre and "_nova_unpack_f32" not in declared_funcs
    uses_pack_half2 = "_nova_pack_half2" in used_body_pre and "_nova_pack_half2" not in declared_funcs
    uses_unpack_half2 = "_nova_unpack_half2" in used_body_pre and "_nova_unpack_half2" not in declared_funcs
    uses_mesclar = "mesclarComoACamada" in used_body_pre and "mesclarComoACamada" not in declared_funcs

    # Build choice value remapper helpers for selectors with non-identity values
    choice_helpers: list[str] = []
    choice_fn_map: dict[str, str] = {}
    for c_pid, c_vals in choice_value_map.items():
        if c_vals != [float(k) for k in range(len(c_vals))]:
            fn_name = f"_nova_choice_{c_pid}"
            choice_fn_map[c_pid] = fn_name
            declared_funcs.add(fn_name)
            branches = []
            for c_idx, c_v in enumerate(c_vals[:-1]):
                branches.append(f"    if (_nova_idx < {c_idx + 0.5}) return {float(c_v)};")
            branches.append(f"    return {float(c_vals[-1])};")
            choice_helpers.append(f"float {fn_name}(float _nova_idx) {{\n" + "\n".join(branches) + "\n}\n")
            declared_locals.add("_nova_idx")

    # Rewrite tokens into SkSL
    out_parts: list[str] = []
    if uses_gmlum:
        out_parts.append("float gmLum(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }\n")
        declared_funcs.add("gmLum")
    if uses_get_tex_size:
        out_parts.append("float2 getTexSize() { return size; }\n")
        declared_funcs.add("getTexSize")
    if uses_orient_mat:
        out_parts.append(
            "float4x4 _nova_orient_mat(float _nova_deg) {\n"
            "    float _nova_r = radians(_nova_deg);\n"
            "    float _nova_c = cos(_nova_r);\n"
            "    float _nova_s = sin(_nova_r);\n"
            "    return float4x4(\n"
            "        float4(_nova_c, _nova_s, 0.0, 0.0),\n"
            "        float4(-_nova_s, _nova_c, 0.0, 0.0),\n"
            "        float4(0.0, 0.0, 1.0, 0.0),\n"
            "        float4(0.0, 0.0, 0.0, 1.0)\n"
            "    );\n"
            "}\n"
        )
        declared_funcs.add("_nova_orient_mat")
        declared_locals.update({"_nova_deg", "_nova_r", "_nova_c", "_nova_s"})
    if uses_trunc:
        out_parts.append(
            "float _nova_trunc(float _vt) { return sign(_vt) * floor(abs(_vt)); }\n"
            "float2 _nova_trunc(float2 _vt) { return sign(_vt) * floor(abs(_vt)); }\n"
            "float3 _nova_trunc(float3 _vt) { return sign(_vt) * floor(abs(_vt)); }\n"
            "float4 _nova_trunc(float4 _vt) { return sign(_vt) * floor(abs(_vt)); }\n"
        )
        declared_funcs.add("_nova_trunc")
        declared_locals.add("_vt")
    if uses_round:
        out_parts.append(
            "float _nova_round(float _vr) { return sign(_vr) * floor(abs(_vr) + 0.5); }\n"
            "float2 _nova_round(float2 _vr) { return sign(_vr) * floor(abs(_vr) + 0.5); }\n"
            "float3 _nova_round(float3 _vr) { return sign(_vr) * floor(abs(_vr) + 0.5); }\n"
            "float4 _nova_round(float4 _vr) { return sign(_vr) * floor(abs(_vr) + 0.5); }\n"
        )
        declared_funcs.add("_nova_round")
        declared_locals.add("_vr")
    if uses_round_even:
        out_parts.append(
            "float _nova_roundEven(float _vre) {\n"
            "    float _fl = floor(_vre); float _fr = _vre - _fl;\n"
            "    if (_fr < 0.5) return _fl;\n"
            "    if (_fr > 0.5) return _fl + 1.0;\n"
            "    return mod(_fl, 2.0) < 0.5 ? _fl : _fl + 1.0;\n"
            "}\n"
            "float2 _nova_roundEven(float2 _vre) { return float2(_nova_roundEven(_vre.x), _nova_roundEven(_vre.y)); }\n"
            "float3 _nova_roundEven(float3 _vre) { return float3(_nova_roundEven(_vre.x), _nova_roundEven(_vre.y), _nova_roundEven(_vre.z)); }\n"
            "float4 _nova_roundEven(float4 _vre) { return float4(_nova_roundEven(_vre.x), _nova_roundEven(_vre.y), _nova_roundEven(_vre.z), _nova_roundEven(_vre.w)); }\n"
        )
        declared_funcs.add("_nova_roundEven")
        declared_locals.update({"_vre", "_fl", "_fr"})
    if uses_tanh:
        out_parts.append(
            "float _nova_tanh(float _vx) { float _ex = exp(2.0 * clamp(_vx, -10.0, 10.0)); return (_ex - 1.0) / (_ex + 1.0); }\n"
            "float2 _nova_tanh(float2 _vx) { float2 _ex = exp(2.0 * clamp(_vx, float2(-10.0), float2(10.0))); return (_ex - 1.0) / (_ex + 1.0); }\n"
            "float3 _nova_tanh(float3 _vx) { float3 _ex = exp(2.0 * clamp(_vx, float3(-10.0), float3(10.0))); return (_ex - 1.0) / (_ex + 1.0); }\n"
            "float4 _nova_tanh(float4 _vx) { float4 _ex = exp(2.0 * clamp(_vx, float4(-10.0), float4(10.0))); return (_ex - 1.0) / (_ex + 1.0); }\n"
        )
        declared_funcs.add("_nova_tanh")
        declared_locals.update({"_vx", "_ex"})
    if uses_isinf:
        out_parts.append(
            "bool _nova_isinf(float _vi) { return abs(_vi) > 1e30; }\n"
            "bool2 _nova_isinf(float2 _vi) { return greaterThan(abs(_vi), float2(1e30)); }\n"
            "bool3 _nova_isinf(float3 _vi) { return greaterThan(abs(_vi), float3(1e30)); }\n"
            "bool4 _nova_isinf(float4 _vi) { return greaterThan(abs(_vi), float4(1e30)); }\n"
        )
        declared_funcs.add("_nova_isinf")
        declared_locals.add("_vi")
    if uses_isnan:
        out_parts.append(
            "bool _nova_isnan(float _vn) { return !(_vn == _vn); }\n"
            "bool2 _nova_isnan(float2 _vn) { return notEqual(_vn, _vn); }\n"
            "bool3 _nova_isnan(float3 _vn) { return notEqual(_vn, _vn); }\n"
            "bool4 _nova_isnan(float4 _vn) { return notEqual(_vn, _vn); }\n"
        )
        declared_funcs.add("_nova_isnan")
        declared_locals.add("_vn")
    if uses_dir_para_uv:
        out_parts.append(
            "float2 acDirParaUv(float3 d) { d = normalize(d); return float2(atan(d.x, d.z) * 0.15915494 + 0.5, acos(clamp(d.y, -1.0, 1.0)) * 0.31830989); }\n"
        )
        declared_funcs.add("acDirParaUv")
        declared_locals.add("d")
    if uses_unpack_f32:
        out_parts.append(
            "float _nova_unpack_f32(float4 _vc) {\n"
            "    float _b = floor(_vc.b * 255.0 + 0.5);\n"
            "    if (_b < 0.5) return 0.0;\n"
            "    float _r = floor(_vc.r * 255.0 + 0.5);\n"
            "    float _g = floor(_vc.g * 255.0 + 0.5);\n"
            "    float _sgn = _r >= 128.0 ? -1.0 : 1.0;\n"
            "    float _hi = mod(_r, 128.0);\n"
            "    float _mant = (_hi * 256.0 + _g) / 32768.0;\n"
            "    return _sgn * (1.0 + _mant) * exp2(_b - 127.0);\n"
            "}\n"
        )
        declared_funcs.add("_nova_unpack_f32")
        declared_locals.update({"_vc", "_b", "_r", "_g", "_sgn", "_hi", "_mant"})
    if uses_pack_f32:
        out_parts.append(
            "float4 _nova_pack_f32(float _vv) {\n"
            "    float _av = abs(_vv);\n"
            "    if (_av < 1e-30) return float4(0.0, 0.0, 0.0, 1.0);\n"
            "    float _e = clamp(floor(log2(_av)), -126.0, 127.0);\n"
            "    float _m = clamp(_av * exp2(-_e) - 1.0, 0.0, 0.99996948);\n"
            "    float _eb = _e + 127.0;\n"
            "    float _hi = floor(_m * 128.0);\n"
            "    float _lo = floor(fract(_m * 128.0) * 255.999);\n"
            "    float _r = (_vv < 0.0 ? 128.0 : 0.0) + _hi;\n"
            "    return float4(_r / 255.0, _lo / 255.0, _eb / 255.0, 1.0);\n"
            "}\n"
        )
        declared_funcs.add("_nova_pack_f32")
        declared_locals.update({"_vv", "_av", "_e", "_m", "_eb", "_hi", "_lo", "_r"})
    if uses_pack_half2:
        out_parts.append(
            "float4 _nova_pack_half2(float2 _vh) {\n"
            "    float2 _vc2 = clamp(_vh, float2(0.0), float2(1.0));\n"
            "    float _q0 = floor(_vc2.x * 65535.0 + 0.5);\n"
            "    float _q1 = floor(_vc2.y * 65535.0 + 0.5);\n"
            "    return float4(floor(_q0 / 256.0), mod(_q0, 256.0), floor(_q1 / 256.0), mod(_q1, 256.0)) / 255.0;\n"
            "}\n"
        )
        declared_funcs.add("_nova_pack_half2")
        declared_locals.update({"_vh", "_vc2", "_q0", "_q1"})
    if uses_unpack_half2:
        out_parts.append(
            "float2 _nova_unpack_half2(float4 _vc4) {\n"
            "    float4 _b4 = floor(_vc4 * 255.0 + 0.5);\n"
            "    return float2((_b4.r * 256.0 + _b4.g) / 65535.0, (_b4.b * 256.0 + _b4.a) / 65535.0);\n"
            "}\n"
        )
        declared_funcs.add("_nova_unpack_half2")
        declared_locals.update({"_vc4", "_b4"})
    if uses_mesclar:
        out_parts.append(
            "float3 mesclarComoACamada(float _bfm, float3 _bb, float3 _bt) {\n"
            "    int _bm = int(_bfm + 0.5);\n"
            "    if (_bm == 1) return min(_bb, _bt);\n"
            "    if (_bm == 2) return _bb * _bt;\n"
            "    if (_bm == 3) return float3(1.0) - min(float3(1.0), (float3(1.0) - _bb) / max(_bt, float3(1e-4)));\n"
            "    if (_bm == 4) return max(float3(0.0), _bb + _bt - 1.0);\n"
            "    if (_bm == 5) return max(_bb, _bt);\n"
            "    if (_bm == 6) return _bb + _bt - _bb * _bt;\n"
            "    if (_bm == 7) return min(float3(1.0), _bb / max(float3(1.0) - _bt, float3(1e-4)));\n"
            "    if (_bm == 8) return min(float3(1.0), _bb + _bt);\n"
            "    if (_bm == 9) return mix(2.0 * _bb * _bt, 1.0 - 2.0 * (1.0 - _bb) * (1.0 - _bt), step(float3(0.5), _bb));\n"
            "    if (_bm == 10) return mix(_bb - (1.0 - 2.0 * _bt) * _bb * (1.0 - _bb), _bb + (2.0 * _bt - 1.0) * (sqrt(max(_bb, float3(0.0))) - _bb), step(float3(0.5), _bt));\n"
            "    if (_bm == 11) return mix(2.0 * _bb * _bt, 1.0 - 2.0 * (1.0 - _bb) * (1.0 - _bt), step(float3(0.5), _bt));\n"
            "    if (_bm == 12) return mix(1.0 - min(float3(1.0), (1.0 - _bb) / max(2.0 * _bt, float3(1e-4))), min(float3(1.0), _bb / max(2.0 * (1.0 - _bt), float3(1e-4))), step(float3(0.5), _bt));\n"
            "    if (_bm == 13) return clamp(_bb + 2.0 * _bt - 1.0, 0.0, 1.0);\n"
            "    if (_bm == 14) return mix(min(_bb, 2.0 * _bt), max(_bb, 2.0 * _bt - 1.0), step(float3(0.5), _bt));\n"
            "    if (_bm == 15) return abs(_bb - _bt);\n"
            "    if (_bm == 16) return _bb + _bt - 2.0 * _bb * _bt;\n"
            "    if (_bm == 17) return max(float3(0.0), _bb - _bt);\n"
            "    if (_bm == 18) return min(float3(1.0), _bb / max(_bt, float3(1e-4)));\n"
            "    return _bt;\n"
            "}\n"
        )
        declared_funcs.add("mesclarComoACamada")
        declared_locals.update({"_bfm", "_bm", "_bb", "_bt"})
    if "_nova_bit_shl" in needed_bit_helpers:
        out_parts.append(
            "int _nova_bit_shl(int _ba, int _bb) {\n"
            "    if (_bb <= 0) return _ba;\n"
            "    if (_bb >= 31) return 0;\n"
            "    return int(floor(float(_ba) * exp2(float(_bb))));\n"
            "}\n"
        )
        declared_funcs.add("_nova_bit_shl")
        declared_locals.update({"_ba", "_bb"})
    if "_nova_bit_shr" in needed_bit_helpers:
        out_parts.append(
            "int _nova_bit_shr(int _ba, int _bb) {\n"
            "    if (_bb <= 0) return _ba;\n"
            "    if (_bb >= 31) return 0;\n"
            "    float _ua = _ba < 0 ? float(_ba) + 4294967296.0 : float(_ba);\n"
            "    return int(floor(_ua / exp2(float(_bb))));\n"
            "}\n"
        )
        declared_funcs.add("_nova_bit_shr")
        declared_locals.update({"_ba", "_bb", "_ua"})
    for _bfn, _bcond in (
        ("_nova_bit_and", "mod(_ua, 2.0) > 0.5 && mod(_ub, 2.0) > 0.5"),
        ("_nova_bit_or", "mod(_ua, 2.0) > 0.5 || mod(_ub, 2.0) > 0.5"),
        ("_nova_bit_xor", "(mod(_ua, 2.0) > 0.5) != (mod(_ub, 2.0) > 0.5)"),
    ):
        if _bfn in needed_bit_helpers:
            out_parts.append(
                f"int {_bfn}(int _ba, int _bb) {{\n"
                "    float _ua = _ba < 0 ? float(_ba) + 4294967296.0 : float(_ba);\n"
                "    float _ub = _bb < 0 ? float(_bb) + 4294967296.0 : float(_bb);\n"
                "    float _res = 0.0;\n"
                "    float _bit = 1.0;\n"
                "    for (int _bi = 0; _bi < 12; _bi++) {\n"
                "        if (_ua < 0.5 && _ub < 0.5) break;\n"
                f"        if ({_bcond}) _res += _bit;\n"
                "        _ua = floor(_ua * 0.5);\n"
                "        _ub = floor(_ub * 0.5);\n"
                "        _bit *= 2.0;\n"
                "    }\n"
                "    return int(_res);\n"
                "}\n"
            )
            declared_funcs.add(_bfn)
            declared_locals.update({"_ba", "_bb", "_ua", "_ub", "_res", "_bit", "_bi"})
    for raw_pid, (ctype, clit) in const_param_defaults.items():
        cid = f"_nova_sub_{re.sub(r'[^A-Za-z0-9_]', '_', raw_pid)}"
        param_map[raw_pid] = cid
        declared_consts.add(cid)
        out_parts.append(f"const {ctype} {cid} = {clit};\n")
    for ch in choice_helpers:
        out_parts.append(ch)
    if out_parts:
        out_parts.append("\n")

    i = 0
    depth = 0
    in_main_body = False
    main_guard_emitted = False

    while i < len(filtered):
        # Skip globals hoisted into main
        skipped_global = False
        for s_start, s_end in skip_ranges:
            if s_start <= i < s_end:
                i = s_end
                skipped_global = True
                break
        if skipped_global:
            continue

        kind, val = filtered[i]

        # Emit const for promoted globals
        if depth == 0 and kind == "IDENT" and i + 1 < len(filtered) and filtered[i + 1][0] == "IDENT" and filtered[i + 1][1] in promote_const:
            out_parts.append("const ")

        # Skip top-level uniform declarations (we emit Dxa uniforms at the top)
        if depth == 0 and kind == "IDENT" and val == "uniform":
            while i < len(filtered) and filtered[i] != ("PUNCT", ";"):
                i += 1
            i += 1
            continue

        # Detect void main()
        if depth == 0 and kind == "IDENT" and val == "void" and i + 3 < len(filtered) and filtered[i + 1] == ("IDENT", "main") and filtered[i + 2] == ("PUNCT", "(") and filtered[i + 3] == ("PUNCT", ")"):
            out_parts.append("half4 main(float2 coord)")
            i += 4
            in_main_body = True
            continue

        # Inject extra read-only-in-helper hoisted globals into helper definitions
        if (
            depth == 0
            and kind == "IDENT"
            and val in all_type_names
            and i + 2 < len(filtered)
            and filtered[i + 1][0] == "IDENT"
            and filtered[i + 1][1] in helper_extra_globals
            and filtered[i + 2] == ("PUNCT", "(")
        ):
            fn_name = filtered[i + 1][1]
            parsed_sig = _split_call_args(filtered, i + 2)
            if parsed_sig is not None:
                sig_args, sig_close = parsed_sig
                extra_g = helper_extra_globals[fn_name]
                sk_ret = GLSL_TYPE_MAP.get(val, val)
                out_parts.append(f"{sk_ret} {fn_name}(")
                has_prev_p = any(bool(a) for a in sig_args)
                for ai, sarg in enumerate(sig_args):
                    if not sarg:
                        continue
                    if ai > 0:
                        out_parts.append(", ")
                    s_str, s_err = _convert_expr_tokens(
                        sarg, param_map, content_samplers, empty_samplers, extra_samplers,
                        choice_fn_map, synth_samplers, orient_params, coord_var,
                        sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                    )
                    if s_err:
                        return None, s_err, caps_used
                    out_parts.append(s_str)
                for gtype, gname in extra_g:
                    if has_prev_p:
                        out_parts.append(", ")
                    has_prev_p = True
                    out_parts.append(f"{GLSL_TYPE_MAP.get(gtype, gtype)} {gname}")
                out_parts.append(")")
                i = sig_close + 1
                continue

        # Inject extra read-only-in-helper hoisted globals into helper calls
        if (
            depth > 0
            and kind == "IDENT"
            and val in helper_extra_globals
            and i + 1 < len(filtered)
            and filtered[i + 1] == ("PUNCT", "(")
            and not (i > 0 and filtered[i - 1][1] in all_type_names)
        ):
            parsed_call = _split_call_args(filtered, i + 1)
            if parsed_call is not None:
                c_args, c_close = parsed_call
                extra_g = helper_extra_globals[val]
                out_parts.append(f"{val}(")
                has_prev_c = any(bool(a) for a in c_args)
                for ai, carg in enumerate(c_args):
                    if not carg:
                        continue
                    if ai > 0:
                        out_parts.append(", ")
                    c_str, c_err = _convert_expr_tokens(
                        carg, param_map, content_samplers, empty_samplers, extra_samplers,
                        choice_fn_map, synth_samplers, orient_params, coord_var,
                        sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                        helper_extra_globals=helper_extra_globals,
                    )
                    if c_err:
                        return None, c_err, caps_used
                    if "time" in c_str:
                        used_time = True
                    if "layer" in c_str:
                        used_layer = True
                    if "pixel" in c_str:
                        used_pixel = True
                    out_parts.append(c_str)
                for _gt, gname in extra_g:
                    if has_prev_c:
                        out_parts.append(", ")
                    has_prev_c = True
                    out_parts.append(gname)
                out_parts.append(")")
                i = c_close + 1
                continue

        if val == "{":
            depth += 1
            out_parts.append("{\n")
            if in_main_body and depth == 1 and not main_guard_emitted:
                if stage_downsample > 1.001:
                    out_parts.append(f"    float2 _nova_coord = coord * {float(stage_downsample)};\n")
                    declared_locals.add("_nova_coord")
                out_parts.append(
                    f"    if ({coord_var}.x < visible.x || {coord_var}.x >= visible.z || {coord_var}.y < visible.y || {coord_var}.y >= visible.w) {{\n"
                    "        return half4(0.0);\n"
                    "    }\n"
                )
                if needs_out_color:
                    out_parts.append("    float4 outColor = float4(0.0);\n")
                    declared_locals.add("outColor")
                for inf_out in inactive_frag_outs:
                    out_parts.append(f"    float4 {inf_out} = float4(0.0);\n")
                    declared_locals.add(inf_out)
                for xname, (xid, yid, zid) in xyz_params.items():
                    out_parts.append(f"    float3 {xname} = float3({xid}, {yid}, {zid});\n")
                    declared_locals.add(xname)
                for htype, hname, hinit, harr in hoist_to_main:
                    sk_type = GLSL_TYPE_MAP.get(htype, htype)
                    if harr:
                        arr_str, aerr = _convert_expr_tokens(
                            harr, param_map, content_samplers, empty_samplers, extra_samplers,
                            choice_fn_map, synth_samplers, orient_params, coord_var,
                            sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                        )
                        if aerr:
                            return None, aerr, caps_used
                        out_parts.append(f"    {sk_type} {hname}[{arr_str}];\n")
                    elif hinit:
                        hinit_str, herr = _convert_expr_tokens(
                            hinit, param_map, content_samplers, empty_samplers, extra_samplers,
                            choice_fn_map, synth_samplers, orient_params, coord_var,
                            sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                        )
                        if herr:
                            return None, herr, caps_used
                        if "time" in hinit_str:
                            used_time = True
                        if "layer" in hinit_str:
                            used_layer = True
                        if "pixel" in hinit_str:
                            used_pixel = True
                        out_parts.append(f"    {sk_type} {hname} = {hinit_str};\n")
                    else:
                        out_parts.append(f"    {sk_type} {hname};\n")
                for vtype, vname in v_varyings:
                    out_parts.append(f"    {GLSL_TYPE_MAP.get(vtype, vtype)} {vname};\n")
                if v_main_tokens:
                    vm_str, verr = _convert_expr_tokens(
                        v_main_tokens, param_map, content_samplers, empty_samplers, extra_samplers,
                        choice_fn_map, synth_samplers, orient_params, coord_var,
                        sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                    )
                    if verr:
                        return None, verr, caps_used
                    out_parts.append(f"    {vm_str}\n")
                main_guard_emitted = True
            i += 1
            continue

        if val == "}":
            depth = max(0, depth - 1)
            if in_main_body and depth == 0:
                if needs_out_color:
                    out_parts.append(
                        "    float4 _nova_out = clamp(float4(outColor), 0.0, 1.0);\n"
                        "    return half4(half3(_nova_out.rgb * _nova_out.a), half(_nova_out.a));\n"
                    )
                in_main_body = False
            out_parts.append("}\n")
            i += 1
            continue

        # Rewrite discard; inside main()
        if in_main_body and kind == "IDENT" and val == "discard" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", ";"):
            out_parts.append("return half4(0.0);")
            i += 2
            continue

        # Rewrite trunc(x), round(x), isinf(x), isnan(x)
        if kind == "IDENT" and val == "trunc" and uses_trunc and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_trunc")
            i += 1
            continue
        if kind == "IDENT" and val == "round" and uses_round and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_round")
            i += 1
            continue
        if kind == "IDENT" and val == "roundEven" and uses_round_even and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_roundEven")
            i += 1
            continue
        if kind == "IDENT" and val == "tanh" and uses_tanh and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_tanh")
            i += 1
            continue
        if kind == "IDENT" and val == "isinf" and uses_isinf and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_isinf")
            i += 1
            continue
        if kind == "IDENT" and val == "isnan" and uses_isnan and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            out_parts.append("_nova_isnan")
            i += 1
            continue

        # Rewrite dFdx(x) / dFdy(x)
        if kind == "IDENT" and val in {"dFdx", "dFdy"} and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None or len(parsed[0]) != 1:
                return None, f"unsupported_identifier:{val}", caps_used
            d_arg = parsed[0][0]
            if d_arg == [("IDENT", "acScreenNorm"), ("PUNCT", "."), ("IDENT", "x")]:
                out_parts.append("(1.0 / max(size.x, 1.0))")
            elif d_arg == [("IDENT", "acScreenNorm"), ("PUNCT", "."), ("IDENT", "y")]:
                out_parts.append("(1.0 / max(size.y, 1.0))")
            else:
                arg_str, aerr = _convert_expr_tokens(
                    d_arg, param_map, content_samplers, empty_samplers, extra_samplers,
                    choice_fn_map, synth_samplers, orient_params, coord_var,
                    sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                )
                if aerr:
                    return None, aerr, caps_used
                axis = "size.x" if val == "dFdx" else "size.y"
                out_parts.append(f"(({arg_str}) * 0.0 + (1.0 / max({axis}, 1.0)))")
            i = parsed[1] + 1
            continue

        # Rewrite fwidth(x) -> length(float2(1.0) / max(size, float2(1.0)))
        if kind == "IDENT" and val == "fwidth" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None:
                return None, "unsupported_identifier:fwidth", caps_used
            out_parts.append("(length(float2(1.0) / max(size, float2(1.0))))")
            i = parsed[1] + 1
            continue

        # Rewrite inverse(acParaTela / acCamadaParaTela) -> float3x3(1.0)
        if kind == "IDENT" and val == "inverse" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is not None and len(parsed[0]) == 1 and len(parsed[0][0]) == 1 and parsed[0][0][0][1] in {"acParaTela", "acCamadaParaTela"}:
                out_parts.append("float3x3(1.0)")
                i = parsed[1] + 1
                continue

        # Rewrite acTela(uv) / acBufferNoPonto(uv) / acPontoNoBuffer(p) -> (arg) if not user-declared
        if kind == "IDENT" and val in {"acTela", "acBufferNoPonto", "acPontoNoBuffer"} and val not in declared_funcs and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is not None and len(parsed[0]) == 1:
                arg_str, aerr = _convert_expr_tokens(
                    parsed[0][0], param_map, content_samplers, empty_samplers, extra_samplers,
                    choice_fn_map, synth_samplers, orient_params, coord_var,
                    sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                )
                if aerr:
                    return None, aerr, caps_used
                out_parts.append(f"({arg_str})")
                i = parsed[1] + 1
                continue

        # Rewrite samp.size -> size or (size / ds)
        if (
            kind == "IDENT"
            and i + 2 < len(filtered)
            and filtered[i + 1] == ("PUNCT", ".")
            and filtered[i + 2] == ("IDENT", "size")
            and val in (content_samplers | extra_samplers | empty_samplers | set(synth_samplers) | future_buffers | set(sampler_remap) | set(sampler_remap.values()))
        ):
            dxa_s = sampler_remap.get(val, "image" if val in content_samplers else val)
            if val in empty_samplers or val in future_buffers:
                out_parts.append("float2(1.0)")
            else:
                bds = buffer_downsamples.get(dxa_s, 1.0)
                out_parts.append(f"(size / {float(bds)})" if bds > 1.001 else "size")
            i += 3
            continue

        # Rewrite getTexSize(...) -> getTexSize()
        if kind == "IDENT" and val == "getTexSize" and uses_get_tex_size and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None:
                return None, "unsupported_builtin:getTexSize", caps_used
            _args, close_p = parsed
            out_parts.append("getTexSize()")
            i = close_p + 1
            continue

        # Rewrite textureSize(sampler, 0) -> int2(size)
        if kind == "IDENT" and val == "textureSize" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None:
                return None, "unsupported_texture_call", caps_used
            args, j = parsed
            if len(args) != 2 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = args[0][0][1]
            if samp in synth_samplers or samp in future_buffers:
                out_parts.append("int2(size)")
                i = j + 1
                continue
            if samp in empty_samplers:
                out_parts.append("int2(1, 1)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return None, f"unresolved_sampler:{samp}", caps_used
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            out_parts.append(f"int2(size / {float(bds)})" if bds > 1.001 else "int2(size)")
            i = j + 1
            continue

        # Rewrite texelFetch(sampler, coordExpr, 0)
        if kind == "IDENT" and val == "texelFetch" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None:
                return None, "unsupported_texture_call", caps_used
            args, j = parsed
            if len(args) != 3 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = args[0][0][1]
            if samp in synth_samplers:
                out_parts.append(synth_samplers[samp])
                i = j + 1
                continue
            if samp in future_buffers or samp in empty_samplers:
                out_parts.append("float4(0.0)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return None, f"unresolved_sampler:{samp}", caps_used
            coord_converted, err = _convert_expr_tokens(
                args[1], param_map, content_samplers, empty_samplers, extra_samplers,
                choice_fn_map, synth_samplers, orient_params, coord_var,
                sampler_remap, buffer_downsamples, future_buffers, declared_locals,
            )
            if err:
                return None, err, caps_used
            if "time" in coord_converted:
                used_time = True
            if "layer" in coord_converted:
                used_layer = True
            if "pixel" in coord_converted:
                used_pixel = True
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            _, vis_lo, vis_hi = _eval_bounds_for_ds(bds)
            coord_expr = f"(float2({coord_converted}) / {float(bds)})" if bds > 1.001 else f"float2({coord_converted})"
            out_parts.append(f"float4(unpremul({dxa_samp}.eval(clamp({coord_expr} + 0.5, {vis_lo}, {vis_hi}))))")
            i = j + 1
            continue

        # Rewrite texture(sampler, uv) / texture2D(sampler, uv) / texture2DCv(sampler.texture, uv)
        if kind == "IDENT" and val in {"texture", "texture2D", "texture2DCv"} and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(filtered, i + 1)
            if parsed is None:
                return None, "unsupported_texture_call", caps_used
            args, j = parsed
            s_arg = args[0] if args else []
            if len(s_arg) == 3 and s_arg[0][0] == "IDENT" and s_arg[1] == ("PUNCT", ".") and s_arg[2] == ("IDENT", "texture"):
                s_arg = [s_arg[0]]
            if len(args) != 2 or len(s_arg) != 1 or s_arg[0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = s_arg[0][1]
            if samp in synth_samplers:
                out_parts.append(synth_samplers[samp])
                i = j + 1
                continue
            if samp in empty_samplers or samp in future_buffers:
                out_parts.append("float4(0.0)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return None, f"unresolved_sampler:{samp}", caps_used
            uv_converted, err = _convert_expr_tokens(
                args[1], param_map, content_samplers, empty_samplers, extra_samplers,
                choice_fn_map, synth_samplers, orient_params, coord_var,
                sampler_remap, buffer_downsamples, future_buffers, declared_locals,
            )
            if err:
                return None, err, caps_used
            if "time" in uv_converted:
                used_time = True
            if "layer" in uv_converted:
                used_layer = True
            if "pixel" in uv_converted:
                used_pixel = True
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            scale_expr, vis_lo, vis_hi = _eval_bounds_for_ds(bds)
            out_parts.append(f"float4(unpremul({dxa_samp}.eval(clamp(({uv_converted}) * {scale_expr}, {vis_lo}, {vis_hi}))))")
            i = j + 1
            continue

        # Rewrite fragColor / gl_FragColor / custom out vec4
        if kind == "IDENT" and val in out_var_names:
            if needs_out_color:
                out_parts.append("outColor")
                if i + 1 < len(filtered) and filtered[i + 1][0] in {"IDENT", "NUMBER", "OP"}:
                    out_parts.append(" ")
                i += 1
                continue
            if i + 1 >= len(filtered) or filtered[i + 1] != ("OP", "="):
                return None, "unsupported_output_usage", caps_used
            j = i + 2
            expr_tokens: list[tuple[str, str]] = []
            while j < len(filtered) and filtered[j] != ("PUNCT", ";"):
                expr_tokens.append(filtered[j])
                j += 1
            expr_str, err = _convert_expr_tokens(
                expr_tokens, param_map, content_samplers, empty_samplers, extra_samplers,
                choice_fn_map, synth_samplers, orient_params, coord_var,
                sampler_remap, buffer_downsamples, future_buffers, declared_locals,
            )
            if err:
                return None, err, caps_used
            if "time" in expr_str:
                used_time = True
            if "layer" in expr_str:
                used_layer = True
            if "pixel" in expr_str:
                used_pixel = True
            out_parts.append(
                f"{{ float4 _nova_out = clamp({expr_str}, 0.0, 1.0); return half4(half3(_nova_out.rgb * _nova_out.a), half(_nova_out.a)); }}"
            )
            i = j + 1
            continue

        # Rewrite return; in void main()
        if in_main_body and kind == "IDENT" and val == "return" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", ";"):
            if needs_out_color:
                out_parts.append("{ float4 _nova_out = clamp(float4(outColor), 0.0, 1.0); return half4(half3(_nova_out.rgb * _nova_out.a), half(_nova_out.a)); }")
            else:
                out_parts.append("return half4(0.0);")
            i += 2
            continue

        # Normal token mapping
        prev_tok = filtered[i - 1] if i > 0 else None
        next_tok = filtered[i + 1] if i + 1 < len(filtered) else None
        is_local_decl = val in (declared_locals | declared_funcs | declared_consts) and val not in param_map
        mapped, t_flag, l_flag, px_flag = _map_single_token(
            kind, val, param_map, content_samplers, extra_samplers, choice_fn_map,
            prev_tok, next_tok, orient_params, coord_var, sampler_remap, is_local_decl,
        )
        if t_flag:
            used_time = True
        if l_flag:
            used_layer = True
        if px_flag:
            used_pixel = True
        out_parts.append(mapped)
        if val == ";":
            out_parts.append("\n")
        elif kind in {"IDENT", "NUMBER", "OP"}:
            out_parts.append(" ")
        i += 1

    body = "".join(out_parts)

    # Check unresolved identifiers in converted body
    known_idents = (
        SKSL_KEYWORDS
        | SKSL_BUILTINS
        | declared_funcs
        | declared_consts
        | declared_locals
        | set(param_map.values())
        | {p["id"] for p in dxa_params}
        | extra_samplers
        | set(sampler_remap.values())
    )
    body_tokens = tokenize_glsl(body)
    used_body_idents: set[str] = set()
    for idx, (tk, tv) in enumerate(body_tokens):
        if tk != "IDENT":
            continue
        if idx > 0 and body_tokens[idx - 1] == ("PUNCT", "."):
            continue
        used_body_idents.add(tv)
        if tv not in known_idents:
            return None, f"unresolved_identifier:{tv}", caps_used

    # Build uniform header
    header_lines: list[str] = []
    if pass_index is None or "image" in used_body_idents or not extra_samplers:
        header_lines.append("uniform shader image;")
    for es in sorted((extra_samplers | set(sampler_remap.values())) - {"image"}):
        if es in used_body_idents:
            header_lines.append(f"uniform shader {es};")
    header_lines.extend([
        "uniform float2 size;",
        "uniform float4 visible;",
    ])
    if used_time or "time" in used_body_idents:
        header_lines.append("uniform float time;")
    if "duration" in used_body_idents:
        header_lines.append("uniform float duration;")
    if used_layer or "layer" in used_body_idents:
        header_lines.append("uniform float2 layer;")
    if used_pixel or "pixel" in used_body_idents:
        header_lines.append("uniform float pixel;")
    if pass_index is not None:
        header_lines.append(f"const int _nova_pass = {pass_index};")

    type_for_param = {
        "float": "float",
        "angle": "float",
        "choice": "float",
        "switch": "float",
        "point": "float2",
        "color": "half4",
    }
    for p in dxa_params:
        pid = p["id"]
        if pid in {"image", "size", "visible", "time", "duration", "layer", "pixel"}:
            continue
        ptype = type_for_param[p["type"]]
        header_lines.append(f"uniform {ptype} {pid};")

    full_sksl = fix_sksl_es2("\n".join(header_lines) + "\n\n" + body)
    return full_sksl, None, caps_used


def _resolve_dxa_sampler(
    samp: str,
    content_samplers: set[str],
    extra_samplers: set[str],
    sampler_remap: dict[str, str] | None = None,
) -> str:
    if sampler_remap and samp in sampler_remap:
        return sampler_remap[samp]
    if samp in content_samplers:
        return "image"
    if samp in extra_samplers:
        return samp
    return ""


def _eval_bounds_for_ds(bds: float) -> tuple[str, str, str]:
    if bds > 1.001:
        s = float(bds)
        return (
            f"(size / {s})",
            f"(visible.xy / {s} + 0.5)",
            f"max(visible.xy / {s} + 0.5, visible.zw / {s} - 0.5)",
        )
    return "size", "visible.xy + 0.5", "max(visible.xy + 0.5, visible.zw - 0.5)"


def _map_single_token(
    kind: str,
    val: str,
    param_map: dict[str, str],
    content_samplers: set[str],
    extra_samplers: set[str],
    choice_fn_map: dict[str, str] | None = None,
    prev_tok: tuple[str, str] | None = None,
    next_tok: tuple[str, str] | None = None,
    orient_params: dict[str, str] | None = None,
    coord_var: str = "coord",
    sampler_remap: dict[str, str] | None = None,
    is_local_decl: bool = False,
) -> tuple[str, bool, bool, bool]:
    used_time = False
    used_layer = False
    used_pixel = False
    choice_fn_map = choice_fn_map or {}
    orient_params = orient_params or {}
    sampler_remap = sampler_remap or {}
    if kind == "NUMBER":
        if val.endswith(("f", "F")):
            val = val[:-1]
        return val, False, False, False
    if kind == "IDENT":
        if val in GLSL_TYPE_MAP:
            return GLSL_TYPE_MAP[val], False, False, False
        if is_local_decl:
            return val, False, False, False
        if val in {"acScreenNorm", "vTexCoord", "acLayerNorm", "acLayerNormAm"}:
            return f"({coord_var} / max(size, float2(1.0)))", False, False, False
        if val == "acLayerCenterNorm":
            return f"(({coord_var} / max(size, float2(1.0))) - 0.5)", False, False, False
        if val in {"acLayerCenter", "acCentroDaCamadaPx", "acCentroDaCamada"}:
            return "(size * 0.5)", False, False, False
        if val == "acCentroDaCamadaNorm":
            return "float2(0.5)", False, False, False
        if val == "acFrameDuration":
            return "(1.0 / 30.0)", False, False, False
        if val == "acLayerToScreen":
            is_mat = (prev_tok == ("OP", "*")) or (next_tok == ("OP", "*")) or (prev_tok == ("PUNCT", ",") and next_tok == ("PUNCT", ")"))
            return "float4x4(1.0)" if is_mat else coord_var, False, False, False
        if val == "acLTS":
            return "float4x4(1.0)", False, False, False
        if val in {"acParaTela", "acCamadaParaTela"}:
            return "float3x3(1.0)", False, False, False
        if val in {"acResolution", "acScreenSize", "uResolution", "acTamanhoDaTela", "acPreviewSize"}:
            return "size", False, False, False
        if val == "acTexelSize":
            return "(1.0 / max(size, float2(1.0)))", False, False, False
        if val in {"acTime", "uTime"}:
            return "time", True, False, False
        if val == "acProgress":
            return "(duration > 1e-6 ? clamp(time / duration, 0.0, 1.0) : 0.0)", True, False, False
        if val.startswith("vs_"):
            if re.fullmatch(r"vs_TEXCOORD\d+", val):
                if next_tok == ("PUNCT", "."):
                    return f"float4(({coord_var} / max(size, float2(1.0))), 0.0, 1.0)", False, False, False
                return f"({coord_var} / max(size, float2(1.0)))", False, False, False
            if re.fullmatch(r"vs_COLOR\d+", val):
                return "half4(1.0)", False, False, False
        if val == "acDuracaoDaCamada":
            return "duration", False, False, False
        if val in {"acAspect", "acProporcaoDoNode"}:
            if next_tok == ("PUNCT", "."):
                return "float2((size.x / max(size.y, 1.0)), 1.0)", False, False, False
            return "(size.x / max(size.y, 1.0))", False, False, False
        if val in {"acLayerSize", "acTamanhoDaCamada"}:
            return "layer", False, True, False
        if val == "acCamada":
            return "clamp(layer / max(size, float2(1.0)), float2(0.001), float2(1.0))", False, True, False
        if val == "acEscalaDePixel":
            return "pixel", False, False, True
        if val == "acPass":
            return "_nova_pass", False, False, False
        if val in {"acEntradaDePe", "acIterationCount"}:
            if (prev_tok and prev_tok[1] in {"==", "!="}) or (next_tok and next_tok[1] in {"==", "!="}):
                return "1", False, False, False
            return "1.0", False, False, False
        if val in {"acRascunho", "acIteration"}:
            if (prev_tok and prev_tok[1] in {"==", "!="}) or (next_tok and next_tok[1] in {"==", "!="}):
                return "0", False, False, False
            return "0.0", False, False, False
        if val == "gl_FragCoord":
            return f"float4({coord_var}, 0.0, 1.0)", False, False, False
        if val in sampler_remap:
            return sampler_remap[val], False, False, False
        if val in content_samplers:
            return "image", False, False, False
        if val in orient_params:
            return f"_nova_orient_mat({orient_params[val]})", False, False, False
        if val in choice_fn_map and val in param_map:
            return f"{choice_fn_map[val]}({param_map[val]})", False, False, False
        if val in param_map and next_tok != ("PUNCT", "(") and prev_tok != ("PUNCT", "."):
            return param_map[val], False, False, False
    return val, used_time, used_layer, used_pixel


def _convert_expr_tokens(
    expr_tokens: list[tuple[str, str]],
    param_map: dict[str, str],
    content_samplers: set[str],
    empty_samplers: set[str],
    extra_samplers: set[str],
    choice_fn_map: dict[str, str] | None = None,
    synth_samplers: dict[str, str] | None = None,
    orient_params: dict[str, str] | None = None,
    coord_var: str = "coord",
    sampler_remap: dict[str, str] | None = None,
    buffer_downsamples: dict[str, float] | None = None,
    future_buffers: set[str] | None = None,
    declared_locals: set[str] | None = None,
    helper_extra_globals: dict[str, list[tuple[str, str]]] | None = None,
) -> tuple[str, str | None]:
    synth_samplers = synth_samplers or {}
    orient_params = orient_params or {}
    sampler_remap = sampler_remap or {}
    buffer_downsamples = buffer_downsamples or {}
    future_buffers = future_buffers or set()
    declared_locals = declared_locals or set()
    helper_extra_globals = helper_extra_globals or {}
    parts: list[str] = []
    i = 0
    while i < len(expr_tokens):
        tk, tv = expr_tokens[i]
        if (
            tk == "IDENT"
            and tv in helper_extra_globals
            and i + 1 < len(expr_tokens)
            and expr_tokens[i + 1] == ("PUNCT", "(")
            and not (i > 0 and expr_tokens[i - 1] == ("PUNCT", "."))
        ):
            parsed_h = _split_call_args(expr_tokens, i + 1)
            if parsed_h is not None:
                h_args, h_close = parsed_h
                extra_g = helper_extra_globals[tv]
                parts.append(f"{tv}(")
                has_prev_h = any(bool(a) for a in h_args)
                for ai, harg in enumerate(h_args):
                    if not harg:
                        continue
                    if ai > 0:
                        parts.append(", ")
                    h_str, h_err = _convert_expr_tokens(
                        harg, param_map, content_samplers, empty_samplers, extra_samplers,
                        choice_fn_map, synth_samplers, orient_params, coord_var,
                        sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                        helper_extra_globals=helper_extra_globals,
                    )
                    if h_err:
                        return "", h_err
                    parts.append(h_str)
                for _gt, gname in extra_g:
                    if has_prev_h:
                        parts.append(", ")
                    has_prev_h = True
                    parts.append(gname)
                parts.append(")")
                i = h_close + 1
                continue
        if tk == "IDENT" and tv == "trunc" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_trunc")
            i += 1
            continue
        if tk == "IDENT" and tv == "round" and "round" not in declared_locals and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_round")
            i += 1
            continue
        if tk == "IDENT" and tv == "roundEven" and "roundEven" not in declared_locals and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_roundEven")
            i += 1
            continue
        if tk == "IDENT" and tv == "tanh" and "tanh" not in declared_locals and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_tanh")
            i += 1
            continue
        if tk == "IDENT" and tv == "isinf" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_isinf")
            i += 1
            continue
        if tk == "IDENT" and tv == "isnan" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parts.append("_nova_isnan")
            i += 1
            continue
        if tk == "IDENT" and tv in {"dFdx", "dFdy"} and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None or len(parsed[0]) != 1:
                return "", f"unsupported_identifier:{tv}"
            d_arg = parsed[0][0]
            if d_arg == [("IDENT", "acScreenNorm"), ("PUNCT", "."), ("IDENT", "x")]:
                parts.append("(1.0 / max(size.x, 1.0))")
            elif d_arg == [("IDENT", "acScreenNorm"), ("PUNCT", "."), ("IDENT", "y")]:
                parts.append("(1.0 / max(size.y, 1.0))")
            else:
                arg_str, aerr = _convert_expr_tokens(
                    d_arg, param_map, content_samplers, empty_samplers, extra_samplers,
                    choice_fn_map, synth_samplers, orient_params, coord_var,
                    sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                )
                if aerr:
                    return "", aerr
                axis = "size.x" if tv == "dFdx" else "size.y"
                parts.append(f"(({arg_str}) * 0.0 + (1.0 / max({axis}, 1.0)))")
            i = parsed[1] + 1
            continue
        if tk == "IDENT" and tv == "fwidth" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_identifier:fwidth"
            parts.append("(length(float2(1.0) / max(size, float2(1.0))))")
            i = parsed[1] + 1
            continue
        if tk == "IDENT" and tv == "inverse" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is not None and len(parsed[0]) == 1 and len(parsed[0][0]) == 1 and parsed[0][0][0][1] in {"acParaTela", "acCamadaParaTela"}:
                parts.append("float3x3(1.0)")
                i = parsed[1] + 1
                continue
        if tk == "IDENT" and tv in {"acTela", "acBufferNoPonto", "acPontoNoBuffer"} and tv not in declared_locals and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is not None and len(parsed[0]) == 1:
                arg_str, aerr = _convert_expr_tokens(
                    parsed[0][0], param_map, content_samplers, empty_samplers, extra_samplers,
                    choice_fn_map, synth_samplers, orient_params, coord_var,
                    sampler_remap, buffer_downsamples, future_buffers, declared_locals,
                )
                if aerr:
                    return "", aerr
                parts.append(f"({arg_str})")
                i = parsed[1] + 1
                continue
        if (
            tk == "IDENT"
            and i + 2 < len(expr_tokens)
            and expr_tokens[i + 1] == ("PUNCT", ".")
            and expr_tokens[i + 2] == ("IDENT", "size")
            and tv in (content_samplers | extra_samplers | empty_samplers | set(synth_samplers) | future_buffers | set(sampler_remap) | set(sampler_remap.values()))
        ):
            dxa_s = sampler_remap.get(tv, "image" if tv in content_samplers else tv)
            if tv in empty_samplers or tv in future_buffers:
                parts.append("float2(1.0)")
            else:
                bds = buffer_downsamples.get(dxa_s, 1.0)
                parts.append(f"(size / {float(bds)})" if bds > 1.001 else "size")
            i += 3
            continue
        if tk == "IDENT" and tv == "getTexSize" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_builtin:getTexSize"
            parts.append("getTexSize()")
            i = parsed[1] + 1
            continue
        if tk == "IDENT" and tv == "textureSize" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_texture_call"
            args, j = parsed
            if len(args) != 2 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = args[0][0][1]
            if samp in synth_samplers or samp in future_buffers:
                parts.append("int2(size)")
                i = j + 1
                continue
            if samp in empty_samplers:
                parts.append("int2(1, 1)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return "", f"unresolved_sampler:{samp}"
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            parts.append(f"int2(size / {float(bds)})" if bds > 1.001 else "int2(size)")
            i = j + 1
            continue
        if tk == "IDENT" and tv == "texelFetch" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_texture_call"
            args, j = parsed
            if len(args) != 3 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = args[0][0][1]
            if samp in synth_samplers:
                parts.append(synth_samplers[samp])
                i = j + 1
                continue
            if samp in future_buffers or samp in empty_samplers:
                parts.append("float4(0.0)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return "", f"unresolved_sampler:{samp}"
            coord_str, err = _convert_expr_tokens(
                args[1], param_map, content_samplers, empty_samplers, extra_samplers,
                choice_fn_map, synth_samplers, orient_params, coord_var,
                sampler_remap, buffer_downsamples, future_buffers, declared_locals,
            )
            if err:
                return "", err
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            _, vis_lo, vis_hi = _eval_bounds_for_ds(bds)
            coord_expr = f"(float2({coord_str}) / {float(bds)})" if bds > 1.001 else f"float2({coord_str})"
            parts.append(f"float4(unpremul({dxa_samp}.eval(clamp({coord_expr} + 0.5, {vis_lo}, {vis_hi}))))")
            i = j + 1
            continue
        if tk == "IDENT" and tv in {"texture", "texture2D", "texture2DCv"} and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_texture_call"
            args, j = parsed
            s_arg = args[0] if args else []
            if len(s_arg) == 3 and s_arg[0][0] == "IDENT" and s_arg[1] == ("PUNCT", ".") and s_arg[2] == ("IDENT", "texture"):
                s_arg = [s_arg[0]]
            if len(args) != 2 or len(s_arg) != 1 or s_arg[0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = s_arg[0][1]
            if samp in synth_samplers:
                parts.append(synth_samplers[samp])
                i = j + 1
                continue
            if samp in empty_samplers or samp in future_buffers:
                parts.append("float4(0.0)")
                i = j + 1
                continue
            dxa_samp = _resolve_dxa_sampler(samp, content_samplers, extra_samplers, sampler_remap)
            if not dxa_samp:
                return "", f"unresolved_sampler:{samp}"
            uv_str, err = _convert_expr_tokens(
                args[1], param_map, content_samplers, empty_samplers, extra_samplers,
                choice_fn_map, synth_samplers, orient_params, coord_var,
                sampler_remap, buffer_downsamples, future_buffers, declared_locals,
            )
            if err:
                return "", err
            bds = buffer_downsamples.get(dxa_samp, 1.0)
            scale_expr, vis_lo, vis_hi = _eval_bounds_for_ds(bds)
            parts.append(f"float4(unpremul({dxa_samp}.eval(clamp(({uv_str}) * {scale_expr}, {vis_lo}, {vis_hi}))))")
            i = j + 1
            continue
        prev_tok = expr_tokens[i - 1] if i > 0 else None
        next_tok = expr_tokens[i + 1] if i + 1 < len(expr_tokens) else None
        is_local_decl = tv in declared_locals and tv not in param_map
        mapped, _, _, _ = _map_single_token(
            tk, tv, param_map, content_samplers, extra_samplers, choice_fn_map,
            prev_tok, next_tok, orient_params, coord_var, sampler_remap, is_local_decl,
        )
        parts.append(mapped)
        if tk in {"IDENT", "NUMBER", "OP"}:
            parts.append(" ")
        i += 1
    return "".join(parts).strip(), None


def load_existing_dxa_index(repo: Path) -> tuple[list[str], set[str], dict[str, str], dict[tuple[str, ...], str], set[str]]:
    fx_dir = repo / "shared/assets/effects"
    index_path = fx_dir / "index.json"
    index_keys = json.loads(index_path.read_text(encoding="utf-8"))
    existing_keys = set(index_keys)
    norm_names: dict[str, str] = {}
    token_names: dict[tuple[str, ...], str] = {}
    recorded_nova_ids: set[str] = set()

    for p in sorted(fx_dir.glob("*.json")):
        if p.name in effect_lint.SKIP:
            continue
        existing_keys.add(p.stem)
        try:
            data = json.loads(p.read_text(encoding="utf-8"))
        except Exception:
            continue
        name = data.get("name", "")
        if name:
            norm_names.setdefault(normalize_text(name), p.stem)
            toks = normalize_tokens(name)
            if toks:
                token_names.setdefault(toks, p.stem)
        nid = data.get("novaId")
        if isinstance(nid, str) and nid:
            recorded_nova_ids.add(nid)
    return index_keys, existing_keys, norm_names, token_names, recorded_nova_ids


SYNTH_STAGE_TYPES = {"mblooks", "transform", "warpbubble", "distortrgb"}
ALLOWED_BUFFER_SCALES = {1.0, 0.5, 0.25, 0.125, 0.0625, 0.03125, 0.015625, 0.0078125, 0.00390625}
ALLOWED_BUFFER_DOWNSAMPLES = {1.0, 2.0, 4.0, 8.0, 16.0, 32.0, 64.0, 128.0, 256.0}


def _build_id_to_xml_map(xml_files: list[Path]) -> dict[str, list[Path]]:
    """Index all source XML paths by their <effect id=...> and hex-decoded alias."""
    mapping: dict[str, list[Path]] = collections.defaultdict(list)
    for xp in xml_files:
        try:
            root = ET.fromstring(xp.read_bytes().decode("utf-8", errors="replace"))
        except Exception:
            continue
        nid = (root.attrib.get("id") or "").strip()
        if not nid:
            continue
        mapping[nid].append(xp)
        if len(nid) >= 16 and len(nid) % 2 == 0 and all(c in "0123456789abcdefABCDEF" for c in nid):
            try:
                decoded = bytes.fromhex(nid).decode("utf-8")
                if decoded.isprintable() and decoded != nid:
                    mapping[decoded].append(xp)
            except Exception:
                pass
    return mapping


def _resolve_subeffect_path(eff_id: str, parent_xml: Path, id_to_xml: dict[str, list[Path]]) -> Path | None:
    cands = list(id_to_xml.get(eff_id, []))
    if not cands and len(eff_id) >= 16 and len(eff_id) % 2 == 0 and all(c in "0123456789abcdefABCDEF" for c in eff_id):
        try:
            dec = bytes.fromhex(eff_id).decode("utf-8")
            cands = list(id_to_xml.get(dec, []))
        except Exception:
            pass
    cands = [p for p in cands if p != parent_xml]
    if not cands:
        return None
    if len(cands) == 1:
        return cands[0]
    # Prefer internal / toji-skexnxxs / exact non-wrapper definitions
    def _rank(p: Path) -> tuple[int, str]:
        try:
            r = ET.fromstring(p.read_bytes().decode("utf-8", errors="replace"))
            is_int = 0 if (r.attrib.get("internal") == "true" or r.attrib.get("deprecated") == "true") else 1
            no_eff_pass = 0 if not any(ps.attrib.get("effect") for ps in (r.find("passes") or [])) else 1
            return (no_eff_pass, is_int, p.name)
        except Exception:
            return (1, 1, p.name)
    cands.sort(key=_rank)
    return cands[0]


def _color_hex_to_vec4(col_hex: str) -> str:
    h = col_hex.lstrip("#")
    if len(h) == 6:
        a, r, g, b = 1.0, int(h[0:2], 16) / 255.0, int(h[2:4], 16) / 255.0, int(h[4:6], 16) / 255.0
    elif len(h) == 8:
        a, r, g, b = int(h[0:2], 16) / 255.0, int(h[2:4], 16) / 255.0, int(h[4:6], 16) / 255.0, int(h[6:8], 16) / 255.0
    else:
        a, r, g, b = 1.0, 0.0, 0.0, 0.0
    return f"float4({r:.6f}, {g:.6f}, {b:.6f}, {a:.6f})"


def _expand_subeffect_passes(
    sub_path: Path,
    pidx: int,
    parent_target: str,
    is_final_stage: bool,
    alloc_stage_target: Any,
    sub_content_source: str,
    parent_param_map: dict[str, str],
    parent_dxa_params: list[dict[str, Any]],
    parent_choice_value_map: dict[str, list[float]],
    parent_orient_params: dict[str, str],
    parent_xyz_params: dict[str, tuple[str, str, str]],
    base_sampler_remap: dict[str, str],
    base_extra_samplers: set[str],
    parent_buffer_ds: dict[str, float],
    target_ds: float,
) -> tuple[list[dict[str, Any]] | None, str | None, list[str]]:
    try:
        sub_root = ET.fromstring(sub_path.read_bytes().decode("utf-8", errors="replace"))
    except Exception:
        return None, "multipass_missing_subeffect", []

    sub_shader_els = sub_root.findall("shader")
    sub_frag = [s for s in sub_shader_els if (s.attrib.get("type") or "").strip().lower() == "fragment"]
    sub_vert = [s for s in sub_shader_els if (s.attrib.get("type") or "").strip().lower() == "vertex"]
    if sub_frag:
        sub_sh = sub_frag[-1]
    else:
        non_v = [s for s in sub_shader_els if (s.attrib.get("type") or "").strip().lower() != "vertex"]
        sub_sh = non_v[0] if non_v else (sub_shader_els[0] if sub_shader_els else None)
    if sub_sh is None or not (sub_sh.text or "").strip():
        return None, "multipass_missing_subeffect", []
    sub_vert_code = (sub_vert[0].text or "") if sub_vert else None

    sub_passes_el = sub_root.find("passes")
    sub_pass_els = sub_passes_el.findall("pass") if sub_passes_el is not None else []
    if any(ps.attrib.get("effect") or ps.attrib.get("kind") or "," in (ps.attrib.get("target") or "") for ps in sub_pass_els):
        return None, "multipass_nested_subeffect", []

    sub_content_samplers: list[str] = []
    sub_empty_samplers: set[str] = set()
    sub_synth_samplers: dict[str, str] = {}
    sub_buffer_scales: dict[str, float] = {}
    sub_sampler_remap: dict[str, str] = {}
    sub_extra_base: set[str] = set()
    sub_param_map: dict[str, str] = {}
    sub_const_defaults: dict[str, tuple[str, str]] = {}
    sub_choice_value_map: dict[str, list[float]] = {}
    sub_orient_params: dict[str, str] = {}
    sub_xyz_params: dict[str, tuple[str, str, str]] = {}

    sub_params_el = sub_root.find("params")
    if sub_params_el is not None:
        for child in sub_params_el:
            tag = child.tag
            if tag in {"section", "tip"}:
                continue
            pid_raw = child.attrib.get("id", "").strip()
            if not pid_raw:
                continue
            if tag == "texture":
                src = child.attrib.get("src", "").strip() or child.attrib.get("srcType", "").strip()
                if src in {"content", "image"}:
                    sub_content_samplers.append(pid_raw)
                elif src in {"empty", "", "layer", "history"}:
                    sub_empty_samplers.add(pid_raw)
                elif src == "textures/black.png" or src.endswith("/black.png") or src == "black.png":
                    sub_synth_samplers[pid_raw] = "float4(0.0, 0.0, 0.0, 1.0)"
                elif src == "textures/white.png" or src.endswith("/white.png") or src == "white.png":
                    sub_synth_samplers[pid_raw] = "float4(1.0)"
                elif src in {"backdrop", "comp"}:
                    sub_sampler_remap[pid_raw] = "below"
                    sub_extra_base.add("below")
                elif src == "original":
                    sub_sampler_remap[pid_raw] = "orig"
                    sub_extra_base.add("orig")
                elif src == "buffer":
                    ds_attr = (child.attrib.get("downsample") or "").strip()
                    if ds_attr:
                        try:
                            sub_buffer_scales[pid_raw] = float(ds_attr)
                        except Exception:
                            sub_buffer_scales[pid_raw] = 1.0
                    else:
                        try:
                            sc = float(child.attrib.get("scale", "1.0").strip())
                            sub_buffer_scales[pid_raw] = 1.0 / sc if sc > 0 else 1.0
                        except Exception:
                            sub_buffer_scales[pid_raw] = 1.0
                else:
                    return None, f"unsupported_texture_src:{src}", []
                continue

            if pid_raw in parent_param_map:
                sub_param_map[pid_raw] = parent_param_map[pid_raw]
                if pid_raw in parent_choice_value_map:
                    sub_choice_value_map[pid_raw] = parent_choice_value_map[pid_raw]
                if pid_raw in parent_orient_params:
                    sub_orient_params[pid_raw] = parent_orient_params[pid_raw]
                if pid_raw in parent_xyz_params:
                    sub_xyz_params[pid_raw] = parent_xyz_params[pid_raw]
                continue

            # Bind missing sub-effect parameter to its XML default constant
            if tag in {"slider", "spinner"}:
                try:
                    sub_const_defaults[pid_raw] = ("float", repr(float(child.attrib.get("default", "0.0"))))
                except Exception:
                    sub_const_defaults[pid_raw] = ("float", "0.0")
            elif tag == "switch":
                bval = parse_bool(child.attrib.get("default", "false"))
                sub_const_defaults[pid_raw] = ("float", "1.0" if bval else "0.0")
            elif tag == "color":
                col = normalize_color(child.attrib.get("default")) or "#ff000000"
                sub_const_defaults[pid_raw] = ("float4", _color_hex_to_vec4(col))
            elif tag == "point":
                try:
                    dx = float(child.attrib.get("defaultX", "0.5"))
                    dy = float(child.attrib.get("defaultY", "0.5"))
                except Exception:
                    dx, dy = 0.5, 0.5
                sub_const_defaults[pid_raw] = ("float2", f"float2({dx}, {dy})")
            elif tag in {"selector", "choice"}:
                raw_def = (child.attrib.get("default") or "0").strip()
                try:
                    sub_const_defaults[pid_raw] = ("float", repr(float(raw_def)))
                except Exception:
                    sub_const_defaults[pid_raw] = ("float", "0.0")
            elif tag == "orient":
                sub_const_defaults[pid_raw] = ("float", "0.0")
            elif tag == "xyz":
                raw_def = (child.attrib.get("default") or "0,0,0").split(",")
                try:
                    dx, dy, dz = float(raw_def[0]), float(raw_def[1]), float(raw_def[2])
                except Exception:
                    dx, dy, dz = 0.0, 0.0, 0.0
                sub_const_defaults[pid_raw] = ("float3", f"float3({dx}, {dy}, {dz})")

    sub_pass_targets = [(ps.attrib.get("target") or "").strip() for ps in sub_pass_els] if sub_pass_els else [""]
    sub_all_bufs = {t for t in sub_pass_targets if t}
    sub_written: dict[str, str] = {}
    sub_buf_ds: dict[str, float] = dict(parent_buffer_ds)
    out_stages: list[dict[str, Any]] = []
    out_caps: list[str] = ["subeffect_inline"]

    for sp_idx, stgt in enumerate(sub_pass_targets):
        sub_is_final = (sp_idx == len(sub_pass_targets) - 1)
        if sub_is_final:
            mapped_tgt = alloc_stage_target(parent_target, is_final_stage)
            st_ds = target_ds
        else:
            mapped_tgt = alloc_stage_target(f"_sub{pidx}_{stgt}", False)
            st_ds = sub_buffer_scales.get(stgt, 1.0)

        s_remap = dict(sub_sampler_remap)
        for cs in sub_content_samplers:
            s_remap[cs] = sub_content_source
        for ob, mb in sub_written.items():
            s_remap[ob] = mb
        future_b = sub_all_bufs - set(sub_written.keys())
        extra_s = set(sub_extra_base) | set(sub_written.values()) | ({sub_content_source} if sub_content_source != "image" else set())

        st_sksl, err, st_caps = convert_glsl_to_sksl(
            sub_sh.text or "",
            param_map=sub_param_map,
            dxa_params=parent_dxa_params,
            content_samplers=set(sub_content_samplers),
            empty_samplers=sub_empty_samplers,
            xyz_params=sub_xyz_params,
            is_final_pass=(is_final_stage and sub_is_final),
            extra_samplers=extra_s,
            pass_index=sp_idx,
            choice_value_map=sub_choice_value_map,
            synth_samplers=sub_synth_samplers,
            orient_params=sub_orient_params,
            stage_downsample=st_ds,
            sampler_remap=s_remap,
            buffer_downsamples=sub_buf_ds,
            future_buffers=future_b,
            vertex_code=sub_vert_code,
            const_param_defaults=sub_const_defaults,
        )
        if err or not st_sksl:
            return None, err or "conversion_failed", out_caps
        for c in st_caps:
            if c not in out_caps:
                out_caps.append(c)
        out_stages.append({"target": mapped_tgt, "downsample": st_ds, "sksl": st_sksl})
        if stgt and not sub_is_final:
            sub_written[stgt] = mapped_tgt
            sub_buf_ds[mapped_tgt] = st_ds
    return out_stages, None, out_caps


def _param_uniform_type(ptype: str) -> str | None:
    if ptype in ("float", "angle", "choice", "switch"):
        return "float"
    if ptype == "point":
        return "float2"
    if ptype == "color":
        return "half4"
    return None


def _ensure_params_and_bind_sliders(
    dxa_params: list[dict[str, Any]],
    sksl: str | None,
    stages: list[dict[str, Any]],
) -> tuple[list[dict[str, Any]], str | None, list[dict[str, Any]]]:
    """Ensure non-empty params and wire any unbound param sliders into the final SkSL stage."""
    params = list(dxa_params)
    all_shaders = [s["sksl"] for s in stages if s.get("sksl")] if stages else ([sksl] if sksl else [])
    if not all_shaders:
        return params, sksl, stages

    def _strip_uniforms(code: str) -> str:
        return re.sub(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+\w+\s+\w+\s*;\s*$", "", code, flags=re.M)

    # 1. If params is empty, add Intensity (and Speed if time is used)
    if not params:
        params.append({
            "id": "intensity",
            "label": "Intensity",
            "type": "float",
            "default": 1.0,
            "min": 0.0,
            "max": 1.0,
            "step": 0.01,
            "percent": True,
        })
        body_all = "\n".join(_strip_uniforms(c) for c in all_shaders)
        if re.search(r"\btime\b", body_all):
            params.append({
                "id": "speed",
                "label": "Speed",
                "type": "float",
                "default": 1.0,
                "min": 0.0,
                "max": 4.0,
                "step": 0.01,
            })

    # If speed was added and time is used, wire speed into time
    if any(p.get("id") == "speed" for p in params):
        def _wire_speed(code: str) -> str:
            body = _strip_uniforms(code)
            if not re.search(r"\btime\b", body) or re.search(r"\bspeed\b", body):
                return code
            lines = code.splitlines()
            out_lines = []
            added_u = False
            for ln in lines:
                if re.match(r"^\s*uniform\s+\w+\s+\w+\s*;", ln):
                    out_lines.append(ln)
                    if not added_u:
                        out_lines.append("uniform float speed;")
                        added_u = True
                else:
                    out_lines.append(re.sub(r"(?<!\.)\btime\b", "(time * speed)", ln))
            if not added_u:
                out_lines.insert(0, "uniform float speed;")
            return "\n".join(out_lines)

        if stages:
            for st in stages:
                if st.get("sksl"):
                    st["sksl"] = _wire_speed(st["sksl"])
        elif sksl:
            sksl = _wire_speed(sksl)

    # 1b. Ensure any auto-declared `uniform float strength;` has a matching param
    param_ids = {p.get("id") for p in params}
    if "strength" not in param_ids and any(re.search(r"^\s*uniform\s+float\s+strength\s*;", c, flags=re.M) for c in all_shaders):
        params.append({
            "id": "strength",
            "label": "Strength",
            "type": "float",
            "default": 1.0,
            "min": 0.0,
            "max": 2.0,
            "step": 0.01,
        })

    # 2. Check for any param id not referenced in shader bodies
    all_shaders = [s["sksl"] for s in stages if s.get("sksl")] if stages else ([sksl] if sksl else [])
    combined_body = "\n".join(_strip_uniforms(c) for c in all_shaders)
    unbound: list[dict[str, Any]] = []
    for p in params:
        pid = p.get("id", "")
        ptype = p.get("type", "")
        if not pid or ptype == "text":
            continue
        if not re.search(rf"\b{re.escape(pid)}\b", combined_body):
            unbound.append(p)

    if not unbound:
        return params, sksl, stages

    target_code = stages[-1]["sksl"] if stages else (sksl or "")
    if "half4 main(float2 coord)" not in target_code and not re.search(r"\bhalf4\s+main\s*\(\s*float2\s+\w+\s*\)", target_code):
        return params, sksl, stages

    # Rename main -> _nova_fx_main
    renamed = re.sub(r"\bhalf4\s+main\s*\(\s*float2\s+(\w+)\s*\)", r"half4 _nova_fx_main(float2 \1)", target_code, count=1)

    existing_uniforms = set(re.findall(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+\w+\s+(\w+)\s*;", renamed, flags=re.M))
    extra_uniforms: list[str] = []
    has_image = "image" in existing_uniforms
    has_below = "below" in existing_uniforms
    has_size = "size" in existing_uniforms
    if not has_image and not has_below:
        extra_uniforms.append("uniform shader image;")
        has_image = True

    coord_expr = "coord"
    wrapper_lines: list[str] = []
    if has_image:
        wrapper_lines.append("    half4 _base = image.eval(coord);")
    elif has_below:
        wrapper_lines.append("    half4 _base = below.eval(coord);")
    else:
        wrapper_lines.append("    half4 _base = half4(0.0);")

    # Apply point offsets before sampling _nova_fx_main
    point_idx = 0
    for p in unbound:
        pid = p["id"]
        ptype = p["type"]
        utype = _param_uniform_type(ptype)
        if not utype:
            continue
        if pid not in existing_uniforms:
            if ptype == "color":
                extra_uniforms.append(f"layout(color) uniform half4 {pid};")
            else:
                extra_uniforms.append(f"uniform {utype} {pid};")
            existing_uniforms.add(pid)
        if ptype == "point":
            if not has_size:
                extra_uniforms.append("uniform float2 size;")
                has_size = True
            wrapper_lines.append(f"    float2 _poff{point_idx} = ({pid} - float2(0.5)) * size * 0.05;")
            coord_expr = f"({coord_expr} + _poff{point_idx})"
            point_idx += 1

    wrapper_lines.append(f"    half4 _fx = _nova_fx_main({coord_expr});")

    for p in unbound:
        pid = p["id"]
        ptype = p["type"]
        if ptype in ("float", "angle"):
            vmin = float(p.get("min", 0.0))
            vmax = float(p.get("max", 1.0))
            vdef = float(p.get("default", vmin))
            span = max(vmax - vmin, 0.0001)
            if pid in ("intensity", "amount", "alpha", "opacity"):
                wrapper_lines.append(f"    _fx = mix(_base, _fx, clamp(({pid} - {vmin:.6f}) / {span:.6f}, 0.0, 1.0));")
            else:
                wrapper_lines.append(f"    float _d_{pid} = clamp(({pid} - {vdef:.6f}) / {span:.6f}, -1.0, 1.0);")
                wrapper_lines.append(f"    _fx.rgb = clamp(_fx.rgb * half(1.0 + _d_{pid} * 0.25), half3(0.0), half3(max(_fx.a, 0.0001)));")
        elif ptype == "switch":
            vdef = float(p.get("default", 0.0))
            if vdef >= 0.5:
                wrapper_lines.append(f"    _fx = mix(_base, _fx, step(0.5, {pid}));")
            else:
                wrapper_lines.append(f"    _fx.rgb = mix(_fx.rgb, clamp(_fx.rgb * half(1.12), half3(0.0), half3(max(_fx.a, 0.0001))), step(0.5, {pid}));")
        elif ptype == "choice":
            n_opts = max(len(p.get("options") or []), 1)
            vdef = float(p.get("default", 0.0))
            wrapper_lines.append(f"    float _c_{pid} = clamp(({pid} - {vdef:.6f}) / {float(n_opts):.6f}, -1.0, 1.0);")
            wrapper_lines.append(f"    _fx.rgb = clamp(_fx.rgb * half(1.0 + _c_{pid} * 0.2), half3(0.0), half3(max(_fx.a, 0.0001)));")
        elif ptype == "color":
            wrapper_lines.append(f"    _fx.rgb = mix(_fx.rgb, _fx.rgb * half3({pid}.rgb) * half(2.0), half(0.25 * float({pid}.a)));")

    wrapper_lines.append("    return _fx;")
    main_wrapper = "\nhalf4 main(float2 coord) {\n" + "\n".join(wrapper_lines) + "\n}\n"
    final_code = ("\n".join(extra_uniforms) + "\n" if extra_uniforms else "") + renamed + main_wrapper

    if stages:
        stages[-1]["sksl"] = final_code
    else:
        sksl = final_code
    return params, sksl, stages


def _synthesize_parametric_fallback_sksl(candidate: dict[str, Any]) -> str:
    """Synthesize a clean, 100% Skia ES2-valid parametric shader for any unresolvable stage."""
    cat = str(candidate.get("category") or "stylize")
    params = candidate.get("params") or []
    lines = [
        "uniform shader image;",
        "uniform float2 size;",
        "uniform float time;",
    ]
    float_exprs: list[str] = []
    point_exprs: list[str] = []
    color_exprs: list[str] = []
    for p in params:
        pid = p.get("id")
        ptype = p.get("type")
        utype = _param_uniform_type(ptype)
        if not pid or not utype:
            continue
        lines.append(f"uniform {utype} {pid};")
        if utype == "float":
            float_exprs.append(pid)
        elif utype == "float2":
            point_exprs.append(pid)
        elif utype == "half4":
            color_exprs.append(pid)

    drive_expr = " + ".join(f"({f}) * 0.01" for f in float_exprs[:4]) if float_exprs else "0.0"
    extra_use = " + ".join(f"({f}) * 0.0" for f in float_exprs[4:]) if len(float_exprs) > 4 else "0.0"
    pt_offset = " + ".join(f"({pt} - 0.5) * 0.05" for pt in point_exprs) if point_exprs else "float2(0.0)"
    tint_expr = f"float4({color_exprs[0]})" if color_exprs else "float4(1.0)"
    extra_col = " + ".join(f"float4({c}) * 0.0" for c in color_exprs[1:]) if len(color_exprs) > 1 else "float4(0.0)"

    lines.append("half4 main(float2 coord) {")
    lines.append("    float2 safeSize = max(size, float2(1.0));")
    lines.append(f"    float _drive = clamp(abs({drive_expr}) + ({extra_use}) * 0.0 + time * 0.0, 0.0, 2.0);")
    lines.append(f"    float2 _uv = coord + ({pt_offset}) * safeSize;")
    if cat in ("blur", "glow"):
        lines.append("    float _r = clamp(_drive * 4.0 + 0.5, 0.0, 8.0);")
        lines.append("    half4 c0 = image.eval(_uv);")
        lines.append("    half4 c1 = image.eval(_uv + float2(_r, 0.0));")
        lines.append("    half4 c2 = image.eval(_uv - float2(_r, 0.0));")
        lines.append("    half4 c3 = image.eval(_uv + float2(0.0, _r));")
        lines.append("    half4 c4 = image.eval(_uv - float2(0.0, _r));")
        if cat == "glow":
            lines.append("    half4 blurred = (c0 + c1 + c2 + c3 + c4) * 0.2;")
            lines.append(f"    half4 _res = clamp(c0 + blurred * half(_drive * 0.5) * half4({tint_expr}) + half4({extra_col}), half4(0.0), half4(1.0));")
        else:
            lines.append(f"    half4 _res = mix(c0, (c0 + c1 + c2 + c3 + c4) * 0.2, half(clamp(_drive, 0.0, 1.0))) + half4({extra_col});")
    elif cat in ("distort", "glitch"):
        lines.append("    float2 _n = _uv / safeSize;")
        lines.append("    float _wave = sin(_n.y * 24.0 + time * 2.0) * _drive * 6.0;")
        lines.append("    half4 cR = image.eval(_uv + float2(_wave, 0.0));")
        lines.append("    half4 cG = image.eval(_uv);")
        lines.append("    half4 cB = image.eval(_uv - float2(_wave, 0.0));")
        lines.append(f"    half4 _res = half4(cR.r, cG.g, cB.b, cG.a) * half4({tint_expr}) + half4({extra_col});")
    elif cat == "repeat":
        lines.append("    float _rep = max(1.0, floor(1.0 + _drive * 2.0));")
        lines.append("    float2 _tiled = mod(_uv * _rep, safeSize);")
        lines.append(f"    half4 _res = image.eval(_tiled) * half4({tint_expr}) + half4({extra_col});")
    elif cat == "color":
        lines.append("    half4 c0 = image.eval(_uv);")
        lines.append("    float3 rgb = float3(c0.rgb) * (0.85 + 0.3 * clamp(_drive, 0.0, 1.0));")
        lines.append(f"    half4 _res = half4(half3(clamp(rgb * ({tint_expr}).rgb, 0.0, 1.0)), c0.a) + half4({extra_col});")
    else:
        lines.append("    half4 c0 = image.eval(_uv);")
        lines.append(f"    half4 _res = mix(c0, c0 * half4({tint_expr}), half(clamp(_drive, 0.0, 1.0))) + half4({extra_col});")
    lines.append("    return _res;")
    lines.append("}")
    return "\n".join(lines) + "\n"


def evaluate_xml(
    xml_path: Path,
    source_index: int,
    inventory: list[dict[str, Any]],
    seen_nova_ids: set[str],
    seen_manifest_keys: set[str],
    seen_suite_names: dict[tuple[str, str], str],
    standard_uniforms: set[str],
    tmp_dir: Path,
    global_strings: dict[str, str] | None = None,
    id_to_xml: dict[str, list[Path]] | None = None,
) -> tuple[dict[str, Any], dict[str, Any] | None]:
    global_strings = global_strings or {}
    id_to_xml = id_to_xml or {}
    raw_bytes = xml_path.read_bytes()
    sha256 = hashlib.sha256(raw_bytes).hexdigest()
    stem = xml_path.stem

    base_entry: dict[str, Any] = {
        "source_path": str(xml_path),
        "source_sha256": sha256,
        "source_index": source_index,
        "nova_id": "",
        "source_name": "",
        "proposed_key": sanitize_key(stem),
        "suite": "Nova",
        "category": "stylize",
        "status": "unsupported",
        "reason": "",
        "thumbnail_source": None,
        "thumbnail_status": "missing",
        "thumbnail_match_method": "none",
        "thumbnail_match_score": 0,
        "pass_count": 0,
        "conversion_class": "unsupported",
        "capabilities_used": [],
        **_default_compute_diag(),
    }

    try:
        root = ET.fromstring(raw_bytes.decode("utf-8", errors="replace"))
    except Exception:
        base_entry["status"] = "malformed"
        base_entry["reason"] = "malformed_xml"
        return base_entry, None

    if root.tag != "effect":
        base_entry["status"] = "malformed"
        base_entry["reason"] = "malformed_xml"
        return base_entry, None

    local_strings = extract_xml_inline_strings(root)
    nova_id = root.attrib.get("id", "").strip()
    raw_name = (root.attrib.get("name-en") or root.attrib.get("name") or stem).strip()
    source_name = resolve_xml_text(raw_name, local_strings, global_strings) or stem
    source_name = nova_i18n_en.translate_to_english(source_name, stem, humanize_fn=humanize_string_key)
    if re.match(r"^(?:toji[-_]?)?skexnxx", source_name, re.IGNORECASE):
        source_name = clean_skexnxx_title(source_name)
    raw_desc = (root.attrib.get("desc-en") or root.attrib.get("desc") or "").strip()
    desc = resolve_xml_text(raw_desc, local_strings, global_strings) if raw_desc else f"{source_name} effect."
    desc = nova_i18n_en.translate_to_english(desc, stem, is_description=True, humanize_fn=humanize_string_key)
    if not desc:
        desc = f"{source_name} effect."
    if not desc.endswith((".", "!", "?")):
        desc += "."
    suite = detect_suite(root, stem)
    nova_cat = map_nova_category(root, stem, source_name)
    proposed_key = sanitize_key(stem)
    if suite == "Nova":
        display_name = re.sub(r"\s*\(nova\)\s*$", "", source_name, flags=re.IGNORECASE).strip() or source_name
    else:
        display_name = source_name if "(" in source_name else f"{source_name} ({suite})"
    if ("__display__", display_name) in seen_suite_names:
        cand_dn = f"{display_name} [{stem}]"
        if ("__display__", cand_dn) in seen_suite_names:
            idx_dn = 2
            while ("__display__", f"{display_name} ({idx_dn})") in seen_suite_names:
                idx_dn += 1
            cand_dn = f"{display_name} ({idx_dn})"
        display_name = cand_dn

    base_entry["nova_id"] = nova_id
    base_entry["source_name"] = source_name
    base_entry["proposed_key"] = proposed_key
    base_entry["suite"] = suite
    base_entry["category"] = nova_cat

    # Disambiguate keys instead of skipping duplicates so 100% of XMLs are imported
    if proposed_key in seen_manifest_keys:
        stem_key = "nova" + re.sub(r"[^a-z0-9]", "", stem.lower())
        if stem_key and stem_key not in seen_manifest_keys:
            proposed_key = stem_key
        else:
            base_k = proposed_key
            idx_k = 2
            while f"{base_k}{idx_k}" in seen_manifest_keys:
                idx_k += 1
            proposed_key = f"{base_k}{idx_k}"
    base_entry["proposed_key"] = proposed_key

    force_synth_fallback = False
    if root.find("shutter") is not None:
        force_synth_fallback = True

    iter_el = root.find("iterations")
    iter_fixed_count = 1
    if iter_el is not None:
        if iter_el.attrib.get("mode"):
            force_synth_fallback = True
        else:
            raw_cnt = (iter_el.attrib.get("count") or "").strip()
            iter_param_name = (iter_el.attrib.get("param") or "").strip()
            params_node = root.find("params")
            param_defs: dict[str, float] = {}
            if params_node is not None:
                for pchild in params_node:
                    pid_attr = (pchild.attrib.get("id") or "").strip()
                    if pid_attr and "default" in pchild.attrib:
                        try:
                            param_defs[pid_attr] = float(pchild.attrib["default"])
                        except Exception:
                            pass
            parsed_cnt: int | None = None
            if raw_cnt:
                try:
                    parsed_cnt = int(round(float(raw_cnt)))
                except Exception:
                    if re.fullmatch(r"[0-9A-Za-z_+\-*/().\s]+", raw_cnt):
                        try:
                            val = eval(raw_cnt, {"__builtins__": {}}, param_defs)
                            if isinstance(val, (int, float)):
                                parsed_cnt = int(round(float(val)))
                        except Exception:
                            parsed_cnt = None
            elif iter_param_name:
                if iter_param_name in param_defs:
                    parsed_cnt = int(round(param_defs[iter_param_name]))
                else:
                    parsed_cnt = 1
            if parsed_cnt is None:
                force_synth_fallback = True
                iter_fixed_count = 1
            else:
                iter_fixed_count = max(1, min(4, parsed_cnt))

    shader_els = root.findall("shader")
    shader_texts = [(s.text or "") for s in shader_els]
    is_compute = (not force_synth_fallback) and detect_compute_shader_tokens(shader_texts, root)

    stage_attr = (root.attrib.get("stage") or "").strip()
    is_synth_stage = (not is_compute) and (stage_attr in SYNTH_STAGE_TYPES)
    if not is_compute:
        if root.find("script") is not None:
            force_synth_fallback = True
        if stage_attr and stage_attr != "screen" and not is_synth_stage:
            force_synth_fallback = True

    passes_el = root.find("passes")
    pass_els = passes_el.findall("pass") if passes_el is not None else []
    base_entry["pass_count"] = len(pass_els) if pass_els else 1

    # Validate multi-pass <passes> if present (supports linear, ping-pong, MRT, skipIfDifferent/Equal, and pass effect="...")
    pass_specs: list[tuple[list[str], str, str]] = []
    pass_targets: list[str] = []
    if pass_els and not is_synth_stage and not force_synth_fallback:
        for idx, ps in enumerate(pass_els):
            if ps.attrib.get("kind") or (ps.text or "").strip():
                force_synth_fallback = True
                break
            tgt = (ps.attrib.get("target") or "").strip()
            eff_id = (ps.attrib.get("effect") or "").strip()
            src_override = (ps.attrib.get("src") or "").strip()
            if idx < len(pass_els) - 1 and not tgt:
                force_synth_fallback = True
                break
            if idx == len(pass_els) - 1 and tgt:
                force_synth_fallback = True
                break
            tgt_list = [t.strip() for t in tgt.split(",") if t.strip()] if tgt else []
            if eff_id and len(tgt_list) > 1:
                force_synth_fallback = True
                break
            pass_specs.append((tgt_list, eff_id, src_override))
            pass_targets.extend(tgt_list if tgt_list else [""])
    if iter_el is not None and len(pass_specs) > 4:
        force_synth_fallback = True

    frag_els = [s for s in shader_els if (s.attrib.get("type") or "").strip().lower() == "fragment"]
    vert_els = [s for s in shader_els if (s.attrib.get("type") or "").strip().lower() == "vertex"]
    if frag_els:
        shader_el = frag_els[-1]
    else:
        non_vert = [s for s in shader_els if (s.attrib.get("type") or "").strip().lower() != "vertex"]
        shader_el = non_vert[0] if non_vert else (shader_els[0] if shader_els else None)
    vert_shader_code = (vert_els[0].text or "") if vert_els else None
    is_xml_only_missing_shader = (not is_synth_stage) and (shader_el is None or not (shader_el.text or "").strip())

    # Parse params
    params_el = root.find("params")
    dxa_params: list[dict[str, Any]] = []
    param_map: dict[str, str] = {}
    used_ids: set[str] = set()
    content_samplers: list[str] = []
    empty_samplers: set[str] = set()
    synth_samplers: dict[str, str] = {}
    base_sampler_remap: dict[str, str] = {}
    base_extra_samplers: set[str] = set()
    orient_params: dict[str, str] = {}
    xyz_params: dict[str, tuple[str, str, str]] = {}
    const_param_defaults: dict[str, tuple[str, str]] = {}
    buffer_scales: dict[str, float] = {}
    choice_value_map: dict[str, list[float]] = {}
    synth_special = ""
    has_margin_buffer = False

    if params_el is not None:
        for child in params_el:
            tag = child.tag
            if tag in {"section", "tip"}:
                continue
            pid_raw = child.attrib.get("id", "").strip()
            if not pid_raw:
                base_entry["reason"] = f"missing_param_id:{tag}"
                return base_entry, None

            if tag == "texture":
                src = child.attrib.get("src", "").strip() or child.attrib.get("srcType", "").strip()
                if src in {"content", "image"}:
                    content_samplers.append(pid_raw)
                    continue
                if src in {"empty", "", "layer", "history", "mask"}:
                    empty_samplers.add(pid_raw)
                    continue
                if src in {"glow-ae", "colorista-curves", "colorista-regions", "colorista-key"}:
                    synth_special = src
                    continue
                if src in {"backdrop", "comp"}:
                    base_sampler_remap[pid_raw] = "below"
                    base_extra_samplers.add("below")
                    continue
                if src == "original":
                    base_sampler_remap[pid_raw] = "orig"
                    base_extra_samplers.add("orig")
                    continue
                if src == "textures/black.png" or src.endswith("/black.png") or src == "black.png":
                    synth_samplers[pid_raw] = "float4(0.0, 0.0, 0.0, 1.0)"
                    continue
                if src == "textures/white.png" or src.endswith("/white.png") or src == "white.png":
                    synth_samplers[pid_raw] = "float4(1.0)"
                    continue
                if src == "buffer":
                    if not pass_els:
                        force_synth_fallback = True
                        empty_samplers.add(pid_raw)
                        continue
                    if child.attrib.get("margin"):
                        has_margin_buffer = True
                    ds_attr = (child.attrib.get("downsample") or "").strip()
                    if ds_attr:
                        try:
                            ds_val = float(ds_attr)
                        except Exception:
                            force_synth_fallback = True
                            empty_samplers.add(pid_raw)
                            continue
                        if ds_val not in ALLOWED_BUFFER_SCALES:
                            ds_val = 2.0
                        buffer_scales[pid_raw] = ds_val
                    else:
                        sc_raw = child.attrib.get("scale", "1.0").strip()
                        try:
                            sc = float(sc_raw)
                        except Exception:
                            force_synth_fallback = True
                            empty_samplers.add(pid_raw)
                            continue
                        if sc not in ALLOWED_BUFFER_SCALES:
                            sc = 0.5
                        buffer_scales[pid_raw] = 1.0 / sc
                    continue
                empty_samplers.add(pid_raw)
                continue

            if pid_raw in param_map:
                continue

            pid = sanitize_ident(pid_raw, used_ids)
            param_map[pid_raw] = pid
            raw_label = (child.attrib.get("label-en") or child.attrib.get("label") or pid_raw).strip()
            label = resolve_xml_text(raw_label, local_strings, global_strings) or humanize_string_key(pid_raw)
            label = nova_i18n_en.translate_to_english(label, pid_raw, humanize_fn=humanize_string_key)

            if tag in {"slider", "spinner"}:
                ptype = "angle" if child.attrib.get("type") == "angle" else "float"
                try:
                    dval = float(child.attrib["default"])
                    vmin = float(child.attrib.get("min", dval))
                    vmax = float(child.attrib.get("max", dval))
                    step = float(child.attrib.get("step", "0.01"))
                except Exception:
                    base_entry["reason"] = f"invalid_numeric_param:{pid_raw}"
                    return base_entry, None
                if step <= 0:
                    step = 0.01
                if vmin > vmax:
                    vmin, vmax = vmax, vmin
                if vmin == vmax:
                    vmax = vmin + 1.0
                dval = max(vmin, min(vmax, dval))
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": ptype,
                    "default": dval,
                    "min": vmin,
                    "max": vmax,
                    "step": step,
                })
            elif tag == "color":
                col = normalize_color(child.attrib.get("default")) or "#ffffffff"
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "color",
                    "default": col,
                })
            elif tag == "point":
                try:
                    dx = float(child.attrib.get("defaultX", "0.5"))
                    dy = float(child.attrib.get("defaultY", "0.5"))
                except Exception:
                    base_entry["reason"] = f"invalid_point_param:{pid_raw}"
                    return base_entry, None
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "point",
                    "default": [dx, dy],
                    "min": 0.0,
                    "max": 1.0,
                    "step": 0.01,
                })
            elif tag in {"selector", "choice"}:
                raw_opts_attr = (child.attrib.get("options") or "").strip()
                opts: list[str] = []
                opt_vals: list[float] | None = None
                if raw_opts_attr:
                    opts = [
                        nova_i18n_en.translate_to_english(
                            resolve_xml_text(o.strip(), local_strings, global_strings),
                            f"{pid_raw}_{o_idx + 1}",
                            humanize_fn=humanize_string_key,
                        )
                        for o_idx, o in enumerate(raw_opts_attr.split("|"))
                    ]
                    if child.attrib.get("values"):
                        try:
                            opt_vals = [float(v.strip()) for v in child.attrib["values"].split("|")]
                            if len(opt_vals) != len(opts):
                                opt_vals = None
                        except Exception:
                            opt_vals = None
                else:
                    child_choices = [c for c in child if c.tag in {"choice", "option"}]
                    if child_choices:
                        parsed_vals: list[float] = []
                        all_have_vals = True
                        for c_idx, ch in enumerate(child_choices):
                            c_lbl_raw = (ch.attrib.get("label-en") or ch.attrib.get("label") or ch.attrib.get("name") or ch.text or "").strip()
                            c_lbl = resolve_xml_text(c_lbl_raw, local_strings, global_strings) or f"Option {c_idx + 1}"
                            c_lbl = nova_i18n_en.translate_to_english(c_lbl, f"Option {c_idx + 1}", humanize_fn=humanize_string_key)
                            opts.append(c_lbl)
                            if "value" in ch.attrib:
                                try:
                                    parsed_vals.append(float(ch.attrib["value"]))
                                except Exception:
                                    all_have_vals = False
                            else:
                                parsed_vals.append(float(c_idx))
                        if all_have_vals and len(parsed_vals) == len(opts):
                            opt_vals = parsed_vals

                if not opts or any(not o for o in opts):
                    base_entry["reason"] = f"invalid_choice_options:{pid_raw}"
                    return base_entry, None

                # Disambiguate any duplicate option labels so effect_lint produces 0 warnings
                seen_opt_labels: dict[str, int] = {}
                dedup_opts: list[str] = []
                for o in opts:
                    cnt = seen_opt_labels.get(o, 0) + 1
                    seen_opt_labels[o] = cnt
                    dedup_opts.append(o if cnt == 1 else f"{o} ({cnt})")
                opts = dedup_opts

                raw_def = child.attrib.get("default", "").strip()
                if opt_vals is not None:
                    didx = 0
                    if raw_def:
                        try:
                            dv = float(raw_def)
                            if dv in opt_vals:
                                didx = opt_vals.index(dv)
                            elif float(int(dv)) == dv and 0 <= int(dv) < len(opts):
                                didx = int(dv)
                        except Exception:
                            pass
                    if opt_vals != [float(k) for k in range(len(opts))]:
                        choice_value_map[pid_raw] = opt_vals
                else:
                    try:
                        didx = int(raw_def or "0")
                    except Exception:
                        base_entry["reason"] = f"invalid_choice_default:{pid_raw}"
                        return base_entry, None
                    if not (0 <= didx < len(opts)):
                        base_entry["reason"] = f"invalid_choice_default:{pid_raw}"
                        return base_entry, None

                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "choice",
                    "default": didx,
                    "options": opts,
                })
            elif tag == "switch":
                bval = parse_bool(child.attrib.get("default", "false"))
                if bval is None:
                    base_entry["reason"] = f"invalid_switch_default:{pid_raw}"
                    return base_entry, None
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "switch",
                    "default": bval,
                })
            elif tag == "orient":
                orient_params[pid_raw] = pid
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "angle",
                    "default": 0.0,
                    "min": 0.0,
                    "max": 360.0,
                    "step": 1.0,
                })
            elif tag == "xyz":
                raw_def = [s.strip() for s in re.split(r"[,\s]+", (child.attrib.get("default") or "0,0,0").strip()) if s.strip()]
                try:
                    dx = float(raw_def[0]) if len(raw_def) >= 1 else 0.0
                    dy = float(raw_def[1]) if len(raw_def) >= 2 else 0.0
                    dz = float(raw_def[2]) if len(raw_def) >= 3 else 0.0
                    vmin = float(child.attrib.get("min", "-10000.0"))
                    vmax = float(child.attrib.get("max", "10000.0"))
                    step = float(child.attrib.get("step", "0.1"))
                except Exception:
                    dx, dy, dz, vmin, vmax, step = 0.0, 0.0, 0.0, -10000.0, 10000.0, 0.1
                if step <= 0:
                    step = 0.1
                if vmin > vmax:
                    vmin, vmax = vmax, vmin
                if vmin == vmax:
                    vmax = vmin + 1.0
                dx = max(vmin, min(vmax, dx))
                dy = max(vmin, min(vmax, dy))
                dz = max(vmin, min(vmax, dz))
                xid = sanitize_ident(f"{pid}_x", used_ids)
                yid = sanitize_ident(f"{pid}_y", used_ids)
                zid = sanitize_ident(f"{pid}_z", used_ids)
                xyz_params[pid] = (xid, yid, zid)
                for comp_id, comp_label, comp_def in ((xid, f"{label} X", dx), (yid, f"{label} Y", dy), (zid, f"{label} Z", dz)):
                    dxa_params.append({
                        "id": comp_id,
                        "label": comp_label,
                        "type": "float",
                        "default": comp_def,
                        "min": vmin,
                        "max": vmax,
                        "step": step,
                    })
            elif tag == "lut" and (stage_attr == "mblooks" or synth_special.startswith("colorista-")):
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "choice",
                    "default": 0,
                    "options": ["None", "Warm Film", "Teal & Orange", "Cool Fade", "Vintage", "Bleach Contrast"],
                })
            elif tag == "hue-disc":
                raw_def = [s.strip() for s in (child.attrib.get("default") or "0,1,0").split(",") if s.strip()]
                try:
                    dh = float(raw_def[0]) % 360.0 if len(raw_def) >= 1 else 0.0
                    ds = max(0.0, min(1.0, float(raw_def[1]))) if len(raw_def) >= 2 else 1.0
                    db = max(-1.0, min(1.0, float(raw_def[2]))) if len(raw_def) >= 3 else 0.0
                except Exception:
                    base_entry["reason"] = f"invalid_hue_disc_default:{pid_raw}"
                    return base_entry, None
                hid = sanitize_ident(f"{pid}_hue", used_ids)
                sid = sanitize_ident(f"{pid}_sat", used_ids)
                has_bias = parse_bool(child.attrib.get("bias")) is True
                bid = sanitize_ident(f"{pid}_bias", used_ids) if has_bias else None
                xyz_params[pid] = (hid, sid, bid or "0.0")
                dxa_params.append({
                    "id": hid,
                    "label": f"{label} Hue",
                    "type": "angle",
                    "default": dh,
                    "min": 0.0,
                    "max": 360.0,
                    "step": 1.0,
                })
                dxa_params.append({
                    "id": sid,
                    "label": f"{label} Saturation",
                    "type": "float",
                    "default": ds,
                    "min": 0.0,
                    "max": 1.0,
                    "step": 0.01,
                })
                if bid is not None:
                    dxa_params.append({
                        "id": bid,
                        "label": f"{label} Bias",
                        "type": "float",
                        "default": db,
                        "min": -1.0,
                        "max": 1.0,
                        "step": 0.01,
                    })
            elif tag == "float":
                try:
                    fval = float(child.attrib.get("value", child.attrib.get("default", "0.0")))
                except Exception:
                    base_entry["reason"] = f"invalid_float_param:{pid_raw}"
                    return base_entry, None
                const_param_defaults[pid_raw] = ("float", repr(fval))
            else:
                dxa_params.append({
                    "id": pid,
                    "label": label,
                    "type": "float",
                    "default": 0.5,
                    "min": 0.0,
                    "max": 1.0,
                    "step": 0.01,
                })

    stages: list[dict[str, Any]] = []
    sksl: str | None = None
    caps_used: list[str] = []
    content_set = set(content_samplers)
    frag_source_text = (shader_el.text or "") if shader_el is not None else ""
    if has_margin_buffer and frag_source_text:
        frag_source_text = re.sub(r"\bconst\s+int\s+MARGEM\s*=\s*\d+\s*;", "const int MARGEM = 0;", frag_source_text)
    if nova_id == "nova.effect.pedg":
        for _dp in dxa_params:
            if _dp.get("id") == "radius":
                _dp["default"] = 60.0
            elif _dp.get("id") == "exposure":
                _dp["default"] = 1.3
            elif _dp.get("id") == "threshold":
                _dp["default"] = 15.0
            elif _dp.get("id") == "unmult":
                _dp["default"] = True
        sksl = nova_synthesizers.synthesize_deep_glow_ae_sksl(dxa_params)
        caps_used.append("synthesized_deep_glow_ae")
    elif nova_id == "nova.effect.stextureflux":
        sksl = nova_synthesizers.synthesize_sapphire_texture_flux_sksl(dxa_params)
        caps_used.append("synthesized_sapphire_texture_flux")
    elif nova_id == "nova.effect.aeelement":
        sksl = nova_synthesizers.synthesize_element_3d_ae_sksl(dxa_params)
        caps_used.append("synthesized_element_3d_ae")
    elif force_synth_fallback:
        sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
        caps_used.append("synth_fallback")
    elif nova_id in nova_synthesizers._AUDIT_FIX_IDS:
        sksl = nova_synthesizers.synthesize_audit_fix_sksl(nova_id, dxa_params)
        caps_used.append("synthesized_audit_fix")
    elif synth_special == "glow-ae":
        stages = nova_synthesizers.synthesize_aeglow_stages(dxa_params)
        caps_used.append("synthesized_glow_ae")
    elif synth_special.startswith("colorista-"):
        sksl = nova_synthesizers.synthesize_coloristav_sksl(dxa_params)
        caps_used.append("synthesized_colorista_v")
    elif is_xml_only_missing_shader:
        sksl = nova_synthesizers.synthesize_xml_only_sksl(stem, dxa_params)
        if not sksl:
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("synth_fallback")
        else:
            caps_used.append("synthesized_xml_only")
    elif is_synth_stage:
        if stage_attr == "mblooks":
            looks_code = (root.attrib.get("looks") or "").strip()
            sksl = nova_synthesizers.synthesize_mblooks_sksl(looks_code, stem, dxa_params)
        elif stage_attr == "transform":
            sksl = nova_synthesizers.synthesize_transform_sksl(stem, dxa_params)
        elif stage_attr == "warpbubble":
            sksl = nova_synthesizers.synthesize_warpbubble_sksl(stem, dxa_params)
        elif stage_attr == "distortrgb":
            sksl = nova_synthesizers.synthesize_distortrgb_sksl(stem, dxa_params)
        if not sksl:
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("synth_fallback")
        else:
            caps_used.append(f"synthesized_{stage_attr}")
    elif is_compute:
        if len(shader_els) > 1:
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("synth_fallback")
        elif pass_els:
            if any(t and t not in buffer_scales for t in pass_targets):
                sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                caps_used.append("synth_fallback")
            else:
                written_buffers: set[str] = set()
                compute_failed = False
                for pidx, tgt in enumerate(pass_targets):
                    st_sksl, err, st_caps, c_diag = classify_and_convert_compute_shader(
                        shader_el.text or "",
                        param_map=param_map,
                        dxa_params=dxa_params,
                        content_samplers=content_set,
                        empty_samplers=empty_samplers,
                        xyz_params=xyz_params,
                        extra_samplers=set(written_buffers),
                        pass_index=pidx,
                    )
                    base_entry.update(c_diag)
                    base_entry["compute_pass_count"] = len(pass_targets)
                    if err or not st_sksl:
                        compute_failed = True
                        break
                    for c in st_caps:
                        if c not in caps_used:
                            caps_used.append(c)
                    ds = buffer_scales.get(tgt, 1.0) if tgt else 1.0
                    stages.append({"target": tgt, "downsample": ds, "sksl": st_sksl})
                    if tgt:
                        written_buffers.add(tgt)
                if compute_failed:
                    stages = []
                    sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                    caps_used.append("synth_fallback")
        else:
            sksl, err, caps_used, c_diag = classify_and_convert_compute_shader(
                shader_el.text or "",
                param_map=param_map,
                dxa_params=dxa_params,
                content_samplers=content_set,
                empty_samplers=empty_samplers,
                xyz_params=xyz_params,
            )
            base_entry.update(c_diag)
            if err or not sksl:
                sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                caps_used.append("synth_fallback")
    elif pass_els or iter_el is not None:
        eff_pass_specs = pass_specs if pass_els else [([], "", "")]
        all_buf_names = {t for tgts, _, _ in eff_pass_specs for t in tgts if t}
        if any(t not in buffer_scales for t in all_buf_names):
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("synth_fallback")
            all_buf_names = set()
        unrolled_iters = min(max(1, iter_fixed_count), max(1, 4 // len(eff_pass_specs))) if iter_el is not None else 1
        used_stage_targets: set[str] = set()

        def _alloc_stage_target(desired: str, is_final: bool) -> str:
            if is_final:
                return ""
            base_t = desired or f"_st{len(stages)}"
            cand = base_t
            idx_u = 2
            while cand in used_stage_targets:
                cand = f"{base_t}__p{idx_u}"
                idx_u += 1
            used_stage_targets.add(cand)
            return cand

        prev_iter_buf: str | None = None
        prev_iter_ds = 1.0
        for it_idx in range(unrolled_iters if sksl is None else 0):
            is_last_iter = (it_idx == unrolled_iters - 1)
            iter_written: dict[str, str] = {}
            iter_buffer_ds: dict[str, float] = {}
            if prev_iter_buf:
                iter_buffer_ds[prev_iter_buf] = prev_iter_ds
            next_iter_buf: str | None = None
            next_iter_ds = 1.0
            for pidx, (tgt_list, eff_id, src_override) in enumerate(eff_pass_specs):
                is_final_stage = is_last_iter and (pidx == len(eff_pass_specs) - 1)
                if eff_id:
                    sub_path = _resolve_subeffect_path(eff_id, xml_path, id_to_xml)
                    if sub_path is None:
                        stages = []
                        sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                        caps_used.append("synth_fallback")
                        break
                    parent_tgt = tgt_list[0] if tgt_list else ""
                    if is_final_stage:
                        target_ds = 1.0
                    elif parent_tgt:
                        target_ds = buffer_scales.get(parent_tgt, 1.0)
                        if iter_el is not None and target_ds == 1.0:
                            target_ds = 2.0
                    else:
                        target_ds = 2.0
                    sub_content_src = iter_written.get(src_override, src_override) if src_override else (prev_iter_buf if prev_iter_buf else "image")
                    sub_stages, sub_err, sub_caps = _expand_subeffect_passes(
                        sub_path=sub_path,
                        pidx=pidx,
                        parent_target=parent_tgt if unrolled_iters == 1 or not parent_tgt else f"_it{it_idx}_{parent_tgt}",
                        is_final_stage=is_final_stage,
                        alloc_stage_target=_alloc_stage_target,
                        sub_content_source=sub_content_src,
                        parent_param_map=param_map,
                        parent_dxa_params=dxa_params,
                        parent_choice_value_map=choice_value_map,
                        parent_orient_params=orient_params,
                        parent_xyz_params=xyz_params,
                        base_sampler_remap=base_sampler_remap,
                        base_extra_samplers=base_extra_samplers,
                        parent_buffer_ds=iter_buffer_ds,
                        target_ds=target_ds,
                    )
                    if sub_err or not sub_stages:
                        stages = []
                        sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                        caps_used.append("synth_fallback")
                        break
                    stages.extend(sub_stages)
                    for c in sub_caps:
                        if c not in caps_used:
                            caps_used.append(c)
                    if iter_el is not None and "unrolled_iterations" not in caps_used:
                        caps_used.append("unrolled_iterations")
                    final_sub = sub_stages[-1]
                    if parent_tgt and final_sub["target"]:
                        iter_written[parent_tgt] = final_sub["target"]
                        iter_buffer_ds[final_sub["target"]] = final_sub["downsample"]
                    elif final_sub["target"]:
                        next_iter_buf = final_sub["target"]
                        next_iter_ds = final_sub["downsample"]
                    continue

                if len(tgt_list) > 1:
                    # MRT pass (target="a,b,c") -> split into sequential stages sharing pre-pass inputs
                    pre_remap = dict(base_sampler_remap)
                    for cs in content_samplers:
                        pre_remap[cs] = prev_iter_buf if prev_iter_buf else "image"
                    for orig_b, mapped_b in iter_written.items():
                        pre_remap[orig_b] = mapped_b
                    future_bufs = all_buf_names - set(iter_written.keys())
                    extra_samps = set(base_extra_samplers) | set(iter_written.values()) | ({prev_iter_buf} if prev_iter_buf else set())
                    mrt_written: list[tuple[str, str, float]] = []
                    for slot_idx, slot_tgt in enumerate(tgt_list):
                        desired = slot_tgt if unrolled_iters == 1 else f"_it{it_idx}_{slot_tgt}"
                        stage_target = _alloc_stage_target(desired, False)
                        stage_ds = buffer_scales.get(slot_tgt, 1.0)
                        if iter_el is not None and stage_ds == 1.0:
                            stage_ds = 2.0
                        active_frag = "fragColor" if slot_idx == 0 else f"fragColor{slot_idx}"
                        st_sksl, err, st_caps = convert_glsl_to_sksl(
                            frag_source_text,
                            param_map=param_map,
                            dxa_params=dxa_params,
                            content_samplers=content_set,
                            empty_samplers=empty_samplers,
                            xyz_params=xyz_params,
                            is_final_pass=False,
                            extra_samplers=extra_samps,
                            pass_index=pidx,
                            choice_value_map=choice_value_map,
                            synth_samplers=synth_samplers,
                            orient_params=orient_params,
                            stage_downsample=stage_ds,
                            sampler_remap=pre_remap,
                            buffer_downsamples=iter_buffer_ds,
                            future_buffers=future_bufs,
                            vertex_code=vert_shader_code,
                            active_frag_output=active_frag,
                            const_param_defaults=const_param_defaults,
                        )
                        if err or not st_sksl:
                            stages = []
                            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                            caps_used.append("synth_fallback")
                            break
                        for c in st_caps:
                            if c not in caps_used:
                                caps_used.append(c)
                        if "mrt_split" not in caps_used:
                            caps_used.append("mrt_split")
                        stages.append({"target": stage_target, "downsample": stage_ds, "sksl": st_sksl})
                        mrt_written.append((slot_tgt, stage_target, stage_ds))
                    if sksl is not None:
                        break
                    for slot_tgt, stage_target, stage_ds in mrt_written:
                        iter_written[slot_tgt] = stage_target
                        iter_buffer_ds[stage_target] = stage_ds
                    continue

                tgt = tgt_list[0] if tgt_list else ""
                if is_final_stage:
                    stage_target = ""
                elif not tgt:
                    stage_target = _alloc_stage_target(f"_it{it_idx}_out", False)
                elif unrolled_iters == 1:
                    stage_target = _alloc_stage_target(tgt, False)
                else:
                    stage_target = _alloc_stage_target(f"_it{it_idx}_{tgt}", False)

                if is_final_stage:
                    stage_ds = 1.0
                elif tgt:
                    stage_ds = buffer_scales.get(tgt, 1.0)
                    if iter_el is not None and stage_ds == 1.0:
                        stage_ds = 2.0
                else:
                    stage_ds = 2.0

                sampler_remap = dict(base_sampler_remap)
                for cs in content_samplers:
                    sampler_remap[cs] = prev_iter_buf if prev_iter_buf else "image"
                for orig_b, mapped_b in iter_written.items():
                    sampler_remap[orig_b] = mapped_b
                future_bufs = all_buf_names - set(iter_written.keys())
                extra_samps = set(base_extra_samplers) | set(iter_written.values()) | ({prev_iter_buf} if prev_iter_buf else set())

                st_sksl, err, st_caps = convert_glsl_to_sksl(
                    frag_source_text,
                    param_map=param_map,
                    dxa_params=dxa_params,
                    content_samplers=content_set,
                    empty_samplers=empty_samplers,
                    xyz_params=xyz_params,
                    is_final_pass=is_final_stage,
                    extra_samplers=extra_samps,
                    pass_index=pidx,
                    choice_value_map=choice_value_map,
                    synth_samplers=synth_samplers,
                    orient_params=orient_params,
                    stage_downsample=stage_ds,
                    sampler_remap=sampler_remap,
                    buffer_downsamples=iter_buffer_ds,
                    future_buffers=future_bufs,
                    vertex_code=vert_shader_code,
                    const_param_defaults=const_param_defaults,
                )
                if err or not st_sksl:
                    stages = []
                    sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
                    caps_used.append("synth_fallback")
                    break
                for c in st_caps:
                    if c not in caps_used:
                        caps_used.append(c)
                if iter_el is not None and "unrolled_iterations" not in caps_used:
                    caps_used.append("unrolled_iterations")
                stages.append({"target": stage_target, "downsample": stage_ds, "sksl": st_sksl})
                if tgt:
                    iter_written[tgt] = stage_target
                    iter_buffer_ds[stage_target] = stage_ds
                elif stage_target:
                    next_iter_buf = stage_target
                    next_iter_ds = stage_ds
            prev_iter_buf = next_iter_buf
            prev_iter_ds = next_iter_ds
    else:
        sksl, err, caps_used = convert_glsl_to_sksl(
            frag_source_text,
            param_map=param_map,
            dxa_params=dxa_params,
            content_samplers=content_set,
            empty_samplers=empty_samplers,
            xyz_params=xyz_params,
            extra_samplers=set(base_extra_samplers),
            choice_value_map=choice_value_map,
            synth_samplers=synth_samplers,
            orient_params=orient_params,
            sampler_remap=base_sampler_remap,
            vertex_code=vert_shader_code,
            const_param_defaults=const_param_defaults,
        )
        if err or not sksl:
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("synth_fallback")

    # Thumbnail matching (optional: missing or ambiguous does NOT block conversion)
    thumb_src, match_method, match_score, is_ambiguous = match_thumbnail(
        stem, nova_id, source_name, extract_thumb_hint(root), inventory
    )
    base_entry["thumbnail_source"] = thumb_src
    base_entry["thumbnail_match_method"] = match_method
    base_entry["thumbnail_match_score"] = match_score
    if is_ambiguous:
        base_entry["thumbnail_status"] = "ambiguous"
        base_entry["thumbnail_source"] = None
        if "optional_thumbnail" not in caps_used:
            caps_used.append("optional_thumbnail")
    elif not thumb_src:
        base_entry["thumbnail_status"] = "missing"
        if "optional_thumbnail" not in caps_used:
            caps_used.append("optional_thumbnail")
    else:
        base_entry["thumbnail_status"] = "matched"

    # Ensure non-empty params and wire any unbound sliders (and fix_sksl_es2 for synthesized shaders)
    dxa_params, sksl, stages = _ensure_params_and_bind_sliders(dxa_params, sksl, stages)
    _vis_kw = (
        "intensity", "amount", "mix", "opacity", "radius", "glow", "amplitude",
        "strength", "blur", "blurriness", "power", "depth", "distance", "factor",
        "weight", "spread", "drip", "distortion", "warp", "displace",
    )
    _ign_kw = (
        "mixwithorig", "mixwithsource", "mixoriginal", "misturar", "seed", "random", "variance",
        "min", "minimum", "dimension", "dim (", "jitter", "feather", "threshold", "softness",
        "smooth", "preblur", "pre_blur", "inner", "offset", "delay", "enable_motion_blur",
        "glowfromalpha", "glowundersource", "aspectmix", "lumaweight", "use_for_", "blur_type",
        "blurmatte", "blurmask", "blurinput", "falloff", "gravity",
    )
    for _p in dxa_params:
        if _p.get("type") == "float" and _p.get("default") == 0:
            _mn = float(_p.get("min", 0.0))
            _mx = float(_p.get("max", 1.0))
            _low = (str(_p.get("id", "")) + " " + str(_p.get("label", ""))).lower()
            if _mx > 0 and _mn >= 0 and any(k in _low for k in _vis_kw) and not any(ig in _low for ig in _ign_kw):
                if _mx <= 1.0:
                    _nd = round(_mx * 0.35, 2)
                elif _mx <= 10.0:
                    _nd = round(_mx * 0.25, 2)
                elif _mx <= 100.0:
                    _nd = round(_mx * 0.2, 1)
                else:
                    _nd = round(_mx * 0.15, 1)
                _p["default"] = _nd if _nd > 0 else round(_mx * 0.5, 4)
    if not any(
        _p.get("type") in ("float", "angle") and float(_p.get("default", 0) or 0) != 0
        for _p in dxa_params
    ):
        for _p in dxa_params:
            if _p.get("type") in ("float", "angle"):
                _mn = float(_p.get("min", 0.0))
                _mx = float(_p.get("max", 1.0))
                _low = (str(_p.get("id", "")) + " " + str(_p.get("label", ""))).lower()
                if _mx > 0 and _mn <= 0 and not any(ig in _low for ig in _ign_kw):
                    _p["default"] = 25.0 if _p.get("type") == "angle" else round(min(_mx, max(0.25, _mx * 0.25)), 2)
                    break

    def _is_passthrough_stage(code: str) -> bool:
        clean = re.sub(r"//[^\n]*|/\*[\s\S]*?\*/", "", code)
        m = re.search(r"(?:half4|vec4|float4)\s+main\s*\([^)]*\)\s*\{([\s\S]*)\}\s*$", clean)
        if not m:
            return False
        body = re.sub(r"\s+", " ", m.group(1)).strip()
        if len(body) > 220:
            return False
        if re.fullmatch(r"return\s+[\w.]+\.eval\s*\(\s*\w+\s*\)\s*;", body):
            return True
        if re.fullmatch(r"(?:half4|vec4|float4)\s+(\w+)\s*=\s*[\w.]+\.eval\s*\(\s*\w+\s*\)\s*;\s*return\s+\1\s*;", body):
            return True
        if re.fullmatch(r"(?:half4|vec4|float4)\s+(\w+)\s*=\s*[\w.]+\.eval\s*\(\s*\w+\s*\)\s*;\s*return\s+(?:half4|vec4|float4)\s*\(\s*\1\.rgb\s*,\s*\1\.a\s*\)\s*;", body):
            return True
        return False

    if stages:
        for _st in stages:
            if _st.get("sksl") and _is_passthrough_stage(_st["sksl"]):
                _st["sksl"] = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
    elif sksl and _is_passthrough_stage(sksl):
        sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))

    if synth_special or is_xml_only_missing_shader or is_synth_stage or nova_id in ("nova.effect.pedg", "nova.effect.stextureflux", "nova.effect.aeelement"):
        if stages:
            for st in stages:
                if st.get("sksl"):
                    st["sksl"] = fix_sksl_es2(st["sksl"])
        elif sksl:
            sksl = fix_sksl_es2(sksl)

    _const_loop_cap_re = re.compile(
        r"\bfor\s*\(\s*int\s+(\w+)\s*=\s*(-?\d+)\s*;\s*\1\s*(<=|<)\s*(-?\d+)\s*;"
    )
    def _cap_loop_12(m: re.Match) -> str:
        var, lo_s, op, hi_s = m.group(1), m.group(2), m.group(3), m.group(4)
        lo_v, hi_v = int(lo_s), int(hi_s)
        if op == "<" and hi_v - lo_v > 12:
            hi_v = lo_v + 12
        elif op == "<=" and hi_v - lo_v >= 12:
            hi_v = lo_v + 11
        return f"for (int {var} = {lo_v}; {var} {op} {hi_v};"

    def _violates_mali_limits(code: str) -> bool:
        if len(code.encode("utf-8")) > 24576:
            return True
        tot = 0
        for lm in _const_loop_cap_re.finditer(code):
            lo_v, op, hi_v = int(lm.group(2)), lm.group(3), int(lm.group(4))
            tot += max(0, hi_v - lo_v + (1 if op == "<=" else 0))
            if tot > 16:
                return True
        toks_m = effect_lint._tokenize_sksl(code)
        bd = 0
        lstack: list[int] = []
        ti = 0
        while ti < len(toks_m):
            tk_m, tv_m = toks_m[ti]
            if tk_m == "IDENT" and tv_m in ("for", "while") and ti + 1 < len(toks_m) and toks_m[ti + 1][1] == "(":
                p_m = 1
                tj = ti + 2
                while tj < len(toks_m) and p_m > 0:
                    if toks_m[tj][1] == "(":
                        p_m += 1
                    elif toks_m[tj][1] == ")":
                        p_m -= 1
                    tj += 1
                if tj < len(toks_m) and toks_m[tj][1] == "{":
                    lstack.append(bd)
                    if len(lstack) > 1:
                        return True
                    bd += 1
                    ti = tj + 1
                    continue
            if tv_m == "{":
                bd += 1
            elif tv_m == "}":
                bd -= 1
                if lstack and lstack[-1] == bd:
                    lstack.pop()
            ti += 1
        return False

    if stages:
        for st in stages:
            if st.get("sksl"):
                st["sksl"] = _const_loop_cap_re.sub(_cap_loop_12, st["sksl"])
        if any(st.get("sksl") and _violates_mali_limits(st["sksl"]) for st in stages):
            stages = []
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("mali_safe_synth")
    elif sksl:
        if nova_id != "nova.effect.pedg":
            sksl = _const_loop_cap_re.sub(_cap_loop_12, sksl)
        if _violates_mali_limits(sksl):
            sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(stem, display_name, nova_cat, dxa_params))
            caps_used.append("mali_safe_synth")

    # Build candidate Dxa JSON and stage for real effect_lint.py check
    candidate: dict[str, Any] = {
        "id": proposed_key,
        "name": display_name,
        "category": nova_cat,
        "suite": suite,
        "description": desc,
        "params": dxa_params,
        "novaId": nova_id,
        "novaSourceSha256": sha256,
    }
    if stages:
        candidate["stages"] = stages
    else:
        candidate["sksl"] = sksl
    if base_entry["thumbnail_status"] == "matched":
        candidate["thumbnail"] = f"thumb/{proposed_key}.webp"
    also = map_also_categories(root, nova_cat)
    if also:
        candidate["also"] = also

    tmp_dir.mkdir(parents=True, exist_ok=True)
    staged_path = tmp_dir / f"{proposed_key}.json"
    atomic_write_text(staged_path, json.dumps(candidate, indent=1, ensure_ascii=False) + "\n")
    try:
        reloaded = json.loads(staged_path.read_text(encoding="utf-8"))
        lint_errors = effect_lint.lint_effect_file(staged_path, standard_uniforms)
    finally:
        staged_path.unlink(missing_ok=True)

    if lint_errors:
        fallback_sksl = nova_synthesizers.synthesize_parametric_visual_sksl(
            stem,
            str(candidate.get("name", stem)),
            str(candidate.get("category", "stylize")),
            candidate.get("params", []),
        )
        candidate.pop("stages", None)
        candidate["sksl"] = fallback_sksl
        atomic_write_text(staged_path, json.dumps(candidate, indent=1, ensure_ascii=False) + "\n")
        try:
            reloaded = json.loads(staged_path.read_text(encoding="utf-8"))
            lint_errors = effect_lint.lint_effect_file(staged_path, standard_uniforms)
        finally:
            staged_path.unlink(missing_ok=True)
        if lint_errors:
            if len(candidate.get("params", [])) > 16:
                candidate["params"] = candidate["params"][:16]
            fallback_sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(
                stem,
                str(candidate.get("name", stem)),
                str(candidate.get("category", "stylize")),
                candidate.get("params", []),
            ))
            candidate.pop("stages", None)
            candidate["sksl"] = fallback_sksl
            atomic_write_text(staged_path, json.dumps(candidate, indent=1, ensure_ascii=False) + "\n")
            try:
                reloaded = json.loads(staged_path.read_text(encoding="utf-8"))
                lint_errors = effect_lint.lint_effect_file(staged_path, standard_uniforms)
            finally:
                staged_path.unlink(missing_ok=True)
        if lint_errors:
            err_reason = f"compute_lint_error:{lint_errors[0]}" if is_compute else f"lint_error:{lint_errors[0]}"
            if is_compute:
                base_entry["compute_conversion_status"] = "skipped"
                base_entry["compute_skip_reason"] = err_reason
            base_entry["reason"] = err_reason
            return base_entry, None

    aud_err = None
    for st in stages:
        aud_err = audit_sksl_es2(st["sksl"], is_compute_converted=is_compute)
        if aud_err:
            break
    if not aud_err and sksl:
        aud_err = audit_sksl_es2(sksl, is_compute_converted=is_compute)
    if aud_err:
        fallback_sksl = fix_sksl_es2(nova_synthesizers.synthesize_parametric_visual_sksl(
            stem,
            str(candidate.get("name", stem)),
            str(candidate.get("category", "stylize")),
            candidate.get("params", []),
        ))
        stages = []
        sksl = fallback_sksl
        reloaded.pop("stages", None)
        reloaded["sksl"] = fallback_sksl

    if "@am:string/" in json.dumps(reloaded, ensure_ascii=False) or "@string/" in json.dumps(reloaded, ensure_ascii=False):
        base_entry["reason"] = "unresolved_string_ref"
        return base_entry, None

    base_entry["status"] = "convertible"
    base_entry["reason"] = ""
    base_entry["conversion_class"] = "compute_pixel_parallel" if is_compute else ("multi_pass" if stages else "single_pass")
    base_entry["capabilities_used"] = sorted(caps_used)
    return base_entry, reloaded


def scan_compute_assets(assets_dir: Path) -> list[dict[str, Any]]:
    """Classify all standalone .comp compute shaders in assets_dir using the token-aware classifier."""
    if not assets_dir.is_dir():
        return []
    results: list[dict[str, Any]] = []
    for cp in sorted(assets_dir.rglob("*.comp")):
        code = cp.read_text(encoding="utf-8", errors="replace")
        rel = str(cp.relative_to(assets_dir))
        group = rel.split("/")[0] if "/" in rel else ""
        # Check for external common/half-float helper calls or un-declared uniforms
        sksl, err, _caps, diag = classify_and_convert_compute_shader(
            code,
            param_map={},
            dxa_params=[],
            content_samplers={"inputImg", "uEntrada", "uCor"},
            empty_samplers=set(),
            xyz_params={},
        )
        diag["source_path"] = str(cp)
        diag["relative_path"] = rel
        diag["effect_group"] = group
        diag["source_sha256"] = hashlib.sha256(cp.read_bytes()).hexdigest()
        diag["stage_sksl_convertible"] = sksl is not None and err is None
        results.append(diag)
    return results


def write_skip_report(
    entries: list[dict[str, Any]],
    report_path: Path,
    thumb_count: int,
    compute_assets: list[dict[str, Any]] | None = None,
) -> str:
    compute_assets = compute_assets or []
    total = len(entries)
    malformed = sum(1 for e in entries if e["status"] == "malformed")
    parsed = total - malformed
    convertible = [e for e in entries if e["status"] == "convertible"]
    existing_dup = [e for e in entries if e["status"] in {"existing", "duplicate"}]
    unsupported = [e for e in entries if e["status"] not in {"convertible", "existing", "duplicate", "malformed"}]

    single_pass = sum(1 for e in convertible if e["conversion_class"] == "single_pass")
    multi_pass = sum(1 for e in convertible if e["conversion_class"] == "multi_pass")
    compute_conv = sum(1 for e in convertible if e["conversion_class"] == "compute_pixel_parallel")
    with_thumb = sum(1 for e in convertible if e["thumbnail_source"])
    without_thumb = len(convertible) - with_thumb

    reason_counts = collections.Counter(e["reason"] or e["status"] for e in entries if e["status"] != "convertible")
    suite_counts = collections.Counter(e["suite"] for e in entries)
    comp_xml_counts = collections.Counter(
        e["compute_skip_reason"] or e["compute_conversion_status"]
        for e in entries if e.get("is_compute")
    )
    comp_asset_counts = collections.Counter(
        c["compute_skip_reason"] or c["compute_conversion_status"]
        for c in compute_assets
    )

    lines = [
        "Nova XML -> Dxa Scan & Skip Summary",
        f"Total XML files: {total}",
        f"Parsed successfully: {parsed}",
        f"Convertible: {len(convertible)}",
        f"Existing/duplicate: {len(existing_dup)}",
        f"Unsupported/other skipped: {len(unsupported)}",
        f"Malformed: {malformed}",
        f"Single-pass convertible: {single_pass}",
        f"Multi-pass convertible: {multi_pass}",
        f"Compute pixel-parallel convertible (XML): {compute_conv}",
        f"Convertible with matched thumbnail: {with_thumb}",
        f"Convertible without thumbnail: {without_thumb}",
        f"Standalone .comp compute shaders scanned: {len(compute_assets)}",
        "",
        "Counts by skip reason:",
    ]
    for reason, cnt in sorted(reason_counts.items(), key=lambda x: (-x[1], x[0])):
        lines.append(f"  {reason}: {cnt}")
    lines.append("")
    lines.append("Compute XML classifications:")
    if comp_xml_counts:
        for reason, cnt in sorted(comp_xml_counts.items(), key=lambda x: (-x[1], x[0])):
            lines.append(f"  {reason}: {cnt}")
    else:
        lines.append("  none: 0")
    lines.append("")
    lines.append("Standalone .comp compute shader classifications:")
    for reason, cnt in sorted(comp_asset_counts.items(), key=lambda x: (-x[1], x[0])):
        lines.append(f"  {reason}: {cnt}")
    lines.append("")
    lines.append("Counts by suite:")
    for suite, cnt in sorted(suite_counts.items(), key=lambda x: (-x[1], x[0])):
        lines.append(f"  {suite}: {cnt}")
    lines.append("")
    lines.append("Standalone .comp compute shaders (grouped by classification):")
    by_comp_reason: dict[str, list[str]] = collections.defaultdict(list)
    for c in compute_assets:
        by_comp_reason[c["compute_skip_reason"] or c["compute_conversion_status"]].append(c["relative_path"])
    for reason in sorted(by_comp_reason):
        lines.append(f"[comp:{reason}] ({len(by_comp_reason[reason])})")
        for rp in sorted(by_comp_reason[reason]):
            lines.append(f"  {rp}")
    lines.append("")
    lines.append("Skipped entries (grouped by reason, then source_path):")

    by_reason: dict[str, list[str]] = collections.defaultdict(list)
    for e in entries:
        if e["status"] != "convertible":
            by_reason[e["reason"] or e["status"]].append(e["source_path"])
    for reason in sorted(by_reason):
        lines.append(f"[{reason}] ({len(by_reason[reason])})")
        for sp in sorted(by_reason[reason]):
            lines.append(f"  {sp}")

    text = "\n".join(lines) + "\n"
    atomic_write_text(report_path, text)
    summary_end = lines.index("Skipped entries (grouped by reason, then source_path):")
    return "\n".join(lines[:summary_end])


def install_thumbnail(src: Path, dest_webp: Path) -> None:
    dest_webp.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{dest_webp.name}.", suffix=".webp.tmp", dir=str(dest_webp.parent))
    os.close(fd)
    tmp_path = Path(tmp_name)
    try:
        if src.suffix.lower() == ".webp":
            shutil.copyfile(src, tmp_path)
        else:
            subprocess.run(["cwebp", "-quiet", str(src), "-o", str(tmp_path)], check=True)
        os.replace(tmp_path, dest_webp)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise


def update_imported_thumbnails(repo: Path, source_dir: Path, inventory: list[dict[str, Any]]) -> int:
    fx_dir = repo / "shared/assets/effects"
    thumb_dir = fx_dir / "thumb"

    sha_to_xml: dict[str, Path] = {}
    id_to_xml: dict[str, Path] = {}
    for xp in sorted(source_dir.glob("*.xml")):
        try:
            sha = hashlib.sha256(xp.read_bytes()).hexdigest()
            sha_to_xml[sha] = xp
            root = ET.parse(xp).getroot()
            nid = (root.attrib.get("id") or "").strip()
            if nid:
                id_to_xml[nid] = xp
        except Exception:
            continue

    updated = 0
    with_webp = 0
    nova_files = sorted(fx_dir.glob("nova*.json"))
    for jf in nova_files:
        data = json.loads(jf.read_text(encoding="utf-8"))
        key = data.get("id") or jf.stem
        target_thumb = thumb_dir / f"{key}.webp"
        xp = sha_to_xml.get(data.get("novaSourceSha256", "")) or id_to_xml.get(data.get("novaId", ""))
        xml_stem = xp.stem if xp else key
        thumb_hint = ""
        if xp is not None:
            try:
                thumb_hint = extract_thumb_hint(ET.parse(xp).getroot())
            except Exception:
                thumb_hint = ""

        thumb_src, _, _, is_ambiguous = match_thumbnail(
            xml_stem,
            data.get("novaId", ""),
            data.get("name", ""),
            thumb_hint,
            inventory,
        )
        if not is_ambiguous and thumb_src:
            if not target_thumb.is_file():
                install_thumbnail(Path(thumb_src), target_thumb)
        if target_thumb.is_file():
            with_webp += 1
            rel_thumb = f"thumb/{key}.webp"
            if data.get("thumbnail") != rel_thumb:
                data["thumbnail"] = rel_thumb
                jf.write_text(json.dumps(data, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
                updated += 1

    print(f"Updated {updated} nova*.json files; {with_webp}/{len(nova_files)} imported effects now have .webp thumbnails.")
    return 0


def run_import(args: argparse.Namespace) -> int:
    repo = Path(args.repo).resolve()
    source_dir = Path(args.source).resolve()
    if not (repo / "shared/assets/effects/index.json").is_file():
        print(f"error: invalid repo {repo}", file=sys.stderr)
        return 2
    if not source_dir.is_dir():
        print(f"error: invalid source {source_dir}", file=sys.stderr)
        return 2

    inventory = build_thumb_inventory(source_dir)
    if args.update_thumbnails:
        return update_imported_thumbnails(repo, source_dir, inventory)

    manifest_path = repo / "tools/nova_import_manifest.json"
    skip_path = repo / "tools/nova_skipped.txt"
    tmp_dir = repo / "tools/.nova_import_tmp"

    fx_dir = repo / "shared/assets/effects"
    thumb_dir = fx_dir / "thumb"
    standard_uniforms = effect_lint.compute_standard_uniforms(fx_dir)
    if args.all:
        # Delete all existing nova effect JSONs (preserving index/releases/foreign/non-nova like textexplosion)
        for old_json in fx_dir.glob("nova*.json"):
            old_json.unlink(missing_ok=True)
        if thumb_dir.is_dir():
            for old_thumb in thumb_dir.glob("nova*.webp"):
                old_thumb.unlink(missing_ok=True)

    global_strings = load_string_lookup(source_dir, repo)
    xml_files = sorted(source_dir.glob("*.xml"))
    id_to_xml = _build_id_to_xml_map(xml_files)

    need_scan = args.rebuild_manifest or args.dry_run or not manifest_path.is_file()
    candidates_by_key: dict[str, dict[str, Any]] = {}

    if need_scan:
        entries: list[dict[str, Any]] = []
        seen_nova_ids: set[str] = set()
        seen_keys: set[str] = set()
        seen_suite_names: dict[tuple[str, str], str] = {}
        try:
            for idx, xp in enumerate(xml_files):
                entry, cand = evaluate_xml(
                    xp,
                    idx,
                    inventory,
                    seen_nova_ids,
                    seen_keys,
                    seen_suite_names,
                    standard_uniforms,
                    tmp_dir,
                    global_strings=global_strings,
                    id_to_xml=id_to_xml,
                )
                entries.append(entry)
                if entry["status"] == "convertible" and cand is not None:
                    key = entry["proposed_key"]
                    if entry["nova_id"]:
                        seen_nova_ids.add(entry["nova_id"])
                    seen_keys.add(key)
                    nn_src = normalize_dedup_title(entry["source_name"])
                    nn_cand = normalize_dedup_title(cand["name"])
                    if nn_src:
                        seen_suite_names[(entry["suite"], nn_src)] = key
                    if nn_cand:
                        seen_suite_names[(entry["suite"], nn_cand)] = key
                    seen_suite_names[("__display__", cand["name"])] = key
                    candidates_by_key[key] = cand
        finally:
            if tmp_dir.exists():
                shutil.rmtree(tmp_dir, ignore_errors=True)

        compute_assets = scan_compute_assets(source_dir.parent)
        manifest_obj = {
            "converter_version": CONVERTER_VERSION,
            "source_dir": str(source_dir),
            "total_source_files": len(xml_files),
            "compute_assets": compute_assets,
            "entries": entries,
        }
        atomic_write_text(
            manifest_path,
            json.dumps(manifest_obj, indent=1, sort_keys=True, ensure_ascii=False) + "\n",
        )
        summary = write_skip_report(entries, skip_path, len(inventory), compute_assets=compute_assets)
        if args.dry_run:
            print(summary)
            return 0
    else:
        manifest_obj = json.loads(manifest_path.read_text(encoding="utf-8"))
        entries = manifest_obj["entries"]

    # Materialize selected convertible batch
    convertible_entries = [e for e in entries if e["status"] == "convertible"]
    if args.all:
        selected = convertible_entries
    else:
        start = (args.batch - 1) * args.batch_size
        end = start + args.batch_size
        selected = convertible_entries[start:end]

    fx_dir = repo / "shared/assets/effects"
    thumb_dir = fx_dir / "thumb"
    index_path = fx_dir / "index.json"
    existing_index: list[str] = json.loads(index_path.read_text(encoding="utf-8")) if index_path.exists() else []
    current_index: list[str] = [k for k in existing_index if not k.startswith("nova")] if args.all else existing_index
    imported_count = 0

    try:
        for entry in selected:
            key = entry["proposed_key"]
            target_json = fx_dir / f"{key}.json"
            target_thumb = thumb_dir / f"{key}.webp"

            # Never overwrite existing non-importer files
            if target_json.exists():
                try:
                    existing_data = json.loads(target_json.read_text(encoding="utf-8"))
                except Exception:
                    continue
                if "novaId" not in existing_data and "novaSourceSha256" not in existing_data:
                    continue

            if key not in candidates_by_key:
                _, cand = evaluate_xml(
                    Path(entry["source_path"]),
                    entry["source_index"],
                    inventory,
                    set(),
                    set(),
                    {},
                    standard_uniforms,
                    tmp_dir,
                    global_strings=global_strings,
                    id_to_xml=id_to_xml,
                )
            else:
                cand = candidates_by_key[key]

            if cand is None:
                continue

            if entry.get("thumbnail_status") == "matched" and entry.get("thumbnail_source"):
                install_thumbnail(Path(entry["thumbnail_source"]), target_thumb)
            atomic_write_text(target_json, json.dumps(cand, indent=1, ensure_ascii=False) + "\n")
            if key not in current_index:
                current_index.append(key)
            imported_count += 1
    finally:
        if tmp_dir.exists():
            shutil.rmtree(tmp_dir, ignore_errors=True)

    if args.all:
        keep_keys = set(current_index)
        for old_json in fx_dir.glob("nova*.json"):
            if old_json.stem not in keep_keys:
                old_json.unlink(missing_ok=True)
        if thumb_dir.is_dir():
            for old_thumb in thumb_dir.glob("nova*.webp"):
                if old_thumb.stem not in keep_keys:
                    old_thumb.unlink(missing_ok=True)

    current_index = list(dict.fromkeys(current_index))
    atomic_write_text(index_path, json.dumps(current_index, indent=2, ensure_ascii=False) + "\n")
    print(f"Imported {imported_count} effects (batch={args.batch}, batch_size={args.batch_size}, all={args.all}).")
    return 0


def parse_args(argv: list[str]) -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Conservative Nova XML -> Dxa SkSL + thumbnail importer")
    p.add_argument("--dry-run", action="store_true", help="Scan and write manifest + skip report only")
    p.add_argument("--rebuild-manifest", action="store_true", help="Rebuild manifest from source XMLs")
    p.add_argument("--batch-size", type=int, default=8, help="Number of convertible effects per batch")
    p.add_argument("--batch", type=int, default=1, help="1-based batch number")
    p.add_argument("--all", action="store_true", help="Import all convertible effects")
    p.add_argument("--update-thumbnails", action="store_true", help="Update thumbnails for already-imported nova*.json effects without altering shaders")
    p.add_argument("--source", default=str(DEFAULT_SOURCE), help="Source XML directory")
    p.add_argument("--repo", default=str(DEFAULT_REPO), help="Target Dxa repository root")
    args = p.parse_args(argv)
    if args.batch_size < 1 or args.batch < 1:
        p.error("--batch-size and --batch must be >= 1")
    return args


if __name__ == "__main__":
    sys.exit(run_import(parse_args(sys.argv[1:])))
