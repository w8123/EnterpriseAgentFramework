import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import MemoryControls from './MemoryControls.vue'
import type { InputItem } from '@/types/memory'

function setup(item: Partial<InputItem> = {}, locale = 'zh-CN', eligible = true, writeEnabled = true, operation = 'UPDATE') {
  const option = { bindingHash: 'only-here', projectCode: 'alpha', sourceKind: 'CAPABILITY',
    sourceRef: 'alpha:read', environment: 'test', label: '简洁', fieldKey: 'compact', values: [true,false] }
  const settings = { readEnabled: true, writeEnabled, sharingEnabled: false }
  const api = {
    preferences: vi.fn().mockResolvedValue({ account:'test', domain:'BUSINESS:alpha', settings,
      proposals:[{ id:'pending', expiresAt:'2030-05-05T00:00:00', change:{ operation, previous:'原文', content:'新内容' } }] }),
    defaults: vi.fn().mockResolvedValue({ items: [{...option,id:1,revision:4,bindingHash:'old',enabled:true,value:true,...item}], options:eligible ? [option] : [] }),
    decide: vi.fn().mockResolvedValue({state:'UPDATED'}), removeDefault: vi.fn(), preview: vi.fn(),
    setDefault: vi.fn(), configure: vi.fn(),
  }
  return { api, view: mount(MemoryControls, { props: { api, locale } }) }
}

it.each([
  { value: null, expiresAt: '2001-01-01T00:00:00Z' },
  { value: true, expiresAt: '2001-01-01T00:00:00Z' },
  { value: null, expiresAt: null },
])('requires an explicit replacement for an expired default %j', async item => {
  const {api,view} = setup(item)
  await flushPromises()
  const row = view.get('article:last-of-type')
  expect(row.text()).toContain('已过期')
  expect(row.text()).not.toMatch(/null|true|2001|·\s*·/)
  await row.findAll('button').find(b => b.text() === '重新选择')!.trigger('click')
  expect(view.get('input[type="datetime-local"]').element).toHaveProperty('value','')
  expect(view.findAll('select')[1].element.selectedOptions[0].textContent).toContain('请选择默认值')
  expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  await view.get('form').trigger('submit')
  expect(api.setDefault).not.toHaveBeenCalled()
  await view.findAll('select')[1].setValue('false')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(api.setDefault).toHaveBeenCalledWith({
    id:1, revision:4, bindingHash:'only-here', value:false, enabled:true, expiresAt:undefined,
  })
  view.unmount()
})

it('allows removal in English even when the expired input is no longer available', async () => {
  const {api,view} = setup({value:null,expiresAt:'2001-01-01T00:00:00Z'},'en-US',false)
  await flushPromises()
  const row = view.get('article:last-of-type')
  expect(row.text()).toContain('Expired')
  expect(row.text()).not.toMatch(/null|Choose again|2001|·\s*·/)
  await row.get('button').trigger('click')
  await row.findAll('button').find(b => b.text() === 'Confirm removal')!.trigger('click')
  await flushPromises()
  expect(api.removeDefault).toHaveBeenCalledWith(1,4)
  expect(api.setDefault).not.toHaveBeenCalled()
  view.unmount()
})

it('asks for a new English choice even when the input binding is unchanged', async () => {
  const {view} = setup({value:null,bindingHash:'only-here',expiresAt:'2001-01-01T00:00:00Z'},'en-US')
  await flushPromises()
  const row = view.get('article:last-of-type')
  await row.findAll('button').find(b => b.text() === 'Choose again')!.trigger('click')
  expect(view.findAll('select')[1].element.selectedOptions[0].textContent).toContain('Select a default')
  expect(view.get('button[type="submit"]').attributes('disabled')).toBeDefined()
  view.unmount()
})

it('compares the exact change, sends only the owner decision and preserves all other settings', async () => {
  const {api,view} = setup()
  await flushPromises()
  expect(view.text()).toContain('原文')
  expect(view.text()).toContain('新内容')
  await view.findAll('button').find(b=>b.text()==='确认修改')!.trigger('click')
  await flushPromises()
  expect(api.decide).toHaveBeenCalledWith('pending',true)
  await view.get('input[type=checkbox]').setValue(false)
  await flushPromises()
  expect(api.configure).toHaveBeenCalledWith({readEnabled:false,writeEnabled:true,sharingEnabled:false})
  view.unmount()
})

it.each([[false, 'UPDATE'], [true, 'UNKNOWN']] as const)('blocks disabled or unknown proposals while allowing rejection (%s, %s)', async (writeEnabled, operation) => {
  const { api, view } = setup({}, 'zh-CN', true, writeEnabled, operation)
  await flushPromises()
  expect(view.findAll('button').find(button => ['确认修改', '确认变更'].includes(button.text()))!.attributes('disabled')).toBeDefined()
  api.decide.mockResolvedValueOnce({ state: 'CANCELLED' })
  await view.findAll('button').find(button => button.text() === '拒绝')!.trigger('click')
  await flushPromises()
  expect(api.decide).toHaveBeenCalledExactlyOnceWith('pending', false)
  expect(view.text()).toContain('已拒绝')
  view.unmount()
})

it('does not present an unexpected receipt as success', async () => {
  const { api, view } = setup()
  api.decide.mockResolvedValueOnce({ state: 'CANCELLED' })
  await flushPromises()
  await view.findAll('button').find(button => button.text() === '确认修改')!.trigger('click')
  await flushPromises()
  expect(view.text()).toContain('变更结果异常')
  expect(view.emitted('changed')).toBeUndefined()
  view.unmount()
})

it('reconfirms a changed binding with boolean false, never a display string', async () => {
  const {api,view} = setup()
  await flushPromises()
  expect(view.text()).toContain('需重新确认')
  await view.get('select').setValue('only-here')
  await view.findAll('select')[1].setValue('false')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(api.setDefault).toHaveBeenCalledWith(expect.objectContaining({ id:1,revision:4,bindingHash:'only-here',value:false }))
  view.unmount()
})
