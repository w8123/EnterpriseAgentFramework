<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { EvolutionHotspot } from '@/api/flowEvolution'
import { useTheme } from '@/composables/useTheme'

const props = defineProps<{
  hotspots: EvolutionHotspot[]
  selectedId: string
  rippleHotspotId?: string
}>()

const emit = defineEmits<{
  (event: 'select', id: string): void
}>()

const { theme, brand } = useTheme()
const containerRef = ref<HTMLElement | null>(null)
const canvasRef = ref<HTMLCanvasElement | null>(null)

interface HitZone {
  id: string
  x: number
  y: number
  r: number
  hotspot: EvolutionHotspot
}

interface Ripple {
  x: number
  y: number
  progress: number
}

interface ThemePalette {
  isDark: boolean
  brandRgb: [number, number, number]
  hoverRgb: [number, number, number]
  dangerRgb: [number, number, number]
  warnRgb: [number, number, number]
  okRgb: [number, number, number]
  infoRgb: [number, number, number]
  inkPrimary: string
  inkSecondary: string
  inkMuted: string
}

const animatedLatencies = new Map<string, number>()
let hitZones: HitZone[] = []
let ripples: Ripple[] = []
let rafId = 0
let resizeObserver: ResizeObserver | null = null
let themeObserver: MutationObserver | null = null
let cachedPalette: ThemePalette | null = null
let cw = 600
let ch = 360
let dpr = 1

function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

function readThemePalette(): ThemePalette {
  const isDark = theme.value === 'dark'
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return {
      isDark,
      brandRgb: [99, 102, 241],
      hoverRgb: [139, 92, 246],
      dangerRgb: [225, 29, 72],
      warnRgb: [217, 119, 6],
      okRgb: [15, 138, 95],
      infoRgb: [14, 165, 233],
      inkPrimary: isDark ? '#f1f5f9' : '#172033',
      inkSecondary: isDark ? '#cbd5e1' : '#3e4a5c',
      inkMuted: isDark ? '#94a3b8' : '#657185',
    }
  }
  const styles = getComputedStyle(document.documentElement)
  const readToken = (name: string, fallback: string) => styles.getPropertyValue(name).trim() || fallback
  return {
    isDark,
    brandRgb: parseHexToRgb(readToken('--brand-primary', '#6366f1'), [99, 102, 241]),
    hoverRgb: parseHexToRgb(readToken('--brand-hover', '#8b5cf6'), [139, 92, 246]),
    dangerRgb: parseHexToRgb(readToken('--status-danger', '#e11d48'), [225, 29, 72]),
    warnRgb: parseHexToRgb(readToken('--status-warning', '#d97706'), [217, 119, 6]),
    okRgb: parseHexToRgb(readToken('--status-success', '#0f8a5f'), [15, 138, 95]),
    infoRgb: parseHexToRgb(readToken('--status-info', '#0ea5e9'), [14, 165, 233]),
    inkPrimary: readToken('--text-primary', isDark ? '#f1f5f9' : '#172033'),
    inkSecondary: readToken('--text-secondary', isDark ? '#cbd5e1' : '#3e4a5c'),
    inkMuted: readToken('--text-muted', isDark ? '#94a3b8' : '#657185'),
  }
}

function refreshThemePalette(): ThemePalette {
  cachedPalette = readThemePalette()
  return cachedPalette
}

function parseHexToRgb(color: string, fallback: [number, number, number]): [number, number, number] {
  const hex = color.trim()
  if (/^#[0-9a-fA-F]{6}$/.test(hex)) {
    return [
      parseInt(hex.slice(1, 3), 16),
      parseInt(hex.slice(3, 5), 16),
      parseInt(hex.slice(5, 7), 16),
    ]
  }
  const rgbMatch = color.match(/(\d+)\s*[,\s]\s*(\d+)\s*[,\s]\s*(\d+)/)
  if (rgbMatch) {
    return [Number(rgbMatch[1]), Number(rgbMatch[2]), Number(rgbMatch[3])]
  }
  return fallback
}

