# D3D12VA JNI ABI (libplacebo-jni-java 1.1)

Windows-only JNI in `d3d12va_native_jni.cpp`. It reads and writes FFmpeg
struct fields and calls COM `Release`; it does not call `av_*`.

## DLL export / import

A 1.1 Windows DLL may add only these exports:

- `Java_com_grill_placebo_D3D12VANative_nativeFillD3D12VADeviceContext`
- `Java_com_grill_placebo_D3D12VANative_nativeGetD3D12VAFrame`
- `Java_com_grill_placebo_D3D12VANative_nativeIsD3D12VAAbiCompatible`

The import table must not gain `d3d12.dll`. The device is a caller-owned
`ID3D12Device*`; `Release` is a vtable call, not a linked D3D12 entry
point.

macOS and Linux natives must not compile this file.

## Release gate

Run the Vulkan smoke (Vulkan and Vulkan Compatibility, Vulkan decode and
software decode) before PSPlay takes 1.1. A Windows-only object change
must not regress those renderers.
