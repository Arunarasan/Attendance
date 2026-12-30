import { describe, expect, it, vi } from 'vitest'
import { downloadXlsx, tableSheet, xlsxBytes } from './xlsx'

describe('xlsxBytes', () => {
  const text = new TextDecoder().decode(xlsxBytes([tableSheet('Register 2026-11', [['Name', 'Hours'], ['=A & <B>', 7.5]])]))

  it('is a zip holding a workbook and one sheet', () => {
    expect(text.startsWith('PK')).toBe(true)
    expect(text).toContain('xl/workbook.xml')
    expect(text).toContain('<sheet name="Register 2026-11"')
  })

  it('keeps numbers as numbers and text as escaped text', () => {
    expect(text).toContain('<c r="B2"><v>7.5</v></c>')
    expect(text).toContain('=A &amp; &lt;B&gt;')
    expect(text).not.toContain('<f>')
  })

  it('hands the file to the Android app when it can save', () => {
    const save = vi.fn()
    vi.stubGlobal('window', { AndroidFiles: { save } })
    downloadXlsx('a.xlsx', [tableSheet('x', [['Name']])])
    vi.unstubAllGlobals()
    const [name, type, base64] = save.mock.calls[0]
    expect(name).toBe('a.xlsx')
    expect(type).toContain('spreadsheetml')
    expect(atob(base64).startsWith('PK')).toBe(true)
  })

  it('names columns past Z', () => {
    const wide = new TextDecoder().decode(xlsxBytes([{ name: 'x', rows: [Array.from({ length: 28 }, (_, i) => i)] }]))
    expect(wide).toContain('r="AB1"')
  })
})
