<template>
  <div class="sdk-readiness-detail">
    <p v-if="!canRead" class="readiness-muted">查看依赖状态需要本项目 Agent、Workflow 和项目的读取权限。</p>
    <p v-else-if="detailError" role="alert" class="readiness-error">{{ detailError }}</p>
    <p v-else-if="loadingDetail" role="status" class="readiness-muted">正在核对依赖…</p>
    <template v-else-if="detail">
      <div class="asset-line readiness-summary">
        <span>Agent 修订 {{ detail.sourceRevision }} · {{ configLabel }}</span>
        <router-link
          v-if="showAgentLink"
          :to="{ name: 'AgentEdit', params: { id: detail.agentId }, query: scope }"
        >
          {{ canPublishAgent && agentReleaseNext ? '查看并发布 Agent' : '查看 Agent 配置' }}
        </router-link>
      </div>
      <p v-if="detail.configStatus === 'DRAFT' && !canPublishAgent" class="readiness-muted">
        由有本项目 Agent 发布权限的人员发布配置。
      </p>
      <p
        v-else-if="detail.configStatus === 'DRAFT' && detail.workflows.some(flow => flow.status !== 'PUBLISHED')"
        class="readiness-muted"
      >
        发布 Agent 前，先完成下方 Workflow 修订的登记、契约核对和发布。
      </p>
      <p
        v-if="detail.configStatus === 'ACTIVE' && detail.workflows.some(flow => flow.activeVersion && flow.pinnedVersions?.length && !flow.pinnedByActiveAgent)"
        class="readiness-muted"
      >
        当前 Agent 仍绑定先前发布的版本。要采用新的 Workflow 版本，请提高 Java Agent 修订并重新登记、发布。
      </p>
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
          <p v-if="detail.model.status !== 'AVAILABLE'" class="readiness-muted">
            请核对模型实例是否启用，以及别名是否已授权「代码定义的 Agent / Workflow」，再刷新状态。
          </p>
        </li>
        <li v-for="flow in detail.workflows" :key="flow.code">
          <div class="asset-line">
            <strong>Workflow · {{ flow.name || flow.code }}</strong><code v-if="flow.name">{{ flow.code }}</code>
            <span>{{ flow.revision ? '修订 ' + flow.revision + ' · ' : '' }}{{ statusLabel(flow.status) }}</span>
            <span v-if="flow.activeVersion">
              线上版本 {{ flow.activeVersion }}{{ flow.pinnedByActiveAgent ? ' · 当前 Agent 已绑定' : '' }}
            </span>
            <span v-if="flow.pinnedVersions?.length">当前 Agent 固定版本 {{ flow.pinnedVersions.join('、') }}</span>
            <router-link v-if="flow.id" :to="{ name: 'WorkflowStudio', params: { workflowId: flow.id }, query: scope }">
              {{ canPublishWorkflow && ['DRAFT', 'CHANGED'].includes(flow.status) && flow.methods.every(method => method.status === 'ACCEPTED') ? '查看并发布 Workflow' : '查看 Workflow' }}
            </router-link>
          </div>
          <p v-if="flow.status === 'NOT_REGISTERED'" class="readiness-muted">
            在当前项目声明相同编码的 Workflow，并检查业务服务的登记结果。
          </p>
          <p v-else-if="['DRAFT', 'CHANGED'].includes(flow.status)" class="readiness-muted">
            由有本项目 Workflow 发布权限的人员核对节点契约，校验并发布该修订。
          </p>
          <ul v-if="flow.methods.length" class="methods">
            <li v-for="method in flow.methods" :key="method.nodeId" class="asset-line">
              <span>业务方法</span><code>{{ method.reference || '引用缺失' }}</code><span>节点 {{ method.nodeId }} · {{ statusLabel(method.status) }}</span>
              <router-link
                v-if="['PENDING_REVIEW', 'CONTRACT_MISMATCH', 'DISABLED'].includes(method.status)"
                :to="reviewLocation(method.reference)"
              >
                核对契约变化
              </router-link>
            </li>
          </ul>
        </li>
      </ul>
      <MethodRevisionCoverage :project-id="projectId" :project-code="projectCode" :pins="methodPins" />
      <div v-if="needsScan" class="asset-line">
        <LiquidGlassButton v-if="canScan" size="small" :loading="scanning" @click="scan">扫描并同步业务方法</LiquidGlassButton>
        <span v-else class="readiness-muted">请有本项目写权限的管理员扫描并同步业务方法。</span>
      </div>
    </template>
    <p v-if="scanMessage" role="status" class="readiness-muted">{{ scanMessage }}</p>
  </div>
