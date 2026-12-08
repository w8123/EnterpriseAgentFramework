<template>
  <div
    class="workflow-inspector"
    :class="`is-${panel}`"
    role="region"
    :aria-label="panel === 'validation' ? '草稿检查' : '流程变量'"
    @mousedown.stop
    @click.stop
  >
    <section v-if="panel === 'validation'" class="inspector-section app-frosted-overlay">
      <div class="inspector-head">
        <div class="inspector-title">
          <span class="inspector-title-icon is-validation">
            <el-icon><CircleCheck /></el-icon>
          </span>
          <div>
            <strong>草稿检查</strong>
            <small>画布结构与运行时发布门禁</small>
          </div>
        </div>
        <div class="inspector-head-actions">
          <el-tag size="small" round :type="validationTagType">
            {{ validationLabel }}
          </el-tag>
          <button class="inspector-close" type="button" aria-label="关闭草稿检查" @click="emit('close')">
            <el-icon><Close /></el-icon>
          </button>
        </div>
      </div>
      <div class="inspector-body">
        <div v-if="graphLintItems.length" class="inspector-list">
          <button
            v-for="item in visibleLintItems"
            :key="item.level + '-' + (item.nodeId || item.edgeId || item.message)"
            class="inspector-item"
            :class="item.level"
            type="button"
            @click="emit('focus-lint', item)"
          >
            <span>{{ item.level === 'error' ? '阻断' : '提醒' }}</span>
            <em>{{ item.message }}</em>
            <el-icon class="inspector-item-arrow"><ArrowRight /></el-icon>
          </button>
          <button
            v-if="graphLintItems.length > LINT_COLLAPSE_LIMIT"
            type="button"
            class="inspector-toggle-more"
            @click="showAllLint = !showAllLint"
          >
            {{ showAllLint ? '收起画布检查' : `展开全部 ${graphLintItems.length} 项画布检查` }}
          </button>
        </div>
        <div v-if="runtimeValidationItems.length" class="inspector-list runtime-validation-list">
          <button
            v-for="item in visibleRuntimeItems"
            :key="item.level + '-' + item.code + '-' + (item.target || item.message)"
            class="inspector-item"
            :class="item.level"
            type="button"
            :title="item.code ? `${item.code}: ${item.message}` : item.message"
            @click="emit('focus-runtime', item.target)"
          >
            <span>{{ item.level === 'error' ? '发布阻断' : '运行提醒' }}</span>
            <em>{{ formatRuntimeMessage(item) }}</em>
            <el-icon class="inspector-item-arrow"><ArrowRight /></el-icon>
          </button>
          <button
            v-if="runtimeValidationItems.length > LINT_COLLAPSE_LIMIT"
            type="button"
            class="inspector-toggle-more"
            @click="showAllRuntime = !showAllRuntime"
          >
            {{ showAllRuntime ? '收起运行校验' : `展开全部 ${runtimeValidationItems.length} 项运行校验` }}
          </button>
        </div>
        <div v-if="validationRequestError" class="inspector-empty-state is-error">
          <span class="inspector-empty-icon"><Close /></span>
          <div>
            <strong>发布校验暂不可用</strong>
            <span>{{ validationRequestError }}</span>
          </div>
        </div>
        <div v-else-if="!graphLintItems.length && !runtimeValidationItems.length" class="inspector-empty-state">
          <span class="inspector-empty-icon"><CircleCheck /></span>
          <div>
            <strong>{{ validationValid ? '草稿检查通过' : '画布结构检查通过' }}</strong>
            <span>{{ validationValid
              ? '画布与运行时配置均已满足发布要求。'
              : '运行“校验”可继续确认模型、资源与运行时配置。' }}</span>
          </div>
        </div>
      </div>
    </section>
    <section v-else class="inspector-section app-frosted-overlay">
      <div class="inspector-head">
        <div class="inspector-title">
          <span class="inspector-title-icon is-variable">
            <el-icon><Coin /></el-icon>
          </span>
          <div>
            <strong>变量检查器</strong>
            <small>查看声明目录、最近试跑实时值，或直接编辑覆盖 / Mock 后重跑</small>
          </div>
        </div>
        <div class="inspector-head-actions">
          <div class="inspector-mode-tabs" role="tablist" aria-label="变量面板视图">
            <button
              type="button"
              role="tab"
              class="inspector-mode-tab"
              :class="{ 'is-active': variableTab === 'live' }"
              :aria-selected="variableTab === 'live'"
              @click="variableTab = 'live'"
            >
              实时检查
              <span v-if="liveVariableEntries.length" class="tab-pill">{{ liveVariableEntries.length }}</span>
            </button>
            <button
              type="button"
              role="tab"
              class="inspector-mode-tab"
              :class="{ 'is-active': variableTab === 'catalog' }"
              :aria-selected="variableTab === 'catalog'"
              @click="variableTab = 'catalog'"
            >
              声明目录
              <span class="tab-pill">{{ graphVariables.length }}</span>
            </button>
          </div>
          <button class="inspector-close" type="button" aria-label="关闭变量面板" @click="emit('close')">
            <el-icon><Close /></el-icon>
          </button>
        </div>
      </div>

      <div v-if="variableTab === 'live'" class="inspector-body inspector-live-body">
        <div class="live-toolbar">
          <input
            v-model="liveFilter"
            type="text"
            class="live-search-input"
            placeholder="过滤变量路径（如 nodeOutput / params / var）..."
            aria-label="过滤实时变量"
          />
          <span v-if="activeMockCount > 0" class="live-mock-summary">
            已启用 {{ activeMockCount }} 项 Mock / 覆盖
          </span>
        </div>

        <div v-if="filteredLiveGroups.length" class="live-var-groups">
          <div v-for="group in filteredLiveGroups" :key="group.key" class="live-var-group">
            <div class="live-var-group-head">
              <strong>{{ group.label }}</strong>
              <span>{{ group.items.length }} 项</span>
            </div>
            <div v-for="entry in group.items" :key="entry.path" class="live-var-card" :class="{ 'is-modified': entry.isPinned || entry.isOverridden }">
              <div class="live-var-card-head">
                <div class="live-var-path-wrap">
                  <code class="live-var-path">{{ entry.path }}</code>
                  <span v-if="entry.isPinned" class="live-badge is-pinned">已 Mock</span>
                  <span v-else-if="entry.isOverridden" class="live-badge is-override">已覆盖</span>
                </div>
                <div class="live-var-actions">
                  <button
                    v-if="entry.nodeId"
                    type="button"
                    class="live-btn"
                    @click="emit('select-node', entry.nodeId)"
                  >
                    定位
                  </button>
                  <button
                    v-if="entry.editable"
                    type="button"
                    class="live-btn is-primary"
                    @click="startEditEntry(entry)"
                  >
                    {{ editingPath === entry.path ? '编辑中' : (entry.kind === 'nodeOutput' ? '编辑 / Mock' : '编辑覆盖') }}
                  </button>
                  <button
                    v-if="entry.isPinned || entry.isOverridden"
                    type="button"
                    class="live-btn is-danger"
                    @click="resetEntry(entry)"
                  >
                    重置
                  </button>
                </div>
              </div>

              <div v-if="editingPath === entry.path" class="live-var-editor">
                <textarea
                  v-model="editingText"
                  rows="3"
                  class="live-editor-textarea"
                  placeholder="输入 JSON 对象 / 数组 / 布尔 / 数字或纯文本"
                  :aria-label="`编辑 ${entry.path}`"
                />
                <div class="live-editor-actions">
                  <button type="button" class="live-btn is-primary" @click="saveEditEntry(entry)">保存并生效</button>
                  <button type="button" class="live-btn" @click="cancelEdit">取消</button>
                </div>
              </div>
              <div v-else class="live-var-value">
                <StudioJsonTree :value="entry.effectiveValue" :root-path="entry.path" :initial-expand-depth="1" compact />
              </div>
            </div>
          </div>
        </div>

        <div v-else class="inspector-empty-state">
          <span class="inspector-empty-icon"><Coin /></span>
          <div>
            <strong>{{ liveFilter.trim() ? '没有匹配的实时变量' : '暂无最近一次试跑的实时变量' }}</strong>
            <span>{{ liveFilter.trim()
              ? '请更换过滤关键字，或切换到「声明目录」查看所有变量定义。'
              : '运行一次沙箱调试后，这里将实时展示各节点输出与变量树，并支持在线编辑覆盖 / Mock 后重跑。' }}</span>
          </div>
        </div>

        <div v-if="activeMockCount > 0 || hasLiveSnapshot" class="live-footer">
          <span class="live-footer-hint">
            {{ activeMockCount > 0 ? '修改后的值仅在沙箱试跑生效，不会影响已发布版本。' : '点击任意节点输出或变量即可在线编辑并覆写。' }}
          </span>
          <div class="live-footer-actions">
            <button
              v-if="activeMockCount > 0"
              type="button"
              class="live-btn is-danger"
              @click="emit('clear-all-mocks')"
            >
              清空全部覆盖
            </button>
            <button
              type="button"
              class="live-btn is-run"
              :disabled="debugLoading"
              @click="emit('run-with-overrides')"
            >
              {{ debugLoading ? '运行中...' : (activeMockCount > 0 ? '用当前覆盖试跑' : '打开调试试跑') }}
            </button>
          </div>
        </div>
      </div>

      <div v-else class="inspector-body">
        <div v-if="graphVariables.length" class="variable-chips">
          <button
            v-for="item in visibleVariables"
            :key="item.name"
            class="variable-chip"
            type="button"
            :title="`${item.name} · ${item.source}`"
            @click="emit('select-node', item.nodeId)"
          >
            <span class="variable-chip-icon"><Coin /></span>
            <span class="variable-chip-content">
              <span class="variable-chip-top">
                <code>{{ item.name }}</code>
                <span class="variable-type-pill">{{ formatVariableTypeBadge(item.valueType) }}</span>
              </span>
              <small>来源：{{ item.source }}</small>
            </span>
            <el-icon><ArrowRight /></el-icon>
          </button>
        </div>
        <div v-else class="inspector-empty-state">
          <span class="inspector-empty-icon"><Coin /></span>
          <div>
            <strong>暂无流程变量</strong>
            <span>配置节点输出别名后，可在后续节点中直接引用。</span>
          </div>
        </div>
        <div v-if="graphVariables.length > VAR_COLLAPSE_LIMIT" class="inspector-more-hint">
          <button type="button" class="inspector-toggle-more" @click="showAllVars = !showAllVars">
            {{ showAllVars ? `收起（共 ${graphVariables.length} 个）` : `展开全部 ${graphVariables.length} 个变量` }}
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ArrowRight, CircleCheck, Close, Coin } from '@element-plus/icons-vue'
import type { GraphLintItem, WorkflowStudioGraphVariable } from '../composables/useWorkflowStudioGraphAnalysis'
import { formatVariableTypeBadge } from '../studio-panels/variableOptions'
import StudioJsonTree from './StudioJsonTree.vue'

