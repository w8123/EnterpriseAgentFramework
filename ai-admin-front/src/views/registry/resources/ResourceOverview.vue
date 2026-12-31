<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Bell, Connection, Grid } from '@element-plus/icons-vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import type { BusinessResource, ResourceWorkspace, StageFilter } from '@/api/projectBusinessResources'
import type { ProjectSemantics } from '@/api/projectSemantics'
import type { PendingMethodChange } from '@/types/registry'
import type { ProjectPage } from '@/types/pageWorkbench'
import { inModule, isCurrentResource, moduleLabels, resourceId, resourceTypes, UNASSIGNED, type ResourceTab } from './resourceModel'
import {
  accessLabels,
  capabilityStage,
  displayItemStage,
  resourceStage,
  stageFilterLabels,
  type AccessGroup,
  type ReleaseSnapshot,
} from './resourceAccess'
import { inventoryScope } from './displayInventory'
import ResourceAccessSummary from './ResourceAccessSummary.vue'
import DisplayCoverage from './DisplayCoverage.vue'

const props = defineProps<{
  workspace: ResourceWorkspace
  rows: BusinessResource[]
  scope: string
  stage?: StageFilter
  revision: number
  pages?: Map<number, ProjectPage>
}>()
const emit = defineEmits<{
  select: [key: string, tab?: ResourceTab, stage?: StageFilter]
  stage: [stage: StageFilter]
  handoff: [objective: string]
  syncAccess: [payload: { release?: ReleaseSnapshot; pendingMethods: PendingMethodChange[] }]
  syncSemantics: [semantics: ProjectSemantics | undefined]
}>()

const route = useRoute()
const router = useRouter()
const viewport = ref<HTMLElement>()
const liveRelease = shallowRef<ReleaseSnapshot>()
const livePending = shallowRef<PendingMethodChange[]>([])
const liveSemantics = shallowRef<ProjectSemantics>()

watch([() => props.workspace.projectId, () => props.workspace.projectCode], () => {
  liveRelease.value = undefined
  livePending.value = []
  liveSemantics.value = undefined
})
watch([() => props.workspace.projectId, () => props.workspace.projectCode, () => props.scope, () => props.stage], () => {
  if (viewport.value) viewport.value.scrollTop = 0
})

function onAccessSync(payload: { release?: ReleaseSnapshot; pendingMethods: PendingMethodChange[] }) {
  liveRelease.value = payload.release
  livePending.value = payload.pendingMethods
  emit('syncAccess', payload)
}
function onSemanticsSync(semantics: ProjectSemantics | undefined) {
  liveSemantics.value = semantics
  emit('syncSemantics', semantics)
}

const canRead = computed(() => !!platformSessionId.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_READ, 'PROJECT', null, props.workspace.projectCode))
const canWrite = computed(() => canRead.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, props.workspace.projectCode))

const pendingMap = computed(() => new Map(livePending.value.map(item => [item.qualifiedName, item])))
const live = computed(() => props.rows.filter(isCurrentResource))
const labels = computed(() => moduleLabels(props.workspace))
const moduleName = (key?: string | null) => key && key !== UNASSIGNED ? labels.value.get(key) || key : '未归类'

const stageOf = (row: BusinessResource) => resourceStage(row, {
  pages: props.pages,
  release: liveRelease.value,
  releaseSummary: props.workspace.release,
  changes: pendingMap.value,
})

const proposals = computed(() => {
  if (props.scope || !livePending.value.length) return []
  const existing = new Set(live.value.filter(row => row.subjectType === 'BUSINESS_METHOD').map(row => row.qualifiedName))
  return livePending.value.filter(item => item.changeType === 'ADDED' && !existing.has(item.qualifiedName))
})

