import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { Ref } from 'vue'
import ElementPlus from 'element-plus'
import HttpApiDetailDialog from './HttpApiDetailDialog.vue'
import ProjectApiAuthDialog from './ProjectApiAuthDialog.vue'

const mocks = vi.hoisted(() => ({ detail: vi.fn(), connection: vi.fn(), references: vi.fn(), credentials: vi.fn(),
  projectDefault: vi.fn(), save: vi.fn(), saveDefault: vi.fn(), removeOverride: vi.fn(), invoke: vi.fn(),
  user: null as Ref<any> | null }))
vi.mock('@/api/httpApi', () => ({ getHttpApi: mocks.detail, getHttpApiConnection: mocks.connection,
  getHttpApiReferences: mocks.references, invokeHttpApi: mocks.invoke, getHttpApiInvocation: vi.fn(), acceptHttpApi: vi.fn(),
  getHttpApiProjectDefaultConnection: mocks.projectDefault,
  saveHttpApiConnection: mocks.save, saveHttpApiProjectDefaultConnection: mocks.saveDefault,
  removeHttpApiConnectionOverride: mocks.removeOverride, removeManualHttpApi: vi.fn() }))
vi.mock('@/api/workflowCredential', () => ({ listWorkflowCredentials: mocks.credentials }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue'); mocks.user = ref({ userId: 7, permissionGrants: [] })
  return { platformSessionId: ref('session-a'), platformSessionUser: mocks.user }
})
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }), onBeforeRouteLeave: vi.fn(), onBeforeRouteUpdate: vi.fn(),
}))

const hash = 'a'.repeat(64), source = 'b'.repeat(64)
const grants = ['platform:read', 'platform:write', 'capability:invoke']
  .map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'orders' }))
function owner() {
  const contract = { identity: { method: 'GET', routeTemplate: '/orders' }, sideEffect: 'READ_ONLY',
    authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] }, parameters: [], requestBody: null,
    responses: [{ status: '200', schema: { type: 'object' }, contentTypes: ['application/json'] }] }
  return { summary: { id: 1, qualifiedName: 'http-api:orders:dev:' + '1'.repeat(64), projectId: 41, projectCode: 'orders', environment: 'dev',
    httpMethod: 'GET', routeTemplate: '/orders', sourceKinds: ['MANUAL'], sourceStatus: 'ACCEPTED', sourceConfirmed: true,
    candidateContractHash: hash, acceptedContractHash: hash, sourceSetRevision: source }, contract, acceptedContract: contract, sources: [] }
}
function projectDefault(revision: number | null, origin: string | null) {
  return { projectId: 41, projectCode: 'orders', environment: 'dev', origin, authMode: origin ? 'NONE' : null,
    credentialRef: null, credentialName: null, revision, status: origin ? 'CONFIGURED' : 'UNCONFIGURED',
    blockingReason: origin ? null : '尚未保存本项目默认连接', configurationAllowed: true }
}
function inheritedView(revision = 3) {
  return { qualifiedName: 'http-api:orders:dev:' + '1'.repeat(64), projectId: 41, projectCode: 'orders', environment: 'dev',
    origin: 'http://gateway.test', authMode: 'NONE', credentialRef: null, credentialName: null, credentialRevision: null,
    revision: revision * 2, status: 'CONFIGURED', blockingReason: null, previewUrl: 'http://gateway.test/orders',
    configurationAllowed: true, connectionSource: 'PROJECT_DEFAULT', inherited: true, overrideActive: false,
    overrideRevision: null, projectDefault: projectDefault(revision, 'http://gateway.test') }
}
function overrideView() {
  return { ...inheritedView(), origin: 'http://special.test', previewUrl: 'http://special.test/orders', revision: 5,
    connectionSource: 'OVERRIDE', inherited: false, overrideActive: true, overrideRevision: 2 }
}
let wrapper: ReturnType<typeof mount> | null = null
function start() {
  wrapper = mount(HttpApiDetailDialog, {
    props: { modelValue: true, apiId: 1, resourceOwner: owner().summary },
    attachTo: document.body,
    global: { plugins: [ElementPlus], stubs: { RouterLink: { props: ['to'], template: '<a><slot /></a>' } } },
  })
}
function button(text: string) {
  return Array.from(document.querySelectorAll('button')).find(item => item.textContent?.trim() === text) as HTMLButtonElement | undefined
}
async function click(text: string) {
  const target = button(text)
  if (!target) throw new Error(`Missing action: ${text}`)
  target.click(); await flushPromises()
}
beforeEach(() => {
  vi.clearAllMocks(); localStorage.clear()
  mocks.user!.value = { userId: 7, permissionGrants: grants.map(item => ({ ...item })) }
  mocks.detail.mockResolvedValue({ data: owner() })
  mocks.credentials.mockResolvedValue({ data: [] })
  mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
})
afterEach(() => { wrapper?.unmount(); wrapper = null; document.body.innerHTML = '' })

