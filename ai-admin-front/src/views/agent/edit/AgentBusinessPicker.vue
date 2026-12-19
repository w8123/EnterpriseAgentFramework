<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Refresh, Search } from '@element-plus/icons-vue'
import type { BusinessCatalog, BusinessItem } from '@/api/agentBusinessCatalog'
import type { AgentWorkflowToolConfig } from '@/types/agent'
import { entryEnabled, isSelected, moduleRule, selection, selectItems,
  type BusinessScope, type DiscoverySettings, type Rule } from './businessDiscovery'

const props = defineProps<{
  catalog: BusinessCatalog
  scope: BusinessScope
  settings: DiscoverySettings
  editable: boolean
  preview: boolean
  bindings: AgentWorkflowToolConfig[]
  selectedCount: number
}>()
const emit = defineEmits<{ change: [scope: BusinessScope]; refresh: [] }>()
const active = ref('all')
const keyword = ref('')
const filter = ref('all')
const page = ref(1)
const pageSize = 15
const custom = computed(() => props.scope.mode === 'CUSTOM')
const source = computed(() => selection(props.scope))
const chosen = (row: BusinessItem) => isSelected(source.value(row))
const groupOf = (row: BusinessItem) => Object.keys(row.groups).length ? row.groups : { ungrouped: '未分类' }
const kinds = { CAPABILITY: '业务接口', WORKFLOW: '员工发布流程', PAGE: '页面导航', ACTION: '页面操作' }
const enabled = computed(() => props.catalog.items.filter(row => entryEnabled(row, props.settings)))
const groups = computed(() => {
  const index = new Map<string, { key: string; title: string; items: BusinessItem[]; count: number }>()
  index.set('all', { key: 'all', title: '全部能力', items: enabled.value, count: props.selectedCount })
  for (const row of enabled.value) {
    for (const [key, name] of Object.entries(groupOf(row))) {
      let group = index.get(key)
      if (!group) {
        group = { key, title: name || key, items: [], count: 0 }
        index.set(key, group)
      }
      group.items.push(row)
      if (chosen(row)) group.count++
    }
  }
  return [...index.values()]
})
const group = computed(() => groups.value.find(item => item.key === active.value) || groups.value[0])
const rule = computed(() => props.scope.modules[group.value.key] || 'FIXED')
const ruleOptions = [
  { value: 'FIXED', label: '固定当前选择' },
  { value: 'ALL', label: '跟随整个模块' },
  { value: 'READ', label: '跟随只读能力' },
]
const references = computed(() => {
  const result = new Map<string, Set<string>>()
  for (const ref of props.catalog.references?.items || []) {
    const binding = props.bindings.find(b => b.workflowId === ref.workflowId && b.enabled !== false
      && (b.workflowVersionId ? String(b.workflowVersionId) === ref.versionId : ref.stage === 'PUBLISHED'))
    if (!binding) continue
    if (!result.has(ref.key)) result.set(ref.key, new Set())
    result.get(ref.key)!.add(binding.workflowName || binding.toolName || ref.workflowId)
  }
  return result
})
const missing = computed(() => {
  const keys = new Set(props.catalog.items.map(row => row.key))
  const known = new Set(props.catalog.items.flatMap(row => Object.keys(row.groups)))
  return [...Object.keys(props.scope.modules).filter(key => !known.has(key)),
    ...props.scope.include.filter(key => !keys.has(key)), ...props.scope.exclude.filter(key => !keys.has(key))]
})
const matches = computed(() => {
  const search = keyword.value.trim().toLowerCase()
  return group.value.items.filter(row => {
    if (search && ![row.title, row.name, row.description, row.key].some(v => v?.toLowerCase().includes(search))) return false
    switch (filter.value) {
      case 'selected': return chosen(row)
      case 'excluded': return source.value(row) === '已排除'
      case 'read': return row.readOnly
      case 'write': return !row.readOnly
      case 'visible': return chosen(row) && row.bytes != null
      case 'all': return true
      default: return row.type === filter.value
    }
  })
})
const count = computed(() => matches.value.filter(chosen).length)
const pageRows = computed(() => matches.value.slice((page.value - 1) * pageSize, page.value * pageSize))
watch([keyword, filter, active], () => { page.value = 1 })
watch(() => matches.value.length, size => { page.value = Math.min(page.value, Math.max(1, Math.ceil(size / pageSize))) })
watch(() => props.preview, () => { if (filter.value === 'visible') filter.value = 'all' })
watch(custom, () => { if (filter.value === 'excluded') filter.value = 'all' })
watch(groups, list => { if (!list.some(g => g.key === active.value)) active.value = 'all' })

