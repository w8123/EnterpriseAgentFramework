// Run only through PlatformAiCardTest with an ephemeral loopback host and a disposable H2 owner.
// No login, approval credential or approval contents are passed on a command line or sent to an MCP host.
import { createRequire } from 'node:module'
import { readFileSync, mkdirSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { createServer } from 'node:http'

const { chromium } = createRequire(import.meta.url)('playwright')
const { origin, code, role, group, raced } = JSON.parse(readFileSync(0,'utf8'))
assert.match(origin, /^http:\/\/127\.0\.0\.1:\d+$/)
const browser = await chromium.launch({ headless:true, channel:process.env.REACHAI_REVIEW_BROWSER || undefined })
// Use a real loopback top-level origin. An intercepted navigation has no network address space in Chromium.
const host = createServer((_req,res)=>{
  res.setHeader('Content-Type','text/html; charset=utf-8')
  res.end('<!doctype html><style>body{margin:16px;background:#eff4f7}iframe{background:white;width:100%;height:700px;border:none;border-radius:16px;box-shadow:0 4px 10px #1231}</style><main></main>')
})
try {
  await new Promise(resolve=>host.listen(0,'127.0.0.1',resolve))
  const page = await browser.newPage({viewport:{width:670,height:850}})
  page.setDefaultTimeout(15000)
  page.on('pageerror', error => console.error('Card script failed', error.name))
  page.on('requestfailed', req => console.error('Request failed', new URL(req.url()).pathname, req.failure()?.errorText))
  const errors = []
  page.on('response', res => { if (res.status() >= 400) errors.push([new URL(res.url()).pathname,res.status()]) })
  const messages = []
  await page.goto('http://127.0.0.1:'+host.address().port+'/fixture')
  await page.exposeFunction('observed', m => {messages.push(JSON.stringify(m))})
  const mount = async (ids, opaque=false) => {
    await page.evaluate(({origin,ids,opaque})=>{
      const frame=document.createElement('iframe')
      frame.sandbox=opaque?'allow-scripts allow-forms':'allow-scripts allow-forms allow-same-origin'
      window.onmessage=event=>{
        if(event.source!==frame.contentWindow)return
        const msg=event.data
        window.observed(msg)
        const reply = data => event.source.postMessage({jsonrpc:'2.0',...data},opaque?'*':origin)
        if(msg.method==='ui/initialize')reply({id:msg.id,result:{protocolVersion:msg.params.protocolVersion,hostCapabilities:{message:{},openLinks:{}},hostInfo:{name:'Fixture',version:'1'},hostContext:{}}})
        if(msg.method==='ui/notifications/initialized'){
          const rows=ids.map(id=>({data:{id,connectionId:19,status:'PENDING'}}))
          reply({method:'ui/notifications/tool-result',params:{structuredContent:ids.length>1?{items:rows}:rows[0]}})
        }
        if(msg.method==='ui/notifications/size-changed')frame.style.height=msg.params.height+'px'
      }
      frame.src=origin+'/app'
      document.querySelector('main').replaceChildren(frame)
    }, {origin,ids,opaque})
    return page.frameLocator('iframe')
  }
  const evidence = async name=>{
    const dir = process.env.REACHAI_REVIEW_EVIDENCE
    if(!dir)return
    mkdirSync(dir,{recursive:true})
    await page.locator('iframe').screenshot({path:join(dir,name+'.png')})
  }
  let card=await mount([role])
  try { await card.getByLabel('一次性配对码').waitFor() } catch {
    throw new Error('Card pairing not displayed. Events: ' + messages.map(m=>JSON.parse(m).method).join(',') +
      ' Frames: ' + page.frames().map(f=>f.url().split('?')[0]).join(','))
  }
  await evidence('inline-pair')
  await card.getByText('前往访问凭据生成配对码 ↗').click()
  await card.getByText(/\/me\/ai-connections\?tab=credentials$/).waitFor()
  await card.getByLabel('一次性配对码').fill(code)
  await card.getByText('配对并查看',{exact:true}).click()
  await card.getByText('sales.summary',{exact:true}).waitFor()
  await card.getByText('批准',{exact:true}).click()
  await card.getByText('返回核对',{exact:true}).click()
  await card.getByText('批准',{exact:true}).click()
  await evidence('inline-approval')
  await card.getByText('确认批准',{exact:true}).click()
  await card.getByText('已批准 1 项，等待原连接执行。',{exact:true}).waitFor()
  await evidence('inline-approved')
  card=await mount(group)
  await card.getByText('已选 0 / 2 项',{exact:true}).waitFor()
  assert.equal(await card.getByText('批准',{exact:true}).isDisabled(),true)
  await card.getByRole('checkbox').first().check()
  await card.getByText('拒绝',{exact:true}).click()
  await evidence('inline-group')
  await card.getByText('确认拒绝',{exact:true}).click()
  await card.getByText('已拒绝 1 项。',{exact:true}).waitFor()
  assert.equal(await card.getByRole('checkbox').count(),1)
  card=await mount([raced])
  await card.getByText('批准',{exact:true}).click()
  await card.getByText('确认批准',{exact:true}).click()
  await card.getByText(/申请已变化.*已拒绝 1 项/).waitFor()
  assert.equal(await card.getByText('批准',{exact:true}).isVisible(),false)
  assert.deepEqual(errors,[['/api/ai-review/approve',409]])
  await card.getByText('刷新状态',{exact:true}).click()
  await card.getByText('已拒绝 1 项。',{exact:true}).waitFor()
  card=await mount([role],true)
  await card.getByText('当前宿主未启用可信卡片。',{exact:true}).waitFor()
  assert.equal(await card.getByLabel('一次性配对码').isVisible(),false)
  assert.equal(messages.some(m=>m.includes(code)||m.includes('rpr_')||m.includes('sales.summary')||m.includes('requestDigest')),false)
  assert.equal(messages.filter(m=>m.includes('"ui/message"')).length,2)
  assert.deepEqual(messages.map(m=>JSON.parse(m)).filter(m=>m.method==='ui/open-link')
    .map(m=>new URL(m.params.url).search),['?tab=credentials'])
} finally { host.close(); await browser.close() }
