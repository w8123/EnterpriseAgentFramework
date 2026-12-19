import {
  MAX_JSON_CHARS, MAX_DOM_NODES, RECENT_TTL_MS, ALERT_TTL_MS, MAX_ALERTS, MAX_RECENT,
} from './pageAwareness/limits'
import {
  PURE_SYMBOL_ACTION_RE, type ScanBudget, safeExclude, hasPrivateMarker, detectRealLayout,
  isVisibleInScope, isEventExcludedOrInvisible, extractSafeText,
} from './pageAwareness/dom'
import { clampSummary } from './pageAwareness/text'
import { matchesSensitiveDescriptor, isSensitiveContainer, isSensitiveFieldControl } from './pageAwareness/privacy'
import {
  collectScopedCatalog, findActiveDialogAndGlobalToasts, extractPageHeaderAndBreadcrumbs,
  extractTabsFromCatalog, extractPaginationFromCatalog,
} from './pageAwareness/structure'
import { cleanFieldLabelText, resolveAriaLabelledBy, resolveFieldLabel } from './pageAwareness/fields'
import { parseTablesAndListsFromCatalog, resolveTableColumnNameForCell } from './pageAwareness/tables'
import { extractActionsFromCatalog } from './pageAwareness/actions'
import { extractFieldsAndValuesFromCatalog } from './pageAwareness/formValues'
import {
  scrubRawValuesFromAlert, formatValidationErrorWithLabel, extractLiveAlertsFromCatalog,
} from './pageAwareness/alerts'

export interface PageObservation {
  version: 1
  title?: string
  breadcrumbs?: string[]
  tabs?: string[]
  dialog?: string
  actions?: string[]
  fields?: string[]
  columns?: string[]
  pagination?: string
  selectedCount?: number
  alerts?: string[]
  recent?: string[]
  selectedRows?: string[]
  visibleRows?: string[]
  formValues?: string[]
  truncated?: boolean
}

export interface PageAwarenessOptions {
  exclude: (el: Element) => boolean
}

export interface PageAwareness {
  snapshot: (details?: boolean) => PageObservation
  reset: () => void
  destroy: () => void
}

interface TimedEntry {
  text: string
  at: number
}

function enforceJsonBudget(obs: PageObservation): PageObservation {
  if (JSON.stringify(obs).length <= MAX_JSON_CHARS) return obs

  obs.truncated = true
  const trimOrder: Array<
    'visibleRows' | 'formValues' | 'selectedRows' | 'recent' | 'fields' | 'actions' | 'columns' | 'tabs' | 'alerts' | 'breadcrumbs'
  > = [
    'visibleRows',
    'formValues',
    'selectedRows',
    'recent',
    'fields',
    'actions',
    'columns',
    'tabs',
    'alerts',
    'breadcrumbs',
  ]

  for (const key of trimOrder) {
    const arr = obs[key]
    if (!Array.isArray(arr)) continue
    while (arr.length > 0 && JSON.stringify(obs).length > MAX_JSON_CHARS) {
      arr.pop()
    }
    if (arr.length === 0) {
      delete obs[key]
    }
    if (JSON.stringify(obs).length <= MAX_JSON_CHARS) return obs
  }

  return obs
}