function setRule(value: Rule | 'FIXED') {
  if (!props.editable || !custom.value) return
  // A module rule always applies to the whole module, including entries hidden by type switches.
  const key = group.value.key
  emit('change', moduleRule(props.scope, key, value, props.catalog.items.filter(row => Object.prototype.hasOwnProperty.call(row.groups, key))))
}
function change(rows: BusinessItem[], checked: boolean | 'READ') {
  if (props.editable && custom.value) emit('change', selectItems(props.scope, rows, checked))
}
function forget(key: string) {
  const modules = { ...props.scope.modules }
  delete modules[key]
  emit('change', { ...props.scope, modules, include: props.scope.include.filter(k => k !== key), exclude: props.scope.exclude.filter(k => k !== key) })
}
</script>

<template>
  <details v-if="custom && missing.length" class="missing">
    <summary>当前目录中找不到 {{ missing.length }} 条选择规则，已保留原配置</summary>
    <div v-for="key in missing" :key="key">{{ key }} <el-button v-if="editable" text @click="forget(key)">移除规则</el-button></div>
  </details>
  <div class="catalog">
    <nav class="modules" aria-label="业务模块">
      <strong>业务模块</strong>
      <button v-for="g in groups" :key="g.key" type="button" :aria-pressed="group.key === g.key" @click="active = g.key">
        <span>{{ g.title }}<small v-if="g.key.startsWith('group:')"> · 分类</small>
          <small v-if="custom && scope.modules[g.key]" class="follow">{{ scope.modules[g.key] === 'READ' ? '跟随只读' : '跟随新增' }}</small>
        </span>
        <span class="amount">{{ g.count }}/{{ g.items.length }}</span>
      </button>
    </nav>
    <div class="workspace">
      <div class="toolbar">
        <div class="inline">
          <strong>{{ group.title }}</strong>
          <span class="counter" aria-live="polite">项目已选 {{ selectedCount }} / {{ enabled.length }} 项</span>
          <el-button text :icon="Refresh" aria-label="刷新项目能力" @click="emit('refresh')" />
        </div>
        <div v-if="custom && !['all', 'ungrouped'].includes(group.key)" class="inline">
          <span class="caption">整个模块</span>
          <el-select class="rule" :disabled="!editable" :model-value="rule" aria-label="模块选择方式" @change="setRule">
            <el-option v-for="o in ruleOptions" :key="o.value" :value="o.value" :label="o.label" />
          </el-select>
        </div>
      </div>
      <div class="toolbar filters">
        <el-input v-model="keyword" clearable :prefix-icon="Search" aria-label="搜索能力" placeholder="搜索名称、编码或说明" class="search" />
        <el-select v-model="filter" aria-label="筛选能力" class="filter">
          <el-option value="all" label="全部类型" />
          <el-option value="selected" label="已选能力" />
          <el-option v-if="preview" value="visible" label="员工可用" />
          <el-option v-if="custom" value="excluded" label="已排除" />
          <el-option value="read" label="只读" />
          <el-option value="write" label="写入或草稿" />
          <el-option v-for="(label, key) in kinds" :key="key" :value="key" :label="label" />
        </el-select>
        <el-button v-if="custom" :disabled="!editable || !matches.length" @click="change(matches, 'READ')">匹配项仅选只读</el-button>
      </div>
      <div class="listing" role="table" aria-label="项目业务能力">
        <div class="record header" role="row">
          <span role="columnheader">
            <el-checkbox v-if="custom" :disabled="!editable || !matches.length" :indeterminate="count > 0 && count < matches.length"
              :model-value="count > 0 && count === matches.length" @change="change(matches, Boolean($event))">
              全选当前 {{ matches.length }} 项
            </el-checkbox>
            <template v-else>能力名称 · {{ matches.length }} 项</template>
          </span>
          <span role="columnheader">类型</span><span role="columnheader">操作</span><span role="columnheader">选择来源</span>
        </div>
        <div v-for="row in pageRows" :key="row.key" role="row" class="record">
          <div class="name" role="cell">
            <el-checkbox v-if="custom" :aria-label="row.title || row.name" :disabled="!editable" :model-value="chosen(row)"
              @change="change([row], Boolean($event))" />
            <div class="detail">
              <strong>{{ row.title || row.name }}</strong>
              <code v-if="row.title !== row.name">{{ row.name }}</code>
              <small v-if="row.description && row.description !== row.title">{{ row.description }}</small>
              <small v-if="references.has(row.key)" class="workflow">流程引用 · {{ [...references.get(row.key)!].join('、') }}</small>
            </div>
          </div>
          <span role="cell">{{ kinds[row.type] }}</span>
          <span role="cell" :class="{ write: !row.readOnly }">
            {{ row.type === 'PAGE' ? '打开页面' : row.type === 'ACTION' ? (row.readOnly ? '读取页面' : '填写草稿') :
              row.readOnly ? '只读' : row.approval ? '写入 · 审批' : '直接写入' }}
          </span>
          <span role="cell" :class="{ selected: chosen(row) }">
            {{ source(row) }}
            <small v-if="preview && chosen(row)">{{ row.bytes != null ? '员工可用' : '员工不可用' }}</small>
          </span>
        </div>
      </div>
      <p v-if="!matches.length" class="caption">没有匹配的能力，请调整筛选条件。</p>
      <el-pagination v-if="matches.length > pageSize" v-model:current-page="page" :page-size="pageSize" :total="matches.length"
        :pager-count="5" layout="prev, pager, next" small />
    </div>
  </div>
