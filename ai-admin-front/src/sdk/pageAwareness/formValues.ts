import { MAX_FIELDS, MAX_FORM_VALUES } from './limits'
import {
  type ScanBudget, directChildren, safeExclude, hasPrivateMarker, isCustomControlInternalInput,
  isVisibleInScope, extractSafeText,
} from './dom'
import { type ParsedTable } from './tables'
import { type ScopedCatalog } from './structure'
import { normalizeWhitespace, clampSummary, clampDetail } from './text'
import {
  isDisabledElement, isReadOnlyControl, cleanFieldLabelText, resolveFieldLabel,
} from './fields'
import { isSensitiveContainer, isSensitiveFieldControl } from './privacy'

function readEditableControlValue(
  control: Element,
  budget: ScanBudget,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): string {
  // 1. Element Plus Select
  if (control.classList.contains('el-select')) {
    const selectedItems = Array.from(
      control.querySelectorAll('.el-select__selected-item:not(.el-select__placeholder), .el-select__tags-text'),
    ).filter((n) => !n.classList.contains('el-select__input-wrapper') && isVisibleInScope(n, control, exclude, win, hasRealLayout))
    if (selectedItems.length > 0) {
      const vals = selectedItems
        .map((n) => extractSafeText(n, budget, exclude, win, hasRealLayout, { maxChars: 120 }))
        .filter(Boolean)
      if (vals.length > 0) return vals.join(', ')
    }
    const innerInput = control.querySelector('input') as HTMLInputElement | null
    if (innerInput?.value && isVisibleInScope(innerInput, control, exclude, win, hasRealLayout)) return innerInput.value
    return ''
  }

  // 2. Ant Design Select
  if (control.classList.contains('ant-select')) {
    const items = Array.from(control.querySelectorAll('.ant-select-selection-item')).filter((n) =>
      isVisibleInScope(n, control, exclude, win, hasRealLayout),
    )
    const vals = items
      .map(
        (n) =>
          n.getAttribute('title') ||
          extractSafeText(n, budget, exclude, win, hasRealLayout, {
            maxChars: 120,
            skipElement: (child) => child.classList.contains('ant-select-selection-item-remove'),
          }),
      )
      .map((s) => normalizeWhitespace(s))
      .filter(Boolean)
    return vals.join(', ')
  }

  // 3. Date range editors (.el-range-editor, .ant-picker-range)
  if (control.classList.contains('el-range-editor') || control.classList.contains('ant-picker-range')) {
    const inputs = Array.from(control.querySelectorAll('input')) as HTMLInputElement[]
    const vals = inputs.filter(inp => isVisibleInScope(inp, control, exclude, win, hasRealLayout) && !isSensitiveFieldControl(inp, ''))
      .map(inp => normalizeWhitespace(inp.value || '')).filter(Boolean)
    return vals.length > 0 ? vals.join(' ~ ') : ''
  }

  // 4. Switch (.el-switch, .ant-switch, .layui-form-switch, [role="switch"])
  if (
    control.classList.contains('el-switch') ||
    control.classList.contains('ant-switch') ||
    control.classList.contains('layui-form-switch') ||
    control.getAttribute('role') === 'switch' ||
    control.getAttribute('lay-skin') === 'switch'
  ) {
    const nativeInput =
      control.tagName === 'INPUT'
        ? (control as HTMLInputElement)
        : (control.querySelector('input[type="checkbox"]') as HTMLInputElement | null)
    const prevInput =
      !nativeInput && control.previousElementSibling?.tagName === 'INPUT'
        ? (control.previousElementSibling as HTMLInputElement)
        : null
    const checked =
      control.classList.contains('is-checked') ||
      control.classList.contains('ant-switch-checked') ||
      control.classList.contains('layui-form-onswitch') ||
      control.getAttribute('aria-checked') === 'true' ||
      Boolean(nativeInput?.checked) ||
      Boolean(prevInput?.checked)
    return checked ? '是' : '否'
  }

  // 5. Radio group
  if (
    control.classList.contains('el-radio-group') ||
    control.classList.contains('ant-radio-group') ||
    control.getAttribute('role') === 'radiogroup'
  ) {
    const checkedRadio = control.querySelector(
      '.el-radio.is-checked, .el-radio-button.is-active, .ant-radio-wrapper-checked, .ant-radio-button-wrapper-checked, input[type="radio"]:checked, [role="radio"][aria-checked="true"]',
    )
    if (!checkedRadio) return ''
    if (checkedRadio.tagName === 'INPUT') {
      const inp = checkedRadio as HTMLInputElement
      const title = inp.getAttribute('title')
      if (title) return title
      const wrap = inp.closest('label, .el-radio, .ant-radio-wrapper')
      if (wrap) {
        const txt = extractSafeText(wrap, budget, exclude, win, hasRealLayout, {
          maxChars: 120,
          skipElement: (c) => c.tagName === 'INPUT',
        })
        if (txt) return txt
      }
      return inp.value || ''
    }
    return extractSafeText(checkedRadio, budget, exclude, win, hasRealLayout, {
      maxChars: 120,
      skipElement: (c) => c.tagName === 'INPUT',
    })
  }

  // 6. Checkbox group
  if (control.classList.contains('el-checkbox-group') || control.classList.contains('ant-checkbox-group')) {
    const checkedItems = Array.from(
      control.querySelectorAll('.el-checkbox.is-checked, .ant-checkbox-wrapper-checked'),
    )
    if (checkedItems.length > 0) {
      return checkedItems
        .map((item) =>
          extractSafeText(item, budget, exclude, win, hasRealLayout, {
            maxChars: 100,
            skipElement: (c) => c.tagName === 'INPUT',
          }),
        )
        .filter(Boolean)
        .join(', ')
    }
    const nativeChecked = Array.from(control.querySelectorAll('input[type="checkbox"]:checked')) as HTMLInputElement[]
    return nativeChecked.map((inp) => inp.getAttribute('title') || inp.value).filter(Boolean).join(', ')
  }

  // 7. Native <select> or Layui .layui-form-select
  if (control.tagName === 'SELECT' || control.classList.contains('layui-form-select')) {
    const selectEl =
      control.tagName === 'SELECT'
        ? (control as HTMLSelectElement)
        : control.previousElementSibling?.tagName === 'SELECT'
          ? (control.previousElementSibling as HTMLSelectElement)
          : null

    if (selectEl && !hasPrivateMarker(selectEl) && !safeExclude(selectEl, exclude)) {
      const selectedOpts = Array.from(selectEl.selectedOptions || []).filter((opt) => {
        if (opt.hidden || hasPrivateMarker(opt) || safeExclude(opt, exclude) || (opt.disabled && !opt.value)) return false
        if (!opt.value && /^(?:请选择|全部|select)/i.test(normalizeWhitespace(opt.textContent || ''))) return false
        return Boolean(normalizeWhitespace(opt.textContent || ''))
      })
      if (selectedOpts.length > 0) {
        return selectedOpts.map((opt) => normalizeWhitespace(opt.textContent || '')).join(', ')
      }
    }

    if (control.classList.contains('layui-form-select')) {
      const chosenDd = control.querySelector('dd.layui-this:not(.layui-select-tips)')
      if (chosenDd) {
        return extractSafeText(chosenDd, budget, exclude, win, hasRealLayout, { maxChars: 120 })
      }
    }
    return ''
  }

  // 8. Standalone checkbox / radio (including ARIA [role="checkbox"])
  if (
    control.classList.contains('el-checkbox') ||
    control.classList.contains('ant-checkbox-wrapper') ||
    control.getAttribute('role') === 'checkbox' ||
    (control.tagName === 'INPUT' &&
      ((control as HTMLInputElement).type === 'checkbox' || (control as HTMLInputElement).type === 'radio'))
  ) {
    const inp =
      control.tagName === 'INPUT'
        ? (control as HTMLInputElement)
        : (control.querySelector('input') as HTMLInputElement | null)
    const nextLayui = inp?.nextElementSibling
    const checked =
      control.classList.contains('is-checked') ||
      control.classList.contains('ant-checkbox-wrapper-checked') ||
      control.getAttribute('aria-checked') === 'true' ||
      Boolean(nextLayui?.classList.contains('layui-form-checked')) ||
      Boolean(inp?.checked)
    if (inp?.type === 'radio') {
      return checked ? inp.getAttribute('title') || inp.value || '已选' : ''
    }
    return checked ? '是' : '否'
  }

  // 9. Native <input> / <textarea>, ARIA combobox / textbox, or contenteditable
  if (control.tagName === 'INPUT' || control.tagName === 'TEXTAREA') {
    return (control as HTMLInputElement | HTMLTextAreaElement).value || ''
  }
  const inner = control.querySelector('input, textarea') as HTMLInputElement | HTMLTextAreaElement | null
  if (inner && isVisibleInScope(inner, control, exclude, win, hasRealLayout) && !isSensitiveFieldControl(inner, '')) {
    return inner.value || ''
  }
  if (
    control.getAttribute('contenteditable') === 'true' ||
    control.getAttribute('role') === 'textbox' ||
    control.getAttribute('role') === 'combobox'
  ) {
    return extractSafeText(control, budget, exclude, win, hasRealLayout, { maxChars: 240 })
  }

  return ''
}

