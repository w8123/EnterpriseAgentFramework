<template>
  <AppDrawer
    :model-value="true"
    :before-close="beforeClose"
    @update:model-value="close"
    title="运行记录与接入设置"
    size="min(920px, 96vw)"
    destroy-on-close
    class="history-drawer"
  >
    <template v-if="selectedDetail">
      <div class="history-hero">
        <div>
          <div class="history-title-row">
            <h3>{{ selectedDetail.automation.name }}</h3>
            <el-tag :type="statusTone(selectedDetail.automation.status)">
              {{ statusLabel(selectedDetail.automation.status) }}
            </el-tag>
          </div>
          <p>
            {{ selectedDetail.automation.projectCode }} · {{ selectedDetail.automation.targetName }} ·
            {{ selectedDetail.automation.targetVersion || selectedDetail.automation.targetVersionId }} · 计划 v{{
              selectedDetail.currentVersion?.versionNo || '-'
            }}
          </p>
        </div>
        <div class="history-actions">
          <el-tag v-if="occurrence" closable @close="showAll">运行 #{{ occurrence }}</el-tag>
          <el-select
            v-else
            v-model="historyStatus"
            clearable
            placeholder="全部状态"
            style="width: 130px"
            @change="filterHistory"
          >
            <el-option
              v-for="status in occurrenceStatuses"
              :key="status"
              :label="occurrenceStatusLabel(status)"
              :value="status"
            />
          </el-select>
          <el-button :icon="Refresh" :loading="historyLoading" @click="loadHistory">刷新</el-button>
        </div>
      </div>

      <div class="policy-strip">
        <span><b>触发</b>{{ triggerTypeLabel(selectedDetail.currentVersion?.triggerType) }}</span>
        <span v-if="selectedDetail.currentVersion?.triggerType !== 'WEBHOOK'">
          <b>时区</b>{{ selectedDetail.currentVersion?.timeZone }}
        </span>
        <span v-if="selectedDetail.currentVersion?.triggerType !== 'WEBHOOK'">
          <b>错过计划</b>{{ misfireLabel(selectedDetail.currentVersion?.misfirePolicy) }}
        </span>
        <span v-if="selectedDetail.currentVersion?.webhook">
          <b>鉴权</b>{{ selectedDetail.currentVersion.webhook.authMode }}
        </span>
        <span><b>并发</b>{{ concurrencyLabel(selectedDetail.currentVersion?.concurrencyPolicy) }}</span>
        <span><b>最多尝试</b>{{ selectedDetail.currentVersion?.maxAttempts || 0 }} 次</span>
        <span><b>授权人</b>{{ authorization(selectedDetail.automation.authorizedBy) }}</span>
      </div>

      <details
        v-if="selectedDetail.currentVersion?.webhook"
        class="webhook-detail-panel"
        :open="!!revealedWebhookSecret"
      >
        <summary>Webhook 接入设置</summary>
        <div class="webhook-detail-head">
          <div>
            <strong>入站 Webhook 接入地址</strong>
            <span class="webhook-hint-meta">
              摘要：<code>{{ selectedDetail.currentVersion.webhook.secretHint || 'whsec_***' }}</code>
            </span>
          </div>
          <div class="webhook-detail-actions">
            <LiquidGlassButton
              size="small"
              @click="copyText(fullWebhookUrl(selectedDetail.currentVersion.webhook.endpointPath), 'Webhook 地址')"
            >
              复制地址
            </LiquidGlassButton>
            <LiquidGlassButton
              v-if="writable && selectedDetail.automation.status !== 'ARCHIVED'"
              size="small"
              type="warning"
              :loading="rotatingWebhook"
              @click="handleRotateWebhookSecret"
            >
              重置密钥
            </LiquidGlassButton>
          </div>
        </div>
        <code class="webhook-url-line"
          >POST {{ fullWebhookUrl(selectedDetail.currentVersion.webhook.endpointPath) }}</code
        >
        <div v-if="revealedWebhookSecret" class="webhook-secret-reveal" role="alert">
          <strong>请立即保存本次生成的明文 Webhook 密钥（关闭抽屉后不再显示）：</strong>
          <div class="webhook-secret-row">
            <el-input :model-value="revealedWebhookSecret" readonly size="small" class="json-input" />
            <LiquidGlassButton size="small" type="primary" @click="copyText(revealedWebhookSecret, 'Webhook 密钥')">
              复制密钥
            </LiquidGlassButton>
            <LiquidGlassButton size="small" @click="revealedWebhookSecret = null">我已保存</LiquidGlassButton>
          </div>
        </div>
      </details>

      <LiquidGlassNotice
        v-if="selectedDetail.automation.reviewCount"
        type="warning"
        title="有运行结果待核对。请向收件人或业务系统核实，记录依据后关闭待办，不会再次执行。"
      />
      <LiquidGlassNotice v-if="historyLoadError" type="error" :title="historyLoadError" source="backdrop">
        <template #actions>
          <LiquidGlassButton size="small" :loading="historyLoading" @click="loadHistory">重试</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <el-table v-if="!historyLoadError" v-loading="historyLoading" :data="history" class="history-table" stripe>
        <el-table-column type="expand" width="40">
          <template #default="{ row }">
            <div class="attempt-panel">
              <p>
                计划 v{{ pinned(row)?.versionNo || '—' }} ·
                {{ pinned(row)?.targetSnapshot.name || pinned(row)?.targetId }} · 目标版本
                {{ pinned(row)?.targetSnapshot.version || '#' + pinned(row)?.targetVersionId }}
                · {{ authorization(pinned(row)?.authorizedBy) }}
              </p>
              <div v-for="receipt in row.deliveries" :key="receipt.id" class="delivery-record">
                <strong>定时报表箱 · {{ authorization(receipt.recipient) }}</strong>
                <span>交付单 {{ receipt.id.slice(0, 12) }} · 已提交 {{ receipt.attempts }} 次</span>
                <span>{{ deliveryLabel(receipt) }}</span>
                <el-button
                  v-if="mayResend(receipt)"
                  type="primary"
                  :disabled="busy || rotatingWebhook"
                  size="small"
                  plain
                  @click="operate('delivery', row, receipt)"
                >仅重试这份报表</el-button>
              </div>
              <div v-if="row.attempts?.length" class="attempt-list">
                <div v-for="attempt in row.attempts" :key="attempt.id" class="attempt-item">
                  <span class="attempt-index">#{{ attempt.attemptNo }}</span>
                  <el-tag size="small" :type="occurrenceTone(attempt.status)">{{
                    occurrenceStatusLabel(attempt.status)
                  }}</el-tag>
                  <span
                    >{{ formatTime(attempt.startedAt, pinned(row)?.timeZone || detailTimeZone) }} →
                    {{ formatTime(attempt.endedAt, pinned(row)?.timeZone || detailTimeZone) }}</span
                  >
                  <span class="attempt-worker">
                    {{ identityLabel(attempt.identityMode) }}
                    <template v-if="attempt.identityReason && attempt.identityReason !== 'RESOLVED'">
                      · {{ identityReasonLabel(attempt.identityReason) }}
                    </template>
                  </span>
                  <button
                    v-if="attempt.traceId && canTrace"
                    type="button"
                    class="trace-link"
                    @click="openTrace(attempt.traceId)"
                  >
                    查看 Trace
                  </button>
                  <p v-if="attempt.errorCode || attempt.errorMessage" class="attempt-error">
                    {{ executionError(attempt.errorCode, attempt.errorMessage) }}
                  </p>
                </div>
              </div>
              <el-empty v-else :image-size="40" description="尚未产生执行尝试" />
            </div>
          </template>
        </el-table-column>
        <el-table-column label="计划时刻" min-width="160">
          <template #default="{ row }">
            <span>{{ formatTime(row.scheduledAt, pinned(row)?.timeZone || detailTimeZone) }}</span>
            <div class="cell-meta">{{ sourceLabel(row.sourceType) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="112">
          <template #default="{ row }">
            <el-tag :type="occurrenceTone(row.status)">{{ occurrenceStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="尝试" width="82" align="center">
          <template #default="{ row }">{{ row.attemptCount }}/{{ row.maxAttempts }}</template>
        </el-table-column>
        <el-table-column label="结果" min-width="220">
          <template #default="{ row }">
            <div v-if="row.reviewNote">核对记录 · {{ row.reviewNote }}（{{ authorization(row.reviewedBy) }}）</div>
            <div v-if="row.status === 'SUCCEEDED'">
              {{ executionSummary(row.attempts?.at(-1)?.resultSummary, pinned(row)?.targetSnapshot.fileOutput === true) }}
            </div>
            <div v-if="row.attempts?.length">{{ identityLabel(row.attempts.at(-1)?.identityMode) }}</div>
            <button v-if="row.traceId && canTrace" type="button" class="trace-link" @click="openTrace(row.traceId)">
              查看运行详情
            </button>

            <div v-if="row.errorCode || row.errorMessage" class="cell-error">
              {{ executionError(row.errorCode, row.errorMessage) }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="118" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'REVIEW' && operable && !archived"
              link
              type="primary"
              :disabled="busy"
              @click="operate('review', row)"
              >记录核对</el-button
            >
            <el-button
              v-if="row.retryAllowed && operable && enabled && !archived"
              :disabled="busy"
              link
              type="primary"
              @click="operate('retry', row)"
            >
              重试
            </el-button>
            <el-button
              v-if="['PENDING', 'RETRY'].includes(row.status) && operable && !archived"
              :disabled="busy"
              link
              type="danger"
              @click="operate('cancel', row)"
            >
              取消
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <LiquidGlassPagination
        v-if="!historyLoadError"
        v-model:current-page="page"
        v-model:page-size="size"
        :total="total"
        @change="loadHistory"
      />
    </template>
    <template v-else-if="historyLoadError">
      <LiquidGlassNotice type="error" :title="historyLoadError" source="backdrop">
        <template #actions>
          <LiquidGlassButton size="small" :loading="historyLoading" @click="retryOpenHistory"
            >重试</LiquidGlassButton
          >
        </template>
      </LiquidGlassNotice>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton, LiquidGlassNotice, LiquidGlassPagination } from '@/components/common/liquid-glass'
import {
  getAutomation,
  occurrencePage,
  retryAutomationOccurrence,
  cancelAutomationOccurrence,
  reviewOccurrence,
  rotateAutomationWebhookSecret,
} from '@/api/automation'
import type {
  AutomationDetail,
  AutomationOccurrence,
  AutomationOccurrenceStatus,
  AutomationReportDelivery,
  AutomationSummary,
} from '@/types/automation'
import {
  authorization,
  concurrencyLabel,
  executionError,
  executionSummary,
  formatTime,
  identityReasonLabel,
  messageOf,
  misfireLabel,
  occurrenceStatusLabel,
  occurrenceTone,
  sourceLabel,
  statusLabel,
  statusTone,
  triggerTypeLabel,
} from './automationPresentation'
const props = defineProps<{
  row: AutomationSummary
  occurrence?: string
  issued?: AutomationDetail
  writable: boolean
  operable: boolean
  canTrace: boolean
  enabled: boolean
}>()
const emit = defineEmits<{ close: []; changed: [] }>()
const router = useRouter()
const key = props.row.automationKey
const page = ref(1)
const occurrence = ref(props.occurrence)
const size = ref(10)
const total = ref(0)
const busy = ref(false)
const archived = computed(() => selectedDetail.value?.automation.status === 'ARCHIVED')
const pinned = (row: AutomationOccurrence) =>
  selectedDetail.value?.versions.find((v) => v.id === row.automationVersionId)
const identityLabel = (mode?: string) =>
  mode === 'EMPLOYEE'
    ? '员工账号'
    : mode === 'SERVICE_ACCOUNT'
      ? '服务账号'
      : mode === 'BLOCKED'
        ? '未调用目标'
        : '身份未记录'
let alive = true
const historyLoading = ref(false)
const historyLoadError = ref<string | null>(null)
let historyDetailReqSeq = 0
let historyListReqSeq = 0
const selectedDetail = ref<AutomationDetail>()
const detailTimeZone = computed(() => selectedDetail.value?.currentVersion?.timeZone)
const history = ref<AutomationOccurrence[]>([])
const historyStatus = ref(!props.occurrence && props.row.reviewCount ? 'REVIEW' : '')
const revealedWebhookSecret = ref<string | null>(null)
const rotatingWebhook = ref(false)
const occurrenceStatuses: AutomationOccurrenceStatus[] = [
  'PENDING',
  'RETRY',
  'LEASED',
  'RUNNING',
  'SUCCEEDED',
  'FAILED',
  'DEAD',
  'CANCELLED',
  'SKIPPED',
  'REVIEW',
  'REVIEWED',
]

function beforeClose(done: () => void) {
  if (!rotatingWebhook.value && !busy.value) done()
}
function close() {
  alive = false
  emit('close')
}
onBeforeUnmount(() => {
  alive = false
  historyDetailReqSeq++
  historyListReqSeq++
})
onMounted(() => {
  if (props.issued) {
    selectedDetail.value = props.issued
    revealedWebhookSecret.value = props.issued.issuedWebhookSecret || null
    void loadHistory()
  } else void retryOpenHistory()
})
function fullWebhookUrl(endpointPath: string) {
  const origin = typeof window === 'undefined' ? '' : window.location.origin
  return origin && origin !== 'null' ? origin + endpointPath : endpointPath
}

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('当前浏览器环境不支持自动复制，请手动复制')
  }
}

async function handleRotateWebhookSecret() {
  if (!selectedDetail.value || rotatingWebhook.value || busy.value || archived.value) return
  try {
    await ElMessageBox.confirm(
      '重置后旧 Webhook 密钥将立即失效，所有使用旧密钥的入站事件会返回 401。确认重置吗？',
      '重置 Webhook 密钥',
      { type: 'warning', confirmButtonText: '确认重置', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  if (!alive || !props.writable) return
  rotatingWebhook.value = true
  try {
    const { data } = await rotateAutomationWebhookSecret(
      selectedDetail.value.automation.automationKey,
      selectedDetail.value.automation.revision,
    )
    if (!alive) return
    selectedDetail.value = data
    revealedWebhookSecret.value = data.issuedWebhookSecret || null
    ElMessage.success('已生成新 Webhook 密钥，请立即复制保存')
    emit('changed')
  } catch (err) {
    ElMessage.error(messageOf(err, '密钥轮换结果未知，请先刷新核对'))
  } finally {
    rotatingWebhook.value = false
  }
}

async function retryOpenHistory() {
  await loadHistoryDrawerByKey(key)
}
async function loadHistoryDrawerByKey(targetKey: string) {
  const detailSeq = ++historyDetailReqSeq
  historyListReqSeq += 1
  revealedWebhookSecret.value = null
  historyLoadError.value = null
  selectedDetail.value = undefined
  history.value = []
  historyLoading.value = true
  try {
    const { data } = await getAutomation(targetKey)
    if (detailSeq !== historyDetailReqSeq) return
    selectedDetail.value = data
    await loadHistory()
  } catch (err) {
    if (detailSeq !== historyDetailReqSeq) return
    historyLoadError.value = messageOf(err, '读取自动化详情与运行历史失败')
  } finally {
    if (detailSeq === historyDetailReqSeq) {
      historyLoading.value = false
    }
  }
}

function showAll() {
  occurrence.value = undefined
  filterHistory()
}

function filterHistory() {
  page.value = 1
  void loadHistory()
}

async function loadHistory() {
  const targetKey = selectedDetail.value?.automation.automationKey
  if (!targetKey) return
  const listSeq = ++historyListReqSeq
  const statusSnapshot = historyStatus.value
  historyLoadError.value = null
  historyLoading.value = true
  try {
    const { data } = await occurrencePage(targetKey, {
      status: statusSnapshot || undefined,
      occurrenceId: occurrence.value,
      page: page.value,
      size: size.value,
    })
    if (
      listSeq !== historyListReqSeq ||
      selectedDetail.value?.automation.automationKey !== targetKey ||
      historyStatus.value !== statusSnapshot
    ) {
      return
    }
    if (occurrence.value && (data.items.length !== 1 || String(data.items[0].id) !== occurrence.value)) {
      history.value = []
      total.value = 0
      historyLoadError.value = '原运行记录不可用，请核对记录是否存在。'
      return
    }
    history.value = data.items
    total.value = data.total
  } catch (err) {
    if (listSeq !== historyListReqSeq || selectedDetail.value?.automation.automationKey !== targetKey) return
    history.value = []
    historyLoadError.value = messageOf(err, '读取运行历史记录失败')
  } finally {
    if (listSeq === historyListReqSeq) {
      historyLoading.value = false
    }
  }
}

function deliveryLabel(receipt: AutomationReportDelivery) {
  return {
    GENERATED: '已生成，提交状态待核实',
    SUBMITTED: '已提交，未确认送达，请先核实',
    DELIVERED: '已送达报表箱，未确认查阅',
    FAILED: '报表箱拒收，请清理空间后重试',
    UNKNOWN: '结果不明，禁止重发，请核对原报表箱',
    UNAVAILABLE: '未成功交付，原文件无法重投',
  }[receipt.status] || '待核对'
}
const mayResend = (receipt: AutomationReportDelivery) => props.enabled && props.operable && !archived.value &&
  receipt.retryAllowed && receipt.status === 'FAILED' && receipt.channel === 'EMPLOYEE_REPORT_BOX' && !!receipt.id

async function operate(action: 'retry' | 'cancel' | 'review' | 'delivery', row: AutomationOccurrence, receipt?: AutomationReportDelivery) {
  if (!props.operable || archived.value || rotatingWebhook.value || busy.value || row.automationKey !== key) return
  busy.value = true
  try {
    if (action === 'delivery') {
      if (!receipt || !mayResend(receipt) || !row.deliveries?.includes(receipt)) return
      await ElMessageBox.confirm(
        '重新核验 ' + authorization(receipt.recipient) + ' 的员工账号，仅将原文件投递到该账号的定时报表箱。不会重新执行目标或发送其他文件。',
        '仅重试这份报表', { type: 'warning' },
      )
      if (!alive || !mayResend(receipt)) return
      await retryAutomationOccurrence(key, row.id, receipt.id)
    } else if (action === 'review') {
      const answer = await ElMessageBox.prompt(
        '请先核实业务结果。记录依据后关闭待办，原始错误会保留，不会重跑。',
        '记录核对结果',
        {
          inputType: 'textarea',
          inputPlaceholder: '例如已在业务系统内 AI 助手的「办公文件 → 定时报表」核对文件编号，请勿填写凭据',
          inputValidator: (value) =>
            (!!value?.trim() && value.trim().length <= 500) || '请输入 1 至 500 字的核对说明',
          confirmButtonText: '确认记录',
          cancelButtonText: '取消',
        },
      )
      if (!alive || !props.operable) return
      await reviewOccurrence(key, row.id, answer.value.trim())
    } else {
      const retry = action === 'retry'
      await ElMessageBox.confirm(
        retry
          ? '使用原计划 v' +
              pinned(row)?.versionNo +
              ' 和原输入，重新核验 ' +
              authorization(pinned(row)?.authorizedBy) +
              ' 的身份后执行。'
          : '仅取消选中的待执行或等待重试实例。',
        retry ? '确认重试' : '确认取消运行',
        { type: 'warning' },
      )
      if (!alive || !props.operable) return
      if (retry) await retryAutomationOccurrence(key, row.id)
      else await cancelAutomationOccurrence(key, row.id)
    }
    if (!alive) return
    emit('changed')
    historyStatus.value = action === 'review' ? 'REVIEWED' : ''
    page.value = 1
    await retryOpenHistory()
  } catch (err) {
    if (alive && err !== 'cancel' && err !== 'close') {
      ElMessage.error(messageOf(err, '操作未确认，请刷新记录核对'))
      if (action === 'delivery') await retryOpenHistory()
    }
  } finally {
    busy.value = false
  }
}
function openTrace(traceId: string) {
  if (props.canTrace) router.push({ name: 'RunOpsDetail', params: { traceId } })
}
</script>

<style scoped>
.history-actions,
.history-title-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  align-items: center;
}
.trace-link {
  color: var(--text-link);
  border: none;
  background: transparent;
  padding: 0;
  cursor: pointer;
}
.cell-meta,
summary {
  cursor: pointer;
  color: var(--text-link);
  margin-bottom: 10px;
}
.history-hero {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 14px;
}

.history-hero h3 {
  margin: 0;
  color: var(--text-primary);
  font-size: 20px;
}
.history-hero p {
  margin: 7px 0 0;
  color: var(--text-muted);
}

.policy-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 16px;
}

.policy-strip span {
  padding: 7px 10px;
  border: 1px solid var(--border-divider);
  border-radius: 8px;
  color: var(--text-secondary);
  background: var(--surface-solid-control);
  font-size: 12px;
}

.policy-strip b {
  margin-right: 6px;
  color: var(--text-muted);
  font-weight: 500;
}

.webhook-detail-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px 14px;
  margin-bottom: 16px;
  border: 1px solid var(--border-divider);
  border-radius: 10px;
  background: var(--surface-solid-control);
}

.webhook-detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.webhook-detail-head strong {
  color: var(--text-primary);
  font-size: 13px;
  margin-right: 10px;
}

.webhook-hint-meta {
  color: var(--text-muted);
  font-size: 12px;
}

.webhook-detail-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.webhook-url-line {
  display: block;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}

.webhook-secret-reveal {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 40%, var(--border-subtle));
  background: color-mix(in srgb, var(--status-warning) 8%, var(--surface-solid-overlay));
  color: var(--text-primary);
  font-size: 12px;
}

.webhook-secret-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.webhook-secret-row .json-input {
  flex: 1 1 260px;
  min-width: 0;
}

.history-table {
  --el-table-header-bg-color: var(--surface-solid-control);
}
.delivery-record {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
  padding: 8px 0;
}

.attempt-panel {
  padding: 10px 20px 16px 48px;
  background: var(--surface-glass-inset);
}
.attempt-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.attempt-item {
  display: grid;
  grid-template-columns: 38px 88px 176px minmax(120px, 1fr) auto;
  align-items: center;
  gap: 8px;
  color: var(--text-secondary);
  font-size: 12px;
}

.attempt-index {
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  color: var(--text-muted);
}
.attempt-worker {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.attempt-error,
.cell-error {
  color: var(--status-danger);
  font-size: 12px;
}
.attempt-error {
  grid-column: 2 / -1;
  margin: 0;
}
.cell-error {
  margin-top: 5px;
}

@media (max-width: 720px) {
  .history-hero {
    flex-direction: column;
  }
  .attempt-item {
    grid-template-columns: 36px 84px 1fr;
  }
  .attempt-worker {
    grid-column: 2 / -1;
  }
}
</style>
