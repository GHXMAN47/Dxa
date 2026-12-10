#!/usr/bin/env python3
import json
import re
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / "shared/assets/effects"
SKIP = {"index.json", "releases.json", "foreign.json"}
CATEGORIES = {
    "color", "blur", "distort", "stylize", "keying", "procedural", "repeat",
    "3d", "text", "mbl", "time", "transform", "drawing", "opacity",
    "transition", "capcut", "generate", "glow", "glitch", "noise",
    "key", "other", "expression", "control",
}
KINDS = {"float", "angle", "point", "color", "switch", "choice", "text"}
UNIFORM = re.compile(r"^\s*(?:layout\([^)]*\)\s*)?uniform\s+(\w+)\s+(\w+)\s*;", re.M)
UNIFORM_TYPES = {"float": {"float"}, "angle": {"float"}, "choice": {"float"}, "switch": {"float"}, "point": {"float2"}, "color": {"half4"}, "text": set()}
RESERVED = {"image", "size", "res", "time", "screen", "layer", "fromLayer", "toLayer", "duration", "cycles", "orient", "paletteSize", "paletteSpread", "swatches",
            "beat", "beatTime", "beatIndex", "glyphCount", "glyphColumns", "glyphCell", "visible", "pixel", "sourceInset"}

# --- Strict Skia ES2 static validator ---
_SKSL_TOKEN_RE = re.compile(
    r"//[^\n]*|/\*[\s\S]*?\*/"
    r"|(?P<PREPROC>\#[^\n]*)"
    r"|(?P<NUMBER>(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?[fFuU]?)"
    r"|(?P<IDENT>[A-Za-z_][A-Za-z0-9_]*)"
    r"|(?P<OP><<=|>>=|&&|\|\||\^\^|<=|>=|==|!=|\+\+|--|<<|>>|[+\-*/%&|^~!<>?=:])"
    r"|(?P<PUNCT>[(){}\[\],.;])"
)

_ES2_RESERVED_WORDS = {
    "sample", "input", "output", "filter", "texture", "fixed", "precision",
    "lowp", "mediump", "highp", "flat", "smooth", "noperspective",
    "while", "do", "switch", "case", "default", "goto", "asm", "class",
    "union", "enum", "typedef", "template", "this", "packed", "inline",
    "noinline", "volatile", "public", "static", "extern", "external",
    "interface", "long", "short", "double", "unsigned", "superp", "sizeof",
    "cast", "namespace", "using", "uint", "uvec2", "uvec3", "uvec4",
    "floatBitsToUint", "uintBitsToFloat", "intBitsToFloat", "floatBitsToInt",
    "trunc", "roundEven", "determinant", "inverse",
}

_SKSL_TYPES = {
    "void", "bool", "int", "float", "half",
    "vec2", "vec3", "vec4", "float2", "float3", "float4", "half2", "half3", "half4",
    "ivec2", "ivec3", "ivec4", "int2", "int3", "int4",
    "bvec2", "bvec3", "bvec4", "bool2", "bool3", "bool4",
    "mat2", "mat3", "mat4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4",
    "shader", "colorFilter", "blender",
}

_INT_TYPES = {"int", "int2", "int3", "int4", "ivec2", "ivec3", "ivec4"}
_FLOAT_SCALAR_TYPES = {"float", "half"}
_FLOAT_VEC_TYPES = {"float2", "float3", "float4", "vec2", "vec3", "vec4", "half2", "half3", "half4"}
_FLOAT_TYPES = _FLOAT_SCALAR_TYPES | _FLOAT_VEC_TYPES

_ES2_FLOAT_ONLY_BUILTINS = {
    "abs", "sign", "floor", "ceil", "fract", "mod",
    "pow", "sqrt", "inversesqrt", "sin", "cos", "tan", "asin", "acos", "atan",
    "exp", "log", "exp2", "log2", "radians", "degrees",
    "length", "distance", "dot", "normalize", "cross", "reflect", "refract", "faceforward",
    "mix", "step", "smoothstep",
}

_ES2_MINMAX_BUILTINS = {"min", "max", "clamp"}

_FLOAT_VEC_MAT_CTORS = {
    "vec2", "vec3", "vec4", "float2", "float3", "float4", "half2", "half3", "half4",
    "mat2", "mat3", "mat4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4",
}

_CHECKED_UNIFORM_BUILTINS = {"orig", "below", "res", "time"}

_SKSL_BUILTIN_RETURNS = {
    **{fn: "float" for fn in _ES2_FLOAT_ONLY_BUILTINS},
    **{fn: "float" for fn in _ES2_MINMAX_BUILTINS},
    "unpremul": "half4",
    "premul": "half4",
    "saturate": "float",
    "any": "bool",
    "all": "bool",
    "lessThan": "bool2",
    "lessThanEqual": "bool2",
    "greaterThan": "bool2",
    "greaterThanEqual": "bool2",
    "equal": "bool2",
    "notEqual": "bool2",
}


def _tokenize_sksl(code: str):
    toks = []
    for m in _SKSL_TOKEN_RE.finditer(code):
        g = m.lastgroup
        if g is not None:
            toks.append((g, m.group()))
    return toks


