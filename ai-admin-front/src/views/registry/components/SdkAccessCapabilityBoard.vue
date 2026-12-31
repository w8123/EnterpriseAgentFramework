<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowRight, Check, CopyDocument, Select } from '@element-plus/icons-vue'
import { listPlatformAiConnections, type PlatformAiConnection } from '@/api/platformAiConnections'
import { platformSessionUser } from '@/auth/platformSession'
import PlatformAiAccessDialog from '@/components/ai-access/PlatformAiAccessDialog.vue'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import { copyAiCodingText } from '@/utils/aiCodingClipboard'
import type { SdkCapabilityModuleCard } from '../composables/useSdkAccessCapabilityModules'
import type { SdkAccessWizardStepKey } from '../composables/useSdkAccessWizardProgress'
import SdkCapabilityIcon from './SdkCapabilityIcon.vue'

const props = defineProps<{
  connectedModules: SdkCapabilityModuleCard[]
  availableModules: SdkCapabilityModuleCard[]
  active: boolean
}>()

const emit = defineEmits<{
  openManualStep: [step: SdkAccessWizardStepKey]
  navigateAction: [route: 'resources' | 'pages']
}>()

const copiedKey = ref<string | null>(null)
const copyErrorKey = ref<string | null>(null)
let copyResetTimer: ReturnType<typeof setTimeout> | null = null

const ownerId = computed(() => platformSessionUser.value?.userId ?? null)
const connections = ref<PlatformAiConnection[]>([])
const connectionsReady = ref(false)
const accessDialogMounted = ref(false)
const accessDialogVisible = ref(false)
let connectionSeq = 0

const activeConnectionCount = computed(
  () => connections.value.filter(item => item.status === 'ACTIVE').length,
)

function openAccessDialog() {
  accessDialogMounted.value = true
  accessDialogVisible.value = true
}

async function loadConnections() {
  const owner = ownerId.value
  if (owner === null) return
  const seq = ++connectionSeq
  try {
    const res = await listPlatformAiConnections()
    if (seq !== connectionSeq || owner !== ownerId.value) return
    connections.value = Array.isArray(res?.data) ? res.data : []
    connectionsReady.value = true
  } catch {
    if (seq !== connectionSeq || owner !== ownerId.value) return
    connectionsReady.value = false
  }
}

watch(
  () => [props.active, ownerId.value] as const,
  ([active, owner]) => {
    connectionSeq += 1
    if (active && owner !== null) {
      void loadConnections()
    }
  },
  { immediate: true },
)

async function copyPrompt(card: SdkCapabilityModuleCard) {
  if (copyResetTimer) {
    clearTimeout(copyResetTimer)
    copyResetTimer = null
  }
  copyErrorKey.value = null
  const result = await copyAiCodingText(card.prompt)
  if (result.copied) {
    copiedKey.value = card.key
    copyResetTimer = setTimeout(() => {
      if (copiedKey.value === card.key) copiedKey.value = null
    }, 2400)
  } else {
    copiedKey.value = null
    copyErrorKey.value = card.key
  }
}

onBeforeUnmount(() => {
  if (copyResetTimer) clearTimeout(copyResetTimer)
})
</script>

