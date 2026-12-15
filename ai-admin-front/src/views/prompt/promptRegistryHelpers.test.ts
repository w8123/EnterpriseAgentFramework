import { describe, expect, it } from 'vitest'
import {
  buildDefaultVariablesSchema,
  buildPromptSdkSnippets,
  buildSamplePromptVariables,
  extractPromptPlaceholders,
  promptLabelTagType,
} from './promptRegistryHelpers'

describe('promptRegistryHelpers', () => {
  it('extracts unique placeholders in appearance order across system, user, and message templates', () => {
    const placeholders = extractPromptPlaceholders(
      '你是 {{ tenantName }} 的客服专员，遵循 {{ policyLevel }} 规范。',
      '订单 {{ order.orderNo }}（租户 {{ tenantName }}）申请退款 {{ order.amount }} 元。',
      [{ role: 'assistant', content: '补充说明：{{ extraHint }}' }],
    )
    expect(placeholders).toEqual(['tenantName', 'policyLevel', 'order.orderNo', 'order.amount', 'extraHint'])
  })

  it('builds default JSON Schema and nested sample variables from schema and dotted placeholders', () => {
    const schema = buildDefaultVariablesSchema(['customerName', 'order.orderNo', 'order.amount'])
    expect(schema).toEqual({
      type: 'object',
      properties: {
        customerName: { type: 'string' },
        order: { type: 'string' },
      },
      required: ['customerName', 'order'],
    })

    const sample = buildSamplePromptVariables({
      systemTemplate: '客户 {{ customerName }}',
      userTemplate: '订单 {{ order.id }} 金额 {{ amount }}',
      messagesTemplate: null,
      variablesSchema: {
        type: 'object',
        properties: {
          amount: { type: 'number', default: 199.5 },
          urgent: { type: 'boolean' },
        },
      },
    })
    expect(sample).toEqual({
      amount: 199.5,
      urgent: true,
      customerName: '示例_customerName',
      order: { id: '示例_id' },
    })
  })

  it('maps environment label tag types and generates Java, Python, and TypeScript SDK snippets', () => {
    expect(promptLabelTagType('production')).toBe('success')
    expect(promptLabelTagType('staging')).toBe('warning')
    expect(promptLabelTagType('canary')).toBe('primary')
    expect(promptLabelTagType('custom')).toBe('info')

    const snippets = buildPromptSdkSnippets({
      promptKey: 'refund_audit',
      label: 'staging',
      sampleVariables: { orderNo: 'ORD-1001' },
    })
    expect(snippets.java).toContain('renderPrompt(')
    expect(snippets.java).toContain('"refund_audit", vars, "staging"')
    expect(snippets.python).toContain('await reach_ai.resources.render_prompt(')
    expect(snippets.python).toContain('label="staging"')
    expect(snippets.node).toContain('await reachAi.resources.renderPrompt("refund_audit"')
    expect(snippets.node).toContain('label: "staging"')
  })
})
