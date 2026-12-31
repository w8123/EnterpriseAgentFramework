<template>
  <div class="plan-workspace">
    <div class="plan-heading">
      <LiquidGlassButton :disabled="saving" @click="leave">返回列表</LiquidGlassButton>
      <h2>{{ detail ? (detail.draftVersion ? '继续编辑草稿' : '编辑计划') : '新建自动化' }}</h2>
      <span>{{ dirty ? '有未保存的更改' : detail ? statusLabel(detail.automation.status) : '尚未启用' }}</span>
      <div class="plan-actions">
        <LiquidGlassButton :disabled="saving" @click="saveAutomation(false)">保存草稿</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!canActivate" @click="saveAutomation(true)">
          {{ detail && detail.automation.status !== 'DRAFT' ? '预览变更' : '预览并启用' }}
        </LiquidGlassButton>
      </div>
    </div>
    <div class="plan-columns">
      <LiquidGlassCard>
        <el-form label-position="top" :disabled="saving" class="editor-form" @submit.prevent>
          <div class="form-grid form-grid--2">
            <el-form-item label="项目" required>
              <el-select
                :model-value="form.projectCode"
                filterable
                placeholder="选择项目"
                :disabled="!!detail"
                @change="onEditorProjectChanged"
              >
                <el-option
                  v-for="project in writableProjectOptions"
                  :key="project.id"
                  :label="projectLabel(project)"
                  :value="project.projectCode"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="目标类型" required>
              <el-radio-group v-model="form.targetType" @change="onTargetTypeChanged">
                <el-radio-button value="AGENT">Agent</el-radio-button>
                <el-radio-button value="WORKFLOW">Workflow</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </div>
          <div class="form-grid form-grid--2">
            <el-form-item label="目标" required>
              <el-select
                v-model="form.targetId"
                filterable
                :loading="targetsLoading"
                :disabled="!form.projectCode"
                placeholder="选择已启用目标"
                @change="onTargetChanged"
              >
                <el-option
                  v-for="target in targetOptions"
                  :key="target.id"
                  :label="`${target.name} / ${target.keySlug}`"
                  :value="target.id"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="发布版本" required>
              <el-select
                v-model="form.targetVersionId"
                :loading="versionsLoading"
                :disabled="!form.targetId"
                placeholder="选择精确版本"
              >
                <el-option
                  v-for="version in versionOptions"
                  :key="version.id"
                  :label="version.label"
                  :value="version.id"
                />
              </el-select>
            </el-form-item>
          </div>
          <LiquidGlassNotice
            v-if="!assetError && form.targetId && !versionsLoading && versionOptions.length === 0"
            type="warning"
            title="该目标没有可用于自动化的已发布版本"
            source="backdrop"
          />

          <LiquidGlassNotice v-if="assetError" :title="assetError" type="error" />
          <el-form-item label="计划名称" required>
            <el-input v-model="form.name" maxlength="128" show-word-limit placeholder="例如每日销售日报" />
          </el-form-item>
          <el-form-item v-if="form.targetType === 'AGENT'" label="问题" required>
            <el-input
              v-model="form.agentMessage"
              type="textarea"
              :rows="3"
              resize="vertical"
              maxlength="4000"
              placeholder="例如：今天有哪些库存预警？"
            />
          </el-form-item>

          <div v-if="form.targetType === 'WORKFLOW' && fields.length" class="form-grid form-grid--2">
            <el-form-item
              v-for="[key, type] of fields"
              :key="key"
              :label="key + ' · ' + type"
              :required="preview?.target.requiredFields?.includes(key)"
            >
              <el-select
                v-if="type === 'boolean'"
                clearable
                :model-value="inputFields[key]"
                @change="updateField(key, $event)"
              >
                <el-option label="是" :value="true" /><el-option label="否" :value="false" />
              </el-select>
              <el-input-number
                v-else-if="['integer', 'number'].includes(type)"
                :model-value="inputFields[key]"
                :precision="type === 'integer' ? 0 : undefined"
                :controls="false"
                @update:model-value="updateField(key, $event)"
              />
              <el-input
                v-else
                :model-value="inputFields[key]"
                clearable
                @update:model-value="updateField(key, $event)"
              />
            </el-form-item>
          </div>
          <details :open="(form.targetType === 'WORKFLOW' && !fields.length) || !!inputError">
            <summary>{{ form.targetType === 'AGENT' ? '附加参数' : '完整输入' }} · JSON</summary>
            <el-form-item :error="inputError">
              <el-input
                v-model="form.inputText"
                type="textarea"
                :rows="4"
                class="json-input"
                @blur="validateInputJson"
              />
              <small>最多 64 KiB。复杂字段在这里填写，请勿保存凭据。</small>
            </el-form-item>
          </details>
          <h3>触发计划</h3>
          <el-form-item label="触发方式" required>
            <el-radio-group v-model="form.triggerType">
              <el-radio-button value="CRON">周期执行</el-radio-button>
              <el-radio-button value="ONCE">单次执行</el-radio-button>
              <el-radio-button value="WEBHOOK">Webhook 事件</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <template v-if="form.triggerType === 'CRON'">
            <div class="form-grid form-grid--3">
              <el-form-item label="重复周期">
                <el-select v-model="cycle" @change="changeCycle">
                  <el-option label="每天" value="daily" /><el-option label="周一至周五" value="weekdays" />
                  <el-option label="每小时" value="hourly" /><el-option label="每 5 分钟" value="frequent" />
                  <el-option label="自定义 Cron" value="custom" />
                </el-select>
              </el-form-item>
              <el-form-item v-if="['daily', 'weekdays'].includes(cycle)" label="触发时间">
                <el-time-picker
                  v-model="time"
                  format="HH:mm"
                  value-format="HH:mm"
                  :clearable="false"
                  @change="changeCycle"
                />
              </el-form-item>
              <el-form-item label="时区">
                <el-select v-model="form.timeZone" filterable allow-create>
                  <el-option v-for="zone in timeZones" :key="zone" :label="zone" :value="zone" />
                </el-select>
              </el-form-item>
            </div>
            <el-form-item v-if="cycle === 'custom'" label="Cron 表达式（秒 分 时 日 月 周）">
              <el-input v-model="form.cronExpression" maxlength="128" />
            </el-form-item>
          </template>
          <template v-else-if="form.triggerType === 'ONCE'">
            <el-form-item label="执行时刻（按浏览器本地时间选择，提交为 UTC）" required>
              <el-date-picker
                v-model="form.fireAt"
                type="datetime"
                placeholder="选择未来时刻"
                :disabled-date="disablePastDate"
                style="width: 100%"
              />
            </el-form-item>
          </template>
          <template v-else>
            <div class="form-grid form-grid--2">
              <el-form-item label="鉴权方式" required>
                <el-select v-model="form.webhookAuthMode">
                  <el-option label="Bearer Token（Authorization / X-Webhook-Secret）" value="BEARER" />
                  <el-option label="HMAC-SHA256 签名（防重放 ±300s）" value="HMAC_SHA256" />
                </el-select>
              </el-form-item>
            </div>
            <el-form-item
              label="Payload 字段映射（可选，每行 targetKey = body.path 或 headers.name）"
              :error="webhookMappingError"
            >
              <el-input
                v-model="form.webhookMappingText"
                type="textarea"
                :rows="4"
                resize="vertical"
                class="json-input"
                spellcheck="false"
                placeholder="orderId = body.order.id&#10;eventSource = headers.x-source"
                @blur="parseWebhookMapping"
              />
            </el-form-item>
            <details>
              <summary>用脱敏 JSON 样例检查映射</summary>
              <el-input v-model="sample" type="textarea" :rows="3" placeholder="仅在当前页面解析 body 路径" />
              <pre>{{ mappingSample }}</pre>
            </details>
            <small>每个事件必须携带唯一的 X-Delivery-Id。重发沿用原标识和正文。新密钥仅在首次签发时显示。</small>
            <small v-if="form.webhookAuthMode === 'HMAC_SHA256'">签名原文为「秒级时间戳.投递标识.原始正文」，仅可映射已签名的正文。</small>
          </template>
          <h3>执行授权</h3>
          <el-radio-group v-model="employeeRequired" aria-label="执行身份">
            <el-radio :value="true">员工委托</el-radio>
            <el-radio :value="false" :disabled="requiresEmployee">服务账号</el-radio>
          </el-radio-group>
          <small v-if="deliversFile">报表只投递到本人在所选系统的定时报表箱。账号换绑后需重新授权。</small>
          <small v-else-if="employeeRequired">仅使用本人在所选系统的员工账号。解绑、换绑或授权失效时停止。</small>
          <small v-else>只使用服务账号，无法代办员工任务。每次执行仍会核验本人在所选系统的权限。</small>
          <el-form-item label="说明（可选）">
            <el-input v-model="form.description" type="textarea" :rows="2" maxlength="1000" />
          </el-form-item>
          <button class="advanced-toggle" type="button" @click="advancedOpen = !advancedOpen">
            <span><strong>高级执行策略</strong><small>错过计划、并发、超时与失败恢复</small></span>
            <el-icon :class="{ rotated: advancedOpen }"><ArrowDown /></el-icon>
          </button>
          <div v-show="advancedOpen" class="advanced-body">
            <div class="form-grid form-grid--3">
              <el-form-item label="错过计划">
                <el-select v-model="form.misfirePolicy">
                  <el-option label="恢复后执行一次" value="FIRE_ONCE" />
                  <el-option label="跳过并留证" value="SKIP" />
                  <el-option label="限量补跑" value="CATCH_UP" />
                </el-select>
              </el-form-item>
              <el-form-item label="宽限秒数">
                <el-input-number
                  v-model="form.misfireGraceSeconds"
                  :min="0"
                  :max="86400"
                  controls-position="right"
                />
              </el-form-item>
              <el-form-item label="最多补跑">
                <el-input-number
                  v-model="form.maxCatchUp"
                  :min="1"
                  :max="100"
                  controls-position="right"
                  :disabled="form.misfirePolicy !== 'CATCH_UP'"
                />
              </el-form-item>
            </div>
            <div class="form-grid form-grid--3">
              <el-form-item label="并发策略">
                <el-select v-model="form.concurrencyPolicy">
                  <el-option label="排队（推荐）" value="QUEUE" />
                  <el-option label="跳过重叠" value="SKIP" />
                  <el-option label="允许并行" value="ALLOW" />
                </el-select>
              </el-form-item>
              <el-form-item label="最大并行数">
                <el-input-number
                  v-model="form.maxConcurrentRuns"
                  :min="1"
                  :max="32"
                  controls-position="right"
                  :disabled="form.concurrencyPolicy !== 'ALLOW'"
                />
              </el-form-item>
              <el-form-item label="超时（秒）">
                <el-input-number v-model="form.timeoutSeconds" :min="10" :max="86400" controls-position="right" />
              </el-form-item>
            </div>
            <div class="form-grid form-grid--3">
              <el-form-item label="最多尝试">
                <el-input-number v-model="form.maxAttempts" :min="1" :max="20" controls-position="right" />
              </el-form-item>
              <el-form-item label="初始退避（秒）">
                <el-input-number
                  v-model="form.initialBackoffSeconds"
                  :min="1"
                  :max="3600"
                  controls-position="right"
                />
              </el-form-item>
              <el-form-item label="最大退避（秒）">
                <el-input-number v-model="form.maxBackoffSeconds" :min="1" :max="86400" controls-position="right" />
              </el-form-item>
            </div>
          </div>
        </el-form>
      </LiquidGlassCard>

      <LiquidGlassCard class="plan-preview">
        <h3>启用前检查</h3>
        <div v-if="detail" class="live">
          <strong
            >{{ statusLabel(detail.automation.status) }} · 计划 v{{ detail.currentVersion?.versionNo }}</strong
          >
          <div>{{ detail.automation.targetName }} · {{ scheduleLabel(detail.automation) }}</div>
          <div>授权人　{{ authorization(detail.automation.authorizedBy) }}</div>
          <div>排队 {{ detail.automation.pendingCount }} 次，执行中 {{ detail.automation.runningCount }} 次</div>
        </div>
        <p v-if="previewError" role="alert" class="problem">{{ previewError }}</p>
        <p v-else-if="!preview">{{ checking ? '正在检查…' : '选定发布版本并填写触发时间后可预览。' }}</p>
        <template v-else>
          <dl>
            <dt>执行目标</dt>
            <dd>{{ preview.target.name }} · {{ releaseLabel }}</dd>
            <dt>新授权人</dt>
            <dd>本人 · {{ authorization(preview.actor) }}</dd>
            <dt>账号检查</dt>
            <dd :class="{ problem: !employeeReady }">{{ identityHint }}</dd>
            <dt>结果去向</dt>
            <dd>{{ preview.target.fileOutput ? '业务系统内 AI 助手的「办公文件 → 定时报表」及运行记录' : '运行记录，其他输出由目标决定' }}</dd>
          </dl>
          <div class="timeline" aria-live="polite">
            <strong>{{
              form.triggerType === 'WEBHOOK' ? '收到经验证的事件时触发' : '接下来触发 · ' + form.timeZone
            }}</strong>
            <div v-for="stamp in form.triggerType === 'WEBHOOK' ? [] : preview.nextFireTimes" :key="stamp">
              {{ formatTime(stamp, form.timeZone) }}
            </div>
            <span v-if="noFuture" class="problem">没有未来触发时间</span>
          </div>
          <p v-if="preview.target.hasInteraction" class="problem">
            目标或依赖需要交互、审批、页面或个人入口，无法启用无人值守运行。
          </p>
          <p v-if="preview.target.fileOutput">文件输出会写入业务系统内 AI 助手的「办公文件 → 定时报表」。若未收到回执，请先核对，系统不会自动重放。</p>
          <small>仅检查配置。每次运行都会重新验证权限，发布新版本不会自动切换。</small>
        </template>
        <p v-if="!enabled" class="problem">调度服务未就绪，当前只能保存草稿。</p>
        <p v-if="saveError" class="problem" role="alert">{{ saveError }}</p>
        <small>保存草稿不影响当前生效计划。</small>
      </LiquidGlassCard>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, h, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { createAutomation, previewAutomation, updateAutomation } from '@/api/automation'
