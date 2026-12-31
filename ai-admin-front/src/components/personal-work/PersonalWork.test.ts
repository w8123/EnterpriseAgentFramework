import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia } from 'pinia'
import { ref } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { usePersonalWork } from '@/store/personalWork'
import PersonalWork from '@/views/me/PersonalWork.vue'
const requests = vi.hoisted(() => ({ list:vi.fn(), summary:vi.fn(), read:vi.fn() }))
vi.mock('@/api/personalWork', () => ({
  listPersonalWork: requests.list, getWorkSummary:requests.summary, readWork:requests.read,
}))
vi.mock('@/auth/platformSession', () => ({
  platformSessionId:ref('one'),platformSessionUser:ref({userId:7,permissions:[],permissionGrants:[]}),
}))
vi.mock('./WorkHeader.vue', () => ({ default:{ template:'<header />' } }))
vi.mock('./PlatformApprovalDialog.vue', () => ({ __esModule: true, default: { props: ['id'], template: '<button data-test="direct-review" @click="$emit(\'close\')">{{ id }}</button>' } }))
const item = { id:'server-key', title:'处理申请', state:'todo', status:'待核对', kind:'platform', ref:'focus', revision:'v1', report:false, read:true }
function result(row = item, version?:string) {
  return { data: { items:[row],projectCodes:['erp'],unavailable:[],unreadVersion:version } }
}
const page = async (path:string) => {
  const router = createRouter({ history:createMemoryHistory(),routes:[{path:'/me/work',component:PersonalWork}] })
  await router.push(path)
  const wrapper = mount(PersonalWork,{ global:{plugins:[router,createPinia(),ElementPlus]} })
  cleanup = () => wrapper.unmount()
  return { router,wrapper }
}
let cleanup: () => void
beforeEach(() => {
  vi.clearAllMocks()
  requests.list.mockResolvedValue(result())
  requests.summary.mockResolvedValue({data:{counts:{todo:1},unavailable:[]}})
})
afterEach(() => cleanup?.())
describe('personal work center', () => {
  it('opens a direct AI review without a second navigation or a decision', async () => {
    const id = '00000000-0000-0000-0000-000000000001'
    const { router, wrapper } = await page('/me/work?tab=todo&reviews=' + id)
    await vi.waitFor(() => expect(wrapper.get('[data-test="direct-review"]').text()).toBe(id))
    expect(usePersonalWork().active).toBe('')
    await wrapper.get('[data-test="direct-review"]').trigger('click')
    await vi.waitFor(() => expect(router.currentRoute.value.query.reviews).toBeUndefined())
    expect(requests.read).not.toHaveBeenCalled()
  })
  it('resolves an old link via its authorized reference even outside the default queue', async () => {
    const {router,wrapper} = await page('/me/work?kind=platform&ref=focus')
    await vi.waitFor(() => expect(usePersonalWork().active).toBe(item.id))
    await flushPromises()
    expect(requests.list.mock.calls[0][0]).toMatchObject({kind:'platform',ref:'focus',tab:undefined})
    expect(router.currentRoute.value.query.ref).toBeUndefined()
    expect(wrapper.text()).not.toContain('全部工作流审批')
    expect(requests.read).not.toHaveBeenCalled()
  })
  it('shows the outcome of a report before opening its detail', async () => {
    requests.list.mockResolvedValue(result({ ...item, state: 'done', status: '已驳回', report: true, read: false }))
    const {wrapper} = await page('/me/work?tab=report')
    await vi.waitFor(() => expect(wrapper.get('.report-text').text()).toBe('已驳回'))
    expect(requests.read).not.toHaveBeenCalled()
  })
  it('uses the full current version for all read and never triggers decisions',async () => {
    requests.list.mockResolvedValue(result({...item,report:true,read:false},'all-at-v1'))
    const {wrapper}=await page('/me/work?tab=report')
    await vi.waitFor(() => expect(wrapper.text()).toContain('全部已读'))
    const read=wrapper.findAll('button').find(b=>b.text()==='全部已读')
    await read!.trigger('click')
    await flushPromises()
    expect(requests.read).toHaveBeenCalledWith([], 'all-at-v1')
    expect(requests.summary).toHaveBeenCalledTimes(1)
  })
  it('keeps done status badge styling off the work list container in the done tab', async () => {
    requests.list.mockResolvedValue(result({ ...item, state: 'done', status: '执行成功' }))
    const { wrapper } = await page('/me/work?tab=done')
    await vi.waitFor(() => expect(wrapper.get('.state').text()).toBe('执行成功'))
    expect(wrapper.get('.work-rows').classes()).toContain('work-rows--done')
    expect(wrapper.get('.work-rows').classes()).not.toContain('done')
    expect(wrapper.get('.state').classes()).toContain('done')
  })
  it('cancels an old request and discards its results on tab change',async () => {
    let resolve!: (result:unknown) => void
    requests.list.mockImplementationOnce(() => new Promise(done=>{resolve=done}))
    const {wrapper}=await page('/me/work')
    await vi.waitFor(()=>expect(requests.list).toHaveBeenCalledTimes(1))
    await wrapper.findAll('.work-tabs button')[2].trigger('click')
    await vi.waitFor(()=>expect(wrapper.text()).toContain(item.title))
    expect(requests.list.mock.calls[0][1].aborted).toBe(true)
    resolve(result({...item,title:'旧结果'}))
    await flushPromises()
    expect(wrapper.text()).not.toContain('旧结果')
  })
})
