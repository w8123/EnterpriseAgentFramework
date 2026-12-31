<script setup lang="ts">
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { ElMessage } from 'element-plus'

import AppDialog from '@/components/common/AppDialog.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import {
  getEmbedReadiness,
  listEmbedCredentialPolicies,
  listEmbedSessions,
  updateEmbedCredentialPolicy,
  type EmbedReadinessView,
  type EmbedCredentialPolicyView,
  type EmbedSessionView,
} from '@/api/embedOps'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import {
  agentMatches,
  backendSnippet,
  frontendSnippet,
  nextAllowedAgentIds,
  parseOrigins,
  type AgentIdentity,
  policiesByProject,
  type ProjectEmbedPolicy,
} from './agentEmbed'

const props = defineProps<{
  agentId: string
  agentKeySlug?: string | null
  canManage: boolean
}>()

const agent = computed(() => ({ id: props.agentId, keySlug: props.agentKeySlug }))
const loading = ref(false)
const policies = ref<ProjectEmbedPolicy[]>([])
const sessions = ref<EmbedSessionView[]>([])
const sessionsLoading = ref(false)

const editVisible = ref(false)
const saving = ref(false)
const quickAuthorizing = ref(false)
const editing = ref<ProjectEmbedPolicy | null>(null)
const allow = ref(false)
const allAgentsMode = ref(false)
const originsText = ref('')
const ttlMinutes = ref(10)
const editError = ref('')
const original = ref<EmbedCredentialPolicyView[]>([])
const editingAgent = shallowRef<AgentIdentity>()
let generation = 0
let authorizationSeq = 0

const check = reactive({ projectCode: '', origin: '' })
const checking = ref(false)
const readiness = ref<EmbedReadinessView | null>(null)

const selectedCheckPolicy = computed(() =>
  policies.value.find((item) => item.projectCode === check.projectCode) || null,
)

const snippetAgentId = computed(() => {
  const policy = selectedCheckPolicy.value
  const slug = props.agentKeySlug
  // The credential checks the exact string sent by the business backend.
  if (!slug || (policy?.agentIds.includes(props.agentId) && !policy.agentIds.includes(slug))) return props.agentId
  return slug
})
const checkParams = computed(() => ({
  projectCode: check.projectCode,
  agentId: snippetAgentId.value,
  origin: check.origin.trim(),
}))
const reachAiBase = typeof window === 'undefined' ? '' : window.location.origin
const frontCode = computed(() => frontendSnippet({ reachAiBase, agentId: snippetAgentId.value }))
const backCode = backendSnippet()
const embeddable = computed(() => policies.value.filter((policy) => policy.status === 'ACTIVE' && policy.agentAllowed))

const otherAllowedAgents = computed(() => {
  if (!editing.value) return []
  return editing.value.agentIds.filter((candidate) => !agentMatches(agent.value, candidate))
})

const canQuickAuthorize = computed(() => {
  if (!props.canManage || !readiness.value || readiness.value.ready) return false
  const policy = selectedCheckPolicy.value
  if (!policy || policy.invalidPolicy || policy.status !== 'ACTIVE') return false
  const originFailed = readiness.value.checks.some((item) => item.key === 'origin' && !item.ok)
  const agentFailed = readiness.value.checks.some((item) => item.key === 'agentAllowed' && !item.ok)
  return Boolean(readiness.value.origin && (originFailed || agentFailed))
})

async function load() {
  const seq = ++generation
  loading.value = true
  try {
    const { data } = await listEmbedCredentialPolicies({ limit: 500 })
    if (seq !== generation) return
    original.value = data || []
    policies.value = policiesByProject(data || [], agent.value)
    if (!check.projectCode) {
      const first = embeddable.value[0] || policies.value[0]
      if (first) {
        check.projectCode = first.projectCode
        check.origin = first.origins.find((origin) => !origin.includes('*')) || ''
      }
    }
  } finally {
    if (seq === generation) loading.value = false
  }
  void loadSessions(seq)
}

