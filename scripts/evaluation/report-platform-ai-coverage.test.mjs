import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { fileURLToPath } from 'node:url'
import { buildInventory } from './inventory-human-api-operations.mjs'
import {
  LINKS, STORAGE_CLASSES, UNOPENED, checkPlatformGuides, makeReport, normalizeRoute,
  readPlatformToolSources, registeredPlatformTools, staleOperationRefs,
} from './report-platform-ai-coverage.mjs'

// Share the same source snapshot across checks, including when another task is editing the console.
const repoRoot = fileURLToPath(new URL('../..', import.meta.url))
let inventorySnapshot
const currentInventory = () => (inventorySnapshot ??= buildInventory(repoRoot))

test('links known request sites while preserving unresolved and unrelated operations', () => {
  const inventory = {
    sites: [
      { surface: 'admin-frontend', method: 'GET', path: '/api/agents/{agentId}', pathResolved: true, methodResolved: true },
      { surface: 'admin-frontend', method: 'POST', path: '/api/agents/{agentId}', pathResolved: true, methodResolved: true },
      { surface: 'admin-frontend', method: 'GET', path: '/api/agents/{?dynamic}', pathResolved: false, methodResolved: true },
      { surface: 'employee-portal', method: 'GET', path: '/api/agents/{agentId}', pathResolved: true, methodResolved: true },
    ],
    storageSites: [{ surface: 'admin-frontend' }, { surface: 'employee-portal' }],
  }
  const report = makeReport(inventory, new Set(['reachai_agent_get']), [
    ['GET', '/api/agents/{}', 'reachai_agent_get', '按 Agent 标识读取'],
  ])
  assert.equal(normalizeRoute('/api/agents/{agentId}'), '/api/agents/{}')
  assert.equal(report.totalSites, 3)
  assert.equal(report.sitesWithRelatedTool, 1)
  assert.equal(report.sitesWithoutRelatedTool, 2)
  assert.equal(report.unresolvedSites, 1)
  assert.equal(report.browserStorageSites, 1)
  assert.equal(report.sites[2].relatedTool, null)
})

test('classifies browser storage by reviewed file and keeps new files visible', () => {
  const inventory = { sites: [], storageSites: [
    { surface: 'admin-frontend', file: 'a.ts' }, { surface: 'admin-frontend', file: 'a.ts' }, { surface: 'admin-frontend', file: 'b.ts' },
  ] }
  const report = makeReport(inventory, new Set(), [], { 'a.ts': ['viewer-preference', 'width'] })
  assert.deepEqual(report.browserStorageByClass, { unclassified: 1, 'viewer-preference': 2 })
  assert.deepEqual(report.unclassifiedStorageFiles, ['b.ts'])
})

test('rejects stale or ambiguous mappings', () => {
  const empty = { sites: [], storageSites: [] }
  assert.throws(() => makeReport(empty, new Set(), [['GET', '/api/x', 'missing', 'subset']]), /tool is missing/)
  assert.throws(() => makeReport(empty, new Set(['tool']), [
    ['GET', '/api/x', 'tool', 'a'], ['GET', '/api/x', 'tool', 'b'],
  ]), /duplicate/)
  const stale = makeReport(empty, new Set(['tool']), [['GET', '/api/x', 'tool', 'a']], { 'old.ts': ['stale'] })
  assert.deepEqual(stale.staleLinkedRoutes, ['GET /api/x'])
  assert.deepEqual(stale.staleStorageFiles, ['old.ts'])
})

test('every current route link names a registered platform tool', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  assert.doesNotThrow(() => makeReport({ sites: [], storageSites: [] }, registeredPlatformTools(source), LINKS))
})

test('current inventory contains management sites and an identified related tool', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  const report = makeReport(currentInventory(), registeredPlatformTools(source))
  assert.ok(report.totalSites > 0)
  assert.ok(report.sitesWithRelatedTool > 0)
  assert.ok(report.sitesWithoutRelatedTool > 0)
})

test('every current management request and storage site has a reviewed classification in both directions', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  const report = makeReport(currentInventory(), registeredPlatformTools(source))
  assert.equal(report.unresolvedSites, 0)
  assert.deepEqual(report.unclassifiedUnmappedRoutes, [])
  assert.deepEqual(report.staleUnopenedRoutes, [])
  assert.deepEqual(report.staleLinkedRoutes, [])
  assert.deepEqual(report.unclassifiedStorageFiles, [])
  assert.deepEqual(report.staleStorageFiles, [])
  for (const [kind, reason] of Object.values(UNOPENED)) assert.ok(kind && reason)
})

test('a linked route cannot also be recorded as unopened', () => {
  const empty = { sites: [], storageSites: [] }
  assert.throws(() => makeReport(empty, new Set(['tool']), [['GET', '/api/x', 'tool', 'a']], {}, { 'GET /api/x': ['not-yet', 'x'] }),
    /still listed as unopened/)
})