import {
  authorization,
  identityReasonLabel,
  scheduleLabel,
  statusLabel,
  projectLabel,
  formatTime,
  messageOf,
  simpleSchedule,
} from './automationPresentation'
import type { AutomationPreview } from '@/types/automation'
import { listAgentConfigVersions, listAgents, listWorkflowVersions, listWorkflows } from '@/api/workflow'
import type { AgentConfigVersion } from '@/types/agent'
import type {
  AutomationConcurrencyPolicy,
  AutomationDetail,
  AutomationMisfirePolicy,
  AutomationTargetType,
  AutomationTriggerType,
  AutomationUpsertCommand,
  AutomationWebhookAuthMode,
} from '@/types/automation'
import type { Agent, WorkflowVersion, WorkflowWorkingCopy } from '@/types/workflow'
import type { ScanProject } from '@/types/scanProject'

const props = defineProps<{
  detail?: AutomationDetail
  enabled: boolean
  project: string
  projects: ScanProject[]
  seed?: { type: AutomationTargetType; id: string; versionId?: number }
}>()
const emit = defineEmits<{ cancel: []; saved: [detail: AutomationDetail] }>()
const writableProjectOptions = computed(() => props.projects)
const canWriteAutomation = (code: string) => props.projects.some((p) => p.projectCode === code)
const detail = props.detail
const saving = ref(false)
const assetError = ref('')
const saveError = ref('')
const sample = ref('')
const cycle = ref('daily')
const time = ref('09:00')
const checking = ref(false)
const preview = ref<AutomationPreview>()
const previewError = ref('')
let alive = true
interface TargetOption {
  id: string
  keySlug: string
  name: string
}

