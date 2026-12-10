"""Translate non-English (Portuguese, Spanish, Arabic, etc.) effect names, descriptions, and parameter labels/options to clean English."""
from __future__ import annotations

import re
import unicodedata

# Exact phrase translations (lowercased, normalized whitespace)
EXACT_PHRASES: dict[str, str] = {
    # Element 3D & 3D
    "profundidade": "Depth",
    "tamanho": "Size",
    "profundidade do bisel": "Bevel Depth",
    "curva": "Curve",
    "segmentos": "Segments",
    "cor": "Color",
    "especular": "Specular",
    "brilho especular": "Specular Brightness",
    "iluminacao": "Lighting",
    "nenhuma": "None",
    "brilho da luz": "Light Brightness",
    "usar as luzes da composicao": "Use Composition Lights",
    "gama": "Gamma",
    "tamanho do objeto": "Object Size",
    "tamanho aleatorio": "Random Size",
    "rotacao x": "Rotation X",
    "rotacao y": "Rotation Y",
    "rotacao z": "Rotation Z",
    "ordem da rotacao": "Rotation Order",
    "rotacao aleatoria": "Random Rotation",
    "afastar do centro": "Displace From Center",
    "afastamento aleatorio": "Random Displace",
    "espalhar": "Scatter",
    "ruido na posicao": "Position Noise",
    "evolucao do ruido": "Noise Evolution",
    "escala do ruido": "Noise Scale",
    "deformar": "Deform",
    "torcer": "Twist",
    "torcao x": "Twist X",
    "torcao y": "Twist Y",
    "torcao z": "Twist Z",
    "curvar": "Bend",
    "eixo da curva": "Bend Axis",
    "angulo da curva": "Bend Angle",
    "direcao da curva": "Bend Direction",
    "curvar pelo centro": "Bend Center",
    "afunilar": "Taper",
    "afunilamento": "Taper Amount",
    "curva do afunilamento": "Taper Curve",
    "afunilar simetrico": "Taper Symmetrical",
    "ruido": "Noise",
    "tipo de ruido": "Noise Type",
    "intensidade do ruido": "Noise Intensity",
    "escala do ruido da malha": "Mesh Noise Scale",
    "evolucao do ruido da malha": "Mesh Noise Evolution",
    "animar entre grupos": "Animate Between Groups",
    "grupo inicial": "Start Group",
    "grupo final": "Finish Group",
    "animacao": "Animation",
    "ordem das letras": "Letter Order",
    "suavidade entre letras": "Letter Smoothness",
    "aleatoriedade": "Randomness",
    "suavizacao": "Easing",
    "cada letra no seu tempo": "Disconnect Letters",
    "semente": "Seed",
    # Common VFX & shader parameters
    "brilho": "Brightness",
    "altura": "Height",
    "largura": "Width",
    "contraste": "Contrast",
    "saturacao": "Saturation",
    "matiz": "Hue",
    "exposicao": "Exposure",
    "opacidade": "Opacity",
    "intensidade": "Intensity",
    "velocidade": "Speed",
    "angulo": "Angle",
    "escala": "Scale",
    "rotacao": "Rotation",
    "posicao": "Position",
    "posicao x": "Position X",
    "posicao y": "Position Y",
    "posicao z": "Position Z",
    "suavidade": "Softness",
    "suavidade da sombra": "Shadow Softness",
    "cor da sombra": "Shadow Color",
    "so a sombra": "Shadow Only",
    "direcao": "Direction",
    "distancia": "Distance",
    "deslocamento": "Offset",
    "frequencia": "Frequency",
    "evolucao": "Evolution",
    "agitacao": "Shake",
    "agitacao em z": "Z Shake",
    "orientacao": "Orientation",
    "desfoque": "Blur",
    "limiar": "Threshold",
    "limiar (%)": "Threshold (%)",
    "mistura": "Mix",
    "mistura do brilho": "Glow Blend",
    "brilho a partir de": "Glow Based On",
    "cor inicial": "Start Color",
    "cor final": "End Color",
    "inicio da rampa": "Start Point",
    "ponto medio": "Midpoint",
    "dispersao": "Scatter",
    "interpolacao": "Interpolation",
    "transicao (%)": "Transition (%)",
    "atras": "Behind",
    "frente": "Front",
    "borda": "Edge",
    "bordas": "Edges",
    "espessura": "Thickness",
    "quantidade": "Amount",
    "forca": "Strength",
    "raio": "Radius",
    "centro": "Center",
    "pivo": "Pivot",
    "cor 1": "Color 1",
    "cor 2": "Color 2",
    "cor 3": "Color 3",
    "cor 4": "Color 4",
    "aleatorio": "Random",
    "inverter": "Invert",
    "invertido": "Inverted",
    "canal": "Channel",
    "canais": "Channels",
    "vermelho": "Red",
    "verde": "Green",
    "azul": "Blue",
    "alfa": "Alpha",
    "luminancia": "Luminance",
    "modo": "Mode",
    "modo de mesclagem": "Blend Mode",
    "mesclar": "Blend",
    "automatico": "Automatic",
    "automatica": "Automatic",
    "camada original": "Original Layer",
    "camada ampliada": "Expanded Layer",
    "a propria camada": "Layer Itself",
    "ao longo das linhas": "Along Lines",
    "atras do texto": "Behind Text",
    "cada canal": "Each Channel",
    "caleidoscopio": "Kaleidoscope",
    "camada de texto": "Text Layer",
    "canais de cor": "Color Channels",
    "canal alfa": "Alpha Channel",
    "canal mais forte": "Strongest Channel",
    "chanfro externo": "Outer Bevel",
    "chanfro (placa)": "Bevel (Plate)",
    "afinar borda (edge thin)": "Edge Thin",
    "aberracao cromatica": "Chromatic Aberration",
    "aberracao": "Aberration",
    "ambiente": "Ambient",
    "aneis": "Rings",
    "aparencia": "Appearance",
    "aproximacao": "Zoom",
    "arranhoes": "Scratches",
    "ativar iluminacao": "Enable Lighting",
    "aumentar a nitidez": "Sharpen",
    "avanco": "Progress",
    "borrao": "Blur",
    "brilho do halo": "Halo Brightness",
    "brilho do reflexo": "Reflection Brightness",
    "brilho externo": "Outer Glow",
    "brilho interno": "Inner Glow",
    "reflexo": "Reflection",
    "rugosidade": "Roughness",
    "metalico": "Metallic",
    "nevoa": "Fog",
    "campo de visao": "Field of View",
    "perspectiva": "Perspective",
    "granulado": "Grain",
    "vinheta": "Vignette",
    "nitidez": "Sharpness",
    "recorte": "Crop",
    "repetir": "Repeat",
    "espelho": "Mirror",
    "grade": "Grid",
    "mosaico": "Mosaic",
    "tempo": "Time",
    "atraso": "Delay",
    "ciclo": "Cycle",
    "quadros": "Frames",
    "quadro": "Frame",
    "texto": "Text",
    "fonte": "Font",
    "espacamento": "Spacing",
    "alinhamento": "Alignment",
    "sombra": "Shadow",
    "luz": "Light",
    "luzes": "Lights",
    "distorcao": "Distortion",
    "onda": "Wave",
    "amplitude": "Amplitude",
    "fase": "Phase",
    "qualidade": "Quality",
    "amostras": "Samples",
    "limiar de brilho": "Brightness Threshold",
    "cor do brilho": "Glow Color",
    "cor de fundo": "Background Color",
    "cor do contorno": "Outline Color",
    "largura da borda": "Edge Width",
    "suavidade da borda": "Edge Softness",
    "altura (%)": "Height (%)",
    "largura (%)": "Width (%)",
    "perto <-> longe": "Near <-> Far",
    "matiz (verde <-> magenta)": "Tint (Green <-> Magenta)",
}

