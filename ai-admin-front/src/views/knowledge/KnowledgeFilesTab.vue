<template>
  <div class="knowledge-files-tab">
    <KnowledgeImportHistory v-if="historyVisible" :kb-code="kbCode" :blocked="historyBlocked"
      @close="historyVisible = false" @resume="resumeFromHistory" />
    <DocumentImportJobCard
      :job="job"
      :title="jobTitle"
      :busy="jobActionLoading || commitInProgress"
      :client-error="jobClientError"
      :client-error-title="commitOutcomeUnknown ? '入库结果待确认' : '任务操作未完成'"
      :show-actions="!commitOutcomeUnknown && canWriteKnowledge"
      dismissible
      @refresh="resumeJob"
      @retry="handleRetryJob"
      @cancel="handleCancelJob"
      @dismiss="dismissJob"
    />

    <section v-if="job && (commitOutcomeUnknown || (job.status === 'PARSED' && !job.autoCommit))" class="import-review" aria-label="文档入库确认">
      <h3>{{ job.replaceFileId ? '核对重解析差异' : '确认文件入库' }}</h3>
      <p v-if="commitInProgress">正在等待文件入库完成，请勿重复提交。</p>
      <p v-else-if="commitOutcomeUnknown">入库结果尚未确认，请先检查任务状态。</p>
      <p v-else>解析已完成。确认后，这些内容将写入知识库并可供检索。</p>
      <template v-if="job.preview && !commitInProgress && !commitOutcomeUnknown">
        <div v-if="job.replaceFileId" class="replacement">
          <p v-if="diffBusy">正在读取已入库段落…</p>
          <p v-else-if="!prior" role="alert">无法核实当前版本。<el-button link @click="loadPrior">重试读取</el-button></p>
          <template v-else>
            <strong>现有 {{ prior.length }} 段，新增 {{ diff.added.length }} 段，移除 {{ diff.removed.length }} 段，原有 {{ diff.disabled.length }} 段已停用</strong>
            <p>按完整正文对比，切分变化也会算作增删。替换会清除原段落的人工修订和计数，产生新的文件 ID，所有新段落将启用。请检查引用旧文件的过滤条件。</p>
            <details v-for="group in reviewGroups" :key="group.label">
              <summary>{{ group.label }} · {{ group.rows.length }}</summary>
              <ol class="import-preview"><li v-for="(item, i) in group.rows" :key="i"><p>{{ item.content }}</p></li></ol>
            </details>
            <el-checkbox v-model="acknowledged">已核对差异，允许替换并启用所有新段落</el-checkbox>
          </template>
        </div>
        <p v-if="suspectCount" class="warning">有 {{ suspectCount }} 段包含汉字间空格。请核对断词，入库后可逐段修订。</p>
        <p>共 {{ job.preview.totalChunks }} 个段落<span v-if="job.preview.totalChunks > previewLimit">，当前展示前 {{ previewLimit }} 个</span>。</p>
        <ol class="import-preview">
          <li v-for="chunk in job.preview.chunks.slice(0, previewLimit)" :key="chunk.index">
            <span v-if="hasGap(chunk.content, chunk.elementType)" class="warning">疑似断词　</span>
            <strong v-if="chunk.sectionPath">{{ chunk.sectionPath }}</strong>
            <p>{{ chunk.content }}</p>
          </li>
        </ol>
        <el-button v-if="job.preview.chunks.length > previewLimit" @click="previewLimit += 20">显示更多段落</el-button>
      </template>
      <p v-else-if="!commitInProgress && !commitOutcomeUnknown">暂时无法显示解析内容，请重新读取预览后再确认。</p>
      <div v-if="!commitInProgress" class="import-review-actions">
        <el-button v-if="!job.preview && !commitOutcomeUnknown" :loading="jobActionLoading" @click="loadPreview">重新读取预览</el-button>
        <el-button v-if="commitOutcomeUnknown" :loading="jobActionLoading" @click="checkCommitStatus">检查任务状态</el-button>
        <el-button v-if="canWriteKnowledge && job.status === 'PARSED'" type="primary" :loading="jobActionLoading"
          :disabled="!job.preview || commitOutcomeUnknown || !reviewed" @click="handleCommitJob">{{ job.replaceFileId ? '确认替换' : '确认入库' }}</el-button>
      </div>
    </section>

    <div v-if="recoveryError && !job" role="alert" class="import-review">
      <p>{{ jobClientError }}</p>
      <el-button :loading="restoringJob" @click="restoreJob()">重新恢复任务</el-button>
    </div>

    <el-alert v-if="filesError" type="warning" title="文件列表未能更新" :closable="false">
      <el-button link @click="fetchFiles">重试</el-button>
    </el-alert>
    <LiquidGlassTable
      :empty="!visibleFiles.length"
      :total="filteredFiles.length" v-model:current-page="page" v-model:page-size="pageSize"
      :loading="filesLoading"
      :show-pagination="filteredFiles.length > 10"
      :empty-description="filesError ? '文件情况暂不可用' : keyword ? '没有匹配的文件，请更换关键词。' : '上传 TXT、Markdown、Word 或 PDF 等资料，核对解析预览后确认入库。'"
    >
      <template #toolbar>
        <div class="toolbar">
          <el-input v-model="keyword" :prefix-icon="Search" clearable placeholder="按文件名查找" aria-label="查找文件" />
          <div class="toolbar-hint">每段 {{ kb?.chunkSize || 500 }} 字 · 重叠 {{ kb?.chunkOverlap ?? 50 }} 字</div>
          <LiquidGlassButton @click="historyVisible = true">导入历史</LiquidGlassButton>
          <LiquidGlassButton v-if="fileList.length" @click="emit('verify')">验证检索</LiquidGlassButton>
          <el-upload
            v-if="canWriteKnowledge"
            :auto-upload="false"
            :show-file-list="false"
            :accept="acceptTypes"
            :disabled="uploading || jobInProgress || restoringJob || recoveryError"
            :on-change="handleUploadChange"
          >
            <LiquidGlassButton type="primary" :icon="Upload" :loading="uploading" :disabled="jobInProgress || restoringJob || recoveryError">上传文件</LiquidGlassButton>
          </el-upload>
        </div>
      </template>
      <el-table :data="visibleFiles" row-key="fileId" stripe empty-text=" ">
        <el-table-column prop="fileName" label="文件名" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button link type="primary" @click="emit('inspect', row)">{{ row.fileName }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="解析器" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ documentProviderLabel(row.parseProvider) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用 / 总段落" width="124" align="center">
          <template #default="{ row }">{{ row.activeChunkCount ?? '—' }} / {{ row.chunkCount }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <StatusTag :label="fileStatusText(row)" :tone="fileStatusTone(row)" />
          </template>
        </el-table-column>
        <el-table-column prop="createTime" label="上传时间" width="180" :formatter="formatTableDateTime" />
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link size="small" @click="router.push(`/knowledge/${kbCode}/file/${row.fileId}`)">
              文件详情
            </el-button>
            <el-button
              v-if="canWriteKnowledge"
              type="warning"
              link
              size="small"
              :loading="reparsingId === row.fileId || isReparsingFile(row.fileId)"
              :disabled="jobInProgress || !!reparsingId || uploading || restoringJob || recoveryError"
              @click="handleReparse(row)"
            >
              重新解析
            </el-button>
            <el-popconfirm v-if="canWriteKnowledge && !isReparsingFile(row.fileId)" title="确定删除该文件及其段落和向量？" @confirm="handleDelete(row)">
              <template #reference><el-button type="danger" link size="small">删除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </LiquidGlassTable>
  </div>
</template>

<script setup lang="ts">
import { formatTableDateTime } from '@/utils/dateTime'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { UploadFile } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Upload, Search } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassTable } from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import KnowledgeImportHistory from './KnowledgeImportHistory.vue'
import DocumentImportJobCard from '@/components/DocumentImportJobCard.vue'
import type { StatusTone } from '@/components/common/glassWorkbench'
import { deleteFile, getKbFiles, getFileChunks, reparseFile } from '@/api/knowledge'
import {
  cancelDocumentImportJob,
  commitDocumentImportJob,
  getDocumentImportJob,
  retryDocumentImportJob,
  submitDocumentImportJob,
} from '@/api/import'
import { hasGap, compareImport, type EvidenceTarget } from './knowledgeQuality'
import type { ChunkDetail, FileInfo, KnowledgeBase } from '@/types/knowledge'
import type { DocumentImportJob } from '@/types/import'
import { isSupportedFile } from '@/utils'
import {
  documentProviderLabel,
  isAbortError,
  isDocumentJobTerminal,
  pollDocumentImportJob,
  validateDocumentFileSize,
} from '@/utils/documentImport'
import { chunkStrategyForSplitType } from './knowledgeDetailModel'
import { usePlatformCan } from '@/auth/usePlatformCan'
import { PLATFORM_PERMISSION_KNOWLEDGE_WRITE } from '@/auth/platformAccess'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
const { can } = usePlatformCan()
const canWriteKnowledge = computed(() => props.kb?.scope === 'RESOURCE'
  ? !!props.kb.resourceActions?.includes('WRITE') : can(PLATFORM_PERMISSION_KNOWLEDGE_WRITE))

