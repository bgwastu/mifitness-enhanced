// Pure math matching AnchorMath.java with adaptive layoutFor(h) and route-up puck rotation.
export const M_PER_DEG = 111320
export const IMG_W = 212
export const IMG_H = 420
export const RX0 = 106
export const RY0 = 335
export const ARROW_X_MIN = 28
export const ARROW_X_MAX = 184
export const NEW_Y_MARGIN = 20
export const X_LIMIT = 60
export const PUCK_PX = 56
const RAD = Math.PI / 180

export function layoutFor(rawH) {
  const h = rawH > 0 ? Math.max(212, Math.min(620, Math.round(rawH))) : 520
  const compact = h < 420
  const dockH = compact ? 104 : 202
  const dockTop = Math.max(96, h - dockH)
  const viewH = dockTop
  const arrowY = Math.round(dockTop * 0.74)
  return { pageH: h, dockH, dockTop, viewH, arrowY, compact }
}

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

export function panTopY(y, viewH, arrowY) {
  return Math.min(Math.max(arrowY - y, viewH - IMG_H), 0)
}

export function positionReason(x, y, arrowY) {
  if (x < 0 || x > IMG_W || y < arrowY || y > IMG_H) return 'stale'
  if (y < arrowY + NEW_Y_MARGIN || Math.abs(x - RX0) > X_LIMIT) return 'edge'
  return ''
}

// Route-up map: turning on the spot rotates only the puck, never requests a map redraw.
export function needNew(x, y, arrowY) {
  return positionReason(x, y, arrowY)
}

export function arrowBox(x, y, top, size, dockTop) {
  const h = size / 2
  const minY = h + 26
  const maxY = dockTop - h - 4
  const cy = Math.min(Math.max(y + top, minY), maxY)
  const dTop = Math.max(0, 106 - cy)
  const halfCurve = Math.sqrt(Math.max(0, 106 * 106 - dTop * dTop))
  const minX = Math.max(h + 6, 106 - halfCurve + h + 4)
  const maxX = Math.min(IMG_W - h - 6, 106 + halfCurve - h - 4)
  const cx = minX <= maxX ? Math.min(Math.max(x, minX), maxX) : RX0
  return { left: Math.round(cx - h), top: Math.round(cy - h) }
}

export function arrowFile(angle, light) {
  const s = String((Math.round(normAngle(angle) / 15) % 24) * 15)
  const dir = light ? 'l' : 'd'
  return '/common/arrows_v4/' + dir + '/me_' + ('000' + s).slice(-3) + '.png'
}

export function advance(lat, lng, brg, spd, dt) {
  const d = Math.max(0, spd) * Math.max(0, dt)
  const b = brg * RAD
  return {
    lat: lat + (d * Math.cos(b)) / M_PER_DEG,
    lng: lng + (d * Math.sin(b)) / (M_PER_DEG * Math.cos(lat * RAD))
  }
}
