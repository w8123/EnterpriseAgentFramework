<template>
  <AppDialog
    :model-value="props.modelValue"
    title="导入企业人员通讯录"
    description="按工号增量创建或更新人员档案与任职关系。文件中未出现的人员不会删除，选填字段留空保留已有任职。"
    width="900px"
    :close-on-click-modal="!busy"
    :close-on-press-escape="!busy"
    :show-close="!confirmLoading"
    @update:model-value="handleDialogVisibleChange"
  >
    <div class="personnel-import">
      <ol class="import-steps" aria-label="人员导入步骤">
        <li
          v-for="(label, index) in STEP_LABELS"
          :key="label"
          class="import-steps__item"
          :class="{
            'is-active': step === index,
            'is-done': step > index,
          }"
          :aria-current="step === index ? 'step' : undefined"
        >
          <span class="import-steps__index" aria-hidden="true">
            <el-icon v-if="step > index"><Check /></el-icon>
            <template v-else>{{ index + 1 }}</template>
          </span>
          <span class="import-steps__label">{{ label }}</span>
        </li>
      </ol>

      <LiquidGlassNotice
        v-if="errorBanner"
        type="error"
        source="backdrop"
        :title="errorTitle || '操作未能完成'"
        :description="errorBanner"
      >
        <template v-if="canRetryPreview && step === 2" #actions>
          <LiquidGlassButton size="small" :loading="previewLoading" :disabled="busy" @click="requestServerPreview">
            重新生成预览
          </LiquidGlassButton>
        </template>
      </LiquidGlassNotice>

      <!-- 步骤 1：选择文件与下载模板 -->
      <template v-if="step === 0">
        <div
          class="import-dropzone"
          :class="{ 'is-dragover': dragOver }"
          @dragover.prevent="onDragOver"
          @dragleave.prevent="onDragLeave"
          @drop.prevent="onDropFile"
        >
          <span class="import-dropzone__badge" aria-hidden="true">
            <el-icon :size="28"><DocumentAdd /></el-icon>
          </span>
          <h3 class="import-dropzone__title">上传人员通讯录 Excel 工作簿</h3>
          <p class="import-dropzone__desc">
            仅支持 <code>.xlsx</code> 格式，读取第一张工作表，单次最多 {{ MAX_PERSONNEL_IMPORT_ROWS }} 行人员数据、文件不超过 2 MB
          </p>
          <div class="import-dropzone__actions">
            <LiquidGlassButton
              type="primary"
              :icon="Upload"
              :loading="parsingFile"
              @click="openFilePicker"
            >
              选择 Excel 文件
            </LiquidGlassButton>
            <LiquidGlassButton
              :icon="Download"
              :disabled="parsingFile"
              @click="handleDownloadTemplate"
            >
              下载 Excel 模板
            </LiquidGlassButton>
          </div>
          <span class="import-dropzone__hint">也可将 .xlsx 文件直接拖拽至此处，表头在下一步可按列自由映射</span>
          <input
            ref="fileInputRef"
            type="file"
            hidden
            accept=".xlsx,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            aria-label="选择人员导入 Excel 文件"
            @change="handleFileInputChange"
          />
        </div>

        <section class="app-overlay-section import-rules" aria-label="导入字段说明">
          <h4 class="import-rules__heading">模板字段与同步约定</h4>
          <ul class="import-rules__list">
            <li>
              <strong>工号、姓名（必填）</strong>：工号作为企业内唯一人员标识，存在则更新档案，不存在则新建人员。
            </li>
            <li>
              <strong>组织路径（选填）</strong>：多级组织以 <code>/</code> 分隔，例如 <code>集团总部/信息技术部/平台研发组</code>。
            </li>
            <li>
              <strong>岗位、团队（选填）</strong>：每项填写单个名称；留空或在映射中选择忽略时，保留该人员已有任职与团队关系。
            </li>
            <li>
              <strong>增量安全保护</strong>：未出现在本次表格中的在册人员保持原状，不会因缺失行被删除或停用。
            </li>
          </ul>
        </section>
      </template>

      <!-- 步骤 2：按表头可选映射与本地字段验证 -->
      <template v-else-if="step === 1 && parsedSheet">
        <div class="app-overlay-section sheet-summary">
          <div class="sheet-summary__meta">
            <strong class="sheet-summary__name">{{ parsedSheet.fileName }}</strong>
            <span class="sheet-summary__sub">
              工作表「{{ parsedSheet.sheetName }}」 · 共 {{ parsedSheet.rows.length }} 行人员数据 · {{ parsedSheet.headers.length }} 列
            </span>
          </div>
          <LiquidGlassButton
            size="small"
            :icon="RefreshLeft"
            :disabled="busy"
            @click="reselectFile"
          >
            重新选择文件
          </LiquidGlassButton>
        </div>

        <section class="mapping-section" aria-label="表格列与系统字段映射">
          <div class="mapping-grid">
            <div
              v-for="field in PERSONNEL_FIELDS"
              :key="field.key"
              class="app-overlay-section mapping-card"
              :class="{ 'is-unmapped-required': field.required && columnMapping[field.key] < 0 }"
            >
              <div class="mapping-card__header">
                <label class="mapping-card__label" :for="`personnel-map-${field.key}`">
                  {{ field.label }}
                </label>
                <span
                  class="mapping-card__tag"
                  :class="field.required ? 'is-required' : 'is-optional'"
                >
                  {{ field.required ? '必填' : '选填' }}
                </span>
              </div>

              <el-select
                :id="`personnel-map-${field.key}`"
                v-model="columnMapping[field.key]"
                class="mapping-card__select"
                :aria-label="`${field.label}列映射`"
                :disabled="busy"
              >
                <el-option
                  :value="-1"
                  :label="field.required ? '请选择对应表格列' : '忽略（保留已有任职）'"
                />
                <el-option
                  v-for="(header, colIndex) in parsedSheet.headers"
                  :key="colIndex"
                  :value="colIndex"
                  :label="formatHeaderOption(colIndex, header)"
                />
              </el-select>

              <p class="mapping-card__hint">{{ field.hint }}</p>
              <p class="mapping-card__sample">
                <template v-if="columnMapping[field.key] >= 0">
                  首条非空示例：<code>{{ sampleColumnValue(columnMapping[field.key]) || '（该列全部为空）' }}</code>
                </template>
                <template v-else-if="field.required">
                  尚未选择列，需映射后才可继续
                </template>
                <template v-else>
                  不导入该字段，保留人员已有{{ field.label }}
                </template>
              </p>
            </div>
          </div>
        </section>

        <LiquidGlassNotice
          v-if="validation.mappingErrors.length > 0"
          type="warning"
          source="backdrop"
          title="请完善字段映射配置"
          :description="validation.mappingErrors.join(' ')"
        />

        <template v-else-if="validation.rowIssues.length > 0">
          <LiquidGlassNotice
            type="error"
            source="backdrop"
            :title="`共发现 ${validation.rowIssues.length} 处字段格式或必填项问题`"
            description="请检查列映射是否选错，或在 Excel 中修正对应行后重新上传文件。"
          />
          <div class="table-shell" role="region" aria-label="字段校验问题明细">
            <el-table :data="displayedValidationIssues" size="small" max-height="240">
              <el-table-column label="Excel 行号" width="104">
                <template #default="{ row }">第 {{ row.rowNumber }} 行</template>
              </el-table-column>
              <el-table-column label="人员标识" min-width="160">
                <template #default="{ row }">
                  <div class="person-cell">
                    <strong>{{ row.name || '未填姓名' }}</strong>
                    <code>{{ row.employeeNo || '未填工号' }}</code>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="校验字段" width="110">
                <template #default="{ row }">{{ FIELD_LABEL_MAP[row.field as PersonnelFieldKey] }}</template>
              </el-table-column>
              <el-table-column label="问题说明" min-width="240">
                <template #default="{ row }">
                  <span class="issue-text">{{ row.message }}</span>
                </template>
              </el-table-column>
            </el-table>
            <p v-if="validation.rowIssues.length > MAX_DISPLAYED_ISSUES" class="table-footnote">
              仅展示前 {{ MAX_DISPLAYED_ISSUES }} 条问题，共 {{ validation.rowIssues.length }} 条待修正。
            </p>
          </div>
        </template>

        <template v-else-if="validation.valid">
          <LiquidGlassNotice
            type="success"
            source="backdrop"
            :title="`字段校验通过，已就绪 ${validation.rows.length} 条人员数据`"
            description="点击「生成变更预览」后将提交服务端校验组织路径、岗位与团队并计算实际变更动作。"
          />
          <div class="table-shell" role="region" aria-label="映射结果抽样核对">
            <div class="table-shell__caption">
              映射数据核对（展示前 {{ sampleMappedRows.length }} / {{ validation.rows.length }} 行）
            </div>
            <el-table :data="sampleMappedRows" size="small" max-height="220">
              <el-table-column prop="employeeNo" label="工号" min-width="120" />
              <el-table-column prop="name" label="姓名" min-width="110" />
              <el-table-column label="组织路径" min-width="190">
                <template #default="{ row }">{{ row.orgPath || '留空（保留已有）' }}</template>
              </el-table-column>
              <el-table-column label="岗位" min-width="130">
                <template #default="{ row }">{{ row.position || '留空（保留已有）' }}</template>
              </el-table-column>
              <el-table-column label="团队" min-width="130">
                <template #default="{ row }">{{ row.team || '留空（保留已有）' }}</template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </template>

      <!-- 步骤 3：服务端变更预览与确认导入 -->
      <template v-else-if="step === 2">
        <div class="app-overlay-section preview-toolbar">
          <div class="preview-toolbar__info">
            <strong>{{ parsedSheet?.fileName }}</strong>
            <span v-if="previewRevision" class="preview-toolbar__rev">
              预览版本 <code>{{ previewRevision }}</code>
            </span>
          </div>
          <div class="preview-filters" role="group" aria-label="按变更状态筛选预览结果">
            <button
              v-for="item in filterOptions"
              :key="item.value"
              type="button"
              class="preview-filter-chip"
              :class="[
                `is-${item.tone}`,
                { 'is-selected': actionFilter === item.value },
              ]"
              :aria-pressed="actionFilter === item.value"
              @click="actionFilter = item.value"
            >
              <span>{{ item.label }}</span>
              <em>{{ item.count }}</em>
            </button>
          </div>
        </div>

        <LiquidGlassNotice
          v-if="actionCounts.ERROR > 0"
          type="warning"
          source="backdrop"
          :title="`存在 ${actionCounts.ERROR} 条异常记录，请修正后再确认导入`"
          description="请查看列表中标记为「异常」的说明。可返回调整列映射，或在 Excel 中修正对应人员、组织路径、岗位或团队后重新上传。"
        />
        <LiquidGlassNotice
          v-else
          type="info"
          source="backdrop"
          :title="`变更核对就绪：新增 ${actionCounts.CREATE} 人，更新 ${actionCounts.UPDATE} 人，跳过 ${actionCounts.SKIP} 人`"
          description="未出现在本次文件中的人员不会删除；留空字段保留已有任职。确认导入将携带当前预览版本号提交。"
        />

        <div class="table-shell" role="region" aria-label="人员导入变更预览列表">
          <el-table :data="filteredPreviewRows" size="small" max-height="340" row-key="rowKey">
            <el-table-column label="人员" min-width="165">
              <template #default="{ row }">
                <div class="person-cell">
                  <strong>{{ row.name || '—' }}</strong>
                  <code>{{ row.employeeNo || '—' }}</code>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="本次提交任职（组织路径 / 岗位 / 团队）" min-width="260">
              <template #default="{ row }">
                <div v-if="row.input && (row.input.orgPath || row.input.position || row.input.team)" class="assignment-tags">
                  <span v-if="row.input.orgPath" class="assignment-chip">组织：{{ row.input.orgPath }}</span>
                  <span v-if="row.input.position" class="assignment-chip">岗位：{{ row.input.position }}</span>
                  <span v-if="row.input.team" class="assignment-chip">团队：{{ row.input.team }}</span>
                </div>
                <span v-else class="muted-cell">全部留空（保留已有任职）</span>
              </template>
            </el-table-column>
            <el-table-column label="变更动作" width="108">
              <template #default="{ row }">
                <StatusTag :label="ACTION_META[row.action as PersonnelImportAction].label" :tone="ACTION_META[row.action as PersonnelImportAction].tone" />
              </template>
            </el-table-column>
            <el-table-column label="说明" min-width="230">
              <template #default="{ row }">
                <span :class="{ 'issue-text': row.action === 'ERROR', 'secondary-text': row.action !== 'ERROR' }">
                  {{ row.message || ACTION_META[row.action as PersonnelImportAction].fallbackMessage }}
                </span>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="当前筛选条件下没有记录" :image-size="64" />
            </template>
          </el-table>
        </div>
      </template>
    </div>

    <template #footer>
      <template v-if="step === 0">
        <LiquidGlassButton :disabled="busy" @click="closeDialog">取消</LiquidGlassButton>
      </template>
      <template v-else-if="step === 1">
        <LiquidGlassButton :disabled="busy" @click="reselectFile">上一步</LiquidGlassButton>
        <LiquidGlassButton :disabled="busy" @click="closeDialog">取消</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :loading="previewLoading"
          :disabled="!validation.valid || busy"
          @click="requestServerPreview"
        >
          生成变更预览
        </LiquidGlassButton>
      </template>
      <template v-else>
        <LiquidGlassButton :disabled="busy" @click="backToMapping">返回字段映射</LiquidGlassButton>
        <LiquidGlassButton :disabled="busy" @click="closeDialog">取消</LiquidGlassButton>
        <LiquidGlassButton
          type="primary"
          :loading="confirmLoading"
          :disabled="!canConfirmImport"
          @click="confirmImport"
        >
          确认导入
        </LiquidGlassButton>
      </template>
    </template>
  </AppDialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Check, DocumentAdd, Download, RefreshLeft, Upload } from '@element-plus/icons-vue'
