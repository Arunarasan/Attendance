import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { get, today } from '../lib/api'
import { downloadXlsx } from '../lib/xlsx'
import { monthLabel, registerRows, Report, shiftMonth } from './AttendanceReport'

async function downloadRegister(month: string, cancelled: () => boolean = () => false) {
  const data = await get<Report>(`/api/hr/attendance/report?month=${month}`)
  if (!cancelled()) downloadXlsx(`attendance-register-${month}.xlsx`, `Register ${month}`, registerRows(data, data.employees))
}

/** The one-tap page for a phone's Home screen: opening it downloads this month's attendance register. */
export default function ReportsDownload({ onLogout }: { onLogout: () => void }) {
  const current = today().slice(0, 7)
  const previous = shiftMonth(current, -1)
  const [state, setState] = useState<'busy' | 'done' | 'failed'>('busy')
  const [err, setErr] = useState('')
  const [month, setMonth] = useState(current)

  const run = (m: string, cancelled?: () => boolean) => {
    setMonth(m); setState('busy'); setErr('')
    downloadRegister(m, cancelled)
      .then(() => { if (!cancelled?.()) setState('done') })
      .catch(e => { if (!cancelled?.()) { setErr(e.message); setState('failed') } })
  }

  useEffect(() => {
    let stopped = false
    run(current, () => stopped)
    return () => { stopped = true }
    // Only on opening the page.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  return (
    <main style={{ maxWidth: 420, margin: '0 auto', padding: '40px 20px', display: 'grid', gap: 12, textAlign: 'center' }}>
      <img src="/logo.webp" alt="Arudra Attender" style={{ width: 220, margin: '0 auto' }} />
      <h2 style={{ margin: 0 }}>Attendance report</h2>
      <p className="muted" role="status">
        {state === 'busy' && `Preparing ${monthLabel(month)}…`}
        {state === 'done' && `${monthLabel(month)} was sent to your downloads. If nothing arrived, tap the button below.`}
      </p>
      {state === 'failed' && <div className="err" role="alert">{err}</div>}
      <button className="btn" disabled={state === 'busy'} onClick={() => run(current)}>Download {monthLabel(current)}</button>
      <button className="btn ghost" disabled={state === 'busy'} onClick={() => run(previous)}>Download {monthLabel(previous)}</button>
      <Link to="/hr">Open the HR console</Link>
      <button className="btn ghost" onClick={onLogout}>Sign out</button>
    </main>
  )
}
