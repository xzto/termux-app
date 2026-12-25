# Protocol Showcase

A self-contained terminal protocol test TUI for Termux / terminal emulators.
It is a single portable C99/POSIX executable using only `termios` and ANSI escape
sequences (no ncurses, no external runtime files). Every showcase can be run
individually from a menu and returns to the menu with all test modes cleaned up,
or the menu can run all showcases in sequence.

The program is intentionally standalone: all test images are generated or
embedded in memory (direct RGB, direct RGBA, a valid RGBA PNG built at runtime
with stored-deflate zlib + CRC32 + Adler32, an embedded 48x48 real-cat PNG,
and a direct RGBA real-cat fixture expanded from the same quantized palette
map). No external runtime files or network access are used.

## Protocols covered (21 showcases)

| # | Slug | Protocol / what to check |
|---|------|--------------------------|
| 1 | `basic` | SGR attributes, 16/256/24-bit colors, DECSCUSR cursor shapes, DECSC/DECRC, CPR (`CSI 6 n`) and primary DA (`CSI c`) queries |
| 2 | `osc8` | OSC 8 hyperlinks, id parameter, close sequence and plain text after close |
| 3 | `title_palette` | OSC 0/2 title, OSC 4 palette query/set/reset (104), OSC 10/11/12 color queries |
| 4 | `kitty_graphics` | Kitty graphics query (`a=q`), chunked transmit-only (`a=t`) direct RGB (`f=24`), RGBA (`f=32`) and PNG (`f=100`) fixtures plus real cat PNG and direct RGBA cat, placement (`a=p`), selective delete (`a=d,d=i`) and delete-all (`a=d,d=a`) |
| 5 | `kitty_keyboard` | Kitty keyboard flag query (`CSI ? u`), push flags 31 (`CSI > 31 u`), CSI u key reporting, pop (`CSI < u`) |
| 6 | `notify` | OSC 9 text notification and OSC 777 `notify;title;body` |
| 7 | `osc99` | Kitty OSC 99 desktop notification: single-line and chunked title/body |
| 8 | `progress` | OSC 9;4 progress: normal 20/65%, indeterminate (3), paused (4), error (2), clear (0) |
| 9 | `osc52` | OSC 52 plain-text clipboard: default selection `c` write, read query (`?`) with reply decoding, and clear (empty payload); confirmation prompts, read opt-in policy and 64 KiB/87384-byte caps |
| 10 | `osc5522` | Kitty clipboard OSC 5522 by MIME: `text/plain` write, read/list (targets `.`), unsupported `image/jpeg` (`ENOSYS`) status semantics, mode 5522 paste-event listing with one-time password follow-up read; confirmation prompts, read opt-in and 64 KiB write cap |
| 11 | `cwd` | OSC 7 `file://host/path` with percent-encoded cwd |
| 12 | `focus` | Focus reporting mode 1004 (`CSI I` / `CSI O`) |
| 13 | `sync` | Synchronized output mode 2026 (`CSI ? 2026 h/l`), DECRQM query |
| 14 | `color_scheme` | Color-scheme query (`CSI ? 996 n` -> `CSI ? 997 ; 1/2 n`) and update enable (2031) |
| 15 | `resize` | XTWINOPS `CSI 18/14/16 t` size queries and in-band resize mode 2048 (`CSI 48;rows;cols;height;width t`) |
| 16 | `mouse` | SGR mouse reporting: modes 1000 + 1006 (`CSI < b ; x ; y M/m`) |
| 17 | `paste` | Bracketed paste mode 2004 (`CSI 200~ ... CSI 201~`) |
| 18 | `altscreen` | Alternate screen mode 1049 and primary-screen restoration |
| 19 | `graphemes` | Wide CJK, combining marks, ZWJ/skin-tone/flag/keycap emoji, box drawing, RTL, DECSTBM scroll region |
| 20 | `ris` | Explicit RIS (`ESC c`) reset test with warning |
| 21 | `clipboard_paste` | Kitty clipboard paste: `Press p to paste` (q/Esc/Ctrl-] cancels) directly issues an OSC 5522 read for `text/plain` and `image/png` without toggling mode 5522, collects bounded multi-chunk OK/DATA/DONE replies, prints an escaped text preview or PNG IHDR metadata (width/height, bit depth, color type) and displays a returned PNG via Kitty graphics (tracked image id 106); 10s read wait and 4 MiB decoded cap |

