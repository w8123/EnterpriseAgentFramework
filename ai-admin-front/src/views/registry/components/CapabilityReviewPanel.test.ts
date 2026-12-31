import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage } from 'element-plus'
import { reactive } from 'vue'
import CapabilityReviewPanel from './CapabilityReviewPanel.vue'

const mocks = vi.hoisted(() => ({
  list: vi.fn(), review: vi.fn(), rollback: vi.fn(), replace: vi.fn(),
  user: { value: { permissionGrants: [{ permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'orders' }] } },
  session: null as unknown as import('vue').Ref<string>,
  route: { query: {} },
}))
vi.mock('@/api/registry', () => ({ listCapabilityChanges: mocks.list, reviewCapabilityDiffItem: mocks.review, rollbackCapabilityDiffItem: mocks.rollback }))
vi.mock('@/auth/platformSession', async () => {
  mocks.session = (await import('vue')).ref('session')
  return { platformSessionUser: mocks.user, platformSessionId: mocks.session }
})
vi.mock('vue-router', () => ({ useRoute: () => mocks.route, useRouter: () => ({ replace: mocks.replace }) }))

const pending = { id: 1, snapshotId: 1, syncId: 's1', projectCode: 'orders', name: 'read', qualifiedName: 'orders:read', storageName: 'orders_read', changeType: 'CHANGED', reviewStatus: 'PENDING', rollbackAvailable: false, impactJson: JSON.stringify({ reason: '返回结构变化', currentCandidate: true, sourceAvailability: 'CONTRACT_DRIFT', runtimeEvidence: 'PARTIAL', references: [], candidate: { title: '查询订单' } }), fieldDiffJson: '[]' }
const response = (records = [pending]) => ({ data: { records, total: records.length, pending: records.length, current: 1, size: 20, automated: 0 } })
let wrapper: ReturnType<typeof mount> | undefined
function start(projectCode = 'orders') { wrapper = mount(CapabilityReviewPanel, { props: { projectCode }, attachTo: document.body, global: { plugins: [ElementPlus] } }); return wrapper }
function button(text: string) { return Array.from(document.querySelectorAll('button')).reverse().find(button => button.textContent?.trim() === text) as HTMLButtonElement }
beforeEach(() => { vi.clearAllMocks(); mocks.route = reactive({ query: {} }); mocks.replace.mockResolvedValue(undefined); mocks.list.mockResolvedValue(response()); mocks.user.value.permissionGrants = [{ permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'orders' }] })
afterEach(() => { wrapper?.unmount(); ElMessage.closeAll(); document.body.innerHTML = '' })

