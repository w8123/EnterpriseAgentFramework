<template>
  <AppDialog
    :model-value="visible"
    title="新建 Workflow"
    width="min(720px, 94vw)"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <el-form label-position="top" class="create-form">
      <div v-if="importedFile" class="create-import-summary">
        <strong>导入：{{ importedFile.workflow.name || importedFile.workflow.keySlug || '工作流文件' }}</strong>
        <span v-if="importReport">
          来自 {{ importReport.sourceLabel }}：{{ importReport.converted }} 个节点已转换<template v-if="importReport.placeholders">，{{ importReport.placeholders }} 个需要你补上</template>。会创建为一个新草稿，模型用工作流默认模型。
        </span>
        <span v-else>会创建为一个新草稿，原来的模型选择已清空，用工作流默认模型。</span>
        <ul v-if="importReport" class="create-import-notes" aria-label="节点转换结果">
          <li v-for="(note, index) in importReport.notes" :key="`${note.node}-${index}`" :class="`is-${note.level}`">
            <em>{{ note.level === 'todo' ? '要补' : note.level === 'review' ? '请看' : '已转' }}</em>
            <b>{{ note.node }}</b>：{{ note.result }}
          </li>
          <li v-for="remark in importReport.remarks" :key="remark" class="is-review"><em>说明</em>{{ remark }}</li>
        </ul>
        <ul v-if="importDependencyLines.length">
          <li v-for="line in importDependencyLines" :key="line">{{ line }}</li>
        </ul>
        <span v-if="importDependencyLines.length">如果当前项目没有这些，打开后在对应节点重新选择。</span>
      </div>
      <el-form-item v-else label="从哪里开始">
        <div class="create-template-grid" role="radiogroup" aria-label="从哪里开始">
          <button
            type="button"
            role="radio"
            class="create-template-card"
            :class="{ active: !createForm.templateKey }"
            :aria-checked="!createForm.templateKey"
            @click="emit('select-template', '')"
          >
            <strong>空白</strong>
            <span>从开始和结束两个节点搭起</span>
          </button>
          <button
            v-for="item in WORKFLOW_TEMPLATES"
            :key="item.key"
            type="button"
            role="radio"
            class="create-template-card"
            :class="{ active: createForm.templateKey === item.key }"
            :aria-checked="createForm.templateKey === item.key"
            @click="emit('select-template', item.key)"
          >
            <strong>{{ item.name }}</strong>
            <span>{{ item.description }}</span>
            <em>{{ item.tags.join(' · ') }}</em>
          </button>
        </div>
        <p v-if="selectedTemplate" class="create-project-hint">创建后还要做：{{ selectedTemplate.setupHint }}</p>
      </el-form-item>
      <el-form-item label="名称" required>
        <el-input
          v-model="createForm.name"
          maxlength="80"
          show-word-limit
          placeholder="订单页助手"
          @blur="emit('fill-key-slug')"
        />
      </el-form-item>
      <el-form-item label="Key" required>
        <el-input
          v-model="createForm.keySlug"
          maxlength="128"
          placeholder="orders-page-assistant"
        />
      </el-form-item>
      <el-form-item label="所属范围">
        <el-select
          :model-value="createForm.projectId ?? (canCreateIndependentWorkflow ? 'independent' : undefined)"
          class="create-project-select"
          :disabled="createProjectSelectDisabled"
          :placeholder="createProjectPlaceholder"
          @update:model-value="emit('select-project', $event)"
        >
          <el-option v-if="canCreateIndependentWorkflow && !createProjectSelectDisabled" value="independent" label="独立应用（不绑定系统）" />
          <el-option
            v-for="project in createProjectOptions"
            :key="project.id"
            :label="`${project.name} · ${project.projectCode}`"
            :value="project.id"
          >
            <div class="create-project-option">
              <span>{{ project.name }}</span>
              <small>{{ project.projectCode }}</small>
            </div>
          </el-option>
        </el-select>
        <div v-if="createProjectHint || createCatalogRetryAvailable" class="create-project-feedback" aria-live="polite">
          <p v-if="createProjectHint" class="create-project-hint">{{ createProjectHint }}</p>
          <el-button
            v-if="createCatalogRetryAvailable"
            class="create-project-retry"
            text
            type="primary"
            :loading="createCatalogRetrying"
            @click="emit('retry-catalog')"
          >
            重试加载项目目录
          </el-button>
        </div>
      </el-form-item>
      <el-form-item label="类型">
        <el-select v-model="createForm.workflowKind" class="create-kind-select">
          <el-option
            v-for="item in WORKFLOW_KIND_SELECT_OPTIONS"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="描述">
        <el-input
          v-model="createForm.description"
          type="textarea"
          :rows="3"
          maxlength="240"
          show-word-limit
          placeholder="可选"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <LiquidGlassButton :disabled="creating" @click="emit('update:visible', false)">取消</LiquidGlassButton>
      <LiquidGlassButton
        type="primary"
        :disabled="createSubmitDisabled"
        :loading="creating"
        @click="emit('submit')"
      >
        创建并进入编排
      </LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { WORKFLOW_TEMPLATES, type WorkflowTemplate } from '@/utils/workflowTemplates'
