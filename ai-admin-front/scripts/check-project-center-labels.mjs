import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'

const root = process.cwd()

const failures = []

const sidebar = readFileSync(resolve(root, 'src/components/common/sidebarMenu.ts'), 'utf8')
if (sidebar.includes("label: '注册中心'")) {
  failures.push('sidebar menu group still labels the project area as 注册中心')
}
if (sidebar.includes("label: '项目中心'")) {
  failures.push('sidebar main menu should not expose the implementation-oriented 项目中心 label')
}
if (sidebar.includes("index: '/registry-group'")) {
  failures.push('sidebar 改造项目 should be a direct menu item instead of a submenu group')
}
if (
  sidebar.includes("{ kind: 'group', label: '资产与编排' }")
  || sidebar.includes("{ kind: 'group', label: '平台治理' }")
  || sidebar.includes("{ kind: 'group', label: '未完成' }")
) {
  failures.push('sidebar should use task-oriented groups instead of the retired technical inventory groups')
}

const transformationGroupIndex = sidebar.indexOf("{ kind: 'group', label: '智能化改造' }")
const dashboardIndex = sidebar.indexOf("{ kind: 'item', index: '/dashboard', label: '概览', icon: DataAnalysis }")
// 菜单项现在按多行对象书写并带 requiredPermissions，用正则定位
const projectManagementIndex = sidebar.search(/index:\s*'\/registry\/projects',\s*label:\s*'项目管理'/)
const assetGroupIndex = sidebar.indexOf("{ kind: 'group', label: 'AI 资产' }")
const skillIndex = sidebar.search(/index:\s*'\/skills',\s*label:\s*'Skill'/)
const workflowIndex = sidebar.indexOf("index: '/workflows'")
const agentIndex = sidebar.indexOf("index: '/agent'")
const marketIndex = sidebar.search(/index:\s*'\/api-market',\s*label:\s*'API 市场'/)
const integrationIndex = sidebar.indexOf("index: '/integration-group'")
const pluginsIndex = sidebar.search(/index:\s*'\/plugins',\s*label:\s*'插件中心'/)
const runtimeGovernanceGroupIndex = sidebar.indexOf("{ kind: 'group', label: '运行与治理' }")
const runOpsIndex = sidebar.indexOf("index: '/run-center'")
const platformResourceGroupIndex = sidebar.indexOf("{ kind: 'group', label: '平台资源' }")

if (
  transformationGroupIndex === -1
  || dashboardIndex === -1
  || projectManagementIndex === -1
  || assetGroupIndex === -1
  || !(
    transformationGroupIndex < dashboardIndex
    && dashboardIndex < projectManagementIndex
    && projectManagementIndex < assetGroupIndex
  )
) {
  failures.push('sidebar should lead with 概览 and 项目管理 under 智能化改造')
}

if (
  skillIndex === -1
  || sidebar.includes("{ index: '/skill-market', label: 'Skill 市场' }")
  || !(assetGroupIndex < skillIndex && skillIndex < integrationIndex)
) {
  failures.push('sidebar should expose one Skill asset entry and keep the market inside the Skill workspace')
}

if (
  sidebar.includes("index: '/business-capabilities'")
  || sidebar.includes("index: '/business-methods'")
  || sidebar.includes("index: '/apis'")
  || workflowIndex === -1
  || agentIndex === -1
  || integrationIndex === -1
  || pluginsIndex === -1
  || sidebar.includes("{ index: '/tool', label: '工具目录' }")
  || !(
    assetGroupIndex < workflowIndex
    && workflowIndex < agentIndex
    && agentIndex < marketIndex
    && marketIndex < skillIndex
    && skillIndex < integrationIndex
    && integrationIndex < pluginsIndex
  )
) {
  failures.push('capabilities belong to projects, shared API market belongs to AI assets alongside Workflow, Agent and Skill')
}

if (
  runtimeGovernanceGroupIndex === -1
  || runOpsIndex === -1
  || platformResourceGroupIndex === -1
  || !(
    assetGroupIndex < runtimeGovernanceGroupIndex
    && runtimeGovernanceGroupIndex < runOpsIndex
    && runOpsIndex < platformResourceGroupIndex
  )
) {
  failures.push('sidebar should surface 运行中心 before platform resources')
}

if (sidebar.includes('/registry/runtimes') || sidebar.includes('Runtime 纳管')) {
  failures.push('sidebar should not expose the retired Runtime registry')
}

if (sidebar.includes("index: '/diagnostics-group'") || sidebar.includes('/tool/retrieval') || sidebar.includes("label: '实验室'")) {
  failures.push('sidebar must not restore the retired 实验室 group or Tool retrieval page')
}

if (/index:\s*['"]\/(?:capability(?:\/[^'"]*)?|tools?|tools\/(?:compositions|interactions))['"]/.test(sidebar)
  || sidebar.includes('CapabilitySyncSnapshot') || sidebar.includes('RegistrySyncDiagnostics')) {
  failures.push('sidebar must not restore a third asset catalog or project sync diagnostics as a global entry')
}

const router = readFileSync(resolve(root, 'src/router/index.ts'), 'utf8')
if (router.includes("title: '注册中心") || router.includes("{ title: '注册中心' }")) {
  failures.push('registry route titles or breadcrumbs still expose 注册中心')
}

if (router.includes('/registry/runtimes') || router.includes('RuntimeRegistry') || router.includes('Runtime 纳管')) {
  failures.push('router should not expose the retired Runtime registry')
}

