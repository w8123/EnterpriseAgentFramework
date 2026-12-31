// 开发者篇的截图。用平台管理员账号登录，切到「开发人员」身份。
// 依赖一键体验初始化完成：芋道已接入、ERP 助手和 4 个查询 Workflow 已发布、MCP 服务 yudao-erp-employee 已发布。
import { loginReachai, mark, settle } from './helpers.mjs'

async function openAsDeveloper(page, context, env, route, workspace = 'developer') {
  await context.addInitScript(value => {
    try {
      for (let id = 1; id <= 5; id++) localStorage.setItem(`reachai.sidebar.workspace.user.${id}`, value)
    } catch { /* 隐私模式下忽略 */ }
  }, workspace)
  await loginReachai(page, env)
  await page.goto(`${env.reachai}${route}`)
  await settle(page, 2200)
}

function devPage(name, title, route, prepare, workspace) {
  return {
    name, title,
    async run({ page, context, env }) {
      await openAsDeveloper(page, context, env, route, workspace)
      if (prepare) return prepare(page)
    },
  }
}

function businessIndexRoute(list = false) {
  const project = process.env.REACHAI_INDEX_EXAMPLE_PROJECT?.trim() || 'yudao-erp'
  const code = !list && process.env.REACHAI_INDEX_EXAMPLE_CODE?.trim()
  return '/biz-index' + (code ? '/' + encodeURIComponent(code) : '') + '?projectCode=' + encodeURIComponent(project)
}

// 仅在体验环境已准备好示例索引时采集详情，避免把空列表误存为详情截图。
function businessIndexShots() {
  if (!process.env.REACHAI_INDEX_EXAMPLE_CODE?.trim()) return []
  return [
    ['overview', '索引概览', '.overview .counts'],
    ['structure', '索引数据结构', '.field-browser .rows'],
    ['sync', '索引数据同步', '.sync .outcome, .sync .records'],
    ['test', '索引检索测试', '.search-test .workspace'],
    ['sdk', '索引 SDK 接入', '.examples .code-shell'],
  ].map(([tab, title, selector]) =>
    devPage(`dev-business-data-index-${tab}`, title, businessIndexRoute() + '&tab=' + tab, async page => {
      await page.locator(selector).first().waitFor()
      await settle(page, 500)
    }))
}

async function openAgent(page, tabText) {
  const erp = page.locator('.agent-card, .agent-table tr').filter({ has: page.getByText('ERP 助手', { exact: true }) })
  await erp.getByRole('button', { name: '编辑', exact: true }).first().click()
  await settle(page, 2000)
  if (tabText) {
    await page.getByText(tabText, { exact: true }).first().click()
    await settle(page, 1500)
  } else {
    await page.getByRole('radiogroup', { name: '员工选模范围' }).waitFor()
  }
}

