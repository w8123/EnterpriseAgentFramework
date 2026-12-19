import { MAX_COLUMNS, MAX_SELECTED_ROWS, MAX_VISIBLE_ROWS } from './limits'
import {
  type ScanBudget, directChildren, hasDirectChild, safeExclude, hasPrivateMarker,
  isElementSelfVisible, isVisibleInScope, extractSafeText,
} from './dom'
import { type ScopedCatalog } from './structure'
import { redactSensitiveText, clampSummary, clampDetail } from './text'
import { matchesSensitiveDescriptor, isSensitiveFieldControl } from './privacy'
import { cleanFieldLabelText } from './fields'

const ACTION_COL_RE = /^(操作|动作|管理|更多操作|actions?|operations?)$/i

const EMPTY_ROW_TEXT_RE =
  /^(暂无数据|无数据|暂无记录|没有数据|没有找到匹配的记录|暂无内容|空|no\s*data|empty)$/i

interface ColMetaItem {
  label: string
  isSelection: boolean
  isAction: boolean
  isSensitive: boolean
}

export interface ParsedTable {
  root: Element
  colMeta: ColMetaItem[]
}

export function isTableCell(el: Element): boolean {
  const tag = el.tagName
  if (tag === 'TD') return true
  const role = el.getAttribute('role')
  return role === 'gridcell' || role === 'cell'
}

function isTableHeaderCell(el: Element): boolean {
  return el.tagName === 'TH' || el.getAttribute('role') === 'columnheader'
}

function isRowSelectionCheckbox(el: Element): boolean {
  if (
    el.closest('.el-switch, .ant-switch, [role="switch"], .layui-form-switch') ||
    el.getAttribute('role') === 'switch' ||
    el.getAttribute('lay-skin') === 'switch'
  ) {
    return false
  }
  return true
}

function isRowChecked(row: Element, selectionColIndex: number): boolean {
  if (row.getAttribute('aria-selected') === 'true') return true
  if (row.classList.contains('ant-table-row-selected') || row.classList.contains('is-selected')) {
    return true
  }

  const cells = directChildren(row, isTableCell)
  const candidateContainers: Element[] = []
  if (selectionColIndex >= 0 && selectionColIndex < cells.length) {
    candidateContainers.push(cells[selectionColIndex])
  } else {
    const specialCell = row.querySelector(
      '.el-table-column--selection, .ant-table-selection-column, .layui-table-col-special',
    )
    if (specialCell) {
      candidateContainers.push(specialCell)
    } else if (cells.length > 0) {
      const firstCell = cells[0]
      const hasCheckbox = firstCell.querySelector(
        'input[type="checkbox"], .el-checkbox, .ant-checkbox, .layui-form-checkbox, [role="checkbox"]',
      )
      if (hasCheckbox && isRowSelectionCheckbox(hasCheckbox)) {
        candidateContainers.push(firstCell)
      }
    }
  }

  for (const cell of candidateContainers) {
    const nativeChecked = cell.querySelector('input[type="checkbox"]:checked, input[type="radio"]:checked')
    if (nativeChecked && isRowSelectionCheckbox(nativeChecked)) return true
    const customChecked = cell.querySelector(
      '.el-checkbox.is-checked, .el-radio.is-checked, .ant-checkbox-checked, .ant-radio-checked, .layui-form-checked, .layui-form-radioed, [role="checkbox"][aria-checked="true"]',
    )
    if (customChecked && isRowSelectionCheckbox(customChecked)) return true
  }

  return false
}

function isDataTableElement(table: Element): boolean {
  if (
    table.classList.contains('layui-table') ||
    table.getAttribute('role') === 'table' ||
    table.getAttribute('role') === 'grid'
  ) {
    return true
  }
  if (table.closest('.el-table, .ant-table, .layui-table-view')) {
    return true
  }
  const thead = directChildren(table, (c) => c.tagName === 'THEAD')[0]
  if (thead && thead.querySelector('th')) return true

  const firstRow = table.querySelector('tr')
  if (!firstRow) return false
  const ths = directChildren(firstRow, (c) => c.tagName === 'TH')
  const tds = directChildren(firstRow, (c) => c.tagName === 'TD')
  return ths.length >= 2 && tds.length === 0
}

function isFixedCloneWrapper(el: Element): boolean {
  return Boolean(
    el.closest(
      '.el-table__fixed, .el-table__fixed-right, .layui-table-fixed, .layui-table-fixed-l, .layui-table-fixed-r',
    ),
  )
}

