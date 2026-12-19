import { zipSync } from 'fflate'
import type {
  Anchor,
  Block,
  DocComment,
  DocContent,
  Suggestion,
  TextRun,
} from '../types'
import {
  base64ToBytes,
  bytesToBase64,
  parseDataUrlImage,
  readImageDimensionsEmu,
  toArrayBuffer,
  utf8Decode,
  utf8Encode,
} from './binary'
import {
  ALLOWED_IMAGE_EXT_TO_MIME,
  A_NS,
  CT_COMMENTS,
  CT_COMMENTS_EXTENDED,
  CT_DOCUMENT_MAIN,
  CT_NS,
  CT_STYLES,
  DOCX_MIME,
  PIC_NS,
  PKG_REL_NS,
  REL_COMMENTS,
  REL_COMMENTS_EXTENDED,
  REL_IMAGE,
  REL_OFFICE_DOCUMENT,
  REL_STYLES,
  R_NS,
  SUGGESTION_COMMENT_INITIALS,
  V_NS,
  W14_NS,
  W15_NS,
  WP_NS,
  W_NS,
} from './constants'
import {
  resolveZipRelativePath,
  unzipDocxSafely,
  validateOoxmlPackageSecurity,
} from './security'
import {
  applyParagraphStyleToElement,
  buildRunPropertiesElement,
  defaultStylesXml,
  mergeRunStyles,
  parseDocStyles,
  parseParagraphPr,
  type ResolvedDocStyles,
  type RunStyle,
} from './styles'
import {
  childElements,
  createW,
  createXmlEl,
  ensureRootNamespaces,
  findChildW,
  findChildrenW,
  findDescendants,
  getAttr,
  isEl,
  isLocalEl,
  isW,
  parseXml,
  serializeXml,
  setAttr,
  setWAttr,
  setXmlSpacePreserve,
} from './xml'

interface CommentRecordToWrite {
  numericId: number
  paraId: string
  parentParaId?: string
  author: string
  initials?: string
  text: string
  done: boolean
}

interface ResolvedCommentSpan {
  commentIds: number[]
  start: number
  end: number
}

interface ResolvedSuggestionSpan {
  revId: number
  basisCommentId?: number
  start: number
  end: number
  replacement: string
  author: string
}

function getRelsPathForPart(partPath: string): string {
  const idx = partPath.lastIndexOf('/')
  if (idx < 0) {
    return `_rels/${partPath}.rels`
  }
  const dir = partPath.slice(0, idx)
  const name = partPath.slice(idx + 1)
  return `${dir}/_rels/${name}.rels`
}

function getPartDirectory(partPath: string): string {
  const idx = partPath.lastIndexOf('/')
  return idx >= 0 ? partPath.slice(0, idx) : ''
}

function relativeTargetFromPart(ownerPartPath: string, targetArchivePath: string): string {
  const ownerDir = getPartDirectory(ownerPartPath)
  if (!ownerDir) {
    return targetArchivePath
  }
  const prefix = `${ownerDir}/`
  if (targetArchivePath.startsWith(prefix)) {
    return targetArchivePath.slice(prefix.length)
  }
  return `/${targetArchivePath}`
}

function createBaseScratchArchive(): Record<string, Uint8Array> {
  const contentTypes = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="${CT_NS}">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="${CT_DOCUMENT_MAIN}"/>
  <Override PartName="/word/styles.xml" ContentType="${CT_STYLES}"/>
</Types>`

  const rootRels = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="${PKG_REL_NS}">
  <Relationship Id="rId1" Type="${REL_OFFICE_DOCUMENT}" Target="word/document.xml"/>
</Relationships>`

  const docRels = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="${PKG_REL_NS}">
  <Relationship Id="rId1" Type="${REL_STYLES}" Target="styles.xml"/>
</Relationships>`

  const documentXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="${W_NS}" xmlns:r="${R_NS}" xmlns:wp="${WP_NS}" xmlns:a="${A_NS}" xmlns:pic="${PIC_NS}" xmlns:w14="${W14_NS}" xmlns:w15="${W15_NS}">
  <w:body>
    <w:sectPr>
      <w:pgSz w:w="11906" w:h="16838"/>
      <w:pgMar w:top="1440" w:right="1800" w:bottom="1440" w:left="1800" w:header="851" w:footer="992" w:gutter="0"/>
    </w:sectPr>
  </w:body>
</w:document>`

  return {
    '[Content_Types].xml': utf8Encode(contentTypes),
    '_rels/.rels': utf8Encode(rootRels),
    'word/_rels/document.xml.rels': utf8Encode(docRels),
    'word/styles.xml': utf8Encode(defaultStylesXml()),
    'word/document.xml': utf8Encode(documentXml),
  }
}

function loadExistingMediaDataUrls(
  archive: Record<string, Uint8Array>,
  relsDoc: Document,
  mainDocPath: string,
): Map<string, string> {
  const map = new Map<string, string>()
  for (const rel of childElements(relsDoc.documentElement)) {
    if (!isLocalEl(rel, 'Relationship')) {
      continue
    }
    const id = rel.getAttribute('Id') || ''
    const type = rel.getAttribute('Type') || ''
    const target = rel.getAttribute('Target') || ''
    if (!id || !target || !(type === REL_IMAGE || type.endsWith('/image'))) {
      continue
    }
    const resolved = resolveZipRelativePath(mainDocPath, target)
    const bytes = archive[resolved]
    if (!bytes) {
      continue
    }
    const dotIdx = resolved.lastIndexOf('.')
    const ext = dotIdx >= 0 ? resolved.slice(dotIdx + 1).toLowerCase() : ''
    const mime = ALLOWED_IMAGE_EXT_TO_MIME[ext]
    if (mime) {
      map.set(id, `data:${mime};base64,${bytesToBase64(bytes)}`)
    }
  }
  return map
}

function getOriginalParagraphImageDataUrl(
  p: Element,
  mediaByRId: ReadonlyMap<string, string>,
): string | undefined {
  const blips = findDescendants(p, (el) => isEl(el, A_NS, 'a', 'blip'))
  for (const blip of blips) {
    const rId = getAttr(blip, R_NS, 'r', 'embed')
    if (rId && mediaByRId.has(rId)) {
      return mediaByRId.get(rId)
    }
  }
  const vImages = findDescendants(p, (el) => isEl(el, V_NS, 'v', 'imagedata'))
  for (const vImg of vImages) {
    const rId = getAttr(vImg, R_NS, 'r', 'id')
    if (rId && mediaByRId.has(rId)) {
      return mediaByRId.get(rId)
    }
  }
  return undefined
}

function extractOriginalTableCellsText(tbl: Element): string {
  const rows: string[][] = []
  for (const tr of findChildrenW(tbl, 'tr')) {
    const row: string[] = []
    for (const tc of findChildrenW(tr, 'tc')) {
      const pTexts: string[] = []
      for (const p of findChildrenW(tc, 'p')) {
        const chunks: string[] = []
        const visit = (el: Element) => {
          for (const child of childElements(el)) {
            if (isW(child, 'ins')) {
              continue
            }
            if (isW(child, 't') || isW(child, 'delText')) {
              chunks.push(child.textContent || '')
            } else if (isW(child, 'tab')) {
              chunks.push('\t')
            } else if (isW(child, 'br') || isW(child, 'cr')) {
              chunks.push('\n')
            } else if (!isW(child, 'pPr') && !isW(child, 'rPr')) {
              visit(child)
            }
          }
        }
        visit(p)
        pTexts.push(chunks.join(''))
      }
      row.push(pTexts.join('\n'))
    }
    rows.push(row)
  }
  const colCount = Math.max(1, ...rows.map((r) => r.length))
  return rows
    .map((r) => {
      const copy = [...r]
      while (copy.length < colCount) {
        copy.push('')
      }
      return copy.join('\t')
    })
    .join('\n')
}

