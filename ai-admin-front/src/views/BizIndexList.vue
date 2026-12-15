<template>
  <LiquidGlassPage class="biz-index-list-page">
    <PageHeader
      variant="standard"
      presentation="plain"
      action-presentation="inline"
      domain="knowledge"
      title="业务索引管理"
      description="管理业务数据的语义索引、所属项目、文本模板与向量模型配置。"
    >
      <template #meta>
        <MetricStrip presentation="inline" source="wallpaper" :items="indexMetrics" aria-label="业务索引概览" />
      </template>
      <template #actions>
        <el-tooltip content="刷新索引" placement="top">
          <LiquidGlassButton source="wallpaper" circle :icon="Refresh" :loading="bizIndexStore.loading" aria-label="刷新索引" @click="bizIndexStore.fetchList()" />
        </el-tooltip>
        <AiHandoffButton v-if="canWriteKnowledge" scenario="biz-index-manage" />
        <LiquidGlassButton v-if="canWriteKnowledge" source="wallpaper" type="primary" :icon="Plus" @click="openCreateDialog">注册索引</LiquidGlassButton>
      </template>
    </PageHeader>

    <LiquidGlassTable
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      class="workbench-list-surface"
      :total="filteredIndexes.length"
      :loading="bizIndexStore.loading"
      :empty="!bizIndexStore.loading && filteredIndexes.length === 0"
      :empty-description="keyword || projectFilter ? '没有匹配的索引' : '还没有业务索引，点「注册索引」开始。'"
      pagination-label="业务索引分页"
    >
      <template #toolbar>
        <LiquidGlassFilterBar query-label="筛选" @query="currentPage = 1" @reset="resetFilters">
          <LiquidGlassInput v-model="keyword" :prefix-icon="Search" clearable placeholder="索引名称、编码、项目或来源系统" aria-label="搜索索引" />
          <LiquidGlassSelect v-model="projectFilter" class="index-filter is-short" clearable placeholder="全部项目" dropdown-title="所属项目" aria-label="所属项目">
            <el-option v-for="proj in filterProjectOptions" :key="proj.code" :label="proj.label" :value="proj.code" />
          </LiquidGlassSelect>
        </LiquidGlassFilterBar>
      </template>
      <el-table :data="pagedIndexes" stripe style="width: 100%">
        <el-table-column prop="indexName" label="索引名称" min-width="150">
          <template #default="{ row }">
            <el-button type="primary" link @click="router.push(`/biz-index/${row.indexCode}`)">
              {{ row.indexName }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="indexCode" label="索引编码" min-width="140">
          <template #default="{ row }">
            <el-tag effect="plain" size="small">{{ row.indexCode }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="projectCode" label="所属项目" min-width="130">
          <template #default="{ row }">
            <el-tag v-if="row.projectCode" type="primary" effect="plain" size="small">{{ row.projectCode }}</el-tag>
            <span v-else class="text-muted">未绑定</span>
          </template>
        </el-table-column>
        <el-table-column prop="sourceSystem" label="来源系统" min-width="120" />
        <el-table-column prop="recordCount" label="记录数" width="100" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.recordCount ?? 0 }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createTime" label="创建时间" width="180" :formatter="formatTableDateTime" />
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link size="small"
              @click="router.push(`/biz-index/${row.indexCode}`)">
              详情
            </el-button>
            <el-button v-if="canWriteKnowledge" type="primary" link size="small" @click="openEditDialog(row)">
              编辑
            </el-button>
            <el-popconfirm
              v-if="canWriteKnowledge"
              title="确定删除此索引？所有关联数据将被清除。"
              confirm-button-text="确定"
              cancel-button-text="取消"
              @confirm="handleDelete(row.indexCode)"
            >
              <template #reference>
                <el-button type="danger" link size="small">删除</el-button>
              </template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <!-- 注册 / 编辑弹窗 -->
    <AppDialog
      v-model="dialogVisible"
      :title="isEdit ? '编辑索引' : '注册索引'"
      width="680px"
      destroy-on-close
    >
      <el-form
        ref="formRef"
        :model="form"
        :rules="formRules"
        label-width="120px"
        label-position="left"
      >
        <el-form-item label="所属项目" prop="projectCode">
          <el-select
            v-model="form.projectCode"
            clearable
            filterable
            placeholder="建议选择业务系统所属项目，用于项目凭证同步鉴权"
            :loading="projectsLoading"
            style="width: 100%"
            @visible-change="handleProjectSelectVisible"
          >
            <el-option
              v-for="proj in projectOptions"
              :key="proj.code"
              :label="proj.label"
              :value="proj.code"
            />
          </el-select>
          <div class="form-tip">
            绑定项目后，仅该项目的 SDK 凭证可以向此索引同步或删除业务记录。
          </div>
        </el-form-item>
        <el-form-item label="索引编码" prop="indexCode">
          <el-input
            v-model="form.indexCode"
            placeholder="唯一标识，如 biz_material"
            :disabled="isEdit"
          />
        </el-form-item>
        <el-form-item label="索引名称" prop="indexName">
          <el-input v-model="form.indexName" placeholder="如：物资语义索引" />
        </el-form-item>
        <el-form-item label="来源系统" prop="sourceSystem">
          <el-input v-model="form.sourceSystem" placeholder="如：material_system" />
        </el-form-item>
        <el-form-item label="文本模板" prop="textTemplate">
          <el-input
            v-model="form.textTemplate"
            type="textarea"
            :rows="3"
            placeholder="如：物资名称：{name}，规格型号：{spec}，用途：{useScene}"
          />
          <div class="form-tip">
            使用 {fieldName} 作为占位符，支持 {fieldName|默认值} 语法
          </div>
        </el-form-item>
        <el-form-item label="字段定义" prop="fieldSchema">
          <el-input
            v-model="form.fieldSchema"
            type="textarea"
            :rows="5"
            placeholder='JSON 格式，如：{"fields":[{"name":"name","label":"物资名称","type":"string","required":true,"indexed":true}]}'
          />
        </el-form-item>
        <el-form-item label="Embedding 实例" prop="embeddingModelInstanceId">
          <el-select
            v-model="form.embeddingModelInstanceId"
            placeholder="请选择 Embedding 模型实例"
            style="width: 100%"
            :disabled="isEdit && editingRecordCount > 0"
            :loading="embeddingInstancesLoading"
            @visible-change="handleEmbeddingSelectVisible"
          >
            <el-option
              v-for="item in embeddingInstances"
              :key="item.id"
              :label="`${item.name} / ${item.modelName}`"
              :value="item.id"
            />
            <template #empty>
              <ModelSelectEmptyState
                model-type="EMBEDDING"
                :option-count="embeddingInstances.length"
                :loading="embeddingInstancesLoading"
                :load-error="embeddingInstancesLoadError"
                @retry="fetchEmbeddingInstances"
              />
            </template>
          </el-select>
          <div v-if="isEdit && editingRecordCount > 0" class="form-tip">
            当前已有 {{ editingRecordCount }} 条同步记录，向量模型与维度已锁定；如需更换请新建索引。
          </div>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="form.remark"
            type="textarea"
            :rows="2"
            placeholder="可选备注"
          />
        </el-form-item>
      </el-form>

      <template #footer>
        <LiquidGlassButton @click="dialogVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="submitLoading" @click="handleSubmit">
          {{ isEdit ? '保存' : '注册' }}
        </LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import { formatTableDateTime } from '@/utils/dateTime'
import AppDialog from '@/components/common/AppDialog.vue'
import ModelSelectEmptyState from '@/components/model/ModelSelectEmptyState.vue'
import { computed, ref, reactive, onMounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { Plus, Refresh, Search } from '@element-plus/icons-vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import {
  LiquidGlassButton,
  LiquidGlassFilterBar,
  LiquidGlassInput,
  LiquidGlassPage,
  LiquidGlassSelect,
  LiquidGlassTable,
} from '@/components/common/liquid-glass'
import PageHeader from '@/components/common/PageHeader.vue'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import { useBizIndexStore } from '@/store/bizIndex'
import { createBizIndex, updateBizIndex, deleteBizIndex } from '@/api/bizIndex'
import { getModelInstances } from '@/api/model'
import { getScanProjects } from '@/api/scanProject'
import { canLoadModelCatalog } from '@/auth/modelCatalogAccess'
import type { BizIndex, BizIndexForm } from '@/types/bizIndex'
import type { ModelInstance } from '@/types/model'
import type { ScanProject } from '@/types/scanProject'
import { normalizeActiveModelInstances } from '@/utils/modelSelection'
import { usePlatformCan } from '@/auth/usePlatformCan'
import {
  hasPlatformGlobalPermissionGrant,
  PLATFORM_PERMISSION_KNOWLEDGE_WRITE,
  platformProjectPermissionScopes,
} from '@/auth/platformAccess'
import { platformSessionUser } from '@/auth/platformSession'
const { can } = usePlatformCan()
const canWriteKnowledge = computed(() => can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))

