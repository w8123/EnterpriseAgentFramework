import type { BlockKind } from '../types'

/** Standard A4 page geometry at 96 DPI (210mm × 297mm). */
export const A4_PAGE_WIDTH = 794
export const A4_PAGE_HEIGHT = 1123
export const A4_MARGIN_TOP = 72
export const A4_MARGIN_BOTTOM = 72
export const A4_MARGIN_X = 80
export const A4_CONTENT_WIDTH = A4_PAGE_WIDTH - A4_MARGIN_X * 2
export const A4_CONTENT_HEIGHT = A4_PAGE_HEIGHT - A4_MARGIN_TOP - A4_MARGIN_BOTTOM
export const BLOCK_VERTICAL_GAP = 10
export const PAGE_STACK_GAP = 24

export interface PageMetrics {
  pageWidth: number
  pageHeight: number
  marginTop: number
  marginBottom: number
  marginX: number
  blockGap: number
}

export const DEFAULT_PAGE_METRICS: PageMetrics = {
  pageWidth: A4_PAGE_WIDTH,
  pageHeight: A4_PAGE_HEIGHT,
  marginTop: A4_MARGIN_TOP,
  marginBottom: A4_MARGIN_BOTTOM,
  marginX: A4_MARGIN_X,
  blockGap: BLOCK_VERTICAL_GAP,
}

export const BLOCK_KIND_OPTIONS: ReadonlyArray<{ value: Extract<BlockKind, 'title' | 'heading' | 'paragraph'>; label: string }> = [
  { value: 'paragraph', label: '正文段落' },
  { value: 'title', label: '文档主标题' },
  { value: 'heading', label: '章节标题' },
]

export const FONT_FAMILY_OPTIONS: ReadonlyArray<{ value: string; label: string }> = [
  { value: '', label: '默认字体' },
  { value: "'PingFang SC', 'Microsoft YaHei', sans-serif", label: '黑体 / 雅黑' },
  { value: "'Songti SC', 'SimSun', 'Noto Serif CJK SC', serif", label: '宋体 / 衬线' },
  { value: "'Kaiti SC', 'KaiTi', serif", label: '楷体' },
  { value: "'FangSong', 'STFangsong', serif", label: '仿宋' },
  { value: "'JetBrains Mono', Consolas, monospace", label: '等宽代码' },
]

export const FONT_SIZE_OPTIONS: ReadonlyArray<number> = [12, 13, 14, 15, 16, 18, 20, 22, 24, 28, 32, 36]

export const LINE_HEIGHT_OPTIONS: ReadonlyArray<{ value: number; label: string }> = [
  { value: 1.25, label: '1.25 倍' },
  { value: 1.5, label: '1.5 倍' },
  { value: 1.75, label: '1.75 倍' },
  { value: 2, label: '2.0 倍' },
]

export const ZOOM_PRESETS: ReadonlyArray<number> = [0.5, 0.6, 0.75, 0.9, 1, 1.1, 1.25, 1.5]

export const TEXT_COLOR_PRESETS: ReadonlyArray<{ value: string; label: string }> = [
  { value: '', label: '默认字色' },
  { value: '#172033', label: '深墨黑' },
  { value: '#3e4a5c', label: '石板灰' },
  { value: '#c8233f', label: '批注红' },
  { value: '#b45f06', label: '琥珀橙' },
  { value: '#0f8a5f', label: '翡翠绿' },
  { value: '#2f6fb0', label: '商务蓝' },
  { value: '#4f46e5', label: '靛青紫' },
]

export function defaultFontSizeForKind(kind: BlockKind): number {
  if (kind === 'title') return 26
  if (kind === 'heading') return 18
  return 15
}

export function defaultLineHeightForKind(kind: BlockKind): number {
  if (kind === 'title') return 1.35
  if (kind === 'heading') return 1.45
  return 1.75
}
