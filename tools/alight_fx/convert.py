#!/usr/bin/env python3
import argparse
import json
import math
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

AUTHOR = "Toji Motion & Tanryu"
LICENCE = "GPL-3.0"
EXCLUDED = {"com.alightcreative.effects.deepglow", "com.alightcreative.effects.denoise",
            "com.alightcreative.effects.hsl", "com.alightcreative.fourcolorgradientnew"}
CATEGORIES = {"color", "blur", "distort", "stylize", "procedural", "repeat", "key", "opacity", "move", "beat", "3d", "text", "other"}
CATEGORY_MAP = {"drawing": "stylize", "matte": "opacity", "transform": "move", "generate": "procedural", "light": "stylize", "keying": "key", "noise": "procedural", "expressao": "expression", "expression": "expression", "control": "expression"}
TAG_CATEGORIES = [("procedural", "procedural"), ("particles", "procedural"), ("blur", "blur"), ("distort", "distort"),
                  ("color", "color"), ("3d", "3d"), ("glitch", "stylize"), ("stylize", "stylize"), ("drawing", "stylize"),
                  ("noise", "procedural")]

SKSL_RESERVED = set("""saturate unpremul toLinearSrgb fromLinearSrgb half half2 half3 half4 half2x2 half3x3 half4x4 float2 float3 float4
float2x2 float3x3 float4x4 int2 int3 int4 bool2 bool3 bool4 short short2 short3 short4 shader colorFilter blender sample eval inline
noinline pure readonly writeonly buffer workgroup es3 layout input output filter sampler ushort byte ubyte long double fixed interface
namespace union class typedef template this packed goto external superp extern cast sizeof static enum hvec dvec fvec round roundEven
trunc inverse transpose determinant sinh cosh tanh asinh acosh atanh isinf isnan modf outerProduct floatBitsToInt floatBitsToUint
intBitsToFloat uintBitsToFloat packUnorm2x16 packSnorm2x16 packHalf2x16 unpackUnorm2x16 unpackSnorm2x16 unpackHalf2x16 uint uint2
uint3 uint4 image coord screen layer fromLayer toLayer time duration orient main switch case default lerp""".split())
ENGINE_NAMES = {"image", "size", "time", "layer", "fromLayer", "toLayer", "screen", "duration", "cycles", "orient", "paletteSize",
                "paletteSpread", "swatches", "glyphCount", "glyphColumns", "glyphCell", "visible", "pixel", "sourceInset", "beat",
                "beatTime", "beatIndex", "coord"}
TYPES = set("void bool int float vec2 vec3 vec4 bvec2 bvec3 bvec4 ivec2 ivec3 ivec4 mat2 mat3 mat4 float2 float3 float4 half half2 half3 half4 "
            "float2x2 float3x3 float4x4 int2 int3 int4 bool2 bool3 bool4".split())
QUALIFIERS = {"highp", "mediump", "lowp", "precise", "invariant", "flat", "smooth", "noperspective"}
NAME_FIXES = {"effect_vrcombined_name": "VR Combined"}
DESC_FIXES = {
    "effect_findedges_desc": "Finds the edges in the layer and draws them as lines.",
    "effect_gradientoverlay_desc": "Lays a color gradient over the layer.",
    "effect_longshadow_desc": "Casts a long shadow from the layer.",
    "effect_gradientmap_desc": "Maps the brightness of the layer to a color gradient.",
    "effect_solidcolor_desc": "Fills the layer with a solid color.",
    "effect_swirl_desc": "Swirls the layer around a point.",
    "effect_wipe_desc": "Wipes the layer in or out along a line.",
}

TOKEN = re.compile(r"""
    (?P<ws>\s+)
  | (?P<num>(?:0[xX][0-9A-Fa-f]+|\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[fFuU]?)
  | (?P<id>[A-Za-z_]\w*)
  | (?P<op>\+\+|--|\+=|-=|\*=|/=|%=|==|!=|<=|>=|&&|\|\||\^\^|<<=|>>=|<<|>>|&=|\|=|\^=|[-+*/%<>=!&|^~?:;,.(){}\[\]#])
""", re.X)


class Unsupported(Exception):
    pass


def tokenize(text):
    out, i = [], 0
    while i < len(text):
        m = TOKEN.match(text, i)
        if not m:
            raise Unsupported(f"cannot read shader near {text[i:i + 20]!r}")
        i = m.end()
        if m.lastgroup == "ws":
            if out and "\n" in m.group():
                out[-1] = (out[-1][0], True)
            continue
        tok = m.group()
        if m.lastgroup == "num":
            tok = tok.rstrip("fFuU")
            if tok.endswith("."):
                tok += "0"
            if tok.startswith("."):
                tok = "0" + tok
        out.append((tok, False))
    return [t for t, _ in out], [nl for _, nl in out]


def strip_comments(text):
    return re.sub(r"//[^\n]*|/\*.*?\*/", lambda m: "\n" * m.group().count("\n") or " ", text, flags=re.S)


def is_ident(t):
    return bool(re.fullmatch(r"[A-Za-z_]\w*", t))


def is_number(t):
    return bool(re.fullmatch(r"(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?", t))


def preprocess(text):
    text = strip_comments(text).replace("\\\n", " ")
    macros = {}
    out_lines, stack = [], []

    def active():
        return all(s[0] for s in stack)

    def eval_condition(expr):
        toks, _ = tokenize(expr)
        res = []
        i = 0
        while i < len(toks):
            t = toks[i]
            if t == "defined":
                j = i + 1
                if toks[j] == "(":
                    name = toks[j + 1]
                    i = j + 3
                else:
                    name = toks[j]
                    i = j + 1
                res.append("1" if name in macros else "0")
                continue
            res.append(t)
            i += 1
        res = expand(res, macros)
        py = []
        for t in res:
            if is_number(t):
                py.append(str(float(t)) if "." in t or "e" in t.lower() else t)
            elif t == "&&":
                py.append(" and ")
            elif t == "||":
                py.append(" or ")
            elif t == "!":
                py.append(" not ")
            elif t in {"(", ")", "+", "-", "*", "/", "<", ">", "<=", ">=", "==", "!="}:
                py.append(t)
            elif is_ident(t):
                py.append("0")
            else:
                raise Unsupported(f"#if expression {expr!r}")
        try:
            return bool(eval("".join(py), {"__builtins__": {}}, {}))
        except Exception:
            raise Unsupported(f"#if expression {expr!r}")

    for line in text.split("\n"):
        s = line.strip()
        if s.startswith("#"):
            d = s[1:].strip()
            word = re.match(r"\w*", d).group()
            rest = d[len(word):].strip()
            if word in ("ifdef", "ifndef"):
                name = rest.split()[0]
                cond = (name in macros) == (word == "ifdef")
                stack.append([cond and active(), cond])
            elif word == "if":
                cond = active() and eval_condition(rest)
                stack.append([cond, cond])
            elif word == "elif":
                taken = stack[-1][1]
                parent = all(x[0] for x in stack[:-1])
                cond = not taken and parent and eval_condition(rest)
                stack[-1] = [cond, taken or cond]
            elif word == "else":
                taken = stack[-1][1]
                parent = all(x[0] for x in stack[:-1])
                stack[-1] = [parent and not taken, True]
            elif word == "endif":
                stack.pop()
            elif not active():
                pass
            elif word == "define":
                m = re.match(r"([A-Za-z_]\w*)(\(([^)]*)\))?\s*(.*)", rest)
                if not m:
                    raise Unsupported(f"#define {rest!r}")
                params = [p.strip() for p in m.group(3).split(",")] if m.group(2) is not None else None
                if params == [""]:
                    params = []
                macros[m.group(1)] = (params, tokenize(m.group(4))[0])
            elif word == "undef":
                macros.pop(rest.split()[0], None)
            elif word in ("version", "extension", "pragma", "line", ""):
                pass
            else:
                raise Unsupported(f"#{word}")
            out_lines.append("")
            continue
        out_lines.append(line if active() else "")
    toks, nls = tokenize("\n".join(out_lines))
    return expand(toks, macros, nls)


def expand(toks, macros, nls=None, hide=frozenset()):
    out, out_nl = [], []
    i = 0
    while i < len(toks):
        t = toks[i]
        nl = nls[i] if nls else False
        if t in macros and t not in hide:
            params, body = macros[t]
            if params is None:
                rep = expand(body, macros, None, hide | {t})
                out.extend(rep)
                out_nl.extend([False] * len(rep))
                if out_nl:
                    out_nl[-1] = out_nl[-1] or nl
                i += 1
                continue
            if i + 1 < len(toks) and toks[i + 1] == "(":
                args, cur, depth, j = [], [], 0, i + 2
                while j < len(toks):
                    a = toks[j]
                    if a in "([" :
                        depth += 1
                    elif a in ")]":
                        if depth == 0:
                            break
                        depth -= 1
                    if a == "," and depth == 0:
                        args.append(cur)
                        cur = []
                    else:
                        cur.append(a)
                    j += 1
                args.append(cur)
                if params == [] and args == [[]]:
                    args = []
                if len(args) != len(params):
                    raise Unsupported(f"macro {t} called with {len(args)} arguments")
                args = [expand(a, macros, None, hide) for a in args]
                sub = []
                for b in body:
                    if b in params:
                        sub.extend(["("] + args[params.index(b)] + [")"])
                    else:
                        sub.append(b)
                rep = expand(sub, macros, None, hide | {t})
                out.extend(rep)
                out_nl.extend([False] * len(rep))
                i = j + 1
                continue
        out.append(t)
        out_nl.append(nl)
        i += 1
    return (out, out_nl) if nls is not None else out


