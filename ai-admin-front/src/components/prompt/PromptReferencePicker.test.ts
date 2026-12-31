import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import ElementPlus, { ElSelect } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import PromptReferencePicker, { type PromptReferenceSelection } from './PromptReferencePicker.vue'
import type { PromptTemplateSummary, PromptVersionView } from '@/types/prompt'

const apiMocks = vi.hoisted(() => ({
  listPromptTemplates: vi.fn(),
  listIndependentPromptTemplates: vi.fn(),
  listPromptVersions: vi.fn(),
}))

vi.mock('@/api/prompt', () => ({
  listIndependentPromptTemplates: apiMocks.listIndependentPromptTemplates,
  listPromptTemplates: (...args: unknown[]) => apiMocks.listPromptTemplates(...args),
  listPromptVersions: (...args: unknown[]) => apiMocks.listPromptVersions(...args),
}))

const wrappers: VueWrapper[] = []

function makeTemplate(overrides: Partial<PromptTemplateSummary> = {}): PromptTemplateSummary {
  return {
    projectCode: 'erp',
    promptKey: 'refund_policy',
    name: '售后退款规范',
    description: '统一售后退款审核口径',
    latestVersion: 2,
    labels: { production: 1, staging: 2 },
    status: 'ACTIVE',
    updatedBy: 'alice',
    updatedAt: '2026-10-01T10:00:00Z',
    ...overrides,
  }
}

function makeVersion(overrides: Partial<PromptVersionView> = {}): PromptVersionView {
  return {
    projectCode: 'erp',
    promptKey: 'refund_policy',
    name: '售后退款规范',
    version: 2,
    resolvedLabel: null,
    labels: { production: 1, staging: 2 },
    systemTemplate: '你是售后退款审核专员，只依据系统事实作答。',
    userTemplate: '请处理订单 {{ orderNo }}',
    messagesTemplate: null,
    variablesSchema: null,
    modelAlias: null,
    modelOptions: null,
    outputSchema: null,
    commitMessage: '强化事实依据要求',
    contentDigest: 'abc1234567890def',
    createdBy: 'alice',
    createdAt: '2026-10-01T10:00:00Z',
    ...overrides,
  }
}

function mountPicker(props: Record<string, unknown> = {}) {
  const wrapper = mount(PromptReferencePicker, {
    attachTo: document.body,
    props: {
      modelValue: true,
      projectCode: 'erp',
      projectLabel: 'ERP 系统',
      ...props,
    },
    global: {
      plugins: [ElementPlus],
      stubs: {
        LiquidGlassLayer: true,
      },
    },
  })
  wrappers.push(wrapper)
  return wrapper
}

function findDialogButton(text: string): HTMLButtonElement | undefined {
  return Array.from(document.body.querySelectorAll<HTMLButtonElement>('.app-dialog button'))
    .find((btn) => btn.textContent?.trim() === text)
}

async function clickModeRadio(labelSubstring: string) {
  const label = Array.from(document.body.querySelectorAll<HTMLLabelElement>('.prompt-ref-mode-box label.el-radio'))
    .find((el) => el.textContent?.includes(labelSubstring))
  expect(label, `missing radio matching ${labelSubstring}`).toBeTruthy()
  const input = label!.querySelector<HTMLInputElement>('input[type="radio"]')
  expect(input).toBeTruthy()
  input!.click()
  await nextTick()
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
})

afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount())
})

