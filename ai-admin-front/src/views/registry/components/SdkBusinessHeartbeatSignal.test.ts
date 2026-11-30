import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import SdkBusinessHeartbeatSignal from './SdkBusinessHeartbeatSignal.vue'

const observedAt = new Date(2026, 10, 28, 17, 42, 8).getTime()
const record = (timestamp: number) => new Date(timestamp).toISOString()
const axis = '.sdk-heartbeat-signal__axis span'
const marker = '.sdk-heartbeat-signal__marker'
const line = '.sdk-heartbeat-signal__line'
const sweep = '.sdk-heartbeat-signal__sweep'

function renderSignal(options: { recordedAt?: string; state?: 'connected' | 'disconnected' | 'unknown' } = {}) {
  return mount(SdkBusinessHeartbeatSignal, {
    props: {
      state: 'connected',
      recordedAt: record(observedAt - 60_000),
      observedAt,
      active: true,
      ...options,
    },
  })
}

describe('business heartbeat signal', () => {
  beforeEach(() => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: false } as MediaQueryList)
  })

  afterEach(() => vi.restoreAllMocks())

  it('uses a ten-minute window and locates the latest record within it', () => {
    const signal = renderSignal()
    expect(signal.findAll(axis).map((tick) => tick.text())).toEqual(['17:32', '17:37', '17:42'])
    expect(signal.get<HTMLElement>(marker).element.style.insetInlineStart).toBe('90%')
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.find(sweep).exists()).toBe(false)
  })

  it('animates once for each newer online timestamp and ignores repeated or older records', async () => {
    const signal = renderSignal()
    await signal.setProps({ observedAt: observedAt + 10_000 })
    expect(signal.find(sweep).exists()).toBe(false)

    const newRecord = record(observedAt + 5_000)
    await signal.setProps({ recordedAt: newRecord })
    await signal.get(sweep).trigger('animationend')
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ recordedAt: record(observedAt), observedAt: observedAt + 20_000 })
    await signal.setProps({ recordedAt: newRecord })
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ recordedAt: record(observedAt + 18_000) })
    expect(signal.find(sweep).exists()).toBe(true)
    await signal.setProps({ recordedAt: newRecord })
    expect(signal.find(sweep).exists()).toBe(false)
  })

  it('stops on disconnection and hides time markers for unknown or out-of-range observations', async () => {
    const signal = renderSignal()
    await signal.setProps({ recordedAt: record(observedAt - 5_000) })
    expect(signal.find(sweep).exists()).toBe(true)

    await signal.setProps({ state: 'disconnected', recordedAt: record(observedAt) })
    expect(signal.find(sweep).exists()).toBe(false)
    expect(signal.find(line).exists()).toBe(false)
    expect(signal.find(marker).exists()).toBe(true)

    await signal.setProps({ state: 'unknown' })
    expect(signal.find(marker).exists()).toBe(false)
    await signal.setProps({ state: 'connected' })
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ state: 'disconnected', recordedAt: record(observedAt - 11 * 60_000) })
    expect(signal.find(marker).exists()).toBe(false)
  })

  it('shows the online waveform without animation when reduced motion is preferred', async () => {
    vi.mocked(window.matchMedia).mockReturnValue({ matches: true } as MediaQueryList)
    const signal = renderSignal()
    await signal.setProps({ recordedAt: record(observedAt - 1_000) })
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.find(sweep).exists()).toBe(false)
  })
})
