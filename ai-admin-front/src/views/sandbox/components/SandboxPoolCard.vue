<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, CircleCloseFilled, InfoFilled, Timer, WarningFilled } from '@element-plus/icons-vue'
import { LiquidGlassButton, LiquidGlassCard } from '@/components/common/liquid-glass'
import type { SandboxEnvironment, SandboxTask } from '@/types/sandbox'
import type { SandboxPhysicalPoolSummary, SandboxPhysicalSlot } from '../sandboxModel'

const props = defineProps<{
  pool: SandboxPhysicalPoolSummary
  backend?: string
  checking?: boolean
}>()

const emit = defineEmits<{
  'select-task': [task: SandboxTask]
  'inspect-env': [env: SandboxEnvironment]
  'go-policy': []
  'run-check': []
}>()

const isDisabled = computed(() => props.backend === 'disabled')
const isOpenSandbox = computed(() => props.backend === 'opensandbox')
const nodeConcept = computed(() => (isOpenSandbox.value ? '运行底座' : '执行节点'))

const showSharedWorkerNote = computed(() => (
  props.pool.sharedWorkerIds.length > 0
  || (
    props.pool.capacityKnown
    && props.pool.logicalConcurrencySum > 0
    && props.pool.logicalConcurrencySum !== props.pool.physicalCapacity
  )
))

const cubeColumns = computed(() => {
  const cap = props.pool.physicalCapacity ?? 1
  return Math.min(12, Math.max(1, cap))
})

const workerSummaryText = computed(() => {
  const count = props.pool.workerRows.length
  if (count === 0) return `暂无${nodeConcept.value}`
  return `${count} 个${nodeConcept.value}`
})

const unknownBadge = computed(() => {
  if (isDisabled.value) return { label: '未启用', tone: 'neutral' as const }
  if (props.pool.unavailableReason === 'down') return { label: '不可用', tone: 'danger' as const }
  return { label: '待验证', tone: 'warning' as const }
})

const unverifiedCallout = computed(() => {
  if (isDisabled.value) {
    return {
      tone: 'neutral' as const,
      icon: InfoFilled,
      title: 'Skill 脚本沙箱未启用',
      description: '当前后端处于停用状态，脚本任务暂不分配并发槽位；启用后端并运行自检后将显示真实并发容量。',
      actionLabel: '查看自检项',
    }
  }
  if (props.pool.unavailableReason === 'down') {
    return {
      tone: 'danger' as const,
      icon: CircleCloseFilled,
      title: `${nodeConcept.value}当前不可用`,
      description: '服务离线或连接异常，暂时无法分配并发槽位。请检查运行状态后重新自检。',
      actionLabel: '立即自检',
    }
  }
  return {
    tone: 'warning' as const,
    icon: WarningFilled,
    title: '实际并发容量尚未同步',
    description: `尚未读取到${nodeConcept.value}的实际并发上限，运行自检后将展示实时并发槽位。`,
    actionLabel: '立即自检',
  }
})

function handleSlotClick(slot: SandboxPhysicalSlot) {
  if (slot.task) {
    emit('select-task', slot.task)
    return
  }
  if (slot.env) {
    emit('inspect-env', slot.env)
    return
  }
  emit('run-check')
}
</script>

