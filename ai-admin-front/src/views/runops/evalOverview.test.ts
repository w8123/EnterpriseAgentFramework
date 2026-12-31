import { describe, expect, it } from 'vitest'
import type { EvalOpsDatasetSummary, EvalOpsExperimentSummary } from '@/types/agentEval'
import type { Agent } from '@/types/workflow'
import { buildEvalTargetRows, gateStatusView, workflowEvaluationSelection, workflowReviewSelection } from './evalOverview'

const agent = (id: string, name: string): Agent => ({ id, name, keySlug: id, projectCode: 'yudao-erp' })
const dataset = (id: number, targetId: string): EvalOpsDatasetSummary => ({
  id, tenantId: 'default', targetType: 'AGENT', targetId, name: `ds-${id}`, source: 'MANUAL', status: 'ACTIVE',
  currentVersionId: id, versionCount: 1,
})
const experiment = (id: number, targetId: string, createdAt: string): EvalOpsExperimentSummary => ({
  id, tenantId: 'default', targetType: 'AGENT', targetId, name: `exp-${id}`, datasetVersionId: 1,
  evaluatorSuiteVersionId: 1, repeatCount: 1, status: 'COMPLETED', variantCount: 2, taskCount: 2,
  completedTaskCount: 2, failedTaskCount: 0, gateStatus: 'PASSED', summary: {}, createdAt,
})

describe('eval overview', () => {
  it('pins a new-flow draft or a known SOP baseline and rejects stale review links', () => {
    const options = [{ id: 8, status: 'ACTIVE' }, { id: 0, status: 'DRAFT' }]
    const review = { kind: 'FLOW_SOP', revision: 'r3', baselineVersionId: 8 }
    const copy = { projectCode: 'erp', revision: 'r3', activeVersion: { id: 8 }, improvementReview: review } as any
    const link = { evolutionSystem: 'erp', evolutionRevision: 'r3', compareDraftTo: '8' }
    expect(workflowReviewSelection(copy, options, link)).toEqual({
      single: false, baseline: 8, candidate: 0, locked: true, stale: false,
    })
    for (const change of [{ evolutionRevision: 'r2' }, { compareDraftTo: '7' }, { evolutionSystem: 'hr' }]) {
      expect(workflowReviewSelection(copy, options, { ...link, ...change }).stale).toBe(true)
    }
    expect(workflowReviewSelection({ ...copy, improvementReview: null }, options, link).stale).toBe(true)
    const fresh = { ...copy, activeVersion: null, improvementReview: { ...review, kind: 'FLOW_NEW', baselineVersionId: null } }
    expect(workflowReviewSelection(fresh, [options[1]], { evolutionRevision: 'r3' })).toMatchObject({
      single: true, baseline: 0, locked: true, stale: false,
    })
  })

  it('preselects only a visible source version against the working copy, retaining normal defaults elsewhere', () => {
    const options = [{ id: 8, status: 'ACTIVE' }, { id: 6, status: 'ARCHIVED' }, { id: 0, status: 'DRAFT' }]
    expect(workflowEvaluationSelection(options, '6')).toEqual({ baseline: 6, candidate: 0, single: false })
    expect(workflowEvaluationSelection(options, undefined)).toEqual({ baseline: 8, candidate: 6, single: false })
    for (const missing of ['0', '91', ['6', '8'], null]) {
      expect(workflowEvaluationSelection(options, missing)).toEqual({ baseline: undefined, candidate: 0, single: false })
    }
  })

  it('groups datasets and experiments by agent, most recently tested first', () => {
    const rows = buildEvalTargetRows('AGENT',
      [agent('a1', 'ERP 助手'), agent('a2', '报表助手'), agent('a3', '没有评测')],
      [dataset(1, 'a1'), dataset(2, 'a1'), dataset(3, 'a2')],
      [experiment(10, 'a1', '2026-10-16 10:00:00'), experiment(11, 'a2', '2026-10-17 09:00:00'), experiment(12, 'a1', '2026-10-17 08:00:00')],
    )
    expect(rows.map(row => [row.targetName, row.datasetCount, row.experimentCount, row.latestExperiment?.id])).toEqual([
      ['报表助手', 1, 1, 11],
      ['ERP 助手', 2, 2, 12],
    ])
  })

  it('keeps evals of agents the user cannot list, labelled by id', () => {
    const rows = buildEvalTargetRows('AGENT',[], [dataset(1, 'gone')], [])
    expect(rows).toEqual([{ targetId: 'gone', targetName: 'gone', projectCode: '', datasetCount: 1, experimentCount: 0 }])
  })

  it('explains release gate results in words', () => {
    expect(gateStatusView('PASSED').label).toBe('可发布')
    expect(gateStatusView('FAILED').tone).toBe('danger')
  })
})
