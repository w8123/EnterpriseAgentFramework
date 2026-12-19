import { strFromU8, strToU8, unzipSync, zipSync } from 'fflate'

export const MAX_PERSONNEL_IMPORT_ROWS = 500
export const MAX_XLSX_FILE_BYTES = 2 * 1024 * 1024
export const MAX_UNCOMPRESSED_BYTES = 5 * 1024 * 1024
export const MAX_SINGLE_XML_BYTES = 4 * 1024 * 1024
export const MAX_ZIP_ENTRIES = 128
export const MAX_COMPRESSION_RATIO = 500
export const MAX_SHEET_COLUMNS = 64
export const MAX_RAW_XML_ROWS = 5000
export const MAX_SHARED_STRINGS = 10000
export const PERSONNEL_TEMPLATE_FILENAME = 'ReachAI-人员导入模板.xlsx'

export type PersonnelFieldKey = 'employeeNo' | 'name' | 'orgPath' | 'position' | 'team'

export interface PersonnelImportRowInput {
  employeeNo: string
  name: string
  orgPath: string
  position: string
  team: string
}

export type PersonnelImportAction = 'CREATE' | 'UPDATE' | 'SKIP' | 'ERROR'

export interface PersonnelImportPreviewRow {
  employeeNo: string
  name: string
  action: PersonnelImportAction
  message: string
}

export interface PersonnelImportResult {
  rows: PersonnelImportPreviewRow[]
  revision: string
}

export type PersonnelColumnMapping = Record<PersonnelFieldKey, number>

export interface PersonnelFieldDefinition {
  key: PersonnelFieldKey
  label: string
  required: boolean
  hint: string
  width: number
  aliases: readonly string[]
}

export interface ParsedPersonnelDataRow {
  /** 原始 Excel 行号（1-based） */
  rowNumber: number
  cells: string[]
}

export interface ParsedPersonnelSheet {
  fileName: string
  sheetName: string
  headers: string[]
  rows: ParsedPersonnelDataRow[]
}

export interface PersonnelRowValidationIssue {
  rowNumber: number
  employeeNo: string
  name: string
  field: PersonnelFieldKey
  message: string
}

export interface PersonnelValidationSummary {
  mappingErrors: string[]
  rowIssues: PersonnelRowValidationIssue[]
  rows: PersonnelImportRowInput[]
  valid: boolean
}

export const PERSONNEL_FIELDS: readonly PersonnelFieldDefinition[] = [
  {
    key: 'employeeNo',
    label: '工号',
    required: true,
    hint: '企业唯一工号，必填',
    width: 18,
    aliases: [
      '工号',
      '员工工号',
      '人员工号',
      '员工编号',
      '人员编号',
      '编号',
      'employeeno',
      'employeeid',
      'empno',
      'jobno',
      'staffno',
      'workno',
    ],
  },
  {
    key: 'name',
    label: '姓名',
    required: true,
    hint: '人员姓名，必填',
    width: 18,
    aliases: [
      '姓名',
      '员工姓名',
      '人员姓名',
      '显示名',
      '名称',
      'name',
      'fullname',
      'displayname',
      'realname',
    ],
  },
  {
    key: 'orgPath',
    label: '组织路径',
    required: false,
    hint: '多级组织以 / 分隔，留空保留已有任职',
    width: 34,
    aliases: [
      '组织路径',
      '部门路径',
      '组织架构',
      '所属组织',
      '组织',
      '主部门',
      '所属部门',
      '部门',
      'orgpath',
      'deptpath',
      'department',
      'dept',
      'org',
    ],
  },
  {
    key: 'position',
    label: '岗位',
    required: false,
    hint: '单个岗位名称，留空保留已有任职',
    width: 22,
    aliases: [
      '岗位',
      '主岗位',
      '担任岗位',
      '岗位名称',
      '职位',
      '职务',
      'position',
      'job',
      'jobtitle',
      'title',
      'post',
    ],
  },
  {
    key: 'team',
    label: '团队',
    required: false,
    hint: '单个团队名称，留空保留已有任职',
    width: 22,
    aliases: [
      '团队',
      '所属团队',
      '所在团队',
      '团队名称',
      '协作团队',
      '项目团队',
      'team',
      'teamname',
    ],
  },
] as const

