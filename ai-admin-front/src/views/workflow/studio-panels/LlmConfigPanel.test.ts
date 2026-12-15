import { flushPromises, mount } from '@vue/test-utils'
import { h, nextTick, reactive } from 'vue'
import ElementPlus, { ElDropdown, ElForm } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import LlmConfigPanel from './LlmConfigPanel.vue'
import { buildJsonSchemaPreview, inferSchemaFromSampleJson } from './llmSchemaUtils'
import { canvasToDefinition, definitionToCanvas } from '@/utils/studio'
import type { AgentForm } from '@/types/agent'
import type { CanvasNodeData, LlmNodeConfig } from '@/types/studio'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'

const promptApiMocks = vi.hoisted(() => ({
  listPromptTemplates: vi.fn(),
  listPromptVersions: vi.fn(),
}))

vi.mock('@/api/prompt', () => ({
  listPromptTemplates: (...args: unknown[]) => promptApiMocks.listPromptTemplates(...args),
  listPromptVersions: (...args: unknown[]) => promptApiMocks.listPromptVersions(...args),
}))

const wrappers: Array<ReturnType<typeof mount>> = []
beforeEach(() => {
  vi.clearAllMocks()
})
afterEach(() => { wrappers.splice(0).forEach((wrapper) => wrapper.unmount()) })

function makePromptFixtures() {
  const templates: PromptTemplateSummary[] = [
    {
      projectCode: 'erp',
      promptKey: 'refund_policy',
      name: '售后退款规范',
      description: '统一售后审核规则',
      latestVersion: 2,
      labels: { production: 1 },
      status: 'ACTIVE',
      updatedBy: 'alice',
      updatedAt: '2026-10-01T10:00:00Z',
    },
  ]
  const versions: PromptVersionView[] = [
    {
      projectCode: 'erp',
      promptKey: 'refund_policy',
      name: '售后退款规范',
      version: 2,
      resolvedLabel: null,
      labels: { production: 1 },
      systemTemplate: 'v2 仅依据系统数据核对退款条件。',
      userTemplate: '订单 {{ orderNo }}',
      messagesTemplate: null,
      variablesSchema: null,
      modelAlias: null,
      modelOptions: null,
      outputSchema: null,
      commitMessage: 'v2',
      contentDigest: 'digest-v2-123456',
      createdBy: 'alice',
      createdAt: '2026-10-01T10:00:00Z',
    },
    {
      projectCode: 'erp',
      promptKey: 'refund_policy',
      name: '售后退款规范',
      version: 1,
      resolvedLabel: null,
      labels: { production: 1 },
      systemTemplate: 'v1 生产环境退款口径。',
      userTemplate: '订单 {{ orderNo }}',
      messagesTemplate: null,
      variablesSchema: null,
      modelAlias: null,
      modelOptions: null,
      outputSchema: null,
      commitMessage: 'v1',
      contentDigest: 'digest-v1-123456',
      createdBy: 'alice',
      createdAt: '2026-10-01T09:00:00Z',
    },
  ]
  promptApiMocks.listPromptTemplates.mockResolvedValue({ data: templates })
  promptApiMocks.listPromptVersions.mockResolvedValue({ data: versions })
}

function render(config: Partial<LlmNodeConfig> = {}, disabled = false, projectCode: string | null = 'erp') {
  const data = reactive<CanvasNodeData>({
    label: '整理回答', kind: 'llm', configVersion: 2,
    llmConfig: { modelInstanceId: '', systemPrompt: '规则', userPrompt: '问题', ...config },
  })
  const wrapper = mount({
    setup: () => () => h(ElForm, { disabled, labelPosition: 'top' }, () => h(LlmConfigPanel, {
      data, modelOptions: [], modelOptionsLoading: false, modelOptionsLoadError: false,
      variableOptions: ['nodeOutput.lookup.name'],
      projectCode,
    })),
  }, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus],
      stubs: { ModelSelectEmptyState: true, LiquidGlassLayer: true },
    },
  })
  wrappers.push(wrapper)
  return { wrapper, data }
}