export interface StudioRuntimeValidationItem {
  level: 'error' | 'warning'
  code?: string
  target?: string | null
  message: string
}

const LINT_COLLAPSE_LIMIT = 5
const VAR_COLLAPSE_LIMIT = 12

const NODE_TYPE_ZH: Record<string, string> = {
  KNOWLEDGE_RETRIEVAL: '知识检索',
  KNOWLEDGE_WRITE: '知识写入',
  HTTP_REQUEST: 'HTTP 请求',
  HUMAN_APPROVAL: '人工确认',
  LOOP: '循环控制',
  PARALLEL: '并行分支',
  SUB_WORKFLOW: '子流程',
  LIST_OPERATOR: '列表处理',
  CODE: '代码',
  INTERACTION: '交互',
  PAGE_ACTION: '页面动作',
  PARAMETER_EXTRACT: '参数提取',
  INTENT_CLASSIFIER: '意图分类',
  VARIABLE_AGGREGATOR: '变量聚合',
  VARIABLE_ASSIGN: '变量赋值',
  TEMPLATE: '文本模板',
  LLM: '大模型',
  TOOL: '业务方法 / API',
  ANSWER: '回复',
  USER_INPUT: '用户输入',
}

/** Floating panel above the canvas status bar: draft checks or the variables later nodes can reference. */
const props = defineProps<{
  panel: 'validation' | 'variables'
  validationLabel: string
  validationTagType: 'danger' | 'warning' | 'success' | 'info'
  validationValid: boolean
  validationRequestError: string
  graphLintItems: GraphLintItem[]
  runtimeValidationItems: StudioRuntimeValidationItem[]
  graphVariables: WorkflowStudioGraphVariable[]
  liveStateSnapshot?: Record<string, unknown> | null
  pinnedOutputs?: Record<string, unknown>
  variableOverrides?: Record<string, unknown>
  debugLoading?: boolean
}>()