test('read-only operations remain separate from human decisions and personal sessions', () => {
  const routes = [
    ['GET', '/api/flow-evolution/overview'],
    ['POST', '/api/flow-evolution/sop/preview'],
    ['POST', '/api/flow-evolution/sop/effects'],
    ['GET', '/api/flow-evolution/experience'],
    ['POST', '/api/flow-evolution/experience/propose'],
    ['POST', '/api/flow-evolution/sop/analyze'],
    ['POST', '/api/flow-evolution/sop/apply'],
    ['POST', '/api/flow-evolution/experience/{id}/review'],
    ['GET', '/api/projects/{projectCode}/input-default-policy'],
    ['GET', '/api/me/work/summary'],
    ['POST', '/api/me/conversations/{id}/resume'],
    ['GET', '/api/agents/{id}/config-versions/{configVersionId}'],
    ['PUT', '/api/projects/{projectCode}/input-default-policy'],
    ['PUT', '/api/registry/projects/{projectCode}/onboarding-checkpoint/module-selection'],
    ['POST', '/api/registry/projects/{projectCode}/onboarding-checkpoint/open'],
    ['GET', '/api/me/ai-approvals/{approvalId}'],
    ['POST', '/api/me/ai-approvals/capability-additions/decide'],
  ]
  const sites = routes.map(([method, path]) => ({
    method, path, surface: 'admin-frontend', methodResolved: true, pathResolved: true,
  }))
  const report = makeReport({ sites, storageSites: [] }, registeredPlatformTools())
  assert.deepEqual(report.sites.map(site => site.relatedTool),
    ['reachai_flow_evolution_overview', 'reachai_flow_evolution_sop_preview', 'reachai_flow_evolution_sop_effects',
      'reachai_flow_evolution_experience_list', null, null, null, null, 'reachai_project_input_default_policy_get', null, null,
      'reachai_agent_config_version_get', null, 'reachai_onboarding_modules_select', null, 'reachai_platform_approval_status', null])
  const reasons = new Map(report.unmappedRoutes.map(({ route, reason }) => [route, reason?.[0]]))
  assert.deepEqual(routes.slice(1).map(([method, path]) => reasons.get(method + ' ' + normalizeRoute(path))),
    [undefined, undefined, undefined, 'not-yet', 'not-yet', 'human-decision', 'human-decision', undefined, 'session', 'session',
      undefined, 'not-yet', undefined, 'human-decision', undefined, 'human-only'])
})

test('server guides, built-in skill references and coverage notes use current platform operations', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const tools = registeredPlatformTools()
  assert.deepEqual(staleOperationRefs('reachai_fastapi reachai_read reachai_retired_tool reachai_retired_tool', tools),
    ['reachai_retired_tool'])
  const result = checkPlatformGuides(root, tools)
  assert.ok(result.checkedFiles > 0)
  assert.deepEqual(result.staleReferences, [])
  assert.deepEqual(result.obsoleteEntries, [])
  assert.deepEqual(staleOperationRefs(JSON.stringify([LINKS, UNOPENED, STORAGE_CLASSES]), tools), [])
})

test('usage evidence and collection settings are read-only and do not expose management operations', () => {
  const sites = [
    ['GET', '/api/mcp/usage/evidence'],
    ['GET', '/api/mcp/usage/activity/settings'],
    ['PUT', '/api/mcp/usage/activity/settings'],
    ['GET', '/api/mcp/usage/audit-export'],
  ].map(([method, path]) => ({ method, path, surface: 'admin-frontend', methodResolved: true, pathResolved: true }))
  const report = makeReport({ sites, storageSites: [] }, registeredPlatformTools())
  assert.deepEqual(report.sites.map(row => row.relatedTool),
    ['reachai_mcp_usage_evidence', 'reachai_mcp_usage_activity_settings', null, null])
  assert.deepEqual(report.unmappedByReason, { 'human-decision': 1, 'human-only': 1 })
})

