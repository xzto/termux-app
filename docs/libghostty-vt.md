# libghostty-vt test session path

This is an **opt-in debug path**. The instrumentation tests target `TerminalSession` and its real Android PTY; the opt-in app wiring is described under **Opt-in debug app build** below. Only builds configured with `-PghosttyVt=true` get the Ghostty Java classes and JNI library: the `terminal-emulator` debug variant (including its instrumentation APK) and the app debug variant. No personal signing key is required. Normal builds, the Java parser/renderer and release builds do not depend on Ghostty.

**Integration prerequisite:** the PTY tests and the app wiring use the public `TerminalSession` constructor with a final `SessionBackendFactory` argument and the package-private `getFrame()` (null before initialization and for Java). The old session API cannot compile these tests. Host, unit and Android build checks pass for this integrated tree, including a debug app APK with x86_64 native artifacts.

## Desktop checks

Use an integrated checkout on Linux x86-64, including the session routing prerequisite and any untracked sources. Do not use the Java prototype archive. Verify `git status -sb` before starting.

The host test needs Bash, Git, curl, GNU coreutils, tar/xz, a C compiler and network access. Android additionally needs JDK 17, the Android SDK (`ANDROID_HOME`, platform 36, build tools, accepted licenses), NDK `29.0.14206865`, unzip and awk. Use an absolute SDK path. The wrapper downloads Gradle. The script uses the SDK's side-by-side NDK unless `ANDROID_NDK_HOME` is set; keep both pointing to the same installation.

```sh
# From termux-app/. No adb or installation in these commands.
scripts/build-ghostty-vt.sh             # host test, then Android arm64-v8a APK + ELF checks
# Or independently: scripts/build-ghostty-vt.sh host  /  scripts/build-ghostty-vt.sh android
GHOSTTY_VT_ABI=x86_64 scripts/build-ghostty-vt.sh android  # explicit ABI override
./gradlew :terminal-emulator:testDebugUnitTest  # default Java path, without -PghosttyVt
```

The script uses the exact Zig version on PATH or downloads and verifies the Linux x86-64 archive. It fetches only the pinned Ghostty commit. Generated tools, checkout, headers, archives, host test and JNI library live in `build/ghostty-vt/`. Run the script again after changing native code; **Gradle alone does not rebuild the JNI library**. Do not set `ghosttyVt` globally: it restricts native builds to one ABI (default arm64-v8a) and is intended for opt-in debug builds only. Select the ABI explicitly with `GHOSTTY_VT_ABI` for the script or `-PghosttyVtAbi=arm64-v8a|x86_64` for Gradle; the default remains arm64-v8a. Normal builds without `-PghosttyVt` still target four ABIs and minSdk 21, and have no Ghostty classes or native library.

`android` assembles, but does not run, `terminal-emulator/build/outputs/apk/androidTest/debug/*.apk`. It checks for both `libtermux.so` and `libtermux-ghostty.so`, packaged ABI paths, the selected ABI's ELF machine (AArch64 or x86-64), 16 KiB or larger LOAD alignment, JNI exports and absence of a dynamic Ghostty dependency. This is not proof that Android can load the library. The Android test uses a debug test identity, not a release Termux package.

## Opt-in debug app build

After producing the native library with the script above, build the app debug APK with the same ABI. The debug variant adds `app/src/ghosttyDebug` and `terminal-emulator/src/ghosttyDebug` plus the prebuilt `build/ghostty-vt/jniLibs`; `BuildConfig.GHOSTTY_VT_ENABLED` is true only in this build, and `-PghosttyVt` narrows native builds to the selected ABI. Release builds never include the Ghostty source sets or `libtermux-ghostty.so` and always keep `BuildConfig.GHOSTTY_VT_ENABLED` false; normal builds without `-PghosttyVt` keep four ABIs and minSdk 21.

```sh
GHOSTTY_VT_ABI=x86_64 scripts/build-ghostty-vt.sh android  # or arm64-v8a
./gradlew -PghosttyVt=true -PghosttyVtAbi=x86_64 :app:assembleDebug
```

In the debug app open Settings -> Debugging -> **Ghostty Terminal Backend** (off by default) and enable it before creating a new session. Only new sessions use Ghostty; running sessions keep their existing backend. Selection is attempted once per new session and falls back to the Java backend, with a logcat warning, when API level < 29, no `arm64-v8a`/`x86_64` ABI is supported, or `libtermux-ghostty.so` cannot be loaded. Passing an explicit factory through the `TerminalSession` API never silently falls back.

