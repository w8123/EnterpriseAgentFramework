<template>
  <AppDrawer
    :model-value="modelValue"
    title="SDK 资源授权"
    description="为业务代码配置资源别名。管理台创建的普通 Agent 无需在此授权。"
    size="min(680px, 100vw)"
    destroy-on-close
    :before-close="beforeClose"
    :close-on-press-escape="!confirmation && !busy"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="resource-grants-drawer">
      <div class="grants-status-bar">
        <span>项目 <code>{{ projectCode }}</code></span>
        <template v-if="view">
          <el-tag v-if="view.hasDynamicOverride" type="success" effect="plain" size="small">已启用动态授权</el-tag>
          <el-tag v-else-if="view.hasYamlBaseline" type="info" effect="plain" size="small">当前使用 YAML 基线</el-tag>
          <el-tag v-else type="info" effect="plain" size="small">尚未配置别名</el-tag>
          <span v-if="!canWrite" role="status">只读</span>
          <span v-else-if="dirty" role="status">有未保存的更改</span>
        </template>
      </div>

      <LiquidGlassNotice v-if="loadError" type="error" source="backdrop" :title="loadError">
        <template #actions>
          <LiquidGlassButton size="small" @click="loadAll()">重新加载</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>
      <p v-else-if="loading" role="status">正在读取 SDK 资源授权…</p>

      <template v-else-if="view && draft">
        <div class="grants-guide">
          <p>代码定义的 Agent 和 Workflow 按别名绑定资源。开放直调后，持有项目凭据的服务可直接使用该资源。</p>
          <p v-if="canWrite">两种用途可分别授权。删除别名将同时撤销两项权限。</p>
          <p v-if="view.hasYamlBaseline">
            {{ view.hasDynamicOverride ? '动态授权已完整覆盖 YAML 基线，恢复基线将移除动态授权。' : '保存后，当前清单将完整覆盖服务器的 YAML 基线。' }}
          </p>
        </div>

        <LiquidGlassNotice v-if="catalogError" type="warning" source="backdrop" :title="catalogError"
          description="已保留原有绑定，可重试加载目录。">
          <template #actions>
            <LiquidGlassButton size="small" :loading="catalogLoading" :disabled="busy" @click="loadCatalogs()">重试</LiquidGlassButton>
          </template>
        </LiquidGlassNotice>

        <section v-for="section in sections" :key="section.kind" class="grants-section">
          <header class="grants-section__head">
            <h3>{{ section.title }}</h3>
            <LiquidGlassButton v-if="canWrite" size="small" :disabled="busy" @click="addResource(section.kind)">
              添加{{ section.label }}别名
            </LiquidGlassButton>
          </header>
          <p v-if="!section.rows.length">尚未授权{{ section.label }}别名。</p>
          <p v-else>{{ section.hint }}</p>

          <div v-for="(row, idx) in section.rows" :key="row.key" class="grants-row">
            <div class="grants-fields">
              <div class="grants-field">
                <label :for="'grants-alias-' + row.key">代码中的别名</label>
                <LiquidGlassInput
                  :id="'grants-alias-' + row.key" v-model="row.alias" :disabled="!editable"
                  :placeholder="section.example" :aria-label="section.label + '别名'" class="grants-row__alias"
                />
              </div>
              <div class="grants-field">
                <label :for="'grants-resource-' + row.key">{{ section.target }}</label>
                <LiquidGlassSelect
                  v-if="'instanceId' in row"
                  :id="'grants-resource-' + row.key" v-model="row.instanceId"
                  :disabled="!editable" :loading="catalogLoading" :title="row.instanceId"
                  filterable allow-create default-first-option fit-input-width
                  placeholder="选择或输入模型实例 ID" aria-label="模型实例" class="grants-row__target"
                >
                  <el-option v-for="item in selectableModels" :key="item.id" :value="item.id" :label="modelLabel(item)">
                    <span class="grants-option">{{ modelLabel(item) }}</span>
                  </el-option>
                </LiquidGlassSelect>
                <LiquidGlassSelect
                  v-else
                  :id="'grants-resource-' + row.key" v-model="row.baseId"
                  :disabled="!editable" :loading="catalogLoading" filterable fit-input-width
                  placeholder="选择本地知识库" aria-label="知识库" class="grants-row__target"
                  no-data-text="暂无可用本地知识库"
                >
                  <el-option v-for="kb in selectableKnowledgeBases" :key="kb.id" :value="kb.id" :label="knowledgeLabel(kb)">
                    <span class="grants-option">{{ knowledgeLabel(kb) }}</span>
                  </el-option>
                </LiquidGlassSelect>
              </div>
            </div>
            <div class="grants-usage" role="group" :aria-label="(row.alias || section.label) + '的用途'">
              <span>用途</span>
              <el-checkbox v-model="row.definitions" :disabled="!editable">{{ section.definitions }}</el-checkbox>
              <el-checkbox v-model="row.direct" :disabled="!editable">业务代码直调</el-checkbox>
              <LiquidGlassButton v-if="canWrite" link type="danger" :disabled="busy"
                :aria-label="'删除' + section.label + '别名'" @click="section.rows.splice(idx, 1)">
                删除
              </LiquidGlassButton>
            </div>
            <p v-if="!row.definitions && !row.direct" class="grants-warning" role="alert">至少选择一种用途，或删除该别名。</p>
            <p v-else-if="section.kind === 'models' && initialModelAlias === row.alias && !row.definitions" class="grants-warning" role="status">
              该别名仅允许业务代码直调。代码 Agent 使用此模型还需勾选「代码定义的 Agent / Workflow」。
            </p>
          </div>

          <div v-if="section.kind === 'knowledge' && (section.rows.length || draft.workspaceId)" class="grants-workspace-row">
            <label for="grants-workspace-id">共享工作区 ID（可选）</label>
            <LiquidGlassInput id="grants-workspace-id" v-model="draft.workspaceId" :disabled="!editable"
              placeholder="使用工作区共享库时填写，如 default" />
          </div>
        </section>

        <section class="grants-section">
          <header class="grants-section__head">
            <h3>只读托管执行器</h3>
            <LiquidGlassButton v-if="canWrite" size="small" :disabled="busy" @click="draft.executors.push(newAlias())">
              添加执行器别名
            </LiquidGlassButton>
          </header>
          <p>仅供代码定义的 Agent 在只读沙箱中分析数据，模式固定为 <code>ANALYZE_READONLY</code>。</p>
          <div v-for="(row, idx) in draft.executors" :key="row.key" class="grants-executor">
            <LiquidGlassInput v-model="row.alias" :disabled="!editable" placeholder="执行器别名，如 order-analysis"
              aria-label="执行器别名" class="grants-row__alias" />
            <LiquidGlassButton v-if="canWrite" link type="danger" :disabled="busy"
              aria-label="删除执行器别名" @click="draft.executors.splice(idx, 1)">
              删除
            </LiquidGlassButton>
          </div>
        </section>
        <p class="grants-footnote">密钥保存在平台。授权变更会记录到审计日志，保存后对后续调用生效。</p>
      </template>
    </div>

    <template #footer>
      <p v-if="saveError" role="alert" class="grants-error">{{ saveError }}</p>
      <div class="grants-footer">
        <LiquidGlassButton v-if="canWrite && view?.hasDynamicOverride" type="danger" plain
          :loading="resetting" :disabled="!editable" @click="confirmation = 'reset'">
          {{ resetLabel }}
        </LiquidGlassButton>
        <div class="grants-footer__right">
          <LiquidGlassButton :disabled="busy" @click="beforeClose(close)">{{ canWrite ? '取消' : '关闭' }}</LiquidGlassButton>
          <LiquidGlassButton v-if="canWrite" type="primary" :loading="saving" :disabled="!editable" @click="handleSave">
            保存授权
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDrawer>

  <AppDialog :model-value="!!confirmation" :title="confirmation === 'reset' ? resetLabel + '？' : '放弃未保存的更改？'"
    width="420px" @update:model-value="confirmation = null">
    <p v-if="confirmation === 'reset'" class="grants-confirm">
      将移除项目 {{ projectCode }} 的全部动态授权并丢弃未保存的更改。
      {{ view?.hasYamlBaseline ? 'YAML 基线中的授权会重新生效。' : '后续 SDK 调用将无法使用这些别名。' }}
    </p>
    <p v-else>关闭后，本次修改的授权范围和别名将丢失。</p>
    <template #footer>
      <LiquidGlassButton @click="confirmation = null">继续编辑</LiquidGlassButton>
      <LiquidGlassButton v-if="confirmation === 'reset'" type="danger" @click="handleReset">确认{{ resetLabel }}</LiquidGlassButton>
      <LiquidGlassButton v-else type="danger" @click="close">放弃更改</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import {
  LiquidGlassButton,
  LiquidGlassInput,
  LiquidGlassNotice,
  LiquidGlassSelect,
} from '@/components/common/liquid-glass'
import {
  deleteProjectResourceGrants,
  getProjectResourceGrants,
  saveProjectResourceGrants,
  type ProjectResourceGrantView,
} from '@/api/projectResourceGrants'
import { platformSessionId } from '@/auth/platformSession'
import { getModelInstances } from '@/api/model'
import { getKnowledgeList } from '@/api/knowledge'
import type { ModelInstance } from '@/types/model'
import type { KnowledgeBase } from '@/types/knowledge'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import { buildGrantRequest, grantDraft, isGrantView, newAlias, type GrantDraft } from './projectResourceGrantDraft'

