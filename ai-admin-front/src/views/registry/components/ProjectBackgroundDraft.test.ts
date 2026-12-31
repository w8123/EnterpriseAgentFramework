import { businessMethodFixture } from '@/test/fixtures/businessMethod'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import ProjectBackgroundDraft from './ProjectBackgroundDraft.vue'

const calls = vi.hoisted(() => ({ chat: vi.fn(), models: vi.fn(), methods: vi.fn(), apis: vi.fn() }))
vi.mock('@/api/model', () => ({ getModelInstances: calls.models, modelChat: calls.chat }))
vi.mock('@/api/businessMethod', () => ({ getBusinessMethods: calls.methods }))
vi.mock('@/api/httpApi', () => ({ listHttpApis: calls.apis }))
vi.mock('@/auth/platformSession', async () => ({ platformSessionId: (await import('vue')).ref('session') }))
vi.mock('@/components/common/liquid-glass', () => ({
  LiquidGlassButton: { template: '<button><slot/></button>' },
  LiquidGlassSelect: { template: '<select @change="$emit(\'update:modelValue\', $event.target.value)"><slot/></select>' },
}))

const render = () => mount(ProjectBackgroundDraft, {
  props: { projectId: 5, code: 'store', name: '物资管理', disabled: false, current: '已有说明', pages: [], actions: [] },
  global: { stubs: { ElOption: { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' } } },
})
beforeEach(() => {
  vi.clearAllMocks()
  calls.models.mockResolvedValue({ data: [
    { id: 'llm', name: '对话模型', status: 'ACTIVE', modelType: 'LLM' },
    { id: 'ignored', name: '其他项目模型', status: 'ACTIVE', modelType: 'LLM', projectCode: 'other' },
  ] })
  const method = businessMethodFixture({ projectId: 5, projectCode: 'store', title: '出库登记' })
  calls.methods.mockResolvedValue({ data: { current: 1, size: 50, pages: 1, total: 3, records: [
    method, { ...method, assetId: 502, title: '其他项目', projectCode: 'other' },
    { ...method, assetId: 503, title: '密码重置' },
  ] } })
  calls.apis.mockResolvedValue({ data: { records: [
    { ...method, sourceStatus: 'ACCEPTED', qualifiedName: '库存查询', url: 'https://internal.invalid' },
  ] } })
  calls.chat.mockResolvedValue({ data: { content: '仓库管理系统' } })
})

it('requires review before calling the model, then an explicit apply before appending to the form', async () => {
  const ui = render()
  expect(calls.methods).not.toHaveBeenCalled()
  await ui.get('button').trigger('click')
  await flushPromises()
  expect(ui.text()).toContain('出库登记')
  expect(ui.text()).toContain('库存查询')
  expect(ui.text()).not.toContain('其他项目')
  expect(calls.chat).not.toHaveBeenCalled()
  await ui.get('select').setValue('llm')
  await ui.findAll('button')[1].trigger('click')
  await flushPromises()
  const payload = calls.chat.mock.calls[0][0]
  expect(payload.modelInstanceId).toBe('llm')
  expect(payload.messages[1].content).toEqual(ui.get('details pre').text())
  expect(payload.messages[1].content).not.toMatch(/旧方法|其他项目|密码重置|https|已有说明/)
  expect(ui.emitted('apply')).toBeUndefined()
  await ui.findAll('button')[2].trigger('click')
  expect(ui.emitted('apply')).toEqual([['已有说明\n\n仓库管理系统']])
  ui.unmount()
})

it('excludes the entire invalid method page from the draft while preserving other sources', async () => {
  const method = businessMethodFixture({ projectId: 5, projectCode: 'store', title: '出库登记' })
  calls.methods.mockResolvedValueOnce({ data: { current: 1, size: 50, pages: 1, total: 2, records: [
    method, { ...method, assetId: 502, title: '旧方法', status: 'REMOVED' },
  ] } })
  const ui = render()
  await ui.get('button').trigger('click')
  await flushPromises()
  expect(ui.text()).toContain('库存查询')
  expect(ui.text()).not.toMatch(/旧方法|出库登记/)
  expect(calls.chat).not.toHaveBeenCalled()
  ui.unmount()
})

it('discards an in-flight draft after a project switch', async () => {
  const ui = render()
  let resolve!: (value: unknown) => void
  calls.chat.mockReturnValue(new Promise(done => { resolve = done }))
  await ui.get('button').trigger('click')
  await flushPromises()
  await ui.get('select').setValue('llm')
  await ui.findAll('button')[1].trigger('click')
  await ui.setProps({ projectId: 6 })
  resolve({ data: { content: '原项目数据' } })
  await flushPromises()
  expect(ui.text()).not.toContain('原项目数据')
  expect(ui.emitted('apply')).toBeUndefined()
  ui.unmount()
})