interface VersionOption {
  id: number
  label: string
}

let targetsReqSeq = 0
let versionsReqSeq = 0
const targetsLoading = ref(false)
const versionsLoading = ref(false)
const advancedOpen = ref(false)
const targetOptions = ref<TargetOption[]>([])
const versionOptions = ref<VersionOption[]>([])
const inputError = ref('')
const webhookMappingError = ref('')
const form = reactive({
  name: '',
  description: '',
  projectCode: '',
  targetType: 'AGENT' as AutomationTargetType,
  targetId: '',
  targetVersionId: undefined as number | undefined,
  triggerType: 'CRON' as AutomationTriggerType,
  cronExpression: '0 0 9 * * *',
  fireAt: null as Date | null,
  timeZone: 'Asia/Shanghai',
  misfirePolicy: 'FIRE_ONCE' as AutomationMisfirePolicy,
  misfireGraceSeconds: 60,
  maxCatchUp: 10,
  concurrencyPolicy: 'QUEUE' as AutomationConcurrencyPolicy,
  maxConcurrentRuns: 1,
  timeoutSeconds: 900,
  maxAttempts: 3,
  initialBackoffSeconds: 10,
  maxBackoffSeconds: 300,
  inputText: '{}',
  agentMessage: '',
  webhookAuthMode: 'BEARER' as AutomationWebhookAuthMode,
  webhookMappingText: '',
  requireEmployee: true,
  expectedRevision: undefined as number | undefined,
})

