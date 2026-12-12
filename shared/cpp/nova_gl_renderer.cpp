#include "nova_gl_renderer.h"

#ifdef __ANDROID__

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <mutex>
#include <unordered_map>

#define NOVA_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "NovaGL", __VA_ARGS__)

namespace nova_gl {

namespace {

struct TexInfo {
    GLuint texId = 0;
    int width = 0;
    int height = 0;
};

struct FboInfo {
    GLuint fboId = 0;
    GLuint texId = 0;
    int width = 0;
    int height = 0;
};

struct PoolKey {
    std::string name;
    int scaleMilli = 1000;
    bool operator==(const PoolKey& o) const {
        return scaleMilli == o.scaleMilli && name == o.name;
    }
};

struct PoolKeyHash {
    size_t operator()(const PoolKey& k) const {
        return std::hash<std::string>{}(k.name) ^ (std::hash<int>{}(k.scaleMilli) << 1);
    }
};

class EglContextGuard {
public:
    EglContextGuard() {
        prevDisplay_ = eglGetCurrentDisplay();
        prevContext_ = eglGetCurrentContext();
        prevDraw_ = eglGetCurrentSurface(EGL_DRAW);
        prevRead_ = eglGetCurrentSurface(EGL_READ);

        if (prevContext_ != EGL_NO_CONTEXT && prevDisplay_ != EGL_NO_DISPLAY) {
            reused_ = true;
            valid_ = true;
            return;
        }

        display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display_ == EGL_NO_DISPLAY) return;
        if (!eglInitialize(display_, nullptr, nullptr)) return;

        const EGLint cfgAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_NONE
        };
        EGLConfig cfg = nullptr;
        EGLint numCfg = 0;
        if (!eglChooseConfig(display_, cfgAttribs, &cfg, 1, &numCfg) || numCfg < 1) {
            return;
        }

        const EGLint pbufAttribs[] = {
            EGL_WIDTH, 1,
            EGL_HEIGHT, 1,
            EGL_NONE
        };
        surface_ = eglCreatePbufferSurface(display_, cfg, pbufAttribs);
        if (surface_ == EGL_NO_SURFACE) return;

        const EGLint ctxAttribs[] = {
            EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL_NONE
        };
        context_ = eglCreateContext(display_, cfg, EGL_NO_CONTEXT, ctxAttribs);
        if (context_ == EGL_NO_CONTEXT) return;

        if (!eglMakeCurrent(display_, surface_, surface_, context_)) return;
        valid_ = true;
    }

    ~EglContextGuard() {
        if (!reused_ && display_ != EGL_NO_DISPLAY) {
            eglMakeCurrent(display_,
                           prevDraw_ != EGL_NO_SURFACE ? prevDraw_ : EGL_NO_SURFACE,
                           prevRead_ != EGL_NO_SURFACE ? prevRead_ : EGL_NO_SURFACE,
                           prevContext_ != EGL_NO_CONTEXT ? prevContext_ : EGL_NO_CONTEXT);
            if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
            if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
        }
    }

    bool valid() const { return valid_; }

private:
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLSurface surface_ = EGL_NO_SURFACE;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLDisplay prevDisplay_ = EGL_NO_DISPLAY;
    EGLContext prevContext_ = EGL_NO_CONTEXT;
    EGLSurface prevDraw_ = EGL_NO_SURFACE;
    EGLSurface prevRead_ = EGL_NO_SURFACE;
    bool reused_ = false;
    bool valid_ = false;
};

class RendererState {
public:
    ~RendererState() { release(); }

    void release() {
        for (auto& kv : fboPool_) {
            if (kv.second.fboId) glDeleteFramebuffers(1, &kv.second.fboId);
            if (kv.second.texId) glDeleteTextures(1, &kv.second.texId);
        }
        fboPool_.clear();
        for (auto& kv : programs_) {
            if (kv.second) glDeleteProgram(kv.second);
        }
        programs_.clear();
        if (vbo_) {
            glDeleteBuffers(1, &vbo_);
            vbo_ = 0;
        }
    }

