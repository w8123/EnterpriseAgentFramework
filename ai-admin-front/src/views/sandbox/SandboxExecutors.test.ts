import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import SandboxExecutors from './components/SandboxExecutors.vue'
import ExecutorChoice from '../agent/edit/ExecutorChoice.vue'

const request = vi.hoisted(() => ({ get: vi.fn(), post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: request }))

describe('执行器版本与委派', () => {
  beforeEach(() => vi.resetAllMocks())

  it('拒绝未封装的执行器快照', async () => {
    request.get.mockResolvedValueOnce({ revision: 1, executors: [] })
    const view = mount(SandboxExecutors, { props: { environments: [] } })
    await flushPromises()
    expect(view.get('[data-testid="executors-error"]').text()).toContain('执行器快照格式无效')
    view.unmount()
  })

  it('在所选环境验证前不能激活，验证后使用新修订号', async () => {
    const snapshot = (revision: number, verified: boolean) => ({
      data: {
        revision,
        backend: 'opensandbox',
        enabled: false,
        canImport: true,
        executors: [
          {
            provider: 'CODEX',
            allowed: true,
            enabled: false,
            versions: [
              {
                version: '1.2.3',
                installed: true,
                available: true,
                verified,
                environmentId: verified ? 'base' : '',
                sha256: 'a'.repeat(64),
              },
            ],
          },
        ],
      },
    })
    request.get.mockResolvedValue(snapshot(1, false))
    request.post.mockResolvedValue(snapshot(2, true))
    const view = mount(SandboxExecutors, {
      props: { environments: [{ id: 'base', name: 'Base', version: 1 }] },
      global: { stubs: { LiquidGlassButton: { template: '<button><slot /></button>' } } },
    })
    await flushPromises()
    const button = (id: string) => view.get('[data-testid="' + id + '"]')
    await button('executor-manage-CODEX').trigger('click')
    expect(button('action-activate').attributes('disabled')).toBeDefined()
    await button('action-test').trigger('click')
    expect(request.post).not.toHaveBeenCalled()
    await button('executor-confirm-ok').trigger('click')
    await flushPromises()
    expect(request.post).toHaveBeenCalledWith(
      '/api/sandbox/executors',
      { revision: 1, provider: 'CODEX', action: 'TEST', version: '1.2.3', environmentId: 'base' },
      expect.anything(),
    )
    expect(button('action-activate').attributes('disabled')).toBeUndefined()
    await button('action-activate').trigger('click')
    await button('executor-confirm-ok').trigger('click')
    expect(request.post.mock.calls[1]?.[1]).toMatchObject({
      revision: 2,
      provider: 'CODEX',
      action: 'ACTIVATE',
    })
    view.unmount()
  })

  it('默认禁用委派，手动模式必须明确选执行器，关闭后保留其它 Agent 配置', async () => {
    request.get.mockResolvedValue({
      data: { providers: [{ provider: 'CODEX', ready: true, version: '1.2.3' }] },
    })
    const view = mount(ExecutorChoice, { props: { modelValue: '{"keep":true}' } })
    await flushPromises()
    expect(view.emitted('update:modelValue')).toBeUndefined()
    expect(view.text()).toContain('AgentScope Java')
    expect(view.find('select').exists()).toBe(false)
    await view.get('input[value="manual"]').setValue(true)
    const pending = String(view.emitted('update:modelValue')?.[0]?.[0])
    expect(JSON.parse(pending).managedExecutor.executorProvider).toBe('')
    await view.setProps({ modelValue: pending })
    expect(view.text()).toContain('请求委派')
    expect(view.get('option[value="ANTIGRAVITY"]').attributes('disabled')).toBeDefined()
    await view.get('select').setValue('CODEX')
    const json = String(view.emitted('update:modelValue')?.[1]?.[0])
    expect(JSON.parse(json)).toMatchObject({
      keep: true,
      managedExecutor: {
        enabled: true,
        executorProvider: 'CODEX',
        autoRouteEnabled: false,
        sandboxProfile: 'ANALYZE_READONLY',
        acceptanceProfile: 'PROJECT_DEFAULT',
        maxWallTimeSeconds: 600,
        approvalTimeoutSeconds: 1800,
      },
    })
    await view.setProps({ modelValue: json })
    expect(view.text()).toContain('等待人工审批时暂停计时')
    expect(view.text()).toContain('累计最多等待 2 小时')
    await view.get('input[value="off"]').setValue(true)
    expect(JSON.parse(String(view.emitted('update:modelValue')?.[2]?.[0]))).toEqual({ keep: true })
    view.unmount()
  })

  it('保留旧版未知执行器，替换为已就绪的只读执行器时不沿用写权限', async () => {
    request.get.mockResolvedValue({ data: { providers: [{ provider: 'ANTIGRAVITY', ready: true }] } })
    const view = mount(ExecutorChoice, { props: { modelValue: JSON.stringify({
      managedExecutor: { enabled: true, executorProvider: 'UNKNOWN', sandboxProfile: 'WORKSPACE_PATCH',
        allowedTools: ['managed_executor.status'], autoRouteEnabled: true },
    }) } })
    await flushPromises()
    expect(view.emitted('update:modelValue')).toBeUndefined()
    expect(view.get('input[value="manual"]').attributes('disabled')).toBeDefined()
    await view.get('select').setValue('ANTIGRAVITY')
    const json = String(view.emitted('update:modelValue')?.[0]?.[0])
    expect(JSON.parse(json).managedExecutor).toMatchObject({
      autoRouteEnabled: true, executorProvider: 'ANTIGRAVITY', sandboxProfile: 'ANALYZE_READONLY',
      allowedTools: ['managed_executor.status'],
    })
    await view.setProps({ modelValue: json })
    expect(view.get('option[value="WORKSPACE_PATCH"]').attributes('disabled')).toBeDefined()
    view.unmount()
  })

  it('非交互执行器不展示暂停计时或审批设置', async () => {
    request.get.mockResolvedValue({ data: { providers: [{ provider: 'OPENCODE', ready: true }] } })
    const view = mount(ExecutorChoice, { props: { modelValue: JSON.stringify({
      managedExecutor: { enabled: true, executorProvider: 'OPENCODE', approvalTimeoutSeconds: 120 },
    }) } })
    await flushPromises()
    expect(view.text()).toContain('执行时限')
    expect(view.text()).not.toContain('暂停计时')
    expect(view.find('input[max="1800"]').exists()).toBe(false)
    expect(view.emitted('update:modelValue')).toBeUndefined()
    view.unmount()
  })

  it('已有审批值保持不变，清空审批值时仅恢复单次审批默认时限', async () => {
    request.get.mockResolvedValue({ data: { providers: [{ provider: 'CODEX', ready: true }] } })
    const view = mount(ExecutorChoice, { props: { modelValue: JSON.stringify({
      managedExecutor: { enabled: true, executorProvider: 'CODEX', maxWallTimeSeconds: 360, approvalTimeoutSeconds: 120 },
    }) } })
    await flushPromises()
    const approval = view.get<HTMLInputElement>('input[max="1800"]')
    expect(approval.element.value).toBe('120')
    await approval.setValue('')
    expect(approval.element.value).toBe('1800')
    expect(JSON.parse(String(view.emitted('update:modelValue')?.[0]?.[0])).managedExecutor)
      .toMatchObject({ maxWallTimeSeconds: 360, approvalTimeoutSeconds: 1800 })
    view.unmount()
  })

  it.each([true, false])('切换策略保留权限和预算，平台自动路由 %s', async (autoRouteEnabled) => {
    request.get.mockResolvedValue({ data: { autoRouteEnabled, providers: [{ provider: 'CODEX', ready: true }] } })
    const policy = {
      enabled: true, executorProvider: 'CODEX', sandboxProfile: 'WORKSPACE_PATCH',
      allowedTools: ['managed_executor.start'], maxWallTimeSeconds: 420,
      approvalTimeoutSeconds: 120, modelRef: 'fixed', acceptanceProfile: 'CHECKS',
    }
    const view = mount(ExecutorChoice, { props: { modelValue: JSON.stringify({ managedExecutor: policy }) } })
    await flushPromises()
    await view.get('input[value="auto"]').setValue(true)
    const json = String(view.emitted('update:modelValue')?.[0]?.[0])
    expect(JSON.parse(json).managedExecutor).toEqual({ ...policy, autoRouteEnabled: true })
    await view.setProps({ modelValue: json })
    expect(view.text().includes('开启前按手动委派执行')).toBe(!autoRouteEnabled)
    await view.get('input[placeholder="留空沿用所选 CLI 默认模型"]').setValue('other')
    expect(JSON.parse(String(view.emitted('update:modelValue')?.[1]?.[0])).managedExecutor)
      .toMatchObject({ ...policy, autoRouteEnabled: true, modelRef: 'other' })
    await view.get('input[value="manual"]').setValue(true)
    expect(JSON.parse(String(view.emitted('update:modelValue')?.[2]?.[0])).managedExecutor)
      .toEqual({ ...policy, autoRouteEnabled: false })
    view.unmount()
  })
})
