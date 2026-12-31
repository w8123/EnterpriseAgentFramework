import { describe, expect, it } from 'vitest'
import { createEmptyMiddlewareForm, mergeAgentP1Config, parseAgentP1Config } from './agentP1Config'

describe('agentP1Config', () => {
  it('parses middleware guardrails, hooks, and string/object handoffAgents while deduplicating codes', () => {
    const raw = JSON.stringify({
      customFlag: 'keep-me',
      middleware: {
        contextPromptTemplate: '当前租户：{{ tenantId }}',
        deniedTools: ['orders.drop', 'orders.drop', ' '],
        beforeModelCapability: 'proj:guardBefore',
        redactPii: ['phone', 'ID_CARD', 'UNKNOWN_TYPE'],
        blockedKeywords: ['机密口令'],
        blockedRegexes: ['sk-[A-Za-z0-9]{16,}'],
        blockMessage: '触发安全护栏',
        afterModelCapability: 'proj:auditAfter',
      },
      handoffAgents: [
        'refund-specialist',
        { agentCode: 'refund-specialist', description: '重复项将被忽略' },
        { agentCode: 'logistics-specialist', description: '负责物流异常与催件' },
      ],
    })

    const parsed = parseAgentP1Config(raw)
    expect(parsed.middleware).toEqual({
      contextPromptTemplate: '当前租户：{{ tenantId }}',
      deniedTools: ['orders.drop'],
      beforeModelCapability: 'proj:guardBefore',
      redactPii: ['PHONE', 'ID_CARD'],
      blockedKeywords: ['机密口令'],
      blockedRegexes: ['sk-[A-Za-z0-9]{16,}'],
      blockMessage: '触发安全护栏',
      afterModelCapability: 'proj:auditAfter',
    })
    expect(parsed.handoffAgents).toEqual([
      { agentCode: 'refund-specialist', description: '' },
      { agentCode: 'logistics-specialist', description: '负责物流异常与催件' },
    ])

    const merged = mergeAgentP1Config(raw, parsed.middleware, parsed.handoffAgents)
    const obj = JSON.parse(merged)
    expect(obj.customFlag).toBe('keep-me')
    expect(obj.middleware.redactPii).toEqual(['PHONE', 'ID_CARD'])
    expect(obj.handoffAgents).toEqual([
      { agentCode: 'refund-specialist' },
      { agentCode: 'logistics-specialist', description: '负责物流异常与催件' },
    ])
  })

  it.each([{ agentId: 'wrong-id' }, { keySlug: 'wrong-slug' }, { agentCode: 'one', agentId: 'two' }, { unknown: 5 }])(
    'never converts ambiguous handoff objects or silently removes them on save (%j)', invalid => {
      const raw = JSON.stringify({ handoffAgents: [invalid] })
      const parsed = parseAgentP1Config(raw)
      expect(parsed.handoffAgents).toEqual([])
      expect(() => mergeAgentP1Config(raw, parsed.middleware, parsed.handoffAgents)).toThrow('agentCode')
    },
  )

  it('prunes empty middleware and handoffAgents cleanly without touching unrelated keys', () => {
    const merged = mergeAgentP1Config(
      JSON.stringify({ middleware: { redactPii: ['PHONE'] }, handoffAgents: [{ agentCode: 'a1' }], traceSample: 1 }),
      createEmptyMiddlewareForm(),
      [],
    )
    expect(JSON.parse(merged)).toEqual({ traceSample: 1 })
    expect(mergeAgentP1Config('{}', createEmptyMiddlewareForm(), [])).toBe('{}')
  })
})
