// Minimal table-based base64 decoder (no atob/Buffer on Vela).
const LUT = new Int16Array(256)
for (let i = 0; i < 256; i++) LUT[i] = -1
const ALPHA = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
for (let i = 0; i < 64; i++) LUT[ALPHA.charCodeAt(i)] = i

export function decodeLength(s) {
  const n = s.length
  if (n === 0) return 0
  if (n % 4 !== 0) return -1
  let pad = 0
  if (s.charCodeAt(n - 1) === 61) pad++
  if (n >= 2 && s.charCodeAt(n - 2) === 61) pad++
  return (n >> 2) * 3 - pad
}

export function decodeInto(s, out, off) {
  const n = s.length
  let j = off
  for (let i = 0; i < n; i += 4) {
    const a = LUT[s.charCodeAt(i)]
    const b = LUT[s.charCodeAt(i + 1)]
    const c = s.charCodeAt(i + 2) === 61 ? -2 : LUT[s.charCodeAt(i + 2)]
    const d = s.charCodeAt(i + 3) === 61 ? -2 : LUT[s.charCodeAt(i + 3)]
    if (a < 0 || b < 0 || c === -1 || d === -1) throw new Error('bad b64')
    const v = (a << 18) | (b << 12) | ((c < 0 ? 0 : c) << 6) | (d < 0 ? 0 : d)
    out[j++] = (v >> 16) & 255
    if (c >= 0) out[j++] = (v >> 8) & 255
    if (d >= 0) out[j++] = v & 255
  }
  return j
}