export const PERSONNEL_TEMPLATE_HEADERS: readonly string[] = PERSONNEL_FIELDS.map(
  (field) => field.label,
)

const OOXML_NS = 'http://schemas.openxmlformats.org/'
const SPREADSHEET_MAIN_NS = `${OOXML_NS}spreadsheetml/2006/main`
const OFFICE_REL_NS = `${OOXML_NS}officeDocument/2006/relationships`
const PACKAGE_REL_NS = `${OOXML_NS}package/2006/relationships`
const CONTENT_TYPES_NS = `${OOXML_NS}package/2006/content-types`
const XLSX_MIME_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'

export function columnIndexToName(index: number): string {
  let n = index
  let name = ''
  while (n >= 0) {
    name = String.fromCharCode((n % 26) + 65) + name
    n = Math.floor(n / 26) - 1
  }
  return name
}

export function columnNameToIndex(letters: string): number {
  let value = 0
  const upper = letters.toUpperCase()
  for (let i = 0; i < upper.length; i += 1) {
    const code = upper.charCodeAt(i)
    if (code < 65 || code > 90) return -1
    value = value * 26 + (code - 64)
  }
  return value - 1
}

function escapeXmlText(input: unknown): string {
  return String(input ?? '')
    .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f]/g, '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
}

function escapeXmlAttr(input: unknown): string {
  return escapeXmlText(input).replace(/"/g, '&quot;').replace(/'/g, '&apos;')
}

function encodeXmlPart(body: string): Uint8Array {
  return strToU8(`<?xml version="1.0" encoding="UTF-8" standalone="yes"?>${body}`)
}

function buildStylesXml(): string {
  return (
    `<styleSheet xmlns="${SPREADSHEET_MAIN_NS}">`
    + '<fonts count="2">'
    + '<font><sz val="11"/><name val="Microsoft YaHei"/></font>'
    + '<font><b/><sz val="11"/><color rgb="FF172033"/><name val="Microsoft YaHei"/></font>'
    + '</fonts>'
    + '<fills count="3">'
    + '<fill><patternFill patternType="none"/></fill>'
    + '<fill><patternFill patternType="gray125"/></fill>'
    + '<fill><patternFill patternType="solid"><fgColor rgb="FFEEF2FA"/></patternFill></fill>'
    + '</fills>'
    + '<borders count="2">'
    + '<border><left/><right/><top/><bottom/><diagonal/></border>'
    + '<border>'
    + '<left style="thin"><color rgb="FFD8E0EE"/></left>'
    + '<right style="thin"><color rgb="FFD8E0EE"/></right>'
    + '<top style="thin"><color rgb="FFD8E0EE"/></top>'
    + '<bottom style="thin"><color rgb="FFD8E0EE"/></bottom>'
    + '<diagonal/>'
    + '</border>'
    + '</borders>'
    + '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>'
    + '<cellXfs count="3">'
    + '<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>'
    + '<xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>'
    + '<xf numFmtId="49" fontId="1" fillId="2" borderId="1" xfId="0" applyNumberFormat="1" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf>'
    + '</cellXfs>'
    + '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>'
    + '</styleSheet>'
  )
}

export function createPersonnelWorkbookBytes(
  rows: readonly (readonly string[])[] = [PERSONNEL_TEMPLATE_HEADERS],
  sheetName = '人员导入模板',
): Uint8Array {
  const safeRows = rows.length > 0 ? rows : [PERSONNEL_TEMPLATE_HEADERS]
  const colCount = Math.max(
    PERSONNEL_FIELDS.length,
    ...safeRows.map((row) => row.length),
  )
  const colsXml = Array.from({ length: colCount }, (_, index) => {
    const colNumber = index + 1
    const width = PERSONNEL_FIELDS[index]?.width ?? 22
    return `<col min="${colNumber}" max="${colNumber}" width="${width}" style="1" customWidth="1"/>`
  }).join('')

  const rowsXml = safeRows
    .map((row, rowIndex) => {
      const rowNum = rowIndex + 1
      const isHeader = rowIndex === 0
      const rowAttrs = isHeader ? ` r="${rowNum}" ht="26" customHeight="1"` : ` r="${rowNum}"`
      const cellStyle = isHeader ? 2 : 1
      const cellsXml = row
        .map((cellValue, colIndex) => {
          const ref = `${columnIndexToName(colIndex)}${rowNum}`
          const text = escapeXmlText(cellValue)
          const preserve = /^\s|\s$/.test(text) ? ' xml:space="preserve"' : ''
          return `<c r="${ref}" s="${cellStyle}" t="inlineStr"><is><t${preserve}>${text}</t></is></c>`
        })
        .join('')
      return `<row${rowAttrs}>${cellsXml}</row>`
    })
    .join('')

  const safeSheetName = escapeXmlAttr(sheetName.slice(0, 31) || '人员导入模板')

  const files: Record<string, Uint8Array> = {
    '[Content_Types].xml': encodeXmlPart(
      `<Types xmlns="${CONTENT_TYPES_NS}">`
      + '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
      + '<Default Extension="xml" ContentType="application/xml"/>'
      + '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'
      + '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'
      + '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>'
      + '</Types>',
    ),
    '_rels/.rels': encodeXmlPart(
      `<Relationships xmlns="${PACKAGE_REL_NS}">`
      + `<Relationship Id="rId1" Type="${OFFICE_REL_NS}/officeDocument" Target="xl/workbook.xml"/>`
      + '</Relationships>',
    ),
    'xl/_rels/workbook.xml.rels': encodeXmlPart(
      `<Relationships xmlns="${PACKAGE_REL_NS}">`
      + `<Relationship Id="rId1" Type="${OFFICE_REL_NS}/worksheet" Target="worksheets/sheet1.xml"/>`
      + `<Relationship Id="rId2" Type="${OFFICE_REL_NS}/styles" Target="styles.xml"/>`
      + '</Relationships>',
    ),
    'xl/workbook.xml': encodeXmlPart(
      `<workbook xmlns="${SPREADSHEET_MAIN_NS}" xmlns:r="${OFFICE_REL_NS}">`
      + `<sheets><sheet name="${safeSheetName}" sheetId="1" r:id="rId1"/></sheets>`
      + '</workbook>',
    ),
    'xl/styles.xml': encodeXmlPart(buildStylesXml()),
    'xl/worksheets/sheet1.xml': encodeXmlPart(
      `<worksheet xmlns="${SPREADSHEET_MAIN_NS}">`
      + '<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>'
      + `<cols>${colsXml}</cols>`
      + `<sheetData>${rowsXml}</sheetData>`
      + '</worksheet>',
    ),
  }

  return zipSync(files, { level: 6 })
}

export function triggerBinaryDownload(
  data: Uint8Array,
  filename: string,
  mimeType = XLSX_MIME_TYPE,
): void {
  const copy = new Uint8Array(data.byteLength)
  copy.set(data)
  const blob = new Blob([copy], { type: mimeType })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename.endsWith('.xlsx') ? filename : `${filename}.xlsx`
  anchor.rel = 'noopener'
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  setTimeout(() => URL.revokeObjectURL(url), 8000)
}

export function downloadPersonnelTemplate(filename = PERSONNEL_TEMPLATE_FILENAME): void {
  const bytes = createPersonnelWorkbookBytes([PERSONNEL_TEMPLATE_HEADERS], '人员导入模板')
  triggerBinaryDownload(bytes, filename)
}

function normalizeZipEntryPath(name: string): string {
  return name.replace(/\\/g, '/').replace(/^\/+/, '')
}

function assertSafeZipEntry(entry: { name: string; size: number; originalSize: number }): string {
  const normalized = normalizeZipEntryPath(entry.name)
  if (normalized.includes('..')) {
    throw new Error('工作簿压缩包包含非法路径，已拒绝读取。')
  }
  if (!Number.isFinite(entry.originalSize) || entry.originalSize < 0) {
    throw new Error('工作簿压缩头信息异常，已拒绝读取。')
  }
  if (entry.size === 0 && entry.originalSize > 0) {
    throw new Error('工作簿压缩头信息异常，已拒绝读取。')
  }
  if (
    entry.size > 0
    && entry.originalSize > 512 * 1024
    && entry.originalSize / entry.size > MAX_COMPRESSION_RATIO
  ) {
    throw new Error('工作簿解压膨胀比超出安全上限，已拒绝读取。')
  }
  return normalized
}

function parseSafeXml(raw: Uint8Array): Document {
  const xmlText = strFromU8(raw)
  if (!/^\s*</.test(xmlText)) {
    throw new Error('工作簿 XML 内容损坏，请使用标准 Excel 重新保存后再试。')
  }
  if (/<!(?:DOCTYPE|ENTITY)\b/i.test(xmlText)) {
    throw new Error('工作簿包含不受支持的 XML 声明，已拒绝解析。')
  }
  const doc = new DOMParser().parseFromString(xmlText, 'application/xml')
  if (
    !doc.documentElement
    || doc.documentElement.localName === 'parsererror'
    || doc.getElementsByTagName('parsererror').length > 0
    || doc.querySelector('parsererror')
  ) {
    throw new Error('工作簿 XML 内容损坏，请使用标准 Excel 重新保存后再试。')
  }
  return doc
}

function elementsByLocalName(root: Document | Element | null, localName: string): Element[] {
  if (!root) return []
  const byNs = root.getElementsByTagNameNS('*', localName)
  if (byNs && byNs.length > 0) return Array.from(byNs)
  return Array.from(root.getElementsByTagName(localName))
}

function hasPhoneticAncestor(node: Element, boundary: Element): boolean {
  let current: Element | null = node.parentElement
  while (current && current !== boundary) {
    const tag = current.localName || current.tagName.split(':').pop() || ''
    if (tag === 'rPh' || tag === 'phoneticPr') return true
    current = current.parentElement
  }
  return false
}

function extractRichTextContainer(container: Element | undefined): string {
  if (!container) return ''
  const textNodes = elementsByLocalName(container, 't').filter(
    (node) => !hasPhoneticAncestor(node, container),
  )
  if (textNodes.length === 0) return container.textContent ?? ''
  return textNodes.map((node) => node.textContent ?? '').join('')
}

function normalizeCellText(value: string): string {
  return value.replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/[\r\n\t]+/g, ' ').trim()
}

