<template>
  <LiquidGlassCard v-if="shouldRenderPanel" as="section" source="wallpaper" class="sdk-readiness" aria-label="代码 Agent 接入">
    <header>
      <h2>代码 Agent 接入</h2>
      <div class="header-tools">
        <LiquidGlassButton v-if="canRead" size="small" :loading="loadingList || loadingDetail" :disabled="scanning" @click="loadList">刷新依赖状态</LiquidGlassButton>
        <LiquidGlassButton v-if="canScan && showResourceGrantsAction" size="small" @click="emit('open-resource-grants', {})">项目资源授权</LiquidGlassButton>
      </div>
    </header>
    <SdkAgentRegistrationAttempts v-if="canReadAttempts" :key="platformSessionId || ''" :project-id="projectId"
      :project-code="projectCode" :refresh="attemptsRefresh" :can-manage-grants="canScan && showResourceGrantsAction"
      :external-items="attemptItems" :external-failed="attemptsFailed"
      @open-resource-grants="emit('open-resource-grants', $event)" />
    <LiquidGlassButton v-if="canReadAttempts && !canRead" size="small" @click="loadAttempts">刷新登记状态</LiquidGlassButton>
    <p v-if="!canRead">查看依赖状态需要本项目 Agent 和 Workflow 的读取权限。</p>
    <p v-else-if="listError" role="alert">{{ listError }}</p>
    <p v-else-if="loadingList" role="status">正在读取已登记的 Agent…</p>
    <p v-else-if="!agents.length">当前项目尚未声明代码 Agent（高阶可选）。若采用混合模式，可直接在 Workflow Studio 编排业务方法与 Agent。</p>
    <template v-else>
      <LiquidGlassSelect v-if="agents.length > 1" v-model="selected" aria-label="选择代码 Agent" :disabled="scanning">
        <el-option v-for="agent in agents" :key="agent.id" :value="agent.id" :label="agent.name + ' · ' + agent.sourceCode" />
      </LiquidGlassSelect>
      <div class="asset-line" v-else><strong>{{ agents[0].name }}</strong><code>{{ agents[0].sourceCode }}</code></div>
      <p v-if="detailError" role="alert">{{ detailError }}</p>
      <p v-else-if="loadingDetail" role="status">正在核对依赖…</p>
      <template v-else-if="detail">
        <div class="asset-line">
          <span>Agent 修订 {{ detail.sourceRevision }} · {{ configLabel }}</span>
          <router-link :to="{ name: 'AgentEdit', params: { id: detail.agentId }, query: scope }">
            {{ canPublishAgent && agentReleaseNext ? '查看并发布 Agent' : '查看 Agent 配置' }}
          </router-link>
        </div>
        <p v-if="detail.configStatus === 'DRAFT' && !canPublishAgent">由有本项目 Agent 发布权限的人员发布配置。</p>
        <p v-else-if="detail.configStatus === 'DRAFT' && detail.workflows.some(flow => flow.status !== 'PUBLISHED')">发布 Agent 前，先完成下方 Workflow 修订的登记、契约核对和发布。</p>
        <p v-if="detail.configStatus === 'ACTIVE' && detail.workflows.some(flow => flow.activeVersion && flow.pinnedVersions?.length && !flow.pinnedByActiveAgent)">当前 Agent 仍绑定先前发布的版本。要采用新的 Workflow 版本，请提高 Java Agent 修订并重新登记、发布。</p>
        <ul class="dependency-list">
          <li>
            <div class="asset-line">
              <strong>模型</strong><code>{{ detail.model.alias }}</code><span>{{ modelLabel }}</span>
              <LiquidGlassButton
                v-if="canScan && showResourceGrantsAction && detail.model.status !== 'AVAILABLE'"
                size="small"
                @click="emit('open-resource-grants', { modelAlias: detail.model.alias })"
              >
                配置模型别名授权
              </LiquidGlassButton>
            </div>
            <p v-if="detail.model.status !== 'AVAILABLE'">请平台管理员核对该项目的模型别名和启用的模型实例，再刷新状态。</p>
          </li>
          <li v-for="flow in detail.workflows" :key="flow.code">
            <div class="asset-line">
              <strong>Workflow · {{ flow.name || flow.code }}</strong><code v-if="flow.name">{{ flow.code }}</code>
              <span>{{ flow.revision ? '修订 ' + flow.revision + ' · ' : '' }}{{ statusLabel(flow.status) }}</span>
              <span v-if="flow.activeVersion">线上版本 {{ flow.activeVersion }}{{ flow.pinnedByActiveAgent ? ' · 当前 Agent 已绑定' : '' }}</span>
              <span v-if="flow.pinnedVersions?.length">当前 Agent 固定版本 {{ flow.pinnedVersions.join('、') }}</span>
              <router-link v-if="flow.id" :to="{ name: 'WorkflowStudio', params: { workflowId: flow.id }, query: scope }">
                {{ canPublishWorkflow && ['DRAFT', 'CHANGED'].includes(flow.status) && flow.methods.every(method => method.status === 'ACCEPTED') ? '查看并发布 Workflow' : '查看 Workflow' }}
              </router-link>
            </div>
            <p v-if="flow.status === 'NOT_REGISTERED'">在当前项目声明相同编码的 Workflow，并检查业务服务的登记结果。</p>
            <p v-else-if="['DRAFT', 'CHANGED'].includes(flow.status)">由有本项目 Workflow 发布权限的人员核对节点契约，校验并发布该修订。</p>
            <ul v-if="flow.methods.length" class="methods">
              <li v-for="method in flow.methods" :key="method.nodeId" class="asset-line">
                <span>业务方法</span><code>{{ method.reference || '引用缺失' }}</code><span>节点 {{ method.nodeId }} · {{ statusLabel(method.status) }}</span>
                <router-link v-if="['PENDING_REVIEW', 'CONTRACT_MISMATCH', 'DISABLED'].includes(method.status)" :to="reviewLocation">核对契约变化</router-link>
              </li>
            </ul>
          </li>
        </ul>
        <MethodRevisionCoverage :project-id="projectId" :project-code="projectCode" :pins="methodPins" />
        <div v-if="needsScan" class="asset-line">
          <LiquidGlassButton v-if="canScan" size="small" :loading="scanning" @click="scan">扫描并同步业务方法</LiquidGlassButton>
          <span v-else>请有本项目写权限的管理员扫描并同步业务方法。</span>
        </div>
      </template>
      <p v-if="scanMessage" role="status">{{ scanMessage }}</p>
    </template>
  </LiquidGlassCard>
