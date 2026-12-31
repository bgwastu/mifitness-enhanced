// Sparse-map chunk receiver for Band 10: writes unique internal://files/map_<id>.jpg files,
// keeps <=2 files, and replies imgack / imgok / imgerr over interconnect.
import { decodeInto, decodeLength } from './base64.js'

const DIR = 'internal://files/'

export function createImgReceiver(fileApi, send, onReady) {
  let cur = null
  let lastId = -1
  let pendingDelete = []

  function cleanupAll() {
    if (!fileApi || typeof fileApi.list !== 'function') return
    try {
      fileApi.list({
        uri: DIR,
        success: (res) => {
          const list = (res && res.fileList) || []
          for (let i = 0; i < list.length; i++) {
            const u = list[i].uri || ''
            if (u.indexOf('map_') >= 0) {
              try { fileApi.delete({ uri: u }) } catch (e) {}
            }
          }
        },
        fail: () => {}
      })
    } catch (e) {}
  }

  function deleteOld() {
    while (pendingDelete.length > 0) {
      const u = pendingDelete.shift()
      try { fileApi.delete({ uri: u }) } catch (e) {}
    }
  }

  function handle(m) {
    if (!m || m.t !== 'img' || !fileApi) return false
    if (typeof m.id !== 'number' || typeof m.n !== 'number' || typeof m.i !== 'number' || typeof m.d !== 'string') {
      return true
    }
    if (m.id < lastId) {
      if (m.i === 0) send({ t: 'imgerr', id: m.id, step: 'write', code: -2, msg: 'stale' })
      return true
    }
    if (!cur || cur.id !== m.id) {
      lastId = m.id
      const parts = []
      for (let k = 0; k < m.n; k++) parts.push(null)
      cur = { id: m.id, n: m.n, fmt: m.fmt || 'jpg', th: m.th === 1 ? 1 : 0, parts, got: 0, anchor: null }
    }
    if (!cur.anchor && typeof m.clat === 'number' && typeof m.clng === 'number'
        && typeof m.rx === 'number' && typeof m.ry === 'number'
        && typeof m.brg === 'number' && typeof m.mpp === 'number' && m.mpp > 0) {
      cur.anchor = { clat: m.clat, clng: m.clng, rx: m.rx, ry: m.ry, brg: m.brg, mpp: m.mpp }
    }
    if (cur.parts && cur.parts[m.i] === null) {
      cur.parts[m.i] = m.d
      cur.got++
    }
    // Ack each chunk for sliding-window W=2 sender.
    send({ t: 'imgack', id: m.id, i: m.i })
    if (cur.parts && cur.got === cur.n) {
      const job = cur
      cur = null
      let total = 0
      for (let k = 0; k < job.n; k++) {
        const l = decodeLength(job.parts[k])
        if (l < 0) {
          send({ t: 'imgerr', id: job.id, step: 'decode', code: 1, msg: 'bad b64' })
          return true
        }
        total += l
      }
      let buf
      try {
        buf = new Uint8Array(total)
        let off = 0
        for (let k = 0; k < job.n; k++) off = decodeInto(job.parts[k], buf, off)
      } catch (e) {
        send({ t: 'imgerr', id: job.id, step: 'decode', code: 2, msg: 'decode fail' })
        return true
      }
      const uri = DIR + 'map_' + job.id + '.' + job.fmt
      fileApi.writeArrayBuffer({
        uri,
        buffer: buf,
        success: () => {
          send({ t: 'imgok', id: job.id, bytes: total })
          if (onReady) onReady(uri, job.anchor, job.th)
        },
        fail: (d, code) => {
          send({ t: 'imgerr', id: job.id, step: 'write', code: code || -1, msg: 'write fail' })
        }
      })
    }
    return true
  }

  return {
    handle,
    cleanupAll,
    markOld(uri) { if (uri) pendingDelete.push(uri); deleteOld() }
  }
}
