import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WorkflowStudioExternalApiDrawer from './WorkflowStudioExternalApiDrawer.vue'

const mocks = vi.hoisted(() => ({
  listWorkflowVersions: vi.fn(),
  getWorkflowExternalApiAccess: vi.fn(),
  updateWorkflowExternalApiEnabled: vi.fn(),
  listWorkflowExternalApiKeys: vi.fn(),
  createWorkflowExternalApiKey: vi.fn(),
  revokeWorkflowExternalApiKey: vi.fn(),
}))

vi.mock('@/api/workflow', () => ({
  listWorkflowVersions: mocks.listWorkflowVersions,
  getWorkflowExternalApiAccess: mocks.getWorkflowExternalApiAccess,
  updateWorkflowExternalApiEnabled: mocks.updateWorkflowExternalApiEnabled,
  listWorkflowExternalApiKeys: mocks.listWorkflowExternalApiKeys,
  createWorkflowExternalApiKey: mocks.createWorkflowExternalApiKey,
  revokeWorkflowExternalApiKey: mocks.revokeWorkflowExternalApiKey,
}))

const baseAccess = {
  workflowId: 'wf_demo_1',
  projectId: 10,
  projectCode: 'erp-demo',
  workflowName: '查询库存',
  keySlug: 'stock_query',
  enabled: false,
  hasPublishedVersion: true,
  activeVersionId: 12,
  activeVersion: '2026.12-rc.3',
  endpointBasePath: '/api/v1/workflows/wf_demo_1',
}

function mountDrawer(props: Record<string, unknown> = {}) {
  return mount(WorkflowStudioExternalApiDrawer, {
    props: {
      open: true,
      workflowId: 'wf_demo_1',
      workflowName: '查询库存',
      canManage: true,
      ...props,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        AppDrawer: { template: '<section><slot /><footer><slot name="footer" /></footer></section>' },
      },
    },
  })
}

describe('WorkflowStudioExternalApiDrawer', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({ data: baseAccess })
    mocks.listWorkflowVersions.mockResolvedValue({ data: [
      { id: 11, workflowId: 'wf_demo_1', status: 'RETIRED', snapshotJson: '{}' },
      { id: 12, workflowId: 'wf_demo_1', status: 'ACTIVE', snapshotJson: JSON.stringify({
        inputSchemaJson: JSON.stringify({ properties: { sku: { default: "O'Brien" }, flag: { default: false } } }),
      }) },
    ] })
    mocks.listWorkflowExternalApiKeys.mockResolvedValue({ data: [] })
    vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: () => {} }) as never)
    vi.spyOn(ElMessage, 'error').mockImplementation(() => ({ close: () => {} }) as never)
  })

  it('开启总开关不生成密钥', async () => {
    mocks.updateWorkflowExternalApiEnabled.mockResolvedValue({ data: { ...baseAccess, enabled: true } })
    const wrapper = mountDrawer()
    await flushPromises()

    expect(wrapper.text()).toContain('wf_demo_1')
    expect(wrapper.text()).toContain('/api/v1/workflows/wf_demo_1/run')
    expect(wrapper.text()).toContain('2026.12-rc.3')
    expect(wrapper.text()).not.toContain('v2026.12-rc.3')
    expect(wrapper.text()).toContain("O'\"'\"'Brien")
    expect(wrapper.text()).toContain('"flag": false')
    expect(wrapper.text()).toContain('Authorization: Bearer <YOUR_WORKFLOW_SECRET>')

    await wrapper.get('.el-switch').trigger('click')
    await flushPromises()

    expect(mocks.updateWorkflowExternalApiEnabled).toHaveBeenCalledWith('wf_demo_1', true)
    expect(mocks.createWorkflowExternalApiKey).not.toHaveBeenCalled()
    expect(wrapper.find('.ext-api-secret-input').exists()).toBe(false)
  })

  it('无 workflow:publish 权限时以只读方式展示并隐藏创建按钮', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({
      data: {
        ...baseAccess,
        enabled: true,
      },
    })

    const wrapper = mountDrawer({ canManage: false })
    await flushPromises()

    expect(wrapper.text()).toContain('workflow:publish')
    const createBtn = wrapper.findAll('button').find((b) => b.text().trim() === '新建 Key')
    expect(createBtn).toBeUndefined()
  })

  it('支持创建命名多 API Key 并单独吊销', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({
      data: { ...baseAccess, enabled: true },
    })
    const createdKey = {
      keyId: 'wfk_0123456789abcdef01234567',
      workflowId: 'wf_demo_1',
      name: 'ERP 生产',
      secretHint: 'rwk_ccccdddd...eeee',
      rateLimitPerMinute: 120,
      expiresAt: '2027-01-01T00:00:00',
      revokedAt: null,
      lastUsedAt: null,
      createdAt: '2026-12-06T08:00:00',
      active: true,
    }
    mocks.createWorkflowExternalApiKey.mockResolvedValue({
      data: { key: createdKey, secret: 'rwk_' + 'c'.repeat(64) },
    })
    mocks.revokeWorkflowExternalApiKey.mockResolvedValue({
      data: { ...createdKey, revokedAt: '2026-12-06T09:00:00', active: false },
    })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    const wrapper = mountDrawer()
    await flushPromises()

    await wrapper.get('.ext-api-key-name-input input').setValue('ERP 生产')
    const createBtn = wrapper.findAll('button').find((b) => b.text().trim() === '新建 Key')
    expect(createBtn).toBeDefined()
    await createBtn!.trigger('click')
    await flushPromises()

    expect(mocks.createWorkflowExternalApiKey).toHaveBeenCalledWith('wf_demo_1', {
      name: 'ERP 生产',
      expiresInDays: null,
      rateLimitPerMinute: null,
    })
    expect(wrapper.text()).toContain('ERP 生产')
    expect((wrapper.find('.ext-api-secret-input input').element as HTMLInputElement).value)
      .toBe('rwk_' + 'c'.repeat(64))

    const revokeBtn = wrapper.findAll('button').find((b) => b.text().trim() === '吊销')
    expect(revokeBtn).toBeDefined()
    await revokeBtn!.trigger('click')
    await flushPromises()

    expect(mocks.revokeWorkflowExternalApiKey).toHaveBeenCalledWith('wf_demo_1', 'wfk_0123456789abcdef01234567')
    expect(wrapper.text()).toContain('已吊销')
    expect(wrapper.find('.ext-api-secret-input').exists()).toBe(false)
  })
})
