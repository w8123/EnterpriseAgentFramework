import { describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import type { CanvasNode } from '@/types/studio'
import { suggestWorkflowRiskLevel, workflowToolDescription, useWorkflowEmployeeAiExposure } from './useWorkflowEmployeeAiExposure'

const api = vi.hoisted(() => ({
  listMcpPublications: vi.fn(), getMcpPublication: vi.fn(), addMcpPublicationItem: vi.fn(),
  precheckMcpPublication: vi.fn(), publishMcpPublication: vi.fn(),
}))
vi.mock('@/api/mcp', () => api)
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }))

const node = (kind: string, data: Record<string, unknown> = {}) => ({ id: kind, data: { kind, ...data } }) as unknown as CanvasNode

describe('employee AI exposure', () => {
  it('never publishes a disabled or changed item, an irreversible bundle, or a stale session', async () => {
    const scope = effectScope()
    const sessionId = ref('a')
    const publication = { id: 7, name: 'Team', state: 'DRAFT' }
    api.listMcpPublications.mockResolvedValue({ data: { items: [publication] } })
    const exposure = scope.run(() => useWorkflowEmployeeAiExposure({
      workflowId: ref('wf'), sessionId, workflowName: () => 'Workflow', workflowDescription: () => '',
      nodes: ref([]), publishDialogOpen: ref(true),
    }))!
    await flushPromises()
    exposure.form.enabled = true
    exposure.form.description = 'read'
    const item = { sourceKind: 'WORKFLOW', sourceRef: 'wf', enabled: true, riskLevelOverride: 'READ', descriptionOverride: 'read' }
    for (const patch of [{ enabled: false }, { riskLevelOverride: 'WRITE' }, { descriptionOverride: 'changed' }]) {
      api.getMcpPublication.mockResolvedValueOnce({ data: { publication, items: [{ ...item, ...patch }] } })
      await exposure.exposeAfterPublish('wf')
    }
    expect(api.precheckMcpPublication).not.toHaveBeenCalled()
    api.getMcpPublication.mockResolvedValue({ data: { publication, items: [item] } })
    api.precheckMcpPublication.mockResolvedValueOnce({ data: { ok: true, irreversibleToolCount: 1 } })
      .mockResolvedValue({ data: { ok: true, irreversibleToolCount: 0 } })
    await exposure.exposeAfterPublish('wf')
    expect(api.publishMcpPublication).not.toHaveBeenCalled()
    await exposure.exposeAfterPublish('wf')
    expect(api.publishMcpPublication).toHaveBeenCalledExactlyOnceWith(7)
    const pending = exposure.exposeAfterPublish('wf')
    sessionId.value = 'b'
    await pending
    expect(exposure.form.enabled).toBe(false)
    expect(api.publishMcpPublication).toHaveBeenCalledTimes(1)
    expect(api.addMcpPublicationItem).not.toHaveBeenCalled()
    scope.stop()
  })

  it('suggests WRITE whenever a node can change a business system', () => {
    expect(suggestWorkflowRiskLevel([node('llm'), node('code'), node('listOperator')])).toBe('READ')
    expect(suggestWorkflowRiskLevel([node('llm'), node('tool')])).toBe('WRITE')
    expect(suggestWorkflowRiskLevel([node('knowledgeWrite')])).toBe('WRITE')
    expect(suggestWorkflowRiskLevel([node('tool'), node('pageAction')])).toBe('PAGE_ACTION')
  })

  it('describes the tool from the workflow and its start form', () => {
    const text = workflowToolDescription('建客户', '在 ERP 新建客户', [
      node('userInput', { userInputConfig: { outputAlias: 'params', fields: [
        { name: 'name', type: 'string', required: true, description: '客户名称' },
      ] } }),
    ])
    expect(text).toBe('在 ERP 新建客户\n参数：name，客户名称，必填')
  })
})
