import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import PersonnelImport from './PersonnelImport.vue'
import { createPersonnelWorkbookBytes, PERSONNEL_TEMPLATE_HEADERS } from './personnelExcel'

const requestMocks = vi.hoisted(() => ({
  post: vi.fn(),
}))

vi.mock('@/api/request', () => ({
  controlRequest: {
    post: requestMocks.post,
  },
}))

let wrapper: VueWrapper | undefined

function mountDialog(modelValue = true) {
  wrapper = mount(PersonnelImport, {
    attachTo: document.body,
    props: {
      modelValue,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        LiquidGlassLayer: true,
      },
    },
  })
  return wrapper
}

function findButton(label: string): HTMLButtonElement | undefined {
  return Array.from(document.body.querySelectorAll('button')).find(
    (btn) => btn.textContent?.replace(/\s+/g, ' ').trim() === label,
  )
}

function makeXlsxFile(rows: readonly (readonly string[])[], name = 'personnel.xlsx'): File {
  const bytes = createPersonnelWorkbookBytes(rows)
  const copy = new Uint8Array(bytes.byteLength)
  copy.set(bytes)
  return new File([copy], name, {
    type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  })
}

async function uploadFile(file: File) {
  const input = document.body.querySelector('input[type="file"]') as HTMLInputElement | null
  if (!input) throw new Error('Missing file input')
  Object.defineProperty(input, 'files', {
    value: [file],
    configurable: true,
  })
  input.dispatchEvent(new Event('change', { bubbles: true }))
  await flushPromises()
}