const stats = computed(() => {
  type Bucket = {
    pages: number
    actions: number
    methods: number
    apis: number
    pending: number
    closed: number
    open: number
    restricted: number
    references: number
  }
  const blank = (): Bucket => ({
    pages: 0, actions: 0, methods: 0, apis: 0,
    pending: 0, closed: 0, open: 0, restricted: 0, references: 0,
  })
  const counts = new Map<string, Bucket>()
  for (const module of props.workspace.modules) {
    if (module.status === 'ACTIVE' && (!props.scope || module.moduleKey === props.scope)) {
      counts.set(module.moduleKey, blank())
    }
  }
  for (const row of live.value) {
    const key = row.primaryModuleKey || UNASSIGNED
    if (inModule(row, props.scope, true)) {
      const count = counts.get(key) || blank()
      if (row.subjectType === 'PAGE') { count.pages++; count.actions += row.actionCount || 0 }
      else if (row.subjectType === 'BUSINESS_METHOD') count.methods++
      else count.apis++
      count[stageOf(row).group]++
      counts.set(key, count)
    }
    for (const refKey of new Set(row.referenceModuleKeys)) {
      if (refKey === key) continue
      const target = counts.get(refKey)
      if (target) target.references++
    }
  }
  return [...counts].map(([key, count]) => ({
    key,
    title: key === UNASSIGNED ? '未归类' : labels.value.get(key) || key,
    ...count,
  }))
})

const unassigned = computed(() => live.value.filter(row => !row.primaryModuleKey).length)
const emptyPages = computed(() => live.value.filter(row => row.subjectType === 'PAGE' && row.actionCount === 0).length)
const visibleTypes = computed(() => new Set(live.value.map(row => row.subjectType)))

const activeStage = computed<Exclude<StageFilter, ''> | ''>(() => props.stage || '')
const activeStageLabel = computed(() => activeStage.value ? stageFilterLabels[activeStage.value] : '')

const domainCounts = computed(() => {
  const cap = { pending: proposals.value.length, closed: 0, open: 0, restricted: 0 }
  const pg = { pending: 0, closed: 0, open: 0, restricted: 0 }
  for (const row of live.value) {
    const group = stageOf(row).group
    if (row.subjectType === 'PAGE') pg[group]++
    else cap[group]++
  }
  const sem = { pending: 0, closed: 0, open: 0 }
  const capStages = new Map<string, AccessGroup>()
  for (const row of props.workspace.resources) {
    if (row.subjectType === 'PAGE' || !isCurrentResource(row)) continue
    capStages.set(row.subjectType + '/' + row.qualifiedName,
      capabilityStage(row, liveRelease.value, props.workspace.release, pendingMap.value.get(row.qualifiedName)).group)
  }
  const rel = liveRelease.value ?? props.workspace.release
  const pagesOpen = Boolean(rel?.enabled && rel?.allowProject && rel?.pagesEnabled)
  for (const item of inventoryScope(liveSemantics.value?.displayItems ?? [], props.scope)) {
    sem[displayItemStage(item, capStages, pagesOpen)]++
  }
  if (!props.scope) {
    sem.pending += (liveSemantics.value?.disputes ?? []).filter(d => d.status === 'OPEN').length
  }
  return { capabilities: cap, pages: pg, semantics: sem }
})

const stageItems = computed(() => {
  const target = activeStage.value
  if (!target) return []
  const result: Array<{
    id: string
    title: string
    code: string
    module: string
    typeLabel: string
    statusText: string
    row?: BusinessResource
    proposal?: PendingMethodChange
  }> = []
  if (target === 'pending') {
    for (const proposal of proposals.value) {
      result.push({
        id: 'proposal:' + proposal.id,
        title: proposal.title || proposal.name,
        code: proposal.qualifiedName,
        module: '尚未入目录',
        typeLabel: '业务方法 · SDK',
        statusText: '新增待确认',
        proposal,
      })
    }
  }
  for (const row of live.value) {
    const st = stageOf(row)
    if (st.group !== target) continue
    result.push({
      id: resourceId(row),
      title: row.title || row.qualifiedName,
      code: row.qualifiedName,
      module: moduleName(row.primaryModuleKey),
      typeLabel: resourceTypes[row.subjectType],
      statusText: st.group === 'pending' && st.label !== accessLabels.pending ? st.label : accessLabels[st.group],
      row,
    })
  }
  return result.slice(0, 20)
})

function openCapabilitiesTool(tool: 'internal-tools' | 'changes', changeMethod?: string) {
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: props.workspace.projectCode },
    query: {
      tab: 'capabilities',
      tool,
      changeMethod,
      projectId: String(props.workspace.projectId),
      moduleKey: tool === 'changes' ? undefined : props.scope || undefined,
      stage: activeStage.value || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined,
    },
  })
}

