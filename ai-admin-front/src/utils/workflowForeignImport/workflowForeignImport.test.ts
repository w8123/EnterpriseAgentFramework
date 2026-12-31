import { readFileSync } from 'fs'
import { resolve } from 'path'
import { describe, expect, it } from 'vitest'
import { convertForeignWorkflow } from './index'
import { convertDifyDsl } from './dify'

const fixture = (name: string) => readFileSync(resolve(__dirname, '__fixtures__', name), 'utf8')

type GraphNode = { id: string; type: string; name?: string; config: Record<string, unknown>; errorPolicy?: { strategy?: string; defaultOutput?: Record<string, unknown> } }
type GraphEdge = { from: string; to: string; condition: string }

function graph(result: NonNullable<ReturnType<typeof convertForeignWorkflow>>) {
  const spec = result.graphSpec as { schemaVersion: number; nodes: GraphNode[]; edges: GraphEdge[]; entryNodeId: string; exitNodeIds: string[] }
  const byName = (name: string) => {
    const node = spec.nodes.find((item) => item.name === name)
    if (!node) throw new Error(`missing ${name}: ${spec.nodes.map((item) => item.name).join(',')}`)
    return node
  }
  return { spec, byName, out: (id: string) => spec.edges.filter((edge) => edge.from === id) }
}

