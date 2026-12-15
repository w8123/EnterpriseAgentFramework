import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, reactive } from 'vue'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import ElementPlus from 'element-plus'
import CatalogClassificationEditor from './CatalogClassificationEditor.vue'
import type { ScanModule } from '@/types/semanticDoc'
import type { ClassificationEditorProps } from '../composables/useCatalogClassificationEditor'
import '@/auth/platformSession'

const api = vi.hoisted(() => ({ create: vi.fn(), rename: vi.fn(), assign: vi.fn(), classification: vi.fn(), groups: vi.fn(), session: null as any, user: null as any }))
vi.mock('@/api/semanticDoc', () => ({
  createScanModule: api.create,
  renameScanModule: api.rename,
  replaceClassifications: api.assign,
  getClassificationAssignments: api.classification,
  listScanModules: api.groups,
}))
vi.mock('@/auth/platformSession', async () => {
  const { ref } = await import('vue'); api.session = ref('a'); api.user = ref(null)
  return { platformSessionId: api.session, platformSessionUser: api.user }
})
const group = (id = 2, projectId = 7): ScanModule => ({ id, projectId, name: `module-${id}`, displayName: `分类${id}`, sourceClasses: [] })
const inlineTeleport = defineComponent({ props: { to: null, disabled: Boolean }, setup: (_props, { slots }) => () => slots.default?.() })
const mounted: ReturnType<typeof mount>[] = []
afterEach(() => { mounted.splice(0).forEach(wrapper => wrapper.unmount()); vi.clearAllMocks() })
beforeEach(() => {
  api.session.value = 'a'; api.user.value = { userId: 1, permissionGrants: [{ permissionCode: 'platform:write', scopeType: 'PROJECT', scopeValue: 'orders' }] }
  api.groups.mockResolvedValue({ data: [group(2), group(3), group(4)] })
  api.classification.mockImplementation(async (projectId: number, subjectType: string, subjectIds: number[]) => ({
    data: subjectIds.map(subjectId => ({ projectId, subjectType, subjectId, revision: 1, groupIds: [2] })),
  }))
})
async function render(mode: ClassificationEditorProps['mode'] = 'rename', extras: Partial<ClassificationEditorProps> = {}, closeAutoFocus?: () => void) {
  const props = reactive<ClassificationEditorProps>({ visible: true, projectId: 7, projectCode: 'orders', groups: [group(2), group(3), group(4)], group: group(), mode, ...extras })
  const updated = vi.fn()
  const Host = defineComponent({ setup: () => () => h(CatalogClassificationEditor, { ...props, 'onUpdate:visible': (value: boolean) => { props.visible = value }, onUpdated: updated,
    ...(closeAutoFocus ? { onCloseAutoFocus: closeAutoFocus } : {}) }) })
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/', component: Host }, { path: '/other', component: { template: '<p>其他页面</p>' } }] })
  await router.push('/')
  const wrapper = mount(defineComponent({ setup: () => () => h(RouterView) }), { global: { plugins: [router, ElementPlus], stubs: { teleport: inlineTeleport } } })
  mounted.push(wrapper); await flushPromises()
  const editor = wrapper.findComponent(CatalogClassificationEditor)
  const button = (label: string) => editor.findAll('button').find(item => item.text() === label)!
  return { wrapper, editor, button, props, router, updated }
}

