<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { CopyDocument, Document, Download, EditPen, Plus, Search, Tickets } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { LiquidGlassButton, LiquidGlassInput } from '@/components/common/liquid-glass'
import StatusTag from '@/components/common/StatusTag.vue'
import type { AgentSkillFilePreview } from '@/types/skill'
import { renderSafeMarkdown } from '@/utils/safeMarkdown'
import {
  isMarkdownFile,
  isRootSkillDoc,
  sortSkillFiles,
  splitMarkdownFrontmatter,
  type SkillManifestFileRow,
} from '../skillPackageHelpers'

const props = defineProps<{
  files: SkillManifestFileRow[]
  selectedPath: string
  preview: AgentSkillFilePreview | null
  loading: boolean
  canAuthor?: boolean
  canDownload?: boolean
  canDirectPublish?: boolean
  saving?: boolean
  nextVersionHint?: string
}>()

const emit = defineEmits<{
  select: [file: SkillManifestFileRow]
  download: []
  saveFile: [payload: { path: string; content: string; releaseNote: string; publishImmediately: boolean }]
}>()

const filterText = ref('')
const viewMode = ref<'rendered' | 'source'>('rendered')
const editing = ref(false)
const creatingNew = ref(false)
const newFilePath = ref('')
const draftContent = ref('')
const releaseNote = ref('')

const sortedFiles = computed(() => sortSkillFiles(props.files))
const filteredFiles = computed(() => {
  const keyword = filterText.value.trim().toLowerCase()
  if (!keyword) return sortedFiles.value
  return sortedFiles.value.filter(file => file.path.toLowerCase().includes(keyword))
})

const canRenderMarkdown = computed(() =>
  Boolean(props.preview?.previewable && props.preview.content && isMarkdownFile(props.preview.path)),
)

const isScriptPreview = computed(() => props.preview?.kind === 'SCRIPT')
const parsedMarkdown = computed(() => splitMarkdownFrontmatter(props.preview?.content))
const renderedMarkdownHtml = computed(() => {
  if (!canRenderMarkdown.value) return ''
  const body = parsedMarkdown.value.body || props.preview?.content || ''
  return renderSafeMarkdown(body)
})

watch(() => props.preview?.path, () => {
  viewMode.value = 'rendered'
  editing.value = false
  creatingNew.value = false
})

function startEditCurrent() {
  if (!props.preview?.previewable) return
  creatingNew.value = false
  draftContent.value = props.preview.content || ''
  releaseNote.value = ''
  editing.value = true
}

function startCreateNew() {
  creatingNew.value = true
  newFilePath.value = `references/note-${props.files.length}.md`
  draftContent.value = '# 补充参考说明\n\n在这里补充业务字段口径、边界情况或示例。\n'
  releaseNote.value = ''
  editing.value = true
}

function cancelEdit() {
  editing.value = false
  creatingNew.value = false
}

function submitEdit(publishImmediately: boolean) {
  const targetPath = creatingNew.value ? newFilePath.value.trim() : (props.preview?.path || '')
  if (!targetPath) {
    ElMessage.warning('请填写相对文件路径，例如 references/guide.md')
    return
  }
  emit('saveFile', {
    path: targetPath,
    content: draftContent.value,
    releaseNote: releaseNote.value.trim(),
    publishImmediately,
  })
}

function fileKindLabel(kind: string) {
  return ({
    INSTRUCTIONS: '主说明',
    REFERENCE: '参考',
    ASSET: '资源',
    SCRIPT: '脚本',
    HOST_METADATA: '元数据',
    OTHER: '文件',
  } as Record<string, string>)[kind] || '文件'
}

function splitFilePath(path: string) {
  const normalized = path.replace(/\\/g, '/')
  const index = normalized.lastIndexOf('/')
  if (index < 0) return { dir: '', name: normalized }
  return { dir: normalized.slice(0, index + 1), name: normalized.slice(index + 1) }
}

function formatBytes(value?: number | null) {
  const size = Number(value || 0)
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

async function copyFileContent() {
  const content = props.preview?.content
  if (!content) return
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(content)
    } else {
      const textarea = document.createElement('textarea')
      textarea.value = content
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      textarea.remove()
    }
    ElMessage.success('已复制文件内容')
  } catch {
    ElMessage.error('复制失败，请手动选中复制')
  }
}
</script>

