import { describe, expect, it } from 'vitest'
import {
  buildPromptReferenceToken,
  containsTemplateSyntax,
  evaluatePromptReferenceVersion,
  insertSnippetAtSelection,
  isValidPromptReferenceKey,
  parsePromptReferenceExpr,
  resolvePromptProductionVersion,
  sortPromptVersionsDesc,
  unwrapPromptApiRows,
} from './promptReference'

describe('promptReference utilities', () => {
  it('builds and parses fixed version, production, and bare prompt references consistently', () => {
    expect(buildPromptReferenceToken('order_refund_summary', { mode: 'version', version: 2 }))
      .toBe('{{prompt:order_refund_summary@v2}}')
    expect(buildPromptReferenceToken('order_refund_summary', { mode: 'production' }))
      .toBe('{{prompt:order_refund_summary@production}}')

    expect(parsePromptReferenceExpr('prompt:order_refund_summary@v2')).toEqual({
      promptKey: 'order_refund_summary',
      mode: 'version',
      version: 2,
      label: null,
      explicitLabel: false,
      raw: 'prompt:order_refund_summary@v2',
    })
    expect(parsePromptReferenceExpr(' prompt:order_refund_summary@production ')).toEqual({
      promptKey: 'order_refund_summary',
      mode: 'production',
      version: null,
      label: 'production',
      explicitLabel: true,
      raw: 'prompt:order_refund_summary@production',
    })
    // Pure {{prompt:key}} also represents production
    expect(parsePromptReferenceExpr('prompt:order_refund_summary')).toEqual({
      promptKey: 'order_refund_summary',
      mode: 'production',
      version: null,
      label: 'production',
      explicitLabel: false,
      raw: 'prompt:order_refund_summary',
    })

    expect(parsePromptReferenceExpr('prompt:order_refund_summary@staging')).toBeNull()
    expect(parsePromptReferenceExpr('prompt:order_refund_summary@v0')).toBeNull()
    expect(parsePromptReferenceExpr('prompt:中文标识@v1')).toBeNull()
    expect(parsePromptReferenceExpr('params.question')).toBeNull()
    expect(isValidPromptReferenceKey('refund.rules-v1')).toBe(true)
    expect(isValidPromptReferenceKey('中文标识')).toBe(false)
    expect(() => buildPromptReferenceToken('中文标识', { mode: 'version', version: 1 })).toThrow()
    expect(() => buildPromptReferenceToken('valid_key', { mode: 'version', version: 0 })).toThrow()
  })

  it('prefers non-empty systemTemplate over userTemplate and ignores dynamic variables outside the chosen snippet', () => {
    const result = evaluatePromptReferenceVersion({
      systemTemplate: '你是企业售后审核助手，请遵循标准口径回答。',
      userTemplate: '请处理订单 {{ orderNo }} 的退款申请',
      messagesTemplate: null,
    })
    expect(result).toEqual({
      supported: true,
      source: 'systemTemplate',
      content: '你是企业售后审核助手，请遵循标准口径回答。',
      reasonCode: null,
      reasonMessage: '',
    })
  })

  it('falls back to userTemplate when systemTemplate is empty or whitespace-only', () => {
    const result = evaluatePromptReferenceVersion({
      systemTemplate: '   \n\t  ',
      userTemplate: '请按条列出审批结论并附风险提示。',
      messagesTemplate: [],
    })
    expect(result).toEqual({
      supported: true,
      source: 'userTemplate',
      content: '请按条列出审批结论并附风险提示。',
      reasonCode: null,
      reasonMessage: '',
    })
  })

  it('rejects multi-turn templates whenever messagesTemplate is non-empty', () => {
    const result = evaluatePromptReferenceVersion({
      systemTemplate: '静态系统说明',
      userTemplate: '静态用户说明',
      messagesTemplate: [
        { role: 'system', content: '系统消息' },
        { role: 'user', content: '用户消息' },
      ],
    })
    expect(result.supported).toBe(false)
    expect(result.reasonCode).toBe('MULTI_TURN_UNSUPPORTED')
    expect(result.content).toBe('')
  })

  it('rejects snippets containing {{ or {% template syntax', () => {
    expect(containsTemplateSyntax('纯静态文本')).toBe(false)
    expect(containsTemplateSyntax('含变量 {{ orderNo }}')).toBe(true)
    expect(containsTemplateSyntax('含指令 {% if vip %}VIP{% endif %}')).toBe(true)

    const mustacheResult = evaluatePromptReferenceVersion({
      systemTemplate: '你是 {{ companyName }} 的客服助手。',
      userTemplate: '静态用户文本',
      messagesTemplate: null,
    })
    expect(mustacheResult.supported).toBe(false)
    expect(mustacheResult.source).toBe('systemTemplate')
    expect(mustacheResult.reasonCode).toBe('DYNAMIC_TEMPLATE_UNSUPPORTED')

    const nestedRefResult = evaluatePromptReferenceVersion({
      systemTemplate: '',
      userTemplate: '包含嵌套引用 {{prompt:other@v1}}',
      messagesTemplate: null,
    })
    expect(nestedRefResult.supported).toBe(false)
    expect(nestedRefResult.source).toBe('userTemplate')
    expect(nestedRefResult.reasonCode).toBe('DYNAMIC_TEMPLATE_UNSUPPORTED')

    const tagResult = evaluatePromptReferenceVersion({
      systemTemplate: null,
      userTemplate: '{% for item in items %}列出条目{% endfor %}',
      messagesTemplate: null,
    })
    expect(tagResult.supported).toBe(false)
    expect(tagResult.reasonCode).toBe('DYNAMIC_TEMPLATE_UNSUPPORTED')
  })

  it('rejects empty versions when both systemTemplate and userTemplate are blank', () => {
    const result = evaluatePromptReferenceVersion({
      systemTemplate: '  ',
      userTemplate: '',
      messagesTemplate: null,
    })
    expect(result.supported).toBe(false)
    expect(result.reasonCode).toBe('EMPTY_CONTENT')
  })

  it('resolves production label version, sorts versions descending, and inserts tokens at cursor selection', () => {
    expect(resolvePromptProductionVersion({ labels: { production: 1 } }, [
      { version: 2, labels: { production: 2, staging: 2 } },
      { version: 1, labels: { production: 2 } },
    ])).toBe(2)
    expect(resolvePromptProductionVersion({ labels: { staging: 2 } }, [
      { version: 2, labels: { staging: 2 } },
    ])).toBeNull()

    expect(sortPromptVersionsDesc([{ version: 1 }, { version: 3 }, { version: 2 }]).map((v) => v.version))
      .toEqual([3, 2, 1])

    expect(insertSnippetAtSelection('查询订单状态', '{{prompt:refund_rules@v2}}', 2, 4)).toEqual({
      text: '查询{{prompt:refund_rules@v2}}状态',
      caret: 2 + '{{prompt:refund_rules@v2}}'.length,
    })
    expect(insertSnippetAtSelection('原有内容', '{{prompt:refund_rules@production}}', null, null)).toEqual({
      text: '原有内容{{prompt:refund_rules@production}}',
      caret: '原有内容{{prompt:refund_rules@production}}'.length,
    })

    expect(unwrapPromptApiRows([{ id: 1 }])).toEqual([{ id: 1 }])
    expect(unwrapPromptApiRows({ data: [{ id: 2 }] })).toEqual([{ id: 2 }])
    expect(unwrapPromptApiRows(null)).toEqual([])
  })
})
