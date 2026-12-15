<template>
  <AppDrawer
    v-model="open"
    title="对外 API 开放"
    size="min(680px, 94vw)"
    destroy-on-close
    @closed="handleClosed"
  >
    <div v-if="loading" class="ext-api-loading">
      <el-skeleton :rows="6" animated />
    </div>

    <div v-else-if="loadError" class="ext-api-error">
      <LiquidGlassNotice
        type="error"
        :title="loadError"
        source="backdrop"
      />
      <div class="ext-api-retry">
        <LiquidGlassButton size="small" @click="loadAccess">重试</LiquidGlassButton>
      </div>
    </div>

    <div v-else-if="access" class="ext-api-body">
      <LiquidGlassNotice
        v-if="!access.hasPublishedVersion"
        type="warning"
        source="backdrop"
        title="该工作流还没有已发布版本：可以提前开启并保存秘钥，但在发布至少一个版本之前，外部调用会返回 409 未发布。"
      />

      <LiquidGlassNotice
        v-if="!canManage"
        type="info"
        source="backdrop"
        title="当前账号没有该工作流的发布权限（workflow:publish），仅可查看接口配置与调用示例。"
      />

      <LiquidGlassCard class="ext-api-card">
        <div class="ext-api-card-head">
          <div>
            <div class="ext-api-card-title">API 开放状态</div>
            <div class="ext-api-card-desc">
              开启后，外部系统可通过工作流 ID 与请求头秘钥调用当前工作流的已发布版本；关闭后立即拒绝所有外部调用。
            </div>
          </div>
          <div class="ext-api-switch-wrap">
            <el-tag
              size="small"
              :type="access.enabled ? 'success' : 'info'"
              effect="plain"
            >
              {{ access.enabled ? '已开启' : '未开启' }}
            </el-tag>
            <el-switch
              :model-value="access.enabled"
              :loading="toggling"
              :disabled="!canManage || rotating"
              aria-label="启用对外 API"
              @change="handleToggleEnabled"
            />
          </div>
        </div>

        <div class="ext-api-meta-grid">
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">工作流名称</span>
            <span class="ext-api-meta-value">{{ displayWorkflowName }}</span>
          </div>
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">已发布版本</span>
            <span class="ext-api-meta-value">
              <template v-if="access.hasPublishedVersion">
                v{{ access.activeVersionNo ?? access.activeVersionId }}（ID: {{ access.activeVersionId }}）
              </template>
              <template v-else>未发布</template>
            </span>
          </div>
          <div class="ext-api-meta-item ext-api-meta-full">
            <span class="ext-api-meta-label">工作流 ID（workflowId）</span>
            <div class="ext-api-copy-row">
              <code class="ext-api-mono">{{ access.workflowId }}</code>
              <LiquidGlassButton
                size="small"
                @click="copyText(access.workflowId, '工作流 ID')"
              >
                复制 ID
              </LiquidGlassButton>
            </div>
          </div>
          <div class="ext-api-meta-item ext-api-meta-full">
            <span class="ext-api-meta-label">员工个人页直达链接（开启上方开关且发布后，员工免管理员账号可通过业务系统会话直接运行）</span>
            <div class="ext-api-copy-row">
              <code class="ext-api-mono">{{ employeePortalShareUrl }}</code>
              <LiquidGlassButton
                size="small"
                @click="copyText(employeePortalShareUrl, '员工直达链接')"
              >
                复制链接
              </LiquidGlassButton>
            </div>
          </div>
        </div>
      </LiquidGlassCard>

      <LiquidGlassCard class="ext-api-card">
        <div class="ext-api-card-head">
          <div>
            <div class="ext-api-card-title">多 API Key 管理（按调用方分权与限流）</div>
            <div class="ext-api-card-desc">
              为不同业务系统或环境签发独立命名的 API Key，支持过期时间、单 Key 每分钟限流配额与单独吊销；所有 Key 共享上方「API 开放状态」总开关。
            </div>
          </div>
          <el-tag size="small" effect="plain" :type="keysLoadError ? 'danger' : 'info'">
            {{ keysLoadError ? '加载失败' : `有效 ${activeKeysCount} / 20` }}
          </el-tag>
        </div>

        <div v-if="canManage" class="ext-api-key-create-row">
          <el-input
            v-model="newKeyName"
            size="small"
            maxlength="64"
            placeholder="Key 名称（如 ERP 生产 / 移动端）"
            class="ext-api-key-name-input"
            aria-label="新 API Key 名称"
          />
          <el-input-number
            v-model="newKeyExpiresDays"
            size="small"
            :min="1"
            :max="3650"
            :controls="false"
            placeholder="有效天数（留空永久）"
            class="ext-api-key-num-input"
            aria-label="有效天数"
          />
          <el-input-number
            v-model="newKeyRateLimit"
            size="small"
            :min="1"
            :max="10000"
            :controls="false"
            placeholder="限流/分（留空默认）"
            class="ext-api-key-num-input"
            aria-label="单 Key 每分钟限流"
          />
          <LiquidGlassButton
            size="small"
            type="primary"
            :loading="creatingKey"
            :disabled="!newKeyName.trim()"
            @click="handleCreateKey"
          >
            新建 Key
          </LiquidGlassButton>
        </div>

        <div v-if="keysLoadError" class="ext-api-keys-error">
          <LiquidGlassNotice
            type="error"
            :title="keysLoadError"
            source="backdrop"
          >
            <template #actions>
              <LiquidGlassButton size="small" :loading="keysLoading" @click="reloadApiKeys">
                重试
              </LiquidGlassButton>
            </template>
          </LiquidGlassNotice>
        </div>
        <div v-else-if="apiKeys.length > 0" class="ext-api-key-list">
          <div v-for="item in apiKeys" :key="item.keyId" class="ext-api-key-row">
            <div class="ext-api-key-main">
              <div class="ext-api-key-title-line">
                <span class="ext-api-key-name">{{ item.name }}</span>
                <el-tag
                  size="small"
                  effect="plain"
                  :type="keyStatusTagType(item)"
                >
                  {{ keyStatusLabel(item) }}
                </el-tag>
                <code class="ext-api-mono">{{ item.secretHint }}</code>
              </div>
              <div class="ext-api-key-sub">
                <span>限流：{{ item.rateLimitPerMinute ? `${item.rateLimitPerMinute} 次/分` : '沿用默认' }}</span>
                <span>有效期：{{ item.expiresAt ? formatTime(item.expiresAt) : '永不过期' }}</span>
                <span>最近调用：{{ formatTime(item.lastUsedAt) }}</span>
              </div>
            </div>
            <LiquidGlassButton
              v-if="canManage && item.active"
              size="small"
              type="danger"
              :loading="revokingKeyId === item.keyId"
              @click="handleRevokeKey(item)"
            >
              吊销
            </LiquidGlassButton>
          </div>
        </div>
        <div v-else class="ext-api-empty-secret">
          尚未创建命名 API Key。可直接在上方新建，或继续使用下方的默认兼容秘钥。
        </div>
      </LiquidGlassCard>

      <LiquidGlassCard class="ext-api-card">
        <div class="ext-api-card-head">
          <div>
            <div class="ext-api-card-title">默认访问秘钥（兼容单秘钥）</div>
            <div class="ext-api-card-desc">
              服务端仅保存 SHA-256 摘要，不存明文。首次开启自动生成秘钥；需要轮换时点击「重置秘钥」，旧秘钥会立即失效。
            </div>
          </div>
          <LiquidGlassButton
            v-if="canManage && access.hasSecret"
            size="small"
            type="warning"
            :loading="rotating"
            :disabled="toggling"
            @click="handleRotateSecret"
          >
            重置秘钥
          </LiquidGlassButton>
        </div>

        <div v-if="revealedSecret" class="ext-api-secret-reveal" role="alert">
          <div class="ext-api-secret-reveal-head">
            <strong>请立即保存本次生成的明文秘钥</strong>
            <span>关闭本抽屉或刷新页面后无法再次查看明文；若遗忘请点击「重置秘钥」。</span>
          </div>
          <div class="ext-api-copy-row">
            <el-input
              :model-value="revealedSecret"
              readonly
              class="ext-api-secret-input"
              aria-label="本次生成的明文秘钥"
            />
            <LiquidGlassButton
              size="small"
              type="primary"
              @click="copyText(revealedSecret, '访问秘钥')"
            >
              复制秘钥
            </LiquidGlassButton>
            <LiquidGlassButton
              size="small"
              @click="dismissRevealedSecret"
            >
              我已保存
            </LiquidGlassButton>
          </div>
        </div>

        <div v-if="access.hasSecret" class="ext-api-meta-grid">
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">当前秘钥摘要</span>
            <code class="ext-api-mono">{{ access.secretHint || 'rwk_***' }}</code>
          </div>
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">秘钥版本</span>
            <span class="ext-api-meta-value">v{{ access.secretVersion }}</span>
          </div>
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">最近生成 / 重置</span>
            <span class="ext-api-meta-value">{{ formatTime(access.secretRotatedAt) }}</span>
          </div>
          <div class="ext-api-meta-item">
            <span class="ext-api-meta-label">最近外部调用</span>
            <span class="ext-api-meta-value">{{ formatTime(access.lastUsedAt) }}</span>
          </div>
        </div>
        <div v-else class="ext-api-empty-secret">
          尚未生成访问秘钥。打开上方「API 开放状态」开关后会自动生成。
        </div>
      </LiquidGlassCard>

      <LiquidGlassCard class="ext-api-card">
        <div class="ext-api-card-head">
          <div>
            <div class="ext-api-card-title">接口调用示例</div>
            <div class="ext-api-card-desc">
              请求头传 <code>Authorization: Bearer &lt;秘钥&gt;</code> 或 <code>X-Workflow-Secret: &lt;秘钥&gt;</code>（禁止放 URL 参数）。默认执行当前已发布版本，可选传 <code>versionId</code> 指定已发布版本。
            </div>
          </div>
          <el-checkbox
            v-if="revealedSecret"
            v-model="includeSecretInExamples"
            size="small"
          >
            示例填入本次秘钥
          </el-checkbox>
        </div>

        <LiquidGlassTabs v-model="activeExampleTab">
          <el-tab-pane label="同步执行 (/run)" name="run">
            <div class="ext-api-endpoint-bar">
              <el-tag size="small" type="primary" effect="plain">POST</el-tag>
              <code class="ext-api-mono ext-api-url">{{ endpointUrl('/run') }}</code>
              <LiquidGlassButton size="small" @click="copyText(endpointUrl('/run'), '同步调用地址')">
                复制地址
              </LiquidGlassButton>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>cURL 示例</span>
                <LiquidGlassButton size="small" @click="copyText(runCurlSnippet, '同步调用 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ runCurlSnippet }}</code></pre>
            </div>
          </el-tab-pane>

          <el-tab-pane label="SSE 流式 (/stream)" name="stream">
            <div class="ext-api-endpoint-bar">
              <el-tag size="small" type="primary" effect="plain">POST</el-tag>
              <code class="ext-api-mono ext-api-url">{{ endpointUrl('/stream') }}</code>
              <LiquidGlassButton size="small" @click="copyText(endpointUrl('/stream'), '流式调用地址')">
                复制地址
              </LiquidGlassButton>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>cURL 流式示例（事件：execution.started / node.started / message.delta / execution.completed）</span>
                <LiquidGlassButton size="small" @click="copyText(streamCurlSnippet, '流式调用 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ streamCurlSnippet }}</code></pre>
            </div>
          </el-tab-pane>

          <el-tab-pane label="异步启停 (/start · 查询 · 取消)" name="async">
            <div class="ext-api-endpoint-bar">
              <el-tag size="small" type="primary" effect="plain">POST</el-tag>
              <code class="ext-api-mono ext-api-url">{{ endpointUrl('/start') }}</code>
              <LiquidGlassButton size="small" @click="copyText(endpointUrl('/start'), '异步启动地址')">
                复制地址
              </LiquidGlassButton>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>1. 启动异步执行（返回 202 与 executionId）</span>
                <LiquidGlassButton size="small" @click="copyText(startCurlSnippet, '异步启动 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ startCurlSnippet }}</code></pre>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>2. 查询状态与结果（GET /executions/{executionId}）</span>
                <LiquidGlassButton size="small" @click="copyText(pollCurlSnippet, '查询状态 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ pollCurlSnippet }}</code></pre>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>3. 取消执行（POST /executions/{executionId}/cancel）</span>
                <LiquidGlassButton size="small" @click="copyText(cancelCurlSnippet, '取消执行 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ cancelCurlSnippet }}</code></pre>
            </div>
          </el-tab-pane>

          <el-tab-pane label="参数发现与链路 (/parameters · /trace)" name="meta">
            <div class="ext-api-endpoint-bar">
              <el-tag size="small" type="success" effect="plain">GET</el-tag>
              <code class="ext-api-mono ext-api-url">{{ endpointUrl('/parameters') }}</code>
              <LiquidGlassButton size="small" @click="copyText(endpointUrl('/parameters'), '参数发现地址')">
                复制地址
              </LiquidGlassButton>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>1. 获取当前已发布版本的输入字段与 JSON Schema</span>
                <LiquidGlassButton size="small" @click="copyText(parametersCurlSnippet, '参数发现 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ parametersCurlSnippet }}</code></pre>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>2. 查询指定执行的 Trace 与 OTLP 链路</span>
                <LiquidGlassButton size="small" @click="copyText(traceCurlSnippet, '链路追踪 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ traceCurlSnippet }}</code></pre>
            </div>
            <div class="ext-api-code-block">
              <div class="ext-api-code-head">
                <span>3. 上传临时文件获取 <code>reachai-file://</code> 引用（≤12MB，24h 有效，绕开 256KB JSON Body 上限）</span>
                <LiquidGlassButton size="small" @click="copyText(uploadCurlSnippet, '文件上传 cURL')">
                  复制 cURL
                </LiquidGlassButton>
              </div>
              <pre class="ext-api-pre"><code>{{ uploadCurlSnippet }}</code></pre>
            </div>
          </el-tab-pane>
        </LiquidGlassTabs>

        <div class="ext-api-notes">
          <span>支持字段：<code>inputs</code>（输入对象）、<code>message</code>（主消息）、<code>versionId</code>（指定已发布版本 ID）、<code>idempotencyKey</code>（幂等键）、<code>businessKey</code>（业务单号）、<code>timeoutMs</code>（超时毫秒）、<code>callbackUrl</code> / <code>callbackSecret</code> / <code>webhookFormat</code>（完成回调）。默认启用单工作流滑动窗口限流（触发时返回 <code>429</code> 与 <code>Retry-After</code> 响应头）。</span>
        </div>
      </LiquidGlassCard>
    </div>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import AppDrawer from '@/components/common/AppDrawer.vue'
