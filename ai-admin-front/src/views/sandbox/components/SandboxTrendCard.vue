<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import { DataLine } from '@element-plus/icons-vue'
import { LiquidGlassCard } from '@/components/common/liquid-glass'
import type { SandboxTrendPeriod, SandboxTrendSummary } from '../sandboxModel'

const props = defineProps<{
  trend: SandboxTrendSummary
  period: SandboxTrendPeriod
  unavailable?: boolean
}>()

const emit = defineEmits<{
  'update:period': [period: SandboxTrendPeriod]
}>()

const hoverIndex = ref(-1)
const gradientId = `sandbox-trend-fill-${useId()}`

const periods: ReadonlyArray<{ value: SandboxTrendPeriod; label: string }> = [
  { value: '24h', label: '近 24 小时' },
  { value: '7d', label: '近 7 天' },
]

function formatMetricDisplay(raw: string): { text: string; muted: boolean; title?: string } {
  if (props.unavailable || raw === '不可用') {
    return { text: '—', muted: true, title: '执行记录暂不可用' }
  }
  if (raw === '待验证') {
    return { text: '—', muted: true, title: '当前时段尚无已完成的任务样本' }
  }
  return { text: raw, muted: false }
}

const stats = computed(() => [
  {
    key: 'count',
    label: '执行次数',
    ...formatMetricDisplay(props.unavailable ? '不可用' : props.trend.totalText),
  },
  {
    key: 'rate',
    label: '成功率',
    ...formatMetricDisplay(props.unavailable ? '不可用' : props.trend.successRateText),
  },
  {
    key: 'avg',
    label: '平均耗时',
    ...formatMetricDisplay(props.unavailable ? '不可用' : props.trend.avgDurationText),
  },
])

const hoveredBucket = computed(() => {
  if (hoverIndex.value < 0 || hoverIndex.value >= props.trend.buckets.length) return null
  return props.trend.buckets[hoverIndex.value]
})

const tooltipLeftPercent = computed(() => {
  if (props.trend.buckets.length <= 1 || hoverIndex.value < 0) return 50
  const raw = (hoverIndex.value / (props.trend.buckets.length - 1)) * 100
  return Math.min(84, Math.max(16, raw))
})

function selectPeriod(next: SandboxTrendPeriod) {
  hoverIndex.value = -1
  emit('update:period', next)
}
</script>

<template>
  <LiquidGlassCard as="section" source="wallpaper" class="sandbox-chart" aria-labelledby="sandbox-chart-title">
    <div class="sandbox-chart__head">
      <h2 id="sandbox-chart-title">执行趋势</h2>
      <div class="sandbox-switcher" role="group" aria-label="趋势时间范围">
        <button
          v-for="option in periods"
          :key="option.value"
          type="button"
          :class="{ 'is-selected': props.period === option.value }"
          :aria-pressed="props.period === option.value"
          @click="selectPeriod(option.value)"
        >
          {{ option.label }}
        </button>
      </div>
    </div>

    <div class="sandbox-chart__stats" data-testid="sandbox-trend-stats">
      <div v-for="item in stats" :key="item.key" class="sandbox-chart__stat" :title="item.title">
        <small>{{ item.label }}</small>
        <strong :class="{ 'is-muted': item.muted }">{{ item.text }}</strong>
      </div>
    </div>

    <div
      v-if="!props.unavailable && props.trend.periodTaskCount > 0"
      class="sandbox-chart__plot-wrap"
      @mouseleave="hoverIndex = -1"
    >
      <div class="sandbox-chart__plot">
        <svg viewBox="0 0 400 80" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient :id="gradientId" x1="0" x2="0" y1="0" y2="1">
              <stop offset="0%" class="sandbox-chart__stop-start" />
              <stop offset="100%" class="sandbox-chart__stop-end" />
            </linearGradient>
          </defs>
          <path
            class="sandbox-chart__grid"
            d="M0 16H400M0 46H400M0 76H400"
            stroke-dasharray="4 4"
          />
          <path :d="props.trend.areaPath" :fill="`url(#${gradientId})`" />
          <path
            class="sandbox-chart__line"
            :d="props.trend.curvePath"
            fill="none"
            stroke-width="2.5"
            stroke-linecap="round"
            vector-effect="non-scaling-stroke"
          />
        </svg>

        <div class="sandbox-chart__hover">
          <div
            v-for="bucket in props.trend.buckets"
            :key="bucket.index"
            class="sandbox-chart__hover-col"
            @mouseenter="hoverIndex = bucket.index"
          />
        </div>

        <div
          v-if="hoveredBucket"
          class="sandbox-chart__tip"
          :style="{ left: `${tooltipLeftPercent}%` }"
        >
          {{ hoveredBucket.label }} · {{ hoveredBucket.count }} 次
        </div>
      </div>

      <div class="sandbox-chart__axis">
        <span v-for="axisIdx in props.trend.axisIndices" :key="axisIdx">
          {{ props.trend.buckets[axisIdx]?.label }}
        </span>
      </div>
    </div>

    <div v-else class="sandbox-chart__empty" data-testid="sandbox-trend-empty">
      <span class="sandbox-chart__empty-icon" aria-hidden="true">
        <el-icon><DataLine /></el-icon>
      </span>
      <p>
        <template v-if="props.unavailable">
          执行记录暂不可用，待服务恢复后展示趋势
        </template>
        <template v-else-if="props.trend.hasRecordedTasks">
          所选时段内暂无执行记录
        </template>
        <template v-else>
          暂无执行记录，产生真实任务后自动生成趋势
        </template>
      </p>
    </div>
  </LiquidGlassCard>
