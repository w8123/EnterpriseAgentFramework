import fs from 'node:fs'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

export const CORE_LIMITS = {
  mcpFacadeMaxLines: 500,
  mcpPackageFileMaxLines: 950,
  supervisorAdapterMaxLines: 850,
  supervisorPackageFileMaxLines: 1050,
  secondTierLimits: [
    ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/aicoding/onboarding/ProjectOnboardingCheckpointService.java', 1500],
    ['services/reachai-control-service/src/main/java/com/enterprise/ai/control/runtime/ControlRuntimePublicController.java', 1250],
    ['services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/workflow/RuntimeProjectWorkflowExecutionService.java', 1250],
    ['services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/agent/RuntimeAgentConfigService.java', 1250],
    ['ai-admin-front/src/views/workflow/WorkflowList.vue', 1250],
    ['ai-admin-front/src/views/registry/ProjectBusinessResources.vue', 1250],
    ['ai-admin-front/src/views/registry/components/OnboardingModuleClosedLoopPanel.vue', 2250],
    ['ai-admin-front/src/components/personal-work/PlatformApprovalDialog.vue', 700],
    ['ai-admin-front/src/views/skill/components/SkillImportDialog.vue', 925],
  ],
}

const MCP_DOMAIN_HANDLERS = [
  'McpPlatformKnowledgeTools',
  'McpPlatformCapabilityTools',
  'McpPlatformIntegrationCodingTools',
  'McpPlatformWorkflowAgentTools',
  'McpPlatformModelSkillTools',
  'McpPlatformRunAutomationEvalTools',
  'McpPlatformGovernanceHubTools',
]

const SUPERVISOR_DIRECT_COLLABORATORS = [
  'SupervisorPromptSupport',
  'SupervisorRunState',
  'SupervisorToolFactoryAndDelegationRunner',
  'SupervisorTurnFinalizer',
]

const SUPERVISOR_REQUIRED_FILES = [
  ...SUPERVISOR_DIRECT_COLLABORATORS,
  'SupervisorWorkflowToolRunner',
]

function countLines(text) {
  return text.replaceAll('\r\n', '\n').split('\n').length
}

export function checkBackendCoreStructure(root = process.cwd(), limits = CORE_LIMITS) {
  const failures = []

  function readRequired(relPath) {
    const full = path.join(root, relPath)
    if (!fs.existsSync(full)) {
      failures.push(`missing required file: ${relPath}`)
      return null
    }
    return fs.readFileSync(full, 'utf8')
  }

  // 1. Platform MCP protocol facade & domain package
  const mcpPkgRel = 'services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/platform'
  const mcpFacadeRel = `${mcpPkgRel}/McpPlatformProtocolService.java`
  const mcpFacade = readRequired(mcpFacadeRel)
  let mcpFacadeLines = 0
  if (mcpFacade !== null) {
    mcpFacadeLines = countLines(mcpFacade)
    if (mcpFacadeLines > limits.mcpFacadeMaxLines) {
      failures.push(`McpPlatformProtocolService.java has ${mcpFacadeLines} lines; limit is ${limits.mcpFacadeMaxLines}`)
    }
    if (/new\s+Tool\s*\(/.test(mcpFacade)) {
      failures.push('McpPlatformProtocolService.java must not inline new Tool(...) definitions; place them in domain *Tools classes')
    }
    for (const handler of MCP_DOMAIN_HANDLERS) {
      if (!mcpFacade.includes(`${handler}.dispatch(`)) {
        failures.push(`McpPlatformProtocolService.java must delegate to ${handler}.dispatch(...)`)
      }
      readRequired(`${mcpPkgRel}/${handler}.java`)
    }
  }

  const mcpPkgFull = path.join(root, mcpPkgRel)
  if (fs.existsSync(mcpPkgFull)) {
    for (const entry of fs.readdirSync(mcpPkgFull)) {
      if (!entry.endsWith('.java')) continue
      const lines = countLines(fs.readFileSync(path.join(mcpPkgFull, entry), 'utf8'))
      if (lines > limits.mcpPackageFileMaxLines) {
        failures.push(`${entry} has ${lines} lines; platform MCP module limit is ${limits.mcpPackageFileMaxLines}`)
      }
    }
  }

  // 2. AgentScope Supervisor adapter & supervisor package
  const supPkgRel = 'services/reachai-runtime-service/src/main/java/com/enterprise/ai/runtime/supervisor'
  const supAdapterRel = `${supPkgRel}/AgentScopeSupervisorRuntimeAdapter.java`
  const supAdapter = readRequired(supAdapterRel)
  let supAdapterLines = 0
  if (supAdapter !== null) {
    supAdapterLines = countLines(supAdapter)
    if (supAdapterLines > limits.supervisorAdapterMaxLines) {
      failures.push(`AgentScopeSupervisorRuntimeAdapter.java has ${supAdapterLines} lines; limit is ${limits.supervisorAdapterMaxLines}`)
    }
    if (/class\s+RunState\b/.test(supAdapter)) {
      failures.push('AgentScopeSupervisorRuntimeAdapter.java must not re-inline inner class RunState')
    }
    for (const collab of SUPERVISOR_DIRECT_COLLABORATORS) {
      if (!supAdapter.includes(collab)) {
        failures.push(`AgentScopeSupervisorRuntimeAdapter.java must delegate to ${collab}`)
      }
    }
    for (const fileBase of SUPERVISOR_REQUIRED_FILES) {
      readRequired(`${supPkgRel}/${fileBase}.java`)
    }
  }

  const supPkgFull = path.join(root, supPkgRel)
  if (fs.existsSync(supPkgFull)) {
    for (const entry of fs.readdirSync(supPkgFull)) {
      if (!entry.endsWith('.java')) continue
      const lines = countLines(fs.readFileSync(path.join(supPkgFull, entry), 'utf8'))
      if (lines > limits.supervisorPackageFileMaxLines) {
        failures.push(`${entry} has ${lines} lines; supervisor module limit is ${limits.supervisorPackageFileMaxLines}`)
      }
    }
  }

  // 3. Second-tier core services/controllers
  const secondTierStats = []
  for (const [relPath, maxLines] of limits.secondTierLimits) {
    const content = readRequired(relPath)
    if (content !== null) {
      const lines = countLines(content)
      secondTierStats.push(`${path.basename(relPath)}=${lines}/${maxLines}`)
      if (lines > maxLines) {
        failures.push(`${path.basename(relPath)} has ${lines} lines; limit is ${maxLines}`)
      }
    }
  }

  return {
    ok: failures.length === 0,
    failures,
    summary: `mcpFacade=${mcpFacadeLines}/${limits.mcpFacadeMaxLines}, supervisorAdapter=${supAdapterLines}/${limits.supervisorAdapterMaxLines}, ${secondTierStats.join(', ')}`,
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  const result = checkBackendCoreStructure()
  if (!result.ok) {
    console.error('backend core structure check failed:')
    for (const f of result.failures) {
      console.error(`- ${f}`)
    }
    process.exit(1)
  }
  console.log(`backend core structure check passed (${result.summary})`)
}