import {
  LiquidGlassButton,
  LiquidGlassCard,
  LiquidGlassNotice,
  LiquidGlassTabs,
} from '@/components/common/liquid-glass'
import {
  createWorkflowExternalApiKey,
  getWorkflowExternalApiAccess,
  listWorkflowExternalApiKeys,
  revokeWorkflowExternalApiKey,
  rotateWorkflowExternalApiSecret,
  updateWorkflowExternalApiEnabled,
} from '@/api/workflow'
import type { WorkflowExternalApiAccess, WorkflowExternalApiKey } from '@/types/workflow'

const props = defineProps<{
  workflowId: string
  workflowName?: string | null
  canManage: boolean
  sampleInputs?: Record<string, unknown> | null
}>()

const open = defineModel<boolean>('open', { required: true })

const loading = ref(false)
const loadError = ref('')
const toggling = ref(false)
const rotating = ref(false)
const access = ref<WorkflowExternalApiAccess | null>(null)
const apiKeys = ref<WorkflowExternalApiKey[]>([])
const keysLoadError = ref('')
const keysLoading = ref(false)
const newKeyName = ref('')
const newKeyExpiresDays = ref<number | undefined>(undefined)
const newKeyRateLimit = ref<number | undefined>(undefined)
const creatingKey = ref(false)
const revokingKeyId = ref<string | null>(null)
const revealedSecret = ref<string | null>(null)
const includeSecretInExamples = ref(false)
const activeExampleTab = ref('run')

