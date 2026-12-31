import { strFromU8, strToU8, unzipSync, zipSync } from 'fflate'
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  autoMatchPersonnelColumns,
  columnIndexToName,
  columnNameToIndex,
  createPersonnelWorkbookBytes,
  downloadPersonnelTemplate,
  MAX_PERSONNEL_IMPORT_ROWS,
  MAX_SINGLE_XML_BYTES,
  MAX_XLSX_FILE_BYTES,
  MAX_ZIP_ENTRIES,
  parsePersonnelExcelBytes,
  parsePersonnelExcelFile,
  PERSONNEL_TEMPLATE_FILENAME,
  PERSONNEL_TEMPLATE_HEADERS,
  validateAndBuildPersonnelRows,
} from './personnelExcel'

afterEach(() => {
  vi.restoreAllMocks()
  vi.useRealTimers()
})

describe('personnelExcel workbook template and column helpers', () => {
  it('converts single and multi-letter Excel column references accurately', () => {
    expect(columnIndexToName(0)).toBe('A')
    expect(columnIndexToName(25)).toBe('Z')
    expect(columnIndexToName(26)).toBe('AA')
    expect(columnIndexToName(27)).toBe('AB')
    expect(columnNameToIndex('A')).toBe(0)
    expect(columnNameToIndex('Z')).toBe(25)
    expect(columnNameToIndex('AA')).toBe(26)
    expect(columnNameToIndex('ab')).toBe(27)
  })

  it('generates a clean OOXML .xlsx template using 团队 terminology without mock data', () => {
    expect(PERSONNEL_TEMPLATE_HEADERS).toEqual(['工号', '姓名', '组织路径', '岗位', '团队'])
    expect(PERSONNEL_TEMPLATE_HEADERS.join(',')).not.toContain('用户组')
    expect(PERSONNEL_TEMPLATE_HEADERS.join(',')).not.toContain('租户')

    const bytes = createPersonnelWorkbookBytes()
    const entries = unzipSync(bytes)
    expect(Object.keys(entries)).toEqual(
      expect.arrayContaining([
        '[Content_Types].xml',
        '_rels/.rels',
        'xl/workbook.xml',
        'xl/_rels/workbook.xml.rels',
        'xl/styles.xml',
        'xl/worksheets/sheet1.xml',
      ]),
    )

    const sheetXml = strFromU8(entries['xl/worksheets/sheet1.xml']!)
    const stylesXml = strFromU8(entries['xl/styles.xml']!)
    expect(sheetXml).toContain('<pane ySplit="1"')
    expect(sheetXml).toContain('工号')
    expect(sheetXml).toContain('团队')
    expect(sheetXml).not.toContain('用户组')
    expect(stylesXml).toContain('numFmtId="49"')

    expect(() => parsePersonnelExcelBytes(bytes, PERSONNEL_TEMPLATE_FILENAME)).toThrow(
      /仅包含表头/,
    )
  })

  it('triggers browser .xlsx download with the standard filename', () => {
    vi.useFakeTimers()
    const createUrlSpy = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:reachai-template')
    const revokeUrlSpy = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    downloadPersonnelTemplate()

    expect(createUrlSpy).toHaveBeenCalledTimes(1)
    const blobArg = createUrlSpy.mock.calls[0]?.[0]
    expect(blobArg).toBeInstanceOf(Blob)
    expect((blobArg as Blob).type).toBe(
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    )
    expect(clickSpy).toHaveBeenCalledTimes(1)

    vi.advanceTimersByTime(8500)
    expect(revokeUrlSpy).toHaveBeenCalledWith('blob:reachai-template')
  })
})

