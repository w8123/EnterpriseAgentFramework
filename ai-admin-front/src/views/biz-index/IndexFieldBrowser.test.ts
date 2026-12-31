import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import IndexFieldBrowser from './IndexFieldBrowser.vue'
import { emptyField, templatePreview } from './indexModel'

const fields = [
  { ...emptyField(), name: 'ref', label: '编号', keyword: true, filterable: true, required: true },
  { ...emptyField(), name: 'title', label: '名称', semantic: true, keyword: true, weight: 3 },
  { ...emptyField(), name: 'spec', label: '规格', semantic: true },
]

function render(template = '') {
  return mount(IndexFieldBrowser, {
    props: { fields, template },
    global: { stubs: { ElIcon: true, LiquidGlassInput: {
      props: ['modelValue'],
      template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
    } } },
  })
}

describe('只读字段浏览器', () => {
  it('按用途筛选只缩小字段列表，点击占位符可定位被筛掉的字段', async () => {
    const panel = render()
    const before = panel.get('.rendered').text()
    expect(before).toBe(templatePreview('', fields))
    expect(panel.get('.source .current').text()).toBe('{title}')
    await panel.findAll('.filters button').find(b => b.text().startsWith('过滤'))!.trigger('click')
    expect(panel.findAll('button.row')).toHaveLength(1)
    expect(panel.get('.hint').text()).toContain('不会写入检索文本')
    expect(panel.get('.rendered').text()).toBe(before)
    await panel.get('[aria-label="定位字段 spec"]').trigger('click')
    expect(panel.findAll('button.row')).toHaveLength(3)
    expect(panel.get('button.row[aria-pressed="true"]').text()).toContain('规格')
    expect(panel.get('.rendered .highlight').text()).toBe('示例规格')
    expect(panel.emitted('update:fields')).toBeUndefined()
  })

  it('自定义模板区分未引用的语义字段，保留默认值、换行和重复引用', async () => {
    const template = '名称 {title|未命名}\n  检索词 {title}'
    const panel = render(template)
    expect(panel.get('.source').text()).toBe(template)
    expect(panel.get('.rendered').text()).toBe(templatePreview(template, fields))
    expect(panel.findAll('.source .current')).toHaveLength(2)
    await panel.findAll('button.row')[2].trigger('click')
    expect(panel.get('.hint').text()).toContain('当前模板未引用')
    expect(panel.find('.highlight').exists()).toBe(false)
    expect(panel.get('.source').text()).toBe(template)
  })

  it('字段较多时支持按编码查找，刷新后已失效的筛选会清除', async () => {
    const panel = render()
    await panel.setProps({ fields: [...fields, ...Array.from({ length: 12 }, (_, i) => ({ ...emptyField(), name: 'f' + i }))] })
    await panel.get('input').setValue('TITLE')
    expect(panel.findAll('button.row')).toHaveLength(1)
    await panel.findAll('.filters button').find(b => b.text().startsWith('过滤'))!.trigger('click')
    expect(panel.find('.empty').exists()).toBe(true)
    await panel.setProps({ fields: [fields[2]] })
    expect(panel.get('button.row').text()).toContain('规格')
    expect(panel.find('input').exists()).toBe(false)
    await panel.setProps({ fields: [] })
    expect(panel.get('[role="alert"]').text()).toContain('没有可显示的字段定义')
    expect(panel.find('.rendered').exists()).toBe(false)
  })
})
