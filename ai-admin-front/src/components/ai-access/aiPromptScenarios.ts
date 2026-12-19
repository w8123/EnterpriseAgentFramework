/**
 * 「交给我的 AI」提示词登记表。
 *
 * 每个功能一个文件，放在 ./prompts/<key>.ts，默认导出一个 AiPromptScenario；
 * 这里用 import.meta.glob 自动收集，新增场景不用改本文件，也不会和别的 PR 冲突。
 * 所有场景共用同一个 AI 工具连接（「AI 工具接入」页创建的平台连接，或员工连接），
 * 只是给 AI 的提示词不同。
 */

export type AiPromptCategory =
  | 'onboarding'
  | 'page'
  | 'embed'
  | 'api'
  | 'workflow'
  | 'knowledge'
  | 'agent'
  | 'retrofit'
  | 'doctor'
  | 'employee'

export type AiPromptAudience = 'developer' | 'manager' | 'admin' | 'employee'

export interface AiPromptVariable {
  name: string
  label: string
  required?: boolean
}

export interface AiPromptExample {
  title: string
  /** 仅作表达需求的参考，不生成任务或复制内容。 */
  description: string
}

export interface AiPromptScenario {
  /** kebab-case，全局唯一。 */
  key: string
  title: string
  category: AiPromptCategory
  audience: AiPromptAudience[]
  /** platform = ReachAI 平台连接（/mcp/platform）；employee = 员工连接（/mcp/employee）。 */
  connection: 'platform' | 'employee'
  /** 功能交接的一句话说明。 */
  summary: string
  variables: AiPromptVariable[]
  /** 提示词正文，变量写成 {{name}}。 */
  template: string
  /** 执行前是否需要先在 AI 工具中打开业务项目代码目录。 */
  requiresProjectCode?: boolean
  /** 功能弹窗中的静态示例；未提供时展示实际任务的交接入口。 */
  examples?: AiPromptExample[]
  /** 接好后可以试的一句话。 */
  tryAfter?: string
  order?: number
}

export const AI_PROMPT_CATEGORY_LABELS: Record<AiPromptCategory, string> = {
  onboarding: '项目接入',
  page: '业务页面',
  embed: '前端嵌入对话',
  api: '接口与能力',
  workflow: 'Workflow',
  knowledge: '知识库',
  agent: '智能体',
  retrofit: '业务系统改造',
  doctor: '体检与排错',
  employee: '办业务',
}

const CATEGORY_ORDER = Object.keys(AI_PROMPT_CATEGORY_LABELS) as AiPromptCategory[]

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
  return list.sort((a, b) =>
    CATEGORY_ORDER.indexOf(a.category) - CATEGORY_ORDER.indexOf(b.category)
    || (a.order ?? 100) - (b.order ?? 100)
    || a.title.localeCompare(b.title, 'zh-CN'))
}

export const AI_PROMPT_SCENARIOS: readonly AiPromptScenario[] = collect()

export function findAiPromptScenario(key: string) {
  return AI_PROMPT_SCENARIOS.find(scenario => scenario.key === key)
}

export type AiPromptContext = Record<string, string | number | null | undefined>

/** ReachAI 的访问地址总是可用，作为内置变量。 */
export function withBuiltinVariables(context: AiPromptContext, origin = typeof window === 'undefined' ? '' : window.location.origin) {
  return { reachaiUrl: origin, ...context } as AiPromptContext
}

export function missingAiPromptVariables(scenario: AiPromptScenario, context: AiPromptContext) {
  const values = withBuiltinVariables(context)
  return scenario.variables.filter(variable => variable.required && !String(values[variable.name] ?? '').trim())
}

/** 保留给人阅读的缺省提示，实际的指南调用只带有值的参数。 */
export function renderAiPrompt(scenario: AiPromptScenario, context: AiPromptContext) {
  const values = withBuiltinVariables(context)
  const template = String(values.projectCode ?? '').trim()
    ? scenario.template
    : scenario.template.replace(/(reachai_guide（topic="[^"]+")，projectCode="{{projectCode}}"）/g, '$1）')
  return template
    .replace(/("?)\{\{\s*([a-zA-Z0-9_]+)\s*\}\}\1/g, (_match, quote: string, name: string) => {
      const value = String(values[name] ?? '').trim() || '（未指定）'
      if (quote) return JSON.stringify(value).replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029')
      // Preserve the user's task. Keep pasted page data within its own field.
      return name === 'requirement' ? value : value.replace(/[\r\n\u0085\u2028\u2029]+/g, ' ')
    })
    .trim()
}
