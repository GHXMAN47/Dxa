#include "text.h"
#include <algorithm>
#include <array>
#include <cctype>
#include <bit>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include "drawing.h"
#include "textanim.h"
#include "warp.h"
#include "include/core/SkContourMeasure.h"
#include "include/core/SkCanvas.h"
#include "include/core/SkColorFilter.h"
#include "include/core/SkColorSpace.h"
#include "include/core/SkFont.h"
#include "include/core/SkFontMetrics.h"
#include "include/core/SkBlurTypes.h"
#include "include/core/SkMaskFilter.h"
#include "include/core/SkTypeface.h"
#include "include/core/SkPathBuilder.h"
#include "include/effects/SkImageFilters.h"
#include "include/effects/SkRuntimeEffect.h"
#include "include/pathops/SkPathOps.h"
#ifdef __APPLE__
#include "include/ports/SkFontMgr_mac_ct.h"
#elif defined(_WIN32)
#include "include/ports/SkTypeface_win.h"
#elif defined(__ANDROID__)
#include "include/ports/SkFontMgr_android.h"
#else
#include "include/ports/SkFontMgr_fontconfig.h"
#endif
#include "include/ports/SkFontScanner_FreeType.h"
#ifdef AM_FREETYPE_FILES
#include "include/ports/SkFontMgr_empty.h"
#endif
#include "modules/skparagraph/include/ParagraphBuilder.h"
#include "modules/skparagraph/include/TypefaceFontProvider.h"
#include "modules/skunicode/include/SkUnicode_icu.h"
#include "unicode/uchar.h"

