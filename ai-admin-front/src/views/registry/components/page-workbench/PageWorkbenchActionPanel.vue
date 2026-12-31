<script setup lang="ts">
import { ref } from 'vue'
import { LiquidGlassSelect } from '@/components/common/liquid-glass'
import {
  EditPen,
  Plus,
  Tools,
  VideoPlay,
} from '@element-plus/icons-vue'
import type {
  ProjectPage,
  ProjectPageAction,
} from '@/types/pageWorkbench'
import {
  pageWorkbenchActionTitle,
  pageWorkbenchHumanText,
  pageWorkbenchRiskLabel,
} from '@/utils/pageWorkbenchPresentation'
import { reviewLabel, verificationLabel } from '../../resources/resourceModel'
import PageActionEffectReviewDialog from './PageActionEffectReviewDialog.vue'

defineProps<{
  page: ProjectPage
  selectedAction?: ProjectPageAction
  canManage: boolean
}>()

const emit = defineEmits<{
  edit: []
  select: [key: string]
  reviewed: []
  debug: []
}>()

const reviewOpen = ref(false)

function jsonText(value: unknown) {
  if (value == null) return '{}'
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function isWriteAction(action: ProjectPageAction) {
  return action.riskLevel !== 'READ'
}

function actionSourceText(action: ProjectPageAction) {
  if (action.sourceType === 'SDK') return 'SDK 注册'
  if (action.sourceType === 'AI_SCAN') return 'AI 扫描'
  if (action.sourceType === 'AI_ONBOARDING') return '接入登记'
  return '手动维护'
}

function actionTypeLabel(type?: string | null) {
  if (!type || type === 'PAGE_ACTION') return '页面动作'
  if (type === 'NAVIGATION') return '页面跳转'
  if (type === 'FORM_FILL') return '表单填充'
  return type
}
</script>

<template>
  <section
    class="page-action-inline foundation-section-card"
    :aria-labelledby="page.actions.length ? undefined : 'page-action-inline-title'"
  >
    <header v-if="!page.actions.length" class="foundation-section-heading">
      <span class="foundation-section-heading__icon"><el-icon><Tools /></el-icon></span>
      <div>
        <small>供 AI 调用</small>
        <h3 id="page-action-inline-title">可调用操作</h3>
        <p>登记页面可执行契约，供 AI 实施、调试验证和后续运行时调用。</p>
      </div>
      <div class="foundation-section-heading__actions">
        <span class="foundation-section-count"><strong>{{ page.actions.length }}</strong> 个操作</span>
        <el-button v-if="canManage" type="primary" plain :icon="Plus" @click="emit('edit')">新增手动操作</el-button>
      </div>
    </header>

    <section v-if="page.actions.length" class="resource-action-pane">
      <LiquidGlassSelect :model-value="selectedAction?.actionKey" aria-label="选择审核动作" filterable
        placeholder="选择当前页面动作" @update:model-value="emit('select', String($event))">
        <el-option v-for="item in page.actions" :key="item.id" :value="item.actionKey" :label="`${item.title} · ${item.actionKey}`" />
      </LiquidGlassSelect>
      <article v-if="selectedAction" class="operation-contract-detail">
        <header>
          <div>
            <small>操作详情 · {{ actionSourceText(selectedAction) }}</small>
            <h3>{{ pageWorkbenchActionTitle(selectedAction) }}</h3>
            <code>{{ selectedAction.actionKey }}</code>
          </div>
          <el-tag
            :class="{ 'is-write': isWriteAction(selectedAction) }"
            effect="light"
            :title="selectedAction.riskLevel"
          >{{ pageWorkbenchRiskLabel(selectedAction.riskLevel) }}</el-tag>
        </header>
        <div class="operation-contract-scroll">
          <section class="operation-contract-card">
            <p>{{ pageWorkbenchHumanText(selectedAction.description, '当前操作尚未提供中文说明。') }}</p>
            <dl>
              <div><dt>效果审核</dt><dd>{{ reviewLabel(page, selectedAction) }}</dd></div>
              <div><dt>真实执行</dt><dd>{{ verificationLabel(page, selectedAction, true) }}</dd></div>
              <div><dt>启用状态</dt><dd>{{ selectedAction.status === 'ACTIVE' ? '已启用' : '已停用' }}</dd></div>
              <div><dt>允许的 Agent</dt><dd>{{ selectedAction.allowedAgentIds?.join('、') || '未单独限制' }}</dd></div>
              <div><dt>操作类型</dt><dd>{{ actionTypeLabel(selectedAction.actionType) }}</dd></div>
              <div v-if="selectedAction.submitPolicy"><dt>提交策略</dt><dd>{{ selectedAction.submitPolicy === 'PAGE_CONFIRM' ? '页面确认' : selectedAction.submitPolicy === 'AUTO' ? '自动提交' : selectedAction.submitPolicy }}</dd></div>
              <div><dt>执行前确认</dt><dd>{{ selectedAction.confirmRequired ? '需要用户确认' : '按运行时风险规则判定' }}</dd></div>
              <div><dt>权限键</dt><dd>{{ selectedAction.permissionKey || '未单独声明' }}</dd></div>
              <div><dt>实现引用</dt><dd>{{ selectedAction.implementationRef || '尚未同步' }}</dd></div>
            </dl>
            <details>
              <summary>输入与输出契约</summary>
              <div class="operation-schema-grid">
                <section><strong>输入契约</strong><pre>{{ jsonText(selectedAction.inputSchema) }}</pre></section>
                <section><strong>输出契约</strong><pre>{{ jsonText(selectedAction.outputSchema) }}</pre></section>
              </div>
            </details>
          </section>
        </div>
        <footer>
          <div>
            <el-button @click="reviewOpen = true">审核操作效果</el-button>
            <slot name="links" />
            <el-button v-if="canManage" :icon="EditPen" @click="emit('edit')">编辑手动操作</el-button>
            <el-button type="primary" :icon="VideoPlay" @click="emit('debug')">在真实页面调试</el-button>
          </div>
        </footer>
      </article>
      <p v-else role="status">链接中的动作已不在当前页面，请重新选择。</p>
    </section>

    <div v-else class="foundation-section-empty">
      <span><el-icon><Tools /></el-icon></span>
      <div>
        <strong>尚未登记可调用操作</strong>
        <p>登记后即可在 AI 实施和调试验证中使用，不需要先进入独立操作页面。</p>
      </div>
    </div>
    <PageActionEffectReviewDialog
      :key="selectedAction?.id"
      v-model="reviewOpen"
      @reviewed="emit('reviewed')"
      :project-code="page.projectCode"
      :page-key="page.pageKey"
      :action-key="selectedAction?.actionKey || ''"
    />
  </section>
</template>

<style scoped src="./PagePanelSection.css"></style>
<style scoped>
.page-action-inline {
  display: flex;
  min-width: 0;
  min-height: 0;
  flex: 0 0 auto;
  flex-direction: column;
  overflow: hidden;
}

.foundation-section-heading__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.resource-action-pane {
  min-height: 430px;
  flex: 1;
  padding: 12px;
  scrollbar-gutter: stable;
  scrollbar-width: thin;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 8px;
  overflow: hidden;
  border-top: 1px solid var(--border-divider);
}

.operation-contract-detail {
  display: flex;
  flex-direction: column;
  background: transparent;
  min-width: 0;
  min-height: 0;
}

.operation-contract-detail > header {
  display: flex;
  min-height: 86px;
  flex: 0 0 auto;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px 12px;
  border-bottom: 1px solid var(--border-divider);
}

.operation-contract-detail > header small,
.operation-contract-detail h3,
.operation-contract-detail code {
  display: block;
  margin: 0;
}

.operation-contract-detail > header small {
  color: var(--brand-active);
  font-size: 9px;
  font-weight: 720;
}

.operation-contract-detail h3 {
  margin-top: 3px;
  color: var(--text-primary);
  font-size: 14px;
}

.operation-contract-detail code {
  margin-top: 5px;
  color: var(--brand-active);
  font-size: 9px;
}

.operation-contract-detail > header > .el-tag {
  border-color: transparent;
  background: var(--status-success-soft);
  color: var(--status-success);
  font-size: 8px;
  font-weight: 760;
}

.operation-contract-detail > header > .el-tag.is-write {
  background: var(--status-danger-soft);
  color: var(--status-danger);
}

.operation-contract-scroll {
  min-height: 0;
  flex: 1;
  background: transparent;
}

.operation-contract-card {
  padding: 15px;
  border: 1px solid var(--border-subtle);
  border-radius: 12px;
  background: transparent;
  font-size: 13px;
}

.operation-contract-card > p {
  margin: 0 0 14px;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.operation-contract-card > dl {
  display: grid;
  margin: 0;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 214px), 1fr));
  gap: 9px;
}

