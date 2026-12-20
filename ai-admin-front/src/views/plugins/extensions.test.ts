import { describe, expect, it } from 'vitest'
import { strFromU8, unzipSync } from 'fflate'
import { contributionFile } from './extensions'
import { parseWorkflowFile } from '@/utils/workflowExchange'

describe('installed plugin contributions', () => {
  it('maps a computation into a LIGHT draft without copying privileges or sample business values', async () => {
    const code = 'function main(args) { return {result:args.units * 2} }'
    const file = await contributionFile({
      extension: { kind: 'tool', title: '装箱', scripts: true, id: 'boxes' },
      content: { runtime: 'javascript', example: { units: 12345 }, code, output: 'number',
        executionMode: 'MANAGED', environmentId: 'ignored' },
    })
    const draft = parseWorkflowFile(await file.text())
    expect(draft.graphSpec.nodes).toEqual([
      expect.objectContaining({ type: 'USER_INPUT', config: expect.objectContaining({
        fields: [{ name: 'units', required: true, source: 'params.units', type: 'number' }],
      }) }),
      expect.objectContaining({ type: 'CODE', config: expect.objectContaining({
        code, language: 'javascript', executionMode: 'LIGHT', pluginProcess: true, timeoutMs: 1000,
        inputs: { units: '{{ params.units }}' }, outputs: { result: 'number' },
      }) }),
      expect.objectContaining({ type: 'ANSWER', config: expect.objectContaining({
        template: '{{ nodeOutput.invoke.result }}',
      }) }),
    ])
    expect(JSON.stringify(draft)).not.toMatch(/12345|ignored|MANAGED/)
  })

  it('prepares a draft through the Studio compiler without a target, credentials or retry permission', async () => {
    const file = await contributionFile({
      extension: { kind: 'mcp', title: '库存查询', scripts: false, id: 'check' },
      content: { toolName: 'stock.lookup', arguments: ['sku'], serverUrl: 'ignored', credentialRef: 'ignored' },
    })
    const draft = parseWorkflowFile(await file.text())
    expect(draft.workflow.name).toBe('库存查询')
    expect(draft.dependencies.mcpServers).toEqual([])
    expect(draft.dependencies.credentialRefs).toEqual([])
    expect(draft.graphSpec.nodes).toEqual([expect.objectContaining({
      type: 'MCP_CALL',
      config: expect.objectContaining({ toolName: 'stock.lookup', inputMapping: { sku: '{{ params.sku }}' } }),
    })])
    expect(JSON.stringify(draft)).not.toContain('ignored')
  })

  it('makes a deterministic standard Skill ZIP, including scripts as inert source', async () => {
    const content = { 'SKILL.md': '操作说明', 'scripts/tool.js': 'throw Error("not executed")' }
    const extension = { kind: 'skill' as const, title: '库存', id: 'check', scripts: true }
    const bytes = async () => new Uint8Array(await (await contributionFile({ extension, content })).arrayBuffer())
    const first = await bytes()
    expect(await bytes()).toEqual(first)
    const files = unzipSync(first)
    for (const [path, text] of Object.entries(content)) expect(strFromU8(files[path])).toBe(text)
  })

  it('preserves OpenAPI documents for the existing importer', async () => {
    const content = { openapi: '3.0.3', paths: { '/stock': { get: {} } } }
    const file = await contributionFile({ extension: { kind: 'openapi', id: 'stock', title: '库存', scripts: false }, content })
    expect(JSON.parse(await file.text())).toEqual(content)
  })
})
