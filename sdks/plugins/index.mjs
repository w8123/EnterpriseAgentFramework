import { createHash } from 'node:crypto'

function validTool(body) {
  const example = body.example
  return Object.keys(body).every(k => ['runtime', 'code', 'example', 'output'].includes(k)) &&
    body.runtime === 'javascript' && ['number', 'boolean', 'string'].includes(body.output) &&
    typeof body.code === 'string' && body.code.trim() && body.code.length <= 12000 && !body.code.includes('\0') &&
    example && typeof example === 'object' && !Array.isArray(example) && Object.keys(example).length <= 24 &&
    Buffer.byteLength(JSON.stringify(example)) <= 8192 && Object.entries(example).every(([key, value]) =>
      /^[a-zA-Z][a-zA-Z0-9_]{0,47}$/.test(key) &&
      !/^(constructor|prototype|authorization|cookie|password|secret|api_?key|access_?token|clientsecret|credentialref|scriptapproved|sandboxapproved|skillsnapshot|notifywebhooksecret)$/i.test(key) &&
      (typeof value === 'string' || typeof value === 'boolean' || Number.isFinite(value)))
}

/** Native development API. Only the resulting data document crosses into Control. */
export function packPlugin({ id, name, description, version, contributes }) {
  if (!/^[a-z][a-z0-9-]{0,39}\.[a-z][a-z0-9-]{0,39}$/.test(id ?? '')) throw Error('Expected publisher.name')
  if (!/^(0|[1-9]\d{0,7})(\.(0|[1-9]\d{0,7})){2}$/.test(version ?? '')) throw Error('Expected x.y.z version')
  const valid = (s, n) => typeof s === 'string' && s.trim() === s && s.length > 0 && s.length <= n && !/[\u0000-\u001f]/.test(s)
  if (!valid(name, 96) || !valid(description, 400)) throw Error('Invalid name or description')
  if (!Array.isArray(contributes) || !contributes.length || contributes.length > 32) throw Error('Expected 1–32 contributions')
  const ids = new Set()
  const names = new Set()
  for (const item of contributes) {
    if (!/^[a-z][a-z0-9-]{0,47}$/.test(item.id ?? '') || ids.has(item.id) || !valid(item.title, 96)) {
      throw Error('Invalid or duplicate contribution')
    }
    ids.add(item.id)
    const body = item.content
    const keys = (...allowed) => Object.keys(body).every(k => allowed.includes(k))
    const target = () => contributes.find(c => c.id === body.tool && c.kind === 'tool')?.content
    if (!['skill', 'openapi', 'mcp', 'workflow', 'tool', 'agentTool', 'messageEvent', 'page'].includes(item.kind) || !body || !({
      tool: () => validTool(body),
      agentTool: () => keys('name', 'tool', 'description') && target() && valid(body.description, 360) &&
        /^plugin_[a-z][a-z0-9_]{0,55}$/.test(body.name) && !names.has(body.name) && names.add(body.name),
      page: () => keys('description', 'tool', 'fields', 'resultLabel') && target() && valid(body.description, 360) &&
        valid(body.resultLabel, 64) && body.fields && !Array.isArray(body.fields) && typeof body.fields === 'object' &&
        Object.keys(body.fields).length === Object.keys(target().example ?? {}).length &&
        Object.keys(target().example ?? {}).every(k => valid(body.fields[k], 48)),
      messageEvent: () => keys('on', 'tag', 'containsAny') && ['message.received', 'message.completed'].includes(body.on) &&
        valid(body.tag, 32) && /^[\p{L}0-9_-]+$/u.test(body.tag) && Array.isArray(body.containsAny) &&
        body.containsAny.length >= 1 && body.containsAny.length <= 12 && body.containsAny.every(w => valid(w, 64)),
      mcp: () => /^[a-zA-Z0-9_.-]{1,100}$/.test(body.toolName ?? '') && Array.isArray(body.arguments)
        && Object.keys(body).every(k => ['toolName', 'arguments'].includes(k)),
      skill: () => body['SKILL.md'] && Object.entries(body).every(([path, text]) =>
        /^[a-zA-Z0-9_-][a-zA-Z0-9_.-]*(\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*)*$/.test(path) && typeof text === 'string'),
      openapi: () => (body.openapi?.startsWith('3.') || body.swagger === '2.0') && Object.keys(body.paths ?? {}).length,
      workflow: () => body.format === 'reachai-workflow' && body.version === 1 && body.graphSpec?.schemaVersion === 2,
    })[item.kind]?.()) throw Error('Invalid contribution: ' + item.id)
  }
  const json = JSON.stringify({ format: 'reachai-plugin', apiVersion: 1, id, name, version, description, contributes }, null, 2) + '\n'
  if (Buffer.byteLength(json) > 1024 * 1024) throw Error('Package exceeds 1 MiB')
  return { json, sha256: createHash('sha256').update(json).digest('hex') }
}