describe('personnelExcel parsing and security bounds', () => {
  it('round-trips inlineStr workbooks while preserving leading-zero employee numbers and XML entities', () => {
    const bytes = createPersonnelWorkbookBytes([
      PERSONNEL_TEMPLATE_HEADERS,
      ['00108', '陈思雨', '集团总部/信息技术部/研发 & 平台组', '高级工程师', 'AI 平台团队'],
      ['00109', '周建华', '', '', ''],
    ])
    const parsed = parsePersonnelExcelBytes(bytes, 'roster.xlsx')
    expect(parsed.sheetName).toBe('人员导入模板')
    expect(parsed.headers).toEqual(['工号', '姓名', '组织路径', '岗位', '团队'])
    expect(parsed.rows).toEqual([
      {
        rowNumber: 2,
        cells: ['00108', '陈思雨', '集团总部/信息技术部/研发 & 平台组', '高级工程师', 'AI 平台团队'],
      },
      {
        rowNumber: 3,
        cells: ['00109', '周建华', '', '', ''],
      },
    ])
  })

  it('parses sharedStrings, ignores phonetic rPh ruby tags, resolves non-sheet1 targets, and handles AA+ columns', () => {
    const sharedStringsXml = `<?xml version="1.0" encoding="UTF-8"?>
      <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="4" uniqueCount="4">
        <si><t>工号</t></si>
        <si><t>姓名</t></si>
        <si><t>林知夏</t><rPh sb="0" eb="3"><t>LINZHIXIA</t></rPh></si>
        <si><r><t>核心</t></r><r><t>研发团队</t></r></si>
      </sst>`
    const workbookXml = `<?xml version="1.0" encoding="UTF-8"?>
      <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
        <sheets><sheet name="通讯录" sheetId="2" r:id="rIdSheet"/></sheets>
      </workbook>`
    const relsXml = `<?xml version="1.0" encoding="UTF-8"?>
      <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
        <Relationship Id="rIdSheet" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
      </Relationships>`
    const sheet2Xml = `<?xml version="1.0" encoding="UTF-8"?>
      <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
        <sheetData>
          <row r="1">
            <c r="A1" t="s"><v>0</v></c>
            <c r="B1" t="s"><v>1</v></c>
            <c r="AA1" t="inlineStr"><is><t>团队</t></is></c>
          </row>
          <row r="2"><c r="A2" t="inlineStr"><is><t>   </t></is></c></row>
          <row r="5">
            <c r="A5"><v>10240</v></c>
            <c r="B5" t="s"><v>2</v></c>
            <c r="AA5" t="s"><v>3</v></c>
          </row>
        </sheetData>
      </worksheet>`

    const archive = zipSync({
      'xl/sharedStrings.xml': strToU8(sharedStringsXml),
      'xl/workbook.xml': strToU8(workbookXml),
      'xl/_rels/workbook.xml.rels': strToU8(relsXml),
      'xl/worksheets/sheet2.xml': strToU8(sheet2Xml),
    })

    const parsed = parsePersonnelExcelBytes(archive, 'hr.xlsx')
    expect(parsed.sheetName).toBe('通讯录')
    expect(parsed.headers[0]).toBe('工号')
    expect(parsed.headers[1]).toBe('姓名')
    expect(parsed.headers[26]).toBe('团队')
    expect(parsed.rows).toHaveLength(1)
    expect(parsed.rows[0]?.rowNumber).toBe(5)
    expect(parsed.rows[0]?.cells[0]).toBe('10240')
    expect(parsed.rows[0]?.cells[1]).toBe('林知夏')
    expect(parsed.rows[0]?.cells[26]).toBe('核心研发团队')
    const missing = unzipSync(archive)
    missing['xl/worksheets/sheet1.xml'] = missing['xl/worksheets/sheet2.xml']
    delete missing['xl/worksheets/sheet2.xml']
    expect(() => parsePersonnelExcelBytes(zipSync(missing), 'missing.xlsx')).toThrow('未找到第一张工作表数据')
    delete missing['xl/_rels/workbook.xml.rels']
    expect(() => parsePersonnelExcelBytes(zipSync(missing), 'no-rels.xlsx')).toThrow('缺少工作簿或工作表关系')
  })

  it('accepts 500 data rows and rejects 501 data rows', () => {
    const makeRows = (count: number) => [
      PERSONNEL_TEMPLATE_HEADERS,
      ...Array.from({ length: count }, (_, idx) => [
        `E${String(idx + 1).padStart(4, '0')}`,
        `员工${idx + 1}`,
        '集团总部/信息技术部',
        '开发工程师',
        '平台团队',
      ]),
    ]

    const okBytes = createPersonnelWorkbookBytes(makeRows(MAX_PERSONNEL_IMPORT_ROWS))
    const okParsed = parsePersonnelExcelBytes(okBytes, 'max500.xlsx')
    expect(okParsed.rows).toHaveLength(500)

    const tooManyBytes = createPersonnelWorkbookBytes(makeRows(MAX_PERSONNEL_IMPORT_ROWS + 1))
    expect(() => parsePersonnelExcelBytes(tooManyBytes, 'over500.xlsx')).toThrow(/最多导入 500 行/)
  })

  it('rejects wrong extensions, oversized files, non-zip payloads, zip entry bombs, XXE, and oversized XML', async () => {
    await expect(
      parsePersonnelExcelFile(new File(['id,name'], 'roster.csv', { type: 'text/csv' })),
    ).rejects.toThrow(/\.xlsx/)

    expect(() => parsePersonnelExcelBytes(strToU8('not-a-zip'), 'fake.xlsx')).toThrow(
      /不是有效的 \.xlsx/,
    )

    const over2Mb = new Uint8Array(MAX_XLSX_FILE_BYTES + 1)
    over2Mb[0] = 0x50
    over2Mb[1] = 0x4b
    expect(() => parsePersonnelExcelBytes(over2Mb, 'huge.xlsx')).toThrow(/2 MB/)

    const manyEntries: Record<string, Uint8Array> = {}
    for (let i = 0; i <= MAX_ZIP_ENTRIES + 2; i += 1) {
      manyEntries[`extra/f${i}.txt`] = strToU8('x')
    }
    expect(() => parsePersonnelExcelBytes(zipSync(manyEntries), 'entries.xlsx')).toThrow(
      /压缩条目过多/,
    )

    const workbook = unzipSync(createPersonnelWorkbookBytes([PERSONNEL_TEMPLATE_HEADERS]))
    const xxeZip = zipSync({
      ...workbook,
      'xl/worksheets/sheet1.xml': strToU8(
        '<?xml version="1.0"?><!DOCTYPE lolz [<!ENTITY lol "lol">]><worksheet><sheetData/></worksheet>',
      ),
    })
    expect(() => parsePersonnelExcelBytes(xxeZip, 'xxe.xlsx')).toThrow(/不受支持的 XML 声明/)

    const sparseColZip = zipSync({
      ...workbook,
      'xl/worksheets/sheet1.xml': strToU8(
        '<?xml version="1.0"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="XFD1" t="inlineStr"><is><t>工号</t></is></c></row></sheetData></worksheet>',
      ),
    })
    expect(() => parsePersonnelExcelBytes(sparseColZip, 'sparse.xlsx')).toThrow(/列数超出上限/)

    const hugeXmlText =
      '<?xml version="1.0"?><worksheet><sheetData>'
      + ' '.repeat(MAX_SINGLE_XML_BYTES + 1024)
      + '</sheetData></worksheet>'
    const hugeXmlZip = zipSync({
      ...workbook,
      'xl/worksheets/sheet1.xml': strToU8(hugeXmlText),
    })
    expect(() => parsePersonnelExcelBytes(hugeXmlZip, 'xmlbomb.xlsx')).toThrow(/过大|安全上限/)
  })
})

