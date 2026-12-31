<script setup lang="ts">
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Connection, Tools, VideoPlay } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import {
  debugPageActionCatalog,
  getPageActionDebugResult,
  listPageActionCatalog,
  type PageActionEventView,
} from '@/api/embedOps'
import type { ProjectPage, ProjectPageAction } from '@/types/pageWorkbench'
import {
  pageWorkbenchActionTitle,
  pageWorkbenchPageName,
} from '@/utils/pageWorkbenchPresentation'

const props = defineProps<{
  page: ProjectPage
  initialActionId?: number | null
}>()

const emit = defineEmits<{
  actions: [page: ProjectPage]
  diagnostics: [page: ProjectPage]
  success: [page: ProjectPage]
}>()

const selectedActionId = ref<number | null>(null)
const argsJson = ref('{}')
const loading = ref(false)
const status = ref('')
const message = ref('')
const resultJson = ref('')
const requestId = ref('')
let executionSequence = 0

const selectedAction = computed(() => props.page.actions.find(
  (action) => action.id === selectedActionId.value,
) || null)

function resetExecution(action?: ProjectPageAction | null) {
  executionSequence += 1
  loading.value = false
  argsJson.value = JSON.stringify(action?.sampleArgs || {}, null, 2)
  status.value = ''
  message.value = ''
  resultJson.value = ''
  requestId.value = ''
}

watch(
  [
    () => props.page.id,
    () => props.initialActionId,
    () => props.page.actions.map((action) => action.id).join(','),
  ],
  () => {
    const requested = props.page.actions.find(
      (action) => action.id === props.initialActionId,
    )
    const action = requested || props.page.actions[0] || null
    selectedActionId.value = action?.id || null
    resetExecution(action)
  },
  { immediate: true },
)

watch(selectedActionId, (actionId, previousActionId) => {
  if (actionId === previousActionId) return
  resetExecution(props.page.actions.find((action) => action.id === actionId))
})

onBeforeUnmount(() => {
  executionSequence += 1
})

function statusLabel(value: string) {
  const labels: Record<string, string> = {
    REQUESTED: '等待业务页面执行',
    SUCCESS: '执行成功',
    FAILED: '执行失败',
    CANCELLED: '已取消',
    ACTION_NOT_FOUND: '业务页面未注册该操作',
    FORBIDDEN: '无权执行',
    TIMEOUT: '执行超时',
    NO_ACTIVE_SESSION: '没有在线页面会话',
  }
  return labels[value] || value || '尚未执行'
}

function statusType(value: string): 'success' | 'warning' | 'info' | 'danger' {
  if (value === 'SUCCESS') return 'success'
  if (value === 'REQUESTED') return 'warning'
  if (!value) return 'info'
  return 'danger'
}

function prettyResult(value: string) {
  if (!value) return ''
  try {
    return JSON.stringify(JSON.parse(value), null, 2)
  } catch {
    return value
  }
}

function parseArgs() {
  const parsed = JSON.parse(argsJson.value || '{}') as unknown
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('输入参数必须是 JSON 对象')
  }
  return parsed as Record<string, unknown>
}

async function waitForResult(id: string, sequence: number) {
  let latest: PageActionEventView | null = null
  for (let attempt = 0; attempt < 40; attempt += 1) {
    await new Promise((resolve) => window.setTimeout(resolve, 500))
    if (sequence !== executionSequence) return null
    const response = await getPageActionDebugResult(id)
    latest = response.data
    if (latest.status !== 'REQUESTED') return latest
  }
  return latest
}

async function runDebug() {
  const action = selectedAction.value
  if (!action) return

  const sequence = ++executionSequence
  loading.value = true
  status.value = ''
  message.value = ''
  resultJson.value = ''
  requestId.value = ''
  try {
    const args = parseArgs()
    const catalogResponse = await listPageActionCatalog({
      projectCode: props.page.projectCode,
      pageKey: props.page.pageKey,
      status: 'ACTIVE',
      limit: 500,
    })
    if (sequence !== executionSequence) return
    const matches = (catalogResponse.data || []).filter(
      (item) => item.projectCode === props.page.projectCode && item.pageKey === props.page.pageKey
        && item.actionKey === action.actionKey && item.status === 'ACTIVE',
    )
    if (matches.length !== 1) {
      throw new Error(`无法唯一确认当前页面已启用的 ${action.actionKey}，请核对上报目录。`)
    }

    const response = await debugPageActionCatalog(matches[0].id, { args })
    if (sequence !== executionSequence) return
    const request = response.data
    status.value = request.status
    message.value = request.status === 'NO_ACTIVE_SESSION'
      ? '没有找到当前页面的在线 SDK 会话。请保持业务页面打开并至少发送一次对话消息后重试。'
      : '调试请求已发送，正在等待业务页面执行。'
    requestId.value = request.requestId || ''
    if (!request.requestId) {
      ElMessage.warning(message.value)
      return
    }

    const result = await waitForResult(request.requestId, sequence)
    if (sequence !== executionSequence) return
    if (!result || result.status === 'REQUESTED') {
      status.value = 'TIMEOUT'
      message.value = '业务页面在 20 秒内没有回传结果。请确认页面保持打开、Page Bridge 已注册该操作后重试。'
      return
    }

    status.value = result.status
    message.value = result.status === 'SUCCESS'
      ? '业务页面已执行并回传真实结果。'
      : result.errorMessage || '业务页面已回传失败结果，请检查页面控制台和操作实现。'
    resultJson.value = result.resultJson || ''
    if (result.status === 'SUCCESS') {
      ElMessage.success('页面操作调试成功')
      emit('success', props.page)
    }
  } catch (error) {
    if (sequence !== executionSequence) return
    status.value = 'FAILED'
    message.value = (error as Error).message || '页面操作调试失败'
    ElMessage.error(message.value)
  } finally {
    if (sequence === executionSequence) loading.value = false
  }
}
</script>

