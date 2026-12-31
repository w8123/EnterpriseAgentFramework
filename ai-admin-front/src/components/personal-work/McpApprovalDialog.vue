<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { approveMcpWriteApproval, getMcpWriteApproval, rejectMcpWriteApproval } from '@/api/mcp'
import type { McpWriteApproval } from '@/types/mcp'
import { platformSessionUser } from '@/auth/platformSession'
import { useMobileShell } from '@/utils/mobileShell'
import { canDecide, extractErrorMessage, formatDateTime, formatToolKind, stateLabels, stateTones, systemName } from './mcpApproval'

const props = defineProps<{ id: number }>()
const emit = defineEmits<{ changed: []; close: [] }>()
const router = useRouter()
const isMobile = useMobileShell()
const detailError = ref('')
let active = true
onBeforeUnmount(() => { active = false })
watch(() => platformSessionUser.value?.userId, () => {
  active = false
  detail.value = null
  emit('close')
}, { flush: 'sync' })
const detailLoading = ref(false)
const detail = ref<McpWriteApproval | null>(null)
const comment = ref('')
const deciding = ref<'' | 'approve' | 'reject'>('')

const errorLabels: Record<string, string> = {
  MCP_APPROVAL_CONNECTION_INACTIVE: '员工的 AI 工具连接已断开或过期',
  MCP_APPROVAL_SYSTEM_UNAVAILABLE: '员工在该系统已不可用',
  MCP_APPROVAL_TOOL_CHANGED: '能力已下线或合同已变化',
  MCP_APPROVAL_ACL_DENIED: '员工现在没有这个能力的调用权限',
  MCP_CAPABILITY_BUSINESS_FAILED: '业务系统返回业务失败',
}

function formatJson(value: unknown): string {
  if (value == null) return '-'
  return typeof value === 'string' ? value : JSON.stringify(value, null, 2)
}

function errorLabel(code?: string | null): string {
  if (!code) return '-'
  return errorLabels[code] ? `${errorLabels[code]}（${code}）` : code
}

onMounted(async () => {
  detailLoading.value = true
  try {
    const { data } = await getMcpWriteApproval(props.id)
    if (!active) return
    if (data?.id !== props.id) throw new Error('审批单已变化，请关闭后重新打开')
    detail.value = data
  } catch (error) {
    detailError.value = '详情加载失败，' + extractErrorMessage(error)
  } finally {
    detailLoading.value = false
  }
})

async function decide(kind: 'approve' | 'reject') {
  if (!detail.value || !canDecide(detail.value) || deciding.value) return
  deciding.value = kind
  try {
    const action = kind === 'approve' ? approveMcpWriteApproval : rejectMcpWriteApproval
    const { data } = await action(detail.value.id, comment.value.trim() || undefined)
    if (!active) return
    detail.value = data
    emit('changed')
    if (kind === 'reject') ElMessage.success('已驳回，员工的 AI 工具查询时会看到原因')
    else if (data.state === 'SUCCEEDED') ElMessage.success('已通过，并以员工身份执行成功')
    else ElMessage.warning(`已通过，但执行失败：${errorLabel(data.errorCode)}`)
  } catch (error) {
    if (!active) return
    detail.value = null
    detailError.value = '处理未确认，请关闭后刷新并核对审批单。'
    ElMessage.error(`处理失败：${extractErrorMessage(error)}`)
    emit('changed')
  } finally {
    deciding.value = ''
  }
}

function openRun(traceId: string) {
  router.push(`/runops/${encodeURIComponent(traceId)}`)
}

</script>

