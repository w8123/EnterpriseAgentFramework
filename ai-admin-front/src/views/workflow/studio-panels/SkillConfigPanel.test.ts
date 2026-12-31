import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { reactive } from 'vue'
import { expect, it, vi } from 'vitest'
import type { ModelInstance } from '@/types/model'
import type { CanvasNodeData } from '@/types/studio'
import { graphConfigToNodeData } from '@/utils/studio/fromGraphNode'
import { getAgentSkillFilePreview, listBindableAgentSkillVersions } from '@/api/skill'
import SkillConfigPanel from './SkillConfigPanel.vue'

vi.mock('@/api/skill', () => ({
  listBindableAgentSkillVersions: vi.fn().mockResolvedValue({ data: [] }),
  getAgentSkillFilePreview: vi.fn(),
}))

it('保留目录外的模型，切换和清空时不改动 Skill 与版本绑定', async () => {
  const saved = 'team-model'
  const ids = ['98fd6fff-6379-4961-b068-665ceff4be13', '009', '9']
  const data = reactive<CanvasNodeData>(graphConfigToNodeData('skill', '分析', {
    skillId: 7, skillVersionId: 14, mode: 'AI', modelInstanceId: saved,
  }, {}))
  const wrapper = mount(SkillConfigPanel, {
    props: { data, modelOptions: ids.map(id => ({ id, name: id, modelName: 'test' } as ModelInstance)) },
    global: { plugins: [ElementPlus], stubs: { SandboxEnvironmentSelect: true, StudioVariableInsertButton: true } },
  })
  try {
    await flushPromises()
    const select = wrapper.findAllComponents({ name: 'ElSelect' })
      .find(item => item.attributes('data-testid') === 'skill-model-select')!
    const optionIds = () => select.findAllComponents({ name: 'ElOption' }).map(item => item.props('value'))
    expect(select.props('modelValue')).toBe(saved)
    expect(optionIds()).toEqual([...ids, saved])
    for (const id of ids) {
      select.vm.$emit('update:modelValue', id)
      await flushPromises()
      expect(data.skillConfig?.modelInstanceId).toBe(id)
      expect(select.props('modelValue')).toBe(id)
      expect(optionIds()).toEqual(ids)
    }
    select.vm.$emit('update:modelValue', undefined)
    await flushPromises()
    expect(data.skillConfig).not.toHaveProperty('modelInstanceId')
    expect(data.skillConfig).toMatchObject({ skillId: 7, skillVersionId: 14 })
  } finally {
    wrapper.unmount()
  }
})

it('drops stale scope catalogs and previews and never offers unlisted versions for binding', async () => {
  let catalogReady!: () => void
  let previewReady!: () => void
  const row = { skill: { id: 7, publisher: 'test', name: 'read' }, version: { id: 15, version: '1.5' } }
  vi.mocked(listBindableAgentSkillVersions).mockImplementationOnce(() => new Promise(resolve => {
    catalogReady = () => resolve({ data: [{ ...row, version: { id: 99, version: 'stale' } }] } as never)
  })).mockResolvedValueOnce({ data: [row] } as never)
  vi.mocked(getAgentSkillFilePreview).mockImplementationOnce(() => new Promise(resolve => {
    previewReady = () => resolve({ data: { content: 'old' } } as never)
  })).mockResolvedValueOnce({ data: { content: 'current' } } as never)
  const data = reactive<CanvasNodeData>(graphConfigToNodeData('skill', '分析', {
    skillId: 7, skillVersionId: 14, mode: 'AI', modelInstanceId: 'uuid',
  }, {}))
  const wrapper = mount(SkillConfigPanel, {
    props: { data, requestScopeKey: 'a', projectCode: 'orders',
      modelOptions: [{ id: 'uuid', name: 'model', modelName: 'test' } as ModelInstance] },
    global: { plugins: [ElementPlus], stubs: { SandboxEnvironmentSelect: true, StudioVariableInsertButton: true } },
  })
  try {
    await wrapper.get('[data-testid="skill-doc-toggle"]').trigger('click')
    await wrapper.setProps({ requestScopeKey: 'b' })
    await flushPromises()
    await wrapper.get('[data-testid="skill-doc-toggle"]').trigger('click')
    await flushPromises()
    catalogReady()
    previewReady()
    await flushPromises()
    expect(wrapper.get('[data-testid="skill-doc-content"]').text()).toBe('current')
    const select = wrapper.findAllComponents({ name: 'ElSelect' })
      .find(item => item.attributes('data-testid') === 'skill-version-select')!
    const opts = select.findAllComponents({ name: 'ElOption' })
    expect(opts.map(item => item.props('value'))).toEqual([15, 14])
    expect(opts[1].props('disabled')).toBe(true)
    select.vm.$emit('update:modelValue', 99)
    expect(data.skillConfig?.skillVersionId).toBe(14)
    select.vm.$emit('update:modelValue', 15)
    expect(data.skillConfig?.skillVersionId).toBe(15)
  } finally {
    wrapper.unmount()
  }
})
