#!/usr/bin/env bash
# Builds libplacebo-jni-native-arm64.so natively on an ARM64 Linux machine.
#
#   build-linux-arm64.sh setup      install build dependencies (root, Ubuntu 20.04)
#   build-linux-arm64.sh deps       build shaderc/glslang, Little-CMS, FFmpeg, libplacebo
#   build-linux-arm64.sh renderer   build the JNI library itself (needs a JDK 25)
#
# Meant to run inside an ubuntu:20.04 container, the oldest distribution the
# project supports: whatever links there keeps to its glibc and libstdc++.
#
# Unlike x64 there are no prebuilt archives under libs/ to link against, so the
# dependencies are built here, from the same releases where those are known.
set -euo pipefail

SHADERC_TAG=v2024.0
FFMPEG_TAG=n8.1.3
LCMS2_TAG=lcms2.16
XXHASH_TAG=v0.8.3
NUKLEAR_TAG=4.10.7
# Only FFmpeg is compiled against these.
VULKAN_HEADERS_TAG=v1.4.321

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
work=${WORK_DIR:-$root/build/linux-arm64}
src=$work/src
prefix=$work/prefix
tools=${TOOLS_DIR:-/opt/libplacebo-jni-tools}
jobs=$(nproc)

export CC=${CC:-gcc-10} CXX=${CXX:-g++-10}
export PATH="$tools/bin:$PATH"
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}"
# libplacebo looks for glslang only where the compiler does.
export CPATH="$prefix/include" LIBRARY_PATH="$prefix/lib"