function definedRunStyle(style: RunStyle): RunStyle {
  const out: RunStyle = {}
  if (style.bold !== undefined) {
    out.bold = style.bold
  }
  if (style.italic !== undefined) {
    out.italic = style.italic
  }
  if (style.underline !== undefined) {
    out.underline = style.underline
  }
  if (style.fontSize !== undefined) {
    out.fontSize = style.fontSize
  }
  if (style.fontFamily !== undefined) {
    out.fontFamily = style.fontFamily
  }
  if (style.color !== undefined) {
    out.color = style.color
  }
  return out
}

function sliceRunsRange(
  runs: TextRun[],
  rangeStart: number,
  rangeEnd: number,
): TextRun[] {
  if (rangeEnd <= rangeStart) {
    return []
  }
  const result: TextRun[] = []
  let offset = 0
  for (const run of runs) {
    const nextOffset = offset + run.text.length
    const s = Math.max(rangeStart, offset)
    const e = Math.min(rangeEnd, nextOffset)
    if (e > s) {
      result.push({
        ...run,
        text: run.text.slice(s - offset, e - offset),
      })
    }
    offset = nextOffset
  }
  return result
}

function findRunStyleAtOffset(
  runs: TextRun[],
  targetOffset: number,
  fallback: RunStyle,
): RunStyle {
  let offset = 0
  for (let i = 0; i < runs.length; i += 1) {
    const run = runs[i]
    const end = offset + run.text.length
    if (targetOffset < end || (i === runs.length - 1 && targetOffset === end)) {
      return mergeRunStyles(fallback, run)
    }
    offset = end
  }
  return fallback
}

function reconcileBlockRuns(block: Block, isScratchNewBlock: boolean): TextRun[] {
  const blockStyle: RunStyle = {
    bold: block.bold,
    italic: block.italic,
    underline: block.underline,
    fontSize: block.fontSize,
    fontFamily: block.fontFamily,
    color: block.color,
  }
  if (isScratchNewBlock) {
    if (block.kind === 'title') {
      if (blockStyle.bold === undefined) {
        blockStyle.bold = true
      }
      if (blockStyle.fontSize === undefined) {
        blockStyle.fontSize = 22
      }
    } else if (block.kind === 'heading') {
      if (blockStyle.bold === undefined) {
        blockStyle.bold = true
      }
      if (blockStyle.fontSize === undefined) {
        blockStyle.fontSize = 16
      }
    }
  }

  const targetText = block.text ?? ''
  const existingRuns = block.runs ?? []

  if (existingRuns.length === 0) {
    return [{ text: targetText, ...definedRunStyle(blockStyle) }]
  }

  if (existingRuns.length === 1) {
    const r0 = existingRuns[0]
    const merged = mergeRunStyles(r0, definedRunStyle(blockStyle))
    return [{ text: targetText, ...definedRunStyle(merged) }]
  }

  const applyFallbackToRun = (r: TextRun): TextRun => ({
    text: r.text,
    ...definedRunStyle(mergeRunStyles(blockStyle, r)),
  })

  const runsText = existingRuns.map((r) => r.text).join('')
  if (runsText === targetText) {
    return existingRuns.map(applyFallbackToRun)
  }

  const minLen = Math.min(runsText.length, targetText.length)
  let prefixLen = 0
  while (prefixLen < minLen && runsText[prefixLen] === targetText[prefixLen]) {
    prefixLen += 1
  }
  let suffixLen = 0
  while (
    suffixLen < minLen - prefixLen &&
    runsText[runsText.length - 1 - suffixLen] ===
      targetText[targetText.length - 1 - suffixLen]
  ) {
    suffixLen += 1
  }

  const prefixRuns = sliceRunsRange(existingRuns, 0, prefixLen).map(applyFallbackToRun)
  const suffixRuns = sliceRunsRange(
    existingRuns,
    runsText.length - suffixLen,
    runsText.length,
  ).map(applyFallbackToRun)
  const insertedMiddle = targetText.slice(prefixLen, targetText.length - suffixLen)

  const out: TextRun[] = [...prefixRuns]
  if (insertedMiddle.length > 0) {
    const midStyle = findRunStyleAtOffset(existingRuns, prefixLen, blockStyle)
    out.push({ text: insertedMiddle, ...definedRunStyle(midStyle) })
  }
  out.push(...suffixRuns)

  return out.length > 0 ? out : [{ text: targetText, ...definedRunStyle(blockStyle) }]
}

function resolveAnchorInText(
  text: string,
  anchor: Pick<Anchor, 'start' | 'end' | 'quote'>,
): { start: number; end: number } | null {
  const s = Number.isInteger(anchor.start) ? anchor.start : 0
  const e = Number.isInteger(anchor.end) ? anchor.end : s
  if (s >= 0 && e >= s && e <= text.length) {
    if (!anchor.quote || text.slice(s, e) === anchor.quote) {
      return { start: s, end: e }
    }
  }
  if (anchor.quote && anchor.quote.length > 0) {
    let bestIdx = -1
    let bestDist = Number.POSITIVE_INFINITY
    let searchFrom = 0
    while (searchFrom <= text.length - anchor.quote.length) {
      const idx = text.indexOf(anchor.quote, searchFrom)
      if (idx < 0) {
        break
      }
      const dist = Math.abs(idx - Math.max(0, s))
      if (dist < bestDist) {
        bestDist = dist
        bestIdx = idx
      }
      searchFrom = idx + 1
    }
    if (bestIdx >= 0) {
      return { start: bestIdx, end: bestIdx + anchor.quote.length }
    }
  }
  return null
}

function needsSpacePreserve(text: string): boolean {
  return (
    text.startsWith(' ') ||
    text.endsWith(' ') ||
    text.includes('  ') ||
    text.includes('\u00a0')
  )
}

function appendTextContentNodes(
  doc: Document,
  runEl: Element,
  text: string,
  useDelText: boolean,
): void {
  const tagLocal = useDelText ? 'delText' : 't'
  if (text.length === 0) {
    return
  }
  const lines = text.split('\n')
  for (let lIdx = 0; lIdx < lines.length; lIdx += 1) {
    if (lIdx > 0) {
      runEl.appendChild(createW(doc, 'br'))
    }
    const tabs = lines[lIdx].split('\t')
    for (let tIdx = 0; tIdx < tabs.length; tIdx += 1) {
      if (tIdx > 0) {
        runEl.appendChild(createW(doc, 'tab'))
      }
      const piece = tabs[tIdx]
      if (piece.length > 0) {
        const tEl = createW(doc, tagLocal)
        if (needsSpacePreserve(piece)) {
          setXmlSpacePreserve(tEl)
        }
        tEl.appendChild(doc.createTextNode(piece))
        runEl.appendChild(tEl)
      }
    }
  }
}

