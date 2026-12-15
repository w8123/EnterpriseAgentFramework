import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { Ref } from 'vue'
import ElementPlus from 'element-plus'
import HttpApiDetailDialog from './HttpApiDetailDialog.vue'
import BusinessMethodInvocationInputEditor from '@/views/capability/components/BusinessMethodInvocationInputEditor.vue'

const mocks = vi.hoisted(() => ({ detail: vi.fn(), connection: vi.fn(), references: vi.fn(), credentials: vi.fn(), save: vi.fn(),
  invoke: vi.fn(), query: vi.fn(), push: vi.fn(), leaveGuard: null as null | (() => boolean | Promise<boolean>), session: null as Ref<string> | null, user: null as Ref<any> | null,
  route: null as { params: Record<string, string>; query: Record<string, string> } | null,
  scope: null as { requestKey: Ref<string>; requestParams: Ref<{ projectId: number }> } | null }))
vi.mock('@/api/httpApi', () => ({ getHttpApi: mocks.detail, getHttpApiConnection: mocks.connection, getHttpApiReferences: mocks.references,
  invokeHttpApi: mocks.invoke, getHttpApiInvocation: mocks.query, acceptHttpApi: vi.fn(), saveHttpApiConnection: mocks.save,
  saveHttpApiProjectDefaultConnection: vi.fn(), removeHttpApiConnectionOverride: vi.fn(), removeManualHttpApi: vi.fn() }))
vi.mock('@/api/workflowCredential', () => ({ listWorkflowCredentials: mocks.credentials }))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue'); mocks.session = ref('session-a'); mocks.user = ref({ userId: 7, permissionGrants: [] })
  return { platformSessionId: mocks.session, platformSessionUser: mocks.user }
})
vi.mock('@/composables/usePageProjectScope', async () => {
  const { ref } = await import('vue')
  mocks.scope = { requestKey: ref('orders:41'), requestParams: ref({ projectId: 41 }) }
  return { usePageProjectScope: () => ({ ...mocks.scope, canLoadData: ref(true), status: ref('ready'), feedbackMessage: ref(''), recoveryAction: ref('') }) }
})
vi.mock('vue-router', async () => {
  const { reactive } = await import('vue'); mocks.route = reactive({ params: {}, query: { apiDetail: '1' } })
  return { useRoute: () => mocks.route, useRouter: () => ({ push: mocks.push }), onBeforeRouteLeave: (guard: () => boolean | Promise<boolean>) => { mocks.leaveGuard = guard } }
})

const hash = 'a'.repeat(64), source = 'b'.repeat(64), credentialRevision = 'c'.repeat(64)
const firstId = '123e4567-e89b-42d3-a456-426614174000', nextId = '123e4567-e89b-42d3-a456-426614174001'
const qualifiedName = 'orders.dev.POST./orders/{orderId}/notes'
const grants = ['platform:read', 'platform:write', 'capability:invoke'].map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue: 'orders' }))
function owner(environment = 'dev', projectCode = 'orders', id = 1) {
  const contract = { identity: { method: 'POST', routeTemplate: '/orders/{orderId}/notes' }, sideEffect: 'WRITE',
    authentication: { state: 'NONE', schemes: [], requiredHeaderNames: [] },
    parameters: [{ name: 'orderId', location: 'PATH', required: true, schema: { type: 'string' }, contentTypes: [] }],
    requestBody: { required: true, contentTypes: ['application/json'], schema: { type: 'object', required: ['note', 'apiKey'], properties: {
      note: { type: 'string', minLength: 1 }, apiKey: { type: 'string' }, notify: { type: 'boolean' }, priority: { type: 'integer' },
    } } }, responses: [] }
  return { summary: { id, qualifiedName, projectId: 41, projectCode, environment, httpMethod: 'POST',
    routeTemplate: '/orders/{orderId}/notes', sourceStatus: 'ACCEPTED', sourceConfirmed: true,
    candidateContractHash: hash, acceptedContractHash: hash, sourceSetRevision: source }, contract, acceptedContract: contract, sources: [] }
}
function result(id = firstId, status = 'UNKNOWN') { return { contractVersion: 1, invocationId: id, targetType: 'HTTP_API', qualifiedName,
  projectId: 41, projectCode: 'orders', environment: 'dev', runId: 7, traceId: 'trace-7', status, dispatchStage: 'UNCONFIRMED', terminal: true } }