This is libghostty-vt inside Termux, not the Ghostty application, so Ghostty sessions use honest Termux-specific environment values: `TERM=xterm-termux-ghostty`, `COLORTERM=truecolor`, `TERM_PROGRAM=termux-ghostty` and `TERM_PROGRAM_VERSION` set to the Termux app version. Java/default sessions keep the existing `TERM=xterm-256color` and `COLORTERM=truecolor` environment with no `TERM_PROGRAM` added. Each session gets a new environment map; no shared environment array or map is mutated.

**Terminfo setup:** `xterm-termux-ghostty` is a custom entry and is not shipped by Termux packages. If `$PREFIX/share/terminfo/x/xterm-termux-ghostty` (or `$PREFIX/lib/terminfo` / `$HOME/.terminfo`, optionally `.gz`) is absent when the session starts, the app logs a warning and falls back to `TERM=xterm-256color` instead of setting an unresolvable name. To enable the custom TERM, compile a renamed copy of an existing entry on the device, for example:

```sh
mkdir -p "$PREFIX/share/terminfo"
infocmp -x xterm-256color | sed 's/^xterm-256color/xterm-termux-ghostty/' \
  | tic -x -o "$PREFIX/share/terminfo" -
```

If a newer ncurses ships `xterm-ghostty`, you can instead copy and rename that richer definition, but do not set `TERM=xterm-ghostty` directly. Restart new sessions after installing the entry.

Known limitations of this debug wiring: Ghostty mouse reports and Java image/sixel hooks are no-ops, Kitty keyboard encoding is not wired into the app input path, Kitty PNG decoding is bounded but image compositing is not wired into the renderer here, and the native parser/session lifecycle still follows the session backend contract described below. Do not install these debug APKs on the working phone or treat this path as release-ready.

**Separate approval required:** only after desktop checks pass and installation is approved, use an isolated API 29+ test device/emulator with the selected ABI and no other devices connected. The child requires `/system/bin/sh` with `read -r -t`, `printf` with octal escapes, and `stty` supporting `-echo -icanon min 1 time 0` and `size` on `PATH=/system/bin`. API level alone does not guarantee these utilities. Missing support is a test failure, not a pass or skip.

`./gradlew -PghosttyVt=true :terminal-emulator:connectedDebugAndroidTest` installs and removes test software. Never run it on the working phone or use it as a migration step. Require both `GhosttyVtSmokeTest` and `GhosttyPtySessionTest` cases to actually run and pass; inspect `terminal-emulator/build/reports/androidTests/connected/` for skipped tests and failures. In particular, require both native PTY and default Java selection cases, not just APK assembly.

## Pin and boundary

