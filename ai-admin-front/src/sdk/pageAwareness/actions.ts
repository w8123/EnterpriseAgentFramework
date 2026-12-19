import { MAX_ACTIONS } from './limits'
import { PURE_SYMBOL_ACTION_RE, type ScanBudget, directChildren, extractSafeText } from './dom'
import { type ParsedTable, isTableCell } from './tables'
import { normalizeWhitespace, clampSummary } from './text'
import { isDisabledElement } from './fields'
import { isSensitiveContainer } from './privacy'
import { isNavigationChrome } from './structure'

export function extractActionsFromCatalog(
  buttons: Element[],
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
  parsedTables: ParsedTable[],
  isDialogScope: boolean,
): string[] {
  const results: string[] = []
  const seen = new Set<string>()
  const textBudget: ScanBudget = { remaining: 600, truncated: false }

  for (const btn of buttons) {
    if (isSensitiveContainer(btn) || (!isDialogScope && isNavigationChrome(btn))) continue
    if (
      btn.closest(
        '.el-pagination, .ant-pagination, .layui-laypage, [role="tablist"], .el-tabs__header, .ant-tabs-nav, .layui-tab-title',
      )
    ) {
      continue
    }
    if (
      btn.classList.contains('el-dialog__headerbtn') ||
      btn.classList.contains('el-drawer__close-btn') ||
      btn.classList.contains('el-message-box__headerbtn') ||
      btn.classList.contains('ant-modal-close') ||
      btn.classList.contains('ant-drawer-close') ||
      btn.classList.contains('el-alert__close-btn') ||
      btn.classList.contains('ant-alert-close-icon') ||
      btn.classList.contains('el-input__clear') ||
      btn.classList.contains('ant-input-clear-icon') ||
      btn.getAttribute('role') === 'switch' ||
      btn.classList.contains('ant-switch') ||
      btn.closest('.layui-layer-setwin')
    ) {
      continue
    }

    // Never leak clickable data cell values; only allow buttons inside explicit action columns (操作 / Actions).
    let insideNonActionDataCell = false
    for (const pt of parsedTables) {
      if (pt.root.contains(btn)) {
        const tr = btn.closest('tr, [role="row"]')
        const td = btn.closest('td, [role="gridcell"], [role="cell"]')
        if (tr && td && !tr.closest('thead')) {
          const cells = directChildren(tr, isTableCell)
          const colIdx = cells.indexOf(td)
          const meta = colIdx >= 0 ? pt.colMeta[colIdx] : undefined
          if (!meta?.isAction) {
            insideNonActionDataCell = true
          }
        }
        break
      }
    }
    if (insideNonActionDataCell) continue

    let rawLabel = ''
    if (btn.tagName === 'INPUT') {
      const inp = btn as HTMLInputElement
      rawLabel = inp.value || inp.getAttribute('aria-label') || (inp.type === 'reset' ? '重置' : '提交')
    } else {
      rawLabel =
        extractSafeText(btn, textBudget, exclude, win, hasRealLayout, { maxChars: 120 }) ||
        btn.getAttribute('aria-label') ||
        btn.getAttribute('title') ||
        ''
    }

    const clean = normalizeWhitespace(rawLabel)
    if (!clean || PURE_SYMBOL_ACTION_RE.test(clean)) continue

    const disabled = isDisabledElement(btn)
    const formatted = clampSummary(disabled ? `${clean} (禁用)` : clean)
    if (!formatted || seen.has(formatted)) continue
    if (results.length >= MAX_ACTIONS) {
      budget.truncated = true
      break
    }
    seen.add(formatted)
    results.push(formatted)
  }

  return results
}
