import type { EvalOpsDatasetSummary, EvalOpsExperimentSummary } from '@/types/agentEval'
import type { Agent, WorkflowWorkingCopy, WorkflowWorkingCopyState } from '@/types/workflow'

export interface EvalTargetRow {
  targetId: string
  targetName: string
  projectCode: string
  datasetCount: number
  experimentCount: number
  latestExperiment?: EvalOpsExperimentSummary
}

type Tone = 'success' | 'warning' | 'danger' | 'info' | 'primary'

export function workflowEvaluationSelection(options: { id: number; status: string }[], compareDraftTo: unknown) {
  if (compareDraftTo !== undefined) {
    const baseline = options.find(item => item.id > 0 && String(item.id) === compareDraftTo)
    return { baseline: baseline?.id, candidate: options.find(item => item.id === 0)?.id, single: false }
  }
  const active = options.find(item => item.status === 'ACTIVE') ?? options[0]
  const candidate = options.find(item => item.id !== active?.id)
  return { baseline: active?.id, candidate: candidate?.id, single: options.length < 2 }
}

/** Only the saved copy determines the candidate. Query parameters describe what the reviewer opened. */
export function workflowReviewSelection(
  copy: WorkflowWorkingCopyState, options: { id: number; status: string }[],
  query: Record<string, unknown>,
) {
  const review = copy.improvementReview
  const requested = query.evolutionRevision
  const source = review?.baselineVersionId
  const locked = !!review || requested !== undefined
  const stale = locked && (!review || !copy.revision || review.revision !== copy.revision
    || (requested !== undefined && requested !== copy.revision)
    || (query.evolutionSystem !== undefined && query.evolutionSystem !== copy.projectCode)
    || (query.compareDraftTo !== undefined && query.compareDraftTo !== String(source))
    || (review.kind === 'FLOW_SOP' && (!source || copy.activeVersion?.id !== source))
    || (review.kind === 'FLOW_NEW' && (!!source || !!copy.activeVersion)))
  const choice = review && !source
    ? { single: true, baseline: 0, candidate: undefined }
    : workflowEvaluationSelection(options, source ? String(source) : query.compareDraftTo)
  return { ...choice, locked, stale: !!stale || (locked && (choice.baseline === undefined
    || (!choice.single && choice.candidate !== 0))) }
}

const EXPERIMENT_STATUS: Record<string, { label: string; tone: Tone }> = {
  QUEUED: { label: '排队中', tone: 'info' },
  RUNNING: { label: '运行中', tone: 'primary' },
  COMPLETED: { label: '已完成', tone: 'success' },
  PARTIAL: { label: '部分完成', tone: 'warning' },
  CANCEL_REQUESTED: { label: '取消中', tone: 'warning' },
  CANCELLED: { label: '已取消', tone: 'info' },
}

const GATE_STATUS: Record<string, { label: string; tone: Tone }> = {
  PASSED: { label: '可发布', tone: 'success' },
  FAILED: { label: '不建议发布', tone: 'danger' },
  PENDING: { label: '待出结论', tone: 'info' },
  NOT_EVALUATED: { label: '未评估', tone: 'info' },
}

export function experimentStatusView(status: string | null | undefined) {
  return EXPERIMENT_STATUS[status ?? ''] ?? { label: status || '-', tone: 'info' as Tone }
}

export function gateStatusView(status: string | null | undefined) {
  return GATE_STATUS[status ?? ''] ?? { label: status || '-', tone: 'info' as Tone }
}

function experimentTime(experiment: EvalOpsExperimentSummary): string {
  return experiment.createdAt || experiment.startedAt || ''
}

export function sortExperimentsByRecent(experiments: EvalOpsExperimentSummary[]): EvalOpsExperimentSummary[] {
  return [...experiments].sort((left, right) => (
    experimentTime(right).localeCompare(experimentTime(left)) || right.id - left.id
  ))
}

/**
 * 按 Agent 汇总评测资产。只列出已有数据集或实验的 Agent；
 * 没有评测的 Agent 通过「新建评测」进入。
 */
export function buildEvalTargetRows(
  targetType: 'AGENT' | 'WORKFLOW',
  targets: (Agent | WorkflowWorkingCopy)[],
  datasets: EvalOpsDatasetSummary[],
  experiments: EvalOpsExperimentSummary[],
): EvalTargetRow[] {
  const targetById = new Map(targets.map(target => [target.id, target] as const))
  const rows = new Map<string, EvalTargetRow>()
  const rowFor = (targetId: string, projectCode?: string | null): EvalTargetRow => {
    let row = rows.get(targetId)
    if (!row) {
      const target = targetById.get(targetId)
      row = {
        targetId,
        targetName: target?.name || target?.keySlug || targetId,
        projectCode: target?.projectCode || projectCode || '',
        datasetCount: 0,
        experimentCount: 0,
      }
      rows.set(targetId, row)
    }
    return row
  }
  for (const dataset of datasets) {
    if (dataset.targetType !== targetType || !dataset.targetId) continue
    rowFor(dataset.targetId, dataset.projectCode).datasetCount += 1
  }
  for (const experiment of sortExperimentsByRecent(experiments)) {
    if (experiment.targetType !== targetType || !experiment.targetId) continue
    const row = rowFor(experiment.targetId, experiment.projectCode)
    row.experimentCount += 1
    row.latestExperiment ??= experiment
  }
  return [...rows.values()].sort((left, right) => (
    (right.latestExperiment ? experimentTime(right.latestExperiment) : '')
      .localeCompare(left.latestExperiment ? experimentTime(left.latestExperiment) : '')
    || left.targetName.localeCompare(right.targetName)
  ))
}