namespace am {
using namespace skia::textlayout;
struct TextLine {
    std::string content;
    float baseline = 0, wordSpacing = 0;
    bool rtl = false, split = false;
    long start = -1;
    std::unique_ptr<Paragraph> paragraph;
};
struct RangeSelectorData {
    Anim start, end, offset;
    int basedOn = 0, shape = 0, combineMode = 0;
    float easeHigh = 0, easeLow = 0;
    bool randomizeOrder = false;
    int randomSeed = 0;
};
struct WigglySelectorData {
    int combineMode = 0;
    Anim maxAmount, minAmount, wigglesPerSecond, correlation, temporalPhase, spatialPhase;
    bool lockDimensions = false;
    int randomSeed = 0;
};
struct TextAnimatorData {
    Anim start, end, offset;
    int basedOn = 0, shape = 0;
    float easeHigh = 0, easeLow = 0;
    bool randomizeOrder = false;
    int randomSeed = 0;
    std::vector<RangeSelectorData> rangeSelectors;
    std::vector<WigglySelectorData> wigglySelectors;
    Anim anchorPoint, position, scale, skew, skewAxis, rotation, opacity;
    Anim fillColor, colorAmount, strokeColor, strokeWidth, tracking, characterOffset, blurX, blurY;
    Anim flickerAmount, flickerSpeed, characterValue;
    int characterRange = 0;
    int characterAlignment = 0;
};
struct TextLayout {
    std::string content, family, path, align, emoji, flags, locale;
    float size = 54, width = 512, height = 0, letterSpacing = 0, lineSpacing = 1;
    int weight = 400, index = 0;
    bool italic = false, imported = false, axes = false, wrap = true, pixel = false, androidLayout = false;
    bool enabled = true;
    sk_sp<FontCollection> fonts;
    std::vector<TextLine> lines;
    bool inked = false;
    bool enablePerCharacter3D = false;
    bool enable3dText = false;
    float extrusionDepth = 20.f;
    std::string bevelStyle = "None";
    float bevelDepth = 2.f;
    float perspective = 60.f;
    std::string materialPreset = "Matte";
    float textureScale = 1.f;
    bool textureTile = false;
    float lightAngleX = 45.f, lightAngleY = 45.f;
    float metallic = 50.f, specular = 50.f, ambient = 30.f;
    bool envReflection = false;
    std::string frontColorHex, bevelColorHex, sideColorHex;
    float rotX = 0, rotY = 0, rotZ = 0, posZ = 0;
    std::vector<TextAnimatorData> textAnimators;
    SkRect ink = SkRect::MakeEmpty();
    std::map<std::string, std::unique_ptr<Paragraph>> shown;
};
namespace {
std::string attr(const XmlNode& n, const char* key, const char* fallback = "") {
    auto s = n.attr(key); return s ? s : fallback;
}
float number(const XmlNode& n, const char* key, float fallback) {
    auto s = n.attr(key); return s ? strtof(s, nullptr) : fallback;
}
sk_sp<SkFontMgr> systemFonts() {
#ifdef __APPLE__
    static auto manager = SkFontMgr_New_CoreText(nullptr);
#elif defined(_WIN32)
    static auto manager = SkFontMgr_New_DirectWrite();
#elif defined(__ANDROID__)
    static auto manager = SkFontMgr_New_Android(nullptr, SkFontScanner_Make_FreeType());
#else
    static auto manager = SkFontMgr_New_FontConfig(nullptr, SkFontScanner_Make_FreeType());
#endif
    return manager;
}
sk_sp<SkFontMgr> FileFonts(const sk_sp<SkFontMgr>& fallback) {
#ifdef AM_FREETYPE_FILES
    static auto manager = SkFontMgr_New_Custom_Empty();
    return manager ? manager : fallback;
#else
    return fallback;
#endif
}
const char kEmojiFamily[] = "absent-emoji";
const char kFlagFamily[] = "absent-emoji-flags";
const char kEmojiLocale[] = "und-Zsye";
sk_sp<SkTypeface> EmojiFace(const std::string& path) {
    static std::mutex lock;
    static std::map<std::string, sk_sp<SkTypeface>> faces;
    std::lock_guard<std::mutex> hold(lock);
    if (auto found = faces.find(path); found != faces.end()) return found->second;
    const char* locale[] = {kEmojiLocale};
    sk_sp<SkTypeface> face = path.empty() ? systemFonts()->matchFamilyStyleCharacter(nullptr, SkFontStyle(), locale, 1, 0x1F600)
                                          : FileFonts(systemFonts())->makeFromFile(path.c_str());
    if (face) faces[path] = face;
    return face;
}
sk_sp<SkTypeface> TextFace(const TextLayout& text, const sk_sp<SkFontMgr>& manager) {
    struct stat info {};
    const bool found = stat(text.path.c_str(), &info) == 0;
#ifdef __APPLE__
    const long nanos = (long)info.st_mtimespec.tv_nsec;
#elif defined(_WIN32)
    const long nanos = 0;
#else
    const long nanos = (long)info.st_mtim.tv_nsec;
#endif
    const std::string stamp = found ? std::to_string(info.st_size) + ":" + std::to_string(info.st_ino) + ":" + std::to_string(info.st_mtime) + "." + std::to_string(nanos) : "";
    struct Cached {
        sk_sp<SkTypeface> face;
        std::vector<SkFontParameters::Variation::Axis> axes;
        bool weighted = false;
        uint64_t used = 0;
    };
    static std::mutex lock;
    static std::map<std::string, Cached> faces;
    static uint64_t clock = 0;
    const auto find = [&](const std::string& key, Cached* out) {
        std::lock_guard<std::mutex> hold(lock);
        auto found = faces.find(key);
        if (found == faces.end()) return false;
        found->second.used = ++clock;
        *out = found->second;
        return true;
    };
    const auto keep = [&](const std::string& key, Cached entry) {
        std::lock_guard<std::mutex> hold(lock);
        if (faces.size() >= 64 && !faces.count(key)) {
            faces.erase(std::min_element(faces.begin(), faces.end(), [](const auto& a, const auto& b) { return a.second.used < b.second.used; }));
        }
        entry.used = ++clock;
        faces[key] = std::move(entry);
    };
    const std::string file = text.path + "\n" + std::to_string(text.index) + "\n" + stamp;
    Cached base;
    if (!find(file, &base)) {
        base.face = FileFonts(manager)->makeFromFile(text.path.c_str(), text.index);
        if (!base.face) return nullptr;
        const int count = base.face->getVariationDesignParameters({});
        if (count > 0 && count <= 64) {
            base.axes.resize(count);
            base.face->getVariationDesignParameters(base.axes);
            base.weighted = std::any_of(base.axes.begin(), base.axes.end(), [](const auto& a) { return a.tag == SkSetFourByteTag('w', 'g', 'h', 't'); });
        }
        keep(file, base);
    }
    if (base.axes.empty() || (text.imported && !text.axes)) return base.face;
    const std::string key = file + "\n" + (base.weighted ? std::to_string(text.weight) : "-");
    Cached made;
    if (find(key, &made)) return made.face;
    std::vector<SkFontArguments::VariationPosition::Coordinate> coordinates;
    for (const auto& axis : base.axes) {
        const float value = axis.tag == SkSetFourByteTag('w', 'g', 'h', 't') ? text.weight : axis.def;
        coordinates.push_back({axis.tag, std::clamp(value, axis.min, axis.max)});
    }
    SkFontArguments arguments;
    arguments.setVariationDesignPosition({coordinates.data(), (int)coordinates.size()});
    made.face = base.face->makeClone(arguments);
    if (!made.face) made.face = base.face;
    keep(key, made);
    return made.face;
}
class EmojiFonts : public TypefaceFontProvider {
public:
    explicit EmojiFonts(std::vector<sk_sp<SkTypeface>> faces) : fFaces(std::move(faces)) {}
    sk_sp<SkTypeface> onMatchFamilyStyleCharacter(const char[], const SkFontStyle&, const char* bcp47[], int count,
                                                  SkUnichar character) const override {
        if (!std::any_of(bcp47, bcp47 + count, [](const char* tag) { return tag && std::string_view(tag) == kEmojiLocale; })) return nullptr;
        for (const auto& face : fFaces) {
            if (face && face->unicharToGlyph(character)) return face;
        }
        return nullptr;
    }
private:
    std::vector<sk_sp<SkTypeface>> fFaces;
};
std::vector<std::pair<size_t, size_t>> EmojiRuns(SkUnicode* unicode, const std::string& content) {
    std::vector<std::pair<size_t, size_t>> runs;
    if (!unicode) return runs;
    std::vector<int> starts;
    const std::vector<uint32_t> points = textanim::CodePoints(content, &starts);
    auto at = [&](size_t i) { return i < points.size() ? (SkUnichar)points[i] : -1; };
    auto keycap = [](SkUnichar c) { return c == '#' || c == '*' || (c >= '0' && c <= '9'); };
    for (size_t i = 0; i < points.size(); i++) {
        const SkUnichar c = at(i), next = at(i + 1);
        const bool flag = unicode->isRegionalIndicator(c) && unicode->isRegionalIndicator(next);
        const bool emoji = flag || (keycap(c) ? next == 0x20E3 || (next == 0xFE0F && at(i + 2) == 0x20E3)
                                              : unicode->isEmoji(c) && !unicode->isEmojiComponent(c) &&
                                                (c >= 0x1F000 || next == 0xFE0F || (next != 0xFE0E && u_hasBinaryProperty(c, UCHAR_EMOJI_PRESENTATION))));
        if (!emoji) continue;
        size_t end = i + (flag ? 2 : 1);
        while (end < points.size()) {
            const SkUnichar d = at(end);
            if (d == 0xFE0F || d == 0x20E3 || unicode->isEmojiModifier(d) || (d >= 0xE0020 && d <= 0xE007F)) end++;
            else if (d == 0x200D && end + 1 < points.size()) end += 2;
            else break;
        }
        const size_t from = starts[i], to = end < points.size() ? starts[end] : content.size();
        if (!runs.empty() && runs.back().second == from) runs.back().second = to;
        else runs.push_back({from, to});
        i = end - 1;
    }
    return runs;
}
std::unique_ptr<Paragraph> paragraph(TextLayout& text, const std::string& content,
                                     bool rtl, float wordSpacing, bool prepared, bool tabular = false) {
    TextStyle style;
    style.setColor(SK_ColorWHITE);
    style.setFontSize(text.size);
    style.setFontStyle(SkFontStyle(text.weight, SkFontStyle::kNormal_Width,
        text.italic ? SkFontStyle::kItalic_Slant : SkFontStyle::kUpright_Slant));
    style.setFontFamilies({SkString(text.family)});
    style.setLetterSpacing(text.pixel ? std::round(text.letterSpacing * text.size) : text.letterSpacing * text.size);
    style.setWordSpacing(wordSpacing);
    if (!text.locale.empty()) style.setLocale(SkString(text.locale));
    if (tabular) style.addFontFeature(SkString("tnum"), 1);
    if (text.pixel) {
        style.setSubpixel(false);
        style.setFontHinting(SkFontHinting::kNone);
    }
    ParagraphStyle settings;
    settings.setTextStyle(style);
    settings.setTextDirection(rtl ? TextDirection::kRtl : TextDirection::kLtr);
    settings.setTextAlign(prepared ? TextAlign::kLeft : text.align == "center" ? TextAlign::kCenter : text.align == "right" ? TextAlign::kEnd :
        text.align == "justify" && !prepared ? TextAlign::kJustify : TextAlign::kStart);
    const sk_sp<SkUnicode> unicode = SkUnicodes::ICU::Make();
    auto builder = ParagraphBuilder::make(settings, text.fonts, unicode);
    TextStyle emoji = style;
    emoji.setFontFamilies({SkString(kEmojiFamily), SkString(kFlagFamily)});
    size_t done = 0;
    for (const auto& [from, to] : EmojiRuns(unicode.get(), content)) {
        builder->addText(content.data() + done, from - done);
        builder->pushStyle(emoji);
        builder->addText(content.data() + from, to - from);
        builder->pop();
        done = to;
    }
    builder->addText(content.data() + done, content.size() - done);
    auto result = builder->Build();
    result->layout(prepared ? std::max(text.width, (text.size * 2 + std::fabs(text.letterSpacing * text.size)) * content.size())
                            : text.width + text.letterSpacing * text.size);
    return result;
}
float Natural(TextLayout& text, const std::string& content, bool rtl) {
    return content.empty() ? 0 : paragraph(text, content, rtl, 0, true)->getMaxIntrinsicWidth();
}
struct Span {
    size_t from, to;
};
bool SpaceBefore(const std::string& s, size_t from, size_t end, size_t* at) {
    if (end > from && s[end - 1] == ' ') *at = end - 1;
    else if (end >= from + 3 && s.compare(end - 3, 3, "\xE3\x80\x80") == 0) *at = end - 3;
    else return false;
    return true;
}
bool Broken(const std::string& s, Span span) { return span.to > span.from && s[span.to - 1] == '\n'; }
size_t Unbroken(const std::string& s, size_t from, size_t end) {
    if (end > from && s[end - 1] == '\n') end--;
    if (end > from && s[end - 1] == '\r') end--;
    return end;
}
bool Overflows(TextLayout& text, const std::string& content, bool rtl) {
    size_t at;
    return SpaceBefore(content, 0, Unbroken(content, 0, content.size()), &at) && Natural(text, content.substr(0, at), rtl) > text.width + 0.5f;
}
float Spread(TextLayout& text, const std::string& content, bool rtl) {
    const auto spaces = std::count(content.begin(), content.end(), ' ');
    return spaces ? (text.width - Natural(text, content, rtl)) / spaces : 0;
}
std::string Visible(std::string raw) {
    size_t at;
    if (SpaceBefore(raw, 0, raw.size(), &at)) raw.resize(at);
    else if (!raw.empty() && std::isspace((unsigned char)raw.back())) raw.pop_back();
    if (!raw.empty() && raw.back() == '\r') raw.pop_back();
    return raw;
}
bool RightToLeft(const std::string& s, size_t from, size_t to) {
    for (uint32_t c : textanim::CodePoints(s.substr(from, to - from))) {
        const UCharDirection d = u_charDirection((UChar32)c);
        if (d == U_LEFT_TO_RIGHT) return false;
        if (d == U_RIGHT_TO_LEFT || d == U_RIGHT_TO_LEFT_ARABIC) return true;
    }
    return false;
}
bool Rewrapped(TextLayout& text, const std::string& src, size_t from, size_t to, bool rtl, std::vector<TextLine>* made, std::vector<Span>* spans) {
    const size_t close = Unbroken(src, from, to);
    if (close <= from) return false;
    auto p = paragraph(text, src.substr(from, close - from), rtl, 0, false);
    const size_t count = p->lineNumber();
    if (count == 0) return false;
    size_t next = from + p->getActualTextRange(0, true).start;
    for (size_t j = 0; j < count; j++) {
        const size_t start = next;
        next = j + 1 < count ? from + p->getActualTextRange((int)j + 1, true).start : to;
        if (start > next || next > to) return false;
        TextLine line;
        line.content = Visible(src.substr(start, next - start));
        line.rtl = rtl;
        line.split = true;
        line.wordSpacing = text.align == "justify" && j + 1 < count ? Spread(text, line.content, rtl) : 0;
        made->push_back(std::move(line));
        spans->push_back({start, next});
    }
    return true;
}
void Respace(TextLayout& text, const std::string& src, std::vector<TextLine>& lines, std::vector<Span>& spans) {
    const auto hard = [&](size_t i) { return i + 1 == lines.size() || Broken(src, spans[i]); };
    for (size_t i = 0; i < lines.size();) {
        const Span s = spans[i];
        const bool rtl = lines[i].rtl;
        const size_t end = Unbroken(src, s.from, s.to);
        size_t run = end;
        for (size_t at; SpaceBefore(src, s.from, run, &at);) run = at;
        if (run == end || !Overflows(text, lines[i].content, rtl)) {
            i++;
            continue;
        }
        int count = 0;
        for (size_t at = run; at < end; at += src[at] == ' ' ? 1 : 3) count++;
        const float before = Natural(text, src.substr(s.from, run - s.from), rtl);
        const std::vector<int> rows = textanim::SpaceRows(before, (Natural(text, src.substr(s.from, end - s.from), rtl) - before) / count, count, text.width);
        if (rows.size() < 2) {
            i++;
            continue;
        }
        std::vector<size_t> cut{s.from};
        size_t at = run;
        for (int n : rows) {
            for (int k = 0; k < n; k++) at += src[at] == ' ' ? 1 : 3;
            cut.push_back(at);
        }
        size_t last = i;
        while (!hard(last)) last++;
        const bool soft = last > i;
        const size_t keep = soft ? rows.size() - 1 : rows.size();
        std::vector<TextLine> made;
        std::vector<Span> placed;
        for (size_t r = 0; r < keep; r++) {
            TextLine part;
            part.content = src.substr(cut[r], cut[r + 1] - cut[r]);
            part.rtl = rtl;
            part.split = true;
            part.wordSpacing = text.align == "justify" && (soft || r + 1 < keep) ? Spread(text, part.content, rtl) : 0;
            made.push_back(std::move(part));
            placed.push_back({cut[r], r + 1 < keep || soft ? cut[r + 1] : s.to});
        }
        const bool merged = soft && Rewrapped(text, src, cut[keep], spans[last].to, rtl, &made, &placed);
        if (soft && !merged) {
            made.resize(keep);
            placed.resize(keep);
            last = i;
            TextLine rest;
            rest.content = src.substr(cut[keep], end - cut[keep]);
            rest.rtl = rtl;
            rest.split = true;
            made.push_back(std::move(rest));
            placed.push_back({cut[keep], s.to});
        }
        const size_t added = made.size();
        lines.erase(lines.begin() + i, lines.begin() + last + 1);
        spans.erase(spans.begin() + i, spans.begin() + last + 1);
        lines.insert(lines.begin() + i, std::make_move_iterator(made.begin()), std::make_move_iterator(made.end()));
        spans.insert(spans.begin() + i, placed.begin(), placed.end());
        i += merged ? keep : added;
    }
}
bool Located(TextLayout& text, std::vector<Span>* spans) {
    const std::string& src = text.content;
    size_t byte = 0;
    long unit = 0;
    for (const TextLine& line : text.lines) {
        if (line.start < unit) return false;
        while (unit < line.start && byte < src.size()) {
            const unsigned char c = src[byte];
            const size_t length = c < 0x80 ? 1 : c < 0xE0 ? 2 : c < 0xF0 ? 3 : 4;
            unit += length == 4 ? 2 : 1;
            byte += length;
        }
        if (unit != line.start || byte > src.size() || src.compare(byte, line.content.size(), line.content) != 0) return false;
        if (!spans->empty()) spans->back().to = byte;
        spans->push_back({byte, src.size()});
    }
    return true;
}
void Unhang(TextLayout& text) {
    std::vector<Span> spans;
    if (Located(text, &spans)) {
        Respace(text, text.content, text.lines, spans);
        return;
    }
    std::string joined;
    spans.clear();
    for (const TextLine& line : text.lines) {
        spans.push_back({joined.size(), joined.size() + line.content.size() + 1});
        joined += line.content + "\n";
    }
    Respace(text, joined, text.lines, spans);
}
void SplitParagraph(TextLayout& text, Paragraph& p) {
    const int count = (int)p.lineNumber();
    const std::string& src = text.content;
    std::vector<TextLine> lines(count);
    std::vector<Span> spans(count);
    bool rtl = false;
    for (int i = 0; i < count; i++) {
        const size_t from = p.getActualTextRange(i, true).start;
        const size_t to = i + 1 < count ? p.getActualTextRange(i + 1, true).start : src.size();
        if (from > to || to > src.size()) return;
        if (i == 0 || Broken(src, spans[i - 1])) rtl = RightToLeft(src, from, std::min(src.find('\n', from), src.size()));
        lines[i].content = Visible(src.substr(from, to - from));
        lines[i].rtl = rtl;
        spans[i] = {from, to};
    }
    for (int i = 0; i + 1 < count && text.align == "justify"; i++) {
        if (!Broken(src, spans[i])) lines[i].wordSpacing = Spread(text, lines[i].content, lines[i].rtl);
    }
    if (text.wrap) Respace(text, src, lines, spans);
    text.lines = std::move(lines);
}
float Rounded(double v) { return v >= 0 ? (float)std::floor(v + 0.5) : -(float)std::floor(-v + 0.5); }
void Stack(TextLayout& text, SkFontMetrics m, const SkTypeface* face) {
    if (text.lines.empty()) text.lines.emplace_back();
    for (auto& line : text.lines) line.paragraph = paragraph(text, line.content, line.rtl, line.wordSpacing, true);
    SkString family;
    if (face) face->getFamilyName(&family);
    if (family.equals("Roboto") || family.equals("Roboto Mono")) {
        m.fTop = std::min(m.fTop, -text.size * (family.equals("Roboto") ? 2163 : 2146) / 2048);
        m.fBottom = std::max(m.fBottom, text.size * 555 / 2048);
    }
    const float top = std::floor(text.pixel ? m.fTop : std::min(m.fTop, m.fAscent)), bottom = std::ceil(text.pixel ? m.fBottom : std::max(m.fBottom, m.fDescent));
    float v = 0;
    for (size_t i = 0; i < text.lines.size(); i++) {
        LineMetrics line;
        const bool measured = text.lines[i].paragraph->getLineMetricsAt(0, &line);
        const float above = i == 0 ? top : std::floor(std::min(m.fAscent, measured ? (float)-line.fAscent : 0.f) + 0.5f);
        const float below = i + 1 == text.lines.size() ? bottom : std::floor(std::max(m.fDescent, measured ? (float)line.fDescent : 0.f) + 0.5f);
        text.lines[i].baseline = v - above;
        v += below - above + (i + 1 < text.lines.size() ? Rounded((below - above) * (text.lineSpacing - 1.0)) : 0.f);
    }
    text.height = v;
}
void layout(TextLayout& text) {
    if (text.fonts) return;
    auto manager = systemFonts();
    text.fonts = sk_make_sp<FontCollection>();
    text.fonts->setDefaultFontManager(manager,
#ifdef __APPLE__
        "Helvetica"
#elif defined(_WIN32)
        "Arial"
#else
        "sans-serif"
#endif
    );
    sk_sp<SkTypeface> face = text.path.empty() ? nullptr : TextFace(text, manager);
    const sk_sp<SkTypeface> emoji = EmojiFace(text.emoji), flags = text.flags.empty() ? nullptr : EmojiFace(text.flags);
    auto provider = sk_make_sp<EmojiFonts>(std::vector<sk_sp<SkTypeface>>{emoji, flags});
    if (face) {
        text.family = "light-motion-text";
        provider->registerTypeface(face, SkString(text.family));
    }
    if (emoji) provider->registerTypeface(emoji, SkString(kEmojiFamily));
    if (flags) provider->registerTypeface(flags, SkString(kFlagFamily));
    text.fonts->setAssetFontManager(provider);
    if (!face) face = manager->matchFamilyStyle(text.family.c_str(), SkFontStyle(text.weight, 5,
        text.italic ? SkFontStyle::kItalic_Slant : SkFontStyle::kUpright_Slant));
    SkFont font(face, text.size);
    SkFontMetrics metrics;
    font.getMetrics(&metrics);
    if (!text.lines.empty()) {
        if (text.wrap) Unhang(text);
    } else {
        SplitParagraph(text, *paragraph(text, text.content, false, 0, !text.wrap));
    }
    Stack(text, metrics, face.get());
}
}
void AlightText(TextLayout& text, bool transformed) { text.androidLayout = !transformed; }
std::shared_ptr<TextLayout> ParseText(const XmlNode& n) {
    auto text = std::make_shared<TextLayout>();
    if (auto content = n.child("content")) text->content = content->text;
    text->size = std::max(.03f, number(n, "size", 18) * 3);
    text->width = std::max(1.f, number(n, "wrapWidth", 512));
    text->align = attr(n, "align", "left");
    text->path = attr(n, "_fontPath");
    text->family = attr(n, "_fontFamily", "sans-serif");
    text->weight = number(n, "_fontWeight", 400);
    text->index = number(n, "_fontIndex", 0);
    text->italic = attr(n, "_fontItalic") == "true";
    text->emoji = attr(n, "_emoji");
    text->flags = attr(n, "_emojiFlags");
    text->locale = attr(n, "_locale");
    text->imported = attr(n, "font").starts_with("imported?");
    text->axes = attr(n, "_fontAxes") == "true";
    text->pixel = attr(n, "textMetrics") == "pixel";
    for (const auto& child : n.children) {
        if (child->name == "effect" && attr(*child, "id") == "absent.textpath" && attr(*child, "hidden") != "true") text->wrap = false;
    }
    for (const auto& child : n.children) {
        const std::string id = attr(*child, "id");
        if (child->name != "effect" || (id != "absent.textspacing" && id != "com.alightcreative.effects.textspacing") || attr(*child, "hidden") == "true") continue;
        for (const auto& p : child->children) {
            if (attr(*p, "name") == "letterspacing") text->letterSpacing = number(*p, "value", 0);
            if (attr(*p, "name") == "linespacing") text->lineSpacing = number(*p, "value", 1);
        }
        break;
    }
    text->letterSpacing = number(n, "_letterSpacing", text->letterSpacing);
    text->lineSpacing = number(n, "_lineSpacing", text->lineSpacing);
    if (auto prepared = n.child("_layout")) {
        for (const auto& line : prepared->children) {
            TextLine l;
            l.content = line->text;
            l.rtl = attr(*line, "rtl") == "true";
            l.wordSpacing = number(*line, "wordSpacing", 0);
            l.start = line->attr("from") ? std::strtol(line->attr("from"), nullptr, 10) : -1;
            text->lines.push_back(std::move(l));
        }
    }
    text->enablePerCharacter3D = attr(n, "enablePerCharacter3D") == "true";
    text->enable3dText = attr(n, "3dEnabled") == "true" || attr(n, "enable3dText") == "true";
    text->extrusionDepth = number(n, "extrudeDepth", number(n, "extrusionDepth", 20.f));
    text->bevelStyle = attr(n, "bevelStyle", "None");
    text->bevelDepth = number(n, "bevelDepth", 2.f);
    text->perspective = number(n, "fov", number(n, "perspective", 60.f));
    {
        const std::string mat = attr(n, "materialType");
        text->materialPreset = mat.empty() ? attr(n, "materialPreset", "Matte") : mat;
    }
    text->textureScale = number(n, "textureScale", 1.f);
    text->textureTile = attr(n, "textureTile") == "true";
    text->lightAngleX = number(n, "lightX", number(n, "lightAngleX", 45.f));
    text->lightAngleY = number(n, "lightY", number(n, "lightAngleY", 45.f));
    text->metallic = number(n, "metallic", 50.f);
    text->specular = number(n, "specular", 50.f);
    text->ambient = number(n, "ambient", 30.f);
    text->envReflection = attr(n, "envReflection") == "true";
    text->frontColorHex = attr(n, "frontColor");
    text->bevelColorHex = attr(n, "bevelColor");
    text->sideColorHex = attr(n, "sideColor");
    text->rotX = number(n, "rotX", 0.f);
    text->rotY = number(n, "rotY", 0.f);
    text->rotZ = number(n, "rotZ", 0.f);
    text->posZ = number(n, "posZ", 0.f);
    text->enabled = attr(n, "enabled") != "false";
    auto parseCombineMode = [](const std::string& m) {
        if (m == "Add") return 1;
        if (m == "Subtract") return 2;
        if (m == "Min") return 3;
        if (m == "Max") return 4;
        return 0;
    };
    auto fromAttribute = [](const char* value) {
        Anim anim;
        if (!value) return anim;
        XmlNode node;
        node.attrs.emplace_back("value", value);
        return ParseAnimNode(&node);
    };
    for (const auto& child : n.children) {
        if (child->name != "textAnimator" && child->name != "animator") continue;
        TextAnimatorData a;
        auto nodeStr = [](const XmlNode* node, const char* key, const char* fallback) -> std::string {
            if (!node) return fallback;
            if (const XmlNode* sub = node->child(key)) {
                if (const char* v = sub->attr("value")) return v;
            }
            return attr(*node, key, fallback);
        };
        auto nodeNum = [](const XmlNode* node, const char* key, float fallback) -> float {
            if (!node) return fallback;
            if (const XmlNode* sub = node->child(key)) {
                if (const char* v = sub->attr("value")) return strtof(v, nullptr);
            }
            return number(*node, key, fallback);
        };
        auto parseRangeNode = [&](const XmlNode* node) {
            RangeSelectorData r;
            const std::string bo = nodeStr(node, "basedOn", "Characters");
            if (bo == "Words") r.basedOn = 1;
            else if (bo == "Lines") r.basedOn = 2;
            else if (bo == "CharactersExcludingSpaces") r.basedOn = 3;
            else r.basedOn = 0;
            const std::string sh = nodeStr(node, "shape", "Square");
            if (sh == "RampUp") r.shape = 1;
            else if (sh == "RampDown") r.shape = 2;
            else if (sh == "Triangle") r.shape = 3;
            else if (sh == "Round") r.shape = 4;
            else if (sh == "Smooth") r.shape = 5;
            else r.shape = 0;
            if (node) {
                r.combineMode = parseCombineMode(nodeStr(node, "mode", "Intersect"));
                r.easeHigh = nodeNum(node, "easeHigh", 0);
                r.easeLow = nodeNum(node, "easeLow", 0);
                r.randomizeOrder = nodeStr(node, "randomizeOrder", "false") == "true";
                r.randomSeed = (int)nodeNum(node, "randomSeed", 0);
            }
            auto rangeLeaf = [&](const char* key) {
                if (const XmlNode* sub = node ? node->child(key) : nullptr) return ParseAnimNode(sub);
                return node ? fromAttribute(node->attr(key)) : Anim{};
            };
            r.start = rangeLeaf("start");
            r.end = rangeLeaf("end");
            r.offset = rangeLeaf("offset");
            return r;
        };
        for (const auto& sub : child->children) {
            if (sub->name == "rangeSelector") {
                a.rangeSelectors.push_back(parseRangeNode(sub.get()));
            } else if (sub->name == "wigglySelector") {
                WigglySelectorData w;
                w.combineMode = parseCombineMode(attr(*sub, "mode", "Intersect"));
                w.lockDimensions = attr(*sub, "lockDimensions") == "true";
                w.randomSeed = (int)number(*sub, "randomSeed", 0);
                auto wigglyLeaf = [&](const char* key) {
                    if (const XmlNode* leaf = sub->child(key)) return ParseAnimNode(leaf);
                    return fromAttribute(sub->attr(key));
                };
                w.maxAmount = wigglyLeaf("maxAmount");
                w.minAmount = wigglyLeaf("minAmount");
                w.wigglesPerSecond = wigglyLeaf("wigglesPerSecond");
                w.correlation = wigglyLeaf("correlation");
                w.temporalPhase = wigglyLeaf("temporalPhase");
                w.spatialPhase = wigglyLeaf("spatialPhase");
                a.wigglySelectors.push_back(std::move(w));
            }
        }
        if (a.rangeSelectors.empty()) a.rangeSelectors.push_back(parseRangeNode(child.get()));
        const RangeSelectorData& primary = a.rangeSelectors.front();
        a.start = primary.start;
        a.end = primary.end;
        a.offset = primary.offset;
        a.basedOn = primary.basedOn;
        a.shape = primary.shape;
        a.easeHigh = primary.easeHigh;
        a.easeLow = primary.easeLow;
        a.randomizeOrder = primary.randomizeOrder;
        a.randomSeed = primary.randomSeed;
        const XmlNode* rs = child->child("rangeSelector");
        auto own = [&](const char* key) {
            if (const XmlNode* node = child->child(key)) return ParseAnimNode(node);
            return rs ? fromAttribute(rs->attr(key)) : Anim{};
        };
        auto ownStr = [&](const char* key) -> std::string {
            if (const XmlNode* node = child->child(key)) {
                if (const char* v = node->attr("value")) return v;
            }
            if (const char* v = child->attr(key)) return v;
            return "";
        };
        auto color = [&](const char* key) {
            if (const XmlNode* node = child->child(key)) return ParseAnimNode(node);
            const char* value = rs ? rs->attr(key) : nullptr;
            if (!value) return Anim{};
            std::string text = value;
            if (text.size() > 1 && text[0] == '#') {
                uint32_t argb = (uint32_t)strtoul(text.c_str() + 1, nullptr, 16);
                if (text.size() <= 7) argb |= 0xFF000000u;
                char buffer[16];
                std::snprintf(buffer, sizeof buffer, "#%08x", argb);
                text = buffer;
            }
            return fromAttribute(text.c_str());
        };
        a.anchorPoint = own("anchorPoint");
        a.position = own("position");
        a.scale = own("scale");
        a.skew = own("skew");
        a.skewAxis = own("skewAxis");
        a.rotation = own("rotation");
        a.opacity = own("opacity");
        a.fillColor = color("fillColor");
        a.colorAmount = own("colorAmount");
        a.strokeColor = color("strokeColor");
        a.strokeWidth = own("strokeWidth");
        a.tracking = own("trackingAmount");
        a.characterOffset = own("characterOffset");
        a.blurX = own("blurX");
        a.blurY = own("blurY");
        a.flickerAmount = own("flickerAmount");
        a.flickerSpeed = own("flickerSpeed");
        a.characterValue = own("characterValue");
        a.characterRange = ownStr("characterRange") == "PreserveCaseAndDigits" ? 1 : 0;
        const std::string alignStr = ownStr("characterAlignment");
        if (alignStr == "Left") a.characterAlignment = 1;
        else if (alignStr == "Right") a.characterAlignment = 2;
        else if (alignStr == "Bottom") a.characterAlignment = 3;
        else if (alignStr == "Top") a.characterAlignment = 4;
        else a.characterAlignment = 0;
        text->textAnimators.push_back(std::move(a));
    }
    return text;
}
namespace {
bool OnPathBounds(const Layer& layer, float t, SkRect* bounds);
}
SkPath TextPath(const Layer& layer, float t) {
    auto& text = *layer.text;
    layout(text);
    SkRect placed;
    if (OnPathBounds(layer, t, &placed)) return SkPath::Rect(placed);
    return SkPath::Rect(SkRect::MakeXYWH(-text.width / 2, -text.height / 2, text.width, text.height));
}
namespace {
float Run(const TextLayout& text, const TextLine& line, Paragraph& p) {
    if (line.rtl || !(text.letterSpacing < 0)) return p.getMaxIntrinsicWidth();
    float run = 0;
    bool drawn = false;
    p.visit([&](int, const Paragraph::VisitorInfo* info) {
        if (!info) return;
        run += info->advanceX;
        drawn = drawn || info->count > 0;
    });
    return drawn ? run - text.letterSpacing * text.size / 2 : 0;
}
float LineX(const TextLayout& text, const TextLine& line, Paragraph& p) {
    float x = -text.width / 2;
    const float run = Run(text, line, p);
    if (text.align == "center") x += (text.width - (text.androidLayout ? (float)((int)run & ~1) : run)) / 2;
    else if (text.align == "right") x += text.width - run;
    return line.split && line.rtl ? x + run - p.getLongestLine() : x;
}
float Baseline(const TextLayout& text, Paragraph& p) {
    return text.pixel ? std::floor(p.getAlphabeticBaseline() + 0.5f) : p.getAlphabeticBaseline();
}
template <typename F> void EachParagraph(const TextLayout& text, F&& at) {
    for (const auto& line : text.lines) at(*line.paragraph, LineX(text, line, *line.paragraph), line.baseline - text.height / 2 - Baseline(text, *line.paragraph));
}
template <typename F> void EachGlyph(const TextLayout& text, F&& at) {
    EachParagraph(text, [&](Paragraph& paragraph, float x, float y) {
        paragraph.visit([&](int, const Paragraph::VisitorInfo* info) {
            if (!info) return;
            for (int i = 0; i < info->count; i++) {
                at(info->font, info->glyphs[i], x + info->origin.fX + info->positions[i].fX, y + info->origin.fY + info->positions[i].fY);
            }
        });
    });
}
bool Colored(const SkFont& font) {
    SkTypeface* face = font.getTypeface();
    if (!face) return false;
    thread_local std::map<SkTypefaceID, bool> known;
    if (known.size() > 512) known.clear();
    auto [entry, fresh] = known.try_emplace(face->uniqueID(), false);
    if (fresh) {
        for (const char* tag : {"COLR", "CBDT", "sbix", "SVG "}) {
            entry->second = entry->second || face->getTableSize(SkSetFourByteTag(tag[0], tag[1], tag[2], tag[3])) > 0;
        }
    }
    return entry->second;
}
void DrawRuns(SkCanvas* canvas, TextLayout& text, bool colored, const SkPaint& paint) {
    EachParagraph(text, [&](Paragraph& paragraph, float x, float y) {
        paragraph.visit([&](int, const Paragraph::VisitorInfo* info) {
            if (!info || Colored(info->font) != colored) return;
            SkFont font = info->font;
            font.setBaselineSnap(false);
            canvas->drawGlyphs({info->glyphs, (size_t)info->count}, {info->positions, (size_t)info->count},
                               {x + info->origin.fX, y + info->origin.fY}, font, paint);
        });
    });
}
const SkRect& InkBounds(TextLayout& text) {
    if (text.inked) return text.ink;
    text.inked = true;
    text.ink = SkRect::MakeXYWH(-text.width / 2, -text.height / 2, text.width, text.height);
    EachGlyph(text, [&](const SkFont& font, SkGlyphID glyph, float x, float y) {
        SkRect bounds;
        font.getBounds({&glyph, 1}, {&bounds, 1}, nullptr);
        text.ink.join(bounds.makeOffset(x, y));
    });
    return text.ink;
}
}
namespace {
const char* const kTextIds[] = {"absent.textprogress", "absent.texttransform", "absent.texttransformpro", "absent.textrandomizer", "absent.countupdown",
                                "absent.timecode", "absent.textpath", "absent.textshake", "absent.textblips", "absent.fontweight", "absent.textspacing",
                                "absent.textexplosion", "absent.ransomnote"};

struct Piece {
    Paragraph* paragraph;
    float x, y;
    int base, line;
};

struct Glyph {
    SkFont font;
    SkGlyphID id;
    SkPoint at;
    SkRect bounds;
    int offset, line;
    SkMatrix matrix = SkMatrix::I();
    float alpha = 1, blur = 0;
    float blurX = 0, blurY = 0;
    SkColor4f tint = {0, 0, 0, 0};
    SkColor4f stroke = {0, 0, 0, 0};
    float strokeWidth = 0;
    float advance = 0;
    SkPath piece;
    int part = -1;
    uint32_t character = 0;
    int characterShift = 0;
    SkVector trail = {0, 0};
    int trailCopies = 0;
    float rgbSplit = 0;
    int cursorMode = 0;
    bool hasRansomTile = false;
    bool ransomHasTape = false;
    bool ransomOverrideFg = false;
    SkPath ransomTilePath;
    SkPath ransomTapePath;
    SkMatrix ransomTileMatrix = SkMatrix::I();
    SkColor4f ransomTileBg = {1, 1, 1, 1};
    SkColor4f ransomTileFg = {0, 0, 0, 1};
    float ransomBorderWidth = 0;
    float ransomShadow = 0;
    float ransomPaperGrain = 0;
    uint64_t ransomSeed = 0;
};

int Choice(const LayerEffect& e, const char* name, float t, int fallback, int last) {
    return std::clamp((int)std::lround(e.value(name, t, (float)fallback)), 0, last);
}

uint64_t Seed(const Layer& l, const LayerEffect& e, float t) {
    return textanim::Mix((uint64_t)l.id ^ textanim::Mix((uint64_t)std::llround((double)e.value("seed", t, 1) * 1000)));
}

std::string Shown(const Layer& l, float t, int fps, std::string text, bool* tabular) {
    const double begin = textanim::FrameMs(l.startTime, fps);
    const double now = textanim::FrameMs(l.startTime + (double)t * std::max(0, l.endTime - l.startTime), fps);
    const double local = (now - (std::floor(begin) == l.startTime ? begin : l.startTime)) / 1000.0;
    for (const LayerEffect& e : l.effects) {
        if (e.hidden) continue;
        if (e.id == "absent.countupdown") {
            text = textanim::CountNumbers(text, e.value("add", t, 0), e.value("multiply", t, 1), Choice(e, "decimals", t, 0, 4) - 1,
                                          Choice(e, "separator", t, 0, 3));
            *tabular = true;
        } else if (e.id == "absent.timecode") {
            const double clock = Choice(e, "source", t, 0, 1) == 1 ? now / 1000.0 : local;
            text = textanim::FormatTimecode(clock * e.value("speed", t, 1) + e.value("offset", t, 0), fps, Choice(e, "format", t, 0, 6));
            *tabular = true;
        } else if (e.id == "absent.textprogress" && e.value("style", t, 0) >= 0.5f) {
            const std::vector<uint32_t> points = textanim::CodePoints(text);
            const int n = (int)points.size();
            const int from = std::clamp((int)std::lround(e.value("start", t, 0) * n), 0, n);
            const int to = std::clamp((int)std::lround(e.value("progress", t, 1) * n), from, n);
            std::string kept;
            for (int i = from; i < to; i++) kept += textanim::Utf8(points[i]);
            text = kept;
        } else if (e.id == "absent.textrandomizer") {
            const Property* custom = e.prop("characters");
            const int64_t tick = (int64_t)std::floor(local * std::max(0.0f, e.value("speed", t, 12)) + 1e-6);
            const float evolution = e.value("evolution", t, 0);
            const uint64_t seed = Seed(l, e, t) ^ (evolution == 0 ? 0 : textanim::Mix(std::bit_cast<uint32_t>(evolution)));
            text = textanim::Scramble(text, std::clamp(e.value("progress", t, 0), 0.0f, 1.0f), Choice(e, "direction", t, 0, 3),
                                      seed, tick, Choice(e, "charset", t, 0, 6), custom ? custom->text : "",
                                      e.value("keepSpaces", t, 1) >= 0.5f, std::clamp(e.value("amount", t, 1), 0.0f, 1.0f),
                                      e.value("start", t, 0), e.value("end", t, 1));
        }
    }
    return text;
}

Paragraph* Laid(TextLayout& text, int index, const std::string& content, bool tabular) {
    if (!tabular && content == text.lines[index].content) return text.lines[index].paragraph.get();
    auto& slot = text.shown[std::to_string(index) + (tabular ? "t" : "p") + content];
    if (!slot) slot = paragraph(text, content, text.lines[index].rtl, text.lines[index].wordSpacing, true, tabular);
    return slot.get();
}

std::vector<Piece> Pieces(TextLayout& text, const Layer& l, float t, int fps, std::string* shown) {
    if (text.shown.size() > 16 + 2 * text.lines.size()) text.shown.clear();
    std::string all;
    for (size_t i = 0; i < text.lines.size(); i++) all += (i ? "\n" : "") + text.lines[i].content;
    bool tabular = false;
    *shown = Shown(l, t, fps, all, &tabular);
    std::vector<Piece> pieces;
    size_t base = 0;
    for (size_t i = 0; i < text.lines.size() && base <= shown->size(); i++) {
        const size_t end = std::min(shown->find('\n', base), shown->size());
        Paragraph* p = Laid(text, (int)i, shown->substr(base, end - base), tabular);
        pieces.push_back({p, LineX(text, text.lines[i], *p), text.lines[i].baseline - text.height / 2 - Baseline(text, *p), (int)base, (int)i});
        base = end + 1;
    }
    return pieces;
}

std::vector<Glyph> Collect(const std::vector<Piece>& pieces) {
    std::vector<Glyph> glyphs;
    for (const Piece& piece : pieces) {
        piece.paragraph->visit([&](int line, const Paragraph::VisitorInfo* info) {
            if (!info) return;
            std::vector<SkRect> bounds(info->count);
            std::vector<SkScalar> widths(info->count);
            info->font.getBounds({info->glyphs, (size_t)info->count}, bounds, nullptr);
            info->font.getWidths({info->glyphs, (size_t)info->count}, widths);
            for (int i = 0; i < info->count; i++) {
                const SkPoint at = {piece.x + info->origin.fX + info->positions[i].fX, piece.y + info->origin.fY + info->positions[i].fY};
                glyphs.push_back({info->font, info->glyphs[i], at, bounds[i].makeOffset(at.fX, at.fY), piece.base + (int)info->utf8Starts[i],
                                  piece.line >= 0 ? piece.line : line});
                glyphs.back().advance = widths[i];
                glyphs.back().font.setBaselineSnap(false);
                glyphs.back().font.setSubpixel(true);
            }
        });
    }
    return glyphs;
}

std::vector<int> Units(const std::vector<Glyph>& glyphs, const textanim::Segments& seg, int kind, bool letters, int* count,
                       bool includeSpaces = true) {
    std::vector<int> unit(glyphs.size(), -1);
    const bool cut = kind == 3 && std::any_of(glyphs.begin(), glyphs.end(), [](const Glyph& g) { return g.part >= 0; });
    int next = 0, last = -1;
    for (size_t i = 0; i < glyphs.size(); i++) {
        const int o = glyphs[i].offset;
        if (kind == 2) unit[i] = glyphs[i].line;
        else if (cut && glyphs[i].part >= 0) {
            unit[i] = next++;
            last = -1;
        } else if (o >= 0 && o < (int)seg.character.size()) {
            unit[i] = kind == 1 || (letters && seg.word[o] < 0) ? seg.word[o] : seg.character[o];
            if (cut && unit[i] >= 0) {
                if (unit[i] != last) next++;
                last = unit[i];
                unit[i] = next - 1;
            }
        }
        if (!includeSpaces && textanim::Space(glyphs[i].character)) unit[i] = -1;
    }
    std::vector<int> ids(unit);
    std::sort(ids.begin(), ids.end());
    ids.erase(std::unique(ids.begin(), ids.end()), ids.end());
    if (!ids.empty() && ids.front() < 0) ids.erase(ids.begin());
    for (int& u : unit) u = u < 0 ? -1 : (int)(std::lower_bound(ids.begin(), ids.end(), u) - ids.begin());
    *count = (int)ids.size();
    return unit;
}

struct Look {
    SkVector move = {0, 0};
    float scale = 1, verticalStretch = 1, rotation = 0, alpha = 1, blur = 0;
    SkColor4f tint = {0, 0, 0, 0};
};

Look Progress(const LayerEffect& e, float t, float v) {
    Look k;
    const float eased = 1 - std::pow(1 - v, 3.0f), distance = e.value("distance", t, 40), back = v - 1;
    k.alpha = v;
    switch (Choice(e, "appearance", t, 1, 8)) {
        case 0: k.alpha = v > 0 ? 1 : 0; break;
        case 2: k.move.fY = distance * (1 - eased); break;
        case 3: k.move.fY = -distance * (1 - eased); break;
        case 4: k.move.fX = distance * (1 - eased); break;
        case 5: k.move.fX = -distance * (1 - eased); break;
        case 6: k.scale = 1 + 2.70158f * back * back * back + 1.70158f * back * back; k.alpha = std::min(1.0f, v * 4); break;
        case 7: k.scale = 2 - eased; break;
        case 8: k.blur = (1 - v) * std::max(distance, 0.0f) * 0.25f; break;
    }
    return k;
}

const int kCurveShapes[6] = {0, 5, 3, 1, 2, 4};

Look Transform(const LayerEffect& e, float t, float w) {
    w += (w * w * (3 - 2 * w) - w) * std::clamp(e.value("smoothness", t, 0), 0.0f, 1.0f);
    Look k;
    if (const Property* p = e.prop("position")) k.move = {p->anim.get(0, t, 0) * w, p->anim.get(1, t, 0) * w};
    k.scale = 1 + e.value("scaleBy", t, 0) * w;
    k.verticalStretch = std::max(0.0f, 1 + e.value("stretch", t, 0) * w);
    k.rotation = e.value("rotation", t, 0) * w;
    k.alpha = 1 + std::clamp(e.value("alpha", t, 0), -1.0f, 0.0f) * w;
    if (const Property* p = e.prop("tint")) {
        k.tint = {p->anim.get(1, t, 1), p->anim.get(2, t, 1), p->anim.get(3, t, 1), std::clamp(p->anim.get(0, t, 0) * w, 0.0f, 1.0f)};
    }
    return k;
}

float AlightWeight(const LayerEffect& e, float t, int shape, int rank, int count) {
    const float overlap = std::max(0.0f, e.value("overlap", t, 0)), span = 1 + overlap, total = count + 1 + 2 * overlap;
    const float phase = e.value("offset", t, 0);
    const float from = total * (e.value("start", t, 0) - phase), to = total * (e.value("end", t, 1) - phase) - span;
    float w = 0;
    if (shape == textanim::kSquare) {
        w = std::min(std::clamp((to - rank) / span, 0.0f, 1.0f), std::clamp((rank + span - from) / span, 0.0f, 1.0f));
    } else {
        const float middle = (from + to) / 2 - span, half = (to - from + span) / 2;
        const float d = half > 1e-6f ? (rank - middle) / half : (rank == middle ? 0.0f : 2.0f);
        if (shape == textanim::kTriangle) w = std::max(0.0f, 1 - std::fabs(d));
        else if (shape == textanim::kSmooth) w = std::exp(-4.9348022f * d * d);
        else if (shape == textanim::kRound) w = std::fabs(d) < 1 ? std::sqrt(1 - d * d) : 0;
        else w = std::clamp(shape == textanim::kRampUp ? (d + 1) / 2 : (1 - d) / 2, 0.0f, 1.0f);
    }
    const float in = std::clamp(e.value("easeIn", t, 0), -1.0f, 1.0f), out = std::clamp(e.value("easeOut", t, 0), -1.0f, 1.0f);
    if (e.value("style", t, 0) >= 0.5f) return 1 - std::pow(1 - std::pow(w, std::pow(1.6f, 1 + in)), std::exp2(out));
    w = std::pow(w, 1 + 0.8f * in);
    return 1 - std::pow(1 - w, 1 + 0.8f * out);
}

SkColor4f Blend(SkColor4f under, SkColor4f over) {
    const float a = 1 - (1 - under.fA) * (1 - over.fA);
    if (!(a > 0)) return under;
    const float u = under.fA * (1 - over.fA) / a, o = over.fA / a;
    return {under.fR * u + over.fR * o, under.fG * u + over.fG * o, under.fB * u + over.fB * o, a};
}

void Type(const LayerEffect& e, float t, float seconds, const std::string& shown, const textanim::Segments& seg, std::vector<Glyph>* glyphs) {
    if (e.value("reveal", t, 1) < 0.5f) return;
    const std::vector<float> at = textanim::TypeTimes(shown, e.value("speed", 0, 30), e.value("pause", 0, 0.25f));
    const float now = seconds - e.value("delay", 0, 0) + 1e-4f;
    for (Glyph& g : *glyphs) {
        const int c = g.offset >= 0 && g.offset < (int)seg.character.size() ? seg.character[g.offset] : -1;
        if (c >= 0 && c < (int)at.size() && at[c] > now) g.alpha = 0;
    }
}

namespace ransom {

float Hash01(uint64_t h) {
    return static_cast<float>(h & 0xFFFFu) * (1.0f / 65535.0f);
}

float HashSigned(uint64_t h) {
    return Hash01(h) * 2.0f - 1.0f;
}

SkColor4f FromHex(uint32_t rgb) {
    return {
        static_cast<float>((rgb >> 16) & 0xFFu) * (1.0f / 255.0f),
        static_cast<float>((rgb >> 8) & 0xFFu) * (1.0f / 255.0f),
        static_cast<float>(rgb & 0xFFu) * (1.0f / 255.0f),
        1.0f,
    };
}

struct PalettePair {
    uint32_t bg;
    uint32_t fg;
};

constexpr std::array<std::array<PalettePair, 6>, 6> kPalettes = {{
    // 0: Newspaper
    {{{0xF3EAD3, 0x161412}, {0xE6DFCC, 0x1A1816}, {0x1B1B1B, 0xF5EFE0}, {0xD8CFC0, 0x111111}, {0xC83E2B, 0xFFFDF8}, {0xF4C430, 0x151515}}},
    // 1: Punk Zine
    {{{0xE63946, 0xFFFFFF}, {0xFFBE0B, 0x121212}, {0xFF007F, 0xFFFFFF}, {0x111111, 0xF7F7F7}, {0xF5F3EE, 0x141414}, {0x3A86FF, 0xFFFFFF}}},
    // 2: Vintage Crime
    {{{0xE7D8B9, 0x1F1A14}, {0x8C2D19, 0xFAF3E3}, {0x2B2823, 0xE8DEC8}, {0xC89F65, 0x191510}, {0xD9C8A9, 0x261E18}, {0x4A433B, 0xF5ECD8}}},
    // 3: Dark Phonk
    {{{0x121016, 0xF2F2F5}, {0x6A00F4, 0xFFFFFF}, {0xD90429, 0xFFFFFF}, {0x242038, 0xEAE6FF}, {0x1D1D1F, 0xFF2E63}, {0xEAEAEA, 0x111115}}},
    // 4: Neon Cutout
    {{{0x00F5D4, 0x0B0F14}, {0xFF2A85, 0xFFFFFF}, {0xFEE440, 0x111111}, {0x9B5DE5, 0xFFFFFF}, {0x00BBF9, 0x071018}, {0x111118, 0x00F5D4}}},
    // 5: Monochrome
    {{{0xF5F5F5, 0x111111}, {0x161616, 0xF4F4F4}, {0xCFCFCF, 0x141414}, {0x333333, 0xFAFAFA}, {0xE4E4E4, 0x181818}, {0x0A0A0A, 0xFFFFFF}}},
}};

SkPath BuildCutoutPath(const SkRect& box, int shapeMode, float tornAmount, uint64_t seed) {
    SkPathBuilder pb;
    const float w = box.width();
    const float h = box.height();
    const float l = box.left(), t = box.top(), r = box.right(), b = box.bottom();

    int mode = shapeMode;
    if (mode == 2) {
        mode = static_cast<int>(seed % 4u); // Mixed Shapes: 0=torn, 1=trapezoid, 2=pill, 3=angled strip
    }

    if (mode == 2 && shapeMode == 2) {
        // Rounded pill badge
        const float rad = std::min(w, h) * 0.38f;
        pb.addRRect(SkRRect::MakeRectXY(box, rad, rad));
        return pb.detach();
    }

    if (shapeMode == 1 || (shapeMode == 2 && mode == 1)) {
        // Irregular quadrilateral / clipped trapezoid
        const float j = shapeMode == 1 ? 1.8f : std::min(w, h) * 0.14f;
        pb.moveTo(l + HashSigned(textanim::Mix(seed ^ 1u)) * j, t + HashSigned(textanim::Mix(seed ^ 2u)) * j);
        pb.lineTo(r + HashSigned(textanim::Mix(seed ^ 3u)) * j, t + HashSigned(textanim::Mix(seed ^ 4u)) * j);
        pb.lineTo(r + HashSigned(textanim::Mix(seed ^ 5u)) * j, b + HashSigned(textanim::Mix(seed ^ 6u)) * j);
        pb.lineTo(l + HashSigned(textanim::Mix(seed ^ 7u)) * j, b + HashSigned(textanim::Mix(seed ^ 8u)) * j);
        pb.close();
        return pb.detach();
    }

    // Torn Paper (0) or Tape Strip (3) or Angled Strip
    const bool isTape = (shapeMode == 3) || (shapeMode == 2 && mode == 3);
    const SkRect rect = isTape ? box.makeOutset(w * 0.16f, -std::min(h * 0.08f, 2.0f)) : box;
    const float rl = rect.left(), rt = rect.top(), rr = rect.right(), rb = rect.bottom();
    const float amp = isTape ? std::max(2.0f, tornAmount * 4.5f) : (tornAmount * 5.2f);
    const int segX = std::clamp(static_cast<int>(rect.width() / 7.0f), 4, 14);
    const int segY = std::clamp(static_cast<int>(rect.height() / 7.0f), 4, 14);

    uint64_t k = 11u;
    pb.moveTo(rl, rt);
    // Top edge
    for (int i = 1; i < segX; i++) {
        const float fx = static_cast<float>(i) / static_cast<float>(segX);
        const float dy = isTape ? HashSigned(textanim::Mix(seed ^ k++)) * (amp * 0.25f)
                                : HashSigned(textanim::Mix(seed ^ k++)) * amp;
        pb.lineTo(rl + (rr - rl) * fx, rt + dy);
    }
    pb.lineTo(rr, rt);
    // Right edge (serrated for tape/torn)
    for (int i = 1; i < segY; i++) {
        const float fy = static_cast<float>(i) / static_cast<float>(segY);
        const float dx = isTape ? ((i % 2 == 0 ? 1.0f : -1.0f) * amp * 0.9f)
                                : HashSigned(textanim::Mix(seed ^ k++)) * amp;
        pb.lineTo(rr + dx, rt + (rb - rt) * fy);
    }
    pb.lineTo(rr, rb);
    // Bottom edge
    for (int i = segX - 1; i >= 1; i--) {
        const float fx = static_cast<float>(i) / static_cast<float>(segX);
        const float dy = isTape ? HashSigned(textanim::Mix(seed ^ k++)) * (amp * 0.25f)
                                : HashSigned(textanim::Mix(seed ^ k++)) * amp;
        pb.lineTo(rl + (rr - rl) * fx, rb + dy);
    }
    pb.lineTo(rl, rb);
    // Left edge
    for (int i = segY - 1; i >= 1; i--) {
        const float fy = static_cast<float>(i) / static_cast<float>(segY);
        const float dx = isTape ? ((i % 2 == 0 ? -1.0f : 1.0f) * amp * 0.9f)
                                : HashSigned(textanim::Mix(seed ^ k++)) * amp;
        pb.lineTo(rl + dx, rt + (rb - rt) * fy);
    }
    pb.close();
    return pb.detach();
}

SkPath BuildCornerTapePath(const SkRect& box, uint64_t seed) {
    const bool rightCorner = (seed & 1u) != 0u;
    const float cx = rightCorner ? box.right() - 2.0f : box.left() + 2.0f;
    const float cy = box.top() + 2.0f;
    const float tw = std::clamp(box.width() * 0.42f, 14.0f, 34.0f);
    const float th = std::clamp(box.height() * 0.18f, 6.0f, 12.0f);
    const SkRect base = SkRect::MakeXYWH(cx - tw * 0.5f, cy - th * 0.5f, tw, th);
    SkPath raw = BuildCutoutPath(base, 3, 0.65f, seed ^ 0x517cc1b727220a95ULL);
    SkMatrix m = SkMatrix::RotateDeg(rightCorner ? 38.0f : -38.0f, {cx, cy});
    return raw.makeTransform(m);
}

} // namespace ransom

void ApplyRansomNote(const Layer& l,
                     const LayerEffect& e,
                     float t,
                     float seconds,
                     const textanim::Segments& seg,
                     std::vector<Glyph>* glyphs) {
    if (!glyphs || glyphs->empty()) return;

    const int component = Choice(e, "component", t, 0, 1); // 0=Letters, 1=Words
    const int paletteIdx = Choice(e, "palette", t, 0, 5);
    const int tileShape = Choice(e, "tileShape", t, 0, 3);
    const float stopMotionFps = std::clamp(e.value("stopMotionFps", t, 6.0f), 0.0f, 24.0f);
    const int animateMode = Choice(e, "animateMode", t, 0, 2);
    const float tiltAmount = std::clamp(e.value("tiltAmount", t, 11.0f), 0.0f, 35.0f);
    const float sizeJitter = std::clamp(e.value("sizeJitter", t, 18.0f), 0.0f, 50.0f) * 0.01f;
    const float posJitter = std::clamp(e.value("posJitter", t, 10.0f), 0.0f, 40.0f);
    const float tilePadding = std::clamp(e.value("tilePadding", t, 12.0f), 2.0f, 40.0f);
    const float spacing = std::clamp(e.value("spacing", t, 6.0f), -10.0f, 50.0f);
    const float tornEdges = std::clamp(e.value("tornEdges", t, 55.0f), 0.0f, 100.0f) * 0.01f;
    const float paperTexture = std::clamp(e.value("paperTexture", t, 45.0f), 0.0f, 100.0f) * 0.01f;
    const bool mixFonts = e.value("mixFonts", t, 1.0f) >= 0.5f;
    const bool randomCase = e.value("randomCase", t, 1.0f) >= 0.5f;
    const float borderStroke = std::clamp(e.value("borderStroke", t, 0.0f), 0.0f, 8.0f);
    const bool tapeOverlay = e.value("tapeOverlay", t, 0.0f) >= 0.5f;
    const float shadow = std::clamp(e.value("shadow", t, 55.0f), 0.0f, 100.0f) * 0.01f;
    const int revealMode = Choice(e, "revealMode", t, 0, 3);
    const int revealOrder = Choice(e, "revealOrder", t, 0, 2);
    const float revealProgress = std::clamp(e.value("revealProgress", t, 100.0f), 0.0f, 100.0f) * 0.01f;
    const uint64_t baseSeed = Seed(l, e, t);

    int count = 0;
    const std::vector<int> unit = Units(*glyphs, seg, component, true, &count);
    if (count <= 0) return;

    const int64_t stepIndex = (stopMotionFps > 0.05f)
        ? static_cast<int64_t>(std::floor(static_cast<double>(seconds) * static_cast<double>(stopMotionFps)))
        : 0;

    // 1. Typographic overrides (randomCase + mixFonts) BEFORE bounding box computation
    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        Glyph& g = (*glyphs)[i];
        if (g.bounds.isEmpty() || g.part >= 0) continue;

        const uint64_t hBase = textanim::Mix(baseSeed ^ (static_cast<uint64_t>(u) * 0x9e3779b97f4a7c15ULL));
        const uint64_t hStep = (stopMotionFps > 0.05f)
            ? textanim::Mix(hBase ^ (static_cast<uint64_t>(stepIndex) * 0xbf58476d1ce4e5b9ULL))
            : hBase;
        const uint64_t hTypo = (animateMode >= 2) ? hStep : hBase;

        if (randomCase && g.character >= 'A' && g.character <= 'z') {
            uint32_t ch = g.character;
            const bool wantUpper = ((hTypo >> 3) & 1u) != 0u;
            if (ch >= 'a' && ch <= 'z' && wantUpper) ch -= 32u;
            else if (ch >= 'A' && ch <= 'Z' && !wantUpper) ch += 32u;
            if (ch != g.character) {
                const SkGlyphID nid = g.font.unicharToGlyph(static_cast<SkUnichar>(ch));
                if (nid != 0) {
                    g.id = nid;
                    g.character = ch;
                    SkRect nb;
                    g.font.getBounds({&g.id, 1}, {&nb, 1}, nullptr);
                    if (!nb.isEmpty()) g.bounds = nb.makeOffset(g.at.fX, g.at.fY);
                }
            }
        }
        if (mixFonts) {
            const uint64_t fMix = (hTypo >> 7) & 3u;
            if (fMix == 1u) g.font.setEmbolden(true);
            else if (fMix == 2u) g.font.setSkewX(-0.22f);
            else if (fMix == 3u) {
                g.font.setEmbolden(true);
                g.font.setSkewX(-0.16f);
            }
        }
    }

