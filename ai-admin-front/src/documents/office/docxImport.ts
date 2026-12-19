import type { Block, DocComment, DocContent, Suggestion, TextRun } from '../types'
import { bytesToBase64, utf8Decode } from './binary'
import {
  ALLOWED_IMAGE_EXT_TO_MIME,
  A_NS,
  REL_COMMENTS,
  REL_COMMENTS_EXTENDED,
  REL_IMAGE,
  R_NS,
  SUGGESTION_COMMENT_INITIALS,
  V_NS,
  W14_NS,
  W15_NS,
  WP_NS,
} from './constants'
import {
  resolveZipRelativePath,
  unzipDocxSafely,
  validateOoxmlPackageSecurity,
} from './security'
import {
  parseDocStyles,
  parseParagraphPr,
  parseSpacingLineHeight,
  parseRunPr,
  type ParagraphStyle,
  type ResolvedDocStyles,
  type RunStyle,
} from './styles'
import {
  childElements,
  findChildW,
  findChildrenW,
  findDescendants,
  getAttr,
  getWAttr,
  isEl,
  isLocalEl,
  isW,
  parseXml,
} from './xml'

interface RawCommentMeta {
  id: string
  author: string
  initials: string
  text: string
  paraId?: string
  resolved: boolean
  replies: string[]
  isReply: boolean
}

interface CommentAnchorRange {
  commentId: string
  blockId: string
  start: number
  end: number
}