const timeZones = ['Asia/Shanghai', 'UTC', 'Asia/Tokyo', 'Europe/London', 'America/New_York']

form.projectCode = props.project
if (detail) {
  const data = detail
  const version = data.draftVersion || data.currentVersion!
  Object.assign(form, {
    name: data.draftName ?? data.automation.name,
    description: (data.draftVersion ? data.draftDescription : data.automation.description) || '',
    projectCode: data.automation.projectCode || '',
    targetType: version.targetType,
    targetId: version.targetId,
    targetVersionId: version.targetVersionId,
    triggerType: version.triggerType,
    cronExpression: version.cronExpression || '',
    fireAt: version.fireAt ? new Date(version.fireAt) : null,
    timeZone: version.timeZone,
    misfirePolicy: version.misfirePolicy,
    misfireGraceSeconds: version.misfireGraceSeconds,
    maxCatchUp: version.maxCatchUp,
    concurrencyPolicy: version.concurrencyPolicy,
    maxConcurrentRuns: version.maxConcurrentRuns,
    timeoutSeconds: version.timeoutSeconds,
    maxAttempts: version.maxAttempts,
    initialBackoffSeconds: version.initialBackoffSeconds,
    maxBackoffSeconds: version.maxBackoffSeconds,
    ...splitAgentMessage(version.targetType, version.input),
    webhookAuthMode: version.webhook?.authMode || 'BEARER',
    webhookMappingText: formatWebhookMapping(version.webhook?.payloadMapping),
    requireEmployee: !!version.requireEmployee,
    expectedRevision: data.automation.revision,
  })

  const simple = simpleSchedule(form.cronExpression)
  cycle.value = simple?.cycle ?? 'custom'
  if (simple) time.value = simple.time
} else if (props.seed) {
  form.targetType = props.seed.type
  form.targetId = props.seed.id
  form.targetVersionId = props.seed.versionId
}