function resolveFirstSheetMeta(
  workbookRaw: Uint8Array | undefined,
  relsRaw: Uint8Array | undefined,
): { sheetName: string; sheetPath: string } {
  const fallback = { sheetName: 'Sheet1', sheetPath: 'xl/worksheets/sheet1.xml' }
  if (!workbookRaw) return fallback

  const workbookDoc = parseSafeXml(workbookRaw)
  const firstSheet = elementsByLocalName(workbookDoc, 'sheet')[0]
  if (!firstSheet) return fallback

  const sheetName = firstSheet.getAttribute('name')?.trim() || 'Sheet1'
  const relId =
    firstSheet.getAttribute('r:id')
    || firstSheet.getAttributeNS(OFFICE_REL_NS, 'id')
    || firstSheet.getAttribute('id')
    || ''
  if (!relId || !relsRaw) {
    return { sheetName, sheetPath: fallback.sheetPath }
  }

  const relsDoc = parseSafeXml(relsRaw)
  const relEl = elementsByLocalName(relsDoc, 'Relationship').find(
    (item) => item.getAttribute('Id') === relId,
  )
  const rawTarget = relEl?.getAttribute('Target')?.trim()
  if (!rawTarget) {
    return { sheetName, sheetPath: fallback.sheetPath }
  }

  const cleanedTarget = normalizeZipEntryPath(rawTarget)
  const sheetPath = cleanedTarget.toLowerCase().startsWith('xl/')
    ? cleanedTarget
    : `xl/${cleanedTarget}`
  if (sheetPath.includes('..') || !/^xl\/worksheets\/[^/]+\.xml$/i.test(sheetPath)) {
    throw new Error('工作簿第一张工作表路径异常，无法安全读取。')
  }
  return { sheetName, sheetPath }
}

