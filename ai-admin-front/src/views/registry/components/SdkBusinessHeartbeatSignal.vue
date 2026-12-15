<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { formatDateTime } from '@/utils/dateTime'
import type { SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'

const props = defineProps<{
  state: SdkBusinessConnectionState
  recordedAt?: string
  observedAt: number | null
  active: boolean
}>()

const windowMs = 10 * 60_000
const clockSkewToleranceMs = 60_000
const areaGradientId = `sdk-heartbeat-area-${useId()}`

function buildEcgCycle(offset: number): string {
  const x = (delta: number) => offset + delta
  return [
    `L ${x(30)} 38`,
    `C ${x(33)} 38 ${x(35)} 32.5 ${x(38)} 32.5`,
    `C ${x(41)} 32.5 ${x(43)} 38 ${x(46)} 38`,
    `L ${x(52)} 38`,
    `L ${x(55)} 43.5`,
    `L ${x(61)} 11`,
    `L ${x(67)} 54`,
    `L ${x(71)} 38`,
    `L ${x(79)} 38`,
    `C ${x(83)} 38 ${x(86)} 29 ${x(91)} 29`,
    `C ${x(96)} 29 ${x(99)} 38 ${x(103)} 38`,
    `L ${x(120)} 38`,
  ].join(' ')
}

// Four identical 120-unit P-QRS-T cycles (480 total) inside a 3-cycle viewport (360 visible)
// let translate3d(-25%, 0, 0) loop seamlessly by exactly one cycle.
const ecgWavePath = `M 0 38 ${[0, 120, 240, 360].map(buildEcgCycle).join(' ')}`
const ecgAreaPath = `${ecgWavePath} L 480 64 L 0 64 Z`

const recordedTime = computed(() => {
  const time = props.recordedAt ? Date.parse(props.recordedAt) : NaN
  return Number.isFinite(time) ? time : null
})

const ticks = computed(() => {
  const end = props.observedAt
  return [windowMs, windowMs / 2, 0].map((offset) =>
    end === null ? '—' : formatDateTime(end - offset).slice(11, 16),
  )
})

const effectiveState = computed<SdkBusinessConnectionState>(() =>
  props.observedAt === null ? 'unknown' : props.state,
)

const markerPosition = computed(() => {
  const end = props.observedAt
  const time = recordedTime.value
  if (effectiveState.value === 'unknown' || end === null || time === null) return null
  const delta = end - time
  if (delta < -clockSkewToleranceMs || delta > windowMs) return null
  return 100 * (1 - Math.max(0, delta) / windowMs)
})

const isOnline = computed(() => effectiveState.value === 'connected')
const isLive = computed(() => isOnline.value && props.active)

const signalReadout = computed(() => ({
  connected: '实时心跳',
  disconnected: '心跳中断',
  unknown: '等待信号',
}[effectiveState.value]))

const ariaLabel = computed(() => ({
  connected: '最近 10 分钟的业务服务心跳时间轴：业务服务在线，实时心跳正常',
  disconnected: '最近 10 分钟的业务服务心跳时间轴：业务服务离线，心跳已中断',
  unknown: '最近 10 分钟的业务服务心跳时间轴：在线状态待确认',
}[effectiveState.value]))

const animatedAt = ref<number | null>(null)
let hasConfirmedSnapshot = false
let newestRecord = -Infinity

watch(
  [() => props.observedAt, effectiveState, recordedTime, () => props.active],
  ([observedAt, state, record, active]) => {
    if (!active || state !== 'connected' || animatedAt.value !== record) animatedAt.value = null
    if (observedAt === null || state === 'unknown') return

    // The registry returns the last instance record, so count a newer online timestamp only once.
    if (record !== null && record > newestRecord) {
      newestRecord = record
      if (hasConfirmedSnapshot && active && state === 'connected'
        && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
        animatedAt.value = record
      }
    }
    hasConfirmedSnapshot = true
  },
  { immediate: true },
)
</script>

<template>
  <figure
    class="sdk-heartbeat-signal"
    :data-state="effectiveState"
    :data-live="isLive ? 'true' : 'false'"
    :aria-label="ariaLabel"
  >
    <div class="sdk-heartbeat-signal__plot" aria-hidden="true">
      <div class="sdk-heartbeat-signal__hud">
        <span class="sdk-heartbeat-signal__status-tag">
          <span class="sdk-heartbeat-signal__status-dot" />
          {{ signalReadout }}
        </span>
      </div>
      <div class="sdk-heartbeat-signal__track">
        <svg
          class="sdk-heartbeat-signal__backdrop"
          viewBox="0 0 360 64"
          preserveAspectRatio="none"
          focusable="false"
          fill="none"
        >
          <line
            class="sdk-heartbeat-signal__baseline"
            x1="0"
            y1="38"
            x2="360"
            y2="38"
            vector-effect="non-scaling-stroke"
          />
        </svg>
        <div v-if="isOnline" class="sdk-heartbeat-signal__viewport">
          <svg
            class="sdk-heartbeat-signal__wave"
            viewBox="0 0 480 64"
            preserveAspectRatio="none"
            focusable="false"
            fill="none"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <defs>
              <linearGradient :id="areaGradientId" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0%" class="sdk-heartbeat-signal__area-start" />
                <stop offset="100%" class="sdk-heartbeat-signal__area-end" />
              </linearGradient>
            </defs>
            <path
              class="sdk-heartbeat-signal__area"
              :d="ecgAreaPath"
              :fill="`url(#${areaGradientId})`"
            />
            <path
              class="sdk-heartbeat-signal__line"
              :d="ecgWavePath"
              vector-effect="non-scaling-stroke"
            />
            <path
              v-if="animatedAt !== null"
              :key="animatedAt"
              class="sdk-heartbeat-signal__sweep"
              :d="ecgWavePath"
              pathLength="100"
              vector-effect="non-scaling-stroke"
              @animationend="animatedAt = null"
              @animationcancel="animatedAt = null"
            />
          </svg>
        </div>
      </div>
    </div>
    <div class="sdk-heartbeat-signal__timeline">
      <div v-if="markerPosition !== null" class="sdk-heartbeat-signal__marker-rail" aria-hidden="true">
        <span
          class="sdk-heartbeat-signal__marker"
          :class="{ 'is-confirmed': animatedAt !== null }"
          :style="{ insetInlineStart: `${markerPosition}%` }"
        />
      </div>
      <div class="sdk-heartbeat-signal__axis">
        <span>{{ ticks[0] }}</span>
        <span>{{ ticks[1] }}</span>
        <span>{{ ticks[2] }}</span>
      </div>
    </div>
  </figure>
</template>

<style scoped lang="scss">
.sdk-heartbeat-signal {
  --heartbeat-track: var(--status-neutral-soft);
  --heartbeat-ink: var(--status-neutral);
  --heartbeat-border: var(--border-subtle);
  --heartbeat-axis-inset: 12px;
  --heartbeat-cycle-period: 2.6s;
  margin: 0;
  min-width: 0;

  &[data-state='connected'] {
    --heartbeat-track: var(--status-success-soft);
    --heartbeat-ink: var(--status-success);
    --heartbeat-border: color-mix(in srgb, var(--status-success) 26%, var(--border-subtle));
  }

  &[data-state='disconnected'] {
    --heartbeat-track: var(--status-danger-soft);
    --heartbeat-ink: var(--status-danger);
    --heartbeat-border: color-mix(in srgb, var(--status-danger) 28%, var(--border-subtle));
  }

  &[data-state='connected'] .sdk-heartbeat-signal__baseline {
    opacity: 0.16;
    stroke-width: 1;
    stroke-dasharray: none;
  }

  &[data-state='disconnected'] .sdk-heartbeat-signal__baseline {
    opacity: 0.78;
    stroke-width: 1.8;
    stroke-dasharray: 5 5;
  }

  &[data-state='connected'] .sdk-heartbeat-signal__marker {
    box-shadow: 0 0 8px color-mix(in srgb, var(--heartbeat-ink) 64%, transparent);
  }

  &[data-state='disconnected'] .sdk-heartbeat-signal__marker {
    background: var(--surface-solid-panel);
    box-shadow: inset 0 0 0 2px var(--heartbeat-ink);
  }

  &[data-live='true'] .sdk-heartbeat-signal__wave {
    animation: sdk-heartbeat-scroll var(--heartbeat-cycle-period) linear infinite;
  }

  &[data-live='true'] .sdk-heartbeat-signal__status-dot::after {
    animation: sdk-heartbeat-beacon 2.2s ease-out infinite;
  }

  &[data-live='true'] .sdk-heartbeat-signal__marker::after {
    animation: sdk-heartbeat-beacon var(--heartbeat-cycle-period) ease-out infinite;
  }
}

.sdk-heartbeat-signal__plot {
  padding: 7px var(--heartbeat-axis-inset) 4px;
  border: 1px solid var(--heartbeat-border);
  border-radius: var(--radius-md);
  background:
    radial-gradient(circle, color-mix(in srgb, var(--heartbeat-ink) 20%, transparent) 0.75px, transparent 1px) center / 12px 12px,
    var(--heartbeat-track);
  transition:
    border-color var(--motion-duration-normal) ease,
    background-color var(--motion-duration-normal) ease;
}

.sdk-heartbeat-signal__hud {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 2px;
}

.sdk-heartbeat-signal__status-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--heartbeat-ink);
  font-size: 11px;
  font-weight: 650;
  line-height: 1.25;
  letter-spacing: 0.01em;
}

