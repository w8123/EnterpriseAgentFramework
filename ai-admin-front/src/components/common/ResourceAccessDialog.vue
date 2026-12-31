<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { resourceKindLabels as labels, type ResourceKind } from '@/auth/independentResources'
import {
  getResourcePolicy, getResourceUseInspection, listGrantCandidates, listManagedResources, updateResourcePolicy, transferResource,
  type GrantSubject, type ResourceGrant, type ResourcePolicy, type ResourceRef, type ResourceUseInspection,
} from '@/api/resourceAccess'
import AppDialog from './AppDialog.vue'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from './liquid-glass'

const props = defineProps<{ kind?: ResourceKind; resourceId?: string | number; name?: string }>()
const emit = defineEmits<{ close: [] }>()

const people = { USER: '人员', TEAM: '团队', AGENT: '智能体', WORKFLOW: '工作流' }
const actionLabels: Record<string, string> = {
  EXTERNAL_QUERY: '允许向外部知识源发送检索问题',
  READ: '查看', WRITE: '编辑', PUBLISH: '发布', DELETE: '删除', DEBUG: '调试', USE: '使用',
  ROLLBACK: '回滚', IMPORT: '导入版本', EVALUATE: '评测', REVIEW: '审核', SCRIPT: '脚本', FILE_READ: '读取文件', EXPORT: '导出', DOWNLOAD: '下载', READ_CONTENT: '查看正文',
}
const kind = ref<ResourceKind>(props.kind || 'AGENT')
const id = ref('')
const resources = ref<ResourceRef[]>([])
const candidates = ref<GrantSubject[]>([])
const policy = ref<ResourcePolicy>()
const preview = ref<ResourcePolicy>()
const draft = ref<ResourceGrant[]>([])
const query = ref('')
const candidate = ref('')
const pending = ref(false)
const searching = ref(false)
const loading = ref(false)
const error = ref('')
const searchError = ref('')
const reread = ref(false)
const app = computed(() => kind.value === 'AGENT' || kind.value === 'WORKFLOW')
const subjectKey = (subject: GrantSubject) => subject.subjectType + ':' + subject.subjectId
const isApp = (subject: GrantSubject) => subject.subjectType === 'AGENT' || subject.subjectType === 'WORKFLOW'
const rows = computed(() => preview.value?.grants ?? draft.value)
const disabled = computed(() => loading.value || pending.value || reread.value)
const eligible = computed(() => candidates.value.filter(person =>
  !(person.subjectType === 'USER' && person.subjectId === policy.value?.ownerUserId)
  && !(person.subjectType === kind.value && person.subjectId === id.value)
  && !draft.value.some(item => subjectKey(person) === subjectKey(item))))
const available = (person: GrantSubject) => (policy.value?.availableActions ?? [])
  .filter(action => {
    if (action === 'EXTERNAL_QUERY') return kind.value === 'KNOWLEDGE' && person.subjectType === 'WORKFLOW'
    return action !== 'MANAGE' && (!isApp(person) || action === 'USE')
  })
const savedBySubject = computed(() => new Map(policy.value?.grants.map(grant => [subjectKey(grant), grant])))
function retained(row: ResourceGrant) {
  const saved = savedBySubject.value.get(subjectKey(row))
  if (!saved || (saved.expiresAt ?? null) !== (row.expiresAt ?? null)) return []
  const permitted = available(row)
  return saved.actions.filter(action => !permitted.includes(action))
}
const actions = (row: ResourceGrant) => [...available(row), ...retained(row)]
const restrictedLabel = (row: ResourceGrant) => retained(row)
  .filter(action => row.actions.includes(action)).map(action => actionLabels[action] || action).join('、')
const issue = computed(() => {
  for (const item of draft.value) {
    if (!item.actions.length) return '请选择授权动作，或移除不再授权的对象。'
    if (item.actions.some(action => !actions(item).includes(action))) return '未获授予权限的动作只能保留原期限或撤销。'
    if (item.actions.includes('EXTERNAL_QUERY') && !item.actions.includes('USE')) return '向外部知识源发送检索问题需同时勾选使用。'
    if (!isApp(item) && !item.actions.includes('READ') && item.actions.some(action => action !== 'USE')) return '参与协作需同时勾选查看。'
  }
  return ''
})
const employees = computed(() => candidates.value.filter(person => person.subjectType === 'USER'
  && typeof person.subjectId === 'number' && Number.isSafeInteger(person.subjectId) && person.subjectId > 0))