describe('catalog classification editing', () => {
  it('forwards only the main dialog close autofocus event without fragment listener warnings', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    try {
      const closeAutoFocus = vi.fn()
      const { editor, button } = await render('rename', {}, closeAutoFocus)
      const dialogs = editor.findAllComponents({ name: 'ElDialog' })
      expect(dialogs).toHaveLength(2)
      const main = dialogs.find(dialog => dialog.props('title') !== '还有未保存的分类整理')!
      const leave = dialogs.find(dialog => dialog.props('title') === '还有未保存的分类整理')!
      main.vm.$emit('close-auto-focus'); await flushPromises()
      expect(closeAutoFocus).toHaveBeenCalledOnce()
      expect(closeAutoFocus.mock.calls[0]).toEqual([])
      await editor.find('input').setValue('待保存分类')
      await button('关闭').trigger('click'); await flushPromises()
      expect(leave.props('modelValue')).toBe(true)
      leave.vm.$emit('close-auto-focus'); await flushPromises()
      expect(closeAutoFocus).toHaveBeenCalledOnce()
      expect(warn.mock.calls.map(args => args.map(arg => typeof arg === 'string' ? arg : '').join(' ')).join('\n'))
        .not.toMatch(/Extraneous non-emits event listeners|could not be automatically inherited|closeAutoFocus/)
    } finally { warn.mockRestore() }
  })
  it('starts classifications and current assignments together while keeping writes blocked until both are confirmed', async () => {
    let resolveGroups!: (value: unknown) => void
    api.groups.mockReturnValueOnce(new Promise(resolve => { resolveGroups = resolve }))
    const { button } = await render('assign', { group: null, subject: { subjectType: 'HTTP_API', subjectId: 10 } })
    expect(api.groups).toHaveBeenCalledOnce(); expect(api.classification).toHaveBeenCalledOnce()
    expect(button('保存归类').attributes('disabled')).toBeDefined()
    resolveGroups({ data: [group(2), group(3)] }); await flushPromises()
    expect(button('保存归类').attributes('disabled')).toBeUndefined()
    expect(api.assign).not.toHaveBeenCalled()
  })
  it('reads 100 current memberships in one batch and prevents a partial batch from becoming a writable selection', async () => {
    const subjects = Array.from({ length: 100 }, (_, index) => ({ subjectType: 'HTTP_API' as const, subjectId: index + 1 }))
    const { button } = await render('assign', { group: null, subjects })
    expect(api.classification).toHaveBeenCalledOnce()
    expect(api.classification).toHaveBeenCalledWith(7, 'HTTP_API', subjects.map(subject => subject.subjectId))
    expect(api.groups).toHaveBeenCalledOnce()
    api.classification.mockResolvedValueOnce({ data: [{ projectId: 7, subjectType: 'HTTP_API', subjectId: 1, revision: 1, groupIds: [2] }] })
    await button('重读当前归属').trigger('click'); await flushPromises()
    expect(button('保存归类').attributes('disabled')).toBeDefined()
    expect(api.assign).not.toHaveBeenCalled()
  })
  it('creates a project classification without selecting or reclassifying any subject', async () => {
    api.create.mockResolvedValueOnce({ data: group(5) })
    const { editor, button, props, updated } = await render('create', { group: null, groups: [] })
    expect(button('新增分类').attributes('disabled')).toBeDefined()
    await editor.find('input').setValue('  人员管理  ')
    await button('新增分类').trigger('click'); await flushPromises()
    expect(api.create).toHaveBeenCalledWith(7, '人员管理')
    expect(api.assign).not.toHaveBeenCalled()
    expect(updated).toHaveBeenCalledTimes(1)
    expect(props.visible).toBe(false)
  })
  it('keeps a new classification draft on failed save and cancelled close, then retries', async () => {
    api.create.mockRejectedValueOnce(new Error('network'))
    const { editor, button, props, updated } = await render('create', { group: null })
    await editor.find('input').setValue('班组管理')
    await button('新增分类').trigger('click'); await flushPromises()
    expect(editor.text()).toContain('输入已保留')
    expect(editor.find('input').element.value).toBe('班组管理')
    await button('关闭').trigger('click'); await button('保留编辑').trigger('click')
    expect(props.visible).toBe(true)
    api.create.mockResolvedValueOnce({ data: group(5) })
    await button('新增分类').trigger('click'); await flushPromises()
    expect(updated).toHaveBeenCalledTimes(1)
    expect(props.visible).toBe(false)
  })
  it('keeps the actual dialog open when a dirty header close is cancelled', async () => {
    const { editor, button, props } = await render('create', { group: null })
    await editor.find('input').setValue('未保存分类')
    await editor.find('.el-dialog__headerbtn').trigger('click'); await flushPromises()
    expect(editor.text()).toContain('保留编辑')
    await button('保留编辑').trigger('click'); await flushPromises()
    expect(props.visible).toBe(true)
    expect(editor.find('input').element.value).toBe('未保存分类')
    expect(editor.find('.el-dialog').isVisible()).toBe(true)
    await editor.find('.el-dialog__headerbtn').trigger('click'); await flushPromises()
    await button('放弃输入并离开').trigger('click'); await flushPromises()
    expect(props.visible).toBe(false)
  })
  it('rejects blank and control-character names and disables create without project write permission', async () => {
    const { editor, button } = await render('create', { group: null })
    await editor.find('input').setValue('   ')
    expect(button('新增分类').attributes('disabled')).toBeDefined()
    await editor.find('input').setValue('分类\u0001')
    expect(button('新增分类').attributes('disabled')).toBeDefined()
    await editor.find('input').setValue('有效分类')
    api.user.value = { userId: 1, permissionGrants: [] }; await flushPromises()
    expect(editor.find('input').element.value).toBe('有效分类')
    expect(editor.find('input').attributes('disabled')).toBeDefined()
    expect(editor.findAll('button').some(item => item.text() === '新增分类')).toBe(false)
    expect(api.create).not.toHaveBeenCalled()
  })
  it('prevents duplicate create while pending and ignores a late result after an account switch', async () => {
    let resolve!: (value: unknown) => void
    api.create.mockReturnValueOnce(new Promise(done => { resolve = done }))
    const { editor, button, props, updated } = await render('create', { group: null })
    await editor.find('input').setValue('新分类')
    await button('新增分类').trigger('click'); await button('新增分类').trigger('click')
    expect(api.create).toHaveBeenCalledTimes(1)
    expect(button('关闭').attributes('disabled')).toBeDefined()
    api.session.value = 'b'; await flushPromises()
    resolve({ data: group(5) }); await flushPromises()
    expect(props.visible).toBe(false)
    expect(updated).not.toHaveBeenCalled()
  })
  it('does not accept a new classification response owned by another project', async () => {
    api.create.mockResolvedValueOnce({ data: group(5, 99) })
    const { editor, button, props, updated } = await render('create', { group: null })
    await editor.find('input').setValue('新分类')
    await button('新增分类').trigger('click'); await flushPromises()
    expect(props.visible).toBe(true)
    expect(updated).not.toHaveBeenCalled()
    expect(editor.find('input').element.value).toBe('新分类')
  })
  it('keeps the dirty draft when close or route leave is cancelled', async () => {
    const { editor, button, props, router } = await render('rename')
    await editor.find('input').setValue('新分类名'); await button('关闭').trigger('click')
    expect(editor.text()).toContain('保留编辑')
    await button('保留编辑').trigger('click'); expect(props.visible).toBe(true)
    const navigation = router.push('/other'); await flushPromises()
    expect(editor.text()).toContain('放弃输入并离开')
    await button('保留编辑').trigger('click'); await navigation
    expect(router.currentRoute.value.path).toBe('/')
    expect(editor.find('input').element.value).toBe('新分类名')
  })
  it('exposes guarded close to the catalog mode and keeps the mode when a dirty draft is retained', async () => {
    const { editor, button, props } = await render('rename')
    const requestClose = editor.vm.requestClose as () => Promise<boolean>
    await editor.find('input').setValue('待核对分类名')
    const retained = requestClose(); await flushPromises()
    expect(editor.text()).toContain('保留编辑')
    await button('保留编辑').trigger('click')
    expect(await retained).toBe(false)
    expect(props.visible).toBe(true)
    expect(editor.find('input').element.value).toBe('待核对分类名')
    const discarded = requestClose(); await flushPromises()
    await button('放弃输入并离开').trigger('click')
    expect(await discarded).toBe(true)
    expect(props.visible).toBe(false)
  })
  it('locks pending rename and discards late writes when the account changes', async () => {
    let resolve!: (value: unknown) => void; api.rename.mockReturnValue(new Promise(done => { resolve = done }))
    const { editor, button, props, updated } = await render('rename')
    await editor.find('input').setValue('新分类名'); await button('保存名称').trigger('click')
    expect(api.rename).toHaveBeenCalledWith(7, 2, '新分类名')
    expect(button('关闭').attributes('disabled')).toBeDefined()
    await button('保存名称').trigger('click'); expect(api.rename).toHaveBeenCalledTimes(1)
    api.session.value = 'b'; api.user.value = { userId: 2, permissionGrants: [] }; await flushPromises()
    resolve({ data: group() }); await flushPromises()
    expect(props.visible).toBe(false); expect(updated).not.toHaveBeenCalled()
    expect(editor.text()).not.toContain('新分类名')
  })
  it('rejects a foreign owner classification response before saving', async () => {
    api.classification.mockResolvedValue({ data: [{ projectId: 99, subjectType: 'HTTP_API', subjectId: 8, revision: 1, groupIds: [] }] })
    const { editor, button } = await render('assign', { group: null, subject: { subjectType: 'HTTP_API', subjectId: 8, title: '订单查询' } })
    expect(api.classification).toHaveBeenCalledWith(7, 'HTTP_API', [8])
    expect(button('保存归类').attributes('disabled')).toBeDefined()
    expect(api.assign).not.toHaveBeenCalled(); expect(editor.text()).toContain('分类归属读取失败')
  })
  it('loads existing memberships and can explicitly clear all classifications', async () => {
    api.assign.mockResolvedValue({ data: [{ projectId: 7, subjectType: 'BUSINESS_METHOD', subjectId: 8, revision: 2, groupIds: [] }] })
    const { editor, button, updated } = await render('assign', { group: null, subject: { subjectType: 'BUSINESS_METHOD', subjectId: 8, title: '查询' } })
    expect(editor.findComponent({ name: 'ElSelect' }).props('modelValue')).toEqual([2])
    editor.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', []); await flushPromises()
    await button('保存归类').trigger('click'); await flushPromises()
    expect(api.assign).toHaveBeenCalledWith(7, 'BUSINESS_METHOD', { subjects: [{ subjectId: 8, expectedRevision: 1 }], groupIds: [], newNames: [] })
    expect(updated).toHaveBeenCalledTimes(1)
  })
  it('saves a batch with new labels atomically and retains conflict input until a reread', async () => {
    api.classification.mockImplementation(async (projectId: number, subjectType: string, subjectIds: number[]) => ({ data: subjectIds.map(subjectId => ({ projectId, subjectType, subjectId, revision: 1, groupIds: subjectId === 8 ? [2] : [3] })) }))
    api.assign.mockRejectedValueOnce({ response: { status: 409 } })
    const { editor, button, updated } = await render('assign', { group: null, subjects: [{ subjectType: 'HTTP_API', subjectId: 8 }, { subjectType: 'HTTP_API', subjectId: 9 }] })
    expect(api.classification).toHaveBeenCalledOnce()
    expect(api.classification).toHaveBeenCalledWith(7, 'HTTP_API', [8, 9])
    expect(editor.text()).toContain('当前分类不同')
    expect(button('保存归类').attributes('disabled')).toBeDefined()
    editor.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', [2, '新业务']); await flushPromises()
    await button('保存归类').trigger('click'); await flushPromises()
    expect(api.assign).toHaveBeenCalledWith(7, 'HTTP_API', { subjects: [{ subjectId: 8, expectedRevision: 1 }, { subjectId: 9, expectedRevision: 1 }], groupIds: [2], newNames: ['新业务'] })
    expect(button('保存归类').attributes('disabled')).toBeDefined(); expect(updated).not.toHaveBeenCalled()
    api.groups.mockResolvedValue({ data: [group(2), group(3), group(4), group(5)] })
    api.classification.mockImplementation(async (projectId: number, subjectType: string, subjectIds: number[]) => ({ data: subjectIds.map(subjectId => ({ projectId, subjectType, subjectId, revision: 2, groupIds: [5] })) }))
    await button('重读当前归属').trigger('click'); await flushPromises()
    expect(editor.findComponent({ name: 'ElSelect' }).props('modelValue')).toEqual([2, '新业务'])
    api.assign.mockResolvedValue({ data: [8, 9].map(subjectId => ({ projectId: 7, subjectType: 'HTTP_API', subjectId, revision: 3, groupIds: [2, 5] })) })
    await button('保存归类').trigger('click'); await flushPromises()
    expect(api.assign.mock.lastCall?.[2].subjects).toEqual([{ subjectId: 8, expectedRevision: 2 }, { subjectId: 9, expectedRevision: 2 }]); expect(updated).toHaveBeenCalledTimes(1)
  })
  it('rejects a foreign classification before a rename request', async () => {
    const { editor, button } = await render('rename', { group: group(2, 99) })
    await editor.find('input').setValue('错误项目的分类')
    await button('保存名称').trigger('click')
    expect(api.rename).not.toHaveBeenCalled()
    expect(editor.text()).toContain('分类不属于当前项目')
  })
  it('clears project-sensitive drafts and closes editor after a project switch', async () => {
    const { editor, props } = await render('rename')
    await editor.find('input').setValue('待保存分类名')
    props.projectId = 9; props.projectCode = 'new-project'; await flushPromises()
    expect(props.visible).toBe(false)
    expect(editor.text()).not.toContain('待保存分类名')
  })
  it('keeps a failed rename input available for retry', async () => {
    api.rename.mockRejectedValueOnce(new Error('network'))
    const { editor, button, props } = await render('rename')
    await editor.find('input').setValue('尚未保存的分类'); await button('保存名称').trigger('click'); await flushPromises()
    expect(props.visible).toBe(true)
    expect(editor.find('input').element.value).toBe('尚未保存的分类')
    expect(editor.text()).toContain('输入已保留')
  })
  it('supports explicit discard on close and warns before a dirty browser unload', async () => {
    const { editor, button, props } = await render('rename')
    await editor.find('input').setValue('临时输入')
    const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(true)
    await button('关闭').trigger('click'); await button('放弃输入并离开').trigger('click'); await flushPromises()
    expect(props.visible).toBe(false)
    const clean = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(clean)
    expect(clean.defaultPrevented).toBe(false)
  })
  it('closes the classification editor after discarding input during a same-page navigation', async () => {
    const { editor, button, props, router } = await render('rename')
    await editor.find('input').setValue('临时分类名')
    const navigation = router.push({ path: '/', query: { methodKeyword: '订单' } }); await flushPromises()
    await button('放弃输入并离开').trigger('click'); await navigation; await flushPromises()
    expect(router.currentRoute.value.query.methodKeyword).toBe('订单')
    expect(props.visible).toBe(false)
  })
  it('keeps same-account rename input and ignores a pending save result after write revocation', async () => {
    let resolve!: (value: unknown) => void; api.rename.mockReturnValueOnce(new Promise(done => { resolve = done }))
    const { editor, button, props, updated } = await render('rename')
    await editor.find('input').setValue('在途请求的分类名')
    await button('保存名称').trigger('click')
    api.user.value = { userId: 1, permissionGrants: [] }; await flushPromises()
    resolve({ data: group() }); await flushPromises()
    expect(props.visible).toBe(true)
    expect(editor.find('input').element.value).toBe('在途请求的分类名')
    expect(editor.find('input').attributes('disabled')).toBeDefined()
    expect(updated).not.toHaveBeenCalled()
  })
})