[`scripts/build-ghostty-vt.sh`](../scripts/build-ghostty-vt.sh) holds the dependency pins and Zig checksum. Ghostty [5123a918](https://github.com/ghostty-org/ghostty/tree/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8) is a development revision, not a stable ABI promise. Its [CI](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/.github/workflows/test.yml) exercises `-Demit-lib-vt` with `aarch64-linux-android` and NDK r29; [flake.nix](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/flake.nix) selects Zig 0.17.1. Here both Zig and NDK Clang target Android API 29, not the NDK revision number. The build enables SIMD (the pinned Wuffs dependency otherwise exports hidden weak `calloc`/`free` stubs that override libc when statically linked) and links the PIC static archive into one opt-in `libtermux-ghostty.so`. Opt-in debug APKs include Ghostty's MIT notice. Review all dependency notices before any distribution.

- `src/ghosttyDebug/jni/ghostty_vt_bridge.{c,h}` in `terminal-emulator` owns a terminal, not a PTY. The normal `Android.mk` does not build it; only the opt-in host/Android script compiles it. The host test and the Android JNI wrapper compile the same C source.
- `src/ghosttyDebug/` owns the opt-in Java wrapper (`GhosttyVt`, `GhosttySessionBackend`, `GhosttyViewport`, `GhosttyBackendFactory`, `GhosttyPngDecoder`), JNI entry points, license, and the prebuilt `libtermux-ghostty.so` source set; only the `-PghosttyVt` debug variant includes it. `app/src/ghosttyDebug/` owns the app debug selector. `src/ghosttyAndroidTest/` keeps only the instrumentation tests. Each Java owner serializes feed, resize, snapshot, drain and close. Use try-with-resources. Feed raw bytes (up to 64 KiB per call); no parser reset at chunk boundaries. A 4 KiB per-instance callback buffer never blocks. Overflow clears the entire pending batch and reports failure **after input consumption**. Do not replay input.
- The C header describes the copied frame. It represents the active grid, not scrollback. Coordinates are zero-based. Grid dimensions are limited to 1–512 per axis; the session adapter passes the actual supplied cell pixel dimensions on creation and resize. Combining text is bounded to `4 * cells + 256` codepoints total; an oversized frame fails rather than returning broken clusters. No grid pointers survive a call. This full scan is for correctness tests, not a per-frame production renderer.
- Matching C and JNI fixtures cover split UTF-8 and CSI, combining and wide cells, styles, cursor, resize, alternate screen, isolated terminals, frame lifetime and DSR reply draining/overflow. The Java side also checks byte ranges and close behavior.

## Test session architecture and limits

The injected adapter owns one native parser and copies its active grid and title after each mutation. A failed copy retains the last readable value; close releases the handle without requiring another snapshot. A mutation can consume input even if copying fails. The session must drain once after construction and each operation (including failed mutations where replies may still be pending), never replay input, and close the backend on startup failure or exit. It must serialize parser access on the main thread, order native replies with user input through one PTY writer, and own title notifications, final output and child cleanup. No input should be mirrored into a Java parser.

The native backend polls OSC 9;4 progress after each refresh and exposes a bounded `TerminalProgress` (`REMOVE`, `NORMAL`, `PAUSED`, `ERROR`, `INDETERMINATE`, percent clamped to 0–100) through `TerminalSession.getProgress()` and `TerminalSessionClient.onProgressChanged()`. Reset, process exit and session removal clear it; Java sessions report no progress. The session list row shows only a bounded progress label.

`GhosttyPtySessionTest` starts the shell through `updateSize` with a private cache directory and explicit environment. Both the injected and public-constructor Java cases check a cursor reply followed by user input, PTY size, separately written UTF-8 and CSI fragments, final output and completion. The native case also requests pixel resize reports, keeps another child active and checks the retained frame after exit. Instrumentation waits have deadlines, and cleanup terminates a hung child; the child's resize wait blocks in `read` because mksh `read -t` aborts a partial line on SIGWINCH. Cleanup requests termination for a live child, waits for completion and checks matching `TermSession…[pid=…]` workers off the main thread. These checks do not establish a general guarantee against hangs or native leaks. PTY reads can coalesce writes; the direct parser fixtures cover exact feed boundaries.

The opt-in debug app path uses `TerminalViewport` for rendering, selection, colors and modes, but it is not release-ready. Before device testing, separately approve installation on an isolated test device. Before any release or distribution, review consumer integration, dependency notices, packaging and security.

At the [pinned C API](https://github.com/ghostty-org/ghostty/tree/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/include/ghostty/vt):

1. Kitty placement/image iteration and `ghostty_key_encoder_set_from_terminal` exist. Direct RGB/RGBA/gray storage is capped at 8 MiB per screen; no file, temporary file or shared-memory graphics are enabled. `GHOSTTY_SYS_OPT_DECODE_PNG` is registered once from `JNI_OnLoad` before terminals start and decodes embedded PNG bytes through `GhosttyPngDecoder` (`BitmapFactory`) with encoded, dimension, pixel and decoded-byte caps; PNG stays disabled if registration fails. Android compositing of fetched images remains separate. Map Android key events to the encoder without duplicating IME input.
2. OSC 8 exposes `ghostty_grid_ref_hyperlink_uri`; copy the URI before mutation, hit-test the correct viewport and require explicit confirmation for HTTP(S) links and strict local `file://` targets resolved through the Termux file-provider roots. Taps go straight to confirmation, while hover and long-press show the full URI with Copy/Open/Cancel.
3. The desktop notification callback covers OSC 9/777. OSC 99 is recognized but routed to the [unimplemented OSC branch](https://github.com/ghostty-org/ghostty/blob/5123a918e0fcac363bbeeb8fbb906a72eaa7a6d8/src/terminal/stream.zig), not simply an unknown number. The unknown-sequence callback also needs a nonzero byte limit. Verify delivery with fixtures before relying on it; otherwise investigate bounded OSC boundary handling via `ghostty_terminal_vt_write_until`. Require opt-in, rate limiting and per-session routing.
