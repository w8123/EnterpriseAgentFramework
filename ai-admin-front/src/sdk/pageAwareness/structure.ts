import { MAX_CHROME_SCAN_NODES, MAX_BREADCRUMBS, MAX_TABS } from './limits'
import {
  IGNORED_TAGS, type ScanBudget, consumeBudget, directChildren, safeExclude,
  hasPrivateMarker, isElementSelfVisible, isVisibleInScope, extractSafeText,
} from './dom'
import { normalizeWhitespace, clampSummary } from './text'
import { isDisabledElement, resolveAriaLabelledBy } from './fields'

const NON_DIALOG_OVERLAY_CLASSES = [
  'el-popper',
  'el-select-dropdown',
  'el-picker-panel',
  'el-tooltip__popper',
  'el-dropdown__popper',
  'ant-select-dropdown',
  'ant-picker-dropdown',
  'ant-tooltip',
  'ant-popover',
  'ant-dropdown',
  'layui-layer-msg',
  'layui-layer-tips',
  'layui-layer-loading',
]

export interface ScopedCatalog {
  tabs: Element[]
  frameworkTables: Element[]
  nativeTables: Element[]
  lists: Element[]
  buttons: Element[]
  formItems: Element[]
  controls: Element[]
  paginations: Element[]
  inlineAlerts: Element[]
  formErrors: Element[]
  ariaInvalids: Element[]
}

export function collectScopedCatalog(
  scopeRoot: Element,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
): ScopedCatalog {
  const catalog: ScopedCatalog = {
    tabs: [],
    frameworkTables: [],
    nativeTables: [],
    lists: [],
    buttons: [],
    formItems: [],
    controls: [],
    paginations: [],
    inlineAlerts: [],
    formErrors: [],
    ariaInvalids: [],
  }

  function classify(el: Element) {
    const tag = el.tagName
    const role = el.getAttribute('role') || ''
    const cl = el.classList

    // Tabs
    if (
      cl.contains('el-tabs__item') ||
      cl.contains('ant-tabs-tab') ||
      cl.contains('el-segmented__item') ||
      cl.contains('ant-segmented-item') ||
      role === 'tab' ||
      (tag === 'LI' && el.parentElement?.classList.contains('layui-tab-title'))
    ) {
      catalog.tabs.push(el)
    }

    // Tables & Lists
    if (cl.contains('el-table') || cl.contains('ant-table') || cl.contains('layui-table-view')) {
      catalog.frameworkTables.push(el)
    } else if (tag === 'TABLE' || role === 'table' || role === 'grid') {
      catalog.nativeTables.push(el)
    } else if (cl.contains('ant-list') || role === 'listbox') {
      catalog.lists.push(el)
    }

    // Buttons / Actions
    if (
      tag === 'BUTTON' ||
      cl.contains('el-button') ||
      cl.contains('ant-btn') ||
      cl.contains('layui-btn') ||
      role === 'button' ||
      role === 'menuitem' ||
      (tag === 'INPUT' && ['button', 'submit', 'reset'].includes(((el as HTMLInputElement).type || '').toLowerCase()))
    ) {
      catalog.buttons.push(el)
    }

    // Form items
    if (
      cl.contains('el-form-item') ||
      cl.contains('ant-form-item') ||
      cl.contains('layui-form-item') ||
      cl.contains('layui-inline')
    ) {
      catalog.formItems.push(el)
    }

    // Controls
    if (
      cl.contains('el-select') ||
      cl.contains('ant-select') ||
      cl.contains('layui-form-select') ||
      cl.contains('el-range-editor') ||
      cl.contains('ant-picker-range') ||
      cl.contains('el-radio-group') ||
      cl.contains('ant-radio-group') ||
      role === 'radiogroup' ||
      cl.contains('el-checkbox-group') ||
      cl.contains('ant-checkbox-group') ||
      cl.contains('el-switch') ||
      cl.contains('ant-switch') ||
      cl.contains('layui-form-switch') ||
      role === 'switch' ||
      cl.contains('el-checkbox') ||
      cl.contains('ant-checkbox-wrapper') ||
      role === 'checkbox' ||
      role === 'combobox' ||
      role === 'textbox' ||
      tag === 'SELECT' ||
      tag === 'TEXTAREA' ||
      (tag === 'INPUT' &&
        !['hidden', 'button', 'submit', 'reset'].includes(((el as HTMLInputElement).type || '').toLowerCase())) ||
      el.getAttribute('contenteditable') === 'true'
    ) {
      catalog.controls.push(el)
    }

    // Pagination
    if (
      cl.contains('el-pagination') ||
      cl.contains('ant-pagination') ||
      cl.contains('layui-laypage') ||
      cl.contains('pagination') ||
      ((tag === 'NAV' || role === 'navigation') && /pagination|分页/i.test(el.getAttribute('aria-label') || ''))
    ) {
      catalog.paginations.push(el)
    }

    // Alerts & Validation Errors
    if (cl.contains('el-alert') || cl.contains('ant-alert') || role === 'alert') {
      catalog.inlineAlerts.push(el)
    }
    if (
      cl.contains('el-form-item__error') ||
      cl.contains('ant-form-item-explain-error') ||
      (cl.contains('ant-form-explain') && Boolean(el.closest('.has-error')))
    ) {
      catalog.formErrors.push(el)
    }
    if (el.getAttribute('aria-invalid') === 'true') {
      catalog.ariaInvalids.push(el)
    }
  }

  function walk(node: Element) {
    const children = node.children
    const closedDetails = node.tagName === 'DETAILS' && !node.hasAttribute('open')
    for (let i = 0; i < children.length; i += 1) {
      const child = children[i]
      if (!consumeBudget(budget)) return
      if (closedDetails && child.tagName !== 'SUMMARY') continue
      if (IGNORED_TAGS.has(child.tagName)) continue
      if (hasPrivateMarker(child) || safeExclude(child, exclude)) continue
      if (!isElementSelfVisible(child, win, hasRealLayout, true)) continue
      classify(child)
      if (child.children.length > 0) {
        walk(child)
        if (budget.remaining <= 0) return
      }
    }
  }

  if (
    !IGNORED_TAGS.has(scopeRoot.tagName) &&
    !hasPrivateMarker(scopeRoot) &&
    !safeExclude(scopeRoot, exclude) &&
    isElementSelfVisible(scopeRoot, win, hasRealLayout, false)
  ) {
    walk(scopeRoot)
  }

  return catalog
}