<template>
  <section
    class="page-debug-inline"
    role="region"
    aria-labelledby="page-debug-inline-title"
  >
    <header class="resource-pane-heading">
      <div>
        <small>真实页面执行</small>
        <h3 id="page-debug-inline-title">调试验证</h3>
        <p>请求将发送到当前在线页面，并由 Page Bridge 执行后回传真实结果。</p>
      </div>
    </header>

    <template v-if="page.actions.length">
      <LiquidGlassNotice
        class="page-debug-inline__alert"
        title="请保持对应业务页面打开"
        description="在线页面需要携带有效 SDK 会话，并注册当前页面操作。"
        type="info"
        source="backdrop"
      />

      <div class="page-debug-inline__workspace">
        <aside class="page-debug-inline__catalog">
          <label for="page-debug-action-select">选择页面操作</label>
          <el-select
            id="page-debug-action-select"
            v-model="selectedActionId"
            placeholder="选择要验证的操作"
          >
            <el-option
              v-for="action in page.actions"
              :key="action.id"
              :label="pageWorkbenchActionTitle(action)"
              :value="action.id"
            />
          </el-select>

          <dl v-if="selectedAction" class="page-action-debug__identity">
            <div>
              <dt>页面</dt>
              <dd>{{ pageWorkbenchPageName(page) }}</dd>
            </div>
            <div>
              <dt>actionKey</dt>
              <dd>{{ selectedAction.actionKey }}</dd>
            </div>
          </dl>

          <div class="page-debug-inline__connection-note">
            <el-icon><Connection /></el-icon>
            <span>只展示真实请求状态，不使用前端计时器模拟执行成功。</span>
          </div>
        </aside>

        <article class="page-debug-inline__runner">
          <header>
            <div><small>请求参数</small><h4>输入参数（JSON 对象）</h4></div>
            <el-button
              type="primary"
              :icon="VideoPlay"
              :loading="loading"
              :disabled="!selectedAction"
              @click="runDebug"
            >
              {{ status ? '重新执行' : '执行调试' }}
            </el-button>
          </header>
          <el-input
            v-model="argsJson"
            type="textarea"
            :rows="8"
            spellcheck="false"
          />

          <section v-if="status" class="page-action-debug__result">
            <header>
              <strong>执行结果</strong>
              <el-tag :type="statusType(status)" effect="light">
                {{ statusLabel(status) }}
              </el-tag>
            </header>
            <p>{{ message }}</p>
            <small v-if="requestId">请求 ID：{{ requestId }}</small>
            <pre v-if="resultJson">{{ prettyResult(resultJson) }}</pre>
          </section>

          <footer v-if="status === 'SUCCESS'">
            <el-button size="small" @click="emit('diagnostics', page)">
              查看接入诊断
            </el-button>
          </footer>
        </article>
      </div>
    </template>

    <div v-else class="page-debug-inline__empty">
      <el-icon><Tools /></el-icon>
      <strong>还没有可验证的页面操作</strong>
      <p>先登记页面操作契约，保存后再通过真实页面会话执行调试。</p>
      <el-button type="primary" @click="emit('actions', page)">
        新增页面操作
      </el-button>
    </div>
  </section>
</template>

<style scoped>
.page-debug-inline {
  display: flex;
  min-width: 0;
  min-height: 0;
  flex: 1;
  flex-direction: column;
  padding: var(--layout-panel-padding);
  overflow-y: auto;
  background: transparent;
  scrollbar-gutter: stable;
  scrollbar-width: thin;
}

.page-debug-inline__alert {
  margin-top: 14px;
}

.page-debug-inline__workspace {
  display: grid;
  min-width: 0;
  min-height: 0;
  flex: 1;
  align-items: start;
  gap: 12px;
  margin-top: 14px;
  grid-template-columns: 280px minmax(0, 1fr);
}

.page-debug-inline__catalog,
.page-debug-inline__runner {
  min-width: 0;
  padding: 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-reading-header);
  box-shadow: 0 8px 24px rgb(var(--brand-primary-rgb) / 0.04);
}