function createFormattedRunElement(
  doc: Document,
  text: string,
  style: RunStyle,
  options: {
    useDelText?: boolean
    templateRPr?: Element
    inheritedStyle?: RunStyle
  },
): Element {
  const r = createW(doc, 'r')
  const rPr = buildRunPropertiesElement(
    doc,
    style,
    options.templateRPr,
    options.inheritedStyle,
  )
  if (rPr) {
    r.appendChild(rPr)
  }
  appendTextContentNodes(doc, r, text, Boolean(options.useDelText))
  return r
}

function appendCommentReferenceRun(doc: Document, parent: Element, id: number): void {
  const r = createW(doc, 'r')
  const ref = createW(doc, 'commentReference')
  setWAttr(ref, 'id', String(id))
  r.appendChild(ref)
  parent.appendChild(r)
}

function appendCommentStart(doc: Document, parent: Element, id: number): void {
  const startEl = createW(doc, 'commentRangeStart')
  setWAttr(startEl, 'id', String(id))
  parent.appendChild(startEl)
}

function appendCommentEndAndRef(doc: Document, parent: Element, id: number): void {
  const endEl = createW(doc, 'commentRangeEnd')
  setWAttr(endEl, 'id', String(id))
  parent.appendChild(endEl)
  appendCommentReferenceRun(doc, parent, id)
}

function populateParagraphInlineContent(
  doc: Document,
  p: Element,
  runs: TextRun[],
  comments: ResolvedCommentSpan[],
  suggestions: ResolvedSuggestionSpan[],
  options: {
    templateRPr?: Element
    inheritedStyle?: RunStyle
    isoTimestamp: string
  },
): void {
  const fullText = runs.map((r) => r.text).join('')
  const totalLen = fullText.length

  const sortedSuggestions = [...suggestions]
    .filter((s) => s.start >= 0 && s.end >= s.start && s.end <= totalLen)
    .sort((a, b) => a.start - b.start || a.end - b.end)

  const nonOverlappingSuggestions: ResolvedSuggestionSpan[] = []
  let lastEnd = -1
  let lastWasZeroLenAt = -1
  for (const s of sortedSuggestions) {
    if (s.start < lastEnd) {
      continue
    }
    if (s.start === s.end && s.start === lastWasZeroLenAt) {
      continue
    }
    nonOverlappingSuggestions.push(s)
    lastEnd = s.end
    if (s.start === s.end) {
      lastWasZeroLenAt = s.start
    }
  }

  const adjustedComments = comments.map((c) => {
    let start = Math.max(0, Math.min(c.start, totalLen))
    let end = Math.max(start, Math.min(c.end, totalLen))
    for (const s of nonOverlappingSuggestions) {
      if (s.end > s.start) {
        if (start > s.start && start < s.end) {
          start = s.start
        }
        if (end > s.start && end < s.end) {
          end = s.end
        }
      }
    }
    return { commentIds: c.commentIds, start, end }
  })

  const pointSet = new Set<number>([0, totalLen])
  let runBoundary = 0
  for (const r of runs) {
    pointSet.add(runBoundary)
    runBoundary += r.text.length
    pointSet.add(runBoundary)
  }
  for (const c of adjustedComments) {
    pointSet.add(c.start)
    pointSet.add(c.end)
  }
  for (const s of nonOverlappingSuggestions) {
    pointSet.add(s.start)
    pointSet.add(s.end)
  }
  const points = Array.from(pointSet)
    .filter((pt) => pt >= 0 && pt <= totalLen)
    .sort((a, b) => a - b)

  const openedComments = new Set<number>()
  const closedComments = new Set<number>()
  const emittedZeroSuggestions = new Set<number>()

  const emitPointMarkersAt = (pos: number) => {
    for (const c of adjustedComments) {
      if (c.end > c.start && c.end === pos) {
        for (const cid of c.commentIds) {
          if (openedComments.has(cid) && !closedComments.has(cid)) {
            appendCommentEndAndRef(doc, p, cid)
            closedComments.add(cid)
          }
        }
      }
    }

    for (const c of adjustedComments) {
      if (c.start === c.end && c.start === pos) {
        for (const cid of c.commentIds) {
          if (!closedComments.has(cid)) {
            appendCommentStart(doc, p, cid)
            appendCommentEndAndRef(doc, p, cid)
            openedComments.add(cid)
            closedComments.add(cid)
          }
        }
      }
    }

    for (let sIdx = 0; sIdx < nonOverlappingSuggestions.length; sIdx += 1) {
      const s = nonOverlappingSuggestions[sIdx]
      if (s.start === s.end && s.start === pos && !emittedZeroSuggestions.has(sIdx)) {
        emittedZeroSuggestions.add(sIdx)
        if (s.basisCommentId !== undefined) {
          appendCommentStart(doc, p, s.basisCommentId)
        }
        if (s.replacement.length > 0) {
          const ins = createW(doc, 'ins')
          setWAttr(ins, 'id', String(s.revId))
          setWAttr(ins, 'author', s.author)
          setWAttr(ins, 'date', options.isoTimestamp)
          const styleAtPos = findRunStyleAtOffset(
            runs,
            pos,
            options.inheritedStyle ?? {},
          )
          ins.appendChild(
            createFormattedRunElement(doc, s.replacement, styleAtPos, {
              templateRPr: options.templateRPr,
              inheritedStyle: options.inheritedStyle,
            }),
          )
          p.appendChild(ins)
        }
        if (s.basisCommentId !== undefined) {
          appendCommentEndAndRef(doc, p, s.basisCommentId)
        }
      }
    }

    for (const c of adjustedComments) {
      if (c.end > c.start && c.start === pos) {
        for (const cid of c.commentIds) {
          if (!openedComments.has(cid)) {
            appendCommentStart(doc, p, cid)
            openedComments.add(cid)
          }
        }
      }
    }
  }

  let pIdx = 0
  while (pIdx < points.length) {
    const pos = points[pIdx]
    emitPointMarkersAt(pos)

    if (pIdx === points.length - 1) {
      break
    }

    const rangeSug = nonOverlappingSuggestions.find(
      (s) => s.end > s.start && s.start === pos,
    )
    if (rangeSug) {
      if (rangeSug.basisCommentId !== undefined) {
        appendCommentStart(doc, p, rangeSug.basisCommentId)
      }
      const del = createW(doc, 'del')
      setWAttr(del, 'id', String(rangeSug.revId))
      setWAttr(del, 'author', rangeSug.author)
      setWAttr(del, 'date', options.isoTimestamp)
      const deletedSlices = sliceRunsRange(runs, rangeSug.start, rangeSug.end)
      for (const slice of deletedSlices) {
        del.appendChild(
          createFormattedRunElement(doc, slice.text, slice, {
            useDelText: true,
            templateRPr: options.templateRPr,
            inheritedStyle: options.inheritedStyle,
          }),
        )
      }
      p.appendChild(del)

      if (rangeSug.replacement.length > 0) {
        const ins = createW(doc, 'ins')
        setWAttr(ins, 'id', String(rangeSug.revId + 1))
        setWAttr(ins, 'author', rangeSug.author)
        setWAttr(ins, 'date', options.isoTimestamp)
        const firstDelStyle = deletedSlices[0] ?? options.inheritedStyle ?? {}
        ins.appendChild(
          createFormattedRunElement(doc, rangeSug.replacement, firstDelStyle, {
            templateRPr: options.templateRPr,
            inheritedStyle: options.inheritedStyle,
          }),
        )
        p.appendChild(ins)
      }

      if (rangeSug.basisCommentId !== undefined) {
        appendCommentEndAndRef(doc, p, rangeSug.basisCommentId)
      }

      while (pIdx < points.length && points[pIdx] < rangeSug.end) {
        pIdx += 1
      }
      continue
    }

    const nextPos = points[pIdx + 1]
    if (nextPos > pos) {
      const slices = sliceRunsRange(runs, pos, nextPos)
      for (const slice of slices) {
        p.appendChild(
          createFormattedRunElement(doc, slice.text, slice, {
            templateRPr: options.templateRPr,
            inheritedStyle: options.inheritedStyle,
          }),
        )
      }
    }
    pIdx += 1
  }
}

