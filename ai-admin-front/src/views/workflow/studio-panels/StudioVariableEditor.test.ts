import { mount } from '@vue/test-utils'
import { h, nextTick, reactive } from 'vue'
import ElementPlus, { ElForm } from 'element-plus'
import { afterEach, describe, expect, it } from 'vitest'
import StudioVariableEditor from './StudioVariableEditor.vue'
import StudioVariableInsertButton from './StudioVariableInsertButton.vue'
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
    const onUpdate = (val: string) => {
      emitted.push(val)
      props.modelValue = val
    }
    const onInserted = (path: string) => inserted.push(path)
    const emitted: string[] = []
    const inserted: string[] = []
    const props = reactive({
      modelValue: '请处理 ',
      'onUpdate:modelValue': onUpdate,
      onVariableInserted: onInserted,
    })
    const wrapper = mountEditor(props)

    const textarea = wrapper.get('textarea')
    ;(textarea.element as HTMLTextAreaElement).value = '请处理 /que'
    ;(textarea.element as HTMLTextAreaElement).setSelectionRange(8, 8)
    await textarea.trigger('input')
    await nextTick()

    expect(wrapper.find('.sve-autocomplete').exists()).toBe(true)
    expect(wrapper.find('.sve-ac-item').text()).toContain('params.question')
    expect(wrapper.find('.sve-type-badge').text()).toBe('String')

    await textarea.trigger('compositionstart')
    await textarea.trigger('keydown', { key: 'Enter' })
    expect(inserted).toEqual([])
    await textarea.trigger('compositionend')
    await textarea.trigger('keydown', { key: 'Enter', isComposing: true })
    expect(inserted).toEqual([])
    await textarea.trigger('keydown', { key: 'Enter' })
    await nextTick()

    expect(emitted[emitted.length - 1]).toBe('请处理 {{ params.question }}')
    expect(inserted).toEqual(['params.question'])
    expect(wrapper.getComponent(StudioVariableEditor).emitted('input')).toBeUndefined()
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

  it('does not advertise prompt resolution in other node editors', () => {
    const wrapper = mountEditor({ modelValue: '{{prompt:rules@v1}}' })
    expect(wrapper.get('.sve-pill').classes()).toContain('is-unknown')
  })

  it('recognizes fixed, production, and bare prompt references without flagging them as unknown variables', async () => {
    const wrapper = mountEditor({
      allowPromptReferences: true,
      modelValue: '{{prompt:refund_policy@v2}} {{prompt:refund_policy@production}} {{prompt:tone_guide}} {{ params.question }}',
    })
    await nextTick()

    const pills = wrapper.findAll('.sve-pill')
    expect(pills).toHaveLength(4)
    expect(pills[0].classes()).toContain('is-prompt')
    expect(pills[0].classes()).not.toContain('is-unknown')
    expect(pills[0].find('.sve-pill-type').text()).toBe('Prompt')
    expect(pills[0].find('.sve-pill-name').text()).toBe('refund_policy@v2')

    expect(pills[1].classes()).toContain('is-prompt')
    expect(pills[1].classes()).not.toContain('is-unknown')
    expect(pills[1].find('.sve-pill-name').text()).toBe('refund_policy@production')

    expect(pills[2].classes()).toContain('is-prompt')
    expect(pills[2].classes()).not.toContain('is-unknown')
    expect(pills[2].find('.sve-pill-name').text()).toBe('tone_guide@production')

    expect(pills[3].classes()).not.toContain('is-prompt')
    expect(pills[3].classes()).not.toContain('is-unknown')
    expect(pills[3].find('.sve-pill-type').text()).toBe('String')
  })

  it('respects disabled ElForm parent and hides mutating controls', async () => {
    const wrapper = mountEditor({ modelValue: '只读内容' }, true)
    await nextTick()
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
    expect(wrapper.find('button[aria-label="快捷补全变量"]').exists()).toBe(false)
  })

  it.each([true, false])('guards template insertion with form disabled=%s', (disabled) => {
    const wrapper = mount({
      setup: () => () => h(ElForm, { disabled }, () =>
        h(StudioVariableInsertButton, { variableOptions: SAMPLE_OPTIONS })),
    }, { global: { plugins: [ElementPlus] } })
    wrappers.push(wrapper)
    const button = wrapper.getComponent(StudioVariableInsertButton)
    const state = (button.vm as unknown as { $: { setupState: { pick: (path: string) => void } } }).$.setupState
    state.pick('params.question')
    expect(button.emitted('insert')).toEqual(disabled ? undefined : [['{{ params.question }}']])
  })
})
