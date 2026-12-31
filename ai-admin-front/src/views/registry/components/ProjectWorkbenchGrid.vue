<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, Lock } from '@element-plus/icons-vue'
import { LiquidGlassCard } from '@/components/common/liquid-glass'
import access from '@/assets/project/access.svg'
import resources from '@/assets/project/resources.svg'
import publish from '@/assets/project/publish.svg'
import type { ProjectInstance } from '@/types/registry'
import type { useRegistryProjectWorkbench } from '../composables/useRegistryProjectWorkbench'
import ProjectTaskIcon from './ProjectTaskIcon.vue'

const props = defineProps<{
  groups: ReturnType<typeof useRegistryProjectWorkbench>['workbenchGroups']['value']
  instances: ProjectInstance[]
  loadingInstances: boolean
  instancesLoadError: string
  moduleCount?: number
  capabilityCount?: number
  agentCount?: number
  workflowCount?: number
  pendingChanges?: number
}>()
const emit = defineEmits<{ instances: [], changes: [] }>()
const artwork = { access, resources, publish }
const online = computed(() => props.instances.filter(row => row.status === 'ONLINE').length)
</script>

<template>
  <section class="workbench-grid" aria-label="项目工作入口">
    <LiquidGlassCard
      v-for="group in groups"
      :key="group.key"
      source="wallpaper"
      class="workbench-card"
      :class="'workbench-card--' + group.key"
    >
      <div class="group-heading">
        <img :src="artwork[group.key]" alt="" class="group-art" />
        <h2>{{ group.title }}</h2>
        <div class="group-summary">
          <button
            v-if="group.key === 'access'"
            type="button"
            class="instance-count"
            :class="{ 'is-online': online && !instancesLoadError, 'has-error': instancesLoadError }"
            @click="emit('instances')"
          >
            <template v-if="instancesLoadError">心跳读取失败</template>
            <template v-else-if="loadingInstances && !instances.length">正在读取心跳</template>
            <template v-else-if="!instances.length">暂无实例</template>
            <template v-else>{{ online }} / {{ instances.length }} 实例在线</template>
          </button>
          <template v-else-if="group.key === 'resources'">
            <button v-if="moduleCount != null && capabilityCount != null" type="button" @click="group.open()">
              <b>{{ moduleCount }}</b> 个模块 <span>·</span> <b>{{ capabilityCount }}</b> 项能力
            </button>
          </template>
          <template v-else>
            <button v-if="agentCount != null" type="button" @click="group.agents.action()"><b>{{ agentCount }}</b> 个 Agent</button>
            <span v-if="agentCount != null && workflowCount != null">·</span>
            <button v-if="workflowCount != null" type="button" @click="group.workflows.action()"><b>{{ workflowCount }}</b> 个 Workflow</button>
          </template>
        </div>
      </div>

      <div class="task-list">
        <div v-for="item in group.items" :key="item.title" class="task-row">
          <button type="button" class="task-entry" :disabled="item.disabled" @click="item.action()">
            <span class="task-icon"><ProjectTaskIcon :name="item.icon" /></span>
            <span class="task-content">
              <strong>{{ item.title }}</strong>
              <small :title="item.desc">{{ item.desc }}</small>
            </span>
            <el-icon class="task-arrow"><Lock v-if="item.disabled" /><ArrowRight v-else /></el-icon>
          </button>
          <button
            v-if="item.showChanges && pendingChanges" type="button" class="pending"
            :aria-label="'查看业务能力变更，' + pendingChanges + ' 项待确认'" @click="emit('changes')"
          >
            {{ pendingChanges }} 项待确认
          </button>
        </div>
      </div>
    </LiquidGlassCard>
  </section>
</template>

