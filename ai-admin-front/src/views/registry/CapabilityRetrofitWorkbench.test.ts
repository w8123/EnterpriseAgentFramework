import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import CapabilityRetrofitWorkbench from './CapabilityRetrofitWorkbench.vue'
import type { ProjectRetrofitRecordListResponse } from '@/api/projectRetrofitRecords'
const { sessionUserRef } = vi.hoisted(() => ({
  sessionUserRef: {
    value: {
      userId: 1,
      username: 'admin',
      displayName: 'Admin',
      roles: ['PLATFORM_ADMIN'],
      permissions: ['*'],
      permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }],
    },
  },
}))

vi.mock('@/auth/platformSession', () => ({
  platformSessionUser: sessionUserRef,
}))

const listRecordsMock = vi.fn()
const getRecordMock = vi.fn()
const patchRecordMock = vi.fn()
const sdkSyncMock = vi.fn()
const listPublicationsMock = vi.fn()
const getPublicationMock = vi.fn()
const addPublicationItemMock = vi.fn()
const publishPublicationMock = vi.fn()
const listToolsMock = vi.fn()

vi.mock('@/api/projectRetrofitRecords', () => ({
  listProjectRetrofitRecords: (...args: unknown[]) => listRecordsMock(...args),
  getProjectRetrofitRecord: (...args: unknown[]) => getRecordMock(...args),
  patchProjectRetrofitRecord: (...args: unknown[]) => patchRecordMock(...args),
  triggerProjectRetrofitSdkSync: (...args: unknown[]) => sdkSyncMock(...args),
}))

vi.mock('@/api/mcp', () => ({
  listMcpPublications: (...args: unknown[]) => listPublicationsMock(...args),
  getMcpPublication: (...args: unknown[]) => getPublicationMock(...args),
  addMcpPublicationItem: (...args: unknown[]) => addPublicationItemMock(...args),
  publishMcpPublication: (...args: unknown[]) => publishPublicationMock(...args),
}))

vi.mock('@/api/tool', () => ({
  listAllTools: (...args: unknown[]) => listToolsMock(...args),
}))

vi.mock('@/components/ai-access/AiHandoffButton.vue', () => ({
  default: {
    props: ['label', 'scenario'],
    template: '<button type="button" :data-scenario="scenario">{{ label || "交给我的 AI" }}</button>',
  },
}))

let wrapper: ReturnType<typeof mount> | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  listRecordsMock.mockReset()
  patchRecordMock.mockReset()
  sdkSyncMock.mockReset()
  getRecordMock.mockReset()
  listPublicationsMock.mockReset()
  getPublicationMock.mockReset()
  addPublicationItemMock.mockReset()
  publishPublicationMock.mockReset()
  listToolsMock.mockReset()
})

async function mountAt(projectCode = 'newbee-mall', sessionOverrides?: Record<string, unknown>) {
  sessionUserRef.value = {
    userId: 1,
    username: 'admin',
    displayName: 'Admin',
    roles: ['PLATFORM_ADMIN'],
    permissions: ['*'],
    permissionGrants: [{ permissionCode: '*', scopeType: 'GLOBAL', scopeValue: '*' }],
    ...sessionOverrides,
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/registry/projects/:projectCode/retrofit-records',
        name: 'ProjectRetrofitRecords',
        component: CapabilityRetrofitWorkbench,
      },
      { path: '/registry/projects/:projectCode/resources', name: 'ProjectBusinessResources', component: { template: '<div />' } },
      { path: '/workflows', name: 'WorkflowList', component: { template: '<div />' } },
    ],
  })
  await router.push(`/registry/projects/${projectCode}/retrofit-records`)
  await router.isReady()
  wrapper = mount(CapabilityRetrofitWorkbench, {
    global: { plugins: [router, ElementPlus] },
  })
  await flushPromises()
  return { wrapper, router }
}