    // 2. Measure per-unit bounding boxes & primary glyph index
    std::vector<SkRect> box(static_cast<size_t>(count), SkRect::MakeEmpty());
    std::vector<int> primaryGlyph(static_cast<size_t>(count), -1);
    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        const Glyph& g = (*glyphs)[i];
        if (!g.bounds.isEmpty()) {
            box[static_cast<size_t>(u)].join(g.bounds);
            if (primaryGlyph[static_cast<size_t>(u)] < 0) primaryGlyph[static_cast<size_t>(u)] = static_cast<int>(i);
        }
    }

    // 3. Reveal ordering
    std::vector<int> rank(static_cast<size_t>(count), 0);
    if (revealOrder == 1) {
        rank = textanim::ShuffledRanks(count, static_cast<float>(baseSeed % 997u));
    } else if (revealOrder == 2) {
        const float mid = (static_cast<float>(count) - 1.0f) * 0.5f;
        std::vector<std::pair<float, int>> order;
        order.reserve(static_cast<size_t>(count));
        for (int u = 0; u < count; u++) order.push_back({std::fabs(static_cast<float>(u) - mid), u});
        std::sort(order.begin(), order.end());
        for (int r = 0; r < count; r++) rank[static_cast<size_t>(order[static_cast<size_t>(r)].second)] = r;
    } else {
        for (int u = 0; u < count; u++) rank[static_cast<size_t>(u)] = u;
    }

