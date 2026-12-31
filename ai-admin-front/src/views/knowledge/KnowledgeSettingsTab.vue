<template>
  <div class="knowledge-settings-tab">
    <el-alert v-if="contextError" :title="contextError" type="warning" :closable="false" show-icon>
      <LiquidGlassButton source="wallpaper" :loading="loadingContext" @click="reloadSettings">重新读取设置</LiquidGlassButton>
    </el-alert>
    <div class="settings-bar">
      <div class="status" role="status">
        <strong :class="{ edited: dirty }">{{ statusText }}</strong>
        <span v-if="impact">{{ impact }}</span>
      </div>
      <div v-if="canWriteKnowledge" class="buttons">
        <LiquidGlassButton v-if="dirty" :disabled="saving || loadingContext" @click="resetForm">撤销修改</LiquidGlassButton>
        <LiquidGlassButton v-if="!isExternal" :disabled="!settingsRevision || saving || !validTrial"
          :title="validTrial ? '试用检索参数，不修改库设置' : '更换重排模型后，请先保存再验证'"
          @click="emit('trial', { ...form })">试用检索参数</LiquidGlassButton>
        <LiquidGlassButton source="wallpaper" type="primary" :loading="saving || loadingContext" :disabled="!settingsRevision" @click="handleSave">保存设置</LiquidGlassButton>
      </div>
    </div>
    <el-form label-position="top" class="settings-grid" :disabled="readOnly">
      <WorkbenchPanel class="glass-workspace-adaptive" title="基础信息与访问范围" density="compact">
        <el-form-item label="名称" required :error="basicErrors.name">
          <el-input v-model="basicForm.name" placeholder="请输入知识库名称" />
        </el-form-item>
        <el-form-item label="可见范围">
          <el-select v-model="basicForm.scope" :disabled="basicForm.scope === 'RESOURCE'" style="width: 100%" @change="handleScopeChange">
            <el-option v-if="basicForm.scope === 'RESOURCE'" label="独立授权" value="RESOURCE" />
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
        <div class="identity">
          <span>库编码</span><code>{{ kbCode }}</code>
          <template v-if="!isExternal">
            <span>向量模型 · 创建后锁定</span>
            <strong>{{ lockedEmbeddingDisplay }}</strong>
          </template>
        </div>
      </WorkbenchPanel>
      <div class="rules">
        <WorkbenchPanel class="glass-workspace-adaptive" :title="isExternal ? '远端检索' : '检索规则'" density="compact">
          <div class="fields">
            <el-form-item v-if="!isExternal" label="检索方式">
              <el-segmented v-model="form.searchMode" :options="searchModeOptions" />
            </el-form-item>
            <el-form-item label="最多返回">
              <el-input-number v-model="form.topK" :min="1" :max="20" controls-position="right" />
            </el-form-item>
            <el-form-item :label="(isExternal ? '传给远端的下限' : '召回下限') + '　' + (form.similarityThreshold ?? 0)">
              <el-slider v-model="form.similarityThreshold" :min="0" :max="1" :step="0.01" />
            </el-form-item>
            <el-form-item v-if="!isExternal && form.searchMode === 'hybrid'" :label="'语义 ' + percent + '%　关键词 ' + (100-percent) + '%'">
              <el-slider v-model="percent" :min="0" :max="100" :step="1" />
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
            <el-form-item v-if="!isExternal" label="模型重排">
              <el-switch v-model="form.rerankEnabled" :disabled="!basicForm.rerankModelInstanceId" />
              <span v-if="!basicForm.rerankModelInstanceId" class="field-hint">需先选择重排模型</span>
            </el-form-item>
          </div>
          <div v-if="isExternal" class="panel-hint">检索与分数由外部系统决定。ima 仅按返回顺序给分。</div>
          <div v-else class="panel-hint">保存后用于新的检索请求。Workflow 单独设置的参数优先。下限分别用于语义和关键词召回，最终排序分可能更低。</div>
        </WorkbenchPanel>
        <WorkbenchPanel v-if="!isExternal" class="glass-workspace-adaptive" title="入库规则" density="compact">
          <div class="fields split">
            <el-form-item label="切分方式">
              <el-select v-model="form.splitType" style="width: 100%">
                <el-option label="固定长度" value="FIXED" />
                <el-option label="按段落" value="PARAGRAPH" />
                <el-option label="按句子边界" value="SEMANTIC" />
              </el-select>
            </el-form-item>
            <el-form-item label="段落长度（字）">
              <el-input-number v-model="form.chunkSize" :min="100" :max="4000" :step="100" style="width: 100%" />
            </el-form-item>
            <el-form-item label="前后重叠（字）" :error="chunkOverlapError">
              <el-input-number v-model="form.chunkOverlap" :min="0" :max="1000" :step="10" style="width: 100%" />
            </el-form-item>
          </div>
          <div class="panel-hint">仅影响后续入库和重解析。现有文件保持原状，重解析后需核对差异再替换。</div>
        </WorkbenchPanel>
      </div>
    </el-form>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import WorkbenchPanel from '@/components/common/WorkbenchPanel.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { getKnowledgeSettingsContext, saveKnowledgeSettings } from '@/api/knowledge'