const activeKeysCount = computed(() => apiKeys.value.filter((k) => k.active).length)

let requestGeneration = 0
let keysRequestGeneration = 0

const displayWorkflowName = computed(
  () => access.value?.workflowName || props.workflowName || props.workflowId || '-',
)

const apiOrigin = computed(() => {
  if (typeof window !== 'undefined' && window.location?.origin) {
    return window.location.origin
  }
  return 'http://localhost:18603'
})

const secretPlaceholder = computed(() => (
  includeSecretInExamples.value && revealedSecret.value
    ? revealedSecret.value
    : '<YOUR_WORKFLOW_SECRET>'
))

const sampleRequestBody = computed(() => {
  const payload: Record<string, unknown> = {}
  if (props.sampleInputs && Object.keys(props.sampleInputs).length > 0) {
    payload.inputs = props.sampleInputs
  } else {
    payload.inputs = {}
    payload.message = '请输入请求内容'
  }
  return JSON.stringify(payload, null, 2)
})

const employeePortalShareUrl = computed(() => (
  `${apiOrigin.value}/my/ai-tools?tab=workflows&workflowId=${encodeURIComponent(access.value?.workflowId || props.workflowId)}`
))

function endpointUrl(suffix: string) {
  const base = access.value?.endpointBasePath || `/api/v1/workflows/${encodeURIComponent(props.workflowId)}`
  return `${apiOrigin.value}${base}${suffix}`
}

