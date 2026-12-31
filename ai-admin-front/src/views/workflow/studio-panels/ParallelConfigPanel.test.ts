import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import ElementPlus from 'element-plus'
import type { WorkflowCanvasSource } from '@/types/agent'
import type { CanvasEdge, CanvasNode } from '@/types/studio'
import { createDefaultNodeData } from '@/utils/studio/defaultNode'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { canvasNodeToGraphNode } from '@/utils/studio/toGraphNode'
import { dynamicParallelPreview } from './dynamicParallelPreview'
import ParallelConfigPanel from './ParallelConfigPanel.vue'

function node(id: string, type: CanvasNode['type'] = 'template'): CanvasNode {
  return { id, type, position: { x: 0, y: 0 }, data: createDefaultNodeData(type, id) }
}

function edge(source: string, target: string, extra: Partial<CanvasEdge> = {}): CanvasEdge {
  return { id: `${source}-${target}`, source, target, ...extra }
}

describe('dynamic parallel joins', () => {
  it('previews the immediate successor, saves only explicit choices and recomputes after clearing', async () => {
    const parallel = reactive(node('p', 'parallel'))
    const nodes = [parallel, node('a'), node('b'), node('c'), node('unrelated')]
    const edges = [edge('p', 'a'), edge('a', 'b'), edge('b', 'c')]
    const wrapper = mount(ParallelConfigPanel, {
      props: { data: parallel.data, nodeId: 'p', canvasNodes: nodes, canvasEdges: edges },
      global: { plugins: [ElementPlus], stubs: { StudioVariableSelect: true } },
    })
    const base = {} satisfies WorkflowCanvasSource
    const save = () => canvasNodeToGraphNode(parallel, base).config as Record<string, unknown>
    wrapper.getComponent({ name: 'ElSegmented' }).vm.$emit('update:modelValue', 'DYNAMIC_MAP')
    await flushPromises()
    wrapper.getComponent({ name: 'StudioVariableSelect' }).vm.$emit('update:modelValue', 'params.items')
    await flushPromises()
    expect(wrapper.text()).toContain('汇合到 b')
    expect(wrapper.get('.dynamic-chain-preview').text()).not.toContain('b')
    expect(parallel.data.parallelConfig).not.toHaveProperty('joinNodeId')
    expect(save()).not.toHaveProperty('joinNodeId')

    const select = wrapper.getComponent({ name: 'ElSelect' })
    expect(select.props('placeholder')).toBe('自动识别：b')
    expect(select.findAllComponents({ name: 'ElOption' }).map(o => o.props('value'))).toEqual(['b', 'c'])
    select.vm.$emit('update:modelValue', 'c')
    await flushPromises()
    expect(wrapper.text()).toContain('汇合到 c')
    expect(wrapper.get('.dynamic-chain-preview').text()).toContain('a、b')
    const saved = save()
    expect(saved.joinNodeId).toBe('c')
    const restored = graphConfigToNodeData('parallel', 'p', saved, base)
    expect(restored).toMatchObject({ parallelConfig: { joinNodeId: 'c' } })

    select.vm.$emit('update:modelValue', undefined)
    await flushPromises()
    expect(wrapper.text()).toContain('汇合到 b')
    expect(save()).not.toHaveProperty('joinNodeId')
    await wrapper.setProps({ canvasEdges: [edge('p', 'a'), edge('a', 'c')] })
    expect(wrapper.text()).toContain('汇合到 c')
    expect(save()).not.toHaveProperty('joinNodeId')
    wrapper.unmount()
  })

  it('requires one entry and a reachable join for all paths before the merge', () => {
    const nodes = [node('p', 'parallel'), node('a'), node('b'), node('c'), node('j'), node('other')]
    const edges = [edge('p', 'a'), edge('a', 'b'), edge('a', 'c'), edge('b', 'j'), edge('c', 'j')]
    const plan = (join?: string, graph = edges) => dynamicParallelPreview('p', nodes, graph, join)
    expect(plan()).toMatchObject({ joinId: '', warning: expect.stringContaining('唯一') })
    expect(plan('j')).toMatchObject({ joinId: 'j', warning: '' })
    expect(plan('j').workers.map(n => n.id)).toEqual(['a', 'b', 'c'])
    expect(plan('b').warning).toContain('未通向')
    expect(plan('j', edges.slice(0, -1)).warning).toContain('未通向')
    expect(plan('j', [...edges, edge('p', 'b')]).entryCount).toBe(2)
    expect(plan('j', [{ ...edges[0], condition: 'failure' }, ...edges.slice(1)]).warning).toContain('分支条件')
    for (const id of ['p', 'a', 'other', 'missing']) {
      expect(plan(id)).toMatchObject({ joinId: '', warning: expect.stringContaining('重新选择') })
    }
  })

  it('uses distinct executable targets, ignores loop bodies and back edges, and counts fallbacks', () => {
    const loop = node('a', 'loop')
    loop.data.loopConfig!.bodyEntry = 'body'
    const nodes = [node('p', 'parallel'), loop, node('body'), node('b'), node('fallback'), node('end', 'end')]
    const edges = [
      edge('p', 'a'), edge('p', 'a', { id: 'duplicate' }), edge('a', 'body'), edge('a', 'b'),
      edge('a', 'b', { id: 'second' }), edge('a', 'end'), edge('a', 'p', { allowLoop: true }),
    ]
    expect(dynamicParallelPreview('p', nodes, edges)).toMatchObject({ joinId: 'b', warning: '' })
    loop.data.errorPolicy = { strategy: 'FALLBACK', fallbackNodeId: 'fallback' }
    expect(dynamicParallelPreview('p', nodes, edges).joinId).toBe('')
    expect(dynamicParallelPreview('p', nodes, [...edges, edge('fallback', 'b')], 'b').warning).toBe('')
  })

  it('handles long workers and does not guess a join from a terminal or self edge', () => {
    const nodes = [node('p', 'parallel'), ...Array.from({ length: 25 }, (_, i) => node(String(i)))]
    const edges = nodes.slice(1).map((n, i) => edge(nodes[i].id, n.id))
    expect(dynamicParallelPreview('p', nodes, edges).joinId).toBe('1')
    expect(dynamicParallelPreview('p', nodes, edges, '24').workers).toHaveLength(24)
    expect(dynamicParallelPreview('p', nodes, [edge('p', '0')]).joinId).toBe('')
    expect(dynamicParallelPreview('p', nodes, [edge('p', '0'), edge('0', '0')]).joinId).toBe('')
  })
})
