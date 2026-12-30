/** A very small .xlsx writer: styled text and number cells on one or more sheets. No library needed. */
declare global {
  interface Window { AndroidFiles?: { save(name: string, mimeType: string, base64: string): void } }
}

/** Colours are RRGGBB. format is an Excel number format such as "hh:mm". */
export type XlsxStyle = { bold?: boolean; size?: number; color?: string; fill?: string; border?: boolean; align?: 'left' | 'center' | 'right'; wrap?: boolean; format?: string }
export type XlsxValue = string | number | null | undefined
export type XlsxCell = XlsxValue | { v: XlsxValue; s: XlsxStyle }
export type XlsxSheet = {
  name: string
  rows: XlsxCell[][]
  /** Column widths in characters; worked out from the contents when left out. */
  widths?: number[]
  /** Ranges such as "A4:A5". */
  merges?: string[]
  /** How many rows and columns stay in view while scrolling. */
  freeze?: { rows: number; cols: number }
  /** A4 landscape, one page wide, repeating these rows (first and last, from 1) on every page. */
  print?: { repeatRows: [number, number] }
}

const XLSX_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
const XML = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
const REL = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
const PKG = 'http://schemas.openxmlformats.org/package/2006'
const MAIN = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
const CT = 'application/vnd.openxmlformats-officedocument.spreadsheetml'

// Control characters are not allowed in XML and would make Excel call the file corrupt.
const esc = (s: string) => s.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '')
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

export const column = (i: number): string => (i < 26 ? '' : column(Math.floor(i / 26) - 1)) + String.fromCharCode(65 + (i % 26))

const split = (c: XlsxCell): { v: XlsxValue; s?: XlsxStyle } => (c !== null && typeof c === 'object' ? c : { v: c })

/** Collects the styles the cells use; a cell refers to its style by number, 0 being plain. */
function styleBook() {
  const fonts = ['<font><sz val="11"/><name val="Calibri"/></font>']
  const fills = ['<fill><patternFill patternType="none"/></fill>', '<fill><patternFill patternType="gray125"/></fill>']
  const formats: string[] = []
  const xfs = ['<xf xfId="0"/>']
  const add = (list: string[], xml: string) => { const i = list.indexOf(xml); return i >= 0 ? i : list.push(xml) - 1 }
  const seen = new Map<string, number>()
  const id = (s?: XlsxStyle) => {
    if (!s) return 0
    const key = JSON.stringify(s)
    let n = seen.get(key)
    if (n === undefined) {
      const font = add(fonts, `<font>${s.bold ? '<b/>' : ''}<sz val="${s.size ?? 11}"/>${s.color ? `<color rgb="FF${s.color}"/>` : ''}<name val="Calibri"/></font>`)
      const fill = s.fill ? add(fills, `<fill><patternFill patternType="solid"><fgColor rgb="FF${s.fill}"/></patternFill></fill>`) : 0
      // Numbers below 164 are reserved for Excel's own formats.
      const format = s.format ? 164 + add(formats, s.format) : 0
      n = add(xfs, `<xf xfId="0" numFmtId="${format}" fontId="${font}" fillId="${fill}" borderId="${s.border ? 1 : 0}" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">`
        + `<alignment vertical="center"${s.align ? ` horizontal="${s.align}"` : ''}${s.wrap ? ' wrapText="1"' : ''}/></xf>`)
      seen.set(key, n)
    }
    return n
  }
  const line = (side: string) => `<${side} style="thin"><color rgb="FFBFC7BA"/></${side}>`
  const xml = () => `${XML}<styleSheet xmlns="${MAIN}">`
    + (formats.length ? `<numFmts count="${formats.length}">${formats.map((f, i) => `<numFmt numFmtId="${164 + i}" formatCode="${esc(f)}"/>`).join('')}</numFmts>` : '')
    + `<fonts count="${fonts.length}">${fonts.join('')}</fonts><fills count="${fills.length}">${fills.join('')}</fills>`
    + `<borders count="2"><border/><border>${['left', 'right', 'top', 'bottom'].map(line).join('')}</border></borders>`
    + `<cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="${xfs.length}">${xfs.join('')}</cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>`
  return { id, xml }
}

