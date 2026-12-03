import { useEffect, useState } from 'react'
import { blobUrl, fmtDateTime, fmtTime, get, post, today } from '../lib/api'
import { IAlert, IArrowR, ICal, ICheckCircle, IClock, IFace, IPin, IX } from '../components/icons'
import './leaveHolidays.css'
import './attendanceAdmin.css'
import './approvalsAdmin.css'

function useLoad<T>(path: string) {
  const [data, setData] = useState<T | null>(null)
  const [err, setErr] = useState('')
  const reload = () => get<T>(path).then(setData).catch(e => setErr(e.message))
  useEffect(() => { reload() /* eslint-disable-next-line */ }, [path])
  return { data, err, reload }
}
const initials = (name: string) => (name ?? '?').split(' ').map(w => w[0]).slice(0, 2).join('').toUpperCase()

export function Approvals() {
  const { data, err, reload } = useLoad<any[]>('/api/hr/attendance/pending')
  const [sel, setSel] = useState<number[]>([])
  const [msg, setMsg] = useState('')
  const [bad, setBad] = useState('')
  const act = async (id: number, a: 'approve' | 'reject') => {
    setMsg(''); setBad('')
    try { await post(`/api/hr/attendance/sessions/${id}/${a}`); setSel(s => s.filter(x => x !== id)); reload() } catch (e: any) { setBad(e.message) }
  }
  const many = async () => {
    setMsg(''); setBad('')
    try {
      const r = await post('/api/hr/attendance/sessions/approve-many', { ids: sel })
      setMsg(`Approved ${r.approved}${r.failed.length ? `. Skipped: ${r.failed.join(', ')}` : ''}`); setSel([]); reload()
    } catch (e: any) { setBad(e.message) }
  }
  const all = data ?? []
  // A past day with no check-out cannot be approved as it is: HR gives the check-out time first.
  const noOut = (s: any) => !s.clockOut && s.workDate < today()
  const ready = all.filter(s => !noOut(s))
  const allOn = ready.length > 0 && sel.length === ready.length
  const [outAt, setOutAt] = useState<Record<number, string>>({})
  const closeAndApprove = async (s: any) => {
    setMsg(''); setBad('')
    if (!outAt[s.id]) { setBad(`Enter the check-out time for ${s.employeeName}`); return }
    try { await post('/api/hr/attendance/corrections/apply-session', { sessionId: s.id, checkIn: s.clockIn, checkOut: `${s.workDate}T${outAt[s.id]}:00` }); reload() } catch (e: any) { setBad(e.message) }
  }
  return (<>
    <div className="lh-stats">
      <div className="lh-stat y"><span><IAlert size={26} /></span><b>{all.length}</b><small>Punches waiting for approval</small></div>
      <div className="lh-stat g"><span><ICheckCircle size={26} /></span><b>{sel.length}</b><small>Selected</small></div>
    </div>

    <section className="lh-sec">
      <div className="lh-sec-h"><div><h3>To approve</h3><p>Punches flagged for a check, such as a wrong location or network. Approve the ones that look right.</p></div>
        {ready.length > 0 && <button className="lh-add" onClick={() => setSel(allOn ? [] : ready.map(s => s.id))}>{allOn ? 'Clear selection' : 'Select all'}</button>}</div>
      {(err || bad) && <div className="err">{err || bad}</div>}{msg && <div className="msg">{msg}</div>}
      {data && all.length === 0 && <div className="lh-empty"><ICheckCircle size={34} /><b>All caught up</b><small>Nothing is waiting. Flagged punches appear here.</small></div>}
      <div className="lh-reqs">
        {all.map(s => {
          const on = sel.includes(s.id)
          return (
            <div key={s.id} className={`lh-req ap-req${on ? ' sel' : ''}`}>
              <label className="ap-check"><input type="checkbox" checked={on} disabled={noOut(s)} onChange={e => setSel(e.target.checked ? [...sel, s.id] : sel.filter(x => x !== s.id))} aria-label={`Select ${s.employeeName}`} /><i /></label>
              <span className="lh-av">{initials(s.employeeName)}</span>
              <div className="lh-req-m">
                <b>{s.employeeName}</b><small>{s.employeeCode}</small>
                <div className="lh-req-d"><ICal size={16} />{new Date(s.workDate + 'T00:00').toLocaleDateString([], { weekday: 'short', day: '2-digit', month: 'short', year: 'numeric' })}</div>
                <div className="lh-req-d"><IClock size={16} />{fmtTime(s.clockIn)} <IArrowR size={14} /> {s.clockOut ? fmtTime(s.clockOut) : 'open'}
                  <span className="lh-chip">{s.source}</span></div>
                <div className="ap-flag"><IAlert size={16} /><span>{(s.flagReason ?? '').split('; ').filter(Boolean).map((r: string) => <i key={r} className="ap-chip">{r}</i>)}</span>{s.distanceMeters != null && <em><IPin size={13} />{Math.round(s.distanceMeters)} m from office</em>}</div>
                {noOut(s) && <label className="ap-out">Check-out time<input type="time" value={outAt[s.id] ?? ''} onChange={e => setOutAt({ ...outAt, [s.id]: e.target.value })} /></label>}
                {s.employeeNote && <div className="ap-reason"><b>Employee's reason:</b> {s.employeeNote}</div>}
                {(s.hasPhotoIn || s.hasPhotoOut) && <div className="ap-frames">{s.hasPhotoIn && <PunchPhoto id={s.id} kind="IN" label="Check-in photo" />}{s.hasPhotoOut && <PunchPhoto id={s.id} kind="OUT" label="Check-out photo" />}</div>}
              </div>
              <div className="lh-req-a">
                <button className="lh-ok" onClick={() => noOut(s) ? closeAndApprove(s) : act(s.id, 'approve')}><ICheckCircle size={18} />{noOut(s) ? 'Set time & approve' : 'Approve'}</button>
                <button className="lh-no" onClick={() => act(s.id, 'reject')}><IX size={18} />Reject</button>
              </div>
            </div>)
        })}
      </div>
    </section>

    {sel.length > 0 && <div className="ap-bar"><span><b>{sel.length}</b> selected</span><button className="lh-ok" onClick={many}><ICheckCircle size={18} />Approve {sel.length}</button><button className="ap-clear" onClick={() => setSel([])}>Clear</button></div>}
  </>)
}

/** The camera frame that came with a punch the employee sent for approval: check it is really them before approving. */
function PunchPhoto({ id, kind, label }: { id: number; kind: 'IN' | 'OUT'; label: string }) {
  const [url, setUrl] = useState<string | null>(null)
  const [big, setBig] = useState(false)
  useEffect(() => {
    let u: string | null = null
    blobUrl(`/api/hr/attendance/sessions/${id}/photo?kind=${kind}`).then(x => { u = x; setUrl(x) }).catch(() => setUrl(null))
    return () => { if (u) URL.revokeObjectURL(u) }
  }, [id, kind])
  if (!url) return null
  return (<>
    <figure className="ap-frame"><button type="button" onClick={() => setBig(true)} aria-label={`Enlarge ${label}`}><img src={url} alt={label} /></button><figcaption>{label}</figcaption></figure>
    {big && <div className="ap-zoom" onClick={() => setBig(false)} role="dialog" aria-label={label}><img src={url} alt={label} /></div>}
  </>)
}

function RequestPhoto({ id }: { id: number }) {
  const [url, setUrl] = useState<string | null>(null)
  useEffect(() => {
    let u: string | null = null
    blobUrl(`/api/hr/face-requests/${id}/photo`).then(x => { u = x; setUrl(x) }).catch(() => setUrl(null))
    return () => { if (u) URL.revokeObjectURL(u) }
  }, [id])
  return url ? <img className="ap-photo" src={url} alt="Photo sent with the request" /> : <span className="ap-photo none"><IFace size={30} />No photo</span>
}

export function PhotoRequests() {
  const { data, reload } = useLoad<any[]>('/api/hr/face-requests')
  const [err, setErr] = useState('')
  const act = async (id: number, a: 'approve' | 'reject') => {
    setErr('')
    try { await post(`/api/hr/face-requests/${id}/${a}`); reload() } catch (e: any) { setErr(e.message) }
  }
  return (<>
    <div className="lh-stats" style={{ gridTemplateColumns: '1fr' }}>
      <div className="lh-stat y"><span><IFace size={26} /></span><b>{data?.length ?? 0}</b><small>Photo requests waiting</small></div>
    </div>
    <section className="lh-sec">
      <div className="lh-sec-h"><div><h3>Photo requests</h3></div></div>
      <div className="ap-note"><IAlert size={18} /><p>The face scan failed three times, so the employee sent a photo with their ID and phone number. Check the photo really is that person before approving. Approving clocks them in or out at the time they asked, and the photo is deleted 30 days after your decision.</p></div>
      {err && <div className="err">{err}</div>}
      {data?.length === 0 && <div className="lh-empty"><ICheckCircle size={34} /><b>All caught up</b><small>No requests waiting.</small></div>}
      <div className="lh-reqs">
        {data?.map(r => (
          <div key={r.id} className="lh-req">
            <RequestPhoto id={r.id} />
            <div className="lh-req-m">
              <b>{r.employeeName}</b><small>{r.employeeCode}</small>
              <div className="lh-req-chips"><span className={`lh-chip ${r.action === 'IN' ? 'ok' : 'warn'}`}><IClock size={14} />Wants to clock {r.action === 'IN' ? 'in' : 'out'}</span></div>
              <div className="lh-req-d"><ICal size={16} />{fmtDateTime(r.requestedAt)}</div>
              {r.context && <div className="lh-req-d"><IPin size={16} />{r.context}</div>}
            </div>
            <div className="lh-req-a">
              <button className="lh-ok" onClick={() => act(r.id, 'approve')}><ICheckCircle size={18} />Approve</button>
              <button className="lh-no" onClick={() => act(r.id, 'reject')}><IX size={18} />Reject</button>
            </div>
          </div>))}
      </div>
    </section>
  </>)
}

const WK: [string, string][] = [['MONDAY', 'Mon'], ['TUESDAY', 'Tue'], ['WEDNESDAY', 'Wed'], ['THURSDAY', 'Thu'], ['FRIDAY', 'Fri'], ['SATURDAY', 'Sat'], ['SUNDAY', 'Sun']]
const dayName = (x: string) => { const k = WK.find(([n]) => n.startsWith(x.trim().toUpperCase().slice(0, 3))); return k ? k[1] : x }
const dayList = (csv: string) => csv.split(',').map(dayName)

/** Weekly off requests from employees. Approving gives them the day; rejecting changes nothing. */
export function WeekOffRequests() {
  const { data, reload } = useLoad<any[]>('/api/hr/off-day-requests')
  const [cur, setCur] = useState<Record<number, string[]>>({})
  const [note, setNote] = useState<Record<number, string>>({})
  const [err, setErr] = useState('')
  useEffect(() => {
    (data ?? []).forEach(r => { if (!cur[r.employeeId]) get(`/api/hr/employees/${r.employeeId}/off-days`).then(x => setCur(c => ({ ...c, [r.employeeId]: x.current.days }))).catch(() => {}) })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data])
  const act = async (id: number, a: 'approve' | 'reject') => {
    setErr('')
    try { await post(`/api/hr/off-day-requests/${id}/${a}`, { note: note[id] ?? '' }); reload() } catch (e: any) { setErr(e.message) }
  }
  return (<>
    <div className="lh-stats" style={{ gridTemplateColumns: '1fr' }}>
      <div className="lh-stat y"><span><ICal size={26} /></span><b>{data?.length ?? 0}</b><small>Weekly off requests waiting</small></div>
    </div>
    <section className="lh-sec">
      <div className="lh-sec-h"><div><h3>Weekly off requests</h3><p>Employees ask for a different weekly off. The new day is given only if you approve.</p></div></div>
      {err && <div className="err">{err}</div>}
      {data?.length === 0 && <div className="lh-empty"><ICheckCircle size={34} /><b>All caught up</b><small>No weekly off requests are waiting.</small></div>}
      <div className="lh-reqs">
        {data?.map(r => (
          <div key={r.id} className="lh-req">
            <span className="lh-av">{initials(r.employeeName)}</span>
            <div className="lh-req-m">
              <b>{r.employeeName}</b><small>{r.employeeCode}</small>
              <div className="wk-cmp">
                <div><small>Now</small><b>{(cur[r.employeeId] ?? []).map(d => dayName(d)).join(' & ') || '…'}</b></div>
                <IArrowR size={18} />
                <div className="new"><small>Asked for</small><b>{dayList(r.offDays).join(' & ')}</b></div>
              </div>
              <div className="lh-req-d"><ICal size={16} />From {new Date(r.effectiveFrom + 'T00:00').toLocaleDateString([], { day: '2-digit', month: 'short', year: 'numeric' })}</div>
              {r.reason && <q>{r.reason}</q>}
              <input className="wk-note" aria-label="Note to the employee (optional)" placeholder="Note to the employee (optional)" value={note[r.id] ?? ''} onChange={e => setNote({ ...note, [r.id]: e.target.value })} />
            </div>
            <div className="lh-req-a">
              <button className="lh-ok" onClick={() => act(r.id, 'approve')}><ICheckCircle size={18} />Approve</button>
              <button className="lh-no" onClick={() => act(r.id, 'reject')}><IX size={18} />Reject</button>
            </div>
          </div>))}
      </div>
    </section>
  </>)
}