import { controlRequest } from '@/api/request'
import AppDialog from '@/components/common/AppDialog.vue'
import StatusTag from '@/components/common/StatusTag.vue'
import type { StatusTone } from '@/components/common/glassWorkbench'
import { LiquidGlassButton, LiquidGlassNotice } from '@/components/common/liquid-glass'
import {
  autoMatchPersonnelColumns,
  columnIndexToName,
  createEmptyPersonnelMapping,
  downloadPersonnelTemplate,
  MAX_PERSONNEL_IMPORT_ROWS,
  parsePersonnelExcelFile,
  PERSONNEL_FIELDS,
  validateAndBuildPersonnelRows,
  type ParsedPersonnelSheet,
  type PersonnelColumnMapping,
  type PersonnelFieldKey,
  type PersonnelImportAction,
  type PersonnelImportPreviewRow,
  type PersonnelImportResult,
  type PersonnelImportRowInput,
  type PersonnelValidationSummary,
} from './personnelExcel'

const props = defineProps<{
  modelValue: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: []
}>()

const STEP_LABELS = ['选择文件', '字段映射', '核对变更'] as const
const MAX_DISPLAYED_ISSUES = 50
const SAMPLE_PREVIEW_COUNT = 5

const FIELD_LABEL_MAP: Record<PersonnelFieldKey, string> = {
  employeeNo: '工号',
  name: '姓名',
  orgPath: '组织路径',
  position: '岗位',
  team: '团队',
}