    const auto& pal = ransom::kPalettes[static_cast<size_t>(paletteIdx)];
    std::vector<SkMatrix> unitMatrices(static_cast<size_t>(count), SkMatrix::I());
    std::vector<float> unitAlphas(static_cast<size_t>(count), 1.0f);

    for (int u = 0; u < count; u++) {
        const SkRect& ub = box[static_cast<size_t>(u)];
        const int pIdx = primaryGlyph[static_cast<size_t>(u)];
        if (ub.isEmpty() || pIdx < 0) continue;

        const uint64_t hBase = textanim::Mix(baseSeed ^ (static_cast<uint64_t>(u) * 0x9e3779b97f4a7c15ULL));
        const uint64_t hStep = (stopMotionFps > 0.05f)
            ? textanim::Mix(hBase ^ (static_cast<uint64_t>(stepIndex) * 0xbf58476d1ce4e5b9ULL))
            : hBase;
        const uint64_t hTransform = hStep;
        const uint64_t hColorShape = (animateMode >= 1) ? hStep : hBase;

        const float angle = ransom::HashSigned(textanim::Mix(hTransform ^ 0x11u)) * tiltAmount;
        const float scale = std::max(0.35f, 1.0f + ransom::HashSigned(textanim::Mix(hTransform ^ 0x22u)) * sizeJitter);
        const float jx = ransom::HashSigned(textanim::Mix(hTransform ^ 0x33u)) * (posJitter * 0.45f);
        const float jy = ransom::HashSigned(textanim::Mix(hTransform ^ 0x44u)) * posJitter;
        const float spaceShift = (static_cast<float>(u) - static_cast<float>(count - 1) * 0.5f) * spacing;

        // Reveal animation
        float rv = 1.0f;
        if (revealMode > 0) {
            const float span = 1.0f / std::max(1.0f, static_cast<float>(count));
            const float overlap = 0.65f;
            const float startAt = static_cast<float>(rank[static_cast<size_t>(u)]) * span * (1.0f - overlap);
            const float dur = std::max(0.15f, 1.0f - static_cast<float>(count - 1) * span * (1.0f - overlap));
            rv = std::clamp((revealProgress - startAt) / dur, 0.0f, 1.0f);
        }

        float rvScale = 1.0f;
        float rvAngle = 0.0f;
        float rvDx = 0.0f;
        float rvDy = 0.0f;
        float rvAlpha = 1.0f;
        float rvShadowExtra = 0.0f;

        if (revealMode == 1) { // Slap-In Stamp
            const float ease = 1.0f - std::pow(1.0f - rv, 3.0f);
            rvScale = 1.85f - 0.85f * ease;
            rvAngle = (1.0f - ease) * 14.0f * (u % 2 == 0 ? 1.0f : -1.0f);
            rvAlpha = std::clamp(rv * 4.0f, 0.0f, 1.0f);
            rvShadowExtra = (1.0f - ease) * 0.55f;
        } else if (revealMode == 2) { // Pop-In
            const float s = rv <= 0.0f ? 0.0f : (rv >= 1.0f ? 1.0f : (1.0f + std::sin(rv * 3.1415926f) * 0.22f) * rv);
            rvScale = std::max(0.001f, s);
            rvAlpha = std::clamp(rv * 5.0f, 0.0f, 1.0f);
        } else if (revealMode == 3) { // Slide Cutout
            const float ease = 1.0f - std::pow(1.0f - rv, 3.0f);
            const float rad = SkDegreesToRadians(angle);
            rvDx = -std::cos(rad) * 48.0f * (1.0f - ease);
            rvDy = -std::sin(rad) * 48.0f * (1.0f - ease);
            rvAlpha = rv;
        }

        const SkPoint center = ub.center();
        SkMatrix m = SkMatrix::Translate(-center.fX, -center.fY);
        m.postScale(scale * rvScale, scale * rvScale);
        m.postRotate(angle + rvAngle);
        m.postTranslate(center.fX + spaceShift + jx + rvDx, center.fY + jy + rvDy);

        unitMatrices[static_cast<size_t>(u)] = m;
        unitAlphas[static_cast<size_t>(u)] = rvAlpha;

        const ransom::PalettePair& pair = pal[static_cast<size_t>(hColorShape % 6u)];
        const SkRect padded = ub.makeOutset(tilePadding, tilePadding * 0.85f);

        Glyph& primary = (*glyphs)[static_cast<size_t>(pIdx)];
        primary.hasRansomTile = true;
        primary.ransomTilePath = ransom::BuildCutoutPath(padded, tileShape, tornEdges, hColorShape);
        primary.ransomHasTape = tapeOverlay && ((hColorShape % 10u) < 4u);
        if (primary.ransomHasTape) {
            primary.ransomTapePath = ransom::BuildCornerTapePath(padded, hColorShape);
        }
        primary.ransomTileMatrix = m;
        primary.ransomTileBg = ransom::FromHex(pair.bg);
        primary.ransomTileFg = ransom::FromHex(pair.fg);
        primary.ransomBorderWidth = borderStroke;
        primary.ransomShadow = std::clamp(shadow + rvShadowExtra, 0.0f, 1.5f);
        primary.ransomPaperGrain = paperTexture;
        primary.ransomSeed = hColorShape;
    }

    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        Glyph& g = (*glyphs)[i];
        g.matrix.postConcat(unitMatrices[static_cast<size_t>(u)]);
        g.alpha *= unitAlphas[static_cast<size_t>(u)];
        g.ransomOverrideFg = true;
        const ransom::PalettePair& pair = pal[static_cast<size_t>(
            ((animateMode >= 1 && stopMotionFps > 0.05f)
                 ? textanim::Mix(textanim::Mix(baseSeed ^ (static_cast<uint64_t>(u) * 0x9e3779b97f4a7c15ULL)) ^
                                 (static_cast<uint64_t>(stepIndex) * 0xbf58476d1ce4e5b9ULL))
                 : textanim::Mix(baseSeed ^ (static_cast<uint64_t>(u) * 0x9e3779b97f4a7c15ULL))) % 6u)];
        g.ransomTileFg = ransom::FromHex(pair.fg);
    }
}

void Explode(const Layer& l, const LayerEffect& e, float t, float seconds, const textanim::Segments& seg, std::vector<Glyph>* glyphs);
void ApplyTextTransformPro(const Layer& l, const LayerEffect& e, float t, float seconds, const textanim::Segments& seg, std::vector<Glyph>* glyphs);

void Apply(const Layer& l, float t, float seconds, const std::string& shown, const textanim::Segments& seg, std::vector<Glyph>* glyphs) {
    const LayerEffect* blips = nullptr;
    for (const LayerEffect& e : l.effects) {
        if (!e.hidden && e.id == "absent.textblips") blips = &e;
    }
    for (const LayerEffect& e : l.effects) {
        if (&e == blips) {
            Type(e, t, seconds, shown, seg, glyphs);
            continue;
        }
        const bool progress = e.id == "absent.textprogress", shake = e.id == "absent.textshake", explode = e.id == "absent.textexplosion";
        const bool pro = e.id == "absent.texttransformpro", ransom = e.id == "absent.ransomnote";
        if (e.hidden || (!progress && !shake && !explode && !pro && !ransom && e.id != "absent.texttransform") || (progress && e.value("style", t, 0) >= 0.5f)) continue;
        if (ransom) {
            ApplyRansomNote(l, e, t, seconds, seg, glyphs);
            continue;
        }
        if (pro) {
            ApplyTextTransformPro(l, e, t, seconds, seg, glyphs);
            continue;
        }
        if (explode) {
            Explode(l, e, t, seconds, seg, glyphs);
            continue;
        }
        int count = 0, steps = 0;
        const bool alight = !progress && !shake && Choice(e, "version", t, 0, 1) == 1;
        const std::vector<int> unit = Units(*glyphs, seg, Choice(e, "unit", t, 0, 3), alight, &count);
        const int direction = progress ? Choice(e, "direction", t, 0, 3)
                                       : e.value("randomOrder", t, 0) >= 0.5f ? textanim::kRandom : textanim::kFromStart;
        std::vector<int> rank = textanim::Ranks(count, direction, Seed(l, e, t), &steps);
        if (alight && direction == textanim::kRandom) rank = textanim::ShuffledRanks(count, e.value("seed", t, 1));
        std::vector<SkRect> box(count, SkRect::MakeEmpty());
        std::vector<SkPoint> fallback(count);
        for (size_t i = 0; i < glyphs->size(); i++) {
            if (unit[i] < 0) continue;
            box[unit[i]].join((*glyphs)[i].bounds);
            fallback[unit[i]] = (*glyphs)[i].at;
        }
        const float amount = std::clamp(e.value("progress", t, 1), 0.0f, 1.0f), softness = e.value("softness", t, 0);
        const float start = e.value("start", t, 0), end = e.value("end", t, 1), offset = e.value("offset", t, 0);
        const int shape = kCurveShapes[Choice(e, "curve", t, 0, 5)], style = Choice(e, "style", t, 1, 4);
        const uint64_t seed = Seed(l, e, t);
        const float speed = e.value("speed", t, 24), cycles = e.value("cycles", t, 1), spread = e.value("spread", t, 30);
        const float size = e.value("amount", t, 4), turn = e.value("rotation", t, 0), letters = e.value("letters", t, 1), every = e.value("every", t, 0.6f);
        std::vector<Look> looks(count);
        std::vector<SkMatrix> matrices(count);
        for (int u = 0; u < count; u++) {
            if (shake) {
                const float w = textanim::RangeWeight(textanim::kSquare, u, count, start, end) *
                                (textanim::Picked(u, seed, seconds, letters, every) ? 1.0f : 0.0f);
                const textanim::Wiggle g = textanim::Shake(style, u, seed, seconds, speed, cycles, spread, size, style == 4 ? e.value("tilt", t, 15) : turn);
                looks[u].move = {g.x * w, g.y * w};
                looks[u].rotation = g.angle * w;
            } else {
                looks[u] = progress ? Progress(e, t, textanim::Reveal(amount, rank[u], steps, softness) *
                                                         (1 - textanim::Reveal(std::clamp(start, 0.0f, 1.0f), rank[u], steps, softness)))
                                    : Transform(e, t, alight ? AlightWeight(e, t, shape, rank[u], count)
                                                             : textanim::RangeWeight(shape, rank[u], count, start + offset, end + offset));
                if (alight && l.alight && e.value("style", t, 0) >= 0.5f) looks[u].alpha = std::sqrt(std::max(looks[u].alpha, 0.0f));
            }
            const SkPoint c = !progress && Choice(e, "anchorTo", t, 1, 1) == 0 ? SkPoint{0, 0}
                              : box[u].isEmpty() ? fallback[u] : box[u].center();
            matrices[u] = SkMatrix::Translate(-c.fX, -c.fY);
            matrices[u].postScale(looks[u].scale, looks[u].scale * looks[u].verticalStretch);
            matrices[u].postRotate(looks[u].rotation);
            matrices[u].postTranslate(c.fX + looks[u].move.fX, c.fY * looks[u].verticalStretch + looks[u].move.fY);
        }
        for (size_t i = 0; i < glyphs->size(); i++) {
            if (unit[i] < 0) continue;
            Glyph& g = (*glyphs)[i];
            const Look& k = looks[unit[i]];
            g.matrix.postConcat(matrices[unit[i]]);
            g.alpha *= k.alpha;
            g.blur = std::max(g.blur, k.blur);
            if (k.tint.fA > 0) g.tint = Blend(g.tint, k.tint);
        }
    }
}

const LayerEffect* PathEffect(const Layer& l) {
    const LayerEffect* found = nullptr;
    for (const LayerEffect& e : l.effects) {
        if (!e.hidden && e.id == "absent.textpath") found = &e;
    }
    return found;
}

SkPoint PointOf(const LayerEffect& e, const char* name, float t, SkPoint fallback) {
    const Property* p = e.prop(name);
    return p ? SkPoint{p->anim.get(0, t, fallback.fX), p->anim.get(1, t, fallback.fY)} : fallback;
}

thread_local int gGuideDepth = 0;

SkPath Guide(const Layer& l, const LayerEffect& e, float t) {
    const int shape = Choice(e, "shape", t, 0, 2);
    if (shape == 2) {
        SkPath below;
        if (gGuideDepth > 3) return below;
        gGuideDepth++;
        const bool found = TextGuideBelow(l, t, &below);
        gGuideDepth--;
        return found ? below : SkPath();
    }
    SkPathBuilder b;
    if (shape == 1) {
        const SkPoint c = PointOf(e, "center", t, {0, 0});
        const float r = std::fabs(e.value("radius", t, 220));
        if (!(r > 0) || !std::isfinite(r) || !c.isFinite()) return {};
        const float w = SK_ScalarRoot2Over2;
        b.moveTo(c.fX, c.fY - r);
        b.conicTo({c.fX + r, c.fY - r}, {c.fX + r, c.fY}, w);
        b.conicTo({c.fX + r, c.fY + r}, {c.fX, c.fY + r}, w);
        b.conicTo({c.fX - r, c.fY + r}, {c.fX - r, c.fY}, w);
        b.conicTo({c.fX - r, c.fY - r}, {c.fX, c.fY - r}, w);
        b.close();
        return b.detach();
    }
    b.moveTo(PointOf(e, "start", t, {-300, 80}));
    b.cubicTo(PointOf(e, "control1", t, {-200, -120}), PointOf(e, "control2", t, {200, -120}), PointOf(e, "end", t, {300, 80}));
    return b.detach();
}

