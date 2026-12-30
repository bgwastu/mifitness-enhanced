// Phone interconnect helper with hello retry (Band 10 drops early packets right after launch).
const HELLO_EVERY_MS = 1500
const HELLO_TRIES = 6

export function createLink(interconnect, opts) {
  let conn = null
  let welcomed = false
  let timer = null
  let left = 0

  function send(obj) {
    if (!conn) return
    try { conn.send({ data: obj, success: () => {}, fail: () => {} }) } catch (e) {}
  }

  function sayHello() {
    if (welcomed || left <= 0) return
    left--
    const hello = { t: 'hello' }
    const extra = opts.hello || {}
    Object.keys(extra).forEach((k) => { hello[k] = extra[k] })
    send(hello)
  }

  function stopRetries() {
    if (timer) { clearInterval(timer); timer = null }
  }

  function startHello() {
    welcomed = false
    left = HELLO_TRIES
    stopRetries()
    sayHello()
    timer = setInterval(() => {
      if (welcomed || left <= 0) { stopRetries(); return }
      sayHello()
    }, HELLO_EVERY_MS)
  }

  function onMessage(res) {
    const raw = res && typeof res === 'object' && res.data !== undefined ? res.data : res
    let msg = null
    if (typeof raw === 'string') {
      try { msg = JSON.parse(raw) } catch (e) { return }
    } else {
      msg = raw
    }
    if (!msg || typeof msg !== 'object') return
    if (msg.t === 'welcome') { welcomed = true; stopRetries(); return }
    sayHello()
    if (opts.onMessage) opts.onMessage(msg)
  }

  if (interconnect) {
    try {
      conn = interconnect.instance()
      if (conn) {
        conn.onopen = () => {
          startHello()
          if (opts.onOpen) opts.onOpen()
        }
        conn.onclose = () => {
          welcomed = false
          stopRetries()
          if (opts.onClose) opts.onClose()
        }
        conn.onmessage = onMessage
        startHello()
      }
    } catch (e) {}
  }

  return { send, stop: stopRetries }
}