function findParagraphMarkTemplateRPr(p: Element): Element | undefined {
  const pPr = findChildW(p, 'pPr')
  const pMarkRPr = pPr ? findChildW(pPr, 'rPr') : undefined
  if (pMarkRPr) {
    return pMarkRPr.cloneNode(true) as Element
  }
  const contentRuns = findChildrenW(p, 'r').filter(
    (r) => !findChildW(r, 'commentReference'),
  )
  if (contentRuns.length === 1) {
    const singleRPr = findChildW(contentRuns[0], 'rPr')
    if (singleRPr) {
      return singleRPr.cloneNode(true) as Element
    }
  }
  return undefined
}

function stripParagraphInlineChildrenKeepPPr(p: Element): Element | undefined {
  const templateRPr = findParagraphMarkTemplateRPr(p)
  const toRemove: Node[] = []
  for (let i = 0; i < p.childNodes.length; i += 1) {
    const node = p.childNodes[i]
    if (!isW(node, 'pPr')) {
      toRemove.push(node)
    }
  }
  for (const node of toRemove) {
    p.removeChild(node)
  }
  return templateRPr
}

function stripCommentMarkersFromClonedImageParagraph(p: Element): void {
  const removeList: Element[] = []
  const visit = (parent: Element) => {
    for (const child of childElements(parent)) {
      if (isW(child, 'commentRangeStart') || isW(child, 'commentRangeEnd')) {
        removeList.push(child)
      } else if (isW(child, 'r') && findChildW(child, 'commentReference')) {
        const subChildren = childElements(child).filter(
          (c) => !isW(c, 'rPr') && !isW(c, 'commentReference'),
        )
        if (subChildren.length === 0) {
          removeList.push(child)
        } else {
          const ref = findChildW(child, 'commentReference')
          if (ref) {
            removeList.push(ref)
          }
        }
      } else {
        visit(child)
      }
    }
  }
  visit(p)
  for (const el of removeList) {
    el.parentNode?.removeChild(el)
  }
}

function ensureContentTypeDefault(
  ctDoc: Document,
  extension: string,
  contentType: string,
): void {
  const root = ctDoc.documentElement
  for (const child of childElements(root)) {
    if (
      isLocalEl(child, 'Default') &&
      (child.getAttribute('Extension') || '').toLowerCase() === extension.toLowerCase()
    ) {
      return
    }
  }
  const def = ctDoc.createElementNS(CT_NS, 'Default')
  def.setAttribute('Extension', extension)
  def.setAttribute('ContentType', contentType)
  root.insertBefore(def, root.firstChild)
}

function setContentTypeOverride(
  ctDoc: Document,
  partName: string,
  contentType: string | null,
): void {
  const root = ctDoc.documentElement
  const normalizedPart = partName.startsWith('/') ? partName : `/${partName}`
  const existing: Element[] = []
  for (const child of childElements(root)) {
    if (
      isLocalEl(child, 'Override') &&
      child.getAttribute('PartName') === normalizedPart
    ) {
      existing.push(child)
    }
  }
  for (const el of existing) {
    root.removeChild(el)
  }
  if (contentType) {
    const ov = ctDoc.createElementNS(CT_NS, 'Override')
    ov.setAttribute('PartName', normalizedPart)
    ov.setAttribute('ContentType', contentType)
    root.appendChild(ov)
  }
}

function allocateNextRelationshipId(relsDoc: Document): string {
  const used = new Set<string>()
  let maxNum = 0
  for (const child of childElements(relsDoc.documentElement)) {
    if (!isLocalEl(child, 'Relationship')) {
      continue
    }
    const id = child.getAttribute('Id') || ''
    used.add(id)
    const m = /^rId(\d+)$/i.exec(id)
    if (m) {
      maxNum = Math.max(maxNum, Number(m[1]))
    }
  }
  let candidateNum = maxNum + 1
  while (used.has(`rId${candidateNum}`)) {
    candidateNum += 1
  }
  return `rId${candidateNum}`
}

function upsertSingletonRelationship(
  relsDoc: Document,
  relType: string,
  target: string | null,
): void {
  const root = relsDoc.documentElement
  const matches: Element[] = []
  for (const child of childElements(root)) {
    if (isLocalEl(child, 'Relationship') && child.getAttribute('Type') === relType) {
      matches.push(child)
    }
  }
  for (const el of matches) {
    root.removeChild(el)
  }
  if (target) {
    const id = allocateNextRelationshipId(relsDoc)
    const rel = relsDoc.createElementNS(PKG_REL_NS, 'Relationship')
    rel.setAttribute('Id', id)
    rel.setAttribute('Type', relType)
    rel.setAttribute('Target', target)
    root.appendChild(rel)
  }
}

function addMediaImageToPackage(
  archive: Record<string, Uint8Array>,
  ctDoc: Document,
  relsDoc: Document,
  mainDocPath: string,
  imageDataUrl: string,
): { rId: string; cx: number; cy: number } {
  const parsed = parseDataUrlImage(imageDataUrl)
  let idx = 1
  while (archive[`word/media/image${idx}.${parsed.ext}`]) {
    idx += 1
  }
  const mediaArchivePath = `word/media/image${idx}.${parsed.ext}`
  archive[mediaArchivePath] = parsed.bytes

  ensureContentTypeDefault(ctDoc, parsed.ext, parsed.mime)
  const rId = allocateNextRelationshipId(relsDoc)
  const rel = relsDoc.createElementNS(PKG_REL_NS, 'Relationship')
  rel.setAttribute('Id', rId)
  rel.setAttribute('Type', REL_IMAGE)
  rel.setAttribute('Target', relativeTargetFromPart(mainDocPath, mediaArchivePath))
  relsDoc.documentElement.appendChild(rel)

  const { cx, cy } = readImageDimensionsEmu(parsed.bytes, parsed.mime)
  return { rId, cx, cy }
}