const ACTION_META: Record<
  PersonnelImportAction,
  { label: string; tone: StatusTone; fallbackMessage: string }
> = {
  CREATE: { label: '新增', tone: 'success', fallbackMessage: '将新建人员档案与任职关系' },
  UPDATE: { label: '更新', tone: 'info', fallbackMessage: '将按非空字段更新人员信息' },
  SKIP: { label: '跳过', tone: 'neutral', fallbackMessage: '与现有档案一致，无需变更' },
  ERROR: { label: '异常', tone: 'danger', fallbackMessage: '记录校验未通过，无法导入' },
}

type ActionFilter = 'ALL' | PersonnelImportAction

interface EnrichedPreviewRow extends PersonnelImportPreviewRow {
  rowKey: string
  input?: PersonnelImportRowInput
}

const step = ref<0 | 1 | 2>(0)
const dragOver = ref(false)
const parsingFile = ref(false)
const previewLoading = ref(false)
const confirmLoading = ref(false)
const fileInputRef = ref<HTMLInputElement | null>(null)

const parsedSheet = ref<ParsedPersonnelSheet | null>(null)
const columnMapping = reactive<PersonnelColumnMapping>(createEmptyPersonnelMapping())

const previewSubmittedRows = ref<PersonnelImportRowInput[]>([])
const previewRows = ref<PersonnelImportPreviewRow[]>([])
const previewRevision = ref('')
const actionFilter = ref<ActionFilter>('ALL')