function extractCellDisplayValue(
  cell: Element,
  budget: ScanBudget,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): string {
  const switchEl = cell.querySelector('.el-switch, .ant-switch, [role="switch"], .layui-form-switch')
  if (switchEl && isVisibleInScope(switchEl, cell, exclude, win, hasRealLayout)) {
    const on =
      switchEl.classList.contains('is-checked') ||
      switchEl.classList.contains('ant-switch-checked') ||
      switchEl.classList.contains('layui-form-onswitch') ||
      switchEl.getAttribute('aria-checked') === 'true' ||
      Boolean(cell.querySelector('input[type="checkbox"]:checked'))
    return on ? '开启' : '关闭'
  }

  const inlineInput = cell.querySelector('input:not([type="checkbox"]):not([type="radio"]):not([type="hidden"]), textarea') as
    | HTMLInputElement
    | HTMLTextAreaElement
    | null
  if (inlineInput && isVisibleInScope(inlineInput, cell, exclude, win, hasRealLayout) && !isSensitiveFieldControl(inlineInput, '')) {
    const val = redactSensitiveText(inlineInput.value || '')
    if (val) return val
  }

  const inlineSelect = cell.querySelector('select') as HTMLSelectElement | null
  if (inlineSelect && isVisibleInScope(inlineSelect, cell, exclude, win, hasRealLayout) && !isSensitiveFieldControl(inlineSelect, '') && inlineSelect.selectedIndex >= 0) {
    const opt = inlineSelect.options[inlineSelect.selectedIndex]
    const val = opt && !opt.hidden && !hasPrivateMarker(opt) && !safeExclude(opt, exclude)
      ? redactSensitiveText(opt.textContent || '') : ''
    if (val) return val
  }

  return redactSensitiveText(
    extractSafeText(cell, budget, exclude, win, hasRealLayout, {
      maxChars: 200,
    }),
  )
}

