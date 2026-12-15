import type { SandboxOptionEnvironment, SandboxOptions, SandboxTask } from '@/types/sandbox'
import type { AgentSkillVersion, SkillSandboxEntrypoint } from '@/types/skill'

export interface SkillSandboxScriptOption {
  path: string
  label: string
  steps: string[]
  inputs: Record<string, string>
  outputs: Record<string, string>
  runtime: string | null
  fromContract: boolean
}

export interface ParsedSkillSandboxInfo {
  hasContract: boolean
  required: string[]
  entrypoints: SkillSandboxEntrypoint[]
  registeredScripts: string[]
  scriptOptions: SkillSandboxScriptOption[]
  inferredRuntimes: string[]
  hasExecutableScripts: boolean
}

export interface SandboxEnvironmentDiagnosis {
  env: SandboxOptionEnvironment
  compatible: boolean
  notReady: boolean
  dynamicCodeUnsupported: boolean
  missingLanguages: string[]
  missingComponents: string[]
  summaryText: string
}

export interface SandboxSelectionRequest {
  options: SandboxOptions | null
  loading?: boolean
  loadError?: string | null
  environmentId?: string | null
  executionEnabled?: boolean
  requiredLanguages?: string[]
  requiredComponents?: string[]
  skillIdentities?: string[]
  requiresDynamicCode?: boolean
}

export interface SandboxSelectionEvaluation {
  compatible: boolean
  blocking: boolean
  isAuto: boolean
  matchedEnv: SandboxOptionEnvironment | null
  missingLanguages: string[]
  missingComponents: string[]
  notReady: boolean
  dynamicCodeUnsupported: boolean
  reason:
    | 'DISABLED'
    | 'LOADING'
    | 'LOAD_ERROR'
    | 'NO_ENVIRONMENT'
    | 'ENV_NOT_FOUND'
    | 'INCOMPATIBLE'
    | 'READY'
  title: string
  detail: string
}

export type SandboxTaskOriginKind = 'AGENT_CODE' | 'WORKFLOW_CODE' | 'SKILL' | 'OTHER'

export interface SandboxTaskOrigin {
  kind: SandboxTaskOriginKind
  kindLabel: string
  rawName: string
  identifier: string
  publisher?: string
  skillName?: string
  canNavigate: boolean
  actionLabel: string
}

export function normalizeSandboxRuntime(raw: string | null | undefined): string {
  const value = String(raw || '').trim().toLowerCase()
  if (!value) return ''
  if (value === 'python' || value === 'python3' || value === 'py') return 'python'
  if (value === 'javascript' || value === 'js' || value === 'node' || value === 'nodejs') return 'node'
  if (value === 'shell' || value === 'sh' || value === 'bash') return 'shell'
  return value
}

export function formatSandboxRuntimeLabel(runtime: string): string {
  const normalized = normalizeSandboxRuntime(runtime)
  if (normalized === 'python') return 'Python 3'
  if (normalized === 'node') return 'Node.js'
  if (normalized === 'shell') return 'Shell'
  return runtime
}

export function inferScriptRuntimeFromPath(filePath: string | null | undefined): string | null {
  const clean = String(filePath || '').trim().toLowerCase()
  if (!clean) return null
  if (clean.endsWith('.py')) return 'python'
  if (clean.endsWith('.js') || clean.endsWith('.mjs') || clean.endsWith('.cjs')) return 'node'
  if (clean.endsWith('.sh') || clean.endsWith('.bash')) return 'shell'
  return null
}

function isObjectRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function toStringMap(value: unknown): Record<string, string> {
  if (!isObjectRecord(value)) return {}
  const result: Record<string, string> = {}
  for (const [key, item] of Object.entries(value)) {
    const cleanKey = key.trim()
    if (!cleanKey) continue
    result[cleanKey] = typeof item === 'string' ? item.trim() : String(item ?? '').trim()
  }
  return result
}

