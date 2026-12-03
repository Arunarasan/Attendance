/** A very small .xlsx writer: one sheet, a bold header row, text and number cells. No library needed. */
declare global {
  interface Window { AndroidFiles?: { save(name: string, mimeType: string, base64: string): void } }
}

export type XlsxCell = string | number | null | undefined

const XLSX_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
const XML = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
const REL = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
const PKG = 'http://schemas.openxmlformats.org/package/2006'
const MAIN = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
const CT = 'application/vnd.openxmlformats-officedocument.spreadsheetml'

// Control characters are not allowed in XML and would make Excel call the file corrupt.
const esc = (s: string) => s.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '')
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

const column = (i: number): string => (i < 26 ? '' : column(Math.floor(i / 26) - 1)) + String.fromCharCode(65 + (i % 26))

function sheetXml(rows: XlsxCell[][]) {
  const count = Math.max(1, ...rows.map(r => r.length))
  const widths = Array.from({ length: count }, (_, i) => Math.min(40, Math.max(4, ...rows.map(r => String(r[i] ?? '').length)) + 2))
  const body = rows.map((r, y) => `<row r="${y + 1}">${r.map((v, x) => {
    const at = `r="${column(x)}${y + 1}"${y === 0 ? ' s="1"' : ''}`
    if (typeof v === 'number' && Number.isFinite(v)) return `<c ${at}><v>${v}</v></c>`
    // Inline strings are never read as formulas, so a name starting with "=" stays plain text.
    return `<c ${at} t="inlineStr"><is><t xml:space="preserve">${esc(String(v ?? ''))}</t></is></c>`
  }).join('')}</row>`).join('')
  return `${XML}<worksheet xmlns="${MAIN}"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>`
    + `<cols>${widths.map((w, i) => `<col min="${i + 1}" max="${i + 1}" width="${w}" customWidth="1"/>`).join('')}</cols><sheetData>${body}</sheetData></worksheet>`
}

function parts(sheetName: string, rows: XlsxCell[][]): [string, string][] {
  return [
    ['[Content_Types].xml', `${XML}<Types xmlns="${PKG}/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="${CT}.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="${CT}.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="${CT}.styles+xml"/></Types>`],
    ['_rels/.rels', `${XML}<Relationships xmlns="${PKG}/relationships"><Relationship Id="rId1" Type="${REL}/officeDocument" Target="xl/workbook.xml"/></Relationships>`],
    ['xl/workbook.xml', `${XML}<workbook xmlns="${MAIN}" xmlns:r="${REL}"><sheets><sheet name="${esc(sheetName.replace(/[\\/?*:[\]]/g, ' ').slice(0, 31))}" sheetId="1" r:id="rId1"/></sheets></workbook>`],
    ['xl/_rels/workbook.xml.rels', `${XML}<Relationships xmlns="${PKG}/relationships"><Relationship Id="rId1" Type="${REL}/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="${REL}/styles" Target="styles.xml"/></Relationships>`],
    ['xl/styles.xml', `${XML}<styleSheet xmlns="${MAIN}"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="2"><xf xfId="0"/><xf xfId="0" fontId="1" applyFont="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>`],
    ['xl/worksheets/sheet1.xml', sheetXml(rows)],
  ]
}

const CRC = Array.from({ length: 256 }, (_, n) => {
  let c = n
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
  return c >>> 0
})
function crc32(data: Uint8Array) {
  let c = 0xffffffff
  for (const b of data) c = CRC[(c ^ b) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}

/** An .xlsx file is a zip of XML parts. They are stored uncompressed, which keeps this short. */
export function xlsxBytes(sheetName: string, rows: XlsxCell[][]): Uint8Array<ArrayBuffer> {
  const enc = new TextEncoder()
  const out: Uint8Array[] = [], index: Uint8Array[] = []
  const record = (size: number, fields: [number, number, 2 | 4][]) => {
    const bytes = new Uint8Array(size), view = new DataView(bytes.buffer)
    for (const [at, value, width] of fields) width === 2 ? view.setUint16(at, value, true) : view.setUint32(at, value, true)
    return bytes
  }
  let offset = 0
  const files = parts(sheetName, rows)
  for (const [path, text] of files) {
    const name = enc.encode(path), data = enc.encode(text), crc = crc32(data)
    // 0x21 is 1 January 1980, the earliest date a zip entry can carry.
    const local = record(30, [[0, 0x04034b50, 4], [4, 20, 2], [12, 0x21, 2], [14, crc, 4], [18, data.length, 4], [22, data.length, 4], [26, name.length, 2]])
    const entry = record(46, [[0, 0x02014b50, 4], [4, 20, 2], [6, 20, 2], [14, 0x21, 2], [16, crc, 4], [20, data.length, 4], [24, data.length, 4], [28, name.length, 2], [42, offset, 4]])
    out.push(local, name, data)
    index.push(entry, name)
    offset += local.length + name.length + data.length
  }
  const indexSize = index.reduce((n, b) => n + b.length, 0)
  const end = record(22, [[0, 0x06054b50, 4], [8, files.length, 2], [10, files.length, 2], [12, indexSize, 4], [16, offset, 4]])
  const all = [...out, ...index, end]
  const result = new Uint8Array(all.reduce((n, b) => n + b.length, 0))
  let at = 0
  for (const b of all) { result.set(b, at); at += b.length }
  return result
}

export function downloadXlsx(fileName: string, sheetName: string, rows: XlsxCell[][]) {
  const bytes = xlsxBytes(sheetName, rows)
  // The Android app cannot save a page-made file itself, so it is given the bytes.
  if (window.AndroidFiles) {
    let binary = ''
    for (const b of bytes) binary += String.fromCharCode(b)
    window.AndroidFiles.save(fileName, XLSX_TYPE, btoa(binary))
    return
  }
  const url = URL.createObjectURL(new Blob([bytes], { type: XLSX_TYPE }))
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  document.body.appendChild(a)
  a.click()
  a.remove()
  // The browser reads the file after the click returns, so the address must stay valid for a while.
  setTimeout(() => URL.revokeObjectURL(url), 60_000)
}
