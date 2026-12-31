import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import HttpApiDetailDialog from './HttpApiDetailDialog.vue'

const cards = vi.hoisted(() => vi.fn())
vi.mock('@/api/projectSemantics', () => ({ getSemanticCards: cards }))
const mocks = vi.hoisted(() => ({ detail: vi.fn(), connection: vi.fn(), references: vi.fn(), credentials: vi.fn(),
  sessionId: null as { value: string } | null, push: vi.fn() }))
vi.mock('@/api/httpApi', () => ({ getHttpApi: mocks.detail, getHttpApiConnection: mocks.connection,
  getHttpApiReferences: mocks.references, getHttpApiInvocation: vi.fn(), acceptHttpApi: vi.fn(),
  invokeHttpApi: vi.fn(), saveHttpApiConnection: vi.fn(), saveHttpApiProjectDefaultConnection: vi.fn(),
  removeHttpApiConnectionOverride: vi.fn(), removeManualHttpApi: vi.fn() }))
vi.mock('@/api/workflowCredential', () => ({ listWorkflowCredentials: mocks.credentials }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue')
  const sessionId = ref('test-session')
  mocks.sessionId = sessionId
  return { platformSessionId: sessionId, platformSessionUser: ref({ userId: 7, permissionGrants: [] }) }
})
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }),
  onBeforeRouteLeave: vi.fn(), onBeforeRouteUpdate: vi.fn() }))

const owner = { summary: { id: 1, projectId: 41, projectCode: 'orders', environment: 'dev',
    qualifiedName: 'http-api:orders:dev:' + '1'.repeat(64), sourceKinds: ['MANUAL'],
  httpMethod: 'GET', routeTemplate: '/orders/{orderId}', sourceStatus: 'ACCEPTED',
  sourceConfirmed: true, candidateContractHash: 'a', acceptedContractHash: 'a', sourceSetRevision: 'b' },
  contract: { sideEffect: 'READ_ONLY', authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] },
    parameters: [], responses: [] },
  acceptedContract: { authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] }, parameters: [] },
  sources: [] }
let wrapper: ReturnType<typeof mount>
function start(props: Record<string, unknown> = {}) {
  wrapper = mount(HttpApiDetailDialog, {
    props: { modelValue: true, apiId: 1, resourceOwner: owner.summary, ...props },
    attachTo: document.body,
    global: { plugins: [ElementPlus], stubs: { RouterLink: { props: ['to'], template: '<a :data-route="JSON.stringify(to)"><slot /></a>' } } },
  })
}