const props = defineProps<{
  modelValue: boolean
  projectId?: number | null
  projectCode: string
  canWrite: boolean
  initialModelAlias?: string
  initialUsage?: 'definitions' | 'direct'
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: []
}>()

const loading = ref(false)
const saving = ref(false)
const resetting = ref(false)
const catalogLoading = ref(false)
const loadError = ref('')
const saveError = ref('')
const catalogError = ref('')
const view = ref<ProjectResourceGrantView>()
const draft = ref<GrantDraft>()
const snapshot = ref('')
const confirmation = ref<'discard' | 'reset' | null>(null)
const selectableModels = ref<ModelInstance[]>([])
const selectableKnowledgeBases = ref<KnowledgeBase[]>([])
let generation = 0

const busy = computed(() => saving.value || resetting.value)
const editable = computed(() => props.modelValue && props.canWrite && !!draft.value && !busy.value)
const dirty = computed(() => !!draft.value && JSON.stringify(draft.value) !== snapshot.value)
const resetLabel = computed(() => view.value?.hasYamlBaseline ? '恢复 YAML 基线' : '清空动态授权')
const sections = computed(() => draft.value ? [
  {
    kind: 'models' as const, rows: draft.value.models, title: '模型', label: '模型', target: '模型实例',
    example: '如 order-summary', definitions: '代码定义的 Agent / Workflow',
    hint: '选择本项目或全局的已启用模型。代码 Agent 的主模型请选择对话模型。',
  },
  {
    kind: 'knowledge' as const, rows: draft.value.knowledge, title: '本地知识库', label: '知识库', target: '本地知识库',
    example: '如 return-policy', definitions: '代码定义的 Workflow',
    hint: '仅支持已启用的本地知识库。使用工作区共享库时，请填写一致的工作区 ID。',
  },
] : [])