const props = withDefaults(defineProps<{
  kbCode: string
  kb: KnowledgeBase | null
  workJob?: string
  active?: boolean
}>(), { active: true })

const emit = defineEmits<{
  changed: []
  inspect: [target: EvidenceTarget]
  verify: []
}>()

const router = useRouter()
const acceptTypes = '.txt,.md,.markdown,.csv,.doc,.docx,.pdf,.pptx,.xlsx,.png,.jpg,.jpeg,.tif,.tiff,.bmp,.webp'

const fileList = ref<FileInfo[]>([])
const filesError = ref(false)
const keyword = ref('')
const page = ref(1)
const pageSize = ref(10)
const filteredFiles = computed(() => fileList.value.filter(row => row.fileName.toLowerCase().includes(keyword.value.trim().toLowerCase())))
const visibleFiles = computed(() => filteredFiles.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
watch([keyword, pageSize], () => { page.value = 1 })
watch(filteredFiles, rows => { page.value = Math.min(page.value, Math.max(1, Math.ceil(rows.length / pageSize.value))) })
const filesLoading = ref(false)
const uploading = ref(false)
const reparsingId = ref<string | null>(null)
const job = ref<DocumentImportJob | null>(null)
const jobKind = ref<'upload' | 'reparse'>('upload')
const jobActionLoading = ref(false)
const jobClientError = ref('')
const commitOutcomeUnknown = ref(false)
const commitInProgress = ref(false)
const restoringJob = ref(true)
const recoveryError = ref(false)
const previewLimit = ref(20)
const pollingController = ref<AbortController | null>(null)
let reviewGeneration = 0
let ownerGeneration = 0
let disposed = false
watch([() => props.active, platformSessionId], () => { reviewGeneration += 1 }, { flush: 'sync' })

const prior = ref<ChunkDetail[] | null>(null)
const acknowledged = ref(false)
const diffBusy = ref(false)
const diff = computed(() => compareImport(prior.value || [], job.value?.preview?.chunks || []))
const reviewGroups = computed(() => [
  { label: '可能恢复的停用内容', rows: diff.value.disabled },
  { label: '将移除的正文', rows: diff.value.removed },
  { label: '将增加的正文', rows: diff.value.added },
].filter(group => group.rows.length))
const suspectCount = computed(() => job.value?.preview?.chunks.filter(row => hasGap(row.content, row.elementType)).length || 0)
const reviewed = computed(() => !job.value?.replaceFileId || (!!prior.value && acknowledged.value && !diffBusy.value))
let diffGeneration = 0
function revision(rows: ChunkDetail[]) {
  return JSON.stringify(rows.map(row => [row.id, row.content, row.enabled, row.title, row.vectorId]))
}
async function loadPrior() {
  const id = ++diffGeneration
  const previous = job.value?.replaceFileId
  prior.value = null
  acknowledged.value = false
  diffBusy.value = false
  if (!previous || !job.value?.preview || job.value.status !== 'PARSED') return
  diffBusy.value = true
  try {
    const { data } = await getFileChunks(previous)
    if (id === diffGeneration && Array.isArray(data)) prior.value = data
  } catch {
    if (id === diffGeneration) prior.value = null
  } finally {
    if (id === diffGeneration) diffBusy.value = false
  }
}
watch(() => [job.value?.jobId, job.value?.replaceFileId, job.value?.preview], loadPrior)
const jobInProgress = computed(() => !!job.value && !isDocumentJobTerminal(job.value.status))
const historyVisible = ref(false)
const historyBlocked = computed(() => jobInProgress.value || restoringJob.value || commitOutcomeUnknown.value
  || jobActionLoading.value || uploading.value || !!reparsingId.value)
const jobTitle = computed(() => jobKind.value === 'reparse' ? '重新解析' : '上传文件')

function fileStatusText(file: FileInfo) {
  if (file.status === 0) return '处理中'
  if (file.status === 2) return '失败'
  if (file.status !== 1) return '未知'
  if (file.activeChunkCount == null) return '已入库'
  if (!file.chunkCount) return '无段落'
  return file.activeChunkCount === 0 ? '全部停用' : '可检索'
}

function fileStatusTone(file: FileInfo): StatusTone {
  if (file.status === 2) return 'danger'
  if (file.status === 0 || file.activeChunkCount === 0) return 'warning'
  return file.status === 1 && file.activeChunkCount ? 'success' : 'info'
}

let fileGeneration = 0
async function fetchFiles() {
  const id = ++fileGeneration
  filesLoading.value = true
  try {
    const { data } = await getKbFiles(props.kbCode)
    if (id !== fileGeneration || disposed) return
    if (!Array.isArray(data)) throw new Error('文件列表无效')
    fileList.value = data
    filesError.value = false
  } catch {
    if (id === fileGeneration && !disposed) filesError.value = true
  } finally {
    if (id === fileGeneration && !disposed) filesLoading.value = false
  }
}

async function handleUploadChange(uploadFile: UploadFile) {
  const owner = ownerGeneration
  if (restoringJob.value || recoveryError.value) return
  const file = uploadFile.raw
  if (!file) return
  if (!isSupportedFile(file.name)) {
    ElMessage.warning('不支持的文件格式，请上传文本、Office、PDF 或图片/扫描件')
    return
  }
  const sizeError = validateDocumentFileSize(file)
  if (sizeError) {
    ElMessage.warning(sizeError)
    return
  }
  uploading.value = true
  jobClientError.value = ''
  try {
    const { data } = await submitDocumentImportJob({
      file,
      knowledgeBaseCode: props.kbCode,
      chunkStrategy: chunkStrategyForSplitType(props.kb?.splitType),
      chunkSize: props.kb?.chunkSize || 500,
      chunkOverlap: props.kb?.chunkOverlap ?? 50,
    })
    if (owner !== ownerGeneration) return
    jobKind.value = 'upload'
    setJob(data)
    uploading.value = false
    await trackJob(data)
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) jobClientError.value = errorMessage(error, '上传失败')
  } finally {
    if (owner === ownerGeneration) uploading.value = false
  }
}