const employeeId = ref('')
const employee = computed(() => employees.value.find(person => String(person.subjectId) === employeeId.value))
const handoff = ref<'select' | 'confirm'>()
const nextOwner = ref('')
const reason = ref('')
const dirty = computed(() => JSON.stringify(policy.value?.grants) !== JSON.stringify(draft.value))
const potentialOwners = computed(() => employees.value.filter(user =>
  user.subjectId !== policy.value?.ownerUserId && user.subjectId !== platformSessionUser.value?.userId))
const successor = computed(() => potentialOwners.value.find(user => String(user.subjectId) === nextOwner.value))
const readyToTransfer = computed(() => !disabled.value && !searching.value && policy.value?.canTransfer === true
  && !preview.value && !dirty.value && !!successor.value && !!platformSessionUser.value?.userId
  && !!reason.value.trim() && reason.value.length <= 200)
function chooseOwner() {
  if (disabled.value || preview.value || dirty.value || !policy.value?.canTransfer) return
  resetInspection()
  error.value = reason.value = nextOwner.value = ''
  handoff.value = 'select'
}
async function transfer() {
  const existing = policy.value
  const newId = successor.value?.subjectId
  if (!existing || !readyToTransfer.value || typeof newId !== 'number') return
  if (handoff.value === 'select') { handoff.value = 'confirm'; return }
  if (handoff.value !== 'confirm') return
  const request = generation
  pending.value = true
  error.value = ''
  try {
    const { data } = await transferResource(existing, newId, reason.value.trim())
    if (request !== generation) return
    if (data?.kind !== existing.kind || String(data.id) !== existing.id || data.ownerUserId !== newId
      || !Number.isSafeInteger(data.revision) || data.revision <= existing.revision) throw new Error()
    ElMessage.success('资源负责人已变更')
    emit('close')
  } catch (cause) {
    if (request !== generation) return
    const status = (cause as { response?: { status?: number } })?.response?.status
    reread.value = true
    error.value = status === 409 ? '负责人、授权版本或接任资格已变化，请重新读取并核对。'
      : status === 403 ? '当前无权交接或接任人权限不符合要求，请核对授权。'
        : status === 400 || status === 422 ? '请核对接任人的在职状态、角色权限和交接原因。'
          : '交接结果未确认，请重新读取负责人，避免重复提交。'
  } finally {
    if (request === generation) pending.value = false
  }
}

const inspection = ref<ResourceUseInspection>()
const inspecting = ref(false)
const inspectionError = ref('')
let inspectionId = 0
function resetInspection() {
  ++inspectionId
  inspecting.value = false
  inspection.value = undefined
  inspectionError.value = ''
}
watch([employeeId, kind, id], resetInspection, { flush: 'sync' })
async function inspectEmployee() {
  const userId = employee.value?.subjectId
  if (!policy.value || preview.value || disabled.value || inspecting.value || typeof userId !== 'number'
    || (kind.value !== 'AGENT' && kind.value !== 'WORKFLOW')) return
  resetInspection()
  const request = inspectionId
  inspecting.value = true
  try {
    const { data } = await getResourceUseInspection(kind.value, id.value, userId)
    if (request !== inspectionId) return
    if (typeof data?.allowed !== 'boolean' || !Array.isArray(data.sources) || !Array.isArray(data.dependencies)
      || typeof data.truncated !== 'boolean') throw new Error('授权检查响应不完整')
    inspection.value = data
  } catch {
    if (request === inspectionId) inspectionError.value = '无法检查使用权限，请核对员工和应用授权后重试。'
  } finally {
    if (request === inspectionId) inspecting.value = false
  }
}