<template>
  <LiquidGlassCard as="section" source="wallpaper" class="sandbox-pool" aria-labelledby="sandbox-pool-title">
    <div class="sandbox-pool__head">
      <div class="sandbox-pool__title-row">
        <h2 id="sandbox-pool-title">沙箱占用</h2>
        <span v-if="props.pool.capacityKnown" class="sandbox-pool__count" data-testid="sandbox-physical-count">
          {{ props.pool.busyCount }}
          <em>/ {{ props.pool.physicalCapacity }}</em>
        </span>
        <span
          v-else
          class="sandbox-pool__unknown"
          :class="`is-${unknownBadge.tone}`"
          data-testid="sandbox-physical-unknown"
        >
          {{ unknownBadge.label }}
        </span>
      </div>
      <span class="sandbox-pool__worker-tag">{{ workerSummaryText }}</span>
    </div>

    <div v-if="!props.pool.capacityKnown" class="sandbox-pool__unverified" data-testid="sandbox-pool-unverified">
      <div class="sandbox-callout" :class="`is-${unverifiedCallout.tone}`" role="status">
        <span class="sandbox-callout__icon" aria-hidden="true">
          <el-icon><component :is="unverifiedCallout.icon" /></el-icon>
        </span>
        <div class="sandbox-callout__body">
          <strong>{{ unverifiedCallout.title }}</strong>
          <p>{{ unverifiedCallout.description }}</p>
        </div>
        <LiquidGlassButton
          link
          source="backdrop"
          type="primary"
          class="sandbox-callout__action"
          :loading="props.checking"
          @click="emit('run-check')"
        >
          <span>{{ unverifiedCallout.actionLabel }}</span>
          <el-icon aria-hidden="true"><ArrowRight /></el-icon>
        </LiquidGlassButton>
      </div>
    </div>

    <div
      v-else-if="(props.pool.physicalCapacity ?? 0) <= 24"
      class="sandbox-cubes"
      :style="{ '--cube-cols': cubeColumns }"
      role="list"
      aria-label="物理沙箱并发槽位"
    >
      <button
        v-for="slot in props.pool.slots"
        :key="slot.key"
        type="button"
        role="listitem"
        class="sandbox-cube"
        :class="{ 'is-busy': slot.busy }"
        :title="slot.hint"
        :aria-label="slot.hint"
        :data-testid="`sandbox-cube-${slot.code}`"
        @click="handleSlotClick(slot)"
      >
        <svg viewBox="0 0 60 62" aria-hidden="true">
          <path class="sandbox-cube__left" d="M4 18L30 31V59L6 46Q4 45 4 42Z" />
          <path class="sandbox-cube__right" d="M56 18L30 31V59L54 46Q56 45 56 42Z" />
          <path class="sandbox-cube__up" d="M4 18L28 5Q30 4 32 5L56 18L30 32Z" />
          <path class="sandbox-cube__wire" d="M4 18L30 32L56 18M30 32V59" fill="none" stroke-width="1.6" />
          <path
            v-if="slot.busy"
            class="sandbox-cube__led"
            d="M12 33L20 37"
            stroke-width="3.2"
            stroke-linecap="round"
          />
        </svg>
        <span class="sandbox-cube__code">{{ slot.code }}</span>
      </button>
    </div>

    <div v-else class="sandbox-caprows" data-testid="sandbox-caprows">
      <button
        v-for="row in props.pool.workerRows"
        :key="row.worker.id"
        type="button"
        class="sandbox-caprows__item"
        :aria-label="`${nodeConcept} ${row.worker.id} 并发 ${row.busy} / ${row.capacity ?? '待验证'}`"
        @click="row.environments[0] ? emit('inspect-env', row.environments[0]) : emit('run-check')"
      >
        <span class="sandbox-caprows__name">
          <strong>{{ nodeConcept }} {{ row.worker.id }}</strong>
          <small v-if="row.environments.length">
            {{ row.environments.map((e) => e.name).join(' / ') }}
          </small>
        </span>
        <span class="sandbox-caprows__meter">
          <span class="sandbox-meter">
            <span
              class="sandbox-meter__bar"
              :style="{ width: row.capacity ? `${Math.min(100, (row.busy / row.capacity) * 100)}%` : '0%' }"
            />
          </span>
          <span>{{ row.busy }} / {{ row.capacity ?? '—' }}</span>
        </span>
      </button>
    </div>

    <p v-if="showSharedWorkerNote" class="sandbox-pool__shared-note" data-testid="sandbox-shared-capacity-note">
      {{ nodeConcept }}总并发容量 {{ props.pool.physicalCapacity ?? '待验证' }} · 各环境并发上限合计 {{ props.pool.logicalConcurrencySum }}，共用同一{{ nodeConcept }}时容量不叠加。
    </p>

    <div class="sandbox-pool__legend">
      <span class="sandbox-dot is-purple">运行中 <b>{{ props.pool.busyCount }}</b></span>
      <span
        class="sandbox-dot is-free"
        :title="props.pool.freeCount === null ? '运行自检后同步空闲槽位' : undefined"
      >
        空闲
        <b :class="{ 'is-placeholder': props.pool.freeCount === null }">
          {{ props.pool.freeCount ?? '—' }}
        </b>
      </span>
      <span class="sandbox-dot is-warning">排队 <b>{{ props.pool.queuedCount }}</b></span>
    </div>

    <div class="sandbox-pool__foot">
      <span class="sandbox-pool__rule">
        <el-icon aria-hidden="true"><Timer /></el-icon>
        <span>按任务分配，执行结束即释放</span>
      </span>
      <LiquidGlassButton link source="backdrop" type="primary" @click="emit('go-policy')">
        <span>分配策略</span>
        <el-icon aria-hidden="true"><ArrowRight /></el-icon>
      </LiquidGlassButton>
    </div>
  </LiquidGlassCard>