async function handleReparse(row: FileInfo) {
  const owner = ownerGeneration
  if (jobInProgress.value) {
    ElMessage.warning('请先等待当前任务完成或取消该任务')
    return
  }
  reparsingId.value = row.fileId
  jobClientError.value = ''
  try {
    const { data } = await reparseFile(row.fileId)
    if (owner !== ownerGeneration) return
    jobKind.value = 'reparse'
    setJob(data)
    await trackJob(data)
  } finally {
    if (owner === ownerGeneration) reparsingId.value = null
  }
}

async function handleRetryJob() {
  const owner = ownerGeneration
  const current = job.value
  if (!current) return
  jobActionLoading.value = true
  jobClientError.value = ''
  stopPolling()
  try {
    const { data } = await retryDocumentImportJob(current.jobId)
    if (owner !== ownerGeneration) return
    setJob(data)
    jobActionLoading.value = false
    await trackJob(data)
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) jobClientError.value = errorMessage(error, '重试失败')
  } finally {
    if (owner === ownerGeneration) jobActionLoading.value = false
  }
}

async function loadPreview() {
  const owner = ownerGeneration
  const current = job.value
  if (!current || current.status !== 'PARSED') return
  jobActionLoading.value = true
  jobClientError.value = ''
  try {
    const refreshed = await fetchJob(current.jobId, true)
    if (owner !== ownerGeneration) return
    if (disposed || job.value?.jobId !== current.jobId) return
    setJob(refreshed)
    if (refreshed.status === 'PARSED' && !refreshed.preview) {
      jobClientError.value = '无法读取解析预览，请稍后重试。'
    }
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) jobClientError.value = errorMessage(error, '无法读取解析预览')
  } finally {
    if (owner === ownerGeneration) jobActionLoading.value = false
  }
}

