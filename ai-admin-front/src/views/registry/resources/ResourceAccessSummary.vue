<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import { Key, Search } from '@element-plus/icons-vue'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { getInternalTools, type BusinessResource, type ResourceWorkspace, type StageFilter } from '@/api/projectBusinessResources'
import { listCapabilityChanges } from '@/api/registry'
import type { PendingMethodChange } from '@/types/registry'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassPagination, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { methodChangeLabel, pendingMethodsFor } from './methodChanges'
import { isCurrentResource, moduleLabels, projectError, resourceId, UNASSIGNED } from './resourceModel'
import { accessLabels, projectAccess, releaseIndex, type AccessGroup, type ReleaseSnapshot } from './resourceAccess'
import { impactOf } from '../components/useCapabilityReviewBatch'

const props = defineProps<{ workspace: ResourceWorkspace; rows: BusinessResource[]; scope: string; revision: number }>()
const emit = defineEmits<{
  stage: [stage: Exclude<StageFilter, ''>]
  sync: [payload: { release?: ReleaseSnapshot; pendingMethods: PendingMethodChange[] }]
}>()
const route = useRoute()
const router = useRouter()
const allowed = (permission: string) => !!platformSessionId.value && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, permission, 'PROJECT', null, props.workspace.projectCode)
const canRead = computed(() => allowed(PLATFORM_PERMISSION_READ))
const canWrite = computed(() => canRead.value && allowed(PLATFORM_PERMISSION_WRITE))
const accessAction = computed(() => canWrite.value ? '配置开放' : '查看项目授权')
const release = shallowRef<ReleaseSnapshot>()
const pending = shallowRef<{ count: number; list: PendingMethodChange[]; methods: Map<string, PendingMethodChange> }>()
const error = ref('')
const reviewError = ref('')
const reload = ref(0)
const visible = ref(false)
const query = ref('')
const filter = ref<AccessGroup | ''>('')
const page = ref(1)
const pageSize = ref(20)
const labels = computed(() => moduleLabels(props.workspace))
const moduleName = (key?: string | null) => key && key !== UNASSIGNED ? labels.value.get(key) || key : '未归类'
const hasMethods = computed(() => props.workspace.projectKind !== 'SCAN'
  || props.workspace.resources.some(row => row.subjectType === 'BUSINESS_METHOD'))

function notifySync() {
  emit('sync', { release: release.value, pendingMethods: pending.value?.list ?? [] })
}

watch([() => props.workspace.projectId, () => props.workspace.projectCode, () => props.revision, platformSessionId, reload],
  (_, __, cleanup) => {
    let active = true
    cleanup(() => { active = false })
    const { workspace } = props
    visible.value = false
    release.value = pending.value = undefined
    error.value = reviewError.value = ''
    void getInternalTools(workspace.projectCode).then(({ data }) => {
      if (!active) return
      release.value = releaseIndex(workspace, data)
      notifySync()
    }).catch(cause => {
      if (active) error.value = projectError(cause, '无法核对项目授权。')
    })
    if (hasMethods.value) void listCapabilityChanges(workspace.projectCode, {
      state: 'PENDING', current: 1, size: 0, includePending: true,
    }).then(({ data }) => {
      if (!active) return
      if (!Number.isSafeInteger(data.pending) || data.pending < 0) throw new Error('Invalid pending count')
      const list = pendingMethodsFor(workspace.projectCode, data)
      pending.value = { count: data.pending, list, methods: new Map(list.map(item => [item.qualifiedName, item])) }
      notifySync()
    }).catch(cause => {
      if (active) reviewError.value = projectError(cause, '无法核对待确认变更。')
    })
  }, { immediate: true })

const capabilityRows = computed(() => props.rows.filter(row => row.subjectType !== 'PAGE' && isCurrentResource(row)))
const proposals = computed(() => {
  if (props.scope || !pending.value?.list.length) return []
  const existing = new Set(capabilityRows.value.filter(row => row.subjectType === 'BUSINESS_METHOD').map(row => row.qualifiedName))
  return pending.value.list.filter(item => item.changeType === 'ADDED' && !existing.has(item.qualifiedName))
})