let wrapper: ReturnType<typeof mount> | null = null
function start(apiId?: number) {
  wrapper = mount(HttpApiDetailDialog, {
    props: { modelValue: true, ...(apiId !== undefined ? { apiId } : {}) },
    attachTo: document.body,
    global: { plugins: [ElementPlus], stubs: { RouterLink: { props: ['to'], template: '<a><slot /></a>' } } },
  })
}
function confirmationDialog() {
  return wrapper!.findAllComponents({ name: 'AppDialog' }).find(dialog => dialog.props('title') === '确认写入试调用')!
}
async function setInput(selector: string, value: string) {
  const el = document.querySelector<HTMLInputElement | HTMLTextAreaElement>(selector)
  if (!el) throw new Error(`Missing input: ${selector}`)
  el.value = value
  el.dispatchEvent(new Event('input', { bubbles: true }))
  await flushPromises()
}
async function click(text: string) {
  const button = Array.from(document.querySelectorAll('button')).find(item => item.textContent?.trim() === text)
  if (!button) throw new Error(`Missing action: ${text}`)
  button.click(); await flushPromises()
}
async function input(note = 'isolated-note') {
  await setInput('input[aria-label="orderId"]', 'ORD-3B4')
  const editor = wrapper!.findComponent(BusinessMethodInvocationInputEditor)
  editor.vm.$emit('http-body-change', { note, apiKey: 'SENSITIVE_BODY_SENTINEL', notify: false })
  editor.vm.$emit('draft-change', { valid: true, revision: 1 }); await flushPromises()
}
async function submitted() { await input(); await click('确认写入试调用'); await click('确认并写入一次') }
beforeEach(() => {
  vi.clearAllMocks(); localStorage.clear(); mocks.session!.value = 'session-a'
  mocks.save.mockReset()
  mocks.user!.value = { userId: 7, permissionGrants: grants.map(item => ({ ...item })) }
  mocks.route!.query = { apiDetail: '1' }; mocks.scope!.requestKey.value = 'orders:41'; mocks.scope!.requestParams.value = { projectId: 41 }
  mocks.detail.mockResolvedValue({ data: owner() })
  mocks.connection.mockResolvedValue({ data: { status: 'CONFIGURED', revision: 1, credentialRevision, origin: 'http://127.0.0.1:1', authMode: 'NONE' } })
  mocks.credentials.mockResolvedValue({ data: [] }); mocks.references.mockResolvedValue({ data: { runtimeEvidence: 'COMPLETE', publicationEvidence: 'COMPLETE', references: [] } })
  mocks.invoke.mockResolvedValue({ data: result() }); mocks.query.mockResolvedValue({ data: result() })
  let count = 0; vi.stubGlobal('crypto', { randomUUID: () => count++ === 0 ? firstId : nextId })
})
afterEach(() => { wrapper?.unmount(); wrapper = null; document.body.innerHTML = ''; vi.unstubAllGlobals() })