def match_close(toks, i):
    pairs = {"(": ")", "[": "]", "{": "}"}
    open_, close = toks[i], pairs[toks[i]]
    depth = 0
    for j in range(i, len(toks)):
        if toks[j] == open_:
            depth += 1
        elif toks[j] == close:
            depth -= 1
            if depth == 0:
                return j
    raise Unsupported(f"unbalanced {open_}")


def split_top(toks, sep):
    parts, cur, depth = [], [], 0
    for t in toks:
        if t in "([{":
            depth += 1
        elif t in ")]}":
            depth -= 1
        if t == sep and depth == 0:
            parts.append(cur)
            cur = []
        else:
            cur.append(t)
    parts.append(cur)
    return parts


def stmt_end(toks, i):
    t = toks[i]
    if t == "{":
        return match_close(toks, i) + 1
    if t in ("for", "while"):
        return stmt_end(toks, match_close(toks, i + 1) + 1)
    if t == "if":
        j = stmt_end(toks, match_close(toks, i + 1) + 1)
        if j < len(toks) and toks[j] == "else":
            j = stmt_end(toks, j + 1)
        return j
    if t == "do":
        j = stmt_end(toks, i + 1)
        j = match_close(toks, j + 1) + 1
        return j + 1
    depth = 0
    for j in range(i, len(toks)):
        if toks[j] in "([{":
            depth += 1
        elif toks[j] in ")]}":
            depth -= 1
        elif toks[j] == ";" and depth == 0:
            return j + 1
    raise Unsupported("statement without end")


class Loops:
    def __init__(self, consts, bounds):
        self.consts = consts
        self.bounds = bounds
        self.count = 0
        self.rewritten = 0

    def constant(self, toks):
        if not toks:
            return False
        for t in toks:
            if is_number(t) or t in "()+-*/" or t in ("float", "int"):
                continue
            if is_ident(t) and t in self.consts:
                continue
            return False
        return True

    def value(self, toks):
        py = []
        for t in toks:
            if is_number(t):
                py.append(t)
            elif t in "()+-*/":
                py.append(t)
            elif t in ("float", "int"):
                py.append("")
            elif t in self.bounds:
                py.append(repr(self.bounds[t]))
            elif t in self.consts and self.consts[t] is not None:
                py.append(repr(self.consts[t]))
            else:
                return None
        try:
            return float(eval("".join(py), {"__builtins__": {}}, {}))
        except Exception:
            return None

    def valid(self, init, cond, inc, body):
        if len(init) < 4 or init[0] not in ("int", "float") or not is_ident(init[1]) or init[2] != "=":
            return False
        name = init[1]
        if not self.constant(init[3:]):
            return False
        if len(cond) < 3 or cond[0] != name or cond[1] not in ("<", "<=", ">", ">=", "==", "!=") or not self.constant(cond[2:]):
            return False
        if inc not in ([name, "++"], ["++", name], [name, "--"], ["--", name]):
            if not (len(inc) >= 3 and inc[0] == name and inc[1] in ("+=", "-=") and self.constant(inc[2:])):
                return False
        for k, t in enumerate(body):
            if t == name:
                nxt = body[k + 1] if k + 1 < len(body) else ""
                prv = body[k - 1] if k else ""
                if nxt in ("=", "+=", "-=", "*=", "/=", "++", "--") or prv in ("++", "--"):
                    return False
        return True

    def cap(self, init, cond, inc):
        if len(init) >= 4 and init[2] == "=" and len(cond) >= 3 and cond[0] == init[1] and cond[1] in ("<", "<="):
            start = self.value(init[3:])
            end = self.value(cond[2:])
            step = 1.0 if inc in ([init[1], "++"], ["++", init[1]]) else (self.value(inc[2:]) if len(inc) >= 3 and inc[1] == "+=" else None)
            if start is not None and end is not None and step and step > 0:
                return max(1, min(4096, int(math.ceil((end - start) / step)) + 2))
        return 1024

    def rewrite(self, toks):
        out = []
        i = 0
        while i < len(toks):
            t = toks[i]
            if t == "while":
                close = match_close(toks, i + 1)
                cond = toks[i + 2:close]
                end = stmt_end(toks, close + 1)
                body = self.rewrite(toks[close + 1:end])
                out += self.generic([], cond, [], body)
                i = end
                continue
            if t == "for":
                close = match_close(toks, i + 1)
                header = split_top(toks[i + 2:close], ";")
                if len(header) != 3:
                    raise Unsupported("for loop header")
                init, cond, inc = header
                end = stmt_end(toks, close + 1)
                body = self.rewrite(toks[close + 1:end])
                if self.valid(init, cond, inc, body):
                    out += ["for", "("] + init + [";"] + cond + [";"] + inc + [")"] + body
                else:
                    out += self.generic(init, cond, inc, body)
                i = end
                continue
            out.append(t)
            i += 1
        return out

    def generic(self, init, cond, inc, body):
        self.rewritten += 1
        self.count += 1
        k = f"_ac_l{self.count}"
        if body and body[0] != "{":
            body = ["{"] + body + ["}"]
        cap = self.cap(init, cond, inc)
        res = ["{"]
        if init:
            res += init + [";"]
        res += ["for", "(", "int", k, "=", "0", ";", k, "<", str(cap), ";", k, "++", ")", "{"]
        if inc:
            res += ["if", "(", k, ">", "0", ")", "{"] + inc + [";", "}"]
        if cond:
            res += ["if", "(", "!", "("] + cond + [")", ")", "break", ";"]
        res += body + ["}", "}"]
        return res


def array_constructors(toks):
    out = []
    i = 0
    while i < len(toks):
        if (i + 7 < len(toks) and toks[i] in TYPES and is_ident(toks[i + 1]) and toks[i + 2] == "[" and toks[i + 4] == "]"
                and toks[i + 5] == "=" and toks[i + 6] == toks[i] and toks[i + 7] == "["):
            name = toks[i + 1]
            close = match_close(toks, i + 7)
            if toks[close + 1] != "(":
                raise Unsupported("array constructor")
            end = match_close(toks, close + 1)
            items = split_top(toks[close + 2:end], ",")
            out += toks[i:i + 5] + [";"]
            for n, item in enumerate(items):
                out += [name, "[", str(n), "]", "="] + item + [";"]
            i = end + 2
            continue
        out.append(toks[i])
        i += 1
    return out


def declared_names(toks):
    names = set()
    for i in range(1, len(toks)):
        if is_ident(toks[i]) and toks[i - 1] in TYPES | {"const", "in", "out", "inout"} and toks[i] not in TYPES:
            if i + 1 < len(toks) and toks[i + 1] in ("(", "=", ";", ",", "[", ")"):
                names.add(toks[i])
    for i in range(len(toks) - 2):
        if toks[i] == "," and is_ident(toks[i + 1]) and toks[i + 2] in ("=", ";", ",", "["):
            names.add(toks[i + 1])
    return names


def global_consts(toks):
    consts = {}
    for i in range(len(toks) - 3):
        if toks[i] == "const" and toks[i + 1] in ("int", "float") and is_ident(toks[i + 2]) and toks[i + 3] == "=":
            j = i + 4
            expr = []
            while j < len(toks) and toks[j] not in (";", ","):
                expr.append(toks[j])
                j += 1
            val = None
            if all(is_number(t) or t in "()+-*/" for t in expr) and expr:
                try:
                    val = float(eval("".join(expr), {"__builtins__": {}}, {}))
                except Exception:
                    val = None
            consts[toks[i + 2]] = val
    return consts


def format_tokens(toks):
    out = []
    prev = ""
    indent = 0
    for t in toks:
        if t == "}":
            indent = max(0, indent - 1)
        if out and out[-1].endswith("\n"):
            out.append("    " * indent)
        elif prev and (is_ident(prev) or is_number(prev)) and (is_ident(t) or is_number(t)):
            out.append(" ")
        elif prev in ("return", "else") and t not in (";",):
            out.append(" ")
        out.append(t)
        if t == "{":
            indent += 1
            out.append("\n")
        elif t == "}" or t == ";":
            out.append("\n")
        prev = t
    return "".join(out)


def fix_for_headers(text):
    lines = text.split("\n")
    out = []
    buf = None
    for line in lines:
        if buf is not None:
            buf += " " + line.strip()
            if buf.count("(") <= buf.count(")"):
                out.append(buf)
                buf = None
            continue
        if re.match(r"\s*for\s*\(", line) and line.count("(") > line.count(")"):
            buf = line
            continue
        out.append(line)
    if buf is not None:
        out.append(buf)
    return "\n".join(out)


def text_of(ref, strings, fixes=None, fallback=""):
    if ref is None:
        return fallback
    if ref.startswith("@string/"):
        return strings.get(ref[len("@string/"):], fallback)
    if ref.startswith("@am:string/"):
        key = ref[len("@am:string/"):]
        if fixes and key in fixes:
            return fixes[key]
        m = re.match(r"effect_param_(\w+)", key)
        if m:
            return m.group(1).replace("_", " ").title()
        return fallback
    return ref


def readable(ident):
    s = re.sub(r"([a-z])([A-Z])", r"\1 \2", ident).replace("_", " ").strip()
    return s[:1].upper() + s[1:].lower() if s.isupper() else s[:1].upper() + s[1:]