type DetailEntry = {
  id: string
  row?: BusinessResource
  proposal?: PendingMethodChange
  group: AccessGroup
  label: string
  reason: string
  change?: PendingMethodChange
}

const entries = computed<DetailEntry[]>(() => {
  const access = release.value
  if (!access) return []
  const added: DetailEntry[] = proposals.value.map(proposal => ({
    id: 'proposal:' + proposal.id,
    proposal,
    group: 'pending',
    label: '新增待确认',
    reason: 'SDK 上报的新增业务方法，接纳后进入项目目录。',
    change: proposal,
  }))
  const existing: DetailEntry[] = capabilityRows.value.map(row => {
    const change = row.subjectType === 'BUSINESS_METHOD' ? pending.value?.methods.get(row.qualifiedName) : undefined
    return {
      id: resourceId(row),
      row,
      ...projectAccess(row, access, change),
      change,
    }
  })
  return [...added, ...existing]
})

const counts = computed(() => {
  const result: Record<AccessGroup, number> = { pending: 0, closed: 0, open: 0, restricted: 0 }
  for (const item of entries.value) result[item.group]++
  return result
})
const groups = computed<AccessGroup[]>(() => counts.value.restricted
  ? ['pending', 'closed', 'open', 'restricted'] : ['pending', 'closed', 'open'])
const matches = computed(() => {
  const term = query.value.trim().toLowerCase()
  return entries.value.filter(({ group, row, proposal, label, reason }) => (!filter.value || group === filter.value)
    && (!term || [
      row?.qualifiedName ?? proposal?.qualifiedName,
      row?.title ?? proposal?.title ?? proposal?.name,
      row?.methodDescription,
      row ? moduleName(row.primaryModuleKey) : '待接纳',
      accessLabels[group],
      label,
      reason,
    ].some(value => value?.toLowerCase().includes(term))))
})
const current = computed(() => matches.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch([filter, query, pageSize], () => { page.value = 1 })
watch(() => props.scope, () => { visible.value = false })

// Pending summaries deliberately omit contract bodies. Read one selected change,
// and never retain another project's candidate or render it as the accepted version.
const expanded = ref<PendingMethodChange>()
const note = ref('')
const noteError = ref('')
const reading = ref(false)
const retryNote = ref(0)
watch([visible, pending, page, pageSize, filter, query], () => { expanded.value = undefined })
watch([expanded, retryNote, () => props.workspace.projectCode, platformSessionId], async (_, __, cleanup) => {
  let active = true
  cleanup(() => { active = false })
  note.value = noteError.value = ''
  reading.value = false
  const item = expanded.value
  const code = props.workspace.projectCode
  if (!item || !visible.value || pending.value?.methods.get(item.qualifiedName)?.id !== item.id) return
  reading.value = true
  try {
    const { data } = await listCapabilityChanges(code, { state: 'PENDING', qualifiedName: item.qualifiedName, current: 1, size: 1 })
    if (!active) return
    const row = data.records?.[0]
    if (data.total !== 1 || data.records.length !== 1 || row?.projectCode !== code || row.id !== item.id
      || row.qualifiedName !== item.qualifiedName || row.changeType !== item.changeType || row.reviewStatus !== 'PENDING') {
      noteError.value = '待确认记录发生变化，请刷新目录后重新核对。'
      return
    }
    const impact = impactOf(row)
    if (impact.currentCandidate !== true) {
      noteError.value = '未能确认当前候选，请在变更列表核对最新记录。'
      return
    }
    const description = impact.candidate?.description
    note.value = typeof description === 'string' && description.trim() ? description.trim() : '本次上报没有可显示的说明。'
  } catch (cause) {
    if (active) noteError.value = projectError(cause, '无法读取待确认说明。')
  } finally {
    if (active) reading.value = false
  }
})
function show(group: AccessGroup | '' = '') {
  filter.value = group
  query.value = ''
  page.value = 1
  visible.value = true
}
function selectGroup(group: AccessGroup) {
  if (group === 'restricted') {
    show('restricted')
    return
  }
  emit('stage', group)
}
function openCapabilities(target: LocationQueryRaw, projectWide = false) {
  visible.value = false
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: props.workspace.projectCode },
    query: { tab: 'capabilities', ...target, projectId: String(props.workspace.projectId),
      moduleKey: projectWide ? undefined : props.scope || undefined,
      mobile: route.query.mobile === '1' ? '1' : undefined } })
}
function openTool(tool: 'internal-tools' | 'changes', changeMethod?: string) {
  openCapabilities({ tool, changeMethod }, tool === 'changes')
}
function openDetail(row: BusinessResource) {
  openCapabilities(row.subjectType === 'HTTP_API' ? { apiDetail: String(row.subjectId) }
    : { methodDetail: row.qualifiedName, methodAssetId: String(row.subjectId) })
}
</script>

