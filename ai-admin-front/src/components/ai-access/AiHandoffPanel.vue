<template>
  <div v-if="!scenario" class="ai-handoff__empty">找不到这个功能的提示词。</div>
  <div v-else class="ai-handoff">
    <slot name="notice" />

    <button
      v-if="hasActiveConnection"
      type="button"
      class="ai-handoff__connection is-connected"
      aria-label="已连接 AI 工具，管理或新增接入"
      title="管理 / 新增接入"
      data-testid="ai-handoff-connect"
      @click="openAccessDialog"
    >
      <span class="ai-handoff__head">
        <span class="ai-handoff__step is-connected" aria-hidden="true">
          <el-icon :size="12"><Select /></el-icon>
        </span>
        <span class="ai-handoff__connected-summary">
          <span class="ai-handoff__connected-title">已连接 AI 工具</span>
          <span class="ai-handoff__connected-meta">{{ activeConnections.length }} 个可用凭据</span>
        </span>
      </span>
      <el-icon class="ai-handoff__connect-arrow" :size="15" aria-hidden="true">
        <ArrowRight />
      </el-icon>
    </button>

    <section
      v-else
      class="ai-handoff__connection"
      aria-label="第一步：连接 AI 工具"
    >
      <div class="ai-handoff__head">
        <span class="ai-handoff__step" aria-hidden="true">1</span>
        <div>
          <h3>{{ connectionHeading }}</h3>
          <p>{{ connectionDescription }}</p>
        </div>
      </div>
      <LiquidGlassButton
        type="primary"
        source="backdrop"
        class="ai-handoff__connect-action"
        data-testid="ai-handoff-connect"
        @click="openAccessDialog"
      >{{ connectButtonLabel }}</LiquidGlassButton>
    </section>

    <slot
      v-if="$slots.task"
      name="task"
      :has-active-connection="hasActiveConnection"
      :copy-button-type="copyButtonType"
      :copy="copy"
      :copying="copying"
      :copied="copied"
      :copy-error="copyError"
      :preview-open="previewOpen"
      :toggle-preview="togglePreview"
      :preview-id="previewId"
      :task-prompt="editablePrompt"
      :missing="missing"
      :can-copy="canCopy"
      :scenario="scenario"
    />

    <template v-else>
    <section
      v-if="requiresProjectCode"
      class="ai-handoff__workspace"
      :class="{ 'is-primary': hasActiveConnection }"
      data-testid="ai-handoff-workspace-step"
      aria-label="第二步：用 AI 工具打开项目代码"
    >
      <header class="ai-handoff__head">
        <span
          class="ai-handoff__step"
          :class="{ 'is-active': hasActiveConnection }"
          aria-hidden="true"
        >2</span>
        <div>
          <h3>用 AI 工具打开项目代码</h3>
          <p>在已连接的 AI 工具（如 Cursor、Claude Code、Codex、TRAE 等）中打开业务项目代码目录。</p>
        </div>
      </header>
    </section>

    <section
      class="ai-handoff__task"
      :class="{ 'is-primary': hasActiveConnection, 'has-workspace': requiresProjectCode }"
      :aria-label="taskStepAriaLabel"
    >
      <header class="ai-handoff__head">
        <span
          class="ai-handoff__step"
          :class="{ 'is-active': hasActiveConnection }"
          aria-hidden="true"
        >{{ taskStepNumber }}</span>
        <div>
          <h3>{{ scenario.title }}</h3>
          <p>{{ examples.length ? '在已连接的 AI 工具里描述你的需求，例如：' : scenario.summary }}</p>
        </div>
      </header>

      <ul v-if="examples.length" class="ai-handoff__examples" aria-label="提示词示例">
        <li v-for="item in examples" :key="item.title" data-testid="ai-handoff-example">{{ item.description }}</li>
      </ul>
      <div v-else class="ai-handoff__task-content">
        <LiquidGlassNotice
          v-if="missing.length"
          type="warning"
          source="backdrop"
          :title="`还缺：${missing.map(item => item.label).join('、')}`"
          :description="missingHint || '请先在页面上完成前一步，再打开这里。'"
        />
        <textarea
          v-if="!missing.length"
          v-model="editablePrompt"
          class="ai-handoff__prompt"
          rows="7"
          spellcheck="false"
          data-testid="ai-handoff-prompt"
          aria-label="完整任务说明（可直接编辑）"
          @input="handlePromptInput"
        />
        <div class="ai-handoff__task-actions">
          <LiquidGlassButton
            :type="copyButtonType"
            :size="hasActiveConnection ? 'default' : 'small'"
            source="backdrop"
            class="ai-handoff__copy"
            :class="{ 'is-primary': hasActiveConnection }"
            :disabled="!canCopy || copying"
            :icon="copied ? Select : CopyDocument"
            :aria-busy="copying"
            data-testid="ai-handoff-copy"
            @click="copy"
          >{{ copied ? '已复制' : '复制任务说明' }}</LiquidGlassButton>
          <LiquidGlassButton
            v-if="isPromptModified"
            link
            size="small"
            source="backdrop"
            class="ai-handoff__reset"
            data-testid="ai-handoff-reset"
            @click="resetPrompt"
          >恢复默认</LiquidGlassButton>
          <p v-if="copied" class="ai-handoff__feedback" role="status">已复制任务说明，粘贴给你的 AI 工具即可。</p>
        </div>
        <p v-if="copyError" class="ai-handoff__error" role="alert">{{ copyError }}</p>
      </div>
      <slot name="fallback" />
    </section>
    </template>

    <PlatformAiAccessDialog
      v-if="accessDialogMounted"
      v-model="accessDialogVisible"
      @changed="loadConnections"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { ArrowRight, CopyDocument, Select } from '@element-plus/icons-vue'
