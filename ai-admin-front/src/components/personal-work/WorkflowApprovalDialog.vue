<template>
  <AppDialog :model-value="true" :title="focusInteractionId ? '工作流审批' : '全部待审批的工作流'" width="min(760px, 94vw)"
    :show-close="!deciding" :close-on-click-modal="!deciding" :close-on-press-escape="!deciding"
    @update:model-value="!$event && !deciding && emit('close')">
    <p class="muted">审批只记录决定，流程由发起人以自己的权限继续执行。</p>
    <p v-if="loadError" class="error-message" role="alert">{{ loadError }}</p>
    <p v-if="loading && !items.length" class="muted" role="status">正在加载…</p>
    <p v-else-if="!loading && !loadError && !items.length">当前无可查看的审批，请刷新工作列表。</p>
    <ul v-else-if="items.length" class="approval-list">
      <li
        v-for="item in items"
        :key="item.interactionId"
        class="approval-row"
        :data-testid="`workflow-approval-${item.interactionId}`"
      >
        <div class="approval-main">
          <div class="approval-title">
            <strong>{{ item.title }}</strong>
            <el-tag size="small" :type="statusTone(item.status)" effect="plain">{{ statusLabel(item.status) }}</el-tag>
          </div>
          <div
            v-if="item.message"
            class="approval-message approval-markdown"
            data-testid="approval-markdown-body"
            v-html="renderSafeMarkdown(item.message)"
          />
          <small>
            {{ item.workflowName || '工作流' }}<template v-if="item.agentName"> · {{ item.agentName }}</template>
            · 发起人 {{ item.runnerName || '未知' }} · 发起于 {{ formatTime(item.createdAt) }}
            <template v-if="item.status === 'PENDING'"> · 截止 {{ formatTime(item.expiresAt) }}</template>
          </small>
          <small v-if="item.assignees" class="muted">审批人：{{ item.assignees }}</small>
          <small v-if="item.decision" class="approval-decision">
            {{ item.decision.approverName }}{{ item.decision.onBehalf ? '（代为处理）' : '' }}
            {{ item.decision.decision === 'approved' ? '批准' : item.decision.decision === 'timeout' ? '超时路由' : '拒绝' }}于 {{ formatTime(item.decision.decidedAt) }}
            <template v-if="item.decision.comment">：{{ item.decision.comment }}</template>
          </small>
        </div>
        <div v-if="item.status === 'PENDING' && item.sessionStatus === 'WAITING_USER'" class="approval-actions">
          <span v-if="item.selfRun" class="muted">你发起的运行，不能自己审批</span>
          <template v-else-if="item.assignedToMe || !focusInteractionId">
            <LiquidGlassButton type="primary" @click="openDecision(item, 'approve')">批准</LiquidGlassButton>
            <LiquidGlassButton @click="openDecision(item, 'reject')">拒绝</LiquidGlassButton>
          </template>
        </div>
      </li>
    </ul>

    <LiquidGlassButton v-if="cursor" :loading="loading" @click="load(cursor)">加载更多</LiquidGlassButton>
    <AppDialog
      v-model="dialogOpen"
      :title="pendingDecision === 'approve' ? '批准这次确认' : '拒绝这次确认'"
      width="min(560px, 94vw)"
      :show-close="!deciding"
      :close-on-click-modal="!deciding"
      :close-on-press-escape="!deciding"
    >
      <div v-if="target" class="decision-body">
        <p><strong>{{ target.title }}</strong></p>
        <div
          v-if="target.message"
          class="approval-message approval-markdown"
          v-html="renderSafeMarkdown(target.message)"
        />
        <p class="muted">
          {{ target.workflowName || '工作流' }} · 发起人 {{ target.runnerName || '未知' }}
          <template v-if="!target.assignedToMe"> · 你是平台管理员，将代为处理</template>
        </p>
        <el-input
          v-model="comment"
          type="textarea"
          :rows="3"
          maxlength="500"
          show-word-limit
          :placeholder="pendingDecision === 'approve' ? '审批意见（可选）' : '拒绝原因（建议填写，发起人能看到）'"
        />
      </div>
      <template #footer>
        <LiquidGlassButton :disabled="deciding" @click="dialogOpen = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="deciding" @click="submitDecision">
          {{ pendingDecision === 'approve' ? '确认批准' : '确认拒绝' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>
  </AppDialog>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import {
  WORKFLOW_APPROVAL_STATUS_LABEL,
  decideWorkflowApproval,
  listWorkflowApprovals,
  type WorkflowApprovalItem,
  type WorkflowApprovalStatus,
} from '@/api/workflowApprovals'
import { platformSessionUser } from '@/auth/platformSession'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'

const props = defineProps<{ focusInteractionId?: string }>()
const emit = defineEmits<{ changed: []; close: [] }>()
const items = ref<WorkflowApprovalItem[]>([])
const cursor = ref<string>()
const loading = ref(false)
const loadError = ref('')
const dialogOpen = ref(false)
const target = ref<WorkflowApprovalItem | null>(null)
const pendingDecision = ref<'approve' | 'reject'>('approve')
const comment = ref('')
const deciding = ref(false)
let generation = 0

function clear() {
  generation++
  dialogOpen.value = false
  target.value = null
  items.value = []
}
onBeforeUnmount(clear)
watch(() => platformSessionUser.value?.userId, () => { clear(); emit('close') }, { flush: 'sync' })

async function load(after?: string) {
  const current = ++generation
  loading.value = true
  loadError.value = ''
  try {
    const id = props.focusInteractionId
    const { data } = await listWorkflowApprovals(id ? 'pending' : 'all', id, after)
    if (current !== generation) return
    items.value = id ? data.items.filter(item => item.interactionId === id)
      : after ? [...items.value, ...data.items] : data.items
    cursor.value = id ? undefined : data.cursor ?? undefined
  } catch {
    if (current === generation) loadError.value = '工作流审批加载失败，请关闭后重试。'
  } finally {
    if (current === generation) loading.value = false
  }
}

function openDecision(item: WorkflowApprovalItem, decision: 'approve' | 'reject') {
  target.value = item
  pendingDecision.value = decision
  comment.value = ''
  dialogOpen.value = true
}

async function submitDecision() {
  if (!target.value || deciding.value) return
  const current = generation
  deciding.value = true
  try {
    await decideWorkflowApproval(target.value.interactionId, pendingDecision.value, comment.value)
    if (generation !== current) return
    dialogOpen.value = false
    ElMessage.success(pendingDecision.value === 'approve'
      ? '已批准，流程会在发起人那边继续执行。'
      : '已拒绝，流程会走「拒绝」分支。')
    emit('changed')
    if (props.focusInteractionId) emit('close')
    else await load()
  } catch (error) {
    if (generation !== current) return
    const response = (error as { response?: { data?: { message?: string } } })?.response
    const message = response?.data?.message || '处理失败，请刷新后重试。'
    target.value = null
    dialogOpen.value = false
    ElMessage.error(message)
    emit('changed')
    await load()
  } finally {
    deciding.value = false
  }
}

function statusLabel(status: WorkflowApprovalStatus) {
  return WORKFLOW_APPROVAL_STATUS_LABEL[status] ?? status
}

function statusTone(status: WorkflowApprovalStatus): 'success' | 'info' | 'warning' | 'danger' | 'primary' {
  if (status === 'PENDING') return 'warning'
  if (status === 'APPROVED' || status === 'CONTINUED_APPROVED') return 'success'
  if (status === 'FAILED' || status === 'REJECTED' || status === 'CONTINUED_REJECTED') return 'danger'
  return 'info'
}

function formatTime(value?: string | null) {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return date.toLocaleString('zh-CN', { hour12: false, month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' })
}

onMounted(() => { void load() })
</script>

<style scoped lang="scss">
.approval-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.approval-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle, rgba(127, 127, 127, 0.18));
  border-radius: 12px;

}

.approval-main {
  display: flex;
  flex: 1 1 320px;
  flex-direction: column;
  gap: 4px;
  min-width: 0;

  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.approval-title {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.approval-message {
  margin: 0;
  color: var(--text-primary);
  font-size: 13px;
  word-break: break-word;
}

.approval-markdown :deep(p) { margin: 0 0 6px; }
.approval-markdown :deep(p:last-child) { margin-bottom: 0; }
.approval-markdown :deep(ul),
.approval-markdown :deep(ol) { margin: 4px 0 6px; padding-left: 18px; }
.approval-markdown :deep(code) {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 12px;
  background: var(--bg-muted, rgba(148, 163, 184, 0.16));
}
.approval-markdown :deep(table) {
  border-collapse: collapse;
  width: 100%;
  margin: 6px 0;
  font-size: 12px;
}
.approval-markdown :deep(th),
.approval-markdown :deep(td) {
  border: 1px solid var(--border-subtle);
  padding: 4px 8px;
  text-align: left;
}

.approval-decision {
  color: var(--text-secondary) !important;
}

.approval-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

.decision-body {
  display: flex;
  flex-direction: column;
  gap: 10px;

  p {
    margin: 0;
  }
}

.muted {
  color: var(--text-muted);
  font-size: 12px;
}

.error-message {
  color: var(--color-danger, #f56c6c);
  font-size: 13px;
}
</style>
