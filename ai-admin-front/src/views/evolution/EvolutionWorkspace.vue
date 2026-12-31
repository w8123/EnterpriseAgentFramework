<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { LiquidGlassButton, LiquidGlassEmptyState, LiquidGlassInput, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { listSopExperiences, type EvolutionOverview, type SopExperience, type CrystallizeResult } from '@/api/flowEvolution'
import { PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_AGENT_EVALUATE, PLATFORM_PERMISSION_WORKFLOW_READ } from '@/auth/platformAccess'
import { buildWorkItems, groups, type Group, type WorkItem } from './evolutionModel'
import { reviewError, scopeKey, type CanAccess } from './sopReview'
import SopEvolutionPanel from './SopEvolutionPanel.vue'
import EvolutionHotspotReview from './EvolutionHotspotReview.vue'
import EvaluationReceipt from './EvaluationReceipt.vue'

const props = defineProps<{
  overview: EvolutionOverview
  days: number
  projectCode: string
  agentId: string
  canAccess: CanAccess
}>()
defineEmits<{ refresh: []; expand: []; allProjects: [] }>()
const route = useRoute()
const perPage = 6
const group = defineModel<Group>('group', { required: true })
const keyword = defineModel<string>('keyword', { required: true })
const page = ref(1)
const selectedId = ref('')
const records = ref<SopExperience[]>([])
const saved = ref(new Map<string, CrystallizeResult>())
const revised = ref(new Map<string, { revision: string; evidenceId: string }>())
const loading = ref(false)
const error = ref('')
const lifetime = new AbortController()
const inScope = (row: { projectCode: string; agentId: string }) => !!row.projectCode &&
  (!props.projectCode || row.projectCode === props.projectCode) && (!props.agentId || row.agentId === props.agentId)
  && props.canAccess(PLATFORM_PERMISSION_AGENT_READ, row.projectCode)

async function loadRecords() {
  if (loading.value || (props.projectCode && !props.canAccess(PLATFORM_PERMISSION_AGENT_READ, props.projectCode))) return
  loading.value = true
  error.value = ''
  try {
    const { data } = await listSopExperiences(props.projectCode || undefined, lifetime.signal)
    if (!lifetime.signal.aborted) records.value = data.items.filter(inScope)
  } catch (cause) {
    if (!lifetime.signal.aborted) error.value = reviewError(cause)
  } finally {
    if (!lifetime.signal.aborted) loading.value = false
  }
}
function changed(value: SopExperience) {
  if (inScope(value)) records.value = [value, ...records.value.filter(row => scopeKey(row) !== scopeKey(value))]
}
function drafted(id: string, draft: CrystallizeResult) {
  saved.value.set(id, draft)
}
const items = computed(() => buildWorkItems({
  ...props.overview,
  hotspots: props.overview.hotspots.filter(inScope).map(item => {
    const draft = saved.value.get(item.id)
    return draft ? { ...item, workflowId: draft.workflowId, workflowStatus: draft.workflowStatus, revision: draft.revision } : item
  }),
  sopSuggestions: props.overview.sopSuggestions.filter(inScope),
}, records.value.filter(inScope)))
const matches = computed(() => {
  const term = keyword.value.trim().toLowerCase()
  return term ? items.value.filter(row => [row.title, row.agentName, row.agentId, row.projectCode, row.caption, row.state,
    row.value.workflowId].some(value => value?.toLowerCase().includes(term))) : items.value
})
const tabs = computed(() => (Object.keys(groups) as Group[]).map(key => ({
  key, label: groups[key], count: key === 'all' ? matches.value.length : matches.value.filter(row => row.category === key).length,
})))
const filtered = computed(() => matches.value.filter(row => group.value === 'all' || row.category === group.value))
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / perPage)))
const rows = computed(() => filtered.value.slice((page.value - 1) * perPage, page.value * perPage))
const selected = computed(() => rows.value.find(row => row.id === selectedId.value) || rows.value[0])
const requested = computed(() => route.query.evolutionSuggestion || route.query.evolutionItem)
// Studio bears the saved draft identity, while the worklist uses a time-window-specific evidence ID.
const studioTarget = computed(() => {
  if (route.query.evolutionFromStudio !== '1' || !requested.value || !route.query.evolutionWorkflow) return
  const candidates = items.value.filter(row => row.kind !== 'experience' &&
    row.projectCode === route.query.evolutionSystem && row.value.workflowId === route.query.evolutionWorkflow)
  return candidates.length === 1 ? candidates[0].id : undefined
})
const returning = computed(() => {
  const row = selected.value
  return row && row.kind !== 'experience' && row.value.workflowId === route.query.evolutionWorkflow &&
    !!route.query.evolutionRevision && !!row.value.workflowId &&
    (row.id === requested.value || row.value.evidenceId === requested.value || row.id === studioTarget.value) &&
    props.canAccess(PLATFORM_PERMISSION_AGENT_EVALUATE, row.projectCode) &&
    props.canAccess(PLATFORM_PERMISSION_WORKFLOW_READ, row.projectCode)
})
const missingTarget = ref(false)
function restoreTarget() {
  const target = requested.value
  missingTarget.value = false
  if (typeof target !== 'string' || !target || group.value !== 'all' || keyword.value) return
  const index = items.value.findIndex(row => (row.id === target || row.id === studioTarget.value ||
    (row.kind !== 'experience' && row.value.evidenceId === target)) &&
    (!route.query.evolutionWorkflow || row.value.workflowId === route.query.evolutionWorkflow) &&
    (!route.query.evolutionNode || (row.kind === 'suggestion' && row.value.nodeId === route.query.evolutionNode)))
  if (index < 0) {
    missingTarget.value = true
    return
  }
  page.value = Math.floor(index / perPage) + 1
  selectedId.value = items.value[index].id
}
function select(row: WorkItem) {
  missingTarget.value = false
  selectedId.value = row.id
}
function changePage(next: number) {
  page.value = next
  selectedId.value = ''
  missingTarget.value = false
}
watch([keyword, group], () => changePage(1))
watch(pages, count => { if (page.value > count) changePage(count) })
watch(requested, restoreTarget, { immediate: true })
onMounted(loadRecords)
onBeforeUnmount(() => lifetime.abort())
</script>