</template>

<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { getSdkAgentReadiness } from '@/api/agent'
import { triggerSdkCapabilityScan } from '@/api/scanProject'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_PUBLISH,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_PUBLISH,
  PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { SdkAgentReadiness } from '@/types/agent'
import { methodReviewQuery, projectCapabilityWorkspaceLocation } from '@/views/capability/businessCapabilityRoutes'
import MethodRevisionCoverage from '@/views/registry/components/MethodRevisionCoverage.vue'

const props = withDefaults(defineProps<{
  agentId: string
  projectId: number
  projectCode: string
  showAgentLink?: boolean
  showResourceGrantsAction?: boolean
  refreshTrigger?: number
}>(), {
  showAgentLink: true,
  showResourceGrantsAction: false,
})

const emit = defineEmits<{
  'open-resource-grants': [payload: { modelAlias?: string; executorAlias?: string }]
  'loading-change': [loading: boolean]
  'scanning-change': [scanning: boolean]
}>()

const scope = computed(() => ({ projectCode: props.projectCode, projectId: String(props.projectId) }))
function reviewLocation(reference?: string | null) {
  const base = projectCapabilityWorkspaceLocation({ id: props.projectId, projectCode: props.projectCode })
  return { ...base, query: { ...base.query, ...methodReviewQuery(props.projectCode, reference) } }
}
const permitted = (permission: string) => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  permission,
  'PROJECT',
  null,
  props.projectCode,
)
const canReadProject = computed(() => !!platformSessionId.value && permitted(PLATFORM_PERMISSION_READ))
const canRead = computed(() => canReadProject.value && [PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_WORKFLOW_READ].every(permitted))
const canScan = computed(() => permitted(PLATFORM_PERMISSION_WRITE))
const canPublishAgent = computed(() => permitted(PLATFORM_PERMISSION_AGENT_PUBLISH))
const canPublishWorkflow = computed(() => permitted(PLATFORM_PERMISSION_WORKFLOW_PUBLISH))

const detail = ref<SdkAgentReadiness | null>(null)
const loadingDetail = ref(false)
const scanning = ref(false)
const detailError = ref('')
const scanMessage = ref('')
let scopeGeneration = 0
let detailRequest = 0

const labels: Record<string, string> = {
  DRAFT: '待发布',
  CHANGED: '新修订待发布',
  PUBLISHED: '已发布',
  ARCHIVED: '已归档',
  NOT_REGISTERED: '尚未登记',
  ACCEPTED: '契约已就绪',
  PENDING_REVIEW: '契约待接纳',
  NOT_SYNCED: '尚未同步',
  DISABLED: '已停用',
  CONTRACT_MISMATCH: '来源或修订与已接纳契约不匹配',
  INVALID_REFERENCE: '业务方法引用无效',
  UNKNOWN: '暂时无法核对',
  AVAILABLE: '授权和实例已核对',
  GRANT_CHANGED: '授权目标已变更',
  NOT_GRANTED: '项目尚未授权',
  UNAVAILABLE: '实例不可用',
}
const statusLabel = (status: string) => labels[status] || '暂时无法核对'
const configLabel = computed(() => (
  !detail.value?.enabled
    ? '已停用'
    : detail.value.configStatus === 'ACTIVE'
      ? '已发布'
      : statusLabel(detail.value.configStatus)
))
const modelLabel = computed(() => statusLabel(detail.value?.model.status || ''))
const agentReleaseNext = computed(() => (
  detail.value?.configStatus === 'DRAFT'
  && detail.value.model.status === 'AVAILABLE'
  && detail.value.workflows.every(flow => flow.status === 'PUBLISHED' && flow.methods.every(method => method.status === 'ACCEPTED'))
))
const methodPins = computed(() => (detail.value?.workflows || []).flatMap(flow => (
  flow.methods.flatMap(method => (
    method.reference && method.implementationRevision
      ? [{ label: flow.code + ' / ' + method.nodeId, reference: method.reference, revision: method.implementationRevision }]
      : []
  ))
)))
const needsScan = computed(() => detail.value?.workflows.some(flow => flow.methods.some(method => (
  ['NOT_SYNCED', 'CONTRACT_MISMATCH'].includes(method.status)
))))