describe('write HTTP API confirmation and query-only recovery', () => {
  it('allows correcting an owner-approved blocked connection without enabling invocation before save', async () => {
    mocks.connection.mockResolvedValue({ data: { status: 'BLOCKED', configurationAllowed: true,
      revision: 4, credentialRevision, origin: 'http://old.invalid', authMode: 'NONE',
      blockingReason: '服务地址当前不可用，请检查连接配置' } })
    const { saveHttpApiConnection } = await import('@/api/httpApi')
    vi.mocked(saveHttpApiConnection).mockResolvedValueOnce({ data: { status: 'CONFIGURED', configurationAllowed: true,
      revision: 5, credentialRevision, origin: 'http://127.0.0.1:8080', authMode: 'NONE' } } as never)
    start(); await flushPromises()
    expect(Array.from(document.querySelectorAll('button')).find(button => button.textContent?.trim() === '确认写入试调用')?.disabled).toBe(true)
    const save = Array.from(document.querySelectorAll('button')).find(button => button.textContent?.trim() === '保存连接')!
    expect(save.disabled).toBe(false)
    await setInput('input[placeholder="https://orders.example.com:8443"]', 'http://127.0.0.1:8080')
    await click('保存连接')
    expect(saveHttpApiConnection).toHaveBeenCalledWith(1, { origin: 'http://127.0.0.1:8080', authMode: 'NONE', credentialRef: null, expectedRevision: 4 })
  })

  it('invalidates an open write confirmation after a repaired connection revision is saved', async () => {
    const { saveHttpApiConnection } = await import('@/api/httpApi')
    vi.mocked(saveHttpApiConnection).mockResolvedValueOnce({ data: { status: 'CONFIGURED', configurationAllowed: true,
      revision: 2, credentialRevision: 'd'.repeat(64), origin: 'http://127.0.0.1:8080', authMode: 'NONE' } } as never)
    start(); await flushPromises(); await input(); await click('确认写入试调用')
    await setInput('input[placeholder="https://orders.example.com:8443"]', 'http://127.0.0.1:8080')
    await click('保存连接')
    expect(confirmationDialog().props('modelValue')).toBe(false)
    expect(mocks.invoke).not.toHaveBeenCalled()
    await click('确认写入试调用'); await click('确认并写入一次')
    expect(mocks.invoke.mock.calls[0][1]).toMatchObject({ connectionRevision: 2, expectedCredentialRevision: 'd'.repeat(64) })
  })

  it.each(['IDEMPOTENT_WRITE', 'IRREVERSIBLE'])('requires explicit confirmation for %s operations even without a JSON body', async effect => {
    const declaration = owner()
    Object.assign(declaration.acceptedContract, { sideEffect: effect, requestBody: null,
      identity: { method: 'DELETE', routeTemplate: '/orders/{orderId}/notes' } })
    Object.assign(declaration.summary, { httpMethod: 'DELETE' })
    mocks.detail.mockResolvedValue({ data: declaration }); start(); await flushPromises()
    await setInput('input[aria-label="orderId"]', 'ORD-3B4')
    await click('确认写入试调用')
    expect(mocks.invoke).not.toHaveBeenCalled()
    await click('确认并写入一次')
    expect(mocks.invoke).toHaveBeenCalledTimes(1)
    expect(mocks.invoke.mock.calls[0][1].confirmedSideEffect).toBe(true)
    expect(mocks.invoke.mock.calls[0][1].body).toBeUndefined()
  })

  it('protects unsent Console input when closing the inspector dialog or leaving through navigation', async () => {
    start(); await flushPromises(); await input()
    expect(document.body.textContent).not.toContain('用于 Workflow')
    wrapper!.findAllComponents({ name: 'AppDialog' })[0].vm.$emit('update:modelValue', false)
    await flushPromises()
    expect(wrapper!.emitted('update:modelValue')).toBeUndefined()
    await click('继续编辑')
    expect((document.querySelector('input[aria-label="orderId"]') as HTMLInputElement).value).toBe('ORD-3B4')
    const leaving = mocks.leaveGuard!()
    await flushPromises(); await click('继续编辑'); expect(await leaving).toBe(false)
    wrapper!.findAllComponents({ name: 'AppDialog' })[0].vm.$emit('update:modelValue', false)
    await flushPromises(); await click('放弃输入并离开')
    expect(wrapper!.emitted('update:modelValue')?.[0]).toEqual([false])
    expect(mocks.invoke).not.toHaveBeenCalled()
  })

  it('blocks explicit optional null before opening a write confirmation or submitting', async () => {
    start(); await flushPromises(); await input()
    const editor = wrapper!.findComponent(BusinessMethodInvocationInputEditor)
    await editor.find('input[value="json"]').setValue()
    await click('显示敏感值并编辑')
    await editor.find('textarea').setValue(JSON.stringify({ note: 'one', apiKey: 'test-input', priority: null }))
    await flushPromises()
    await click('确认写入试调用')
    expect(confirmationDialog().props('modelValue')).toBe(false)
    const alert = document.querySelector('.api-warning[role="alert"]')
    expect(alert).not.toBeNull()
    expect(alert!.textContent).toContain('null')
    expect(mocks.invoke).not.toHaveBeenCalled(); expect(localStorage.length).toBe(0)
  })

  it('cancels with zero POST and binds one confirmation to exact body, owner and connection facts', async () => {
    start(); await flushPromises(); await input(); await click('确认写入试调用')
    expect(mocks.invoke).not.toHaveBeenCalled(); expect(document.body.textContent).toContain('不是模拟或只读验证')
    await click('取消'); expect(mocks.invoke).not.toHaveBeenCalled(); expect(localStorage.length).toBe(0)
    await click('确认写入试调用'); await click('确认并写入一次')
    expect(mocks.invoke).toHaveBeenCalledTimes(1)
    const payload = mocks.invoke.mock.calls[0][1]
    expect(payload.confirmedSideEffect).toBe(true); expect(payload.expectedSourceSetRevision).toBe(source)
    expect(payload.expectedCredentialRevision).toBe(credentialRevision); expect(payload.body.notify).toBe(false)
    expect(payload.body.note).toBe('isolated-note'); expect(payload).not.toHaveProperty('url')
    const stored = localStorage.getItem(localStorage.key(0)!)!
    expect(stored).not.toContain('SENSITIVE_BODY_SENTINEL'); expect(stored).not.toContain('isolated-note')
    expect(Object.keys(JSON.parse(stored)[0]).sort()).toEqual(['createdAt', 'invocationId'])
  })

  it('invalidates confirmation on body or path changes and rereading, without sending a stale snapshot', async () => {
    start(); await flushPromises(); await input(); await click('确认写入试调用')
    await input('changed-note'); expect(mocks.invoke).not.toHaveBeenCalled()
    expect(confirmationDialog().props('modelValue')).toBe(false)
    await click('确认写入试调用'); await setInput('input[aria-label="orderId"]', 'another')
    expect(confirmationDialog().props('modelValue')).toBe(false)
    await click('确认写入试调用'); await click('刷新当前状态')
    expect(mocks.invoke).not.toHaveBeenCalled(); expect(confirmationDialog().props('modelValue')).toBe(false)
  })

  it('reopens after UNKNOWN with read-only query and uses a new ID only after warning and new confirmation', async () => {
    start(); await flushPromises(); await submitted(); wrapper!.unmount(); wrapper = null
    start(); await flushPromises(); expect(mocks.invoke).toHaveBeenCalledTimes(1)
    expect(mocks.query).toHaveBeenCalledWith(firstId, 'orders'); expect(document.body.textContent).toContain('本次可能已经执行')
    await click('发起新调用'); expect(document.body.textContent).toContain('不是恢复查询')
    await click('继续查询原调用'); expect(document.body.textContent).toContain(firstId)
    await click('发起新调用'); await click('使用新 ID 准备新调用')
    expect(mocks.invoke).toHaveBeenCalledTimes(1); await input('new-note'); await click('确认写入试调用')
    expect(mocks.invoke).toHaveBeenCalledTimes(1); await click('确认并写入一次')
    expect(mocks.invoke).toHaveBeenCalledTimes(2); expect(mocks.invoke.mock.calls[1][1].invocationId).toBe(nextId)
  })

  it('does not restore another account, project, environment or API handle', async () => {
    start(1); await flushPromises(); await submitted(); wrapper!.unmount(); wrapper = null
    for (const change of ['account', 'project', 'environment', 'api']) {
      mocks.user!.value = { userId: change === 'account' ? 8 : 7, permissionGrants: grants }
      mocks.detail.mockResolvedValue({ data: owner(change === 'environment' ? 'test' : 'dev', change === 'project' ? 'other' : 'orders', change === 'api' ? 2 : 1) })
      mocks.query.mockClear(); start(change === 'api' ? 2 : 1); await flushPromises()
      expect(mocks.query).not.toHaveBeenCalled(); expect(document.body.textContent).not.toContain(firstId)
      wrapper!.unmount(); wrapper = null
    }
  })
})
