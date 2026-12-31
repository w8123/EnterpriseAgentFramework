// Browser-only contract for the MCP App. Intercept every request, including both document navigations.
// No Control server, login, worker, live credentials or actual approval is used here.
import assert from 'node:assert/strict'
import { readFileSync, mkdirSync } from 'node:fs'
import { createRequire } from 'node:module'
import { join } from 'node:path'

const { chromium } = createRequire(import.meta.url)('playwright')
const base = 'https://console.example.test'
const origin = 'https://card.example.test'
const host = 'https://chat.example.test'
const template = readFileSync(new URL('../../services/reachai-control-service/src/main/resources/ai-assist/apps/approval.html', import.meta.url), 'utf8')
const html = template.replace('__REACHAI_REVIEW_BASE__', JSON.stringify(base))
  .replace('__REACHAI_REVIEW_ORIGINS__', JSON.stringify([origin]))
const code = 'rpc_' + 'x'.repeat(32), token = 'rpr_' + 'y'.repeat(43)
const target = { connectionId:19, taskId:'ait_'+'1'.repeat(24), executionId:'mex_'+'2'.repeat(32), interactionId:'mei_'+'3'.repeat(32) }
const data = { ...target, projectCode:'orders', status:'WAITING_APPROVAL' }
const request = { executionId:target.executionId, interactionId:target.interactionId, approvalRequestId:'0' }
const uiRequest = { ...request, schema:'reachai.managed-executor.approval-ui.v1', approvalKind:'COMMAND',
  command:['git','status','--','card-fixture.txt'], reason:'<img src="x">', actions:['approve_once','reject'] }
const preview = { ...data, ...request, username:'alice', status:'WAITING_USER', expiresAt:'2099-03-01T12:00:00',
  uiRequest, expectedDigest:'b'.repeat(64) }
