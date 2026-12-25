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

## Limits and safety

Termux reads included files from the local filesystem only. It never performs network
access, runs a shell, follows URLs, creates files, or opens dialogs for an include.

An include is logged and ignored when it is:

- missing, unreadable, or not a regular local file (directories and symlinks are rejected);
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

`key-remap` maps keyboard chords to another key or a built-in terminal action. The
value is a comma-separated list of `source=target` entries; an absent, empty or
`disabled` value keeps the default behavior with no remapping.

```properties
key-remap=ctrl+backspace=alt+backspace, ctrl+shift+c=copy, ctrl+shift+v=paste
```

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
  sent to the PTY. Unmatched chords and plain keys pass through unchanged. Remaps
  are evaluated before client shortcuts, so configured session shortcuts such as
  Ctrl+Shift+T/N/P/R/S/Q and Ctrl+Shift+digit continue to work unless explicitly
  remapped. Session shortcuts are unbound unless set with `shortcut.*` properties;
  the original Ctrl+Alt hardware shortcuts remain available.
- Input is validated when saved or reloaded: malformed entries, unknown
  modifiers/keys/actions, duplicate sources and lists longer than 64 entries are
  rejected. The setting is available under **Settings -> Termux -> Terminal I/O
  -> Input Keys -> Keyboard Key Remapping** and applies on properties reload.

## Extra keys toolbar

The built-in default two-row `extra-keys` layout includes `CTRL` and `ALT`; custom layouts (including the lab config) can add `SHIFT` and reorder keys. `SHIFT` and the other modifiers are sticky toggles: tapping a modifier arms it for the next key, and long-pressing
locks it until tapped again; a handled shortcut or session-manager key consumes the
one-shot state. Toggling a modifier uses the active terminal palette's cursor color for
its active state with a readable label. Idle keys use the terminal foreground and
background, popups use the active text/background colors, and the bar border follows
the terminal foreground. Extra-key buttons use the active terminal font
(`~/.termux/font.ttf`, falling back to monospace) for their labels; text size,
button height and layout are unchanged. An active `SHIFT` with `TAB`, arrow or other key buttons uses the same
Ghostty key-encoding path as a physical Shift chord.

## Terminal feature toggles and themes

Terminal features default off and are configured in the same properties file; changing
them through **Settings -> Termux -> Terminal Features** writes there and refreshes live
sessions where supported.

```properties
terminal-notifications=true           # OSC 9/777/99 notifications
terminal-clipboard-writes=true        # OSC 52 / OSC 5522 writes and clears
terminal-clipboard-writes-always=true # skip write prompts while writes are enabled
terminal-clipboard-reads=true         # allow reads (visible activity, rate limited)
terminal-resize-window=true           # allow CSI 8 t / DECCOLM resize requests
night-mode=system                     # true/false/system
theme-light=catppuccin-latte
theme-dark=catppuccin-mocha
```

`terminal-clipboard-writes-always` defaults off and is inactive while writes are disabled.
`theme-light` and `theme-dark` name files in `~/.termux/themes/` (for example the lab's
Catppuccin Latte/Mocha presets); unset or invalid themes fall back to `colors.properties`
and then the built-in defaults.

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
