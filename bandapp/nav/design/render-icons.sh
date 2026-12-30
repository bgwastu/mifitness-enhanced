#!/bin/sh
# Renders crisp truecolor RGBA PNGs (palette: false) via rsvg-convert + magick PNG32:
# Band 10 draws palette-mode transparent PNGs as black boxes and caches images by path.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STATUS="$ROOT/src/common/status_v1"
TURN="$ROOT/src/common/turn_v1"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$STATUS" "$TURN"

render() {
  size="$1"
  out="$2"
  svg="$TMP/in.svg"
  cat > "$svg"
  rsvg-convert -w "$size" -h "$size" "$svg" -o "$TMP/raw.png"
  magick "$TMP/raw.png" -strip "PNG32:$out"
}

# Launcher icon (128x128 RGBA)
render 128 "$ROOT/src/common/icon-128.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">
  <circle cx="64" cy="64" r="62" fill="#ffd43b"/>
  <path fill="#000000" d="M64 22l30 34H74v48H54V56H34z"/>
</svg>
SVG

# Status icons (64x64 RGBA)
render 64 "$STATUS/phone.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48" fill="none">
  <rect x="14.75" y="6.75" width="18.5" height="34.5" rx="3.25" stroke="#8c8c8c" stroke-width="3.5"/>
  <rect x="20" y="9.5" width="8" height="2.5" rx="1.25" fill="#8c8c8c"/>
  <circle cx="24" cy="37" r="2" fill="#8c8c8c"/>
</svg>
SVG

render 64 "$STATUS/phone-off.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48" fill="none">
  <rect x="14.75" y="6.75" width="18.5" height="34.5" rx="3.25" stroke="#d6d6d6" stroke-width="3.5"/>
  <line x1="8" y1="6" x2="40" y2="42" stroke="#d6d6d6" stroke-width="4" stroke-linecap="round"/>
</svg>
SVG

render 64 "$STATUS/pin.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">
  <path fill="#ffd43b" fill-rule="evenodd" d="M24 6a13 13 0 0 1 11.4 19.3L24 44 12.6 25.3A13 13 0 0 1 24 6zm0 8a5 5 0 1 0 0 10 5 5 0 1 0 0-10z"/>
</svg>
SVG

render 64 "$STATUS/flag.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">
  <rect x="11" y="5" width="4" height="38" rx="2" fill="#000000"/>
  <path fill="#000000" d="M15 7h24l-6 8.5 6 8.5H15z"/>
</svg>
SVG

# Maneuver icons (112x112 RGBA, _w white for dark plate, _k black for close highlight plate)
for variant in w k; do
  if [ "$variant" = "w" ]; then c="#ffffff"; else c="#000000"; fi

  render 112 "$TURN/l_${variant}.png" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="$c" d="M44 54V28c0-3.3-2.7-6-6-6H24V12L8 26l16 14V30h12v24z"/>
</svg>
SVG

  render 112 "$TURN/r_${variant}.png" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="$c" d="M20 54V28c0-3.3 2.7-6 6-6h14V12l16 14-16 14V30H28v24z"/>
</svg>
SVG

  render 112 "$TURN/u_${variant}.png" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="$c" d="M46 54V26C46 16.1 37.9 8 28 8S10 16.1 10 26v12H2l12 14 12-14h-8V26c0-5.5 4.5-10 10-10s10 4.5 10 10v28z"/>
</svg>
SVG

  render 112 "$TURN/s_${variant}.png" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="$c" d="M32 8L15 27h11v29h12V27h11z"/>
</svg>
SVG

  render 112 "$TURN/a_${variant}.png" <<SVG
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="$c" fill-rule="evenodd" d="M32 6c-10.5 0-19 8.5-19 19 0 13.5 19 33 19 33s19-19.5 19-33C51 14.5 42.5 6 32 6zm0 11a8 8 0 1 1 0 16 8 8 0 0 1 0-16z"/>
</svg>
SVG
done

echo "Rendered icons:"
ls -la "$ROOT/src/common/icon-128.png" "$STATUS" "$TURN"
