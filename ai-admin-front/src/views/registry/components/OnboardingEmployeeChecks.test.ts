import { enableAutoUnmount, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { nextTick } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ProjectOnboardingCheckpointView } from '@/api/projectOnboardingCheckpoint'
import { markPlatformSessionAuthenticated, resetPlatformSessionForTest } from '@/auth/platformSession'
import OnboardingEmployeeChecks from './OnboardingEmployeeChecks.vue'

function signIn(userId = 1, sessionId = 'test-login') {
  markPlatformSessionAuthenticated({
    principal: { userId, username: 'tester' }, sessionId, expiresAt: '2099-09-01T00:00:00Z',
  })
}
function fixture(effects = ['READ', 'WRITE']): ProjectOnboardingCheckpointView {
  const capabilities = effects.map((sideEffect, i) => ({
    name: 'order.' + i, title: sideEffect === 'READ' ? '查询订单' : '创建订单', sideEffect,
  }))
  return {
    project: { projectId: 3, projectCode: 'mall', projectName: '商城' },
    stage: 'OPENED', revision: 9, batchId: 'batch-1', openedAt: '2026-10-01 09:00:00',
    hasCheckpoint: true, selectionConfirmed: true, disconnected: false, disconnectTimeoutMinutes: 5,
    progressPercent: 100, startPrompt: '', resumePrompt: '', repoContext: {}, queueItems: [],
    pendingRiskItems: [], recentLogs: [], workLogs: [], excludedItems: [], writeOperations: [],
    employeeMcp: { publicationId: 71, employeeAccessEnabled: true, writeApprovalRequired: true },
    modules: [{ moduleKey: 'order', moduleName: '订单', selected: true, status: 'OPENED', pages: [], capabilities }],
    coverage: {
      ready: true, published: effects.length, covered: effects.length, required: effects.length,
      selectedModules: 1, unassessedModules: 0, missing: 0, excluded: 0, percent: 100,
      items: capabilities.map(c => ({
        moduleKey: 'order', moduleName: '订单', capability: c.name, title: c.title, status: 'PUBLISHED', reason: '',
      })),
    },
  }
}
function render(checkpoint = fixture()) {
  return mount(OnboardingEmployeeChecks, {
    props: { checkpoint, online: true, canWrite: true },
    global: {
      plugins: [ElementPlus],
      stubs: { AppDrawer: { props: ['modelValue'], template: '<aside v-if="modelValue"><slot/><slot name="footer"/></aside>' } },
    },
  })
}
const save = '[data-testid="save-employee-checks"]'
enableAutoUnmount(afterEach)
beforeEach(() => signIn())
afterEach(() => {
  vi.restoreAllMocks()
  resetPlatformSessionForTest()
  sessionStorage.clear()
})

