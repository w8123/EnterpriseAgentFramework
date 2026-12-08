<template>
  <AppDrawer
    :model-value="modelValue"
    title="项目资源别名授权"
    description="控制业务代码（ReachAiClient / ReachAiResources）与代码定义的 Agent、Workflow 可使用的模型实例、本地知识库和只读执行器别名；密钥始终保存在平台侧。"
    size="640px"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="resource-grants-drawer">
      <div class="grants-status-bar">
        <span class="grants-project-chip">项目 <code>{{ projectCode }}</code></span>
        <el-tag v-if="hasDynamicOverride" type="success" effect="plain" size="small">已启用动态授权</el-tag>
        <el-tag v-else-if="hasYamlBaseline" type="info" effect="plain" size="small">当前使用 YAML 基线</el-tag>
        <el-tag v-else type="warning" effect="plain" size="small">尚未配置别名</el-tag>
      </div>

      <LiquidGlassNotice
        v-if="loadError"
        type="error"
        source="backdrop"
        :title="loadError"
      >
        <template #actions>
          <LiquidGlassButton size="small" :loading="loading" @click="loadAll">重新加载</LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <LiquidGlassNotice
        v-else-if="hasYamlBaseline && hasDynamicOverride"
        type="info"
        source="backdrop"
        title="当前由动态授权接管生效"
        description="保存后的别名清单会完整覆盖服务器 YAML 基线；删除任意别名可立即撤权，点击下方「恢复 YAML 基线」可撤销动态配置。"
      />

      <LiquidGlassNotice
        v-if="saveError"
        type="error"
        source="backdrop"
        :title="saveError"
      />

      <p v-if="loading" class="grants-loading" role="status">正在读取项目资源授权与可用资源目录…</p>

      <template v-else-if="!loadError">
        <section class="grants-section">
          <header class="grants-section__head">
            <div>
              <h3>模型别名授权</h3>
              <p>别名须小写字母开头（仅限字母、数字、<code>-</code>、<code>_</code>），绑定到启用的本项目或全局对话模型实例。</p>
            </div>
            <LiquidGlassButton v-if="canWrite" size="small" @click="addModelRow()">添加模型别名</LiquidGlassButton>
          </header>
          <p v-if="!modelRows.length" class="grants-empty">尚未授权模型别名。</p>
          <div v-else class="grants-rows">
            <div v-for="(row, idx) in modelRows" :key="row.key" class="grants-row">
              <LiquidGlassInput
                v-model="row.alias"
                :disabled="!canWrite"
                placeholder="别名，如 customer-service"
                aria-label="模型别名"
                class="grants-row__alias"
              />
              <LiquidGlassSelect
                v-model="row.target"
                :disabled="!canWrite"
                filterable
                allow-create
                default-first-option
                placeholder="选择或输入模型实例 ID"
                aria-label="模型实例"
                class="grants-row__target"
              >
                <el-option
                  v-for="item in selectableModels"
                  :key="item.id"
                  :value="item.id"
                  :label="`${item.name} (${item.modelName || item.id})`"
                />
              </LiquidGlassSelect>
              <LiquidGlassButton
                v-if="canWrite"
                size="small"
                type="danger"
                plain
                aria-label="删除模型别名"
                @click="modelRows.splice(idx, 1)"
              >
                删除
              </LiquidGlassButton>
            </div>
          </div>
        </section>

        <section class="grants-section">
          <header class="grants-section__head">
            <div>
              <h3>本地知识库别名授权</h3>
              <p>仅支持已启用且访问模式为 <code>ALL_CALLERS</code> 的本地知识库；读取工作区共享库时需填写一致的工作区 ID。</p>
            </div>
            <LiquidGlassButton v-if="canWrite" size="small" @click="addKnowledgeRow()">添加知识库别名</LiquidGlassButton>
          </header>
          <div class="grants-workspace-row">
            <label for="grants-workspace-id">共享工作区 ID（可选）</label>
            <LiquidGlassInput
              id="grants-workspace-id"
              v-model="workspaceId"
              :disabled="!canWrite"
              placeholder="仅访问工作区共享知识库时填写，例如 default"
            />
          </div>
          <p v-if="!knowledgeRows.length" class="grants-empty">尚未授权知识库别名。</p>
          <div v-else class="grants-rows">
            <div v-for="(row, idx) in knowledgeRows" :key="row.key" class="grants-row">
              <LiquidGlassInput
                v-model="row.alias"
                :disabled="!canWrite"
                placeholder="别名，如 return-policy"
                aria-label="知识库别名"
                class="grants-row__alias"
              />
              <LiquidGlassSelect
                v-model="row.baseId"
                :disabled="!canWrite"
                filterable
                placeholder="选择本地知识库"
                aria-label="知识库"
                class="grants-row__target"
              >
                <el-option
                  v-for="kb in selectableKnowledgeBases"
                  :key="kb.id"
                  :value="kb.id"
                  :label="`${kb.name} (#${kb.id} · ${kb.code})`"
                />
              </LiquidGlassSelect>
              <LiquidGlassButton
                v-if="canWrite"
                size="small"
                type="danger"
                plain
                aria-label="删除知识库别名"
                @click="knowledgeRows.splice(idx, 1)"
              >
                删除
              </LiquidGlassButton>
            </div>
          </div>
        </section>

        <section class="grants-section">
          <header class="grants-section__head">
            <div>
              <h3>只读托管执行器别名（可选）</h3>
              <p>供代码定义的 Agent 绑定受控只读分析沙箱（模式固定为 <code>ANALYZE_READONLY</code>）。</p>
            </div>
            <LiquidGlassButton v-if="canWrite" size="small" @click="addExecutorRow()">添加执行器别名</LiquidGlassButton>
          </header>
          <p v-if="!executorRows.length" class="grants-empty">尚未授权只读托管执行器别名。</p>
          <div v-else class="grants-rows">
            <div v-for="(row, idx) in executorRows" :key="row.key" class="grants-row">
              <LiquidGlassInput
                v-model="row.alias"
                :disabled="!canWrite"
                placeholder="别名，如 order-analysis"
                aria-label="执行器别名"
                class="grants-row__alias"
              />
              <span class="grants-executor-mode">ANALYZE_READONLY</span>
              <LiquidGlassButton
                v-if="canWrite"
                size="small"
                type="danger"
                plain
                aria-label="删除执行器别名"
                @click="executorRows.splice(idx, 1)"
              >
                删除
              </LiquidGlassButton>
            </div>
          </div>
        </section>
      </template>
    </div>

    <template #footer>
      <div class="grants-footer">
        <LiquidGlassButton
          v-if="canWrite && hasDynamicOverride"
          type="danger"
          plain
          :loading="resetting"
          :disabled="saving || loading"
          @click="handleReset"
        >
          {{ hasYamlBaseline ? '恢复 YAML 基线' : '清空动态授权' }}
        </LiquidGlassButton>
        <div class="grants-footer__right">
          <LiquidGlassButton @click="emit('update:modelValue', false)">取消</LiquidGlassButton>
          <LiquidGlassButton
            v-if="canWrite"
            type="primary"
            :loading="saving"
            :disabled="loading || resetting || Boolean(loadError)"
            @click="handleSave"
          >
            保存授权
          </LiquidGlassButton>
        </div>
      </div>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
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
} from '@/api/projectResourceGrants'
import { getModelInstances } from '@/api/model'
import { getKnowledgeList } from '@/api/knowledge'
import type { ModelInstance } from '@/types/model'
import type { KnowledgeBase } from '@/types/knowledge'

