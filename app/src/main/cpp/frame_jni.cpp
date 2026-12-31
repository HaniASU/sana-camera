#include <jni.h>
#include "frame_core.h"
#include "burst.h"
#include "raw_preview.h"

namespace {
sana::Plane plane(JNIEnv* env, jobject bytes, int row, int pixel) {
    const auto n = env->GetDirectBufferCapacity(bytes);
    if (n <= 0) return {};
    return {static_cast<const uint8_t*>(env->GetDirectBufferAddress(bytes)),
            static_cast<size_t>(n), row, pixel};
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sana_camera_FrameProcessor_packNv21(
    JNIEnv* env, jobject, jint w, jint h, jint rotation, jboolean natural,
    jobject y, jint yRow, jint yPixel, jobject u, jint uRow, jint uPixel,
    jobject v, jint vRow, jint vPixel, jbyteArray dst) {
    const auto luma = plane(env, y, yRow, yPixel);
    const auto cb = plane(env, u, uRow, uPixel);
    const auto cr = plane(env, v, vRow, vPixel);
    const auto capacity = env->GetArrayLength(dst);
    // No critical section across a multi-megapixel pass. ART may copy the
    // destination, while the three camera planes always stay in place.
    auto* bytes = env->GetByteArrayElements(dst, nullptr);
    if (!bytes) return JNI_FALSE;
    const bool ok = sana::pack(luma, cb, cr, w, h, rotation, natural,
                               reinterpret_cast<uint8_t*>(bytes), capacity);
    env->ReleaseByteArrayElements(dst, bytes, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sana_camera_FrameProcessor_mergeBurst(
    JNIEnv* env, jobject, jbyteArray a, jbyteArray b, jbyteArray c, jint w, jint h) {
    if (!a || !b || !c || w < 2 || h < 2 || ((w | h) & 1) || w > 65535 || h > 65535 ||
        env->IsSameObject(a, b) || env->IsSameObject(b, c) || env->IsSameObject(a, c)) return -1;
    const int64_t bytes = int64_t(w) * h * 3 / 2;
    if (bytes > env->GetArrayLength(a) || bytes > env->GetArrayLength(b) ||
        bytes > env->GetArrayLength(c)) return -1;
    jbyteArray arrays[] = {a, b, c};
    jbyte* buffers[3]{};
    int acquired = 0;
    while (acquired < 3) {
        buffers[acquired] = env->GetByteArrayElements(arrays[acquired], nullptr);
        if (!buffers[acquired]) break;
        ++acquired;
    }
    int result = -1;
    if (acquired == 3) {
        result = sana::mergeBurst(reinterpret_cast<uint8_t*>(buffers[0]),
                                  reinterpret_cast<uint8_t*>(buffers[1]),
                                  reinterpret_cast<uint8_t*>(buffers[2]), w, h);
    }
    for (int i = 0; i < acquired; ++i) {
        env->ReleaseByteArrayElements(arrays[i], buffers[i], i == result ? 0 : JNI_ABORT);
    }
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_sana_camera_RawPreview_render(
    JNIEnv* env, jobject, jobject raw, jint stride, jint w, jint h, jint cfa,
    jfloatArray black, jfloat white, jfloatArray gains, jfloatArray matrix, jintArray argb) {
    if (!raw || !black || !gains || !matrix || !argb ||
        env->GetArrayLength(black) != 4 || env->GetArrayLength(gains) != 4 ||
        env->GetArrayLength(matrix) != 9) return JNI_FALSE;
    const auto bytes = env->GetDirectBufferCapacity(raw);
    if (bytes <= 0) return JNI_FALSE;
    const auto* input = static_cast<const uint8_t*>(env->GetDirectBufferAddress(raw));
    if (!input) return JNI_FALSE;
    const auto count = env->GetArrayLength(argb);
    float levels[4], wb[4], transform[9];
    env->GetFloatArrayRegion(black, 0, 4, levels);
    env->GetFloatArrayRegion(gains, 0, 4, wb);
    env->GetFloatArrayRegion(matrix, 0, 9, transform);
    if (env->ExceptionCheck()) return JNI_FALSE;
    auto* dst = env->GetIntArrayElements(argb, nullptr);
    if (!dst) return JNI_FALSE;
    const bool ok = sana::rawPreview(input, static_cast<size_t>(bytes), stride, w, h, cfa,
                                     levels, white, wb, transform, dst, count);
    env->ReleaseIntArrayElements(argb, dst, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