const emit = defineEmits<{
  close: []
  'focus-lint': [item: GraphLintItem]
  'focus-runtime': [target?: string | null]
  'select-node': [nodeId: string]
  'pin-node-output': [nodeId: string, value: unknown]
  'unpin-node-output': [nodeId: string]
  'update-variable-override': [path: string, value: unknown]
  'remove-variable-override': [path: string]
  'clear-all-mocks': []
  'run-with-overrides': []
}>()

const showAllLint = ref(false)
const showAllRuntime = ref(false)
const showAllVars = ref(false)
const liveFilter = ref('')
const editingPath = ref<string | null>(null)
const editingText = ref('')

interface LiveVariableEntry {
  kind: 'nodeOutput' | 'params' | 'var' | 'env' | 'sys'
  path: string
  name: string
  nodeId?: string
  effectiveValue: unknown
  editable: boolean
  isPinned: boolean
  isOverridden: boolean
}

const activeMockCount = computed(
  () => Object.keys(props.pinnedOutputs || {}).length + Object.keys(props.variableOverrides || {}).length,
)

const hasLiveSnapshot = computed(
  () => Boolean(props.liveStateSnapshot && Object.keys(props.liveStateSnapshot).length > 0),
)

const variableTab = ref<'live' | 'catalog'>(
  hasLiveSnapshot.value || activeMockCount.value > 0 ? 'live' : 'catalog',
)

