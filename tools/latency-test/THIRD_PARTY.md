# What is inside the renderer delay test

The app is one AppImage. It is built from this repository by
`.github/scripts/build-linux-arm64.sh` and `tools/latency-test/build.sh`, which
name the version of what they fetch. The Java runtime and the AppImage runtime
are ready-made builds from their own projects. The license texts are in the
`licenses` folder of the AppImage, and those of the Java runtime in `jre/legal`.

| Part | Version | License |
| --- | --- | --- |
| [libplacebo-jni](https://github.com/streamingdv/libplacebo-jni) with the changes on this branch, and the test itself | this branch | LGPL-2.1 |
| [libplacebo](https://github.com/haasn/libplacebo/tree/4d82c6898551068d4ae6a6b5538efcddc2c7cf64) | commit 4d82c68, patched by `libplacebo-jni-native/3rdparty/no_internally_synchronized_queues.patch` | LGPL-2.1 or later |
| [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/n8.1.3) | n8.1.3, built without its GPL parts | LGPL-2.1 or later |
| [shaderc](https://github.com/google/shaderc) | v2024.0 | Apache-2.0 |
| [glslang](https://github.com/KhronosGroup/glslang), [SPIRV-Tools](https://github.com/KhronosGroup/SPIRV-Tools) | as pinned by shaderc v2024.0 | BSD-3-Clause and others, Apache-2.0 |
| [Little CMS](https://github.com/mm2/Little-CMS) | 2.16 | MIT |
| [xxHash](https://github.com/Cyan4973/xxHash) | 0.8.3 | BSD-2-Clause |
| [fast_float](https://github.com/fastfloat/fast_float) | as pinned by libplacebo | MIT |
| [Nuklear](https://github.com/Immediate-Mode-UI/Nuklear) with the ProggyClean font | 4.10.7 | MIT |
| [Vulkan Memory Allocator](https://github.com/GPUOpen-LibrariesAndSDKs/VulkanMemoryAllocator), [Vulkan-Headers](https://github.com/KhronosGroup/Vulkan-Headers) | headers only | MIT, Apache-2.0 or MIT |
| [stb_image_write](https://github.com/nothings/stb) | 1.16 | MIT |
| [FidelityFX Super Resolution](https://github.com/GPUOpen-Effects/FidelityFX-FSR) | 1.0 | MIT |
| [Noto Sans](https://github.com/notofonts), merged with other scripts, and Noto Sans Hebrew | embedded in the renderer | OFL-1.1 |
| Icons made with [Fontello](https://fontello.com), among them [Font Awesome](https://fontawesome.com) | embedded in the renderer | OFL-1.1 |
| [Azul Zulu](https://www.azul.com/downloads/) build of OpenJDK | 25, module java.base; the exact build is in `licenses/java-runtime-build.txt` | GPL-2.0 with Classpath Exception; for the source, see `licenses/java-runtime-source-offer.txt` |
| [AppImage runtime](https://github.com/AppImage/type2-runtime/tree/20251108), which contains [libfuse](https://github.com/libfuse/libfuse), squashfuse, musl, zstd and zlib | 20251108 | MIT; libfuse is LGPL-2.1, the others are listed in `licenses/appimage-runtime.txt` |
