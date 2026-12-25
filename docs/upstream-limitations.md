# Upstream limitations

Known issues that depend on upstream projects and cannot be fixed in this fork.

## Pi clipboard image paste on Termux

`pi` (`@earendil-works/pi-coding-agent`) does not support **native** clipboard
image paste on Termux:

- `pi` has no OSC 5522 / Kitty clipboard protocol implementation, so it never
  queries the terminal clipboard for images even though this fork can serve
  bounded `image/png` reads over OSC 5522.
- Its Termux clipboard path is hardcoded to text only: `readClipboardImage()`
  returns `null` when `TERMUX_VERSION` is set.
- Upstream requests for terminal/OSC 5522 clipboard reads
  (`earendil-works/pi#10089`) and remote/SSH image paste
  (`earendil-works/pi#10564`) were auto-closed as not planned.

Native clipboard image paste is blocked on upstream pi support for OSC 5522.
A custom pi extension bound to a separate key could work around this (for
example by reading the fork's OSC 5522 clipboard path or invoking a helper),
but no such extension is implemented yet. Text clipboard paste in pi uses
`termux-clipboard-get` and requires the Termux:API app plus the `termux-api`
package inside Termux. Until upstream or extension support lands, use
`protocol-showcase` entry 21 (`clipboard_paste`, press `p`) to verify the fork's
own clipboard image path.

## Android Sharesheet / SystemUI screenshot Copy

Stock Android 13 SystemUI screenshot UI offers Share and Edit but no direct
"copy image to clipboard" action, and Sharesheet has no generic copy-to-clipboard
target. On the lab, use the `Copy to clipboard` helper share target
(`android-test/clipboard-helper/`) or open the screenshot and use an image
viewer's Copy image action.