interface ModelRow {
  key: number
  alias: string
  target: string
}

interface KnowledgeRow {
  key: number
  alias: string
  baseId: number | null
}

interface ExecutorRow {
  key: number
  alias: string
}

const ALIAS_RE = /^[a-z][a-z0-9_-]{0,63}$/
const EXECUTOR_ALIAS_RE = /^[a-z0-9][a-z0-9_-]{0,95}$/

const props = defineProps<{
  modelValue: boolean
  projectId?: number | null
  projectCode: string
  canWrite: boolean
  initialModelAlias?: string
  initialExecutorAlias?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: []
}>()

const loading = ref(false)
const saving = ref(false)
const resetting = ref(false)
const loadError = ref('')
const saveError = ref('')
const hasYamlBaseline = ref(false)
const hasDynamicOverride = ref(false)
const workspaceId = ref('')
const modelRows = ref<ModelRow[]>([])
const knowledgeRows = ref<KnowledgeRow[]>([])
const executorRows = ref<ExecutorRow[]>([])
const modelCatalog = ref<ModelInstance[]>([])
const knowledgeCatalog = ref<KnowledgeBase[]>([])
let rowKey = 1
let loadSeq = 0

const selectableModels = computed(() => modelCatalog.value.filter((item) => {
  if (item.modelType && item.modelType !== 'LLM') return false
  if (item.status && item.status !== 'ACTIVE') return false
  const owner = (item.projectCode || '').trim()
  return !owner || owner === props.projectCode
}))