</template>

<style scoped lang="scss">
.sandbox-pool {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  height: 100%;
  box-sizing: border-box;
}

.sandbox-pool__head,
.sandbox-pool__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.sandbox-pool__title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;

  h2 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 650;
    line-height: 1.35;
  }
}

.sandbox-pool__count {
  color: var(--brand-on-surface);
  font-size: 20px;
  font-weight: 700;
  line-height: 1.1;
  font-variant-numeric: tabular-nums;

  em {
    font-style: normal;
    color: var(--text-muted);
    font-size: 14px;
    font-weight: 500;
  }
}

.sandbox-pool__unknown {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;

  &::before {
    content: '';
    width: 6px;
    height: 6px;
    border-radius: 50%;
    background: currentColor;
  }

  &.is-neutral {
    background: color-mix(in srgb, var(--text-primary) 7%, transparent);
    color: var(--text-secondary);
  }

  &.is-warning {
    border-color: color-mix(in srgb, var(--status-warning) 28%, transparent);
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  &.is-danger {
    border-color: color-mix(in srgb, var(--status-danger) 28%, transparent);
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }
}

.sandbox-pool__worker-tag {
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
}

.sandbox-pool__unverified {
  flex: 1;
  display: grid;
  align-content: center;
  min-width: 0;
}

.sandbox-callout {
  display: flex;
  align-items: flex-start;
  gap: 11px;
  width: 100%;
  min-width: 0;
  box-sizing: border-box;
  padding: 13px 14px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);

  &.is-warning {
    border-color: color-mix(in srgb, var(--status-warning) 26%, var(--border-subtle));
    background: color-mix(in srgb, var(--status-warning-soft) 72%, var(--surface-glass-inset));
  }

  &.is-danger {
    border-color: color-mix(in srgb, var(--status-danger) 26%, var(--border-subtle));
    background: color-mix(in srgb, var(--status-danger-soft) 72%, var(--surface-glass-inset));
  }
}

.sandbox-callout__icon {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--text-primary) 7%, transparent);
  color: var(--text-secondary);
  font-size: 15px;

  .sandbox-callout.is-warning & {
    background: var(--status-warning-soft);
    color: var(--status-warning);
  }

  .sandbox-callout.is-danger & {
    background: var(--status-danger-soft);
    color: var(--status-danger);
  }
}

.sandbox-callout__body {
  flex: 1;
  min-width: 0;

  strong {
    display: block;
    color: var(--text-primary);
    font-size: 13.5px;
    font-weight: 650;
    line-height: 1.4;
  }

  p {
    margin: 4px 0 0;
    color: var(--text-secondary);
    font-size: 12.5px;
    line-height: 1.55;
    overflow-wrap: anywhere;
  }
}

.sandbox-callout__action {
  align-self: center;
  flex: 0 0 auto;
}

.sandbox-cubes {
  display: grid;
  grid-template-columns: repeat(var(--cube-cols, 8), minmax(0, 1fr));
  gap: 8px;
  flex: 1;
  align-items: center;
  padding-block: 6px;
}

