import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import CapabilityAdditionDialog from './CapabilityAdditionDialog.vue'

const api = vi.hoisted(() => ({ review: vi.fn(), decide: vi.fn() }))
vi.mock('@/api/platformAiApprovals', () => ({
  reviewPlatformAiApproval: api.review, decideCapabilityAdditions: api.decide,
}))
const ids = [1, 2].map(n => '00000000-0000-0000-0000-00000000000' + n)
function row(id: string, syncId = 'sync-one') {
  const diffItemId = ids.indexOf(id) + 1
  return { id, status: 'PENDING', requestDigest: 'digest-' + diffItemId, connectionId: 5,
    action: 'CAPABILITY_CHANGE_REVIEW', subject: 'CAPABILITY_CHANGE:erp:' + diffItemId,
    arguments: { contractVersion: 1, projectCode: 'erp', diffItemId, action: 'APPLY',
      change: { id: diffItemId, projectCode: 'erp', syncId, snapshotId: 10, qualifiedName: 'orders.create' + diffItemId,
        changeType: 'ADDED', reviewStatus: 'PENDING', fieldDiffJson: '{"verb":"POST"}' } } }
}
let wrapper: ReturnType<typeof mount>
async function open(references = ids.join(',')) {
  wrapper = mount(CapabilityAdditionDialog, { props: { references, actor: 'session/me' },
    attachTo: document.body, global: { plugins: [ElementPlus] } })
  await flushPromises()
}
const buttons = () => Array.from(document.querySelectorAll('button'))
const approve = () => buttons().find(b => b.textContent?.includes('批准所选'))!
const checks = () => document.querySelectorAll<HTMLInputElement>('input[type=checkbox]')
beforeEach(() => {
  vi.resetAllMocks()
  api.review.mockImplementation(async id => ({ data: row(id) }))
})
afterEach(() => { wrapper.unmount(); document.body.innerHTML = '' })
describe('capability addition review', () => {
  it('does not authorize by link, submits only checked approvals and keeps the rest pending', async () => {
    await open()
    expect(approve().disabled).toBe(true)
    expect(api.decide).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('POST')
    checks()[1].click()
    await flushPromises()
    expect(approve().textContent).toContain('1')
    api.decide.mockResolvedValue({ data: [{ id: ids[0], status: 'APPROVED' }] })
    approve().click()
    approve().click()
    await flushPromises()
    expect(api.decide).toHaveBeenCalledTimes(1)
    expect(api.decide).toHaveBeenCalledWith([row(ids[0])], true)
    expect(document.body.textContent).toContain('等待原 AI 连接执行')
    expect(document.body.textContent).toContain('orders.create2')
    expect(approve().disabled).toBe(true)
  })
  it('rejects duplicate references before fetching', async () => {
    await open([ids[0],ids[0]].join(','))
    expect(api.review).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('逐项查看')
  })
  it('prevents a decision across synchronizations', async () => {
    api.review.mockImplementation(async id => ({ data: row(id, id) }))
    await open()
    expect(approve()).toBeUndefined()
    expect(document.body.textContent).toContain('逐项查看')
  })
  it('drops the old choice on account change and disables replay on uncertain results', async () => {
    await open()
    checks()[0].click()
    await flushPromises()
    expect(approve().textContent).toContain('2')
    await wrapper.setProps({ actor: 'new/owner' })
    await flushPromises()
    expect(approve().disabled).toBe(true)
    checks()[0].click()
    await flushPromises()
    api.decide.mockRejectedValue(new Error())
    buttons().find(b => b.textContent?.includes('拒绝所选'))!.click()
    await flushPromises()
    expect(api.decide).toHaveBeenCalledWith(ids.map(id => row(id)), false)
    expect(document.body.textContent).toContain('刷新核对最新状态')
    expect(approve().disabled).toBe(true)
  })
})
