#!/usr/bin/env python3
"""Conservative automated Nova XML -> Dxa SkSL + thumbnail importer."""

from __future__ import annotations

import argparse
import collections
import hashlib
import json
import re
import shutil
import subprocess
import sys
import unicodedata
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

TOOLS_DIR = Path(__file__).resolve().parent
DEFAULT_REPO = TOOLS_DIR.parent
DEFAULT_SOURCE = Path("/sdcard/MT2/extracted/assets/effects")
CONVERTER_VERSION = 2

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
    ("PREPROC", r"^[ \t]*#[^\n]*"),
    ("COMMENT_LINE", r"//[^\n]*"),
    ("COMMENT_BLOCK", r"/\*[\s\S]*?\*/"),
    ("STRING", r'"(?:\\.|[^"\\])*"'),
    ("NUMBER", r"(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[uUfF]?"),
    ("IDENT", r"[A-Za-z_][A-Za-z0-9_]*"),
    ("OP", r"<<=|>>=|<<|>>|&&|\|\||<=|>=|==|!=|\+\+|--|[+\-*/%&|^~!<>=?:]=?"),
    ("PUNCT", r"[(){}\[\];,.]"),
    ("WS", r"\s+"),
]
TOKEN_RE = re.compile("|".join(f"(?P<{name}>{pat})" for name, pat in TOKEN_SPEC), re.M)