async function loadSessions(seq: number) {
  sessionsLoading.value = true
  try {
    const ids = [...new Set([props.agentId, props.agentKeySlug].filter(Boolean) as string[])]
    const results = await Promise.all(ids.map((agentId) => listEmbedSessions({ agentId, limit: 50 })))
    if (seq !== generation) return
    sessions.value = results
      .flatMap((result) => result.data || [])
      .sort((left, right) => String(right.createdAt || '').localeCompare(String(left.createdAt || '')))
      .slice(0, 50)
  } finally {
    if (seq === generation) sessionsLoading.value = false
  }
}

function openEdit(policy: ProjectEmbedPolicy) {
  if (policy.invalidPolicy) return
  editing.value = policy
  editingAgent.value = agent.value
  allow.value = policy.agentAllowed
  allAgentsMode.value = policy.allAgents
  originsText.value = policy.origins.join('\n')
  ttlMinutes.value = Math.max(1, Math.round((policy.tokenTtlSeconds || 600) / 60))
  editError.value = ''
  editVisible.value = true
}

function handleAllAgentsChange(checked: boolean) {
  allAgentsMode.value = checked
  if (checked) {
    allow.value = true
  }
  editError.value = ''
}

function sameList(left: readonly string[], right: readonly string[]) {
  return left.length === right.length && left.every((value, idx) => value === right[idx])
}

async function saveEdit() {
  const policy = editing.value
  if (!policy || !props.canManage || saving.value || agent.value !== editingAgent.value) return
  const expected = original.value.find(item => item.id === policy.id && item.projectCode === policy.projectCode)
  if (!expected) return

  const parsedOrigins = parseOrigins(originsText.value)
  if (parsedOrigins.invalid.length) {
    editError.value = `来源域名格式不正确（如 https://erp.example.com）：${parsedOrigins.invalid.join('、')}`
    return
  }

  const nextTtlSeconds = Math.min(86400, Math.max(60, Math.round((ttlMinutes.value || 10) * 60)))
  const originsChanged = !sameList(parsedOrigins.origins, policy.origins)
  const modeChanged = allAgentsMode.value !== policy.allAgents
  const ttlChanged = nextTtlSeconds !== policy.tokenTtlSeconds
  const allowChanged = allow.value !== policy.agentAllowed

  if (!originsChanged && !modeChanged && !ttlChanged && !allowChanged) {
    editVisible.value = false
    return
  }

  const change = nextAllowedAgentIds(policy, agent.value, allAgentsMode.value ? true : allow.value, allAgentsMode.value)
  if (!change.ok) {
    editError.value = change.reason
    ElMessage.warning(change.reason)
    return
  }

  saving.value = true
  editError.value = ''
  const seq = generation
  try {
    if (!originsChanged && !modeChanged && !ttlChanged && !policy.allAgents) {
      await updateEmbedCredentialPolicy(policy.id, {
        expected,
        agentChange: { agentId: props.agentId, keySlug: props.agentKeySlug, allow: allow.value },
      })
    } else {
      await updateEmbedCredentialPolicy(policy.id, {
        expected,
        allowedOrigins: parsedOrigins.origins,
        allowedAgentIds: change.agentIds,
        tokenTtlSeconds: nextTtlSeconds,
        status: policy.status,
      })
    }
    if (seq !== generation) return
    ElMessage.success('已更新嵌入设置')
    editVisible.value = false
    saving.value = false
    await load()
  } catch {
    if (seq === generation) {
      editError.value = '设置未保存，请刷新后核对最新项目策略与权限。'
      ElMessage.warning(editError.value)
    }
  } finally {
    if (seq === generation) {
      saving.value = false
    }
  }
}

async function runCheck() {
  if (!check.projectCode || !check.origin.trim()) {
    ElMessage.warning('请选择业务系统并填写业务页面地址')
    return
  }
  const params = checkParams.value
  checking.value = true
  try {
    const { data } = await getEmbedReadiness(params)
    if (params === checkParams.value) readiness.value = data
  } finally {
    checking.value = false
  }
}

