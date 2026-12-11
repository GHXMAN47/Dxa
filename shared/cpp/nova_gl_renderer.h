#pragma once

#include <cstdint>
#include <map>
#include <string>
#include <vector>

namespace nova_gl {

struct PassConfig {
    std::string name;
    std::string fragmentBody; // GLSL fragment shader body or full shader
    std::vector<std::string> inputBuffers;
    std::string outputBuffer;
    float scale = 1.0f;
};

struct ParamValue {
    enum Type { FLOAT, VEC2, VEC3, VEC4, INT };
    Type type = FLOAT;
    float f[4] = {0.f, 0.f, 0.f, 0.f};
    int i = 0;
};

// Renders a multi-pass Nova XML effect using OpenGL ES 3.0.
// inputRgba: width * height * 4 bytes (RGBA8888, unpremultiplied or premultiplied as provided).
// outputRgba: resized to width * height * 4 bytes on success.
// Returns true on success, false if GL/EGL is unavailable or rendering fails.
bool RenderMultiPass(
    int width,
    int height,
    const uint8_t* inputRgba,
    const std::vector<PassConfig>& passes,
    const std::map<std::string, ParamValue>& params,
    std::vector<uint8_t>& outputRgba);

} // namespace nova_gl
