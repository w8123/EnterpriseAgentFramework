import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { reactive } from 'vue'
import { emptyField } from './indexModel'
import IndexFields from './IndexFields.vue'

const makeName = () => ({ ...emptyField(), name: 'name', label: '名称', semantic: true, keyword: true })
let wrapper: VueWrapper
function render(template = '', initial = [makeName()]) {
  const fields = reactive(initial)
  const panel = mount(IndexFields, {
    attachTo: document.body,
    props: {
      editable: true, fields, template,
      'onUpdate:template': (value: string): void => { void panel.setProps({ template: value }) },
    },
    global: { plugins: [ElementPlus], stubs: { LiquidGlassLayer: true } },
  })
  wrapper = panel
  return { panel, fields }
}
afterEach(() => wrapper?.unmount())

describe('业务索引字段编辑', () => {
  it('添加后聚焦，移除后保留至少一个字段，重复名可直接定位', async () => {
    const { panel, fields } = render()
    expect(panel.get('.remove').attributes('disabled')).toBeDefined()
    await panel.get('header button').trigger('click')
    await flushPromises()
    const second = panel.get('input[aria-label="第 2 行字段名"]')
    expect(document.activeElement).toBe(second.element)
    await second.setValue('NAME')
    panel.get<HTMLButtonElement>('button.toggle').element.focus()
    expect(document.activeElement).not.toBe(second.element)
    await panel.vm.focusError()
    expect(document.activeElement).toBe(second.element)
    await panel.get('button[aria-label="移除第 2 行"]').trigger('click')
    await flushPromises()
    expect(fields).toHaveLength(1)
    expect(document.activeElement).toBe(panel.get('.key input').element)
  })

  it('只给关键词字段显示权重，切换到非文本时会取消语义', async () => {
    const { panel, fields } = render()
    expect(panel.find('.weight input').exists()).toBe(true)
    await panel.get('button.keyword').trigger('click')
    expect(fields[0].keyword).toBe(false)
    expect(panel.find('.weight input').exists()).toBe(false)
    await panel.get('button.filterable').trigger('click')
    expect(fields[0].filterable).toBe(true)
    const select = panel.getComponent({ name: 'ElSelect' })
    select.vm.$emit('update:modelValue', 'number')
    select.vm.$emit('change', 'number')
    await flushPromises()
    expect(fields[0].semantic).toBe(false)
    expect(panel.get('button.semantic').attributes('disabled')).toBeDefined()
    expect(panel.get('.summary').text()).toContain('选择语义字段后预览')
  })

  it('模板默认折叠并预览，支持在光标处插入、折叠保留、恢复自动组合', async () => {
    const { panel } = render()
    expect(panel.find('textarea').exists()).toBe(false)
    expect(panel.get('.summary').text()).toContain('名称：示例名称')
    await panel.get('.toggle').trigger('click')
    const area = panel.get('textarea')
    await area.setValue('根据 X 查找')
    await flushPromises()
    area.element.setSelectionRange(3, 4)
    await panel.get('.tokens button').trigger('click')
    await flushPromises()
    expect(panel.props('template')).toBe('根据 {name} 查找')
    expect(panel.get('.rendered').text()).toBe('根据 示例名称 查找')
    expect(area.element.selectionStart).toBe(9)
    await panel.get('.toggle').trigger('click')
    expect(panel.get('.summary').text()).toContain('根据 示例名称 查找')
    await panel.get('.toggle').trigger('click')
    await panel.get('.line button').trigger('click')
    await flushPromises()
    expect(panel.props('template')).toBe('')
    expect(panel.get('.rendered').text()).toBe('名称：示例名称')
  })

  it('长模板插入超限时保留原文并提示', async () => {
    const original = '字'.repeat(8190)
    const { panel } = render(original)
    await panel.get('.tokens button').trigger('click')
    expect(panel.props('template')).toBe(original)
    expect(panel.get('[role=alert]').text()).toContain('8192')
  })

  it('自定义模板默认展开，校验时可重新定位，保存时不能操作', async () => {
    const { panel } = render('{missing}')
    expect(panel.get('textarea').element.value).toBe('{missing}')
    await panel.get('.toggle').trigger('click')
    await panel.vm.focusError()
    expect(document.activeElement).toBe(panel.get('textarea').element)
    await panel.setProps({ disabled: true })
    expect(panel.findAll('button:enabled')).toHaveLength(0)
    expect(panel.get('textarea').element.disabled).toBe(true)
  })
})