const router = useRouter()
const bizIndexStore = useBizIndexStore()

const keyword = ref('')
const projectFilter = ref('')
const currentPage = ref(1)
const pageSize = ref(20)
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
  const writable = platformProjectPermissionScopes(
    platformSessionUser.value?.permissionGrants,
    PLATFORM_PERMISSION_KNOWLEDGE_WRITE,
  )
  for (const code of writable) {
    if (!seen.has(code)) {
      seen.add(code)
      options.push({ code, label: code })
    }
  }
  return options
})

const filterProjectOptions = computed(() => {
  const seen = new Map<string, string>()
  for (const item of projectOptions.value) {
    seen.set(item.code, item.label)
  }
  for (const idx of bizIndexStore.bizIndexList) {
    const code = idx.projectCode?.trim()
    if (code && !seen.has(code)) {
      seen.set(code, code)
    }
  }
  return [...seen.entries()].map(([code, label]) => ({ code, label }))
})

// 索引数量有限，列表一次取回，筛选与分页都在前端完成。
const filteredIndexes = computed(() => {
  const term = keyword.value.trim().toLowerCase()
  return bizIndexStore.bizIndexList.filter(item => {
    if (projectFilter.value && (item.projectCode || '') !== projectFilter.value) return false
    if (!term) return true
    return [item.indexName, item.indexCode, item.sourceSystem, item.projectCode].some(value => value?.toLowerCase().includes(term))
  })
})

