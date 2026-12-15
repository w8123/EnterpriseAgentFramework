import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { compileScript, parse as parseSfc } from '@vue/compiler-sfc'
import { baseParse, NodeTypes } from '@vue/compiler-dom'

const read = path => readFileSync(join(process.cwd(), path), 'utf8')
const shell = read('src/views/capability/BusinessCapabilityWorkbench.vue')
const changesDrawer = read('src/views/capability/components/CapabilityChangesDrawer.vue')
const routes = read('src/router/index.ts')
const classificationSections = read('src/views/capability/components/CatalogClassificationSections.vue')
const classificationEditor = read('src/views/capability/components/CatalogClassificationEditor.vue')
const classificationActions = read('src/views/capability/composables/useCatalogClassificationEditor.ts')

// Inspect the real template tree so moving navigation inside a tab cannot pass via matching text.
const { descriptor, errors } = parseSfc(shell)
assert.deepEqual(errors, [], '业务能力外层模板必须可解析')
assert.ok(descriptor.template, '业务能力外层必须有模板')
const elements = []
function collectElements(node, ancestors = []) {
  if (node.type === NodeTypes.ELEMENT) {
    elements.push({ node, ancestors })
    for (const child of node.children) collectElements(child, [...ancestors, node])
  } else if (node.type === NodeTypes.ROOT) {
    for (const child of node.children) collectElements(child, ancestors)
  }
}
collectElements(baseParse(descriptor.template.content))
const attribute = (node, name) => node.props.find(prop => prop.type === NodeTypes.ATTRIBUTE && prop.name === name)
const directive = (node, name, argument) => node.props.find(prop => prop.type === NodeTypes.DIRECTIVE
  && prop.name === name && (argument === undefined || prop.arg?.content === argument))
const withClass = name => elements.filter(({ node }) => attribute(node, 'class')?.value?.content.split(/\s+/).includes(name))
const headers = elements.filter(({ node }) => node.tag === 'PageHeader')
assert.equal(headers.length, 1, '统一工作台只能有一个共享页头')
assert.equal(attribute(headers[0].node, 'variant')?.value?.content, 'standard', '工作台须使用标准紧凑页头，不能回到overview hero')
assert.ok(attribute(headers[0].node, 'compact'), '工作台页头必须使用共享组件的compact模式')
assert.equal(attribute(headers[0].node, 'compact').value, undefined, 'compact必须为布尔模式')
assert.equal(directive(headers[0].node, 'bind', 'artwork')?.exp?.content, 'false', '工作台页头不得占用装饰背景高度')
assert.equal(attribute(headers[0].node, 'title')?.value?.content, '业务能力')
assert.equal(attribute(headers[0].node, 'eyebrow'), undefined, '不得重新添加装饰性业务能力重复标题')
assert.equal(elements.filter(({ node }) => ['h1', 'header'].includes(node.tag)).length, 0, '外层不得另造第二个hero或标题')
assert.equal(withClass('business-capability-workspaces').length, 0, '不得恢复能力目录与接入与变更的双层主导航')
const catalogActions = withClass('business-capability-catalog-actions')
assert.equal(catalogActions.length, 1, '目录操作只能有一个容器')
assert.ok(catalogActions[0].ancestors.some(node => node.tag === 'PageHeader')
  && !catalogActions[0].ancestors.some(node => ['LiquidGlassTabs', 'el-tab-pane'].includes(node.tag)),
  '目录同步、变更与分类操作须集中在公共页头操作区，资产 TAB 只负责类型切换')
const tabs = elements.filter(({ node }) => node.tag === 'LiquidGlassTabs')
assert.match(read('src/components/common/LiquidGlassTabs.vue'), /<el-tabs v-bind="\$attrs"/, '公共标签页须转交 before-leave 与原生属性')
assert.equal(tabs.length, 1, '业务方法/HTTP API 分类只能在资产目录出现一份')
const sharedScope = withClass('business-capability-scope')
assert.equal(sharedScope.length, 0, '不得恢复已移除的页签右侧项目共享说明')
assert.doesNotMatch(descriptor.template.content, /项目共享 · (?:Java )?业务方法与 HTTP API/, '不得恢复已移除的页签右侧项目共享说明')
assert.ok(elements.some(({ node }) => node.tag === 'CapabilityChangesDrawer'), '工作台必须通过抽屉承接契约变更确认与历史记录')
assert.match(changesDrawer, /<AppDrawer/, '契约变更必须使用公共 AppDrawer')
assert.match(changesDrawer, /<CapabilityReviewPanel/, '契约变更抽屉必须复用统一的变更评审面板')

for (const text of ['业务方法', 'HTTP API', '接口鉴权', '添加 API', '同步 SDK', '重新扫描文档', '待确认变更', '变更记录', '分类管理']) {
  assert.ok(shell.includes(text), `工作台缺少 ${text}`)
}
for (const retiredText of ["label: '能力目录'", '接入与变更', '批量整理说明', '关联分析', '合并业务分类', '项目接入与同步', '发布给员工和助手', '接入进度']) {
  assert.ok(!shell.includes(retiredText), `工作台不得恢复已退场文案：${retiredText}`)
}

