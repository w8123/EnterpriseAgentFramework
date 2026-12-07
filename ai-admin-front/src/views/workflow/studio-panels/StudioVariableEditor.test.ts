import { mount } from '@vue/test-utils'
import { h, nextTick } from 'vue'
import ElementPlus, { ElForm } from 'element-plus'
import { afterEach, describe, expect, it } from 'vitest'
import StudioVariableEditor from './StudioVariableEditor.vue'
import type { StudioVariableOption } from '@/types/studio'

const wrappers: Array<ReturnType<typeof mount>> = []
afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount())
})

const SAMPLE_OPTIONS: StudioVariableOption[] = [
  { value: 'params.question', label: '用户输入 · 问题', group: '用户输入', valueType: 'string' },
  { value: 'nodeOutput.search.items', label: '检索 · 结果列表', group: '节点输出', valueType: 'array' },
  { value: 'var.score', label: '变量 · 分数', group: '节点输出', valueType: 'number' },
]

function mountEditor(props: Record<string, unknown> = {}, formDisabled = false) {
  const wrapper = mount(
    {
      setup: () => () =>
        h(ElForm, { disabled: formDisabled }, () =>
          h(StudioVariableEditor, {
            modelValue: '',
            variableOptions: SAMPLE_OPTIONS,
            placeholder: '输入提示词',
            ...props,
          }),
        ),
    },
    { global: { plugins: [ElementPlus] } },
  )
  wrappers.push(wrapper)
  return wrapper
}

describe('StudioVariableEditor', () => {
  it('opens autocomplete on / trigger and inserts selected variable with keyboard Enter', async () => {
    const onUpdate = (val: string) => emitted.push(val)
    const onInserted = (path: string) => inserted.push(path)
    const emitted: string[] = []
    const inserted: string[] = []
    const wrapper = mountEditor({
      modelValue: '请处理 ',
      'onUpdate:modelValue': onUpdate,
      onVariableInserted: onInserted,
    })

    const textarea = wrapper.get('textarea')
    ;(textarea.element as HTMLTextAreaElement).value = '请处理 /que'
    ;(textarea.element as HTMLTextAreaElement).setSelectionRange(8, 8)
    await textarea.trigger('input')
    await nextTick()

    expect(wrapper.find('.sve-autocomplete').exists()).toBe(true)
    expect(wrapper.find('.sve-ac-item').text()).toContain('params.question')
    expect(wrapper.find('.sve-type-badge').text()).toBe('String')

    await textarea.trigger('keydown', { key: 'Enter' })
    await nextTick()

    expect(emitted[emitted.length - 1]).toBe('请处理 {{ params.question }}')
    expect(inserted).toEqual(['params.question'])
    expect(wrapper.find('.sve-autocomplete').exists()).toBe(false)
  })

  it('opens autocomplete on {{ trigger and closes on Escape', async () => {
    const wrapper = mountEditor({ modelValue: '' })
    const textarea = wrapper.get('textarea')
    ;(textarea.element as HTMLTextAreaElement).value = '查询 {{ score'
    ;(textarea.element as HTMLTextAreaElement).setSelectionRange(12, 12)
    await textarea.trigger('input')
    await nextTick()

    expect(wrapper.find('.sve-autocomplete').exists()).toBe(true)
    expect(wrapper.find('.sve-ac-item').text()).toContain('var.score')

    await textarea.trigger('keydown', { key: 'Escape' })
    await nextTick()
    expect(wrapper.find('.sve-autocomplete').exists()).toBe(false)
  })

  it('renders referenced variable pills with known type badge and flags unknown references', async () => {
    const wrapper = mountEditor({
      modelValue: '用户问 {{ params.question }}，引用未定义 {{ nodeOutput.missing.field }}',
    })
    await nextTick()

    const pills = wrapper.findAll('.sve-pill')
    expect(pills).toHaveLength(2)
    expect(pills[0].classes()).not.toContain('is-unknown')
    expect(pills[0].find('.sve-pill-type').text()).toBe('String')
    expect(pills[1].classes()).toContain('is-unknown')
    expect(wrapper.find('.sve-token-meter').text()).toContain('tok')
  })

  it('respects disabled ElForm parent and hides mutating controls', async () => {
    const wrapper = mountEditor({ modelValue: '只读内容' }, true)
    await nextTick()
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="快捷补全变量"]').exists()).toBe(false)
  })
})
