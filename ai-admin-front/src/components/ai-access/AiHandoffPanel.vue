<template>
  <div v-if="!scenario" class="ai-handoff__empty">找不到这个功能的提示词。</div>
  <div v-else class="ai-handoff">
    <slot name="notice" />

    <section class="ai-handoff__connection" aria-label="第一步：连接 AI 工具">
      <div class="ai-handoff__head">
        <span
          class="ai-handoff__step"
          :class="{ 'is-connected': connectionReady && activeConnections.length > 0 }"
          aria-hidden="true"
        >1</span>
        <div>
          <h3>{{ connectionHeading }}</h3>
          <p>{{ connectionDescription }}</p>
        </div>
      </div>
      <LiquidGlassButton
        :type="connectButtonType"
        source="backdrop"
        class="ai-handoff__connect-action"
        data-testid="ai-handoff-connect"
        @click="openAccessDialog"
      >{{ connectButtonLabel }}</LiquidGlassButton>
    </section>

    <section class="ai-handoff__task" :aria-label="examples.length ? '第二步：描述你的需求' : '第二步：交接任务'">
      <header class="ai-handoff__head">
        <span class="ai-handoff__step" aria-hidden="true">2</span>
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
        <div class="ai-handoff__task-actions">
          <LiquidGlassButton
            size="small"
            source="backdrop"
            class="ai-handoff__copy"
            :disabled="!!missing.length || copying"
            :icon="copied ? Select : CopyDocument"
            :aria-busy="copying"
            data-testid="ai-handoff-copy"
            @click="copy"
          >{{ copied ? '已复制' : '复制任务说明' }}</LiquidGlassButton>
          <LiquidGlassButton
            v-if="!missing.length"
            link
            size="small"
            class="ai-handoff__preview-toggle"
            :aria-expanded="previewOpen"
            :aria-controls="previewId"
            @click="previewOpen = !previewOpen"
          >{{ previewOpen ? '收起任务说明' : '查看任务说明' }}</LiquidGlassButton>
        </div>
        <pre
          v-if="previewOpen && !missing.length"
          :id="previewId"
          class="ai-handoff__prompt"
          tabindex="0"
          data-testid="ai-handoff-prompt"
          aria-label="完整任务说明"
        >{{ taskPrompt }}</pre>
        <p v-if="copied" class="ai-handoff__feedback" role="status">已复制任务说明，粘贴给你的 AI 工具即可。</p>
        <p v-if="copyError" class="ai-handoff__error" role="alert">{{ copyError }}</p>
      </div>
      <slot name="fallback" />
    </section>

    <PlatformAiAccessDialog
      v-if="accessDialogMounted"
      v-model="accessDialogVisible"
      @changed="loadConnections"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { CopyDocument, Select } from '@element-plus/icons-vue'
import { listPlatformAiConnections, type PlatformAiConnection } from '@/api/platformAiConnections'
import { platformSessionUser } from '@/auth/platformSession'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import PlatformAiAccessDialog from './PlatformAiAccessDialog.vue'
import { aiToolLabel } from './aiAccess'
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
const activeToolNames = computed(() => [
  ...new Set(activeConnections.value.map(item => item.label?.trim() || aiToolLabel(item.toolKind))),
].join('、'))

const connectionHeading = computed(() => (
  connectionReady.value && activeConnections.value.length > 0 ? '连接你的 AI 工具' : '先连接你的 AI 工具'
))

const connectionDescription = computed(() => {
  if (connectionReady.value && !connectionsLoading.value && !connectionsError.value) {
    if (activeConnections.value.length > 0) {
      return `已接入 ${activeConnections.value.length} 个可用凭据（${activeToolNames.value}），可直接在第 2 步交给 AI。`
    }
    return '还没连接 AI 工具。点右侧按钮在当前窗口完成接入，接入一次所有功能共用。'
  }
  return '接入一次，所有功能共用。已接入可直接开始。'
})

const connectButtonType = computed<'default' | 'primary'>(() => (
  connectionReady.value && !connectionsLoading.value && !connectionsError.value && activeConnections.value.length > 0
    ? 'default'
    : 'primary'
))

const connectButtonLabel = computed(() => {
  if (connectionReady.value && !connectionsLoading.value && !connectionsError.value) {
    return activeConnections.value.length > 0 ? '管理 / 新增接入' : '连接 AI 工具'
  }
  return 'AI 工具接入'
})

const previewId = useId()
const previewOpen = ref(false)
const copied = ref(false)
const copying = ref(false)
const copyError = ref('')
let revision = 0
let requestGeneration = 0
let ownerGeneration = 0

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

watch(() => [props.active, props.scenario, props.context], () => {
  revision += 1
  previewOpen.value = false
  copied.value = false
  copying.value = false
  copyError.value = ''
}, { deep: true })

async function copy() {
  if (missing.value.length || !props.active || copying.value || !taskPrompt.value) return
  const currentRevision = revision
  copying.value = true
  copied.value = false
  copyError.value = ''
  const result = await copyAiCodingText(taskPrompt.value)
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
.ai-handoff { display: flex; flex-direction: column; gap: 24px; color: var(--text-primary); }
.ai-handoff__connection { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px; }
.ai-handoff__connection .ai-handoff__head { flex: 1 1 280px; }
.ai-handoff__head { display: flex; align-items: flex-start; gap: 10px; min-width: 0; }
.ai-handoff__head h3 { margin: 0; font-size: 15px; font-weight: 650; line-height: 24px; }
.ai-handoff__head p { margin: 4px 0 0; color: var(--text-secondary); font-size: 12px; line-height: 1.7; }
.ai-handoff__step {
  display: grid; flex: 0 0 24px; height: 24px; place-items: center;
  border: 1px solid var(--border-divider); border-radius: var(--radius-pill);
  color: var(--brand-on-surface); font-family: var(--font-family-mono); font-size: 12px;

  &.is-connected {
    color: var(--status-success);
    border-color: color-mix(in srgb, var(--status-success) 38%, transparent);
  }
}
.ai-handoff__connect-action { flex-shrink: 0; }
.ai-handoff__task { display: flex; flex-direction: column; gap: 10px; padding-top: 24px; border-top: 1px solid var(--border-divider); }
.ai-handoff__examples {
  display: grid; gap: 6px; margin: 0 0 0 34px; padding-inline-start: 16px;
  color: var(--text-secondary); font-size: 12px; font-weight: 400; line-height: 1.8;
  li { padding-inline-start: 2px; overflow-wrap: anywhere; }
}
.ai-handoff__task-content { display: flex; flex-direction: column; gap: 12px; min-width: 0; margin-inline-start: 34px; }
.ai-handoff__task-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
.ai-handoff__copy { inline-size: 120px; }
.ai-handoff__copy :deep(.el-button) { min-inline-size: 0; inline-size: 100%; }
.ai-handoff__prompt {
  box-sizing: border-box; width: 100%; max-height: 240px; margin: 0; padding: 12px;
  overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere;
  border: 1px solid var(--border-divider); border-radius: var(--radius-sm);
  background: var(--surface-solid-opaque); color: var(--text-primary);
  font-family: var(--font-family-mono); font-size: 12px; line-height: 1.7;
}
.ai-handoff__feedback, .ai-handoff__empty { margin: 0; color: var(--text-secondary); font-size: 12px; line-height: 1.7; }
.ai-handoff__error { margin: 0; color: var(--status-danger); font-size: 12px; line-height: 1.7; }
@media (max-width: 540px) {
  .ai-handoff { gap: 20px; }
  .ai-handoff__task { padding-top: 20px; }
  .ai-handoff__connect-action { width: 100%; }
}
</style>
