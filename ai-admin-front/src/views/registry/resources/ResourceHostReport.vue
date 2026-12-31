<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deletePageRegistry, listPageRegistry, type PageRegistryView } from '@/api/embedOps'
import { platformSessionId, platformSessionUser } from '@/auth/platformSession'
import { hasPlatformResourcePermission, PLATFORM_PERMISSION_WRITE } from '@/auth/platformAccess'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { ProjectPage } from '@/types/pageWorkbench'
import { projectError, resolveBusinessPageOpenUrl } from './resourceModel'

const props = defineProps<{ page: ProjectPage; projectBusinessPageUrl?: string | null; canManage: boolean }>()
const emit = defineEmits<{ deleted: []; origin: [origin: string | undefined] }>()
const report = ref<PageRegistryView>()
const loading = ref(false)
const deleting = ref(false)
const error = ref('')
let generation = 0
const canDelete = computed(() => props.canManage && hasPlatformResourcePermission(
  platformSessionUser.value?.permissionGrants, PLATFORM_PERMISSION_WRITE, 'PROJECT', null, props.page.projectCode,
))
const preview = computed(() => resolveBusinessPageOpenUrl(props.page, report.value?.origin, props.projectBusinessPageUrl))

async function load() {
  const seq = ++generation
  const { projectCode, pageKey, id } = props.page
  report.value = undefined
  loading.value = true
  error.value = ''
  try {
    const { data } = await listPageRegistry({ projectCode, pageKey })
    if (seq !== generation) return
    const matches = data.filter(item => item.projectCode === projectCode && item.pageKey === pageKey && item.id === id)
    if (matches.length !== 1) throw new Error('Page mismatch')
    report.value = matches[0]
    emit('origin', matches[0].origin)
  } catch (cause) {
    if (seq === generation) error.value = projectError(cause, '无法读取当前页面的最近连接记录，请刷新重试。')
  } finally {
    if (seq === generation) loading.value = false
  }
}

async function confirmDelete() {
  const row = report.value
  if (deleting.value || !canDelete.value || !row) return
  const seq = generation
  deleting.value = true
  try {
    await ElMessageBox.confirm(
      `确认从目录中移除页面「${row.name || row.pageKey}」吗？该页面及其关联动作配置将被删除，已发生的历史会话与对话审计记录仍会保留。`,
      '移除页面确认', { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' },
    )
    if (generation !== seq || !canDelete.value || row !== report.value) return
    const { data } = await deletePageRegistry(row.id)
    if (generation !== seq) return
    if (data.pageId !== row.id || data.pageKey !== row.pageKey || data.projectCode !== row.projectCode || data.deletedPages !== 1) {
      throw new Error('Unconfirmed page removal')
    }
    ElMessage.success('页面配置已从目录移除，历史会话记录已保留')
    emit('deleted')
  } catch (cause) {
    if (seq === generation && cause !== 'cancel' && cause !== 'close') {
      report.value = undefined
      error.value = projectError(cause, '未能确认删除结果，请刷新后重新核对。')
    }
  } finally {
    if (generation === seq) deleting.value = false
  }
}

watch([() => props.page, platformSessionId], () => { deleting.value = false; void load() }, { immediate: true })
onBeforeUnmount(() => { generation++ })
</script>

<template>
  <article>
    <strong>页面连接状态与目录移除</strong>
    <p v-if="loading" role="status">正在读取页面连接状态…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="report">
      <p>最近活跃或上报时间 {{ report.lastSeenAt || '暂无记录' }}</p>
      <p>页面来源域名 {{ report.origin || '未连接' }} · 当前实例 {{ report.currentPageInstanceId || '暂无活跃会话' }}</p>
    </template>
    <div class="host-actions">
      <LiquidGlassButton v-if="preview" tag="a" :href="preview" target="_blank" rel="noopener noreferrer">打开业务页面</LiquidGlassButton>
      <LiquidGlassButton :loading="loading" :disabled="deleting" @click="load">刷新状态</LiquidGlassButton>
      <LiquidGlassButton v-if="report && canDelete" type="danger" :loading="deleting" @click="confirmDelete">移除页面</LiquidGlassButton>
    </div>
  </article>
</template>

<style scoped>
.host-actions { display: flex; flex-wrap: wrap; gap: var(--layout-control-gap); }
p { margin-block: 8px; font-size: 13px; line-height: 1.65; color: var(--text-secondary); }
</style>