function changeCycle() {
  if (cycle.value === 'custom') return
  if (!time.value) {
    form.cronExpression = ''
    return
  }
  const [h, m] = time.value.split(':').map(Number)
  form.cronExpression =
    cycle.value === 'hourly'
      ? '0 0 * * * *'
      : cycle.value === 'frequent'
        ? '0 */5 * * * *'
        : ['0', m, h, '*', '*', cycle.value === 'daily' ? '*' : 'MON-FRI'].join(' ')
}
const baseline = ref(JSON.stringify(form))
const dirty = computed(() => baseline.value !== JSON.stringify(form))
async function mayLeave() {
  if (saving.value) return false
  if (!dirty.value) return true
  return ElMessageBox.confirm('未保存的内容会丢失。', '放弃更改？', {
    confirmButtonText: '放弃更改',
    cancelButtonText: '继续编辑',
  }).then(
    () => true,
    () => false,
  )
}
async function leave() {
  if (await mayLeave()) emit('cancel')
}
onBeforeRouteLeave(mayLeave)
onBeforeRouteUpdate(mayLeave)
function protect(event: BeforeUnloadEvent) {
  if (dirty.value) {
    event.preventDefault()
    event.returnValue = ''
  }
}
onMounted(async () => {
  window.addEventListener('beforeunload', protect)
  await loadTargetAssets(form.projectCode, false)
  if (alive && form.targetId) await loadTargetVersions(false)
})
onBeforeUnmount(() => {
  alive = false
  targetsReqSeq++
  versionsReqSeq++
  window.removeEventListener('beforeunload', protect)
})
const releaseLabel = computed(
  () => versionOptions.value.find((v) => v.id === form.targetVersionId)?.label || '#' + form.targetVersionId,
)
const employeeReady = computed(() =>
  preview.value?.identityStatus === (employeeRequired.value ? 'RESOLVED' : 'SERVICE_AUTHORIZED'),
)
const deliversFile = computed(() => preview.value?.target.fileOutput === true)
const requiresEmployee = computed(() => deliversFile.value || preview.value?.target.employeeOnly === true)
const employeeRequired = computed({
  get: () => requiresEmployee.value || form.requireEmployee,
  set: (value: boolean) => {
    if (!requiresEmployee.value) form.requireEmployee = value
  },
})
const identityHint = computed(() => identityReasonLabel(preview.value?.identityStatus))
const noFuture = computed(() => form.triggerType !== 'WEBHOOK' && !preview.value?.nextFireTimes.length)
const canActivate = computed(
  () =>
    props.enabled &&
    preview.value?.engineReady &&
    !noFuture.value &&
    !checking.value &&
    !assetError.value &&
    !versionsLoading.value &&
    !targetsLoading.value &&
    !preview.value.target.hasInteraction &&
    employeeReady.value,
)
const schedule = computed(() => ({
  type: form.triggerType,
  cronExpression: form.triggerType === 'CRON' ? form.cronExpression.trim() : undefined,
  fireAt: form.triggerType === 'ONCE' && form.fireAt ? form.fireAt.toISOString() : undefined,
  timeZone: form.timeZone,
  misfirePolicy: form.misfirePolicy,
  misfireGraceSeconds: form.misfireGraceSeconds,
  maxCatchUp: form.maxCatchUp,
}))
watch(
  () => [form.projectCode, form.targetType, form.targetId, form.targetVersionId, schedule.value, form.requireEmployee],
  (_, __, clean) => {
    preview.value = undefined
    previewError.value = ''
    checking.value = false
    if (
      !form.targetVersionId ||
      !form.targetId ||
      !form.projectCode ||
      (form.triggerType === 'ONCE' && !form.fireAt)
    )
      return
    const target = { type: form.targetType, id: form.targetId, versionId: form.targetVersionId }
    const projectCode = form.projectCode
    const projectId = props.projects.find((p) => p.projectCode === projectCode)?.id
    let cancelled = false
    checking.value = true
    const timer = setTimeout(async () => {
      try {
        const { data } = await previewAutomation({ target, projectCode, projectId, schedule: schedule.value,
          executionPolicy: { requireEmployee: form.requireEmployee } })
        if (!cancelled) preview.value = data
      } catch (e) {
        if (!cancelled) previewError.value = messageOf(e, '检查失败，请核对发布版本和触发计划')
      } finally {
        if (!cancelled) checking.value = false
      }
    }, 240)
    clean(() => {
      cancelled = true
      clearTimeout(timer)
    })
  },
  { immediate: true, flush: 'sync' },
)
const fields = computed(() =>
  Object.entries(preview.value?.target.inputFields ?? {}).filter(([, type]) =>
    ['integer', 'number', 'string', 'boolean'].includes(type),
  ),
)
const inputFields = computed(() => {
  try {
    return JSON.parse(form.inputText || '{}') ?? {}
  } catch {
    return {}
  }
})
function updateField(key: string, value: unknown) {
  const input = parseInputJson()
  if (!input) return
  if (value == null || value === '') delete input[key]
  else Object.defineProperty(input, key, { value, enumerable: true, configurable: true })
  form.inputText = JSON.stringify(input, null, 2)
}
const mappingSample = computed(() => {
  if (!sample.value.trim()) return '输入样例后展示映射结果。请求头在收件时解析。'
  try {
    const body = JSON.parse(sample.value)
    const mapping = readWebhookMapping()
    if (!mapping.values) return mapping.error
    return Object.entries(mapping.values)
      .filter(([, path]) => path === 'body' || path.startsWith('body.'))
      .map(([key, path]) => {
        const value = path
          .split('.')
          .slice(1)
          .reduce((obj, k) => (obj && Object.prototype.hasOwnProperty.call(obj, k) ? obj[k] : undefined), body)
        return key + ' → ' + (JSON.stringify(value) ?? '未找到')
      })
      .filter(Boolean)
      .join('\n')
  } catch {
    return '样例 JSON 格式不正确'
  }
})

async function onEditorProjectChanged(project: string) {
  if (detail || !canWriteAutomation(project) || project === form.projectCode) return
  if (
    form.targetId ||
    form.agentMessage ||
    form.inputText.trim() !== '{}' ||
    form.webhookMappingText ||
    sample.value
  ) {
    const confirmed = await ElMessageBox.confirm('切换项目会清空执行目标、输入和事件映射。', '切换项目？', {
      confirmButtonText: '切换项目',
      cancelButtonText: '保留当前配置',
    }).then(
      () => true,
      () => false,
    )
    if (!confirmed || !alive || saving.value) return
  }
  form.projectCode = project
  form.inputText = '{}'
  form.agentMessage = ''
  form.webhookMappingText = ''
  sample.value = ''
  versionsReqSeq++
  versionsLoading.value = false
  versionOptions.value = []
  form.targetId = ''
  form.targetVersionId = undefined
  await loadTargetAssets(form.projectCode, true)
}

