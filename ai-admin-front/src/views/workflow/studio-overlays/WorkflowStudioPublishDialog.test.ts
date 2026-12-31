import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import WorkflowStudioPublishDialog from './WorkflowStudioPublishDialog.vue'
import type { WorkflowReleaseValidationItem } from '@/types/workflow'

const listWorkflowVersions = vi.hoisted(() => vi.fn())
vi.mock('@/api/workflow', () => ({ listWorkflowVersions }))

describe('WorkflowStudioPublishDialog release evidence', () => {
  let wrapper: VueWrapper | undefined
  afterEach(() => wrapper?.unmount())

  const mountDialog = (errors: WorkflowReleaseValidationItem[] = []) => {
    wrapper = mount(WorkflowStudioPublishDialog, {
      props: {
        open: true, publishing: false, releaseChecking: false, releaseValidationReady: true,
        releaseErrors: errors,
        releaseWarnings: [{ code: 'GRAPH_ANSWER_PATH_MISSING', level: 'WARN',
          nodeId: 'userInput_1790961255263',
          message: 'No reachable ANSWER node; workflow may finish without a canonical user answer' }],
        publishWarnings: ['本次为全量发布，会替换该 Workflow 的历史 ACTIVE 全量版本。'],
        form: { version: 'v1.0.0', note: '保留完整发布证据' },
        beforeClose: (done: () => void) => done(),
        releaseValidationKey: item => `${item.code}:${item.nodeId ?? ''}`,
      },
      global: { plugins: [ElementPlus], stubs: { AppDialog: {
        props: ['modelValue', 'title'],
        template: '<section v-if="modelValue" role="dialog" :aria-label="title"><slot /><slot name="footer" /></section>',
      } } },
    })
    return wrapper
  }

  it('keeps code, node and message separate for responsive wrapping without dropping evidence', () => {
    const dialog = mountDialog([{ code: 'HTTP_API_SOURCE_CHANGED', level: 'ERROR',
      nodeId: 'tool_1790958728276', message: '来源契约已变化，请回到 API 详情处理后重新校验。' }])
    const rows = dialog.findAll('.check-item')
    expect(rows).toHaveLength(2)
    expect(rows.map(row => row.find('.check-code').text())).toEqual(['HTTP_API_SOURCE_CHANGED', 'GRAPH_ANSWER_PATH_MISSING'])
    expect(rows.map(row => row.find('.check-node').text())).toEqual(['tool_1790958728276', 'userInput_1790961255263'])
    expect(rows.map(row => row.find('.check-message').text())).toEqual([
      '来源契约已变化，请回到 API 详情处理后重新校验。',
      'No reachable ANSWER node; workflow may finish without a canonical user answer',
    ])
    expect(dialog.text()).toContain('1 个阻断项 / 1 个提醒项')
  })

  it('emits focus-node when clicking an error or warning node badge', async () => {
    const dialog = mountDialog([{ code: 'NODE_CONFIG_INVALID', level: 'ERROR',
      nodeId: 'llm_1', message: '缺少提示词' }])
    const nodeButtons = dialog.findAll('button.check-node')
    expect(nodeButtons).toHaveLength(2)
    await nodeButtons[0].trigger('click')
    await nodeButtons[1].trigger('click')
    expect(dialog.emitted('focus-node')).toEqual([['llm_1'], ['userInput_1790961255263']])
  })

  it('preserves the existing error, checking and pending publication gates', async () => {
    const dialog = mountDialog([{ code: 'HTTP_API_SOURCE_CHANGED', level: 'ERROR', message: '来源变化' }])
    const publish = () => dialog.findAll('button').find(button => button.text() === '确认发布')!
    expect(publish().attributes('disabled')).toBeDefined()
    await dialog.setProps({ releaseErrors: [], releaseChecking: true })
    expect(publish().attributes('disabled')).toBeDefined()
    await dialog.setProps({ releaseChecking: false })
    expect(publish().attributes('disabled')).toBeUndefined()
    await publish().trigger('click')
    expect(dialog.emitted('publish')).toHaveLength(1)
    await dialog.setProps({ publishing: true })
    expect(publish().attributes('disabled')).toBeDefined()
    expect(dialog.findAll('button').find(button => button.text() === '取消')!.attributes('disabled')).toBeDefined()
  })

  it('keeps publication manual and disabled for an untested, changed or stale approval rehearsal', async () => {
    const dialog = mountDialog()
    const review = {
      kind: 'FLOW_NEW' as const, evidenceId: 'ev', sourceRevision: 'r1', revision: 'r2', edited: true,
      rehearsal: { approvalIds: ['approval'], tools: [] },
      evaluation: { state: 'NOT_EVALUATED', passed: false, message: '尚未演练' },
    }
    const button = (label: string) => dialog.findAll('button').find(b => b.text() === label)!
    await dialog.setProps({ improvementReview: review, canEvaluateReview: true })
    expect(button('确认发布').attributes('disabled')).toBeDefined()
    await button('进入审批演练').trigger('click')
    expect(dialog.emitted('evaluate-review')).toHaveLength(1)
    await dialog.setProps({ improvementReview: { ...review,
      evaluation: { state: 'PASSED', passed: true, message: '已核对', experimentId: 25 } } })
    expect(button('查看审批演练 #25')).toBeTruthy()
    expect(button('确认发布').attributes('disabled')).toBeUndefined()
    expect(dialog.emitted('publish')).toBeUndefined()
    await dialog.setProps({ dirtyReview: true })
    expect(button('确认发布').attributes('disabled')).toBeDefined()
    await dialog.setProps({ dirtyReview: false, reviewStatus: '核对失效' })
    expect(button('确认发布').attributes('disabled')).toBeDefined()
    await button('重新核对').trigger('click')
    expect(dialog.emitted('refresh-review')).toHaveLength(1)
    await dialog.setProps({ reviewStatus: '', canEvaluateReview: false })
    expect(button('查看审批演练 #25')).toBeUndefined()
  })

  it('counts a conversation default change once and names the changed graph field', async () => {
    const graph = (value: string) => JSON.stringify({
      schemaVersion: 2, entryNodeId: 'reply', exitNodeIds: ['reply'], edges: [],
      nodes: [{ id: 'reply', type: 'ANSWER', config: { template: '{{ conversation.topic }}' } }],
      conversationVariables: [{ name: 'topic', type: 'string', defaultValue: value }],
    })
    const active = graph('original-default')
    listWorkflowVersions.mockResolvedValueOnce({ data: [
      { id: 3, status: 'ACTIVE', workflowId: 'wf', version: '3', graphSpecSnapshotJson: active },
    ] })
    const dialog = mountDialog()
    await dialog.setProps({ workflowId: 'wf', draftGraphSpecJson: graph('updated-default') })
    await flushPromises()
    const panel = dialog.get('.publish-diff-panel')
    expect(panel.get('.release-check-head .el-tag').text()).toBe('1 处变更')
    expect(panel.get('.release-check-head').text()).toContain('1 项图级配置')
    expect(panel.get('.check-item').text()).toContain('会话变量')
    expect(panel.text()).not.toContain('updated-default')
    expect(panel.find('button.check-node').exists()).toBe(false)

    await dialog.setProps({ draftGraphSpecJson: JSON.stringify({
      ...JSON.parse(graph('updated-default')),
      inputSchema: { type: 'object', properties: {} },
      stateSchema: { reducers: { items: 'append' } },
    }) })
    expect(panel.get('.release-check-head .el-tag').text()).toBe('3 处变更')
    expect(panel.get('.release-check-head').text()).toContain('3 项图级配置')
    expect(panel.findAll('.check-item').map(row => row.get(':scope > span:last-child').text()))
      .toEqual(['会话变量', '输入结构', '状态结构'])

    await dialog.setProps({ draftGraphSpecJson: active })
    expect(panel.get('.release-check-head .el-tag').text()).toBe('无变更')
    expect(panel.find('.check-item').exists()).toBe(false)
  })

  it('shows structural diff summary and emits focus-node when clicking added/modified diff nodes', async () => {
    const active = JSON.stringify({
      schemaVersion: 2,
      entryNodeId: 'a',
      exitNodeIds: ['a'],
      nodes: [{ id: 'a', type: 'LLM', name: '分析', config: { systemPrompt: 'old' } }],
      edges: [],
    })
    const draft = JSON.stringify({
      schemaVersion: 2,
      entryNodeId: 'b',
      exitNodeIds: ['b'],
      nodes: [
        { id: 'a', type: 'LLM', name: '分析', config: { systemPrompt: 'new' } },
        { id: 'b', type: 'ANSWER', name: '答复', config: { template: '{{ lastOutput }}' } },
      ],
      edges: [{ from: 'a', to: 'b', condition: 'always' }],
    })
    let resolveOld!: (value: unknown) => void
    listWorkflowVersions.mockReturnValueOnce(new Promise(resolve => { resolveOld = resolve }))
      .mockResolvedValueOnce({ data: [{ status: 'ACTIVE', workflowId: 'wf', version: 'v1.0.0', graphSpecSnapshotJson: active }] })
    wrapper = mount(WorkflowStudioPublishDialog, {
      props: {
        open: true, publishing: false, releaseChecking: false, releaseValidationReady: true,
        releaseErrors: [], releaseWarnings: [], publishWarnings: [],
        workflowId: 'wf', draftGraphSpecJson: draft,
        form: { version: 'v1.1.0', note: '新增回复节点' },
        beforeClose: (done: () => void) => done(),
        releaseValidationKey: item => `${item.code}:${item.nodeId ?? ''}`,
      },
      global: { plugins: [ElementPlus], stubs: { AppDialog: {
        props: ['modelValue', 'title'],
        template: '<section v-if="modelValue" role="dialog" :aria-label="title"><slot /><slot name="footer" /></section>',
      } } },
    })
    await wrapper.setProps({ open: false })
    await wrapper.setProps({ open: true })
    await flushPromises()
    resolveOld({ data: [{ status: 'ACTIVE', workflowId: 'wf', version: 'stale', graphSpecSnapshotJson: draft }] })
    await flushPromises()
    expect(wrapper.text()).toContain('入口变更 a → b')
    expect(wrapper.text()).toContain('出口变更 a → b')
    expect(wrapper.text()).toContain('结构变更摘要（较当前线上 v1.0.0）')
    expect(wrapper.text()).toContain('新增节点 1')
    expect(wrapper.text()).toContain('修改节点 1')

    const diffNodeButtons = wrapper.findAll('.publish-diff-panel button.check-node')
    expect(diffNodeButtons.map((b) => b.text())).toEqual(['b', 'a'])
    await diffNodeButtons[0].trigger('click')
    await diffNodeButtons[1].trigger('click')
    expect(wrapper.emitted('focus-node')).toEqual([['b'], ['a']])
  })
})
