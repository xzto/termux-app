# Terminal protocols and features

This summarizes terminal protocol support for the default libghostty-vt Ghostty backend in Termux. Each session has one active parser; bytes are never mirrored into a second emulator. Host-side features are bounded and opt-in, and escape sequences never auto-open files or URLs or trigger network side effects. Ghostty sessions use Termux-specific environment values (`TERM=xterm-termux-ghostty`, `TERM_PROGRAM=termux-ghostty`, `COLORTERM=truecolor`); there is no Ghostty branding or `TERM=xterm-ghostty`.

## Test evidence

Features are grouped by the strongest evidence currently available. Device/runtime verification refers only to the earlier x86_64 API33 lab baseline (screenshots/instrumentation/showcase); it was not rerun after late features. See [Confidence / testing gaps](#confidence--testing-gaps) for the overall assessment.

## Supported

### Device/runtime verified earlier (x86_64 API33 lab baseline)

- **Ghostty backend viewport/renderer**: rendering, viewport and column widths come from libghostty-vt; earlier baseline covered 24 instrumentation tests.
- **Kitty graphics**: direct RGB/RGBA/gray and embedded PNG; bounded storage, placement and animation. Earlier baseline verified direct RGB/RGBA/PNG output, a real cat image visible, and cleanup. File, temp-file and shared-memory mediums are excluded (see below).
- **Kitty keyboard + xterm modifyOtherKeys**: both input encodings are handled. Earlier baseline covered the Kitty keyboard showcase; xterm modifyOtherKeys has host/JVM/build coverage only.
- **Session environment and terminfo**: `TERM=xterm-termux-ghostty` and the installed `xterm-termux-ghostty` terminfo entry were verified in the earlier baseline.
- **Basic showcase flows**: earlier baseline exercised basic protocol showcase flows; a deliberate full 20-showcase rerun was not performed after late features.
- **Old settings UI**: the previous settings UI was exercised in the earlier baseline; the dedicated settings page and search are not device-verified.

### Host native + JVM/Robolectric + default x86_64 build; not device-runtime verified

- **OSC 8 hyperlinks**: http/https links; local `file://` requires strict validation and provider-root checks; tap/click or long-press opens the single Copy/Open/Cancel confirmation prompt, and Open launches directly. Native hit-testing is host-tested; the Android chooser and tap UI are untested on device.
- **OSC 9 / OSC 777 notifications**: bounded display; opt-in with `terminal-notifications=true`.
- **OSC 99 notifications (subset)**: title/body/close only with Kitty defaults `p=title` and `d=1`; `o=always` (default), `unfocused` and `invisible` control focus/visibility suppression, and `i`/`o` pairs drive chunk assembly and duplicate suppression. Unknown single-letter metadata keys (including uppercase and repeated keys, and values containing `=`) are ignored individually; `a` accepts comma-separated Kitty action lists with optional `-` prefixes (ignored, no actions are performed). A non-occasion `o=<id>` is treated as a legacy occurrence id for chunk merge/dedupe (best-effort compatibility; Kitty defines `o` as occasion). Queries, icons, buttons and sounds are ignored per chunk. The parser fix has host native and JVM/Robolectric coverage, but no device runtime verification.
- **OSC 9;4 progress**: progress state and value exposed.
- **OSC 52 clipboard (default `c`)**: opt-in with `terminal-clipboard-writes=true` (confirmation for writes; `terminal-clipboard-writes-always=true` skips prompts while writes stay enabled, legacy `terminal_clipboard_writes_always` migrated once) and `terminal-clipboard-reads=true` (otherwise empty reply); native sessions use the pinned clipboard callbacks, raw scanner remains for direct native bridge tests; rate and size bounds. Non-`c` selections are gated by policy.
- **OSC 5522 Kitty clipboard + mode 5522 paste (text MIME only)**: strict text MIME validation, 64 KiB write cap, opt-in reads/rate limit, async confirmation (`EBUSY`), bounded password grants cleared on RIS/reset/close, mode 5522 listing paste events.
- **Paste safety, native paste API, mode 2004 (bracketed paste)**: `ghostty_terminal_paste` replaces C0/DEL/C1 controls with spaces, frames mode 2004 once or emits mode 5522 paste events; 64 KiB UTF-8 cap shared with the `TerminalPaste` policy.
- **OSC 7 / OSC 1337 `CurrentDir`**: Ghostty captures the raw payload; the host accepts strict local `file:///` URIs (no remote authority or userinfo) and strict bare absolute paths (including spaces), rejects relative/empty paths, controls, C1, NUL, DEL, bidi overrides, backslashes, query/fragment delimiters and malformed percent escapes or UTF-8, decodes strict UTF-8 percent bytes and normalizes the path without touching the filesystem. The sanitized directory is exposed via `TerminalSession.getCurrentWorkingDirectory()` and `TerminalSessionClient.onCurrentWorkingDirectoryChanged()`, and is cleared on RIS, reset, process exit, close and session removal. New sessions continue to use the existing `/proc` cwd (or default directory), never the escape-sequence value; it returns null when unset, invalid or cleared. No network, file open or automatic navigation is performed.
- **Mouse reporting modes + SGR**: buttons, motion, wheel and modifiers across X10/UTF-8/SGR/URXVT/SGR-Pixels; right/middle/hover routed while tracking is active.
- **OSC 22 pointer shape**: bounded shape query from libghostty (`text` initial, unknown names ignored, empty resets to `text`); mouse/stylus hover maps to Android system `PointerIcon`s on API 24+ with default fallback (no-op pre-24).
- **`XTSHIFTESCAPE`**: capture toggle for Shift+mouse reporting; unset/false lets Shift bypass mouse tracking and keeps existing click, motion, wheel and hover gesture behavior, while true sends Shift reports to the application.
- **Focus reporting (1004)**: CSI I/O emitted only for the active/current running session while mode 1004 is enabled; window focus loss/background clears state.
- **Synchronized output (2026)**: `CSI ? 2026 h/l` coalesces redraws; 500 ms max hold; reset, RIS, exit and background wake.
- **Color scheme (2031 / CSI ? 996)**: app dark/light scheme and Termux palette/fg/bg/cursor pushed to Ghostty; CSI ? 996 queries and unsolicited mode 2031 reports use bounded FIFO replies, and OSC 4/10/11/12 queries match the Termux theme.
- **Resize window requests (CSI 8 t / DECCOLM) (opt-in)**: disabled by default; enable with `terminal-resize-window=true` or under Terminal Features. The native callback clamps to 1–512 and resizes the grid synchronously so trailing output in the same write uses the new width, then records the effective grid for the session main thread to update the PTY/transport; RIS and explicit reset keep the applied grid pending for host sync, while exit, close and removal discard pending requests.
- **OSC 133 semantic prompt marks**: bounded prompt/input/output/command-end events with sanitized, capped command and error text; current state exposed through the session and default client callback. RIS, reset, close and removal clear state.
- **OSC 7501 program status**: bounded record table (max 256, specification field limits) with id subtrees, ancestor app inheritance and sanitized text; `OSC 7501;?` support queries answered through the bounded write-PTY reply path. Prompt start drops working/blocked records; RIS, reset and close clear all; no Android notifications, intents or URL side effects.
- **`XTGETTCAP TN`**: the native terminal reports its configured terminfo name hex-encoded; the app sets `xterm-termux-ghostty` when its terminfo entry resolves, otherwise `xterm-256color`, using the same helper as the Ghostty session environment. An unset or empty name leaves `TN` unanswered while other capabilities keep the static map.
- **Identity/query callbacks (`XTVERSION`, DA, ENQ) and cursor defaults**: the Ghostty backend answers `XTVERSION` with a bounded printable-ASCII `Termux <version>` string (default `Termux`, never Ghostty or xterm branding), ENQ with a fixed bounded `Termux`, and keeps libghostty's honest DA defaults (VT220 + ANSI color).

### JVM/Robolectric + build only; no device runtime
- **Extra-key `SHIFT`/backtab and toolbar colors**: active `SHIFT` encodes Shift+Tab/arrows through the Ghostty key path, one-shot sticky modifiers clear on handled shortcuts/session-manager keys, and both the extra-keys bar and swipe-to text input follow the active terminal palette. Derived colors target 4.5:1 normal/hint/selected text and 3:1 cursor, focus border, handles and active background; selection background reaches 3:1 when the base foreground/background contrast allows, else at least 1.5:1 while keeping selected text 4.5:1. Palettes below 7:1 use high-contrast black/white text, and palettes below 1.5:1 or invalid colors fall back to the app theme. Covered with JVM/Robolectric and a fake backend only; no device runtime verification yet.
- **OSC 1337 `Copy` + non-`c` OSC 52 selections (text)**: text writes use the same confirmation path; selections are gated by policy. Direct coverage is conservative and low.
- **Light/dark terminal themes**: `theme-light` / `theme-dark` select bounded `~/.termux/themes/<name>.properties` files (`colors.properties` format; `selection` is validated for compatibility but ignored by the renderer) following `night-mode` (`true`/`false`/`system`), with safe name/path validation and fallback to `colors.properties` or defaults; applied to Ghostty sessions at service initialization, session creation, reload and night-mode changes, with one resolved dark/light decision shared by palette and color scheme. Catppuccin Latte/Mocha preset files are included in the lab Termux assets. Theme files were installed live, but there is no visual or system-theme-switch device test.

### Host/build only; no direct device tests

- **OSC 21 Kitty color**: handled internally; no direct tests beyond build/host coverage.
- **In-band size reports (2048)**: mode 2048 size reports use the current grid and cell geometry; not gated by the resize-request preference. Mostly host/build coverage; no direct device test.

## Termux app integration

All of these are JVM/Robolectric + default x86_64 build only, not device-runtime verified: **termux.properties** includes, terminal feature toggles and clipboard `always-allow`; **Settings** Terminal Features page and settings search (the old settings UI was covered in the earlier device baseline); **Sessions** navigation/panel, shortcuts, number shortcuts and kill; **Key-remap** configures `key-remap` hardware/extra-key chords to named keys through the active backend key encoder or to `copy`/`paste` actions using the existing selection and clipboard paths (absent or disabled leaves input unchanged; matched chords consume key down/up without reaching the PTY; examples include configurable Ctrl+Backspace→Alt+Backspace and Ctrl+Shift+C/V copy/paste), no device keyboard test.

## Not supported / excluded

- **Sixel / iTerm2 inline images**: not supported; not required and not provided by libghostty-vt.
- **Kitty graphics file/temp-file/SHM mediums**: excluded (security); only direct RGB/RGBA/gray and embedded PNG.
- **Kitty multiple-cursors protocol (Kitty 0.43+)**: unsupported; the pinned libghostty lacks parser and renderer support.
- **OSC 66 text sizing**: not supported, excluded.
- **OSC 3008 hierarchical context**: not supported, excluded.
- **OSC 72 drag-and-drop**: not supported, excluded.
- **Other OSC 1337 commands**: not supported; `File`, `MultipartFile`, `SetMark`, `SetColors`, `SetProfile` ignored by the pinned libghostty.
- **Win32 input mode (9001)**: not applicable on Android.
- **Title report (`CSI 21 t`), XT checksum, glyph protocol**: disabled; kept disabled by default for security.

## Confidence / testing gaps

- **Overall confidence**: the core Ghostty foundation (viewport/renderer, Kitty graphics, Kitty keyboard showcase, TERM/terminfo setup) has high confidence from the earlier x86_64 API33 lab baseline. Newer protocol slices have medium confidence from host native, JVM/Robolectric and default x86_64 build coverage. Android UI integration paths (permissions, clipboard, hyperlink chooser, themes, keyboard/UI flows) have low or untested confidence until a lab pass.
- No full deliberate 20-showcase rerun has been done after late features.
- Many Android UI, permission, clipboard, chooser, theme and keyboard paths are only unit-tested.
- Recent instrumentation tests compiled but were not executed on the lab.
- Device/lab runtime validation is x86_64 API33 only; there is no ARM64 runtime validation.
- Runtime checks still cover the earlier opt-in x86_64 lab baseline only; after promotion default debug and release builds ship Ghostty for arm64-v8a and x86_64 with minSdk/targetSdk 29, and no device/lab pass has been rerun. The Java backend classes have been deleted.
- OSC 99 defaults, metadata handling and occasion fixes have host native and JVM/Robolectric coverage only; no device runtime verification.
- Remaining feature gaps: OSC 1337 Copy/non-`c` selections have conservative low direct coverage; key-remap has JVM/Robolectric + default x86_64 build coverage only and no device keyboard test.
