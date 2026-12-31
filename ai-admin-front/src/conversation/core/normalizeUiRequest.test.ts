import { describe, expect, it } from 'vitest'
import {
  isBlockingUiRequest,
  isCardOnlyUiRequest,
  isTextOnlyUiRequest,
  normalizeUiRequest,
  uiPresentationMode,
} from './normalizeUiRequest'

describe('normalizeUiRequest', () => {
  it('normalizes case on the component field', () => {
    const ui = normalizeUiRequest({
      schemaVersion: '1.0', component: 'FORM',
      interactionId: 'x1',
      fields: [{ key: 'name', label: 'Name', type: 'string', required: true }],
    })
    expect(ui?.schemaVersion).toBe('1.0')
    expect(ui?.component).toBe('form')
    expect(ui?.fields?.[0].key).toBe('name')
  })

  it('maps CHOICE and CARD components', () => {
    expect(normalizeUiRequest({ schemaVersion: '1.0', component: 'CHOICE', interactionId: 'a' })?.component).toBe('choice')
    expect(normalizeUiRequest({ schemaVersion: '1.0', component: 'CARD', interactionId: 'b' })?.component).toBe('card')
    expect(normalizeUiRequest({ schemaVersion: '1.0', component: 'SUMMARY_CARD', interactionId: 'c' })?.component).toBe('summary_card')
  })

  it('generates stable local id for readonly cards without interactionId', () => {
    const a = normalizeUiRequest({ schemaVersion: '1.0', component: 'table', title: 'T', data: [{ a: 1 }] })
    const b = normalizeUiRequest({ schemaVersion: '1.0', component: 'table', title: 'T', data: [{ a: 1 }] })
    expect(a?.interactionId).toMatch(/^local:readonly:table:/)
    expect(a?.interactionId).toBe(b?.interactionId)
  })

  it('accepts Workflow extension.renderSchema but ignores a loose renderSchema', () => {
    const topLevel = normalizeUiRequest({
      schemaVersion: '1.0', component: 'LIST_CARD',
      renderSchema: { titleField: 'name' },
    })
    const workflowExtension = normalizeUiRequest({
      schemaVersion: '1.0', component: 'LIST_CARD',
      extension: { renderSchema: { titleField: 'displayName' } },
    })

    expect(topLevel?.component).toBe('list_card')
    expect(topLevel?.schema).toBeUndefined()
    expect(workflowExtension?.schema).toEqual({ titleField: 'displayName' })
  })

  it('returns null for invalid raw', () => {
    expect(normalizeUiRequest({ component: 'confirm' })).toBeNull()
    expect(normalizeUiRequest({ schemaVersion: '2.0', component: 'confirm' })).toBeNull()
    expect(normalizeUiRequest({ schemaVersion: '1.0', type: 'form' })).toBeNull()
    expect(normalizeUiRequest({ schemaVersion: '1.0', component: 'listcard' })?.component).not.toBe('list_card')
    expect(uiPresentationMode({ schemaVersion: '1.0', component: 'detail', presentation: { mode: 'card-only' } })).toBe('text_and_card')
    expect(normalizeUiRequest(null)).toBeNull()
    expect(normalizeUiRequest('x')).toBeNull()
  })

  it('treats readonly output as non-blocking and honors explicit behavior override', () => {
    expect(isBlockingUiRequest({ schemaVersion: '1.0', component: 'LIST_CARD' })).toBe(false)
    expect(isBlockingUiRequest({ schemaVersion: '1.0', component: 'confirm' })).toBe(true)
    expect(isBlockingUiRequest({ schemaVersion: '1.0', component: 'confirm', behavior: { blocking: false } })).toBe(false)
    expect(isBlockingUiRequest({ schemaVersion: '1.0', component: 'list_card', behavior: { blocking: true } })).toBe(true)
  })

  it('uses explicit presentation modes and rejects retired spellings', () => {
    const cardOnly = normalizeUiRequest({
      schemaVersion: '1.0', component: 'LIST_CARD',
      presentation: { mode: 'card_only' },
    })
    expect(cardOnly?.presentation).toEqual({ mode: 'card_only' })
    expect(isCardOnlyUiRequest(cardOnly)).toBe(true)
    expect(isTextOnlyUiRequest({ schemaVersion: '1.0', component: 'detail', presentation: { mode: 'text_only' } })).toBe(true)
    expect(uiPresentationMode({ schemaVersion: '1.0', component: 'detail' })).toBe('text_and_card')
    expect(uiPresentationMode({ schemaVersion: '1.0', component: 'detail', presentation: { mode: 'unknown' } })).toBe('text_and_card')
  })

  it('preserves top-level USER_CHOICE options and treats MARKDOWN as readonly non-blocking', () => {
    const choice = normalizeUiRequest({
      schemaVersion: '1.0', component: 'CHOICE',
      interactionId: 'ix-choice',
      options: [
        { value: 'fast', label: '快速处理', description: '优先队列', route: 'fast_lane' },
        'fallback_opt',
      ],
    })
    expect(choice?.component).toBe('choice')
    expect(choice?.options).toEqual([
      { value: 'fast', label: '快速处理', description: '优先队列', route: 'fast_lane' },
      { value: 'fallback_opt', label: 'fallback_opt' },
    ])

    const md = normalizeUiRequest({
      schemaVersion: '1.0', component: 'MARKDOWN',
      title: '结果摘要',
      data: '### 完成',
    })
    expect(md?.component).toBe('markdown')
    expect(isBlockingUiRequest(md)).toBe(false)
  })
})
