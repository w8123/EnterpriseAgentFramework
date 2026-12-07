import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WorkflowStudioExternalApiDrawer from './WorkflowStudioExternalApiDrawer.vue'

const mocks = vi.hoisted(() => ({
  getWorkflowExternalApiAccess: vi.fn(),
  updateWorkflowExternalApiEnabled: vi.fn(),
  rotateWorkflowExternalApiSecret: vi.fn(),
  listWorkflowExternalApiKeys: vi.fn(),
  createWorkflowExternalApiKey: vi.fn(),
  revokeWorkflowExternalApiKey: vi.fn(),
}))

vi.mock('@/api/workflow', () => ({
  getWorkflowExternalApiAccess: mocks.getWorkflowExternalApiAccess,
  updateWorkflowExternalApiEnabled: mocks.updateWorkflowExternalApiEnabled,
  rotateWorkflowExternalApiSecret: mocks.rotateWorkflowExternalApiSecret,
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
  hasSecret: false,
  secretHint: null,
  secretVersion: 0,
  secretRotatedAt: null,
  lastUsedAt: null,
  hasPublishedVersion: true,
  activeVersionId: 12,
  activeVersionNo: 2,
  endpointBasePath: '/api/v1/workflows/wf_demo_1',
}

function mountDrawer(props: Record<string, unknown> = {}) {
  return mount(WorkflowStudioExternalApiDrawer, {
    props: {
      open: true,
      workflowId: 'wf_demo_1',
      workflowName: '查询库存',
      canManage: true,
      sampleInputs: { sku: 'SKU-1' },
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
    mocks.listWorkflowExternalApiKeys.mockResolvedValue({ data: [] })
    vi.spyOn(ElMessage, 'success').mockImplementation(() => ({ close: () => {} }) as never)
    vi.spyOn(ElMessage, 'error').mockImplementation(() => ({ close: () => {} }) as never)
  })

  it('开启对外 API 后展示一次性明文秘钥并生成调用示例', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({ data: baseAccess })
    mocks.updateWorkflowExternalApiEnabled.mockResolvedValue({
      data: {
        access: {
          ...baseAccess,
          enabled: true,
          hasSecret: true,
          secretHint: 'rwk_11112222...9999',
          secretVersion: 1,
          secretRotatedAt: '2026-12-06T06:00:00',
        },
        secret: 'rwk_' + 'a'.repeat(64),
      },
    })

    const wrapper = mountDrawer()
    await flushPromises()

    expect(wrapper.text()).toContain('wf_demo_1')
    expect(wrapper.text()).toContain('/api/v1/workflows/wf_demo_1/run')
    expect(wrapper.text()).toContain('Authorization: Bearer <YOUR_WORKFLOW_SECRET>')

    await wrapper.get('.el-switch').trigger('click')
    await flushPromises()

    expect(mocks.updateWorkflowExternalApiEnabled).toHaveBeenCalledWith('wf_demo_1', true)
    expect(wrapper.text()).toContain('请立即保存本次生成的明文秘钥')
    expect(wrapper.find('.ext-api-secret-input input').element.getAttribute('value')
      ?? (wrapper.find('.ext-api-secret-input input').element as HTMLInputElement).value)
      .toBe('rwk_' + 'a'.repeat(64))
  })

  it('重置秘钥前要求二次确认，确认后替换展示新秘钥', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({
      data: {
        ...baseAccess,
        enabled: true,
        hasSecret: true,
        secretHint: 'rwk_11112222...9999',
        secretVersion: 1,
      },
    })
    mocks.rotateWorkflowExternalApiSecret.mockResolvedValue({
      data: {
        access: {
          ...baseAccess,
          enabled: true,
          hasSecret: true,
          secretHint: 'rwk_bbbbcccc...dddd',
          secretVersion: 2,
        },
        secret: 'rwk_' + 'b'.repeat(64),
      },
    })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    const wrapper = mountDrawer()
    await flushPromises()

    const rotateBtn = wrapper.findAll('button').find((b) => b.text().trim() === '重置秘钥')
    expect(rotateBtn).toBeDefined()
    await rotateBtn!.trigger('click')
    await flushPromises()

    expect(ElMessageBox.confirm).toHaveBeenCalledTimes(1)
    expect(mocks.rotateWorkflowExternalApiSecret).toHaveBeenCalledWith('wf_demo_1')
    expect((wrapper.find('.ext-api-secret-input input').element as HTMLInputElement).value)
      .toBe('rwk_' + 'b'.repeat(64))
  })

  it('无 workflow:publish 权限时以只读方式展示并隐藏重置秘钥按钮', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({
      data: {
        ...baseAccess,
        enabled: true,
        hasSecret: true,
        secretHint: 'rwk_11112222...9999',
        secretVersion: 1,
      },
    })

    const wrapper = mountDrawer({ canManage: false })
    await flushPromises()

    expect(wrapper.text()).toContain('workflow:publish')
    const rotateBtn = wrapper.findAll('button').find((b) => b.text().trim() === '重置秘钥')
    expect(rotateBtn).toBeUndefined()
  })

  it('支持创建命名多 API Key 并单独吊销', async () => {
    mocks.getWorkflowExternalApiAccess.mockResolvedValue({
      data: { ...baseAccess, enabled: true, hasSecret: true, secretHint: 'rwk_1111...9999', secretVersion: 1 },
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
  })
})
