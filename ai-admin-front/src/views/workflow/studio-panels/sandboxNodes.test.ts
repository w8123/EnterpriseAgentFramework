import { describe, expect, it } from 'vitest'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasNode, CanvasNodeData } from '@/types/studio'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'

function node(kind: 'skill' | 'code'): CanvasNode {
  return { id: 'report', type: kind, position: { x: 0, y: 0 }, data: createDefaultNodeData(kind, kind) } as CanvasNode
}

describe('Workflow 沙箱配置', () => {
  for (const mode of ['AI', 'SCRIPT'] as const) {
    it(`保留 ${mode} 配置和版本，丢弃服务端审批快照`, () => {
      const n = node('skill')
      const config = { skillId: 7, skillVersionId: 14, mode, scriptPath: mode === 'AI' ? '' : 'scripts/report.py',
        inputs: { csv: '{{params.sales}}' }, environmentId: 'office', prompt: '汇总销售', modelInstanceId: '9', maxIterations: 3 }
      n.data.skillConfig = config
      const graph = canvasNodeToGraphNode(n, {} satisfies WorkflowCanvasSource)
      expect(graph.type).toBe('SKILL')
      expect(graph.config).toMatchObject(config)
      n.data = graphConfigToNodeData('skill', 'report', {
        ...graph.config, skillSnapshot: { publisher: 'forged', scriptApproved: true },
      }, {} as never)
      expect(n.data.skillConfig).toMatchObject(config)
      expect(canvasNodeToGraphNode(n, {} satisfies WorkflowCanvasSource).config).not.toHaveProperty('skillSnapshot')
    })
  }
  it.each(['7f095451-67d4-4d16-a2f9-d52a8765a7d3', 'Custom_Model-v2', '0009', '0', '90071992547409931234'])(
    'Skill 模型标识 %s 在重开和复制时保持原文，版本仍为数字',
    (modelInstanceId) => {
      const config = { skillId: 7, skillVersionId: 14, mode: 'AI', modelInstanceId }
      const data: CanvasNodeData = graphConfigToNodeData('skill', 'report', config, {})
      expect(data.skillConfig).toMatchObject(config)
      const copy = { ...node('skill'), id: 'copy', data }
      const saved = canvasNodeToGraphNode(copy, { modelInstanceId: 'workflow-default' } satisfies WorkflowCanvasSource)
      expect(saved.config).toMatchObject(config)
    },
  )
  it('无模型覆盖时不固化默认模型，非法 Skill 和版本号不成为有效绑定', () => {
    const data: CanvasNodeData = graphConfigToNodeData('skill', 'report', {
      skillId: -1, skillVersionId: 1.5, mode: 'AI', modelInstanceId: '  ',
    }, { modelInstanceId: 'workflow-default' })
    expect(data.skillConfig).toMatchObject({ skillId: 0, skillVersionId: 0 })
    expect(data.skillConfig).not.toHaveProperty('modelInstanceId')
    const saved = canvasNodeToGraphNode({ ...node('skill'), data }, { modelInstanceId: 'workflow-default' } satisfies WorkflowCanvasSource)
    expect(saved.config).not.toHaveProperty('modelInstanceId')
  })
  it('委派分析往返保留目标和执行器，不把原有脚本转交到新任务', () => {
    const n = node('code')
    const task = { executionMode: 'MANAGED', executorProvider: 'OPENCODE', objective: '检查依赖' }
    Object.assign(n.data.codeConfig!, task, { code: 'oldCode', environmentId: 'old' })
    const graph = canvasNodeToGraphNode(n, {} satisfies WorkflowCanvasSource)
    expect(graph.config).toMatchObject(task)
    expect(graph.config).not.toHaveProperty('code')
    expect(graph.config).not.toHaveProperty('environmentId')
    const data: CanvasNodeData = graphConfigToNodeData('code', 'report', graph.config!, {} as never)
    expect(data.codeConfig).toMatchObject(task)
  })
  it('代码节点仅在明确选择后使用独立沙箱', () => {
    const n = node('code')
    expect(canvasNodeToGraphNode(n, {} satisfies WorkflowCanvasSource).config?.executionMode).toBe('LIGHT')
    Object.assign(n.data.codeConfig!, { executionMode: 'SANDBOX', environmentId: 'office' })
    const graph = canvasNodeToGraphNode(n, {} satisfies WorkflowCanvasSource)
    const data: CanvasNodeData = graphConfigToNodeData('code', 'report', graph.config!, {} as never)
    expect(data.codeConfig).toMatchObject({ executionMode: 'SANDBOX', environmentId: 'office' })
  })
})
