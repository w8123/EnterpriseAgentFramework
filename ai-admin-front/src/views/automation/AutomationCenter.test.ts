import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { nextTick } from 'vue'
import AutomationCenter from './AutomationCenter.vue'
import AutomationEditor from './AutomationEditor.vue'
import AutomationHistory from './AutomationHistory.vue'
import { executionError, executionSummary, identityReasonLabel, occurrenceStatusLabel, scheduleLabel, statusLabel } from './automationPresentation'

it('历史记录解释脱敏结果和身份原因，按执行版本提示收件位置', () => {
  expect(executionSummary('[omitted]', true)).toContain('业务系统内 AI 助手的「办公文件 → 定时报表」')
  expect(executionSummary('[omitted]')).toBe('执行完成，结果已脱敏')
  expect(executionSummary('已完成核对')).toBe('已完成核对')
  expect(executionError('FAILED', '[omitted]')).toBe('FAILED · 错误详情已脱敏')
  expect(identityReasonLabel('AUTOMATION_RUN_AS_NO_MAPPING')).toBe('未绑定员工账号')
})

const api = vi.hoisted(() => ({
  automationPage: vi.fn(),
  getAutomationReadiness: vi.fn(),
  getAutomation: vi.fn(),
  updateAutomation: vi.fn(),
  previewAutomation: vi.fn(),
  occurrencePage: vi.fn(),
  reviewOccurrence: vi.fn(),
  retryAutomationOccurrence: vi.fn(),
  runAutomationNow: vi.fn(),
  pauseAutomation: vi.fn(),
}))
vi.mock('@/api/automation', () => api)
vi.mock('@/api/workflow', () => ({
  listAgents: async () => ({ data: [] }),
  listAgentConfigVersions: async () => ({ data: [] }),
  listWorkflows: async () => ({ data: [] }),
  listWorkflowVersions: async () => ({ data: [] }),
}))
vi.mock('@/components/ai-access/AiHandoffButton.vue', () => ({ default: { template: '<div />' } }))
vi.mock('@/store/project', () => ({
  useProjectStore: () => ({ currentProjectCode: 'shop', projects: [{ id: 1, projectCode: 'shop' }] }),
}))
vi.mock('@/auth/platformAccess', () => ({
  hasPlatformResourcePermission: () => true,
  PLATFORM_PERMISSION_AUTOMATION_READ: 'read',
  PLATFORM_PERMISSION_AUTOMATION_WRITE: 'write',
  PLATFORM_PERMISSION_AUTOMATION_OPERATE: 'operate',
  PLATFORM_PERMISSION_RUNOPS_READ: 'trace',
}))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  return { platformSessionId: ref('session'), platformSessionUser: ref({ permissionGrants: [] }) }
})
vi.mock('@/composables/useCollapsiblePageHeader', () => ({
  useCollapsiblePageHeader: () => ({ collapsed: false, refreshScrollTargets: vi.fn() }),
}))
const route = vi.hoisted(() => ({ query: {} as Record<string, string>, path: '/automations' }))
vi.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ replace: vi.fn(), resolve: () => ({ fullPath: '/' }) }),
  onBeforeRouteLeave: vi.fn(),
  onBeforeRouteUpdate: vi.fn(),
}))
const global = { plugins: [ElementPlus] }
const row = (key: string) => ({
  automationKey: key,
  name: key,
  projectCode: 'shop',
  status: 'ACTIVE',
  revision: 2,
  authorizedBy: 'platform-user:7',
})
const version = {
  id: 21,
  targetType: 'WORKFLOW',
  targetId: 'stock',
  targetVersionId: 11,
  triggerType: 'CRON',
  cronExpression: '0 0 9 * * MON-FRI',
  timeZone: 'Asia/Shanghai',
  input: { sku: 'sku-11' },
  requireEmployee: true,
  maxBackoffSeconds: 60,
  initialBackoffSeconds: 10,
}
const detail = (key: string) => ({ automation: row(key), currentVersion: version, versions: [version] })
function pending() {
  let resolve!: (v: unknown) => void
  const promise = new Promise((done) => {
    resolve = done
  })
  return { promise, resolve }
}
function editor() {
  return shallowMount(AutomationEditor, {
    global,
    props: {
      enabled: true,
      project: 'shop',
      projects: [
        { id: 1, projectCode: 'shop' },
        { id: 2, projectCode: 'mall' },
      ] as any,
      detail: { ...detail('stock'), draftName: '草稿', draftVersion: { ...version, id: 22 } } as any,
    },
  })
}