const errorTitle = ref('')
const errorBanner = ref('')
const canRetryPreview = ref(false)

let requestSequence = 0
let unmounted = false

const busy = computed(() => parsingFile.value || previewLoading.value || confirmLoading.value)

const validation = computed<PersonnelValidationSummary>(() => {
  if (!parsedSheet.value) {
    return {
      mappingErrors: [],
      rowIssues: [],
      rows: [],
      valid: false,
    }
  }
  return validateAndBuildPersonnelRows(
    parsedSheet.value.rows,
    columnMapping,
    parsedSheet.value.headers.length,
  )
})

const displayedValidationIssues = computed(() =>
  validation.value.rowIssues.slice(0, MAX_DISPLAYED_ISSUES),
)

const sampleMappedRows = computed(() =>
  validation.value.rows.slice(0, SAMPLE_PREVIEW_COUNT),
)

const actionCounts = computed<Record<PersonnelImportAction, number>>(() => {
  const counts: Record<PersonnelImportAction, number> = {
    CREATE: 0,
    UPDATE: 0,
    SKIP: 0,
    ERROR: 0,
  }
  for (const row of previewRows.value) {
    counts[row.action] += 1
  }
  return counts
})

const filterOptions = computed(() => [
  { value: 'ALL' as const, label: '全部', count: previewRows.value.length, tone: 'neutral' },
  { value: 'CREATE' as const, label: '新增', count: actionCounts.value.CREATE, tone: 'success' },
  { value: 'UPDATE' as const, label: '更新', count: actionCounts.value.UPDATE, tone: 'info' },
  { value: 'SKIP' as const, label: '跳过', count: actionCounts.value.SKIP, tone: 'neutral' },
  { value: 'ERROR' as const, label: '异常', count: actionCounts.value.ERROR, tone: 'danger' },
])