export const developerShots = [
  devPage('dev-plugins', '插件中心', '/plugins'),
  devPage('dev-projects', '项目管理', '/registry/projects', async page => {
    await mark(page.getByRole('button', { name: '接入项目' }), '接入新的业务系统')
  }),
  devPage('dev-new-project', '接入项目：生成接入令牌', '/registry/projects', async page => {
    await page.getByRole('button', { name: '接入项目' }).click()
    await settle(page, 600)
    await page.getByRole('button', { name: '手动接入' }).click()
    await settle(page, 800)
    await page.getByPlaceholder('如：智能客服平台').fill('订单系统')
    await page.getByPlaceholder('如：customer-service').fill('order-service')
    await page.getByPlaceholder('http://localhost:8080').fill('http://192.168.1.20:8080')
  }),
  devPage('dev-project-detail', '项目详情', '/registry/projects/yudao-erp'),
  devPage('dev-business-data-index', '业务数据索引', businessIndexRoute(), async page => {
    await page.locator('.biz-index-list-page .workbench-list-surface, .biz-index-detail-page .index-workspace').waitFor()
    await page.locator('.el-loading-mask').first().waitFor({ state: 'hidden' })
  }),
  devPage('dev-business-data-index-create', '新建业务数据索引', businessIndexRoute(true), async page => {
    await page.getByRole('button', { name: '新建索引', exact: true }).first().click()
    const dialog = page.locator('.biz-index-editor')
    await dialog.getByLabel('索引名称', { exact: true }).waitFor()
    await dialog.locator('.source').waitFor()
    await settle(page, 450)
  }),
  ...businessIndexShots(),
  devPage('dev-sdk-access', '项目接入工作台', '/registry/projects/yudao-erp/sdk-access', async page => {
    await page.getByText('高级开发', { exact: true }).waitFor()
  }),
  devPage('dev-sdk-grants', 'SDK 资源授权', '/registry/projects/yudao-erp/sdk-access', async page => {
    await page.getByText('高级开发', { exact: true }).click()
    await page.getByRole('menuitem', { name: 'SDK 资源授权', exact: true }).click()
    await page.getByRole('button', { name: '添加模型别名' }).click()
    await page.getByPlaceholder('如 order-summary').fill('order-summary')
    await settle(page, 500)
    return page.locator('.el-drawer').filter({ has: page.locator('.resource-grants-drawer') })
  }),
  devPage('dev-code-agent', '代码 Agent 接入状态', '/registry/projects/' +
    encodeURIComponent(process.env.REACHAI_SDK_EXAMPLE_PROJECT || 'yudao-erp'), async page => {
    await page.getByText('代码 Agent 接入状态', { exact: true }).first().click()
    const panel = page.getByRole('region', { name: '代码 Agent 接入' })
    await panel.waitFor()
    await panel.getByText(/正在读取|正在核对/).waitFor({ state: 'hidden' })
    return panel
  }),
  devPage('dev-capabilities', '项目业务能力', '/registry/projects/yudao-erp/resources?tab=capabilities', async page => {
    await page.locator('.entries article').first().waitFor()
  }),
  devPage('dev-capability-detail', '业务方法详情', '/registry/projects/yudao-erp/resources?tab=capabilities', async page => {
    await page.getByRole('textbox', { name: '搜索资源' }).fill('查询产品库存')
    await page.locator('.entries article button.title', { hasText: '查询产品库存' }).first().click()
    await page.getByRole('tab', { name: '输入与返回' }).waitFor()
    await settle(page, 2000)
  }),
  devPage('dev-model-new', '接入模型：选择厂商', '/model/instances', async page => {
    await page.getByRole('button', { name: '接入模型' }).click()
    await settle(page, 1200)
  }),
  devPage('dev-workflows', 'Workflow 列表', '/workflows'),
  devPage('dev-workflow-new', '新建 Workflow：选择起点', '/workflows', async page => {
    await page.getByRole('button', { name: '新建 Workflow' }).click()
    await settle(page, 1200)
  }),
  devPage('dev-workflow-studio', 'Workflow Studio', '/workflows', async page => {
    await page.getByText('查询产品库存').first().click()
    await settle(page, 2500)
  }),
  devPage('dev-agent-overview', 'Agent 模型与决策', '/agent', page => openAgent(page)),
  devPage('dev-agent-business', 'Agent 项目能力', '/agent', page => openAgent(page, '项目能力')),
  devPage('dev-agent-embed', 'Agent 的嵌入设置', '/agent', page => openAgent(page, '嵌入')),
  // 芋道的业务方法要求真实员工身份，管理台调试用的是平台账号，调用会被拒绝，所以这里只拍调试页本身。
  devPage('dev-agent-debug', 'Agent 调试', '/agent', async page => {
    await page.getByText('调试', { exact: true }).first().click()
    await settle(page, 2000)
  }),
  devPage('dev-handoff', '交给我的 AI', '/workflows', async page => {
    await page.getByRole('button', { name: '交给我的 AI' }).click()
    await settle(page, 1200)
  }),
  devPage('dev-ai-connections', '我的 AI 工具接入（平台账号）', '/me/ai-connections', null, 'my'),
  devPage('dev-page-assistant', '页面管理', '/registry/projects/yudao-erp/resources?tab=pages'),
  devPage('dev-retrofit', 'AI 改造记录', '/registry/projects/yudao-erp/retrofit-records'),
  devPage('dev-mcp-new', '新建 MCP 服务', '/mcp-hub/publications', async page => {
    await page.getByRole('button', { name: '新建 MCP 服务' }).click()
    await settle(page, 1000)
  }),
  devPage('dev-mcp-tools', 'MCP 服务开放的工具', '/mcp-hub/publications', async page => {
    await page.getByRole('button', { name: '管理', exact: true }).first().click()
    await settle(page, 2200)
  }),
  devPage('dev-kb-new', '新建知识库', '/knowledge', async page => {
    await page.getByRole('button', { name: '新建知识库' }).first().click()
    await settle(page, 1200)
  }),
  devPage('dev-prompts', '提示词库', '/prompts'),
]