def scope_problems(root):
    why = []
    for tag in ("passes", "iterations", "script"):
        if root.find(f".//{tag}") is not None:
            why.append({"passes": "needs several passes", "iterations": "needs repeated passes", "script": "needs a script"}[tag])
    shaders = root.findall(".//shader")
    if any(s.get("type") == "vertex" for s in shaders):
        why.append("needs a vertex shader")
    for tex in root.iter("texture"):
        kind = tex.get("srcType")
        if kind in ("buffer", "image", "comp"):
            why.append({"buffer": "needs an extra pass buffer", "image": "needs an extra image", "comp": "needs another composition"}[kind])
    frags = [s for s in shaders if s.get("type") != "vertex"]
    if not frags:
        why.append("has no shader")
    elif len(frags) > 1:
        why.append("has several shaders")
    out = []
    for w in why:
        if w not in out:
            out.append(w)
    return out


def num(v, default=0.0):
    try:
        f = float(v)
        return f if math.isfinite(f) else default
    except (TypeError, ValueError):
        return default


def clean(f):
    return int(f) if float(f).is_integer() and abs(f) < 1e15 else round(f, 6)


def convert_params(root, strings):
    params, uniforms, repl, textures, setup = [], [], {}, set(), []
    param_root = root.find("params")
    nodes = []
    if param_root is not None:
        for node in param_root:
            if node.tag == "section" and len(node):
                nodes.append(node)
                nodes.extend(list(node))
            else:
                nodes.append(node)
    else:
        for node in root:
            if node.tag == "section":
                nodes.append(node)
                nodes.extend(list(node))
    section = None
    used_ids = set()

    def pid(raw):
        new = raw + "_" if raw in SKSL_RESERVED or raw in ENGINE_NAMES or raw.startswith("ac") and raw[2:3].isupper() else raw
        if new != raw:
            repl[raw] = [new]
        used_ids.add(new)
        return new

    for node in nodes:
        tag = node.tag
        label_ref = node.get("label") or node.get("name")
        ident = node.get("id")
        if tag == "section":
            section = text_of(node.get("text") or node.get("label"), strings) or None
            continue
        if tag in ("tip",) or ident is None:
            continue
        label = text_of(label_ref, strings, fallback=readable(ident)) or readable(ident)
        label = label[:60]
        if tag == "texture":
            # Accept both src="content" and srcType="content" for compatibility
            src_type = node.get("srcType") or node.get("src")
            if src_type != "content":
                raise Unsupported(f"texture {src_type}")
            textures.add(ident)
            # Replace texture identifier with texture unit index (0 for content)
            repl[ident] = ["0"]
            continue
        if tag == "param":
            tag = node.get("type") or "slider"
        p = None
        if tag in ("slider", "spinner", "float"):
            kind = node.get("type")
            name = pid(ident)
            lo, hi = num(node.get("min"), -1e6), num(node.get("max"), 1e6)
            if lo > hi:
                lo, hi = hi, lo
            d = num(node.get("default"), lo if lo > -1e6 else 0.0)
            step = num(node.get("step"), 1.0 if kind == "integer" else 0.01) or 0.01
            if kind == "integer":
                step = max(1.0, step)
            p = {"id": name, "label": label, "type": "angle" if kind == "angle" else "float", "default": clean(d), "min": clean(lo), "max": clean(hi), "step": clean(abs(step))}
            if kind == "percent":
                p["percent"] = True
            if tag == "slider":
                p["slider"] = True
            uniforms.append(f"uniform float {name};")
        elif tag == "color":
            name = pid(ident)
            d = (node.get("default") or "#FFFFFFFF").strip()
            if not re.fullmatch(r"#[0-9A-Fa-f]{8}|#[0-9A-Fa-f]{6}", d):
                d = "#FFFFFFFF"
            p = {"id": name, "label": label, "type": "color", "default": d.lower()}
            uniforms.append(f"layout(color) uniform half4 {name};")
        elif tag == "point":
            name = pid(ident)
            d = [num(x) for x in (node.get("default") or "0,0").split(",")][:2]
            while len(d) < 2:
                d.append(0.0)
            p = {"id": name, "label": label, "type": "point", "default": [clean(d[0]), clean(d[1])], "step": clean(num(node.get("step"), 1.0) or 1.0)}
            if node.get("min") is not None and node.get("max") is not None:
                p["min"], p["max"] = clean(num(node.get("min"))), clean(num(node.get("max")))
            uniforms.append(f"uniform float2 {name};")
        elif tag == "switch":
            name = ident + "_on"
            used_ids.add(name)
            p = {"id": name, "label": label, "type": "switch", "default": (node.get("default") or "false").strip().lower() == "true"}
            uniforms.append(f"uniform float {name};")
            repl[ident] = ["(", name, ">", "0.5", ")"]
        elif tag == "selector":
            choices = [c for c in node if c.tag == "choice"]
            if not choices:
                continue
            values = [int(num(c.get("value"), k)) for k, c in enumerate(choices)]
            options = [(text_of(c.get("label"), strings, fallback=str(v)) or str(v))[:40] for c, v in zip(choices, values)]
            dv = int(num(node.get("default"), values[0]))
            index = values.index(dv) if dv in values else 0
            if values == list(range(len(values))):
                name = pid(ident)
                uniforms.append(f"uniform float {name};")
            else:
                name = ident + "_ix"
                used_ids.add(name)
                uniforms.append(f"uniform float {name};")
                cases = " ".join(f"if (k == {k}) return {v};" for k, v in enumerate(values[:-1]))
                uniforms.append(f"int {ident}_v;")
                uniforms.append(f"int _ac_{ident}(int k) {{ {cases} return {values[-1]}; }}")
                setup.append(f"{ident}_v = _ac_{ident}(int({name}));")
                repl[ident] = [ident + "_v"]
            p = {"id": name, "label": label, "type": "choice", "default": index, "options": options}
        elif tag == "xyz":
            d = [num(x) for x in (node.get("default") or "0,0,0").split(",")][:3]
            while len(d) < 3:
                d.append(0.0)
            angle = node.get("type") == "rotate"
            names = []
            for axis, v in zip("xyz", d):
                n = f"{ident}_{axis}"
                names.append(n)
                used_ids.add(n)
                q = {"id": n, "label": f"{label} {axis.upper()}", "type": "angle" if angle else "float", "default": clean(v), "step": clean(num(node.get("step"), 1.0) or 1.0)}
                if section:
                    q["section"] = section
                params.append(q)
                uniforms.append(f"uniform float {n};")
            repl[ident] = ["float3", "(", names[0], ",", names[1], ",", names[2], ")"]
            continue
        elif tag == "orient":
            repl[ident] = ["_ac_orient"]
            uniforms.append("uniform float3x3 orient;")
            setup.append("_ac_orient = float4x4(float4(orient[0], 0.0), float4(orient[1], 0.0), float4(orient[2], 0.0), float4(0.0, 0.0, 0.0, 1.0));")
            if node.get("invert") == "true":
                setup.append("_ac_orient = transpose4(_ac_orient);")
            uniforms.append("float4x4 _ac_orient;")
            continue
        else:
            raise Unsupported(f"parameter <{tag}>")
        if section:
            p["section"] = section
        params.append(p)
    if len(params) > 32:
        raise Unsupported(f"{len(params)} settings (the limit is 32)")
    return params, uniforms, repl, textures, setup


AUTO = {
    "acScreenSize": "float2 acScreenSize;",
    "acScreenNorm": "float2 acScreenNorm;",
    "acPreviewSize": "float2 acPreviewSize;",
    "acTime": "float acTime;",
    "acLayerSize": "float2 acLayerSize;",
    "acLayerCenter": "float2 acLayerCenter;",
    "acLayerCenterNorm": "float2 acLayerCenterNorm;",
    "acLayerNorm": "float2 acLayerNorm;",
    "acLayerPivot": "float2 acLayerPivot;",
    "acLayerToScreen": "float4x4 acLayerToScreen;",
    "_ac_fc": "float4 _ac_fc;",
    # Nova-specific uniforms
    "acTamanhoDaTela": "float2 acTamanhoDaTela;",
    "acTamanhoDaCamada": "float2 acTamanhoDaCamada;",
    "acCamadaParaTela": "float3x3 acCamadaParaTela;",
    "acParaTela": "float3x3 acParaTela;",
    # Nova built-ins that map to existing uniforms
    "acResolution": "float2 acResolution;",
    "acEscalaDePixel": "float acEscalaDePixel;",
}


def drop_sampler_params(toks, textures):
    out, i = [], 0
    while i < len(toks):
        if toks[i] in ("sampler2D", "samplerExternalOES") and i + 1 < len(toks) and is_ident(toks[i + 1]) and out and out[-1] in ("(", ","):
            textures.add(toks[i + 1])
            i += 2
            if out[-1] == ",":
                out.pop()
            elif i < len(toks) and toks[i] == ",":
                i += 1
            continue
        out.append(toks[i])
        i += 1
    res, i = [], 0
    while i < len(out):
        t = out[i]
        if t == "(" and res and is_ident(res[-1]) and res[-1] not in ("texture2DCv", "texture2D", "texture", "texture2DLod", "textureLod", "texelFetch", "textureSize"):
            close = match_close(out, i)
            args = split_top(out[i + 1:close], ",")
            kept = [a for a in args if not any(a in ([x, ".", "texture"], [x]) for x in textures)]
            if len(kept) != len(args):
                inner = []
                for k, a in enumerate(kept):
                    inner += ([","] if k else []) + a
                res += ["("] + drop_sampler_params(inner, textures) + [")"]
                i = close + 1
                continue
        res.append(t)
        i += 1
    return res