const enrichedPreviewRows = computed<EnrichedPreviewRow[]>(() => {
  const inputByEmployeeNo = new Map<string, PersonnelImportRowInput>()
  for (const input of previewSubmittedRows.value) {
    if (input.employeeNo && !inputByEmployeeNo.has(input.employeeNo)) {
      inputByEmployeeNo.set(input.employeeNo, input)
    }
  }
  return previewRows.value.map((row, index) => ({
    ...row,
    rowKey: `${index}-${row.employeeNo}-${row.action}`,
    input: previewSubmittedRows.value[index]?.employeeNo === row.employeeNo
      ? previewSubmittedRows.value[index]
      : inputByEmployeeNo.get(row.employeeNo),
  }))
})

const filteredPreviewRows = computed(() => {
  if (actionFilter.value === 'ALL') return enrichedPreviewRows.value
  return enrichedPreviewRows.value.filter((row) => row.action === actionFilter.value)
})

const canConfirmImport = computed(() => (
  !busy.value
  && step.value === 2
  && previewRows.value.length > 0
  && previewSubmittedRows.value.length > 0
  && actionCounts.value.ERROR === 0
  && previewRevision.value.trim().length > 0
))

function clearError() {
  errorTitle.value = ''
  errorBanner.value = ''
  canRetryPreview.value = false
}

function invalidatePreviewState() {
  requestSequence += 1
  previewLoading.value = false
  confirmLoading.value = false
  previewSubmittedRows.value = []
  previewRows.value = []
  previewRevision.value = ''
  actionFilter.value = 'ALL'
}

function resetWizard() {
  invalidatePreviewState()
  parsingFile.value = false
  dragOver.value = false
  step.value = 0
  parsedSheet.value = null
  Object.assign(columnMapping, createEmptyPersonnelMapping())
  clearError()
  if (fileInputRef.value) {
    fileInputRef.value.value = ''
  }
}

watch(
  () => props.modelValue,
  () => {
    resetWizard()
  },
)

watch(
  columnMapping,
  () => {
    clearError()
    if (previewRevision.value || previewRows.value.length > 0) {
      invalidatePreviewState()
    }
  },
  { deep: true },
)

onBeforeUnmount(() => {
  unmounted = true
  requestSequence += 1
})

function handleDialogVisibleChange(nextVisible: boolean) {
  if (!nextVisible && busy.value) return
  emit('update:modelValue', nextVisible)
}

function closeDialog() {
  if (busy.value) return
  emit('update:modelValue', false)
}

function handleDownloadTemplate() {
  clearError()
  try {
    downloadPersonnelTemplate()
  } catch (error) {
    errorTitle.value = '下载模板失败'
    errorBanner.value = extractErrorMessage(error, '生成 Excel 模板失败，请检查浏览器下载权限。')
  }
}

function openFilePicker() {
  if (busy.value) return
  fileInputRef.value?.click()
}

function onDragOver() {
  if (!busy.value) dragOver.value = true
}

function onDragLeave() {
  dragOver.value = false
}

async function onDropFile(event: DragEvent) {
  dragOver.value = false
  if (busy.value) return
  const file = event.dataTransfer?.files?.[0]
  if (file) {
    await loadExcelFile(file)
  }
}

async function handleFileInputChange(event: Event) {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  if (input) input.value = ''
  if (file) {
    await loadExcelFile(file)
  }
}

