import type { PromptMessageItem, PromptVersionView } from '@/types/prompt'

export const STANDARD_PROMPT_LABELS = ['production', 'staging', 'canary'] as const

const VAR_TOKEN_REGEX = /\{\{\s*([A-Za-z_][A-Za-z0-9_.]*)\s*\}\}/g

/** Extracts unique `{{ variable }}` placeholders in appearance order across templates. */
export function extractPromptPlaceholders(
  systemTemplate?: string | null,
  userTemplate?: string | null,
  messagesTemplate?: PromptMessageItem[] | null,
): string[] {
  const seen = new Set<string>()
  const ordered: string[] = []
  const scan = (text?: string | null) => {
    if (!text) return
    VAR_TOKEN_REGEX.lastIndex = 0
    let match: RegExpExecArray | null
    while ((match = VAR_TOKEN_REGEX.exec(text)) !== null) {
      const token = match[1]?.trim()
      if (token && !seen.has(token)) {
        seen.add(token)
        ordered.push(token)
      }
    }
  }
  scan(systemTemplate)
  scan(userTemplate)
  for (const item of messagesTemplate || []) {
    scan(item?.content)
  }
  return ordered
}

/** Builds a starter JSON Schema from detected placeholders when no custom schema was typed. */
export function buildDefaultVariablesSchema(placeholders: string[]): Record<string, unknown> | null {
  if (!placeholders.length) return null
  const topKeys = Array.from(new Set(placeholders.map((key) => key.split('.')[0]).filter(Boolean)))
  const properties: Record<string, Record<string, unknown>> = {}
  for (const key of topKeys) {
    properties[key] = { type: 'string' }
  }
  return {
    type: 'object',
    properties,
    required: topKeys,
  }
}

/** Generates a sample variables object matching a PromptVersionView's schema and placeholders. */
export function buildSamplePromptVariables(version: Pick<
  PromptVersionView,
  'systemTemplate' | 'userTemplate' | 'messagesTemplate' | 'variablesSchema'
>): Record<string, unknown> {
  const result: Record<string, unknown> = {}
  const props = (version.variablesSchema?.properties && typeof version.variablesSchema.properties === 'object'
    ? version.variablesSchema.properties
    : {}) as Record<string, Record<string, unknown>>

  for (const [key, prop] of Object.entries(props)) {
    if (prop && 'default' in prop && prop.default !== undefined) {
      result[key] = prop.default
    } else if (prop?.type === 'number' || prop?.type === 'integer') {
      result[key] = 1
    } else if (prop?.type === 'boolean') {
      result[key] = true
    } else if (prop?.type === 'object') {
      result[key] = {}
    } else if (prop?.type === 'array') {
      result[key] = []
    } else {
      result[key] = `示例_${key}`
    }
  }

  const placeholders = extractPromptPlaceholders(
    version.systemTemplate,
    version.userTemplate,
    version.messagesTemplate,
  )
  for (const token of placeholders) {
    const parts = token.split('.').filter(Boolean)
    if (!parts.length) continue
    if (parts.length === 1) {
      if (!(parts[0] in result)) result[parts[0]] = `示例_${parts[0]}`
    } else {
      let cursor = result
      for (let i = 0; i < parts.length - 1; i++) {
        const seg = parts[i]
        if (!cursor[seg] || typeof cursor[seg] !== 'object' || Array.isArray(cursor[seg])) {
          cursor[seg] = {}
        }
        cursor = cursor[seg] as Record<string, unknown>
      }
      const leaf = parts[parts.length - 1]
      if (!(leaf in cursor)) {
        cursor[leaf] = `示例_${leaf}`
      }
    }
  }
  return result
}

export function promptLabelTagType(label: string): 'success' | 'warning' | 'primary' | 'info' {
  switch (label) {
    case 'production':
      return 'success'
    case 'staging':
      return 'warning'
    case 'canary':
      return 'primary'
    default:
      return 'info'
  }
}

export function buildPromptSdkSnippets(options: {
  promptKey: string
  label?: string | null
  version?: number | null
  sampleVariables: Record<string, unknown>
}): { java: string; python: string; node: string } {
  const key = options.promptKey
  const selectorLabel = options.label || 'production'
  const entries = Object.entries(options.sampleVariables)
  const javaVars = entries.length
    ? entries.map(([k, v]) => `vars.put(${JSON.stringify(k)}, ${JSON.stringify(String(v))});`).join('\n')
    : '// 无模板变量时可传 Collections.emptyMap()'

  const java = [
    'Map<String, Object> vars = new LinkedHashMap<String, Object>();',
    javaVars,
    `ReachAiResources.RenderedPrompt rendered = reachAi.resources().renderPrompt(`,
    `        ${JSON.stringify(key)}, vars, ${JSON.stringify(selectorLabel)}, null);`,
    'String answer = reachAi.chat(rendered.getModelAlias() != null ? rendered.getModelAlias() : "default-llm",',
    '        ReachAiResources.ChatOptions.builder().messages(rendered.toChatMessages()).build()).getContent();',
  ].join('\n')

  const pyVars = JSON.stringify(options.sampleVariables, null, 2)
  const python = [
    `rendered = await reach_ai.resources.render_prompt(`,
    `    ${JSON.stringify(key)},`,
    `    variables=${pyVars},`,
    `    label=${JSON.stringify(selectorLabel)},`,
    `)`,
    `reply = await reach_ai.resources.chat(rendered.model_alias or "default-llm", messages=rendered.messages)`,
  ].join('\n')

  const node = [
    `const rendered = await reachAi.resources.renderPrompt(${JSON.stringify(key)}, {`,
    `  label: ${JSON.stringify(selectorLabel)},`,
    `  variables: ${pyVars},`,
    `})`,
    `const reply = await reachAi.resources.chat(rendered.modelAlias ?? 'default-llm', { messages: rendered.messages })`,
  ].join('\n')

  return { java, python, node }
}
