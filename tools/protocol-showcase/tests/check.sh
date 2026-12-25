#!/bin/sh
# Noninteractive --list/--dump smoke checks for protocol-showcase.
set -eu
bin=${1:-./protocol-showcase}
tmpdir=$(mktemp -d)
trap 'rm -rf "$tmpdir"' EXIT

"$bin" --list > "$tmpdir/list"
"$bin" --dump all > "$tmpdir/dump"
[ "$(wc -l < "$tmpdir/list")" -eq 21 ]
[ -s "$tmpdir/dump" ]
LC_ALL=C grep -aqF "$(printf '\033]8;;')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033_G')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]9;4;1;20\033\\')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?2048h')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?2026h')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]52;c;\033\\')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=write:id=showcase-w')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=read:id=showcase-list;Lg==\033\\')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=read:id=showcase-jpeg;aW1hZ2UvanBlZw==\033\\')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=read:id=showcase-paste')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?5522h')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?5522l')" "$tmpdir/dump"
"$bin" --dump osc52 > "$tmpdir/osc52"
LC_ALL=C grep -aqF "$(printf '\033]52;c;?')" "$tmpdir/osc52"
"$bin" --dump osc5522 > "$tmpdir/osc5522"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=write:id=showcase-w')" "$tmpdir/osc5522"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=read:id=showcase-jpeg;aW1hZ2UvanBlZw==\033\\')" "$tmpdir/osc5522"
"$bin" --dump clipboard_paste > "$tmpdir/clipboard_paste"
! LC_ALL=C grep -aqF "$(printf '\033[?5522h')" "$tmpdir/clipboard_paste"
LC_ALL=C grep -aqF "$(printf 'Press p to paste')" "$tmpdir/clipboard_paste"
LC_ALL=C grep -aqF "$(printf '\033]5522;type=read:id=showcase-paste')" "$tmpdir/clipboard_paste"
LC_ALL=C grep -aqF "$(printf ';dGV4dC9wbGFpbiBpbWFnZS9wbmc=\033\\')" "$tmpdir/clipboard_paste"
LC_ALL=C grep -aqF "$(printf '\033[?5522l')" "$tmpdir/clipboard_paste"
"$bin" --dump kitty_graphics > "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=t,f=24')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=t,f=100')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=p,i=101')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=t,f=100,i=104')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=p,i=104,p=1,c=12,r=6')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=t,f=32,s=48,v=48,i=105')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=p,i=105,p=1,c=12,r=6')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=d,d=i,i=101')" "$tmpdir/graphics"
LC_ALL=C grep -aqF "$(printf '\033_Ga=d,d=a')" "$tmpdir/graphics"
echo "PASS list/dump smoke: 21 showcases, OSC 52/5522/paste, cat PNG/direct fixtures, $(wc -c < "$tmpdir/dump") bytes"
