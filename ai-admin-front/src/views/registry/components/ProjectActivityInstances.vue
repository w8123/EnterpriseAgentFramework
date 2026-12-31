<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppDialog from '@/components/common/AppDialog.vue'
import AppDrawer from '@/components/common/AppDrawer.vue'
import { LiquidGlassButton } from '@/components/common/liquid-glass'
import type { ProjectInstance } from '@/types/registry'
import { formatDateTime } from '@/utils/dateTime'
import { formatInstanceStatusLabel } from '@/utils/registryLabels'
import { formatRelativeTime } from '@/utils/relativeTime'

const props = defineProps<{
  rows: ProjectInstance[]
  compact: boolean
  canWrite: boolean
  purging: boolean
  changing: Set<string>
}>()
const emit = defineEmits<{
  setStatus: [instance: ProjectInstance, status: 'DISABLED' | 'OFFLINE']
}>()
const selectedId = ref<number>()
const selected = computed(() => props.rows.find(row => row.id === selectedId.value))
const requested = ref<ProjectInstance>()
const confirming = computed(() => props.rows.find(row => row.id === requested.value?.id
  && row.projectCode === requested.value.projectCode && row.instanceId === requested.value.instanceId
  && row.status !== 'DISABLED' && canChange(row)))
watch(confirming, row => { if (!row) requested.value = undefined })
watch(selected, row => { if (!row) selectedId.value = undefined })

function canChange(row: ProjectInstance) {
  return props.canWrite && !props.purging && !props.changing.has(row.instanceId)
}
function toggle(row: ProjectInstance) {
  if (confirming.value || !canChange(row)) return
  if (row.status === 'DISABLED') emit('setStatus', row, 'OFFLINE')
  else requested.value = row
}
function disable() {
  if (confirming.value) emit('setStatus', confirming.value, 'DISABLED')
  requested.value = undefined
}
</script>

<template>
  <el-table :data="rows" row-key="id" aria-label="实例心跳明细">
    <el-table-column prop="instanceId" label="实例 ID" :min-width="compact ? 118 : 184" show-overflow-tooltip>
      <template #default="{ row }">
        <LiquidGlassButton link type="primary" class="activity-link" @click="selectedId = row.id">
          {{ row.instanceId }}
        </LiquidGlassButton>
      </template>
    </el-table-column>
    <el-table-column prop="status" label="状态" :min-width="compact ? 84 : 96">
      <template #default="{ row }">
        <span class="instance-status" :data-status="row.status">{{ formatInstanceStatusLabel(row.status) }}</span>
      </template>
    </el-table-column>
    <template v-if="!compact">
      <el-table-column prop="host" label="主机" min-width="138" show-overflow-tooltip>
        <template #default="{ row }">{{ row.host || '—' }}</template>
      </el-table-column>
      <el-table-column prop="port" label="端口" min-width="74">
        <template #default="{ row }">{{ row.port ?? '—' }}</template>
      </el-table-column>
      <el-table-column prop="appVersion" label="应用版本" min-width="102" show-overflow-tooltip>
        <template #default="{ row }">{{ row.appVersion || '—' }}</template>
      </el-table-column>
      <el-table-column prop="sdkVersion" label="SDK 版本" min-width="104" show-overflow-tooltip>
        <template #default="{ row }">{{ row.sdkVersion || '—' }}</template>
      </el-table-column>
    </template>
    <el-table-column prop="lastHeartbeatAt" label="最近心跳" :min-width="compact ? 94 : 118">
      <template #default="{ row }">
        <span :title="formatDateTime(row.lastHeartbeatAt)">{{ formatRelativeTime(row.lastHeartbeatAt) }}</span>
      </template>
    </el-table-column>
    <el-table-column v-if="canWrite && !compact" label="治理" width="102" align="right">
      <template #default="{ row }">
        <LiquidGlassButton link :loading="changing.has(row.instanceId)" :disabled="purging || !!confirming" @click="toggle(row)">
          {{ row.status === 'DISABLED' ? '解除禁用' : '禁用' }}
        </LiquidGlassButton>
      </template>
    </el-table-column>
  </el-table>

  <AppDrawer
    :model-value="!!selected" title="实例详情" size="min(480px, 96vw)" append-to-body destroy-on-close
    @update:model-value="selectedId = undefined"
  >
    <dl v-if="selected" class="activity-details">
      <dt>实例 ID</dt><dd>{{ selected.instanceId }}</dd>
      <dt>状态</dt><dd><span class="instance-status" :data-status="selected.status">{{ formatInstanceStatusLabel(selected.status) }}</span></dd>
      <dt>主机</dt><dd>{{ selected.host || '—' }}</dd>
      <dt>端口</dt><dd>{{ selected.port ?? '—' }}</dd>
      <dt>应用版本</dt><dd>{{ selected.appVersion || '—' }}</dd>
      <dt>SDK 版本</dt><dd>{{ selected.sdkVersion || '—' }}</dd>
      <dt>最近心跳</dt><dd>{{ formatDateTime(selected.lastHeartbeatAt) }}</dd>
    </dl>
    <template v-if="canWrite && selected" #footer>
      <LiquidGlassButton :loading="changing.has(selected.instanceId)" :disabled="purging || !!confirming" @click="toggle(selected)">
        {{ selected.status === 'DISABLED' ? '解除禁用' : '禁用' }}
      </LiquidGlassButton>
    </template>
  </AppDrawer>
  <AppDialog
    :model-value="!!confirming" title="禁用实例" width="min(440px, 96vw)" destroy-on-close
    @update:model-value="requested = undefined"
  >
    <p v-if="confirming" class="confirm-instance">确认禁用实例「{{ confirming.instanceId }}」？</p>
    <template #footer>
      <LiquidGlassButton @click="requested = undefined">取消</LiquidGlassButton>
      <LiquidGlassButton type="danger" :disabled="!confirming" @click="disable">确认禁用</LiquidGlassButton>
    </template>
  </AppDialog>
</template>

<style scoped>
.confirm-instance { overflow-wrap: anywhere; }
.activity-details { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 18px 24px; line-height: 1.6; }
.activity-details dt { color: var(--text-secondary); }
.activity-details dd { margin: 0; overflow-wrap: anywhere; }
.instance-status {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--text-secondary);
  white-space: nowrap;
}
.instance-status::before {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: currentColor;
  content: '';
}
.instance-status[data-status='ONLINE'] { color: var(--status-success); }
.instance-status[data-status='STALE'] { color: var(--status-warning); }
.instance-status[data-status='DISABLED'] { color: var(--status-danger); }
</style>
