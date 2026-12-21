#!/usr/bin/env bash
set -euo pipefail

readonly GHOSTTY_URL='https://github.com/ghostty-org/ghostty.git'
readonly GHOSTTY_COMMIT='5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8'
readonly ZIG_VERSION='0.17.1'
readonly ZIG_ARCHIVE='zig-x86_64-linux-0.17.1.tar.xz'
readonly ZIG_URL="https://ziglang.org/download/${ZIG_VERSION}/${ZIG_ARCHIVE}"
readonly ZIG_SHA256='3581863e3cbcfd0fce0efc682ce7e9e93da96668a977791d356a26d2a7e9b17a'
readonly NDK_VERSION='29.0.14206865'
ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
readonly ROOT
readonly WORK="$ROOT/build/ghostty-vt"
readonly SOURCE="$WORK/ghostty"

fail() { printf 'error: %s\n' "$*" >&2; exit 1; }
mode=${1:-all}
[[ $# -le 1 && ( $mode == host || $mode == android || $mode == all ) ]] || fail 'usage: build-ghostty-vt.sh [host|android|all]'
[[ $(uname -s) == Linux && $(uname -m) == x86_64 ]] || fail 'requires Linux x86_64'
mkdir -p "$WORK/tools"

if command -v zig >/dev/null 2>&1 && [[ $(zig version) == "$ZIG_VERSION" ]]; then
    ZIG=$(readlink -f -- "$(command -v zig)")
else
    ZIG="$WORK/tools/zig-x86_64-linux-$ZIG_VERSION/zig"
    if [[ ! -x $ZIG ]]; then
        archive="$WORK/tools/$ZIG_ARCHIVE"
        curl --fail --location --output "$archive" "$ZIG_URL"
        printf '%s  %s\n' "$ZIG_SHA256" "$archive" | sha256sum --check --status || fail 'Zig archive checksum mismatch'
        tar -xJf "$archive" -C "$WORK/tools"
    fi
    [[ $("$ZIG" version) == "$ZIG_VERSION" ]] || fail 'incorrect cached Zig version'
fi

if [[ ! -e $SOURCE ]]; then
    (
        checkout_tmp=$(mktemp -d "$WORK/ghostty.tmp.XXXXXXXX")
        trap 'rm -rf -- "$checkout_tmp"' EXIT
        git init -q "$checkout_tmp"
        git -C "$checkout_tmp" remote add origin "$GHOSTTY_URL"
        git -C "$checkout_tmp" fetch --depth 1 origin "$GHOSTTY_COMMIT"
        git -C "$checkout_tmp" checkout --detach FETCH_HEAD
        [[ $(git -C "$checkout_tmp" rev-parse HEAD) == "$GHOSTTY_COMMIT" ]] || fail 'Ghostty checkout is not pinned commit'
        [[ -z $(git -C "$checkout_tmp" status --porcelain --untracked-files=all) ]] || fail 'Ghostty checkout is not clean'
        mv -T -- "$checkout_tmp" "$SOURCE"
    )
fi
[[ $(git -C "$SOURCE" rev-parse HEAD) == "$GHOSTTY_COMMIT" ]] || fail 'Ghostty checkout is not pinned commit'
[[ -z $(git -C "$SOURCE" status --porcelain --untracked-files=all) ]] || fail 'Ghostty checkout is not clean'

build_vt() {
    local prefix=$1
    shift
    (cd "$SOURCE" && "$ZIG" build -Demit-lib-vt --release=safe -Dsimd=false "$@" --prefix "$prefix")
    [[ -f $prefix/include/ghostty/vt.h && -f $prefix/lib/libghostty-vt.a ]] || fail "missing VT artifacts in $prefix"
}

if [[ $mode == host || $mode == all ]]; then
    host="$WORK/host"
    build_vt "$host"
    cc -std=c11 -Wall -Wextra -Werror -I"$host/include" -I"$ROOT/terminal-emulator/src/main/jni" \
        "$ROOT/terminal-emulator/src/main/jni/ghostty_vt_bridge.c" \
        "$ROOT/terminal-emulator/src/test/native/ghostty_vt_test.c" \
        "$host/lib/libghostty-vt.a" -lm -lpthread -ldl -o "$host/ghostty_vt_test"
    "$host/ghostty_vt_test"
fi

if [[ $mode == android || $mode == all ]]; then
    if [[ -z ${ANDROID_NDK_HOME:-} ]]; then
        sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
        [[ -n $sdk ]] || fail 'set ANDROID_NDK_HOME, ANDROID_HOME, or ANDROID_SDK_ROOT'
        ANDROID_NDK_HOME="$sdk/ndk/$NDK_VERSION"
    fi
    export ANDROID_NDK_HOME
    [[ -f $ANDROID_NDK_HOME/source.properties ]] || fail 'NDK source.properties not found'
    grep -Eq "^[[:space:]]*Pkg\\.Revision[[:space:]]*=[[:space:]]*${NDK_VERSION//./\\.}[[:space:]]*$" "$ANDROID_NDK_HOME/source.properties" || fail 'incorrect NDK revision'
    readelf="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
    [[ -x $readelf ]] || fail 'NDK llvm-readelf not found'
    build_vt "$WORK/arm64-v8a" -Dtarget=aarch64-linux-android.29
    clang="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
    [[ -x $clang ]] || fail 'NDK Android API 29 clang not found'
    mkdir -p "$WORK/jniLibs/arm64-v8a"
    "$clang" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared -fvisibility=hidden \
        -Wl,--exclude-libs,ALL -Wl,-z,defs -Wl,-z,max-page-size=16384 -Wl,-soname,libtermux-ghostty.so \
        -I"$WORK/arm64-v8a/include" -I"$ROOT/terminal-emulator/src/main/jni" \
        "$ROOT/terminal-emulator/src/main/jni/ghostty_vt_bridge.c" \
        "$ROOT/terminal-emulator/src/ghosttyAndroidTest/jni/ghostty_vt_jni.c" \
        "$WORK/arm64-v8a/lib/libghostty-vt.a" -lm -ldl -llog \
        -o "$WORK/jniLibs/arm64-v8a/libtermux-ghostty.so"
    (cd "$ROOT" && unset JITPACK_NDK_VERSION && ./gradlew -PghosttyVt=true :terminal-emulator:assembleDebugAndroidTest)
    apk_dir="$ROOT/terminal-emulator/build/outputs/apk/androidTest/debug"
    mapfile -t apks < <(find "$apk_dir" -maxdepth 1 -type f -name '*.apk' -print)
    [[ ${#apks[@]} -eq 1 ]] || fail 'expected exactly one debug androidTest APK'
    tmp=$(mktemp -d)
    trap 'rm -rf -- "$tmp"' EXIT
    unzip -Z1 "${apks[0]}" > "$tmp/entries"
    grep -Fxq 'lib/arm64-v8a/libtermux-ghostty.so' "$tmp/entries" || fail 'APK missing libtermux-ghostty.so'
    if grep '^lib/' "$tmp/entries" | grep -Ev '^lib/($|arm64-v8a/($|[^/]+\.so$))' >/dev/null; then
        fail 'APK contains unexpected native library paths or ABIs'
    fi
    unzip -q "${apks[0]}" 'lib/arm64-v8a/*.so' -d "$tmp"
    "$readelf" --dyn-syms -W "$tmp/lib/arm64-v8a/libtermux-ghostty.so" > "$tmp/symbols"
    awk '$4 == "FUNC" && $5 == "GLOBAL" && $6 == "DEFAULT" && $7 != "UND" { print $8 }' \
        "$tmp/symbols" > "$tmp/exports"
    for method in Create Feed Resize Snapshot Drain Destroy; do
        symbol="Java_com_termux_terminal_GhosttyVt_native$method"
        grep -Fxq "$symbol" "$tmp/exports" || fail "missing JNI export: $symbol"
    done
    for lib in "$tmp"/lib/arm64-v8a/*.so; do
        "$readelf" -hW "$lib" > "$tmp/header"
        grep -Eq 'Machine:[[:space:]]+AArch64[[:space:]]*$' "$tmp/header" || fail "not AArch64: $lib"
        "$readelf" -lW "$lib" > "$tmp/program-headers"
        mapfile -t alignments < <(awk '$1 == "LOAD" {print $NF}' "$tmp/program-headers")
        [[ ${#alignments[@]} -gt 0 ]] || fail "no LOAD segments: $lib"
        for alignment in "${alignments[@]}"; do
            [[ $alignment =~ ^0x[0-9a-fA-F]+$ ]] || fail "invalid LOAD alignment: $lib"
            (( alignment >= 0x4000 )) || fail "LOAD alignment below 16 KiB: $lib"
        done
        "$readelf" -dW "$lib" > "$tmp/dynamic"
        if grep -Ei 'NEEDED.*\[[^]]*ghostty[^]]*\]' "$tmp/dynamic" >/dev/null; then
            fail "shared Ghostty dependency: $lib"
        fi
    done
    printf 'Validated Android APK: %s\n' "${apks[0]}"
fi