</template>

<style scoped>
.catalog { display:grid; grid-template-columns:clamp(180px,19%,280px) minmax(0,1fr); border-top:1px solid var(--border-divider); font-size:14px; }
.modules { background:var(--surface-hover); border-right:1px solid var(--border-divider); padding:12px; }
.modules > strong { display:block; margin:8px 10px 14px; color:var(--text-secondary); font-size:13px; }
.modules button { display:flex; gap:8px; align-items:center; justify-content:space-between; text-align:left; width:100%; padding:11px 10px;
  color:var(--text-primary); font:inherit; border:none; background:transparent; border-radius:var(--radius-md); cursor:pointer; overflow-wrap:anywhere; }
.modules button:hover { background:var(--surface-hover); }
.modules button[aria-pressed=true] { background:var(--surface-reading-current); color:var(--brand-active); font-weight:600; }
.modules button:focus-visible { outline:2px solid var(--brand-primary); }
.amount,.counter { font-variant-numeric:tabular-nums; white-space:nowrap; font-size:13px; }
.follow { display:block; text-align:left; }
.workspace { min-width:0; padding:14px 0 0 20px; }
.toolbar,.inline { display:flex; gap:10px; flex-wrap:wrap; align-items:center; }
.toolbar { justify-content:space-between; min-height:34px; }
.counter,.selected,.workflow { color:var(--brand-active); }
.caption,small,code,.header { color:var(--text-secondary); font-size:12px; }
.filter,.rule { width:150px; }
.filters { justify-content:flex-start; margin:12px 0; }
.search { flex:1 1 195px; max-width:480px; }
.record { display:grid; grid-template-columns:minmax(0,1fr) 110px 108px 98px; align-items:center; gap:12px; padding:13px 10px;
  border-bottom:1px solid var(--border-divider); font-size:13px; overflow-wrap:anywhere; }
.record:not(.header):hover { background:var(--surface-reading-hover); }
.record.header { background:var(--surface-hover); padding-block:5px; min-height:40px; }
.record > span:last-child { text-align:right; }
.name { display:flex; gap:10px; align-items:center; }
.detail { min-width:0; display:grid; gap:3px; line-height:1.55; }
.detail strong { font-size:14px; font-weight:550; }
.detail code { justify-self:start; max-width:100%; overflow-wrap:anywhere; white-space:normal; }
.record small { display:block; }
.write,.missing { color:var(--status-warning); }
.missing { padding:10px 0; font-size:13px; overflow-wrap:anywhere; }
.missing summary { cursor:pointer; }
.el-pagination { justify-content:flex-end; margin-top:12px; }
@container editor (max-width:1000px) {
  .catalog { grid-template-columns: minmax(0,1fr); }
  .modules { display:flex; flex-wrap:wrap; gap:5px; border:0; padding:8px; }
  .modules > strong { display:none; }
  .modules button { width:auto; padding:7px 10px; font-size:13px; }
  .workspace { padding-left:0; }
}
@container editor (max-width:680px) {
  .record { grid-template-columns:1fr 1fr 1fr; padding-inline:4px; gap:8px; font-size:12px; }
  .record > :first-child { grid-column:1/-1; }
  .header > span:not(:first-child) { display:none; }
  .filter,.rule { width:138px; }
  .el-pagination { justify-content:center; }
}
</style>