watch(
  () => [hasLiveSnapshot.value, activeMockCount.value] as const,
  ([hasLive, mocks], [prevLive, prevMocks]) => {
    if ((!prevLive && hasLive) || (prevMocks === 0 && mocks > 0)) {
      variableTab.value = 'live'
    }
  },
)

function asRecord(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : {}
}

const liveVariableEntries = computed<LiveVariableEntry[]>(() => {
  const snapshot = asRecord(props.liveStateSnapshot)
  const pinned = props.pinnedOutputs || {}
  const overrides = props.variableOverrides || {}
  const entries: LiveVariableEntry[] = []

  const nodeOutputs = asRecord(snapshot.nodeOutput)
  const nodeIds = new Set([...Object.keys(nodeOutputs), ...Object.keys(pinned)])
  for (const nodeId of nodeIds) {
    const isPinned = Object.prototype.hasOwnProperty.call(pinned, nodeId)
    entries.push({
      kind: 'nodeOutput',
      path: `nodeOutput.${nodeId}`,
      name: nodeId,
      nodeId,
      effectiveValue: isPinned ? pinned[nodeId] : nodeOutputs[nodeId],
      editable: true,
      isPinned,
      isOverridden: false,
    })
  }

  const paramsObj = asRecord(snapshot.params)
  const paramKeys = new Set([
    ...Object.keys(paramsObj),
    ...Object.keys(overrides).filter((k) => k.startsWith('params.')).map((k) => k.slice('params.'.length)),
  ])
  for (const key of paramKeys) {
    const path = `params.${key}`
    const isOverridden = Object.prototype.hasOwnProperty.call(overrides, path)
    entries.push({
      kind: 'params',
      path,
      name: key,
      effectiveValue: isOverridden ? overrides[path] : paramsObj[key],
      editable: true,
      isPinned: false,
      isOverridden,
    })
  }

  const varObj = asRecord(snapshot.var)
  const varKeys = new Set([
    ...Object.keys(varObj),
    ...Object.keys(overrides).filter((k) => k.startsWith('var.')).map((k) => k.slice('var.'.length)),
  ])
  for (const key of varKeys) {
    const path = `var.${key}`
    const isOverridden = Object.prototype.hasOwnProperty.call(overrides, path)
    entries.push({
      kind: 'var',
      path,
      name: key,
      effectiveValue: isOverridden ? overrides[path] : varObj[key],
      editable: true,
      isPinned: false,
      isOverridden,
    })
  }

  for (const [key, val] of Object.entries(asRecord(snapshot.env))) {
    entries.push({
      kind: 'env',
      path: `env.${key}`,
      name: key,
      effectiveValue: val,
      editable: false,
      isPinned: false,
      isOverridden: false,
    })
  }

  for (const [key, val] of Object.entries(asRecord(snapshot.sys))) {
    entries.push({
      kind: 'sys',
      path: `sys.${key}`,
      name: key,
      effectiveValue: val,
      editable: false,
      isPinned: false,
      isOverridden: false,
    })
  }

  return entries
})

