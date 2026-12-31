import test from 'node:test'
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { CORE_LIMITS, checkBackendCoreStructure } from './check-backend-core-structure.mjs'

test('current repository passes backend core structure guardrails', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const res = checkBackendCoreStructure(root)
  assert.equal(res.ok, true, res.failures.join('\n'))
})

test('detects line-limit regressions when limits are exceeded', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const strict = {
    ...CORE_LIMITS,
    mcpFacadeMaxLines: 50,
    supervisorAdapterMaxLines: 50,
  }
  const res = checkBackendCoreStructure(root, strict)
  assert.equal(res.ok, false)
  assert.ok(res.failures.some(f => f.includes('McpPlatformProtocolService.java')))
  assert.ok(res.failures.some(f => f.includes('AgentScopeSupervisorRuntimeAdapter.java')))
})

test('keeps the split onboarding, approval and import entry points under review', () => {
  for (const name of ['ProjectOnboardingCheckpointService.java', 'OnboardingModuleClosedLoopPanel.vue',
    'PlatformApprovalDialog.vue', 'SkillImportDialog.vue']) {
    assert.ok(CORE_LIMITS.secondTierLimits.some(([file]) => file.endsWith('/' + name)), name)
  }
})
