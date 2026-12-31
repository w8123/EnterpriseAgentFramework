import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import McpWriteApprovalList from './McpWriteApprovalList.vue'

const mocks = vi.hoisted(() => ({
  list: vi.fn(),
  get: vi.fn(),
  approve: vi.fn(),
  reject: vi.fn(),
  push: vi.fn(),
  refresh: vi.fn(),
  manageProject: 'yudao-erp',
  query: {} as Record<string, string>,
}))

vi.mock('@/auth/platformSession', () => ({ platformSessionUser: {
  get value() {
    return { permissionGrants: [
      { permissionCode: 'mcp-hub:read', scopeType: 'GLOBAL', scopeValue: '*' },
      { permissionCode: 'mcp-hub:write-approval:manage', scopeType: 'PROJECT', scopeValue: mocks.manageProject },
    ] }
  },
} }))
vi.mock('@/store/personalWork', () => ({ usePersonalWork: () => ({ invalidate: mocks.refresh }) }))
vi.mock('@/api/mcp', () => ({
  listMcpWriteApprovals: (...args: unknown[]) => mocks.list(...args),
  getMcpWriteApproval: (...args: unknown[]) => mocks.get(...args),
  approveMcpWriteApproval: (...args: unknown[]) => mocks.approve(...args),
  rejectMcpWriteApproval: (...args: unknown[]) => mocks.reject(...args),
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }), useRoute: () => ({ query: mocks.query }) }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }))

const pending = {
  id: 7, state: 'PENDING', tenantId: 'default', connectionId: 1, userName: '张三', externalUserId: '1',
  toolKind: 'CLAUDE_CODE', projectCode: 'yudao-erp', systemName: '芋道 ERP', publicationId: 1, revisionNo: 2,
  toolName: 'yudao_erp_erpCustomerCreate', toolDescription: '新建客户', sourceKind: 'CAPABILITY',
  sourceRef: 'yudao-erp:erpCustomerCreate', riskLevel: 'WRITE', arguments: { name: '华东客户' },
  decidedBy: null, decidedAt: null, decisionComment: null, executedAt: null, result: null, errorCode: null,
  runId: null, traceId: null, expiresAt: '2026-10-26T10:00:00', createdAt: '2026-10-25T10:00:00',
}

