#!/usr/bin/env bash
# Packs the test, the renderer and a small Java runtime into one AppImage.
# Run it after .github/scripts/build-linux-arm64.sh renderer, in the same container.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
root=$(cd "$here/../.." && pwd)
work=$root/build/latency-test
app=$work/AppDir
name=renderer-delay-test-arm64.AppImage

runtime_url=https://github.com/AppImage/type2-runtime/releases/download/20251108/runtime-aarch64
runtime_sha=00cbdfcf917cc6c0ff6d3347d59e0ca1f7f45a6df1a428a0d6d8a78664d87444

DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends squashfs-tools curl

rm -rf "$work"
mkdir -p "$app/app/native-binaries" "$app/layer"

git clone --quiet --depth 1 --branch v1.4.321 \
    https://github.com/KhronosGroup/Vulkan-Headers.git "$work/vulkan-headers"
gcc-10 -std=gnu11 -O2 -Wall -Wextra -Werror -shared -fPIC -fvisibility=hidden \
    -I"$work/vulkan-headers/include" -o "$app/layer/libpresent_probe.so" "$here/present_probe.c" -lpthread
cp "$here/present_probe.json" "$app/layer/"

cp -r "$root/libplacebo-jni-java/build/classes/java/main/com" "$app/app/"
cp "$root/libplacebo-jni-native-arm64.so" "$app/app/native-binaries/"
"$JAVA_HOME/bin/javac" -Xlint:all -cp "$app/app" -d "$app/app" "$here"/src/*.java

"$JAVA_HOME/bin/jlink" --add-modules java.base --strip-debug --no-header-files --no-man-pages \
    --output "$app/jre"

install -m 755 "$here/AppRun" "$app/AppRun"
printf '[Desktop Entry]\nType=Application\nName=Renderer Delay Test\nExec=AppRun\nIcon=renderer-delay-test\nCategories=Utility;\n' \
    > "$app/renderer-delay-test.desktop"

# Everything inside comes with its license. The Java runtime keeps its own in jre/legal.
licenses=$app/licenses
native=$root/libplacebo-jni-native
mkdir -p "$licenses"
cp "$here/THIRD_PARTY.md" "$licenses/README.md"
cp "$root/LICENSE" "$licenses/libplacebo-jni.txt"
cp "$native/3rdparty/libplacebo/LICENSE" "$licenses/libplacebo.txt"
cp "$native/3rdparty/libplacebo/3rdparty/fast_float/LICENSE-MIT" "$licenses/fast_float.txt"
cp "$root/build/linux-arm64/src/ffmpeg/COPYING.LGPLv2.1" "$licenses/ffmpeg.txt"
sed -n '/^This software is available under 2 licenses/,/^\*\//p' "$native/src/stb_image_write.h" > "$licenses/stb_image_write.txt"
sed -n '/^\/\/ Copyright (c) 2021 Advanced Micro/,/^\/\/ THE SOFTWARE\./p' "$native/src/ffx_fsr1.h" > "$licenses/fidelityfx-fsr.txt"
while read -r name path; do
    curl -fsSL --retry 3 -o "$licenses/$name.txt" "https://raw.githubusercontent.com/$path"
done <<'END'
shaderc google/shaderc/v2024.0/LICENSE
glslang KhronosGroup/glslang/14.0.0/LICENSE.txt
spirv-tools KhronosGroup/SPIRV-Tools/v2023.6.rc1/LICENSE
little-cms mm2/Little-CMS/lcms2.16/LICENSE
xxhash Cyan4973/xxHash/v0.8.3/LICENSE
nuklear Immediate-Mode-UI/Nuklear/4.10.7/src/LICENSE
vulkan-memory-allocator GPUOpen-LibrariesAndSDKs/VulkanMemoryAllocator/v3.0.1/LICENSE.txt
vulkan-headers KhronosGroup/Vulkan-Headers/v1.4.321/LICENSE.md
noto-fonts notofonts/noto-fonts/ffebf8c1ee449e544955a7e813c54f9b73848eac/LICENSE
appimage-runtime AppImage/type2-runtime/20251108/LICENSE
END
find "$licenses" -type f -size -200c | grep . && { echo "a license text is missing" >&2; exit 1; }
[ -d "$app/jre/legal" ] || { echo "the Java runtime has no license texts" >&2; exit 1; }

curl -fsSL -o "$work/runtime" "$runtime_url"
echo "$runtime_sha  $work/runtime" | sha256sum -c -
mksquashfs "$app" "$work/image.squashfs" -root-owned -noappend -comp zstd -quiet
cat "$work/runtime" "$work/image.squashfs" > "$root/$name"
chmod +x "$root/$name"
ls -la "$root/$name"
