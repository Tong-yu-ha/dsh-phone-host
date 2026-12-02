/**
 * QR rendering helpers for the phone bridge.
 * Uses the MIT-licensed qrcode-generator implementation vendored from
 * qrcode-terminal (vendor-qrcode/), rendered as terminal blocks.
 */
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url)
const QRCode = require('./vendor-qrcode/index.js')
const QRErrorCorrectLevel = require('./vendor-qrcode/QRErrorCorrectLevel.js')

/**
 * Render text as a QR code using Unicode half-blocks (works in Windows
 * Terminal / conhost with UTF-8). Small mode packs two module rows per line.
 */
export function renderQr(text) {
  const qrcode = new QRCode(-1, QRErrorCorrectLevel.L)
  qrcode.addData(text)
  qrcode.make()

  const WHITE = false
  const BLACK = true
  const moduleCount = qrcode.getModuleCount()
  const moduleData = qrcode.modules.slice()
  const oddRow = moduleCount % 2 === 1
  if (oddRow) moduleData.push(new Array(moduleCount).fill(WHITE))

  const platte = {
    WHITE_ALL: '\u2588',
    WHITE_BLACK: '\u2580',
    BLACK_WHITE: '\u2584',
    BLACK_ALL: ' ',
  }
  const repeat = (c) => new Array(moduleCount + 3).join(c)

  let out = repeat(platte.BLACK_WHITE) + '\n'
  for (let row = 0; row < moduleCount; row += 2) {
    out += platte.WHITE_ALL
    for (let col = 0; col < moduleCount; col++) {
      const top = moduleData[row][col]
      const bottom = moduleData[row + 1][col]
      if (top === WHITE && bottom === WHITE) out += platte.WHITE_ALL
      else if (top === WHITE && bottom === BLACK) out += platte.WHITE_BLACK
      else if (top === BLACK && bottom === WHITE) out += platte.BLACK_WHITE
      else out += platte.BLACK_ALL
    }
    out += platte.WHITE_ALL + '\n'
  }
  if (!oddRow) out += repeat(platte.WHITE_BLACK)
  return out
}

/** Payload the phone app expects: dsh-phone://connect?url=...&alt=...&pin=... */
export function connectPayload(urlOrUrls, pin) {
  const list = Array.isArray(urlOrUrls) ? urlOrUrls : [urlOrUrls]
  const parts = [`url=${encodeURIComponent(list[0] || '')}`]
  if (list.length > 1) parts.push(`alt=${encodeURIComponent(list.slice(1).join(','))}`)
  if (pin) parts.push(`pin=${pin}`)
  return `dsh-phone://connect?${parts.join('&')}`
}

/** Render text as a standalone SVG QR code (for the settings page). */
export function qrSvg(text, { cellSize = 6, margin = 4 } = {}) {
  const qrcode = new QRCode(-1, QRErrorCorrectLevel.L)
  qrcode.addData(text)
  qrcode.make()

  const count = qrcode.getModuleCount()
  const size = (count + margin * 2) * cellSize
  let path = ''
  for (let row = 0; row < count; row++) {
    for (let col = 0; col < count; col++) {
      if (qrcode.modules[row][col]) {
        const x = (col + margin) * cellSize
        const y = (row + margin) * cellSize
        path += `M${x},${y}h${cellSize}v${cellSize}h-${cellSize}z`
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}" role="img" aria-label="phone connect QR"><rect width="100%" height="100%" fill="#ffffff"/><path d="${path}" fill="#000000"/></svg>`
}