def translate(src, params_repl, textures, setup, param_bounds):
    toks, nls = preprocess(src)
    out = []
    i = 0
    while i < len(toks):
        t = toks[i]
        if t == "precision":
            while toks[i] != ";":
                i += 1
            i += 1
            continue
        if t in QUALIFIERS:
            i += 1
            continue
        out.append(t)
        i += 1
    toks = out
    es3_in, es3_out = set(), set()
    out, i, depth = [], 0, 0
    while i < len(toks):
        t = toks[i]
        if t in "{(":
            depth += 1
        elif t in "})":
            depth -= 1
        if depth == 0 and t in ("in", "out", "varying", "attribute", "uniform") and i + 2 < len(toks) and (toks[i + 1] in TYPES or toks[i + 1] in ("sampler2D", "samplerExternalOES")):
            end = toks.index(";", i)
            names = [x for x in toks[i + 2:end] if is_ident(x)]
            if t in ("in", "varying"):
                es3_in.update(names)
            elif t == "out":
                es3_out.update(names)
            elif toks[i + 1].startswith("sampler"):
                textures.update(names)
            i = end + 1
            continue
        out.append(t)
        i += 1
    toks = out
    toks = drop_sampler_params(toks, textures)
    out, i = [], 0
    reads = False
    while i < len(toks):
        t = toks[i]
        if t in ("texture2DCv", "texture2D", "texture", "texture2DLod", "textureLod") and i + 1 < len(toks) and toks[i + 1] == "(":
            close = match_close(toks, i + 1)
            args = split_top(toks[i + 2:close], ",")
            first = args[0]
            if not any(first in ([x, ".", "texture"], [x]) for x in textures):
                raise Unsupported(f"{t} reads {''.join(first)}")
            if len(args) < 2:
                raise Unsupported(f"{t} without coordinates")
            out += ["_ac_tex", "("] + args[1] + [")"]
            reads = True
            i = close + 1
            continue
        # Nova-specific: texelFetch and textureSize use integer texture units (not samplers)
        # Allow them to use texture identifiers as first argument
        if t in ("texelFetch", "textureSize") and i + 1 < len(toks) and toks[i + 1] == "(":
            close = match_close(toks, i + 1)
            args = split_top(toks[i + 2:close], ",")
            first = args[0]
            if not any(first in ([x, ".", "texture"], [x]) for x in textures):
                raise Unsupported(f"{t} reads {''.join(first)}")
            # Keep all arguments - function replacement will handle the rename
            out += [t, "("] + [tok for arg in args for tok in (arg + [","] if arg != args[-1] else arg)] + [")"]
            i = close + 1
            continue
        if t in textures and i + 2 < len(toks) and toks[i + 1] == "." and toks[i + 2] == "size":
            out += ["acScreenSize"]
            i += 3
            continue
        if t == "getTexSize" and i + 1 < len(toks) and toks[i + 1] == "(":
            i += 1
            continue
        if t in textures:
            raise Unsupported(f"uses the texture {t} in an unsupported way")
        out.append(t)
        i += 1
    toks = out
    if any(t in ("sampler2D", "samplerExternalOES") for t in toks):
        raise Unsupported("uses a sampler in an unsupported way")
    declared = declared_names(toks)
    renames = {n: [n + "_"] for n in declared if n in SKSL_RESERVED and n != "main"}
    out = []
    for k, t in enumerate(toks):
        prev = toks[k - 1] if k else ""
        if prev == ".":
            out.append(t)
            continue
        if t in params_repl and t not in declared:
            out += params_repl[t]
        elif t in renames:
            out += renames[t]
        elif t in es3_out or t == "gl_FragColor":
            out.append("_ac_out")
        elif t in es3_in:
            out.append("acScreenNorm")
        elif t == "gl_FragCoord":
            out.append("_ac_fc")
        elif t == "main":
            out.append("_ac_main")
        elif t == "iTime" and "iTime" not in declared:
            out.append("acTime")
        elif t == "acResolution" and "acResolution" not in declared:
            out.append("size")
        elif t == "acEscalaDePixel" and "acEscalaDePixel" not in declared:
            out.append("acEscalaDePixel")
        elif t == "acTexelSize" and "acTexelSize" not in declared:
            # Nova's acTexelSize = 1.0 / acScreenSize
            out += ["float2(", "1.0", ")", "/", "acScreenSize"]
        else:
            out.append(t)
    toks = out
    # Replace GLSL types not available in Skia ES2 (uint, uvec2, uvec3, uvec4, mat2, mat3, mat4, etc.)
    type_replacements = {
        "uint": "int",
        "uvec2": "ivec2",
        "uvec3": "ivec3",
        "uvec4": "ivec4",
        "mat2": "float2x2",
        "mat3": "float3x3",
        "mat4": "float4x4",
    }
    out = []
    for t in toks:
        if t in type_replacements:
            out.append(type_replacements[t])
        else:
            out.append(t)
    toks = out
    # Replace GLSL functions not available in Skia ES2
    func_replacements = {
        "inverse": "_nova_inverse_mat3",
        "isinf": "_nova_isinf",
        "isnan": "_nova_isnan",
        "texelFetch": "_nova_texelFetch",
        "textureSize": "_nova_textureSize",
        "uintBitsToFloat": "_nova_uintBitsToFloat",
        "floatBitsToUint": "_nova_floatBitsToUint",
        "intBitsToFloat": "_nova_intBitsToFloat",
        "floatBitsToInt": "_nova_floatBitsToInt",
        "acPontoNoBuffer": "_nova_acPontoNoBuffer",
        "min": "_nova_min",
        "max": "_nova_max",
        "unpackHalf2x16": "_nova_unpackHalf2x16",
        "packHalf2x16": "_nova_packHalf2x16",
    }
    out = []
    for k, t in enumerate(toks):
        if t in func_replacements:
            out.append(func_replacements[t])
        else:
            out.append(t)
    toks = out
    if "_ac_main" not in toks:
        raise Unsupported("no main function")
    toks = array_constructors(toks)
    consts = global_consts(toks)
    loops = Loops(consts, param_bounds)
    toks = loops.rewrite(toks)
    return toks, reads, loops.rewritten


def fix_float_vector_division(body):
    """Fix cases where float literals are divided by vector variables.
    e.g., '1.0 / acScreenSize' -> 'vec2(1.0) / acScreenSize'
    Also handles: '1.0 / size' -> 'vec2(1.0) / size' etc.
    """
    # Known vector uniforms/variables and their types
    vector_vars = {
        'size': 'float2',
        'visible': 'float4',
        'layer': 'float2',
        'fromLayer': 'float3x3',
        'toLayer': 'float3x3',
        'acScreenSize': 'float2',
        'acScreenNorm': 'float2',
        'acPreviewSize': 'float2',
        'acLayerSize': 'float2',
        'acLayerCenter': 'float2',
        'acLayerPivot': 'float2',
        'acLayerCenterNorm': 'float2',
        'acLayerNorm': 'float2',
        'acTamanhoDaTela': 'float2',
        'acTamanhoDaCamada': 'float2',
        'acCamadaParaTela': 'float3x3',
        'acParaTela': 'float3x3',
        '_ac_scale': 'float2',
        '_ac_p': 'float2',
        '_ac_fc': 'float4',
    }
    
    import re
    lines = body.split('\n')
    out_lines = []
    
    for line in lines:
        # Look for patterns like: float_literal / vector_var
        # Match: number / identifier
        # We need to be careful not to match things like: 1.0 / 2.0
        def replace_div(match):
            num = match.group(1)
            op = match.group(2)
            var = match.group(3)
            # Check if the variable is a known vector type
            if var in vector_vars:
                vec_type = vector_vars[var]
                if vec_type in ('float2', 'float3', 'float4'):
                    dim = int(vec_type[-1])
                    return f'{vec_type}({num}) {op} {var}'
            return match.group(0)
        
        # Also handle: vector_var / float_literal
        def replace_div_rev(match):
            var = match.group(1)
            op = match.group(2)
            num = match.group(3)
            if var in vector_vars:
                vec_type = vector_vars[var]
                if vec_type in ('float2', 'float3', 'float4'):
                    dim = int(vec_type[-1])
                    return f'{var} {op} {vec_type}({num})'
            return match.group(0)
        
        # Pattern: number / ident (with optional parens around ident)
        line = re.sub(r'(\d+\.\d*|\d+)\s*(/)\s*\(?([a-zA-Z_]\w*)\)?', replace_div, line)
        # Pattern: ident / number (with optional parens around ident)
        line = re.sub(r'\(?([a-zA-Z_]\w*)\)?\s*(/)\s*(\d+\.\d*|\d+)', replace_div_rev, line)
        
        out_lines.append(line)
    
    return '\n'.join(out_lines)


