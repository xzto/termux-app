# libghostty-vt smoke path

This is a **test harness**, not an interactive terminal backend. The normal app, Java parser, Android PTY, renderer and release builds do not load Ghostty. Only the `terminal-emulator` instrumentation APK gets the JNI library and its Java owner. No personal signing key is required.

## Desktop checks

Use the `libghostty-vt` checkout on Linux x86-64. Bring the whole workspace privately, including `.git` and untracked changes if not committed. Do not use the Java prototype archive. Verify `git status -sb` before starting.

The host test needs Bash, Git, curl, GNU coreutils, tar/xz, a C compiler and network access. Android additionally needs JDK 17, the Android SDK (`ANDROID_HOME`, platform 36, build tools, accepted licenses), NDK `29.0.14206865`, unzip and awk. Use an absolute SDK path. The wrapper downloads Gradle. The script uses the SDK's side-by-side NDK unless `ANDROID_NDK_HOME` is set; keep both pointing to the same installation.

```sh
# From termux-app/. No adb or installation in these commands.
scripts/build-ghostty-vt.sh             # host test, then Android APK + ELF checks
# Or independently: scripts/build-ghostty-vt.sh host  /  scripts/build-ghostty-vt.sh android
./gradlew :terminal-emulator:testDebugUnitTest  # default Java path, without -PghosttyVt
```

The script uses the exact Zig version on PATH or downloads and verifies the Linux x86-64 archive. It fetches only the pinned Ghostty commit. Generated tools, checkout, headers, archives, host test and JNI library live in `build/ghostty-vt/`. Run the script again after changing native code; **Gradle alone does not rebuild the JNI library**. Do not set `ghosttyVt` globally: it restricts the library module to arm64-v8a and API 29+ for this test invocation. The normal project still targets four ABIs and minSdk 21.

`android` assembles, but does not run, `terminal-emulator/build/outputs/apk/androidTest/debug/*.apk`. It checks packaged ABI paths, AArch64 ELF headers, 16 KiB or larger LOAD alignment, JNI exports and absence of a dynamic Ghostty dependency. This is not proof that Android can load the library. The Android test uses a debug test identity, not a release Termux package.

**Separate approval required:** only after approval, on an isolated arm64-v8a API 29+ test device/emulator with no other devices connected, run `./gradlew -PghosttyVt=true :terminal-emulator:connectedDebugAndroidTest`. This task installs and removes test software. Never use it as a migration step. Require the `GhosttyVtSmokeTest` cases to actually run and pass; inspect `terminal-emulator/build/reports/androidTests/connected/` for skipped tests and failures.

## Pin and boundary

[`scripts/build-ghostty-vt.sh`](../scripts/build-ghostty-vt.sh) holds the dependency pins and Zig checksum. Ghostty [5123a918](https://github.com/ghostty-org/ghostty/tree/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8) is a development revision, not a stable ABI promise. Its [CI](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/.github/workflows/test.yml) exercises `-Demit-lib-vt` with `aarch64-linux-android` and NDK r29; [flake.nix](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/flake.nix) selects Zig 0.17.1. Here both Zig and NDK Clang target Android API 29, not the NDK revision number. The smoke build disables SIMD and links the PIC static archive into one test-only `.so`. The test APK includes Ghostty's MIT notice. Review all dependency notices before any distribution.

- `src/main/jni/ghostty_vt_bridge.{c,h}` in `terminal-emulator` owns a terminal, not a PTY. The normal `Android.mk` does not build it. The host test and the Android JNI wrapper compile the same C source.
- `src/ghosttyAndroidTest/` owns the opt-in Java wrapper, JNI entry points, tests and license. Each Java owner serializes feed, resize, snapshot, drain and close. Use try-with-resources. Feed raw bytes (up to 64 KiB per call); no parser reset at chunk boundaries. A 4 KiB per-instance callback buffer never blocks. Overflow clears the entire pending batch and reports failure **after input consumption**. Do not replay input.
- The C header describes the copied frame. It represents the active grid, not scrollback. Coordinates are zero-based. Grid dimensions are limited to 1–512 per axis; resize uses synthetic 8×16 pixel cells. Combining text is bounded to `4 * cells + 256` codepoints total; an oversized frame fails rather than returning broken clusters. No grid pointers survive a call. This full scan is for correctness tests, not a per-frame production renderer.
- Matching C and JNI fixtures cover split UTF-8 and CSI, combining and wide cells, styles, cursor, resize, alternate screen, isolated terminals, frame lifetime and DSR reply draining/overflow. The Java side also checks byte ranges and close behavior.

## Before live sessions

Keep one parser per session. `TerminalSession.updateSize` and `MainThreadHandler` need a backend boundary before connecting native input. Separate PTY shutdown from display lifetime: the completion message and selection can outlive the child process. The existing 4 KiB `ByteQueue.write` may block; design ordered, bounded reply delivery off the UI thread. The renderer and view need a history/viewport contract preserving selection, graphemes, colors, IME and extra keys. A smoke frame is insufficient.

At the [pinned C API](https://github.com/ghostty-org/ghostty/tree/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/include/ghostty/vt):

1. Kitty placement/image iteration and `ghostty_key_encoder_set_from_terminal` exist. The harness disables image storage; no file, temporary file or shared-memory graphics are enabled. Live graphics require bounded decoding and Android compositing. Map Android key events to the encoder without duplicating IME input.
2. OSC 8 exposes `ghostty_grid_ref_hyperlink_uri`; copy the URI before mutation, hit-test the correct viewport and require explicit HTTP(S) confirmation.
3. The desktop notification callback covers OSC 9/777. OSC 99 is recognized but routed to the [unimplemented OSC branch](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/src/terminal/stream.zig), not simply an unknown number. The unknown-sequence callback also needs a nonzero byte limit. Verify delivery with fixtures before relying on it; otherwise investigate bounded OSC boundary handling via `ghostty_terminal_vt_write_until`. Require opt-in, rate limiting and per-session routing.
