import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import { reactive } from 'vue'
import type { CanvasNodeData } from '@/types/studio'
import UserInputConfigPanel from './UserInputConfigPanel.vue'

describe('UserInputConfigPanel', () => {
  it('commits typed defaults and restores the last valid value on malformed input', async () => {
    const data = reactive<CanvasNodeData>({
      label: '输入', kind: 'userInput', configVersion: 2,
      userInputConfig: { outputAlias: 'params', fields: [
        { name: 'amount', type: 'integer' }, { name: 'notify', type: 'boolean' }, { name: 'tags', type: 'array' },
      ] },
    })
    const wrapper = mount(UserInputConfigPanel, { props: { data }, global: { plugins: [ElementPlus] } })
    const defaults = wrapper.findAll('input[placeholder="默认值"]')
    expect(defaults).toHaveLength(3)
    for (const [i, text] of ['0', 'false', '[]'].entries()) {
      await defaults[i].setValue(text)
      await defaults[i].trigger('change')
    }
    expect(data.userInputConfig!.fields.map(field => field.defaultValue)).toEqual([0, false, []])
    await defaults[0].setValue('1.5')
    await defaults[0].trigger('change')
    expect(data.userInputConfig!.fields[0].defaultValue).toBe(0)
    expect((defaults[0].element as HTMLInputElement).value).toBe('0')
    wrapper.unmount()
  })
})
