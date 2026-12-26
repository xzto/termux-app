# Termux:Styling compatibility

This fork keeps the standard Termux:Styling file and broadcast contract so a
same-signing-key Termux:Styling install can still style the terminal. The
compatibility is **theoretical and untested**: Termux:Styling is not built or
run against this fork, and there is currently no plan to fork or modify
Termux:Styling.

## How Termux:Styling works

Termux:Styling is a separate companion app with the same package identity
(`com.termux`) and shared UID. When the user opens **More -> Style** in Termux,
the companion app writes the selected assets into Termux's private data
directory:

- `~/.termux/colors.properties` for the color scheme;
- `~/.termux/font.ttf` for the font.

Writes replace the target atomically (temporary file plus rename) so Termux
never reads a half-written file. After writing, Termux:Styling sends the
`com.termux.app.reload_style` broadcast; Termux receives it and reloads the
color scheme and font for existing and new sessions. Opening Termux:Styling
without selecting something does not change either file. Selecting "Default"
writes a comment-only `colors.properties`, which resets the terminal to the
built-in palette.

## What this fork supports

- The same files and paths: `~/.termux/colors.properties` and
  `~/.termux/font.ttf`.
- The same `com.termux.app.reload_style` broadcast receiver and **More ->
  Style** launch path.
- `colors.properties` with the upstream `color0`..`color255`, `foreground`,
  `background` and `cursor` keys.
- Fork-specific theme keys inside `colors.properties` (and theme files in
  `~/.termux/themes/`) for this fork only:
  - `theme-light` / `theme-dark` select a light or dark scheme file or a
    built-in name (`builtin-light`, `builtin-dark`);
  - `mode=light|dark` declares a file's mode;
  - optional `selection=#...` sets the opaque selection background;
  - theme files in `~/.termux/themes/` may be symlinks when their canonical target
    stays inside the Termux app files directory (for example `~/dotfiles/...`);
    symlinks escaping that directory are rejected. `colors.properties`,
    `termux.properties` and `font.ttf` follow the same symlink containment rule.
    When the Termux files directory is missing or is not a directory, containment is
    skipped and legacy direct-file behavior applies.
- `night-mode-terminal` in `termux.properties` controls the terminal
  light/dark palette independently of UI `night-mode`. Values are
  `light`, `dark`, `system` and `follow-ui`; unset or invalid values default
  to `dark`.

Termux:Styling does not know about the fork keys and may reject files that
contain them. That is accepted: the fork remains a consumer of standard files
and does not add a competing in-app color or font picker.

## Effect of selecting a scheme in Termux:Styling

Selecting a scheme in Termux:Styling atomically overwrites
`~/.termux/colors.properties`. Any fork keys in that file (`theme-light`,
`theme-dark`, `mode`, `selection`) are therefore lost, and the selected
scheme takes over as a concrete palette until another scheme or the fork's
theme keys are applied. This overwrite is intentional: a concrete scheme
becomes the active terminal palette. The fork does not keep backup copies of
the replaced file.

Selecting "Default" replaces the file with a comment-only file, which resets
the terminal to the built-in palette for the resolved terminal mode.

## Shared-UID and signing-key caveat

Android permits shared UID data access only when both apps are signed with the
same key. The official F-Droid and Google Play Termux:Styling builds share
data only with a Termux build using the same official signing key. Debug
builds, locally signed builds and other fork builds cannot share data with
the official Termux:Styling APK; installing both with different keys fails or
leaves them without shared data access. Using Termux:Styling with a fork build
would require a companion build signed with the same key as that fork build,
which does not exist at this time.

## Verification status

Termux:Styling interop itself has not been verified at runtime: the fork has
not been tested with the official Termux:Styling app, and no companion app has
been built or installed. The fork's consumer-side file contract was exercised
on the x86_64 API 33 lab: `colors.properties` theme keys with Catppuccin
Latte/Mocha, `mode` filtering, `night-mode-terminal` light/dark reporting,
concrete-scheme fallback, comment-only Default reset, and the settings theme
pickers/warnings. Symlinked theme files, `colors.properties`, `termux.properties` and
an included properties file inside the Termux files directory were verified on the
x86_64 API 33 lab, along with rejection of an escaping theme symlink. Selection
rendering was visually confirmed in both light and dark mode by the user on the
x86_64 API 33 device; automated pixel-level selection contrast tests remain JVM-only,
and ARM64 runtime is unverified. Treat
Termux:Styling interoperability above as the intended file contract, not a tested
integration.