describe('capability exception handling', () => {
  it('来源移除时按完整标识展示目录名，并在确认下线前保留方法标识', async () => {
    mocks.route.query = { changeMethod: pending.qualifiedName }
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.list.mockResolvedValueOnce(response([{ ...pending, changeType: 'DELETED', impactJson: '{"currentCandidate":true,"sourceAvailability":"SOURCE_MISSING"}' }]))
    const view = start()
    await view.setProps({ methodTitles: new Map([['orders:readMore', '查看详情'], ['orders:read', '查询订单']]) })
    await flushPromises()
    expect(view.get('.detail-heading h3').text()).toBe('查询订单')
    expect(view.get('.detail-identity code').text()).toBe('orders:read')
    button('确认下线').click()
    await flushPromises()
    expect(document.querySelector('.decision-context strong')?.textContent).toBe('查询订单')
    expect(document.querySelector('.decision-context')?.textContent).toContain('永久删除该能力及其版本和变更记录，无法恢复')
    expect(mocks.review).not.toHaveBeenCalled()
  })

  it('旧服务返回的已确认下线记录不再展示或允许恢复，保留在用方法的处理记录', async () => {
    mocks.route.query = { changes: 'history' }
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.list.mockResolvedValueOnce(response([
      { ...pending, changeType: 'DELETED', reviewStatus: 'APPLIED', rollbackAvailable: true },
      { ...pending, id: 2, qualifiedName: 'orders:other', reviewStatus: 'APPLIED' },
    ]))
    const view = start()
    await flushPromises()
    expect(view.findAll('.review-cards article')).toHaveLength(1)
    expect(view.text()).not.toContain('orders:read')
    expect(view.text()).toContain('orders:other')
  })

  it('连续确认多项变化时只保留一条成功提示', async () => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    const next = { ...pending, id: 2, qualifiedName: 'orders:readMore' }
    mocks.list.mockResolvedValueOnce(response([pending, next])).mockResolvedValueOnce(response([next])).mockResolvedValueOnce(response([]))
    mocks.review.mockResolvedValueOnce({ data: { ...pending, reviewStatus: 'APPLIED' } })
      .mockResolvedValueOnce({ data: { ...next, reviewStatus: 'APPLIED' } })
    start()
    await flushPromises()
    for (let i = 0; i < 2; i++) {
      document.querySelector<HTMLButtonElement>('.review-cards article button')!.click()
      await flushPromises()
      button('接受变化').click()
      await flushPromises()
      button('接受变化').click()
      await flushPromises()
    }
    expect(mocks.review.mock.calls.map(call => call[1])).toEqual([1, 2])
    expect(document.querySelectorAll('.el-message--success')).toHaveLength(1)
    expect(document.body.textContent).toContain('处理结果已保存')
  })

  it('按完整方法标识精确加载，单项待办直达详情，处理后不自动重开', async () => {
    mocks.route.query = { changeMethod: pending.qualifiedName }
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.list.mockResolvedValue({ data: { ...response().data, pending: 23 } })
    const view = start()
    await flushPromises()
    expect(mocks.list).toHaveBeenCalledWith('orders', { state: 'PENDING', current: 1, keyword: '', size: 20, qualifiedName: 'orders:read' })
    expect(view.get('.review-summary').text()).toContain('仅显示业务方法 orders:read 的待处理变化')
    expect(view.get('.review-tabs').text()).not.toContain('23')
    expect(view.emitted('summaryChange')?.slice(-1)).toEqual([[{ state: 'ready', pending: 23, attention: 23 }]])
    expect(document.body.textContent).toContain('接受变化前请确认调用方已适配')
    button('接受变化').click()
    await flushPromises()
    mocks.review.mockResolvedValueOnce({ data: { ...pending, reviewStatus: 'APPLIED' } })
    button('接受变化').click()
    await flushPromises()
    expect(mocks.review).toHaveBeenCalledWith('orders', 1, { action: 'APPLY', note: undefined })
    expect(view.emitted('catalogChange')).toHaveLength(1)
    expect(view.emitted('close')).toHaveLength(1)
    expect(document.querySelector('.change-detail')).toBeNull()
    expect(mocks.list).toHaveBeenCalledTimes(1)
  })

  it('单项处理记录不自动展开、不复用待确认文案，切换页签始终保留方法范围', async () => {
    mocks.route.query = { changes: 'history', changeMethod: 'orders:read' }
    const reason = '请确认该能力的业务用途与读写行为后纳入目录'
    const record = { ...pending, changeType: 'ADDED', reviewStatus: 'APPLIED', reviewNote: reason,
      impactJson: JSON.stringify({ reason, sourceAvailability: 'CONTRACT_DRIFT', candidate: { sideEffect: 'WRITE' } }) }
    mocks.list.mockResolvedValueOnce(response([record]))
    const view = start()
    await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PROCESSED', qualifiedName: 'orders:read' })
    expect(view.text()).toContain('已将该业务方法纳入目录')
    expect(document.querySelector('.change-detail')).toBeNull()
    button('查看详情').click()
    await flushPromises()
    expect(document.body.textContent).not.toContain('请确认')
    expect(document.body.textContent).not.toContain('相关调用已暂停')
    button('返回列表').click()
    await flushPromises()
    await view.get('input[type="radio"][value="PENDING"]').setValue(true)
    await flushPromises()
    expect(mocks.replace.mock.lastCall?.[0].query.changeMethod).toBe('orders:read')
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PENDING', qualifiedName: 'orders:read' })
  })

  it.each([{ ...pending, qualifiedName: 'orders:readMore' }, { ...pending, projectCode: 'other' }])(
    '旧后端返回错方法或项目时不显示记录也不允许操作 %o', async row => {
      mocks.route.query = { changeMethod: 'orders:read' }
      mocks.list.mockResolvedValueOnce(response([row]))
      const view = start()
      await flushPromises()
      expect(view.text()).toContain('支持按方法精确查询')
      expect(document.body.textContent).not.toContain('查询订单')
      expect(button('查看详情')).toBeUndefined()
    },
  )

  it.each([{ changeMethod: ['orders:read', 'orders:delete'] }, { changeMethod: '' }])('错误的单项范围不能降级到整个项目 %o', async query => {
    mocks.route.query = query
    const view = start()
    await flushPromises()
    expect(mocks.list).not.toHaveBeenCalled()
    expect(view.text()).toContain('业务方法标识与当前项目不匹配')
  })

  it('处理记录不允许把状态错配的待办当成历史展示', async () => {
    mocks.route.query = { changeMethod: 'orders:read', changes: 'history' }
    const view = start()
    await flushPromises()
    expect(view.text()).toContain('与当前处理状态不匹配')
    expect(button('查看详情')).toBeUndefined()
  })

  it('只能在已接受且明确允许恢复的历史项中二次确认恢复目录', async () => {
    mocks.route.query = { changeMethod: 'orders:read', changes: 'history' }
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.list.mockResolvedValueOnce(response([{ ...pending, reviewStatus: 'APPLIED', rollbackAvailable: true }]))
    const view = start()
    await flushPromises()
    button('查看详情').click()
    await flushPromises()
    expect(button('接受变化')).toBeUndefined()
    button('恢复上次目录定义').click()
    await flushPromises()
    expect(mocks.rollback).not.toHaveBeenCalled()
    mocks.list.mockResolvedValueOnce(response([{ ...pending, reviewStatus: 'ROLLED_BACK' }]))
    mocks.rollback.mockResolvedValueOnce({ data: { ...pending, reviewStatus: 'ROLLED_BACK' } })
    button('恢复上次目录定义').click()
    await flushPromises()
    expect(mocks.rollback).toHaveBeenCalledWith('orders', 1, { note: undefined })
    expect(view.text()).toContain('已恢复接受本次变化前的目录定义')
    expect(view.emitted('catalogChange')).toHaveLength(1)
  })

  it('切换方法时撤销旧确认，旧操作晚返回不影响当前方法', async () => {
    mocks.route.query = { changeMethod: 'orders:read' }
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    let finish!: () => void
    mocks.review.mockImplementationOnce(() => new Promise<void>(resolve => { finish = resolve }))
    const view = start()
    await flushPromises()
    button('接受变化').click()
    await flushPromises()
    button('接受变化').click()
    await flushPromises()
    mocks.list.mockResolvedValueOnce(response([]))
    mocks.route.query = { changeMethod: 'orders:other', changes: 'history' }
    await flushPromises()
    finish()
    await flushPromises()
    expect(view.emitted('catalogChange')).toBeUndefined()
    expect(mocks.list).toHaveBeenCalledTimes(2)
    expect(view.get('.review-summary').text()).toContain('orders:other 的处理记录')
    expect(document.body.textContent).not.toContain('查询订单')
    expect(document.body.textContent).not.toContain('处理结果已保存')
  })

  it('同一项目切换登录会话后不会显示上个账号的待办', async () => {
    let finish!: (value: ReturnType<typeof response>) => void
    mocks.list.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const view = start()
    await flushPromises()
    mocks.list.mockResolvedValueOnce(response([]))
    mocks.session.value = 'new-session'
    await flushPromises()
    finish(response())
    await flushPromises()
    expect(view.text()).not.toContain('查询订单')
    expect(view.text()).toContain('目前没有需要你处理的变化')
  })
  it.each(['{}', '{', '{"currentCandidate":false}'])('缺失或过期候选不能勾选和提交 %s', async impactJson => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.list.mockResolvedValueOnce(response([{ ...pending, impactJson }]))
    const view = start(); await flushPromises()
    expect(view.findAll('.review-cards input[type="checkbox"]:not(:disabled)')).toHaveLength(0)
    button('查看详情').click(); await flushPromises()
    expect(view.text()).toContain('未能确认当前候选')
    expect(button('接受变化')).toBeUndefined()
    expect(mocks.review).not.toHaveBeenCalled()
  })
  it('错误项目回执不能标记为成功', async () => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.review.mockResolvedValueOnce({ data: { ...pending, projectCode: 'other', reviewStatus: 'APPLIED' } })
    const view = start(); await flushPromises()
    button('查看详情').click(); await flushPromises()
    button('接受变化').click(); await flushPromises()
    button('接受变化').click(); await flushPromises()
    expect(view.emitted('catalogChange')).toBeUndefined()
    expect(document.body.textContent).toContain('处理回执与当前记录不符')
  })
  it('restores a bookmarked history view in the active panel', async () => {
    const view = start(); await flushPromises()
    expect(view.find('.review-table').exists()).toBe(true)
    mocks.route.query = { changes: 'history', changeSearch: '订单', changePage: '2' }
    mocks.list.mockResolvedValue({ data: { ...response().data, total: 100 } })
    await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PROCESSED', keyword: '订单', current: 2 })
  })
  it('does not create work or load records without a project', async () => {
    start(''); await flushPromises(); expect(mocks.list).not.toHaveBeenCalled(); expect(document.body.textContent).toContain('选择项目，查看需要确认的变化')
  })

  it('shows the business name and incomplete evidence without giving read-only users decision actions', async () => {
    start(); await flushPromises(); button('查看详情').click(); await flushPromises()
    expect(document.body.textContent).toContain('查询订单'); expect(document.body.textContent).toContain('不能据此判断没有影响')
    expect(button('接受变化')).toBeUndefined(); expect(button('恢复上次目录定义')).toBeUndefined()
  })

  it('discards a late response from the previous project', async () => {
    let resolveOld!: (value: ReturnType<typeof response>) => void
    mocks.list.mockImplementationOnce(() => new Promise(resolve => { resolveOld = resolve }))
    start(); await flushPromises(); mocks.list.mockResolvedValueOnce(response([])); await wrapper!.setProps({ projectCode: 'other' }); await flushPromises()
    resolveOld(response()); await flushPromises()
    expect(document.body.textContent).not.toContain('查询订单'); expect(document.body.textContent).toContain('目前没有需要你处理的变化')
  })

  it('does not use a write grant from another project', async () => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'other' }]
    start(); await flushPromises(); button('查看详情').click(); await flushPromises(); expect(button('接受变化')).toBeUndefined()
  })

  it('keeps the decision open after failure and prevents duplicate submissions', async () => {
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    let reject!: (error: Error) => void; mocks.review.mockImplementation(() => new Promise((_resolve, failure) => { reject = failure }))
    start(); await flushPromises(); button('查看详情').click(); await flushPromises(); button('接受变化').click(); await flushPromises()
    button('接受变化').click(); button('接受变化').click(); await flushPromises(); expect(mocks.review).toHaveBeenCalledTimes(1)
    reject(new Error('该变化已被新的来源观察替代')); await flushPromises(); expect(document.body.textContent).toContain('该变化已被新的来源观察替代')
    expect(document.querySelectorAll('[role="dialog"]').length).toBeGreaterThan(0)
  })

  it('restores URL filters without the search debounce resetting the restored page', async () => {
    mocks.list.mockResolvedValue({ data: { ...response().data, total: 100 } }); start(); await flushPromises()
    mocks.route.query = { changes: 'history', changeSearch: '订单', changePage: '3' }; await flushPromises()
    await new Promise(resolve => setTimeout(resolve, 350)); await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PROCESSED', keyword: '订单', current: 3 })
  })

  it('shows the current empty state and lets users inspect processing history', async () => {
    mocks.list.mockResolvedValue(response([]))
    const view = start(); await flushPromises()
    expect(view.get('.review-empty[role="status"]').text()).toContain('目前没有需要你处理的变化')
    expect(view.find('.review-summary').exists()).toBe(true)
    expect(view.find('input[placeholder="搜索能力名称或标识"]').exists()).toBe(true)
    const history = view.findAll('input[type="radio"]').find(input => input.attributes('value') === 'PROCESSED')!
    await history.setValue(true); await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PROCESSED' })
    expect(view.get('.review-empty').text()).toContain('暂无处理记录')
    button('刷新').click(); await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ state: 'PROCESSED' })
  })

  it('lets users clear a no-results state and reload the unfiltered changes', async () => {
    mocks.route.query = { changeSearch: '不存在' }
    mocks.list.mockResolvedValue(response([]))
    const view = start(); await flushPromises()
    expect(view.get('.review-empty').text()).toContain('没有匹配的变化')
    mocks.list.mockResolvedValue(response())
    button('清除搜索').click()
    await new Promise(resolve => setTimeout(resolve, 350)); await flushPromises()
    expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ keyword: '', current: 1 })
    expect(view.text()).toContain('查询订单')
    expect(view.find('.review-empty').exists()).toBe(false)
  })

  it('keeps a read error distinct from a successful empty result and offers retry', async () => {
    mocks.list.mockRejectedValueOnce(new Error('读取超时'))
    const view = start(); await flushPromises()
    expect(view.get('.review-empty[role="alert"]').text()).toContain('读取超时')
    expect(view.text()).not.toContain('目前没有需要你处理的变化')
    mocks.list.mockResolvedValue(response([]))
    button('重新加载').click(); await flushPromises()
    expect(view.find('[role="alert"]').exists()).toBe(false)
    expect(view.get('.review-empty[role="status"]').text()).toContain('目前没有需要你处理的变化')
  })

})

