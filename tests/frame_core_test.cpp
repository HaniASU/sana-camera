// Run from tests/ with a C++17 compiler, e.g. c++ -std=c++17 frame_core_test.cpp -o frame_test
#include "../app/src/main/cpp/frame_core.h"
#include <cassert>
#include <cstdio>

int main() {
    // 4x2, two bytes of row padding, VU interleaved, no final-row padding.
    const uint8_t y[] = {1,2,3,4,0,0,5,6,7,8};
    const uint8_t vu[] = {9,10,11,12};
    sana::Plane luma{y, sizeof(y), 6, 1};
    sana::Plane u{vu + 1, 3, 4, 2}, v{vu, 4, 4, 2};
    const uint8_t expected[][12] = {
        {1,2,3,4,5,6,7,8,9,10,11,12},
        {5,1,6,2,7,3,8,4,9,10,11,12},
        {8,7,6,5,4,3,2,1,11,12,9,10},
        {4,8,3,7,2,6,1,5,11,12,9,10},
    };
    uint8_t out[12]{};
    for (int turn = 0; turn < 4; ++turn) {
        assert(sana::pack(luma, u, v, 4, 2, turn * 90, false, out, sizeof(out)));
        assert(std::memcmp(out, expected[turn], sizeof(out)) == 0);
    }
    // Planar chroma with different row pitches, including a cropped view.
    const uint8_t cb[] = {0,10,0,0,12};
    const uint8_t cr[] = {9,0,11};
    assert(sana::pack({y,8,2,1}, {cb + 1,4,3,1}, {cr,3,2,1}, 2, 4, 90, true, out, 12));
    assert(std::memcmp(out + 8, expected[2] + 8, 4) == 0);
    for (int i = 0; i < 256; ++i) {
        assert(sana::kNatural[i] >= i - 4 && sana::kNatural[i] <= i + 4);
        if (i) assert(sana::kNatural[i] >= sana::kNatural[i - 1]);
    }
    assert(sana::kNatural[128] > 128 && sana::kNatural[255] < 255);
    assert(!sana::pack(luma, u, v, 4, 2, 45, false, out, 12));
    assert(!sana::pack(luma, u, v, 4, 2, 0, false, out, 11));
    assert(!sana::pack(luma, u, v, 3, 2, 0, false, out, 12));
    assert(!sana::pack(luma, {vu+1,2,4,2}, v, 4, 2, 0, false, out, 12));
    assert(!sana::pack({y,9,6,1}, u, v, 4, 2, 0, false, out, 12));
    std::puts("NV21 tests passed");
}
