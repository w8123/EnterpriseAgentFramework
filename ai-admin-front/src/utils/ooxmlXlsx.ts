const EXCEL_MIME_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
const MAX_EXCEL_CELL_CHARS = 32767
const ZIP_DOS_DATE = ((2026 - 1980) << 9) | (1 << 5) | 1
const ZIP_DOS_TIME = 0

export interface XlsxColumnSpec {
  header: string
  width?: number
}

export interface XlsxSheetSpec {
  name: string
  columns: XlsxColumnSpec[]
  rows: string[][]
}

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256)
  for (let i = 0; i < 256; i++) {
    let c = i
    for (let k = 0; k < 8; k++) {
      c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1)
    }
    table[i] = c >>> 0
  }
  return table
})()

function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff
  for (let i = 0; i < bytes.length; i++) {
    crc = CRC32_TABLE[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8)
  }
  return (crc ^ 0xffffffff) >>> 0
}

function escapeXml(raw: string): string {
  const normalized = raw
    .replace(/\r\n?/g, '\n')
    .replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\ufffe\uffff]/g, '')
    .slice(0, MAX_EXCEL_CELL_CHARS)
  return normalized
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;')
}

function sanitizeSheetName(name: string): string {
  const cleaned = name.replace(/[:\\/?*[\]]/g, '_').trim().slice(0, 31)
  return cleaned || 'Sheet1'
}

function columnLetters(index: number): string {
  let n = index + 1
  let result = ''
  while (n > 0) {
    const rem = (n - 1) % 26
    result = String.fromCharCode(65 + rem) + result
    n = Math.floor((n - 1) / 26)
  }
  return result
}

function buildWorksheetXml(columns: XlsxColumnSpec[], rows: string[][]): string {
  const colCount = Math.max(columns.length, 1)
  const totalRows = rows.length + 1
  const lastCol = columnLetters(colCount - 1)

  const colsXml = columns.length > 0
    ? `<cols>${columns.map((col, idx) => {
      const width = col.width && col.width > 0 ? col.width : 16
      return `<col min="${idx + 1}" max="${idx + 1}" width="${width}" customWidth="1"/>`
    }).join('')}</cols>`
    : ''

  const allRows: { rowNumber: number; style: number; cells: string[] }[] = [
    { rowNumber: 1, style: 1, cells: columns.map((c) => c.header) },
    ...rows.map((cells, idx) => ({ rowNumber: idx + 2, style: 0, cells })),
  ]

  const rowsXml = allRows.map(({ rowNumber, style, cells }) => {
    const cellsXml = cells.map((value, colIdx) => {
      const ref = `${columnLetters(colIdx)}${rowNumber}`
      return `<c r="${ref}" t="inlineStr" s="${style}"><is><t xml:space="preserve">${escapeXml(value ?? '')}</t></is></c>`
    }).join('')
    return `<row r="${rowNumber}">${cellsXml}</row>`
  }).join('')

  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">`
    + `<dimension ref="A1:${lastCol}${totalRows}"/>`
    + `<sheetViews><sheetView workbookViewId="0"/></sheetViews>`
    + `<sheetFormatPr defaultRowHeight="18"/>`
    + colsXml
    + `<sheetData>${rowsXml}</sheetData>`
    + `</worksheet>`
}

function buildContentTypesXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">`
    + `<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>`
    + `<Default Extension="xml" ContentType="application/xml"/>`
    + `<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>`
    + `<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>`
    + `<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>`
    + `</Types>`
}

function buildRootRelsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">`
    + `<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>`
    + `</Relationships>`
}

function buildWorkbookXml(sheetName: string): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">`
    + `<sheets><sheet name="${escapeXml(sanitizeSheetName(sheetName))}" sheetId="1" r:id="rId1"/></sheets>`
    + `</workbook>`
}

function buildWorkbookRelsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">`
    + `<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>`
    + `<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>`
    + `</Relationships>`
}

function buildStylesXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>`
    + `<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">`
    + `<fonts count="2">`
    + `<font><sz val="11"/><name val="Calibri"/></font>`
    + `<font><b/><sz val="11"/><name val="Calibri"/></font>`
    + `</fonts>`
    + `<fills count="2">`
    + `<fill><patternFill patternType="none"/></fill>`
    + `<fill><patternFill patternType="gray125"/></fill>`
    + `</fills>`
    + `<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>`
    + `<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>`
    + `<cellXfs count="2">`
    + `<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>`
    + `<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center"/></xf>`
    + `</cellXfs>`
    + `</styleSheet>`
}