.sdk-heartbeat-signal__status-dot {
  position: relative;
  display: inline-block;
  flex: 0 0 7px;
  width: 7px;
  height: 7px;
  border-radius: var(--radius-pill);
  background: var(--heartbeat-ink);

  &::after {
    position: absolute;
    inset: -3px;
    border-radius: var(--radius-pill);
    border: 1.5px solid var(--heartbeat-ink);
    opacity: 0;
    content: '';
  }

  .sdk-heartbeat-signal[data-state='disconnected'] &,
  .sdk-heartbeat-signal[data-state='unknown'] & {
    background: transparent;
    box-shadow: inset 0 0 0 1.6px var(--heartbeat-ink);
  }
}

.sdk-heartbeat-signal__track {
  position: relative;
  height: 54px;
}

.sdk-heartbeat-signal__backdrop {
  position: absolute;
  inset: 0;
  display: block;
  width: 100%;
  height: 100%;
}

.sdk-heartbeat-signal__viewport {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  mask-image: linear-gradient(90deg, transparent 0%, #000 14%, #000 94%, transparent 100%);
  -webkit-mask-image: linear-gradient(90deg, transparent 0%, #000 14%, #000 94%, transparent 100%);
}

.sdk-heartbeat-signal__wave {
  display: block;
  width: calc(400% / 3);
  height: 100%;
  will-change: transform;
}

.sdk-heartbeat-signal__area-start {
  stop-color: var(--heartbeat-ink);
  stop-opacity: 0.22;
}

.sdk-heartbeat-signal__area-end {
  stop-color: var(--heartbeat-ink);
  stop-opacity: 0;
}

.sdk-heartbeat-signal__baseline {
  stroke: var(--heartbeat-ink);
  opacity: 0.55;
  stroke-width: 1.4;
  stroke-dasharray: 2 5;
}

.sdk-heartbeat-signal__line {
  stroke: var(--heartbeat-ink);
  opacity: 0.9;
  stroke-width: 1.9;
  filter: drop-shadow(0 0 2.5px color-mix(in srgb, var(--heartbeat-ink) 45%, transparent));
}

.sdk-heartbeat-signal__sweep {
  opacity: 0;
  stroke: var(--heartbeat-ink);
  stroke-width: 2.8;
  stroke-dasharray: 14 104;
  filter: drop-shadow(0 0 5px var(--heartbeat-ink));
  animation: sdk-heartbeat-sweep 1.4s ease-out;
}

.sdk-heartbeat-signal__timeline {
  position: relative;
  margin-top: 8px;
}

.sdk-heartbeat-signal__marker-rail {
  position: absolute;
  inset: 0 var(--heartbeat-axis-inset) auto;
  height: 0;
  pointer-events: none;
}

.sdk-heartbeat-signal__marker {
  position: absolute;
  inset-block-start: 0;
  width: 8px;
  height: 8px;
  border-radius: var(--radius-pill);
  background: var(--heartbeat-ink);
  transform: translate(-50%, -50%);
  z-index: 1;

  &::after {
    position: absolute;
    inset: -3px;
    border-radius: var(--radius-pill);
    border: 1.5px solid var(--heartbeat-ink);
    opacity: 0;
    content: '';
  }

  &.is-confirmed::after {
    animation: sdk-heartbeat-confirm 1.2s ease-out;
  }
}

.sdk-heartbeat-signal__axis {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 0 var(--heartbeat-axis-inset);
  border-top: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  line-height: 1.35;

  span {
    position: relative;
    padding-top: 6px;
    text-align: center;

    &::before {
      position: absolute;
      inset: -2px auto auto 50%;
      width: 1px;
      height: 4px;
      background: var(--text-muted);
      content: '';
    }

    &:first-child {
      text-align: start;

      &::before { inset-inline-start: 0; }
    }

    &:last-child {
      text-align: end;

      &::before { inset-inline-start: 100%; }
    }
  }
}

@keyframes sdk-heartbeat-scroll {
  from { transform: translate3d(0, 0, 0); }
  to { transform: translate3d(-25%, 0, 0); }
}

@keyframes sdk-heartbeat-beacon {
  0% { transform: scale(0.75); opacity: 0.72; }
  70% { transform: scale(1.75); opacity: 0; }
  100% { transform: scale(1.75); opacity: 0; }
}

@keyframes sdk-heartbeat-confirm {
  0% { transform: scale(0.8); opacity: 0.95; }
  100% { transform: scale(2.4); opacity: 0; }
}

@keyframes sdk-heartbeat-sweep {
  0% { stroke-dashoffset: 14; opacity: 0; }
  14% { opacity: 1; }
  82% { opacity: 1; }
  100% { stroke-dashoffset: -100; opacity: 0; }
}

@media (prefers-reduced-motion: reduce) {
  .sdk-heartbeat-signal__wave,
  .sdk-heartbeat-signal__status-dot::after,
  .sdk-heartbeat-signal__marker::after {
    animation: none !important;
  }

  .sdk-heartbeat-signal__sweep {
    display: none;
    animation: none;
  }
}
</style>