function findExtractedEntry(
  files: Record<string, Uint8Array>,
  expectedLowerPath: string,
): Uint8Array | undefined {
  for (const [key, value] of Object.entries(files)) {
    if (normalizeZipEntryPath(key).toLowerCase() === expectedLowerPath) {
      return value
    }
  }
  return undefined
}

export function parsePersonnelExcelBytes(
  bytes: Uint8Array,
  fileName = 'personnel.xlsx',
): ParsedPersonnelSheet {
  if (!/\.xlsx$/i.test(fileName.trim())) {
    throw new Error('请选择 .xlsx 格式的 Excel 文件（不支持直接修改 .xls 或 .csv 后缀名）。')
  }
  if (!bytes || bytes.byteLength === 0) {
    throw new Error('所选文件为空，请上传包含表头和人员数据的 .xlsx 文件。')
  }
  if (bytes.byteLength > MAX_XLSX_FILE_BYTES) {
    throw new Error('文件大小不能超过 2 MB，请精简无关工作表或拆分文件后重试。')
  }
  if (bytes.byteLength < 4 || bytes[0] !== 0x50 || bytes[1] !== 0x4b) {
    throw new Error('文件不是有效的 .xlsx 工作簿，请使用 Excel 另存为 .xlsx 格式后再上传。')
  }

  let entryCount = 0
  let metaBytes = 0
  let metaFiles: Record<string, Uint8Array>
  try {
    metaFiles = unzipSync(bytes, {
      filter: (entry) => {
        entryCount += 1
        if (entryCount > MAX_ZIP_ENTRIES) {
          throw new Error('工作簿结构过于复杂（压缩条目过多），请使用下载的标准模板。')
        }
        const normalized = assertSafeZipEntry(entry)
        const lower = normalized.toLowerCase()
        if (lower !== 'xl/workbook.xml' && lower !== 'xl/_rels/workbook.xml.rels') {
          return false
        }
        if (entry.originalSize > 256 * 1024 || (metaBytes += entry.originalSize) > 512 * 1024) {
          throw new Error('工作簿目录元数据过大，请使用精简的标准模板。')
        }
        return true
      },
    })
  } catch (error) {
    if (error instanceof Error && /工作簿/.test(error.message)) throw error
    throw new Error('无法解压 .xlsx 文件，请确认文件未加密且未损坏。')
  }

  const { sheetName, sheetPath } = resolveFirstSheetMeta(
    findExtractedEntry(metaFiles, 'xl/workbook.xml'),
    findExtractedEntry(metaFiles, 'xl/_rels/workbook.xml.rels'),
  )
  const targetSheetLower = sheetPath.toLowerCase()
  const fallbackSheetLower = 'xl/worksheets/sheet1.xml'

  let declaredUncompressed = 0
  let contentFiles: Record<string, Uint8Array>
  try {
    contentFiles = unzipSync(bytes, {
      filter: (entry) => {
        const normalized = assertSafeZipEntry(entry)
        const lower = normalized.toLowerCase()
        const isTarget =
          lower === 'xl/sharedstrings.xml'
          || lower === targetSheetLower
          || (targetSheetLower !== fallbackSheetLower && lower === fallbackSheetLower)
        if (!isTarget) return false
        if (entry.originalSize > MAX_SINGLE_XML_BYTES) {
          throw new Error('工作表解压体积过大，请删除多余空白行列或拆分后重试。')
        }
        declaredUncompressed += entry.originalSize
        if (declaredUncompressed > MAX_UNCOMPRESSED_BYTES) {
          throw new Error('工作簿解压总大小超出 5 MB 安全上限，请使用精简的导入文件。')
        }
        return true
      },
    })
  } catch (error) {
    if (error instanceof Error && /工作簿|工作表/.test(error.message)) throw error
    throw new Error('读取工作表压缩数据失败，请确认文件未损坏。')
  }

  let actualUncompressed = 0
  for (const buf of Object.values(contentFiles)) {
    actualUncompressed += buf.byteLength
    if (actualUncompressed > MAX_UNCOMPRESSED_BYTES) {
      throw new Error('工作簿实际解压大小超出 5 MB 安全上限，已停止解析。')
    }
  }

  const sheetRaw =
    findExtractedEntry(contentFiles, targetSheetLower)
    ?? findExtractedEntry(contentFiles, fallbackSheetLower)
  if (!sheetRaw) {
    throw new Error('未找到第一张工作表数据，请确认上传的是标准 .xlsx 工作簿。')
  }

  const sharedStringsRaw = findExtractedEntry(contentFiles, 'xl/sharedstrings.xml')
  const sharedStrings: string[] = []
  if (sharedStringsRaw) {
    const sharedDoc = parseSafeXml(sharedStringsRaw)
    const siList = elementsByLocalName(sharedDoc, 'si')
    if (siList.length > MAX_SHARED_STRINGS) {
      throw new Error('工作簿共享文本条目过多，请仅保留待导入人员工作表。')
    }
    for (const si of siList) {
      sharedStrings.push(extractRichTextContainer(si))
    }
  }

  const sheetDoc = parseSafeXml(sheetRaw)
  const rowElements = elementsByLocalName(sheetDoc, 'row')
  if (rowElements.length > MAX_RAW_XML_ROWS) {
    throw new Error(
      `工作表总行数过多（最多支持 ${MAX_PERSONNEL_IMPORT_ROWS} 行人员数据），请删除多余空白行或分批导入。`,
    )
  }

  let headerCells: string[] | null = null
  const dataRows: ParsedPersonnelDataRow[] = []
  let maxColumnCount = 0

  for (let rIdx = 0; rIdx < rowElements.length; rIdx += 1) {
    const rowEl = rowElements[rIdx]!
    const attrRowNumber = Number.parseInt(rowEl.getAttribute('r') || '', 10)
    const rowNumber =
      Number.isFinite(attrRowNumber) && attrRowNumber > 0 ? attrRowNumber : rIdx + 1

    const rowValues: string[] = []
    let nextCol = 0
    const cellElements = elementsByLocalName(rowEl, 'c')
    for (const cellEl of cellElements) {
      const refAttr = cellEl.getAttribute('r') || ''
      const refMatch = /^\$?([A-Za-z]+)\$?\d+$/.exec(refAttr)
      const colIndex = refMatch ? columnNameToIndex(refMatch[1]!) : nextCol
      if (colIndex < 0 || colIndex >= MAX_SHEET_COLUMNS) {
        throw new Error(`工作表列数超出上限（最多支持 ${MAX_SHEET_COLUMNS} 列），请删除无关列后重试。`)
      }
      nextCol = colIndex + 1

      const cellType = cellEl.getAttribute('t')
      const rawV = elementsByLocalName(cellEl, 'v')[0]?.textContent ?? ''
      let rawText = ''
      if (cellType === 's') {
        const strIndex = Number.parseInt(rawV, 10)
        rawText =
          Number.isFinite(strIndex) && strIndex >= 0 && strIndex < sharedStrings.length
            ? (sharedStrings[strIndex] ?? '')
            : ''
      } else if (cellType === 'inlineStr') {
        rawText = extractRichTextContainer(elementsByLocalName(cellEl, 'is')[0])
      } else if (cellType === 'b') {
        rawText = rawV === '1' ? 'TRUE' : 'FALSE'
      } else {
        rawText = rawV
      }

      rowValues[colIndex] = normalizeCellText(rawText)
    }

    const normalizedRow = Array.from(
      { length: rowValues.length },
      (_, idx) => rowValues[idx] ?? '',
    )
    if (!normalizedRow.some(Boolean)) continue

    if (headerCells === null) {
      headerCells = normalizedRow
      maxColumnCount = Math.max(maxColumnCount, normalizedRow.length)
      continue
    }

    if (dataRows.length >= MAX_PERSONNEL_IMPORT_ROWS) {
      throw new Error(
        `单次最多导入 ${MAX_PERSONNEL_IMPORT_ROWS} 行人员数据，请拆分文件后分批导入。`,
      )
    }
    maxColumnCount = Math.max(maxColumnCount, normalizedRow.length)
    dataRows.push({ rowNumber, cells: normalizedRow })
  }

  if (headerCells === null) {
    throw new Error('工作表内容为空，请下载 Excel 模板并填写人员数据后上传。')
  }
  if (dataRows.length === 0) {
    throw new Error(
      `工作表仅包含表头，请填写 1 至 ${MAX_PERSONNEL_IMPORT_ROWS} 行人员数据后再上传。`,
    )
  }

  const paddedHeaders = Array.from(
    { length: maxColumnCount },
    (_, index) => headerCells![index] ?? '',
  )
  const paddedRows = dataRows.map((row) => ({
    rowNumber: row.rowNumber,
    cells: Array.from({ length: maxColumnCount }, (_, index) => row.cells[index] ?? ''),
  }))

  return {
    fileName,
    sheetName,
    headers: paddedHeaders,
    rows: paddedRows,
  }
}