<template>
  <div class="skill-file-explorer">
    <aside class="skill-file-explorer__sidebar" aria-label="包内文件列表">
      <div class="skill-file-explorer__sidebar-header">
        <strong>包内文件 ({{ files.length }})</strong>
        <button
          v-if="canAuthor"
          type="button"
          class="skill-file-explorer__add-btn"
          @click="startCreateNew"
        >
          <el-icon aria-hidden="true"><Plus /></el-icon>
          新建文档
        </button>
      </div>
      <LiquidGlassInput
        v-if="files.length > 6"
        v-model="filterText"
        clearable
        size="small"
        placeholder="筛选文件名"
        :prefix-icon="Search"
      />
      <div class="skill-file-explorer__list" role="listbox" aria-label="Skill 文件清单">
        <button
          v-for="file in filteredFiles"
          :key="file.path"
          type="button"
          role="option"
          :aria-selected="!creatingNew && selectedPath === file.path"
          :class="['skill-file-item', { 'is-active': !creatingNew && selectedPath === file.path, 'is-script': file.kind === 'SCRIPT' }]"
          @click="emit('select', file)"
        >
          <el-icon class="skill-file-item__icon" aria-hidden="true">
            <Tickets v-if="isRootSkillDoc(file.path)" />
            <Document v-else />
          </el-icon>
          <span class="skill-file-item__meta">
            <span class="skill-file-item__name" :title="file.path">
              <small v-if="splitFilePath(file.path).dir" class="skill-file-item__dir">{{ splitFilePath(file.path).dir }}</small>
              <strong>{{ splitFilePath(file.path).name }}</strong>
            </span>
            <span class="skill-file-item__sub">
              <span>{{ fileKindLabel(file.kind) }}</span>
              <span>{{ formatBytes(file.size) }}</span>
            </span>
          </span>
        </button>
        <el-empty v-if="!filteredFiles.length" description="没有匹配的文件" :image-size="48" />
      </div>
    </aside>

    <section v-loading="loading" class="skill-file-explorer__preview" aria-label="文件内容预览">
      <header v-if="editing || preview" class="skill-file-explorer__toolbar">
        <div class="skill-file-explorer__title">
          <strong :title="creatingNew ? newFilePath : preview?.path">
            {{ creatingNew ? '新建包内参考文件' : preview?.path }}
          </strong>
          <small v-if="!creatingNew && preview">{{ fileKindLabel(preview.kind) }} · {{ formatBytes(preview.size) }}</small>
          <small v-else>保存将生成新版本 {{ nextVersionHint ? `v${nextVersionHint}` : '' }}</small>
        </div>
        <div class="skill-file-explorer__actions">
          <template v-if="!editing && preview">
            <StatusTag v-if="preview.truncated" label="内容过长已截断" tone="warning" />
            <div v-if="canRenderMarkdown" class="skill-file-explorer__mode-switch" role="group" aria-label="预览模式">
              <button type="button" :class="{ 'is-active': viewMode === 'rendered' }" @click="viewMode = 'rendered'">阅读</button>
              <button type="button" :class="{ 'is-active': viewMode === 'source' }" @click="viewMode = 'source'">源码</button>
            </div>
            <LiquidGlassButton
              v-if="preview.previewable && preview.content"
              size="small"
              :icon="CopyDocument"
              @click="copyFileContent"
            >
              复制
            </LiquidGlassButton>
            <LiquidGlassButton
              v-if="canAuthor && preview.previewable && !preview.truncated"
              size="small"
              type="primary"
              :icon="EditPen"
              @click="startEditCurrent"
            >
              编辑此文件
            </LiquidGlassButton>
          </template>
        </div>
      </header>

      <div v-if="!editing && isScriptPreview" class="skill-file-explorer__script-banner">
        脚本说明：平台默认不执行脚本。授权前请核对代码和依赖，员工下载后也可能在本地 AI 工具中运行。
      </div>

      <div v-if="editing" class="skill-file-explorer__editor">
        <div v-if="creatingNew" class="skill-file-explorer__new-path">
          <label>相对路径</label>
          <el-input v-model="newFilePath" size="small" placeholder="例如 references/warehouse-codes.md" />
        </div>
        <el-input
          v-model="draftContent"
          type="textarea"
          :rows="15"
          class="skill-file-explorer__textarea"
          placeholder="输入 UTF-8 文本或 Markdown 内容"
        />
        <div class="skill-file-explorer__editor-footer">
          <el-input v-model="releaseNote" size="small" class="skill-file-explorer__note" placeholder="本次修改说明（选填）" />
          <div class="skill-file-explorer__editor-actions">
            <LiquidGlassButton size="small" @click="cancelEdit">取消</LiquidGlassButton>
            <LiquidGlassButton size="small" :loading="saving" @click="submitEdit(false)">保存提交审核</LiquidGlassButton>
            <LiquidGlassButton
              v-if="canDirectPublish"
              size="small"
              type="primary"
              :loading="saving"
              @click="submitEdit(true)"
            >
              保存并立即发布
            </LiquidGlassButton>
          </div>
        </div>
      </div>

      <div v-else-if="preview?.previewable" class="skill-file-explorer__content">
        <template v-if="canRenderMarkdown && viewMode === 'rendered'">
          <dl v-if="parsedMarkdown.frontmatter.length" class="skill-file-explorer__frontmatter">
            <div v-for="item in parsedMarkdown.frontmatter" :key="item.key">
              <dt>{{ item.key }}</dt>
              <dd>{{ item.value }}</dd>
            </div>
          </dl>
          <article class="skill-markdown-body" v-html="renderedMarkdownHtml" />
        </template>
        <pre v-else class="skill-file-explorer__source"><code>{{ preview.content }}</code></pre>
      </div>

      <div v-else class="skill-file-explorer__empty">
        <el-empty
          :description="preview
            ? '该文件为二进制内容，无法直接在线预览，可下载完整 ZIP 包在本地查看。'
            : (files.length ? '点击左侧文件即可在线查看内容' : '当前版本暂无可预览文件')"
          :image-size="64"
        >
          <LiquidGlassButton v-if="preview && canDownload !== false" size="small" :icon="Download" @click="emit('download')">
            下载完整 ZIP
          </LiquidGlassButton>
        </el-empty>
      </div>
    </section>
  </div>
