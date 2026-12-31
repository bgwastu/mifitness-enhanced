export const DESIGN_W = 212
export const DESIGN_H = 520

const MIN_H = 212
const MAX_H = 620

export function readScreenInfo(device, onInfo) {
  if (!device || typeof device.getInfo !== 'function') return
  let done = false
  const got = (d) => {
    if (done) return
    done = true
    if (!d || typeof d !== 'object') return
    const w = Number(d.screenWidth)
    const h = Number(d.screenHeight)
    const isCircle = d.screenShape === 'circle'
    let px = DESIGN_H
    if (w > 0 && h > 0) {
      const scaled = Math.round((h * DESIGN_W) / w)
      if (scaled >= MIN_H && scaled <= MAX_H) px = scaled
    }
    try { onInfo(px, isCircle) } catch (e) {}
  }
  try {
    device.getInfo({ success: got, fail: () => { done = true } })
  } catch (e) {}
}