function isLikelyScriptFile(path: string, kind?: string): boolean {
  const cleanPath = path.trim()
  if (!cleanPath) return false
  const upperKind = String(kind || '').trim().toUpperCase()
  if (upperKind === 'SCRIPT') return true
  const runtime = inferScriptRuntimeFromPath(cleanPath)
  if (runtime) return true
  const lower = cleanPath.toLowerCase()
  if (lower.startsWith('scripts/') && !lower.endsWith('.md') && !lower.endsWith('.json') && !lower.endsWith('.txt')) {
    return true
  }
  return false
}

export function parseSkillSandboxContract(
  version: Pick<AgentSkillVersion, 'packageManifest' | 'hasScripts'> | null | undefined,
): ParsedSkillSandboxInfo {
  const manifest = isObjectRecord(version?.packageManifest) ? version!.packageManifest : null
  const rawSandbox = manifest && isObjectRecord(manifest.sandbox) ? manifest.sandbox : null
  const hasContract = rawSandbox !== null

  const requiredSet = new Set<string>()
  if (rawSandbox && Array.isArray(rawSandbox.required)) {
    for (const item of rawSandbox.required) {
      const normalized = String(item ?? '').trim().toLowerCase()
      if (normalized) requiredSet.add(normalized)
    }
  }

  const entrypoints: SkillSandboxEntrypoint[] = []
  if (rawSandbox && Array.isArray(rawSandbox.entrypoints)) {
    for (const entry of rawSandbox.entrypoints) {
      if (!isObjectRecord(entry)) continue
      const path = String(entry.path ?? '').trim()
      if (!path) continue
      const steps = Array.isArray(entry.steps)
        ? entry.steps.map(step => String(step ?? '').trim()).filter(Boolean)
        : undefined
      const inputs = isObjectRecord(entry.inputs) ? toStringMap(entry.inputs) : undefined
      const outputs = isObjectRecord(entry.outputs) ? toStringMap(entry.outputs) : undefined
      entrypoints.push({
        path,
        ...(steps && steps.length ? { steps } : {}),
        ...(inputs && Object.keys(inputs).length ? { inputs } : {}),
        ...(outputs && Object.keys(outputs).length ? { outputs } : {}),
      })
    }
  }

  const registeredScriptSet = new Set<string>()
  for (const ep of entrypoints) {
    registeredScriptSet.add(ep.path)
    for (const step of ep.steps ?? []) {
      if (inferScriptRuntimeFromPath(step)) {
        registeredScriptSet.add(step)
      }
    }
  }

  if (manifest && Array.isArray(manifest.files)) {
    for (const file of manifest.files) {
      if (typeof file === 'string') {
        if (isLikelyScriptFile(file)) registeredScriptSet.add(file.trim())
        continue
      }
      if (!isObjectRecord(file)) continue
      const path = String(file.path ?? '').trim()
      const kind = typeof file.kind === 'string' ? file.kind : undefined
      if (isLikelyScriptFile(path, kind)) {
        registeredScriptSet.add(path)
      }
    }
  }

  const scriptOptions: SkillSandboxScriptOption[] = []
  const seenOptionPaths = new Set<string>()
  for (const ep of entrypoints) {
    seenOptionPaths.add(ep.path)
    const steps = ep.steps ?? []
    scriptOptions.push({
      path: ep.path,
      label: steps.length > 1 ? `${ep.path}（${steps.length} 步流水线）` : ep.path,
      steps,
      inputs: ep.inputs ?? {},
      outputs: ep.outputs ?? {},
      runtime: inferScriptRuntimeFromPath(ep.path),
      fromContract: true,
    })
  }
  for (const scriptPath of registeredScriptSet) {
    if (entrypoints.length || seenOptionPaths.has(scriptPath) || !inferScriptRuntimeFromPath(scriptPath)) continue
    seenOptionPaths.add(scriptPath)
    scriptOptions.push({
      path: scriptPath,
      label: scriptPath,
      steps: [],
      inputs: {},
      outputs: {},
      runtime: inferScriptRuntimeFromPath(scriptPath),
      fromContract: false,
    })
  }

  const runtimeSet = new Set<string>()
  for (const req of requiredSet) {
    const normalized = normalizeSandboxRuntime(req)
    if (normalized === 'python' || normalized === 'node' || normalized === 'shell') {
      runtimeSet.add(normalized)
    }
  }
  for (const ep of entrypoints) {
    const epRuntime = inferScriptRuntimeFromPath(ep.path)
    if (epRuntime) runtimeSet.add(epRuntime)
    for (const step of ep.steps ?? []) {
      const stepRuntime = inferScriptRuntimeFromPath(step)
      if (stepRuntime) runtimeSet.add(stepRuntime)
    }
  }
  for (const scriptPath of registeredScriptSet) {
    const scriptRuntime = inferScriptRuntimeFromPath(scriptPath)
    if (scriptRuntime) runtimeSet.add(scriptRuntime)
  }

  const required = [...requiredSet]
  const registeredScripts = [...registeredScriptSet]
  const inferredRuntimes = [...runtimeSet]

  return {
    hasContract,
    required,
    entrypoints,
    registeredScripts,
    scriptOptions,
    inferredRuntimes,
    hasExecutableScripts: scriptOptions.length > 0,
  }
}

