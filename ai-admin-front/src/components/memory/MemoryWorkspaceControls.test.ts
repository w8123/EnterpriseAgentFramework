import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus, { ElMessage, ElMessageBox, ElSelect, ElSwitch } from 'element-plus'
import type { InputItem, MemoryControlsApi, MemoryPreferences, MemorySettings } from '@/types/memory'
import MemoryWorkspaceControls from './MemoryWorkspaceControls.vue'

const option = {
  bindingHash: 'current', projectCode: 'alpha', sourceKind: 'CAPABILITY', sourceRef: 'alpha:read',
  environment: 'test', label: '仅显示库存', fieldKey: 'inStock', values: [true, false, 0],
}
const overlay = {
  props: ['modelValue', 'title'],
  template: '<section v-if="modelValue" role="dialog"><h2>{{ title }}</h2><slot /><slot name="footer" /></section>',
}
const future = (ms: number) => new Date(Date.now() + ms).toISOString().replace(/Z$/, '')
function setup(items: InputItem[] = []) {
  const prefs: MemoryPreferences = {
    account: '林晓', domain: 'PLATFORM',
    settings: { readEnabled: true, writeEnabled: true, sharingEnabled: true },
    sharedSystems: [{ linkId: 5, projectCode: 'alpha', accountHint: '林晓', explicit: true, directory: true }],
    proposals: [
      { id: 'later', expiresAt: future(900000), change: { operation: 'FORGET', previousProject: 'alpha', previous: '旧记录' } },
      { id: 'first', expiresAt: future(300000), change: {
        operation: 'UPDATE', title: '周报', previous: '业务周报', content: '项目周报', groupName: '偏好',
        tags: ['周报格式'], kind: 'PREFERENCE', agentId: '工作助手',
      } },
    ],
  }
  const api = {
    preferences: vi.fn().mockImplementation(async () => structuredClone(prefs)),
    defaults: vi.fn().mockResolvedValue({ items, options: [option] }),
    configure: vi.fn(async (settings: MemorySettings) => {
      prefs.settings = { ...settings }
      prefs.proposals = []
      return settings
    }),
    decide: vi.fn(async (id: string, confirm: boolean) => {
      prefs.proposals = prefs.proposals.filter(p => p.id !== id)
      return { state: confirm ? 'UPDATED' : 'CANCELLED' }
    }),
    removeDefault: vi.fn(), setDefault: vi.fn(), preview: vi.fn(),
  } satisfies MemoryControlsApi
  const view = mount(MemoryWorkspaceControls, {
    props: { api },
    global: { plugins: [ElementPlus], stubs: { AppDrawer: overlay, AppDialog: overlay } },
  })
  wrapper = view
  const click = async (name: string) => {
    const button = view.findAll('button').find(b => b.text() === name)
    expect(button, name).toBeDefined()
    await button!.trigger('click')
    await flushPromises()
  }
  return { api, view, prefs, click }
}
let wrapper: VueWrapper | undefined
afterEach(() => {
  wrapper?.unmount()
  ElMessage.closeAll()
  vi.restoreAllMocks()
  vi.useRealTimers()
  document.body.innerHTML = ''
})

it('keeps the page compact, compares the earliest change, and decides only the proposal under review', async () => {
  const { api, view, click } = setup()
  await flushPromises()
  expect(view.vm.ready).toBe(true)
  expect(view.vm.accountLabel).toBe('林晓 · 平台账号')
  expect(view.vm.sharingLabel).toBe('个人记忆与 1 个账号共享')
  expect(view.emitted('count')?.slice(-1)).toEqual([[2]])
  expect(view.text()).toContain('2 条待确认')
  expect(view.text()).toContain('个人记忆 · 修改「周报」')
  expect(view.text()).not.toMatch(/使用与共享|业务周报|旧记录/)
  await view.get('.memory-pending').trigger('click')
  expect(view.get('.removed mark').text()).toBe('业务')
  expect(view.get('.after mark').text()).toBe('项目')
  expect(view.text()).toContain('个人记忆 · 偏好 · 主动参考')
  expect(view.text()).toContain('工作助手 发起')
  expect(view.text()).toContain('周报格式')
  await view.get('[aria-label="下一条变更"]').trigger('click')
  expect(view.text()).toContain('原记录 · alpha')
  expect(view.text()).toContain('确认删除')
  await click('拒绝')
  expect(api.decide).toHaveBeenCalledWith('later', false)
  await click('确认修改')
  expect(api.decide).toHaveBeenLastCalledWith('first', true)
  expect(view.emitted('changed')).toHaveLength(2)
  expect(view.emitted('count')?.slice(-1)).toEqual([[0]])
  expect(view.find('[role=dialog]').exists()).toBe(false)
  expect(view.find('.memory-pending').exists()).toBe(false)
})