</template>

<style scoped lang="scss">
.skill-file-explorer {
  display: grid;
  grid-template-columns: minmax(220px, 250px) minmax(0, 1fr);
  gap: 14px;
  min-height: 440px;
}

.skill-file-explorer__sidebar {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.skill-file-explorer__sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 4px;
  font-size: 12px;
  color: var(--text-muted);

  strong {
    color: var(--text-primary);
    font-weight: 600;
  }
}

.skill-file-explorer__add-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 6px;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--brand-on-surface);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;

  &:hover {
    background: var(--surface-glass-selected);
  }
}

.skill-file-explorer__list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 480px;
  overflow-y: auto;
}

.skill-file-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;

  &:hover {
    background: var(--surface-hover);
  }

  &.is-active {
    border-color: rgb(var(--brand-primary-rgb) / 0.35);
    background: var(--surface-glass-selected);
  }

  &.is-script .skill-file-item__icon {
    color: var(--status-warning);
  }
}

.skill-file-item__icon {
  flex: 0 0 auto;
  margin-top: 2px;
  color: var(--brand-on-surface);
}

.skill-file-item__meta {
  display: grid;
  gap: 3px;
  flex: 1;
  min-width: 0;
}

.skill-file-item__name {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  line-height: 1.35;

  strong { font-weight: 600; }
}

.skill-file-item__dir {
  color: var(--text-muted);
  font-size: 11px;
}

.skill-file-item__sub {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 11px;
  color: var(--text-muted);
}

.skill-file-explorer__preview {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 440px;
  overflow: hidden;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
}

.skill-file-explorer__toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--border-subtle);
  background: var(--surface-glass-selected);
}

.skill-file-explorer__title {
  display: grid;
  gap: 2px;
  min-width: 0;

  strong {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-size: 13px;
    color: var(--text-primary);
  }

  small {
    font-size: 11px;
    color: var(--text-muted);
  }
}