const runCurlSnippet = computed(() => [
  `curl -X POST "${endpointUrl('/run')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}" \\`,
  '  -H "Content-Type: application/json" \\',
  `  -d '${sampleRequestBody.value}'`,
].join('\n'))

const streamCurlSnippet = computed(() => [
  `curl -N -X POST "${endpointUrl('/stream')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}" \\`,
  '  -H "Content-Type: application/json" \\',
  '  -H "Accept: text/event-stream" \\',
  `  -d '${sampleRequestBody.value}'`,
].join('\n'))

const startCurlSnippet = computed(() => [
  `curl -X POST "${endpointUrl('/start')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}" \\`,
  '  -H "Content-Type: application/json" \\',
  `  -d '${sampleRequestBody.value}'`,
].join('\n'))

const pollCurlSnippet = computed(() => [
  `curl -X GET "${endpointUrl('/executions/<EXECUTION_ID>')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}"`,
].join('\n'))

const cancelCurlSnippet = computed(() => [
  `curl -X POST "${endpointUrl('/executions/<EXECUTION_ID>/cancel')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}"`,
].join('\n'))

const parametersCurlSnippet = computed(() => [
  `curl -X GET "${endpointUrl('/parameters')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}"`,
].join('\n'))

const traceCurlSnippet = computed(() => [
  `curl -X GET "${endpointUrl('/executions/<EXECUTION_ID>/trace')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}"`,
].join('\n'))

