#!/usr/bin/env python3
"""Conservative automated Nova XML -> Dxa SkSL + thumbnail importer."""

from __future__ import annotations

import argparse
import collections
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
    "coord", "image", "size", "time", "visible", "layer", "pixel",
    "_nova_out", "_nova_uv", "_nova_premul", "_nova_pass",
    "_nova_sample_image", "outColor", "gmLum", "getTexSize",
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
    "trunc", "discard", "while", "do",
    "dFdx", "dFdy", "fwidth",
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
    "acEscalaDePixel", "acPass",
    "acLayerNorm", "acLayerCenterNorm", "acLayerToScreen",
    "acTamanhoDaTela", "acProporcaoDoNode",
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
    ("NUMBER", r"(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[uUfF]?"),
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
    if base in SKSL_KEYWORDS or base in {"image", "size", "time", "visible", "layer", "coord"}:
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
        or "trapcode" in blob
        or nova_id.startswith(("nova.effect.uni", "nova.effect.mblooks", "nova.effect.tc-"))
        or st.startswith(("uni-", "mblooks-", "tc-", "trapcode-"))
    ):
        return "Red Giant"
    if (
        "boris" in blob
        or "sapphire" in blob
        or "continuum" in blob
        or re.search(r"\bbcc\b", blob)
        or st.startswith(("s-", "bcc-", "sapphire-"))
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
    blob = f"{stem.lower()} {source_name.lower()} {nid} {raw_cat} {tags}"
    tokens = set(re.split(r"[^a-z0-9]+", blob))

    def has_any(phrases: tuple[str, ...], exact_tokens: set[str] | None = None) -> bool:
        if exact_tokens and (tokens & exact_tokens):
            return True
        return any(p in blob for p in phrases)

    if has_any(
        ("glitch", "vhs", "ntsc", "damaged tv", "scanline", "datamosh", "data collapse", "bad signal",
         "bitcrush", "pixel sort", "pixelsort", "slit scan", "slitscan", "rolling shutter", "vsync",
         "dead gpu", "dead pixel", "tv static", "holomatrix", "hologram", "matrix rain", "rgb split",
         "rgbsplit", "rgb motion split", "rgb glitch", "chromatic"),
        {"glitch", "vhs", "crt", "ntsc", "scanline", "scanlines", "datamosh", "bitcrush", "arcade", "cyberpunk", "jpeg"},
    ):
        return "glitch"
    if raw_cat == "repeat" or has_any(
        ("motion tile", "chain link", "scattered repeat", "split mirror", "hex grid"),
        {"repeat", "tile", "tiling", "mirror", "kaleidoscope", "kaleid", "kaleido", "grid", "checkerboard", "hexgrid", "hexagons", "echospace"},
    ):
        return "repeat"
    if raw_cat in {"3d", "transform"} or has_any(
        ("corner pin", "page turn", "page curl", "optics compensation", "anaglyph", "360"),
        {"3d", "360", "sphere", "cube", "box", "cylinder", "torus", "pyramid", "parallax", "perspective", "flip", "extrude", "tunnel", "tunnelvision", "dome", "horizon"},
    ):
        return "3d"
    if raw_cat in {"time", "motion"} or has_any(
        ("motion trail", "slow pulse", "pulse beat", "pulse wave", "dolly zoom", "zoom in", "zoom out", "zoom burst", "cross zoom"),
        {"shake", "wiggle", "echo", "trail", "pulse", "heartbeat", "movement", "oscillate", "swing", "spin", "twixtor", "rsmb", "time", "blink", "flicker", "strobe"},
    ):
        return "time"
    if raw_cat == "blur" or has_any(
        ("tilt shift", "tilt-shift", "soft focus", "wind blur", "radial blur", "directional blur", "dream blur", "zoom blur", "lens blur"),
        {"blur", "desfoque", "bokeh", "defocus", "tiltshift", "focus", "streaks", "smear"},
    ):
        return "blur"
    if raw_cat in {"drawing", "glow", "light", "lighting"} or has_any(
        ("lens flare", "optical flare", "god rays", "light leak", "light sweep", "star glow", "drop shadow",
         "firey border", "inner border", "cartoon outline", "edge detect", "edge outline", "neon outline",
         "neon edges", "edge glow", "edge colorize"),
        {"glow", "bloom", "neon", "saber", "sabre", "edge", "edges", "outline", "contour", "bevel", "shine",
         "flare", "flares", "godrays", "rays", "lightleak", "lightsweep", "sparkle", "twinkle", "glint",
         "starglow", "halo", "halation", "lux", "electric", "lightning", "dropshadow", "emboss", "sobel"},
    ):
        return "glow"
    if raw_cat in {"procedural", "generate", "generative"} or has_any(
        ("fractal noise", "audio spectrum", "audio waveform", "gradient ramp", "4-color gradient", "color grid", "energy beam"),
        {"procedural", "fractal", "noise", "perlin", "voronoi", "plasma", "clouds", "fire", "aurora",
         "starfield", "stars", "galaxy", "nebula", "particles", "snow", "rain", "smoke", "dust", "fog",
         "lava", "caustics", "brick", "dna", "fingerprint", "laser", "radiowaves", "spectrum", "waveform",
         "gradient", "ramp", "dots", "stipple"},
    ):
        return "procedural"
    if raw_cat in {"distort", "distortion", "warp"} or has_any(
        ("bulge", "pinch", "fisheye", "displacement", "turbulent", "melting screen"),
        {"distort", "distortion", "warp", "displace", "ripple", "wave", "twirl", "bulge", "pinch",
         "fisheye", "squeeze", "liquify", "melt", "melting", "fluid", "swirl", "vortex", "magnify",
         "stretch", "bend", "shatter", "fragment", "shards", "explosion", "zigzag", "barrel"},
    ):
        return "distort"
    if raw_cat in {"color", "cc", "looks", "matte"} or has_any(
        ("color key", "chroma key", "white balance", "channel mixer", "selective color", "spot color",
         "replace color", "night vision", "cross process", "golden hour", "bleach bypass", "2-strip",
         "apply color lut", "hue saturation", "brightness contrast", "shadow highlight"),
        {"color", "colour", "cor", "hue", "saturation", "vibrance", "brightness", "contrast", "exposure",
         "levels", "curves", "gamma", "tint", "tritone", "duotone", "sepia", "invert", "posterize",
         "solarize", "threshold", "lut", "lumetri", "grade", "grading", "tone", "temperature", "warm",
         "cold", "mojo", "fuji", "kodak", "cinestill", "monochrome", "bw", "silver", "pastel", "sunset",
         "dusk", "iceland", "moody", "natural", "clean", "clarity", "vignette", "chromakey", "colorkey",
         "luma", "matte", "extract", "choker", "spill", "unmult", "fill", "solid", "infrared",
         "pseudocolor", "thermal", "heatmap", "xray", "adjust", "ajustar", "looks"},
    ):
        return "color"
    return "stylize"


def map_also_categories(root: ET.Element) -> list[str]:
    return []


def strip_nova_prefix(text: str) -> str:
    s = (text or "").strip()
    low = s.lower()
    for pref in (
        "com.alightcreative.effects.",
        "com.alightcreative.",
        "alightcreative.effects.",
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
            "ae.", "ae-", "rg.", "rg-", "bcc.", "bcc-",
            "nv.", "nv-", "gm.", "gm-", "um.", "um-",
            "am.", "am-", "cc.", "cc-", "uni.", "uni-",
            "tc.", "tc-", "vc.", "vc-", "toji.", "toji-",
            "s.", "s-",
        ):
            if s.startswith(pref):
                s = s[len(pref):]
                changed = True
    return s


def build_thumb_inventory(source_dir: Path) -> list[dict[str, Any]]:
    dirs = [
        ("prontas", source_dir / "prontas", 4),
        ("thumb", source_dir / "thumb", 3),
        ("thumb/SKEXNXX", source_dir / "thumb" / "SKEXNXX", 2),
        ("thumb/laco", source_dir / "thumb" / "laco", 1),
    ]
    items: list[dict[str, Any]] = []
    for label, d, prio in dirs:
        if not d.is_dir():
            continue
        for p in sorted(d.iterdir()):
            if p.is_file() and p.suffix.lower() in SUPPORTED_THUMB_EXTS:
                items.append({
                    "path": str(p),
                    "bucket": label,
                    "prio": prio,
                    "stem": p.stem,
                    "norm": normalize_text(p.stem),
                    "norm_no_nova": normalize_text(strip_nova_prefix(p.stem)),
                    "norm_stripped": normalize_text(strip_thumb_prefixes(p.stem)),
                })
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
    clean_name = re.sub(r"\s*\([^)]*\)\s*$", "", name or "")
    norm_stem = normalize_text(xml_stem)
    norm_id_full = normalize_text(nova_id)
    norm_id_no_nova = normalize_text(strip_nova_prefix(nova_id))
    norm_id = normalize_text(id_suffix)
    norm_name = normalize_text(clean_name)
    norm_attr = normalize_text(Path(thumb_attr).stem) if thumb_attr else ""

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
        if ist.lower() == xml_stem.lower():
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
    if tokens[idx] == ("IDENT", "if") and idx + 1 < n and tokens[idx + 1] == ("PUNCT", "("):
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
        if j < n and tokens[j] == ("IDENT", "else"):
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
            if tk == "IDENT" and tv in all_type_names:
                j = i + 1
                while j < len(stripped_tokens) and stripped_tokens[j] not in {("PUNCT", ";"), ("PUNCT", ")")}:
                    if stripped_tokens[j][0] == "IDENT" and (j == i + 1 or stripped_tokens[j - 1] == ("PUNCT", ",")):
                        declared_locals.add(stripped_tokens[j][1])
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
    if used_time:
        header_lines.append("uniform float time;")
    if used_layer:
        header_lines.append("uniform float2 layer;")
    if used_pixel:
        header_lines.append("uniform float pixel;")
    if pass_index is not None:
        header_lines.append(f"const int _nova_pass = {pass_index};")
    type_for_param = {
        "float": "float",
        "angle": "float",
        "choice": "float",
        "switch": "float",
        "point": "float2",
        "color": "float4",
    }
    for p in dxa_params:
        header_lines.append(f"uniform {type_for_param[p['type']]} {p['id']};")

    full_sksl = "\n".join(header_lines) + "\n\n" + body_text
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
            while j < n and seg[j] in " \t":
                j += 1
            if j < n and seg[j] == "(":
                parsed = _split_macro_args(seg, j)
                if parsed is not None:
                    call_args, close_p = parsed
                    params, body = fn_macros[name]
                    if len(call_args) == len(params):
                        rep = body
                        for p_name, a_val in zip(params, call_args):
                            rep = re.sub(rf"\b{re.escape(p_name)}\b", lambda _m, v=a_val: v, rep)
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


def expand_preprocessor(code: str) -> tuple[str | None, str | None]:
    """Expand safe #define constants/macros and strip #version / #pragma / #if 0 blocks."""
    joined = re.sub(r"\\\r?\n", " ", code)
    lines = joined.splitlines(keepends=True)

    obj_macros: dict[str, str] = {}
    fn_macros: dict[str, tuple[list[str], str]] = {}
    kept_lines: list[str] = []
    # Stack of (is_active, is_if0_block, seen_else)
    if_stack: list[tuple[bool, bool, bool]] = []

    def _active() -> bool:
        return all(x[0] for x in if_stack)

    for line in lines:
        stripped = line.strip()
        if stripped.startswith("#"):
            # Handle conditional directives
            if re.match(r"^#\s*if\s+0\s*(?://.*)?$", stripped):
                if_stack.append((False, True, False))
                kept_lines.append("\n")
                continue
            if re.match(r"^#\s*else\b", stripped):
                if if_stack and if_stack[-1][1] and not if_stack[-1][2]:
                    _, is_if0, _ = if_stack[-1]
                    if_stack[-1] = (True, is_if0, True)
                    kept_lines.append("\n")
                    continue
                return None, "unsupported_preprocessor"
            if re.match(r"^#\s*endif\b", stripped):
                if if_stack and if_stack[-1][1]:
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
            m_fn = re.match(r"^#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)\(([^)]*)\)\s*(.*)$", stripped)
            if m_fn:
                mname = m_fn.group(1)
                mparams = [p.strip() for p in m_fn.group(2).split(",") if p.strip()]
                mbody = m_fn.group(3)
                mbody = re.sub(r"//.*$", "", mbody).strip()
                if not mbody:
                    mbody = ""
                fn_macros[mname] = (mparams, mbody)
                kept_lines.append("\n")
                continue
            m_obj = re.match(r"^#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s+(.*))?$", stripped)
            if m_obj:
                mname = m_obj.group(1)
                mval = (m_obj.group(2) or "").strip()
                mval = re.sub(r"//.*$", "", mval).strip()
                obj_macros[mname] = mval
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
) -> tuple[str | None, str | None, list[str]]:
    """Conservatively validate and convert a Nova GLSL shader to Dxa SkSL."""
    empty_samplers = empty_samplers or set()
    xyz_params = xyz_params or {}
    extra_samplers = extra_samplers or set()
    choice_value_map = choice_value_map or {}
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

    expanded_code, pre_err = expand_preprocessor(code)
    if pre_err or expanded_code is None:
        return None, pre_err or "unsupported_preprocessor", caps_used

    try:
        tokens = tokenize_glsl(expanded_code)
    except ValueError as e:
        return None, str(e), caps_used

    # Check preprocessor lines
    for kind, val in tokens:
        if kind == "PREPROC":
            return None, "unsupported_preprocessor", caps_used
        if kind == "STRING":
            return None, "unsupported_string_literal", caps_used
        if kind == "NUMBER" and val[-1] in {"u", "U"}:
            return None, "uint_usage", caps_used
        if kind == "OP" and val in {"&", "|", "^", "~", "<<", ">>", "&=", "|=", "^=", "<<=", ">>="}:
            return None, "bitwise_operation", caps_used
        if kind == "IDENT":
            if val in {"mat2", "mat3", "mat4", "bvec2", "bvec3", "bvec4", "ivec2", "ivec3", "ivec4", "acEscalaDePixel"}:
                if "type_builtin_xyz" not in caps_used:
                    caps_used.append("type_builtin_xyz")
            if val in UNSUPPORTED_IDENTIFIERS:
                if val in {"texelFetchOffset", "textureGrad", "textureLod", "textureOffset"}:
                    return None, "unsupported_texture_call", caps_used
                if val in {"uint", "uvec2", "uvec3", "uvec4"}:
                    return None, "uint_usage", caps_used
                return None, f"unsupported_identifier:{val}", caps_used
            if val.startswith("ac") and len(val) > 2 and val[2].isupper() and val not in SUPPORTED_AC_TOKENS:
                return None, f"unsupported_builtin:{val}", caps_used

    # Strip #version, precision statements, and standalone precision qualifiers (highp/mediump/lowp)
    filtered: list[tuple[str, str]] = []
    i = 0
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
        filtered.append((kind, val))
        i += 1

    # Top-level structure analysis + safe mutable-global handling
    depth = 0
    pdepth_top = 0
    has_main = False
    declared_funcs: set[str] = set()
    declared_consts: set[str] = set()
    declared_locals: set[str] = set()
    # Map global_name -> (decl_start_idx, decl_end_idx_excl, type_tok, init_tokens)
    top_globals: dict[str, tuple[int, int, str, list[tuple[str, str]]]] = {}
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
    refs_in_helpers: set[str] = set()
    mutated_globals: set[str] = set()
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
                if i + 2 < len(filtered) and filtered[i + 2][0] == "IDENT":
                    declared_consts.add(filtered[i + 2][1])
                while i < len(filtered) and filtered[i] != ("PUNCT", ";"):
                    i += 1
                i += 1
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
                            elif filtered[j][0] == "IDENT" and filtered[j][1] not in all_type_names:
                                declared_locals.add(filtered[j][1])
                            j += 1
                    else:
                        # Top-level global variable declaration: TYPE NAME [= init] ;
                        if val == "void":
                            return None, "mutable_global", caps_used
                        j = i + 2
                        while j < len(filtered) and filtered[j] != ("PUNCT", ";"):
                            if filtered[j] == ("PUNCT", "[") or filtered[j] == ("PUNCT", ","):
                                return None, "mutable_global", caps_used
                            j += 1
                        if j >= len(filtered):
                            return None, "mutable_global", caps_used
                        init_toks = filtered[i + 3:j] if (i + 2 < j and filtered[i + 2] == ("OP", "=")) else []
                        if not init_toks and i + 2 != j:
                            return None, "mutable_global", caps_used
                        top_globals[fname] = (i, j + 1, val, init_toks)
                        i = j + 1
                        continue
        elif depth > 0:
            if current_func and current_func != "main" and kind == "IDENT":
                if val in xyz_params:
                    return None, "unsupported_xyz_in_helper", caps_used
                refs_in_helpers.add(val)
            if kind == "IDENT" and i + 1 < len(filtered) and filtered[i + 1][0] == "OP" and filtered[i + 1][1] in {"=", "+=", "-=", "*=", "/=", "++", "--"}:
                mutated_globals.add(val)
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
            if kind == "IDENT" and val in all_type_names:
                j = i + 1
                while j < len(filtered) and filtered[j] not in {("PUNCT", ";"), ("PUNCT", ")")}:
                    if filtered[j][0] == "IDENT" and (j == i + 1 or filtered[j - 1] == ("PUNCT", ",")):
                        declared_locals.add(filtered[j][1])
                    j += 1
        i += 1

    # Classify top-level globals: const promotion or hoist into main
    promote_const: set[str] = set()
    hoist_to_main: list[tuple[str, str, list[tuple[str, str]]]] = []
    skip_ranges: list[tuple[int, int]] = []
    if top_globals:
        caps_used.append("mutable_global_rewrite")
    for gname, (gstart, gend, gtype, ginit) in top_globals.items():
        if gname not in mutated_globals and ginit and all(
            (tk in {"NUMBER", "OP", "PUNCT"} or (tk == "IDENT" and (tv in declared_consts or tv in GLSL_TYPE_MAP or tv in SKSL_BUILTINS or tv in all_type_names)))
            for tk, tv in ginit
        ):
            promote_const.add(gname)
            declared_consts.add(gname)
        elif gname not in refs_in_helpers and gname not in param_map:
            hoist_to_main.append((gtype, gname, ginit))
            skip_ranges.append((gstart, gend))
            declared_locals.add(gname)
        else:
            return None, "mutable_global", caps_used

    if not has_main:
        return None, "missing_main", caps_used

    # Check output writes (direct fragColor = expr; vs partial/compound/multi writes into outColor)
    needs_out_color = False
    for idx in range(len(filtered)):
        if filtered[idx][0] == "IDENT" and filtered[idx][1] in {"fragColor", "gl_FragColor"}:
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

    # Also use outColor when fragColor is assigned more than once or alongside return;
    if not needs_out_color:
        frag_count = sum(1 for tk, tv in filtered if tk == "IDENT" and tv in {"fragColor", "gl_FragColor"})
        if frag_count > 1:
            needs_out_color = True

    if not has_frag_color:
        return None, "missing_output_assignment", caps_used

    # Detect whether gmLum or getTexSize are referenced and not already user-declared
    uses_gmlum = any(tk == "IDENT" and tv == "gmLum" for tk, tv in filtered) and "gmLum" not in declared_funcs
    uses_get_tex_size = any(tk == "IDENT" and tv == "getTexSize" for tk, tv in filtered) and "getTexSize" not in declared_funcs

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
                branches.append(f"    if (idx < {c_idx + 0.5}) return {float(c_v)};")
            branches.append(f"    return {float(c_vals[-1])};")
            choice_helpers.append(f"float {fn_name}(float idx) {{\n" + "\n".join(branches) + "\n}\n")

    # Rewrite tokens into SkSL
    out_parts: list[str] = []
    if uses_gmlum:
        out_parts.append("float gmLum(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }\n")
        declared_funcs.add("gmLum")
    if uses_get_tex_size:
        out_parts.append("float2 getTexSize() { return size; }\n")
        declared_funcs.add("getTexSize")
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

        if val == "{":
            depth += 1
            out_parts.append("{\n")
            if in_main_body and depth == 1 and not main_guard_emitted:
                out_parts.append(
                    "    if (coord.x < visible.x || coord.x > visible.z || coord.y < visible.y || coord.y > visible.w) {\n"
                    "        return half4(0.0);\n"
                    "    }\n"
                )
                if needs_out_color:
                    out_parts.append("    half4 outColor = half4(0.0);\n")
                    declared_locals.add("outColor")
                for xname, (xid, yid, zid) in xyz_params.items():
                    out_parts.append(f"    float3 {xname} = float3({xid}, {yid}, {zid});\n")
                    declared_locals.add(xname)
                for htype, hname, hinit in hoist_to_main:
                    sk_type = GLSL_TYPE_MAP.get(htype, htype)
                    if hinit:
                        hinit_str, herr = _convert_expr_tokens(hinit, param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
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
            j = i + 2
            pdepth = 1
            args: list[list[tuple[str, str]]] = [[]]
            while j < len(filtered) and pdepth > 0:
                tk, tv = filtered[j]
                if tv == "(":
                    pdepth += 1
                    args[-1].append((tk, tv))
                elif tv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((tk, tv))
                elif tv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((tk, tv))
                j += 1
            if len(args) != 2 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = args[0][0][1]
            if samp in empty_samplers:
                return None, "unsupported_empty_texture_size", caps_used
            if samp not in content_samplers and samp not in extra_samplers:
                return None, f"unresolved_sampler:{samp}", caps_used
            out_parts.append("int2(size)")
            i = j + 1
            continue

        # Rewrite texelFetch(sampler, coordExpr, 0)
        if kind == "IDENT" and val == "texelFetch" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            j = i + 2
            pdepth = 1
            args = [[]]
            while j < len(filtered) and pdepth > 0:
                tk, tv = filtered[j]
                if tv == "(":
                    pdepth += 1
                    args[-1].append((tk, tv))
                elif tv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((tk, tv))
                elif tv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((tk, tv))
                j += 1
            if len(args) != 3 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = args[0][0][1]
            if samp in empty_samplers:
                return None, "unsupported_empty_texel_fetch", caps_used
            dxa_samp = "image" if samp in content_samplers else (samp if samp in extra_samplers else "")
            if not dxa_samp:
                return None, f"unresolved_sampler:{samp}", caps_used
            coord_converted, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
            if err:
                return None, err, caps_used
            if "time" in coord_converted:
                used_time = True
            if "layer" in coord_converted:
                used_layer = True
            if "pixel" in coord_converted:
                used_pixel = True
            out_parts.append(
                f"float4(unpremul({dxa_samp}.eval(clamp(float2({coord_converted}) + 0.5, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)))))"
            )
            i = j + 1
            continue

        # Rewrite texture(sampler, uv) / texture2D(sampler, uv) / texture2DCv(sampler.texture, uv)
        if kind == "IDENT" and val in {"texture", "texture2D", "texture2DCv"} and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", "("):
            j = i + 2
            pdepth = 1
            args = [[]]
            while j < len(filtered) and pdepth > 0:
                tk, tv = filtered[j]
                if tv == "(":
                    pdepth += 1
                    args[-1].append((tk, tv))
                elif tv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((tk, tv))
                elif tv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((tk, tv))
                j += 1
            s_arg = args[0] if args else []
            if len(s_arg) == 3 and s_arg[0][0] == "IDENT" and s_arg[1] == ("PUNCT", ".") and s_arg[2] == ("IDENT", "texture"):
                s_arg = [s_arg[0]]
            if len(args) != 2 or len(s_arg) != 1 or s_arg[0][0] != "IDENT":
                return None, "unsupported_texture_call", caps_used
            samp = s_arg[0][1]
            if samp in empty_samplers:
                out_parts.append("float4(0.0)")
                i = j + 1
                continue
            if samp in content_samplers:
                dxa_samp = "image"
            elif samp in extra_samplers:
                dxa_samp = samp
            else:
                return None, f"unresolved_sampler:{samp}", caps_used
            uv_converted, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
            if err:
                return None, err, caps_used
            if "time" in uv_converted:
                used_time = True
            if "layer" in uv_converted:
                used_layer = True
            if "pixel" in uv_converted:
                used_pixel = True
            out_parts.append(
                f"float4(unpremul({dxa_samp}.eval(clamp(({uv_converted}) * size, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)))))"
            )
            i = j + 1
            continue

        # Rewrite fragColor / gl_FragColor
        if kind == "IDENT" and val in {"fragColor", "gl_FragColor"}:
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
            expr_str, err = _convert_expr_tokens(expr_tokens, param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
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
        mapped, t_flag, l_flag, px_flag = _map_single_token(
            kind, val, param_map, content_samplers, extra_samplers, choice_fn_map, prev_tok, next_tok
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
        | extra_samplers
    )
    for tk, tv in tokenize_glsl(body):
        if tk == "IDENT" and tv not in known_idents:
            # Allow swizzles after '.'
            pass
    # More precise dot-aware unresolved identifier check
    body_tokens = tokenize_glsl(body)
    for idx, (tk, tv) in enumerate(body_tokens):
        if tk != "IDENT":
            continue
        if idx > 0 and body_tokens[idx - 1] == ("PUNCT", "."):
            continue
        if tv not in known_idents:
            return None, f"unresolved_identifier:{tv}", caps_used

    # Build uniform header
    header_lines = [
        "uniform shader image;",
    ]
    for es in sorted(extra_samplers):
        header_lines.append(f"uniform shader {es};")
    header_lines.extend([
        "uniform float2 size;",
        "uniform float4 visible;",
    ])
    if used_time:
        header_lines.append("uniform float time;")
    if used_layer:
        header_lines.append("uniform float2 layer;")
    if used_pixel:
        header_lines.append("uniform float pixel;")
    if pass_index is not None:
        header_lines.append(f"const int _nova_pass = {pass_index};")

    type_for_param = {
        "float": "float",
        "angle": "float",
        "choice": "float",
        "switch": "float",
        "point": "float2",
        "color": "float4",
    }
    for p in dxa_params:
        pid = p["id"]
        ptype = type_for_param[p["type"]]
        header_lines.append(f"uniform {ptype} {pid};")

    full_sksl = "\n".join(header_lines) + "\n\n" + body
    return full_sksl, None, caps_used


def _map_single_token(
    kind: str,
    val: str,
    param_map: dict[str, str],
    content_samplers: set[str],
    extra_samplers: set[str],
    choice_fn_map: dict[str, str] | None = None,
    prev_tok: tuple[str, str] | None = None,
    next_tok: tuple[str, str] | None = None,
) -> tuple[str, bool, bool, bool]:
    used_time = False
    used_layer = False
    used_pixel = False
    choice_fn_map = choice_fn_map or {}
    if kind == "NUMBER":
        if val.endswith(("f", "F")):
            val = val[:-1]
        return val, False, False, False
    if kind == "IDENT":
        if val in GLSL_TYPE_MAP:
            return GLSL_TYPE_MAP[val], False, False, False
        if val in {"acScreenNorm", "vTexCoord", "acLayerNorm"}:
            return "(coord / max(size, float2(1.0)))", False, False, False
        if val == "acLayerCenterNorm":
            return "((coord / max(size, float2(1.0))) - 0.5)", False, False, False
        if val == "acLayerToScreen":
            is_mat = (prev_tok == ("OP", "*")) or (next_tok == ("OP", "*")) or (prev_tok == ("PUNCT", ",") and next_tok == ("PUNCT", ")"))
            return "float4x4(1.0)" if is_mat else "coord", False, False, False
        if val in {"acResolution", "acScreenSize", "uResolution", "acTamanhoDaTela"}:
            return "size", False, False, False
        if val == "acTexelSize":
            return "(1.0 / max(size, float2(1.0)))", False, False, False
        if val in {"acTime", "uTime"}:
            return "time", True, False, False
        if val in {"acAspect", "acProporcaoDoNode"}:
            return "(size.x / max(size.y, 1.0))", False, False, False
        if val in {"acLayerSize", "acTamanhoDaCamada"}:
            return "layer", False, True, False
        if val == "acEscalaDePixel":
            return "pixel", False, False, True
        if val == "acPass":
            return "_nova_pass", False, False, False
        if val == "gl_FragCoord":
            return "float4(coord, 0.0, 1.0)", False, False, False
        if val in content_samplers:
            return "image", False, False, False
        if val in choice_fn_map and val in param_map:
            return f"{choice_fn_map[val]}({param_map[val]})", False, False, False
        if val in param_map:
            return param_map[val], False, False, False
    return val, used_time, used_layer, used_pixel


def _convert_expr_tokens(
    expr_tokens: list[tuple[str, str]],
    param_map: dict[str, str],
    content_samplers: set[str],
    empty_samplers: set[str],
    extra_samplers: set[str],
    choice_fn_map: dict[str, str] | None = None,
) -> tuple[str, str | None]:
    parts: list[str] = []
    i = 0
    while i < len(expr_tokens):
        tk, tv = expr_tokens[i]
        if tk == "IDENT" and tv == "getTexSize" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            parsed = _split_call_args(expr_tokens, i + 1)
            if parsed is None:
                return "", "unsupported_builtin:getTexSize"
            parts.append("getTexSize()")
            i = parsed[1] + 1
            continue
        if tk == "IDENT" and tv == "textureSize" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            j = i + 2
            pdepth = 1
            args: list[list[tuple[str, str]]] = [[]]
            while j < len(expr_tokens) and pdepth > 0:
                atk, atv = expr_tokens[j]
                if atv == "(":
                    pdepth += 1
                    args[-1].append((atk, atv))
                elif atv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((atk, atv))
                elif atv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((atk, atv))
                j += 1
            if len(args) != 2 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = args[0][0][1]
            if samp in empty_samplers:
                return "", "unsupported_empty_texture_size"
            if samp not in content_samplers and samp not in extra_samplers:
                return "", f"unresolved_sampler:{samp}"
            parts.append("int2(size)")
            i = j + 1
            continue
        if tk == "IDENT" and tv == "texelFetch" and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            j = i + 2
            pdepth = 1
            args = [[]]
            while j < len(expr_tokens) and pdepth > 0:
                atk, atv = expr_tokens[j]
                if atv == "(":
                    pdepth += 1
                    args[-1].append((atk, atv))
                elif atv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((atk, atv))
                elif atv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((atk, atv))
                j += 1
            if len(args) != 3 or len(args[0]) != 1 or args[0][0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = args[0][0][1]
            if samp in empty_samplers:
                return "", "unsupported_empty_texel_fetch"
            dxa_samp = "image" if samp in content_samplers else (samp if samp in extra_samplers else "")
            if not dxa_samp:
                return "", f"unresolved_sampler:{samp}"
            coord_str, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
            if err:
                return "", err
            parts.append(
                f"float4(unpremul({dxa_samp}.eval(clamp(float2({coord_str}) + 0.5, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)))))"
            )
            i = j + 1
            continue
        if tk == "IDENT" and tv in {"texture", "texture2D", "texture2DCv"} and i + 1 < len(expr_tokens) and expr_tokens[i + 1] == ("PUNCT", "("):
            j = i + 2
            pdepth = 1
            args = [[]]
            while j < len(expr_tokens) and pdepth > 0:
                atk, atv = expr_tokens[j]
                if atv == "(":
                    pdepth += 1
                    args[-1].append((atk, atv))
                elif atv == ")":
                    pdepth -= 1
                    if pdepth == 0:
                        break
                    args[-1].append((atk, atv))
                elif atv == "," and pdepth == 1:
                    args.append([])
                else:
                    args[-1].append((atk, atv))
                j += 1
            s_arg = args[0] if args else []
            if len(s_arg) == 3 and s_arg[0][0] == "IDENT" and s_arg[1] == ("PUNCT", ".") and s_arg[2] == ("IDENT", "texture"):
                s_arg = [s_arg[0]]
            if len(args) != 2 or len(s_arg) != 1 or s_arg[0][0] != "IDENT":
                return "", "unsupported_texture_call"
            samp = s_arg[0][1]
            if samp in empty_samplers:
                parts.append("float4(0.0)")
                i = j + 1
                continue
            dxa_samp = "image" if samp in content_samplers else (samp if samp in extra_samplers else "")
            if not dxa_samp:
                return "", f"unresolved_sampler:{samp}"
            uv_str, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers, choice_fn_map)
            if err:
                return "", err
            parts.append(
                f"float4(unpremul({dxa_samp}.eval(clamp(({uv_str}) * size, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)))))"
            )
            i = j + 1
            continue
        prev_tok = expr_tokens[i - 1] if i > 0 else None
        next_tok = expr_tokens[i + 1] if i + 1 < len(expr_tokens) else None
        mapped, _, _, _ = _map_single_token(tk, tv, param_map, content_samplers, extra_samplers, choice_fn_map, prev_tok, next_tok)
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


def evaluate_xml(
    xml_path: Path,
    source_index: int,
    inventory: list[dict[str, Any]],
    seen_nova_ids: set[str],
    seen_manifest_keys: set[str],
    seen_manifest_names: dict[str, str],
    seen_suite_names: dict[tuple[str, str], str],
    standard_uniforms: set[str],
    tmp_dir: Path,
    global_strings: dict[str, str] | None = None,
) -> tuple[dict[str, Any], dict[str, Any] | None]:
    global_strings = global_strings or {}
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
    raw_desc = (root.attrib.get("desc-en") or root.attrib.get("desc") or "").strip()
    desc = resolve_xml_text(raw_desc, local_strings, global_strings) if raw_desc else f"{source_name} effect."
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

    base_entry["nova_id"] = nova_id
    base_entry["source_name"] = source_name
    base_entry["proposed_key"] = proposed_key
    base_entry["suite"] = suite
    base_entry["category"] = nova_cat

    # Deduplicate strictly across all Nova XMLs by id, key, (suite, normalizedName), and normalized display title
    if nova_id and nova_id in seen_nova_ids:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = "duplicate_nova_id"
        return base_entry, None
    if proposed_key in seen_manifest_keys:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = "duplicate_nova_key"
        return base_entry, None

    nn_src = normalize_dedup_title(source_name)
    nn_disp = normalize_dedup_title(display_name)
    if nn_src and (suite, nn_src) in seen_suite_names:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = f"duplicate_suite_name:{seen_suite_names[(suite, nn_src)]}"
        return base_entry, None
    if nn_disp and nn_disp in seen_manifest_names:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = f"duplicate_name:{seen_manifest_names[nn_disp]}"
        return base_entry, None
    if suite == "Nova" and nn_src and nn_src in seen_manifest_names:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = f"duplicate_name:{seen_manifest_names[nn_src]}"
        return base_entry, None

    # Unsupported top-level features (check internal/deprecated and real compute syntax before script/stage)
    if root.attrib.get("internal") == "true" or root.attrib.get("deprecated") == "true":
        base_entry["reason"] = "internal_or_deprecated"
        return base_entry, None
    if root.find("iterations") is not None or root.find("shutter") is not None:
        base_entry["reason"] = "multipass_iteration_unsupported"
        return base_entry, None

    shader_els = root.findall("shader")
    shader_texts = [(s.text or "") for s in shader_els]
    is_compute = detect_compute_shader_tokens(shader_texts, root)

    if not is_compute:
        if root.find("script") is not None:
            base_entry["reason"] = "cpu_or_script_stage"
            return base_entry, None
        stage_attr = (root.attrib.get("stage") or "").strip()
        if stage_attr:
            if not any(t.strip() for t in shader_texts):
                base_entry["status"] = "missing-shader"
                base_entry["reason"] = "missing_shader"
                return base_entry, None
            base_entry["reason"] = "screen_stage_unsupported" if stage_attr == "screen" else f"cpu_or_kotlin_stage:{stage_attr}"
            return base_entry, None

    passes_el = root.find("passes")
    pass_els = passes_el.findall("pass") if passes_el is not None else []
    base_entry["pass_count"] = len(pass_els) if pass_els else 1

    # Validate linear multi-pass <passes> if present
    pass_targets: list[str] = []
    if pass_els:
        for idx, ps in enumerate(pass_els):
            if ps.attrib.get("skipIfZero") or (ps.text or "").strip():
                base_entry["reason"] = "multipass_multi_input_unsupported"
                return base_entry, None
            tgt = (ps.attrib.get("target") or "").strip()
            if "," in tgt:
                base_entry["reason"] = "multipass_multi_input_unsupported"
                return base_entry, None
            if idx < len(pass_els) - 1 and not tgt:
                base_entry["reason"] = "multipass_missing_target"
                return base_entry, None
            if idx == len(pass_els) - 1 and tgt:
                base_entry["reason"] = "multipass_ambiguous_final"
                return base_entry, None
            pass_targets.append(tgt)
        # Ensure no duplicate buffer targets (no cyclic ping-pong overwrite)
        non_empty_targets = [t for t in pass_targets if t]
        if len(non_empty_targets) != len(set(non_empty_targets)):
            base_entry["reason"] = "multipass_cycle"
            return base_entry, None

    shader_el = root.find("shader")
    if shader_el is None or not (shader_el.text or "").strip():
        base_entry["status"] = "missing-shader"
        base_entry["reason"] = "missing_shader"
        return base_entry, None

    # Parse params
    params_el = root.find("params")
    dxa_params: list[dict[str, Any]] = []
    param_map: dict[str, str] = {}
    used_ids: set[str] = set()
    content_samplers: list[str] = []
    empty_samplers: set[str] = set()
    xyz_params: dict[str, tuple[str, str, str]] = {}
    buffer_scales: dict[str, float] = {}
    choice_value_map: dict[str, list[float]] = {}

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
                if src == "content":
                    content_samplers.append(pid_raw)
                    continue
                if src in {"empty", ""}:
                    empty_samplers.add(pid_raw)
                    continue
                if src == "layer":
                    base_entry["reason"] = "external_layer_input"
                    return base_entry, None
                if src == "history":
                    base_entry["reason"] = "multipass_feedback"
                    return base_entry, None
                if src == "buffer":
                    if not pass_els:
                        base_entry["reason"] = "multipass_missing_target"
                        return base_entry, None
                    if child.attrib.get("margin"):
                        base_entry["reason"] = "multipass_resolution_semantics"
                        return base_entry, None
                    sc_raw = child.attrib.get("scale", "1.0").strip()
                    try:
                        sc = float(sc_raw)
                    except Exception:
                        base_entry["reason"] = "multipass_resolution_semantics"
                        return base_entry, None
                    if sc not in {1.0, 0.5, 0.25}:
                        base_entry["reason"] = "multipass_resolution_semantics"
                        return base_entry, None
                    buffer_scales[pid_raw] = 1.0 / sc
                    continue
                base_entry["reason"] = f"unsupported_texture_src:{src}"
                return base_entry, None

            if pid_raw in param_map:
                base_entry["reason"] = f"duplicate_param_id:{pid_raw}"
                return base_entry, None

            pid = sanitize_ident(pid_raw, used_ids)
            param_map[pid_raw] = pid
            raw_label = (child.attrib.get("label-en") or child.attrib.get("label") or pid_raw).strip()
            label = resolve_xml_text(raw_label, local_strings, global_strings) or humanize_string_key(pid_raw)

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
                if step <= 0 or vmin > vmax or dval < vmin or dval > vmax:
                    base_entry["reason"] = f"invalid_param_range:{pid_raw}"
                    return base_entry, None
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
                col = normalize_color(child.attrib.get("default"))
                if not col:
                    base_entry["reason"] = f"invalid_color_param:{pid_raw}"
                    return base_entry, None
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
                        resolve_xml_text(o.strip(), local_strings, global_strings)
                        for o in raw_opts_attr.split("|")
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
            elif tag == "xyz":
                raw_def = (child.attrib.get("default") or "0,0,0").split(",")
                if len(raw_def) != 3:
                    base_entry["reason"] = f"invalid_xyz_default:{pid_raw}"
                    return base_entry, None
                try:
                    dx, dy, dz = (float(raw_def[0]), float(raw_def[1]), float(raw_def[2]))
                    vmin = float(child.attrib.get("min", "-10000.0"))
                    vmax = float(child.attrib.get("max", "10000.0"))
                    step = float(child.attrib.get("step", "0.1"))
                except Exception:
                    base_entry["reason"] = f"invalid_xyz_param:{pid_raw}"
                    return base_entry, None
                if step <= 0 or vmin > vmax or any(v < vmin or v > vmax for v in (dx, dy, dz)):
                    base_entry["reason"] = f"invalid_xyz_range:{pid_raw}"
                    return base_entry, None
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
            else:
                base_entry["reason"] = f"unsupported_param:{tag}"
                return base_entry, None

    stages: list[dict[str, Any]] = []
    sksl: str | None = None
    caps_used: list[str] = []
    content_set = set(content_samplers)
    if is_compute:
        if len(shader_els) > 1:
            base_entry["is_compute"] = True
            base_entry["compute_pass_count"] = len(shader_els)
            base_entry["compute_conversion_status"] = "skipped"
            base_entry["compute_skip_reason"] = "compute_multiple_outputs_unsupported"
            base_entry["reason"] = "compute_multiple_outputs_unsupported"
            return base_entry, None
        if pass_els:
            if any(t and t not in buffer_scales for t in pass_targets):
                base_entry["reason"] = "multipass_missing_target"
                return base_entry, None
            written_buffers: set[str] = set()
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
                    base_entry["reason"] = err or "compute_control_flow_unproven"
                    return base_entry, None
                for c in st_caps:
                    if c not in caps_used:
                        caps_used.append(c)
                ds = buffer_scales.get(tgt, 1.0) if tgt else 1.0
                stages.append({"target": tgt, "downsample": ds, "sksl": st_sksl})
                if tgt:
                    written_buffers.add(tgt)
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
                base_entry["reason"] = err or "compute_control_flow_unproven"
                return base_entry, None
    elif pass_els:
        if any(t and t not in buffer_scales for t in pass_targets):
            base_entry["reason"] = "multipass_missing_target"
            return base_entry, None
        written_buffers = set()
        for pidx, tgt in enumerate(pass_targets):
            st_sksl, err, st_caps = convert_glsl_to_sksl(
                shader_el.text or "",
                param_map=param_map,
                dxa_params=dxa_params,
                content_samplers=content_set,
                empty_samplers=empty_samplers,
                xyz_params=xyz_params,
                is_final_pass=(pidx == len(pass_targets) - 1),
                extra_samplers=set(written_buffers),
                pass_index=pidx,
                choice_value_map=choice_value_map,
            )
            if err or not st_sksl:
                base_entry["reason"] = "multipass_stage_lint_error" if "lint" in (err or "") else (err or "conversion_failed")
                return base_entry, None
            for c in st_caps:
                if c not in caps_used:
                    caps_used.append(c)
            ds = buffer_scales.get(tgt, 1.0) if tgt else 1.0
            stages.append({"target": tgt, "downsample": ds, "sksl": st_sksl})
            if tgt:
                written_buffers.add(tgt)
    else:
        sksl, err, caps_used = convert_glsl_to_sksl(
            shader_el.text or "",
            param_map=param_map,
            dxa_params=dxa_params,
            content_samplers=content_set,
            empty_samplers=empty_samplers,
            xyz_params=xyz_params,
            choice_value_map=choice_value_map,
        )
        if err or not sksl:
            base_entry["reason"] = err or "conversion_failed"
            return base_entry, None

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
    also = map_also_categories(root)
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
        err_reason = f"compute_lint_error:{lint_errors[0]}" if is_compute else f"lint_error:{lint_errors[0]}"
        if is_compute:
            base_entry["compute_conversion_status"] = "skipped"
            base_entry["compute_skip_reason"] = err_reason
        base_entry["reason"] = err_reason
        return base_entry, None

    if is_compute:
        for st in stages:
            aud = audit_sksl_es2(st["sksl"], is_compute_converted=True)
            if aud:
                base_entry["compute_conversion_status"] = "skipped"
                base_entry["compute_skip_reason"] = f"compute_lint_error:{aud}"
                base_entry["reason"] = f"compute_lint_error:{aud}"
                return base_entry, None
        if sksl:
            aud = audit_sksl_es2(sksl, is_compute_converted=True)
            if aud:
                base_entry["compute_conversion_status"] = "skipped"
                base_entry["compute_skip_reason"] = f"compute_lint_error:{aud}"
                base_entry["reason"] = f"compute_lint_error:{aud}"
                return base_entry, None
    else:
        for st in stages:
            aud = audit_sksl_es2(st["sksl"], is_compute_converted=False)
            if aud:
                base_entry["reason"] = f"es2_audit_error:{aud}"
                return base_entry, None
        if sksl:
            aud = audit_sksl_es2(sksl, is_compute_converted=False)
            if aud:
                base_entry["reason"] = f"es2_audit_error:{aud}"
                return base_entry, None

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
    if args.all:
        # Delete all existing effect JSONs (preserving index/releases/foreign) and all .webp thumbnails before regenerating
        for old_json in fx_dir.glob("*.json"):
            if old_json.name not in effect_lint.SKIP:
                old_json.unlink(missing_ok=True)
        if thumb_dir.is_dir():
            for old_thumb in thumb_dir.glob("*.webp"):
                old_thumb.unlink(missing_ok=True)

    global_strings = load_string_lookup(source_dir, repo)
    standard_uniforms = effect_lint.compute_standard_uniforms(fx_dir)
    xml_files = sorted(source_dir.glob("*.xml"))

    need_scan = args.rebuild_manifest or args.dry_run or not manifest_path.is_file()
    candidates_by_key: dict[str, dict[str, Any]] = {}

    if need_scan:
        entries: list[dict[str, Any]] = []
        seen_nova_ids: set[str] = set()
        seen_keys: set[str] = set()
        seen_names: dict[str, str] = {}
        seen_suite_names: dict[tuple[str, str], str] = {}
        try:
            for idx, xp in enumerate(xml_files):
                entry, cand = evaluate_xml(
                    xp,
                    idx,
                    inventory,
                    seen_nova_ids,
                    seen_keys,
                    seen_names,
                    seen_suite_names,
                    standard_uniforms,
                    tmp_dir,
                    global_strings=global_strings,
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
                        if entry["suite"] == "Nova":
                            seen_names[nn_src] = key
                    if nn_cand:
                        seen_names[nn_cand] = key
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
    current_index: list[str] = [] if args.all else json.loads(index_path.read_text(encoding="utf-8"))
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
                    {},
                    standard_uniforms,
                    tmp_dir,
                    global_strings=global_strings,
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