function rgba(rgb: [number, number, number], alpha: number): string {
  return `rgba(${rgb[0]}, ${rgb[1]}, ${rgb[2]}, ${alpha})`
}

function computeAxisBounds(items: EvolutionHotspot[]) {
  const maxRuns = Math.max(10, ...items.map((h) => h.runCount))
  const maxSec = Math.max(8, Math.ceil(Math.max(...items.map((h) => (h.avgLatencyMs || 0) / 1000), 6) + 1.5))
  return { maxRuns: Math.ceil(maxRuns * 1.15), maxSec: Math.min(30, maxSec) }
}

function mapX(runCount: number, maxRuns: number): number {
  const padL = 46
  const padR = 30
  const ratio = Math.min(1, Math.max(0.06, runCount / Math.max(1, maxRuns)))
  return padL + ratio * (cw - padL - padR)
}

function mapY(sec: number, maxSec: number): number {
  const padT = 30
  const padB = 34
  const clamped = Math.min(maxSec, Math.max(0.15, sec))
  return padT + (1 - clamped / maxSec) * (ch - padT - padB)
}

function resizeCanvas() {
  const container = containerRef.value
  const canvas = canvasRef.value
  if (!container || !canvas) return
  const rect = container.getBoundingClientRect()
  dpr = Math.min(window.devicePixelRatio || 1, 2)
  cw = Math.max(280, rect.width)
  ch = Math.max(260, rect.height)
  canvas.width = Math.round(cw * dpr)
  canvas.height = Math.round(ch * dpr)
  drawFrame(performance.now())
}

