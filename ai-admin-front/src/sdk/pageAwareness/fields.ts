import {
  FORM_CONTROL_TAGS, type ScanBudget, directChildren, safeExclude, hasPrivateMarker,
  extractSafeText,
} from './dom'
import { normalizeWhitespace } from './text'

export function isDisabledElement(el: Element): boolean {
  if ((el as HTMLButtonElement | HTMLInputElement).disabled === true) return true
  if (el.hasAttribute('disabled')) return true
  if (el.getAttribute('aria-disabled') === 'true') return true
  if (
    el.classList.contains('is-disabled') ||
    el.classList.contains('ant-btn-disabled') ||
    el.classList.contains('ant-input-disabled') ||
    el.classList.contains('ant-select-disabled') ||
    el.classList.contains('ant-checkbox-disabled') ||
    el.classList.contains('ant-radio-disabled') ||
    el.classList.contains('ant-switch-disabled') ||
    el.classList.contains('layui-btn-disabled') ||
    el.classList.contains('layui-disabled')
  ) {
    return true
  }
  const fieldset = el.closest('fieldset[disabled]')
  if (fieldset) {
    const legend = directChildren(fieldset, (c) => c.tagName === 'LEGEND')[0]
    if (!legend || !legend.contains(el)) return true
  }
  return false
}

export function isReadOnlyControl(el: Element): boolean {
  if (el.getAttribute('aria-readonly') === 'true') return true
  if (
    el.closest('.el-select, .ant-select, .layui-form-select, .el-cascader, .el-date-editor, .ant-picker')
  ) {
    return false
  }
  if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
    const input = el as HTMLInputElement | HTMLTextAreaElement
    const type = (el.getAttribute('type') || 'text').toLowerCase()
    if (type !== 'checkbox' && type !== 'radio' && type !== 'button' && type !== 'submit' && type !== 'reset') {
      return input.readOnly === true || el.hasAttribute('readonly')
    }
  }
  return false
}

export function cleanFieldLabelText(raw: string): string {
  let text = normalizeWhitespace(raw)
  text = text.replace(/^[*＊]+\s*/, '')
  text = text.replace(/\s*[:：]\s*$/, '')
  return text.trim()
}

function cleanPlaceholderToLabel(raw: string): string {
  const cleaned = cleanFieldLabelText(raw)
  const stripped = cleaned.replace(/^(?:请输入|请选择|请填写)(?=[\u4e00-\u9fa5A-Za-z0-9]{2,})/, '')
  return stripped.trim() || cleaned
}

export function resolveAriaLabelledBy(
  el: Element,
  doc: Document,
  budget: ScanBudget,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): string {
  const ids = (el.getAttribute('aria-labelledby') || '').trim()
  if (!ids) return ''
  const parts: string[] = []
  for (const id of ids.split(/\s+/)) {
    if (!id) continue
    const ref = doc.getElementById(id)
    if (ref && !hasPrivateMarker(ref) && !safeExclude(ref, exclude)) {
      const txt = extractSafeText(ref, budget, exclude, win, hasRealLayout, { maxChars: 120 })
      if (txt) parts.push(txt)
    }
  }
  return cleanFieldLabelText(parts.join(' '))
}