async function readFileAsUint8Array(file: File): Promise<Uint8Array> {
  if (typeof file.arrayBuffer === 'function') {
    return new Uint8Array(await file.arrayBuffer())
  }
  return new Promise<Uint8Array>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      if (reader.result instanceof ArrayBuffer) {
        resolve(new Uint8Array(reader.result))
      } else {
        reject(new Error('无法读取所选文件内容。'))
      }
    }
    reader.onerror = () => reject(new Error('读取文件失败，请重试。'))
    reader.readAsArrayBuffer(file)
  })
}

export async function parsePersonnelExcelFile(file: File | null | undefined): Promise<ParsedPersonnelSheet> {
  if (!file) {
    throw new Error('请选择要导入的 .xlsx 文件。')
  }
  if (!/\.xlsx$/i.test(file.name.trim())) {
    throw new Error('请选择 .xlsx 格式的 Excel 文件（不支持直接修改 .xls 或 .csv 后缀名）。')
  }
  if (file.size <= 0) {
    throw new Error('所选文件为空，请上传包含表头和人员数据的 .xlsx 文件。')
  }
  if (file.size > MAX_XLSX_FILE_BYTES) {
    throw new Error('文件大小不能超过 2 MB，请精简无关工作表或拆分文件后重试。')
  }
  const bytes = await readFileAsUint8Array(file)
  return parsePersonnelExcelBytes(bytes, file.name)
}