void OnPath(const Layer& l, float t, std::vector<Glyph>* glyphs) {
    const LayerEffect* e = PathEffect(l);
    if (!e || glyphs->empty()) return;
    const SkPath guide = Guide(l, *e, t);
    if (guide.isEmpty() || !guide.isFinite()) return;
    std::vector<sk_sp<SkContourMeasure>> parts;
    float length = 0;
    SkContourMeasureIter contours(guide, false, 4);
    while (sk_sp<SkContourMeasure> contour = contours.next()) {
        if (!(contour->length() > 0)) continue;
        length += contour->length();
        parts.push_back(std::move(contour));
    }
    if (parts.empty() || !std::isfinite(length)) return;
    const bool closed = parts.size() == 1 && parts[0]->isClosed();
    const bool reverse = e->value("reverse", t, 0) >= 0.5f, turn = e->value("rotate", t, 1) >= 0.5f;
    warp::Start top;
    if (closed) {
        constexpr int kSamples = 256;
        std::vector<float> xs(kSamples), ys(kSamples);
        for (int i = 0; i < kSamples; i++) {
            SkPoint p = {0, 0};
            if (!parts[0]->getPosTan(length * i / kSamples, &p, nullptr)) continue;
            xs[i] = p.fX;
            ys[i] = p.fY;
        }
        top = warp::TopStart(xs, ys, length);
    }
    const bool backward = closed ? top.flip != reverse : reverse;
    auto place = [&](float d, SkPoint* at, SkVector* tangent) {
        for (size_t i = 0; i < parts.size(); i++) {
            const float part = parts[i]->length();
            if (d <= part || i + 1 == parts.size()) return parts[i]->getPosTan(std::min(d, part), at, tangent);
            d -= part;
        }
        return false;
    };
    const int align = Choice(*e, "align", t, 1, 2);
    const float position = e->value("position", t, 0.5f) * length, shift = e->value("baseline", t, 0);
    struct Extent {
        float left = INFINITY, right = -INFINITY, base = 0;
        bool seen = false;
    };
    std::map<int, Extent> lines;
    std::map<std::pair<int, int>, Extent> clusters;
    for (const Glyph& g : *glyphs) {
        Extent& line = lines[g.line];
        if (!line.seen) line.base = g.at.fY;
        line.seen = true;
        line.left = std::min(line.left, g.at.fX);
        line.right = std::max(line.right, g.at.fX + g.advance);
        Extent& cluster = clusters[{g.line, g.offset}];
        cluster.left = std::min(cluster.left, g.at.fX);
        cluster.right = std::max(cluster.right, g.at.fX + g.advance);
    }
    const float first = lines.begin()->second.base + (std::isfinite(shift) ? shift : 0);
    for (Glyph& g : *glyphs) {
        const Extent& line = lines[g.line];
        const Extent& cluster = clusters[{g.line, g.offset}];
        const float mid = (cluster.left + cluster.right) / 2;
        const float along = position + mid - warp::Anchor(align, line.left, line.right);
        const warp::Spot spot = closed ? warp::Along(top.at + (backward ? length / 2 - along : along - length / 2), length, true)
                                       : warp::Along(along, length, false);
        SkPoint at;
        SkVector tangent;
        if (!place(closed || !reverse ? spot.at : length - spot.at, &at, &tangent)) continue;
        if (backward) tangent = -tangent;
        at += tangent * spot.beyond;
        if (!turn) tangent = {1, 0};
        const SkVector normal = {-tangent.fY, tangent.fX};
        g.matrix.postConcat(SkMatrix::MakeAll(tangent.fX, normal.fX, at.fX - tangent.fX * mid - normal.fX * first,
                                              tangent.fY, normal.fY, at.fY - tangent.fY * mid - normal.fY * first, 0, 0, 1));
    }
}

std::vector<int> WordBreaks(const std::string& text) {
    std::vector<int> out;
    const std::vector<uint32_t> points = textanim::CodePoints(text);
    if (std::none_of(points.begin(), points.end(), textanim::Spaceless)) return out;
    std::vector<SkUnicode::Position> found;
    const sk_sp<SkUnicode> unicode = SkUnicodes::ICU::Make();
    if (unicode && unicode->getUtf8Words(text.data(), (int)text.size(), "th", &found)) {
        for (const SkUnicode::Position p : found) out.push_back((int)p);
    }
    return out;
}

std::vector<SkPath> Contours(const SkPath& path) {
    struct Outline {
        SkPath path;
        SkRect box;
        float area;
    };
    std::vector<Outline> outlines;
    SkPathBuilder b;
    std::vector<SkPoint> points;
    const auto finish = [&] {
        SkPath made = b.detach();
        if (points.size() > 2) {
            float area = 0;
            for (size_t i = 0; i < points.size(); i++) area += points[i].cross(points[(i + 1) % points.size()]);
            outlines.push_back({made, made.getBounds(), area / 2});
        }
        points.clear();
    };
    SkPath::Iter it(path, false);
    SkPoint p[4];
    for (SkPath::Verb v; (v = it.next(p)) != SkPath::kDone_Verb;) {
        if (v == SkPath::kMove_Verb) {
            finish();
            b.moveTo(p[0]);
            points.push_back(p[0]);
        } else if (v == SkPath::kLine_Verb) {
            b.lineTo(p[1]);
            points.push_back(p[1]);
        } else if (v == SkPath::kQuad_Verb) {
            b.quadTo(p[1], p[2]);
            points.insert(points.end(), {p[1], p[2]});
        } else if (v == SkPath::kConic_Verb) {
            b.conicTo(p[1], p[2], it.conicWeight());
            points.insert(points.end(), {p[1], p[2]});
        } else if (v == SkPath::kCubic_Verb) {
            b.cubicTo(p[1], p[2], p[3]);
            points.insert(points.end(), {p[1], p[2], p[3]});
        } else if (v == SkPath::kClose_Verb) {
            b.close();
        }
    }
    finish();
    if (outlines.empty()) return {};
    const float outer = std::max_element(outlines.begin(), outlines.end(), [](const Outline& a, const Outline& c) { return std::fabs(a.area) < std::fabs(c.area); })->area;
    std::vector<SkPath> pieces;
    std::vector<int> index(outlines.size(), -1);
    for (size_t i = 0; i < outlines.size(); i++) {
        if ((outlines[i].area > 0) != (outer > 0)) continue;
        index[i] = (int)pieces.size();
        pieces.push_back(outlines[i].path);
    }
    for (size_t i = 0; i < outlines.size(); i++) {
        if (index[i] >= 0) continue;
        int best = -1;
        for (size_t j = 0; j < outlines.size(); j++) {
            if (index[j] < 0 || !outlines[j].box.contains(outlines[i].box)) continue;
            if (best < 0 || outlines[j].box.width() * outlines[j].box.height() < outlines[best].box.width() * outlines[best].box.height()) best = (int)j;
        }
        if (best >= 0) pieces[index[best]] = SkPathBuilder(pieces[index[best]]).addPath(outlines[i].path).detach();
        else pieces.push_back(outlines[i].path);
    }
    return pieces;
}

void Cut(const Layer& l, float t, std::vector<Glyph>* glyphs) {
    if (std::none_of(l.effects.begin(), l.effects.end(), [&](const LayerEffect& e) {
            return !e.hidden && e.id == "absent.texttransform" && Choice(e, "version", t, 0, 1) == 1 && Choice(e, "unit", t, 0, 3) == 3; })) return;
    std::vector<Glyph> cut;
    int part = 0;
    for (const Glyph& g : *glyphs) {
        const std::optional<SkPath> path = Colored(g.font) ? std::nullopt : g.font.getPath(g.id);
        if (!path || path->isEmpty()) {
            cut.push_back(g);
            continue;
        }
        for (const SkPath& piece : Contours(Simplify(*path).value_or(*path))) {
            Glyph made = g;
            made.piece = piece;
            made.part = part++;
            made.bounds = piece.getBounds().makeOffset(g.at.fX, g.at.fY);
            cut.push_back(std::move(made));
        }
    }
    *glyphs = std::move(cut);
}

uint32_t CodepointAt(const std::string& text, int offset) {
    if (offset < 0 || offset >= (int)text.size()) return 0;
    const auto* bytes = reinterpret_cast<const unsigned char*>(text.data()) + offset;
    const unsigned char lead = bytes[0];
    if (lead < 0x80) return lead;
    int extra = 0;
    uint32_t code = 0;
    if ((lead & 0xE0) == 0xC0) { code = lead & 0x1F; extra = 1; }
    else if ((lead & 0xF0) == 0xE0) { code = lead & 0x0F; extra = 2; }
    else if ((lead & 0xF8) == 0xF0) { code = lead & 0x07; extra = 3; }
    else return 0xFFFD;
    if (offset + extra >= (int)text.size()) return 0xFFFD;
    for (int i = 1; i <= extra; i++) {
        const unsigned char next = bytes[i];
        if ((next & 0xC0) != 0x80) return 0xFFFD;
        code = (code << 6) | (next & 0x3F);
    }
    return code;
}

SkColor4f AnimColor(const Anim& anim, float t, SkColor4f fallback) {
    if (anim.empty()) return fallback;
    return {anim.get(1, t, fallback.fR), anim.get(2, t, fallback.fG), anim.get(3, t, fallback.fB),
            std::clamp(anim.get(0, t, fallback.fA), 0.0f, 1.0f)};
}

SkM44 TurnMatrix(float x, float y, float z) {
    const float k = 3.14159265f / 180;
    return SkM44::Rotate({0, 0, 1}, z * k) * SkM44::Rotate({0, 1, 0}, y * k) * SkM44::Rotate({1, 0, 0}, x * k);
}

SkM44 SkewMatrix(float skew, float axis) {
    const float k = 3.14159265f / 180;
    const float angle = axis * k;
    const float shear = std::tan(std::clamp(skew, -89.0f, 89.0f) * k);
    const SkM44 shearMatrix(1, shear, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1);
    return SkM44::Rotate({0, 0, 1}, angle) * shearMatrix * SkM44::Rotate({0, 0, 1}, -angle);
}

bool Projected(const SkM44& matrix, const SkRect& area, float distance, SkMatrix* out, SkPoint pivot = {0, 0}) {
    const SkPoint source[4] = {{area.left(), area.top()}, {area.right(), area.top()}, {area.right(), area.bottom()},
                               {area.left(), area.bottom()}};
    SkPoint target[4];
    for (int i = 0; i < 4; i++) {
        const SkV4 p = matrix.map(source[i].fX, source[i].fY, 0, 1);
        const float depth = distance - p.z;
        if (!(depth > distance * 0.25f)) return false;
        target[i] = {pivot.fX + (p.x - pivot.fX) * distance / depth,
                     pivot.fY + (p.y - pivot.fY) * distance / depth};
        if (!target[i].isFinite()) return false;
        if (std::fabs(target[i].fX - source[i].fX) > distance * 4.0f ||
            std::fabs(target[i].fY - source[i].fY) > distance * 4.0f) return false;
    }
    return out->setPolyToPoly({source, 4}, {target, 4});
}

void ApplyTextTransformPro(const Layer& l, const LayerEffect& e, float t, float seconds, const textanim::Segments& seg, std::vector<Glyph>* glyphs) {
    if (glyphs->empty()) return;
    const int component = Choice(e, "component", t, 1, 2);
    int count = 0;
    const std::vector<int> unit = Units(*glyphs, seg, component, true, &count, false);
    if (count <= 0) return;

    const int order = Choice(e, "order", t, 0, 3);
    const float seedVal = e.value("seed", t, 1.0f);
    std::vector<int> rank(count);
    if (order == 1) {
        for (int u = 0; u < count; u++) rank[u] = count - 1 - u;
    } else if (order == 2) {
        std::vector<int> idx(count);
        for (int u = 0; u < count; u++) idx[u] = u;
        const float mid = (count - 1) * 0.5f;
        std::stable_sort(idx.begin(), idx.end(), [mid](int a, int b) {
            return std::fabs((float)a - mid) < std::fabs((float)b - mid);
        });
        for (int r = 0; r < count; r++) rank[idx[r]] = r;
    } else if (order == 3) {
        rank = textanim::ShuffledRanks(count, seedVal);
    } else {
        for (int u = 0; u < count; u++) rank[u] = u;
    }

    const float startPct = std::clamp(e.value("start", t, 0.0f), 0.0f, 100.0f) / 100.0f;
    const float endPct = std::clamp(e.value("end", t, 100.0f), 0.0f, 100.0f) / 100.0f;
    const float offsetPct = std::clamp(e.value("offset", t, 0.0f), -100.0f, 100.0f) / 100.0f;
    const float overlap = std::clamp(e.value("overlap", t, 45.0f), 0.0f, 90.0f) / 90.0f;
    const int curve = Choice(e, "curve", t, 0, 3);
    const int pivot = Choice(e, "pivot", t, 0, 4);

    const float posX = e.value("posX", t, 0.0f);
    const float posY = e.value("posY", t, 45.0f);
    const float scaleXParam = e.value("scaleX", t, 100.0f) / 100.0f;
    const float scaleYParam = e.value("scaleY", t, 100.0f) / 100.0f;
    const float angleParam = e.value("angle", t, 0.0f);
    const float flipXParam = e.value("flipX", t, 0.0f);
    const float flipYParam = e.value("flipY", t, 0.0f);
    const float skewParam = e.value("skew", t, 0.0f);
    const float trackingParam = e.value("tracking", t, 0.0f);
    const float alphaParam = std::clamp(e.value("alpha", t, 0.0f), 0.0f, 100.0f) / 100.0f;
    const float blurXParam = std::max(0.0f, e.value("blurX", t, 0.0f));
    const float blurYParam = std::max(0.0f, e.value("blurY", t, 16.0f));
    const float rgbSplitParam = std::max(0.0f, e.value("rgbSplit", t, 0.0f));
    const float flickerParam = std::clamp(e.value("flicker", t, 0.0f), 0.0f, 100.0f);
    const float flickerSpeed = std::max(1.0f, e.value("flickerSpeed", t, 14.0f));
    const int scrambleMode = Choice(e, "scramble", t, 0, 3);
    const int cursorMode = Choice(e, "cursor", t, 0, 3);
    const float idleFloat = std::max(0.0f, e.value("idleFloat", t, 0.0f));
    const int exitMode = Choice(e, "exitMode", t, 0, 3);
    const float exitDuration = std::clamp(e.value("exitDuration", t, 0.45f), 0.1f, 2.0f);

    const float layerDur = std::max(0.05f, (float)(l.endTime - l.startTime) / 1000.0f);
    const float timeLeft = layerDur - seconds;
    float outEase = 0.0f;
    if (exitMode > 0 && timeLeft < exitDuration) {
        const float outP = std::clamp(1.0f - timeLeft / exitDuration, 0.0f, 1.0f);
        outEase = outP * outP * (3.0f - 2.0f * outP);
    }

    std::vector<SkRect> box(count, SkRect::MakeEmpty());
    std::vector<SkPoint> fallback(count, SkPoint{0, 0});
    for (size_t i = 0; i < glyphs->size(); i++) {
        if (unit[i] < 0) continue;
        box[unit[i]].join((*glyphs)[i].bounds);
        fallback[unit[i]] = (*glyphs)[i].at;
    }

    const float win = std::max(0.05f, 0.08f + overlap * 0.92f);
    const float progress = (offsetPct + 1.0f) * 0.5f;
    const float unitDur = std::max(0.04f, win * 0.85f);
    const float perspective = std::max(320.0f, (l.text ? l.text->size : 54.0f) * 8.0f);
    const uint64_t baseSeed = Seed(l, e, t);

    std::vector<float> weights(count, 0.0f);
    std::vector<SkMatrix> matrices(count, SkMatrix::I());
    std::vector<bool> visible(count, true);

    for (int u = 0; u < count; u++) {
        const float p = count > 1 ? (float)rank[u] / (float)(count - 1) : 0.0f;
        float rawReveal = 1.0f;
        if (p >= startPct && p <= endPct) {
            const float unitStart = p * (1.0f - unitDur);
            rawReveal = std::clamp((progress - unitStart) / unitDur, 0.0f, 1.0f);
        }
        float easedReveal = rawReveal;
        if (curve == 0) {
            easedReveal = rawReveal * rawReveal * (3.0f - 2.0f * rawReveal);
        } else if (curve == 1) {
            const float b = rawReveal - 1.0f;
            easedReveal = 1.0f + 2.70158f * b * b * b + 1.70158f * b * b;
        } else if (curve == 2) {
            easedReveal = (rawReveal <= 0.0f) ? 0.0f : (rawReveal >= 1.0f) ? 1.0f
                : std::pow(2.0f, -10.0f * rawReveal) * std::sin((rawReveal * 10.0f - 0.75f) * 2.0943951f) + 1.0f;
        } else {
            easedReveal = rawReveal >= 0.5f ? 1.0f : 0.0f;
        }
        float w = 1.0f - easedReveal;
        float extraY = 0.0f;
        float extraX = 0.0f;
        if (exitMode == 1) {
            w = std::max(w, outEase);
        } else if (exitMode == 2 && outEase > 0.001f) {
            w = std::max(w, outEase);
            extraY = -36.0f * outEase;
        } else if (exitMode == 3 && outEase > 0.001f) {
            w = std::max(w, outEase);
            const uint64_t h = textanim::Mix(baseSeed ^ (uint64_t)u * 73856093u);
            const float ang = ((float)(h & 0xFFFFu) / 65535.0f) * 6.2831853f;
            const float dist = 90.0f * outEase;
            extraX = std::cos(ang) * dist;
            extraY = std::sin(ang) * dist;
        }
        weights[u] = w;

        SkPoint center = box[u].isEmpty() ? fallback[u] : box[u].center();
        if (!box[u].isEmpty()) {
            switch (pivot) {
                case 1: center = {box[u].centerX(), box[u].bottom()}; break;
                case 2: center = {box[u].centerX(), box[u].top()}; break;
                case 3: center = {box[u].left(), box[u].centerY()}; break;
                case 4: center = {box[u].right(), box[u].centerY()}; break;
                default: break;
            }
        }
        const float floatY = idleFloat > 0.01f ? idleFloat * std::sin(seconds * 2.8f + (float)u * 0.75f) : 0.0f;
        const float dx = posX * w + extraX + (float)(u - (count - 1) * 0.5f) * trackingParam * w;
        const float dy = posY * w + extraY + floatY;
        const float sx = std::max(0.001f, 1.0f + (scaleXParam - 1.0f) * w);
        const float sy = std::max(0.001f, 1.0f + (scaleYParam - 1.0f) * w);
        const float rx = flipXParam * w;
        const float ry = flipYParam * w;
        const float rz = angleParam * w;
        const float sk = skewParam * w;

        const SkM44 m44 = SkM44::Translate(center.fX + dx, center.fY + dy, 0.0f) *
                          TurnMatrix(rx, ry, rz) * SkewMatrix(sk, 0.0f) *
                          SkM44::Scale(sx, sy, 1.0f) *
                          SkM44::Translate(-center.fX, -center.fY, 0.0f);
        if (std::fabs(rx) > 0.05f || std::fabs(ry) > 0.05f) {
            SkRect area = box[u];
            if (area.isEmpty() || area.width() <= 0 || area.height() <= 0) {
                area = SkRect::MakeXYWH(fallback[u].fX - 0.5f, fallback[u].fY - 0.5f, 1.0f, 1.0f);
            }
            visible[u] = Projected(m44, area, perspective, &matrices[u], {center.fX + dx, center.fY + dy});
        } else {
            matrices[u] = m44.asM33();
        }
    }

    static const char* const kScrambleLetters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    static const char* const kScrambleNumbers = "0123456789";
    static const char* const kScrambleSymbols = "@#$%&*+=?!<>/~^";

    int lastRevealedIdx = -1;
    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        Glyph& g = (*glyphs)[i];
        if (!visible[u]) {
            g.alpha = 0.0f;
            continue;
        }
        const float w = weights[u];
        const float wAbs = std::fabs(w);
        const float wClamp = std::clamp(w, 0.0f, 1.0f);
        if (wClamp <= 0.5f) lastRevealedIdx = (int)i;
        g.matrix.postConcat(matrices[u]);
        g.alpha *= std::max(0.0f, 1.0f + (alphaParam - 1.0f) * wClamp);
        g.blurX = std::max(g.blurX, blurXParam * wAbs);
        g.blurY = std::max(g.blurY, blurYParam * wAbs);
        g.rgbSplit = std::max(g.rgbSplit, rgbSplitParam * wAbs);

        if (flickerParam > 0.5f && g.alpha > 0.05f && wAbs > 0.01f) {
            const int64_t tick = (int64_t)std::floor((double)seconds * (double)flickerSpeed);
            const uint64_t hash = textanim::Mix((uint64_t)u * 73856093u ^ (uint64_t)tick * 19349663u ^ baseSeed);
            const float rnd = (float)(hash & 0xFFFFu) / 65535.0f;
            if (rnd < (flickerParam / 100.0f)) g.alpha *= 0.25f;
        }

        if (scrambleMode > 0 && wClamp > 0.05f && wClamp < 0.98f && g.part < 0 && g.character != 0) {
            const char* pool = scrambleMode == 1 ? kScrambleLetters : scrambleMode == 2 ? kScrambleNumbers : kScrambleSymbols;
            const size_t poolLen = std::strlen(pool);
            const int64_t tick = (int64_t)std::floor((double)seconds * 18.0);
            const uint64_t hash = textanim::Mix((uint64_t)i * 2654435761u ^ (uint64_t)tick * 19349663u ^ baseSeed);
            const uint32_t subChar = (uint32_t)pool[hash % poolLen];
            g.id = g.font.unicharToGlyph((SkUnichar)subChar);
        }
    }

    if (cursorMode > 0 && lastRevealedIdx >= 0 && std::fmod(seconds * 2.2f, 1.0f) < 0.65f) {
        (*glyphs)[lastRevealedIdx].cursorMode = cursorMode;
    }
}