describe('HTTP API project default connection (D27)', () => {
  it('keeps failed credential reads distinct from an empty project directory and retries', async () => {
    mocks.projectDefault.mockResolvedValue({ data: { ...projectDefault(1, 'http://gateway.test'), authMode: 'BEARER' } })
    mocks.credentials.mockRejectedValueOnce(new Error('unavailable'))
    wrapper = mount(ProjectApiAuthDialog, {
      props: { modelValue: true, projectId: 41, projectCode: 'orders', sampleApiId: 1, canWrite: true, canManageCredential: false },
      attachTo: document.body,
      global: { plugins: [ElementPlus] },
    })
    await flushPromises()
    expect(document.body.textContent).toContain('项目凭据读取失败')
    expect(document.body.textContent).not.toContain('还没有这种类型的凭据')
    expect(button('保存')?.disabled).toBe(true)
    await click('重读凭据')
    expect(mocks.credentials).toHaveBeenCalledTimes(2)
    expect(document.body.textContent).toContain('还没有这种类型的凭据')
    expect(mocks.saveDefault).not.toHaveBeenCalled()
  })

  it('blocks acceptance for uncertain effects even for a project editor', async () => {
    const item = owner()
    mocks.detail.mockResolvedValue({ data: { ...item, acceptedContract: null,
      contract: { ...item.contract, sideEffect: 'REVIEW_REQUIRED' },
      summary: { ...item.summary, sourceStatus: 'DISCOVERED', acceptedContractHash: null } } })
    mocks.connection.mockResolvedValue({ data: inheritedView(3) })
    start(); await flushPromises()
    expect(document.body.textContent).toContain('操作性质待核实')
    expect(document.body.textContent).toContain('请先核实操作性质并更新来源')
    expect(button('接纳当前契约')).toBeUndefined()
  })

  it('shows the inherited project default and saves it with the project default revision', async () => {
    mocks.connection.mockResolvedValue({ data: inheritedView(3) })
    mocks.saveDefault.mockResolvedValue({ data: inheritedView(4) })
    start(); await flushPromises()
    const text = document.body.textContent || ''
    expect(text).toContain('项目默认连接（本项目所有 API 共用）')
    expect(text).toContain('继承项目默认连接')
    expect(text).toContain('本 API 覆盖连接（可选）')
    expect(button('移除覆盖，改用项目默认')).toBeUndefined()
    const input = document.querySelector('input[aria-label="项目默认服务地址"]') as HTMLInputElement
    input.value = 'http://moved.test:8080'; input.dispatchEvent(new Event('input', { bubbles: true })); await flushPromises()
    await click('保存项目默认连接')
    expect(mocks.saveDefault).toHaveBeenCalledWith(1, { origin: 'http://moved.test:8080', authMode: 'NONE',
      credentialRef: null, expectedRevision: 3 })
    expect(document.body.textContent).toContain('项目默认修订 4')
  })

  it('creates the first project default without a revision and rejects a path in the origin', async () => {
    mocks.connection.mockResolvedValue({ data: { ...inheritedView(), origin: null, authMode: null, revision: null,
      status: 'UNCONFIGURED', connectionSource: null, inherited: false, previewUrl: null, projectDefault: projectDefault(null, null) } })
    mocks.saveDefault.mockResolvedValue({ data: inheritedView(1) })
    start(); await flushPromises()
    expect(document.body.textContent).toContain('未配置')
    expect(document.body.textContent).toContain('未覆盖')
    const input = document.querySelector('input[aria-label="项目默认服务地址"]') as HTMLInputElement
    input.value = 'http://gateway.test/api'; input.dispatchEvent(new Event('input', { bubbles: true })); await flushPromises()
    const select = wrapper!.findAllComponents({ name: 'ElSelect' }).find(item => item.attributes('aria-label') === '项目默认认证方式'
      || item.props('placeholder') === '明确选择认证方式')!
    select.vm.$emit('update:modelValue', 'NONE'); await flushPromises()
    await click('保存项目默认连接')
    expect(mocks.saveDefault).not.toHaveBeenCalled()
    input.value = 'http://gateway.test'; input.dispatchEvent(new Event('input', { bubbles: true })); await flushPromises()
    await click('保存项目默认连接')
    expect(mocks.saveDefault).toHaveBeenCalledWith(1, { origin: 'http://gateway.test', authMode: 'NONE',
      credentialRef: null, expectedRevision: null })
  })

  it('does not infer override status or edit rights from the effective revision and status', async () => {
    mocks.connection.mockResolvedValue({ data: { ...overrideView(), overrideActive: undefined,
      configurationAllowed: undefined, overrideRevision: undefined } })
    start(); await flushPromises()
    expect(button('移除覆盖，改用项目默认')).toBeUndefined()
    expect(button('保存覆盖连接')?.disabled).toBe(true)
    expect(mocks.save).not.toHaveBeenCalled()
  })

  it('blocks an active override without its own revision', async () => {
    mocks.connection.mockResolvedValue({ data: { ...overrideView(), overrideRevision: undefined } })
    start(); await flushPromises()
    expect(button('保存覆盖连接')?.disabled).toBe(true)
    expect(button('移除覆盖，改用项目默认')?.disabled).toBe(true)
    expect(mocks.removeOverride).not.toHaveBeenCalled()
  })

  it('saves an override with the override revision and removes it back to inheriting', async () => {
    mocks.connection.mockResolvedValue({ data: inheritedView() })
    mocks.save.mockResolvedValue({ data: { ...overrideView(), overrideRevision: 1, revision: 3 } })
    start(); await flushPromises()
    const input = document.querySelector('input[placeholder="https://orders.example.com:8443"]') as HTMLInputElement
    input.value = 'http://special.test'; input.dispatchEvent(new Event('input', { bubbles: true })); await flushPromises()
    await click('保存覆盖连接')
    expect(mocks.save).toHaveBeenCalledWith(1, { origin: 'http://special.test', authMode: 'NONE', credentialRef: null,
      expectedRevision: null })
    expect(document.body.textContent).toContain('覆盖生效中')
    mocks.removeOverride.mockResolvedValue({ data: { ...inheritedView(), overrideRevision: 2 } })
    await click('移除覆盖，改用项目默认')
    expect(mocks.removeOverride).toHaveBeenCalledWith(1, 1)
    expect(document.body.textContent).toContain('未覆盖')
    expect(button('移除覆盖，改用项目默认')).toBeUndefined()
  })

  it('pins a trial call to the effective revision of the inherited connection', async () => {
    mocks.connection.mockResolvedValue({ data: inheritedView(3) })
    mocks.invoke.mockResolvedValue({ data: { contractVersion: 1, invocationId: 'x', targetType: 'HTTP_API',
      qualifiedName: 'http-api:orders:dev:' + '1'.repeat(64), projectId: 41, projectCode: 'orders', environment: 'dev', status: 'SUCCEEDED', terminal: true } })
    vi.stubGlobal('crypto', { randomUUID: () => '123e4567-e89b-42d3-a456-426614174000' })
    start(); await flushPromises()
    const call = Array.from(document.querySelectorAll('button')).find(item => item.textContent?.includes('试调用')
      && !item.disabled && item.closest('form'))
    expect(call).toBeDefined()
    call!.click(); await flushPromises()
    expect(mocks.invoke.mock.calls[0]?.[1]).toMatchObject({ connectionRevision: 6 })
    vi.unstubAllGlobals()
  })
})
