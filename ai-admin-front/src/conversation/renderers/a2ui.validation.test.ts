import { describe, expect, it } from 'vitest'
import type { UiRequestV1 } from '../core/conversationTypes'
import { CATALOG, inspectSurface, parseSurface } from './a2ui'

function request(components: unknown[]): UiRequestV1 {
  const createSurface = { surfaceId: 'view', catalogId: CATALOG, components }
  return {
    schemaVersion: '1.0', interactionId: 'view', type: 'AGENT_DISPLAY', component: 'a2ui', behavior: { blocking: false },
    extension: { a2ui: { messages: [{ version: '1.0', createSurface }] } },
  }
}

describe('A2UI diagnostics', () => {
  it('returns bounded codes and keeps the original null fallback', () => {
    const item = { id: 'private_value', component: 'Text', text: 'private' }
    const invalid = request([item, item])
    expect(inspectSurface(invalid)).toEqual({ surface: null, issue: 'DUPLICATE_ID' })
    expect(parseSurface(invalid)).toBeNull()
    expect(inspectSurface(request(Array(348).fill(item))).issue).toBe('NODE_LIMIT')
    expect(inspectSurface(request([{ ...item, id: 'a/b' }])).issue).toBe('IDENTIFIER')
  })

  it('rejects invalid data bindings and overlong display strings without echoing them', () => {
    const root = { id: 'root', component: 'Card', child: 'body' }
    const body = { id: 'body', component: 'Text', text: { '@path': 'private' } }
    expect(inspectSurface(request([root, body])).issue).toBe('BINDING')
    expect(inspectSurface(request([root, { ...body, text: 'x'.repeat(2001) }])).issue).toBe('TEXT_LENGTH')
  })
})