export function parseTablesAndListsFromCatalog(
  catalog: ScopedCatalog,
  win: Window,
  exclude: (el: Element) => boolean,
  hasRealLayout: boolean,
  budget: ScanBudget,
  details: boolean,
): {
  tables: ParsedTable[]
  columns: string[]
  selectedCount: number
  selectedRows: string[]
  visibleRows: string[]
} {
  const claimedRoots: Element[] = []
  const tableUnits: Array<{
    root: Element
    headerRow: Element | null
    bodyRows: Element[]
  }> = []
  const textBudget: ScanBudget = { remaining: 1600, truncated: false }

  // Bound layout reads separately, since table libraries render large cloned row lists.
  let remainingRows = 200
  const boundedRows = (rows: NodeListOf<Element>) => {
    const limit = Math.min(rows.length, remainingRows)
    if (limit < rows.length) budget.truncated = true
    remainingRows -= limit
    return Array.from({ length: limit }, (_, i) => rows[i])
  }
  for (const fw of catalog.frameworkTables) {
    if (claimedRoots.some((c) => c.contains(fw))) continue
    claimedRoots.push(fw)

    const headerRows = Array.from(fw.querySelectorAll('thead tr, [role="row"]')).filter(
      (tr) =>
        !isFixedCloneWrapper(tr) &&
        hasDirectChild(tr, isTableHeaderCell) &&
        isVisibleInScope(tr, fw, exclude, win, hasRealLayout),
    )
    const headerRow = headerRows.length > 0 ? headerRows[headerRows.length - 1] : null

    const bodyRows = boundedRows(fw.querySelectorAll('tbody tr, .el-table__row, .ant-table-row')).filter((tr) => {
      if (isFixedCloneWrapper(tr)) return false
      if (tr === headerRow) return false
      if (
        tr.classList.contains('ant-table-measure-row') ||
        tr.classList.contains('ant-table-placeholder') ||
        tr.classList.contains('el-table__empty-block')
      ) {
        return false
      }
      if (tr.closest('thead, tfoot, .el-table__footer-wrapper')) return false
      return isVisibleInScope(tr, fw, exclude, win, hasRealLayout)
    })

    tableUnits.push({ root: fw, headerRow, bodyRows })
  }

  for (const tbl of catalog.nativeTables) {
    if (claimedRoots.some((c) => c.contains(tbl))) continue
    if (!isDataTableElement(tbl)) continue
    claimedRoots.push(tbl)

    const allRows = boundedRows(tbl.querySelectorAll('tr, [role="row"]')).filter(
      (tr) =>
        tr.closest('table, [role="table"], [role="grid"]') === tbl &&
        !tr.closest('tfoot') &&
        isVisibleInScope(tr, tbl, exclude, win, hasRealLayout),
    )

    let headerRow: Element | null = null
    const bodyRows: Element[] = []
    for (const tr of allRows) {
      if (
        !headerRow &&
        (tr.closest('thead') ||
          (hasDirectChild(tr, isTableHeaderCell) && !hasDirectChild(tr, isTableCell)))
      ) {
        headerRow = tr
      } else if (!tr.closest('thead')) {
        bodyRows.push(tr)
      }
    }
    tableUnits.push({ root: tbl, headerRow, bodyRows })
  }

  const parsedTables: ParsedTable[] = []
  const allColumns: string[] = []
  const seenColumns = new Set<string>()
  let totalSelectedCount = 0
  const allSelectedRows: string[] = []
  const allVisibleRows: string[] = []

  for (const unit of tableUnits) {
    const colMeta: ColMetaItem[] = []
    let selectionColIndex = -1

    if (unit.headerRow) {
      const ths = directChildren(unit.headerRow, isTableHeaderCell)
      for (const th of ths) {
        if (colMeta.length >= MAX_COLUMNS) { budget.truncated = true; break }
        if (hasPrivateMarker(th) || safeExclude(th, exclude) || !isElementSelfVisible(th, win, hasRealLayout)) {
          colMeta.push({ label: '', isSelection: false, isAction: false, isSensitive: true })
          continue
        }
        const colspan = Math.min(MAX_COLUMNS, Math.max(1, Number.parseInt(th.getAttribute('colspan') || '1', 10) || 1))
        const rawLabel = cleanFieldLabelText(
          extractSafeText(th, textBudget, exclude, win, hasRealLayout, {
            maxChars: 120,
            skipElement: (child) =>
              child.classList.contains('caret-wrapper') ||
              child.classList.contains('ant-table-column-sorter') ||
              child.classList.contains('layui-table-sort') ||
              child.tagName === 'INPUT',
          }),
        )
        const isSelection =
          !rawLabel &&
          Boolean(
            th.classList.contains('el-table-column--selection') ||
              th.classList.contains('ant-table-selection-column') ||
              th.classList.contains('layui-table-col-special') ||
              th.querySelector('input[type="checkbox"], .el-checkbox, .ant-checkbox, .layui-form-checkbox, [role="checkbox"]'),
          )

        if (isSelection && selectionColIndex === -1) {
          selectionColIndex = colMeta.length
        }

        const isAction = Boolean(rawLabel && ACTION_COL_RE.test(rawLabel))
        const isSensitive = Boolean(rawLabel && matchesSensitiveDescriptor(rawLabel))
        const clampedLabel = rawLabel ? clampSummary(rawLabel) : ''

        if (clampedLabel && !isSelection && !isSensitive) {
          if (!seenColumns.has(clampedLabel)) {
            if (allColumns.length < MAX_COLUMNS) {
              seenColumns.add(clampedLabel)
              allColumns.push(clampedLabel)
            } else {
              budget.truncated = true
            }
          }
        }

        for (let span = 0; span < colspan; span += 1) {
          colMeta.push({ label: clampedLabel, isSelection, isAction, isSensitive })
        }
      }
    }

    for (const row of unit.bodyRows) {
      const cells = directChildren(row, isTableCell)
      if (cells.length === 0) continue

      if (cells.length === 1) {
        const singleText = extractSafeText(cells[0], textBudget, exclude, win, hasRealLayout, { maxChars: 80 })
        if (EMPTY_ROW_TEXT_RE.test(singleText) || cells[0].querySelector('.el-empty, .ant-empty, .layui-none')) {
          continue
        }
      }

      const checked = isRowChecked(row, selectionColIndex)
      if (checked) {
        totalSelectedCount += 1
      }

      if (details) {
        const needVisible = allVisibleRows.length < MAX_VISIBLE_ROWS
        const needSelected = checked && allSelectedRows.length < MAX_SELECTED_ROWS
        if (!needVisible && !needSelected) {
          if (allVisibleRows.length >= MAX_VISIBLE_ROWS || (checked && allSelectedRows.length >= MAX_SELECTED_ROWS)) {
            budget.truncated = true
          }
          continue
        }

        const pairs: string[] = []
        for (let idx = 0; idx < cells.length; idx += 1) {
          const cell = cells[idx]
          if (idx >= MAX_COLUMNS) { budget.truncated = true; break }
          if (!isVisibleInScope(cell, row, exclude, win, hasRealLayout)) continue
          const meta = colMeta[idx]
          if (meta?.isSelection || meta?.isAction || meta?.isSensitive) continue
          if (
            idx === 0 &&
            !meta?.label &&
            (cell.classList.contains('el-table-column--selection') ||
              cell.classList.contains('ant-table-selection-column') ||
              cell.classList.contains('layui-table-col-special'))
          ) {
            continue
          }

          const cellValue = extractCellDisplayValue(cell, textBudget, exclude, win, hasRealLayout)
          if (!cellValue) continue
          const colLabel = meta?.label || `列${idx + 1}`
          pairs.push(`${colLabel}: ${cellValue}`)
        }

        if (pairs.length > 0) {
          const rowSummary = clampDetail(pairs.join(' | '))
          if (needVisible) {
            allVisibleRows.push(rowSummary)
          } else {
            budget.truncated = true
          }
          if (checked) {
            if (needSelected) {
              allSelectedRows.push(rowSummary)
            } else {
              budget.truncated = true
            }
          }
        }
      }
    }

    parsedTables.push({ root: unit.root, colMeta })
  }

  // Selectable lists (.ant-list, [role="listbox"])
  for (const list of catalog.lists) {
    if (claimedRoots.some((c) => c.contains(list))) continue
    if (list.closest('.el-select-dropdown, .ant-select-dropdown')) continue

    const items = boundedRows(list.querySelectorAll('.ant-list-item, [role="option"]')).filter((item) =>
      isVisibleInScope(item, list, exclude, win, hasRealLayout),
    )

    for (const item of items) {
      const itemSelected =
        item.getAttribute('aria-selected') === 'true' ||
        item.classList.contains('is-selected') ||
        Boolean(
          item.querySelector(
            'input[type="checkbox"]:checked, .el-checkbox.is-checked, .ant-checkbox-checked, .layui-form-checked',
          ),
        )
      if (itemSelected) {
        totalSelectedCount += 1
      }
      if (details) {
        const text = clampDetail(
          extractSafeText(item, textBudget, exclude, win, hasRealLayout, {
            maxChars: 260,
            skipElement: (child) => child.tagName === 'BUTTON' || child.classList.contains('ant-list-item-action'),
          }),
        )
        if (!text || EMPTY_ROW_TEXT_RE.test(text)) continue
        if (allVisibleRows.length < MAX_VISIBLE_ROWS) {
          allVisibleRows.push(text)
        } else {
          budget.truncated = true
        }
        if (itemSelected) {
          if (allSelectedRows.length < MAX_SELECTED_ROWS) {
            allSelectedRows.push(text)
          } else {
            budget.truncated = true
          }
        }
      }
    }
  }

  return {
    tables: parsedTables,
    columns: allColumns,
    selectedCount: totalSelectedCount,
    selectedRows: allSelectedRows,
    visibleRows: allVisibleRows,
  }
}

