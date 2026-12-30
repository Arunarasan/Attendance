import { fmtDateTime, get } from '../lib/api'
import { column, downloadXlsx, XlsxCell, XlsxSheet, XlsxStyle, XlsxValue } from '../lib/xlsx'

export type Session = { clockIn: string; clockOut: string | null; minutes: number | null; approvalStatus: string; expired?: boolean }
export type Cell = { sessions: Session[]; date: string; status: string; checkIn: string | null; checkOut: string | null; workedMinutes: number; overtimeMinutes: number; note: string | null }
export type Line = { id: number; name: string; code: string; active: boolean; cells: Cell[]; present: number; noCheckout: number; leave: number; holiday: number; weeklyOff: number; absent: number; workedMinutes: number; overtimeMinutes: number }
export type Report = { month: string; days: string[]; employees: Line[] }

export const NAME: Record<string, string> = { P: 'Present', N: 'No check-out', L: 'Leave', H: 'Holiday', W: 'Weekly off', A: 'Absent', F: '', B: 'Not joined yet' }
export const mark = (c: { status: string }) => c.status === 'F' || c.status === 'B' ? '' : c.status === 'N' ? 'P*' : c.status
export const monthLabel = (m: string) => new Date(m + '-01T00:00').toLocaleDateString([], { month: 'long', year: 'numeric' })
export const hours = (minutes: number) => Math.round(minutes / 60 * 100) / 100

// The same colours as the register on screen (attendanceReport.css).
const COLOURS: Record<string, XlsxStyle> = {
  P: { fill: 'DCEBCF', color: '1F6A34' }, N: { fill: 'FFE8D2', color: 'B45309' }, L: { fill: 'FDF3D4', color: '8A6200' },
  H: { fill: 'DBE9FA', color: '1D4F8A' }, W: { fill: 'ECECEC', color: '666666' }, A: { fill: 'FDE0DD', color: 'B3261E' },
}
const HEAD: XlsxStyle = { bold: true, color: 'FFFFFF', fill: '287A3E', border: true, align: 'center', wrap: true }
const TEXT: XlsxStyle = { border: true, align: 'left' }
const MID: XlsxStyle = { border: true, align: 'center' }
const HOURS: XlsxStyle = { ...MID, format: '0.00' }
const TIME: XlsxStyle = { ...MID, format: 'hh:mm' }
const coloured = (status: string): XlsxStyle => ({ ...MID, bold: true, ...COLOURS[status] })

/** "2026-12-01T09:05:00" as Excel keeps a time: the part of a day that has passed. */
const timeOfDay = (iso: string) => (Number(iso.slice(11, 13)) * 60 + Number(iso.slice(14, 16))) / 1440
const weekday = (d: string) => new Date(d + 'T00:00').toLocaleDateString('en', { weekday: 'short' })

const nameWidth = (lines: Line[]) => Math.min(45, Math.max(18, ...lines.map(l => l.name.length + 3)))
const HEAD_ROWS = 5 // company, title, download date, then two heading rows

/** The title lines and a two-row heading: dates with the weekday below; every other heading spans both rows. */
function heading(title: string, company: string, days: string[], before: string[], after: string[]) {
  const cell = (v: XlsxValue): XlsxCell => ({ v, s: HEAD })
  const rows: XlsxCell[][] = [
    [{ v: company, s: { bold: true, size: 16, color: '1F6A34' } }],
    [{ v: title, s: { bold: true, size: 13 } }],
    [{ v: `Downloaded ${fmtDateTime(new Date().toISOString())}`, s: { size: 10, color: '666666' } }],
    [...before, ...days.map(d => Number(d.slice(8))), ...after].map(cell),
    [...before.map(() => ''), ...days.map(weekday), ...after.map(() => '')].map(cell),
  ]
  const spanning = [...before.map((_, i) => i), ...after.map((_, i) => before.length + days.length + i)]
  return { rows, merges: spanning.map(i => `${column(i)}4:${column(i)}5`) }
}