void Explode(const Layer& l, const LayerEffect& e, float t, float seconds, const textanim::Segments& seg, std::vector<Glyph>* glyphs) {
    if (glyphs->empty()) return;
    constexpr float kPi = 3.14159265f;
    constexpr float kHold = 0.35f;
    // Stored as 0..1 (the UI shows percent); old scenes used 0..100.
    const float raw = e.value("progress", t, 0.0f);
    const float progress = std::clamp(raw > 1.5f ? raw / 100.0f : raw, 0.0f, 1.0f);
    const float burst = std::clamp((progress - kHold) / (1.0f - kHold), 0.0f, 1.0f);
    const int mode = Choice(e, "mode", t, 0, 1);
    int count = 0;
    const std::vector<int> unit = Units(*glyphs, seg, mode == 1 ? 1 : 0, false, &count);
    if (count <= 0) return;
    const float drag = std::clamp(e.value("drag", t, 1.0f), 0.0f, 4.0f);
    const float travel = 1.0f - std::pow(1.0f - burst, 1.0f + drag * 2.0f);
    const float speed = std::max(0.0f, e.value("speed", t, 1.0f));
    const float distance = e.value("distance", t, 240.0f);
    const float originX = e.value("originX", t, 0.0f), originY = e.value("originY", t, 0.0f);
    const float spread = std::clamp(e.value("spread", t, 360.0f), 0.0f, 360.0f) * kPi / 180.0f;
    const float baseAngle = e.value("direction", t, 0.0f) * kPi / 180.0f;
    const float depth = e.value("depth", t, 0.0f);
    const float gravity = e.value("gravity", t, 0.0f);
    const float spin = e.value("spin", t, 210.0f);
    const float turbulence = std::max(0.0f, e.value("turbulence", t, 0.0f));
    const float decay = e.value("scaleDecay", t, -0.5f);
    const float fadeStart = std::clamp(e.value("fadeStart", t, 0.26f), 0.0f, 1.0f);
    const bool flicker = e.value("flicker", t, 0.0f) >= 0.5f;
    const float flickerStart = std::clamp(e.value("flickerStart", t, 0.25f), 0.0f, 1.0f);
    const float flickerSpeed = std::max(0.0f, e.value("flickerSpeed", t, 22.0f));
    const float flickerIntensity = std::clamp(e.value("flickerIntensity", t, 1.0f), 0.0f, 1.0f);
    const float flickerRandomness = std::clamp(e.value("flickerRandomness", t, 0.85f), 0.0f, 1.0f);
    const bool echo = e.value("echo", t, 0.0f) >= 0.5f;
    const uint64_t seed = Seed(l, e, t);
    const auto random = [](uint64_t key) { return (float)(textanim::Mix(key) & 0xFFFFFFu) / 16777215.0f; };
    std::vector<SkRect> box(count, SkRect::MakeEmpty());
    std::vector<SkPoint> fallback(count, SkPoint{0, 0});
    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        box[u].join((*glyphs)[i].bounds);
        fallback[u] = (*glyphs)[i].at;
    }
    const float perspective = std::max(320.0f, (l.text ? l.text->size : 54.0f) * 8.0f);
    std::vector<SkMatrix> matrices(count, SkMatrix::I());
    std::vector<float> opacities(count, 1.0f);
    std::vector<SkVector> trails(count, SkVector{0, 0});
    std::vector<int> trailCopies(count, 0);
    for (int u = 0; u < count; u++) {
        const SkPoint center = box[u].isEmpty() ? fallback[u] : box[u].center();
        const uint64_t key = textanim::Mix(seed ^ textanim::Mix((uint64_t)u + 1));
        const float dx = center.fX - originX, dy = center.fY - originY;
        const float radial = std::fabs(dx) + std::fabs(dy) > 0.001f ? std::atan2(dy, dx)
                                                                   : random(key ^ 0x5BD1u) * 2.0f * kPi;
        const float angle = spread >= 359.5f ? radial + baseAngle + (random(key ^ 0x9E37u) - 0.5f) * 0.12f
                                             : baseAngle + (random(key ^ 0x9E37u) - 0.5f) * spread;
        const float variation = 0.65f + 0.7f * random(key ^ 0x51EDu);
        const float reach = distance * speed * variation * travel;
        SkVector move = {std::cos(angle) * reach, std::sin(angle) * reach};
        move.fY += gravity * burst * burst;
        if (turbulence > 0.0f) {
            const float phase = random(key ^ 0x2545u) * 2.0f * kPi;
            move.fX += turbulence * travel * std::sin(seconds * 3.1f + phase);
            move.fY += turbulence * travel * std::cos(seconds * 2.7f + phase * 1.7f);
        }
        const float scale = std::clamp(1.0f + decay * travel, 0.02f, 4.0f);
        const float zTurn = spin * travel * (random(key ^ 0xC2B2u) < 0.5f ? -1.0f : 1.0f);
        const float fadeSpan = std::max(1.0f - fadeStart, 0.001f);
        const float fade = fadeStart < 0.999f ? std::clamp((burst - fadeStart) / fadeSpan, 0.0f, 1.0f) : (burst >= 0.999f ? 1.0f : 0.0f);
        float alpha = 1.0f - fade * fade * (3.0f - 2.0f * fade);
        if (flicker && burst >= flickerStart && flickerSpeed > 0.0f) {
            const int64_t tick = (int64_t)std::floor((double)seconds * (double)flickerSpeed);
            const float chance = random(key ^ textanim::Mix((uint64_t)tick ^ 0xF1C4u));
            if (chance < flickerRandomness) {
                const float amount = flickerIntensity * (0.55f + 0.45f * random(key ^ 0xB529u));
                alpha *= std::clamp(1.0f - amount, 0.0f, 1.0f);
            }
        }
        opacities[u] = std::clamp(alpha, 0.0f, 1.0f);
        if (echo) {
            trails[u] = {move.fX * 0.10f, move.fY * 0.10f};
            trailCopies[u] = 3;
        }
        SkMatrix flat = SkMatrix::Translate(-center.fX, -center.fY);
        flat.postScale(scale, scale);
        flat.postRotate(zTurn);
        flat.postTranslate(center.fX + move.fX, center.fY + move.fY);
        if (depth > 0.001f) {
            const float tumble = std::min(depth, 2000.0f) * 0.18f;
            const float rx = tumble * travel * (random(key ^ 0x68E3u) * 2.0f - 1.0f);
            const float ry = tumble * 0.75f * travel * (random(key ^ 0x1B56u) * 2.0f - 1.0f);
            const float z = depth * travel * (0.65f + 0.7f * random(key ^ 0x8F51u));
            const SkM44 turn = SkM44::Translate(center.fX + move.fX, center.fY + move.fY, z) *
                                TurnMatrix(rx, ry, zTurn) * SkM44::Scale(scale, scale, 1.0f) *
                                SkM44::Translate(-center.fX, -center.fY, 0.0f);
            SkRect area = box[u];
            if (area.isEmpty() || area.width() <= 0.0f || area.height() <= 0.0f) {
                area = SkRect::MakeXYWH(fallback[u].fX - 0.5f, fallback[u].fY - 0.5f, 1.0f, 1.0f);
            }
            if (!Projected(turn, area, perspective, &matrices[u])) matrices[u] = flat;
        } else {
            matrices[u] = flat;
        }
    }
    for (size_t i = 0; i < glyphs->size(); i++) {
        const int u = unit[i];
        if (u < 0) continue;
        Glyph& g = (*glyphs)[i];
        g.matrix.postConcat(matrices[u]);
        g.alpha *= opacities[u];
        if (trailCopies[u] > 0) {
            g.trail = trails[u];
            g.trailCopies = trailCopies[u];
        }
    }
}

namespace {
float EaseRangeWeight(float w, float easeHigh, float easeLow) {
    if (w <= 0.0f || w >= 1.0f) return std::clamp(w, 0.0f, 1.0f);
    if (std::fabs(easeHigh) < 0.01f && std::fabs(easeLow) < 0.01f) return w;
    const float hi = std::clamp(easeHigh / 100.0f, -0.95f, 0.95f);
    const float lo = std::clamp(easeLow / 100.0f, -0.95f, 0.95f);
    const float pIn = lo >= 0.0f ? 1.0f + lo * 1.6f : 1.0f / (1.0f - lo * 0.8f);
    const float pOut = hi >= 0.0f ? 1.0f + hi * 1.6f : 1.0f / (1.0f - hi * 0.8f);
    const float a = std::pow(w, pIn);
    const float b = 1.0f - std::pow(1.0f - w, pOut);
    return std::clamp(a * (1.0f - w) + b * w, 0.0f, 1.0f);
}

float CombineWeight(float base, float incoming, int mode) {
    switch (mode) {
        case 1: return std::clamp(base + incoming, -2.0f, 2.0f);
        case 2: return std::clamp(base - incoming, -2.0f, 2.0f);
        case 3: return std::min(base, incoming);
        case 4: return std::max(base, incoming);
        default: return base * incoming;
    }
}

float SmoothValueNoise(uint64_t seed, double x) {
    const int64_t i = (int64_t)std::floor(x);
    const float f = (float)(x - (double)i);
    const float u = f * f * (3.0f - 2.0f * f);
    auto sample = [seed](int64_t k) {
        return ((float)(textanim::Mix(seed ^ (uint64_t)k) & 0xFFFFu) / 32767.5f) - 1.0f;
    };
    const float a = sample(i);
    const float b = sample(i + 1);
    return a + (b - a) * u;
}

uint32_t ShiftCharacterPreservingCase(uint32_t ch, int delta, bool preserveCase) {
    if (!preserveCase) {
        if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') return ch;
        int32_t shifted = (int32_t)ch + delta;
        if (shifted < 33) shifted = 33 + ((shifted - 33) % 94 + 94) % 94;
        if (shifted > 0x10FFFF) shifted = 0x10FFFF;
        return (uint32_t)shifted;
    }
    auto wrapRange = [delta](uint32_t c, uint32_t base, int span) -> uint32_t {
        int off = ((int)(c - base) + delta) % span;
        if (off < 0) off += span;
        return base + (uint32_t)off;
    };
    if (ch >= 'A' && ch <= 'Z') return wrapRange(ch, 'A', 26);
    if (ch >= 'a' && ch <= 'z') return wrapRange(ch, 'a', 26);
    if (ch >= '0' && ch <= '9') return wrapRange(ch, '0', 10);
    return ch;
}
}

void ApplyTextAnimators(const Layer& l, float t, const std::string& shown, const textanim::Segments& seg, std::vector<Glyph>* glyphs) {
    if (!l.text) return;
    if (!l.text->enabled) return;
    const float timeSeconds = t * std::max(0, l.endTime - l.startTime) / 1000.0f;
    for (Glyph& g : *glyphs) {
        if (g.character == 0) g.character = CodepointAt(shown, g.offset);
    }
    const float size = std::max(0.03f, l.text->size);
    const float perspective = std::max(480.0f, size * 10.0f);
    for (const TextAnimatorData& a : l.text->textAnimators) {
        const std::vector<RangeSelectorData>& ranges = a.rangeSelectors;
        const int primaryBasedOn = ranges.empty() ? a.basedOn : ranges.front().basedOn;
        const int kind = primaryBasedOn == 3 ? 0 : primaryBasedOn;
        int count = 0;
        std::vector<int> unit = Units(*glyphs, seg, kind, true, &count, primaryBasedOn != 3);
        if (count <= 0) continue;
        std::vector<float> weightX(count, 1.0f);
        std::vector<float> weightY(count, 1.0f);
        const bool canAutoAdvanceOffset = ranges.size() <= 1 && a.wigglySelectors.empty();
        for (size_t rIdx = 0; rIdx < ranges.size(); rIdx++) {
            const RangeSelectorData& rs = ranges[rIdx];
            const int rsKind = rs.basedOn == 3 ? 0 : rs.basedOn;
            int rsCount = count;
            std::vector<int> rsUnitStorage;
            const std::vector<int>* rsUnit = &unit;
            if (rs.basedOn != primaryBasedOn) {
                rsUnitStorage = Units(*glyphs, seg, rsKind, true, &rsCount, rs.basedOn != 3);
                rsUnit = &rsUnitStorage;
            }
            if (rsCount <= 0) continue;
            int steps = 0;
            const uint64_t seed = textanim::Mix((uint64_t)l.id ^ (uint64_t)rs.randomSeed ^ ((uint64_t)rIdx * 0x9E3779B9u));
            const std::vector<int> rank = textanim::Ranks(rsCount, rs.randomizeOrder ? textanim::kRandom : textanim::kFromStart, seed, &steps);
            const float start = rs.start.get(0, t, 0);
            const float end = rs.end.get(0, t, 100);
            const float baseOffset = rs.offset.get(0, t, 0);
            const bool legacySweep = canAutoAdvanceOffset && rIdx == 0 && rs.start.keys.empty() && rs.end.keys.empty() &&
                                     rs.offset.keys.empty() && baseOffset < -1.0f;
            const float offset = baseOffset + (legacySweep ? t * 100.0f : 0.0f);
            std::vector<float> rsWeight(rsCount, 0.0f);
            for (int u = 0; u < rsCount; u++) {
                float rw = std::clamp(textanim::RangeWeight(rs.shape, rank[u], rsCount, (start + offset) / 100.0f,
                                                            (end + offset) / 100.0f), 0.0f, 1.0f);
                rsWeight[u] = EaseRangeWeight(rw, rs.easeHigh, rs.easeLow);
            }
            if (rs.basedOn == primaryBasedOn && rsCount == count) {
                for (int u = 0; u < count; u++) {
                    weightX[u] = rIdx == 0 ? rsWeight[u] : CombineWeight(weightX[u], rsWeight[u], rs.combineMode);
                    weightY[u] = weightX[u];
                }
            } else {
                std::vector<float> mapped(count, 0.0f);
                std::vector<int> hits(count, 0);
                for (size_t gi = 0; gi < glyphs->size(); gi++) {
                    const int pu = unit[gi], ru = (*rsUnit)[gi];
                    if (pu >= 0 && ru >= 0) {
                        mapped[pu] += rsWeight[ru];
                        hits[pu]++;
                    }
                }
                for (int u = 0; u < count; u++) {
                    const float rw = hits[u] > 0 ? mapped[u] / (float)hits[u] : 0.0f;
                    weightX[u] = rIdx == 0 ? rw : CombineWeight(weightX[u], rw, rs.combineMode);
                    weightY[u] = weightX[u];
                }
            }
        }
        for (size_t wIdx = 0; wIdx < a.wigglySelectors.size(); wIdx++) {
            const WigglySelectorData& ws = a.wigglySelectors[wIdx];
            const float maxAmt = ws.maxAmount.get(0, t, 100.0f) / 100.0f;
            const float minAmt = ws.minAmount.get(0, t, -100.0f) / 100.0f;
            const float freq = std::max(0.0f, ws.wigglesPerSecond.get(0, t, 2.0f));
            const float corr = std::clamp(ws.correlation.get(0, t, 50.0f) / 100.0f, 0.0f, 1.0f);
            const double tPhase = (double)ws.temporalPhase.get(0, t, 0.0f) / 360.0 + (double)timeSeconds * (double)freq;
            const double sPhase = (double)ws.spatialPhase.get(0, t, 0.0f) / 360.0;
            const uint64_t seedX = textanim::Mix((uint64_t)l.id ^ (uint64_t)ws.randomSeed ^ ((uint64_t)(wIdx + 1) * 0x517CC1B7u));
            const uint64_t seedY = ws.lockDimensions ? seedX : textanim::Mix(seedX ^ 0xA24BAED4963EE407ull);
            const float sharedX = SmoothValueNoise(seedX, tPhase);
            const float sharedY = ws.lockDimensions ? sharedX : SmoothValueNoise(seedY, tPhase);
            for (int u = 0; u < count; u++) {
                const double pos = tPhase + sPhase + (double)u * 0.43;
                const float indX = SmoothValueNoise(seedX ^ ((uint64_t)(u + 1) * 73856093u), pos);
                const float indY = ws.lockDimensions ? indX : SmoothValueNoise(seedY ^ ((uint64_t)(u + 1) * 19349663u), pos);
                const float nx = sharedX * corr + indX * (1.0f - corr);
                const float ny = sharedY * corr + indY * (1.0f - corr);
                const float wx = minAmt + (maxAmt - minAmt) * std::clamp(0.5f * (nx + 1.0f), 0.0f, 1.0f);
                const float wy = minAmt + (maxAmt - minAmt) * std::clamp(0.5f * (ny + 1.0f), 0.0f, 1.0f);
                weightX[u] = CombineWeight(weightX[u], wx, ws.combineMode);
                weightY[u] = CombineWeight(weightY[u], wy, ws.combineMode);
            }
        }
        std::vector<SkRect> box(count, SkRect::MakeEmpty());
        std::vector<SkPoint> fallback(count, SkPoint{0, 0});
        for (size_t i = 0; i < glyphs->size(); i++) {
            if (unit[i] < 0) continue;
            box[unit[i]].join((*glyphs)[i].bounds);
            fallback[unit[i]] = (*glyphs)[i].at;
        }
        const bool threeD = l.text->enablePerCharacter3D;
        std::vector<SkMatrix> matrices(count, SkMatrix::I());
        std::vector<bool> visible(count, true);
        for (int u = 0; u < count; u++) {
            const float wx = weightX[u];
            const float wy = weightY[u];
            const float w = 0.5f * (wx + wy);
            if (std::fabs(wx) <= 0.0001f && std::fabs(wy) <= 0.0001f) continue;
            SkPoint center = box[u].isEmpty() ? fallback[u] : box[u].center();
            if (!box[u].isEmpty()) {
                switch (a.characterAlignment) {
                    case 1: center = {box[u].left(), box[u].centerY()}; break;
                    case 2: center = {box[u].right(), box[u].centerY()}; break;
                    case 3: center = {box[u].centerX(), box[u].bottom()}; break;
                    case 4: center = {box[u].centerX(), box[u].top()}; break;
                    default: break;
                }
            }
            const float anchorX = a.anchorPoint.get(0, t, 0) * wx;
            const float anchorY = a.anchorPoint.get(1, t, 0) * wy;
            const float anchorZ = a.anchorPoint.get(2, t, 0) * w;
            const float px = center.fX + anchorX;
            const float py = center.fY + anchorY;
            const float x = a.position.get(0, t, 0) * wx;
            const float y = a.position.get(1, t, 0) * wy;
            const float z = a.position.get(2, t, 0) * w;
            const float sx = a.scale.empty() ? 1 : 1 + (a.scale.get(0, t, 1) - 1) * wx;
            const float sy = a.scale.empty() ? 1 : 1 + (a.scale.get(1, t, 1) - 1) * wy;
            const float sz = a.scale.empty() ? 1 : 1 + (a.scale.get(2, t, 1) - 1) * w;
            const float skew = a.skew.get(0, t, 0) * w;
            const float axis = a.skewAxis.get(0, t, 0);
            const float rx = threeD ? a.rotation.get(0, t, 0) * wx : 0;
            const float ry = threeD ? a.rotation.get(1, t, 0) * wy : 0;
            const float rz = a.rotation.get(2, t, 0) * w;
            const float trackingAmount = a.tracking.empty() ? 0.0f : a.tracking.get(0, t, 0);
            const float trackingOffset = (float)(u - (count - 1) * 0.5f) * trackingAmount * wx;
            const SkM44 matrix = SkM44::Translate(px + x + trackingOffset, py + y, z) *
                                  TurnMatrix(rx, ry, rz) * SkewMatrix(skew, axis) *
                                  SkM44::Scale(sx, sy, sz) *
                                  SkM44::Translate(-px, -py, -anchorZ);
            if (!threeD) {
                matrices[u] = matrix.asM33();
                continue;
            }
            SkRect area = box[u];
            if (area.isEmpty() || area.width() <= 0 || area.height() <= 0) {
                area = SkRect::MakeXYWH(fallback[u].fX - 0.5f, fallback[u].fY - 0.5f, 1, 1);
            }
            visible[u] = Projected(matrix, area, perspective, &matrices[u], {px + x + trackingOffset, py + y});
        }
        for (size_t i = 0; i < glyphs->size(); i++) {
            const int u = unit[i];
            if (u < 0) continue;
            Glyph& g = (*glyphs)[i];
            if (!visible[u]) {
                g.alpha = 0;
                continue;
            }
            g.matrix.postConcat(matrices[u]);
            const float w = 0.5f * (weightX[u] + weightY[u]);
            const float wClamped = std::clamp(w, 0.0f, 1.0f);
            if (!a.opacity.empty()) g.alpha *= std::max(0.0f, 1.0f + (a.opacity.get(0, t, 1) - 1.0f) * wClamped);
            if (!a.fillColor.empty() && wClamped > 0.001f) {
                const float colorAmt = a.colorAmount.empty() ? 1.0f : std::clamp(a.colorAmount.get(0, t, 100.0f) / 100.0f, 0.0f, 1.0f);
                if (colorAmt > 0.001f) {
                    const SkColor4f color = AnimColor(a.fillColor, t, {0, 0, 0, 0});
                    const SkColor4f tint = {color.fR, color.fG, color.fB, std::clamp(color.fA * colorAmt * wClamped, 0.0f, 1.0f)};
                    g.tint = Blend(g.tint.fA > 0 ? g.tint : SkColor4f{0, 0, 0, 0}, tint);
                }
            }
            if (!a.strokeColor.empty() || !a.strokeWidth.empty()) {
                const SkColor4f color = AnimColor(a.strokeColor, t, {0, 0, 0, 1});
                if (!(g.stroke.fA > 0)) g.stroke = {color.fR, color.fG, color.fB, 0};
                g.stroke.fA = std::max(g.stroke.fA, std::clamp(color.fA * wClamped, 0.0f, 1.0f));
            }
            if (!a.strokeWidth.empty()) {
                g.strokeWidth = std::max(g.strokeWidth, a.strokeWidth.get(0, t, 0) * wClamped);
            }
            if (!a.blurX.empty()) g.blurX = std::max(g.blurX, std::max(0.0f, a.blurX.get(0, t, 0) * wClamped));
            if (!a.blurY.empty()) g.blurY = std::max(g.blurY, std::max(0.0f, a.blurY.get(0, t, 0) * wClamped));
            // Evaluate Pop-In Flicker independently of Range Selector weight once revealed.
            const float flickerAmount = a.flickerAmount.empty() ? 0.0f : a.flickerAmount.get(0, t, 0.0f);
            const float revealAlpha = g.alpha;
            if (flickerAmount > 0.0f && revealAlpha > 0.1f) {
                const float flickerSpeed = std::max(0.1f, a.flickerSpeed.empty() ? 16.0f : a.flickerSpeed.get(0, t, 16.0f));
                const int64_t tick = (int64_t)std::floor((double)timeSeconds * (double)flickerSpeed);
                const uint64_t hash = textanim::Mix((uint64_t)u * 73856093u ^ (uint64_t)tick * 19349663u ^ (uint64_t)a.randomSeed ^ (uint64_t)l.id);
                const float rnd = (float)(hash & 0xFFFFu) / 65535.0f;
                const float prob = flickerAmount > 1.0f ? flickerAmount / 100.0f : flickerAmount;
                if (rnd < std::clamp(prob, 0.0f, 1.0f)) g.alpha *= 0.36f;
            }
            if ((!a.characterOffset.empty() || !a.characterValue.empty()) && g.part < 0 && g.character != 0) {
                const int offShift = a.characterOffset.empty() ? 0 : (int)std::lround(a.characterOffset.get(0, t, 0) * w);
                const int valShift = a.characterValue.empty() ? 0 : (int)std::lround(a.characterValue.get(0, t, 0) * w);
                const int totalShift = offShift + valShift;
                if (totalShift != 0) {
                    const uint32_t nextChar = !a.characterValue.empty()
                        ? ShiftCharacterPreservingCase(g.character, totalShift, a.characterRange == 1)
                        : ShiftCharacterPreservingCase(g.character, totalShift, false);
                    g.characterShift += totalShift;
                    g.character = nextChar;
                    g.id = g.font.unicharToGlyph((SkUnichar)nextChar);
                }
            }
        }
    }
}
std::vector<Glyph> Animate(const Layer& l, float t, int fps) {
    std::string shown;
    std::vector<Glyph> glyphs = Collect(Pieces(*l.text, l, t, fps, &shown));
    Cut(l, t, &glyphs);
    const textanim::Segments seg = textanim::Split(shown, WordBreaks(shown));
    Apply(l, t, (float)(t * std::max(0, l.endTime - l.startTime) / 1000.0), shown, seg, &glyphs);
    ApplyTextAnimators(l, t, shown, seg, &glyphs);
    OnPath(l, t, &glyphs);
    return glyphs;
}

