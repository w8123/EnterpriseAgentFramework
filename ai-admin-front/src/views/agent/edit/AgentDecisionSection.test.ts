import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { computed, defineComponent, h, nextTick, reactive, ref } from 'vue'
import ElementPlus from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AgentDecisionSection from './AgentDecisionSection.vue'
import { readModelSelection } from './agentModelSelection'
import type { AgentEngineProfile, AgentPlannerProfile } from '@/api/workflow'
import { provideAgentEditor, type AgentEditor } from './useAgentEditor'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'

const apiMocks = vi.hoisted(() => ({
  listIndependentPromptTemplates: vi.fn(),
  listPromptTemplates: vi.fn(),
  listPromptVersions: vi.fn(),
}))

vi.mock('@/api/prompt', () => ({
  listIndependentPromptTemplates: (...args: unknown[]) => apiMocks.listIndependentPromptTemplates(...args),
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
  engines?: AgentEngineProfile[]
  engine?: string
  profiles?: AgentPlannerProfile[]
  planner?: string
  projectCode?: string | null
  projectId?: number | null
  systemPrompt?: string
  description?: string
  independent?: boolean
  canWrite?: boolean
} = {}) {
  const form = reactive({
    keySlug: 'order-helper',
    name: '订单助手',
    description: options.description ?? 'Agent 原始描述，不可被提示词引用改动',
    projectId: options.projectId ?? (options.projectCode ? 10 : null),
    projectCode: options.projectCode ?? null,
    visibility: options.independent ? 'PRIVATE' : 'PROJECT',
    allowedRoles: [] as string[],
    enabled: true,
  })
  const supervisor = reactive({
    engineProfile: options.engine ?? '',
    interactivePlanner: options.planner ?? '',
    systemPrompt: options.systemPrompt ?? '先核对身份再回答',
    modelInstanceId: '',
    modelSelection: readModelSelection(),
    maxPlanSteps: 6,
    maxWorkflowCalls: 4,
    maxReplans: 2,
    totalTimeoutMs: 300_000,
    workflowTimeoutMs: 180_000,
    pageBridgeTimeoutMs: 30_000,
    parallelReadOnly: true,
    policyProfile: 'STANDARD',
    toolCatalogMode: options.independent ? 'ALLOW_LIST' : 'PROJECT_CAPABILITIES',
  })
  const advancedSettingsVisible = ref(false)
  const systemPromptDialogVisible = ref(false)
  const systemPromptDraft = ref('')
  const activeConfigSection = ref<'decision'>('decision')
  const canWrite = ref(options.canWrite ?? true)

  const editor = {
    independentAgent: ref(options.independent === true),
    isNew: options.independent === true,
    advancedSettingsVisible,
    systemPromptDialogVisible,
    systemPromptDraft,
    totalTimeoutSeconds: computed({
      get: () => Math.round(supervisor.totalTimeoutMs / 1000),
      set: (value: number) => { supervisor.totalTimeoutMs = value * 1000 },
    }),
    activeConfigSection,
    recommendedModels: ref([
      { id: 'm1', name: '标准对话', modelName: 'text' },
      { id: 'm2', name: '识图助手', modelName: 'vision', capabilities: ['vision'] },
      { id: 'm3', name: '推理模型', modelName: 'reasoner' },
    ]),
    requiredModelFeatures: ref([]),
    modelCatalogReady: ref(true),
    engineProfiles: ref(options.engines ?? []),
    plannerProfiles: ref(options.profiles ?? []),
    llmModelInstancesLoading: ref(false),
    llmModelInstancesLoadError: ref(false),
    supervisor,
    form,
    canWriteAgent: computed(() => canWrite.value),
    projectCodeById: (id?: number | null) => (id === 10 ? 'erp' : null),
    projectSummaryLabel: computed(() => (options.independent ? '独立应用' : form.projectCode ? 'ERP 系统' : '项目未确认')),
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

describe('员工选模范围', () => {
  it('限定只从勾选项选默认，移除默认后同步调整，全部与固定均清空限定列表', async () => {
    const { wrapper, supervisor } = mountDecisionSection()
    const scope = wrapper.getComponent({ name: 'ElSegmented' })
    const picker = wrapper.get('.default-model').getComponent({ name: 'ElSelect' })
    expect(wrapper.get('.model-scope').text()).toContain('隐藏选模入口')
    picker.vm.$emit('update:modelValue', 'm2')
    scope.vm.$emit('update:modelValue', 'LIMITED')
    await nextTick()
    expect(supervisor.modelSelection).toEqual({ mode: 'LIMITED', modelInstanceIds: ['m2'] })
    expect(wrapper.get('.default-model [role="alert"]').text()).toContain('至少选择两个模型')
    expect(wrapper.get('.model-list').text()).toContain('多模态')
    const boxes = wrapper.findAll('.model-list input[type="checkbox"]')
    await boxes[0].setValue(true)
    expect(supervisor.modelSelection.modelInstanceIds).toEqual(['m2', 'm1'])
    picker.vm.$emit('update:modelValue', 'm3')
    expect(supervisor.modelInstanceId).toBe('m2')
    await boxes[2].setValue(true)
    await boxes[1].setValue(false)
    expect(supervisor.modelInstanceId).toBe('m1')
    expect(wrapper.find('.default-model [role="alert"]').exists()).toBe(false)
    scope.vm.$emit('update:modelValue', 'ALL')
    await nextTick()
    expect(wrapper.get('.model-list').text()).toContain('当前可见 3 个')
    expect(wrapper.findAll('.model-list input[type="checkbox"]')).toHaveLength(0)
    expect(supervisor.modelSelection).toEqual({ mode: 'ALL', modelInstanceIds: [] })
    scope.vm.$emit('update:modelValue', 'FIXED')
    await nextTick()
    expect(wrapper.find('.model-list').exists()).toBe(false)
    expect(supervisor.modelInstanceId).toBe('m1')
  })

  it.each([{ canWrite: false }, { independent: true }])('只读与新建独立应用不允许变更范围或默认值 %o', options => {
    const { wrapper, supervisor } = mountDecisionSection(options)
    const scope = wrapper.getComponent({ name: 'ElSegmented' })
    const picker = wrapper.get('.default-model').getComponent({ name: 'ElSelect' })
    expect(scope.props('disabled')).toBe(true)
    expect(picker.props('disabled')).toBe(true)
    scope.vm.$emit('update:modelValue', 'ALL')
    picker.vm.$emit('update:modelValue', 'm2')
    expect(supervisor.modelSelection.mode).toBe('FIXED')
    expect(supervisor.modelInstanceId).toBe('')
  })

  it('指定主引擎时收回选模入口，保留原默认模型', async () => {
    const { wrapper, supervisor } = mountDecisionSection({ engines: [{ id: 'core', engine: 'CODEX_CLI', label: '主引擎' }] })
    supervisor.modelInstanceId = 'm1'
    const scope = wrapper.getComponent({ name: 'ElSegmented' })
    scope.vm.$emit('update:modelValue', 'ALL')
    await nextTick()
    expect(wrapper.get('.main-engine').text()).toContain('仅保留默认模型')
    wrapper.get('.main-engine').getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'core')
    await nextTick()
    expect(scope.props('disabled')).toBe(true)
    scope.vm.$emit('update:modelValue', 'LIMITED')
    expect(supervisor.modelSelection.mode).toBe('FIXED')
    expect(supervisor.modelInstanceId).toBe('m1')
  })
})

describe('AgentDecisionSection interactive queries', () => {
  const profiles = [
    { id: 'basic', label: '标准查询', engine: 'AGENTSCOPE', defaultRoute: true,
      maxRequests: 4, maxInputTokens: 24000, maxOutputTokens: 1024, timeoutMs: 25000 },
    { id: 'fast', label: '快速查询', engine: 'CODEX_CLI', defaultRoute: false,
      maxRequests: 7, maxInputTokens: 32000, maxOutputTokens: 2048, timeoutMs: 12500 },
  ]

  it('没有可选引擎时显示默认主引擎及授权方式', async () => {
    const { wrapper } = mountDecisionSection({})
    await flushPromises()
    const engine = wrapper.get('.main-engine')
    expect(engine.text()).toContain('AgentScope（默认）')
    expect(engine.text()).toContain('请联系管理员')
    expect(engine.getComponent({ name: 'ElSelect' }).props('disabled')).toBe(true)
  })

  it('切换到主引擎时清空并停用独立查询规划，切回使用服务端默认', async () => {
    const { wrapper, supervisor } = mountDecisionSection({ profiles, planner: 'basic', engines: [
      profiles[1], { id: 'core', engine: 'PLATFORM_MODEL', label: '平台模型' },
    ] })
    const select = wrapper.get('.main-engine').getComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 'basic')
    expect(supervisor.engineProfile).toBe('')
    expect(supervisor.interactivePlanner).toBe('basic')
    select.vm.$emit('update:modelValue', 'fast')
    await flushPromises()
    expect(supervisor.engineProfile).toBe('fast')
    expect(supervisor.interactivePlanner).toBe('')
    expect(wrapper.find('.planner').exists()).toBe(false)
    expect(wrapper.get('.main-engine').text()).toContain('输入预算 32,000 token')
    select.vm.$emit('update:modelValue', 'core')
    await nextTick()
    expect(wrapper.find('.main-engine .planner-budget').exists()).toBe(false)
    select.vm.$emit('update:modelValue', '')
    await nextTick()
    expect(wrapper.get('.planner').text()).toContain('跟随服务端默认')
  })

  it('主引擎失去授权时不展示原 ID，只有编辑者能恢复默认', async () => {
    const { wrapper, supervisor } = mountDecisionSection({ engine: 'old-engine-id', canWrite: false })
    expect(wrapper.get('.main-engine [role="alert"]').text()).toContain('已保留原引擎')
    expect(wrapper.html()).not.toContain('old-engine-id')
    const select = wrapper.get('.main-engine').getComponent({ name: 'ElSelect' })
    expect(select.props('disabled')).toBe(true)
    select.vm.$emit('update:modelValue', '')
    expect(supervisor.engineProfile).toBe('old-engine-id')
  })

  it('names the platform model once and preserves new provider identities', async () => {
    const { wrapper } = mountDecisionSection({ profiles: [
      { ...profiles[0], label: '平台模型', engine: 'PLATFORM_MODEL' },
      { ...profiles[1], label: '备选查询', engine: 'OTHER_ENGINE' },
    ] })
    await flushPromises()
    const text = wrapper.get('.planner').text()
    expect(text).toContain('服务端默认使用平台模型。')
    expect(text).not.toContain('PLATFORM_MODEL')
    wrapper.get('.planner').getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'fast')
    await flushPromises()
    expect(wrapper.get('.planner').text()).toContain('备选查询（OTHER_ENGINE）')
  })

  it('hides the entire field if the server offers no profiles and none was saved', () => {
    const { wrapper } = mountDecisionSection()
    expect(wrapper.text()).not.toContain('交互式查询引擎')
  })

  it('shows the effective budget and permits only listed profiles or the live default', async () => {
    const { wrapper, supervisor } = mountDecisionSection({ profiles })
    await flushPromises()
    const planner = wrapper.get('.planner')
    const select = planner.getComponent({ name: 'ElSelect' })
    expect(planner.text()).toContain('跟随服务端默认')
    expect(planner.text()).toContain('服务端默认使用标准查询（AgentScope）')
    expect(planner.text()).toContain('输入预算 24,000 token')
    expect(planner.text()).toContain('仅用于 A2UI 只读查询规划')
    select.vm.$emit('update:modelValue', 'arbitrary')
    expect(supervisor.interactivePlanner).toBe('')
    select.vm.$emit('update:modelValue', 'fast')
    await flushPromises()
    expect(supervisor.interactivePlanner).toBe('fast')
    expect(planner.text()).toContain('快速查询（Codex CLI）')
    expect(planner.text()).toContain('每个任务最多 7 次请求')
    expect(planner.text()).toContain('单次规划超时 12.5 秒')
    expect(planner.text()).toContain('输出预算 2,048 token')
    select.vm.$emit('update:modelValue', '')
    await nextTick()
    expect(supervisor.interactivePlanner).toBe('')
    expect(planner.text()).toContain('输入预算 24,000 token')
  })

  it('preserves unavailable values without rendering their raw content, and offers recovery', async () => {
    const { wrapper, supervisor } = mountDecisionSection({ planner: 'unavailable-value' })
    const planner = wrapper.get('.planner')
    expect(planner.get('[role="alert"]').text()).toContain('已保留选择')
    expect(wrapper.html()).not.toContain('unavailable-value')
    expect(supervisor.interactivePlanner).toBe('unavailable-value')
    planner.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', '')
    await nextTick()
    expect(supervisor.interactivePlanner).toBe('')
    expect(wrapper.find('.planner').exists()).toBe(false)
  })

  it('keeps a read-only selection locked and does not assume the first profile is the default', () => {
    const { wrapper, supervisor } = mountDecisionSection({ profiles: [profiles[1]], canWrite: false })
    const planner = wrapper.get('.planner')
    const select = planner.getComponent({ name: 'ElSelect' })
    expect(select.props('disabled')).toBe(true)
    expect(planner.find('.planner-budget').exists()).toBe(false)
    select.vm.$emit('update:modelValue', 'fast')
    expect(supervisor.interactivePlanner).toBe('')
  })
})

