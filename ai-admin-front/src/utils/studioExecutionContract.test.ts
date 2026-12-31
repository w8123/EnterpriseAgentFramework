import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { formatHandoffSelectedNodes } from '@/views/workflow/composables/workflowStudioHandoffContext'
import type { WorkflowWorkingCopyState } from '@/types/workflow'
import { describe, expect, it } from 'vitest'
import { buildWorkflowDebugWorkingCopyPayload, parseWorkflowGraphSpec, workflowCanvasToSaveRequest, workflowStudioToCanvas } from './workflowStudio'
import type { WorkflowGraphSpec } from '@/types/agent'

function fixture(type: string, config: Record<string, unknown>, inputSchema?: Record<string, unknown>) {
  const graph = { schemaVersion: 2, entryNodeId: 'n', exitNodeIds: ['n'], inputSchema,
    nodes: [{ id: 'n', type, config, ref: type === 'TOOL' ? { kind: 'TOOL', qualifiedName: 'demo:read' } : undefined }], edges: [] }
  const studio = { workflowId: 'w', name: 'sample', status: 'DRAFT', graphSpecJson: JSON.stringify(graph) }
  const canvas = workflowStudioToCanvas(studio)
  const node = canvas.nodes.find(item => item.id === 'n')!
  function save() {
    const saved = workflowCanvasToSaveRequest(studio, canvas)
    expect(buildWorkflowDebugWorkingCopyPayload(studio, canvas).graphSpecJson).toEqual(saved.graphSpecJson)
    return JSON.parse(saved.graphSpecJson) as WorkflowGraphSpec
  }
  return { graph: JSON.parse(studio.graphSpecJson), node, save }
}