describe('批量处理契约变化', () => {
  const pageCheck = '.review-batch input[type="checkbox"]'
  const cardCheck = '.review-cards article input[type="checkbox"]'
  const rows = (count: number) => Array.from({ length: count }, (_, index) => ({
    ...pending, id: count - index, qualifiedName: `orders:read${count - index}`,
  }))
  function paged(records: ReturnType<typeof rows>) {
    mocks.list.mockImplementation((_code, { current, size }) => ({ data: {
      ...response(records).data, pending: 478, current, size,
      records: records.slice((current - 1) * size, current * size),
    } }))
  }
  beforeEach(() => {
    mocks.session.value = 'review-session'
    mocks.user.value.permissionGrants = [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }]
    mocks.review.mockReset()
  })

  it.each(['只读', '历史'])('%s列表不显示批量处理入口', async mode => {
    if (mode === '只读') mocks.user.value.permissionGrants[0].permissionCode = 'platform:read'
    else {
      mocks.route.query = { changes: 'history' }
      mocks.list.mockResolvedValue(response([{ ...pending, reviewStatus: 'APPLIED' }]))
    }
    const view = start(); await flushPromises()
    expect(view.find('.review-cards article').exists()).toBe(true)
    expect(view.find('.review-batch, .review-content input[type="checkbox"]').exists()).toBe(false)
  })

  it('按搜索结果跨页全选，卡片与表格共享勾选，排除单项后只忽略剩余项', async () => {
    const records = rows(51)
    mocks.route.query = { changeSearch: '订单' }
    paged(records)
    const view = start(); await flushPromises()
    button('全选搜索结果 51 项').click(); await flushPromises()
    expect(mocks.list.mock.calls.slice(-2).map(call => call[1])).toEqual([1, 2].map(current =>
      expect.objectContaining({ state: 'PENDING', keyword: '订单', current, size: 50 })))
    expect(view.get('.review-batch').text()).toContain('已选 51 项')
    await view.get('.review-pagination .btn-next').trigger('click'); await flushPromises()
    expect((view.get(cardCheck).element as HTMLInputElement).checked).toBe(true)
    const excluded = records[20].id
    await view.get(cardCheck).setValue(false)
    expect((view.get('.review-table tbody input[type="checkbox"]').element as HTMLInputElement).checked).toBe(false)
    expect(view.get('.review-batch').text()).toContain('已选 50 项')
    button('批量忽略').click(); await flushPromises()
    expect(mocks.review).not.toHaveBeenCalled()
    mocks.review.mockImplementation((_code, id) => ({ data: { ...records.find(row => row.id === id), reviewStatus: 'IGNORED' } }))
    paged([records[20]])
    button('确认忽略').click(); await flushPromises()
    const ids = mocks.review.mock.calls.map(call => call[1])
    expect(ids).toHaveLength(50)
    expect(new Set(ids)).toEqual(new Set(records.map(row => row.id).filter(id => id !== excluded)))
    expect(mocks.review.mock.calls.every(([code, , body]) => code === 'orders' && body.action === 'IGNORE')).toBe(true)
    expect(view.emitted('catalogChange')).toHaveLength(1)
  })

  it('全选时第二页返回重复记录，不能把不完整的结果当成全选', async () => {
    const records = rows(51)
    paged(records)
    const view = start(); await flushPromises()
    records[50] = records[0]
    button('全选 51 项').click(); await flushPromises()
    expect(view.get('.review-batch').text()).not.toMatch(/已选 [1-9]/)
    expect(mocks.review).not.toHaveBeenCalled()
  })

  it('手选跨页保留，取消确认不提交，单项接受后只移除对应勾选', async () => {
    const records = rows(21)
    paged(records)
    const view = start(); await flushPromises()
    await view.get(cardCheck).setValue(true)
    await view.get('.review-pagination .btn-next').trigger('click'); await flushPromises()
    await view.get(pageCheck).setValue(true)
    expect(view.get('.review-batch').text()).toContain('已选 2 项')
    button('批量接受').click(); await flushPromises()
    button('取消').click(); await flushPromises()
    expect(mocks.review).not.toHaveBeenCalled()
    button('查看详情').click(); await flushPromises()
    button('接受变化').click(); await flushPromises()
    mocks.review.mockResolvedValueOnce({ data: { ...records.pop(), reviewStatus: 'APPLIED' } })
    button('接受变化').click(); await flushPromises()
    expect(mocks.review).toHaveBeenCalledTimes(1)
    expect(mocks.list.mock.lastCall?.[1].current).toBe(1)
    expect(mocks.replace.mock.lastCall?.[0].query.changePage).toBeUndefined()
    expect(view.get('.review-batch').text()).toContain('已选 1 项')
    expect((view.get(cardCheck).element as HTMLInputElement).checked).toBe(true)
  })

  it('切换到处理记录撤销批量确认，返回待处理不沿用勾选', async () => {
    const view = start(); await flushPromises()
    await view.get(pageCheck).setValue(true)
    button('批量忽略').click(); await flushPromises()
    mocks.list.mockResolvedValueOnce(response([]))
    mocks.route.query = { changes: 'history' }
    await flushPromises()
    expect(button('确认忽略')).toBeUndefined()
    mocks.route.query = {}
    await flushPromises()
    expect((view.get(pageCheck).element as HTMLInputElement).checked).toBe(false)
    expect(mocks.review).not.toHaveBeenCalled()
  })

  it('全选本页跳过失效候选，确认下线数量和说明后串行提交，单项冲突不阻断其他项', async () => {
    const [removed, changed, stale] = rows(3)
    removed.changeType = 'DELETED'
    stale.impactJson = '{"currentCandidate":false}'
    mocks.list.mockResolvedValueOnce(response([removed, changed, stale])).mockResolvedValue(response([removed, stale]))
    let reject!: (reason: unknown) => void
    mocks.review.mockImplementationOnce(() => new Promise((_resolve, failure) => { reject = failure }))
      .mockResolvedValueOnce({ data: { ...changed, reviewStatus: 'APPLIED' } })
    const view = start(); await flushPromises()
    await view.get(pageCheck).setValue(true)
    expect(view.get('.review-batch').text()).toContain('已选 2 项')
    button('批量接受').click(); await flushPromises()
    expect(document.querySelector('.batch-dialog')?.textContent).toMatch(/下线\s*1\s*项/)
    expect(document.querySelector('.batch-dialog')?.textContent).toContain('无法恢复')
    const note = document.querySelector<HTMLTextAreaElement>('.batch-dialog textarea')!
    note.value = '  已核对调用方  '
    note.dispatchEvent(new Event('input'))
    await flushPromises()
    const confirm = button('确认接受')
    confirm.click(); confirm.click(); await flushPromises()
    expect(mocks.review).toHaveBeenCalledTimes(1)
    reject({ response: { status: 400, data: { message: '该变化已被替代' } } }); await flushPromises()
    expect(mocks.review.mock.calls).toEqual([removed, changed].map(row =>
      ['orders', row.id, { action: 'APPLY', note: '已核对调用方' }]))
    expect(document.body.textContent).toContain('该变化已被替代')
    expect(view.emitted('catalogChange')).toHaveLength(1)
  })

  it('清空选择或更改搜索时立即撤销已有勾选', async () => {
    const view = start(); await flushPromises()
    await view.get(pageCheck).setValue(true)
    button('清空选择').click(); await flushPromises()
    expect((view.get(cardCheck).element as HTMLInputElement).checked).toBe(false)
    await view.get(cardCheck).setValue(true)
    await view.get('.review-search input').setValue('其他订单')
    expect(view.text()).not.toContain('已选 1 项')
  })

  it('跨页读取时切换搜索不会勾选旧结果', async () => {
    const records = rows(51)
    paged(records)
    const view = start(); await flushPromises()
    let finish!: () => void
    mocks.list.mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve({ data: { ...response(records.slice(0, 50)).data, size: 50, total: 51 } })
    }))
    button('全选 51 项').click(); await flushPromises()
    // Observe the stale page completion separately from the debounced new search.
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      await view.get('.review-search input').setValue('新项目')
      finish(); await flushPromises()
      expect(mocks.list).toHaveBeenCalledTimes(2)
      expect(view.text()).not.toContain('已选 51 项')
      await vi.advanceTimersByTimeAsync(300)
      expect(mocks.list).toHaveBeenCalledTimes(3)
      expect(mocks.list.mock.lastCall?.[1]).toMatchObject({ keyword: '新项目', current: 1 })
      expect(view.text()).not.toContain('已选 51 项')
    } finally {
      vi.useRealTimers()
    }
  })

  it.each(['中途停止', '回执不匹配', '请求超时'])('%s时保留剩余勾选，不自动重发', async mode => {
    const records = rows(3)
    mocks.list.mockResolvedValueOnce(response(records)).mockResolvedValue(response(records.slice(1)))
    let finish!: () => void
    mocks.review.mockImplementationOnce(() => new Promise((resolve, reject) => {
      finish = () => mode === '请求超时' ? reject(new Error('超时'))
        : resolve({ data: { ...records[mode === '中途停止' ? 0 : 1], reviewStatus: 'APPLIED' } })
    }))
    const view = start(); await flushPromises()
    await view.get(pageCheck).setValue(true)
    button('批量接受').click(); await flushPromises()
    button('确认接受').click(); await flushPromises()
    if (mode === '中途停止') button('停止后续处理').click()
    finish(); await flushPromises()
    expect(mocks.review).toHaveBeenCalledTimes(1)
    expect(view.get('.review-batch').text()).toContain('已选 2 项')
    expect(view.get('.batch-result').text()).toContain('未提交 2 项')
    if (mode !== '中途停止') expect(view.get('.batch-result').text()).toContain('请先核对处理记录')
  })

  it('批量处理中切换账号，旧请求返回后不再发送剩余决定', async () => {
    const records = rows(2)
    mocks.list.mockResolvedValueOnce(response(records)).mockResolvedValue(response([]))
    let finish!: () => void
    mocks.review.mockImplementationOnce(() => new Promise(resolve => {
      finish = () => resolve({ data: { ...records[0], reviewStatus: 'IGNORED' } })
    }))
    const view = start(); await flushPromises()
    await view.get(pageCheck).setValue(true)
    button('批量忽略').click(); await flushPromises()
    button('确认忽略').click(); await flushPromises()
    mocks.session.value = 'other-account'; await flushPromises()
    finish(); await flushPromises()
    expect(mocks.review).toHaveBeenCalledTimes(1)
    expect(view.emitted('catalogChange')).toBeUndefined()
    expect(view.text()).toContain('目前没有需要你处理的变化')
  })
})
