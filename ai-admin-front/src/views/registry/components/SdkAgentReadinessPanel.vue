<template>
  <component
    :is="presentation === 'plain' ? 'section' : LiquidGlassCard"
    v-if="shouldRenderPanel"
    v-bind="containerProps"
    :class="['sdk-readiness', { 'sdk-readiness--plain': presentation === 'plain' }]"
    aria-label="代码 Agent 接入"
  >
    <header>
      <h2 v-if="presentation !== 'plain'">代码 Agent 接入</h2>
      <div class="header-tools">
        <LiquidGlassButton
          v-if="canRead"
          size="small"
          :loading="loadingList || loadingDetail"
          :disabled="scanning"
          @click="loadList"
        >
          刷新依赖状态
        </LiquidGlassButton>
        <LiquidGlassButton
          v-if="canScan && showHeaderResourceGrantsAction"
          size="small"
          @click="emit('open-resource-grants', {})"
        >
          项目资源授权
        </LiquidGlassButton>
      </div>
    </header>
    <SdkAgentRegistrationAttempts
      v-if="canReadAttempts"
      :key="platformSessionId || ''"
      :project-id="projectId"
      :project-code="projectCode"
      :refresh="attemptsRefresh"
      :can-manage-grants="canScan && showResourceGrantsAction"
      :external-items="attemptItems"
      :external-failed="attemptsFailed"
      @open-resource-grants="emit('open-resource-grants', $event)"
    />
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
      <SdkAgentReadinessDetail
        v-if="selected"
        :agent-id="selected"
        :project-id="projectId"
        :project-code="projectCode"
        :show-resource-grants-action="showResourceGrantsAction"
        :refresh-trigger="detailRefreshTick"
        @open-resource-grants="emit('open-resource-grants', $event)"
        @loading-change="loadingDetail = $event"
        @scanning-change="scanning = $event"
      />
    </template>
  </component>
</template>

<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { listAgents } from '@/api/workflow'
import { getPendingAgentRegistrations, type SdkAgentRegistrationAttempt } from '@/api/sdkAgentRegistration'
import {
  hasPlatformResourcePermission,
  PLATFORM_PERMISSION_AGENT_READ,
  PLATFORM_PERMISSION_READ,
  PLATFORM_PERMISSION_WORKFLOW_READ,
  PLATFORM_PERMISSION_WRITE,
} from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import SdkAgentReadinessDetail from '@/components/agent/SdkAgentReadinessDetail.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassSelect } from '@/components/common/liquid-glass'
import type { Agent } from '@/types/agent'
import SdkAgentRegistrationAttempts from './SdkAgentRegistrationAttempts.vue'

const props = withDefaults(defineProps<{
  projectId: number
  projectCode: string
  hideWhenEmpty?: boolean
  presentation?: 'card' | 'plain'
  showResourceGrantsAction?: boolean
  showHeaderResourceGrantsAction?: boolean
  refreshTrigger?: number
}>(), {
  presentation: 'card',
  showResourceGrantsAction: false,
  showHeaderResourceGrantsAction: false,
})

const emit = defineEmits<{
  'open-resource-grants': [payload: { modelAlias?: string; executorAlias?: string }]
}>()

const containerProps = computed(() => (
  props.presentation === 'plain' ? {} : { as: 'section', source: 'wallpaper' as const }
))
const permitted = (permission: string) => hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants,
  permission,
  'PROJECT',
  null,
  props.projectCode,
)
const canReadProject = computed(() => !!platformSessionId.value && permitted(PLATFORM_PERMISSION_READ))
const canReadAttempts = computed(() => canReadProject.value && permitted(PLATFORM_PERMISSION_AGENT_READ))
const canRead = computed(() => canReadProject.value && [PLATFORM_PERMISSION_AGENT_READ, PLATFORM_PERMISSION_WORKFLOW_READ].every(permitted))
const canScan = computed(() => permitted(PLATFORM_PERMISSION_WRITE))

const attemptsRefresh = ref(0)
const attemptItems = ref<SdkAgentRegistrationAttempt[]>([])
const attemptsFailed = ref(false)
const agents = ref<Agent[]>([])
const selected = ref('')
const loadingList = ref(false)
const loadingDetail = ref(false)
const scanning = ref(false)
const listError = ref('')
const detailRefreshTick = ref(0)
let generation = 0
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

async function loadList() {
  attemptsRefresh.value++
  void loadAttempts()
  const request = ++generation
  if (!canRead.value || !props.projectId || !props.projectCode) return
  loadingList.value = true
  listError.value = ''
  try {
    const { data } = await listAgents({ projectId: props.projectId, projectCode: props.projectCode }, { errorFeedback: 'local' })
    if (request !== generation) return
    if (!Array.isArray(data) || data.some(item => item.projectId !== props.projectId || item.projectCode !== props.projectCode)) {
      throw new Error('项目不匹配')
    }
    agents.value = data.filter(agent => agent.definitionAuthority === 'SDK')
    const next = agents.value.some(agent => agent.id === selected.value) ? selected.value : (agents.value[0]?.id || '')
    if (next === selected.value && next) {
      detailRefreshTick.value++
    } else {
      selected.value = next
    }
  } catch {
    if (request === generation) listError.value = '暂时无法读取本项目的代码 Agent，请刷新依赖状态。'
  } finally {
    if (request === generation) loadingList.value = false
  }
}

watch(() => props.refreshTrigger, (next, prev) => {
  if (next !== undefined && next !== prev) void loadList()
})
watch(() => [props.projectId, props.projectCode, canRead.value, canReadAttempts.value, platformSessionId.value], () => {
  selected.value = ''
  agents.value = []
  attemptItems.value = []
  attemptsFailed.value = false
  loadingList.value = false
  loadingDetail.value = false
  scanning.value = false
  listError.value = ''
  void loadList()
}, { immediate: true })
onScopeDispose(() => {
  generation++
  attemptsRequest++
})
</script>

<style scoped>
.sdk-readiness { min-width: 0; padding: var(--space-5, 20px); }
.sdk-readiness--plain { padding: 0; }
header, .header-tools, .asset-line { display: flex; align-items: center; gap: 8px 12px; flex-wrap: wrap; }
header { justify-content: space-between; margin-bottom: 12px; }
.sdk-readiness--plain header { justify-content: flex-end; }
h2 { margin: 0; font-size: 1.05rem; }
p, .asset-line > span { color: var(--text-secondary); }
p { margin: 8px 0; }
code { overflow-wrap: anywhere; }
</style>
