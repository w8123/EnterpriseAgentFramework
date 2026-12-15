import { describe, expect, it } from 'vitest'
import type { AgentForm } from '@/types/agent'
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
        inputs: { csv: '{{params.sales}}' }, environmentId: 'office', prompt: '汇总销售', modelInstanceId: 9, maxIterations: 3 }
      n.data.skillConfig = config
      const graph = canvasNodeToGraphNode(n, {} as AgentForm)
      expect(graph.type).toBe('SKILL')
      expect(graph.config).toMatchObject(config)
      n.data = graphConfigToNodeData('skill', 'report', {
        ...graph.config, skillSnapshot: { publisher: 'forged', scriptApproved: true },
      }, {} as never)
      expect(n.data.skillConfig).toMatchObject(config)
      expect(canvasNodeToGraphNode(n, {} as AgentForm).config).not.toHaveProperty('skillSnapshot')
    })
  }
  it('委派分析往返保留目标和执行器，不把原有脚本转交到新任务', () => {
    const n = node('code')
    const task = { executionMode: 'MANAGED', executorProvider: 'OPENCODE', objective: '检查依赖' }
    Object.assign(n.data.codeConfig!, task, { code: 'oldCode', environmentId: 'old' })
    const graph = canvasNodeToGraphNode(n, {} as AgentForm)
    expect(graph.config).toMatchObject(task)
    expect(graph.config).not.toHaveProperty('code')
    expect(graph.config).not.toHaveProperty('environmentId')
    const data: CanvasNodeData = graphConfigToNodeData('code', 'report', graph.config!, {} as never)
    expect(data.codeConfig).toMatchObject(task)
  })
  it('代码节点仅在明确选择后使用独立沙箱', () => {
    const n = node('code')
    expect(canvasNodeToGraphNode(n, {} as AgentForm).config?.executionMode).toBe('LIGHT')
    Object.assign(n.data.codeConfig!, { executionMode: 'SANDBOX', environmentId: 'office' })
    const graph = canvasNodeToGraphNode(n, {} as AgentForm)
    const data: CanvasNodeData = graphConfigToNodeData('code', 'report', graph.config!, {} as never)
    expect(data.codeConfig).toMatchObject({ executionMode: 'SANDBOX', environmentId: 'office' })
  })
})
