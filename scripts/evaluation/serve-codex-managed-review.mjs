// Optional local Codex + MCP Apps check. Only the isolated, repository-matched card talks to review APIs.
// No prompt or model turn is sent. This host can only re-read one existing managed task.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { createHash, randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdtempSync, readFileSync, realpathSync } from 'node:fs'
import { rm } from 'node:fs/promises'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { basename, dirname, join } from 'node:path'
import { createInterface } from 'node:readline'
import { setTimeout as delay } from 'node:timers/promises'
import { Script } from 'node:vm'

const ip = '127.0.0.1', host = 'http://127.0.0.1:18787', app = 'http://127.0.0.1:18788'
const control = 'http://127.0.0.1:18603', admin = 'http://localhost:5200'
const uri = 'ui://reachai/approval-v1.html', tool = 'reachai_managed_review'
const credentials = '/me/ai-connections?tab=credentials'
const lifetime = 60 * 60 * 1000
const taskPattern = /^ait_[0-9a-f]{24}$/
const statusNames = new Set(['REQUESTED','QUEUED','PROVISIONING','RUNNING','WAITING_APPROVAL','WAITING_USER',
  'FINALIZING','CANCELLING','SUCCEEDED','FAILED','TIMED_OUT','CANCELLED'])
const template = new URL('../../services/reachai-control-service/src/main/resources/ai-assist/apps/approval.html', import.meta.url)
const token = process.env.REACHAI_PLATFORM_AI_TOKEN
delete process.env.REACHAI_PLATFORM_AI_TOKEN
const [taskId] = process.argv.slice(2)
const usage = 'node scripts/evaluation/serve-codex-managed-review.mjs <taskId> | --self-test'
const invalid = () => { throw new Error('Unexpected local MCP contract') }

function validateTool(entry) {
  const descriptor = entry?.tools?.[tool]
  const schema = descriptor?.inputSchema
  if (descriptor?._meta?.ui?.resourceUri !== uri || descriptor.annotations?.readOnlyHint !== true
      || schema?.additionalProperties !== false || schema.required?.join() !== 'taskId'
      || Object.keys(schema.properties ?? {}).join() !== 'taskId'
      || !entry.resources?.some(r => r.uri === uri && r.mimeType === 'text/html;profile=mcp-app')) invalid()
}

function validateCard(item) {
  const csp = item?._meta?.ui?.csp
  const base = csp?.connectDomains?.[0]
  if (item?.uri !== uri || item.mimeType !== 'text/html;profile=mcp-app'
      || csp?.connectDomains?.length !== 1 || ![admin,control].includes(base)
      || csp.resourceDomains?.length !== 0 || typeof item.text !== 'string') invalid()
  // Never give a different MCP HTML document the trusted origin of a real ReachAI approval card.
  const trusted = readFileSync(template, 'utf8').replace(/\r\n?/g, '\n')
    .replace('__REACHAI_REVIEW_BASE__', JSON.stringify(base))
    .replace('__REACHAI_REVIEW_ORIGINS__', JSON.stringify([app]))
  const html = item.text.replace(/\r\n?/g, '\n')
  if (html !== trusted) invalid()
  const hash = tag => {
    const sections = [...html.matchAll(new RegExp('<'+tag+'>([\\s\\S]*?)</'+tag+'>','g'))]
    if (sections.length !== 1) invalid()
    return "'sha256-"+createHash('sha256').update(sections[0][1]).digest('base64')+"'"
  }
  const policy = "default-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors "+host+
    '; connect-src '+base+'; script-src '+hash('script')+'; style-src '+hash('style')
  return { html, policy }
}

