#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)
HOST="$ROOT/build/ghostty-vt/host"
FUZZ_WORK="$ROOT/build/ghostty-vt/fuzz"
JNI_DIR="$ROOT/terminal-emulator/src/main/jni/ghostty"
TEST_SRC="$ROOT/terminal-emulator/src/test/native/ghostty_vt_fuzz.c"
FIXTURE_DIR="$ROOT/terminal-emulator/src/test/native/fixtures"

SECONDS_LIMIT=${FUZZ_SECONDS:-60}
ITERATIONS=${FUZZ_ITERATIONS:-20000}
SEED=${FUZZ_SEED:-1}
MODE=${FUZZ_MODE:-auto}
RSS_MB=${FUZZ_RSS_MB:-2048}

fail() { printf 'error: %s\n' "$*" >&2; exit 1; }

case $MODE in
    auto|libfuzzer|standalone) ;;
    *) fail "FUZZ_MODE must be auto, libfuzzer, or standalone" ;;
esac

if [[ ! -f $HOST/include/ghostty/vt.h || ! -f $HOST/lib/libghostty-vt.a ]]; then
    "$ROOT/scripts/build-ghostty-vt.sh" host
fi

cc_cmd=()
if [[ -n ${CC:-} ]]; then
    read -r -a cc_cmd <<< "$CC"
else
    if command -v clang >/dev/null 2>&1; then cc_cmd=(clang)
    elif command -v cc >/dev/null 2>&1; then cc_cmd=(cc)
    else fail 'no host C compiler found (set CC)'
    fi
fi
[[ ${#cc_cmd[@]} -gt 0 ]] || fail 'CC is empty'
command -v "${cc_cmd[0]}" >/dev/null 2>&1 \
    || fail "host C compiler not found: ${cc_cmd[0]} (set CC)"

tmp=$(mktemp -d "${TMPDIR:-/tmp}/termux-ghostty-fuzz.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$FUZZ_WORK/artifacts"

printf 'int main(void){return 0;}\n' > "$tmp/probe.c"
printf 'int LLVMFuzzerTestOneInput(const unsigned char *d, unsigned long n){return d && n;}\n' \
    > "$tmp/fuzzprobe.c"
san_flags=(-fsanitize=address,undefined -fno-sanitize-recover=undefined)
if ! "${cc_cmd[@]}" -std=c11 "${san_flags[@]}" "$tmp/probe.c" -o "$tmp/probe" \
    2>"$tmp/asan-probe.err"; then
    cat "$tmp/asan-probe.err" >&2
    fail "host compiler '${cc_cmd[*]}' cannot build ASan/UBSan binaries (use clang with sanitizer runtimes, or set CC)"
fi

libfuzzer_flags=(-fsanitize=fuzzer,address,undefined -fno-sanitize-recover=undefined)
use_libfuzzer=false
if [[ $MODE != standalone ]] \
    && "${cc_cmd[@]}" -std=c11 "${libfuzzer_flags[@]}" "$tmp/fuzzprobe.c" \
        -o "$tmp/fuzzprobe" 2>"$tmp/libfuzzer-probe.err"; then
    use_libfuzzer=true
fi
if [[ $MODE == libfuzzer && $use_libfuzzer == false ]]; then
    cat "$tmp/libfuzzer-probe.err" >&2
    fail "FUZZ_MODE=libfuzzer requires '${cc_cmd[*]}' to support -fsanitize=fuzzer,address,undefined"
fi

export ASAN_OPTIONS="${ASAN_OPTIONS:+$ASAN_OPTIONS:}quarantine_size_mb=0:thread_local_quarantine_size_kb=0:allocator_release_to_os_interval_ms=1"
export UBSAN_OPTIONS="${UBSAN_OPTIONS:+$UBSAN_OPTIONS:}print_stacktrace=1:halt_on_error=1"

common=(-std=c11 -g -O1 -fno-omit-frame-pointer -Wall -Wextra -Werror
        -I"$HOST/include" -I"$JNI_DIR"
        -DVT_FUZZ_FIXTURE_DIR="\"$FIXTURE_DIR\"")
sources=("$JNI_DIR/ghostty_vt_bridge.c" "$JNI_DIR/ghostty_vt_graphics.c" "$TEST_SRC")
link=("$HOST/lib/libghostty-vt.a" -lm -lpthread -ldl)

"${cc_cmd[@]}" "${common[@]}" "${san_flags[@]}" "${sources[@]}" "${link[@]}" \
    -o "$FUZZ_WORK/ghostty_vt_fuzz_standalone"

corpus="$tmp/corpus"
"$FUZZ_WORK/ghostty_vt_fuzz_standalone" --make-seeds "$corpus"
"$FUZZ_WORK/ghostty_vt_fuzz_standalone" --self-check "$corpus"

if [[ $use_libfuzzer == true ]]; then
    "${cc_cmd[@]}" "${common[@]}" -DFUZZ_LIBFUZZER "${libfuzzer_flags[@]}" \
        "${sources[@]}" "${link[@]}" -o "$FUZZ_WORK/ghostty_vt_fuzz"
    printf 'running libFuzzer for %ss (artifacts in %s/artifacts)\n' \
        "$SECONDS_LIMIT" "$FUZZ_WORK"
    "$FUZZ_WORK/ghostty_vt_fuzz" \
        -max_total_time="$SECONDS_LIMIT" -timeout=10 \
        -rss_limit_mb="$RSS_MB" -max_len=131072 \
        -artifact_prefix="$FUZZ_WORK/artifacts/" "$corpus"
else
    printf 'running deterministic standalone fuzzer (iterations=%s, time cap=%ss; set FUZZ_SECONDS=0 for an unbounded reproducible run; FUZZ_RSS_MB applies to libFuzzer only)\n' \
        "$ITERATIONS" "$SECONDS_LIMIT"
    "$FUZZ_WORK/ghostty_vt_fuzz_standalone" \
        --iterations "$ITERATIONS" --seconds "$SECONDS_LIMIT" --seed "$SEED" \
        --artifact-dir "$FUZZ_WORK/artifacts" "$corpus"
fi