const LIVE_GROUP_META: Array<{ key: LiveVariableEntry['kind']; label: string }> = [
  { key: 'nodeOutput', label: '节点输出 (nodeOutput)' },
  { key: 'params', label: '用户输入 (params)' },
  { key: 'var', label: '工作流变量 (var)' },
  { key: 'env', label: '环境变量 (env)' },
  { key: 'sys', label: '系统变量 (sys)' },
]

const filteredLiveGroups = computed(() => {
  const q = liveFilter.value.trim().toLowerCase()
  return LIVE_GROUP_META
    .map((group) => ({
      ...group,
      items: liveVariableEntries.value.filter(
        (entry) => entry.kind === group.key && (!q || entry.path.toLowerCase().includes(q)),
      ),
    }))
    .filter((group) => group.items.length > 0)
})

function startEditEntry(entry: LiveVariableEntry) {
  editingPath.value = entry.path
  if (typeof entry.effectiveValue === 'string') {
    editingText.value = entry.effectiveValue
  } else {
    try {
      editingText.value = JSON.stringify(entry.effectiveValue ?? '', null, 2)
    } catch {
      editingText.value = String(entry.effectiveValue ?? '')
    }
  }
}

function cancelEdit() {
  editingPath.value = null
  editingText.value = ''
}

function parseEditedValue(raw: string): unknown {
  const trimmed = raw.trim()
  if (!trimmed) return ''
  try {
    return JSON.parse(trimmed)
  } catch {
    return raw
  }
}

function saveEditEntry(entry: LiveVariableEntry) {
  const parsed = parseEditedValue(editingText.value)
  if (entry.kind === 'nodeOutput' && entry.nodeId) {
    emit('pin-node-output', entry.nodeId, parsed)
  } else {
    emit('update-variable-override', entry.path, parsed)
  }
  cancelEdit()
}

function resetEntry(entry: LiveVariableEntry) {
  if (entry.kind === 'nodeOutput' && entry.nodeId) {
    emit('unpin-node-output', entry.nodeId)
  } else {
    emit('remove-variable-override', entry.path)
  }
  if (editingPath.value === entry.path) cancelEdit()
}

const visibleLintItems = computed(() =>
  showAllLint.value ? props.graphLintItems : props.graphLintItems.slice(0, LINT_COLLAPSE_LIMIT),
)
const visibleRuntimeItems = computed(() =>
  showAllRuntime.value ? props.runtimeValidationItems : props.runtimeValidationItems.slice(0, LINT_COLLAPSE_LIMIT),
)
const visibleVariables = computed(() =>
  showAllVars.value ? props.graphVariables : props.graphVariables.slice(0, VAR_COLLAPSE_LIMIT),
)

function formatRuntimeMessage(item: StudioRuntimeValidationItem): string {
  const msg = item.message || ''
  if (item.code === 'GRAPH_NODE_BETA' || /^Node type ([A-Z0-9_]+) is BETA/i.test(msg)) {
    const match = msg.match(/Node type ([A-Z0-9_]+)/i)
    const rawType = match?.[1] || ''
    const label = NODE_TYPE_ZH[rawType] || rawType || '该'
    const targetPrefix = item.target ? `节点 ${item.target}（${label}）` : `${label}节点`
    return `${targetPrefix}处于 Beta 阶段，发布前建议通过完整调试与回归验证。`
  }
  return msg
}
</script>

<style scoped lang="scss">
.workflow-inspector {
  position: absolute;
  left: 50%;
  right: auto;
  bottom: 66px;
  transform: translateX(-50%);
  z-index: 9;
  width: min(720px, calc(100% - 32px));
  pointer-events: none;
}

.inspector-section {
  min-width: 0;
  overflow: hidden;
  pointer-events: auto;
}

.inspector-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-height: 66px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  background: var(--surface-glass-inset);
}

.inspector-title,
.inspector-head-actions {
  display: flex;
  align-items: center;
}

.inspector-title {
  min-width: 0;
  gap: 10px;
}

.inspector-title > div {
  display: grid;
  min-width: 0;
  gap: 3px;
}

.inspector-title strong {
  color: var(--el-text-color-primary);
  font-size: 15px;
  line-height: 1.2;
}