<template>
  <AppDialog :model-value="true" :show-close="!deciding" :close-on-click-modal="!deciding"
    :close-on-press-escape="!deciding" @update:model-value="!$event && !deciding && emit('close')" title="写操作审批" width="min(760px, 94vw)">
    <div v-loading="detailLoading" class="detail-body">
      <p v-if="detailError" role="alert">{{ detailError }}</p>
      <template v-if="detail && detail.toolName">
        <p v-if="detail.ownRequest && detail.state === 'PENDING'">本人发起的写入需由其他审批人处理。</p>
        <el-descriptions :column="isMobile ? 1 : 2" border size="small">
          <el-descriptions-item label="审批单号">#{{ detail.id }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="stateTones[detail.state] ?? 'info'" size="small">{{ stateLabels[detail.state] ?? detail.state }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="员工">{{ detail.userName || detail.externalUserId }}（账号 {{ detail.externalUserId }}）</el-descriptions-item>
          <el-descriptions-item label="AI 工具">{{ formatToolKind(detail.toolKind) }}</el-descriptions-item>
          <el-descriptions-item label="业务系统" :span="2">{{ systemName(detail) }}</el-descriptions-item>
          <el-descriptions-item label="能力" :span="2">
            <strong>{{ detail.toolName }}</strong>
            <span v-if="detail.toolDescription" class="muted"> · {{ detail.toolDescription }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="提交时间">{{ formatDateTime(detail.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="过期时间">{{ formatDateTime(detail.expiresAt) }}</el-descriptions-item>
          <template v-if="detail.decidedAt">
            <el-descriptions-item label="审批人">{{ detail.decidedBy || '-' }}</el-descriptions-item>
            <el-descriptions-item label="审批时间">{{ formatDateTime(detail.decidedAt) }}</el-descriptions-item>
          </template>
          <el-descriptions-item v-if="detail.decisionComment" label="审批备注" :span="2">{{ detail.decisionComment }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.errorCode" label="失败原因" :span="2">{{ errorLabel(detail.errorCode) }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.traceId || detail.runId" label="运行记录" :span="2">
            <el-button v-if="detail.traceId" link type="primary" @click="openRun(detail.traceId)">{{ detail.runId || detail.traceId }}</el-button>
            <span v-else>{{ detail.runId }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="payload-block">
          <h4>参数（提交时冻结，通过后按这些参数执行）</h4>
          <pre v-if="detail.arguments != null" class="payload-json">{{ formatJson(detail.arguments) }}</pre>
          <LiquidGlassNotice v-else type="info" source="backdrop" title="查看参数需要审批权限或 MCP 载荷查看权限" />
        </div>
        <div v-if="detail.result != null" class="payload-block">
          <h4>执行结果</h4>
          <pre class="payload-json">{{ formatJson(detail.result) }}</pre>
        </div>

        <template v-if="canDecide(detail)">
          <el-input
            v-model="comment"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="备注（可选），驳回时建议写明原因，员工的 AI 工具会看到"
            aria-label="审批备注"
          />
        </template>
      </template>
    </div>
    <template v-if="detail && canDecide(detail)" #footer>
      <div class="decision-actions">
        <LiquidGlassButton :loading="deciding === 'reject'" :disabled="deciding === 'approve'" @click="decide('reject')">驳回</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="deciding === 'approve'" :disabled="deciding === 'reject'" @click="decide('approve')">通过并执行</LiquidGlassButton>
      </div>
    </template>
  </AppDialog>
</template>

<style scoped lang="scss">
.detail-body {
  display: flex;
  min-height: 120px;
  flex-direction: column;
  gap: 12px;
}

.muted {
  color: var(--text-muted);
}

.payload-block h4 {
  margin: 0 0 6px;
  color: var(--text-primary);
  font-size: 13px;
}

.payload-json {
  max-height: 260px;
  overflow: auto;
  margin: 0;
  padding: 10px;
  border-radius: var(--radius-md);
  color: var(--text-primary);
  background: var(--surface-glass-control);
  font-family: Consolas, 'JetBrains Mono', monospace;
  font-size: 12px;
  white-space: pre-wrap;
  word-break: break-all;
}

.decision-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

</style>