describe('PromptReferencePicker', () => {
  it('用稳定模板 ID 区分同名独立提示词，插入带别名和版本的引用', async () => {
    apiMocks.listIndependentPromptTemplates.mockResolvedValue({ data: [
      makeTemplate({ projectCode: '', templateId: 26 }),
      makeTemplate({ projectCode: '', templateId: 48 }),
      makeTemplate({ projectCode: 'other', templateId: 33 }),
    ] })
    apiMocks.listPromptVersions.mockImplementation((_code: string, templateId: number) => ({
      data: [makeVersion({ projectCode: '', version: 4 }), makeVersion({ projectCode: '', templateId: 999, version: 3 }),
        makeVersion({ projectCode: '', templateId })],
    }))
    const wrapper = mountPicker({ projectCode: '', projectLabel: '', independent: true })
    await flushPromises()
    expect(apiMocks.listPromptTemplates).not.toHaveBeenCalled()
    expect(apiMocks.listPromptVersions).toHaveBeenCalledWith('', 26)
    const items = document.body.querySelectorAll<HTMLButtonElement>('.prompt-ref-item')
    expect(items).toHaveLength(2)
    items[1].click()
    await flushPromises()
    expect(apiMocks.listPromptVersions).toHaveBeenLastCalledWith('', 48)
    const alias = document.body.querySelector<HTMLInputElement>('input[aria-label="引用别名"]')!
    alias.value = 'refund_preview'
    alias.dispatchEvent(new Event('input', { bubbles: true }))
    await flushPromises()
    findDialogButton('插入引用')!.click()
    await flushPromises()
    expect(wrapper.emitted('select')?.[0]?.[0]).toMatchObject({ token: '{{prompt:refund_preview#48@v2}}' })
  })

  it('prompts for owning project and avoids API calls when projectCode is empty', async () => {
    mountPicker({
      projectCode: '',
      projectLabel: '',
      missingProjectMessage: '请先选择所属项目后再引用。',
    })
    await flushPromises()
    await nextTick()

    expect(apiMocks.listPromptTemplates).not.toHaveBeenCalled()
    expect(apiMocks.listPromptVersions).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('未选择归属项目')
    expect(document.body.textContent).toContain('请先选择所属项目后再引用。')
    expect(findDialogButton('插入引用')?.disabled).toBe(true)
  })

  it('scopes queries to the selected project, searches templates, defaults to fixed version, and switches to production', async () => {
    const templates = [
      makeTemplate({ promptKey: 'refund_policy', name: '售后退款规范', latestVersion: 2, labels: { production: 1 } }),
      makeTemplate({ promptKey: 'tone_guide', name: '回复语气指引', description: '简洁专业', latestVersion: 1, labels: {} }),
    ]
    apiMocks.listPromptTemplates.mockResolvedValue({ data: templates })
    apiMocks.listPromptVersions.mockImplementation((_project: string, key: string) => {
      if (key === 'refund_policy') {
        return Promise.resolve({
          data: [
            makeVersion({ version: 2, systemTemplate: 'v2 严格核对退款凭证。', labels: { production: 1 } }),
            makeVersion({ version: 1, systemTemplate: 'v1 生产稳定退款规范。', labels: { production: 1 } }),
          ],
        })
      }
      return Promise.resolve({
        data: [
          makeVersion({
            promptKey: 'tone_guide',
            name: '回复语气指引',
            version: 1,
            labels: {},
            systemTemplate: '',
            userTemplate: '请用简洁、分条的中文输出结论。',
          }),
        ],
      })
    })

    const wrapper = mountPicker()
    await flushPromises()
    await nextTick()

    expect(apiMocks.listPromptTemplates).toHaveBeenCalledTimes(1)
    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')
    expect(apiMocks.listPromptVersions).toHaveBeenCalledWith('erp', 'refund_policy')

    // Defaults to fixed latest concrete version {{prompt:refund_policy@v2}}
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:refund_policy@v2}}')
    expect(document.body.querySelector('.prompt-ref-preview__content')?.textContent)
      .toBe('v2 严格核对退款凭证。')

    // Switch fixed version to v1
    const versionSelect = wrapper.findComponent(ElSelect)
    versionSelect.vm.$emit('update:modelValue', 1)
    await nextTick()
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:refund_policy@v1}}')
    expect(document.body.querySelector('.prompt-ref-preview__content')?.textContent)
      .toBe('v1 生产稳定退款规范。')

    // Switch to follow production -> uses production label v1 and shows {{prompt:refund_policy@production}}
    await clickModeRadio('跟随生产')
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:refund_policy@production}}')
    expect(document.body.querySelector('.prompt-ref-preview__content')?.textContent)
      .toBe('v1 生产稳定退款规范。')
    expect(document.body.textContent).toContain('切换 production 标签后')

    // Search by promptKey filters list to tone_guide
    const searchInput = document.body.querySelector<HTMLInputElement>('.prompt-ref-search input')
    expect(searchInput).toBeTruthy()
    searchInput!.value = 'tone_guide'
    searchInput!.dispatchEvent(new Event('input', { bubbles: true }))
    await nextTick()
    const visibleItems = document.body.querySelectorAll<HTMLButtonElement>('.prompt-ref-item')
    expect(visibleItems).toHaveLength(1)
    expect(visibleItems[0].textContent).toContain('tone_guide')

    // Selecting tone_guide resets mode to fixed version and falls back to userTemplate when systemTemplate is empty
    visibleItems[0].click()
    await flushPromises()
    await nextTick()
    expect(apiMocks.listPromptVersions).toHaveBeenCalledWith('erp', 'tone_guide')
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:tone_guide@v1}}')
    expect(document.body.querySelector('.prompt-ref-preview__content')?.textContent)
      .toBe('请用简洁、分条的中文输出结论。')
    expect(document.body.textContent).toContain('用户提示词')

    // Confirm emits exact selection
    const confirmBtn = findDialogButton('插入引用')
    expect(confirmBtn?.disabled).toBe(false)
    confirmBtn!.click()
    await nextTick()

    const emitted = wrapper.emitted('select') as Array<[PromptReferenceSelection]> | undefined
    expect(emitted).toHaveLength(1)
    expect(emitted![0][0]).toEqual({
      token: '{{prompt:tone_guide@v1}}',
      promptKey: 'tone_guide',
      mode: 'version',
      version: 1,
      snippet: '请用简洁、分条的中文输出结论。',
      source: 'userTemplate',
    })
  })

  it('blocks multi-turn messagesTemplate, dynamic {{ / {% snippets, and unbound production label', async () => {
    const templates = [
      makeTemplate({ promptKey: 'multi_turn', name: '多轮模板', latestVersion: 1, labels: {} }),
      makeTemplate({ promptKey: 'has_var', name: '含变量模板', latestVersion: 2, labels: { production: 1 } }),
      makeTemplate({ promptKey: 'has_tag', name: '含逻辑标签模板', latestVersion: 1, labels: {} }),
    ]
    apiMocks.listPromptTemplates.mockResolvedValue({ data: templates })
    apiMocks.listPromptVersions.mockImplementation((_project: string, key: string) => {
      if (key === 'multi_turn') {
        return Promise.resolve({
          data: [
            makeVersion({
              promptKey: 'multi_turn',
              version: 1,
              labels: {},
              systemTemplate: '静态系统说明',
              messagesTemplate: [
                { role: 'system', content: '系统' },
                { role: 'user', content: '示例' },
              ],
            }),
          ],
        })
      }
      if (key === 'has_var') {
        return Promise.resolve({
          data: [
            makeVersion({
              promptKey: 'has_var',
              version: 2,
              labels: { production: 1 },
              systemTemplate: '你是 {{ company }} 客服',
              userTemplate: '静态文本',
            }),
            makeVersion({
              promptKey: 'has_var',
              version: 1,
              labels: { production: 1 },
              systemTemplate: '静态生产版本',
              userTemplate: '订单 {{ orderNo }}',
            }),
          ],
        })
      }
      return Promise.resolve({
        data: [
          makeVersion({
            promptKey: 'has_tag',
            version: 1,
            labels: {},
            systemTemplate: '',
            userTemplate: '{% if urgent %}优先处理{% endif %}',
          }),
        ],
      })
    })

    mountPicker()
    await flushPromises()
    await nextTick()

    // 1. multi_turn is auto-selected first -> blocked because messagesTemplate is non-empty
    expect(document.body.textContent).toContain('多轮消息模板无法直接引用')
    expect(findDialogButton('插入引用')?.disabled).toBe(true)

    // Unbound production label on multi_turn -> blocked with unbound production notice
    await clickModeRadio('跟随生产')
    expect(document.body.textContent).toContain('尚未绑定 production 标签')
    expect(findDialogButton('插入引用')?.disabled).toBe(true)

    // 2. Select has_var -> v2 contains {{ -> blocked; switching to production (v1, static systemTemplate) -> enabled!
    const items = document.body.querySelectorAll<HTMLButtonElement>('.prompt-ref-item')
    items[1].click()
    await flushPromises()
    await nextTick()
    expect(document.body.textContent).toContain('只能引用静态文本')
    expect(findDialogButton('插入引用')?.disabled).toBe(true)

    await clickModeRadio('跟随生产')
    expect(document.body.querySelector('.prompt-ref-token-code')?.textContent?.trim())
      .toBe('{{prompt:has_var@production}}')
    expect(document.body.querySelector('.prompt-ref-preview__content')?.textContent)
      .toBe('静态生产版本')
    expect(findDialogButton('插入引用')?.disabled).toBe(false)

    // 3. Select has_tag -> userTemplate contains {% -> blocked
    items[2].click()
    await flushPromises()
    await nextTick()
    expect(document.body.textContent).toContain('只能引用静态文本')
    expect(findDialogButton('插入引用')?.disabled).toBe(true)
  })

  it('closes dialog and invalidates stale template responses when projectCode changes', async () => {
    let resolveErp!: (value: { data: PromptTemplateSummary[] }) => void
    apiMocks.listPromptTemplates.mockImplementation(() => new Promise((resolve) => {
      resolveErp = resolve
    }))

    const wrapper = mountPicker({ projectCode: 'erp' })
    await nextTick()
    expect(apiMocks.listPromptTemplates).toHaveBeenCalledWith('erp')

    await wrapper.setProps({ projectCode: 'crm' })
    await nextTick()

    expect(wrapper.emitted('update:modelValue')?.slice(-1)[0]).toEqual([false])

    // Resolving the stale 'erp' request must not populate or trigger version fetches
    resolveErp({ data: [makeTemplate({ projectCode: 'erp', promptKey: 'stale_erp_prompt' })] })
    await flushPromises()
    await nextTick()
    expect(apiMocks.listPromptVersions).not.toHaveBeenCalled()
  })
})
