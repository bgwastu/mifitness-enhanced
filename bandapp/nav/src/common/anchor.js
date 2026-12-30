// Pure math matching AnchorMath.java for the 212x360 G-Navigation map viewport above the 196px dock.
export const M_PER_DEG = 111320
export const IMG_W = 212
export const IMG_H = 720
export const VIEW_H = 360
export const DOCK_TOP = 324
export const RX0 = 106
export const RY0 = 590
export const ARROW_Y = 232
export const ARROW_X_MIN = 30
export const ARROW_X_MAX = 182
export const NEW_Y_MARGIN = 20
export const X_LIMIT = 60
export const TURN_LIMIT = 35
const RAD = Math.PI / 180

export function normAngle(deg) {
  const r = deg % 360
  return r < 0 ? r + 360 : r
}

export function signedAngle(deg) {
  const r = normAngle(deg)
  return r > 180 ? r - 360 : r
}

export function arrowAngle(anchorBrg, brg) {
  return normAngle(brg - anchorBrg)
}

export function project(a, lat, lng) {
  const dN = (lat - a.clat) * M_PER_DEG
  const dE = (lng - a.clng) * M_PER_DEG * Math.cos(a.clat * RAD)
  const b = a.brg * RAD
  const fwd = dE * Math.sin(b) + dN * Math.cos(b)
  const right = dE * Math.cos(b) - dN * Math.sin(b)
  return { x: a.rx + right / a.mpp, y: a.ry - fwd / a.mpp }
}

export function panTopY(y) {
  return Math.min(Math.max(ARROW_Y - y, VIEW_H - IMG_H), 0)
}

export function positionReason(x, y) {
  if (x < 0 || x > IMG_W || y < ARROW_Y || y > IMG_H) return 'stale'
  if (y < ARROW_Y + NEW_Y_MARGIN || Math.abs(x - RX0) > X_LIMIT) return 'edge'
  return ''
}

export function needNew(x, y, angle) {
  const r = positionReason(x, y)
  if (r) return r
  if (Math.abs(signedAngle(angle)) > TURN_LIMIT) return 'turn'
  return ''
}

export function arrowBox(x, y, top, size) {
  const h = size / 2
  const cx = Math.min(Math.max(x, ARROW_X_MIN), ARROW_X_MAX)
  const cy = Math.min(Math.max(y + top, h), DOCK_TOP - h)
  return { left: Math.round(cx - h), top: Math.round(cy - h) }
}

export function arrowFile(angle) {
  const s = String((Math.round(normAngle(angle) / 15) % 24) * 15)
  return '/common/arrows/me_' + ('000' + s).slice(-3) + '.png'
}

export function advance(lat, lng, brg, spd, dt) {
  const d = Math.max(0, spd) * Math.max(0, dt)
  const b = brg * RAD
  return {
    lat: lat + (d * Math.cos(b)) / M_PER_DEG,
    lng: lng + (d * Math.sin(b)) / (M_PER_DEG * Math.cos(lat * RAD))
  }
}