die() { echo "error: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

fetch() {
    local dir=$src/$1 url=$2 tag=$3
    [ -d "$dir" ] && return 0
    mkdir -p "$src"
    rm -rf "$dir.tmp"
    git clone --quiet --depth 1 --branch "$tag" "$url" "$dir.tmp"
    mv "$dir.tmp" "$dir"
}

setup() {
    step "Installing build dependencies"
    export DEBIAN_FRONTEND=noninteractive
    apt-get update
    apt-get install -y --no-install-recommends \
        ca-certificates curl git unzip make patch binutils pkg-config \
        gcc-10 g++-10 python3.9 python3.9-venv \
        libdrm-dev libva-dev libvulkan-dev libwayland-dev zlib1g-dev \
        libx11-dev libxcb1-dev libxext-dev libxfixes-dev
    python3.9 -m venv "$tools"
    "$tools/bin/pip" install --quiet meson==1.3.0 ninja==1.11.1.1 cmake==3.25.2
}

build_shaderc() {
    step "shaderc $SHADERC_TAG and its glslang"
    fetch shaderc https://github.com/google/shaderc.git "$SHADERC_TAG"
    local s=$src/shaderc b=$work/shaderc
    (cd "$s" && ./utils/git-sync-deps)
    cmake -G Ninja -S "$s" -B "$b" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DSHADERC_SKIP_TESTS=ON \
        -DSHADERC_SKIP_EXAMPLES=ON \
        -DSHADERC_SKIP_COPYRIGHT_CHECK=ON \
        -DSPIRV_SKIP_EXECUTABLES=ON \
        -DSPIRV_WERROR=OFF \
        -DENABLE_GLSLANG_BINARIES=OFF
    cmake --build "$b" -j "$jobs"

    # The archives CMakeLists.txt links, and the headers in the layout of an
    # installed glslang. libplacebo talks to glslang through C++ structs, so
    # both have to come from this one checkout.
    mkdir -p "$prefix/lib" "$prefix/include"
    local lib found
    for lib in shaderc shaderc_util MachineIndependent OSDependent glslang SPIRV \
        SPVRemapper glslang-default-resource-limits GenericCodeGen SPIRV-Tools \
        SPIRV-Tools-opt SPIRV-Tools-link SPIRV-Tools-lint SPIRV-Tools-reduce \
        SPIRV-Tools-diff; do
        found=$(find "$b" -name "lib$lib.a" -print -quit)
        [ -n "$found" ] || die "shaderc did not produce lib$lib.a"
        cp "$found" "$prefix/lib/"
    done
    cp -r "$s/libshaderc/include/shaderc" "$prefix/include/"
    cp -r "$s/third_party/glslang/glslang" "$prefix/include/"
    cp -r "$s/third_party/glslang/SPIRV" "$prefix/include/glslang/"
    found=$(find "$b" -path '*glslang/build_info.h' -print -quit)
    [ -n "$found" ] || die "glslang did not generate build_info.h"
    cp "$found" "$prefix/include/glslang/"
}

build_lcms2() {
    step "Little-CMS $LCMS2_TAG"
    fetch lcms2 https://github.com/mm2/Little-CMS.git "$LCMS2_TAG"
    rm -rf "$work/lcms2"
    meson setup "$work/lcms2" "$src/lcms2" --buildtype release \
        --default-library=static --prefix="$prefix" --libdir=lib -Db_staticpic=true
    meson install -C "$work/lcms2"
}

build_ffmpeg() {
    step "FFmpeg $FFMPEG_TAG"
    fetch vulkan-headers https://github.com/KhronosGroup/Vulkan-Headers.git "$VULKAN_HEADERS_TAG"
    fetch ffmpeg https://github.com/FFmpeg/FFmpeg.git "$FFMPEG_TAG"
    # The x64 configuration without the NVIDIA decoders. Built in-tree because
    # CMakeLists.txt expects the archives in FFmpeg's source layout.
    (
        cd "$src/ffmpeg"
        unset CPATH LIBRARY_PATH
        ./configure --cc="$CC" --cxx="$CXX" \
            --disable-all --disable-gpl --disable-iconv --disable-debug \
            --enable-static --enable-pic \
            --enable-avcodec --enable-avformat --enable-avutil \
            --enable-libdrm --enable-vulkan --enable-vaapi \
            --enable-decoder=h264 --enable-decoder=hevc \
            --enable-hwaccel=h264_vulkan --enable-hwaccel=hevc_vulkan \
            --enable-hwaccel=h264_vaapi --enable-hwaccel=hevc_vaapi \
            --extra-cflags="-fPIC -I$src/vulkan-headers/include"
        # configure drops an hwaccel whose dependencies are missing and carries on.
        for want in H264_VAAPI HEVC_VAAPI H264_VULKAN HEVC_VULKAN; do
            grep -q "^#define CONFIG_${want}_HWACCEL 1" config_components.h \
                || die "FFmpeg was configured without the $want hwaccel"
        done
        make -j "$jobs"
    )
}

build_libplacebo() {
    step "libplacebo"
    local third=$root/libplacebo-jni-native/3rdparty s=$src/libplacebo
    [ -f "$third/libplacebo/meson.build" ] || die "run: git submodule update --init --recursive"
    fetch xxhash https://github.com/Cyan4973/xxHash.git "$XXHASH_TAG"
    make -C "$src/xxhash" -j "$jobs" install PREFIX="$prefix"
    # Patch a copy, so the submodule stays clean and this can run again.
    rm -rf "$s" "$work/libplacebo"
    cp -r "$third/libplacebo" "$s"
    rm -rf "$s/.git"
    patch -d "$s" -p1 < "$third/no_internally_synchronized_queues.patch"
    meson setup "$work/libplacebo" "$s" --buildtype release \
        --default-library=static --prefix="$prefix" --libdir=lib -Db_staticpic=true \
        -Ddemos=false -Dvulkan=enabled -Dvk-proc-addr=enabled \
        -Dglslang=enabled -Dshaderc=disabled -Dlcms=enabled -Dxxhash=enabled \
        -Dopengl=disabled
    meson install -C "$work/libplacebo"
}

build_renderer() {
    step "libplacebo-jni"
    fetch nuklear https://github.com/Immediate-Mode-UI/Nuklear.git "$NUKLEAR_TAG"
    (cd "$root" && sh ./gradlew --no-daemon libplacebo-jni-java:compileJava)
    # The two include directories under libs/ hold headers only, and those are
    # the same on every architecture.
    cmake -G Ninja -S "$root/libplacebo-jni-native" -B "$work/jni" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_LIBRARY_OUTPUT_DIRECTORY="$work/out" \
        -DVULKAN_LIB_DIR="$root/libs/vulkan-loader/linux/x64" \
        -DVKMEMALLOC_HEADERS="$root/libs/vulkan-memory-allocator/include" \
        -DLIBPLACEBO_LIB_PATH="$prefix/lib/libplacebo.a" \
        -DLIBPLACEBO_HEADERS_DIR="$prefix/include" \
        -DGENERATED_JNI_HEADERS_DIR="$root/build/generatedHeaders" \
        -DSHADERC_LIB_DIR="$prefix/lib" \
        -DSHADERC_HEADERS_DIR="$prefix/include" \
        -DFFMPEG_DIR="$src/ffmpeg" \
        -DLCMS2_DIR="$prefix" \
        -DNUKLEAR_DIR="$src/nuklear" \
        -DIS_RUNNING_ON_WINDOWS=OFF
    cmake --build "$work/jni" -j "$jobs"
    # The name PlaceboManager.getNativeLibraryName() looks for on aarch64.
    cp "$work/out/libplacebo-jni-native.so" "$root/libplacebo-jni-native-arm64.so"
    bash "$root/.github/scripts/check-linux-abi.sh" "$root/libplacebo-jni-native-arm64.so"
}

[ "$(uname -m)" = aarch64 ] || die "this builds natively and needs an ARM64 machine, not $(uname -m)"

case ${1:-} in
    setup)    setup ;;
    deps)     build_shaderc; build_lcms2; build_ffmpeg; build_libplacebo ;;
    renderer) build_renderer ;;
    *)        die "expected setup, deps or renderer" ;;
esac
