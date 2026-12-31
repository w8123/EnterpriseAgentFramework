import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { MYSQL_BASELINE, DM_BASELINE, repositoryMigrationChecksums } from '../database/migration-evidence.mjs'

import {
  evaluateAgentSkillDeploymentEvidence,
  inspectAgentSkillRepository,
  REQUIRED_AGENT_SKILL_MARKET_SOURCES,
  REQUIRED_AGENT_SKILL_MARKET_TABLES,
  REQUIRED_AGENT_SKILL_PERMISSIONS,
  REQUIRED_AGENT_SKILL_TABLES,
} from './check-agent-skill-production-readiness.mjs'

const NOW = '2026-08-23T16:00:00.000Z'
const OBSERVED = '2026-08-23T15:00:00.000Z'

function passingEvidence(checksum, classification = 'development') {
  const gate = extra => ({
    status: 'PASSED',
    observedAt: OBSERVED,
    evidenceRef: 'evidence://skill-release/run-42',
    ...extra,
  })
  return {
    schema: 'reachai-agent-skill-production-evidence-v2',
    environment: {
      name: 'skill-e2e-local',
      classification,
      changeId: classification === 'development' ? null : 'CHG-42',
      sourceRevision: 'worktree-20260823-skill',
      artifactRef: 'artifact://reachai/build-42',
    },
    migration: {
      script: MYSQL_BASELINE,
      status: 'PASSED',
      checksumSha256: checksum,
      executedAt: OBSERVED,
      readbackObservedAt: OBSERVED,
      evidenceRef: 'evidence://skill-release/mysql-readback',
      tables: REQUIRED_AGENT_SKILL_TABLES.map(table => ({
        ...table,
        exists: true,
        columnContractVerified: true,
      })),
      permissions: REQUIRED_AGENT_SKILL_PERMISSIONS.map(permission => ({ permission, exists: true })),
      roleGrantsReadbackPassed: true,
    },
    gates: {
      configuration: gate({
        servicesHealthy: true,
        artifactsFresh: true,
        serviceSecretConfigured: true,
        signedResolvePassed: true,
        replayRejected: true,
        noncePersistenceVerified: true,
        controlArtifactStorePersistent: true,
        runtimeCacheWritable: true,
        runtimeCacheNonTemporary: true,
        quarantineWritable: true,
        scriptExecutionEnabled: false,
      }),
      externalPackage: gate({
        packageIdentity: 'community/playwright@1.0.0',
        sourceSha256: 'a'.repeat(64),
        contentTreeSha256: 'b'.repeat(64),
        bundleSourceSha256: 'c'.repeat(64),
        bundleSkillRoot: 'skills-main/skills/playwright',
        productionInspectorUsed: true,
        unknownFilesPreserved: true,
        scriptRiskFlagged: true,
        codexMetadataVisible: true,
        toolDependenciesVisible: true,
        bundleDiscoveryPassed: true,
        bundleSelectionIsolated: true,
        bundleAuditTraceable: true,
        scriptsExecuted: false,
      }),
      browserWorkflow: gate({
        mode: 'REAL_SERVICE',
        independentPrincipalCount: 4,
        authorImportPassed: true,
        reviewerApprovePassed: true,
        reviewerPublishPassed: true,
        designerBindPassed: true,
        agentPublishPassed: true,
        unauthorizedDenied: true,
        privateIsolationPassed: true,
        projectIsolationPassed: true,
        apiMocksUsed: false,
      }),
      runtimeE2e: gate({
        host: 'AGENTSCOPE',
        hostE2e: 'PASSED',
        traceIds: ['trace-model-selected', 'trace-always'],
        realModelInvoked: true,
        modelSelectedLoaded: true,
        alwaysInjected: true,
        explicitOrdinaryConversationSkipped: true,
        exactVersionTraceVisible: true,
        runOpsVisible: true,
        controlStatusRevalidated: true,
        requiredFailureBlocked: true,
        optionalFailureSkipped: true,
        skillContentAbsentFromTraceMetadata: true,
      }),
      tamperAndRevocation: gate({
        cacheTamperQuarantined: true,
        redownloadDigestVerified: true,
        digestMismatchRejected: true,
        revokedCacheRejected: true,
        uncheckedCacheFallbackObserved: false,
      }),
    },
  }
}