def _param_type_from_arg(a):
    toks_a = [t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const"))]
    if len(toks_a) >= 2 and toks_a[0][1] in _SKSL_TYPES:
        return toks_a[0][1]
    return None


def _split_paren_args(toks, lparen_idx):
    args = []
    cur = []
    depth = 1
    i = lparen_idx + 1
    while i < len(toks) and depth > 0:
        tk, tv = toks[i]
        if tv == "(":
            depth += 1
            cur.append((tk, tv))
        elif tv == ")":
            depth -= 1
            if depth > 0:
                cur.append((tk, tv))
            else:
                if cur or args:
                    args.append(cur)
                return args, i
        elif tv == "," and depth == 1:
            args.append(cur)
            cur = []
        else:
            cur.append((tk, tv))
        i += 1
    return None


def _base_scalar(t: str | None) -> str | None:
    if t is None:
        return None
    if t in _INT_TYPES:
        return "int"
    if t in _FLOAT_TYPES:
        return "float"
    if t in ("bool", "bool2", "bool3", "bool4", "bvec2", "bvec3", "bvec4"):
        return "bool"
    return t


def _vec_dim(t: str | None) -> int:
    if not t:
        return 1
    if t[-1] in "234" and not t.startswith("float2x"):
        return int(t[-1])
    return 1


_ACTIVE_OVERLOADS = {}


def _infer_expr_type(expr, env, funcs, func_overloads=None):
    if func_overloads is None:
        func_overloads = _ACTIVE_OVERLOADS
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
    # Strip outer parens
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
            return _infer_expr_type(expr[1:-1], env, funcs)
    # Unary
    if expr[0][0] == "OP" and expr[0][1] in ("-", "+", "!", "~"):
        sub = _infer_expr_type(expr[1:], env, funcs)
        return "bool" if expr[0][1] == "!" else sub
    # Call
    if len(expr) >= 3 and expr[0][0] == "IDENT" and expr[1][1] == "(":
        parsed = _split_paren_args(expr, 1)
        if parsed and parsed[1] == len(expr) - 1:
            fn = expr[0][1]
            if fn in _SKSL_TYPES:
                return fn
            # Polymorphic functions: return type matches argument type(s)
            if fn in ("min", "max", "clamp", "mod289", "permute", "mod", "abs", "sign", "floor", "ceil", "fract"):
                args, _ = parsed
                if args:
                    a0 = _infer_expr_type(args[0], env, funcs, func_overloads)
                    if a0 is not None:
                        return a0
            elif fn == "step":
                args, _ = parsed
                if len(args) >= 2:
                    a1 = _infer_expr_type(args[1], env, funcs, func_overloads)
                    if a1 is not None:
                        return a1
            elif fn == "mix":
                args, _ = parsed
                if args:
                    a0 = _infer_expr_type(args[0], env, funcs, func_overloads)
                    if a0 is not None:
                        return a0
            elif fn == "smoothstep":
                args, _ = parsed
                if len(args) >= 3:
                    a2 = _infer_expr_type(args[2], env, funcs, func_overloads)
                    if a2 is not None:
                        return a2
            elif fn in ("lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual", "equal", "notEqual"):
                args, _ = parsed
                if args:
                    a0 = _infer_expr_type(args[0], env, funcs, func_overloads)
                    if a0 is not None:
                        # Return bvecN matching the argument vector dimension
                        base = _base_scalar(a0)
                        dim = _vec_dim(a0)
                        if base == "float" and dim >= 2:
                            return f"bvec{dim}"
                        if base == "bool" and dim >= 2:
                            return f"bvec{dim}"
                        if base == "int" and dim >= 2:
                            return f"ivec{dim}"
            if fn in ("_nova_trunc", "_nova_round", "_nova_roundEven", "_nova_tanh") or fn in _SKSL_BUILTIN_RETURNS:
                args, _ = parsed
                if args:
                    a0 = _infer_expr_type(args[0], env, funcs, func_overloads)
                    if a0 is not None and fn not in ("dot", "length", "distance", "any", "all"):
                        return a0
                return _SKSL_BUILTIN_RETURNS.get(fn, "float")
            if func_overloads and len(func_overloads.get(fn, [])) > 1:
                args, _ = parsed
                arg_types = [_infer_expr_type(a, env, funcs, func_overloads) for a in args]
                for rtype_o, ptypes_o in func_overloads[fn]:
                    if len(ptypes_o) == len(arg_types) and all(at is None or at == pt for at, pt in zip(arg_types, ptypes_o)):
                        return rtype_o
                return None
            if fn in funcs:
                return funcs[fn]
    # Swizzle / field access at top level
    # Only match if the '.' is not preceded by a binary operator at depth 0
    # (which would mean the swizzle binds to the right operand, not the whole expr)
    if len(expr) >= 3 and expr[-2] == ("PUNCT", ".") and expr[-1][0] == "IDENT":
        swiz = expr[-1][1]
        if all(ch in "xyzwrgba" for ch in swiz):
            # Check if there's a binary operator at depth 0 before the '.'
            # If so, the swizzle is on a subexpression, not the whole expression
            dot_idx = len(expr) - 2
            d = 0
            has_binop_before = False
            for k in range(dot_idx):
                tk, tv = expr[k]
                if tv in ("(", "["):
                    d += 1
                elif tv in (")", "]"):
                    d -= 1
                elif d == 0 and tk == "OP" and tv in ("+", "-", "*", "/", "%", "==", "!=", "<", "<=", ">", ">=", "&&", "||"):
                    has_binop_before = True
                    break
            if not has_binop_before:
                base_expr = expr[:-2]
                # Strip outer parentheses from base
                while len(base_expr) >= 2 and base_expr[0] == ("PUNCT", "(") and base_expr[-1] == ("PUNCT", ")"):
                    d = 0
                    matched = True
                    for k, (tk, tv) in enumerate(base_expr):
                        if tv == "(":
                            d += 1
                        elif tv == ")":
                            d -= 1
                            if d == 0 and k != len(base_expr) - 1:
                                matched = False
                                break
                    if matched:
                        base_expr = base_expr[1:-1]
                    else:
                        break
                # Infer base type (works for simple and complex bases)
                base = _infer_expr_type(base_expr, env, funcs)
                if base is not None and base not in ("shader", "colorFilter", "blender"):
                    # Check swizzle validity
                    dim = _vec_dim(base)
                    if dim == 1 and any(ch in "yzwgba" for ch in swiz):
                        pass
                    elif dim == 2 and any(ch in "zwba" for ch in swiz):
                        pass
                    elif dim == 3 and any(ch in "wa" for ch in swiz):
                        pass
                    else:
                        bs = _base_scalar(base)
                        if bs in ("float", "int", "bool"):
                            if len(swiz) == 1:
                                return bs
                            if 2 <= len(swiz) <= 4:
                                return f"{bs}{len(swiz)}"
    # shader.eval(...)
    if len(expr) >= 5 and expr[0][0] == "IDENT" and expr[1] == ("PUNCT", ".") and expr[2] == ("IDENT", "eval") and expr[3] == ("PUNCT", "("):
        parsed = _split_paren_args(expr, 3)
        if parsed and parsed[1] == len(expr) - 1:
            return "half4"
    # Ternary ? : at depth 0
    d = 0
    q_idx = -1
    c_idx = -1
    t_depth = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["):
            d += 1
        elif tv in (")", "]"):
            d -= 1
        elif d == 0 and tk == "OP":
            if tv == "?":
                if t_depth == 0:
                    q_idx = k
                t_depth += 1
            elif tv == ":":
                t_depth -= 1
                if t_depth == 0 and q_idx >= 0:
                    c_idx = k
                    break
    if q_idx > 0 and c_idx > q_idx:
        tt = _infer_expr_type(expr[q_idx + 1 : c_idx], env, funcs)
        ft = _infer_expr_type(expr[c_idx + 1 :], env, funcs)
        return tt or ft

    # Binary op at depth 0
    best_idx = -1
    best_prec = 99
    prec_map = {
        "||": 2, "&&": 3,
        "==": 4, "!=": 4, "<": 5, "<=": 5, ">": 5, ">=": 5,
        "+": 6, "-": 6, "*": 7, "/": 7, "%": 7,
    }
    d = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["):
            d += 1
        elif tv in (")", "]"):
            d -= 1
        elif d == 0 and tk == "OP" and tv in prec_map:
            if k == 0 and tv in ("+", "-"):
                continue
            p = prec_map[tv]
            if p <= best_prec:
                best_prec = p
                best_idx = k
    if best_idx > 0:
        op = expr[best_idx][1]
        if op in ("==", "!=", "<", "<=", ">", ">=", "&&", "||"):
            return "bool"
        lt = _infer_expr_type(expr[:best_idx], env, funcs)
        rt = _infer_expr_type(expr[best_idx + 1:], env, funcs)
        if lt == rt:
            return lt
        if lt and rt:
            # vector * scalar -> vector
            if _base_scalar(lt) == _base_scalar(rt):
                return lt if _vec_dim(lt) >= _vec_dim(rt) else rt
        return lt or rt
    return None


def _check_expr_es2(expr, env, funcs, label, here):
    """Check binary ops and ternary expressions for implicit int <-> float mismatches."""
    if not expr or len(expr) < 3:
        return
    # Split on depth-0 binary ops and ternary ? :
    d = 0
    q_idx = -1
    c_idx = -1
    td = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["):
            d += 1
        elif tv in (")", "]"):
            d -= 1
        elif d == 0 and tk == "OP":
            if tv == "?":
                if td == 0:
                    q_idx = k
                td += 1
            elif tv == ":":
                td -= 1
                if td == 0 and q_idx >= 0:
                    c_idx = k
                    break
    if q_idx > 0 and c_idx > q_idx:
        cond_expr = expr[:q_idx]
        t_expr = expr[q_idx + 1 : c_idx]
        f_expr = expr[c_idx + 1 :]
        ct = _infer_expr_type(cond_expr, env, funcs)
        if ct in _FLOAT_SCALAR_TYPES or ct in _INT_TYPES:
            here(f"{label}: ternary condition has type {ct!r}, expected 'bool'")
        tt = _base_scalar(_infer_expr_type(t_expr, env, funcs))
        ft = _base_scalar(_infer_expr_type(f_expr, env, funcs))
        if {tt, ft} == {"int", "float"}:
            here(f"{label}: ternary operator mixes int and float")
        _check_expr_es2(cond_expr, env, funcs, label, here)
        _check_expr_es2(t_expr, env, funcs, label, here)
        _check_expr_es2(f_expr, env, funcs, label, here)
        return

    prec_map = {
        "||": 2, "&&": 3,
        "==": 4, "!=": 4, "<": 5, "<=": 5, ">": 5, ">=": 5,
        "+": 6, "-": 6, "*": 7, "/": 7, "%": 7,
    }
    best_idx = -1
    best_prec = 99
    d = 0
    for k, (tk, tv) in enumerate(expr):
        if tv in ("(", "["):
            d += 1
        elif tv in (")", "]"):
            d -= 1
        elif d == 0 and tk == "OP" and tv in prec_map:
            if k == 0 and tv in ("+", "-"):
                continue
            if prec_map[tv] <= best_prec:
                best_prec = prec_map[tv]
                best_idx = k
    if best_idx > 0:
        op = expr[best_idx][1]
        lexpr = expr[:best_idx]
        rexpr = expr[best_idx + 1 :]
        if op == "%":
            here(f"{label}: operator '%' is not allowed in Skia ES2")
        if op in ("+", "-", "*", "/", "==", "!=", "<", "<=", ">", ">="):
            lt_full = _infer_expr_type(lexpr, env, funcs)
            rt_full = _infer_expr_type(rexpr, env, funcs)
            lt = _base_scalar(lt_full)
            rt = _base_scalar(rt_full)
            if {lt, rt} == {"int", "float"}:
                here(f"{label}: implicit int/float mismatch in `{op}` expression")
            elif op == "*" and lt_full in ("float3", "half3", "vec3", "float3x3", "mat3", "half3x3") and rt_full in ("float2", "half2", "vec2"):
                here(f"{label}: type mismatch '*' on {lt_full!r} and {rt_full!r}")
            elif op == "*" and rt_full in ("float3", "half3", "vec3", "float3x3", "mat3", "half3x3") and lt_full in ("float2", "half2", "vec2"):
                here(f"{label}: type mismatch '*' on {lt_full!r} and {rt_full!r}")
        elif op in ("&&", "||"):
            lt = _infer_expr_type(lexpr, env, funcs)
            rt = _infer_expr_type(rexpr, env, funcs)
            if lt in _FLOAT_SCALAR_TYPES or lt in _INT_TYPES:
                here(f"{label}: `{op}` operand has type {lt!r}, expected 'bool'")
            if rt in _FLOAT_SCALAR_TYPES or rt in _INT_TYPES:
                here(f"{label}: `{op}` operand has type {rt!r}, expected 'bool'")
        _check_expr_es2(lexpr, env, funcs, label, here)
        _check_expr_es2(rexpr, env, funcs, label, here)
    elif expr[0] == ("OP", "!") and len(expr) >= 2:
        st = _infer_expr_type(expr[1:], env, funcs)
        if st in _FLOAT_SCALAR_TYPES or st in _INT_TYPES:
            here(f"{label}: '!' cannot operate on {st!r}")
        _check_expr_es2(expr[1:], env, funcs, label, here)
    elif len(expr) >= 3 and expr[-2] == ("PUNCT", ".") and expr[-1][0] == "IDENT":
        swiz = expr[-1][1]
        if swiz and all(ch in "xyzwrgba" for ch in swiz):
            base = _infer_expr_type(expr[:-2], env, funcs)
            if base is not None and base not in ("shader", "colorFilter", "blender"):
                dim = _vec_dim(base)
                if dim == 1 and any(ch in "yzwgba" for ch in swiz):
                    here(f"{label}: invalid swizzle {swiz!r} on scalar {base!r}")
                elif dim == 2 and any(ch in "zwba" for ch in swiz):
                    here(f"{label}: invalid swizzle {swiz!r} on {base!r}")
                elif dim == 3 and any(ch in "wa" for ch in swiz):
                    here(f"{label}: invalid swizzle {swiz!r} on {base!r}")
        _check_expr_es2(expr[:-2], env, funcs, label, here)


def check_sksl_es2(shader: str, label: str, here):
    byte_len = len(shader.encode("utf-8"))
    if byte_len > 10240:
        here(f"{label}: shader size {byte_len}B exceeds 10KB limit (10240B)")

    toks = _tokenize_sksl(shader)
    if not toks:
        here(f"{label}: empty shader")
        return

    shader_bytes = len(shader.encode("utf-8"))
    if shader_bytes > 28672:
        here(f"{label}: shader size {shader_bytes} exceeds AM_EFFECT_GUARD 28672 byte limit")
    elif shader_bytes > 24576:
        here(f"{label}: shader size {shader_bytes} exceeds 24576 byte target", "warning")

    # 0. Mali loop_unroll safety: no nested loops (depth > 1), each loop <= 12 iters, total trips <= 16
    _brace_d = 0
    _loop_stack = []
    _reported_nested = False
    _ti = 0
    while _ti < len(toks):
        _tk, _tv = toks[_ti]
        if _tk == "IDENT" and _tv in ("for", "while") and _ti + 1 < len(toks) and toks[_ti + 1][1] == "(":
            _p = 1
            _tj = _ti + 2
            while _tj < len(toks) and _p > 0:
                if toks[_tj][1] == "(":
                    _p += 1
                elif toks[_tj][1] == ")":
                    _p -= 1
                _tj += 1
            if _tj < len(toks) and toks[_tj][1] == "{":
                _loop_stack.append(_brace_d)
                if len(_loop_stack) > 1 and not _reported_nested:
                    here(f"{label}: nested loop (depth > 1) risks Mali loop_unroll OOM")
                    _reported_nested = True
                _brace_d += 1
                _ti = _tj + 1
                continue
        if _tv == "{":
            _brace_d += 1
        elif _tv == "}":
            _brace_d -= 1
            if _loop_stack and _loop_stack[-1] == _brace_d:
                _loop_stack.pop()
        _ti += 1

    _total_trips = 0
    for _lm in re.finditer(r"\bfor\s*\(\s*int\s+(\w+)\s*=\s*(-?\d+)\s*;\s*\1\s*(<=|<)\s*(-?\d+)", shader):
        _lo, _op, _hi = int(_lm.group(2)), _lm.group(3), int(_lm.group(4))
        _iters = max(0, _hi - _lo + (1 if _op == "<=" else 0))
        if _iters > 16:
            here(f"{label}: loop exceeds 16 iterations ({_iters})")
        _total_trips += _iters
    if _total_trips > 16:
        here(f"{label}: total static loop trip count {_total_trips} exceeds 16")

    # 1. Preprocessor, reserved words & paren balance
    paren_bal = 0
    for i, (tk, tv) in enumerate(toks):
        if tv == "(":
            paren_bal += 1
        elif tv == ")":
            paren_bal -= 1
            if paren_bal < 0:
                here(f"{label}: unexpected ')' (unbalanced parentheses)")
                paren_bal = 0
        if tk == "PREPROC":
            here(f"{label}: preprocessor directive not allowed in SkSL ES2 ({tv[:24]})")
        elif tk == "IDENT" and tv in _ES2_RESERVED_WORDS:
            here(f"{label}: reserved SkSL ES2 keyword {tv!r}")
        elif tk == "IDENT" and tv in _SKSL_TYPES and i > 0 and toks[i - 1][0] == "IDENT" and toks[i - 1][1] in _SKSL_TYPES:
            here(f"{label}: reserved SkSL type {tv!r} used as identifier")
        elif tk == "NUMBER" and re.search(r"[eE]-(?:3[89]|[4-9]\d)", tv):
            here(f"{label}: subnormal float literal {tv!r} overflows Skia ES2")
    if paren_bal > 0:
        here(f"{label}: unclosed '(' ({paren_bal} remaining)")

    # 2. Top-level structure: uniforms, consts, mutable globals, const arrays, function decls
    uniforms = {}
    env = {}
    const_ints = set()
    funcs = {}  # name -> return type
    func_params = {}  # name -> list of param types
    func_overloads = {}  # name -> list of (rtype, [ptypes])
    func_out_params = {}  # name -> set of out/inout param indices
    global _ACTIVE_OVERLOADS
    _ACTIVE_OVERLOADS = func_overloads
    has_main = False
    builtin_fn_names = _ES2_FLOAT_ONLY_BUILTINS | _ES2_MINMAX_BUILTINS | {"unpremul", "premul", "saturate", "any", "all"}
    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        if tv == "{":
            # skip stray block
            d = 1
            i += 1
            while i < len(toks) and d > 0:
                if toks[i][1] == "{": d += 1
                elif toks[i][1] == "}": d -= 1
                i += 1
            continue
        if tk == "IDENT" and tv == "layout":
            semi = i + 1
            while semi < len(toks) and toks[semi][1] != ";":
                semi += 1
            for k in range(i, semi - 2):
                if toks[k][1] == "uniform" and k + 2 < semi:
                    utype, uname = toks[k + 1][1], toks[k + 2][1]
                    if uname in uniforms:
                        here(f"{label}: duplicate uniform {uname!r}")
                    if uname in builtin_fn_names:
                        here(f"{label}: uniform {uname!r} collides with built-in function")
                    uniforms[uname] = utype
                    env[uname] = utype
            i = semi + 1
            continue
        if tk == "IDENT" and tv == "uniform":
            semi = i + 1
            while semi < len(toks) and toks[semi][1] != ";":
                semi += 1
            if semi - i >= 3:
                utype, uname = toks[i + 1][1], toks[i + 2][1]
                if uname in uniforms:
                    here(f"{label}: duplicate uniform {uname!r}")
                if uname in builtin_fn_names:
                    here(f"{label}: uniform {uname!r} collides with built-in function")
                uniforms[uname] = utype
                env[uname] = utype
            i = semi + 1
            continue
        if tk == "IDENT" and tv == "const":
            semi = i + 1
            while semi < len(toks) and toks[semi][1] != ";":
                semi += 1
            if i + 3 < semi and toks[i + 3][1] == "[":
                here(f"{label}: const array {toks[i + 2][1]!r} is not supported in Skia ES2")
            if i + 2 < semi:
                ctype, cname = toks[i + 1][1], toks[i + 2][1]
                env[cname] = ctype
                if ctype == "int":
                    const_ints.add(cname)
            i = semi + 1
            continue
        if tk == "IDENT" and tv in _SKSL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT":
            rtype, fname = tv, toks[i + 1][1]
            if toks[i + 2][1] == "(":
                parsed = _split_paren_args(toks, i + 2)
                if not parsed:
                    here(f"{label}: malformed parameter list for {fname}")
                    break
                p_args, close_p = parsed
                ptypes = [pt for a in p_args if (pt := _param_type_from_arg(a)) is not None]
                out_idxs = {
                    idx for idx, a in enumerate(p_args)
                    if any(t == ("IDENT", "out") or t == ("IDENT", "inout") for t in a)
                }
                funcs[fname] = rtype
                func_params[fname] = ptypes
                func_overloads.setdefault(fname, []).append((rtype, ptypes))
                if out_idxs:
                    func_out_params[fname] = func_out_params.get(fname, set()) | out_idxs
                if fname in uniforms:
                    here(f"{label}: function {fname!r} collides with uniform")
                if fname == "main" and rtype == "half4":
                    has_main = True
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == ";":
                    i = close_p + 2
                    continue
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    # skip function body in top-level pass
                    d = 1
                    j = close_p + 2
                    while j < len(toks) and d > 0:
                        if toks[j][1] == "{": d += 1
                        elif toks[j][1] == "}": d -= 1
                        j += 1
                    i = j
                    continue
            else:
                semi = i + 1
                while semi < len(toks) and toks[semi][1] != ";":
                    semi += 1
                here(f"{label}: mutable global {rtype} {fname} is not supported in Skia ES2")
                i = semi + 1
                continue
        i += 1

    if not has_main:
        here(f"{label}: missing half4 main(float2 ...) entry point")
    if label == "sksl" and uniforms.get("image") != "shader":
        here(f"{label}: no 'uniform shader image'")
    if re.search(r"\b(?:int|float|half|bool|[a-z]+\d)\s*\[\s*\d+\s*\]\s*\(", shader):
        here(f"{label}: array constructor is not supported in Skia ES2")
    for idx_t in range(len(toks)):
        if toks[idx_t][1] == "return":
            if idx_t > 0 and toks[idx_t - 1][1] == "(":
                here(f"{label}: expected expression, but found 'return'")

    # 3. Walk function bodies with scoped symbol tables
    cur_env = dict(env)
    env_snapshots = []
    block_locals = [set()]
    block_for_vars = [set()]
    defined_so_far = set()
    current_ret_type = None
    current_func_name = None
    current_params = set()
    brace_depth = 0
    i = 0
    while i < len(toks):
        tk, tv = toks[i]
        # Track top-level function definitions for forward-declaration & return-type checking
        if brace_depth == 0 and tk == "IDENT" and tv in _SKSL_TYPES and i + 2 < len(toks) and toks[i + 1][0] == "IDENT" and toks[i + 2][1] == "(":
            rtype, fname = tv, toks[i + 1][1]
            parsed = _split_paren_args(toks, i + 2)
            if parsed:
                args, close_p = parsed
                defined_so_far.add(fname)
                if close_p + 1 < len(toks) and toks[close_p + 1][1] == "{":
                    current_ret_type = rtype
                    current_func_name = fname
                    clean_params = []
                    for a in args:
                        a_clean = [t for t in a if not (t[0] == "IDENT" and t[1] in ("in", "out", "inout", "const", "highp", "mediump", "lowp"))]
                        if len(a_clean) >= 2 and a_clean[0][1] in _SKSL_TYPES and a_clean[1][0] == "IDENT":
                            clean_params.append((a_clean[0][1], a_clean[1][1]))
                    current_params = {pn for _, pn in clean_params}
                    env_snapshots.append(dict(cur_env))
                    block_locals.append(set(current_params))
                    block_for_vars.append(set())
                    for pt, pn in clean_params:
                        cur_env[pn] = pt
                    brace_depth = 1
                    i = close_p + 2
                    continue
                elif close_p + 1 < len(toks) and toks[close_p + 1][1] == ";":
                    i = close_p + 2
                    continue

        if tv == "{":
            brace_depth += 1
            if brace_depth == 20:
                here(f"{label}: excessive block nesting depth ({brace_depth}) may exceed Skia max parse depth")
            env_snapshots.append(dict(cur_env))
            block_locals.append(set())
            block_for_vars.append(set())
        elif tv == "}":
            brace_depth = max(0, brace_depth - 1)
            if env_snapshots:
                cur_env = env_snapshots.pop()
            if len(block_locals) > 1:
                block_locals.pop()
            if len(block_for_vars) > 1:
                block_for_vars.pop()
            if brace_depth == 0:
                current_ret_type = None
                current_func_name = None
                current_params = set()

        # Consecutive IDENTs inside function body (e.g. `float v v;` or `float int x;`)
        if brace_depth > 0 and tk == "IDENT" and i + 1 < len(toks) and toks[i + 1][0] == "IDENT":
            nxt = toks[i + 1][1]
            if tv in _SKSL_TYPES and nxt in _SKSL_TYPES:
                here(f"{label}: double type keyword `{tv} {nxt}`")
            elif tv not in _SKSL_TYPES and tv not in ("const", "return", "else", "case"):
                here(f"{label}: unexpected identifier {nxt!r} after {tv!r} (missing ';')")

        # `if` / `while` condition check
        if brace_depth > 0 and tk == "IDENT" and tv in ("if", "while") and i + 1 < len(toks) and toks[i + 1][1] == "(":
            parsed = _split_paren_args(toks, i + 1)
            if parsed:
                _, close_p = parsed
                cond_expr = toks[i + 2 : close_p]
                _check_expr_es2(cond_expr, cur_env, funcs, label, here)
                ct = _infer_expr_type(cond_expr, cur_env, funcs)
                if ct in _FLOAT_SCALAR_TYPES or ct in _INT_TYPES:
                    here(f"{label}: `{tv}` condition has type {ct!r}, expected 'bool'")

        # Check `for` loop headers
        elif brace_depth > 0 and tk == "IDENT" and tv == "for" and i + 1 < len(toks) and toks[i + 1][1] == "(":
            parsed = _split_paren_args(toks, i + 1)
            if parsed:
                _, close_p = parsed
                inner = toks[i + 2 : close_p]
                parts = []
                cur = []
                for t in inner:
                    if t[1] == ";":
                        parts.append(cur)
                        cur = []
                    else:
                        cur.append(t)
                parts.append(cur)
                if len(parts) == 3:
                    init_t, cond_t, _ = parts
                    loop_var = None
                    if len(init_t) >= 2 and init_t[0][1] in ("int", "float") and init_t[1][0] == "IDENT":
                        loop_var = init_t[1][1]
                        if loop_var in block_for_vars[-1]:
                            here(f"{label}: duplicate for-loop iterator {loop_var!r} in same block")
                        block_for_vars[-1].add(loop_var)
                        cur_env[loop_var] = init_t[0][1]
                    for ctk, ctv in cond_t:
                        if ctk == "IDENT" and ctv != loop_var and ctv not in const_ints:
                            here(f"{label}: non-constant for-loop bound {ctv!r} in Skia ES2")
                            break

        # Undeclared standard uniforms or `coord` / `_nova_coord` referenced in body
        elif brace_depth > 0 and tk == "IDENT" and tv in (_CHECKED_UNIFORM_BUILTINS | {"coord", "_nova_coord"}):
            if not (i > 0 and toks[i - 1] == ("PUNCT", ".")) and tv not in cur_env and tv not in funcs:
                here(f"{label}: unknown identifier {tv!r}")

        # Disallow .size on shaders, matrix .xyzw field access, and non-swizzle/non-eval member accesses
        elif brace_depth > 0 and tk == "IDENT" and i >= 2 and toks[i - 1] == ("PUNCT", "."):
            if tv == "size" and toks[i - 2][0] == "IDENT" and uniforms.get(toks[i - 2][1]) == "shader":
                here(f"{label}: unsupported shader member `.size` on {toks[i - 2][1]!r}")
            elif tv in ("x", "y", "z", "w") and toks[i - 2] == ("PUNCT", ")"):
                # Check if preceding (...) is a matrix ctor like float3x3(1.0).x
                d_m = 1
                k_m = i - 3
                while k_m >= 0 and d_m > 0:
                    if toks[k_m][1] == ")": d_m += 1
                    elif toks[k_m][1] == "(": d_m -= 1
                    k_m -= 1
                if k_m >= 0 and toks[k_m][0] == "IDENT" and toks[k_m][1] in ("float2x2", "float3x3", "float4x4", "mat2", "mat3", "mat4", "half2x2", "half3x3", "half4x4"):
                    here(f"{label}: matrix type {toks[k_m][1]!r} does not have field `.{tv}`")
            elif tv in ("x", "y", "z", "w") and toks[i - 2][0] == "IDENT" and cur_env.get(toks[i - 2][1]) in ("float2x2", "float3x3", "float4x4", "mat2", "mat3", "mat4", "half2x2", "half3x3", "half4x4"):
                here(f"{label}: matrix type {cur_env[toks[i - 2][1]]!r} does not have field `.{tv}`")
            elif tv != "eval" and not re.fullmatch(r"[xyzwrgbastpq]{1,4}", tv):
                here(f"{label}: invalid member `.{tv}` in Skia ES2")

        # Local variable declarations (check implicit int <-> float)
        elif brace_depth > 0 and tk == "IDENT" and tv == "const" and i + 2 < len(toks) and toks[i + 1][1] == "int" and toks[i + 2][0] == "IDENT":
            const_ints.add(toks[i + 2][1])
        elif brace_depth > 0 and tk == "IDENT" and tv in _SKSL_TYPES and i + 1 < len(toks) and toks[i + 1][0] == "IDENT":
            if not (i + 2 < len(toks) and toks[i + 2][1] == "("):
                vtype = tv
                j = i + 1
                pdepth = 0
                while j < len(toks):
                    if toks[j][0] == "IDENT" and pdepth == 0:
                        vname = toks[j][1]
                        if vname in current_params or vname in uniforms or vname in builtin_fn_names:
                            here(f"{label}: local variable {vname!r} collides with parameter/uniform/built-in")
                        if vname in block_locals[-1]:
                            here(f"{label}: symbol {vname!r} was already defined")
                        block_locals[-1].add(vname)
                        cur_env[vname] = vtype
                        if j + 1 < len(toks) and toks[j + 1][1] == "=":
                            k = j + 2
                            rhs = []
                            d2 = 0
                            while k < len(toks):
                                if toks[k][1] in ("(", "["): d2 += 1
                                elif toks[k][1] in (")", "]"): d2 -= 1
                                elif d2 == 0 and toks[k][1] in (",", ";"): break
                                rhs.append(toks[k])
                                k += 1
                            _check_expr_es2(rhs, cur_env, funcs, label, here)
                            rt = _infer_expr_type(rhs, cur_env, funcs)
                            if _base_scalar(vtype) == "int" and _base_scalar(rt) == "float":
                                here(f"{label}: implicit float-to-int in `{vtype} {vname} = ...`")
                            elif _base_scalar(vtype) == "float" and _base_scalar(rt) == "int":
                                here(f"{label}: implicit int-to-float in `{vtype} {vname} = ...`")
                            elif vtype in _FLOAT_VEC_TYPES and rt in _FLOAT_SCALAR_TYPES:
                                here(f"{label}: scalar {rt!r} assigned to {vtype!r} in `{vname}`")
                            elif vtype in _FLOAT_SCALAR_TYPES and _vec_dim(rt) > 1:
                                here(f"{label}: vector {rt!r} assigned to scalar {vtype!r} in `{vname}`")
                            elif vtype in _FLOAT_VEC_TYPES and rt in _FLOAT_VEC_TYPES and _vec_dim(vtype) != _vec_dim(rt):
                                here(f"{label}: vector dimension mismatch {vtype!r} = {rt!r} in `{vname}`")
                            elif vtype == "bool" and rt in (_FLOAT_SCALAR_TYPES | _INT_TYPES):
                                here(f"{label}: `{vtype} {vname} = {rt}` cannot assign {rt!r} to 'bool'")
                            j = k
                            if j < len(toks) and toks[j][1] == ";":
                                break
                            j += 1
                            continue
                    if toks[j][1] in ("(", "["): pdepth += 1
                    elif toks[j][1] in (")", "]"): pdepth -= 1
                    elif pdepth == 0 and toks[j][1] == ";": break
                    j += 1

        # Built-in calls, vector/matrix ctors, and user function order
        elif brace_depth > 0 and tk == "IDENT" and i + 1 < len(toks) and toks[i + 1][1] == "(":
            # Check <shaderVar>.size()
            if i >= 2 and toks[i - 1] == ("PUNCT", ".") and tv == "size" and toks[i - 2][0] == "IDENT":
                if cur_env.get(toks[i - 2][1]) == "shader" or toks[i - 2][1] in ("orig", "below", "image", "layer"):
                    here(f"{label}: type 'shader' has no method named 'size'")
                i += 1
                continue
            # skip method calls like image.eval(...)
            if i > 0 and toks[i - 1] == ("PUNCT", "."):
                i += 1
                continue
            if tv == "return":
                i += 1
                continue
            if tv not in funcs and tv not in _ES2_FLOAT_ONLY_BUILTINS and tv not in _ES2_MINMAX_BUILTINS and tv not in _SKSL_TYPES and tv not in _FLOAT_VEC_MAT_CTORS and tv not in {"unpremul", "premul", "saturate", "any", "all", "lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual", "equal", "notEqual", "int2", "int3", "int4", "ivec2", "ivec3", "ivec4", "bool2", "bool3", "bool4", "bvec2", "bvec3", "bvec4", "float2x2", "float3x3", "float4x4", "half2x2", "half3x3", "half4x4", "mat2", "mat3", "mat4"}:
                here(f"{label}: unknown/undefined function {tv!r}")
            elif tv in funcs and tv not in defined_so_far:
                here(f"{label}: function {tv!r} called before declaration/definition")
            parsed = _split_paren_args(toks, i + 1)
            if parsed:
                args, _ = parsed
                if tv in _ES2_FLOAT_ONLY_BUILTINS:
                    arg_types_fb = [_infer_expr_type(a, cur_env, funcs) for a in args]
                    for at in arg_types_fb:
                        if at in _INT_TYPES:
                            here(f"{label}: ES2 float-only built-in {tv}() called with {at}")
                    if tv == "dot" and len(arg_types_fb) == 2 and arg_types_fb[0] and arg_types_fb[1]:
                        if _vec_dim(arg_types_fb[0]) != _vec_dim(arg_types_fb[1]):
                            here(f"{label}: no match for dot({arg_types_fb[0]}, {arg_types_fb[1]})")
                elif tv in ("float", "half", "int"):
                    for a in args:
                        at = _infer_expr_type(a, cur_env, funcs)
                        if at is not None and _vec_dim(at) > 1:
                            here(f"{label}: scalar constructor {tv}() called with vector {at}")
                elif tv in _FLOAT_VEC_MAT_CTORS or tv in ("int2", "int3", "int4", "ivec2", "ivec3", "ivec4"):
                    if len(args) > 1 and tv[-1] in "234" and not tv.startswith(("float2x", "float3x", "float4x", "half2x", "half3x", "half4x", "mat")):
                        target_dim = int(tv[-1])
                        arg_types = [_infer_expr_type(a, cur_env, funcs) for a in args]
                        arg_dims = [_vec_dim(t) for t in arg_types]
                        if sum(arg_dims) > target_dim:
                            here(f"{label}: invalid arguments to {tv}() constructor (expected {target_dim} scalars, got {sum(arg_dims)})")
                elif tv in _ES2_MINMAX_BUILTINS and len(args) >= 2:
                    arg_types = [_infer_expr_type(a, cur_env, funcs) for a in args]
                    bases = {_base_scalar(t) for t in arg_types if t is not None}
                    dims = {_vec_dim(t) for t in arg_types if t is not None}
                    if "int" in bases and "float" in bases:
                        here(f"{label}: {tv}() called with mixed int and float arguments")
                    elif arg_types and all(t in _INT_TYPES for t in arg_types):
                        here(f"{label}: {tv}() has no int overload in Skia ES2")
                    elif len([d for d in dims if d > 1]) > 1:
                        here(f"{label}: {tv}() vector dimension mismatch ({', '.join(t or '?' for t in arg_types)})")
                    elif 1 in dims and any(d > 1 for d in dims):
                        if _vec_dim(arg_types[0]) == 1 and any(_vec_dim(t) > 1 for t in arg_types[1:]):
                            here(f"{label}: no match for {tv}({', '.join(t or '?' for t in arg_types)})")
                elif tv in func_overloads:
                    ov_list = func_overloads[tv]
                    matching = [pt for _, pt in ov_list if len(pt) == len(args)]
                    if not matching:
                        here(f"{label}: {tv}() arity mismatch (got {len(args)}, expected {sorted({len(pt) for _, pt in ov_list})})")
                    else:
                        expected_params = matching[0]
                        out_idxs = func_out_params.get(tv, set())
                        for a_idx, a in enumerate(args):
                            exp = expected_params[a_idx]
                            at = _infer_expr_type(a, cur_env, funcs)
                            if a_idx in out_idxs:
                                is_lval = (
                                    (len(a) == 1 and a[0][0] == "IDENT")
                                    or (len(a) >= 3 and a[0][0] == "IDENT" and a[1][1] in (".", "["))
                                )
                                if not is_lval:
                                    here(f"{label}: {tv}() out/inout arg {a_idx + 1} cannot assign to non-lvalue")
                                else:
                                    arg_ident = a[0][1]
                                    if arg_ident in uniforms and not any(arg_ident in s for s in block_locals):
                                        here(f"{label}: cannot modify immutable variable {arg_ident!r}")
                                    if at is not None and _base_scalar(exp) != _base_scalar(at):
                                        here(f"{label}: {tv}() out/inout arg {a_idx + 1} expected {exp!r}, got {at!r}")
                            if exp in _INT_TYPES and at in _FLOAT_TYPES:
                                here(f"{label}: {tv}() arg {a_idx + 1} expected {exp!r}, got {at!r}")
                            elif exp in _FLOAT_VEC_TYPES and at in _FLOAT_SCALAR_TYPES:
                                here(f"{label}: {tv}() arg {a_idx + 1} expected {exp!r}, got {at!r}")
                            elif exp in _FLOAT_VEC_TYPES and at in _FLOAT_VEC_TYPES and _vec_dim(exp) != _vec_dim(at):
                                here(f"{label}: {tv}() arg {a_idx + 1} expected {exp!r}, got {at!r}")

        # Prefix/postfix ++/-- on immutable uniforms
        if brace_depth > 0 and tk == "OP" and tv in ("++", "--"):
            if i + 1 < len(toks) and toks[i + 1][0] == "IDENT":
                u_cand = toks[i + 1][1]
                if u_cand in uniforms and not any(u_cand in s for s in block_locals):
                    here(f"{label}: cannot modify immutable variable {u_cand!r}")
            elif i > 0 and toks[i - 1][0] == "IDENT":
                u_cand = toks[i - 1][1]
                if u_cand in uniforms and not any(u_cand in s for s in block_locals):
                    here(f"{label}: cannot modify immutable variable {u_cand!r}")

        # Assignment statements (x = expr; / x += expr; etc.)
        elif brace_depth > 0 and tk == "IDENT" and tv in cur_env and i + 1 < len(toks) and toks[i + 1][1] in ("=", "+=", "-=", "*=", "/=", "%="):
            prev_tok = toks[i - 1] if i > 0 else None
            if not (prev_tok and prev_tok[0] == "IDENT" and prev_tok[1] in _SKSL_TYPES) and prev_tok != ("PUNCT", "."):
                if tv in uniforms and not any(tv in s for s in block_locals):
                    here(f"{label}: cannot modify immutable variable {tv!r}")
                k = i + 2
                rhs = []
                d2 = 0
                while k < len(toks):
                    if toks[k][1] in ("(", "["): d2 += 1
                    elif toks[k][1] in (")", "]"): d2 -= 1
                    elif d2 == 0 and toks[k][1] == ";": break
                    rhs.append(toks[k])
                    k += 1
                _check_expr_es2(rhs, cur_env, funcs, label, here)
                lt_full = cur_env[tv]
                rt_full = _infer_expr_type(rhs, cur_env, funcs)
                lt = _base_scalar(lt_full)
                rt = _base_scalar(rt_full)
                if lt == "int" and rt == "float":
                    here(f"{label}: implicit float-to-int in assignment `{tv} {toks[i + 1][1]} ...`")
                elif lt == "float" and rt == "int":
                    here(f"{label}: implicit int-to-float in assignment `{tv} {toks[i + 1][1]} ...`")
                elif _vec_dim(lt_full) == 1 and _vec_dim(rt_full) > 1 and toks[i + 1][1] == "=":
                    here(f"{label}: vector {rt_full!r} assigned to scalar {lt_full!r} in `{tv}`")
                elif lt_full in _FLOAT_VEC_TYPES and rt_full in _FLOAT_VEC_TYPES and _vec_dim(lt_full) != _vec_dim(rt_full) and toks[i + 1][1] == "=":
                    here(f"{label}: vector dimension mismatch {lt_full!r} = {rt_full!r} in `{tv}`")
                elif lt_full == "bool" and rt_full in (_FLOAT_SCALAR_TYPES | _INT_TYPES) and toks[i + 1][1] == "=":
                    here(f"{label}: cannot assign {rt_full!r} to 'bool' in `{tv}`")

        # Swizzled assignment statements (x.xy = expr;)
        elif brace_depth > 0 and tk == "IDENT" and tv in cur_env and i + 3 < len(toks) and toks[i + 1] == ("PUNCT", ".") and toks[i + 2][0] == "IDENT" and toks[i + 3][1] in ("=", "+=", "-=", "*=", "/=", "%="):
            prev_tok = toks[i - 1] if i > 0 else None
            if not (prev_tok and prev_tok[0] == "IDENT" and prev_tok[1] in _SKSL_TYPES) and prev_tok != ("PUNCT", "."):
                if tv in uniforms and not any(tv in s for s in block_locals):
                    here(f"{label}: cannot modify immutable variable {tv!r}")
                sw = toks[i + 2][1]
                k = i + 4
                rhs = []
                d2 = 0
                while k < len(toks):
                    if toks[k][1] in ("(", "["): d2 += 1
                    elif toks[k][1] in (")", "]"): d2 -= 1
                    elif d2 == 0 and toks[k][1] == ";": break
                    rhs.append(toks[k])
                    k += 1
                _check_expr_es2(rhs, cur_env, funcs, label, here)
                base_t = cur_env[tv]
                sw_dim = len(sw)
                base_sc = _base_scalar(base_t)
                lt_sw = base_sc if sw_dim == 1 else f"{base_sc}{sw_dim}"
                rt_full = _infer_expr_type(rhs, cur_env, funcs)
                if toks[i + 3][1] == "=" and rt_full is not None:
                    if lt_sw == "bool" and rt_full in (_FLOAT_SCALAR_TYPES | _INT_TYPES):
                        here(f"{label}: cannot assign {rt_full!r} to 'bool' in `{tv}.{sw}`")
                    elif lt_sw in _INT_TYPES and rt_full in _INT_TYPES and _vec_dim(lt_sw) != _vec_dim(rt_full):
                        here(f"{label}: int vector dimension mismatch {lt_sw!r} = {rt_full!r} in `{tv}.{sw}`")
                    elif lt_sw in _FLOAT_SCALAR_TYPES and _vec_dim(rt_full) > 1:
                        here(f"{label}: vector {rt_full!r} assigned to scalar {lt_sw!r} in `{tv}.{sw}`")
                    elif lt_sw in _FLOAT_VEC_TYPES and rt_full in _FLOAT_VEC_TYPES and _vec_dim(lt_sw) != _vec_dim(rt_full):
                        here(f"{label}: vector dimension mismatch {lt_sw!r} = {rt_full!r} in `{tv}.{sw}`")

        # Array indexing
        elif brace_depth > 0 and tk == "IDENT" and i + 1 < len(toks) and toks[i + 1][1] == "[":
            prev_is_type = i > 0 and toks[i - 1][0] == "IDENT" and toks[i - 1][1] in _SKSL_TYPES
            if not prev_is_type:
                j = i + 2
                d = 1
                inner = []
                while j < len(toks) and d > 0:
                    if toks[j][1] == "[": d += 1
                    elif toks[j][1] == "]": d -= 1
                    if d > 0: inner.append(toks[j])
                    j += 1
                is_const = all((t[0] == "NUMBER" or (t[0] == "IDENT" and t[1] in const_ints) or t[0] == "OP" or t[1] in "()") for t in inner)
                if not is_const:
                    here(f"{label}: non-constant array index in `{tv}[{' '.join(x[1] for x in inner)}]`")

        # Return type mismatch (int in float func or float in int func, or float4 in half4 main)
        elif brace_depth > 0 and tk == "IDENT" and tv == "return" and current_ret_type is not None:
            j = i + 1
            ret_expr = []
            while j < len(toks) and toks[j][1] != ";":
                ret_expr.append(toks[j])
                j += 1
            if ret_expr:
                _check_expr_es2(ret_expr, cur_env, funcs, label, here)
                rt = _infer_expr_type(ret_expr, cur_env, funcs)
                if _base_scalar(current_ret_type) == "int" and _base_scalar(rt) == "float":
                    here(f"{label}: float expression returned from int function")
                elif _base_scalar(current_ret_type) == "float" and _base_scalar(rt) == "int":
                    here(f"{label}: int expression returned from float function")
                elif current_func_name == "main" and current_ret_type == "half4" and rt in ("float4", "vec4"):
                    here(f"{label}: float4 returned from half4 main() without half4(...) cast")
                elif current_ret_type in _FLOAT_VEC_TYPES and rt in _FLOAT_VEC_TYPES and _vec_dim(current_ret_type) != _vec_dim(rt):
                    here(f"{label}: return vector dimension mismatch {current_ret_type!r} vs {rt!r}")

        i += 1



def check_uniforms(shaders, params, ids, standard, here, category=None):
    uniforms = {}
    body_parts = []
    for shader in shaders:
        for kind, name in UNIFORM.findall(shader):
            uniforms[name] = kind
        body_parts.append(UNIFORM.sub("", shader))
    combined_body = "\n".join(body_parts)
    # Expression/control effects may have parameters that are only read by expressions, not used in shader body
    is_expression_control = category in ("expression", "control")
    for p in params:
        pid, kind = p.get("id"), p.get("type")
        if kind == "text":
            continue
        uname = pid if pid in uniforms else (f"_u_{pid}" if pid in (_SKSL_TYPES | _ES2_RESERVED_WORDS) and f"_u_{pid}" in uniforms else None)
        if uname is None:
            here(f"{pid}: parameter with no uniform in the shader (it does nothing)")
        elif kind in UNIFORM_TYPES and uniforms[uname] not in UNIFORM_TYPES[kind]:
            here(f"{pid}: {kind} parameter but the uniform is {uniforms[uname]}")
        elif not is_expression_control and not re.search(rf"\b{re.escape(uname)}\b", combined_body):
            here(f"{pid}: parameter uniform is declared but never used in shader body")
    for name, kind in uniforms.items():
        if kind != "shader" and name not in ids and not (name.startswith("_u_") and name[3:] in ids) and name not in standard:
            here(f"uniform {name} has no parameter and is not a standard input (always 0)")


def effect_shaders(effect):
    sksl = effect.get("sksl")
    if sksl:
        return [sksl]
    stages = effect.get("stages")
    if isinstance(stages, list):
        return [s.get("sksl", "") for s in stages if isinstance(s, dict) and s.get("sksl")]
    return []


def lint(path, problems, standard):
    effect = json.loads(path.read_text())
    key = path.stem
    here = lambda message, severity="error": problems.append((severity, key, message))
    if effect.get("id") != key:
        here(f"id {effect.get('id')!r} differs from the file name")
    if effect.get("category") not in CATEGORIES:
        here(f"unknown category {effect.get('category')!r}")
    if not str(effect.get("name", "")).strip():
        here("no name")
    description = str(effect.get("description", "")).strip()
    if not description:
        here("no description")
    elif not description.endswith((".", "!", "?")):
        here("description does not end with a full stop", "warning")
    params = effect.get("params", [])
    ids = [p.get("id") for p in params]
    for name, count in Counter(ids).items():
        if count > 1:
            here(f"parameter {name} is declared {count} times")
    for p in params:
        pid, kind = p.get("id"), p.get("type")
        if kind not in KINDS:
            here(f"{pid}: unknown type {kind}")
            continue
        if not str(p.get("label", "")).strip():
            here(f"{pid}: no label", "warning")
        low, high, default = p.get("min"), p.get("max"), p.get("default")
        if kind in ("float", "angle"):
            if not isinstance(default, (int, float)) or isinstance(default, bool):
                here(f"{pid}: default {default!r} is not a number")
                continue
            if low is not None and high is not None and low > high:
                here(f"{pid}: min {low} is above max {high}")
            if low is not None and default < low or high is not None and default > high:
                here(f"{pid}: default {default} is outside {low}..{high}")
            if p.get("step", 0.01) <= 0:
                here(f"{pid}: step is not positive")
            if p.get("percent") and high is not None and high > 100:
                here(f"{pid}: percent with max {high}", "warning")
        elif kind == "choice":
            options = p.get("options") or []
            if not options or any(not str(o).strip() for o in options):
                here(f"{pid}: empty or blank choice options")
            elif not isinstance(default, int) or not 0 <= default < len(options):
                here(f"{pid}: default {default!r} is not an option index")
            elif len(set(options)) != len(options):
                here(f"{pid}: duplicate option names", "warning")
        elif kind == "point":
            if not (isinstance(default, list) and len(default) == 2):
                here(f"{pid}: point default {default!r} is not two numbers")
        elif kind == "color":
            if not re.fullmatch(r"#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?", str(default)):
                here(f"{pid}: colour default {default!r} is not #rrggbb or #aarrggbb")
        legacy = p.get("legacyDefault")
        if legacy is not None and legacy == default:
            here(f"{pid}: legacyDefault equals the default", "warning")
    sksl = effect.get("sksl")
    stages = effect.get("stages")
    if effect.get("native"):
        if sksl or stages:
            here("native effect that also has a shader", "warning")
    elif not sksl and stages is None:
        here("no shader and not native")
    elif sksl:
        check_uniforms([sksl], params, ids, standard, here, effect.get("category"))
        check_sksl_es2(sksl, "sksl", here)
    else:
        if not isinstance(stages, list) or not stages:
            here("no shader and not native")
        else:
            stage_shaders = []
            for idx, stage in enumerate(stages):
                st_sksl = stage.get("sksl") if isinstance(stage, dict) else None
                if not isinstance(st_sksl, str) or not st_sksl.strip():
                    here(f"stage {idx}: no sksl")
                else:
                    stage_shaders.append(st_sksl)
                    check_sksl_es2(st_sksl, f"stage {idx}", here)
            if stage_shaders:
                check_uniforms(stage_shaders, params, ids, standard, here, effect.get("category"))
    for preset in effect.get("presets", []):
        for pid, value in preset.get("params", {}).items():
            if pid not in ids:
                here(f"preset {preset.get('name')!r}: unknown parameter {pid}")


def compute_standard_uniforms(pack_dir=PACK):
    files = [p for p in sorted(pack_dir.glob("*.json")) if p.name not in SKIP]
    counts = Counter()
    for path in files:
        effect = json.loads(path.read_text())
        if not effect.get("native"):
            for shader in effect_shaders(effect):
                for kind, name in UNIFORM.findall(shader):
                    counts[name] += 1
    return RESERVED | {name for name, n in counts.items() if n >= 20}


def lint_effect_file(path, standard=None):
    if standard is None:
        standard = compute_standard_uniforms(PACK)
    problems = []
    lint(Path(path), problems, standard)
    return [f"{key}: {message}" for severity, key, message in problems if severity == "error"]


def main():
    files = [p for p in sorted(PACK.glob("*.json")) if p.name not in SKIP]
    standard = compute_standard_uniforms(PACK)
    problems = []
    for path in files:
        lint(path, problems, standard)
    names = Counter(json.loads(p.read_text()).get("name") for p in files)
    for name, count in names.items():
        if count > 1:
            problems.append(("error", name, f"{count} effects share this name"))
    errors = [p for p in problems if p[0] == "error"]
    for severity, key, message in sorted(problems):
        print(f"{severity:7s} {key}: {message}")
    print(f"effect_lint: {len(files)} effects, {len(errors)} errors, {len(problems) - len(errors)} warnings")
    sys.exit(1 if errors else 0)


if __name__ == "__main__":
    main()