const selectableKnowledgeBases = computed(() => knowledgeCatalog.value.filter((kb) => {
  if (kb.status !== undefined && kb.status !== 1) return false
  if (kb.sourceType && kb.sourceType !== 'LOCAL') return false
  if (kb.accessMode && kb.accessMode !== 'ALL_CALLERS') return false
  return typeof kb.id === 'number' && kb.id > 0
}))

function addModelRow(alias = '', target = '') {
  modelRows.value.push({ key: rowKey++, alias, target })
}

function addKnowledgeRow(alias = '', baseId: number | null = null) {
  knowledgeRows.value.push({ key: rowKey++, alias, baseId })
}

function addExecutorRow(alias = '') {
  executorRows.value.push({ key: rowKey++, alias })
}

async function loadAll() {
  const seq = ++loadSeq
  loadError.value = ''
  saveError.value = ''
  if (!props.projectCode) return
  loading.value = true
  try {
    const [grantsRes, modelsRes, kbRes] = await Promise.allSettled([
      getProjectResourceGrants(props.projectCode),
      getModelInstances({ modelType: 'LLM', projectCode: props.projectCode }),
      getKnowledgeList(),
    ])
    if (seq !== loadSeq) return
    if (grantsRes.status !== 'fulfilled') {
      loadError.value = '暂时无法读取当前项目的资源别名授权，请稍后重试。'
      return
    }
    const view = grantsRes.value.data
    hasYamlBaseline.value = Boolean(view?.hasYamlBaseline)
    hasDynamicOverride.value = Boolean(view?.hasDynamicOverride)
    workspaceId.value = view?.workspaceId || ''
    modelRows.value = Object.entries(view?.models || {}).map(([alias, target]) => ({
      key: rowKey++,
      alias,
      target: String(target || ''),
    }))
    knowledgeRows.value = Object.entries(view?.knowledge || {}).map(([alias, id]) => ({
      key: rowKey++,
      alias,
      baseId: Number(id) > 0 ? Number(id) : null,
    }))
    executorRows.value = Object.entries(view?.executors || {}).map(([alias]) => ({
      key: rowKey++,
      alias,
    }))
    if (props.initialModelAlias && !modelRows.value.some((r) => r.alias === props.initialModelAlias)) {
      addModelRow(props.initialModelAlias, '')
    }
    if (props.initialExecutorAlias && !executorRows.value.some((r) => r.alias === props.initialExecutorAlias)) {
      addExecutorRow(props.initialExecutorAlias)
    }
    if (modelsRes.status === 'fulfilled') {
      const raw = modelsRes.value.data as unknown
      modelCatalog.value = Array.isArray(raw) ? raw : []
    }
    if (kbRes.status === 'fulfilled') {
      const raw = kbRes.value.data as unknown
      knowledgeCatalog.value = Array.isArray(raw) ? raw : []
    }
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function handleSave() {
  if (!props.canWrite || saving.value) return
  saveError.value = ''
  const models: Record<string, string> = {}
  for (const row of modelRows.value) {
    const alias = row.alias.trim()
    const target = row.target.trim()
    if (!alias && !target) continue
    if (!ALIAS_RE.test(alias)) {
      saveError.value = `模型别名「${alias || '空'}」格式无效：须以小写字母开头，仅含小写字母、数字、- 和 _。`
      return
    }
    if (!target) {
      saveError.value = `请为模型别名「${alias}」选择或填写模型实例 ID。`
      return
    }
    if (alias in models) {
      saveError.value = `存在重复的模型别名「${alias}」。`
      return
    }
    models[alias] = target
  }

  const knowledge: Record<string, number> = {}
  for (const row of knowledgeRows.value) {
    const alias = row.alias.trim()
    const baseId = row.baseId
    if (!alias && !baseId) continue
    if (!ALIAS_RE.test(alias)) {
      saveError.value = `知识库别名「${alias || '空'}」格式无效：须以小写字母开头，仅含小写字母、数字、- 和 _。`
      return
    }
    if (!baseId || baseId <= 0) {
      saveError.value = `请为知识库别名「${alias}」选择一个本地知识库。`
      return
    }
    if (alias in knowledge) {
      saveError.value = `存在重复的知识库别名「${alias}」。`
      return
    }
    knowledge[alias] = baseId
  }

  const executors: Record<string, string> = {}
  for (const row of executorRows.value) {
    const alias = row.alias.trim()
    if (!alias) continue
    if (!EXECUTOR_ALIAS_RE.test(alias)) {
      saveError.value = `执行器别名「${alias}」格式无效：仅含小写字母、数字、- 和 _。`
      return
    }
    executors[alias] = 'ANALYZE_READONLY'
  }

  saving.value = true
  try {
    await saveProjectResourceGrants(props.projectCode, {
      projectId: props.projectId ?? undefined,
      workspaceId: workspaceId.value.trim() || null,
      models,
      executors,
      knowledge,
    })
    ElMessage.success('项目资源别名授权已保存并即时生效')
    emit('saved')
    emit('update:modelValue', false)
  } catch (err: any) {
    saveError.value = err?.response?.data?.message || err?.message || '保存项目资源授权失败，请核对输入后重试。'
  } finally {
    saving.value = false
  }
}

async function handleReset() {
  if (!props.canWrite || resetting.value) return
  saveError.value = ''
  resetting.value = true
  try {
    await deleteProjectResourceGrants(props.projectCode)
    ElMessage.success(hasYamlBaseline.value ? '已移除动态覆盖，恢复使用 YAML 基线' : '已清空动态资源授权')
    emit('saved')
    await loadAll()
  } catch (err: any) {
    saveError.value = err?.response?.data?.message || err?.message || '重置资源授权失败。'
  } finally {
    resetting.value = false
  }
}

watch(
  () => [props.modelValue, props.projectCode, props.initialModelAlias, props.initialExecutorAlias] as const,
  ([open]) => {
    if (open) void loadAll()
    else loadSeq++
  },
  { immediate: true },
)
</script>

<style scoped lang="scss">
.resource-grants-drawer {
  display: flex;
  flex-direction: column;
  gap: var(--space-4, 16px);
}

.grants-status-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.grants-project-chip {
  color: var(--text-secondary);
  font-size: 13px;
}

.grants-loading,
.grants-empty {
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
}

.grants-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
}

.grants-section__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;

  h3 {
    margin: 0 0 4px;
    font-size: 14px;
    color: var(--text-primary);
  }

  p {
    margin: 0;
    font-size: 12.5px;
    color: var(--text-secondary);
    line-height: 1.5;
  }
}

.grants-workspace-row {
  display: flex;
  flex-direction: column;
  gap: 6px;

  label {
    font-size: 12.5px;
    color: var(--text-secondary);
  }
}

.grants-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.grants-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.grants-row__alias {
  flex: 0 0 180px;
}

.grants-row__target {
  flex: 1 1 auto;
  min-width: 0;
}

.grants-executor-mode {
  flex: 1 1 auto;
  font-size: 12.5px;
  color: var(--text-secondary);
  font-family: var(--font-mono, monospace);
}

.grants-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.grants-footer__right {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
</style>
