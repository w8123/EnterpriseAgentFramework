import { describe, expect, it } from 'vitest'
import { canOfferWorkflowCandidate, canReplayRun } from './runOpsActionEligibility'

describe('RunOps action eligibility', () => {
  const root = { entryType: 'EMBED', agentId: 'app', agentConfigVersionId: 10, status: 'COMPLETED' } as const
  it.each(['AGENT', 'WORKFLOW'] as const)('keeps workflow actions for %s runs', (runType) => {
    expect(canOfferWorkflowCandidate(runType)).toBe(true)
    expect(canReplayRun({ ...root, runType })).toBe(true)
    expect(canReplayRun({ ...root, runType, agentId: undefined })).toBe(false)
    expect(canReplayRun({ ...root, runType, agentConfigVersionId: undefined })).toBe(false)
    expect(canReplayRun({ ...root, runType, status: 'SUSPENDED' })).toBe(false)
  })

  it.each(['AGENT', 'WORKFLOW'] as const)('keeps personal %s runs private', (runType) => {
    expect(canOfferWorkflowCandidate(runType, 'PERSONAL_APP')).toBe(false)
    expect(canReplayRun({ ...root, runType, entryType: 'PERSONAL_APP' })).toBe(false)
    expect(canReplayRun({ ...root, runType, entryType: 'HOSTED_APP' })).toBe(false)
    expect(canOfferWorkflowCandidate(runType, 'HOSTED_APP')).toBe(false)
  })

  it.each(['MCP', 'CONSOLE_HTTP_API', 'CONSOLE_CAPABILITY'] as const)('does not offer workflow actions for %s runs', (runType) => {
    expect(canOfferWorkflowCandidate(runType)).toBe(false)
    expect(canReplayRun({ ...root, runType })).toBe(false)
  })

  it('does not guess actions before the run type is known', () => {
    expect(canOfferWorkflowCandidate()).toBe(false)
    expect(canReplayRun()).toBe(false)
  })
})
