import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElMessage } from 'element-plus'
import InternalToolAccessDialog from './InternalToolAccessDialog.vue'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'

const http = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn(), post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: http }))
const workspace = {
  projectCode: 'erp',
  projectName: '企业应用',
  projectId: 81,
  modules: [
    { moduleKey: 'orders', name: '订单', status: 'ACTIVE' },
    { moduleKey: 'other', name: '其他', status: 'ACTIVE' },
  ],
  resources: [
    { subjectType: 'HTTP_API', qualifiedName: 'erp:query', title: '库存', riskLevel: 'READ', status: 'ACCEPTED' },
    {
      subjectType: 'BUSINESS_METHOD',
      qualifiedName: 'order.update',
      title: '改订单',
      riskLevel: 'WRITE',
      primaryModuleKey: 'orders',
      status: 'ACCEPTED',
      methodEnabled: true,
      sourceAvailability: 'READY',
    },
    { subjectType: 'PAGE', qualifiedName: 'erp:home', title: '首页' },
  ],
} as unknown as ResourceWorkspace
const apps = [
  { kind: 'AGENT', id: 'a-1', name: '订单助手' },
  { kind: 'WORKFLOW', id: 'f-2', name: '查询流程' },
]
const start = {
  writeGrants: [],
  allowProject: false,
  applications: [],
  projectCode: 'erp',
  projectId: 81,
  enabled: false,
  pagesEnabled: false,
  operations: [],
  revision: 3,
  writeApprovalRequired: true,
}
const path = '/api/registry/projects/erp/internal-tools'
const read = {
  sourceKind: 'HTTP_API',
  sourceRef: 'erp:query',
  name: '查询库存',
  riskLevel: 'READ',
  available: true,
  version: 'a'.repeat(64),
}
const write = {
  sourceKind: 'CAPABILITY',
  sourceRef: 'order.update',
  name: '更新订单',
  riskLevel: 'WRITE',
  available: true,
  version: 'b'.repeat(64),
}
const review = {
  projectCode: 'erp',
  projectId: 81,
  revision: 3,
  operations: [read],
  reviewDigest: 'c'.repeat(64),
}

let wrapper: VueWrapper

async function open(writable = true, data: unknown = start, resources = workspace, scope = '') {
  http.get.mockResolvedValueOnce({ data })
  if (writable) http.get.mockResolvedValueOnce({ data: apps })
  wrapper = mount(InternalToolAccessDialog, {
    props: { workspace: resources, writable, scope },
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppDrawer: {
          template: '<aside open><header><slot name="header" title-id="t" title-class="tc"/></header><slot/><slot name="footer"/></aside>',
        },
        LiquidGlassButton: { template: '<button type="button"><slot/></button>' },
        LiquidGlassInput: true,
      },
    },
  })
  await flushPromises()
}

async function click(label: string) {
  const btn = wrapper.findAll('button').find(button => button.text().replace(/\s+/g, ' ').trim() === label)
  if (!btn) throw new Error(`Button not found: ${label}; available: ${wrapper.findAll('button').map(b => b.text().trim()).join(' | ')}`)
  await btn.trigger('click')
  await flushPromises()
}

async function toggleMaster(value: boolean) {
  const sw = wrapper.getComponent({ name: 'ElSwitch' })
  sw.vm.$emit('update:modelValue', value)
  await flushPromises()
}

async function filterOperation(value: string) {
  const selects = wrapper.get('.scope-filters').findAllComponents({ name: 'LiquidGlassSelect' })
  selects[1].vm.$emit('update:modelValue', value)
  await flushPromises()
}

function railSelects() {
  return wrapper.get('.rail-column').findAllComponents({ name: 'ElSelect' })
}

async function clickSelectAll() {
  await wrapper.get('.select-all-btn').trigger('click')
  await flushPromises()
}

async function openWriteBuilder() {
  const trigger = wrapper.get('.collapse-trigger')
  if (trigger.attributes('aria-expanded') !== 'true') {
    await trigger.trigger('click')
    await flushPromises()
  }
  const addBtn = wrapper.findAll('button').find(b => b.text().trim() === '+ 添加特批')
  if (addBtn) {
    await addBtn.trigger('click')
    await flushPromises()
  }
}

async function enableFingerprints() {
  await wrapper.get('.fingerprint-toggle input').setValue(true)
  await flushPromises()
}

afterEach(() => {
  wrapper.unmount()
  vi.resetAllMocks()
  ElMessage.closeAll()
})

