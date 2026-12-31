import type { RunSummary, RunType, RunEntryType } from '@/types/runops'

export function canOfferWorkflowCandidate(runType?: RunType, entryType?: RunEntryType): boolean {
  return entryType !== 'PERSONAL_APP' && entryType !== 'HOSTED_APP' && (runType === 'AGENT' || runType === 'WORKFLOW')
}

export function canReplayRun(run?: Pick<RunSummary, 'runType' | 'entryType' | 'agentId' | 'agentConfigVersionId' | 'status'>): boolean {
  return Boolean(run && (run.runType === 'AGENT' || run.runType === 'WORKFLOW')
    && run.entryType !== 'PERSONAL_APP' && run.entryType !== 'HOSTED_APP'
    && run.agentId?.trim() && Number.isSafeInteger(run.agentConfigVersionId)
    && Number(run.agentConfigVersionId) > 0 && run.status && run.status !== 'SUSPENDED')
}