async function handleCommitJob() {
  const owner = ownerGeneration
  const current = job.value
  if (!reviewed.value || !canWriteKnowledge.value || !current?.preview || current.knowledgeBaseCode !== props.kbCode || current.status !== 'PARSED' || commitOutcomeUnknown.value || jobActionLoading.value) return
  jobActionLoading.value = true
  jobClientError.value = ''
  const generation = reviewGeneration
  let commitSent = false
  try {
    if (current.replaceFileId) {
      const { data } = await getFileChunks(current.replaceFileId)
      if (disposed || generation !== reviewGeneration || !props.active || current.jobId !== job.value?.jobId) return
      if (!prior.value || revision(data) !== revision(prior.value)) {
        prior.value = data
        acknowledged.value = false
        jobClientError.value = '原段落已发生变化，请重新核对差异。'
        return
      }
    }
    const refreshed = await fetchJob(current.jobId, true)
    if (disposed || !props.active || generation !== reviewGeneration || !canWriteKnowledge.value
      || job.value?.jobId !== current.jobId || props.kbCode !== current.knowledgeBaseCode) return
    if (refreshed.status !== 'PARSED' || refreshed.fileId !== current.fileId
      || refreshed.replaceFileId !== current.replaceFileId
      || refreshed.knowledgeBaseCode !== current.knowledgeBaseCode
      || JSON.stringify(refreshed.preview) !== JSON.stringify(current.preview)) {
      setJob(refreshed)
      jobClientError.value = '文件状态或解析结果已变化，请核对后重新确认。'
      return
    }
    commitInProgress.value = true
    // Persist uncertainty before sending: a refresh or lost response must not invite a duplicate commit.
    commitOutcomeUnknown.value = true
    storeJob(current.jobId)
    commitSent = true
    const { data } = await commitDocumentImportJob(current.jobId)
    if (owner !== ownerGeneration) return
    if (job.value?.jobId !== current.jobId) return
    setJob(data)
    jobActionLoading.value = false
    await trackJob(data, true)
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) {
      if (commitSent) {
        const status = (error as { response?: { status?: number } })?.response?.status
        if (status === 401 || status === 403) {
          commitOutcomeUnknown.value = false
          storeJob(current.jobId)
          jobClientError.value = '当前账号没有入库权限或登录已失效，请检查账号权限后重试。'
        } else {
          commitOutcomeUnknown.value = true
          jobClientError.value = '入库结果未确认，请检查任务状态，不要重复提交。'
        }
      } else {
        jobClientError.value = errorMessage(error, '无法核对解析结果，请稍后重试。')
      }
    }
  } finally {
    if (owner === ownerGeneration) jobActionLoading.value = false
    if (owner === ownerGeneration) commitInProgress.value = false
  }
}