interface ZipEntry {
  nameBytes: Uint8Array
  dataBytes: Uint8Array
  crc: number
  offset: number
}

function buildZipStore(files: { name: string; content: string }[]): Uint8Array {
  const encoder = new TextEncoder()
  const entries: ZipEntry[] = []
  let offset = 0

  for (const file of files) {
    const nameBytes = encoder.encode(file.name)
    const dataBytes = encoder.encode(file.content)
    entries.push({
      nameBytes,
      dataBytes,
      crc: crc32(dataBytes),
      offset,
    })
    offset += 30 + nameBytes.length + dataBytes.length
  }

  const centralDirStart = offset
  let centralDirSize = 0
  for (const entry of entries) {
    centralDirSize += 46 + entry.nameBytes.length
  }

  const totalSize = centralDirStart + centralDirSize + 22
  const out = new Uint8Array(totalSize)
  const view = new DataView(out.buffer)

  let pos = 0
  for (const entry of entries) {
    view.setUint32(pos, 0x04034b50, true)
    view.setUint16(pos + 4, 20, true)
    view.setUint16(pos + 6, 0x0800, true)
    view.setUint16(pos + 8, 0, true)
    view.setUint16(pos + 10, ZIP_DOS_TIME, true)
    view.setUint16(pos + 12, ZIP_DOS_DATE, true)
    view.setUint32(pos + 14, entry.crc, true)
    view.setUint32(pos + 18, entry.dataBytes.length, true)
    view.setUint32(pos + 22, entry.dataBytes.length, true)
    view.setUint16(pos + 26, entry.nameBytes.length, true)
    view.setUint16(pos + 28, 0, true)
    pos += 30
    out.set(entry.nameBytes, pos)
    pos += entry.nameBytes.length
    out.set(entry.dataBytes, pos)
    pos += entry.dataBytes.length
  }

  for (const entry of entries) {
    view.setUint32(pos, 0x02014b50, true)
    view.setUint16(pos + 4, 20, true)
    view.setUint16(pos + 6, 20, true)
    view.setUint16(pos + 8, 0x0800, true)
    view.setUint16(pos + 10, 0, true)
    view.setUint16(pos + 12, ZIP_DOS_TIME, true)
    view.setUint16(pos + 14, ZIP_DOS_DATE, true)
    view.setUint32(pos + 16, entry.crc, true)
    view.setUint32(pos + 20, entry.dataBytes.length, true)
    view.setUint32(pos + 24, entry.dataBytes.length, true)
    view.setUint16(pos + 28, entry.nameBytes.length, true)
    view.setUint16(pos + 30, 0, true)
    view.setUint16(pos + 32, 0, true)
    view.setUint16(pos + 34, 0, true)
    view.setUint16(pos + 36, 0, true)
    view.setUint32(pos + 38, 0, true)
    view.setUint32(pos + 42, entry.offset, true)
    pos += 46
    out.set(entry.nameBytes, pos)
    pos += entry.nameBytes.length
  }

  view.setUint32(pos, 0x06054b50, true)
  view.setUint16(pos + 4, 0, true)
  view.setUint16(pos + 6, 0, true)
  view.setUint16(pos + 8, entries.length, true)
  view.setUint16(pos + 10, entries.length, true)
  view.setUint32(pos + 12, centralDirSize, true)
  view.setUint32(pos + 16, centralDirStart, true)
  view.setUint16(pos + 20, 0, true)

  return out
}

export function buildSingleSheetXlsxBytes(sheet: XlsxSheetSpec): Uint8Array {
  return buildZipStore([
    { name: '[Content_Types].xml', content: buildContentTypesXml() },
    { name: '_rels/.rels', content: buildRootRelsXml() },
    { name: 'xl/workbook.xml', content: buildWorkbookXml(sheet.name) },
    { name: 'xl/_rels/workbook.xml.rels', content: buildWorkbookRelsXml() },
    { name: 'xl/styles.xml', content: buildStylesXml() },
    { name: 'xl/worksheets/sheet1.xml', content: buildWorksheetXml(sheet.columns, sheet.rows) },
  ])
}

export function triggerXlsxDownload(bytes: Uint8Array, filename: string): void {
  const copy = new Uint8Array(bytes.byteLength)
  copy.set(bytes)
  const blob = new Blob([copy.buffer], { type: EXCEL_MIME_TYPE })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.style.display = 'none'
  document.body.appendChild(anchor)
  try {
    anchor.click()
  } finally {
    anchor.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}