function assertCatalogTabs(source) {
  const script = compileScript(parseSfc(source).descriptor, { id: 'catalog-tabs' }).scriptSetupAst || []
  const views = script.flatMap(node => node.type === 'VariableDeclaration' ? node.declarations : [])
    .find(node => node.id.name === 'tabs')?.init
  const array = views?.type === 'TSAsExpression' ? views.expression : views
  assert.equal(array?.type, 'ArrayExpression')
  assert.deepEqual(array.elements.map(item => Object.fromEntries(
    item.properties
      .filter(prop => prop.value.type === 'StringLiteral')
      .map(prop => [prop.key.name, prop.value.value]),
  )), [
    { value: 'java-methods', label: '业务方法' },
    { value: 'http-apis', label: 'HTTP API' },
  ], '业务能力主标签页只能包含业务方法与 HTTP API')
}
assertCatalogTabs(shell)

assert.match(routes, /BusinessCapabilityLegacyWorkspace/, '旧工作区深链必须平顺回退到能力目录或变更抽屉')
assert.match(routes, /BusinessCapabilityLegacyGroups/, '原分组链接必须转到能力目录')
assert.match(routes, /apiDetail/, '旧独立 HTTP API 详情地址必须转到目录内统一弹窗')
assert.doesNotMatch(routes, /path: 'scan-project\/:id'|name: 'ScanProjectDetail'/, '旧重复管理页必须退场')

for (const retiredPath of [
  'src/views/capability/source',
  'src/views/api/HttpApiDetail.vue',
  'src/views/api/components/ProjectOnboardingGuide.vue',
  'src/views/api/projectOnboarding.ts',
  'src/views/api/components/HttpApiPublishFlowsDialog.vue',
  'src/api/apiGraph.ts',
  'src/utils/scanProjectToolExport.ts',
  'src/utils/scanSensitiveLabels.ts',
  'src/views/capability/components/CapabilityEnrichmentPanel.vue',
  'src/views/capability/components/CapabilitySemanticDocument.vue',
  'src/views/capability/components/CapabilityParamHints.vue',
  'src/views/capability/components/CatalogGroupFilter.vue',
  'src/views/scan/ScanProjectDetail.vue',
  'src/views/capability/components/CapabilityWorkflowHandoff.vue',
  'src/views/capability/components/useCapabilityWorkflowHandoff.ts',
  'src/views/workflow/capabilityWorkflowHandoff.ts',
  'src/views/workflow/composables/useWorkflowCapabilityHandoff.ts',
]) {
  assert.equal(existsSync(join(process.cwd(), retiredPath)), false, `${retiredPath} 必须彻底退场`)
}

assert.match(read('src/views/capability/components/BusinessCapabilityCatalogList.vue'), /preserve-empty-body/, '空结果必须保留分类导航和整理入口')
assert.match(read('src/styles/_project-list.scss'), /project-list-table-shell--fit:not\(\.data-table-shell--preserve-empty-body\):has/, '空表隐藏规则必须尊重共享持久内容变体')

for (const file of ['src/views/capability/BusinessMethodCatalog.vue', 'src/views/api/HttpApiCatalog.vue']) {
  const catalog = read(file)
  assert.match(catalog, /<CatalogClassificationSections/, '分类必须融入两类能力的列表')
  assert.match(catalog, /<CatalogClassificationEditor/, '分类整理必须在目录承接')
  assert.doesNotMatch(catalog, /ProjectOnboardingGuide|HttpApiPublishFlowsDialog|AiHandoffButton|method-catalog-actions|api-catalog-actions|发布给员工和助手/,
    `${file} 不得恢复越界向导、单步流程批量发布或重复中间工具栏`)
}
assert.doesNotMatch(read('src/views/api/HttpApiCatalog.vue'), /环境筛选/, 'HTTP API 目录不得保留单项目下无效的环境筛选')
assert.match(read('src/views/api/HttpApiCatalog.vue'), /<HttpApiDetailDialog/, 'HTTP API 目录必须原位承接统一详情弹窗')

