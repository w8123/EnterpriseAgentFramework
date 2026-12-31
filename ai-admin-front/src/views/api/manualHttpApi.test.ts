import { describe, expect, it } from 'vitest'
import { agentScanPrompt, buildManualPayload, emptyManualDraft, normalizeApiPath, parseCurl,
  schemaFromJsonText, syncPathParameters, tokenizeShell } from './manualHttpApi'

describe('manualHttpApi', () => {
  it('parses a browser "copy as cURL" GET and drops the token value', () => {
    const result = parseCurl(`curl 'https://erp.example.com/admin-api/erp/stock/page?pageNo=1&warehouseId=12&keyword=a' \\
      -H 'Authorization: Bearer eyJhbGciOi.secret' \\
      -H 'tenant-id: 1' --compressed`, '/admin-api')
    expect(result.draft.httpMethod).toBe('GET')
    expect(result.draft.path).toBe('/erp/stock/page')
    expect(result.draft.authMode).toBe('BEARER')
    expect(result.draft.parameters.map(p => [p.name, p.type])).toEqual([['pageNo', 'integer'], ['warehouseId', 'integer'], ['keyword', 'string']])
    expect(result.droppedSecrets).toContain('Bearer 令牌')
    expect(result.origin).toBe('https://erp.example.com')
    expect(JSON.stringify(result.draft)).not.toContain('secret')
  })

  it('turns a JSON body into a schema and infers POST', () => {
    const result = parseCurl(`curl "http://localhost:48080/admin-api/erp/customer/create" -H "Content-Type: application/json" -H "X-Api-Key: abc" --data-raw "{\\"name\\":\\"张三\\",\\"age\\":3,\\"vip\\":true,\\"tags\\":[\\"a\\"]}"`)
    expect(result.draft.httpMethod).toBe('POST')
    expect(result.draft.sideEffect).toBe('WRITE')
    expect(result.draft.authMode).toBe('API_KEY_HEADER')
    expect(result.draft.authHeaderName).toBe('X-Api-Key')
    expect(JSON.parse(result.draft.bodyText)).toEqual({ type: 'object', properties: { name: { type: 'string' }, age: { type: 'integer' },
      vip: { type: 'boolean' }, tags: { type: 'array', items: { type: 'string' } } } })
    expect(result.draft.bodyText).not.toContain('张三')
  })

  it('rejects non-curl input, multipart forms and unclosed quotes', () => {
    expect(() => parseCurl('wget http://a')).toThrow('curl')
    expect(() => parseCurl("curl -F 'file=@a.png' http://a/upload")).toThrow('multipart')
    expect(() => tokenizeShell("curl 'http://a")).toThrow('引号')
  })

  it('normalizes paths and keeps path parameters in sync', () => {
    expect(normalizeApiPath('https://h/admin-api/users/:id/?x=1', '/admin-api')).toBe('/users/{id}')
    const params = syncPathParameters('/orders/{orderId}/items/{itemId}', [
      { name: 'old', location: 'PATH', type: 'string', required: true, description: '' },
      { name: 'q', location: 'QUERY', type: 'string', required: false, description: '' }])
    expect(params.map(p => `${p.location}:${p.name}`)).toEqual(['PATH:orderId', 'PATH:itemId', 'QUERY:q'])
  })

  it('builds the payload and validates the API key header', () => {
    const draft = { ...emptyManualDraft(), httpMethod: 'POST' as const, path: 'orders/{id}', bodyText: '{"type":"object","properties":{"a":{"type":"string"}}}' }
    const payload = buildManualPayload(draft)
    expect(payload.path).toBe('/orders/{id}')
    expect(payload.parameters).toEqual([{ name: 'id', location: 'PATH', type: 'string', required: true }])
    expect(payload.requestBody?.schema).toEqual({ type: 'object', properties: { a: { type: 'string' } } })
    expect(() => buildManualPayload({ ...draft, authMode: 'API_KEY_HEADER', authHeaderName: 'bad header' })).toThrow('请求头')
    // an example object that merely has a "type" field is still an example
    expect(schemaFromJsonText('{"type":"customer","name":"x"}')).toEqual({ type: 'object',
      properties: { type: { type: 'string' }, name: { type: 'string' } } })
  })

  it('writes an agent prompt that names the MCP tool and the project', () => {
    const prompt = agentScanPrompt({ id: 7, name: '芋道 ERP', projectCode: 'yudao-erp' })
    expect(prompt).toContain('reachai_http_apis_upload')
    expect(prompt).toContain('reachai_catalog')
    expect(prompt).toContain('executor')
    expect(prompt).not.toContain('MCP 工具 reachai_http_apis_upload')
    expect(prompt).toContain('项目编号 7')
    expect(prompt).toContain('yudao-erp')
    expect(prompt).toContain('可选来源标签')
    expect(prompt).toContain('reachai_project_business_resources_get')
  })
})