async function quickAuthorize() {
  const policy = selectedCheckPolicy.value
  const currentReadiness = readiness.value
  if (!props.canManage || !policy || policy.invalidPolicy || !currentReadiness?.origin || quickAuthorizing.value) return
  const expected = original.value.find(item => item.id === policy.id && item.projectCode === policy.projectCode)
  if (!expected) return

  const nextOrigins = policy.origins.includes(currentReadiness.origin)
    ? policy.origins
    : [...policy.origins, currentReadiness.origin]
  const nextAgents = policy.allAgents
    ? []
    : (policy.agentIds.includes(snippetAgentId.value)
        ? policy.agentIds
        : [...policy.agentIds, snippetAgentId.value])

  quickAuthorizing.value = true
  const request = ++authorizationSeq
  const owner = agent.value
  const params = checkParams.value
  const isCurrent = () => request === authorizationSeq && owner === agent.value && check.projectCode === params.projectCode
    && check.origin.trim() === params.origin && snippetAgentId.value === params.agentId
    && selectedCheckPolicy.value?.id === policy.id
  const seq = generation
  try {
    await updateEmbedCredentialPolicy(policy.id, {
      expected,
      allowedOrigins: nextOrigins,
      allowedAgentIds: nextAgents,
      tokenTtlSeconds: policy.tokenTtlSeconds || 600,
      status: policy.status,
    })
    if (seq !== generation || !isCurrent()) return
    ElMessage.success('已放行域名并授权当前 Agent')
    await load()
    if (isCurrent()) await runCheck()
  } catch {
    if (isCurrent()) ElMessage.warning('请刷新并重新检查当前项目的授权结果')
  } finally {
    if (request === authorizationSeq) quickAuthorizing.value = false
  }
}

async function copy(text: string) {
  const result = await copyAiCodingText(text)
  if (result.copied) ElMessage.success('已复制')
  else ElMessage.warning('浏览器不允许自动复制，请手动选中复制')
}

function formatTime(value?: string) {
  return value ? value.replace('T', ' ').slice(0, 19) : '-'
}

watch([checkParams, policies], () => {
  readiness.value = null
})
watch(agent, () => {
  authorizationSeq++
  quickAuthorizing.value = false
  editVisible.value = false
  saving.value = false
  policies.value = []
  sessions.value = []
  check.projectCode = ''
  check.origin = ''
  readiness.value = null
  void load()
})
onMounted(load)
onBeforeUnmount(() => {
  generation++
  authorizationSeq++
})
</script>

