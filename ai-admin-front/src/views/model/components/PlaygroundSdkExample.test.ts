import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { markPlatformSessionAuthenticated, resetPlatformSessionForTest } from '@/auth/platformSession'
import type { ModelInstance } from '@/types/model'
import PlaygroundSdkExample from './PlaygroundSdkExample.vue'

const api = vi.hoisted(() => ({ projects: vi.fn(), grants: vi.fn() }))
vi.mock('@/api/scanProject', () => ({ getScanProjects: api.projects }))
vi.mock('@/api/projectResourceGrants', () => ({ getProjectResourceGrants: api.grants }))

const projects = [
  { id: 7, name: '商城', projectCode: 'mall', projectKind: 'REGISTERED' },
  { id: 8, name: '订单', projectCode: 'orders', projectKind: 'HYBRID' },
  { id: 9, name: '私有', projectCode: 'private', projectKind: 'REGISTERED' },
  { id: 10, name: '接口', projectCode: 'scan', projectKind: 'SCAN' },
]
const model = { name: '客服', id: 'model-a', modelType: 'LLM' } as ModelInstance
function response(projectCode = 'mall', projectId = 7) {
  return { data: { projectCode, projectId, workspaceId: null, hasDynamicOverride: true, hasYamlBaseline: false,
    models: {
      'chat-service': { instanceId: model.id, definitions: false, direct: true },
      'agent-only': { instanceId: model.id, definitions: true, direct: false },
      'other-model': { instanceId: 'model-b', definitions: true, direct: true },
    }, knowledge: {}, executors: {},
  } }
}
function authorize(codes = ['mall', 'orders', 'scan']) {
  markPlatformSessionAuthenticated({
    sessionId: 'example-' + codes.join('-'), expiresAt: '2099-09-01T00:00:00Z',
    principal: { userId: 1, username: 'tester', permissionGrants: codes.flatMap(scopeValue =>
      (scopeValue === 'orders' ? ['platform:read'] : ['platform:read', 'platform:write'])
        .map(permissionCode => ({ permissionCode, scopeType: 'PROJECT', scopeValue }))) },
  })
}
async function render(targets = [model]) {
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/registry/projects/:projectCode/sdk-access', name: 'SdkAccessWizard', component: { template: '<div />' } },
  ] })
  const view = mount(PlaygroundSdkExample, { props: { type: 'LLM', targets }, global: {
    plugins: [router],
    stubs: {
      LiquidGlassButton: { props: ['icon'], template: '<button><slot/></button>' },
      LiquidGlassInput: { template: '<input/>' },
      LiquidGlassSelect: { props: ['modelValue'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><slot/></select>' },
      ElOption: { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
      ElIcon: true,
    },
  } })
  await flushPromises()
  return view
}
enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.resetAllMocks()
  authorize()
  api.projects.mockResolvedValue({ data: projects })
  api.grants.mockResolvedValue(response())
})
afterEach(resetPlatformSessionForTest)

describe('模型调试台 Java SDK 示例', () => {
  it('共享实例需要明确选择有权查看的 SDK 项目，只采用已授权给当前实例的业务代码直调别名', async () => {
    const view = await render()
    expect(view.findAll('option').map(node => node.text())).toEqual(['商城 · mall', '订单 · orders'])
    expect(view.find('a').exists()).toBe(false)
    expect(api.grants).not.toHaveBeenCalled()
    await view.get('[aria-label="SDK 项目"]').setValue('mall')
    await flushPromises()
    expect(api.grants).toHaveBeenCalledWith('mall')
    expect(view.get('a').attributes('href')).toBe('/registry/projects/mall/sdk-access?sdkResourceGrants=direct')
    expect(view.get('a').attributes('target')).toBe('_blank')
    expect(view.get('a').text()).toContain('配置 SDK 资源授权')
    expect(view.get('pre').text()).toBe('reachAi.chat("chat-service", messages);')
    expect(view.text()).not.toMatch(/agent-only|other-model/)
  })

  it('专属实例只显示所属项目，保留只读查看入口，权限变化后清空示例', async () => {
    api.grants.mockResolvedValue(response('orders', 8))
    const view = await render([{ ...model, projectCode: 'orders' }])
    expect(view.get('a').text()).toContain('查看 SDK 资源授权')
    expect(view.get('[aria-label="SDK 项目"]').text()).toBe('订单 · orders')
    expect(view.get('pre').text()).toContain('chat-service')
    authorize([])
    await flushPromises()
    expect(view.find('a').exists()).toBe(false)
    expect(view.find('pre').exists()).toBe(false)
    expect(api.projects).toHaveBeenCalledOnce()
  })

  it('不向无项目权限的用户请求项目数据，也不信任模型实例提供的项目编码', async () => {
    const view = await render([{ ...model, projectCode: 'private' }])
    expect(api.projects).not.toHaveBeenCalled()
    expect(api.grants).not.toHaveBeenCalled()
    expect(view.find('a').exists()).toBe(false)
  })

  it('切换项目丢弃旧请求，对不匹配的授权拒绝生成示例，可刷新恢复', async () => {
    let finish!: (value: unknown) => void
    api.grants.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    const view = await render()
    await view.get('[aria-label="SDK 项目"]').setValue('mall')
    await view.get('[aria-label="SDK 项目"]').setValue('orders')
    finish(response())
    await flushPromises()
    expect(view.get('[role=alert]').text()).toContain('暂时无法核对')
    expect(view.find('pre').exists()).toBe(false)
    api.grants.mockResolvedValueOnce(response('orders', 8))
    await view.get('button').trigger('click')
    await flushPromises()
    expect(view.get('pre').text()).toContain('chat-service')
  })
})