describe('AgentDecisionSection prompt reference integration', () => {
  it('独立应用新建时禁选模型，工作要求示例和实际引用都带模板 ID', async () => {
    apiMocks.listIndependentPromptTemplates.mockResolvedValue({ data: [makeTemplate({ projectCode: '', templateId: 321 })] })
    apiMocks.listPromptVersions.mockResolvedValue({ data: [makeVersion({ projectCode: '', templateId: 321 })] })
    const { wrapper } = mountDecisionSection({ independent: true })
    expect(wrapper.getComponent({ name: 'ElSelect' }).props('disabled')).toBe(true)
    expect(wrapper.text()).toContain('{{prompt:policy#123@v2}}')
    await wrapper.findAll('button').find(b => b.text().includes('引用提示词'))!.trigger('click')
    await flushPromises()
    expect(apiMocks.listIndependentPromptTemplates).toHaveBeenCalledOnce()
    expect(apiMocks.listPromptTemplates).not.toHaveBeenCalled()
    expect(apiMocks.listPromptVersions).toHaveBeenCalledWith('', 321)
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim()).toBe('{{prompt:refund_policy#321@v2}}')
  })

  it('shows missing-project guidance while a project selection remains unconfirmed', async () => {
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
    expect((readonlyWrapper.get('textarea[aria-label="工作要求"]').element as HTMLTextAreaElement).readOnly).toBe(true)
    const readonlyTrigger = readonlyWrapper.findAll('button').find((b) => b.text().includes('引用提示词'))
    expect(readonlyTrigger?.attributes('disabled')).toBeDefined()
  })
})
