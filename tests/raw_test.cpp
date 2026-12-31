#include "../app/src/main/cpp/raw_preview.h"
#include <cassert>

int main() {
    const float black[] = {10, 20, 30, 40}, gains[] = {2, 2, 2, 2};
    const float identity[] = {1,0,0,0,1,0,0,0,1};
    int32_t pixel = 0;
    for (int cfa = 0; cfa < 4; ++cfa) {
        uint16_t samples[] = {10, 20, 65535, 30, 40};
        samples[cfa + (cfa >= 2)] += 50;
        auto run = [&](int order, size_t bytes) {
            return sana::rawPreview(reinterpret_cast<const uint8_t*>(samples), bytes,
                6, 2, 2, order, black, 110, gains, identity, &pixel, 1);
        };
        assert(run(cfa, sizeof(samples)));
        assert(uint32_t(pixel) == 0xffff0000u);
        assert(!run(4, sizeof(samples)));
        assert(!run(cfa, sizeof(samples) - 1));
    }
    assert(sana::previewChannel(0.5f) == 188);
}