export function extractFieldsAndValuesFromCatalog(
  catalog: ScopedCatalog,
  scopeRoot: Element,
  doc: Document,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
  parsedTables: ParsedTable[],
  details: boolean,
): { fields: string[]; formValues: string[]; activeInputValues: string[] } {
  const fields: string[] = []
  const seenFields = new Set<string>()
  const formValues: string[] = []
  const activeInputValues: string[] = []
  const claimedElements = new WeakSet<Element>()
  const dataTableRoots = parsedTables.map((t) => t.root)
  const textBudget: ScanBudget = { remaining: 1200, truncated: false }

  const markClaimed = (root: Element) => {
    claimedElements.add(root)
    const descendants = root.querySelectorAll(
      'input, select, textarea, .el-select, .ant-select, .layui-form-select, .el-switch, .ant-switch, .layui-form-switch, .el-radio-group, .ant-radio-group, .el-checkbox-group, .ant-checkbox-group, .el-checkbox, .ant-checkbox-wrapper, .el-range-editor, .ant-picker-range, [role="checkbox"], [role="combobox"], [role="textbox"], [role="switch"], [role="radiogroup"]',
    )
    for (let i = 0; i < descendants.length; i += 1) {
      claimedElements.add(descendants[i])
    }
  }

  const isInsideDataTableOrPagination = (el: Element): boolean => {
    if (el.closest('.el-pagination, .ant-pagination, .layui-laypage')) return true
    return dataTableRoots.some((tbl) => tbl.contains(el))
  }

  const processLogicalField = (control: Element, explicitLabel?: string) => {
    if (claimedElements.has(control)) return
    if (isInsideDataTableOrPagination(control)) return

    const label = explicitLabel || resolveFieldLabel(control, doc, textBudget, exclude, win, hasRealLayout)
    if (isSensitiveFieldControl(control, label)) {
      markClaimed(control)
      return
    }
    markClaimed(control)
    if (!label) return

    const disabled =
      isDisabledElement(control) ||
      Boolean(control.closest('.el-form-item.is-disabled, .ant-form-item-disabled'))
    const readonly = !disabled && isReadOnlyControl(control)

    const statusSuffix = disabled ? ' (禁用)' : readonly ? ' (只读)' : ''
    const fieldEntry = clampSummary(`${label}${statusSuffix}`)
    if (!fieldEntry) return

    if (!seenFields.has(fieldEntry)) {
      if (fields.length < MAX_FIELDS) {
        seenFields.add(fieldEntry)
        fields.push(fieldEntry)
      } else {
        budget.truncated = true
      }
    }

    const rawVal = normalizeWhitespace(readEditableControlValue(control, textBudget, exclude, win, hasRealLayout))
    if (rawVal.length >= 2) {
      activeInputValues.push(rawVal)
    }

    if (details && !disabled && !readonly && rawVal) {
      const cleanLabel = clampSummary(label)
      const valEntry = clampDetail(`${cleanLabel}: ${rawVal}`)
      if (valEntry) {
        if (formValues.length < MAX_FORM_VALUES) {
          formValues.push(valEntry)
        } else {
          budget.truncated = true
        }
      }
    }
  }

  // Pass 1: Structured form items (.el-form-item, .ant-form-item, .layui-form-item, .layui-inline)
  for (const item of catalog.formItems) {
    if (isInsideDataTableOrPagination(item)) continue
    if (isSensitiveContainer(item)) {
      markClaimed(item)
      continue
    }
    if (item.querySelector('.el-form-item, .ant-form-item')) continue

    const primaryControl = item.querySelector(
      '.el-select, .ant-select, .layui-form-select, .el-range-editor, .ant-picker-range, .el-radio-group, .ant-radio-group, [role="radiogroup"], .el-checkbox-group, .ant-checkbox-group, .el-switch, .ant-switch, .layui-form-switch, [role="switch"], select, textarea, input:not([type="hidden"]):not([type="button"]):not([type="submit"]):not([type="reset"]), [contenteditable="true"], [role="textbox"], [role="combobox"], [role="checkbox"]',
    )
    if (!primaryControl) continue
    if (
      !isVisibleInScope(
        primaryControl,
        item,
        exclude,
        win,
        hasRealLayout,
        isCustomControlInternalInput(primaryControl, win, hasRealLayout),
      )
    ) {
      continue
    }

    // Group multiple ungrouped Layui / native radios or checkboxes inside one form-item
    if (
      primaryControl.tagName === 'INPUT' &&
      ((primaryControl as HTMLInputElement).type === 'radio' ||
        (primaryControl as HTMLInputElement).type === 'checkbox') &&
      primaryControl.getAttribute('lay-skin') !== 'switch'
    ) {
      const type = (primaryControl as HTMLInputElement).type
      const allSame = Array.from(item.querySelectorAll(`input[type="${type}"]`)) as HTMLInputElement[]
      if (allSame.length > 1) {
        const labelNode = item.querySelector(
          '.el-form-item__label, .ant-form-item-label label, .ant-form-item-label, .layui-form-label',
        )
        const label = labelNode
          ? cleanFieldLabelText(extractSafeText(labelNode, textBudget, exclude, win, hasRealLayout, { maxChars: 120 }))
          : resolveFieldLabel(primaryControl, doc, textBudget, exclude, win, hasRealLayout)

        if (!isSensitiveFieldControl(primaryControl, label) && label) {
          const disabled = allSame.every((inp) => isDisabledElement(inp))
          const fieldEntry = clampSummary(disabled ? `${label} (禁用)` : label)
          if (fieldEntry && !seenFields.has(fieldEntry)) {
            if (fields.length < MAX_FIELDS) {
              seenFields.add(fieldEntry)
              fields.push(fieldEntry)
            } else {
              budget.truncated = true
            }
          }
          if (details && !disabled) {
            const checkedVals = allSame
              .filter((inp) => {
                const nextBox = inp.nextElementSibling
                return (
                  inp.checked ||
                  Boolean(nextBox?.classList.contains('layui-form-checked')) ||
                  Boolean(nextBox?.classList.contains('layui-form-radioed'))
                )
              })
              .map((inp) => {
                const title = inp.getAttribute('title')
                if (title) return title
                const wrap = inp.closest('label, .el-radio, .el-checkbox, .ant-radio-wrapper, .ant-checkbox-wrapper')
                if (wrap) {
                  return extractSafeText(wrap, textBudget, exclude, win, hasRealLayout, {
                    maxChars: 100,
                    skipElement: (c) => c.tagName === 'INPUT',
                  })
                }
                return inp.value
              })
              .map((v) => normalizeWhitespace(v))
              .filter(Boolean)
            if (checkedVals.length > 0) {
              if (formValues.length < MAX_FORM_VALUES) {
                formValues.push(clampDetail(`${clampSummary(label)}: ${checkedVals.join(', ')}`))
              } else {
                budget.truncated = true
              }
            }
          }
        }
        markClaimed(item)
        continue
      }
    }

    processLogicalField(primaryControl)
    markClaimed(item)
  }

  // Pass 2: Standalone controls outside form-items
  const radioNamesSeen = new Set<string>()
  for (const node of catalog.controls) {
    if (claimedElements.has(node)) continue
    if (isInsideDataTableOrPagination(node)) continue

    if (node.tagName === 'INPUT' && (node as HTMLInputElement).type === 'radio') {
      const radioName = node.getAttribute('name')
      if (radioName) {
        if (radioNamesSeen.has(radioName)) {
          claimedElements.add(node)
          continue
        }
        radioNamesSeen.add(radioName)
        const groupContainer = node.closest('fieldset, form') || scopeRoot
        const radios = Array.from(groupContainer.querySelectorAll('input[type="radio"]')).filter(
          (r) => r.getAttribute('name') === radioName,
        ) as HTMLInputElement[]
        for (const r of radios) claimedElements.add(r)

        const fieldset = node.closest('fieldset')
        const legend = fieldset ? directChildren(fieldset, (c) => c.tagName === 'LEGEND')[0] : undefined
        const groupLabel = legend
          ? cleanFieldLabelText(extractSafeText(legend, textBudget, exclude, win, hasRealLayout, { maxChars: 120 }))
          : cleanFieldLabelText(node.getAttribute('aria-label') || radioName)
        if (!isSensitiveFieldControl(node, groupLabel) && groupLabel) {
          const disabled = radios.every((r) => isDisabledElement(r))
          const entry = clampSummary(disabled ? `${groupLabel} (禁用)` : groupLabel)
          if (entry && !seenFields.has(entry)) {
            if (fields.length < MAX_FIELDS) {
              seenFields.add(entry)
              fields.push(entry)
            } else {
              budget.truncated = true
            }
          }
          if (details && !disabled) {
            const checkedRadio = radios.find((r) => r.checked)
            if (checkedRadio) {
              const wrap = checkedRadio.closest('label')
              const optLabel =
                checkedRadio.getAttribute('title') ||
                (wrap
                  ? extractSafeText(wrap, textBudget, exclude, win, hasRealLayout, {
                      maxChars: 100,
                      skipElement: (c) => c.tagName === 'INPUT',
                    })
                  : '') ||
                checkedRadio.value
              if (optLabel) {
                if (formValues.length < MAX_FORM_VALUES) {
                  formValues.push(clampDetail(`${clampSummary(groupLabel)}: ${optLabel}`))
                } else {
                  budget.truncated = true
                }
              }
            }
          }
        }
        continue
      }
    }

    if (node.tagName === 'SELECT' && node.nextElementSibling?.classList.contains('layui-form-select')) {
      claimedElements.add(node)
      processLogicalField(node.nextElementSibling)
      continue
    }

    processLogicalField(node)
  }

  return { fields, formValues, activeInputValues }
}