def extract_global_vars(body):
    """Extract global variable declarations from shader body and return modified body and list of vars."""
    lines = body.split("\n")
    out_lines = []
    global_vars = []  # list of (type, name, initializer)
    in_function = False
    brace_depth = 0
    
    for line in lines:
        stripped = line.strip()
        # Track function scope
        if "{" in line:
            brace_depth += line.count("{")
        if "}" in line:
            brace_depth -= line.count("}")
        
        # Detect function definition (return type + name + (params) at brace_depth 0)
        is_func_def = False
        if brace_depth == 1 and "(" in stripped and ")" in stripped and not stripped.startswith("//"):
            # Check if it looks like a function definition
            before_paren = stripped.split("(")[0].strip()
            if before_paren and not before_paren.startswith("if") and not before_paren.startswith("for") and not before_paren.startswith("while"):
                is_func_def = True
        
        if is_func_def:
            in_function = True
        elif brace_depth == 0 and in_function:
            in_function = False
        
        # Check for global variable declaration (at brace_depth 0, not in function)
        if brace_depth == 0 and not in_function and stripped and not stripped.startswith("//") and not stripped.startswith("#"):
            # Match type name [= value] ; pattern (including comma-separated: type a, b, c;)
            import re
            m = re.match(r"^(const\s+)?(bool|int|float|vec[2-4]|ivec[2-4]|bvec[2-4]|mat[2-4]|half|half[2-4]|float[2-4])\s+([^;]+);$", stripped)
            if m:
                is_const = m.group(1) is not None
                var_type = m.group(2)
                # Split comma-separated names
                var_names_part = m.group(3).strip()
                var_names = [v.strip().split('=')[0].strip() for v in var_names_part.split(',')]
                if not is_const:
                    for var_name in var_names:
                        global_vars.append((var_type, var_name, None))
                    continue  # Skip this line (will be moved to main)
        out_lines.append(line)
    
    return "\n".join(out_lines), global_vars


def update_ac_main_signature(body, vars_list):
    """Update _ac_main function signature to accept vars as parameters.
    vars_list can be tuples of (type, name) or (type, name, initializer).
    The new parameters are ordered to match the call order (vars_list order).
    """
    lines = body.split("\n")
    out_lines = []
    
    for line in lines:
        stripped = line.strip()
        # Find _ac_main function definition (handle various formatting)
        if stripped.startswith("void _ac_main"):
            # Check if it has parameters
            if "(" in stripped and ")" in stripped:
                # Has parameter list
                before_paren = stripped.split("(")[0].strip()
                after_paren = stripped.split(")", 1)[1] if ")" in stripped else ""
                # Build parameter list from vars_list order (matching call order)
                new_params = []
                seen = set()
                for var_type, var_name, *rest in vars_list:
                    if var_name not in seen:
                        new_params.append((var_type, var_name))
                        seen.add(var_name)
                
                new_params_str = ", ".join(f"{t} {n}" for t, n in new_params)
                out_lines.append(f"{before_paren} ({new_params_str}){after_paren}")
            else:
                out_lines.append(line)
        else:
            out_lines.append(line)
    
    return "\n".join(out_lines)


def update_function_signatures(body, global_vars):
    """Update all function signatures that use global vars to accept them as parameters."""
    # Preserve declaration order
    global_var_names = [name for _, name, _ in global_vars]
    global_var_types = {name: var_type for var_type, name, _ in global_vars}
    global_var_names_set = set(global_var_names)
    
    lines = body.split("\n")
    func_uses_globals = set()
    
    # First pass: identify functions that use global vars
    # We need to parse function definitions properly
    brace_depth = 0
    in_function = False
    current_func_name = None
    
    for line in lines:
        stripped = line.strip()
        if "{" in line:
            brace_depth += line.count("{")
        if "}" in line:
            brace_depth -= line.count("}")
        
        # Detect function definition: return_type name(params) {  OR  name(params) {
        # At brace_depth 1, we're at the opening brace of a function
        is_func_def = False
        if brace_depth == 1 and "(" in stripped and ")" in stripped and not stripped.startswith("//"):
            before_paren = stripped.split("(")[0].strip()
            # Check if it looks like a function definition (has return type or is a known function pattern)
            # Valid function defs: "void name", "float name", "vec2 name", "int name", etc. followed by name
            # Also handle "name(params)" for functions without explicit return type (though rare in GLSL)
            parts = before_paren.split()
            if len(parts) >= 1:
                # Last part should be the function name
                # First parts (if any) should be return type
                potential_name = parts[-1]
                # Check if it's a valid identifier (not a keyword, not an assignment)
                if potential_name and not potential_name.startswith("if") and not potential_name.startswith("for") and not potential_name.startswith("while") and "=" not in potential_name:
                    # Additional check: the line should end with "{" or have "{" after the params
                    if "{" in stripped:
                        is_func_def = True
        
        if is_func_def:
            in_function = True
            before_paren = stripped.split("(")[0].strip()
            current_func_name = before_paren.split()[-1] if before_paren else None
        elif brace_depth == 0 and in_function:
            in_function = False
            current_func_name = None
        
        # Check if this line uses any global var
        if in_function and current_func_name:
            for gv_name in global_var_names:
                # Use word boundary to avoid partial matches
                import re
                if re.search(rf"\b{re.escape(gv_name)}\b", stripped):
                    func_uses_globals.add(current_func_name)
    
    # Second pass: update function signatures and calls
    brace_depth = 0
    in_function = False
    current_func_name = None
    out_lines = []
    
    for line in lines:
        stripped = line.strip()
        if "{" in line:
            brace_depth += line.count("{")
        if "}" in line:
            brace_depth -= line.count("}")
        
        # Detect function definition
        is_func_def = False
        if brace_depth == 1 and "(" in stripped and ")" in stripped and not stripped.startswith("//"):
            before_paren = stripped.split("(")[0].strip()
            parts = before_paren.split()
            if len(parts) >= 1:
                potential_name = parts[-1]
                if potential_name and not potential_name.startswith("if") and not potential_name.startswith("for") and not potential_name.startswith("while") and "=" not in potential_name:
                    if "{" in stripped:
                        is_func_def = True
        
        if is_func_def:
            in_function = True
            before_paren = stripped.split("(")[0].strip()
            current_func_name = before_paren.split()[-1] if before_paren else None
            # Update signature if this function uses globals
            if current_func_name in func_uses_globals:
                before_paren = stripped.split("(")[0].strip()
                after_paren = stripped.split(")", 1)[1] if ")" in stripped else ""
                params_inside = stripped.split("(", 1)[1].split(")")[0].strip()
                # Add global var parameters (in declaration order)
                new_params = []
                if params_inside:
                    new_params.append(params_inside)
                for gv_name in global_var_names:
                    if gv_name in global_var_types:
                        new_params.append(f"{global_var_types[gv_name]} {gv_name}")
                new_params_str = ", ".join(new_params)
                out_lines.append(f"{before_paren} ({new_params_str}){after_paren}")
                continue
        elif brace_depth == 0 and in_function:
            in_function = False
            current_func_name = None
        
        # Update function calls to functions that use globals
        updated_line = line
        for func_name in func_uses_globals:
            # Find function calls with balanced parentheses
            updated_line = replace_function_calls(updated_line, func_name, global_var_names, global_var_types)
        
        out_lines.append(updated_line)
    
    return "\n".join(out_lines)


def replace_function_calls(line, func_name, global_var_names, global_var_types):
    """Replace calls to func_name with added global var arguments, handling nested parentheses."""
    import re
    result = []
    i = 0
    pattern = rf"\b{re.escape(func_name)}\s*\("
    while i < len(line):
        # Check for function call at current position
        match = re.match(pattern, line[i:])
        if match:
            # Found function name followed by (
            result.append(line[i:i+match.end()])
            i += match.end()
            # Now find the matching closing parenthesis
            paren_count = 1
            args_start = i
            while i < len(line) and paren_count > 0:
                if line[i] == '(':
                    paren_count += 1
                elif line[i] == ')':
                    paren_count -= 1
                i += 1
            # i is now after the matching )
            args = line[args_start:i-1]  # exclude the closing )
            # Build new call with global vars appended (in declaration order)
            new_args = []
            if args.strip():
                new_args.append(args.strip())
            for gv_name in global_var_names:
                if gv_name in global_var_types:
                    new_args.append(gv_name)
            result.append(f"{', '.join(new_args)})")
        else:
            result.append(line[i])
            i += 1
    return "".join(result)


