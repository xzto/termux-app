# Including files in `termux.properties`

Termux supports a local `include` directive in `termux.properties` (the primary
`~/.termux/termux.properties` or the fallback `~/.config/termux/termux.properties`).
It lets you split settings across files while keeping the existing properties syntax.

## Syntax

```properties
# Comments and blank lines behave like normal .properties files.
include = extra/terminal.properties
color0 = #000000
include: extra/keys.properties
```

- Only the unescaped key `include` at the start of a non-comment line is a directive.
  `=`, `:` or properties whitespace can separate the key from the value, matching the
  Java properties parser. `include` is not added to the loaded property set.
- Paths are resolved relative to the directory of the file containing the directive.
  For a symlinked `termux.properties`, that is the directory of its canonical target.
  Absolute local paths are also accepted.
- Directives are processed in order. Values from an included file are inserted where
  the directive appears, so later assignments override earlier ones just like lines in
  a single file. The same file may be included more than once when it is not nested
  inside itself.
- Included files can contain further `include` directives. Paths in nested includes
  are relative to that included file.
- No shell expansion is performed (`~`, `$VAR` and backticks are not expanded), and
  URLs/URIs (`https://`, `file:`, `content:` etc.) are rejected. Paths escaped with
  Java properties escapes, such as `my\ file.properties`, work as usual.
- `#` and `!` start a comment only at the beginning of a line. Inline comments after
  a value are not stripped and become part of the value, matching standard Java
  `Properties` behavior.

## Limits and safety

Termux reads included files from the local filesystem only. It never performs network
access, runs a shell, follows URLs, creates files, or opens dialogs for an include.

The primary and secondary `termux.properties` files may be symlinks when their canonical
target stays inside the Termux app files directory. When that directory is missing or is
not a directory, containment is skipped and legacy direct-file behavior applies; symlinked
includes require a canonical allowed root. An include is logged and ignored when it is:

- missing, unreadable, or not a regular local file (directories are rejected; a symlink
  is accepted only when its canonical target stays inside the Termux app files directory);
- a URI/URL, or starts with shell-expansion syntax (`~`, `$` or a backtick);
- cyclic, detected using canonical paths against the active include chain (including
  symlink-resolved paths);
- deeper than 8 nested includes;
- larger than 256 KiB individually, or when all properties files together exceed 256 KiB.

Malformed directives are logged and ignored. Malformed non-directive lines retain the
existing properties parser behavior: the root file fails to load, while a malformed
included file is ignored as a whole. Warnings are written to logcat with the
`PropertiesFileLoader` tag.

## Keyboard key remapping

`key-remap` maps keyboard chords to another key or a built-in terminal action. Each
`key-remap` line adds one `source=target` entry in order, so repeated lines form an
ordered array. An absent, empty or `disabled` value keeps the default behavior with
no remapping. Mixing `disabled` or an empty entry with mappings in the same value
segment is invalid and fails safe by yielding no remaps.

```properties
key-remap = ctrl+backspace = alt+backspace
key-remap = ctrl+shift+c = copy
key-remap = ctrl+shift+v = paste
```

- Repeated `key-remap` lines in the same file segment are collected in file order.
  An included file's `key-remap` entry list overrides earlier values as a whole key,
  and a later `key-remap` line after the include (including a single
  `key-remap=disabled` line) overrides the included list.
- Comma-separated values are still accepted for compatibility with older
  configurations; each entry is trimmed. Whitespace around `=` is allowed (for
  example `key-remap = ctrl+backspace = alt+backspace`), while whitespace around
  `+` is rejected (`ctrl + backspace` is invalid).

- Expressions join modifiers and a key with `+`. Supported modifiers are `ctrl`,
  `alt` and `shift`; matching is case-insensitive and requires the exact modifier
  set (for example `ctrl+backspace` does not match `ctrl+shift+backspace`).
- Supported key names: `a`-`z`, `0`-`9`, `backspace`, `delete`/`del`,
  `insert`/`ins`, `escape`/`esc`, `enter`/`return`, `tab`, `space`, `home`, `end`,
  `page-up`/`pageup`, `page-down`/`pagedown`, `up`/`arrow-up`, `down`/`arrow-down`,
  `left`/`arrow-left`, `right`/`arrow-right`, and `f1`-`f12`.
- Shifted digit targets such as `shift+2` are rejected because the shifted
  character depends on the keyboard layout.
- Targets may be actions instead of keys: `copy` copies the active terminal
  selection through the existing selection/clipboard path (a safe no-op when
  nothing is selected), and `paste` pastes clipboard text through
  `TerminalSession.pasteText`, preserving bracketed paste/mode 5522 handling and
  safety limits. Actions do not take modifiers.