function inspectItem(item: (typeof stageItems.value)[number]) {
  if (item.proposal) {
    openCapabilitiesTool('changes', item.proposal.qualifiedName)
    return
  }
  const row = item.row
  if (!row) return
  if (row.subjectType === 'PAGE') {
    void router.push({
      name: 'ProjectBusinessResources',
      params: { projectCode: props.workspace.projectCode },
      query: {
        tab: 'pages',
        pageKey: row.qualifiedName,
        pageId: String(row.subjectId),
        moduleKey: props.scope || undefined,
        stage: activeStage.value || undefined,
        mobile: route.query.mobile === '1' ? '1' : undefined,
      },
    })
    return
  }
  void router.push({
    name: 'ProjectBusinessResources',
    params: { projectCode: props.workspace.projectCode },
    query: {
      tab: 'capabilities',
      projectId: String(props.workspace.projectId),
      moduleKey: props.scope || undefined,
      stage: activeStage.value || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined,
      ...(row.subjectType === 'HTTP_API'
        ? { apiDetail: String(row.subjectId) }
        : { methodDetail: row.qualifiedName, methodAssetId: String(row.subjectId) }),
    },
  })
}

function defaultTabFor(item: { pages: number; methods: number; apis: number }): ResourceTab {
  return item.pages && !item.methods && !item.apis ? 'pages' : 'capabilities'
}
</script>