<template>
  <section class="agent-embed" v-loading="loading">
    <WorkbenchPanel
      title="可以嵌入的业务系统"
      description="终端用户在业务系统页面里通过对话框使用这个 Agent。已配置项目页面地址的业务系统会自动带入默认域名白名单。"
      density="compact"
    >
      <template #actions>
        <StatusTag
          :label="embeddable.length ? `可在 ${embeddable.length} 个业务系统嵌入` : '尚未允许任何业务系统'"
          :tone="embeddable.length ? 'success' : 'warning'"
        />
      </template>
      <el-empty v-if="!policies.length && !loading" description="还没有业务系统完成 SDK 接入。先在「项目接入」里接入业务系统。" />
      <el-table v-else :data="policies" class="agent-embed__table">
        <el-table-column label="业务系统" min-width="140">
          <template #default="{ row }"><strong>{{ row.projectCode }}</strong></template>
        </el-table-column>
        <el-table-column label="此 Agent" width="140">
          <template #default="{ row }">
            <StatusTag v-if="row.invalidPolicy" label="授权配置异常" tone="warning" />
            <StatusTag v-else-if="row.status !== 'ACTIVE'" label="凭据已停用" tone="neutral" />
            <StatusTag v-else-if="row.agentAllowed" :label="row.allAgents ? '允许（全部 Agent）' : '允许'" tone="success" />
            <StatusTag v-else label="未允许" tone="warning" />
          </template>
        </el-table-column>
        <el-table-column label="来源白名单" min-width="260">
          <template #default="{ row }">
            <span v-if="row.invalidPolicy">请核对项目凭据</span>
            <span v-else-if="!row.origins.length" class="agent-embed__muted">为空，仅允许 localhost 本地调试</span>
            <span v-else class="agent-embed__origins">
              <el-tag v-for="origin in row.origins" :key="origin" size="small" effect="plain">{{ origin }}</el-tag>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="令牌有效期" width="110">
          <template #default="{ row }">{{ Math.round(row.tokenTtlSeconds / 60) }} 分钟</template>
        </el-table-column>
        <el-table-column v-if="canManage" label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.invalidPolicy" @click="openEdit(row)">设置</el-button>
          </template>
        </el-table-column>
      </el-table>
    </WorkbenchPanel>

    <WorkbenchPanel
      title="检查能否打开"
      description="填写业务页面的地址，逐项检查凭据、来源白名单、Agent 授权和浏览器跨域；未放行时可一键授权。"
      density="compact"
    >
      <div class="agent-embed__check">
        <el-select v-model="check.projectCode" placeholder="业务系统" class="agent-embed__check-project">
          <el-option v-for="policy in policies" :key="policy.projectCode" :label="policy.projectCode" :value="policy.projectCode" />
        </el-select>
        <el-input v-model="check.origin" placeholder="https://erp.example.com" class="agent-embed__check-origin" @keyup.enter="runCheck" />
        <el-button type="primary" :loading="checking" @click="runCheck">检查</el-button>
      </div>
      <ul v-if="readiness" class="agent-embed__results">
        <li v-for="item in readiness.checks" :key="item.key" :class="item.ok ? 'is-ok' : 'is-blocked'">
          <span class="agent-embed__result-mark">{{ item.ok ? '✓' : '✗' }}</span>{{ item.message }}
        </li>
        <li :class="readiness.ready ? 'is-ok' : 'is-blocked'" class="agent-embed__result-summary">
          <span>{{ readiness.ready ? `可以在 ${readiness.origin} 打开这个 Agent` : '还不能打开，请先处理上面标 ✗ 的项' }}</span>
          <el-button
            v-if="canQuickAuthorize"
            size="small"
            type="primary"
            :loading="quickAuthorizing"
            @click="quickAuthorize"
          >
            一键放行此域名并授权当前 Agent
          </el-button>
        </li>
      </ul>
    </WorkbenchPanel>

    <WorkbenchPanel
      title="接入代码"
      description="交给业务系统的开发人员。浏览器里不需要也不能放项目密钥，令牌由业务后端用当前登录用户换取。"
      density="compact"
    >
      <div class="agent-embed__code">
        <header><span>前端页面</span><el-button link type="primary" @click="copy(frontCode)">复制</el-button></header>
        <pre>{{ frontCode }}</pre>
      </div>
      <div class="agent-embed__code">
        <header><span>业务后端（Spring Boot starter）</span><el-button link type="primary" @click="copy(backCode)">复制</el-button></header>
        <pre>{{ backCode }}</pre>
      </div>
    </WorkbenchPanel>

    <WorkbenchPanel title="最近的嵌入会话" description="最近 50 个通过嵌入式对话发起的会话。" density="compact">
      <template #actions>
        <el-button link :loading="sessionsLoading" @click="loadSessions(generation)">刷新</el-button>
      </template>
      <el-empty v-if="!sessions.length && !sessionsLoading" description="还没有用户通过嵌入式对话使用这个 Agent。" />
      <el-table v-else :data="sessions" v-loading="sessionsLoading">
        <el-table-column label="开始时间" width="170"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
        <el-table-column label="业务系统" prop="projectCode" width="130" />
        <el-table-column label="用户" prop="externalUserId" min-width="120" />
        <el-table-column label="页面" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ row.origin }}{{ row.route || '' }}</template>
        </el-table-column>
        <el-table-column label="状态" prop="status" width="100" />
        <el-table-column label="操作" width="110" align="center">
          <template #default="{ row }">
            <router-link class="agent-embed__link" :to="{ name: 'RunConversations', query: { projectCode: row.projectCode, sessionId: row.sessionId } }">
              查看对话
            </router-link>
          </template>
        </el-table-column>
      </el-table>
    </WorkbenchPanel>

    <AppDialog v-model="editVisible" :title="`嵌入设置 · ${editing?.projectCode || ''}`" width="560px">
      <el-form label-width="120px" class="agent-embed__form">
        <el-form-item label="允许此 Agent">
          <div class="agent-embed__field">
            <el-switch v-model="allow" :disabled="allAgentsMode || saving" />
            <span v-if="allAgentsMode" class="agent-embed__muted">当前允许全部 Agent；如需仅允许指定 Agent，请取消下方勾选。</span>
          </div>
        </el-form-item>

        <el-form-item label="Agent 范围">
          <div class="agent-embed__field">
            <el-checkbox
              :model-value="allAgentsMode"
              :disabled="saving"
              @change="handleAllAgentsChange(Boolean($event))"
            >
              允许该业务系统嵌入全部已启用 Agent
            </el-checkbox>
            <p v-if="!allAgentsMode && otherAllowedAgents.length" class="agent-embed__muted">
              同时保留该系统已授权的其他 Agent：{{ otherAllowedAgents.join('、') }}
            </p>
          </div>
        </el-form-item>

        <el-form-item label="来源域名白名单">
          <div class="agent-embed__field">
            <el-input
              v-model="originsText"
              type="textarea"
              :rows="3"
              :disabled="saving"
              placeholder="每行或逗号分隔填写一个完整来源（如 https://erp.example.com）。留空时仅允许 localhost 本地调试。"
            />
            <p class="agent-embed__muted">
              项目已配置业务系统页面地址时会自动放行其域名；有多个内外网域名或子域名（如 https://*.example.com）可在此补充。
            </p>
          </div>
        </el-form-item>

        <details class="agent-embed__advanced">
          <summary>高级选项（令牌有效期）</summary>
          <el-form-item label="有效期（分钟）" class="agent-embed__ttl-item">
            <div class="agent-embed__field">
              <el-input-number v-model="ttlMinutes" :min="1" :max="1440" :disabled="saving" />
              <p class="agent-embed__muted">默认 10 分钟，前端 SDK 会在到期前自动静默续签，一般无需修改。</p>
            </div>
          </el-form-item>
        </details>

        <p v-if="editError" class="agent-embed__error" role="alert">{{ editError }}</p>
      </el-form>
      <template #footer>
        <LiquidGlassButton :disabled="saving" @click="editVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" :disabled="!canManage" @click="saveEdit">保存设置</LiquidGlassButton>
      </template>
    </AppDialog>
  </section>