let generation = 0
let searchId = 0
function clear() {
  resetInspection()
  employeeId.value = ''
  ++generation
  ++searchId
  handoff.value = undefined
  reason.value = nextOwner.value = ''
  preview.value = policy.value = undefined
  draft.value = []
  candidate.value = query.value = searchError.value = error.value = ''
  candidates.value = []
  reread.value = searching.value = loading.value = pending.value = false
}
watch(() => [platformSessionId.value, props.kind, props.resourceId], () => { clear(); emit('close') })
onBeforeUnmount(clear)
async function loadResources() {
  clear()
  resources.value = []
  id.value = String(props.resourceId ?? '')
  if (id.value) { await load(); return }
  const request = generation
  loading.value = true
  try {
    const { data } = await listManagedResources(kind.value)
    if (request === generation) resources.value = data
  } catch {
    if (request === generation) error.value = '无法读取可管理的资源。'
  } finally {
    if (request === generation) loading.value = false
  }
}
function verify(data: ResourcePolicy) {
  if (data.kind !== kind.value || String(data.id) !== id.value || !Number.isSafeInteger(data.revision)
    || !Array.isArray(data.grants) || !Array.isArray(data.availableActions)
    || (policy.value && policy.value.ownerUserId !== data.ownerUserId)) throw new Error('资源标识或负责人发生变化')
}
async function load() {
  clear()
  if (!id.value) return
  const request = generation
  loading.value = true
  try {
    const { data } = await getResourcePolicy(kind.value, id.value)
    if (request !== generation) return
    verify(data)
    policy.value = data
    draft.value = data.grants.map(item => ({ ...item, actions: [...item.actions] }))
    void search()
  } catch {
    if (request === generation) error.value = '无法读取授权，请核对资源和管理权限。'
  } finally {
    if (request === generation) loading.value = false
  }
}
async function search() {
  if (pending.value || handoff.value === 'confirm') return
  employeeId.value = nextOwner.value = ''
  const seq = ++searchId
  searching.value = true
  candidate.value = searchError.value = ''
  candidates.value = []
  try {
    const { data } = await listGrantCandidates(kind.value, id.value, query.value.trim())
    if (seq === searchId) candidates.value = data
  } catch {
    if (seq === searchId) searchError.value = '搜索授权对象失败，请重试。'
  } finally {
    if (seq === searchId) searching.value = false
  }
}
function add() {
  const person = eligible.value.find(item => subjectKey(item) === candidate.value)
  if (!person || disabled.value || preview.value) return
  draft.value.push({ ...person, actions: isApp(person) ? ['USE'] : [], expiresAt: null })
  candidate.value = ''
}
async function submit(prepare: boolean) {
  if (handoff.value || disabled.value || !policy.value || issue.value || (!prepare && !preview.value)) return
  resetInspection()
  const request = generation
  pending.value = true
  error.value = ''
  try {
    const { data } = await updateResourcePolicy({ ...policy.value, grants: rows.value }, prepare)
    if (request !== generation) return
    verify(data)
    if (prepare) { preview.value = data; return }
    ElMessage.success('授权已更新')
    emit('close')
  } catch (cause) {
    if (request !== generation) return
    const response = (cause as { response?: { data?: { message?: string }; status?: number } })?.response
    reread.value = !prepare || response?.status === 409
    error.value = response?.data?.message || (prepare ? '无法预览，请检查授权对象、动作和有效期。' : '无法确认保存结果，请重新读取授权再核对。')
  } finally {
    if (request === generation) pending.value = false
  }
}
void loadResources()
</script>

