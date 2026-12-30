import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, expect, it, vi } from 'vitest'
import { XlsxCell, xlsxBytes } from '../lib/xlsx'
import { Cell, registerSheets, Report } from './registerExcel'
import ReportsDownload from './ReportsDownload'

const cell = (day: number, status: string, checkIn: string | null = null, checkOut: string | null = null, workedMinutes = 0): Cell => {
  const date = `2026-12-0${day}`
  return { sessions: [], date, status, checkIn: checkIn && `${date}T${checkIn}:00`, checkOut: checkOut && `${date}T${checkOut}:00`, workedMinutes, overtimeMinutes: 0, note: null }
}
const data: Report = {
  month: '2026-12', days: ['2026-12-01', '2026-12-02', '2026-12-03'],
  employees: [{ id: 1, name: 'Asha', code: 'E1', active: true, cells: [cell(1, 'P', '09:00', '18:00', 510), cell(2, 'N', '09:30'), cell(3, 'L')],
    present: 1, noCheckout: 1, leave: 1, holiday: 0, weeklyOff: 0, absent: 0, workedMinutes: 510, overtimeMinutes: 0 }],
}
const values = (row: XlsxCell[]) => row.map(c => (c !== null && typeof c === 'object' ? c.v : c))
const [summary, times] = registerSheets(data, data.employees, 'My Company')

afterEach(() => { vi.unstubAllGlobals(); delete window.AndroidFiles })

it('puts titles, dates with weekdays, and totals on the summary', () => {
  expect(values(summary.rows[0])).toEqual(['My Company'])
  expect(values(summary.rows[3])).toEqual(['S.No', 'Employee ID', 'Name', 1, 2, 3, 'Present', 'Leave', 'Holiday', 'Weekly off', 'Absent', 'Worked hours', 'Overtime hours'])
  expect(values(summary.rows[4]).slice(3, 6)).toEqual(['Tue', 'Wed', 'Thu'])
  expect(values(summary.rows[5])).toEqual([1, 'E1', 'Asha', 'P', 'P*', 'L', 2, 1, 0, 0, 0, 8.5, 0])
})

it('gives each employee an in, out and hours row', () => {
  expect(values(times.rows[5])).toEqual([1, 'E1', 'Asha', 'In', 9 / 24, 9.5 / 24, 'L', ''])
  expect(values(times.rows[6])).toEqual(['', '', '', 'Out', 18 / 24, 'P*', '', ''])
  expect(values(times.rows[7])).toEqual(['', '', '', 'Hours', 8.5, 0, '', 8.5])
  expect(times.merges).toContain('A6:A8')
})

it('writes both sheets with merges, frozen panes and print setup', () => {
  const text = new TextDecoder().decode(xlsxBytes([summary, times]))
  expect(text).toContain('<sheet name="Monthly register" sheetId="1" r:id="rId1"/><sheet name="In-Out times" sheetId="2" r:id="rId2"/>')
  expect(text).toContain('<mergeCell ref="A4:A5"/>')
  expect(text).toContain('xSplit="3" ySplit="5" topLeftCell="D6"')
  expect(text).toContain('orientation="landscape"')
  expect(text).toContain("'In-Out times'!$4:$5")
})

it('hands the register to the Android app, even when the company name cannot be read', async () => {
  const save = vi.fn()
  window.AndroidFiles = { save }
  vi.stubGlobal('fetch', vi.fn(async (url: string) => url.includes('/attendance/report')
    ? new Response(JSON.stringify(data), { status: 200, headers: { 'Content-Type': 'application/json' } })
    : new Response('{}', { status: 500 })))
  render(<MemoryRouter><ReportsDownload onLogout={() => {}} /></MemoryRouter>)
  await screen.findByText(/was sent to your downloads/)
  expect(save).toHaveBeenCalledTimes(1)
  expect(save.mock.calls[0][0]).toMatch(/^attendance-register-2026-12\.xlsx$/)
  expect(atob(save.mock.calls[0][2])).toContain('In-Out times')
})