async function loadExcelFile(file: File) {
  if (busy.value) return
  clearError()
  invalidatePreviewState()
  const token = ++requestSequence
  parsingFile.value = true
  try {
    const sheet = await parsePersonnelExcelFile(file)
    if (unmounted || token !== requestSequence) return
    parsedSheet.value = sheet
    Object.assign(columnMapping, autoMatchPersonnelColumns(sheet.headers))
    step.value = 1
  } catch (error) {
    if (unmounted || token !== requestSequence) return
    parsedSheet.value = null
    step.value = 0
    errorTitle.value = '无法读取 Excel 文件'
    errorBanner.value = extractErrorMessage(
      error,
      '读取 .xlsx 文件失败，请下载标准模板重新填写后再试。',
    )
  } finally {
    if (!unmounted && token === requestSequence) {
      parsingFile.value = false
    }
  }
}

function reselectFile() {
  if (busy.value) return
  resetWizard()
}

function backToMapping() {
  if (busy.value) return
  clearError()
  invalidatePreviewState()
  step.value = 1
}

function formatHeaderOption(colIndex: number, header: string): string {
  const colCode = columnIndexToName(colIndex)
  const title = header.trim() || '未命名列'
  return `${colCode} 列 · ${title}`
}

function sampleColumnValue(colIndex: number): string {
  if (!parsedSheet.value || colIndex < 0) return ''
  for (const row of parsedSheet.value.rows) {
    const val = (row.cells[colIndex] ?? '').trim()
    if (val) return val
  }
  return ''
}

function extractErrorMessage(error: unknown, fallback: string): string {
  if (!error) return fallback
  const candidate = error as {
    response?: { data?: { message?: unknown } }
    message?: unknown
  }
  if (typeof candidate.response?.data?.message === 'string' && candidate.response.data.message.trim()) {
    return candidate.response.data.message.trim()
  }
  if (typeof candidate.message === 'string' && candidate.message.trim()) {
    return candidate.message.trim()
  }
  return fallback
}

function isValidImportAction(action: unknown): action is PersonnelImportAction {
  return action === 'CREATE' || action === 'UPDATE' || action === 'SKIP' || action === 'ERROR'
}

function normalizeImportResult(payload: PersonnelImportResult) {
  if (!payload || !Array.isArray(payload.rows)) {
    throw new Error('服务端返回的数据格式不正确，缺少有效的人员结果列表。')
  }

  const rows: PersonnelImportPreviewRow[] = payload.rows.map((record) => {
    const action = record?.action
    const validAction = isValidImportAction(action)
    return {
      employeeNo: typeof record?.employeeNo === 'string' ? record.employeeNo : '',
      name: typeof record?.name === 'string' ? record.name : '',
      action: validAction ? action : 'ERROR',
      message: validAction
        ? String(record.message ?? '')
        : String(record?.message || '未知变更状态，已按异常处理'),
    }
  })

  if (rows.length === 0) {
    throw new Error('服务端未返回任何人员处理记录，请核对文件内容后重试。')
  }

  const revision = typeof payload.revision === 'string' && payload.revision.trim() === payload.revision
    ? payload.revision : ''
  return { rows, revision }
}

async function requestServerPreview() {
  if (busy.value) return
  clearError()

  const sourceRows = step.value === 2 && previewSubmittedRows.value.length > 0
    ? previewSubmittedRows.value
    : validation.value.rows

  if (step.value !== 2 && !validation.value.valid) {
    errorTitle.value = '字段校验未通过'
    errorBanner.value = '请先修正字段映射与表格校验问题后再生成预览。'
    return
  }

  const payloadRows: PersonnelImportRowInput[] = sourceRows.map((row) => ({
    employeeNo: String(row.employeeNo),
    name: String(row.name),
    orgPath: String(row.orgPath),
    position: String(row.position),
    team: String(row.team),
  }))

  const token = ++requestSequence
  previewRevision.value = ''
  previewLoading.value = true
  try {
    const response = await controlRequest.post<PersonnelImportResult>(
      '/api/platform/personnel/import/preview',
      { rows: payloadRows },
    )
    if (unmounted || token !== requestSequence) return
    const result = normalizeImportResult(response.data)
    if (result.rows.length !== payloadRows.length || result.rows.some((row, i) =>
      row.employeeNo !== payloadRows[i].employeeNo || row.name !== payloadRows[i].name)) {
      throw new Error('预览人员与提交的人员不一致，请核对后重新预览。')
    }
    const hasErrorRows = result.rows.some((row) => row.action === 'ERROR')
    if (!hasErrorRows && !result.revision) {
      throw new Error('服务端未返回有效的预览版本号（revision），请稍后重试。')
    }

    previewSubmittedRows.value = payloadRows
    previewRows.value = result.rows
    previewRevision.value = result.revision
    actionFilter.value = 'ALL'
    step.value = 2
  } catch (error) {
    if (unmounted || token !== requestSequence) return
    errorTitle.value = '生成变更预览失败'
    errorBanner.value = extractErrorMessage(error, '请求变更预览失败，请检查网络连接或稍后重试。')
    canRetryPreview.value = step.value === 2
  } finally {
    if (!unmounted && token === requestSequence) {
      previewLoading.value = false
    }
  }
}

