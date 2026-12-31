#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace sana {

// Standard sRGB transfer curve with a 12-bit lookup domain for the preview.
inline uint32_t previewChannel(float linear) {
    static const auto lut = [] {
        std::array<uint8_t, 4097> values{};
        for (int i = 0; i <= 4096; ++i) {
            const float x = i / 4096.f;
            const float y = x <= 0.0031308f ? 12.92f * x
                : 1.055f * std::pow(x, 1.f / 2.4f) - 0.055f;
            values[i] = static_cast<uint8_t>(std::lround(255.f * y));
        }
        return values;
    }();
    if (!(linear > 0)) return 0;
    if (linear >= 1) return 255;
    return lut[static_cast<int>(linear * 4096.f + 0.5f)];
}

// Full sensor origin, native-endian RAW_SENSOR. Site arrays are raster ordered
// (top left, top right, bottom left, bottom right). Matrix is row-major.
inline bool rawPreview(const uint8_t* raw, size_t bytes, int stride, int w, int h,
                       int cfa, const float* black, float white, const float* gains,
                       const float* matrix, int32_t* argb, size_t capacity) {
    if (!raw || !black || !gains || !matrix || !argb || cfa < 0 || cfa > 3 ||
        w < 2 || h < 2 || ((w | h) & 1) || stride < int64_t(w) * 2 ||
        uint64_t(h - 1) * stride + uint64_t(w) * 2 > bytes ||
        uint64_t(w / 2) * (h / 2) > capacity ||
        !(white > 0 && white <= 65535)) return false;
    float scale[4];
    for (int i = 0; i < 4; ++i) {
        if (!(black[i] >= 0 && black[i] < white && gains[i] > 0) ||
            !std::isfinite(gains[i])) return false;
        scale[i] = gains[i] / (white - black[i]);
        if (!std::isfinite(scale[i])) return false;
    }
    for (int i = 0; i < 9; ++i) if (!std::isfinite(matrix[i])) return false;

    // RGGB, GRBG, GBRG, BGGR have the red sample at index cfa.
    const auto sample = [&](const uint8_t* p, int site) {
        uint16_t value;
        std::memcpy(&value, p, sizeof(value));
        return std::max(0.f, std::min(float(value), white) - black[site]) * scale[site];
    };
    for (int y = 0; y < h; y += 2) {
        const auto* top = raw + size_t(y) * stride;
        const auto* bottom = top + stride;
        for (int x = 0; x < w; x += 2) {
            const int off = 2 * x;
            const float cell[] = {sample(top + off, 0), sample(top + off + 2, 1),
                                  sample(bottom + off, 2), sample(bottom + off + 2, 3)};
            const float r = cell[cfa], b = cell[cfa ^ 3];
            const float g = (cell[cfa ^ 1] + cell[cfa ^ 2]) * 0.5f;
            const auto channel = [&](int k) {
                return previewChannel(matrix[k] * r + matrix[k + 1] * g + matrix[k + 2] * b);
            };
            *argb++ = static_cast<int32_t>(0xff000000u | (channel(0) << 16) |
                                           (channel(3) << 8) | channel(6));
        }
    }
    return true;
}

} // namespace sana