function buildInlineImageParagraph(
  doc: Document,
  rId: string,
  cx: number,
  cy: number,
  altText: string,
  drawingSeq: number,
  align?: Block['align'],
): Element {
  const p = createW(doc, 'p')
  if (align) {
    const pPr = createW(doc, 'pPr')
    const jc = createW(doc, 'jc')
    setWAttr(jc, 'val', align === 'justify' ? 'both' : align)
    pPr.appendChild(jc)
    p.appendChild(pPr)
  }

  const r = createW(doc, 'r')
  const drawing = createW(doc, 'drawing')
  const inline = createXmlEl(doc, WP_NS, 'wp', 'inline')
  inline.setAttribute('distT', '0')
  inline.setAttribute('distB', '0')
  inline.setAttribute('distL', '0')
  inline.setAttribute('distR', '0')

  const extent = createXmlEl(doc, WP_NS, 'wp', 'extent')
  extent.setAttribute('cx', String(cx))
  extent.setAttribute('cy', String(cy))
  inline.appendChild(extent)

  const docPr = createXmlEl(doc, WP_NS, 'wp', 'docPr')
  docPr.setAttribute('id', String(drawingSeq))
  docPr.setAttribute('name', `Picture ${drawingSeq}`)
  if (altText) {
    docPr.setAttribute('descr', altText)
  }
  inline.appendChild(docPr)

  const cNvGraphicFramePr = createXmlEl(doc, WP_NS, 'wp', 'cNvGraphicFramePr')
  const graphicFrameLocks = createXmlEl(doc, A_NS, 'a', 'graphicFrameLocks')
  graphicFrameLocks.setAttribute('noChangeAspect', '1')
  cNvGraphicFramePr.appendChild(graphicFrameLocks)
  inline.appendChild(cNvGraphicFramePr)

  const graphic = createXmlEl(doc, A_NS, 'a', 'graphic')
  const graphicData = createXmlEl(doc, A_NS, 'a', 'graphicData')
  graphicData.setAttribute('uri', PIC_NS)

  const pic = createXmlEl(doc, PIC_NS, 'pic', 'pic')
  const nvPicPr = createXmlEl(doc, PIC_NS, 'pic', 'nvPicPr')
  const cNvPr = createXmlEl(doc, PIC_NS, 'pic', 'cNvPr')
  cNvPr.setAttribute('id', String(drawingSeq))
  cNvPr.setAttribute('name', `image${drawingSeq}`)
  if (altText) {
    cNvPr.setAttribute('descr', altText)
  }
  nvPicPr.appendChild(cNvPr)
  nvPicPr.appendChild(createXmlEl(doc, PIC_NS, 'pic', 'cNvPicPr'))
  pic.appendChild(nvPicPr)

  const blipFill = createXmlEl(doc, PIC_NS, 'pic', 'blipFill')
  const blip = createXmlEl(doc, A_NS, 'a', 'blip')
  setAttr(blip, R_NS, 'r', 'embed', rId)
  blipFill.appendChild(blip)
  const stretch = createXmlEl(doc, A_NS, 'a', 'stretch')
  stretch.appendChild(createXmlEl(doc, A_NS, 'a', 'fillRect'))
  blipFill.appendChild(stretch)
  pic.appendChild(blipFill)

  const spPr = createXmlEl(doc, PIC_NS, 'pic', 'spPr')
  const xfrm = createXmlEl(doc, A_NS, 'a', 'xfrm')
  const off = createXmlEl(doc, A_NS, 'a', 'off')
  off.setAttribute('x', '0')
  off.setAttribute('y', '0')
  xfrm.appendChild(off)
  const ext = createXmlEl(doc, A_NS, 'a', 'ext')
  ext.setAttribute('cx', String(cx))
  ext.setAttribute('cy', String(cy))
  xfrm.appendChild(ext)
  spPr.appendChild(xfrm)
  const prstGeom = createXmlEl(doc, A_NS, 'a', 'prstGeom')
  prstGeom.setAttribute('prst', 'rect')
  prstGeom.appendChild(createXmlEl(doc, A_NS, 'a', 'avLst'))
  spPr.appendChild(prstGeom)
  pic.appendChild(spPr)

  graphicData.appendChild(pic)
  graphic.appendChild(graphicData)
  inline.appendChild(graphic)
  drawing.appendChild(inline)
  r.appendChild(drawing)
  p.appendChild(r)
  return p
}

function resolveTableGridCells(block: Block, origTableText?: string): string[][] {
  let rows: string[][]
  if (block.cells && block.cells.length > 0) {
    const cellsText = block.cells.map((r) => r.join('\t')).join('\n')
    if (
      origTableText !== undefined &&
      cellsText === origTableText &&
      block.text !== origTableText &&
      block.text.trim().length > 0
    ) {
      rows = block.text.split('\n').map((line) => line.split('\t'))
    } else {
      rows = block.cells.map((r) => [...r])
    }
  } else if (block.text) {
    rows = block.text.split('\n').map((line) => line.split('\t'))
  } else {
    rows = [['']]
  }

  const colCount = Math.max(1, ...rows.map((r) => r.length))
  return rows.map((r) => {
    const copy = [...r]
    while (copy.length < colCount) {
      copy.push('')
    }
    return copy
  })
}

function buildScratchTableProperties(doc: Document, colCount: number): {
  tblPr: Element
  tblGrid: Element
} {
  const tblPr = createW(doc, 'tblPr')
  const tblStyle = createW(doc, 'tblStyle')
  setWAttr(tblStyle, 'val', 'TableGrid')
  tblPr.appendChild(tblStyle)

  const tblW = createW(doc, 'tblW')
  setWAttr(tblW, 'w', '5000')
  setWAttr(tblW, 'type', 'pct')
  tblPr.appendChild(tblW)

  const borders = createW(doc, 'tblBorders')
  for (const side of ['top', 'left', 'bottom', 'right', 'insideH', 'insideV']) {
    const b = createW(doc, side)
    setWAttr(b, 'val', 'single')
    setWAttr(b, 'sz', '4')
    setWAttr(b, 'space', '0')
    setWAttr(b, 'color', 'D0D7DE')
    borders.appendChild(b)
  }
  tblPr.appendChild(borders)

  const tblGrid = createW(doc, 'tblGrid')
  const colWidthTwips = String(Math.max(720, Math.floor(9000 / Math.max(1, colCount))))
  for (let c = 0; c < colCount; c += 1) {
    const gridCol = createW(doc, 'gridCol')
    setWAttr(gridCol, 'w', colWidthTwips)
    tblGrid.appendChild(gridCol)
  }

  return { tblPr, tblGrid }
}

