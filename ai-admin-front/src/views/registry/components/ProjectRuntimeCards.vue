<script setup lang="ts">
import { computed } from 'vue'
import { List } from '@element-plus/icons-vue'
import { LiquidGlassCard, LiquidGlassButton } from '@/components/common/liquid-glass'
import type { ProjectInstance } from '@/types/registry'
import { formatDateTime } from '@/utils/dateTime'
import type { SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'
import ProjectAccessChecks from './ProjectAccessChecks.vue'
import SdkBusinessHeartbeatSignal from './SdkBusinessHeartbeatSignal.vue'

const props = defineProps<{
  projectId: number
  projectCode: string
  instances: ProjectInstance[]
  observedAt: number | null
  error: string
  loading: boolean
  canWrite: boolean
  canOpenAccess: boolean
  refreshTrigger: number
}>()
const emit = defineEmits<{ showInstances: [], refreshInstances: [] }>()

const online = computed(() => props.instances.filter(row => row.status === 'ONLINE'))
const connection = computed<SdkBusinessConnectionState>(() => {
  if (props.error || props.observedAt == null || !props.instances.length) return 'unknown'
  return online.value.length ? 'connected' : 'disconnected'
})
const label = computed(() => {
  if (props.error) return '心跳读取失败'
  if (props.observedAt == null) return '正在读取心跳'
  if (!props.instances.length) return '还未注册'
  return online.value.length ? '已在线' : '未在线'
})
// The registry sorts records by heartbeat time, including disabled and stale instances.
const lastHeartbeat = computed(() => (online.value.length ? online.value : props.instances)
  .find(row => row.lastHeartbeatAt)?.lastHeartbeatAt)
</script>

<template>
  <section class="project-runtime" aria-label="项目运行状态">
    <ProjectAccessChecks
      v-if="canOpenAccess" :project-id="projectId" :project-code="projectCode"
      :connection="connection" :loading-instances="loading" :can-write="canWrite"
      :refresh-trigger="refreshTrigger" @refresh-instances="emit('refreshInstances')"
    />
    <LiquidGlassCard class="runtime-card heartbeat" source="wallpaper" aria-label="业务服务心跳">
      <header>
        <h2>
          <svg viewBox="0 0 20 20" fill="none" aria-hidden="true">
            <path d="M1.5 10h4l2.4-6 3.7 12 2.4-6h4.5" stroke="currentColor"
              stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          业务服务心跳
          <span role="status" class="heartbeat-state" :data-state="connection">{{ label }}</span>
        </h2>
        <LiquidGlassButton link :icon="List" aria-haspopup="dialog" @click="emit('showInstances')">实例心跳</LiquidGlassButton>
      </header>
      <p v-if="error" role="alert" class="runtime-note">
        暂时无法确认业务服务是否在线。
        <LiquidGlassButton link type="primary" :loading="loading" @click="emit('refreshInstances')">重新读取心跳</LiquidGlassButton>
      </p>
      <SdkBusinessHeartbeatSignal
        v-else :key="projectCode" :state="connection" :observed-at="observedAt"
        :recorded-at="lastHeartbeat" active
      />
      <ul class="runtime-rows">
        <li><span>在线实例数</span><span>{{ error || observedAt == null ? '—' : online.length }}</span></li>
        <li v-if="error">
          <span>上次成功读取</span><span>{{ observedAt == null ? '暂无记录' : formatDateTime(observedAt) }}</span>
        </li>
        <li v-else>
          <span>{{ online.length ? '最近有效心跳' : '最近实例记录' }}</span>
          <time v-if="lastHeartbeat" :datetime="lastHeartbeat">{{ formatDateTime(lastHeartbeat) }}</time>
          <span v-else>{{ loading ? '—' : '暂无记录' }}</span>
        </li>
      </ul>
    </LiquidGlassCard>
  </section>
</template>

<style scoped lang="scss">
@use '../styles/projectRuntimeCard';

.project-runtime {
  display: grid;
  flex: none;
  grid-template-columns: repeat(auto-fit, minmax(min(380px, 100%), 1fr));
  gap: clamp(var(--layout-section-gap), 1vw, 16px);
}
.heartbeat {
  svg { width: 19px; height: 19px; color: var(--status-success); }
  .runtime-rows { margin-top: 12px; color: var(--text-secondary); font-size: 13px; }
  li { min-height: 32px; flex-wrap: wrap; gap: 4px 12px; }
  li > :last-child { color: var(--text-primary); font-variant-numeric: tabular-nums; }
}
.heartbeat-state {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
  background: var(--status-neutral-soft);
  &[data-state='connected'] { color: var(--status-success); background: var(--status-success-soft); }
  &[data-state='disconnected'] { color: var(--status-danger); background: var(--status-danger-soft); }
  &::before { content: ''; width: 7px; height: 7px; border-radius: 50%; background: currentColor; }
}
</style>
