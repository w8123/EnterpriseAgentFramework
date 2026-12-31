import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox, ElSelect } from 'element-plus'
import MemoryWorkspace from './MemoryWorkspace.vue'
import { defaultGroup } from './memoryDirectory'
import type { PersonalMemoryApi, PersonalMemoryTree } from '@/types/memory'

const tree: PersonalMemoryTree = {
  total: 0, addableProjects: [], layers: [
    { layer: 'PERSONAL', scope: 'personal', name: '个人记忆', count: 0, groups: [
      { id: 11, origin: 'DEFAULT', revision: 'v11', name: '偏好', kind: 'PREFERENCE', count: 0 },
      { id: 12, revision: 'r12', name: '备注', kind: 'NOTE', count: 0, origin: 'USER' },
    ] },
    { layer: 'PROJECT', scope: 'project:orders', projectCode: 'orders', name: '订单系统', count: 0, groups: [
      { id: 21, revision: 'r21', name: '发布备注', kind: 'NOTE', count: 0, origin: 'USER' },
    ] },
  ],
}

function memoryApi() {
  return {
    controls: {
      preview: vi.fn().mockResolvedValue({ account: 'a', domain: 'b', total: 1, groups: 3, defaults: 0, revision: 'g1' }),
      preferences: vi.fn(), configure: vi.fn(), decide: vi.fn(), defaults: vi.fn(), setDefault: vi.fn(), removeDefault: vi.fn(),
    },
    tree: vi.fn().mockResolvedValue(structuredClone(tree)),
    list: vi.fn().mockResolvedValue({ items: [], total: 0, limit: 100, offset: 0 }),
    remember: vi.fn().mockResolvedValue({ created: true }), update: vi.fn(), forget: vi.fn(),
    eraseAll: vi.fn(), createGroup: vi.fn(), updateGroup: vi.fn(), deleteGroup: vi.fn(), addProject: vi.fn(),
  } satisfies PersonalMemoryApi
}

let wrapper: ReturnType<typeof mount> | undefined
function render(api: PersonalMemoryApi, systemScoped = false) {
  wrapper = mount(MemoryWorkspace, {
    props: { api, systemScoped }, attachTo: document.body, global: {
      plugins: [ElementPlus],
      stubs: { AppDialog: {
        props: ['modelValue', 'title'],
        template: '<section v-if="modelValue" role="dialog"><h2>{{ title }}</h2><slot /><slot name="footer" /></section>',
      } },
    },
  })
  return wrapper
}

afterEach(() => { wrapper?.unmount(); document.body.innerHTML = ''; vi.restoreAllMocks() })

it('makes the current system erase scope explicit in the employee portal', async () => {
  const api = memoryApi()
  api.tree.mockResolvedValueOnce({ ...structuredClone(tree), total: 1 })
  const prompt = vi.spyOn(ElMessageBox, 'prompt').mockRejectedValueOnce('cancel')
  const view = render(api, true)
  await flushPromises()
  expect(view.text()).toContain('本系统记忆')
  await view.findAll('button').find(button => button.text() === '清空本系统记忆')!.trigger('click')
  await flushPromises()
  expect(prompt.mock.calls[0][0]).toContain('不会删除其他关联系统的记忆')
  expect(api.eraseAll).not.toHaveBeenCalled()
})

