<template>
  <LiquidGlassPage class="file-detail-page">
    <PageHeader
      variant="entity"
      presentation="plain"
      action-presentation="inline"
      domain="knowledge"
      :title="fileInfo?.fileName || '文档段落运营'"
    >
      <template #leading>
        <LiquidGlassButton source="wallpaper" circle :icon="ArrowLeft" aria-label="返回知识库详情" title="返回知识库详情" @click="router.push(`/knowledge/${kbCode}`)" />
      </template>
      <template #tags>
        <el-tag effect="plain" size="small">{{ fileId }}</el-tag>
        <el-tag v-if="fileInfo" effect="plain" size="small">
          {{ documentProviderLabel(fileInfo.parseProvider) }}
        </el-tag>
        <el-tag v-if="fileInfo?.parseProviderVersion" effect="plain" size="small" type="info">
          {{ fileInfo.parseProviderVersion }}
        </el-tag>
      </template>
      <template #meta>
        <MetricStrip presentation="inline" source="wallpaper" :items="fileMetaItems" aria-label="文件概览" />
      </template>
      <template #actions>
        <el-tooltip content="刷新文档段落" placement="top">
          <LiquidGlassButton source="wallpaper" circle :icon="Refresh" :loading="loading" aria-label="刷新文档段落" @click="fetchChunks" />
        </el-tooltip>
      </template>
    </PageHeader>

    <LiquidGlassTable
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :total="filteredChunks.length"
      :loading="loading"
      :empty="!loading && filteredChunks.length === 0"
      :empty-description="keyword || enabledFilter !== 'all' ? '没有匹配的段落' : '这个文件还没有段落'"
      pagination-label="段落分页"
    >
      <template #toolbar>
        <div class="toolbar">
          <LiquidGlassInput v-model="keyword" class="search-input" :prefix-icon="Search" clearable placeholder="搜索段落内容或标题" aria-label="搜索段落" />
          <el-segmented v-model="enabledFilter" :options="filterOptions" />
        </div>
      </template>
      <el-table :data="pagedChunks" stripe style="width: 100%">
        <el-table-column prop="chunkIndex" label="#" width="72" align="center" />
        <el-table-column label="段落" min-width="460">
          <template #default="{ row }">
            <div class="chunk-title">{{ row.title || `段落 ${row.chunkIndex}` }}</div>
            <div v-if="row.elementType || row.sectionPath || chunkSourceLabel(row)" class="chunk-source">
              <el-tag v-if="row.elementType" size="small" effect="plain">
                {{ documentElementLabel(row.elementType) }}
              </el-tag>
              <span v-if="row.sectionPath" class="source-section">{{ row.sectionPath }}</span>
              <span v-if="chunkSourceLabel(row)">{{ chunkSourceLabel(row) }}</span>
              <el-tag v-if="hasGap(row.content, row.elementType)" size="small" type="warning" effect="plain">
                疑似断词
              </el-tag>
            </div>
            <div class="chunk-content">
              {{ expandedIds.has(row.id) ? row.content : truncate(row.content, 220) }}
              <el-button v-if="row.content?.length > 220" type="primary" link size="small" @click="toggleExpand(row.id)">
                {{ expandedIds.has(row.id) ? '收起' : '展开' }}
              </el-button>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="length" label="长度" width="90" align="center" />
        <el-table-column prop="hitCount" label="命中" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ row.hitCount ?? 0 }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110" align="center">
          <template #default="{ row }">
            <el-switch
              :model-value="row.enabled !== 0"
              :disabled="!canWriteKnowledge || togglingId === row.id"
              :loading="togglingId === row.id"
              @change="(val: boolean) => handleToggle(row, val)"
            />
          </template>
        </el-table-column>
        <el-table-column label="向量" width="160" align="center">
          <template #default="{ row }">
            <el-button v-if="canWriteKnowledge" type="primary" link size="small" :loading="reembeddingId === row.id" @click="handleReembed(row)">
              重建向量
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button v-if="canWriteKnowledge" type="primary" link size="small" @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>

    <AppDialog v-model="editVisible" title="编辑段落" width="720px">
      <el-form :model="editForm" label-width="80px">
        <el-form-item label="标题">
          <el-input v-model="editForm.title" placeholder="可选，用于运营识别" />
        </el-form-item>
        <el-form-item label="内容">
          <el-input v-model="editForm.content" type="textarea" :rows="10" />
          <div v-if="hasGap(editForm.content, editingElementType)" class="chunk-gap-suggestion">
            <span>检测到汉字间空格，请核对专名与分隔符。</span>
            <el-button link type="primary" :disabled="saving" @click="editForm.content = joinHanGaps(editForm.content)">
              合并断词
            </el-button>
          </div>
          <div class="chunk-edit-hint">修改正文后保存会自动重建该段落的语义向量。</div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editEnabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <LiquidGlassButton @click="editVisible = false">取消</LiquidGlassButton>
        <LiquidGlassButton type="primary" :loading="saving" @click="handleSave">保存</LiquidGlassButton>
      </template>
    </AppDialog>
  </LiquidGlassPage>
