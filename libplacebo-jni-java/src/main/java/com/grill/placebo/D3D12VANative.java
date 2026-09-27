package com.grill.placebo;

public final class D3D12VANative {
    private D3D12VANative() {
    }

    /**
     * Writes the AddRef'd device into the FFmpeg device context and installs a free
     * callback that releases it. Consumes {@code d3d12DevicePtrAddRef} on every path.
     *
     * @return 0 on success, negative on failure
     */
    public static native int nativeFillD3D12VADeviceContext(long hwdevBufRefPtr, long d3d12DevicePtrAddRef);

    /**
     * Reads {@code AVD3D12VAFrame} at {@code d3d12vaFramePtr} into {@code out}
     * as texture, subresource, fence, fence-value address.
     */
    public static native int nativeGetD3D12VAFrame(long d3d12vaFramePtr, long[] out);

    /**
     * @return 0 when the compiled libavutil major matches the runtime major and minor >= 12
     */
    public static native int nativeIsD3D12VAAbiCompatible(int avutilVersion);
}
