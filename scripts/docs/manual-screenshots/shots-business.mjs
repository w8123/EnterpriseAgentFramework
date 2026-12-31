// 业务人员篇的截图（在芋道 ERP 里使用 AI 助手和员工个人页）。
import { loginYudao, mark, openReachai, settle } from './helpers.mjs'

const panel = page => page.locator('section.eaf-chat__panel')

async function openAssistant(page, env) {
  await loginYudao(page, env)
  const launcher = page.locator('[data-reachai-part="launcher"]:visible').first()
  await page.locator('section.eaf-chat__panel:visible, [data-reachai-part="launcher"]:visible').first().waitFor()
  if (!await panel(page).isVisible()) await launcher.click()
  await panel(page).waitFor({ state: 'visible' })
}

/** 只拍对话框和它左边一点业务页面，读者能看清对话内容又知道它在哪。 */
async function panelClip(page, extraLeft = 360) {
  const box = await panel(page).boundingBox()
  const x = Math.max(0, box.x - extraLeft)
  const y = Math.max(0, box.y - 70)
  return { clip: { x, y, width: box.x + box.width + 16 - x, height: Math.min(900, box.y + box.height + 16) - y } }
}

async function ask(page, text, wait = 15000) {
  await page.getByPlaceholder('输入消息').fill(text)
  await page.keyboard.press('Control+Enter')
  // 等到助手回答完成：发送按钮重新可用，且最后一条消息不再是「正在处理」。
  await page.waitForFunction(() => !document.body.innerText.includes('正在处理') && !document.body.innerText.includes('正在生成回答'), null, { timeout: wait }).catch(() => {})
  await settle(page, 1500)
}

/** 截图里不出现真实的个人连接密钥。 */
async function maskKeys(page) {
  await page.evaluate(() => {
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (/rai_[A-Za-z0-9_-]{30,}/.test(node.nodeValue)) node.nodeValue = node.nodeValue.replace(/rai_[A-Za-z0-9_-]{30,}/g, 'rai_••••••••（你的个人密钥）')
    }
  })
}

async function toolsEntry(page) {
  const chat = panel(page)
  const more = chat.locator('[data-reachai-part="more-button"]')
  if (await more.getAttribute('aria-expanded') !== 'true') await more.click()
  const entry = chat.locator('[data-reachai-part="menu-ai-tools"]')
  await entry.waitFor()
  return entry
}

async function openToolsPanel(page) {
  await (await toolsEntry(page)).click()
  await settle(page, 1500)
}

/** 从芋道助手打开员工个人页，返回个人页。 */
async function openPortal(page, context, env, tab, height = 900) {
  await openAssistant(page, env)
  await openToolsPanel(page)
  const [portal] = await Promise.all([context.waitForEvent('page'), page.getByText('在浏览器里管理').locator('visible=true').first().click()])
  await portal.setViewportSize({ width: 1440, height })
  await settle(portal, 2500)
  if (tab) {
    await portal.getByText(new RegExp('^\\s*' + tab)).locator('visible=true').first().click()
    await settle(portal, 2000)
  }
  return portal
}

function portalShot(name, title, tab, prepare, height = 900) {
  return {
    name, title,
    async run({ page, context, env }) {
      const portal = await openPortal(page, context, env, tab, height)
      if (prepare) await prepare(portal)
      await maskKeys(portal)
      // 后续由主脚本对 portal 截图：把 portal 换成当前页。
      return { __page: portal }
    },
  }
}

