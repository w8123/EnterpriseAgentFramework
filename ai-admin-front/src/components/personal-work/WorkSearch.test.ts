import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia } from 'pinia'
import { nextTick, ref } from 'vue'
import { mount, RouterLinkStub } from '@vue/test-utils'
import { platformSessionId } from '@/auth/platformSession'
import { usePersonalWork } from '@/store/personalWork'
import { searchExamples } from './personalSearch'
import WorkSearch from './WorkSearch.vue'

const api = vi.hoisted(() => ({ work:vi.fn(), chat:vi.fn(), read:vi.fn() }))
vi.mock('@/api/personalWork', () => ({ listPersonalWork:api.work, readWork:api.read }))
vi.mock('@/api/personalConversations', () => ({ listPersonalConversations:api.chat }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionId:ref('one'), platformSessionUser:ref({ userId:1 }),
}))
vi.mock('@/components/common/AppDialog.vue', () => ({
  default:{ props:['modelValue'], template:'<div v-if="modelValue"><slot /></div>' },
}))
vi.mock('@/components/common/liquid-glass', () => ({
  LiquidGlassInput:{ props:['modelValue'], template:'<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
  LiquidGlassButton:{ template:'<button><slot /></button>' },
}))
vi.mock('./SystemIcon.vue', () => ({ default:{ template:'<i />' } }))

const row = (n:number) => ({ id:String(n), title:'工作条目' + n, status:'处理中', state:'follow', report:true, read:false })
const chat = (n:number) => ({ id:String(n), title:'对话条目' + n, projectCode:'erp', updatedAt:'2026-12-21' })
let cleanup: () => void

function page() {
  const pinia = createPinia()
  const work = usePersonalWork(pinia)
  work.searching = true
  const wrapper = mount(WorkSearch, { global:{ plugins:[pinia], stubs:{ RouterLink:RouterLinkStub } } })
  cleanup = () => wrapper.unmount()
  async function click(label:string) {
    const btn = wrapper.findAll('button').find(b => b.text() === label)
    expect(btn, label).toBeDefined()
    await btn!.trigger('click')
    await nextTick()
  }
  return { wrapper, work, click }
}

const settle = () => vi.advanceTimersByTimeAsync(300)
beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date(2026, 11, 27, 15, 10))
  ;(platformSessionId as {value:string}).value = 'one'
  api.work.mockReset().mockResolvedValue({ data:{ items:[row(1)], total:1, unavailable:[] } })
  api.chat.mockReset().mockResolvedValue({ items:[chat(1)], total:1, available:['erp'] })
  api.read.mockClear()
})
afterEach(() => {
  cleanup?.()
  vi.useRealTimers()
})

