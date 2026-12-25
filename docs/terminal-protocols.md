# Terminal protocols and features

This summarizes terminal protocol support for the opt-in libghostty-vt Ghostty backend in Termux. Each session has one active parser; bytes are never mirrored into a second emulator. Host-side features are bounded and opt-in, escape sequences never auto-open files or URLs or trigger network side effects. Ghostty sessions use Termux-specific environment values (`TERM=xterm-termux-ghostty`, `TERM_PROGRAM=termux-ghostty`, `COLORTERM=truecolor`); there is no Ghostty branding or `TERM=xterm-ghostty`.

| Protocol/feature | Status | Short note |
| --- | --- | --- |
| Ghostty backend viewport/renderer | Supported | Rendering, viewport and column widths come from libghostty-vt. |
| Kitty graphics | Supported | Direct RGB/RGBA/gray and embedded PNG; bounded storage, placement and animation. File, temp-file and shared-memory mediums are excluded. |
| Kitty keyboard + xterm modifyOtherKeys | Supported | Both input encodings are handled. |
| OSC 8 hyperlinks | Supported | http/https links; local `file://` requires strict confirmation; tap/click or long-press offers Copy/Open/Cancel. |
| OSC 9 / OSC 777 notifications | Supported | Bounded display; opt-in with `terminal-notifications=true`. |
| OSC 99 notifications | Supported (subset) | Title/body/close only; queries, icons, buttons and sounds are ignored. |
| OSC 9;4 progress | Supported | Progress state and value exposed. |
| OSC 52 clipboard | Supported (default `c`) | Opt-in with `terminal-clipboard-writes=true` (confirmation for writes; `terminal-clipboard-writes-always=true` skips prompts while writes stay enabled, legacy `terminal_clipboard_writes_always` migrated once) and `terminal-clipboard-reads=true` (otherwise empty reply); native sessions use the pinned clipboard callbacks, legacy raw scanner remains for direct tests; rate and size bounds. Non-`c` selections are gated by policy. |
| OSC 21 Kitty color | Supported | Handled internally. |
| OSC 7 / OSC 1337 `CurrentDir` | Supported (capture only) | Parsed and captured; no app consumer yet. |
| Mouse reporting modes + SGR | Supported | Buttons, motion, wheel and modifiers across X10/UTF-8/SGR/URXVT/SGR-Pixels; right/middle/hover routed while tracking is active. `XTSHIFTESCAPE` is planned. |
| OSC 22 pointer shape | Planned | Not current. |
| OSC 5522 Kitty clipboard + mode 5522 paste | Supported (text MIME only) | Strict text MIME validation, 64 KiB write cap, opt-in reads/rate limit, async confirmation (`EBUSY`), bounded password grants cleared on RIS/reset/close, mode 5522 listing paste events. |
| OSC 1337 `Copy` + non-`c` OSC 52 selections | Supported (text) | Text writes use the same confirmation path; selections gated by policy. |
| Paste safety, native paste API, mode 2004 | Supported (native backend) | `ghostty_terminal_paste` frames mode 2004 or emits mode 5522 paste events; Java backend keeps legacy transformation. |
| Focus reporting (1004) | Supported | CSI I/O emitted only for the active/current running session while mode 1004 is enabled; window focus loss/background clears state, and Java/default sessions no-op. |
| Synchronized output (2026) | Supported | `CSI ? 2026 h/l` coalesces redraws; 500 ms max hold; reset, RIS, exit and background wake. Java/default sessions ignore it. |
| Color scheme (2031 / CSI ? 996) | Supported | App dark/light scheme and Termux palette/fg/bg/cursor pushed to Ghostty; CSI ? 996 queries and unsolicited mode 2031 reports use bounded FIFO replies, and OSC 4/10/11/12 queries match the Termux theme. |
| In-band size reports (2048) | Supported | Mode 2048 size reports use the current grid and cell geometry; not gated by the resize-request preference. |
| Resize window requests (CSI 8 t / DECCOLM) | Supported (opt-in) | Disabled by default; enable with `terminal-resize-window=true` or under Terminal Features. The native callback clamps to 1–512 and resizes the grid synchronously so trailing output in the same write uses the new width, then records the effective grid for the session main thread to update the PTY/transport; RIS and explicit reset keep the applied grid pending for host sync, while exit, close and removal discard pending requests, and Java/default sessions ignore them. |
| OSC 133 semantic prompt marks | Planned | Prompt boundary integration. |
| OSC 7501 program status | Planned | Program status reporting. |
| `XTGETTCAP TN` | Planned | Termcap name query. |
| Identity/query callbacks (`XTVERSION`, DA, ENQ) | Planned (optional) | Optional query responses. |
| Sixel / iTerm2 inline images | Not supported | Not required and not provided by libghostty-vt. |
| Kitty graphics file/temp-file/SHM mediums | Excluded (security) | Only direct RGB/RGBA/gray and embedded PNG. |
| OSC 66 text sizing | Not supported | Excluded. |
| OSC 3008 hierarchical context | Not supported | Excluded. |
| OSC 72 drag-and-drop | Not supported | Excluded. |
| Other OSC 1337 commands | Not supported | `File`, `MultipartFile`, `SetMark`, `SetColors`, `SetProfile` ignored by the pinned libghostty. |
| Win32 input mode (9001) | Not applicable | Not applicable on Android. |
| Title report (`CSI 21 t`), XT checksum, glyph protocol | Disabled | Kept disabled by default for security. |