.sandbox-cube {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  min-width: 0;
  padding: 4px 2px;
  border: 0;
  border-radius: var(--radius-md);
  background: transparent;
  color: var(--text-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition: transform var(--motion-duration-fast) ease, color var(--motion-duration-fast) ease;

  svg {
    width: 100%;
    max-width: 48px;
    stroke: var(--border-subtle);
    stroke-linejoin: round;
    transition: transform var(--motion-duration-fast) ease;
  }

  &:hover svg {
    transform: translateY(-4px);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.sandbox-cube__left {
  fill: color-mix(in srgb, var(--brand-primary) 14%, var(--surface-solid-control));
}

.sandbox-cube__right {
  fill: color-mix(in srgb, var(--brand-primary) 24%, var(--surface-solid-panel));
}

.sandbox-cube__up {
  fill: color-mix(in srgb, var(--brand-primary) 6%, var(--surface-solid-opaque));
}

.sandbox-cube__wire {
  stroke: var(--border-glass-edge);
  opacity: 0.9;
}

.sandbox-cube__led {
  stroke: var(--text-on-brand);
}

.sandbox-cube.is-busy {
  color: var(--brand-on-surface);
  font-weight: 650;

  .sandbox-cube__left {
    fill: color-mix(in srgb, var(--brand-primary) 78%, var(--text-on-brand));
  }

  .sandbox-cube__right {
    fill: var(--brand-primary);
  }

  .sandbox-cube__up {
    fill: color-mix(in srgb, var(--brand-primary) 52%, var(--text-on-brand));
  }

  .sandbox-cube__wire {
    stroke: var(--text-on-brand);
    opacity: 0.85;
  }
}

.sandbox-caprows {
  display: grid;
  gap: 6px;
  max-height: 156px;
  overflow: auto;
}

.sandbox-caprows__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 8px 10px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background: var(--surface-glass-inset);
  color: var(--text-primary);
  font-size: 13px;
  cursor: pointer;

  &:hover {
    border-color: var(--border-focus);
  }

  &:focus-visible {
    outline: 2px solid var(--border-focus);
    outline-offset: 2px;
  }
}

.sandbox-caprows__name {
  display: grid;
  text-align: left;
  min-width: 0;

  strong {
    font-weight: 600;
  }

  small {
    color: var(--text-muted);
    font-size: 12px;
  }
}

.sandbox-caprows__meter {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
}

.sandbox-meter {
  display: inline-block;
  width: 72px;
  height: 6px;
  overflow: hidden;
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--text-primary) 11%, transparent);
  box-shadow: inset 0 0 0 1px var(--border-subtle);
}

.sandbox-meter__bar {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--brand-primary);
}

.sandbox-pool__shared-note {
  margin: 0;
  padding: 7px 11px;
  border-radius: var(--radius-md);
  border: 1px solid var(--border-subtle);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.sandbox-pool__legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 20px;
  color: var(--text-secondary);
  font-size: 13px;
}

.sandbox-dot {
  display: inline-flex;
  align-items: center;
  gap: 7px;

  &::before {
    content: '';
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--status-neutral);
  }

  b {
    color: var(--text-primary);
    font-weight: 650;
    font-variant-numeric: tabular-nums;

    &.is-placeholder {
      color: var(--text-muted);
      font-weight: 500;
    }
  }

  &.is-purple::before {
    background: var(--brand-primary);
  }

  &.is-free::before {
    background: color-mix(in srgb, var(--text-secondary) 52%, transparent);
  }

  &.is-warning::before {
    background: var(--status-warning);
  }
}

.sandbox-pool__foot {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border-divider);
  color: var(--text-secondary);
  font-size: 12.5px;
}

.sandbox-pool__rule {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

@media (max-width: 760px) {
  .sandbox-callout {
    flex-wrap: wrap;
  }

  .sandbox-callout__action {
    margin-left: auto;
  }

  .sandbox-cubes {
    grid-template-columns: repeat(6, minmax(0, 1fr));
  }
}

@media (prefers-reduced-motion: reduce) {
  .sandbox-cube,
  .sandbox-cube svg {
    transition: none;
  }
}
</style>
