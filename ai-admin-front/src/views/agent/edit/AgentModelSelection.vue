<template>
  <el-form-item label="员工选模范围" class="model-scope">
    <el-segmented
      aria-label="员工选模范围" block :model-value="selection.mode" :options="modes"
      :disabled="locked || (!!supervisor.engineProfile && selection.mode === 'FIXED')"
      @update:model-value="chooseMode"
    />
    <div class="model-note" aria-live="polite">
      <div v-if="independentAgent && isNew">先保存草稿，获得应用 ID 后可申请模型使用权。</div>
      <div v-else-if="supervisor.engineProfile">主引擎已指定，员工无法切换模型。平台节点仍可使用固定模型。</div>
      <div v-else-if="selection.mode === 'FIXED'">员工对话只使用固定模型，隐藏选模入口。</div>
      <div v-else-if="selection.mode === 'ALL'">员工可选择所有已授权且满足能力要求的对话模型，包括多模态模型。新增可用模型会自动加入。</div>
      <div v-else-if="selection.mode === 'LIMITED'">员工只能在勾选的模型之间切换。</div>
      <div v-if="(limited || selection.mode === 'ALL') && requiredModelFeatures.length">
        仅列出支持对话和{{ requiredModelFeatures.map(key => featureLabels[key]).join('、') }}的模型。
      </div>
    </div>
  </el-form-item>
  <el-form-item v-if="selection.mode === 'LIMITED' || selection.mode === 'ALL'" class="model-list">
    <template #label>
      {{ limited ? '可选模型' : '可用模型' }}
      <span class="model-count" aria-live="polite">{{ limited ? '已选 ' + picks.length + ' 个' : modelCatalogReady ? '当前可见 ' + recommendedModels.length + ' 个' : '' }}</span>
    </template>
    <el-input v-if="recommendedModels.length > 8" v-model="query" clearable placeholder="搜索模型" aria-label="搜索可选模型" />
    <div v-if="visibleModels.length || missing.length" class="model-options" role="group" aria-label="可选模型">
      <div v-for="id in missing" :key="id" class="model-row model-warning">
        <span>{{ id }} · 当前不可用</span>
        <el-button v-if="!locked" link @click="toggleModel(id, false)">移除</el-button>
      </div>
      <div v-for="model in visibleModels" :key="model.id" class="model-row">
        <el-checkbox v-if="limited" :model-value="picks.includes(model.id)" :disabled="locked"
          @change="toggleModel(model.id, $event === true)">{{ model.name || model.modelName }}</el-checkbox>
        <span v-else>{{ model.name || model.modelName }}</span>
        <small>{{ instanceFeatures(model).includes('vision') ? '多模态' : '对话' }}</small>
      </div>
    </div>
    <div v-else-if="llmModelInstancesLoading" class="model-note">正在读取模型…</div>
    <div v-else-if="!llmModelInstancesLoadError" class="model-note">{{ recommendedModels.length ? '没有匹配的模型' : '当前没有可见的可用模型' }}</div>
    <div v-if="limited && missing.length" class="model-note model-warning" role="alert">请核对授权和能力要求，或移除不可用模型。</div>
  </el-form-item>
  <el-form-item :label="defaultLabel" class="default-model">
    <el-select
      :model-value="supervisor.modelInstanceId || undefined" :aria-label="defaultLabel"
      :disabled="locked || (limited && !picks.length)" :clearable="!limited" filterable
      class="supervisor-inline-control" :placeholder="limited ? '从勾选的模型中选择' : '发布前必选'"
      :loading="llmModelInstancesLoading" @visible-change="handleModelSelectVisible" @update:model-value="chooseDefault"
    >
      <el-option v-for="item in defaultOptions" :key="item.id" :label="modelLabel(item, requiredModelFeatures)" :value="item.id" />
      <template #empty>
        <ModelSelectEmptyState model-type="LLM" :option-count="defaultOptions.length" :loading="llmModelInstancesLoading"
          :load-error="llmModelInstancesLoadError" @retry="loadModelInstances" />
      </template>
    </el-select>
    <div v-if="issue" role="alert" class="model-note model-warning">{{ issue }}</div>
    <div v-else-if="modelCatalogReady && supervisor.modelInstanceId && !defaultOptions.some(item => item.id === supervisor.modelInstanceId)"
      class="model-note model-warning" role="alert">已保留原模型，当前不可用。请核对授权和能力要求。</div>
    <div v-if="llmModelInstancesLoadError" class="model-note model-warning" role="alert">
      模型列表加载失败，已保留选择。<el-button link type="primary" @click="loadModelInstances">重新加载</el-button>
    </div>
    <div v-if="independentAgent && !isNew" class="model-note">发布前请让模型负责人向此智能体（{{ agentId }}）授予使用权。</div>
  </el-form-item>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { featureLabels, instanceFeatures, modelLabel } from '@/utils/modelCapabilities'