// Pass only the identifiers needed by the card. Raw tool responses and errors stay outside the browser.
function location(result, expectedTask, original) {
  const out = result?.structuredContent
  const { connectionId, taskId, executionId, projectCode, status, interactionId } = out?.data || {}
  if (result?.isError || out?.kind !== 'MANAGED_EXECUTION' || taskId !== expectedTask
      || !Number.isSafeInteger(connectionId) || connectionId < 1 || !statusNames.has(status)
      || typeof executionId !== 'string' || !/^mex_[0-9a-f]{32}$/.test(executionId)
      || typeof projectCode !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9_-]{0,95}$/.test(projectCode)
      || /^(?:rpi_[0-9a-f]{64}|rpr_[\w-]{43}|rpc_[\w-]{32})$/.test(projectCode)
      || (interactionId != null && (status !== 'WAITING_APPROVAL' || typeof interactionId !== 'string'
          || !/^mei_[0-9a-f]{32}$/.test(interactionId)))
      || (original && (original.connectionId !== connectionId || original.executionId !== executionId
          || original.projectCode !== projectCode))) invalid()
  const data = { connectionId, taskId, executionId, projectCode, status, interactionId }
  return { structuredContent:{kind:out.kind,data}, isError:false }
}

function route(origin, {method, url, socket, headers:h}) {
  if (socket.remoteAddress !== ip || method !== 'GET' || 'http://'+h.host !== origin
      || h.authorization || h['proxy-authorization'] || h['transfer-encoding']
      || Number(h['content-length'] ?? 0) !== 0 || (h.origin && h.origin !== host)) return
  if (origin === app && url === '/' && h['sec-fetch-dest'] === 'iframe' && h.referer === host+'/') return 'card'
  if (origin !== host) return
  if (url === '/' && h['sec-fetch-dest'] === 'document') return 'page'
  if (url === '/state' && h['sec-fetch-site'] === 'same-origin' && h.referer === host+'/') return 'state'
}

function parentPage(nonce, deadline) {
  return `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1"><title>ReachAI · Codex 托管执行</title>
  <style nonce="${nonce}">
  body{margin:0;background:#eef4f6;font:15px/1.55 system-ui,"Microsoft YaHei",sans-serif;color:#16313a}
  main{max-width:780px;margin:30px auto;padding:0 16px}h1{margin:0 0 8px;font-size:22px}p{margin:6px 0;color:#516678}
  iframe{border:0;background:white;border-radius:16px;width:100%;height:700px;box-shadow:0 5px 24px #1231}
  nav{display:flex;gap:20px;flex-wrap:wrap;margin:16px 0}a{color:#006c61;text-decoration:none}a:hover{text-decoration:underline}
  #task{font-size:13px;overflow-wrap:anywhere}#status{font-weight:650;color:#006c61}
  </style></head><body><main><h1>Codex · 托管执行</h1><p id="task">${taskId} · <span id="status" role="status">正在读取任务…</span></p>
  <p>请在 ReachAI 卡片中自行核对并决定。配对码只填入卡片，切勿发到对话中。</p>
  <nav><a target="_blank" rel="noopener noreferrer" href="${admin+credentials}">打开访问凭据 ↗</a>
  <a id="taskLink" target="_blank" rel="noopener noreferrer" hidden>在工作台核对 ↗</a><a href="/">重新读取任务</a></nav>
  <div id="slot"></div></main>
  <script nonce="${nonce}">
  const app='${app}',admin='${admin}',control='${control}',credentials='${credentials}'
  const label=document.getElementById('status'),link=document.getElementById('taskLink')
  const frame=document.createElement('iframe')
  frame.title='ReachAI 本人审批'
  frame.sandbox='allow-scripts allow-forms allow-same-origin'
  let payload,taskPath,expired=false
  setTimeout(()=>{
    expired=true
    frame.remove()
    label.textContent='联验已到期，请重新启动本机宿主'
  },Math.max(0,${deadline}-Date.now()))
  async function refresh() {
    if(expired)return
    const response=await fetch('/state',{cache:'no-store',credentials:'omit',redirect:'error'})
    if(!response.ok)throw new Error()
    const current=await response.json()
    const data=current.structuredContent.data
    if(expired)return
    label.textContent=data.status
    taskPath='/registry/projects/'+data.projectCode+'/sdk-access?workTask='+data.taskId
    link.href=admin+taskPath
    link.hidden=false
    return current
  }
  function fail(){if(!expired)label.textContent='读取失败，请重新读取原任务'}
  addEventListener('message',event=>{
    if(expired || event.source!==frame.contentWindow || event.origin!==app || event.data?.jsonrpc!=='2.0')return
    const {id,method,params}=event.data
    const send=data=>frame.contentWindow.postMessage({jsonrpc:'2.0',...data},app)
    if(method==='ui/initialize' && params?.protocolVersion==='2026-01-26')
      send({id,result:{protocolVersion:params.protocolVersion,hostCapabilities:{message:{},openLinks:{}},
        hostInfo:{name:'ReachAI local card host',version:'1'},hostContext:{}}})
    else if(method==='ui/notifications/initialized')send({method:'ui/notifications/tool-result',params:payload})
    else if(method==='ui/notifications/size-changed' && Number.isFinite(params?.height))
      frame.style.height=Math.min(1400,Math.max(150,Math.ceil(params.height)))+'px'
    else if(method==='ui/open-link'){
      const path=[credentials,taskPath].find(path=>params?.url===admin+path || params?.url===control+path)
      if(path)window.open(admin+path,'_blank','noopener,noreferrer')
      send({id,result:{isError:!path}})
    }else if(method==='ui/message'){
      send({id,result:{}})
      refresh().catch(fail)
      setTimeout(()=>refresh().catch(fail),3000)
    }
  })
  refresh().then(result=>{if(expired)return;payload=result;frame.src=app+'/';document.getElementById('slot').replaceChildren(frame)}).catch(fail)
  </script></body></html>`
}