it('does not silently replace an expired approval with the next one or execute markup', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
  const { view, prefs, api } = setup()
  prefs.proposals[1].change.content = '<img src="untrusted">'
  await view.vm.refresh()
  await nextTick()
  await view.get('.memory-pending').trigger('click')
  expect(view.find('img').exists()).toBe(false)
  expect(view.get('.after').text()).toBe('<img src="untrusted">')
  await vi.advanceTimersByTimeAsync(300002)
  expect(view.text()).toContain('这项变更已经过期')
  expect(view.text()).not.toMatch(/确认修改|确认删除/)
  expect(view.emitted('count')?.slice(-1)).toEqual([[1]])
  expect(api.decide).not.toHaveBeenCalled()
})

it('keeps unsaved switches local and requires confirmation before cancelling open proposals', async () => {
  const { api, view, click } = setup()
  const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValueOnce('cancel').mockResolvedValueOnce('confirm' as never)
  await flushPromises()
  view.vm.openSettings()
  await nextTick()
  expect(view.text()).toContain('账号关联 + 企业人员目录')
  view.findAllComponents(ElSwitch)[0].vm.$emit('update:modelValue', false)
  await nextTick()
  expect(view.vm.readEnabled).toBe(true)
  expect(view.text()).toContain('保存后将取消 2 条待确认变更')
  await click('确认并保存')
  expect(confirm.mock.calls[0][0]).toContain('2 条待确认变更')
  expect(api.configure).not.toHaveBeenCalled()
  await click('确认并保存')
  expect(api.configure).toHaveBeenCalledWith({ readEnabled: false, writeEnabled: true, sharingEnabled: true })
  expect(view.vm.readEnabled).toBe(false)
  expect(view.vm.writeEnabled).toBe(true)
  expect(view.text()).not.toContain('待确认')
})

it('requires a new typed choice after expiry and keeps the exact target revision', async () => {
  const original = { ...option, id: 4, revision: 8, enabled: true, value: null, expiresAt: '2001-01-01T00:00:00Z' }
  const { api, view, click } = setup([original])
  await flushPromises()
  view.vm.openSettings('defaults')
  await nextTick()
  expect(view.text()).toContain('已过期')
  expect(view.text()).not.toMatch(/null|2001|新增默认值/)
  await click('重新选择')
  expect(view.get('input[type="datetime-local"]').element).toHaveProperty('value', '')
  await click('确认并保存默认值')
  expect(api.setDefault).not.toHaveBeenCalled()
  view.findAllComponents(ElSelect)[1].vm.$emit('update:modelValue', false)
  await nextTick()
  await click('确认并保存默认值')
  expect(api.setDefault).toHaveBeenCalledWith({ bindingHash: 'current', id: 4, revision: 8, value: false, enabled: true, expiresAt: undefined })
})

it('supports a zero default, blocks stale bindings, and lets an owner clear an unavailable condition', async () => {
  const original = { ...option, id: 9, revision: 2, enabled: true, value: 0 }
  const { api, view, click } = setup([original])
  await flushPromises()
  view.vm.openSettings('defaults')
  await nextTick()
  api.defaults.mockResolvedValueOnce({ items: [{ ...original, bindingHash: 'old' }], options: [option] })
  await click('暂停')
  expect(api.setDefault).toHaveBeenCalledWith({ id: 9, revision: 2, value: 0, enabled: false, bindingHash: 'current', expiresAt: undefined })
  expect(view.text()).toContain('需重新确认')
  expect(view.text()).not.toContain('暂停')
  api.defaults.mockResolvedValueOnce({ items: [original], options: [] })
  await click('刷新')
  expect(view.text()).toContain('你仍可清除原设置')
  vi.spyOn(ElMessageBox, 'confirm').mockResolvedValueOnce('confirm' as never)
  await click('清除')
  expect(api.removeDefault).toHaveBeenCalledWith(9, 2)
})