describe('Dify DSL import', () => {
  const result = convertForeignWorkflow(fixture('dify-chatflow.yml'), 'kefu.yml')!

  function importAssigner(data: Record<string, unknown>) {
    const converted = convertDifyDsl({
      workflow: { graph: { nodes: [
        { id: 's', data: { type: 'start', title: '开始' } },
        { id: 'a', data: { type: 'assigner', title: '更新状态', ...data } },
      ], edges: [{ source: 's', target: 'a' }] } },
    })
    return graph(converted).byName('更新状态').config
  }

  it('keeps all ordered Dify sets including repeated targets, reads and JSON values', () => {
    const config = importAssigner({ items: [
      { variable_selector: ['conversation', 'n'], operation: 'over-write', input_type: 'constant', value: 0 },
      { variable_selector: ['conversation', 'previous'], operation: 'overwrite', input_type: 'variable', value: ['conversation', 'n'] },
      { variable_selector: ['conversation', 'n'], operation: 'set', input_type: 'constant', value: [false, null] },
    ] })
    expect(config).not.toHaveProperty('assignments')
    expect(config.operations).toEqual([
      { target: 'conversation.n', operator: 'set', value: 0 },
      { target: 'conversation.previous', operator: 'set', value: 'conversation.n' },
      { target: 'conversation.n', operator: 'set', value: [false, null] },
    ])
  })

  it('maps Dify arithmetic and supports a single write with input and target selectors', () => {
    expect(importAssigner({ items: [
      { variable_selector: ['conversation', 'n'], operation: 'set', input_type: 'constant', value: 1 },
      { variable_selector: ['conversation', 'n'], operation: 'add', input_type: 'constant', value: '2' },
      { variable_selector: ['conversation', 'n'], operation: 'subtract', input_type: 'constant', value: '1' },
    ] }).operations).toEqual([
      { target: 'conversation.n', operator: 'set', value: 1 },
      { target: 'conversation.n', operator: 'increment', value: 2 },
      { target: 'conversation.n', operator: 'decrement', value: 1 },
    ])
    expect(importAssigner({ assigned_variable_selector: ['conversation', 'n'],
      write_mode: 'over-write', input_variable_selector: ['s', 'count'] }).operations)
      .toEqual([{ target: 'conversation.n', operator: 'set', value: 'params.count' }])
  })

  it.each([
    { items: 'broken' }, { items: [] }, { items: [null] },
    { items: [{ variable_selector: [], operation: 'clear' }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: 'unknown', input_type: 'constant', value: 1 }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: 'set', input_type: 'variable', value: [] }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: '+=', input_type: 'constant', value: false }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: 'set', input_type: 'constant' }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: 'clear' }, { operation: 'set', value: ['s', 'count'] }] },
    { items: [{ variable_selector: ['conversation', 'n'], operation: 'clear' }], assigned_variable_selector: ['conversation', 'n'] },
  ])('refuses invalid Dify writes without dropping or replacing a step %#', data => {
    expect(() => importAssigner(data)).toThrow(/VARIABLE_ASSIGN/)
  })

  it('builds a GraphSpec v2 draft with the app name', () => {
    expect(result.name).toBe('客服助手')
    expect(result.report.sourceLabel).toBe('Dify Chatflow')
    const { spec } = graph(result)
    expect(spec.schemaVersion).toBe(2)
    expect(spec.nodes.map((node) => node.type)).toEqual(expect.arrayContaining([
      'USER_INPUT', 'INTENT_CLASSIFIER', 'KNOWLEDGE_RETRIEVAL', 'LLM', 'PARAMETER_EXTRACT', 'IF_ELSE', 'HTTP_REQUEST', 'CODE', 'VARIABLE_AGGREGATOR', 'TOOL', 'ANSWER',
    ]))
    expect(spec.nodes.some((node) => node.name === '')).toBe(false)
  })

  it('rewrites Dify variable references', () => {
    const { byName } = graph(result)
    const llm = JSON.stringify(byName('回答产品问题').config)
    expect(llm).toContain('{{ nodeOutput.knowledge_retrieval_1711528917469 }}')
    expect(llm).toContain('{{ params.level }}')
    expect(llm).toContain('{{ input.message }}')
    expect(JSON.stringify(byName('查订单').config)).toContain('{{ nodeOutput.parameter_extractor_1711528919501.order_no }}')
    expect(byName('汇总').type).toBe('VARIABLE_AGGREGATOR')
    expect(byName('汇总').config).toMatchObject({ aggregateMode: 'first_non_empty' })
    expect(JSON.stringify(byName('回复订单').config)).toContain('{{ nodeOutput.agg1 }}')
  })

  it('binds each imported start field to its own named input', () => {
    const { byName } = graph(result)
    const start = byName('开始')
    const fields = start.config.fields as Array<{ name: string; source?: string }>
    expect(fields.length).toBeGreaterThan(0)
    for (const field of fields) expect(field.source).toBe(`input.${field.name}`)
  })

  it('preserves failure edges and typed default outputs', () => {
    const node = (id: string, type: string, extra: Record<string, unknown> = {}): { id: string; data: Record<string, unknown> } => ({ id, data: { type, title: id, ...extra } })
    const input = {
      app: { name: 'test', mode: 'workflow' },
      workflow: { graph: {
        nodes: [node('start', 'start'), node('code', 'code', {
          code_language: 'javascript', code: 'function main() { throw new Error("bad") }',
          error_strategy: 'fail-branch',
        }), node('good', 'end'), node('bad', 'end')],
        edges: [{ source: 'start', target: 'code' }, { source: 'code', target: 'good', sourceHandle: 'source' },
          { source: 'code', target: 'bad', sourceHandle: 'fail-branch' }],
      } },
    }
    const failed = graph(convertDifyDsl(input))
    const code = failed.byName('code')
    expect(code.errorPolicy?.strategy).not.toBe('CONTINUE')
    expect(failed.out(code.id).map((edge) => edge.condition)).toContain('error')

    input.workflow.graph.nodes[1].data.error_strategy = 'default-value'
    Object.assign(input.workflow.graph.nodes[1].data, { default_value: [
      { key: 'text', type: 'string', value: 'fallback' },
      { key: 'count', type: 'number', value: '2' },
      { key: 'items', type: 'array[number]', value: '[1,2]' },
    ] })
    const fallback = graph(convertDifyDsl(input)).byName('code')
    expect(fallback.errorPolicy).toMatchObject({ strategy: 'CONTINUE', defaultOutput: { text: 'fallback', count: 2, items: [1, 2] } })
  })

  it('rejects fallback shapes that cannot preserve the source output semantics', () => {
    const input = { app: { name: 'test', mode: 'workflow' }, workflow: { graph: { nodes: [
      { id: 's', data: { type: 'start', title: 'start' } },
      { id: 'llm', data: { type: 'llm', title: 'llm', error_strategy: 'default-value',
        default_value: [{ key: 'text', type: 'string', value: 'fallback' }] } },
      { id: 'e', data: { type: 'end', title: 'end' } },
    ], edges: [{ source: 's', target: 'llm' }, { source: 'llm', target: 'e' }] } } }
    expect(() => convertDifyDsl(input)).toThrow(/默认值错误处理暂不能安全转换/)
  })

  it('maps classifier and if-else handles to routes', () => {
    const { byName, out } = graph(result)
    const classifier = byName('问题分类')
    expect(out(classifier.id).map((edge) => edge.condition).sort()).toEqual(['route:1', 'route:2'])
    const ifNode = byName('有订单号吗')
    expect(out(ifNode.id).map((edge) => edge.condition).sort()).toEqual(['else', 'route:true'])
  })

  it('rejects oversized fan-out without discarding or reordering branches', () => {
    const many = Array.from({ length: 9 }, (_, index) => String(index))
    expect(() => convertDifyDsl({ workflow: { graph: {
      nodes: [{ id: 's', data: { type: 'start' } }, ...many.map(id => ({ id, data: { type: 'end' } }))],
      edges: many.map(target => ({ source: 's', target })),
    } } })).toThrow('并行分支')
  })

  it('preserves ordered messages and rejects unrepresentable roles', () => {
    const convert = (roles: string[]) => convertDifyDsl({ workflow: { graph: {
      nodes: [{ id: 's', data: { type: 'start' } }, { id: 'a', data: { type: 'llm', title: '多轮',
        prompt_template: roles.map((role, i) => ({ role, text: 'T' + i })) } }],
      edges: [{ source: 's', target: 'a' }],
    } } })
    const roles = ['system', 'user', 'assistant', 'user']
    expect(graph(convert(roles)).byName('多轮').config.messages)
      .toMatchObject(roles.map((role, i) => ({ role, content: 'T' + i })))
    expect(() => convert(['tool'])).toThrow('提示词角色')
  })

  it('keeps parallel branches and never imports secrets', () => {
    const { byName, out } = graph(result)
    const http = byName('查订单')
    expect(out(http.id).map(edge => edge.to)).toEqual([byName('整理订单').id, byName('发飞书通知').id])
    expect(out(byName('整理订单').id).map(edge => edge.to)).toEqual([byName('汇总').id])
    expect(result.report.remarks.join()).not.toContain('依次执行')
    expect(JSON.stringify(result.graphSpec)).not.toContain('secret-should-not-import')
    const tool = byName('发飞书通知')
    expect(out(tool.id).map((edge) => edge.to)).toEqual([byName('汇总').id])
  })

  it('reports placeholders the author has to finish', () => {
    const todo = result.report.notes.filter((note) => note.level === 'todo').map((note) => note.node)
    expect(todo).toEqual(expect.arrayContaining(['查产品知识', '发飞书通知']))
    expect(result.report.placeholders).toBe(todo.length)
  })

  it('turns an iteration into a FOREACH loop', () => {
    const loopResult = convertForeignWorkflow(fixture('dify-iteration.yml'), 'a.yml')!
    const { byName, spec } = graph(loopResult)
    const loop = byName('逐句翻译')
    expect(loop.type).toBe('LOOP')
    expect(loop.config).toMatchObject({ mode: 'FOREACH', collection: 'params.lines', parallelism: 4, bodyNodeIds: ['tr'], bodyEntry: 'tr', bodyExit: 'tr' })
    expect(JSON.stringify(byName('翻译').config)).toContain('{{ var.item }}')
    expect(JSON.stringify(byName('结束').config)).toContain('var.it_results')
    expect(spec.edges.some((edge) => edge.to === 'tr' || edge.from === 'tr')).toBe(false)
  })

  it('explains apps without a workflow graph', () => {
    expect(() => convertForeignWorkflow('app:\n  mode: agent-chat\n  name: x\nkind: app\nversion: 0.1.5\n', 'a.yml')).toThrow(/Agent/)
  })

  it('imports structured LLM schema, contextVariables, assigner operations, intermediate answers, and native template filters', () => {
    const input = {
      app: { name: '高级审批流', mode: 'advanced-chat' },
      workflow: {
        graph: {
          nodes: [
            { id: 's', data: { type: 'start', title: '开始', variables: [{ variable: 'items', label: '列表', type: 'array[string]', required: true }] } },
            {
              id: 'l1',
              data: {
                type: 'llm',
                title: '结构化分析',
                context: { enabled: true, variable_selector: ['s', 'items'] },
                structured_output_enabled: true,
                structured_output: {
                  schema: {
                    type: 'object',
                    properties: {
                      risk: { type: 'string', description: '风险等级' },
                      score: { type: 'integer', description: '风险分数' },
                    },
                    required: ['risk'],
                  },
                },
                prompt_template: [{ role: 'user', text: '分析 {{#context#}}' }],
              },
            },
            {
              id: 'a1',
              data: {
                type: 'assigner',
                title: '更新状态',
                items: [
                  { variable_selector: ['conversation', 'tags'], operation: 'append', input_type: 'constant', value: 'reviewed' },
                  { variable_selector: ['conversation', 'retries'], operation: '+=', input_type: 'constant', value: '2' },
                  { variable_selector: ['conversation', 'scratch'], operation: 'clear', input_type: 'constant', value: '' },
                ],
              },
            },
            {
              id: 't1',
              data: {
                type: 'template-transform',
                title: '格式化模板',
                variables: [{ variable: 'list', value_selector: ['s', 'items'] }],
                template: '{% if list %}{{ list | join(\', \') }}{% else %}空{% endif %}',
              },
            },
            { id: 'mid', data: { type: 'answer', title: '中间提示', answer: '风险：{{#l1.structured_output.risk#}}' } },
            { id: 'fin', data: { type: 'answer', title: '最终回复', answer: '{{#t1.output#}}' } },
          ],
          edges: [
            { source: 's', target: 'l1' },
            { source: 'l1', target: 'a1' },
            { source: 'a1', target: 't1' },
            { source: 't1', target: 'mid' },
            { source: 'mid', target: 'fin' },
          ],
        },
      },
    }
    const converted = convertDifyDsl(input)
    const { byName } = graph(converted)

    const llm = byName('结构化分析')
    expect(llm.config.outputFormat).toBe('json')
    expect(llm.config.structuredOutput).toBe(true)
    expect(llm.config.strictJsonSchema).toBe(true)
    expect(llm.config.contextVariables).toEqual(['params.items'])
    expect(llm.config.outputSchema).toEqual([
      { name: 'risk', type: 'string', required: true, description: '风险等级' },
      { name: 'score', type: 'integer', required: false, description: '风险分数' },
    ])

    const assign = byName('更新状态')
    expect(assign.config.operations).toEqual([
      { target: 'conversation.tags', operator: 'append', value: 'reviewed' },
      { target: 'conversation.retries', operator: 'increment', value: 2 },
      { target: 'conversation.scratch', operator: 'clear' },
    ])

    const tpl = byName('格式化模板')
    expect(tpl.config.template).toBe("{% if params.items %}{{ params.items | join:', ' }}{% else %}空{% endif %}")
    expect(converted.report.notes.find((n) => n.node === '格式化模板')?.level).toBe('ok')

    const mid = byName('中间提示')
    expect(mid.config.continueAfterAnswer).toBe(true)
    expect(mid.config.template).toBe('风险：{{ nodeOutput.l1.risk }}')

    const fin = byName('最终回复')
    expect(fin.config.continueAfterAnswer).toBeUndefined()
  })

  it('imports Dify document-extractor and LLM vision natively', () => {
    const input = {
      app: { name: '票据多模态审核', mode: 'workflow' },
      workflow: {
        graph: {
          nodes: [
            { id: 's', data: { type: 'start', title: '开始', variables: [{ variable: 'doc', label: '文档', type: 'file', required: true }, { variable: 'img', label: '图片', type: 'file', required: true }] } },
            { id: 'de', data: { type: 'document-extractor', title: '解析单据', variable_selector: ['s', 'doc'] } },
            {
              id: 'vl',
              data: {
                type: 'llm',
                title: '视觉核验',
                vision: { enabled: true, configs: { variable_selector: ['s', 'img'] } },
                prompt_template: [{ role: 'user', text: '对照文档 {{#de.text#}} 审核图片' }],
              },
            },
            { id: 'e', data: { type: 'end', title: '结束', outputs: [{ variable: 'result', value_selector: ['vl', 'text'] }] } },
          ],
          edges: [
            { source: 's', target: 'de' },
            { source: 'de', target: 'vl' },
            { source: 'vl', target: 'e' },
          ],
        },
      },
    }
    const converted = convertDifyDsl(input)
    const { byName } = graph(converted)
    const doc = byName('解析单据')
    expect(doc.type).toBe('DOCUMENT_EXTRACT')
    expect(doc.config).toMatchObject({ sourceExpression: 'params.doc', format: 'text' })

    const vlm = byName('视觉核验')
    expect(vlm.config.visionEnabled).toBe(true)
    expect(vlm.config.visionInputs).toEqual(['params.img'])
    expect(converted.report.placeholders).toBe(0)
  })

  it('imports Dify HTTP form-data and x-www-form-urlencoded bodies natively', () => {
    const input = {
      app: { name: '表单上传测试', mode: 'workflow' },
      workflow: {
        graph: {
          nodes: [
            { id: 's', data: { type: 'start', title: '开始', variables: [{ variable: 'doc', label: '文件', type: 'file', required: true }] } },
            {
              id: 'h1',
              data: {
                type: 'http-request',
                title: '表单登录',
                method: 'post',
                url: 'https://auth.example.com/token',
                body: { type: 'x-www-form-urlencoded', data: [{ key: 'grant_type', value: 'client_credentials' }] },
              },
            },
            {
              id: 'h2',
              data: {
                type: 'http-request',
                title: '上传附件',
                method: 'post',
                url: 'https://api.example.com/files',
                body: { type: 'form-data', data: [{ key: 'file', value: '{{#s.doc#}}' }] },
              },
            },
            { id: 'e', data: { type: 'end', title: '结束', outputs: [] } },
          ],
          edges: [
            { source: 's', target: 'h1' },
            { source: 'h1', target: 'h2' },
            { source: 'h2', target: 'e' },
          ],
        },
      },
    }
    const converted = convertDifyDsl(input)
    const { byName } = graph(converted)
    expect(byName('表单登录').config.bodyType).toBe('form-urlencoded')
    expect(byName('上传附件').config.bodyType).toBe('form-data')
  })

  it('imports Dify python3 code nodes natively as Python CODE without placeholder stub', () => {
    const input = {
      app: { name: 'Python 处理流', mode: 'workflow' },
      workflow: {
        graph: {
          nodes: [
            { id: 's', data: { type: 'start', title: '开始', variables: [{ variable: 'text', label: '文本', type: 'string', required: true }] } },
            {
              id: 'py1',
              data: {
                type: 'code',
                title: 'Python 清洗',
                code_language: 'python3',
                variables: [{ variable: 'raw_text', value_selector: ['s', 'text'] }],
                code: 'def main(raw_text: str) -> dict:\n    return {"cleaned": raw_text.strip().upper()}',
              },
            },
            { id: 'e', data: { type: 'end', title: '结束', outputs: [{ variable: 'out', value_selector: ['py1', 'cleaned'] }] } },
          ],
          edges: [
            { source: 's', target: 'py1' },
            { source: 'py1', target: 'e' },
          ],
        },
      },
    }
    const converted = convertDifyDsl(input)
    const { byName } = graph(converted)
    const py = byName('Python 清洗')
    expect(py.type).toBe('CODE')
    expect(py.config.language).toBe('python')
    expect(String(py.config.code)).toContain('def main(raw_text: str)')
    expect(py.config.inputs).toEqual({ raw_text: 'params.text' })
    expect(converted.report.placeholders).toBe(0)
  })

  it('imports Dify conversation_variables natively into GraphSpec and clamps HTTP timeoutMs to 120000', () => {
    const input = {
      app: { name: '多轮对话状态流', mode: 'advanced-chat' },
      workflow: {
        conversation_variables: [
          { name: 'turn_count', value_type: 'integer', value: 0, description: '对话轮数' },
          { name: 'customer_tier', value_type: 'string', value: 'standard' },
          { name: 'hidden_token', value_type: 'secret', value: 'do-not-import' },
        ],
        graph: {
          nodes: [
            { id: 's', data: { type: 'start', title: '开始', variables: [] } },
            {
              id: 'h_slow',
              data: {
                type: 'http-request',
                title: '慢接口',
                method: 'get',
                url: 'https://api.example.com/check?tier={{#conversation.customer_tier#}}',
                timeout: { max_read_timeout: 360 },
              },
            },
            {
              id: 'a_conv',
              data: {
                type: 'assigner',
                title: '累加轮数',
                items: [
                  { variable_selector: ['conversation', 'turn_count'], operation: '+=', input_type: 'constant', value: '1' },
                ],
              },
            },
            { id: 'ans', data: { type: 'answer', title: '回复', answer: '第 {{#conversation.turn_count#}} 轮' } },
          ],
          edges: [
            { source: 's', target: 'h_slow' },
            { source: 'h_slow', target: 'a_conv' },
            { source: 'a_conv', target: 'ans' },
          ],
        },
      },
    }
    const converted = convertDifyDsl(input)
    const { spec, byName } = graph(converted)
    expect((spec as unknown as { conversationVariables?: unknown }).conversationVariables).toEqual([
      { name: 'turn_count', type: 'integer', defaultValue: 0, description: '对话轮数' },
      { name: 'customer_tier', type: 'string', defaultValue: 'standard' },
    ])
    expect(JSON.stringify(spec)).not.toContain('do-not-import')
    expect(byName('慢接口').config.timeoutMs).toBe(120000)
    expect(byName('慢接口').config.url).toBe('https://api.example.com/check?tier={{ conversation.customer_tier }}')
    expect(byName('累加轮数').config.operations).toEqual([
      { target: 'conversation.turn_count', operator: 'increment', value: 1 },
    ])
    expect(byName('回复').config.template).toBe('第 {{ conversation.turn_count }} 轮')
  })
})