if (
  router.includes("import('@/views/tool/ToolList.vue')")
  || /path:\s*['"](?:capability(?:\/[^'"]*)?|tools?|tools\/(?:compositions|interactions))['"]/.test(router)
  || existsSync(resolve(root, 'src/views/tool/ToolList.vue'))
) {
  failures.push('generic Tool and Capability catalog routes and redirects must remain retired')
}

if (
  !router.includes("name: 'ProjectBusinessResources'")
  || router.includes("path: 'business-capabilities'")
  || router.includes("import('@/views/capability/BusinessCapabilityWorkbench.vue')")
  || router.includes("path: 'business-methods'")
  || router.includes("path: 'apis'")
  || router.includes('CapabilityReview')
  || router.includes('CapabilitySyncSnapshot')
  || router.includes('CapabilityKernel')
) {
  failures.push('retired global capability catalog routes must remain removed and owned by ProjectBusinessResources')
}

if (
  router.includes('sync-diagnostics')
  || router.includes('RegistrySyncDiagnostics')
  || existsSync(resolve(root, 'src/views/registry/RegistrySyncDiagnostics.vue'))
) {
  failures.push('sync-diagnostics must not reappear as a page or redirect')
}

const registryApi = readFileSync(resolve(root, 'src/api/registry.ts'), 'utf8')
if (/\b(?:diffRegistryCapabilities|syncRegistryCapabilities|CapabilitySyncRequest|CapabilitySyncResponse)\b|\/capabilities\/(?:diff|sync)/.test(registryApi)) {
  failures.push('the frontend must not restore dedicated project sync diagnostics API wrappers')
}

const capabilityToolbar = readFileSync(resolve(root, 'src/views/registry/resources/ResourceCapabilityToolbar.vue'), 'utf8')

const projectList = readFileSync(resolve(root, 'src/views/registry/RegistryProjectList.vue'), 'utf8')
if (projectList.includes('tag-brand">注册中心')) {
  failures.push('project list hero tag still exposes 注册中心')
}

const projectWorkbench = readFileSync(resolve(root, 'src/views/registry/composables/useRegistryProjectWorkbench.ts'), 'utf8')
if (projectWorkbench.includes("title: '能力变更评审'") || projectWorkbench.includes("title: '同步能力快照'")) {
  failures.push('project detail workbench should not show 能力变更评审 or 同步能力快照 cards')
}

const projectDetail = readFileSync(resolve(root, 'src/views/registry/RegistryProjectDetail.vue'), 'utf8')
if (/资源授权|openResourceGrants/.test(projectWorkbench) || !projectDetail.includes('@open-resource-grants="openResourceGrants"')) {
  failures.push('project detail should offer SDK grants only when a code-defined Agent needs them')
}
const projectNavigation = readFileSync(resolve(root, 'src/views/registry/composables/useRegistryProjectDetailNavigation.ts'), 'utf8')
const capabilityChangesDrawer = readFileSync(resolve(root, 'src/views/capability/components/CapabilityChangesDrawer.vue'), 'utf8')
const capabilityReviewPanel = readFileSync(resolve(root, 'src/views/registry/components/CapabilityReviewPanel.vue'), 'utf8')
if (projectDetail.includes('<ProjectSourceChanges')
  || existsSync(resolve(root, 'src/views/registry/components/ProjectSourceChanges.vue'))
  || !capabilityToolbar.includes('<CapabilityChangesDrawer')
  || !capabilityChangesDrawer.includes('<CapabilityReviewPanel')) {
  failures.push('project capability workspace must own CapabilityChangesDrawer without a duplicate ProjectSourceChanges panel')
}
for (const [file, content] of [
  ['sidebarMenu', sidebar],
  ['useRegistryProjectWorkbench', projectWorkbench],
  ['RegistryProjectDetail', projectDetail],
  ['useRegistryProjectDetailNavigation', projectNavigation],
  ['ResourceCapabilityToolbar', capabilityToolbar],
  ['CapabilityChangesDrawer', capabilityChangesDrawer],
]) {
  if (/RegistrySyncDiagnostics|sync-diagnostics|openDiagnostics|canDiagnose|同步诊断|同步与诊断/.test(content)) {
    failures.push(`${file} must not expose the retired project sync diagnostics action`)
  }
}
const methodDetail = readFileSync(resolve(root, 'src/views/capability/components/BusinessMethodDetailDialog.vue'), 'utf8')
if (!methodDetail.includes('@/api/businessMethod') || !methodDetail.includes('BusinessMethodInfo')
  || methodDetail.includes("from '@/api/tool'") || methodDetail.includes('ToolInfo') || methodDetail.includes('route.name')) {
  failures.push('BusinessMethodDetailDialog must consume the business-method owner without a generic catalog mode')
}
if (
  !capabilityReviewPanel.includes('待处理')
  || !capabilityReviewPanel.includes('处理记录')
  || !capabilityReviewPanel.includes('部分引用证据暂未确认，不能据此判断没有影响')
  || !capabilityReviewPanel.includes("impact.value.runtimeEvidence === 'COMPLETE' && impact.value.publicationEvidence === 'COMPLETE'")
) {
  failures.push('source changes must expose pending/processed decisions and require complete runtime/publication evidence')
}

if (failures.length > 0) {
  console.error(failures.join('\n'))
  process.exit(1)
}

console.log('Project center labels are aligned.')
