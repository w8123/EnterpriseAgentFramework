<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Clock, Document, FolderOpened, Plus, Refresh, Right, Search } from '@element-plus/icons-vue'
import { ElMessageBox } from 'element-plus'
import PageHeader from '@/components/common/PageHeader.vue'
import WorkbenchPage from '@/components/common/WorkbenchPage.vue'
import { LiquidGlassButton, LiquidGlassCard, LiquidGlassInput } from '@/components/common/liquid-glass'
import type { WorkspaceClient } from '@/documents/client'
import type { DocumentSummary } from '@/documents/types'
import { blank, checkContent } from '@/documents/workspace'

const props = defineProps<{ client: WorkspaceClient }>()
const emit = defineEmits<{ open: [id: string]; back: [] }>()
const documents = ref<DocumentSummary[]>([])
const query = ref('')
const loading = ref(false)
const creating = ref(false)
const listError = ref('')
const createError = ref('')
const input = ref<HTMLInputElement>()
let active = true
onBeforeUnmount(() => { active = false })
const matches = computed(() => {
  const term = query.value.trim().toLowerCase()
  return term ? documents.value.filter(d => d.title.toLowerCase().includes(term)) : documents.value
})
const dateFormat = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
})
function message(error: unknown, fallback: string) {
  const e = error as { response?: { data?: { message?: string } }; message?: string }
  return e?.response?.data?.message || e?.message || fallback
}
async function refresh() {
  if (loading.value) return
  listError.value = ''
  loading.value = true
  try {
    documents.value = (await props.client.command({ action: 'LIST' })).documents
  } catch (error) {
    listError.value = message(error, '历史文档加载失败')
  } finally {
    loading.value = false
  }
}
onMounted(refresh)

async function create(title: string, file?: File) {
  if (creating.value || !active) return
  creating.value = true
  createError.value = ''
  try {
    const content = file
      ? await (await import('@/documents/office/files')).importDocument(file, true)
      : blank(title)
    if (!active) return
    const doc = await props.client.command({ action: content.format === 'pdf-v1' ? 'PDF_CREATE' : 'CREATE', title, content: checkContent(content) })
    if (active) emit('open', doc.id)
  } catch (error) {
    createError.value = message(error, file ? '文档导入失败' : '新建文档失败')
  } finally {
    creating.value = false
  }
}
async function newDocument() {
  const result = await ElMessageBox.prompt('文档名称', '新建文档', {
    inputValue: '未命名文档',
    inputValidator: value => !!value.trim() && value.trim().length <= 255,
    inputErrorMessage: '请输入 1 至 255 个字符的文档名称',
    confirmButtonText: '新建',
    cancelButtonText: '取消',
  }).catch(() => null)
  if (result) await create(result.value.trim())
}
function importFile() {
  const file = input.value?.files?.[0]
  if (!file) return
  input.value!.value = ''
  void create(file.name.replace(/\.[^.]+$/, '').trim() || '未命名文档', file)
}
</script>