const calls = [], errors = []
let response = preview, outcome = 'ok'
const browser = await chromium.launch({headless:true, channel:process.env.REACHAI_REVIEW_BROWSER || undefined})
try {
  const page = await browser.newPage({viewport:{width:540,height:820}})
  page.setDefaultTimeout(8000)
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/*', async route => {
    const req = route.request()
    const document = body => route.fulfill({contentType:'text/html; charset=utf-8',body})
    if (req.url() === host+'/fixture') return document('<main></main>')
    if (req.url() === origin+'/app') return document(html)
    const headers = {'Access-Control-Allow-Origin':origin, 'Access-Control-Allow-Methods':'POST',
      'Access-Control-Allow-Headers':'Authorization,Content-Type'}
    const prefix = base+'/api/ai-review/'
    if (!req.url().startsWith(prefix)) { errors.push(req.url()); return route.abort() }
    if (req.method() === 'OPTIONS') return route.fulfill({headers,status:204})
    const action = req.url().slice(prefix.length)
    const {authorization, cookie, referer, origin:caller} = req.headers()
    calls.push({action, method:req.method(), caller, authorization, cookie, referer, body:req.postDataJSON()})
    if (action === 'exchange') return route.fulfill({headers,json:{connectionId:19,token,ttlSeconds:1800}})
    if (action === 'managed/preview') return route.fulfill({headers,json:response})
    if (outcome === 'stale') return route.fulfill({headers,status:409})
    const expired = outcome === 'expired'
    return route.fulfill({headers,json:{...request, expired, commandSequence:1, idempotentReplay:false,
      decision:action === 'managed/approve' && !expired ? 'accept':'decline'}})
  })
  await page.goto(host+'/fixture')
  const mount = async (locator=data, opaque=false) => {
    await page.evaluate(({origin,locator,opaque}) => {
      const frame=document.createElement('iframe')
      frame.style='width:100%;height:780px;border:0'
      frame.sandbox=opaque?'allow-scripts allow-forms':'allow-scripts allow-forms allow-same-origin'
      window.messages ??= []
      const reply = message => frame.contentWindow.postMessage({jsonrpc:'2.0',...message},opaque?'*':origin)
      window.publish = data => reply({method:'ui/notifications/tool-result',
        params:{structuredContent:{kind:'MANAGED_EXECUTION',data,reviewPath:'https://untrusted.example.test'}}})
      window.onmessage = event => {
        if(event.source!==frame.contentWindow)return
        const msg=event.data
        window.messages.push(msg)
        if(msg.method==='ui/initialize')reply({id:msg.id,result:{protocolVersion:msg.params.protocolVersion,
          hostCapabilities:{message:{},openLinks:{}},hostInfo:{name:'Fixture',version:'1'},hostContext:{}}})
        if(msg.method==='ui/notifications/initialized')window.publish(locator)
        if(msg.method==='ui/notifications/size-changed')frame.style.height=msg.params.height+'px'
      }
      frame.src=origin+'/app'
      document.querySelector('main').replaceChildren(frame)
    },{origin,locator,opaque})
    return page.frameLocator('iframe')
  }
  const evidence = async name => {
    const dir=process.env.REACHAI_REVIEW_EVIDENCE
    if(!dir)return
    mkdirSync(dir,{recursive:true})
    await page.locator('iframe').screenshot({path:join(dir,name+'.png')})
  }
  let card = await mount({...data,status:'RUNNING',interactionId:null})
  await card.getByText(/执行中。本卡片没有可提交的请求/).waitFor()
  card = await mount(data,true)
  await card.getByText('当前宿主未启用可信卡片。').waitFor()
  assert.equal(calls.length,0)
  card = await mount({...data,decision:'accept',uiRequest:{command:['host-command']}})
  await card.getByLabel('一次性配对码').fill(code)
  await card.getByText('配对并查看',{exact:true}).click()
  await card.getByText('核对托管命令 · orders').waitFor()
  assert.deepEqual(JSON.parse(await card.locator('pre').innerText()),uiRequest.command)
  assert.equal(await card.locator('img').count(),0)
  assert.match(await card.locator('#who').innerText(),/alice/)
  await card.getByText('在 ReachAI 查看原任务 ↗').click()
  await card.getByText(base+'/registry/projects/orders/sdk-access?workTask='+target.taskId,{exact:true}).waitFor()
  const approve = () => card.getByText('仅批准这一次',{exact:true})
  const commit = () => card.getByText('确认批准',{exact:true})
  await approve().evaluate(button => button.click())
  assert.equal(await card.locator('#confirm').isVisible(),false)
  await approve().click()
  await commit().evaluate(button => button.click())
  await card.getByText('返回核对').click()
  assert.deepEqual(calls.map(c=>c.action),['exchange','managed/preview'])
  await approve().click()
  await evidence('managed-confirm')
  await commit().click()
  await card.getByText(/已批准本次命令/).waitFor()
  assert.equal(await card.locator('#review').isVisible(),false)
  assert.equal(calls.at(-1).action,'managed/approve')
  card = await mount()
  await card.getByText('拒绝',{exact:true}).click()
  await card.getByText('确认拒绝',{exact:true}).click()
  await card.getByText(/已拒绝本次命令/).waitFor()
  assert.equal(calls.at(-1).action,'managed/reject')
  outcome = 'expired'
  card = await mount()
  await approve().click()
  await commit().click()
  await card.getByText(/本次请求已过期，命令未获批准/).waitFor()
  outcome = 'stale'
  card = await mount()
  await approve().click()
  await commit().click()
  await card.getByText(/本卡片不会重试/).waitFor()
  assert.equal(await card.locator('#review').isVisible(),false)
  // Replacing a target during confirmation invalidates the original intent.
  card = await mount()
  await approve().click()
  await page.evaluate(data=>window.publish({...data,interactionId:'mei_'+'4'.repeat(32)}),data)
  await card.getByText(/请求已变化。请重新打开原任务/).waitFor()
  assert.equal(await commit().isVisible(),false)
  response = {...preview,interactionId:'mei_'+'4'.repeat(32)}
  card = await mount()
  await card.getByText(/无法使用卡片审批/).waitFor()
  assert.equal(await approve().isVisible(),false)
  response = {...preview,uiRequest:{...uiRequest,approvalKind:'FILE_CHANGE'}}
  card = await mount()
  await card.getByText(/无法在卡片中完整展示/).waitFor()
  assert.equal(await approve().isVisible(),false)
  assert.deepEqual(calls.filter(c=>c.action!=='managed/preview').map(c=>c.action),
    ['exchange','managed/approve','managed/reject','managed/approve','managed/approve'])
  for (const c of calls) {
    assert.equal(c.caller,origin)
    assert.equal(c.method,'POST')
    assert.equal(c.authorization,c.action==='exchange'?'Pair '+code:'Review '+token)
    assert.equal(c.cookie,undefined)
    assert.equal(c.referer,undefined)
    assert.deepEqual(c.body,c.action==='exchange'?{connectionId:19}
      :c.action==='managed/preview'?target:{...target,expectedDigest:preview.expectedDigest})
  }
  const messages = await page.evaluate(()=>window.messages)
  assert.equal(messages.filter(m=>m.method==='ui/message').length,3)
  assert.ok(messages.filter(m=>m.method==='ui/message').every(m=>m.params.content[0].text.includes(target.taskId)))
  assert.equal(messages.find(m=>m.method==='ui/open-link').params.url,
    base+'/registry/projects/orders/sdk-access?workTask='+target.taskId)
  for (const secret of [code,token,preview.expectedDigest,'card-fixture.txt',preview.username])
    assert.equal(JSON.stringify(messages).includes(secret),false)
  assert.deepEqual(errors,[])
  console.log('Managed MCP App browser fixture passed.')
} finally { await browser.close() }