WORD_MAP: dict[str, str] = {
    "brilho": "Brightness",
    "altura": "Height",
    "largura": "Width",
    "profundidade": "Depth",
    "tamanho": "Size",
    "cor": "Color",
    "cores": "Colors",
    "desfoque": "Blur",
    "borrao": "Blur",
    "intensidade": "Intensity",
    "velocidade": "Speed",
    "opacidade": "Opacity",
    "angulo": "Angle",
    "escala": "Scale",
    "rotacao": "Rotation",
    "posicao": "Position",
    "suavidade": "Softness",
    "suavizacao": "Smoothing",
    "contraste": "Contrast",
    "saturacao": "Saturation",
    "matiz": "Hue",
    "exposicao": "Exposure",
    "sombra": "Shadow",
    "sombras": "Shadows",
    "luz": "Light",
    "luzes": "Lights",
    "iluminacao": "Lighting",
    "borda": "Edge",
    "bordas": "Edges",
    "espessura": "Thickness",
    "distancia": "Distance",
    "direcao": "Direction",
    "quantidade": "Amount",
    "forca": "Strength",
    "frequencia": "Frequency",
    "deslocamento": "Offset",
    "onda": "Wave",
    "ondas": "Waves",
    "limiar": "Threshold",
    "mistura": "Mix",
    "mesclar": "Blend",
    "mesclagem": "Blend",
    "fundo": "Background",
    "frente": "Front",
    "atras": "Behind",
    "camada": "Layer",
    "camadas": "Layers",
    "texto": "Text",
    "fonte": "Font",
    "espacamento": "Spacing",
    "alinhamento": "Alignment",
    "evolucao": "Evolution",
    "agitacao": "Shake",
    "orientacao": "Orientation",
    "afastamento": "Displacement",
    "afastar": "Displace",
    "aleatorio": "Random",
    "aleatoria": "Random",
    "aleatoriedade": "Randomness",
    "ruido": "Noise",
    "malha": "Mesh",
    "tipo": "Type",
    "animacao": "Animation",
    "animar": "Animate",
    "letras": "Letters",
    "letra": "Letter",
    "inicial": "Start",
    "final": "End",
    "inicio": "Start",
    "meio": "Middle",
    "medio": "Mid",
    "ordem": "Order",
    "curva": "Curve",
    "curvar": "Bend",
    "afunilar": "Taper",
    "afunilamento": "Taper",
    "simetrico": "Symmetrical",
    "composicao": "Composition",
    "objeto": "Object",
    "especular": "Specular",
    "torcao": "Twist",
    "torcer": "Twist",
    "deformar": "Deform",
    "quadros": "Frames",
    "quadro": "Frame",
    "tempo": "Time",
    "atraso": "Delay",
    "ciclo": "Cycle",
    "repetir": "Repeat",
    "espelho": "Mirror",
    "mosaico": "Mosaic",
    "grade": "Grid",
    "raio": "Radius",
    "raios": "Rays",
    "centro": "Center",
    "pivo": "Pivot",
    "recorte": "Crop",
    "recortar": "Crop",
    "inverter": "Invert",
    "invertido": "Inverted",
    "modo": "Mode",
    "canal": "Channel",
    "canais": "Channels",
    "vermelho": "Red",
    "verde": "Green",
    "azul": "Blue",
    "alfa": "Alpha",
    "luminancia": "Luminance",
    "crominancia": "Chrominance",
    "nitidez": "Sharpness",
    "granulado": "Grain",
    "vinheta": "Vignette",
    "aberracao": "Aberration",
    "cromatica": "Chromatic",
    "distorcao": "Distortion",
    "perspectiva": "Perspective",
    "nevoa": "Fog",
    "reflexo": "Reflection",
    "ambiente": "Ambient",
    "rugosidade": "Roughness",
    "metalico": "Metallic",
    "extrusao": "Extrusion",
    "chanfro": "Bevel",
    "bisel": "Bevel",
    "semente": "Seed",
    "espalhar": "Scatter",
    "dispersao": "Scatter",
    "interpolacao": "Interpolation",
    "eixo": "Axis",
    "grupo": "Group",
    "grupos": "Groups",
    "segmentos": "Segments",
    "faixa": "Band",
    "estrelas": "Stars",
    "estrela": "Star",
    "coracoes": "Hearts",
    "rastros": "Trails",
    "rastro": "Trail",
    "claras": "Bright",
    "escuros": "Shadows",
    "escuro": "Dark",
    "claro": "Light",
    "longe": "Far",
    "perto": "Near",
    "alto": "High",
    "baixo": "Low",
    "direita": "Right",
    "esquerda": "Left",
    "topo": "Top",
    "base": "Bottom",
    "copia": "Copy",
    "copias": "Copies",
    "gama": "Gamma",
    "transicao": "Transition",
    "nenhuma": "None",
    "nenhum": "None",
    "automatico": "Automatic",
    "automatica": "Automatic",
    "amostras": "Samples",
    "qualidade": "Quality",
    "global": "Global",
    "geral": "Overall",
    "interno": "Inner",
    "externo": "Outer",
    "interna": "Inner",
    "externa": "Outer",
    "horizonte": "Horizon",
    "sol": "Sun",
    "chama": "Flame",
    "camera": "Camera",
    "lente": "Lens",
    "vidro": "Glass",
    "aneis": "Rings",
    "anel": "Ring",
    "bruto": "Raw",
    "limpo": "Clean",
    "fixa": "Fixed",
    "fixo": "Fixed",
    "original": "Original",
    "ampliada": "Expanded",
    "ampliacao": "Zoom",
    "aparencia": "Appearance",
    "avanco": "Progress",
    "arranhoes": "Scratches",
    "braços": "Arms",
    "bracos": "Arms",
    "pontas": "Tips",
    "ponto": "Point",
    "pontos": "Points",
    "linha": "Line",
    "linhas": "Lines",
    "retangulo": "Rectangle",
    "circulo": "Circle",
    "arredondar": "Round",
    "alinhar": "Align",
    "usar": "Use",
    "ativar": "Enable",
    "manter": "Keep",
    "preservar": "Preserve",
    "de": "of",
    "do": "of",
    "da": "of",
    "dos": "of",
    "das": "of",
    "em": "in",
    "no": "in",
    "na": "in",
    "nos": "in",
    "nas": "in",
    "para": "to",
    "por": "by",
    "com": "with",
    "sem": "without",
    "entre": "between",
    "a": "the",
    "o": "the",
    "as": "the",
    "os": "the",
    "e": "and",
    "ou": "or",
}

