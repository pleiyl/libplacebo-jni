#include <jni.h>
#include <cstdint>

#if defined(_WIN32)
#include <d3d12.h>
#endif

extern "C" {
#include <libavutil/buffer.h>
#include <libavutil/hwcontext.h>
#include <libavutil/version.h>
}

#if defined(_WIN32)
#include <libavutil/hwcontext_d3d12va.h>
#endif

// Package: com.grill.placebo
// Class:   D3D12VANative
#define JNI_METHOD(NAME) Java_com_grill_placebo_D3D12VANative_##NAME

#if defined(_WIN32)
// Consumes an AddRef'd ID3D12Device pointer. No-op when the pointer is 0.
static void release_addref_device(jlong d3d12DevicePtrAddRef) {
    if (d3d12DevicePtrAddRef == 0)
        return;
    reinterpret_cast<ID3D12Device*>((uintptr_t)d3d12DevicePtrAddRef)->Release();
}

// Installed on AVHWDeviceContext.free. FFmpeg calls this after device_uninit
// on the last unref, including when av_hwdevice_ctx_init failed.
static void d3d12va_user_device_free(AVHWDeviceContext *ctx) {
    if (!ctx || !ctx->hwctx)
        return;
    auto* d3d12 = reinterpret_cast<AVD3D12VADeviceContext*>(ctx->hwctx);
    if (d3d12->device) {
        d3d12->device->Release();
        d3d12->device = nullptr;
    }
}
#endif

extern "C" JNIEXPORT jint JNICALL
JNI_METHOD(nativeFillD3D12VADeviceContext)(
        JNIEnv* env,
        jclass,
        jlong hwdevBufRefPtr,
        jlong d3d12DevicePtrAddRef) {

#if !defined(_WIN32)
    (void)env; (void)hwdevBufRefPtr; (void)d3d12DevicePtrAddRef;
    return -100; // not supported
#else
    // d3d12DevicePtrAddRef is consumed on every path, including validation
    // failures. Success transfers the reference to AVD3D12VADeviceContext.device.
    if (hwdevBufRefPtr == 0 || d3d12DevicePtrAddRef == 0) {
        release_addref_device(d3d12DevicePtrAddRef);
        return -1;
    }

    auto* hwdev = reinterpret_cast<AVBufferRef*>((uintptr_t)hwdevBufRefPtr);
    if (!hwdev || !hwdev->data) {
        release_addref_device(d3d12DevicePtrAddRef);
        return -2;
    }

    auto* base = reinterpret_cast<AVHWDeviceContext*>(hwdev->data);
    if (!base->hwctx) {
        release_addref_device(d3d12DevicePtrAddRef);
        return -3;
    }

    auto* d3d12 = reinterpret_cast<AVD3D12VADeviceContext*>(base->hwctx);
    auto* dev = reinterpret_cast<ID3D12Device*>((uintptr_t)d3d12DevicePtrAddRef);

    d3d12->device       = dev;
    d3d12->video_device = nullptr;
    d3d12->lock         = nullptr;
    d3d12->unlock       = nullptr;
    d3d12->lock_ctx     = nullptr;

    base->free = d3d12va_user_device_free;
    return 0;
#endif
}

extern "C" JNIEXPORT jint JNICALL
JNI_METHOD(nativeGetD3D12VAFrame)(
        JNIEnv* env,
        jclass,
        jlong d3d12vaFramePtr,
        jlongArray out) {

#if !defined(_WIN32)
    (void)env; (void)d3d12vaFramePtr; (void)out;
    return -100;
#else
    if (d3d12vaFramePtr == 0 || !out)
        return -1;
    if (env->GetArrayLength(out) < 4)
        return -2;

    auto* frame = reinterpret_cast<AVD3D12VAFrame*>((uintptr_t)d3d12vaFramePtr);

    jlong values[4];
    values[0] = (jlong)(uintptr_t)frame->texture;
    values[1] = (jlong)frame->subresource_index;
    values[2] = (jlong)(uintptr_t)frame->sync_ctx.fence;
    values[3] = (jlong)(uintptr_t)&frame->sync_ctx.fence_value;
    env->SetLongArrayRegion(out, 0, 4, values);
    return 0;
#endif
}

extern "C" JNIEXPORT jint JNICALL
JNI_METHOD(nativeIsD3D12VAAbiCompatible)(
        JNIEnv* env,
        jclass,
        jint avutilVersion) {

#if !defined(_WIN32)
    (void)env; (void)avutilVersion;
    return -100;
#else
    (void)env;
    // avutilVersion is packed as avutil_version() / AV_VERSION_INT.
    const unsigned packed = static_cast<unsigned>(avutilVersion);
    const unsigned major = AV_VERSION_MAJOR(packed);
    const unsigned minor = AV_VERSION_MINOR(packed);
    if (major == LIBAVUTIL_VERSION_MAJOR && minor >= 12)
        return 0;
    return -1;
#endif
}
