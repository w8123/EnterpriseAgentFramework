// Optional protocol smoke test invoked by PlatformMcpCodexCompatibilityTest.
// The endpoint and credential are disposable fixture values, never real account data.
import { spawn, execFileSync } from 'node:child_process'
import { createInterface } from 'node:readline'
import { dirname, join } from 'node:path'
import { randomBytes } from 'node:crypto'

const endpoint = process.argv[2]
const reviewCard = process.argv[3] === '--review-card'
const token = process.env.REACHAI_FIXTURE_TOKEN
if (!/^http:\/\/127\.0\.0\.1:\d+\/mcp\/platform$/.test(endpoint ?? '') || !token) {
  throw new Error('A loopback fixture endpoint and fixture token are required')
}

// Resolve the installed CLI without invoking a shell or reading its configuration into output.
let executable = 'codex'
let executableArgs = []
if (process.platform === 'win32') {
  const wrapper = execFileSync('where.exe', ['codex.cmd'], { encoding: 'utf8' }).split(/\r?\n/)[0].trim()
  executable = process.execPath
  executableArgs = [join(dirname(wrapper), 'node_modules', '@openai', 'codex', 'bin', 'codex.js')]
}
const cli = (...args) => {
  try { return execFileSync(executable, [...executableArgs, ...args], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }) }
  catch { throw new Error('Could not inspect the isolated Codex MCP configuration') }
}
const existing = JSON.parse(cli('mcp', 'list', '--json'))
const server = `reachai_smoke_${randomBytes(6).toString('hex')}`
const overrides = []
for (const entry of existing) {
  if (typeof entry.name !== 'string' || !/^[A-Za-z0-9_-]+$/.test(entry.name)) {
    throw new Error('Cannot safely isolate a local MCP server name')
  }
  // Preserve the transport of any inherited managed entries. Adding a command to an HTTP entry is invalid.
  overrides.push('-c', `mcp_servers.${entry.name}.enabled=false`)
}
overrides.push('-c', `mcp_servers.${server}.url=${JSON.stringify(endpoint)}`)
overrides.push('-c', `mcp_servers.${server}.bearer_token_env_var="REACHAI_FIXTURE_TOKEN"`)
const checked = JSON.parse(cli('mcp', 'list', ...overrides, '--json'))
if (checked.some(entry => entry.enabled && entry.name !== server)
    || !checked.some(entry => entry.enabled && entry.name === server)) {
  throw new Error('Could not isolate the fixture MCP server')
}

const child = spawn(executable, [...executableArgs, 'app-server', ...overrides], {
  stdio: ['pipe', 'pipe', 'pipe'], env: process.env,
})
const pending = new Map()
let nextId = 0
let diagnostic = ''
child.stderr.setEncoding('utf8')
child.stderr.on('data', chunk => { diagnostic = (diagnostic + chunk).slice(-4000) })
child.on('exit', code => {
  for (const { reject } of pending.values()) reject(new Error(`Codex app-server exited (${code})`))
  pending.clear()
})
createInterface({ input: child.stdout }).on('line', line => {
  let message
  try { message = JSON.parse(line) } catch { return }
  const waiting = pending.get(message.id)
  if (!waiting) return
  pending.delete(message.id)
  clearTimeout(waiting.timer)
  if (message.error) waiting.reject(new Error(`Codex RPC error ${Number(message.error.code)}`))
  else waiting.resolve(message.result)
})

function call(method, params) {
  const id = ++nextId
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => { pending.delete(id); reject(new Error(`${method} timed out`)) }, 15000)
    pending.set(id, { resolve, reject, timer })
    child.stdin.write(`${JSON.stringify({ id, method, params })}\n`)
  })
}

