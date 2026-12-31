// From tests/: c++ -std=c++17 -O2 burst_test.cpp -o burst_test && ./burst_test
#include "../app/src/main/cpp/burst.h"
#include <cstdio>
#include <cstring>

// Deliberately include partial tiles and a canary after the NV21 chroma.
constexpr int W = 198, H = 146, N = W * H, bytes = N + N / 2 + 32;
static uint8_t frames[3][bytes], originals[3][bytes];
static unsigned seed = 420;

static void require(bool condition, const char* label) {
    if (!condition) { std::fprintf(stderr, "FAIL: %s\n", label); std::exit(1); }
}

static int merge() {
    std::memcpy(originals, frames, sizeof frames);
    int ref = sana::mergeBurst(frames[0], frames[1], frames[2], W, H);
    require(ref >= 0 && ref <= 2, "reference index");
    for (int i = 0; i < 3; ++i) {
        int begin = i == ref ? N : 0;
        require(!std::memcmp(frames[i] + begin, originals[i] + begin, bytes - begin),
                "other frames, chroma and trailing guard unchanged");
    }
    return ref;
}

static int scene(int x, int y) {
    return 55 + ((x / 9 * 31 + y / 11 * 59 + x / 9 * (y / 11) * 17) % 145);
}

static void testNoise(bool shifted) {
    const int d = shifted ? 4 : 0;
    for (int f = 0; f < 3; ++f) {
        std::memset(frames[f], 110 + f, bytes);
        for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
            seed = seed * 1664525u + 1013904223u;
            const int noise = int((seed >> 16) % 13) - 6;
            frames[f][y*W+x] = (shifted ? scene(x + f*d, y + (2-f)*d) : 80) + noise;
        }
    }
    int ref = merge();
    long long before = 0, after = 0;
    for (int y = 16; y < H-16; ++y) for (int x = 16; x < W-16; ++x) {
        int trueY = shifted ? scene(x + ref*d, y + (2-ref)*d) : 80;
        int a = originals[ref][y*W+x] - trueY, b = frames[ref][y*W+x] - trueY;
        before += a*a;
        after += b*b;
    }
    std::printf("%s: MSE ratio %.4f\n", shifted ? "shifted" : "static", double(after)/before);
    require(after * 100 <= before * 64, "at least 20 percent RMS noise reduction");
}

int main() {
    testNoise(false);
    testNoise(true);
    // A hard edge in the middle of a tile must survive without a halo.
    for (auto& f : frames) for (int i = 0; i < N; ++i)
        f[i] = i % W < 103 ? 32 : 215;
    int ref = merge();
    require(!std::memcmp(frames[ref], originals[ref], N), "static edge");
    // Nonoverlapping subject positions beyond the alignment search range.
    for (int f = 0; f < 3; ++f) {
        std::memset(frames[f], 42, N);
        for (int y = 37; y < 93; ++y)
            std::memset(frames[f] + y*W + 19 + 61*f, 197, 34);
    }
    ref = merge();
    require(!std::memcmp(frames[ref], originals[ref], N), "no ghost subject");
    std::puts("burst tests passed");
}