<template>
  <section class="workspace" aria-label="流程改进事项">
    <nav class="groups" aria-label="按事项类型筛选">
      <button v-for="tab in tabs" :key="tab.key" type="button" :aria-pressed="group === tab.key"
        @click="group = tab.key">{{ tab.label }} <span>{{ tab.count }}</span></button>
    </nav>
    <LiquidGlassNotice v-if="error" type="error" title="企业执行经验加载失败" :description="error">
      <template #actions><LiquidGlassButton @click="loadRecords">重试</LiquidGlassButton></template>
    </LiquidGlassNotice>
    <LiquidGlassNotice v-if="missingTarget" type="warning" title="原建议已变化或不在本次取样范围"
      description="请重新选择事项，核对来源、草稿和评测记录。" />
    <div v-if="items.length" class="workspace-grid">
      <section class="queue glass-surface-frost" aria-label="改进事项列表">
        <header><h2>改进事项 · {{ filtered.length }}</h2>
          <LiquidGlassInput v-model="keyword" clearable aria-label="搜索改进事项" placeholder="搜索助手、流程或节点" />
        </header>
        <div class="queue-body">
          <button v-for="row in rows" :key="row.id" type="button" class="entry"
            :aria-pressed="!missingTarget && selected?.id === row.id" @click="select(row)">
            <span class="entry-meta"><span>{{ row.agentName || row.projectCode }}</span>
              <span class="state" :class="row.tone">{{ row.state }}</span></span>
            <strong>{{ row.title }}</strong>
            <small>{{ row.caption }}</small>
          </button>
        </div>
        <footer v-if="pages > 1">
          <LiquidGlassButton size="small" :disabled="page <= 1" @click="changePage(page - 1)">上一页</LiquidGlassButton>
          <span aria-live="polite">{{ page }} / {{ pages }}</span>
          <LiquidGlassButton size="small" :disabled="page >= pages" @click="changePage(page + 1)">下一页</LiquidGlassButton>
        </footer>
      </section>
      <article v-if="selected && !missingTarget" :key="selected.id" class="case glass-surface-frost">
        <header>
          <span>{{ selected.projectCode }}　/　{{ selected.agentName }}　/　{{ groups[selected.category] }}</span>
          <h2>{{ selected.title }}</h2>
        </header>
        <EvaluationReceipt v-if="returning" :key="route.fullPath" :row="selected" :can-access="canAccess"
          @checked="revised.set(selected.id, $event)" />
        <EvolutionHotspotReview v-if="selected.kind === 'hotspot'" :item="selected.value" :days="days"
          :can-access="canAccess" @saved="drafted" @refresh="$emit('refresh')" />
        <SopEvolutionPanel v-else :item="selected.value" :days="days" :can-access="canAccess"
          :records="records" :records-ready="!loading && !error" :saved="revised.get(selected.id)"
          @saved="revised.set(selected.id, $event)" @changed="changed" @reload="loadRecords" />
      </article>
      <div v-else class="empty glass-surface-frost">
        <p>{{ missingTarget ? '请选择要核对的事项' : '当前筛选下没有事项' }}</p>
        <LiquidGlassButton v-if="!missingTarget" @click="group = 'all'; keyword = ''">清除筛选</LiquidGlassButton>
      </div>
    </div>
    <div v-else-if="loading" role="status">正在加载执行经验…</div>
    <LiquidGlassEmptyState v-else compact title="暂无改进事项" class="empty glass-surface-frost"
      :description="agentId ? '本次项目取样中未找到该助手的改进事项。可扩大周期或查看全部助手。' : '员工使用嵌入助手后，可在这里核对重复调用、异常和流程调整。'">
      <LiquidGlassButton v-if="days < 90" @click="$emit('expand')">扩大至近 90 天</LiquidGlassButton>
      <LiquidGlassButton v-if="projectCode" @click="$emit('allProjects')">查看全部业务系统</LiquidGlassButton>
    </LiquidGlassEmptyState>
  </section>
