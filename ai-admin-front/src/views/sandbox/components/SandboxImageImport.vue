<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElIcon } from 'element-plus'
import { FolderOpened, UploadFilled } from '@element-plus/icons-vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import { controlRequest } from '@/api/request'
import { formatSandboxImageRef } from '../sandboxModel'

interface ImportStatus {
  enabled: boolean
  reason: string
  maxBytes: number
}

interface ImportResult {
  image: string
}

const DEFAULT_MAX_BYTES = 4 * 1024 * 1024 * 1024

const emit = defineEmits<{
  (e: 'imported', image: string): void
}>()

const loading = ref(true)
const uploading = ref(false)
const dragging = ref(false)
const progress = ref(0)
const status = ref<ImportStatus>({ enabled: false, reason: '', maxBytes: DEFAULT_MAX_BYTES })
const selectedFile = ref<File | null>(null)
const errorMessage = ref('')
const importedImage = ref('')
const fileInputRef = ref<HTMLInputElement | null>(null)

let unmounted = false
let statusController: AbortController | null = null
let uploadController: AbortController | null = null

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B'
  const units = ['B', 'KiB', 'MiB', 'GiB']
  let value = bytes
  let index = 0
  while (value >= 1024 && index < units.length - 1) {
    value /= 1024
    index += 1
  }
  return `${Number.isInteger(value) ? value : value.toFixed(1)} ${units[index]}`
}

function isCanceled(err: unknown): boolean {
  const e = err as { code?: string; name?: string } | null
  return e?.code === 'ERR_CANCELED' || e?.name === 'CanceledError' || e?.name === 'AbortError'
}

function extractError(err: unknown, fallback: string): string {
  const e = err as { response?: { data?: { message?: string; detail?: string } }; message?: string } | null
  const msg = e?.response?.data?.message || e?.response?.data?.detail || e?.message
  return typeof msg === 'string' && msg.trim() ? msg.trim() : fallback
}

function acceptCandidateFile(file: File | null, input?: HTMLInputElement | null) {
  errorMessage.value = ''
  importedImage.value = ''
  selectedFile.value = null
  if (!file) return
  if (!file.name.toLowerCase().endsWith('.tar')) {
    errorMessage.value = '仅支持 .tar 格式的 Docker 镜像包'
    if (input) input.value = ''
    return
  }
  if (file.size <= 0) {
    errorMessage.value = '上传的镜像包不能为空文件'
    if (input) input.value = ''
    return
  }
  const limit = status.value.maxBytes || DEFAULT_MAX_BYTES
  if (file.size > limit) {
    errorMessage.value = `镜像包大小超过限制（最大 ${formatBytes(limit)}）`
    if (input) input.value = ''
    return
  }
  selectedFile.value = file
}

function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement | null
  acceptCandidateFile(input?.files?.[0] ?? null, input)
}

function onDropFile(event: DragEvent) {
  dragging.value = false
  if (uploading.value || !status.value.enabled) return
  const file = event.dataTransfer?.files?.[0] ?? null
  acceptCandidateFile(file, fileInputRef.value)
}

function triggerFilePick() {
  if (uploading.value) return
  fileInputRef.value?.click()
}

async function submitImport() {
  const file = selectedFile.value
  if (!status.value.enabled || uploading.value) return
  if (!file) {
    errorMessage.value = '请先选择 .tar 镜像包文件'
    return
  }
  const controller = new AbortController()
  uploadController = controller
  uploading.value = true
  progress.value = 0
  errorMessage.value = ''
  importedImage.value = ''
  try {
    const { data } = await controlRequest.post<ImportResult>('/api/sandbox/image-import', file, {
      headers: { 'Content-Type': 'application/octet-stream' },
      timeout: 1_200_000,
      errorFeedback: 'local',
      signal: controller.signal,
      onUploadProgress: (evt: { loaded?: number; total?: number }) => {
        const total = evt.total || file.size
        if (total > 0 && typeof evt.loaded === 'number') {
          progress.value = Math.min(100, Math.round((evt.loaded / total) * 100))
        }
      },
    })
    if (unmounted) return
    const image = typeof data?.image === 'string' ? data.image.trim() : ''
    if (!image) {
      errorMessage.value = '导入完成但未返回有效镜像引用'
      return
    }
    progress.value = 100
    importedImage.value = image
    selectedFile.value = null
    if (fileInputRef.value) fileInputRef.value.value = ''
    emit('imported', image)
  } catch (err) {
    if (unmounted) return
    errorMessage.value = isCanceled(err) ? '已停止等待，请在仓库确认导入状态' : extractError(err, '镜像导入失败，请稍后重试')
  } finally {
    if (uploadController === controller) uploadController = null
    if (!unmounted) uploading.value = false
  }
}

function cancelUpload() {
  uploadController?.abort()
}

onMounted(async () => {
  const controller = new AbortController()
  statusController = controller
  try {
    const { data } = await controlRequest.get<ImportStatus>('/api/sandbox/image-import', {
      errorFeedback: 'local',
      signal: controller.signal,
    })
    if (unmounted) return
    status.value = {
      enabled: Boolean(data?.enabled),
      reason: typeof data?.reason === 'string' ? data.reason : '',
      maxBytes: typeof data?.maxBytes === 'number' && data.maxBytes > 0 ? data.maxBytes : DEFAULT_MAX_BYTES,
    }
  } catch (err) {
    if (unmounted || isCanceled(err)) return
    status.value = {
      enabled: false,
      reason: extractError(err, '无法获取离线镜像导入状态'),
      maxBytes: DEFAULT_MAX_BYTES,
    }
  } finally {
    if (statusController === controller) statusController = null
    if (!unmounted) loading.value = false
  }
})