<template>
  <section ref="viewport" class="overview" aria-label="业务资源概览">
    <div v-show="!activeStage" class="overview-grid">
      <LiquidGlassCard source="wallpaper">
        <ResourceAccessSummary :workspace="workspace" :rows="live" :scope="scope" :revision="revision"
          @stage="emit('stage', $event)" @sync="onAccessSync" />
      </LiquidGlassCard>
      <LiquidGlassCard source="wallpaper">
        <DisplayCoverage :workspace="workspace" :project-code="workspace.projectCode" :project-id="workspace.projectId"
          :scope="scope" :release="liveRelease" :pending-changes="pendingMap"
          :modules="workspace.modules.filter(m => m.status === 'ACTIVE')" :revision="revision"
          @handoff="emit('handoff', $event)" @sync="onSemanticsSync" />
      </LiquidGlassCard>

      <LiquidGlassCard source="wallpaper" class="modules">
        <header><h2><el-icon><Grid /></el-icon>各模块接入与开放情况</h2><p>按主归属统计，跨模块引用单列</p></header>
        <div v-if="unassigned || emptyPages" class="attention">
          <strong><el-icon><Bell /></el-icon>需要关注</strong>
          <LiquidGlassButton v-if="unassigned" link type="primary"
            @click="emit('select', UNASSIGNED, live.some(r => !r.primaryModuleKey && r.subjectType === 'PAGE') ? 'pages' : 'capabilities')">
            {{ unassigned }} 项资源尚无主归属 · 去归类
          </LiquidGlassButton>
          <LiquidGlassButton v-if="emptyPages" link type="primary" @click="emit('select', scope, 'pages')">
            {{ emptyPages }} 个页面尚无动作 · 查看页面
          </LiquidGlassButton>
        </div>
        <div v-if="stats.length" class="scroll">
          <table>
            <thead><tr>
              <th>业务模块</th>
              <template v-if="visibleTypes.has('PAGE')"><th>页面</th><th>动作</th></template>
              <th v-if="visibleTypes.has('BUSINESS_METHOD')">业务方法</th>
              <th v-if="visibleTypes.has('HTTP_API')">HTTP API</th>
              <th>待处理</th>
              <th>未开放</th>
              <th>已开放</th>
              <th>跨模块引用</th>
              <th>操作</th>
            </tr></thead>
            <tbody>
              <tr v-for="item in stats" :key="item.key">
                <td><strong>{{ item.title }}</strong></td>
                <template v-if="visibleTypes.has('PAGE')"><td>{{ item.pages }}</td><td>{{ item.actions }}</td></template>
                <td v-if="visibleTypes.has('BUSINESS_METHOD')">{{ item.methods }}</td>
                <td v-if="visibleTypes.has('HTTP_API')">{{ item.apis }}</td>
                <td>
                  <button v-if="item.pending" type="button" class="stage-cell is-pending"
                    @click="emit('select', item.key, defaultTabFor(item), 'pending')">{{ item.pending }}</button>
                  <span v-else class="muted-zero">0</span>
                </td>
                <td>
                  <button v-if="item.closed" type="button" class="stage-cell"
                    @click="emit('select', item.key, defaultTabFor(item), 'closed')">{{ item.closed }}</button>
                  <span v-else class="muted-zero">0</span>
                </td>
                <td>
                  <button v-if="item.open" type="button" class="stage-cell is-open"
                    @click="emit('select', item.key, defaultTabFor(item), 'open')">{{ item.open }}</button>
                  <span v-else class="muted-zero">0</span>
                </td>
                <td>{{ item.references }}</td>
                <td><LiquidGlassButton link type="primary" @click="emit('select', item.key, defaultTabFor(item))">查看资源</LiquidGlassButton></td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else>暂无资源。可以新建业务模块，或在页面管理、业务能力中添加资源。</p>
      </LiquidGlassCard>
    </div>

    <div v-if="activeStage" class="stage-overview">
      <LiquidGlassCard source="wallpaper" class="stage-strip">
        <div class="stage-strip__summary">
          <span class="stage-dot" :data-stage="activeStage" aria-hidden="true" />
          <span v-if="activeStage === 'pending'">
            当前范围 {{ domainCounts.capabilities.pending + domainCounts.pages.pending }} 项资源待接纳契约、核实来源或完成审核
          </span>
          <span v-else-if="activeStage === 'closed'">
            当前范围 {{ domainCounts.capabilities.closed + domainCounts.pages.closed }} 项资源已核验就绪，尚未列入项目开放范围
          </span>
          <span v-else>
            当前范围 {{ domainCounts.capabilities.open + domainCounts.pages.open }} 项资源已开放
          </span>
        </div>
        <div class="stage-strip__actions">
          <LiquidGlassButton v-if="activeStage === 'pending' && livePending.length" size="small" type="primary"
            @click="openCapabilitiesTool('changes')">待确认变更 ({{ livePending.length }})</LiquidGlassButton>
          <LiquidGlassButton v-else-if="canRead && (activeStage === 'closed' || activeStage === 'open')" size="small" type="primary"
            @click="openCapabilitiesTool('internal-tools')">{{ canWrite ? '配置开放' : '查看项目授权' }}</LiquidGlassButton>
          <LiquidGlassButton link @click="emit('stage', '')">查看全部</LiquidGlassButton>
        </div>
      </LiquidGlassCard>

      <div class="stage-domains">
        <LiquidGlassCard source="wallpaper" class="domain-card">
          <button type="button" class="domain-trigger" @click="emit('select', scope, 'capabilities', activeStage)">
            <span>业务能力 · {{ activeStageLabel }}</span>
            <b :data-stage="activeStage">{{ domainCounts.capabilities[activeStage] }}</b>
          </button>
        </LiquidGlassCard>
        <LiquidGlassCard source="wallpaper" class="domain-card">
          <button type="button" class="domain-trigger" @click="emit('select', scope, 'pages', activeStage)">
            <span>页面与动作 · {{ activeStageLabel }}</span>
            <b :data-stage="activeStage">{{ domainCounts.pages[activeStage] }}</b>
          </button>
        </LiquidGlassCard>
        <LiquidGlassCard source="wallpaper" class="domain-card">
          <button type="button" class="domain-trigger" @click="emit('select', scope, 'graph', activeStage)">
            <span>数据项与语义 · {{ activeStageLabel }}</span>
            <b :data-stage="activeStage">{{ domainCounts.semantics[activeStage] }}</b>
          </button>
        </LiquidGlassCard>
      </div>

      <LiquidGlassCard source="wallpaper" class="modules">
        <header>
          <h2><el-icon><Connection /></el-icon>{{ activeStageLabel }}资源清单</h2>
          <LiquidGlassButton link type="primary" @click="emit('select', scope, 'capabilities', activeStage)">打开完整目录</LiquidGlassButton>
        </header>
        <div v-if="stageItems.length" class="scroll">
          <table>
            <thead>
              <tr><th>资源名称</th><th>业务模块</th><th>类型</th><th>当前状态</th><th>操作</th></tr>
            </thead>
            <tbody>
              <tr v-for="item in stageItems" :key="item.id">
                <td>
                  <strong>{{ item.title }}</strong>
                  <small class="code-sub">{{ item.code }}</small>
                </td>
                <td>{{ item.module }}</td>
                <td>{{ item.typeLabel }}</td>
                <td><span class="status-pill" :data-stage="activeStage">{{ item.statusText }}</span></td>
                <td>
                  <LiquidGlassButton link type="primary" @click="inspectItem(item)">
                    {{ item.proposal ? '核对新增' : '查看详情' }}
                  </LiquidGlassButton>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else>当前范围暂无{{ activeStageLabel }}资源。</p>
      </LiquidGlassCard>
    </div>
  </section>