</template>

<script setup lang="ts">
import AppDialog from '@/components/common/AppDialog.vue'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft, Refresh, Search } from '@element-plus/icons-vue'
import PageHeader from '@/components/common/PageHeader.vue'
import MetricStrip from '@/components/common/MetricStrip.vue'
import type { MetricStripItem } from '@/components/common/glassWorkbench'
import { LiquidGlassButton, LiquidGlassInput, LiquidGlassPage, LiquidGlassTable } from '@/components/common/liquid-glass'
import { getKnowledgeBase, getFileChunks, getKbFiles, reembedChunk, updateChunk } from '@/api/knowledge'
import type { ChunkDetail, FileInfo, KnowledgeBase } from '@/types/knowledge'
import { formatFileSize } from '@/utils'
import {
  documentElementLabel,
  documentProviderLabel,
  formatDocumentSourceLocator,
} from '@/utils/documentImport'
import { hasGap, joinHanGaps } from './knowledge/knowledgeQuality'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_KNOWLEDGE_WRITE } from '@/auth/platformAccess'
const { can } = usePlatformCan()
const base = ref<KnowledgeBase>()
const canWriteKnowledge = computed(() => {
  const kb = base.value
  if (!kb || kb.code !== kbCode || !fileInfo.value || kb.id <= 0 || !Number.isSafeInteger(kb.id)) return false
  return kb.scope === 'RESOURCE' ? kb.resourceActions?.includes('WRITE') === true
    : ['PROJECT', 'WORKSPACE', 'SHARED'].includes(kb.scope) && can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE)
})

const route = useRoute()
const router = useRouter()
const kbCode = route.params.code as string
const fileId = route.params.fileId as string

const chunkList = ref<ChunkDetail[]>([])
const fileInfo = ref<FileInfo | null>(null)
const loading = ref(false)
const saving = ref(false)
const togglingId = ref<number | null>(null)
const reembeddingId = ref<number | null>(null)
const expandedIds = ref<Set<number>>(new Set())
const keyword = ref('')
const enabledFilter = ref<'all' | 'enabled' | 'disabled'>('all')
const editVisible = ref(false)
const editingChunk = ref<ChunkDetail | null>(null)
const editEnabled = ref(true)
const editForm = reactive({ title: '', content: '' })
const editingElementType = computed(() => editingChunk.value?.elementType)

const filterOptions = [
  { label: '全部', value: 'all' },
  { label: '启用', value: 'enabled' },
  { label: '停用', value: 'disabled' },
]

const enabledCount = computed(() => chunkList.value.filter((item) => item.enabled !== 0).length)

const fileMetaItems = computed<MetricStripItem[]>(() => [
  { key: 'type', label: '格式', value: fileInfo.value?.fileType?.toUpperCase() || '—' },
  { key: 'size', label: '大小', value: fileInfo.value ? formatFileSize(fileInfo.value.fileSize) : '—' },
  { key: 'chunks', label: '段落', value: chunkList.value.length },
  { key: 'enabled', label: '启用', value: enabledCount.value, tone: 'success' },
])