describe('已发布能力的人工核对', () => {
  it('只使用已发布的方法，勾选不会自动完成验收', async () => {
    const view = render()
    expect(view.text()).toContain('查询订单')
    expect(view.text()).toContain('创建订单')
    expect(view.text()).toContain('写入前需审批')
    expect(view.text()).not.toContain('预览')
    expect(view.find(save).exists()).toBe(false)
    const inputs = view.findAll('input')
    expect(inputs).toHaveLength(3)
    for (const input of inputs) await input.setValue(true)
    expect(view.emitted('verified')).toEqual([[false]])
    await view.get(save).trigger('click')
    expect(view.emitted('verified')).toEqual([[false], [true]])
    expect(view.text()).toContain('仅在本机当前标签页有效')
    const restored = render()
    expect(restored.emitted('verified')).toEqual([[true]])
    await restored.get('header button').trigger('click')
    expect(restored.text()).toContain('已核对 0 / 3 项')
    expect(restored.emitted('verified')).toEqual([[true], [false]])
  })

  it('核对已发布查询，跳过未发布的同名查询，明细前往业务能力', async () => {
    const cp = fixture(['WRITE', 'READ'])
    cp.modules.unshift({
      ...cp.modules[0], moduleKey: 'draft', moduleName: '草稿',
      capabilities: [{ name: 'order.1', title: '查询草稿', sideEffect: 'READ' }],
    })
    const view = render(cp)
    expect(view.get('article').text()).toContain('查询订单')
    expect(view.text()).not.toContain('查询草稿')
    await view.get('article button').trigger('click')
    expect(view.emitted('capabilities')).toHaveLength(1)
  })

  it('员工访问未记录或未启用时无法勾选、保存或复用已核对结果', async () => {
    const cp = fixture()
    const view = render(cp)
    for (const input of view.findAll('input')) await input.setValue(true)
    await view.get(save).trigger('click')
    for (const employeeMcp of [undefined, { publicationId: 71 }, { publicationId: 71, employeeAccessEnabled: false }]) {
      await view.setProps({ checkpoint: { ...cp, employeeMcp } })
      expect(view.text()).toContain('请先核对员工 MCP 的开放状态')
      expect(view.text()).not.toContain('人工核对已记录')
      expect(view.find('input').exists()).toBe(false)
      expect(view.find(save).exists()).toBe(false)
    }
    expect(view.emitted('verified')).toEqual([[false], [true], [false]])
  })

  it('读取权限和发布时的服务级审批说明，允许跳转核实当前员工 MCP 配置', async () => {
    const cp = fixture()
    cp.employeeMcp!.writeApprovalRequired = false
    const view = render(cp)
    const links = view.findAll('article button')
    await links[1].trigger('click')
    expect(view.get('aside').text()).toContain('未授权')
    await links[2].trigger('click')
    expect(view.get('aside').text()).toContain('授权后直接调用')
    await view.findAll('aside button')[1].trigger('click')
    expect(view.emitted('mcp')).toHaveLength(1)
    expect(view.emitted('verified')).toEqual([[false]])
  })

  it('只读能力不显示写入规则，排除的写入不参与检查，纯写入项目不提示发起查询', async () => {
    const cp = fixture(['READ_ONLY'])
    cp.modules[0].capabilities!.push({ name: 'order.remove', title: '删除订单', sideEffect: 'WRITE' })
    cp.coverage!.items.push({ ...cp.coverage!.items[0], capability: 'order.remove', status: 'EXCLUDED' })
    const view = render(cp)
    expect(view.findAll('input')).toHaveLength(2)
    expect(view.text()).not.toContain('写入规则')
    await view.setProps({ checkpoint: fixture(['WRITE']) })
    expect(view.text()).toContain('已有操作回执')
    expect(view.text()).not.toContain('预览对话')
    await view.get('article button').trigger('click')
    expect(view.emitted('capabilities')).toHaveLength(1)
  })

  it('离线、只读、契约未发布或类型未知时不能记录本批验收', async () => {
    const view = render()
    await view.setProps({ online: false })
    expect(view.findAll('input:disabled')).toHaveLength(3)
    expect(view.text()).toContain('等待连接')
    await view.setProps({ online: true, canWrite: false })
    expect(view.findAll('input:disabled')).toHaveLength(3)
    await view.setProps({ canWrite: true, checkpoint: fixture(['UNKNOWN']) })
    expect(view.text()).toContain('操作类型不明确')
    const cp = fixture()
    cp.coverage!.published = 1
    await view.setProps({ checkpoint: cp })
    expect(view.find('input').exists()).toBe(false)
    expect(view.find(save).exists()).toBe(false)
    expect(view.emitted('verified')).toEqual([[false]])
  })

  it('隔离用户、会话、项目、批次、发布和修订，切换后丢弃前一份核对结果', async () => {
    const cp = fixture()
    const view = render(cp)
    for (const input of view.findAll('input')) await input.setValue(true)
    await view.get(save).trigger('click')
    for (const change of [
      { project: { ...cp.project, projectId: 4 } }, { batchId: 'batch-2' }, { revision: 10 },
      { employeeMcp: { ...cp.employeeMcp, publicationId: 72 } }, { openedAt: '2026-11-01 09:00:00' },
    ]) {
      await view.setProps({ checkpoint: { ...cp, ...change } })
      expect(view.text()).toContain('已核对 0 / 3 项')
    }
    await view.setProps({ checkpoint: cp })
    expect(view.text()).toContain('人工核对已记录')
    signIn(2)
    await nextTick()
    expect(view.text()).toContain('已核对 0 / 3 项')
    signIn(1, 'other-login')
    await nextTick()
    expect(view.text()).toContain('已核对 0 / 3 项')
  })

  it('缺少批次或存储不可用时只保留本页记录', async () => {
    const cp = fixture()
    const view = render({ ...cp, batchId: null })
    await view.get('input').setValue(true)
    expect(view.text()).toContain('仅在本页有效')
    vi.spyOn(sessionStorage, 'setItem').mockImplementation(() => { throw new Error('unavailable') })
    await view.setProps({ checkpoint: cp })
    await view.get('input').setValue(true)
    expect(view.text()).toContain('仅在本页有效')
    expect(render().text()).toContain('已核对 0 / 3 项')
  })
})
