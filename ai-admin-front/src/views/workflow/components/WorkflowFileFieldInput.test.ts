import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import WorkflowFileFieldInput from './WorkflowFileFieldInput.vue'

describe('WorkflowFileFieldInput', () => {
  it('allows URL input, shows inline data-URI preview, and rejects oversized local files', async () => {
    const wrapper = mount(WorkflowFileFieldInput, {
      props: {
        modelValue: '',
        maxBytes: 1024,
      },
      global: { plugins: [ElementPlus] },
    })

    // Oversized file should show alert and NOT emit update:modelValue
    const bigFile = new File([new Uint8Array(2048)], 'big.pdf', { type: 'application/pdf' })
    const inputEl = wrapper.find('input[type="file"]').element as HTMLInputElement
    Object.defineProperty(inputEl, 'files', { value: [bigFile], configurable: true })
    await wrapper.find('input[type="file"]').trigger('change')
    expect(wrapper.text()).toContain('超过')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()

    // Inline data-URI image preview renders thumbnail & clear button
    await wrapper.setProps({ modelValue: 'data:image/png;base64,iVBORw0KGgo=' })
    expect(wrapper.find('img.wf-file-thumb').exists()).toBe(true)
    const clearBtn = wrapper.findAll('button').find((b) => b.text().includes('清除'))
    expect(clearBtn).toBeDefined()
    await clearBtn!.trigger('click')
    expect(wrapper.emitted('update:modelValue')?.[0]).toEqual([''])

    // Valid local file encodes to Data URI via FileReader
    const smallFile = new File(['hello'], 'note.txt', { type: 'text/plain' })
    const mockRead = vi.spyOn(FileReader.prototype, 'readAsDataURL').mockImplementation(function (this: FileReader) {
      Object.defineProperty(this, 'result', { value: 'data:text/plain;base64,aGVsbG8=', configurable: true })
      this.onload?.(new ProgressEvent('load') as ProgressEvent<FileReader>)
    })
    Object.defineProperty(inputEl, 'files', { value: [smallFile], configurable: true })
    await wrapper.find('input[type="file"]').trigger('change')
    expect(wrapper.emitted('update:modelValue')?.slice(-1)[0]).toEqual(['data:text/plain;base64,aGVsbG8='])
    mockRead.mockRestore()
  })
})
