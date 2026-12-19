import type { Block, BlockKind } from '../types'
import {
  childElements,
  createW,
  findChildW,
  getWAttr,
  isW,
  parseXml,
  setWAttr,
} from './xml'

export interface RunStyle {
  bold?: boolean
  italic?: boolean
  underline?: boolean
  fontSize?: number
  fontFamily?: string
  color?: string
}

export interface ParagraphStyle {
  styleId?: string
  kind: 'title' | 'heading' | 'paragraph'
  align?: 'left' | 'center' | 'right' | 'justify'
  lineHeight?: number
  pageBreakBefore?: boolean
  outlineLvl?: number
  runStyle: RunStyle
}

interface RawStyleDef {
  styleId: string
  type: string
  name: string
  basedOn?: string
  pPr?: Element
  rPr?: Element
}

export interface ResolvedDocStyles {
  defaultRun: RunStyle
  defaultParagraph: Omit<ParagraphStyle, 'runStyle' | 'kind'>
  paragraphStyles: Map<string, ParagraphStyle>
  characterStyles: Map<string, RunStyle>
  availableParagraphStyleIds: Set<string>
}

export function normalizeHexColor(raw: string | undefined | null): string | undefined {
  if (!raw) {
    return undefined
  }
  const trimmed = raw.trim()
  if (!trimmed || trimmed.toLowerCase() === 'auto') {
    return undefined
  }
  const hex6 = /^#?([0-9a-fA-F]{6})$/.exec(trimmed)
  if (hex6) {
    return `#${hex6[1].toLowerCase()}`
  }
  const hex3 = /^#?([0-9a-fA-F]{3})$/.exec(trimmed)
  if (hex3) {
    const [r, g, b] = hex3[1].toLowerCase().split('')
    return `#${r}${r}${g}${g}${b}${b}`
  }
  const rgb = /^rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})/i.exec(trimmed)
  if (rgb) {
    const clamp = (n: number) => Math.max(0, Math.min(255, n)).toString(16).padStart(2, '0')
    return `#${clamp(Number(rgb[1]))}${clamp(Number(rgb[2]))}${clamp(Number(rgb[3]))}`
  }
  return undefined
}

export function toOoxmlColorVal(raw: string | undefined): string | undefined {
  const normalized = normalizeHexColor(raw)
  return normalized ? normalized.slice(1).toUpperCase() : undefined
}

function parseToggleAttr(el: Element | undefined): boolean | undefined {
  if (!el) {
    return undefined
  }
  const val = (getWAttr(el, 'val') ?? '').trim().toLowerCase()
  if (val === '0' || val === 'false' || val === 'off' || val === 'none') {
    return false
  }
  return true
}

function parseUnderlineAttr(el: Element | undefined): boolean | undefined {
  if (!el) {
    return undefined
  }
  const val = (getWAttr(el, 'val') ?? 'single').trim().toLowerCase()
  if (val === 'none' || val === '0' || val === 'false' || val === 'off') {
    return false
  }
  return true
}

export function mergeRunStyles(base: RunStyle, override: RunStyle): RunStyle {
  return {
    bold: override.bold !== undefined ? override.bold : base.bold,
    italic: override.italic !== undefined ? override.italic : base.italic,
    underline: override.underline !== undefined ? override.underline : base.underline,
    fontSize: override.fontSize !== undefined ? override.fontSize : base.fontSize,
    fontFamily: override.fontFamily !== undefined ? override.fontFamily : base.fontFamily,
    color: override.color !== undefined ? override.color : base.color,
  }
}

export function extractDirectRunPr(rPr: Element | undefined): RunStyle {
  if (!rPr) {
    return {}
  }
  const style: RunStyle = {}
  const bold = parseToggleAttr(findChildW(rPr, 'b'))
  if (bold !== undefined) {
    style.bold = bold
  }
  const italic = parseToggleAttr(findChildW(rPr, 'i'))
  if (italic !== undefined) {
    style.italic = italic
  }
  const underline = parseUnderlineAttr(findChildW(rPr, 'u'))
  if (underline !== undefined) {
    style.underline = underline
  }
  const szEl = findChildW(rPr, 'sz') ?? findChildW(rPr, 'szCs')
  if (szEl) {
    const rawSz = Number(getWAttr(szEl, 'val'))
    if (Number.isFinite(rawSz) && rawSz > 0) {
      style.fontSize = Number((rawSz / 2).toFixed(2))
    }
  }
  const rFonts = findChildW(rPr, 'rFonts')
  if (rFonts) {
    const family =
      getWAttr(rFonts, 'eastAsia') ||
      getWAttr(rFonts, 'ascii') ||
      getWAttr(rFonts, 'hAnsi') ||
      getWAttr(rFonts, 'cs')
    if (family && family.trim()) {
      style.fontFamily = family.trim()
    }
  }
  const colorEl = findChildW(rPr, 'color')
  if (colorEl) {
    const hex = normalizeHexColor(getWAttr(colorEl, 'val'))
    if (hex) {
      style.color = hex
    }
  }
  return style
}