- Key targets use the active backend's normal key encoder: Ghostty sessions use
  the Kitty keyboard/modifyOtherKeys-aware encoder, so
  `ctrl+backspace=alt+backspace` sends the matching protocol sequence when
  enhanced keyboard modes are active.
- A matched remap consumes both key down and key up; the original chord is never
  sent to the PTY. Unmatched chords and plain keys pass through unchanged.
- Remaps are evaluated before client shortcuts. A remap source that matches a
  configured `shortcut.*` chord shadows that shortcut: the chord is consumed and
  performs the remap instead of the shortcut. A remap target key, even when it
  equals a configured shortcut chord, goes through the backend key encoder/PTY and
  never re-triggers shortcut handling. Configured session shortcuts such as
  Ctrl+Shift+T/N/P/R/S/Q and Ctrl+Shift+digit continue to work unless explicitly
  remapped. Session shortcuts are unbound unless set with `shortcut.*` properties;
  the original Ctrl+Alt hardware shortcuts remain available.
- Extra-key toolbar buttons and macros use the same remap and shortcut routing as
  equivalent hardware chords, including sticky `CTRL`/`ALT`/`SHIFT` modifiers and
  unmodified printable-key remaps. Unmatched extra keys keep their normal extra-key
  input behavior.
- Duplicate `shortcut.*` chords are allowed. When multiple configured shortcuts
  share a chord, the later entry in the shortcut definition order takes precedence
  (the number shortcuts are defined first, so an explicit action shortcut overrides
  a conflicting number shortcut).
- Input is validated when saved or reloaded: malformed entries, empty entries,
  unknown modifiers/keys/actions, duplicate sources and lists longer than 64
  entries are rejected. The setting is edited one mapping per line under
  **Settings -> Termux -> Terminal I/O -> Input Keys -> Keyboard Key Remapping**
  and applies on properties reload.

## Session and font-size shortcuts

