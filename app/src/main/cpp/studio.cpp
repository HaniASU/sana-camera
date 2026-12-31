#include <android/bitmap.h>
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <new>

namespace {
constexpr float unit = 1.f / 255.f;
inline float sat(float x) { return std::clamp(x, 0.f, 1.f); }
inline float sq(float x) { return x * x; }
inline float mix(float a, float b, float t) { return a + (b - a) * t; }
inline float smooth(float a, float b, float x) {
    const float t = sat((x - a) / (b - a));
    return t * t * (3.f - 2.f * t);
}
struct Pixel { uint8_t r, g, b, a; };
inline float luma(Pixel p) { return (54 * p.r + 183 * p.g + 19 * p.b) * (unit / 256.f); }
inline uint8_t byte(float x) { return static_cast<uint8_t>(255.f * sat(x) + .5f); }

struct Image {
    JNIEnv* env;
    jobject bitmap;
    AndroidBitmapInfo info{};
    void* pixels = nullptr;
    int w = 0, h = 0;

    Image(JNIEnv* e, jobject b) : env(e), bitmap(b) {
        if (!b || AndroidBitmap_getInfo(e, b, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || !info.width || !info.height ||
            uint64_t(info.width) * info.height > 64000000 || info.stride < info.width * 4) return;
        if (AndroidBitmap_lockPixels(e, b, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
            pixels = nullptr;
            return;
        }
        w = static_cast<int>(info.width);
        h = static_cast<int>(info.height);
    }
    ~Image() { if (pixels) AndroidBitmap_unlockPixels(env, bitmap); }
    Pixel* row(int y) const {
        return reinterpret_cast<Pixel*>(static_cast<uint8_t*>(pixels) + size_t(y) * info.stride);
    }
};

struct Stats {
    float p10, median, p90, warmth, highlights, chroma;
};

Stats measure(const Image& image) {
    int histogram[256]{};
    int n = 0, bright = 0, warm = 0, chroma = 0;
    const int sx = std::max(1, image.w / 196), sy = std::max(1, image.h / 196);
    for (int y = sy / 2; y < image.h; y += sy) {
        const auto* row = image.row(y);
        for (int x = sx / 2; x < image.w; x += sx) {
            const Pixel p = row[x];
            if (p.a < 255) continue;
            ++histogram[byte(luma(p))];
            const int peak = std::max({p.r, p.g, p.b});
            bright += peak >= 246;
            warm += p.r - p.b;
            chroma += peak - std::min({p.r, p.g, p.b});
            ++n;
        }
    }
    if (!n) return {.1f, .5f, .9f, 0, 0, 0};
    auto quantile = [&](int percent) {
        int cumulative = 0;
        for (int i = 0; i < 256; ++i) {
            cumulative += histogram[i];
            if (cumulative * 100 >= percent * n) return i * unit;
        }
        return 1.f;
    };
    return {quantile(10), quantile(50), quantile(90), warm * unit / n,
            float(bright) / n, chroma * unit / n};
}

// A low-resolution light field for local contrast or background-only blur.
// In portrait mode RGB stores squared samples premultiplied by background
// confidence. Carry the denominator through every filter to exclude the person.
struct Cell {
    float r, g, b, w;
    Cell operator+(Cell t) const { return {r+t.r, g+t.g, b+t.b, w+t.w}; }
    Cell operator-(Cell t) const { return {r-t.r, g-t.g, b-t.b, w-t.w}; }
    Cell operator*(float k) const { return {r*k, g*k, b*k, w*k}; }
};
inline Cell lerp(Cell a, Cell b, float t) { return a + (b - a) * t; }

struct Grid {
    int step, w, h;
    std::unique_ptr<Cell[]> data;
    Cell* near = nullptr;
    Cell* far = nullptr;

    Grid(const Image& src, const uint8_t* mask, float strength, bool enabled) {
        if (!enabled) return;
        step = std::max(2, (std::max(src.w, src.h) + 479) / 480);
        w = (src.w + step - 1) / step;
        h = (src.h + step - 1) / step;
        data.reset(new(std::nothrow) Cell[w * h * (mask ? 3 : 2)]{});
        if (!data) return;
        far = data.get();
        for (int y = 0; y < src.h; ++y) {
            const Pixel* row = src.row(y);
            Cell* cells = far + (y / step) * w;
            for (int x = 0; x < src.w; ++x) {
                const Pixel p = row[x];
                if (p.a != 255) continue;
                Cell& c = cells[x / step];
                if (mask) {
                    const float bg = 1.f - smooth(.035f, .42f, mask[y * src.w + x] * unit);
                    c = c + Cell{sq(p.r * unit), sq(p.g * unit), sq(p.b * unit), 1} * bg;
                } else {
                    c.r += luma(p);
                    c.w += 1;
                }
            }
        }
        for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
            const int n = std::min(step, src.w - x * step) * std::min(step, src.h - y * step);
            far[y * w + x] = far[y * w + x] * (1.f / n);
        }
        const int extent = std::max(w, h);
        if (mask) {
            near = far + 2 * w * h;
            blur(std::max(1, int(extent * (.002f + .004f * strength))), 2);
            std::copy_n(far, w * h, near);
            blur(std::max(1, int(extent * (.004f + .016f * strength))), 3);
        } else {
            blur(std::max(1, int(extent * .012f)), 3);
        }
    }

    void blur(int radius, int passes) {
        auto line = [&](const Cell* src, Cell* dst, int n, int inc) {
            auto at = [&](int i) { return src[std::clamp(i, 0, n - 1) * inc]; };
            Cell sum{};
            for (int i = -radius; i <= radius; ++i) sum = sum + at(i);
            const float scale = 1.f / (radius * 2 + 1);
            for (int i = 0; i < n; ++i) {
                dst[i * inc] = sum * scale;
                sum = sum + (at(i + radius + 1) - at(i - radius));
            }
        };
        Cell* temp = far + w * h;
        for (int p = 0; p < passes; ++p) {
            for (int y = 0; y < h; ++y) line(far + y*w, temp + y*w, w, 1);
            for (int x = 0; x < w; ++x) line(temp + x, far + x, h, w);
        }
    }

    Cell sample(const Cell* cells, int x, int y) const {
        const float gx = std::max(0.f, (x + .5f) / step - .5f);
        const float gy = std::max(0.f, (y + .5f) / step - .5f);
        const int x0 = static_cast<int>(gx), x1 = std::min(w - 1, x0 + 1);
        const int y0 = static_cast<int>(gy), y1 = std::min(h - 1, y0 + 1);
        const Cell* a = cells + y0 * w;
        const Cell* b = cells + y1 * w;
        return lerp(lerp(a[x0], a[x1], gx - x0), lerp(b[x0], b[x1], gx - x0), gy - y0);
    }
};

// Refine uncertain segmentation boundaries with nearby, similarly colored
// samples. Confident hair and background pixels are left alone.
float foreground(const Image& src, const uint8_t* mask, int x, int y, float lum, int radius) {
    const float center = mask[y * src.w + x] * unit;
    if (center < .02f || center > .98f) return center;
    float sum = center * 3, weights = 3;
    for (int j = std::max(0, y - radius); j <= std::min(src.h - 1, y + radius); j += radius) {
        for (int i = std::max(0, x - radius); i <= std::min(src.w - 1, x + radius); i += radius) {
            const float weight = 1.f / (1.f + 225.f * sq(luma(src.row(j)[i]) - lum));
            sum += weight * mask[j * src.w + i] * unit;
            weights += weight;
        }
    }
    return smooth(.07f, .83f, sum / weights);
}

bool render(const Image& src, const Image& out, int style, float amount,
            float sunX, float sunY, const uint8_t* mask) {
    const bool portrait = style == 3 && mask;
    const bool needGrid = style == 1 || portrait;
    Grid grid(src, portrait ? mask : nullptr, amount, needGrid);
    if (needGrid && !grid.data) return false;
    const Stats stats = measure(src);
    const float dark = sat((.53f - stats.median) / .43f);
    const float lift = .045f + .18f * dark + .05f * sat((.2f - stats.p10) * 5.f);
    const float contrast = .09f + .23f * sat((.69f - stats.p90 + stats.p10) * 2.f);
    const float vivid = .055f * sat((.34f - stats.chroma) * 4.f);
    const int radius = std::max(1, std::max(src.w, src.h) / 950);
    const float scale = 1.f / std::max(src.w, src.h);
    const float aperture = 1.f - sq(1.f - amount) * (1.f - amount);
    for (int y = 0; y < src.h; ++y) {
        auto* dst = out.row(y);
        const Pixel* row = src.row(y);
        const Pixel* up = src.row(std::max(0, y - radius));
        const Pixel* down = src.row(std::min(src.h - 1, y + radius));
        for (int x = 0; x < src.w; ++x) {
            const Pixel p = row[x];
            if (p.a != 255) { dst[x] = p; continue; }
            const float l = luma(p);
            float r = p.r * unit, g = p.g * unit, b = p.b * unit;
            const float fg = mask ? foreground(src, mask, x, y, l, radius) : 0.f;
            if (style == 1) {
                const Cell low = grid.sample(grid.far, x, y);
                const float local = l - low.r / std::max(low.w, .001f);
                const float adjacent = .25f * (luma(up[x]) + luma(down[x]) +
                    luma(row[std::max(0, x - radius)]) + luma(row[std::min(src.w - 1, x + radius)]));
                const float edge = l - adjacent;
                // Limit sharpening of both sensor noise and high-contrast contours.
                const float detail = edge * smooth(.012f, .045f, std::abs(edge)) /
                                     (1.f + 165.f * sq(edge));
                const float clarity = (.14f * local / (1.f + 52.f * sq(local)) + .19f * detail)
                                     * smooth(.04f, .22f, l) * (1.f - smooth(.75f, .99f, l));
                const float delta = lift * l / (l + .075f) * sq(1.f - l) +
                                    contrast * l * (1.f - l) * (2.f * l - 1.f) + clarity;
                const float gain = 1.f + .38f * delta / (l + .12f) + vivid;
                auto adjust = [&](float c) { return mix(c, l + delta + (c - l) * gain, amount); };
                r = adjust(r); g = adjust(g); b = adjust(b);
            } else if (style == 2) {
                // Aspect-correct source falloff and a soft, warm scattering core.
                // Local luminance slopes favor edges facing the light source.
                const float dx = (sunX * src.w - x - .5f) * scale;
                const float dy = (sunY * src.h - y - .5f) * scale;
                const float d2 = dx * dx + dy * dy;
                const float broad = 1.f / (1.f + 6.f * d2);
                const float glow = sq(1.f / (1.f + 72.f * d2));
                const float gx = luma(row[std::min(src.w-1, x+radius)]) - luma(row[std::max(0,x-radius)]);
                const float gy = luma(down[x]) - luma(up[x]);
                const float relief = std::clamp((dx * gx + dy * gy) * 1.5f, -.085f, .085f);
                const float key = (.065f + .95f * broad + .18f * glow) *
                                  (1.f + relief + .32f * fg) * (1.f + .25f * dark);
                const float haze = (.11f * sq(broad) + .35f * glow) * (1.f - .56f * fg);
                auto light = [&](float c, float gain, float scatter) {
                    const float lit = c * (1.f + gain * key) / (1.f + c * gain * key);
                    return mix(c, lit + (1.f - lit) * haze * scatter, amount);
                };
                r = light(r, 1.47f, 1.f); g = light(g, .91f, .72f); b = light(b, .39f, .38f);
            } else {
                if (portrait && fg < .995f) {
                    const Cell wide = grid.sample(grid.far, x, y);
                    const Cell small = grid.sample(grid.near, x, y);
                    const float depth = smooth(.18f, .98f, wide.w) * (1.f - fg);
                    const Cell blur = lerp(small, wide, depth);
                    if (blur.w > .005f) {
                        const float alpha = aperture * (1.f - fg) * smooth(.005f, .16f, blur.w);
                        const float inv = 1.f / blur.w;
                        auto soften = [&](float c, float sum) {
                            return mix(c, std::sqrt(sat(sum * inv)), alpha);
                        };
                        r = soften(r, blur.r); g = soften(g, blur.g); b = soften(b, blur.b);
                    }
                }
                const float value = .213f * r + .715f * g + .072f * b;
                const float shade = sq(1.f - value);
                const float warm = value * (1.f - value);
                const float split = portrait ? (fg - .48f) * .19f * warm : 0.f;
                const float tone = .024f * shade + .31f * warm * (value - .49f) + split;
                const float mute = portrait ? .14f - .125f * fg : .07f;
                r += amount * (tone + .093f * warm - .015f * shade + mute * (value - r));
                g += amount * (tone + .013f * warm + .009f * shade + mute * (value - g));
                b += amount * (tone - .084f * warm + .040f * shade + mute * (value - b));
            }
            dst[x] = {byte(r), byte(g), byte(b), 255};
        }
    }
    return true;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_sana_camera_StudioRender_choose(JNIEnv* env, jobject, jobject input, jboolean person) {
    Image image(env, input);
    if (!image.pixels) return 1;
    const Stats s = measure(image);
    if (s.median < .13f || s.p90 < .29f || s.highlights > .27f) return 1;
    if (person) return 3;
    if (s.warmth < .045f && s.median < .64f && s.highlights < .075f &&
        s.p90 - s.p10 > .22f) return 2;
    return 1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sana_camera_StudioRender_process(JNIEnv* env, jobject, jobject input, jobject output,
    jint style, jfloat amount, jfloat sx, jfloat sy, jfloatArray confidences) {
    if (style < 1 || style > 3 || env->IsSameObject(input, output)) return JNI_FALSE;
    Image src(env, input);
    if (!src.pixels) return JNI_FALSE;
    Image dst(env, output);
    if (!dst.pixels || src.w != dst.w || src.h != dst.h) return JNI_FALSE;
    std::unique_ptr<uint8_t[]> mask;
    const int count = src.w * src.h;
    if (style >= 2 && confidences && env->GetArrayLength(confidences) == count) {
        // A byte matte and a small transfer buffer avoid pinning or duplicating
        // a full-resolution Java FloatArray for the duration of the render.
        mask.reset(new(std::nothrow) uint8_t[count]);
        if (!mask) return JNI_FALSE;
        float chunk[2048];
        for (int i = 0; i < count; i += 2048) {
            const int n = std::min(2048, count - i);
            env->GetFloatArrayRegion(confidences, i, n, chunk);
            if (env->ExceptionCheck()) return JNI_FALSE;
            for (int j = 0; j < n; ++j) mask[i+j] = std::isfinite(chunk[j]) ? byte(chunk[j]) : 0;
        }
    }
    return render(src, dst, style, amount, sx, sy, mask.get()) ? JNI_TRUE : JNI_FALSE;
}
