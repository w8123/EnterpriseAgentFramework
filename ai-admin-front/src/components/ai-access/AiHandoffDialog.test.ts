import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, ref, type Ref } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { platformSessionUser } from '@/auth/platformSession'
import AiHandoffButton from './AiHandoffButton.vue'
import AiHandoffDialog from './AiHandoffDialog.vue'

const mocks = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  revoke: vi.fn(),
  capabilities: vi.fn(),
  copy: vi.fn(),
}))

vi.mock('@/api/platformAiConnections', () => ({
  listPlatformAiConnections: mocks.list,
  createPlatformAiConnection: mocks.create,
  revokePlatformAiConnection: mocks.revoke,
  listPlatformAiCapabilities: mocks.capabilities,
}))
vi.mock('@/utils/aiCodingClipboard', () => ({ copyAiCodingText: mocks.copy }))
vi.mock('@/auth/platformSession', () => ({
  platformSessionUser: ref({ userId: 7, username: 'operator' }),
}))

const owner = platformSessionUser as unknown as Ref<{ userId: number; username: string } | null>

const activeConnection = {
  id: 19,
  label: '我的 Codex',
  toolKind: 'CODEX' as const,
  tokenHint: 'rpi_hint',
  status: 'ACTIVE' as const,
  createdAt: '2026-10-28T10:00:00',
  expiresAt: '2026-11-04T10:00:00',
  lastUsedAt: null,
}

const revokedConnection = {
  ...activeConnection,
  id: 20,
  label: '旧凭据',
  status: 'REVOKED' as const,
}

let wrapper: ReturnType<typeof mount> | undefined

async function open(context: Record<string, string> = {}, scenario = 'doctor-project') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['/workflows', '/me/ai-connections'].map(path => ({ path, component: { template: '<div />' } })),
  })
  await router.push('/workflows')
  wrapper = mount(AiHandoffDialog, {
    attachTo: document.body,
    props: { modelValue: true, scenario, context },
    global: { plugins: [ElementPlus, router] },
  })
  await flushPromises()
  return router
}

function copies() {
  return [...document.querySelectorAll<HTMLButtonElement>('[data-testid="ai-handoff-copy"]')]
}

function buttonByText(label: string) {
  const found = [...document.querySelectorAll('button')].reverse()
    .find(item => item.textContent?.trim() === label)
  if (!found) throw new Error(`button not found: ${label}`)
  return found as HTMLButtonElement
}

beforeEach(() => {
  vi.clearAllMocks()
  owner.value = { userId: 7, username: 'operator' }
  mocks.list.mockResolvedValue({ data: [] })
  mocks.create.mockResolvedValue({ data: { connection: activeConnection, token: 'rpi_one_time_secret' } })
  mocks.revoke.mockResolvedValue({ data: revokedConnection })
  mocks.capabilities.mockResolvedValue({ data: [] })
  mocks.copy.mockResolvedValue({ copied: true, method: 'clipboard' })
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
})

