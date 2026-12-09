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
    },
  },
}))

vi.mock('@/auth/platformSession', () => ({
  platformSessionUser: sessionUserRef,
}))

const listRecordsMock = vi.fn()
const patchRecordMock = vi.fn()
const sdkSyncMock = vi.fn()
const listPublicationsMock = vi.fn()
const getPublicationMock = vi.fn()
const addPublicationItemMock = vi.fn()
const publishPublicationMock = vi.fn()
const listToolsMock = vi.fn()

vi.mock('@/api/projectRetrofitRecords', () => ({
  listProjectRetrofitRecords: (...args: unknown[]) => listRecordsMock(...args),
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
  listPublicationsMock.mockReset()
  getPublicationMock.mockReset()
  addPublicationItemMock.mockReset()
  publishPublicationMock.mockReset()
  listToolsMock.mockReset()
})

async function mountAt(projectCode = 'newbee-mall') {
  sessionUserRef.value = {
    userId: 1,
    username: 'admin',
    displayName: 'Admin',
    roles: ['PLATFORM_ADMIN'],
    permissions: ['*'],
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/registry/projects/:projectCode/retrofit-records',
        name: 'ProjectRetrofitRecords',
        component: CapabilityRetrofitWorkbench,
      },
      { path: '/business-capabilities/:category/:workspace?', component: { template: '<div />' } },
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

  it('displays WorkBuddy provenance, side-effect downgrade alerts, excluded boundaries, and publishes accepted capabilities', async () => {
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
    listRecordsMock.mockResolvedValue({ data: recordPayload })
    listPublicationsMock.mockResolvedValue({
      data: { items: [{ id: 9, name: '新蜂商城员工服务', state: 'PUBLISHED' }] },
    })
    getPublicationMock.mockResolvedValue({ data: { id: 9, items: [] } })
    listToolsMock.mockResolvedValue([
      {
        id: 1,
        name: 'newbee_erpReceivablePage',
        qualifiedName: 'newbee-mall:erpReceivablePage',
        assetType: 'BUSINESS_METHOD',
        projectCode: 'newbee-mall',
      },
      {
        id: 2,
        name: 'newbee_erpSaleReturnCreate',
        qualifiedName: 'newbee-mall:erpSaleReturnCreate',
        assetType: 'BUSINESS_METHOD',
        projectCode: 'newbee-mall',
      },
    ])
    addPublicationItemMock.mockResolvedValue({ data: {} })
    publishPublicationMock.mockResolvedValue({ data: {} })

    const { wrapper: view } = await mountAt()
    expect(view.text()).toContain('WorkBuddy')
    expect(view.text()).toContain('开放应收款查询与销售退货单创建')
    expect(view.text()).toContain('读写不一致')
    expect(view.text()).toContain('汇报为 写操作，但平台同步契约为 只读')
    expect(view.text()).toContain('批量物理删除退货单')
    expect(view.text()).toContain('rf_1029384756')

    const publishBtn = view.findAll('button').find(btn => btn.text().includes('加入并发布新版本'))
    expect(publishBtn).toBeTruthy()
    await publishBtn!.trigger('click')
    await flushPromises()

    expect(addPublicationItemMock).toHaveBeenCalledTimes(2)
    expect(publishPublicationMock).toHaveBeenCalledWith(9)
  })
})