function normalizeHeaderToken(header: string): string {
  return header
    .toLowerCase()
    .replace(/（必填）|\(必填\)|（选填）|\(选填\)/g, '')
    .replace(/[\s*_.\-()（）【】[\]]+/g, '')
}

export function createEmptyPersonnelMapping(): PersonnelColumnMapping {
  return {
    employeeNo: -1,
    name: -1,
    orgPath: -1,
    position: -1,
    team: -1,
  }
}

export function autoMatchPersonnelColumns(headers: readonly string[]): PersonnelColumnMapping {
  const mapping = createEmptyPersonnelMapping()
  const normalizedHeaders = headers.map((header) => normalizeHeaderToken(header))
  const usedColumns = new Set<number>()

  for (const field of PERSONNEL_FIELDS) {
    const aliasSet = new Set(field.aliases.map((alias) => normalizeHeaderToken(alias)))
    const exactIndex = normalizedHeaders.findIndex(
      (token, index) => token.length > 0 && !usedColumns.has(index) && aliasSet.has(token),
    )
    if (exactIndex >= 0) {
      mapping[field.key] = exactIndex
      usedColumns.add(exactIndex)
    }
  }

  for (const field of PERSONNEL_FIELDS) {
    if (mapping[field.key] >= 0) continue
    const normalizedAliases = field.aliases.map((alias) => normalizeHeaderToken(alias))
    const fuzzyIndex = normalizedHeaders.findIndex(
      (token, index) =>
        token.length > 0
        && !usedColumns.has(index)
        && normalizedAliases.some((alias) => alias.length >= 2 && token.includes(alias)),
    )
    if (fuzzyIndex >= 0) {
      mapping[field.key] = fuzzyIndex
      usedColumns.add(fuzzyIndex)
    }
  }

  return mapping
}

