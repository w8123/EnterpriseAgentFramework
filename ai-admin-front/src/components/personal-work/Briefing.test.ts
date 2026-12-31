import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia } from 'pinia'
import { ref } from 'vue'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { usePersonalWork } from '@/store/personalWork'
import PersonalBrief from './PersonalBrief.vue'
import ReportSettings from './ReportSettings.vue'
import { nextAlert } from './notifications'

const api = vi.hoisted(() => ({ summary:vi.fn(), load:vi.fn(), models:vi.fn(), generate:vi.fn(), prefs:vi.fn(), save:vi.fn(), read:vi.fn() }))
vi.mock('@/api/personalWork', () => ({
  getWorkSummary:api.summary, getWorkBrief:api.load, getBriefModels:api.models, generateWorkBrief:api.generate,
  getReportSettings:api.prefs, saveReportSettings:api.save, readWork:api.read,
}))
vi.mock('@/auth/platformSession', () => ({ platformSessionId:ref('test'), platformSessionUser:ref({userId:1}) }))
vi.mock('@/components/common/AppDialog.vue', () => ({
  default:{ template:'<div><slot /><slot name="footer" /></div>' },
}))
vi.mock('@/components/common/liquid-glass', () => ({
  LiquidGlassButton:{ template:'<button><slot /></button>' },
  LiquidGlassSelect:{ props:['modelValue'], template:'<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><option value="model">测试模型</option></select>' },
}))
vi.mock('./SystemIcon.vue', () => ({ default:{ template:'<i />' } }))
const todo = { id:'1', title:'确认接入', status:'待办', report:true, read:false }
const data = {
  counts:{todo:1,unread:1,follow:0}, focused:false, range:{from:'今日',through:'今日',zone:'UTC'}, unavailable:[],
  attention:[], preview:{todo:[todo],report:[todo],follow:[],changed:[],done:[]}, changed:0, finished:0, exceptions:0,
}
const settings = { projects:['erp'], mode:'daily', quiet:true, immediateExceptions:true, version:5 }
let cleanup: () => void
function page(Component: typeof PersonalBrief | typeof ReportSettings = PersonalBrief) {
  const pinia = createPinia()
  const work = usePersonalWork(pinia)
  if (Component === PersonalBrief) work.showBrief()
  else work.settings = true
  const wrapper = mount(Component, { global:{ plugins:[pinia], stubs:{RouterLink:RouterLinkStub, ElSwitch:true, ElOption:true} } })
  cleanup = () => wrapper.unmount()
  const button = (label:string) => wrapper.findAll('button').find(b => b.text().trim() === label)!
  async function click(label:string) {
    await button(label).trigger('click')
    await flushPromises()
  }
  return { wrapper, work, click, button }
}
beforeEach(() => {
  vi.resetAllMocks()
  api.load.mockResolvedValue({data})
  api.models.mockResolvedValue({data:[{id:'model',name:'测试模型'}]})
  api.prefs.mockResolvedValue({data:{settings:{...settings}, availableProjects:[], unavailable:[]}})
})
afterEach(() => cleanup?.())

