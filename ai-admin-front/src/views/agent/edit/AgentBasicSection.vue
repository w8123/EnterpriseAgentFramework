<template>
  <AppDialog
    :model-value="!!basicDialog"
    title="基本信息"
    width="min(680px, 94vw)"
    append-to-body
    destroy-on-close
    @update:model-value="basicDialog = null"
    @opened="focusRequired"
  >
    <el-form id="agent-config-basic" ref="identityRef" :model="draft" :rules="rules" label-position="top" @submit.prevent>
      <div class="form-grid two agent-identity-grid">
        <el-form-item label="名称" prop="name">
          <el-input ref="nameInput" v-model.trim="draft.name" placeholder="如：合同审核助手" />
        </el-form-item>
        <el-form-item label="唯一标识" prop="keySlug">
          <el-input ref="slugInput" v-model.trim="draft.keySlug" placeholder="如 contract-review" :disabled="!slugEditable" />
          <small v-if="slugEditable">创建后不可修改</small>
        </el-form-item>
        <el-form-item label="所属范围">
          <el-select
            :model-value="draft.projectId ?? (requiresSelection ? undefined : 'independent')"
            :disabled="!slugEditable && independentAgent"
            filterable
            placeholder="请选择范围"
            @change="draft.projectId = $event === 'independent' ? null : $event; requiresSelection = false"
          >
            <el-option v-if="(slugEditable && canCreateIndependentAgent) || independentAgent" value="independent" label="独立应用（无所属项目）" />
            <el-option
              v-for="project in writableScanProjects"
              :key="project.id"
              :label="projectOptionLabel(project)"
              :value="project.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item v-if="draft.projectId" label="允许使用的角色">
          <AgentRoleInput v-model="draft.allowedRoles" placeholder="输入角色后按回车，留空不限制" />
        </el-form-item>
        <el-form-item label="描述" class="wide">
          <el-input
            v-model="draft.description"
            type="textarea"
            :rows="4"
            resize="none"
            placeholder="一句话说明职责与适用场景"
          />
        </el-form-item>
      </div>
      <el-switch v-if="isNew && slugEditable" v-model="draft.enabled" active-text="启用 Agent" aria-label="启用 Agent" />
      <p v-if="!draft.projectId">创建后可设置协作者和个人工作台受众。调用模型前，须按应用 ID 授予模型使用权并配置独立限额。</p>
      <p v-else>名称、描述、项目和角色随保存立即生效。启停请在 Agent 列表操作。</p>
    </el-form>
    <template #footer>
      <el-button @click="basicDialog = null">取消</el-button>
      <el-button type="primary" @click="apply">
        {{ basicDialog === 'save' ? '保存草稿' : '确定' }}
      </el-button>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import type { FormInstance, InputInstance } from 'element-plus'
import AgentRoleInput from './AgentRoleInput.vue'
import AppDialog from '@/components/common/AppDialog.vue'
import { useAgentEditorContext } from './useAgentEditor'

const {
  basicDialog, isNew, unconfirmedProject, canCreateIndependentAgent, independentAgent, slugEditable, writableScanProjects, form, rules, projectOptionLabel,
  handleProjectChange, handleSave,
} = useAgentEditorContext()

const identityRef = ref<FormInstance>()
const nameInput = ref<InputInstance>()
const slugInput = ref<InputInstance>()
const requiresSelection = ref(false)
const draft = ref({ ...form })
watch(basicDialog, (action) => {
  requiresSelection.value = unconfirmedProject.value
  if (action) draft.value = { ...form, allowedRoles: [...(form.allowedRoles || [])] }
}, { immediate: true })

function focusRequired() {
  if (!draft.value.name.trim()) nameInput.value?.focus()
  else if (!draft.value.keySlug.trim()) slugInput.value?.focus()
}

async function apply() {
  const action = basicDialog.value
  if (!action || requiresSelection.value || !await identityRef.value?.validate().catch(() => false)) return
  const projectChanged = form.projectId !== draft.value.projectId
  Object.assign(form, draft.value)
  if (projectChanged || unconfirmedProject.value) handleProjectChange(form.projectId)
  basicDialog.value = null
  if (action === 'save') await handleSave()
}
</script>

<style scoped lang="scss">
.form-grid {
  min-width: 0;
}

.form-grid {
  display: grid;
  gap: var(--section-gap);
}

.form-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.agent-identity-grid {
  gap: 20px 16px;
  margin-bottom: 16px;
}

.agent-identity-grid :deep(.el-form-item) {
  margin-bottom: 0;
}

.wide {
  grid-column: span 2;
}

small { color:var(--text-muted); line-height:1.8; }

@media (max-width: 960px) {
  .form-grid.two {
      grid-template-columns: 1fr;
    }

  .wide {
      grid-column: auto;
    }
}

</style>