def replace_clamp_calls(code):
    """Replace clamp() calls with type-specific versions for int/ivec types."""
    import re
    result = []
    i = 0
    while i < len(code):
        # Look for "clamp(" 
        if code[i:].startswith("clamp("):
            i += 6  # len("clamp(")
            # Find matching closing parenthesis, handling ternary operators
            paren_count = 1
            ternary_depth = 0
            args_start = i
            while i < len(code) and paren_count > 0:
                ch = code[i]
                if ch == '(' or ch == '[' or ch == '{':
                    paren_count += 1
                elif ch == ')' or ch == ']' or ch == '}':
                    paren_count -= 1
                elif ch == '?' and paren_count == 1:
                    ternary_depth += 1
                elif ch == ':' and paren_count == 1 and ternary_depth > 0:
                    ternary_depth -= 1
                i += 1
            # i is now after the matching )
            args_str = code[args_start:i-1]  # exclude the closing )
            # Parse arguments (split by comma at depth 0, ignoring ternary)
            args = []
            cur = []
            depth = 0
            ternary_depth = 0
            for ch in args_str:
                if ch == '(' or ch == '[' or ch == '{':
                    depth += 1
                    cur.append(ch)
                elif ch == ')' or ch == ']' or ch == '}':
                    depth -= 1
                    cur.append(ch)
                elif ch == '?' and depth == 0:
                    ternary_depth += 1
                    cur.append(ch)
                elif ch == ':' and depth == 0 and ternary_depth > 0:
                    ternary_depth -= 1
                    cur.append(ch)
                elif ch == ',' and depth == 0 and ternary_depth == 0:
                    args.append("".join(cur).strip())
                    cur = []
                else:
                    cur.append(ch)
            if cur:
                args.append("".join(cur).strip())
            
            # Determine replacement based on arguments
            # Only replace with int/ivec versions if ALL arguments appear to be int types
            replacement = "clamp"
            if len(args) >= 3:
                first_arg = args[0]
                if first_arg.startswith("ivec2("):
                    replacement = "_nova_clamp_ivec2"
                elif first_arg.startswith("ivec3("):
                    replacement = "_nova_clamp_ivec3"
                elif first_arg.startswith("ivec4("):
                    replacement = "_nova_clamp_ivec4"
                else:
                    # Check if ALL args look like int (no decimal point, no 'f'/'F', not starting with float/vec/half)
                    def looks_like_int(arg):
                        arg = arg.strip()
                        if any(c in arg for c in '.fF'):
                            return False
                        if arg.startswith(("float", "vec", "half")):
                            return False
                        # Check for float literals like 1.0, 0.5, etc.
                        # Also check for function calls that return float
                        return True
                    
                    if all(looks_like_int(arg) for arg in args[:3]):
                        replacement = "_nova_clamp_int"
            
            # Add the replacement function name and arguments
            result.append(replacement + "(" + args_str + ")")
        else:
            result.append(code[i])
            i += 1
    return "".join(result)


def replace_mod_operator(code):
    """Replace % operator with _nova_mod_int function calls."""
    # This is a simplified replacement that handles common patterns:
    # - var % var
    # - var % constant
    # - (expr) % var/constant
    # We scan for % at paren_depth 0 and replace with function call
    result = []
    i = 0
    while i < len(code):
        if code[i] == '%':
            # Found % operator. Need to find left and right operands.
            # Left operand: scan backwards to find the start of the expression
            # Right operand: scan forwards to find the end of the expression
            
            # Find left operand (scan backwards)
            left_end = i
            left_start = find_left_operand(code, i)
            left_operand = code[left_start:left_end].strip()
            
            # Find right operand (scan forwards)
            right_start = i + 1
            right_end = find_right_operand(code, i + 1)
            right_operand = code[right_start:right_end].strip()
            
            # Replace with function call
            # Remove the left operand from result (it was already added)
            # We need to backtrack in result to remove the left operand
            result_str = "".join(result)
            if result_str.endswith(left_operand):
                result_str = result_str[:-len(left_operand)]
                result = [result_str]
            
            result.append(f"_nova_mod_int({left_operand}, {right_operand})")
            i = right_end
        else:
            result.append(code[i])
            i += 1
    return "".join(result)


def find_left_operand(code, pos):
    """Find the start of the left operand of an operator at pos."""
    # Scan backwards, tracking paren depth
    depth = 0
    i = pos - 1
    # Skip whitespace
    while i >= 0 and code[i].isspace():
        i -= 1
    end = i + 1
    while i >= 0:
        ch = code[i]
        if ch == ')' or ch == ']' or ch == '}':
            depth += 1
        elif ch == '(' or ch == '[' or ch == '{':
            depth -= 1
            if depth < 0:
                break
        elif depth == 0 and ch in '+-*/%<>=!&|^~?:,;':
            # Found another operator at same depth
            break
        i -= 1
    return i + 1


def find_right_operand(code, pos):
    """Find the end of the right operand of an operator at pos-1."""
    # Scan forwards, tracking paren depth
    depth = 0
    i = pos
    # Skip whitespace
    while i < len(code) and code[i].isspace():
        i += 1
    start = i
    while i < len(code):
        ch = code[i]
        if ch == '(' or ch == '[' or ch == '{':
            depth += 1
        elif ch == ')' or ch == ']' or ch == '}':
            depth -= 1
            if depth < 0:
                break
        elif depth == 0 and ch in '+-*/%<>=!&|^~?:,;':
            # Found another operator at same depth
            break
        i += 1
    return i