describe('shared personal work and chat search', () => {
  it('shows the interpreted scope and time, supports literal search and never marks previews as read', async () => {
    const { wrapper, click } = page()
    await click(searchExamples[0])
    await settle()
    expect(api.work.mock.calls[0][0]).toMatchObject({
      kind:'delegation', searchMode:'open', q:undefined, limit:5,
      updatedFrom:undefined, updatedUntil:undefined, delegatedFrom:new Date(2026,11,26).getTime(), delegatedUntil:new Date(2026,11,27).getTime(),
    })
    expect(api.chat).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('委托于 2026/12/26')
    expect(wrapper.text()).toContain('只列出能核实发起时间的任务')
    expect(wrapper.text()).toContain('跟进中')
    await click('按原文搜索')
    await settle()
    expect(api.work.mock.calls[1][0]).toMatchObject({ q:searchExamples[0], updatedFrom:undefined, delegatedFrom:undefined, searchMode:undefined })
    expect(api.chat.mock.calls[0][0]).toMatchObject({ q:searchExamples[0], includeTotal:true })
    expect(wrapper.text()).toContain('对话条目1')
    await click('恢复条件搜索')
    await settle()
    expect(api.work).toHaveBeenCalledTimes(3)
    expect(api.chat).toHaveBeenCalledTimes(1)
    expect(api.read).not.toHaveBeenCalled()
  })

  it('keeps identical conversation terms and total while expanding the preview and following the cursor', async () => {
    api.chat.mockResolvedValueOnce({ items:[1,2,3,4,5].map(chat), total:7, nextBefore:'900', available:['erp'] })
      .mockResolvedValueOnce({ items:[chat(6)], total:7, nextBefore:'899', available:['erp'] })
      .mockResolvedValueOnce({ items:[chat(7)], total:7, available:['erp'] })
    const { wrapper, click } = page()
    await click(searchExamples[1])
    await settle()
    expect(wrapper.text()).toContain('同时包含 华东 销售')
    expect(wrapper.text()).toContain('对话 · 7')
    await click('查看全部对话')
    await click('加载更多对话')
    expect(api.chat.mock.calls.map(([p]) => p.before)).toEqual([undefined,'900','899'])
    for (const [params] of api.chat.mock.calls) {
      expect(params).toMatchObject({ q:'华东 销售', matchAll:true, includeTotal:true })
    }
    expect(wrapper.findAll('.recent-chat')).toHaveLength(7)
    expect(api.work).not.toHaveBeenCalled()
    await click('返回搜索结果')
    expect(wrapper.findAll('.recent-chat')).toHaveLength(5)
    await click('查看全部对话')
    expect(wrapper.findAll('.recent-chat')).toHaveLength(7)
    expect(api.chat).toHaveBeenCalledTimes(3)
  })

  it('keeps the same approval filter across midnight and switches to work details when a row is opened', async () => {
    api.work.mockResolvedValueOnce({ data:{ items:[1,2,3,4,5].map(row), total:6, nextCursor:'next', unavailable:[] } })
      .mockResolvedValueOnce({ data:{ items:[row(6)], total:6, unavailable:[] } })
    const { wrapper, work, click } = page()
    await click(searchExamples[2])
    await settle()
    vi.setSystemTime(new Date(2026, 11, 28, 1))
    expect(wrapper.text()).toContain('工作 · 6')
    await click('查看全部工作')
    expect(api.work.mock.calls[1][0]).toMatchObject({
      tab:'todo', searchMode:'approvals', cursor:'next', updatedFrom:new Date(2026,11,21).getTime(),
    })
    expect(wrapper.findAll('.work-row')).toHaveLength(6)
    await wrapper.findAll('.work-row')[5].trigger('click')
    expect(work.active).toBe('6')
    expect(work.searching).toBe(false)
    expect(api.read).not.toHaveBeenCalled()
  })

  it('does not mix changed result sets or trust a stale count after pagination', async () => {
    api.work.mockResolvedValueOnce({ data:{ items:[row(2)], total:6, nextCursor:'next', unavailable:[] } })
      .mockResolvedValueOnce({ data:{ items:[row(3)], total:1, unavailable:[] } })
    const { wrapper, click } = page()
    await click(searchExamples[3])
    await settle()
    expect(api.work.mock.calls[0][0]).toMatchObject({ searchMode:'results' })
    await click('查看全部工作')
    await settle()
    expect(wrapper.text()).toContain('结果已变化')
    expect(wrapper.text()).toContain('工作 · 1')
    expect(wrapper.text()).not.toContain('工作条目2')
    expect(wrapper.text()).not.toContain('工作条目3')
    expect(api.work.mock.calls[2][0].cursor).toBeUndefined()
  })

  it('keeps ordinary terms intact and displays the available section on partial failure', async () => {
    api.chat.mockRejectedValueOnce(new Error())
    const { wrapper, click } = page()
    await wrapper.get('input').setValue('合同 100%')
    await settle()
    expect(api.work.mock.calls[0][0].q).toBe('合同 100%')
    expect(api.chat.mock.calls[0][0].q).toBe('合同 100%')
    expect(wrapper.text()).toContain('部分结果')
    expect(wrapper.text()).toContain('工作条目1')
    expect(wrapper.text()).not.toContain('没有找到')
    await click('重新查询')
    await settle()
    expect(wrapper.text()).toContain('对话条目1')
    expect(wrapper.text()).not.toContain('部分结果')
  })

  it('drops in-flight rows, the query and any late responses on a login change', async () => {
    let resolve!: (value:unknown) => void
    api.chat.mockImplementationOnce(() => new Promise(done => { resolve = done }))
    const { wrapper, work } = page()
    await wrapper.get('input').setValue('旧账号')
    await settle()
    expect(wrapper.text()).toContain('工作条目1')
    ;(platformSessionId as {value:string}).value = 'two'
    await nextTick()
    expect(api.chat.mock.calls[0][1].aborted).toBe(true)
    work.searching = true
    resolve({ items:[chat(99)], total:1, available:['erp'] })
    await settle()
    expect(wrapper.get('input').element.value).toBe('')
    expect(wrapper.text()).not.toContain('工作条目1')
    expect(wrapper.text()).not.toContain('对话条目99')
    expect(api.chat).toHaveBeenCalledTimes(1)
  })
})
