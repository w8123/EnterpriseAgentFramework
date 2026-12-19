import { normalizeWhitespace } from './text'

export const IGNORED_TAGS = new Set([
  'SCRIPT',
  'STYLE',
  'NOSCRIPT',
  'TEMPLATE',
  'SVG',
  'PATH',
  'CANVAS',
  'IFRAME',
  'OBJECT',
  'EMBED',
  'HEAD',
  'META',
  'LINK',
  'AUDIO',
  'VIDEO',
])

export const FORM_CONTROL_TAGS = new Set(['INPUT', 'SELECT', 'TEXTAREA'])

const HIDDEN_CLASSES = [
  'is-hidden',
  'hidden',
  'd-none',
  'ant-hidden',
  'layui-hide',
  'ant-tabs-tabpane-hidden',
  'ant-modal-mask-hidden',
  'v-leave-active',
]

export const PURE_SYMBOL_ACTION_RE = /^[×✕✖✗✘…·•+|\-/\\<>«»]+$/

export interface ScanBudget {
  remaining: number
  truncated: boolean
}

export function consumeBudget(budget: ScanBudget, count = 1): boolean {
  if (budget.remaining <= 0) {
    budget.truncated = true
    return false
  }
  budget.remaining -= count
  if (budget.remaining < 0) {
    budget.remaining = 0
    budget.truncated = true
    return false
  }
  return true
}

export function directChildren(parent: Element, predicate?: (child: Element) => boolean): Element[] {
  const out: Element[] = []
  const list = parent.children
  for (let i = 0; i < list.length; i += 1) {
    const child = list[i]
    if (!predicate || predicate(child)) {
      out.push(child)
    }
  }
  return out
}

export function hasDirectChild(parent: Element, predicate: (child: Element) => boolean): boolean {
  const list = parent.children
  for (let i = 0; i < list.length; i += 1) {
    if (predicate(list[i])) return true
  }
  return false
}

export function safeExclude(el: Element, exclude: (el: Element) => boolean): boolean {
  try {
    return Boolean(exclude(el))
  } catch {
    return true
  }
}

export function hasPrivateMarker(el: Element): boolean {
  if (el.hasAttribute('data-reachai-private') && el.getAttribute('data-reachai-private') !== 'false') {
    return true
  }
  if (el.hasAttribute('data-private') && el.getAttribute('data-private') !== 'false') {
    return true
  }
  if (el.hasAttribute('data-sensitive') && el.getAttribute('data-sensitive') !== 'false') {
    return true
  }
  return false
}

export function detectRealLayout(doc: Document): boolean {
  try {
    return typeof doc.body?.getBoundingClientRect === 'function' && doc.body.getBoundingClientRect().width > 0
  } catch {
    return false
  }
}

export function isCustomControlInternalInput(el: Element, win: Window, hasRealLayout: boolean): boolean {
  if (el.tagName !== 'INPUT' && el.tagName !== 'SELECT') return false
  const cls = typeof el.className === 'string' ? el.className : ''
  if (
    /(el-checkbox__original|el-radio__original|el-switch__input|ant-checkbox-input|ant-radio-input|ant-select-selection-search-input)/.test(
      cls,
    )
  ) {
    return true
  }
  const next = el.nextElementSibling
  if (
    next &&
    (next.classList.contains('layui-form-select') ||
      next.classList.contains('layui-form-checkbox') ||
      next.classList.contains('layui-form-radio') ||
      next.classList.contains('layui-form-switch')) &&
    isElementSelfVisible(next, win, hasRealLayout, false)
  ) {
    return true
  }
  const parent = el.parentElement
  if (
    parent &&
    (parent.classList.contains('el-checkbox__input') ||
      parent.classList.contains('el-radio__input') ||
      parent.classList.contains('el-switch') ||
      parent.classList.contains('ant-checkbox') ||
      parent.classList.contains('ant-radio'))
  ) {
    return true
  }
  return false
}

function isInactiveTabPane(el: Element): boolean {
  if (el.classList.contains('layui-tab-item') && !el.classList.contains('layui-show')) {
    const parent = el.parentElement
    if (!parent || hasDirectChild(parent, (c) => c.classList.contains('layui-tab-item') && c.classList.contains('layui-show'))) {
      return true
    }
  }
  if (el.classList.contains('ant-tabs-tabpane') && !el.classList.contains('ant-tabs-tabpane-active')) {
    if (el.classList.contains('ant-tabs-tabpane-hidden')) return true
    const parent = el.parentElement
    if (parent && hasDirectChild(parent, (c) => c.classList.contains('ant-tabs-tabpane-active'))) {
      return true
    }
  }
  if (el.classList.contains('el-tab-pane')) {
    if (el.getAttribute('aria-hidden') === 'true') return true
    const parent = el.parentElement
    if (
      parent &&
      !el.classList.contains('is-active') &&
      hasDirectChild(parent, (c) => c.classList.contains('el-tab-pane') && c.classList.contains('is-active'))
    ) {
      return true
    }
  }
  if (el.getAttribute('role') === 'tabpanel') {
    if (el.hasAttribute('hidden') || el.getAttribute('aria-hidden') === 'true') return true
  }
  return false
}