Each screen prints a **PASS** condition. Interactive response tests collect
replies for a short window and print them escaped (e.g. `\e[?62;c`) so replies
are readable and cannot inject raw escapes into the display. Showcase 21 prompts
`Press p to paste` and directly reads the clipboard via OSC 5522 for
`text/plain` and `image/png`; `--dump` emits the same read request without
touching the clipboard.

## Build

Requirements: a C99 compiler and POSIX libc (`termios`, `poll`, `clock_gettime`).
No third-party libraries.

```sh
cd tools/protocol-showcase
make
./protocol-showcase --help
```

Native build verified with GCC 16.2.1 on x86_64 Linux:

```sh
make clean && make
```

### Optional Android NDK cross-build

`make android` finds the NDK from `ANDROID_NDK_HOME`, `ANDROID_HOME/ndk/29.0.14206865`,
or a local `$HOME/opt/android-build/android-sdk/ndk/29.0.14206865` fallback;
pass `ANDROID_NDK` explicitly if your setup differs. It builds API level 24
for `x86_64` and `aarch64`:

```sh
make android ANDROID_NDK=/path/to/ndk ANDROID_API=24
# -> build/android/{x86_64,aarch64}/protocol-showcase
```

The cross-build was verified with NDK 29.0.14206865 (both binaries produced,
no warnings).

## Usage

```sh
./protocol-showcase                 # ANSI menu (requires a tty)
./protocol-showcase --list          # 1-based ids, slugs, descriptions
./protocol-showcase --dump 4        # raw escape stream for showcase 4 to stdout
./protocol-showcase --dump kitty_graphics > /tmp/gfx.raw
./protocol-showcase --dump all > /tmp/all.raw
./protocol-showcase --self-test     # fixture + generator checks, no tty needed
make test                           # --self-test + list/dump smoke + PTY clipboard check
```

Menu keys: `Up`/`Down` (or `k`/`j`) move, `Enter` runs the selected showcase,
`a` runs all showcases in order, `?` or `h` shows help, `q`, `Q` or `Ctrl-C`
exits. Each showcase waits for a key before returning to the menu. The menu
hides the cursor while displayed, clips its rows/help/footer inside the terminal
width (leaving the final column unused) so inverse-video padding cannot wrap
into a cursor-like cell, and shows the result of the last run in its footer.

`--dump` writes **raw** terminal control sequences, not escaped text. Redirect it
to a file unless you intentionally want to send the stream to a terminal.

### Cleanup and safety

Cleanup runs after every showcase and on final exit (normal `q`/`Q`/`Ctrl-C` or
`SIGINT`/`SIGTERM`/`SIGHUP`/`SIGQUIT`). It cancels any active test: reset SGR
and cursor style (DECSCUSR `CSI 0 SP q`), show cursor, clear the screen and
home the cursor, reset scroll region and autowrap/origin modes, leave alternate
screen, disable mouse (1000/1002/1003/1005/1006/1015), bracketed paste (2004),
focus reporting (1004), Kitty paste events (5522), in-band resize (2048),
color-scheme updates (2031), synchronized output (2026), reset
keypad/cursor-key modes, and, on final exit,
restore the original `termios`. Showcase 5 pops the Kitty keyboard flags it
pushed (`CSI < u`); cleanup tracks the push and also pops them if interrupted.

Showcase 4 demonstrates selective delete (`a=d,d=i,i=101`) and delete-all
(`a=d,d=a`), sent only when that showcase runs. If a run transmitted any of its
image IDs (101-106), cleanup also frees exactly those IDs (`a=d,d=I,i=<id>,q=2`),
so an interrupted graphics or clipboard-paste test leaves no image data behind
without deleting unrelated images on ordinary exit. Showcase 21 uses tracked
image id 106 and does not delete unrelated images.