async function checkReviewCard(threadId, entry) {
  const resourceUri = 'ui://reachai/approval-v1.html'
  const mime = 'text/html;profile=mcp-app'
  const tool = entry.tools.reachai_review
  const managed = entry.tools.reachai_managed_review
  if (tool?._meta?.ui?.resourceUri !== resourceUri || !tool.annotations?.readOnlyHint
      || tool.inputSchema?.additionalProperties !== false || Object.keys(tool.inputSchema.properties).join() !== 'approvalIds'
      || managed?._meta?.ui?.resourceUri !== resourceUri || !managed.annotations?.readOnlyHint
      || managed.inputSchema?.additionalProperties !== false || Object.keys(managed.inputSchema.properties).join() !== 'taskId'
      || Object.entries(entry.tools).some(([key, op]) => !['reachai_review','reachai_managed_review'].includes(key) && op._meta?.ui?.resourceUri)) {
    throw new Error('Codex did not expose the isolated read-only card descriptor')
  }
  if (!entry.resources?.some(item => item.uri === resourceUri && item.mimeType === mime)) {
    throw new Error('Codex did not discover the approval resource')
  }
  const resource = await call('mcpServer/resource/read', { threadId, server, uri: resourceUri })
  const content = resource.contents?.[0]
  if (content?.uri !== resourceUri || content.mimeType !== mime || !content.text?.includes('ui/initialize')
      || !content.text.includes('"https://reach.example/review"') || !content.text.includes('"https://cards.example"')
      || content.text.includes('__REACHAI_REVIEW_') || content.text.includes(token)
      || content._meta?.ui?.csp?.connectDomains?.join() !== 'https://reach.example') {
    throw new Error('Codex returned an incomplete approval UI resource')
  }
  const id = '10000000-0000-4000-8000-000000000019'
  const pending = await call('mcpServer/tool/call', {threadId,server,tool:'reachai_read',
    arguments:{tool:'reachai_platform_approval_status',arguments:{approvalId:id}}})
  const hint = pending.structuredContent?.decision?.card
  if (hint?.tool !== 'reachai_review' || JSON.stringify(hint.arguments) !== JSON.stringify({approvalIds:[id]})
      || pending.structuredContent.decision.submit || !pending.structuredContent.decision.reviewPath) {
    throw new Error('Missing isolated card navigation or original console fallback')
  }
  const review = args => call('mcpServer/tool/call', { threadId, server, tool: 'reachai_review', arguments: args })
  const response = await review(hint.arguments)
  const { data, decision, approvedTool } = response.structuredContent ?? {}
  if (response.isError || data?.id !== id || data.connectionId !== 19 || data.status !== 'PENDING'
      || data.requestDigest !== 'f'.repeat(64) || data.arguments != null || approvedTool || decision?.submit || decision?.card
      || decision?.requiresOwner !== true || decision.resume?.arguments?.approvalId !== id) {
    throw new Error('Codex approval UI did not receive original pending metadata')
  }
  // A schema rejection in the client or a server refusal is acceptable. The fixture checks no write was made.
  for (const extra of [{ approve: true }, { stage: 'EXECUTE', tool: 'reachai_approval' }]) {
    let rejected = false
    try { rejected = (await review({ approvalIds: [id], ...extra })).isError === true }
    catch (error) {
      if (!error.message.startsWith('Codex RPC error')) throw error
      rejected = true
    }
    if (!rejected) throw new Error('Codex card accepted a decision or an execution parameter')
  }
  const taskId = 'ait_'+'1'.repeat(24)
  const readTask = args => call('mcpServer/tool/call', {threadId, server, tool:'reachai_managed_review', arguments:args})
  const task = await readTask({taskId})
  const locator = task.structuredContent
  if (task.isError || locator?.kind !== 'MANAGED_EXECUTION' || locator.data?.taskId !== taskId
      || locator.data.connectionId !== 19 || locator.data.executionId !== 'mex_'+'2'.repeat(32)
      || locator.data.interactionId !== 'mei_'+'3'.repeat(32) || locator.data.status !== 'WAITING_APPROVAL'
      || locator.decision?.kind !== 'MANAGED_APPROVAL' || locator.decision.resume?.executor !== 'reachai_managed_review'
      || !locator.decision.requiresOwner || locator.decision.submit || JSON.stringify(task).includes('server-only')) {
    throw new Error('Managed approval card did not return just the bound task location and read-only continuation')
  }
  for (const extra of [{decision:'accept'}, {interactionId:locator.data.interactionId}]) {
    let rejected = false
    try { rejected = (await readTask({taskId,...extra})).isError === true }
    catch (error) {
      if (!error.message.startsWith('Codex RPC error')) throw error
      rejected = true
    }
    if (!rejected) throw new Error('Managed card accepted a decision or caller-selected interaction')
  }
  process.stdout.write('Codex approval card discovery and read passed.\n')
}