function drawFrame(now: number) {
  const canvas = canvasRef.value
  if (!canvas) return
  const ctx = canvas.getContext('2d')
  if (!ctx) return

  const t = now * 0.001
  const palette = cachedPalette ?? refreshThemePalette()
  const {
    isDark,
    brandRgb,
    hoverRgb,
    dangerRgb,
    warnRgb,
    okRgb,
    infoRgb,
    inkPrimary,
    inkSecondary,
    inkMuted,
  } = palette

  ctx.save()
  ctx.scale(dpr, dpr)
  ctx.clearRect(0, 0, cw, ch)

  const padL = 46
  const padR = 24
  const padT = 24
  const padB = 34
  const { maxRuns, maxSec } = computeAxisBounds(props.hotspots)

  // 1. Top-right warm thermal wash & bottom-right superconducting wash
  const hotWash = ctx.createRadialGradient(cw - 65, 42, 10, cw - 65, 62, cw * 0.56)
  hotWash.addColorStop(0, rgba(dangerRgb, isDark ? 0.2 : 0.13))
  hotWash.addColorStop(0.55, rgba(hoverRgb, isDark ? 0.08 : 0.06))
  hotWash.addColorStop(1, 'rgba(0, 0, 0, 0)')
  ctx.fillStyle = hotWash
  ctx.fillRect(padL, padT, cw - padL - padR, ch - padT - padB)

  const coolWash = ctx.createRadialGradient(cw - 65, ch - 42, 10, cw - 65, ch - 42, cw * 0.46)
  coolWash.addColorStop(0, rgba(brandRgb, isDark ? 0.2 : 0.14))
  coolWash.addColorStop(0.6, rgba(infoRgb, isDark ? 0.08 : 0.06))
  coolWash.addColorStop(1, 'rgba(0, 0, 0, 0)')
  ctx.fillStyle = coolWash
  ctx.fillRect(padL, padT, cw - padL - padR, ch - padT - padB)

  // 2. Coordinate grid
  ctx.strokeStyle = rgba(brandRgb, isDark ? 0.16 : 0.11)
  ctx.lineWidth = 1
  ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, Consolas, monospace'
  ctx.fillStyle = inkMuted

  const yStep = maxSec <= 10 ? 2 : Math.ceil(maxSec / 4)
  for (let sec = yStep; sec < maxSec; sec += yStep) {
    const y = mapY(sec, maxSec)
    ctx.beginPath()
    ctx.moveTo(padL, y)
    ctx.lineTo(cw - padR, y)
    ctx.stroke()
    ctx.fillText(`${sec}s`, 12, y + 3.5)
  }

  for (let i = 1; i <= 4; i++) {
    const freqTick = Math.max(1, Math.round((maxRuns * i) / 4))
    const x = mapX(freqTick, maxRuns)
    ctx.beginPath()
    ctx.moveTo(x, padT)
    ctx.lineTo(x, ch - padB)
    ctx.stroke()
    ctx.fillText(`${freqTick}次`, x - 12, ch - 12)
  }

  // 1.5s fast-path dashed threshold line
  const fastY = mapY(1.5, maxSec)
  ctx.save()
  ctx.setLineDash([4, 5])
  ctx.strokeStyle = rgba(brandRgb, isDark ? 0.45 : 0.34)
  ctx.beginPath()
  ctx.moveTo(padL, fastY)
  ctx.lineTo(cw - padR, fastY)
  ctx.stroke()
  ctx.restore()

  hitZones = []

  // 3. Thermal clouds & scatter droplets
  props.hotspots.forEach((h, idx) => {
    const targetSec = Math.max(0.25, (h.avgLatencyMs || 600) / 1000)
    const prevSec = animatedLatencies.get(h.id)
    const currentSec = prevSec === undefined ? targetSec : prevSec + (targetSec - prevSec) * 0.14
    animatedLatencies.set(h.id, currentSec)

    const cx = mapX(h.runCount, maxRuns)
    const cy = mapY(currentSec, maxSec)
    const pulse = prefersReducedMotion() ? 1 : 1 + Math.sin(t * 2.1 + idx) * 0.05
    const radius = (34 + Math.min(48, Math.sqrt(h.runCount) * 8.5)) * pulse

    const isCool = h.category === 'DIRECT_COOL'
    const isWarn = h.category === 'ERROR_HOT' || h.category === 'WRITE_CHAIN'
    const coreRgb = isCool ? brandRgb : isWarn ? warnRgb : dangerRgb
    const midRgb = isCool ? infoRgb : isWarn ? warnRgb : hoverRgb

    const cloud = ctx.createRadialGradient(cx, cy, 2, cx, cy, radius)
    cloud.addColorStop(0, rgba(coreRgb, isDark ? 0.65 : 0.54))
    cloud.addColorStop(0.36, rgba(midRgb, isDark ? 0.34 : 0.28))
    cloud.addColorStop(0.72, rgba(isCool ? okRgb : hoverRgb, isDark ? 0.14 : 0.1))
    cloud.addColorStop(1, 'rgba(0, 0, 0, 0)')

    ctx.fillStyle = cloud
    ctx.beginPath()
    ctx.arc(cx, cy, radius, 0, Math.PI * 2)
    ctx.fill()

    // Deterministic micro-droplets proportional to runCount
    const dotCount = Math.min(28, Math.max(4, h.runCount))
    for (let i = 0; i < dotCount; i++) {
      const angle = i * 2.39996 + idx * 1.1
      const spread = (Math.sin(i * 1.9 + idx) * 0.5 + 0.5) * radius * 0.72
      const px = cx + Math.cos(angle) * spread
      const py = cy + Math.sin(angle) * spread * 0.72
      const alpha = prefersReducedMotion() ? 0.55 : 0.36 + 0.36 * Math.sin(t * 2.3 + i)
      ctx.fillStyle = rgba(coreRgb, alpha)
      ctx.beginPath()
      ctx.arc(px, py, 1.5 + (i % 3) * 0.55, 0, Math.PI * 2)
      ctx.fill()
    }

    hitZones.push({ id: h.id, x: cx, y: cy, r: Math.max(30, radius * 0.65), hotspot: h })
  })

  // 4. Refractive shockwave ripples on crystallization
  ripples = ripples.filter((rp) => rp.progress < 1)
  for (const rp of ripples) {
    rp.progress += 0.028
    ctx.save()
    ctx.strokeStyle = rgba(brandRgb, 1 - rp.progress)
    ctx.lineWidth = 2.4 * (1 - rp.progress)
    ctx.beginPath()
    ctx.arc(rp.x, rp.y, 12 + rp.progress * 80, 0, Math.PI * 2)
    ctx.stroke()
    ctx.restore()
  }

  // 5. Reticles & frosted droplet callout pills
  for (const zone of hitZones) {
    const { x, y, hotspot } = zone
    const isSel = hotspot.id === props.selectedId
    const isCool = hotspot.category === 'DIRECT_COOL'
    const isWarn = hotspot.category === 'ERROR_HOT' || hotspot.category === 'WRITE_CHAIN'
    const accent = isCool ? rgba(brandRgb, 1) : isWarn ? rgba(warnRgb, 1) : rgba(dangerRgb, 1)

    if (isSel) {
      const rr = prefersReducedMotion() ? 20 : 20 + Math.sin(t * 3) * 2.2
      ctx.save()
      ctx.strokeStyle = accent
      ctx.lineWidth = 1.6
      ctx.setLineDash([6, 4])
      ctx.beginPath()
      ctx.arc(x, y, rr, t * 0.55, t * 0.55 + Math.PI * 2)
      ctx.stroke()
      ctx.restore()
    }

    ctx.fillStyle = isDark ? '#0f172a' : '#ffffff'
    ctx.beginPath()
    ctx.arc(x, y, isSel ? 5.2 : 4, 0, Math.PI * 2)
    ctx.fill()
    ctx.strokeStyle = accent
    ctx.lineWidth = 2.5
    ctx.stroke()

    const secText = hotspot.avgLatencyMs > 0 ? `${(hotspot.avgLatencyMs / 1000).toFixed(1)}s` : `${hotspot.runCount}次`
    const label = `${hotspot.shortTitle} · ${secText}`
    ctx.font = `${isSel ? '600' : '500'} 12px -apple-system, "PingFang SC", sans-serif`
    const pillW = ctx.measureText(label).width + 18
    const lx = Math.min(cw - pillW - 10, Math.max(padL + 4, x - pillW / 2))
    const ly = y - 34 < padT ? y + 14 : y - 33

    ctx.save()
    ctx.shadowColor = isDark ? 'rgba(0, 0, 0, 0.4)' : 'rgba(36, 33, 59, 0.14)'
    ctx.shadowBlur = 10
    ctx.shadowOffsetY = 3
    ctx.fillStyle = isDark
      ? (isSel ? 'rgba(30, 35, 62, 0.96)' : 'rgba(24, 28, 50, 0.84)')
      : (isSel ? 'rgba(255, 255, 255, 0.96)' : 'rgba(255, 255, 255, 0.85)')
    ctx.strokeStyle = isSel ? accent : (isDark ? 'rgba(255, 255, 255, 0.16)' : 'rgba(255, 255, 255, 0.95)')
    ctx.lineWidth = isSel ? 1.5 : 1
    ctx.beginPath()
    if (typeof ctx.roundRect === 'function') {
      ctx.roundRect(lx, ly, pillW, 23, 999)
    } else {
      ctx.rect(lx, ly, pillW, 23)
    }
    ctx.fill()
    ctx.stroke()
    ctx.restore()

    ctx.fillStyle = isSel ? inkPrimary : inkSecondary
    ctx.fillText(label, lx + 9, ly + 15.5)
  }

  ctx.restore()
}