export function isElementSelfVisible(
  el: Element,
  win: Window,
  hasRealLayout: boolean,
  allowHiddenControlInput = false,
): boolean {
  if (IGNORED_TAGS.has(el.tagName)) return false
  const htmlEl = el as HTMLElement
  if (htmlEl.hidden === true || el.hasAttribute('hidden')) return false
  if (el.getAttribute('aria-hidden') === 'true') return false
  if (el.hasAttribute('inert')) return false
  if (el.tagName === 'DIALOG' && !el.hasAttribute('open')) return false
  if (el.tagName === 'INPUT' && (el.getAttribute('type') || '').toLowerCase() === 'hidden') return false

  for (const hiddenClass of HIDDEN_CLASSES) {
    if (el.classList.contains(hiddenClass)) return false
  }
  if (isInactiveTabPane(el)) return false

  if (el.classList.contains('ant-drawer-content-wrapper')) {
    const inlineTransform = htmlEl.style?.transform || ''
    if (/translate[XY]\(\s*-?100%/.test(inlineTransform)) return false
  }

  const bypassVisualHide = allowHiddenControlInput && isCustomControlInternalInput(el, win, hasRealLayout)

  const inlineStyle = htmlEl.style
  if (inlineStyle) {
    if (inlineStyle.display === 'none' && !bypassVisualHide) return false
    if (inlineStyle.visibility === 'hidden' || inlineStyle.visibility === 'collapse') return false
    if (inlineStyle.opacity === '0' && !bypassVisualHide) return false
  }

  try {
    const computed = win.getComputedStyle(el)
    if (computed) {
      if (computed.display === 'none' && !bypassVisualHide) return false
      if (computed.visibility === 'hidden' || computed.visibility === 'collapse') return false
      if (computed.opacity === '0' && !bypassVisualHide) return false
      if (hasRealLayout && !bypassVisualHide && computed.display !== 'contents') {
        const rect = el.getBoundingClientRect()
        if (rect.width === 0 && rect.height === 0) return false
      }
    }
  } catch {
    // Ignore getComputedStyle errors on detached/foreign nodes
  }

  return true
}

function parentElementOrHost(node: Element): Element | null {
  if (node.parentElement) return node.parentElement
  const root = node.getRootNode?.()
  if (root && 'host' in root && (root as ShadowRoot).host instanceof Element) {
    return (root as ShadowRoot).host
  }
  return null
}

export function isVisibleInScope(
  el: Element,
  stopAt: Element | null,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
  allowHiddenControlInput = false,
): boolean {
  let current: Element | null = el
  let isTarget = true
  while (current && current !== win.document.documentElement) {
    if (hasPrivateMarker(current) || safeExclude(current, exclude)) return false
    if (!isElementSelfVisible(current, win, hasRealLayout, isTarget && allowHiddenControlInput)) {
      return false
    }
    const parent = parentElementOrHost(current)
    if (parent && parent.tagName === 'DETAILS' && !parent.hasAttribute('open') && current.tagName !== 'SUMMARY') {
      return false
    }
    if (stopAt && current === stopAt) break
    current = parent
    isTarget = false
  }
  return true
}

export function isEventExcludedOrInvisible(
  target: EventTarget | null,
  event: Event,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): Element | null {
  const path = typeof event.composedPath === 'function' ? event.composedPath() : []
  for (const item of path) {
    if (item instanceof Element) {
      if (hasPrivateMarker(item) || safeExclude(item, exclude)) return null
    }
  }
  const el = target instanceof Element ? target : null
  if (!el) return null
  if (!isVisibleInScope(el, null, exclude, win, hasRealLayout, true)) return null
  return el
}

export function extractSafeText(
  root: Element,
  budget: ScanBudget,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
  options?: {
    maxChars?: number
    maxDepth?: number
    skipElement?: (el: Element) => boolean
  },
): string {
  const maxChars = options?.maxChars ?? 320
  const maxDepth = options?.maxDepth ?? 6
  const skipElement = options?.skipElement
  const chunks: string[] = []
  let totalChars = 0

  function walk(node: Element, depth: number) {
    if (depth > maxDepth || totalChars >= maxChars || budget.remaining <= 0) return
    if (node.tagName === 'DETAILS' && !node.hasAttribute('open')) {
      const summary = directChildren(node, (c) => c.tagName === 'SUMMARY')[0]
      if (summary && consumeBudget(budget)) {
        if (!hasPrivateMarker(summary) && !safeExclude(summary, exclude) && isElementSelfVisible(summary, win, hasRealLayout)) {
          walk(summary, depth + 1)
        }
      }
      return
    }
    const childNodes = node.childNodes
    for (let i = 0; i < childNodes.length; i += 1) {
      if (totalChars >= maxChars) break
      const child = childNodes[i]
      if (child.nodeType === 3) {
        const val = child.nodeValue
        if (val) {
          const trimmed = normalizeWhitespace(val.slice(0, maxChars - totalChars))
          if (trimmed) {
            chunks.push(trimmed)
            totalChars += trimmed.length
          }
        }
      } else if (child.nodeType === 1) {
        const childEl = child as Element
        if (!consumeBudget(budget)) break
        if (IGNORED_TAGS.has(childEl.tagName)) continue
        if (hasPrivateMarker(childEl) || safeExclude(childEl, exclude)) continue
        if (skipElement?.(childEl)) continue
        if (!isElementSelfVisible(childEl, win, hasRealLayout, false)) continue
        walk(childEl, depth + 1)
      }
    }
  }

  if (
    !IGNORED_TAGS.has(root.tagName) &&
    !hasPrivateMarker(root) &&
    !safeExclude(root, exclude) &&
    isElementSelfVisible(root, win, hasRealLayout, false)
  ) {
    walk(root, 0)
  }

  return normalizeWhitespace(chunks.join(' '))
}