async function onTargetTypeChanged() {
  versionsReqSeq++
  versionsLoading.value = false
  versionOptions.value = []
  form.targetId = ''
  form.targetVersionId = undefined
  await loadTargetAssets(form.projectCode, true)
}

async function onTargetChanged() {
  form.targetVersionId = undefined
  if (!form.name.trim()) form.name = targetOptions.value.find((t) => t.id === form.targetId)?.name || ''
  await loadTargetVersions(true)
}

async function loadTargetAssets(projectCode: string, clearSelection: boolean) {
  if (!projectCode) {
    targetsReqSeq += 1
    targetsLoading.value = false
    targetOptions.value = []
    return
  }
  assetError.value = ''
  targetOptions.value = []
  const seq = ++targetsReqSeq
  const targetTypeSnapshot = form.targetType
  targetsLoading.value = true
  try {
    if (targetTypeSnapshot === 'AGENT') {
      const { data } = await listAgents({ projectCode })
      if (seq !== targetsReqSeq) return
      targetOptions.value = (Array.isArray(data) ? data : [])
        .filter((item: Agent) => item.enabled !== false)
        .map((item: Agent) => ({ id: item.id, keySlug: item.keySlug, name: item.name }))
    } else {
      const { data } = await listWorkflows({ projectCode, status: 'ACTIVE' })
      if (seq !== targetsReqSeq) return
      targetOptions.value = (Array.isArray(data) ? data : [])
        .filter((item: WorkflowWorkingCopy) => item.status === 'ACTIVE')
        .map((item: WorkflowWorkingCopy) => ({ id: item.id, keySlug: item.keySlug, name: item.name }))
    }
    if (clearSelection && !targetOptions.value.some((item) => item.id === form.targetId)) {
      form.targetId = ''
      form.targetVersionId = undefined
      versionOptions.value = []
    }
  } catch {
    if (seq === targetsReqSeq) assetError.value = '目标加载失败，请核对项目权限或重新选择项目。'
  } finally {
    if (seq === targetsReqSeq) targetsLoading.value = false
  }
}

async function loadTargetVersions(clearSelection: boolean) {
  const targetIdSnapshot = form.targetId
  if (!targetIdSnapshot) {
    versionsReqSeq += 1
    versionsLoading.value = false
    versionOptions.value = []
    return
  }
  versionOptions.value = []
  assetError.value = ''
  const seq = ++versionsReqSeq
  const targetTypeSnapshot = form.targetType
  versionsLoading.value = true
  try {
    if (targetTypeSnapshot === 'AGENT') {
      const { data } = await listAgentConfigVersions(targetIdSnapshot)
      if (seq !== versionsReqSeq || form.targetId !== targetIdSnapshot) return
      versionOptions.value = (Array.isArray(data) ? data : [])
        .filter((item: AgentConfigVersion) => ['ACTIVE', 'ARCHIVED'].includes(item.status))
        .map((item: AgentConfigVersion) => ({
          id: item.id,
          label: `v${item.versionNo} · ${item.status === 'ACTIVE' ? '当前发布' : '历史发布'}${item.publishedAt ? ` · ${formatTime(item.publishedAt)}` : ''}`,
        }))
    } else {
      const { data } = await listWorkflowVersions(targetIdSnapshot)
      if (seq !== versionsReqSeq || form.targetId !== targetIdSnapshot) return
      versionOptions.value = (Array.isArray(data) ? data : [])
        .filter((item: WorkflowVersion) => ['ACTIVE', 'RETIRED'].includes(String(item.status || '').toUpperCase()))
        .map((item: WorkflowVersion) => ({
          id: item.id,
          label: `${item.version} · ${item.status === 'ACTIVE' ? '当前发布' : '历史发布'}${item.publishedAt ? ` · ${formatTime(item.publishedAt)}` : ''}`,
        }))
    }
    if (clearSelection && !versionOptions.value.some((item) => item.id === form.targetVersionId)) {
      form.targetVersionId = undefined
    }
  } catch {
    if (seq === versionsReqSeq) assetError.value = '版本加载失败，请核对权限或重新选择目标。'
  } finally {
    if (seq === versionsReqSeq) versionsLoading.value = false
  }
}

function parseInputJson(): Record<string, unknown> | null {
  inputError.value = ''
  try {
    const value = JSON.parse(form.inputText || '{}')
    if (!value || Array.isArray(value) || typeof value !== 'object') {
      inputError.value = '输入必须是 JSON 对象'
      return null
    }
    return value as Record<string, unknown>
  } catch {
    inputError.value = 'JSON 格式不正确'
    return null
  }
}

/** Agent 自动化的输入就是一次提问：把 message 拆到「问题」框，其余字段留在附加参数里。 */
function splitAgentMessage(targetType: AutomationTargetType, input?: Record<string, unknown>) {
  const value = { ...(input || {}) }
  if (targetType !== 'AGENT') return { inputText: JSON.stringify(value, null, 2), agentMessage: '' }
  const message = typeof value.message === 'string' ? value.message : ''
  delete value.message
  return { inputText: JSON.stringify(value, null, 2), agentMessage: message }
}