function client(home, stop) {
  // Resolve the same installed CLI as test-codex-platform-mcp.mjs. Personal configuration is out of scope.
  const env = { CODEX_HOME:home, RUST_LOG:'off', NO_PROXY:'127.0.0.1,localhost' }
  for (const k of ['PATH','PATHEXT','SystemRoot','WINDIR','COMSPEC','TMP','TEMP','TMPDIR','HOME',
    'USERPROFILE','LOCALAPPDATA','APPDATA','ProgramFiles','ProgramFiles(x86)','LANG','LC_ALL']) {
    if (process.env[k]) env[k] = process.env[k]
  }
  const options = { env, cwd:home, windowsHide:true, timeout:15000, encoding:'utf8', stdio:['ignore','pipe','pipe'] }
  const args = []
  let exe = 'codex'
  if (process.platform === 'win32') {
    const wrapper = execFileSync(join(env.SystemRoot,'System32','where.exe'), ['codex.cmd'], options).split(/\r?\n/)[0].trim()
    exe = process.execPath
    args.push(join(dirname(wrapper),'node_modules','@openai','codex','bin','codex.js'))
  }
  const server = 'reachai_local_'+randomBytes(8).toString('hex')
  const overrides = ['-c','features.apps=false','-c','analytics.enabled=false','-c','history.persistence="none"']
  const list = () => JSON.parse(execFileSync(exe,[...args,'mcp','list',...overrides,'--json'],options))
  for (const entry of list()) {
    if (!/^[A-Za-z0-9_-]+$/.test(entry.name)) invalid()
    overrides.push('-c','mcp_servers.'+entry.name+'.enabled=false')
  }
  overrides.push('-c','mcp_servers.'+server+'.url="'+control+'/mcp/platform"',
    '-c','mcp_servers.'+server+'.bearer_token_env_var="REACHAI_PLATFORM_AI_TOKEN"')
  const enabled = list().filter(e=>e.enabled)
  if (enabled.length !== 1 || enabled[0].name !== server) invalid()
  // The bearer is never a command-line parameter, URL, browser message or file.
  const child = spawn(exe,[...args,'app-server',...overrides],{
    cwd:home, windowsHide:true, env:{...env,REACHAI_PLATFORM_AI_TOKEN:token}, stdio:['pipe','pipe','ignore']
  })
  const pending = new Map()
  let serial = 0
  const closed = new Promise(resolve=>child.once('close',resolve))
  child.on('error',()=>stop(true))
  child.stdin.on('error',()=>stop(true))
  child.stdout.on('error',()=>stop(true))
  child.once('exit',()=>stop(true))
  createInterface({input:child.stdout}).on('error',()=>stop(true)).on('line',line=>{
    let msg
    try { msg = JSON.parse(line) } catch { return }
    if (msg && !msg.method) pending.get(msg.id)?.(msg)
  })
  function call(method,params) {
    if (!child.stdin.writable) invalid()
    return new Promise((resolve,reject)=>{
      const id = ++serial
      const timer = setTimeout(()=>pending.get(id)?.(),18000)
      pending.set(id,msg=>{
        clearTimeout(timer)
        pending.delete(id)
        if (!msg?.result || msg.error) reject(new Error('Codex request failed'))
        else resolve(msg.result)
      })
      child.stdin.write(JSON.stringify({id,method,params})+'\n')
    })
  }
  async function connect() {
    await call('initialize',{clientInfo:{name:'reachai-local-card',version:'1.0',title:null},
      capabilities:{experimentalApi:true,requestAttestation:false}})
    child.stdin.write(JSON.stringify({method:'initialized'})+'\n')
    const threadId = (await call('thread/start',{cwd:home,ephemeral:true})).thread.id
    let entry
    for (let n=0;n<40;n++) {
      const result = await call('mcpServerStatus/list',{threadId,detail:'full'})
      if (result.data.some(s=>s.name!==server && Object.keys(s.tools||{}).length)) invalid()
      entry = result.data.find(s=>s.name===server)
      if (entry?.tools?.[tool]) break
      await delay(250)
    }
    validateTool(entry)
    const contents = await call('mcpServer/resource/read',{threadId,server,uri})
    const card = validateCard(contents.contents?.[0])
    let original, inflight
    function read() {
      // There is no caller-supplied method, tool, execution, decision, command or target.
      inflight ??= call('mcpServer/tool/call',{threadId,server,tool,arguments:{taskId}})
        .then(response=>location(response,taskId,original)).finally(()=>{inflight=null})
      return inflight
    }
    original = (await read()).structuredContent.data
    return {card,read,status:original.status}
  }
  async function close() {
    for (const done of pending.values()) done()
    child.stdin.end()
    await Promise.race([closed,delay(5000,undefined,{ref:false})])
    if (child.pid && child.exitCode === null && child.signalCode === null) {
      if (process.platform === 'win32') {
        try { execFileSync(join(env.SystemRoot,'System32','taskkill.exe'),['/PID',String(child.pid),'/T','/F'],{...options,stdio:'ignore'}) }
        catch { child.kill() }
      } else child.kill('SIGKILL')
      await Promise.race([closed,delay(2000,undefined,{ref:false})])
    }
    child.stdout.destroy()
  }
  return {connect,close}
}

