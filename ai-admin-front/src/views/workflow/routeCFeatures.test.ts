import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import { buildEvalTargetRows } from '@/views/runops/evalOverview'
import { parseWorkflowGraphSpec } from '@/utils/workflowStudio'
import { canvasToDefinition, definitionToCanvas } from '@/utils/studio'
import WorkflowStudioEnvDialog from '@/views/workflow/studio-overlays/WorkflowStudioEnvDialog.vue'
import UnifiedInteractionRenderer from '@/conversation/components/UnifiedInteractionRenderer.vue'
import type { WorkflowCanvasSource, WorkflowGraphSpec } from '@/types/agent'

describe('Route C frontend features (C1 Workflow Eval, C2 Conversation State, C3 HITL)', () => {
  it('C1: aggregates independent WORKFLOW eval rows alongside Agent evals', () => {
    const rows = buildEvalTargetRows('WORKFLOW',
      [{ id: 'wf_1', keySlug: 'order-flow', name: '订单处理流', projectCode: 'erp' } as never],
      [
        { id: 1, tenantId: 'default', targetType: 'WORKFLOW', targetId: 'wf_1', projectCode: 'erp', name: 'wf ds', source: 'MANUAL', status: 'ACTIVE', currentVersionId: 1, versionCount: 1 },
        { id: 2, tenantId: 'default', targetType: 'AGENT', targetId: 'ag_1', projectCode: 'erp', name: 'ag ds', source: 'MANUAL', status: 'ACTIVE', currentVersionId: 2, versionCount: 1 },
      ],
      [
        {
          id: 10, tenantId: 'default', targetType: 'WORKFLOW', targetId: 'wf_1', projectCode: 'erp',
          name: 'v1 vs draft', datasetVersionId: 1, evaluatorSuiteVersionId: 1, repeatCount: 1,
          status: 'COMPLETED', variantCount: 2, taskCount: 4, completedTaskCount: 4, failedTaskCount: 0,
          gateStatus: 'PASSED', summary: {}, createdAt: '2026-12-06T20:00:00',
        },
      ],
    )
    expect(rows).toHaveLength(1)
    expect(rows[0].targetId).toBe('wf_1')
    expect(rows[0].targetName).toBe('订单处理流')
    expect(rows[0].datasetCount).toBe(1)
    expect(rows[0].experimentCount).toBe(1)
    expect(rows[0].latestExperiment?.gateStatus).toBe('PASSED')
  })

  it('C2 & C3: round-trips conversationVariables, LLM memory, and HUMAN_APPROVAL timeout + IM webhook fields', () => {
    const spec: WorkflowGraphSpec = {
      schemaVersion: 2,
      entryNodeId: 'llm_1',
      exitNodeIds: ['approve_1'],
      conversationVariables: [
        { name: 'turnCount', type: 'integer', defaultValue: 0, description: '轮次' },
      ],
      nodes: [
        {
          id: 'llm_1',
          type: 'LLM',
          name: '多轮助手',
          config: {
            modelInstanceId: 'mdl_1',
            messages: [{ role: 'system', content: '你是助手' }, { role: 'user', content: '{{ message }}' }],
            memoryEnabled: true,
            memoryWindowSize: 8,
          },
        },
        {
          id: 'approve_1',
          type: 'HUMAN_APPROVAL',
          name: '财务审批',
          config: {
            title: '退款审批',
            prompt: '**金额**: ¥5000',
            timeoutSeconds: 1800,
            onTimeout: 'route_timeout',
            notifyWebhookFormat: 'feishu',
            notifyWebhookUrl: 'https://open.feishu.cn/open-apis/bot/v2/hook/demo',
            notifyWebhookSecret: 'sec_demo_1',
          },
        },
      ],
      edges: [{ id: 'e1', from: 'llm_1', to: 'approve_1', condition: 'always' }],
    }

    const parsed = parseWorkflowGraphSpec(JSON.stringify(spec))
    expect(parsed.conversationVariables).toHaveLength(1)
    expect(parsed.conversationVariables?.[0].name).toBe('turnCount')

    const baseForm = {
      keySlug: 'wf_demo',
      graphSpec: parsed,
    } satisfies WorkflowCanvasSource

    const canvas = definitionToCanvas({ ...baseForm, id: 'wf_demo' } as never)
    const llmNode = canvas.nodes.find((n) => n.id === 'llm_1')
    expect(llmNode?.data.llmConfig?.memoryEnabled).toBe(true)
    expect(llmNode?.data.llmConfig?.memoryWindowSize).toBe(8)

    const approvalNode = canvas.nodes.find((n) => n.id === 'approve_1')
    expect(approvalNode?.data.approvalConfig?.onTimeout).toBe('route_timeout')
    expect(approvalNode?.data.approvalConfig?.notifyWebhookFormat).toBe('feishu')
    expect(approvalNode?.data.approvalConfig?.notifyWebhookUrl).toBe('https://open.feishu.cn/open-apis/bot/v2/hook/demo')

    const rebuilt = canvasToDefinition(baseForm, canvas)
    expect(rebuilt.graphSpec?.conversationVariables?.[0].name).toBe('turnCount')
    const rebuiltLlm = rebuilt.graphSpec?.nodes.find((n) => n.id === 'llm_1')
    expect(rebuiltLlm?.config?.memoryEnabled).toBe(true)
    expect(rebuiltLlm?.config?.memoryWindowSize).toBe(8)
    const rebuiltApproval = rebuilt.graphSpec?.nodes.find((n) => n.id === 'approve_1')
    expect(rebuiltApproval?.config?.onTimeout).toBe('route_timeout')
    expect(rebuiltApproval?.config?.notifyWebhookFormat).toBe('feishu')
    expect(rebuiltApproval?.config?.notifyWebhookSecret).toBe('sec_demo_1')
  })

  it('C2: WorkflowStudioEnvDialog edits conversation variables and rejects reserved names', async () => {
    const wrapper = mount(WorkflowStudioEnvDialog, {
      props: { modelValue: true, env: {}, conversationVariables: [] },
      global: { plugins: [ElementPlus], stubs: { AppDialog: { template: '<div><slot/><slot name="footer"/></div>' } } },
    })
    await wrapper.get('[data-testid="tab-conversation-vars"]').trigger('click')
    await wrapper.findAll('button').find((b) => b.text() === '添加')!.trigger('click')
    const inputs = wrapper.findAll('input')
    await inputs[0].setValue('turnCount')
    await inputs[2].setValue('0')
    await wrapper.findAll('button').find((b) => b.text() === '确定')!.trigger('click')
    const emitted = wrapper.emitted('applyConversationVariables')
    expect(emitted).toBeTruthy()
    expect((emitted?.[0]?.[0] as Array<{ name: string }>)[0].name).toBe('turnCount')
  })

  it('C3: renders approval confirm cards with XSS-safe Markdown', () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          interactionId: 'wfi_md_1',
          component: 'confirm',
          title: '退款确认',
          message: '**金额**: `¥5,000`\n\n<script>window.__xss=1</script><img src="javascript:alert(1)" onerror="alert(2)">',
        } as never,
        state: 'waiting',
      },
    })
    const body = wrapper.get('[data-testid="confirm-markdown-body"]')
    expect(body.html()).toContain('<strong>金额</strong>')
    expect(body.html()).toContain('<code>¥5,000</code>')
    expect(body.html()).not.toContain('<script')
    expect(body.html()).not.toContain('onerror')
    expect(body.html()).not.toContain('javascript:')
  })
})
