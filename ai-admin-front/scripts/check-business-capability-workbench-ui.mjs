import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

const read = path => readFileSync(join(process.cwd(), path), 'utf8')
const changesDrawer = read('src/views/capability/components/CapabilityChangesDrawer.vue')
const routes = read('src/router/index.ts')
const catalog = read('src/views/registry/resources/ResourceCatalog.vue')
const tools = read('src/views/registry/resources/ResourceCapabilityToolbar.vue')
const detailHost = read('src/views/registry/resources/ResourceCapabilityDetail.vue')

assert.match(catalog, /<ResourceCapabilityToolbar v-if="capabilityView"/, '能力工具栏必须独立于目录是否为空')
assert.match(catalog, /<ResourceCapabilityDetail /)
assert.doesNotMatch(catalog, /catalogLocation|按来源维护|业务方法目录|原能力分类|归类来源/)
for (const tag of ['BusinessMethodDetailDialog', 'HttpApiDetailDialog']) assert.match(detailHost, new RegExp('<' + tag))
assert.match(tools, /<CapabilityChangesDrawer/, '项目页必须复用契约变更确认与历史抽屉')
assert.match(tools, /<ResourceHttpTools/, '项目页必须保留导入与鉴权')
assert.match(changesDrawer, /<AppDrawer/, '契约变更必须使用公共 AppDrawer')
assert.match(changesDrawer, /<CapabilityReviewPanel/, '契约变更抽屉必须复用统一的变更评审面板')

for (const text of ['业务能力', 'HTTP 连接与鉴权', '添加能力', '同步 SDK', '重新扫描文档', '待确认变更', '变更记录']) {
  assert.ok(tools.includes(text), `项目能力工具栏缺少 ${text}`)
}

assert.doesNotMatch(routes, /path: 'scan-project\/:id'|name: 'ScanProjectDetail'|path: 'business-capabilities'|name: 'BusinessCapabilityWorkbench'/, '旧重复管理页与历史能力分类工作台必须退场')

for (const retiredPath of [
  'src/views/capability/BusinessCapabilityWorkbench.vue',
  'src/views/capability/BusinessMethodCatalog.vue',
  'src/views/api/HttpApiCatalog.vue',
  'src/views/capability/components/BusinessCapabilityCatalogList.vue',
  'src/views/capability/components/CatalogClassificationSections.vue',
  'src/views/capability/components/CatalogClassificationEditor.vue',
  'src/views/capability/components/catalogClassification.ts',
  'src/views/capability/components/useCatalogClassification.ts',
  'src/views/capability/composables/useCatalogClassificationEditor.ts',
  'src/views/capability/composables/useCatalogClassificationMode.ts',
  'src/api/semanticDoc.ts',
  'src/types/semanticDoc.ts',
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
  'src/views/api-market/ApiMarket.vue',
  'src/api/apiMarket.ts',
  'src/types/apiMarket.ts',
  'src/utils/apiMarketWorkflow.ts',
]) {
  assert.equal(existsSync(join(process.cwd(), retiredPath)), false, `${retiredPath} 必须彻底退场`)
}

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
console.log('Business capability ownership and feature handover checks passed.')
