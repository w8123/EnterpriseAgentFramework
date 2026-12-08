<template>
  <header class="studio-header">
    <div class="header-left">
      <el-tooltip content="返回 Workflow 列表" placement="bottom">
        <button class="studio-back-btn" type="button" aria-label="返回 Workflow 列表" @click="emit('back')">
          <el-icon><ArrowLeft /></el-icon>
          <span>返回</span>
        </button>
      </el-tooltip>
      <span class="header-left-divider" aria-hidden="true"></span>
      <div class="studio-title-wrap">
        <div class="studio-title-row">
          <el-tooltip :content="displayName" placement="bottom" :show-after="400">
            <h1>{{ displayName }}</h1>
          </el-tooltip>
          <span class="studio-meta-badge is-version">{{ visibilityLabel }}</span>
          <span v-if="codeDefined" class="studio-meta-badge is-neutral">代码定义 · 只读</span>
          <span v-if="viewOnly" class="studio-meta-badge is-warning studio-view-only-tag">只读查看</span>
        </div>
        <div class="studio-meta-row">
          <span v-if="projectCode" class="studio-meta-chip is-project">{{ projectCode }}</span>
          <span v-else class="studio-meta-chip">全局</span>
          <el-tooltip
            v-if="keySlug"
            :content="`标识：${keySlug}`"
            placement="bottom"
            :show-after="400"
          >
            <code class="studio-slug-tag">{{ keySlug }}</code>
          </el-tooltip>
          <span v-if="saveBadgeText !== visibilityLabel" class="save-state" :class="saveStateClass" role="status">
            <i aria-hidden="true"></i>
            <span>{{ saveBadgeText }}</span>
          </span>
        </div>
      </div>
    </div>
    <div class="header-right">
      <template v-if="!viewOnly && !codeDefined">
        <AiHandoffButton
          ref="handoffButtonRef"
          class="studio-toolbar-btn studio-ai-handoff-button"
          appearance="toolbar"
          scenario="workflow-edit"
          source="backdrop"
          :context="handoffContext"
          @close="emit('handoff-close')"
        >
          <template v-if="hasUnsavedChanges" #notice>
            <LiquidGlassNotice
              type="warning"
              source="backdrop"
              title="当前画布有未保存的本地修改"
              description="外部 AI 读取的是服务端已保存草稿。建议先点击右上角「保存」再交给 AI，避免产生草稿冲突。"
            />
          </template>
        </AiHandoffButton>
        <span
          v-if="!hideRun || !viewOnly || canPublish"
          class="header-action-divider"
          aria-hidden="true"
        ></span>
      </template>

      <div class="header-action-group" role="group" aria-label="调试、保存与发布">
        <el-button
          v-if="viewOnly"
          class="studio-toolbar-btn studio-validate-button"
          :icon="CircleCheck"
          :loading="validating"
          @click="emit('validate')"
        >
          校验
        </el-button>
        <div v-if="!hideRun" class="studio-run-split" :class="{ 'has-mode-menu': readOnlyTrial }">
          <el-button
            class="studio-toolbar-btn studio-run-button"
            :icon="VideoPlay"
            :loading="debugLoading"
            :title="readOnlyTrial
              ? '草稿调用了业务方法或 API：默认真实只读试运行，可点击右侧下拉切换沙箱调试'
              : '在沙箱里运行当前草稿，不调用业务系统'"
            @click="emit('run')"
          >
            调试
          </el-button>
          <el-dropdown
            v-if="readOnlyTrial"
            trigger="click"
            popper-class="studio-actions-menu"
            @command="(mode: string | number | object) => emit('run-mode', mode === 'sandbox' ? 'sandbox' : 'trial')"
          >
            <el-button
              class="studio-toolbar-btn studio-run-mode-trigger"
              :icon="ArrowDown"
              :disabled="debugLoading"
              aria-label="切换调试模式"
              title="切换只读试运行 / 沙箱调试"
            />
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="trial">只读试运行（真实调用只读业务能力）</el-dropdown-item>
                <el-dropdown-item command="sandbox">沙箱调试（支持 Pin/Mock、交互与批量）</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
        <el-button
          v-if="!viewOnly && !codeDefined"
          class="studio-toolbar-btn studio-save-button"
          :icon="DocumentChecked"
          :loading="saving"
          :disabled="readOnly"
          @click="emit('save')"
        >
          保存
        </el-button>
        <el-button
          v-if="codeDefined && canHotTune"
          class="studio-toolbar-btn studio-hot-tune-button"
          :icon="Setting"
          @click="emit('hot-tune')"
        >
          参数热调{{ hotTuneCount && hotTuneCount > 0 ? ` (${hotTuneCount})` : '' }}
        </el-button>
        <el-button
          v-if="showPageAssistantSync"
          class="studio-toolbar-btn studio-sync-button"
          :loading="pageAssistantSyncing"
          :disabled="readOnly"
          @click="emit('sync-page-assistant')"
        >
          同步页面副驾驶
        </el-button>
        <el-button
          v-if="canPublish"
          class="studio-publish-button"
          type="primary"
          :icon="Promotion"
          :loading="releaseChecking"
          @click="emit('publish')"
        >
          发布
        </el-button>
      </div>

      <el-dropdown trigger="click" popper-class="studio-actions-menu" @command="handleMoreCommand">
        <button
          class="studio-more-button"
          type="button"
          aria-label="更多操作"
          title="更多操作"
        >
          <el-icon><MoreFilled /></el-icon>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="external-api" :icon="Connection">对外 API</el-dropdown-item>
            <el-dropdown-item command="app-runner" :icon="VideoPlay">独立运行与批量页</el-dropdown-item>
            <el-dropdown-item command="eval" :icon="Finished">到运行中心评测</el-dropdown-item>
            <el-dropdown-item command="json" :icon="DocumentChecked" divided>Workflow 源码</el-dropdown-item>
            <el-dropdown-item command="versions" :icon="Tickets">版本记录</el-dropdown-item>
            <el-dropdown-item command="export" :icon="Download">导出工作流文件</el-dropdown-item>
            <el-dropdown-item v-if="!readOnly" command="reviewed-page-draft" :icon="CircleCheck">从已审核页面动作构建草稿</el-dropdown-item>
            <el-dropdown-item v-if="!viewOnly && trustedPageDraft" command="exit-reviewed-page-draft">退出受限页面草稿</el-dropdown-item>
            <el-dropdown-item
              v-if="!viewOnly"
              command="validate"
              :icon="CircleCheck"
              :disabled="validating"
              divided
            >
              {{ validating ? '正在校验…' : '运行完整校验' }}
            </el-dropdown-item>
            <el-dropdown-item command="env" :icon="Setting" :divided="viewOnly">环境变量</el-dropdown-item>
            <el-dropdown-item command="shortcuts" :icon="Help">快捷键</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </header>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'