export function parseRunPr(
  rPr: Element | undefined,
  baseRunStyle: RunStyle = {},
  styles?: ResolvedDocStyles,
): RunStyle {
  let merged = { ...baseRunStyle }
  if (rPr && styles) {
    const rStyleEl = findChildW(rPr, 'rStyle')
    const rStyleId = rStyleEl ? getWAttr(rStyleEl, 'val') : null
    if (rStyleId) {
      const charStyle = styles.characterStyles.get(rStyleId)
      if (charStyle) {
        merged = mergeRunStyles(merged, charStyle)
      }
    }
  }
  return mergeRunStyles(merged, extractDirectRunPr(rPr))
}

function parseAlignVal(rawVal: string | null): ParagraphStyle['align'] {
  if (!rawVal) {
    return undefined
  }
  const v = rawVal.trim().toLowerCase()
  if (v === 'center') {
    return 'center'
  }
  if (v === 'right' || v === 'end') {
    return 'right'
  }
  if (v === 'both' || v === 'distribute' || v === 'thaidistribute' || v === 'justify') {
    return 'justify'
  }
  if (v === 'left' || v === 'start') {
    return 'left'
  }
  return undefined
}

export function parseSpacingLineHeight(
  spacingEl: Element | undefined,
  effectiveFontSize?: number,
): number | undefined {
  if (!spacingEl) {
    return undefined
  }
  const rawLine = getWAttr(spacingEl, 'line')
  if (!rawLine) {
    return undefined
  }
  const lineVal = Number(rawLine)
  if (!Number.isFinite(lineVal) || lineVal <= 0) {
    return undefined
  }
  const rule = (getWAttr(spacingEl, 'lineRule') || 'auto').trim().toLowerCase()
  if (rule === 'auto') {
    return Number((lineVal / 240).toFixed(2))
  }
  const points = lineVal / 20
  const baseFont = effectiveFontSize && effectiveFontSize > 0 ? effectiveFontSize : 12
  return Number((points / baseFont).toFixed(2))
}

function inferKindFromStyleMeta(
  styleId: string | undefined,
  styleName: string | undefined,
  outlineLvl: number | undefined,
): 'title' | 'heading' | 'paragraph' {
  const id = (styleId || '').trim()
  const name = (styleName || '').trim()
  if (
    /^(?:title|doctitle|document\s*title|cover\s*title|标题|文档标题|主标题)$/i.test(name) ||
    /^(?:title|doctitle|documenttitle|covertitle)$/i.test(id)
  ) {
    return 'title'
  }
  if (
    /^(?:heading\s*[1-9]|标题\s*[1-9]|h[1-6]|heading|一级标题|二级标题|三级标题|章节标题)$/i.test(
      name,
    ) ||
    /^(?:heading[1-9]|标题[1-9]|h[1-6])$/i.test(id) ||
    (outlineLvl !== undefined && outlineLvl >= 0 && outlineLvl <= 8)
  ) {
    return 'heading'
  }
  return 'paragraph'
}

function extractDirectParagraphFields(
  pPr: Element | undefined,
  effectiveFontSize?: number,
): {
  styleId?: string
  align?: ParagraphStyle['align']
  lineHeight?: number
  pageBreakBefore?: boolean
  outlineLvl?: number
  pMarkRunStyle: RunStyle
} {
  if (!pPr) {
    return { pMarkRunStyle: {} }
  }
  const pStyleEl = findChildW(pPr, 'pStyle')
  const styleId = pStyleEl ? getWAttr(pStyleEl, 'val') || undefined : undefined
  const jcEl = findChildW(pPr, 'jc')
  const align = jcEl ? parseAlignVal(getWAttr(jcEl, 'val')) : undefined
  const pMarkRunStyle = extractDirectRunPr(findChildW(pPr, 'rPr'))
  const fontForSpacing = pMarkRunStyle.fontSize ?? effectiveFontSize
  const lineHeight = parseSpacingLineHeight(findChildW(pPr, 'spacing'), fontForSpacing)
  const pbBefore = parseToggleAttr(findChildW(pPr, 'pageBreakBefore'))
  const outlineEl = findChildW(pPr, 'outlineLvl')
  let outlineLvl: number | undefined
  if (outlineEl) {
    const parsed = Number(getWAttr(outlineEl, 'val'))
    if (Number.isInteger(parsed) && parsed >= 0 && parsed <= 8) {
      outlineLvl = parsed
    }
  }
  return {
    styleId,
    align,
    lineHeight,
    pageBreakBefore: pbBefore,
    outlineLvl,
    pMarkRunStyle,
  }
}