`shortcut.*` properties bind `Ctrl+<key>` or `Ctrl+Shift+<key>` chords to session
and terminal actions. Single-character keys and the named keys `equal`, `plus`,
`minus` and `backspace` are accepted (`Ctrl+Shift+Equal`, `Ctrl+Shift+Minus`,
`Ctrl+Shift+Backspace` match Kitty's font-size defaults). `equal` binds the
unshifted `=` key, while `plus` implies Shift (`Ctrl+Plus` and `Ctrl+Shift+Plus`
both bind `Ctrl+Shift+=`); the literal `Ctrl++` form is rejected. Values are
case-insensitive; empty values and `disabled` leave the shortcut unbound.
Shortcuts default to disabled and are edited under
**Settings -> Termux -> Session and Font Size Shortcuts**.

Font-size shortcuts use the same two-pixel step and min/max clamps as pinch zoom;
reset restores the default font size for the current display density. Matched
chords consume key down/up and sticky extra-key modifiers instead of reaching the
PTY.

```properties
shortcut.font-size-increase = Ctrl+Shift+Equal
shortcut.font-size-decrease = Ctrl+Shift+Minus
shortcut.font-size-reset = Ctrl+Shift+Backspace
```

## Extra keys toolbar

The built-in default two-row `extra-keys` layout includes `CTRL` and `ALT`; custom layouts (including the lab config) can add `SHIFT` and reorder keys. `SHIFT` and the other modifiers are sticky toggles: tapping a modifier arms it for the next key, and long-pressing
locks it until tapped again; a handled shortcut or session-manager key consumes the
one-shot state. Toggling a modifier uses the active terminal palette's cursor color for
its active state with a readable label. Idle keys use the terminal foreground and
background, popups use the active text/background colors, and the bar border follows
the terminal foreground. Extra-key buttons use the active terminal font
(`~/.termux/font.ttf`, falling back to monospace) for their labels; text size,
button height and layout are unchanged. An active `SHIFT` with `TAB`, arrow or other key buttons uses the same
Ghostty key-encoding path as a physical Shift chord. Extra-key button and macro taps
run configured `key-remap` and `shortcut.*` matching before normal input; unmatched
keys still send the normal terminal key sequence to the PTY.

## Terminal feature toggles

Terminal features default off and are configured in the same properties file; changing
them through **Settings -> Termux -> Terminal Features** writes there and refreshes live
sessions where supported.

```properties
# terminal-notifications: OSC 9/777/99 notifications
terminal-notifications=true
# terminal-clipboard-writes: OSC 52 / OSC 5522 writes and clears
terminal-clipboard-writes=true
# terminal-clipboard-writes-always: skip write prompts while writes are enabled
terminal-clipboard-writes-always=true
# terminal-clipboard-reads: allow reads (visible activity, rate limited)
terminal-clipboard-reads=true
# terminal-resize-window: allow CSI 8 t / DECCOLM resize requests
terminal-resize-window=true
# night-mode: UI only: true/false/system
night-mode=system
# night-mode-terminal: terminal palette: light/dark/system/follow-ui
night-mode-terminal=system
```

Do not append inline comments to property values; they are not stripped (see
[Syntax](#syntax)).

`terminal-clipboard-writes-always` defaults off and is inactive while writes are disabled.

`night-mode` remains the UI (appearance, session list, settings) night-mode setting.
`night-mode-terminal` controls the terminal palette and light/dark reporting
independently:

- `light` and `dark` select a fixed terminal mode.
- `system` follows Android system night mode independently of the UI setting.
- `follow-ui` inherits the resolved value of `night-mode`.
- Unset or invalid values default to `dark`; `true`/`false` are not accepted.

## Session exit retention

`terminal-exit-retain-ms` (edited under **Settings -> Termux -> Terminal Behavior**)
keeps the finished buffer visible when a session exits with a non-zero status other
than 130 and the process lived less than this many milliseconds since start, so startup
errors remain on screen until Enter is pressed. `0` closes finished sessions immediately
without retention. Exit status 0 or 130, plugin commands with pending results and
Leanback still follow their existing close behavior regardless of this value. Values
outside `0`-`60000` or non-integer values fall back to the default `500` and log an
error.

```properties
terminal-exit-retain-ms=500
```

## Terminal colors and themes

`theme-light` and `theme-dark` are no longer `termux.properties` keys. They are read
from `~/.termux/colors.properties` and name theme files in `~/.termux/themes/` (with or
without `.properties`) or the reserved built-in names `builtin-light` and `builtin-dark`.
The active terminal mode from `night-mode-terminal` selects which theme key applies.

`~/.termux/colors.properties` and the theme files in `~/.termux/themes/` use the
Termux:Styling `colors.properties` syntax (`color0`..`color255`, `foreground`,
`background`, `cursor`) plus fork-specific keys:

```properties
# ~/.termux/colors.properties
theme-light=catppuccin-latte
theme-dark=catppuccin-mocha
```

```properties
# ~/.termux/themes/catppuccin-mocha.properties
mode=dark
selection=#4a4a5a
```

- `mode=light|dark` declares a theme's mode; built-in names and the settings UI's
  light/dark filtering use it. An unmarked legacy theme is treated as light when
  referenced by `theme-light` and dark when referenced by `theme-dark`. An invalid
  value rejects the file.
- `selection=#...` is the opaque selection background. If absent, a neutral selection
  color is derived from the theme foreground and background.
- When either theme key is present, the selected theme wins over loose concrete color
  entries in `colors.properties`; the loose entries are only a fallback when the theme
  is missing or invalid. Missing keys are filled from the built-in palette for the same
  mode, never from the opposite mode.
- With no theme keys, concrete entries are used and missing keys are filled from the
  built-in palette; the mode comes from a declared `mode=`, otherwise from the
  background luminance, otherwise from `night-mode-terminal`. A comment-only file is
  an explicit reset to the built-in palette for the resolved terminal mode.

The 16 KiB size limit, safe name/path validation, bounded reads and read-before-replace
behavior for theme files remain unchanged. Theme files in `~/.termux/themes/`,
`colors.properties`, `termux.properties` (and its includes) and `font.ttf` may be
symlinks when their canonical target stays inside the Termux app files directory (for
example `~/dotfiles/...`); a symlink whose target escapes that directory is rejected.
When the Termux files directory is missing or is not a directory, containment is skipped
and legacy direct-file behavior applies.
See [Termux:Styling compatibility](termux-styling-compatibility.md) for the shared file
contract and its signing-key caveat.

## Editing and settings

The settings UI and `TermuxPropertiesFile` only modify the currently loaded properties
file (the primary file, or the `~/.config/termux/termux.properties` secondary fallback
when that is loaded, or the primary path when no properties file exists yet). They
preserve `include` directives and never copy values from included files into the edited
file; included files are never modified. A value edited while an include sets the same
key is written in place only when that position is after every include directive;
otherwise it is moved or appended to the end of the edited file so the write overrides
included values on reload. Removing a key from the edited file does not edit included
files; any value still provided by an include remains in effect. Changes to included
files are picked up on the next properties reload or app restart.