def normalize_text(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", text or "")
    ascii_str = "".join(ch for ch in nfkd if not unicodedata.combining(ch))
    return re.sub(r"[^a-z0-9]+", "", ascii_str.lower())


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
    blob = f"{stem.lower()} {nova_id} {name} {cat} {tags}"
    if "red giant" in blob or "universe" in blob or nova_id.startswith("nova.effect.uni"):
        return "Red Giant"
    if "sapphire" in blob or stem.lower().startswith("s-"):
        return "Sapphire"
    if "boris" in blob or "bcc" in blob:
        return "Boris FX"
    if "after effects" in blob or stem.lower().startswith("ae-") or nova_id.startswith("nova.effect.ae"):
        return "After Effects"
    if "node video" in blob or "nodevideo" in blob or stem.lower().startswith("nv-"):
        return "Node Video"
    if "blurr" in blob:
        return "Blurr"
    if "ultra motion" in blob or "ultramotion" in blob:
        return "Ultra Motion"
    if "gold motion" in blob or "goldmotion" in blob:
        return "Gold Motion"
    return "Nova"


def map_also_categories(root: ET.Element) -> list[str]:
    raw = " ".join([
        root.attrib.get("category", ""),
        root.attrib.get("tags", ""),
    ]).lower()
    tokens = set(re.split(r"[^a-z0-9]+", raw))
    also: list[str] = []
    rules = [
        ("blur", {"blur", "desfoque", "bokeh", "defocus"}),
        ("color", {"color", "colour", "grade", "correction", "tint", "levels", "gamma", "hue"}),
        ("distort", {"distort", "warp", "transform", "ripple", "twirl", "bulge", "displace"}),
        ("drawing", {"draw", "edge", "glow", "light", "outline", "contour", "shadow"}),
        ("procedural", {"generator", "generate", "texture", "noise", "pattern", "fractal"}),
        ("text", {"text", "texto"}),
        ("3d", {"3d"}),
    ]
    for cat, keys in rules:
        if tokens & keys and cat != "custom" and cat not in also:
            also.append(cat)
    return also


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
        ("prontas", source_dir / "prontas", 3),
        ("thumb", source_dir / "thumb", 2),
        ("thumb/SKEXNXX", source_dir / "thumb" / "SKEXNXX", 1),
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
    scored.sort(key=lambda x: (-x[0], -x[1], x[2]))
    top_score = scored[0][0]
    top_prio = scored[0][1]
    ties = [x for x in scored if x[0] == top_score and x[1] == top_prio]
    if len(ties) > 1:
        return None, "ambiguous", top_score, True
    return scored[0][2], scored[0][3], top_score, False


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
        pos = m.end()
        if kind in {"WS", "COMMENT_LINE", "COMMENT_BLOCK"}:
            continue
        tokens.append((kind, val))
    return tokens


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
) -> tuple[str | None, str | None, list[str]]:
    """Conservatively validate and convert a Nova GLSL shader to Dxa SkSL."""
    empty_samplers = empty_samplers or set()
    xyz_params = xyz_params or {}
    extra_samplers = extra_samplers or set()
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

    try:
        tokens = tokenize_glsl(code)
    except ValueError as e:
        return None, str(e), caps_used

    # Check preprocessor lines
    for kind, val in tokens:
        if kind == "PREPROC":
            stripped = val.strip()
            if stripped.startswith("#version"):
                continue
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

    # Strip #version and precision statements, collect top-level declarations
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

    # Reject if fragColor.rgb / gl_FragColor.rgb component assignment is used
    for idx in range(len(filtered) - 2):
        if filtered[idx][0] == "IDENT" and filtered[idx][1] in {"fragColor", "gl_FragColor"}:
            has_frag_color = True
            if filtered[idx + 1] == ("PUNCT", "."):
                return None, "unsupported_partial_output_write", caps_used

    if not has_frag_color:
        return None, "missing_output_assignment", caps_used

    # Rewrite tokens into SkSL
    out_parts: list[str] = []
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
                for xname, (xid, yid, zid) in xyz_params.items():
                    out_parts.append(f"    float3 {xname} = float3({xid}, {yid}, {zid});\n")
                    declared_locals.add(xname)
                for htype, hname, hinit in hoist_to_main:
                    sk_type = GLSL_TYPE_MAP.get(htype, htype)
                    if hinit:
                        hinit_str, herr = _convert_expr_tokens(hinit, param_map, content_samplers, empty_samplers, extra_samplers)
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
            if depth == 0:
                in_main_body = False
            out_parts.append("}\n")
            i += 1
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
            coord_converted, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers)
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
            uv_converted, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers)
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

        # Rewrite fragColor = expr; / gl_FragColor = expr;
        if kind == "IDENT" and val in {"fragColor", "gl_FragColor"}:
            if i + 1 >= len(filtered) or filtered[i + 1] != ("OP", "="):
                return None, "unsupported_output_usage", caps_used
            j = i + 2
            expr_tokens: list[tuple[str, str]] = []
            while j < len(filtered) and filtered[j] != ("PUNCT", ";"):
                expr_tokens.append(filtered[j])
                j += 1
            expr_str, err = _convert_expr_tokens(expr_tokens, param_map, content_samplers, empty_samplers, extra_samplers)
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

        # Rewrite return; in void main() -> return half4(0.0);
        if in_main_body and kind == "IDENT" and val == "return" and i + 1 < len(filtered) and filtered[i + 1] == ("PUNCT", ";"):
            out_parts.append("return half4(0.0);")
            i += 2
            continue

        # Normal token mapping
        mapped, t_flag, l_flag, px_flag = _map_single_token(kind, val, param_map, content_samplers, extra_samplers)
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
) -> tuple[str, bool, bool, bool]:
    used_time = False
    used_layer = False
    used_pixel = False
    if kind == "NUMBER":
        if val.endswith(("f", "F")):
            val = val[:-1]
        return val, False, False, False
    if kind == "IDENT":
        if val in GLSL_TYPE_MAP:
            return GLSL_TYPE_MAP[val], False, False, False
        if val == "acScreenNorm" or val == "vTexCoord":
            return "(coord / max(size, float2(1.0)))", False, False, False
        if val in {"acResolution", "acScreenSize", "uResolution"}:
            return "size", False, False, False
        if val == "acTexelSize":
            return "(1.0 / max(size, float2(1.0)))", False, False, False
        if val in {"acTime", "uTime"}:
            return "time", True, False, False
        if val == "acAspect":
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
        if val in param_map:
            return param_map[val], False, False, False
    return val, used_time, used_layer, used_pixel