test('every handoff uses registered guide topics and tools from its own connection', () => {
  const dir = new URL('../../ai-admin-front/src/components/ai-access/', import.meta.url)
  const server = new URL('../../services/reachai-control-service/src/main/java/com/enterprise/ai/control/mcp/application/', import.meta.url)
  const read = (base, file) => fs.readFileSync(new URL(file, base), 'utf8')
  const tools = registeredPlatformTools()
  assert.ok(tools.has('reachai_context') && tools.has('reachai_guide'))
  assert.ok(!tools.has('reachai_platform_profile') && !tools.has('reachai_integration_guide'))
  const integration = read(server, 'platform/McpPlatformIntegrationService.java')
  const registry = integration.match(/GUIDE_TOPICS = Map\.ofEntries\(([\s\S]*?)\);/)?.[1] ?? ''
  const topics = new Set([...registry.matchAll(/Map\.entry\("([^"]+)"/g)].map(match => match[1]))
  const guides = new URL('../../services/reachai-control-service/src/main/resources/ai-assist/guides/', import.meta.url)
  assert.deepEqual([...topics].sort(), fs.readdirSync(guides).filter(path => path.endsWith('.md'))
    .map(name => name.slice(0, -3)).sort())
  const employee = read(server, 'employee/McpEmployeeProtocolService.java')
  const checkTools = (file, source, names) => {
    for (const [name] of source.matchAll(/\breachai_[a-z][a-z0-9_]+\b/g)) {
      assert.ok(names.has(name), file + ' refers to an unregistered tool: ' + name)
    }
  }
  checkTools('promptHelpers.ts', read(dir, 'promptHelpers.ts'), tools)
  checkTools('aiAccess.ts', read(dir, 'aiAccess.ts'), tools)
  checkTools('usePlatformAiAccess.ts', read(dir, 'usePlatformAiAccess.ts'), tools)
  for (const file of fs.readdirSync(new URL('prompts/', dir)).filter(f => f.endsWith('.ts') && !f.endsWith('.test.ts'))) {
    const source = read(dir, 'prompts/' + file)
    if (source.includes("connection: 'employee'")) {
      checkTools(file, source, new Set([...employee.matchAll(/"(reachai_\w+)"/g)].map(match => match[1])))
      continue
    }
    // AiPromptScenario examples are display text. Only executable templates select a guide.
    if (/^\s*examples:\s*\[/m.test(source)) {
      assert.doesNotMatch(source, /^\s*template:/m, file)
      assert.match(source, /^\s*description:\s*['"`].+/m, file)
      checkTools(file, source, tools)
      continue
    }
    const referenced = [...source.matchAll(/topic(?:="|:\s*')([a-z0-9-]+)["']/g)]
    assert.ok(referenced.length, file + ' must select a guide')
    for (const [, topic] of referenced) assert.ok(topics.has(topic), file + ' references missing guide ' + topic)
    checkTools(file, source, tools)
  }
})

test('module directory uses registered operations and bulk suggestion confirmation stays in the console', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const sites = currentInventory().sites.filter(site => site.file.endsWith('/projectBusinessResources.ts'))
  const report = makeReport({ sites, storageSites: [] }, registeredPlatformTools(readPlatformToolSources(root)))
  assert.equal(report.unresolvedSites, 0)
  const linked = Object.fromEntries(report.sites.map(site => [site.method + ' ' + normalizeRoute(site.path), site.relatedTool]))
  const base = '/api/registry/projects/{}/business-resources'
  assert.equal(linked['GET ' + base], 'reachai_project_business_resources_get')
  assert.equal(linked['POST ' + base + '/modules'], 'reachai_project_business_module_create')
  assert.equal(linked['PUT ' + base + '/modules/{}'], 'reachai_project_business_module_update')
  assert.equal(linked['PUT ' + base + '/assignments'], 'reachai_project_business_resources_assign')
  assert.equal(linked['POST ' + base + '/module-suggestions/confirm'], null)
  assert.equal(linked['POST /api/registry/projects/{}/internal-tools/preview'], null)
  assert.equal(linked['POST /api/registry/projects/{}/internal-tools/write-preview'], null)
  assert.equal(report.unmappedByReason['human-decision'], 3)
})

test('project semantic reads and reports preserve the console-only dispute decision', () => {
  const base = '/api/registry/projects/{projectCode}/semantics'
  const sites = [['GET', ''], ['GET', '/cards'], ['PUT', '/glossary'], ['PUT', '/cards'],
    ['POST', '/disputes/{id}/resolve']].map(([method, suffix]) => ({
    method, path: base + suffix, methodResolved: true, pathResolved: true, surface: 'admin-frontend',
  }))
  const report = makeReport({ sites, storageSites: [] }, registeredPlatformTools())
  assert.deepEqual(report.sites.map(site => site.relatedTool), ['reachai_project_semantics_get',
    'reachai_project_semantics_get', 'reachai_project_semantics_upsert', 'reachai_project_semantics_upsert', null])
  assert.equal(report.unmappedByReason['human-decision'], 1)
  assert.deepEqual(report.unclassifiedUnmappedRoutes, [])
})

test('memory operations propose changes and leave confirmation to the account owner', () => {
  const changes = LINKS.filter(([verb, path]) => verb !== 'GET' && path.startsWith('/api/me/memories'))
  assert.equal(changes.length, 7)
  for (const [, , , reason] of changes) assert.match(reason, /本人确认/)
  assert.equal(UNOPENED['POST /api/me/memories/proposals/{}'][0], 'human-decision')
  assert.equal(UNOPENED['POST /api/me/memories/erase-all'][0], 'human-only')
})