async function pickPromptFromDialog(
  wrapper: ReturnType<typeof mount>,
  mode: 'version' | 'production' = 'version',
) {
  await wrapper.findAll('button').find((button) => button.text().trim() === '引用提示词')!.trigger('click')
  await flushPromises()
  await nextTick()
  if (mode === 'production') {
    const prodRadio = Array.from(document.body.querySelectorAll<HTMLLabelElement>('.prompt-ref-mode-box label.el-radio'))
      .find((label) => label.textContent?.includes('跟随生产'))
      ?.querySelector<HTMLInputElement>('input[type="radio"]')
    expect(prodRadio).toBeTruthy()
    prodRadio!.click()
    await flushPromises()
    await nextTick()
  }
  const confirm = Array.from(document.body.querySelectorAll<HTMLButtonElement>('.app-dialog button'))
    .find((btn) => btn.textContent?.trim() === '插入引用')
  expect(confirm).toBeTruthy()
  expect(confirm!.disabled).toBe(false)
  confirm!.click()
  await flushPromises()
  await nextTick()
}

async function insertQuestionVariable(wrapper: ReturnType<typeof mount>) {
  await wrapper.findAll('button').find((button) => button.text() === '插入变量')!.trigger('click')
  await nextTick(); await flushPromises()
  const choice = Array.from(document.querySelectorAll<HTMLButtonElement>('.prompt-variable-group button'))
    .find((button) => button.textContent?.includes('params.question'))!
  expect(choice).toBeTruthy()
  choice.click()
  await nextTick()
}