function handleCanvasClick(event: MouseEvent) {
  const canvas = canvasRef.value
  if (!canvas) return
  const rect = canvas.getBoundingClientRect()
  const mx = event.clientX - rect.left
  const my = event.clientY - rect.top
  let best: HitZone | null = null
  let minDist = Number.POSITIVE_INFINITY
  for (const zone of hitZones) {
    const dist = Math.hypot(mx - zone.x, my - zone.y)
    if (dist < zone.r + 18 && dist < minDist) {
      best = zone
      minDist = dist
    }
  }
  if (best) emit('select', best.id)
}

function stopLoop() {
  if (rafId) {
    cancelAnimationFrame(rafId)
    rafId = 0
  }
}

function tick(now: number) {
  rafId = 0
  if (typeof document !== 'undefined' && document.hidden) {
    return
  }
  drawFrame(now)
  if (!prefersReducedMotion()) {
    rafId = requestAnimationFrame(tick)
  }
}

function startLoop() {
  if (typeof document !== 'undefined' && document.hidden) {
    stopLoop()
    return
  }
  if (prefersReducedMotion()) {
    stopLoop()
    drawFrame(performance.now())
    return
  }
  if (!rafId) {
    rafId = requestAnimationFrame(tick)
  }
}

function handleVisibilityChange() {
  if (typeof document !== 'undefined' && document.hidden) {
    stopLoop()
  } else {
    refreshThemePalette()
    startLoop()
  }
}