import {
  ArrowDown,
  ArrowLeft,
  CircleCheck,
  Connection,
  DocumentChecked,
  Finished,
  Help,
  MoreFilled,
  Promotion,
  Setting,
  Tickets,
  Download,
  VideoPlay,
} from '@element-plus/icons-vue'

const props = defineProps<{
  displayName: string
  visibilityLabel: string
  validationLabel: string
  validationTagType: 'danger' | 'warning' | 'success' | 'info'
  keySlug: string
  projectCode: string
  saveStateClass: Record<string, boolean>
  saveBadgeText: string
  readOnly: boolean
  canPublish: boolean
  codeDefined?: boolean
  canHotTune?: boolean
  hotTuneCount?: number
  /** The caller's role may only look at this Workflow: save, publish and handoff are hidden, not disabled. */
  viewOnly?: boolean
  trustedPageDraft?: boolean
  /** The role lacks workflow:debug, so 调试 is hidden. */
  hideRun?: boolean
  debugLoading: boolean
  /** The draft calls business methods or APIs, so "调试" runs a read-only trial instead of a sandbox. */
  readOnlyTrial: boolean
  validating: boolean
  saving: boolean
  releaseChecking: boolean
  showPageAssistantSync: boolean
  pageAssistantSyncing: boolean
  hasUnsavedChanges?: boolean
  handoffSelectedNodes?: string
  handoffValidationIssues?: string
  handoffRequirement?: string
}>()

const emit = defineEmits<{
  back: []
  run: []
  'run-mode': [mode: 'trial' | 'sandbox']
  validate: []
  command: [command: string | number | object]
  save: []
  'sync-page-assistant': []
  publish: []
  'hot-tune': []
  'external-api': []
  'handoff-close': []
}>()

const handoffButtonRef = ref<InstanceType<typeof AiHandoffButton> | null>(null)