_PT_HINT_RE = re.compile(
    r"\b(brilho|altura|largura|profundidade|tamanho|cor|cores|desfoque|intensidade|velocidade|"
    r"opacidade|angulo|escala|rotacao|posicao|suavidade|suavizacao|contraste|saturacao|matiz|"
    r"exposicao|sombra|luz|luzes|iluminacao|borda|bordas|espessura|distancia|direcao|quantidade|"
    r"forca|frequencia|deslocamento|limiar|mistura|mesclar|camada|evolucao|agitacao|orientacao|"
    r"afastamento|aleatorio|aleatoria|ruido|malha|animacao|torcao|torcer|curvar|afunilar|"
    r"especular|semente|espalhar|chanfro|bisel|quadros|atraso|ciclo|repetir|espelho|mosaico|"
    r"grade|recorte|inverter|vermelho|verde|azul|granulado|vinheta|aberracao|distorcao|"
    r"nevoa|reflexo|rugosidade|metalico|extrusao|nenhuma|atras|automatico|automatica|amostras)\b",
    re.I,
)


def _strip_accents(s: str) -> str:
    nfkd = unicodedata.normalize("NFKD", s)
    return "".join(ch for ch in nfkd if not unicodedata.combining(ch))


def _normalize_punct(s: str) -> str:
    return (
        s.replace("\u2011", "-")
        .replace("\u2212", "-")
        .replace("\u2194", "<->")
        .replace("\u2192", "->")
    )