<template>
  <section class="access-summary">
    <header>
      <h2><el-icon><Key /></el-icon>项目资源开放概览</h2>
      <div class="header-links">
        <LiquidGlassButton v-if="release && entries.length" link type="primary" @click="show()">核对明细</LiquidGlassButton>
      </div>
    </header>
    <LiquidGlassNotice v-if="error" type="warning" :title="error">
      <template #actions><LiquidGlassButton @click="reload++">重试授权</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <el-skeleton v-else-if="!release" :rows="2" animated />
    <template v-else>
      <div v-if="entries.length" class="access-totals" :class="{ 'has-restricted': counts.restricted }">
        <button v-for="group in groups" :key="group" type="button" :data-access="group" @click="selectGroup(group)">
          <b>{{ counts[group] }}</b>{{ accessLabels[group] }}
        </button>
      </div>
      <p v-else>当前范围暂无业务能力。</p>
      <div v-if="canRead || pending?.count || reviewError" class="review access-configure">
        <LiquidGlassButton v-if="canRead" link type="primary" @click="openTool('internal-tools')">{{ accessAction }}</LiquidGlassButton>
        <LiquidGlassButton v-if="pending?.count" link type="warning" @click="openTool('changes')">
          待确认变更 ({{ pending.count }})
        </LiquidGlassButton>
        <template v-if="reviewError">
          <span role="alert" class="review-error">{{ reviewError }}</span>
          <LiquidGlassButton link @click="reload++">重试变更</LiquidGlassButton>
        </template>
      </div>
    </template>
    <AppDrawer v-model="visible" title="项目资源开放明细" size="min(700px, 96vw)" destroy-on-close>
      <div class="access-list">
        <p>{{ scope ? moduleName(scope) : '全部模块' }} · 共 {{ matches.length }} 项业务能力</p>
        <div class="access-filters">
          <LiquidGlassInput v-model="query" clearable :prefix-icon="Search" aria-label="搜索开放明细" placeholder="搜索名称、标识、模块或说明" />
          <LiquidGlassSelect v-model="filter" clearable aria-label="资源开放状态" placeholder="全部状态">
            <el-option v-for="group in groups" :key="group" :label="accessLabels[group]" :value="group" />
          </LiquidGlassSelect>
        </div>
        <div :key="JSON.stringify([page, pageSize, query, filter])" class="access-rows">
          <article v-for="{ id, row, proposal, group, label, reason, change } in current" :key="id">
            <header>
              <strong>{{ row?.title || proposal?.title || proposal?.name || row?.qualifiedName || proposal?.qualifiedName }}</strong>
              <el-tag :type="group === 'open' ? 'primary' : group === 'closed' ? 'info' : 'warning'">
                {{ group === 'pending' && label !== accessLabels.pending ? `${accessLabels[group]} · ${label}` : accessLabels[group] }}
              </el-tag>
              <LiquidGlassButton v-if="row" link type="primary"
                :aria-label="'查看能力详情 · ' + (row.title || row.qualifiedName)"
                @click="openDetail(row)">查看能力详情</LiquidGlassButton>
              <LiquidGlassButton v-else-if="proposal" link type="warning"
                @click="openTool('changes', proposal.qualifiedName)">核对新增</LiquidGlassButton>
            </header>
            <small>{{ row ? moduleName(row.primaryModuleKey) : '尚未入目录' }} · {{ row?.qualifiedName ?? proposal?.qualifiedName }}</small>
            <p>{{ reason }}</p>
            <p v-if="row?.methodDescription"><strong>{{ change ? '已接纳版本说明' : '来源说明' }}</strong>　{{ row.methodDescription }}</p>
            <div v-if="change && row" class="review">
              <LiquidGlassButton v-if="change.changeType !== 'DELETED'" link type="primary"
                :aria-expanded="expanded?.id === change.id" @click="expanded = expanded?.id === change.id ? undefined : change">
                {{ expanded?.id === change.id ? '收起待确认说明' : '查看待确认说明' }}
              </LiquidGlassButton>
              <LiquidGlassButton link type="warning" @click="openTool('changes', row.qualifiedName)">
                {{ methodChangeLabel(change) }} · 核对变更
              </LiquidGlassButton>
            </div>
            <template v-if="change && expanded?.id === change.id">
              <p v-if="reading" role="status">正在读取待确认说明…</p>
              <p v-else-if="noteError" role="alert">{{ noteError }} <LiquidGlassButton link @click="retryNote++">重试读取</LiquidGlassButton></p>
              <p v-else role="status"><strong>本次上报说明（待确认，未生效）</strong>　{{ note }}</p>
            </template>
          </article>
          <p v-if="!matches.length">没有符合条件的能力。</p>
        </div>
        <LiquidGlassPagination v-if="matches.length > 5" v-model:current-page="page" v-model:page-size="pageSize" :total="matches.length" />
      </div>
      <template #footer>
        <LiquidGlassButton @click="visible = false">关闭</LiquidGlassButton>
        <LiquidGlassButton v-if="pending?.count" @click="openTool('changes')">待确认变更 ({{ pending.count }})</LiquidGlassButton>
        <LiquidGlassButton v-if="canRead && filter !== 'restricted'" type="primary" @click="openTool('internal-tools')">{{ accessAction }}</LiquidGlassButton>
      </template>
    </AppDrawer>
  </section>
