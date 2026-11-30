<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { formatDateTime } from '@/utils/dateTime'
import type { SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'

const props = defineProps<{
  state: SdkBusinessConnectionState
  recordedAt?: string
  observedAt: number | null
  active: boolean
}>()

const windowMs = 10 * 60_000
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
const markerPosition = computed(() => {
  const end = props.observedAt
  const time = recordedTime.value
  if (props.state === 'unknown' || end === null || time === null) return null
  const position = 100 * (1 - (end - time) / windowMs)
  return position >= 0 && position <= 100 ? position : null
})

const waveform = computed(() => {
  if (props.state !== 'connected' || markerPosition.value === null) return ''
  const end = markerPosition.value
  const step = Math.min(end / 6, 2.5)
  if (step < 0.5) return `M 0 30 H ${end}`
  return `M 0 30 H ${end - 6 * step}
    Q ${end - 5.5 * step} 30 ${end - 5 * step} 24
    L ${end - 4 * step} 15 Q ${end - 3.6 * step} 12 ${end - 3.2 * step} 16
    L ${end - 2.2 * step} 42 Q ${end - 1.9 * step} 46 ${end - 1.5 * step} 42
    L ${end - 0.6 * step} 33 Q ${end - 0.4 * step} 30 ${end} 30`
})

const animatedAt = ref<number | null>(null)
let hasConfirmedSnapshot = false
let newestRecord = -Infinity

watch(
  [() => props.observedAt, () => props.state, recordedTime, () => props.active],
  ([observedAt, state, record, active]) => {
    if (!active || state !== 'connected' || animatedAt.value !== record) animatedAt.value = null
    if (observedAt === null || state === 'unknown') return

    // The registry returns the last instance record, so count a newer online timestamp only once.
    if (record !== null && record > newestRecord) {
      newestRecord = record
      if (hasConfirmedSnapshot && active && waveform.value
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
  <figure class="sdk-heartbeat-signal" :data-state="state" aria-label="最近 10 分钟的业务服务心跳时间轴">
    <div class="sdk-heartbeat-signal__plot" aria-hidden="true">
      <div class="sdk-heartbeat-signal__track">
        <svg viewBox="0 0 100 60" preserveAspectRatio="none" focusable="false" fill="none" stroke-linecap="round">
          <path
            class="sdk-heartbeat-signal__baseline"
            :d="waveform ? `M ${markerPosition} 30 H 100` : 'M 0 30 H 100'"
            vector-effect="non-scaling-stroke"
          />
          <path v-if="waveform" class="sdk-heartbeat-signal__line" :d="waveform" vector-effect="non-scaling-stroke" />
          <path
            v-if="waveform && animatedAt !== null"
            :key="animatedAt"
            class="sdk-heartbeat-signal__sweep"
            :d="waveform"
            pathLength="100"
            vector-effect="non-scaling-stroke"
            @animationend="animatedAt = null"
            @animationcancel="animatedAt = null"
          />
        </svg>
        <span
          v-if="markerPosition !== null"
          class="sdk-heartbeat-signal__marker"
          :style="{ insetInlineStart: `${markerPosition}%` }"
        ></span>
      </div>
    </div>
    <div class="sdk-heartbeat-signal__axis">
      <span>{{ ticks[0] }}</span>
      <span>{{ ticks[1] }}</span>
      <span>{{ ticks[2] }}</span>
    </div>
  </figure>
</template>

<style scoped lang="scss">
.sdk-heartbeat-signal {
  --heartbeat-track: var(--status-neutral-soft);
  --heartbeat-ink: var(--status-neutral);
  --heartbeat-axis-inset: 12px;
  margin: 0;
  min-width: 0;

  &[data-state='connected'] {
    --heartbeat-track: var(--brand-soft-bg);
    --heartbeat-ink: var(--brand-on-surface);
  }

  &[data-state='connected'] .sdk-heartbeat-signal__baseline {
    opacity: 0.2;
    stroke-dasharray: none;
  }

  &[data-state='connected'] .sdk-heartbeat-signal__marker {
    box-shadow: 0 0 8px color-mix(in srgb, var(--heartbeat-ink) 58%, transparent);
  }
}

.sdk-heartbeat-signal__plot {
  padding-inline: var(--heartbeat-axis-inset);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
  background:
    radial-gradient(circle, color-mix(in srgb, var(--heartbeat-ink) 22%, transparent) 0.75px, transparent 1px) center / 12px 12px,
    var(--heartbeat-track);
}

.sdk-heartbeat-signal__track {
  position: relative;

  svg {
    display: block;
    width: 100%;
    height: 66px;
    overflow: visible;
  }
}

.sdk-heartbeat-signal__baseline {
  stroke: var(--heartbeat-ink);
  opacity: 0.65;
  stroke-width: 1.5;
  stroke-dasharray: 1 5;
}

.sdk-heartbeat-signal__line {
  stroke: var(--heartbeat-ink);
  opacity: 0.78;
  stroke-width: 1.8;
  stroke-linejoin: round;
}

.sdk-heartbeat-signal__sweep {
  opacity: 0;
  stroke: var(--heartbeat-ink);
  stroke-width: 2.6;
  stroke-dasharray: 17 104;
  filter: drop-shadow(0 0 3px var(--heartbeat-ink));
  animation: sdk-heartbeat-sweep 1.45s ease-out;
}

.sdk-heartbeat-signal__marker {
  position: absolute;
  inset-block-start: 50%;
  width: 7px;
  height: 7px;
  border-radius: var(--radius-pill);
  background: var(--heartbeat-ink);
  transform: translate(-50%, -50%);
}

.sdk-heartbeat-signal__axis {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 7px var(--heartbeat-axis-inset) 0;
  border-top: 1px solid var(--border-divider);
  color: var(--text-muted);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  line-height: 1.35;

  span {
    position: relative;
    padding-top: 5px;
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

@keyframes sdk-heartbeat-sweep {
  0% { stroke-dashoffset: 17; opacity: 0; }
  14% { opacity: 1; }
  82% { opacity: 1; }
  100% { stroke-dashoffset: -100; opacity: 0; }
}

@media (prefers-reduced-motion: reduce) {
  .sdk-heartbeat-signal__sweep {
    display: none;
    animation: none;
  }
}
</style>