describe('CapabilityRetrofitWorkbench (AI 改造记录)', () => {
  it('renders clean zero-record guidance without legacy task-dispatch form or claim codes', async () => {
    const emptyPayload: ProjectRetrofitRecordListResponse = {
      project: {
        projectId: 42,
        projectCode: 'newbee-mall',
        projectName: '新蜂商城演示',
        sdkBacked: true,
        sdkLanguage: 'java',
        instanceOnline: true,
      },
      summary: { total: 0, actionRequired: 0, live: 0, planOnly: 0, archived: 0, availableTools: [] },
      items: [],
    }
    listRecordsMock.mockResolvedValue({ data: emptyPayload })

    const { wrapper: view } = await mountAt()
    expect(view.text()).toContain('AI 改造记录 · 新蜂商城演示')
    expect(view.text()).toContain('还没有 AI 改造记录')
    expect(view.text()).toContain('在你的 AI 工具中直接对话')
    expect(view.text()).not.toContain('新建任务')
    expect(view.text()).not.toContain('重新生成领取码')
  })

  function retrofitPayload() {
    const recordPayload: ProjectRetrofitRecordListResponse = {
      project: {
        projectId: 42,
        projectCode: 'newbee-mall',
        projectName: '新蜂商城演示',
        sdkBacked: true,
        sdkLanguage: 'java',
        instanceOnline: true,
      },
      summary: {
        total: 1,
        actionRequired: 1,
        live: 0,
        planOnly: 0,
        archived: 0,
        availableTools: ['WORKBUDDY'],
      },
      items: [
        {
          recordCode: 'rf_1029384756',
          projectId: 42,
          projectCode: 'newbee-mall',
          title: '开放应收款查询与销售退货单创建',
          objective: '让销售和财务能在助手里查询应收款并提交退货单',
          stage: 'IMPLEMENTED',
          mode: 'SDK_DECLARATION',
          deliveryStatus: 'PENDING_REVIEW',
          hasContractMismatch: true,
          hasRiskDowngrade: true,
          planSummary: '在 Service 层补充 @ReachCapability 声明，开启业务身份桥。',
          toolKind: 'WORKBUDDY',
          toolLabel: '我的 WorkBuddy 连接',
          revision: 2,
          reviewerNote: null,
          archived: false,
          createdBy: 'alice',
          updatedBy: 'alice',
          createdAt: '2026-12-08T17:10:00',
          updatedAt: '2026-12-08T17:20:00',
          stats: {
            totalCapabilities: 2,
            readCount: 1,
            writeCount: 1,
            irreversibleCount: 0,
            syncedCount: 2,
            pendingReviewCount: 0,
            acceptedCount: 2,
            disabledCount: 0,
            publishedCount: 0,
            mismatchCount: 1,
            riskDowngradeCount: 1,
            excludedCount: 1,
            changedFileCount: 2,
          },
          capabilities: [
            {
              name: 'erpReceivablePage',
              kind: 'BUSINESS_METHOD',
              title: '查询应收款',
              sideEffect: 'READ',
              businessIdentityRequired: true,
              symbol: 'ErpReceivableServiceImpl#page',
              platformState: 'ACCEPTED',
              actualSideEffect: 'READ',
              qualifiedName: 'newbee-mall:erpReceivablePage',
              catalogToolName: 'newbee_erpReceivablePage',
              contractMismatch: false,
              riskDowngrade: false,
              publishedMcps: [],
            },
            {
              name: 'erpSaleReturnCreate',
              kind: 'BUSINESS_METHOD',
              title: '新建销售退货单',
              sideEffect: 'WRITE',
              businessIdentityRequired: true,
              symbol: 'ErpSaleReturnServiceImpl#create',
              platformState: 'ACCEPTED',
              actualSideEffect: 'READ',
              qualifiedName: 'newbee-mall:erpSaleReturnCreate',
              catalogToolName: 'newbee_erpSaleReturnCreate',
              contractMismatch: true,
              riskDowngrade: true,
              mismatchMessage: '汇报为 写操作，但平台同步契约为 只读（可能漏标写操作/不可逆声明）',
              publishedMcps: [],
            },
          ],
          excludedItems: [
            {
              target: 'ErpSaleReturnServiceImpl#deleteAll',
              title: '批量物理删除退货单',
              reason: '高危物理删除无单据状态保护，本次明确排除',
            },
          ],
          relatedAssets: [],
          changedFiles: ['src/main/java/ErpReceivableServiceImpl.java'],
          gitBranch: 'feat/ai-erp',
          gitCommit: '9f8e7d6c5b',
          tests: [{ name: 'ERP 单元测试', status: 'PASS', command: 'mvn test' }],
          nextAction: {
            kind: 'FIX_CONTRACT_MISMATCH',
            tone: 'error',
            message: '检测到 1 项能力的平台实际读写级别低于 AI 汇报预期，请修正代码或核对契约后再开放。',
          },
        },
      ],
    }
    return recordPayload
  }

  it('shows a downgrade and blocks publication until the contract is corrected', async () => {
    listRecordsMock.mockResolvedValue({ data: retrofitPayload() })
    listPublicationsMock.mockResolvedValue({ data: { items: [{ id: 9, name: '新蜂商城员工服务', state: 'PUBLISHED' }] } })

    const { wrapper: view, router } = await mountAt()
    expect(view.text()).toContain('WorkBuddy')
    expect(view.text()).toContain('开放应收款查询与销售退货单创建')
    expect(view.text()).toContain('读写不一致')
    expect(view.text()).toContain('汇报为 写操作，但平台同步契约为 只读')
    expect(view.text()).toContain('批量物理删除退货单')
    expect(view.text()).toContain('rf_1029384756')

    expect(view.text()).toContain('风险降级的记录不能发布')
    expect(view.findAll('button').some(btn => btn.text().includes('加入并发布新版本'))).toBe(false)
    expect(addPublicationItemMock).not.toHaveBeenCalled()
    expect(publishPublicationMock).not.toHaveBeenCalled()
    await view.findAll('button').find(btn => btn.text() === '去查看')!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/registry/projects/newbee-mall/resources')
    expect(router.currentRoute.value.query).toMatchObject({ tab: 'capabilities', projectId: '42',
      type: 'BUSINESS_METHOD', methodDetail: 'newbee-mall:erpReceivablePage' })
  })

  async function readyToPublish() {
    const payload = retrofitPayload()
    const record = payload.items[0]
    record.hasContractMismatch = record.hasRiskDowngrade = false
    record.stats.mismatchCount = record.stats.riskDowngradeCount = 0
    const http = record.capabilities[1]
    Object.assign(http, { kind: 'HTTP_API', actualSideEffect: 'WRITE', qualifiedName: 'http-api:mall:refund',
      riskDowngrade: false, contractMismatch: false, mismatchMessage: null })
    listRecordsMock.mockResolvedValue({ data: payload })
    getRecordMock.mockResolvedValue({ data: record })
    const publication = { id: 9, name: 'newbee-mall', state: 'PUBLISHED', currentRevisionId: 10 }
    listPublicationsMock.mockResolvedValue({ data: { items: [publication] } })
    getPublicationMock.mockResolvedValue({ data: { publication, items: [] } })
    const tools = record.capabilities.map(cap => ({ projectId: 42, projectCode: record.projectCode, enabled: true,
      sourceAvailability: 'READY', name: cap.catalogToolName, assetType: cap.kind, qualifiedName: cap.qualifiedName }))
    listToolsMock.mockResolvedValue(tools)
    addPublicationItemMock.mockImplementation((publicationId, source) => ({ data: { publicationId, ...source, enabled: true } }))
    publishPublicationMock.mockResolvedValue({ data: { publication: { ...publication, currentRevisionId: 11 } } })
    const { wrapper: view, router } = await mountAt()
    const button = view.findAll('button').find(btn => btn.text().includes('加入并发布新版本'))!
    expect(button.attributes('disabled')).toBeDefined()
    view.get('.publish-controls').getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 9)
    await flushPromises()
    expect(button.attributes('disabled')).toBeUndefined()
    return { button, record, tools, publication, router, view }
  }

  it('publishes an explicitly selected service with distinct method and HTTP references', async () => {
    const { button } = await readyToPublish()
    await button.trigger('click')
    await flushPromises()
    expect(addPublicationItemMock.mock.calls).toEqual([
      [9, { sourceKind: 'CAPABILITY', sourceRef: 'newbee_erpReceivablePage' }],
      [9, { sourceKind: 'HTTP_API', sourceRef: 'http-api:mall:refund' }],
    ])
    expect(publishPublicationMock).toHaveBeenCalledWith(9)
  })

  it.each(['missing', 'archived', 'changed', 'mismatch'])('blocks all writes before adding a partial draft: %s', async reason => {
    const { button, record, tools, publication } = await readyToPublish()
    if (reason === 'missing') listToolsMock.mockResolvedValueOnce(tools.slice(0, 1))
    if (reason === 'archived') getPublicationMock.mockResolvedValueOnce({ data: { publication: { ...publication, state: 'ARCHIVED' }, items: [] } })
    if (reason === 'changed') getRecordMock.mockResolvedValueOnce({ data: { ...record, revision: record.revision + 1 } })
    if (reason === 'mismatch') getRecordMock.mockResolvedValueOnce({ data: { ...record, hasRiskDowngrade: true } })
    await button.trigger('click')
    await flushPromises()
    expect(addPublicationItemMock).not.toHaveBeenCalled()
    expect(publishPublicationMock).not.toHaveBeenCalled()
  })

  it('preserves existing items and reports publication failure without claiming success', async () => {
    const { button, publication, view } = await readyToPublish()
    getPublicationMock.mockResolvedValueOnce({ data: { publication, items: [
      { publicationId: 9, enabled: true, sourceKind: 'HTTP_API', sourceRef: 'http-api:mall:refund' },
    ] } })
    publishPublicationMock.mockRejectedValueOnce(new Error('预检未通过'))
    await button.trigger('click')
    await flushPromises()
    expect(addPublicationItemMock).toHaveBeenCalledTimes(1)
    expect(view.text()).toContain('发布未完成')
    expect(view.text()).toContain('预检未通过')
  })

  it('reconciles frontend page and page-action assets and jumps directly to Page Management drawer', async () => {
    const pagePayload: ProjectRetrofitRecordListResponse = {
      project: {
        projectId: 42,
        projectCode: 'newbee-mall',
        projectName: '新蜂商城演示',
        sdkBacked: true,
        sdkLanguage: 'java',
        instanceOnline: true,
      },
      summary: { total: 1, actionRequired: 1, live: 0, planOnly: 0, archived: 0, availableTools: ['CURSOR'] },
      items: [
        {
          recordCode: 'rf_page_001',
          projectId: 42,
          projectCode: 'newbee-mall',
          title: '接入运营订单页筛选动作',
          objective: '支持在订单列表页由助手筛选状态',
          stage: 'IMPLEMENTED',
          mode: 'SDK_DECLARATION',
          deliveryStatus: 'PENDING_REVIEW',
          hasContractMismatch: false,
          hasRiskDowngrade: false,
          planSummary: '注册 PageBridge filterOrders 动作。',
          toolKind: 'CURSOR',
          revision: 1,
          archived: false,
          createdBy: 'alice',
          updatedBy: 'alice',
          stats: {
            totalCapabilities: 0,
            readCount: 0,
            writeCount: 0,
            irreversibleCount: 0,
            syncedCount: 0,
            pendingReviewCount: 0,
            acceptedCount: 0,
            disabledCount: 0,
            publishedCount: 0,
            mismatchCount: 0,
            riskDowngradeCount: 0,
            totalPageAssets: 2,
            syncedPageAssets: 2,
            pendingReviewPageAssets: 1,
            verifiedPageAssets: 1,
            excludedCount: 0,
            changedFileCount: 1,
          },
          capabilities: [],
          excludedItems: [],
          relatedAssets: [
            {
              kind: 'EMBED_PAGE',
              key: 'nb2-admin-order',
              title: '运营订单页',
              platformState: 'VERIFIED',
              matchedPageId: 101,
              matchedPageKey: 'nb2-admin-order',
            },
            {
              kind: 'PAGE_ACTION',
              key: 'nb2-admin-order:filterOrders',
              title: '筛选订单',
              platformState: 'PENDING_REVIEW',
              reviewStatus: 'CONTRACT_CHANGED',
              matchedPageId: 101,
              matchedPageKey: 'nb2-admin-order',
              matchedActionKey: 'filterOrders',
            },
          ],
          changedFiles: ['src/views/Order.vue'],
          tests: [],
          nextAction: {
            kind: 'REVIEW_PAGES',
            tone: 'warning',
            message: '有 1 项前端页面动作等待审核操作效果，请前往「页面管理」核对效果声明。',
          },
        },
      ],
    }
    listRecordsMock.mockResolvedValue({ data: pagePayload })

    const { wrapper: view, router } = await mountAt()
    expect(view.text()).toContain('2 项页面/动作')
    expect(view.text()).toContain('涉及前端页面与动作 · 平台实时对账（2）')
    expect(view.text()).toContain('验证成功')
    expect(view.text()).toContain('契约变化待重审')

    const inspectBtns = view.findAll('button').filter(btn => btn.text() === '去核对')
    expect(inspectBtns).toHaveLength(2)
    await inspectBtns[1]!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/registry/projects/newbee-mall/resources')
    expect(router.currentRoute.value.query).toEqual({
      tab: 'pages',
      pageKey: 'nb2-admin-order',
      pageId: '101',
      actionKey: 'filterOrders',
      panel: 'actions',
    })
  })

  it('checks project-scoped platform:write permission for write actions', async () => {
    const payload: ProjectRetrofitRecordListResponse = {
      project: {
        projectId: 42,
        projectCode: 'newbee-mall',
        projectName: '新蜂商城演示',
        sdkBacked: true,
        sdkLanguage: 'java',
        instanceOnline: true,
      },
      summary: { total: 1, actionRequired: 0, live: 1, planOnly: 0, archived: 0, availableTools: ['CODEX'] },
      items: [
        {
          recordCode: 'rf_perm_1',
          projectId: 42,
          projectCode: 'newbee-mall',
          title: '权限测试记录',
          objective: '验证项目级写权限',
          stage: 'IMPLEMENTED',
          mode: 'SDK_DECLARATION',
          deliveryStatus: 'LIVE',
          hasContractMismatch: false,
          hasRiskDowngrade: false,
          planSummary: '测试',
          toolKind: 'CODEX',
          revision: 1,
          archived: false,
          createdBy: 'alice',
          updatedBy: 'alice',
          stats: {
            totalCapabilities: 0,
            readCount: 0,
            writeCount: 0,
            irreversibleCount: 0,
            syncedCount: 0,
            pendingReviewCount: 0,
            acceptedCount: 0,
            disabledCount: 0,
            publishedCount: 0,
            mismatchCount: 0,
            riskDowngradeCount: 0,
            excludedCount: 0,
            changedFileCount: 0,
          },
          capabilities: [],
          excludedItems: [],
          relatedAssets: [],
          changedFiles: [],
          tests: [],
        },
      ],
    }
    listRecordsMock.mockResolvedValue({ data: payload })

    // User only has platform:write on 'other-project', NOT on 'newbee-mall'
    const { wrapper: foreignView } = await mountAt('newbee-mall', {
      roles: ['PROJECT_DEVELOPER'],
      permissions: ['platform:read', 'platform:write'],
      permissionGrants: [
        { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'newbee-mall' },
        { permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'other-project' },
      ],
    })
    expect((foreignView.vm as unknown as { canWrite: boolean }).canWrite).toBe(false)
    foreignView.unmount()

    // User has platform:write on 'newbee-mall'
    const { wrapper: authorizedView } = await mountAt('newbee-mall', {
      roles: ['PROJECT_DEVELOPER'],
      permissions: ['platform:read', 'platform:write'],
      permissionGrants: [
        { permissionCode: 'platform:read', scopeType: 'PROJECT', scopeValue: 'newbee-mall' },
        { permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'newbee-mall' },
      ],
    })
    expect((authorizedView.vm as unknown as { canWrite: boolean }).canWrite).toBe(true)
  })
})
