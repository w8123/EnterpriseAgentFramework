<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { decideHostGrant, loadHostGrants, proposeHostGrant, type HostGrant, type HostProposal } from '@/api/hostGrants'
import { listGrantCandidates, type GrantSubject } from '@/api/resourceAccess'
import { platformSessionId } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassSelect } from '@/components/common/liquid-glass'

const props = defineProps<{ agentId?: string; projectCode?: string; versionId?: number; config?: string | null }>()
const agent = computed(() => props.agentId || '')
const code = computed(() => props.projectCode || '')
const project = ref('')
const channel = ref<HostProposal['channel']>('EMBED')
const origin = ref('')
const people = ref<GrantSubject[]>([])
const audience = ref<number[]>([])
const selected = ref<string[]>([])
const writeSelected = ref<string[]>([])
const writeSystems = computed<string[]>(() => {
  try {
    const requests = JSON.parse(props.config || '{}').businessDiscovery?.writeRequests
    return Array.isArray(requests)
      ? [...new Set<string>(requests.map(item => item.projectCode).filter(code => typeof code === 'string' && code))]
      : []
  } catch { return [] }
})
watch([channel, writeSystems], () => { writeSelected.value = [] })
const rows = ref<HostGrant[]>([])
const busy = ref(false)
const error = ref('')
const status = { PENDING: '待宿主确认', ACTIVE: '已批准', REVOKED: '已撤销' }
const systems = computed<string[]>(() => {
  try {
    return JSON.parse(props.config || '{}').businessDiscovery?.systems
      ?.map((item: { projectCode: string }) => item.projectCode) || []
  } catch { return [] }
})
const ready = computed(() => project.value.trim() && origin.value.trim() && !!props.versionId
  && audience.value.length > 0 && (selected.value.length > 0 || channel.value === 'EMBED' && writeSelected.value.length > 0) && !busy.value)
let generation = 0
let lookup = 0
async function search(text: string) {
  const current = ++lookup
  try {
    const { data } = await listGrantCandidates('AGENT', agent.value, text)
    if (current === lookup) people.value = data.filter(person => person.subjectType === 'USER' && Number.isSafeInteger(person.subjectId))
  } catch {
    if (current === lookup) error.value = '无法读取人员名单，请重新搜索。'
  }
}
async function refresh() {
  const current = ++generation
  error.value = ''
  busy.value = true
  rows.value = []
  try {
    const { data } = await loadHostGrants(agent.value, code.value)
    if (current === generation) rows.value = data
  } catch {
    if (current === generation) error.value = '读取授权失败，请检查权限并刷新。'
  } finally {
    if (current === generation) busy.value = false
  }
}
watch([platformSessionId, agent, code, () => props.versionId], () => {
  ++lookup
  people.value = []
  audience.value = []
  selected.value = []
  writeSelected.value = []
  project.value = origin.value = ''
  if (agent.value && props.versionId && (systems.value.length || writeSystems.value.length)) void search('')
  void refresh()
}, { immediate: true })
onBeforeUnmount(() => { ++generation; ++lookup })

async function apply(action: 'PROPOSE' | 'APPROVE' | 'REVOKE', row?: HostGrant) {
  if (busy.value || (!row && (!ready.value || !props.versionId))) return
  const current = generation
  const body = row || { projectCode: project.value.trim(), origin: origin.value.trim(), versionId: props.versionId!,
    channel: channel.value, systems: selected.value.slice(),
    ...(channel.value === 'EMBED' && writeSelected.value.length ? { writeSystems: writeSelected.value.slice() } : {}), audience: audience.value.slice() }
  const title = { PROPOSE: '提交给宿主确认', APPROVE: '批准使用', REVOKE: '撤销授权' }[action]
  const entry = body.channel === 'PORTAL' ? '员工门户' : '业务系统嵌入'
  const detail = [body.projectCode + ' · ' + entry + ' · ' + body.origin, (row?.agentId || agent.value) + ' · 版本 ID ' + body.versionId,
    body.systems.length ? '可查询 ' + body.systems.join('、') : '不允许查询', body.writeSystems?.length ? '可申请办理 ' + body.writeSystems.join('、') : '不允许办理', '平台人员 ID ' + body.audience.join('、')].join('。')
  if (!await ElMessageBox.confirm(detail, title, { confirmButtonText: title, cancelButtonText: '取消' }).then(() => true, () => false)
    || generation !== current || busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (action === 'PROPOSE') await proposeHostGrant(agent.value, body)
    else if (row) await decideHostGrant(agent.value, code.value, row.id, action)
    if (generation !== current) return
    ElMessage.success(action === 'PROPOSE' ? '已提交，请由另一位宿主系统管理员确认。' : '已更新授权。')
    await refresh()
  } catch (reason) {
    const failure = reason as { response?: { data?: { message?: string } } }
    if (generation === current) error.value = failure.response?.data?.message || '操作失败，请检查权限、版本和授权状态后重试。'
  } finally {
    if (generation === current) busy.value = false
  }
}
</script>