<style scoped lang="scss">
.workbench-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: clamp(var(--layout-section-gap), 1vw, 16px);
  flex: none;
  min-width: 0;
}
.workbench-card {
  --card-padding: clamp(16px, 1.4vw, 22px);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  padding: 0 var(--card-padding) 10px;
  container-type: inline-size;

  &--access { --accent: var(--status-info); }
  &--resources { --accent: var(--brand-on-surface); }
  &--publish { --accent: color-mix(in srgb, var(--status-success) 65%, var(--status-info)); }
}
.group-heading {
  position: relative;
  isolation: isolate;
  display: grid;
  align-content: center;
  gap: 8px;
  min-height: 96px;
  border-bottom: 1px solid color-mix(in srgb, var(--accent) 14%, var(--border-glass-edge));
  &::before {
    position: absolute;
    z-index: -1;
    inset: 0 calc(-1 * var(--card-padding)) -24px;
    content: '';
    background: radial-gradient(ellipse at 92% 0%, color-mix(in srgb, var(--accent) 10%, transparent), transparent 62%);
  }
}
.group-art {
  position: absolute;
  pointer-events: none;
  z-index: -1;
  right: -14px;
  top: 0;
  width: min(50%, 188px);
  height: 100%;
  object-fit: cover;
  mask-image: linear-gradient(90deg, transparent, black 25%), linear-gradient(black 72%, transparent);
  mask-composite: intersect;
}
.group-heading h2 {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  line-height: 26px;
}
.workbench-card button {
  border: 0;
  background: none;
  font: inherit;
  color: inherit;
  padding: 0;
  cursor: pointer;
  &:focus-visible { outline: 2px solid var(--border-focus); outline-offset: 2px; }
}
.group-summary {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  line-height: 22px;
  color: var(--text-secondary);
  font-variant-numeric: tabular-nums;
  b { color: var(--text-primary); }
  button span { margin: 0 4px; }
  button:hover { text-decoration: underline; text-underline-offset: 3px; }
  .instance-count {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-weight: 500;
    &::before {
      content: '';
      width: 7px;
      height: 7px;
      background: currentColor;
      box-shadow: 0 0 0 4px color-mix(in srgb, currentColor 10%, transparent);
      border-radius: 50%;
    }
    &.is-online { color: var(--status-success); }
    &.has-error { color: var(--status-warning); }
  }
}
.task-list {
  display: grid;
  align-content: start;
  padding-top: 7px;
  margin-inline: -10px;
}
.task-row {
  display: flex;
  align-items: center;
  border-radius: var(--radius-md);
  transition: background-color var(--motion-duration-fast) ease;
  &:has(.task-entry:enabled:hover), &:focus-within { background: var(--surface-glass-inset); }
  .task-entry {
    display: flex;
    flex: 1;
    align-items: center;
    gap: 12px;
    padding: 10px 11px;
    min-height: 73px;
    min-width: 0;
    text-align: left;
    border-radius: inherit;
  }
  .pending {
    flex: none;
    margin-right: 8px;
    padding: 4px 7px;
    color: var(--status-warning);
    background: var(--status-warning-soft);
    border-radius: var(--radius-sm);
    font-size: 12px;
    &:hover { text-decoration: underline; }
  }
}
.task-icon {
  flex: none;
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  color: var(--accent);
  background: color-mix(in srgb, currentColor 10%, transparent);
  svg { width: 20px; height: 20px; }
}
.task-content {
  display: grid;
  gap: 3px;
  flex: 1;
  min-width: 0;
  strong { font-size: 15px; line-height: 23px; }
  small {
    color: var(--text-muted);
    font-size: 13px;
    line-height: 20px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}
.task-arrow { color: var(--text-muted); font-size: 14px; }
.task-row .task-entry:disabled {
  cursor: not-allowed;
  .task-icon, strong { color: var(--text-muted); }
}
.task-entry:enabled:hover .task-arrow { color: var(--accent); }
@container (max-width: 320px) {
  .group-art { width: 42%; object-fit: contain; }
  .task-row .task-entry { gap: 9px; }
  .task-row:has(.pending) .task-arrow { display: none; }
  .task-content small { font-size: 12px; }
}
@container (max-width: 290px) {
  .group-art { opacity: .8; }
}
@container (max-width: 245px) {
  .task-row { flex-wrap: wrap; }
  .task-row .pending { margin: 0 8px 8px 56px; }
}
@media (min-width: 1131px) and (max-height: 790px) {
  .group-heading { min-height: 76px; gap: 4px; }
  .task-row .task-entry { min-height: 60px; padding-block: 6px; }
}
@media (max-width: 1130px) {
  .workbench-grid { grid-template-columns: 1fr; }
  .task-list { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .group-heading { min-height: 76px; gap: 4px; }
}
@media (max-width: 940px) {
  .task-list { grid-template-columns: 1fr; }
  .task-row .task-entry { min-height: 62px; }
}
</style>
