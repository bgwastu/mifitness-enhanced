#!/bin/sh
# Renders tightly-cropped 96x96 RGBA maneuver icons (turn_w3/) and status icons (status_v2/).
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STATUS="$ROOT/src/common/status_v2"
TURN="$ROOT/src/common/turn_w3"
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

# Status icons (96x96 RGBA, neutral monochrome)
render 96 "$STATUS/phone.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48" fill="none">
  <rect x="14.75" y="6.75" width="18.5" height="34.5" rx="3.25" stroke="#8c8c8c" stroke-width="3.5"/>
  <rect x="20" y="9.5" width="8" height="2.5" rx="1.25" fill="#8c8c8c"/>
  <circle cx="24" cy="37" r="2" fill="#8c8c8c"/>
</svg>
SVG

render 96 "$STATUS/phone-off.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48" fill="none">
  <rect x="14.75" y="6.75" width="18.5" height="34.5" rx="3.25" stroke="#d6d6d6" stroke-width="3.5"/>
  <line x1="8" y1="6" x2="40" y2="42" stroke="#d6d6d6" stroke-width="4" stroke-linecap="round"/>
</svg>
SVG

render 96 "$STATUS/pin.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">
  <path fill="#f5f7fa" fill-rule="evenodd" d="M24 4a15 15 0 0 1 13.1 22.3L24 46 10.9 26.3A15 15 0 0 1 24 4zm0 9a6 6 0 1 0 0 12 6 6 0 1 0 0-12z"/>
</svg>
SVG

render 96 "$STATUS/flag.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">
  <rect x="9" y="4" width="5" height="40" rx="2.5" fill="#f5f7fa"/>
  <path fill="#f5f7fa" d="M14 6h26l-6.5 9.5L40 25H14z"/>
</svg>
SVG

# Tightly-cropped maneuver icons (96x96 RGBA, pure white #f5f7fa)
render 96 "$TURN/l.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M46 60V28c0-6-4.5-10-10-10H24V6L4 23l20 17V28h10c1.2 0 2 .8 2 2v30z"/>
</svg>
SVG

render 96 "$TURN/r.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M18 60V28c0-6 4.5-10 10-10h12V6l20 17-20 17V28H30c-1.2 0-2 .8-2 2v30z"/>
</svg>
SVG

render 96 "$TURN/sl.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M36 60V34L20 18l-8 8L10 6l20 2-6 6 19 19c2 2 3 4.5 3 7.5V60z"/>
</svg>
SVG

render 96 "$TURN/sr.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M28 60V34l16-16 8 8 2-20-20 2 6 6-19 19c-2 2-3 4.5-3 7.5V60z"/>
</svg>
SVG

render 96 "$TURN/hl.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M46 60V14c0-3-2-5-4.5-6C38 7 35 8 33 10L16 29l-7-6 1 23 23-2-8-7 11-12v35z"/>
</svg>
SVG

render 96 "$TURN/hr.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M18 60V14c0-3 2-5 4.5-6C26 7 29 8 31 10l17 19 7-6-1 23-23-2 8-7L28 25v35z"/>
</svg>
SVG

render 96 "$TURN/kl.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" fill="none">
  <path stroke="#f5f7fa" stroke-opacity="0.32" stroke-width="7" stroke-linecap="butt" stroke-linejoin="round" d="M32 60V38l16-18"/>
  <path fill="#f5f7fa" fill-opacity="0.32" d="M56 11l-18 4 13 13z"/>
  <path stroke="#f5f7fa" stroke-width="7" stroke-linecap="butt" stroke-linejoin="round" d="M32 60V36L16 18"/>
  <path fill="#f5f7fa" d="M8 9l18 4-13 13z"/>
</svg>
SVG

render 96 "$TURN/kr.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" fill="none">
  <path stroke="#f5f7fa" stroke-opacity="0.32" stroke-width="7" stroke-linecap="butt" stroke-linejoin="round" d="M32 60V38L16 20"/>
  <path fill="#f5f7fa" fill-opacity="0.32" d="M8 11l18 4-13 13z"/>
  <path stroke="#f5f7fa" stroke-width="7" stroke-linecap="butt" stroke-linejoin="round" d="M32 60V36l16-18"/>
  <path fill="#f5f7fa" d="M56 9l-18 4 13 13z"/>
</svg>
SVG

render 96 "$TURN/rb.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" fill="none">
  <circle cx="32" cy="34" r="14" stroke="#f5f7fa" stroke-width="7"/>
  <path d="M32 48v12" stroke="#f5f7fa" stroke-width="8" stroke-linecap="square"/>
  <path d="M32 20V8" stroke="#f5f7fa" stroke-width="7"/>
  <path fill="#f5f7fa" d="M32 2L20 15h24z"/>
</svg>
SVG

render 96 "$TURN/u.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M50 60V24C50 12 41 4 30 4S10 12 10 24v16H1l14.5 18L30 40h-9V24c0-5.5 4-10 9-10s9 4.5 9 10v36z"/>
</svg>
SVG

render 96 "$TURN/s.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" d="M32 4L12 26h13v34h14V26h13z"/>
</svg>
SVG

render 96 "$TURN/a.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">
  <path fill="#f5f7fa" fill-rule="evenodd" d="M32 4c-11.6 0-21 9.4-21 21 0 15 21 35 21 35s21-20 21-35C53 13.4 43.6 4 32 4zm0 12a9 9 0 1 1 0 18 9 9 0 0 1 0-18z"/>
</svg>
SVG

# Neutral hollow ring for unknown maneuver (never pretend it's straight)
render 96 "$TURN/q.png" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" fill="none">
  <circle cx="32" cy="32" r="18" stroke="#9ca3af" stroke-width="6"/>
  <circle cx="32" cy="32" r="5" fill="#9ca3af"/>
</svg>
SVG

echo "Rendered neutral icons:"
ls -la "$STATUS" "$TURN"
