import { defineComponent, h, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

import AgentSkillSection from './AgentSkillSection.vue'
import { provideAgentEditor, useAgentEditor } from './useAgentEditor'
import type { AgentSkillBindingConfig } from '@/types/skill'

type AgentEditorContext = ReturnType<typeof useAgentEditor>

function mountSkillSection(
  bindings: AgentSkillBindingConfig[],
  options: { canBindSkills?: boolean } = {},
) {
  const openSkillPicker = vi.fn()
  const handleSkillRequiredChange = vi.fn((row: AgentSkillBindingConfig) => {
    if (row.required) row.enabled = true
  })
  const moveSkillBinding = vi.fn()
  const removeSkillBinding = vi.fn()

  const context = {
    router: { push: vi.fn() },
    isNew: false,
    activeConfigSection: ref('skills'),
    skillBindings: ref(bindings),
    skillPickerVisible: ref(false),
    skillPickerKeyword: ref(''),
    skillPickerLoading: ref(false),
    skillPickerRows: ref([]),
    skillReplaceTargetIndex: ref<number | null>(null),
    canBindSkills: ref(options.canBindSkills ?? true),
    canApproveSkillScripts: ref(false),
    canWriteAgent: ref(true),
    toggleSkillScriptPolicy: vi.fn(),
    openSkillPicker,
    loadSkillPicker: vi.fn(),
    canChooseSkillRow: vi.fn(() => true),
    chooseSkillRow: vi.fn(),
    handleSkillRequiredChange,
    moveSkillBinding,
    removeSkillBinding,
    skillSourceLabel: vi.fn((source?: string | null) => source || '未知'),
  } as unknown as AgentEditorContext

  const Host = defineComponent({
    setup() {
      provideAgentEditor(context)
      return () => h(AgentSkillSection)
    },
  })

  const wrapper = mount(Host, {
    global: {
      plugins: [ElementPlus],
    },
  })

  return {
    wrapper,
    openSkillPicker,
    handleSkillRequiredChange,
    moveSkillBinding,
    removeSkillBinding,
  }
}

describe('AgentSkillSection', () => {
  it('renders an actionable empty state when no skills are bound', async () => {
    const { wrapper, openSkillPicker } = mountSkillSection([])

    expect(wrapper.find('.capability-empty-state').exists()).toBe(true)
    expect(wrapper.text()).toContain('暂未添加 Skill')
    expect(wrapper.find('.skill-binding-card').exists()).toBe(false)

    const emptyButton = wrapper.find('.capability-empty-state button')
    expect(emptyButton.exists()).toBe(true)
    await emptyButton.trigger('click')
    expect(openSkillPicker).toHaveBeenCalledTimes(1)
  })

  it('renders structured skill cards with accurate script policy status and replace action', async () => {
    const { wrapper, openSkillPicker } = mountSkillSection([
      {
        skillId: 1,
        skillVersionId: 10,
        publisher: 'office-check-0b71e43',
        name: 'office-summary',
        displayName: '办公汇总验收',
        version: '1.0.0',
        hasScripts: true,
        activationMode: 'ALWAYS',
        scriptPolicy: 'DENY',
        required: true,
        enabled: true,
        priority: 0,
      },
      {
        skillId: 2,
        skillVersionId: 20,
        publisher: 'reachai',
        name: 'official-helper',
        displayName: '官方助手规范',
        version: '2.1.0',
        hasScripts: true,
        activationMode: 'MODEL_SELECTED',
        scriptPolicy: 'SANDBOX_REVIEWED',
        required: false,
        enabled: false,
        priority: 1,
      },
      {
        skillId: 3,
        skillVersionId: 30,
        publisher: 'reachai',
        name: 'plain-guide',
        displayName: '纯说明指南',
        version: '1.0.2',
        hasScripts: false,
        activationMode: 'MODEL_SELECTED',
        scriptPolicy: 'DENY',
        required: false,
        enabled: true,
        priority: 2,
      },
    ])

    const cards = wrapper.findAll('.skill-binding-card')
    expect(cards).toHaveLength(3)

    expect(cards[0].text()).toContain('办公汇总验收')
    expect(cards[0].text()).toContain('office-check-0b71e43/office-summary')
    expect(cards[0].text()).toContain('发布者未验证')
    expect(cards[0].text()).toContain('v1.0.0')
    expect(cards[0].text()).toContain('含脚本 · 暂不执行')
    expect(cards[0].text()).toContain('必须')
    expect(cards[0].classes()).not.toContain('is-disabled')

    expect(cards[1].text()).toContain('内置可信')
    expect(cards[1].text()).toContain('沙箱可执行')
    expect(cards[1].text()).toContain('已停用')
    expect(cards[1].classes()).toContain('is-disabled')

    expect(cards[2].text()).toContain('不含脚本')
    expect(cards[2].text()).toContain('可选')

    await cards[0].find('.skill-version-replace').trigger('click')
    expect(openSkillPicker).toHaveBeenCalledWith(0)
  })

  it('hides write controls in read-only mode', () => {
    const { wrapper } = mountSkillSection(
      [
        {
          skillId: 1,
          skillVersionId: 10,
          publisher: 'reachai',
          name: 'plain-guide',
          displayName: '纯说明指南',
          version: '1.0.0',
          hasScripts: false,
          activationMode: 'MODEL_SELECTED',
          scriptPolicy: 'DENY',
          required: false,
          enabled: true,
          priority: 0,
        },
      ],
      { canBindSkills: false },
    )

    expect(wrapper.find('.skill-version-replace').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('添加 Skill')
  })
})
