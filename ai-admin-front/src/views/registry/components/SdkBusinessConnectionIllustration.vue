<script setup lang="ts">
import { useId } from 'vue'
import type { SdkBusinessConnectionState } from '../sdkAccessWizardViewModel'

defineProps<{ state: SdkBusinessConnectionState; statusLabel: string }>()

const id = `sdk-business-cable-${useId()}`
const fiberGradientId = `${id}-fiber`
const fiberMaskId = `${id}-mask`
const packetGradientId = `${id}-packet`
const socketGlowId = `${id}-socket`
// Coordinates follow the glass core and inner connector in the connected artwork.
const cableCorePath = 'M 474 202 H 574 C 602 202 610 181 640 181 H 752'
const connectorCorePath = 'M 752 181 H 794'
</script>

<template>
  <figure class="sdk-business-connection" :data-state="state">
    <span class="sdk-business-connection__status" role="status" aria-label="业务系统与 ReachAI 的连接状态">
      {{ statusLabel }}
    </span>
    <div class="sdk-business-connection__art" aria-hidden="true">
      <img
        v-show="state !== 'connected'"
        src="/sdk-access-system-to-reachai.webp"
        width="1188" height="360" alt=""
      />
      <img
        v-show="state === 'connected'"
        src="/sdk-access-system-to-reachai-connected.webp"
        width="1188" height="360" alt=""
      />
      <svg
        v-if="state === 'connected'"
        class="sdk-business-connection__signal"
        viewBox="0 0 1188 360"
        focusable="false"
      >
        <defs>
          <linearGradient :id="fiberGradientId">
            <stop offset="0%" class="sdk-business-connection__signal-start" />
            <stop offset="100%" class="sdk-business-connection__signal-end" />
          </linearGradient>
          <linearGradient :id="packetGradientId">
            <stop offset="0%" class="sdk-business-connection__signal-start" stop-opacity="0" />
            <stop offset="34%" class="sdk-business-connection__signal-start" stop-opacity=".18" />
            <stop offset="66%" class="sdk-business-connection__signal-start" stop-opacity=".8" />
            <stop offset="84%" class="sdk-business-connection__signal-focus" />
            <stop offset="95%" class="sdk-business-connection__signal-end" stop-opacity=".84" />
            <stop offset="100%" class="sdk-business-connection__signal-end" stop-opacity="0" />
          </linearGradient>
          <radialGradient :id="socketGlowId">
            <stop offset="0%" class="sdk-business-connection__signal-focus" stop-opacity=".58" />
            <stop offset="56%" class="sdk-business-connection__signal-end" stop-opacity=".23" />
            <stop offset="100%" class="sdk-business-connection__signal-end" stop-opacity="0" />
          </radialGradient>
          <mask :id="fiberMaskId" maskUnits="userSpaceOnUse" x="468" y="155" width="336" height="67">
            <g fill="none" stroke="white">
              <path :d="cableCorePath" stroke-width="8" opacity=".22" />
              <path :d="cableCorePath" stroke-width="3.5" />
              <path :d="connectorCorePath" stroke-width="3" opacity=".54" />
            </g>
          </mask>
        </defs>
        <path
          class="sdk-business-connection__line"
          :d="cableCorePath"
          :stroke="`url(#${fiberGradientId})`"
          fill="none"
        />
        <g :mask="`url(#${fiberMaskId})`">
          <rect
            class="sdk-business-connection__pulse"
            x="358" width="116" height="360"
            :fill="`url(#${packetGradientId})`"
          />
        </g>
        <g class="sdk-business-connection__socket">
          <ellipse cx="802" cy="181" rx="10" ry="25" :fill="`url(#${socketGlowId})`" />
          <path d="M 805 160 Q 807 163 807 169 V 193 Q 807 199 805 202" />
        </g>
      </svg>
    </div>
    <figcaption class="sdk-business-connection__endpoints">
      <span>业务系统</span>
      <span>ReachAI</span>
    </figcaption>
  </figure>