export function createPageAwareness(options: PageAwarenessOptions): PageAwareness {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return {
      snapshot: () => ({ version: 1 }),
      reset: () => {},
      destroy: () => {},
    }
  }

  const win = window
  const doc = document
  const exclude = options.exclude

  let destroyed = false
  let recentEntries: TimedEntry[] = []
  let shortLivedAlerts: TimedEntry[] = []
  let lastFocusedSelectLabel = ''

  const getLocationKey = (): string => {
    try {
      return `${win.location.pathname}${win.location.search}${win.location.hash}`
    } catch {
      return ''
    }
  }

  let lastLocationKey = getLocationKey()

  const clearTransientState = () => {
    recentEntries = []
    shortLivedAlerts = []
    lastFocusedSelectLabel = ''
  }

  const syncRouteChange = (): boolean => {
    const currentKey = getLocationKey()
    if (currentKey !== lastLocationKey) {
      lastLocationKey = currentKey
      clearTransientState()
      return true
    }
    return false
  }

  const pruneExpired = (now: number) => {
    recentEntries = recentEntries.filter((entry) => now - entry.at < RECENT_TTL_MS)
    shortLivedAlerts = shortLivedAlerts.filter((entry) => now - entry.at < ALERT_TTL_MS)
  }

  const recordRecent = (verb: string, rawLabel: string) => {
    const cleanLabel = clampSummary(rawLabel)
    if (!cleanLabel || PURE_SYMBOL_ACTION_RE.test(cleanLabel)) return
    const summary = clampSummary(`${verb}: ${cleanLabel}`)
    if (!summary) return
    const now = Date.now()
    pruneExpired(now)
    const last = recentEntries[recentEntries.length - 1]
    if (last && last.text === summary) {
      last.at = now
      return
    }
    recentEntries.push({ text: summary, at: now })
    if (recentEntries.length > MAX_RECENT) {
      recentEntries.splice(0, recentEntries.length - MAX_RECENT)
    }
  }

  const recordShortLivedAlert = (rawMessage: string, rawValuesToScrub: string[] = []) => {
    const scrubbed = scrubRawValuesFromAlert(rawMessage, rawValuesToScrub)
    const summary = clampSummary(scrubbed)
    if (!summary) return
    const now = Date.now()
    pruneExpired(now)
    const existing = shortLivedAlerts.find((item) => item.text === summary)
    if (existing) {
      existing.at = now
      return
    }
    shortLivedAlerts.push({ text: summary, at: now })
    if (shortLivedAlerts.length > MAX_ALERTS) {
      shortLivedAlerts.splice(0, shortLivedAlerts.length - MAX_ALERTS)
    }
  }

  const scheduleMicroRouteCheck = () => {
    Promise.resolve().then(() => {
      if (!destroyed) syncRouteChange()
    })
  }

  const onRouteEvent = () => {
    if (destroyed) return
    lastLocationKey = getLocationKey()
    clearTransientState()
  }

  const onFocusIn = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) return

    const colName = resolveTableColumnNameForCell(target, exclude, win, hasRealLayout)
    if (colName !== null) {
      if (colName) recordRecent('聚焦', colName)
      return
    }

    const control = target.closest(
      '.el-select, .ant-select, .layui-form-select, input, textarea, select, [contenteditable="true"], [role="textbox"], [role="combobox"]',
    )
    if (!control) return
    if (
      control.tagName === 'INPUT' &&
      ['button', 'submit', 'reset'].includes(((control as HTMLInputElement).type || '').toLowerCase())
    ) {
      return
    }

    const budget: ScanBudget = { remaining: 80, truncated: false }
    const label = resolveFieldLabel(control, doc, budget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(control, label)) return

    if (
      control.classList.contains('el-select') ||
      control.classList.contains('ant-select') ||
      control.classList.contains('layui-form-select') ||
      control.getAttribute('role') === 'combobox'
    ) {
      lastFocusedSelectLabel = label
    }

    if (label) {
      recordRecent('聚焦', label)
    }
  }

  const onClick = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) {
      scheduleMicroRouteCheck()
      return
    }

    // 1. Table cell / row click -> record column name, NEVER cell value
    const colName = resolveTableColumnNameForCell(target, exclude, win, hasRealLayout)
    if (colName !== null) {
      if (colName) recordRecent('点击', colName)
      scheduleMicroRouteCheck()
      return
    }

    // 2. Teleported or inline dropdown option click -> record select field label, NEVER option value
    const dropdownOption = target.closest(
      '.el-select-dropdown__item, .ant-select-item-option, .layui-form-select dd, [role="option"]',
    )
    if (dropdownOption) {
      const budget: ScanBudget = { remaining: 80, truncated: false }
      let selectLabel = ''
      const inlineLayuiSelect = dropdownOption.closest('.layui-form-select')
      if (inlineLayuiSelect) {
        selectLabel = resolveFieldLabel(inlineLayuiSelect, doc, budget, exclude, win, hasRealLayout)
        if (isSensitiveFieldControl(inlineLayuiSelect, selectLabel)) {
          scheduleMicroRouteCheck()
          return
        }
      } else {
        selectLabel = lastFocusedSelectLabel || '下拉项'
      }
      recordRecent('选择', selectLabel || '下拉项')
      scheduleMicroRouteCheck()
      return
    }

    // 3. Skip plain text-entry clicks (already covered by focusin/change without leaking value)
    const plainTextControl = target.closest('input, textarea, [contenteditable="true"]')
    if (plainTextControl) {
      if (plainTextControl.tagName === 'TEXTAREA' || plainTextControl.getAttribute('contenteditable') === 'true') {
        scheduleMicroRouteCheck()
        return
      }
      const inpType = ((plainTextControl as HTMLInputElement).type || 'text').toLowerCase()
      if (!['button', 'submit', 'reset', 'checkbox', 'radio'].includes(inpType)) {
        const selectTrigger = plainTextControl.closest('.el-select, .ant-select, .layui-form-select')
        if (selectTrigger) {
          const budget: ScanBudget = { remaining: 80, truncated: false }
          const lbl = resolveFieldLabel(selectTrigger, doc, budget, exclude, win, hasRealLayout)
          if (!isSensitiveFieldControl(selectTrigger, lbl) && lbl) {
            lastFocusedSelectLabel = lbl
          }
        }
        scheduleMicroRouteCheck()
        return
      }
    }

    // 4. Actionable elements (buttons, tabs, switches, checkboxes, radios, links, menu items)
    const actionable = target.closest(
      'button, input[type="button"], input[type="submit"], input[type="reset"], .el-button, .ant-btn, .layui-btn, [role="button"], [role="tab"], .el-tabs__item, .ant-tabs-tab, .layui-tab-title > li, [role="menuitem"], .el-switch, .ant-switch, .layui-form-switch, [role="switch"], .el-checkbox, .ant-checkbox-wrapper, .layui-form-checkbox, [role="checkbox"], .el-radio, .ant-radio-wrapper, .layui-form-radio, input[type="checkbox"], input[type="radio"], a',
    )
    if (!actionable) {
      scheduleMicroRouteCheck()
      return
    }

    const budget: ScanBudget = { remaining: 80, truncated: false }
    if (
      actionable.matches(
        '.el-switch, .ant-switch, .layui-form-switch, [role="switch"], .el-checkbox, .ant-checkbox-wrapper, .layui-form-checkbox, [role="checkbox"], .el-radio, .ant-radio-wrapper, .layui-form-radio, input[type="checkbox"], input[type="radio"]',
      )
    ) {
      const lbl = resolveFieldLabel(actionable, doc, budget, exclude, win, hasRealLayout)
      if (!isSensitiveFieldControl(actionable, lbl) && lbl) {
        recordRecent('点击', lbl)
      }
      scheduleMicroRouteCheck()
      return
    }

    let label = ''
    if (actionable.tagName === 'INPUT') {
      const inp = actionable as HTMLInputElement
      label = inp.value || inp.getAttribute('aria-label') || '按钮'
    } else {
      label =
        extractSafeText(actionable, budget, exclude, win, hasRealLayout, { maxChars: 100 }) ||
        actionable.getAttribute('aria-label') ||
        actionable.getAttribute('title') ||
        ''
    }

    if (label && !isSensitiveContainer(actionable) && !matchesSensitiveDescriptor(label)) {
      recordRecent('点击', label)
    }
    scheduleMicroRouteCheck()
  }

  const onChange = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) return

    const colName = resolveTableColumnNameForCell(target, exclude, win, hasRealLayout)
    if (colName !== null) {
      if (colName) recordRecent('修改', colName)
      return
    }

    const budget: ScanBudget = { remaining: 80, truncated: false }
    const label = resolveFieldLabel(target, doc, budget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(target, label)) return
    if (!label) return

    const isSelection =
      target.tagName === 'SELECT' ||
      (target.tagName === 'INPUT' &&
        ['checkbox', 'radio'].includes(((target as HTMLInputElement).type || '').toLowerCase()))
    recordRecent(isSelection ? '选择' : '修改', label)
  }

  const onSelect = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) return

    const colName = resolveTableColumnNameForCell(target, exclude, win, hasRealLayout)
    if (colName !== null) {
      if (colName) recordRecent('选择', colName)
      return
    }

    const budget: ScanBudget = { remaining: 80, truncated: false }
    const label = resolveFieldLabel(target, doc, budget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(target, label)) return
    if (label) recordRecent('选择', label)
  }

  const onSubmit = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) {
      scheduleMicroRouteCheck()
      return
    }
    if (isSensitiveContainer(target)) {
      scheduleMicroRouteCheck()
      return
    }

    const budget: ScanBudget = { remaining: 80, truncated: false }
    let formLabel =
      resolveAriaLabelledBy(target, doc, budget, exclude, win, hasRealLayout) ||
      cleanFieldLabelText(target.getAttribute('aria-label') || '')

    if (!formLabel) {
      const dlgTitle = target
        .closest('.el-dialog, .ant-modal, .el-drawer, .ant-drawer, [role="dialog"]')
        ?.querySelector('.el-dialog__title, .ant-modal-title, .el-drawer__title, .ant-drawer-title, h1, h2, h3')
      if (dlgTitle) {
        formLabel = extractSafeText(dlgTitle, budget, exclude, win, hasRealLayout, { maxChars: 80 })
      }
    }
    if (!formLabel) {
      const submitBtn = target.querySelector(
        'button[type="submit"], input[type="submit"], .el-button--primary, .ant-btn-primary',
      )
      if (submitBtn) {
        formLabel =
          submitBtn.tagName === 'INPUT'
            ? (submitBtn as HTMLInputElement).value
            : extractSafeText(submitBtn, budget, exclude, win, hasRealLayout, { maxChars: 60 })
      }
    }

    recordRecent('提交', formLabel || '表单')
    scheduleMicroRouteCheck()
  }

  const onInvalid = (event: Event) => {
    if (destroyed) return
    syncRouteChange()
    const hasRealLayout = detectRealLayout(doc)
    const target = isEventExcludedOrInvisible(event.target, event, exclude, win, hasRealLayout)
    if (!target) return

    const budget: ScanBudget = { remaining: 80, truncated: false }
    const label = resolveFieldLabel(target, doc, budget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(target, label)) return

    const rawValidation =
      ('validationMessage' in target && String((target as HTMLInputElement).validationMessage || '')) ||
      '校验未通过'
    const rawVal = (target as HTMLInputElement).value || ''
    const formatted = formatValidationErrorWithLabel(label || '字段', rawValidation)
    recordShortLivedAlert(formatted, rawVal.length >= 2 ? [rawVal] : [])
  }

  // Observe ephemeral validation errors / toast messages so short-lived alerts survive brief auto-dismissals
  let observer: MutationObserver | null = null
  if (typeof MutationObserver !== 'undefined' && doc.documentElement) {
    const alertCandidateSelector = [
      '.el-message',
      '.el-notification',
      '.el-form-item__error',
      '.ant-message-notice',
      '.ant-notification-notice',
      '.ant-form-item-explain-error',
      '.layui-layer-msg',
      '.layui-layer-tips',
      '[role="alert"]',
    ].join(', ')

    observer = new MutationObserver((mutations) => {
      if (destroyed) return
      if (syncRouteChange()) return

      let inspected = 0
      let hasRealLayout: boolean | undefined
      for (const mutation of mutations) {
        if (inspected >= 24) break
        for (let i = 0; i < mutation.addedNodes.length; i += 1) {
          if (inspected >= 24) break
          const added = mutation.addedNodes[i]
          if (added.nodeType !== 1) continue
          inspected += 1
          const el = added as Element
          if (hasPrivateMarker(el) || safeExclude(el, exclude)) continue

          const matchedNodes: Element[] = []
          if (el.matches(alertCandidateSelector)) {
            matchedNodes.push(el)
          } else {
            const nested = el.querySelectorAll(alertCandidateSelector)
            for (let j = 0; j < Math.min(nested.length, 6); j += 1) {
              matchedNodes.push(nested[j])
            }
          }

          for (const alertNode of matchedNodes) {
            hasRealLayout ??= detectRealLayout(doc)
            if (!isVisibleInScope(alertNode, null, exclude, win, hasRealLayout)) continue
            const formItem = alertNode.closest('.el-form-item, .ant-form-item')
            if (formItem && isSensitiveContainer(formItem)) continue

            const budget: ScanBudget = { remaining: 80, truncated: false }
            let lbl = ''
            const scrubVals: string[] = []
            if (formItem && alertNode.matches('.el-form-item__error, .ant-form-item-explain-error')) {
              const lblNode = formItem.querySelector(
                '.el-form-item__label, .ant-form-item-label label, .ant-form-item-label',
              )
              if (lblNode) {
                lbl = cleanFieldLabelText(
                  extractSafeText(lblNode, budget, exclude, win, hasRealLayout, { maxChars: 80 }),
                )
              }
              const ctrl = formItem.querySelector('input, textarea, select') as HTMLInputElement | null
              if (ctrl && isSensitiveFieldControl(ctrl, lbl)) continue
              if (ctrl?.value && ctrl.value.length >= 2) scrubVals.push(ctrl.value)
            }

            const msgNode =
              alertNode.querySelector('.el-message__content, .ant-message-custom-content, .layui-layer-content') ||
              alertNode
            const msg = extractSafeText(msgNode, budget, exclude, win, hasRealLayout, {
              maxChars: 140,
              skipElement: (c) =>
                c.classList.contains('el-message__closeBtn') ||
                c.classList.contains('el-alert__close-btn') ||
                c.classList.contains('ant-alert-close-icon'),
            })
            if (msg) {
              recordShortLivedAlert(lbl ? formatValidationErrorWithLabel(lbl, msg) : msg, scrubVals)
            }
          }
        }
      }
    })

    try {
      observer.observe(doc.body || doc.documentElement, { childList: true, subtree: true })
    } catch {
      observer = null
    }
  }

  doc.addEventListener('click', onClick, true)
  doc.addEventListener('change', onChange, true)
  doc.addEventListener('select', onSelect, true)
  doc.addEventListener('submit', onSubmit, true)
  doc.addEventListener('focus', onFocusIn, true)
  doc.addEventListener('focusin', onFocusIn, true)
  doc.addEventListener('invalid', onInvalid, true)
  win.addEventListener('popstate', onRouteEvent)
  win.addEventListener('hashchange', onRouteEvent)

  const snapshot = (details = false): PageObservation => {
    if (destroyed || !doc.body || hasPrivateMarker(doc.documentElement) || hasPrivateMarker(doc.body) || safeExclude(doc.body, exclude)) {
      return { version: 1 }
    }

    syncRouteChange()
    const now = Date.now()
    pruneExpired(now)

    const includeDetails = details === true
    const hasRealLayout = detectRealLayout(doc)
    const budget: ScanBudget = { remaining: MAX_DOM_NODES, truncated: false }

    const { dialog: activeDialog, globalToasts } = findActiveDialogAndGlobalToasts(
      doc,
      win,
      exclude,
      hasRealLayout,
    )
    const scopeRoot: Element = activeDialog ? activeDialog.root : doc.body
    const isDialogScope = Boolean(activeDialog)

    const { title, breadcrumbs } = extractPageHeaderAndBreadcrumbs(
      doc,
      win,
      exclude,
      hasRealLayout,
      activeDialog?.root || null,
    )

    const catalog = collectScopedCatalog(scopeRoot, win, exclude, hasRealLayout, budget)

    const tabs = extractTabsFromCatalog(catalog.tabs, win, exclude, hasRealLayout, budget, isDialogScope)
    const tableData = parseTablesAndListsFromCatalog(
      catalog,
      win,
      exclude,
      hasRealLayout,
      budget,
      includeDetails,
    )
    const actions = extractActionsFromCatalog(
      catalog.buttons,
      win,
      exclude,
      hasRealLayout,
      budget,
      tableData.tables,
      isDialogScope,
    )
    const fieldData = extractFieldsAndValuesFromCatalog(
      catalog,
      scopeRoot,
      doc,
      win,
      exclude,
      hasRealLayout,
      budget,
      tableData.tables,
      includeDetails,
    )
    const pagination = extractPaginationFromCatalog(
      catalog.paginations,
      win,
      exclude,
      hasRealLayout,
      // pagination uses its own bounded text reader
    )

    const liveAlerts = extractLiveAlertsFromCatalog(
      doc,
      scopeRoot,
      isDialogScope,
      globalToasts,
      catalog,
      win,
      exclude,
      hasRealLayout,
      budget,
      fieldData.activeInputValues,
    )

    const mergedAlerts = [...liveAlerts]
    const seenAlertSet = new Set(mergedAlerts)
    for (const cached of shortLivedAlerts) {
      const scrubbed = clampSummary(scrubRawValuesFromAlert(cached.text, fieldData.activeInputValues))
      if (!scrubbed || seenAlertSet.has(scrubbed)) continue
      if (mergedAlerts.length >= MAX_ALERTS) {
        budget.truncated = true
        break
      }
      seenAlertSet.add(scrubbed)
      mergedAlerts.push(scrubbed)
    }

    const recent = recentEntries.map((item) => item.text)

    const obs: PageObservation = { version: 1 }
    if (title) obs.title = title
    if (breadcrumbs.length > 0) obs.breadcrumbs = breadcrumbs
    if (tabs.length > 0) obs.tabs = tabs
    if (activeDialog?.title) obs.dialog = activeDialog.title
    if (actions.length > 0) obs.actions = actions
    if (fieldData.fields.length > 0) obs.fields = fieldData.fields
    if (tableData.columns.length > 0) obs.columns = tableData.columns
    if (pagination) obs.pagination = pagination
    if (tableData.selectedCount > 0) obs.selectedCount = tableData.selectedCount
    if (mergedAlerts.length > 0) obs.alerts = mergedAlerts
    if (recent.length > 0) obs.recent = recent

    if (includeDetails) {
      if (tableData.selectedRows.length > 0) obs.selectedRows = tableData.selectedRows
      if (tableData.visibleRows.length > 0) obs.visibleRows = tableData.visibleRows
      if (fieldData.formValues.length > 0) obs.formValues = fieldData.formValues
    }

    if (budget.truncated) {
      obs.truncated = true
    }

    return enforceJsonBudget(obs)
  }

  const reset = () => {
    lastLocationKey = getLocationKey()
    clearTransientState()
  }

  const destroy = () => {
    if (destroyed) return
    destroyed = true
    clearTransientState()
    if (observer) {
      observer.disconnect()
      observer = null
    }
    doc.removeEventListener('click', onClick, true)
    doc.removeEventListener('change', onChange, true)
    doc.removeEventListener('select', onSelect, true)
    doc.removeEventListener('submit', onSubmit, true)
    doc.removeEventListener('focus', onFocusIn, true)
    doc.removeEventListener('focusin', onFocusIn, true)
    doc.removeEventListener('invalid', onInvalid, true)
    win.removeEventListener('popstate', onRouteEvent)
    win.removeEventListener('hashchange', onRouteEvent)
  }

  return {
    snapshot,
    reset,
    destroy,
  }
}