const filteredChunks = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return chunkList.value.filter((item) => {
    if (enabledFilter.value === 'enabled' && item.enabled === 0) return false
    if (enabledFilter.value === 'disabled' && item.enabled !== 0) return false
    if (!kw) return true
    return `${item.title || ''} ${item.content || ''}`.toLowerCase().includes(kw)
  })
})

const currentPage = ref(1)
const pageSize = ref(20)
const pagedChunks = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredChunks.value.slice(start, start + pageSize.value)
})
watch([keyword, enabledFilter], () => { currentPage.value = 1 })

function truncate(text: string, maxLen: number): string {
  if (!text) return ''
  return text.length > maxLen ? `${text.slice(0, maxLen)}...` : text
}

function toggleExpand(id: number) {
  expandedIds.value.has(id) ? expandedIds.value.delete(id) : expandedIds.value.add(id)
  expandedIds.value = new Set(expandedIds.value)
}

async function fetchChunks() {
  loading.value = true
  base.value = undefined
  try {
    const [filesResponse, chunksResponse, knowledge] = await Promise.all([
      getKbFiles(kbCode),
      getFileChunks(fileId),
      getKnowledgeBase(kbCode),
    ])
    base.value = knowledge.data
    const files = Array.isArray(filesResponse.data) ? filesResponse.data : []
    fileInfo.value = files.find((item) => item.fileId === fileId) || null
    chunkList.value = Array.isArray(chunksResponse.data) ? chunksResponse.data : []
  } finally {
    loading.value = false
  }
}

function chunkSourceLabel(row: ChunkDetail): string {
  return formatDocumentSourceLocator(row.sourceLocatorJson)
}

function observedVersion(row: ChunkDetail) {
  return {
    expectedVectorId: row.vectorId ?? '',
    expectedTitle: row.title ?? '',
    expectedEnabled: row.enabled,
  }
}

function openEdit(row: ChunkDetail) {
  if (!canWriteKnowledge.value) return
  editingChunk.value = { ...row }
  editForm.title = row.title || ''
  editForm.content = row.content || ''
  editEnabled.value = row.enabled !== 0
  editVisible.value = true
}

async function handleSave() {
  if (!canWriteKnowledge.value) return
  const previous = editingChunk.value
  if (!previous || !editForm.content.trim()) {
    ElMessage.warning('段落内容不能为空')
    return
  }
  saving.value = true
  try {
    await updateChunk(fileId, previous.id, {
      ...observedVersion(previous),
      title: editForm.title,
      content: editForm.content,
      enabled: editEnabled.value ? 1 : 0,
    })
    ElMessage.success('段落已保存')
    editVisible.value = false
    await fetchChunks()
  } finally {
    saving.value = false
  }
}

async function handleToggle(row: ChunkDetail, val: boolean) {
  if (!canWriteKnowledge.value) return
  togglingId.value = row.id
  try {
    const { data } = await updateChunk(fileId, row.id, { ...observedVersion(row), enabled: val ? 1 : 0 })
    Object.assign(row, data)
  } finally {
    togglingId.value = null
  }
}

async function handleReembed(row: ChunkDetail) {
  if (!canWriteKnowledge.value) return
  reembeddingId.value = row.id
  try {
    await reembedChunk(fileId, row.id)
    await fetchChunks()
    ElMessage.success('向量已重建')
  } finally {
    reembeddingId.value = null
  }
}

onMounted(fetchChunks)
</script>

<style scoped lang="scss">
.toolbar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 10px;
}

.search-input {
  flex: 1 1 240px;
  max-width: 420px;
}

.chunk-title {
  margin-bottom: 6px;
  font-weight: 600;
  color: var(--text-primary);
}

.chunk-content {
  font-size: 13px;
  line-height: 1.65;
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
}

.chunk-source {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--text-muted);
}

.source-section {
  font-weight: 600;
  color: var(--text-secondary);
}

.chunk-edit-hint {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-muted);
}

.chunk-gap-suggestion {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--status-warning);
}
</style>
