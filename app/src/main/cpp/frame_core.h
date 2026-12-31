#pragma once

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace sana {

// The last row may end immediately after the last sample. U and V may overlap.
struct Plane {
    const uint8_t* data;
    size_t length;
    int row, pixel;

    bool covers(int width, int height) const {
        if (!data || pixel < 1 || row < 1 || width < 1 || height < 1) return false;
        const uint64_t span = uint64_t(width - 1) * pixel + 1;
        return span <= uint64_t(row) && uint64_t(height - 1) * row + span <= length;
    }
};

// A small midtone lift and a gradual shoulder. This operates on rendered
// luma only. Already clipped highlights cannot be reconstructed.
constexpr auto toneTable() {
    std::array<uint8_t, 256> values{};
    for (int i = 0; i < 256; ++i) {
        const double t = i / 255.0;
        const double cube = t * t * t;
        const double shift = 4 * t * (1 - t) * (6 * t - 1.5) - 4 * cube * cube;
        values[i] = static_cast<uint8_t>(i + shift + 0.5);
    }
    return values;
}
inline constexpr auto kNatural = toneTable();

// Rotate on the way into the encoder buffer. Tiling bounds the write
// working set for portrait frames, which are normally transposed.
template<int Degrees, bool Chroma>
inline void copySamples(Plane first, Plane second, int width, int height,
                        bool natural, uint8_t* dst) {
    constexpr int tile = Degrees == 90 || Degrees == 270 ? 32 : 256;
    for (int top = 0; top < height; top += tile) {
        for (int left = 0; left < width; left += tile) {
            const int bottom = std::min(top + tile, height);
            const int right = std::min(left + tile, width);
            for (int y = top; y < bottom; ++y) {
                const auto* a = first.data + size_t(y) * first.row;
                const auto* b = second.data + size_t(y) * second.row;
                if constexpr (!Chroma && Degrees == 0) {
                    if (!natural && first.pixel == 1) {
                        std::memcpy(dst + size_t(y) * width + left, a + left, right - left);
                        continue;
                    }
                }
                for (int x = left; x < right; ++x) {
                    size_t index;
                    if constexpr (Degrees == 0) index = size_t(y) * width + x;
                    if constexpr (Degrees == 90) index = size_t(x) * height + (height - 1 - y);
                    if constexpr (Degrees == 180) index = size_t(height - 1 - y) * width + (width - 1 - x);
                    if constexpr (Degrees == 270) index = size_t(width - 1 - x) * height + y;
                    const auto value = a[size_t(x) * first.pixel];
                    if constexpr (Chroma) {
                        dst[index * 2] = value;
                        dst[index * 2 + 1] = b[size_t(x) * second.pixel];
                    } else {
                        dst[index] = natural ? kNatural[value] : value;
                    }
                }
            }
        }
    }
}

template<int Degrees>
inline void rotate(Plane y, Plane u, Plane v, int w, int h, bool natural, uint8_t* dst) {
    copySamples<Degrees, false>(y, y, w, h, natural, dst);
    copySamples<Degrees, true>(v, u, w / 2, h / 2, false, dst + size_t(w) * h);
}

inline bool pack(Plane y, Plane u, Plane v, int w, int h,
                 int rotation, bool natural, uint8_t* dst, size_t capacity) {
    // Width and height are also bounded by the JPEG SOF dimension fields.
    if (!dst || w < 2 || h < 2 || w > 65535 || h > 65535 || (w | h) & 1 ||
        uint64_t(w) * h * 3 / 2 > capacity || !y.covers(w, h) ||
        !u.covers(w / 2, h / 2) || !v.covers(w / 2, h / 2)) return false;
    switch (rotation) {
        case 0: rotate<0>(y, u, v, w, h, natural, dst); break;
        case 90: rotate<90>(y, u, v, w, h, natural, dst); break;
        case 180: rotate<180>(y, u, v, w, h, natural, dst); break;
        case 270: rotate<270>(y, u, v, w, h, natural, dst); break;
        default: return false;
    }
    return true;
}

} // namespace sana
