<template>
  <div class="knowledge-settings-tab">
    <el-alert v-if="contextError" :title="contextError" type="warning" :closable="false" show-icon>
      <LiquidGlassButton source="wallpaper" :loading="loadingContext" @click="reloadSettings">重新读取设置</LiquidGlassButton>
    </el-alert>
    <WorkbenchPanel class="glass-workspace-adaptive" title="基础信息" density="compact">
      <el-form :model="basicForm" label-width="120px" :disabled="!kb || saving || loadingContext || !hasLoadedContext">
        <el-form-item label="名称" required :error="basicErrors.name">
          <el-input v-model="basicForm.name" placeholder="请输入知识库名称" />
        </el-form-item>
        <el-form-item label="编码">
          <el-input :model-value="kb?.code || kbCode" disabled />
        </el-form-item>
        <el-form-item label="可见范围">
          <el-select v-model="basicForm.scope" style="width: 100%" @change="handleScopeChange">
            <el-option label="工作区共享" value="WORKSPACE" />
            <el-option label="指定项目" value="PROJECT" />
            <el-option v-if="basicForm.scope === 'SHARED'" label="全局共享" value="SHARED" />
          </el-select>
          <div class="field-hint">{{ scopeHint }}</div>
        </el-form-item>
        <el-form-item v-if="basicForm.scope === 'PROJECT'" label="所属项目" required :error="basicErrors.projectCode">
          <el-select
            v-model="basicForm.projectCode"
            filterable
            allow-create
            default-first-option
            placeholder="请选择所属项目"
            :loading="projectsLoading"
            style="width: 100%"
            @visible-change="(visible: boolean) => visible && scanProjects.length === 0 && fetchProjects()"
          >
            <el-option
              v-for="proj in projectOptions"
              :key="proj.code"
              :label="proj.label"
              :value="proj.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="说明" prop="description">
          <el-input v-model="basicForm.description" type="textarea" :rows="3" placeholder="简要说明知识范围或用途（可选）" />
        </el-form-item>
        <el-form-item v-if="!isExternal" label="向量模型">
          <el-input :model-value="lockedEmbeddingDisplay" disabled />
          <div class="field-hint">向量模型与向量集合维度在创建后锁定；如需更换请新建知识库。</div>
        </el-form-item>
        <el-form-item v-if="!isExternal" label="重排模型">
          <el-select
            v-model="basicForm.rerankModelInstanceId"
            filterable
            clearable
            placeholder="请选择重排模型（可选）"
            :loading="modelLoading"
            style="width: 100%"
            @visible-change="(visible: boolean) => visible && fetchRerankModels()"
          >
            <el-option
              v-if="basicForm.rerankModelInstanceId && !rerankModels.some(item => item.id === basicForm.rerankModelInstanceId)"
              :value="basicForm.rerankModelInstanceId"
              :label="modelName(basicForm.rerankModelInstanceId)"
              disabled
            />
            <el-option v-for="item in rerankModels" :key="item.id" :label="`${item.name} / ${item.modelName}`" :value="item.id" />
            <template #empty>
              <ModelSelectEmptyState
                model-type="RERANKER"
                :option-count="rerankModels.length"
                :loading="modelLoading"
                :load-error="modelLoadError"
                @retry="fetchRerankModels"
              />
            </template>
          </el-select>
        </el-form-item>
      </el-form>
    </WorkbenchPanel>

    <el-form :model="form" label-width="120px" class="knowledge-settings-tab" :disabled="!kb || saving || loadingContext || !hasLoadedContext">
      <WorkbenchPanel v-if="isExternal" class="glass-workspace-adaptive" title="检索" density="compact">
        <el-row :gutter="16">
          <el-col :xs="24" :sm="24" :md="12">
            <el-form-item label="返回条数">
              <el-input-number v-model="form.topK" :min="1" :max="20" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12">
            <el-form-item label="相似度下限">
              <el-slider v-model="form.similarityThreshold" :min="0" :max="1" :step="0.05" show-input />
            </el-form-item>
          </el-col>
        </el-row>
        <div class="panel-hint">相似度下限会传给外部系统（ima 不返回相似度，按它自己的排序给分）；切分、向量模型等在外部系统里设置。</div>
      </WorkbenchPanel>

      <WorkbenchPanel v-if="!isExternal" class="glass-workspace-adaptive" title="切分" density="compact">
        <el-row :gutter="16">
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="切分方式">
              <el-select v-model="form.splitType" style="width: 100%">
                <el-option label="固定长度" value="FIXED" />
                <el-option label="按段落" value="PARAGRAPH" />
                <el-option label="按语义" value="SEMANTIC" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="段落长度（字）">
              <el-input-number v-model="form.chunkSize" :min="100" :max="4000" :step="100" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="前后重叠（字）" :error="chunkOverlapError">
              <el-input-number v-model="form.chunkOverlap" :min="0" :max="1000" :step="10" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <div class="panel-hint">Markdown 和 Word 总是先按标题切；改动只对之后上传、工作流写入或重新解析的文件生效。</div>
      </WorkbenchPanel>

      <WorkbenchPanel v-if="!isExternal" class="glass-workspace-adaptive" title="检索" density="compact">
        <el-row :gutter="16">
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="检索方式">
              <el-segmented v-model="form.searchMode" :options="searchModeOptions" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="返回条数">
              <el-input-number v-model="form.topK" :min="1" :max="20" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="重排序">
              <el-switch v-model="form.rerankEnabled" :disabled="!basicForm.rerankModelInstanceId" />
              <div v-if="!basicForm.rerankModelInstanceId" class="field-hint">先给知识库配置重排模型才能开启。</div>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="相似度下限">
              <el-slider v-model="form.similarityThreshold" :min="0" :max="1" :step="0.05" show-input />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="语义权重">
              <el-slider v-model="form.vectorWeight" :min="0" :max="1" :step="0.05" show-input />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="24" :md="12" :lg="8">
            <el-form-item label="关键词权重">
              <el-slider v-model="form.keywordWeight" :min="0" :max="1" :step="0.05" show-input />
            </el-form-item>
          </el-col>
        </el-row>
        <div class="panel-hint">Agent 对话、Workflow 知识节点（没有单独设置时）和「检索测试」都使用这里的设置。低于相似度下限的段落不会返回。</div>
      </WorkbenchPanel>

      <div v-if="canWriteKnowledge" class="form-footer">
        <LiquidGlassButton source="wallpaper" type="primary" :loading="saving || loadingContext" :disabled="!settingsRevision" @click="handleSave">保存设置</LiquidGlassButton>
      </div>
    </el-form>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { getKnowledgeSettingsContext, saveKnowledgeSettings } from '@/api/knowledge'
