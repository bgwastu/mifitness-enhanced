#!/bin/sh
# Renders 24 pre-rotated 28x28 RGBA position arrows (me_000.png .. me_345.png, 15 deg step).
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/src/common/arrows"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT"

deg=0
while [ "$deg" -lt 360 ]; do
  name="$(printf "me_%03d.png" "$deg")"
  cat > "$TMP/a.svg" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 28 28">
  <g transform="rotate($deg 14 14)">
    <path fill="#ffffff" stroke="#000000" stroke-width="2" stroke-linejoin="round" d="M14 3l8 19-8-4.5-8 4.5z"/>
  </g>
</svg>
SVG
  rsvg-convert -w 28 -h 28 "$TMP/a.svg" -o "$TMP/raw.png"
  magick "$TMP/raw.png" -strip "PNG32:$OUT/$name"
  deg=$((deg + 15))
done
echo "Rendered 24 rotated arrows in $OUT"
du -sh "$OUT"