describe('LLM prompt editing', () => {
  it('inserts a variable at the selected position of the focused message and keeps the other messages', async () => {
    const { wrapper, data } = render({ messages: [
      { id: 's', role: 'system', content: '规则', enabled: true },
      { id: 'u', role: 'user', content: '查询订单状态', enabled: true },
    ] })
    const input = wrapper.get('textarea[aria-label="第 2 条消息内容"]')
    await input.trigger('focus')
    ;(input.element as HTMLTextAreaElement).setSelectionRange(2, 4)
    await insertQuestionVariable(wrapper)
    expect(data.llmConfig!.messages!.map((message) => message.content)).toEqual(['规则', '查询{{ params.question }}状态'])
    expect(data.llmConfig!.userPrompt).toBe('查询{{ params.question }}状态')
    expect(data.llmConfig!.contextVariables).toContain('params.question')
  })

  it('inserts into the focused simple system prompt and synchronizes executable messages', async () => {
    const { wrapper, data } = render({ promptTemplateMode: 'simple', systemPrompt: '请核对', userPrompt: '原始问题' })
    const input = wrapper.get('textarea[placeholder="定义角色、任务和回答约束"]')
    await input.trigger('focus')
    ;(input.element as HTMLTextAreaElement).setSelectionRange(1, 1)
    await insertQuestionVariable(wrapper)
    expect(data.llmConfig!.systemPrompt).toBe('请{{ params.question }}核对')
    expect(data.llmConfig!.messages!.find((message) => message.role === 'system')!.content).toBe('请{{ params.question }}核对')
    expect(data.llmConfig!.userPrompt).toBe('原始问题')
  })

  it.each([
    [
      { id: 'u1', role: 'user' as const, content: '第一条' },
      { id: 'u2', role: 'user' as const, content: '第二条' },
    ],
    [{ id: 'a', role: 'assistant' as const, content: '示例回答' }],
    [{ id: 's', role: 'system' as const, content: '暂时停用', enabled: false }],
  ])('prevents switching to simple mode when it would discard message information: %j', async (...messages) => {
    const { wrapper, data } = render({ messages })
    await nextTick()
    const simple = wrapper.findAll('.prompt-toolbar label').find((item) => item.text() === '简洁')!
    expect(simple.get('input').attributes('disabled')).toBeDefined()
    expect(data.llmConfig!.messages).toEqual(messages)
  })

  it('keeps the shortcut prompt in sync when messages are reordered or disabled', async () => {
    const { wrapper, data } = render({ messages: [
      { id: 'u1', role: 'user', content: '第一条', enabled: true },
      { id: 'u2', role: 'user', content: '第二条', enabled: true },
    ] })
    await wrapper.get('button[aria-label="下移消息"]').trigger('click')
    expect(data.llmConfig!.messages!.map((message) => message.id)).toEqual(['u2', 'u1'])
    expect(data.llmConfig!.userPrompt).toBe('第一条')
    await wrapper.findAll('input[role="switch"]')[1].setValue(false)
    expect(data.llmConfig!.userPrompt).toBe('第二条')
  })

  it('disables node editing under the read-only inspector form', async () => {
    const { wrapper, data } = render({}, true)
    await nextTick()
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').find((button) => button.text() === '引用提示词')!.attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').find((button) => button.text() === '插入变量')!.attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').find((button) => button.text() === '添加消息')!.attributes('disabled')).toBeDefined()
    expect(data.llmConfig!.messages).toHaveLength(2)
  })

  it('inserts a prompt reference at cursor in multi-message mode without polluting contextVariables', async () => {
    makePromptFixtures()
    const { wrapper, data } = render({
      messages: [
        { id: 's', role: 'system', content: '基础规则', enabled: true },
        { id: 'u', role: 'user', content: '查询订单状态', enabled: true },
      ],
      contextVariables: ['input'],
    })

    const input = wrapper.get('textarea[aria-label="第 2 条消息内容"]')
    await input.trigger('focus')
    ;(input.element as HTMLTextAreaElement).setSelectionRange(2, 4)

    await pickPromptFromDialog(wrapper, 'version')

    expect(promptApiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    expect(data.llmConfig!.messages!.map((m) => m.content)).toEqual([
      '基础规则',
      '查询{{prompt:refund_policy@v2}}状态',
    ])
    expect(data.llmConfig!.userPrompt).toBe('查询{{prompt:refund_policy@v2}}状态')
    expect(data.llmConfig!.contextVariables).toEqual(['input'])

    // Newly added message becomes current message target for prompt reference insertion
    wrapper.findComponent(ElDropdown).vm.$emit('command', 'assistant')
    await nextTick()
    await pickPromptFromDialog(wrapper, 'production')
    expect(data.llmConfig!.messages![2].role).toBe('assistant')
    expect(data.llmConfig!.messages![2].content).toBe('{{prompt:refund_policy@production}}')
  })

  it('inserts prompt references in simple mode for both system and user prompts and syncs messages', async () => {
    makePromptFixtures()
    const { wrapper, data } = render({
      promptTemplateMode: 'simple',
      systemPrompt: '请核对',
      userPrompt: '处理 {{ params.question }}',
      contextVariables: ['params.question'],
    })

    const systemInput = wrapper.get('textarea[placeholder="定义角色、任务和回答约束"]')
    await systemInput.trigger('focus')
    ;(systemInput.element as HTMLTextAreaElement).setSelectionRange(1, 1)
    await pickPromptFromDialog(wrapper, 'version')

    expect(data.llmConfig!.systemPrompt).toBe('请{{prompt:refund_policy@v2}}核对')
    expect(data.llmConfig!.messages!.find((m) => m.role === 'system')!.content)
      .toBe('请{{prompt:refund_policy@v2}}核对')

    const userInput = wrapper.get('textarea[placeholder="输入任务，可通过「插入变量」引用上游结果"]')
    await userInput.trigger('focus')
    ;(userInput.element as HTMLTextAreaElement).setSelectionRange(0, 0)
    await pickPromptFromDialog(wrapper, 'production')

    expect(data.llmConfig!.userPrompt).toBe('{{prompt:refund_policy@production}}处理 {{ params.question }}')
    expect(data.llmConfig!.messages!.find((m) => m.role === 'user')!.content)
      .toBe('{{prompt:refund_policy@production}}处理 {{ params.question }}')
    expect(data.llmConfig!.contextVariables).toEqual(['params.question'])
  })

  it('prompts when workflow has no owning projectCode and makes no prompt API calls', async () => {
    const { wrapper } = render({}, false, null)
    await wrapper.findAll('button').find((button) => button.text().trim() === '引用提示词')!.trigger('click')
    await flushPromises()
    await nextTick()

    expect(promptApiMocks.listPromptTemplates).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('未选择归属项目')
    expect(document.body.textContent).toContain('当前 Workflow 未绑定归属项目')
  })

  it('preserves prompt references and existing variables across GraphSpec serialization round-trip', () => {
    const base = {
      name: 'Refund Flow',
      keySlug: 'refund-flow',
      modelInstanceId: 'llm-1',
      systemPrompt: '',
    } as AgentForm
    const definition = canvasToDefinition(base, {
      version: 2,
      nodes: [
        {
          id: 'llm-1',
          type: 'llm',
          position: { x: 100, y: 100 },
          data: {
            label: '退款审核',
            kind: 'llm',
            configVersion: 2,
            llmConfig: {
              modelInstanceId: 'llm-1',
              promptTemplateMode: 'messages',
              systemPrompt: '{{prompt:refund_policy@v2}}',
              userPrompt: '{{prompt:refund_policy@production}} {{prompt:refund_policy}} {{ params.question }}',
              messages: [
                { id: 'system', role: 'system', content: '{{prompt:refund_policy@v2}}', templateEngine: 'mustache', enabled: true },
                { id: 'user', role: 'user', content: '{{prompt:refund_policy@production}} {{prompt:refund_policy}} {{ params.question }}', templateEngine: 'mustache', enabled: true },
              ],
              contextVariables: ['params.question'],
            },
          },
        },
      ],
      edges: [],
    })
    const restored = definitionToCanvas(definition)
    const llmNode = restored.nodes.find((node) => node.id === 'llm-1')
    expect(llmNode?.data.llmConfig?.systemPrompt).toBe('{{prompt:refund_policy@v2}}')
    expect(llmNode?.data.llmConfig?.userPrompt)
      .toBe('{{prompt:refund_policy@production}} {{prompt:refund_policy}} {{ params.question }}')
    expect(llmNode?.data.llmConfig?.messages?.map((m) => m.content)).toEqual([
      '{{prompt:refund_policy@v2}}',
      '{{prompt:refund_policy@production}} {{prompt:refund_policy}} {{ params.question }}',
    ])
    expect(llmNode?.data.llmConfig?.contextVariables).toEqual(['params.question'])
  })

  it('infers nested object and array item schemas from sample JSON and builds JSON Schema preview', () => {
    const inferred = inferSchemaFromSampleJson(
      '{"customer":{"name":"Alice","vip":true},"items":[{"sku":"S1","qty":2}],"tags":["fast"]}',
    )
    expect(inferred).toHaveLength(3)
    expect(inferred[0]).toMatchObject({ name: 'customer', type: 'object' })
    expect(inferred[0].properties?.map((p) => p.name)).toEqual(['name', 'vip'])
    expect(inferred[1]).toMatchObject({ name: 'items', type: 'array', itemType: 'object' })
    expect(inferred[1].itemProperties?.map((p) => p.name)).toEqual(['sku', 'qty'])
    expect(inferred[2]).toMatchObject({ name: 'tags', type: 'array', itemType: 'string' })

    const preview = buildJsonSchemaPreview(inferred, true) as {
      properties: Record<string, { type: string; properties?: Record<string, unknown>; items?: Record<string, unknown> }>
    }
    expect(preview.properties.customer.properties).toHaveProperty('name')
    expect(preview.properties.items.items).toHaveProperty('properties')
  })

  it('renders nested JSON Schema tree and applies LLM sampling parameter presets', async () => {
    const { wrapper, data } = render({
      outputFormat: 'json',
      structuredOutput: true,
      outputSchema: [
        { name: 'customer', type: 'object', properties: [{ name: 'name', type: 'string' }] },
        { name: 'items', type: 'array', itemType: 'object', itemProperties: [{ name: 'sku', type: 'string' }] },
      ],
      modelParams: { temperature: 0.5 },
    })
    await nextTick()
    expect(wrapper.text()).toContain('子属性（object）')
    expect(wrapper.text()).toContain('数组元素类型')

    const preciseBtn = wrapper.findAll('button').find((b) => b.text().trim() === '精确严谨')
    expect(preciseBtn).toBeDefined()
    await preciseBtn!.trigger('click')
    await nextTick()
    expect(data.llmConfig!.modelParams).toMatchObject({ temperature: 0.1, topP: 0.7 })
  }, 15000)
})