<template>
  <AppDialog :model-value="true" title="资源授权" width="min(780px, 95vw)" :close-on-click-modal="false"
    :close-on-press-escape="!pending" :show-close="!pending" @update:model-value="!$event && !pending && emit('close')">
    <section class="access">
      <div v-if="!resourceId" class="controls">
        <LiquidGlassSelect v-model="kind" :disabled="pending" aria-label="资源类型" @change="loadResources">
          <el-option v-for="(label, value) in labels" :key="value" :label="label" :value="value" />
        </LiquidGlassSelect>
        <LiquidGlassSelect v-model="id" :disabled="pending || loading" filterable aria-label="资源" placeholder="选择可管理的资源" @change="load">
          <el-option v-for="item in resources" :key="item.id" :label="item.title" :value="String(item.id)" />
        </LiquidGlassSelect>
      </div>
      <strong v-if="id">{{ labels[kind] }} · {{ name || id }} <small v-if="name">{{ id }}</small></strong>
      <p v-if="loading" role="status">正在读取授权…</p>
      <p v-else-if="error" role="alert">{{ error }} <LiquidGlassButton v-if="reread || !policy" link @click="id ? load() : loadResources()">重新读取</LiquidGlassButton></p>
      <p v-else-if="!id && !resources.length">没有可管理的{{ labels[kind] }}。</p>
      <template v-if="policy">
        <header>
          <strong>负责人 {{ policy.ownerName }} · #{{ policy.ownerUserId }}</strong>
          <LiquidGlassButton v-if="!handoff && !preview && policy.canTransfer" link
            :disabled="disabled || dirty" @click="chooseOwner">交接负责人</LiquidGlassButton>
        </header>
        <p v-if="!handoff && !preview && policy.canTransfer && dirty">请先保存授权修改或取消后重新打开，再交接负责人。</p>
      </template>
      <template v-if="policy && handoff">
        <p>接任人须为在职人员，在独立资源或全局范围拥有此类资源的查看和编辑权限。操作人不能接任。</p>
        <template v-if="handoff === 'select'">
          <div class="controls">
            <LiquidGlassInput v-model="query" clearable aria-label="搜索接任人" placeholder="输入姓名或用户名" :disabled="disabled"
              @keyup.enter="!$event.isComposing && search()" />
            <LiquidGlassButton :loading="searching" :disabled="disabled || searching" @click="search">搜索人员</LiquidGlassButton>
          </div>
          <p v-if="searchError" role="alert">{{ searchError }}</p>
          <LiquidGlassSelect v-model="nextOwner" clearable filterable :disabled="disabled || searching" aria-label="接任人" placeholder="选择接任人">
            <el-option v-for="person in potentialOwners" :key="person.subjectId" :value="String(person.subjectId)"
              :label="person.subjectName + ' #' + person.subjectId" />
          </LiquidGlassSelect>
          <el-input v-model="reason" type="textarea" :rows="3" maxlength="200" show-word-limit placeholder="填写交接原因"
            aria-label="交接原因" :disabled="disabled" />
        </template>
        <article v-else-if="successor">
          <strong>交给 {{ successor.subjectName }} #{{ successor.subjectId }}</strong>
          <p>交接原因 · {{ reason.trim() }}</p>
          <p>原负责人失去负责人权限，接任人的个人授权将由负责人权限替代。其他已保存的授权保持不变。请单独核对原负责人的团队权限。</p>
        </article>
      </template>
      <template v-else-if="policy">
        <p v-if="app">只勾选「使用」即可允许人员或团队在个人工作台运行已发布的应用。应用之间的使用授权单独配置。</p>
        <p v-else>选择使用该资源的应用，授予「使用」。如需协作，请为人员或团队单独设置动作。</p>
        <div v-if="!preview" class="controls">
          <LiquidGlassInput v-model="query" clearable aria-label="搜索授权对象" placeholder="搜索人员、团队或应用 ID" @keyup.enter="search" />
          <LiquidGlassButton :loading="searching" :disabled="disabled" @click="search">搜索</LiquidGlassButton>
          <LiquidGlassSelect v-model="candidate" :disabled="disabled" placeholder="选择授权对象" aria-label="授权对象">
            <el-option v-for="item in eligible" :key="subjectKey(item)" :value="subjectKey(item)"
              :label="people[item.subjectType] + ' · ' + item.subjectName + ' #' + item.subjectId" />
          </LiquidGlassSelect>
          <LiquidGlassButton :disabled="!candidate || disabled" @click="add">添加</LiquidGlassButton>
        </div>
        <p v-if="searchError" role="alert">{{ searchError }}</p>
        <details v-if="app && !preview" class="inspection">
          <summary>检查使用权限</summary>
          <div class="inspection-body">
            <p>只检查员工从个人工作台使用当前发布版本的权限。结果依据检查时已保存的授权，不含本页未保存的修改。其他入口不在检查范围内，版本与运行状态以执行时为准。</p>
            <div class="controls">
              <LiquidGlassSelect v-model="employeeId" :disabled="disabled || searching" clearable filterable
                aria-label="待检查员工" placeholder="选择员工，或在上方搜索人员">
                <el-option v-for="person in employees" :key="person.subjectId" :value="String(person.subjectId)"
                  :label="person.subjectName + ' #' + person.subjectId" />
              </LiquidGlassSelect>
              <LiquidGlassButton :loading="inspecting" :disabled="disabled || !employee || inspecting" @click="inspectEmployee">检查</LiquidGlassButton>
            </div>
            <p v-if="inspectionError" role="alert">{{ inspectionError }}</p>
            <p v-else-if="inspecting" role="status">正在检查使用权限…</p>
            <template v-else-if="inspection && employee">
              <strong role="status">{{ employee.subjectName }} #{{ employee.subjectId }} · {{ inspection.allowed ? '满足使用权限（USE）' : '不满足使用权限（USE）' }}</strong>
              <p>授权来源与原因 · {{ inspection.sources.join('、') || (inspection.allowed ? '未返回详细来源' : '未找到生效的个人或团队使用授权，请同时确认账号状态和有效期。') }}</p>
              <strong>应用获得的依赖使用权</strong>
              <p>以下授权属于应用，未核对版本实际绑定的资源，也不能据此判断能否运行成功。</p>
              <ul v-if="inspection.dependencies.length">
                <li v-for="(dep, index) in inspection.dependencies" :key="index">
                  <strong>{{ dep.depth === 1 ? '直接授权' : '间接授权 · 第 ' + dep.depth + ' 层' }}</strong>
                  {{ labels[dep.appKind] || dep.appKind }} #{{ dep.appId }} 可使用{{ labels[dep.kind] || dep.kind }} #{{ dep.id }}
                  <span> · {{ dep.expiresAt ? new Date(dep.expiresAt).toLocaleString() + ' 到期' : '长期有效' }}</span>
                  <span v-if="dep.externalQuery"> · 允许向外部知识源发送检索问题</span>
                  <span v-else-if="dep.kind === 'KNOWLEDGE' && dep.appKind === 'WORKFLOW'"> · 未授予外发检索问题权限</span>
                </li>
              </ul>
              <p v-else>未返回可见的依赖授权。</p>
              <p v-if="inspection.truncated" role="alert">仅显示部分依赖授权。结果已达上限，或存在您无权继续查看的分支。</p>
            </template>
          </div>
        </details>
        <strong v-if="preview">确认以下完整授权清单，未列出的原授权将撤销。</strong>
        <p v-if="!rows.length">除负责人和平台管理员外，无额外授权。</p>
        <article v-for="(row, index) in rows" :key="subjectKey(row)">
          <header>
            <strong>{{ people[row.subjectType] }} · {{ row.subjectName }} #{{ row.subjectId }}</strong>
            <el-button v-if="!preview" link type="danger" :disabled="disabled" @click="draft.splice(index, 1)">移除</el-button>
          </header>
          <template v-if="preview">
            <span>{{ row.actions.map(action => actionLabels[action] || action).join('、') }} · {{ row.expiresAt ? new Date(row.expiresAt).toLocaleString() + ' 到期' : '长期有效' }}</span>
          </template>
          <template v-else>
            <el-checkbox-group v-model="row.actions" :disabled="disabled">
              <el-checkbox v-for="action in actions(row)" :key="action" :value="action">{{ actionLabels[action] || action }}</el-checkbox>
            </el-checkbox-group>
            <p v-if="restrictedLabel(row)">已有的{{ restrictedLabel(row) }}权限可保留或撤销。撤销后才可修改到期时间。</p>
            <el-date-picker :model-value="row.expiresAt ? new Date(row.expiresAt) : null" type="datetime" :disabled="disabled || !!restrictedLabel(row)"
              placeholder="到期时间（默认长期）" aria-label="授权到期时间" @update:model-value="row.expiresAt = $event ? new Date($event).toISOString() : null" />
          </template>
        </article>
        <p v-if="issue" role="alert">{{ issue }}</p>
      </template>
    </section>
    <template #footer>
      <template v-if="handoff">
        <LiquidGlassButton :disabled="pending" @click="handoff = handoff === 'confirm' ? 'select' : undefined">
          {{ handoff === 'confirm' ? '返回修改' : '返回授权' }}
        </LiquidGlassButton>
        <LiquidGlassButton type="primary" :disabled="!readyToTransfer" :loading="pending" @click="transfer">
          {{ handoff === 'confirm' ? '确认交接' : '核对交接' }}
        </LiquidGlassButton>
      </template>
      <template v-else>
      <LiquidGlassButton v-if="preview" :disabled="disabled" @click="preview = undefined">继续编辑</LiquidGlassButton>
      <LiquidGlassButton v-else :disabled="pending" @click="emit('close')">取消</LiquidGlassButton>
      <LiquidGlassButton type="primary" :loading="pending" :disabled="disabled || !policy || !!issue" @click="submit(!preview)">
        {{ preview ? '确认保存' : '预览授权' }}
      </LiquidGlassButton>
      </template>
    </template>
  </AppDialog>
</template>

<style scoped>
.access, article { display: grid; gap: var(--layout-control-gap); min-width: 0; overflow-wrap: anywhere; }
.controls, header { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.controls > :not(button) { flex: 1 1 190px; min-width: 0; }
header strong { margin-inline-end: auto; }
p, small { margin: 0; color: var(--text-secondary); line-height: 1.55; }
[role=alert] { color: var(--status-warning); }
.inspection { border-block: 1px solid var(--border-divider); padding-block: 10px; }
.inspection summary { cursor: pointer; font-weight: 600; }
.inspection-body { display: grid; gap: 8px; margin-top: 10px; }
.inspection-body ul { display: grid; gap: 6px; margin: 0; padding-inline-start: 20px; }
.inspection-body li { line-height: 1.6; }
.inspection-body li strong { margin-inline-end: 6px; }
article { padding-block: 10px; border-top: 1px solid var(--border-divider); }
</style>