describe('MemoryWorkspace', () => {
  it.each(['keep', 'clear', 'replace'])('edits a timed memory without losing precision (%s)', async mode => {
    const api = memoryApi()
    const entry = { id: 7, revision: 'v7', groupId: 11, content: '偏好中文', type: 'PREFERENCE',
      scope: 'personal', layer: 'PERSONAL', expiresAt: '2035-01-01T03:04:59.124Z' }
    const directory = structuredClone(tree)
    directory.total = directory.layers[0].count = directory.layers[0].groups[0].count = 1
    api.tree.mockResolvedValue(directory)
    api.list.mockResolvedValue({ items: [entry], total: 1, limit: 4, offset: 0 })
    const view = render(api)
    await flushPromises()
    await view.get('.row-actions [aria-label="编辑"]').trigger('click')
    await flushPromises()
    const input = view.get('[role="dialog"] input[type="datetime-local"]')
    if (mode !== 'keep') await input.setValue(mode === 'clear' ? '' : '2035-02-03T04:05')
    await view.get('[role="dialog"]').findAll('button').find(b => b.text() === '保存')!.trigger('click')
    await flushPromises()
    expect(api.update).toHaveBeenCalledTimes(1)
    const sent = api.update.mock.calls[0][1]
    if (mode === 'keep') expect(sent).not.toHaveProperty('expiresAt')
    else expect(sent.expiresAt).toBe(mode === 'clear' ? '' : new Date('2035-02-03T04:05').toISOString())
  })

  async function menu(view: ReturnType<typeof render>, trigger: string, command: string) {
    const button = view.get(`button[aria-label="${trigger}"]`)
    await button.trigger('click')
    await flushPromises()
    const option = await vi.waitFor(() => {
      const items = Array.from(document.querySelectorAll<HTMLElement>('[role="menuitem"]'))
      const matching = items.filter(item => item.textContent?.trim() === command && !item.closest('[aria-hidden="true"]'))
      expect(matching).toHaveLength(1)
      return matching[0]
    })
    option.click()
    await flushPromises()
  }

  it('hides system groups until used, with an explicit route to manage even the last empty group', async () => {
    const api = memoryApi()
    const data = structuredClone(tree)
    data.layers[1].groups.push({ id: 22, revision: 'r22', name: '笔记', kind: 'NOTE', origin: 'PINNED', count: 0 })
    api.tree.mockResolvedValue(data)
    const view = render(api)
    await flushPromises()
    expect(view.get('.directory').text()).toContain('发布备注')
    expect(view.get('.directory').text()).not.toContain('笔记')
    await menu(view, '在订单系统下新增', '显示空分组')
    expect(view.get('.directory').text()).toContain('笔记')
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    await menu(view, '管理分组：笔记', '删除分组')
    expect(api.deleteGroup).toHaveBeenCalledWith(22, 'r22')
  })

  it('only selects system-owned destinations, even for a user group named 笔记', () => {
    const layer = structuredClone(tree.layers[0])
    const note = layer.groups[1]
    Object.assign(note, { name: '笔记', origin: 'USER' })
    expect(defaultGroup(layer, 'NOTE')).toBeUndefined()
    layer.groups.push({ ...note, id: 13, name: '笔记2', origin: 'PINNED' })
    expect(defaultGroup(layer, 'NOTE')?.id).toBe(13)
  })

  it('creates a missing project note on save only and keeps the selected usage independent', async () => {
    const api = memoryApi()
    const view = render(api)
    await flushPromises()
    await menu(view, '在订单系统下新增', '新增笔记')
    expect(api.createGroup).not.toHaveBeenCalled()
    expect(api.remember).not.toHaveBeenCalled()
    await view.get('textarea[aria-label="笔记内容"]').setValue('## 核对\n- **先验收**')
    await view.get('input[type=radio][value="PREFERENCE"]').setValue()
    await view.get('[role="dialog"]').findAll('button').find(b => b.text() === '保存')!.trigger('click')
    await flushPromises()
    expect(api.remember).toHaveBeenCalledWith(expect.objectContaining({
      projectCode: 'orders', defaultGroupKind: 'NOTE', type: 'PREFERENCE', content: '## 核对\n- **先验收**',
    }))
    expect(api.remember.mock.calls[0][0]).not.toHaveProperty('groupId')
  })

  it('isolates unfinished quick drafts by directory without changing their destination', async () => {
    const api = memoryApi()
    const view = render(api)
    await flushPromises()
    const choose = async (name: string) => {
      await view.findAll('button').find(b => b.text() === name)!.trigger('click')
      await flushPromises()
    }
    await choose('发布备注0')
    await view.get('textarea').setValue('项目内的草稿')
    await choose('偏好0')
    expect(view.get('textarea').element.value).toBe('')
    await view.get('textarea').setValue('个人偏好')
    await choose('发布备注0')
    expect(view.get('textarea').element.value).toBe('项目内的草稿')
    await choose('保存记忆')
    expect(api.remember).toHaveBeenCalledWith(expect.objectContaining({ groupId: 21, type: 'NOTE', content: '项目内的草稿' }))
    await choose('偏好0')
    expect(view.get('textarea').element.value).toBe('个人偏好')
  })

  it('drops the hidden filter when the last project note is deleted, without leaving that pinned project', async () => {
    const api = memoryApi()
    const data = structuredClone(tree)
    data.layers[1].groups = [{ id: 21, revision: 'r21', origin: 'PINNED', name: '笔记', kind: 'NOTE', count: 1 }]
    data.layers[1].count = data.total = 1
    const empty = structuredClone(data)
    empty.layers[1].count = empty.layers[1].groups[0].count = empty.total = 0
    api.tree.mockResolvedValueOnce(data).mockResolvedValue(empty)
    const entry = { id: 5, revision: 'r5', content: '## 采购\n\n**验收**', groupId: 21, layer: 'PROJECT', type: 'NOTE', scope: 'project:orders' }
    api.list.mockResolvedValue({ items: [entry], total: 1, limit: 4, offset: 0 })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const view = render(api)
    await flushPromises()
    await view.findAll('button').find(b => b.text() === '项目记忆1')!.trigger('click')
    await flushPromises()
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ scope: 'project', groupId: undefined }))
    await view.findAll('button').find(b => b.text() === '笔记1')!.trigger('click')
    await flushPromises()
    expect(view.get('.read-entry').text()).toBe('采购 验收')
    api.list.mockResolvedValue({ items: [], total: 0, limit: 4, offset: 0 })
    await view.get('.row-actions [aria-label="删除"]').trigger('click')
    await flushPromises()
    expect(api.forget).toHaveBeenCalledWith(5, 'r5')
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ scope: 'project:orders', groupId: undefined }))
    expect(view.get('.directory').text()).not.toContain('笔记')
    expect(view.get('.directory [aria-current=true]').text()).toBe('订单系统0')
  })

  it('creates from the empty state in the selected project group', async () => {
    const api = memoryApi()
    const view = render(api)
    await flushPromises()
    await view.findAll('button').find(button => button.text() === '发布备注0')!.trigger('click')
    await flushPromises()
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ scope: 'project:orders', groupId: 21 }))
    expect(view.get('button[aria-current="true"]').text()).toBe('发布备注0')
    expect(view.text()).toContain('在「发布备注」记下第一条')

    await view.findAll('button').find(button => button.text() === '新增第一条记忆')!.trigger('click')
    expect(view.findComponent(ElSelect).props('modelValue')).toBe(21)
    await view.get('textarea').setValue('发布前核对回滚步骤')
    await view.get('[role="dialog"] input[maxlength="256"]').setValue('发布准备')
    await view.get('[role="dialog"]').findAll('button').find(button => button.text() === '保存')!.trigger('click')
    await flushPromises()
    expect(api.remember).toHaveBeenCalledWith(expect.objectContaining({ groupId: 21, title: '发布准备', content: '发布前核对回滚步骤' }))
  })

  it('distinguishes search results from a new group and clears the submitted search', async () => {
    const api = memoryApi()
    const view = render(api)
    await flushPromises()
    await view.get('input[aria-label="搜索记忆"]').setValue('周报')
    expect(view.text()).toContain('从一条记忆开始')
    await view.get('form[role="search"]').trigger('submit')
    await flushPromises()
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: '周报' }))
    expect(view.text()).toContain('没有找到相关记忆')
    await view.findAll('button').find(button => button.text() === '清除搜索')!.trigger('click')
    await flushPromises()
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: undefined }))
    expect(view.text()).toContain('从一条记忆开始')
  })

  it('shows a failed tree load with retry instead of claiming there are no memories', async () => {
    const api = memoryApi()
    api.tree.mockRejectedValueOnce(new Error('连接暂时不可用'))
    const view = render(api)
    await flushPromises()
    expect(view.text()).toContain('记忆暂时无法加载')
    expect(view.text()).toContain('连接暂时不可用')
    expect(view.text()).not.toContain('从一条记忆开始')
    expect(api.list).not.toHaveBeenCalled()
    await view.findAll('button').find(button => button.text() === '重新加载')!.trigger('click')
    await flushPromises()
    expect(view.text()).toContain('从一条记忆开始')
    expect(api.tree).toHaveBeenCalledTimes(2)
  })

  it('keeps the first load busy while the group catalog is pending', async () => {
    const api = memoryApi()
    let resolveTree!: (value: PersonalMemoryTree) => void
    api.tree.mockReturnValueOnce(new Promise(resolve => { resolveTree = resolve }))
    const view = render(api)
    expect(view.find('[aria-busy="true"]').exists()).toBe(true)
    expect(view.text()).not.toContain('从一条记忆开始')
    resolveTree(structuredClone(tree))
    await flushPromises()
    expect(view.find('[aria-busy="true"]').exists()).toBe(false)
    expect(view.text()).toContain('从一条记忆开始')
  })

  it('keeps a failed save in the editor without replacing the empty state with a load failure', async () => {
    const api = memoryApi()
    api.remember.mockRejectedValueOnce(new Error('保存失败'))
    const view = render(api)
    await flushPromises()
    await view.findAll('button').find(button => button.text() === '新增第一条记忆')!.trigger('click')
    await view.get('textarea').setValue('请保留这段未保存的内容')
    await view.get('[role="dialog"]').findAll('button').find(button => button.text() === '保存')!.trigger('click')
    await flushPromises()
    expect(view.get('textarea').element.value).toBe('请保留这段未保存的内容')
    expect(view.text()).toContain('从一条记忆开始')
    expect(view.text()).not.toContain('记忆暂时无法加载')
  })

  it('preserves the selected project when deleting a different empty group from its menu', async () => {
    const api = memoryApi()
    api.deleteGroup.mockResolvedValueOnce({})
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const view = render(api)
    await flushPromises()
    await view.findAll('button').find(button => button.text() === '发布备注0')!.trigger('click')
    await menu(view, '管理分组：偏好', '删除分组')
    expect(api.deleteGroup).toHaveBeenCalledWith(11, 'v11')
    expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ scope: 'project:orders', groupId: 21 }))
  })
})

