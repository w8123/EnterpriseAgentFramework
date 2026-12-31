import { describe, expect, it, afterEach, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import UnifiedInteractionRenderer from '../components/UnifiedInteractionRenderer.vue'
import { APPROVAL_STATUS_FETCHER } from '../core/approvalStatusContext'
import {
  registerCustomInteractionRenderer,
  unregisterCustomInteractionRenderer,
} from '../renderers/interactionRegistry'

describe('UnifiedInteractionRenderer DOM', () => {
  afterEach(() => {
    unregisterCustomInteractionRenderer('host.test-card')
  })

  it('disables confirmation when the approval says its content is incomplete', async () => {
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request: {
      schemaVersion: '1.0', interactionId: 'ix-incomplete', component: 'confirm',
      message: '请核对操作内容', extension: { approvalBlocked: true },
    } } })
    expect(wrapper.text()).toContain('操作内容未能完整展示')
    const confirm = wrapper.findAll('button').find(button => button.text() === '确认')!
    expect((confirm.element as HTMLButtonElement).disabled).toBe(true)
    await confirm.trigger('click')
    expect(wrapper.emitted('submit')).toBeUndefined()
    expect(wrapper.findAll('button').find(button => button.text() === '拒绝')?.attributes('disabled')).toBeUndefined()
  })

  it('presents only paired inputs without changing the approval decision payload', async () => {
    const request = {
      schemaVersion: '1.0' as const, interactionId: 'spv_1', component: 'confirm',
      message: '确认申请', extension: { kind: 'SUPERVISOR_POLICY_APPROVAL', approvalBlocked: false },
      data: { riskLevel: 'WRITE', comparisonKeys: ['contact.name'], arguments: {
        'before.contact.name': '甲班', 'after.contact.name': '<b>乙班</b>', 'before.id': '123',
      } },
    }
    const wrapper = mount(UnifiedInteractionRenderer, { props: { request } })
    const table = wrapper.get('table')
    expect(table.text()).toContain('甲班')
    expect(table.text()).toContain('<b>乙班</b>')
    expect(table.find('b').exists()).toBe(false)
    expect(table.text()).not.toContain('123')
    expect(wrapper.text()).toContain('写入操作')
    await wrapper.get('button.is-primary').trigger('click')
    expect(wrapper.emitted('submit')?.[0]).toEqual(['confirm', { confirm: true }])
    await wrapper.setProps({ state: 'resolved', result: { action: 'confirm' } })
    expect(wrapper.text()).toContain('执行结果请查看后续回执')
    await wrapper.setProps({ state: 'failed', retryable: true, request: {
      ...request, extension: { ...request.extension, approvalBlocked: true },
    } })
    expect(wrapper.find('table').exists()).toBe(false)
    await wrapper.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    expect(wrapper.emitted('submit')).toHaveLength(1)
    await wrapper.findAll('button').find(b => b.text() === '拒绝')!.trigger('click')
    expect(wrapper.emitted('submit')?.[1]).toEqual(['reject', { confirm: false }])
  })

  it('ignores stale and mismatched decisions when the assigned approval changes', async () => {
    let finish!: (value: unknown) => void
    const fetcher = vi.fn().mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
      .mockResolvedValueOnce({ interactionId: 'old', status: 'APPROVED' })
    const request = { schemaVersion: '1.0' as const, interactionId: 'old', component: 'approval_pending' }
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: { request, state: 'waiting' },
      global: { provide: { [APPROVAL_STATUS_FETCHER as symbol]: () => fetcher } },
    })
    await wrapper.setProps({ request: { ...request, interactionId: 'new' } })
    finish({ interactionId: 'old', status: 'APPROVED', comment: '旧审批留言' })
    await flushPromises()
    expect(fetcher.mock.calls.map(call => call[0])).toEqual(['old', 'new'])
    expect(wrapper.emitted('submit')).toBeUndefined()
    expect(wrapper.text()).not.toContain('旧审批留言')
    expect(wrapper.findAll('button').map(button => button.text())).toEqual(['撤回'])
    wrapper.unmount()
  })

  it('isolates radio name by interactionId', () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-radio-1',
          component: 'choice',
          fields: [{
            key: 'opt',
            label: 'Opt',
            type: 'select',
            options: [
              { value: 'a', label: 'A' },
              { value: 'b', label: 'B' },
            ],
          }],
        },
      },
    })
    const radios = wrapper.findAll('input[type="radio"]')
    expect(radios.length).toBe(2)
    expect(radios[0].attributes('name')).toBe('reachai-choice-ix-radio-1')
  })

  it('prefills multi_select and validates required', async () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-ms',
          component: 'multi_select',
          fields: [{
            key: 'tags',
            label: 'Tags',
            type: 'multi_select',
            required: true,
            options: [
              { value: 'x', label: 'X' },
              { value: 'y', label: 'Y' },
            ],
          }],
          prefilled: { tags: ['x'] },
        },
      },
    })
    const checks = wrapper.findAll('input[type="checkbox"]')
    expect((checks[0].element as HTMLInputElement).checked).toBe(true)

    const formWrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-req',
          component: 'form',
          fields: [{ key: 'name', label: '姓名', type: 'string', required: true }],
        },
      },
    })
    const form = formWrapper.get('form')
    expect(form.attributes()).toHaveProperty('novalidate')
    await form.trigger('submit.prevent')
    expect(formWrapper.text()).toContain('请填写必填项')
    const input = formWrapper.get('input[type="text"]')
    const error = formWrapper.get('[role="alert"]')
    expect(input.attributes('aria-invalid')).toBe('true')
    expect(input.attributes('aria-describedby')).toBe(error.attributes('id'))
  })

  it('allows decimal number fields while keeping integer fields integral', async () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-number-step',
          component: 'form',
          fields: [
            { key: 'latitude', label: '纬度', type: 'number', required: true },
            { key: 'days', label: '天数', type: 'integer', required: true },
          ],
          prefilled: { latitude: 39.9042, days: 3 },
        },
      },
    })

    const inputs = wrapper.findAll('input[type="number"]')
    expect(inputs[0].attributes('step')).toBe('any')
    expect(inputs[1].attributes('step')).toBe('1')

    await wrapper.find('form').trigger('submit.prevent')
    expect(wrapper.emitted('submit')?.[0]).toEqual([
      'submit',
      { latitude: 39.9042, days: 3 },
    ])
  })

  it('renders declared table columns', () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-table',
          component: 'table',
          schema: {
            columns: [
              { key: 'name', label: '名称' },
              { key: 'age', label: '年龄' },
            ],
          },
          data: [{ name: 'Alice', age: 18, extra: 'hidden-prefer-declared' }],
        },
      },
    })
    expect(wrapper.text()).toContain('名称')
    expect(wrapper.text()).toContain('年龄')
    expect(wrapper.text()).toContain('Alice')
  })

  it('renders schema-driven list cards from a paged response and expands them', async () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-list-card',
          component: 'list_card',
          title: '查询结果',
          data: {
            total: 10,
            records: [
              { id: 't1', teamName: '一组', managerName: '张三', enabled: true },
              { id: 't2', teamName: '二组', managerName: '李四', enabled: false },
            ],
          },
          schema: {
            itemKey: 'id',
            titleField: 'teamName',
            initialVisibleCount: 1,
            status: {
              field: 'enabled',
              valueMap: { true: '已启用', false: '已停用' },
              toneMap: { true: 'success', false: 'neutral' },
            },
            fields: [{ key: 'managerName', label: '负责人' }],
          },
        },
      },
    })

    expect(wrapper.text()).toContain('共 10 条')
    expect(wrapper.text()).toContain('一组')
    expect(wrapper.text()).toContain('负责人')
    expect(wrapper.text()).toContain('张三')
    expect(wrapper.text()).toContain('已启用')
    expect(wrapper.text()).not.toContain('二组')
    expect(wrapper.find('.reachai-interaction__status-chip').classes()).toContain('is-success')

    await wrapper.find('.reachai-interaction__list-toggle').trigger('click')
    expect(wrapper.text()).toContain('二组')
    expect(wrapper.text()).toContain('李四')
    expect(wrapper.text()).toContain('收起')
  })

  it('mounts registered custom renderer into DOM', () => {
    registerCustomInteractionRenderer('host.test-card', () => defineComponent({
      name: 'HostTestCard',
      setup() {
        return () => h('div', { class: 'host-test-card' }, 'CUSTOM_OK')
      },
    }))
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-custom',
          component: 'custom',
          extension: { rendererKey: 'host.test-card' },
        },
      },
    })
    expect(wrapper.find('.host-test-card').exists()).toBe(true)
    expect(wrapper.text()).toContain('CUSTOM_OK')
  })

  it('hides actions for readonly display cards', () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-ro',
          component: 'table',
          data: [{ a: 1 }],
        },
      },
    })
    expect(wrapper.findAll('button').length).toBe(0)
  })

  it('renders USER_CHOICE options from top-level request.options and submits selected option', async () => {
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-user-choice',
          component: 'choice',
          title: '请选择处理方案',
          options: [
            { value: 'fast', label: '快速通道', description: '自动放行' },
            { value: 'manual', label: '人工复核' },
          ],
        },
      },
    })
    const radios = wrapper.findAll('input[type="radio"]')
    expect(radios).toHaveLength(2)
    expect(wrapper.text()).toContain('快速通道')
    expect(wrapper.text()).toContain('自动放行')

    const chooseBtn = wrapper.findAll('button').find((b) => b.text() === '选择')!
    await chooseBtn.trigger('click')
    expect(wrapper.text()).toContain('请选择一项')
    expect(wrapper.emitted('submit')).toBeUndefined()

    await radios[1]!.setValue(true)
    await chooseBtn.trigger('click')
    expect(wrapper.emitted('submit')?.[0]).toEqual(['choose', { value: 'manual' }])
  })

  it('auto-continues assigned approval polling on TIMED_OUT and renders CONTINUED_TIMEOUT status copy', async () => {
    const fetcher = vi.fn().mockResolvedValue({
      interactionId: 'ix-timeout-1',
      status: 'TIMED_OUT',
      sessionStatus: 'WAITING_USER',
    })
    const wrapper = mount(UnifiedInteractionRenderer, {
      props: {
        request: {
          schemaVersion: '1.0',
          interactionId: 'ix-timeout-1',
          component: 'approval_pending',
          title: '主管审批',
          extension: { assignedApproval: { assignees: 'alice', status: 'PENDING' } },
        },
        state: 'waiting',
      },
      global: {
        provide: {
          [APPROVAL_STATUS_FETCHER as symbol]: () => fetcher,
        },
      },
    })
    await flushPromises()
    expect(fetcher).toHaveBeenCalledWith('ix-timeout-1')
    expect(wrapper.emitted('submit')?.[0]).toEqual(['continue', {}])
    expect(wrapper.text()).toContain('审批已超时，正在按超时分支继续执行')

    await wrapper.setProps({ state: 'resolved' })
    expect(wrapper.text()).toContain('审批已超时，已按超时分支继续执行')
    wrapper.unmount()
  })
})