function readMappedValue(cells: readonly string[], colIndex: number): string {
  if (!Number.isInteger(colIndex) || colIndex < 0 || colIndex >= cells.length) return ''
  return (cells[colIndex] ?? '').trim()
}

export function validateAndBuildPersonnelRows(
  sheetRows: readonly ParsedPersonnelDataRow[],
  mapping: PersonnelColumnMapping,
  columnCount: number,
): PersonnelValidationSummary {
  const mappingErrors: string[] = []
  const rowIssues: PersonnelRowValidationIssue[] = []
  const rows: PersonnelImportRowInput[] = []

  for (const field of PERSONNEL_FIELDS) {
    const colIndex = mapping[field.key]
    if (field.required && (colIndex < 0 || colIndex >= columnCount)) {
      mappingErrors.push(`请选择必填字段「${field.label}」对应的表格列。`)
    } else if (!field.required && colIndex >= columnCount) {
      mappingErrors.push(`字段「${field.label}」所选表格列超出有效范围。`)
    }
  }

  const chosenColumns = new Map<number, string>()
  for (const field of PERSONNEL_FIELDS) {
    const colIndex = mapping[field.key]
    if (colIndex < 0 || colIndex >= columnCount) continue
    const previousLabel = chosenColumns.get(colIndex)
    if (previousLabel) {
      mappingErrors.push(
        `同一表格列（${columnIndexToName(colIndex)} 列）不能同时映射到「${previousLabel}」和「${field.label}」。`,
      )
    } else {
      chosenColumns.set(colIndex, field.label)
    }
  }

  if (sheetRows.length === 0) {
    mappingErrors.push('当前文件中没有可导入的人员数据。')
  } else if (sheetRows.length > MAX_PERSONNEL_IMPORT_ROWS) {
    mappingErrors.push(`单次最多导入 ${MAX_PERSONNEL_IMPORT_ROWS} 行人员数据。`)
  }

  if (mappingErrors.length > 0) {
    return {
      mappingErrors,
      rowIssues,
      rows,
      valid: false,
    }
  }

  const seenEmployeeNos = new Map<string, number>()

  for (const item of sheetRows) {
    const employeeNo = readMappedValue(item.cells, mapping.employeeNo)
    const name = readMappedValue(item.cells, mapping.name)
    const rawOrgPath = readMappedValue(item.cells, mapping.orgPath)
    const position = readMappedValue(item.cells, mapping.position)
    const team = readMappedValue(item.cells, mapping.team)

    if (!employeeNo) {
      rowIssues.push({
        rowNumber: item.rowNumber,
        employeeNo,
        name,
        field: 'employeeNo',
        message: '工号不能为空',
      })
    } else if (employeeNo.length > 64) {
      rowIssues.push({
        rowNumber: item.rowNumber,
        employeeNo,
        name,
        field: 'employeeNo',
        message: '工号长度不能超过 64 个字符',
      })
    } else if (/[\s/,，;；、|\\]/.test(employeeNo)) {
      rowIssues.push({
        rowNumber: item.rowNumber,
        employeeNo,
        name,
        field: 'employeeNo',
        message: '工号格式不正确，不能包含空格或分隔符',
      })
    } else {
      const firstRow = seenEmployeeNos.get(employeeNo)
      if (firstRow !== undefined) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'employeeNo',
          message: `工号「${employeeNo}」在文件中重复（首次见于第 ${firstRow} 行）`,
        })
      } else {
        seenEmployeeNos.set(employeeNo, item.rowNumber)
      }
    }

    if (!name) {
      rowIssues.push({
        rowNumber: item.rowNumber,
        employeeNo,
        name,
        field: 'name',
        message: '姓名不能为空',
      })
    } else if (name.length > 64) {
      rowIssues.push({
        rowNumber: item.rowNumber,
        employeeNo,
        name,
        field: 'name',
        message: '姓名长度不能超过 64 个字符',
      })
    }

    let orgPath = ''
    if (rawOrgPath) {
      if (/[,，;；、|\\]/.test(rawOrgPath)) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'orgPath',
          message: '组织路径仅支持单条路径，多级组织请使用 / 分隔',
        })
        orgPath = rawOrgPath
      } else {
        const segments = rawOrgPath.split('/').map((segment) => segment.trim())
        if (segments.some((segment) => !segment)) {
          rowIssues.push({
            rowNumber: item.rowNumber,
            employeeNo,
            name,
            field: 'orgPath',
            message: '组织路径以 / 分隔，各级组织名称不能为空',
          })
          orgPath = rawOrgPath
        } else {
          orgPath = segments.join('/')
          if (orgPath.length > 255) {
            rowIssues.push({
              rowNumber: item.rowNumber,
              employeeNo,
              name,
              field: 'orgPath',
              message: '组织路径长度不能超过 255 个字符',
            })
          }
        }
      }
    }

    if (position) {
      if (/[,，;；、|/\\]/.test(position)) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'position',
          message: '岗位仅支持单个值，请勿填写多个岗位或分隔符',
        })
      } else if (position.length > 64) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'position',
          message: '岗位长度不能超过 64 个字符',
        })
      }
    }

    if (team) {
      if (/[,，;；、|/\\]/.test(team)) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'team',
          message: '团队仅支持单个值，请勿填写多个团队或分隔符',
        })
      } else if (team.length > 64) {
        rowIssues.push({
          rowNumber: item.rowNumber,
          employeeNo,
          name,
          field: 'team',
          message: '团队长度不能超过 64 个字符',
        })
      }
    }

    rows.push({
      employeeNo,
      name,
      orgPath,
      position,
      team,
    })
  }

  return {
    mappingErrors,
    rowIssues,
    rows,
    valid: mappingErrors.length === 0 && rowIssues.length === 0 && rows.length > 0,
  }
}
