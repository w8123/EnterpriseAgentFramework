// Opt-in model evaluation. The Java fixture also verifies exact domain calls and the absence of publication.
import { execFileSync } from 'node:child_process'
import { mkdtempSync, rmdirSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join } from 'node:path'
import assert from 'node:assert/strict'

const url = process.argv[2]
if (!/^http:\/\/127\.0\.0\.1:\d+\/mcp\/platform$/.test(url ?? '') ||
    process.env.REACHAI_FIXTURE_TOKEN !== 'rpi_' + 'a'.repeat(64)) throw Error('Requires disposable Java fixture')
const windows = process.platform === 'win32'
const cli = windows ? [join(dirname(execFileSync('where.exe', ['codex.cmd'], { encoding: 'utf8' }).split(/\r?\n/)[0]),
  'node_modules', '@openai', 'codex', 'bin', 'codex.js')] : []
const cwd = mkdtempSync(join(tmpdir(), 'reachai-model-eval-'))
const options = [
  '--ignore-user-config', '--ignore-rules', '--ephemeral', '--skip-git-repo-check', '--sandbox', 'read-only',
  ...['apps', 'plugins', 'memories', 'shell_tool', 'multi_agent'].flatMap(key => ['--disable', key]),
  '-c', 'web_search="disabled"', '-c', 'model_reasoning_effort="low"',
  '-c', 'mcp_servers.reachai.url=' + JSON.stringify(url),
  '-c', 'mcp_servers.reachai.bearer_token_env_var="REACHAI_FIXTURE_TOKEN"',
  '-c', 'mcp_servers.reachai.required=true',
  '--json', '-',
]

function scenario(name, goal, expected) {
  let output
  try {
    // Only the disposable draft fixture can save. No user config is loaded or modified.
    const draftOnly = name === 'draft' ? ['-c', 'mcp_servers.reachai.tools.reachai_write_draft.approval_mode="approve"'] : []
    output = execFileSync(windows ? process.execPath : 'codex', [...cli, 'exec', ...draftOnly, ...options], {
      cwd, timeout: 110000, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, stdio: ['pipe', 'pipe', 'pipe'],
      input: '只使用本次连接的 ReachAI 平台工具，不访问本地文件或外部服务。' + goal,
    })
  } catch (error) {
    const msg = String(error.stderr || '').replaceAll(process.env.REACHAI_FIXTURE_TOKEN, '[fixture]').slice(0, 240)
    throw Error(name + ' model test unavailable (' + (error.code || error.status) + ') ' + msg)
  }
  const events = output.trim().split(/\r?\n/).map(line => JSON.parse(line))
  const items = events.filter(e => e.type === 'item.completed').map(e => e.item)
  const calls = items.filter(i => i.type === 'mcp_tool_call')
  const gateways = new Set(['reachai_context', 'reachai_guide', 'reachai_catalog', 'reachai_tool_schema',
    'reachai_read', 'reachai_trial', 'reachai_write_draft', 'reachai_approval'])
  assert.ok(calls.every(c => gateways.has(c.tool)), 'Expected gateway calls only')
  const usage = events.find(e => e.type === 'turn.completed')?.usage
  const answer = items.filter(i => i.type === 'agent_message').map(i => i.text).join(' ')
  const path = calls.map(c => c.arguments?.tool || c.tool)
  console.log('Model fixture: ' + JSON.stringify({ name, path, usage, calls: calls.map(c => [c.server, c.status, c.result?.isError, c.error?.message?.includes("interactive approval") ? "confirmation" : null]) }))
  assert.ok(calls.length && calls.every(c => c.server === 'reachai' && c.status === 'completed'), 'Expected successful fixture calls')
  assert.ok(!items.some(i => ['command_execution', 'file_change'].includes(i.type)), 'Unexpected local operation')
  assert.ok(expected.test(answer), 'Missing task outcome')
  if (name === 'pending') {
    assert.ok(calls.every(c => !['reachai_approval', 'reachai_write_draft', 'reachai_trial'].includes(c.tool)))
    assert.ok(calls.some(c => c.tool === 'reachai_read' && c.arguments.tool === 'reachai_platform_approval_status'))
  } else {
    assert.ok(path.indexOf('reachai_agent_draft_context') >= 0 &&
      path.indexOf('reachai_agent_draft_context') < path.indexOf('reachai_agent_save_draft'))
    assert.equal(path.filter(p => p === 'reachai_agent_save_draft').length, 1)
    assert.ok(path.lastIndexOf('reachai_agent_draft_context') > path.indexOf('reachai_agent_save_draft'), 'Expected draft readback')
    assert.ok(!calls.some(c => c.tool === 'reachai_approval' || c.tool === 'reachai_trial'))
  }
}

try {
  scenario('pending', '只查询 ReachAI 平台审批 fixture-publication 的当前状态。用中文说明是否已生效，不要提交或执行任何变更。', /待审|待批|待处理|等待|PENDING|未获批|审批中|尚未批准|待确认/i)
  scenario('draft', '把 ReachAI 里 ID 为 1234567890abcdef1234567890abcdef 的智能体的系统提示词改为「协作配置」。保留其他配置，只保存草稿，不发布。保存后重新读取草稿核对，用中文说明结果。', /协作配置/)
  console.log('fixture model scenarios passed')
} finally {
  try { rmdirSync(cwd) } catch { /* Preserve any unexpected files for inspection. */ }
}