function sheetXml({ rows, widths, merges, freeze, print }: XlsxSheet, styleId: (s?: XlsxStyle) => number) {
  const count = Math.max(1, ...rows.map(r => r.length))
  const cols = widths ?? Array.from({ length: count }, (_, i) => Math.min(40, Math.max(4, ...rows.map(r => String(split(r[i]).v ?? '').length)) + 2))
  const body = rows.map((r, y) => `<row r="${y + 1}">${r.map((c, x) => {
    const { v, s } = split(c), style = styleId(s)
    const at = `r="${column(x)}${y + 1}"${style ? ` s="${style}"` : ''}`
    if (typeof v === 'number' && Number.isFinite(v)) return `<c ${at}><v>${v}</v></c>`
    // An empty cell must hold no text, or it would cut off a long heading beside it.
    if (v == null || v === '') return style ? `<c ${at}/>` : ''
    // Inline strings are never read as formulas, so a name starting with "=" stays plain text.
    return `<c ${at} t="inlineStr"><is><t xml:space="preserve">${esc(String(v))}</t></is></c>`
  }).join('')}</row>`).join('')
  const pane = freeze && (freeze.rows || freeze.cols)
    ? `<pane${freeze.cols ? ` xSplit="${freeze.cols}"` : ''}${freeze.rows ? ` ySplit="${freeze.rows}"` : ''} topLeftCell="${column(freeze.cols)}${freeze.rows + 1}" activePane="${freeze.rows ? 'bottom' : 'top'}${freeze.cols ? 'Right' : 'Left'}" state="frozen"/>` : ''
  // Excel insists on this order of elements.
  return `${XML}<worksheet xmlns="${MAIN}">${print ? '<sheetPr><pageSetUpPr fitToPage="1"/></sheetPr>' : ''}<sheetViews><sheetView workbookViewId="0">${pane}</sheetView></sheetViews>`
    + `<cols>${cols.map((w, i) => `<col min="${i + 1}" max="${i + 1}" width="${w}" customWidth="1"/>`).join('')}</cols><sheetData>${body}</sheetData>`
    + (merges?.length ? `<mergeCells count="${merges.length}">${merges.map(m => `<mergeCell ref="${m}"/>`).join('')}</mergeCells>` : '')
    + (print ? '<pageMargins left="0.3" right="0.3" top="0.4" bottom="0.4" header="0.2" footer="0.2"/><pageSetup paperSize="9" orientation="landscape" fitToWidth="1" fitToHeight="0"/>' : '')
    + '</worksheet>'
}

function parts(sheets: XlsxSheet[]): [string, string][] {
  const styles = styleBook()
  const names = sheets.map(s => s.name.replace(/[\\/?*:[\]]/g, ' ').slice(0, 31))
  const pages = sheets.map((s, i): [string, string] => [`xl/worksheets/sheet${i + 1}.xml`, sheetXml(s, styles.id)])
  const titles = sheets.map((s, i) => s.print
    ? `<definedName name="_xlnm.Print_Titles" localSheetId="${i}">${esc(`'${names[i].replace(/'/g, "''")}'!$${s.print.repeatRows[0]}:$${s.print.repeatRows[1]}`)}</definedName>` : '').join('')
  return [
    ['[Content_Types].xml', `${XML}<Types xmlns="${PKG}/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="${CT}.sheet.main+xml"/>${pages.map(([path]) => `<Override PartName="/${path}" ContentType="${CT}.worksheet+xml"/>`).join('')}<Override PartName="/xl/styles.xml" ContentType="${CT}.styles+xml"/></Types>`],
    ['_rels/.rels', `${XML}<Relationships xmlns="${PKG}/relationships"><Relationship Id="rId1" Type="${REL}/officeDocument" Target="xl/workbook.xml"/></Relationships>`],
    ['xl/workbook.xml', `${XML}<workbook xmlns="${MAIN}" xmlns:r="${REL}"><sheets>${names.map((n, i) => `<sheet name="${esc(n)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>`).join('')}</sheets>${titles ? `<definedNames>${titles}</definedNames>` : ''}</workbook>`],
    ['xl/_rels/workbook.xml.rels', `${XML}<Relationships xmlns="${PKG}/relationships">${pages.map((_, i) => `<Relationship Id="rId${i + 1}" Type="${REL}/worksheet" Target="worksheets/sheet${i + 1}.xml"/>`).join('')}<Relationship Id="rId${pages.length + 1}" Type="${REL}/styles" Target="styles.xml"/></Relationships>`],
    ['xl/styles.xml', styles.xml()],
    ...pages,
  ]
}

/** A plain list: a bold first row that stays in view. */
export const tableSheet = (name: string, [head, ...body]: XlsxValue[][]): XlsxSheet =>
  ({ name, rows: [head.map(v => ({ v, s: { bold: true } })), ...body], freeze: { rows: 1, cols: 0 } })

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
export function xlsxBytes(sheets: XlsxSheet[]): Uint8Array<ArrayBuffer> {
  const enc = new TextEncoder()
  const out: Uint8Array[] = [], index: Uint8Array[] = []
  const record = (size: number, fields: [number, number, 2 | 4][]) => {
    const bytes = new Uint8Array(size), view = new DataView(bytes.buffer)
    for (const [at, value, width] of fields) width === 2 ? view.setUint16(at, value, true) : view.setUint32(at, value, true)
    return bytes
  }
  let offset = 0
  const files = parts(sheets)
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

export function downloadXlsx(fileName: string, sheets: XlsxSheet[]) {
  const bytes = xlsxBytes(sheets)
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