describe('AiHandoffDialog', () => {
  it('checks connection status on open and displays active credentials', async () => {
    mocks.list.mockResolvedValue({ data: [activeConnection, revokedConnection] })
    await open({ projectCode: 'yudao-erp' })

    expect(mocks.list).toHaveBeenCalledTimes(1)
    expect(document.body.textContent).toContain('已接入 1 个可用凭据（我的 Codex），可直接在第 2 步交给 AI。')
    const connectButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectButton.textContent?.trim()).toBe('管理 / 新增接入')
    expect(connectButton.classList.contains('el-button--primary')).toBe(false)
  })

  it('prompts for inline setup with a primary button when no active credentials exist', async () => {
    mocks.list.mockResolvedValue({ data: [revokedConnection] })
    await open({ projectCode: 'yudao-erp' })

    expect(document.body.textContent).toContain('还没连接 AI 工具。点右侧按钮在当前窗口完成接入，接入一次所有功能共用。')
    const connectButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectButton.textContent?.trim()).toBe('连接 AI 工具')
    expect(connectButton.classList.contains('el-button--primary')).toBe(true)
  })

  it('degrades gracefully when connection check fails without blocking Step 2', async () => {
    mocks.list.mockRejectedValue(new Error('offline'))
    await open({ projectCode: 'yudao-erp' })

    expect(document.body.textContent).toContain('接入一次，所有功能共用。已接入可直接开始。')
    const connectButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectButton.textContent?.trim()).toBe('AI 工具接入')
    expect(connectButton.classList.contains('el-button--primary')).toBe(true)
    expect(copies()[0]!.disabled).toBe(false)

    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy).toHaveBeenCalledWith(expect.stringContaining('projectCode="yudao-erp"'))
  })

  it('opens PlatformAiAccessDialog inline without closing AiHandoffDialog and refreshes after creation', async () => {
    mocks.list.mockResolvedValue({ data: [] })
    const router = await open({ projectCode: 'yudao-erp' })

    const connectButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    connectButton.click()
    await flushPromises()

    expect(wrapper!.emitted('update:modelValue')).toBeUndefined()
    expect(router.currentRoute.value.path).toBe('/workflows')
    expect(document.querySelector('.platform-ai-access-dialog')).not.toBeNull()
    expect(document.body.textContent).toContain('接入一次，所有功能共用。按你当前的平台账号权限实时授权。')

    mocks.list.mockResolvedValue({ data: [activeConnection] })
    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    buttonByText('获取安装提示词').click()
    await flushPromises()

    expect(mocks.create).toHaveBeenCalledWith({ label: '我的 Codex', toolKind: 'CODEX', ttlDays: 180 })
    expect(document.body.textContent).toContain('已接入 1 个可用凭据（我的 Codex），可直接在第 2 步交给 AI。')
    expect(document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!.textContent?.trim()).toBe('管理 / 新增接入')
    expect(wrapper!.emitted('update:modelValue')).toBeUndefined()
  })

  it('keeps detailed instructions collapsed and previews the current project on request', async () => {
    await open({ projectCode: 'yudao-erp' })
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
    const toggle = document.querySelector<HTMLButtonElement>('.ai-handoff__preview-toggle')!
    expect(toggle.getAttribute('aria-expanded')).toBe('false')
    toggle.click()
    await flushPromises()
    const prompt = document.querySelector('[data-testid="ai-handoff-prompt"]')!
    expect(prompt.textContent).toContain('reachai_integration_guide（topic="doctor-project"，projectCode="yudao-erp"）')
    expect(prompt.id).toBe(toggle.getAttribute('aria-controls'))
    expect(toggle.getAttribute('aria-expanded')).toBe('true')
    toggle.click()
    await flushPromises()
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
  })

  it('shows workflow examples as reference text without copy or preview actions', async () => {
    await open({ projectCode: 'orders', workflowKey: 'current-workflow' }, 'workflow-draft')
    const examples = document.querySelector('[aria-label="提示词示例"]')!
    expect(examples.tagName).toBe('UL')
    expect(examples.querySelectorAll('li')).toHaveLength(3)
    expect(examples.textContent).toContain('低于安全库存的商品')
    expect(examples.textContent).toContain('本月各客户的订单数')
    expect(examples.querySelector('h4, button, a')).toBeNull()
    expect(copies()).toHaveLength(0)
    expect(document.querySelector('.ai-handoff__preview-toggle')).toBeNull()
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
    expect(mocks.copy).not.toHaveBeenCalled()
  })

  it('blocks required task context and enables copying only once the page supplies it', async () => {
    await open({}, 'ai-coding-task')
    expect(copies()[0]!.disabled).toBe(true)
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy).not.toHaveBeenCalled()
    await wrapper!.setProps({ context: { taskId: 'task-1', claimCode: 'fixture-code' } })
    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy).toHaveBeenCalledWith(expect.stringContaining('taskId="task-1"，claimCode="fixture-code"'))
  })

  it('expands actual task instructions for manual copying when clipboard access fails', async () => {
    mocks.copy.mockResolvedValue({ copied: false, method: 'manual' })
    await open({ taskId: 'task-1', claimCode: 'fixture-code' }, 'ai-coding-task')
    copies()[0]!.click()
    await flushPromises()
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')?.textContent).toContain('taskId="task-1"，claimCode="fixture-code"')
    expect(document.querySelector('[role="alert"]')?.textContent).toContain('手动复制')
    expect(copies().every(button => !button.disabled)).toBe(true)
  })

  it('ignores a late clipboard result after the page context changes', async () => {
    let finish!: (result: { copied: boolean }) => void
    mocks.copy.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await open({ projectCode: 'old-project' })
    copies()[0]!.click()
    await flushPromises()
    expect(copies()[0]!.disabled).toBe(true)
    await wrapper!.setProps({ context: { projectCode: 'new-project' } })
    finish({ copied: true })
    await flushPromises()
    expect(document.querySelector('[role="status"]')).toBeNull()
    expect(copies()[0]!.disabled).toBe(false)
    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy.mock.calls[mocks.copy.mock.calls.length - 1]![0]).toContain('projectCode="new-project"')
  })

  it('resets copied feedback and previews when reopened', async () => {
    await open({ projectCode: 'orders' })
    copies()[0]!.click()
    document.querySelector<HTMLButtonElement>('.ai-handoff__preview-toggle')!.click()
    await flushPromises()
    await wrapper!.setProps({ modelValue: false })
    await wrapper!.setProps({ modelValue: true })
    await flushPromises()
    expect(document.querySelector('[role="status"]')).toBeNull()
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
  })

  it('handles an unknown scenario without offering an empty copy action', async () => {
    await open({}, 'unknown-scenario')
    expect(document.body.textContent).toContain('找不到这个功能的提示词')
    expect(copies()).toHaveLength(0)
    expect(mocks.list).not.toHaveBeenCalled()
  })

  it('forwards notice, fallback, and footer slots from AiHandoffButton', async () => {
    const Host = defineComponent({
      components: { AiHandoffButton },
      template: `
        <AiHandoffButton scenario="doctor-project" :context="{ projectCode: 'erp' }">
          <template #notice><p data-testid="slot-notice">自定义提示</p></template>
          <template #fallback><p data-testid="slot-fallback">备选入口</p></template>
          <template #footer><button data-testid="slot-footer">底部按钮</button></template>
        </AiHandoffButton>
      `,
    })
    wrapper = mount(Host, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()

    const trigger = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-button-doctor-project"]')!
    expect(trigger.getAttribute('aria-haspopup')).toBe('dialog')
    expect(mocks.list).not.toHaveBeenCalled()

    trigger.click()
    await flushPromises()
    expect(mocks.list).toHaveBeenCalledTimes(1)
    expect(document.querySelector('[data-testid="slot-notice"]')?.textContent).toBe('自定义提示')
    expect(document.querySelector('[data-testid="slot-fallback"]')?.textContent).toBe('备选入口')
    expect(document.querySelector('[data-testid="slot-footer"]')?.textContent).toBe('底部按钮')
  })
})