import { modelModes, modelSelectionIssue } from './agentModelSelection'
import { useAgentEditorContext } from './useAgentEditor'

const {
  agentId, independentAgent, isNew, canWriteAgent, supervisor, recommendedModels, requiredModelFeatures,
  llmModelInstancesLoading, llmModelInstancesLoadError, modelCatalogReady, handleModelSelectVisible, loadModelInstances,
} = useAgentEditorContext()

const query = ref('')
const locked = computed(() => !canWriteAgent.value || (isNew && independentAgent.value))
const modes = computed(() => modelModes.map(item => ({ ...item, disabled: !!supervisor.engineProfile && item.value !== 'FIXED' })))
const selection = computed(() => supervisor.modelSelection)
const limited = computed(() => selection.value.mode === 'LIMITED')
const picks = computed(() => selection.value.modelInstanceIds)
const defaultLabel = computed(() => selection.value.mode === 'FIXED' ? '固定模型' : '默认模型')
const defaultOptions = computed(() => limited.value
  ? recommendedModels.value.filter(model => picks.value.includes(model.id)) : recommendedModels.value)
const issue = computed(() => modelSelectionIssue(selection.value, supervisor.modelInstanceId, supervisor.engineProfile))
const missing = computed(() => limited.value && modelCatalogReady.value
  ? picks.value.filter(id => !recommendedModels.value.some(model => model.id === id)) : [])
const visibleModels = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (recommendedModels.value.length <= 8 || !keyword) return recommendedModels.value
  return recommendedModels.value.filter(model => (model.name + ' ' + model.modelName).toLowerCase().includes(keyword))
})

function chooseMode(value: unknown) {
  const mode = modes.value.find(item => item.value === value && !item.disabled)?.value
  if (locked.value || !mode || mode === selection.value.mode) return
  query.value = ''
  const id = supervisor.modelInstanceId
  supervisor.modelSelection = { mode, modelInstanceIds: mode === 'LIMITED' && id ? [id] : [] }
}

function toggleModel(id: string, enabled: boolean) {
  if (locked.value || !limited.value || picks.value.includes(id) === enabled) return
  if (enabled && !recommendedModels.value.some(model => model.id === id)) return
  selection.value.modelInstanceIds = enabled ? [...picks.value, id] : picks.value.filter(pick => pick !== id)
  if (!picks.value.includes(supervisor.modelInstanceId)) supervisor.modelInstanceId = defaultOptions.value[0]?.id || ''
}

function chooseDefault(value?: string) {
  if (locked.value) return
  if ((!value && !limited.value) || defaultOptions.value.some(model => model.id === value))
    supervisor.modelInstanceId = value || ''
}
</script>

<style scoped lang="scss">
.model-note { width:100%; margin-top:6px; font-size:12px; line-height:1.6; color:var(--text-muted); overflow-wrap:anywhere; }
.model-options { width:100%; max-height:168px; overflow:auto; }
.model-row { display:flex; align-items:center; justify-content:space-between; gap:8px; padding:5px 0; line-height:1.5; overflow-wrap:anywhere; }
.model-row + .model-row { border-top:1px solid var(--border-divider); }
.model-row :deep(.el-checkbox) { min-width:0; height:auto; margin:0; }
.model-row :deep(.el-checkbox__label) { min-width:0; white-space:normal; overflow-wrap:anywhere; line-height:1.5; }
.model-row small, .model-count { flex:none; color:var(--text-muted); font-size:12px; font-weight:400; }
.model-count { margin-inline-start:6px; }
.model-warning { color:var(--status-warning); }
</style>
