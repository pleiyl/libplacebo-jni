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

curl -fsSL -o "$work/runtime" "$runtime_url"
echo "$runtime_sha  $work/runtime" | sha256sum -c -
mksquashfs "$app" "$work/image.squashfs" -root-owned -noappend -comp zstd -quiet
cat "$work/runtime" "$work/image.squashfs" > "$root/$name"
chmod +x "$root/$name"
ls -la "$root/$name"