const pagedIndexes = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredIndexes.value.slice(start, start + pageSize.value)
})

const indexMetrics = computed<MetricStripItem[]>(() => {
  const list = bizIndexStore.bizIndexList
  const distinctProjects = new Set(list.map(item => item.projectCode?.trim()).filter(Boolean)).size
  return [
    { key: 'total', label: '索引', value: list.length },
    { key: 'records', label: '记录', value: list.reduce((sum, item) => sum + (item.recordCount ?? 0), 0) },
    { key: 'projects', label: '关联项目', value: distinctProjects },
  ]
})

watch([keyword, projectFilter], () => { currentPage.value = 1 })

function resetFilters() {
  keyword.value = ''
  projectFilter.value = ''
  currentPage.value = 1
}

const dialogVisible = ref(false)
const isEdit = ref(false)
const editingRecordCount = ref(0)
const submitLoading = ref(false)
const formRef = ref<FormInstance>()
const embeddingInstances = ref<ModelInstance[]>([])
const embeddingInstancesLoading = ref(false)
const embeddingInstancesLoadError = ref(false)

const form = reactive<BizIndexForm>({
  projectCode: '',
  indexCode: '',
  indexName: '',
  sourceSystem: '',
  textTemplate: '',
  fieldSchema: '',
  embeddingModelInstanceId: '',
  remark: '',
})

const formRules: FormRules = {
  indexCode: [
    { required: true, message: '请输入索引编码', trigger: 'blur' },
    {
      pattern: /^[a-zA-Z][a-zA-Z0-9_]{1,62}$/,
      message: '编码只能包含字母、数字和下划线，以字母开头',
      trigger: 'blur',
    },
  ],
  indexName: [{ required: true, message: '请输入索引名称', trigger: 'blur' }],
  sourceSystem: [{ required: true, message: '请输入来源系统标识', trigger: 'blur' }],
  textTemplate: [{ required: true, message: '请输入文本模板', trigger: 'blur' }],
  fieldSchema: [{ required: true, message: '请输入字段定义', trigger: 'blur' }],
  embeddingModelInstanceId: [{ required: true, message: '请选择 Embedding 模型实例', trigger: 'change' }],
}

