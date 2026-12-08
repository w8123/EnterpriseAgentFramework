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

  it('存在只读试运行目标时仍提供下拉切换沙箱调试模式，且主按钮文案统一展示为「调试」', () => {
    const trialWrapper = render({ readOnly: false, readOnlyTrial: true })
    expect(trialWrapper.get('.studio-run-button').text().trim()).toBe('调试')
    expect(trialWrapper.find('.studio-run-mode-trigger').exists()).toBe(true)

    const sandboxWrapper = render({ readOnly: false, readOnlyTrial: false })
    expect(sandboxWrapper.get('.studio-run-button').text().trim()).toBe('调试')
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

  it('透传画布选中节点、阻断项和预填需求到 AI 交接上下文，并在弹窗关闭时通知外部检查', () => {
    const wrapper = render({
      viewOnly: false,
      codeDefined: false,
      handoffSelectedNodes: 'score_py（Python 评分，code）',
      handoffValidationIssues: '[score_py] 缺少输出字段',
      handoffRequirement: '按评分规则补齐输出字段',
    })
    const handoff = wrapper.findComponent(AiHandoffButton)
    expect(handoff.props('context')).toEqual({
      projectCode: 'yudao-erp',
      workflowKey: 'product-stock-query',
      selectedNodes: 'score_py（Python 评分，code）',
      validationIssues: '[score_py] 缺少输出字段',
      requirement: '按评分规则补齐输出字段',
    })
    handoff.vm.$emit('close')
    expect(wrapper.emitted('handoff-close')).toHaveLength(1)
  })

  it('不重复展示底部检查提醒标签，并将对外 API 与校验收进更多菜单、保持统一工具栏顺序', async () => {
    const wrapper = render({
      viewOnly: false,
      codeDefined: false,
      readOnly: false,
      canPublish: true,
      validationLabel: '7个提醒',
    })
    expect(wrapper.find('.header-left').text()).not.toContain('7个提醒')
    expect(wrapper.findComponent(AiHandoffButton).props('appearance')).toBe('toolbar')
    expect(wrapper.find('.studio-validate-button').exists()).toBe(false)
    expect(wrapper.find('.studio-external-api-button').exists()).toBe(false)

    const rightButtons = wrapper.findAll('.header-right button').map((btn) => btn.text().trim() || btn.attributes('aria-label') || '')
    const handoffIdx = rightButtons.findIndex((text) => text.includes('交给我的 AI'))
    const runIdx = rightButtons.findIndex((text) => text.includes('调试'))
    const saveIdx = rightButtons.findIndex((text) => text.includes('保存'))
    const publishIdx = rightButtons.findIndex((text) => text.includes('发布'))
    const moreIdx = rightButtons.findIndex((text) => text.includes('更多操作'))
    expect(handoffIdx).toBeGreaterThanOrEqual(0)
    expect(runIdx).toBeGreaterThan(handoffIdx)
    expect(saveIdx).toBeGreaterThan(runIdx)
    expect(publishIdx).toBeGreaterThan(saveIdx)
    expect(moreIdx).toBeGreaterThan(publishIdx)

    const dropdown = wrapper.findComponent({ name: 'ElDropdown' })
    dropdown.vm.$emit('command', 'external-api')
    dropdown.vm.$emit('command', 'validate')
    expect(wrapper.emitted('external-api')).toHaveLength(1)
    expect(wrapper.emitted('validate')).toHaveLength(1)
  })
})
