import { describe, expect, it } from 'vitest'
import type { WorkflowWorkingCopyState } from '@/types/workflow'
import { workflowStudioToCanvas } from '@/utils/workflowStudio'

describe('SDK workflow method contracts in Studio', () => {
  const inputSchema = { type: 'object', properties: { orderId: { type: 'string' } } }
  const outputSchema = { type: 'object', properties: { orderStatus: { type: 'string' } } }
  const workingCopy: WorkflowWorkingCopyState = {
    workflowId: 'order-lookup', status: 'DRAFT', graphSpecJson: JSON.stringify({
      schemaVersion: 2, entryNodeId: 'lookup', exitNodeIds: ['lookup'], edges: [],
      nodes: [{ id: 'lookup', type: 'TOOL', name: 'Lookup', ref: { name: 'order.lookup' }, inputSchema, outputSchema }],
    }),
  }
  const legacy = JSON.stringify({ sdkGraph: { source: 'SDK' } })

  it.each([
    ['SDK', undefined, 'SDK'],
    [undefined, legacy, 'CANVAS'],
    ['USER', legacy, 'CANVAS'],
    [undefined, 'invalid', 'CANVAS'],
  ] as const)('projects authority %s and metadata %s to %s', (authority, extraJson, expected) => {
    const canvas = workflowStudioToCanvas({ ...workingCopy, definitionAuthority: authority, extraJson })
    const method = canvas.nodes.find(node => node.id === 'lookup')
    expect(method?.data).toMatchObject({ source: expected, inputSchema, outputSchema })
  })
})
