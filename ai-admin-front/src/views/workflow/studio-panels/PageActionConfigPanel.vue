<template>
  <div class="node-specific-panel">
    <ConfigSection title="页面动作" description="选择已注册的页面动作，绑定动作参数">
      <LiquidGlassNotice
        title="页面动作只会请求宿主业务页面执行已注册的 actionKey，不会下发任意 JS。"
        type="info"
        source="backdrop"
      />
      <div class="page-action-form">
        <el-form-item label="项目编码">
          <div class="catalog-picker-row">
            <el-select
              v-model="config.projectCode"
              filterable
              allow-create
              default-first-option
              clearable
              placeholder="选择或输入项目编码"
              style="width: 100%"
              @change="handleProjectCodeChange"
              @visible-change="ensureProjectsLoaded"
            >
              <el-option
                v-for="project in projectStore.projects"
                :key="project.id"
                :label="projectStore.projectLabel(project)"
                :value="project.projectCode || ''"
                :disabled="!project.projectCode"
              />
            </el-select>
            <el-button :loading="catalogLoading" @click="loadCatalog">加载目录</el-button>
          </div>
        </el-form-item>
        <el-form-item label="已注册页面">
          <el-select
            :model-value="config.pageKey"
            filterable
            clearable
            placeholder="先选择前端 SDK 上报的页面"
            style="width: 100%"
            @change="selectCatalogPage"
          >
            <el-option
              v-for="item in catalogPages"
              :key="item.pageKey"
              :label="`${item.name || item.pageKey} · ${item.pageKey}`"
              :value="item.pageKey"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="已注册动作">
          <el-select
            :model-value="selectedCatalogActionKey"
            :disabled="!config.pageKey"
            filterable
            clearable
            placeholder="选择该页面下的动作"
            style="width: 100%"
            @change="applyCatalogAction"
          >
            <el-option
              v-for="item in filteredCatalogActions"
              :key="`${item.pageKey}:${item.actionKey}`"
              :label="`${item.title || item.actionKey} · ${item.actionKey}`"
              :value="item.actionKey"
            />
          </el-select>
        </el-form-item>
        <LiquidGlassNotice
          v-if="catalogLoaded && !catalogActions.length"
          title="当前项目还没有前端 SDK 上报的页面动作。请先在项目详情复制前端 SDK 配置，在业务前端开发环境启动后自动注册页面动作目录。"
          type="warning"
          source="backdrop"
        />
        <div v-if="selectedCatalogAction" class="catalog-action-summary">
          <div class="summary-title">
            <span>{{ selectedCatalogAction.title || selectedCatalogAction.actionKey }}</span>
            <el-tag size="small" effect="plain">{{ selectedCatalogAction.status }}</el-tag>
          </div>
          <div class="summary-line">
            <span>页面：{{ selectedCatalogAction.pageKey }}</span>
            <span v-if="selectedCatalogPage?.routePattern">路由：{{ selectedCatalogPage.routePattern }}</span>
            <span>最近上报：{{ selectedCatalogAction.lastSeenAt || '-' }}</span>
          </div>
          <div class="summary-line">
            <span>入参：{{ schemaFieldNames(selectedCatalogAction.inputSchemaJson).join('、') || '未声明' }}</span>
            <span>输出：{{ schemaFieldNames(selectedCatalogAction.outputSchemaJson).join('、') || '未声明' }}</span>
          </div>
        </div>
        <el-form-item label="动作标识 actionKey">
        <el-input :model-value="config.actionKey" placeholder="例如 team.openDetail / order.refreshList" @update:model-value="editActionKey" @change="sync" />
        </el-form-item>
        <el-form-item label="展示标题">
          <el-input v-model="config.title" placeholder="例如 打开班组详情" @change="sync" />
        </el-form-item>
        <el-form-item label="执行前确认">
          <el-switch v-model="config.confirm" @change="sync" />
        </el-form-item>
        <el-form-item label="输出别名">
          <el-input v-model="config.outputAlias" placeholder="page_action_result" @change="sync" />
        </el-form-item>
        <el-form-item label="动作参数映射">
          <div class="page-action-arg-list">
            <div v-for="(row, index) in argRows" :key="index" class="page-action-arg-row">
              <el-input v-model="row.name" placeholder="参数名" aria-label="动作参数名" @change="syncArgRows" />
              <span class="page-action-arg-type">{{ row.type || 'any' }}<em v-if="row.required">必填</em></span>
              <small v-if="row.description">{{ row.description }}</small>
              <div class="page-action-arg-value">
                <StudioVariableSelect
                  :model-value="row.expression"
                  :variable-options="variableOptions"
                  placeholder="取值表达式，如 lastOutput.teamName"
                  @update:model-value="(val: string) => setArgRowExpression(index, val)"
                />
                <StudioVariableInsertButton
                  :variable-options="variableOptions"
                  @insert="(token: string) => insertArgRowVariable(index, token)"
                />
              </div>
            </div>
            <div v-if="!argRows.length" class="panel-empty-row">选择动作后自动生成参数，也可以手动添加。</div>
          </div>
          <div class="mapping-actions">
            <el-button size="small" @click="addArgRow">添加参数</el-button>
            <el-button size="small" @click="rebuildArgRowsFromCurrentAction">按目录重置</el-button>
          </div>
        </el-form-item>
        <ConfigSection title="参数 JSON" description="直接编辑动作参数映射" collapsible :default-open="!!argsError">
          <div class="field-table-head">
            <strong>高级 JSON</strong>
            <StudioVariableInsertButton :variable-options="variableOptions" @insert="insertIntoArgsJson" />
          </div>
          <el-form-item>
            <el-input
              v-model="argsText"
              type="textarea"
              :rows="4"
              placeholder='例如 { "teamId": "lastOutput.id" }'
              @blur="syncArgs"
              @change="syncArgs"
            />
          </el-form-item>
          <LiquidGlassNotice
            v-if="argsError"
            :title="argsError"
            type="warning"
            source="backdrop"
          />
        </ConfigSection>
      </div>
    </ConfigSection>
  </div>