export function diagnoseSandboxEnvironment(
  env: SandboxOptionEnvironment,
  params: {
    requiredLanguages?: string[]
    requiredComponents?: string[]
    requiresDynamicCode?: boolean
  } = {},
): SandboxEnvironmentDiagnosis {
  const installedLangs = new Set(
    (env.lang ?? []).map(item => normalizeSandboxRuntime(item)).filter(Boolean),
  )
  const installedComponents = new Set<string>([
    ...(env.components ?? []).map(item => String(item ?? '').trim().toLowerCase()).filter(Boolean),
    ...installedLangs,
  ])

  const reqLangs = [...new Set((params.requiredLanguages ?? []).map(normalizeSandboxRuntime).filter(Boolean))]
  const reqComponents = [...new Set((params.requiredComponents ?? []).map(item => String(item ?? '').trim().toLowerCase()).filter(Boolean))]

  const missingLanguages = reqLangs.filter(lang => !installedLangs.has(lang))
  const missingComponents = reqComponents.filter(comp => !installedComponents.has(comp))
  const notReady = !env.ready
  const dynamicCodeUnsupported = Boolean(params.requiresDynamicCode && env.dynamicCode !== true)
  const compatible = !notReady && !dynamicCodeUnsupported && missingLanguages.length === 0 && missingComponents.length === 0

  const reasons: string[] = []
  if (notReady) reasons.push('节点离线或未就绪')
  if (dynamicCodeUnsupported) reasons.push('不支持动态代码执行')
  if (missingLanguages.length > 0) {
    reasons.push(`缺少运行时 ${missingLanguages.map(formatSandboxRuntimeLabel).join(' / ')}`)
  }
  if (missingComponents.length > 0) {
    reasons.push(`缺少依赖组件 ${missingComponents.join('、')}`)
  }

  const installedSummary = [
    ...(env.lang ?? []).map(formatSandboxRuntimeLabel),
    ...(env.components ?? []),
  ].filter(Boolean)

  return {
    env,
    compatible,
    notReady,
    dynamicCodeUnsupported,
    missingLanguages,
    missingComponents,
    summaryText: compatible
      ? (installedSummary.length ? `已就绪 · ${installedSummary.slice(0, 6).join(' / ')}` : '已就绪')
      : reasons.join('；'),
  }
}

function environmentMatchScore(env: SandboxOptionEnvironment, normalizedSkills: string[]): number {
  const boundSkills = new Set((env.skills ?? []).map(item => String(item ?? '').trim().toLowerCase()).filter(Boolean))
  if (normalizedSkills.length > 0 && boundSkills.size > 0) {
    let matchedCount = 0
    for (const target of normalizedSkills) {
      if (boundSkills.has(target)) matchedCount += 1
    }
    if (matchedCount === normalizedSkills.length) return 30 + matchedCount
    if (matchedCount > 0) return 20 + matchedCount
  }
  if (env.id === 'default') return 15
  if (boundSkills.size === 0) return 10
  return 5
}

