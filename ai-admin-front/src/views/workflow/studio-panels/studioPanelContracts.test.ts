import { describe, expect, it } from 'vitest'
import { reactive, nextTick } from 'vue'
import { mount, shallowMount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import type { CanvasNodeData } from '@/types/studio'
import McpConfigPanel from './McpConfigPanel.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import NodeConfigPanel from './NodeConfigPanel.vue'
import VariableAssignConfigPanel from './VariableAssignConfigPanel.vue'
import ErrorHandlingSection from './ErrorHandlingSection.vue'
import ParameterConfigPanel from './ParameterConfigPanel.vue'
import DocumentExtractConfigPanel from './DocumentExtractConfigPanel.vue'
import IntentClassifierConfigPanel from './IntentClassifierConfigPanel.vue'
import KnowledgeWriteConfigPanel from './KnowledgeWriteConfigPanel.vue'
import AnswerConfigPanel from './AnswerConfigPanel.vue'
import LlmSchemaFieldTree from './LlmSchemaFieldTree.vue'

const options = { modelOptions: [], modelOptionsLoading: false, modelOptionsLoadError: false }
const global = { plugins: [ElementPlus], stubs: { ModelSelectEmptyState: true } }

describe('Studio panel edits', () => {
  it('waits for edits to attach parameter, document or classifier defaults', async () => {
    const data = reactive<CanvasNodeData>({ kind: 'parameter', label: 'X', configVersion: 2 })
    const wrapper = mount(ParameterConfigPanel, { props: { data, ...options }, global })
    expect(data.parameterConfig).toBeUndefined()
    wrapper.getComponent({ name: 'ElSegmented' }).vm.$emit('update:modelValue', 'llm')
    await nextTick()
    expect(data.parameterConfig?.mode).toBe('llm')
    const graph = canvasNodeToGraphNode({ id: 'x', type: 'parameter', data, position: { x: 0, y: 0 } }, {})
    expect(graph.config).toMatchObject({ extractMode: 'llm', inputExpression: 'input' })
    expect(graph.config).not.toHaveProperty('mode')
    wrapper.unmount()
    const doc = reactive<CanvasNodeData>({ kind: 'documentExtract', label: 'D', configVersion: 2 })
    const document = mount(DocumentExtractConfigPanel, { props: { data: doc }, global })
    expect(doc.documentExtractConfig).toBeUndefined()
    await document.findAll('button').find(b => b.text() === '添加字段')!.trigger('click')
    expect(doc.documentExtractConfig?.fields).toHaveLength(1)
    document.unmount()
    const classifier = reactive<CanvasNodeData>({ kind: 'classifier', label: 'C', configVersion: 2, outputs: [] })
    const panel = mount(IntentClassifierConfigPanel, { props: { data: classifier, ...options }, global })
    expect(classifier.classifierConfig).toBeUndefined()
    expect(classifier.outputs).toEqual([])
    panel.unmount()
  })

  it('keeps answers scoped to the answer config', async () => {
    const data = reactive(createDefaultNodeData('answer', '回复'))
    const before = data.template
    const wrapper = mount(AnswerConfigPanel, { props: { data }, global })
    await wrapper.get('textarea').setValue('实际回复')
    expect(data.answerConfig?.template).toBe('实际回复')
    expect(data.template).toBe(before)
    wrapper.unmount()
  })

  it('does not clear another section error', () => {
    const wrapper = shallowMount(NodeConfigPanel, { props: {
      data: createDefaultNodeData('variable', 'assign'), nodeId: 'a', ...options,
      knowledgeOptions: [], toolOptions: [], variableOptions: [], credentialOptions: [],
    }, global })
    const error = { nodeId: 'a', valid: false, message: 'invalid JSON' }
    wrapper.getComponent(VariableAssignConfigPanel).vm.$emit('validationChange', error)
    wrapper.getComponent(ErrorHandlingSection).vm.$emit('validation-change', { nodeId: 'a', valid: true })
    expect(wrapper.emitted('validationChange')?.slice(-1)[0]).toEqual([error])
    wrapper.unmount()
  })

  it('uses only formal codes for writes and keeps the approval field names scoped', () => {
    const data = reactive(createDefaultNodeData('knowledgeWrite', '写入'))
    const panel = mount(KnowledgeWriteConfigPanel, {
      props: { data, knowledgeOptions: [
        { id: 3, name: '无编码' }, { id: 4, name: '有效', code: 'docs' },
      ] as never }, global,
    })
    expect(panel.findAllComponents({ name: 'ElOption' }).map(o => o.props('value'))).toEqual(['docs'])
    panel.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'docs')
    expect(data.knowledgeWriteConfig?.knowledgeBaseCode).toBe('docs')
    expect(data.knowledgeWriteConfig).not.toHaveProperty('tags')
    expect(data.knowledgeWriteConfig).not.toHaveProperty('mode')
    expect(createDefaultNodeData('approval', '审批').approvalConfig).not.toHaveProperty('approvers')
    panel.unmount()
  })

  it('preserves MCP JSON through blur, edits, invalid input and save while headers stay strings', async () => {
    const data = reactive(createDefaultNodeData('mcp', '查询'))
    const inputs = {
      enabled: false, limit: 2, list: [1, false, null], options: { nested: { mode: 'read' } },
      empty: null, expression: '{{ params.question }}', text: '2', arg: { keep: true },
    }
    data.mcpConfig = { toolName: 'lookup', inputMapping: inputs, headers: { Count: '2' } }
    const panel = mount(McpConfigPanel, { props: { data }, global: {
      plugins: [ElementPlus], stubs: { CredentialSelect: true },
    } })
    try {
      const [mapping, headers] = panel.findAll('textarea')
      const initial = data.mcpConfig.inputMapping
      await mapping.trigger('blur')
      expect(data.mcpConfig.inputMapping).toEqual(inputs)
      expect(data.mcpConfig.inputMapping).toBe(initial)
      const next = { ...inputs, expression: 'params.replaced' }
      await mapping.setValue(JSON.stringify(next))
      await mapping.trigger('blur')
      expect(data.mcpConfig.inputMapping).toEqual(next)
      for (const invalid of ['[1]', '{', 'null', 'false']) {
        await mapping.setValue(invalid)
        await mapping.trigger('blur')
        expect(data.mcpConfig.inputMapping).toEqual(next)
        expect(JSON.parse(mapping.element.value)).toEqual(next)
      }
      panel.findAllComponents(StudioVariableInsertButton)[1].vm.$emit('insert', '{{ params.extra }}')
      await nextTick()
      expect(data.mcpConfig.inputMapping).toMatchObject(next)
      expect(Object.values(data.mcpConfig.inputMapping)).toContain('{{ params.extra }}')
      await headers.setValue('Count = 3\nFlag = false\nShape = [1,2]')
      await headers.trigger('blur')
      const saved = canvasNodeToGraphNode({ id: 'm', type: 'mcp', data, position: { x: 0, y: 0 } }, {})
      expect(saved.config).toMatchObject({ inputMapping: next, headers: { Count: '3', Flag: 'false', Shape: '[1,2]' } })
      const restored: CanvasNodeData = graphConfigToNodeData('mcp', '重开', saved.config!, {})
      expect(restored.mcpConfig?.inputMapping).toEqual(data.mcpConfig.inputMapping)
      expect(restored.mcpConfig?.headers).toEqual(data.mcpConfig.headers)
      const other = reactive(createDefaultNodeData('mcp', '另一节点'))
      other.mcpConfig = { toolName: 'another', inputMapping: { limit: '2' } }
      await panel.setProps({ data: other })
      expect(JSON.parse(mapping.element.value)).toEqual({ limit: '2' })
      await mapping.trigger('blur')
      expect(other.mcpConfig.inputMapping).toEqual({ limit: '2' })
    } finally { panel.unmount() }
  })

  it('keeps unrelated MCP mappings typed when the input port editor changes a binding', async () => {
    const data = reactive(createDefaultNodeData('mcp', '调用'))
    data.inputs = [{ id: 'query', name: 'query', type: 'string' }]
    const untouched = { count: 2, options: { keys: [false, null] } }
    data.mcpConfig = { toolName: 'lookup', inputMapping: { ...untouched, query: 'params.id' } }
    const panel = mount(NodeConfigPanel, { props: {
      data, nodeId: 'm', ...options, knowledgeOptions: [], toolOptions: [], variableOptions: [], credentialOptions: [],
    }, global: { plugins: [ElementPlus], stubs: { CredentialSelect: true } } })
    try {
      const row = panel.get('.input-contract-row')
      await row.get('input').setValue('sku')
      await row.get('input').trigger('change')
      expect(data.mcpConfig.inputMapping).toEqual({ ...untouched, sku: 'params.id' })
      expect(JSON.parse(panel.getComponent(McpConfigPanel).findAll('textarea')[0].element.value))
        .toEqual(data.mcpConfig.inputMapping)
      row.findAllComponents({ name: 'ElSelect' })[1].vm.$emit('change', 'params.sku')
      expect(data.mcpConfig.inputMapping).toEqual({ ...untouched, sku: 'params.sku' })
      await row.get('button').trigger('click')
      expect(data.mcpConfig.inputMapping).toEqual(untouched)
    } finally { panel.unmount() }
  })

  it('requires non-idempotent MCP acknowledgement only for multiple attempts', async () => {
    const data = reactive(createDefaultNodeData('mcp', '调用'))
    data.retry = { enabled: true, maxAttempts: 1, backoffMs: 100 }
    const panel = mount(ErrorHandlingSection, { props: { data }, global })
    const state = (panel.vm as unknown as { $: { setupState: { requiresNonIdempotentConfirm: boolean } } }).$.setupState
    expect(state.requiresNonIdempotentConfirm).toBe(false)
    data.retry.maxAttempts = 2
    await nextTick()
    expect(state.requiresNonIdempotentConfirm).toBe(true)
    panel.unmount()
  })

  it('clears a stale scalar default when switching to an object', async () => {
    const field = reactive({ name: 'profile', type: 'string' as const, defaultValue: 'stale' })
    const wrapper = mount(LlmSchemaFieldTree, { props: { fields: [field] }, global })
    const select = wrapper.getComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 'object')
    select.vm.$emit('change', 'object')
    await nextTick()
    expect(field).not.toHaveProperty('defaultValue')
    expect(field).toHaveProperty('properties')
    wrapper.unmount()
  })
})