    GLuint getOrCompileProgram(const std::string& vertSrc, const std::string& fragSrc) {
        const std::string key = vertSrc + "\n---\n" + fragSrc;
        auto it = programs_.find(key);
        if (it != programs_.end()) return it->second;

        GLuint vs = compileShader(GL_VERTEX_SHADER, vertSrc);
        if (!vs) return 0;
        GLuint fs = compileShader(GL_FRAGMENT_SHADER, fragSrc);
        if (!fs) {
            glDeleteShader(vs);
            return 0;
        }
        GLuint prog = glCreateProgram();
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        glDeleteShader(vs);
        glDeleteShader(fs);

        GLint linked = 0;
        glGetProgramiv(prog, GL_LINK_STATUS, &linked);
        if (!linked) {
            char logBuf[512];
            glGetProgramInfoLog(prog, sizeof(logBuf), nullptr, logBuf);
            NOVA_LOGE("Program link failed: %s", logBuf);
            glDeleteProgram(prog);
            return 0;
        }
        programs_[key] = prog;
        return prog;
    }

    FboInfo getOrCreateFbo(const std::string& name, float scale, int w, int h) {
        PoolKey key{name, static_cast<int>(std::lround(scale * 1000.0f))};
        auto it = fboPool_.find(key);
        if (it != fboPool_.end() && it->second.width == w && it->second.height == h) {
            return it->second;
        }
        if (it != fboPool_.end()) {
            if (it->second.fboId) glDeleteFramebuffers(1, &it->second.fboId);
            if (it->second.texId) glDeleteTextures(1, &it->second.texId);
            fboPool_.erase(it);
        }

        GLuint tex = 0;
        glGenTextures(1, &tex);
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_2D, 0);

        GLuint fbo = 0;
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);

        FboInfo info{fbo, tex, w, h};
        fboPool_[key] = info;
        return info;
    }

    GLuint ensureQuadVbo() {
        if (vbo_) return vbo_;
        static const float kQuad[] = {
            -1.f, -1.f,
             1.f, -1.f,
            -1.f,  1.f,
             1.f,  1.f,
        };
        glGenBuffers(1, &vbo_);
        glBindBuffer(GL_ARRAY_BUFFER, vbo_);
        glBufferData(GL_ARRAY_BUFFER, sizeof(kQuad), kQuad, GL_STATIC_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        return vbo_;
    }

private:
    static GLuint compileShader(GLenum type, const std::string& src) {
        GLuint s = glCreateShader(type);
        const char* cstr = src.c_str();
        glShaderSource(s, 1, &cstr, nullptr);
        glCompileShader(s);
        GLint ok = 0;
        glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
        if (!ok) {
            char logBuf[512];
            glGetShaderInfoLog(s, sizeof(logBuf), nullptr, logBuf);
            NOVA_LOGE("Shader compile failed: %s", logBuf);
            glDeleteShader(s);
            return 0;
        }
        return s;
    }

    std::unordered_map<PoolKey, FboInfo, PoolKeyHash> fboPool_;
    std::unordered_map<std::string, GLuint> programs_;
    GLuint vbo_ = 0;
};

std::string BuildVertexShader() {
    return
        "#version 300 es\n"
        "in vec2 aPosition;\n"
        "out vec2 vTexCoord;\n"
        "void main() {\n"
        "    vTexCoord = aPosition * 0.5 + 0.5;\n"
        "    gl_Position = vec4(aPosition, 0.0, 1.0);\n"
        "}\n";
}