</template>

<script setup lang="ts">
import ConfigSection from './ConfigSection.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
import StudioVariableSelect from './StudioVariableSelect.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  listPageActionCatalog,
  listPageRegistry,
  type PageActionRegistryView,
  type PageRegistryView,
} from '@/api/embedOps'
import { useProjectStore } from '@/store/project'
import type { CanvasNodeData, PageActionNodeConfig, StudioVariableOption } from '@/types/studio'
import { LiquidGlassNotice } from '@/components/common/liquid-glass'

const props = defineProps<{
  data: CanvasNodeData
  nodeId?: string
  workflowId?: string
  requestScopeKey?: string | null
  variableOptions?: Array<string | StudioVariableOption>
}>()

const emit = defineEmits<{
  'validation-change': [payload: { nodeId?: string; valid: boolean; message?: string }]
}>()

const projectStore = useProjectStore()
const argsText = ref('{}')
const argsError = ref('')
const catalogLoading = ref(false)
const catalogPages = ref<PageRegistryView[]>([])
const catalogActions = ref<PageActionRegistryView[]>([])
const selectedCatalogActionKey = ref('')
const selectedCatalogAction = ref<PageActionRegistryView | null>(null)
const argRows = ref<PageActionArgRow[]>([])
const catalogLoaded = ref(false)

interface PageActionArgRow {
  name: string
  type: string
  required: boolean
  description: string
  expression: string
  original?: unknown
}

const filteredCatalogActions = computed(() => {
  const pageKey = config.value.pageKey?.trim()
  return catalogActions.value.filter((item) => pageKey && item.pageKey === pageKey)
})

const selectedCatalogPage = computed(() => {
  const pageKey = selectedCatalogAction.value?.pageKey || config.value.pageKey
  return catalogPages.value.find((item) => item.pageKey === pageKey) || null
})

const config = computed<PageActionNodeConfig>(() => {
  props.data.pageActionConfig ||= {
    actionKey: '',
    title: props.data.label || '页面动作',
    confirm: true,
    args: {},
    outputAlias: props.data.outputAlias || 'page_action_result',
    metadata: {},
  }
  props.data.pageActionConfig.outputAlias ||= props.data.outputAlias || 'page_action_result'
  props.data.outputAlias = props.data.pageActionConfig.outputAlias
  return props.data.pageActionConfig
})

watch(
  () => config.value.args,
  (args) => {
    argsText.value = JSON.stringify(args || {}, null, 2)
    rebuildArgRows(undefined, args || {})
  },
  { immediate: true, deep: true },
)

let catalogRevision = 0
onBeforeUnmount(() => { catalogRevision++ })
watch([() => props.data, () => props.nodeId, () => props.workflowId, () => props.requestScopeKey], (_, previous) => {
  clearCatalog()
  if (!previous || props.data !== previous[0] || props.nodeId !== previous[1]) {
    argsError.value = ''
    argsText.value = JSON.stringify(config.value.args || {}, null, 2)
  }
  rebuildArgRows(undefined, config.value.args || {})
  if (config.value.projectCode?.trim()) void loadCatalog()
}, { immediate: true, flush: 'sync' })