export function evaluateSandboxSelection(request: SandboxSelectionRequest): SandboxSelectionEvaluation {
  const executionEnabled = request.executionEnabled ?? true
  const trimmedEnvId = String(request.environmentId ?? '').trim()
  const isAuto = trimmedEnvId.length === 0

  if (!executionEnabled) {
    return {
      compatible: true,
      blocking: false,
      isAuto,
      matchedEnv: null,
      missingLanguages: [],
      missingComponents: [],
      notReady: false,
      dynamicCodeUnsupported: false,
      reason: 'DISABLED',
      title: '未启用沙箱执行',
      detail: '开启沙箱或脚本执行后将自动核对运行环境与依赖组件。',
    }
  }

  if (!request.options) {
    if (request.loading) {
      return {
        compatible: true,
        blocking: false,
        isAuto,
        matchedEnv: null,
        missingLanguages: [],
        missingComponents: [],
        notReady: false,
        dynamicCodeUnsupported: false,
        reason: 'LOADING',
        title: '正在加载沙箱环境',
        detail: '正在从平台读取可用沙箱环境与已安装组件清单…',
      }
    }
    return {
      compatible: false,
      blocking: true,
      isAuto,
      matchedEnv: null,
      missingLanguages: [],
      missingComponents: [],
      notReady: false,
      dynamicCodeUnsupported: false,
      reason: 'LOAD_ERROR',
      title: '沙箱环境信息加载失败',
      detail: request.loadError || '无法获取可用沙箱环境，请重试或联系平台管理员检查沙箱配置。',
    }
  }

  const environments = request.options.environments ?? []
  if (environments.length === 0) {
    return {
      compatible: false,
      blocking: true,
      isAuto,
      matchedEnv: null,
      missingLanguages: [],
      missingComponents: [],
      notReady: false,
      dynamicCodeUnsupported: false,
      reason: 'NO_ENVIRONMENT',
      title: '暂无可用沙箱环境',
      detail: '平台尚未配置沙箱环境，已阻断保存/发布；请联系平台管理员在「沙箱环境」中创建并启动节点。',
    }
  }

  const checkParams = {
    requiredLanguages: request.requiredLanguages,
    requiredComponents: request.requiredComponents,
    requiresDynamicCode: request.requiresDynamicCode,
  }

  if (!isAuto) {
    const target = environments.find(env => env.id === trimmedEnvId) ?? null
    if (!target) {
      return {
        compatible: false,
        blocking: true,
        isAuto: false,
        matchedEnv: null,
        missingLanguages: [],
        missingComponents: [],
        notReady: false,
        dynamicCodeUnsupported: false,
        reason: 'ENV_NOT_FOUND',
        title: `指定环境「${trimmedEnvId}」不存在`,
        detail: '当前指定的沙箱环境已被移除或不可见，请切换为自动匹配或重新选择可用环境。',
      }
    }
    const diagnosis = diagnoseSandboxEnvironment(target, checkParams)
    if (diagnosis.compatible) {
      return {
        compatible: true,
        blocking: false,
        isAuto: false,
        matchedEnv: target,
        missingLanguages: [],
        missingComponents: [],
        notReady: false,
        dynamicCodeUnsupported: false,
        reason: 'READY',
        title: `已指定 · ${target.name} v${target.version}`,
        detail: diagnosis.summaryText,
      }
    }
    return {
      compatible: false,
      blocking: true,
      isAuto: false,
      matchedEnv: target,
      missingLanguages: diagnosis.missingLanguages,
      missingComponents: diagnosis.missingComponents,
      notReady: diagnosis.notReady,
      dynamicCodeUnsupported: diagnosis.dynamicCodeUnsupported,
      reason: 'INCOMPATIBLE',
      title: `${target.name} v${target.version} 无法满足当前运行要求`,
      detail: `${diagnosis.summaryText}。请切换为自动匹配，或联系管理员补齐依赖组件。`,
    }
  }

  const normalizedSkills = (request.skillIdentities ?? [])
    .map(item => String(item ?? '').trim().toLowerCase())
    .filter(Boolean)

  const diagnoses = environments
    .map(env => ({
      diagnosis: diagnoseSandboxEnvironment(env, checkParams),
      score: environmentMatchScore(env, normalizedSkills),
    }))
    .sort((left, right) => right.score - left.score)

  // A configured Skill route takes precedence, including when its Worker is offline.
  const pinned = diagnoses[0]!.score > 15
  const bestCompatible = diagnoses.find(item =>
    (pinned ? item.score > 15 : item.score >= 10) && item.diagnosis.compatible,
  )
  if (bestCompatible) {
    const env = bestCompatible.diagnosis.env
    return {
      compatible: true,
      blocking: false,
      isAuto: true,
      matchedEnv: env,
      missingLanguages: [],
      missingComponents: [],
      notReady: false,
      dynamicCodeUnsupported: false,
      reason: 'READY',
      title: `自动匹配 · ${env.name} v${env.version}`,
      detail: bestCompatible.diagnosis.summaryText,
    }
  }

  const closest = diagnoses[0]!.diagnosis
  return {
    compatible: false,
    blocking: true,
    isAuto: true,
    matchedEnv: closest.env,
    missingLanguages: closest.missingLanguages,
    missingComponents: closest.missingComponents,
    notReady: closest.notReady,
    dynamicCodeUnsupported: closest.dynamicCodeUnsupported,
    reason: 'INCOMPATIBLE',
    title: '没有满足依赖要求的就绪沙箱环境',
    detail: diagnoses[0]!.score < 10 ? '没有可供自动匹配的共享环境。' : `最近匹配环境「${closest.env.name} v${closest.env.version}」${closest.summaryText}；请联系平台管理员安装缺失组件或启动对应沙箱节点。`,
  }
}