RIS (`ESC c`) is sent only by showcase 20 after an explicit warning and key
press; aborting that wait with a signal skips it. It is never sent on exit. In
noninteractive `--dump` mode the raw stream contains RIS where the interactive
test would send it, without prompting. Note that RIS resets terminal state but
cannot restore the user's scrollback or undo clipboard/notification side effects.

Clipboard (OSC 52 and OSC 5522) and notifications (OSC 9/777/99) intentionally
trigger the terminal's permission prompts and modify clipboard/desktop state as
part of the test; cleanup resets modes but does not restore previous clipboard
contents or dismiss notifications. Showcase 10 enables mode 5522 for its
paste-event test and disables it before waiting or returning; cleanup also sends
`CSI ? 5522 l` if interrupted. Showcase 21 does not toggle mode 5522: on `p` it
issues an OSC 5522 read for `text/plain` and `image/png` (q/Esc/Ctrl-] cancels),
waits up to 10s and caps replies at 4 MiB decoded data, shows text only as a
bounded escaped preview (512 bytes), and displays returned PNG bytes under tracked
image id 106. OSC 7 only advertises the current working directory.
Showcase 3 resets the palette to terminal defaults (OSC 104) and sets the
title to `Protocol Showcase Menu`; custom palette entries and the previous
title are not preserved.

## Self-check

`--self-test` validates:

- the generated 16x12 RGBA PNG (signature, IHDR, every chunk CRC32, stored
  deflate header and Adler32 checksum) and the lenient PNG IHDR header parser
  (generated PNG plus header-only input);
- the embedded 48x48 real cat PNG (signature, IHDR, every chunk CRC32,
  IEND, dimensions and bounded size);
- the direct 48x48 RGBA cat fixture (palette map expands to varied opaque
  pixels within bounds);
- the cat graphics showcase emits the cat PNG/direct RGBA transmit, placement
  and delete-all tokens;
- base64 encode/decode roundtrip with the clipboard fixture string;
- synthetic OSC 5522 paste-event parsing (OK `pw`, targets listing DATA, DONE);
- OSC 52 write/read/clear and OSC 5522 write/read/list/unsupported
  `image/jpeg`/mode 5522 tokens plus the `clipboard_paste` `Press p to paste`
  prompt and deterministic read request tokens are emitted by their showcases,
  and `clipboard_paste` does not enable mode 5522;
- the cleanup sequence contains the cursor style/visibility, mode reset
  (including mode 5522), and clear-screen + home-cursor tokens, and tracked
  graphics cleanup deletes only ids 101-106;
- every menu row fits in 65 columns (the 66-column lab terminal) and contains no
  escape sequences;
- every showcase generator produces non-empty output containing its required
  protocol token and ending with the cleanup sequence.

`tests/check.sh` additionally validates `--list` has 21 entries, `--dump all`
contains key OSC/CSI markers (including OSC 52 clear, OSC 5522 write/read/list/
unsupported `image/jpeg`/mode 5522, and the `clipboard_paste` read request), and
OSC 52/5522 and `clipboard_paste` dump individually (the latter without mode
5522 enable). `tests/pty_clipboard_paste.py` drives interactive showcase 21 in a
PTY: `p` requests the read and parses text plus multi-chunk PNG OK/DATA/DONE
replies (escaped preview, metadata, image 106 display, tracked cleanup), `q`
cancels without a read, and EPERM/empty/timeout hints are checked. These tests
are noninteractive and need no terminal (`make test` requires `python3` for the
PTY check, which creates its own pseudo-terminal).

## Sources and license attribution

This is an original implementation written for this repository; no code or test
fixtures were copied from the projects below. The protocol behavior was
researched and cross-checked against these open-source specifications,
implementations and test programs:

