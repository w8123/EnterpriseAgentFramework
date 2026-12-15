import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { computed, defineComponent, h, nextTick, reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AgentDecisionSection from './AgentDecisionSection.vue'
import { provideAgentEditor, type AgentEditor } from './useAgentEditor'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'

const apiMocks = vi.hoisted(() => ({
  listPromptTemplates: vi.fn(),
  listPromptVersions: vi.fn(),
}))

vi.mock('@/api/prompt', () => ({
  listPromptTemplates: (...args: unknown[]) => apiMocks.listPromptTemplates(...args),
  listPromptVersions: (...args: unknown[]) => apiMocks.listPromptVersions(...args),
}))

const wrappers: VueWrapper[] = []

function makeTemplate(overrides: Partial<PromptTemplateSummary> = {}): PromptTemplateSummary {
  return {
    projectCode: 'erp',
    promptKey: 'refund_policy',
    name: '售后退款规范',
    description: '退款审核口径',
    latestVersion: 2,
    labels: { production: 1 },
    status: 'ACTIVE',
    updatedBy: 'alice',
    updatedAt: '2026-10-01T10:00:00Z',
    ...overrides,
  }
}

function makeVersion(overrides: Partial<PromptVersionView> = {}): PromptVersionView {
  return {
    projectCode: 'erp',
    promptKey: 'refund_policy',
    name: '售后退款规范',
    version: 2,
    resolvedLabel: null,
    labels: { production: 1 },
    systemTemplate: '严格依据订单系统状态回答退款问题。',
    userTemplate: '处理订单 {{ orderNo }}',
    messagesTemplate: null,
    variablesSchema: null,
    modelAlias: null,
    modelOptions: null,
    outputSchema: null,
    commitMessage: 'v2',
    contentDigest: 'digest1234567890',
    createdBy: 'alice',
    createdAt: '2026-10-01T10:00:00Z',
    ...overrides,
  }
}

function mountDecisionSection(options: {
  projectCode?: string | null
  projectId?: number | null
  systemPrompt?: string
  description?: string
  canWrite?: boolean
} = {}) {
  const form = reactive({
    keySlug: 'order-helper',
    name: '订单助手',
    description: options.description ?? 'Agent 原始描述，不可被提示词引用改动',
    projectId: options.projectId ?? (options.projectCode ? 10 : null),
    projectCode: options.projectCode ?? null,
    visibility: 'PROJECT',
    allowedRoles: [] as string[],
    enabled: true,
  })
  const supervisor = reactive({
    systemPrompt: options.systemPrompt ?? '先核对身份再回答',
    modelInstanceId: '',
    maxPlanSteps: 6,
    maxWorkflowCalls: 4,
    maxReplans: 2,
    totalTimeoutMs: 300_000,
    workflowTimeoutMs: 180_000,
    pageBridgeTimeoutMs: 30_000,
    parallelReadOnly: true,
    policyProfile: 'STANDARD',
    toolCatalogMode: 'PROJECT_CAPABILITIES',
  })
  const advancedSettingsVisible = ref(false)
  const systemPromptDialogVisible = ref(false)
  const systemPromptDraft = ref('')
  const activeConfigSection = ref<'decision'>('decision')
  const canWrite = ref(options.canWrite ?? true)

  const editor = {
    advancedSettingsVisible,
    systemPromptDialogVisible,
    systemPromptDraft,
    totalTimeoutSeconds: computed({
      get: () => Math.round(supervisor.totalTimeoutMs / 1000),
      set: (value: number) => { supervisor.totalTimeoutMs = value * 1000 },
    }),
    activeConfigSection,
    llmModelInstances: ref([]),
    llmModelInstancesLoading: ref(false),
    llmModelInstancesLoadError: ref(false),
    supervisor,
    form,
    canWriteAgent: computed(() => canWrite.value),
    projectCodeById: (id?: number | null) => (id === 10 ? 'erp' : null),
    projectSummaryLabel: computed(() => (form.projectCode ? 'ERP 系统' : '平台级')),
    openSystemPromptEditor: () => {
      systemPromptDraft.value = supervisor.systemPrompt || ''
      systemPromptDialogVisible.value = true
    },
    applySystemPromptDraft: () => {
      supervisor.systemPrompt = systemPromptDraft.value
      systemPromptDialogVisible.value = false
    },
    loadModelInstances: vi.fn(),
    handleModelSelectVisible: vi.fn(),
  } as unknown as AgentEditor

  const Host = defineComponent({
    setup() {
      provideAgentEditor(editor)
      return () => h(AgentDecisionSection)
    },
  })

  const wrapper = mount(Host, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      stubs: {
        LiquidGlassLayer: true,
        ModelSelectEmptyState: true,
      },
    },
  })
  wrappers.push(wrapper)
  return { wrapper, form, supervisor, systemPromptDialogVisible, systemPromptDraft }
}

function findBodyButton(text: string): HTMLButtonElement | undefined {
  return Array.from(document.body.querySelectorAll<HTMLButtonElement>('.app-dialog button'))
    .find((btn) => btn.textContent?.trim() === text)
}

beforeEach(() => {
  vi.clearAllMocks()
})

afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount())
})

