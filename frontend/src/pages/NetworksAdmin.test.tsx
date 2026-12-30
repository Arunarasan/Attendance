// @vitest-environment jsdom
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import * as api from '../lib/api'
import { Networks } from './LocationsAdmin'

const saved = { id: 7, name: 'Office', cidr: '203.0.113.7', bssid: null, active: true, learned: false, expired: false }
const phone = (bssid: string, viaWifi: boolean, status = 'ok') => { window.AndroidWifi = { bssid: () => bssid, status: () => status, internetViaWifi: () => viaWifi } }
const ip = () => screen.getByLabelText<HTMLInputElement>(/Public IP/).value
const bssid = () => screen.getByLabelText<HTMLInputElement>(/BSSID/).value
const useCurrent = () => userEvent.click(screen.getByRole('button', { name: 'Use my current network' }))

describe('Office WiFi networks', () => {
  beforeEach(() => {
    vi.spyOn(api, 'get').mockImplementation((async (u: string) => u.endsWith('/my-ip') ? { ip: '198.51.100.4' } : [saved]) as any)
    vi.spyOn(api, 'put').mockResolvedValue({} as any)
  })
  afterEach(() => { cleanup(); vi.restoreAllMocks(); window.AndroidWifi = undefined })
  const openAdd = async () => { render(<Networks />); await userEvent.click(screen.getByRole('button', { name: '+ Add network' })) }

  it('fills in the IP and BSSID with one button in the app', async () => {
    phone('aa:bb:cc:dd:ee:ff', true); await openAdd(); await useCurrent()
    await screen.findByText('IP and BSSID filled in.')
    expect([ip(), bssid()]).toEqual(['198.51.100.4', 'aa:bb:cc:dd:ee:ff'])
  })

  it('does not take the IP of a phone on mobile data', async () => {
    phone('aa:bb:cc:dd:ee:ff', false); await openAdd(); await useCurrent()
    await screen.findByText(/not using WiFi for its internet/)
    expect([ip(), bssid()]).toEqual(['', 'aa:bb:cc:dd:ee:ff'])
  })

  it('says why the BSSID is missing and still fills in the IP', async () => {
    phone('', true, 'location-off'); await openAdd(); await useCurrent()
    await screen.findByText(/Turn on Location/)
    expect([ip(), bssid()]).toEqual(['198.51.100.4', ''])
  })

  it('fills in only the IP in a browser', async () => {
    await openAdd(); await useCurrent()
    await screen.findByText(/open this page in the Android app/)
    expect([ip(), bssid()]).toEqual(['198.51.100.4', ''])
  })

  it('edits a saved network', async () => {
    render(<Networks />)
    await userEvent.click(await screen.findByRole('button', { name: 'Edit Office' }))
    expect(ip()).toBe('203.0.113.7')
    await userEvent.clear(screen.getByLabelText('Name')); await userEvent.type(screen.getByLabelText('Name'), 'Branch')
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }))
    expect(api.put).toHaveBeenCalledWith('/api/hr/networks/7', { name: 'Branch', cidr: '203.0.113.7', bssid: '' })
    await screen.findByRole('button', { name: 'Edit Office' })   // the form closed
  })

  it('opens only one form at a time', async () => {
    render(<Networks />)
    await userEvent.click(await screen.findByRole('button', { name: 'Edit Office' }))
    await userEvent.click(screen.getByRole('button', { name: '+ Add network' }))
    expect(screen.queryByRole('button', { name: 'Save changes' })).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: 'Edit Office' }))
    expect(screen.queryByRole('button', { name: 'Add network' })).toBeNull()
    expect(screen.getAllByLabelText('Name')).toHaveLength(1)
  })

  it('changes nothing when the edit is cancelled', async () => {
    render(<Networks />)
    await userEvent.click(await screen.findByRole('button', { name: 'Edit Office' }))
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(api.put).not.toHaveBeenCalled()
  })
})