function isNonDialogOverlay(el: Element): boolean {
  for (const cls of NON_DIALOG_OVERLAY_CLASSES) {
    if (el.classList.contains(cls)) return true
  }
  return false
}

function getEffectiveZIndex(el: Element, win: Window): number {
  let current: Element | null = el
  let best = 0
  let hops = 0
  while (current && current !== win.document.body && hops < 5) {
    const inlineZ = Number.parseInt((current as HTMLElement).style?.zIndex || '', 10)
    if (!Number.isNaN(inlineZ)) best = Math.max(best, inlineZ)
    try {
      const z = Number.parseInt(win.getComputedStyle(current).zIndex || '', 10)
      if (!Number.isNaN(z)) best = Math.max(best, z)
    } catch {
      // Ignore
    }
    current = current.parentElement
    hops += 1
  }
  return best
}

export function findActiveDialogAndGlobalToasts(
  doc: Document,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
): {
  dialog: { root: Element; title: string } | null
  globalToasts: Element[]
} {
  const dialogSelector = [
    'dialog[open]',
    '.el-dialog',
    '.el-drawer',
    '.el-message-box',
    '.ant-modal',
    '.ant-drawer',
    '.layui-layer-dialog',
    '.layui-layer-page',
    '[role="dialog"]',
    '[role="alertdialog"]',
  ].join(', ')

  const toastSelector = [
    '.el-message',
    '.el-notification',
    '.ant-message-notice',
    '.ant-notification-notice',
    '.layui-layer-msg',
    '.layui-layer-tips',
  ].join(', ')

  const globalToasts: Element[] = []
  const rawToastNodes = doc.querySelectorAll(toastSelector)
  for (let i = 0; i < Math.min(rawToastNodes.length, 20); i += 1) {
    const toast = rawToastNodes[i]
    if (isVisibleInScope(toast, null, exclude, win, hasRealLayout)) {
      globalToasts.push(toast)
    }
  }

  const rawDialogNodes = doc.querySelectorAll(dialogSelector)
  const candidates: Element[] = []
  const startIdx = Math.max(0, rawDialogNodes.length - 30)
  for (let i = startIdx; i < rawDialogNodes.length; i += 1) {
    const el = rawDialogNodes[i]
    if (isNonDialogOverlay(el) || el.closest('.el-popper, .ant-select-dropdown, .ant-picker-dropdown')) continue
    if (!isVisibleInScope(el, null, exclude, win, hasRealLayout)) continue
    candidates.push(el)
  }

  if (candidates.length === 0) {
    return { dialog: null, globalToasts }
  }

  const filtered = candidates.filter(
    (cand) => !candidates.some((other) => other !== cand && cand.contains(other)),
  )
  const pool = filtered.length > 0 ? filtered : candidates

  let chosen = pool[pool.length - 1]
  let chosenZ = getEffectiveZIndex(chosen, win)
  for (let i = 0; i < pool.length; i += 1) {
    const z = getEffectiveZIndex(pool[i], win)
    if (z >= chosenZ) {
      chosen = pool[i]
      chosenZ = z
    }
  }

  const titleBudget: ScanBudget = { remaining: 120, truncated: false }
  const titleNode = chosen.querySelector(
    '.el-dialog__title, .el-drawer__title, .el-message-box__title, .ant-modal-title, .ant-drawer-title, .layui-layer-title',
  )
  let rawTitle = ''
  if (titleNode) {
    rawTitle = extractSafeText(titleNode, titleBudget, exclude, win, hasRealLayout, {
      maxChars: 140,
      skipElement: (child) =>
        child.tagName === 'BUTTON' ||
        child.classList.contains('el-dialog__headerbtn') ||
        child.classList.contains('ant-modal-close') ||
        child.classList.contains('layui-layer-setwin'),
    })
  }
  if (!rawTitle) {
    rawTitle = resolveAriaLabelledBy(chosen, doc, titleBudget, exclude, win, hasRealLayout)
  }
  if (!rawTitle) {
    rawTitle = chosen.getAttribute('aria-label') || ''
  }
  if (!rawTitle) {
    const heading = chosen.querySelector('header h1, header h2, header h3, h1, h2, h3, h4')
    if (heading && isVisibleInScope(heading, chosen, exclude, win, hasRealLayout)) {
      rawTitle = extractSafeText(heading, titleBudget, exclude, win, hasRealLayout, { maxChars: 140 })
    }
  }

  const title = clampSummary(rawTitle) || '弹窗'
  return { dialog: { root: chosen, title }, globalToasts }
}