assert.match(classificationSections, /本页/, '分页分类不能冒充全量成员')
assert.match(classificationSections, /未分类/)
assert.match(classificationEditor, /onBeforeRouteUpdate\(requestLeave\)/, '离开编辑上下文须保护草稿')
for (const action of ['createScanModule', 'renameScanModule', 'getClassificationAssignments', 'replaceClassifications']) {
  assert.ok(classificationActions.includes(action), `分类动作缺少 ${action}`)
}
assert.doesNotMatch(classificationActions, /getCapabilityEnrichment|saveSemanticDoc|generateSemanticDoc/, '分类整理不得保留 AI 语义文档读写')
assert.match(classificationSections, /新增分类/, '调整模式须有独立新增分类入口')
assert.match(classificationSections, /v-if="canAdjust" class="classification-selection"/, '空结果也必须保留新增分类入口')
for (const [file, source] of [
  ['classification editor', classificationEditor],
  ['classification actions', classificationActions],
  ['semantic API', read('src/api/semanticDoc.ts')],
  ['semantic types', read('src/types/semanticDoc.ts')],
]) {
  assert.doesNotMatch(source, /mergeScanModules|ModuleMergeRequest|mergeTargetId|selectedSources|mergeConfirmed|groups\/merge|确认合并分类/,
    `${file} 不得保留分类合并状态、请求或契约`)
}
assert.doesNotMatch(read('src/api/semanticDoc.ts'), /\/api\/scan-projects|\/api\/scan-modules|\/api\/tools|semantic-docs|enrichment/, '分类 API 不得保留语义文档或旧维护入口')

assert.match(read('src/composables/useCatalogQuery.ts'), /disposed \|\| leaving \|\| route.path !== ownerPath/)
for (const [file, referencesApi] of [
  ['src/views/api/components/HttpApiDetailDialog.vue', 'getHttpApiReferences'],
  ['src/views/capability/components/BusinessMethodDetailDialog.vue', 'getBusinessMethodReferences'],
]) {
  const detail = read(file)
  assert.match(detail, /<AppDialog[\s\S]*?class="capability-inspector(?:\s|")/, `${file} 必须使用统一的 capability-inspector 双栏弹窗骨架`)
  assert.doesNotMatch(detail, /CapabilityEnrichmentPanel|CapabilitySemanticDocument|CapabilityParamHints|业务说明/,
    `${file} 不得保留业务说明或关系参数提示`)
  assert.doesNotMatch(detail, /WorkflowHandoff|workflowHandoff|workflow-handoff|用于\s*Workflow/,
    `${file} 不得恢复能力详情到 Workflow 的添加入口`)
  for (const tabLabel of ['输入与返回', '试调用', '使用位置', '接入信息']) {
    assert.ok(detail.includes(tabLabel), `${file} 必须提供统一的 ${tabLabel} 标签页`)
  }
  assert.match(detail, new RegExp(`${referencesApi}\\(`), `${file} 必须保留真实使用位置查询`)
  assert.match(detail, /usageRoute\(usage\)/, `${file} 必须保留已有引用的查看入口`)
  assert.match(detail, /runtimeEvidence === 'COMPLETE'[\s\S]*?publicationEvidence === 'COMPLETE'/,
    `${file} 不能将不完整的引用证据视为没有使用方`)
}

const workflowStudio = read('src/views/workflow/WorkflowStudio.vue')
assert.doesNotMatch(workflowStudio, /[Cc]apabilityHandoff|useWorkflowCapabilityHandoff|capability-handoff/,
  'Workflow Studio 不得恢复来自能力详情的添加请求接收逻辑')
assert.match(workflowStudio, /<NodeConfigPanel[\s\S]*?:project-id="studio\?\.projectId \|\| null"[\s\S]*?:project-code="studio\?\.projectCode \|\| null"/,
  'Workflow Studio 必须保留所属项目的节点资源配置')
assert.match(read('src/views/workflow/studio-panels/NodeConfigPanel.vue'), /tool: ToolConfigPanel/,
  '能力节点必须继续使用原生资源配置面板')
const toolConfigPanel = read('src/views/workflow/studio-panels/ToolConfigPanel.vue')
for (const picker of ['openBusinessMethodPicker', 'openHttpApiPicker']) {
  assert.ok(toolConfigPanel.includes(`@click="${picker}"`), `Workflow Studio 必须保留 ${picker} 选择入口`)
}
for (const selection of ['applyBusinessMethodSelection', 'applyHttpApiSelection']) {
  assert.match(toolConfigPanel, new RegExp(`${selection}\\(config\\.value,`),
    `Workflow Studio 必须继续通过 ${selection} 应用所选资源`)
}
const apiMarket = read('src/views/api-market/ApiMarket.vue')
assert.doesNotMatch(apiMarket, /createWorkflowFromIntegration|creatingWorkflow|workflowFeedback|buildApiMarketWorkflowDraft|创建\s*Workflow/,
  'API 市场不得恢复单 API 的 Workflow 草稿创建入口或专用逻辑')
assert.equal(existsSync(join(process.cwd(), 'src/utils/apiMarketWorkflow.ts')), false,
  'API 市场专用 Workflow 草稿构造工具必须退场')
assert.match(apiMarket, /@click="openOwnerApi\(row, binding\.apiId\)"/,
  'API 市场必须保留配置所属 API 的入口')
assert.match(apiMarket, /async function openOwnerApi\(/,
  'API 市场必须继续提供所属 API 详情跳转')
console.log('Business capability workbench ownership and feature handover checks passed.')