- **Kitty terminal** — graphics protocol (`docs/graphics-protocol.rst`),
  keyboard protocol (`docs/keyboard-protocol.rst`), clipboard protocol
  (`docs/clipboard.rst`) and desktop notifications / OSC 99
  (`docs/desktop-notifications.rst`), plus the `icat`/`kitten` graphics
  examples. Project: <https://github.com/kovidgoyal/kitty>, docs:
  <https://sw.kovidgoyal.net/kitty/graphics-protocol/>,
  <https://sw.kovidgoyal.net/kitty/keyboard-protocol/>,
  <https://sw.kovidgoyal.net/kitty/clipboard/>,
  <https://sw.kovidgoyal.net/kitty/desktop-notifications/>. License: GPL-3.0.
  Used as protocol reference only; no Kitty code or fixture files were reused.
- **Ghostty** — terminal implementation used as a behavioral cross-reference
  for kitty graphics/keyboard, synchronized output, color-scheme and size
  reporting. Project: <https://github.com/ghostty-org/ghostty>. License: MIT.
  Reference only.
- **vttest** (Thomas Dickey) — classic VT100/VT220/xterm conformance test
  program, reference for colors, attributes, cursor save/restore, CPR/DA,
  DECSTBM scroll regions and RIS. Project:
  <https://invisible-island.net/vttest/>. License: X11-style (see upstream
  `COPYING`). Reference only.
- **xterm control sequences** (Thomas Dickey) — reference for OSC 0/2/4/7/9/
  10/11/12/52/104, mouse SGR 1000/1006, focus 1004, bracketed paste 2004,
  alternate screen 1049, XTWINOPS 14/16/18, DECRQM and RIS. Document:
  <https://invisible-island.net/xterm/ctlseqs/ctlseqs.html>. License:
  X11-style (see xterm `COPYING`). Reference only.
- **iTerm2 escape codes / proprietary escape codes** — reference for OSC 9
  notifications, OSC 9;4 progress and OSC 52 clipboard semantics. Project:
  <https://iterm2.com/documentation-escape-codes.html>. License: GPL-2.0.
  Reference only.
- **terminal-wg specifications** — desktop notifications and terminal
  color-scheme reporting proposals (OSC 99, CSI ? 996 n / 2031). Project:
  <https://gitlab.freedesktop.org/terminal-wg/specifications>. License: CC0
  1.0 unless overridden in individual files. Reference only.

**Cat test photo:** the 48x48 cat PNG and direct RGBA fixture in
`src/cat_images.h` are derived from Pexels photo 2071882 by Wojciech Kumpicki,
<https://www.pexels.com/photo/2071882/>, used under the Pexels License
(<https://www.pexels.com/license/>). The image was cropped to the cat's face
at `(250,250)-(1750,1750)`, resized to 48x48 and quantized to 60 colors; no
other third-party images were copied. `scripts/gen_cat_images.py`
(standard-library Python only) holds the quantized pixel map and regenerates
the embedded header.

Any original code in this directory is provided under the repository's GPLv3-only
license (see the top-level `LICENSE.md`).

## Known gaps / risks

- Interactive rendering and terminal responses must be checked in a real
  terminal (Termux on device/emulator or a desktop terminal); the automated
  tests here only validate generated bytes, fixtures and cleanup suffixes.
- Support and exact behavior for kitty graphics, OSC 99, color scheme 2031,
  in-band resize 2048, progress, notifications and OSC 52/5522 clipboard
  depend on the terminal emulator and its permission policy.
- `--self-test` validates the PNG containers (embedded cat PNG structurally),
  direct RGBA fixture and generated protocol tokens, not pixel-level rendering
  or terminal-side interpretation.
- The menu assumes a terminal at least 25 rows tall to display all rows plus
  the footer without scrolling; rows, help and footer text are clipped inside
  the terminal width on narrower windows, leaving the final column unused.
  Showcase 19's scroll region is clamped to the visible height on smaller
  windows, and the size falls back to 24 rows if
  `TIOCGWINSZ` is unavailable.
