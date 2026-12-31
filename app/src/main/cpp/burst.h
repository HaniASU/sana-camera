#pragma once

#include <algorithm>
#include <cstdint>
#include <cstdlib>

namespace sana {
namespace burst {

// Prefer coherent edges over isolated noise spikes. Cap strong edges so
// a single specular highlight cannot dominate the whole frame's score.
inline int64_t sharpness(const uint8_t* src, int w, int h) {
    int64_t sum = 0;
    for (int y = 1; y < h - 1; y += 4) {
        for (int x = 1; x < w - 1; x += 4) {
            const auto* p = src + y * w + x;
            const int dx = p[1] + p[1 + w] - p[-1] - p[w - 1];
            const int dy = p[w] + p[w + 1] - p[-w] - p[1 - w];
            sum += std::clamp(std::abs(dx) + std::abs(dy) - 16, 0, 200);
        }
    }
    return sum;
}

struct Match {
    const uint8_t* pixels;
    int confidence;
};

// Coarse-to-fine integer translation, with no search outside the image.
// A small displacement penalty breaks ties in flat or repeated patterns.
inline Match align(const uint8_t* ref, const uint8_t* other, int w, int h,
                   int x, int y, int tw, int th) {
    int dx = 0, dy = 0;
    for (int step = 4; step > 0; step /= 2) {
        const int cx = dx, cy = dy;
        const int radius = step == 4 ? 8 : step;
        const int stride = step == 4 ? 4 : 2;
        const int count = ((tw + stride - 1) / stride) * ((th + stride - 1) / stride);
        int best = 0x7fffffff;
        for (int j = cy - radius; j <= cy + radius; j += step) {
            if (y + j < 0 || y + j + th > h) continue;
            for (int i = cx - radius; i <= cx + radius; i += step) {
                if (x + i < 0 || x + i + tw > w) continue;
                const auto* p = other + ((y + j) * w + x + i);
                int sad = 0;
                for (int v = 0; v < th; v += stride) {
                    for (int u = 0; u < tw; u += stride) {
                        const int k = v * w + u;
                        sad += std::abs(ref[k] - p[k]);
                    }
                }
                const int score = sad * 8 + count * (std::abs(i) + std::abs(j));
                if (score < best) { best = score; dx = i; dy = j; }
            }
        }
    }
    const auto* p = other + ((y + dy) * w + x + dx);
    int sad = 0, bias = 0, outliers = 0;
    for (int v = 0; v < th; ++v) {
        for (int u = 0; u < tw; ++u) {
            const int k = v * w + u;
            const int d = ref[k] - p[k];
            sad += std::abs(d);
            bias += d;
            outliers += std::abs(d) > 24;
        }
    }
    const int n = tw * th;
    if (outliers * 8 > n || std::abs(bias) > 7 * n) return {p, 0};
    return {p, std::clamp(16 - sad / n, 0, 8)};
}

} // namespace burst

// Three equal-exposure NV21 buffers. Only the reference luma is written.
// Each disjoint tile is matched before its first write, so all comparisons
// use original pixels without allocating a fourth image.
inline int mergeBurst(uint8_t* a, uint8_t* b, uint8_t* c, int width, int height) {
    uint8_t* frames[] = {a, b, c};
    int ref = 0;
    int64_t best = -1;
    for (int i = 0; i < 3; ++i) {
        const auto score = burst::sharpness(frames[i], width, height);
        if (score > best) { best = score; ref = i; }
    }
    constexpr int tile = 16;
    for (int y = 0; y < height; y += tile) {
        for (int x = 0; x < width; x += tile) {
            const int tw = std::min(tile, width - x), th = std::min(tile, height - y);
            auto* dst = frames[ref] + y * width + x;
            const auto p = burst::align(dst, frames[(ref + 1) % 3], width, height, x, y, tw, th);
            const auto q = burst::align(dst, frames[(ref + 2) % 3], width, height, x, y, tw, th);
            if (!p.confidence && !q.confidence) continue;
            for (int v = 0; v < th; ++v) {
                for (int u = 0; u < tw; ++u) {
                    const int k = v * width + u;
                    const int r = dst[k], s = p.pixels[k], t = q.pixels[k];
                    const int ws = p.confidence * std::clamp(24 - std::abs(r - s), 0, 16);
                    const int wt = q.confidence * std::clamp(24 - std::abs(r - t), 0, 16);
                    const int total = 128 + ws + wt;
                    dst[k] = static_cast<uint8_t>((128 * r + ws * s + wt * t + total / 2) / total);
                }
            }
        }
    }
    return ref;
}

} // namespace sana