</template>

<style scoped>
.agent-embed {
  display: flex;
  flex-direction: column;
  gap: var(--section-gap);
  min-height: 0;
  overflow: auto;
}

.agent-embed__origins {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
}

.agent-embed__link {
  color: var(--el-color-primary);
  text-decoration: none;
}

.agent-embed__muted {
  margin: 4px 0 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.agent-embed__error {
  margin: 8px 0 0;
  color: var(--el-color-danger);
  font-size: 12px;
}

.agent-embed__check {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.agent-embed__check-project {
  width: 180px;
}

.agent-embed__check-origin {
  flex: 1;
  min-width: 220px;
}

.agent-embed__results {
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.agent-embed__results .is-ok {
  color: var(--el-color-success);
}

.agent-embed__results .is-blocked {
  color: var(--el-color-danger);
}

.agent-embed__result-mark {
  display: inline-block;
  width: 1.4em;
  font-weight: 600;
}

.agent-embed__result-summary {
  margin-top: 4px;
  font-weight: 600;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.agent-embed__field {
  width: 100%;
}

.agent-embed__advanced {
  margin-top: 4px;
  color: var(--text-secondary);
  font-size: 13px;
}

.agent-embed__advanced summary {
  cursor: pointer;
  user-select: none;
}

.agent-embed__ttl-item {
  margin-top: 10px;
  margin-bottom: 0;
}

.agent-embed__code + .agent-embed__code {
  margin-top: 12px;
}

.agent-embed__code header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--text-secondary);
  font-size: 13px;
}

.agent-embed__code pre {
  margin: 6px 0 0;
  padding: 12px;
  overflow: auto;
  border-radius: 6px;
  background: var(--code-surface);
  color: var(--code-text);
  font-size: 12px;
  line-height: 1.5;
}
</style>