function mountPage() {
  return mount(McpWriteApprovalList, {
    global: {
      stubs: {
        LiquidGlassTable: { name: 'LiquidGlassTable', emits: ['change'], template: '<section><slot name="toolbar" /><slot /></section>' },
        LiquidGlassFilterBar: { template: '<div><slot /></div>' },
        LiquidGlassInput: { template: '<input />' },
        LiquidGlassSelect: { template: '<select><slot /></select>' },
        LiquidGlassNotice: { props: ['title'], template: '<p class="notice">{{ title }}</p>' },
        LiquidGlassButton: { emits: ['click'], template: '<button class="lg-button" @click="$emit(\'click\')"><slot /></button>' },
        AppDialog: { props: ['modelValue'], template: '<div v-if="modelValue" class="dialog"><slot /><slot name="footer" /></div>' },
        ElOption: true,
        ElTable: { template: '<div><slot /></div>' },
        ElTableColumn: { props: ['label'], template: '<div v-if="label === \'要做的操作\'" class="operation"><slot :row="$parent.$attrs.data[0]" v-if="$parent.$attrs.data?.length" /></div>' },
        ElTag: { template: '<span><slot /></span>' },
        ElDescriptions: { template: '<dl><slot /></dl>' },
        ElDescriptionsItem: { props: ['label'], template: '<div><dt>{{ label }}</dt><dd><slot /></dd></div>' },
        ElInput: { props: ['modelValue'], emits: ['update:modelValue'], template: '<textarea class="comment" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
        ElButton: { emits: ['click'], template: '<button class="el-btn" @click="$emit(\'click\')"><slot /></button>' },
      },
      directives: { loading: {} },
    },
  })
}

describe('McpWriteApprovalList', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.manageProject = 'yudao-erp'
    mocks.query = { id: '7' }
    mocks.list.mockResolvedValue({ data: { items: [pending], total: 1, pendingCount: 1, limit: 20, offset: 0 } })
    mocks.get.mockResolvedValue({ data: pending })
  })

  it('clears the previous pending count when refresh fails', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('1 项待审批')
    mocks.list.mockRejectedValueOnce(new Error('读取失败'))
    wrapper.getComponent({ name: 'LiquidGlassTable' }).vm.$emit('change', 2, 20)
    await flushPromises()
    expect(mocks.list).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('1 项待审批')
    wrapper.unmount()
  })

  it.each([[' 新建客户 ', '新建客户'], ['  ', pending.toolName], [null, pending.toolName]])(
    'labels the operation using the reviewed description %s and retains the exact tool name',
    async (toolDescription, label) => {
      mocks.query = {}
      mocks.list.mockResolvedValue({ data: { items: [{ ...pending, toolDescription }], total: 1, pendingCount: 1 } })
      const wrapper = mountPage()
      await flushPromises()
      const operation = wrapper.get('.operation strong')
      expect(operation.text()).toBe(`#7 · ${label}`)
      expect(operation.attributes('title')).toBe(pending.toolName)
    },
  )

  it('keeps the system selected in the usage drawer when opening all approval states', async () => {
    mocks.query = { keyword: '101', state: 'ALL', projectCode: 'yudao-erp' }
    mountPage()
    await flushPromises()
    expect(mocks.list).toHaveBeenCalledWith(expect.objectContaining({ projectCode: 'yudao-erp', keyword: '101', state: undefined }))
  })

  it('opens pending requests by default and approves with the comment', async () => {
    mocks.approve.mockResolvedValue({ data: { ...pending, state: 'SUCCEEDED', decidedBy: 'manager01' } })
    const wrapper = mountPage()
    await flushPromises()

    expect(mocks.list).toHaveBeenCalledWith(expect.objectContaining({ state: 'PENDING' }))
    expect(wrapper.text()).toContain('1 项待审批')
    expect(wrapper.find('.dialog').text()).toContain('华东客户')

    await wrapper.find('.comment').setValue('同意')
    const approveButton = wrapper.findAll('.lg-button').find((button) => button.text() === '通过并执行')
    await approveButton!.trigger('click')
    await flushPromises()

    expect(mocks.approve).toHaveBeenCalledWith(7, '同意')
    expect(mocks.refresh).toHaveBeenCalledOnce()
    expect(wrapper.find('.dialog').text()).not.toContain('通过并执行')
  })

  it('never offers decisions for a linked employee or when the fresh detail fails', async () => {
    mocks.get.mockResolvedValueOnce({ data: { ...pending, ownRequest: true } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.find('.dialog').text()).toContain('其他审批人')
    expect(wrapper.find('.comment').exists()).toBe(false)
    mocks.get.mockRejectedValueOnce(new Error('权限失效'))
    const failed = mountPage()
    await flushPromises()
    expect(failed.find('.dialog').text()).toContain('权限失效')
    expect(failed.find('.comment').exists()).toBe(false)
  })

  it('cannot decide a request from a different project even with global read access', async () => {
    mocks.manageProject = 'crm'
    const wrapper = mountPage()
    await flushPromises()

    const labels = wrapper.findAll('.lg-button').map((button) => button.text())
    expect(labels).not.toContain('通过并执行')
    expect( labels).not.toContain('驳回')
    expect(wrapper.find('.comment').exists()).toBe(false)
  })

  it('opens RunOps detail route directly by traceId when clicking runId and translates AI tool labels', async () => {
    mocks.get.mockResolvedValue({ data: { ...pending, state: 'SUCCEEDED', toolKind: 'WORKBUDDY', runId: 'run-42', traceId: 'trace-run-42' } })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('.dialog').text()).toContain('WorkBuddy')
    const runBtn = wrapper.findAll('.el-btn').find((button) => button.text() === 'run-42')
    expect(runBtn).toBeDefined()
    await runBtn!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith('/runops/trace-run-42')
  })

  it('shows a run without a trace as text only', async () => {
    mocks.get.mockResolvedValue({ data: { ...pending, state: 'SUCCEEDED', runId: 'run-42' } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.find('.dialog').text()).toContain('run-42')
    expect(wrapper.findAll('.el-btn').some(button => button.text() === 'run-42')).toBe(false)
  })
})