export function isNavigationChrome(el: Element): boolean {
  return Boolean(
    el.closest(
      'aside, .el-aside, .ant-layout-sider, .layui-side, .el-menu, .ant-menu, .layui-nav-tree, .tags-view-container',
    ),
  )
}

export function extractPageHeaderAndBreadcrumbs(
  doc: Document,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  activeDialogRoot: Element | null,
): { title?: string; breadcrumbs: string[] } {
  const chromeBudget: ScanBudget = { remaining: MAX_CHROME_SCAN_NODES, truncated: false }

  // 1. Breadcrumbs
  const breadcrumbs: string[] = []
  const bcContainers = doc.querySelectorAll(
    '.el-breadcrumb, .ant-breadcrumb, .layui-breadcrumb, nav[aria-label*="breadcrumb" i], nav[aria-label*="面包屑"], [role="navigation"][aria-label*="breadcrumb" i], .breadcrumb',
  )
  for (let cIdx = 0; cIdx < Math.min(bcContainers.length, 6); cIdx += 1) {
    const container = bcContainers[cIdx]
    if (!consumeBudget(chromeBudget)) break
    if (activeDialogRoot && activeDialogRoot.contains(container)) continue
    if (!isVisibleInScope(container, null, exclude, win, hasRealLayout)) continue

    let itemNodes: Element[] = []
    if (container.classList.contains('el-breadcrumb')) {
      itemNodes = Array.from(container.querySelectorAll('.el-breadcrumb__inner'))
    } else if (container.classList.contains('ant-breadcrumb')) {
      itemNodes = Array.from(container.querySelectorAll('.ant-breadcrumb-link'))
    } else if (container.classList.contains('layui-breadcrumb')) {
      itemNodes = directChildren(
        container,
        (c) => (c.tagName === 'A' || c.tagName === 'CITE' || c.tagName === 'SPAN') && !c.hasAttribute('lay-separator'),
      )
    } else {
      itemNodes = Array.from(container.querySelectorAll('li, a, [aria-current]'))
      itemNodes = itemNodes.filter((n) => !itemNodes.some((other) => other !== n && n.contains(other)))
    }

    for (const item of itemNodes) {
      if (!isVisibleInScope(item, container, exclude, win, hasRealLayout)) continue
      const text = clampSummary(
        extractSafeText(item, chromeBudget, exclude, win, hasRealLayout, {
          maxChars: 120,
          skipElement: (child) =>
            child.classList.contains('el-breadcrumb__separator') ||
            child.classList.contains('ant-breadcrumb-separator') ||
            child.hasAttribute('lay-separator'),
        }),
      )
      if (!text || /^[/|>»›\-]+$/.test(text)) continue
      if (breadcrumbs[breadcrumbs.length - 1] !== text) {
        if (breadcrumbs.length >= MAX_BREADCRUMBS) break
        breadcrumbs.push(text)
      }
    }
    if (breadcrumbs.length > 0) break
  }

  // 2. Page Title
  const titleSelectors = [
    '.el-page-header__content',
    '.ant-page-header-heading-title',
    '[data-page-title]',
    'main h1, .el-main h1, .ant-layout-content h1, .layui-body h1, [role="main"] h1',
    'h1',
  ]

  let title: string | undefined
  for (const sel of titleSelectors) {
    const nodes = doc.querySelectorAll(sel)
    for (let i = 0; i < Math.min(nodes.length, 10); i += 1) {
      const node = nodes[i]
      if (!consumeBudget(chromeBudget)) break
      if (activeDialogRoot && activeDialogRoot.contains(node)) continue
      if (isNavigationChrome(node)) continue
      if (!isVisibleInScope(node, null, exclude, win, hasRealLayout)) continue
      const txt = clampSummary(extractSafeText(node, chromeBudget, exclude, win, hasRealLayout, { maxChars: 140 }))
      if (txt && txt !== '[URL]') {
        title = txt
        break
      }
    }
    if (title) break
  }

  if (!title && doc.title) {
    const docTitle = clampSummary(doc.title)
    if (docTitle && docTitle !== '[URL]') {
      title = docTitle
    }
  }

  if (!title) {
    const h2s = doc.querySelectorAll('main h2, .el-main h2, .ant-layout-content h2, .layui-body h2, h2')
    for (let i = 0; i < Math.min(h2s.length, 10); i += 1) {
      const node = h2s[i]
      if (!consumeBudget(chromeBudget)) break
      if (activeDialogRoot && activeDialogRoot.contains(node)) continue
      if (isNavigationChrome(node)) continue
      if (!isVisibleInScope(node, null, exclude, win, hasRealLayout)) continue
      const txt = clampSummary(extractSafeText(node, chromeBudget, exclude, win, hasRealLayout, { maxChars: 140 }))
      if (txt && txt !== '[URL]') {
        title = txt
        break
      }
    }
  }

  if (!title && breadcrumbs.length > 0) {
    title = breadcrumbs[breadcrumbs.length - 1]
  }

  return { title, breadcrumbs }
}

