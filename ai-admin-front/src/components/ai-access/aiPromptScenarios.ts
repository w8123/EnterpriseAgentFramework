export interface AiPromptVariable {
  name: string
  label: string
  required?: boolean
  defaultValue?: string
}

export interface AiPromptExample {
  title: string
  /** 仅作表达需求的参考，不生成任务或复制内容。 */
  description: string
}

export type AiPromptScenario = {
  key: string
  title: string
  requiresProjectCode?: boolean
  variables?: AiPromptVariable[]
} & (
  | { summary: string; variables: AiPromptVariable[]; template: string; examples?: never }
  | { examples: AiPromptExample[]; summary?: never; template?: never }
)

const modules = import.meta.glob<{ default: AiPromptScenario }>('./prompts/*.ts', { eager: true })

function collect(): AiPromptScenario[] {
  const seen = new Set<string>()
  const list: AiPromptScenario[] = []
  for (const [path, module] of Object.entries(modules)) {
    if (path.endsWith('.test.ts')) continue
    const scenario = module.default
    if (!scenario?.key || seen.has(scenario.key)) {
      if (import.meta.env.DEV) console.warn(`[ai-prompts] 跳过重复或无效的场景：${path}`)
      continue
    }
    seen.add(scenario.key)
    list.push(scenario)
  }
  return list
}

export const AI_PROMPT_SCENARIOS: readonly AiPromptScenario[] = collect()

export function findAiPromptScenario(key: string) {
  return AI_PROMPT_SCENARIOS.find(scenario => scenario.key === key)
}

export type AiPromptContext = Record<string, string | number | null | undefined>

export function missingAiPromptVariables(scenario: AiPromptScenario, context: AiPromptContext) {
  if (scenario.examples) return []
  return (scenario.variables ?? []).filter(variable => variable.required && !String(context[variable.name] ?? '').trim())
}

export function renderAiExamples(scenario: AiPromptScenario, context: AiPromptContext = {}): AiPromptExample[] {
  if (!scenario.examples) return []
  return scenario.examples.map(item => ({
    ...item,
    description: item.description.replace(/\{\{\s*([a-zA-Z0-9_]+)\s*\}\}/g, (_match, name: string) => {
      const value = String(context[name] ?? '').trim()
        || scenario.variables?.find(variable => variable.name === name)?.defaultValue
        || '（未指定）'
      return value.replace(/[\r\n\u0085\u2028\u2029]+/g, ' ')
    }),
  }))
}

/** 保留给人阅读的缺省提示，实际的指南调用只带有值的参数。 */
export function renderAiPrompt(scenario: AiPromptScenario, context: AiPromptContext) {
  if (!scenario.template) return ''
  const template = String(context.projectCode ?? '').trim()
    ? scenario.template
    : scenario.template.replace(/(reachai_guide（topic="[^"]+")，projectCode="{{projectCode}}"）/g, '$1）')
  return template
    .replace(/("?)\{\{\s*([a-zA-Z0-9_]+)\s*\}\}\1/g, (_match, quote: string, name: string) => {
      const value = String(context[name] ?? '').trim() || scenario.variables?.find(item => item.name === name)?.defaultValue || '（未指定）'
      if (quote) return JSON.stringify(value).replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029')
      // Preserve the user's task. Keep pasted page data within its own field.
      return name === 'requirement' ? value : value.replace(/[\r\n\u0085\u2028\u2029]+/g, ' ')
    })
    .trim()
}