describe('能力开放配置抽屉', () => {
  it('不可逆写入保留在清单中，不参与全选也不能单项勾选', async () => {
    const restricted = { ...workspace.resources[1]!, qualifiedName: 'destroy', riskLevel: 'IRREVERSIBLE' }
    await open(
      true,
      { ...start, enabled: true, allowProject: true },
      { ...workspace, resources: [...workspace.resources, restricted] },
    )
    expect(wrapper.text()).toContain('自动跳过 1 项高危不可开放')
    expect(wrapper.findAll<HTMLInputElement>('.operations input')[2].element.disabled).toBe(true)
    await filterOperation('WRITE')
    await clickSelectAll()
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [write] } })
    await click('下一步：确认变更')
    expect(http.post.mock.calls[0][1].operations).toEqual([{ sourceKind: write.sourceKind, sourceRef: write.sourceRef }])
  })

  it('一次列出全部核对问题，仅在用户操作后排除新增问题项，保留原授权并重新核对', async () => {
    await open(true, { ...start, enabled: true, allowProject: true, operations: [read] })
    await filterOperation('WRITE')
    await clickSelectAll()
    const data = {
      code: 'INTERNAL_TOOL_REVIEW_BLOCKED',
      selectedCount: 2,
      blockedCount: 2,
      issues: [{ ...read, message: '来源已变化' }, { ...write, message: '写入版本未知' }],
    }
    http.post.mockRejectedValueOnce({ response: { status: 422, data } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('来源已变化')
    expect(wrapper.text()).toContain('写入版本未知')
    expect(wrapper.get('.scope-summary__total').text()).toContain('2')
    expect(wrapper.text()).not.toContain('确认并生效')
    await click('一键剔除异常新增（1）')
    expect(wrapper.get('.scope-summary__total').text()).toContain('1')
    expect(wrapper.text()).not.toContain('一键剔除异常新增')
    expect(http.post).toHaveBeenCalledTimes(1)
    http.post.mockResolvedValueOnce({ data: review })
    await click('下一步：确认变更')
    expect(http.post.mock.calls[1][1].operations).toEqual([{ sourceKind: read.sourceKind, sourceRef: read.sourceRef }])
    expect(wrapper.text()).toContain('确认并生效')
    expect(wrapper.text()).not.toContain('来源已变化')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('跨页全选 470 个写入，保留已有只读和版本，核对整批后才能保存且不产生独立写授权', async () => {
    const operations = Array.from({ length: 470 }, (_, i) => ({ ...write, sourceRef: 'erp:update' + i, name: '更新' + i }))
    const updates = operations.map(op => ({ ...workspace.resources[1]!, qualifiedName: op.sourceRef, title: op.name }))
    const data = { ...start, enabled: true, allowProject: true, operations: [read] }
    await open(true, data, { ...workspace, resources: [workspace.resources[0]!, ...updates] })
    await filterOperation('WRITE')
    expect(wrapper.get('.select-all-btn').text()).toContain('新增 470 项')
    await clickSelectAll()
    expect(wrapper.get('.scope-summary__total').text()).toContain('471')
    expect(http.post).not.toHaveBeenCalled()
    const all = [read, ...operations]
    const command = {
      ...start,
      enabled: true,
      allowProject: true,
      operations: all.map(({ sourceKind, sourceRef }) => ({ sourceKind, sourceRef })),
    }
    http.post.mockResolvedValueOnce({ data: { ...review, operations: all } })
    await click('下一步：确认变更')
    expect(http.post).toHaveBeenCalledWith(path + '/preview', expect.objectContaining({
      operations: command.operations,
      writeGrants: [],
      applications: [],
    }), expect.any(Object))
    expect(wrapper.get('.write-confirm').text()).toContain('订单 470 项')
    await click('本次批量修改（470）')
    expect(wrapper.findAll('.operations > .op-row')).toHaveLength(50)
    expect(wrapper.get('.operations').text()).not.toContain('库存')
    await click('确认并生效')
    expect(http.put).not.toHaveBeenCalled()
    await wrapper.get('.write-confirm input').setValue(true)
    await click('返回修改')
    http.post.mockResolvedValueOnce({ data: { ...review, operations: all } })
    await click('下一步：确认变更')
    expect(wrapper.get<HTMLInputElement>('.write-confirm input').element.checked).toBe(false)
    await wrapper.get('.write-confirm input').setValue(true)
    http.put.mockResolvedValueOnce({ data: { ...data, revision: 4, operations: all } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({
      operations: command.operations,
      reviewDigest: review.reviewDigest,
      writeGrants: [],
      applications: [],
    }), expect.any(Object))
    expect(wrapper.emitted('close')).toHaveLength(1)
  }, 30000)

  it('按主归属和关键词全选，排除异常来源，翻页后单独取消，撤销不影响原授权和手动选择', async () => {
    const op = workspace.resources[1]!
    const operations = Array.from({ length: 52 }, (_, i) => ({ ...op, title: '采购' + i, qualifiedName: 'po.' + i }))
    await open(
      true,
      { ...start, enabled: true, allowProject: true, operations: [read] },
      {
        ...workspace,
        resources: [
          workspace.resources[0]!,
          op,
          ...operations,
          { ...op, qualifiedName: 'other', title: '采购转发', primaryModuleKey: 'other', referenceModuleKeys: ['orders'] },
          { ...op, qualifiedName: 'unknown', title: '采购查询', riskLevel: 'UNKNOWN' },
          { ...op, qualifiedName: 'retired', title: '采购下线', status: 'REMOVED' },
          { ...op, qualifiedName: 'disabled', title: '采购停用', methodEnabled: false },
          { ...op, qualifiedName: 'missing', title: '采购缺失', sourceAvailability: 'SOURCE_MISSING' },
          { ...op, qualifiedName: 'pending', title: '采购待接纳', status: 'PENDING' },
        ],
      },
      'orders',
    )
    expect(wrapper.get('.select-all-btn').text()).toContain('新增 53 项')
    await wrapper.get('.operations input').setValue(true)
    wrapper.getComponent({ name: 'LiquidGlassInput' }).vm.$emit('update:modelValue', '采购')
    await flushPromises()
    expect(wrapper.text()).toContain('已跳过 4 项')
    expect(wrapper.get('.select-all-btn').text()).toContain('新增 52 项')
    await clickSelectAll()
    expect(wrapper.get('.select-all-btn').text()).toContain('取消全选当前结果')
    await wrapper.get('.el-pagination .btn-next').trigger('click')
    await flushPromises()
    await wrapper.get('.operations input').setValue(false)
    expect(wrapper.get('.scope-summary__total').text()).toContain('53')
    await click('撤销刚才操作')
    expect(wrapper.get('.scope-summary__total').text()).toContain('2')
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [read, write] } })
    await click('下一步：确认变更')
    expect(http.post.mock.calls[0][1].operations.map((o: { sourceRef: string }) => o.sourceRef)).toEqual([read.sourceRef, write.sourceRef])
    expect(wrapper.find('.write-confirm').exists()).toBe(false)
    await click('全部已开放（2）')
    expect(wrapper.text()).toContain('更新订单')
    expect(wrapper.text()).toContain('查询库存')
  })

  it('全选后可一键取消全选当前结果，并可通过撤销恢复', async () => {
    await open(true, { ...start, enabled: true, allowProject: true })
    await filterOperation('READ')
    await clickSelectAll()
    expect(wrapper.get('.scope-summary__total').text()).toContain('1')
    expect(wrapper.get('.select-all-btn').text()).toContain('取消全选当前结果')
    await clickSelectAll()
    expect(wrapper.get('.scope-summary__total').text()).toContain('0')
    await click('撤销刚才操作')
    expect(wrapper.get('.scope-summary__total').text()).toContain('1')
  })

  it('批量写入变为只读时不能流入其他接收应用', async () => {
    await open(true, { ...start, enabled: true, allowProject: true, operations: [read], applications: [apps[0]] })
    await filterOperation('WRITE')
    await clickSelectAll()
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [read, { ...write, riskLevel: 'READ' }] } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('已不是可修改功能')
    expect(wrapper.text()).not.toContain('确认并生效')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('只读角色无筛选全选入口；未授权本系统助手时全选不会选中写入', async () => {
    await open(true, { ...start, enabled: true })
    expect(wrapper.text()).toContain('未开本系统助手时仅可选查询类')
    await clickSelectAll()
    expect(wrapper.get('.metric-box__read').text()).toBe('1')
    expect(wrapper.get('.metric-box__write').text()).toBe('0')

    http.get.mockResolvedValueOnce({ data: { ...start, enabled: true, allowProject: true, operations: [read] } })
    await wrapper.setProps({ writable: false })
    await flushPromises()
    expect(wrapper.find('.select-all-btn').exists()).toBe(false)
    expect(wrapper.find('.scope-filters').exists()).toBe(false)
  })

  it('批量只读核对时发现写入，拒绝进入确认', async () => {
    await open(true, { ...start, enabled: true, allowProject: true })
    await filterOperation('READ')
    await clickSelectAll()
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [{ ...read, riskLevel: 'WRITE' }] } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('已不是仅查询功能')
    expect(wrapper.text()).not.toContain('确认并生效')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('跨页选择 2000 项只读操作，保留完整核对范围且不捎带写入和未知风险', async () => {
    const reads = Array.from({ length: 2000 }, (_, i) => ({ ...read, sourceRef: 'shop:read' + i, name: '读取' + i }))
    const resources = reads.map(row => ({ subjectType: 'HTTP_API', qualifiedName: row.sourceRef, title: row.name, riskLevel: 'READ', status: 'ACCEPTED' }))
    await open(true, { ...start, enabled: true, allowProject: true }, {
      ...workspace,
      resources: [...resources, workspace.resources[1], { ...workspace.resources[1], qualifiedName: 'unknown', riskLevel: 'UNKNOWN' }],
    } as ResourceWorkspace)
    expect(wrapper.findAll('.operations > .op-row')).toHaveLength(50)
    await filterOperation('READ')
    expect(wrapper.get('.select-all-btn').text()).toContain('新增 2000 项')
    await clickSelectAll()
    expect(wrapper.get('.scope-summary__total').text()).toContain('2,000')
    await wrapper.get('.el-pagination .btn-next').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('读取50')
    expect(wrapper.findAll<HTMLInputElement>('.operations input').every(input => input.element.checked)).toBe(true)
    http.post.mockResolvedValueOnce({ data: { ...review, operations: reads } })
    await click('下一步：确认变更')
    expect(http.post.mock.calls[0][1].operations).toEqual(reads.map(({ sourceKind, sourceRef }) => ({ sourceKind, sourceRef })))
    expect(wrapper.get('.metric-box__read').text()).toBe('2000')
    expect(wrapper.get('.metric-box__write').text()).toBe('0')
    expect(wrapper.text()).toContain('读取0')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('以服务端本次核对的风险和版本确认，保存只提交来源、范围和核对摘要', async () => {
    await open()
    await toggleMaster(true)
    await wrapper.get('.policy-group input[type=checkbox]').setValue(true)
    await click('下一步：确认变更')
    expect(wrapper.text()).not.toContain('确认并生效')
    const opInputs = wrapper.findAll('.operations input[type=checkbox]')
    expect(opInputs).toHaveLength(2)
    await opInputs[0].setValue(true)
    await opInputs[1].setValue(true)
    const operations = [{ sourceKind: 'HTTP_API', sourceRef: 'erp:query' }, { sourceKind: 'CAPABILITY', sourceRef: 'order.update' }]
    const command = { writeGrants: [], revision: 3, enabled: true, allowProject: true, applications: [], pagesEnabled: false, operations }
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [read, write] } })
    await click('下一步：确认变更')
    expect(http.post).toHaveBeenCalledWith(path + '/preview', command, expect.any(Object))
    expect(wrapper.text()).toContain('修改类操作必须审批')
    expect(wrapper.text()).toContain('更新订单')
    expect(wrapper.text()).not.toContain(write.version)
    await enableFingerprints()
    expect(wrapper.text()).toContain('技术版本指纹（SHA-256）：' + write.version)
    expect(wrapper.findAll<HTMLInputElement>('.operations input[type=checkbox]').every(row => row.element.disabled)).toBe(true)
    expect(http.put).not.toHaveBeenCalled()
    http.put.mockResolvedValueOnce({ data: { ...start, allowProject: true, enabled: true, operations: [read, write], revision: 4 } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, { ...command, reviewDigest: review.reviewDigest }, expect.any(Object))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('仅调整页面也展示来源最新风险，离开核对后作废摘要，冲突时不自动重试', async () => {
    await open(true, { ...start, allowProject: true, enabled: true, operations: [read] })
    await wrapper.get('.nested-option input[type=checkbox]').setValue(true)
    http.post.mockResolvedValueOnce({ data: review })
    await click('下一步：确认变更')
    await enableFingerprints()
    expect(wrapper.text()).toContain('技术版本指纹（SHA-256）：' + read.version)
    await click('返回修改')
    const changed = { ...read, version: 'd'.repeat(64), riskLevel: 'WRITE' }
    const digest = 'e'.repeat(64)
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [changed], reviewDigest: digest } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('可修改 · 需审批')
    expect(wrapper.text()).toContain('接口定义已更新')
    await enableFingerprints()
    expect(wrapper.text()).toContain('技术版本指纹（SHA-256）：' + changed.version)
    http.put.mockRejectedValueOnce({ response: { status: 409, data: { message: '授权版本已变化' } } })
    await click('确认并生效')
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledTimes(1)
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({ reviewDigest: digest, pagesEnabled: true }), expect.any(Object))
    expect(wrapper.text()).toContain('授权版本已变化')
    expect(wrapper.emitted('close')).toBeUndefined()
  })

  it.each([
    { projectId: 99 },
    { revision: 4 },
    { reviewDigest: '' },
    { operations: [write] },
    { operations: [{ ...read, available: false }] },
    { operations: [{ ...read, version: undefined }] },
    { operations: [{ ...read, inputDefaults: { revision: 1, contractHash: read.version } }] },
  ])('核对结果与当前范围不一致时拒绝确认 %o', async invalid => {
    await open(true, { ...start, allowProject: true, enabled: true, operations: [read] })
    http.post.mockResolvedValueOnce({ data: { ...review, ...invalid } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('无法核对当前操作版本')
    expect(wrapper.text()).not.toContain('确认并生效')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('显示项目员工默认参数的字段和修订，拒绝与核对结果不一致的回读', async () => {
    await open(true, { ...start, allowProject: true, enabled: true, operations: [read] })
    const inputDefaults = { revision: 6, contractHash: read.version, fields: [{ key: 'range', label: '查询时间' }] }
    http.post.mockResolvedValueOnce({ data: { ...review, operations: [{ ...read, inputDefaults }] } })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('自动带入员工默认条件（修订 6）：查询时间')
    http.put.mockResolvedValueOnce({ data: { ...start, enabled: true, allowProject: true, revision: 4, operations: [read] } })
    await click('确认并生效')
    expect(wrapper.emitted('close')).toBeUndefined()
    expect(wrapper.text()).toContain('无法确认保存结果')
  })

  it('回读版本或风险与确认结果不一致时不提示成功', async () => {
    await open(true, { ...start, allowProject: true, enabled: true, operations: [read] })
    http.post.mockResolvedValueOnce({ data: review })
    await click('下一步：确认变更')
    http.put.mockResolvedValueOnce({
      data: {
        ...start,
        enabled: true,
        allowProject: true,
        revision: 4,
        operations: [{ ...read, riskLevel: 'WRITE', version: 'f'.repeat(64) }],
      },
    })
    await click('确认并生效')
    expect(wrapper.emitted('close')).toBeUndefined()
    expect(wrapper.text()).toContain('无法确认保存结果')
  })

  it('可单独授权已审核页面，冲突后不重放保存', async () => {
    await open()
    await toggleMaster(true)
    await wrapper.get('.policy-group input[type=checkbox]').setValue(true)
    await wrapper.get('.nested-option input[type=checkbox]').setValue(true)
    await click('下一步：确认变更')
    http.put.mockRejectedValueOnce(new Error('conflict'))
    await click('确认并生效')
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, {
      writeGrants: [],
      revision: 3,
      enabled: true,
      allowProject: true,
      applications: [],
      pagesEnabled: true,
      operations: [],
    }, expect.any(Object))
    expect(http.put).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[role=alert]').text()).toContain('重新读取')
  })

  it('已下线操作不阻碍停用', async () => {
    await open(true, {
      ...start,
      allowProject: true,
      enabled: true,
      operations: [{ sourceKind: 'HTTP_API', sourceRef: 'erp:old', version: 'old', available: false }],
    })
    expect(wrapper.text()).toContain('清理无法匹配当前目录的旧授权')
    expect(wrapper.text()).not.toContain('erp:old')
    await toggleMaster(false)
    await click('下一步：确认变更')
    expect(http.post).not.toHaveBeenCalled()
    http.put.mockResolvedValueOnce({ data: { ...start, revision: 4 } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, {
      writeGrants: [],
      revision: 3,
      enabled: false,
      allowProject: false,
      applications: [],
      pagesEnabled: false,
      operations: [],
    }, expect.any(Object))
  })

  it('旧授权不能复活已移除的读写能力，清理前必须主动勾选并核对范围', async () => {
    const stale = { ...write, sourceRef: 'erp:removed', name: '已撤下的能力', available: false }
    const grant = { ...stale, agentId: 'a-1', agentVersion: '97', candidateDigest: 'c'.repeat(64), policy: 'CONFIRM', channels: ['PERSONAL'] }
    await open(
      true,
      { ...start, enabled: true, allowProject: true, operations: [read, stale], writeGrants: [grant] },
      { ...workspace, resources: [...workspace.resources, { ...workspace.resources[1]!, status: 'REMOVED', qualifiedName: stale.sourceRef, title: stale.name }] },
    )
    expect(wrapper.get('.scope-summary__total').text()).toContain('1')
    expect(wrapper.text()).toContain('跨系统修改特批（0 / 200）')
    expect(wrapper.text()).not.toContain(stale.sourceRef)
    expect(wrapper.text()).not.toContain(stale.name)
    await click('下一步：确认变更')
    expect(http.post).not.toHaveBeenCalled()
    await wrapper.get('[role=alert] input[type=checkbox]').setValue(true)
    http.post.mockResolvedValueOnce({ data: review })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('保存时将清理')
    expect(wrapper.text()).not.toContain(stale.sourceRef)
    expect(wrapper.text()).not.toContain(stale.name)
    http.put.mockResolvedValueOnce({ data: { ...start, enabled: true, allowProject: true, operations: [read], revision: 4 } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({
      operations: [{ sourceKind: 'HTTP_API', sourceRef: 'erp:query' }],
      writeGrants: [],
    }), expect.any(Object))
  })

  it('只授权独立应用不会连带授权本系统助手、页面或写入', async () => {
    await open()
    expect(http.get).toHaveBeenCalledWith(path + '/applications', expect.any(Object))
    await toggleMaster(true)
    expect(wrapper.get<HTMLInputElement>('.nested-option input[type=checkbox]').element.disabled).toBe(true)
    expect(wrapper.findAll<HTMLInputElement>('.operations input[type=checkbox]')[1].element.disabled).toBe(true)
    wrapper.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', ['AGENT:a-1', 'WORKFLOW:f-2'])
    await flushPromises()
    expect(wrapper.text()).toContain('共享给其他助手/流程时，至少需要勾选一项仅查询功能')
    await wrapper.findAll('.operations input[type=checkbox]')[0].setValue(true)
    http.post.mockResolvedValueOnce({ data: review })
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('订单助手 · AGENT:a-1、查询流程 · WORKFLOW:f-2')
    const applications = apps.map(({ kind, id }) => ({ kind, id }))
    const operations = [{ sourceKind: 'HTTP_API', sourceRef: 'erp:query' }]
    http.put.mockResolvedValueOnce({ data: { ...start, enabled: true, applications, operations: [read], revision: 4 } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, {
      writeGrants: [],
      revision: 3,
      enabled: true,
      allowProject: false,
      applications,
      pagesEnabled: false,
      operations,
      reviewDigest: review.reviewDigest,
    }, expect.any(Object))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('写权限只绑定具体 Agent、版本和已核对的写操作，允许不开放读取和本系统助手', async () => {
    await open()
    await toggleMaster(true)
    await openWriteBuilder()
    const selects = railSelects()
    selects[1].vm.$emit('update:modelValue', 'a-1')
    selects[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    await flushPromises()
    await click('校验并添加特批')
    expect(http.post).not.toHaveBeenCalled()
    await wrapper.get('input[aria-label="候选版本 ID"]').setValue('97')
    const choice = {
      agentId: 'a-1',
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      policy: 'CONFIRM_APPROVAL_RESUME',
      channels: ['PERSONAL'],
    }
    const grant = { ...choice, agentVersion: '97', version: 'a'.repeat(64), name: '改订单', candidateDigest: 'b'.repeat(64) }
    http.post.mockResolvedValueOnce({ data: { ...grant, candidateDigest: null } })
    await click('校验并添加特批')
    expect(wrapper.text()).toContain('无法校验草稿版本')
    expect(wrapper.find('.grant-item').exists()).toBe(false)
    http.post.mockResolvedValueOnce({ data: grant })
    await click('校验并添加特批')
    expect(http.post).toHaveBeenCalledWith(path + '/write-preview', { ...choice, candidateVersion: '97' }, expect.any(Object))
    expect(http.put).not.toHaveBeenCalled()
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('版本 97')
    expect(wrapper.text()).toContain(grant.version)
    expect(wrapper.findAll('button').some(b => b.text().trim() === '移除')).toBe(false)
    http.put.mockResolvedValueOnce({ data: { ...start, writeGrants: [grant], revision: 4, enabled: true } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, {
      writeGrants: [grant],
      revision: 3,
      enabled: true,
      allowProject: false,
      applications: [],
      pagesEnabled: false,
      operations: [],
    }, expect.any(Object))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('从所选智能体读取草稿，核对时保留长版本号且不自动添加授权', async () => {
    await open(true, { ...start, enabled: true })
    await openWriteBuilder()
    const selects = railSelects()
    selects[1].vm.$emit('update:modelValue', 'a-1')
    selects[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    await flushPromises()
    const version = '9223372036854775111'
    http.get.mockResolvedValueOnce({ data: { agentId: 'a-1', base: { id: version, agentId: 'a-1', status: 'DRAFT', versionNo: 5 } } })
    await click('查找草稿')
    expect(http.get).toHaveBeenLastCalledWith('/api/agents/a-1/config-versions/draft-context', expect.any(Object))
    await click('选择草稿 v5 · ' + version)
    expect(wrapper.get<HTMLInputElement>('input[aria-label="候选版本 ID"]').element.value).toBe(version)
    expect(http.post).not.toHaveBeenCalled()
    await click('校验并添加特批')
    expect(http.post).toHaveBeenCalledWith(path + '/write-preview', expect.objectContaining({ candidateVersion: version }), expect.any(Object))
    expect(http.put).not.toHaveBeenCalled()
  })

  it('更换智能体后不显示上个草稿，拒绝已上线和失去精度的版本 ID', async () => {
    await open(true, { ...start, enabled: true })
    await openWriteBuilder()
    const select = railSelects()[1]
    select.vm.$emit('update:modelValue', 'a-1')
    await flushPromises()
    let finish!: (data: unknown) => void
    http.get.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await click('查找草稿')
    select.vm.$emit('update:modelValue', '')
    await flushPromises()
    finish({ data: { agentId: 'a-1', base: { agentId: 'a-1', status: 'DRAFT', versionNo: 5, id: 5 } } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('选择草稿')
    select.vm.$emit('update:modelValue', 'a-1')
    await flushPromises()
    for (const base of [{ id: 5, status: 'ACTIVE' }, { id: Number.MAX_SAFE_INTEGER + 1, status: 'DRAFT' }]) {
      http.get.mockResolvedValueOnce({ data: { agentId: 'a-1', base: { ...base, agentId: 'a-1', versionNo: 5 } } })
      await click('查找草稿')
      expect(wrapper.text()).not.toContain('选择草稿')
      expect(wrapper.get<HTMLInputElement>('input[aria-label="候选版本 ID"]').element.value).toBe('')
    }
  })

  it('未声明新版候选时不能授权直接办理', async () => {
    await open(true, { ...start, enabled: true })
    await openWriteBuilder()
    const selects = railSelects()
    selects[1].vm.$emit('update:modelValue', 'a-1')
    selects[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    selects[3].vm.$emit('update:modelValue', 'DIRECT')
    await flushPromises()
    await click('校验并添加特批')
    expect(http.post).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('绑定其草稿版本号')
  })

  it('只从候选版本的已绑定市场连接中选择，清除项目的全部映射', async () => {
    await open(true, { ...start, enabled: true })
    await openWriteBuilder()
    const selects = () => railSelects()
    selects()[1].vm.$emit('update:modelValue', 'a-1')
    selects()[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    selects()[5].vm.$emit('update:modelValue', 'single')
    await flushPromises()
    const field = (name: string) => wrapper.get('input[aria-label="' + name + '"]')
    await field('候选版本 ID').setValue('98')
    await field('写入数值字段').setValue('body.quantity')
    await field('参数映射 1').setValue('sku=body.sku')
    expect(field('参数映射 1').element.closest('label')?.textContent).toContain('参数映射')
    selects()[6].vm.$emit('update:modelValue', 'MARKET_API')
    selects()[6].vm.$emit('change', 'MARKET_API')
    await flushPromises()
    expect(wrapper.find('input[aria-label="参数映射 1"]').exists()).toBe(false)
    http.get.mockResolvedValueOnce({ data: [{ connectionId: '71', operationId: '3', revision: '7' }] })
    selects()[7].vm.$emit('visible-change', true)
    await flushPromises()
    expect(http.get).toHaveBeenLastCalledWith(path + '/write-preview', expect.objectContaining({
      params: { agentId: 'a-1', candidateVersion: '98', sourceKind: 'CAPABILITY', sourceRef: 'order.update' },
    }))
    await field('数值结果 1').setValue('data.available')
    selects()[7].vm.$emit('update:modelValue', '99')
    await flushPromises()
    await click('校验并添加特批')
    expect(http.post).not.toHaveBeenCalled()
    selects()[7].vm.$emit('update:modelValue', '71')
    await flushPromises()
    const primary = { projectCode: '', sourceKind: 'MARKET_API', sourceRef: '71', bindings: {}, unchangedPaths: [], resultPath: 'data.available' }
    http.post.mockResolvedValueOnce({
      data: {
        agentId: 'a-1',
        agentVersion: '98',
        version: 'b'.repeat(64),
        candidateDigest: 'c'.repeat(64),
        channels: ['PERSONAL'],
        policy: 'CONFIRM_APPROVAL_RESUME',
        sourceKind: 'CAPABILITY',
        sourceRef: 'order.update',
        name: '改订单',
        condition: { writePath: 'body.quantity', primary: { ...primary, version: 'a'.repeat(64) } },
      },
    })
    await click('校验并添加特批')
    expect(http.post).toHaveBeenCalledWith(path + '/write-preview', expect.objectContaining({
      condition: { writePath: 'body.quantity', primary },
    }), expect.anything())
    expect(wrapper.text()).toContain('API 市场固定连接 71')
  })

  it('核对差额条件和字段映射，禁止使用未固定的只读版本', async () => {
    await open(true, { ...start, enabled: true })
    await openWriteBuilder()
    const selects = railSelects()
    selects[1].vm.$emit('update:modelValue', 'a-1')
    selects[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    selects[5].vm.$emit('update:modelValue', 'difference')
    await flushPromises()
    const field = (name: string) => wrapper.get('input[aria-label="' + name + '"]')
    await field('候选版本 ID').setValue('98')
    await field('写入数值字段').setValue('body.quantity')
    for (const n of [1, 2]) {
      await field('查询项目 ' + n).setValue('p' + n)
      await field('只读操作 ' + n).setValue('lookup')
      await field('数值结果 ' + n).setValue('data.quantity')
      await field('固定字段 ' + n).setValue('data.version')
      await field('参数映射 ' + n).setValue('sku=body.sku')
    }
    const readCond = (projectCode: string) => ({
      projectCode,
      sourceKind: 'CAPABILITY',
      sourceRef: 'lookup',
      resultPath: 'data.quantity',
      unchangedPaths: ['data.version'],
      bindings: { sku: 'body.sku' },
    })
    const grant = {
      agentId: 'a-1',
      agentVersion: '98',
      version: 'b'.repeat(64),
      candidateDigest: 'c'.repeat(64),
      channels: ['PERSONAL'],
      policy: 'CONFIRM_APPROVAL_RESUME',
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      name: '改订单',
    }
    const condition = { writePath: 'body.quantity', primary: readCond('p1'), subtract: readCond('p2') }
    http.post.mockResolvedValueOnce({ data: { ...grant, condition } })
    await click('校验并添加特批')
    expect(http.post).toHaveBeenCalledWith(path + '/write-preview', expect.objectContaining({ condition }), expect.anything())
    expect(wrapper.text()).not.toContain('须为正且等于')
    const fixed = {
      ...grant,
      condition: {
        ...condition,
        primary: { ...readCond('p1'), version: 'a'.repeat(64) },
        subtract: { ...readCond('p2'), version: 'd'.repeat(64) },
      },
    }
    http.post.mockResolvedValueOnce({ data: fixed })
    await click('校验并添加特批')
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('body.quantity 须为正且等于')
    expect(wrapper.text()).toContain('body.sku → sku')
    expect(wrapper.text()).toContain('减去（p2')
  })

  it('未绑定候选摘要的写授权不能在管理端沿用', async () => {
    const grant = {
      agentId: 'a-1',
      agentVersion: '97',
      version: 'a'.repeat(64),
      name: '改订单',
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      policy: 'CONFIRM',
      channels: ['PERSONAL'],
    }
    await open(true, { ...start, enabled: true, writeGrants: [grant] })
    expect(wrapper.get('[role=alert]').text()).toContain('无法读取')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('核准候选的独立策略，保留同一操作的线上授权', async () => {
    const old = {
      agentId: 'a-1',
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      version: 'a'.repeat(64),
      agentVersion: '97',
      name: '改订单',
      candidateDigest: 'c'.repeat(64),
      policy: 'CONFIRM',
      channels: ['PROJECT_EMBED'],
    }
    await open(true, { ...start, enabled: true, writeGrants: [old] })
    await openWriteBuilder()
    const selects = railSelects()
    selects[1].vm.$emit('update:modelValue', 'a-1')
    selects[2].vm.$emit('update:modelValue', 'CAPABILITY:order.update')
    selects[3].vm.$emit('update:modelValue', 'CONFIRM')
    selects[4].vm.$emit('update:modelValue', ['PROJECT_EMBED'])
    await flushPromises()
    await wrapper.get('input[aria-label="候选版本 ID"]').setValue('98')
    const next = { ...old, agentVersion: '98', candidateDigest: 'b'.repeat(64), channels: ['PROJECT_EMBED'], policy: 'CONFIRM' }
    http.post.mockResolvedValueOnce({ data: next })
    await click('校验并添加特批')
    expect(http.post).toHaveBeenCalledWith(path + '/write-preview', expect.objectContaining({
      candidateVersion: '98',
      channels: ['PROJECT_EMBED'],
      policy: 'CONFIRM',
    }), expect.any(Object))
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('仅本人确认')
    expect(wrapper.text()).toContain('版本 97')
    expect(wrapper.text()).toContain('版本 98')
    expect(wrapper.text()).toContain('候选摘要 ' + old.candidateDigest)
    expect(wrapper.text()).not.toContain('本次将撤销特批')
    http.put.mockResolvedValueOnce({ data: { ...start, enabled: true, revision: 4, writeGrants: [old, next] } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({ writeGrants: [old, next] }), expect.any(Object))
  })

  it('撤销写授权必须核对原版本，不能凭写授权扩大读范围', async () => {
    const grant = {
      agentId: 'a-1',
      agentVersion: '97',
      version: 'b'.repeat(64),
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      name: '改订单',
      candidateDigest: 'c'.repeat(64),
      policy: 'CONFIRM',
      channels: ['PROJECT_EMBED'],
    }
    await open(true, { ...start, enabled: true, allowProject: true, pagesEnabled: true, writeGrants: [grant] })
    await wrapper.get('.collapse-trigger').trigger('click')
    await flushPromises()
    await click('移除')
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('本次将撤销特批')
    expect(wrapper.text()).toContain('版本 97')
    http.put.mockResolvedValueOnce({
      data: { ...start, revision: 4, enabled: true, allowProject: true, pagesEnabled: true, writeGrants: [grant] },
    })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({ writeGrants: [] }), expect.any(Object))
    expect(wrapper.emitted('close')).toBeUndefined()
    expect(wrapper.text()).toContain('无法确认保存结果')
  })

  it('停用会明确撤销全部独立写授权', async () => {
    const grant = {
      agentId: 'a-1',
      agentVersion: '97',
      version: 'b'.repeat(64),
      sourceKind: 'CAPABILITY',
      sourceRef: 'order.update',
      name: '改订单',
      candidateDigest: 'c'.repeat(64),
      policy: 'CONFIRM',
      channels: ['PROJECT_EMBED'],
    }
    await open(true, { ...start, enabled: true, writeGrants: [grant] })
    await toggleMaster(false)
    await click('下一步：确认变更')
    expect(wrapper.text()).toContain('本次将撤销特批')
    expect(wrapper.text()).toContain('版本 97')
    http.put.mockResolvedValueOnce({ data: { ...start, revision: 4 } })
    await click('确认并生效')
    expect(http.put).toHaveBeenCalledWith(path, expect.objectContaining({ enabled: false, writeGrants: [] }), expect.any(Object))
    expect(wrapper.emitted('close')).toHaveLength(1)
  })

  it('只读成员不能修改授权', async () => {
    await open(false, {
      ...start,
      allowProject: true,
      enabled: true,
      operations: [{ sourceKind: 'HTTP_API', sourceRef: 'erp:query', version: 'current', available: true }],
    })
    expect(wrapper.findAll<HTMLInputElement>('input[type=checkbox]').every(row => row.element.disabled)).toBe(true)
    expect(wrapper.text()).not.toContain('下一步：确认变更')
  })

  it('拒绝跨项目响应', async () => {
    await open(true, { ...start, projectId: 22 })
    expect(wrapper.get('[role=alert]').text()).toContain('无法读取')
    expect(wrapper.find('.operations input[type=checkbox]').exists()).toBe(false)
  })
})