function validateInputJson() {
  parseInputJson()
}

function formatWebhookMapping(mapping?: Record<string, string>) {
  if (!mapping || Object.keys(mapping).length === 0) return ''
  return Object.entries(mapping)
    .map(([k, v]) => `${k} = ${v}`)
    .join('\n')
}

function parseWebhookMapping() {
  const { values, error } = readWebhookMapping()
  webhookMappingError.value = error
  return values
}

function readWebhookMapping(): { values: Record<string, string> | null; error: string } {
  const raw = form.webhookMappingText.trim()
  if (!raw) return { values: {}, error: '' }
  const result: Record<string, string> = Object.create(null)
  for (const rawLine of raw.split(/\r?\n/)) {
    const line = rawLine.trim()
    if (!line || line.startsWith('#')) continue
    const idx = line.indexOf('=')
    if (idx <= 0) {
      return { values: null, error: `映射行格式应为 targetKey = body.path：${line}` }
    }
    const key = line.slice(0, idx).trim()
    const path = line.slice(idx + 1).trim()
    if (!/^[A-Za-z0-9_.-]{1,64}$/.test(key)) {
      return { values: null, error: `目标字段名不合法：${key}` }
    }
    if (path !== 'body' && !path.startsWith('body.') && !path.startsWith('headers.')) {
      return { values: null, error: `源路径必须以 body、body. 或 headers. 开头：${path}` }
    }
    if (form.webhookAuthMode === 'HMAC_SHA256' && path.startsWith('headers.')) {
      return { values: null, error: 'HMAC 签名仅支持映射已签名正文' }
    }
    result[key] = path
  }
  return { values: result, error: '' }
}

function disablePastDate(date: Date) {
  return date.getTime() < Date.now() - 86_400_000
}