.skill-file-explorer__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.skill-file-explorer__mode-switch {
  display: inline-flex;
  padding: 2px;
  border: 1px solid var(--border-subtle);
  border-radius: 8px;
  background: var(--surface-glass-inset);

  button {
    padding: 3px 10px;
    border: 0;
    border-radius: 6px;
    background: transparent;
    color: var(--text-secondary);
    font-size: 12px;
    cursor: pointer;

    &.is-active {
      background: var(--brand-primary);
      color: var(--text-on-brand);
      font-weight: 500;
    }
  }
}

.skill-file-explorer__script-banner {
  padding: 8px 14px;
  border-bottom: 1px solid var(--border-subtle);
  background: var(--status-warning-soft);
  color: var(--status-warning);
  font-size: 12px;
  line-height: 1.5;
}

.skill-file-explorer__editor {
  display: grid;
  gap: 10px;
  padding: 14px;
}

.skill-file-explorer__new-path {
  display: grid;
  gap: 4px;

  label {
    font-size: 12px;
    color: var(--text-secondary);
  }
}

.skill-file-explorer__textarea :deep(textarea) {
  font-family: var(--font-family-mono);
  font-size: 12.5px;
  line-height: 1.6;
}

.skill-file-explorer__editor-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.skill-file-explorer__note {
  flex: 1;
  min-width: 180px;
}

.skill-file-explorer__editor-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.skill-file-explorer__content {
  flex: 1;
  max-height: 540px;
  overflow: auto;
  padding: 16px 18px;
}

.skill-file-explorer__frontmatter {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 0 0 14px;
  padding: 10px 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-selected);
  font-size: 12px;

  > div {
    display: inline-flex;
    gap: 6px;
    align-items: baseline;
    max-width: 100%;
  }

  dt {
    color: var(--text-muted);
    font-family: var(--font-family-mono);
  }

  dd {
    margin: 0;
    color: var(--text-primary);
    overflow-wrap: anywhere;
  }
}

.skill-markdown-body {
  color: var(--text-primary);
  font-size: 13.5px;
  line-height: 1.75;
  overflow-wrap: anywhere;

  :deep(h1),
  :deep(h2),
  :deep(h3),
  :deep(h4) {
    margin: 1.1em 0 0.5em;
    color: var(--text-primary);
    line-height: 1.35;
  }

  :deep(h1:first-child),
  :deep(h2:first-child),
  :deep(p:first-child) {
    margin-top: 0;
  }

  :deep(p),
  :deep(ul),
  :deep(ol) {
    color: var(--text-secondary);
  }

  :deep(ul),
  :deep(ol) {
    padding-left: 1.4em;
  }

  :deep(code) {
    padding: 1px 5px;
    border-radius: 5px;
    background: var(--code-surface);
    color: var(--code-text);
    font-family: var(--font-family-mono);
    font-size: 12px;
  }

  :deep(pre) {
    margin: 0.8em 0;
    padding: 12px 14px;
    overflow-x: auto;
    border-radius: var(--radius-md);
    background: var(--code-surface);
    color: var(--code-text);
    font-size: 12px;
    line-height: 1.55;

    code { padding: 0; background: transparent; }
  }

  :deep(blockquote) {
    margin: 0.7em 0;
    padding: 8px 12px;
    border-left: 3px solid var(--brand-primary);
    background: var(--surface-glass-selected);
    color: var(--text-secondary);
  }

  :deep(table) {
    width: 100%;
    margin: 0.8em 0;
    border-collapse: collapse;
    font-size: 12.5px;
  }

  :deep(th),
  :deep(td) {
    padding: 6px 10px;
    border: 1px solid var(--border-subtle);
    text-align: left;
  }

  :deep(th) {
    background: var(--surface-glass-selected);
    font-weight: 600;
  }
}

.skill-file-explorer__source {
  margin: 0;
  padding: 12px 14px;
  overflow: auto;
  border-radius: var(--radius-md);
  background: var(--code-surface);
  color: var(--code-text);
  font-family: var(--font-family-mono);
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.skill-file-explorer__empty {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

@media (max-width: 780px) {
  .skill-file-explorer {
    grid-template-columns: 1fr;
  }

  .skill-file-explorer__list {
    max-height: 190px;
  }
}
</style>
