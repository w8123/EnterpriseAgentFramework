<template>
  <WorkbenchPage class="memory-erasure-page">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="governance"
      title="跨域数据擦除"
      description="发起跨服务数据擦除请求，跟踪执行结果与审计证明。"
    >
      <template #actions>
        <LiquidGlassButton source="wallpaper" :icon="Refresh" :loading="refreshing" :disabled="!currentRequest || attesting || retrying" @click="refreshCurrent(true)">刷新状态</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassNotice
      v-if="!canManage"
      source="wallpaper"
      type="error"
      title="当前账号没有跨域数据擦除管理权限"
      description="只有获得独立全局数据擦除权限的平台管理员才能创建、重试或提交擦除证据；后端会再次强制校验。"
    />
    <LiquidGlassNotice
      v-else
      source="wallpaper"
      type="warning"
      title="这是跨域永久操作，不等同于“我的记忆”自助清空"
      description="原始运行用户标识仅通过请求体提交，自动域完成后即从编排记录中抹除。诉讼保全（Legal Hold）不会被绕过；业务源系统与备份到期需由各自责任方出具证据。"
    />

    <section class="workspace-grid">
      <LiquidGlassCard source="wallpaper" aria-labelledby="erasure-create-title">
        <header class="section-head">
          <h2 id="erasure-create-title">创建擦除请求</h2>
          <p>提交后自动域立即开始处理，人工核验域等待各责任方出具证据。</p>
        </header>
        <el-form label-position="top" :disabled="!canManage || creating">
          <div class="form-grid">
            <el-form-item label="租户 ID" required>
              <el-input v-model="form.tenantId" maxlength="96" placeholder="default" />
            </el-form-item>
            <el-form-item label="运行时用户标识" required>
              <el-input
                v-model="form.runtimeUserId"
                type="password"
                maxlength="128"
                show-password
                autocomplete="off"
                placeholder="从已核实的运行记录获取，请勿填写平台账号编号"
              />
            </el-form-item>
            <el-form-item label="擦除原因" required>
              <el-select v-model="form.reasonCode" style="width: 100%">
                <el-option label="隐私擦除请求" value="PRIVACY_REQUEST" />
                <el-option label="账号注销清理" value="ACCOUNT_CLOSURE" />
                <el-option label="合同期满擦除" value="CONTRACTUAL_ERASURE" />
                <el-option label="安全事件响应" value="SECURITY_RESPONSE" />
              </el-select>
            </el-form-item>
            <el-form-item label="审批 / 工单引用" required>
              <el-input v-model="form.referenceId" maxlength="128" placeholder="例如 CHG-2026-0042" />
            </el-form-item>
          </div>
          <el-form-item label="客户端幂等键">
            <el-input v-model="form.clientRequestId" readonly />
          </el-form-item>
          <LiquidGlassButton type="danger" :loading="creating" @click="createRequest">创建永久擦除请求</LiquidGlassButton>
        </el-form>
      </LiquidGlassCard>

      <LiquidGlassCard source="wallpaper" aria-labelledby="erasure-lookup-title">
        <header class="section-head">
          <h2 id="erasure-lookup-title">查询或切换请求</h2>
          <p>支持通过请求编号精确恢复，或从最近请求列表中直接切换（均不回显原始用户标识）。</p>
        </header>
        <LiquidGlassFilterBar :loading="lookingUp" :show-reset="false" query-label="查询" @query="canManage && lookupRequest()">
          <LiquidGlassInput v-model="lookupRequestId" maxlength="64" placeholder="输入擦除请求编号" aria-label="擦除请求 ID" :disabled="!canManage" />
        </LiquidGlassFilterBar>
        <div v-if="recentRequests.length" class="recent-list">
          <div class="recent-list__head">
            <span>最近请求</span>
            <el-button link type="primary" :loading="loadingRecent" @click="loadRecent">刷新列表</el-button>
          </div>
          <button
            v-for="item in recentRequests.slice(0, 6)"
            :key="item.requestId"
            type="button"
            class="recent-item"
            :class="{ 'is-active': currentRequest?.requestId === item.requestId }"
            @click="selectRecent(item)"
          >
            <div class="recent-item__main">
              <strong>{{ item.referenceId }} · {{ item.tenantId }}</strong>
              <small>{{ item.requestId }}</small>
              <small>{{ reasonLabel(item.reasonCode) }} · {{ formatTime(item.updatedAt) }}</small>
            </div>
            <el-tag size="small" :type="requestStatusType(item.status)">{{ requestStatusLabel(item.status) }}</el-tag>
          </button>
        </div>
        <div v-else-if="currentRequest" class="current-summary">
          <span>当前请求</span>
          <code>{{ currentRequest.requestId }}</code>
          <el-tag :type="requestStatusType(currentRequest.status)">{{ requestStatusLabel(currentRequest.status) }}</el-tag>
        </div>
      </LiquidGlassCard>
    </section>

    <section v-if="currentRequest" class="result-section" aria-labelledby="erasure-result-title">
      <div class="result-header">
        <div>
          <span class="result-eyebrow">擦除请求</span>
          <h2 id="erasure-result-title">{{ currentRequest.requestId }}</h2>
          <p>租户 {{ currentRequest.tenantId }} · 目标摘要 {{ compactHash(currentRequest.runtimeUserHash) }}</p>
        </div>
        <div class="result-actions">
          <el-tag size="large" :type="requestStatusType(currentRequest.status)">
            {{ requestStatusLabel(currentRequest.status) }}
          </el-tag>
          <LiquidGlassButton
            v-if="canRetry(currentRequest.status)"
            source="wallpaper"
            type="warning"
            plain
            :loading="retrying"
            @click="retryRequest"
          >重新进入自动处理</LiquidGlassButton>
        </div>
      </div>

      <LiquidGlassCard source="wallpaper" class="request-metadata">
        <dl>
          <div><dt>擦除原因</dt><dd>{{ reasonLabel(currentRequest.reasonCode) }}</dd></div>
          <div><dt>工单 / 证据引用</dt><dd>{{ currentRequest.referenceId }}</dd></div>
          <div><dt>尝试次数</dt><dd>{{ currentRequest.attemptCount }}</dd></div>
          <div><dt>自动域完成</dt><dd>{{ formatTime(currentRequest.automatedCompletedAt) }}</dd></div>
          <div><dt>全部完成</dt><dd>{{ formatTime(currentRequest.completedAt) }}</dd></div>
          <div><dt>最近失败原因</dt><dd>{{ currentRequest.lastFailureCode || '-' }}</dd></div>
        </dl>
      </LiquidGlassCard>

      <LiquidGlassTable :show-pagination="false">
        <el-table :data="currentRequest.domains" stripe class="domain-table">
          <el-table-column label="数据域" min-width="230">
            <template #default="{ row }">
              <strong>{{ domainLabel(row.domainCode) }}</strong>
            </template>
          </el-table-column>
          <el-table-column label="责任方" min-width="190">
            <template #default="{ row }">{{ ownerServiceLabel(row.ownerService) }}</template>
          </el-table-column>
          <el-table-column label="方式" width="130">
            <template #default="{ row }">{{ row.executionMode === 'AUTOMATED' ? '自动核验' : '人工证据' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="170">
            <template #default="{ row }">
              <el-tag :type="domainStatusType(row.status)">{{ domainStatusLabel(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="结果 / 失败码" min-width="200">
            <template #default="{ row }">
              <span>{{ row.resultCode || row.lastFailureCode || '-' }}</span>
              <small v-if="row.affectedCount != null">影响计数 {{ row.affectedCount }}</small>
            </template>
          </el-table-column>
          <el-table-column prop="evidenceReference" label="证据引用" min-width="210" show-overflow-tooltip />
          <el-table-column label="操作" width="130" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="canAttest(row)"
                link
                type="primary"
                @click="openEvidence(row)"
              >提交证据</el-button>
              <span v-else>-</span>
            </template>
          </el-table-column>
        </el-table>
      </LiquidGlassTable>

      <LiquidGlassNotice
        v-if="currentRequest.status === 'ACTION_REQUIRED'"
        source="wallpaper"
        type="warning"
        title="自动域已完成，仍需四个责任域的人工核验证据"
        description="全部人工责任域提交证据后，请求才会进入「全部完成」；若任一域选择「依法保留」，最终状态将如实标记为「完成但依法保留」，绝不伪装为已物理删除。"
      />
    </section>

    <AppDialog v-model="evidenceVisible" title="提交责任域证据" width="540px">
      <LiquidGlassNotice v-if="evidenceTarget" type="info" :title="domainLabel(evidenceForm.domainCode)"
        :description="targetSummary(evidenceTarget)" />
      <el-form label-position="top" class="evidence-form">
        <el-form-item label="核验结果" required>
          <el-select v-model="evidenceForm.resultCode" style="width: 100%">
            <el-option label="已物理擦除" value="ERASED" />
            <el-option label="无相关数据（不适用）" value="NOT_APPLICABLE" />
            <el-option label="依法合规保留" value="RETAINED_LEGAL" />
          </el-select>
        </el-form-item>
        <el-form-item label="不可变证据引用" required>
          <el-input v-model="evidenceForm.evidenceReference" maxlength="128" placeholder="例如 evidence://CHG-42/backup" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="evidenceVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="attesting" @click="submitEvidence">提交证据</LiquidGlassButton>
      </template>
    </AppDialog>
  </WorkbenchPage>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import {
  attestMemoryErasureDomain,
  createMemoryErasureRequest,
  getMemoryErasureRequest,
  listMemoryErasureRequests,
  retryMemoryErasureRequest,
} from '@/api/compliance'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import type {
  MemoryErasureDomain,
  MemoryErasureDomainStatus,
  MemoryErasureEvidenceRequest,
  MemoryErasureRequest,
  MemoryErasureRequestStatus,
} from '@/types/compliance'

const MANAGE_PERMISSION = 'context:memory:erasure:manage'
const currentRequest = ref<MemoryErasureRequest | null>(null)
const recentRequests = ref<MemoryErasureRequest[]>([])
const loadingRecent = ref(false)
const lookupRequestId = ref('')
const creating = ref(false)
const lookingUp = ref(false)
const refreshing = ref(false)
const retrying = ref(false)
const attesting = ref(false)
const evidenceVisible = ref(false)
const evidenceTarget = ref<MemoryErasureRequest | null>(null)
let selectionVersion = 0
let recentVersion = 0

function targetSummary(item: MemoryErasureRequest) {
  return '租户 ' + item.tenantId + ' · 工单 ' + item.referenceId + ' · 请求 ' + item.requestId + ' · 目标摘要 ' + compactHash(item.runtimeUserHash)
}

function invalidateSelection() {
  evidenceVisible.value = false
  evidenceTarget.value = null
  lookingUp.value = false
  refreshing.value = false
  return ++selectionVersion
}

function selectRequest(item: MemoryErasureRequest) {
  invalidateSelection()
  currentRequest.value = item
  lookupRequestId.value = item.requestId
}

function resetSession() {
  invalidateSelection()
  recentVersion++
  currentRequest.value = null
  recentRequests.value = []
  loadingRecent.value = false
  lookupRequestId.value = ''
  form.runtimeUserId = ''
  form.referenceId = ''
  form.clientRequestId = crypto.randomUUID()
}

const form = reactive({
  tenantId: 'default',
  runtimeUserId: '',
  reasonCode: 'PRIVACY_REQUEST',
  referenceId: '',
  clientRequestId: crypto.randomUUID(),
})
const evidenceForm = reactive<{
  domainCode: string
  resultCode: MemoryErasureEvidenceRequest['resultCode']
  evidenceReference: string
}>({ domainCode: '', resultCode: 'ERASED', evidenceReference: '' })

const canManage = computed(() => {
  const permissions = platformSessionUser.value?.permissions || []
  return permissions.includes('*') || permissions.includes(MANAGE_PERMISSION)
})

async function loadRecent() {
  if (!canManage.value) return
  const version = ++recentVersion
  const selection = selectionVersion
  loadingRecent.value = true
  try {
    const { data } = await listMemoryErasureRequests(20)
    if (version !== recentVersion || !canManage.value) return
    recentRequests.value = Array.isArray(data) ? data : []
    if (selectionVersion === selection && !currentRequest.value && !lookupRequestId.value && recentRequests.value.length > 0) {
      selectRequest(recentRequests.value[0])
    }
  } catch {
    // non-fatal
  } finally {
    if (version === recentVersion) loadingRecent.value = false
  }
}

function selectRecent(item: MemoryErasureRequest) {
  if (!canManage.value) return
  selectRequest(item)
  void refreshCurrent()
}

watch(platformSessionId, () => {
  resetSession()
  void loadRecent()
}, { flush: 'sync' })
onBeforeUnmount(resetSession)
onMounted(() => {
  void loadRecent()
})

async function createRequest() {
  if (!canManage.value || creating.value) return
  const sessionId = platformSessionId.value
  if (!form.tenantId.trim() || !form.runtimeUserId.trim() || !form.referenceId.trim()) {
    ElMessage.warning('请填写租户、运行时用户标识和审批 / 工单引用')
    return
  }
  try {
    await ElMessageBox.prompt(
      '请求会协调九个数据域，并且不会绕过 Legal Hold。请输入“跨域永久擦除”确认。',
      '创建企业级擦除请求',
      {
        confirmButtonText: '创建请求',
        cancelButtonText: '取消',
        type: 'warning',
        inputPlaceholder: '跨域永久擦除',
        inputValidator: value => value === '跨域永久擦除' || '请输入“跨域永久擦除”',
      },
    )
  } catch {
    return
  }
  if (sessionId !== platformSessionId.value || !canManage.value || creating.value) return
  const selection = invalidateSelection()
  creating.value = true
  try {
    const { data } = await createMemoryErasureRequest({
      confirmation: 'ERASE_ALL_AGENT_MEMORY_DOMAINS',
      clientRequestId: form.clientRequestId,
      tenantId: form.tenantId.trim(),
      runtimeUserId: form.runtimeUserId.trim(),
      reasonCode: form.reasonCode,
      referenceId: form.referenceId.trim(),
    })
    if (sessionId !== platformSessionId.value || !canManage.value) return
    if (selection === selectionVersion) selectRequest(data)
    form.runtimeUserId = ''
    form.clientRequestId = crypto.randomUUID()
    void loadRecent()
    ElMessage.success(data.created ? '擦除请求已创建' : '已返回同一幂等请求')
  } finally {
    creating.value = false
  }
}

async function lookupRequest() {
  if (!canManage.value) return
  const requestId = lookupRequestId.value.trim()
  if (!requestId) return ElMessage.warning('请输入请求编号')
  const selection = invalidateSelection()
  lookingUp.value = true
  try {
    const { data } = await getMemoryErasureRequest(requestId)
    if (selection === selectionVersion && requestId === lookupRequestId.value.trim() && data.requestId === requestId) {
      selectRequest(data)
    }
  } finally {
    if (selection === selectionVersion) lookingUp.value = false
  }
}

async function refreshCurrent(showMessage = false) {
  const target = currentRequest.value
  if (!target || !canManage.value || evidenceVisible.value) return
  const selection = invalidateSelection()
  refreshing.value = true
  try {
    const { data } = await getMemoryErasureRequest(target.requestId)
    if (selection !== selectionVersion || data.requestId !== target.requestId) return
    currentRequest.value = data
    if (showMessage) ElMessage.success('状态已刷新')
  } catch {
    if (selection === selectionVersion) ElMessage.error('状态刷新失败，请重试')
  } finally {
    if (selection === selectionVersion) refreshing.value = false
  }
}

async function retryRequest() {
  const target = currentRequest.value
  if (!target || !canRetry(target.status) || retrying.value) return
  const selection = invalidateSelection()
  try {
    await ElMessageBox.confirm(targetSummary(target) + '。只重试未完成的自动域，诉讼保全需先按流程释放。是否继续？', '重试擦除请求', {
      confirmButtonText: '进入重试', cancelButtonText: '取消', type: 'warning',
    })
  } catch {
    return
  }
  if (selection !== selectionVersion || !canManage.value || retrying.value) return
  retrying.value = true
  try {
    const { data } = await retryMemoryErasureRequest(target.requestId)
    if (selection !== selectionVersion || data.requestId !== target.requestId) return
    selectRequest(data)
    void loadRecent()
    ElMessage.success('已进入重试队列')
  } finally {
    retrying.value = false
  }
}

function openEvidence(domain: MemoryErasureDomain) {
  const target = currentRequest.value
  if (!target || !canAttest(domain) || attesting.value || !target.domains.includes(domain)) return
  invalidateSelection()
  evidenceTarget.value = target
  evidenceForm.domainCode = domain.domainCode
  evidenceForm.resultCode = 'ERASED'
  evidenceForm.evidenceReference = ''
  evidenceVisible.value = true
}

async function submitEvidence() {
  const target = evidenceTarget.value
  if (attesting.value || !canManage.value || !evidenceVisible.value || !target || target !== currentRequest.value) return
  const evidenceReference = evidenceForm.evidenceReference.trim()
  if (!evidenceReference) return ElMessage.warning('请填写不可变证据引用')
  const selection = selectionVersion
  attesting.value = true
  try {
    const { data } = await attestMemoryErasureDomain(target.requestId, evidenceForm.domainCode, {
      resultCode: evidenceForm.resultCode, evidenceReference,
    })
    if (selection !== selectionVersion || data.requestId !== target.requestId) return
    selectRequest(data)
    void loadRecent()
    ElMessage.success('责任域证据已记录')
  } finally {
    attesting.value = false
  }
}

function canRetry(status: MemoryErasureRequestStatus) {
  return canManage.value && ['RETRY', 'FAILED', 'BLOCKED_LEGAL_HOLD'].includes(status)
}

function canAttest(domain: MemoryErasureDomain) {
  return canManage.value
    && Boolean(currentRequest.value?.automatedCompletedAt)
    && domain.executionMode === 'MANUAL_EVIDENCE'
    && domain.status !== 'COMPLETED'
}

const requestLabels: Record<MemoryErasureRequestStatus, string> = {
  REQUESTED: '等待处理', RUNNING: '自动处理中', RETRY: '等待重试',
  BLOCKED_LEGAL_HOLD: '被 Legal Hold 阻止', ACTION_REQUIRED: '待人工证据',
  FAILED: '处理失败', COMPLETED: '全部完成', COMPLETED_WITH_RETENTION: '完成但依法保留',
}
const domainLabels: Record<string, string> = {
  CONTROL_PERSONAL_MEMORY: '个人长期记忆',
  CONTROL_CANDIDATE_OUTBOX: '记忆候选与投递记录',
  KNOWLEDGE_PERSONAL_PROJECTION: '个人记忆向量索引投影',
  RUNTIME_SESSION_STATE: '运行时会话状态',
  RUNTIME_CONVERSATION_LEDGER: '运行时会话账本',
  RUNOPS_TRACE_INTERACTION: '运行监控轨迹与交互审计',
  BUSINESS_INDEX: '业务数据检索索引',
  BUSINESS_SOURCE_SYSTEM: '业务权威源系统',
  BACKUP_EXPIRY_AND_RESTORE: '备份到期与恢复追平',
}
const ownerServiceLabels: Record<string, string> = {
  'reachai-control-service': '控制面记忆服务',
  'reachai-knowledge-service': '知识与向量索引服务',
  'reachai-runtime-service': '运行时会话服务',
  'domain-owner-review': '运行治理审计负责人',
  'business-data-owner': '业务系统数据负责人',
  'infrastructure-dba': '基础设施与数据库运维',
}
const reasonLabels: Record<string, string> = {
  PRIVACY_REQUEST: '隐私擦除请求',
  ACCOUNT_CLOSURE: '账号注销清理',
  CONTRACTUAL_ERASURE: '合同期满擦除',
  SECURITY_RESPONSE: '安全事件响应',
}
const domainStatusLabels: Record<MemoryErasureDomainStatus, string> = {
  PENDING: '等待执行', WAITING_DEPENDENCY: '等待前置完成', WAITING_EVIDENCE: '等待人工证据',
  BLOCKED_LEGAL_HOLD: '诉讼保全锁定', FAILED: '失败', COMPLETED: '完成',
}

function requestStatusLabel(status: MemoryErasureRequestStatus) { return requestLabels[status] || status }
function domainStatusLabel(status: MemoryErasureDomainStatus) { return domainStatusLabels[status] || status }
function domainLabel(code: string) { return domainLabels[code] || code }
function ownerServiceLabel(owner: string) { return ownerServiceLabels[owner] || owner }
function reasonLabel(code: string) { return reasonLabels[code] || code }
function requestStatusType(status: MemoryErasureRequestStatus) {
  if (status === 'COMPLETED') return 'success'
  if (status === 'COMPLETED_WITH_RETENTION' || status === 'ACTION_REQUIRED' || status === 'RETRY') return 'warning'
  if (status === 'FAILED' || status === 'BLOCKED_LEGAL_HOLD') return 'danger'
  return 'info'
}
function domainStatusType(status: MemoryErasureDomainStatus) {
  if (status === 'COMPLETED') return 'success'
  if (status === 'FAILED' || status === 'BLOCKED_LEGAL_HOLD') return 'danger'
  if (status === 'WAITING_EVIDENCE' || status === 'WAITING_DEPENDENCY') return 'warning'
  return 'info'
}
function compactHash(value: string) { return value.length > 16 ? `${value.slice(0, 8)}…${value.slice(-8)}` : value }
function formatTime(value?: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-'
}
</script>

<style scoped lang="scss">
.section-head { display: grid; gap: 4px; margin-bottom: 14px; }
.section-head h2 { margin: 0; color: var(--text-primary); font-size: 16px; }
.section-head p { margin: 0; color: var(--text-secondary); font-size: 13px; line-height: 1.6; }
.workspace-grid { display: grid; grid-template-columns: minmax(0, 1.35fr) minmax(320px, .65fr); align-items: start; gap: var(--layout-page-gap); }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 14px; }
.current-summary { display: grid; justify-items: start; gap: 9px; margin-top: 18px; padding: 14px; border-radius: var(--radius-md); color: var(--text-secondary); background: var(--surface-glass-inset); box-shadow: var(--shadow-glass-inset); }
.recent-list { display: flex; flex-direction: column; gap: 8px; margin-top: 14px; }
.recent-list__head { display: flex; justify-content: space-between; align-items: center; font-size: 12px; color: var(--text-secondary); }
.recent-item { display: flex; justify-content: space-between; align-items: center; gap: 10px; width: 100%; padding: 10px 12px; border: 1px solid var(--border-divider); border-radius: var(--radius-md); background: var(--surface-glass-inset); text-align: left; cursor: pointer; font: inherit; }
.recent-item.is-active { border-color: var(--brand-primary); background: var(--brand-selected); }
.recent-item__main { display: grid; gap: 2px; min-width: 0; }
.recent-item__main strong { font-size: 13px; color: var(--text-primary); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.recent-item__main small { font-size: 11px; color: var(--text-muted); }
.current-summary code { overflow-wrap: anywhere; color: var(--text-primary); }
.result-section { display: flex; flex-direction: column; gap: var(--layout-page-gap); }
.result-header { display: flex; justify-content: space-between; align-items: center; gap: var(--layout-panel-padding); }
.result-eyebrow { color: var(--text-on-wallpaper-secondary); font-size: 12px; font-weight: 650; }
.result-header h2 { margin: 4px 0; color: var(--text-on-wallpaper); font-size: 20px; overflow-wrap: anywhere; }
.result-header p { margin: 0; color: var(--text-on-wallpaper-secondary); }
.result-actions { display: flex; align-items: center; gap: 10px; }
.request-metadata dl { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px 18px; margin: 0; }
.request-metadata dt { color: var(--text-muted); font-size: 12px; }
.request-metadata dd { margin: 4px 0 0; color: var(--text-primary); overflow-wrap: anywhere; }
.domain-table strong, .domain-table small { display: block; }
.domain-table strong { color: var(--text-primary); }
.domain-table small { margin-top: 4px; color: var(--text-muted); font-size: 11px; }
.evidence-form { margin-top: 16px; }
@media (max-width: 1000px) {
  .workspace-grid, .form-grid { grid-template-columns: 1fr; }
  .request-metadata dl { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .result-header { align-items: stretch; flex-direction: column; }
  .result-actions { align-items: flex-start; flex-wrap: wrap; }
}
</style>
