import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import AiHandoffButton from '@/components/ai-access/AiHandoffButton.vue'
import StudioHeader from './StudioHeader.vue'

const baseProps = {
  displayName: '产品库存查询', visibilityLabel: '已发布 v1.0.0', validationLabel: '通过',
  validationTagType: 'success' as const, keySlug: 'product-stock-query', projectCode: 'yudao-erp',
  saveStateClass: {}, saveBadgeText: '已发布 v1.0.0', readOnly: true, canPublish: false, debugLoading: false,
  readOnlyTrial: false, validating: false, saving: false, releaseChecking: false,
  showPageAssistantSync: false, pageAssistantSyncing: false,
}

function render(extra: Record<string, unknown> = {}) {
  return mount(StudioHeader, { props: { ...baseProps, ...extra }, global: { plugins: [ElementPlus] } })
}

describe('StudioHeader 只读角色', () => {
  it('只读查看时不显示保存、发布和调试，只留校验并标出「只读查看」', () => {
    const wrapper = render({ viewOnly: true, hideRun: true })
    expect(wrapper.text()).toContain('只读查看')
    expect(wrapper.find('.studio-validate-button').exists()).toBe(true)
    expect(wrapper.find('.studio-save-button').exists()).toBe(false)
    expect(wrapper.find('.studio-publish-button').exists()).toBe(false)
    expect(wrapper.find('.studio-run-button').exists()).toBe(false)
  })

  it('代码定义保持只读，发布角色可以发布已同步的草稿', async () => {
    const wrapper = render({ codeDefined: true, viewOnly: true, canPublish: true })
    expect(wrapper.text()).toContain('代码定义')
    expect(wrapper.find('.studio-save-button').exists()).toBe(false)
    await wrapper.get('.studio-publish-button').trigger('click')
    expect(wrapper.emitted('publish')).toHaveLength(1)
  })

  it('存在只读试运行目标时仍提供下拉切换沙箱调试模式', () => {
    const trialWrapper = render({ readOnly: false, readOnlyTrial: true })
    expect(trialWrapper.find('.studio-run-button').exists()).toBe(true)
    expect(trialWrapper.find('.studio-run-mode-trigger').exists()).toBe(true)

    const sandboxWrapper = render({ readOnly: false, readOnlyTrial: false })
    expect(sandboxWrapper.find('.studio-run-button').exists()).toBe(true)
    expect(sandboxWrapper.find('.studio-run-mode-trigger').exists()).toBe(false)
  })

  it('可编辑时展示 AI 交接入口并传入工作流上下文，只读或代码定义时隐藏', () => {
    const editableWrapper = render({ viewOnly: false, codeDefined: false })
    const handoff = editableWrapper.findComponent(AiHandoffButton)
    expect(handoff.exists()).toBe(true)
    expect(handoff.props('scenario')).toBe('workflow-edit')
    expect(handoff.props('source')).toBe('backdrop')
    expect(handoff.props('context')).toEqual({
      projectCode: 'yudao-erp',
      workflowKey: 'product-stock-query',
    })
    expect(editableWrapper.find('[data-testid="ai-handoff-button-workflow-edit"]').exists()).toBe(true)

    const viewOnlyWrapper = render({ viewOnly: true, codeDefined: false })
    expect(viewOnlyWrapper.findComponent(AiHandoffButton).exists()).toBe(false)

    const codeDefinedWrapper = render({ viewOnly: false, codeDefined: true })
    expect(codeDefinedWrapper.findComponent(AiHandoffButton).exists()).toBe(false)
  })
})