beforeEach(() => {
  requestMocks.post.mockReset()
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  )
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  document.body.innerHTML = ''
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('PersonnelImport dialog workflow', () => {
  it('renders clean step-1 UI with 团队 terminology, no tenant or mock data button, and downloads template', async () => {
    const createUrlSpy = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:template-url')
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const anchorClickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    mountDialog(true)
    await flushPromises()

    const bodyText = document.body.textContent ?? ''
    expect(bodyText).toContain('选择 Excel 文件')
    expect(bodyText).toContain('下载 Excel 模板')
    expect(bodyText).toContain('团队')
    expect(bodyText).toContain('最多 500 行')
    expect(bodyText).not.toContain('用户组')
    expect(bodyText).not.toContain('租户')
    expect(bodyText).not.toContain('使用示例数据')

    findButton('下载 Excel 模板')?.click()
    await flushPromises()

    expect(createUrlSpy).toHaveBeenCalledTimes(1)
    expect(anchorClickSpy).toHaveBeenCalledTimes(1)
  })

  it('supports optional header mapping, blocks invalid rows locally, then previews and confirms with revision', async () => {
    const preview = {
      revision: 'rev-20261216-01',
      rows: [
        { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '新建人员与任职' },
        { employeeNo: 'E1002', name: '林知夏', action: 'UPDATE', message: '更新部门与岗位' },
        { employeeNo: 'E1003', name: '周建华', action: 'SKIP', message: '档案无变化' },
      ],
    }
    requestMocks.post.mockResolvedValueOnce({ data: preview }).mockResolvedValueOnce({ data: preview })

    mountDialog(true)
    await flushPromises()

    const file = makeXlsxFile(
      [
        ['员工姓名', '工号', '部门路径', '岗位', '附加列（含多值）'],
        ['张明远', 'E1001', '集团总部 / 信息技术部', '开发工程师', 'A,B'],
        ['林知夏', 'E1002', '集团总部/财务管理部', '财务专员', 'C,D'],
        ['周建华', 'E1003', '', '', ''],
      ],
      'company-roster.xlsx',
    )

    await uploadFile(file)

    expect(document.body.textContent).toContain('company-roster.xlsx')
    expect(document.body.textContent).toContain('共 3 行人员数据')

    // Map "团队" temporarily to column 4 (which contains multi-value 'A,B') to verify field validation blocks preview
    const selects = wrapper!.findAllComponents({ name: 'ElSelect' })
    expect(selects).toHaveLength(5)
    selects[4]!.vm.$emit('update:modelValue', 4)
    await flushPromises()

    expect(document.body.textContent).toContain('团队仅支持单个值')
    expect(findButton('生成变更预览')?.disabled).toBe(true)

    // Switch "团队" back to -1 (ignore / retain existing assignment)
    selects[4]!.vm.$emit('update:modelValue', -1)
    await flushPromises()

    const previewBtn = findButton('生成变更预览')
    expect(previewBtn?.disabled).toBe(false)
    previewBtn!.click()
    await flushPromises()

    const expectedInputRows = [
      {
        employeeNo: 'E1001',
        name: '张明远',
        orgPath: '集团总部/信息技术部',
        position: '开发工程师',
        team: '',
      },
      {
        employeeNo: 'E1002',
        name: '林知夏',
        orgPath: '集团总部/财务管理部',
        position: '财务专员',
        team: '',
      },
      {
        employeeNo: 'E1003',
        name: '周建华',
        orgPath: '',
        position: '',
        team: '',
      },
    ]

    expect(requestMocks.post).toHaveBeenNthCalledWith(
      1,
      '/api/platform/personnel/import/preview',
      { rows: expectedInputRows },
    )

    expect(document.body.textContent).toContain('rev-20261216-01')
    expect(document.body.textContent).toContain('新增 1 人，更新 1 人，跳过 1 人')

    const confirmBtn = findButton('确认导入')
    expect(confirmBtn?.disabled).toBe(false)
    confirmBtn!.click()
    await flushPromises()

    expect(requestMocks.post).toHaveBeenNthCalledWith(
      2,
      '/api/platform/personnel/import/confirm',
      {
        rows: expectedInputRows,
        revision: 'rev-20261216-01',
      },
    )

    expect(wrapper!.emitted('saved')).toHaveLength(1)
    expect(wrapper!.emitted('update:modelValue')).toContainEqual([false])
  })

  it('disables confirmation when preview contains ERROR rows and allows recovering on confirm failure with fresh revision', async () => {
    requestMocks.post
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-err',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '可新建' },
            { employeeNo: 'E1002', name: '林知夏', action: 'ERROR', message: '人员已停用，不能自动恢复' },
          ],
        },
      })
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-stale',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '可新建' },
          ],
        },
      })
      .mockRejectedValueOnce(new Error('预览版本已失效，请重新预览'))
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-fresh',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '可新建' },
          ],
        },
      })
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-fresh',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '可新建' },
          ],
        },
      })

    mountDialog(true)
    await flushPromises()

    await uploadFile(
      makeXlsxFile([
        PERSONNEL_TEMPLATE_HEADERS,
        ['E1001', '张明远', '集团总部/信息技术部', '开发工程师', 'AI 平台团队'],
        ['E1002', '林知夏', '未知总部/未知部', '财务专员', ''],
      ]),
    )

    findButton('生成变更预览')!.click()
    await flushPromises()

    expect(document.body.textContent).toContain('人员已停用')
    expect(findButton('确认导入')?.disabled).toBe(true)

    // Return to step 1 and upload a corrected 1-row file
    findButton('返回字段映射')!.click()
    await flushPromises()
    findButton('重新选择文件')!.click()
    await flushPromises()

    await uploadFile(
      makeXlsxFile([
        PERSONNEL_TEMPLATE_HEADERS,
        ['E1001', '张明远', '集团总部/信息技术部', '开发工程师', 'AI 平台团队'],
      ]),
    )

    findButton('生成变更预览')!.click()
    await flushPromises()
    expect(findButton('确认导入')?.disabled).toBe(false)

    // First confirm fails due to stale revision
    findButton('确认导入')!.click()
    await flushPromises()

    expect(wrapper!.emitted('saved')).toBeUndefined()
    expect(document.body.textContent).toContain('预览版本已失效')

    // Click inline recovery action "重新生成预览" to acquire rev-fresh
    findButton('重新生成预览')!.click()
    await flushPromises()
    expect(document.body.textContent).toContain('rev-fresh')

    // Confirm again with fresh revision
    findButton('确认导入')!.click()
    await flushPromises()

    expect(requestMocks.post).toHaveBeenLastCalledWith(
      '/api/platform/personnel/import/confirm',
      {
        rows: [
          {
            employeeNo: 'E1001',
            name: '张明远',
            orgPath: '集团总部/信息技术部',
            position: '开发工程师',
            team: 'AI 平台团队',
          },
        ],
        revision: 'rev-fresh',
      },
    )
    expect(wrapper!.emitted('saved')).toHaveLength(1)
    expect(wrapper!.emitted('update:modelValue')).toContainEqual([false])
  })

  it.each(['裸响应', '双层响应', '版本变化', '新增人员', '工号错位', '姓名错位', '动作变化'])('阻止异常回执 %s 并要求核对实际结果', async kind => {
    const row = { employeeNo: 'E1001', name: '张明远', action: 'CREATE', message: '建档' }
    const preview = { revision: 'rev', rows: [row] }
    const result = { revision: kind === '版本变化' ? 'other' : 'rev', rows: [{ ...row }] }
    if (kind === '新增人员') result.rows.push({ ...row, employeeNo: 'E1002' })
    if (kind === '工号错位') result.rows[0].employeeNo = 'E1002'
    if (kind === '姓名错位') result.rows[0].name = '林知夏'
    if (kind === '动作变化') result.rows[0].action = 'UPDATE'
    requestMocks.post.mockResolvedValueOnce({ data: preview })
      .mockResolvedValueOnce(kind === '裸响应' ? result : kind === '双层响应' ? { data: { data: result } } : { data: result })
    mountDialog(true)
    await flushPromises()
    await uploadFile(makeXlsxFile([PERSONNEL_TEMPLATE_HEADERS, ['E1001', '张明远', '', '', '']]))
    findButton('生成变更预览')!.click()
    await flushPromises()
    findButton('确认导入')!.click()
    await flushPromises()
    expect(wrapper!.emitted('saved')).toBeUndefined()
    expect(document.body.textContent).toContain('核对实际导入结果')
    expect(findButton('确认导入')?.disabled).toBe(true)
  })

  it('keeps dialog open without emitting saved if confirm business response returns ERROR rows', async () => {
    requestMocks.post
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-ok',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'UPDATE', message: '将更新团队' },
          ],
        },
      })
      .mockResolvedValueOnce({
        data: {
          revision: 'rev-after-conflict',
          rows: [
            { employeeNo: 'E1001', name: '张明远', action: 'ERROR', message: '目标团队已被删除' },
          ],
        },
      })

    mountDialog(true)
    await flushPromises()

    await uploadFile(
      makeXlsxFile([
        PERSONNEL_TEMPLATE_HEADERS,
        ['E1001', '张明远', '', '', 'AI 平台团队'],
      ]),
    )

    findButton('生成变更预览')!.click()
    await flushPromises()

    findButton('确认导入')!.click()
    await flushPromises()

    expect(wrapper!.emitted('saved')).toBeUndefined()
    expect(document.body.textContent).toContain('确认导入未完成')
    expect(document.body.textContent).toContain('目标团队已被删除')
    expect(findButton('确认导入')?.disabled).toBe(true)
  })
})
