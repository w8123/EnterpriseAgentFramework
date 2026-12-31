import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import type { CanvasNode, CanvasNodeKind } from '@/types/studio'
import StudioNodeCard from './StudioNodeCard.vue'
import { studioNodeCardModel, type StudioNodeCardContext } from './studioNodeCardModel'

const HandleStub = { name: 'Handle', props: ['id', 'type', 'position'], template: '<i class="handle-stub" :data-type="type" :data-id="id" />' }

function data(partial: Partial<CanvasNode['data']> = {}): CanvasNode['data'] {
  return { kind: 'tool', label: '查库存', inputs: [], outputs: [], ...partial } as CanvasNode['data']
}

function render(kind: CanvasNodeKind, nodeData: CanvasNode['data'], runLabel = '', context: StudioNodeCardContext = {}) {
  return mount(StudioNodeCard, {
    props: { model: studioNodeCardModel(kind, 'n1', nodeData, { projectCode: 'yudao-erp', ...context }), runLabel },
    global: { stubs: { Handle: HandleStub, 'el-icon': { template: '<span><slot /></span>' } } },
  })
}

describe('StudioNodeCard', () => {
  const modelOptions = [{ id: 'model-a', provider: 'deepseek' }, { id: 'model-b', provider: 'openai' }]

  it.each([
    { selected: 'model-a', defaultId: 'model-b', provider: 'deepseek' },
    { selected: '', defaultId: 'model-b', provider: 'openai' },
    { selected: '', defaultId: '', provider: '' },
    { selected: 'missing-model', defaultId: 'model-b', provider: '' },
    { selected: '', defaultId: 'missing-model', provider: '' },
  ])('uses the effective LLM model vendor: $selected / $defaultId', ({ selected, defaultId, provider }) => {
    const wrapper = render('llm', data({ kind: 'llm', llmConfig: { modelInstanceId: selected } }), '', {
      defaultModelInstanceId: defaultId, modelOptions,
    })
    try {
      const vendor = wrapper.find('.node-icon .model-provider-icon')
      expect(vendor.exists()).toBe(Boolean(provider))
      if (provider) {
        expect(vendor.find('img').attributes('src')).toContain(`/${provider}.png`)
      } else {
        expect(wrapper.find('.node-icon svg').exists()).toBe(true)
      }
    } finally { wrapper.unmount() }
  })

  it('updates a model icon when the catalog arrives and removes it when the default is cleared', async () => {
    const nodeData = data({ kind: 'llm' })
    const wrapper = render('llm', nodeData, '', { defaultModelInstanceId: 'model-a' })
    try {
      expect(wrapper.find('.node-icon .model-provider-icon').exists()).toBe(false)
      await wrapper.setProps({ model: studioNodeCardModel('llm', 'n1', nodeData, {
        defaultModelInstanceId: 'model-a', modelOptions,
      }) })
      expect(wrapper.find('.node-icon img').attributes('src')).toContain('/deepseek.png')
      await wrapper.setProps({ model: studioNodeCardModel('llm', 'n1', nodeData, {
        defaultModelInstanceId: '', modelOptions,
      }) })
      expect(wrapper.find('.node-icon .model-provider-icon').exists()).toBe(false)
      expect(wrapper.find('.node-icon svg').exists()).toBe(true)
    } finally { wrapper.unmount() }
  })

  it('keeps other node kinds on their own icons even when a default model exists', () => {
    const wrapper = render('tool', data(), '', { defaultModelInstanceId: 'model-a', modelOptions })
    try {
      expect(wrapper.find('.node-icon .model-provider-icon').exists()).toBe(false)
    } finally { wrapper.unmount() }
  })

  it('renders every canvas node kind with a label and kind class', () => {
    const kinds: CanvasNodeKind[] = [
      'start', 'end', 'userInput', 'interaction', 'pageAction', 'llm', 'tool', 'knowledge', 'condition',
      'variable', 'template', 'parameter', 'http', 'answer', 'code', 'classifier', 'aggregate', 'approval',
      'loop', 'parallel', 'listOperator', 'subWorkflow', 'knowledgeWrite', 'documentExtract', 'mcp', 'skill',
      'fileInput', 'fileOutput',
    ]
    for (const kind of kinds) {
      const model = studioNodeCardModel(kind, 'n1', data({ kind }), {})
      expect(model.kindClass, kind).toMatch(/-node$/)
      expect(render(kind, data({ kind })).find('.node-label').text(), kind).not.toBe('')
    }
  })

  it('shows business-method names in the product vocabulary', () => {
    const wrapper = render('tool', data({ toolConfig: { ref: 'erpStockPage' } as CanvasNode['data']['toolConfig'] }))
    expect(wrapper.find('.node-kind').text()).toBe('业务方法')
    expect(wrapper.find('.node-label').text()).toBe('查库存')
    expect(wrapper.find('.node-desc').text()).toBe('erpStockPage')
    expect(wrapper.find('.node-state').text()).toBe('yudao-erp')
  })

  it('branch nodes expose one source handle per route instead of a plain output', () => {
    const wrapper = render('approval', data({ kind: 'approval' }))
    const sources = wrapper.findAll('.handle-stub[data-type="source"]')
    expect(sources.map((handle) => handle.attributes('data-id'))).toEqual(['approved', 'rejected'])

    const timeoutApproval = render('approval', data({
      kind: 'approval',
      approvalConfig: {
        title: '超时路由审批',
        prompt: '请确认',

        timeoutSeconds: 1800,
        onTimeout: 'route_timeout',
      },
    }))
    expect(
      timeoutApproval.findAll('.handle-stub[data-type="source"]').map((handle) => handle.attributes('data-id')),
    ).toEqual(['approved', 'rejected', 'timeout'])

    const confirmIx = render('interaction', data({
      kind: 'interaction',
      interactionConfig: {
        interactionType: 'CONFIRM_ACTION',
        title: '确认执行',
        component: 'CONFIRM',
        outputAlias: 'confirm_out',
        fields: [],
      },
    }))
    expect(
      confirmIx.findAll('.handle-stub[data-type="source"]').map((handle) => handle.attributes('data-id')),
    ).toEqual(['confirm', 'reject'])

    const choiceIx = render('interaction', data({
      kind: 'interaction',
      interactionConfig: {
        interactionType: 'USER_CHOICE',
        title: '选择路径',
        component: 'CHOICE',
        outputAlias: 'choice_out',
        fields: [],
        options: [
          { value: 'fast', label: '快速处理' },
          { value: 'manual', label: '人工复核', route: 'review_route' },
        ],
      },
    }))
    expect(
      choiceIx.findAll('.handle-stub[data-type="source"]').map((handle) => handle.attributes('data-id')),
    ).toEqual(['fast', 'review_route'])

    const multiChoiceIx = render('interaction', data({
      kind: 'interaction',
      interactionConfig: {
        interactionType: 'USER_CHOICE',
        title: '多选标签',
        component: 'MULTI_SELECT',
        outputAlias: 'multi_out',
        fields: [],
        options: [{ value: 'a', label: 'A' }],
      },
    }))
    expect(
      multiChoiceIx.findAll('.handle-stub[data-type="source"]').map((handle) => handle.attributes('data-id')),
    ).toEqual([undefined])

    const presentIx = render('interaction', data({
      kind: 'interaction',
      interactionConfig: {
        interactionType: 'PRESENT_OUTPUT',
        title: '展示卡片',
        component: 'DETAIL',
        outputAlias: 'present_out',
        fields: [],
      },
    }))
    expect(
      presentIx.findAll('.handle-stub[data-type="source"]').map((handle) => handle.attributes('data-id')),
    ).toEqual([undefined])
  })

  it('emits open-trace from the run badge only when a run label exists', async () => {
    expect(render('llm', data({ kind: 'llm' })).find('.node-runtime').exists()).toBe(false)
    const wrapper = render('llm', data({ kind: 'llm' }), '成功 · 120ms')
    await wrapper.find('.node-runtime').trigger('click')
    expect(wrapper.emitted('open-trace')).toHaveLength(1)
  })

  it('surfaces structured LLM state, intermediate ANSWER state, multi-op VARIABLE state, and loop body badge', () => {
    const llm = render('llm', data({
      kind: 'llm',
      llmConfig: {
        outputFormat: 'json',
        structuredOutput: true,
        outputSchema: [{ name: 'risk', type: 'string', required: true }, { name: 'score', type: 'number', required: false }],
        contextVariables: ['nodeOutput.kb'],
        visionEnabled: true,
        visionInputs: ['params.photo'],
      },
    }), '', { loopOwners: { n1: '批量审核' } })
    expect(llm.find('.node-state').text()).toBe('JSON · 2字段')
    expect(llm.find('.node-desc').text()).toContain('上下文 1')
    expect(llm.find('.node-desc').text()).toContain('视觉')
    expect(llm.find('.node-group-badge').text()).toBe('循环体 · 批量审核')

    const midAnswer = render('answer', data({
      kind: 'answer',
      answerConfig: { template: '处理中...', continueAfterAnswer: true },
    }))
    expect(midAnswer.find('.node-state').text()).toBe('中间回复')
    expect(midAnswer.find('.node-port-row').text()).toContain('输出后继续')

    const multiVar = render('variable', data({
      kind: 'variable',
      variableOperations: [
        { target: 'tags', operator: 'append', value: 'vip' },
        { target: 'count', operator: 'increment', value: 1 },
      ],
    }))
    expect(multiVar.find('.node-state').text()).toBe('多操作')
    expect(multiVar.find('.node-desc').text()).toBe('2 条变量操作')
  })

  it('exposes Fail Branch __error__ handle, hover quick actions, badges, and + quick-add on executable nodes', async () => {
    const wrapper = mount(StudioNodeCard, {
      props: {
        model: studioNodeCardModel('http', 'http_1', data({ kind: 'http', label: '查物流' }), {}),
        canDebug: true,
        runLabel: '成功 · 180ms',
        tokenCost: 420,
        isPinned: true,
        diagnosticLevel: 'error',
        diagnosticCount: 2,
        diagnosticTooltip: '缺少 URL；缺少凭据',
        hasErrorEdge: true,
      },
      global: { stubs: { Handle: HandleStub, 'el-icon': { template: '<span><slot /></span>' } } },
    })

    const errorHandle = wrapper.find('.handle-stub[data-id="__error__"]')
    expect(errorHandle.exists()).toBe(true)
    expect(wrapper.find('.node-diagnostic-badge.is-error').text()).toBe('2')
    expect(wrapper.find('.node-pin-badge').text()).toBe('Mock')
    expect(wrapper.find('.runtime-tokens').text()).toBe('420 tok')

    await wrapper.get('button[aria-label="添加下一个节点"]').trigger('click')
    await wrapper.get('button[aria-label="添加失败分支节点"]').trigger('click')
    expect(wrapper.emitted('quick-add')).toEqual([[], ['__error__']])

    await wrapper.get('button[aria-label="单步试跑"]').trigger('click')
    await wrapper.get('button[aria-label="复制节点"]').trigger('click')
    await wrapper.get('button[aria-label="管理 Pin 输出"]').trigger('click')
    await wrapper.get('button[aria-label="高亮上下游链路"]').trigger('click')
    await wrapper.get('button[aria-label="删除节点"]').trigger('click')
    expect(wrapper.emitted('quick-test')).toHaveLength(1)
    expect(wrapper.emitted('quick-copy')).toHaveLength(1)
    expect(wrapper.emitted('quick-pin')).toHaveLength(1)
    expect(wrapper.emitted('toggle-rel-highlight')).toHaveLength(1)
    expect(wrapper.emitted('quick-delete')).toHaveLength(1)
    wrapper.unmount()
  })

  it('keeps debug entitlement independent of editing rights', async () => {
    const wrapper = mount(StudioNodeCard, {
      props: {
        model: studioNodeCardModel('llm', 'llm_1', data({ kind: 'llm', label: '总结' }), {}),
        readOnly: true,
        canDebug: true,
      },
      global: { stubs: { Handle: HandleStub, 'el-icon': { template: '<span><slot /></span>' } } },
    })
    expect(wrapper.find('button[aria-label="添加下一个节点"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="复制节点"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="删除节点"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="单步试跑"]').exists()).toBe(true)
    await wrapper.setProps({ readOnly: false, canDebug: false })
    expect(wrapper.find('button[aria-label="单步试跑"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="复制节点"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