export function extractTabsFromCatalog(
  tabNodes: Element[],
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
  isDialogScope: boolean,
): string[] {
  const results: string[] = []
  const seen = new Set<string>()
  const textBudget: ScanBudget = { remaining: 400, truncated: false }

  for (const tab of tabNodes) {
    if (!isDialogScope && isNavigationChrome(tab)) continue

    const labelTarget = tab.querySelector('.ant-tabs-tab-btn, .ant-segmented-item-label') || tab
    const rawText = extractSafeText(labelTarget, textBudget, exclude, win, hasRealLayout, {
      maxChars: 120,
      skipElement: (child) =>
        child.classList.contains('layui-tab-close') ||
        child.classList.contains('is-icon-close') ||
        child.classList.contains('ant-tabs-tab-remove'),
    })
    const clean = normalizeWhitespace(rawText.replace(/ဆ/g, ''))
    if (!clean) continue

    const active =
      tab.getAttribute('aria-selected') === 'true' ||
      tab.classList.contains('is-active') ||
      tab.classList.contains('ant-tabs-tab-active') ||
      tab.classList.contains('layui-this') ||
      tab.classList.contains('is-selected') ||
      tab.classList.contains('ant-segmented-item-selected')

    const disabled =
      isDisabledElement(tab) ||
      tab.classList.contains('ant-tabs-tab-disabled') ||
      tab.classList.contains('ant-segmented-item-disabled')

    const suffix = active && disabled ? ' (当前/禁用)' : active ? ' (当前)' : disabled ? ' (禁用)' : ''
    const formatted = clampSummary(`${clean}${suffix}`)
    if (!formatted || seen.has(formatted)) continue
    if (results.length >= MAX_TABS) {
      budget.truncated = true
      break
    }
    seen.add(formatted)
    results.push(formatted)
  }

  return results
}

