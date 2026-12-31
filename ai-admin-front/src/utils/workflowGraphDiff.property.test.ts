import fc from 'fast-check'
import { describe, expect, it } from 'vitest'
import { diffWorkflowGraphSpecs } from './workflowGraphDiff'

const prompts = fc.array(fc.string({ minLength: 1, maxLength: 64 }), { minLength: 1, maxLength: 10 })

function workflow(values: string[]) {
  const nodes = [
    { id: 'start', type: 'USER_INPUT', config: { fields: [] } },
    ...values.map((content, index) => ({
      id: 'llm_' + index, type: 'LLM', config: { modelInstanceId: 'model', messages: [{ role: 'system', content }] },
    })),
    { id: 'end', type: 'ANSWER', config: { template: '{{ lastOutput }}' } },
  ]
  const edges = nodes.slice(1).map(({ id }, index) => ({ from: nodes[index].id, to: id, condition: 'always' }))
  return { schemaVersion: 2, entryNodeId: 'start', exitNodeIds: ['end'], nodes, edges }
}

describe('GraphSpec diff properties', () => {
  it('ignores layout and key order across a JSON round trip', () => {
    fc.assert(fc.property(prompts, fc.integer(), fc.integer(), (values, x, y) => {
      const spec = workflow(values)
      const nodes = spec.nodes.map(({ id, type, config }) => ({
        type, id, position: { x, y }, config: Object.fromEntries(Object.entries(config).reverse()),
      }))
      const saved = JSON.stringify({ ...spec, nodes })
      expect(diffWorkflowGraphSpecs(spec, saved).hasChanges).toBe(false)
    }), { seed: 1729 })
  })

  it('identifies exactly the edited node in either direction', () => {
    fc.assert(fc.property(prompts, fc.nat(), (values, offset) => {
      const index = offset % values.length
      const before = workflow(values)
      const after = workflow(values.map((text, i) => i === index ? text + '!' : text))
      for (const [a, b] of [[before, after], [after, before]]) {
        const diff = diffWorkflowGraphSpecs(a, b)
        expect(diff.stats.totalChanges).toBe(1)
        expect(diff.modifiedNodes.map(node => node.id)).toEqual(['llm_' + index])
      }
    }), { seed: 1730 })
  })
})
