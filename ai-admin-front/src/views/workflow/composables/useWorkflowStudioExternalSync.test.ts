import { effectScope, nextTick, ref, type EffectScope } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { WorkflowWorkingCopyState } from '@/types/workflow'
import { useWorkflowStudioExternalSync } from './useWorkflowStudioExternalSync'

const getWorkflowWorkingCopy = vi.hoisted(() => vi.fn())

vi.mock('@/api/workflow', () => ({
  getWorkflowWorkingCopy,
}))

function workingCopy(workflowId: string, revision: string): WorkflowWorkingCopyState {
  return {
    workflowId,
    revision,
    status: 'DRAFT',
    graphSpecJson: '{"schemaVersion":2,"nodes":[],"edges":[]}',
    canvasJson: '{}',
  }
}

const scopes: EffectScope[] = []
afterEach(() => scopes.splice(0).forEach((scope) => scope.stop()))

function createFixture(overrides: {
  workflowId?: string
  revision?: string
  minCheckIntervalMs?: number
} = {}) {
  const workflowId = ref(overrides.workflowId ?? 'wf-1')
  const studio = ref<WorkflowWorkingCopyState | null>(workingCopy(workflowId.value, overrides.revision ?? 'rev-1'))
  const loading = ref(false)
  const saving = ref(false)
  const enabled = ref(true)
  const scope = effectScope()
  scopes.push(scope)
  const sync = scope.run(() => useWorkflowStudioExternalSync({
    workflowId,
    studio,
    loading,
    saving,
    enabled,
    minCheckIntervalMs: overrides.minCheckIntervalMs ?? 0,
  }))!
  return { workflowId, studio, loading, saving, enabled, ...sync }
}

describe('useWorkflowStudioExternalSync', () => {
  beforeEach(() => {
    vi.resetAllMocks()
  })

  it('flags external revision updates, supports dismiss, and re-alerts on a newer revision', async () => {
    const fixture = createFixture()
    getWorkflowWorkingCopy.mockResolvedValueOnce({ data: workingCopy('wf-1', 'rev-2') })

    expect(await fixture.checkExternalRevision()).toBe(true)
    expect(getWorkflowWorkingCopy).toHaveBeenCalledWith('wf-1', { errorFeedback: 'local' })
    expect(fixture.hasExternalUpdate.value).toBe(true)
    expect(fixture.externalRevision.value).toBe('rev-2')

    fixture.dismissExternalUpdate()
    expect(fixture.hasExternalUpdate.value).toBe(false)

    // Same dismissed revision stays hidden
    getWorkflowWorkingCopy.mockResolvedValueOnce({ data: workingCopy('wf-1', 'rev-2') })
    expect(await fixture.checkExternalRevision()).toBe(false)
    expect(fixture.hasExternalUpdate.value).toBe(false)

    // Newer external revision shows banner again
    getWorkflowWorkingCopy.mockResolvedValueOnce({ data: workingCopy('wf-1', 'rev-3') })
    expect(await fixture.checkExternalRevision()).toBe(true)
    expect(fixture.hasExternalUpdate.value).toBe(true)
    expect(fixture.externalRevision.value).toBe('rev-3')
  })

  it('clears the notice automatically when local studio reloads or saves to a new revision', async () => {
    const fixture = createFixture()
    getWorkflowWorkingCopy.mockResolvedValueOnce({ data: workingCopy('wf-1', 'rev-2') })
    await fixture.checkExternalRevision()
    expect(fixture.hasExternalUpdate.value).toBe(true)

    fixture.studio.value = workingCopy('wf-1', 'rev-2')
    await nextTick()
    expect(fixture.hasExternalUpdate.value).toBe(false)
    expect(fixture.externalRevision.value).toBeNull()
  })

  it('ignores stale responses after workflow switches and swallows transient errors silently', async () => {
    let resolvePending!: (value: { data: WorkflowWorkingCopyState }) => void
    getWorkflowWorkingCopy.mockReturnValueOnce(new Promise((resolve) => { resolvePending = resolve }))

    const fixture = createFixture()
    const pending = fixture.checkExternalRevision()
    fixture.workflowId.value = 'wf-2'
    fixture.studio.value = workingCopy('wf-2', 'rev-a')
    await nextTick()

    resolvePending({ data: workingCopy('wf-1', 'rev-9') })
    expect(await pending).toBe(false)
    expect(fixture.hasExternalUpdate.value).toBe(false)

    getWorkflowWorkingCopy.mockRejectedValueOnce(new Error('network blip'))
    expect(await fixture.checkExternalRevision()).toBe(false)
    expect(fixture.hasExternalUpdate.value).toBe(false)
  })
})