async function checkCommitStatus() {
  const owner = ownerGeneration
  const current = job.value
  if (!current) return
  jobActionLoading.value = true
  try {
    const refreshed = await fetchJob(current.jobId, false)
    if (owner !== ownerGeneration) return
    if (job.value?.jobId !== current.jobId) return
    if (refreshed.status !== 'PARSED') {
      if (isDocumentJobTerminal(refreshed.status)) commitOutcomeUnknown.value = false
      jobClientError.value = ''
      setJob(refreshed)
      commitInProgress.value = !isDocumentJobTerminal(refreshed.status)
      await trackJob(refreshed, true)
    } else {
      setJob(refreshed)
      jobClientError.value = '入库结果仍未确认，请稍后再次检查任务状态。'
    }
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) jobClientError.value = '无法检查入库状态，请稍后重试。'
  } finally {
    if (owner === ownerGeneration) jobActionLoading.value = false
    if (owner === ownerGeneration) commitInProgress.value = false
  }
}

async function handleCancelJob() {
  const owner = ownerGeneration
  const current = job.value
  if (!current) return
  try {
    await ElMessageBox.confirm(
      `确认取消“${current.fileName}”的${jobTitle.value}任务？已在线的文件不会被删除。`,
      '取消任务',
      { confirmButtonText: '确认取消', cancelButtonText: '继续处理', type: 'warning' },
    )
  } catch {
    return
  }
  if (owner !== ownerGeneration || job.value !== current) return
  jobActionLoading.value = true
  stopPolling()
  try {
    await cancelDocumentImportJob(current.jobId)
    if (owner !== ownerGeneration) return
    job.value = { ...current, status: 'CANCELLED', stage: 'CANCELLED' }
    clearStoredJob()
    ElMessage.success('任务已取消')
  } catch (error) {
    if (owner !== ownerGeneration) return
    jobClientError.value = errorMessage(error, '无法取消任务')
  } finally {
    if (owner === ownerGeneration) jobActionLoading.value = false
  }
}