describe('Studio working copy execution semantics', () => {
  it('preserves the shared SDK graph across AI refresh, visual edits, save and debug', () => {
    const declaration = JSON.parse(readFileSync(resolve(__dirname, '../../../scripts/fixtures/workflow-contract.json'), 'utf8'))
    const studio: WorkflowWorkingCopyState = {
      workflowId: 'w', name: declaration.name, keySlug: declaration.code, status: 'DRAFT',
      executionEngine: declaration.executionEngine, graphSpecJson: JSON.stringify(declaration.graphSpec),
    }
    const canvas = workflowStudioToCanvas(studio)
    const lookup = canvas.nodes.find(item => item.id === 'lookup')!
    expect(lookup.data.retry?.enabled).toBe(false)
    expect(lookup.data.toolConfig?.inputMapping).toEqual({ id: 42, active: false, info: { flag: true }, values: [1, 2] })
    expect(canvas.nodes.find(item => item.id === 'review')!.data.approvalConfig).toMatchObject({
      timeoutSeconds: 125, onTimeout: 'route_timeout',
    })
    expect(formatHandoffSelectedNodes(canvas.nodes, 'llm')).toContain('llm')
    lookup.position.y += 40
    const save = workflowCanvasToSaveRequest(studio, canvas)
    expect(JSON.parse(save.graphSpecJson)).toEqual(declaration.graphSpec)
    expect(buildWorkflowDebugWorkingCopyPayload(studio, canvas).graphSpecJson).toBe(save.graphSpecJson)

    // An AI edit is applied by the service. Studio reloads its new GraphSpec with the prior layout.
    const nextGraph = declaration.graphSpec
    const llm = nextGraph.nodes.find((n: { id: string }) => n.id === 'llm')
    llm.config.messages[0].content = 'edited by AI'
    const refreshed = { ...studio, graphSpecJson: JSON.stringify(nextGraph), canvasJson: save.canvasJson }
    const reloaded = workflowStudioToCanvas(refreshed)
    const messages = reloaded.nodes.find(item => item.id === 'llm')!.data.llmConfig!.messages!
    expect(messages[0].content).toBe('edited by AI')
    expect(reloaded.nodes.find(item => item.id === 'lookup')!.position).toEqual(lookup.position)
    messages[1].content = 'edited in Studio'
    llm.config.messages[1].content = messages[1].content
    const edited = workflowCanvasToSaveRequest(refreshed, reloaded)
    expect(JSON.parse(edited.graphSpecJson)).toEqual(nextGraph)
    expect(buildWorkflowDebugWorkingCopyPayload(refreshed, reloaded).graphSpecJson).toBe(edited.graphSpecJson)

    const final = { ...refreshed, graphSpecJson: edited.graphSpecJson }
    expect(workflowCanvasToSaveRequest(final, workflowStudioToCanvas(final)).graphSpecJson).toBe(edited.graphSpecJson)
  })

  it.each(['TOOL', 'PAGE_ACTION'])('preserves %s typed inputs across layout and field edits', type => {
    const args = { id: 42, active: false, filter: { min: 0 }, list: [1, 2], keyword: 'params.keyword' }
    const { graph, node, save } = fixture(type, { inputMapping: {}, args })
    node.position.x += 1
    expect(save()).toEqual(graph)
    node.data.label += '!'
    const edited = save().nodes[0].config!
    expect(edited.inputMapping).toEqual(args)
    expect(edited).not.toHaveProperty('args')
    const second = fixture(type, { inputMapping: { id: 0 }, args })
    second.node.data.label += '!'
    expect(second.save().nodes[0].config!.inputMapping).toEqual({ id: 0 })
  })

  it.each([
    { assignments: { n: 1 }, operations: [{ target: 'n', operator: 'increment', value: 2 }] },
    { assignments: {}, operations: [] },
    { assignments: [], operations: [{ target: 'n' }] },
    { assignments: null, operations: [{ target: 'n' }] },
    { assignments: { n: 1 }, operations: {} },
    { assignments: { n: 1 }, operations: null },
    { assignments: { n: 1, 'var.n': 2 } },
    { assignments: { 'sys.user': 1 } },
    { operations: [{ target: 'n' }, null] },
    { operations: [{ target: 'n' }, { target: ' ' }] },
    { operations: [{ target: 1 }] },
    { operations: [{ target: 'var..n' }] },
    { operations: [{ target: 'n', operator: null }] },
    { operations: [{ target: 'n', operator: '' }] },
    ...['overwrite', 'add', 'subtract', 'unknown'].map(operator => ({ operations: [{ target: 'n', operator }] })),
  ])('rejects invalid source graph %# before load, unchanged save and debug', config => {
    const graph = { schemaVersion: 2, entryNodeId: 'n', exitNodeIds: ['n'], edges: [],
      nodes: [{ id: 'n', type: 'VARIABLE_ASSIGN', config }] }
    const studio = { workflowId: 'w', name: 'sample', status: 'DRAFT', graphSpecJson: JSON.stringify(graph) }
    const snapshot = workflowStudioToCanvas({ ...studio, graphSpecJson: JSON.stringify({
      ...graph, nodes: [{ ...graph.nodes[0], config: { assignments: { n: 1 } } }],
    }) })
    expect(() => parseWorkflowGraphSpec(studio.graphSpecJson)).toThrow('VARIABLE_ASSIGN')
    expect(() => workflowStudioToCanvas(studio)).toThrow('VARIABLE_ASSIGN')
    expect(() => workflowCanvasToSaveRequest(studio, snapshot)).toThrow('VARIABLE_ASSIGN')
    expect(() => buildWorkflowDebugWorkingCopyPayload(studio, snapshot)).toThrow('VARIABLE_ASSIGN')
  })

  it('removes empty assignments on layout, operation edits, debug and reopen without losing extensions', () => {
    const extension = { flags: [0, false, null], scope: { version: 3 } }
    const operations = [
      { target: 'var.n', operator: 'set', value: 0, extension: { source: 'initial' } },
      { target: 'var.n', operator: 'increment', value: 2, extension: { unit: 'items' } },
    ]
    const { node, save } = fixture('VARIABLE_ASSIGN', { assignments: {}, operations, extension })
    expect(node.data).not.toHaveProperty('assignments')
    node.position.x += 10
    expect(save().nodes[0].config).toEqual({ operations, extension })
    node.data.label += '!'
    expect(save().nodes[0].config).toEqual({ operations, extension })

    // The variable editor rebuilds its rows from the fields it understands.
    node.data.variableOperations = [
      { target: 'var.n', operator: 'set', value: 0 },
      { target: 'var.n', operator: 'increment', value: 8 },
    ]
    const edited = save().nodes[0].config!
    expect(edited).toEqual({ operations: [operations[0], { ...operations[1], value: 8 }], extension })
    expect(fixture('VARIABLE_ASSIGN', edited).save().nodes[0].config).toEqual(edited)
    node.data.variableOperations = [{ target: 'var.n', operator: 'increment', value: 2 }]
    expect(save().nodes[0].config).toEqual({ operations: [operations[1]], extension })
  })

  it('keeps only the active variable representation when switching in either direction', () => {
    const assignments = { 'var.ready': false, 'var.count': 0, 'var.tags': ['a'] }
    const graph = { schemaVersion: 2, entryNodeId: 'n', exitNodeIds: ['n'], edges: [],
      nodes: [{ id: 'n', type: 'VARIABLE_ASSIGN', config: { assignments, operations: [], extra: 'keep' } }] }
    const studio = { workflowId: 'w', name: 'sample', status: 'DRAFT', graphSpecJson: JSON.stringify(graph) }
    const canvas = workflowStudioToCanvas(studio)
    const node = canvas.nodes.find(item => item.id === 'n')!
    const initial = workflowCanvasToSaveRequest(studio, canvas)
    expect(JSON.parse(initial.graphSpecJson).nodes[0].config).toEqual({ assignments, extra: 'keep' })
    node.position = { x: 360, y: 180 }
    const operations = [{ target: 'var.count', operator: 'increment' as const, value: 1 }]
    node.data.variableOperations = operations
    expect(() => workflowCanvasToSaveRequest(studio, canvas)).toThrow(/assignments.*operations/)
    delete node.data.assignments
    const advanced = workflowCanvasToSaveRequest(studio, canvas)
    expect(JSON.parse(advanced.graphSpecJson).nodes[0].config).toEqual({ operations, extra: 'keep' })
    expect(buildWorkflowDebugWorkingCopyPayload(studio, canvas).graphSpecJson).toBe(advanced.graphSpecJson)

    const updated = { ...studio, ...advanced }
    const reopened = workflowStudioToCanvas(updated)
    const restored = reopened.nodes.find(item => item.id === 'n')!
    expect(restored.position).toEqual(node.position)
    expect(restored.data.variableOperations).toEqual(operations)
    delete restored.data.variableOperations
    restored.data.assignments = assignments
    const simple = workflowCanvasToSaveRequest(updated, reopened)
    expect(JSON.parse(simple.graphSpecJson).nodes[0].config).toEqual({ assignments, extra: 'keep' })
    expect(simple.canvasJson).toBe(advanced.canvasJson)
    expect(buildWorkflowDebugWorkingCopyPayload(updated, reopened).graphSpecJson).toBe(simple.graphSpecJson)
  })

  it('preserves field constraints and native defaults when updating a user input', () => {
    const properties = { active: { type: 'boolean', default: false }, limit: { type: 'integer', default: 0, minimum: 0, maximum: 10 },
      tags: { type: 'array', default: [] }, filter: { type: 'object', properties: { price: { type: 'number' } }, default: { price: 0 } } }
    const fields = Object.entries(properties).map(([name, p]) => ({ name, type: p.type, defaultValue: p.default }))
    const { graph, node, save } = fixture('USER_INPUT', { fields }, { type: 'object', minProperties: 1, properties })
    node.position.y += 1
    expect(save()).toEqual(graph)
    node.data.userInputConfig!.fields[0].description = '启用'
    const result = save()
    expect(result.inputSchema).toMatchObject({ minProperties: 1, properties })
    expect(result.nodes[0].config!.fields).toMatchObject(fields)
  })

  it('requires evidence even when a knowledge node is saved without edits', () => {
    const { node, save } = fixture('KNOWLEDGE_RETRIEVAL', {})
    expect(node.data.knowledgeConfig!.evidencePolicy).toBe('REQUIRED')
    expect(save().nodes[0].config?.evidencePolicy).toBe('REQUIRED')
    node.data.knowledgeConfig!.evidencePolicy = 'OPTIONAL'
    expect(save().nodes[0].config?.evidencePolicy).toBe('OPTIONAL')
  })

  it('keeps assigned defaults absent, explicit hours intact and routes only explicit timeout handling', () => {
    const approval = { approverMode: 'ASSIGNED', approverUsers: [{ username: 'alice' }], onTimeout: 'route_timeout' }
    const { node, save } = fixture('HUMAN_APPROVAL', approval)
    node.data.label += '!'
    expect(save().nodes[0].config).toMatchObject(approval)
    expect(save().nodes[0].config).not.toHaveProperty('timeoutSeconds')
    node.data.approvalConfig!.timeoutSeconds = 3600
    expect(save().nodes[0].config!.timeoutSeconds).toBe(3600)
    expect(() => fixture('HUMAN_APPROVAL', { ...approval, onTimeout: 'timeout' })).toThrow('onTimeout')
  })
})