function buildCommentsXmlDocuments(
  records: CommentRecordToWrite[],
  isoTimestamp: string,
): { commentsXml: string; commentsExtendedXml?: string } {
  const commentsDoc = parseXml(
    `<w:comments xmlns:w="${W_NS}" xmlns:w14="${W14_NS}"/>`,
    'word/comments.xml',
  )
  const root = commentsDoc.documentElement

  for (const rec of records) {
    const commentEl = createW(commentsDoc, 'comment')
    setWAttr(commentEl, 'id', String(rec.numericId))
    setWAttr(commentEl, 'author', rec.author || '审阅人')
    setWAttr(commentEl, 'date', isoTimestamp)
    if (rec.initials) {
      setWAttr(commentEl, 'initials', rec.initials)
    }

    const lines = (rec.text || '').split('\n')
    for (let i = 0; i < lines.length; i += 1) {
      const p = createW(commentsDoc, 'p')
      if (i === lines.length - 1) {
        setAttr(p, W14_NS, 'w14', 'paraId', rec.paraId)
      }
      const r = createW(commentsDoc, 'r')
      const t = createW(commentsDoc, 't')
      if (needsSpacePreserve(lines[i])) {
        setXmlSpacePreserve(t)
      }
      t.appendChild(commentsDoc.createTextNode(lines[i]))
      r.appendChild(t)
      p.appendChild(r)
      commentEl.appendChild(p)
    }

    root.appendChild(commentEl)
  }

  const needsExtended = records.some((r) => Boolean(r.parentParaId) || r.done)
  if (!needsExtended) {
    return { commentsXml: serializeXml(commentsDoc) }
  }

  const extDoc = parseXml(
    `<w15:commentsEx xmlns:w15="${W15_NS}"/>`,
    'word/commentsExtended.xml',
  )
  const extRoot = extDoc.documentElement
  for (const rec of records) {
    const ex = createXmlEl(extDoc, W15_NS, 'w15', 'commentEx')
    setAttr(ex, W15_NS, 'w15', 'paraId', rec.paraId)
    if (rec.parentParaId) {
      setAttr(ex, W15_NS, 'w15', 'paraIdParent', rec.parentParaId)
    }
    setAttr(ex, W15_NS, 'w15', 'done', rec.done ? '1' : '0')
    extRoot.appendChild(ex)
  }

  return {
    commentsXml: serializeXml(commentsDoc),
    commentsExtendedXml: serializeXml(extDoc),
  }
}

