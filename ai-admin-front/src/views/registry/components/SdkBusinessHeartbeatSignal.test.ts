import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import SdkBusinessHeartbeatSignal from './SdkBusinessHeartbeatSignal.vue'

const observedAt = new Date(2026, 10, 28, 17, 42, 8).getTime()
const record = (timestamp: number) => new Date(timestamp).toISOString()
const axis = '.sdk-heartbeat-signal__axis span'
const marker = '.sdk-heartbeat-signal__marker'
const line = '.sdk-heartbeat-signal__line'
const sweep = '.sdk-heartbeat-signal__sweep'
const statusTag = '.sdk-heartbeat-signal__status-tag'

function renderSignal(options: {
  recordedAt?: string
  state?: 'connected' | 'disconnected' | 'unknown'
  observedAt?: number | null
  active?: boolean
} = {}) {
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

  it('uses a ten-minute window, locates the latest record, and enters live mode while online', () => {
    const signal = renderSignal()
    expect(signal.attributes('data-state')).toBe('connected')
    expect(signal.attributes('data-live')).toBe('true')
    expect(signal.get(statusTag).text()).toBe('实时心跳')
    expect(signal.findAll(axis).map((tick) => tick.text())).toEqual(['17:32', '17:37', '17:42'])
    expect(signal.get<HTMLElement>(marker).element.style.insetInlineStart).toBe('90%')
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.find(sweep).exists()).toBe(false)
  })

  it('animates a confirmation sweep once for each newer online timestamp and ignores repeated or older records', async () => {
    const signal = renderSignal()
    await signal.setProps({ observedAt: observedAt + 10_000 })
    expect(signal.find(sweep).exists()).toBe(false)

    const newRecord = record(observedAt + 5_000)
    await signal.setProps({ recordedAt: newRecord })
    expect(signal.find(sweep).exists()).toBe(true)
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

  it('flatlines on disconnection, pauses live motion when inactive, and hides out-of-range or unknown markers', async () => {
    const signal = renderSignal()
    await signal.setProps({ recordedAt: record(observedAt - 5_000) })
    expect(signal.find(sweep).exists()).toBe(true)

    await signal.setProps({ active: false })
    expect(signal.attributes('data-live')).toBe('false')
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ active: true, state: 'disconnected', recordedAt: record(observedAt) })
    expect(signal.attributes('data-state')).toBe('disconnected')
    expect(signal.attributes('data-live')).toBe('false')
    expect(signal.get(statusTag).text()).toBe('心跳中断')
    expect(signal.find(sweep).exists()).toBe(false)
    expect(signal.find(line).exists()).toBe(false)
    expect(signal.find(marker).exists()).toBe(true)

    await signal.setProps({ state: 'unknown' })
    expect(signal.attributes('data-live')).toBe('false')
    expect(signal.get(statusTag).text()).toBe('等待信号')
    expect(signal.find(marker).exists()).toBe(false)
    await signal.setProps({ state: 'connected' })
    expect(signal.attributes('data-live')).toBe('true')
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ state: 'disconnected', recordedAt: record(observedAt - 11 * 60_000) })
    expect(signal.find(marker).exists()).toBe(false)
  })

  it('uses the waiting state while heartbeat observation is still loading', async () => {
    const signal = renderSignal({ observedAt: null })
    expect(signal.attributes('data-state')).toBe('unknown')
    expect(signal.attributes('data-live')).toBe('false')
    expect(signal.get(statusTag).text()).toBe('等待信号')
    expect(signal.findAll(axis).map((tick) => tick.text())).toEqual(['—', '—', '—'])
    expect(signal.find(line).exists()).toBe(false)
    expect(signal.find(marker).exists()).toBe(false)
    expect(signal.find(sweep).exists()).toBe(false)

    await signal.setProps({ observedAt })
    expect(signal.attributes('data-state')).toBe('connected')
    expect(signal.attributes('data-live')).toBe('true')
    expect(signal.get(statusTag).text()).toBe('实时心跳')
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.find(marker).exists()).toBe(true)
    expect(signal.find(sweep).exists()).toBe(false)
  })

  it('tolerates minor forward clock skew without hiding the online waveform or marker', () => {
    const signal = renderSignal({ recordedAt: record(observedAt + 5_000) })
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.get<HTMLElement>(marker).element.style.insetInlineStart).toBe('100%')
  })

  it('shows the online waveform without confirmation sweep when reduced motion is preferred', async () => {
    vi.mocked(window.matchMedia).mockReturnValue({ matches: true } as MediaQueryList)
    const signal = renderSignal()
    await signal.setProps({ recordedAt: record(observedAt - 1_000) })
    expect(signal.find(line).exists()).toBe(true)
    expect(signal.find(sweep).exists()).toBe(false)
  })
})