test('repository checks both initialization files, owners, permissions, and configuration', async () => {
  const result = await inspectAgentSkillRepository()
  assert.equal(result.repositoryReady, true, JSON.stringify(result.issues, null, 2))
  assert.equal(result.issueCount, 0)
  assert.deepEqual(Object.keys(result.baselines), ['sql/initV2.sql', 'sql/dm/init.sql'])
  for (const [script, checksum] of Object.entries(result.baselines)) {
    assert.equal(checksum, createHash('sha256').update(await readFile(script)).digest('hex'))
  }
  assert.equal(result.tables.length, REQUIRED_AGENT_SKILL_TABLES.length)
  assert.equal(result.market.tables.length, REQUIRED_AGENT_SKILL_MARKET_TABLES.length)
  assert.ok([...result.tables, ...result.market.tables].every(table => table.columnsMatch && table.ownershipDeclared))
  assert.equal(result.permissions.length, REQUIRED_AGENT_SKILL_PERMISSIONS.length)
  assert.ok(result.permissions.every(permission => permission.present))
  assert.equal(result.market.sources.length, REQUIRED_AGENT_SKILL_MARKET_SOURCES.length)
  assert.ok(result.market.sources.every(source => source.present))
})

test('complete development evidence is deployment ready but cannot authorize production promotion', async () => {
  const repository = await inspectAgentSkillRepository()
  const result = evaluateAgentSkillDeploymentEvidence(
    passingEvidence(repository.baselines[MYSQL_BASELINE]),
    { expectedMigrationChecksums: repository.baselines, now: NOW },
  )
  assert.equal(result.deploymentReady, true, JSON.stringify(result.issues, null, 2))
  assert.equal(result.productionPromotionEligible, false)
})

test('complete staging evidence can authorize promotion', async () => {
  const repository = await inspectAgentSkillRepository()
  const result = evaluateAgentSkillDeploymentEvidence(
    passingEvidence(repository.baselines[MYSQL_BASELINE], 'staging'),
    { expectedMigrationChecksums: repository.baselines, now: NOW },
  )
  assert.equal(result.deploymentReady, true, JSON.stringify(result.issues, null, 2))
  assert.equal(result.productionPromotionEligible, true)
})

test('only a complete initialization file with independent Skill schema readback can pass', async () => {
  const expectedMigrationChecksums = await repositoryMigrationChecksums()
  const options = { expectedMigrationChecksums, now: NOW }
  for (const script of [MYSQL_BASELINE, DM_BASELINE]) {
    const evidence = passingEvidence(expectedMigrationChecksums[script])
    evidence.migration.script = script
    const result = evaluateAgentSkillDeploymentEvidence(evidence, options)
    assert.equal(result.deploymentReady, true, JSON.stringify(result.issues, null, 2))
    evidence.migration.tables[0].columnContractVerified = false
    const missingReadback = evaluateAgentSkillDeploymentEvidence(evidence, options)
    assert.equal(missingReadback.deploymentReady, false)
    assert.ok(missingReadback.issues.some(issue => issue.code === 'TABLE_COLUMN_CONTRACT_UNVERIFIED'))
  }
  for (const [baseline, ledger] of [
    [MYSQL_BASELINE, 'sql/database/upgrade.sql'], [DM_BASELINE, 'sql/database/dm/upgrade.sql'],
  ]) {
    const sql = await readFile(baseline, 'utf8')
    const receipt = sql.match(/'20261230\.01'\s*,\s*'([a-f0-9]{64})'\s*,\s*'BASELINE'/)[1]
    for (const script of [ledger, ledger + '#20261230.01', ledger + '#20261228.01']) {
      const evidence = passingEvidence(expectedMigrationChecksums[baseline])
      evidence.migration.script = script
      const invalid = evaluateAgentSkillDeploymentEvidence(evidence, options)
      assert.equal(invalid.deploymentReady, false)
      assert.ok(invalid.issues.some(issue => issue.code === 'MIGRATION_SCRIPT_MISMATCH'))
    }
    const mislabeled = passingEvidence(receipt)
    mislabeled.migration.script = baseline
    const result = evaluateAgentSkillDeploymentEvidence(mislabeled, options)
    assert.equal(result.deploymentReady, false)
    assert.ok(result.issues.some(issue => issue.code === 'MIGRATION_CHECKSUM_MISMATCH'))
  }
})

test('schema drift, missing permissions, and migration checksum mismatch fail closed', async () => {
  const repository = await inspectAgentSkillRepository()
  const evidence = passingEvidence('c'.repeat(64))
  evidence.migration.tables = evidence.migration.tables.filter(table => table.name !== 'control_agent_skill_review')
  evidence.migration.permissions[0].exists = false
  evidence.migration.roleGrantsReadbackPassed = false
  const result = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(result.deploymentReady, false)
  assert.ok(result.issues.some(issue => issue.code === 'MIGRATION_CHECKSUM_MISMATCH'))
  assert.ok(result.issues.some(issue => issue.code === 'TABLE_READBACK_MISSING'))
  assert.ok(result.issues.some(issue => issue.code === 'PERMISSION_READBACK_MISSING'))
  assert.ok(result.issues.some(issue => issue.code === 'ROLE_GRANTS_UNVERIFIED'))
})