function modelLabel(item: ModelInstance) {
  return [item.name, item.modelType, item.id].join(' · ')
}

function knowledgeLabel(kb: KnowledgeBase) {
  return [kb.name, '#' + kb.id, kb.code, kb.scope === 'WORKSPACE' && kb.workspaceId].filter(Boolean).join(' · ')
}

function addResource(kind: 'models' | 'knowledge', alias = '') {
  if (!editable.value || !draft.value) return
  const direct = props.initialUsage === 'direct' && !props.initialModelAlias
  const row = { ...newAlias(alias), definitions: !direct, direct }
  if (kind === 'models') draft.value.models.push({ ...row, instanceId: '' })
  else draft.value.knowledge.push({ ...row, baseId: null })
}

async function loadCatalogs() {
  const seq = generation
  catalogLoading.value = true
  const [models, bases] = await Promise.allSettled([getModelInstances(), getKnowledgeList()])
  if (seq !== generation) return
  selectableModels.value = models.status === 'fulfilled'
    ? normalizeActiveModelInstances(models.value.data).filter(item => !!item.modelType &&
      (!item.projectCode || item.projectCode === props.projectCode))
    : []
  selectableKnowledgeBases.value = bases.status === 'fulfilled' && Array.isArray(bases.value.data)
    ? bases.value.data.filter(kb => kb?.id > 0 && kb.status === 1 && kb.sourceType === 'LOCAL'
      && (kb.scope === 'SHARED' || (kb.scope === 'PROJECT' && kb.projectCode === props.projectCode)
        || (kb.scope === 'WORKSPACE' && !kb.projectCode)))
    : []
  const missing = [models.status === 'rejected' && '模型', bases.status === 'rejected' && '知识库'].filter(Boolean)
  catalogError.value = missing.length ? '未能读取' + missing.join('和') + '目录' : ''
  catalogLoading.value = false
}