function defaultProjectForCurrentUser(): string {
  const grants = platformSessionUser.value?.permissionGrants
  const hasGlobal = !grants || grants.length === 0
    || hasPlatformGlobalPermissionGrant(grants, PLATFORM_PERMISSION_KNOWLEDGE_WRITE)
  if (hasGlobal) return ''
  const projects = platformProjectPermissionScopes(grants, PLATFORM_PERMISSION_KNOWLEDGE_WRITE)
  return projects[0] || ''
}

function resetForm() {
  editingRecordCount.value = 0
  form.projectCode = defaultProjectForCurrentUser()
  form.indexCode = ''
  form.indexName = ''
  form.sourceSystem = ''
  form.textTemplate = ''
  form.fieldSchema = ''
  form.embeddingModelInstanceId = ''
  form.remark = ''
}

function openCreateDialog() {
  isEdit.value = false
  resetForm()
  void fetchProjects()
  dialogVisible.value = true
}

function openEditDialog(row: BizIndex) {
  isEdit.value = true
  editingRecordCount.value = row.recordCount ?? 0
  form.projectCode = row.projectCode || ''
  form.indexCode = row.indexCode
  form.indexName = row.indexName
  form.sourceSystem = row.sourceSystem
  form.textTemplate = row.textTemplate
  form.fieldSchema = row.fieldSchema
  form.embeddingModelInstanceId = row.embeddingModelInstanceId || ''
  form.remark = row.remark || ''
  void fetchProjects()
  dialogVisible.value = true
}

async function handleSubmit() {
  if (!formRef.value) return
  await formRef.value.validate()

  const payload: BizIndexForm = {
    ...form,
    projectCode: form.projectCode?.trim() || undefined,
  }
  submitLoading.value = true
  try {
    if (isEdit.value) {
      await updateBizIndex(form.indexCode, payload)
      ElMessage.success('更新成功')
    } else {
      await createBizIndex(payload)
      ElMessage.success('注册成功')
    }
    dialogVisible.value = false
    await bizIndexStore.fetchList()
  } finally {
    submitLoading.value = false
  }
}

async function handleDelete(indexCode: string) {
  try {
    await deleteBizIndex(indexCode)
    ElMessage.success('删除成功')
    await bizIndexStore.fetchList()
  } catch {
    // 错误已在拦截器中处理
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

async function fetchEmbeddingInstances() {
  if (!canLoadModelCatalog()) return
  embeddingInstancesLoading.value = true
  embeddingInstancesLoadError.value = false
  try {
    const { data } = await getModelInstances({ modelType: 'EMBEDDING' })
    embeddingInstances.value = normalizeActiveModelInstances(data, 'EMBEDDING')
  } catch {
    embeddingInstances.value = []
    embeddingInstancesLoadError.value = true
  } finally {
    embeddingInstancesLoading.value = false
  }
}

function handleEmbeddingSelectVisible(visible: boolean) {
  if (visible) void fetchEmbeddingInstances()
}

function handleProjectSelectVisible(visible: boolean) {
  if (visible && scanProjects.value.length === 0) void fetchProjects()
}

onMounted(() => {
  bizIndexStore.fetchList()
  void fetchProjects()
  void fetchEmbeddingInstances()
})
</script>

<style scoped lang="scss">
.workbench-list-surface :deep(.filter-bar__fields > .liquid-glass-control.index-filter.is-short) {
  flex: 1 1 150px;
  max-width: 210px;
}

.text-muted {
  color: var(--text-muted);
  font-size: 12px;
}

.form-tip {
  font-size: 12px;
  color: var(--text-muted);
  margin-top: 4px;
  line-height: 1.4;
}

// ── 日间模式覆盖 ──
:global([data-theme="light"]) {
  .form-tip {
    color: var(--text-disabled);
  }
}
</style>
