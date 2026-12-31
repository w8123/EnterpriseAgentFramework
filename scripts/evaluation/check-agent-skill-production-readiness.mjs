#!/usr/bin/env node

import { readFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { BASELINE_SCRIPTS, DM_BASELINE, MYSQL_BASELINE, SCHEMA_MANIFEST, baselineChecksums } from '../database/migration-evidence.mjs'
import { issueCollector, nonEmpty, recent, requireEvidence, timestamp } from './evidence.mjs'

export const REQUIRED_AGENT_SKILL_TABLES = Object.freeze([
  { name: 'control_internal_auth_nonce', owner: 'reachai-control-service' },
  { name: 'control_agent_skill', owner: 'reachai-control-service' },
  { name: 'control_agent_skill_version', owner: 'reachai-control-service' },
  { name: 'control_agent_skill_review', owner: 'reachai-control-service' },
  { name: 'runtime_agent_skill_binding', owner: 'reachai-runtime-service' },
])

export const REQUIRED_AGENT_SKILL_MARKET_TABLES = Object.freeze([
  { name: 'control_agent_skill_market_source', owner: 'reachai-control-service' },
  { name: 'control_agent_skill_market_import', owner: 'reachai-control-service' },
])

export const REQUIRED_AGENT_SKILL_MARKET_SOURCES = Object.freeze([
  'SKILLS_SH',
  'GITHUB',
  'ANTHROPIC_SKILLS',
  'VERCEL_AGENT_SKILLS',
  'JETBRAINS_SKILLS',
  'OPENAI_PLUGINS',
])

export const REQUIRED_AGENT_SKILL_PERMISSIONS = Object.freeze([
  'skill:read',
  'skill:import',
  'skill:review',
  'skill:publish',
  'skill:bind',
  'skill:script:approve',
])

const REQUIRED_REPOSITORY_FILES = Object.freeze([
  'docs/agent.md',
  'docs/contracts/tables.md',
  ...BASELINE_SCRIPTS,
  SCHEMA_MANIFEST,
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillPackageInspector.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillAccessPolicy.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/agentskill/AgentSkillCatalogService.java',
  'services/reachai-control-service/src/test/java/com/enterprise/ai/control/agentskill/AgentSkillControllerTest.java',
  'services/reachai-control-service/src/test/java/com/enterprise/ai/control/agentskill/AgentSkillExternalBundleProbeTest.java',
  'services/reachai-control-service/src/test/java/com/enterprise/ai/control/agentskill/AgentSkillExternalPackageProbeTest.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/skillmarket/SkillMarketController.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/skillmarket/SkillMarketService.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/skillmarket/SkillMarketHttpTransport.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/skillmarket/SkillSourceProvider.java',
  'services/reachai-control-service/src/main/java/com/enterprise/ai/control/skillmarket/GitHubSkillRepositoryClient.java',
  'services/reachai-control-service/src/test/java/com/enterprise/ai/control/skillmarket/SkillMarketControllerTest.java',
  'services/reachai-control-service/src/test/java/com/enterprise/ai/control/skillmarket/SkillMarketHttpTransportTest.java',
  'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/agent/RuntimeAgentSkillRepositoryFactory.java',
  'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/agent/RuntimeAgentSkillCacheProductionGuard.java',
  'services/reachai-runtime-service/src/test/java/com/enterprise/ai/runtime/agent/RuntimeAgentSkillCacheProductionGuardTest.java',
  'ai-admin-front/src/views/skill/SkillCenter.vue',
  'ai-admin-front/src/views/skill/components/SkillImportDialog.vue',
  'ai-admin-front/src/views/skill/components/SkillMarketCard.vue',
  'ai-admin-front/src/views/skill/skillMarketPresentation.test.ts',
  'ai-admin-front/src/views/skill/composables/useAgentSkillBundleImport.ts',
  'ai-admin-front/src/views/skill/composables/useAgentSkillBundleImport.test.ts',
  'ai-admin-front/vitest.skill.config.ts',
  'ai-admin-front/src/views/agent/AgentEdit.vue',
])

const BOOLEAN_REQUIREMENTS = Object.freeze({
  configuration: {
    true: [
      'servicesHealthy',
      'artifactsFresh',
      'serviceSecretConfigured',
      'signedResolvePassed',
      'replayRejected',
      'noncePersistenceVerified',
      'controlArtifactStorePersistent',
      'runtimeCacheWritable',
      'runtimeCacheNonTemporary',
      'quarantineWritable',
    ],
    false: ['scriptExecutionEnabled'],
  },
  externalPackage: {
    true: [
      'productionInspectorUsed',
      'unknownFilesPreserved',
      'scriptRiskFlagged',
      'codexMetadataVisible',
      'toolDependenciesVisible',
      'bundleDiscoveryPassed',
      'bundleSelectionIsolated',
      'bundleAuditTraceable',
    ],
    false: ['scriptsExecuted'],
  },
  browserWorkflow: {
    true: [
      'authorImportPassed',
      'reviewerApprovePassed',
      'reviewerPublishPassed',
      'designerBindPassed',
      'agentPublishPassed',
      'unauthorizedDenied',
      'privateIsolationPassed',
      'projectIsolationPassed',
    ],
    false: ['apiMocksUsed'],
  },
  runtimeE2e: {
    true: [
      'realModelInvoked',
      'modelSelectedLoaded',
      'alwaysInjected',
      'explicitOrdinaryConversationSkipped',
      'exactVersionTraceVisible',
      'runOpsVisible',
      'controlStatusRevalidated',
      'requiredFailureBlocked',
      'optionalFailureSkipped',
      'skillContentAbsentFromTraceMetadata',
    ],
    false: [],
  },
  tamperAndRevocation: {
    true: [
      'cacheTamperQuarantined',
      'redownloadDigestVerified',
      'digestMismatchRejected',
      'revokedCacheRejected',
    ],
    false: ['uncheckedCacheFallbackObserved'],
  },
})

function sha256Hex(value) {
  return /^[a-f0-9]{64}$/i.test(String(value || ''))
}

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

function tableColumns(sql, tableName) {
  if (!nonEmpty(sql)) return []
  const table = new RegExp(
    `CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?["\\x60]${escapeRegExp(tableName)}["\\x60]\\s*\\(([\\s\\S]*?)\\n\\)`, 'i',
  )
  const columns = sql.match(table)?.[1] ?? ''
  return [...columns.matchAll(/^[ \t]*["\x60](\w+)["\x60]/gm)].map(match => match[1].toLowerCase())
}

function inspectTableContracts({ tables, files, ownership, collector, pathPrefix }) {
  const results = []
  for (const table of tables) {
    const mysql = tableColumns(files[MYSQL_BASELINE], table.name)
    const dm = tableColumns(files[DM_BASELINE], table.name)
    const columnsMatch = mysql.length > 0 && mysql.join(',') === dm.join(',')
    const ownershipPattern = new RegExp(
      `\\|\\s*\\\`${escapeRegExp(table.name)}\\\`\\s*\\|\\s*\\\`${escapeRegExp(table.owner)}\\\`\\s*\\|`,
    )
    const ownershipDeclared = nonEmpty(ownership) && ownershipPattern.test(ownership)
    const tablePath = `${pathPrefix}.${table.name}`
    if (!mysql.length || !dm.length) {
      collector.add('BASELINE_TABLE_MISSING', tablePath, 'table must be present in both MySQL and DM initialization files')
    } else if (!columnsMatch) {
      collector.add('TABLE_COLUMN_DRIFT', tablePath, 'MySQL and DM initialization columns differ')
    }
    if (!ownershipDeclared) {
      collector.add('TABLE_OWNER_MISSING', `${tablePath}.owner`, `expected owner ${table.owner}`)
    }
    results.push({
      name: table.name,
      owner: table.owner,
      columnsMatch,
      ownershipDeclared,
    })
  }
  return results
}

async function readRepositoryFile(repoRoot, relativePath, collector) {
  try {
    return await readFile(path.resolve(repoRoot, relativePath), 'utf8')
  } catch (error) {
    collector.add('REPOSITORY_FILE_MISSING', relativePath, `required repository file cannot be read: ${error.code || error.message}`)
    return null
  }
}

export async function inspectAgentSkillRepository(repoRoot = process.cwd()) {
  const collector = issueCollector()
  const entries = await Promise.all(REQUIRED_REPOSITORY_FILES.map(async relativePath => [
    relativePath,
    await readRepositoryFile(repoRoot, relativePath, collector),
  ]))
  const files = Object.fromEntries(entries)
  let checksums = {}
  if ([...BASELINE_SCRIPTS, SCHEMA_MANIFEST].every(script => nonEmpty(files[script]))) {
    try {
      checksums = baselineChecksums(files)
    } catch (error) {
      collector.add('BASELINE_RECEIPT_INVALID', 'baselines', error.message)
    }
  } else {
    collector.add('BASELINE_FILE_MISSING', 'baselines', 'expected both initialization files and the schema manifest')
  }
  const ownership = files['docs/contracts/tables.md']
  const controlConfig = await readRepositoryFile(
    repoRoot,
    'services/reachai-control-service/src/main/resources/application.yml',
    collector,
  )
  const runtimeConfig = await readRepositoryFile(
    repoRoot,
    'services/reachai-runtime-service/src/main/resources/application.yml',
    collector,
  )

  const tableResults = inspectTableContracts({
    tables: REQUIRED_AGENT_SKILL_TABLES,
    files,
    ownership,
    collector,
    pathPrefix: 'tables',
  })
  const marketTableResults = inspectTableContracts({
    tables: REQUIRED_AGENT_SKILL_MARKET_TABLES,
    files,
    ownership,
    collector,
    pathPrefix: 'market.tables',
  })

  function inspectSeed(value, field, code) {
    const missing = BASELINE_SCRIPTS.filter(script => !files[script]?.includes(`'${value}'`))
    for (const script of missing) {
      collector.add(code, `${field}.${value}`, `seed is missing from ${script}`)
    }
    return missing.length === 0
  }
  const marketSourceResults = REQUIRED_AGENT_SKILL_MARKET_SOURCES.map(sourceKey => ({
    sourceKey,
    present: inspectSeed(sourceKey, 'market.sources', 'BASELINE_MARKET_SOURCE_MISSING'),
  }))
  const permissionResults = REQUIRED_AGENT_SKILL_PERMISSIONS.map(permission => ({
    permission,
    present: inspectSeed(permission, 'permissions', 'BASELINE_PERMISSION_MISSING'),
  }))

  const requiredConfigFragments = [
    {
      path: 'services/reachai-control-service/src/main/resources/application.yml',
      content: controlConfig,
      fragments: [
        'artifact-root: ${REACHAI_SKILL_ARTIFACT_ROOT:',
        'service-secret: ${REACHAI_INTERNAL_SERVICE_SECRET:',
        'max-package-bytes: ${REACHAI_SKILL_MAX_PACKAGE_BYTES:',
        'skill-market:',
        'allow-synthetic-proxy-dns: ${REACHAI_SKILL_MARKET_ALLOW_SYNTHETIC_PROXY_DNS:false}',
      ],
    },
    {
      path: 'services/reachai-runtime-service/src/main/resources/application.yml',
      content: runtimeConfig,
      fragments: [
        'cache-directory: ${RUNTIME_SKILL_CACHE_DIR:',
        'service-secret: ${REACHAI_INTERNAL_SERVICE_SECRET:',
        'max-package-bytes: ${RUNTIME_SKILL_MAX_PACKAGE_BYTES:',
      ],
    },
  ]
  for (const config of requiredConfigFragments) {
    for (const fragment of config.fragments) {
      if (!nonEmpty(config.content) || !config.content.includes(fragment)) {
        collector.add('CONFIG_CONTRACT_MISSING', config.path, `missing configuration contract: ${fragment}`)
      }
    }
  }

  return {
    schema: 'reachai-agent-skill-repository-readiness-v2',
    inspectedAt: new Date().toISOString(),
    repositoryReady: collector.issues.length === 0,
    baselines: checksums,
    tables: tableResults,
    permissions: permissionResults,
    market: {
      tables: marketTableResults,
      sources: marketSourceResults,
    },
    issueCount: collector.issues.length,
    issues: collector.issues,
  }
}

function requireBoolean(gate, gateName, field, expected, collector) {
  if (gate?.[field] !== expected) {
    collector.add(
      expected ? 'REQUIRED_PROOF_MISSING' : 'UNSAFE_BEHAVIOR_OBSERVED',
      `gates.${gateName}.${field}`,
      `${field} must be ${expected}`,
    )
  }
}

function validateBooleanRequirements(gates, collector) {
  for (const [gateName, requirements] of Object.entries(BOOLEAN_REQUIREMENTS)) {
    const gate = gates?.[gateName]
    for (const field of requirements.true) requireBoolean(gate, gateName, field, true, collector)
    for (const field of requirements.false) requireBoolean(gate, gateName, field, false, collector)
  }
}

export function evaluateAgentSkillDeploymentEvidence(evidence, {
  expectedMigrationChecksums = {},
  now = new Date(),
  maxEvidenceAgeDays = 30,
} = {}) {
  const collector = issueCollector()
  const nowMs = now instanceof Date ? now.getTime() : new Date(now).getTime()
  const maxAge = Number(maxEvidenceAgeDays)
  if (!Number.isFinite(nowMs)) throw new Error('now must be a valid date')
  if (!Number.isInteger(maxAge) || maxAge < 1 || maxAge > 365) {
    throw new Error('maxEvidenceAgeDays must be an integer between 1 and 365')
  }

  if (evidence?.schema !== 'reachai-agent-skill-production-evidence-v2') {
    collector.add('SCHEMA_MISMATCH', 'schema', 'unsupported Agent Skill deployment evidence schema')
  }
  const environment = evidence?.environment || {}
  if (!nonEmpty(environment.name)) {
    collector.add('ENVIRONMENT_NAME_REQUIRED', 'environment.name', 'environment name is required')
  }
  if (!['development', 'staging', 'production'].includes(environment.classification)) {
    collector.add(
      'ENVIRONMENT_CLASSIFICATION_INVALID',
      'environment.classification',
      'classification must be development, staging, or production',
    )
  }
  if (!nonEmpty(environment.sourceRevision)) {
    collector.add('SOURCE_REVISION_REQUIRED', 'environment.sourceRevision', 'source revision is required')
  }
  if (!nonEmpty(environment.artifactRef)) {
    collector.add('ARTIFACT_REF_REQUIRED', 'environment.artifactRef', 'deployed artifact evidence is required')
  }
  if (['staging', 'production'].includes(environment.classification) && !nonEmpty(environment.changeId)) {
    collector.add('CHANGE_ID_REQUIRED', 'environment.changeId', 'staging and production evidence requires an approved change identifier')
  }

  const migration = evidence?.migration || {}
  const expected = BASELINE_SCRIPTS.includes(migration.script) && Object.hasOwn(expectedMigrationChecksums, migration.script)
    ? expectedMigrationChecksums[migration.script] : null
  if (!sha256Hex(expected)) {
    collector.add('MIGRATION_SCRIPT_MISMATCH', 'migration.script',
      'expected the current MySQL or DM initialization file')
  }
  if (migration.status !== 'PASSED') {
    collector.add('MIGRATION_NOT_PASSED', 'migration.status', 'migration status must be PASSED')
  }
  if (!sha256Hex(migration.checksumSha256)) {
    collector.add('MIGRATION_CHECKSUM_INVALID', 'migration.checksumSha256', 'migration checksum must be SHA-256')
  } else if (sha256Hex(expected) && migration.checksumSha256.toLowerCase() !== expected.toLowerCase()) {
    collector.add('MIGRATION_CHECKSUM_MISMATCH', 'migration.checksumSha256', 'executed migration differs from the repository script')
  }
  if (timestamp(migration.executedAt) == null) {
    collector.add('MIGRATION_TIMESTAMP_INVALID', 'migration.executedAt', 'migration execution timestamp is required')
  }
  if (!recent(migration.readbackObservedAt, nowMs, maxAge)) {
    collector.add('MIGRATION_READBACK_STALE', 'migration.readbackObservedAt', `schema readback must be no older than ${maxAge} days`)
  }
  if (!nonEmpty(migration.evidenceRef)) {
    collector.add('EVIDENCE_REF_REQUIRED', 'migration.evidenceRef', 'migration readback evidence is required')
  }

  const tableEvidence = Array.isArray(migration.tables) ? migration.tables : []
  for (const expected of REQUIRED_AGENT_SKILL_TABLES) {
    const matches = tableEvidence.filter(item => item?.name === expected.name)
    const pathName = `migration.tables[${expected.name}]`
    if (matches.length === 0) {
      collector.add('TABLE_READBACK_MISSING', pathName, 'required table readback is missing')
      continue
    }
    if (matches.length > 1) {
      collector.add('TABLE_READBACK_DUPLICATE', pathName, 'table readback must contain one authoritative row')
      continue
    }
    const table = matches[0]
    if (table.exists !== true) collector.add('TABLE_NOT_PRESENT', `${pathName}.exists`, 'table must exist')
    if (table.owner !== expected.owner) {
      collector.add('TABLE_OWNER_MISMATCH', `${pathName}.owner`, `expected ${expected.owner}`)
    }
    if (table.columnContractVerified !== true) {
      collector.add('TABLE_COLUMN_CONTRACT_UNVERIFIED', `${pathName}.columnContractVerified`, 'column and index contract must be verified')
    }
  }

  const permissionEvidence = Array.isArray(migration.permissions) ? migration.permissions : []
  for (const permission of REQUIRED_AGENT_SKILL_PERMISSIONS) {
    const matches = permissionEvidence.filter(item => item?.permission === permission)
    const pathName = `migration.permissions[${permission}]`
    if (matches.length !== 1 || matches[0]?.exists !== true) {
      collector.add('PERMISSION_READBACK_MISSING', pathName, 'permission must exist exactly once')
    }
  }
  if (migration.roleGrantsReadbackPassed !== true) {
    collector.add('ROLE_GRANTS_UNVERIFIED', 'migration.roleGrantsReadbackPassed', 'role-to-permission grants must be read back')
  }

  const gates = evidence?.gates || {}
  for (const gateName of Object.keys(BOOLEAN_REQUIREMENTS)) {
    requireEvidence(gates[gateName], `gates.${gateName}`, collector, nowMs, maxAge)
  }
  validateBooleanRequirements(gates, collector)

  const externalPackage = gates.externalPackage || {}
  if (!nonEmpty(externalPackage.packageIdentity)) {
    collector.add('PACKAGE_IDENTITY_REQUIRED', 'gates.externalPackage.packageIdentity', 'external package identity is required')
  }
  for (const field of ['sourceSha256', 'contentTreeSha256']) {
    if (!sha256Hex(externalPackage[field])) {
      collector.add('PACKAGE_DIGEST_INVALID', `gates.externalPackage.${field}`, `${field} must be SHA-256`)
    }
  }
  if (!sha256Hex(externalPackage.bundleSourceSha256)) {
    collector.add('BUNDLE_DIGEST_INVALID', 'gates.externalPackage.bundleSourceSha256',
      'bundleSourceSha256 must be SHA-256')
  }
  if (!nonEmpty(externalPackage.bundleSkillRoot)) {
    collector.add('BUNDLE_SKILL_ROOT_REQUIRED', 'gates.externalPackage.bundleSkillRoot',
      'selected repository or plugin Skill root is required')
  }

  const browser = gates.browserWorkflow || {}
  if (browser.mode !== 'REAL_SERVICE') {
    collector.add('BROWSER_NOT_REAL_SERVICE', 'gates.browserWorkflow.mode', 'browser workflow must use deployed services')
  }
  if (!Number.isInteger(browser.independentPrincipalCount) || browser.independentPrincipalCount < 4) {
    collector.add('BROWSER_PRINCIPALS_INSUFFICIENT', 'gates.browserWorkflow.independentPrincipalCount', 'at least four independent role principals are required')
  }

  const runtime = gates.runtimeE2e || {}
  if (runtime.host !== 'AGENTSCOPE') {
    collector.add('RUNTIME_HOST_MISMATCH', 'gates.runtimeE2e.host', 'current live evidence must use AGENTSCOPE')
  }
  if (runtime.hostE2e !== 'PASSED') {
    collector.add('HOST_E2E_NOT_PASSED', 'gates.runtimeE2e.hostE2e', 'real Host E2E must be PASSED')
  }
  if (!Array.isArray(runtime.traceIds) || runtime.traceIds.length < 2
      || runtime.traceIds.some(value => !nonEmpty(value))) {
    collector.add('TRACE_EVIDENCE_INSUFFICIENT', 'gates.runtimeE2e.traceIds', 'MODEL_SELECTED and ALWAYS require trace identifiers')
  }

  const deploymentReady = collector.issues.length === 0
  return {
    schema: 'reachai-agent-skill-production-readiness-v1',
    environment: {
      name: environment.name || null,
      classification: environment.classification || null,
      changeId: environment.changeId || null,
      sourceRevision: environment.sourceRevision || null,
      artifactRef: environment.artifactRef || null,
    },
    evaluatedAt: new Date(nowMs).toISOString(),
    deploymentReady,
    productionPromotionEligible: deploymentReady && ['staging', 'production'].includes(environment.classification),
    issueCount: collector.issues.length,
    issues: collector.issues,
  }
}

function argument(name) {
  const prefix = `--${name}=`
  const value = process.argv.slice(2).find(item => item.startsWith(prefix))
  return value ? value.slice(prefix.length) : null
}

async function main() {
  const repoRoot = path.resolve(argument('repo') || process.cwd())
  const repository = await inspectAgentSkillRepository(repoRoot)
  const evidencePath = argument('evidence') || process.env.REACHAI_AGENT_SKILL_PRODUCTION_EVIDENCE
  if (!evidencePath) {
    process.stdout.write(`${JSON.stringify(repository, null, 2)}\n`)
    if (!repository.repositoryReady) process.exitCode = 1
    return
  }

  const evidence = JSON.parse(await readFile(path.resolve(evidencePath), 'utf8'))
  const deployment = evaluateAgentSkillDeploymentEvidence(evidence, {
    expectedMigrationChecksums: repository.baselines,
    maxEvidenceAgeDays: Number(
      argument('max-age-days') || process.env.REACHAI_AGENT_SKILL_EVIDENCE_MAX_AGE_DAYS || 30,
    ),
  })
  const report = {
    schema: 'reachai-agent-skill-readiness-report-v1',
    ready: repository.repositoryReady && deployment.deploymentReady,
    productionPromotionEligible: repository.repositoryReady && deployment.productionPromotionEligible,
    repository,
    deployment,
  }
  process.stdout.write(`${JSON.stringify(report, null, 2)}\n`)
  if (!report.ready) process.exitCode = 1
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(error => {
    process.stderr.write(`${error.message}\n`)
    process.exitCode = 2
  })
}
