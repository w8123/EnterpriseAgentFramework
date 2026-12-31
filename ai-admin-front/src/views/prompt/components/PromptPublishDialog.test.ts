import { shallowMount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import PromptPublishDialog from './PromptPublishDialog.vue'

const publish = vi.hoisted(() => vi.fn())
vi.mock('@/api/prompt', () => ({ publishPromptVersion: publish }))

it('preserves the SDK draft on invalid snippet submission and filters only the published payload', async () => {
  const wrapper = shallowMount(PromptPublishDialog, {
    props: { modelValue: true, projectCode: 'erp' }, global: { plugins: [ElementPlus] },
  })
  const vm = wrapper.vm as unknown as {
    form: Record<string, string>
    usageMode: string
    validationError: string
    handleSubmit(): Promise<void>
  }
  const draft = { systemTemplate: 'system', variablesSchemaText: '{"type":"object"}', outputSchemaText: '{}' }
  vm.usageMode = 'SDK_TEMPLATE'
  Object.assign(vm.form, draft, { promptKey: 'demo', modelAlias: 'INVALID!', userTemplate: 'rule' })
  vm.usageMode = 'SNIPPET'
  await vm.handleSubmit()
  expect(vm.validationError).toContain('别名')
  expect(publish).not.toHaveBeenCalled()
  vm.usageMode = 'SDK_TEMPLATE'
  expect(vm.form).toMatchObject(draft)
  vm.usageMode = 'SNIPPET'
  vm.form.modelAlias = ''
  publish.mockResolvedValue({ data: { promptKey: 'demo', version: 1 } })
  await vm.handleSubmit()
  expect(publish).toHaveBeenCalledWith(expect.objectContaining({
    userTemplate: 'rule', systemTemplate: undefined, variablesSchema: null, outputSchema: null,
  }))
  expect(vm.form).toMatchObject(draft)
  wrapper.unmount()
})

it('republishes ordered messages without requiring a separate user template or mutating the seed', async () => {
  publish.mockClear()
  const seedVersion = { promptKey: 'demo', messagesTemplate: [
    { role: 'system', content: '规则' }, { role: 'user', content: '查询 {{ order.id }}' },
  ] }
  const wrapper = shallowMount(PromptPublishDialog, {
    props: { modelValue: true, projectCode: 'erp', seedVersion: seedVersion as any },
    global: { plugins: [ElementPlus] },
  })
  const vm = wrapper.vm as unknown as {
    form: typeof seedVersion; detectedPlaceholders: string[]; handleSubmit(): Promise<void>
  }
  expect(vm.detectedPlaceholders).toEqual(['order.id'])
  vm.form.messagesTemplate[0].content = ''
  await vm.handleSubmit()
  expect(publish).not.toHaveBeenCalled()
  vm.form.messagesTemplate[0].content = '新规则'
  publish.mockResolvedValue({ data: { promptKey: 'demo', version: 2 } })
  await vm.handleSubmit()
  expect(publish).toHaveBeenCalledWith(expect.objectContaining({
    messagesTemplate: [{ role: 'system', content: '新规则' }, { role: 'user', content: '查询 {{ order.id }}' }],
    userTemplate: undefined,
  }))
  expect(seedVersion.messagesTemplate[0].content).toBe('规则')
  wrapper.unmount()
})
