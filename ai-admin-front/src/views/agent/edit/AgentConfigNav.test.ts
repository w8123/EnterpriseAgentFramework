import { defineComponent, h, ref } from 'vue'
import { DOMWrapper, enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { afterEach, describe, expect, it, vi } from 'vitest'
import AgentConfigNav from './AgentConfigNav.vue'
import { provideAgentEditor, type AgentConfigSection, type AgentEditor } from './useAgentEditor'

enableAutoUnmount(afterEach)

async function mountNavigation(initial: AgentConfigSection = 'decision', writable = true, independent = false) {
  const activeConfigSection = ref(initial)
  const openA2aBindingDialog = vi.fn()
  const editor = {
    activeConfigSection,
    showConfigSection: (key: AgentConfigSection) => { activeConfigSection.value = key },
    generalWorkflowEntries: ref([]), staleWorkflowTools: ref([]), knowledgeTools: ref([]), skillBindings: ref([]),
    remoteAgentBindings: ref([{}]), handoffAgents: ref([{}]),
    canWriteAgent: ref(writable), independentAgent: ref(independent), canBindRemote: ref(writable && !independent), openA2aBindingDialog,
    isNew: false, advancedSettingsVisible: ref(false),
  } as unknown as AgentEditor
  const wrapper = mount(defineComponent({
    setup() {
      provideAgentEditor(editor)
      return () => h(AgentConfigNav)
    },
  }), {
    attachTo: document.body,
    global: { plugins: [ElementPlus], stubs: { LiquidGlassLayer: true } },
  })
  await flushPromises()
  const [trigger, addCapability] = wrapper.findAll('button[aria-haspopup="menu"]')
  async function openMenu(button = trigger) {
    await button.trigger('click')
    await flushPromises()
    const id = button.attributes('aria-controls')
    return new DOMWrapper(document.body).findAll(`#${id} [role="menuitem"]`)
  }
  return { wrapper, openMenu, trigger, addCapability, activeConfigSection, openA2aBindingDialog }
}

describe('Agent configuration navigation', () => {
  it('omits collaboration for an independent application', async () => {
    const { wrapper, openMenu } = await mountNavigation('decision', true, true)
    expect((await openMenu()).some(item => item.text().includes('协作'))).toBe(false)
    wrapper.unmount()
  })

  it('keeps sandbox next to skills and lists the other sections first in the complete menu', async () => {
    const { wrapper, openMenu, trigger, activeConfigSection } = await mountNavigation()
    const shortcuts = ['对话与决策', '项目能力', 'API 市场', '流程调用', '知识问答', '技能绑定', '沙箱', '记忆']
    const extras = ['插件扩展', '协作', '任务委派', '钩子与护栏', '流程改进']
    expect(wrapper.findAll('nav button').map(button => button.text())).toEqual(shortcuts)
    const items = await openMenu()
    expect(items.map(item => item.text().replace(/\s*\d+$/, ''))).toEqual([
      ...extras, ...shortcuts, '基本信息', '高级运行设置',
    ])
    expect(items[1].get('small').text()).toBe('2')
    for (const [index, label] of extras.entries()) {
      const option = index === 0 ? items[index] : (await openMenu())[index]
      await option.trigger('click')
      expect(trigger.text()).toContain(label)
      expect(option.attributes('aria-current')).toBe('true')
      expect(wrapper.find('nav [aria-pressed="true"]').exists()).toBe(false)
    }
    await wrapper.get('#tab-decision').trigger('keydown', { key: 'ArrowLeft' })
    expect(activeConfigSection.value).toBe('memory')
    expect(wrapper.get('#tab-memory').attributes('aria-pressed')).toBe('true')
    await wrapper.get('#tab-sandbox').trigger('click')
    expect(activeConfigSection.value).toBe('sandbox')
    expect(wrapper.get('#tab-sandbox').attributes('aria-pressed')).toBe('true')
    expect(trigger.text()).toBe('全部配置')
  })

  it('identifies a section opened directly and preserves read-only controls', async () => {
    const { wrapper, openMenu, trigger } = await mountNavigation('middleware', false)
    expect(trigger.text()).toContain('钩子与护栏')
    expect((await openMenu()).map(item => item.text())).not.toContain('基本信息')
    expect(wrapper.text()).not.toContain('添加能力')
  })

  it('still opens collaboration from Add capability', async () => {
    const { openMenu, addCapability, trigger, openA2aBindingDialog } = await mountNavigation()
    const actions = await openMenu(addCapability)
    await actions.find(item => item.text() === '添加协作 Agent')!.trigger('click')
    expect(trigger.text()).toContain('协作')
    expect(openA2aBindingDialog).toHaveBeenCalledOnce()
  })
})