<template>
  <div class="sdk-cap-board" data-testid="sdk-capability-board">
    <div class="sdk-cap-board__toolbar">
      <div class="sdk-cap-board__intro">
        <span>按需复制卡片中的提示词发给已连接的 AI 工具（如 TRAE、Cursor、Claude Code、Codex），完成后点击上方「重新检查」即可点亮对应模块。</span>
      </div>
      <button
        type="button"
        class="sdk-cap-board__ai-pill"
        :class="{ 'is-connected': connectionsReady && activeConnectionCount > 0 }"
        data-testid="sdk-board-ai-connect"
        @click="openAccessDialog"
      >
        <span class="sdk-cap-board__ai-dot" aria-hidden="true" />
        <span v-if="connectionsReady && activeConnectionCount > 0">
          已连接 AI 工具 · {{ activeConnectionCount }} 个凭据
        </span>
        <span v-else-if="connectionsReady">连接你的 AI 工具</span>
        <span v-else>AI 工具接入</span>
        <el-icon :size="13" aria-hidden="true"><ArrowRight /></el-icon>
      </button>
    </div>

    <section
      v-if="connectedModules.length"
      class="sdk-cap-section"
      aria-labelledby="sdk-cap-connected-heading"
      data-testid="sdk-connected-modules"
    >
      <header class="sdk-cap-section__head">
        <div class="sdk-cap-section__title-group">
          <span class="sdk-cap-section__dot is-connected" aria-hidden="true" />
          <h3 id="sdk-cap-connected-heading">已接入模块</h3>
          <span class="sdk-cap-section__count is-connected">{{ connectedModules.length }}</span>
        </div>
      </header>

      <div class="sdk-cap-grid">
        <LiquidGlassCard
          v-for="card in connectedModules"
          :key="card.key"
          source="backdrop"
          class="cap-card is-connected"
          :data-tone="card.tone"
          :data-module-key="card.key"
        >
          <div class="cap-card__top">
            <div class="cap-card__identity">
              <span class="cap-card__icon">
                <SdkCapabilityIcon :name="card.icon" />
              </span>
              <div class="cap-card__heading">
                <div class="cap-card__title-row">
                  <h4>{{ card.title }}</h4>
                  <span class="cap-card__badge is-connected">
                    <el-icon :size="11" aria-hidden="true"><Select /></el-icon>
                    {{ card.statusBadge }}
                  </span>
                </div>
                <p class="cap-card__fact">{{ card.factSummary }}</p>
              </div>
            </div>

            <button
              v-if="card.actionRoute"
              type="button"
              class="cap-card__manual-link"
              @click="emit('navigateAction', card.actionRoute)"
            >
              {{ card.actionLabel }}
              <el-icon :size="12" aria-hidden="true"><ArrowRight /></el-icon>
            </button>
            <button
              v-else-if="card.manualStep"
              type="button"
              class="cap-card__manual-link"
              :aria-label="'查看' + card.title + '手动配置'"
              @click="emit('openManualStep', card.manualStep)"
            >
              手动配置
              <el-icon :size="12" aria-hidden="true"><ArrowRight /></el-icon>
            </button>
          </div>

          <p class="cap-card__desc">{{ card.description }}</p>

          <ul v-if="card.tags?.length" class="cap-card__tags" aria-label="已接入项目模块或服务">
            <li v-for="tag in card.tags" :key="tag">{{ tag }}</li>
          </ul>

          <div class="cap-card__prompt-dock is-compact">
            <div class="cap-card__prompt-body">
              <span class="cap-card__prompt-label">{{ card.promptLabel }}</span>
              <code class="cap-card__prompt-text">{{ card.prompt }}</code>
            </div>
            <LiquidGlassButton
              size="small"
              source="backdrop"
              class="cap-card__copy-btn"
              :icon="copiedKey === card.key ? Check : CopyDocument"
              :data-testid="`copy-module-prompt-${card.key}`"
              @click="copyPrompt(card)"
            >{{ copiedKey === card.key ? '已复制' : '复制提示词' }}</LiquidGlassButton>
          </div>
          <p v-if="copyErrorKey === card.key" class="cap-card__copy-error" role="alert">
            复制失败，请直接选中上方提示词手动复制。
          </p>
        </LiquidGlassCard>
      </div>
    </section>

    <section
      v-if="availableModules.length"
      class="sdk-cap-section"
      aria-labelledby="sdk-cap-available-heading"
      data-testid="sdk-available-modules"
    >
      <header class="sdk-cap-section__head">
        <div class="sdk-cap-section__title-group">
          <span class="sdk-cap-section__dot" aria-hidden="true" />
          <h3 id="sdk-cap-available-heading">可按需接入</h3>
          <span class="sdk-cap-section__count">{{ availableModules.length }}</span>
        </div>
      </header>

      <div class="sdk-cap-grid">
        <LiquidGlassCard
          v-for="card in availableModules"
          :key="card.key"
          source="backdrop"
          class="cap-card"
          :class="{ 'is-recommended': card.recommendedFirst }"
          :data-tone="card.tone"
          :data-module-key="card.key"
        >
          <div class="cap-card__top">
            <div class="cap-card__identity">
              <span class="cap-card__icon">
                <SdkCapabilityIcon :name="card.icon" />
              </span>
              <div class="cap-card__heading">
                <div class="cap-card__title-row">
                  <h4>{{ card.title }}</h4>
                  <span
                    class="cap-card__badge"
                    :class="{ 'is-recommended': card.recommendedFirst }"
                  >
                    {{ card.recommendedFirst ? '推荐首先接入' : card.statusBadge }}
                  </span>
                </div>
                <p class="cap-card__fact">{{ card.factSummary }}</p>
              </div>
            </div>

            <button
              v-if="card.manualStep"
              type="button"
              class="cap-card__manual-link"
              :aria-label="'查看' + card.title + '手动配置'"
              @click="emit('openManualStep', card.manualStep)"
            >
              手动配置
              <el-icon :size="12" aria-hidden="true"><ArrowRight /></el-icon>
            </button>
            <button
              v-else-if="card.actionRoute"
              type="button"
              class="cap-card__manual-link"
              @click="emit('navigateAction', card.actionRoute)"
            >
              {{ card.actionLabel }}
              <el-icon :size="12" aria-hidden="true"><ArrowRight /></el-icon>
            </button>
          </div>

          <p class="cap-card__desc">{{ card.description }}</p>

          <div class="cap-card__prompt-dock">
            <div class="cap-card__prompt-body">
              <span class="cap-card__prompt-label">{{ card.promptLabel }}</span>
              <code class="cap-card__prompt-text">{{ card.prompt }}</code>
            </div>
            <LiquidGlassButton
              :type="card.recommendedFirst ? 'primary' : 'default'"
              size="small"
              source="backdrop"
              class="cap-card__copy-btn"
              :icon="copiedKey === card.key ? Check : CopyDocument"
              :data-testid="`copy-module-prompt-${card.key}`"
              @click="copyPrompt(card)"
            >{{ copiedKey === card.key ? '已复制' : '复制提示词' }}</LiquidGlassButton>
          </div>
          <p
            v-if="copiedKey === card.key"
            class="cap-card__copy-ok"
            role="status"
          >
            已复制，粘贴到业务代码仓库的 AI 工具即可开始接入。
          </p>
          <p v-if="copyErrorKey === card.key" class="cap-card__copy-error" role="alert">
            复制失败，请直接选中上方提示词手动复制。
          </p>
        </LiquidGlassCard>
      </div>
    </section>

    <PlatformAiAccessDialog
      v-if="accessDialogMounted"
      v-model="accessDialogVisible"
      @changed="loadConnections"
    />
  </div>
