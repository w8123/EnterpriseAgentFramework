import { describe, expect, it } from 'vitest'
import { findAiPromptScenario, renderAiExamples } from '@/components/ai-access/aiPromptScenarios'
import { autoTemplate, emptyField, fieldsOf, parseConditions, structureError, templatePreview } from './indexModel'
import { languages, sdkExamples } from './sdkExamples'

const name = { ...emptyField(), name: 'name', label: '物料名', semantic: true, keyword: true }
const count = { ...emptyField(), name: 'count', label: '库存', type: 'number' as const, filterable: true }
const date = { ...emptyField(), name: 'due', type: 'date' as const, filterable: true }
const enabled = { ...emptyField(), name: 'enabled', type: 'boolean' as const, filterable: true }
const fields = [name, count, date, enabled]

describe('业务数据索引结构与检索约束', () => {
  it('自动模板只组合语义字段，示例文本使用实际字段，手写模板允许默认值', () => {
    expect(structureError(fields, '')).toBe('')
    expect(structureError(fields, '{name|未命名}')).toBe('')
    expect(autoTemplate(fields)).toBe('物料名：{name}')
    expect(templatePreview('物料 {name}', fields)).toBe('物料 示例物料名')
    expect(fieldsOf(JSON.stringify({ fields }))).toEqual(fields)
    expect(fieldsOf('invalid')).toEqual([])
  })

  it('阻止大小写重复、无效字段、权重和非法模板', () => {
    expect(structureError([name, { ...name, name: 'Name' }], '')).toContain('重复')
    expect(structureError([count], '')).toContain('语义')
    expect(structureError([{ ...count, semantic: true }], '')).toContain('文本')
    expect(structureError([{ ...name, weight: 1.00001 }], '')).toContain('权重')
    expect(structureError([{ ...name, type: 'constructor' as typeof name.type }], '')).toContain('类型')
    expect(structureError(fields, '{count}')).toContain('语义字段')
    expect(structureError(fields, '{name')).toContain('字段名')
  })

  it('过滤值按声明类型编码，不接受无效日期和未授权的过滤字段', () => {
    expect(parseConditions([
      { field: 'count', op: 'IN', raw: '0，2,5' }, { field: 'enabled', op: 'EQ', raw: 'false' },
      { field: 'due', op: 'GTE', raw: '2024-02-29' },
    ], fields)).toEqual([
      { field: 'count', op: 'IN', value: [0, 2, 5] }, { field: 'enabled', op: 'EQ', value: false },
      { field: 'due', op: 'GTE', value: '2024-02-29' },
    ])
    expect(() => parseConditions([{ field: 'due', op: 'EQ', raw: '2025-02-29' }], fields)).toThrow('日期')
    expect(() => parseConditions([{ field: 'name', op: 'EQ', raw: '笔' }], fields)).toThrow('可过滤')
    expect(() => parseConditions([{ field: 'enabled', op: 'GTE', raw: 'true' }], fields)).toThrow('匹配方式')
  })

  it.each(languages)('%s 使用当前索引字段、版本化删除与员工可见性回调', language => {
    const code = sdkExamples(language, 'materials', fields)
    expect(code.sync).toContain('materials')
    for (const field of fields) expect(code.sync).toContain('"' + field.name + '"')
    expect(code.search).toMatch(/search_?visible/i)
    expect(code.remove).toMatch(/delete.*"M-1", 2/i)
  })

  it('AI 交接示例绑定目标项目、租户、索引与语言，不要求在提示词中提供密钥', () => {
    const scenario = findAiPromptScenario('biz-index-manage')!
    const text = renderAiExamples(scenario, { projectCode: 'erp', tenantId: 'cn', indexCode: 'items', language: 'Java' })
      .map(item => item.description).join('\n')
    expect(text).toContain('项目 erp（租户 cn）')
    expect(text).toContain('索引 items')
    expect(text).toContain('Java SDK')
    expect(text).not.toMatch(/secret|token|appKey/i)
  })
})