import type { WorkflowFile } from '@/utils/workflowExchange'
import type { ForeignImportReport } from '@/utils/workflowForeignImport'
import type { ScanProject } from '@/types/scanProject'
import { WORKFLOW_KIND_SELECT_OPTIONS } from '@/utils/workflowLabels'
import type { WorkflowCreateFormState } from '@/views/workflow/composables/useWorkflowCreateDialog'

defineProps<{
  visible: boolean
  creating: boolean
  createCatalogRetrying: boolean
  createForm: WorkflowCreateFormState
  importedFile: WorkflowFile | null
  importReport: ForeignImportReport | null
  selectedTemplate: WorkflowTemplate | null
  importDependencyLines: string[]
  canCreateIndependentWorkflow: boolean
  createProjectOptions: ScanProject[]
  createProjectSelectDisabled: boolean
  createProjectPlaceholder: string
  createProjectHint: string
  createCatalogRetryAvailable: boolean
  createSubmitDisabled: boolean
}>()

const emit = defineEmits<{
  'update:visible': [value: boolean]
  'select-template': [key: string]
  'fill-key-slug': []
  'select-project': [value: unknown]
  'retry-catalog': []
  submit: []
}>()
</script>

<style scoped lang="scss">
.create-form {
  display: grid;
  gap: 2px;
}

.create-project-select,
.create-kind-select {
  width: 100%;
}

.create-project-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;

  span {
    overflow: hidden;
    text-overflow: ellipsis;
  }

  small {
    flex: 0 0 auto;
    color: var(--text-muted);
  }
}

.create-project-hint {
  margin: 6px 0 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}

.create-project-feedback {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.create-project-retry {
  flex: 0 0 auto;
  min-height: 24px;
  padding: 0;
  font-size: 12px;
}

.create-template-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 8px;
  width: 100%;
}

.create-template-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px;
  border: 1px solid var(--border-readable);
  border-radius: 12px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;

  strong {
    font-size: 13px;
  }

  span {
    font-size: 12px;
    line-height: 1.45;
    color: var(--text-secondary);
  }

  em {
    font-size: 11px;
    font-style: normal;
    color: var(--brand-primary);
  }

  &.active {
    border-color: var(--brand-primary);
    box-shadow: 0 0 0 1px var(--brand-primary) inset;
  }
}

.create-import-summary {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 14px;
  padding: 10px 12px;
  border: 1px solid var(--border-readable);
  border-radius: 12px;
  font-size: 12px;
  color: var(--text-secondary);

  strong {
    font-size: 13px;
    color: var(--text-primary);
  }

  ul {
    margin: 2px 0;
    padding-left: 18px;
  }

  .create-import-notes {
    max-height: 240px;
    overflow: auto;
    padding-left: 0;
    list-style: none;

    li {
      padding: 2px 0;
      line-height: 1.5;
    }

    em {
      display: inline-block;
      min-width: 34px;
      margin-right: 6px;
      font-style: normal;
      font-weight: 600;
      color: var(--el-color-success);
    }

    .is-review em {
      color: var(--el-color-warning);
    }

    .is-todo em {
      color: var(--el-color-danger);
    }

    b {
      color: var(--text-primary);
      font-weight: 600;
    }
  }
}
</style>