</template>

<style scoped lang="scss">
.workspace { min-width: 0; flex: 1 0 auto; display: flex; flex-direction: column; gap: var(--layout-section-gap); }
.groups, .entry-meta, .queue footer { display: flex; align-items: center; gap: 8px; }
.groups {
  flex-wrap: wrap;
  button {
    appearance: none; border: 1px solid transparent; background: none; padding: 7px 12px;
    border-radius: var(--radius-md); font: inherit; font-size: 14px; font-weight: 550; cursor: pointer; color: var(--wallpaper-ink);
    &:hover { background: var(--surface-hover); }
    &[aria-pressed="true"] { background: var(--surface-solid-panel); color: var(--brand-on-surface); border-color: var(--border-subtle); }
  }
  span { margin-inline-start: 4px; font-size: 12px; font-variant-numeric: tabular-nums; }
}
button:focus-visible { outline: 2px solid var(--brand-primary); outline-offset: 1px; }
.workspace-grid { display: grid; grid-template-columns: minmax(290px, 31%) minmax(0, 1fr); align-items: start; gap: var(--layout-section-gap); }
.queue, .case, .empty { min-width: 0; border-radius: var(--radius-lg); overflow-wrap: anywhere; }
.queue {
  padding: 12px;
  header { display: grid; gap: 12px; padding: 6px 4px 13px; }
  h2 { font-size: 16px; margin: 0; }
  footer { justify-content: space-between; color: var(--text-secondary); font-size: 13px; padding: 10px 4px 0; }
}
.queue-body { display: grid; gap: 4px; }
.entry {
  background: transparent; border: 1px solid transparent; border-radius: var(--radius-md); min-width: 0;
  text-align: start; color: var(--text-primary); padding: 12px; cursor: pointer; font: inherit;
  &:hover { background: var(--surface-hover); }
  &[aria-pressed="true"] { background: var(--surface-reading-current); border-color: var(--brand-primary); }
  strong, small { display: -webkit-box; -webkit-box-orient: vertical; overflow: hidden; }
  strong { -webkit-line-clamp: 2; font-weight: 620; line-height: 1.5; font-size: 15px; margin: 6px 0; }
  small { -webkit-line-clamp: 1; }
  small, .entry-meta { font-size: 12px; line-height: 1.5; color: var(--text-secondary); }
}
.entry-meta { justify-content: space-between; }
.state {
  flex-shrink: 0; color: var(--brand-on-surface); font-weight: 600;
  &.warn { color: var(--status-warning); }
  &.done { color: var(--status-success); }
}
.case {
  padding: clamp(18px, 2.3vw, 32px);
  > header { border-bottom: 1px solid var(--border-divider); padding-bottom: 18px; margin-bottom: 18px; }
  > header span { font-size: 13px; font-weight: 550; color: var(--brand-on-surface); }
  h2 { margin: 10px 0 0; font-size: clamp(19px, 2vw, 24px); line-height: 1.4; }
}
.empty { padding: 22px; text-align: center; }
@media (max-width: 900px) {
  .workspace-grid { grid-template-columns: minmax(0, 1fr); }
  .queue-body { display: flex; overflow-x: auto; scroll-snap-type: x proximity; padding: 4px; }
  .entry { flex: 0 0 min(84%, 275px); scroll-snap-align: center; }
  .queue header { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
  .queue h2 { flex-shrink: 0; font-size: 14px; }
  .groups { gap: 4px; button { font-size: 13px; padding: 6px 8px; } }
}
</style>