export function resolveFieldLabel(
  control: Element,
  doc: Document,
  budget: ScanBudget,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): string {
  const skipControlsInLabel = (child: Element) =>
    FORM_CONTROL_TAGS.has(child.tagName) ||
    child.classList.contains('el-select') ||
    child.classList.contains('ant-select') ||
    child.classList.contains('layui-form-select') ||
    child.classList.contains('el-form-item__content') ||
    child.classList.contains('ant-form-item-control') ||
    child.classList.contains('el-form-item__error') ||
    child.classList.contains('ant-form-item-explain')

  // 1. aria-labelledby / aria-label on control or inner input
  const byId = resolveAriaLabelledBy(control, doc, budget, exclude, win, hasRealLayout)
  if (byId) return byId
  const directAria = cleanFieldLabelText(control.getAttribute('aria-label') || '')
  if (directAria) return directAria

  const innerInput = FORM_CONTROL_TAGS.has(control.tagName)
    ? control
    : control.querySelector('input, select, textarea')
  if (innerInput && innerInput !== control) {
    const innerById = resolveAriaLabelledBy(innerInput, doc, budget, exclude, win, hasRealLayout)
    if (innerById) return innerById
    const innerAria = cleanFieldLabelText(innerInput.getAttribute('aria-label') || '')
    if (innerAria) return innerAria
  }

  // 2. Framework form-item wrapper label
  const formItem = control.closest('.el-form-item, .ant-form-item, .layui-form-item, .layui-inline')
  if (formItem && !hasPrivateMarker(formItem) && !safeExclude(formItem, exclude)) {
    const labelNode = formItem.querySelector(
      '.el-form-item__label, .ant-form-item-label label, .ant-form-item-label, .layui-form-label',
    )
    if (labelNode) {
      const txt = cleanFieldLabelText(
        extractSafeText(labelNode, budget, exclude, win, hasRealLayout, {
          maxChars: 120,
          skipElement: skipControlsInLabel,
        }),
      )
      if (txt) return txt
    }
  }

  // 3. Explicit <label for="id"> or wrapping <label>
  const controlId = innerInput?.getAttribute('id') || control.getAttribute('id')
  if (controlId) {
    try {
      const escaped = typeof CSS !== 'undefined' && typeof CSS.escape === 'function'
        ? CSS.escape(controlId)
        : controlId.replace(/(["\\])/g, '\\$1')
      const explicitLabel = doc.querySelector(`label[for="${escaped}"]`)
      if (explicitLabel && !hasPrivateMarker(explicitLabel) && !safeExclude(explicitLabel, exclude)) {
        const txt = cleanFieldLabelText(
          extractSafeText(explicitLabel, budget, exclude, win, hasRealLayout, {
            maxChars: 120,
            skipElement: skipControlsInLabel,
          }),
        )
        if (txt) return txt
      }
    } catch {
      // Ignore invalid selector
    }
  }

  const wrappingLabel = control.closest('label')
  if (
    wrappingLabel &&
    !wrappingLabel.classList.contains('el-checkbox') &&
    !wrappingLabel.classList.contains('el-radio') &&
    !wrappingLabel.classList.contains('ant-checkbox-wrapper') &&
    !wrappingLabel.classList.contains('ant-radio-wrapper')
  ) {
    const txt = cleanFieldLabelText(
      extractSafeText(wrappingLabel, budget, exclude, win, hasRealLayout, {
        maxChars: 120,
        skipElement: (child) => child === control || skipControlsInLabel(child),
      }),
    )
    if (txt) return txt
  }

  // 4. Standalone checkbox / radio / Layui title label
  if (
    control.classList.contains('el-checkbox') ||
    control.classList.contains('ant-checkbox-wrapper')
  ) {
    const lbl = control.querySelector('.el-checkbox__label, .ant-checkbox + span') || control
    const txt = cleanFieldLabelText(
      extractSafeText(lbl, budget, exclude, win, hasRealLayout, {
        maxChars: 120,
        skipElement: (child) => child.tagName === 'INPUT',
      }),
    )
    if (txt) return txt
  }
  if (innerInput?.getAttribute('type') === 'checkbox' || innerInput?.getAttribute('type') === 'radio') {
    const layTitle = cleanFieldLabelText(innerInput.getAttribute('title') || '')
    if (layTitle) return layTitle
    const nextLayuiBox = innerInput.nextElementSibling
    if (
      nextLayuiBox &&
      (nextLayuiBox.classList.contains('layui-form-checkbox') || nextLayuiBox.classList.contains('layui-form-radio'))
    ) {
      const boxTxt = cleanFieldLabelText(extractSafeText(nextLayuiBox, budget, exclude, win, hasRealLayout, { maxChars: 100 }))
      if (boxTxt) return boxTxt
    }
  }

  // 5. Traditional ERP form-layout table cell: <tr><th>字段名</th><td><input></td></tr>
  const td = control.closest('td')
  if (td && td.parentElement?.tagName === 'TR') {
    const prevCell = td.previousElementSibling
    if (prevCell && (prevCell.tagName === 'TH' || prevCell.classList.contains('label'))) {
      const txt = cleanFieldLabelText(
        extractSafeText(prevCell, budget, exclude, win, hasRealLayout, {
          maxChars: 120,
          skipElement: skipControlsInLabel,
        }),
      )
      if (txt) return txt
    }
  }

  // 6. Placeholder fallback for unlabeled filter-bar controls
  const placeholderNode = control.querySelector('.el-select__placeholder, .ant-select-selection-placeholder')
  const placeholder =
    innerInput?.getAttribute('placeholder') ||
    control.getAttribute('placeholder') ||
    (placeholderNode ? extractSafeText(placeholderNode, budget, exclude, win, hasRealLayout, { maxChars: 100 }) : '')
  if (placeholder) return cleanPlaceholderToLabel(placeholder)

  return ''
}