const handoffContext = computed(() => {
  const ctx: Record<string, string> = {
    projectCode: props.projectCode,
    workflowKey: props.keySlug,
  }
  if (props.handoffSelectedNodes) ctx.selectedNodes = props.handoffSelectedNodes
  if (props.handoffValidationIssues) ctx.validationIssues = props.handoffValidationIssues
  if (props.handoffRequirement) ctx.requirement = props.handoffRequirement
  return ctx
})

function openHandoff() {
  void handoffButtonRef.value?.open()
}

defineExpose({ openHandoff })

function handleMoreCommand(command: string | number | object) {
  if (command === 'external-api') {
    emit('external-api')
    return
  }
  if (command === 'validate') {
    emit('validate')
    return
  }
  emit('command', command)
}
</script>

<style scoped lang="scss">
.studio-header {
  --studio-btn-height: 32px;
  --studio-btn-radius: 8px;
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  min-height: 58px;
  padding: 8px 16px;
  border-bottom: 1px solid var(--border-glass-edge);
  background: var(--surface-glass-shell);
  box-shadow: var(--glass-rim-double);
  -webkit-backdrop-filter: blur(var(--glass-blur-shell)) saturate(var(--glass-saturation));
  backdrop-filter: blur(var(--glass-blur-shell)) saturate(var(--glass-saturation));
  color: var(--text-primary);
}

.header-left,
.header-right,
.studio-title-row,
.studio-meta-row {
  display: flex;
  align-items: center;
}

.header-left {
  min-width: 0;
  flex: 1 1 auto;
  gap: 10px;
}

.header-left-divider {
  width: 1px;
  height: 20px;
  flex: 0 0 auto;
  background: var(--border-divider);
}

.header-right {
  flex: 0 0 auto;
  gap: 8px;
}

.header-action-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.header-action-divider {
  width: 1px;
  height: 18px;
  margin: 0 2px;
  background: var(--border-divider);
}

.header-right :deep(.el-button) {
  height: var(--studio-btn-height);
  margin: 0;
  padding: 0 11px;
  border-radius: var(--studio-btn-radius);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1;
  transition: background var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast), box-shadow var(--transition-fast);
}

.header-right :deep(.el-button .el-icon) {
  font-size: 14px;
}

// 形态 1：所有次级工具栏按钮（交给我的 AI / 调试 / 保存 / 只读校验）统一同一套边框、底色与尺寸
.header-right :deep(.studio-toolbar-btn) {
  --el-button-bg-color: var(--surface-solid-control);
  --el-button-border-color: var(--border-readable);
  --el-button-text-color: var(--text-primary);
  --el-button-hover-bg-color: var(--el-fill-color-light);
  --el-button-hover-border-color: var(--border-focus);
  --el-button-hover-text-color: var(--brand-primary);
  --el-button-active-bg-color: var(--el-fill-color);
  --el-button-active-border-color: var(--border-focus);
  border: 1px solid var(--border-readable);
  background: var(--surface-solid-control);
  color: var(--text-primary);
  box-shadow: none;
}

.header-right :deep(.studio-toolbar-btn:not(.is-disabled):hover) {
  border-color: var(--border-focus);
  background: var(--el-fill-color-light);
  color: var(--brand-primary);
}

.header-right :deep(.studio-ai-handoff-button .el-icon),
.header-right :deep(.studio-run-button .el-icon) {
  color: var(--brand-primary);
}

.studio-run-split {
  display: inline-flex;
  align-items: center;
}

.studio-run-split.has-mode-menu :deep(.studio-run-button) {
  border-top-right-radius: 0;
  border-bottom-right-radius: 0;
}

.header-right :deep(.studio-run-mode-trigger) {
  width: 26px;
  padding: 0;
  margin-left: -1px;
  border-top-left-radius: 0;
  border-bottom-left-radius: 0;
  color: var(--text-secondary);
}

// 形态 2：唯一主操作 CTA（发布）
.header-right :deep(.studio-publish-button) {
  padding: 0 15px;
  border-color: transparent;
  background: var(--brand-primary-gradient);
  box-shadow: 0 2px 8px rgb(var(--brand-primary-rgb) / 0.24), var(--inner-highlight);
}

.header-right :deep(.studio-publish-button:not(.is-disabled):hover) {
  box-shadow: 0 4px 12px rgb(var(--brand-primary-rgb) / 0.34), var(--inner-highlight);
}

.header-right :deep(.studio-publish-button.is-disabled) {
  background: var(--el-button-disabled-bg-color);
  box-shadow: none;
}

