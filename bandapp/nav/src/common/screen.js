export const DESIGN_W = 212
export const DESIGN_H = 520

const MIN_H = 500
const MAX_H = 600

export function readPageHeight(device, onHeight) {
  if (!device || typeof device.getInfo !== 'function') return
  let done = false
  const got = (d) => {
    if (done) return
    done = true
    if (!d || typeof d !== 'object') return
    const w = Number(d.screenWidth)
    const h = Number(d.screenHeight)
    if (!(w > 0 && h > 0)) return
    const px = Math.round((h * DESIGN_W) / w)
    if (px < MIN_H || px > MAX_H || px === DESIGN_H) return
    try { onHeight(px) } catch (e) {}
  }
  try {
    device.getInfo({ success: got, fail: () => { done = true } })
  } catch (e) {}
}
