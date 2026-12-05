import { describe, expect, it, vi } from 'vitest'
import type { ProjectToolInfo } from '@/types/scanProject'
import { buildScanProjectToolsXlsxBytes, exportScanProjectToolsExcel } from './scanProjectToolExport'

function readZipEntries(bytes: Uint8Array): Map<string, string> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const decoder = new TextDecoder('utf-8')
  const files = new Map<string, string>()

  let eocdOffset = -1
  for (let i = bytes.length - 22; i >= 0; i--) {
    if (view.getUint32(i, true) === 0x06054b50) {
      eocdOffset = i
      break
    }
  }
  expect(eocdOffset).toBeGreaterThan(0)

  const entryCount = view.getUint16(eocdOffset + 10, true)
  let cdPos = view.getUint32(eocdOffset + 16, true)
  for (let i = 0; i < entryCount; i++) {
    expect(view.getUint32(cdPos, true)).toBe(0x02014b50)
    const method = view.getUint16(cdPos + 10, true)
    expect(method).toBe(0)
    const size = view.getUint32(cdPos + 20, true)
    const nameLen = view.getUint16(cdPos + 28, true)
    const extraLen = view.getUint16(cdPos + 30, true)
    const commentLen = view.getUint16(cdPos + 32, true)
    const localOffset = view.getUint32(cdPos + 42, true)
    const name = decoder.decode(bytes.subarray(cdPos + 46, cdPos + 46 + nameLen))

    expect(view.getUint32(localOffset, true)).toBe(0x04034b50)
    const localNameLen = view.getUint16(localOffset + 26, true)
    const localExtraLen = view.getUint16(localOffset + 28, true)
    const dataStart = localOffset + 30 + localNameLen + localExtraLen
    files.set(name, decoder.decode(bytes.subarray(dataStart, dataStart + size)))

    cdPos += 46 + nameLen + extraLen + commentLen
  }
  return files
}

describe('scanProjectToolExport', () => {
  it('builds a valid OOXML xlsx archive with Chinese labels, escaped XML, and column widths', () => {
    const tools: ProjectToolInfo[] = [
      {
        scanToolId: 1,
        name: 'orders.query',
        title: '查询订单 <测试> & "导出"',
        description: '按客户 & 状态查询\u0007订单',
        baseUrl: 'https://erp.example.com/',
        contextPath: '/api',
        endpointPath: '/orders',
        httpMethod: 'post',
        parameters: [
          { name: 'page', type: 'integer', location: 'query', required: false },
          {
            name: 'body',
            type: 'object',
            location: 'body',
            required: true,
            children: [{ name: 'status', type: 'string', required: false }],
          },
          {
            name: '返回值',
            type: 'object',
            location: 'RESPONSE',
            required: false,
            children: [{ name: 'total', type: 'long', required: false }],
          },
        ],
        sensitiveData: { types: ['PHONE'] },
      } as ProjectToolInfo,
    ]

    const bytes = buildScanProjectToolsXlsxBytes(tools)
    const entries = readZipEntries(bytes)

    expect(Array.from(entries.keys())).toEqual([
      '[Content_Types].xml',
      '_rels/.rels',
      'xl/workbook.xml',
      'xl/_rels/workbook.xml.rels',
      'xl/styles.xml',
      'xl/worksheets/sheet1.xml',
    ])
    expect(entries.get('xl/workbook.xml')).toContain('name="扫描接口"')

    const sheet = entries.get('xl/worksheets/sheet1.xml')!
    expect(sheet).toContain('<dimension ref="A1:H2"/>')
    expect(sheet).toContain('<col min="6" max="6" width="72" customWidth="1"/>')
    expect(sheet).toContain('接口名称')
    expect(sheet).toContain('查询订单 &lt;测试&gt; &amp; &quot;导出&quot;')
    expect(sheet).toContain('https://erp.example.com/api/orders')
    expect(sheet).toContain('按客户 &amp; 状态查询订单')
    expect(sheet).toContain('POST')
    expect(sheet).toContain('请求参数：page=0 {&quot;status&quot;:&quot;xxx&quot;}\n返回值：{&quot;total&quot;:0}')
    expect(sheet).toContain('t="inlineStr"')
  })

  it('triggers a sanitized xlsx browser download without throwing on empty tools', () => {
    const createObjectURL = vi.fn(() => 'blob:scan-export')
    const revokeObjectURL = vi.fn()
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const originalCreate = URL.createObjectURL
    const originalRevoke = URL.revokeObjectURL
    URL.createObjectURL = createObjectURL
    URL.revokeObjectURL = revokeObjectURL

    const capturedAnchors: HTMLAnchorElement[] = []
    const appendSpy = vi.spyOn(document.body, 'appendChild').mockImplementation((node: Node) => {
      capturedAnchors.push(node as HTMLAnchorElement)
      return node
    })

    try {
      exportScanProjectToolsExcel([], '订单/系统:导出*测试')
      expect(createObjectURL).toHaveBeenCalledOnce()
      expect(clickSpy).toHaveBeenCalledOnce()
      expect(capturedAnchors[0]?.download).toBe('订单_系统_导出_测试-扫描接口.xlsx')
    } finally {
      appendSpy.mockRestore()
      clickSpy.mockRestore()
      URL.createObjectURL = originalCreate
      URL.revokeObjectURL = originalRevoke
    }
  })
})