</template>

<style scoped lang="scss">
.sdk-cap-board {
  display: flex;
  flex-direction: column;
  gap: 20px;
  min-width: 0;
}

.sdk-cap-board__toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px 16px;
}

.sdk-cap-board__intro {
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.sdk-cap-board__ai-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 13px 6px 11px;
  border: 1px solid color-mix(in srgb, var(--brand-primary) 26%, var(--border-glass-edge));
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
  color: var(--text-primary);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: border-color var(--motion-duration-fast) ease, transform var(--motion-duration-fast) ease;

  &:hover {
    border-color: var(--brand-primary);
    transform: translateY(-1px);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }

  &.is-connected {
    border-color: color-mix(in srgb, var(--status-success) 32%, var(--border-glass-edge));
    color: var(--text-secondary);
  }
}

.sdk-cap-board__ai-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--brand-primary);
  box-shadow: 0 0 0 3px var(--brand-soft-bg);
}

.sdk-cap-board__ai-pill.is-connected .sdk-cap-board__ai-dot {
  background: var(--status-success);
  box-shadow: 0 0 0 3px var(--status-success-soft);
}

.sdk-cap-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.sdk-cap-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.sdk-cap-section__title-group {
  display: inline-flex;
  align-items: center;
  gap: 8px;

  h3 {
    margin: 0;
    color: var(--text-primary);
    font-size: 15px;
    font-weight: 750;
    letter-spacing: -0.01em;
    line-height: 1.4;
  }
}

.sdk-cap-section__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: color-mix(in srgb, var(--brand-primary) 70%, var(--text-muted));

  &.is-connected {
    background: var(--status-success);
    box-shadow: 0 0 0 3px var(--status-success-soft);
  }
}