function setLoading(value: boolean) {
  loadingDetail.value = value
  emit('loading-change', value)
}

function setScanning(value: boolean) {
  scanning.value = value
  emit('scanning-change', value)
}

async function loadDetail() {
  const request = ++detailRequest
  detail.value = null
  detailError.value = ''
  if (!props.agentId || !props.projectId || !props.projectCode || !canRead.value) {
    setLoading(false)
    return
  }
  setLoading(true)
  try {
    const { data } = await getSdkAgentReadiness(props.agentId)
    if (request !== detailRequest) return
    if (
      !data
      || data.agentId !== props.agentId
      || data.projectId !== props.projectId
      || data.projectCode !== props.projectCode
      || !data.model
      || !Array.isArray(data.workflows)
      || data.workflows.some(flow => !Array.isArray(flow.methods))
    ) {
      throw new Error('项目不匹配')
    }
    detail.value = data
  } catch {
    if (request === detailRequest) detailError.value = '暂时无法核对该 Agent 的依赖，请刷新依赖状态。'
  } finally {
    if (request === detailRequest) setLoading(false)
  }
}

async function scan() {
  if (!canScan.value || !needsScan.value || scanning.value) return
  const scope = scopeGeneration
  setScanning(true)
  scanMessage.value = ''
  try {
    const { data } = await triggerSdkCapabilityScan(props.projectId)
    if (scope !== scopeGeneration) return
    if (
      data?.projectId !== props.projectId
      || data.projectCode !== props.projectCode
      || !Number.isSafeInteger(data.capabilityCount)
      || data.capabilityCount < 0
    ) {
      throw new Error('同步结果的项目或能力数量无效。')
    }
    scanMessage.value = `已扫描 ${data.capabilityCount} 个业务方法。`
    await loadDetail()
  } catch {
    if (scope === scopeGeneration) {
      scanMessage.value = '未能确认本次同步结果，请核对业务实例和签名回调，再刷新依赖状态。'
    }
  } finally {
    if (scope === scopeGeneration) setScanning(false)
  }
}

watch(
  () => [props.agentId, props.projectId, props.projectCode, canRead.value, platformSessionId.value],
  () => {
    scopeGeneration++
    scanMessage.value = ''
    setScanning(false)
    void loadDetail()
  },
  { immediate: true, flush: 'sync' },
)

watch(
  () => props.refreshTrigger,
  (next, prev) => {
    if (next !== undefined && next !== prev) {
      void loadDetail()
    }
  },
)

onScopeDispose(() => {
  scopeGeneration++
  detailRequest++
  setLoading(false)
  setScanning(false)
})

defineExpose({ refresh: loadDetail })
</script>

<style scoped>
.sdk-readiness-detail {
  min-width: 0;
}

.asset-line {
  display: flex;
  align-items: center;
  gap: 8px 12px;
  flex-wrap: wrap;
}

.readiness-summary {
  margin-top: 4px;
}

.readiness-muted,
.asset-line > span {
  color: var(--text-secondary);
}

.readiness-error {
  color: var(--status-danger);
}

p {
  margin: 8px 0;
}

code,
a {
  overflow-wrap: anywhere;
}

a {
  color: var(--brand-primary);
}

.dependency-list {
  padding: 0;
  list-style: none;
  margin: 10px 0;
}

.dependency-list > li {
  padding: 10px 0;
  border-top: 1px solid var(--border-glass-edge);
}

.methods {
  margin: 8px 0 0;
  padding-inline-start: 16px;
  border-inline-start: 2px solid var(--border-glass-edge);
}

.methods li + li {
  margin-top: 6px;
}
</style>