async function confirmImport() {
  if (!canConfirmImport.value) return
  clearError()

  const revision = previewRevision.value.trim()
  const payloadRows = previewSubmittedRows.value.map((row) => ({
    employeeNo: String(row.employeeNo),
    name: String(row.name),
    orgPath: String(row.orgPath),
    position: String(row.position),
    team: String(row.team),
  }))

  const token = ++requestSequence
  confirmLoading.value = true
  try {
    const response = await controlRequest.post<PersonnelImportResult>(
      '/api/platform/personnel/import/confirm',
      {
        rows: payloadRows,
        revision,
      },
    )
    if (unmounted || token !== requestSequence) return
    const result = normalizeImportResult(response.data)
    const failedRows = result.rows.filter((row) => row.action === 'ERROR')

    if (failedRows.length > 0) {
      previewRows.value = result.rows
      previewRevision.value = ''
      actionFilter.value = 'ERROR'
      errorTitle.value = '确认导入未完成'
      errorBanner.value = `共有 ${failedRows.length} 条记录在确认导入时校验未通过，请核对实际导入结果后重新预览。`
      canRetryPreview.value = true
      return
    }

    if (result.revision !== revision || result.rows.length !== previewRows.value.length
        || result.rows.some((row, i) => {
          const preview = previewRows.value[i]
          return row.employeeNo !== preview.employeeNo || row.name !== preview.name || row.action !== preview.action
        })) {
      throw new Error('确认回执与预览不一致。')
    }

    const created = result.rows.filter((row) => row.action === 'CREATE').length
    const updated = result.rows.filter((row) => row.action === 'UPDATE').length
    const skipped = result.rows.filter((row) => row.action === 'SKIP').length
    const summaryParts = [`新增 ${created} 人`, `更新 ${updated} 人`]
    if (skipped > 0) summaryParts.push(`跳过 ${skipped} 人`)
    ElMessage.success(`人员导入已完成（${summaryParts.join('，')}）`)

    emit('saved')
    emit('update:modelValue', false)
  } catch (error) {
    if (unmounted || token !== requestSequence) return
    previewRevision.value = ''
    errorTitle.value = '确认导入失败'
    errorBanner.value = extractErrorMessage(error, '无法核实确认回执。')
      + ' 请核对实际导入结果后重新生成预览，避免重复提交。'
    canRetryPreview.value = true
  } finally {
    if (!unmounted && token === requestSequence) {
      confirmLoading.value = false
    }
  }
}
</script>

<style scoped lang="scss">
.personnel-import {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  color: var(--text-primary);
}

.import-steps {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.import-steps__item {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 40px;
  padding: 8px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-muted);
  font-size: 13px;
  font-weight: 600;
  transition:
    background-color var(--motion-duration-fast) ease,
    border-color var(--motion-duration-fast) ease,
    color var(--motion-duration-fast) ease;

  &.is-active {
    border-color: var(--border-focus);
    background: var(--brand-soft-bg);
    color: var(--brand-on-surface);
  }

  &.is-done {
    border-color: color-mix(in srgb, var(--status-success) 32%, var(--border-subtle));
    color: var(--text-primary);
  }
}