.sdk-cap-section__count {
  display: inline-grid;
  place-items: center;
  min-width: 22px;
  height: 20px;
  padding: 0 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-family: var(--font-family-mono);
  font-size: 11px;
  font-weight: 700;

  &.is-connected {
    border-color: color-mix(in srgb, var(--status-success) 30%, transparent);
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.sdk-cap-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  align-items: stretch;
}

.cap-card {
  --card-accent: var(--brand-primary);
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 20px;
  min-width: 0;
  transition:
    border-color var(--motion-duration-normal) ease,
    transform var(--motion-duration-fast) ease;

  &[data-tone='info'] {
    --card-accent: var(--status-info);
  }

  &[data-tone='amber'] {
    --card-accent: color-mix(in srgb, var(--status-warning) 85%, var(--brand-primary));
  }

  &[data-tone='violet'] {
    --card-accent: var(--brand-on-surface);
  }

  &[data-tone='teal'] {
    --card-accent: color-mix(in srgb, var(--status-info) 55%, var(--status-success));
  }

  &[data-tone='emerald'] {
    --card-accent: var(--status-success);
  }

  &:hover {
    border-color: color-mix(in srgb, var(--card-accent) 34%, var(--border-glass-edge));
    transform: translateY(-1px);
  }

  &.is-connected {
    border-color: color-mix(in srgb, var(--status-success) 26%, var(--border-glass-edge));
  }

  &.is-recommended {
    border-color: color-mix(in srgb, var(--brand-primary) 42%, var(--border-glass-edge));
  }
}

.cap-card__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
}

.cap-card__identity {
  display: flex;
  align-items: flex-start;
  gap: 13px;
  min-width: 0;
  flex: 1 1 auto;
}

.cap-card__icon {
  flex: 0 0 42px;
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  border: 1px solid color-mix(in srgb, var(--card-accent) 24%, transparent);
  background: color-mix(in srgb, var(--card-accent) 12%, var(--surface-glass-inset));
  color: var(--card-accent);
  box-shadow: var(--inner-highlight);

  :deep(svg) {
    width: 21px;
    height: 21px;
  }
}

.cap-card.is-connected .cap-card__icon {
  border-color: color-mix(in srgb, var(--status-success) 28%, transparent);
  background: color-mix(in srgb, var(--status-success) 13%, var(--surface-glass-inset));
  color: var(--status-success);
}

.cap-card__heading {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.cap-card__title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;

  h4 {
    margin: 0;
    color: var(--text-primary);
    font-size: 15px;
    font-weight: 750;
    line-height: 1.35;
  }
}

.cap-card__badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  border: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 650;
  line-height: 1.45;
  white-space: nowrap;

  &.is-connected {
    border-color: color-mix(in srgb, var(--status-success) 30%, transparent);
    background: var(--status-success-soft);
    color: var(--status-success);
  }

  &.is-recommended {
    border-color: color-mix(in srgb, var(--brand-primary) 32%, transparent);
    background: var(--brand-soft-bg);
    color: var(--brand-on-surface);
  }
}

.cap-card__fact {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  line-height: 1.5;
}

.cap-card.is-connected .cap-card__fact {
  color: var(--text-primary);
  font-weight: 550;
}

.cap-card__manual-link {
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px 6px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
  transition: color var(--motion-duration-fast) ease, background-color var(--motion-duration-fast) ease;

  &:hover {
    background: var(--surface-glass-inset);
    color: var(--text-primary);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.cap-card__desc {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.65;
}

.cap-card__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;

  li {
    padding: 2px 9px;
    border-radius: var(--radius-pill);
    border: 1px solid var(--border-divider);
    background: var(--surface-glass-inset);
    color: var(--text-secondary);
    font-size: 12px;
    line-height: 1.5;
  }
}

.cap-card__prompt-dock {
  margin-top: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 12px 11px 14px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  box-shadow: var(--shadow-glass-inset);

  &.is-compact {
    padding-block: 9px;
  }
}

.cap-card__prompt-body {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
  flex: 1 1 auto;
}

.cap-card__prompt-label {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 650;
  letter-spacing: 0.02em;
  line-height: 1.3;
}

.cap-card__prompt-text {
  display: block;
  color: var(--text-primary);
  font-family: var(--font-family-mono);
  font-size: 12px;
  line-height: 1.55;
  user-select: all;
  overflow-wrap: anywhere;
}

.cap-card__copy-btn {
  flex: 0 0 auto;
}

.cap-card__copy-ok {
  margin: -4px 0 0;
  color: var(--status-success);
  font-size: 12px;
  line-height: 1.5;
}

.cap-card__copy-error {
  margin: -4px 0 0;
  color: var(--status-danger);
  font-size: 12px;
  line-height: 1.5;
}

@container sdk-access (max-width: 780px) {
  .sdk-cap-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@container sdk-access (max-width: 520px) {
  .cap-card__prompt-dock {
    flex-direction: column;
    align-items: stretch;
  }

  .cap-card__copy-btn {
    align-self: flex-end;
  }
}

@media (prefers-reduced-motion: reduce) {
  .cap-card,
  .sdk-cap-board__ai-pill {
    transition: none;

    &:hover {
      transform: none;
    }
  }
}
</style>
