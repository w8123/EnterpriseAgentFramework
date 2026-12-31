import { describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { reactive } from 'vue'
import type { CanvasNodeData } from '@/types/studio'
import VariableAssignConfigPanel from './VariableAssignConfigPanel.vue'

function variableData(values: Pick<CanvasNodeData, 'assignments' | 'variableOperations'>): CanvasNodeData {
  return reactive({ label: '赋值', kind: 'variable', configVersion: 2, ...values } as const)
}

function mountPanel(data: CanvasNodeData) {
  return mount(VariableAssignConfigPanel, {
    props: { data, nodeId: 'assign_1' },
    global: { plugins: [ElementPlus] },
  })
}

describe('VariableAssignConfigPanel storage', () => {
  it('opens canonical data without replacing references or adding fields', async () => {
    const data = variableData({ variableOperations: [{ target: 'n', operator: 'increment', value: 2 }] })
    const operations = data.variableOperations
    const wrapper = mountPanel(data)
    await flushPromises()
    expect(data.variableOperations).toBe(operations)
    expect(data).not.toHaveProperty('assignments')

    const simple = variableData({ assignments: { ready: false } })
    const assignments = simple.assignments
    await wrapper.setProps({ data: simple, nodeId: 'assign_2' })
    expect(simple.assignments).toBe(assignments)
    expect(simple).not.toHaveProperty('variableOperations')
    const empty = variableData({})
    await wrapper.setProps({ data: empty, nodeId: 'assign_3' })
    expect(empty).not.toHaveProperty('assignments')
    expect(empty).not.toHaveProperty('variableOperations')
    expect(wrapper.findAll('.assign-row')).toHaveLength(0)
    wrapper.unmount()
  })

  it.each([
    { assignments: { stale: 'input' }, variableOperations: [{ target: 'n', operator: 'increment', value: 2 }] },
    { assignments: { n: 2 }, variableOperations: [{ target: 'n', operator: 'increment', value: 2 }] },
    { assignments: { n: 2, 'var.n': 10 } },
    { assignments: {}, variableOperations: [] },
    { assignments: { 'sys.account': 'bad' } },
    { assignments: [] },
    { variableOperations: {} },
    { variableOperations: [{ target: 'n', operator: 'increment', value: 2 }, null] },
    { variableOperations: [{ target: ' ', operator: 'clear' }] },
    { variableOperations: [{ target: 'n', operator: 'typo' }] },
    { variableOperations: [{ target: 'n', operator: 'overwrite', value: 2 }] },
    { variableOperations: [{ target: 'n', operator: 'add', value: 2 }] },
    { variableOperations: [{ target: 'n', operator: 'subtract', value: 2 }] },
  ])('blocks invalid source without changing it on open or switching nodes: %j', async (invalid) => {
    const original = structuredClone(invalid)
    const data = variableData(invalid as unknown as Pick<CanvasNodeData, 'assignments' | 'variableOperations'>)
    const wrapper = mountPanel(data)
    await flushPromises()
    expect(wrapper.get('[data-testid="variable-assign-config-error"]').text()).toBeTruthy()
    expect(wrapper.find('.assign-row').exists()).toBe(false)
    expect(wrapper.find('.field-table-head .el-button').exists()).toBe(false)
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([
      { nodeId: 'assign_1', valid: false, message: expect.any(String) },
    ])
    expect(data).toMatchObject(original)
    await wrapper.setProps({ data: variableData({ assignments: { n: 1 } }), nodeId: 'assign_2' })
    expect(wrapper.find('[data-testid="variable-assign-config-error"]').exists()).toBe(false)
    expect(wrapper.findAll('.assign-row')).toHaveLength(1)
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([{ nodeId: 'assign_2', valid: true }])
    expect(data).toMatchObject(original)
    wrapper.unmount()
  })

  it('removes the other field only after a valid edit', async () => {
    const data = variableData({
      assignments: {},
      variableOperations: [{ target: 'n', operator: 'increment', value: 2 }],
    })
    const operations = data.variableOperations
    const wrapper = mountPanel(data)
    await flushPromises()
    expect(data.assignments).toEqual({})
    expect(data.variableOperations).toBe(operations)
    const changeOperator = async (value: string) => {
      const operator = wrapper.findAllComponents({ name: 'ElSelect' })[1]!
      operator.vm.$emit('update:modelValue', value)
      operator.vm.$emit('change', value)
      await flushPromises()
    }
    await changeOperator('set')
    expect(data.assignments).toEqual({ n: 2 })
    expect(data).not.toHaveProperty('variableOperations')
    await changeOperator('increment')
    expect(data).not.toHaveProperty('assignments')
    expect(data.variableOperations).toEqual([{ target: 'n', operator: 'increment', value: 2 }])
    wrapper.unmount()
  })

  it('keeps the original map when the operation list is empty', async () => {
    const data = variableData({ assignments: { ready: false }, variableOperations: [] })
    const assignments = data.assignments
    const wrapper = mountPanel(data)
    await flushPromises()
    expect(data.assignments).toBe(assignments)
    expect(data.variableOperations).toEqual([])
    expect(wrapper.findAll('.assign-row')).toHaveLength(1)
    wrapper.unmount()
  })

  it('keeps repeated sets on reopen and switches back to a map when one is removed', async () => {
    const data = variableData({ variableOperations: [
      { target: 'n', operator: 'set', value: 0 },
      { target: 'n', operator: 'set', value: 1 },
    ] })
    const wrapper = mountPanel(data)
    await flushPromises()
    expect(wrapper.findAll('.assign-row')).toHaveLength(2)
    await wrapper.get('.assign-row .el-button').trigger('click')
    expect(data.assignments).toEqual({ n: 1 })
    expect(data).not.toHaveProperty('variableOperations')
    await wrapper.get('.assign-row .el-button').trigger('click')
    expect(data.assignments).toEqual({ n: 1 })
    expect(wrapper.findAll('.assign-row')).toHaveLength(0)
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([
      { nodeId: 'assign_1', valid: false, message: expect.stringContaining('至少') },
    ])
    await wrapper.get('.field-table-head .el-button').trigger('click')
    expect(data.assignments).toEqual({ var_field_1: 'input' })
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([{ nodeId: 'assign_1', valid: true }])
    wrapper.unmount()
  })

  it('keeps all ordered sets when editing and rejects a blank target without losing the row', async () => {
    const data = variableData({ variableOperations: [
      { target: 'n', operator: 'set', value: 10 },
      { target: 'after', operator: 'set', value: 'var.n' },
    ] })
    const wrapper = mountPanel(data)
    const original = data.variableOperations
    const target = wrapper.get('.assign-row .el-input input')
    await target.setValue(' ')
    await target.trigger('change')
    await flushPromises()
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([
      { nodeId: 'assign_1', valid: false, message: expect.stringContaining('目标变量') },
    ])
    expect(data.variableOperations).toBe(original)
    expect(wrapper.findAll('.assign-row')).toHaveLength(2)
    await target.setValue('var.n')
    await target.trigger('change')
    await flushPromises()
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([{ nodeId: 'assign_1', valid: true }])
    expect(data.variableOperations).toEqual([
      { target: 'var.n', operator: 'set', value: 10 },
      { target: 'after', operator: 'set', value: 'var.n' },
    ])
    expect(data).not.toHaveProperty('assignments')
    wrapper.unmount()
  })

  it('blocks invalid JSON without changing operations and clears the error after a valid edit', async () => {
    const data = variableData({ variableOperations: [{ target: 'items', operator: 'append', value: [0] }] })
    const operations = data.variableOperations
    const wrapper = mountPanel(data)
    const changeJson = async (value: string) => {
      const input = wrapper.get('textarea')
      await input.setValue(value)
      await input.trigger('change')
      await flushPromises()
    }
    await changeJson('[1,]')
    expect(wrapper.get('[data-testid="variable-assign-json-error"]').text()).toContain('JSON')
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([
      { nodeId: 'assign_1', valid: false, message: expect.stringContaining('JSON') },
    ])
    expect(data.variableOperations).toBe(operations)
    expect(data).not.toHaveProperty('assignments')
    await changeJson('[false, null]')
    expect(wrapper.find('[data-testid="variable-assign-json-error"]').exists()).toBe(false)
    expect(wrapper.emitted('validation-change')?.slice(-1)[0]).toEqual([{ nodeId: 'assign_1', valid: true }])
    expect(data.variableOperations).toEqual([{ target: 'items', operator: 'append', value: [false, null] }])
    expect(data).not.toHaveProperty('assignments')
    wrapper.unmount()
  })
})

describe('VariableAssignConfigPanel variable choices', () => {
  it('keeps human-readable labels while assigning the canonical expression value', async () => {
    const data = {
      label: '接收返回值', kind: 'variable' as const, configVersion: 2 as const,
      assignments: { scalar_result: 'lastOutput' },
    }
    const wrapper = mount(VariableAssignConfigPanel, {
      props: {
        data,
        variableOptions: [
          'lastOutput',
          { value: 'nodeOutput.scalar', label: '标量只读方法 · 标量返回值', group: '节点输出' },
        ],
      },
      global: { plugins: [ElementPlus] },
    })
    const selects = wrapper.findAllComponents({ name: 'ElSelect' })
    expect(selects[1]!.props('fitInputWidth')).toBe(true)
    const options = selects[1]!.findAllComponents({ name: 'ElOption' })
    expect(selects[1]!.props('popperClass')).toBe('workflow-variable-assign-options')
    expect(options.map((option) => option.props('label'))).toContain('标量只读方法 · 标量返回值')
    expect(options.map((option) => option.props('label'))).toContain('lastOutput')
    selects[1]!.vm.$emit('update:modelValue', 'nodeOutput.scalar')
    selects[1]!.vm.$emit('change', 'nodeOutput.scalar')
    await flushPromises()
    expect(data.assignments.scalar_result).toBe('nodeOutput.scalar')
    wrapper.unmount()
  })
})
