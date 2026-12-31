<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { ArrowRight, Refresh } from '@element-plus/icons-vue'
import { listAiCodingTasks, getAiCodingTask } from '@/api/aiCodingTasks'
import { runSdkAccessCheck } from '@/api/scanProject'
import { platformSessionId } from '@/auth/platformSession'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import type { AiCodingReadinessItem, AiCodingTask } from '@/types/aiCodingTask'
import type { SdkAccessCheckResponse } from '@/types/scanProject'
import { preferredOnboardingTask } from '@/utils/aiCodingPresentation'
import { formatDateTime } from '@/utils/dateTime'
import { sdkAccessCheckStatusLabel as statusLabel, type SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'

const props = defineProps<{
  projectId: number
  projectCode: string
  canWrite: boolean
  refreshTrigger: number
  connection: SdkBusinessConnectionState
  loadingInstances: boolean
}>()
const emit = defineEmits<{ refreshInstances: [] }>()
const labels: Record<string, string> = {
  CODE_READY: '项目注册与配置',
  RUNTIME_READY: '业务系统在线',
  E2E_READY: '登录后对话',
  INSTANCE_HEARTBEAT: '业务系统在线',
  EMBED_CONVERSATION_E2E: '登录后对话',
}
const result = ref<SdkAccessCheckResponse>()
const readiness = ref<AiCodingReadinessItem[]>([])
const checking = ref(false)
const details = ref(false)
const problem = ref('')
let sequence = 0

// Project checks describe the SDK. Login/conversation evidence belongs to the selected onboarding task.
const isConversation = (row: AiCodingReadinessItem) => ['E2E_READY', 'EMBED_CONVERSATION_E2E'].includes(row.key)
const isResourceDiagnostic = (row: AiCodingReadinessItem) => ['SDK_CALLBACK_READY', 'SDK_SYNC_CALLBACK'].includes(row.key)
const rows = computed(() => {
  const data = result.value
  const projectChecks: AiCodingReadinessItem[] = data?.readiness?.length ? data.readiness : data?.checks || []
  const items = projectChecks.filter(item => !isResourceDiagnostic(item))
  if (!items.length) items.push(...readiness.value.filter(item => !isResourceDiagnostic(item)))
  const login = readiness.value.find(isConversation)
  if (login && !items.some(isConversation)) items.push(login)
  // Heartbeats can change between two explicit checks. Keep both cards on the same live reading.
  return items.map(item => {
    if (!['RUNTIME_READY', 'INSTANCE_HEARTBEAT'].includes(item.key)) return item
    const status = { connected: 'PASS', disconnected: 'WARN', unknown: 'PENDING' }[props.connection]
    return { ...item, status }
  })
})

async function loadChecks() {
  const request = ++sequence
  const { projectId, projectCode, canWrite } = props
  if (!projectId || !projectCode || !platformSessionId.value) return
  checking.value = true
  problem.value = ''
  const belongs = (task: AiCodingTask) => task.projectId === projectId && task.projectCode === projectCode
    && task.taskKind === 'PROJECT_ONBOARDING'
  async function readTask() {
    const { data } = await listAiCodingTasks({ projectId, taskKind: 'PROJECT_ONBOARDING', limit: 20 })
    if (request !== sequence) return []
    const task = preferredOnboardingTask(data.filter(belongs))
    if (!task) return []
    const { data: summary } = await getAiCodingTask(task.taskId, 'workbench')
    if (summary.task.taskId !== task.taskId || !belongs(summary.task)) throw new Error('接入任务与当前项目不匹配')
    return summary.readiness || []
  }
  // The POST check requires write permission. Do not run it on the heartbeat timer.
  const [project, task] = await Promise.allSettled([
    canWrite ? runSdkAccessCheck(projectId) : undefined,
    readTask(),
  ])
  if (request !== sequence) return
  const data = project.status === 'fulfilled' ? project.value?.data : null
  result.value = data?.projectId === projectId && data.projectCode === projectCode ? data : undefined
  readiness.value = task.status === 'fulfilled' ? task.value : []
  if (canWrite && !result.value) {
    problem.value = '项目检查结果暂时不可用。' + (readiness.value.length ? '下方显示接入任务的记录。' : '请重新检查。')
  } else if (task.status === 'rejected') {
    problem.value = '暂时无法读取接入任务的验证记录。'
  }
  checking.value = false
}

watch([() => props.projectId, () => props.projectCode, () => props.canWrite, platformSessionId], () => {
  details.value = checking.value = false
  result.value = undefined
  readiness.value = []
  problem.value = ''
  void loadChecks()
}, { immediate: true, flush: 'sync' })
watch(() => props.refreshTrigger, loadChecks)
onScopeDispose(() => { sequence++ })

function recheck() {
  if (checking.value || props.loadingInstances) return
  emit('refreshInstances')
  void loadChecks()
}
function evidenceSource(evidence: unknown) {
  if (typeof evidence === 'string') return evidence
  if (!evidence || typeof evidence !== 'object') return ''
  const { scope, timeKind, observedAt } = evidence as Record<string, unknown>
  const source = scope === 'TASK_WINDOW' ? '当前任务观测窗口' : scope === 'PROJECT' ? '项目范围' : ''
  const event = timeKind === 'LAST_HEARTBEAT' ? '最近心跳' : timeKind === 'LAST_SUCCESSFUL_CALLBACK' ? '最近成功回调' : '记录时间'
  return [source, typeof observedAt === 'string' && observedAt ? event + ' ' + formatDateTime(observedAt) : ''].filter(Boolean).join(' · ')
}
const sections = computed(() => [
  { title: '最近一次项目检查', items: result.value?.readiness },
  { title: '项目检查明细', items: result.value?.checks },
  { title: '接入任务的验证记录', items: readiness.value },
].filter(section => section.items?.length))
</script>

<template>
  <LiquidGlassCard class="runtime-card" source="wallpaper" aria-label="平台接入检查">
    <header>
      <h2>平台接入检查</h2>
      <LiquidGlassButton link :icon="Refresh" :loading="checking" :disabled="loadingInstances" @click="recheck">
        {{ canWrite ? '重新检查' : '刷新记录' }}
      </LiquidGlassButton>
    </header>
    <p v-if="problem" class="runtime-note" role="alert">{{ problem }}</p>
    <ul v-if="rows.length" class="runtime-rows" aria-label="平台检查结果" aria-live="polite" :aria-busy="checking">
      <li v-for="item in rows" :key="item.key">
        <span>{{ labels[item.key] || item.label }}</span>
        <strong class="check-status" :data-status="item.status">{{ statusLabel(item.status) }}</strong>
      </li>
    </ul>
    <p v-else-if="!problem" class="runtime-note" role="status">
      {{ checking ? '正在读取检查结果…' : canWrite ? '暂无检查结果，请重新检查。' : '暂无接入任务的验证记录。请联系有项目写权限的成员检查。' }}
    </p>
    <footer v-if="sections.length">
      <LiquidGlassButton link aria-haspopup="dialog" @click="details = true">
        排查详情 <el-icon><ArrowRight /></el-icon>
      </LiquidGlassButton>
      <small v-if="!canWrite">仅显示接入任务记录和实例状态</small>
      <small v-else-if="!rows.some(isConversation)">如需嵌入助手，请另行验证登录后对话</small>
    </footer>
    <AppDrawer v-model="details" title="接入排查详情" size="min(640px, 100%)" destroy-on-close>
      <section v-for="section in sections" :key="section.title" class="check-group">
        <h3>{{ section.title }}</h3>
        <ul class="runtime-rows">
          <li v-for="item in section.items" :key="item.key">
            <div>
              <strong>{{ item.label }}{{ isResourceDiagnostic(item) ? '（业务资源诊断）' : '' }}</strong>
              <p>{{ item.message }}</p>
              <small v-if="evidenceSource(item.evidence)">{{ evidenceSource(item.evidence) }}</small>
            </div>
            <strong class="check-status" :data-status="item.status">{{ statusLabel(item.status) }}</strong>
          </li>
        </ul>
      </section>
    </AppDrawer>
  </LiquidGlassCard>
</template>

<style scoped lang="scss">
@use '../styles/projectRuntimeCard';

.check-status { color: var(--status-danger); white-space: nowrap; font-size: 13px; }
.check-status[data-status='PASS'] { color: var(--status-success); }
.check-status:is([data-status='PENDING'], [data-status='WARN']) { color: var(--status-warning); }
footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-top: auto;
  padding-top: 10px;
}
footer small { color: var(--text-secondary); }
.check-group + .check-group { margin-top: var(--layout-section-gap); }
.check-group h3 { margin: 0 0 12px; font-size: 16px; color: var(--text-primary); }
.check-group li { align-items: flex-start; padding-block: 12px; overflow-wrap: anywhere; }
.check-group p { margin: 4px 0 0; line-height: 1.6; }
.check-group small { color: var(--text-secondary); }
</style>
