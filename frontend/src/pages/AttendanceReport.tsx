import { Fragment, useEffect, useState } from 'react'
import { fmtHours, fmtTime, get, today } from '../lib/api'
import '../lib/deviceKey'
import { downloadXlsx } from '../lib/xlsx'
import './attendanceReport.css'

type Session = { clockIn: string; clockOut: string | null; minutes: number | null; approvalStatus: string; expired?: boolean }
type Cell = { sessions: Session[]; date: string; status: string; checkIn: string | null; checkOut: string | null; workedMinutes: number; overtimeMinutes: number; note: string | null }
type Line = { id: number; name: string; code: string; active: boolean; cells: Cell[]; present: number; noCheckout: number; leave: number; holiday: number; weeklyOff: number; absent: number; workedMinutes: number; overtimeMinutes: number }
export type Report = { month: string; days: string[]; employees: Line[] }

const NAME: Record<string, string> = { P: 'Present', N: 'No check-out', L: 'Leave', H: 'Holiday', W: 'Weekly off', A: 'Absent', F: '', B: 'Not joined yet' }
const listed = (c: Cell) => c.status !== 'F' && c.status !== 'B'
const mark = (c: Cell) => c.status === 'F' || c.status === 'B' ? '' : c.status === 'N' ? 'P*' : c.status
export const shiftMonth = (m: string, n: number) => { const [y, mo] = m.split('-').map(Number); const d = new Date(y, mo - 1 + n, 1); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}` }
export const monthLabel = (m: string) => new Date(m + '-01T00:00').toLocaleDateString([], { month: 'long', year: 'numeric' })
const dayLabel = (d: string) => new Date(d + 'T00:00').toLocaleDateString([], { weekday: 'short', day: '2-digit', month: 'short' })
const approval = (s: Session) => s.approvalStatus === 'APPROVED' ? 'Approved' : 'Waiting approval'
const hours = (minutes: number) => Math.round(minutes / 60 * 100) / 100
// Older versions of the Android app cannot save files.
const oldApp = () => !!window.AndroidKeystore && !window.AndroidFiles

/** The company register as spreadsheet rows. */
export const registerRows = (data: Report, lines: Line[]) => [['Employee ID', 'Name', ...data.days.map(d => d.slice(8)), 'Present', 'Leave', 'Holiday', 'Weekly off', 'Absent', 'Worked hours', 'Overtime hours'],
  ...lines.map(l => [l.code, l.name, ...l.cells.map(mark), l.present + l.noCheckout, l.leave, l.holiday, l.weeklyOff, l.absent, hours(l.workedMinutes), hours(l.overtimeMinutes)])]

/** employeeId omitted = the whole-company monthly register; given = that employee's day-by-day report. */
export default function AttendanceReport({ employeeId }: { employeeId?: number }) {
  const [month, setMonth] = useState(today().slice(0, 7))
  const [data, setData] = useState<Report | null>(null)
  const [err, setErr] = useState('')
  const [search, setSearch] = useState('')
  useEffect(() => {
    setData(null); setErr('')
    get<Report>(`/api/hr/attendance/report?month=${month}${employeeId ? `&employeeId=${employeeId}` : ''}`).then(setData).catch(e => setErr(e.message))
  }, [month, employeeId])

  const lines = (data?.employees ?? []).filter(l => !search || (l.name + l.code).toLowerCase().includes(search.toLowerCase()))

  function exportExcel() {
    if (!data) return
    if (employeeId) {
      const l = data.employees[0]
      downloadXlsx(`attendance-${l.code}-${month}.xlsx`, `${l.code} ${month}`, [['Date', 'Status', 'Sessions', 'Session no', 'In', 'Out', 'Session hours', 'Approval', 'Day hours', 'Overtime hours', 'Note'],
        // One row per session. Day totals sit on the day's first row only, so the columns still add up.
        ...l.cells.filter(listed).flatMap(c => (c.sessions.length ? c.sessions : [null]).map((s, i) => [
          c.date, NAME[c.status], i === 0 ? c.sessions.length : '', s ? i + 1 : '', s ? fmtTime(s.clockIn) : '', s?.clockOut ? fmtTime(s.clockOut) : '',
          s?.minutes != null ? hours(s.minutes) : '', s ? approval(s) : '', i === 0 ? hours(c.workedMinutes) : '', i === 0 ? hours(c.overtimeMinutes) : '', [c.note, s?.expired && 'Did not punch again in time'].filter(Boolean).join('; ')]))])
    } else {
      downloadXlsx(`attendance-register-${month}.xlsx`, `Register ${month}`, registerRows(data, lines))
    }
  }

  const bar = (<div className="ar-bar">
    <div className="ar-month"><button onClick={() => setMonth(shiftMonth(month, -1))} aria-label="Previous month">‹</button>
      <b>{monthLabel(month)}</b><button onClick={() => setMonth(shiftMonth(month, 1))} aria-label="Next month">›</button></div>
    {!employeeId && <input className="ar-search" aria-label="Search employees" placeholder="Search name or ID" value={search} onChange={e => setSearch(e.target.value)} />}
    <div className="ar-actions"><button className="btn ghost" disabled={!data} onClick={exportExcel}>Download Excel</button>
      <button className="btn ghost" onClick={() => window.print()}>Print</button></div>
  </div>)
  const note = oldApp() && <p className="muted">This version of the phone app cannot download. Update the app, or open this site in Chrome.</p>

  if (err) return <>{bar}<div className="err">{err}</div></>
  if (!data) return <>{bar}<p className="muted">Loading…</p></>

  if (employeeId) {
    const l = data.employees[0]
    return (<div className="ar ar-one">{bar}{note}
      <div className="ar-sum">
        <div className="g"><b>{l.present + l.noCheckout}</b><small>Present</small></div>
        <div className="r"><b>{l.absent}</b><small>Absent</small></div>
        <div className="y"><b>{l.leave}</b><small>Leave</small></div>
        <div><b>{fmtHours(l.workedMinutes)}</b><small>Worked · {l.cells.reduce((n, c) => n + c.sessions.length, 0)} sessions{l.overtimeMinutes > 0 ? ` · OT ${fmtHours(l.overtimeMinutes)}` : ''}</small></div>
      </div>
      <table className="ar-days"><thead><tr><th>Date</th><th>Status</th><th>Sessions</th><th>In</th><th>Out</th><th>Hours</th></tr></thead>
        <tbody>{l.cells.filter(listed).map(c => (<Fragment key={c.date}>
          <tr><td>{dayLabel(c.date)}</td><td><span className={`ar-pill s${c.status}`}>{NAME[c.status]}{c.note ? ` (${c.note})` : ''}</span></td>
            <td>{c.sessions.length || ''}</td>
            <td>{c.checkIn ? fmtTime(c.checkIn) : '—'}</td><td>{c.checkOut ? fmtTime(c.checkOut) : '—'}</td><td>{c.checkIn ? fmtHours(c.workedMinutes) : ''}</td></tr>
          {(c.sessions.length > 1 || c.sessions.some(s => s.approvalStatus !== 'APPROVED' || s.expired)) && c.sessions.map((s, i) => (
            <tr key={i} className="ar-session"><td></td><td>Session {i + 1}{s.approvalStatus !== 'APPROVED' ? ` · ${approval(s)}` : ''}{s.expired ? ' · Did not punch again' : ''}</td><td></td>
              <td>{fmtTime(s.clockIn)}</td><td>{s.clockOut ? fmtTime(s.clockOut) : '—'}</td><td>{s.minutes != null ? fmtHours(s.minutes) : ''}</td></tr>))}
        </Fragment>))}</tbody></table>
    </div>)
  }

  return (<div className="ar">
    <h2 className="ar-print-title">Attendance register — {monthLabel(month)}</h2>
    {bar}
    {note}
    <div className="ar-legend"><span className="sP">P</span> Present <span className="sN">P*</span> No check-out <span className="sL">L</span> Leave <span className="sH">H</span> Holiday <span className="sW">W</span> Weekly off <span className="sA">A</span> Absent</div>
    <div className="ar-scroll"><table className="ar-grid">
      <thead><tr><th className="nm">Employee</th>{data.days.map(d => <th key={d} title={dayLabel(d)}>{d.slice(8)}</th>)}<th>P</th><th>L</th><th>H</th><th>W</th><th>A</th><th>Hrs</th></tr></thead>
      <tbody>{lines.map(l => (<tr key={l.id}>
        <td className="nm"><b>{l.name}</b><small>{l.code}</small></td>
        {l.cells.map(c => <td key={c.date} className={`c s${c.status}`} title={`${dayLabel(c.date)} — ${NAME[c.status]}${c.checkIn ? ` ${fmtTime(c.checkIn)}–${c.checkOut ? fmtTime(c.checkOut) : '?'}` : ''}`}>{mark(c)}</td>)}
        <td>{l.present + l.noCheckout}</td><td>{l.leave}</td><td>{l.holiday}</td><td>{l.weeklyOff}</td><td>{l.absent}</td><td>{(l.workedMinutes / 60).toFixed(1)}</td></tr>))}</tbody></table></div>
    {lines.length === 0 && <p className="muted">No employees to show.</p>}
  </div>)
}