function resumeJob() {
  if (!job.value) return
  jobClientError.value = ''
  void trackJob(job.value)
}

function dismissJob() {
  stopPolling()
  job.value = null
  commitOutcomeUnknown.value = false
  jobClientError.value = ''
  clearStoredJob()
}

async function trackJob(current: DocumentImportJob, waitForCommit = false) {
  const owner = ownerGeneration
  if (disposed) return
  stopPolling()
  const controller = new AbortController()
  pollingController.value = controller
  try {
    const result = await pollDocumentImportJob({
      jobId: current.jobId,
      fetchJob,
      signal: controller.signal,
      stopWhen: (candidate) => candidate.status === 'COMPLETED' || (!waitForCommit && candidate.status === 'PARSED' && !candidate.autoCommit),
      onUpdate: next => { if (owner === ownerGeneration && !controller.signal.aborted) setJob(next) },
    })
    if (owner !== ownerGeneration) return
    setJob(result)
    if (result.status === 'PARSED' && !result.autoCommit && !waitForCommit) {
      await loadPreview()
    } else if (result.status === 'COMPLETED') {
      commitOutcomeUnknown.value = false
      ElMessage.success(jobKind.value === 'reparse' ? '文件已重新解析并替换' : '文件已入库，可以检索了')
      await fetchFiles()
    if (owner !== ownerGeneration) return
      emit('changed')
    } else if (result.status === 'FAILED') {
      commitOutcomeUnknown.value = false
      setJob(result)
      ElMessage.error(result.errorMessage || `处理失败（${result.errorCode || 'FAILED'}）`)
    } else if (result.status === 'CANCELLED') {
      commitOutcomeUnknown.value = false
    }
  } catch (error) {
    if (owner !== ownerGeneration) return
    if (!isAbortError(error)) {
      if (waitForCommit) {
        commitOutcomeUnknown.value = true
        jobClientError.value = '入库结果未确认，请检查任务状态，不要重复提交。'
      } else {
        jobClientError.value = errorMessage(error, '无法刷新任务进度')
      }
    }
  } finally {
    if (pollingController.value === controller) pollingController.value = null
  }
}

async function fetchJob(jobId: string, includePreview: boolean): Promise<DocumentImportJob> {
  const { data } = await getDocumentImportJob(jobId, includePreview)
  return data
}

function setJob(current: DocumentImportJob) {
  if (job.value?.jobId !== current.jobId) previewLimit.value = 20
  job.value = current
  if (current.status === 'COMPLETED' || current.status === 'CANCELLED') clearStoredJob()
  else storeJob(current.jobId)
}

function isReparsingFile(fileId: string): boolean {
  return jobInProgress.value && job.value?.replaceFileId === fileId
}

async function handleDelete(row: FileInfo) {
  await deleteFile(row.fileId)
  ElMessage.success('文件已删除')
  await fetchFiles()
  emit('changed')
}

function stopPolling() {
  pollingController.value?.abort()
  pollingController.value = null
}

function storageKey() {
  const id = platformSessionUser.value?.userId
  return id && props.kbCode ? `reachai:knowledge:file-job:${id}:${props.kbCode}` : null
}

function storeJob(jobId: string) {
  try {
    const key = storageKey()
    if (key) window.sessionStorage.setItem(key, `${jobKind.value}:${jobId}${commitOutcomeUnknown.value ? ':unknown' : ''}`)
  } catch {
    // Server-side job state stays authoritative.
  }
}

function clearStoredJob() {
  try {
    const key = storageKey()
    if (key) window.sessionStorage.removeItem(key)
  } catch {
    // Ignore unavailable browser storage.
  }
}

async function resumeFromHistory(item: DocumentImportJob) {
  if (item.knowledgeBaseCode !== props.kbCode || historyBlocked.value || !props.active) return
  historyVisible.value = false
  await restoreJob(item)
}

