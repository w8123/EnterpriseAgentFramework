import type { WriteOption } from '../../api/businessWrites'
import { readFields } from './businessWriteFields'

export interface WriteSuggestion {
  projectCode: string
  name: string
  arguments: Record<string, string | number | boolean>
}

const marker = '<!--REACHAI_WRITE_SUGGESTION:'
const own = Object.prototype.hasOwnProperty

/** An answer can suggest form inputs only. No IDs, versions, actor or decision from the model. */
export function splitSuggestion(answer: string, question: string): { answer: string; suggestion?: WriteSuggestion } {
  if (!answer.includes(marker)) return { answer }
  const clean = { answer: answer.split(marker, 1)[0].trimEnd() }
  const line = answer.trimEnd().split('\n').pop() || ''
  if (!line.startsWith(marker) || !line.endsWith('-->') || line.length > 4096 ||
    answer.indexOf(marker) !== answer.lastIndexOf(marker)) return clean
  try {
    const raw = JSON.parse(line.slice(marker.length,-3))
    if (Object.keys(raw).length !== 3 || typeof raw.projectCode !== 'string' || !raw.projectCode.trim()
      || typeof raw.name !== 'string' || !raw.name.trim() || !raw.arguments
      || typeof raw.arguments !== 'object' || Array.isArray(raw.arguments)
      || !question.includes(raw.projectCode) || !question.includes(raw.name)) return clean
    for (const [key, value] of Object.entries(raw.arguments)) {
      if (!key || !question.includes(key) || own.call(Object.prototype,key) || key === 'prototype'
        || !['string','number','boolean'].includes(typeof value) || !String(value).trim()
        || typeof value === 'number' && (!Number.isFinite(value) || Number.isInteger(value) && !Number.isSafeInteger(value))) return clean
      // Require explicit assignments. In particular, "qty=20" must never suggest "qty=2".
      const escaped = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
      const prefix = '(?:^|[^a-zA-Z0-9_])["\u201c]?' + escaped(key) + '["\u201d]?\\s*[=:：]\\s*["\u201c]?'
      const suffix = '["\u201d]?(?=$|[\\s,，。；;、}])'
      if (!new RegExp(prefix + escaped(String(value)) + suffix, 'u').test(question)) return clean
    }
    return { ...clean, suggestion: raw }
  } catch { return clean }
}

export function suggestedInput(suggestion: WriteSuggestion | undefined, options: WriteOption[]) {
  if (!suggestion) return
  const matches = options.filter(op => op.projectCode === suggestion.projectCode && op.name === suggestion.name)
  if (matches.length !== 1) return
  const item = matches[0]
  const fields = readFields(item.inputSchema)?.properties
  if (!fields) return
  for (const [key, value] of Object.entries(suggestion.arguments)) {
    if (!own.call(fields,key)) return
    const field = fields[key]
    if (!field || (field.type === 'integer' ? !Number.isSafeInteger(value) : typeof value !== field.type)
      || field.enum && !field.enum.includes(value)) return
  }
  return { choice: options.indexOf(item), input: { ...suggestion.arguments }, raw: '{}' }
}