onBeforeUnmount(() => {
  unmounted = true
  statusController?.abort()
  uploadController?.abort()
})
</script>

<template>
  <section class="image-import">
    <p v-if="loading" class="muted">正在检查离线导入能力…</p>
    <p v-else-if="!status.enabled" class="muted">{{ status.reason || '当前部署未开启离线镜像导入' }}</p>

    <form v-else class="form" @submit.prevent="submitImport">
      <div
        class="dropzone"
        :class="{ 'is-dragging': dragging, 'has-file': Boolean(selectedFile) }"
        @dragover.prevent="dragging = true"
        @dragleave.prevent="dragging = false"
        @drop.prevent="onDropFile"
      >
        <input
          ref="fileInputRef"
          class="sr-file-input"
          type="file"
          aria-label="选择 Docker 镜像包"
          accept=".tar,application/x-tar"
          :disabled="uploading"
          @change="onFileChange"
        >

        <div class="dropzone__info">
          <span class="dropzone__icon" aria-hidden="true">
            <el-icon><FolderOpened v-if="selectedFile" /><UploadFilled v-else /></el-icon>
          </span>
          <div class="dropzone__copy">
            <strong v-if="selectedFile" class="dropzone__filename" :title="selectedFile.name">
              {{ selectedFile.name }}
            </strong>
            <strong v-else>选择或拖入单镜像归档包（.tar）</strong>
            <small>
              <template v-if="selectedFile">
                文件大小 {{ formatBytes(selectedFile.size) }} · 点击「开始导入」推送至预设镜像仓库
              </template>
              <template v-else>
                支持 <code>docker save</code> 导出的单镜像 <code>.tar</code>，上限 {{ formatBytes(status.maxBytes) }}
              </template>
            </small>
          </div>
        </div>

        <div class="dropzone__actions">
          <LiquidGlassButton
            size="small"
            native-type="button"
            :disabled="uploading"
            @click="triggerFilePick"
          >
            {{ selectedFile ? '重新选择' : '选择文件' }}
          </LiquidGlassButton>
          <LiquidGlassButton
            type="primary"
            size="small"
            native-type="submit"
            :disabled="!selectedFile || uploading"
          >
            {{ uploading ? '导入中…' : '开始导入' }}
          </LiquidGlassButton>
          <LiquidGlassButton
            v-if="uploading"
            size="small"
            native-type="button"
            @click="cancelUpload"
          >
            停止等待
          </LiquidGlassButton>
        </div>
      </div>

      <div v-if="uploading" class="progress-wrap" role="status">
        <div class="progress-track">
          <div class="progress-bar" :style="{ width: `${progress}%` }" />
        </div>
        <span class="progress-text">
          {{ progress < 100 ? `上传进度 ${progress}%` : '已上传 100%，正在写入镜像仓库并校验摘要…' }}
        </span>
      </div>

      <p v-if="errorMessage" class="msg error" role="alert">{{ errorMessage }}</p>
      <p v-if="importedImage" class="msg success" role="status">
        已导入仓库：<code :title="importedImage">{{ formatSandboxImageRef(importedImage).compact }}</code>
      </p>
    </form>
  </section>
</template>

<style scoped lang="scss">
.image-import {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12.5px;
}

.muted {
  margin: 0;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  border: 1px dashed var(--border-readable);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12.5px;
  line-height: 1.5;
}

.form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sr-file-input {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.dropzone {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 11px 12px;
  border-radius: var(--radius-md);
  border: 1px dashed var(--border-readable);
  background: color-mix(in srgb, var(--surface-solid-control) 65%, var(--surface-glass-inset));
  transition:
    border-color var(--motion-duration-fast) ease,
    background-color var(--motion-duration-fast) ease;

  &.is-dragging,
  &.has-file {
    border-style: solid;
    border-color: color-mix(in srgb, var(--brand-primary) 42%, var(--border-subtle));
  }
}

.dropzone__info {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1 1 210px;
}

.dropzone__icon {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  border-radius: var(--radius-sm);
  background: color-mix(in srgb, var(--brand-primary) 12%, var(--surface-solid-control));
  color: var(--brand-on-surface);
  font-size: 16px;
}

.dropzone__copy {
  display: grid;
  gap: 2px;
  min-width: 0;

  strong {
    color: var(--text-primary);
    font-size: 13px;
    font-weight: 600;
    line-height: 1.4;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
    line-height: 1.45;
  }
}

.dropzone__filename {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dropzone__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.progress-wrap {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.progress-track {
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--border-subtle);
  overflow: hidden;
}

.progress-bar {
  height: 100%;
  background: var(--brand-primary);
  transition: width 0.2s ease;
}

.progress-text {
  font-size: 12px;
  color: var(--text-secondary);
}

.msg {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  word-break: break-all;

  &.error {
    color: var(--status-danger);
  }

  &.success {
    color: var(--status-success);
  }
}

code {
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-subtle);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 11.5px;
}
</style>
