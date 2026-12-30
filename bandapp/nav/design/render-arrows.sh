#!/bin/sh
# Renders 24 pre-rotated 40x40 RGBA navigation arrows (no white disc):
# crisp white arrow with clean outer black halo (paint-order stroke) so white = you, blue = route.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/src/common/arrows_v2"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT"

deg=0
while [ "$deg" -lt 360 ]; do
  name="$(printf "me_%03d.png" "$deg")"
  cat > "$TMP/a.svg" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40">
  <g transform="rotate($deg 20 20)">
    <path fill="#f5f7fa" stroke="#000000" stroke-width="5" stroke-linejoin="round" paint-order="stroke" d="M20 4l13 30-13-7.5L7 34z"/>
  </g>
</svg>
SVG
  rsvg-convert -w 40 -h 40 "$TMP/a.svg" -o "$TMP/raw.png"
  magick "$TMP/raw.png" -strip "PNG32:$OUT/$name"
  deg=$((deg + 15))
done
echo "Rendered 24 rotated arrows in $OUT"