</template>

<style scoped lang="scss">
.sandbox-chart {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  height: 100%;
  box-sizing: border-box;
}

.sandbox-chart__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;

  h2 {
    margin: 0;
    color: var(--text-primary);
    font-size: 16px;
    font-weight: 650;
    line-height: 1.35;
  }
}

.sandbox-switcher {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);

  button {
    height: 26px;
    padding: 0 11px;
    border: 0;
    border-radius: var(--radius-pill);
    background: transparent;
    color: var(--text-secondary);
    font-size: 12px;
    font-weight: 500;
    cursor: pointer;
    white-space: nowrap;
    transition:
      background-color var(--motion-duration-fast) ease,
      color var(--motion-duration-fast) ease;

    &:hover:not(.is-selected) {
      color: var(--text-primary);
    }

    &.is-selected {
      background: var(--surface-solid-control);
      color: var(--text-primary);
      box-shadow: var(--inner-highlight);
      font-weight: 650;
    }

    &:focus-visible {
      outline: 2px solid var(--border-focus);
      outline-offset: 1px;
    }
  }
}

.sandbox-chart__stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  padding: 2px 0;
}

.sandbox-chart__stat {
  min-width: 0;
  padding-left: 12px;
  border-left: 1px solid var(--border-divider);

  &:first-child {
    padding-left: 0;
    border-left: 0;
  }

  small {
    display: block;
    color: var(--text-secondary);
    font-size: 12px;
  }

  strong {
    display: block;
    margin-top: 4px;
    color: var(--text-primary);
    font-size: 22px;
    font-weight: 700;
    line-height: 1.15;
    letter-spacing: -0.02em;
    font-variant-numeric: tabular-nums;

    &.is-muted {
      color: var(--text-muted);
      font-weight: 500;
    }
  }
}

.sandbox-chart__plot-wrap {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 92px;
}

.sandbox-chart__plot {
  position: relative;
  flex: 1;
  min-height: 74px;

  svg {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    overflow: visible;
  }
}

.sandbox-chart__stop-start {
  stop-color: var(--brand-primary);
  stop-opacity: 0.32;
}

.sandbox-chart__stop-end {
  stop-color: var(--brand-primary);
  stop-opacity: 0.02;
}

.sandbox-chart__grid {
  stroke: var(--border-readable);
  opacity: 0.45;
}

.sandbox-chart__line {
  stroke: var(--brand-primary);
}

.sandbox-chart__hover {
  position: absolute;
  inset: 0;
  display: flex;
}

.sandbox-chart__hover-col {
  flex: 1;

  &:hover {
    background: var(--surface-hover);
    border-left: 1px dashed var(--border-focus);
  }
}

.sandbox-chart__tip {
  position: absolute;
  top: 0;
  transform: translateX(-50%);
  padding: 4px 9px;
  border-radius: var(--radius-sm);
  background: var(--surface-solid-overlay);
  border: 1px solid var(--border-subtle);
  box-shadow: var(--shadow-panel);
  color: var(--text-primary);
  font-size: 12px;
  pointer-events: none;
  white-space: nowrap;
}

.sandbox-chart__axis {
  display: flex;
  justify-content: space-between;
  margin-top: 6px;
  color: var(--text-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.sandbox-chart__empty {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  gap: 10px;
  min-height: 78px;
  padding: 14px 16px;
  border: 1px dashed color-mix(in srgb, var(--border-readable) 72%, transparent);
  border-radius: var(--radius-lg);
  background: var(--surface-glass-inset);
  color: var(--text-secondary);
  font-size: 12.5px;

  p {
    margin: 0;
    line-height: 1.5;
  }
}

.sandbox-chart__empty-icon {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--text-primary) 7%, transparent);
  color: var(--text-secondary);
  font-size: 14px;
}
</style>