test('mocked browser evidence and unsafe runtime configuration cannot pass', async () => {
  const repository = await inspectAgentSkillRepository()
  const evidence = passingEvidence(repository.baselines[MYSQL_BASELINE])
  evidence.gates.configuration.signedResolvePassed = false
  evidence.gates.configuration.replayRejected = false
  evidence.gates.configuration.scriptExecutionEnabled = true
  evidence.gates.browserWorkflow.mode = 'API_MOCK'
  evidence.gates.browserWorkflow.apiMocksUsed = true
  evidence.gates.browserWorkflow.independentPrincipalCount = 1
  const result = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(result.deploymentReady, false)
  assert.ok(result.issues.some(issue => issue.path === 'gates.configuration.signedResolvePassed'))
  assert.ok(result.issues.some(issue => issue.path === 'gates.configuration.scriptExecutionEnabled'))
  assert.ok(result.issues.some(issue => issue.code === 'BROWSER_NOT_REAL_SERVICE'))
  assert.ok(result.issues.some(issue => issue.code === 'BROWSER_PRINCIPALS_INSUFFICIENT'))
})

test('repository bundle discovery and selection evidence cannot be omitted', async () => {
  const repository = await inspectAgentSkillRepository()
  const evidence = passingEvidence(repository.baselines[MYSQL_BASELINE])
  evidence.gates.externalPackage.bundleSourceSha256 = 'not-a-digest'
  evidence.gates.externalPackage.bundleSkillRoot = ''
  evidence.gates.externalPackage.bundleDiscoveryPassed = false
  evidence.gates.externalPackage.bundleSelectionIsolated = false
  evidence.gates.externalPackage.bundleAuditTraceable = false
  const result = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(result.deploymentReady, false)
  assert.ok(result.issues.some(issue => issue.code === 'BUNDLE_DIGEST_INVALID'))
  assert.ok(result.issues.some(issue => issue.code === 'BUNDLE_SKILL_ROOT_REQUIRED'))
  assert.ok(result.issues.some(issue => issue.path === 'gates.externalPackage.bundleDiscoveryPassed'))
  assert.ok(result.issues.some(issue => issue.path === 'gates.externalPackage.bundleSelectionIsolated'))
  assert.ok(result.issues.some(issue => issue.path === 'gates.externalPackage.bundleAuditTraceable'))
})

test('format-only compatibility and unchecked cache fallback cannot masquerade as Host E2E', async () => {
  const repository = await inspectAgentSkillRepository()
  const evidence = passingEvidence(repository.baselines[MYSQL_BASELINE])
  evidence.gates.runtimeE2e.host = 'CODEX'
  evidence.gates.runtimeE2e.hostE2e = 'FORMAT_VERIFIED'
  evidence.gates.runtimeE2e.realModelInvoked = false
  evidence.gates.runtimeE2e.traceIds = ['trace-only-one-mode']
  evidence.gates.tamperAndRevocation.revokedCacheRejected = false
  evidence.gates.tamperAndRevocation.uncheckedCacheFallbackObserved = true
  const result = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(result.deploymentReady, false)
  assert.ok(result.issues.some(issue => issue.code === 'RUNTIME_HOST_MISMATCH'))
  assert.ok(result.issues.some(issue => issue.code === 'HOST_E2E_NOT_PASSED'))
  assert.ok(result.issues.some(issue => issue.code === 'TRACE_EVIDENCE_INSUFFICIENT'))
  assert.ok(result.issues.some(issue => issue.path === 'gates.tamperAndRevocation.uncheckedCacheFallbackObserved'))
})

test('stale evidence and placeholder fixture remain ineligible', async () => {
  const repository = await inspectAgentSkillRepository()
  const evidence = passingEvidence(repository.baselines[MYSQL_BASELINE])
  for (const gate of Object.values(evidence.gates)) gate.observedAt = '2025-01-01T00:00:00.000Z'
  evidence.migration.readbackObservedAt = '2025-01-01T00:00:00.000Z'
  const stale = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(stale.deploymentReady, false)
  assert.ok(stale.issues.some(issue => issue.code === 'EVIDENCE_STALE_OR_INVALID'))

  const fixture = JSON.parse(await readFile('scripts/fixtures/agent-skill-production-evidence.example.json', 'utf8'))
  const placeholder = evaluateAgentSkillDeploymentEvidence(fixture, {
    expectedMigrationChecksums: repository.baselines,
    now: NOW,
  })
  assert.equal(placeholder.deploymentReady, false)
  assert.ok(placeholder.issueCount > 0)
})

test('a missing SkillCenter source generates exactly one repository issue', async () => {
  const result = await inspectAgentSkillRepository('scripts/evaluation')
  const missing = result.issues.filter(issue => issue.code === 'REPOSITORY_FILE_MISSING'
    && issue.path === 'ai-admin-front/src/views/skill/SkillCenter.vue')
  assert.equal(missing.length, 1)
})