// 形态 3：纯图标幽灵按钮（更多操作）
.studio-more-button {
  display: inline-grid;
  place-items: center;
  width: var(--studio-btn-height);
  height: var(--studio-btn-height);
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--studio-btn-radius);
  background: transparent;
  color: var(--text-secondary);
  font-size: 16px;
  cursor: pointer;
  transition: background var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast);
}

.studio-more-button:hover,
.studio-more-button[aria-expanded='true'] {
  border-color: var(--border-subtle);
  background: var(--el-fill-color-light);
  color: var(--text-primary);
}

.header-right :deep(.el-button:focus-visible),
.studio-more-button:focus-visible,
.studio-back-btn:focus-visible {
  outline: 2px solid var(--border-focus);
  outline-offset: 2px;
}

.studio-title-wrap {
  min-width: 0;
  flex: 1 1 auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.studio-title-row {
  gap: 8px;
  min-width: 0;
}

.studio-title-row h1 {
  overflow: hidden;
  min-width: 0;
  flex: 0 1 auto;
  margin: 0;
  font-size: 14.5px;
  font-weight: 650;
  letter-spacing: -0.01em;
  line-height: 1.3;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.studio-title-row :deep(.el-tooltip__trigger) {
  display: block;
  min-width: 0;
  flex: 0 1 auto;
  overflow: hidden;
}

.studio-meta-badge {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  height: 20px;
  padding: 0 7px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  white-space: nowrap;
}

.studio-meta-badge.is-version {
  background: color-mix(in srgb, var(--brand-primary) 10%, transparent);
  color: var(--brand-on-surface);
}

.studio-meta-badge.is-neutral {
  background: var(--el-fill-color-light);
  color: var(--text-secondary);
}

.studio-meta-badge.is-warning {
  background: color-mix(in srgb, var(--status-warning) 14%, transparent);
  color: var(--status-warning);
}

.studio-meta-row {
  gap: 8px;
  min-width: 0;
  flex-wrap: nowrap;
  overflow: hidden;
}

.studio-meta-chip {
  flex: 0 0 auto;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 500;
  line-height: 1.2;
  white-space: nowrap;
}

.studio-meta-chip.is-project {
  color: var(--status-success);
}

.studio-slug-tag {
  max-width: 220px;
  overflow: hidden;
  color: var(--text-muted);
  font-family: 'JetBrains Mono', 'Consolas', monospace;
  font-size: 11px;
  line-height: 1.2;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.studio-back-btn {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: var(--studio-btn-height);
  padding: 0 9px 0 6px;
  border: 1px solid transparent;
  border-radius: var(--studio-btn-radius);
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1;
  white-space: nowrap;
  transition: background var(--transition-fast), border-color var(--transition-fast), color var(--transition-fast);
}

.studio-back-btn span {
  white-space: nowrap;
}

.studio-back-btn .el-icon {
  display: grid;
  place-items: center;
  font-size: 15px;
  color: currentColor;
}

.studio-back-btn:hover {
  border-color: var(--border-subtle);
  background: var(--el-fill-color-light);
  color: var(--text-primary);
}

.save-state {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 5px;
  min-height: 16px;
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 500;
  line-height: 1;
  white-space: nowrap;
}

.save-state i {
  width: 5px;
  height: 5px;
  border-radius: 999px;
  background: currentColor;
}

.save-state.is-pending,
.save-state.is-unpublished {
  color: var(--status-warning);
}

.save-state.is-saving {
  color: var(--status-info);
}

.save-state.is-saved {
  color: var(--status-success);
}

@media (max-width: 1240px) {
  .studio-header {
    height: auto;
    align-items: flex-start;
    flex-direction: column;
    gap: 10px;
    padding: 10px 14px;
  }

  .header-right {
    width: 100%;
    flex-wrap: wrap;
  }

  .header-left {
    width: 100%;
  }
}

@media (max-width: 760px) {
  .studio-header {
    gap: 8px;
    padding: 8px 12px;
  }

  .header-left {
    gap: 8px;
  }

  .header-left-divider,
  .studio-slug-tag {
    display: none;
  }

  .header-right {
    gap: 6px;
  }

  .header-action-group {
    gap: 4px;
  }

  .header-right :deep(.el-button) {
    padding: 0 9px;
  }

  .studio-more-button {
    padding: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .header-right :deep(.el-button),
  .studio-more-button,
  .studio-back-btn {
    transition: none;
  }
}
</style>