it('keeps partial errors recoverable, differentiates an empty platform account and drops stale account responses', async () => {
  const { api, view, prefs, click } = setup()
  await flushPromises()
  api.defaults.mockRejectedValueOnce(new Error('unavailable'))
  await view.vm.refresh()
  await nextTick()
  expect(view.get('[role=alert]').text()).toContain('部分设置未能加载')
  expect(view.text()).toContain('2 条待确认')
  api.defaults.mockResolvedValueOnce({ items: [], options: [] })
  await click('刷新')
  view.vm.openSettings('defaults')
  await nextTick()
  expect(view.text()).toContain('请在业务系统中设置')
  let resolve!: (value: MemoryPreferences) => void
  api.preferences.mockReturnValueOnce(new Promise<MemoryPreferences>(r => { resolve = r }))
  const stale = view.vm.refresh()
  const replacement = { ...api, preferences: vi.fn().mockResolvedValue({ ...prefs, account: '陈明', domain: 'BUSINESS:beta', proposals: [] }) }
  await view.setProps({ api: replacement })
  await flushPromises()
  resolve(prefs)
  await stale
  expect(view.vm.accountLabel).toBe('陈明 · beta')
  expect(view.find('[role=dialog]').exists()).toBe(false)
  expect(view.find('.memory-pending').exists()).toBe(false)
})

it('creates a new typed condition, retains the draft across tabs and keeps failed changes editable', async () => {
  const { api, view, click } = setup()
  await flushPromises()
  view.vm.openSettings()
  await nextTick()
  view.findAllComponents(ElSwitch)[1].vm.$emit('update:modelValue', false)
  view.getComponent({ name: 'ElSegmented' }).vm.$emit('update:modelValue', 'defaults')
  await nextTick()
  await click('新增默认值')
  const target = view.getComponent(ElSelect)
  target.vm.$emit('update:modelValue', option.bindingHash)
  target.vm.$emit('change', option.bindingHash)
  await nextTick()
  view.findAllComponents(ElSelect)[1].vm.$emit('update:modelValue', 0)
  await nextTick()
  api.setDefault.mockRejectedValueOnce(new Error('查询条件已变更'))
  await click('确认并保存默认值')
  expect(view.get('[role=alert]').text()).toContain('查询条件已变更')
  expect(view.findAllComponents(ElSelect)[1].props('modelValue')).toBe(0)
  await click('确认并保存默认值')
  expect(api.setDefault).toHaveBeenCalledWith({ bindingHash: 'current', value: 0, enabled: true, revision: 0, expiresAt: undefined, id: undefined })
  expect(view.text()).toContain('保存使用设置')
  expect(api.configure).not.toHaveBeenCalled()
  view.getComponent({ name: 'ElSegmented' }).vm.$emit('update:modelValue', 'access')
  await nextTick()
  expect(view.findAllComponents(ElSwitch)[1].props('modelValue')).toBe(false)
})

it('removes a stale default from both the list and the editor when its deadline passes', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
  const expiresAt = new Date(Date.now() + 87000).toISOString()
  const { view, click, api } = setup([{ ...option, id: 5, revision: 2, enabled: true, value: 0, expiresAt }])
  await flushPromises()
  view.vm.openSettings('defaults')
  await nextTick()
  await click('修改')
  expect(view.findAllComponents(ElSelect)[1].props('modelValue')).toBe(0)
  await vi.advanceTimersByTimeAsync(87002)
  expect(view.get('[role=alert]').text()).toContain('原默认值已过期')
  expect(view.findAllComponents(ElSelect)[1].props('modelValue')).toBeUndefined()
  await click('确认并保存默认值')
  expect(api.setDefault).not.toHaveBeenCalled()
})

it('shows the backend decision error and allows rejection without making another approval attempt', async () => {
  const { api, view, click } = setup()
  await flushPromises()
  api.decide.mockRejectedValueOnce(new Error('目标分组已更新'))
  await view.get('.memory-pending').trigger('click')
  await click('确认修改')
  expect(view.get('[role=alert]').text()).toContain('目标分组已更新')
  expect(view.emitted('changed')).toBeUndefined()
  await click('拒绝')
  expect(api.decide).toHaveBeenLastCalledWith('first', false)
  expect(view.text()).toContain('原记录 · alpha')
  expect(view.find('[role=alert]').exists()).toBe(false)
})