describe('AgentDecisionSection prompt reference integration', () => {
  it('shows missing-project guidance without calling APIs when Agent has no owning project', async () => {
    const { wrapper, form, supervisor } = mountDecisionSection({
      projectCode: null,
      projectId: null,
      systemPrompt: '原始工作要求',
    })

    const trigger = wrapper.findAll('button').find((b) => b.text().includes('引用提示词'))
    expect(trigger).toBeTruthy()
    await trigger!.trigger('click')
    await flushPromises()
    await nextTick()

    expect(apiMocks.listPromptTemplates).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('未选择归属项目')
    expect(document.body.textContent).toContain('请先在「基本信息」中选择所属项目')
    expect(findBodyButton('插入引用')?.disabled).toBe(true)
    expect(supervisor.systemPrompt).toBe('原始工作要求')
    expect(form.description).toBe('Agent 原始描述，不可被提示词引用改动')
  })

  it('inserts fixed prompt reference at cursor selection in work requirements without touching Agent description', async () => {
    apiMocks.listPromptTemplates.mockResolvedValue({ data: [makeTemplate()] })
    apiMocks.listPromptVersions.mockResolvedValue({
      data: [
        makeVersion({ version: 2, systemTemplate: 'v2 静态规则' }),
        makeVersion({ version: 1, systemTemplate: 'v1 生产静态规则' }),
      ],
    })

    const { wrapper, form, supervisor } = mountDecisionSection({
      projectCode: 'erp',
      systemPrompt: '先核对身份再回答',
      description: '保持不变的 Agent 描述',
    })

    const textarea = wrapper.get('textarea[aria-label="工作要求"]')
    await textarea.trigger('focus')
    ;(textarea.element as HTMLTextAreaElement).setSelectionRange(5, 5)
    await textarea.trigger('select')

    const trigger = wrapper.findAll('button').find((b) => b.text().includes('引用提示词'))
    await trigger!.trigger('click')
    await flushPromises()
    await nextTick()

    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    expect(apiMocks.listPromptVersions).toHaveBeenCalledWith('erp', 'refund_policy')
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:refund_policy@v2}}')

    const confirmBtn = findBodyButton('插入引用')
    expect(confirmBtn?.disabled).toBe(false)
    confirmBtn!.click()
    await flushPromises()
    await nextTick()

    expect(supervisor.systemPrompt).toBe('先核对身份{{prompt:refund_policy@v2}}再回答')
    expect(form.description).toBe('保持不变的 Agent 描述')
  })

  it('copies editable text separately from a versioned reference', async () => {
    apiMocks.listPromptTemplates.mockResolvedValue({ data: [makeTemplate()] })
    apiMocks.listPromptVersions.mockResolvedValue({ data: [makeVersion({ version: 1, systemTemplate: '合同审核规则' })] })
    const { wrapper, supervisor } = mountDecisionSection({ projectCode: 'erp', systemPrompt: '先核实。' })
    await wrapper.findAll('button').find(button => button.text().includes('引用提示词'))!.trigger('click')
    await flushPromises()
    findBodyButton('仅复制正文')!.click()
    await nextTick()
    expect(supervisor.systemPrompt).toBe('先核实。\n\n合同审核规则')
  })

  it('supports inserting follow-production prompt reference in fullscreen editor and disables trigger when read-only', async () => {
    apiMocks.listPromptTemplates.mockResolvedValue({ data: [makeTemplate()] })
    apiMocks.listPromptVersions.mockResolvedValue({
      data: [
        makeVersion({ version: 2, systemTemplate: 'v2 规则' }),
        makeVersion({ version: 1, systemTemplate: 'v1 生产规则' }),
      ],
    })

    const { wrapper, form, supervisor } = mountDecisionSection({
      projectCode: 'erp',
      systemPrompt: '开头。',
      description: '只属于基本信息的描述',
    })

    await wrapper.get('button[aria-label="放大编辑工作要求"]').trigger('click')
    await flushPromises()
    await nextTick()

    const dialogTrigger = Array.from(document.body.querySelectorAll<HTMLButtonElement>('.system-prompt-dialog-toolbar button'))
      .find((btn) => btn.textContent?.includes('引用提示词'))
    expect(dialogTrigger).toBeTruthy()
    dialogTrigger!.click()
    await flushPromises()
    await nextTick()

    const prodRadio = Array.from(document.body.querySelectorAll<HTMLLabelElement>('.prompt-ref-mode-box label.el-radio'))
      .find((label) => label.textContent?.includes('跟随生产'))
      ?.querySelector<HTMLInputElement>('input[type="radio"]')
    expect(prodRadio).toBeTruthy()
    prodRadio!.click()
    await flushPromises()
    await nextTick()

    findBodyButton('插入引用')!.click()
    await flushPromises()
    await nextTick()

    findBodyButton('保存工作要求')!.click()
    await nextTick()

    expect(supervisor.systemPrompt).toBe('开头。{{prompt:refund_policy@production}}')
    expect(form.description).toBe('只属于基本信息的描述')

    // Read-only disables trigger button
    const { wrapper: readonlyWrapper } = mountDecisionSection({
      projectCode: 'erp',
      canWrite: false,
    })
    const readonlyTrigger = readonlyWrapper.findAll('button').find((b) => b.text().includes('引用提示词'))
    expect(readonlyTrigger?.attributes('disabled')).toBeDefined()
  })
})