import type { KnowledgeSettingsContext } from '@/api/knowledge'
import { getModelInstances } from '@/api/model'
import { getScanProjects } from '@/api/scanProject'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import type { KbConfig, KnowledgeBase } from '@/types/knowledge'
import type { ModelInstance } from '@/types/model'
import type { ScanProject } from '@/types/scanProject'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_KNOWLEDGE_WRITE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const canWriteKnowledge = computed(() => can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))

const props = defineProps<{
  kbCode: string
  kb: KnowledgeBase | null
  modelName: (id?: string | null) => string
}>()

const emit = defineEmits<{
  saved: []
}>()

const REQUIRED_BEFORE_KEYS = [
  'name', 'description', 'rerankModelInstanceId', 'scope', 'projectCode',
  'chunkSize', 'chunkOverlap', 'splitType', 'searchMode', 'topK',
  'similarityThreshold', 'rerankEnabled', 'vectorWeight', 'keywordWeight',
] as const

const isExternal = computed(() => props.kb?.sourceType === 'EXTERNAL')
const searchModeOptions = [{ label: '混合', value: 'hybrid' }, { label: '语义', value: 'vector' }, { label: '关键词', value: 'keyword' }]
const saving = ref(false)
const loadingContext = ref(false)
const settingsRevision = ref('')
const hasLoadedContext = ref(false)
const contextError = ref('')
const lockedEmbeddingId = ref<string | null>(null)
const lockedDimension = ref<number | null>(null)
let loadGeneration = 0
let loadedState = ''
const basicValidationAttempted = ref(false)
const basicForm = reactive({
  name: '',
  code: '',
  description: '',
  scope: 'WORKSPACE',
  projectCode: '',
  rerankModelInstanceId: '',
})
const basicErrors = computed(() => ({
  name: basicValidationAttempted.value && !basicForm.name.trim() ? '请输入知识库名称' : '',
  projectCode: basicValidationAttempted.value && basicForm.scope === 'PROJECT' && !basicForm.projectCode.trim()
    ? '请选择所属项目'
    : '',
}))
const chunkOverlapError = computed(() =>
  basicValidationAttempted.value && !isExternal.value && form.chunkOverlap >= form.chunkSize
    ? '前后重叠必须小于段落长度'
    : '')

