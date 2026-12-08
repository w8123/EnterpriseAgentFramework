import { describe, expect, it } from 'vitest'
import type { CanvasNode } from '@/types/studio'
import { formatHandoffSelectedNodes, formatHandoffValidationIssues } from './workflowStudioHandoffContext'

function node(
  id: string,
  kind: CanvasNode['data']['kind'],
  label: string,
  selected = false,
): CanvasNode & { selected?: boolean } {
  return {
    id,
    type: kind,
    position: { x: 0, y: 0 },
    selected,
    data: { configVersion: 2, kind, label },
  }
}

describe('workflowStudioHandoffContext', () => {
  it('formats single, multi-selected, and empty node selections cleanly', () => {
    const nodes = [
      node('score_py', 'code', 'Python A/B/C 线索评级'),
      node('branch_1', 'condition', 'A级大客户分流', true),
    ]
    expect(formatHandoffSelectedNodes([], null)).toBe('无（面向整个 Workflow）')
    expect(formatHandoffSelectedNodes(nodes, 'score_py', [{ id: 'branch_1' }]))
      .toBe('branch_1（A级大客户分流，condition）、score_py（Python A/B/C 线索评级，code）')
  })

  it('caps large multi-selections and keeps total count', () => {
    const nodes = Array.from({ length: 12 }, (_, idx) => node(`n_${idx + 1}`, 'llm', `节点${idx + 1}`, true))
    const text = formatHandoffSelectedNodes(nodes, null)
    expect(text).toContain('n_1（节点1，llm）')
    expect(text).toContain('等共 12 个节点')
    expect(text).not.toContain('n_11')
  })

  it('formats and deduplicates lint and runtime blocking errors', () => {
    expect(formatHandoffValidationIssues([], [])).toBe('无阻断项')
    expect(formatHandoffValidationIssues([{ level: 'error', nodeId: 'score_py', message: '缺少代码内容' }], []))
      .toBe('[score_py] 缺少代码内容')
    const combined = formatHandoffValidationIssues(
      [
        { level: 'error', nodeId: 'score_py', message: '缺少代码内容' },
        { level: 'error', nodeId: 'score_py', message: '缺少代码内容' },
      ],
      [
        { code: 'HTTP_URL_REQUIRED', target: 'crm_http', message: '缺少请求地址' },
      ],
    )
    expect(combined).toBe('1. [score_py] 缺少代码内容；2. [crm_http / HTTP_URL_REQUIRED] 缺少请求地址')
  })
})
