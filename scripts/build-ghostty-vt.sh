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

if command -v zig >/dev/null 2>&1 && [[ $(zig version 2>/dev/null || true) == "$ZIG_VERSION" ]]; then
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
    (cd "$SOURCE" && "$ZIG" build -Demit-lib-vt --release=safe -Dsimd=true "$@" --prefix "$prefix")
    [[ -f $prefix/include/ghostty/vt.h && -f $prefix/lib/libghostty-vt.a ]] || fail "missing VT artifacts in $prefix"
}

if [[ $mode == host || $mode == all ]]; then
    host="$WORK/host"
    build_vt "$host"
    build_host_test() {
        local output=$1
        shift
        cc -std=c11 -Wall -Wextra -Werror "$@" \
            -I"$host/include" -I"$ROOT/terminal-emulator/src/main/jni/ghostty" \
            -DVT_KITTY_FIXTURE_DIR="\"$ROOT/terminal-emulator/src/test/native/fixtures\"" \
            "$ROOT/terminal-emulator/src/main/jni/ghostty/ghostty_vt_bridge.c" \
            "$ROOT/terminal-emulator/src/main/jni/ghostty/ghostty_vt_graphics.c" \
            "$ROOT/terminal-emulator/src/test/native/ghostty_vt_test.c" \
            "$host/lib/libghostty-vt.a" -lm -lpthread -ldl -o "$output"
    }
    build_host_test "$host/ghostty_vt_test"
    "$host/ghostty_vt_test"
    # Optimized build catches callback lifetime UB that debug builds hide.
    build_host_test "$host/ghostty_vt_test_o2" -O2
    "$host/ghostty_vt_test_o2"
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
    if [[ -n ${GHOSTTY_VT_ABI:-} && ${GHOSTTY_VT_ABI} != arm64-v8a && ${GHOSTTY_VT_ABI} != x86_64 ]]; then
        fail "unsupported GHOSTTY_VT_ABI: $GHOSTTY_VT_ABI (use arm64-v8a or x86_64)"
    fi
    rm -rf "$WORK/jniLibs"
    for abi in arm64-v8a x86_64; do
        case $abi in
            arm64-v8a)
                zig_target=aarch64-linux-android.29
                clang_triple=aarch64-linux-android29
                ;;
            x86_64)
                zig_target=x86_64-linux-android.29
                clang_triple=x86_64-linux-android29
                ;;
        esac
        build_vt "$WORK/$abi" -Dtarget="$zig_target"
        clang="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/${clang_triple}-clang"
        [[ -x $clang ]] || fail 'NDK Android API 29 clang not found'
        mkdir -p "$WORK/jniLibs/$abi"
        "$clang" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared -fvisibility=hidden \
            -Wl,--exclude-libs,ALL -Wl,-z,defs -Wl,-z,max-page-size=16384 -Wl,-soname,libtermux-ghostty.so \
            -I"$WORK/$abi/include" -I"$ROOT/terminal-emulator/src/main/jni/ghostty" \
            "$ROOT/terminal-emulator/src/main/jni/ghostty/ghostty_vt_bridge.c" \
            "$ROOT/terminal-emulator/src/main/jni/ghostty/ghostty_vt_graphics.c" \
            "$ROOT/terminal-emulator/src/main/jni/ghostty/ghostty_vt_jni.c" \
            "$WORK/$abi/lib/libghostty-vt.a" -lm -ldl -llog \
            -o "$WORK/jniLibs/$abi/libtermux-ghostty.so"
    done
    (cd "$ROOT" && unset JITPACK_NDK_VERSION && ./gradlew :terminal-emulator:assembleDebugAndroidTest)
    apk_dir="$ROOT/terminal-emulator/build/outputs/apk/androidTest/debug"
    mapfile -t apks < <(find "$apk_dir" -maxdepth 1 -type f -name '*.apk' -print)
    [[ ${#apks[@]} -eq 1 ]] || fail 'expected exactly one debug androidTest APK'
    tmp=$(mktemp -d)
    trap 'rm -rf -- "$tmp"' EXIT
    unzip -Z1 "${apks[0]}" > "$tmp/entries"
    for abi in arm64-v8a x86_64; do
        for name in libtermux.so libtermux-ghostty.so; do
            grep -Fxq "lib/$abi/$name" "$tmp/entries" || fail "APK missing lib/$abi/$name"
        done
    done
    if grep '^lib/' "$tmp/entries" | grep -Ev '^lib/($|((arm64-v8a|x86_64)/($|[^/]+\.so$)))' >/dev/null; then
        fail 'APK contains unexpected native library paths or ABIs'
    fi
    for abi in arm64-v8a x86_64; do
        case $abi in
            arm64-v8a) elf_machine=AArch64 ;;
            x86_64) elf_machine='Advanced Micro Devices X86-64' ;;
        esac
        unzip -q "${apks[0]}" "lib/$abi/*.so" -d "$tmp"
        "$readelf" --dyn-syms -W "$tmp/lib/$abi/libtermux-ghostty.so" > "$tmp/symbols"
        awk '$4 == "FUNC" && $5 == "GLOBAL" && $6 == "DEFAULT" && $7 != "UND" { print $8 }' \
            "$tmp/symbols" > "$tmp/exports"
        for method in Create Feed FeedChunked Resize Reset GraphicsPrepare GraphicsFrameCopy GraphicsFrameFree GraphicsFetchImage GraphicsPixelsInfo GraphicsPixelsCopy GraphicsPixelsFree Metadata ConsumeMetadataChanged Colors Hyperlink Snapshot Drain DrainStream State MouseState CopyRow CopyPalette SetPalette ResetPalette SetColor ResetColor ScrollViewport SetViewportRow ClearScrollCounter TakeEvents KeyboardSupported EncodeKey EncodeMouse NotificationCount Notification ClearNotifications Osc99Count Osc99Notification ClearOsc99Notifications ConsumeNotificationReset ClipboardRequestCount ClipboardRequest ClipboardRequestBel ClearClipboardRequests ConsumeClipboardReset SetClipboardHost Paste PasteImage Progress RenderHeld Mode SetColorScheme EncodeFocus EncodeColorScheme SetResizeWindowEnabled TakeResizeRequest SetTerminfoName SetXtversion SetCursorDefaults SemanticPromptCount SemanticPrompt ClearSemanticPrompts ConsumeSemanticPromptReset ProgramStatusGeneration ProgramStatusSnapshot Destroy; do
            printf 'Java_com_termux_terminal_GhosttyVt_native%s\n' "$method"
        done | LC_ALL=C sort > "$tmp/expected-jni"
        awk '/^Java_/' "$tmp/exports" | LC_ALL=C sort > "$tmp/actual-jni"
        cmp -s "$tmp/expected-jni" "$tmp/actual-jni" || fail 'Ghostty JNI exports do not match expected methods'
        "$readelf" --dyn-syms -W "$tmp/lib/$abi/libtermux.so" > "$tmp/termux-symbols"
        awk '$4 == "FUNC" && $5 == "GLOBAL" && $6 == "DEFAULT" && $7 != "UND" { print $8 }' \
            "$tmp/termux-symbols" > "$tmp/termux-exports"
        for method in createSubprocess setPtyWindowSize setPtyUTF8Mode waitFor close setNonBlocking; do
            symbol="Java_com_termux_terminal_JNI_$method"
            grep -Fxq "$symbol" "$tmp/termux-exports" || fail "missing JNI export: $symbol"
        done
        for lib in "$tmp/lib/$abi"/*.so; do
            "$readelf" -hW "$lib" > "$tmp/header"
            grep -Eq "Machine:[[:space:]]+${elf_machine}[[:space:]]*$" "$tmp/header" || fail "not ${elf_machine}: $lib"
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
    done
    printf 'Validated Android APK: %s\n' "${apks[0]}"
fi