.page-debug-inline__catalog {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.page-debug-inline__catalog > label {
  color: var(--text-secondary);
  font-size: 0.72rem;
  font-weight: 800;
}

.page-debug-inline__catalog .el-select {
  width: 100%;
}

.page-debug-inline__catalog .page-action-debug__identity {
  grid-template-columns: 1fr;
}

.page-debug-inline__connection-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 11px 12px;
  border-radius: var(--radius-sm);
  background: color-mix(in srgb, var(--brand-primary) 5%, transparent);
  color: var(--text-muted);
  font-size: 0.67rem;
  line-height: 1.55;
}

.page-debug-inline__connection-note .el-icon {
  flex: 0 0 auto;
  margin-top: 2px;
  color: var(--brand-active);
  font-size: 14px;
}

.page-debug-inline__runner {
  display: flex;
  min-height: 326px;
  flex-direction: column;
  gap: 14px;
}

.page-debug-inline__runner > header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.page-debug-inline__runner > header small,
.page-debug-inline__runner > header h4 {
  display: block;
  margin: 0;
}

.page-debug-inline__runner > header small {
  color: var(--brand-active);
  font-size: 0.64rem;
  font-weight: 800;
}

.page-debug-inline__runner > header h4 {
  margin-top: 3px;
  color: var(--text-primary);
  font-size: 0.9rem;
}

.page-debug-inline__runner > footer {
  display: flex;
  justify-content: flex-end;
}

.page-debug-inline__empty {
  display: grid;
  min-height: 300px;
  flex: 1;
  place-items: center;
  align-content: center;
  gap: 8px;
  color: var(--text-muted);
  text-align: center;
}

.page-debug-inline__empty > .el-icon {
  display: grid;
  width: 48px;
  height: 48px;
  place-items: center;
  border: 1px dashed color-mix(in srgb, var(--brand-primary) 38%, var(--border-subtle));
  border-radius: 15px;
  background: color-mix(in srgb, var(--brand-primary) 6%, transparent);
  color: var(--brand-active);
  font-size: 21px;
}

.page-debug-inline__empty strong {
  margin-top: 4px;
  color: var(--text-secondary);
  font-size: 0.86rem;
}

.page-debug-inline__empty p {
  max-width: 360px;
  margin: 0 0 6px;
  font-size: 0.7rem;
  line-height: 1.55;
}

.page-action-debug__identity {
  display: grid;
  grid-template-columns: minmax(0, 0.8fr) minmax(0, 1fr) minmax(0, 1.25fr);
  gap: 10px;
  margin: 0;
}

.page-action-debug__identity > div {
  min-width: 0;
  padding: 12px 14px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: color-mix(in srgb, var(--surface-solid-control) 76%, transparent);
}

.page-action-debug__identity dt {
  margin-bottom: 5px;
  color: var(--text-muted);
  font-size: 0.74rem;
}

.page-action-debug__identity dd {
  overflow: hidden;
  margin: 0;
  color: var(--text-primary);
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.page-action-debug__result {
  padding: 14px 16px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: color-mix(in srgb, var(--surface-solid-control) 80%, transparent);
}

.page-action-debug__result header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.page-action-debug__result p {
  margin: 10px 0 0;
  color: var(--text-secondary);
  line-height: 1.6;
}

.page-action-debug__result > small {
  display: block;
  margin-top: 6px;
  color: var(--text-muted);
  font-size: 0.68rem;
  word-break: break-all;
}

.page-action-debug__result pre {
  max-height: 260px;
  margin: 12px 0 0;
  overflow: auto;
  padding: 12px;
  border-radius: 8px;
  background: var(--surface-hover);
  color: var(--text-primary);
  font-size: 0.78rem;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}

@media (max-width: 720px) {
  .page-action-debug__identity {
    grid-template-columns: 1fr;
  }
}

.resource-pane-heading {
  display: flex;
  min-height: 60px;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}

.resource-pane-heading small,
.resource-pane-heading h3,
.resource-pane-heading p {
  display: block;
  margin: 0;
}

.resource-pane-heading small {
  color: var(--brand-active);
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.04em;
  line-height: 12px;
}

.resource-pane-heading h3 {
  margin-top: 4px;
  color: var(--text-primary);
  font-size: 17px;
  line-height: 22px;
  letter-spacing: -0.02em;
}

.resource-pane-heading p {
  margin-top: 5px;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
}

@media (max-width: 720px) {
  .page-debug-inline {
    padding: 14px;
  }

  .page-debug-inline .resource-pane-heading,
  .page-debug-inline__runner > header {
    flex-direction: column;
  }

  .resource-pane-heading p {
    white-space: normal;
  }

  .page-debug-inline__workspace {
    grid-template-columns: 1fr;
  }

  .page-debug-inline__runner > header .el-button {
    width: 100%;
  }
}
</style>
