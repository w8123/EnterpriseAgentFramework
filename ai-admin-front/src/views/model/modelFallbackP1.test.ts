import { describe, expect, it } from 'vitest'
import { mergeFriendlyOptions, splitFriendlyOptions } from './modelCenterUi'

describe('Model Center P1 fallbackInstanceIds round-trip', () => {
  it('extracts and merges ordered fallbackInstanceIds (capped at 3) without leaking into raw advancedJson', () => {
    const split = splitFriendlyOptions('LLM', {
      temperature: 0.3,
      fallbackInstanceIds: ['inst-b', 'inst-c', 'inst-d', 'inst-e'],
      customFlag: true,
    })
    expect(split.fallbackInstanceIds).toEqual(['inst-b', 'inst-c', 'inst-d'])
    expect(JSON.parse(split.advancedJson)).toEqual({ customFlag: true })

    const merged = mergeFriendlyOptions('LLM', {
      temperature: 0.3,
      fallbackInstanceIds: ['inst-2', 'inst-3', 'inst-2'],
      advancedJson: split.advancedJson,
    })
    expect(merged).toEqual({
      customFlag: true,
      temperature: 0.3,
      fallbackInstanceIds: ['inst-2', 'inst-3'],
    })

    const cleared = mergeFriendlyOptions('LLM', {
      temperature: 0.3,
      fallbackInstanceIds: [],
      advancedJson: split.advancedJson,
    })
    expect(cleared).not.toHaveProperty('fallbackInstanceIds')
  })
})
