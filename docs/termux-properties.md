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