def _strip_non_latin_parens(s: str) -> str:
    # Remove parentheticals containing Arabic/CJK/Cyrillic scripts, e.g. "(نار كونيه)"
    return re.sub(r"\s*\([^)]*[\u0600-\u06FF\u0400-\u04FF\u4E00-\u9FFF\u3040-\u30FF\uAC00-\uD7AF][^)]*\)", "", s).strip()


def _has_non_english_chars(s: str) -> bool:
    # Allow standard ASCII + common typography symbols + Greek math symbols (φ, ρ, σ, Φ)
    cleaned = re.sub(r"[—–…‘’“”°×±•·™®©φρσΦ]", "", s)
    return any(ord(c) > 127 for c in cleaned)


def _looks_portuguese(s: str) -> bool:
    norm = _strip_accents(s).lower()
    return bool(_PT_HINT_RE.search(norm))


def translate_to_english(
    text: str,
    fallback_id: str = "",
    *,
    is_description: bool = False,
    humanize_fn=None,
) -> str:
    if not text:
        return text
    s = _normalize_punct(_strip_non_latin_parens(text)).strip()
    if not s:
        return humanize_fn(fallback_id) if (humanize_fn and fallback_id) else text

    key = _strip_accents(s).lower()
    key = re.sub(r"\s+", " ", key).strip()
    if key in EXACT_PHRASES:
        return EXACT_PHRASES[key]

    if not _has_non_english_chars(s) and not _looks_portuguese(s):
        return s

    if is_description:
        # Replace known Portuguese words/phrases in description, or keep clean English
        tokens = re.split(r"([A-Za-zÀ-ÿ0-9_]+)", s)
        out_tokens = []
        for tok in tokens:
            t_low = _strip_accents(tok).lower()
            if t_low in WORD_MAP:
                out_tokens.append(WORD_MAP[t_low])
            else:
                out_tokens.append(tok)
        translated = re.sub(r"\s+", " ", "".join(out_tokens)).strip()
        if not _has_non_english_chars(translated):
            return translated
        return s

    # Word-level translation for labels/options/names
    tokens = re.split(r"([A-Za-zÀ-ÿ0-9_]+)", s)
    out_tokens: list[str] = []
    for tok in tokens:
        t_low = _strip_accents(tok).lower()
        if t_low in WORD_MAP:
            rep = WORD_MAP[t_low]
            # Avoid noisy English articles/prepositions if at start/end
            out_tokens.append(rep)
        else:
            out_tokens.append(tok)
    translated = re.sub(r"\s+", " ", "".join(out_tokens)).strip()
    # Clean up awkward "the" / "of" artifacts from literal word replacement
    translated = re.sub(r"^(?:the|of|in|to|by)\s+", "", translated, flags=re.I).strip()

    # If still contains non-ASCII Portuguese/CJK/etc. (excluding math symbols) or untranslated PT hints, fall back to humanized param ID
    if (_has_non_english_chars(translated) or _looks_portuguese(translated)) and fallback_id and humanize_fn:
        return humanize_fn(fallback_id)
    return translated
