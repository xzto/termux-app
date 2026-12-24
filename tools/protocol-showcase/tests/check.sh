#!/bin/sh
# Noninteractive --list/--dump smoke checks for protocol-showcase.
set -eu
bin=${1:-./protocol-showcase}
tmpdir=$(mktemp -d)
trap 'rm -rf "$tmpdir"' EXIT

"$bin" --list > "$tmpdir/list"
"$bin" --dump all > "$tmpdir/dump"
[ "$(wc -l < "$tmpdir/list")" -eq 19 ]
[ -s "$tmpdir/dump" ]
LC_ALL=C grep -aqF "$(printf '\033]8;;')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033_G')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033]9;4;1;20\033\\')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?2048h')" "$tmpdir/dump"
LC_ALL=C grep -aqF "$(printf '\033[?2026h')" "$tmpdir/dump"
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
echo "PASS list/dump smoke: 19 showcases, cat PNG/direct fixtures, $(wc -c < "$tmpdir/dump") bytes"