.inspector-title small {
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.inspector-title-icon {
  display: grid;
  flex: 0 0 auto;
  width: 36px;
  height: 36px;
  place-items: center;
  border-radius: 10px;
  font-size: 17px;
}

.inspector-title-icon.is-validation {
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
}

.inspector-title-icon.is-variable {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.inspector-head-actions {
  flex: 0 0 auto;
  gap: 8px;
}

.inspector-count {
  padding: 4px 9px;
  border-radius: 999px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 12px;
  font-weight: 700;
}

.inspector-close {
  display: grid;
  width: 30px;
  height: 30px;
  padding: 0;
  place-items: center;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--el-text-color-secondary);
  cursor: pointer;
}

.inspector-close:hover {
  background: var(--el-fill-color-light);
  color: var(--el-text-color-primary);
}

.inspector-body {
  max-height: min(300px, calc(100vh - 230px));
  padding: 12px 14px 14px;
  overflow-y: auto;
}

.inspector-list {
  display: grid;
  gap: 8px;
}

.runtime-validation-list {
  margin-top: 8px;
}

.inspector-item {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) 16px;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-width: 0;
  padding: 10px 11px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--surface-glass-inset);
  color: var(--el-text-color-primary);
  cursor: pointer;
  text-align: left;
  transition: transform 0.16s ease, border-color 0.16s ease, box-shadow 0.16s ease;
}

.inspector-item:hover {
  transform: translateY(-1px);
  border-color: var(--el-color-primary-light-5);
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.08);
}

.inspector-item > span {
  min-width: 48px;
  padding: 3px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.3;
  text-align: center;
  white-space: nowrap;
}

.inspector-item em {
  min-width: 0;
  color: var(--el-text-color-regular);
  font-size: 12px;
  font-style: normal;
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.inspector-item-arrow {
  color: var(--el-text-color-placeholder);
  font-size: 13px;
}

.inspector-empty-state {
  display: flex;
  align-items: center;
  gap: 11px;
  min-height: 64px;
  padding: 12px;
  border: 1px dashed var(--el-border-color);
  border-radius: 10px;
  background: var(--surface-glass-inset);
}

.inspector-empty-state.is-error {
  border-color: var(--el-color-danger-light-7);
  background: var(--el-color-danger-light-9);
}

.inspector-empty-icon {
  display: grid;
  flex: 0 0 auto;
  width: 34px;
  height: 34px;
  place-items: center;
  border-radius: 10px;
  background: var(--el-color-success-light-8);
  color: var(--el-color-success);
  font-size: 16px;
}

.inspector-empty-state.is-error .inspector-empty-icon {
  background: var(--el-color-danger-light-8);
  color: var(--el-color-danger);
}

.inspector-empty-state > div {
  display: grid;
  min-width: 0;
  gap: 3px;
}

.inspector-empty-state strong {
  color: var(--el-text-color-primary);
  font-size: 13px;
}

.inspector-empty-state > div > span {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.45;
}

.variable-chips {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 8px;
}

.variable-chip {
  display: grid;
  grid-template-columns: 32px minmax(0, 1fr) 16px;
  align-items: center;
  gap: 9px;
  min-width: 0;
  min-height: 58px;
  padding: 9px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--surface-glass-inset);
  color: var(--el-text-color-primary);
  cursor: pointer;
  text-align: left;
  transition: transform 0.16s ease, border-color 0.16s ease, box-shadow 0.16s ease;
}

.variable-chip:hover {
  transform: translateY(-1px);
  border-color: var(--el-color-primary-light-5);
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.08);
}

.variable-chip-icon {
  display: grid;
  width: 32px;
  height: 32px;
  place-items: center;
  border-radius: 9px;
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-size: 14px;
}

.variable-chip-content {
  display: grid;
  min-width: 0;
  gap: 4px;
}