export const businessShots = [
  {
    name: 'business-documents-assistant',
    title: '使用平台默认模型处理文档',
    async run({ page, env }) {
      const doc = { id: 'example-note', title: '项目会议纪要', revision: 1, updatedAt: '2026-05-18T07:28:00Z' }
      await page.route('**/api/me/documents/commands', route => {
        const command = route.request().postDataJSON()
        if (command.action === 'LIST') return route.fulfill({ json: { documents: [doc] } })
        if (command.action !== 'GET' || command.id !== doc.id) return route.abort()
        const blocks = [doc.title, '本周五下午两点在项目材料库召开到货验收会议。', '请各小组准备验收清单和质量证明材料。']
          .map((text, i) => ({ id: 'p' + i, kind: i ? 'paragraph' : 'title', text }))
        return route.fulfill({ json: { ...doc, content: { blocks, comments: [], suggestions: [] } } })
      })
      await openReachai(page, env, '/me/documents?documentId=' + doc.id)
      // Keep the synthetic request pending until the screenshot context closes.
      await page.route('**/api/**/execute*', () => {})
      const question = '根据纪要起草一份到货验收通知，请生成可对照的候选稿。'
      await page.locator('.rd-box textarea').fill(question)
      await page.locator('.rd-box [title="发送"]').click()
      await page.locator('.rd-stream .rd-human').filter({ hasText: question }).waitFor()
      await page.locator('.rd-stream [role="status"]').waitFor()
      return page.locator('.rd-workspace')
    },
  },
  {
    name: 'business-documents-home',
    title: '从文档首页新建、导入或继续编辑',
    async run({ page, env }) {
      // Only synthetic summaries appear in the handbook. Never load a personal draft.
      await page.route('**/api/me/documents/commands', route => {
        if (route.request().postDataJSON().action !== 'LIST') return route.abort()
        const documents = ['工程物资采购合同', '设备验收记录', '项目周会纪要', '采购补充协议'].map((title, i) => ({
          title, id: 'sample-' + i, revision: [4, 1, 2, 1][i],
          updatedAt: new Date(Date.UTC(2026, 4, 18 - i, 7, 28 - i)).toISOString(),
        }))
        return route.fulfill({ json: { documents } })
      })
      await openReachai(page, env, '/me/documents')
      await page.getByText('工程物资采购合同', { exact: true }).waitFor()
      return page.locator('.documents-home')
    },
  },
  {
    name: 'business-documents',
    title: '工作台中的修订与原文',
    async run({ page, env }) {
      // 使用隔离的宿主示例，避免对用户文档或真实模型会话产生写入。
      const host = 'https://documents.example.test'
      await page.route(host + '/**', async route => {
        const req = route.request()
        if (req.url() === host + '/') {
          return route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="zh-CN"><meta charset="UTF-8"><style>body{margin:0}#host{height:100vh}</style><div id="host"></div></html>' })
        }
        if (/\/documents\/commands$/.test(req.url())) {
          const cmd = req.postDataJSON()
          if (cmd.action === 'CREATE') return route.fulfill({ json: {
            id:'manual-doc', title:cmd.title, content:cmd.content, revision:1, updatedAt:'2026-01-01T00:00:00Z',
          } })
          if (cmd.action === 'SAVE') return route.fulfill({ json: { ...cmd, revision:cmd.baseRevision+1, updatedAt:'2026-01-01T00:00:01Z' } })
        }
        return route.abort()
      })
      await page.goto(host)
      const sdk = process.env.REACHAI_SCREENSHOT_SDK_DIR
      const asset = name => sdk ? { path: sdk + '/' + name } : { url: env.reachai + '/sdk/documents/' + name }
      await page.addStyleTag(asset('style.css'))
      await page.addScriptTag(asset('reachai-documents.umd.js'))
      await page.evaluate(async () => {
        const sample = [
          '# 项目采购合同', '甲方　工程建设有限公司', '乙方　材料供应有限公司',
          '## 第一条　采购内容', '双方就工程项目所需材料的供应和验收约定如下。',
          '## 第二条　付款方式', '甲方应在签订合同后支付合同总额的40%作为预付款。',
          '余款在双方完成到货验收后，按实际结算情况支付。',
          '## 第三条　交付与验收', '交货时应同时提供交货清单与项目要求的质量证明材料。',
        ].join('\n\n')
        let opened
        const ready = new Promise(resolve => { opened = resolve })
        const draft = window.ReachAIDocuments.createDocumentWorkspace({
          container: document.querySelector('#host'), file: new File([sample], '采购合同.md'),
          baseUrl: location.origin, session: () => ({token:'sample',sessionId:'sample'}),
          agentName: '文档协作助手', onEvent: name => { if (name === 'opened') opened() },
        })
        await ready
        const file = new File([draft.exportFile()], '采购合同.docx')
        draft.destroy()
        const nativeReady = new Promise(resolve => { opened = resolve })
        const handle = window.ReachAIDocuments.createDocumentWorkspace({
          container: document.querySelector('#host'), file,
          baseUrl: location.origin, session: () => ({token:'sample',sessionId:'sample'}),
          agentName: '文档协作助手', onEvent: name => { if (name === 'opened') opened() },
        })
        await nativeReady
        const {documentId, revision, draftRevision, blocks} = handle.snapshot()
        const b=blocks.find(item=>item.text.includes('40%'))
        const start=b.text.indexOf('40%')
        handle.present({type:'document', documentId, revision, draftRevision,
          suggestions:[{blockId:b.id, start, end:start+3, quote:'40%', replacement:'30%',
            title:'核对预付款比例', reason:'请核对项目付款计划，确认后再调整。', source:'项目计划表 · 示例'}]})
        await handle.save()
      })
      await page.locator('.word-tabs').getByText('审阅').click()
      await page.locator('.rd-review-tools').getByText('修订').click()
      await page.locator('.rd-side').getByText('采纳', {exact:true}).waitFor()
    },
  },
  {
    name: 'business-assistant-panel',
    title: '芋道 ERP 右下角的 AI 助手',
    async run({ page, env }) {
      await openAssistant(page, env)
      await mark(panel(page), 'AI 助手')
    },
  },
  {
    name: 'business-assistant-stock',
    title: '在助手里问库存',
    async run({ page, env }) {
      await openAssistant(page, env)
      await ask(page, '罗技无线鼠标还有多少库存？')
      return panelClip(page)
    },
  },
  {
    name: 'business-assistant-customers',
    title: '在助手里查客户',
    async run({ page, env }) {
      await openAssistant(page, env)
      await ask(page, '帮我查一下上海的客户')
      return panelClip(page)
    },
  },
  {
    name: 'business-tools-entry',
    title: '「在我的 AI 工具中使用」入口',
    async run({ page, env }) {
      await openAssistant(page, env)
      await mark(await toolsEntry(page), '在我的 AI 工具中使用')
      return panelClip(page)
    },
  },
  {
    name: 'business-tools-choose',
    title: '选择系统和 AI 工具',
    async run({ page, env }) {
      await openAssistant(page, env)
      await openToolsPanel(page)
      return panelClip(page)
    },
  },
  {
    name: 'business-tools-generated',
    title: '生成连接后复制的命令',
    async run({ page, env }) {
      await openAssistant(page, env)
      await openToolsPanel(page)
      await page.getByRole('button', { name: /生成连接/ }).click()
      await settle(page, 2500)
      await maskKeys(page)
      return panelClip(page)
    },
  },
  portalShot('business-portal-setup', '个人页：接入与体验', null),
  portalShot('business-portal-capabilities', '个人页：我能办的事', '我能办的事', null, 760),
  portalShot('business-portal-credentials', '个人页：访问凭据', '访问凭据', null, 520),
  portalShot('business-portal-apps', '个人页：工作流应用', '工作流应用', null, 760),
  portalShot('business-portal-records', '个人页：任务记录', '任务记录'),
  portalShot('business-portal-approvals', '个人页：我的审批', '我的审批', null, 460),
  portalShot('business-portal-assistant', '个人页：我的助手', '我的助手', async portal => {
    await portal.getByPlaceholder(/说说要办的事/).fill('罗技机械键盘还有多少库存？')
    await portal.keyboard.press('Control+Enter')
    await portal.waitForTimeout(12000)
  }),
  portalShot('business-portal-memory', '个人页：我的记忆', '我的记忆', null, 640),
]