async function run() {
  await call('initialize', { clientInfo: { name: 'reachai-mcp-smoke', version: '1.0', title: null },
    capabilities: { experimentalApi: true, requestAttestation: false } })
  child.stdin.write(`${JSON.stringify({ method: 'initialized' })}\n`)
  const started = await call('thread/start', { cwd: process.cwd(), ephemeral: true })
  const threadId = started.thread.id
  let found = false, entry
  for (let attempt = 0; attempt < 20 && !found; attempt++) {
    const status = await call('mcpServerStatus/list', { threadId, detail: reviewCard ? 'full' : 'toolsAndAuthOnly' })
    entry = status.data.find(item => item.name === server)
    found = Boolean(entry?.tools?.reachai_context && entry?.tools?.reachai_guide
      && entry?.tools?.reachai_catalog && entry?.tools?.reachai_tool_schema
      && entry?.tools?.reachai_read && entry?.tools?.reachai_trial
      && entry?.tools?.reachai_write_draft && entry?.tools?.reachai_approval
      && Object.keys(entry.tools).length === (reviewCard ? 10 : 8))
    if (!found) await new Promise(resolve => setTimeout(resolve, 250))
  }
  if (!found) throw new Error('Codex did not discover the 8 permanent platform gateway tools'+(reviewCard?' and 2 optional review tools':''))
  if (reviewCard) return checkReviewCard(threadId, entry)
  const ctx = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_context', arguments: { includeProjects: false },
  })
  if (ctx.isError || ctx.structuredContent?.username !== 'fixture-user') {
    throw new Error('Codex reachai_context tool did not return the expected fixture identity')
  }
  const catalogOverview = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_catalog', arguments: {},
  })
  if (catalogOverview.isError || !Array.isArray(catalogOverview.structuredContent?.modules)) {
    throw new Error('Codex reachai_catalog overview failed')
  }
  // Discover task operations through the registered surface. No model or real business account is used.
  const discover = async (query, expected) => {
    const response = await call('mcpServer/tool/call', {
      threadId, server, tool: 'reachai_catalog', arguments: { query },
    })
    const page = response.structuredContent
    if (response.isError || page?.items?.[0]?.name !== expected || page.items.length > 5
        || !page.items.every(item => item.inputSchema?.type === 'object' && item.executor)) {
      throw new Error(`Codex did not discover a usable contract for ${query}`)
    }
    return page
  }
  const invoke = (page, name, args) => {
    const operation = page.items.find(item => item.name === name)
    if (!operation || operation.required.some(field => !(field in args))) {
      throw new Error(`Missing operation or required arguments for ${name}`)
    }
    return call('mcpServer/tool/call', {
      threadId, server, tool: operation.executor,
      arguments: { tool: operation.name, arguments: args, ...(operation.approvalStage ? { stage: operation.approvalStage } : {}) },
    })
  }
  const guide = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_guide', arguments: { topic: 'agent-config', includeSchemas: false },
  })
  if (guide.isError || !guide.structuredContent?.data?.markdown?.includes('reachai_agent_save_draft')) {
    throw new Error('Codex platform guide failed')
  }
  const names = [
    'reachai_knowledge_settings_context',
    'reachai_knowledge_settings_preview',
    'reachai_knowledge_settings_request_save',
    'reachai_knowledge_bases_list',
    'reachai_knowledge_file_chunks',
    'reachai_skill_bindable_versions',
    'reachai_skill_file_preview',
    'reachai_business_method_invoke_read_only',
    'reachai_workflow_trial_read_only',
    'reachai_workflow_trial_status',
    'reachai_agent_config_versions',
    'reachai_agent_workflow_freshness',
    'reachai_agent_copy_version_to_draft',
    'reachai_platform_approvals_list',
    'reachai_platform_approval_status',
    'reachai_workflow_request_publish',
  ]
  const schemas = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_tool_schema', arguments: { names },
  })
  const contracts = { items: schemas.structuredContent?.tools }
  if (schemas.isError || contracts.items?.length !== names.length ||
      !contracts.items.every(op => op.status === 'AVAILABLE' && op.executor && op.inputSchema)) {
    throw new Error('Codex could not discover the operation contracts')
  }
  const models = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_read',
    arguments: { tool: 'reachai_models_list', arguments: { projectCode: 'orders', modelType: 'LLM' } },
  })
  const settingsContext = await invoke(contracts, 'reachai_knowledge_settings_context', { kbCode: 'fixture-kb' })
  if (settingsContext.isError || settingsContext.structuredContent?.data?.revision !== 'a'.repeat(64)) throw new Error('Codex fixture Knowledge settings context failed')
  const settingsArgs = { kbCode: 'fixture-kb', baseRevision: 'a'.repeat(64), changes: { topK: 9, splitType: 'PARAGRAPH' } }
  const settingsPreview = await invoke(contracts, 'reachai_knowledge_settings_preview', settingsArgs)
  if (settingsPreview.isError || settingsPreview.structuredContent?.data?.before?.topK !== 5
    || settingsPreview.structuredContent?.data?.after?.topK !== 9) throw new Error('Codex fixture Knowledge settings preview failed')
  const settingsApproval = await invoke(contracts, 'reachai_knowledge_settings_request_save', { ...settingsArgs, invocationId: '00000000-0000-0000-0000-000000000005' })
  if (settingsApproval.isError || settingsApproval.structuredContent?.data?.status !== 'PENDING'
    || settingsApproval.structuredContent?.data?.id !== 'fixture-settings') throw new Error('Codex fixture Knowledge settings approval failed')
  const knowledgeBases = await invoke(contracts, 'reachai_knowledge_bases_list', {})
  if (knowledgeBases.isError || knowledgeBases.structuredContent?.data?.items?.[0]?.code !== 'fixture-kb') {
    throw new Error('Codex fixture Knowledge catalog call failed')
  }
  const fileChunks = await invoke(contracts, 'reachai_knowledge_file_chunks', { fileId: 'fixture-file' })
  if (fileChunks.isError || fileChunks.structuredContent?.data?.items?.[0]?.content !== 'Fixture paragraph') {
    throw new Error('Codex fixture Knowledge paragraph call failed')
  }
  if (models.isError || models.structuredContent?.data?.items?.[0]?.id !== 'fixture-model') {
    throw new Error('Codex fixture model catalog call failed')
  }
  const bindable = await invoke(contracts, 'reachai_skill_bindable_versions', { agentProjectCode: 'orders' })
  if (bindable.isError || bindable.structuredContent?.data?.items?.[0]?.versionId !== 2) {
    throw new Error('Codex fixture bindable Skill catalog call failed')
  }
  const skillFile = await invoke(contracts, 'reachai_skill_file_preview', { skillId: 1, versionId: 2, path: 'SKILL.md' })
  if (skillFile.isError || skillFile.structuredContent?.data?.content !== '# Fixture package') {
    throw new Error('Codex fixture Skill file preview failed')
  }
  const workflowOps = await discover('新建工作流', 'reachai_workflow_create_draft')
  const draft = await invoke(workflowOps, 'reachai_workflow_create_draft', {
    name: 'Fixture', keySlug: 'fixture-draft', projectCode: 'orders',
  })
  if (draft.isError || draft.structuredContent?.data?.id !== 'fixture-draft') {
    throw new Error('Codex fixture draft tool call failed')
  }
  const trial = await invoke(contracts, 'reachai_business_method_invoke_read_only', {
    qualifiedName: 'fixture.lookup', invocationId: '00000000-0000-0000-0000-000000000001',
    expectedContractHash: 'a'.repeat(64), expectedExecutionRevision: 'b'.repeat(64), input: { id: 'fixture' },
  })
  if (trial.isError || trial.structuredContent?.data?.status !== 'SUCCEEDED') {
    throw new Error('Codex fixture business trial tool call failed')
  }
  const workflowTrialId = '00000000-0000-0000-0000-000000000002'
  const workflowTrial = await invoke(contracts, 'reachai_workflow_trial_read_only', {
    workflowId: 'fixture-draft', trialId: workflowTrialId, expectedRevision: 'a'.repeat(64), inputParams: {},
  })
  if (workflowTrial.isError || workflowTrial.structuredContent?.data?.success !== true) {
    throw new Error('Codex fixture Workflow trial call failed')
  }
  const workflowStatus = await invoke(contracts, 'reachai_workflow_trial_status', { workflowId: 'fixture-draft', trialId: workflowTrialId })
  if (workflowStatus.isError || workflowStatus.structuredContent?.data?.status !== 'SUCCEEDED') {
    throw new Error('Codex fixture Workflow trial status call failed')
  }
  // Measure a fresh task including identity and discovery, apart from the other scenarios.
  const beforeDraft = nextId
  const agentId = '1234567890abcdef1234567890abcdef'
  const start = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_context', arguments: { task: '新建智能体，只保存草稿，不发布' },
  })
  const agentOps = start.structuredContent?.task
  if (start.isError || start.structuredContent.username !== 'fixture-user' || !agentOps?.guide?.includes('reachai_agents_list')
      || agentOps.items.length !== 4 || agentOps.items.some(item => item.approvalStage)
      || agentOps.items.find(item => item.name === 'reachai_agent_create')?.writeEffect !== 'IMMEDIATE'
      || agentOps.items.find(item => item.name === 'reachai_agent_save_draft')?.writeEffect !== 'DRAFT') {
    const tools = agentOps?.items?.map(item => [item.name, item.writeEffect, item.approvalStage])
    throw new Error('Incomplete task context or unexpected publication action ' + JSON.stringify({
      toolError: start.isError, hasGuide: agentOps?.guide?.includes('reachai_agents_list'), tools,
    }))
  }
  const changes = agentOps.items.find(item => item.name === 'reachai_agent_save_draft')?.inputSchema?.properties.changes
  if (changes?.properties?.systemPrompt?.type !== 'string' || changes.properties.tools?.type !== 'array'
      || changes.additionalProperties !== false || !changes.description.includes('整组替换')) {
    throw new Error('Codex did not receive editable Agent fields and replacement semantics')
  }
  const existingAgents = await invoke(agentOps, 'reachai_agents_list', { projectCode: 'orders' })
  if (existingAgents.isError || !Array.isArray(existingAgents.structuredContent?.data)
      || existingAgents.structuredContent.data.length) throw new Error('Codex fixture Agent duplicate check failed')
  const agent = await invoke(agentOps, 'reachai_agent_create', {
    agentId, name: 'Fixture Agent', keySlug: 'fixture-agent', projectCode: 'orders',
  })
  if (agent.isError || agent.structuredContent?.data?.id !== agentId) {
    throw new Error('Codex fixture Agent creation tool call failed')
  }
  const context = await invoke(agentOps, 'reachai_agent_draft_context', { agentId })
  if (context.isError || context.structuredContent?.data?.revision !== 'c'.repeat(64)) {
    throw new Error('Codex fixture Agent draft context call failed')
  }
  const saved = await invoke(agentOps, 'reachai_agent_save_draft', {
    agentId, baseRevision: context.structuredContent.data.revision, changes: { systemPrompt: '协作配置' },
  })
  if (saved.isError || saved.structuredContent?.data?.base?.systemPrompt !== '协作配置') {
    throw new Error('Codex fixture Agent draft save call failed')
  }
  const results = [start, existingAgents, agent, context, saved].map(r => r.structuredContent)
  const bytes = results.reduce((sum, value) => sum + Buffer.byteLength(JSON.stringify(value)), 0)
  process.stdout.write(`Agent draft fixture: ${nextId - beforeDraft} calls, ${bytes} structured response bytes\n`)
  const versions = await invoke(contracts, 'reachai_agent_config_versions', { agentId })
  if (versions.isError || versions.structuredContent?.data?.[0]?.status !== 'DRAFT') {
    throw new Error('Codex fixture Agent configuration read failed')
  }
  const freshness = await invoke(contracts, 'reachai_agent_workflow_freshness', { agentId })
  if (freshness.isError || freshness.structuredContent?.data?.staleCount !== 1) {
    throw new Error('Codex fixture Agent Workflow freshness call failed')
  }
  const copied = await invoke(contracts, 'reachai_agent_copy_version_to_draft', {
    agentId, configVersionId: 4, baseRevision: saved.structuredContent.data.revision,
  })
  if (copied.isError || copied.structuredContent?.data?.base?.status !== 'DRAFT') {
    throw new Error('Codex fixture Agent version copy call failed')
  }
  const releaseOps = await discover('发布智能体', 'reachai_agent_request_publish')
  const publication = await invoke(releaseOps, 'reachai_agent_request_publish', {
    agentId, configVersionId: 4, baseRevision: copied.structuredContent.data.revision,
    invocationId: '00000000-0000-0000-0000-000000000003',
  })
  if (publication.isError || publication.structuredContent?.data?.status !== 'PENDING') {
    throw new Error('Codex fixture Agent publication request failed')
  }
  const recovered = await invoke(contracts, 'reachai_platform_approvals_list', { invocationId: '00000000-0000-0000-0000-000000000003' })
  if (recovered.isError || recovered.structuredContent?.data?.[0]?.id !== publication.structuredContent.data.id) {
    throw new Error('Codex fixture approval recovery failed')
  }
  const approval = await invoke(contracts, 'reachai_platform_approval_status', { approvalId: publication.structuredContent.data.id })
  if (approval.isError || approval.structuredContent?.data?.status !== 'PENDING' || approval.structuredContent.approvedTool) {
    throw new Error('Codex fixture Agent publication approval status failed')
  }
  for (const response of [publication, approval]) {
    const { decision, data } = response.structuredContent
    if (decision?.kind !== 'PLATFORM_APPROVAL' || !decision.requiresOwner || decision.submit
        || decision.reviewPath !== '/me/work?tab=todo&reviews=' + data.id
        || decision.resume?.executor !== 'reachai_read' || decision.resume.tool !== 'reachai_platform_approval_status'
        || decision.resume.arguments?.approvalId !== data.id || decision.resume.arguments.waitSeconds !== 20) {
      throw new Error('Codex lost the owner review or resume contract')
    }
  }
  const interaction = await call('mcpServer/tool/call', {
    threadId, server, tool: 'reachai_tool_schema',
    arguments: { names: ['reachai_onboarding_modules_select', 'reachai_platform_approval_group'] },
  })
  const selection = interaction.structuredContent?.tools?.find(item => item.name === 'reachai_onboarding_modules_select')
  const group = interaction.structuredContent?.tools?.find(item => item.name === 'reachai_platform_approval_group')
  if (interaction.isError || selection?.executor !== 'reachai_write_draft'
      || !['projectCode', 'expectedRevision', 'selectedModuleKeys'].every(field => selection.required.includes(field))
      || group?.executor !== 'reachai_read' || !group.required.includes('approvalIds')) {
    throw new Error('Codex did not distinguish module selection from a read-only approval group')
  }
  const workflowPublication = await invoke(contracts, 'reachai_workflow_request_publish', {
    workflowId: 'fixture-draft', baseRevision: '2026-10-29T10:00:00', version: 'v1',
    invocationId: '00000000-0000-0000-0000-000000000004',
  })
  if (workflowPublication.isError || workflowPublication.structuredContent?.data?.status !== 'PENDING') {
    throw new Error('Codex fixture Workflow publication request failed')
  }
  process.stdout.write('Codex MCP initialization, discovery and fixture tool calls passed.\n')
}