</template>

<style scoped lang="scss">
.sdk-business-connection {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 0;
  margin: 0;
  text-align: center;
}

.sdk-business-connection__status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  margin-bottom: 10px;
  border: 1px solid var(--border-glass-edge);
  border-radius: var(--radius-pill);
  background: var(--surface-glass-inset);
  box-shadow: var(--glass-rim-double);
  color: var(--text-secondary);
  font-size: 12px;
  font-weight: 650;
  line-height: 1.4;

  &::before {
    content: '';
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--status-warning);
    box-shadow: 0 0 0 3px var(--status-warning-soft);
  }
}

.sdk-business-connection[data-state='connected'] .sdk-business-connection__status {
  border-color: color-mix(in srgb, var(--status-success) 28%, var(--border-glass-edge));
  color: var(--status-success);

  &::before {
    background: var(--status-success);
    box-shadow: 0 0 0 3px var(--status-success-soft);
  }
}

.sdk-business-connection[data-state='unknown'] .sdk-business-connection__status::before {
  background: var(--status-neutral);
  box-shadow: 0 0 0 3px var(--status-neutral-soft);
}

.sdk-business-connection__art {
  position: relative;
  width: 100%;
  overflow: visible;
  aspect-ratio: 1188 / 276;

  &::before {
    content: '';
    position: absolute;
    inset: -12% 14%;
    border-radius: 50%;
    background: radial-gradient(closest-side, rgb(var(--brand-primary-rgb) / 0.14), transparent 76%);
    pointer-events: none;
  }

  > img,
  > svg {
    position: absolute;
    inset: 50% 0 auto;
    display: block;
    width: 100%;
    height: auto;
    transform: translateY(-50%);
  }

  > img {
    filter: drop-shadow(0 14px 22px rgb(var(--brand-primary-rgb) / 0.14));
  }
}

.sdk-business-connection[data-state='connected'] .sdk-business-connection__art::before {
  background: radial-gradient(closest-side, rgb(var(--brand-primary-rgb) / 0.24), transparent 74%);
}

.sdk-business-connection__endpoints {
  display: flex;
  justify-content: space-between;
  width: 100%;
  margin-top: 8px;
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 650;
  letter-spacing: 0.01em;

  > span:first-child {
    width: 46%;
  }

  > span:last-child {
    width: 39%;
  }
}

.sdk-business-connection__signal {
  --cable-pulse-period: 2.65s;
  pointer-events: none;
}

.sdk-business-connection__signal-start {
  stop-color: var(--status-info);
}

.sdk-business-connection__signal-end {
  stop-color: var(--brand-hover);
}

.sdk-business-connection__signal-focus {
  stop-color: color-mix(in srgb, var(--status-info) 48%, var(--text-on-brand));
}

.sdk-business-connection__line {
  stroke-width: 2;
  opacity: 0.28;
}

.sdk-business-connection__pulse {
  animation: sdk-cable-flow var(--cable-pulse-period) linear infinite;
}

.sdk-business-connection__socket {
  opacity: 0;
  animation: sdk-cable-receive var(--cable-pulse-period) ease-out infinite;

  path {
    fill: none;
    stroke: var(--brand-hover);
    stroke-width: 2.2;
    stroke-linecap: round;
    opacity: 0.62;
  }
}

@keyframes sdk-cable-flow {
  // Move the SVG geometry so the packet and fiber mask are rasterized together.
  from { x: 358px; }
  to { x: 806px; }
}

@keyframes sdk-cable-receive {
  0%, 71%, 94%, 100% { opacity: 0; }
  79% { opacity: 1; }
}

@media (prefers-reduced-motion: reduce) {
  .sdk-business-connection__pulse,
  .sdk-business-connection__socket {
    display: none;
    animation: none;
  }
}
</style>