describe('personnelExcel header mapping and field validation', () => {
  it('matches the Control directory length limits and requires an organization for a position', () => {
    const name = '人'.repeat(128)
    const unit = '甲'.repeat(96)
    const path = Array(16).fill(unit).join('/')
    const check = (cells: string[]) => validateAndBuildPersonnelRows(
      [{ rowNumber: 2, cells }], autoMatchPersonnelColumns(PERSONNEL_TEMPLATE_HEADERS), 5,
    )
    expect(check(['A', name, path, unit, unit]).valid).toBe(true)
    for (const cells of [
      ['A', name + '乙', path, unit, unit],
      ['A', name, path + '/甲', unit, unit],
      ['A', name, unit + '乙', unit, unit],
      ['A', name, path, unit + '乙', unit],
      ['A', name, path, unit, unit + '乙'],
      ['A', name, '', unit, unit],
    ]) expect(check(cells).valid).toBe(false)
  })

  it('auto-matches shuffled header aliases and validates required, orgPath, single-value, and blank-retention rules', () => {
    const headers = ['备注', '所属团队', '员工姓名 *', '部门路径', '员工编号', '主岗位']
    const mapping = autoMatchPersonnelColumns(headers)
    expect(mapping).toEqual({
      employeeNo: 4,
      name: 2,
      orgPath: 3,
      position: 5,
      team: 1,
    })

    const summary = validateAndBuildPersonnelRows(
      [
        {
          rowNumber: 2,
          cells: ['备注A', 'AI 平台团队', '张明远', ' 集团总部 / 信息技术部 ', 'E1001', '开发工程师'],
        },
        {
          rowNumber: 3,
          cells: ['', '', '林知夏', '', 'E1002', ''],
        },
      ],
      mapping,
      headers.length,
    )
    expect(summary.valid).toBe(true)
    expect(summary.rows).toEqual([
      {
        employeeNo: 'E1001',
        name: '张明远',
        orgPath: '集团总部/信息技术部',
        position: '开发工程师',
        team: 'AI 平台团队',
      },
      {
        employeeNo: 'E1002',
        name: '林知夏',
        orgPath: '',
        position: '',
        team: '',
      },
    ])
  })

  it('reports duplicate column mappings, duplicate employeeNo, malformed orgPath, and multi-value position or team', () => {
    const duplicateMapping = validateAndBuildPersonnelRows(
      [{ rowNumber: 2, cells: ['E1', '张三', '开发'] }],
      { employeeNo: 0, name: 1, orgPath: -1, position: 2, team: 2 },
      3,
    )
    expect(duplicateMapping.valid).toBe(false)
    expect(duplicateMapping.mappingErrors[0]).toContain('同一表格列')

    const rowErrors = validateAndBuildPersonnelRows(
      [
        { rowNumber: 2, cells: ['E1001', '张明远', '集团总部//技术部', '开发,测试', '团队A/团队B'] },
        { rowNumber: 4, cells: ['E1001', '', '集团总部,分公司', '产品经理', '平台团队'] },
      ],
      { employeeNo: 0, name: 1, orgPath: 2, position: 3, team: 4 },
      5,
    )
    expect(rowErrors.valid).toBe(false)
    const messages = rowErrors.rowIssues.map((issue) => `${issue.rowNumber}:${issue.field}:${issue.message}`)
    expect(messages).toEqual(
      expect.arrayContaining([
        expect.stringContaining('2:orgPath:组织路径以 / 分隔'),
        expect.stringContaining('2:position:岗位仅支持单个值'),
        expect.stringContaining('2:team:团队仅支持单个值'),
        expect.stringContaining('4:employeeNo:工号「E1001」在文件中重复（首次见于第 2 行）'),
        expect.stringContaining('4:name:姓名不能为空'),
        expect.stringContaining('4:orgPath:组织路径仅支持单条路径'),
      ]),
    )
  })
})
