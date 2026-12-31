import test from 'node:test'
import assert from 'node:assert/strict'
import { checkSource } from './check-retired-paths.mjs'

const examples = [
  ['PersonalMemoryGroupService.java', 'command.adoptDefault()'],
  ['memoryDirectory.ts', 'legacyTargetName(layer, group)'],
  ['WorkflowExternalApiManagementController.java', '@PostMapping("/rotate-secret")'],
  ['ControlWorkflowApiAccessMapper.java', 'SELECT secret_hash FROM control_workflow_api_access'],
  ['DatabaseCommand.java', '--adopt-legacy'],
  ['initV2.sql', "CALL add_col_if_absent('workflow', 'name', 'TEXT');"],
  ['RegistryProjectRegistrationService.java', 'scanProjectMapper.insert(project);'],
  ['RegistryEnrollmentService.java', 'entity.getProjectId() != null && valid'],
  ['PlatformDefaultAdminPasswordCheck.java', 'startsWith("{plain}")'],
  ['A2aApiKeyHash.java', 'encoder.matches(candidate, stored)'],
  ['PlatformAiApprovalService.java', '"RUNTIME_USER_MAPPING:"'],
  ['RuntimeAgentExecutionService.java', 'void clearSession(String id) {}'],
  ['RuntimeSessionMemoryService.java', 'stateStore.delete(id);'],
  ['RuntimeLearnedFlowService.java', 'String keySlug(String ref) {}'],
  ['RuntimeProxyClient.java', '"/api/agents/{agentId}/learned-flows/draft"'],
  ['PlatformTools.java', '"reachai_agent_learned_flows"'],
  ['flowEvolution.ts', '/api/flow-evolution/projects/{projectCode}/auto-enable'],
  ['RuntimeWorkflowDraftOrigin.java', 'marker.path("sourceRef")'],
  ['RuntimeEvalRehearsalPlan.java', '"APPROVAL_V1"'],
  ['initV2.sql', 'auto_enable_readonly_flows TINYINT'],
  ['SkillSandboxWorkerRegistry.java', 'endpoint + "/healthz"'],
  ['KnowledgeController.java', 'toggleChunk(id)'],
  ['CapabilityScanProjectCatalogService.java', 'persistManifestTools(project, manifest, true);'],
  ['WorkflowInteractionType.java', 'config.get("mode")'],
  ['GraphSpecToolContract.java', 'cfg.get("qualifiedName")'],
  ['workflowJavaCodegen.ts', "str(cfg.interactionType).trim() || 'PRESENT_OUTPUT'"],
  ['initV2.sql', '\x60scan_settings\x60 JSON'],
]
for (const [file, code] of examples) {
  test('rejects retired implementation in ' + file, () => assert.ok(checkSource(file, code).length))
}
test('allows current contracts and unrelated fields', () => {
  for (const [file, code] of [
    ['RuntimeWorkflowDraftOrigin.java', 'marker.path("sourceRefs")'],
    ['flowEvolution.ts', '/api/flow-evolution/projects/{projectCode}/auto-draft'],
    ['RegistryProjectRegistrationService.java', 'enrollment.consume(token, code, project.getId());'],
    ['WorkflowInteractionType.java', 'config.get("interactionType")'],
    ['RuntimeSessionMemoryService.java', 'retentionStore.claimClear(session, owner, actorHash, now);'],
    ['workflowJavaCodegen.ts', 'cfg.routePattern || cfg.toolName'],
    ['PlatformPageBridgeCommandService.java', 'request.confirmRequired()'],
  ]) assert.deepEqual(checkSource(file, code), [])
})
