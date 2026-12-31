import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { platformSessionId } from '@/auth/platformSession'
import { usePersonalWork } from './personalWork'
import type { PersonalWorkItem } from '@/api/personalWork'

const mocks = vi.hoisted(() => ({ load: vi.fn(), read: vi.fn() }))
vi.mock('@/api/personalWork', () => ({ getWorkSummary: mocks.load, readWork: mocks.read }))
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: ref({ userId: 1 }), platformSessionId: ref('a') }))

let stop: undefined | (() => void)
const snapshot = (todo:number) => ({ data:{ counts:{todo}, unavailable:[] } })
beforeEach(() => {
  setActivePinia(createPinia())
  mocks.load.mockReset().mockResolvedValue(snapshot(3))
  mocks.read.mockReset()
  ;(platformSessionId as {value:string}).value = 'a'
})
afterEach(() => { stop?.(); stop=undefined; vi.useRealTimers() })
describe('shared work indicators', () => {
  it('ignores late summaries and resets open details and systems before a new session is used',async () => {
    let finish!: (result:unknown) => void
    mocks.load.mockImplementationOnce(() => new Promise(resolve => {finish=resolve}))
    const work = usePersonalWork()
    stop = work.start()
    work.active = 'old'
    work.systems = [{code:'old',name:'old'}]
    ;(platformSessionId as {value:string}).value = 'b'
    expect(work.active).toBe('')
    expect(work.systems).toEqual([])
    finish(snapshot(15))
    await flushPromises()
    expect(work.summary?.counts.todo).toBe(3)
  })
  it('shares a single pending request, refreshes on focus and releases listeners',async () => {
    const work = usePersonalWork()
    stop=work.start()
    await work.refresh()
    expect(mocks.load).toHaveBeenCalledTimes(1)
    await flushPromises()
    window.dispatchEvent(new Event('focus'))
    expect(mocks.load).toHaveBeenCalledTimes(2)
    stop()
    stop=undefined
    window.dispatchEvent(new Event('focus'))
    expect(mocks.load).toHaveBeenCalledTimes(2)
  })
  it('checks for exceptions only while visible and skips list resets on identical interim results', async () => {
    vi.useFakeTimers()
    const state = { data:{...snapshot(1).data,signals:{watchExceptions:true}} }
    mocks.load.mockResolvedValue(state)
    const work = usePersonalWork()
    const visible = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    try {
      stop = work.start()
      await vi.advanceTimersByTimeAsync(1)
      const initial = work.version
      await vi.advanceTimersByTimeAsync(20000)
      expect(mocks.load).toHaveBeenCalledTimes(2)
      expect(work.version).toBe(initial)
      mocks.load.mockResolvedValue({data:{...state.data,counts:{todo:3}}})
      await vi.advanceTimersByTimeAsync(20000)
      expect(work.version).toBe(initial + 1)
      visible.mockReturnValue(true)
      await vi.advanceTimersByTimeAsync(60000)
      expect(mocks.load).toHaveBeenCalledTimes(3)
    } finally { visible.mockRestore() }
  })
  it('does not count acknowledgement as a decision, or acknowledge unreported work',async () => {
    const work = usePersonalWork()
    const item = { id:'w',revision:'1',report:true,read:false } as PersonalWorkItem
    await work.markRead([item,{...item,report:false},{...item,read:true}])
    expect(mocks.read).toHaveBeenCalledWith([item])
    expect(work.summary?.counts.todo).toBe(3)
    mocks.load.mockRejectedValueOnce(new Error('outage'))
    await work.invalidate()
    expect(work.summary).toBeUndefined()
    expect(work.warning).toContain('重试')
  })
})

it('leaves Ctrl+K with a visible dialog and ignores retained hidden overlays', () => {
  const work = usePersonalWork()
  stop = work.start()
  const overlay = document.createElement('div')
  overlay.innerHTML = '<section role="dialog"><input></section>'
  document.body.append(overlay)
  const shortcut = () => window.dispatchEvent(new KeyboardEvent('keydown', {key:'k',ctrlKey:true,cancelable:true}))
  try {
    expect(shortcut()).toBe(true)
    expect(work.searching).toBe(false)
    overlay.style.display = 'none'
    expect(shortcut()).toBe(false)
    expect(work.searching).toBe(true)
  } finally { overlay.remove() }
})
