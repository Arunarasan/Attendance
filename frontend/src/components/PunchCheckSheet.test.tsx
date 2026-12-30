// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { setLang, type Lang } from '../lib/i18n'
import PunchCheckSheet from './PunchCheckSheet'

const show = (status?: string, code = 'NETWORK', message = 'Not on the office network') => {
  window.AndroidWifi = status === undefined ? undefined : { bssid: () => '', status: () => status }
  render(<PunchCheckSheet issues={[{ code, message }]} blocked={false} busy={false} onRetry={() => {}} onSend={() => {}} onCancel={() => {}} />)
  return screen.getByRole('listitem').textContent ?? ''
}

describe('PunchCheckSheet WiFi advice', () => {
  afterEach(() => { cleanup(); window.AndroidWifi = undefined; setLang('en') })

  it('says to turn on Location when that is why the WiFi could not be read', () => {
    const text = show('location-off')
    expect(text).toContain('Turn on Location (GPS)')
    expect(text).not.toContain('Not on the office network')
    expect(text).not.toContain('Connect to the office WiFi')
  })

  it('says to allow Location when the app has no permission', () => {
    expect(show('no-permission')).toContain('Allow Location for this app')
  })

  it.each([['not-on-wifi'], ['ok'], [undefined]])('still says to connect to the office WiFi when the status is %s', status => {
    expect(show(status)).toContain('Connect to the office WiFi')
  })

  it('leaves other failed checks alone', () => {
    expect(show('location-off', 'SOMETHING_ELSE', 'Another problem')).toContain('Another problem')
  })

  it.each<[Lang, string]>([['ta', 'இருப்பிடத்தை (GPS) இயக்கி'], ['hi', 'लोकेशन (GPS) चालू करें']])('gives the advice in %s', (lang, words) => {
    setLang(lang)
    expect(show('location-off')).toContain(words)
  })
})
