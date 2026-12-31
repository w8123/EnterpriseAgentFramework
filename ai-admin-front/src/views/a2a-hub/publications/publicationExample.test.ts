import { describe, expect, it } from 'vitest'
import { publicationExample, conformanceLabel } from './publicationExample'

describe('A2A publication example', () => {
  const pub = { status: 'PUBLISHED' as const, currentRevisionId: 42, publicHost: 'example.test' }
  const rev = { id: 42, status: 'PUBLISHED', publicOrigin: 'https://example.test', protocolVersion: '1.0' }
  it('only describes the currently active revision and carries the protocol fields', () => {
    for (const status of ['READY', 'SUSPENDED'] as const) expect(publicationExample({ ...pub, status }, rev)).toBe('')
    expect(publicationExample(pub, { ...rev, id: 41 })).toBe('')
    const example = publicationExample(pub, rev)
    expect(example).not.toContain('?publication=')
    expect(example).toContain('A2A-Version: 1.0')
    expect(example).toContain('X-ReachAI-A2A-Key: $A2A_API_KEY')
    expect(JSON.parse(example.split("--data '")[1].slice(0, -1)).message.messageId).toBeTruthy()
    expect(conformanceLabel('NOT_RUN')).toBe('未执行')
  })
})