describe('n8n import', () => {
  const result = convertForeignWorkflow(fixture('n8n-webhook.json'), 'flow.json')!

  it('converts nodes and skips model sub-nodes, notes and no-ops', () => {
    expect(result.name).toBe('工单分派')
    const { spec } = graph(result)
    const names = spec.nodes.map((node) => node.name)
    expect(names).not.toContain('OpenAI Chat Model')
    expect(names).not.toContain('Sticky Note')
    expect(names).not.toContain('No Operation')
    expect(names).toEqual(expect.arrayContaining(['Webhook', 'Edit Fields', 'If', 'Create Issue', 'AI Agent', 'Slack', 'Respond']))
  })

  it('rewrites $json references and collects webhook fields', () => {
    const { byName } = graph(result)
    const set = byName('Edit Fields')
    expect(JSON.stringify(set.config)).toContain('params.title')
    const input = byName('Webhook')
    expect(JSON.stringify(input.config)).toContain('"title"')
    const fields = input.config.fields as Array<{ name: string; source?: string }>
    for (const field of fields) expect(field.source).toBe(`input.${field.name}`)
    const ifNode = byName('If')
    expect(JSON.stringify(ifNode.config)).toContain(`nodeOutput.${set.id}.priority`)
    expect(JSON.stringify(byName('Respond').config)).toContain(`nodeOutput.${byName('Create Issue').id}.parsedBody.key`)
    expect(JSON.stringify(byName('Slack').config)).toContain(`nodeOutput.${byName('AI Agent').id}`)
  })

  it('uses filtered items downstream and preserves n8n message roles', () => {
    const nodes = [
      { name: 'Start', type: 'n8n-nodes-base.manualTrigger', parameters: {} },
      { name: 'Filter', type: 'n8n-nodes-base.filter', parameters: {} },
      { name: 'Limit', type: 'n8n-nodes-base.limit', parameters: { maxItems: 1 } },
      { name: 'Chat', type: '@n8n/n8n-nodes-langchain.chainLlm', parameters: {
        messages: { messageValues: [
          { type: 'SystemMessagePromptTemplate', message: 'S' },
          { type: 'HumanMessagePromptTemplate', message: 'U' },
          { type: 'AIMessagePromptTemplate', message: 'A' },
        ] }, text: 'Q',
      } },
    ].map((node, i) => ({ ...node, id: String(i), typeVersion: 1, position: [i * 200, 0] }))
    const connections = Object.fromEntries(nodes.slice(1).map((node, i) =>
      [nodes[i].name, { main: [[{ node: node.name, type: 'main', index: 0 }]] }]))
    const { byName } = graph(convertForeignWorkflow(JSON.stringify({ nodes, connections }), 'filtered.json')!)
    expect(byName('Limit').config.source).toBe('nodeOutput.' + byName('Filter').id + '.items')
    expect(byName('Chat').config.messages).toMatchObject([
      { role: 'system', content: 'S' }, { role: 'user', content: 'U' },
      { role: 'assistant', content: 'A' }, { role: 'user', content: 'Q' },
    ])
  })

  it('bridges the no-op and maps if outputs', () => {
    const { byName, out } = graph(result)
    expect(out(byName('Create Issue').id).map((edge) => edge.to)).toEqual([byName('Respond').id])
    expect(out(byName('If').id).map((edge) => edge.condition).sort()).toEqual(['else', 'route:true'])
  })

  it('flags untranslatable expressions and app nodes', () => {
    const set = result.report.notes.find((note) => note.node === 'Edit Fields')!
    expect(set.level).toBe('review')
    const slack = result.report.notes.find((note) => note.node === 'Slack')!
    expect(slack.level).toBe('todo')
  })

  it('preserves n8n stickyNote and Dify custom-note as canvas sticky notes outside GraphSpec', () => {
    const n8nNotes = (result.canvas?.notes || []) as Array<{ text?: string }>
    expect(n8nNotes.some((n) => n.text?.includes('说明'))).toBe(true)

    const difyResult = convertForeignWorkflow(fixture('dify-chatflow.yml'), 'chatflow.yml')!
    const difyNotes = (difyResult.canvas?.notes || []) as Array<{ id?: string; text?: string }>
    expect(difyNotes.length).toBeGreaterThan(0)
    expect(difyNotes.some((n) => n.id === 'note1')).toBe(true)
  })

  it('returns null for ReachAI files', () => {
    expect(convertForeignWorkflow(JSON.stringify({ format: 'reachai-workflow', version: 1 }), 'a.json')).toBeNull()
  })

  it('clamps n8n httpRequest timeoutMs to 120000', () => {
    const n8nInput = JSON.stringify({
      name: 'Timeout Clamp Flow',
      nodes: [
        { id: '1', name: 'Start', type: 'n8n-nodes-base.manualTrigger', typeVersion: 1, position: [0, 0], parameters: {} },
        {
          id: '2',
          name: 'Slow HTTP',
          type: 'n8n-nodes-base.httpRequest',
          typeVersion: 4,
          position: [200, 0],
          parameters: { method: 'GET', url: 'https://api.example.com/slow', options: { timeout: 300000 } },
        },
      ],
      connections: {
        Start: { main: [[{ node: 'Slow HTTP', type: 'main', index: 0 }]] },
      },
    })
    const imported = convertForeignWorkflow(n8nInput, 'slow.json')!
    const { byName } = graph(imported)
    expect(byName('Slow HTTP').config.timeoutMs).toBe(120000)
  })
})