describe('个人简报和站内提醒', () => {
  it('打开简报时发现新待办，立即同步首页和铃铛，不等待下一次轮询', async () => {
    const initial = { counts:{todo:0,unread:0,follow:0,report:0,done:0}, byKind:{}, unavailable:[],
      preview:{todo:[],report:[],follow:[],done:[]} }
    api.summary.mockResolvedValue({data:{...initial, counts:{...initial.counts,...data.counts}}})
    const { work, click } = page()
    work.summary = initial
    await flushPromises()
    expect(work.summary?.counts.todo).toBe(1)
    expect(api.summary).toHaveBeenCalledTimes(1)
    await click('本周')
    expect(api.summary).toHaveBeenCalledTimes(1)
    expect(api.read).not.toHaveBeenCalled()
  })
  it.each([{focused:true,unavailable:[]},{focused:false,unavailable:['memory']}])(
    '部分或关注范围内的简报不会改写全局数量 %o', async scope => {
      api.load.mockResolvedValue({data:{...data,...scope}})
      const { work } = page()
      work.summary = { counts:{todo:7,unread:0,follow:0,report:0,done:0}, byKind:{}, unavailable:[],
        preview:{todo:[],report:[],follow:[],done:[]} }
      await flushPromises()
      expect(work.summary.counts.todo).toBe(7)
      expect(api.summary).not.toHaveBeenCalled()
    })
  it('主动选择后才整理，只发送日期、关注范围和模型 ID，不自动已读',async () => {
    api.generate.mockResolvedValue({data:{ digest:data, suggestion:{generated:true,advice:'核对申请',order:['todo','report']} }})
    const { wrapper,click,work } = page()
    await flushPromises()
    expect(api.models).not.toHaveBeenCalled()
    await click('AI 整理')
    expect(api.generate).not.toHaveBeenCalled()
    await wrapper.find('select').setValue('model')
    await click('开始整理')
    expect(api.generate).toHaveBeenCalledWith('today',false,'model',expect.any(AbortSignal))
    expect(wrapper.text()).toContain('核对申请')
    expect(api.read).not.toHaveBeenCalled()
    await wrapper.get('.work-row').trigger('click')
    expect(work.brief).toBeUndefined()
    expect(work.active).toBe('1')
  })
  it('更换日期时忽略过期响应，来源不完整时禁用整理',async () => {
    let finish!:(v:unknown) => void
    api.load.mockImplementationOnce(() => new Promise(resolve => { finish=resolve }))
      .mockResolvedValueOnce({ data:{ ...data,unavailable:['knowledge'],range:{from:'新日期',through:'新日期'} } })
    const {wrapper,click,button} = page()
    await click('昨日')
    finish({data})
    await flushPromises()
    expect(wrapper.text()).toContain('新日期')
    expect(wrapper.text()).toContain('部分来源')
    expect(button('AI 整理')).toBeUndefined()
    expect(api.load.mock.calls[0][2].aborted).toBe(true)
  })
  it('无权限模型时显示原始简报', async () => {
    api.models.mockResolvedValue({data:[]})
    const {wrapper,click} = page()
    await flushPromises()
    await click('AI 整理')
    expect(wrapper.text()).toContain('没有可用的授权模型')
    expect(wrapper.get('.work-row').text()).toContain('确认接入')
    expect(api.generate).not.toHaveBeenCalled()
  })
  it('其他标签页已更新时不覆盖汇报设置',async () => {
    api.save.mockRejectedValue({response:{status:409}})
    const {wrapper,click,button} = page(ReportSettings)
    await flushPromises()
    expect(api.save).not.toHaveBeenCalled()
    await click('保存设置')
    expect(api.save).toHaveBeenCalledWith(settings,expect.any(AbortSignal))
    expect(wrapper.text()).toContain('其他窗口')
    expect(button('保存设置').attributes('disabled')).toBeDefined()
    await click('重新加载')
    expect(api.prefs).toHaveBeenCalledTimes(2)
  })
  it('异常优先、每日一次、同次更新只提醒一次，初次不补弹历史普通消息',() => {
    const seen = { revisions:[] as string[] }
    const signals = { count:3,dailyCount:5,day:'2026-12-26',watchExceptions:true,latest:[
      { id:'work',key:'a',time:30,urgent:false },
      { id:'old',key:'b',time:10,urgent:false },
      { id:'error',key:'c',time:10,urgent:true },
    ] }
    const next = () => nextAlert(signals,seen,20,35)
    expect(next()).toEqual({kind:'urgent',id:'error',count:1})
    expect(next()).toEqual({kind:'daily',count:5})
    expect(next()).toEqual({kind:'normal',id:'work',count:1})
    expect(next()).toBeUndefined()
    signals.latest[0].key='d'
    expect(next()?.kind).toBe('normal')
    expect(seen.revisions).toEqual(['d','a','c'])
    signals.day='2026-12-27'
    expect(next()?.kind).toBe('daily')
  })
})