</template>

<style scoped>
header, h2, .header-links, .review { display: flex; gap: 8px; justify-content: space-between; align-items: center; flex-wrap: wrap; }
.access-configure { justify-content: flex-start; gap: 8px 16px; }
h2 { margin: 0; font-size: 16px; color: var(--text-primary); }
.access-summary, .access-list { display: grid; gap: 12px; overflow-wrap: anywhere; }
.access-summary { container-type: inline-size; }
.access-totals { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px; }
.access-totals.has-restricted { grid-template-columns: repeat(4, minmax(0, 1fr)); }
[data-access] { border: 0; background: transparent; color: inherit; cursor: pointer; text-align: start; font: inherit; font-size: 13px; padding: 6px; border-radius: var(--radius-md); }
[data-access]:hover { background: var(--surface-hover); }
@container (max-width: 360px) { .access-totals b { font-size: 24px; } }
@container (max-width: 305px) {
  .access-totals.has-restricted { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
b { display: block; line-height: 36px; margin-bottom: 4px; font-size: 28px; font-variant-numeric: tabular-nums; }
.el-icon, [data-access="open"] b { color: var(--brand-on-surface); }
[data-access="pending"] b { color: var(--status-warning); }
[data-access="restricted"] b { color: var(--text-muted); }
p, small, .review-error { margin: 0; font-size: 13px; line-height: 1.6; color: var(--text-secondary); }
.review-error { color: var(--status-warning); }
.access-list { height: 100%; min-height: 0; grid-template-rows: auto auto minmax(110px, 1fr) auto; grid-template-columns: minmax(0, 1fr); }
.access-rows { overflow: auto; }
article { display: grid; gap: 6px; border-top: 1px solid var(--border-divider); padding-block: 10px; }
article header strong { flex: 1; }
.access-filters { display: grid; gap: 8px; grid-template-columns: minmax(0, 1fr) 136px; }
@media (max-width: 540px) { .access-filters { grid-template-columns: minmax(0, 1fr); } }
</style>