import { listPlatformAiConnections, type PlatformAiConnection } from '@/api/platformAiConnections'
import { platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import PlatformAiAccessDialog from './PlatformAiAccessDialog.vue'
import {
  findAiPromptScenario,
  missingAiPromptVariables,
  renderAiPrompt,
  type AiPromptContext,
} from './aiPromptScenarios'

const props = withDefaults(defineProps<{
  scenario: string
  context?: AiPromptContext
  missingHint?: string
  active?: boolean
}>(), { context: () => ({}), missingHint: '', active: true })

const ownerId = computed(() => platformSessionUser.value?.userId ?? null)
const scenario = computed(() => findAiPromptScenario(props.scenario))
const examples = computed(() => scenario.value?.examples ?? [])
const requiresProjectCode = computed(() => Boolean(scenario.value?.requiresProjectCode))
const taskStepNumber = computed(() => (requiresProjectCode.value ? 3 : 2))
const taskStepAriaLabel = computed(() => {
  const ordinal = requiresProjectCode.value ? '第三步' : '第二步'
  return examples.value.length ? `${ordinal}：描述你的需求` : `${ordinal}：交接任务`
})
const missing = computed(() => scenario.value ? missingAiPromptVariables(scenario.value, props.context) : [])
const taskPrompt = computed(() => scenario.value && !examples.value.length && !missing.value.length
  ? renderAiPrompt(scenario.value, props.context) : '')

const connections = ref<PlatformAiConnection[]>([])
const connectionsLoading = ref(false)
const connectionsError = ref(false)
const connectionReady = ref(false)
const accessDialogVisible = ref(false)
const accessDialogMounted = ref(false)

function openAccessDialog() {
  accessDialogMounted.value = true
  accessDialogVisible.value = true
}

const activeConnections = computed(() => connections.value.filter(item => item.status === 'ACTIVE'))

const connectionHeading = computed(() => (
  connectionReady.value && activeConnections.value.length > 0 ? '已连接 AI 工具' : '先连接你的 AI 工具'
))

const connectionDescription = computed(() => {
  if (connectionReady.value && !connectionsLoading.value && !connectionsError.value) {
    if (activeConnections.value.length > 0) {
      return `已接入 ${activeConnections.value.length} 个可用凭据，可直接在后续步骤交给 AI。`
    }
    return '还没连接 AI 工具。点右侧按钮在当前窗口完成接入，接入一次所有功能共用。'
  }
  return '接入一次，所有功能共用。已接入可直接开始。'
})

const hasActiveConnection = computed(() => (
  connectionReady.value && !connectionsLoading.value && !connectionsError.value && activeConnections.value.length > 0
))

const connectButtonLabel = computed(() => {
  if (connectionReady.value && !connectionsLoading.value && !connectionsError.value) {
    return activeConnections.value.length > 0 ? '管理 / 新增接入' : '连接 AI 工具'
  }
  return 'AI 工具接入'
})

const previewId = useId()
const previewOpen = ref(false)
const editablePrompt = ref('')
const copied = ref(false)
const copying = ref(false)
const copyError = ref('')

function togglePreview() {
  previewOpen.value = !previewOpen.value
}
let revision = 0
let requestGeneration = 0
let ownerGeneration = 0

const canCopy = computed(() => !missing.value.length && Boolean(editablePrompt.value.trim()))

const copyButtonType = computed<'default' | 'primary'>(() => (
  hasActiveConnection.value && canCopy.value ? 'primary' : 'default'
))

const isPromptModified = computed(() => (
  Boolean(taskPrompt.value) && editablePrompt.value !== taskPrompt.value
))

function handlePromptInput() {
  revision += 1
  copied.value = false
  copyError.value = ''
}

function resetPrompt() {
  revision += 1
  editablePrompt.value = taskPrompt.value
  copied.value = false
  copyError.value = ''
}

async function loadConnections() {
  if (!scenario.value) return
  const owner = ownerId.value
  const generation = ++requestGeneration
  const currentOwnerGeneration = ownerGeneration
  connectionsLoading.value = true
  connectionsError.value = false
  try {
    const response = await listPlatformAiConnections()
    if (generation !== requestGeneration || owner !== ownerId.value || currentOwnerGeneration !== ownerGeneration) return
    if (Array.isArray(response?.data)) {
      connections.value = response.data
      connectionReady.value = true
    } else {
      connections.value = []
      connectionReady.value = false
      connectionsError.value = true
    }
  } catch {
    if (generation !== requestGeneration || owner !== ownerId.value || currentOwnerGeneration !== ownerGeneration) return
    connectionsError.value = true
    connectionReady.value = false
  } finally {
    if (generation === requestGeneration && owner === ownerId.value && currentOwnerGeneration === ownerGeneration) {
      connectionsLoading.value = false
    }
  }
}

watch(ownerId, (owner) => {
  requestGeneration += 1
  ownerGeneration += 1
  connections.value = []
  connectionsLoading.value = false
  connectionsError.value = false
  connectionReady.value = false
  accessDialogVisible.value = false
  accessDialogMounted.value = false
  if (props.active && scenario.value && owner !== null) {
    void loadConnections()
  }
})

watch(() => [props.active, Boolean(scenario.value)] as const, ([active, hasScenario]) => {
  if (active && hasScenario) {
    void loadConnections()
  } else {
    requestGeneration += 1
    connectionsLoading.value = false
    accessDialogVisible.value = false
    accessDialogMounted.value = false
  }
}, { immediate: true })

watch(() => [props.active, props.scenario, props.context, taskPrompt.value], () => {
  revision += 1
  previewOpen.value = false
  editablePrompt.value = taskPrompt.value
  copied.value = false
  copying.value = false
  copyError.value = ''
}, { deep: true, immediate: true })

async function copy() {
  if (!canCopy.value || !props.active || copying.value) return
  const text = editablePrompt.value
  const currentRevision = revision
  copying.value = true
  copied.value = false
  copyError.value = ''
  const result = await copyAiCodingText(text)
  if (currentRevision !== revision) return
  copying.value = false
  if (result.copied) {
    copied.value = true
  } else {
    previewOpen.value = true
    copyError.value = '复制失败，请选中文本手动复制。'
  }
}
</script>

<style scoped lang="scss">
.ai-handoff { display: flex; flex-direction: column; gap: 18px; color: var(--text-primary); }
.ai-handoff__connection { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px; }
.ai-handoff__connection .ai-handoff__head { flex: 1 1 280px; }
.ai-handoff__connection.is-connected {
  box-sizing: border-box;
  width: 100%;
  flex-wrap: nowrap;
  gap: 12px;
  padding: 10px 14px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 150ms ease, background-color 150ms ease;

  &:hover {
    border-color: color-mix(in srgb, var(--brand-primary) 34%, var(--border-divider));

    .ai-handoff__connect-arrow {
      color: var(--text-primary);
      transform: translateX(2px);
    }
  }

  &:focus-visible {
    outline: 2px solid var(--brand-primary);
    outline-offset: 2px;
  }
}
.ai-handoff__connection.is-connected .ai-handoff__head {
  align-items: center;
  flex: 1 1 auto;
}
.ai-handoff__connect-arrow {
  flex-shrink: 0;
  color: var(--text-muted);
  transition: color 150ms ease, transform 150ms ease;
}
.ai-handoff__connected-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 10px;
  min-width: 0;
}
.ai-handoff__connected-title {
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 500;
  line-height: 20px;
}
.ai-handoff__connected-meta {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 20px;
}
.ai-handoff__head { display: flex; align-items: flex-start; gap: 10px; min-width: 0; }
.ai-handoff__head h3 { margin: 0; font-size: 15px; font-weight: 650; line-height: 24px; }
.ai-handoff__head p { margin: 4px 0 0; color: var(--text-secondary); font-size: 12px; line-height: 1.7; }
.ai-handoff__step {
  display: grid; flex: 0 0 24px; height: 24px; place-items: center;
  border: 1px solid var(--border-divider); border-radius: var(--radius-pill);
  color: var(--brand-on-surface); font-family: var(--font-family-mono); font-size: 12px;

  &.is-connected {
    flex-basis: 20px;
    height: 20px;
    color: var(--status-success);
    border-color: color-mix(in srgb, var(--status-success) 38%, transparent);
    background: color-mix(in srgb, var(--status-success) 10%, transparent);
  }

  &.is-active {
    font-weight: 700;
    border-color: color-mix(in srgb, var(--brand-primary) 36%, transparent);
    background: color-mix(in srgb, var(--brand-primary) 12%, transparent);
  }
}
.ai-handoff__connect-action { flex-shrink: 0; }
.ai-handoff__workspace {
  padding-top: 18px;
  border-top: 1px solid var(--border-divider);
}
.ai-handoff__workspace.is-primary {
  padding-top: 2px;
  border-top: 0;
}
.ai-handoff__workspace.is-primary .ai-handoff__head p {
  font-size: 13px;
}
.ai-handoff__task { display: flex; flex-direction: column; gap: 10px; padding-top: 18px; border-top: 1px solid var(--border-divider); }
.ai-handoff__task.is-primary {
  gap: 12px;
  padding-top: 4px;
  border-top: 0;
}
.ai-handoff__task.is-primary.has-workspace {
  padding-top: 16px;
  border-top: 1px solid var(--border-divider);
}
.ai-handoff__task.is-primary .ai-handoff__head h3 {
  font-size: 16px;
  font-weight: 700;
}
.ai-handoff__task.is-primary .ai-handoff__head p {
  font-size: 13px;
}
.ai-handoff__examples {
  display: grid; gap: 6px; margin: 0 0 0 34px; padding-inline-start: 16px;
  color: var(--text-secondary); font-size: 12px; font-weight: 400; line-height: 1.8;
  li { padding-inline-start: 2px; overflow-wrap: anywhere; }
}
.ai-handoff__task.is-primary .ai-handoff__examples {
  font-size: 13px;
}
.ai-handoff__task-content { display: flex; flex-direction: column; gap: 12px; min-width: 0; margin-inline-start: 34px; }
.ai-handoff__task-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 12px; }
.ai-handoff__copy { inline-size: 124px; }
.ai-handoff__copy.is-primary { inline-size: 148px; }
.ai-handoff__copy :deep(.el-button) { min-inline-size: 0; inline-size: 100%; }
.ai-handoff__prompt {
  box-sizing: border-box;
  display: block;
  width: 100%;
  min-height: 152px;
  max-height: 260px;
  margin: 0;
  padding: 12px;
  resize: vertical;
  overflow: auto;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-sm);
  background: var(--surface-solid-opaque);
  color: var(--text-primary);
  font-family: var(--font-family-mono);
  font-size: 12px;
  line-height: 1.7;
  transition: border-color 150ms ease, box-shadow 150ms ease;

  &:hover {
    border-color: color-mix(in srgb, var(--brand-primary) 32%, var(--border-divider));
  }

  &:focus {
    outline: none;
    border-color: var(--brand-primary);
    box-shadow: 0 0 0 2px color-mix(in srgb, var(--brand-primary) 16%, transparent);
  }
}
.ai-handoff__feedback, .ai-handoff__empty { margin: 0; color: var(--text-secondary); font-size: 12px; line-height: 1.7; }
.ai-handoff__error { margin: 0; color: var(--status-danger); font-size: 12px; line-height: 1.7; }
@media (max-width: 540px) {
  .ai-handoff { gap: 14px; }
  .ai-handoff__workspace:not(.is-primary),
  .ai-handoff__task:not(.is-primary),
  .ai-handoff__task.is-primary.has-workspace { padding-top: 14px; }
  .ai-handoff__connection:not(.is-connected) .ai-handoff__connect-action { width: 100%; }
  .ai-handoff__task-content { margin-inline-start: 0; }
}
</style>