export function parseDocStyles(stylesXml: string | undefined): ResolvedDocStyles {
  const empty: ResolvedDocStyles = {
    defaultRun: {},
    defaultParagraph: {},
    paragraphStyles: new Map(),
    characterStyles: new Map(),
    availableParagraphStyleIds: new Set(),
  }
  if (!stylesXml) {
    return empty
  }

  const doc = parseXml(stylesXml, 'word/styles.xml')
  const root = doc.documentElement

  let defaultRun: RunStyle = {}
  let defaultParagraph: Omit<ParagraphStyle, 'runStyle' | 'kind'> = {}

  const docDefaults = findChildW(root, 'docDefaults')
  if (docDefaults) {
    const rPrDefault = findChildW(docDefaults, 'rPrDefault')
    if (rPrDefault) {
      defaultRun = extractDirectRunPr(findChildW(rPrDefault, 'rPr'))
    }
    const pPrDefault = findChildW(docDefaults, 'pPrDefault')
    if (pPrDefault) {
      const fields = extractDirectParagraphFields(
        findChildW(pPrDefault, 'pPr'),
        defaultRun.fontSize,
      )
      defaultParagraph = {
        align: fields.align,
        lineHeight: fields.lineHeight,
        pageBreakBefore: fields.pageBreakBefore,
        outlineLvl: fields.outlineLvl,
      }
    }
  }

  const rawDefs = new Map<string, RawStyleDef>()
  for (const child of childElements(root)) {
    if (!isW(child, 'style')) {
      continue
    }
    const styleId = getWAttr(child, 'styleId')
    if (!styleId) {
      continue
    }
    const type = (getWAttr(child, 'type') || 'paragraph').toLowerCase()
    const nameEl = findChildW(child, 'name')
    const name = nameEl ? getWAttr(nameEl, 'val') || '' : ''
    const basedOnEl = findChildW(child, 'basedOn')
    const basedOn = basedOnEl ? getWAttr(basedOnEl, 'val') || undefined : undefined
    rawDefs.set(styleId, {
      styleId,
      type,
      name,
      basedOn,
      pPr: findChildW(child, 'pPr'),
      rPr: findChildW(child, 'rPr'),
    })
  }

  const paragraphStyles = new Map<string, ParagraphStyle>()
  const characterStyles = new Map<string, RunStyle>()
  const availableParagraphStyleIds = new Set<string>()

  const resolveCharStyle = (id: string, visited: Set<string>): RunStyle => {
    const cached = characterStyles.get(id)
    if (cached) {
      return cached
    }
    const def = rawDefs.get(id)
    if (!def || visited.has(id)) {
      return {}
    }
    visited.add(id)
    const parent = def.basedOn ? resolveCharStyle(def.basedOn, visited) : {}
    const resolved = mergeRunStyles(parent, extractDirectRunPr(def.rPr))
    characterStyles.set(id, resolved)
    return resolved
  }

  const resolveParaStyle = (id: string, visited: Set<string>): ParagraphStyle => {
    const cached = paragraphStyles.get(id)
    if (cached) {
      return cached
    }
    const def = rawDefs.get(id)
    if (!def || visited.has(id)) {
      return {
        styleId: id,
        kind: inferKindFromStyleMeta(id, undefined, undefined),
        align: defaultParagraph.align,
        lineHeight: defaultParagraph.lineHeight,
        pageBreakBefore: defaultParagraph.pageBreakBefore,
        outlineLvl: defaultParagraph.outlineLvl,
        runStyle: { ...defaultRun },
      }
    }
    visited.add(id)
    const base: ParagraphStyle = def.basedOn
      ? resolveParaStyle(def.basedOn, visited)
      : {
          kind: 'paragraph',
          align: defaultParagraph.align,
          lineHeight: defaultParagraph.lineHeight,
          pageBreakBefore: defaultParagraph.pageBreakBefore,
          outlineLvl: defaultParagraph.outlineLvl,
          runStyle: { ...defaultRun },
        }

    const ownRun = mergeRunStyles(base.runStyle, extractDirectRunPr(def.rPr))
    const pFields = extractDirectParagraphFields(def.pPr, ownRun.fontSize)
    const mergedRun = mergeRunStyles(ownRun, pFields.pMarkRunStyle)
    const outlineLvl =
      pFields.outlineLvl !== undefined ? pFields.outlineLvl : base.outlineLvl
    const ownKind = inferKindFromStyleMeta(def.styleId, def.name, outlineLvl)
    const kind = ownKind !== 'paragraph' ? ownKind : base.kind

    const resolved: ParagraphStyle = {
      styleId: def.styleId,
      kind,
      align: pFields.align ?? base.align,
      lineHeight: pFields.lineHeight ?? base.lineHeight,
      pageBreakBefore: pFields.pageBreakBefore ?? base.pageBreakBefore,
      outlineLvl,
      runStyle: mergedRun,
    }
    paragraphStyles.set(id, resolved)
    return resolved
  }

  for (const [id, def] of rawDefs.entries()) {
    if (def.type === 'character') {
      resolveCharStyle(id, new Set())
    } else if (def.type === 'paragraph') {
      availableParagraphStyleIds.add(id)
      resolveParaStyle(id, new Set())
    }
  }

  return {
    defaultRun,
    defaultParagraph,
    paragraphStyles,
    characterStyles,
    availableParagraphStyleIds,
  }
}