async function restoreJob(selected?: DocumentImportJob) {
  const owner = ownerGeneration
  restoringJob.value = true
  recoveryError.value = false
  let stored = ''
  try {
    const key = storageKey()
    if (key) stored = window.sessionStorage.getItem(key) || ''
  } catch {
    // An explicit, server-authorized task can still be opened without local storage.
  }
  const requested = selected?.jobId || props.workJob
  if (requested && stored.split(':')[1] !== requested) {
    if (stored.endsWith(':unknown')) {
      jobClientError.value = '当前知识库还有一项入库结果未确认，请先从资料管理核对该任务。'
      recoveryError.value = true
      restoringJob.value = false
      return
    }
    stored = (selected?.replaceFileId ? 'reparse:' : 'upload:') + requested
  }
  const [kind, jobId, commitState] = stored.split(':')
  if (!jobId) {
    restoringJob.value = false
    return
  }
  try {
    const current = await fetchJob(jobId, false)
    if (owner !== ownerGeneration) return
    if (disposed) return
    if (current.jobId !== jobId || current.knowledgeBaseCode !== props.kbCode) {
      if (!requested) clearStoredJob()
      recoveryError.value = true
      jobClientError.value = '任务不属于当前知识库，请重新打开对应知识库。'
      return
    }
    jobKind.value = current.replaceFileId || kind === 'reparse' ? 'reparse' : 'upload'
    jobClientError.value = ''
    commitOutcomeUnknown.value = commitState === 'unknown' && !isDocumentJobTerminal(current.status)
    reviewGeneration++
    setJob(current)
    if (commitOutcomeUnknown.value && current.status === 'PARSED') {
      jobClientError.value = '入库结果未确认，请检查任务状态，不要重复提交。'
    } else if (!isDocumentJobTerminal(current.status)) {
      await trackJob(current, commitOutcomeUnknown.value)
    }
  } catch (error) {
    if (owner !== ownerGeneration) return
    recoveryError.value = true
    jobClientError.value = errorMessage(error, '无法恢复任务进度')
  } finally {
    if (owner === ownerGeneration) restoringJob.value = false
  }
}

function errorMessage(error: unknown, fallback: string): string {
  return error instanceof Error && error.message ? error.message : fallback
}

defineExpose({ fetchFiles })

onMounted(fetchFiles)
onMounted(() => restoreJob())
watch([platformSessionId, storageKey], () => {
  ownerGeneration++
  reviewGeneration++
  diffGeneration++
  fileGeneration++
  stopPolling()
  job.value = null
  fileList.value = []
  prior.value = null
  jobClientError.value = ''
  uploading.value = historyVisible.value = acknowledged.value = false
  reparsingId.value = null
  recoveryError.value = jobActionLoading.value = commitInProgress.value = commitOutcomeUnknown.value = false
  restoringJob.value = filesLoading.value = false
  if (platformSessionUser.value && platformSessionId.value) {
    void fetchFiles()
    void restoreJob()
  }
}, { flush: 'sync' })
onBeforeUnmount(() => { disposed = true; ownerGeneration++; reviewGeneration++; stopPolling() })
</script>

<style scoped lang="scss">
.knowledge-files-tab {
  display: grid;
  gap: var(--layout-section-gap);
}

.import-review {
  padding: var(--layout-section-gap);
  border: 1px solid var(--border-glass);
  border-radius: var(--el-border-radius-base);
  background: var(--bg-tertiary);
}

.import-review h3 { margin: 0 0 8px; }
.import-review p { color: var(--text-secondary); line-height: 1.6; }
.import-preview { max-height: 320px; overflow: auto; padding-left: 24px; }
.import-preview p { white-space: pre-wrap; overflow-wrap: anywhere; }
.import-review-actions { display: flex; flex-wrap: wrap; gap: 8px; }

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.toolbar :deep(.el-input) { max-width: 320px; }
.toolbar { flex-wrap: wrap; }
.warning, .replacement strong { color: var(--status-warning); }
.replacement { padding-bottom: 12px; border-bottom: 1px solid var(--border-subtle); }
.replacement details { padding-block: 6px; }
.replacement summary { cursor: pointer; }
.toolbar-hint {
  flex: 1;
  min-width: 155px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-secondary);
}

@media (max-width: 640px) {
  .toolbar {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