function summarySheet(data: Report, lines: Line[], company: string): XlsxSheet {
  const { rows, merges } = heading(`Attendance Register – ${monthLabel(data.month)}`, company, data.days,
    ['S.No', 'Employee ID', 'Name'], ['Present', 'Leave', 'Holiday', 'Weekly off', 'Absent', 'Worked hours', 'Overtime hours'])
  lines.forEach((l, i) => rows.push([
    { v: i + 1, s: MID }, { v: l.code, s: TEXT }, { v: l.name, s: TEXT },
    ...l.cells.map(c => ({ v: mark(c), s: coloured(c.status) })),
    ...[l.present + l.noCheckout, l.leave, l.holiday, l.weeklyOff, l.absent].map(v => ({ v, s: MID })),
    ...[l.workedMinutes, l.overtimeMinutes].map(m => ({ v: hours(m), s: HOURS })),
  ]))
  rows.push([], ...Object.keys(COLOURS).map((s): XlsxCell[] => [{ v: mark({ status: s }), s: coloured(s) }, NAME[s]]),
    ['Present includes days with no check-out.'])
  return { name: 'Monthly register', rows, merges, widths: [6, 13, nameWidth(lines), ...data.days.map(() => 5), 9, 8, 9, 9, 8, 10, 10], freeze: { rows: HEAD_ROWS, cols: 3 }, print: { repeatRows: [4, 5] } }
}

function timesSheet(data: Report, lines: Line[], company: string): XlsxSheet {
  const { rows, merges } = heading(`Daily In / Out Times – ${monthLabel(data.month)}`, company, data.days, ['S.No', 'Employee ID', 'Name', ''], ['Total hours'])
  lines.forEach((l, i) => {
    const top = rows.length + 1
    const blank = { v: '', s: MID }
    const time = (iso: string | null): XlsxCell => iso ? { v: timeOfDay(iso), s: TIME } : blank
    rows.push(
      [{ v: i + 1, s: MID }, { v: l.code, s: TEXT }, { v: l.name, s: TEXT }, { v: 'In', s: { ...MID, bold: true } },
        // A day without a punch shows why instead: leave, holiday, weekly off or absent.
        ...l.cells.map(c => c.checkIn ? time(c.checkIn) : { v: mark(c), s: coloured(c.status) }), blank],
      [blank, blank, blank, { v: 'Out', s: { ...MID, bold: true } },
        ...l.cells.map(c => c.status === 'N' ? { v: 'P*', s: coloured('N') } : time(c.checkOut)), blank],
      [blank, blank, blank, { v: 'Hours', s: { ...MID, bold: true } },
        ...l.cells.map(c => c.checkIn ? { v: hours(c.workedMinutes), s: HOURS } : blank), { v: hours(l.workedMinutes), s: { ...HOURS, bold: true } }],
    )
    merges.push(...['A', 'B', 'C'].map(c => `${c}${top}:${c}${top + 2}`))
  })
  rows.push([], ['In is the first punch of the day and Out is the last. Hours leave out breaks and time still waiting for approval.'],
    ['P* No check-out, L Leave, H Holiday, W Weekly off, A Absent'])
  return { name: 'In-Out times', rows, merges, widths: [6, 13, nameWidth(lines), 8, ...data.days.map(() => 6.5), 10], freeze: { rows: HEAD_ROWS, cols: 4 }, print: { repeatRows: [4, 5] } }
}

/** The company register as a workbook: a coloured monthly summary, then everyone's daily in and out times. */
export const registerSheets = (data: Report, lines: Line[], company: string) => [summarySheet(data, lines, company), timesSheet(data, lines, company)]

export async function downloadRegister(data: Report, lines: Line[], cancelled: () => boolean = () => false) {
  // The register is still useful without the company name on top.
  const company = await get<{ companyName: string }>('/api/hr/general-settings').then(g => g.companyName, () => '')
  if (!cancelled()) downloadXlsx(`attendance-register-${data.month}.xlsx`, registerSheets(data, lines, company))
}