export function parseParagraphPr(
  pPr: Element | undefined,
  styles: ResolvedDocStyles,
): ParagraphStyle {
  const direct = extractDirectParagraphFields(pPr, styles.defaultRun.fontSize)
  const baseStyle: ParagraphStyle = direct.styleId
    ? styles.paragraphStyles.get(direct.styleId) ?? {
        styleId: direct.styleId,
        kind: inferKindFromStyleMeta(direct.styleId, undefined, direct.outlineLvl),
        align: styles.defaultParagraph.align,
        lineHeight: styles.defaultParagraph.lineHeight,
        pageBreakBefore: styles.defaultParagraph.pageBreakBefore,
        outlineLvl: styles.defaultParagraph.outlineLvl,
        runStyle: { ...styles.defaultRun },
      }
    : {
        kind: 'paragraph',
        align: styles.defaultParagraph.align,
        lineHeight: styles.defaultParagraph.lineHeight,
        pageBreakBefore: styles.defaultParagraph.pageBreakBefore,
        outlineLvl: styles.defaultParagraph.outlineLvl,
        runStyle: { ...styles.defaultRun },
      }

  const runStyle = mergeRunStyles(baseStyle.runStyle, direct.pMarkRunStyle)
  const directLineHeight = pPr
    ? parseSpacingLineHeight(findChildW(pPr, 'spacing'), runStyle.fontSize)
    : undefined
  const outlineLvl =
    direct.outlineLvl !== undefined ? direct.outlineLvl : baseStyle.outlineLvl
  let kind = baseStyle.kind
  if (kind === 'paragraph' && outlineLvl !== undefined && outlineLvl >= 0 && outlineLvl <= 8) {
    kind = 'heading'
  }

  return {
    styleId: direct.styleId ?? baseStyle.styleId,
    kind,
    align: direct.align ?? baseStyle.align,
    lineHeight: directLineHeight ?? baseStyle.lineHeight,
    pageBreakBefore: direct.pageBreakBefore ?? baseStyle.pageBreakBefore,
    outlineLvl,
    runStyle,
  }
}

function removeChildrenByLocalNames(parent: Element, names: ReadonlySet<string>): void {
  const toRemove: Element[] = []
  for (const child of childElements(parent)) {
    if (names.has(child.localName) || names.has(child.tagName.replace(/^w:/, ''))) {
      if (isW(child, child.localName || child.tagName.replace(/^w:/, ''))) {
        toRemove.push(child)
      }
    }
  }
  for (const el of toRemove) {
    parent.removeChild(el)
  }
}

