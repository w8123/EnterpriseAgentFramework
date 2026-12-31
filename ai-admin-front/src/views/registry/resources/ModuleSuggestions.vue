<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { MagicStick, Search } from '@element-plus/icons-vue'
import { platformSessionId } from '@/auth/platformSession'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassNotice, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { confirmModuleSuggestions, type BusinessResource, type ModuleSuggestionPlan, type ResourceWorkspace } from '@/api/projectBusinessResources'
import { moduleLabels, projectError, resourceId, resourceTypes, workspaceMatches } from './resourceModel'

const props = defineProps<{ workspace: ResourceWorkspace; suggestions: NonNullable<ResourceWorkspace['moduleSuggestions']> }>()
const emit = defineEmits<{ close: []; saved: [data: ResourceWorkspace]; submitted: []; refresh: []; handoff: [rows: BusinessResource[]] }>()
const { workspace, suggestions } = props
const session = platformSessionId.value
const { projectId, projectCode } = workspace
const active = workspace.modules.filter(module => module.status === 'ACTIVE')
const labels = moduleLabels(workspace)
const resources = new Map(workspace.resources.map(row => [resourceId(row), row]))
const selected = reactive(new Set<string>())
const seen = new Set<string>()
const keyword = ref('')
const preview = ref(false)
const saving = ref(false)
const error = ref('')
let disposed = false
onBeforeUnmount(() => { disposed = true })
function current() {
  return !disposed && session === platformSessionId.value && workspace === props.workspace
    && workspace.canManage && suggestions === props.suggestions
}

// Only resources in the returned workspace are eligible. A stale suggestion must
// never be silently applied to an identically named resource in another project.
function lookup(item: Pick<BusinessResource, 'subjectType' | 'subjectId'>) {
  const id = item.subjectType + ':' + item.subjectId
  const row = resources.get(id)
  if (!row || seen.has(id) || row.primaryModuleKey || row.manual || row.revision !== 0 || row.referenceModuleKeys.length) {
    error.value = '建议与当前未归类资源不一致，请重新读取。'
    return
  }
  seen.add(id)
  return row
}
const groups = suggestions.groups.map(group => ({
  key: group.key, name: group.name, target: reactive({ moduleKey: group.moduleKey || '', name: group.name }),
  rows: group.items.flatMap(item => {
    const row = lookup(item)
    if (!row) return []
    const id = resourceId(row)
    if (item.review === false) selected.add(id)
    return [{ id, row, evidence: item.evidence, review: item.review }]
  }),
}))
const unresolved = (suggestions.unresolvedItems || []).map(lookup).filter((row): row is BusinessResource => !!row)
if (unresolved.length !== suggestions.unresolved) error.value = '待分析的资源清单已变化，请重新读取。'
const reviewRows = groups.flatMap(group => group.rows.filter(item => item.review))
const needsHelp = computed(() => [...unresolved, ...reviewRows.filter(item => !selected.has(item.id)).map(item => item.row)])
const visible = computed(() => {
  const term = keyword.value.toLowerCase().trim()
  if (!term) return groups
  return groups.flatMap(group => {
    // Editing the destination must never change which source group is being edited.
    if (group.name.toLowerCase().includes(term)) return [group]
    const rows = group.rows.filter(({ row, evidence }) => [row.title, row.qualifiedName, evidence].some(text => text?.toLowerCase().includes(term)))
    return rows.length ? [{ ...group, rows }] : []
  })
})
const groupKey = ref(groups[0]?.key || '')
const currentGroup = computed(() => visible.value.find(group => group.key === groupKey.value) || visible.value[0])
const original = computed(() => groups.find(group => group.key === currentGroup.value?.key))
type Group = typeof groups[number]
function count(group: Group) { return group.rows.reduce((total, item) => total + Number(selected.has(item.id)), 0) }
function toggle(ids: string[], checked: boolean) {
  for (const id of ids) {
    if (checked) selected.add(id)
    else selected.delete(id)
  }
}
const page = ref(1)
const pageSize = 15
watch([keyword, groupKey], () => { page.value = 1 })
const shown = computed(() => currentGroup.value?.rows.slice((page.value - 1) * pageSize, page.value * pageSize) || [])
const normalized = (name: string) => name.trim().toLowerCase()
function invalidTarget(group: Group) {
  if (!count(group)) return ''
  const { name, moduleKey } = group.target
  if (moduleKey) return active.some(item => item.moduleKey === moduleKey) ? '' : '目标模块已不可用。'
  if (!name.trim()) return '请填写新模块名称。'
  if (workspace.modules.some(item => item.status === 'ARCHIVING' && normalized(item.name) === normalized(name))) return '同名模块正在归档，请更换名称。'
  return active.some(item => normalized(item.name) === normalized(name)) ? '已有同名模块，请在归入模块中选择它。' : ''
}
const invalid = computed(() => groups.find(group => invalidTarget(group)))
const plan = computed<ModuleSuggestionPlan>(() => {
  const targets = new Map<string, ModuleSuggestionPlan['groups'][number]>()
  for (const group of groups) {
    const entries = group.rows.filter(item => selected.has(item.id))
    if (!entries.length) continue
    const moduleKey = group.target.moduleKey || null
    const name = moduleKey ? active.find(module => module.moduleKey === moduleKey)?.name || '' : group.target.name.trim()
    const key = moduleKey ? 'existing:' + moduleKey : 'new:' + normalized(name)
    const target: ModuleSuggestionPlan['groups'][number] = targets.get(key) || { moduleKey, name, items: [] }
    for (const { row } of entries) target.items.push({ subjectType: row.subjectType, subjectId: row.subjectId })
    targets.set(key, target)
  }
  return { token: suggestions.token, groups: [...targets.values()] }
})
const valid = computed(() => !saving.value && !error.value && !invalid.value && selected.size > 0
  && selected.size <= 5000 && !!suggestions.token && workspace.canManage)
