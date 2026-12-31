<template>
  <div v-if="stats" class="record-status">
    <div v-for="part in parts" :key="part.label" :class="part.tone">
      <el-icon aria-hidden="true"><component :is="part.icon" /></el-icon>
      <div>{{ part.label }}<strong>{{ part.value?.toLocaleString() ?? '—' }}</strong></div>
    </div>
  </div>
  <p v-if="status === 'REBUILDING' || status === 'FAILED'" class="rebuild" :class="{ problem: status === 'FAILED' }" role="status">
    <b>{{ status === 'FAILED' ? '重建失败' : '正在重建' }}</b>
    <span>新版本已就绪 {{ stats?.rebuildReadyCount ?? '—' }} 条，失败 {{ stats?.rebuildFailedCount ?? '—' }} 条。检索仍使用当前版本。</span>
  </p>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { CircleCheck, CircleClose, Clock, Delete } from '@element-plus/icons-vue'
import type { BizIndexStats, IndexStatus } from '@/types/bizIndex'

const props = defineProps<{ stats?: BizIndexStats; status: IndexStatus }>()
const parts = computed(() => [
  { label: '可检索', tone: 'ready', value: props.stats?.readyCount, icon: CircleCheck },
  { label: '处理中', tone: 'pending', value: props.stats?.pendingCount, icon: Clock },
  { label: '失败', tone: 'failed', value: props.stats?.failedCount, icon: CircleClose },
  { label: '已删除', tone: 'deleted', value: props.stats?.deletedCount, icon: Delete },
])
</script>

<style scoped lang="scss">
.record-status {
  display: grid; grid-template-columns: repeat(4, 1fr); padding-block: 20px; row-gap: 18px;
  border: 1px solid var(--border-divider); border-radius: 12px; background: var(--surface-reading-header);
}
.record-status > div { display: flex; gap: 14px; align-items: center; padding-inline: 2.5cqi; color: var(--text-secondary); font-size: 13px; }
.record-status > div + div { border-left: 1px solid var(--border-divider); }
strong { margin-top: 5px; display: block; font-size: 24px; color: var(--text-primary); font-weight: 620; line-height: 1.2; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.el-icon { flex: none; width: 40px; height: 40px; border-radius: 12px; font-size: 21px; }
.ready .el-icon { color: var(--status-success); background: var(--status-success-soft); }
.pending .el-icon { color: var(--status-warning); background: var(--status-warning-soft); }
.failed .el-icon { color: var(--status-danger); background: var(--status-danger-soft); }
.deleted .el-icon { color: var(--text-muted); background: var(--status-neutral-soft); }
.rebuild { display: flex; flex-wrap: wrap; gap: 4px 12px; font-size: 14px; line-height: 1.6; padding: 12px 16px; margin: 12px 0; border-radius: 10px; background: var(--status-info-soft); }
.rebuild b { color: var(--status-info); }
.problem { background: var(--status-danger-soft); }
.problem b { color: var(--status-danger); }
@container (max-width: 640px) {
  .record-status { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .record-status > div:nth-child(3) { border: 0; }
  .record-status > div { gap: 10px; padding-inline: 4cqi; }
  .el-icon { width: 32px; height: 32px; font-size: 18px; }
  strong { font-size: 20px; }
}
</style>