async function loadAll(prefill = true) {
  const seq = ++generation
  confirmation.value = null
  view.value = undefined
  draft.value = undefined
  saving.value = resetting.value = loading.value = false
  loadError.value = saveError.value = catalogError.value = ''
  selectableModels.value = []
  selectableKnowledgeBases.value = []
  if (!props.modelValue) return
  if (!props.projectCode) {
    loadError.value = '缺少项目编码，请重新打开项目。'
    return
  }
  loading.value = true
  void loadCatalogs()
  try {
    const { data } = await getProjectResourceGrants(props.projectCode)
    if (seq !== generation) return
    if (!isGrantView(data, props.projectCode, props.projectId)) {
      loadError.value = '无法核对当前项目的授权清单或用途，请检查服务版本并重新加载。'
      return
    }
    view.value = data
    draft.value = grantDraft(data)
    snapshot.value = JSON.stringify(draft.value)
    if (!prefill || !props.canWrite) return
    if (props.initialModelAlias && !draft.value.models.some(row => row.alias === props.initialModelAlias)) {
      addResource('models', props.initialModelAlias)
    }
  } catch (err: any) {
    if (seq !== generation) return
    loadError.value = err?.response?.status === 403
      ? '没有查看此项目 SDK 资源授权的权限。'
      : '暂时无法读取当前项目的 SDK 资源授权，请稍后重试。'
  } finally {
    if (seq === generation) loading.value = false
  }
}

function beforeClose(done: () => void) {
  if (busy.value || confirmation.value) return
  if (dirty.value) confirmation.value = 'discard'
  else done()
}

function close() {
  confirmation.value = null
  emit('update:modelValue', false)
}

async function handleSave() {
  if (!editable.value || !draft.value || confirmation.value) return
  const seq = generation
  saveError.value = ''
  try {
    const request = buildGrantRequest(draft.value, props.projectId, selectableKnowledgeBases.value)
    saving.value = true
    const { data } = await saveProjectResourceGrants(props.projectCode, request)
    if (seq !== generation) return
    if (!isGrantView(data, props.projectCode, props.projectId) || !data.hasDynamicOverride) {
      saveError.value = '无法核对保存结果，请重新打开抽屉确认当前授权。'
      return
    }
    ElMessage.success('SDK 资源授权已保存')
    emit('saved')
    close()
  } catch (err: any) {
    if (seq === generation) saveError.value = err?.response?.data?.message || err?.message || '保存 SDK 资源授权失败，请核对输入后重试。'
  } finally {
    if (seq === generation) saving.value = false
  }
}

