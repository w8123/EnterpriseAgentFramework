<script setup lang="ts">
import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { platformSessionId } from '@/auth/platformSession'
import { loadBusinessCatalog, listBusinessSystems, type BusinessCatalog, type BusinessSystem } from '@/api/agentBusinessCatalog'
import AgentBusinessPicker from './AgentBusinessPicker.vue'
import AgentBusinessDiscovery from './AgentBusinessDiscovery.vue'
import { discoveryConfig, isSelected, loadingPreview, selection, type BusinessScope } from './businessDiscovery'
import { MAX_BUSINESS_SYSTEMS, newSystem, readSystems, writeSystems, type MountedBusinessSystem } from './businessSystems'

const props = defineProps<{ agentId: string; editable: boolean; conflict?: boolean; ownerCode?: string }>()
const raw = defineModel<string>({ required: true })
const parsed = computed(() => discoveryConfig(raw.value))
const systems = computed(() => {
  try {
    if (!parsed.value || !props.ownerCode && parsed.value.settings.scope) return null
    return readSystems(parsed.value.root.businessDiscovery?.systems)
  } catch {
    return null
  }
})
const candidates = shallowRef<BusinessSystem[]>([])
const activeId = ref<number>()
const pendingId = ref<number>()
const active = computed(() => systems.value?.find(item => item.projectId === activeId.value) ?? systems.value?.[0])
const activeCandidate = computed(() => candidates.value.find(row => same(row, active.value)))
const loadingSystems = ref(false)
const systemsError = ref('')
const catalog = shallowRef<BusinessCatalog>()
const error = ref('')
const loading = ref(false)
const employee = ref('')
const previewId = ref<number>()
const canPreview = ref(false)
const discoveryOpen = ref(false)
const removal = ref<number>()
const selected = computed(() => {
  if (!active.value || !catalog.value) return []
  const source = selection(active.value.scope)
  return catalog.value.items.filter(row => isSelected(source(row)))
})
const estimate = computed(() => previewId.value && catalog.value && parsed.value
  ? loadingPreview(selected.value, parsed.value.settings, catalog.value.maxBytes) : null)
const previewInput = computed(() => /^\d+$/.test(employee.value.trim()) && Number.isSafeInteger(Number(employee.value))
  && Number(employee.value) > 0 ? Number(employee.value) : undefined)
const options = computed(() => candidates.value.filter(row =>
  row.projectCode !== props.ownerCode && !systems.value?.some(item => item.projectId === row.projectId || item.projectCode === row.projectCode)))