def build_sksl(toks, uniforms, setup, reads, y_up):
    used = set(toks) | {w for line in setup for w in re.findall(r"\w+", line)}
    needs_layer = bool(used & {"acLayerSize", "acLayerCenter", "acLayerCenterNorm", "acLayerNorm", "acLayerPivot", "acLayerToScreen"})
    needs_nova_layer = bool(used & {"acTamanhoDaTela", "acTamanhoDaCamada", "acCamadaParaTela", "acParaTela", "acTela"})
    head = ["uniform shader image;", "uniform float2 size;", "uniform float4 visible;"]
    if "acTime" in used:
        head.append("uniform float time;")
    if needs_layer or needs_nova_layer:
        head += ["uniform float2 layer;", "uniform float3x3 fromLayer;", "uniform float3x3 toLayer;"]
    
    # Separate actual uniforms from mutable globals (which need to be moved to main())
    actual_uniforms = []
    extra_global_vars = []  # (type, name, initializer) from uniforms list
    for u in uniforms:
        stripped = u.strip()
        if stripped.startswith("uniform ") or stripped.startswith("layout("):
            actual_uniforms.append(u)
        else:
            # This is a mutable global declaration or function - parse it
            # Match: type name [= value] ;  OR  type name(params) { ... }
            # Check if it's a variable declaration (ends with ;)
            m = re.match(r"^(const\s+)?(int|float|vec[2-4]|ivec[2-4]|bvec[2-4]|mat[2-4]|half|half[2-4]|float[2-4]|float[2-4]x[2-4])\s+(\w+)\s*(?:=\s*([^;]+))?\s*;$", stripped)
            if m:
                is_const = m.group(1) is not None
                var_type = m.group(2)
                var_name = m.group(3)
                initializer = m.group(4)
                if not is_const:
                    extra_global_vars.append((var_type, var_name, initializer))
            # Functions (ending with {) stay in head
            else:
                actual_uniforms.append(u)
    head += actual_uniforms
    # NOTE: Do NOT add mutable globals here (like _ac_out, acScreenSize, etc.)
    # They will be declared as local variables in main() to comply with Skia ES2
    if "transpose4" in used:
        head.append("float4x4 transpose4(float4x4 m) { return float4x4(m[0][0], m[1][0], m[2][0], m[3][0], m[0][1], m[1][1], m[2][1], m[3][1], "
                    "m[0][2], m[1][2], m[2][2], m[3][2], m[0][3], m[1][3], m[2][3], m[3][3]); }")
    fy = "1.0 - " if y_up else ""
    head.append("float2 _ac_norm(float2 p) { return float2(p.x / size.x, %s(p.y / size.y)); }" % fy)
    head.append("float2 _ac_pixel(float2 uv) { return float2(uv.x, %suv.y) * size; }" % fy)
    if reads:
        head.append("float4 _ac_tex(float2 uv) { return float4(image.eval(visible.xy + clamp(_ac_pixel(uv), float2(0.5), size - 0.5))); }")
    # Nova-specific: acTela function (screen coord -> UV with y_up handling)
    if "acTela" in used:
        head.append("float2 acTela(float2 p) { return float2(p.x / size.x, %s(p.y / size.y)); }" % fy)
    # Nova-specific: inverse() for mat3 (not available in Skia ES2)
    if "inverse" in used:
        head.append("float3x3 _nova_inverse_mat3(float3x3 m) {"
                    "    float a = m[0][0], b = m[0][1], c = m[0][2],"
                    "          d = m[1][0], e = m[1][1], f = m[1][2],"
                    "          g = m[2][0], h = m[2][1], i = m[2][2];"
                    "    float det = a*(e*i - f*h) - b*(d*i - f*g) + c*(d*h - e*g);"
                    "    det = 1.0 / det;"
                    "    return float3x3("
                    "        (e*i - f*h)*det, (c*h - b*i)*det, (b*f - c*e)*det,"
                    "        (f*g - d*i)*det, (a*i - c*g)*det, (c*d - a*f)*det,"
                    "        (d*h - e*g)*det, (b*g - a*h)*det, (a*e - b*d)*det"
                    "    );"
                    "}")
    # Nova-specific: isinf/isnan replacements
    if "isinf" in used or "_nova_isinf" in used:
        head.append("bool _nova_isinf(float x) { return isinf(x); }")
    if "isnan" in used or "_nova_isnan" in used:
        head.append("bool _nova_isnan(float x) { return isnan(x); }")
    # Nova-specific: textureSize replacement (returns screen size)
    # Nova uses textureSize(int texUnit, int level) -> returns ivec2
    if "textureSize" in used or "_nova_textureSize" in used:
        head.append("ivec2 _nova_textureSize(int texUnit, int level) { return ivec2(size); }")
        head.append("ivec2 _nova_textureSize(int texUnit) { return ivec2(size); }")
    # Nova-specific: texelFetch replacement (Nova: texelFetch(int texUnit, ivec2 P, int lod))
    if "texelFetch" in used or "_nova_texelFetch" in used:
        head.append("float4 _nova_texelFetch(int texUnit, ivec2 uv, int level) { return float4(image.eval(visible.xy + clamp(float2(uv), float2(0.5), size - 0.5))); }")
        head.append("float4 _nova_texelFetch(int texUnit, ivec2 uv) { return float4(image.eval(visible.xy + clamp(float2(uv), float2(0.5), size - 0.5))); }")
    # Nova-specific: uintBitsToFloat replacement
    if "uintBitsToFloat" in used or "_nova_uintBitsToFloat" in used:
        head.append("float _nova_uintBitsToFloat(int x) { return intBitsToFloat(x); }")
    # Nova-specific: floatBitsToUint replacement
    if "floatBitsToUint" in used or "_nova_floatBitsToUint" in used:
        head.append("int _nova_floatBitsToUint(float x) { return floatBitsToInt(x); }")
    # Nova-specific: intBitsToFloat replacement (may be available in Skia ES2)
    if "intBitsToFloat" in used or "_nova_intBitsToFloat" in used:
        head.append("float _nova_intBitsToFloat(int x) { return intBitsToFloat(x); }")
    # Nova-specific: floatBitsToInt replacement (may be available in Skia ES2)
    if "floatBitsToInt" in used or "_nova_floatBitsToInt" in used:
        head.append("int _nova_floatBitsToInt(float x) { return floatBitsToInt(x); }")
    # Nova-specific: clamp replacements for int/ivec types (not supported in Skia ES2)
    if "clamp" in used:
        head.append("int _nova_clamp_int(int x, int min, int max) { return int(clamp(float(x), float(min), float(max))); }")
        head.append("ivec2 _nova_clamp_ivec2(ivec2 x, ivec2 min, ivec2 max) { return ivec2(clamp(float(x.x), float(min.x), float(max.x)), clamp(float(x.y), float(min.y), float(max.y))); }")
        head.append("ivec3 _nova_clamp_ivec3(ivec3 x, ivec3 min, ivec3 max) { return ivec3(clamp(float(x.x), float(min.x), float(max.x)), clamp(float(x.y), float(min.y), float(max.y)), clamp(float(x.z), float(min.z), float(max.z))); }")
        head.append("ivec4 _nova_clamp_ivec4(ivec4 x, ivec4 min, ivec4 max) { return ivec4(clamp(float(x.x), float(min.x), float(max.x)), clamp(float(x.y), float(min.y), float(max.y)), clamp(float(x.z), float(min.z), float(max.z)), clamp(float(x.w), float(min.w), float(max.w))); }")
    # Nova-specific: acPontoNoBuffer - identity function for point parameters (normalized coordinates)
    if "acPontoNoBuffer" in used or "_nova_acPontoNoBuffer" in used:
        head.append("float2 _nova_acPontoNoBuffer(float2 p) { return p; }")
    # Nova-specific: min/max with int support (Skia ES2 doesn't have int overloads)
    # Float overloads first since most calls use floats
    if "min" in used or "_nova_min" in used:
        head.append("float _nova_min(float a, float b) { return a < b ? a : b; }")
        head.append("int _nova_min(int a, int b) { return a < b ? a : b; }")
        head.append("float2 _nova_min(float2 a, float2 b) { return min(a, b); }")
        head.append("float3 _nova_min(float3 a, float3 b) { return min(a, b); }")
        head.append("float4 _nova_min(float4 a, float4 b) { return min(a, b); }")
    if "max" in used or "_nova_max" in used:
        head.append("float _nova_max(float a, float b) { return a > b ? a : b; }")
        head.append("int _nova_max(int a, int b) { return a > b ? a : b; }")
        head.append("float2 _nova_max(float2 a, float2 b) { return max(a, b); }")
        head.append("float3 _nova_max(float3 a, float3 b) { return max(a, b); }")
        head.append("float4 _nova_max(float4 a, float4 b) { return max(a, b); }")
    # Helper functions for mod289 / permute overloads if used
    if "mod289" in used:
        head.append("float3 mod289(float3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }")
        head.append("float2 mod289(float2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }")
        head.append("float4 mod289(float4 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }")
    if "permute" in used:
        head.append("float3 permute(float3 x) { return mod289(((x*34.0)+1.0)*x); }")
        head.append("float4 permute(float4 x) { return mod289(((x*34.0)+1.0)*x); }")
    # Nova-specific: unpackHalf2x16 / packHalf2x16 - GLSL half-precision packing
    # Skia ES2 doesn't have intBitsToFloat/floatBitsToInt, so we approximate with identity
    # (the precision reduction is a visual approximation anyway)
    if "unpackHalf2x16" in used or "_nova_unpackHalf2x16" in used:
        head.append("float2 _nova_unpackHalf2x16(int v) { return float2(float(v & 0xFFFF) / 65535.0, float((v >> 16) & 0xFFFF) / 65535.0); }")
    if "packHalf2x16" in used or "_nova_packHalf2x16" in used:
        head.append("int _nova_packHalf2x16(float2 v) { return int(clamp(v.x, 0.0, 1.0) * 65535.0) | (int(clamp(v.y, 0.0, 1.0) * 65535.0) << 16); }")
    body = fix_for_headers(format_tokens(toks))
    # Fix float/vector division: promote float literals to vectors when divided by known vector vars
    body = fix_float_vector_division(body)
    # Extract global mutable variable declarations and move them to main()
    body, global_vars = extract_global_vars(body)
    # Combine with extra global vars from uniforms list
    global_vars = extra_global_vars + global_vars
    # Update function signatures for functions that use global vars
    if global_vars:
        body = update_function_signatures(body, global_vars)
    # Replace clamp() calls with type-specific versions for int/ivec
    if "clamp" in used:
        body = replace_clamp_calls(body)
    # Replace % operator with _nova_mod_int function calls (Skia ES2 doesn't support % for integers)
    if "%" in body:
        body = replace_mod_operator(body)
        # Add helper function to head
        head.append("int _nova_mod_int(int a, int b) { return int(mod(float(a), float(b))); }")
    
    main = ["half4 main(float2 coord) {",
            "    float2 _ac_p = coord - visible.xy;",
            "    float2 acScreenSize = size;"]
    if "acScreenNorm" in used:
        main.append("    float2 acScreenNorm = _ac_norm(_ac_p);")
    if "acPreviewSize" in used:
        main.append("    float2 acPreviewSize = size;")
    if "_ac_fc" in used:
        main.append("    float4 _ac_fc = float4(_ac_p.x, %s, 0.5, 1.0);" % ("size.y - _ac_p.y" if y_up else "_ac_p.y"))
    if "acTime" in used:
        main.append("    float acTime = time;")
    # Nova-specific uniforms
    if "acTamanhoDaTela" in used:
        main.append("    float2 acTamanhoDaTela = size;")
    if "acTamanhoDaCamada" in used:
        main.append("    float2 acTamanhoDaCamada = max(layer, float2(1e-6));")
    if "acCamadaParaTela" in used:
        main.append("    float3x3 acCamadaParaTela = fromLayer;")
    if "acParaTela" in used:
        main.append("    float3x3 acParaTela = fromLayer;")
    if needs_layer:
        main += ["    float3 _ac_c = fromLayer * float3(layer * 0.5, 1.0);",
                 "    float2 _ac_scale = float2(length(fromLayer[0].xy), length(fromLayer[1].xy));",
                 "    float2 acLayerSize = layer * _ac_scale;"]
        if used & {"acLayerCenter", "acLayerCenterNorm", "acLayerPivot"}:
            main.append("    float2 acLayerCenter = _ac_c.xy / _ac_c.z - visible.xy;")
            main.append("    float2 acLayerPivot = acLayerCenter;")
            main.append("    float2 acLayerCenterNorm = _ac_norm(acLayerCenter);")
        if "acLayerNorm" in used:
            main += ["    float3 _ac_w = toLayer * float3(coord, 1.0);",
                     "    float2 acLayerNorm = (_ac_w.xy / _ac_w.z) / max(layer, float2(1.0));"]
            if y_up:
                main.append("    acLayerNorm.y = 1.0 - acLayerNorm.y;")
        if "acLayerToScreen" in used:
            main += ["    float2 _ac_o = _ac_layerToNorm(float2(0.0));",
                     "    float2 _ac_ex = _ac_layerToNorm(float2(1.0, 0.0)) - _ac_o;",
                     "    float2 _ac_ey = _ac_layerToNorm(float2(0.0, 1.0)) - _ac_o;",
                     "    float4x4 acLayerToScreen = float4x4(_ac_ex.x, _ac_ey.x, 0.0, _ac_o.x, _ac_ex.y, _ac_ey.y, 0.0, _ac_o.y, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0);"]
            head.append("float2 _ac_layerToNorm(float2 uv) { float3 a = fromLayer * float3(float2(uv.x, %suv.y) * layer, 1.0); return _ac_norm(a.xy / a.z - visible.xy); }" % fy)
    
    # Collect AUTO variable names that are used in shader body and need to be passed to _ac_main
    auto_var_names = []
    # Standard AUTO variables
    if "acScreenSize" in used: auto_var_names.append(("float2", "acScreenSize"))
    if "acScreenNorm" in used: auto_var_names.append(("float2", "acScreenNorm"))
    if "acPreviewSize" in used: auto_var_names.append(("float2", "acPreviewSize"))
    if "_ac_fc" in used: auto_var_names.append(("float4", "_ac_fc"))
    if "acTime" in used: auto_var_names.append(("float", "acTime"))
    # Nova-specific AUTO variables
    if "acTamanhoDaTela" in used: auto_var_names.append(("float2", "acTamanhoDaTela"))
    if "acTamanhoDaCamada" in used: auto_var_names.append(("float2", "acTamanhoDaCamada"))
    if "acCamadaParaTela" in used: auto_var_names.append(("float3x3", "acCamadaParaTela"))
    if "acParaTela" in used: auto_var_names.append(("float3x3", "acParaTela"))
    # Layer-related AUTO variables
    if needs_layer:
        auto_var_names.append(("float2", "acLayerSize"))
        if used & {"acLayerCenter", "acLayerCenterNorm", "acLayerPivot"}:
            auto_var_names.append(("float2", "acLayerCenter"))
            auto_var_names.append(("float2", "acLayerPivot"))
            auto_var_names.append(("float2", "acLayerCenterNorm"))
        if "acLayerNorm" in used:
            auto_var_names.append(("float2", "acLayerNorm"))
        if "acLayerToScreen" in used:
            auto_var_names.append(("float4x4", "acLayerToScreen"))
    
    # Add global variable declarations to main() BEFORE setup code (setup may reference them)
    for var_type, var_name, initializer in global_vars:
        if initializer:
            main.append(f"    {var_type} {var_name} = {initializer};")
        else:
            main.append(f"    {var_type} {var_name} = {var_type}(0);")
    main += ["    " + s for s in setup]
    # Update _ac_main signature to match call (AUTO vars + global vars)
    all_ac_main_vars = auto_var_names + global_vars
    if all_ac_main_vars:
        body = update_ac_main_signature(body, all_ac_main_vars)
    # Prepare _ac_main call with AUTO vars + global vars as arguments
    all_var_names = [name for _, name in auto_var_names] + [name for _, name, _ in global_vars]
    if all_var_names:
        main.append(f"    _ac_main({', '.join(all_var_names)});")
    else:
        main.append("    _ac_main();")
    main += ["    return half4(clamp(_ac_out, 0.0, 1.0));",
             "}"]
    # Do not add AUTO declarations to head - they are now local in main()
    return "\n".join(head) + "\n" + body.strip() + "\n" + "\n".join(main) + "\n"


