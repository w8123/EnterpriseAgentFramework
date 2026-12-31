import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import EmployeeWorkflowApps from './EmployeeWorkflowApps.vue'

function jsonResponse(data: unknown, status = 200) {
  return Promise.resolve(
    new Response(
      JSON.stringify(status === 200 ? { code: 200, data } : { code: status, message: data }),
      { status, headers: { 'Content-Type': 'application/json' } },
    ),
  )
}

describe('EmployeeWorkflowApps', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('labels fields with business names and links invalid input to its error', async () => {
    vi.stubGlobal('fetch', () => jsonResponse([{ workflowId: 'review', name: '核对', fields: [
      { name: 'qty', type: 'integer', description: '数量', required: true },
      { name: 'attachment', type: 'file', description: '附件' },
    ] }]))
    const wrapper = mount(EmployeeWorkflowApps, { attachTo: document.body, props: { getToken: async () => 'session' } })
    try {
      await flushPromises()
      const number = wrapper.get('input[type="number"]')
      expect(wrapper.get('label[for="' + number.attributes('id') + '"] span').text()).toBe('数量')
      expect(number.attributes('aria-required')).toBe('true')
      expect(wrapper.get('.emp-wf__native-file').attributes('aria-label')).toContain('附件')
      await wrapper.get('form').trigger('submit')
      expect(number.attributes('aria-invalid')).toBe('true')
      expect(document.getElementById(number.attributes('aria-describedby')!)?.textContent).toContain('数量')
      expect(document.activeElement).toBe(number.element)
    } finally { wrapper.unmount() }
  })

  it('loads authorized workflow apps, selects deep-linked workflow, and executes a run', async () => {
    const fetchMock = vi.fn((url: string, init?: RequestInit) => {
      if (url === '/api/employee-portal/workflows') {
        return jsonResponse([
          {
            workflowId: 'wf_other',
            projectCode: 'erp',
            systemName: '企业 ERP',
            name: '日常周报',
            version: 'v1.0',
            fields: [],
          },
          {
            workflowId: 'wf_contract',
            projectCode: 'erp',
            systemName: '企业 ERP',
            name: '合同风控助手',
            description: '自动审核合同违约条款',
            version: 'v1.2',
            fields: [
              { name: 'question', type: 'string', required: true, description: '待审核问题' },
              { name: 'attachment', type: 'file', required: false, description: '合同附件' },
            ],
          },
        ])
      }
      if (url === '/api/employee-portal/workflows/wf_contract/run') {
        expect(init?.method).toBe('POST')
        expect((init?.headers as Record<string, string>).Authorization).toBe('Bearer emp-sess-1')
        expect(JSON.parse(String(init?.body))).toMatchObject({
          inputs: { question: '检查付款周期' },
          message: '检查付款周期',
        })
        return jsonResponse({
          executionId: 'exec_9',
          traceId: 'trace_abc123456789',
          status: 'COMPLETED',
          success: true,
          answer: '审阅完成：付款周期为 30 天，无异常风险。',
        })
      }
      return jsonResponse('unexpected', 404)
    })
    vi.stubGlobal('fetch', fetchMock)

    const wrapper = mount(EmployeeWorkflowApps, {
      props: {
        getToken: () => Promise.resolve('emp-sess-1'),
        initialWorkflowId: 'wf_contract',
      },
      global: {
        stubs: {
          LiquidGlassButton: {
            props: ['nativeType', 'disabled'],
            template: '<button :type="nativeType || \'button\'" :disabled="disabled"><slot /></button>',
          },
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('合同风控助手')
    expect(wrapper.find('[data-workflow-id="wf_contract"].is-active').exists()).toBe(true)

    await wrapper.find('textarea').setValue('检查付款周期')
    await wrapper.find('form').trigger('submit.prevent')
    await flushPromises()

    expect(wrapper.find('[data-testid="emp-wf-result"]').text()).toContain('审阅完成：付款周期为 30 天')
  })
})