try {
  await run()
} catch (error) {
  // No request bodies, credentials, or inherited server configuration are printed.
  process.stderr.write(`Codex MCP smoke test failed: ${error.message}\n`)
  if (diagnostic.includes('MCP_PROTOCOL_VERSION_UNSUPPORTED')) {
    process.stderr.write('The installed client rejected the negotiated MCP protocol version.\n')
  }
  process.exitCode = 1
} finally {
  // Let the app-server close its SQLite files before JUnit removes the disposable home on Windows.
  const closed = new Promise(resolve => child.once('close', resolve))
  child.stdin.end()
  if (child.exitCode === null && child.signalCode === null) {
    await Promise.race([closed, new Promise(resolve => setTimeout(resolve, 5000).unref())])
  }
  if (child.exitCode === null && child.signalCode === null) {
    if (process.platform === 'win32' && child.pid) {
      try { execFileSync('taskkill.exe', ['/PID', String(child.pid), '/T', '/F'], { stdio: 'ignore' }) } catch { child.kill() }
    } else child.kill()
    await Promise.race([closed, new Promise(resolve => setTimeout(resolve, 2000).unref())])
  }
  child.stdout.destroy()
  child.stderr.destroy()
  // The Windows npm launcher can exit just before its native helpers release the disposable home.
  if (process.platform === 'win32') await new Promise(resolve => setTimeout(resolve, 3000))
}
