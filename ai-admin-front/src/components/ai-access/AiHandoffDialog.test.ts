import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, ref, type Ref } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus from 'element-plus'
import { platformSessionUser } from '@/auth/platformSession'
import AiHandoffButton from './AiHandoffButton.vue'
import AiHandoffDialog from './AiHandoffDialog.vue'
import AiHandoffPanel from './AiHandoffPanel.vue'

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
  syncPlatformAiConnectionPermissions: vi.fn(),
  enablePlatformAiConnection: vi.fn(),
  updatePlatformAiConnection: vi.fn(),
  deletePlatformAiConnection: vi.fn(),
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

async function open(context: Record<string, string> = {}, scenario = 'project-workbench-onboarding') {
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
  it('checks connection status on open, recedes Step 1 into a clickable bar with a right arrow icon, and emphasizes the task step', async () => {
    const noisyConnection = { ...activeConnection, label: '[WFTEST] Automated Workflow Torture Test' }
    mocks.list.mockResolvedValue({ data: [noisyConnection, revokedConnection] })
    await open({ projectCode: 'yudao-erp' })

    expect(mocks.list).toHaveBeenCalledTimes(1)
    expect(document.body.textContent).toContain('已连接 AI 工具')
    expect(document.body.textContent).toContain('1 个可用凭据')
    expect(document.body.textContent).not.toContain('Automated Workflow Torture Test')
    expect(document.body.textContent).not.toContain('管理 / 新增接入')
    expect(document.querySelector('.ai-handoff__connection')?.classList.contains('is-connected')).toBe(true)
    expect(document.querySelector('.ai-handoff__task')?.classList.contains('is-primary')).toBe(true)
    const connectBar = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectBar.tagName).toBe('BUTTON')
    expect(connectBar.getAttribute('aria-label')).toContain('管理或新增接入')
    expect(connectBar.querySelector('.ai-handoff__connect-arrow')).not.toBeNull()
    expect(copies()[0]!.classList.contains('el-button--primary')).toBe(true)
    expect(copies()[0]!.classList.contains('el-button--small')).toBe(false)

    connectBar.click()
    await flushPromises()
    expect(document.querySelector('.platform-ai-access-dialog')).not.toBeNull()
  })

  it('prompts for inline setup with a primary button when no active credentials exist', async () => {
    mocks.list.mockResolvedValue({ data: [revokedConnection] })
    await open({ projectCode: 'yudao-erp' })

    expect(document.body.textContent).toContain('还没连接 AI 工具。点「连接 AI 工具」在当前窗口完成接入，接入一次所有功能共用。')
    const connectButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectButton.textContent?.trim()).toBe('连接 AI 工具')
    expect(connectButton.classList.contains('el-button--primary')).toBe(true)
    expect(copies()[0]!.classList.contains('el-button--primary')).toBe(false)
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
    expect(document.body.textContent).toContain('接入凭据的权限以签发时的范围为上限。账号权限收回后立即生效，新增权限需手动同步。')

    mocks.list.mockResolvedValue({ data: [activeConnection] })
    ;(document.querySelector('[data-tool-kind="CODEX"] input') as HTMLInputElement).click()
    await flushPromises()
    buttonByText('获取安装提示词').click()
    await flushPromises()

    expect(mocks.create).toHaveBeenCalledWith({ label: '我的 Codex', toolKind: 'CODEX', ttlDays: 180 })
    expect(document.body.textContent).toContain('已连接 AI 工具')
    expect(document.body.textContent).toContain('1 个可用凭据')
    const connectedBar = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-connect"]')!
    expect(connectedBar.classList.contains('is-connected')).toBe(true)
    expect(connectedBar.querySelector('.ai-handoff__connect-arrow')).not.toBeNull()
    expect(wrapper!.emitted('update:modelValue')).toBeUndefined()
  })

  it('expands editable task instructions by default without a collapse toggle, copies edited text, and supports reset', async () => {
    await open({ projectCode: 'yudao-erp' }, 'project-workbench-onboarding')
    expect(document.querySelector('.ai-handoff__preview-toggle')).toBeNull()
    expect(document.querySelector('[data-testid="ai-handoff-reset"]')).toBeNull()

    const prompt = document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')!
    expect(prompt.tagName).toBe('TEXTAREA')
    expect(prompt.value).toContain('reachai_guide（topic="project-workbench-onboarding"，projectCode="yudao-erp"）')

    copies()[0]!.click()
    await flushPromises()
    expect(document.querySelector('[role="status"]')?.textContent).toContain('已复制任务说明')

    prompt.value = prompt.value.replace('<请在这里补充真实需求>', '重点排查订单模块心跳和权限')
    prompt.dispatchEvent(new Event('input'))
    await flushPromises()

    expect(document.querySelector('[role="status"]')).toBeNull()
    const resetButton = document.querySelector<HTMLButtonElement>('[data-testid="ai-handoff-reset"]')!
    expect(resetButton.textContent?.trim()).toBe('恢复默认')

    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy).toHaveBeenLastCalledWith(expect.stringContaining('重点排查订单模块心跳和权限'))

    prompt.value = '   '
    prompt.dispatchEvent(new Event('input'))
    await flushPromises()
    expect(copies()[0]!.disabled).toBe(true)

    resetButton.click()
    await flushPromises()
    expect(prompt.value).toContain('<请在这里补充真实需求>')
    expect(copies()[0]!.disabled).toBe(false)
    expect(document.querySelector('[data-testid="ai-handoff-reset"]')).toBeNull()
  })

  it('preserves task instructions across equivalent refreshes and resets on project, mode or owner change', async () => {
    await open({ projectCode: 'shop' }, 'project-workbench-onboarding')
    const prompt = document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')!
    expect(prompt.value).toContain('embedChat=false')
    prompt.value = '仅配置后端 SDK'
    prompt.dispatchEvent(new Event('input'))
    await wrapper!.setProps({ context: { projectCode: 'shop' } })
    expect(prompt.value).toBe('仅配置后端 SDK')
    await wrapper!.setProps({ context: { projectCode: 'orders' } })
    expect(prompt.value).toContain('projectCode="orders"')
    expect(prompt.value).not.toContain('仅配置后端 SDK')
    await wrapper!.setProps({ context: { projectCode: 'orders', embedChat: 'true' } })
    expect(prompt.value).toContain('embedChat=true')
    await wrapper!.setProps({ scenario: 'workflow-edit', context: { projectCode: 'orders', workflowKey: 'wf-1' } })
    expect(prompt.value).toContain('workflowKey="wf-1"')
    prompt.value = '我的临时任务'
    prompt.dispatchEvent(new Event('input'))
    owner.value = { userId: 8, username: 'reviewer' }
    await flushPromises()
    expect(prompt.value).not.toContain('我的临时任务')
  })

  it('shows the open-project-code step and concise examples for project-onboarding without a copied prompt textarea', async () => {
    mocks.list.mockResolvedValue({ data: [activeConnection] })
    await open({}, 'project-onboarding')

    const workspaceStep = document.querySelector('[data-testid="ai-handoff-workspace-step"]')!
    expect(workspaceStep).not.toBeNull()
    expect(workspaceStep.textContent).toContain('用 AI 工具打开项目代码')
    expect(workspaceStep.querySelector('.ai-handoff__step')?.textContent?.trim()).toBe('2')
    expect(document.querySelector('.ai-handoff__task .ai-handoff__step')?.textContent?.trim()).toBe('3')
    expect(document.querySelector('[aria-label="提示词示例"]')?.textContent).toContain('接入 ReachAI')
    expect(document.querySelector('[data-testid="ai-handoff-prompt"]')).toBeNull()
    expect(copies()).toHaveLength(0)

    await wrapper!.setProps({ scenario: 'doctor-project', context: { projectCode: 'yudao-erp' } })
    await flushPromises()
    expect(document.querySelector('[data-testid="ai-handoff-workspace-step"]')).toBeNull()
    expect(document.querySelector('.ai-handoff__task .ai-handoff__step')?.textContent?.trim()).toBe('2')
    expect(document.querySelector('[aria-label="提示词示例"]')?.textContent).toContain('yudao-erp')
  })

  it('uses the selected project in the retrofit examples without offering a copied task', async () => {
    await open({ projectCode: 'orders' }, 'capability-retrofit')
    const examples = document.querySelector('[aria-label="提示词示例"]')!
    expect(examples.textContent).toContain('项目 orders')
    expect(examples.textContent).not.toContain('{{projectCode}}')
    expect(document.querySelector('.ai-handoff textarea')).toBeNull()
  })

  it('shows workflow examples as reference text without copy or prompt textarea', async () => {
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
    expect(document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')?.value).toContain('taskId="task-1"，claimCode="fixture-code"')
    copies()[0]!.click()
    await flushPromises()
    expect(mocks.copy).toHaveBeenCalledWith(expect.stringContaining('taskId="task-1"，claimCode="fixture-code"'))
  })

  it('keeps actual task instructions visible for manual copying when clipboard access fails', async () => {
    mocks.copy.mockResolvedValue({ copied: false, method: 'manual' })
    await open({ taskId: 'task-1', claimCode: 'fixture-code' }, 'ai-coding-task')
    copies()[0]!.click()
    await flushPromises()
    expect(document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')?.value).toContain('taskId="task-1"，claimCode="fixture-code"')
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

  it('resets copied feedback and prompt edits when reopened', async () => {
    await open({ projectCode: 'orders' })
    const prompt = document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')!
    prompt.value = '自定义任务说明'
    prompt.dispatchEvent(new Event('input'))
    await flushPromises()
    copies()[0]!.click()
    await flushPromises()
    await wrapper!.setProps({ modelValue: false })
    await wrapper!.setProps({ modelValue: true })
    await flushPromises()
    expect(document.querySelector('[role="status"]')).toBeNull()
    const reopenedPrompt = document.querySelector<HTMLTextAreaElement>('[data-testid="ai-handoff-prompt"]')!
    expect(reopenedPrompt.value).toContain('projectCode="orders"')
    expect(document.querySelector('[data-testid="ai-handoff-reset"]')).toBeNull()
  })

  it('handles an unknown scenario without offering an empty copy action', async () => {
    await open({}, 'unknown-scenario')
    expect(document.body.textContent).toContain('找不到这个功能的提示词')
    expect(copies()).toHaveLength(0)
    expect(mocks.list).not.toHaveBeenCalled()
  })

  it('forwards notice and footer slots from AiHandoffButton', async () => {
    const Host = defineComponent({
      components: { AiHandoffButton },
      template: `
        <AiHandoffButton scenario="doctor-project" :context="{ projectCode: 'erp' }">
          <template #notice><p data-testid="slot-notice">自定义提示</p></template>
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
    expect(document.querySelector('[data-testid="slot-footer"]')?.textContent).toBe('底部按钮')
  })

  it('supports a custom inline #task slot in AiHandoffPanel with connection status and copy controls', async () => {
    mocks.list.mockResolvedValue({ data: [activeConnection] })
    const Host = defineComponent({
      components: { AiHandoffPanel },
      template: `
        <AiHandoffPanel scenario="project-workbench-onboarding" :context="{ projectCode: 'wftest-sdk' }">
          <template #task="{ hasActiveConnection, copyButtonType, copy, copied }">
            <button
              data-testid="inline-custom-copy"
              :data-connected="String(hasActiveConnection)"
              :data-type="copyButtonType"
              @click="copy"
            >{{ copied ? '已复制' : '复制任务说明' }}</button>
          </template>
        </AiHandoffPanel>
      `,
    })
    wrapper = mount(Host, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()

    const customCopy = document.querySelector<HTMLButtonElement>('[data-testid="inline-custom-copy"]')!
    expect(customCopy.dataset.connected).toBe('true')
    expect(customCopy.dataset.type).toBe('primary')
    customCopy.click()
    await flushPromises()
    expect(mocks.copy).toHaveBeenCalledWith(expect.stringContaining('projectCode="wftest-sdk"'))
    expect(customCopy.textContent?.trim()).toBe('已复制')
  })
})