beforeEach(() => {
  vi.clearAllMocks()
  if (mocks.sessionId) mocks.sessionId.value = 'test-session'
  mocks.detail.mockResolvedValue({ data: owner })
  mocks.connection.mockResolvedValue({ data: { status: 'CONFIGURED', revision: 1, origin: 'http://127.0.0.1:1', authMode: 'NONE' } })
  mocks.credentials.mockResolvedValue({ data: [] })
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

describe('HTTP API detail inspector dialog', () => {
  it('loads business semantics only when selected for the exact owner', async () => {
    const qualifiedName = owner.summary.qualifiedName
    cards.mockResolvedValueOnce({ data: { projectCode: 'orders', domains: [], cards: [
      { qualifiedName, assetKind: 'HTTP_API', summary: '已核实的订单口径' },
    ] } })
    start(); await flushPromises()
    expect(cards).not.toHaveBeenCalled()
    ;(document.querySelector('#tab-semantics') as HTMLElement).click()
    await flushPromises()
    expect(cards).toHaveBeenCalledWith('orders', { qualifiedName, pageSize: 1 })
    expect(document.querySelector('#pane-semantics')?.textContent).toContain('已核实的订单口径')
  })

  it('starts with the contract and exposes the five task sections in a capability inspector dialog', async () => {
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    expect(document.querySelector('.capability-inspector.http-api-inspector')).not.toBeNull()
    expect(Array.from(document.querySelectorAll('[role="tab"]')).map(tab => tab.textContent?.trim())).toEqual([
      '输入与返回', '业务语义', '试调用', '使用位置', '接入信息',
    ])
    expect(document.querySelector('#tab-contract')?.getAttribute('aria-selected')).toBe('true')
    expect(document.querySelector('#tab-description')).toBeNull()
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(document.querySelector('#tab-technical')?.getAttribute('aria-selected')).toBe('true')
    expect(document.querySelector('[aria-labelledby="api-source-heading"]')).not.toBeNull()
  })

  it.each(['API_MARKET_OPERATION', 'UNKNOWN'])('blocks unsupported source %s before loading a connection', async kind => {
    mocks.detail.mockResolvedValue({ data: { ...owner, summary: { ...owner.summary, sourceKinds: [kind] } } })
    start(); await flushPromises()
    expect(document.body.textContent).toContain('来源或标识不受支持')
    expect(mocks.connection).not.toHaveBeenCalled()
  })

  it('separates supported published POST execution from the unchanged Studio read-only boundary', async () => {
    const accepted = { ...owner.acceptedContract, sideEffect: 'WRITE', requestBody: {
      required: true, contentTypes: ['application/json'], schema: { type: 'object',
        properties: { note: { type: 'string' } }, required: ['note'] },
    } }
    mocks.detail.mockResolvedValue({ data: { ...owner, summary: { ...owner.summary, httpMethod: 'POST' },
      contract: accepted, acceptedContract: accepted } })
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    expect(document.body.textContent).toContain('内部 POST + WRITE 平铺 JSON 可通过已发布 Workflow 执行')
    expect(document.body.textContent).toContain('Studio 两种调试入口仍不执行写 API')
    expect(document.body.textContent).toContain('Agent 使用既有写操作确认')
    expect(document.body.textContent).not.toContain('不开放 Workflow')
  })

  it('does not downgrade a retired market identifier into an ordinary HTTP API', async () => {
    const summary = { ...owner.summary, qualifiedName: 'http-api:orders:dev:market:' + 'a'.repeat(64) }
    mocks.detail.mockResolvedValue({ data: { ...owner, summary } })
    start({ resourceOwner: summary }); await flushPromises()
    expect(document.body.textContent).toContain('来源或标识不受支持')
    expect(mocks.connection).not.toHaveBeenCalled()
  })

  it('shows accepted-to-candidate field changes and checked impact before catalog acceptance', async () => {
    const accepted = { identity: { method: 'GET', routeTemplate: '/orders/{orderId}' },
      authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] }, sideEffect: 'READ_ONLY',
      parameters: [{ name: 'orderId', location: 'PATH', required: true, schema: { type: 'string' }, contentTypes: [] }],
      requestBody: null, responses: [{ status: '200', contentTypes: ['application/json'],
        schema: { type: 'object', properties: { state: { type: 'string' } } } }] }
    const candidate = structuredClone(accepted)
    candidate.parameters[0].schema = { type: 'string', minLength: 4 } as any
    mocks.detail.mockResolvedValue({ data: { ...owner, contract: candidate, acceptedContract: accepted,
      summary: { ...owner.summary, sourceStatus: 'CONTRACT_DRIFT', candidateContractHash: 'new-hash' } } })
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'PARTIAL', publicationEvidence: 'COMPLETE',
      references: [{ kind: 'WORKFLOW', id: 'draft-wf', name: '订单处理', stage: 'DRAFT', nodeId: 'api-node' }] } })
    start(); await flushPromises()
    const changes = document.querySelector('[aria-labelledby="api-change-heading"]')
    expect(changes, 'API_CONTRACT_CHANGE_FIELD_VIEW_MISSING').not.toBeNull()
    expect(changes!.textContent).toContain('请求参数 PATH orderId / 最小长度')
    expect(changes!.textContent).toContain('已接纳')
    expect(changes!.textContent).toContain('候选')
    expect(changes!.textContent).toContain('未声明')
    expect(changes!.textContent).toContain('4')
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    const impact = document.querySelector('.api-accept-impact')!
    expect(impact.textContent).toContain('已查到 1 处使用位置')
    expect(impact.textContent).toContain('尚未完整确认')
    expect(impact.textContent).toContain('不会更新旧版本')
  })

  it('explains equal execution hashes independently of an unconfirmed source revision', async () => {
    mocks.detail.mockResolvedValue({ data: { ...owner,
      summary: { ...owner.summary, sourceStatus: 'SOURCE_UNCONFIRMED', sourceConfirmed: false,
        sourceReason: '最近一次扫描失败，请重新扫描项目' } } })
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    expect(document.body.textContent, 'API_HASH_AND_SOURCE_CONFIRMATION_EXPLANATION_MISSING').toContain('执行契约没有变化')
    expect(document.body.textContent).toContain('不等于来源已确认')
    expect(document.body.textContent).toContain('清单修订')
    expect(document.body.textContent).toContain('重新校验并显式发布')
  })

  it('explains a response field conflict with both sources and preserves the accepted contract view', async () => {
    const response = (type: string) => ({ identity: { method: 'GET', routeTemplate: '/orders/{orderId}' },
      authentication: { state: 'UNKNOWN', schemes: [], requiredHeaderNames: [] }, sideEffect: 'READ_ONLY',
      parameters: [], requestBody: null,
      responses: [{ status: 'DEFAULT', contentTypes: ['application/json'], schema: {
        type: 'object', properties: { state: { type } } } }] })
    mocks.detail.mockResolvedValue({ data: { ...owner,
      summary: { ...owner.summary, sourceStatus: 'CONFLICT', sourceConfirmed: false,
        sourceReason: '活动来源契约不一致，请先处理来源冲突', candidateContractHash: null, activeSourceCount: 2 },
      contract: null, acceptedContract: response('string'), sources: [
        { id: 11, sourceKind: 'STARTER_MVC', sourceKey: 'starter:orders', sourceLocation: 'OrdersController#find',
          sourceContractHash: 'a', status: 'CONFLICT', confirmedInLatestInventory: true, inventoryComplete: true,
          contract: response('string') },
        { id: 12, sourceKind: 'OPENAPI_SCAN', sourceKey: 'openapi:orders.yaml:get', sourceLocation: 'orders.yaml#/paths/orders/get',
          sourceContractHash: 'c', status: 'CONFLICT', confirmedInLatestInventory: true, inventoryComplete: true,
          contract: response('integer') },
      ] } })
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    expect(document.body.textContent).toContain('响应 DEFAULT / state / 类型')
    expect(document.body.textContent).toContain('string')
    expect(document.body.textContent).toContain('integer')
    expect(document.body.textContent).toContain('以下展示已接纳契约；冲突来源不会覆盖它')
    expect(document.body.textContent).toContain('先在来源修正差异并重新扫描；新试调用和新发布暂不可用')
    const call = Array.from(document.querySelectorAll('button')).find(button => button.textContent?.trim() === '试调用')
    expect(call?.disabled).toBe(true)
    expect(document.body.textContent).not.toContain('来源未声明响应结构')
  })

  it('links drafts to Studio and shows the exact published version without a draft redirect', async () => {
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE',
      references: [{ kind: 'WORKFLOW', id: 'draft-wf', name: '订单处理', stage: 'DRAFT', nodeId: 'api-node' },
        { kind: 'WORKFLOW', id: 'published-wf', name: '订单处理', stage: 'PUBLISHED', versionId: 9 }] } })
    start(); await flushPromises()
    ;(document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    expect(mocks.references).toHaveBeenCalledWith(1)
    expect(document.body.textContent).toContain('使用位置')
    expect(document.body.textContent).toContain('订单处理')
    expect(document.querySelector('a[data-route*="WorkflowStudio"]')).not.toBeNull()
    expect(document.querySelectorAll('a[data-route*="WorkflowStudio"]')).toHaveLength(1)
    expect(document.querySelector('a[data-route*="published-wf"]')).toBeNull()
    expect(document.body.textContent).toContain('版本 ID 9')
  })

  it('never labels partial or failed reference evidence as unused', async () => {
    mocks.references.mockResolvedValueOnce({ data: { runtimeEvidence: 'PARTIAL', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    ;(document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    expect(document.body.textContent).toContain('部分使用位置尚未确认')
    expect(document.body.textContent).not.toContain('还没有被引用')
    mocks.references.mockRejectedValueOnce(new Error('offline'))
    Array.from(document.querySelectorAll('button')).find(button => button.textContent?.includes('刷新使用位置'))?.click()
    await flushPromises()
    expect(document.body.textContent).toContain('使用位置查询失败')
    expect(document.body.textContent).not.toContain('还没有被引用')
  })

  it('discards a late usage response after the platform session changes', async () => {
    let resolveOld: (value: unknown) => void = () => {}
    mocks.references.mockImplementationOnce(() => new Promise(resolve => { resolveOld = resolve }))
    mocks.references.mockResolvedValueOnce({ data: { runtimeEvidence: 'COMPLETE',
      publicationEvidence: 'COMPLETE', references: [{ kind: 'WORKFLOW', id: 'new-wf', name: '新会话使用方', stage: 'DRAFT' }] } })
    start(); await flushPromises()
    ;(document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    mocks.sessionId!.value = 'next-session'
    await flushPromises()
    ;(document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    resolveOld({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE',
      references: [{ kind: 'WORKFLOW', id: 'old-wf', name: '旧会话使用方', stage: 'DRAFT' }] } })
    await flushPromises()
    expect(document.body.textContent).toContain('新会话使用方')
    expect(document.body.textContent).not.toContain('旧会话使用方')
  })

  it('keeps optional references and credentials lazy, shares the reference read with acceptance impact and reads each tab once', async () => {
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises()
    expect(mocks.detail).toHaveBeenCalledOnce(); expect(mocks.connection).toHaveBeenCalledOnce()
    expect(mocks.references).not.toHaveBeenCalled(); expect(mocks.credentials).not.toHaveBeenCalled()
    ;(document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    expect(mocks.references).toHaveBeenCalledOnce(); expect(mocks.credentials).not.toHaveBeenCalled()
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(mocks.references).toHaveBeenCalledOnce(); expect(mocks.credentials).toHaveBeenCalledOnce()
    ;(document.querySelector('#tab-contract') as HTMLElement).click()
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(mocks.references).toHaveBeenCalledOnce(); expect(mocks.credentials).toHaveBeenCalledOnce()
  })

  it('does not turn credential failures into a known empty list and retries only when requested', async () => {
    const authentication = { state: 'REQUIRED', schemes: ['http:bearer:token'], requiredHeaderNames: [] }
    mocks.detail.mockResolvedValue({ data: { ...owner, acceptedContract: { ...owner.acceptedContract, authentication } } })
    mocks.connection.mockResolvedValue({ data: { status: 'CONFIGURED', revision: 1, origin: 'http://127.0.0.1:1', authMode: 'BEARER' } })
    mocks.credentials.mockRejectedValueOnce(new Error('unavailable'))
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises(); (document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(document.body.textContent).toContain('项目凭据读取失败')
    expect(document.body.textContent).not.toContain('没有匹配的活动项目凭据')
    ;(document.querySelector('#tab-contract') as HTMLElement).click()
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(mocks.credentials).toHaveBeenCalledOnce()
    Array.from(document.querySelectorAll('button')).find(button => button.textContent?.trim() === '重读项目凭据')?.click()
    await flushPromises()
    expect(mocks.credentials).toHaveBeenCalledTimes(2)
    expect(document.body.textContent).not.toContain('项目凭据读取失败')
    expect(document.body.textContent).toContain('没有匹配的活动项目凭据')
  })

  it('refreshes optional data for the currently visible tab without preloading the other task', async () => {
    mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
    start(); await flushPromises(); (document.querySelector('#tab-references') as HTMLElement).click(); await flushPromises()
    Array.from(document.querySelectorAll('button')).find(button => button.textContent?.trim() === '刷新当前状态')?.click()
    await flushPromises()
    expect(mocks.detail).toHaveBeenCalledTimes(2); expect(mocks.references).toHaveBeenCalledTimes(2)
    expect(mocks.credentials).not.toHaveBeenCalled()
    ;(document.querySelector('#tab-technical') as HTMLElement).click(); await flushPromises()
    expect(mocks.credentials).toHaveBeenCalledOnce(); expect(mocks.references).toHaveBeenCalledTimes(2)
  })
})
