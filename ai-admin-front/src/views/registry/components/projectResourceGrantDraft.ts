import type {
  ProjectResourceGrantView,
  ResourceGrantUsage,
  UpsertProjectResourceGrantsRequest,
} from '@/api/projectResourceGrants'
import type { KnowledgeBase } from '@/types/knowledge'

interface AliasRow {
  key: number
  alias: string
}

export interface GrantDraft {
  workspaceId: string
  models: (AliasRow & ResourceGrantUsage & { instanceId: string })[]
  knowledge: (AliasRow & ResourceGrantUsage & { baseId: number | null })[]
  executors: AliasRow[]
}

const ALIAS_RE = /^[a-z][a-z0-9_-]{0,63}$/
const EXECUTOR_ALIAS_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/
const WORKSPACE_RE = /^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$/
const EXECUTOR_MODE = 'ANALYZE_READONLY'

let nextKey = 0
export function newAlias(alias = ''): AliasRow {
  return { key: ++nextKey, alias }
}

function hasUsage(value: ResourceGrantUsage) {
  return typeof value?.definitions === 'boolean' && typeof value?.direct === 'boolean'
}

// A save replaces the entire effective list. Never fill in missing permissions or
// turn an incomplete/legacy response into an editable empty grant.
export function isGrantView(view: ProjectResourceGrantView, code: string, id?: number | null): boolean {
  return view?.projectCode === code
    && (id == null || view.projectId == null || view.projectId === id)
    && (view.workspaceId == null || typeof view.workspaceId === 'string')
    && typeof view.hasYamlBaseline === 'boolean' && typeof view.hasDynamicOverride === 'boolean'
    && [view.models, view.knowledge, view.executors].every(map => map && typeof map === 'object' && !Array.isArray(map))
    && Object.values(view.models).every(grant => hasUsage(grant) && typeof grant.instanceId === 'string')
    && Object.values(view.knowledge).every(grant => hasUsage(grant) && Number.isSafeInteger(grant.baseId))
    && Object.values(view.executors).every(mode => mode === EXECUTOR_MODE)
}

export function grantDraft(view: ProjectResourceGrantView): GrantDraft {
  return {
    workspaceId: view.workspaceId ?? '',
    models: Object.entries(view.models).map(([alias, grant]) => ({ ...newAlias(alias), ...grant })),
    knowledge: Object.entries(view.knowledge).map(([alias, grant]) => ({ ...newAlias(alias), ...grant })),
    executors: Object.keys(view.executors).map(newAlias),
  }
}

function validateAlias(row: AliasRow, group: string, grants: object) {
  const alias = row.alias.trim()
  const executor = group === '执行器'
  if (!alias) throw new Error(`请填写${group}别名，或删除不需要的行。`)
  if (!(executor ? EXECUTOR_ALIAS_RE : ALIAS_RE).test(alias)) {
    const prefix = executor ? '以小写字母或数字开头，最多 96 个字符' : '以小写字母开头，最多 64 个字符'
    throw new Error(`${group}别名须${prefix}，只能包含小写字母、数字、- 和 _。`)
  }
  if (Object.prototype.hasOwnProperty.call(grants, alias)) {
    throw new Error(`存在重复的${group}别名「${alias}」。`)
  }
  return alias
}

function usage(row: AliasRow & ResourceGrantUsage): ResourceGrantUsage {
  if (!row.definitions && !row.direct) {
    throw new Error(`请为「${row.alias.trim()}」至少选择一种用途。要全部撤权，请删除该别名。`)
  }
  return { definitions: row.definitions, direct: row.direct }
}

export function buildGrantRequest(
  draft: GrantDraft,
  projectId: number | null | undefined,
  bases: KnowledgeBase[],
): UpsertProjectResourceGrantsRequest {
  const workspaceId = draft.workspaceId.trim() || null
  if (workspaceId && !WORKSPACE_RE.test(workspaceId)) {
    throw new Error('工作区 ID 须以字母或数字开头，只能包含字母、数字、点、- 和 _，最多 64 个字符。')
  }
  const models: UpsertProjectResourceGrantsRequest['models'] = {}
  for (const row of draft.models) {
    const alias = validateAlias(row, '模型', models)
    const instanceId = row.instanceId.trim()
    if (!instanceId) throw new Error(`请为模型别名「${alias}」选择或填写模型实例 ID。`)
    models[alias] = { instanceId, ...usage(row) }
  }
  const knowledge: UpsertProjectResourceGrantsRequest['knowledge'] = {}
  for (const row of draft.knowledge) {
    const alias = validateAlias(row, '知识库', knowledge)
    const baseId = row.baseId
    if (!baseId || !Number.isSafeInteger(baseId) || baseId < 1) {
      throw new Error(`请为知识库别名「${alias}」选择一个本地知识库。`)
    }
    const base = bases.find(item => item.id === baseId)
    if (base?.scope === 'WORKSPACE' && !workspaceId
      || base?.scope !== 'SHARED' && base?.workspaceId && workspaceId && base.workspaceId !== workspaceId) {
      throw new Error(`请填写与知识库「${alias}」一致的工作区 ID。`)
    }
    knowledge[alias] = { baseId, ...usage(row) }
  }
  const executors: Record<string, string> = {}
  for (const row of draft.executors) {
    executors[validateAlias(row, '执行器', executors)] = EXECUTOR_MODE
  }
  return { projectId: projectId ?? undefined, workspaceId, models, knowledge, executors }
}
