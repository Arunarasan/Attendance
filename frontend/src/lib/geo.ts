export type Position = { lat: number; lng: number; accuracy: number }

const PERMISSION_DENIED = 1
const toPosition = (p: GeolocationPosition): Position => ({ lat: p.coords.latitude, lng: p.coords.longitude, accuracy: p.coords.accuracy })

/**
 * Samples GPS and keeps the most accurate fix. Stops at once when a fix is within goodEnoughMeters; after usualWaitMs it
 * accepts one within acceptableMeters; otherwise it keeps trying until maxWaitMs, because the first fixes indoors are often
 * hundreds of metres out. Resolves null if there is no fix. A passing failure does not stop it, only a refused permission.
 */
export function getBestPosition({ goodEnoughMeters = 20, acceptableMeters = 50, usualWaitMs = 6000, maxWaitMs = 12000 } = {}): Promise<Position | null> {
  if (!('geolocation' in navigator)) return Promise.resolve(null)
  return new Promise(resolve => {
    let best: Position | null = null
    let late = false
    let done = false
    let id: number | undefined
    const finish = () => {
      if (done) return
      done = true
      if (id !== undefined) navigator.geolocation.clearWatch(id)
      clearTimeout(usual); clearTimeout(max)
      resolve(best)
    }
    const settle = () => { if (best && best.accuracy <= (late ? acceptableMeters : goodEnoughMeters)) finish() }
    const usual = setTimeout(() => { late = true; settle() }, usualWaitMs)
    const max = setTimeout(finish, maxWaitMs)
    id = navigator.geolocation.watchPosition(
      p => {
        const cur = toPosition(p)
        if (!best || cur.accuracy < best.accuracy) best = cur
        settle()
      },
      e => { if (e.code === PERMISSION_DENIED) finish() },
      { enableHighAccuracy: true, maximumAge: 0, timeout: maxWaitMs },
    )
    if (done) navigator.geolocation.clearWatch(id)
  })
}

/** A good fix is kept over a vaguer newer one for this long; after that the person may have moved. */
const KEEP_BEST_MS = 15000

export type Tracker = { current(): Position | null; ready(): Promise<Position | null>; stop(): void }

/**
 * Follows the position while a screen is open. ready() gives the best recent fix, waiting for one within acceptableMeters
 * only during the first warmUpMs after opening, so a device that never gets a sharp fix is not slowed down on every punch.
 */
export function trackPosition(onChange: (p: Position | null) => void, { acceptableMeters = 50, warmUpMs = 8000 } = {}): Tracker {
  if (!('geolocation' in navigator)) { onChange(null); return { current: () => null, ready: async () => null, stop: () => {} } }
  let best: Position | null = null
  let bestAt = 0
  let warm = false
  let waiting: (() => void)[] = []
  const release = () => { const w = waiting; waiting = []; w.forEach(f => f()) }
  const warmUp = () => { warm = true; release() }
  const timer = setTimeout(warmUp, warmUpMs)
  const id = navigator.geolocation.watchPosition(
    p => {
      const cur = toPosition(p)
      if (!best || cur.accuracy <= best.accuracy || Date.now() - bestAt > KEEP_BEST_MS) { best = cur; bestAt = Date.now() }
      onChange(best)
      if (best.accuracy <= acceptableMeters) release()
    },
    e => {
      if (e.code === PERMISSION_DENIED) { best = null; warmUp() }
      if (!best) onChange(null)
    },
    { enableHighAccuracy: true, maximumAge: 5000 },
  )
  return {
    current: () => best,
    ready: async () => {
      if (!warm && !(best && best.accuracy <= acceptableMeters)) await new Promise<void>(r => waiting.push(r))
      return best
    },
    stop: () => { clearTimeout(timer); navigator.geolocation.clearWatch(id); warmUp() },
  }
}
