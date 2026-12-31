<template>
  <WorkbenchPanel
    v-show="activeConfigSection === 'knowledge'"
    id="agent-config-knowledge"
    class="knowledge-panel"
    title="知识库"
    density="compact"
  >
    <template #actions>
      <el-button type="primary" :icon="Plus" :disabled="isNew || (independentAgent && !canManageAgent)" @click="openKnowledgePicker">
        添加知识库
      </el-button>
    </template>
    <LiquidGlassNotice
      v-if="isNew"
      type="info"
      title="请先保存当前 Agent，再添加知识库。"
      source="backdrop"
    />
    <LiquidGlassNotice v-if="independentAgent && !isNew" type="info"
      title="自动接入知识库需要同时管理智能体、独立知识库和所选模型，并可创建、发布工作流。" source="backdrop" />
    <div v-if="!isNew && !knowledgeTools.length" class="knowledge-empty-state">
      <span class="knowledge-card__icon"><el-icon><Reading /></el-icon></span>
      <strong>暂未添加知识库</strong>
      <p>添加后，用户问到制度、流程等资料时，Agent 会查询知识库并附上出处。</p>
    </div>
    <div v-else-if="knowledgeTools.length" class="knowledge-list">
      <article v-for="row in knowledgeTools" :key="row.workflowId" class="knowledge-card">
        <span class="knowledge-card__icon"><el-icon><Reading /></el-icon></span>
        <div class="knowledge-card__copy">
          <strong>{{ knowledgeToolLabel(row) }}</strong>
          <p>通过知识问答 Workflow 查询{{ row.workflowVersion ? ` · ${row.workflowVersion}` : '' }}</p>
        </div>
        <div class="knowledge-card__actions">
          <span>{{ row.enabled !== false ? '已启用' : '已停用' }}</span>
          <el-switch v-model="row.enabled" size="small" :aria-label="`启用 ${knowledgeToolLabel(row)}`"
            :disabled="row.enabled !== false && workflowPolicies[row.workflowId]?.routing === 'REQUIRED'" />
          <el-button link type="danger" @click="removeWorkflowToolById(row.workflowId)">移除</el-button>
        </div>
        <AgentWorkflowPolicy class="knowledge-policy" :tool="row" />
      </article>
      <p class="knowledge-hint">修改只保存在草稿里；保存草稿后可以先调试，再发布。</p>
    </div>
  </WorkbenchPanel>

  <AppDialog
    v-model="knowledgePickerVisible"
    title="添加知识库"
    width="min(640px, calc(100vw - 32px))"
    append-to-body
    destroy-on-close
  >
    <div class="knowledge-picker" v-loading="knowledgeOptionsLoading">
      <p class="knowledge-picker__intro">选择后将创建或复用知识问答 Workflow，必要时先发布该 Workflow。Agent 配置只加入草稿，发布后生效。</p>
      <div
        v-if="!knowledgeOptionsLoading && knowledgeLoadError"
        class="knowledge-empty-state is-compact"
        role="alert"
      >
        <strong>{{ knowledgeLoadError }}</strong>
        <el-button type="primary" plain size="small" @click="loadKnowledgeOptions">重试</el-button>
      </div>
      <div v-else-if="!knowledgeOptionsLoading && !knowledgeOptions.length" class="knowledge-empty-state is-compact">
        <strong>没有可用的知识库</strong>
      </div>
      <div v-for="kb in knowledgeOptions" :key="knowledgeOptionKey(kb)" class="knowledge-picker__row">
        <div class="knowledge-card__copy">
          <strong>{{ kb.name || kb.code }}</strong>
          <p>{{ kb.description || kb.code }}</p>
        </div>
        <el-button v-if="knowledgeOptionAttached(kb)" disabled>已添加</el-button>
        <el-button
          v-else
          type="primary"
          plain
          :loading="knowledgeAddingKey === knowledgeOptionKey(kb)"
          :disabled="Boolean(knowledgeAddingKey) && knowledgeAddingKey !== knowledgeOptionKey(kb)"
          @click="addKnowledgeBase(kb)"
        >
          添加
        </el-button>
      </div>
    </div>
    <template #footer>
      <LiquidGlassButton @click="knowledgePickerVisible = false">完成</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { Plus, Reading } from '@element-plus/icons-vue'
import AppDialog from '@/components/common/AppDialog.vue'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { useAgentEditorContext } from './useAgentEditor'
import AgentWorkflowPolicy from './AgentWorkflowPolicy.vue'
import { LiquidGlassNotice, LiquidGlassButton } from '@/components/common/liquid-glass'

const {
  isNew,
  independentAgent,
  canManageAgent,
  activeConfigSection,
  knowledgeTools,
  workflowPolicies,
  knowledgeToolLabel,
  knowledgePickerVisible,
  knowledgeOptions,
  knowledgeOptionsLoading,
  knowledgeLoadError,
  knowledgeAddingKey,
  knowledgeOptionKey,
  knowledgeOptionAttached,
  loadKnowledgeOptions,
  openKnowledgePicker,
  addKnowledgeBase,
  removeWorkflowToolById,
} = useAgentEditorContext()
</script>

<style scoped lang="scss">
.knowledge-empty-state {
  display: grid;
  min-height: 220px;
  place-items: center;
  align-content: center;
  gap: 10px;
  color: var(--text-primary);
  text-align: center;
}

.knowledge-empty-state.is-compact {
  min-height: 120px;
}

.knowledge-empty-state p,
.knowledge-hint,
.knowledge-picker__intro {
  margin: 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 19px;
}

.knowledge-list,
.knowledge-picker {
  display: grid;
  gap: 12px;
}

.knowledge-card,
.knowledge-picker__row {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid var(--border-divider);
  border-radius: var(--radius-lg);
  background: var(--surface-solid-control);
}

.knowledge-picker__row {
  background: var(--surface-glass-inset);
}

.knowledge-card { flex-wrap: wrap; }
.knowledge-card .knowledge-policy { width: 100%; padding: 12px 0 0; }

.knowledge-card__icon {
  display: grid;
  width: 44px;
  height: 44px;
  flex: 0 0 44px;
  place-items: center;
  border-radius: 12px;
  color: var(--status-info);
  background: color-mix(in srgb, var(--status-info) 10%, var(--surface-solid-control));
  font-size: 20px;
}

.knowledge-card__copy {
  min-width: 0;
  flex: 1;
}

.knowledge-card__copy strong {
  display: block;
  overflow: hidden;
  color: var(--text-primary);
  font-size: 14px;
  line-height: 22px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-card__copy p {
  overflow: hidden;
  margin: 3px 0 0;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 19px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.knowledge-card__actions {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 10px;
  color: var(--text-secondary);
  font-size: 12px;
}
</style>