const lockedEmbeddingDisplay = computed(() => {
  const id = lockedEmbeddingId.value || props.kb?.embeddingModelInstanceId || ''
  const label = props.modelName(id)
  const dim = lockedDimension.value ?? props.kb?.dimension
  return dim && dim > 0 ? `${label}（${dim} 维）` : label
})

const scopeHint = computed(() => {
  if (basicForm.scope === 'PROJECT') {
    return '仅对所选项目可见，且支持同一项目的 Workflow 知识写入节点写入内容。'
  }
  if (basicForm.scope === 'SHARED') {
    return '全局共享知识库，所有有知识库读取权限的项目与工作区均可检索。'
  }
  return '在当前工作区内共享检索；如需在 Workflow 中使用知识写入节点，请改为「指定项目」。'
})

const rerankModels = ref<ModelInstance[]>([])
const modelLoading = ref(false)
const modelLoadError = ref(false)
const scanProjects = ref<ScanProject[]>([])
const projectsLoading = ref(false)

const projectOptions = computed(() => {
  const seen = new Set<string>()
  const options: Array<{ code: string; label: string }> = []
  for (const proj of scanProjects.value) {
    const code = proj.projectCode?.trim()
    if (!code || seen.has(code)) continue
    seen.add(code)
    options.push({ code, label: proj.name ? `${proj.name}（${code}）` : code })
  }
  const current = basicForm.projectCode.trim()
  if (current && !seen.has(current)) {
    options.unshift({ code: current, label: current })
  }
  return options
})

async function fetchRerankModels() {
  if (!canLoadModelCatalog()) return
  modelLoading.value = true
  modelLoadError.value = false
  try {
    const { data } = await getModelInstances({ modelType: 'RERANKER' })
    rerankModels.value = normalizeActiveModelInstances(data, 'RERANKER')
  } catch {
    rerankModels.value = []
    modelLoadError.value = true
  } finally {
    modelLoading.value = false
  }
}

async function fetchProjects() {
  if (projectsLoading.value) return
  projectsLoading.value = true
  try {
    const { data } = await getScanProjects({}, { errorFeedback: 'local' })
    scanProjects.value = Array.isArray(data) ? data : []
  } catch {
    scanProjects.value = []
  } finally {
    projectsLoading.value = false
  }
}

function handleScopeChange(nextScope: string) {
  if (nextScope !== 'PROJECT') {
    basicForm.projectCode = ''
  } else {
    void fetchProjects()
  }
}

onMounted(() => {
  void fetchRerankModels()
  void fetchProjects()
})

const form = reactive<KbConfig>({
  splitType: 'FIXED',
  chunkSize: 500,
  chunkOverlap: 50,
  searchMode: 'hybrid',
  topK: 5,
  similarityThreshold: 0.5,
  rerankEnabled: false,
  vectorWeight: 0.7,
  keywordWeight: 0.3,
})

function applyContext(context: KnowledgeSettingsContext) {
  if (context?.contractVersion !== 1 || context.kbCode !== props.kbCode || !/^[a-f0-9]{64}$/.test(context.revision)
    || !context.before || typeof context.before !== 'object' || typeof context.before.name !== 'string'
    || !REQUIRED_BEFORE_KEYS.every(key => Object.prototype.hasOwnProperty.call(context.before, key))) {
    throw new Error('设置响应不完整')
  }
  const kb = context.before
  lockedEmbeddingId.value = context.embeddingModelInstanceId ?? props.kb?.embeddingModelInstanceId ?? null
  lockedDimension.value = context.dimension ?? props.kb?.dimension ?? null
  const scope = (kb.scope || context.resource?.scope || 'WORKSPACE').toUpperCase()
  Object.assign(basicForm, {
    name: kb.name || '',
    code: props.kbCode,
    description: kb.description || '',
    scope,
    projectCode: scope === 'PROJECT' ? (kb.projectCode || context.resource?.projectCode || '') : '',
    rerankModelInstanceId: kb.rerankModelInstanceId || '',
  })
  Object.assign(form, {
    splitType: kb.splitType || 'FIXED',
    chunkSize: kb.chunkSize || 500,
    chunkOverlap: kb.chunkOverlap ?? 50,
    searchMode: kb.searchMode || 'hybrid',
    topK: kb.topK || 5,
    similarityThreshold: kb.similarityThreshold ?? 0.5,
    rerankEnabled: kb.rerankEnabled ?? false,
    vectorWeight: kb.vectorWeight ?? 0.7,
    keywordWeight: kb.keywordWeight ?? 0.3,
  })
  settingsRevision.value = context.revision
  hasLoadedContext.value = true
  contextError.value = ''
  loadedState = JSON.stringify([basicForm, form])
}