export function resolveTableColumnNameForCell(
  target: Element,
  exclude: (el: Element) => boolean,
  win: Window,
  hasRealLayout: boolean,
): string | null {
  const row = target.closest('tr, [role="row"]')
  if (!row) return null

  const fwTable = row.closest('.el-table, .ant-table, .layui-table-view')
  const tableUnit = fwTable || row.closest('table, [role="table"], [role="grid"]')
  if (!tableUnit) return null
  if (!fwTable && tableUnit.tagName === 'TABLE' && !isDataTableElement(tableUnit)) return null

  // Header click itself
  const th = target.closest('th, [role="columnheader"]')
  if (th && tableUnit.contains(th)) {
    const budget: ScanBudget = { remaining: 60, truncated: false }
    const colText = cleanFieldLabelText(
      extractSafeText(th, budget, exclude, win, hasRealLayout, {
        maxChars: 80,
        skipElement: (c) => c.tagName === 'INPUT',
      }),
    )
    if (colText && matchesSensitiveDescriptor(colText)) return ''
    return colText || '表格列'
  }

  // Body row interaction: MUST return column name, never cell value
  const cell = target.closest('td, [role="gridcell"], [role="cell"]')
  if (!cell || !row.contains(cell)) return '表格行'

  const rowCells = directChildren(row, isTableCell)
  const colIndex = rowCells.indexOf(cell)
  if (colIndex < 0) return '表格行'

  const headerRows = Array.from(tableUnit.querySelectorAll('thead tr, tr, [role="row"]')).filter(
    (tr) => !isFixedCloneWrapper(tr) && hasDirectChild(tr, isTableHeaderCell),
  )
  const headerRow = headerRows.length > 0 ? headerRows[headerRows.length - 1] : null
  if (headerRow) {
    const ths = directChildren(headerRow, isTableHeaderCell)
    let cursor = 0
    for (const headerCell of ths) {
      const span = Math.max(1, Number.parseInt(headerCell.getAttribute('colspan') || '1', 10) || 1)
      if (colIndex >= cursor && colIndex < cursor + span) {
        const budget: ScanBudget = { remaining: 60, truncated: false }
        const colName = cleanFieldLabelText(
          extractSafeText(headerCell, budget, exclude, win, hasRealLayout, {
            maxChars: 80,
            skipElement: (c) => c.tagName === 'INPUT',
          }),
        )
        if (colName && matchesSensitiveDescriptor(colName)) return ''
        if (colName) return colName
        if (
          headerCell.classList.contains('el-table-column--selection') ||
          headerCell.classList.contains('ant-table-selection-column') ||
          headerCell.querySelector('input[type="checkbox"], .el-checkbox, .ant-checkbox')
        ) {
          return '行选择'
        }
        return `列${colIndex + 1}`
      }
      cursor += span
    }
  }

  return `列${colIndex + 1}`
}