function resolveTargetStyleId(
  kind: BlockKind,
  availableStyleIds?: ReadonlySet<string>,
): string | undefined {
  if (kind === 'title') {
    if (availableStyleIds && !availableStyleIds.has('Title')) {
      for (const id of availableStyleIds) {
        if (/^(?:title|doctitle|documenttitle|标题|主标题)$/i.test(id)) {
          return id
        }
      }
    }
    return 'Title'
  }
  if (kind === 'heading') {
    if (availableStyleIds && !availableStyleIds.has('Heading1')) {
      for (const id of availableStyleIds) {
        if (/^(?:heading1|1|标题\s*1|h1)$/i.test(id)) {
          return id
        }
      }
    }
    return 'Heading1'
  }
  return undefined
}

export function applyParagraphStyleToElement(
  doc: Document,
  pPr: Element,
  block: Block,
  options: {
    originalParagraphStyle?: ParagraphStyle
    isClonedParagraph: boolean
    availableStyleIds?: ReadonlySet<string>
  },
): void {
  removeChildrenByLocalNames(pPr, new Set(['pageBreakBefore', 'sectPr']))

  const origKind = options.originalParagraphStyle?.kind
  const shouldUpdateKindStyle = !options.isClonedParagraph || origKind !== block.kind

  if (shouldUpdateKindStyle) {
    removeChildrenByLocalNames(pPr, new Set(['pStyle', 'outlineLvl']))
    const targetStyleId = resolveTargetStyleId(block.kind, options.availableStyleIds)
    if (targetStyleId) {
      const pStyle = createW(doc, 'pStyle')
      setWAttr(pStyle, 'val', targetStyleId)
      pPr.insertBefore(pStyle, pPr.firstChild)
    } else if (block.kind === 'heading') {
      const outline = createW(doc, 'outlineLvl')
      setWAttr(outline, 'val', '0')
      const rPrChild = findChildW(pPr, 'rPr')
      pPr.insertBefore(outline, rPrChild ?? null)
    }
  }

  const origAlign = options.originalParagraphStyle?.align
  if (block.align !== undefined && (!options.isClonedParagraph || block.align !== origAlign)) {
    removeChildrenByLocalNames(pPr, new Set(['jc']))
    const jc = createW(doc, 'jc')
    const ooxmlAlign = block.align === 'justify' ? 'both' : block.align
    setWAttr(jc, 'val', ooxmlAlign)
    const rPrChild = findChildW(pPr, 'rPr')
    pPr.insertBefore(jc, rPrChild ?? null)
  }

  const origLineHeight = parseSpacingLineHeight(findChildW(pPr, 'spacing'),block.fontSize)
    ?? options.originalParagraphStyle?.lineHeight
  if (
    block.lineHeight !== undefined &&
    Number.isFinite(block.lineHeight) &&
    block.lineHeight > 0 &&
    (!options.isClonedParagraph || block.lineHeight !== origLineHeight)
  ) {
    let spacing = findChildW(pPr, 'spacing')
    if (!spacing) {
      spacing = createW(doc, 'spacing')
      const rPrChild = findChildW(pPr, 'rPr')
      pPr.insertBefore(spacing, rPrChild ?? null)
    }
    if (block.lineHeight <= 10) {
      setWAttr(spacing, 'line', String(Math.round(block.lineHeight * 240)))
      setWAttr(spacing, 'lineRule', 'auto')
    } else {
      setWAttr(spacing, 'line', String(Math.round(block.lineHeight * 20)))
      setWAttr(spacing, 'lineRule', 'exact')
    }
  }
}

const RPR_MANAGED_ORDER = [
  'rStyle',
  'rFonts',
  'b',
  'bCs',
  'i',
  'iCs',
  'u',
  'color',
  'sz',
  'szCs',
] as const

