#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Cross-compiles libxray_bridge.so, libmihomo_bridge.so, and libhev_socks5_tunnel.so
# for Android (minSdk 26 / targetSdk 35) with -tags netgo and 16 KB ELF page alignment.
#
# Usage:
#   ./native/build-native.sh              # builds arm64-v8a + x86_64 (debug default)
#   ./native/build-native.sh arm64-v8a    # builds release ABI only

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

ANDROID_HOME="${ANDROID_HOME:-${HOME}/Android/Sdk}"
NDK_DIR="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.3.13750724}"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64"
READELF="$TOOLCHAIN/bin/llvm-readelf"

if [[ ! -d "$TOOLCHAIN" ]]; then
    echo "ERROR: Android NDK toolchain not found at $TOOLCHAIN" >&2
    exit 1
fi

if [[ $# -gt 0 ]]; then
    ABIS=("$@")
else
    ABIS=("arm64-v8a" "x86_64")
fi

echo "==> Syncing Go module dependencies..."
(cd "$SCRIPT_DIR/core-common" && go mod tidy)
(cd "$SCRIPT_DIR/core-xray" && go mod tidy)
(cd "$SCRIPT_DIR/core-mihomo" && go mod tidy)

verify_16k_alignment() {
    local so_file="$1"
    echo "    Verifying 16 KB PT_LOAD alignment: $so_file"
    local aligns
    aligns=$("$READELF" -lW "$so_file" | awk '$1 == "LOAD" { print $NF }')
    if [[ -z "$aligns" ]]; then
        echo "ERROR: no PT_LOAD segments found in $so_file" >&2
        exit 1
    fi
    for a in $aligns; do
        local dec=$((a))
        if (( dec < 16384 )); then
            echo "ERROR: $so_file has PT_LOAD alignment $a (< 0x4000 / 16 KB)!" >&2
            "$READELF" -lW "$so_file" | grep LOAD >&2
            exit 1
        fi
    done
}

build_go_bridge() {
    local module_dir="$1"
    local lib_name="$2"
    local out_base="$3"
    local go_tags="$4"
    local abi="$5"

    local goarch=""
    local cc=""
    case "$abi" in
        arm64-v8a)
            goarch="arm64"
            cc="$TOOLCHAIN/bin/aarch64-linux-android26-clang"
            ;;
        x86_64)
            goarch="amd64"
            cc="$TOOLCHAIN/bin/x86_64-linux-android26-clang"
            ;;
        *)
            echo "ERROR: unsupported ABI '$abi'" >&2
            exit 1
            ;;
    esac

    local out_dir="$out_base/$abi"
    mkdir -p "$out_dir"
    local out_so="$out_dir/${lib_name}.so"

    echo "==> Building ${lib_name}.so for ${abi} (GOARCH=${goarch}, tags=${go_tags})..."
    (
        cd "$module_dir"
        CGO_ENABLED=1 \
        GOOS=android \
        GOARCH="$goarch" \
        CC="$cc" \
        CGO_CFLAGS="-O2 -fPIC" \
        CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" \
        go build \
            -buildmode=c-shared \
            -trimpath \
            -tags "$go_tags" \
            -ldflags="-s -w -buildid= -extldflags '-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,-soname,${lib_name}.so'" \
            -o "$out_so" \
            .
    )
    # Remove auto-generated .h inside jniLibs (Android packages only .so in jniLibs)
    rm -f "$out_dir/${lib_name}.h"
    verify_16k_alignment "$out_so"
}

echo "==> Building libhev_socks5_tunnel.so via ndk-build for ABIs: ${ABIS[*]}..."
"$NDK_DIR/ndk-build" \
    -C "$SCRIPT_DIR/hev-build" \
    NDK_PROJECT_PATH="$SCRIPT_DIR/hev-build" \
    APP_ABI="${ABIS[*]}" \
    -j"$(nproc)"

for abi in "${ABIS[@]}"; do
    hev_src="$SCRIPT_DIR/hev-build/libs/$abi/libhev_socks5_tunnel.so"
    hev_dst="$ROOT_DIR/worker-xray/src/main/jniLibs/$abi/libhev_socks5_tunnel.so"
    mkdir -p "$(dirname "$hev_dst")"
    cp "$hev_src" "$hev_dst"
    verify_16k_alignment "$hev_dst"
done

for abi in "${ABIS[@]}"; do
    build_go_bridge \
        "$SCRIPT_DIR/core-xray" \
        "libxray_bridge" \
        "$ROOT_DIR/worker-xray/src/main/jniLibs" \
        "netgo" \
        "$abi"

    build_go_bridge \
        "$SCRIPT_DIR/core-mihomo" \
        "libmihomo_bridge" \
        "$ROOT_DIR/worker-mihomo/src/main/jniLibs" \
        "netgo,with_gvisor,cmfa,with_low_memory,no_tailscale,no_zerotier,no_easytier,no_fake_tcp" \
        "$abi"
done

echo ""
echo "==> Native build complete! Summary:"
ls -lh \
    "$ROOT_DIR"/worker-xray/src/main/jniLibs/*/*.so \
    "$ROOT_DIR"/worker-mihomo/src/main/jniLibs/*/*.so