<template>
  <WorkbenchPage class="documents-home" layout="list">
    <PageHeader
      title="文档工作台"
      show-back
      back-label="返回个人中心"
      description="从空白文档开始，或导入 PDF、Word、Markdown 和纯文本文件。"
      @back="emit('back')"
    >
      <template #actions>
        <LiquidGlassButton :icon="FolderOpened" :disabled="creating" @click="input?.click()">导入文档</LiquidGlassButton>
        <LiquidGlassButton :icon="Plus" type="primary" :disabled="creating" @click="newDocument">新建文档</LiquidGlassButton>
      </template>
    </PageHeader>
    <input ref="input" type="file" hidden accept=".pdf,.docx,.md,.txt" @change="importFile" />
    <el-alert v-if="createError" type="error" show-icon :title="createError" @close="createError = ''" />
    <p v-if="creating" role="status">正在创建文档…</p>
    <LiquidGlassCard source="wallpaper" class="history" aria-labelledby="documents-history">
      <div class="history-tools">
        <h2 id="documents-history"><el-icon><Clock /></el-icon>历史文档</h2>
        <LiquidGlassInput
          v-model="query" class="search" :prefix-icon="Search" placeholder="搜索文档名称"
          aria-label="搜索文档名称" clearable
        />
        <LiquidGlassButton
          :icon="Refresh" circle title="刷新历史文档" aria-label="刷新历史文档"
          :disabled="loading" @click="refresh"
        />
      </div>
      <div v-if="listError" class="notice" role="alert">
        {{ listError }} <LiquidGlassButton link type="primary" @click="refresh">重新加载</LiquidGlassButton>
      </div>
      <p v-else-if="loading" class="notice" role="status">正在加载历史文档…</p>
      <div v-else-if="!matches.length" class="notice" role="status">
        <template v-if="query.trim()">没有匹配的文档 <LiquidGlassButton link @click="query = ''">清空搜索</LiquidGlassButton></template>
        <template v-else>暂无历史文档。新建或导入后，可以在这里继续编辑。</template>
      </div>
      <template v-else>
        <div class="row headings" aria-hidden="true">
          <span>文档名称</span><span>版本</span><span>最近修改</span>
        </div>
        <ul>
          <li v-for="doc in matches" :key="doc.id">
            <button type="button" class="row entry" :disabled="creating" @click="emit('open', doc.id)">
              <span class="title"><el-icon><Document /></el-icon><b :title="doc.title">{{ doc.title }}</b></span>
              <span class="version">V{{ doc.revision }}</span>
              <time :datetime="doc.updatedAt">{{ dateFormat.format(new Date(doc.updatedAt)) }}</time>
              <el-icon class="arrow"><Right /></el-icon>
            </button>
          </li>
        </ul>
      </template>
    </LiquidGlassCard>
  </WorkbenchPage>
</template>

<style scoped>
.documents-home {
  height: 100%;
  overflow: auto;
  color: var(--text-primary);
}
.documents-home > * { flex-shrink: 0; width: min(100%, 1120px); margin-inline: auto; box-sizing: border-box; }
.history-tools, h2, .title { display: flex; align-items: center; gap: 10px; }
.history-tools { margin-bottom: 18px; }
h2 { font-size: 17px; margin: 0 auto 0 0; white-space: nowrap; }
.search { width: min(256px, 50%); }
ul { padding: 0; margin: 0; list-style: none; }
.notice { padding: 48px 12px; text-align: center; color: var(--text-secondary); }
.row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 90px 164px 18px;
  align-items: center;
  gap: 12px;
  padding: 13px 16px;
  border-radius: var(--radius-md);
  color: var(--text-secondary);
}
.headings { background: var(--bg-secondary); font-size: 13px; }
.entry {
  width: 100%;
  border: 0;
  background: transparent;
  cursor: pointer;
  font: inherit;
  font-size: 14px;
  text-align: left;
}
li + li { border-top: 1px solid var(--border-light); }
.title { min-width: 0; color: var(--text-primary); }
.title b { font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.title .el-icon {
  flex: none;
  width: 34px;
  height: 38px;
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--brand-primary) 9%, transparent);
  color: var(--brand-on-surface);
  font-size: 19px;
}
.entry:is(:hover,:focus-visible) { background: color-mix(in srgb, var(--brand-primary) 7%, transparent); }
.entry:is(:hover,:focus-visible) :is(.title,.arrow) { color: var(--brand-on-surface); }
.entry:focus-visible { outline: 2px solid var(--border-focus); }
.version, time { font-size: 13px; font-variant-numeric: tabular-nums; }
@media (max-width: 700px) {
  .history-tools { flex-wrap: wrap; }
  h2 { width: 100%; }
  .search { flex: 1; }
  .headings { display: none; }
  .entry { grid-template-columns: 1fr auto; padding-inline: 4px; gap: 4px; }
  .arrow { display: none; }
  time { grid-column: 1 / -1; padding-left: 44px; }
}
</style>