export function buildRunPropertiesElement(
  doc: Document,
  style: RunStyle,
  templateRPr?: Element,
  inheritedStyle?: RunStyle,
): Element | null {
  const rPr = templateRPr ? (templateRPr.cloneNode(true) as Element) : createW(doc, 'rPr')

  const existingRStyle = findChildW(rPr, 'rStyle')?.cloneNode(true) as Element | undefined
  const existingRFonts = findChildW(rPr, 'rFonts')?.cloneNode(true) as Element | undefined

  const managedSet = new Set<string>(RPR_MANAGED_ORDER)
  const extraChildren: Element[] = []
  for (const child of childElements(rPr)) {
    const local = child.localName || child.tagName.replace(/^w:/, '')
    if (!managedSet.has(local)) {
      extraChildren.push(child.cloneNode(true) as Element)
    }
  }

  while (rPr.firstChild) {
    rPr.removeChild(rPr.firstChild)
  }

  if (existingRStyle) {
    rPr.appendChild(existingRStyle)
  }

  if (style.fontFamily) {
    const rFonts = existingRFonts ?? createW(doc, 'rFonts')
    setWAttr(rFonts, 'ascii', style.fontFamily)
    setWAttr(rFonts, 'hAnsi', style.fontFamily)
    setWAttr(rFonts, 'eastAsia', style.fontFamily)
    rPr.appendChild(rFonts)
  } else if (existingRFonts) {
    rPr.appendChild(existingRFonts)
  }

  if (style.bold === true) {
    rPr.appendChild(createW(doc, 'b'))
    rPr.appendChild(createW(doc, 'bCs'))
  } else if (style.bold === false && inheritedStyle?.bold === true) {
    const b = createW(doc, 'b')
    setWAttr(b, 'val', '0')
    rPr.appendChild(b)
  }

  if (style.italic === true) {
    rPr.appendChild(createW(doc, 'i'))
    rPr.appendChild(createW(doc, 'iCs'))
  } else if (style.italic === false && inheritedStyle?.italic === true) {
    const i = createW(doc, 'i')
    setWAttr(i, 'val', '0')
    rPr.appendChild(i)
  }

  if (style.underline === true) {
    const u = createW(doc, 'u')
    setWAttr(u, 'val', 'single')
    rPr.appendChild(u)
  } else if (style.underline === false && inheritedStyle?.underline === true) {
    const u = createW(doc, 'u')
    setWAttr(u, 'val', 'none')
    rPr.appendChild(u)
  }

  const colorVal = toOoxmlColorVal(style.color)
  if (colorVal) {
    const color = createW(doc, 'color')
    setWAttr(color, 'val', colorVal)
    rPr.appendChild(color)
  }

  if (style.fontSize !== undefined && Number.isFinite(style.fontSize) && style.fontSize > 0) {
    const halfPts = String(Math.max(2, Math.round(style.fontSize * 2)))
    const sz = createW(doc, 'sz')
    setWAttr(sz, 'val', halfPts)
    const szCs = createW(doc, 'szCs')
    setWAttr(szCs, 'val', halfPts)
    rPr.appendChild(sz)
    rPr.appendChild(szCs)
  }

  for (const extra of extraChildren) {
    rPr.appendChild(extra)
  }

  return childElements(rPr).length > 0 ? rPr : null
}

export function defaultStylesXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:docDefaults>
    <w:rPrDefault>
      <w:rPr>
        <w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="微软雅黑" w:cs="Calibri"/>
        <w:sz w:val="24"/>
        <w:szCs w:val="24"/>
      </w:rPr>
    </w:rPrDefault>
    <w:pPrDefault>
      <w:pPr>
        <w:spacing w:after="120" w:line="360" w:lineRule="auto"/>
      </w:pPr>
    </w:pPrDefault>
  </w:docDefaults>
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
    <w:name w:val="Normal"/>
    <w:qFormat/>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Title">
    <w:name w:val="Title"/>
    <w:basedOn w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:jc w:val="center"/>
      <w:spacing w:before="120" w:after="240" w:line="360" w:lineRule="auto"/>
    </w:pPr>
    <w:rPr>
      <w:b/>
      <w:sz w:val="44"/>
      <w:szCs w:val="44"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading1">
    <w:name w:val="heading 1"/>
    <w:basedOn w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:keepNext/>
      <w:spacing w:before="240" w:after="120" w:line="360" w:lineRule="auto"/>
      <w:outlineLvl w:val="0"/>
    </w:pPr>
    <w:rPr>
      <w:b/>
      <w:sz w:val="32"/>
      <w:szCs w:val="32"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading2">
    <w:name w:val="heading 2"/>
    <w:basedOn w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:keepNext/>
      <w:spacing w:before="160" w:after="80" w:line="360" w:lineRule="auto"/>
      <w:outlineLvl w:val="1"/>
    </w:pPr>
    <w:rPr>
      <w:b/>
      <w:sz w:val="28"/>
      <w:szCs w:val="28"/>
    </w:rPr>
  </w:style>
  <w:style w:type="table" w:default="1" w:styleId="TableGrid">
    <w:name w:val="Table Grid"/>
    <w:tblPr>
      <w:tblBorders>
        <w:top w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
        <w:left w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
        <w:bottom w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
        <w:right w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
        <w:insideH w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
        <w:insideV w:val="single" w:sz="4" w:space="0" w:color="D0D7DE"/>
      </w:tblBorders>
    </w:tblPr>
  </w:style>
</w:styles>`
}