</template>

<style scoped>
.overview { flex: 1; min-width: 0; min-height: 0; overflow: auto; container-type: inline-size; overscroll-behavior: contain; }
.overview-grid { display: grid; min-height: 100%; grid-template-columns: repeat(2, minmax(0, 1fr)); grid-template-rows: auto 1fr; gap: var(--layout-page-gap); }
.stage-overview { display: flex; flex-direction: column; min-height: 100%; gap: var(--layout-page-gap); }
.stage-strip, .stage-strip__summary, .stage-strip__actions { display: flex; align-items: center; gap: var(--layout-control-gap); flex-wrap: wrap; }
.stage-strip { justify-content: space-between; }
.stage-strip__summary { font-size: 13px; font-weight: 550; color: var(--text-primary); }
.stage-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--text-secondary); flex-shrink: 0; }
.stage-dot[data-stage="pending"] { background: var(--status-warning); }
.stage-dot[data-stage="open"] { background: var(--brand-on-surface); }
.stage-domains { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: var(--layout-page-gap); }
.domain-card { padding: 0; }
.domain-trigger {
  width: 100%; border: 0; background: transparent; padding: var(--layout-panel-padding); text-align: start;
  cursor: pointer; font: inherit; color: var(--text-secondary); font-size: 13px; border-radius: inherit;
}
.domain-trigger:hover { background: var(--surface-hover); }
.domain-trigger b { display: block; margin-top: 4px; font-size: 26px; line-height: 1.3; color: var(--text-primary); font-variant-numeric: tabular-nums; }
.domain-trigger b[data-stage="pending"] { color: var(--status-warning); }
.domain-trigger b[data-stage="open"] { color: var(--brand-on-surface); }
header, h2, .attention, .attention strong { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
header { justify-content: space-between; margin-bottom: 14px; }
h2 { margin: 0; font-size: 16px; color: var(--text-primary); overflow-wrap: anywhere; }
.el-icon { color: var(--brand-on-surface); }
p { margin: 0; font-size: 13px; line-height: 1.65; color: var(--text-secondary); }
.modules { grid-column: 1 / -1; min-width: 0; flex: 1; }
.attention { gap: 6px 16px; font-size: 13px; margin-bottom: 12px; }
.attention .el-icon { color: var(--status-warning); }
.scroll { overflow-x: auto; }
table { width: 100%; text-align: start; border-collapse: collapse; font-size: 13px; font-variant-numeric: tabular-nums; }
th { text-align: start; font-size: 12px; color: var(--text-secondary); background: var(--surface-reading-sticky); }
td, th { padding: 11px; border-bottom: 1px solid var(--border-divider); }
td:first-child { max-width: 240px; overflow-wrap: anywhere; }
td:last-child, th:last-child { text-align: right; }
.stage-cell {
  border: 0; background: transparent; padding: 2px 6px; margin-inline: -6px; border-radius: var(--radius-sm);
  font: inherit; font-weight: 600; color: var(--text-primary); cursor: pointer;
}
.stage-cell:hover { background: var(--surface-hover); text-decoration: underline; }
.stage-cell.is-pending { color: var(--status-warning); }
.stage-cell.is-open { color: var(--brand-on-surface); }
.muted-zero { color: var(--text-muted); }
.code-sub { display: block; font-size: 12px; color: var(--text-muted); }
.status-pill { font-size: 12px; font-weight: 600; color: var(--text-secondary); }
.status-pill[data-stage="pending"] { color: var(--status-warning); }
.status-pill[data-stage="open"] { color: var(--brand-on-surface); }
@container (max-width: 790px) {
  .overview-grid { grid-template-columns: minmax(0, 1fr); grid-template-rows: auto auto 1fr; }
  .stage-domains { grid-template-columns: minmax(0, 1fr); }
}
@container (max-width: 460px) {
  td, th { padding: 9px 4px; }
  td:first-child { width: 28%; }
}
</style>