const uploadCurlSnippet = computed(() => [
  `curl -X POST "${endpointUrl('/files/upload')}" \\`,
  `  -H "Authorization: Bearer ${secretPlaceholder.value}" \\`,
  '  -F "file=@./contract.pdf"',
].join('\n'))

watch(
  [open, () => props.workflowId],
  ([isOpen, wfId], [, prevWfId]) => {
    if (wfId !== prevWfId) {
      revealedSecret.value = null
      includeSecretInExamples.value = false
      access.value = null
      apiKeys.value = []
      loadError.value = ''
      keysLoadError.value = ''
    }
    if (isOpen && wfId) {
      void loadAccess()
    }
  },
  { immediate: true },
)

async function loadAccess() {
  if (!props.workflowId) return
  const generation = ++requestGeneration
  const keysGen = ++keysRequestGeneration
  const targetWorkflowId = props.workflowId
  loading.value = true
  keysLoading.value = false
  loadError.value = ''
  keysLoadError.value = ''
  try {
    const [accessOutcome, keysOutcome] = await Promise.allSettled([
      getWorkflowExternalApiAccess(targetWorkflowId),
      listWorkflowExternalApiKeys(targetWorkflowId),
    ])
    if (generation !== requestGeneration || props.workflowId !== targetWorkflowId) return
    if (accessOutcome.status === 'rejected') {
      throw accessOutcome.reason
    }
    access.value = accessOutcome.value.data
    if (keysGen === keysRequestGeneration) {
      if (keysOutcome.status === 'fulfilled') {
        apiKeys.value = Array.isArray(keysOutcome.value.data) ? keysOutcome.value.data : []
        keysLoadError.value = ''
      } else {
        apiKeys.value = []
        keysLoadError.value = extractErrorMessage(keysOutcome.reason, '加载命名 API Key 列表失败')
      }
    }
  } catch (err) {
    if (generation !== requestGeneration) return
    loadError.value = extractErrorMessage(err, '加载对外 API 配置失败')
  } finally {
    if (generation === requestGeneration) {
      loading.value = false
    }
  }
}