<template>
  <section class="host-grants" aria-label="独立助手授权">
    <header><strong>{{ agent ? '向业务系统开放独立助手' : code + ' · 独立助手授权' }}</strong>
      <LiquidGlassButton :disabled="busy" @click="refresh">刷新</LiquidGlassButton></header>
    <p>应用管理员提出申请，另一位宿主系统管理员确认。员工还需具备应用使用权，并在宿主和目标系统各有唯一有效账号。切换发布版本后需重新申请。</p>
    <template v-if="agent">
      <div v-if="versionId && (systems.length || writeSystems.length)" class="proposal">
        <label>宿主系统编码<LiquidGlassInput v-model="project" placeholder="例如 erp" /></label>
        <label>入口<LiquidGlassSelect v-model="channel">
          <el-option value="EMBED" label="业务系统嵌入" /><el-option value="PORTAL" label="员工门户" />
        </LiquidGlassSelect></label>
        <label>来源域<LiquidGlassInput v-model="origin" :placeholder="channel === 'PORTAL' ? '员工门户的完整来源域' : '例如 https://erp.example.com'" /></label>
        <label>受众<LiquidGlassSelect v-model="audience" multiple filterable remote :remote-method="search" :multiple-limit="200" placeholder="搜索并选择平台人员">
          <el-option v-for="person in people" :key="person.subjectId" :label="person.subjectName + ' #' + person.subjectId" :value="person.subjectId" />
        </LiquidGlassSelect></label>
        <label v-if="systems.length">允许查询的系统 · 版本 ID {{ versionId }}
          <el-checkbox-group v-model="selected"><el-checkbox v-for="item in systems" :key="item" :value="item">{{ item }}</el-checkbox></el-checkbox-group>
        </label>
        <label v-if="channel === 'EMBED' && writeSystems.length">允许办理的项目 · 默认只读，另需目标项目授权
          <el-checkbox-group v-model="writeSelected"><el-checkbox v-for="item in writeSystems" :key="item" :value="item">{{ item }}</el-checkbox></el-checkbox-group>
        </label>
        <LiquidGlassButton type="primary" :disabled="!ready" @click="apply('PROPOSE')">提交给宿主确认</LiquidGlassButton>
      </div>
      <p v-else>请先关联查询或声明办理操作并发布助手。</p>
      <p v-if="channel === 'PORTAL' && !systems.length">员工门户需要查询权限，不能仅授权办理。</p>
    </template>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="!busy && !error && !rows.length">暂无授权申请。</p>
    <article v-for="row in rows" :key="row.id">
      <header><strong>{{ agent ? row.projectCode : row.agentId }} · 版本 ID {{ row.versionId }}</strong>
        <span>{{ status[row.status] }}{{ agent && row.versionId !== versionId ? ' · 非当前版本' : '' }}</span></header>
      <p>{{ row.channel === 'EMBED' ? '业务系统嵌入' : '员工门户' }} · {{ row.origin }} · {{ row.systems.length ? '可查询 ' + row.systems.join('、') : '不允许查询' }}</p>
      <p>{{ row.writeSystems?.length ? '允许办理 ' + row.writeSystems.join('、') : '仅查询' }}</p>
      <p>申请人 #{{ row.proposedBy }} · 受众人员 ID {{ row.audience.join('、') }}</p>
      <LiquidGlassButton v-if="!agent && row.status === 'PENDING'" type="primary" :disabled="busy" @click="apply('APPROVE', row)">批准使用</LiquidGlassButton>
      <LiquidGlassButton v-if="row.status !== 'REVOKED'" :disabled="busy" @click="apply('REVOKE', row)">撤销授权</LiquidGlassButton>
    </article>
  </section>
</template>

<style scoped>
.host-grants { display: grid; align-content: start; gap: 14px; padding: 16px; overflow: auto; overflow-wrap: anywhere; color: var(--el-text-color-primary); }
header { display: flex; justify-content: space-between; gap: 12px; align-items: center; flex-wrap: wrap; }
p { font-size: 13px; color: var(--el-text-color-secondary); margin: 4px 0; line-height: 1.7; }
[role=alert] { color: var(--el-color-danger); }
article { border-top: 1px solid var(--el-border-color); padding: 12px 0; }
.proposal { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 290px), 1fr)); gap: 14px; align-items: end; }
.proposal label { display: grid; gap: 6px; font-size: 13px; min-width: 0; }
.proposal > button { justify-self: start; }
</style>