async function handleReset() {
  if (!editable.value || !view.value?.hasDynamicOverride || confirmation.value !== 'reset') return
  const seq = generation
  confirmation.value = null
  saveError.value = ''
  resetting.value = true
  try {
    const { data } = await deleteProjectResourceGrants(props.projectCode)
    if (seq !== generation) return
    if (data?.projectCode !== props.projectCode) {
      saveError.value = '无法核对重置结果，请重新打开抽屉确认当前授权。'
      return
    }
    ElMessage.success(data.hasYamlBaseline ? '已恢复 YAML 基线' : '已清空动态授权')
    emit('saved')
    await loadAll(false)
  } catch (err: any) {
    if (seq === generation) saveError.value = err?.response?.data?.message || err?.message || '重置 SDK 资源授权失败。'
  } finally {
    if (seq === generation) resetting.value = false
  }
}

watch(
  () => [props.modelValue, props.projectCode, props.projectId, props.canWrite, platformSessionId.value,
    props.initialModelAlias, props.initialUsage] as const,
  () => void loadAll(),
  { immediate: true },
)
onBeforeUnmount(() => { generation++ })
</script>

<style scoped lang="scss">
.resource-grants-drawer {
  container-type: inline-size;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--space-4, 16px);
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;

  p, h3 { margin: 0; }
  h3 { color: var(--text-primary); font-size: 15px; }
  code { font-family: var(--font-mono, monospace); }
}

.grants-status-bar,
.grants-section__head,
.grants-usage,
.grants-footer,
.grants-footer__right {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  min-width: 0;
}

.grants-section__head,
.grants-footer {
  justify-content: space-between;
}

.grants-status-bar code {
  color: var(--text-primary);
  font-weight: 600;
}

.grants-guide,
.grants-section,
.grants-row,
.grants-field {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 6px;
}

.grants-section {
  padding-top: var(--space-4, 16px);
  border-top: 1px solid var(--border-divider);
  gap: 10px;
}

.grants-row {
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
}

.grants-fields,
.grants-workspace-row,
.grants-executor {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
  align-items: center;
  gap: 10px;
}

.grants-field,
.grants-workspace-row,
.grants-row__alias,
.grants-row__target {
  min-width: 0;
}

.grants-option {
  min-width: 0;
  white-space: normal;
  overflow-wrap: anywhere;
}

.grants-usage {
  gap: 4px 16px;
  :deep(.el-checkbox) {
    margin: 0;
    min-width: 0;
    max-width: 100%;
    height: auto;
    min-height: 30px;
    white-space: normal;
  }
  :deep(.el-checkbox__label) {
    font-size: 13px;
    line-height: 1.5;
  }
  .liquid-glass-button { margin-left: auto; }
}

.grants-executor { grid-template-columns: minmax(0, 1fr) auto; }
.grants-footnote { font-size: 12px; }
.grants-warning { color: var(--status-danger); }

.grants-error,
.grants-confirm {
  min-width: 0;
  overflow-wrap: anywhere;
  text-align: left;
}

.grants-error {
  width: 100%;
  margin: 0;
  max-height: 20dvh;
  overflow-y: auto;
  font-size: 13px;
  color: var(--status-danger);
}

.grants-footer { width: 100%; }
.grants-footer__right { margin-left: auto; }

@container (max-width: 490px) {
  .grants-fields,
  .grants-workspace-row { grid-template-columns: minmax(0, 1fr); }
  .grants-usage {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    column-gap: 8px;
    .el-checkbox { grid-column: 1 / -1; }
    .liquid-glass-button { grid-area: 1 / 2; }
  }
}
</style>