export function parseSandboxTaskOrigin(task: Pick<SandboxTask, 'name' | 'source'> | null | undefined): SandboxTaskOrigin {
  const rawName = String(task?.name ?? '').trim()
  if (!rawName) {
    return {
      kind: 'OTHER',
      kindLabel: '沙箱任务',
      rawName: '',
      identifier: '',
      canNavigate: false,
      actionLabel: '',
    }
  }

  if (rawName.startsWith('agent/')) {
    const identifier = rawName.slice('agent/'.length).trim()
    return {
      kind: 'AGENT_CODE',
      kindLabel: 'Agent 动态代码',
      rawName,
      identifier,
      canNavigate: identifier.length > 0,
      actionLabel: identifier && identifier !== 'code' ? '查找对应 Agent' : '前往 Agent 列表',
    }
  }

  if (rawName.startsWith('workflow/')) {
    const identifier = rawName.slice('workflow/'.length).trim()
    return {
      kind: 'WORKFLOW_CODE',
      kindLabel: 'Workflow 代码节点',
      rawName,
      identifier,
      canNavigate: identifier.length > 0,
      actionLabel: identifier && identifier !== 'code' ? '打开 Workflow Studio' : '前往 Workflow 列表',
    }
  }

  const slashIndex = rawName.indexOf('/')
  if (slashIndex > 0 && slashIndex < rawName.length - 1) {
    const publisher = rawName.slice(0, slashIndex).trim()
    const skillName = rawName.slice(slashIndex + 1).trim()
    return {
      kind: 'SKILL',
      kindLabel: 'Skill 脚本',
      rawName,
      identifier: rawName,
      publisher,
      skillName,
      canNavigate: Boolean(publisher && skillName),
      actionLabel: '查找对应 Skill',
    }
  }

  return {
    kind: 'OTHER',
    kindLabel: '沙箱任务',
    rawName,
    identifier: rawName,
    canNavigate: false,
    actionLabel: '',
  }
}