.import-steps__index {
  display: inline-grid;
  width: 22px;
  height: 22px;
  flex: 0 0 22px;
  place-items: center;
  border-radius: var(--radius-pill);
  background: var(--surface-hover);
  font-size: 12px;
  font-weight: 700;

  .is-active & {
    background: var(--brand-on-surface);
    color: var(--text-inverse);
  }

  .is-done & {
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.import-dropzone {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 32px 20px;
  border: 1.5px dashed var(--border-readable);
  border-radius: var(--radius-xl);
  background: var(--surface-glass-inset);
  text-align: center;
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease;

  &.is-dragover {
    border-color: var(--border-focus);
    background: var(--brand-soft-bg);
  }
}

.import-dropzone__badge {
  display: grid;
  width: 56px;
  height: 56px;
  place-items: center;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--status-success-soft);
  color: var(--status-success);
}

.import-dropzone__title {
  margin: 2px 0 0;
  color: var(--text-primary);
  font-size: 16px;
  font-weight: 700;
}

.import-dropzone__desc {
  max-width: 560px;
  margin: 0;
  color: var(--text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.import-dropzone__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 12px;
  margin-top: 6px;
}

.import-dropzone__hint {
  color: var(--text-muted);
  font-size: 12px;
}

.import-rules__heading {
  margin: 0 0 8px;
  color: var(--text-primary);
  font-size: 13.5px;
  font-weight: 700;
}

.import-rules__list {
  display: grid;
  gap: 6px;
  margin: 0;
  padding-inline-start: 18px;
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.65;

  strong {
    color: var(--text-primary);
  }
}

.sheet-summary,
.preview-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.sheet-summary__meta,
.preview-toolbar__info {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.sheet-summary__name {
  color: var(--text-primary);
  font-size: 14px;
  overflow-wrap: anywhere;
}

.sheet-summary__sub,
.preview-toolbar__rev {
  color: var(--text-secondary);
  font-size: 12px;
}

.mapping-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.mapping-card {
  display: flex;
  flex-direction: column;
  gap: 8px;

  &.is-unmapped-required {
    border-color: color-mix(in srgb, var(--status-warning) 48%, var(--border-readable));
  }
}

.mapping-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.mapping-card__label {
  color: var(--text-primary);
  font-size: 13.5px;
  font-weight: 700;
}

.mapping-card__tag {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  font-size: 11px;
  font-weight: 650;

  &.is-required {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &.is-optional {
    background: var(--status-neutral-soft);
    color: var(--status-neutral);
  }
}

.mapping-card__select {
  width: 100%;
}

.mapping-card__hint,
.mapping-card__sample {
  margin: 0;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.mapping-card__sample {
  color: var(--text-secondary);
}

.preview-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.preview-filter-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 30px;
  padding: 4px 11px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-control);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease,
    color var(--motion-duration-fast) ease;

  em {
    font-style: normal;
    font-variant-numeric: tabular-nums;
  }

  &:hover {
    border-color: var(--border-focus);
    color: var(--text-primary);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }

  &.is-selected {
    border-color: var(--border-focus);
    background: var(--brand-soft-bg);
    color: var(--brand-on-surface);
  }

  &.is-danger.is-selected {
    border-color: color-mix(in srgb, var(--status-danger) 50%, var(--border-readable));
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }

  &.is-success.is-selected {
    border-color: color-mix(in srgb, var(--status-success) 50%, var(--border-readable));
    background: var(--status-success-soft);
    color: var(--status-success);
  }
}

.table-shell {
  min-width: 0;
  overflow: hidden;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
}

.table-shell__caption {
  padding: 10px 14px 8px;
  border-block-end: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 600;
}

.table-shell :deep(.el-table) {
  --el-table-bg-color: transparent;
  --el-table-tr-bg-color: transparent;
  --el-table-header-bg-color: var(--surface-reading-header);
  --el-table-row-hover-bg-color: var(--surface-reading-hover);
  --el-table-border-color: var(--border-divider);
  background: transparent;
}

.table-footnote {
  margin: 0;
  padding: 8px 14px;
  border-block-start: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 12px;
}

.person-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;

  strong {
    color: var(--text-primary);
    font-weight: 650;
  }
}

.assignment-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.assignment-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-hover);
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.muted-cell {
  color: var(--text-muted);
  font-size: 12px;
}

.secondary-text {
  color: var(--text-secondary);
}

.issue-text {
  color: var(--status-danger);
  font-weight: 500;
}

code {
  padding: 1px 5px;
  border-radius: var(--radius-sm);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 12px;
}

@media (max-width: 720px) {
  .import-steps {
    grid-template-columns: 1fr;
  }

  .mapping-grid {
    grid-template-columns: 1fr;
  }

  .sheet-summary,
  .preview-toolbar {
    align-items: stretch;
    flex-direction: column;
  }
}

@media (prefers-reduced-motion: reduce) {
  .import-steps__item,
  .import-dropzone,
  .preview-filter-chip {
    transition: none;
  }
}
</style>
