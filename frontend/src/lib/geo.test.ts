import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { getBestPosition, trackPosition } from './geo'

let ok: (p: any) => void, fail: (e: any) => void
const clearWatch = vi.fn()
const fix = (accuracy: number, lat = 1) => ok({ coords: { latitude: lat, longitude: 2, accuracy } })

beforeEach(() => {
  vi.useFakeTimers()
  clearWatch.mockClear()
  vi.stubGlobal('navigator', { geolocation: { watchPosition: (a: any, b: any) => { ok = a; fail = b; return 7 }, clearWatch } })
})
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })

describe('getBestPosition', () => {
  it('stops at once on a sharp fix', async () => {
    const p = getBestPosition()
    fix(300); fix(12)
    expect((await p)?.accuracy).toBe(12)
    expect(clearWatch).toHaveBeenCalledWith(7)
  })
  it('accepts a fair fix after the usual wait', async () => {
    const p = getBestPosition()
    fix(40); fix(90)
    await vi.advanceTimersByTimeAsync(6000)
    expect((await p)?.accuracy).toBe(40)
  })
  it('waits longer when the fix is still vague, and survives a passing failure', async () => {
    const p = getBestPosition()
    fix(800); fail({ code: 2 })
    await vi.advanceTimersByTimeAsync(9000)
    fix(35)
    expect((await p)?.accuracy).toBe(35)
  })
  it('gives the best it has at the end, and null at once when refused', async () => {
    const p = getBestPosition()
    fix(800); fix(400)
    await vi.advanceTimersByTimeAsync(12000)
    expect((await p)?.accuracy).toBe(400)
    const q = getBestPosition()
    fail({ code: 1 })
    expect(await q).toBeNull()
  })
})

describe('trackPosition', () => {
  it('keeps a sharp fix over a vaguer newer one, but not for ever', () => {
    const t = trackPosition(() => {})
    fix(10, 1); fix(500, 5)
    expect(t.current()?.lat).toBe(1)
    vi.advanceTimersByTime(16000)
    fix(60, 5)
    expect(t.current()?.lat).toBe(5)
    t.stop()
  })
  it('waits for a fair fix only while warming up', async () => {
    const t = trackPosition(() => {})
    let got: any
    t.ready().then(p => { got = p })
    fix(900)
    await vi.advanceTimersByTimeAsync(1000)
    expect(got).toBeUndefined()
    await vi.advanceTimersByTimeAsync(7000)
    expect(got.accuracy).toBe(900)
    expect((await t.ready())?.accuracy).toBe(900)
    t.stop()
  })
})