async function reloadApiKeys() {
  if (!props.workflowId || keysLoading.value) return
  const keysGen = ++keysRequestGeneration
  const targetWorkflowId = props.workflowId
  keysLoading.value = true
  keysLoadError.value = ''
  try {
    const res = await listWorkflowExternalApiKeys(targetWorkflowId)
    if (keysGen !== keysRequestGeneration || props.workflowId !== targetWorkflowId) return
    apiKeys.value = Array.isArray(res.data) ? res.data : []
    keysLoadError.value = ''
  } catch (err) {
    if (keysGen !== keysRequestGeneration || props.workflowId !== targetWorkflowId) return
    apiKeys.value = []
    keysLoadError.value = extractErrorMessage(err, '加载命名 API Key 列表失败')
  } finally {
    if (keysGen === keysRequestGeneration) {
      keysLoading.value = false
    }
  }
}

async function handleToggleEnabled(nextValue: string | number | boolean) {
  if (!props.canManage || !props.workflowId || toggling.value) return
  const enabled = Boolean(nextValue)
  const generation = ++requestGeneration
  toggling.value = true
  try {
    const res = await updateWorkflowExternalApiEnabled(props.workflowId, enabled)
    if (generation !== requestGeneration) return
    access.value = res.data.access
    if (res.data.secret) {
      revealedSecret.value = res.data.secret
      ElMessage.success('已开启对外 API 并生成访问秘钥，请立即复制保存')
    } else {
      ElMessage.success(enabled ? '已开启对外 API 访问' : '已关闭对外 API 访问')
    }
  } catch (err) {
    if (generation !== requestGeneration) return
    ElMessage.error(extractErrorMessage(err, '更新对外 API 开关失败'))
  } finally {
    if (generation === requestGeneration) {
      toggling.value = false
    }
  }
}

