import { describe, expect, it } from 'vitest'
import type { CanvasNode } from '@/types/studio'
import {
  defaultLoopConfig,
  detachNodeFromLoopConfig,
  findOwnerLoopNode,
  shouldDetachNodeFromLoop,
} from './studioLoop'

function makeNode(id: string, kind: CanvasNode['data']['kind'], x: number, y: number, extra: Partial<CanvasNode['data']> = {}): CanvasNode {
  return {
    id,
    type: kind,
    position: { x, y },
    data: {
      label: id,
      kind,
      configVersion: 2,
      ...extra,
    },
  }
}

describe('studioLoop drag-out detach helpers', () => {
  it('detects owner loop and only detaches when dragged clearly outside residual frame', () => {
    const loop = makeNode('loop_1', 'loop', 100, 100, {
      loopConfig: {
        ...defaultLoopConfig(),
        mode: 'FOREACH',
        collection: 'params.list',
        bodyNodeIds: ['llm_1', 'tpl_1'],
        bodyEntry: 'llm_1',
        bodyExit: 'tpl_1',
      },
    })
    const llm = makeNode('llm_1', 'llm', 400, 100)
    const tpl = makeNode('tpl_1', 'template', 700, 100)
    const nodes = [loop, llm, tpl]

    expect(findOwnerLoopNode(nodes, 'llm_1')?.id).toBe('loop_1')
    expect(findOwnerLoopNode(nodes, 'loop_1')).toBeNull()

    // Slight rearrangement inside/near the loop frame does NOT detach
    expect(shouldDetachNodeFromLoop(nodes, 'loop_1', 'tpl_1', { x: 460, y: 180 })).toBe(false)

    // Dragging clearly far below/outside the loop frame DOES detach
    expect(shouldDetachNodeFromLoop(nodes, 'loop_1', 'tpl_1', { x: 460, y: 680 })).toBe(true)
  })

  it('cleanly repairs bodyEntry and bodyExit when detaching a member node', () => {
    const next = detachNodeFromLoopConfig({
      ...defaultLoopConfig(),
      mode: 'FOREACH',
      bodyNodeIds: ['llm_1', 'tpl_1'],
      bodyEntry: 'llm_1',
      bodyExit: 'tpl_1',
    }, 'llm_1')
    expect(next.bodyNodeIds).toEqual(['tpl_1'])
    expect(next.bodyEntry).toBe('tpl_1')
    expect(next.bodyExit).toBe('tpl_1')

    const empty = detachNodeFromLoopConfig(next, 'tpl_1')
    expect(empty.bodyNodeIds).toEqual([])
    expect(empty.bodyEntry).toBe('')
    expect(empty.bodyExit).toBe('')
  })
})