it('loads entry 101, clears obsolete actions on a failed group switch and never erases from a filter', async () => {
  const api = memoryApi()
  const entry = { id: 101, revision: 'r101', content: '末页的原记录', type:'NOTE', scope:'personal', layer:'PERSONAL' }
  api.tree.mockResolvedValue({ ...structuredClone(tree), total: 101 })
  api.list.mockImplementation(async ({ offset, limit }: { offset: number; limit: number }) => ({
    items: Array.from({ length: Math.min(limit, 101 - offset) }, (_, i) => {
      const id = offset + i + 1
      return id === 101 ? entry : { ...entry, id, revision: 'r' + id, content: '记录' + id }
    }),
    total: 101, offset, limit,
  }))
  const view = render(api)
  await flushPromises()
  expect(api.list).toHaveBeenCalledWith(expect.objectContaining({ offset: 0, limit: 4 }))
  const selector = view.getComponent({ name: 'LiquidGlassSelect' })
  selector.vm.$emit('update:modelValue', 100)
  selector.vm.$emit('change', 100)
  await flushPromises()
  expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 0, limit: 100 }))
  expect(view.text()).toContain('记录100')
  await view.findAll('button').find(b => b.text() === '下一页')!.trigger('click')
  await flushPromises()
  expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 100, limit: 100 }))
  api.list.mockRejectedValueOnce(new Error('分组已失效'))
  expect(view.text()).toContain('末页的原记录')
  await view.findAll('button').find(b => b.text() === '发布备注0')!.trigger('click')
  await flushPromises()
  expect(view.text()).toContain('分组已失效')
  expect(view.text()).not.toContain('末页的原记录')
  expect(view.text()).not.toContain('清空全部')
  expect(api.forget).not.toHaveBeenCalled()
})

it('keeps a prior habit unchanged until a comparison with the old value is confirmed', async () => {
  const api = memoryApi()
  api.remember.mockResolvedValue({ created: false, requiresConfirmation: true, memory: {
    id:4, revision:'r4', scope:'personal', layer:'PERSONAL', content:'用中文回答',
  } })
  const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValueOnce('cancel').mockResolvedValueOnce('confirm' as never)
  const view = render(api)
  await flushPromises()
  await view.findAll('button').find(b => b.text() === '新增第一条记忆')!.trigger('click')
  await view.get('textarea').setValue('用英文回答')
  const save = () => view.get('[role="dialog"]').findAll('button').find(b => b.text() === '保存')!.trigger('click')
  await save()
  await flushPromises()
  expect(confirm.mock.calls[0][0]).toContain('用中文回答')
  expect(api.update).not.toHaveBeenCalled()
  await save()
  await flushPromises()
  expect(api.update).toHaveBeenCalledWith(4, { content:'用英文回答',expectedRevision:'r4' })
})
