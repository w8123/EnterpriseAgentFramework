import { describe, expect, it } from 'vitest'
import {
  PROJECT_BACKGROUND_MAX_LENGTH,
  PROJECT_BACKGROUND_PREVIEW_CHARS,
  PROJECT_BACKGROUND_TEMPLATE,
  applyProjectBackgroundTemplate,
  buildProjectBackgroundPreview,
  canApplyProjectBackgroundTemplate,
  isProjectBackgroundCollapsible,
  projectBackgroundUtf16Length,
  resolveProjectBackgroundForCreate,
  resolveProjectBackgroundForUpdate,
} from './projectBackground'

describe('projectBackground contract helpers', () => {
  it('normalizes CRLF line endings when measuring UTF-16 code units', () => {
    expect(projectBackgroundUtf16Length('第一行\r\n第二行')).toBe('第一行\n第二行'.length)
  })

  it('distinguishes omitted vs explicit blank across create and update', () => {
    expect(resolveProjectBackgroundForCreate(undefined)).toEqual({ ok: true, value: undefined })
    expect(resolveProjectBackgroundForCreate('')).toEqual({ ok: true, value: undefined })
    expect(resolveProjectBackgroundForCreate('  \r\n\t  ')).toEqual({ ok: true, value: undefined })
    expect(resolveProjectBackgroundForCreate('  订单系统\r\n模块说明  ')).toEqual({
      ok: true,
      value: '订单系统\n模块说明',
    })

    expect(resolveProjectBackgroundForUpdate(undefined)).toEqual({ ok: true, value: undefined })
    expect(resolveProjectBackgroundForUpdate(null)).toEqual({ ok: true, value: '' })
    expect(resolveProjectBackgroundForUpdate('')).toEqual({ ok: true, value: '' })
    expect(resolveProjectBackgroundForUpdate('  \n  ')).toEqual({ ok: true, value: '' })
    expect(resolveProjectBackgroundForUpdate('  仓储管理系统  ')).toEqual({
      ok: true,
      value: '仓储管理系统',
    })
  })

  it('enforces the 3000 UTF-16 code unit limit consistently', () => {
    const valid = '规'.repeat(PROJECT_BACKGROUND_MAX_LENGTH)
    expect(resolveProjectBackgroundForCreate(valid)).toEqual({ ok: true, value: valid })
    expect(resolveProjectBackgroundForUpdate(valid)).toEqual({ ok: true, value: valid })

    const invalid = `${valid}多`
    expect(resolveProjectBackgroundForCreate(invalid)).toEqual({
      ok: false,
      error: '项目背景不能超过 3000 个字符',
    })
    expect(resolveProjectBackgroundForUpdate(invalid)).toEqual({
      ok: false,
      error: '项目背景不能超过 3000 个字符',
    })
  })

  it('appends only missing template sections without overwriting existing content', () => {
    expect(applyProjectBackgroundTemplate('')).toEqual({
      applied: true,
      value: PROJECT_BACKGROUND_TEMPLATE,
    })

    const partial = '【系统用途】\n用于内部采购审批与供应商协同。'
    const appended = applyProjectBackgroundTemplate(partial)
    expect(appended.applied).toBe(true)
    expect(appended.value.startsWith(partial)).toBe(true)
    expect(appended.value.match(/【系统用途】/g)).toHaveLength(1)
    expect(appended.value).toContain('【核心模块】')
    expect(appended.value).toContain('【业务术语】')
    expect(appended.value).toContain('【核心规则】')

    // Idempotent once all template headings are present
    expect(canApplyProjectBackgroundTemplate(appended.value)).toBe(false)
    expect(applyProjectBackgroundTemplate(appended.value)).toEqual({
      applied: false,
      value: appended.value,
      reason: 'already_present',
    })
  })

  it('collapses long backgrounds and slices UTF-16 surrogate pairs safely', () => {
    expect(isProjectBackgroundCollapsible('简短项目背景说明')).toBe(false)
    expect(isProjectBackgroundCollapsible('行\n'.repeat(7))).toBe(true)

    // Place a surrogate pair (🚀 = 2 UTF-16 units) straddling PROJECT_BACKGROUND_PREVIEW_CHARS - 1
    const prefix = '字'.repeat(PROJECT_BACKGROUND_PREVIEW_CHARS - 1)
    const longWithEmoji = `${prefix}🚀${'后续说明'.repeat(40)}`
    expect(isProjectBackgroundCollapsible(longWithEmoji)).toBe(true)

    const preview = buildProjectBackgroundPreview(longWithEmoji)
    expect(preview.endsWith('…')).toBe(true)
    // Verify no lone surrogate exists in preview
    for (let i = 0; i < preview.length; i += 1) {
      const code = preview.charCodeAt(i)
      if (code >= 0xd800 && code <= 0xdbff) {
        const low = preview.charCodeAt(i + 1)
        expect(low >= 0xdc00 && low <= 0xdfff).toBe(true)
        i += 1
      } else {
        expect(code < 0xdc00 || code > 0xdfff).toBe(true)
      }
    }
  })
})