async function loadSettings() {
  const generation = ++loadGeneration
  loadingContext.value = true
  settingsRevision.value = ''
  try {
    const { data } = await getKnowledgeSettingsContext(props.kbCode)
    if (generation === loadGeneration) applyContext(data)
  } catch {
    if (generation === loadGeneration) contextError.value = '无法读取当前设置，请重新读取后再保存。'
  } finally {
    if (generation === loadGeneration) loadingContext.value = false
  }
}

async function reloadSettings() {
  if (loadedState && JSON.stringify([basicForm, form]) !== loadedState) {
    try { await ElMessageBox.confirm('重新读取会替换当前未保存的输入。请先复制需要保留的内容。', '重新读取设置', { confirmButtonText: '替换并重新读取', cancelButtonText: '保留输入', type: 'warning' }) }
    catch { return }
  }
  await loadSettings()
}

watch(() => props.kbCode, () => { hasLoadedContext.value = false; void loadSettings() }, { immediate: true })

async function handleSave() {
  if (!props.kb || saving.value || loadingContext.value || !settingsRevision.value) return
  basicForm.name = basicForm.name.trim()
  basicForm.projectCode = basicForm.projectCode.trim()
  basicValidationAttempted.value = true
  if (Object.values(basicErrors.value).some(Boolean) || Boolean(chunkOverlapError.value)) return
  const normalizedProjectCode = basicForm.scope === 'PROJECT' ? basicForm.projectCode : null
  const changes = isExternal.value ? {
    name: basicForm.name,
    description: basicForm.description,
    scope: basicForm.scope,
    projectCode: normalizedProjectCode,
    topK: form.topK,
    similarityThreshold: form.similarityThreshold,
  } : {
    name: basicForm.name,
    description: basicForm.description,
    scope: basicForm.scope,
    projectCode: normalizedProjectCode,
    rerankModelInstanceId: basicForm.rerankModelInstanceId || null,
    splitType: form.splitType,
    chunkSize: form.chunkSize,
    chunkOverlap: form.chunkOverlap,
    searchMode: form.searchMode,
    topK: form.topK,
    similarityThreshold: form.similarityThreshold,
    rerankEnabled: Boolean(basicForm.rerankModelInstanceId) && form.rerankEnabled,
    vectorWeight: form.vectorWeight,
    keywordWeight: form.keywordWeight,
  }
  saving.value = true
  try {
    const { data } = await saveKnowledgeSettings(props.kbCode, settingsRevision.value, changes)
    applyContext(data)
    ElMessage.success('设置已保存')
    emit('saved')
  } catch (error: any) {
    if (error?.response?.status === 409) {
      settingsRevision.value = ''
      contextError.value = '设置已被其他人或 AI 修改，当前输入已保留。请核对后重新读取设置。'
    } else if (error?.response?.status === 400 && error?.response?.data?.message) {
      contextError.value = String(error.response.data.message)
    } else {
      settingsRevision.value = ''
      contextError.value = '保存结果未确认，当前输入已保留。可重新读取设置核对实际结果。'
    }
  } finally {
    saving.value = false
  }
}
</script>

<style scoped lang="scss">
.knowledge-settings-tab {
  display: grid;
  gap: 14px;
  max-width: 1180px;
}

.field-hint,
.panel-hint {
  width: 100%;
  font-size: 12px;
  color: var(--text-muted);
}

.form-footer {
  display: flex;
  justify-content: flex-start;
}
</style>