std::string BuildFragmentShader(
    const PassConfig& pass,
    const std::map<std::string, ParamValue>& params) {
    // If the shader already starts with #version, use it directly.
    if (pass.fragmentBody.find("#version") != std::string::npos) {
        return pass.fragmentBody;
    }

    std::string hdr =
        "#version 300 es\n"
        "precision highp float;\n"
        "in vec2 vTexCoord;\n"
        "out vec4 fragColor;\n"
        "uniform int acPass;\n"
        "uniform vec2 acResolution;\n"
        "uniform vec2 acScreenSize;\n"
        "uniform float acEscalaDePixel;\n"
        "uniform vec2 acScreenNorm;\n"
        "uniform float acTime;\n"
        "uniform float audio_level;\n"
        "uniform vec2 uResolution;\n"
        "uniform vec2 uInputResolution;\n";

    for (const auto& buf : pass.inputBuffers) {
        hdr += "uniform sampler2D u_" + buf + ";\n";
    }
    if (pass.inputBuffers.empty()) {
        hdr += "uniform sampler2D u_input;\n";
    }

    for (const auto& kv : params) {
        if (kv.first == "acTime" || kv.first == "audio_level" ||
            kv.first == "acPass" || kv.first == "acResolution" ||
            kv.first == "acScreenSize" || kv.first == "acEscalaDePixel" ||
            kv.first == "acScreenNorm" || kv.first == "uResolution" ||
            kv.first == "uInputResolution") {
            continue;
        }
        const char* typeStr = "float";
        switch (kv.second.type) {
            case ParamValue::FLOAT: typeStr = "float"; break;
            case ParamValue::VEC2:  typeStr = "vec2";  break;
            case ParamValue::VEC3:  typeStr = "vec3";  break;
            case ParamValue::VEC4:  typeStr = "vec4";  break;
            case ParamValue::INT:   typeStr = "int";   break;
        }
        hdr += std::string("uniform ") + typeStr + " " + kv.first + ";\n";
    }

    if (pass.fragmentBody.find("void main") != std::string::npos) {
        return hdr + pass.fragmentBody;
    }
    return hdr + "void main() {\n" + pass.fragmentBody + "\n}\n";
}

void BindParams(GLuint prog, const std::map<std::string, ParamValue>& params) {
    for (const auto& kv : params) {
        GLint loc = glGetUniformLocation(prog, kv.first.c_str());
        if (loc < 0) continue;
        switch (kv.second.type) {
            case ParamValue::FLOAT: glUniform1f(loc, kv.second.f[0]); break;
            case ParamValue::VEC2:  glUniform2f(loc, kv.second.f[0], kv.second.f[1]); break;
            case ParamValue::VEC3:  glUniform3f(loc, kv.second.f[0], kv.second.f[1], kv.second.f[2]); break;
            case ParamValue::VEC4:  glUniform4f(loc, kv.second.f[0], kv.second.f[1], kv.second.f[2], kv.second.f[3]); break;
            case ParamValue::INT:   glUniform1i(loc, kv.second.i); break;
        }
    }
}

} // namespace