bool OnPathBounds(const Layer& layer, float t, SkRect* bounds) {
    if (!PathEffect(layer)) return false;
    SkRect placed = SkRect::MakeEmpty();
    for (const Glyph& g : Animate(layer, t, ProjectFps())) {
        SkRect box = g.piece.getBounds();
        if (g.part < 0) g.font.getBounds({&g.id, 1}, {&box, 1}, nullptr);
        placed.join(g.matrix.mapRect(box.makeOffset(g.at.fX, g.at.fY)));
    }
    if (placed.isEmpty() || !placed.isFinite()) return false;
    *bounds = placed.makeOutset(2, 2);
    return true;
}

void DrawGlyphs(SkCanvas* canvas, const std::vector<Glyph>& glyphs, SkColor4f color, TextPart part) {
    const float opacity = color.fA;
    color.fA = 1;
    if (opacity < 1) canvas->saveLayerAlphaf(nullptr, opacity);
    const sk_sp<SkColorFilter> plain = SkColorFilters::Blend(color, nullptr, SkBlendMode::kSrcIn);
    for (const Glyph& g : glyphs) {
        if (!(g.alpha > 0.002f)) continue;
        if (g.hasRansomTile && part != TextPart::kColor) {
            canvas->save();
            canvas->concat(g.ransomTileMatrix);
            if (g.ransomShadow > 0.01f) {
                SkPaint shPaint;
                shPaint.setAntiAlias(true);
                shPaint.setColor4f({0.0f, 0.0f, 0.0f, std::min(1.0f, g.alpha * 0.52f * g.ransomShadow)});
                shPaint.setMaskFilter(SkMaskFilter::MakeBlur(kNormal_SkBlurStyle, 2.5f + 8.0f * g.ransomShadow));
                canvas->save();
                canvas->translate(2.5f + 5.0f * g.ransomShadow, 3.5f + 7.5f * g.ransomShadow);
                canvas->drawPath(g.ransomTilePath, shPaint);
                canvas->restore();
            }
            SkPaint tilePaint;
            tilePaint.setAntiAlias(true);
            tilePaint.setColor4f({g.ransomTileBg.fR, g.ransomTileBg.fG, g.ransomTileBg.fB, std::min(1.0f, g.alpha)});
            canvas->drawPath(g.ransomTilePath, tilePaint);
            if (g.ransomPaperGrain > 0.01f) {
                const SkRect tb = g.ransomTilePath.getBounds();
                if (!tb.isEmpty()) {
                    canvas->save();
                    canvas->clipPath(g.ransomTilePath, true);
                    SkPaint grainPaint;
                    grainPaint.setAntiAlias(false);
                    const float gAlpha = std::min(1.0f, g.alpha * 0.14f * g.ransomPaperGrain);
                    const int dots = 28;
                    for (int k = 0; k < dots; k++) {
                        const uint64_t gh = textanim::Mix(g.ransomSeed ^ (static_cast<uint64_t>(k) * 0x9e3779b97f4a7c15ULL));
                        const float gx = tb.left() + ransom::Hash01(gh) * tb.width();
                        const float gy = tb.top() + ransom::Hash01(gh >> 16) * tb.height();
                        const bool dark = ((gh >> 32) & 1u) != 0u;
                        grainPaint.setColor4f({dark ? 0.0f : 1.0f, dark ? 0.0f : 1.0f, dark ? 0.0f : 1.0f, gAlpha});
                        canvas->drawRect(SkRect::MakeXYWH(gx, gy, 1.5f, 1.5f), grainPaint);
                    }
                    canvas->restore();
                }
            }
            if (g.ransomBorderWidth > 0.05f) {
                SkPaint borderPaint;
                borderPaint.setAntiAlias(true);
                borderPaint.setStyle(SkPaint::kStroke_Style);
                borderPaint.setStrokeWidth(g.ransomBorderWidth);
                borderPaint.setColor4f({g.ransomTileFg.fR, g.ransomTileFg.fG, g.ransomTileFg.fB, std::min(1.0f, g.alpha * 0.9f)});
                canvas->drawPath(g.ransomTilePath, borderPaint);
            }
            if (g.ransomHasTape) {
                SkPaint tapePaint;
                tapePaint.setAntiAlias(true);
                tapePaint.setColor4f({0.93f, 0.90f, 0.80f, std::min(1.0f, g.alpha * 0.62f)});
                canvas->drawPath(g.ransomTapePath, tapePaint);
            }
            canvas->restore();
        }
        const bool colored = Colored(g.font);
        if (part != TextPart::kAll && colored != (part == TextPart::kColor)) continue;
        SkPaint paint;
        paint.setAntiAlias(true);
        if (g.ransomOverrideFg && !colored) {
            paint.setColorFilter(SkColorFilters::Blend(g.ransomTileFg, nullptr, SkBlendMode::kSrcIn));
        } else if (colored) {
            paint.setColor4f(color);
            if (g.tint.fA > 0) paint.setColorFilter(SkColorFilters::Blend(g.tint, nullptr, SkBlendMode::kSrcATop));
        } else if (g.tint.fA > 0) {
            SkColor4f mixed = Blend(color, g.tint);
            mixed.fA = 1;
            paint.setColorFilter(SkColorFilters::Blend(mixed, nullptr, SkBlendMode::kSrcIn));
        } else {
            paint.setColorFilter(plain);
        }
        paint.setAlphaf(std::min(g.alpha, 1.0f));
        const float blurX = std::max(g.blur, g.blurX), blurY = std::max(g.blur, g.blurY);
        const bool hasBlur = blurX > 0.05f || blurY > 0.05f;
        if (hasBlur) {
            SkPaint blurLayer;
            blurLayer.setImageFilter(SkImageFilters::Blur(blurX, blurY, nullptr));
            canvas->saveLayer(nullptr, &blurLayer);
        }
        auto draw = [&](const SkPaint& paint, SkVector shift) {
            canvas->save();
            canvas->concat(g.matrix);
            canvas->translate(shift.fX, shift.fY);
            if (g.part >= 0) {
                canvas->translate(g.at.fX, g.at.fY);
                canvas->drawPath(g.piece, paint);
            } else {
                canvas->drawGlyphs({&g.id, 1}, {&g.at, 1}, {0, 0}, g.font, paint);
            }
            canvas->restore();
        };
        if (g.trailCopies > 0 && (std::fabs(g.trail.fX) + std::fabs(g.trail.fY) > 0.01f)) {
            for (int k = g.trailCopies; k >= 1; k--) {
                SkPaint ghost(paint);
                ghost.setAlphaf(std::min(g.alpha * 0.30f / (float)k, 1.0f));
                draw(ghost, {-g.trail.fX * (float)k, -g.trail.fY * (float)k});
            }
        }
        if (!colored && part != TextPart::kColor && g.strokeWidth > 0.05f) {
            SkPaint stroke(paint);
            stroke.setStyle(SkPaint::kStroke_Style);
            stroke.setStrokeWidth(g.strokeWidth);
            stroke.setColorFilter(nullptr);
            stroke.setColor4f({g.stroke.fR, g.stroke.fG, g.stroke.fB, 1});
            stroke.setAlphaf(std::min(g.alpha * std::max(g.stroke.fA, 0.0f), 1.0f));
            draw(stroke, {0, 0});
        }
        if (g.rgbSplit > 0.1f) {
            SkPaint redPaint(paint);
            redPaint.setColorFilter(SkColorFilters::Blend({1.0f, 0.12f, 0.12f, 1.0f}, nullptr, SkBlendMode::kSrcIn));
            redPaint.setAlphaf(std::min(g.alpha * 0.45f, 1.0f));
            draw(redPaint, {-g.rgbSplit, 0});
            SkPaint bluePaint(paint);
            bluePaint.setColorFilter(SkColorFilters::Blend({0.12f, 0.45f, 1.0f, 1.0f}, nullptr, SkBlendMode::kSrcIn));
            bluePaint.setAlphaf(std::min(g.alpha * 0.45f, 1.0f));
            draw(bluePaint, {g.rgbSplit, 0});
        }
        draw(paint, {0, 0});
        if (g.cursorMode > 0) {
            const float sz = g.font.getSize();
            const float cx = g.at.fX + g.advance + 2.0f;
            SkRect cRect = SkRect::MakeEmpty();
            if (g.cursorMode == 1) cRect = SkRect::MakeXYWH(cx, g.at.fY - sz * 0.85f, std::max(2.0f, sz * 0.08f), sz * 1.05f);
            else if (g.cursorMode == 2) cRect = SkRect::MakeXYWH(cx, g.at.fY + sz * 0.04f, sz * 0.55f, std::max(2.0f, sz * 0.10f));
            else if (g.cursorMode == 3) cRect = SkRect::MakeXYWH(cx, g.at.fY - sz * 0.85f, sz * 0.55f, sz * 1.05f);
            if (!cRect.isEmpty()) {
                canvas->save();
                canvas->concat(g.matrix);
                canvas->drawRect(cRect, paint);
                canvas->restore();
            }
        }
        if (hasBlur) canvas->restore();
    }
    if (opacity < 1) canvas->restore();
}
}
bool TextEffect(const std::string& id) {
    return std::any_of(std::begin(kTextIds), std::end(kTextIds), [&](const char* k) { return id == k; });
}
namespace {
bool Read3DBool(const Layer& layer, const char* primary, const char* fallback, float t, bool def) {
    if (const Property* p = layer.prop(primary)) {
        if (!p->text.empty()) return p->text == "true" || p->text == "1";
        return p->anim.get(0, t, def ? 1.0f : 0.0f) >= 0.5f;
    }
    if (fallback) {
        if (const Property* p = layer.prop(fallback)) {
            if (!p->text.empty()) return p->text == "true" || p->text == "1";
            return p->anim.get(0, t, def ? 1.0f : 0.0f) >= 0.5f;
        }
    }
    return def;
}

float Read3DFloat(const Layer& layer, const char* primary, const char* fallback, float t, float def) {
    if (layer.prop(primary)) return layer.value(primary, 0, t, def);
    if (fallback && layer.prop(fallback)) return layer.value(fallback, 0, t, def);
    return def;
}

std::string Read3DStr(const Layer& layer, const char* primary, const char* fallback, const std::string& def) {
    if (const Property* p = layer.prop(primary); p && !p->text.empty()) return p->text;
    if (fallback) {
        if (const Property* p = layer.prop(fallback); p && !p->text.empty()) return p->text;
    }
    return def;
}

bool ParseHexColor(const std::string& hex, SkColor4f* out) {
    if (hex.empty() || hex[0] != '#') return false;
    uint32_t argb = (uint32_t)std::strtoul(hex.c_str() + 1, nullptr, 16);
    if (hex.size() <= 7) argb |= 0xFF000000u;
    *out = SkColor4f::FromColor(argb);
    return true;
}

bool Read3DColorOpt(const Layer& layer, const char* name, const std::string& attrHex, float t, SkColor4f* out) {
    if (const Property* p = layer.prop(name)) {
        if (!p->anim.empty()) {
            *out = AnimColor(p->anim, t, *out);
            return true;
        }
        if (ParseHexColor(p->text, out)) return true;
    }
    return ParseHexColor(attrHex, out);
}

SkColor4f ShadeColor(SkColor4f c, float gain, float specAdd, float alphaScale) {
    return {
        std::clamp(c.fR * gain + specAdd, 0.0f, 1.0f),
        std::clamp(c.fG * gain + specAdd, 0.0f, 1.0f),
        std::clamp(c.fB * gain + specAdd, 0.0f, 1.0f),
        std::clamp(c.fA * alphaScale, 0.0f, 1.0f),
    };
}

float BevelScaleAt(float u, const std::string& style) {
    // u goes from 0 (body edge) to 1 (front bevel face)
    if (style == "None" || style.empty()) return 0.0f;
    if (style == "Round" || style == "Convex") return std::sqrt(std::max(0.0f, 1.0f - u * u));
    if (style == "Concave") return (1.0f - u) * (1.0f - u);
    // "Sharp" or Linear
    return 1.0f - u;
}

bool Project3DSlice(const SkM44& matrix, const SkRect& area, float distance, SkMatrix* out) {
    SkRect safe = area;
    if (!safe.isFinite() || safe.isEmpty()) safe = SkRect::MakeXYWH(-32.0f, -32.0f, 64.0f, 64.0f);
    if (safe.width() < 4.0f) safe.outset(4.0f, 0.0f);
    if (safe.height() < 4.0f) safe.outset(0.0f, 4.0f);
    const SkPoint source[4] = {
        {safe.left(), safe.top()},
        {safe.right(), safe.top()},
        {safe.right(), safe.bottom()},
        {safe.left(), safe.bottom()},
    };
    SkPoint target[4];
    for (int i = 0; i < 4; i++) {
        const SkV4 p = matrix.map(source[i].fX, source[i].fY, 0.0f, 1.0f);
        const float depth = distance - p.z;
        if (!(depth > distance * 0.12f)) return false;
        const float inv = distance / depth;
        target[i] = {p.x * inv, p.y * inv};
        if (!target[i].isFinite()) return false;
    }
    return out->setPolyToPoly({source, 4}, {target, 4});
}

void DrawText3D(SkCanvas* canvas, const Layer& layer, const TextLayout& text, float t, const SkPaint& paint, int fps) {
    struct PathItem {
        SkPath path;
        SkColor4f tint = {0, 0, 0, 0};
        float alpha = 1.0f;
    };
    std::vector<PathItem> items;
    SkRect area = SkRect::MakeEmpty();
    if (TextAnimated(layer)) {
        for (const Glyph& g : Animate(layer, t, fps)) {
            if (!(g.alpha > 0.002f) || Colored(g.font)) continue;
            std::optional<SkPath> gp = g.part >= 0 ? std::optional<SkPath>(g.piece) : g.font.getPath(g.id);
            if (!gp || gp->isEmpty()) continue;
            SkMatrix m = SkMatrix::Translate(g.at.fX, g.at.fY);
            m.postConcat(g.matrix);
            SkPath xform = gp->makeTransform(m);
            area.join(xform.getBounds());
            items.push_back({std::move(xform), g.tint, g.alpha});
        }
    } else {
        EachGlyph(text, [&](const SkFont& font, SkGlyphID glyph, float x, float y) {
            if (Colored(font)) return;
            if (auto gp = font.getPath(glyph)) {
                if (gp->isEmpty()) return;
                SkPath xform = gp->makeTransform(SkMatrix::Translate(x, y));
                area.join(xform.getBounds());
                items.push_back({std::move(xform), {0, 0, 0, 0}, 1.0f});
            }
        });
    }
    if (items.empty() || !area.isFinite()) return;

    const float extrudeDepth = std::clamp(Read3DFloat(layer, "extrudeDepth", "extrusionDepth", t, text.extrusionDepth), 0.0f, 300.0f);
    const std::string bevelStyle = Read3DStr(layer, "bevelStyle", nullptr, text.bevelStyle);
    const float bevelDepth = bevelStyle == "None" ? 0.0f : std::clamp(Read3DFloat(layer, "bevelDepth", nullptr, t, text.bevelDepth), 0.0f, 40.0f);
    const float fov = std::clamp(Read3DFloat(layer, "fov", "perspective", t, text.perspective), 15.0f, 120.0f);
    const std::string material = Read3DStr(layer, "materialType", "materialPreset", text.materialPreset);
    const float metallic = std::clamp(Read3DFloat(layer, "metallic", nullptr, t, text.metallic) / 100.0f, 0.0f, 1.0f);
    const float specular = std::clamp(Read3DFloat(layer, "specular", nullptr, t, text.specular) / 100.0f, 0.0f, 1.0f);
    const float ambient = std::clamp(Read3DFloat(layer, "ambient", nullptr, t, text.ambient) / 100.0f, 0.0f, 1.0f);
    const float lightX = Read3DFloat(layer, "lightX", "lightAngleX", t, text.lightAngleX);
    const float lightY = Read3DFloat(layer, "lightY", "lightAngleY", t, text.lightAngleY);
    const float rotX = Read3DFloat(layer, "rotX", nullptr, t, text.rotX);
    const float rotY = Read3DFloat(layer, "rotY", nullptr, t, text.rotY);
    const float rotZ = Read3DFloat(layer, "rotZ", nullptr, t, text.rotZ);
    const float posZ = Read3DFloat(layer, "posZ", nullptr, t, text.posZ);
    const bool envReflection = Read3DBool(layer, "envReflection", nullptr, t, text.envReflection);

    const SkColor4f basePaint = paint.getColor4f();
    SkColor4f frontColor = basePaint;
    SkColor4f bevelColor = ShadeColor(basePaint, 1.15f, 0.18f, 1.0f);
    SkColor4f sideColor = ShadeColor(basePaint, 0.50f, 0.0f, 1.0f);

    if (material == "Chrome" || material == "Liquid Chrome") {
        frontColor = {0.90f, 0.93f, 0.97f, basePaint.fA};
        bevelColor = {1.00f, 1.00f, 1.00f, basePaint.fA};
        sideColor = {0.42f, 0.46f, 0.54f, basePaint.fA};
    } else if (material == "Gold") {
        frontColor = {0.96f, 0.78f, 0.28f, basePaint.fA};
        bevelColor = {1.00f, 0.91f, 0.58f, basePaint.fA};
        sideColor = {0.56f, 0.38f, 0.08f, basePaint.fA};
    } else if (material == "Brushed Metal") {
        frontColor = {0.75f, 0.78f, 0.82f, basePaint.fA};
        bevelColor = {0.90f, 0.92f, 0.95f, basePaint.fA};
        sideColor = {0.34f, 0.37f, 0.42f, basePaint.fA};
    } else if (material == "Glass" || material == "Glossy / Glass") {
        frontColor = {0.82f, 0.94f, 1.00f, basePaint.fA * 0.78f};
        bevelColor = {0.96f, 1.00f, 1.00f, basePaint.fA * 0.94f};
        sideColor = {0.34f, 0.64f, 0.84f, basePaint.fA * 0.65f};
    } else if (material == "Carbon") {
        frontColor = {0.16f, 0.18f, 0.21f, basePaint.fA};
        bevelColor = {0.42f, 0.45f, 0.52f, basePaint.fA};
        sideColor = {0.07f, 0.08f, 0.10f, basePaint.fA};
    } else if (material == "Neon") {
        frontColor = {std::min(1.0f, basePaint.fR + 0.18f), std::min(1.0f, basePaint.fG + 0.22f), std::min(1.0f, basePaint.fB + 0.28f), basePaint.fA};
        bevelColor = {1.0f, 1.0f, 1.0f, basePaint.fA};
        sideColor = {basePaint.fR * 0.55f, basePaint.fG * 0.60f, std::min(1.0f, basePaint.fB * 0.75f + 0.15f), basePaint.fA};
    }
    Read3DColorOpt(layer, "frontColor", text.frontColorHex, t, &frontColor);
    Read3DColorOpt(layer, "bevelColor", text.bevelColorHex, t, &bevelColor);
    Read3DColorOpt(layer, "sideColor", text.sideColorHex, t, &sideColor);

    constexpr float kDeg2Rad = 3.14159265f / 180.0f;
    const float lx = std::sin(lightX * kDeg2Rad);
    const float ly = std::sin(lightY * kDeg2Rad);
    const float lz = std::max(0.25f, std::cos(lightX * kDeg2Rad) * std::cos(lightY * kDeg2Rad));
    const float lLen = std::sqrt(lx * lx + ly * ly + lz * lz);
    const SkV3 lightDir = {lx / lLen, ly / lLen, lz / lLen};
    SkV3 halfVec = {lightDir.x, lightDir.y, lightDir.z + 1.0f};
    const float hLen = halfVec.length();
    if (hLen > 1e-5f) halfVec = halfVec * (1.0f / hLen);

    const SkM44 turn = TurnMatrix(rotX, rotY, rotZ);
    const SkV4 rotatedForward = turn.map(0.0f, 0.0f, 1.0f, 0.0f);
    const bool frontFacing = rotatedForward.z >= -0.02f;
    const SkV3 faceNormal = {rotatedForward.x * (frontFacing ? 1.0f : -1.0f),
                             rotatedForward.y * (frontFacing ? 1.0f : -1.0f),
                             rotatedForward.z * (frontFacing ? 1.0f : -1.0f)};
    const float frontDiff = std::max(0.0f, faceNormal.x * lightDir.x + faceNormal.y * lightDir.y + faceNormal.z * lightDir.z);
    const float frontNH = std::max(0.0f, faceNormal.x * halfVec.x + faceNormal.y * halfVec.y + faceNormal.z * halfVec.z);
    const float specPow = 8.0f + metallic * 56.0f;
    const float envBoost = (envReflection || material == "Chrome" || material == "Liquid Chrome" || material == "Gold")
        ? (0.16f + 0.24f * metallic) * std::fabs(std::sin(faceNormal.x * 3.4f + faceNormal.y * 2.1f + lightX * 0.02f))
        : 0.0f;
    const float frontSpec = specular * std::pow(frontNH, specPow) * (0.35f + 0.65f * metallic) + envBoost;
    const float emissiveBoost = (material == "Neon") ? 0.35f : 0.0f;
    const float frontGain = (ambient + (1.0f - ambient) * frontDiff + emissiveBoost) * (1.0f + 0.25f * metallic);

    const SkPoint center = area.center();
    const float tanHalfFov = std::max(0.18f, std::tan(fov * 0.5f * kDeg2Rad));
    const float focal = std::max(220.0f, std::max(text.size * 7.5f, std::max(area.width(), area.height()) * 0.65f) / tanHalfFov);

    const int sliceCount = extrudeDepth > 0.5f ? std::clamp((int)std::ceil(extrudeDepth / 1.6f), 8, 42) : 1;
    const float zBack = -extrudeDepth * 0.5f;
    const float zFront = extrudeDepth * 0.5f;
    const bool hasBevel = bevelDepth > 0.1f && bevelStyle != "None";
    const int bevelSlices = (hasBevel && sliceCount > 2)
        ? std::min(sliceCount - 1, std::max(2, sliceCount / 4))
        : 0;

    auto drawSliceAt = [&](float z, const SkColor4f& sliceCol, float strokeExpand) {
        const SkM44 sliceM44 = SkM44::Translate(center.fX, center.fY, posZ) * turn * SkM44::Translate(-center.fX, -center.fY, z);
        SkMatrix proj;
        if (!Project3DSlice(sliceM44, area, focal, &proj)) return;
        canvas->save();
        canvas->concat(proj);
        SkPaint sp;
        sp.setAntiAlias(true);
        for (const PathItem& item : items) {
            SkColor4f col = sliceCol;
            if (item.tint.fA > 0.0f) {
                col.fR = col.fR * (1.0f - item.tint.fA) + item.tint.fR * item.tint.fA;
                col.fG = col.fG * (1.0f - item.tint.fA) + item.tint.fG * item.tint.fA;
                col.fB = col.fB * (1.0f - item.tint.fA) + item.tint.fB * item.tint.fA;
            }
            col.fA *= item.alpha;
            if (col.fA <= 0.002f) continue;
            sp.setColor4f(col);
            sp.setStyle(SkPaint::kFill_Style);
            canvas->drawPath(item.path, sp);
            if (strokeExpand > 0.05f) {
                sp.setStyle(SkPaint::kStroke_Style);
                sp.setStrokeWidth(strokeExpand);
                sp.setStrokeJoin(SkPaint::kRound_Join);
                canvas->drawPath(item.path, sp);
            }
        }
        canvas->restore();
    };

    const float sideRimDot = std::max(0.0f, lightDir.z * 0.65f + (rotatedForward.x * lightDir.x + rotatedForward.y * lightDir.y) * 0.35f);
    for (int step = 0; step < sliceCount; step++) {
        const int idx = frontFacing ? step : (sliceCount - 1 - step);
        const float u = sliceCount > 1 ? (float)idx / (float)(sliceCount - 1) : 1.0f;
        const float z = zBack + (zFront - zBack) * u;
        if (idx == sliceCount - 1) {
            const SkColor4f litFront = ShadeColor(frontColor, frontGain, frontSpec, 1.0f);
            drawSliceAt(z, litFront, 0.0f);
        } else if (bevelSlices > 0 && idx >= sliceCount - 1 - bevelSlices) {
            // bu goes from 0 (body edge) to 1 (front bevel face)
            const float bu = 1.0f - (float)(sliceCount - 1 - idx) / (float)bevelSlices;
            const float expand = bevelDepth * BevelScaleAt(bu, bevelStyle);
            const float bevelGain = ambient + (1.0f - ambient) * std::clamp(0.45f + 0.55f * sideRimDot + bu * 0.25f, 0.0f, 1.15f) + emissiveBoost * 0.5f;
            const float bevelSpec = frontSpec * (0.55f + 0.45f * bu);
            drawSliceAt(z, ShadeColor(bevelColor, bevelGain, bevelSpec, 1.0f), expand);
        } else {
            const float depthShade = 0.58f + 0.42f * u;
            const float sideGain = (ambient * 0.85f + (1.0f - ambient) * std::clamp(0.35f + 0.65f * sideRimDot, 0.0f, 1.0f) + emissiveBoost * 0.35f) * depthShade;
            const float sideSpec = specular * metallic * 0.28f * u + envBoost * 0.35f;
            drawSliceAt(z, ShadeColor(sideColor, sideGain, sideSpec, 1.0f), hasBevel ? bevelDepth : 0.6f);
        }
    }
}
}
bool TextAnimated(const Layer& layer) {
    if (!layer.text) return false;
    if (layer.text->enabled && (layer.text->enablePerCharacter3D || !layer.text->textAnimators.empty())) return true;
    return std::any_of(layer.effects.begin(), layer.effects.end(), [](const LayerEffect& e) { return !e.hidden && TextEffect(e.id) && e.id != "absent.fontweight" && e.id != "absent.textspacing"; });
}
SkPath TextGlyphPath(const Layer& layer, float t, int fps) {
    auto& text = *layer.text;
    layout(text);
    SkPathBuilder b;
    if (TextAnimated(layer)) {
        for (const Glyph& g : Animate(layer, t, fps)) {
            if (!(g.alpha > 0.002f) || Colored(g.font)) continue;
            SkMatrix m = SkMatrix::Translate(g.at.fX, g.at.fY);
            m.postConcat(g.matrix);
            if (g.part >= 0) b.addPath(g.piece, m);
            else if (auto path = g.font.getPath(g.id)) b.addPath(*path, m);
        }
        return b.detach();
    }
    EachGlyph(text, [&](const SkFont& font, SkGlyphID glyph, float x, float y) {
        if (Colored(font)) return;
        if (auto path = font.getPath(glyph)) b.addPath(*path, SkMatrix::Translate(x, y));
    });
    return b.detach();
}
SkPath TextHitPath(const Layer& layer, float t) {
    layout(*layer.text);
    if (!PathEffect(layer)) return TextPath(layer, t);
    SkPathBuilder b;
    for (const Glyph& g : Animate(layer, t, ProjectFps())) {
        if (!(g.alpha > 0.002f)) continue;
        SkFontMetrics metrics;
        g.font.getMetrics(&metrics);
        SkPoint q[4];
        SkRect::MakeLTRB(g.at.fX, g.at.fY + metrics.fAscent, g.at.fX + g.advance, g.at.fY + metrics.fDescent).toQuad(q);
        g.matrix.mapPoints(q);
        if ((q[1] - q[0]).cross(q[2] - q[1]) < 0) std::swap(q[1], q[3]);
        b.addPolygon({q, 4}, true);
    }
    SkPath path = b.detach();
    return path.isEmpty() ? TextPath(layer, t) : path;
}
sk_sp<SkImageFilter> AlightLift(const SkMatrix& m, SkPoint at) {
    if (!m.isScaleTranslate() || m.getScaleY() == 0) return nullptr;
    const float y = m.mapPoint(at).fY, lift = y - std::floor(y + 0.5f);
    if (std::fabs(lift) < 0.01f) return nullptr;
    return SkImageFilters::MatrixTransform(SkMatrix::Translate(0, lift / m.getScaleY()), SkSamplingOptions(SkFilterMode::kLinear), nullptr);
}
sk_sp<SkColorFilter> AlightEdges() {
    static const sk_sp<SkColorFilter> filter = SkRuntimeEffect::MakeForColorFilter(SkString("half4 main(half4 c) { return half4(c.rgb * c.a, c.a); }")).effect->makeColorFilter(nullptr);
    return filter;
}
void DrawText(SkCanvas* canvas, const Layer& layer, float t, const SkPaint& paint, int fps, TextPart part) {
    auto& text = *layer.text;
    layout(text);
    if (Read3DBool(layer, "3dEnabled", "enable3dText", t, text.enable3dText)) {
        if (part != TextPart::kColor) DrawText3D(canvas, layer, text, t, paint, fps);
        return;
    }
    if (const LayerEffect* e = layer.effect("absent.drawingprogress"); e && e->value("style", t, 0) >= 0.5f &&
        (e->value("start", t, 0) > 0 || e->value("end", t, 1) < 1)) {
        if (part == TextPart::kColor) return;
        SkPaint fill(paint);
        fill.setStyle(SkPaint::kFill_Style);
        fill.setAntiAlias(true);
        canvas->drawPath(DrawingProgressPath(layer, TextGlyphPath(layer, t, fps), t), fill);
        return;
    }
    if (TextAnimated(layer)) {
        const std::vector<Glyph> glyphs = Animate(layer, t, fps);
        const bool alight = layer.alight && part != TextPart::kColor;
        if (alight) {
            SkPaint edges;
            edges.setColorFilter(AlightEdges());
            if (text.androidLayout && !glyphs.empty()) edges.setImageFilter(AlightLift(canvas->getTotalMatrix(), glyphs[0].matrix.mapPoint(glyphs[0].at)));
            canvas->saveLayer(nullptr, &edges);
        }
        DrawGlyphs(canvas, glyphs, paint.getColor4f(), alight && part == TextPart::kAll ? TextPart::kPlain : part);
        if (alight) canvas->restore();
        if (alight && part == TextPart::kAll) DrawGlyphs(canvas, glyphs, paint.getColor4f(), TextPart::kColor);
        return;
    }
    if (part != TextPart::kColor) {
        SkPaint tint;
        const sk_sp<SkColorFilter> color = SkColorFilters::Blend(paint.getColor4f(), nullptr, SkBlendMode::kSrcIn);
        tint.setColorFilter(layer.alight ? AlightEdges()->makeComposed(color) : color);
        if (text.androidLayout) {
            SkPoint first = {0, 0};
            bool found = false;
            EachGlyph(text, [&](const SkFont&, SkGlyphID, float x, float y) {
                if (!found) first = {x, y};
                found = true;
            });
            if (found) tint.setImageFilter(AlightLift(canvas->getTotalMatrix(), first));
        }
        const float scale = canvas->getTotalMatrix().getMinScale();
        if (scale > 0) {
            const float room = 2 / scale;
            const SkRect area = InkBounds(text).makeOutset(room, room);
            canvas->saveLayer(&area, &tint);
        } else {
            canvas->saveLayer(nullptr, &tint);
        }
        SkPaint white;
        white.setColor(SK_ColorWHITE);
        DrawRuns(canvas, text, false, white);
        canvas->restore();
    }
    if (part != TextPart::kPlain) DrawRuns(canvas, text, true, paint);
}
sk_sp<SkTypeface> MonoFace(int32_t character) {
    static const sk_sp<SkTypeface> mono = [] {
        for (const char* family : {"monospace", "Menlo", "Courier New"}) {
            if (sk_sp<SkTypeface> face = systemFonts()->matchFamilyStyle(family, SkFontStyle())) return face;
        }
        return systemFonts()->legacyMakeTypeface(nullptr, SkFontStyle());
    }();
    if (!mono || mono->unicharToGlyph(character)) return mono;
    static std::mutex lock;
    static std::map<int32_t, sk_sp<SkTypeface>> fallbacks;
    std::lock_guard<std::mutex> hold(lock);
    if (fallbacks.size() >= 1024) fallbacks.clear();
    auto [entry, fresh] = fallbacks.try_emplace(character, mono);
    if (fresh) {
        if (sk_sp<SkTypeface> face = systemFonts()->matchFamilyStyleCharacter("monospace", SkFontStyle(), nullptr, 0, character)) entry->second = face;
    }
    return entry->second;
}
SkRect TextInkBounds(const Layer& layer) {
    auto& text = *layer.text;
    layout(text);
    SkRect bounds = InkBounds(text);
    if (text.enable3dText || layer.prop("3dEnabled") || layer.prop("enable3dText")) {
        const float pad = std::max(text.size * 2.0f, text.extrusionDepth + text.bevelDepth) + 64.0f;
        bounds.outset(pad, pad);
    }
    if (const LayerEffect* pro = layer.effect("absent.texttransformpro"); pro && !pro->hidden) {
        bounds.outset(240.0f, 240.0f);
    }
    if (const LayerEffect* rn = layer.effect("absent.ransomnote"); rn && !rn->hidden) {
        bounds.outset(240.0f, 240.0f);
    }
    return bounds;
}
}