.variable-chip code {
  overflow: hidden;
  color: var(--el-text-color-primary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12px;
  font-weight: 700;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.variable-chip small {
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 1.3;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.variable-chip > .el-icon {
  color: var(--el-text-color-placeholder);
  font-size: 13px;
}

.inspector-more-hint {
  margin-top: 10px;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  text-align: right;
}

.inspector-toggle-more {
  justify-self: end;
  padding: 4px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: 6px;
  background: var(--surface-glass-control);
  color: var(--brand-on-surface);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.inspector-toggle-more:hover {
  border-color: var(--border-focus);
}

.inspector-close:focus-visible,
.inspector-item:focus-visible,
.variable-chip:focus-visible {
  outline: 2px solid var(--el-color-primary-light-5);
  outline-offset: 2px;
}

.workflow-inspector.is-variables {
  width: min(860px, calc(100% - 36px));
}

.inspector-item.error {
  border-color: var(--el-color-danger-light-7);
  background: var(--el-color-danger-light-9);
}

.inspector-item.error > span {
  background: var(--el-color-danger-light-8);
  color: var(--el-color-danger);
}

.inspector-item.warning {
  border-color: var(--el-color-warning-light-7);
  background: var(--el-color-warning-light-9);
}

.inspector-item.warning > span {
  background: var(--el-color-warning-light-8);
  color: var(--el-color-warning-dark-2);
}

.inspector-mode-tabs {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 10px;
  background: var(--surface-glass-inset);
}

.inspector-mode-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.inspector-mode-tab.is-active {
  background: var(--surface-solid-panel);
  color: var(--brand-on-surface);
  box-shadow: var(--shadow-glass-node);
}

.tab-pill {
  padding: 0 5px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
  color: var(--brand-on-surface);
  font-size: 10px;
  font-weight: 700;
}

.inspector-live-body {
  max-height: min(380px, calc(100vh - 210px));
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.live-toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
}

.live-search-input {
  flex: 1;
  min-width: 0;
  padding: 6px 10px;
  border: 1px solid var(--border-readable);
  border-radius: 8px;
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-size: 12px;
  outline: none;
}

.live-search-input:focus {
  border-color: var(--brand-primary);
}

.live-mock-summary {
  flex-shrink: 0;
  padding: 3px 9px;
  border: 1px solid color-mix(in srgb, var(--status-warning) 36%, transparent);
  border-radius: 999px;
  background: color-mix(in srgb, var(--status-warning) 12%, transparent);
  color: var(--status-warning);
  font-size: 11px;
  font-weight: 700;
}

.live-var-groups {
  display: grid;
  gap: 10px;
}

.live-var-group {
  display: grid;
  gap: 6px;
}

.live-var-group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 2px;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
}

.live-var-card {
  display: grid;
  gap: 6px;
  padding: 8px 10px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 10px;
  background: var(--surface-glass-inset);
}

.live-var-card.is-modified {
  border-color: color-mix(in srgb, var(--status-warning) 48%, var(--border-glass-edge));
  background: color-mix(in srgb, var(--status-warning) 6%, var(--surface-glass-inset));
}

.live-var-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.live-var-path-wrap {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.live-var-path {
  color: var(--text-primary);
  font-family: 'Cascadia Code', 'Fira Code', ui-monospace, monospace;
  font-size: 12px;
  font-weight: 700;
}

.live-badge {
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 800;
}

.live-badge.is-pinned,
.live-badge.is-override {
  background: color-mix(in srgb, var(--status-warning) 16%, transparent);
  color: var(--status-warning);
}

.live-var-actions {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.live-btn {
  padding: 3px 8px;
  border: 1px solid var(--border-glass-edge);
  border-radius: 6px;
  background: var(--surface-solid-panel);
  color: var(--text-secondary);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}

.live-btn:hover:not(:disabled) {
  border-color: var(--brand-primary);
  color: var(--brand-on-surface);
}

.live-btn.is-primary {
  border-color: color-mix(in srgb, var(--brand-primary) 34%, transparent);
  color: var(--brand-on-surface);
}

.live-btn.is-run {
  border-color: var(--brand-primary);
  background: var(--brand-primary);
  color: var(--surface-solid-panel);
}

.live-btn.is-danger {
  border-color: color-mix(in srgb, var(--status-danger) 32%, transparent);
  color: var(--status-danger);
}

.live-var-editor {
  display: grid;
  gap: 6px;
}

.live-editor-textarea {
  width: 100%;
  padding: 7px 9px;
  border: 1px solid var(--brand-primary);
  border-radius: 8px;
  background: var(--surface-solid-control);
  color: var(--text-primary);
  font-family: 'Cascadia Code', 'Fira Code', ui-monospace, monospace;
  font-size: 12px;
  line-height: 1.5;
  box-sizing: border-box;
  outline: none;
}

.live-editor-actions {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
}

.live-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-top: 8px;
  border-top: 1px solid var(--border-glass-edge);
  flex-wrap: wrap;
}

.live-footer-hint {
  color: var(--text-muted);
  font-size: 11px;
}

.live-footer-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.variable-chip-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
}

.variable-type-pill {
  flex-shrink: 0;
  padding: 1px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-primary) 10%, transparent);
  color: var(--brand-on-surface);
  font-size: 10px;
  font-weight: 700;
}
</style>