export function exportDocxBlob(content: DocContent, reviewed: boolean): Blob {
  if (!content || !Array.isArray(content.blocks)) {
    throw new Error('无效的文档内容结构')
  }

  let archive: Record<string, Uint8Array>
  let mainDocPath = 'word/document.xml'

  if (content.originalDocx !== undefined && content.originalDocx !== '') {
    const origBytes = base64ToBytes(content.originalDocx)
    const unzipped = unzipDocxSafely(origBytes)
    const validated = validateOoxmlPackageSecurity(unzipped)
    archive = { ...unzipped }
    mainDocPath = validated.mainDocPath
  } else {
    archive = createBaseScratchArchive()
  }

  const ctDoc = parseXml(
    utf8Decode(archive['[Content_Types].xml'], true),
    '[Content_Types].xml',
  )
  const docRelsPath = getRelsPathForPart(mainDocPath)
  const relsDoc = archive[docRelsPath]
    ? parseXml(utf8Decode(archive[docRelsPath], true), docRelsPath)
    : parseXml(
        `<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="${PKG_REL_NS}"/>`,
        docRelsPath,
      )

  const existingMediaByRId = loadExistingMediaDataUrls(archive, relsDoc, mainDocPath)

  let stylesPath: string | undefined = archive['word/styles.xml']
    ? 'word/styles.xml'
    : undefined
  for (const rel of childElements(relsDoc.documentElement)) {
    if (
      isLocalEl(rel, 'Relationship') &&
      (rel.getAttribute('Type') || '').endsWith('/styles')
    ) {
      const target = rel.getAttribute('Target')
      if (target) {
        stylesPath = resolveZipRelativePath(mainDocPath, target)
      }
    }
  }
  const styles: ResolvedDocStyles = parseDocStyles(
    stylesPath && archive[stylesPath]
      ? utf8Decode(archive[stylesPath], true)
      : undefined,
  )

  const doc = parseXml(utf8Decode(archive[mainDocPath], true), mainDocPath)
  ensureRootNamespaces(doc.documentElement, [
    ['w', W_NS],
    ['r', R_NS],
    ['wp', WP_NS],
    ['a', A_NS],
    ['pic', PIC_NS],
    ['w14', W14_NS],
    ['w15', W15_NS],
  ])

  const body = findChildW(doc.documentElement, 'body')
  if (!body) {
    throw new Error('DOCX 主文档缺少 w:body')
  }

  const origBodyElements: Element[] = []
  let trailingSectPr: Element | undefined
  for (const child of childElements(body)) {
    if (isW(child, 'sectPr')) {
      trailingSectPr = child.cloneNode(true) as Element
    } else {
      origBodyElements.push(child.cloneNode(true) as Element)
    }
  }

  while (body.firstChild) {
    body.removeChild(body.firstChild)
  }

  const commentsByBlock = new Map<string, DocComment[]>()
  const suggestionsByBlock = new Map<string, Suggestion[]>()
  if (reviewed) {
    for (const c of content.comments ?? []) {
      if (c.resolved) {
        continue
      }
      const list = commentsByBlock.get(c.blockId) ?? []
      list.push(c)
      commentsByBlock.set(c.blockId, list)
    }
    for (const s of content.suggestions ?? []) {
      if (s.status !== 'pending') {
        continue
      }
      const list = suggestionsByBlock.get(s.blockId) ?? []
      list.push(s)
      suggestionsByBlock.set(s.blockId, list)
    }
  }

  const commentRecords: CommentRecordToWrite[] = []
  let nextCommentNumericId = 0
  let nextParaHexSeq = 1
  let nextRevNumericId = 1
  let nextDrawingSeq = 100
  const isoTimestamp = '2026-01-01T00:00:00Z'

  const allocParaId = () => (nextParaHexSeq++).toString(16).toUpperCase().padStart(8, '0')

  const registerDocCommentRecord = (c: DocComment): number[] => {
    const rootNumericId = nextCommentNumericId++
    const rootParaId = allocParaId()
    commentRecords.push({
      numericId: rootNumericId,
      paraId: rootParaId,
      author: c.author || '审阅人',
      text: c.text || '',
      done: false,
    })
    const ids = [rootNumericId]
    for (const replyText of c.replies ?? []) {
      if (!replyText) {
        continue
      }
      const replyNumericId = nextCommentNumericId++
      commentRecords.push({
        numericId: replyNumericId,
        paraId: allocParaId(),
        parentParaId: rootParaId,
        author: c.author || '审阅人',
        text: replyText,
        done: false,
      })
      ids.push(replyNumericId)
    }
    return ids
  }

  const registerSuggestionBasisComment = (s: Suggestion): number | undefined => {
    const reasonText = (s.reason || '').trim()
    const titleText = (s.title || '').trim()
    if (!reasonText && !titleText) {
      return undefined
    }
    const formattedText =
      titleText && reasonText ? `【${titleText}】${reasonText}` : reasonText || titleText
    const initials = s.level
      ? `${SUGGESTION_COMMENT_INITIALS}:${s.level}`
      : SUGGESTION_COMMENT_INITIALS
    const cid = nextCommentNumericId++
    commentRecords.push({
      numericId: cid,
      paraId: allocParaId(),
      author: s.source || 'AI 审阅',
      initials,
      text: formattedText,
      done: false,
    })
    return cid
  }

  const prepareMarkupsForText = (
    text: string,
    rawComments: DocComment[],
    rawSuggestions: Suggestion[],
    baseOffset = 0,
  ): {
    commentSpans: ResolvedCommentSpan[]
    suggestionSpans: ResolvedSuggestionSpan[]
  } => {
    const commentSpans: ResolvedCommentSpan[] = []
    for (const c of rawComments) {
      const localAnchor = {
        start: c.start - baseOffset,
        end: c.end - baseOffset,
        quote: c.quote,
      }
      const resolved = resolveAnchorInText(text, localAnchor) ?? {
        start: Math.max(0, Math.min(localAnchor.start, text.length)),
        end: Math.max(
          Math.max(0, Math.min(localAnchor.start, text.length)),
          Math.min(localAnchor.end, text.length),
        ),
      }
      const ids = registerDocCommentRecord(c)
      commentSpans.push({
        commentIds: ids,
        start: resolved.start,
        end: resolved.end,
      })
    }

    const suggestionSpans: ResolvedSuggestionSpan[] = []
    for (const s of rawSuggestions) {
      const localAnchor = {
        start: s.start - baseOffset,
        end: s.end - baseOffset,
        quote: s.quote,
      }
      const resolved = resolveAnchorInText(text, localAnchor)
      if (!resolved) {
        continue
      }
      if (resolved.start === resolved.end && !s.replacement) {
        continue
      }
      const revId = nextRevNumericId
      nextRevNumericId += 2
      const basisCommentId = registerSuggestionBasisComment(s)
      suggestionSpans.push({
        revId,
        basisCommentId,
        start: resolved.start,
        end: resolved.end,
        replacement: s.replacement ?? '',
        author: s.source || 'AI 审阅',
      })
    }

    return { commentSpans, suggestionSpans }
  }

  for (const block of content.blocks) {
    const origEl =
      block.sourceIndex !== undefined &&
      block.sourceIndex >= 0 &&
      block.sourceIndex < origBodyElements.length
        ? origBodyElements[block.sourceIndex]
        : undefined

    const blockComments = commentsByBlock.get(block.id) ?? []
    const blockSuggestions = suggestionsByBlock.get(block.id) ?? []

    if (block.kind === 'pageBreak') {
      const p = createW(doc, 'p')
      const r = createW(doc, 'r')
      const br = createW(doc, 'br')
      setWAttr(br, 'type', 'page')
      r.appendChild(br)
      p.appendChild(r)
      body.appendChild(p)
      continue
    }

    if (block.kind === 'image') {
      const origImgUrl =
        origEl && isW(origEl, 'p')
          ? getOriginalParagraphImageDataUrl(origEl, existingMediaByRId)
          : undefined

      let imgP: Element | undefined
      if (
        origEl &&
        isW(origEl, 'p') &&
        origImgUrl &&
        (!block.image || block.image === origImgUrl)
      ) {
        imgP = origEl.cloneNode(true) as Element
        stripCommentMarkersFromClonedImageParagraph(imgP)
        if (block.align) {
          let pPr = findChildW(imgP, 'pPr')
          if (!pPr) {
            pPr = createW(doc, 'pPr')
            imgP.insertBefore(pPr, imgP.firstChild)
          }
          const origPStyle = parseParagraphPr(findChildW(origEl, 'pPr'), styles)
          applyParagraphStyleToElement(doc, pPr, block, {
            originalParagraphStyle: origPStyle,
            isClonedParagraph: true,
            availableStyleIds: styles.availableParagraphStyleIds,
          })
        }
      } else if (block.image) {
        const added = addMediaImageToPackage(
          archive,
          ctDoc,
          relsDoc,
          mainDocPath,
          block.image,
        )
        imgP = buildInlineImageParagraph(
          doc,
          added.rId,
          added.cx,
          added.cy,
          block.text || '',
          nextDrawingSeq++,
          block.align,
        )
      }

      if (imgP) {
        if (blockComments.length > 0) {
          const firstContentNode =
            childElements(imgP).find((c) => !isW(c, 'pPr')) ?? null
          const allIds: number[] = []
          for (const c of blockComments) {
            allIds.push(...registerDocCommentRecord(c))
          }
          for (const cid of allIds) {
            const startEl = createW(doc, 'commentRangeStart')
            setWAttr(startEl, 'id', String(cid))
            imgP.insertBefore(startEl, firstContentNode)
          }
          for (const cid of allIds) {
            appendCommentEndAndRef(doc, imgP, cid)
          }
        }
        body.appendChild(imgP)
        continue
      }
    }

    if (block.kind === 'table') {
      const isOrigTable = Boolean(origEl && isW(origEl, 'tbl'))
      const origTableText = isOrigTable
        ? extractOriginalTableCellsText(origEl!)
        : undefined
      const grid = resolveTableGridCells(block, origTableText)
      const colCount = Math.max(1, ...grid.map((r) => r.length))

      let tbl: Element
      let origRows: Element[] = []

      if (isOrigTable) {
        tbl = origEl!.cloneNode(true) as Element
        origRows = findChildrenW(tbl, 'tr').map((r) => r.cloneNode(true) as Element)
        for (const existingTr of findChildrenW(tbl, 'tr')) {
          tbl.removeChild(existingTr)
        }
        const tblGrid = findChildW(tbl, 'tblGrid')
        if (tblGrid) {
          const cols = findChildrenW(tblGrid, 'gridCol')
          const templateCol = cols[cols.length - 1]
          while (cols.length < colCount) {
            const nextCol = templateCol
              ? (templateCol.cloneNode(true) as Element)
              : createW(doc, 'gridCol')
            if (!templateCol) {
              setWAttr(nextCol, 'w', String(Math.floor(9000 / colCount)))
            }
            tblGrid.appendChild(nextCol)
            cols.push(nextCol)
          }
          while (cols.length > colCount && cols.length > 1) {
            const removed = cols.pop()!
            tblGrid.removeChild(removed)
          }
        }
      } else {
        tbl = createW(doc, 'tbl')
        const scratch = buildScratchTableProperties(doc, colCount)
        tbl.appendChild(scratch.tblPr)
        tbl.appendChild(scratch.tblGrid)
      }

      let cellRunningOffset = 0
      for (let rIdx = 0; rIdx < grid.length; rIdx += 1) {
        if (rIdx > 0) {
          cellRunningOffset += 1
        }
        const templateTr = origRows[rIdx] ?? origRows[origRows.length - 1]
        const tr = templateTr
          ? (templateTr.cloneNode(true) as Element)
          : createW(doc, 'tr')
        const origTcs = findChildrenW(tr, 'tc').map((c) => c.cloneNode(true) as Element)
        for (const existingTc of findChildrenW(tr, 'tc')) {
          tr.removeChild(existingTc)
        }

        for (let cIdx = 0; cIdx < grid[rIdx].length; cIdx += 1) {
          if (cIdx > 0) {
            cellRunningOffset += 1
          }
          const cellText = grid[rIdx][cIdx]
          const cellStart = cellRunningOffset
          const cellEnd = cellStart + cellText.length
          cellRunningOffset = cellEnd

          const templateTc = origTcs[cIdx] ?? origTcs[origTcs.length - 1]
          const tc = templateTc
            ? (templateTc.cloneNode(true) as Element)
            : createW(doc, 'tc')
          if (!findChildW(tc, 'tcPr') && !templateTc) {
            const tcPr = createW(doc, 'tcPr')
            const tcW = createW(doc, 'tcW')
            setWAttr(tcW, 'w', String(Math.floor(5000 / colCount)))
            setWAttr(tcW, 'type', 'pct')
            tcPr.appendChild(tcW)
            tc.insertBefore(tcPr, tc.firstChild)
          }

          const origCellPs = findChildrenW(tc, 'p').map(
            (cp) => cp.cloneNode(true) as Element,
          )
          for (const existingP of findChildrenW(tc, 'p')) {
            tc.removeChild(existingP)
          }

          const cellComments = blockComments.filter(
            (c) =>
              (c.start >= cellStart && c.start <= cellEnd) ||
              (c.quote && cellText.includes(c.quote)),
          )
          const cellSuggestions = blockSuggestions.filter(
            (s) =>
              (s.start >= cellStart && s.end <= cellEnd) ||
              (s.quote && cellText.includes(s.quote)),
          )

          const cellLines = cellText.split('\n')
          let lineRunningInCell = 0

          for (let lIdx = 0; lIdx < cellLines.length; lIdx += 1) {
            if (lIdx > 0) {
              lineRunningInCell += 1
            }
            const lineText = cellLines[lIdx]
            const lineGlobalStart = cellStart + lineRunningInCell
            const lineGlobalEnd = lineGlobalStart + lineText.length
            lineRunningInCell += lineText.length

            const baseCellP = origCellPs[lIdx] ?? origCellPs[0]
            const cellP = baseCellP
              ? (baseCellP.cloneNode(true) as Element)
              : createW(doc, 'p')
            const templateRPr = stripParagraphInlineChildrenKeepPPr(cellP)
            const origCellPStyle = parseParagraphPr(findChildW(cellP, 'pPr'), styles)

            const lineComments =
              cellLines.length === 1
                ? cellComments
                : cellComments.filter(
                    (c) => c.start >= lineGlobalStart && c.start <= lineGlobalEnd,
                  )
            const lineSuggestions =
              cellLines.length === 1
                ? cellSuggestions
                : cellSuggestions.filter(
                    (s) => s.start >= lineGlobalStart && s.end <= lineGlobalEnd,
                  )

            const { commentSpans, suggestionSpans } = prepareMarkupsForText(
              lineText,
              lineComments,
              lineSuggestions,
              lineGlobalStart,
            )

            const cellRunStyle: RunStyle = definedRunStyle({
              fontSize: block.fontSize ?? origCellPStyle.runStyle.fontSize,
              fontFamily: block.fontFamily ?? origCellPStyle.runStyle.fontFamily,
              bold: block.bold ?? origCellPStyle.runStyle.bold,
              color: block.color ?? origCellPStyle.runStyle.color,
            })

            populateParagraphInlineContent(
              doc,
              cellP,
              [{ text: lineText, ...cellRunStyle }],
              commentSpans,
              suggestionSpans,
              {
                templateRPr,
                inheritedStyle: origCellPStyle.runStyle,
                isoTimestamp,
              },
            )
            tc.appendChild(cellP)
          }

          if (findChildrenW(tc, 'p').length === 0) {
            tc.appendChild(createW(doc, 'p'))
          }
          tr.appendChild(tc)
        }
        tbl.appendChild(tr)
      }

      body.appendChild(tbl)
      continue
    }

    const isClonedP = Boolean(origEl && isW(origEl, 'p'))
    const p = isClonedP ? (origEl!.cloneNode(true) as Element) : createW(doc, 'p')
    const origPStyle = isClonedP
      ? parseParagraphPr(findChildW(origEl!, 'pPr'), styles)
      : undefined
    const templateRPr = stripParagraphInlineChildrenKeepPPr(p)

    let pPr = findChildW(p, 'pPr')
    const needsPPr =
      Boolean(pPr) ||
      !isClonedP ||
      block.kind !== 'paragraph' ||
      block.align !== undefined ||
      block.lineHeight !== undefined
    if (needsPPr) {
      if (!pPr) {
        pPr = createW(doc, 'pPr')
        p.insertBefore(pPr, p.firstChild)
      }
      applyParagraphStyleToElement(doc, pPr, block, {
        originalParagraphStyle: origPStyle,
        isClonedParagraph: isClonedP,
        availableStyleIds: styles.availableParagraphStyleIds,
      })
      if (childElements(pPr).length === 0) {
        p.removeChild(pPr)
      }
    }

    const runs = reconcileBlockRuns(block, !isClonedP)
    const fullText = runs.map((r) => r.text).join('')
    const { commentSpans, suggestionSpans } = prepareMarkupsForText(
      fullText,
      blockComments,
      blockSuggestions,
      0,
    )

    populateParagraphInlineContent(doc, p, runs, commentSpans, suggestionSpans, {
      templateRPr,
      inheritedStyle: origPStyle?.runStyle ?? styles.defaultRun,
      isoTimestamp,
    })

    body.appendChild(p)
  }

  if (trailingSectPr) {
    body.appendChild(trailingSectPr)
  } else {
    const sectPr = createW(doc, 'sectPr')
    const pgSz = createW(doc, 'pgSz')
    setWAttr(pgSz, 'w', '11906')
    setWAttr(pgSz, 'h', '16838')
    sectPr.appendChild(pgSz)
    const pgMar = createW(doc, 'pgMar')
    setWAttr(pgMar, 'top', '1440')
    setWAttr(pgMar, 'right', '1800')
    setWAttr(pgMar, 'bottom', '1440')
    setWAttr(pgMar, 'left', '1800')
    sectPr.appendChild(pgMar)
    body.appendChild(sectPr)
  }

  const commentsArchivePath = 'word/comments.xml'
  const commentsExtArchivePath = 'word/commentsExtended.xml'

  if (reviewed && commentRecords.length > 0) {
    const built = buildCommentsXmlDocuments(commentRecords, isoTimestamp)
    archive[commentsArchivePath] = utf8Encode(built.commentsXml)
    setContentTypeOverride(ctDoc, `/${commentsArchivePath}`, CT_COMMENTS)
    upsertSingletonRelationship(
      relsDoc,
      REL_COMMENTS,
      relativeTargetFromPart(mainDocPath, commentsArchivePath),
    )

    if (built.commentsExtendedXml) {
      archive[commentsExtArchivePath] = utf8Encode(built.commentsExtendedXml)
      setContentTypeOverride(ctDoc, `/${commentsExtArchivePath}`, CT_COMMENTS_EXTENDED)
      upsertSingletonRelationship(
        relsDoc,
        REL_COMMENTS_EXTENDED,
        relativeTargetFromPart(mainDocPath, commentsExtArchivePath),
      )
    } else {
      delete archive[commentsExtArchivePath]
      setContentTypeOverride(ctDoc, `/${commentsExtArchivePath}`, null)
      upsertSingletonRelationship(relsDoc, REL_COMMENTS_EXTENDED, null)
    }
  } else {
    delete archive[commentsArchivePath]
    delete archive[commentsExtArchivePath]
    setContentTypeOverride(ctDoc, `/${commentsArchivePath}`, null)
    setContentTypeOverride(ctDoc, `/${commentsExtArchivePath}`, null)
    upsertSingletonRelationship(relsDoc, REL_COMMENTS, null)
    upsertSingletonRelationship(relsDoc, REL_COMMENTS_EXTENDED, null)
  }

  archive[mainDocPath] = utf8Encode(serializeXml(doc))
  archive['[Content_Types].xml'] = utf8Encode(serializeXml(ctDoc))
  archive[docRelsPath] = utf8Encode(serializeXml(relsDoc))

  const zipped = zipSync(archive, { level: 6 })
  return new Blob([toArrayBuffer(zipped)], { type: DOCX_MIME })
}
