#!/usr/bin/env node

import { readFileSync } from 'node:fs'
import { basename } from 'node:path'
import { pathToFileURL } from 'node:url'
import { javaFiles } from './java-sources.mjs'

// Only production entry points belong here. Archived migrations, published packages,
// fixtures and adapters for external document formats have separate lifecycles.
const guards = [
  [/^PersonalMemory.*\.java$/, /\b(?:LEGACY|LEGACY_DOMAIN|adoptDefault|legacyDestination)\b/, 'Use explicit platform or business ownership and group origin.'],
  [/^(?:memoryDirectory\.ts|MemoryDirectory\.vue|MemoryWorkspace\.vue|memory\.ts)$/, /\b(?:adoptDefault|legacyTargetName|LEGACY|adoptGroup)\b/, 'Select system groups by origin only.'],
  [/^WorkflowExternalApi.*\.java$|^workflow\.ts$|^WorkflowStudioExternalApiDrawer\.vue$/, /rotate-secret|rotateWorkflowExternalApiSecret|[sS]ecretVersion\b|[sS]ecretRotatedAt\b/, 'Only named workflow API keys are credentials.'],
  [/^ControlWorkflowApiAccess(?:Entity|Mapper)\.java$/, /[sS]ecret(?:Hint|Hash|Version)|secret_hash|touchLastUsed/, 'Access controls the master switch only.'],
  [/^(?:SchemaManager|SchemaBootstrap|DatabaseCommand)\.java$/, /adopt-legacy|\bADOPT\b|\bLEGACY\b|cutover_\d+/, 'Install into an empty database or apply managed increments.'],
  [/^initV2\.sql$/, /^(?:CALL |DROP |UPDATE |ALTER TABLE |PREPARE |CREATE PROCEDURE )|DEFAULT 'LEGACY'/mi, 'Put final columns, indexes and data directly in the fresh schema.'],
  [/^RegistryProjectRegistrationService\.java$/, /scanProjectMapper\s*\.\s*insert\s*\(|checkLegacyToken/, 'Registration requires a pending project.'],
  [/^RegistryEnrollmentService\.java$/, /checkLegacyToken|entity\.getProjectId\(\)\s*!=\s*null\s*&&/, 'The token must be bound to the project.'],
  [/^Platform(IdentityController|DefaultAdminPasswordCheck)\.java$/, /\{plain\}/, 'Reset unsupported credentials offline.'],
  [/^A2aApiKeyHash\.java$/, /legacyInputFits|encoder\.matches\(\s*(raw|candidate)\s*,/, 'Use the current API key verifier.'],
  [/^PlatformAiApprovalService\.java$/, /RUNTIME_USER_MAPPING:/, 'Validate identity changes against the current subject format.'],
  [/^RuntimeAgentExecutionService\.java$/, /void\s+clearSession\s*\(\s*String\s+\w+\s*\)/, 'Session clearing requires a trusted identity.'],
  [/^RuntimeSessionMemoryService\.java$/, /stateStore\.delete\s*\(|\.set\([^;\n]*::getStatus,\s*RuntimeSessionRetentionStore\.CLEARED/, 'Clear persistent sessions through the retention service.'],
  [/\.(?:java|vue|ts)$/, /\/learned-flows\b|\bagent_learned_flow(?:s|_draft_create)\b|reachai_agent_learned_flow(?:s|_draft_create)\b|RuntimeLearnedFlowAutoEnabler|autoEnableReadonlyFlows|flow-evolution\/projects\/[^\s]*\/auto-enable\b|learned-flow\.auto-enable\b/i, 'Use the flow improvement workspace and auto-draft policy.'],
  [/^(?:RuntimeWorkflowDraftOrigin|RuntimeWorkflowDefinitionService|RuntimeLearnedFlowService)\.java$/, /"LEARNED_FLOW"|(?:\.path|\.put)\("sourceRef"[,)]/, 'Read and write the ordered FLOW_NEW draft origin.'],
  [/^(?:RuntimeEvalRehearsal\w*\.java|RuntimeWorkflowSimulation\.java|WorkflowSimulation\.java|RehearsalCases\.vue|agentEval\.ts)$/, /simulatedModels|APPROVAL_V1/, 'Use current rehearsal evidence without model stand-ins.'],
  [/^initV2\.sql$/, /auto_enable_readonly_flows/i, 'New projects default to manual drafting.'],
  [/^RuntimeLearnedFlowService\.java$/, /String\s+keySlug\s*\(\s*String\s+\w+\s*\)|candidateKeySlugs\s*\(/, 'Generate one project-scoped identifier.'],
  [/^SkillSandboxWorkerRegistry\.java$/, /probeLegacyHealthz|["']\/healthz["']/, 'Worker inspection requires the signed endpoint.'],
  [/\.java$/, /\b(?:persistManifestTools|OpenApiToolManifestScanner|toggleChunk)\b/, 'Do not restore a retired scanner writer or unversioned chunk mutation.'],
  [/^CapabilityScanProjectCatalogService\.java$/, /\bboolean\s+merge\b|\b(?:toolCount|toolNames)\b/, 'Return HTTP inventory statistics only.'],
  [/^WorkflowInteractionType\.java$/, /config\.get\("(mode|type)"\)/, 'Read interactionType only.'],
  [/^GraphSpecToolContract\.java$/, /(?:config|cfg)\.get\("(ref|qualifiedName|toolName)"\)/, 'Resolve tool targets through node.ref.'],
  [/^workflow(Java|Polyglot)Codegen\.ts$/, /cfg\.route\b|cfg\.ref\b|cfg\.qualifiedName\b|cfg\.interactionType\).*\|\|\s*['"]PRESENT_OUTPUT/, 'Export the canonical GraphSpec only.'],
  [/^initV2\.sql$/, /(?:\x60tool_count\x60|\x60scan_settings\x60|历史令牌为空)/, 'Do not restore retired project columns or unbound enrollment tokens.'],
]

export function checkSource(file, source) {
  const errors = []
  for (const [target, pattern, message] of guards) {
    if (!target.test(basename(file))) continue
    const match = pattern.exec(source)
    if (match) errors.push(file + ':' + source.slice(0, match.index).split('\n').length + ' ' + message)
  }
  return errors
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const files = [
    ...javaFiles('shared/reachai-database/src/main/java'),
    'shared/ai-common/src/main/java/com/enterprise/ai/common/bootstrap/SchemaBootstrap.java',
    ...['api/flowEvolution.ts', 'views/evolution/FlowEvolutionCenter.vue', 'types/agentEval.ts',
      'views/runops/components/RehearsalCases.vue', 'api/workflow.ts', 'types/workflow.ts', 'types/memory.ts', 'components/memory/memoryDirectory.ts',
      'components/memory/MemoryDirectory.vue', 'components/memory/MemoryWorkspace.vue',
      'views/workflow/studio-overlays/WorkflowStudioExternalApiDrawer.vue'].map(path => 'ai-admin-front/src/' + path),
    'sql/initV2.sql', 'ai-admin-front/src/utils/workflowJavaCodegen.ts',
    'ai-admin-front/src/utils/workflowPolyglotCodegen.ts']
  for (const service of ['runtime', 'control', 'capability', 'knowledge']) {
    files.push(...javaFiles('services/reachai-' + service + '-service/src/main/java'))
  }
  const errors = files.flatMap(file => checkSource(file, readFileSync(file, 'utf8')))
  if (errors.length) {
    console.error(errors.join('\n'))
    process.exitCode = 1
  } else {
    console.log('Retired execution and storage paths checked.')
  }
}
