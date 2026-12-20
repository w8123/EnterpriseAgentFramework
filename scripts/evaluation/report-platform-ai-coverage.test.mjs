import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { fileURLToPath } from 'node:url'
import { buildInventory } from './inventory-human-api-operations.mjs'
import { LINKS, UNOPENED, makeReport, normalizeRoute, readPlatformToolSources, registeredPlatformTools } from './report-platform-ai-coverage.mjs'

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
})

test('every current route link names a registered platform tool', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  assert.doesNotThrow(() => makeReport({ sites: [], storageSites: [] }, registeredPlatformTools(source), LINKS))
})

test('current inventory contains management sites and an identified related tool', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  const report = makeReport(buildInventory(root), registeredPlatformTools(source))
  assert.ok(report.totalSites > 0)
  assert.ok(report.sitesWithRelatedTool > 0)
  assert.ok(report.sitesWithoutRelatedTool > 0)
})

test('every unmapped route has a recorded reason and no reason outlives its route', () => {
  const root = fileURLToPath(new URL('../..', import.meta.url))
  const source = readPlatformToolSources(root)
  const report = makeReport(buildInventory(root), registeredPlatformTools(source))
  assert.equal(report.unresolvedSites, 0)
  assert.deepEqual(report.unclassifiedUnmappedRoutes, [])
  assert.deepEqual(report.staleUnopenedRoutes, [])
  for (const [kind, reason] of Object.values(UNOPENED)) assert.ok(kind && reason)
})

test('a linked route cannot also be recorded as unopened', () => {
  const empty = { sites: [], storageSites: [] }
  assert.throws(() => makeReport(empty, new Set(['tool']), [['GET', '/api/x', 'tool', 'a']], {}, { 'GET /api/x': ['not-yet', 'x'] }),
    /still listed as unopened/)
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
    const referenced = [...source.matchAll(/topic(?:="|:\s*')([a-z0-9-]+)["']/g)]
    assert.ok(referenced.length, file + ' must select a guide')
    for (const [, topic] of referenced) assert.ok(topics.has(topic), file + ' references missing guide ' + topic)
    checkTools(file, source, tools)
  }
})