def make_id(name, taken):
    base = re.sub(r"^\[x\]\s*", "", name.lower())
    base = re.sub(r"[^a-z0-9]+", "-", base).strip("-")[:40].strip("-") or "effect"
    key, n = base, 2
    while key in taken:
        suffix = f"-{n}"
        key = base[:40 - len(suffix)].strip("-") + suffix
        n += 1
    taken.add(key)
    return key


def decode_id(raw):
    if raw and re.fullmatch(r"(?:[0-9a-fA-F]{2})+", raw) and len(raw) >= 8:
        try:
            return bytes.fromhex(raw).decode("utf-8")
        except ValueError:
            return raw
    return raw


def category_of(root, real_id, name):
    raw = (root.get("category") or "").strip().lower()
    if raw in CATEGORIES:
        return raw
    if raw in CATEGORY_MAP:
        return CATEGORY_MAP[raw]
    tags = [t.strip().lower() for t in (root.get("tags") or "").split(",")]
    words = tags + re.findall(r"[a-z0-9]+", (name + " " + real_id).lower())
    for word, cat in TAG_CATEGORIES:
        if word in words:
            return cat
    return "other"


def pick_change(params):
    skip = ("alpha", "opacity", "position", "offset", "mix", "blend")
    floats = [p for p in params if p["type"] in ("float", "angle") and "min" in p]
    ordered = [p for p in floats if not any(s in p["id"].lower() for s in skip)] + floats
    for p in ordered:
        d, lo, hi = p["default"], p["min"], p["max"]
        if p["type"] == "angle" and hi - lo > 360:
            return p["id"], str(clean(d + 45))
        if hi > d:
            return p["id"], str(clean(d + (hi - d) * 0.5 if hi - d < 1e5 else d * 2 + 1))
        if d > lo:
            return p["id"], str(clean(d - (d - lo) * 0.5))
    for p in params:
        if p["type"] == "choice" and len(p["options"]) > 1:
            return p["id"], str((p["default"] + 1) % len(p["options"]))
        if p["type"] == "switch":
            return p["id"], str(not p["default"]).lower()
    for p in params:
        if p["type"] == "color":
            return p["id"], "#ff20e0a0"
    return None, None


def convert_file(path, taken, patches=()):
    root = ET.fromstring(path.read_bytes())
    if root.tag != "effect":
        raise Unsupported("not an effect file")
    real_id = decode_id(root.get("id") or path.stem)
    strings = {}
    for loc in root.iter("locale"):
        if loc.get("lang") in ("en", None):
            for s in loc.iter("string"):
                strings.setdefault(s.get("name"), (s.text or "").strip())
    name = text_of(root.get("name"), strings, NAME_FIXES, fallback="") or readable(real_id.split(".")[-1])
    desc = text_of(root.get("desc"), strings, DESC_FIXES, fallback="")
    info = {"file": path.name, "source_id": real_id, "name": name, "thumb": root.get("thumb")}
    if real_id in EXCLUDED or (root.get("id") in EXCLUDED):
        info["status"] = "excluded"
        info["reason"] = "Alight Motion built-in effect"
        return info, None, None
    problems = scope_problems(root)
    info["category"] = category_of(root, real_id, name)
    if problems:
        info["status"] = "out of scope"
        info["reason"] = "; ".join(problems)
        return info, None, None
    try:
        params, uniforms, repl, textures, setup = convert_params(root, strings)
        shaders = [s for s in root.iter("shader") if s.get("type") != "vertex"]
        if not shaders:
            raise Unsupported("no fragment shader")
        # Skip vertex shaders (detected by presence of gl_Position)
        # Note: ElementTree Elements are falsy if they have no children, so use explicit checks
        shader = None
        for s in shaders:
            if s.text is not None and "gl_Position" not in s.text:
                shader = s
                break
        if shader is None:
            raise Unsupported("only vertex shader found")
        bounds = {p["id"]: p["max"] for p in params if "max" in p and p["type"] in ("float", "angle")}
        for raw, new in repl.items():
            if len(new) == 1 and new[0] in bounds:
                bounds[raw] = bounds[new[0]]
        source = shader.text or ""
        for before, after in patches:
            if before not in source:
                raise Unsupported(f"source patch does not apply: {before[:40]!r}")
            source = source.replace(before, after)
        toks, reads, loops = translate(source, repl, textures, setup, bounds)
        sksl = build_sksl(toks, uniforms, setup, reads, y_up=not real_id.startswith("com.alightcreative.effects.extra"))
    except Unsupported as e:
        info["status"] = "dropped"
        info["reason"] = f"cannot convert: {e}"
        return info, None, None
    if len(sksl.encode()) > 64 * 1024:
        info["status"] = "dropped"
        info["reason"] = "shader is larger than 64 KB"
        return info, None, None
    key = make_id(name, taken)
    info["key"] = key
    info["status"] = "converted"
    info["reads"] = reads
    effect = {"id": key, "name": name[:80], "description": desc, "category": info["category"], "author": AUTHOR,
              "licence": LICENCE, "version": 1, "params": params, "sksl": sksl}
    change, value = pick_change(params)
    meta = {}
    if change:
        meta["change"], meta["changeValue"] = change, value
    if not reads:
        meta["generator"] = True
    return info, effect, meta


def main():
    ap = argparse.ArgumentParser(description='Converts Alight-Motion-format effect XML files (GLSL fragment shaders) into AbsentMotion added-effect JSON files (SkSL). Only single fragment shaders that read the layer picture are converted; files that need passes, iterations, scripts, vertex shaders or extra textures are listed as out of scope. Output is deterministic.')
    ap.add_argument("source", type=Path, help="folder of Alight effect .xml files")
    ap.add_argument("out", type=Path, help="folder for <key>.json, meta.json and convert.json")
    ap.add_argument("--overrides", type=Path, help="JSON with per-file fixes: {file: {patch: [[before, after], ...], meta: {...}, drop: reason}}")
    opts = ap.parse_args()
    overrides = json.loads(opts.overrides.read_text()) if opts.overrides else {}
    opts.out.mkdir(parents=True, exist_ok=True)
    for old in opts.out.glob("*.json"):
        old.unlink()
    taken, rows, metas = set(), [], {}
    for path in sorted(opts.source.glob("*.xml")):
        try:
            info, effect, meta = convert_file(path, taken, overrides.get(path.name, {}).get("patch", []))
        except ET.ParseError as e:
            info, effect, meta = {"file": path.name, "status": "dropped", "reason": f"XML error: {e}"}, None, None
        o = overrides.get(path.name, {})
        if effect and o.get("drop"):
            info["status"], info["reason"] = "dropped", o["drop"]
            effect = None
        if effect:
            meta.update(o.get("meta", {}))
            (opts.out / f"{effect['id']}.json").write_text(json.dumps(effect, indent=1, ensure_ascii=False) + "\n")
            metas[effect["id"]] = meta
        rows.append(info)
    (opts.out / "meta.json").write_text(json.dumps(metas, indent=1, sort_keys=True) + "\n")
    (opts.out.parent / "convert.json").write_text(json.dumps(rows, indent=1, ensure_ascii=False) + "\n")
    counts = {}
    for r in rows:
        counts[r["status"]] = counts.get(r["status"], 0) + 1
    print(counts)
    for r in rows:
        if r["status"] == "dropped":
            print(f"  {r['file']}: {r['reason']}")


if __name__ == "__main__":
    sys.exit(main())
