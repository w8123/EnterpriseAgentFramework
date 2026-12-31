import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import EmployeeWorkflowApps from './EmployeeWorkflowApps.vue'

async function workspace() {
  const calls: Array<{ url: string; body: Record<string, unknown> }> = []
  let release!: () => void
  const hold = new Promise<void>(resolve => { release = resolve })
  const reply = (data: unknown) => new Response(JSON.stringify({ code: 200, data }), { status: 200 })
  vi.stubGlobal('fetch', async (url: string, init?: RequestInit) => {
    if (url.endsWith('/workflows')) return reply([
      { workflowId: 'A', name: '甲', fields: [] },
      { workflowId: 'B', name: '乙', fields: [] },
      { workflowId: 'C', name: '库存', fields: [
        { name: 'qty', type: 'integer', required: true },
        { name: 'approved', type: 'boolean', required: true },
      ] },
      { workflowId: 'D', name: '附件甲', fields: [{ name: 'file', type: 'file' }] },
      { workflowId: 'E', name: '附件乙', fields: [{ name: 'file', type: 'file' }] },
    ])
    if (url.endsWith('/files/upload')) {
      await hold
      return reply({ fileRef: 'file_A' })
    }
    calls.push({ url, body: JSON.parse(String(init?.body)) })
    if (url.includes('/A/')) await hold
    return reply({ success: true, status: 'COMPLETED', answer: url.includes('/A/') ? '甲结果' : '乙结果' })
  })
  const wrapper = mount(EmployeeWorkflowApps, {
    props: { getToken: async () => 'session' },
    global: { stubs: { LiquidGlassEmptyState: true, LiquidGlassButton: {
      props: ['nativeType', 'disabled', 'loading'],
      template: '<button :type="nativeType || \'button\'" :disabled="disabled || loading"><slot /></button>',
    } } },
  })
  await flushPromises()
  const select = (id: string) => wrapper.get('[data-workflow-id="' + id + '"]').trigger('click')
  const click = (label: string) => wrapper.findAll('button').find(b => b.text().includes(label))!.trigger('click')
  const batch = async (text: string) => {
    await wrapper.get('textarea').setValue(text)
    await click('开始批量运行')
    await flushPromises()
  }
  return { wrapper, select, click, batch, calls, release }
}

describe('employee workflow isolation', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('rejects the whole dataset before row one and converts true and false explicitly', async () => {
    const { wrapper, select, click, batch, calls } = await workspace()
    await select('C')
    await click('批量运行')
    for (const bad of ['1.9,TRUE', '2,maybe', '9007199254740993,0', '1e999,1', '3,']) {
      await batch('qty,approved\n9,1\n' + bad)
      expect(wrapper.get('[role="alert"]').text()).toContain('第 2 条')
      expect(calls).toEqual([])
    }
    await batch('qty,approved\n2,TRUE\n3,0')
    expect(calls.map(c => c.body.inputs)).toEqual([{ qty: 2, approved: true }, { qty: 3, approved: false }])
    wrapper.unmount()
  })

  it('keeps late answers and drafts with their original workflow', async () => {
    const { wrapper, release, select } = await workspace()
    await wrapper.get('textarea').setValue('甲草稿')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await select('B')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    release()
    await flushPromises()
    expect(wrapper.get('.emp-wf__answer').text()).toBe('乙结果')
    await select('A')
    expect(wrapper.get('.emp-wf__answer').text()).toBe('甲结果')
    expect(wrapper.get('textarea').element.value).toBe('甲草稿')
    wrapper.unmount()
  })

  it('sends per-row messages and exports only results from the selected workflow', async () => {
    const { wrapper, release, select, click, batch, calls } = await workspace()
    await wrapper.get('textarea').setValue('单次草稿')
    await click('批量运行')
    await batch('message\n第一行\n第二行')
    await select('B')
    release()
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('')
    expect(wrapper.findAll('.emp-wf__batch-preview')).toHaveLength(0)
    expect(calls.map(c => c.body.message)).toEqual(['第一行', '第二行'])
    await select('A')
    expect(wrapper.findAll('.emp-wf__batch-preview')).toHaveLength(2)
    let name = ''
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      name = this.download
    })
    await click('导出结果 CSV')
    expect(name).toBe('A-batch-results.csv')
    wrapper.unmount()
  })

  it('associates an in-flight upload only with its originating form', async () => {
    const { wrapper, select, release } = await workspace()
    await select('D')
    const input = wrapper.get('input[type="file"]')
    Object.defineProperty(input.element, 'files', { value: [new File(['abc'], 'a.txt')] })
    await input.trigger('change')
    await flushPromises()
    await select('E')
    release()
    await flushPromises()
    const field = () => (wrapper.get('.emp-wf__file-row input:not([type="file"])').element as HTMLInputElement).value
    expect(field()).toBe('')
    await select('D')
    expect(field()).toBe('file_A')
    wrapper.unmount()
  })
})