function sync() {
  config.value.outputAlias = config.value.outputAlias || 'page_action_result'
  props.data.outputAlias = config.value.outputAlias
  props.data.outputs = [{ id: config.value.outputAlias, name: config.value.outputAlias, type: 'object' }]
}

async function ensureProjectsLoaded(visible?: boolean) {
  if (visible === false) return
  if (!projectStore.projects.length && !projectStore.loading) {
    await projectStore.fetchProjects()
  }
}

function clearCatalog() {
  catalogRevision++
  catalogLoading.value = false
  catalogPages.value = []
  catalogActions.value = []
  selectedCatalogActionKey.value = ''
  selectedCatalogAction.value = null
  catalogLoaded.value = false
}

function resetAction() {
  selectedCatalogActionKey.value = ''
  selectedCatalogAction.value = null
  config.value.actionKey = ''
  config.value.title = props.data.label || '页面动作'
  config.value.confirm = true
  config.value.metadata = {}
  config.value.args = {}
  argsText.value = '{}'
  argRows.value = []
  if (argsError.value) {
    argsError.value = ''
    emit('validation-change', { nodeId: props.nodeId, valid: true })
  }
}

function handleProjectCodeChange() {
  clearCatalog()
  config.value.pageKey = ''
  delete config.value.routePattern
  resetAction()
  sync()
  if (config.value.projectCode?.trim()) void loadCatalog()
}

function editActionKey(actionKey: string) {
  if (actionKey !== config.value.actionKey && (selectedCatalogAction.value || config.value.metadata?.catalogActionId)) {
    resetAction()
  }
  config.value.actionKey = actionKey
}

async function loadCatalog() {
  const code = config.value.projectCode?.trim()
  if (!code) {
    ElMessage.warning('请先填写项目编码')
    return
  }
  const revision = ++catalogRevision
  const current = () => revision === catalogRevision && config.value.projectCode?.trim() === code
  catalogLoading.value = true
  try {
    const [pages, actions] = await Promise.all([
      listPageRegistry({ projectCode: code, status: 'ACTIVE', limit: 200 }),
      listPageActionCatalog({ projectCode: code, status: 'ACTIVE', limit: 500 }),
    ])
    if (!current()) return
    catalogPages.value = pages.data.filter(item => item.projectCode === code)
    catalogActions.value = actions.data.filter(item => item.projectCode === code)
    catalogLoaded.value = true
    const saved = filteredCatalogActions.value.find(item => item.actionKey === config.value.actionKey)
    selectedCatalogAction.value = saved ?? null
    selectedCatalogActionKey.value = saved?.actionKey ?? ''
    if (!argsError.value) rebuildArgRows(saved, config.value.args || {})
    if (!catalogPages.value.length && !catalogActions.value.length) {
      ElMessage.info('当前项目还没有前端 SDK 上报的页面动作')
    }
  } catch (error) {
    if (current()) ElMessage.error((error as Error).message || '加载页面动作目录失败')
  } finally {
    if (current()) catalogLoading.value = false
  }
}

function selectCatalogPage(pageKey?: string) {
  const page = catalogPages.value.find(item => item.pageKey === pageKey)
  if ((page?.pageKey || '') === (config.value.pageKey || '')) return
  resetAction()
  config.value.pageKey = page?.pageKey || ''
  config.value.routePattern = page?.routePattern || undefined
  sync()
}

function applyCatalogAction(actionKey?: string) {
  const item = filteredCatalogActions.value.find(candidate => candidate.actionKey === actionKey)
  if (!item) {
    resetAction()
    sync()
    return
  }
  const sameAction = config.value.actionKey === item.actionKey
  if (!sameAction) resetAction()
  selectedCatalogAction.value = item
  selectedCatalogActionKey.value = item.actionKey
  config.value.routePattern = selectedCatalogPage.value?.routePattern || undefined
  config.value.actionKey = item.actionKey
  if (!sameAction) {
    config.value.title = item.title || item.actionKey
    config.value.confirm = item.confirmRequired ?? true
    config.value.args = parseJsonRecord(item.sampleArgsJson) || {}
    argsText.value = JSON.stringify(config.value.args, null, 2)
  }
  config.value.metadata = {
    catalogActionId: item.id,
    inputSchemaJson: item.inputSchemaJson,
    outputSchemaJson: item.outputSchemaJson,
  }
  rebuildArgRows(item, config.value.args || {})
  sync()
}

function setArgRowExpression(index: number, value: string) {
  const row = argRows.value[index]
  if (!row) return
  row.expression = value
  syncArgRows()
}

function insertArgRowVariable(index: number, token: string) {
  const row = argRows.value[index]
  if (!row) return
  row.expression = row.expression ? `${row.expression}${token}` : token
  syncArgRows()
}