export function extractPaginationFromCatalog(
  paginations: Element[],
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
): string | undefined {
  const textBudget: ScanBudget = { remaining: 240, truncated: false }

  for (const pg of paginations) {
    let totalText = ''
    let currentPage = ''
    let totalPages = ''
    let pageSizeText = ''

    const totalEl = pg.querySelector('.el-pagination__total, .ant-pagination-total-text, .layui-laypage-count')
    if (totalEl) {
      totalText = extractSafeText(totalEl, textBudget, exclude, win, hasRealLayout, { maxChars: 60 })
    }

    const activeEl = pg.querySelector(
      '.el-pager li.is-active, .ant-pagination-item-active, .layui-laypage-curr, [aria-current="page"], li.active',
    )
    if (activeEl) {
      const currTxt = extractSafeText(activeEl, textBudget, exclude, win, hasRealLayout, { maxChars: 24 })
      const m = currTxt.match(/\d+/)
      if (m) currentPage = m[0]
    }
    if (!currentPage) {
      const simplePager = pg.querySelector('.ant-pagination-simple-pager input, .el-pagination__jump input') as HTMLInputElement | null
      if (simplePager?.value && /^\d+$/.test(simplePager.value.trim())) {
        currentPage = simplePager.value.trim()
      }
    }

    const pageItems = Array.from(
      pg.querySelectorAll('.el-pager li.number, .ant-pagination-item, .layui-laypage a[data-page]'),
    )
    for (const item of pageItems) {
      const txt = extractSafeText(item, textBudget, exclude, win, hasRealLayout, { maxChars: 20 })
      const m = txt.match(/^\d+$/)
      if (m) totalPages = m[0]
    }

    const sizeEl = pg.querySelector(
      '.el-pagination__sizes .el-select__selected-item:not(.el-select__placeholder), .ant-pagination-options-size-changer .ant-select-selection-item',
    )
    if (sizeEl) {
      pageSizeText = extractSafeText(sizeEl, textBudget, exclude, win, hasRealLayout, { maxChars: 40 })
    } else {
      const sizeSelect = pg.querySelector('.layui-laypage-limits select') as HTMLSelectElement | null
      if (sizeSelect && isVisibleInScope(sizeSelect, pg, exclude, win, hasRealLayout)) {
        pageSizeText = normalizeWhitespace(sizeSelect.selectedOptions[0]?.textContent || '')
      } else {
        const sizeInp = pg.querySelector('.el-pagination__sizes input') as HTMLInputElement | null
        if (sizeInp?.value && isVisibleInScope(sizeInp, pg, exclude, win, hasRealLayout)) {
          pageSizeText = normalizeWhitespace(sizeInp.value)
        }
      }
    }

    const segments: string[] = []
    if (currentPage && totalPages && Number(totalPages) >= Number(currentPage)) {
      segments.push(`第 ${currentPage}/${totalPages} 页`)
    } else if (currentPage) {
      segments.push(`第 ${currentPage} 页`)
    }
    if (totalText) segments.push(totalText)
    if (/^\d{1,6}\s*(?:条\s*\/\s*页|\/\s*page)?$/i.test(pageSizeText)) segments.push(pageSizeText)

    if (segments.length > 0) {
      return clampSummary(segments.join('，'))
    }

    const fallback = clampSummary(extractSafeText(pg, textBudget, exclude, win, hasRealLayout, { maxChars: 120 }))
    if (fallback) return fallback
  }

  return undefined
}