bool RenderMultiPass(
    int width,
    int height,
    const uint8_t* inputRgba,
    const std::vector<PassConfig>& passes,
    const std::map<std::string, ParamValue>& params,
    std::vector<uint8_t>& outputRgba) {
    if (width <= 0 || height <= 0 || !inputRgba || passes.empty()) return false;

    static std::mutex sMutex;
    std::lock_guard<std::mutex> lock(sMutex);

    EglContextGuard egl;
    if (!egl.valid()) return false;

    static RendererState sState;
    GLuint vbo = sState.ensureQuadVbo();
    if (!vbo) return false;

    // Upload input texture
    GLuint inputTex = 0;
    glGenTextures(1, &inputTex);
    glBindTexture(GL_TEXTURE_2D, inputTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, inputRgba);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_2D, 0);

    std::unordered_map<std::string, TexInfo> buffers;
    buffers["input"] = TexInfo{inputTex, width, height};

    glDisable(GL_DEPTH_TEST);
    glDisable(GL_BLEND);

    const std::string vertSrc = BuildVertexShader();
    FboInfo lastFbo{};

    for (size_t i = 0; i < passes.size(); ++i) {
        const PassConfig& pass = passes[i];
        const int scaledW = std::max(1, static_cast<int>(std::lround(width * pass.scale)));
        const int scaledH = std::max(1, static_cast<int>(std::lround(height * pass.scale)));

        const std::string fragSrc = BuildFragmentShader(pass, params);
        GLuint prog = sState.getOrCompileProgram(vertSrc, fragSrc);
        if (!prog) {
            glDeleteTextures(1, &inputTex);
            return false;
        }

        FboInfo fbo = sState.getOrCreateFbo(pass.outputBuffer, pass.scale, scaledW, scaledH);
        lastFbo = fbo;

        glBindFramebuffer(GL_FRAMEBUFFER, fbo.fboId);
        glViewport(0, 0, scaledW, scaledH);
        glClearColor(0.f, 0.f, 0.f, 0.f);
        glClear(GL_COLOR_BUFFER_BIT);

        glUseProgram(prog);

        // Built-in Nova uniforms
        if (GLint loc = glGetUniformLocation(prog, "acPass"); loc >= 0) glUniform1i(loc, static_cast<int>(i));
        if (GLint loc = glGetUniformLocation(prog, "acResolution"); loc >= 0) glUniform2f(loc, static_cast<float>(scaledW), static_cast<float>(scaledH));
        if (GLint loc = glGetUniformLocation(prog, "acScreenSize"); loc >= 0) glUniform2f(loc, static_cast<float>(width), static_cast<float>(height));
        if (GLint loc = glGetUniformLocation(prog, "acEscalaDePixel"); loc >= 0) glUniform1f(loc, pass.scale);
        if (GLint loc = glGetUniformLocation(prog, "acScreenNorm"); loc >= 0) glUniform2f(loc, 1.0f / scaledW, 1.0f / scaledH);
        if (GLint loc = glGetUniformLocation(prog, "acTime"); loc >= 0) glUniform1f(loc, 0.0f);
        if (GLint loc = glGetUniformLocation(prog, "audio_level"); loc >= 0) glUniform1f(loc, 0.0f);
        if (GLint loc = glGetUniformLocation(prog, "uResolution"); loc >= 0) glUniform2f(loc, static_cast<float>(scaledW), static_cast<float>(scaledH));
        if (GLint loc = glGetUniformLocation(prog, "uInputResolution"); loc >= 0) glUniform2f(loc, static_cast<float>(width), static_cast<float>(height));

        BindParams(prog, params);

        int unit = 0;
        if (pass.inputBuffers.empty()) {
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, inputTex);
            if (GLint loc = glGetUniformLocation(prog, "u_input"); loc >= 0) glUniform1i(loc, 0);
            unit = 1;
        } else {
            for (const auto& bufName : pass.inputBuffers) {
                auto it = buffers.find(bufName);
                if (it == buffers.end()) continue;
                glActiveTexture(GL_TEXTURE0 + unit);
                glBindTexture(GL_TEXTURE_2D, it->second.texId);
                std::string uName = "u_" + bufName;
                if (GLint loc = glGetUniformLocation(prog, uName.c_str()); loc >= 0) {
                    glUniform1i(loc, unit);
                }
                ++unit;
            }
        }

        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        GLint posLoc = glGetAttribLocation(prog, "aPosition");
        if (posLoc >= 0) {
            glEnableVertexAttribArray(posLoc);
            glVertexAttribPointer(posLoc, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            glDisableVertexAttribArray(posLoc);
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0);

        for (int u = 0; u < unit; ++u) {
            glActiveTexture(GL_TEXTURE0 + u);
            glBindTexture(GL_TEXTURE_2D, 0);
        }
        glUseProgram(0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);

        buffers[pass.outputBuffer] = TexInfo{fbo.texId, scaledW, scaledH};
    }

    outputRgba.resize(static_cast<size_t>(lastFbo.width) * lastFbo.height * 4);
    glBindFramebuffer(GL_FRAMEBUFFER, lastFbo.fboId);
    glViewport(0, 0, lastFbo.width, lastFbo.height);
    glReadPixels(0, 0, lastFbo.width, lastFbo.height, GL_RGBA, GL_UNSIGNED_BYTE, outputRgba.data());
    glBindFramebuffer(GL_FRAMEBUFFER, 0);

    glDeleteTextures(1, &inputTex);
    return true;
}

} // namespace nova_gl

#else

namespace nova_gl {

bool RenderMultiPass(
    int,
    int,
    const uint8_t*,
    const std::vector<PassConfig>&,
    const std::map<std::string, ParamValue>&,
    std::vector<uint8_t>&) {
    return false;
}

} // namespace nova_gl

#endif // __ANDROID__
