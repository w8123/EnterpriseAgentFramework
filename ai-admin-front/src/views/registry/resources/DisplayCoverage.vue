<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { DataBoard } from '@element-plus/icons-vue'
import { getProjectSemantics, type ProjectSemantics } from '@/api/projectSemantics'
import type { ResourceWorkspace } from '@/api/projectBusinessResources'
import type { PendingMethodChange } from '@/types/registry'
import { LiquidGlassButton, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { currentInventory, inventoryScope, inventoryStats, validInventory } from './displayInventory'
import { capabilityStage, displayItemStage, type AccessGroup, type ReleaseSnapshot } from './resourceAccess'
import { isCurrentResource, projectError } from './resourceModel'

const props = defineProps<{
  projectCode: string
  projectId: number
  scope?: string
  batch?: string
  revision: number
  modules: Array<{ moduleKey: string; name: string }>
  workspace?: ResourceWorkspace
  release?: ReleaseSnapshot
  pendingChanges?: Map<string, PendingMethodChange>
}>()
const emit = defineEmits<{ handoff: [objective: string]; sync: [semantics: ProjectSemantics | undefined] }>()
const route = useRoute()
const router = useRouter()
const data = shallowRef<ProjectSemantics>()
const refresh = ref(0)
const error = ref('')
const selectedBatch = ref<string>()
const scopeItems = computed(() => inventoryScope(data.value?.displayItems ?? [], props.scope || ''))
const batches = computed(() => [...new Set(scopeItems.value.map(item => item.batch || ''))].sort())
const batch = computed(() => props.batch ?? selectedBatch.value ?? batches.value[0])
const batchIndex = computed({
  get: () => batches.value.indexOf(batch.value ?? ''),
  set: (index: number) => { selectedBatch.value = batches.value[index] },
})
const rows = computed(() => inventoryScope(scopeItems.value, '', batch.value))
const stats = computed(() => inventoryStats(rows.value, props.modules.filter(m => !props.scope || props.scope === m.moduleKey)))
const associatedTerms = computed(() => {
  const dictionary = data.value?.glossary
  if (!Array.isArray(dictionary) || dictionary.some(term => !term?.key)) return
  const registered = new Set(dictionary.map(term => term.key))
  return new Set(rows.value.map(row => row.termKey).filter(key => key && registered.has(key))).size
})
const capabilityStages = computed(() => {
  const map = new Map<string, AccessGroup>()
  for (const row of props.workspace?.resources ?? []) {
    if (row.subjectType === 'PAGE' || !isCurrentResource(row)) continue
    const change = row.subjectType === 'BUSINESS_METHOD' ? props.pendingChanges?.get(row.qualifiedName) : undefined
    map.set(row.subjectType + '/' + row.qualifiedName,
      capabilityStage(row, props.release, props.workspace?.release, change).group)
  }
  return map
})
const pagesOpen = computed(() => {
  const rel = props.release ?? props.workspace?.release
  return Boolean(rel?.enabled && rel?.allowProject && rel?.pagesEnabled)
})
const openCount = computed(() => rows.value.filter(item =>
  displayItemStage(item, capabilityStages.value, pagesOpen.value) === 'open').length)

function handoff() {
  if (!data.value) return
  const scope = JSON.stringify({ moduleKey: props.scope || null, batch: batch.value || '', revision: data.value.revision })
  emit('handoff', '请只读核对页面数据项的映射缺口与取值字段依据，列出待补齐的数据来源。范围 ' + scope)
}
watch([() => props.projectCode, () => props.projectId, () => props.scope, () => props.batch], () => { selectedBatch.value = undefined })
watch([() => props.projectCode, () => props.projectId, () => props.revision, refresh], async ([code, id], _, cleanup) => {
  let active = true
  cleanup(() => { active = false })
  data.value = undefined
  error.value = ''
  try {
    const result = (await getProjectSemantics(code)).data
    if (!active) return
    if (!validInventory(result, code, id)) throw new Error('Invalid display inventory')
    data.value = currentInventory(result, props.workspace)
    emit('sync', data.value)
    if (selectedBatch.value !== undefined && !batches.value.includes(selectedBatch.value)) selectedBatch.value = undefined
  } catch (cause) {
    if (active) {
      error.value = projectError(cause, '无法核实页面数据项清单，请重新读取。')
      emit('sync', undefined)
    }
  }
}, { immediate: true })

function inspect(gaps: boolean) {
  void router.push({ name: 'ProjectBusinessResources', params: { projectCode: props.projectCode },
    query: { projectId: String(props.projectId), tab: 'graph', moduleKey: props.scope || undefined, view: 'displays',
      mobile: route.query.mobile === '1' ? '1' : undefined, displayBatch: batch.value, displayStatus: gaps ? 'GAP' : undefined } })
}
</script>

<template>
  <section class="display-coverage" :class="{ inline: props.batch != null }" aria-label="页面数据项覆盖度">
    <header>
      <h2><el-icon><DataBoard /></el-icon>{{ props.batch != null ? '本批页面数据项' : '页面数据项覆盖度' }}</h2>
      <LiquidGlassButton v-if="data" link type="primary" @click="inspect(false)">查看页面数据项</LiquidGlassButton>
    </header>
    <p v-if="error" role="alert">{{ error }} <LiquidGlassButton link @click="refresh++">重试</LiquidGlassButton></p>
    <p v-else-if="!data" role="status">正在读取页面数据项…</p>
    <template v-else>
      <p v-if="props.batch != null">语义修订 {{ data.revision }} · {{ batch || '未标注批次' }}</p>
      <LiquidGlassSelect v-else-if="batches.length > 1" v-model="batchIndex" aria-label="覆盖统计批次" placeholder="选择盘点批次">
        <el-option v-for="(value, i) in batches" :key="value" :value="i" :label="value || '未标注批次'" />
      </LiquidGlassSelect>
      <p v-if="!stats.total">当前范围暂无页面数据项盘点。</p>
      <template v-else>
        <div class="counts">
          <button type="button" class="pending" @click="inspect(true)">
            <b :class="{ 'has-gap': stats.pending > 0 }">{{ stats.pending }} <i>/ {{ stats.total }}</i></b>待处理
          </button>
          <button type="button" class="mapped" @click="inspect(false)">
            <b>{{ stats.mapped }} <i>/ {{ stats.total }}</i></b>已映射　{{ stats.percent }}%
          </button>
          <button v-if="props.workspace" type="button" class="open" @click="inspect(false)">
            <b>{{ openCount }} <i>/ {{ stats.total }}</i></b>来源已开放
          </button>
          <span v-else class="terms">
            <b>{{ associatedTerms ?? stats.metrics }}</b>关联词条
          </span>
        </div>
        <div class="head">
          <span>
            已盘点 {{ stats.total }} 项<template v-if="associatedTerms != null && props.workspace"> · 关联 {{ associatedTerms }} 个词条</template><template v-if="stats.unassessed.length"> · {{ stats.unassessed.length }} 个模块未盘点</template>
          </span>
          <LiquidGlassButton v-if="stats.pending" link type="primary" @click="inspect(true)">
            核对 {{ stats.pending }} 项缺口<template v-if="stats.stale || stats.conflicts">（<template v-if="stats.stale">失效 {{ stats.stale }}</template><template v-if="stats.stale && stats.conflicts"> · </template><template v-if="stats.conflicts">冲突 {{ stats.conflicts }}</template>）</template>
          </LiquidGlassButton>
          <LiquidGlassButton v-if="workspace && props.batch == null && stats.pending" link type="primary" @click="handoff">交给我的 AI</LiquidGlassButton>
          <LiquidGlassButton v-if="props.batch == null" link @click="refresh++">刷新</LiquidGlassButton>
        </div>
      </template>
    </template>
  </section>
</template>

<style scoped>
.display-coverage { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; font-size: 13px; overflow-wrap: anywhere; container-type: inline-size; }
.display-coverage.inline { padding-block: 12px; border-block-start: 1px solid var(--border-divider); gap: 6px; }
header, h2, .head { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
header { justify-content: space-between; }
h2 { margin: 0; font-size: 16px; color: var(--text-primary); }
.counts { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 6px; font-variant-numeric: tabular-nums; }
.counts > * { padding: 6px; }
.counts > button { border: 0; background: transparent; color: inherit; cursor: pointer; text-align: start; font: inherit; border-radius: var(--radius-md); }
.counts > button:hover { background: var(--surface-hover); }
.el-icon, .open b { color: var(--brand-on-surface); }
.mapped b { color: var(--text-primary); }
.pending b.has-gap { color: var(--status-warning); }
b { display: block; margin-bottom: 4px; font-size: 28px; line-height: 36px; }
i { font-size: 17px; line-height: 1; color: var(--text-secondary); font-weight: 500; font-style: normal; }
.inline h2 { font-size: 15px; }
.inline .counts { display: flex; flex-wrap: wrap; gap: 4px 20px; }
.inline b { font-size: 18px; line-height: 1.5; }
.head, p { color: var(--text-secondary); line-height: 1.6; margin: 0; }
.head { gap: 4px 14px; }
@container (max-width: 360px) {
  b { font-size: 24px; }
  i { font-size: 15px; }
}
</style>