function insertIntoArgsJson(token: string) {
  try {
    const parsed = JSON.parse(argsText.value || '{}')
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      const record = parsed as Record<string, unknown>
      const key = `arg${Object.keys(record).length + 1}`
      record[key] = token
      argsText.value = JSON.stringify(record, null, 2)
      syncArgs()
      return
    }
  } catch {
    // When JSON is currently incomplete, append token directly so user can finish editing.
  }
  argsText.value = `${argsText.value}${token}`
  syncArgs()
}

function syncArgRows() {
  const next: Record<string, unknown> = {}
  argRows.value.forEach((row) => {
    const name = row.name.trim()
    if (name) {
      next[name] = row.original !== undefined && row.expression === displayArg(row.original)
        ? row.original : row.expression
    }
  })
  config.value.args = next
  argsText.value = JSON.stringify(next, null, 2)
  if (argsError.value) {
    argsError.value = ''
    emit('validation-change', { nodeId: props.nodeId, valid: true })
  }
  sync()
}

function addArgRow() {
  argRows.value.push({
    name: `arg${argRows.value.length + 1}`,
    type: 'string',
    required: false,
    description: '',
    expression: '',
  })
  syncArgRows()
}

function rebuildArgRowsFromCurrentAction() {
  rebuildArgRows(selectedCatalogAction.value, config.value.args || {})
  syncArgRows()
}

function displayArg(value: unknown) {
  return typeof value === 'string' ? value : JSON.stringify(value) ?? ''
}

function rebuildArgRows(action: PageActionRegistryView | null | undefined, args: Record<string, unknown>) {
  const actionFromMetadata = action || selectedCatalogAction.value
  const schema = parseJsonRecord(actionFromMetadata?.inputSchemaJson)
  const sampleArgs = parseJsonRecord(actionFromMetadata?.sampleArgsJson) || {}
  const fields = schemaFields(schema)
  const keys = new Set<string>([
    ...fields.map((field) => field.name),
    ...Object.keys(sampleArgs),
    ...Object.keys(args || {}),
  ])
  argRows.value = Array.from(keys).map((key) => {
    const field = fields.find((item) => item.name === key)
    const original = Object.prototype.hasOwnProperty.call(args, key) ? args[key] : sampleArgs[key]
    return {
      name: key,
      type: field?.type || '',
      required: field?.required || false,
      description: field?.description || '',
      original,
      expression: displayArg(original),
    }
  })
}

function schemaFields(schema: Record<string, unknown> | null): PageActionArgRow[] {
  const properties = schema?.properties
  if (!properties || typeof properties !== 'object' || Array.isArray(properties)) return []
  const required = Array.isArray(schema?.required) ? new Set(schema.required.map(String)) : new Set<string>()
  return Object.entries(properties as Record<string, unknown>).map(([name, raw]) => {
    const property = raw && typeof raw === 'object' && !Array.isArray(raw) ? raw as Record<string, unknown> : {}
    return {
      name,
      type: String(property.type || ''),
      required: required.has(name),
      description: String(property.description || property.title || ''),
      expression: '',
    }
  })
}

function parseJsonRecord(value?: string): Record<string, unknown> | null {
  if (!value) return null
  try {
    const parsed = JSON.parse(value)
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed as Record<string, unknown> : null
  } catch {
    return null
  }
}

function schemaFieldNames(value?: string): string[] {
  const schema = parseJsonRecord(value)
  const properties = schema?.properties
  if (!properties || typeof properties !== 'object' || Array.isArray(properties)) return []
  return Object.keys(properties).slice(0, 8)
}

function syncArgs() {
  try {
    const parsed = JSON.parse(argsText.value || '{}')
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error('动作参数必须是 JSON 对象')
    }
    const next = parsed as Record<string, unknown>
    config.value.args = next
    rebuildArgRows(undefined, next)
    argsError.value = ''
    emit('validation-change', { nodeId: props.nodeId, valid: true })
    sync()
  } catch (error) {
    argsError.value = error instanceof Error ? error.message : '动作参数 JSON 格式不正确'
    emit('validation-change', { nodeId: props.nodeId, valid: false, message: argsError.value })
  }
}
</script>

<style scoped>
.page-action-form {
  display: grid;
  gap: 12px;
}

.catalog-picker-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
}

.arg-mapping-table {
  width: 100%;
}

.page-action-arg-value {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 6px;
  align-items: center;
}

.mapping-actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}

.catalog-action-summary {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
  color: var(--el-text-color-regular);
  font-size: 12px;
}

.summary-title,
.summary-line {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.summary-title {
  justify-content: space-between;
  color: var(--el-text-color-primary);
  font-weight: 600;
}
</style>