function same(row: BusinessSystem, system?: MountedBusinessSystem) {
  return system?.projectId === row.projectId && system.projectCode === row.projectCode
}
function label(row: Pick<BusinessSystem, 'projectCode' | 'projectId'>) {
  const candidate = candidates.value.find(item => item.projectCode === row.projectCode && item.projectId === row.projectId)
  return [candidate?.name, row.projectCode, '#' + row.projectId].filter(Boolean).join(' · ')
}
function commit(list: MountedBusinessSystem[]) {
  if (!props.editable || !props.agentId || !parsed.value || !systems.value) return
  const root = { ...parsed.value.root }
  writeSystems(root, list, !!props.ownerCode)
  raw.value = JSON.stringify(root, null, 2)
}
function add() {
  const row = options.value.find(item => item.projectId === pendingId.value)
  if (!row || !systems.value || props.conflict || systems.value.length >= MAX_BUSINESS_SYSTEMS) return
  commit([...systems.value, newSystem(row)])
  activeId.value = row.projectId
  pendingId.value = undefined
}
function remove() {
  if (!systems.value || !active.value || removal.value !== active.value.projectId) return
  commit(systems.value.filter(item => item.projectId !== removal.value))
  removal.value = undefined
}
function update(scope: BusinessScope) {
  if (!active.value || !systems.value || scope.projectCode !== active.value.projectCode || !activeCandidate.value) return
  commit(systems.value.map(item => item.projectId === active.value?.projectId
    ? { ...item, scope: { ...scope, pins: undefined } } : item))
}
let lookup: AbortController | undefined
let request: AbortController | undefined
async function refreshSystems() {
  lookup?.abort()
  const current = lookup = new AbortController()
  candidates.value = []
  systemsError.value = ''
  pendingId.value = undefined
  loadingSystems.value = !!props.agentId
  if (!loadingSystems.value) return
  try {
    const { data } = await listBusinessSystems({ kind: 'AGENT', id: props.agentId }, current.signal)
    if (current.signal.aborted) return
    if (!Array.isArray(data) || data.some(item => !Number.isSafeInteger(item.projectId) || item.projectId < 1 || !item.projectCode?.trim())
      || new Set(data.map(item => item.projectId)).size !== data.length
      || new Set(data.map(item => item.projectCode)).size !== data.length) throw new Error()
    candidates.value = data
  } catch {
    if (!current.signal.aborted) systemsError.value = '无法核对当前应用获准的系统，已保留原选择。'
  } finally {
    if (!current.signal.aborted) loadingSystems.value = false
  }
}
async function refresh(platformUserId?: number) {
  request?.abort()
  const current = request = new AbortController()
  const system = activeCandidate.value
  previewId.value = undefined
  catalog.value = undefined
  error.value = ''
  loading.value = !!system
  if (!system || !loading.value) return
  try {
    const { data } = await loadBusinessCatalog({
      kind: 'AGENT', id: props.agentId, projectCode: system.projectCode, projectId: system.projectId,
      ...(platformUserId ? { platformUserId } : {}),
    }, current.signal)
    if (current.signal.aborted) return
    if (!Array.isArray(data?.items) || data.items.some(row => row.readOnly !== true
      || !['CAPABILITY', 'HTTP_API'].includes(row.type) || !row.key.startsWith(row.type + ':'))) throw new Error()
    catalog.value = data
    canPreview.value = data.canPreview && data.opened
    previewId.value = platformUserId
  } catch (reason) {
    if (current.signal.aborted) return
    const response = (reason as { response?: { status?: number; data?: { message?: string } } }).response
    error.value = platformUserId
      ? (response?.status === 422 && response.data?.message) || '无法预览该员工。请核对预览权限及员工在所选系统中的唯一身份与有效授权。'
      : '无法读取此系统的只读目录，请核对应用授权和操作范围。'
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}
watch([() => props.agentId, platformSessionId], refreshSystems, { immediate: true })
watch([activeCandidate, () => active.value?.projectId, () => active.value?.projectCode], () => {
  removal.value = undefined
  employee.value = ''
  canPreview.value = false
  void refresh()
}, { immediate: true })
watch(employee, () => {
  if (previewId.value || loading.value && canPreview.value) void refresh()
})
onScopeDispose(() => { lookup?.abort(); request?.abort() })
</script>

<template>
  <div class="system-picker">
    <p>最多关联 8 个查询项目。每个项目分别核对员工身份与权限，发布时固定操作版本。组合市场服务时只允许已核准的参数。</p>
    <p v-if="!agentId">先保存 Agent，再请目标项目管理员在「业务能力 → 配置开放 → 跨系统共享（高级）」中授权该应用。</p>
    <p v-else-if="!systems || !parsed" role="alert">关联项目范围无效，请联系应用维护者核对项目标识与只读范围。原配置已保留。</p>
    <template v-else>
      <p v-if="conflict" role="alert">关联查询不能与外部 Agent 或 Skill 混用。请先移除冲突绑定。</p>
      <div v-if="editable" class="controls">
        <el-select v-model="pendingId" filterable clearable :loading="loadingSystems" :disabled="!!conflict || systems.length >= MAX_BUSINESS_SYSTEMS"
          placeholder="选择已授权项目" aria-label="选择关联项目" class="system-choice">
          <el-option v-for="row in options" :key="row.projectId" :value="row.projectId" :label="label(row)" />
        </el-select>
        <el-button type="primary" plain :disabled="!pendingId || !!conflict || systems.length >= MAX_BUSINESS_SYSTEMS" @click="add">关联项目</el-button>
        <el-button :loading="loadingSystems" @click="refreshSystems">刷新项目</el-button>
      </div>
      <p v-if="systemsError" role="alert">{{ systemsError }}</p>
      <p v-else-if="editable && !loadingSystems && !candidates.length">暂未获准查询其他项目。请目标项目管理员向 AGENT:{{ agentId }} 授予内部只读工具。</p>
      <nav v-if="systems.length" aria-label="已关联项目" class="controls">
        <el-button v-for="item in systems" :key="item.projectId" :aria-pressed="item.projectId === active?.projectId"
          :type="item.projectId === active?.projectId ? 'primary' : 'default'" @click="activeId = item.projectId">{{ label(item) }}</el-button>
      </nav>
      <template v-if="active">
        <div class="controls">
          <strong>{{ active.projectCode }} · #{{ active.projectId }}</strong>
          <el-segmented aria-label="项目查询范围" :model-value="active.scope.mode"
            :options="[{ value: 'CUSTOM', label: '自定义' }, { value: 'ALL', label: '全部授权只读操作', disabled: !!active.scope.exclude.length }]"
            :disabled="!editable || !activeCandidate || loading || !!previewId || !!active.scope.pins"
            @change="update({ ...active.scope, mode: $event })" />
          <el-button v-if="editable && removal !== active.projectId" link type="danger" @click="removal = active.projectId">移除项目</el-button>
          <template v-else-if="editable">
            <el-button type="danger" @click="remove">确认移除 {{ active.projectCode }}</el-button>
            <el-button @click="removal = undefined">取消</el-button>
          </template>
        </div>
        <p>只读模块 {{ Object.keys(active.scope.modules).length }} 个 · 单选 {{ active.scope.include.length }} 项 · 排除 {{ active.scope.exclude.length }} 项</p>
        <p v-if="active.scope.exclude.length">当前保留了明确排除的操作。若要切换到全部只读，请先逐项取消排除。</p>
        <p v-if="active.scope.mode === 'ALL'">将包含该系统已授权的全部只读操作。自定义规则暂不生效。</p>
        <p v-if="active.scope.pins" role="alert">
          当前已固定 {{ Object.keys(active.scope.pins).length }} 项。新草稿只保存选择规则，再次发布时请核对目录变化。
          <el-button v-if="editable && activeCandidate && !previewId" link type="primary" @click="update(active.scope)">重新选择</el-button>
        </p>
        <p v-if="!editable">以上为已保存的选择规则，系统可用性以执行时的授权为准。</p>
        <p v-else-if="!loadingSystems && !systemsError && !activeCandidate" role="alert">原项目未获授权、已停用或标识已变化。请核实来源后重新授权，或明确移除此项。</p>
        <div v-if="canPreview" class="controls">
          <el-input v-model="employee" aria-label="平台人员 ID" maxlength="16" placeholder="平台人员 ID" class="employee" clearable />
          <el-button :disabled="!previewInput || loading" @click="refresh(previewInput)">预览员工权限</el-button>
          <el-button v-if="previewId || error" @click="refresh()">退出预览</el-button>
          <span v-if="estimate" role="status">{{ active.projectCode }} · 人员 #{{ previewId }} · 仅显示员工可用的目录，选择范围内可用 {{ estimate.count }} 项。本系统预计{{ estimate.text }}。</span>
          <span v-else>仅预览当前项目的员工授权，实际执行时会重新核验。</span>
        </div>
        <p v-if="error" role="alert">{{ error }} <el-button link type="primary" @click="refresh()">重新读取</el-button></p>
        <p v-else-if="loading" role="status">正在核对 {{ active.projectCode }} 的能力范围…</p>
        <template v-else-if="catalog">
          <p v-if="!catalog.opened || !catalog.modulesComplete" role="alert">此项目未开放或模块目录不完整，请刷新项目或核对授权。</p>
          <AgentBusinessPicker v-else :key="active.projectId" :catalog="catalog" :scope="active.scope"
            :settings="parsed.settings" :preview="!!previewId" :editable="editable && !previewId && !active.scope.pins"
            read-only-sources :selected-count="selected.length" :bindings="[]" @change="update" @refresh="refresh(previewId)" />
        </template>
        <details v-if="editable" @toggle="discoveryOpen = ($event.target as HTMLDetailsElement).open">
          <summary>所有关联项目的加载与检索设置</summary>
          <AgentBusinessDiscovery v-if="discoveryOpen" v-model="raw" :independent-agent-id="ownerCode ? undefined : agentId" :project-code="ownerCode" />
        </details>
      </template>
    </template>
  </div>
</template>

<style scoped>
.system-picker { display: grid; gap: 14px; min-width: 0; overflow-wrap: anywhere; }
.controls { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.controls .el-button { margin-left: 0; }
.system-choice { width: min(360px, 100%); }
.employee { width: min(200px, 100%); }
p, span { margin: 0; color: var(--text-secondary); line-height: 1.55; font-size: 13px; }
[role=alert] { color: var(--status-warning); }
summary { cursor: pointer; font-weight: 600; }
</style>