async function saveAutomation(activate: boolean) {
  if (saving.value || (activate && !canActivate.value)) return
  if (!form.name.trim()) return ElMessage.warning('请填写名称')
  if (!form.projectCode) return ElMessage.warning('请选择项目')
  if (!canWriteAutomation(form.projectCode)) {
    return ElMessage.warning('当前账号没有该项目的自动化写权限')
  }
  if (!form.targetId || !form.targetVersionId) return ElMessage.warning('请选择目标和精确发布版本')
  if (form.triggerType === 'CRON' && !form.cronExpression.trim()) return ElMessage.warning('请填写 CRON')
  if (form.triggerType === 'ONCE' && (!form.fireAt || form.fireAt.getTime() <= Date.now())) {
    return ElMessage.warning('请选择未来的单次执行时刻')
  }
  if (form.maxBackoffSeconds < form.initialBackoffSeconds) {
    return ElMessage.warning('最大退避不能小于初始退避')
  }
  const extraInput = parseInputJson()
  if (!extraInput) return
  const webhookMapping = form.triggerType === 'WEBHOOK' ? parseWebhookMapping() : {}
  if (form.triggerType === 'WEBHOOK' && !webhookMapping) return
  if (activate && form.targetType === 'AGENT' && !form.agentMessage.trim() && !webhookMapping?.message) {
    return ElMessage.warning('请填写每次执行时发给 Agent 的问题')
  }
  const input = form.targetType === 'AGENT' ? { ...extraInput, message: form.agentMessage.trim() } : extraInput
  const project = props.projects.find((item) => item.projectCode === form.projectCode)
  const payload: AutomationUpsertCommand = {
    name: form.name.trim(),
    description: form.description.trim() || undefined,
    projectId: project?.id,
    projectCode: form.projectCode,
    expectedRevision: form.expectedRevision,
    activate,
    draftVersionId: detail?.draftVersion?.id,
    target: { type: form.targetType, id: form.targetId, versionId: form.targetVersionId },
    schedule: schedule.value,
    executionPolicy: {
      requireEmployee: employeeRequired.value,
      concurrencyPolicy: form.concurrencyPolicy,
      maxConcurrentRuns: form.concurrencyPolicy === 'ALLOW' ? form.maxConcurrentRuns : 1,
      timeoutSeconds: form.timeoutSeconds,
      maxAttempts: form.maxAttempts,
      initialBackoffSeconds: form.initialBackoffSeconds,
      maxBackoffSeconds: form.maxBackoffSeconds,
    },
    input,
    webhook:
      form.triggerType === 'WEBHOOK'
        ? {
            authMode: form.webhookAuthMode,
            payloadMapping: webhookMapping || {},
          }
        : undefined,
  }

  saving.value = true
  saveError.value = ''
  const snapshot = JSON.stringify(form)
  try {
    if (activate) {
      const previous = detail?.automation
      const transfer = previous?.authorizedBy && previous.authorizedBy !== preview.value?.actor
      const original = detail?.currentVersion
      const changedInput = original && JSON.stringify(original.input) !== JSON.stringify(input)
      const newSchedule = form.triggerType === 'CRON' ? form.cronExpression + ' · ' + form.timeZone
        : form.triggerType === 'WEBHOOK' ? 'Webhook · ' + form.webhookAuthMode : '单次触发'
      const lines = [
        previous ? '原计划：' + previous.name + ' · ' + (previous.targetName || previous.targetId)
          + ' · ' + (previous.targetVersion || previous.targetVersionId) + ' · ' + scheduleLabel(previous) : '',
        '新计划：' + form.name + ' · ' + preview.value?.target.name + ' · ' + releaseLabel.value,
        '触发规则：' + newSchedule,
        changedInput ? '运行输入已更改，请核对填写的参数。' : '',
        original && JSON.stringify(original.webhook?.payloadMapping || {}) !== JSON.stringify(webhookMapping || {})
          ? '事件字段映射已更改。' : '',
        '下一次：' +
          (form.triggerType === 'WEBHOOK'
            ? '收到事件时'
            : formatTime(preview.value?.nextFireTimes[0], form.timeZone)),
        '执行授权：' +
          (transfer ? authorization(previous?.authorizedBy) + ' → ' : '') +
          '本人 · ' +
          authorization(preview.value?.actor),
        employeeRequired.value ? '委托当前员工账号，解绑或换绑后停止。' : '仅允许服务账号执行，授权失效时停止。',
        previous && previous.status !== 'DRAFT'
          ? '当前排队 ' + previous.pendingCount + ' 次，执行中 ' + previous.runningCount + ' 次。旧定时实例将取消，更换目标版本或执行授权会阻止未开始的旧事件。'
          : '',
      ].filter(Boolean)
      const confirmed = await ElMessageBox.confirm(
        h('div', { style: { overflowWrap: 'anywhere', lineHeight: '1.8' } }, lines.map(line => h('div', line))),
        detail ? '核对变更影响' : '确认启用计划', {
        confirmButtonText: transfer ? '以本人身份重新授权并启用' : '确认启用',
        cancelButtonText: '继续编辑',
        type: 'warning',
      }).then(
        () => true,
        () => false,
      )
      if (!confirmed || !alive || snapshot !== JSON.stringify(form) || !canActivate.value) return
      payload.reauthorize = !!transfer
    }
    if (!canWriteAutomation(payload.projectCode)) return
    const { data } = detail
      ? await updateAutomation(detail.automation.automationKey, payload)
      : await createAutomation(payload)
    if (!alive) return
    baseline.value = snapshot
    ElMessage.success(activate ? '计划已启用' : '已保存草稿，未改变调度')
    emit('saved', data)
  } catch (e) {
    saveError.value = messageOf(e, '未能保存，请核对权限和版本，保留输入再重试。')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.plan-workspace {
  flex: none;
  width: 100%;
  container: plan / inline-size;
}
.plan-heading,
.plan-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.plan-heading {
  margin: 4px 0 16px;
}
.plan-heading h2 {
  font-size: 21px;
  margin: 0;
  color: var(--text-primary);
}
.plan-heading span,
small,
dt,
.live div {
  color: var(--text-muted);
  font-size: 13px;
}
.plan-columns {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(310px, 31%);
  align-items: start;
  gap: var(--layout-panel-padding);
}
.plan-preview {
  position: sticky;
  top: 0;
  display: grid;
  gap: 14px;
  line-height: 1.65;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.plan-preview h3,
.plan-preview p,
dl,
dd {
  margin: 0;
}
.plan-preview h3,
.editor-form h3 {
  font-size: 16px;
  margin: 0;
}
.plan-preview dl {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 10px 16px;
}
.timeline,
.live {
  background: var(--surface-glass-inset);
  border-radius: var(--radius-md);
  padding: 14px;
}
.timeline {
  font-variant-numeric: tabular-nums;
  line-height: 1.9;
  border-inline-start: 3px solid var(--brand-primary);
}
.problem {
  color: var(--status-danger);
}
.plan-actions {
  margin-inline-start: auto;
}
.editor-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
}
.editor-form :deep(.el-form-item) {
  margin-bottom: 0;
  min-width: 0;
}
.editor-form :deep(.el-form-item__error) {
  position: static;
}
.editor-form :deep(.el-date-editor),
.editor-form :deep(.el-input-number) {
  width: 100%;
}
.editor-form :deep(.el-checkbox__label) {
  white-space: normal;
}
.editor-form :deep(.el-radio-group) {
  flex-wrap: wrap;
  row-gap: 6px;
}
.editor-form summary {
  color: var(--text-link);
  cursor: pointer;
  font-size: 14px;
}
.editor-form details[open] summary {
  margin-bottom: 10px;
}
.editor-form pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.form-grid {
  display: grid;
  gap: 14px;
}
.form-grid--2 {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.form-grid--3 {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}
.form-grid :deep(.el-input-number),
.form-grid :deep(.el-select) {
  width: 100%;
}
.advanced-toggle {
  width: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--text-primary);
  display: flex;
  align-items: center;
  justify-content: space-between;
  cursor: pointer;
  text-align: left;
}

.advanced-toggle .el-icon {
  transition: transform 160ms ease;
}
.advanced-toggle .el-icon.rotated {
  transform: rotate(180deg);
}
.advanced-body {
  margin-top: 18px;
}
.json-input :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 13px;
}

@container plan (max-width: 840px) {
  .plan-columns {
    grid-template-columns: minmax(0, 1fr);
  }
  .plan-preview {
    position: static;
  }
}
@container plan (max-width: 560px) {
  .form-grid--2,
  .form-grid--3 {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-height: 680px) {
  .plan-preview {
    position: static;
  }
}
</style>