import type { KnowledgeSettingsContext } from '@/api/knowledge'
import { getScanProjects } from '@/api/scanProject'
import { useKnowledgeModels } from '@/views/knowledge/useKnowledgeModels'
import type { KbConfig, KnowledgeBase } from '@/types/knowledge'
import type { ScanProject } from '@/types/scanProject'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_KNOWLEDGE_WRITE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const canWriteKnowledge = computed(() => props.kb?.scope === 'RESOURCE'
  ? !!props.kb.resourceActions?.includes('WRITE') : can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))

const props = defineProps<{
  kbCode: string
  kb: KnowledgeBase | null
  impact?: string
  modelName: (id?: string | null) => string
}>()

const emit = defineEmits<{
  saved: []
  trial: [config: KbConfig]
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
onBeforeUnmount(() => { loadGeneration++ })
const loadedState = ref('')
const basicValidationAttempted = ref(false)
const basicForm = reactive({
  name: '',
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
  if (basicForm.scope === 'RESOURCE') return '独立知识库按人员、团队和应用授权。重排模型仅列出当前账号获准使用的模型。'
  if (basicForm.scope === 'PROJECT') {
    return '仅对所选项目可见，且支持同一项目的 Workflow 知识写入节点写入内容。'
  }
  if (basicForm.scope === 'SHARED') {
    return '全局共享知识库，需平台全局权限管理，各项目与工作区的工作流均可检索。'
  }
  return '工作区内共享检索。Workflow 写入需要指定项目。'
})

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

const { models: rerankModels, loading: modelLoading, failed: modelLoadError, load: fetchRerankModels } =
  useKnowledgeModels('RERANKER', () => hasLoadedContext.value && canWriteKnowledge.value && !isExternal.value
    ? basicForm.scope : undefined)

onMounted(() => {
  if (props.kb?.scope !== 'RESOURCE') void fetchProjects()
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

const dirty = computed(() => !!loadedState.value && JSON.stringify([basicForm, form]) !== loadedState.value)
const readOnly = computed(() => !canWriteKnowledge.value || !props.kb || saving.value || loadingContext.value || !hasLoadedContext.value)
const validTrial = computed(() => !!form.topK && (!form.rerankEnabled ||
  (!!basicForm.rerankModelInstanceId && basicForm.rerankModelInstanceId === props.kb?.rerankModelInstanceId)))
const percent = computed({
  get: () => {
    const weight = form.vectorWeight ?? 0.7
    return Math.round(weight / (weight + (form.keywordWeight ?? 0.3) || 1) * 100)
  },
  set: value => { form.vectorWeight = value / 100; form.keywordWeight = (100 - value) / 100 },
})
const statusText = computed(() => loadingContext.value ? '读取中' : !canWriteKnowledge.value ? '只读'
  : saving.value ? '正在保存' : dirty.value ? '有未保存的修改' : settingsRevision.value ? '当前生效设置' : '设置待核对')
function resetForm() {
  if (!loadedState.value) return
  const [base, rules] = JSON.parse(loadedState.value)
  Object.assign(basicForm, base)
  Object.assign(form, rules)
  basicValidationAttempted.value = false
  if (settingsRevision.value) contextError.value = ''
}
defineExpose({ dirty })
watch(() => basicForm.rerankModelInstanceId, id => { if (!id) form.rerankEnabled = false })

function applyContext(context: KnowledgeSettingsContext) {
  if (context?.contractVersion !== 1 || context.kbCode !== props.kbCode || !/^[a-f0-9]{64}$/.test(context.revision)
    || !context.before || typeof context.before !== 'object' || typeof context.before.name !== 'string'
    || !REQUIRED_BEFORE_KEYS.every(key => Object.prototype.hasOwnProperty.call(context.before, key))) {
    throw new Error('设置响应不完整')
  }
  const kb = context.before
  const { scope } = kb
  const { resource } = context
  const base = props.kb
  if (!base || context.knowledgeBaseId !== base.id || !Number.isSafeInteger(base.id) || base.id <= 0
    || !scope || !['RESOURCE', 'PROJECT', 'WORKSPACE', 'SHARED'].includes(scope) || resource?.scope !== scope
    || !resource.workspaceId?.trim() || resource.workspaceId !== base.workspaceId
    || (scope === 'RESOURCE') !== (base.scope === 'RESOURCE')
    || (scope === 'RESOURCE' && resource.id !== base.id)
    || (scope === 'PROJECT' && (!kb.projectCode?.trim() || kb.projectCode !== resource.projectCode))) {
    throw new Error('设置与当前知识库不一致')
  }
  lockedEmbeddingId.value = context.embeddingModelInstanceId ?? props.kb?.embeddingModelInstanceId ?? null
  lockedDimension.value = context.dimension ?? props.kb?.dimension ?? null
  Object.assign(basicForm, {
    name: kb.name || '',
    description: kb.description || '',
    scope,
    projectCode: scope === 'PROJECT' ? kb.projectCode : '',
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
  loadedState.value = JSON.stringify([basicForm, form])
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
  if (dirty.value) {
    try { await ElMessageBox.confirm('重新读取会替换当前未保存的输入。请先复制需要保留的内容。', '重新读取设置', { confirmButtonText: '替换并重新读取', cancelButtonText: '保留输入', type: 'warning' }) }
    catch { return }
  }
  await loadSettings()
}

watch(() => props.kbCode, () => { hasLoadedContext.value = false; void loadSettings() }, { immediate: true })

async function handleSave() {
  if (readOnly.value || !props.kb || !settingsRevision.value) return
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
  if (!form.topK || (!isExternal.value && (!form.chunkSize || form.chunkOverlap == null))) {
    contextError.value = '请填写完整的入库与检索参数。'
    return
  }
  const id = loadGeneration
  const original = JSON.parse(loadedState.value)[0]
  const snapshot = JSON.stringify([basicForm, form])
  if (original.scope !== basicForm.scope || original.projectCode !== basicForm.projectCode) {
    try {
      await ElMessageBox.confirm((props.impact || '引用情况待核实') + '。缩小范围可能使现有调用失效，扩大范围会让更多项目可以检索。', '确认变更可见范围', {
        confirmButtonText: '变更并保存', cancelButtonText: '返回核对', type: 'warning',
      })
    } catch { return }
    if (id !== loadGeneration || readOnly.value || snapshot !== JSON.stringify([basicForm, form])) return
  }
  saving.value = true
  try {
    const { data } = await saveKnowledgeSettings(props.kbCode, settingsRevision.value, changes)
    if (id !== loadGeneration) return
    applyContext(data)
    ElMessage.success('设置已保存')
    emit('saved')
  } catch (error: any) {
    if (id !== loadGeneration) return
    const status = error?.response?.status
    const detail = error?.response?.data?.message || error?.response?.data?.detail
    if ((status === 409 || status === 503) && typeof detail === 'string' && /已发布|工作流|引用/.test(detail)) {
      contextError.value = detail + '。当前输入已保留。'
    } else if (status === 409) {
      settingsRevision.value = ''
      contextError.value = '设置已被其他人或 AI 修改，当前输入已保留。请核对后重新读取设置。'
    } else if (status === 400 && detail) {
      contextError.value = String(detail)
    } else {
      settingsRevision.value = ''
      contextError.value = '保存结果未确认，当前输入已保留。可重新读取设置核对实际结果。'
    }
  } finally {
    if (id === loadGeneration) saving.value = false
  }
}
</script>

<style scoped lang="scss">
.knowledge-settings-tab, .rules { display: grid; gap: 14px; min-width: 0; }
.settings-bar, .status, .buttons { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; }
.settings-bar { justify-content: space-between; }
.status { font-size: 13px; color: var(--text-secondary); }
.edited { color: var(--status-warning); }
.settings-grid { display: grid; grid-template-columns: minmax(280px, 36%) minmax(0, 1fr); gap: 16px; align-items: start; }
.fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 24px; }
.split { grid-template-columns: repeat(auto-fit, minmax(min(140px, 100%), 1fr)); }
.settings-grid :deep(.el-form-item) { min-width: 0; margin-bottom: 16px; }
.settings-grid :deep(.el-form-item__label) { font-size: 13px; margin-bottom: 5px; }
.settings-grid :deep(.el-input-number) { width: 100%; }
.settings-grid :deep(.el-slider) { margin-inline: 6px; }
.field-hint, .panel-hint, .identity span { color: var(--text-secondary); font-size: 12px; line-height: 1.65; }
.field-hint { margin-top: 4px; margin-left: 4px; }
.panel-hint, .identity { border-top: 1px solid var(--border-subtle); padding-top: 12px; }
.identity { display: grid; gap: 4px; font-size: 13px; color: var(--text-primary); overflow-wrap: anywhere; }
.identity code { margin-bottom: 8px; user-select: all; }
.identity strong { font-weight: 500; }
@media (max-width: 1040px) { .settings-grid { grid-template-columns: minmax(0, 1fr); } }
@media (max-width: 650px) { .fields { grid-template-columns: minmax(0, 1fr); } }
</style>