function confirmed(result: ResourceWorkspace, submitted: ModuleSuggestionPlan) {
  if (!workspaceMatches(result, projectCode, projectId)) return false
  const owners = new Map(result.resources.map(row => [resourceId(row), row.primaryModuleKey]))
  return submitted.groups.every(change => {
    const target = result.modules.find(module => module.status === 'ACTIVE'
      && (change.moduleKey ? module.moduleKey === change.moduleKey : normalized(module.name) === normalized(change.name)))
    return target && change.items.every(item => owners.get(item.subjectType + ':' + item.subjectId) === target.moduleKey)
  })
}
async function submit() {
  if (!valid.value || !current()) return
  if (!preview.value) { preview.value = true; return }
  const submitted = plan.value
  saving.value = true
  emit('submitted')
  try {
    const { data } = await confirmModuleSuggestions(projectCode, submitted)
    if (!current()) return
    if (!confirmed(data, submitted)) throw new Error('Unconfirmed assignments')
    emit('saved', data)
  } catch (cause) {
    if (!current()) return
    const status = (cause as { response?: { status?: number } })?.response?.status
    error.value = status === 409 ? '项目资源或建议已变化，本次预览已过期。' : projectError(cause, '无法确认所有资源的归类结果。')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <AppDialog :model-value="true" title="业务模块建议" width="min(890px, 94vw)" :close-on-click-modal="false"
    :show-close="!saving" :close-on-press-escape="!saving" @update:model-value="!saving && emit('close')">
    <section class="suggestion-panel">
      <strong>{{ workspace.projectName }} · 全项目</strong>
      <LiquidGlassNotice v-if="error" type="warning" :title="error" description="部分变更可能已经生效。请重新读取目录，核对剩余资源后再操作。" />
      <template v-else-if="preview">
        <LiquidGlassNotice type="warning" :title="`将为 ${selected.size} 项资源设置主归属，涉及 ${plan.groups.length} 个模块`"
          description="未勾选的资源保持原状。归属会影响 Agent 下次发布时的候选范围，不改变已固定版本或执行权限。" />
        <div class="plan">
          <div v-for="target in plan.groups" :key="JSON.stringify([target.moduleKey, target.name])">
            <el-tag size="small" :type="target.moduleKey ? 'info' : 'primary'">{{ target.moduleKey ? '已有' : '新建' }}</el-tag>
            <strong>{{ target.moduleKey ? labels.get(target.moduleKey) : target.name }}</strong>
            <span>{{ target.items.length }} 项</span>
          </div>
        </div>
      </template>
      <template v-else>
        <p v-if="groups.length">已勾选依据明确的资源。<template v-if="reviewRows.length">{{ reviewRows.length }} 项需核对，默认不选。</template>不同组填写相同的新名称即可合并。</p>
        <div v-if="needsHelp.length" class="help">
          <span>{{ unresolved.length }} 项缺少依据，{{ needsHelp.length - unresolved.length }} 项待核对</span>
          <LiquidGlassButton link type="primary" :icon="MagicStick" @click="emit('handoff', needsHelp)">交给我的 AI</LiquidGlassButton>
        </div>
        <template v-if="groups.length">
          <LiquidGlassInput v-model="keyword" :prefix-icon="Search" clearable placeholder="搜索建议、资源名称、完整标识或依据" aria-label="搜索模块建议" />
          <div v-if="currentGroup && original" class="suggestion-layout">
            <nav aria-label="建议分组">
              <button v-for="group in visible" :key="group.key" type="button" :aria-pressed="currentGroup.key === group.key" @click="groupKey = group.key">
                <span>{{ group.name }}</span><small>{{ count(group) }} / {{ group.rows.length }}</small>
              </button>
            </nav>
            <div class="detail">
              <div class="target">
                <LiquidGlassSelect v-model="original.target.moduleKey" filterable aria-label="归入模块" placeholder="新建模块">
                  <el-option label="新建模块" value="" />
                  <el-option v-for="entry in active" :key="entry.moduleKey" :value="entry.moduleKey" :label="labels.get(entry.moduleKey)" />
                </LiquidGlassSelect>
                <LiquidGlassInput v-if="!original.target.moduleKey" v-model="original.target.name" maxlength="256" placeholder="新模块名称" aria-label="建议模块名称" />
              </div>
              <div class="heading">
                <el-checkbox :model-value="count(original) === original.rows.length" :indeterminate="!!count(original) && count(original) < original.rows.length"
                  @update:model-value="toggle(original.rows.map(item => item.id), !!$event)">选择整组（{{ original.rows.length }} 项）</el-checkbox>
                <LiquidGlassButton link :disabled="!count(original)" @click="toggle(original.rows.map(item => item.id), false)">排除整组</LiquidGlassButton>
                <small v-if="keyword.trim()">匹配 {{ currentGroup.rows.length }} 项</small>
              </div>
              <div :key="currentGroup.key + ':' + page" class="details">
                <article v-for="item in shown" :key="item.id">
                  <el-checkbox :model-value="selected.has(item.id)" :aria-label="'选择' + item.row.title"
                    @update:model-value="toggle([item.id], !!$event)" />
                  <div>
                    <strong>{{ item.row.title }}</strong> · {{ resourceTypes[item.row.subjectType] }}
                    <code>{{ item.row.qualifiedName }}</code>
                    <el-tag v-if="item.review" size="small" type="warning">需核对</el-tag> {{ item.evidence }}
                  </div>
                </article>
              </div>
              <div v-if="currentGroup.rows.length > pageSize" class="heading">
                <LiquidGlassButton size="small" :disabled="page <= 1" @click="page--">上一页</LiquidGlassButton>
                <span>{{ page }} / {{ Math.ceil(currentGroup.rows.length / pageSize) }}</span>
                <LiquidGlassButton size="small" :disabled="page * pageSize >= currentGroup.rows.length" @click="page++">下一页</LiquidGlassButton>
              </div>
            </div>
          </div>
          <p v-else>没有匹配的模块建议。</p>
          <p v-if="invalid" role="alert">{{ invalid.name }} · {{ invalidTarget(invalid) }}</p>
          <p v-if="selected.size > 5000" role="alert">每次最多确认 5000 项，请减少选择。</p>
        </template>
        <p v-else>暂无可直接归类的建议。可让编码工具结合项目源码分析归属，或返回目录手动调整。</p>
      </template>
    </section>
    <template #footer>
      <span v-if="!error && !preview && groups.length">共选 {{ selected.size }} 项</span>
      <LiquidGlassButton :disabled="saving" @click="preview && !error ? preview = false : emit('close')">
        {{ preview && !error ? '返回修改' : '关闭' }}
      </LiquidGlassButton>
      <LiquidGlassButton v-if="error" type="primary" @click="emit('refresh')">重新读取目录</LiquidGlassButton>
      <LiquidGlassButton v-else-if="groups.length" type="primary" :loading="saving" :disabled="!valid" @click="submit">
        {{ preview ? '确认归类' : '预览变更' }}
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.suggestion-panel, .detail, .plan { display: grid; min-width: 0; grid-template-columns: minmax(0, 1fr); gap: var(--layout-control-gap); }
.suggestion-panel { overflow-wrap: anywhere; font-size: 13px; line-height: 1.6; }
strong { color: var(--text-primary); }
p { margin: 0; }
p[role="alert"] { color: var(--el-color-danger); }
.suggestion-layout, .target { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); align-items: start; gap: 14px; }
.help, .heading, .plan > div { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.help { justify-content: space-between; padding: 7px 12px; border-radius: var(--radius-md); background: var(--surface-glass-inset); }
.plan > div { padding: 10px 0; border-block-end: 1px solid var(--border-divider); }
.plan > div > span:last-child { margin-inline-start: auto; }
nav, .details { overflow: auto; max-block-size: min(40dvh, 340px); }
nav { display: grid; gap: 5px; max-block-size: min(50dvh, 430px); }
nav button { display: flex; align-items: center; gap: 8px; padding: 10px; cursor: pointer; color: var(--text-secondary);
  border: 1px solid transparent; border-radius: var(--radius-md); background: transparent; text-align: start; font-size: 13px; overflow-wrap: anywhere; }
nav button:hover { background: var(--surface-hover); }
nav button[aria-pressed="true"] { color: var(--brand-on-surface); background: var(--surface-glass-inset); border-color: var(--border-focus); font-weight: 600; }
nav small { white-space: nowrap; margin-inline-start: auto; }
.target { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.target > :only-child { grid-column: 1 / -1; }
article { display: flex; gap: 10px; padding: 9px 0; border-block-start: 1px solid var(--border-divider); }
article > div { min-width: 0; }
article .el-checkbox { height: 21px; }
code { display: block; color: var(--text-secondary); font-size: 12px; }
@media (max-width: 680px) {
  .suggestion-layout, .target { grid-template-columns: minmax(0, 1fr); gap: 8px; }
  nav { max-block-size: 135px; }
  .details { max-block-size: none; overflow: visible; }
}
</style>