async function run() {
  const temporaryRoot = realpathSync(tmpdir())
  const home = mkdtempSync(join(temporaryRoot,'reachai-local-card-'))
  const listeners = []
  let stage = '启动本机 Codex', rpc, ready, deadline
  let finish
  const stopped = new Promise(resolve=>{finish=resolve})
  let stopping = false
  function stop(failed = false) {
    if (stopping) return
    stopping = true
    if (failed) {
      // Never log child output, request bodies, workspace configuration, errors or credentials.
      console.error('联验未完成，请检查'+stage+'。')
      process.exitCode = 1
    }
    for (const http of listeners) { http.close(); http.closeAllConnections() }
    finish()
  }
  async function bind(origin) {
    const http = createServer(async (req,res)=>{
      res.setHeader('Cache-Control','no-store')
      res.setHeader('X-Content-Type-Options','nosniff')
      res.setHeader('Referrer-Policy','origin')
      res.setHeader('Permissions-Policy','camera=(),microphone=(),geolocation=()')
      if (!ready || stopping || Date.now() >= deadline) {res.writeHead(503).end();return}
      try {
        switch (route(origin,req)) {
          case 'card':
            res.setHeader('Content-Security-Policy',ready.card.policy)
            res.setHeader('Referrer-Policy','no-referrer')
            res.setHeader('Content-Type','text/html; charset=utf-8')
            return res.end(ready.card.html)
          case 'page': {
            const nonce = randomBytes(18).toString('base64')
            res.setHeader('X-Frame-Options','DENY')
            res.setHeader('Cross-Origin-Opener-Policy','same-origin')
            res.setHeader('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; connect-src 'self'; frame-src "+app+"; script-src 'nonce-"+nonce+"'; style-src 'nonce-"+nonce+"'")
            res.setHeader('Content-Type','text/html; charset=utf-8')
            return res.end(parentPage(nonce,deadline))
          }
          case 'state':
            res.setHeader('Content-Type','application/json; charset=utf-8')
            return res.end(JSON.stringify(await ready.read()))
          default:
            res.writeHead(403).end()
        }
      } catch {
        if (!res.headersSent && !res.destroyed) res.writeHead(503).end()
        else res.destroy()
      }
    })
    listeners.push(http)
    http.on('error',()=>stop(true))
    http.listen(Number(new URL(origin).port),ip)
    await Promise.race([once(http,'listening'),stopped])
  }
  for (const signal of ['SIGINT','SIGTERM','SIGHUP']) process.once(signal,()=>stop())
  let timer = setTimeout(()=>stop(true),90000)
  try {
    rpc = client(home,stop)
    stage = 'Codex 连接、原任务访问权限、可信来源和审批卡片版本'
    const result = await Promise.race([rpc.connect(),stopped])
    if (stopping) return
    stage = '本机端口 18787 和 18788'
    await bind(host)
    if (stopping) return
    await bind(app)
    if (stopping) return
    clearTimeout(timer)
    timer = setTimeout(()=>stop(),lifetime)
    deadline = Date.now()+lifetime
    ready = result
    stage = '本机 Codex 和卡片宿主'
    console.log('已通过 Codex 读取原任务，当前状态为 '+ready.status+'。请打开 '+host+'/')
    console.log('本机宿主将在 60 分钟后关闭。可按 Ctrl+C 提前退出，退出不会取消任务或提交决定。')
    await stopped
  } catch { stop(true) }
  finally {
    clearTimeout(timer)
    await rpc?.close()
    // Only the disposable directory created above can be removed. Never touch the user's Codex home.
    if (dirname(home) !== temporaryRoot || !/^reachai-local-card-[a-zA-Z0-9]{6}$/.test(basename(home))
        || realpathSync(home) !== home) invalid()
    await rm(home,{recursive:true,force:true,maxRetries:10,retryDelay:150})
  }
}

// Fully offline. No temporary home, network listener, process launch or environment credential is needed.
function selfTest() {
  const schema = {additionalProperties:false,required:['taskId'],properties:{taskId:{type:'string'}}}
  const descriptor = {_meta:{ui:{resourceUri:uri}},annotations:{readOnlyHint:true},inputSchema:schema}
  const entry = {tools:{[tool]:descriptor},resources:[{uri,mimeType:'text/html;profile=mcp-app'}]}
  validateTool(entry)
  assert.throws(()=>validateTool({...entry,resources:[]}))
  assert.throws(()=>validateTool({...entry,tools:{[tool]:{...descriptor,annotations:{readOnlyHint:false}}}}))
  assert.throws(()=>validateTool({...entry,tools:{[tool]:{...descriptor,inputSchema:{...schema,additionalProperties:true}}}}))
  const pageScript = parentPage('test',Date.now()).match(/<script nonce="test">([\s\S]*?)<\/script>/)[1]
  assert.doesNotThrow(()=>new Script(pageScript))
  const task = 'ait_'+'0'.repeat(24)
  const data = {taskId:task,connectionId:1,projectCode:'orders',status:'WAITING_APPROVAL',
    executionId:'mex_'+'a'.repeat(32),interactionId:'mei_'+'b'.repeat(32)}
  const response = fields => ({structuredContent:{kind:'MANAGED_EXECUTION',data:{...data,...fields}}})
  const view = location(response({extra:'private',command:['not visible']}),task)
  assert.deepEqual(view.structuredContent.data,data)
  for (const change of [{taskId:task+'1'},{connectionId:2},{executionId:'mex_'+'c'.repeat(32)},
    {projectCode:'../other'},{status:'UNKNOWN'},{interactionId:'invalid'}]) {
    assert.throws(()=>location(response(change),task,data))
  }
  assert.throws(()=>location(response({projectCode:'rpi_'+'a'.repeat(64)}),task))
  const text = readFileSync(template,'utf8').replace('__REACHAI_REVIEW_BASE__',JSON.stringify(admin))
    .replace('__REACHAI_REVIEW_ORIGINS__',JSON.stringify([app]))
  const resource = {uri,mimeType:'text/html;profile=mcp-app',text,
    _meta:{ui:{csp:{connectDomains:[admin],resourceDomains:[]}}}}
  assert.ok(validateCard(resource).policy.includes("script-src 'sha256-"))
  assert.throws(()=>validateCard({...resource,text:text+'<script></script>'}))
  assert.throws(()=>validateCard({...resource,text:text.replace(app,host)}))
  assert.throws(()=>validateCard({...resource,_meta:{ui:{csp:{connectDomains:['https://example.test']}}}}))
  const req = {method:'GET',url:'/',socket:{remoteAddress:ip},
    headers:{host:new URL(app).host,referer:host+'/','sec-fetch-dest':'iframe'}}
  assert.equal(route(app,req),'card')
  for (const headers of [{host:'localhost:18788'},{referer:'https://example.test/'},
    {'sec-fetch-dest':'document'},{authorization:'not accepted'}]) {
    assert.equal(route(app,{...req,headers:{...req.headers,...headers}}),undefined)
  }
  assert.equal(route(app,{...req,socket:{remoteAddress:'192.0.2.1'}}),undefined)
  const state = {...req,url:'/state',headers:{host:new URL(host).host,referer:host+'/','sec-fetch-site':'same-origin'}}
  assert.equal(route(host,state),'state')
  for (const change of [{url:'/state?other=1'},{method:'POST'},{headers:{...state.headers,'sec-fetch-site':'cross-site'}}]) {
    assert.equal(route(host,{...state,...change}),undefined)
  }
  console.log('本机卡片宿主离线校验通过。')
}

if (process.argv.length === 3 && taskId === '--self-test') selfTest()
else if (process.argv.length === 3 && taskId === '--help') {
  console.log(usage)
  console.log('使用当前进程的 REACHAI_PLATFORM_AI_TOKEN。仅读取本人已有任务，运行上限 60 分钟。')
  console.log('本机 Control 使用 '+control+'，审批卡片可信来源仅配置 '+app+'。')
}
else if (process.argv.length !== 3 || !taskPattern.test(taskId) || !/^rpi_[0-9a-f]{64}$/.test(token || '')) {
  console.error('需要原任务编号和进程环境中的 REACHAI_PLATFORM_AI_TOKEN。请勿将令牌写入命令行。')
  console.error(usage)
  process.exitCode = 2
} else {
  try { await run() }
  catch { console.error('无法创建或清理临时 Codex 目录。'); process.exitCode=1 }
}