describe('自动化中心', () => {
  it('事件样例与保存使用相同映射规则，拒绝签名正文以外的请求头', () => {
    const wrapper = editor()
    const vm = wrapper.vm as unknown as {
      form: { webhookAuthMode: string; webhookMappingText: string }
      sample: string; mappingSample: string; parseWebhookMapping: () => unknown; webhookMappingError: string
    }
    vm.form.webhookAuthMode = 'HMAC_SHA256'
    vm.sample = '{"id":7}'
    vm.form.webhookMappingText = '# note = body.x\norder = body.id\norder = headers.id'
    expect(vm.parseWebhookMapping()).toBeNull()
    expect(vm.mappingSample).toBe(vm.webhookMappingError)
    expect(vm.mappingSample).toContain('HMAC')
    vm.form.webhookMappingText = '# note = body.x\norder = body.old\norder = body.id'
    expect(vm.parseWebhookMapping()).toEqual({ order: 'body.id' })
    expect(vm.mappingSample).toBe('order → 7')
    wrapper.unmount()
  })

  beforeEach(() => {
    vi.clearAllMocks()
    api.automationPage.mockResolvedValue({ data: { items: [], total: 0 } })
    api.getAutomationReadiness.mockResolvedValue({ data: { enabled: true } })
    api.getAutomation.mockImplementation(async (key) => ({ data: detail(key) }))
    api.occurrencePage.mockResolvedValue({ data: { items: [], total: 0 } })
  })
  afterEach(() => {
    route.query = {}
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('从个人工作台直达指定运行，核对计划和项目并且不触发重试或复核', async () => {
    route.query = { projectCode: 'shop', workAutomation: 'a', workOccurrence: '41' }
    const center = shallowMount(AutomationCenter, { global })
    await flushPromises()
    const target = (center.vm as any).history
    expect(target.row.automationKey).toBe('a')
    expect(target.occurrence).toBe('41')
    api.occurrencePage.mockResolvedValueOnce({ data: { items: [{ id: 41 }], total: 1 } })
    const drawer = shallowMount(AutomationHistory, { global, props: {
      ...target, row: { ...target.row, reviewCount: 2 }, writable: false, operable: true, canTrace: false, enabled: true,
    } })
    await flushPromises()
    expect(api.occurrencePage).toHaveBeenCalledWith('a', expect.objectContaining({ occurrenceId: '41', status: undefined }))
    expect((drawer.vm as any).history).toHaveLength(1)
    expect(api.reviewOccurrence).not.toHaveBeenCalled()
    expect(api.retryAutomationOccurrence).not.toHaveBeenCalled()
    drawer.unmount()
    center.unmount()
  })

  it('相同修订的计划先后加载，迟到的响应不能替换当前编辑目标或提交内容', async () => {
    const w = shallowMount(AutomationCenter, { global })
    try {
      await flushPromises()
      const vm = w.vm as any
      const first = pending()
      api.getAutomation.mockReturnValueOnce(first.promise)
      const a = vm.openEdit(row('a'))
      await vm.openEdit(row('b'))
      first.resolve({ data: detail('a') })
      await a
      expect(vm.editor.detail.automation.automationKey).toBe('b')
      expect(vm.editor.detail.automation.name).toBe('b')
    } finally {
      w.unmount()
    }
  })
  it('切换项目会丢弃正在读取的旧计划，分页使用后端的总数', async () => {
    const w = shallowMount(AutomationCenter, { global })
    try {
      await flushPromises()
      const vm = w.vm as any
      const first = pending()
      api.getAutomation.mockReturnValueOnce(first.promise)
      const a = vm.openEdit(row('a'))
      api.automationPage.mockResolvedValue({ data: { items: [row('b')], total: 865 } })
      vm.filters.projectCode = 'mall'
      vm.onProjectFilterChanged()
      first.resolve({ data: detail('a') })
      await a
      await flushPromises()
      expect(vm.editor).toBeUndefined()
      expect(vm.total).toBe(865)
      expect(api.automationPage).toHaveBeenLastCalledWith(
        expect.objectContaining({ projectCode: 'mall', page: 1, size: 20 }),
      )
    } finally {
      w.unmount()
    }
  })
  it('保存独立草稿带上两个版本约束，不隐式启用或更换授权人', async () => {
    const w = editor()
    try {
      const vm = w.vm as any
      await flushPromises()
      expect(vm.form.name).toBe('草稿')
      vm.form.name = '更新后的草稿'
      expect(vm.dirty).toBe(true)
      api.updateAutomation.mockResolvedValue({ data: detail('stock') })
      await vm.saveAutomation(false)
      expect(api.updateAutomation).toHaveBeenCalledWith(
        'stock',
        expect.objectContaining({
          name: '更新后的草稿',
          expectedRevision: 2,
          draftVersionId: 22,
          activate: false,
          input: { sku: 'sku-11' },
          executionPolicy: expect.objectContaining({ requireEmployee: true }),
        }),
      )
      expect(api.updateAutomation.mock.calls[0][1]).not.toHaveProperty('reauthorize')
      expect(w.emitted('saved')).toHaveLength(1)
    } finally {
      w.unmount()
    }
  })
  it('交付报表时强制使用员工账号，切换目标后保留原来的选择', async () => {
    vi.useFakeTimers()
    api.previewAutomation.mockResolvedValue({
      data: {
        engineReady: true,
        identityStatus: 'AUTOMATION_RUN_AS_NO_MAPPING',
        nextFireTimes: ['2030-01-01T01:00:00Z'],
        target: { fileOutput: true },
      },
    })
    const w = editor()
    try {
      const vm = w.vm as any
      vm.form.requireEmployee = false
      await vi.advanceTimersByTimeAsync(260)
      expect(vm.employeeRequired).toBe(true)
      vm.employeeRequired = false
      expect(vm.employeeRequired).toBe(true)
      expect(vm.canActivate).toBe(false)
      api.updateAutomation.mockResolvedValue({ data: detail('stock') })
      await vm.saveAutomation(false)
      expect(api.updateAutomation.mock.calls[0][1].executionPolicy.requireEmployee).toBe(true)
      vm.preview = { ...vm.preview, target: { fileOutput: false } }
      expect(vm.employeeRequired).toBe(false)
    } finally {
      w.unmount()
    }
  })
  it('由其他人接管时，取消确认不写入，明确同意后带上授权和草稿版本', async () => {
    vi.useFakeTimers()
    api.previewAutomation.mockResolvedValue({
      data: {
        engineReady: true,
        actor: 'platform-user:16',
        identityStatus: 'RESOLVED',
        nextFireTimes: ['2030-01-01T01:00:00Z'],
        target: { name: '库存预警' },
      },
    })
    const confirm = vi.spyOn(ElMessageBox, 'confirm')
      .mockRejectedValueOnce('cancel')
      .mockResolvedValue('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    api.updateAutomation.mockResolvedValue({ data: detail('stock') })
    const w = editor()
    try {
      const vm = w.vm as any
      await vi.advanceTimersByTimeAsync(260)
      await vm.saveAutomation(true)
      expect(confirm).toHaveBeenCalledWith(
        expect.anything(), '核对变更影响', expect.objectContaining({ confirmButtonText: '以本人身份重新授权并启用' }),
      )
      expect(api.updateAutomation).not.toHaveBeenCalled()
      await vm.saveAutomation(true)
      expect(api.updateAutomation).toHaveBeenCalledExactlyOnceWith('stock', expect.objectContaining({
        activate: true, reauthorize: true, expectedRevision: 2, draftVersionId: 22,
      }))
    } finally {
      w.unmount()
    }
  })
  it('连续点击立即运行只发出一次带修订号和操作标识的请求', async () => {
    const w = shallowMount(AutomationCenter, { global })
    try {
      await flushPromises()
      const vm = w.vm as any
      const confirm = pending()
      vi.spyOn(ElMessageBox, 'confirm').mockReturnValue(confirm.promise as any)
      const request = vm.operate('run', row('a'))
      await vm.operate('run', row('a'))
      expect(api.runAutomationNow).not.toHaveBeenCalled()
      confirm.resolve('confirm')
      await request
      expect(api.runAutomationNow).toHaveBeenCalledExactlyOnceWith('a', 2, expect.stringMatching(/^[0-9-]{8,64}$/))
      expect(vm.history.row.automationKey).toBe('a')
    } finally {
      w.unmount()
    }
  })
  it('旧的账号检查晚到时不能解除新计划的启用限制', async () => {
    vi.useFakeTimers()
    const first = pending()
    api.previewAutomation.mockReturnValueOnce(first.promise).mockResolvedValue({
      data: {
        engineReady: true,
        identityStatus: 'AUTOMATION_RUN_AS_NO_MAPPING',
        nextFireTimes: ['2030-01-01'],
        target: {},
      },
    })
    const w = editor()
    try {
      const vm = w.vm as any
      await vi.advanceTimersByTimeAsync(260)
      vm.form.targetVersionId = 12
      await vi.advanceTimersByTimeAsync(260)
      first.resolve({
        data: { engineReady: true, identityStatus: 'RESOLVED', nextFireTimes: ['2030-01-01'], target: {} },
      })
      await nextTick()
      expect(api.previewAutomation).toHaveBeenCalledTimes(2)
      expect(vm.employeeReady).toBe(false)
      expect(vm.canActivate).toBe(false)
    } finally {
      w.unmount()
    }
  })
  it('切换服务用途后重新预检，员工授权、交互或撤权均不能放行', async () => {
    vi.useFakeTimers()
    const preview = { engineReady: true, identityStatus: 'RESOLVED', nextFireTimes: ['2030-01-01'], target: {} }
    api.previewAutomation.mockResolvedValue({ data: preview })
    const w = editor()
    try {
      const vm = w.vm as any
      await vi.advanceTimersByTimeAsync(260)
      vm.form.requireEmployee = false
      expect(vm.preview).toBeUndefined()
      await vi.advanceTimersByTimeAsync(260)
      expect(api.previewAutomation).toHaveBeenLastCalledWith(expect.objectContaining({
        executionPolicy: { requireEmployee: false },
      }))
      expect(vm.canActivate).toBeFalsy()
      vm.preview = { ...preview, identityStatus: 'SERVICE_AUTHORIZED', target: { hasInteraction: true } }
      expect(vm.canActivate).toBeFalsy()
      vm.preview = { ...preview, identityStatus: 'AUTOMATION_AUTHORIZATION_REVOKED' }
      expect(vm.canActivate).toBeFalsy()
      vm.preview = { ...preview, identityStatus: 'SERVICE_AUTHORIZED' }
      expect(vm.canActivate).toBe(true)
    } finally {
      w.unmount()
    }
  })
  it('按回执重投单个失败文件，禁止重发未知、已送达或无操作权的记录', async () => {
    const w = shallowMount(AutomationHistory, {
      global,
      props: { row: row('a') as any, writable: false, operable: true, canTrace: false, enabled: true },
    })
    try {
      await flushPromises()
      const vm = w.vm as any
      vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as any)
      const receipt = { id: 'receipt-1', status: 'FAILED', channel: 'EMPLOYEE_REPORT_BOX', retryAllowed: true }
      const item = { automationKey: 'a', id: 55, status: 'REVIEW', deliveries: [receipt] }
      for (const status of ['UNKNOWN', 'SUBMITTED', 'DELIVERED', 'GENERATED', 'UNAVAILABLE']) {
        receipt.status = status
        await vm.operate('delivery', item, receipt)
      }
      expect(api.retryAutomationOccurrence).not.toHaveBeenCalled()
      receipt.status = 'FAILED'
      await vm.operate('delivery', item, receipt)
      expect(api.retryAutomationOccurrence).toHaveBeenCalledWith('a', 55, 'receipt-1')
      await w.setProps({ operable: false })
      await vm.operate('delivery', item, receipt)
      expect(api.retryAutomationOccurrence).toHaveBeenCalledTimes(1)
      expect(api.runAutomationNow).not.toHaveBeenCalled()
    } finally {
      w.unmount()
    }
  })
  it('人工核对后展示已核对记录，不重新执行目标', async () => {
    const w = shallowMount(AutomationHistory, {
      global,
      props: {
        row: { ...row('a'), reviewCount: 1 } as any,
        writable: false,
        operable: true,
        canTrace: false,
        enabled: false,
      },
    })
    try {
      await flushPromises()
      expect(api.occurrencePage).toHaveBeenCalledWith('a', expect.objectContaining({ status: 'REVIEW' }))
      vi.spyOn(ElMessageBox, 'prompt').mockResolvedValue({ value: '  报表已到账  ', action: 'confirm' } as any)
      await (w.vm as any).operate('review', { automationKey: 'a', id: 55, status: 'REVIEW' })
      expect(api.reviewOccurrence).toHaveBeenCalledWith('a', 55, '报表已到账')
      expect(api.occurrencePage).toHaveBeenLastCalledWith('a', expect.objectContaining({ status: 'REVIEWED' }))
      expect(api.runAutomationNow).not.toHaveBeenCalled()
    } finally {
      w.unmount()
    }
  })
  it('触发完成和执行成功是不同状态，周期与时区单独呈现', () => {
    expect(statusLabel('COMPLETED')).toBe('已触发')
    expect(statusLabel('ACTIVE')).toBe('已启用')
    expect(occurrenceStatusLabel('REVIEWED')).toBe('已核对')
    expect(scheduleLabel({ scheduleLabel: version.cronExpression, triggerType: 'CRON' } as any)).toBe(
      '周一至周五 09:00',
    )
  })
})
