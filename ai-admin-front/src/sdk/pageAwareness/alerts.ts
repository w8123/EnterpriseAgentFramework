import { MAX_ALERTS } from './limits'
import {
  type ScanBudget, directChildren, safeExclude, hasPrivateMarker, isVisibleInScope,
  extractSafeText,
} from './dom'
import { type ScopedCatalog } from './structure'
import { normalizeWhitespace, clampSummary } from './text'
import { isSensitiveContainer, isSensitiveFieldControl } from './privacy'
import { cleanFieldLabelText, resolveFieldLabel } from './fields'

export function scrubRawValuesFromAlert(text: string, rawValues: string[]): string {
  let out = text
  for (const val of rawValues) {
    if (val.length >= 2 && out.includes(val)) {
      out = out.split(val).join('[输入值]')
    }
  }
  return out
}

export function formatValidationErrorWithLabel(label: string, message: string): string {
  const cleanMsg = normalizeWhitespace(message)
  if (!cleanMsg) return ''
  const cleanLbl = cleanFieldLabelText(label)
  if (!cleanLbl || cleanMsg.includes(cleanLbl)) return cleanMsg
  return `${cleanLbl}: ${cleanMsg}`
}

export function extractLiveAlertsFromCatalog(
  doc: Document,
  scopeRoot: Element,
  isDialogScope: boolean,
  globalToasts: Element[],
  catalog: ScopedCatalog,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
  activeInputValues: string[],
): string[] {
  const alerts: string[] = []
  const seen = new Set<string>()
  const textBudget: ScanBudget = { remaining: 600, truncated: false }

  const pushAlert = (raw: string) => {
    const scrubbed = scrubRawValuesFromAlert(raw, activeInputValues)
    const clamped = clampSummary(scrubbed)
    if (!clamped || seen.has(clamped)) return
    if (alerts.length >= MAX_ALERTS) {
      budget.truncated = true
      return
    }
    seen.add(clamped)
    alerts.push(clamped)
  }

  // 1. Global floating toasts/notifications
  for (const toast of globalToasts) {
    const contentNode =
      toast.querySelector('.el-message__content, .ant-message-custom-content, .layui-layer-content') || toast
    const txt = extractSafeText(contentNode, textBudget, exclude, win, hasRealLayout, {
      maxChars: 160,
      skipElement: (c) =>
        c.classList.contains('el-message__closeBtn') ||
        c.classList.contains('el-notification__closeBtn') ||
        c.classList.contains('ant-notification-notice-close'),
    })
    if (txt) pushAlert(txt)
  }

  // 2. Scoped inline alerts & ARIA alerts
  for (const node of catalog.inlineAlerts) {
    if (node.closest('.el-form-item__error, .ant-form-item-explain-error')) continue
    if (globalToasts.some((t) => t.contains(node))) continue
    const txt = extractSafeText(node, textBudget, exclude, win, hasRealLayout, {
      maxChars: 160,
      skipElement: (c) =>
        c.classList.contains('el-alert__close-btn') || c.classList.contains('ant-alert-close-icon'),
    })
    if (txt) pushAlert(txt)
  }

  if (isDialogScope && doc.body) {
    for (const topChild of directChildren(doc.body)) {
      if (scopeRoot.contains(topChild)) continue
      if (topChild.getAttribute('role') === 'alert' && isVisibleInScope(topChild, null, exclude, win, hasRealLayout)) {
        const txt = extractSafeText(topChild, textBudget, exclude, win, hasRealLayout, { maxChars: 160 })
        if (txt) pushAlert(txt)
      }
    }
  }

  // 3. Form item validation errors
  for (const errEl of catalog.formErrors) {
    const formItem = errEl.closest('.el-form-item, .ant-form-item')
    if (formItem && isSensitiveContainer(formItem)) continue

    let fieldLabel = ''
    const fieldRawValues = [...activeInputValues]
    if (formItem) {
      const lblEl = formItem.querySelector('.el-form-item__label, .ant-form-item-label label, .ant-form-item-label')
      if (lblEl) {
        fieldLabel = cleanFieldLabelText(extractSafeText(lblEl, textBudget, exclude, win, hasRealLayout, { maxChars: 80 }))
      }
      const ctrl = formItem.querySelector('input, textarea, select') as HTMLInputElement | null
      if (ctrl && isSensitiveFieldControl(ctrl, fieldLabel)) continue
      if (ctrl?.value && ctrl.value.length >= 2) fieldRawValues.push(ctrl.value)
    }

    const msg = extractSafeText(errEl, textBudget, exclude, win, hasRealLayout, { maxChars: 140 })
    if (msg) {
      pushAlert(scrubRawValuesFromAlert(formatValidationErrorWithLabel(fieldLabel, msg), fieldRawValues))
    }
  }

  // 4. Native / ARIA aria-invalid="true" controls
  for (const ctrl of catalog.ariaInvalids) {
    if (
      ctrl
        .closest('.el-form-item, .ant-form-item')
        ?.querySelector('.el-form-item__error, .ant-form-item-explain-error')
    ) {
      continue
    }
    const label = resolveFieldLabel(ctrl, doc, textBudget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(ctrl, label)) continue

    let errMsg = ''
    const errId = ctrl.getAttribute('aria-errormessage') || ctrl.getAttribute('aria-describedby')
    if (errId) {
      const errNode = doc.getElementById(errId)
      if (errNode && !hasPrivateMarker(errNode) && !safeExclude(errNode, exclude)) {
        errMsg = extractSafeText(errNode, textBudget, exclude, win, hasRealLayout, { maxChars: 140 })
      }
    }
    if (!errMsg && 'validationMessage' in ctrl) {
      errMsg = String((ctrl as HTMLInputElement).validationMessage || '')
    }
    if (errMsg) {
      const val = (ctrl as HTMLInputElement).value || ''
      const vals = val.length >= 2 ? [...activeInputValues, val] : activeInputValues
      pushAlert(scrubRawValuesFromAlert(formatValidationErrorWithLabel(label, errMsg), vals))
    }
  }

  return alerts
}