interface PendingRevisionRecord {
  start: number
  end: number
  deletedText: string
  insertedText: string
  author?: string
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

interface DocRelationships {
  mediaByRId: Map<string, string>
  stylesPath?: string
  commentsPath?: string
  commentsExtendedPath?: string
}

function loadDocumentRelationships(
  archive: Record<string, Uint8Array>,
  mainDocPath: string,
): DocRelationships {
  const mediaByRId = new Map<string, string>()
  let stylesPath: string | undefined = archive['word/styles.xml']
    ? 'word/styles.xml'
    : undefined
  let commentsPath: string | undefined = archive['word/comments.xml']
    ? 'word/comments.xml'
    : undefined
  let commentsExtendedPath: string | undefined = archive['word/commentsExtended.xml']
    ? 'word/commentsExtended.xml'
    : undefined

  const relsPath = getRelsPathForPart(mainDocPath)
  const relsBytes = archive[relsPath]
  if (!relsBytes) {
    return { mediaByRId, stylesPath, commentsPath, commentsExtendedPath }
  }

  const relsDoc = parseXml(utf8Decode(relsBytes, true), relsPath)
  for (const rel of childElements(relsDoc.documentElement)) {
    if (!isLocalEl(rel, 'Relationship')) {
      continue
    }
    const id = rel.getAttribute('Id') || ''
    const type = rel.getAttribute('Type') || ''
    const target = rel.getAttribute('Target') || ''
    if (!id || !target) {
      continue
    }
    const resolved = resolveZipRelativePath(mainDocPath, target)
    if (type === REL_IMAGE || type.endsWith('/image')) {
      const imgBytes = archive[resolved]
      if (!imgBytes) {
        continue
      }
      const dotIdx = resolved.lastIndexOf('.')
      const ext = dotIdx >= 0 ? resolved.slice(dotIdx + 1).toLowerCase() : ''
      const mime = ALLOWED_IMAGE_EXT_TO_MIME[ext]
      if (!mime) {
        throw new Error(`不支持的内嵌图片格式: ${resolved}`)
      }
      mediaByRId.set(id, `data:${mime};base64,${bytesToBase64(imgBytes)}`)
    } else if (type.endsWith('/styles')) {
      stylesPath = resolved
    } else if (type === REL_COMMENTS || type.endsWith('/comments')) {
      commentsPath = resolved
    } else if (type === REL_COMMENTS_EXTENDED || type.endsWith('/commentsExtended')) {
      commentsExtendedPath = resolved
    }
  }

  return { mediaByRId, stylesPath, commentsPath, commentsExtendedPath }
}

function extractPlainTextFromContainer(container: Element): string {
  const parts: string[] = []
  const visit = (node: Element) => {
    for (const child of childElements(node)) {
      if (isW(child, 't') || isW(child, 'delText')) {
        parts.push(child.textContent || '')
      } else if (isW(child, 'tab')) {
        parts.push('\t')
      } else if (isW(child, 'br') || isW(child, 'cr')) {
        parts.push('\n')
      } else if (!isW(child, 'pPr') && !isW(child, 'rPr')) {
        visit(child)
      }
    }
  }
  visit(container)
  return parts.join('')
}

function loadCommentsMetadata(
  archive: Record<string, Uint8Array>,
  commentsPath: string | undefined,
  commentsExtendedPath: string | undefined,
): Map<string, RawCommentMeta> {
  const map = new Map<string, RawCommentMeta>()
  if (!commentsPath || !archive[commentsPath]) {
    return map
  }

  const extStateByParaId = new Map<
    string,
    { done: boolean; parentParaId?: string }
  >()
  if (commentsExtendedPath && archive[commentsExtendedPath]) {
    const extDoc = parseXml(
      utf8Decode(archive[commentsExtendedPath], true),
      commentsExtendedPath,
    )
    const commentExNodes = findDescendants(
      extDoc,
      (el) =>
        isEl(el, W15_NS, 'w15', 'commentEx') || el.localName === 'commentEx',
    )
    for (const ex of commentExNodes) {
      const paraId =
        getAttr(ex, W15_NS, 'w15', 'paraId') || ex.getAttribute('paraId') || ''
      if (!paraId) {
        continue
      }
      const doneRaw = (
        getAttr(ex, W15_NS, 'w15', 'done') ||
        ex.getAttribute('done') ||
        '0'
      ).toLowerCase()
      const parentParaId =
        getAttr(ex, W15_NS, 'w15', 'paraIdParent') ||
        ex.getAttribute('paraIdParent') ||
        undefined
      extStateByParaId.set(paraId, {
        done: doneRaw === '1' || doneRaw === 'true',
        parentParaId,
      })
    }
  }

  const commentsDoc = parseXml(utf8Decode(archive[commentsPath], true), commentsPath)
  const metaByParaId = new Map<string, RawCommentMeta>()
  const orderedMetas: RawCommentMeta[] = []

  for (const el of childElements(commentsDoc.documentElement)) {
    if (!isW(el, 'comment')) {
      continue
    }
    const id = getWAttr(el, 'id')
    if (id === null) {
      continue
    }
    const author = getWAttr(el, 'author') || '审阅人'
    const initials = getWAttr(el, 'initials') || ''
    const paragraphs = findChildrenW(el, 'p')
    const pTexts: string[] = []
    let lastParaId: string | undefined
    for (const p of paragraphs) {
      pTexts.push(extractPlainTextFromContainer(p))
      const pId = getAttr(p, W14_NS, 'w14', 'paraId') || p.getAttribute('paraId')
      if (pId) {
        lastParaId = pId
      }
    }
    const extInfo = lastParaId ? extStateByParaId.get(lastParaId) : undefined
    const meta: RawCommentMeta = {
      id,
      author,
      initials,
      text: pTexts.join('\n').trim(),
      paraId: lastParaId,
      resolved: extInfo?.done ?? false,
      replies: [],
      isReply: false,
    }
    map.set(id, meta)
    orderedMetas.push(meta)
    if (lastParaId) {
      metaByParaId.set(lastParaId, meta)
    }
  }

  for (const meta of orderedMetas) {
    if (!meta.paraId) {
      continue
    }
    const extInfo = extStateByParaId.get(meta.paraId)
    if (extInfo?.parentParaId) {
      const parent = metaByParaId.get(extInfo.parentParaId)
      if (parent && parent !== meta) {
        meta.isReply = true
        if (meta.text) {
          parent.replies.push(meta.text)
        }
      }
    }
  }

  return map
}

function sameRunFormatting(a: TextRun, b: TextRun): boolean {
  return (
    a.bold === b.bold &&
    a.italic === b.italic &&
    a.underline === b.underline &&
    a.fontSize === b.fontSize &&
    a.fontFamily === b.fontFamily &&
    a.color === b.color
  )
}

function toTextRun(text: string, style: RunStyle): TextRun {
  const run: TextRun = { text }
  if (style.bold !== undefined) {
    run.bold = style.bold
  }
  if (style.italic !== undefined) {
    run.italic = style.italic
  }
  if (style.underline !== undefined) {
    run.underline = style.underline
  }
  if (style.fontSize !== undefined) {
    run.fontSize = style.fontSize
  }
  if (style.fontFamily !== undefined) {
    run.fontFamily = style.fontFamily
  }
  if (style.color !== undefined) {
    run.color = style.color
  }
  return run
}

function pushMergedRun(runs: TextRun[], next: TextRun): void {
  if (!next.text) {
    return
  }
  const prev = runs.length > 0 ? runs[runs.length - 1] : undefined
  if (prev && sameRunFormatting(prev, next)) {
    prev.text += next.text
  } else {
    runs.push({ ...next })
  }
}

interface TextSegmentAccumulator {
  kind: 'text'
  runs: TextRun[]
  length: number
  revisions: PendingRevisionRecord[]
  localCommentStarts: Array<{ commentId: string; offset: number }>
  localCommentEnds: Array<{ commentId: string; offset: number }>
  localCommentRefs: Array<{ commentId: string; offset: number }>
}

interface ImageSegmentItem {
  kind: 'image'
  image: string
  alt: string
  localCommentIds: string[]
}

interface PageBreakSegmentItem {
  kind: 'pageBreak'
}

type ParagraphSegment = TextSegmentAccumulator | ImageSegmentItem | PageBreakSegmentItem

function createEmptyTextSegment(): TextSegmentAccumulator {
  return {
    kind: 'text',
    runs: [],
    length: 0,
    revisions: [],
    localCommentStarts: [],
    localCommentEnds: [],
    localCommentRefs: [],
  }
}

function isTextSegmentMeaningful(seg: TextSegmentAccumulator): boolean {
  return (
    seg.length > 0 ||
    seg.revisions.length > 0 ||
    seg.localCommentStarts.length > 0 ||
    seg.localCommentEnds.length > 0 ||
    seg.localCommentRefs.length > 0
  )
}

function extractDrawingImage(
  drawingOrPict: Element,
  mediaByRId: ReadonlyMap<string, string>,
): { image: string; alt: string } | null {
  const blips = findDescendants(drawingOrPict, (el) => isEl(el, A_NS, 'a', 'blip'))
  for (const blip of blips) {
    const rId = getAttr(blip, R_NS, 'r', 'embed')
    if (rId && mediaByRId.has(rId)) {
      const docPrs = findDescendants(drawingOrPict, (el) =>
        isEl(el, WP_NS, 'wp', 'docPr'),
      )
      const docPr = docPrs[0]
      const alt = docPr
        ? docPr.getAttribute('descr') || docPr.getAttribute('title') || ''
        : ''
      return { image: mediaByRId.get(rId)!, alt }
    }
  }
  const vImages = findDescendants(drawingOrPict, (el) =>
    isEl(el, V_NS, 'v', 'imagedata'),
  )
  for (const vImg of vImages) {
    const rId = getAttr(vImg, R_NS, 'r', 'id')
    if (rId && mediaByRId.has(rId)) {
      const alt = vImg.getAttribute('title') || ''
      return { image: mediaByRId.get(rId)!, alt }
    }
  }
  return null
}

function hasMidSectionPageBreak(pPr: Element | undefined): boolean {
  if (!pPr) {
    return false
  }
  const sectPr = findChildW(pPr, 'sectPr')
  if (!sectPr) {
    return false
  }
  const typeEl = findChildW(sectPr, 'type')
  const val = typeEl ? (getWAttr(typeEl, 'val') || '').toLowerCase() : 'nextpage'
  return val === '' || val === 'nextpage' || val === 'evenpage' || val === 'oddpage'
}

function walkParagraphSegments(
  p: Element,
  pStyle: ParagraphStyle,
  styles: ResolvedDocStyles,
  mediaByRId: ReadonlyMap<string, string>,
): ParagraphSegment[] {
  const segments: ParagraphSegment[] = []
  let current = createEmptyTextSegment()

  const flushCurrentIfNeeded = () => {
    if (isTextSegmentMeaningful(current)) {
      segments.push(current)
      current = createEmptyTextSegment()
    }
  }

  const appendPlainRunChunk = (text: string, runStyle: RunStyle) => {
    if (!text) {
      return
    }
    pushMergedRun(current.runs, toTextRun(text, runStyle))
    current.length += text.length
  }

  const extractRevisionPayload = (
    revEl: Element,
    isDel: boolean,
  ): { text: string; firstRunStyle: RunStyle } => {
    const chunks: string[] = []
    let firstStyle: RunStyle | undefined

    const visitRev = (container: Element) => {
      for (const child of childElements(container)) {
        if (isW(child, 'r')) {
          const rStyle = parseRunPr(
            findChildW(child, 'rPr'),
            pStyle.runStyle,
            styles,
          )
          if (!firstStyle) {
            firstStyle = rStyle
          }
          for (const rChild of childElements(child)) {
            if (isDel ? isW(rChild, 'delText') || isW(rChild, 't') : isW(rChild, 't')) {
              chunks.push(rChild.textContent || '')
            } else if (isW(rChild, 'tab')) {
              chunks.push('\t')
            } else if (isW(rChild, 'br') || isW(rChild, 'cr')) {
              chunks.push('\n')
            } else if (isW(rChild, 'commentReference')) {
              const cid = getWAttr(rChild, 'id')
              if (cid !== null) {
                current.localCommentRefs.push({
                  commentId: cid,
                  offset: current.length + (isDel ? chunks.join('').length : 0),
                })
              }
            }
          }
        } else if (isW(child, 'commentRangeStart')) {
          const cid = getWAttr(child, 'id')
          if (cid !== null) {
            current.localCommentStarts.push({
              commentId: cid,
              offset: current.length + (isDel ? chunks.join('').length : 0),
            })
          }
        } else if (isW(child, 'commentRangeEnd')) {
          const cid = getWAttr(child, 'id')
          if (cid !== null) {
            current.localCommentEnds.push({
              commentId: cid,
              offset: current.length + (isDel ? chunks.join('').length : 0),
            })
          }
        } else if (!isW(child, 'rPr') && !isW(child, 'pPr')) {
          visitRev(child)
        }
      }
    }

    visitRev(revEl)
    return {
      text: chunks.join(''),
      firstRunStyle: firstStyle ?? pStyle.runStyle,
    }
  }

  const visitInlineContainer = (container: Element) => {
    for (const child of childElements(container)) {
      if (isW(child, 'pPr')) {
        continue
      }
      if (isW(child, 'commentRangeStart')) {
        const cid = getWAttr(child, 'id')
        if (cid !== null) {
          current.localCommentStarts.push({ commentId: cid, offset: current.length })
        }
        continue
      }
      if (isW(child, 'commentRangeEnd')) {
        const cid = getWAttr(child, 'id')
        if (cid !== null) {
          current.localCommentEnds.push({ commentId: cid, offset: current.length })
        }
        continue
      }
      if (isW(child, 'del')) {
        const author = getWAttr(child, 'author') || undefined
        const startOffset = current.length
        const payload = extractRevisionPayload(child, true)
        if (payload.text.length > 0) {
          appendPlainRunChunk(payload.text, payload.firstRunStyle)
          const endOffset = current.length
          const prev =
            current.revisions.length > 0
              ? current.revisions[current.revisions.length - 1]
              : undefined
          if (
            prev &&
            prev.start === startOffset &&
            prev.end === startOffset &&
            prev.deletedText === '' &&
            prev.insertedText.length > 0
          ) {
            prev.end = endOffset
            prev.deletedText = payload.text
            if (!prev.author && author) {
              prev.author = author
            }
          } else {
            current.revisions.push({
              start: startOffset,
              end: endOffset,
              deletedText: payload.text,
              insertedText: '',
              author,
            })
          }
        }
        continue
      }
      if (isW(child, 'ins')) {
        const author = getWAttr(child, 'author') || undefined
        const pos = current.length
        const payload = extractRevisionPayload(child, false)
        if (payload.text.length > 0) {
          const prev =
            current.revisions.length > 0
              ? current.revisions[current.revisions.length - 1]
              : undefined
          if (
            prev &&
            prev.end === pos &&
            prev.insertedText === '' &&
            prev.deletedText.length > 0
          ) {
            prev.insertedText = payload.text
            if (!prev.author && author) {
              prev.author = author
            }
          } else {
            current.revisions.push({
              start: pos,
              end: pos,
              deletedText: '',
              insertedText: payload.text,
              author,
            })
          }
        }
        continue
      }
      if (isW(child, 'r')) {
        const runStyle = parseRunPr(findChildW(child, 'rPr'), pStyle.runStyle, styles)
        for (const rChild of childElements(child)) {
          if (isW(rChild, 't')) {
            appendPlainRunChunk(rChild.textContent || '', runStyle)
          } else if (isW(rChild, 'tab')) {
            appendPlainRunChunk('\t', runStyle)
          } else if (isW(rChild, 'cr')) {
            appendPlainRunChunk('\n', runStyle)
          } else if (isW(rChild, 'br')) {
            const brType = (getWAttr(rChild, 'type') || '').toLowerCase()
            if (brType === 'page') {
              flushCurrentIfNeeded()
              segments.push({ kind: 'pageBreak' })
            } else {
              appendPlainRunChunk('\n', runStyle)
            }
          } else if (isW(rChild, 'drawing') || isW(rChild, 'pict')) {
            const img = extractDrawingImage(rChild, mediaByRId)
            if (img) {
              const openLocalComments = current.localCommentStarts
                .filter(
                  (s) =>
                    !current.localCommentEnds.some((e) => e.commentId === s.commentId),
                )
                .map((s) => s.commentId)
              flushCurrentIfNeeded()
              segments.push({
                kind: 'image',
                image: img.image,
                alt: img.alt,
                localCommentIds: openLocalComments,
              })
            }
          } else if (isW(rChild, 'commentReference')) {
            const cid = getWAttr(rChild, 'id')
            if (cid !== null) {
              current.localCommentRefs.push({ commentId: cid, offset: current.length })
            }
          }
        }
        continue
      }
      if (
        isW(child, 'hyperlink') ||
        isW(child, 'smartTag') ||
        isW(child, 'fldSimple') ||
        isW(child, 'customXml')
      ) {
        visitInlineContainer(child)
        continue
      }
      if (isW(child, 'sdt')) {
        const sdtContent = findChildW(child, 'sdtContent')
        if (sdtContent) {
          visitInlineContainer(sdtContent)
        }
      }
    }
  }

  visitInlineContainer(p)
  if (isTextSegmentMeaningful(current) || segments.length === 0) {
    segments.push(current)
  }
  return segments
}

function summarizeBlockFormattingFromRuns(
  runs: TextRun[],
  fallback: RunStyle,
): RunStyle {
  const nonEmpty = runs.filter((r) => r.text.length > 0)
  if (nonEmpty.length === 0) {
    return { ...fallback }
  }
  const commonProp = <K extends keyof TextRun>(key: K): TextRun[K] | undefined => {
    const firstVal = nonEmpty[0][key]
    if (firstVal === undefined) {
      return undefined
    }
    return nonEmpty.every((r) => r[key] === firstVal) ? firstVal : undefined
  }

  const allBoldTrue = nonEmpty.every((r) => r.bold === true)
  const allBoldFalse = nonEmpty.every((r) => r.bold === false)
  const allItalicTrue = nonEmpty.every((r) => r.italic === true)
  const allItalicFalse = nonEmpty.every((r) => r.italic === false)
  const allUnderlineTrue = nonEmpty.every((r) => r.underline === true)
  const allUnderlineFalse = nonEmpty.every((r) => r.underline === false)

  return {
    bold: allBoldTrue ? true : allBoldFalse ? false : fallback.bold,
    italic: allItalicTrue ? true : allItalicFalse ? false : fallback.italic,
    underline: allUnderlineTrue ? true : allUnderlineFalse ? false : fallback.underline,
    fontSize: commonProp('fontSize') ?? fallback.fontSize,
    fontFamily: commonProp('fontFamily') ?? fallback.fontFamily,
    color: commonProp('color') ?? fallback.color,
  }
}

function parseSuggestionBasisMeta(
  meta: RawCommentMeta,
): { title?: string; reason: string; level?: Suggestion['level']; source?: string } {
  let level: Suggestion['level']
  const parts = meta.initials.split(':')
  if (parts[1] === 'high' || parts[1] === 'medium' || parts[1] === 'info') {
    level = parts[1]
  }
  let title: string | undefined
  let reason = meta.text
  const bracketMatch = /^【([^】]+)】([\s\S]*)$/.exec(meta.text)
  if (bracketMatch) {
    title = bracketMatch[1].trim() || undefined
    reason = bracketMatch[2].trim()
  }
  return {
    title,
    reason,
    level,
    source: meta.author || undefined,
  }
}

export interface OriginalReview {
  kind: 'revision' | 'comment'
  author: string
  text: string
  paragraph: string
}

// The Apache core provides no review pane. Read the validated original package separately
// so existing Word changes never become editable workspace proposals.
export function originalReviews(archive: Record<string, Uint8Array>, mainDocPath: string): OriginalReview[] {
  const xml = utf8Decode(archive[mainDocPath], true)
  const rels = loadDocumentRelationships(archive, mainDocPath)
  const comments = loadCommentsMetadata(archive, rels.commentsPath, rels.commentsExtendedPath)
  const labels = new Map([
    ['ins', '插入'], ['del', '删除'], ['moveFrom', '移出'], ['moveTo', '移入'],
    ['rPrChange', '文字格式变更'], ['pPrChange', '段落格式变更'], ['tblPrChange', '表格格式变更'],
  ])
  if (!comments.size && !/<(?:[^<>\s:]+:)?(?:ins|del|moveFrom|moveTo|rPrChange|pPrChange|tblPrChange)\b/.test(xml)) return []
  const records: OriginalReview[] = []
  const cache = new WeakMap<Element, string>()
  const paragraphOf = (el: Element): string => {
    let p = el.parentElement
    while (p && !isW(p, 'p')) p = p.parentElement
    if (!p) return ''
    if (!cache.has(p)) {
      const parts: string[] = []
      const visit = (parent: Element) => {
        for (const child of childElements(parent)) {
          if (isW(child, 't')) parts.push(child.textContent || '')
          else if (isW(child, 'tab')) parts.push('\t')
          else if (!isW(child, 'del') && !isW(child, 'moveFrom') && !isW(child, 'p')) visit(child)
        }
      }
      visit(p)
      cache.set(p, parts.join(''))
    }
    return cache.get(p)!
  }
  function addComment(id: string, paragraph: string) {
    const comment = comments.get(id)
    if (!comment || comment.isReply) return
    records.push({
      kind: 'comment', author: comment.author, paragraph,
      text: [comment.resolved ? '已解决' : '', comment.text, ...comment.replies].filter(Boolean).join(' · '),
    })
    comments.delete(id)
  }
  const doc = parseXml(xml, mainDocPath)
  for (const el of findDescendants(doc, e => labels.has(e.localName) || e.localName === 'commentRangeStart' || e.localName === 'commentReference')) {
    if (!isW(el, el.localName)) continue
    const label = labels.get(el.localName)
    if (label) {
      const text = extractPlainTextFromContainer(el)
      records.push({
        kind: 'revision', author: getWAttr(el, 'author') || 'Word',
        text: text ? label + ' · ' + text : label, paragraph: paragraphOf(el),
      })
    } else addComment(getWAttr(el, 'id') || '', paragraphOf(el))
  }
  for (const id of comments.keys()) addComment(id, '')
  return records
}

export function importDocxBytes(bytes: Uint8Array): DocContent {
  const archive = unzipDocxSafely(bytes)
  const { mainDocPath } = validateOoxmlPackageSecurity(archive)
  const originalDocx = bytesToBase64(bytes)

  const rels = loadDocumentRelationships(archive, mainDocPath)
  const stylesXml =
    rels.stylesPath && archive[rels.stylesPath]
      ? utf8Decode(archive[rels.stylesPath], true)
      : undefined
  const styles = parseDocStyles(stylesXml)
  const commentsMeta = loadCommentsMetadata(
    archive,
    rels.commentsPath,
    rels.commentsExtendedPath,
  )

  const mainDoc = parseXml(utf8Decode(archive[mainDocPath], true), mainDocPath)
  if (!isW(mainDoc.documentElement, 'document')) {
    throw new Error('无效的 DOCX：根节点不是 w:document')
  }
  const body = findChildW(mainDoc.documentElement, 'body')
  if (!body) {
    throw new Error('无效的 DOCX：缺少 w:body')
  }

  const blocks: Block[] = []
  const blockMap = new Map<string, Block>()
  const openComments = new Map<string, { blockId: string; start: number }>()
  const anchoredComments = new Map<string, CommentAnchorRange>()
  const rawRevisions: Array<{ blockId: string; rev: PendingRevisionRecord }> = []

  let blockSeq = 1
  const nextBlockId = () => `b-${blockSeq++}`

  const recordTextSegmentAnchors = (
    blockId: string,
    baseOffset: number,
    seg: TextSegmentAccumulator,
  ) => {
    for (const s of seg.localCommentStarts) {
      openComments.set(s.commentId, {
        blockId,
        start: baseOffset + s.offset,
      })
    }
    for (const e of seg.localCommentEnds) {
      const opened = openComments.get(e.commentId)
      if (opened) {
        openComments.delete(e.commentId)
        if (opened.blockId === blockId) {
          anchoredComments.set(e.commentId, {
            commentId: e.commentId,
            blockId,
            start: opened.start,
            end: Math.max(opened.start, baseOffset + e.offset),
          })
        } else {
          const startBlock = blockMap.get(opened.blockId)
          const endPos = startBlock ? startBlock.text.length : opened.start
          anchoredComments.set(e.commentId, {
            commentId: e.commentId,
            blockId: opened.blockId,
            start: opened.start,
            end: Math.max(opened.start, endPos),
          })
        }
      } else if (!anchoredComments.has(e.commentId)) {
        const pos = baseOffset + e.offset
        anchoredComments.set(e.commentId, {
          commentId: e.commentId,
          blockId,
          start: pos,
          end: pos,
        })
      }
    }
    for (const ref of seg.localCommentRefs) {
      if (!openComments.has(ref.commentId) && !anchoredComments.has(ref.commentId)) {
        const pos = baseOffset + ref.offset
        anchoredComments.set(ref.commentId, {
          commentId: ref.commentId,
          blockId,
          start: pos,
          end: pos,
        })
      }
    }
    for (const rev of seg.revisions) {
      rawRevisions.push({
        blockId,
        rev: {
          start: baseOffset + rev.start,
          end: baseOffset + rev.end,
          deletedText: rev.deletedText,
          insertedText: rev.insertedText,
          author: rev.author,
        },
      })
    }
  }

  const pushBlock = (b: Block) => {
    blocks.push(b)
    blockMap.set(b.id, b)
  }

  const processParagraphElement = (p: Element, sourceIndex?: number) => {
    const pPr = findChildW(p, 'pPr')
    const pStyle = parseParagraphPr(pPr, styles)
    const segments = walkParagraphSegments(p, pStyle, styles, rels.mediaByRId)
    const hasSectBreakAfter = hasMidSectionPageBreak(pPr)

    const isEmptySingleText =
      segments.length === 1 &&
      segments[0].kind === 'text' &&
      !isTextSegmentMeaningful(segments[0])

    if (pStyle.pageBreakBefore) {
      if (isEmptySingleText) {
        pushBlock({
          id: nextBlockId(),
          kind: 'pageBreak',
          text: '',
          ...(sourceIndex !== undefined ? { sourceIndex } : {}),
        })
        return
      }
      pushBlock({ id: nextBlockId(), kind: 'pageBreak', text: '' })
    }

    let sourceAssigned = false
    const claimSourceIndex = (): number | undefined => {
      if (sourceIndex !== undefined && !sourceAssigned) {
        sourceAssigned = true
        return sourceIndex
      }
      return undefined
    }

    for (const seg of segments) {
      if (seg.kind === 'pageBreak') {
        const claimed = segments.length === 1 ? claimSourceIndex() : undefined
        pushBlock({
          id: nextBlockId(),
          kind: 'pageBreak',
          text: '',
          ...(claimed !== undefined ? { sourceIndex: claimed } : {}),
        })
        continue
      }

      if (seg.kind === 'image') {
        const claimed = segments.length === 1 ? claimSourceIndex() : undefined
        const id = nextBlockId()
        pushBlock({
          id,
          kind: 'image',
          text: seg.alt,
          image: seg.image,
          ...(pStyle.align ? { align: pStyle.align } : {}),
          ...(claimed !== undefined ? { sourceIndex: claimed } : {}),
        })
        for (const cid of seg.localCommentIds) {
          if (!anchoredComments.has(cid)) {
            anchoredComments.set(cid, {
              commentId: cid,
              blockId: id,
              start: 0,
              end: seg.alt.length,
            })
            openComments.delete(cid)
          }
        }
        continue
      }

      const id = nextBlockId()
      const text = seg.runs.map((r) => r.text).join('')
      const summary = summarizeBlockFormattingFromRuns(seg.runs, pStyle.runStyle)
      const lineHeight = (pPr && parseSpacingLineHeight(findChildW(pPr, 'spacing'),summary.fontSize)) ?? pStyle.lineHeight
      const claimed = claimSourceIndex()
      const block: Block = {
        id,
        kind: pStyle.kind,
        text,
        ...(pStyle.align ? { align: pStyle.align } : {}),
        ...(lineHeight !== undefined ? { lineHeight } : {}),
        ...(summary.fontSize !== undefined ? { fontSize: summary.fontSize } : {}),
        ...(summary.fontFamily ? { fontFamily: summary.fontFamily } : {}),
        ...(summary.bold !== undefined ? { bold: summary.bold } : {}),
        ...(summary.italic !== undefined ? { italic: summary.italic } : {}),
        ...(summary.underline !== undefined ? { underline: summary.underline } : {}),
        ...(summary.color ? { color: summary.color } : {}),
        runs: seg.runs.length > 0 ? seg.runs : [{ text: '' }],
        ...(claimed !== undefined ? { sourceIndex: claimed } : {}),
      }
      pushBlock(block)
      recordTextSegmentAnchors(id, 0, seg)
    }

    if (hasSectBreakAfter) {
      pushBlock({ id: nextBlockId(), kind: 'pageBreak', text: '' })
    }
  }

  const processTableElement = (tbl: Element, sourceIndex?: number) => {
    const id = nextBlockId()
    const rows = findChildrenW(tbl, 'tr')
    const rawCells: string[][] = []
    const cellSegments: Array<
      Array<Array<{ seg: TextSegmentAccumulator; lineOffsetInCell: number }>>
    > = []
    let dominantRunStyle: RunStyle | undefined

    for (const tr of rows) {
      const tcs = findChildrenW(tr, 'tc')
      const rowTexts: string[] = []
      const rowSegs: Array<
        Array<{ seg: TextSegmentAccumulator; lineOffsetInCell: number }>
      > = []

      for (const tc of tcs) {
        const ps = findChildrenW(tc, 'p')
        const cellLines: string[] = []
        const tcSegList: Array<{
          seg: TextSegmentAccumulator
          lineOffsetInCell: number
        }> = []
        let runningLen = 0

        for (let pIdx = 0; pIdx < ps.length; pIdx += 1) {
          if (pIdx > 0) {
            runningLen += 1
          }
          const p = ps[pIdx]
          const pStyle = parseParagraphPr(findChildW(p, 'pPr'), styles)
          const segs = walkParagraphSegments(p, pStyle, styles, rels.mediaByRId)
          const textSegs = segs.filter(
            (s): s is TextSegmentAccumulator => s.kind === 'text',
          )
          let pText = ''
          for (const ts of textSegs) {
            const t = ts.runs.map((r) => r.text).join('')
            if (!dominantRunStyle && ts.runs.length > 0) {
              dominantRunStyle = summarizeBlockFormattingFromRuns(
                ts.runs,
                pStyle.runStyle,
              )
            }
            tcSegList.push({ seg: ts, lineOffsetInCell: runningLen + pText.length })
            pText += t
          }
          cellLines.push(pText)
          runningLen += pText.length
        }

        rowTexts.push(cellLines.join('\n'))
        rowSegs.push(tcSegList)
      }

      rawCells.push(rowTexts)
      cellSegments.push(rowSegs)
    }

    const colCount = Math.max(1, ...rawCells.map((r) => r.length))
    const cells = rawCells.map((r) => {
      const copy = [...r]
      while (copy.length < colCount) {
        copy.push('')
      }
      return copy
    })

    const tableText = cells.map((r) => r.join('\t')).join('\n')
    const tableBlock: Block = {
      id,
      kind: 'table',
      text: tableText,
      cells,
      ...(dominantRunStyle?.fontSize !== undefined
        ? { fontSize: dominantRunStyle.fontSize }
        : {}),
      ...(dominantRunStyle?.fontFamily
        ? { fontFamily: dominantRunStyle.fontFamily }
        : {}),
      ...(sourceIndex !== undefined ? { sourceIndex } : {}),
    }
    pushBlock(tableBlock)

    let tableRunningOffset = 0
    for (let r = 0; r < cells.length; r += 1) {
      if (r > 0) {
        tableRunningOffset += 1
      }
      for (let c = 0; c < cells[r].length; c += 1) {
        if (c > 0) {
          tableRunningOffset += 1
        }
        const tcSegs = cellSegments[r]?.[c] ?? []
        for (const item of tcSegs) {
          recordTextSegmentAnchors(
            id,
            tableRunningOffset + item.lineOffsetInCell,
            item.seg,
          )
        }
        tableRunningOffset += cells[r][c].length
      }
    }
  }

  let bodyElementIndex = 0
  for (const child of childElements(body)) {
    if (isW(child, 'sectPr')) {
      continue
    }
    const currentIndex = bodyElementIndex
    bodyElementIndex += 1

    if (isW(child, 'p')) {
      processParagraphElement(child, currentIndex)
    } else if (isW(child, 'tbl')) {
      processTableElement(child, currentIndex)
    } else if (isW(child, 'sdt')) {
      const sdtContent = findChildW(child, 'sdtContent')
      if (sdtContent) {
        for (const inner of childElements(sdtContent)) {
          if (isW(inner, 'p')) {
            processParagraphElement(inner)
          } else if (isW(inner, 'tbl')) {
            processTableElement(inner)
          }
        }
      }
    }
  }

  for (const [cid, opened] of openComments.entries()) {
    const startBlock = blockMap.get(opened.blockId)
    const end = startBlock ? startBlock.text.length : opened.start
    anchoredComments.set(cid, {
      commentId: cid,
      blockId: opened.blockId,
      start: opened.start,
      end: Math.max(opened.start, end),
    })
  }

  const consumedBasisCommentIds = new Set<string>()
  const suggestions: Suggestion[] = []
  let sugSeq = 1

  for (const { blockId, rev } of rawRevisions) {
    const blk = blockMap.get(blockId)
    const quote = blk ? blk.text.slice(rev.start, rev.end) : rev.deletedText
    let matchedBasis: RawCommentMeta | undefined

    for (const [cid, anchor] of anchoredComments.entries()) {
      if (consumedBasisCommentIds.has(cid)) {
        continue
      }
      const meta = commentsMeta.get(cid)
      if (
        meta &&
        !meta.isReply &&
        meta.initials.startsWith(SUGGESTION_COMMENT_INITIALS) &&
        anchor.blockId === blockId &&
        anchor.start === rev.start &&
        anchor.end === rev.end
      ) {
        matchedBasis = meta
        consumedBasisCommentIds.add(cid)
        break
      }
    }

    const parsedBasis = matchedBasis ? parseSuggestionBasisMeta(matchedBasis) : undefined
    suggestions.push({
      id: `s-${sugSeq++}`,
      blockId,
      start: rev.start,
      end: rev.end,
      quote,
      replacement: rev.insertedText,
      reason: parsedBasis?.reason ?? '',
      ...(parsedBasis?.source || rev.author
        ? { source: parsedBasis?.source || rev.author }
        : {}),
      ...(parsedBasis?.title ? { title: parsedBasis.title } : {}),
      ...(parsedBasis?.level ? { level: parsedBasis.level } : {}),
      status: 'pending',
    })
  }

  const comments: DocComment[] = []
  const fallbackBlockId = blocks[0]?.id ?? 'b-1'

  for (const [cid, meta] of commentsMeta.entries()) {
    if (meta.isReply || consumedBasisCommentIds.has(cid)) {
      continue
    }
    if (meta.initials.startsWith(SUGGESTION_COMMENT_INITIALS)) {
      continue
    }
    const anchor = anchoredComments.get(cid)
    const blockId = anchor?.blockId ?? fallbackBlockId
    const blk = blockMap.get(blockId)
    const maxLen = blk ? blk.text.length : 0
    const start = anchor ? Math.max(0, Math.min(anchor.start, maxLen)) : 0
    const end = anchor ? Math.max(start, Math.min(anchor.end, maxLen)) : 0
    const quote = blk ? blk.text.slice(start, end) : ''

    comments.push({
      id: `c-${cid}`,
      blockId,
      start,
      end,
      quote,
      author: meta.author,
      text: meta.text,
      resolved: meta.resolved,
      replies: [...meta.replies],
    })
  }

  return {
    blocks,
    comments,
    suggestions,
    originalDocx,
  }
}
