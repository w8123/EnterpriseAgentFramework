<template>
  <AppDrawer :model-value="true" title="我的导入任务" size="min(680px, 96vw)" @update:model-value="emit('close')">
    <div class="actions">
      <span>本账号在当前知识库和可见范围内最近提交的 30 个任务</span>
      <el-button link type="primary" :loading="loading" @click="load">刷新</el-button>
    </div>
    <el-skeleton v-if="loading" animated :rows="5" />
    <el-alert v-else-if="failed" title="未能读取导入历史，请检查权限和服务后刷新。" type="warning" :closable="false" />
    <el-empty v-else-if="!rows.length" description="还没有导入过资料" />
    <template v-else>
      <p v-if="blocked" class="hint">请先处理当前任务。确认提交结果后再切换，可避免重复入库。</p>
      <article v-for="item of rows" :key="item.jobId">
        <div>
          <strong>{{ item.fileName }}</strong>
          <small>{{ item.replaceFileId ? '重新解析' : '文件上传' }} · {{ documentProviderLabel(item.providerType) }}
            · {{ item.createTime?.replace('T', ' ').slice(0, 19) || item.jobId }}</small>
          <small v-if="item.errorMessage">{{ item.errorMessage }}</small>
        </div>
        <span>{{ item.status === 'PARSED' ? (item.autoCommit ? '等待入库' : '待确认') : documentStatusLabel(item.status) }}</span>
        <el-button link type="primary" :disabled="blocked" @click="emit('resume', item)">
          {{ item.status === 'PARSED' && !item.autoCommit ? '核对预览' : '查看任务' }}
        </el-button>
      </article>
    </template>
  </AppDrawer>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { listDocumentImportJobs } from '@/api/import'
import type { DocumentImportJob } from '@/types/import'
import { documentProviderLabel, documentStatusLabel } from '@/utils/documentImport'

const props = defineProps<{ kbCode: string; blocked: boolean }>()
const emit = defineEmits<{ close: []; resume: [job: DocumentImportJob] }>()
const rows = ref<DocumentImportJob[]>([])
const loading = ref(false)
const failed = ref(false)
let generation = 0
async function load() {
  const id = ++generation
  failed.value = false
  loading.value = true
  try {
    const { data } = await listDocumentImportJobs(props.kbCode)
    if (id !== generation) return
    if (!Array.isArray(data)) throw new Error()
    rows.value = data.filter(job => job.knowledgeBaseCode === props.kbCode)
  } catch {
    if (id === generation) failed.value = true
  } finally {
    if (id === generation) loading.value = false
  }
}
onMounted(load)
onBeforeUnmount(() => { generation++ })
</script>

<style scoped lang="scss">
.actions, .hint, article, small { color: var(--text-secondary); font-size: 13px; line-height: 1.65; }
.actions { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
article {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 14px;
  padding-block: 16px;
  border-top: 1px solid var(--border-glass);
  overflow-wrap: anywhere;
}
strong { color: var(--text-primary); font-size: 14px; }
small { display: block; }
</style>