.operation-contract-card > dl > div {
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
}

.operation-contract-detail dt,
.operation-contract-detail dd {
  margin: 0;
  line-height: 1.6;
}

.operation-contract-detail dt {
  color: var(--text-muted);
  font-size: 12px;
}

.operation-contract-detail dd {
  margin-top: 3px;
  overflow-wrap: anywhere;
  color: var(--text-primary);
  font-size: 13px;
}

.operation-schema-grid {
  display: grid;
  margin-top: 12px;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 214px), 1fr));
  gap: 9px;
}

.operation-schema-grid section {
  min-width: 0;
}

.operation-schema-grid strong {
  color: var(--text-primary);
  font-size: 10px;
}

.operation-schema-grid pre {
  max-height: 142px;
  margin: 6px 0 0;
  padding: 10px;
  overflow: auto;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--surface-solid-control) 72%, transparent);
  color: var(--text-secondary);
  font-size: 9px;
  line-height: 1.45;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.operation-contract-detail > footer {
  display: flex;
  min-height: 62px;
  flex: 0 0 auto;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 12px 0 0;
  border-top: 1px solid var(--border-divider);
  background: var(--surface-solid-panel);
  box-shadow: 0 -8px 20px
    color-mix(in srgb, var(--text-primary) 3%, transparent);
  flex-wrap: wrap;
}

.operation-contract-detail > footer > div {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.foundation-section-heading { gap: 8px; }
.foundation-section-empty > div { min-width: 0; flex: 1; }
.operation-contract-card summary { cursor: pointer; color: var(--text-primary); }
.operation-contract-detail footer :deep(.el-button) { margin: 0; }

@media (max-width: 720px) {
  .foundation-section-empty { align-items: flex-start; }
  .resource-action-pane { overflow-y: auto; }

  .foundation-section-heading__actions {
    width: 100%;
    align-items: stretch;
    flex-direction: column;
    grid-column: 1 / -1;
  }

  .foundation-section-heading__actions .el-button {
    width: 100%;
  }

  .operation-contract-detail {
    min-height: 560px;
  }
}
</style>