watch(
  () => props.rippleHotspotId,
  (id) => {
    if (!id) return
    const found = hitZones.find((z) => z.id === id)
    if (found) ripples.push({ x: found.x, y: found.y, progress: 0 })
  },
)

watch([theme, brand], () => {
  refreshThemePalette()
  drawFrame(performance.now())
})

watch([() => props.hotspots, () => props.selectedId], () => {
  drawFrame(performance.now())
})

onMounted(() => {
  refreshThemePalette()
  resizeCanvas()
  if (typeof ResizeObserver !== 'undefined' && containerRef.value) {
    resizeObserver = new ResizeObserver(() => resizeCanvas())
    resizeObserver.observe(containerRef.value)
  }
  if (typeof MutationObserver !== 'undefined' && typeof document !== 'undefined') {
    themeObserver = new MutationObserver(() => {
      refreshThemePalette()
    })
    themeObserver.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['class', 'data-theme', 'data-brand', 'style'],
    })
  }
  if (typeof document !== 'undefined') {
    document.addEventListener('visibilitychange', handleVisibilityChange)
  }
  startLoop()
})

onBeforeUnmount(() => {
  stopLoop()
  resizeObserver?.disconnect()
  resizeObserver = null
  themeObserver?.disconnect()
  themeObserver = null
  if (typeof document !== 'undefined') {
    document.removeEventListener('visibilitychange', handleVisibilityChange)
  }
})
</script>

<template>
  <div ref="containerRef" class="thermal-plate glass-surface-inset">
    <canvas
      ref="canvasRef"
      class="thermal-plate__canvas"
      role="img"
      aria-label="高频问题热力分布图"
      @click="handleCanvasClick"
    />
    <span class="thermal-plate__badge thermal-plate__badge--hot">高频 × 慢推理热区</span>
    <span class="thermal-plate__badge thermal-plate__badge--cool">亚秒直达区</span>
  </div>
</template>

<style scoped lang="scss">
.thermal-plate {
  position: relative;
  width: 100%;
  flex: 1 1 360px;
  min-height: 360px;
  border-radius: var(--radius-lg);
  overflow: hidden;
  border: 1px solid var(--border-glass-edge);

  &__canvas {
    display: block;
    width: 100%;
    height: 100%;
    cursor: pointer;
  }

  &__badge {
    position: absolute;
    right: 12px;
    padding: 3px 10px;
    border-radius: var(--radius-pill);
    font-size: 12px;
    font-weight: 500;
    pointer-events: none;
    backdrop-filter: blur(8px);

    &--hot {
      top: 10px;
      background: var(--status-danger-soft);
      color: var(--status-danger);
      border: 1px solid color-mix(in srgb, var(--status-danger) 28%, transparent);
    }

    &--cool {
      bottom: 32px;
      background: var(--brand-selected);
      color: var(--brand-on-surface);
      border: 1px solid color-mix(in srgb, var(--brand-primary) 28%, transparent);
    }
  }
}
</style>