def _convert_expr_tokens(
    expr_tokens: list[tuple[str, str]],
    param_map: dict[str, str],
    content_samplers: set[str],
    empty_samplers: set[str],
    extra_samplers: set[str],
) -> tuple[str, str | None]:
    parts: list[str] = []
    i = 0
    while i < len(expr_tokens):
        tk, tv = expr_tokens[i]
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
            coord_str, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers)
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
            uv_str, err = _convert_expr_tokens(args[1], param_map, content_samplers, empty_samplers, extra_samplers)
            if err:
                return "", err
            parts.append(
                f"float4(unpremul({dxa_samp}.eval(clamp(({uv_str}) * size, visible.xy + 0.5, max(visible.xy + 0.5, visible.zw - 0.5)))))"
            )
            i = j + 1
            continue
        mapped, _, _, _ = _map_single_token(tk, tv, param_map, content_samplers, extra_samplers)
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
    existing_keys: set[str],
    norm_names: dict[str, str],
    token_names: dict[tuple[str, ...], str],
    recorded_nova_ids: set[str],
    seen_manifest_keys: set[str],
    seen_manifest_names: dict[str, str],
    standard_uniforms: set[str],
    tmp_dir: Path,
) -> tuple[dict[str, Any], dict[str, Any] | None]:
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
        "category": "custom",
        "status": "unsupported",
        "reason": "",
        "thumbnail_source": None,
        "thumbnail_status": "missing",
        "thumbnail_match_method": "none",
        "thumbnail_match_score": 0,
        "pass_count": 0,
        "conversion_class": "unsupported",
        "capabilities_used": [],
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

    nova_id = root.attrib.get("id", "").strip()
    source_name = (root.attrib.get("name-en") or root.attrib.get("name") or stem).strip()
    desc = (root.attrib.get("desc-en") or root.attrib.get("desc") or f"{source_name} effect.").strip()
    if not desc.endswith((".", "!", "?")):
        desc += "."
    suite = detect_suite(root, stem)
    proposed_key = sanitize_key(stem)
    display_name = source_name if "(" in source_name else f"{source_name} ({suite})" if suite != "Nova" else f"{source_name} (Nova)"

    base_entry["nova_id"] = nova_id
    base_entry["source_name"] = source_name
    base_entry["proposed_key"] = proposed_key
    base_entry["suite"] = suite

    # Duplicate checks
    if nova_id and nova_id in recorded_nova_ids:
        base_entry["status"] = "existing"
        base_entry["reason"] = "existing_key"
        return base_entry, None
    if proposed_key in existing_keys or proposed_key in seen_manifest_keys:
        base_entry["status"] = "existing"
        base_entry["reason"] = "existing_key"
        return base_entry, None

    nn_src = normalize_text(source_name)
    nn_disp = normalize_text(display_name)
    for nn in (nn_src, nn_disp):
        if nn and nn in norm_names:
            base_entry["status"] = "duplicate"
            base_entry["reason"] = f"duplicate_name:{norm_names[nn]}"
            return base_entry, None
        if nn and nn in seen_manifest_names:
            base_entry["status"] = "duplicate"
            base_entry["reason"] = f"duplicate_name:{seen_manifest_names[nn]}"
            return base_entry, None

    toks = normalize_tokens(source_name)
    if toks and toks in token_names:
        base_entry["status"] = "duplicate"
        base_entry["reason"] = f"possible_duplicate:{token_names[toks]}"
        return base_entry, None

    # Unsupported top-level features
    if root.find("script") is not None:
        base_entry["reason"] = "compute_shader"
        return base_entry, None
    if root.attrib.get("stage"):
        base_entry["reason"] = "compute_shader"
        return base_entry, None
    if root.attrib.get("internal") == "true" or root.attrib.get("deprecated") == "true":
        base_entry["reason"] = "internal_or_deprecated"
        return base_entry, None
    if root.find("iterations") is not None or root.find("shutter") is not None:
        base_entry["reason"] = "multipass_iteration_unsupported"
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
            label = (child.attrib.get("label-en") or child.attrib.get("label") or pid_raw).strip()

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
                opts = [o.strip() for o in (child.attrib.get("options") or "").split("|")]
                if not opts or any(not o for o in opts):
                    base_entry["reason"] = f"invalid_choice_options:{pid_raw}"
                    return base_entry, None
                if child.attrib.get("values"):
                    base_entry["reason"] = f"unsupported_selector_values:{pid_raw}"
                    return base_entry, None
                try:
                    didx = int(child.attrib.get("default", "0"))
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
    if pass_els:
        if any(t and t not in buffer_scales for t in pass_targets):
            base_entry["reason"] = "multipass_missing_target"
            return base_entry, None
        written_buffers: set[str] = set()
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
        "category": "custom",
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
    staged_path.write_text(json.dumps(candidate, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    try:
        reloaded = json.loads(staged_path.read_text(encoding="utf-8"))
        lint_errors = effect_lint.lint_effect_file(staged_path, standard_uniforms)
    finally:
        staged_path.unlink(missing_ok=True)

    if lint_errors:
        base_entry["reason"] = f"lint_error:{lint_errors[0]}"
        return base_entry, None

    base_entry["status"] = "convertible"
    base_entry["reason"] = ""
    base_entry["conversion_class"] = "multi_pass" if stages else "single_pass"
    base_entry["capabilities_used"] = sorted(caps_used)
    return base_entry, reloaded


def write_skip_report(entries: list[dict[str, Any]], report_path: Path, thumb_count: int) -> str:
    total = len(entries)
    malformed = sum(1 for e in entries if e["status"] == "malformed")
    parsed = total - malformed
    convertible = [e for e in entries if e["status"] == "convertible"]
    existing_dup = [e for e in entries if e["status"] in {"existing", "duplicate"}]
    unsupported = [e for e in entries if e["status"] not in {"convertible", "existing", "duplicate", "malformed"}]

    single_pass = sum(1 for e in convertible if e["conversion_class"] == "single_pass")
    multi_pass = sum(1 for e in convertible if e["conversion_class"] == "multi_pass")
    with_thumb = sum(1 for e in convertible if e["thumbnail_source"])
    without_thumb = len(convertible) - with_thumb

    reason_counts = collections.Counter(e["reason"] or e["status"] for e in entries if e["status"] != "convertible")
    suite_counts = collections.Counter(e["suite"] for e in entries)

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
        f"Convertible with matched thumbnail: {with_thumb}",
        f"Convertible without thumbnail: {without_thumb}",
        "",
        "Counts by skip reason:",
    ]
    for reason, cnt in sorted(reason_counts.items(), key=lambda x: (-x[1], x[0])):
        lines.append(f"  {reason}: {cnt}")
    lines.append("")
    lines.append("Counts by suite:")
    for suite, cnt in sorted(suite_counts.items(), key=lambda x: (-x[1], x[0])):
        lines.append(f"  {suite}: {cnt}")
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
    report_path.write_text(text, encoding="utf-8")
    return "\n".join(lines[:14 + len(reason_counts) + len(suite_counts)])


def install_thumbnail(src: Path, dest_webp: Path) -> None:
    dest_webp.parent.mkdir(parents=True, exist_ok=True)
    if src.suffix.lower() == ".webp":
        shutil.copyfile(src, dest_webp)
        return
    subprocess.run(["cwebp", "-quiet", str(src), "-o", str(dest_webp)], check=True)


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

    index_keys, existing_keys, norm_names, token_names, recorded_nova_ids = load_existing_dxa_index(repo)
    standard_uniforms = effect_lint.compute_standard_uniforms(repo / "shared/assets/effects")
    xml_files = sorted(source_dir.glob("*.xml"))

    need_scan = args.rebuild_manifest or args.dry_run or not manifest_path.is_file()
    candidates_by_key: dict[str, dict[str, Any]] = {}

    if need_scan:
        entries: list[dict[str, Any]] = []
        seen_keys: set[str] = set()
        seen_names: dict[str, str] = {}
        try:
            for idx, xp in enumerate(xml_files):
                entry, cand = evaluate_xml(
                    xp, idx, inventory, existing_keys, norm_names, token_names,
                    recorded_nova_ids, seen_keys, seen_names, standard_uniforms, tmp_dir
                )
                entries.append(entry)
                if entry["status"] == "convertible" and cand is not None:
                    key = entry["proposed_key"]
                    seen_keys.add(key)
                    seen_names[normalize_text(entry["source_name"])] = key
                    seen_names[normalize_text(cand["name"])] = key
                    candidates_by_key[key] = cand
        finally:
            if tmp_dir.exists():
                shutil.rmtree(tmp_dir, ignore_errors=True)

        manifest_obj = {
            "converter_version": CONVERTER_VERSION,
            "source_dir": str(source_dir),
            "total_source_files": len(xml_files),
            "entries": entries,
        }
        manifest_path.write_text(
            json.dumps(manifest_obj, indent=1, sort_keys=True, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        summary = write_skip_report(entries, skip_path, len(inventory))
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
    current_index: list[str] = json.loads(index_path.read_text(encoding="utf-8"))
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
                if existing_data.get("novaSourceSha256") != entry["source_sha256"]:
                    continue
            if target_thumb.exists() and not target_json.exists():
                continue

            if key not in candidates_by_key:
                _, cand = evaluate_xml(
                    Path(entry["source_path"]),
                    entry["source_index"],
                    inventory,
                    existing_keys,
                    norm_names,
                    token_names,
                    recorded_nova_ids,
                    set(),
                    {},
                    standard_uniforms,
                    tmp_dir,
                )
            else:
                cand = candidates_by_key[key]

            if cand is None:
                continue

            if entry.get("thumbnail_status") == "matched" and entry.get("thumbnail_source"):
                install_thumbnail(Path(entry["thumbnail_source"]), target_thumb)
            target_json.write_text(json.dumps(cand, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
            if key not in current_index:
                current_index.append(key)
            imported_count += 1
    finally:
        if tmp_dir.exists():
            shutil.rmtree(tmp_dir, ignore_errors=True)

    index_path.write_text(json.dumps(current_index, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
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