async function handleRotateSecret() {
  if (!props.canManage || !props.workflowId || rotating.value) return
  try {
    await ElMessageBox.confirm(
      '重置后旧秘钥将立即失效，所有使用旧秘钥的外部调用都会返回 401。确定生成新秘钥吗？',
      '重置访问秘钥',
      {
        confirmButtonText: '确认重置',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }

  const generation = ++requestGeneration
  rotating.value = true
  try {
    const res = await rotateWorkflowExternalApiSecret(props.workflowId)
    if (generation !== requestGeneration) return
    access.value = res.data.access
    revealedSecret.value = res.data.secret
    ElMessage.success('已生成新秘钥，旧秘钥已失效，请立即复制保存')
  } catch (err) {
    if (generation !== requestGeneration) return
    ElMessage.error(extractErrorMessage(err, '重置访问秘钥失败'))
  } finally {
    if (generation === requestGeneration) {
      rotating.value = false
    }
  }
}

function dismissRevealedSecret() {
  revealedSecret.value = null
  includeSecretInExamples.value = false
}

async function handleCreateKey() {
  if (!props.canManage || !props.workflowId || creatingKey.value) return
  const name = newKeyName.value.trim()
  if (!name) return
  creatingKey.value = true
  try {
    const res = await createWorkflowExternalApiKey(props.workflowId, {
      name,
      expiresInDays: newKeyExpiresDays.value ?? null,
      rateLimitPerMinute: newKeyRateLimit.value ?? null,
    })
    apiKeys.value = [res.data.key, ...apiKeys.value]
    keysLoadError.value = ''
    revealedSecret.value = res.data.secret
    newKeyName.value = ''
    newKeyExpiresDays.value = undefined
    newKeyRateLimit.value = undefined
    ElMessage.success(`已创建 API Key「${res.data.key.name}」，请立即复制保存明文秘钥`)
  } catch (err) {
    ElMessage.error(extractErrorMessage(err, '创建 API Key 失败'))
  } finally {
    creatingKey.value = false
  }
}

async function handleRevokeKey(item: WorkflowExternalApiKey) {
  if (!props.canManage || !props.workflowId || revokingKeyId.value) return
  try {
    await ElMessageBox.confirm(
      `吊销后，使用「${item.name}」（${item.secretHint}）的外部调用将立即返回 401。确定吊销吗？`,
      '吊销 API Key',
      {
        confirmButtonText: '确认吊销',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }
  revokingKeyId.value = item.keyId
  try {
    const res = await revokeWorkflowExternalApiKey(props.workflowId, item.keyId)
    apiKeys.value = apiKeys.value.map((k) => (k.keyId === item.keyId ? res.data : k))
    ElMessage.success(`已吊销 API Key「${item.name}」`)
  } catch (err) {
    ElMessage.error(extractErrorMessage(err, '吊销 API Key 失败'))
  } finally {
    revokingKeyId.value = null
  }
}

function keyStatusLabel(item: WorkflowExternalApiKey) {
  if (item.revokedAt) return '已吊销'
  if (!item.active) return '已过期'
  return '有效'
}

function keyStatusTagType(item: WorkflowExternalApiKey): 'success' | 'danger' | 'warning' {
  if (item.revokedAt) return 'danger'
  if (!item.active) return 'warning'
  return 'success'
}

function handleClosed() {
  requestGeneration += 1
  keysRequestGeneration += 1
  keysLoading.value = false
  dismissRevealedSecret()
}

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success(`已复制${label}`)
  } catch {
    ElMessage.warning('当前浏览器环境不支持自动复制，请手动选择复制')
  }
}

function formatTime(value: string | null | undefined) {
  if (!value) return '暂无记录'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return date.toLocaleString('zh-CN', { hour12: false })
}

function extractErrorMessage(err: unknown, fallback: string) {
  const candidate = err as { response?: { data?: { message?: string } }; message?: string } | null
  return candidate?.response?.data?.message || candidate?.message || fallback
}
</script>

<style scoped lang="scss">
.ext-api-loading {
  padding: 12px 4px;
}

.ext-api-error {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ext-api-retry {
  display: flex;
  justify-content: flex-end;
}

.ext-api-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ext-api-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ext-api-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.ext-api-card-title {
  color: var(--text-primary);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.4;
}

.ext-api-card-desc {
  margin-top: 4px;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.55;
}

.ext-api-switch-wrap {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.ext-api-meta-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border-divider);
}

.ext-api-meta-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.ext-api-meta-full {
  grid-column: 1 / -1;
}

.ext-api-meta-label {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 500;
}

.ext-api-meta-value {
  color: var(--text-primary);
  font-size: 13px;
  word-break: break-all;
}

.ext-api-mono {
  font-family: 'JetBrains Mono', Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
  color: var(--text-primary);
  word-break: break-all;
}

.ext-api-copy-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ext-api-secret-reveal {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border-radius: 10px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 40%, var(--border-subtle));
  background: color-mix(in srgb, var(--status-warning) 8%, var(--surface-solid-overlay));
}

.ext-api-secret-reveal-head {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
  color: var(--text-secondary);
}

.ext-api-secret-reveal-head strong {
  color: var(--text-primary);
  font-size: 13px;
}

.ext-api-secret-input {
  flex: 1 1 260px;
  min-width: 0;
}

.ext-api-secret-input :deep(input) {
  font-family: 'JetBrains Mono', Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
}

.ext-api-keys-error {
  padding-top: 8px;
  border-top: 1px solid var(--border-divider);
}

.ext-api-empty-secret {
  color: var(--text-muted);
  font-size: 13px;
  padding-top: 8px;
  border-top: 1px solid var(--border-divider);
}

.ext-api-key-create-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ext-api-key-name-input {
  flex: 1 1 180px;
  min-width: 150px;
}

.ext-api-key-num-input {
  width: 132px;
}

.ext-api-key-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--border-divider);
}

.ext-api-key-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
}

.ext-api-key-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  flex: 1 1 auto;
}

.ext-api-key-title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ext-api-key-name {
  color: var(--text-primary);
  font-size: 13px;
  font-weight: 600;
}

.ext-api-key-sub {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  color: var(--text-muted);
  font-size: 11px;
}

.ext-api-endpoint-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  margin-bottom: 10px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  background: var(--surface-solid-control);
}

.ext-api-url {
  flex: 1 1 auto;
  min-width: 0;
}

.ext-api-code-block {
  margin-bottom: 12px;
  border-radius: 8px;
  border: 1px solid var(--border-subtle);
  overflow: hidden;
  background: var(--surface-solid-control);
}

.ext-api-code-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px;
  border-bottom: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 12px;
}

.ext-api-pre {
  margin: 0;
  padding: 10px 12px;
  overflow-x: auto;
  font-family: 'JetBrains Mono', Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.55;
  color: var(--text-primary);
}

.ext-api-notes {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 640px) {
  .ext-api-meta-grid {
    grid-template-columns: 1fr;
  }
}
</style>