</template>

<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { listAgents } from '@/api/workflow'
import MethodRevisionCoverage from './MethodRevisionCoverage.vue'
import SdkAgentRegistrationAttempts from './SdkAgentRegistrationAttempts.vue'
import { getSdkAgentReadiness } from '@/api/agent'
import { getPendingAgentRegistrations, type SdkAgentRegistrationAttempt } from '@/api/sdkAgentRegistration'
import { triggerSdkCapabilityScan } from '@/api/scanProject'
import type { Agent, SdkAgentReadiness } from '@/types/agent'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_READ, PLATFORM_PERMISSION_WRITE, PLATFORM_PERMISSION_WORKFLOW_PUBLISH, PLATFORM_PERMISSION_AGENT_PUBLISH } from '@/auth/platformAccess'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassSelect } from '@/components/common/liquid-glass'
import { projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'

const props = defineProps<{
  projectId: number
  projectCode: string
  hideWhenEmpty?: boolean
  showResourceGrantsAction?: boolean
  refreshTrigger?: number
}>()
const emit = defineEmits<{
  'open-resource-grants': [payload: { modelAlias?: string; executorAlias?: string }]
}>()
const scope = computed(() => ({ projectCode: props.projectCode, projectId: String(props.projectId) }))
const reviewLocation = computed(() => projectCapabilityWorkspaceLocation({ id: props.projectId, projectCode: props.projectCode }))
const permitted = (permission: string) => hasPlatformResourcePermission(platformSessionUser.value?.permissionGrants,
  permission, 'PROJECT', null, props.projectCode)
const canReadProject = computed(() => !!platformSessionId.value && permitted(PLATFORM_PERMISSION_READ))
const canReadAttempts = computed(() => canReadProject.value && permitted(PLATFORM_PERMISSION_AGENT_READ))
const attemptsRefresh = ref(0)
const attemptItems = ref<SdkAgentRegistrationAttempt[]>([])
const attemptsFailed = ref(false)
const canRead = computed(() => canReadProject.value && [PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_WORKFLOW_READ].every(permitted))
const canScan = computed(() => permitted(PLATFORM_PERMISSION_WRITE))
const canPublishAgent = computed(() => permitted(PLATFORM_PERMISSION_AGENT_PUBLISH))
const canPublishWorkflow = computed(() => permitted(PLATFORM_PERMISSION_WORKFLOW_PUBLISH))
const agents = ref<Agent[]>([])
const selected = ref('')
const detail = ref<SdkAgentReadiness | null>(null)
const loadingList = ref(false)
const loadingDetail = ref(false)
const scanning = ref(false)
const listError = ref('')
const detailError = ref('')
const scanMessage = ref('')
let generation = 0
let detailRequest = 0
let attemptsRequest = 0

async function loadAttempts() {
  const request = ++attemptsRequest
  attemptItems.value = []
  attemptsFailed.value = false
  if (!canReadAttempts.value || !props.projectId || !props.projectCode) return
  try {
    const { data } = await getPendingAgentRegistrations(props.projectId, props.projectCode)
    if (request !== attemptsRequest) return
    if (data.projectId !== props.projectId || data.projectCode !== props.projectCode || !Array.isArray(data.items)) throw new Error()
    attemptItems.value = data.items
  } catch {
    if (request === attemptsRequest) attemptsFailed.value = true
  }
}

const shouldRenderPanel = computed(() => {
  if (!canReadProject.value) return false
  if (!props.hideWhenEmpty) return true
  return agents.value.length > 0 || attemptItems.value.length > 0 || Boolean(listError.value) || attemptsFailed.value
})
const labels: Record<string, string> = {
  DRAFT: '待发布', CHANGED: '新修订待发布', PUBLISHED: '已发布', ARCHIVED: '已归档', NOT_REGISTERED: '尚未登记',
  ACCEPTED: '契约已就绪', PENDING_REVIEW: '契约待接纳', NOT_SYNCED: '尚未同步', DISABLED: '已停用',
  CONTRACT_MISMATCH: '来源或修订与已接纳契约不匹配', INVALID_REFERENCE: '业务方法引用无效', UNKNOWN: '暂时无法核对',
  AVAILABLE: '授权和实例已核对', GRANT_CHANGED: '授权目标已变更', NOT_GRANTED: '项目尚未授权', UNAVAILABLE: '实例不可用',
}
const statusLabel = (status: string) => labels[status] || '暂时无法核对'
const configLabel = computed(() => !detail.value?.enabled ? '已停用' : detail.value.configStatus === 'ACTIVE' ? '已发布' : statusLabel(detail.value.configStatus))
const modelLabel = computed(() => statusLabel(detail.value?.model.status || ''))
const agentReleaseNext = computed(() => detail.value?.configStatus === 'DRAFT' && detail.value.model.status === 'AVAILABLE'
  && detail.value.workflows.every(flow => flow.status === 'PUBLISHED' && flow.methods.every(method => method.status === 'ACCEPTED')))
const methodPins = computed(() => (detail.value?.workflows || []).flatMap(flow =>
  flow.methods.flatMap(method => method.reference && method.implementationRevision
    ? [{ label: flow.code + ' / ' + method.nodeId, reference: method.reference, revision: method.implementationRevision }] : [])))
const needsScan = computed(() => detail.value?.workflows.some(flow => flow.methods.some(method =>
  ['NOT_SYNCED', 'CONTRACT_MISMATCH'].includes(method.status))))

async function loadList() {
  attemptsRefresh.value++
  void loadAttempts()
  const request = ++generation
  ++detailRequest
  if (!canRead.value || !props.projectId || !props.projectCode) return
  loadingList.value = true
  listError.value = ''
  detail.value = null
  try {
    const { data } = await listAgents({ projectId: props.projectId, projectCode: props.projectCode }, { errorFeedback: 'local' })
    if (request !== generation) return
    if (!Array.isArray(data) || data.some(item => item.projectId !== props.projectId || item.projectCode !== props.projectCode))
      throw new Error('项目不匹配')
    agents.value = data.filter(agent => agent.definitionAuthority === 'SDK')
    const next = agents.value.some(agent => agent.id === selected.value) ? selected.value : (agents.value[0]?.id || '')
    if (next === selected.value && next) await loadDetail()
    else selected.value = next
  } catch {
    if (request === generation) listError.value = '暂时无法读取本项目的代码 Agent，请刷新依赖状态。'
  } finally {
    if (request === generation) loadingList.value = false
  }
}

async function loadDetail() {
  const request = ++detailRequest
  detail.value = null
  detailError.value = ''
  if (!selected.value || !canRead.value) return
  loadingDetail.value = true
  try {
    const { data } = await getSdkAgentReadiness(selected.value)
    if (request !== detailRequest) return
    if (!data || data.agentId !== selected.value || data.projectId !== props.projectId || data.projectCode !== props.projectCode
      || !data.model || !Array.isArray(data.workflows) || data.workflows.some(flow => !Array.isArray(flow.methods)))
      throw new Error('项目不匹配')
    detail.value = data
  } catch {
    if (request === detailRequest) detailError.value = '暂时无法核对该 Agent 的依赖，请刷新依赖状态。'
  } finally {
    if (request === detailRequest) loadingDetail.value = false
  }
}

async function scan() {
  if (!canScan.value || !needsScan.value || scanning.value) return
  const request = generation
  scanning.value = true
  scanMessage.value = ''
  try {
    const { data } = await triggerSdkCapabilityScan(props.projectId)
    if (request !== generation) return
    if (data?.projectId !== props.projectId || data.projectCode !== props.projectCode || !Number.isSafeInteger(data.capabilityCount) || data.capabilityCount < 0)
      throw new Error('同步结果的项目或能力数量无效。')
    scanMessage.value = `已扫描 ${data.capabilityCount} 个业务方法。`
    await loadDetail()
  } catch {
    if (request === generation) scanMessage.value = '未能确认本次同步结果，请核对业务实例和签名回调，再刷新依赖状态。'
  } finally {
    if (request === generation) scanning.value = false
  }
}

watch(selected, () => { scanMessage.value = ''; void loadDetail() }, { flush: 'sync' })
watch(() => props.refreshTrigger, (next, prev) => {
  if (next !== undefined && next !== prev) void loadList()
})
watch(() => [props.projectId, props.projectCode, canRead.value, canReadAttempts.value, platformSessionId.value], () => {
  selected.value = ''; agents.value = []; detail.value = null
  attemptItems.value = []; attemptsFailed.value = false
  loadingList.value = false; loadingDetail.value = false; scanning.value = false; scanMessage.value = ''
  void loadList()
}, { immediate: true })
onScopeDispose(() => { generation++; detailRequest++; attemptsRequest++ })
</script>

<style scoped>
.sdk-readiness { min-width: 0; padding: var(--space-5, 20px); }
header, .header-tools, .asset-line { display: flex; align-items: center; gap: 8px 12px; flex-wrap: wrap; }
header { justify-content: space-between; margin-bottom: 12px; }
h2 { margin: 0; font-size: 1.05rem; }
p, .asset-line > span { color: var(--text-secondary); }
p { margin: 8px 0; }
code, a { overflow-wrap: anywhere; }
a { color: var(--brand-primary); }
.dependency-list { padding: 0; list-style: none; margin: 10px 0; }
.dependency-list > li { padding: 10px 0; border-top: 1px solid var(--border-glass-edge); }
.methods { margin: 8px 0 0; padding-inline-start: 16px; border-inline-start: 2px solid var(--border-glass-edge); }
.methods li + li { margin-top: 6px; }
</style>
